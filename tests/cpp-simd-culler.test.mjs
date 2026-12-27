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
const headerPath = path.join(cppRoot, 'perf', 'bxr_simd_culler.hpp');

test('static contract: bxr_simd_culler.hpp hygiene and SIMD layout', () => {
  const source = readFileSync(headerPath, 'utf8');
  assert.ok(source.trim().length > 0, 'header must not be empty');
  assert.ok(source.includes('C++20'), 'header documents its C++20 contract');
  assert.match(source, /^\s*#pragma\s+once\b/m, 'header uses #pragma once');
  assert.ok(
    source.includes('namespace bloodxr::perf {'),
    'header declares namespace bloodxr::perf',
  );
  assert.ok(
    source.includes('}  // namespace bloodxr::perf'),
    'header closes namespace bloodxr::perf',
  );
  assert.ok(
    source.includes('#if defined(__ARM_NEON)'),
    'header has an __ARM_NEON intrinsics path',
  );
  assert.ok(
    source.includes('cull_frustum_4wide_scalar'),
    'header includes an exact scalar 4-wide fallback',
  );
  assert.ok(
    /alignas\s*\(\s*(?:kCullerCacheLineBytes|64)\s*\)/.test(source),
    'header 64-byte aligns the SoA batch',
  );

  const code = source
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/\/\/[^\n]*/g, ' ');
  assert.equal(
    /\b(?:new|malloc|calloc|realloc|free)\b/.test(code),
    false,
    'header must not allocate on the heap',
  );
  assert.equal(
    /\bstd::vector\b/.test(code),
    false,
    'header must not use std::vector',
  );
  assert.equal(
    /\bstd::string\b/.test(code),
    false,
    'header must not use std::string',
  );
});

