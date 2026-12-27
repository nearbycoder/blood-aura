// Header-only C++20 audio primitives for the Blood Aura NeuTTS pipeline.
//
// NeuTTS Mini emits 24 kHz mono float PCM while XREAL Aura's spatial audio
// sink consumes 48 kHz. This header provides:
//   - SpscPcmRing<CapacityPow2>: a cache-line padded, wait-free SPSC ring
//     buffer for moving PCM chunks from the synthesis thread to the audio
//     thread without allocating on the hot path.
//   - Hermite24to48Resampler: a 4-tap Catmull-Rom / cubic Hermite 24 kHz ->
//     48 kHz streaming upsampler with NaN sanitization and soft clipping.
//
// Both types are stack-embeddable and perform zero dynamic allocation.
#pragma once

#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace bloodaura::neutts::perf {

// Soft clip a sample to [-1.0f, 1.0f]. Non-finite inputs are sanitized to 0.
// Inside the linear knee the signal passes through untouched; above it a C1
// cubic shoulder compresses the signal smoothly to full scale.
inline float soft_clip_sample(float sample) noexcept {
    if (!std::isfinite(sample)) return 0.0f;
    if (sample >= 1.0f) return 1.0f;
    if (sample <= -1.0f) return -1.0f;

    constexpr float kKnee = 0.8f;
    const float magnitude = std::fabs(sample);
    if (magnitude <= kKnee) return sample;

    // Normalize to t in [0, 1] across the shoulder [knee, 1].
    constexpr float kWidth = 1.0f - kKnee;
    const float t = (magnitude - kKnee) / kWidth;
    // Cubic with g(0)=0, g(1)=1, g'(0)=1, g'(1)=0: g(t) = t + t^2 - t^3.
    const float shaped = kKnee + kWidth * (t + t * t - t * t * t);
    return std::copysign(shaped, sample);
}

// Lock-free single-producer / single-consumer PCM ring buffer.
//
// CapacityPow2 must be a power of two >= 2. Producer and consumer indices live
// on separate 64-byte cache lines to avoid false sharing; the sample storage is
// cache-line aligned as well. Positions are monotonic size_t counters and
// wrap-around is handled by masking into the sample array.
//
// Threading contract:
//   - push() is called by exactly one producer thread.
//   - pop(), available_read(), available_write() may be called by the consumer.
//   - reset() and counter resets are only safe while both sides are quiescent.
template <std::size_t CapacityPow2>
class alignas(64) SpscPcmRing {
    static_assert(CapacityPow2 >= 2, "SpscPcmRing capacity must be at least 2");
    static_assert((CapacityPow2 & (CapacityPow2 - 1)) == 0,
                  "SpscPcmRing capacity must be a power of two");
    static_assert(std::atomic<std::size_t>::is_always_lock_free,
                  "SpscPcmRing requires atomic size_t support");

public:
    static constexpr std::size_t kCapacity = CapacityPow2;
    static constexpr std::size_t kMask = CapacityPow2 - 1;
    static constexpr std::size_t kCacheLineBytes = 64;

    SpscPcmRing() noexcept = default;

    SpscPcmRing(const SpscPcmRing&) = delete;
    SpscPcmRing& operator=(const SpscPcmRing&) = delete;
    SpscPcmRing(SpscPcmRing&&) = delete;
    SpscPcmRing& operator=(SpscPcmRing&&) = delete;

    static constexpr std::size_t capacity() noexcept { return kCapacity; }

    // Producer: copy up to count samples from src. Returns the number accepted.
    // If fewer than count fit, the excess is counted as overrun samples.
    std::size_t push(const float* src, std::size_t count) noexcept {
        if (src == nullptr || count == 0) return 0;

        const std::size_t write = write_index_.value.load(std::memory_order_relaxed);
        const std::size_t read = read_index_.value.load(std::memory_order_acquire);
        const std::size_t used = write - read;
        const std::size_t space = kCapacity - used;
        const std::size_t accepted = count < space ? count : space;

        if (accepted < count) {
            overrun_.value.fetch_add(static_cast<std::uint64_t>(count - accepted),
                                     std::memory_order_relaxed);
        }
        if (accepted == 0) return 0;

        std::size_t index = write & kMask;
        for (std::size_t i = 0; i < accepted; ++i) {
            buffer_[index] = src[i];
            index = (index + 1) & kMask;
        }
        write_index_.value.store(write + accepted, std::memory_order_release);
        return accepted;
    }

