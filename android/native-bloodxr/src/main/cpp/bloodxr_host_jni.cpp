// Native Android XR host for Blood Aura's Blood XR stage.
//
// Speaks the bxr.abi v1 contract to libblood_aura_xr.so (built from xr-engine/ for android-arm64)
// via dlopen/dlsym, feeds XREAL Aura head/eye matrices, 26-joint hand data, BLEND_ADDITIVE and
// 120 Hz telemetry, and returns instanced draw buffers for OpenXR/Vulkan or Jetpack XR SceneCore
// SpatialContainer rendering. When the Blood shared library is not bundled yet (CI, fresh checkout)
// it serves a deterministic embedded fallback scene with the same draw/instance/material contract.
#include <jni.h>

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <vector>

#include "abi.h"

#ifdef __ANDROID__
#include <android/log.h>
#define BXR_TAG "BloodXrHost"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, BXR_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, BXR_TAG, __VA_ARGS__)
#else
#define LOGI(...) ((void)0)
#define LOGE(...) ((void)0)
#endif

namespace {

using BootFn = uint64_t (*)(uint32_t *, size_t);
using FrameFn = void (*)(uint64_t, float *, size_t, uint32_t *, size_t, float *, size_t, uint32_t *, size_t,
                         uint32_t *, size_t, float *, size_t);
using MeshInfoFn = void (*)(uint64_t, uint32_t, uint32_t *, size_t);
using CopyMeshFn = void (*)(uint64_t, uint32_t, float *, size_t, uint32_t *, size_t);
using CopyMaterialsFn = void (*)(uint64_t, float *, size_t);
using FreeFn = void (*)(uint64_t);
using TrappedFn = int32_t (*)(void);
using WhyFn = const char *(*)(void);
using ThreadEnterFn = int32_t (*)(void);
using ThreadLeaveFn = void (*)(void);
using CommandFn = uint32_t (*)(uint64_t, uint32_t, uint32_t, uint32_t, float, float, float);
using ApplyTextFn = uint32_t (*)(uint64_t, uint8_t *, size_t, uint32_t *, size_t);
using StateFn = uint32_t (*)(uint64_t, uint32_t *, size_t);
using ToolFn = uint32_t (*)(uint64_t, uint8_t *, size_t, float *, size_t, uint32_t *, size_t);

constexpr uint32_t ADD_FLAGS = MATF_ADDITIVE | MATF_TWO_SIDED | MATF_NO_DEPTH_WRITE;
constexpr uint32_t PANEL_POOL = 16;
constexpr uint32_t PEDESTAL_COUNT = 5;
constexpr float DEG = 0.017453292519943295f;

const uint32_t DEFAULT_DIM[5] = {2, 5, 4, 3, 1};
const float DEFAULT_CURVE[5] = {24.0f, 42.0f, 30.0f, 12.0f, 18.0f};
const uint32_t DEFAULT_PANELS[5] = {8, 3, 6, 1, 8};

inline float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

inline float srgbToLinear(float c) {
  c = clampf(c, 0.0f, 1.0f);
  return c <= 0.04045f ? c / 12.92f : std::pow((c + 0.055f) / 1.055f, 2.4f);
}

inline void accentLinear(uint32_t hex, float out[3]) {
  out[0] = srgbToLinear(((hex >> 16) & 0xff) / 255.0f);
  out[1] = srgbToLinear(((hex >> 8) & 0xff) / 255.0f);
  out[2] = srgbToLinear((hex & 0xff) / 255.0f);
}

inline uint32_t packColor(float r, float g, float b, float a) {
  auto byte = [](float v) -> uint32_t { return static_cast<uint32_t>(clampf(v, 0.0f, 1.0f) * 255.0f + 0.5f); };
  return byte(r) | (byte(g) << 8) | (byte(b) << 16) | (byte(a) << 24);
}

inline void writeColor(float *slot, uint32_t rgba) {
  std::memcpy(slot, &rgba, sizeof(uint32_t));
}

inline void quatYaw(float yaw, float &qy, float &qw) {
  qy = std::sin(yaw * 0.5f);
  qw = std::cos(yaw * 0.5f);
}

// ── Fallback scene (no libblood_aura_xr.so yet) ───────────────────────────────────────────────

struct Fallback {
  uint32_t mode = 0;
  uint32_t dimming = 2;
  float curvature = 24.0f;
  uint32_t accent = 0xff3b5c;
  uint32_t voice = 0;
  uint32_t focusSlot = 0;
  uint32_t openPanels = 8;
  bool open[PANEL_POOL] = {};
  bool ambient = true;
  float workspaceYaw = 0.0f;
  float time = 0.0f;
  uint64_t frames = 0;

  Fallback() {
    for (uint32_t i = 0; i < PANEL_POOL; ++i) open[i] = i < openPanels;
  }

  uint32_t count() const {
    uint32_t n = 0;
    for (uint32_t i = 0; i < PANEL_POOL; ++i) if (open[i]) ++n;
    return n;
  }

  void setMode(uint32_t m) {
    if (m > 4) m = 4;
    mode = m;
    dimming = DEFAULT_DIM[m];
    curvature = DEFAULT_CURVE[m];
    focusSlot = 0;
    workspaceYaw = 0.0f;
    for (uint32_t i = 0; i < PANEL_POOL; ++i) open[i] = i < DEFAULT_PANELS[m];
    openPanels = DEFAULT_PANELS[m];
  }

  void addPanel() {
    for (uint32_t i = 0; i < PANEL_POOL; ++i) {
      if (!open[i]) { open[i] = true; openPanels = count(); return; }
    }
  }

  void closePanel(uint32_t index) {
    if (index == 0xffffffffu) {
      for (uint32_t i = PANEL_POOL; i-- > 0;) {
        if (open[i]) { open[i] = false; openPanels = count(); return; }
      }
      return;
    }
    if (index < PANEL_POOL) { open[index] = false; openPanels = count(); }
  }

