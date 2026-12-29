#ifdef __ANDROID__
#define XR_USE_PLATFORM_ANDROID
#else
#define XR_USE_PLATFORM_EGL
#endif
#define XR_USE_GRAPHICS_API_OPENGL_ES
#include "xr_headset.hpp"

#include <EGL/eglext.h>
#include <GLES2/gl2ext.h>
#include <openxr/openxr_platform.h>

#include <algorithm>
#include <cmath>
#include <cstring>

#include "world_module.hpp"
#include "world_renderer.hpp"

namespace aura::render {
namespace {

constexpr float kNear = 0.05f;
constexpr float kFar = 2000;
/** Where the floor is when the headset only knows where the head was. */
constexpr float kEyeHeight = 1.6f;
constexpr double kLongestStep = 0.1;
/** A button reads as pressed above the first and stays so until it falls below the second. */
constexpr float kPress = 0.6f, kLetGo = 0.4f;
/** Metres between the tips of thumb and index finger. */
constexpr float kPinch = 0.016f, kOpen = 0.03f;
constexpr GLenum kSrgbWrites = 0x8DB9;  // GL_FRAMEBUFFER_SRGB_EXT
constexpr XrPosef kNowhere{{0, 0, 0, 1}, {0, 0, 0}};

XrVector3f turned(const XrQuaternionf &q, const XrVector3f &v) {
  const float tx = 2 * (q.y * v.z - q.z * v.y), ty = 2 * (q.z * v.x - q.x * v.z), tz = 2 * (q.x * v.y - q.y * v.x);
  return {v.x + q.w * tx + q.y * tz - q.z * ty, v.y + q.w * ty + q.z * tx - q.x * tz, v.z + q.w * tz + q.x * ty - q.y * tx};
}

XrQuaternionf times(const XrQuaternionf &a, const XrQuaternionf &b) {
  return {
      a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
      a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
      a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
      a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
  };
}

/** The way someone faces, whatever they look up or down at. */
float heading(const XrQuaternionf &q) {
  const XrVector3f ahead = turned(q, {0, 0, -1});
  return std::atan2(-ahead.x, -ahead.z);
}

XrQuaternionf facing(float yaw, float pitch = 0) {
  const float sy = std::sin(yaw / 2), cy = std::cos(yaw / 2), sx = std::sin(pitch / 2), cx = std::cos(pitch / 2);
  return {cy * sx, sy * cx, -sy * sx, cy * cx};
}

float between(const XrVector3f &a, const XrVector3f &b) {
  return std::sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) + (a.z - b.z) * (a.z - b.z));
}

bool held(float amount, bool before) { return amount > (before ? kLetGo : kPress); }

constexpr XrSpaceLocationFlags kPlaced = XR_SPACE_LOCATION_POSITION_VALID_BIT | XR_SPACE_LOCATION_ORIENTATION_VALID_BIT;

bool has(const char *list, const char *name) {
  if (!list) return false;
  const size_t length = std::strlen(name);
  for (const char *at = list; (at = std::strstr(at, name)); at += length) {
    if ((at == list || at[-1] == ' ') && (at[length] == ' ' || !at[length])) return true;
  }
  return false;
}

}  // namespace

void write_pose(float *out, const XrPosef &pose) {
  out[0] = pose.position.x; out[1] = pose.position.y; out[2] = pose.position.z;
  out[3] = pose.orientation.x; out[4] = pose.orientation.y; out[5] = pose.orientation.z; out[6] = pose.orientation.w;
}

void write_eye(float *view, const XrPosef &pose, const XrFovf &fov) {
  const XrVector3f axes[3] = {turned(pose.orientation, {1, 0, 0}), turned(pose.orientation, {0, 1, 0}), turned(pose.orientation, {0, 0, 1})};
  const XrVector3f &p = pose.position;
  for (int i = 0; i < 3; i++) {
    view[i] = axes[i].x;
    view[4 + i] = axes[i].y;
    view[8 + i] = axes[i].z;
    view[12 + i] = -(axes[i].x * p.x + axes[i].y * p.y + axes[i].z * p.z);
  }
  view[3] = view[7] = view[11] = 0;
  view[15] = 1;

  const float l = std::tan(fov.angleLeft), r = std::tan(fov.angleRight), d = std::tan(fov.angleDown), u = std::tan(fov.angleUp);
  float *projection = view + 16;
  std::fill(projection, projection + 16, 0.0f);
  projection[0] = 2 / (r - l);
  projection[5] = 2 / (u - d);
  projection[8] = (r + l) / (r - l);
  projection[9] = (u + d) / (u - d);
  projection[10] = -(kFar + kNear) / (kFar - kNear);
  projection[11] = -1;
  projection[14] = -2 * kFar * kNear / (kFar - kNear);
}

XrPosef point_from(const XrVector3f &knuckle, const XrPosef &head, bool left) {
  const XrVector3f side = turned(facing(heading(head.orientation)), {left ? -0.17f : 0.17f, -0.22f, 0});
  const float x = knuckle.x - head.position.x - side.x, y = knuckle.y - head.position.y - side.y, z = knuckle.z - head.position.z - side.z;
  return {facing(std::atan2(-x, -z), std::atan2(y, std::sqrt(x * x + z * z))), knuckle};
}

