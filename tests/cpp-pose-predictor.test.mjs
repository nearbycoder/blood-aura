import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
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

const HARNESS_SOURCE = String.raw`#include "perf/xr_pose_predictor.hpp"

#include <cmath>
#include <cstddef>
#include <cstdio>
#include <limits>

namespace {

int g_failures = 0;

void check(bool condition, const char* message) {
    if (!condition) {
        std::printf("FAIL: %s\n", message);
        ++g_failures;
    }
}

bool near(float a, float b, float tolerance) {
    return std::fabs(a - b) <= tolerance;
}

bool near_vec(const bloodxr::perf::Vec3& a, const bloodxr::perf::Vec3& b, float tolerance) {
    return near(a.x, b.x, tolerance) && near(a.y, b.y, tolerance) && near(a.z, b.z, tolerance);
}

float quat_norm(const bloodxr::perf::Quat& q) {
    return std::sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w);
}

float wrap_angle(float angle) {
    while (angle > 3.14159265358979323846f) {
        angle -= 6.28318530717958647692f;
    }
    while (angle < -3.14159265358979323846f) {
        angle += 6.28318530717958647692f;
    }
    return angle;
}

// Extracts yaw from an xyzw quaternion (assuming pure-yaw / small roll-pitch).
float yaw_of(const bloodxr::perf::Quat& q) {
    return std::atan2(2.0f * (q.w * q.y + q.x * q.z),
                      1.0f - 2.0f * (q.y * q.y + q.x * q.x));
}

bloodxr::perf::Quat make_yaw_quat(float yaw) {
    return bloodxr::perf::Quat{0.0f, std::sin(yaw * 0.5f), 0.0f, std::cos(yaw * 0.5f)};
}

void test_quat_math() {
    using namespace bloodxr::perf;
    const Quat identity{};
    check(near(quat_norm(identity), 1.0f, 1e-6f), "identity quaternion is unit length");
    check(near_vec(Vec3{3.0f, 4.0f, 0.0f}, vec3_scale(vec3_normalized(Vec3{3.0f, 4.0f, 0.0f}), 5.0f), 1e-5f),
          "vec3_normalized preserves direction");

    const Quat yaw90 = make_yaw_quat(1.57079633f);
    const Vec3 cross_z = vec3_cross(Vec3{1.0f, 0.0f, 0.0f}, Vec3{0.0f, 1.0f, 0.0f});
    check(near_vec(cross_z, Vec3{0.0f, 0.0f, 1.0f}, 1e-6f), "vec3_cross follows right-hand rule");
    const Quat rotated = quat_multiply(yaw90, quat_multiply(quat_conjugate(yaw90), yaw90));
    check(near(quat_norm(rotated), 1.0f, 1e-5f), "quat_multiply preserves unit length");
    check(quat_angular_distance(rotated, yaw90) < 1e-4f, "q * conj(q) * q == q");

    const Quat slerp_half = quat_slerp(identity, yaw90, 0.5f);
    check(quat_angular_distance(slerp_half, make_yaw_quat(0.78539816f)) < 1e-4f,
          "slerp midpoint matches half-angle yaw");
    check(near(quat_norm(slerp_half), 1.0f, 1e-5f), "slerp output stays unit length");

    // Shortest arc: identity -> 350 deg yaw must pass through +5 deg, not -175 deg.
    const Quat yaw350 = make_yaw_quat(6.10865238f);  // -10 deg mod 2pi
    const Quat short_half = quat_slerp(identity, yaw350, 0.5f);
    const float short_angle = quat_angular_distance(short_half, identity);
    check(short_angle < 0.1f, "slerp takes shortest arc across hemisphere boundary");
    check(near(short_half.y, std::sin(-0.0872665f * 0.5f), 1e-4f),
          "shortest-arc slerp midpoint lies on the -5 degree bisector");

    // Exponential map integration: 1 rad/s yaw for 1 s == 1 rad yaw.
    const Quat integrated = integrate_angular_velocity(identity, Vec3{0.0f, 1.0f, 0.0f}, 1.0f);
    check(quat_angular_distance(integrated, make_yaw_quat(1.0f)) < 1e-4f,
          "exponential map integrates world yaw velocity exactly");
    const Vec3 recovered = angular_velocity_from_quats(identity, integrated, 1.0f);
    check(near_vec(recovered, Vec3{0.0f, 1.0f, 0.0f}, 1e-4f),
          "angular_velocity_from_quats inverts the exponential map");

    const Quat bad = quat_normalize(Quat{0.0f, 0.0f, 0.0f, 0.0f});
    check(bad.w == 1.0f && bad.x == 0.0f && bad.y == 0.0f && bad.z == 0.0f,
          "normalize falls back to identity for zero quaternion");
}

void test_one_euro_jitter_vs_sweep() {
    using namespace bloodxr::perf;
    OneEuroPoseFilterConfig config{};
    OneEuroPoseFilter filter;
    const float dt = 1.0f / 120.0f;

    // Deterministic pseudo-noise, +/- 0.4 mm and +/- 0.0015 rad around rest.
    std::uint32_t state = 0x12345678u;
    auto next_unit = [&state]() noexcept -> float {
        state = state * 1664525u + 1013904223u;
        return (static_cast<float>((state >> 8) & 0xFFFFu) / 32767.5f) - 1.0f;
    };

    float raw_sq_sum = 0.0f;
    float filtered_sq_sum = 0.0f;
    std::size_t samples = 0;
    Vec3 last_filtered{};
    Quat last_filtered_q{};
    for (int i = 0; i < 600; ++i) {
        const Vec3 noisy{
            next_unit() * 0.0004f,
            next_unit() * 0.0004f,
            next_unit() * 0.0004f,
        };
        const Quat noisy_q = make_yaw_quat(next_unit() * 0.0015f);
        const Pose6Dof out = filter.filter(noisy, noisy_q, dt, config);
        last_filtered = out.position;
        last_filtered_q = out.orientation;
        if (i >= 200) {
            raw_sq_sum += vec3_dot(noisy, noisy);
            filtered_sq_sum += vec3_dot(out.position, out.position);
            ++samples;
        }
    }
    const float raw_rms = std::sqrt(raw_sq_sum / static_cast<float>(samples));
    const float filtered_rms = std::sqrt(filtered_sq_sum / static_cast<float>(samples));
    check(raw_rms > 0.0001f && filtered_rms < raw_rms * 0.35f,
          "1-Euro strongly attenuates stationary position micro-jitter");
    check(std::fabs(yaw_of(last_filtered_q)) < 0.001f,
          "1-Euro keeps attenuated orientation near rest");
    (void)last_filtered;

    // Direct 1D filter jitter test as well.
    OneEuroFilter1D scalar;
    OneEuroFilterConfig scalar_config{1.0f, 100.0f, 1.0f};
    float scalar_raw_sq = 0.0f;
    float scalar_filt_sq = 0.0f;
    for (int i = 0; i < 600; ++i) {
        const float raw = next_unit() * 0.0004f;
        const float filtered = scalar.filter(raw, dt, scalar_config);
        if (i >= 200) {
            scalar_raw_sq += raw * raw;
            scalar_filt_sq += filtered * filtered;
        }
    }
    check(std::sqrt(scalar_filt_sq) < std::sqrt(scalar_raw_sq) * 0.35f,
          "OneEuroFilter1D attenuates stationary noise");

    // Responsiveness: rapid 2 m/s linear and 2 rad/s yaw sweep.
    OneEuroPoseFilter sweep_filter;
    const float sweep_speed = 2.0f;
    const float sweep_yaw_rate = 2.0f;
    float last_true_x = 0.0f;
    float last_true_yaw = 0.0f;
    Pose6Dof sweep_out{};
    for (int i = 0; i < 480; ++i) {
        const float t = static_cast<float>(i) * dt;
        const float true_x = sweep_speed * t;
        const float true_yaw = sweep_yaw_rate * t;
        const Pose6Dof out = sweep_filter.filter(
            Vec3{true_x, 0.0f, 0.0f}, make_yaw_quat(true_yaw), dt, config);
        last_true_x = true_x;
        last_true_yaw = true_yaw;
        sweep_out = out;
    }
    const float position_lag = std::fabs(last_true_x - sweep_out.position.x);
    const float yaw_lag = std::fabs(wrap_angle(last_true_yaw - yaw_of(sweep_out.orientation)));
    check(position_lag < 0.01f, "1-Euro tracks rapid 2 m/s sweep within 10 mm");
    check(yaw_lag < 0.03f, "1-Euro tracks rapid 2 rad/s yaw within 0.03 rad");
    check(quat_norm(sweep_out.orientation) > 0.9999f,
          "sweep-filtered orientation stays unit length");
}

void test_constant_velocity_prediction() {
    using namespace bloodxr::perf;
    const float dt = 1.0f / 120.0f;
    const float lead = 1.0f / 120.0f;  // 8.33 ms at 120 Hz
    const Vec3 velocity{1.5f, 0.25f, -0.75f};
    const float yaw_rate = 1.5f;

    SixDofPosePredictor predictor;
    bool all_accepted = true;
    for (int i = 0; i < 240; ++i) {
        const float t = static_cast<float>(i) * dt;
        const Vec3 pos = vec3_scale(velocity, t);
        const Quat q = make_yaw_quat(yaw_rate * t);
        all_accepted = predictor.ingest(t, pos, q) && all_accepted;
    }
    check(all_accepted, "all finite CSV samples accepted");
    check(predictor.sample_count() == 240, "sample count tracks accepted samples");
    check(near_vec(predictor.linear_velocity(), velocity, 0.05f),
          "linear velocity estimate matches constant velocity");
    check(near_vec(predictor.angular_velocity(), Vec3{0.0f, yaw_rate, 0.0f}, 0.05f),
          "angular velocity estimate matches constant yaw rate");

    const PosePrediction prediction = predictor.predict(lead);
    check(prediction.valid, "prediction is valid after ingestion");
    check(near(prediction.applied_lead_time_sec, lead, 1e-7f),
          "lead time within range is preserved");
    const float t_end = 239.0f * dt;
    const Vec3 expected_pos = vec3_scale(velocity, t_end + lead);
    const Quat expected_q = make_yaw_quat(yaw_rate * (t_end + lead));
    check(near_vec(prediction.position, expected_pos, 0.002f),
          "constant-velocity linear prediction accurate at 8.33 ms");
    check(quat_angular_distance(prediction.orientation, expected_q) < 0.01f,
          "constant yaw-rate prediction accurate at 8.33 ms");
    check(near(quat_norm(prediction.orientation), 1.0f, 1e-5f),
          "predicted quaternion is unit length");

    // Optional IMU angular velocity overrides quaternion-derived yaw rate.
    SixDofPosePredictor imu_predictor;
    for (int i = 0; i < 60; ++i) {
        const float t = static_cast<float>(i) * dt;
        imu_predictor.ingest(
            t,
            Vec3{velocity.x * t, 0.0f, 0.0f},
            make_yaw_quat(yaw_rate * t),
            Vec3{0.0f, yaw_rate, 0.0f});
    }
    check(near_vec(imu_predictor.angular_velocity(), Vec3{0.0f, yaw_rate, 0.0f}, 1e-5f),
          "IMU angular velocity is used verbatim when supplied");
    const PosePrediction imu_prediction = imu_predictor.predict(lead);
    check(quat_angular_distance(
              imu_prediction.orientation,
              make_yaw_quat(yaw_rate * (59.0f * dt + lead))) < 0.01f,
          "IMU-assisted yaw prediction accurate at 8.33 ms");

    // predict() overload with fresh IMU reading.
    const Vec3 fresh_imu{0.0f, 2.0f, 0.0f};
    const PosePrediction fresh = predictor.predict(lead, fresh_imu);
    check(near_vec(fresh.angular_velocity_rad_s, fresh_imu, 1e-6f),
          "predict() accepts fresh IMU angular velocity");
    check(near(quat_norm(fresh.orientation), 1.0f, 1e-5f),
          "fresh-IMU prediction keeps unit quaternion");
}

void test_lead_clamping_and_invariance() {
    using namespace bloodxr::perf;
    const float dt = 1.0f / 120.0f;
    const Vec3 velocity{1.0f, 0.0f, 0.0f};
    SixDofPosePredictor predictor;
    for (int i = 0; i < 30; ++i) {
        const float t = static_cast<float>(i) * dt;
        predictor.ingest(t, Vec3{velocity.x * t, 0.0f, 0.0f}, make_yaw_quat(1.0f * t));
    }
    const Vec3 filtered_pos = predictor.filtered_position();
    const Quat filtered_q = predictor.filtered_orientation();

    const PosePrediction negative = predictor.predict(-0.5f);
    check(negative.valid && negative.applied_lead_time_sec == 0.0f,
          "negative lead clamps to 0");
    check(near_vec(negative.position, filtered_pos, 1e-6f) &&
              quat_angular_distance(negative.orientation, filtered_q) < 1e-5f,
          "zero-lead prediction equals filtered pose");

    const PosePrediction large = predictor.predict(10.0f);
    check(large.valid && near(large.applied_lead_time_sec, 0.050f, 1e-7f),
          "large lead clamps to 50 ms");
    check(near(large.position.x, filtered_pos.x + velocity.x * 0.050f, 0.01f),
          "clamped prediction advances by exactly 50 ms of velocity");

    const float nan = std::numeric_limits<float>::quiet_NaN();
    const float inf = std::numeric_limits<float>::infinity();
    const PosePrediction nan_pred = predictor.predict(nan);
    const PosePrediction inf_pred = predictor.predict(inf);
    check(nan_pred.valid && nan_pred.applied_lead_time_sec == 0.0f,
          "NaN lead clamps to 0");
    check(inf_pred.valid && inf_pred.applied_lead_time_sec == 0.0f,
          "positive Inf lead clamps to 0 and stays finite");
    check(vec3_is_finite(nan_pred.position) && quat_is_finite(nan_pred.orientation) &&
              quat_is_finite(inf_pred.orientation),
          "non-finite lead produces finite prediction");

    // Unit-quaternion invariant across extreme angular velocities and leads.
    for (int i = 0; i < 64; ++i) {
        const float omega = -12.0f + static_cast<float>(i) * 0.4f;
        const Quat q = integrate_angular_velocity(
            make_yaw_quat(static_cast<float>(i) * 0.7f),
            Vec3{0.3f * omega, omega, -0.2f * omega},
            0.050f);
        check(near(quat_norm(q), 1.0f, 1e-5f),
              "exponential-map integration preserves unit quaternion");
    }
    for (int i = 0; i < 64; ++i) {
        const float t = static_cast<float>(i) * 0.0137f;
        const Quat q = quat_slerp(
            make_yaw_quat(t), make_yaw_quat(t + 2.7f), static_cast<float>(i) / 63.0f);
        check(near(quat_norm(q), 1.0f, 1e-5f), "slerp preserves unit quaternion");
    }
}

void test_nan_inf_immunity() {
    using namespace bloodxr::perf;
    const float dt = 1.0f / 120.0f;
    const float nan = std::numeric_limits<float>::quiet_NaN();
    const float inf = std::numeric_limits<float>::infinity();

    SixDofPosePredictor fresh;
    const PosePrediction empty = fresh.predict(0.01f);
    check(!empty.valid && vec3_is_finite(empty.position) && quat_is_finite(empty.orientation),
          "uninitialized predictor returns invalid finite prediction");

    SixDofPosePredictor predictor;
    check(!predictor.ingest(0.0f, Vec3{nan, 0.0f, 0.0f}, Quat{}),
          "NaN position rejected");
    check(!predictor.ingest(0.0f, Vec3{0.0f, inf, 0.0f}, Quat{}),
          "Inf position rejected");
    check(!predictor.ingest(0.0f, Vec3{}, Quat{0.0f, nan, 0.0f, 1.0f}),
          "NaN orientation rejected");
    check(!predictor.ingest(0.0f, Vec3{}, Quat{0.0f, 0.0f, inf, 1.0f}),
          "Inf orientation rejected");
    check(!predictor.ingest(nan, Vec3{}, Quat{}), "NaN timestamp rejected");
    check(!predictor.ingest(0.0f, Vec3{}, Quat{}, Vec3{0.0f, nan, 0.0f}),
          "NaN IMU angular velocity rejected");
    check(!predictor.has_pose() && predictor.sample_count() == 0,
          "rejected samples do not mutate fresh predictor");

    for (int i = 0; i < 20; ++i) {
        const float t = static_cast<float>(i) * dt;
        predictor.ingest(t, Vec3{0.5f * t, 0.0f, 0.0f}, make_yaw_quat(0.8f * t));
    }
    const Vec3 saved_pos = predictor.filtered_position();
    const Quat saved_q = predictor.filtered_orientation();
    const Vec3 saved_vel = predictor.linear_velocity();
    const float saved_t = predictor.last_timestamp_sec();
    const std::size_t saved_count = predictor.sample_count();
    const PosePrediction before = predictor.predict(0.00833f);

    check(!predictor.ingest(0.2f, Vec3{nan, nan, nan}, make_yaw_quat(0.1f)),
          "NaN pose rejected after valid history");
    check(!predictor.ingest(0.2f, Vec3{1.0f, 0.0f, 0.0f}, Quat{nan, 0.0f, 0.0f, 0.0f}),
          "NaN quaternion rejected after valid history");
    check(!predictor.ingest(0.2f, Vec3{1.0f, 0.0f, 0.0f}, Quat{},
                            Vec3{inf, 0.0f, 0.0f}),
          "Inf IMU sample rejected after valid history");
    check(!predictor.ingest(0.2f, Vec3{inf, 0.0f, 0.0f}, Quat{}),
          "Inf position rejected after valid history");
    check(!predictor.ingest(saved_t - 0.01f, Vec3{1.0f, 0.0f, 0.0f}, Quat{}),
          "out-of-order timestamp rejected");
    check(!predictor.ingest(saved_t, Vec3{1.0f, 0.0f, 0.0f}, Quat{}),
          "duplicate timestamp rejected");

    check(predictor.filtered_position() == saved_pos && predictor.filtered_orientation() == saved_q &&
              predictor.linear_velocity() == saved_vel &&
              predictor.last_timestamp_sec() == saved_t &&
              predictor.sample_count() == saved_count,
          "rejected samples leave prior predictor state untouched");
    const PosePrediction after = predictor.predict(0.00833f);
    check(after.valid && after.position == before.position &&
              after.orientation == before.orientation,
          "prediction stable across rejected samples");
    check(vec3_is_finite(after.position) && quat_is_finite(after.orientation),
          "post-rejection prediction remains finite");

    // Filter functions also reject non-finite scalars without poisoning state.
    OneEuroFilter1D scalar;
    const float s0 = scalar.filter(2.0f, dt, OneEuroFilterConfig{1.0f, 10.0f, 1.0f});
    const float s1 = scalar.filter(nan, dt, OneEuroFilterConfig{1.0f, 10.0f, 1.0f});
    const float s2 = scalar.filter(inf, dt, OneEuroFilterConfig{1.0f, 10.0f, 1.0f});
    check(near(s0, 2.0f, 1e-6f) && near(s1, s0, 1e-6f) && near(s2, s0, 1e-6f),
          "OneEuroFilter1D rejects NaN/Inf and preserves prior value");

    // Valid pose recovers after rejected samples.
    const std::size_t before_count = predictor.sample_count();
    check(predictor.ingest(saved_t + dt, Vec3{1.0f, 0.0f, 0.0f}, Quat{}),
          "valid sample accepted after rejections");
    check(predictor.sample_count() == before_count + 1 && predictor.has_pose(),
          "predictor recovers after non-finite samples");
    const PosePrediction recovered = predictor.predict(0.01f);
    check(recovered.valid && vec3_is_finite(recovered.position) &&
              quat_is_finite(recovered.orientation) &&
              near(quat_norm(recovered.orientation), 1.0f, 1e-5f),
          "recovered prediction is valid, finite and unit-length");
}

}  // namespace

int main() {
    test_quat_math();
    test_one_euro_jitter_vs_sweep();
    test_constant_velocity_prediction();
    test_lead_clamping_and_invariance();
    test_nan_inf_immunity();
    if (g_failures != 0) {
        std::printf("CPP_POSE_PREDICTOR_FAILURES=%d\n", g_failures);
        return 1;
    }
    std::printf("ALL_POSE_PREDICTOR_TESTS_PASS\n");
    return 0;
}
`;