  void setPanelCount(uint32_t c) {
    if (c > PANEL_POOL) c = PANEL_POOL;
    for (uint32_t i = 0; i < PANEL_POOL; ++i) open[i] = i < c;
    openPanels = count();
  }
};

struct Spot { float x, y, z, yaw, w, h; };

Spot spotOf(uint32_t mode, uint32_t i) {
  auto arc = [](float deg, float radius, float y, float w, float h) -> Spot {
    float a = deg * DEG;
    return {radius * std::sin(a), y, -radius * std::cos(a), -a, w, h};
  };
  if (mode == 0) {
    if (i < 8) return arc(-56.0f + i * 16.0f, 2.75f, 1.48f + (i % 2 ? 0.03f : 0.0f), 0.72f, 0.46f);
    return arc(-180.0f + (i - 8) * 45.0f, 2.45f, 1.45f, 0.62f, 0.42f);
  }
  if (mode == 1) {
    if (i == 0) return {0.0f, 1.42f, -4.9f, 0.0f, 5.6f, 2.4f};
    if (i == 1) return arc(-52.0f, 3.4f, 1.15f, 0.72f, 0.48f);
    if (i == 2) return arc(52.0f, 3.4f, 1.15f, 0.72f, 0.48f);
    return arc(-180.0f + (i - 3) * 30.0f, 3.9f, 1.4f, 0.72f, 0.48f);
  }
  if (mode == 2) {
    if (i == 0) return {0.0f, 1.48f, -1.98f, 0.0f, 1.36f, 0.78f};
    if (i == 1) return arc(-36.0f, 2.05f, 1.46f, 0.86f, 0.52f);
    if (i == 2) return arc(36.0f, 2.05f, 1.46f, 0.86f, 0.52f);
    if (i == 3) return {0.0f, 1.94f, -1.92f, 0.0f, 1.12f, 0.20f};
    if (i == 4) return arc(-56.0f, 2.15f, 1.16f, 0.62f, 0.38f);
    if (i == 5) return arc(56.0f, 2.15f, 1.16f, 0.62f, 0.38f);
    return arc(-180.0f + (i - 6) * 36.0f, 2.6f, 1.42f, 0.62f, 0.42f);
  }
  if (mode == 3) {
    if (i == 0) return {0.0f, 1.49f, -1.72f, 0.0f, 1.32f, 0.86f};
    return arc(-180.0f + (i - 1) * 36.0f, 2.5f, 1.45f, 0.62f, 0.42f);
  }
  if (i < 8) return arc(-180.0f + i * 45.0f, 1.95f, (i % 2) ? 1.6f : 1.38f, 0.64f, 0.44f);
  return arc(-180.0f + (i - 8) * 45.0f + 22.5f, 2.6f, 1.5f, 0.58f, 0.40f);
}

struct Host {
  std::mutex mutex;
  void *lib = nullptr;
  bool native = false;
  bool entered = false;
  uint64_t handle = 0;
  uint32_t cfg[CFG_WORDS] = {};
  uint32_t lastError = 0;

  BootFn boot = nullptr;
  FrameFn frame = nullptr;
  MeshInfoFn meshInfo = nullptr;
  CopyMeshFn copyMesh = nullptr;
  CopyMaterialsFn copyMaterials = nullptr;
  FreeFn freeFn = nullptr;
  TrappedFn trapped = nullptr;
  WhyFn why = nullptr;
  ThreadEnterFn threadEnter = nullptr;
  ThreadLeaveFn threadLeave = nullptr;
  CommandFn command = nullptr;
  ApplyTextFn applyCommand = nullptr;
  StateFn state = nullptr;
  ToolFn tool = nullptr;

  std::vector<float> input;
  std::vector<uint32_t> out;
  std::vector<float> inst;
  std::vector<uint32_t> draws;
  std::vector<uint32_t> events;
  std::vector<float> env;
  std::vector<float> materials;
  std::vector<uint32_t> status;
  Fallback fb;
  bool hasFallbackFrame = false;

  // Frame telemetry fed by the Android XR session.
  float time = 0.0f;
  float dt = 1.0f / 120.0f;
  float refreshHz = 120.0f;
  uint32_t mode = MODE_AR;
  uint32_t blend = BLEND_ADDITIVE;
  uint32_t device = DEVICE_ANDROID_XR;
  uint32_t viewCount = 2;
  uint32_t eyeWidth = 1920;
  uint32_t eyeHeight = 1200;
  float headPose[7] = {0.0f, 1.6f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f};
  float eyeView[2][16] = {};
  float eyeProj[2][16] = {};

  Host() {
    input.assign(IN_WORDS, 0.0f);
    out.assign(OUT_WORDS, 0u);
    env.assign(ENV_WORDS, 0.0f);
    materials.assign(MAX_MATERIALS * MATERIAL_STRIDE, 0.0f);
    status.assign(16, 0u);
    cfg[CFG_VERSION] = VERSION;
    cfg[CFG_MAX_INSTANCES] = 4096;
    cfg[CFG_MAX_DRAWS] = 512;
    cfg[CFG_MAX_EVENTS] = 128;
    cfg[CFG_WANTS] = WANT_VR | WANT_AR | WANT_HANDS | WANT_ANCHORS;
    cfg[CFG_TARGET_HZ] = 120;
    resetDefaultMatrices();
    syncHeader();
    syncHeadToInput();
    syncEyesToInput();
  }

  void resetDefaultMatrices() {
    // 70 degree diagonal on 16:10 panels implies ~40.7 degree vertical FOV, aspect 1.6.
    const float fovY = 40.7f * DEG;
    const float aspect = 1.6f;
    const float nearZ = 0.05f;
    const float farZ = 120.0f;
    const float f = 1.0f / std::tan(fovY * 0.5f);
    for (int e = 0; e < 2; ++e) {
      float *p = eyeProj[e];
      std::memset(p, 0, sizeof(float) * 16);
      p[0] = f / aspect;
      p[5] = f;
      p[10] = (farZ + nearZ) / (nearZ - farZ);
      p[11] = -1.0f;
      p[14] = (2.0f * farZ * nearZ) / (nearZ - farZ);
      float *v = eyeView[e];
      std::memset(v, 0, sizeof(float) * 16);
      v[0] = 1.0f; v[5] = 1.0f; v[10] = 1.0f; v[15] = 1.0f;
      // XREAL Aura dual micro-OLEDs sit ~64 mm apart.
      v[12] = (e == 0 ? 0.032f : -0.032f);
      v[13] = -1.6f;
    }
  }

  void syncHeader() {
    input[IN_TIME] = time;
    input[IN_DT] = dt;
    input[IN_VIEW_COUNT] = static_cast<float>(viewCount);
    input[IN_MODE] = static_cast<float>(mode);
    input[IN_DEVICE] = static_cast<float>(device);
    input[IN_REFRESH_HZ] = refreshHz;
    input[IN_BLEND] = static_cast<float>(blend);
    input[IN_BEAT] = NO_BEAT;
  }

  void syncHeadToInput() {
    std::memcpy(&input[IN_HEAD], headPose, sizeof(float) * 7);
  }

  void syncEyesToInput() {
    for (int e = 0; e < 2; ++e) {
      size_t at = IN_VIEWS + static_cast<size_t>(e) * VIEW_STRIDE;
      std::memcpy(&input[at], eyeView[e], sizeof(float) * 16);
      std::memcpy(&input[at + 16], eyeProj[e], sizeof(float) * 16);
    }
  }