XrHeadset::~XrHeadset() { close(); }

bool XrHeadset::ok(XrResult result, const char *what) {
  if (XR_SUCCEEDED(result)) return true;
  char name[XR_MAX_RESULT_STRING_SIZE] = "?";
  if (instance_) xrResultToString(instance_, result, name);
  else std::snprintf(name, sizeof name, "%d", static_cast<int>(result));
  error_ = std::string(what) + ": " + name;
  return false;
}

// ── Starting ────────────────────────────────────────────────────────────────────────────────────────

bool XrHeadset::start(const Graphics &graphics, WorldModule &world) {
  error_.clear();
  if (!make_instance(graphics) || !make_session(graphics) || !make_space() || !make_actions() || !make_eyes()) {
    const std::string why = error_;
    close();
    error_ = why;
    return false;
  }
  before_.assign(world.input(), world.input() + IN_WORDS);
  // Nothing may be left held from the flat picture.
  std::fill(world.input() + IN_HANDS, world.input() + IN_CHOICES, 0.0f);
  return true;
}

bool XrHeadset::make_instance(const Graphics &graphics) {
#ifdef __ANDROID__
  PFN_xrInitializeLoaderKHR initialize = nullptr;
  if (!ok(xrGetInstanceProcAddr(XR_NULL_HANDLE, "xrInitializeLoaderKHR", reinterpret_cast<PFN_xrVoidFunction *>(&initialize)), "No OpenXR")) return false;
  XrLoaderInitInfoAndroidKHR loader{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR, nullptr, graphics.vm, graphics.activity};
  if (!ok(initialize(reinterpret_cast<const XrLoaderInitInfoBaseHeaderKHR *>(&loader)), "No OpenXR")) return false;
  XrInstanceCreateInfoAndroidKHR android{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR, nullptr, graphics.vm, graphics.activity};
  const void *next = &android;
  std::vector<const char *> names{XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME, XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME};
#else
  (void)graphics;
  const void *next = nullptr;
  std::vector<const char *> names{XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME, XR_MNDX_EGL_ENABLE_EXTENSION_NAME};
#endif
  uint32_t count = 0;
  if (!ok(xrEnumerateInstanceExtensionProperties(nullptr, 0, &count, nullptr), "No headset software")) return false;
  std::vector<XrExtensionProperties> known(count, {XR_TYPE_EXTENSION_PROPERTIES});
  if (!ok(xrEnumerateInstanceExtensionProperties(nullptr, count, &count, known.data()), "No headset software")) return false;
  const auto offers = [&](const char *name) {
    return std::any_of(known.begin(), known.end(), [&](const XrExtensionProperties &e) { return !std::strcmp(e.extensionName, name); });
  };
  for (const char *name : names) {
    if (offers(name)) continue;
    error_ = std::string("The headset has no ") + name;
    return false;
  }
  const auto add = [&](const char *name) {
    if (!offers(name)) return false;
    names.push_back(name);
    return true;
  };
  has_hands_ = add(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
  has_hand_interaction_ = add(XR_EXT_HAND_INTERACTION_EXTENSION_NAME);
  has_local_floor_ = add(XR_EXT_LOCAL_FLOOR_EXTENSION_NAME);

  XrInstanceCreateInfo info{XR_TYPE_INSTANCE_CREATE_INFO};
  info.next = next;
  std::strcpy(info.applicationInfo.applicationName, "Blood Aura");
  std::strcpy(info.applicationInfo.engineName, "Blood XR");
  info.applicationInfo.apiVersion = XR_MAKE_VERSION(1, 0, 0);
  info.enabledExtensionCount = static_cast<uint32_t>(names.size());
  info.enabledExtensionNames = names.data();
  return ok(xrCreateInstance(&info, &instance_), "The headset software did not start");
}

bool XrHeadset::make_session(const Graphics &graphics) {
  XrSystemGetInfo wanted{XR_TYPE_SYSTEM_GET_INFO};
  wanted.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
  if (!ok(xrGetSystem(instance_, &wanted, &system_), "No headset")) return false;

  // The runtime insists on being asked, even by someone who knows the answer is met.
  PFN_xrGetOpenGLESGraphicsRequirementsKHR requirements_of = nullptr;
  XrGraphicsRequirementsOpenGLESKHR requirements{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
  if (!ok(xrGetInstanceProcAddr(instance_, "xrGetOpenGLESGraphicsRequirementsKHR", reinterpret_cast<PFN_xrVoidFunction *>(&requirements_of)), "No OpenGL ES") ||
      !ok(requirements_of(instance_, system_, &requirements), "No OpenGL ES")) return false;

  if (has_hands_) {
    XrSystemHandTrackingPropertiesEXT hands{XR_TYPE_SYSTEM_HAND_TRACKING_PROPERTIES_EXT};
    XrSystemProperties properties{XR_TYPE_SYSTEM_PROPERTIES};
    properties.next = &hands;
    has_hands_ = XR_SUCCEEDED(xrGetSystemProperties(instance_, system_, &properties)) && hands.supportsHandTracking;
  }

#ifdef __ANDROID__
  XrGraphicsBindingOpenGLESAndroidKHR binding{XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR};
#else
  XrGraphicsBindingEGLMNDX binding{XR_TYPE_GRAPHICS_BINDING_EGL_MNDX};
  binding.getProcAddress = &eglGetProcAddress;
#endif
  binding.display = graphics.display;
  binding.config = graphics.config;
  binding.context = graphics.context;
  XrSessionCreateInfo info{XR_TYPE_SESSION_CREATE_INFO};
  info.next = &binding;
  info.systemId = system_;
  if (!ok(xrCreateSession(instance_, &info, &session_), "The headset did not let the app in")) return false;

  // The headset lists what suits it best first: see-through glasses add light to the room.
  XrEnvironmentBlendMode modes[8];
  uint32_t count = 0;
  if (!ok(xrEnumerateEnvironmentBlendModes(instance_, system_, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, 8, &count, modes), "No picture")) return false;
  blend_ = count ? modes[0] : XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
  return true;
}

bool XrHeadset::make_space() {
  XrReferenceSpaceType types[16];
  uint32_t count = 0;
  if (!ok(xrEnumerateReferenceSpaces(session_, 16, &count, types), "No space to stand in")) return false;
  const auto offers = [&](XrReferenceSpaceType type) { return std::find(types, types + count, type) != types + count; };
  origin_ = kNowhere;
  if (has_local_floor_ && offers(XR_REFERENCE_SPACE_TYPE_LOCAL_FLOOR_EXT)) {
    base_type_ = XR_REFERENCE_SPACE_TYPE_LOCAL_FLOOR_EXT;
  } else {
    base_type_ = XR_REFERENCE_SPACE_TYPE_LOCAL;
    origin_.position.y = -kEyeHeight;
  }
  XrReferenceSpaceCreateInfo info{XR_TYPE_REFERENCE_SPACE_CREATE_INFO, nullptr, base_type_, origin_};
  if (!ok(xrCreateReferenceSpace(session_, &info, &base_), "No space to stand in")) return false;
  info.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_VIEW;
  info.poseInReferenceSpace = kNowhere;
  return ok(xrCreateReferenceSpace(session_, &info, &view_), "No head to follow");
}

bool XrHeadset::make_actions() {
  XrActionSetCreateInfo set{XR_TYPE_ACTION_SET_CREATE_INFO};
  std::strcpy(set.actionSetName, "world");
  std::strcpy(set.localizedActionSetName, "World");
  if (!ok(xrCreateActionSet(instance_, &set, &actions_), "No controls")) return false;
  xrStringToPath(instance_, "/user/hand/left", &hands_[0].path);
  xrStringToPath(instance_, "/user/hand/right", &hands_[1].path);
  const XrPath sides[2] = {hands_[0].path, hands_[1].path};
  const auto make = [&](XrAction &action, XrActionType type, const char *id, const char *name) {
    XrActionCreateInfo info{XR_TYPE_ACTION_CREATE_INFO};
    info.actionType = type;
    std::strcpy(info.actionName, id);
    std::strcpy(info.localizedActionName, name);
    info.countSubactionPaths = 2;
    info.subactionPaths = sides;
    return ok(xrCreateAction(actions_, &info, &action), id);
  };
  if (!make(aim_, XR_ACTION_TYPE_POSE_INPUT, "point", "Point") || !make(grip_, XR_ACTION_TYPE_POSE_INPUT, "hold", "Hand") ||
      !make(trigger_, XR_ACTION_TYPE_FLOAT_INPUT, "select", "Select") || !make(squeeze_, XR_ACTION_TYPE_FLOAT_INPUT, "grab", "Grab") ||
      !make(stick_, XR_ACTION_TYPE_VECTOR2F_INPUT, "move", "Move") || !make(stick_click_, XR_ACTION_TYPE_BOOLEAN_INPUT, "press_stick", "Press stick") ||
      !make(primary_, XR_ACTION_TYPE_BOOLEAN_INPUT, "first", "First button") || !make(secondary_, XR_ACTION_TYPE_BOOLEAN_INPUT, "second", "Second button") ||
      !make(menu_, XR_ACTION_TYPE_BOOLEAN_INPUT, "leave", "Leave the world") || !make(haptic_, XR_ACTION_TYPE_VIBRATION_OUTPUT, "buzz", "Buzz")) return false;

  struct Bound { XrAction action; const char *path; };
  const auto suggest = [&](const char *profile, std::initializer_list<Bound> list) {
    std::vector<XrActionSuggestedBinding> bindings;
    for (const Bound &bound : list) {
      const bool one_side = bound.path[0] == '/' && !std::strncmp(bound.path, "/user", 5);
      for (const char *side : {"/user/hand/left", "/user/hand/right"}) {
        XrPath path = XR_NULL_PATH;
        const std::string full = one_side ? bound.path : std::string(side) + bound.path;
        if (XR_FAILED(xrStringToPath(instance_, full.c_str(), &path))) continue;
        bindings.push_back({bound.action, path});
        if (one_side) break;
      }
    }
    XrInteractionProfileSuggestedBinding suggestion{XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING};
    xrStringToPath(instance_, profile, &suggestion.interactionProfile);
    suggestion.countSuggestedBindings = static_cast<uint32_t>(bindings.size());
    suggestion.suggestedBindings = bindings.data();
    return ok(xrSuggestInteractionProfileBindings(instance_, &suggestion), profile);
  };
  if (!suggest("/interaction_profiles/khr/simple_controller", {
          {aim_, "/input/aim/pose"}, {grip_, "/input/grip/pose"}, {trigger_, "/input/select/click"},
          {menu_, "/input/menu/click"}, {haptic_, "/output/haptic"}})) return false;
  if (!suggest("/interaction_profiles/oculus/touch_controller", {
          {aim_, "/input/aim/pose"}, {grip_, "/input/grip/pose"}, {trigger_, "/input/trigger/value"}, {squeeze_, "/input/squeeze/value"},
          {stick_, "/input/thumbstick"}, {stick_click_, "/input/thumbstick/click"},
          {primary_, "/user/hand/left/input/x/click"}, {secondary_, "/user/hand/left/input/y/click"},
          {primary_, "/user/hand/right/input/a/click"}, {secondary_, "/user/hand/right/input/b/click"},
          {menu_, "/user/hand/left/input/menu/click"}, {haptic_, "/output/haptic"}})) return false;
  if (has_hand_interaction_ && !suggest("/interaction_profiles/ext/hand_interaction_ext", {
          {aim_, "/input/aim/pose"}, {grip_, "/input/grip/pose"},
          {trigger_, "/input/pinch_ext/value"}, {squeeze_, "/input/grasp_ext/value"}})) return false;

  XrSessionActionSetsAttachInfo attach{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO};
  attach.countActionSets = 1;
  attach.actionSets = &actions_;
  if (!ok(xrAttachSessionActionSets(session_, &attach), "No controls")) return false;

  PFN_xrCreateHandTrackerEXT track = nullptr;
  if (has_hands_) xrGetInstanceProcAddr(instance_, "xrCreateHandTrackerEXT", reinterpret_cast<PFN_xrVoidFunction *>(&track));
  for (int side = 0; side < 2; side++) {
    Hand &hand = hands_[side];
    XrActionSpaceCreateInfo space{XR_TYPE_ACTION_SPACE_CREATE_INFO, nullptr, aim_, hand.path, kNowhere};
    if (!ok(xrCreateActionSpace(session_, &space, &hand.aim), "No hands")) return false;
    space.action = grip_;
    if (!ok(xrCreateActionSpace(session_, &space, &hand.grip), "No hands")) return false;
    if (!track) continue;
    XrHandTrackerCreateInfoEXT info{XR_TYPE_HAND_TRACKER_CREATE_INFO_EXT};
    info.hand = side ? XR_HAND_RIGHT_EXT : XR_HAND_LEFT_EXT;
    info.handJointSet = XR_HAND_JOINT_SET_DEFAULT_EXT;
    // Refused without the permission. Pointing and pinching still work then.
    if (XR_FAILED(track(session_, &info, &hand.tracker))) hand.tracker = XR_NULL_HANDLE;
  }
  return true;
}

bool XrHeadset::make_eyes() {
  XrViewConfigurationView views[2] = {{XR_TYPE_VIEW_CONFIGURATION_VIEW}, {XR_TYPE_VIEW_CONFIGURATION_VIEW}};
  uint32_t count = 0;
  if (!ok(xrEnumerateViewConfigurationViews(instance_, system_, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, 2, &count, views), "No picture")) return false;
  int64_t formats[64];
  if (!ok(xrEnumerateSwapchainFormats(session_, 64, &count, formats), "No picture")) return false;

  const auto *extensions = reinterpret_cast<const char *>(glGetString(GL_EXTENSIONS));
  // The shaders already write what a screen shows. A headset takes plain numbers for light, so the
  // texture has to say otherwise, and GL must not convert a second time.
  const bool as_is = has(extensions, "GL_EXT_sRGB_write_control");
  int64_t format = 0;
  for (int64_t wanted : as_is ? std::array<int64_t, 2>{GL_SRGB8_ALPHA8, GL_RGBA8} : std::array<int64_t, 2>{GL_RGBA8, GL_SRGB8_ALPHA8}) {
    if (!format && std::find(formats, formats + count, wanted) != formats + count) format = wanted;
  }
  if (!format) {
    error_ = "The headset takes no picture this app can draw";
    return false;
  }
  if (as_is) glDisable(kSrgbWrites);

  // Smooth edges at almost no cost on the GPUs headsets have, and left out on others.
  const auto multisample = reinterpret_cast<PFNGLRENDERBUFFERSTORAGEMULTISAMPLEEXTPROC>(eglGetProcAddress("glRenderbufferStorageMultisampleEXT"));
  smooth_edges_ = has(extensions, "GL_EXT_multisampled_render_to_texture") && multisample &&
                  eglGetProcAddress("glFramebufferTexture2DMultisampleEXT");

  for (uint32_t i = 0; i < 2; i++) {
    Eye &eye = eyes_[i];
    XrSwapchainCreateInfo info{XR_TYPE_SWAPCHAIN_CREATE_INFO};
    info.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
    info.format = format;
    info.sampleCount = 1;
    info.width = views[i].recommendedImageRectWidth;
    info.height = views[i].recommendedImageRectHeight;
    info.faceCount = info.arraySize = info.mipCount = 1;
    if (!ok(xrCreateSwapchain(session_, &info, &eye.chain), "No picture")) return false;
    eye.width = static_cast<int>(info.width);
    eye.height = static_cast<int>(info.height);
    if (!ok(xrEnumerateSwapchainImages(eye.chain, 0, &count, nullptr), "No picture")) return false;
    std::vector<XrSwapchainImageOpenGLESKHR> images(count, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
    if (!ok(xrEnumerateSwapchainImages(eye.chain, count, &count, reinterpret_cast<XrSwapchainImageBaseHeader *>(images.data())), "No picture")) return false;
    eye.images.reserve(count);
    for (const auto &image : images) eye.images.push_back({image.image, 0});
    glGenRenderbuffers(1, &eye.depth);
    glBindRenderbuffer(GL_RENDERBUFFER, eye.depth);
    if (smooth_edges_) multisample(GL_RENDERBUFFER, 4, GL_DEPTH_COMPONENT24, eye.width, eye.height);
    else glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, eye.width, eye.height);
  }
  return true;
}

// ── Running ─────────────────────────────────────────────────────────────────────────────────────────

bool XrHeadset::hear() {
  XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
  while (xrPollEvent(instance_, &event) == XR_SUCCESS) {
    switch (event.type) {
      case XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING:
        running_ = false;
        return false;
      case XR_TYPE_EVENT_DATA_INTERACTION_PROFILE_CHANGED: see_who_holds_what(); break;
      case XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED: {
        state_ = reinterpret_cast<const XrEventDataSessionStateChanged &>(event).state;
        if (state_ == XR_SESSION_STATE_READY) {
          last_ = 0;
          // Leaving before READY must not begin a new session the person already asked to leave.
          if (!left_) {
            XrSessionBeginInfo info{XR_TYPE_SESSION_BEGIN_INFO, nullptr, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO};
            running_ = ok(xrBeginSession(session_, &info), "The headset did not start");
            if (!running_) return false;
          } else {
            running_ = false;
          }
        } else if (state_ == XR_SESSION_STATE_STOPPING) {
          if (running_) xrEndSession(session_);
          running_ = false;
        } else if (state_ == XR_SESSION_STATE_EXITING || state_ == XR_SESSION_STATE_LOSS_PENDING) {
          running_ = false;
          return false;
        }
        break;
      }
      default: break;
    }
    event = {XR_TYPE_EVENT_DATA_BUFFER};
  }
  return true;
}

void XrHeadset::see_who_holds_what() {
  XrPath bare = XR_NULL_PATH;
  xrStringToPath(instance_, "/interaction_profiles/ext/hand_interaction_ext", &bare);
  for (Hand &hand : hands_) {
    XrInteractionProfileState profile{XR_TYPE_INTERACTION_PROFILE_STATE};
    const bool known = XR_SUCCEEDED(xrGetCurrentInteractionProfile(session_, hand.path, &profile));
    hand.controller = known && profile.interactionProfile != XR_NULL_PATH && profile.interactionProfile != bare;
  }
}

XrHeadset::Step XrHeadset::step(WorldModule &world, WorldRenderer &renderer) {
  // A compositor frame need not advance the world. Never replay events on such a frame.
  world.clear_events();
  if (!hear()) return error_.empty() ? Step::kLeft : Step::kFailed;
  if (left_ && !running_) return Step::kLeft;
  if (!running_) return Step::kWaiting;

  XrFrameState frame{XR_TYPE_FRAME_STATE};
  if (!ok(xrWaitFrame(session_, nullptr, &frame), "The headset stopped") || !ok(xrBeginFrame(session_, nullptr), "The headset stopped")) return Step::kFailed;
  XrCompositionLayerProjectionView shown[2] = {{XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW}, {XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW}};
  XrCompositionLayerProjection layer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};
  bool drawn = false, fine = true;

  XrView views[2] = {{XR_TYPE_VIEW}, {XR_TYPE_VIEW}};
  XrViewState seen{XR_TYPE_VIEW_STATE};
  XrSpaceLocation head{XR_TYPE_SPACE_LOCATION};
  uint32_t count = 0;
  XrViewLocateInfo where{XR_TYPE_VIEW_LOCATE_INFO, nullptr, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, frame.predictedDisplayTime, base_};
  // Without knowing where the eyes are there is nothing to draw, and the world waits.
  if (frame.shouldRender && XR_SUCCEEDED(xrLocateViews(session_, &where, &seen, 2, &count, views)) && count == 2 &&
      (seen.viewStateFlags & XR_VIEW_STATE_ORIENTATION_VALID_BIT) && (seen.viewStateFlags & XR_VIEW_STATE_POSITION_VALID_BIT) &&
      XR_SUCCEEDED(xrLocateSpace(view_, base_, frame.predictedDisplayTime, &head)) && (head.locationFlags & kPlaced) == kPlaced) {
    const double dt = last_ ? std::clamp(static_cast<double>(frame.predictedDisplayTime - last_) / 1e9, 0.0, kLongestStep) : 0;
    last_ = frame.predictedDisplayTime;
    float *input = world.input();
    input[IN_MODE] = see_through() ? MODE_AR : MODE_VR;
    input[IN_DEVICE] = DEVICE_ANDROID_XR;
    input[IN_BLEND] = blend_ == XR_ENVIRONMENT_BLEND_MODE_ADDITIVE ? BLEND_ADDITIVE : see_through() ? BLEND_ALPHA : BLEND_OPAQUE;
    input[IN_REFRESH_HZ] = frame.predictedDisplayPeriod > 0 ? static_cast<float>(1e9 / static_cast<double>(frame.predictedDisplayPeriod)) : 0;
    input[IN_VIEW_COUNT] = 2;
    write_pose(input + IN_HEAD, head.pose);
    for (uint32_t i = 0; i < 2; i++) write_eye(input + IN_VIEWS + i * VIEW_STRIDE, views[i].pose, views[i].fov);
    write_hands(input, frame.predictedDisplayTime, head.pose);
    fine = world.step(dt) && world.sync(renderer);
    if (fine) {
      renderer.begin(world, 2);
      drawn = draw_eye(eyes_[0], 0, world, renderer) && draw_eye(eyes_[1], 1, world, renderer);
      buzz(world);
      for (uint32_t i = 0; i < world.event_count(); i++) {
        if (world.events()[i * EVENT_STRIDE + EV_KIND] == EVENT_EXIT) leave();
      }
    }
    for (uint32_t i = 0; i < 2; i++) {
      shown[i].pose = views[i].pose;
      shown[i].fov = views[i].fov;
      shown[i].subImage.swapchain = eyes_[i].chain;
      shown[i].subImage.imageRect.extent = {eyes_[i].width, eyes_[i].height};
    }
    if (recenter_) turn_to(head.pose);
  }

  layer.layerFlags = blend_ == XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND ? XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT : 0;
  layer.space = where.space;
  layer.viewCount = 2;
  layer.views = shown;
  const auto *layers = reinterpret_cast<const XrCompositionLayerBaseHeader *>(&layer);
  XrFrameEndInfo end{XR_TYPE_FRAME_END_INFO, nullptr, frame.predictedDisplayTime, blend_, drawn ? 1u : 0u, drawn ? &layers : nullptr};
  const XrResult ended = xrEndFrame(session_, &end);
  // The finished frame may have referenced the space from before a recenter.
  if (old_base_) {
    xrDestroySpace(old_base_);
    old_base_ = XR_NULL_HANDLE;
  }
  if (!ok(ended, "The headset stopped")) return Step::kFailed;
  if (!fine) {
    error_ = world.error();
    return Step::kFailed;
  }
  return error_.empty() ? Step::kFrame : Step::kFailed;
}

bool XrHeadset::draw_eye(Eye &eye, uint32_t index, const WorldModule &world, WorldRenderer &renderer) {
  uint32_t at = 0;
  XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO, nullptr, XR_INFINITE_DURATION};
  if (!ok(xrAcquireSwapchainImage(eye.chain, nullptr, &at), "No picture") || !ok(xrWaitSwapchainImage(eye.chain, &wait), "No picture")) return false;
  // The runtime owns the images. Only attach one after acquiring it, then
  // reuse that framebuffer on subsequent turns through the swapchain.
  const auto reject = [&] {
    error_ = "The headset image cannot be rendered on this graphics device";
    ok(xrReleaseSwapchainImage(eye.chain, nullptr), "No picture");
    return false;
  };
  if (at >= eye.images.size() || !eye.images[at].texture) return reject();
  auto &image = eye.images[at];
  if (!image.framebuffer) {
    glGenFramebuffers(1, &image.framebuffer);
    if (!image.framebuffer) return reject();
    glBindFramebuffer(GL_FRAMEBUFFER, image.framebuffer);
    if (smooth_edges_) {
      const auto attach = reinterpret_cast<PFNGLFRAMEBUFFERTEXTURE2DMULTISAMPLEEXTPROC>(eglGetProcAddress("glFramebufferTexture2DMultisampleEXT"));
      attach(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, image.texture, 0, 4);
    } else {
      glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, image.texture, 0);
    }
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, eye.depth);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return reject();
  }
  renderer.draw(world, index, {image.framebuffer, 0, 0, eye.width, eye.height});
  const GLenum unneeded = GL_DEPTH_ATTACHMENT;
  glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &unneeded);
  // Changing the binding resolves a multisampled texture before the runtime takes it.
  if (smooth_edges_) glBindFramebuffer(GL_FRAMEBUFFER, 0);
  eye.shown = image.texture;
  return ok(xrReleaseSwapchainImage(eye.chain, nullptr), "No picture");
}

