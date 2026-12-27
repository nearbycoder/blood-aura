package com.bloodaura.core.perf

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Allocation-free spatial math primitives and fixed-capacity pools for the
 * 120 Hz XR transform hot path.
 *
 * Every type in this file is deliberately mutable and reusable: callers keep a
 * small set of scratch instances alive and overwrite them each frame so the
 * render/gesture loops perform zero heap allocations.
 */

// ── Mutable math scratch types ──────────────────────────────────────────────

/** Mutable 3-component float vector used as reusable scratch storage. */
class MutableVec3(
    var x: Float = 0f,
    var y: Float = 0f,
    var z: Float = 0f,
) {
    fun set(x: Float, y: Float, z: Float): MutableVec3 {
        this.x = x
        this.y = y
        this.z = z
        return this
    }

    fun set(other: MutableVec3): MutableVec3 = set(other.x, other.y, other.z)

    fun zero(): MutableVec3 = set(0f, 0f, 0f)

    fun copyFrom(other: MutableVec3): MutableVec3 = set(other)

    fun add(other: MutableVec3): MutableVec3 {
        x += other.x
        y += other.y
        z += other.z
        return this
    }

    fun add(dx: Float, dy: Float, dz: Float): MutableVec3 {
        x += dx
        y += dy
        z += dz
        return this
    }

    fun subtract(other: MutableVec3): MutableVec3 {
        x -= other.x
        y -= other.y
        z -= other.z
        return this
    }

    fun subtract(dx: Float, dy: Float, dz: Float): MutableVec3 {
        x -= dx
        y -= dy
        z -= dz
        return this
    }

    fun scale(factor: Float): MutableVec3 {
        x *= factor
        y *= factor
        z *= factor
        return this
    }

    fun lengthSquared(): Float = x * x + y * y + z * z

    fun length(): Float = sqrt(lengthSquared())

    fun dot(other: MutableVec3): Float = x * other.x + y * other.y + z * other.z

    /** Stores `this × other` in this vector. Alias-safe when [other] is this. */
    fun cross(other: MutableVec3): MutableVec3 = setCross(this, other)

    /** Stores `a × b` in this vector. Alias-safe with either input. */
    fun setCross(a: MutableVec3, b: MutableVec3): MutableVec3 {
        val ax = a.x
        val ay = a.y
        val az = a.z
        val bx = b.x
        val by = b.y
        val bz = b.z
        x = ay * bz - az * by
        y = az * bx - ax * bz
        z = ax * by - ay * bx
        return this
    }

    /** Stores `a + (b - a) * t` in this vector. Alias-safe with either input. */
    fun setLerp(a: MutableVec3, b: MutableVec3, t: Float): MutableVec3 {
        val ax = a.x
        val ay = a.y
        val az = a.z
        x = ax + (b.x - ax) * t
        y = ay + (b.y - ay) * t
        z = az + (b.z - az) * t
        return this
    }

    /** Normalizes in place; a zero-length vector becomes `(0, 0, 0)`. */
    fun normalize(): MutableVec3 {
        val len = length()
        if (len > 1e-8f) {
            val inv = 1f / len
            x *= inv
            y *= inv
            z *= inv
        } else {
            x = 0f
            y = 0f
            z = 0f
        }
        return this
    }

    fun distanceTo(other: MutableVec3): Float {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    val isFinite: Boolean get() = x.isFinite() && y.isFinite() && z.isFinite()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MutableVec3) return false
        return x == other.x && y == other.y && z == other.z
    }

    override fun hashCode(): Int {
        var result = x.hashCode()
        result = 31 * result + y.hashCode()
        result = 31 * result + z.hashCode()
        return result
    }

    override fun toString(): String = "MutableVec3($x, $y, $z)"
}

/**
 * Mutable unit-quaternion scratch value stored as `(x, y, z, w)` (Hamilton
 * convention, right-handed, counter-clockwise positive rotation).
 */