  void syncTelemetry() {
    syncHeader();
    syncHeadToInput();
    syncEyesToInput();
  }

  template <typename T> static bool resolve(void *lib, const char *name, T &fn) {
    void *sym = dlsym(lib, name);
    if (!sym) return false;
    std::memcpy(&fn, &sym, sizeof(sym));
    return true;
  }

  void loadLibrary(const char *path) {
    lib = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
      LOGE("libblood_aura_xr.so unavailable (%s); using embedded fallback scene", dlerror());
      return;
    }
    bool ok = true;
    ok &= resolve(lib, "bxr_boot", boot);
    ok &= resolve(lib, "bxr_frame", frame);
    ok &= resolve(lib, "bxr_mesh_info", meshInfo);
    ok &= resolve(lib, "bxr_copy_mesh", copyMesh);
    ok &= resolve(lib, "bxr_copy_materials", copyMaterials);
    ok &= resolve(lib, "bxr_free", freeFn);
    resolve(lib, "blood_cdylib_last_trap", trapped);
    resolve(lib, "blood_last_trap_msg", why);
    resolve(lib, "blood_thread_enter", threadEnter);
    resolve(lib, "blood_thread_leave", threadLeave);
    resolve(lib, "aura_command", command);
    resolve(lib, "aura_apply_command", applyCommand);
    resolve(lib, "aura_state", state);
    resolve(lib, "bxr_tool", tool);
    if (!ok) {
      LOGE("libblood_aura_xr.so is missing a bxr.abi v1 symbol; using fallback");
      dlclose(lib);
      lib = nullptr;
      return;
    }
    if (threadEnter) {
      threadEnter();
      entered = true;
    }
    std::memset(cfg, 0, sizeof(cfg));
    handle = boot(cfg, CFG_WORDS);
    if ((trapped && trapped() != 0) || cfg[CFG_VERSION] != VERSION || handle == 0) {
      LOGE("libblood_aura_xr.so failed to boot (contract %u, expected %u): %s",
           cfg[CFG_VERSION], static_cast<unsigned>(VERSION), why ? why() : "");
      if (freeFn && handle) freeFn(handle);
      if (threadLeave && entered) threadLeave();
      entered = false;
      dlclose(lib);
      lib = nullptr;
      handle = 0;
      return;
    }
    native = true;
    uint32_t maxInstances = cfg[CFG_MAX_INSTANCES] ? cfg[CFG_MAX_INSTANCES] : 4096;
    uint32_t maxDraws = cfg[CFG_MAX_DRAWS] ? cfg[CFG_MAX_DRAWS] : 512;
    uint32_t maxEvents = cfg[CFG_MAX_EVENTS] ? cfg[CFG_MAX_EVENTS] : 128;
    inst.assign(static_cast<size_t>(maxInstances) * INSTANCE_STRIDE, 0.0f);
    draws.assign(static_cast<size_t>(maxDraws) * DRAW_STRIDE, 0u);
    events.assign(static_cast<size_t>(maxEvents) * EVENT_STRIDE, 0u);
    LOGI("Blood Aura XR native stage booted: contract %u, wants 0x%x, target %u Hz, %u instances",
         cfg[CFG_VERSION], cfg[CFG_WANTS], cfg[CFG_TARGET_HZ], maxInstances);
  }

  void unload() {
    if (native) {
      if (freeFn && handle) freeFn(handle);
      if (threadLeave && entered) threadLeave();
      // Keep the Blood runtime mapped until process exit; unload at dlclose time can race TLS
      // destructors on some NDK/host libc builds (and costs nothing to retain).
    } else if (lib) {
      dlclose(lib);
    }
    lib = nullptr;
    native = false;
    handle = 0;
    entered = false;
  }

  uint32_t fbOpenCount() const { return fb.count(); }

  void fillFallbackStatus(uint32_t *dst, size_t count) {
    uint32_t values[16] = {
        VERSION, fb.mode, fbOpenCount(), static_cast<uint32_t>(fb.curvature * 100.0f + 0.5f), fb.dimming,
        fb.accent, fb.voice, 0u /* yaw bits filled below */, fb.ambient ? 1u : 0u,
        static_cast<uint32_t>(fb.frames & 0xffffffffu), static_cast<uint32_t>(fb.time * 1000.0f), 120u,
        fb.focusSlot, 0u, 0u, 0u,
    };
    std::memcpy(&values[7], &fb.workspaceYaw, sizeof(uint32_t));
    size_t n = std::min(count, static_cast<size_t>(16));
    for (size_t i = 0; i < n; ++i) dst[i] = values[i];
  }

  uint32_t fbCommand(uint32_t op, uint32_t a, uint32_t b, float x, float y, float z) {
    (void)b; (void)y; (void)z;
    switch (op) {
      case 0: fb.setMode(a); return 0;
      case 1: fb.addPanel(); return 0;
      case 2: fb.closePanel(a); return 0;
      case 3: fb.curvature = clampf(x, 0.0f, 60.0f); return 0;
      case 4: fb.dimming = std::min(a, 5u); return 0;
      case 5: fb.accent = a & 0x00ffffffu; return 0;
      case 6: fb.voice = std::min(a, 3u); return 0;
      case 7: fb.workspaceYaw = x; return 0;
      case 8: fb.workspaceYaw = 0.0f; return 0;
      case 9: fb.setPanelCount(a); return 0;
      case 10: fb.ambient = a != 0; return 0;
      case 11: fb.voice = (fb.voice + 1) % 4; return 0;
      case 12: if (a < PANEL_POOL) fb.focusSlot = a; return 0;
      case 13: fb.setPanelCount(0); return 0;
      default: return 1;
    }
  }

