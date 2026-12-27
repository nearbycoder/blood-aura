import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const repoRoot = path.resolve(__dirname, '..');
const cppRoot = path.join(repoRoot, 'android', 'native-neutts', 'src', 'main', 'cpp');
const headerPath = path.join(cppRoot, 'perf', 'neutts_audio_ring.hpp');

function stripComments(source) {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/\/\/[^\n]*/g, ' ');
}

const CPP_HARNESS = String.raw`#include "perf/neutts_audio_ring.hpp"

#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <limits>
#include <thread>
#include <vector>

namespace {

int g_failures = 0;

void check(bool condition, const char* message) {
    if (!condition) {
        std::printf("FAIL: %s\n", message);
        ++g_failures;
    }
}

bool nearly_equal(float a, float b, float tolerance = 1e-4f) {
    return std::fabs(a - b) <= tolerance;
}

void test_ring_boundaries_and_bulk() {
    using bloodaura::neutts::perf::SpscPcmRing;

    static_assert(alignof(SpscPcmRing<8>) >= 64, "ring must be 64-byte aligned");
    static_assert(SpscPcmRing<8>::capacity() == 8, "capacity accessor reports template value");
    static_assert(sizeof(SpscPcmRing<8>) >= 8 * sizeof(float), "ring holds inline sample storage");

    SpscPcmRing<8> ring;
    check(ring.available_read() == 0 && ring.available_write() == 8,
          "fresh ring is empty and fully writable");
    check(ring.overrun_count() == 0 && ring.underrun_count() == 0,
          "fresh ring telemetry starts at zero");

    float out[16] = {};
    check(ring.pop(out, 3) == 0, "pop on empty ring returns zero samples");
    check(ring.underrun_count() == 3, "empty pop records underrun shortfall");

    // Bulk push exceeding capacity fills to capacity and counts overflow.
    float input[10] = {};
    for (int i = 0; i < 10; ++i) input[i] = static_cast<float>(i);
    check(ring.push(input, 10) == 8, "oversized bulk push fills ring to capacity");
    check(ring.overrun_count() == 2, "oversized bulk push counts dropped samples");
    check(ring.available_read() == 8 && ring.available_write() == 0,
          "full ring reports zero writable space");
    check(ring.push(input, 3) == 0, "push while full accepts nothing");
    check(ring.overrun_count() == 5, "full push accumulates overrun count");

    check(ring.pop(out, 10) == 8, "oversized pop drains ring capacity");
    check(ring.underrun_count() == 5, "undersized drain counts missing samples");
    bool fifo_ok = true;
    for (int i = 0; i < 8; ++i) {
        if (out[i] != static_cast<float>(i)) fifo_ok = false;
    }
    check(fifo_ok, "bulk push/pop preserves FIFO order");
    check(ring.available_read() == 0 && ring.available_write() == 8,
          "drained ring is empty and fully writable again");

    // Partial bulk push/pop boundaries.
    ring.reset();
    check(ring.underrun_count() == 0 && ring.overrun_count() == 0,
          "reset clears telemetry counters");
    float a[6] = {1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f};
    float b[4] = {7.0f, 8.0f, 9.0f, 10.0f};
    check(ring.push(a, 6) == 6, "first bulk push accepted");
    check(ring.push(b, 4) == 2, "second bulk push partially accepted at capacity boundary");
    check(ring.overrun_count() == 2, "partial bulk push counts rejected tail");
    float part[3] = {};
    check(ring.pop(part, 3) == 3, "partial bulk pop drains requested count");
    check(part[0] == 1.0f && part[1] == 2.0f && part[2] == 3.0f,
          "partial bulk pop returns oldest samples");
    check(ring.available_read() == 5 && ring.available_write() == 3,
          "available counters track partial transfers in and out");

    check(ring.push(nullptr, 4) == 0, "null source pointer push is a no-op");
    check(ring.pop(nullptr, 4) == 0, "null destination pointer pop is a no-op");
    check(ring.push(a, 0) == 0, "zero-length push is a no-op");
    check(ring.pop(out, 0) == 0, "zero-length pop is a no-op");
}

void test_ring_wraparound() {
    using bloodaura::neutts::perf::SpscPcmRing;

    SpscPcmRing<8> ring;
    float expected = 1.0f;
    float next_push = 1.0f;
    std::size_t total_pushed = 0;
    std::size_t total_popped = 0;

    // Repeatedly push/pop varying sizes to force the masked indices to wrap
    // many times around the 8-slot buffer.
    const std::size_t push_pattern[5] = {3, 5, 1, 7, 4};
    const std::size_t pop_pattern[5] = {2, 4, 3, 6, 1};
    for (int round = 0; round < 400; ++round) {
        const std::size_t want_push = push_pattern[round % 5];
        std::array<float, 8> staging{};
        const std::size_t can_push = ring.available_write();
        const std::size_t to_push = want_push < can_push ? want_push : can_push;
        for (std::size_t i = 0; i < to_push; ++i) {
            staging[i] = next_push++;
        }
        const std::size_t pushed = ring.push(staging.data(), to_push);
        check(pushed == to_push, "wrap-around push accepts all available samples");
        total_pushed += pushed;

        const std::size_t want_pop = pop_pattern[round % 5];
        std::array<float, 8> drained{};
        const std::size_t popped = ring.pop(drained.data(), want_pop);
        for (std::size_t i = 0; i < popped; ++i) {
            check(drained[i] == expected, "wrap-around pop returns next FIFO sample");
            expected += 1.0f;
            ++total_popped;
        }

        // Drain whatever remains when the ring is close to full so push never
        // stalls for the rest of the test.
        const std::size_t rest = ring.available_read();
        if (rest > 0 && want_pop >= 6) {
            std::array<float, 8> tail{};
            const std::size_t n = ring.pop(tail.data(), rest);
            for (std::size_t i = 0; i < n; ++i) {
                check(tail[i] == expected, "wrap-around tail preserves FIFO order");
                expected += 1.0f;
                ++total_popped;
            }
        }
    }

    const std::size_t leftover = ring.available_read();
    std::array<float, 8> tail{};
    const std::size_t n = ring.pop(tail.data(), leftover);
    for (std::size_t i = 0; i < n; ++i) {
        check(tail[i] == expected, "final wrap-around drain preserves FIFO order");
        expected += 1.0f;
        ++total_popped;
    }

    check(total_popped == total_pushed, "all wrap-around samples accounted for");
    check(total_pushed > 1000, "wrap-around test exercised many buffer wraps");
    check(ring.available_read() == 0 && ring.available_write() == 8,
          "ring returns to empty state after wrap-around cycling");
}

void test_ring_concurrent_spsc() {
    using bloodaura::neutts::perf::SpscPcmRing;

    constexpr std::size_t kSamples = 200000;
    SpscPcmRing<1024> ring;
    std::atomic<bool> producer_failed{false};
    std::atomic<std::size_t> overrun_samples_seen{0};
    std::atomic<std::size_t> underruns_seen{0};

    std::thread producer([&]() {
        std::size_t next = 0;
        while (next < kSamples) {
            const std::size_t remaining = kSamples - next;
            const std::size_t chunk_want = 1 + ((next * 37u) % 127u);
            const std::size_t chunk = chunk_want < remaining ? chunk_want : remaining;
            float staging[128];
            for (std::size_t i = 0; i < chunk; ++i) {
                staging[i] = static_cast<float>(next + i);
            }
            const std::size_t pushed = ring.push(staging, chunk);
            next += pushed;
            if (pushed < chunk) {
                overrun_samples_seen.fetch_add(chunk - pushed, std::memory_order_relaxed);
                std::this_thread::yield();
            }
        }
    });

    std::size_t expected = 0;
    bool fifo_ok = true;
    while (expected < kSamples) {
        const std::size_t available = ring.available_read();
        if (available == 0) {
            std::this_thread::yield();
            continue;
        }
        constexpr std::size_t kBatch = 97;
        const std::size_t want = available < kBatch ? available : kBatch;
        float drained[kBatch];
        const std::size_t got = ring.pop(drained, want);
        if (got < want) {
            underruns_seen.fetch_add(1, std::memory_order_relaxed);
        }
        for (std::size_t i = 0; i < got; ++i) {
            if (drained[i] != static_cast<float>(expected)) {
                fifo_ok = false;
            }
            ++expected;
        }
    }
    producer.join();

    check(producer_failed.load() == false, "producer completed without internal failure");
    check(fifo_ok, "200,000 concurrent SPSC samples preserve exact FIFO order");
    check(expected == kSamples, "consumer received exactly 200,000 samples");
    check(ring.available_read() == 0, "ring is empty after concurrent consumption");
    check(ring.overrun_count() == overrun_samples_seen.load(),
          "overrun counter matches producer backpressure rejections");
    check(ring.underrun_count() == 0, "consumer never popped below available count");
    (void)underruns_seen;
}

void test_resampler_sine_and_chunking() {
    using bloodaura::neutts::perf::Hermite24to48Resampler;

    constexpr std::size_t kN = 2400;
    constexpr double kPi = 3.14159265358979323846;
    constexpr double kFreq = 440.0;
    constexpr double kInputRate = 24000.0;
    constexpr double kAmplitude = 0.5;

    std::vector<float> input(kN);
    for (std::size_t n = 0; n < kN; ++n) {
        input[n] = static_cast<float>(
            kAmplitude * std::sin(2.0 * kPi * kFreq * static_cast<double>(n) / kInputRate));
    }

    Hermite24to48Resampler chunked;
    std::vector<float> output;
    output.reserve(kN * 2);
    const std::size_t chunk_sizes[6] = {1, 7, 13, 31, 64, 5};
    std::size_t offset = 0;
    int chunk_index = 0;
    while (offset < kN) {
        std::size_t chunk = chunk_sizes[chunk_index % 6];
        if (offset + chunk > kN) chunk = kN - offset;
        std::vector<float> block(chunk * 2, 0.0f);
        const std::size_t produced = chunked.process(
            input.data() + offset, chunk, block.data(), block.size());
        output.insert(output.end(), block.begin(), block.begin() + static_cast<std::ptrdiff_t>(produced));
        offset += chunk;
        ++chunk_index;
    }
    std::array<float, 4> tail{};
    const std::size_t tail_written = chunked.flush(tail.data(), tail.size());
    output.insert(output.end(), tail.begin(), tail.begin() + static_cast<std::ptrdiff_t>(tail_written));

    check(output.size() == kN * 2, "24 kHz -> 48 kHz stream doubles length exactly");
    check(tail_written == 4, "flush drains the final two interval pairs");
    check(output.size() == 2 * (kN - 2) + tail_written,
          "streaming + flush output accounting is exact");
    check(!chunked.primed() && chunked.sample_count() == 0,
          "flush resets resampler priming state");

    bool even_ok = true;
    bool midpoint_ok = true;
    bool bounded_ok = true;
    bool continuity_ok = true;
    for (std::size_t n = 0; n < kN; ++n) {
        const float y_even = output[2 * n];
        if (!nearly_equal(y_even, input[n], 1e-6f)) even_ok = false;
    }
    for (std::size_t n = 0; n + 1 < kN; ++n) {
        const float actual = output[2 * n + 1];
        const float expected = static_cast<float>(
            kAmplitude * std::sin(2.0 * kPi * kFreq * (static_cast<double>(n) + 0.5) / kInputRate));
        const float tolerance = (n >= 2 && n + 3 <= kN) ? 0.005f : 0.03f;
        if (!nearly_equal(actual, expected, tolerance)) midpoint_ok = false;
    }
    for (float sample : output) {
        if (!std::isfinite(sample) || sample < -1.0f || sample > 1.0f) bounded_ok = false;
    }
    for (std::size_t i = 1; i < output.size(); ++i) {
        if (std::fabs(output[i] - output[i - 1]) > 0.1f) continuity_ok = false;
    }
    check(even_ok, "aligned output samples reproduce 24 kHz input");
    check(midpoint_ok, "Hermite midpoints track the 48 kHz sine wave continuously");
    check(bounded_ok, "all resampled outputs stay finite inside [-1, 1]");
    check(continuity_ok, "upsampled stream has no inter-sample discontinuities");

    // Whole-block processing must match sample-by-sample streaming.
    Hermite24to48Resampler whole;
    std::vector<float> whole_out(kN * 2, 0.0f);
    const std::size_t whole_written = whole.process(input.data(), kN, whole_out.data(), whole_out.size());
    std::array<float, 4> whole_tail{};
    const std::size_t whole_tail_written = whole.flush(whole_tail.data(), whole_tail.size());
    check(whole_written + whole_tail_written == kN * 2,
          "whole-block resample writes full doubled length");
    bool invariant_ok = whole_written == 2 * (kN - 2);
    for (std::size_t i = 0; i < whole_written && invariant_ok; ++i) {
        if (!nearly_equal(whole_out[i], output[i], 1e-6f)) invariant_ok = false;
    }
    for (std::size_t i = 0; i < whole_tail_written && invariant_ok; ++i) {
        if (!nearly_equal(whole_tail[i], tail[i], 1e-6f)) invariant_ok = false;
    }
    check(invariant_ok, "chunked and whole-block resampling produce identical output");

    // Short streams still double in length.
    Hermite24to48Resampler single;
    std::array<float, 2> short_out{};
    check(single.push_sample(0.25f, short_out.data()) == 0,
          "single input stays buffered by lookahead");
    std::array<float, 2> short_tail{};
    check(single.flush(short_tail.data(), short_tail.size()) == 2,
          "single-sample stream flushes two outputs");
    check(nearly_equal(short_tail[0], 0.25f, 1e-6f) &&
              nearly_equal(short_tail[1], 0.25f, 1e-6f),
          "single-sample stream holds amplitude across the pair");

    Hermite24to48Resampler pair;
    float in2[2] = {0.0f, 0.5f};
    std::array<float, 4> out2{};
    check(pair.process(in2, 2, out2.data(), out2.size()) == 0,
          "two-sample stream emits nothing before flush");
    std::array<float, 4> tail2{};
    check(pair.flush(tail2.data(), tail2.size()) == 4,
          "two-sample stream flushes four outputs");
    check(nearly_equal(tail2[0], 0.0f) && nearly_equal(tail2[1], 0.25f) &&
              nearly_equal(tail2[2], 0.5f) && nearly_equal(tail2[3], 0.5f),
          "two-sample stream interpolates midpoint and holds tail");
}

void test_resampler_sanitization_and_clamping() {
    using bloodaura::neutts::perf::Hermite24to48Resampler;
    using bloodaura::neutts::perf::soft_clip_sample;

    check(soft_clip_sample(0.5f) == 0.5f, "soft clip is linear below the knee");
    check(soft_clip_sample(2.0f) == 1.0f, "soft clip saturates positive overflow");
    check(soft_clip_sample(-2.0f) == -1.0f, "soft clip saturates negative overflow");
    check(soft_clip_sample(std::numeric_limits<float>::quiet_NaN()) == 0.0f,
          "soft clip sanitizes NaN to zero");
    check(soft_clip_sample(std::numeric_limits<float>::infinity()) == 0.0f,
          "soft clip sanitizes infinity to zero");

    const float nan = std::numeric_limits<float>::quiet_NaN();
    const float inf = std::numeric_limits<float>::infinity();
    const float input[8] = {nan, 1.5f, inf, -inf, -2.0f, 0.25f, nan, 0.5f};
    Hermite24to48Resampler resampler;
    std::vector<float> out(16, -99.0f);
    const std::size_t written = resampler.process(input, 8, out.data(), out.size());
    std::array<float, 4> tail{};
    const std::size_t tail_written = resampler.flush(tail.data(), tail.size());
    check(written + tail_written == 16, "sanitized stream still doubles length");

    bool all_finite = true;
    bool all_bounded = true;
    for (std::size_t i = 0; i < written; ++i) {
        if (!std::isfinite(out[i])) all_finite = false;
        if (out[i] < -1.0f || out[i] > 1.0f) all_bounded = false;
    }
    for (std::size_t i = 0; i < tail_written; ++i) {
        if (!std::isfinite(tail[i])) all_finite = false;
        if (tail[i] < -1.0f || tail[i] > 1.0f) all_bounded = false;
    }
    check(all_finite, "NaN and Inf samples are sanitized to finite output");
    check(all_bounded, "sanitized output remains within [-1, 1]");
    check(out[0] == 0.0f, "leading NaN input maps to zero output");
    check(out[2] == 1.0f, "positive overflow sample clamps to +1.0");
    check(out[8] == -1.0f, "negative overflow sample clamps to -1.0");

    // Non-finite-only input must flush clean zeros.
    Hermite24to48Resampler poisoned;
    float bad = nan;
    std::array<float, 2> pair{};
    check(poisoned.push_sample(bad, pair.data()) == 0, "NaN sample is buffered silently");
    std::array<float, 2> tail_zero{};
    check(poisoned.flush(tail_zero.data(), tail_zero.size()) == 2,
          "NaN-only stream flushes two outputs");
    check(tail_zero[0] == 0.0f && tail_zero[1] == 0.0f,
          "NaN-only stream flushes clean zeros");

    // Constant full-scale overdrive saturates both polarities.
    Hermite24to48Resampler hot;
    std::vector<float> hot_in(32, 5.0f);
    std::vector<float> hot_out(64, 0.0f);
    const std::size_t hot_written = hot.process(hot_in.data(), hot_in.size(), hot_out.data(), hot_out.size());
    std::array<float, 4> hot_tail{};
    const std::size_t hot_tail_written = hot.flush(hot_tail.data(), hot_tail.size());
    check(hot_written + hot_tail_written == 64, "overdriven stream doubles length");
    bool positive_saturation = true;
    for (std::size_t i = 0; i < hot_written; ++i) {
        if (hot_out[i] != 1.0f) positive_saturation = false;
    }
    for (std::size_t i = 0; i < hot_tail_written; ++i) {
        if (hot_tail[i] != 1.0f) positive_saturation = false;
    }
    check(positive_saturation, "positive overdrive saturates every output to +1.0");

    Hermite24to48Resampler cold;
    std::vector<float> cold_in(32, -5.0f);
    std::vector<float> cold_out(64, 0.0f);
    const std::size_t cold_written = cold.process(cold_in.data(), cold_in.size(), cold_out.data(), cold_out.size());
    std::array<float, 4> cold_tail{};
    const std::size_t cold_tail_written = cold.flush(cold_tail.data(), cold_tail.size());
    check(cold_written + cold_tail_written == 64, "negative overdriven stream doubles length");
    bool negative_saturation = true;
    for (std::size_t i = 0; i < cold_written; ++i) {
        if (cold_out[i] != -1.0f) negative_saturation = false;
    }
    for (std::size_t i = 0; i < cold_tail_written; ++i) {
        if (cold_tail[i] != -1.0f) negative_saturation = false;
    }
    check(negative_saturation, "negative overdrive saturates every output to -1.0");

    // A loud sine wave must remain bounded after interpolation overshoot.
    Hermite24to48Resampler loud;
    constexpr double kPi = 3.14159265358979323846;
    constexpr std::size_t kLoudN = 512;
    std::vector<float> loud_in(kLoudN);
    for (std::size_t n = 0; n < kLoudN; ++n) {
        loud_in[n] = static_cast<float>(
            4.0 * std::sin(2.0 * kPi * 997.0 * static_cast<double>(n) / 24000.0));
    }
    std::vector<float> loud_out(kLoudN * 2, 0.0f);
    const std::size_t loud_written =
        loud.process(loud_in.data(), loud_in.size(), loud_out.data(), loud_out.size());
    std::array<float, 4> loud_tail{};
    const std::size_t loud_tail_written = loud.flush(loud_tail.data(), loud_tail.size());
    check(loud_written + loud_tail_written == kLoudN * 2,
          "loud sine stream doubles length");
    bool loud_bounded = true;
    for (std::size_t i = 0; i < loud_written; ++i) {
        if (!std::isfinite(loud_out[i]) || loud_out[i] < -1.0f || loud_out[i] > 1.0f) {
            loud_bounded = false;
        }
    }
    for (std::size_t i = 0; i < loud_tail_written; ++i) {
        if (!std::isfinite(loud_tail[i]) || loud_tail[i] < -1.0f || loud_tail[i] > 1.0f) {
            loud_bounded = false;
        }
    }
    check(loud_bounded, "loud sine Hermite overshoot is soft-clipped within [-1, 1]");
}

void test_resampler_guards_and_reset() {
    using bloodaura::neutts::perf::Hermite24to48Resampler;

    Hermite24to48Resampler resampler;
    std::array<float, 2> tiny_out{};
    float in[4] = {0.1f, 0.2f, 0.3f, 0.4f};
    check(resampler.process(in, 4, tiny_out.data(), tiny_out.size()) == 0,
          "process rejects insufficient output capacity without consuming");
    check(resampler.sample_count() == 0, "rejected process leaves state untouched");

    std::array<float, 8> out{};
    check(resampler.process(in, 4, out.data(), out.size()) == 4,
          "streaming 4 inputs emits first 2 pairs");
    check(resampler.primed() && resampler.sample_count() == 4,
          "lookahead reports primed after 4 inputs");
    std::array<float, 2> small_tail{};
    check(resampler.flush(small_tail.data(), small_tail.size()) == 0,
          "flush rejects insufficient tail capacity without resetting");
    check(resampler.sample_count() == 4, "rejected flush preserves pending state");
    std::array<float, 4> tail{};
    check(resampler.flush(tail.data(), tail.size()) == 4,
          "flush succeeds once tail capacity is sufficient");
    check(resampler.flush(tail.data(), tail.size()) == 0,
          "second flush on drained stream returns zero");

    resampler.process(in, 4, out.data(), out.size());
    resampler.reset();
    check(resampler.sample_count() == 0 && !resampler.primed(),
          "reset clears resampler history");

    std::array<float, 2> fresh{};
    check(resampler.push_sample(0.5f, fresh.data()) == 0, "reset stream starts unprimed");
    std::array<float, 2> fresh_tail{};
    check(resampler.flush(fresh_tail.data(), fresh_tail.size()) == 2 &&
              nearly_equal(fresh_tail[0], 0.5f) && nearly_equal(fresh_tail[1], 0.5f),
          "post-reset stream behaves like a new stream");
}

}  // namespace

int main() {
    test_ring_boundaries_and_bulk();
    test_ring_wraparound();
    test_ring_concurrent_spsc();
    test_resampler_sine_and_chunking();
    test_resampler_sanitization_and_clamping();
    test_resampler_guards_and_reset();
    if (g_failures != 0) {
        std::printf("NEUTTS_RING_FAILURES=%d\n", g_failures);
        return 1;
    }
    std::printf("ALL_NEUTTS_AUDIO_RING_TESTS_PASS\n");
    return 0;
}
`;