class MutableQuat(
    var x: Float = 0f,
    var y: Float = 0f,
    var z: Float = 0f,
    var w: Float = 1f,
) {
    fun set(x: Float, y: Float, z: Float, w: Float): MutableQuat {
        this.x = x
        this.y = y
        this.z = z
        this.w = w
        return this
    }

    fun set(other: MutableQuat): MutableQuat = set(other.x, other.y, other.z, other.w)

    fun identity(): MutableQuat = set(0f, 0f, 0f, 1f)

    fun copyFrom(other: MutableQuat): MutableQuat = set(other)

    fun lengthSquared(): Float = x * x + y * y + z * z + w * w

    fun length(): Float = sqrt(lengthSquared())

    fun dot(other: MutableQuat): Float =
        x * other.x + y * other.y + z * other.z + w * other.w

    /**
     * Normalizes in place. A degenerate (near-zero) quaternion collapses to
     * the identity rotation so transforms never contain NaNs.
     */
    fun normalize(): MutableQuat {
        val len = length()
        if (len > 1e-8f && len.isFinite()) {
            val inv = 1f / len
            x *= inv
            y *= inv
            z *= inv
            w *= inv
        } else {
            identity()
        }
        return this
    }

    fun conjugate(): MutableQuat {
        x = -x
        y = -y
        z = -z
        return this
    }

    fun setConjugate(source: MutableQuat): MutableQuat =
        set(-source.x, -source.y, -source.z, source.w)

    /**
     * Sets this quaternion to the rotation of [angleRadians] around the axis
     * `(axisX, axisY, axisZ)`. A zero-length axis yields the identity.
     */
    fun setFromAxisAngle(
        axisX: Float,
        axisY: Float,
        axisZ: Float,
        angleRadians: Float,
    ): MutableQuat {
        val len = sqrt(axisX * axisX + axisY * axisY + axisZ * axisZ)
        if (len < 1e-8f || !len.isFinite()) return identity()
        val halfAngle = angleRadians * 0.5f
        val s = sin(halfAngle) / len
        return set(axisX * s, axisY * s, axisZ * s, cos(halfAngle))
    }

    /** Stores the Hamilton product `a * b` in this quaternion. Alias-safe. */
    fun setMultiply(a: MutableQuat, b: MutableQuat): MutableQuat {
        val ax = a.x
        val ay = a.y
        val az = a.z
        val aw = a.w
        val bx = b.x
        val by = b.y
        val bz = b.z
        val bw = b.w
        x = aw * bx + ax * bw + ay * bz - az * by
        y = aw * by - ax * bz + ay * bw + az * bx
        z = aw * bz + ax * by - ay * bx + az * bw
        w = aw * bw - ax * bx - ay * by - az * bz
        return this
    }

    /** Multiplies this quaternion by [other] (`this = this * other`). */
    fun multiply(other: MutableQuat): MutableQuat = setMultiply(this, other)

    /**
     * Spherical linear interpolation from [a] to [b] by [t], written into this
     * quaternion. Takes the shortest arc (negates [b] when the dot product is
     * negative) and always leaves the result normalized. Alias-safe when this
     * is [a] or [b].
     */
    fun setSlerp(a: MutableQuat, b: MutableQuat, t: Float): MutableQuat {
        var ax = a.x
        var ay = a.y
        var az = a.z
        var aw = a.w
        var bx = b.x
        var by = b.y
        var bz = b.z
        var bw = b.w

        var dot = ax * bx + ay * by + az * bz + aw * bw
        if (dot < 0f) {
            dot = -dot
            bx = -bx
            by = -by
            bz = -bz
            bw = -bw
        }

        val rx: Float
        val ry: Float
        val rz: Float
        val rw: Float
        if (dot > 0.9995f) {
            // Nearly parallel: linearly interpolate and renormalize.
            rx = ax + (bx - ax) * t
            ry = ay + (by - ay) * t
            rz = az + (bz - az) * t
            rw = aw + (bw - aw) * t
        } else {
            val theta0 = acos(dot.coerceIn(-1f, 1f))
            val sinTheta0 = sin(theta0)
            val theta = theta0 * t
            val s0 = sin(theta0 - theta) / sinTheta0
            val s1 = sin(theta) / sinTheta0
            rx = ax * s0 + bx * s1
            ry = ay * s0 + by * s1
            rz = az * s0 + bz * s1
            rw = aw * s0 + bw * s1
        }

        val len = sqrt(rx * rx + ry * ry + rz * rz + rw * rw)
        if (len > 1e-8f && len.isFinite()) {
            val inv = 1f / len
            x = rx * inv
            y = ry * inv
            z = rz * inv
            w = rw * inv
        } else {
            identity()
        }
        return this
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MutableQuat) return false
        return x == other.x && y == other.y && z == other.z && w == other.w
    }

    override fun hashCode(): Int {
        var result = x.hashCode()
        result = 31 * result + y.hashCode()
        result = 31 * result + z.hashCode()
        result = 31 * result + w.hashCode()
        return result
    }

    override fun toString(): String = "MutableQuat($x, $y, $z, $w)"

    companion object {
        /** Writes `slerp(a, b, t)` into [out] without allocating. */
        fun slerp(out: MutableQuat, a: MutableQuat, b: MutableQuat, t: Float): MutableQuat =
            out.setSlerp(a, b, t)
    }
}

