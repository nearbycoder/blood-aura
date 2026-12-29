// A world around the person, on glasses or a headset, through OpenXR. It draws each eye with the same
// renderer as the flat picture and gives the world the real head and hands, by the same rules as the
// engine's browser host (vendor/blood-xr/host/xr/input.js).
//
// Everything must be called on the thread that has the world and its GL context.
#pragma once

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#ifdef __ANDROID__
#include <jni.h>
#endif
#include <openxr/openxr.h>

#include <array>
#include <cstdint>
#include <string>
#include <vector>

#include "../abi.h"

namespace aura::render {

class WorldModule;
class WorldRenderer;

/** A pose as OpenXR and the contract both have it: place, then the quaternion x, y, z, w. */
void write_pose(float *out, const XrPosef &pose);
/** The inverse of the eye's pose as a matrix, then what it sees as a projection with depth -1..1. */
void write_eye(float *view, const XrPosef &pose, const XrFovf &fov);
/** Which way a bare hand points when the headset doesn't say: from the shoulder through the knuckle. */
XrPosef point_from(const XrVector3f &knuckle, const XrPosef &head, bool left);

struct Graphics {
  EGLDisplay display = EGL_NO_DISPLAY;
  EGLConfig config = nullptr;
  EGLContext context = EGL_NO_CONTEXT;
#ifdef __ANDROID__
  JavaVM *vm = nullptr;
  jobject activity = nullptr;
#endif
};

class XrHeadset {
 public:
  enum class Step {
    kWaiting,  ///< Nothing to do yet. Ask again in a moment.
    kFrame,    ///< Went through a frame, at the pace of the display.
    kLeft,     ///< The person or the system ended it.
    kFailed,   ///< It can't go on; `error()` says why.
  };

  XrHeadset() = default;
  ~XrHeadset();
  XrHeadset(const XrHeadset &) = delete;
  XrHeadset &operator=(const XrHeadset &) = delete;

  /** False when there is no headset to show anything on; `error()` then says why. */
  bool start(const Graphics &graphics, WorldModule &world);
  Step step(WorldModule &world, WorldRenderer &renderer);
  /** Asks the headset to let the person out. `step` says `kLeft` when it has. */
  void leave();
  /** Turns the world so that it is in front of the person again. */
  void recenter() { recenter_ = true; }
  /** Ends it at once and gives the world back the input it had before. */
  void stop(WorldModule &world);

  const std::string &error() const { return error_; }
  /** For tests: the picture last shown to an eye. */
  GLuint picture(uint32_t eye) const { return eyes_[eye].shown; }
  int width() const { return eyes_[0].width; }
  int height() const { return eyes_[0].height; }
  bool see_through() const { return blend_ != XR_ENVIRONMENT_BLEND_MODE_OPAQUE; }

 private:
  struct Eye {
    XrSwapchain chain = XR_NULL_HANDLE;
    struct Image {
      GLuint texture = 0;
      GLuint framebuffer = 0;
    };
    std::vector<Image> images;
    GLuint depth = 0;
    GLuint shown = 0;
    int width = 0, height = 0;
  };
  struct Hand {
    XrPath path = XR_NULL_PATH;
    XrSpace aim = XR_NULL_HANDLE, grip = XR_NULL_HANDLE;
    XrHandTrackerEXT tracker = XR_NULL_HANDLE;
    bool controller = false;
    bool trigger = false, squeeze = false, pinching = false;
  };

  bool ok(XrResult result, const char *what);
  bool make_instance(const Graphics &graphics);
  bool make_session(const Graphics &graphics);
  bool make_space();
  bool make_actions();
  bool make_eyes();
  bool draw_eye(Eye &eye, uint32_t index, const WorldModule &world, WorldRenderer &renderer);
  /** False when there is no more session. */
  bool hear();
  void see_who_holds_what();
  void write_hands(float *input, XrTime time, const XrPosef &head);
  void write_hand(float *input, int side, XrTime time, const XrPosef &head);
  bool write_joints(float *hand, Hand &who, XrTime time, XrHandJointLocationEXT (&joints)[XR_HAND_JOINT_COUNT_EXT]);
  void buzz(const WorldModule &world);
  void turn_to(const XrPosef &head);
  float amount(XrAction action, const Hand &hand) const;
  bool pressed(XrAction action, const Hand &hand) const;
  void close();

  XrInstance instance_ = XR_NULL_HANDLE;
  XrSystemId system_ = XR_NULL_SYSTEM_ID;
  XrSession session_ = XR_NULL_HANDLE;
  XrSessionState state_ = XR_SESSION_STATE_UNKNOWN;
  XrSpace base_ = XR_NULL_HANDLE, view_ = XR_NULL_HANDLE;
  /** The base space the current frame still uses after a recenter; destroyed once that frame ends. */
  XrSpace old_base_ = XR_NULL_HANDLE;
  XrReferenceSpaceType base_type_ = XR_REFERENCE_SPACE_TYPE_LOCAL;
  /** Where the world stands in the space of the headset. */
  XrPosef origin_{{0, 0, 0, 1}, {0, 0, 0}};
  XrEnvironmentBlendMode blend_ = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
  bool running_ = false, left_ = false, recenter_ = false;
  bool has_hands_ = false, has_hand_interaction_ = false, has_local_floor_ = false;
  bool smooth_edges_ = false;

  XrActionSet actions_ = XR_NULL_HANDLE;
  XrAction aim_ = XR_NULL_HANDLE, grip_ = XR_NULL_HANDLE, trigger_ = XR_NULL_HANDLE, squeeze_ = XR_NULL_HANDLE;
  XrAction stick_ = XR_NULL_HANDLE, stick_click_ = XR_NULL_HANDLE, primary_ = XR_NULL_HANDLE, secondary_ = XR_NULL_HANDLE;
  XrAction menu_ = XR_NULL_HANDLE, haptic_ = XR_NULL_HANDLE;
  std::array<Hand, 2> hands_{};
  std::array<Eye, 2> eyes_{};
  XrTime last_ = 0;
  std::vector<float> before_;
  std::string error_;
};

}  // namespace aura::render
