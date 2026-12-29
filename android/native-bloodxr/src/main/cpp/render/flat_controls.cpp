#include "flat_controls.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>

#include "../abi.h"

namespace aura::render {
namespace {

constexpr double kNear = 0.05;
constexpr double kFar = 2000;
constexpr double kMaxPitch = 1.5;
/** The vertical field of view on a landscape screen. */
constexpr double kFov = 1.1;
constexpr double kEyeHeight = 1.6;
/** How far a pinch may carry somebody from where they started, so that nobody walks out of a world. */
constexpr double kMaxWalk = 2.5;

// How far the hand sits from the line of sight, in head space, and how far a controller's nose is from
// its grip. The engine fits its tools to these.
constexpr double kReach = 0.5;
constexpr double kHandX = 0.13;
constexpr double kHandY = -0.16;
constexpr double kHandZ = 0.03;
constexpr double kGripBack = 0.05;
constexpr double kGripDown = 0.016;
constexpr double kGripTilt = M_PI / 4;
/** Extra reach per unit of upward aim: the forward half of a throw. */
constexpr double kLift = 0.8;

constexpr double kVelocityWindow = 0.06;
constexpr float kSlop = 8;
/** A first finger waits this long before it presses, in case a second one is on its way. */
constexpr double kTouchWait = 0.05;

}  // namespace

void FlatControls::resize(float width, float height) {
  const double new_width = std::max(width, 1.0f);
  const double new_height = std::max(height, 1.0f);
  // Touches already down keep their place on the picture when the view changes shape.
  const double scale_x = new_width / width_, scale_y = new_height / height_;
  for (Finger &finger : fingers_) {
    if (finger.id < 0) continue;
    finger.x = static_cast<float>(finger.x * scale_x);
    finger.y = static_cast<float>(finger.y * scale_y);
    finger.start_x = static_cast<float>(finger.start_x * scale_x);
    finger.start_y = static_cast<float>(finger.start_y * scale_y);
  }
  width_ = new_width;
  height_ = new_height;
  fit_lens();
}

// At a fixed vertical angle a tall screen becomes a keyhole and a wide one a fisheye, so both give way.
void FlatControls::fit_lens() {
  const double aspect = width_ / height_;
  double tan = std::tan(kFov / 2);
  const double narrow = 0.47 / aspect, wide = 1.2 / aspect;
  if (tan < narrow) tan = std::min(narrow, 0.95);
  if (tan > wide) tan = wide;
  tan_y_ = tan;
  tan_x_ = tan * aspect;
}

// ── Touches ─────────────────────────────────────────────────────────────────────────────────────────

void FlatControls::aim(float x, float y) {
  hand_.x = std::clamp(x / width_ * 2 - 1, -1.0, 1.0);
  hand_.y = std::clamp(1 - y / height_ * 2, -1.0, 1.0);
}

void FlatControls::finger_down(int id, float x, float y) {
  if (id < 0 || fingers_[0].id == id || fingers_[1].id == id) return;
  Finger *finger = fingers_[0].id < 0 ? &fingers_[0] : fingers_[1].id < 0 ? &fingers_[1] : nullptr;
  if (!finger) return;
  Finger &other = finger == &fingers_[0] ? fingers_[1] : fingers_[0];
  *finger = {id, x, y, x, y, false};
  if (other.id >= 0) {
    // With something in hand the new finger looks around while the first keeps hold of it. Otherwise
    // both look around, and the first never pressed.
    finger->looks = true;
    if (hand_.waiting) {
      hand_.waiting = false;
      other.looks = true;
    }
    return;
  }
  hand_.count = 0;  // The hand jumps here, and that is not a throw.
  aim(x, y);
  hand_.down_x = hand_.x;
  hand_.down_y = hand_.y;
  hand_.waiting = true;
  hand_.moved = hand_.lifted = false;
  hand_.wait_frames = 0;
  hand_.wait_time = 0;
}

void FlatControls::finger_move(int id, float x, float y) {
  Finger *finger = fingers_[0].id == id ? &fingers_[0] : fingers_[1].id == id ? &fingers_[1] : nullptr;
  if (!finger || id < 0) return;
  const Finger &other = finger == &fingers_[0] ? fingers_[1] : fingers_[0];
  if (!finger->looks) {
    aim(x, y);
    if (std::hypot(x - finger->start_x, y - finger->start_y) > kSlop) hand_.moved = true;
  } else {
    const bool pair = other.id >= 0 && other.looks;
    const double radians = 2 * tan_y_ / height_ * (pair ? 0.5 : 1);
    turn((x - finger->x) * radians, (y - finger->y) * radians);
    if (pair) {
      const double from = std::max(std::hypot(finger->x - other.x, finger->y - other.y), 20.0f);
      const double to = std::max(std::hypot(x - other.x, y - other.y), 20.0f);
      walk_ += std::log(to / from) * 2.5;
    }
  }
  finger->x = x;
  finger->y = y;
}

void FlatControls::finger_up(int id, float x, float y, bool cancelled) {
  Finger *finger = fingers_[0].id == id ? &fingers_[0] : fingers_[1].id == id ? &fingers_[1] : nullptr;
  if (!finger || id < 0) return;
  finger->id = -1;
  if (finger->looks) return;
  if (cancelled) {
    hand_.cancelled |= hand_.held;
    hand_.waiting = hand_.tapped = false;
  } else if (hand_.waiting || hand_.held) {
    aim(x, y);
  }
  hand_.held = false;
  hand_.lifted = true;
}

void FlatControls::hover(float x, float y) {
  if (fingers_[0].id < 0 && fingers_[1].id < 0) aim(x, y);
}

void FlatControls::wheel(float notches) {
  wheel_ += notches;
}

void FlatControls::turn(double yaw, double pitch) {
  if (!std::isfinite(yaw) || !std::isfinite(pitch)) return;
  const double before = pitch_;
  yaw_ = std::remainder(yaw_ + yaw, 2 * M_PI);
  pitch_ = std::clamp(before + pitch, -kMaxPitch, kMaxPitch);
  look_x_ -= yaw;
  look_y_ += pitch_ - before;
}

void FlatControls::drag_view(float dx, float dy) {
  const double radians = 2 * tan_y_ / height_;
  turn(dx * radians, dy * radians);
}

void FlatControls::look_from(float pitch) {
  pitch_ = start_pitch_ = std::clamp<double>(pitch, -kMaxPitch, kMaxPitch);
}

void FlatControls::recenter() {
  head_ = {0, kEyeHeight, 0};
  yaw_ = walk_ = 0;
  pitch_ = start_pitch_;
  hand_.count = 0;
}

void FlatControls::release() {
  for (Finger &finger : fingers_) finger.id = -1;
  hand_.cancelled |= hand_.held;
  hand_.held = hand_.tapped = hand_.waiting = false;
}

// ── Every frame ─────────────────────────────────────────────────────────────────────────────────────

void FlatControls::pointed(float metres) {
  // The hand is beside the eye, so the point is further along the line of sight than along the ray.
  const double across = double{metres} * metres - apart_ + along_ * along_;
  if (across > 0) distance_ = along_ + std::sqrt(across);
}

void FlatControls::write(float *input, double dt) {
  if (dt == 0) {
    hand_.count = 0;
    hand_.tapped = false;
    walk_ = wheel_ = look_x_ = look_y_ = 0;
  }
  clock_ += dt;
  const double step = walk_ * (1 - std::exp(-dt * 18));
  walk_ -= step;
  head_[0] -= std::sin(yaw_) * step;
  head_[2] -= std::cos(yaw_) * step;
  const double away = std::hypot(head_[0], head_[2]);
  if (away > kMaxWalk) {
    head_[0] *= kMaxWalk / away;
    head_[2] *= kMaxWalk / away;
  }
  focus_ += (distance_ - focus_) * (1 - std::exp(-dt * 25));

  input[IN_MODE] = MODE_FLAT;
  input[IN_DEVICE] = DEVICE_PHONE;
  input[IN_VIEW_COUNT] = 1;
  input[IN_BLEND] = BLEND_OPAQUE;
  input[IN_PLANE_COUNT] = input[IN_LIGHT] = 0;
  input[IN_POINTERS] = input[IN_POINTERS + POINTER_STRIDE] = POINTER_NONE;
  write_head(input);
  write_left_hand(input);
  write_right_hand(input, dt);
  float *desktop = input + IN_DESKTOP;
  desktop[DESK_WHEEL] = static_cast<float>(wheel_);
  desktop[DESK_LOOK_X] = static_cast<float>(look_x_);
  desktop[DESK_LOOK_Y] = static_cast<float>(look_y_);
  wheel_ = look_x_ = look_y_ = 0;
}

void FlatControls::write_head(float *input) const {
  const double sy = std::sin(yaw_ / 2), cy = std::cos(yaw_ / 2), sx = std::sin(pitch_ / 2), cx = std::cos(pitch_ / 2);
  const double pose[7] = {head_[0], head_[1], head_[2], cy * sx, sy * cx, -sy * sx, cy * cx};
  for (int i = 0; i < 7; i++) input[IN_HEAD + i] = static_cast<float>(pose[i]);

  // The inverse of the head's pose: its axes as rows, and the world's origin as the head sees it.
  const double sin_y = std::sin(yaw_), cos_y = std::cos(yaw_), sin_p = std::sin(pitch_), cos_p = std::cos(pitch_);
  const double right[3] = {cos_y, 0, -sin_y};
  const double up[3] = {sin_y * sin_p, cos_p, cos_y * sin_p};
  const double back[3] = {sin_y * cos_p, -sin_p, cos_y * cos_p};
  float *view = input + IN_VIEWS;
  for (int c = 0; c < 3; c++) {
    view[c * 4] = static_cast<float>(right[c]);
    view[c * 4 + 1] = static_cast<float>(up[c]);
    view[c * 4 + 2] = static_cast<float>(back[c]);
    view[c * 4 + 3] = 0;
  }
  const auto from_origin = [this](const double (&axis)[3]) {
    return static_cast<float>(-(axis[0] * head_[0] + axis[1] * head_[1] + axis[2] * head_[2]));
  };
  view[12] = from_origin(right);
  view[13] = from_origin(up);
  view[14] = from_origin(back);
  view[15] = 1;

  float *projection = view + 16;
  std::fill(projection, projection + 16, 0.0f);
  projection[0] = static_cast<float>(1 / tan_x_);
  projection[5] = static_cast<float>(1 / tan_y_);
  projection[10] = static_cast<float>((kFar + kNear) / (kNear - kFar));
  projection[11] = -1;
  projection[14] = static_cast<float>(2 * kFar * kNear / (kNear - kFar));
}

/** By the hip and pointing at the floor, so its ray never lands on anything. */
void FlatControls::write_left_hand(float *input) const {
  float *hand = input + IN_HANDS;
  hand[HAND_KIND] = HAND_CONTROLLER;
  hand[HAND_TRACKED] = TRACKED_GRIP | TRACKED_AIM;
  const double at[3] = {-0.22, -0.5, -0.18};
  const double aim[4] = {std::sin(-0.55), 0, 0, std::cos(-0.55)};
  const double body[4] = {0, std::sin(yaw_ / 2), 0, std::cos(yaw_ / 2)};
  double grip[7];
  write_poses(hand, at, aim, body, grip);
}

void FlatControls::write_right_hand(float *input, double dt) {
  // The first frame of a touch only aims, so whatever is touched gets to notice the hand first.
  if (hand_.waiting) {
    // The first frame's `dt` includes time from before the touch.
    if (hand_.wait_frames > 0) hand_.wait_time += dt;
    if (hand_.wait_frames++ > 0 && (hand_.lifted || hand_.moved || hand_.wait_time >= kTouchWait)) {
      hand_.waiting = false;
      hand_.tapped = true;
      hand_.held = !hand_.lifted;
    }
  }
  // The frame that aims and the frame that presses must pick the same spot, even if the finger went on.
  const bool down = hand_.waiting || hand_.tapped;
  const double cursor_x = down ? hand_.down_x : hand_.x, cursor_y = down ? hand_.down_y : hand_.y;
  const bool pressed = hand_.held || hand_.tapped;
  hand_.tapped = false;

  float *desktop = input + IN_DESKTOP;
  desktop[DESK_X] = static_cast<float>(cursor_x);
  desktop[DESK_Y] = static_cast<float>(cursor_y);
  // Some worlds listen for a mouse button rather than a hand.
  desktop[DESK_BUTTONS] = pressed ? 1 : 0;

  float *hand = input + IN_HANDS + HAND_STRIDE;
  hand[HAND_KIND] = HAND_CONTROLLER;
  hand[HAND_TRACKED] = TRACKED_GRIP | TRACKED_AIM;
  hand[HAND_TOUCHES] = pressed ? BTN_TRIGGER : 0;
  hand[HAND_BUTTONS] = (pressed ? BTN_TRIGGER : 0) + (hand_.cancelled ? BTN_CANCEL : 0);
  hand[HAND_TRIGGER] = pressed ? 1 : 0;
  hand_.cancelled = false;

  // The line of sight through the cursor, in head space. The hand hangs low and right of it.
  double sight[3] = {cursor_x * tan_x_, cursor_y * tan_y_, -1};
  const double n = 1 / std::sqrt(sight[0] * sight[0] + sight[1] * sight[1] + 1);
  for (double &axis : sight) axis *= n;
  const double arc = 1 + kLift * sight[1];
  const double reach = kReach * arc;
  const double aside = std::min(arc, 1.0);
  // Tucked in on narrow screens and towards the edges, or the hand would leave the picture.
  const double slim = std::clamp(tan_x_ / 0.8, 0.5, 1.0);
  const double inside = 1 - 0.8 * std::max(cursor_x, 0.0);
  const double at[3] = {
      sight[0] * reach + kHandX * aside * slim * inside,
      sight[1] * reach + kHandY * aside * (1 - 0.8 * std::max(-cursor_y, 0.0)),
      sight[2] * reach + kHandZ * aside * inside,
  };
  along_ = at[0] * sight[0] + at[1] * sight[1] + at[2] * sight[2];
  apart_ = at[0] * at[0] + at[1] * at[1] + at[2] * at[2];
  // Its ray meets the line of sight at the thing under the cursor, and never behind the hand.
  const double focus = std::max(focus_, reach + 0.15);
  double ray[3];
  for (int i = 0; i < 3; i++) ray[i] = sight[i] * focus - at[i];
  const double f = 1 / std::sqrt(ray[0] * ray[0] + ray[1] * ray[1] + ray[2] * ray[2]);
  for (double &axis : ray) axis *= f;
  // The shortest turn from straight ahead.
  const double w = 1 - ray[2];
  const double s = 1 / std::sqrt(ray[1] * ray[1] + ray[0] * ray[0] + w * w);
  const double aim[4] = {ray[1] * s, -ray[0] * s, 0, w * s};
  const double sy = std::sin(yaw_ / 2), cy = std::cos(yaw_ / 2), sx = std::sin(pitch_ / 2), cx = std::cos(pitch_ / 2);
  const double head[4] = {cy * sx, sy * cx, -sy * sx, cy * cx};
  double grip[7];
  write_poses(hand, at, aim, head, grip);
  write_velocity(hand, grip);
}

/** Takes `aim`, which has no z part, in the space of `body` at the head. */
void FlatControls::write_poses(float *hand, const double (&at)[3], const double (&aim)[4], const double (&q)[4], double (&grip)[7]) const {
  const auto rotate = [](const double (&r)[4], const double (&v)[3], double (&to)[3]) {
    const double tx = 2 * (r[1] * v[2] - r[2] * v[1]), ty = 2 * (r[2] * v[0] - r[0] * v[2]), tz = 2 * (r[0] * v[1] - r[1] * v[0]);
    to[0] = v[0] + r[3] * tx + r[1] * tz - r[2] * ty;
    to[1] = v[1] + r[3] * ty + r[2] * tx - r[0] * tz;
    to[2] = v[2] + r[3] * tz + r[0] * ty - r[1] * tx;
  };
  double place[3];
  rotate(q, at, place);
  for (int i = 0; i < 3; i++) place[i] += head_[i];
  const double turned[4] = {
      q[3] * aim[0] + q[0] * aim[3] - q[2] * aim[1],
      q[3] * aim[1] + q[1] * aim[3] + q[2] * aim[0],
      q[2] * aim[3] + q[0] * aim[1] - q[1] * aim[0],
      q[3] * aim[3] - q[0] * aim[0] - q[1] * aim[1],
  };
  for (int i = 0; i < 3; i++) hand[HAND_AIM + i] = static_cast<float>(place[i]);
  for (int i = 0; i < 4; i++) hand[HAND_AIM + 3 + i] = static_cast<float>(turned[i]);

  const double to_grip[3] = {0, -kGripDown, kGripBack};
  double shift[3];
  rotate(turned, to_grip, shift);
  const double sin = std::sin(kGripTilt / 2), cos = std::cos(kGripTilt / 2);
  for (int i = 0; i < 3; i++) grip[i] = place[i] + shift[i];
  for (int i = 0; i < 4; i++) grip[3 + i] = turned[i];
  const double tilted[4] = {
      turned[0] * cos + turned[3] * sin, turned[1] * cos + turned[2] * sin,
      turned[2] * cos - turned[1] * sin, turned[3] * cos - turned[0] * sin,
  };
  for (int i = 0; i < 3; i++) hand[HAND_GRIP + i] = static_cast<float>(grip[i]);
  for (int i = 0; i < 4; i++) hand[HAND_GRIP + 3 + i] = static_cast<float>(tilted[i]);
}

/** Speed over a short window, because touches and frames don't line up one to one. */
void FlatControls::write_velocity(float *hand, const double (&pose)[7]) {
  constexpr int kSize = 16;
  const Sample *from = nullptr;
  for (int back = 1; back <= hand_.count; back++) {
    const Sample &sample = hand_.samples[(hand_.next - back + kSize) % kSize];
    if (from && clock_ - sample.time > kVelocityWindow) break;
    from = &sample;
  }
  double linear[3] = {}, angular[3] = {};
  const double span = from ? clock_ - from->time : 0;
  if (span > 0) {
    for (int i = 0; i < 3; i++) linear[i] = (pose[i] - from->pose[i]) / span;
    const double x = -from->pose[3], y = -from->pose[4], z = -from->pose[5], w = from->pose[6];
    const double dw = pose[6] * w - pose[3] * x - pose[4] * y - pose[5] * z;
    const double turn[3] = {
        pose[6] * x + pose[3] * w + pose[4] * z - pose[5] * y,
        pose[6] * y - pose[3] * z + pose[4] * w + pose[5] * x,
        pose[6] * z + pose[3] * y - pose[4] * x + pose[5] * w,
    };
    const double sin = std::sqrt(turn[0] * turn[0] + turn[1] * turn[1] + turn[2] * turn[2]);
    if (sin > 1e-9) {
      const double rate = 2 * std::atan2(sin, std::abs(dw)) * (dw < 0 ? -1 : 1) / (sin * span);
      for (int i = 0; i < 3; i++) angular[i] = turn[i] * rate;
    }
  }
  for (int i = 0; i < 3; i++) {
    hand[HAND_LINEAR_VEL + i] = static_cast<float>(linear[i]);
    hand[HAND_ANGULAR_VEL + i] = static_cast<float>(angular[i]);
  }
  Sample &sample = hand_.samples[hand_.next];
  sample.time = clock_;
  std::copy(std::begin(pose), std::end(pose), sample.pose.begin());
  hand_.next = (hand_.next + 1) % kSize;
  hand_.count = std::min(hand_.count + 1, kSize);
}

}  // namespace aura::render