/**
 * Reusable column-major 4x4 matrix backed by a 16-float array.
 *
 * Storage is OpenGL column-major: element `(row, column)` lives at
 * `data[column * 4 + row]`, so translation sits at indices `12, 13, 14`.
 * Not thread-safe; keep one scratch per thread.
 */
class Matrix4x4Scratch {
    val data: FloatArray = FloatArray(16)

    private val multiplyScratch = FloatArray(16)
    private val inverseScratch = FloatArray(32)

    fun setIdentity(): Matrix4x4Scratch {
        data.fill(0f)
        data[0] = 1f
        data[5] = 1f
        data[10] = 1f
        data[15] = 1f
        return this
    }

    fun copyFrom(source: Matrix4x4Scratch): Matrix4x4Scratch {
        source.data.copyInto(data)
        return this
    }

    /**
     * Composes `T * R * S` from translation, quaternion rotation and scale.
     *
     * The quaternion is normalized internally (a zero quaternion becomes
     * identity), so callers may pass unnormalized rotations safely.
     */
    fun setTRS(
        tx: Float,
        ty: Float,
        tz: Float,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        sx: Float,
        sy: Float,
        sz: Float,
    ): Matrix4x4Scratch {
        var x = qx
        var y = qy
        var z = qz
        var w = qw
        val len = sqrt(x * x + y * y + z * z + w * w)
        if (len > 1e-8f && len.isFinite()) {
            val inv = 1f / len
            x *= inv
            y *= inv
            z *= inv
            w *= inv
        } else {
            x = 0f
            y = 0f
            z = 0f
            w = 1f
        }

        val xx = x * x
        val yy = y * y
        val zz = z * z
        val xy = x * y
        val xz = x * z
        val yz = y * z
        val wx = w * x
        val wy = w * y
        val wz = w * z

        // Column 0 (rotation X axis * sx)
        data[0] = (1f - 2f * (yy + zz)) * sx
        data[1] = (2f * (xy + wz)) * sx
        data[2] = (2f * (xz - wy)) * sx
        data[3] = 0f

        // Column 1 (rotation Y axis * sy)
        data[4] = (2f * (xy - wz)) * sy
        data[5] = (1f - 2f * (xx + zz)) * sy
        data[6] = (2f * (yz + wx)) * sy
        data[7] = 0f

        // Column 2 (rotation Z axis * sz)
        data[8] = (2f * (xz + wy)) * sz
        data[9] = (2f * (yz - wx)) * sz
        data[10] = (1f - 2f * (xx + yy)) * sz
        data[11] = 0f

        // Column 3 (translation)
        data[12] = tx
        data[13] = ty
        data[14] = tz
        data[15] = 1f
        return this
    }

    fun setTRS(
        translation: MutableVec3,
        rotation: MutableQuat,
        scale: MutableVec3,
    ): Matrix4x4Scratch = setTRS(
        translation.x, translation.y, translation.z,
        rotation.x, rotation.y, rotation.z, rotation.w,
        scale.x, scale.y, scale.z,
    )

    /**
     * Sets this matrix to `projection * view` (standard column-vector
     * view-projection composition) without allocating.
     */
    fun setProjectionMultiply(
        view: Matrix4x4Scratch,
        projection: Matrix4x4Scratch,
    ): Matrix4x4Scratch = setMultiply(projection, view)

    /**
     * Pre-multiplies this matrix by [projection]:
     * `this = projection * this`.
     *
     * With column vectors, if `this` holds a model/view matrix this produces
     * the matrix that maps world-space points into clip space.
     */
    fun multiplyProjection(projection: Matrix4x4Scratch): Matrix4x4Scratch =
        setMultiply(projection, this)

