// Export a tiny world from the test executable itself (-rdynamic). It exercises
// the same dlsym / thread lifetime and upload paths as the bundled libraries.
#include "render/world_module.hpp"
#include "render/world_renderer.hpp"

#include <cassert>
#include <vector>

using namespace aura::render;

namespace {
int entered = 0, left = 0, freed = 0, materials = 0;
uint64_t handle = 0;
uint32_t count = 3, stream = 0, revision = 0;
bool trap = false;
std::vector<uint32_t> inspected, uploaded;
}

extern "C" {
int32_t blood_thread_enter() { ++entered; return 0; }
void blood_thread_leave() { ++left; }
int32_t blood_cdylib_last_trap() { return trap; }
const char *blood_last_trap_msg() { return "test trap"; }
uint64_t bxr_boot(uint32_t *cfg, size_t) {
  cfg[CFG_VERSION] = VERSION;
  return handle;
}
void bxr_free(uint64_t) { ++freed; }
void bxr_frame(uint64_t, float *, size_t, uint32_t *out, size_t, float *, size_t, uint32_t *, size_t,
               uint32_t *, size_t, float *, size_t) {
  out[OUT_MESH_REV] = revision;
  out[OUT_MESH_COUNT] = count;
  out[OUT_STREAM_REV] = stream;
  out[OUT_MATERIAL_COUNT] = 1;
}
void bxr_mesh_info(uint64_t, uint32_t id, uint32_t *info, size_t) {
  assert(id < count);
  inspected.push_back(id);
  info[0] = info[1] = 3;
  info[2] = id == 2 ? stream : UINT32_MAX;
  info[MESH_VERTEX_ROOM] = id == 2 ? 3 : 0;
}
void bxr_copy_mesh(uint64_t, uint32_t, float *, size_t, uint32_t *, size_t) {}
void bxr_copy_materials(uint64_t, float *, size_t) {}
}

WorldRenderer::~WorldRenderer() = default;
void WorldRenderer::set_materials(const float *, uint32_t n) { assert(n == 1); ++materials; }
void WorldRenderer::set_mesh(uint32_t id, const float *, uint32_t, const uint32_t *, uint32_t, bool streams) {
  assert(streams == (id == 2));
  uploaded.push_back(id);
}

int main() {
  std::string error;
  assert(!WorldModule::open(nullptr, error) && !error.empty());
  assert(entered == 1 && left == 1 && freed == 0);
  handle = 5;
  WorldRenderer renderer;
  auto world = WorldModule::open(nullptr, error);
  assert(world && error.empty());
  const auto check = [&](std::vector<uint32_t> seen, std::vector<uint32_t> changed) {
    inspected.clear();
    uploaded.clear();
    assert(world->step(1.0 / 90) && world->sync(renderer));
    assert(inspected == seen && uploaded == changed);
  };
  check({0, 1, 2}, {0, 1, 2});  // Zero and UINT32_MAX are valid initial revisions.
  check({}, {});
  ++stream;
  check({2}, {2});
  ++revision;
  check({0, 1, 2}, {});
  count = 2;
  ++stream;
  check({0, 1}, {});
  count = 3;
  check({0, 1, 2}, {2});
  assert(materials == 1);
  world->forget_uploads();
  check({0, 1, 2}, {0, 1, 2});
  assert(materials == 2);
  world.reset();
  assert(entered == 2 && left == 2 && freed == 1);
  world = WorldModule::open(nullptr, error);
  trap = true;
  assert(!world->step(0) && world->error() == "test trap");
  world.reset();
  assert(entered == 3 && left == 3 && freed == 1);
}
