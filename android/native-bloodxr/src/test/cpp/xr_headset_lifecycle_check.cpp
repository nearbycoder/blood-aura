// Regression check for XrHeadset OpenXR lifecycle: leaving before READY, recenter space release,
// aborted frames, and STOPPING while leaving. Built by tests/android-xr-headset.test.mjs with mock
// OpenXR/GL/World stubs, since it needs neither a headset nor a graphics context.
#define XR_USE_PLATFORM_EGL
#define XR_USE_GRAPHICS_API_OPENGL_ES
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>

#include <cassert>
#include <cstdio>
#include <cstring>
#include <deque>
#include <string>
#include <vector>

#include "render/xr_headset.hpp"
#include "render/world_module.hpp"
#include "render/world_renderer.hpp"

using namespace aura::render;

static float g_input[4096];
static int stubWorldSteps = 0;

// ── World stubs ──
namespace aura::render {
float *WorldModule::input() { return g_input; }
void WorldModule::clear_events() {}
bool WorldModule::step(double) { stubWorldSteps++; return true; }
bool WorldModule::sync(WorldRenderer &) { return true; }
const std::string &WorldModule::error() const { static std::string e; return e; }
uint32_t WorldModule::event_count() const { return 0; }
const uint32_t *WorldModule::events() const { return nullptr; }
void WorldRenderer::begin(const WorldModule &, uint32_t) {}
void WorldRenderer::draw(const WorldModule &, uint32_t, WorldRenderer::View) {}
}


namespace {

template <class T> T handle(int id) { return reinterpret_cast<T>(static_cast<uintptr_t>(id)); }
int id_of(XrSpace s) { return static_cast<int>(reinterpret_cast<uintptr_t>(s)); }

struct Event {
  XrStructureType type;
  XrSessionState state;
};

std::deque<Event> events;
int nextSpaceId = 1;
std::vector<int> aliveSpaces;
std::vector<int> destroyedSpaces;
std::vector<int> endOrder;
int beginSessionCalls = 0, endSessionCalls = 0, requestExitCalls = 0;
int beginFrameCalls = 0, endFrameCalls = 0, waitFrameCalls = 0;
int locateViewsCalls = 0;
int lastEndLayers = -1;
int acquired = 0, released = 0, attachments = 0, checked = 0, deleted = 0;
GLenum targetStatus = GL_FRAMEBUFFER_COMPLETE;
bool badImageIndex = false;
bool endFrameSawDeadSpace = false;
bool shouldRender = true;
bool locateViewsFails = false;
XrResult beginFrameResult = XR_SUCCESS;
XrResult endFrameResult = XR_SUCCESS;
XrTime displayTime = 1000000000;
bool deadSpaces[64] = {};

bool spaceAlive(XrSpace s) {
  int id = id_of(s);
  return id > 0 && id < 64 && !deadSpaces[id];
}
void markSpaceAlive(XrSpace s) {
  int id = id_of(s);
  aliveSpaces.push_back(id);
  if (id < 64) deadSpaces[id] = false;
}

// ── GL/EGL stubs ──
extern "C" {
const GLubyte *glGetString(GLenum name) {
  (void)name;
  return reinterpret_cast<const GLubyte *>("");
}
void glDisable(GLenum) {}
void glGenFramebuffers(GLsizei n, GLuint *ids) { for (GLsizei i = 0; i < n; i++) ids[i] = 500; }
void glGenRenderbuffers(GLsizei n, GLuint *ids) { for (GLsizei i = 0; i < n; i++) ids[i] = 600; }
void glBindRenderbuffer(GLenum, GLuint) {}
void glRenderbufferStorage(GLenum, GLenum, GLsizei, GLsizei) {}
void glBindFramebuffer(GLenum, GLuint) {}
void glFramebufferTexture2D(GLenum, GLenum, GLenum, GLuint, GLint) { attachments++; }
GLenum glCheckFramebufferStatus(GLenum) { checked++; return targetStatus; }
void glFramebufferRenderbuffer(GLenum, GLenum, GLenum, GLuint) {}
void glInvalidateFramebuffer(GLenum, GLsizei, const GLenum *) {}
void glDeleteFramebuffers(GLsizei n, const GLuint *) { deleted += n; }
void glDeleteRenderbuffers(GLsizei, const GLuint *) {}
__eglMustCastToProperFunctionPointerType eglGetProcAddress(const char *) { return nullptr; }
}

// ── OpenXR mocks ──
XrResult mock_graphics_requirements(XrInstance, XrSystemId, XrGraphicsRequirementsOpenGLESKHR *out) {
  out->minApiVersionSupported = XR_MAKE_VERSION(1, 0, 0);
  out->maxApiVersionSupported = XR_MAKE_VERSION(1, 1, 0);
  return XR_SUCCESS;
}

}  // namespace

