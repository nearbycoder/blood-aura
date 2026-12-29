// Draws a world on a Linux computer with the app's own renderer and saves the picture. Used by
// tools/android-world-pictures.mjs and by the tests. No window or display needed.
//
//   world_preview <libworld_x.so> <out.ppm> <frames> <width> <height> <look up, radians> [tap x, tap y: 0..1]
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>

#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "render/flat_session.hpp"
#include "render/world_feedback.hpp"

using namespace aura::render;

namespace {

int fail(const std::string &what) {
  std::fprintf(stderr, "%s\n", what.c_str());
  return 1;
}

bool start_gl() {
  const auto display_of = reinterpret_cast<PFNEGLGETPLATFORMDISPLAYEXTPROC>(eglGetProcAddress("eglGetPlatformDisplayEXT"));
  if (!display_of) return false;
  EGLDisplay display = display_of(EGL_PLATFORM_SURFACELESS_MESA, EGL_DEFAULT_DISPLAY, nullptr);
  if (!eglInitialize(display, nullptr, nullptr)) return false;
  eglBindAPI(EGL_OPENGL_ES_API);
  const EGLint wanted[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, 0, EGL_NONE};
  const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
  EGLConfig config;
  EGLint found = 0;
  if (!eglChooseConfig(display, wanted, &config, 1, &found) || found == 0) return false;
  EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, version);
  return eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, context);
}

void buffer(GLenum format, GLenum attachment, int samples, int width, int height) {
  GLuint name;
  glGenRenderbuffers(1, &name);
  glBindRenderbuffer(GL_RENDERBUFFER, name);
  glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, format, width, height);
  glFramebufferRenderbuffer(GL_FRAMEBUFFER, attachment, GL_RENDERBUFFER, name);
}

void make_targets(GLuint targets[2], int width, int height) {
  glGenFramebuffers(2, targets);
  glBindFramebuffer(GL_FRAMEBUFFER, targets[0]);
  buffer(GL_RGBA8, GL_COLOR_ATTACHMENT0, 4, width, height);
  buffer(GL_DEPTH_COMPONENT24, GL_DEPTH_ATTACHMENT, 4, width, height);
  glBindFramebuffer(GL_FRAMEBUFFER, targets[1]);
  buffer(GL_RGBA8, GL_COLOR_ATTACHMENT0, 0, width, height);
}

std::vector<unsigned char> read_frame(const GLuint targets[2], int width, int height) {
  glBindFramebuffer(GL_READ_FRAMEBUFFER, targets[0]);
  glBindFramebuffer(GL_DRAW_FRAMEBUFFER, targets[1]);
  glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
  glBindFramebuffer(GL_FRAMEBUFFER, targets[1]);
  std::vector<unsigned char> pixels(size_t(width) * height * 4);
  glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
  return pixels;
}

}  // namespace

int main(int count, char **args) {
  if (count < 7) return fail("world_preview <lib> <out.ppm> <frames> <width> <height> <look up> [tap x, tap y]");
  const int frames = std::atoi(args[3]), width = std::atoi(args[4]), height = std::atoi(args[5]);
  if (!start_gl()) return 77;  // no graphics here: the caller skips
  GLuint targets[2];
  make_targets(targets, width, height);

  std::string problem;
  auto world = WorldModule::open(args[1], problem);
  if (!world) return fail(problem);
  FlatSession session(std::move(world));
  if (!session.start_graphics()) return fail(session.error());
  session.controls().resize(float(width), float(height));
  session.controls().look_from(float(std::atof(args[6])));
  int sounds = 0;
  WorldFeedback feedback;
  for (int i = 0; i < frames; i++) {
    if (count > 8) {
      const float x = float(width * std::atof(args[7])), y = float(height * std::atof(args[8]));
      if (i == frames / 3) session.controls().finger_down(1, x, y);
      if (i == frames / 3 + 15) session.controls().finger_up(1, x, y, false);
    }
    if (!session.frame({targets[0], 0, 0, width, height}, i ? 1 / 60.0 : 0)) return fail(session.error());
    const auto &source = session.world();
    const int words = feedback.read(source.events(), source.event_count(), source.input(), true);
    for (int at = 1; at < words; at += 4) {
      if (feedback.words[at] > 0 && feedback.words[at + 1] > 0) ++sounds;
    }
  }
  const auto stats = session.renderer().stats();
  GLint major = 0, minor = 0;
  glGetIntegerv(GL_MAJOR_VERSION, &major);
  glGetIntegerv(GL_MINOR_VERSION, &minor);
  const auto pixels = read_frame(targets, width, height);
  const GLenum error = glGetError();
  const bool restore = std::getenv("AURA_VERIFY_CONTEXT_RESTORE") != nullptr;
  if (restore) {
    // Destroy all GL resources, keep the native world, then draw its last frame
    // without advancing the simulation. This catches lost mesh and material data.
    const auto display = eglGetCurrentDisplay();
    const auto context = eglGetCurrentContext();
    if (!eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT) ||
        !eglDestroyContext(display, context) || !start_gl()) return fail("Could not recreate the GL context");
    make_targets(targets, width, height);
    if (!session.start_graphics() || !session.world().sync(session.renderer())) return fail(session.error());
    session.renderer().begin(session.world(), 1);
    session.renderer().draw(session.world(), 0, {targets[0], 0, 0, width, height});
    if (pixels != read_frame(targets, width, height)) return fail("Pixels changed on context restoration");
    if (glGetError() != GL_NO_ERROR) return fail("GL error after context restoration");
  }
  std::printf("{\"draws\":%u,\"triangles\":%u,\"skipped\":%u,\"glError\":%u,\"gles\":\"%d.%d\",\"sounds\":%d,\"restored\":%s}\n",
              stats.draws, stats.triangles, stats.skipped, error, major, minor, sounds, restore ? "true" : "false");

  FILE *out = std::fopen(args[2], "wb");
  if (!out) return fail(std::string("can't write ") + args[2]);
  std::fprintf(out, "P6\n%d %d\n255\n", width, height);
  for (int y = height - 1; y >= 0; y--)
    for (int x = 0; x < width; x++) std::fwrite(&pixels[(size_t(y) * width + x) * 4], 1, 3, out);
  std::fclose(out);
}
