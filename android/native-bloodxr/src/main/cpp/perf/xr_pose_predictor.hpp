// Header-only C++20 6DoF head-pose prediction for XREAL Aura
// (120 Hz display, X1S ~3 ms motion-to-photon budget).
//
// Pipeline:
//   1. Plain Vec3 / Quat math: normalization, Hamilton product, shortest-arc
//      SLERP, and exact exponential-map integration of an angular velocity.
//   2. OneEuroFilter1D / OneEuroPoseFilter: adaptive low-pass filtering that
//      strongly attenuates micro-jitter at rest while opening its cutoff for
//      crisp, high-velocity head turns.
//   3. SixDofPosePredictor: ingests timestamped 6DoF poses with optional IMU
//      angular velocity, estimates linear/angular velocity, and extrapolates
//      forward by lead_time_sec clamped to [0, 0.050] s.
//
// All hot-path functions are noexcept and allocation-free so they can run
// every frame inside the 120 Hz compositor loop.
#ifndef XR_POSE_PREDICTOR_HPP
#define XR_POSE_PREDICTOR_HPP

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace bloodxr::perf {

// ---------------------------------------------------------------------------
// XREAL Aura display / tuning constants
// ---------------------------------------------------------------------------
inline constexpr float kAuraPoseRefreshHz = 120.0f;
inline constexpr float kAuraPoseFramePeriodSec = 1.0f / kAuraPoseRefreshHz;
inline constexpr float kAuraX1sMotionToPhotonSec = 0.003f;
inline constexpr float kAuraPoseMinLeadTimeSec = 0.0f;
inline constexpr float kAuraPoseMaxLeadTimeSec = 0.050f;
inline constexpr float kAuraPoseMaxSampleGapSec = 0.25f;
inline constexpr float kTwoPi = 6.283185307179586f;
inline constexpr float kQuatEpsilon = 1e-6f;

// ---------------------------------------------------------------------------
// Plain math types
// ---------------------------------------------------------------------------
struct Vec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;

    constexpr bool operator==(const Vec3&) const noexcept = default;
};

struct Quat {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float w = 1.0f;

    constexpr bool operator==(const Quat&) const noexcept = default;
};

inline constexpr bool vec3_is_finite(const Vec3& v) noexcept {
    return std::isfinite(v.x) && std::isfinite(v.y) && std::isfinite(v.z);
}

inline constexpr bool quat_is_finite(const Quat& q) noexcept {
    return std::isfinite(q.x) && std::isfinite(q.y) &&
           std::isfinite(q.z) && std::isfinite(q.w);
}

inline constexpr Vec3 vec3_add(const Vec3& a, const Vec3& b) noexcept {
    return Vec3{a.x + b.x, a.y + b.y, a.z + b.z};
}

inline constexpr Vec3 vec3_sub(const Vec3& a, const Vec3& b) noexcept {
    return Vec3{a.x - b.x, a.y - b.y, a.z - b.z};
}

inline constexpr Vec3 vec3_scale(const Vec3& v, float s) noexcept {
    return Vec3{v.x * s, v.y * s, v.z * s};
}

inline constexpr float vec3_dot(const Vec3& a, const Vec3& b) noexcept {
    return a.x * b.x + a.y * b.y + a.z * b.z;
}

inline constexpr Vec3 vec3_cross(const Vec3& a, const Vec3& b) noexcept {
    return Vec3{
        a.y * b.z - a.z * b.y,
        a.z * b.x - a.x * b.z,
        a.x * b.y - a.y * b.x,
    };
}

inline float vec3_length(const Vec3& v) noexcept {
    const float len_sq = vec3_dot(v, v);
    if (!std::isfinite(len_sq) || len_sq <= 0.0f) {
        return 0.0f;
    }
    return std::sqrt(len_sq);
}

