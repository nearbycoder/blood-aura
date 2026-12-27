// What WorldNative.kt calls. Every call with a handle must come from the thread that opened that world.
#include <jni.h>

#include <algorithm>
#include <cstring>
#include <memory>
#include <string>

#include "flat_session.hpp"
#include "xr_headset.hpp"

using aura::render::FlatSession;
using aura::render::Graphics;
using aura::render::Target;
using aura::render::WorldModule;
using aura::render::XrHeadset;

namespace {

FlatSession &session(jlong handle) { return *reinterpret_cast<FlatSession *>(handle); }

thread_local std::string open_error;

/** NewStringUTF aborts the app on text that isn't UTF-8, and a driver's log can hold anything. */
jstring to_java(JNIEnv *env, std::string text) {
  for (char &c : text) {
    if (static_cast<unsigned char>(c) >= 0x80) c = '?';
  }
  return env->NewStringUTF(text.c_str());
}

}  // namespace

#define WORLD(type, name) extern "C" JNIEXPORT type JNICALL Java_com_bloodaura_bloodxr_render_WorldNative_##name

WORLD(jlong, open)(JNIEnv *env, jobject, jstring library, jfloat look_up) {
  const char *name = env->GetStringUTFChars(library, nullptr);
  if (!name) return 0;
  std::unique_ptr<WorldModule> world = WorldModule::open(name, open_error);
  env->ReleaseStringUTFChars(library, name);
  if (!world) return 0;
  auto *made = new FlatSession(std::move(world));
  made->controls().look_from(look_up);
  return reinterpret_cast<jlong>(made);
}

WORLD(jstring, openError)(JNIEnv *env, jobject) { return to_java(env, open_error); }

/** The GL context goes with the world, and takes everything in it along. */
WORLD(void, close)(JNIEnv *, jobject, jlong handle) {
  session(handle).renderer().context_lost();
  delete &session(handle);
}

WORLD(jboolean, startGraphics)(JNIEnv *, jobject, jlong handle) { return session(handle).start_graphics(); }

WORLD(jboolean, frame)(JNIEnv *, jobject, jlong handle, jint width, jint height, jdouble dt) {
  return session(handle).frame(Target{0, 0, 0, width, height}, dt);
}

WORLD(jstring, error)(JNIEnv *env, jobject, jlong handle) { return to_java(env, session(handle).error()); }

/** How strongly the world asked for a buzz in the last frame, from 0 to 1. */
WORLD(jfloat, haptic)(JNIEnv *, jobject, jlong handle) {
  const WorldModule &world = session(handle).world();
  float strongest = 0;
  for (uint32_t i = 0; i < world.event_count(); i++) {
    const uint32_t *event = world.events() + i * EVENT_STRIDE;
    if (event[EV_KIND] != EVENT_HAPTIC) continue;
    float strength;
    std::memcpy(&strength, event + 2, sizeof strength);
    strongest = std::max(strongest, strength);
  }
  return strongest;
}

WORLD(jboolean, command)(JNIEnv *, jobject, jlong handle, jint op, jint a, jint b, jfloat x, jfloat y, jfloat z) {
  return session(handle).world().command(static_cast<uint32_t>(op), static_cast<uint32_t>(a), static_cast<uint32_t>(b), x, y, z);
}

// ── Touches ─────────────────────────────────────────────────────────────────────────────────────────

WORLD(void, resize)(JNIEnv *, jobject, jlong handle, jfloat width, jfloat height) { session(handle).controls().resize(width, height); }
WORLD(void, fingerDown)(JNIEnv *, jobject, jlong handle, jint id, jfloat x, jfloat y) { session(handle).controls().finger_down(id, x, y); }
WORLD(void, fingerMove)(JNIEnv *, jobject, jlong handle, jint id, jfloat x, jfloat y) { session(handle).controls().finger_move(id, x, y); }
WORLD(void, fingerUp)(JNIEnv *, jobject, jlong handle, jint id, jfloat x, jfloat y, jboolean cancelled) {
  session(handle).controls().finger_up(id, x, y, cancelled);
}
WORLD(void, hover)(JNIEnv *, jobject, jlong handle, jfloat x, jfloat y) { session(handle).controls().hover(x, y); }
WORLD(void, wheel)(JNIEnv *, jobject, jlong handle, jfloat notches) { session(handle).controls().wheel(notches); }
WORLD(void, turn)(JNIEnv *, jobject, jlong handle, jfloat yaw, jfloat pitch) { session(handle).controls().turn(yaw, pitch); }
WORLD(void, dragView)(JNIEnv *, jobject, jlong handle, jfloat dx, jfloat dy) { session(handle).controls().drag_view(dx, dy); }
WORLD(void, recenter)(JNIEnv *, jobject, jlong handle) { session(handle).controls().recenter(); }
WORLD(void, letGo)(JNIEnv *, jobject, jlong handle) { session(handle).controls().release(); }

// ── Glasses and headsets ────────────────────────────────────────────────────────────────────────────

namespace {
struct Around {
  XrHeadset headset;
  jobject activity = nullptr;
};
Around &around(jlong handle) { return *reinterpret_cast<Around *>(handle); }
}  // namespace

/** Uses the context that is current. 0 when there is no headset to be had; `openError` then says why. */
WORLD(jlong, enterHeadset)(JNIEnv *env, jobject, jlong handle, jobject activity) {
  Graphics graphics;
  graphics.display = eglGetCurrentDisplay();
  graphics.context = eglGetCurrentContext();
  EGLint id = 0, found = 0;
  eglQueryContext(graphics.display, graphics.context, EGL_CONFIG_ID, &id);
  const EGLint wanted[] = {EGL_CONFIG_ID, id, EGL_NONE};
  eglChooseConfig(graphics.display, wanted, &graphics.config, 1, &found);
  env->GetJavaVM(&graphics.vm);
  auto made = std::make_unique<Around>();
  made->activity = graphics.activity = env->NewGlobalRef(activity);
  if (found == 1 && made->headset.start(graphics, session(handle).world())) return reinterpret_cast<jlong>(made.release());
  open_error = found == 1 ? made->headset.error() : "The graphics can't be shared with a headset";
  env->DeleteGlobalRef(made->activity);
  return 0;
}

WORLD(jint, headsetStep)(JNIEnv *, jobject, jlong handle, jlong headset) {
  return static_cast<jint>(around(headset).headset.step(session(handle).world(), session(handle).renderer()));
}
WORLD(jstring, headsetError)(JNIEnv *env, jobject, jlong headset) { return to_java(env, around(headset).headset.error()); }
WORLD(void, headsetLeave)(JNIEnv *, jobject, jlong headset) { around(headset).headset.leave(); }
WORLD(void, headsetRecenter)(JNIEnv *, jobject, jlong headset) { around(headset).headset.recenter(); }
WORLD(void, headsetStop)(JNIEnv *env, jobject, jlong handle, jlong headset) {
  around(headset).headset.stop(session(handle).world());
  env->DeleteGlobalRef(around(headset).activity);
  delete &around(headset);
}