void XrHeadset::leave() {
  if (left_) return;
  left_ = true;
  if (running_) xrRequestExitSession(session_);
}

/** Puts the start of the world under the person, facing the way they face. The floor stays where it is. */
void XrHeadset::turn_to(const XrPosef &head) {
  recenter_ = false;
  const XrVector3f shift = turned(origin_.orientation, {head.position.x, 0, head.position.z});
  XrPosef next;
  next.orientation = times(origin_.orientation, facing(heading(head.orientation)));
  next.position = {origin_.position.x + shift.x, origin_.position.y + shift.y, origin_.position.z + shift.z};
  XrReferenceSpaceCreateInfo info{XR_TYPE_REFERENCE_SPACE_CREATE_INFO, nullptr, base_type_, next};
  XrSpace made = XR_NULL_HANDLE;
  if (XR_FAILED(xrCreateReferenceSpace(session_, &info, &made))) return;
  if (old_base_) xrDestroySpace(old_base_);
  // The frame being finished still speaks of the old one, so keep it until xrEndFrame returns.
  old_base_ = base_;
  base_ = made;
  origin_ = next;
}

// ── Hands ───────────────────────────────────────────────────────────────────────────────────────────

float XrHeadset::amount(XrAction action, const Hand &hand) const {
  XrActionStateGetInfo which{XR_TYPE_ACTION_STATE_GET_INFO, nullptr, action, hand.path};
  XrActionStateFloat state{XR_TYPE_ACTION_STATE_FLOAT};
  return XR_SUCCEEDED(xrGetActionStateFloat(session_, &which, &state)) && state.isActive ? state.currentState : 0;
}

