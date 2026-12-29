// Plays a world to an OpenXR headset on a Linux computer and saves what each eye was shown, side by side.
// Exits with 77 when there are no graphics here.
//
//   node tools/android-worlds.mjs --desktop /tmp/worlds
//   cd android/native-bloodxr/src/main/cpp
//   g++ -std=c++20 -I. ../../test/cpp/headset_preview.cpp render/world_module.cpp render/world_renderer.cpp
//     render/xr_headset.cpp -o /tmp/headset_preview -lEGL -lGLESv2 -ldl -lopenxr_loader
//   /tmp/headset_preview /tmp/worlds/libworld_aura_zen.so /tmp/eyes.ppm 200
//
// Monado can stand in for a headset: point XR_RUNTIME_JSON at its openxr_monado.json, and set
// XRT_COMPOSITOR_NULL=1 SIMULATED_ENABLE=1 SIMULATED_LEFT=simple SIMULATED_RIGHT=simple.
#include <EGL/egl.h>
#include <EGL/eglext.h>

#include <charconv>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <system_error>
#include <thread>
#include <vector>

#include "render/world_module.hpp"
#include "render/world_renderer.hpp"
#include "render/xr_headset.hpp"

using namespace aura::render;

namespace {
constexpr int kMaxTurns = 20000;

int fail(const std::string &what) {
  std::fprintf(stderr, "%s\n", what.c_str());
  return 1;
}

std::string gl_code(GLenum code) {
  char text[16];
  std::snprintf(text, sizeof text, "0x%04X", code);
  return text;
}

bool parse_frames(const char *text, int &frames) {
  const char *end = text + std::strlen(text);
  int value = 0;
  const auto parsed = std::from_chars(text, end, value);
  if (text == end || parsed.ec != std::errc() || parsed.ptr != end || value < 1 || value > kMaxTurns) return false;
  frames = value;
  return true;
}

bool capture_eye(const XrHeadset &headset, uint32_t eye, int frame, std::vector<unsigned char> &pixels, std::string &why) {
  const int width = headset.width(), height = headset.height();
  const std::string where = "Incomplete eye capture at frame " + std::to_string(frame) + ", eye " + std::to_string(eye);
  if (width <= 0 || height <= 0) {
    why = where + ": invalid size " + std::to_string(width) + "x" + std::to_string(height);
    return false;
  }
  const GLuint shown = headset.picture(eye);
  if (!shown) {
    why = where + ": no picture was drawn";
    return false;
  }
  GLuint framebuffer = 0;
  glGenFramebuffers(1, &framebuffer);
  if (!framebuffer) {
    why = where + ": could not create a framebuffer";
    return false;
  }
  glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
  glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, shown, 0);
  const GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
  if (status != GL_FRAMEBUFFER_COMPLETE) {
    why = where + ": framebuffer incomplete (" + gl_code(status) + ")";
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDeleteFramebuffers(1, &framebuffer);
    return false;
  }
  if (const GLenum error = glGetError(); error != GL_NO_ERROR) {
    why = where + ": framebuffer setup failed (GL error " + gl_code(error) + ")";
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDeleteFramebuffers(1, &framebuffer);
    return false;
  }
  pixels.assign(size_t(width) * size_t(height) * 4, 0);
  glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
  const GLenum error = glGetError();
  glBindFramebuffer(GL_FRAMEBUFFER, 0);
  glDeleteFramebuffers(1, &framebuffer);
  if (error != GL_NO_ERROR) {
    pixels.clear();
    why = where + ": glReadPixels failed (GL error " + gl_code(error) + ")";
    return false;
  }
  return true;
}
}  // namespace

