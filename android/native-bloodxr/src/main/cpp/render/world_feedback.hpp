// Translates the world's event words for SoundPool and the touch screen. The headset drives its own
// controller haptics. The render thread reuses one small buffer and never calls Java per event.
#pragma once

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstdint>

#include "../abi.h"

namespace aura::render {

struct WorldFeedback {
  // Word 0 is haptic strength. Each sound is (id, gain, rate, pan), negative ids stop a sound, 0 stops all.
  static constexpr int kWords = 1 + 4 * 32;
  float words[kWords];

  int read(const uint32_t *events, uint32_t count, const float *input, bool spatial) {
    words[0] = 0;
    int used = 1;
    for (uint32_t i = 0; i < count; ++i) {
      const uint32_t *event = events + i * EVENT_STRIDE;
      const uint32_t kind = event[EV_KIND], id = event[1];
      if (kind == EVENT_HAPTIC) {
        const float strength = std::bit_cast<float>(event[2]);
        if (std::isfinite(strength)) words[0] = std::clamp(strength, words[0], 1.0f);
        continue;
      }
      if (id > SND_BEAT) continue; // User samples are not part of the bundled bank.
      if (kind == EVENT_STOP_SOUND) {
        if (id == 0) used = 1; // Earlier play requests no longer matter.
        if (used == kWords) used -= 4; // Always make room for a stop.
        words[used++] = -static_cast<float>(id);
        words[used++] = 0;
        words[used++] = 0;
        words[used++] = 0;
        continue;
      }
      if (kind != EVENT_SOUND || !id || used == kWords) continue;
      float gain = std::bit_cast<float>(event[2]);
      const float rate = std::bit_cast<float>(event[3]);
      if (!std::isfinite(gain) || !std::isfinite(rate) || gain <= 0 || rate <= 0) continue;
      float pan = 0;
      // NaN in the first position means the sound is inside the head, as in the web mixer.
      const float px = std::bit_cast<float>(event[4]);
      if (!std::isnan(px)) {
        const float *head = input + IN_HEAD, *view = input + IN_VIEWS;
        const float x = px - head[0];
        const float y = std::bit_cast<float>(event[5]) - head[1];
        const float z = std::bit_cast<float>(event[6]) - head[2];
        const float d = std::sqrt(x * x + y * y + z * z);
        if (!std::isfinite(d)) continue;
        if (spatial && d > 0.001f) {
          float carry = std::bit_cast<float>(event[7]);
          if (!std::isfinite(carry) || carry <= 0) carry = 1;
          gain *= carry / std::max(carry, d);
          // The first row of the view matrix is the listener's right axis.
          const float direction = (x * view[0] + y * view[4] + z * view[8]) / d;
          if (std::isfinite(direction)) pan = std::clamp(direction, -1.0f, 1.0f);
        }
      }
      words[used++] = static_cast<float>(id);
      words[used++] = std::min(gain, 1.0f);
      words[used++] = std::clamp(rate, 0.5f, 2.0f);
      words[used++] = pan;
    }
    return used > 1 || words[0] > 0 ? used : 0;
  }
};

}  // namespace aura::render