  uint32_t fbTextCommand(const std::string &raw) {
    std::string s;
    for (char c : raw) {
      if (!std::isspace(static_cast<unsigned char>(c))) s.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(c))));
      else if (!s.empty() && s.back() != ' ') s.push_back(' ');
    }
    while (!s.empty() && s.back() == ' ') s.pop_back();
    if (s.empty()) return 1;
    size_t sp = s.find(' ');
    std::string cmd = s.substr(0, sp);
    std::string rest = sp == std::string::npos ? "" : s.substr(sp + 1);
    auto parseInt = [](const std::string &v, uint32_t fallback) -> uint32_t {
      if (v.empty()) return fallback;
      char *end = nullptr;
      long long n = std::strtoll(v.c_str(), &end, 10);
      if (end == v.c_str() || n < 0) return fallback;
      return static_cast<uint32_t>(n);
    };
    auto parseFloat = [](const std::string &v, float fallback) -> float {
      if (v.empty()) return fallback;
      char *end = nullptr;
      float n = std::strtof(v.c_str(), &end);
      return end == v.c_str() ? fallback : n;
    };
    auto parseHex = [](const std::string &v) -> uint32_t {
      size_t i = 0;
      if (i < v.size() && v[i] == '#') ++i;
      if (i + 1 < v.size() && v[i] == '0' && v[i + 1] == 'x') i += 2;
      uint32_t out = 0;
      for (; i < v.size(); ++i) {
        char c = v[i];
        int d;
        if (c >= '0' && c <= '9') d = c - '0';
        else if (c >= 'a' && c <= 'f') d = c - 'a' + 10;
        else break;
        out = ((out << 4) | static_cast<uint32_t>(d)) & 0x00ffffffu;
      }
      return out;
    };
    if (cmd == "mode" || cmd == "switch_mode" || cmd == "set_mode") {
      if (rest.empty()) return 1;
      if (rest[0] >= '0' && rest[0] <= '9') return fbCommand(0, parseInt(rest, 0), 0, 0, 0, 0);
      uint32_t m = 0;
      if (rest == "command_center" || rest == "command" || rest == "center") m = 0;
      else if (rest == "imax_cinema" || rest == "imax" || rest == "cinema") m = 1;
      else if (rest == "hyper_gaming" || rest == "gaming" || rest == "hyper") m = 2;
      else if (rest == "focus_pod" || rest == "focus") m = 3;
      else if (rest == "spatial_sandbox" || rest == "spatial_party" || rest == "sandbox" || rest == "party") m = 4;
      else return 1;
      return fbCommand(0, m, 0, 0, 0, 0);
    }
    if (cmd == "add_panel" || cmd == "open_panel" || cmd == "open_app") return fbCommand(1, 0, 0, 0, 0, 0);
    if (cmd == "close_panel" || cmd == "close_app") {
      if (rest.empty() || rest == "last") return fbCommand(2, 0xffffffffu, 0, 0, 0, 0);
      return fbCommand(2, parseInt(rest, 0xffffffffu), 0, 0, 0, 0);
    }
    if (cmd == "close_all") return fbCommand(13, 0, 0, 0, 0, 0);
    if (cmd == "curvature" || cmd == "curve" || cmd == "set_curvature") return fbCommand(3, 0, 0, parseFloat(rest, 0.0f), 0, 0);
    if (cmd == "dimming" || cmd == "dim" || cmd == "set_dimming" || cmd == "set_electrochromic_dimming") return fbCommand(4, parseInt(rest, 0), 0, 0, 0, 0);
    if (cmd == "accent" || cmd == "color" || cmd == "colour" || cmd == "theme" || cmd == "set_accent") return fbCommand(5, parseHex(rest), 0, 0, 0, 0);
    if (cmd == "voice" || cmd == "orb" || cmd == "set_voice" || cmd == "voice_state") {
      uint32_t v = 0;
      if (rest == "idle") v = 0;
      else if (rest == "listening" || rest == "listen") v = 1;
      else if (rest == "thinking" || rest == "think") v = 2;
      else if (rest == "speaking" || rest == "speak" || rest == "talk") v = 3;
      else v = parseInt(rest, 0);
      return fbCommand(6, v, 0, 0, 0, 0);
    }
    if (cmd == "toggle_voice") return fbCommand(11, 0, 0, 0, 0, 0);
    if (cmd == "yaw" || cmd == "orbit") return fbCommand(7, 0, 0, parseFloat(rest, 0.0f), 0, 0);
    if (cmd == "recenter" || cmd == "recenter_space") return fbCommand(8, 0, 0, 0, 0, 0);
    if (cmd == "panels" || cmd == "panel_count" || cmd == "set_panel_count") return fbCommand(9, parseInt(rest, fbOpenCount()), 0, 0, 0, 0);
    if (cmd == "ambient" || cmd == "particles" || cmd == "set_ambient") {
      bool on = rest == "on" || rest == "true" || parseInt(rest, 0) != 0;
      return fbCommand(10, on ? 1u : 0u, 0, 0, 0, 0);
    }
    if (cmd == "focus" || cmd == "focus_panel" || cmd == "focus_window") return fbCommand(12, parseInt(rest, 0), 0, 0, 0, 0);
    if (cmd == "status") return 0;
    return 1;
  }

  void fillFallbackMesh(float *verts, size_t vlen, uint32_t *indices, size_t ilen) {
    static const float V[4][VERTEX_STRIDE] = {
        {-0.5f, -0.5f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f},
        {0.5f, -0.5f, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0.0f},
        {0.5f, 0.5f, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f},
        {-0.5f, 0.5f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 1.0f},
    };
    static const uint32_t I[6] = {0, 1, 2, 0, 2, 3};
    size_t vc = std::min(vlen, sizeof(V) / sizeof(float));
    if (vc > 0 && verts) std::memcpy(verts, V, vc * sizeof(float));
    size_t ic = std::min(ilen, sizeof(I) / sizeof(uint32_t));
    if (ic > 0 && indices) std::memcpy(indices, I, ic * sizeof(uint32_t));
  }

  void fillFallbackMaterials(float *dst, size_t len) {
    size_t n = std::min(len, static_cast<size_t>(MAX_MATERIALS * MATERIAL_STRIDE));
    std::fill(dst, dst + n, 0.0f);
    for (uint32_t m = 0; m < 2; ++m) {
      size_t at = m * MATERIAL_STRIDE;
      if (at + MATERIAL_STRIDE > n) break;
      dst[at + MAT_SHADE] = static_cast<float>(SHADE_UNLIT);
      dst[at + MAT_FLAGS] = static_cast<float>(ADD_FLAGS);
      dst[at + MAT_TEXTURE] = 0.0f;
      dst[at + MAT_ROUGHNESS] = 0.5f;
      dst[at + MAT_COLOR] = 1.0f;
      dst[at + MAT_COLOR + 1] = 1.0f;
      dst[at + MAT_COLOR + 2] = 1.0f;
      dst[at + MAT_COLOR + 3] = 1.0f;
      dst[at + MAT_EMISSIVE] = 0.0f;
      dst[at + MAT_EMISSIVE + 1] = 0.0f;
      dst[at + MAT_EMISSIVE + 2] = 0.0f;
      dst[at + MAT_METALLIC] = 0.0f;
    }
  }

  void fallbackStep() {
    fb.time += dt;
    fb.frames += 1;
    const float t = fb.time;
    uint32_t openCount = fbOpenCount();
    uint32_t maxInstances = cfg[CFG_MAX_INSTANCES] ? cfg[CFG_MAX_INSTANCES] : 4096;
    uint32_t maxDraws = cfg[CFG_MAX_DRAWS] ? cfg[CFG_MAX_DRAWS] : 512;
    if (inst.size() < static_cast<size_t>(maxInstances) * INSTANCE_STRIDE)
      inst.assign(static_cast<size_t>(maxInstances) * INSTANCE_STRIDE, 0.0f);
    if (draws.size() < static_cast<size_t>(maxDraws) * DRAW_STRIDE)
      draws.assign(static_cast<size_t>(maxDraws) * DRAW_STRIDE, 0u);
    if (events.size() < static_cast<size_t>(128) * EVENT_STRIDE)
      events.assign(static_cast<size_t>(128) * EVENT_STRIDE, 0u);
    std::fill(inst.begin(), inst.end(), 0.0f);
    std::fill(draws.begin(), draws.end(), 0u);
    std::fill(events.begin(), events.end(), 0u);
    std::fill(env.begin(), env.end(), 0.0f);
    std::fill(out.begin(), out.end(), 0u);

    float accent[3];
    accentLinear(fb.accent, accent);
    uint32_t frameInstances = openCount * 4 + 1 + PEDESTAL_COUNT;
    uint32_t total = openCount + frameInstances;
    if (total > maxInstances) {
      // Trim opened panels to what the host buffers can carry.
      uint32_t allowed = (maxInstances > (1 + PEDESTAL_COUNT)) ? (maxInstances - 1 - PEDESTAL_COUNT) / 5 : 0;
      openCount = std::min(openCount, allowed);
      frameInstances = openCount * 4 + 1 + PEDESTAL_COUNT;
      total = openCount + frameInstances;
    }
    const float bg = clampf(1.0f - 0.14f * fb.dimming, 0.25f, 1.0f);
    const bool isAr = fb.mode == MODE_AR || blend == BLEND_ADDITIVE;
    uint32_t glassCursor = 0;
    uint32_t frameCursor = openCount;

    auto writeInstance = [&](uint32_t slot, float px, float py, float pz, float qx, float qy, float qz, float qw,
                             float sx, float sy, float sz, uint32_t color, float param) {
      size_t at = static_cast<size_t>(slot) * INSTANCE_STRIDE;
      inst[at + INST_POS] = px;
      inst[at + INST_POS + 1] = py;
      inst[at + INST_POS + 2] = pz;
      writeColor(&inst[at + INST_COLOR], color);
      inst[at + INST_ROT] = qx;
      inst[at + INST_ROT + 1] = qy;
      inst[at + INST_ROT + 2] = qz;
      inst[at + INST_ROT + 3] = qw;
      inst[at + INST_SCALE] = sx;
      inst[at + INST_SCALE + 1] = sy;
      inst[at + INST_SCALE + 2] = sz;
      inst[at + INST_PARAM] = param;
    };

    uint32_t emitted = 0;
    for (uint32_t i = 0; i < PANEL_POOL && emitted < openCount; ++i) {
      if (!fb.open[i]) continue;
      Spot s = spotOf(fb.mode, i);
      float a = fb.workspaceYaw;
      float cx = s.x * std::cos(a) + s.z * std::sin(a);
      float cz = -s.x * std::sin(a) + s.z * std::cos(a);
      float yaw = s.yaw + a;
      float qy, qw;
      quatYaw(yaw, qy, qw);
      float pulse = 0.9f + 0.1f * std::sin(t * 1.6f + i * 0.7f);
      uint32_t glassColor = packColor(accent[0] * 0.10f * bg, accent[1] * 0.10f * bg, accent[2] * 0.10f * bg, 1.0f);
      uint32_t frameColor = packColor(accent[0] * 0.85f * pulse, accent[1] * 0.85f * pulse, accent[2] * 0.85f * pulse, 1.0f);
      writeInstance(glassCursor++, cx, s.y, cz, 0.0f, qy, 0.0f, qw, s.w, s.h, 1.0f, glassColor, 0.0f);
      float cs = std::cos(yaw), sn = std::sin(yaw);
      float rx = cs, rz = -sn;
      float fx = sn, fz = cs;
      float bar = clampf(s.w * 0.012f, 0.006f, 0.020f);
      auto frameAt = [&](float lx, float ly, float lz) {
        writeInstance(frameCursor++, cx + rx * lx + fx * lz, s.y + ly, cz + rz * lx + fz * lz,
                      0.0f, qy, 0.0f, qw, lx == 0.0f && std::fabs(ly) > s.h * 0.4f ? s.w : bar,
                      ly == 0.0f ? s.h : bar, 1.0f, frameColor, 0.0f);
      };
      frameAt(0.0f, s.h * 0.5f, 0.0f);
      frameAt(0.0f, -s.h * 0.5f, 0.0f);
      frameAt(-s.w * 0.5f, 0.0f, 0.0f);
      frameAt(s.w * 0.5f, 0.0f, 0.0f);
      emitted++;
    }
    // Voice orb glow crystal.
    float orbY = 1.01f + std::sin(t * 1.3f) * 0.012f;
    float orbPulse = 0.5f + 0.5f * std::sin(t * (fb.voice == 3 ? 9.0f : (fb.voice == 1 ? 5.5f : 1.8f)));
    float orbS = 0.16f + 0.06f * orbPulse;
    uint32_t orbColor = packColor(
        clampf(accent[0] * 0.9f + (fb.voice == 1 ? 0.05f : 0.0f), 0.0f, 1.0f),
        clampf(accent[1] * 0.9f + (fb.voice != 0 ? 0.35f : 0.0f), 0.0f, 1.0f),
        clampf(accent[2] * 0.9f + (fb.voice != 0 ? 0.45f : 0.0f), 0.0f, 1.0f), 1.0f);
    writeInstance(frameCursor++, 0.0f, orbY, -1.12f, 0.0f, 0.0f, 0.0f, 1.0f, orbS, orbS, 1.0f, orbColor, orbPulse);
    // Mode pedestals.
    for (uint32_t k = 0; k < PEDESTAL_COUNT; ++k) {
      float ang = (-38.0f + k * 19.0f) * DEG + fb.workspaceYaw;
      float px = 1.72f * std::sin(ang);
      float pz = -1.72f * std::cos(ang);
      bool active = k == fb.mode;
      float bright = active ? 0.9f : 0.25f;
      uint32_t pc = packColor(accent[0] * bright, accent[1] * bright, accent[2] * bright, 1.0f);
      writeInstance(frameCursor++, px, 0.72f, pz, 0.0f, 0.0f, 0.0f, 1.0f,
                    active ? 0.16f : 0.11f, active ? 0.09f : 0.06f, 1.0f, pc, 0.0f);
    }

    // Draw 0: additive glass faces. Draw 1: luminous prism frames, orb and pedestals.
    draws[DRAW_MESH] = 0;
    draws[DRAW_MATERIAL] = 0;
    draws[DRAW_FIRST] = 0;
    draws[DRAW_COUNT] = openCount;
    draws[DRAW_STRIDE + DRAW_MESH] = 0;
    draws[DRAW_STRIDE + DRAW_MATERIAL] = 1;
    draws[DRAW_STRIDE + DRAW_FIRST] = openCount;
    draws[DRAW_STRIDE + DRAW_COUNT] = frameInstances;

    out[OUT_DRAWS] = 2;
    out[OUT_INSTANCES] = total;
    out[OUT_EVENTS] = 0;
    out[OUT_MESH_REV] = 1;
    out[OUT_MESH_COUNT] = 1;
    out[OUT_MATERIAL_REV] = 1;
    out[OUT_MATERIAL_COUNT] = 2;
    out[OUT_ENTITIES] = total;
    out[OUT_CULLED] = 0;
    out[OUT_TRIANGLES] = total * 2;
    out[OUT_STREAM_REV] = 0;
    // env: pure black in AR additive optics, midnight horizon in VR/desktop preview.
    env[ENV_EXPOSURE] = 1.0f;
    env[ENV_SUN_DIR] = -0.35f; env[ENV_SUN_DIR + 1] = -0.82f; env[ENV_SUN_DIR + 2] = -0.45f;
    env[ENV_LAMP] = 0.0f; env[ENV_LAMP + 1] = orbY; env[ENV_LAMP + 2] = -1.12f;
    env[ENV_LAMP_REACH] = 4.0f;
    env[ENV_LAMP_COLOR] = accent[0] * 0.8f; env[ENV_LAMP_COLOR + 1] = accent[1] * 0.8f; env[ENV_LAMP_COLOR + 2] = accent[2] * 0.8f;
    if (!isAr) {
      float mood = fb.mode == 1 ? 0.6f : (fb.mode == 2 ? 1.15f : (fb.mode == 4 ? 0.9f : 1.0f));
      float s = bg * mood;
      env[ENV_SUN_COLOR] = 1.25f * std::max(bg, 0.35f);
      env[ENV_SUN_COLOR + 1] = 1.05f * std::max(bg, 0.35f);
      env[ENV_SUN_COLOR + 2] = 1.10f * std::max(bg, 0.35f);
      env[ENV_SKY_TOP] = 0.012f * s; env[ENV_SKY_TOP + 1] = 0.018f * s; env[ENV_SKY_TOP + 2] = 0.055f * s;
      env[ENV_SKY_HORIZON] = 0.26f * s; env[ENV_SKY_HORIZON + 1] = 0.045f * s; env[ENV_SKY_HORIZON + 2] = 0.075f * s;
      env[ENV_SKY_GROUND] = 0.010f * s; env[ENV_SKY_GROUND + 1] = 0.010f * s; env[ENV_SKY_GROUND + 2] = 0.022f * s;
      env[ENV_FOG_START] = 7.0f;
      env[ENV_FOG_END] = 52.0f;
    }
    hasFallbackFrame = true;
  }
};

} // namespace