    // Consumer: copy up to count samples into dst. Returns the number copied.
    // If fewer than count were available, the shortfall is counted as underrun
    // samples.
    std::size_t pop(float* dst, std::size_t count) noexcept {
        if (dst == nullptr || count == 0) return 0;

        const std::size_t read = read_index_.value.load(std::memory_order_relaxed);
        const std::size_t write = write_index_.value.load(std::memory_order_acquire);
        const std::size_t available = write - read;
        const std::size_t copied = count < available ? count : available;

        if (copied < count) {
            underrun_.value.fetch_add(static_cast<std::uint64_t>(count - copied),
                                      std::memory_order_relaxed);
        }
        if (copied == 0) return 0;

        std::size_t index = read & kMask;
        for (std::size_t i = 0; i < copied; ++i) {
            dst[i] = buffer_[index];
            index = (index + 1) & kMask;
        }
        read_index_.value.store(read + copied, std::memory_order_release);
        return copied;
    }

    std::size_t available_read() const noexcept {
        const std::size_t write = write_index_.value.load(std::memory_order_acquire);
        const std::size_t read = read_index_.value.load(std::memory_order_relaxed);
        return write - read;
    }

    std::size_t available_write() const noexcept {
        const std::size_t write = write_index_.value.load(std::memory_order_relaxed);
        const std::size_t read = read_index_.value.load(std::memory_order_acquire);
        return kCapacity - (write - read);
    }

    // Quiescent reset: clears indices and telemetry counters.
    void reset() noexcept {
        write_index_.value.store(0, std::memory_order_relaxed);
        read_index_.value.store(0, std::memory_order_relaxed);
        overrun_.value.store(0, std::memory_order_relaxed);
        underrun_.value.store(0, std::memory_order_relaxed);
    }

    std::uint64_t overrun_count() const noexcept {
        return overrun_.value.load(std::memory_order_relaxed);
    }

    std::uint64_t underrun_count() const noexcept {
        return underrun_.value.load(std::memory_order_relaxed);
    }

private:
    // Occupies its own 64-byte cache line.
    struct alignas(kCacheLineBytes) PaddedIndex {
        std::atomic<std::size_t> value{0};
    };

    struct alignas(kCacheLineBytes) PaddedCounter {
        std::atomic<std::uint64_t> value{0};
    };

    PaddedIndex write_index_{};
    PaddedIndex read_index_{};
    alignas(kCacheLineBytes) float buffer_[kCapacity]{};
    PaddedCounter overrun_{};
    PaddedCounter underrun_{};
};

// Streaming 24 kHz -> 48 kHz upsampler using 4-tap Catmull-Rom cubic Hermite
// interpolation at the exact midpoint (t = 0.5) between adjacent input
// samples. Each input sample yields two output samples; the filter looks ahead
// two input samples, so the last few outputs are emitted by flush(). Calling
// process() chunks followed by flush() always produces exactly 2 * N outputs
// for N pushed inputs. Non-finite inputs become 0 and every output passes
// through soft_clip_sample(), keeping it finite inside [-1.0f, 1.0f].
class Hermite24to48Resampler {
public:
    static constexpr std::size_t kInputRateHz = 24000;
    static constexpr std::size_t kOutputRateHz = 48000;
    static constexpr std::size_t kOutputsPerInput = 2;
    static constexpr std::size_t kLookaheadInputs = 2;

    Hermite24to48Resampler() noexcept = default;

