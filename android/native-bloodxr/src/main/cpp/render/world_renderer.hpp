// Draws a Blood XR world with OpenGL ES 3. It follows the engine's own browser renderer
// (vendor/blood-xr/host/gl/renderer.js) and uses its shaders, so a world looks the same in both.
//
// A frame is one upload of instances, one of cameras and light, then for every view: solid things, the
// sky behind them, and then what is see-through.
#pragma once

#include <GLES3/gl3.h>

#include <array>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

#include "../abi.h"

namespace aura::render {

class WorldModule;

/** Where a view goes. `framebuffer` 0 is the window. */
struct Target {
  GLuint framebuffer = 0;
  int x = 0;
  int y = 0;
  int width = 0;
  int height = 0;
};

/**
 * The worlds in this repository are lit so strongly that where their lights overlap everything turns
 * white. This much of it keeps their colours.
 */
inline constexpr float kExposure = 0.15f;

struct Stats {
  uint32_t draws = 0;
  uint32_t triangles = 0;
  /** Draws left out because their surface is one this renderer doesn't know. Always 0 for the bundled worlds. */
  uint32_t skipped = 0;
};

/** Everything here must be called with the same GL context current. */
class WorldRenderer {
 public:
  WorldRenderer() = default;
  ~WorldRenderer();
  WorldRenderer(const WorldRenderer &) = delete;
  WorldRenderer &operator=(const WorldRenderer &) = delete;

  /** False when the context can't draw worlds; `error()` then says why. */
  bool create();
  /** Forgets every GL object without freeing it, for when the context itself is gone. */
  void context_lost();

  /** Multiplies every world's own exposure. 1 is what the world asked for. */
  void set_exposure(float exposure) { exposure_ = exposure; }

  /** Called by WorldModule::sync. Eight floats a vertex: position, normal, uv. */
  void set_mesh(uint32_t id, const float *vertices, uint32_t vertex_count, const uint32_t *indices, uint32_t index_count, bool streams);
  void set_materials(const float *table, uint32_t count);

  /** Uploads what `world` just worked out. Once a frame, however many views follow. */
  void begin(const WorldModule &world, uint32_t views);
  /** Draws view `view` of the frame that `begin` uploaded. */
  void draw(const WorldModule &world, uint32_t view, const Target &target);

  /** Compiles every program the current materials need, so that no later frame has to. */
  void prepare();

  const Stats &stats() const { return stats_; }
  const std::string &error() const { return error_; }

 private:
  static constexpr int kRing = 3;
  enum class Blend : uint8_t { kSolid, kCoverage, kAdded };
  struct Mesh {
    // One VAO per instance ring buffer: both ES 3.0 attribute pointers and ES 3.1 vertex bindings
    // belong to the VAO, so a reused slot remembers where its instances start without rebinding.
    std::array<GLuint, kRing> vaos{};
    GLuint vertices = 0;
    GLuint indices = 0;
    GLsizei count = 0;
    std::array<uint32_t, kRing> instance_first{};
  };
  struct Material {
    uint32_t key = 0;
    GLuint shader = 0;
    Blend blend = Blend::kSolid;
    bool two_sided = false;
    bool writes_depth = true;
    bool known = true;
  };

  void free_all();
  GLuint program(uint32_t key);
  GLuint compile(GLenum kind, const std::string &source);
  bool draw_list(const WorldModule &world, bool see_through_ones);
  void draw_sky();
  void use(GLuint program);
  void set_state(Blend blend, bool cull, bool depth_write);

  static constexpr uint32_t kViews = 2;

  std::vector<Mesh> meshes_;
  std::vector<Material> materials_;
  std::vector<float> material_upload_;
  std::unordered_map<uint32_t, GLuint> programs_;
  std::array<GLuint, kRing> instances_{};
  std::array<size_t, kRing> instance_room_{};
  std::array<GLuint, kRing> frames_{};
  GLuint material_buffer_ = 0;
  GLuint empty_ = 0;
  GLuint sky_ = 0;
  bool separate_bindings_ = false;
  int slot_ = 0;

  uint32_t fog_ = 0;
  uint32_t dissolve_ = 0;
  bool see_through_ = false;
  bool stale_ = true;
  float exposure_ = kExposure;
  std::array<float, 3> clear_{};

  GLuint program_now_ = 0;
  GLuint vao_now_ = 0;
  Blend blend_now_ = Blend::kSolid;
  bool cull_now_ = false;
  bool depth_write_now_ = true;

  Stats stats_;
  std::string error_;
};

/** Writes view `i` of a world's input as the shaders' `View`: 32 floats. */
void write_view(float *out, const float *input, uint32_t i);
/** Writes the shaders' `Env`: 100 floats. */
void write_env(float *out, const float *env, bool foggy, float time);

}  // namespace aura::render
