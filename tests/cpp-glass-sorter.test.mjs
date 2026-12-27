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
const cppRoot = path.join(
  repoRoot,
  'android',
  'native-bloodxr',
  'src',
  'main',
  'cpp',
);
const headerPath = path.join(cppRoot, 'perf', 'xr_glass_sorter.hpp');

function stripComments(source) {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/\/\/[^\n]*/g, ' ');
}

test('static hygiene: perf/xr_glass_sorter.hpp', () => {
  const content = readFileSync(headerPath, 'utf8');
  assert.ok(content.trim().length > 0, 'header must not be empty');
  assert.ok(content.includes('C++20'), 'header documents its C++20 contract');
  assert.ok(
    /^\s*#ifndef\s+BLOODXR_PERF_XR_GLASS_SORTER_HPP\s*\r?\n\s*#define\s+BLOODXR_PERF_XR_GLASS_SORTER_HPP\b/m.test(
      content,
    ),
    'header uses the expected include guard',
  );
  assert.ok(
    /#endif\s*\/\/\s*BLOODXR_PERF_XR_GLASS_SORTER_HPP/.test(content),
    'closing #endif is annotated with the include guard',
  );
  assert.ok(
    content.includes('namespace bloodxr::perf {') &&
      content.includes('}  // namespace bloodxr::perf'),
    'header declares and closes namespace bloodxr::perf',
  );

  const code = stripComments(content);
  assert.equal(
    /\b(?:new|malloc|calloc|realloc|free)\b/.test(code),
    false,
    'header must not use raw heap allocation',
  );
  assert.equal(
    /\bstd::vector\b/.test(code),
    false,
    'header must not use std::vector on the hot path',
  );
  assert.equal(
    /\bstd::string\b/.test(code),
    false,
    'header must not use owning std::string',
  );
});

const gxxProbe = spawnSync('g++', ['--version'], { encoding: 'utf8' });
const hasGxx = gxxProbe.status === 0;