// Returns the zero vector for degenerate or non-finite input.
inline Vec3 vec3_normalized(const Vec3& v) noexcept {
    if (!vec3_is_finite(v)) {
        return Vec3{};
    }
    const float len = vec3_length(v);
    if (!(len > 1e-12f) || !std::isfinite(len)) {
        return Vec3{};
    }
    const float inv = 1.0f / len;
    return Vec3{v.x * inv, v.y * inv, v.z * inv};
}

inline Vec3 vec3_lerp(const Vec3& a, const Vec3& b, float t) noexcept {
    return Vec3{
        a.x + (b.x - a.x) * t,
        a.y + (b.y - a.y) * t,
        a.z + (b.z - a.z) * t,
    };
}

// ---------------------------------------------------------------------------
// Quaternion helpers (xyzw layout)
// ---------------------------------------------------------------------------

// Returns the identity quaternion for non-finite or degenerate input.
inline Quat quat_normalize(const Quat& q) noexcept {
    if (!quat_is_finite(q)) {
        return Quat{};
    }
    const float len_sq = q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w;
    if (!(len_sq > kQuatEpsilon * kQuatEpsilon) || !std::isfinite(len_sq)) {
        return Quat{};
    }
    const float inv = 1.0f / std::sqrt(len_sq);
    return Quat{q.x * inv, q.y * inv, q.z * inv, q.w * inv};
}

inline constexpr Quat quat_conjugate(const Quat& q) noexcept {
    return Quat{-q.x, -q.y, -q.z, q.w};
}

inline constexpr float quat_dot(const Quat& a, const Quat& b) noexcept {
    return a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w;
}

// Hamilton product a * b (rotate by b, then by a).
inline constexpr Quat quat_multiply(const Quat& a, const Quat& b) noexcept {
    return Quat{
        a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
        a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
        a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
        a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
    };
}

// Geodesic angle between two orientations in radians, in [0, pi].
inline float quat_angular_distance(const Quat& a, const Quat& b) noexcept {
    const Quat qa = quat_normalize(a);
    const Quat qb = quat_normalize(b);
    const float dot = std::fabs(quat_dot(qa, qb));
    const float clamped = dot > 1.0f ? 1.0f : dot;
    return 2.0f * std::acos(clamped);
}

// Shortest-arc spherical linear interpolation between a and b.
inline Quat quat_slerp(const Quat& a, const Quat& b, float t) noexcept {
    const Quat qa = quat_normalize(a);
    Quat qb = quat_normalize(b);
    if (!std::isfinite(t)) {
        return qa;
    }
    const float clamped_t = t < 0.0f ? 0.0f : (t > 1.0f ? 1.0f : t);

    float dot = quat_dot(qa, qb);
    if (dot < 0.0f) {
        // Same rotation, opposite hemisphere: take the short path.
        qb = Quat{-qb.x, -qb.y, -qb.z, -qb.w};
        dot = -dot;
    }
    if (dot > 1.0f) {
        dot = 1.0f;
    }

    if (dot > 0.9995f) {
        // Nearly identical: linear blend followed by renormalization.
        const Quat blend{
            qa.x + (qb.x - qa.x) * clamped_t,
            qa.y + (qb.y - qa.y) * clamped_t,
            qa.z + (qb.z - qa.z) * clamped_t,
            qa.w + (qb.w - qa.w) * clamped_t,
        };
        return quat_normalize(blend);
    }

    const float theta = std::acos(dot);
    const float sin_theta = std::sin(theta);
    if (!(std::fabs(sin_theta) > 1e-8f) || !std::isfinite(sin_theta)) {
        return qa;
    }
    const float weight_b = std::sin(clamped_t * theta) / sin_theta;
    const float weight_a = std::sin((1.0f - clamped_t) * theta) / sin_theta;
    return quat_normalize(Quat{
        qa.x * weight_a + qb.x * weight_b,
        qa.y * weight_a + qb.y * weight_b,
        qa.z * weight_a + qb.z * weight_b,
        qa.w * weight_a + qb.w * weight_b,
    });
}