    /** Sets this matrix to `a * b`. Alias-safe with either input. */
    fun setMultiply(a: Matrix4x4Scratch, b: Matrix4x4Scratch): Matrix4x4Scratch {
        val ad = a.data
        val bd = b.data
        val out = multiplyScratch
        for (col in 0..3) {
            val colBase = col * 4
            for (row in 0..3) {
                out[colBase + row] =
                    ad[row] * bd[colBase] +
                    ad[4 + row] * bd[colBase + 1] +
                    ad[8 + row] * bd[colBase + 2] +
                    ad[12 + row] * bd[colBase + 3]
            }
        }
        out.copyInto(data)
        return this
    }

    /** Sets `this = this * other`. Alias-safe. */
    fun multiply(other: Matrix4x4Scratch): Matrix4x4Scratch = setMultiply(this, other)

    /** Sets `this = other * this`. Alias-safe. */
    fun preMultiply(other: Matrix4x4Scratch): Matrix4x4Scratch = setMultiply(other, this)

    /**
     * Inverts this matrix in place using Gauss-Jordan elimination with partial
     * pivoting.
     *
     * @return `true` on success. If the matrix is singular this becomes the
     * identity matrix and `false` is returned.
     */
    fun invert(): Boolean {
        val aug = inverseScratch
        for (col in 0..3) {
            val base = col * 4
            for (row in 0..3) {
                aug[base + row] = data[base + row]
                aug[16 + base + row] = if (row == col) 1f else 0f
            }
        }

        for (col in 0..3) {
            // Choose the pivot with the largest magnitude in this column.
            var pivotRow = col
            var maxAbs = abs(aug[col * 4 + col])
            for (row in col + 1..3) {
                val candidate = abs(aug[col * 4 + row])
                if (candidate > maxAbs) {
                    maxAbs = candidate
                    pivotRow = row
                }
            }
            if (!maxAbs.isFinite() || maxAbs < 1e-12f) {
                setIdentity()
                return false
            }

            if (pivotRow != col) {
                for (c in 0..7) {
                    val a = c * 4 + col
                    val b = c * 4 + pivotRow
                    val tmp = aug[a]
                    aug[a] = aug[b]
                    aug[b] = tmp
                }
            }

            val invPivot = 1f / aug[col * 4 + col]
            for (c in 0..7) {
                aug[c * 4 + col] *= invPivot
            }

            for (row in 0..3) {
                if (row == col) continue
                val factor = aug[col * 4 + row]
                if (factor == 0f) continue
                for (c in 0..7) {
                    aug[c * 4 + row] -= factor * aug[c * 4 + col]
                }
            }
        }

        for (col in 0..3) {
            for (row in 0..3) {
                data[col * 4 + row] = aug[16 + col * 4 + row]
            }
        }
        return true
    }

    /**
     * Transforms [point] in place by this matrix as a position (implicit
     * `w = 1`). When the resulting homogeneous `w` differs from 1 (for
     * example after [multiplyProjection]) the result is perspective-divided.
     */
    fun transformPoint(point: MutableVec3): MutableVec3 {
        val x = point.x
        val y = point.y
        val z = point.z
        val w = data[3] * x + data[7] * y + data[11] * z + data[15]
        var rx = data[0] * x + data[4] * y + data[8] * z + data[12]
        var ry = data[1] * x + data[5] * y + data[9] * z + data[13]
        var rz = data[2] * x + data[6] * y + data[10] * z + data[14]
        if (w != 1f && abs(w) > 1e-8f) {
            val inv = 1f / w
            rx *= inv
            ry *= inv
            rz *= inv
        }
        point.x = rx
        point.y = ry
        point.z = rz
        return point
    }

    /**
     * Transforms [direction] in place as a direction vector (`w = 0`, no
     * translation and no perspective divide). The upper 3x3 (including scale)
     * is applied, matching standard matrix-vector multiplication.
     */
    fun transformDirection(direction: MutableVec3): MutableVec3 {
        val x = direction.x
        val y = direction.y
        val z = direction.z
        direction.x = data[0] * x + data[4] * y + data[8] * z
        direction.y = data[1] * x + data[5] * y + data[9] * z
        direction.z = data[2] * x + data[6] * y + data[10] * z
        return direction
    }