int main(int count, char **args) {
  if (count < 4) return fail("headset_preview <lib> <out.ppm> <frames>");
  int frames = 0;
  if (!parse_frames(args[3], frames))
    return fail("Invalid frame count '" + std::string(args[3]) + "' (expected an integer from 1 to " + std::to_string(kMaxTurns) + ")");
  Graphics gl;
  const auto display_of = reinterpret_cast<PFNEGLGETPLATFORMDISPLAYEXTPROC>(eglGetProcAddress("eglGetPlatformDisplayEXT"));
  gl.display = display_of(EGL_PLATFORM_SURFACELESS_MESA, EGL_DEFAULT_DISPLAY, nullptr);
  if (!eglInitialize(gl.display, nullptr, nullptr)) return 77;
  eglBindAPI(EGL_OPENGL_ES_API);
  const EGLint wanted[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, 0, EGL_NONE};
  const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
  EGLint found = 0;
  eglChooseConfig(gl.display, wanted, &gl.config, 1, &found);
  gl.context = eglCreateContext(gl.display, gl.config, EGL_NO_CONTEXT, version);
  if (!eglMakeCurrent(gl.display, EGL_NO_SURFACE, EGL_NO_SURFACE, gl.context)) return 77;

  std::string problem;
  auto world = WorldModule::open(args[1], problem);
  if (!world) return fail(problem);
  WorldRenderer renderer;
  if (!renderer.create()) return fail(renderer.error());
  XrHeadset headset;
  if (!headset.start(gl, *world)) return fail(headset.error());
  int drawn = 0;
  bool left = false;
  std::vector<unsigned char> pixels[2];
  for (int turn = 0; turn < kMaxTurns && !left; turn++) {
    switch (headset.step(*world, renderer)) {
      case XrHeadset::Step::kWaiting: std::this_thread::sleep_for(std::chrono::milliseconds(5)); break;
      case XrHeadset::Step::kLeft: left = true; break;
      case XrHeadset::Step::kFailed: return fail(headset.error());
      case XrHeadset::Step::kFrame: {
        const uint32_t skipped = renderer.stats().skipped;
        const GLenum gl_error = glGetError();
        if (skipped != 0 || gl_error != GL_NO_ERROR) {
          return fail("Draw check failed at frame " + std::to_string(drawn + 1) + ": skipped draws=" +
                      std::to_string(skipped) + ", GL error=" + gl_code(gl_error));
        }
        if (++drawn == frames / 2) headset.recenter();
        if (drawn != frames) break;
        bool captured[2] = {false, false};
        std::string why;
        for (uint32_t eye = 0; eye < 2; eye++) {
          if (!capture_eye(headset, eye, drawn, pixels[eye], why)) return fail(why);
          captured[eye] = true;
        }
        const size_t expected = size_t(headset.width()) * size_t(headset.height()) * 4;
        if (!captured[0] || !captured[1] || pixels[0].size() != expected || pixels[1].size() != expected) {
          return fail("Incomplete eye capture at frame " + std::to_string(drawn) + ": expected both eyes to have " +
                      std::to_string(expected) + " bytes");
        }
        headset.leave();
        break;
      }
    }
  }
  if (!left || drawn < frames) return fail("The headset never " + std::string(left ? "showed enough" : "let go"));
  const float *in = world->input();
  std::printf("{\"frames\":%d,\"width\":%d,\"height\":%d,\"mode\":%g,\"blend\":%g,\"headY\":%.3f,\"hands\":[%g,%g],\"tracked\":[%g,%g],\"draws\":%u,\"skipped\":%u,\"glError\":%u}\n",
              drawn, headset.width(), headset.height(), in[IN_MODE], in[IN_BLEND], in[IN_HEAD + 1], in[IN_HANDS + HAND_KIND],
              in[IN_HANDS + HAND_STRIDE + HAND_KIND], in[IN_HANDS + HAND_TRACKED], in[IN_HANDS + HAND_STRIDE + HAND_TRACKED],
              renderer.stats().draws, renderer.stats().skipped, glGetError());
  FILE *out = std::fopen(args[2], "wb");
  if (!out) return fail(std::string("can't write ") + args[2]);
  const int width = headset.width(), height = headset.height();
  std::fprintf(out, "P6\n%d %d\n255\n", width * 2, height);
  for (int y = height - 1; y >= 0; y--)
    for (const auto &eye : pixels)
      for (int x = 0; x < width; x++) std::fwrite(&eye[(size_t(y) * width + x) * 4], 1, 3, out);
  std::fclose(out);
  headset.stop(*world);
}