// Axis-angle rotation; axis is normalized internally.
inline Quat quat_from_axis_angle(const Vec3& axis, float angle_rad) noexcept {
    if (!vec3_is_finite(axis) || !std::isfinite(angle_rad)) {
        return Quat{};
    }
    const float len = vec3_length(axis);
    if (!(len > 1e-12f) || !std::isfinite(len)) {
        return Quat{};
    }
    const float half = angle_rad * 0.5f;
    const float s = std::sin(half) / len;
    return quat_normalize(Quat{axis.x * s, axis.y * s, axis.z * s, std::cos(half)});
}

// Exponential map: rotation vector omega * dt -> unit quaternion.
// omega is in radians per second (world frame), dt in seconds.
inline Quat quat_exp_angular_velocity(const Vec3& omega, float dt) noexcept {
    if (!vec3_is_finite(omega) || !std::isfinite(dt)) {
        return Quat{};
    }
    const float speed = vec3_length(omega);
    if (!(speed > 1e-12f) || !std::isfinite(speed)) {
        return Quat{};
    }
    const float angle = speed * dt;
    if (!std::isfinite(angle)) {
        return Quat{};
    }
    const float half = angle * 0.5f;
    const float s = std::sin(half) / speed;
    return quat_normalize(Quat{
        omega.x * s,
        omega.y * s,
        omega.z * s,
        std::cos(half),
    });
}

// Integrates world-frame angular velocity forward by dt from orientation q.
inline Quat integrate_angular_velocity(const Quat& q, const Vec3& omega, float dt) noexcept {
    const Quat base = quat_normalize(q);
    if (!vec3_is_finite(omega) || !std::isfinite(dt) || dt == 0.0f) {
        return base;
    }
    const Quat delta = quat_exp_angular_velocity(omega, dt);
    return quat_normalize(quat_multiply(delta, base));
}

// Extracts the world-frame angular velocity (rad/s) from two orientations.
inline Vec3 angular_velocity_from_quats(const Quat& previous, const Quat& current, float dt) noexcept {
    if (!std::isfinite(dt) || !(dt > 1e-8f)) {
        return Vec3{};
    }
    const Quat q_prev = quat_normalize(previous);
    const Quat q_curr = quat_normalize(current);
    Quat delta = quat_multiply(q_curr, quat_conjugate(q_prev));
    if (delta.w < 0.0f) {
        delta = Quat{-delta.x, -delta.y, -delta.z, -delta.w};
    }
    const Vec3 v{delta.x, delta.y, delta.z};
    const float sin_half = vec3_length(v);
    const float cos_half = delta.w < -1.0f ? -1.0f : (delta.w > 1.0f ? 1.0f : delta.w);
    if (!(sin_half > 1e-8f) || !std::isfinite(sin_half)) {
        return Vec3{};
    }
    const float angle = 2.0f * std::atan2(sin_half, cos_half);
    const float scale = angle / (sin_half * dt);
    return Vec3{v.x * scale, v.y * scale, v.z * scale};
}

// ---------------------------------------------------------------------------
// 1-Euro filter (Casiez et al.) for scalar channels
// ---------------------------------------------------------------------------
struct OneEuroFilterConfig {
    float min_cutoff_hz = 1.0f;
    float beta = 0.0f;
    float d_cutoff_hz = 1.0f;

    constexpr bool operator==(const OneEuroFilterConfig&) const noexcept = default;
};

inline float one_euro_alpha(float cutoff_hz, float dt) noexcept {
    if (!std::isfinite(cutoff_hz) || !(cutoff_hz > 0.0f) ||
        !std::isfinite(dt) || !(dt > 0.0f)) {
        return 1.0f;
    }
    const float tau = 1.0f / (kTwoPi * cutoff_hz);
    const float alpha = dt / (dt + tau);
    if (!std::isfinite(alpha) || alpha <= 0.0f) {
        return 0.0f;
    }
    return alpha > 1.0f ? 1.0f : alpha;
}