bool XrHeadset::pressed(XrAction action, const Hand &hand) const {
  XrActionStateGetInfo which{XR_TYPE_ACTION_STATE_GET_INFO, nullptr, action, hand.path};
  XrActionStateBoolean state{XR_TYPE_ACTION_STATE_BOOLEAN};
  return XR_SUCCEEDED(xrGetActionStateBoolean(session_, &which, &state)) && state.isActive && state.currentState;
}

void XrHeadset::write_hands(float *input, XrTime time, const XrPosef &head) {
  const XrActiveActionSet active{actions_, XR_NULL_PATH};
  XrActionsSyncInfo sync{XR_TYPE_ACTIONS_SYNC_INFO};
  sync.countActiveActionSets = 1;
  sync.activeActionSets = &active;
  xrSyncActions(session_, &sync);
  for (int side = 0; side < 2; side++) write_hand(input, side, time, head);
}

void XrHeadset::write_hand(float *input, int side, XrTime time, const XrPosef &head) {
  Hand &who = hands_[side];
  float *hand = input + IN_HANDS + side * HAND_STRIDE;
  // Out of sight, a pose keeps its last value and only its bit goes, so that what someone holds stays put.
  uint32_t tracked = 0;

  XrSpaceVelocity speed{XR_TYPE_SPACE_VELOCITY};
  XrSpaceLocation grip{XR_TYPE_SPACE_LOCATION, &speed};
  if (XR_SUCCEEDED(xrLocateSpace(who.grip, base_, time, &grip)) && (grip.locationFlags & kPlaced) == kPlaced) {
    tracked |= TRACKED_GRIP;
    write_pose(hand + HAND_GRIP, grip.pose);
  }
  // Exactly zero means "not known", and the engine then works it out from the poses.
  const bool moves = speed.velocityFlags & XR_SPACE_VELOCITY_LINEAR_VALID_BIT, spins = speed.velocityFlags & XR_SPACE_VELOCITY_ANGULAR_VALID_BIT;
  hand[HAND_LINEAR_VEL] = moves ? speed.linearVelocity.x : 0;
  hand[HAND_LINEAR_VEL + 1] = moves ? speed.linearVelocity.y : 0;
  hand[HAND_LINEAR_VEL + 2] = moves ? speed.linearVelocity.z : 0;
  hand[HAND_ANGULAR_VEL] = spins ? speed.angularVelocity.x : 0;
  hand[HAND_ANGULAR_VEL + 1] = spins ? speed.angularVelocity.y : 0;
  hand[HAND_ANGULAR_VEL + 2] = spins ? speed.angularVelocity.z : 0;
  XrSpaceLocation aim{XR_TYPE_SPACE_LOCATION};
  if (XR_SUCCEEDED(xrLocateSpace(who.aim, base_, time, &aim)) && (aim.locationFlags & kPlaced) == kPlaced) {
    tracked |= TRACKED_AIM;
    write_pose(hand + HAND_AIM, aim.pose);
  }

  float trigger = amount(trigger_, who);
  XrHandJointLocationEXT joints[XR_HAND_JOINT_COUNT_EXT];
  if (!who.controller && write_joints(hand, who, time, joints)) {
    tracked |= TRACKED_JOINTS;
    if (!(tracked & TRACKED_GRIP)) {
      tracked |= TRACKED_GRIP;
      write_pose(hand + HAND_GRIP, joints[XR_HAND_JOINT_PALM_EXT].pose);
    }
    // A headset with bare hands but no opinion on where they point or what a pinch is.
    if (!(tracked & TRACKED_AIM)) {
      tracked |= TRACKED_AIM;
      write_pose(hand + HAND_AIM, point_from(joints[XR_HAND_JOINT_INDEX_PROXIMAL_EXT].pose.position, head, side == 0));
      const float gap = between(joints[XR_HAND_JOINT_THUMB_TIP_EXT].pose.position, joints[XR_HAND_JOINT_INDEX_TIP_EXT].pose.position);
      who.pinching = gap < (who.pinching ? kOpen : kPinch);
      trigger = std::max(trigger, who.pinching ? 1.0f : 0.0f);
    }
  }
  if (tracked) hand[HAND_KIND] = who.controller ? HAND_CONTROLLER : HAND_TRACKED_HAND;
  hand[HAND_TRACKED] = static_cast<float>(tracked);

  const float squeeze = amount(squeeze_, who);
  who.trigger = held(trigger, who.trigger);
  who.squeeze = held(squeeze, who.squeeze);
  XrActionStateGetInfo which{XR_TYPE_ACTION_STATE_GET_INFO, nullptr, stick_, who.path};
  XrActionStateVector2f stick{XR_TYPE_ACTION_STATE_VECTOR2F};
  const bool tilts = XR_SUCCEEDED(xrGetActionStateVector2f(session_, &which, &stick)) && stick.isActive;
  uint32_t buttons = 0;
  if (who.trigger) buttons |= BTN_TRIGGER;
  if (who.squeeze) buttons |= BTN_SQUEEZE;
  if (pressed(stick_click_, who)) buttons |= BTN_STICK;
  if (pressed(primary_, who)) buttons |= BTN_PRIMARY;
  if (pressed(secondary_, who)) buttons |= BTN_SECONDARY;
  // The engine's own menu isn't part of these worlds, so this button does what people open it for.
  if (pressed(menu_, who)) leave();
  hand[HAND_BUTTONS] = static_cast<float>(buttons);
  hand[HAND_TOUCHES] = static_cast<float>(buttons);
  hand[HAND_TRIGGER] = trigger;
  hand[HAND_SQUEEZE] = squeeze;
  hand[HAND_STICK_X] = tilts ? stick.currentState.x : 0;
  // Forward is negative in the contract, as it is in a browser.
  hand[HAND_STICK_Y] = tilts ? -stick.currentState.y : 0;
}