const CPP_SOURCE = String.raw`#include "perf/xr_glass_sorter.hpp"

#include <array>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <limits>

namespace {

using namespace bloodxr::perf;

int g_failures = 0;

void check(bool condition, const char* message) {
    if (!condition) {
        std::printf("FAIL: %s\n", message);
        ++g_failures;
    }
}

struct Lcg {
    std::uint32_t state = 0;
    std::uint32_t next() noexcept {
        state = state * 1664525u + 1013904223u;
        return state;
    }
};

void test_key_packing_and_depth_clamping() {
    const float nan = std::numeric_limits<float>::quiet_NaN();
    const float inf = std::numeric_limits<float>::infinity();

    check(quantize_glass_depth(nan) == kGlassMaxDepth,
          "NaN depth clamps to far plane");
    check(quantize_glass_depth(inf) == kGlassMaxDepth,
          "+Inf depth clamps to far plane");
    check(quantize_glass_depth(-inf) == 0u,
          "-Inf depth clamps to near plane");
    check(quantize_glass_depth(-0.25f) == 0u,
          "negative depth clamps to near plane");
    check(quantize_glass_depth(0.0f) == 0u,
          "zero depth quantizes to 0");
    check(quantize_glass_depth(1.0f) == kGlassMaxDepth,
          "unit depth quantizes to 65535");
    check(quantize_glass_depth(2.0f) == kGlassMaxDepth,
          "depth above 1 clamps to far plane");
    check(quantize_glass_depth(0.5f) == 32768u,
          "half depth rounds to 32768");
    check(std::fabs(dequantize_glass_depth(kGlassMaxDepth) - 1.0f) < 1e-6f,
          "dequantize(65535) is 1.0");

    const GlassPaneKey opaque =
        pack_glass_pane_key_quantized(GlassBlendBucket::kOpaque, 100u, 7u, 3u);
    check(opaque.bucket() == GlassBlendBucket::kOpaque,
          "opaque bucket round-trips");
    check(opaque.depth() == 100u && opaque.encoded_depth() == 100u,
          "opaque stores logical depth directly");
    check(opaque.material_id() == 7u && opaque.layer() == 3u,
          "material and layer round-trip");
    check(opaque.tie_breaker() == ((7u << 6) | 3u),
          "tie-breaker packs material then layer");
    check(opaque.is_translucent() == false, "opaque key is not translucent");

    const GlassPaneKey additive =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAdditive, 100u, 7u, 3u);
    check(additive.bucket() == GlassBlendBucket::kAdditive,
          "additive bucket round-trips");
    check(additive.depth() == 100u &&
              additive.encoded_depth() == static_cast<std::uint16_t>(0xFFFFu - 100u),
          "additive depth is stored complemented but decodes logically");
    check(additive.is_translucent(), "additive key is translucent");

    const GlassPaneKey alpha =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 100u, 7u, 3u);
    check(alpha.bucket() == GlassBlendBucket::kAlphaGlass,
          "alpha-glass bucket round-trips");
    check(alpha.depth() == 100u &&
              alpha.encoded_depth() == static_cast<std::uint16_t>(0xFFFFu - 100u),
          "alpha-glass depth is stored complemented but decodes logically");
    check(alpha.sortKey > additive.sortKey && additive.sortKey > opaque.sortKey,
          "bucket ordering is opaque < additive < alpha-glass");

    const GlassPaneKey nearOpaque =
        pack_glass_pane_key_quantized(GlassBlendBucket::kOpaque, 10u);
    const GlassPaneKey farOpaque =
        pack_glass_pane_key_quantized(GlassBlendBucket::kOpaque, 20u);
    check(nearOpaque.sortKey < farOpaque.sortKey,
          "opaque depth is front-to-back in key order");

    const GlassPaneKey nearAlpha =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 10u);
    const GlassPaneKey farAlpha =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 20u);
    check(farAlpha.sortKey < nearAlpha.sortKey,
          "translucent depth is back-to-front in key order");

    const GlassPaneKey reserved =
        pack_glass_pane_key_quantized(GlassBlendBucket::kReserved, 10u, 1u, 2u);
    check(reserved.bucket() == GlassBlendBucket::kAlphaGlass,
          "reserved bucket folds into alpha-glass ordering");

    const GlassPaneKey nanOpaque =
        pack_glass_pane_key(GlassBlendBucket::kOpaque, nan, 1u, 1u);
    check(nanOpaque.encoded_depth() == kGlassMaxDepth &&
              nanOpaque.depth() == kGlassMaxDepth,
          "NaN opaque pane clamps to far depth");
    const GlassPaneKey nanAlpha =
        pack_glass_pane_key(GlassBlendBucket::kAlphaGlass, nan, 1u, 1u);
    check(nanAlpha.depth() == kGlassMaxDepth && nanAlpha.encoded_depth() == 0u,
          "NaN alpha pane clamps to far depth — first in back-to-front order");
    const GlassPaneKey infAlpha =
        pack_glass_pane_key(GlassBlendBucket::kAlphaGlass, inf, 1u, 1u);
    check(infAlpha == nanAlpha, "+Inf alpha clamps identically to NaN");
    const GlassPaneKey negInfAlpha =
        pack_glass_pane_key(GlassBlendBucket::kAlphaGlass, -inf, 1u, 1u);
    check(negInfAlpha.depth() == 0u && negInfAlpha.encoded_depth() == kGlassMaxDepth,
          "-Inf alpha clamps to near depth — last in back-to-front order");

    const GlassPaneKey materialLow =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 500u, 2u, 9u);
    const GlassPaneKey materialHigh =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 500u, 3u, 0u);
    check(materialLow.sortKey < materialHigh.sortKey,
          "material id breaks equal-depth ties");
    const GlassPaneKey layerLow =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 500u, 2u, 1u);
    const GlassPaneKey layerHigh =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 500u, 2u, 2u);
    check(layerLow.sortKey < layerHigh.sortKey,
          "layer breaks equal-material equal-depth ties");
}

void test_random_512_exact_ordering() {
    RadixGlassSorter<1024> sorter;
    check(RadixGlassSorter<1024>::capacity() == 1024,
          "default sorter capacity is 1024 panes");

    Lcg rng{0xC0FFEEu};
    for (std::size_t i = 0; i < 512; ++i) {
        const std::uint32_t r = rng.next();
        const GlassBlendBucket bucket =
            static_cast<GlassBlendBucket>(r % 3u);
        const std::uint16_t depth =
            static_cast<std::uint16_t>((r >> 8) & 0xFFFFu);
        const std::uint8_t material =
            static_cast<std::uint8_t>((r >> 24) & 0xFFu);
        const std::uint8_t layer =
            static_cast<std::uint8_t>(rng.next() & 0x3Fu);
        check(sorter.push_quantized(
                  bucket,
                  depth,
                  material,
                  layer,
                  static_cast<std::uint32_t>(i)),
              "512 random panes push within capacity");
    }
    check(sorter.count() == 512 && sorter.size() == 512,
          "all 512 random panes queued");
    check(!sorter.is_sorted(), "sorter not marked sorted before sort()");

    const GlassStateSwitchStats before = sorter.state_switches();
    check(sorter.sort() == 512, "sort returns 512 panes");
    check(sorter.is_sorted(), "sorter marked sorted after sort()");

    const GlassPaneEntry* panes = sorter.panes();
    check(panes != nullptr, "sorted pane storage exposed");

    bool keyMonotonic = true;
    bool bucketOrder = true;
    bool opaqueDepthOrder = true;
    bool translucentDepthOrder = true;
    bool tieOrder = true;
    std::uint32_t bucketCounts[3] = {0u, 0u, 0u};
    bool seenPayload[512] = {};

    for (std::size_t i = 0; i < 512; ++i) {
        const GlassPaneKey key = panes[i].key;
        const std::uint8_t bucketCode =
            static_cast<std::uint8_t>(key.bucket());
        ++bucketCounts[bucketCode];
        if (panes[i].payload >= 512 || seenPayload[panes[i].payload]) {
            check(false, "payload preserved exactly once");
        } else {
            seenPayload[panes[i].payload] = true;
        }

        if (i > 0) {
            const GlassPaneEntry& prev = panes[i - 1];
            if (prev.key.sortKey > key.sortKey) {
                keyMonotonic = false;
            }
            if (static_cast<std::uint8_t>(prev.key.bucket()) > bucketCode) {
                bucketOrder = false;
            }
            if (prev.key.bucket() == GlassBlendBucket::kOpaque &&
                key.bucket() == GlassBlendBucket::kOpaque &&
                prev.key.depth() > key.depth()) {
                opaqueDepthOrder = false;
            }
            if (prev.key.bucket() == key.bucket() &&
                key.is_translucent() &&
                prev.key.depth() < key.depth()) {
                translucentDepthOrder = false;
            }
            if (prev.key.bucket() == key.bucket() &&
                prev.key.depth() == key.depth() &&
                prev.key.tie_breaker() > key.tie_breaker()) {
                tieOrder = false;
            }
        }
    }

    check(keyMonotonic, "512 panes sorted ascending by raw uint32_t key");
    check(bucketOrder, "opaque-first -> additive-glass -> alpha-glass order");
    check(bucketCounts[0] > 0u && bucketCounts[1] > 0u && bucketCounts[2] > 0u,
          "randomized panes cover all three blend buckets");
    check(bucketCounts[0] + bucketCounts[1] + bucketCounts[2] == 512u,
          "bucket counts cover all 512 panes");
    check(opaqueDepthOrder, "opaque panes sorted front-to-back");
    check(translucentDepthOrder,
          "additive and alpha-glass panes sorted back-to-front");
    check(tieOrder, "equal bucket/depth ties sorted by material/layer");

    bool allPayloadsSeen = true;
    for (std::size_t i = 0; i < 512; ++i) {
        if (!seenPayload[i]) {
            allPayloadsSeen = false;
        }
    }
    check(allPayloadsSeen, "all 512 original payloads retained exactly once");

    std::uint32_t bucketGroups = 0;
    for (std::uint32_t b = 0; b < 3u; ++b) {
        if (bucketCounts[b] > 0u) {
            ++bucketGroups;
        }
    }
    const GlassStateSwitchStats after = sorter.state_switches();
    check(after == count_state_switches(panes, 512),
          "sorter state_switches matches free helper");
    check(after.blendSwitches == bucketGroups - 1u,
          "sorted panes have exactly one blend transition per bucket boundary");
    check(after.totalSwitches < before.totalSwitches,
          "sorting reduces shader/blend state transitions");
    check(after.shaderSwitches < before.shaderSwitches,
          "material tie-breaker reduces shader transitions");

    std::array<GlassPaneEntry, 512> snapshot{};
    for (std::size_t i = 0; i < 512; ++i) {
        snapshot[i] = panes[i];
    }
    check(sorter.sort() == 512, "second sort succeeds");
    bool repeatable = true;
    for (std::size_t i = 0; i < 512; ++i) {
        if (!(sorter.panes()[i] == snapshot[i])) {
            repeatable = false;
        }
    }
    check(repeatable, "re-sorting an already sorted list is deterministic");
    check(sorter.sort_count() == 2, "sort_count telemetry increments");
}

void test_deterministic_stability() {
    const GlassPaneKey equalKey =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 1234u, 9u, 5u);
    const GlassPaneKey lowKey =
        pack_glass_pane_key_quantized(GlassBlendBucket::kOpaque, 10u, 1u, 0u);
    const GlassPaneKey highKey =
        pack_glass_pane_key_quantized(GlassBlendBucket::kAlphaGlass, 100u, 2u, 1u);

    RadixGlassSorter<32> first;
    check(first.push_key(highKey, 900u), "high key accepted");
    for (std::uint32_t i = 0; i < 8; ++i) {
        check(first.push_key(equalKey, 100u + i), "equal key accepted");
    }
    check(first.push_key(lowKey, 1u), "low key accepted");
    check(first.next_sequence() == 10u, "sequence increments per accepted pane");

    RadixGlassSorter<32> second;
    check(second.push_key(highKey, 900u), "second sorter accepts high key");
    for (std::uint32_t i = 0; i < 8; ++i) {
        check(second.push_key(equalKey, 100u + i), "second sorter accepts equal key");
    }
    check(second.push_key(lowKey, 1u), "second sorter accepts low key");

    check(first.sort() == 10 && second.sort() == 10, "both sorters sort 10 panes");
    const GlassPaneEntry* panes = first.panes();
    check(panes[0].key == lowKey && panes[0].payload == 1u,
          "lowest key sorts first");
    check(panes[9].key == highKey && panes[9].payload == 900u,
          "highest key sorts last");

    bool stablePayload = true;
    bool stableSequence = true;
    for (std::uint32_t i = 0; i < 8; ++i) {
        if (panes[1 + i].key != equalKey ||
            panes[1 + i].payload != 100u + i) {
            stablePayload = false;
        }
        if (panes[1 + i].sequence != i + 1u) {
            stableSequence = false;
        }
    }
    check(stablePayload,
          "stable radix sort preserves submission payload order for equal keys");
    check(stableSequence,
          "equal-key entries preserve submission sequence numbers");

    bool crossRunIdentical = true;
    for (std::size_t i = 0; i < 10; ++i) {
        if (!(first.panes()[i] == second.panes()[i])) {
            crossRunIdentical = false;
        }
    }
    check(crossRunIdentical,
          "identical submissions produce identical sorted output across runs");
}

void test_overflow_capacity_clamp() {
    RadixGlassSorter<8> sorter;
    bool acceptedPattern = true;
    for (std::uint32_t i = 0; i < 12; ++i) {
        const bool accepted = sorter.push_quantized(
            GlassBlendBucket::kAlphaGlass,
            static_cast<std::uint16_t>(1000u - i * 10u),
            static_cast<std::uint8_t>(i),
            0u,
            i);
        if (i < 8 && !accepted) {
            acceptedPattern = false;
        }
        if (i >= 8 && accepted) {
            acceptedPattern = false;
        }
    }
    check(acceptedPattern, "first 8 panes accepted, remaining 4 rejected");
    check(sorter.count() == 8, "capacity clamps stored count to MaxPanes");
    check(sorter.submission_count() == 12, "all submissions counted");
    check(sorter.rejected_count() == 4, "overflow rejections counted");
    check(sorter.overflowed(), "overflow flag latched");
    check(sorter.pane_at(8) == nullptr && sorter.pane_at(7) != nullptr,
          "pane_at bounds-checks clamped storage");

    check(sorter.sort() == 8, "overflowed sorter sorts only clamped panes");
    const GlassPaneEntry* panes = sorter.panes();
    bool payloadsClamped = true;
    for (std::uint32_t i = 0; i < 8; ++i) {
        if (panes[i].payload >= 8u) {
            payloadsClamped = false;
        }
    }
    check(payloadsClamped, "only first 8 overflow-bounded payloads retained");
    check(panes[0].payload == 0u && panes[7].payload == 7u,
          "clamped panes sorted back-to-front by depth");

    sorter.reset();
    check(sorter.count() == 0 && sorter.empty(), "reset clears pane count");
    check(sorter.submission_count() == 0 && sorter.rejected_count() == 0 &&
              sorter.sort_count() == 0 && sorter.next_sequence() == 0 &&
              !sorter.overflowed() && !sorter.is_sorted(),
          "reset clears telemetry, overflow flag and sorted flag");
    check(sorter.submit(GlassBlendBucket::kOpaque, 0.5f, 1u, 0u, 42u),
          "sorter reusable after reset");

    RadixGlassSorter<> defaultSorter;
    std::size_t acceptedTotal = 0;
    for (std::uint32_t i = 0; i < 1100; ++i) {
        if (defaultSorter.push_quantized(
                static_cast<GlassBlendBucket>(i % 3u),
                static_cast<std::uint16_t>(i),
                0u,
                0u,
                i)) {
            ++acceptedTotal;
        }
    }
    check(RadixGlassSorter<>::capacity() == 1024 && acceptedTotal == 1024,
          "default sorter clamps overflow at 1024 panes");
    check(defaultSorter.count() == 1024 && defaultSorter.rejected_count() == 76,
          "default sorter counts 76 rejected overflow panes");
    check(defaultSorter.sort() == 1024, "default sorter sorts clamped 1024 panes");
}

void test_state_switches_helper() {
    RadixGlassSorter<16> sorter;
    // Interleave buckets and materials; depths make sorting deterministic.
    const GlassBlendBucket buckets[12] = {
        GlassBlendBucket::kAlphaGlass,
        GlassBlendBucket::kOpaque,
        GlassBlendBucket::kAdditive,
        GlassBlendBucket::kAlphaGlass,
        GlassBlendBucket::kAdditive,
        GlassBlendBucket::kOpaque,
        GlassBlendBucket::kOpaque,
        GlassBlendBucket::kAlphaGlass,
        GlassBlendBucket::kAdditive,
        GlassBlendBucket::kOpaque,
        GlassBlendBucket::kAdditive,
        GlassBlendBucket::kAlphaGlass,
    };
    for (std::uint32_t i = 0; i < 12; ++i) {
        const float depth = static_cast<float>((i * 5u + 1u) % 13u) / 13.0f;
        const std::uint8_t material =
            static_cast<std::uint8_t>(1u + (i % 2u));
        check(sorter.submit(buckets[i], depth, material, 0u, i),
              "state-switch test pane submitted");
    }

    const GlassStateSwitchStats before = sorter.state_switches();
    check(before.paneCount == 12, "paneCount matches submitted panes");
    check(before.blendSwitches > 2u,
          "unsorted panes thrash blend state switches");
    check(sorter.sort() == 12, "state-switch test panes sorted");
    const GlassStateSwitchStats after = sorter.state_switches();
    check(after.paneCount == 12, "sorted paneCount matches");
    check(after.blendSwitches == 2u,
          "sorted panes switch blend state only at bucket boundaries");
    check(after.shaderSwitches < before.shaderSwitches,
          "sorted tie-breaker grouping lowers shader switches");
    check(after.totalSwitches < before.totalSwitches,
          "sorted order lowers total state switches");
    check(after.totalSwitches <= after.shaderSwitches + after.blendSwitches,
          "total switches bounded by shader plus blend switches");

    const GlassStateSwitchStats empty = count_state_switches(nullptr, 10);
    check(empty == GlassStateSwitchStats{}, "null pane stream yields zero switches");
    const GlassStateSwitchStats zero = count_state_switches(sorter.panes(), 0);
    check(zero == GlassStateSwitchStats{}, "empty pane stream yields zero switches");
    const GlassStateSwitchStats single = count_state_switches(sorter.panes(), 1);
    check(single.paneCount == 1 && single.totalSwitches == 0 &&
              single.shaderSwitches == 0 && single.blendSwitches == 0,
          "single pane has no state transitions");
}

void test_benchmark_1000_frames() {
    constexpr std::uint32_t kFrames = 1000;
    constexpr std::uint32_t kPanesPerFrame = 512;
    RadixGlassSorter<1024> sorter;
    Lcg rng{0x12345678u};
    std::uint32_t frameErrors = 0;

    const auto start = std::chrono::steady_clock::now();
    for (std::uint32_t frame = 0; frame < kFrames; ++frame) {
        sorter.reset();
        for (std::uint32_t i = 0; i < kPanesPerFrame; ++i) {
            const std::uint32_t r = rng.next();
            const GlassBlendBucket bucket =
                static_cast<GlassBlendBucket>(r % 3u);
            const float depth =
                static_cast<float>((r >> 8) & 0xFFFFu) * (1.0f / 65535.0f);
            const std::uint8_t material =
                static_cast<std::uint8_t>((r >> 24) & 0x07u);
            const std::uint8_t layer =
                static_cast<std::uint8_t>(i & 0x3Fu);
            if (!sorter.submit(bucket, depth, material, layer, i)) {
                ++frameErrors;
            }
        }
        if (sorter.sort() != kPanesPerFrame) {
            ++frameErrors;
        }
        const GlassPaneEntry* panes = sorter.panes();
        for (std::uint32_t i = 1; i < kPanesPerFrame; ++i) {
            if (panes[i - 1].key.sortKey > panes[i].key.sortKey) {
                ++frameErrors;
            }
        }
        if (panes[0].key.bucket() != GlassBlendBucket::kOpaque ||
            panes[kPanesPerFrame - 1].key.bucket() !=
                GlassBlendBucket::kAlphaGlass) {
            ++frameErrors;
        }
    }
    const auto end = std::chrono::steady_clock::now();
    const auto elapsedUs =
        std::chrono::duration_cast<std::chrono::microseconds>(end - start).count();

    check(frameErrors == 0, "1000 benchmark frames sort cleanly and exactly");
    check(elapsedUs >= 0 && elapsedUs < 5000000,
          "1000-frame 512-pane sort benchmark finishes under 5 seconds");
    const double avgUs = static_cast<double>(elapsedUs) /
                         static_cast<double>(kFrames);
    std::printf("GLASS_BENCHMARK frames=%u panes=%u total_us=%lld avg_us=%.2f\n",
                kFrames,
                kPanesPerFrame,
                static_cast<long long>(elapsedUs),
                avgUs);
}

}  // namespace

int main() {
    test_key_packing_and_depth_clamping();
    test_random_512_exact_ordering();
    test_deterministic_stability();
    test_overflow_capacity_clamp();
    test_state_switches_helper();
    test_benchmark_1000_frames();
    if (g_failures != 0) {
        std::printf("GLASS_SORTER_FAILURES=%d\n", g_failures);
        return 1;
    }
    std::printf("ALL_GLASS_SORTER_TESTS_PASS\n");
    return 0;
}
`;