class OneEuroFilter1D {
public:
    OneEuroFilter1D() noexcept = default;

    void reset() noexcept {
        x_prev_ = 0.0f;
        dx_prev_ = 0.0f;
        initialized_ = false;
    }

    bool initialized() const noexcept { return initialized_; }
    float value() const noexcept { return x_prev_; }
    float derivative() const noexcept { return dx_prev_; }

    float filter(float x, float dt, const OneEuroFilterConfig& config = {}) noexcept {
        if (!std::isfinite(x)) {
            return initialized_ ? x_prev_ : 0.0f;
        }
        const float min_cutoff =
            (std::isfinite(config.min_cutoff_hz) && config.min_cutoff_hz > 0.0f)
                ? config.min_cutoff_hz
                : 1.0f;
        const float beta =
            (std::isfinite(config.beta) && config.beta >= 0.0f) ? config.beta : 0.0f;
        const float d_cutoff =
            (std::isfinite(config.d_cutoff_hz) && config.d_cutoff_hz > 0.0f)
                ? config.d_cutoff_hz
                : 1.0f;

        if (!initialized_) {
            x_prev_ = x;
            dx_prev_ = 0.0f;
            initialized_ = true;
            return x_prev_;
        }
        if (!std::isfinite(dt) || !(dt > 0.0f)) {
            return x_prev_;
        }

        const float dx = (x - x_prev_) / dt;
        const float a_d = one_euro_alpha(d_cutoff, dt);
        dx_prev_ = dx_prev_ + a_d * (dx - dx_prev_);

        const float cutoff = min_cutoff + beta * std::fabs(dx_prev_);
        const float a = one_euro_alpha(cutoff, dt);
        const float next = x_prev_ + a * (x - x_prev_);
        if (!std::isfinite(next)) {
            return x_prev_;
        }
        x_prev_ = next;
        return x_prev_;
    }

private:
    float x_prev_ = 0.0f;
    float dx_prev_ = 0.0f;
    bool initialized_ = false;
};

// ---------------------------------------------------------------------------
// One-Euro 6DoF pose filter
// ---------------------------------------------------------------------------
struct OneEuroPoseFilterConfig {
    // Position in metres, velocity in m/s. High beta keeps fast head motion
    // crisp while min_cutoff still suppresses sub-millimetre jitter at rest.
    OneEuroFilterConfig position{1.0f, 100.0f, 1.0f};
    // Orientation components in quaternion units, rate scaled by rad/s.
    OneEuroFilterConfig orientation{1.5f, 50.0f, 1.0f};

    constexpr bool operator==(const OneEuroPoseFilterConfig&) const noexcept = default;
};

struct Pose6Dof {
    Vec3 position{};
    Quat orientation{};

    constexpr bool operator==(const Pose6Dof&) const noexcept = default;
};

class OneEuroPoseFilter {
public:
    OneEuroPoseFilter() noexcept = default;

    void reset() noexcept {
        px_.reset();
        py_.reset();
        pz_.reset();
        qx_.reset();
        qy_.reset();
        qz_.reset();
        qw_.reset();
        q_ref_ = Quat{};
        position_ = Vec3{};
        orientation_ = Quat{};
        initialized_ = false;
    }

    bool initialized() const noexcept { return initialized_; }
    Pose6Dof value() const noexcept { return Pose6Dof{position_, orientation_}; }