    /**
     * Builds an OpenGL-style right-handed perspective projection matrix
     * (looking down `-Z`, clip depth `-1..1`).
     */
    fun setPerspective(
        fovYRadians: Float,
        aspectRatio: Float,
        near: Float,
        far: Float,
    ): Matrix4x4Scratch {
        require(fovYRadians > 0f && fovYRadians < kotlin.math.PI.toFloat()) {
            "fovYRadians must be in (0, PI)"
        }
        require(aspectRatio > 0f && aspectRatio.isFinite()) {
            "aspectRatio must be > 0"
        }
        require(near > 0f && far > near) { "Require 0 < near < far" }

        val f = 1f / tan(fovYRadians * 0.5f)
        data.fill(0f)
        data[0] = f / aspectRatio
        data[5] = f
        data[10] = (far + near) / (near - far)
        data[11] = -1f
        data[14] = (2f * far * near) / (near - far)
        data[15] = 0f
        return this
    }

    /**
     * Builds an OpenGL-style right-handed orthographic projection matrix
     * (looking down `-Z`, clip depth `-1..1`).
     */
    fun setOrthographic(
        left: Float,
        right: Float,
        bottom: Float,
        top: Float,
        near: Float,
        far: Float,
    ): Matrix4x4Scratch {
        require(left != right) { "left must differ from right" }
        require(bottom != top) { "bottom must differ from top" }
        require(near != far) { "near must differ from far" }

        data.fill(0f)
        data[0] = 2f / (right - left)
        data[5] = 2f / (top - bottom)
        data[10] = -2f / (far - near)
        data[12] = -(right + left) / (right - left)
        data[13] = -(top + bottom) / (top - bottom)
        data[14] = -(far + near) / (far - near)
        data[15] = 1f
        return this
    }
}

// ── Fixed-capacity object pool ──────────────────────────────────────────────

/**
 * Fixed-capacity object pool for zero-allocation frame loops.
 *
 * [capacity] instances are created eagerly up front. [borrow] hands out a
 * pooled instance; if every instance is currently in use it falls back to
 * `factory()` and increments [overflowCount] so callers can detect that the
 * pool is undersized. [release] runs `reset` and returns the instance to the
 * pool when there is room (extra overflow instances are dropped so the pool
 * stays fixed-size).
 */
class FixedObjectPool<T : Any>(
    val capacity: Int,
    private val factory: () -> T,
    private val reset: (T) -> Unit = {},
) {
    init {
        require(capacity >= 0) { "capacity must be >= 0" }
    }

    private val storage: Array<Any?> = arrayOfNulls<Any?>(capacity)
    private var stackSize: Int = 0
    private var inUse: Int = 0
    private var highWater: Int = 0
    private var overflows: Int = 0

    init {
        repeat(capacity) {
            storage[stackSize++] = factory()
        }
    }

    /** Maximum number of simultaneously borrowed instances observed so far. */
    val highWaterMark: Int get() = highWater

    /** Number of borrows that had to allocate beyond [capacity]. */
    val overflowCount: Int get() = overflows

    /** Number of instances currently borrowed. */
    val inUseCount: Int get() = inUse

    /** Number of instances currently sitting idle in the pool. */
    val availableCount: Int get() = stackSize

    /** Borrows an instance, allocating via [factory] only on overflow. */
    fun borrow(): T {
        val instance: Any? = if (stackSize > 0) {
            stackSize -= 1
            val value = storage[stackSize]
            storage[stackSize] = null
            value
        } else {
            overflows += 1
            factory()
        }
        inUse += 1
        if (inUse > highWater) highWater = inUse
        @Suppress("UNCHECKED_CAST")
        return instance as T
    }

    /**
     * Resets [instance] and returns it to the pool if a slot is free.
     * Overflow instances released when the pool is already full are dropped.
     */
    fun release(instance: T) {
        reset(instance)
        if (inUse > 0) inUse -= 1
        if (stackSize < capacity) {
            storage[stackSize] = instance
            stackSize += 1
        }
    }

    /**
     * Borrows an instance, runs [block] with it and always releases it
     * afterwards, even if [block] throws. Inline so no closure is allocated.
     */
    inline fun <R> use(block: (T) -> R): R {
        val instance = borrow()
        try {
            return block(instance)
        } finally {
            release(instance)
        }
    }
}

// ── Structure-of-Arrays transform batch ─────────────────────────────────────