test(
  'live g++ C++20 compile & run: xr_glass_sorter ordering, stability, clamping, overflow, benchmark',
  { skip: hasGxx ? false : 'g++ not available on PATH' },
  () => {
    const workDir = mkdtempSync(path.join(tmpdir(), 'blood-aura-glass-sorter-'));
    try {
      const sourcePath = path.join(workDir, 'cpp_glass_sorter_test.cpp');
      const binaryPath = path.join(workDir, 'cpp_glass_sorter_test');
      writeFileSync(sourcePath, CPP_SOURCE, 'utf8');

      const compile = spawnSync(
        'g++',
        [
          '-std=c++20',
          '-Wall',
          '-Wextra',
          '-Werror',
          '-Wpedantic',
          '-O2',
          '-I',
          cppRoot,
          sourcePath,
          '-o',
          binaryPath,
        ],
        { encoding: 'utf8', timeout: 120000 },
      );
      assert.equal(
        compile.error,
        undefined,
        `g++ spawn failed: ${compile.error?.message ?? ''}`,
      );
      assert.equal(
        compile.status,
        0,
        `g++ compile failed (status ${compile.status}):\n${compile.stderr}\n${compile.stdout}`,
      );

      const run = spawnSync(binaryPath, [], {
        encoding: 'utf8',
        timeout: 30000,
      });
      assert.equal(run.error, undefined, `binary spawn failed: ${run.error?.message ?? ''}`);
      assert.equal(
        run.status,
        0,
        `compiled binary failed (status ${run.status}):\n${run.stdout}\n${run.stderr}`,
      );
      assert.ok(
        run.stdout.includes('ALL_GLASS_SORTER_TESTS_PASS'),
        `unexpected binary stdout: ${JSON.stringify(run.stdout)}`,
      );
      assert.match(run.stdout, /GLASS_BENCHMARK frames=1000 panes=512 total_us=\d+ avg_us=\d+\.\d+/);
    } finally {
      rmSync(workDir, { recursive: true, force: true });
    }
  },
);
