// Checks how touches on a flat screen become a head and hands. Run by tests/android-worlds.test.mjs:
//   g++ -std=c++20 -I src/main/cpp src/test/cpp/controls_check.cpp src/main/cpp/render/flat_controls.cpp
#include <cmath>
#include <cstdio>
#include <vector>

#include "abi.h"
#include "render/flat_controls.hpp"

using namespace aura::render;

namespace {

constexpr double kFrame = 1.0 / 60;
int failures = 0;

void expect(bool fine, const char *what) {
  std::printf("%s %s\n", fine ? "ok  " : "FAIL", what);
  if (!fine) failures++;
}

bool near(double a, double b, double by = 1e-3) { return std::abs(a - b) < by; }

struct Screen {
  FlatControls controls;
  std::vector<float> input = std::vector<float>(IN_WORDS);

  Screen() {
    controls.resize(800, 500);
    frame(0);
  }
  void frame(double dt = kFrame) { controls.write(input.data(), dt); }
  const float *right() const { return input.data() + IN_HANDS + HAND_STRIDE; }
  bool pressed() const { return static_cast<int>(right()[HAND_BUTTONS]) & BTN_TRIGGER; }
  bool cancelled() const { return static_cast<int>(right()[HAND_BUTTONS]) & BTN_CANCEL; }
};

void turned(const float *q, const double (&v)[3], double (&to)[3]) {
  const double tx = 2 * (q[1] * v[2] - q[2] * v[1]), ty = 2 * (q[2] * v[0] - q[0] * v[2]), tz = 2 * (q[0] * v[1] - q[1] * v[0]);
  to[0] = v[0] + q[3] * tx + q[1] * tz - q[2] * ty;
  to[1] = v[1] + q[3] * ty + q[2] * tx - q[0] * tz;
  to[2] = v[2] + q[3] * tz + q[0] * ty - q[1] * tx;
}

/** Where a place in the world lands on the screen, -1..1 each way. */
void project(const float *view, const double (&p)[3], double &x, double &y) {
  double eye[3];
  for (int r = 0; r < 3; r++) eye[r] = view[r] * p[0] + view[4 + r] * p[1] + view[8 + r] * p[2] + view[12 + r];
  x = eye[0] * view[16] / -eye[2];
  y = eye[1] * view[21] / -eye[2];
}

void a_tap_shorter_than_a_frame_is_seen_once() {
  Screen s;
  s.controls.finger_down(1, 400, 250);
  s.controls.finger_up(1, 400, 250, false);
  s.frame();
  expect(!s.pressed(), "the first frame of a touch only aims");
  s.frame();
  expect(s.pressed(), "a quick tap presses");
  s.frame();
  expect(!s.pressed(), "a quick tap presses for one frame");
}

void a_held_finger_stays_pressed() {
  Screen s;
  s.controls.finger_down(1, 400, 250);
  for (int i = 0; i < 6; i++) s.frame();
  expect(s.pressed(), "holding still presses after a moment");
  for (int i = 0; i < 30; i++) s.frame();
  expect(s.pressed(), "holding keeps hold");
  s.controls.finger_up(1, 400, 250, false);
  s.frame();
  expect(!s.pressed() && !s.cancelled(), "letting go lets go");
}

void a_touch_the_system_takes_is_not_a_release() {
  Screen s;
  s.controls.finger_down(1, 400, 250);
  for (int i = 0; i < 6; i++) s.frame();
  s.controls.finger_up(1, 400, 250, true);
  s.frame();
  expect(!s.pressed() && s.cancelled(), "a touch taken away says it was cancelled");
  s.frame();
  expect(!s.cancelled(), "and says so once");
}

void a_repeated_pointer_id_cannot_stick() {
  Screen s;
  s.controls.finger_down(1, 300, 250);
  s.controls.finger_down(1, 500, 250);  // A repeated down for the same pointer is not a second finger.
  for (int i = 0; i < 6; i++) s.frame();
  expect(s.pressed(), "a repeated pointer id does not turn one finger into two");
  s.controls.finger_up(1, 300, 250, false);
  s.frame();
  expect(!s.pressed(), "letting go of it lets go");
  s.controls.finger_down(2, 600, 250);
  for (int i = 0; i < 6; i++) s.frame();
  expect(s.pressed(), "and no phantom finger blocks the next touch");
}

void an_invalid_pointer_id_is_ignored() {
  Screen s;
  s.controls.finger_down(-1, 400, 250);
  for (int i = 0; i < 6; i++) s.frame();
  expect(!s.pressed(), "a negative pointer id presses nothing");
  s.controls.finger_down(1, 400, 250);
  for (int i = 0; i < 6; i++) s.frame();
  expect(s.pressed(), "and the next real finger still works");
}

void resizing_does_not_jump_or_walk() {
  Screen s;
  s.controls.finger_down(1, 300, 250);
  s.controls.finger_down(2, 500, 250);
  s.frame();
  // Half as wide: the same two fingers are now at half the old coordinates.
  s.controls.resize(400, 500);
  s.controls.finger_move(1, 150, 250);
  s.controls.finger_move(2, 250, 250);
  s.frame();
  expect(near(s.input[IN_HEAD + 4], 0) && near(s.input[IN_HEAD + 2], 0), "resizing does not turn or walk");
  expect(!s.pressed(), "and does not press");
}

void two_fingers_look_and_never_press() {
  Screen s;
  s.controls.finger_down(1, 300, 250);
  s.controls.finger_down(2, 500, 250);
  bool pressed = false;
  for (int i = 1; i <= 10; i++) {
    s.controls.finger_move(1, 300 + i * 10, 250);
    s.controls.finger_move(2, 500 + i * 10, 250);
    s.frame();
    pressed |= s.pressed();
  }
  expect(!pressed, "two fingers never press");
  expect(s.input[IN_HEAD + 4] > 0.02, "dragging right looks left, like dragging the picture");
}

void a_pinch_walks_but_not_away() {
  Screen s;
  s.controls.finger_down(1, 390, 250);
  s.controls.finger_down(2, 410, 250);
  for (int i = 0; i < 20; i++) {
    s.controls.finger_move(1, 390, 250);
    s.controls.finger_move(2, 410, 250);
    s.controls.finger_move(1, 5, 250);
    s.controls.finger_move(2, 795, 250);
    s.frame();
  }
  for (int i = 0; i < 60; i++) s.frame();
  expect(s.input[IN_HEAD + 2] < -0.5, "spreading two fingers walks forward");
  for (int i = 0; i < 40; i++) {
    s.controls.finger_up(1, 5, 250, false);
    s.controls.finger_up(2, 795, 250, false);
    s.controls.finger_down(1, 390, 250);
    s.controls.finger_down(2, 410, 250);
    s.controls.finger_move(1, 5, 250);
    s.controls.finger_move(2, 795, 250);
    for (int f = 0; f < 10; f++) s.frame();
  }
  expect(std::hypot(s.input[IN_HEAD], s.input[IN_HEAD + 2]) <= 2.501, "nobody walks out of a world");
  s.controls.recenter();
  s.frame();
  expect(near(s.input[IN_HEAD], 0) && near(s.input[IN_HEAD + 2], 0) && near(s.input[IN_HEAD + 1], 1.6), "back to the start");
}

void the_ray_ends_under_the_finger() {
  for (const auto &[x, y] : {std::pair{400.f, 250.f}, {120.f, 90.f}, {700.f, 420.f}}) {
    Screen s;
    s.controls.turn(0.6, -0.3);
    s.controls.finger_down(1, x, y);
    s.frame();
    // The world found something 2 m along the ray. The next frames point at it.
    for (int i = 0; i < 120; i++) {
      s.controls.pointed(2);
      s.frame();
    }
    double along[3], at[3], sx, sy;
    turned(s.right() + HAND_AIM + 3, {0, 0, -2}, along);
    for (int i = 0; i < 3; i++) at[i] = s.right()[HAND_AIM + i] + along[i];
    project(s.input.data() + IN_VIEWS, at, sx, sy);
    expect(near(sx, x / 400 - 1, 0.01) && near(sy, 1 - y / 250, 0.01), "what the hand points at is under the finger");
  }
}

void the_view_is_the_inverse_of_the_head() {
  Screen s;
  s.controls.turn(-1.1, 0.4);
  s.frame();
  double ahead[3], at[3], x, y;
  turned(s.input.data() + IN_HEAD + 3, {0, 0, -5}, ahead);
  for (int i = 0; i < 3; i++) at[i] = s.input[IN_HEAD + i] + ahead[i];
  project(s.input.data() + IN_VIEWS, at, x, y);
  expect(near(x, 0) && near(y, 0), "straight ahead is the middle of the picture");
}

void a_pause_passes_nothing_stale_on() {
  Screen s;
  s.controls.wheel(3);
  s.controls.turn(0.5, 0);
  s.frame(0);
  s.frame();
  expect(s.input[IN_DESKTOP + DESK_WHEEL] == 0 && s.input[IN_DESKTOP + DESK_LOOK_X] == 0, "time jumping forgets what built up");
  expect(near(s.right()[HAND_LINEAR_VEL], 0), "and the hand did not fly");
}

void every_number_is_finite() {
  Screen s;
  s.controls.resize(0, 0);
  s.controls.turn(NAN, 1);
  s.controls.finger_down(1, 1e6f, -1e6f);
  s.controls.pointed(0);
  bool fine = true;
  for (int i = 0; i < 10; i++) {
    s.frame();
    for (float value : s.input) fine &= std::isfinite(value);
  }
  expect(fine, "odd input never reaches a world");
}

}  // namespace

int main() {
  a_tap_shorter_than_a_frame_is_seen_once();
  a_held_finger_stays_pressed();
  a_touch_the_system_takes_is_not_a_release();
  a_repeated_pointer_id_cannot_stick();
  an_invalid_pointer_id_is_ignored();
  resizing_does_not_jump_or_walk();
  two_fingers_look_and_never_press();
  a_pinch_walks_but_not_away();
  the_ray_ends_under_the_finger();
  the_view_is_the_inverse_of_the_head();
  a_pause_passes_nothing_stale_on();
  every_number_is_finite();
  return failures == 0 ? 0 : 1;
}