    // Push a single input sample. Writes 2 samples into out_pair and returns 2
    // once the 2-sample lookahead is satisfied, otherwise returns 0.
    std::size_t push_sample(float sample, float* out_pair) noexcept {
        if (out_pair == nullptr) return 0;
        if (!std::isfinite(sample)) sample = 0.0f;

        if (count_ == 0) {
            xm3_ = sample;
            xm2_ = sample;
            xm1_ = sample;
            count_ = 1;
            return 0;
        }

        std::size_t produced = 0;
        if (count_ >= 2) {
            // Emit the pair for the interval [xm2_, xm1_].
            out_pair[0] = soft_clip_sample(xm2_);
            out_pair[1] = midpoint(xm3_, xm2_, xm1_, sample);
            produced = kOutputsPerInput;
        }

        xm3_ = xm2_;
        xm2_ = xm1_;
        xm1_ = sample;
        ++count_;
        return produced;
    }

    // Bulk streaming entry point. Requires output_capacity >= 2 * input_count;
    // when the buffer is too small nothing is consumed and 0 is returned.
    // Returns the number of output samples written (less than 2 * input_count
    // while the lookahead is still filling).
    std::size_t process(const float* input, std::size_t input_count, float* output,
                        std::size_t output_capacity) noexcept {
        if (input == nullptr || output == nullptr || input_count == 0) return 0;
        if (input_count > output_capacity / kOutputsPerInput) return 0;

        std::size_t written = 0;
        for (std::size_t i = 0; i < input_count; ++i) {
            float pair[kOutputsPerInput] = {0.0f, 0.0f};
            const std::size_t produced = push_sample(input[i], pair);
            if (produced == kOutputsPerInput) {
                output[written++] = pair[0];
                output[written++] = pair[1];
            }
        }
        return written;
    }

    // Drain the lookahead tail and reset the stream state. Requires capacity
    // for the remaining outputs (0, 2, or 4 floats); if insufficient, state is
    // left untouched and 0 is returned. Calling flush() on an empty stream
    // returns 0.
    std::size_t flush(float* output, std::size_t output_capacity) noexcept {
        if (output == nullptr || count_ == 0) return 0;

        const std::size_t needed = count_ == 1 ? 2 : 4;
        if (output_capacity < needed) return 0;

        std::size_t written = 0;
        if (count_ == 1) {
            const float tail = soft_clip_sample(xm1_);
            output[written++] = tail;
            output[written++] = tail;
        } else {
            // Final interior interval [x[N-2], x[N-1]] with right edge clamp.
            output[written++] = soft_clip_sample(xm2_);
            output[written++] = midpoint(xm3_, xm2_, xm1_, xm1_);
            // Held final sample pair closes the stream.
            const float tail = soft_clip_sample(xm1_);
            output[written++] = tail;
            output[written++] = tail;
        }

        reset();
        return written;
    }

    // Returns the number of input samples pushed since construction/reset.
    std::size_t sample_count() const noexcept { return count_; }

    // Returns true once the 2-sample lookahead has been filled.
    bool primed() const noexcept { return count_ >= kLookaheadInputs; }

    void reset() noexcept {
        xm3_ = 0.0f;
        xm2_ = 0.0f;
        xm1_ = 0.0f;
        count_ = 0;
    }

private:
    static float midpoint(float p0, float p1, float p2, float p3) noexcept {
        // Catmull-Rom evaluated at t = 0.5:
        //   0.5 * (2*p1 + 0.5*(-p0 + p2) + 0.25*(2*p0 - 5*p1 + 4*p2 - p3)
        //          + 0.125*(-p0 + 3*p1 - 3*p2 + p3))
        // = (-p0 + 9*p1 + 9*p2 - p3) / 16
        return soft_clip_sample((-p0 + 9.0f * p1 + 9.0f * p2 - p3) * 0.0625f);
    }

    float xm3_ = 0.0f;  // x[m-3], left-clamped for short streams
    float xm2_ = 0.0f;  // x[m-2]
    float xm1_ = 0.0f;  // x[m-1]
    std::size_t count_ = 0;
};

}  // namespace bloodaura::neutts::perf