extern "C" {

XRAPI_ATTR XrResult XRAPI_CALL xrGetInstanceProcAddr(XrInstance, const char *name, PFN_xrVoidFunction *fn) {
  if (!std::strcmp(name, "xrGetOpenGLESGraphicsRequirementsKHR")) {
    *fn = reinterpret_cast<PFN_xrVoidFunction>(&mock_graphics_requirements);
    return XR_SUCCESS;
  }
  *fn = nullptr;
  return XR_ERROR_FUNCTION_UNSUPPORTED;
}

XRAPI_ATTR XrResult XRAPI_CALL xrResultToString(XrInstance, XrResult, char buffer[XR_MAX_RESULT_STRING_SIZE]) {
  std::strcpy(buffer, "mock");
  return XR_SUCCESS;
}

XRAPI_ATTR XrResult XRAPI_CALL xrEnumerateInstanceExtensionProperties(const char *, uint32_t capacity, uint32_t *count, XrExtensionProperties *props) {
  const char *names[2] = {XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME, XR_MNDX_EGL_ENABLE_EXTENSION_NAME};
  if (!capacity) { *count = 2; return XR_SUCCESS; }
  if (capacity < 2) return XR_ERROR_SIZE_INSUFFICIENT;
  for (uint32_t i = 0; i < 2; i++) {
    if (props[i].type == 0) props[i].type = XR_TYPE_EXTENSION_PROPERTIES;
    std::strncpy(props[i].extensionName, names[i], XR_MAX_EXTENSION_NAME_SIZE - 1);
    props[i].extensionName[XR_MAX_EXTENSION_NAME_SIZE - 1] = 0;
  }
  *count = 2;
  return XR_SUCCESS;
}

XRAPI_ATTR XrResult XRAPI_CALL xrCreateInstance(const XrInstanceCreateInfo *, XrInstance *instance) {
  *instance = handle<XrInstance>(1);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrDestroyInstance(XrInstance) { return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrGetSystem(XrInstance, const XrSystemGetInfo *, XrSystemId *system) {
  *system = 1;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrGetSystemProperties(XrInstance, XrSystemId, XrSystemProperties *props) {
  (void)props;
  return XR_ERROR_FUNCTION_UNSUPPORTED;
}
XRAPI_ATTR XrResult XRAPI_CALL xrEnumerateEnvironmentBlendModes(XrInstance, XrSystemId, XrViewConfigurationType, uint32_t capacity, uint32_t *count, XrEnvironmentBlendMode *modes) {
  if (!capacity) { *count = 1; return XR_SUCCESS; }
  if (!modes) return XR_ERROR_VALIDATION_FAILURE;
  modes[0] = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
  *count = 1;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrCreateSession(XrInstance, const XrSessionCreateInfo *, XrSession *session) {
  *session = handle<XrSession>(2);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrDestroySession(XrSession) { return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrEnumerateReferenceSpaces(XrSession, uint32_t capacity, uint32_t *count, XrReferenceSpaceType *types) {
  if (!capacity) { *count = 2; return XR_SUCCESS; }
  if (capacity < 2) return XR_ERROR_SIZE_INSUFFICIENT;
  types[0] = XR_REFERENCE_SPACE_TYPE_LOCAL;
  types[1] = XR_REFERENCE_SPACE_TYPE_VIEW;
  *count = 2;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrCreateReferenceSpace(XrSession, const XrReferenceSpaceCreateInfo *, XrSpace *space) {
  *space = handle<XrSpace>(nextSpaceId++);
  markSpaceAlive(*space);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrDestroySpace(XrSpace space) {
  destroyedSpaces.push_back(id_of(space));
  int id = id_of(space);
  if (id > 0 && id < 64) deadSpaces[id] = true;
  endOrder.push_back(-id);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrCreateActionSet(XrInstance, const XrActionSetCreateInfo *, XrActionSet *set) {
  *set = handle<XrActionSet>(10);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrStringToPath(XrInstance, const char *, XrPath *path) {
  static XrPath next = 100;
  *path = next++;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrCreateAction(XrActionSet, const XrActionCreateInfo *, XrAction *action) {
  static int next = 20;
  *action = handle<XrAction>(next++);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrSuggestInteractionProfileBindings(XrInstance, const XrInteractionProfileSuggestedBinding *) { return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrAttachSessionActionSets(XrSession, const XrSessionActionSetsAttachInfo *) { return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrCreateActionSpace(XrSession, const XrActionSpaceCreateInfo *, XrSpace *space) {
  *space = handle<XrSpace>(nextSpaceId++);
  markSpaceAlive(*space);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrEnumerateViewConfigurationViews(XrInstance, XrSystemId, XrViewConfigurationType, uint32_t capacity, uint32_t *count, XrViewConfigurationView *views) {
  if (!count) return XR_ERROR_VALIDATION_FAILURE;
  if (!capacity) { *count = 2; return XR_SUCCESS; }
  if (capacity < 2) return XR_ERROR_SIZE_INSUFFICIENT;
  for (uint32_t i = 0; i < 2; i++) {
    views[i].recommendedImageRectWidth = 64;
    views[i].recommendedImageRectHeight = 64;
  }
  *count = 2;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrEnumerateSwapchainFormats(XrSession, uint32_t capacity, uint32_t *count, int64_t *formats) {
  if (!capacity) { *count = 1; return XR_SUCCESS; }
  if (capacity < 1) return XR_ERROR_SIZE_INSUFFICIENT;
  formats[0] = GL_RGBA8;
  *count = 1;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrCreateSwapchain(XrSession, const XrSwapchainCreateInfo *, XrSwapchain *chain) {
  static int next = 30;
  *chain = handle<XrSwapchain>(next++);
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrEnumerateSwapchainImages(XrSwapchain, uint32_t capacity, uint32_t *count, XrSwapchainImageBaseHeader *images) {
  *count = 3;
  if (!capacity) return XR_SUCCESS;
  if (capacity < *count) return XR_ERROR_SIZE_INSUFFICIENT;
  auto *image = reinterpret_cast<XrSwapchainImageOpenGLESKHR *>(images);
  for (uint32_t i = 0; i < *count; ++i) {
    image[i].type = XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR;
    image[i].next = nullptr;
    image[i].image = 700 + i;
  }
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrPollEvent(XrInstance, XrEventDataBuffer *event) {
  if (events.empty()) return XR_EVENT_UNAVAILABLE;
  Event e = events.front();
  events.pop_front();
  std::memset(event, 0, sizeof(*event));
  event->type = e.type;
  if (e.type == XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED) {
    auto *changed = reinterpret_cast<XrEventDataSessionStateChanged *>(event);
    changed->type = e.type;
    changed->state = e.state;
  }
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrBeginSession(XrSession, const XrSessionBeginInfo *) {
  beginSessionCalls++;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrEndSession(XrSession) { endSessionCalls++; return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrRequestExitSession(XrSession) { requestExitCalls++; return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrWaitFrame(XrSession, const XrFrameWaitInfo *, XrFrameState *frame) {
  waitFrameCalls++;
  frame->predictedDisplayTime = displayTime;
  displayTime += 11000000;
  frame->predictedDisplayPeriod = 11000000;
  frame->shouldRender = shouldRender ? XR_TRUE : XR_FALSE;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrBeginFrame(XrSession, const XrFrameBeginInfo *) {
  beginFrameCalls++;
  return beginFrameResult;
}
XRAPI_ATTR XrResult XRAPI_CALL xrEndFrame(XrSession, const XrFrameEndInfo *end) {
  endFrameCalls++;
  lastEndLayers = static_cast<int>(end->layerCount);
  endOrder.push_back(1000 + endFrameCalls);
  if (end->layerCount > 0 && end->layers != nullptr) {
    auto *layer = reinterpret_cast<const XrCompositionLayerProjection *>(end->layers[0]);
    if (!spaceAlive(layer->space)) endFrameSawDeadSpace = true;
  }
  return endFrameResult;
}
XRAPI_ATTR XrResult XRAPI_CALL xrLocateViews(XrSession, const XrViewLocateInfo *, XrViewState *state, uint32_t capacity, uint32_t *count, XrView *views) {
  locateViewsCalls++;
  if (locateViewsFails) return XR_ERROR_RUNTIME_FAILURE;
  if (capacity < 2) return XR_ERROR_SIZE_INSUFFICIENT;
  state->type = XR_TYPE_VIEW_STATE;
  state->viewStateFlags = XR_VIEW_STATE_POSITION_VALID_BIT | XR_VIEW_STATE_ORIENTATION_VALID_BIT;
  for (uint32_t i = 0; i < 2; i++) {
    views[i].pose.position = {-0.03f + 0.06f * i, 1.6f, -0.2f};
    views[i].pose.orientation = {0, 0, 0, 1};
    views[i].fov = {-0.8f, 0.8f, 0.8f, -0.8f};
  }
  *count = 2;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrLocateSpace(XrSpace, XrSpace, XrTime, XrSpaceLocation *location) {
  location->type = XR_TYPE_SPACE_LOCATION;
  location->locationFlags = XR_SPACE_LOCATION_POSITION_VALID_BIT | XR_SPACE_LOCATION_ORIENTATION_VALID_BIT;
  location->pose.position = {0.5f, 1.6f, 0.3f};
  location->pose.orientation = {0, 0, 0, 1};
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrSyncActions(XrSession, const XrActionsSyncInfo *) { return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrGetActionStateFloat(XrSession, const XrActionStateGetInfo *, XrActionStateFloat *state) {
  state->type = XR_TYPE_ACTION_STATE_FLOAT;
  state->isActive = XR_FALSE;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrGetActionStateBoolean(XrSession, const XrActionStateGetInfo *, XrActionStateBoolean *state) {
  state->type = XR_TYPE_ACTION_STATE_BOOLEAN;
  state->isActive = XR_FALSE;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrGetActionStateVector2f(XrSession, const XrActionStateGetInfo *, XrActionStateVector2f *state) {
  state->type = XR_TYPE_ACTION_STATE_VECTOR2F;
  state->isActive = XR_FALSE;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrApplyHapticFeedback(XrSession, const XrHapticActionInfo *, const XrHapticBaseHeader *) { return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrGetCurrentInteractionProfile(XrSession, XrPath, XrInteractionProfileState *state) {
  state->type = XR_TYPE_INTERACTION_PROFILE_STATE;
  state->interactionProfile = XR_NULL_PATH;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrAcquireSwapchainImage(XrSwapchain, const XrSwapchainImageAcquireInfo *, uint32_t *index) {
  *index = badImageIndex ? 3 : (acquired / 2) % 3;
  acquired++;
  return XR_SUCCESS;
}
XRAPI_ATTR XrResult XRAPI_CALL xrWaitSwapchainImage(XrSwapchain, const XrSwapchainImageWaitInfo *) { return XR_SUCCESS; }
XRAPI_ATTR XrResult XRAPI_CALL xrReleaseSwapchainImage(XrSwapchain, const XrSwapchainImageReleaseInfo *) { released++; return XR_SUCCESS; }

}  // extern "C"

namespace {

void reset() {
  events.clear();
  nextSpaceId = 1;
  aliveSpaces.clear();
  destroyedSpaces.clear();
  endOrder.clear();
  beginSessionCalls = endSessionCalls = requestExitCalls = 0;
  beginFrameCalls = endFrameCalls = waitFrameCalls = locateViewsCalls = stubWorldSteps = 0;
  lastEndLayers = -1;
  acquired = released = attachments = checked = deleted = 0;
  targetStatus = GL_FRAMEBUFFER_COMPLETE;
  badImageIndex = false;
  endFrameSawDeadSpace = false;
  shouldRender = true;
  locateViewsFails = false;
  beginFrameResult = endFrameResult = XR_SUCCESS;
  displayTime = 1000000000;
  for (auto &dead : deadSpaces) dead = false;
  for (auto &v : g_input) v = 0;
}

Graphics no_graphics() {
  Graphics g;
  g.display = reinterpret_cast<EGLDisplay>(1);
  g.config = reinterpret_cast<EGLConfig>(1);
  g.context = reinterpret_cast<EGLContext>(1);
  return g;
}

void queueReady() {
  events.push_back({XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED, XR_SESSION_STATE_READY});
}

}  // namespace

int main() {
  // 1. Leaving while waiting before READY must not begin a session.
  {
    reset();
    XrHeadset h;
    WorldModule w;
    WorldRenderer r;
    assert(h.start(no_graphics(), w));
    h.leave();
    queueReady();
    XrHeadset::Step step = h.step(w, r);
    if (step != XrHeadset::Step::kLeft || beginSessionCalls != 0 || waitFrameCalls != 0) {
      std::fprintf(stderr, "leave-before-ready failed: step=%d begin=%d wait=%d\n",
                   static_cast<int>(step), beginSessionCalls, waitFrameCalls);
      return 1;
    }
    h.stop(w);
  }

  // 2. Recenter must keep the old base space alive through xrEndFrame, then destroy it.
  {
    reset();
    XrHeadset h;
    WorldModule w;
    WorldRenderer r;
    assert(h.start(no_graphics(), w));
    queueReady();
    assert(h.step(w, r) == XrHeadset::Step::kFrame);
    assert(beginSessionCalls == 1);
    assert(destroyedSpaces.empty());
    h.recenter();
    XrHeadset::Step step = h.step(w, r);
    if (step != XrHeadset::Step::kFrame) {
      std::fprintf(stderr, "recenter frame failed: step=%d\n", static_cast<int>(step));
      return 1;
    }
    if (destroyedSpaces.size() != 1 || destroyedSpaces[0] != 1) {
      std::fprintf(stderr, "recenter did not destroy old base once: count=%zu first=%d\n",
                   destroyedSpaces.size(), destroyedSpaces.empty() ? -1 : destroyedSpaces[0]);
      return 1;
    }
    // endOrder: second endFrame recorded as 1000+2=1002, destroy old base as -1.
    if (endOrder.size() < 2 || endOrder[endOrder.size() - 1] != -1 ||
        endOrder[endOrder.size() - 2] != 1002 || endFrameSawDeadSpace) {
      std::fprintf(stderr, "recenter destroyed old base at wrong time / too early\n");
      return 1;
    }
    h.stop(w);
  }

  // 3. An aborted (shouldRender=false) frame still ends with zero layers and leaves resources intact.
  {
    reset();
    shouldRender = false;
    XrHeadset h;
    WorldModule w;
    WorldRenderer r;
    assert(h.start(no_graphics(), w));
    queueReady();
    XrHeadset::Step step = h.step(w, r);
    if (step != XrHeadset::Step::kFrame || lastEndLayers != 0 || stubWorldSteps != 0 || endFrameCalls != 1) {
      std::fprintf(stderr, "aborted frame failed: step=%d layers=%d worldSteps=%d end=%d\n",
                   static_cast<int>(step), lastEndLayers, stubWorldSteps, endFrameCalls);
      return 1;
    }
    h.stop(w);
  }

  // 4. Session STOPPING while leaving calls xrEndSession once and reports kLeft.
  {
    reset();
    XrHeadset h;
    WorldModule w;
    WorldRenderer r;
    assert(h.start(no_graphics(), w));
    queueReady();
    assert(h.step(w, r) == XrHeadset::Step::kFrame);
    h.leave();
    assert(requestExitCalls == 1);
    events.push_back({XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED, XR_SESSION_STATE_STOPPING});
    XrHeadset::Step step = h.step(w, r);
    if (step != XrHeadset::Step::kLeft || endSessionCalls != 1) {
      std::fprintf(stderr, "stopping failed: step=%d end=%d\n", static_cast<int>(step), endSessionCalls);
      return 1;
    }
    h.stop(w);
  }

  // Attach and validate each image once, even when the runtime cycles through it repeatedly.
  {
    reset();
    XrHeadset h;
    WorldModule w;
    WorldRenderer r;
    assert(h.start(no_graphics(), w));
    queueReady();
    for (int i = 0; i < 60; ++i) {
      assert(h.step(w, r) == XrHeadset::Step::kFrame);
      assert(lastEndLayers == 1);
      assert(h.picture(0) == 700u + i % 3 && h.picture(1) == h.picture(0));
    }
    assert(acquired == 120 && released == acquired);
    assert(attachments == 6 && checked == 6);
    h.stop(w);
    assert(deleted == 6);
    h.stop(w);
    assert(deleted == 6);
  }

  // Invalid or unusable images must still be returned, with an empty frame.
  for (bool badIndex : {false, true}) {
    reset();
    XrHeadset h;
    WorldModule w;
    WorldRenderer r;
    assert(h.start(no_graphics(), w));
    queueReady();
    badImageIndex = badIndex;
    targetStatus = GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT;
    assert(h.step(w, r) == XrHeadset::Step::kFailed);
    assert(acquired == 1 && released == 1 && endFrameCalls == 1);
    assert(lastEndLayers == 0 && h.picture(0) == 0);
    assert(!h.error().empty());
    h.stop(w);
    assert(deleted == (badIndex ? 0 : 1));
  }

  std::puts("xr_headset lifecycle checks passed");
  return 0;
}