const CPP_SOURCE = String.raw`#include "perf/bxr_instance_culler.hpp"
#include "perf/bxr_simd_culler.hpp"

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

bool nearly_equal(float a, float b, float tolerance = 1e-4f) {
    return std::fabs(a - b) <= tolerance;
}

struct ReferenceResult {
    std::uint64_t leftMask = 0;
    std::uint64_t rightMask = 0;
    std::uint64_t unionMask = 0;
    std::size_t visibleCount = 0;
    std::array<std::uint16_t, kMaxPackedSpheres> visibleIndices{};
};

template <std::size_t MaxN>
ReferenceResult reference_cull(const Frustum& left_eye,
                               const Frustum& right_eye,
                               const InstanceBatchSoA<MaxN>& batch,
                               std::size_t count) {
    ReferenceResult ref{};
    std::size_t limit = count;
    if (limit > MaxN) {
        limit = MaxN;
    }
    if (limit > kMaxPackedSpheres) {
        limit = kMaxPackedSpheres;
    }
    for (std::size_t i = 0; i < limit; ++i) {
        const BoundingSphere sphere = batch.at(i);
        if (sphere_visible_in_frustum(left_eye, sphere.center, sphere.radius)) {
            ref.leftMask |= (std::uint64_t{1} << i);
        }
        if (sphere_visible_in_frustum(right_eye, sphere.center, sphere.radius)) {
            ref.rightMask |= (std::uint64_t{1} << i);
        }
    }
    ref.unionMask = ref.leftMask | ref.rightMask;
    for (std::size_t i = 0; i < limit; ++i) {
        if ((ref.unionMask & (std::uint64_t{1} << i)) != 0ULL) {
            ref.visibleIndices[ref.visibleCount++] = static_cast<std::uint16_t>(i);
        }
    }
    return ref;
}

bool same_result(const StereoCullResult& actual, const ReferenceResult& ref) {
    if (actual.leftMask != ref.leftMask ||
        actual.rightMask != ref.rightMask ||
        actual.unionMask != ref.unionMask ||
        actual.visibleCount != ref.visibleCount) {
        return false;
    }
    for (std::size_t i = 0; i < ref.visibleCount; ++i) {
        if (actual.visibleIndices[i] != ref.visibleIndices[i]) {
            return false;
        }
    }
    return true;
}

// Compile-time check that plane extraction is constexpr-friendly.
constexpr Mat4f kManualPerspective = [] {
    Mat4f m{};
    m.m[0] = 1.5f;
    m.m[5] = 1.0f;
    m.m[10] = -1.001001f;
    m.m[11] = -1.0f;
    m.m[14] = -0.1001f;
    return m;
}();
constexpr Frustum kConstexprFrustum = extract_frustum_planes_constexpr(kManualPerspective);
static_assert(kConstexprFrustum.valid, "constexpr frustum extraction must succeed");
static_assert(kConstexprFrustum.planes[0].normal.x > 0.0f,
              "left plane normal must point inward (+X)");
static_assert(kConstexprFrustum.planes[1].normal.x < 0.0f,
              "right plane normal must point inward (-X)");
static_assert(!make_frustum_constexpr(Mat4f{}).valid,
              "identity/degenerate clip matrix must be invalid");

void test_layout_and_api() {
    using Batch = InstanceBatchSoA<64>;
    check(alignof(Batch) == 64, "InstanceBatchSoA<64> is 64-byte aligned");
    check(Batch::capacity() == 64, "capacity is 64");
    check(Batch::padded_capacity() == 64 && Batch::kPaddedCount == 64,
          "64 capacity pads to a multiple of four");
    check(InstanceBatchSoA<61>::kPaddedCount == 64 &&
              InstanceBatchSoA<61>::padded_capacity() == 64,
          "61 capacity pads up to 64");
    check(InstanceBatchSoA<1>::kPaddedCount == 4,
          "1 capacity pads up to 4");
    check(InstanceBatchSoA<65>::kPaddedCount == 68,
          "65 capacity pads up to 68");

    Batch batch;
    check(reinterpret_cast<std::uintptr_t>(batch.cx.data()) % 64 == 0,
          "cx array is 64-byte aligned");
    check(reinterpret_cast<std::uintptr_t>(batch.cy.data()) % 64 == 0,
          "cy array is 64-byte aligned");
    check(reinterpret_cast<std::uintptr_t>(batch.cz.data()) % 64 == 0,
          "cz array is 64-byte aligned");
    check(reinterpret_cast<std::uintptr_t>(batch.radius.data()) % 64 == 0,
          "radius array is 64-byte aligned");
    check(sizeof(InstanceBatchSoA<64>) % 64 == 0,
          "batch total size is a multiple of the cache line");

    check(batch.push(BoundingSphere{Vec3f{1.0f, 2.0f, 3.0f}, 0.5f}),
          "push accepts an instance");
    check(batch.count == 1, "push increments count");
    check(batch.at(0).center.x == 1.0f && batch.at(0).center.y == 2.0f &&
              batch.at(0).center.z == 3.0f && batch.at(0).radius == 0.5f,
          "at round-trips pushed values");
    check(batch.set(5, Vec3f{-1.0f, -2.0f, -3.0f}, 0.25f),
          "set accepts an in-range index");
    check(batch.count == 6, "set beyond count extends count");
    check(batch.at(5).center.z == -3.0f && batch.at(5).radius == 0.25f,
          "set stores values at the requested index");
    check(!batch.set(64, Vec3f{0.0f, 0.0f, -1.0f}, 0.5f),
          "set rejects out-of-range index");
    for (int i = 0; i < 64; ++i) {
        batch.push(BoundingSphere{Vec3f{0.0f, 0.0f, -1.0f}, 0.1f});
    }
    check(batch.count == 64, "push stops at capacity");
    check(!batch.push(BoundingSphere{Vec3f{0.0f, 0.0f, -1.0f}, 0.1f}),
          "push rejects when full");
    batch.clear();
    check(batch.count == 0 && batch.cx[0] == 0.0f && batch.radius[63] == 0.0f,
          "clear resets count and arrays");

    const Frustum runtime_frustum = extract_frustum_planes(kManualPerspective);
    check(runtime_frustum.valid, "runtime extraction agrees on validity");
    for (std::size_t i = 0; i < runtime_frustum.planes.size(); ++i) {
        check(nearly_equal(runtime_frustum.planes[i].normal.x,
                           kConstexprFrustum.planes[i].normal.x) &&
                  nearly_equal(runtime_frustum.planes[i].normal.y,
                               kConstexprFrustum.planes[i].normal.y) &&
                  nearly_equal(runtime_frustum.planes[i].normal.z,
                               kConstexprFrustum.planes[i].normal.z) &&
                  nearly_equal(runtime_frustum.planes[i].distance,
                               kConstexprFrustum.planes[i].distance),
              "constexpr extraction matches runtime extraction within 1e-4");
    }
}

void test_stereo_eye_masks() {
    const Frustum left = extract_frustum_planes(make_aura_eye_clip_from_world(-0.032f));
    const Frustum right = extract_frustum_planes(make_aura_eye_clip_from_world(0.032f));
    check(left.valid && right.valid, "Aura eye frusta extract as valid");

    InstanceBatchSoA<4> batch;
    check(batch.push(Vec3f{-1.12f, 0.0f, -1.0f}, 0.01f), "left-only instance added");
    check(batch.push(Vec3f{1.12f, 0.0f, -1.0f}, 0.01f), "right-only instance added");
    check(batch.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.25f), "both-eyes instance added");
    check(batch.push(Vec3f{0.0f, 0.0f, 5.0f}, 0.1f), "behind-camera instance added");

    const StereoCullResult result = cull_stereo_4wide(left, right, batch);
    check(result.leftMask == 0b0101ULL, "left eye sees left-only + both instances");
    check(result.rightMask == 0b0110ULL, "right eye sees right-only + both instances");
    check(result.unionMask == 0b0111ULL, "union mask sees all three visible instances");
    check(result.visibleCount == 3, "three compact visible indices emitted");
    check(result.visibleIndices[0] == 0 && result.visibleIndices[1] == 1 &&
              result.visibleIndices[2] == 2,
          "visible indices are compact and ascending");

    const ReferenceResult ref = reference_cull(left, right, batch, batch.count);
    check(same_result(result, ref), "stereo masks match scalar reference exactly");

    // A left-only sphere is genuinely culled by the right eye alone.
    check(sphere_visible_in_frustum(left, Vec3f{-1.12f, 0.0f, -1.0f}, 0.01f) &&
              !sphere_visible_in_frustum(right, Vec3f{-1.12f, 0.0f, -1.0f}, 0.01f),
          "left-only probe position is left-eye visible, right-eye culled");
    check(!sphere_visible_in_frustum(left, Vec3f{1.12f, 0.0f, -1.0f}, 0.01f) &&
              sphere_visible_in_frustum(right, Vec3f{1.12f, 0.0f, -1.0f}, 0.01f),
          "right-only probe position is right-eye visible, left-eye culled");

    // Odd count exercises the partial final 4-wide lane mask.
    InstanceBatchSoA<5> partial;
    partial.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.5f);
    partial.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.5f);
    partial.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.5f);
    partial.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.5f);
    partial.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.5f);
    const StereoCullResult p4 = cull_stereo_4wide(left, right, partial, 4);
    const StereoCullResult p5 = cull_stereo_4wide(left, right, partial, 5);
    check(p4.leftMask == 0xFULL && p4.rightMask == 0xFULL &&
              p4.unionMask == 0xFULL && p4.visibleCount == 4,
          "count=4 masks lanes beyond count");
    check(p5.unionMask == 0x1FULL && p5.visibleCount == 5,
          "count=5 includes the partial final lane");
    check(same_result(p4, reference_cull(left, right, partial, 4)),
          "partial count=4 matches reference");
    check(same_result(p5, reference_cull(left, right, partial, 5)),
          "partial count=5 matches reference");
    check(cull_stereo_4wide(left, right, partial, 0).unionMask == 0ULL,
          "count=0 yields empty mask");
    check(cull_stereo_4wide(left, right, partial, 99).unionMask == 0x1FULL,
          "count beyond capacity clamps to batch capacity");
}

void test_nan_and_invalid_rejection() {
    const Frustum left = extract_frustum_planes(make_aura_eye_clip_from_world(-0.032f));
    const Frustum right = extract_frustum_planes(make_aura_eye_clip_from_world(0.032f));
    const float nan = std::numeric_limits<float>::quiet_NaN();
    const float inf = std::numeric_limits<float>::infinity();

    InstanceBatchSoA<8> batch;
    batch.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.5f);      // 0: visible
    batch.push(Vec3f{0.0f, 0.0f, -1.0f}, nan);       // 1: NaN radius rejected
    batch.push(Vec3f{0.0f, 0.0f, -1.0f}, -0.25f);    // 2: negative radius rejected
    batch.push(Vec3f{nan, 0.0f, -1.0f}, 0.5f);       // 3: NaN center rejected
    batch.push(Vec3f{0.0f, 0.0f, -1.0f}, inf);       // 4: Inf radius rejected
    batch.push(Vec3f{0.0f, inf, -1.0f}, 0.5f);       // 5: Inf center rejected
    batch.push(Vec3f{0.0f, 0.0f, -1.0f}, 0.0f);      // 6: zero radius visible
    batch.push(Vec3f{0.0f, 0.0f, -1.0f}, -0.0f);     // 7: -0.0 radius accepted
    const StereoCullResult result = cull_stereo_4wide(left, right, batch);
    check(result.unionMask == 0b11000001ULL,
          "NaN/Inf/negative spheres rejected, finite spheres kept");

    const ReferenceResult ref = reference_cull(left, right, batch, batch.count);
    check(same_result(result, ref), "NaN-safe rejection matches scalar reference");

    // Invalid frusta must never cull, matching sphere_visible_in_frustum().
    const Frustum invalid{};
    const StereoCullResult invalid_result =
        cull_stereo_4wide(invalid, invalid, batch);
    check(invalid_result.leftMask == 0xFFULL && invalid_result.rightMask == 0xFFULL &&
              invalid_result.unionMask == 0xFFULL && invalid_result.visibleCount == 8,
          "invalid frustum treats every instance as visible");
    check(same_result(invalid_result, reference_cull(invalid, invalid, batch, batch.count)),
          "invalid frustum behavior matches scalar reference");
}

struct Xorshift64 {
    std::uint64_t state = 0x9e3779b97f4a7c15ULL;

    std::uint64_t next() noexcept {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        return state;
    }

    float unit() noexcept {
        return static_cast<float>(next() >> 40) * (1.0f / 16777216.0f);
    }

    float range(float lo, float hi) noexcept {
        return lo + (hi - lo) * unit();
    }
};

void test_randomized_equivalence_512() {
    const Frustum left = extract_frustum_planes(make_aura_eye_clip_from_world(-0.032f));
    const Frustum right = extract_frustum_planes(make_aura_eye_clip_from_world(0.032f));
    const float nan = std::numeric_limits<float>::quiet_NaN();
    Xorshift64 rng;
    std::size_t total_instances = 0;
    std::size_t total_visible = 0;
    std::size_t cases[8] = {0, 0, 0, 0, 0, 0, 0, 0};

    constexpr std::size_t kBatches = 512 / 64;
    for (std::size_t b = 0; b < kBatches; ++b) {
        InstanceBatchSoA<64> batch;
        for (std::size_t i = 0; i < 64; ++i) {
            const std::size_t kind = i % 12;
            Vec3f center{rng.range(-6.0f, 6.0f), rng.range(-4.0f, 4.0f),
                         rng.range(-12.0f, 4.0f)};
            float radius = rng.range(0.0f, 2.0f);
            switch (kind) {
                case 0:
                    center = Vec3f{0.0f, 0.0f, -2.0f};
                    radius = 0.5f;
                    break;
                case 1:
                    center = Vec3f{0.0f, 0.0f, 5.0f};  // behind near plane
                    radius = 0.25f;
                    break;
                case 2:
                    center = Vec3f{0.0f, 0.0f, -2.0f};
                    radius = nan;  // NaN radius
                    break;
                case 3:
                    center = Vec3f{-8.0f, 0.0f, -1.0f};  // outside left
                    radius = 0.1f;
                    break;
                case 4:
                    center = Vec3f{8.0f, 0.0f, -1.0f};  // outside right
                    radius = 0.1f;
                    break;
                case 5:
                    center = Vec3f{0.0f, 8.0f, -1.0f};  // outside top
                    radius = 0.1f;
                    break;
                case 6:
                    center = Vec3f{0.0f, -8.0f, -1.0f};  // outside bottom
                    radius = 0.1f;
                    break;
                case 7:
                    center = Vec3f{0.0f, 0.0f, -1.0f};
                    radius = -0.5f;  // negative radius
                    break;
                case 8:
                    center = Vec3f{nan, 0.0f, -1.0f};  // NaN center
                    radius = 0.5f;
                    break;
                case 9:
                    center = Vec3f{0.0f, 0.0f, -1.0f};
                    radius = std::numeric_limits<float>::infinity();
                    break;
                case 10:
                    center = Vec3f{-1.12f, 0.0f, -1.0f};  // left eye only
                    radius = 0.01f;
                    break;
                case 11:
                    center = Vec3f{1.12f, 0.0f, -1.0f};  // right eye only
                    radius = 0.01f;
                    break;
                default:
                    break;
            }
            batch.push(center, radius);
        }

        const StereoCullResult result = cull_stereo_4wide(left, right, batch);
        const ReferenceResult ref = reference_cull(left, right, batch, batch.count);
        ++cases[b];
        if (!same_result(result, ref)) {
            std::printf("FAIL: randomized batch %zu mismatch left=%llx/%llx right=%llx/%llx union=%llx/%llx count=%zu/%zu\n",
                        b,
                        static_cast<unsigned long long>(result.leftMask),
                        static_cast<unsigned long long>(ref.leftMask),
                        static_cast<unsigned long long>(result.rightMask),
                        static_cast<unsigned long long>(ref.rightMask),
                        static_cast<unsigned long long>(result.unionMask),
                        static_cast<unsigned long long>(ref.unionMask),
                        result.visibleCount, ref.visibleCount);
            ++g_failures;
        }
        total_instances += batch.count;
        total_visible += result.visibleCount;
    }
    check(total_instances == 512, "exactly 512 randomized instances were culled");
    check(total_visible > 0 && total_visible < total_instances,
          "randomized population mixes visible and culled instances");

    // Every batch must contain at least one instance matching its expected
    // injected category; verify aggregate coverage of both eyes and union.
    std::size_t left_only = 0;
    std::size_t right_only = 0;
    std::size_t both = 0;
    for (std::size_t b = 0; b < kBatches; ++b) {
        InstanceBatchSoA<64> probe;
        Xorshift64 replay;
        for (std::size_t i = 0; i < 64; ++i) {
            const std::size_t kind = i % 12;
            Vec3f center{replay.range(-6.0f, 6.0f), replay.range(-4.0f, 4.0f),
                         replay.range(-12.0f, 4.0f)};
            float radius = replay.range(0.0f, 2.0f);
            if (kind == 0) {
                center = Vec3f{0.0f, 0.0f, -2.0f};
                radius = 0.5f;
            } else if (kind == 1) {
                center = Vec3f{0.0f, 0.0f, 5.0f};
                radius = 0.25f;
            } else if (kind == 2) {
                center = Vec3f{0.0f, 0.0f, -2.0f};
                radius = nan;
            } else if (kind == 3) {
                center = Vec3f{-8.0f, 0.0f, -1.0f};
                radius = 0.1f;
            } else if (kind == 4) {
                center = Vec3f{8.0f, 0.0f, -1.0f};
                radius = 0.1f;
            } else if (kind == 5) {
                center = Vec3f{0.0f, 8.0f, -1.0f};
                radius = 0.1f;
            } else if (kind == 6) {
                center = Vec3f{0.0f, -8.0f, -1.0f};
                radius = 0.1f;
            } else if (kind == 7) {
                center = Vec3f{0.0f, 0.0f, -1.0f};
                radius = -0.5f;
            } else if (kind == 8) {
                center = Vec3f{nan, 0.0f, -1.0f};
                radius = 0.5f;
            } else if (kind == 9) {
                center = Vec3f{0.0f, 0.0f, -1.0f};
                radius = std::numeric_limits<float>::infinity();
            } else if (kind == 10) {
                center = Vec3f{-1.12f, 0.0f, -1.0f};
                radius = 0.01f;
            } else if (kind == 11) {
                center = Vec3f{1.12f, 0.0f, -1.0f};
                radius = 0.01f;
            }
            probe.push(center, radius);
        }
        const StereoCullResult r = cull_stereo_4wide(left, right, probe);
        left_only += popcount_mask(r.leftMask & ~r.rightMask);
        right_only += popcount_mask(r.rightMask & ~r.leftMask);
        both += popcount_mask(r.leftMask & r.rightMask);
    }
    check(left_only > 0 || right_only > 0,
          "randomized population exposes single-eye-only visibility");
    check(both > 0, "randomized population includes both-eyes-visible instances");
    (void)cases;
}

void test_throughput_100k() {
    const Frustum left = extract_frustum_planes(make_aura_eye_clip_from_world(-0.032f));
    const Frustum right = extract_frustum_planes(make_aura_eye_clip_from_world(0.032f));
    InstanceBatchSoA<64> batch;
    for (std::size_t i = 0; i < 64; ++i) {
        const float t = static_cast<float>(i) / 64.0f;
        batch.push(Vec3f{(t - 0.5f) * 4.0f, (t - 0.5f) * 2.0f,
                        -1.0f - (t * 10.0f)},
                  0.2f + 0.3f * t);
    }

    constexpr std::size_t kIterations = 100000;
    std::uint64_t checksum = 0;
    const auto start = std::chrono::steady_clock::now();
    for (std::size_t iter = 0; iter < kIterations; ++iter) {
        // Mutate one lane so the loop body cannot be hoisted out.
        batch.radius[iter & 63] += 0.0001f;
        const StereoCullResult result = cull_stereo_4wide(left, right, batch);
        checksum += result.unionMask;
    }
    const auto stop = std::chrono::steady_clock::now();
    const double seconds = std::chrono::duration<double>(stop - start).count();
    const double rate = static_cast<double>(kIterations) / seconds;

    check(checksum != 0, "throughput checksum observed visible instances");
    check(seconds > 0.0, "throughput elapsed time is positive");
    check(rate > 10000.0, "stereo culling sustains more than 10k batches/sec");
    std::printf("SIMD_THROUGHPUT culls=%zu instances=%zu seconds=%.6f culls_per_sec=%.0f\n",
                kIterations, kIterations * 64, seconds, rate);
}

}  // namespace

int main() {
    test_layout_and_api();
    test_stereo_eye_masks();
    test_nan_and_invalid_rejection();
    test_randomized_equivalence_512();
    test_throughput_100k();
    if (g_failures != 0) {
        std::printf("SIMD_CULLER_FAILURES=%d\n", g_failures);
        return 1;
    }
    std::printf("ALL_SIMD_CULLER_TESTS_PASS\n");
    return 0;
}
`;

