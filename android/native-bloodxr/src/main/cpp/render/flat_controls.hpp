// Turns touches on a flat screen into the head and two hands that a Blood XR world understands. A
// smaller version of the engine's own vendor/blood-xr/host/flat/controls.js, with the same feel: one
// finger is the right hand, two fingers look around and pinch to walk.
//
// Places are in dp from the top left of the view.
#pragma once

#include <array>
#include <cstdint>

namespace aura::render {

class FlatControls {
 public:
  /** The size of the view, in dp. */
  void resize(float width, float height);

  void finger_down(int id, float x, float y);
  void finger_move(int id, float x, float y);
  /** `cancelled` when the system took the touch away, which must not count as letting go of something. */
  void finger_up(int id, float x, float y, bool cancelled);
  /** A mouse, trackpad or stylus over the view with nothing pressed. */
  void hover(float x, float y);
  /** Notches of a scroll wheel, positive away from the person. */
  void wheel(float notches);
  /** Turns the head, in radians: left and up are positive. */
  void turn(double yaw, double pitch);
  /** Turns the head as if the picture had been dragged by so many dp. */
  void drag_view(float dx, float dy);
  /** How far up the person looks to begin with, in radians. Things on a table are below the eye. */
  void look_from(float pitch);
  /** Back to where the person started. */
  void recenter();
  /** Lets go of everything, for when the view goes away. */
  void release();

  /** Fills a world's input with one view. A `dt` of 0 means time jumped: nothing stale is passed on. */
  void write(float *input, double dt);
  /** The world found something this many metres along the right hand's ray. Keeps the ray on it. */
  void pointed(float metres);

 private:
  struct Finger { int id = -1; float x = 0, y = 0, start_x = 0, start_y = 0; bool looks = false; };
  struct Sample { double time = 0; std::array<double, 7> pose{}; };
  struct Hand {
    double x = 0.25, y = -0.3;
    double down_x = 0.25, down_y = -0.3;
    bool held = false;
    /** Pressed since the last frame, so a tap shorter than a frame is still seen once. */
    bool tapped = false;
    /** A finger is down but may be about to be joined by a second one. */
    bool waiting = false;
    bool moved = false;
    bool lifted = false;
    bool cancelled = false;
    int wait_frames = 0;
    double wait_time = 0;
    std::array<Sample, 16> samples{};
    int count = 0, next = 0;
  };

  void aim(float x, float y);
  void fit_lens();
  void write_head(float *input) const;
  void write_right_hand(float *input, double dt);
  void write_left_hand(float *input) const;
  void write_poses(float *hand, const double (&at)[3], const double (&aim)[4], const double (&body)[4], double (&grip)[7]) const;
  void write_velocity(float *hand, const double (&pose)[7]);

  double width_ = 1, height_ = 1;
  double tan_x_ = 1, tan_y_ = 0.6;
  std::array<double, 3> head_{0, 1.6, 0};
  double yaw_ = 0, pitch_ = 0, start_pitch_ = 0;
  double walk_ = 0;
  double wheel_ = 0, look_x_ = 0, look_y_ = 0;
  double clock_ = 0;
  double distance_ = 3, focus_ = 3;
  double along_ = 0, apart_ = 0;
  std::array<Finger, 2> fingers_{};
  Hand hand_;
};

}  // namespace aura::render