    Pose6Dof filter(
        const Vec3& position,
        const Quat& orientation,
        float dt,
        const OneEuroPoseFilterConfig& config = {}) noexcept {
        if (!vec3_is_finite(position) || !quat_is_finite(orientation)) {
            return Pose6Dof{position_, orientation_};
        }
        if (!std::isfinite(dt) || !(dt > 0.0f)) {
            return Pose6Dof{position_, orientation_};
        }

        Quat q = quat_normalize(orientation);
        if (!initialized_) {
            // Seed every scalar channel directly with the first sample.
            position_.x = px_.filter(position.x, dt, config.position);
            position_.y = py_.filter(position.y, dt, config.position);
            position_.z = pz_.filter(position.z, dt, config.position);
            q_ref_ = q;
            orientation_.x = qx_.filter(q.x, dt, config.orientation);
            orientation_.y = qy_.filter(q.y, dt, config.orientation);
            orientation_.z = qz_.filter(q.z, dt, config.orientation);
            orientation_.w = qw_.filter(q.w, dt, config.orientation);
            orientation_ = q_ref_;
            if (!vec3_is_finite(position_) || !quat_is_finite(orientation_)) {
                reset();
                return Pose6Dof{};
            }
            initialized_ = true;
            return Pose6Dof{position_, orientation_};
        }

        // Keep the quaternion in the same hemisphere as the last aligned one
        // so component-wise smoothing follows the geodesic instead of a
        // spurious sign flip.
        if (quat_dot(q, q_ref_) < 0.0f) {
            q = Quat{-q.x, -q.y, -q.z, -q.w};
        }

        Vec3 next_position{
            px_.filter(position.x, dt, config.position),
            py_.filter(position.y, dt, config.position),
            pz_.filter(position.z, dt, config.position),
        };
        Quat next_orientation{
            qx_.filter(q.x, dt, config.orientation),
            qy_.filter(q.y, dt, config.orientation),
            qz_.filter(q.z, dt, config.orientation),
            qw_.filter(q.w, dt, config.orientation),
        };
        next_orientation = quat_normalize(next_orientation);
        if (!vec3_is_finite(next_position) || !quat_is_finite(next_orientation)) {
            return Pose6Dof{position_, orientation_};
        }
        q_ref_ = q;
        position_ = next_position;
        orientation_ = next_orientation;
        return Pose6Dof{position_, orientation_};
    }

private:
    OneEuroFilter1D px_{};
    OneEuroFilter1D py_{};
    OneEuroFilter1D pz_{};
    OneEuroFilter1D qx_{};
    OneEuroFilter1D qy_{};
    OneEuroFilter1D qz_{};
    OneEuroFilter1D qw_{};
    Quat q_ref_{};
    Vec3 position_{};
    Quat orientation_{};
    bool initialized_ = false;
};

// ---------------------------------------------------------------------------
// 6DoF pose predictor
// ---------------------------------------------------------------------------
struct PoseSample {
    float timestamp_sec = 0.0f;
    Vec3 position{};
    Quat orientation{};
    Vec3 imu_angular_velocity_rad_s{};
    bool has_imu_angular_velocity = false;

    constexpr bool operator==(const PoseSample&) const noexcept = default;
};

struct PosePrediction {
    Vec3 position{};
    Quat orientation{};
    Vec3 linear_velocity_m_s{};
    Vec3 angular_velocity_rad_s{};
    // Lead time actually applied after clamping to [0, 50] ms.
    float applied_lead_time_sec = 0.0f;
    bool valid = false;

    constexpr bool operator==(const PosePrediction&) const noexcept = default;
};

struct SixDofPosePredictorConfig {
    OneEuroPoseFilterConfig filter{};
    bool filter_enabled = true;
    float max_sample_gap_sec = kAuraPoseMaxSampleGapSec;

    constexpr bool operator==(const SixDofPosePredictorConfig&) const noexcept = default;
};

// Clamps a requested prediction lead to [0, 0.050] s; non-finite -> 0.
inline float clamp_pose_lead_time_sec(float lead_time_sec) noexcept {
    if (!std::isfinite(lead_time_sec) || !(lead_time_sec > kAuraPoseMinLeadTimeSec)) {
        return kAuraPoseMinLeadTimeSec;
    }
    if (lead_time_sec > kAuraPoseMaxLeadTimeSec) {
        return kAuraPoseMaxLeadTimeSec;
    }
    return lead_time_sec;
}

