#include "world_module.hpp"

#include <dlfcn.h>

#include <algorithm>
#include <cstring>

#include "world_renderer.hpp"

namespace aura::render {

struct WorldModule::Calls {
  uint64_t (*boot)(uint32_t *, size_t);
  void (*frame)(uint64_t, float *, size_t, uint32_t *, size_t, float *, size_t, uint32_t *, size_t,
                uint32_t *, size_t, float *, size_t);
  void (*mesh_info)(uint64_t, uint32_t, uint32_t *, size_t);
  void (*copy_mesh)(uint64_t, uint32_t, float *, size_t, uint32_t *, size_t);
  void (*copy_materials)(uint64_t, float *, size_t);
  void (*free)(uint64_t);
  int32_t (*trapped)();
  const char *(*why)();
  int32_t (*thread_enter)();
  void (*thread_leave)();
  // Only the main stage has this one.
  uint32_t (*command)(uint64_t, uint32_t, uint32_t, uint32_t, float, float, float);
};

namespace {

// More than any world in this repository asks for by far, so a damaged library can't ask for the moon.
constexpr uint32_t kMostInstances = 1u << 20;
constexpr uint32_t kMostDraws = 1u << 16;
constexpr uint32_t kMostEvents = 1u << 14;
constexpr uint32_t kMostMeshes = 1u << 14;

// What the engine's own host tells a world about a person who has chosen nothing: snap turning,
// 1.8 metres a second, darken at the edges, run by hand, automatic quality, full volume, usual menu.
constexpr float kUsualChoices[CHOICE_WORDS] = {0, 0, 2, 1.8f, 1, 1, QUALITY_AUTO, 1, 1};

template <class F>
bool find(void *library, const char *name, F &to) {
  void *at = dlsym(library, name);
  std::memcpy(&to, &at, sizeof at);
  return at != nullptr;
}

}  // namespace

std::unique_ptr<WorldModule> WorldModule::open(const char *library, std::string &error) {
  error.clear();
  void *lib = dlopen(library, RTLD_NOW | RTLD_LOCAL);
  if (!lib) {
    const char *why = dlerror();
    error = why ? why : "The library could not be opened.";
    return nullptr;
  }
  auto calls = std::make_unique<Calls>();
  const bool whole = find(lib, "bxr_boot", calls->boot) && find(lib, "bxr_frame", calls->frame)
      && find(lib, "bxr_mesh_info", calls->mesh_info) && find(lib, "bxr_copy_mesh", calls->copy_mesh)
      && find(lib, "bxr_copy_materials", calls->copy_materials) && find(lib, "bxr_free", calls->free)
      && find(lib, "blood_cdylib_last_trap", calls->trapped) && find(lib, "blood_last_trap_msg", calls->why)
      && find(lib, "blood_thread_enter", calls->thread_enter) && find(lib, "blood_thread_leave", calls->thread_leave);
  if (!whole) {
    error = std::string(library) + " is not a Blood XR world.";
    dlclose(lib);
    return nullptr;
  }
  find(lib, "aura_command", calls->command);

  std::unique_ptr<WorldModule> world(new WorldModule);
  world->library_ = lib;
  world->calls_ = std::move(calls);
  world->calls_->thread_enter();
  uint32_t cfg[CFG_WORDS] = {};
  world->world_ = world->calls_->boot(cfg, CFG_WORDS);
  if (world->trapped()) {
    error = world->error_;
    return nullptr;
  }
  if (cfg[CFG_VERSION] != VERSION) {
    error = "The world speaks contract " + std::to_string(cfg[CFG_VERSION]) + ", and this app " + std::to_string(VERSION) + ".";
    return nullptr;
  }
  if (cfg[CFG_MAX_INSTANCES] > kMostInstances || cfg[CFG_MAX_DRAWS] > kMostDraws || cfg[CFG_MAX_EVENTS] > kMostEvents) {
    error = "The world asks for more than this app can give it.";
    return nullptr;
  }
  if (!world->world_) {
    error = "The world did not start.";
    return nullptr;
  }
  world->input_.assign(IN_WORDS, 0);
  world->env_.assign(ENV_WORDS, 0);
  world->out_.assign(OUT_WORDS, 0);
  world->instances_.assign(size_t{cfg[CFG_MAX_INSTANCES]} * INSTANCE_STRIDE, 0);
  world->draws_.assign(size_t{cfg[CFG_MAX_DRAWS]} * DRAW_STRIDE, 0);
  world->events_.assign(size_t{cfg[CFG_MAX_EVENTS]} * EVENT_STRIDE, 0);
  world->input_[IN_BEAT] = NO_BEAT;
  std::copy(std::begin(kUsualChoices), std::end(kUsualChoices), world->input_.begin() + IN_CHOICES);
  return world;
}

WorldModule::~WorldModule() {
  // A world that has trapped keeps its state locked, and freeing it would trap again.
  if (world_ && error_.empty()) calls_->free(world_);
  if (calls_) calls_->thread_leave();
  // The library stays loaded: its runtime keeps thread-local state that must not lose its code.
}

bool WorldModule::trapped() {
  if (!calls_->trapped()) return false;
  const char *why = calls_->why();
  error_ = why && *why ? why : "The world stopped.";
  return true;
}

bool WorldModule::step(double dt) {
  if (!error_.empty()) return false;
  time_ += dt;
  input_[IN_TIME] = static_cast<float>(time_);
  input_[IN_DT] = static_cast<float>(dt);
  calls_->frame(world_, input_.data(), input_.size(), out_.data(), out_.size(), instances_.data(), instances_.size(),
                draws_.data(), draws_.size(), events_.data(), events_.size(), env_.data(), env_.size());
  return !trapped();
}

float WorldModule::out_float(uint32_t at) const {
  float value;
  std::memcpy(&value, &out_[at], sizeof value);
  return value;
}

uint32_t WorldModule::instance_count() const {
  return std::min<uint32_t>(out_[OUT_INSTANCES], instances_.size() / INSTANCE_STRIDE);
}

uint32_t WorldModule::draw_count() const { return std::min<uint32_t>(out_[OUT_DRAWS], draws_.size() / DRAW_STRIDE); }

uint32_t WorldModule::event_count() const { return std::min<uint32_t>(out_[OUT_EVENTS], events_.size() / EVENT_STRIDE); }

void WorldModule::forget_uploads() {
  uploaded_ = false;
  mesh_revisions_.clear();
  stream_ids_.clear();
}

bool WorldModule::sync(WorldRenderer &renderer) {
  if (!error_.empty()) return false;
  const uint32_t mesh_rev = out_[OUT_MESH_REV];
  const uint32_t stream_rev = out_[OUT_STREAM_REV];
  const uint32_t count = std::min(out_[OUT_MESH_COUNT], kMostMeshes);
  const size_t previous = mesh_revisions_.size();
  const bool table_changed = !uploaded_ || mesh_rev != mesh_rev_ || count != previous;
  if (table_changed || stream_rev != stream_rev_) {
    mesh_rev_ = mesh_rev;
    stream_rev_ = stream_rev;
    if (table_changed) {
      mesh_revisions_.resize(count);
      stream_ids_.clear();
    }
    // A full pass records the streaming IDs in draw order. A count change must
    // invalidate that list even when a world reuses its old table revision.
    const size_t visits = table_changed ? count : stream_ids_.size();
    for (uint32_t i = 0; i < visits; ++i) {
      const uint32_t id = table_changed ? i : stream_ids_[i];
      uint32_t info[MESH_INFO_WORDS] = {};
      calls_->mesh_info(world_, id, info, MESH_INFO_WORDS);
      if (trapped()) return false;
      const uint32_t vertices = info[0], indices = info[1], rev = info[2];
      const bool streams = info[MESH_VERTEX_ROOM] != 0;
      if (table_changed && streams) stream_ids_.push_back(id);
      if (id < previous && mesh_revisions_[id] == rev) continue;
      mesh_revisions_[id] = rev;
      vertices_.resize(size_t{vertices} * VERTEX_STRIDE);
      indices_.resize(indices);
      if (indices) calls_->copy_mesh(world_, id, vertices_.data(), vertices_.size(), indices_.data(), indices_.size());
      if (trapped()) return false;
      renderer.set_mesh(id, vertices_.data(), vertices, indices_.data(), indices, streams);
    }
  }
  if (!uploaded_ || out_[OUT_MATERIAL_REV] != material_rev_) {
    material_rev_ = out_[OUT_MATERIAL_REV];
    float materials[MAX_MATERIALS * MATERIAL_STRIDE] = {};
    calls_->copy_materials(world_, materials, MAX_MATERIALS * MATERIAL_STRIDE);
    if (trapped()) return false;
    renderer.set_materials(materials, out_[OUT_MATERIAL_COUNT]);
  }
  uploaded_ = true;
  return true;
}

bool WorldModule::command(uint32_t op, uint32_t a, uint32_t b, float x, float y, float z) {
  if (!error_.empty() || !calls_->command) return false;
  const bool done = calls_->command(world_, op, a, b, x, y, z) == 0;
  return !trapped() && done;
}

}  // namespace aura::render