const gxxProbe = spawnSync('g++', ['--version'], { encoding: 'utf8' });
const hasGxx = gxxProbe.status === 0;

test(
  'live g++ C++20 compile & run: bxr_simd_culler.hpp equivalence, stereo masks, throughput',
  { skip: hasGxx ? false : 'g++ not available on PATH' },
  () => {
    const workDir = mkdtempSync(path.join(tmpdir(), 'blood-aura-simd-culler-'));
    try {
      const sourcePath = path.join(workDir, 'cpp_simd_culler.cpp');
      const binaryPath = path.join(workDir, 'cpp_simd_culler');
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
        timeout: 60000,
      });
      assert.equal(run.error, undefined, `binary spawn failed: ${run.error?.message ?? ''}`);
      assert.equal(
        run.status,
        0,
        `compiled binary failed (status ${run.status}):\n${run.stdout}\n${run.stderr}`,
      );
      assert.ok(
        run.stdout.includes('ALL_SIMD_CULLER_TESTS_PASS'),
        `missing pass marker in stdout:\n${run.stdout}`,
      );
      const match = run.stdout.match(
        /SIMD_THROUGHPUT culls=(\d+) instances=(\d+) seconds=([\d.]+) culls_per_sec=(\d+)/,
      );
      assert.ok(match, `throughput line missing from stdout:\n${run.stdout}`);
      assert.equal(Number(match[1]), 100000, 'throughput ran 100,000 stereo culls');
      assert.equal(Number(match[2]), 6400000, 'throughput culled 6.4M instances');
      assert.ok(Number(match[3]) > 0, 'throughput elapsed seconds positive');
      assert.ok(Number(match[4]) > 10000, 'throughput above 10k culls/sec floor');
    } finally {
      rmSync(workDir, { recursive: true, force: true });
    }
  },
);