bool XrHeadset::write_joints(float *hand, Hand &who, XrTime time, XrHandJointLocationEXT (&joints)[XR_HAND_JOINT_COUNT_EXT]) {
  if (!who.tracker) return false;
  static PFN_xrLocateHandJointsEXT locate = nullptr;
  if (XR_FAILED(xrGetInstanceProcAddr(instance_, "xrLocateHandJointsEXT", reinterpret_cast<PFN_xrVoidFunction *>(&locate)))) return false;
  XrHandJointsLocateInfoEXT info{XR_TYPE_HAND_JOINTS_LOCATE_INFO_EXT, nullptr, base_, time};
  XrHandJointLocationsEXT found{XR_TYPE_HAND_JOINT_LOCATIONS_EXT};
  found.jointCount = XR_HAND_JOINT_COUNT_EXT;
  found.jointLocations = joints;
  if (XR_FAILED(locate(who.tracker, &info, &found)) || !found.isActive) return false;
  for (const auto &joint : joints) {
    if ((joint.locationFlags & kPlaced) != kPlaced) return false;
  }
  // The contract has the same order but no palm, which is OpenXR's first.
  static_assert(JOINT_COUNT + 1 == XR_HAND_JOINT_COUNT_EXT && XR_HAND_JOINT_WRIST_EXT == 1);
  for (uint32_t i = 0; i < JOINT_COUNT; i++) {
    float *joint = hand + HAND_JOINTS + i * JOINT_STRIDE;
    write_pose(joint, joints[i + 1].pose);
    joint[7] = joints[i + 1].radius > 0 ? joints[i + 1].radius : 0;
  }
  return true;
}

