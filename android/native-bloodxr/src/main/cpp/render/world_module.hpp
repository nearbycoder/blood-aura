// A Blood XR world: a shared library that speaks bxr.abi v1. It is given a head and hands and answers
// with what to draw. It knows nothing about screens or graphics.
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "../abi.h"

namespace aura::render {

class WorldRenderer;

/**
 * One running world. A world belongs to the thread that opened it: every call must come from there.
 */
class WorldModule {
 public:
  /** Null when the library is missing or isn't a world this app can run; `error` then says why. */
  static std::unique_ptr<WorldModule> open(const char *library, std::string &error);
  ~WorldModule();
  WorldModule(const WorldModule &) = delete;
  WorldModule &operator=(const WorldModule &) = delete;

  /** What the world is told before each frame, by the IN_* offsets. Filled in by whoever has the head and hands. */
  float *input() { return input_.data(); }
  const float *input() const { return input_.data(); }

  /** Moves the world on by `dt` seconds. False once it has stopped for good; `error()` then says why. */
  bool step(double dt);

  /** Gives the renderer the shapes and materials that changed. Only revisit streamed meshes between table revisions. */
  bool sync(WorldRenderer &renderer);

  /** After the renderer has lost everything, so that the next `sync` hands it all over again. */
  void forget_uploads();

  const uint32_t *out() const { return out_.data(); }
  float out_float(uint32_t at) const;
  const float *env() const { return env_.data(); }
  const float *instances() const { return instances_.data(); }
  uint32_t instance_count() const;
  const uint32_t *draws() const { return draws_.data(); }
  uint32_t draw_count() const;
  const uint32_t *events() const { return events_.data(); }
  uint32_t event_count() const;
  void clear_events() { out_[OUT_EVENTS] = 0; }
  double time() const { return time_; }
  const std::string &error() const { return error_; }

  /** The numeric commands of the main stage (`aura_command`). False for worlds that have none. */
  bool command(uint32_t op, uint32_t a, uint32_t b, float x, float y, float z);

 private:
  WorldModule() = default;
  bool trapped();

  struct Calls;
  std::unique_ptr<Calls> calls_;
  void *library_ = nullptr;
  uint64_t world_ = 0;
  double time_ = 0;
  std::string error_;

  std::vector<float> input_;
  std::vector<float> env_;
  std::vector<float> instances_;
  std::vector<uint32_t> out_;
  std::vector<uint32_t> draws_;
  std::vector<uint32_t> events_;

  uint32_t mesh_rev_ = 0;
  uint32_t stream_rev_ = 0;
  uint32_t material_rev_ = 0;
  bool uploaded_ = false;
  std::vector<uint32_t> mesh_revisions_;
  // Ids of the meshes whose data is rewritten in place, so a stream-only frame doesn't scan the whole list.
  std::vector<uint32_t> stream_ids_;
  std::vector<float> vertices_;
  std::vector<uint32_t> indices_;
};

}  // namespace aura::render
