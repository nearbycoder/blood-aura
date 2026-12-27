// A world on a flat screen: what the app's window, the phone's full screen and the desktop preview share.
#pragma once

#include <memory>
#include <string>

#include "flat_controls.hpp"
#include "world_module.hpp"
#include "world_renderer.hpp"

namespace aura::render {

class FlatSession {
 public:
  explicit FlatSession(std::unique_ptr<WorldModule> world) : world_(std::move(world)) {}

  /** Call with a new GL context current, before the first frame and after a lost context. */
  bool start_graphics() {
    renderer_.context_lost();
    world_->forget_uploads();
    return renderer_.create();
  }

  /** Moves the world on and draws it. False once the world has stopped. */
  bool frame(const Target &target, double dt) {
    controls_.write(world_->input(), dt);
    if (!world_->step(dt)) return false;
    world_->sync(renderer_);
    renderer_.begin(*world_, 1);
    renderer_.draw(*world_, 0, target);
    // Nothing under the finger keeps the last distance. Jumping back would move the ray, which could
    // find the thing again, and flicker.
    const float metres = world_->out_float(OUT_POINTED);
    if (metres > 0) controls_.pointed(metres);
    return true;
  }

  FlatControls &controls() { return controls_; }
  WorldModule &world() { return *world_; }
  WorldRenderer &renderer() { return renderer_; }
  const std::string &error() const { return world_->error().empty() ? renderer_.error() : world_->error(); }

 private:
  std::unique_ptr<WorldModule> world_;
  WorldRenderer renderer_;
  FlatControls controls_;
};

}  // namespace aura::render