void XrHeadset::buzz(const WorldModule &world) {
  for (uint32_t i = 0; i < world.event_count(); i++) {
    const uint32_t *event = world.events() + i * EVENT_STRIDE;
    if (event[EV_KIND] != EVENT_HAPTIC || event[1] > 1) continue;
    float strength, ms;
    std::memcpy(&strength, event + 2, sizeof strength);
    std::memcpy(&ms, event + 3, sizeof ms);
    XrHapticVibration vibration{XR_TYPE_HAPTIC_VIBRATION};
    vibration.amplitude = std::clamp(strength, 0.0f, 1.0f);
    vibration.duration = static_cast<XrDuration>(std::max(ms, 1.0f) * 1e6f);
    vibration.frequency = XR_FREQUENCY_UNSPECIFIED;
    XrHapticActionInfo info{XR_TYPE_HAPTIC_ACTION_INFO, nullptr, haptic_, hands_[event[1]].path};
    xrApplyHapticFeedback(session_, &info, reinterpret_cast<const XrHapticBaseHeader *>(&vibration));
  }
}

// ── Ending ──────────────────────────────────────────────────────────────────────────────────────────

void XrHeadset::stop(WorldModule &world) {
  if (before_.size() == IN_WORDS) std::copy(before_.begin(), before_.end(), world.input());
  before_.clear();
  close();
}

void XrHeadset::close() {
  for (Eye &eye : eyes_) {
    for (const auto &image : eye.images) {
      if (image.framebuffer) glDeleteFramebuffers(1, &image.framebuffer);
    }
    if (eye.depth) glDeleteRenderbuffers(1, &eye.depth);
    eye = {};
  }
  // Takes the session and everything made for it along.
  if (instance_) xrDestroyInstance(instance_);
  instance_ = XR_NULL_HANDLE;
  session_ = XR_NULL_HANDLE;
  base_ = old_base_ = view_ = XR_NULL_HANDLE;
  actions_ = XR_NULL_HANDLE;
  hands_ = {};
  state_ = XR_SESSION_STATE_UNKNOWN;
  base_type_ = XR_REFERENCE_SPACE_TYPE_LOCAL;
  origin_ = kNowhere;
  blend_ = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
  has_hands_ = has_hand_interaction_ = has_local_floor_ = false;
  smooth_edges_ = false;
  running_ = left_ = recenter_ = false;
  last_ = 0;
}

}  // namespace aura::render