test('static hygiene: perf/neutts_audio_ring.hpp is allocation-free C++20', () => {
  const source = readFileSync(headerPath, 'utf8');
  assert.ok(source.trim().length > 0, 'header must not be empty');
  assert.ok(source.includes('C++20'), 'header documents its C++20 contract');
  assert.match(source, /^\s*#pragma\s+once\b/m, 'header must use #pragma once');
  assert.ok(
    source.includes('namespace bloodaura::neutts::perf {'),
    'header must declare namespace bloodaura::neutts::perf',
  );
  assert.ok(
    source.includes('}  // namespace bloodaura::neutts::perf'),
    'header must close namespace bloodaura::neutts::perf',
  );
  assert.ok(source.includes('class alignas(64) SpscPcmRing'), 'ring is 64-byte padded');
  assert.ok(source.includes('alignas(64)'), 'ring members use 64-byte alignment');

  const code = stripComments(source);
  assert.equal(
    /\b(?:new|malloc|calloc|realloc|free)\b/.test(code),
    false,
    'header must not perform heap allocation',
  );
  assert.equal(/\bstd::string\b/.test(code), false, 'header must not use std::string');
  assert.equal(/\bstd::vector\b/.test(code), false, 'header must not use std::vector');
  assert.match(code, /std::memory_order_acquire/, 'ring uses acquire ordering');
  assert.match(code, /std::memory_order_release/, 'ring uses release ordering');
});

const gxxProbe = spawnSync('g++', ['--version'], { encoding: 'utf8' });
const hasGxx = gxxProbe.status === 0;

test(
  'live g++ C++20 SPSC ring and Hermite resampler compile & run',
  { skip: hasGxx ? false : 'g++ not available on PATH' },
  () => {
    const workDir = mkdtempSync(path.join(tmpdir(), 'blood-aura-neutts-ring-'));
    try {
      const sourcePath = path.join(workDir, 'neutts_ring_harness.cpp');
      const binaryPath = path.join(workDir, 'neutts_ring_harness');
      writeFileSync(sourcePath, CPP_HARNESS, 'utf8');

      const compile = spawnSync(
        'g++',
        [
          '-std=c++20',
          '-Wall',
          '-Wextra',
          '-Werror',
          '-Wpedantic',
          '-O2',
          '-pthread',
          '-I',
          cppRoot,
          sourcePath,
          '-o',
          binaryPath,
        ],
        { encoding: 'utf8', timeout: 120000 },
      );
      assert.equal(compile.error, undefined, `g++ spawn failed: ${compile.error?.message ?? ''}`);
      assert.equal(
        compile.status,
        0,
        `g++ compile failed (status ${compile.status}):\n${compile.stderr}\n${compile.stdout}`,
      );

      const run = spawnSync(binaryPath, [], { encoding: 'utf8', timeout: 60000 });
      assert.equal(run.error, undefined, `binary spawn failed: ${run.error?.message ?? ''}`);
      assert.equal(
        run.status,
        0,
        `compiled binary failed (status ${run.status}):\n${run.stdout}\n${run.stderr}`,
      );
      assert.equal(
        run.stdout.trim(),
        'ALL_NEUTTS_AUDIO_RING_TESTS_PASS',
        `unexpected binary stdout: ${JSON.stringify(run.stdout)}`,
      );
    } finally {
      rmSync(workDir, { recursive: true, force: true });
    }
  },
);