const gxxProbe = spawnSync('g++', ['--version'], { encoding: 'utf8' });
const hasGxx = gxxProbe.status === 0;

test(
  'C++20 xr_pose_predictor.hpp compiles with -O2 -Werror and passes behavioral harness',
  { skip: hasGxx ? false : 'g++ not available on PATH' },
  () => {
    const workDir = mkdtempSync(path.join(tmpdir(), 'blood-aura-pose-predictor-'));
    try {
      const sourcePath = path.join(workDir, 'pose_predictor_harness.cpp');
      const binaryPath = path.join(workDir, 'pose_predictor_harness');
      writeFileSync(sourcePath, HARNESS_SOURCE, 'utf8');

      const compile = spawnSync(
        'g++',
        [
          '-std=c++20',
          '-O2',
          '-Wall',
          '-Wextra',
          '-Werror',
          '-Wpedantic',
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

      const run = spawnSync(binaryPath, [], { encoding: 'utf8', timeout: 30000 });
      assert.equal(run.error, undefined, `binary spawn failed: ${run.error?.message ?? ''}`);
      assert.equal(
        run.status,
        0,
        `compiled harness failed (status ${run.status}):\n${run.stdout}\n${run.stderr}`,
      );
      assert.equal(
        run.stdout.trim(),
        'ALL_POSE_PREDICTOR_TESTS_PASS',
        `unexpected harness stdout: ${JSON.stringify(run.stdout)}`,
      );
    } finally {
      rmSync(workDir, { recursive: true, force: true });
    }
  },
);