/**
 * Flat Structure-of-Arrays storage for up to [MAX_PANELS] (128) spatial window
 * transforms and their curvature.
 *
 * Layout:
 *  - [positions]: `3 * maxPanels` floats (`x, y, z` per panel)
 *  - [rotations]: `4 * maxPanels` floats (`x, y, z, w` unit quaternion per panel)
 *  - [scales]: `3 * maxPanels` floats (`sx, sy, sz` per panel)
 *  - [curvatures]: `maxPanels` floats
 *
 * All arrays are allocated once in the constructor. [batchUpdate] copies every
 * attribute for every panel in a single loop over the SoA arrays, normalizing
 * quaternions on write so consumers can feed them straight into matrix math.
 */
class SpatialTransformBatch(
    val maxPanels: Int,
) {
    init {
        require(maxPanels in 1..MAX_PANELS) {
            "maxPanels must be in 1..$MAX_PANELS, was $maxPanels"
        }
    }

    /** Flat SoA positions: `3 * maxPanels` floats. */
    val positions: FloatArray = FloatArray(maxPanels * 3)

    /** Flat SoA rotations: `4 * maxPanels` floats as `x, y, z, w`. */
    val rotations: FloatArray = FloatArray(maxPanels * 4)

    /** Flat SoA scales: `3 * maxPanels` floats. */
    val scales: FloatArray = FloatArray(maxPanels * 3)

    /** Curvature per panel: `maxPanels` floats. */
    val curvatures: FloatArray = FloatArray(maxPanels)

    /** Number of active panels, clamped to `0..maxPanels`. */
    var panelCount: Int = 0
        set(value) {
            field = value.coerceIn(0, maxPanels)
        }

    init {
        // Identity-ish defaults: unit rotations and unit scales.
        for (i in 0 until maxPanels) {
            rotations[i * 4 + 3] = 1f
            scales[i * 3] = 1f
            scales[i * 3 + 1] = 1f
            scales[i * 3 + 2] = 1f
        }
    }

    fun setPosition(index: Int, x: Float, y: Float, z: Float) {
        val base = checkIndex(index) * 3
        positions[base] = x
        positions[base + 1] = y
        positions[base + 2] = z
    }

    fun setPosition(index: Int, position: MutableVec3) {
        setPosition(index, position.x, position.y, position.z)
    }

    fun setRotation(index: Int, x: Float, y: Float, z: Float, w: Float) {
        val base = checkIndex(index) * 4
        writeRotation(base, x, y, z, w)
    }

    fun setRotation(index: Int, rotation: MutableQuat) {
        setRotation(index, rotation.x, rotation.y, rotation.z, rotation.w)
    }

    fun setScale(index: Int, sx: Float, sy: Float, sz: Float) {
        val base = checkIndex(index) * 3
        scales[base] = sx
        scales[base + 1] = sy
        scales[base + 2] = sz
    }

    fun setScale(index: Int, scale: MutableVec3) {
        setScale(index, scale.x, scale.y, scale.z)
    }

    fun setCurvature(index: Int, curvature: Float) {
        curvatures[checkIndex(index)] = curvature
    }

    fun setPanel(
        index: Int,
        x: Float,
        y: Float,
        z: Float,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        sx: Float,
        sy: Float,
        sz: Float,
        curvature: Float,
    ) {
        val panel = checkIndex(index)
        val p = panel * 3
        positions[p] = x
        positions[p + 1] = y
        positions[p + 2] = z
        writeRotation(panel * 4, qx, qy, qz, qw)
        scales[p] = sx
        scales[p + 1] = sy
        scales[p + 2] = sz
        curvatures[panel] = curvature
    }

    fun setPanel(
        index: Int,
        position: MutableVec3,
        rotation: MutableQuat,
        scale: MutableVec3,
        curvature: Float,
    ) {
        setPanel(
            index,
            position.x, position.y, position.z,
            rotation.x, rotation.y, rotation.z, rotation.w,
            scale.x, scale.y, scale.z,
            curvature,
        )
    }

    fun getPosition(index: Int, out: MutableVec3): MutableVec3 {
        val base = checkIndex(index) * 3
        return out.set(positions[base], positions[base + 1], positions[base + 2])
    }

    fun getRotation(index: Int, out: MutableQuat): MutableQuat {
        val base = checkIndex(index) * 4
        return out.set(
            rotations[base],
            rotations[base + 1],
            rotations[base + 2],
            rotations[base + 3],
        )
    }

    fun getScale(index: Int, out: MutableVec3): MutableVec3 {
        val base = checkIndex(index) * 3
        return out.set(scales[base], scales[base + 1], scales[base + 2])
    }

    fun getCurvature(index: Int): Float = curvatures[checkIndex(index)]

    /** Composes panel [index] into [out] as a `T * R * S` matrix, no allocation. */
    fun writeMatrix(index: Int, out: Matrix4x4Scratch): Matrix4x4Scratch {
        val panel = checkIndex(index)
        val p = panel * 3
        val r = panel * 4
        return out.setTRS(
            positions[p], positions[p + 1], positions[p + 2],
            rotations[r], rotations[r + 1], rotations[r + 2], rotations[r + 3],
            scales[p], scales[p + 1], scales[p + 2],
        )
    }

    /**
     * Single-pass batch update of every attribute from flat SoA source arrays.
     *
     * @param positionData `3 * count` floats
     * @param rotationData `4 * count` floats (`x, y, z, w`)
     * @param scaleData `3 * count` floats
     * @param curvatureData `count` floats
     * @param count number of panels to copy (`0..maxPanels`); becomes [panelCount]
     */
    fun batchUpdate(
        positionData: FloatArray,
        rotationData: FloatArray,
        scaleData: FloatArray,
        curvatureData: FloatArray,
        count: Int,
    ) {
        require(count in 0..maxPanels) {
            "count must be in 0..$maxPanels, was $count"
        }
        require(positionData.size >= count * 3) {
            "positionData needs ${count * 3} floats, had ${positionData.size}"
        }
        require(rotationData.size >= count * 4) {
            "rotationData needs ${count * 4} floats, had ${rotationData.size}"
        }
        require(scaleData.size >= count * 3) {
            "scaleData needs ${count * 3} floats, had ${scaleData.size}"
        }
        require(curvatureData.size >= count) {
            "curvatureData needs $count floats, had ${curvatureData.size}"
        }

        for (i in 0 until count) {
            val p3 = i * 3
            val p4 = i * 4
            positions[p3] = positionData[p3]
            positions[p3 + 1] = positionData[p3 + 1]
            positions[p3 + 2] = positionData[p3 + 2]

            val qx = rotationData[p4]
            val qy = rotationData[p4 + 1]
            val qz = rotationData[p4 + 2]
            val qw = rotationData[p4 + 3]
            val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
            if (len > 1e-8f && len.isFinite()) {
                val inv = 1f / len
                rotations[p4] = qx * inv
                rotations[p4 + 1] = qy * inv
                rotations[p4 + 2] = qz * inv
                rotations[p4 + 3] = qw * inv
            } else {
                rotations[p4] = 0f
                rotations[p4 + 1] = 0f
                rotations[p4 + 2] = 0f
                rotations[p4 + 3] = 1f
            }

            scales[p3] = scaleData[p3]
            scales[p3 + 1] = scaleData[p3 + 1]
            scales[p3 + 2] = scaleData[p3 + 2]

            curvatures[i] = curvatureData[i]
        }
        panelCount = count
    }

    /** Single-pass update using [curvatureData].size (clamped) as the count. */
    fun batchUpdate(
        positionData: FloatArray,
        rotationData: FloatArray,
        scaleData: FloatArray,
        curvatureData: FloatArray,
    ) = batchUpdate(
        positionData,
        rotationData,
        scaleData,
        curvatureData,
        minOf(curvatureData.size, maxPanels),
    )

    /** Single-pass update with `count` first for call-site readability. */
    fun batchUpdate(
        count: Int,
        positionData: FloatArray,
        rotationData: FloatArray,
        scaleData: FloatArray,
        curvatureData: FloatArray,
    ) = batchUpdate(positionData, rotationData, scaleData, curvatureData, count)

    private fun writeRotation(base: Int, x: Float, y: Float, z: Float, w: Float) {
        val len = sqrt(x * x + y * y + z * z + w * w)
        if (len > 1e-8f && len.isFinite()) {
            val inv = 1f / len
            rotations[base] = x * inv
            rotations[base + 1] = y * inv
            rotations[base + 2] = z * inv
            rotations[base + 3] = w * inv
        } else {
            rotations[base] = 0f
            rotations[base + 1] = 0f
            rotations[base + 2] = 0f
            rotations[base + 3] = 1f
        }
    }

    private fun checkIndex(index: Int): Int {
        require(index in 0 until maxPanels) {
            "panel index $index out of bounds for maxPanels=$maxPanels"
        }
        return index
    }

    companion object {
        /** Maximum spatial windows supported per batch (and 120 Hz budget). */
        const val MAX_PANELS: Int = 128
    }
}