class SixDofPosePredictor {
public:
    explicit SixDofPosePredictor(
        const SixDofPosePredictorConfig& config = SixDofPosePredictorConfig{}) noexcept
        : config_(config) {}

    void reset() noexcept {
        pose_filter_.reset();
        position_ = Vec3{};
        orientation_ = Quat{};
        linear_velocity_ = Vec3{};
        angular_velocity_ = Vec3{};
        last_timestamp_sec_ = 0.0f;
        sample_count_ = 0;
        has_pose_ = false;
    }

    const SixDofPosePredictorConfig& config() const noexcept { return config_; }

    bool has_pose() const noexcept { return has_pose_; }
    std::size_t sample_count() const noexcept { return sample_count_; }
    float last_timestamp_sec() const noexcept { return last_timestamp_sec_; }
    Vec3 filtered_position() const noexcept { return position_; }
    Quat filtered_orientation() const noexcept { return orientation_; }
    Vec3 linear_velocity() const noexcept { return linear_velocity_; }
    Vec3 angular_velocity() const noexcept { return angular_velocity_; }

    bool ingest(float timestamp_sec, const Vec3& position, const Quat& orientation) noexcept {
        PoseSample sample{};
        sample.timestamp_sec = timestamp_sec;
        sample.position = position;
        sample.orientation = orientation;
        return ingest(sample);
    }

    bool ingest(
        float timestamp_sec,
        const Vec3& position,
        const Quat& orientation,
        const Vec3& imu_angular_velocity_rad_s) noexcept {
        PoseSample sample{};
        sample.timestamp_sec = timestamp_sec;
        sample.position = position;
        sample.orientation = orientation;
        sample.imu_angular_velocity_rad_s = imu_angular_velocity_rad_s;
        sample.has_imu_angular_velocity = true;
        return ingest(sample);
    }

    bool ingest(const PoseSample& sample) noexcept {
        // Reject non-finite inputs outright without mutating any state.
        if (!std::isfinite(sample.timestamp_sec) || !vec3_is_finite(sample.position) ||
            !quat_is_finite(sample.orientation)) {
            return false;
        }
        if (sample.has_imu_angular_velocity &&
            !vec3_is_finite(sample.imu_angular_velocity_rad_s)) {
            return false;
        }

        const Quat incoming_orientation = quat_normalize(sample.orientation);

        if (!has_pose_) {
            initialize_sample(sample, incoming_orientation);
            return true;
        }

        const float dt = sample.timestamp_sec - last_timestamp_sec_;
        if (!std::isfinite(dt) || !(dt > 0.0f)) {
            // Stale or out-of-order sample: ignore without touching state.
            return false;
        }

        float max_gap = config_.max_sample_gap_sec;
        if (!std::isfinite(max_gap) || !(max_gap > 0.0f)) {
            max_gap = kAuraPoseMaxSampleGapSec;
        }
        if (dt > max_gap) {
            // Tracking hiatus: restart filters and drop stale velocity.
            initialize_sample(sample, incoming_orientation);
            return true;
        }

        const Vec3 previous_position = position_;
        const Quat previous_orientation = orientation_;

        Vec3 filtered_position = sample.position;
        Quat filtered_orientation = incoming_orientation;
        if (config_.filter_enabled) {
            const Pose6Dof filtered = pose_filter_.filter(
                sample.position, incoming_orientation, dt, config_.filter);
            filtered_position = filtered.position;
            filtered_orientation = filtered.orientation;
        }
        if (!vec3_is_finite(filtered_position) || !quat_is_finite(filtered_orientation)) {
            return false;
        }

        const float inv_dt = 1.0f / dt;
        linear_velocity_ = vec3_scale(vec3_sub(filtered_position, previous_position), inv_dt);
        if (!vec3_is_finite(linear_velocity_)) {
            linear_velocity_ = Vec3{};
        }

        Vec3 angular_velocity{};
        if (sample.has_imu_angular_velocity) {
            angular_velocity = sample.imu_angular_velocity_rad_s;
        } else {
            angular_velocity = angular_velocity_from_quats(
                previous_orientation, filtered_orientation, dt);
        }
        if (!vec3_is_finite(angular_velocity)) {
            angular_velocity = Vec3{};
        }
        angular_velocity_ = angular_velocity;

        position_ = filtered_position;
        orientation_ = filtered_orientation;
        last_timestamp_sec_ = sample.timestamp_sec;
        ++sample_count_;
        return true;
    }