// ── JNI entry points (class com.bloodaura.bloodxr.BloodXrEngineBridge) ────────────────────────

extern "C" {

JNIEXPORT jlong JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeCreate(JNIEnv *env, jclass, jstring libraryPath) {
  auto *host = new Host();
  const char *path = "libblood_aura_xr.so";
  std::string chosen;
  if (libraryPath != nullptr) {
    const char *utf = env->GetStringUTFChars(libraryPath, nullptr);
    if (utf != nullptr) {
      chosen = utf;
      env->ReleaseStringUTFChars(libraryPath, utf);
      if (!chosen.empty()) path = chosen.c_str();
    }
  }
  host->loadLibrary(path);
  return reinterpret_cast<jlong>(host);
}

JNIEXPORT void JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeDestroy(JNIEnv *, jclass, jlong handle) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return;
  {
    std::lock_guard<std::mutex> lock(host->mutex);
    host->unload();
  }
  delete host;
}

JNIEXPORT jboolean JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeHasNativeLibrary(JNIEnv *, jclass, jlong handle) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return JNI_FALSE;
  std::lock_guard<std::mutex> lock(host->mutex);
  return host->native ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeConfig(JNIEnv *env, jclass, jlong handle, jintArray out) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || !out) return 0;
  std::lock_guard<std::mutex> lock(host->mutex);
  jsize len = env->GetArrayLength(out);
  jint tmp[CFG_WORDS] = {};
  for (uint32_t i = 0; i < CFG_WORDS && static_cast<jsize>(i) < len; ++i) tmp[i] = static_cast<jint>(host->cfg[i]);
  env->SetIntArrayRegion(out, 0, std::min<jsize>(len, static_cast<jsize>(CFG_WORDS)), tmp);
  return static_cast<jint>(std::min<jsize>(len, static_cast<jsize>(CFG_WORDS)));
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeConfigure(
    JNIEnv *, jclass, jlong handle, jint refreshHz, jint mode, jint blend, jint eyeWidth, jint eyeHeight) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  host->refreshHz = refreshHz > 0 ? static_cast<float>(refreshHz) : 120.0f;
  host->mode = static_cast<uint32_t>(mode);
  host->blend = static_cast<uint32_t>(blend);
  host->eyeWidth = static_cast<uint32_t>(std::max(eyeWidth, 0));
  host->eyeHeight = static_cast<uint32_t>(std::max(eyeHeight, 0));
  host->syncHeader();
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeSetFrameTime(
    JNIEnv *, jclass, jlong handle, jfloat timeSeconds, jfloat dtSeconds) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  host->time = timeSeconds;
  host->dt = dtSeconds;
  host->syncHeader();
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeSetHead(
    JNIEnv *env, jclass, jlong handle, jfloatArray pose) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || !pose || env->GetArrayLength(pose) < 7) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  env->GetFloatArrayRegion(pose, 0, 7, host->headPose);
  host->syncHeadToInput();
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeSetEye(
    JNIEnv *env, jclass, jlong handle, jint eye, jfloatArray view, jfloatArray proj) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || eye < 0 || eye > 1) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  if (view && env->GetArrayLength(view) >= 16) env->GetFloatArrayRegion(view, 0, 16, host->eyeView[eye]);
  if (proj && env->GetArrayLength(proj) >= 16) env->GetFloatArrayRegion(proj, 0, 16, host->eyeProj[eye]);
  host->syncEyesToInput();
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeSetHand(
    JNIEnv *env, jclass, jlong handle, jint hand, jint kind, jint tracked, jint buttons, jfloat trigger, jfloat squeeze,
    jfloat stickX, jfloat stickY, jfloatArray gripPose, jfloatArray aimPose, jfloatArray joints) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || hand < 0 || hand > 1) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  size_t at = IN_HANDS + static_cast<size_t>(hand) * HAND_STRIDE;
  host->input[at + HAND_KIND] = static_cast<float>(kind);
  host->input[at + HAND_TRACKED] = static_cast<float>(tracked);
  host->input[at + HAND_BUTTONS] = static_cast<float>(buttons);
  host->input[at + HAND_TOUCHES] = 0.0f;
  host->input[at + HAND_TRIGGER] = trigger;
  host->input[at + HAND_SQUEEZE] = squeeze;
  host->input[at + HAND_STICK_X] = stickX;
  host->input[at + HAND_STICK_Y] = stickY;
  if (gripPose && env->GetArrayLength(gripPose) >= 7) env->GetFloatArrayRegion(gripPose, 0, 7, &host->input[at + HAND_GRIP]);
  if (aimPose && env->GetArrayLength(aimPose) >= 7) env->GetFloatArrayRegion(aimPose, 0, 7, &host->input[at + HAND_AIM]);
  // XREAL Aura tracks 26 joints; bxr.abi v1 carries the first 25 in WebXR order.
  size_t jointWords = JOINT_COUNT * JOINT_STRIDE;
  for (size_t k = 0; k < jointWords; ++k) host->input[at + HAND_JOINTS + k] = 0.0f;
  if (joints && (tracked & TRACKED_JOINTS)) {
    jsize len = env->GetArrayLength(joints);
    size_t copyWords = std::min<size_t>(static_cast<size_t>(len), jointWords);
    if (static_cast<size_t>(len) >= static_cast<size_t>(26) * JOINT_STRIDE) copyWords = jointWords; // 26-joint source maps to first 25 contract joints
    if (copyWords > 0) env->GetFloatArrayRegion(joints, 0, static_cast<jsize>(copyWords), &host->input[at + HAND_JOINTS]);
  }
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeStep(
    JNIEnv *env, jclass, jlong handle, jintArray outArr, jfloatArray instArr, jintArray drawsArr, jintArray eventsArr,
    jfloatArray envArr) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  int status = 0;
  if (host->native) {
    host->syncTelemetry();
    host->frame(host->handle, host->input.data(), host->input.size(), host->out.data(), host->out.size(),
                host->inst.data(), host->inst.size(), host->draws.data(), host->draws.size(),
                host->events.data(), host->events.size(), host->env.data(), host->env.size());
    if (host->trapped && host->trapped() != 0) {
      LOGE("Blood XR frame trapped: %s", host->why ? host->why() : "");
      status = -2;
    }
  } else {
    host->fallbackStep();
  }
  auto copyU32 = [&](jintArray arr, const std::vector<uint32_t> &src) {
    if (!arr) return;
    jsize len = env->GetArrayLength(arr);
    jsize n = std::min<jsize>(len, static_cast<jsize>(src.size()));
    if (n > 0) {
      std::vector<jint> tmp(static_cast<size_t>(n));
      for (jsize i = 0; i < n; ++i) tmp[i] = static_cast<jint>(src[i]);
      env->SetIntArrayRegion(arr, 0, n, tmp.data());
    }
  };
  auto copyF32 = [&](jfloatArray arr, const std::vector<float> &src) {
    if (!arr) return;
    jsize len = env->GetArrayLength(arr);
    jsize n = std::min<jsize>(len, static_cast<jsize>(src.size()));
    if (n > 0) env->SetFloatArrayRegion(arr, 0, n, src.data());
  };
  copyU32(outArr, host->out);
  copyF32(instArr, host->inst);
  copyU32(drawsArr, host->draws);
  copyU32(eventsArr, host->events);
  copyF32(envArr, host->env);
  return status;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeMeshInfo(
    JNIEnv *env, jclass, jlong handle, jint id, jintArray out) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || !out) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  jsize len = env->GetArrayLength(out);
  if (len < 0) return -1;
  uint32_t info[MESH_INFO_WORDS] = {};
  if (host->native) {
    host->meshInfo(host->handle, static_cast<uint32_t>(id), info, MESH_INFO_WORDS);
  } else if (id == 0) {
    info[0] = 4; info[1] = 6; info[2] = 1;
  }
  jint tmp[MESH_INFO_WORDS];
  for (uint32_t i = 0; i < MESH_INFO_WORDS; ++i) tmp[i] = static_cast<jint>(info[i]);
  env->SetIntArrayRegion(out, 0, std::min<jsize>(len, MESH_INFO_WORDS), tmp);
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeCopyMesh(
    JNIEnv *env, jclass, jlong handle, jint id, jfloatArray verts, jintArray indices) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  jsize vlen = verts ? env->GetArrayLength(verts) : 0;
  jsize ilen = indices ? env->GetArrayLength(indices) : 0;
  if (host->native) {
    jfloat *vp = vlen > 0 ? env->GetFloatArrayElements(verts, nullptr) : nullptr;
    jint *ip = ilen > 0 ? env->GetIntArrayElements(indices, nullptr) : nullptr;
    host->copyMesh(host->handle, static_cast<uint32_t>(id), vp, static_cast<size_t>(vlen),
                   reinterpret_cast<uint32_t *>(ip), static_cast<size_t>(ilen));
    if (vp) env->ReleaseFloatArrayElements(verts, vp, 0);
    if (ip) env->ReleaseIntArrayElements(indices, ip, 0);
    return 0;
  }
  if (id != 0) return 0;
  std::vector<float> tv(static_cast<size_t>(vlen));
  std::vector<uint32_t> ti(static_cast<size_t>(ilen));
  host->fillFallbackMesh(tv.data(), tv.size(), ti.data(), ti.size());
  if (vlen > 0) env->SetFloatArrayRegion(verts, 0, vlen, tv.data());
  if (ilen > 0) {
    std::vector<jint> tmp(static_cast<size_t>(ilen));
    for (jsize i = 0; i < ilen; ++i) tmp[i] = static_cast<jint>(ti[i]);
    env->SetIntArrayRegion(indices, 0, ilen, tmp.data());
  }
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeCopyMaterials(
    JNIEnv *env, jclass, jlong handle, jfloatArray out) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || !out) return -1;
  std::lock_guard<std::mutex> lock(host->mutex);
  jsize len = env->GetArrayLength(out);
  std::vector<float> tmp(static_cast<size_t>(len), 0.0f);
  if (host->native) {
    host->copyMaterials(host->handle, tmp.data(), tmp.size());
  } else {
    host->fillFallbackMaterials(tmp.data(), tmp.size());
  }
  if (len > 0) env->SetFloatArrayRegion(out, 0, len, tmp.data());
  return 0;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeCommand(
    JNIEnv *, jclass, jlong handle, jint op, jint a, jint b, jfloat x, jfloat y, jfloat z) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return 1;
  std::lock_guard<std::mutex> lock(host->mutex);
  if (host->native) {
    if (!host->command) return 1;
    return static_cast<jint>(host->command(host->handle, static_cast<uint32_t>(op), static_cast<uint32_t>(a),
                                           static_cast<uint32_t>(b), x, y, z));
  }
  return static_cast<jint>(host->fbCommand(static_cast<uint32_t>(op), static_cast<uint32_t>(a),
                                          static_cast<uint32_t>(b), x, y, z));
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeApplyCommand(
    JNIEnv *env, jclass, jlong handle, jstring command, jintArray outStatus) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || !command) return 1;
  std::lock_guard<std::mutex> lock(host->mutex);
  const char *utf = env->GetStringUTFChars(command, nullptr);
  if (!utf) return 1;
  std::string text(utf);
  env->ReleaseStringUTFChars(command, utf);
  uint32_t code = 1;
  if (host->native) {
    if (host->applyCommand) {
      code = host->applyCommand(host->handle, reinterpret_cast<uint8_t *>(text.data()), text.size(),
                                host->status.data(), host->status.size());
    }
    if (host->state) host->state(host->handle, host->status.data(), host->status.size());
  } else {
    code = host->fbTextCommand(text);
    host->fillFallbackStatus(host->status.data(), host->status.size());
  }
  if (outStatus) {
    jsize len = env->GetArrayLength(outStatus);
    jsize n = std::min<jsize>(len, static_cast<jsize>(host->status.size()));
    std::vector<jint> tmp(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) tmp[i] = static_cast<jint>(host->status[i]);
    if (n > 0) env->SetIntArrayRegion(outStatus, 0, n, tmp.data());
  }
  return static_cast<jint>(code);
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeState(
    JNIEnv *env, jclass, jlong handle, jintArray outStatus) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host) return 0;
  std::lock_guard<std::mutex> lock(host->mutex);
  uint32_t written = 0;
  if (host->native) {
    if (host->state) written = host->state(host->handle, host->status.data(), host->status.size());
  } else {
    host->fillFallbackStatus(host->status.data(), host->status.size());
    written = 16;
  }
  if (outStatus) {
    jsize len = env->GetArrayLength(outStatus);
    jsize n = std::min<jsize>(len, static_cast<jsize>(std::min<size_t>(written ? written : 16u, host->status.size())));
    std::vector<jint> tmp(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) tmp[i] = static_cast<jint>(host->status[i]);
    if (n > 0) env->SetIntArrayRegion(outStatus, 0, n, tmp.data());
  }
  return static_cast<jint>(written);
}

