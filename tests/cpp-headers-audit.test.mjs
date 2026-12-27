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

const HEADERS = [
  {
    rel: 'perf/bxr_instance_culler.hpp',
    namespace: 'bloodxr::perf',
    hotPathAllocationFree: true,
  },
  {
    rel: 'perf/bxr_mesh_batcher.hpp',
    namespace: 'bloodxr::perf',
    hotPathAllocationFree: true,
  },
  {
    rel: 'perf/bxr_lod_selector.hpp',
    namespace: 'bloodxr::perf',
    hotPathAllocationFree: true,
  },
  {
    rel: 'perf/bxr_abi_validator.hpp',
    namespace: 'bloodxr::perf',
    hotPathAllocationFree: true,
  },
  {
    rel: 'vulkan/xr_multilayer_compositor.hpp',
    namespace: 'bloodxr::xr',
    hotPathAllocationFree: true,
  },
  {
    rel: 'vulkan/xr_staging_ring.hpp',
    namespace: 'bloodxr::vulkan',
    hotPathAllocationFree: true,
  },
];

function stripComments(source) {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/\/\/[^\n]*/g, ' ');
}

function readHeader(rel) {
  return readFileSync(path.join(cppRoot, rel), 'utf8');
}

for (const header of HEADERS) {
  test(`static hygiene: ${header.rel}`, () => {
    const content = readHeader(header.rel);
    assert.ok(content.trim().length > 0, `${header.rel} must not be empty`);
    assert.ok(content.includes('C++20'), `${header.rel} documents its C++20 contract`);

    const hasPragmaOnce = /^\s*#pragma\s+once\b/m.test(content);
    const guard = content.match(
      /^\s*#ifndef\s+([A-Za-z0-9_]+)\s*\r?\n\s*#define\s+\1\b/m,
    );
    assert.ok(
      hasPragmaOnce || guard !== null,
      `${header.rel} must use #pragma once or an include guard`,
    );
    if (guard !== null) {
      const guardName = guard[1];
      const endifCount = (content.match(/^\s*#endif\b/gm) ?? []).length;
      assert.ok(endifCount >= 1, `${header.rel} must close its include guard`);
      assert.ok(
        new RegExp(`#endif\\s*//\\s*${guardName}`).test(content),
        `${header.rel} must annotate the closing #endif with ${guardName}`,
      );
    }

    assert.ok(
      content.includes(`namespace ${header.namespace} {`),
      `${header.rel} must declare namespace ${header.namespace}`,
    );
    assert.ok(
      content.includes(`}  // namespace ${header.namespace}`),
      `${header.rel} must close namespace ${header.namespace}`,
    );

    const code = stripComments(content);
    assert.equal(
      /\b(?:new|malloc|calloc|realloc|free)\b/.test(code),
      false,
      `${header.rel} must not use raw heap allocation (new/malloc/calloc/realloc/free)`,
    );

    if (header.rel !== 'perf/bxr_abi_validator.hpp') {
      assert.equal(
        /\bstd::vector\b/.test(code),
        false,
        `${header.rel} hot path must not use std::vector`,
      );
    } else {
      // bxr_abi_validator.hpp has one diagnostic-only helper returning
      // std::vector<string_view>; everything from BootConfigValidation onward is
      // the hot-path/validator surface and must stay allocation-free.
      const hotPathStart = code.indexOf('struct BootConfigValidation');
      assert.ok(hotPathStart > 0, 'BootConfigValidation must exist');
      const hotPathCode = code.slice(hotPathStart);
      assert.equal(
        /\bstd::vector\b/.test(hotPathCode),
        false,
        'bxr_abi_validator.hpp hot path must not use std::vector',
      );
      assert.equal(
        /\b(?:new|malloc|calloc|realloc)\b/.test(hotPathCode),
        false,
        'bxr_abi_validator.hpp hot path must not allocate on the heap',
      );
    }

    assert.equal(
      /\bstd::string\b/.test(code),
      false,
      `${header.rel} should use std::string_view rather than owning std::string`,
    );
  });
}

const gxxProbe = spawnSync('g++', ['--version'], { encoding: 'utf8' });
const hasGxx = gxxProbe.status === 0;

const CPP_AUDIT_SOURCE = String.raw`#include "perf/bxr_instance_culler.hpp"
#include "perf/bxr_mesh_batcher.hpp"
#include "perf/bxr_lod_selector.hpp"
#include "perf/bxr_abi_validator.hpp"
#include "vulkan/xr_multilayer_compositor.hpp"
#include "vulkan/xr_staging_ring.hpp"

#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <limits>
#include <span>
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

bool nearly_equal_double(double a, double b, double tolerance = 1e-4) {
    return std::fabs(a - b) <= tolerance;
}

void test_instance_culler() {
    using namespace bloodxr::perf;
    const Mat4f left_clip = make_aura_eye_clip_from_world(-0.032f);
    const Mat4f right_clip = make_aura_eye_clip_from_world(0.032f);
    const Frustum left = extract_frustum_planes(left_clip);
    const Frustum right = extract_frustum_planes(right_clip);
    check(left.valid && right.valid, "eye frusta extract as valid");
    check(make_frustum(left_clip).valid, "make_frustum alias returns valid frustum");

    const Vec3f center{0.0f, 0.0f, -1.0f};
    check(
        sphere_visible_in_frustum(left, center, 0.25f) &&
            sphere_visible_in_frustum(right, center, 0.25f),
        "center instance is visible in both eyes");
    const Vec3f behind{0.0f, 0.0f, 5.0f};
    check(
        !sphere_visible_in_frustum(left, behind, 0.25f) &&
            !sphere_visible_in_frustum(right, behind, 0.25f),
        "behind-camera instance is culled in both eyes");

    const std::array<BoundingSphere, 2> spheres = {
        BoundingSphere{center, 0.25f},
        BoundingSphere{behind, 0.25f},
    };
    const std::uint64_t mask = cull_dual_eye_spheres(left, right, spheres);
    check(mask == 1ULL, "dual-eye packed mask keeps center and culls behind");
    check(popcount_mask(mask) == 1, "popcount_mask counts visible instances");
    check(
        cull_dual_eye_spheres(left, right, nullptr, 5) == 0ULL,
        "null sphere array yields empty mask");
}

void test_mesh_batcher() {
    using namespace bloodxr::perf;
    const std::uint64_t opaque_key =
        pack_sort_key(1, BxrBlendMode::kOpaque, 7, 9, 100, 3);
    const BxrSortKeyFields fields = unpack_sort_key(opaque_key);
    check(
        fields.renderPass == 1 && fields.blendMode == BxrBlendMode::kOpaque &&
            fields.materialId == 7 && fields.meshId == 9 &&
            fields.depthQuantized == 100 && fields.flags == 3,
        "pack/unpack sort key round-trips every field");
    check(sort_key_depth(opaque_key) == 100, "opaque logical depth decodes");
    check(
        quantize_depth(std::numeric_limits<float>::quiet_NaN()) == kSortKeyMaxDepth,
        "NaN depth quantizes to far plane");

    const std::uint64_t alpha_key =
        pack_sort_key(1, BxrBlendMode::kAlphaBlend, 7, 9, 100, 0);
    check(
        sort_key_depth(alpha_key) == 100 &&
            sort_key_encoded_depth(alpha_key) == 0xFFFFu - 100u,
        "transparent key stores complemented depth while decoding logical depth");

    BxrMeshBatcher<64, 16> opaque_batcher;
    check(opaque_batcher.submit(0, BxrBlendMode::kOpaque, 1, 2, 500, 0, 11),
          "opaque instance 500 submitted");
    check(opaque_batcher.submit(0, BxrBlendMode::kOpaque, 1, 2, 100, 0, 12),
          "opaque instance 100 submitted");
    check(opaque_batcher.submit(0, BxrBlendMode::kOpaque, 1, 2, 300, 0, 13),
          "opaque instance 300 submitted");
    check(opaque_batcher.submit(0, BxrBlendMode::kOpaque, 1, 2, 300, 0, 14),
          "opaque duplicate-depth instance submitted");
    check(opaque_batcher.build_batches() == 1, "identical opaque group coalesces to one batch");
    check(opaque_batcher.batch_count() == 1, "one batch reported");
    const BxrDrawBatch* opaque_batch = opaque_batcher.batch_at(0);
    check(
        opaque_batch != nullptr && opaque_batch->firstInstance == 0 &&
            opaque_batch->instanceCount == 4 && opaque_batch->materialId == 1 &&
            opaque_batch->meshId == 2 && opaque_batch->blendMode == BxrBlendMode::kOpaque,
        "coalesced opaque batch spans all four instances");
    check(nearly_equal_double(opaque_batcher.draw_call_reduction_ratio(), 0.75),
          "draw call reduction ratio is 0.75 for four instances in one batch");
    const BxrMeshInstance* oi = opaque_batcher.instances();
    check(
        sort_key_depth(oi[0].sortKey) == 100 && sort_key_depth(oi[1].sortKey) == 300 &&
            sort_key_depth(oi[2].sortKey) == 300 && sort_key_depth(oi[3].sortKey) == 500,
        "opaque instances sorted front-to-back");
    check(
        oi[0].payload == 12 && oi[1].payload == 13 && oi[2].payload == 14 &&
            oi[3].payload == 11,
        "identical keys preserve deterministic submission sequence");

    BxrMeshBatcher<64, 16> transparent_batcher;
    check(transparent_batcher.submit(0, BxrBlendMode::kAlphaBlend, 1, 2, 500, 0, 1),
          "transparent instance 500 submitted");
    check(transparent_batcher.submit(0, BxrBlendMode::kAlphaBlend, 1, 2, 100, 0, 2),
          "transparent instance 100 submitted");
    check(transparent_batcher.submit(0, BxrBlendMode::kAlphaBlend, 1, 2, 300, 0, 3),
          "transparent instance 300 submitted");
    check(transparent_batcher.build_batches() == 1, "identical transparent group coalesces");
    const BxrMeshInstance* ti = transparent_batcher.instances();
    check(
        sort_key_depth(ti[0].sortKey) == 500 && sort_key_depth(ti[1].sortKey) == 300 &&
            sort_key_depth(ti[2].sortKey) == 100,
        "transparent instances sorted back-to-front");
    check(
        transparent_batcher.opaque_instance_count() == 0 &&
            transparent_batcher.transparent_instance_count() == 3,
        "transparent instance telemetry counted");
}

void test_lod_selector() {
    using namespace bloodxr::perf;
    LodCamera camera{};
    camera.position = LodVec3f{0.0f, 0.0f, 0.0f};
    camera.forward = LodVec3f{0.0f, 0.0f, -1.0f};

    LodObject hero{};
    hero.entity_id = 1;
    hero.center = LodVec3f{0.0f, 0.0f, -10.0f};
    hero.radius = 2.0f;
    hero.base_triangles = 10000;
    LodHysteresisState hero_state{};
    const LodSelection hero_sel = evaluate_lod(camera, hero, hero_state);
    check(hero_sel.valid, "hero selection valid");
    check(hero_sel.tier == LodTier::LOD0_HERO, "large centered object selects LOD0_HERO");
    check(hero_sel.angular_deg > 20.0f, "hero angular diameter exceeds 20 degrees");
    check(hero_sel.foveated, "centered object is inside foveal cone");

    LodObject tiny{};
    tiny.entity_id = 2;
    tiny.center = LodVec3f{0.0f, 0.0f, -10.0f};
    tiny.radius = 0.001f;
    LodHysteresisState tiny_state{};
    const LodSelection tiny_sel = evaluate_lod(camera, tiny, tiny_state);
    check(tiny_sel.valid, "tiny selection valid");
    check(
        tiny_sel.angular_deg < kAuraLodSubpixelAngleDeg,
        "tiny object is below 0.15 degree angular floor");
    check(tiny_sel.tier == LodTier::CULLED_SUBPIXEL, "sub-0.15 degree object is CULLED_SUBPIXEL");

    LodObject mid{};
    mid.entity_id = 3;
    mid.center = LodVec3f{0.0f, 0.0f, -10.0f};
    mid.radius = 0.7f;
    mid.base_triangles = 10000;
    LodHysteresisState nominal_state{};
    LodHysteresisState critical_state{};
    const LodSelection nominal = evaluate_lod(
        camera, mid, nominal_state, LodSelectorConfig{}, ThermalLodTier::NOMINAL);
    const LodSelection critical = evaluate_lod(
        camera, mid, critical_state, LodSelectorConfig{}, ThermalLodTier::CRITICAL);
    check(nominal.tier == LodTier::LOD1_HIGH, "mid object is LOD1_HIGH at nominal thermal");
    check(
        static_cast<int>(critical.tier) > static_cast<int>(nominal.tier),
        "thermal CRITICAL scaling degrades LOD tier");

    LodObject borderline{};
    borderline.entity_id = 4;
    borderline.center = LodVec3f{0.0f, 0.0f, -10.0f};
    borderline.radius = 0.025f;
    LodHysteresisState b_nom_state{};
    LodHysteresisState b_crit_state{};
    const LodSelection b_nom = evaluate_lod(
        camera, borderline, b_nom_state, LodSelectorConfig{}, ThermalLodTier::NOMINAL);
    const LodSelection b_crit = evaluate_lod(
        camera, borderline, b_crit_state, LodSelectorConfig{}, ThermalLodTier::CRITICAL);
    check(b_nom.tier == LodTier::LOD3_IMPOSTOR, "borderline object visible at nominal thermal");
    check(b_crit.tier == LodTier::CULLED_SUBPIXEL, "thermal scaling raises subpixel cull floor");
}

void test_abi_validator() {
    using namespace bloodxr::perf;
    std::array<std::int32_t, 32> out{};
    std::vector<float> inst(4 * kInstanceStride, 0.0f);
    std::vector<std::int32_t> draws(4 * kDrawStride, 0);
    std::vector<std::int32_t> events(4 * kEventStride, 0);
    std::vector<float> env(kEnvWords, 0.0f);
    FrameBufferViews frame{
        std::span<std::int32_t>(out),
        std::span<float>(inst),
        std::span<std::int32_t>(draws),
        std::span<std::int32_t>(events),
        std::span<float>(env),
    };

    FrameValidationOptions options{};
    options.maxInstances = 4;
    options.maxDraws = 4;
    options.maxEvents = 4;
    options.mode = kModeAr;
    options.blend = kBlendAdditive;
    options.clearColor = {0.5f, 0.5f, 0.5f, 1.0f};
    check(!is_pure_black_rgb(options.clearColor), "non-black clear color is detected");

    out[kOutInstances] = 1;
    out[kOutDraws] = 1;
    out[kOutEvents] = 0;
    draws[kDrawFirst] = 0;
    draws[kDrawCount] = 1;

    const float nan = std::numeric_limits<float>::quiet_NaN();
    const float inf = std::numeric_limits<float>::infinity();
    inst[kInstPos + 0] = nan;
    inst[kInstPos + 1] = inf;
    inst[kInstPos + 2] = 2.0f;
    inst[kInstRot + 0] = nan;
    inst[kInstRot + 1] = 0.0f;
    inst[kInstRot + 2] = 0.0f;
    inst[kInstRot + 3] = 1.0f;
    inst[kInstScale + 0] = nan;
    inst[kInstScale + 1] = 1.0f;
    inst[kInstScale + 2] = 1.0f;
    inst[kInstParam] = inf;
    env[kEnvSunDir] = nan;
    env[kEnvExposure] = nan;
    env[kEnvFogEnd] = inf;

    const FrameValidationResult result = validate_and_sanitize_frame(frame, options);
    check(result.has_violation(kViolationArClearNotBlack), "AR non-black clear violation set");
    check(result.has_violation(kViolationInstanceNonFinite), "instance non-finite violation set");
    check(result.has_violation(kViolationEnvironmentNonFinite), "environment non-finite violation set");
    check(!result.has_violation(kViolationInstanceBufferTooShort), "instance buffer accepted");
    check(!result.has_violation(kViolationDrawRangeOutOfBounds), "draw range accepted");
    check(
        result.sanitizedClearColor[0] == 0.0f && result.sanitizedClearColor[1] == 0.0f &&
            result.sanitizedClearColor[2] == 0.0f && result.sanitizedClearColor[3] == 0.0f,
        "AR clear color forced to pure black");
    check(
        inst[kInstPos + 0] == 0.0f && inst[kInstPos + 1] == 0.0f && inst[kInstPos + 2] == 2.0f,
        "instance NaN/Inf position sanitized to finite");
    check(
        inst[kInstRot + 0] == 0.0f && inst[kInstRot + 1] == 0.0f &&
            inst[kInstRot + 2] == 0.0f && inst[kInstRot + 3] == 1.0f,
        "non-finite rotation replaced with identity quaternion");
    check(inst[kInstScale + 0] == 1.0f, "non-finite scale sanitized to 1");
    check(inst[kInstParam] == 0.0f, "non-finite param sanitized to 0");
    check(result.sanitizedInstances == 1, "sanitized instance counter incremented");
    check(result.sanitizedEnvironmentValues == 3, "sanitized environment counter incremented");
    check(
        env[kEnvSunDir] == 0.0f && env[kEnvExposure] == 1.0f && env[kEnvFogEnd] == 52.0f,
        "non-finite environment values replaced with dark safe fallbacks");

    PluginQuarantine quarantine(3);
    check(!quarantine.record_frame(false), "first corrupt frame not yet quarantined");
    check(!quarantine.record_frame(false), "second corrupt frame not yet quarantined");
    check(quarantine.record_frame(false), "third corrupt frame latches quarantine");
    check(
        quarantine.quarantined && quarantine.quarantineCount == 1 &&
            quarantine.consecutiveCorruptFrames == 3 && quarantine.totalCorruptFrames == 3,
        "quarantine counter incremented at threshold");
    check(quarantine.record_frame(true), "quarantined plugin stays latched after clean frame");
    quarantine.release_quarantine();
    check(!quarantine.quarantined && quarantine.quarantineCount == 1, "release clears latch");
    for (int i = 0; i < 3; ++i) {
        quarantine.record_frame(false);
    }
    check(quarantine.quarantined && quarantine.quarantineCount == 2,
          "second quarantine event increments quarantine counter");

    AbiFrameValidator validator(options, 2);
    FrameValidationResult corrupt = validator.validate(frame);
    check(corrupt.has_violation(kViolationArClearNotBlack), "validator reports corrupt frame");
    check(!validator.is_quarantined(), "validator not quarantined after one corrupt frame");
    validator.validate(frame);
    check(validator.is_quarantined(), "validator quarantines on second corrupt frame");
    check(validator.quarantine.quarantineCount == 1, "validator quarantine counter incremented");
}

void test_multilayer_compositor() {
    using namespace bloodxr::xr;
    MultilayerCompositor compositor;
    for (std::uint32_t i = 1; i <= 20; ++i) {
        CompositorLayer layer{};
        layer.id = i;
        layer.type = (i == 20) ? CompositorLayerType::kProjection3D
                               : CompositorLayerType::kQuadAppPanel;
        layer.focused = (i <= 2);
        layer.pose.depth_m = (i == 20) ? 0.25f : static_cast<float>(i);
        layer.texture_width = 1920;
        layer.texture_height = 1200;
        layer.luminance_nits = 100.0f;
        check(compositor.upsert_layer(layer), "valid compositor layer registered");
    }
    check(compositor.registered_layer_count() == 20, "20 layers registered");

    CompositorRequest request{};
    request.dimming_level = 5;
    request.max_hardware_layers = 16;
    request.refresh_hz = 120;
    const CompositorFrame frame = compositor.compose(request);
    check(frame.hardware_layer_count == MAX_LAYERS,
          "16-layer hardware cap enforced");
    check(frame.hardware_layer_count == 16, "hardware layer count is 16");
    check(frame.fallback_layer_count == 4, "overflow layers reported as 3D fallback merges");
    check(frame.stats.fallback_merged_count == 4, "fallback merged stat matches");
    check(frame.stats.rejected_count == 0, "valid layers not rejected");
    check(frame.stats.layer_count == 16, "stats layer count matches hardware cap");
    check(frame.stats.all_additive, "submitted layers remain additive");
    check(
        frame.hardware_layers[0].id == 20 &&
            frame.hardware_layers[0].type == CompositorLayerType::kProjection3D,
        "projection layer sorted first");
    bool depth_sorted = true;
    for (std::size_t i = 1; i + 1 < frame.hardware_layer_count; ++i) {
        if (frame.hardware_layers[i].pose.depth_m <
            frame.hardware_layers[i + 1].pose.depth_m) {
            depth_sorted = false;
        }
    }
    check(depth_sorted, "submitted layers depth-sorted far-to-near");
    check(
        frame.hardware_layers[1].pose.depth_m == 15.0f &&
            frame.hardware_layers[15].pose.depth_m == 1.0f,
        "nearest 16 layers retained by priority/depth eviction");
    check(
        frame.stats.dimming_level == 5 &&
            nearly_equal(frame.stats.luminance_budget_scale, 0.5f),
        "electrochromic dimming level 5 scales luminance budget by 0.5");
    check(
        nearly_equal(frame.stats.luminance_budget_nits, 300.0f) &&
            nearly_equal(frame.stats.requested_luminance_nits, 2000.0f),
        "dimming level sets 300 nit budget against 2000 nit request");
    check(
        nearly_equal(frame.stats.applied_luminance_scale, 0.15f) &&
            nearly_equal(frame.stats.emitted_luminance_nits, 300.0f, 1e-2f),
        "emitted luminance coupled to dimmed budget");
    check(frame.stats.frame_bytes > 0.0 && frame.stats.bandwidth_hz_120_mbps > 0.0,
          "bandwidth telemetry populated");
    check(frame.stats.bandwidth_hz_72_mbps < frame.stats.bandwidth_hz_90_mbps &&
              frame.stats.bandwidth_hz_90_mbps < frame.stats.bandwidth_hz_120_mbps,
          "bandwidth telemetry follows 72/90/120 ladder");

    CompositorRequest clear_request{};
    clear_request.dimming_level = 0;
    const CompositorFrame clear_frame = compositor.compose(clear_request);
    check(
        clear_frame.stats.dimming_level == 0 &&
            nearly_equal(clear_frame.stats.luminance_budget_scale, 1.0f) &&
            nearly_equal(clear_frame.stats.luminance_budget_nits, 600.0f),
        "dimming level 0 keeps full 600 nit luminance budget");
}

void test_staging_ring() {
    using namespace bloodxr::vulkan;
    check(align_up(1, 64) == 64, "alignment to 64 rounds 1 up to 64");
    check(align_up(64, 64) == 64, "already aligned 64 is unchanged");
    check(align_up(65, 256) == 256, "alignment to 256 rounds 65 up to 256");
    check(align_up(100, 0) == 100 && align_up(100, 1) == 100,
          "alignment 0/1 is a no-op");
    check(align_up(100, 3) == kInvalidOffset, "non-power-of-two alignment rejected");
    check(align_uniform_offset(1) == 256, "default uniform alignment is 256");
    check(align_storage_offset(1) == 64, "default storage alignment is 64");

    StagingRing ring(3 * 4096);
    check(
        ring.total_capacity() == 12288 && ring.per_frame_capacity() == 4096 &&
            ring.default_alignment() == 256,
        "triple-buffered ring geometry initialized");
    check(ring.begin_frame(0), "frame 0 begin succeeds");
    const StagingSlice a = ring.allocate(10);
    const StagingSlice b = ring.allocate(32, 64);
    const StagingSlice c = ring.allocate(16);
    check(
        a.valid && a.offset == 0 && a.size == 10 && a.frame_index == 0,
        "first allocation lands at offset 0");
    check(b.valid && b.offset == 64 && b.size == 32, "64-byte aligned allocation at 64");
    check(c.valid && c.offset == 256 && c.size == 16, "default 256-byte aligned allocation at 256");
    check(ring.cursor(0) == 272, "frame 0 cursor advanced to 272");

    check(ring.begin_frame(1), "frame 1 begin succeeds");
    const StagingSlice d = ring.allocate(7, 64);
    check(d.valid && d.offset == 0 && d.frame_index == 1, "frame 1 starts at offset 0");
    check(ring.begin_frame(2), "frame 2 begin succeeds");
    const StagingSlice e = ring.allocate(100);
    check(e.valid && e.offset == 0 && e.frame_index == 2, "frame 2 starts at offset 0");
    check(
        ring.cursor(0) == 272 && ring.cursor(1) == 7 && ring.cursor(2) == 100,
        "three in-flight frame cursors are independent");

    check(ring.begin_frame(0), "re-begin frame 0 succeeds");
    check(
        ring.cursor(0) == 0 && ring.cursor(1) == 7 && ring.cursor(2) == 100,
        "begin_frame resets only its frame cursor in O(1)");
    const StagingSlice fresh = ring.allocate(16);
    check(fresh.valid && fresh.offset == 0, "reset frame reuses space from offset 0");
    check(!ring.begin_frame(3), "out-of-range frame index rejected");

    const std::size_t rejected_before = ring.total_rejected();
    const StagingSlice overflow = ring.allocate(ring.per_frame_capacity() + 1, 64);
    check(
        !overflow.valid && ring.total_rejected() == rejected_before + 1 &&
            ring.frame_rejected(0) == 1,
        "overflow allocation rejected and counted");
    const StagingSlice bad_alignment = ring.allocate(16, 48);
    check(!bad_alignment.valid && ring.total_rejected() == rejected_before + 2,
          "non-power-of-two allocation alignment rejected");
    const StagingSlice bad_frame = ring.allocate_for_frame(16, 64, 5);
    check(!bad_frame.valid, "allocation for out-of-range frame rejected");
    check(nearly_equal_double(ring.overall_utilization(), 272.0 / 4096.0),
          "overall utilization reflects peak watermark");

    const std::uint32_t allocations_before_reset =
        static_cast<std::uint32_t>(ring.total_allocations());
    check(allocations_before_reset >= 5, "allocations counted before reset");
    ring.reset();
    check(
        ring.cursor(0) == 0 && ring.cursor(1) == 0 && ring.cursor(2) == 0 &&
            ring.total_allocations() == 0 && ring.total_rejected() == 0 &&
            ring.peak_watermark() == 0 && ring.frames_begun() == 0,
        "reset clears all three frame cursors and telemetry");
    check(ring.begin_frame(2), "frame 2 reusable after reset");
    const StagingSlice recycled = ring.allocate(32, 64);
    check(recycled.valid && recycled.offset == 0 && recycled.frame_index == 2,
          "post-reset allocation starts cleanly at offset 0");
}

}  // namespace

int main() {
    test_instance_culler();
    test_mesh_batcher();
    test_lod_selector();
    test_abi_validator();
    test_multilayer_compositor();
    test_staging_ring();
    if (g_failures != 0) {
        std::printf("CPP20_AUDIT_FAILURES=%d\n", g_failures);
        return 1;
    }
    std::printf("ALL_6_CPP20_HEADERS_PASS\n");
    return 0;
}
`;

test(
  'live g++ C++20 compile & run: all 6 headers together with behavioral assertions',
  { skip: hasGxx ? false : 'g++ not available on PATH' },
  () => {
    const workDir = mkdtempSync(path.join(tmpdir(), 'blood-aura-cpp-audit-'));
    try {
      const sourcePath = path.join(workDir, 'cpp_headers_audit.cpp');
      const binaryPath = path.join(workDir, 'cpp_headers_audit');
      writeFileSync(sourcePath, CPP_AUDIT_SOURCE, 'utf8');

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
      assert.equal(
        run.stdout.trim(),
        'ALL_6_CPP20_HEADERS_PASS',
        `unexpected binary stdout: ${JSON.stringify(run.stdout)}`,
      );
    } finally {
      rmSync(workDir, { recursive: true, force: true });
    }
  },
);