    // Predicts forward from the last ingested pose. lead_time_sec is clamped
    // to [0, 0.050] s; non-finite values behave as 0 s.
    PosePrediction predict(float lead_time_sec) const noexcept {
        PosePrediction prediction{};
        if (!has_pose_) {
            return prediction;
        }
        const float lead = clamp_pose_lead_time_sec(lead_time_sec);
        prediction.position = vec3_add(position_, vec3_scale(linear_velocity_, lead));
        prediction.orientation = integrate_angular_velocity(orientation_, angular_velocity_, lead);
        prediction.linear_velocity_m_s = linear_velocity_;
        prediction.angular_velocity_rad_s = angular_velocity_;
        prediction.applied_lead_time_sec = lead;
        prediction.valid = vec3_is_finite(prediction.position) &&
                           quat_is_finite(prediction.orientation);
        if (!prediction.valid) {
            prediction.position = position_;
            prediction.orientation = orientation_;
            prediction.linear_velocity_m_s = Vec3{};
            prediction.angular_velocity_rad_s = Vec3{};
        }
        return prediction;
    }

    // Prediction using a fresh IMU angular-velocity reading (rad/s) for the
    // rotational extrapolation. Non-finite readings fall back to the stored
    // angular-velocity estimate.
    PosePrediction predict(float lead_time_sec, const Vec3& imu_angular_velocity_rad_s) const noexcept {
        PosePrediction prediction = predict(lead_time_sec);
        if (!prediction.valid || !vec3_is_finite(imu_angular_velocity_rad_s)) {
            return prediction;
        }
        const float lead = prediction.applied_lead_time_sec;
        prediction.orientation =
            integrate_angular_velocity(orientation_, imu_angular_velocity_rad_s, lead);
        prediction.angular_velocity_rad_s = imu_angular_velocity_rad_s;
        if (!quat_is_finite(prediction.orientation)) {
            prediction.orientation = orientation_;
        }
        return prediction;
    }

private:
    void initialize_sample(const PoseSample& sample, const Quat& normalized_orientation) noexcept {
        pose_filter_.reset();
        if (config_.filter_enabled) {
            const Pose6Dof filtered = pose_filter_.filter(
                sample.position, normalized_orientation, kAuraPoseFramePeriodSec, config_.filter);
            position_ = filtered.position;
            orientation_ = filtered.orientation;
        } else {
            position_ = sample.position;
            orientation_ = normalized_orientation;
        }
        linear_velocity_ = Vec3{};
        angular_velocity_ = Vec3{};
        last_timestamp_sec_ = sample.timestamp_sec;
        has_pose_ = true;
        ++sample_count_;
    }

    SixDofPosePredictorConfig config_{};
    OneEuroPoseFilter pose_filter_{};
    Vec3 position_{};
    Quat orientation_{};
    Vec3 linear_velocity_{};
    Vec3 angular_velocity_{};
    float last_timestamp_sec_ = 0.0f;
    std::size_t sample_count_ = 0;
    bool has_pose_ = false;
};

}  // namespace bloodxr::perf

#endif  // XR_POSE_PREDICTOR_HPP