JNIEXPORT jint JNICALL Java_com_bloodaura_bloodxr_BloodXrEngineBridge_nativeTool(
    JNIEnv *env, jclass, jlong handle, jstring name, jfloatArray args, jintArray outStatus) {
  auto *host = reinterpret_cast<Host *>(handle);
  if (!host || !name) return 1;
  std::lock_guard<std::mutex> lock(host->mutex);
  const char *utf = env->GetStringUTFChars(name, nullptr);
  if (!utf) return 1;
  std::string toolName(utf);
  env->ReleaseStringUTFChars(name, utf);
  jsize argCount = args ? env->GetArrayLength(args) : 0;
  std::vector<float> floatArgs(static_cast<size_t>(argCount), 0.0f);
  if (argCount > 0) env->GetFloatArrayRegion(args, 0, argCount, floatArgs.data());
  uint32_t code = 1;
  if (host->native && host->tool) {
    code = host->tool(host->handle, reinterpret_cast<uint8_t *>(toolName.data()), toolName.size(),
                      floatArgs.data(), floatArgs.size(), host->status.data(), host->status.size());
  } else {
    // Map tool names onto the fallback text commands.
    std::string mapped;
    auto num = [&](size_t i, const char *def) -> std::string {
      if (i >= floatArgs.size()) return def;
      char buf[48];
      std::snprintf(buf, sizeof(buf), "%.6g", floatArgs[i]);
      return buf;
    };
    if (toolName == "set_mode" || toolName == "switch_mode") mapped = "mode " + num(0, "0");
    else if (toolName == "open_panel" || toolName == "add_panel" || toolName == "open_app") mapped = "open_panel";
    else if (toolName == "close_panel" || toolName == "close_app") mapped = "close_panel " + num(0, "last");
    else if (toolName == "set_curvature" || toolName == "arrange_workspace") mapped = "curvature " + num(0, "24");
    else if (toolName == "set_dimming" || toolName == "set_electrochromic_dimming") mapped = "dimming " + num(0, "2");
    else if (toolName == "set_accent" || toolName == "customize_theme" || toolName == "mutate_xr_scene") {
      char hex[32];
      uint32_t v = floatArgs.empty() || floatArgs[0] < 0 ? 0xff3b5c : static_cast<uint32_t>(floatArgs[0]);
      std::snprintf(hex, sizeof(hex), "accent #%06x", v & 0xffffffu);
      mapped = hex;
    } else if (toolName == "set_voice" || toolName == "voice_state" || toolName == "set_voice_persona") mapped = "voice " + num(0, "0");
    else if (toolName == "recenter" || toolName == "recenter_space") mapped = "recenter";
    else if (toolName == "set_panel_count" || toolName == "panels") mapped = "panels " + num(0, "8");
    else if (toolName == "set_ambient" || toolName == "ambient_particles") mapped = "ambient " + num(0, "1");
    else if (toolName == "toggle_voice") mapped = "toggle_voice";
    else if (toolName == "focus_panel" || toolName == "focus_window") mapped = "focus " + num(0, "0");
    else mapped = toolName;
    code = host->fbTextCommand(mapped);
    host->fillFallbackStatus(host->status.data(), host->status.size());
  }
  if (outStatus) {
    jsize len = env->GetArrayLength(outStatus);
    jsize n = std::min<jsize>(len, static_cast<jsize>(host->status.size()));
    std::vector<jint> tmp(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) tmp[i] = static_cast<jint>(host->status[i]);
    if (n > 0) env->SetIntArrayRegion(outStatus, 0, n, tmp.data());
  }
  return static_cast<jint>(code);
}

} // extern "C"
