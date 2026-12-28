// Sound and haptic ABI checks independent of the Android audio driver.
#include <cassert>
#include <limits>
#include <vector>

#include "render/world_feedback.hpp"

using aura::render::WorldFeedback;

uint32_t word(float f) { return std::bit_cast<uint32_t>(f); }

int main() {
  float in[IN_WORDS] = {};
  in[IN_HEAD] = 2;
  in[IN_VIEWS] = 1;
  const auto nan = word(std::numeric_limits<float>::quiet_NaN());
  const auto inf = word(std::numeric_limits<float>::infinity());
  WorldFeedback feedback;
  const auto *v = feedback.words;
  assert(feedback.read(nullptr, 0, in, true) == 0);
  uint32_t events[][EVENT_STRIDE] = {
      {EVENT_HAPTIC, 0, word(.2f)}, {EVENT_HAPTIC, 1, word(.8f)}, {EVENT_HAPTIC, 1, nan},
      {EVENT_SOUND, SND_CLICK, word(.6f), word(.9f), word(4), 0, 0, word(1)},
      {EVENT_SOUND, SND_CHIME, word(.5f), word(3), nan, nan, nan, 0},
      {EVENT_STOP_SOUND, SND_CLICK},
  };
  assert(feedback.read(events[0], 6, in, true) == 13);
  assert(v[0] == .8f && v[1] == SND_CLICK && v[2] == .3f && v[3] == .9f && v[4] == 1);
  assert(v[5] == SND_CHIME && v[6] == .5f && v[7] == 2 && v[8] == 0);
  assert(v[9] == -static_cast<float>(SND_CLICK));
  in[IN_VIEWS] = -1;
  assert(feedback.read(events[3], 1, in, true) == 5 && v[4] == -1);
  assert(feedback.read(events[3], 1, in, false) == 5 && v[2] == .6f && v[4] == 0);
  uint32_t invalid[][EVENT_STRIDE] = {
      {EVENT_SOUND, SND_USER, word(1), word(1)}, {EVENT_SOUND, 0, word(1), word(1)},
      {EVENT_SOUND, SND_GRAB, nan, word(1)}, {EVENT_SOUND, SND_DROP, word(1), 0},
      {EVENT_SOUND, SND_DROP, word(1), inf}, {EVENT_SOUND, SND_DROP, word(1), word(1), 0, inf},
  };
  assert(feedback.read(invalid[0], 6, in, true) == 0);
  std::vector<uint32_t> burst(101 * EVENT_STRIDE);
  for (int i = 0; i < 100; ++i) std::copy_n(events[3], EVENT_STRIDE, burst.data() + i * EVENT_STRIDE);
  assert(feedback.read(burst.data(), 100, in, true) == WorldFeedback::kWords);
  burst[100 * EVENT_STRIDE] = EVENT_STOP_SOUND;
  assert(feedback.read(burst.data(), 101, in, true) == 5 && v[1] == 0);
}
