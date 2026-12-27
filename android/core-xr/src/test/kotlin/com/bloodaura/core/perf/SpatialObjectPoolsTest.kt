package com.bloodaura.core.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialObjectPoolsTest {

    private fun assertApprox(expected: Float, actual: Float, eps: Float = 1e-4f, label: String = "") {
        assertTrue(
            "$label expected=$expected actual=$actual eps=$eps",
            abs(expected - actual) <= eps,
        )
    }

    private fun assertVecApprox(
        expectedX: Float,
        expectedY: Float,
        expectedZ: Float,
        actual: MutableVec3,
        eps: Float = 1e-4f,
    ) {
        assertApprox(expectedX, actual.x, eps, "x")
        assertApprox(expectedY, actual.y, eps, "y")
        assertApprox(expectedZ, actual.z, eps, "z")
    }

    private fun assertQuatApprox(
        expectedX: Float,
        expectedY: Float,
        expectedZ: Float,
        expectedW: Float,
        actual: MutableQuat,
        eps: Float = 1e-4f,
    ) {
        assertApprox(expectedX, actual.x, eps, "qx")
        assertApprox(expectedY, actual.y, eps, "qy")
        assertApprox(expectedZ, actual.z, eps, "qz")
        assertApprox(expectedW, actual.w, eps, "qw")
    }

    private fun assertMatrixApprox(
        expected: Matrix4x4Scratch,
        actual: Matrix4x4Scratch,
        eps: Float = 1e-4f,
    ) {
        for (i in 0 until 16) {
            assertApprox(expected.data[i], actual.data[i], eps, "m[$i]")
        }
    }

    private fun assertIdentity(matrix: Matrix4x4Scratch, eps: Float = 1e-4f) {
        for (col in 0..3) {
            for (row in 0..3) {
                val expected = if (row == col) 1f else 0f
                assertApprox(expected, matrix.data[col * 4 + row], eps, "identity[$col,$row]")
            }
        }
    }

    // ── MutableVec3 ─────────────────────────────────────────────────────────

    @Test
    fun mutableVec3BasicArithmetic() {
        val v = MutableVec3().set(1f, 2f, 3f)
        v.add(MutableVec3(1f, -1f, 0.5f))
        assertVecApprox(2f, 1f, 3.5f, v)
        v.subtract(1f, 1f, 1f)
        assertVecApprox(1f, 0f, 2.5f, v)
        v.scale(2f)
        assertVecApprox(2f, 0f, 5f, v)

        val other = MutableVec3(3f, 4f, 0f)
        assertApprox(5f, other.length())
        assertApprox(25f, other.lengthSquared())
        assertApprox(6f, v.dot(other))
        assertApprox(5f, other.distanceTo(MutableVec3(0f, 0f, 0f)))
        assertEquals(MutableVec3(1f, 2f, 3f), MutableVec3().set(1f, 2f, 3f))
    }

    @Test
    fun mutableVec3CrossIsAliasSafeAndRightHanded() {
        val a = MutableVec3(1f, 0f, 0f)
        val b = MutableVec3(0f, 1f, 0f)
        val cross = MutableVec3().setCross(a, b)
        assertVecApprox(0f, 0f, 1f, cross)

        // a.cross(a) must not corrupt itself while reading components.
        val self = MutableVec3(2f, -3f, 4f)
        self.cross(self)
        assertVecApprox(0f, 0f, 0f, self)

        // Destination aliasing the second operand: a.setCross(b, a).
        val aliasedSecond = MutableVec3(0f, 1f, 0f)
        val unitX = MutableVec3(1f, 0f, 0f)
        aliasedSecond.setCross(unitX, aliasedSecond)
        assertVecApprox(0f, 0f, 1f, aliasedSecond)
    }

    @Test
    fun mutableVec3NormalizeAndLerp() {
        val v = MutableVec3(0f, 3f, 4f).normalize()
        assertApprox(0f, v.x)
        assertApprox(0.6f, v.y)
        assertApprox(0.8f, v.z)
        assertApprox(1f, v.length())

        val zero = MutableVec3(0f, 0f, 0f).normalize()
        assertVecApprox(0f, 0f, 0f, zero)

        val a = MutableVec3(0f, 0f, 0f)
        val b = MutableVec3(10f, -20f, 30f)
        val out = MutableVec3().setLerp(a, b, 0.25f)
        assertVecApprox(2.5f, -5f, 7.5f, out)
        // Alias-safe when out is an input.
        out.setLerp(b, out, 0.5f)
        assertVecApprox(6.25f, -12.5f, 18.75f, out)
        assertTrue(out.isFinite)
        assertFalse(MutableVec3(Float.NaN, 0f, 0f).isFinite)
    }

    // ── MutableQuat ─────────────────────────────────────────────────────────

    @Test
    fun quaternionNormalizesUnnormalizedAndDegenerateInputs() {
        val q = MutableQuat(1f, 2f, 3f, 4f).normalize()
        val len = sqrt(30f)
        assertQuatApprox(1f / len, 2f / len, 3f / len, 4f / len, q)
        assertApprox(1f, q.length())

        val degenerate = MutableQuat(0f, 0f, 0f, 0f).normalize()
        assertQuatApprox(0f, 0f, 0f, 1f, degenerate)

        val nearZero = MutableQuat(1e-12f, 0f, 0f, 0f).normalize()
        assertQuatApprox(0f, 0f, 0f, 1f, nearZero)

        // Already normalized is a no-op.
        val unit = MutableQuat(0f, 0f, 0f, 1f).normalize()
        assertQuatApprox(0f, 0f, 0f, 1f, unit)
    }

    @Test
    fun quaternionAxisAngleAndRotation() {
        val q = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val s = sin(PI.toFloat() / 4f)
        val c = cos(PI.toFloat() / 4f)
        assertQuatApprox(0f, 0f, s, c, q)
        assertApprox(1f, q.length())

        val identity = MutableQuat().setFromAxisAngle(0f, 0f, 0f, 1f)
        assertQuatApprox(0f, 0f, 0f, 1f, identity)

        // Non-unit axis is normalized internally.
        val scaledAxis = MutableQuat().setFromAxisAngle(0f, 0f, 5f, PI.toFloat() / 2f)
        assertQuatApprox(0f, 0f, s, c, scaledAxis)

        // 90 deg about Z rotates +X to +Y through a TRS matrix.
        val m = Matrix4x4Scratch().setTRS(
            0f, 0f, 0f,
            q.x, q.y, q.z, q.w,
            1f, 1f, 1f,
        )
        val p = MutableVec3(1f, 0f, 0f)
        m.transformPoint(p)
        assertVecApprox(0f, 1f, 0f, p)
    }

    @Test
    fun quaternionMultiplyAndConjugate() {
        val q = MutableQuat().setFromAxisAngle(1f, 2f, 3f, 0.9f)
        val conjugate = MutableQuat().setConjugate(q)
        val back = MutableQuat().setMultiply(q, conjugate).normalize()
        assertQuatApprox(0f, 0f, 0f, 1f, back)

        // Multiply by identity keeps the rotation.
        val identity = MutableQuat()
        val same = MutableQuat().setMultiply(q, identity)
        assertQuatApprox(q.x, q.y, q.z, q.w, same)
        val same2 = MutableQuat().setMultiply(identity, q)
        assertQuatApprox(q.x, q.y, q.z, q.w, same2)

        // Alias-safe squaring: 90 deg Z squared = 180 deg Z.
        val quarter = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        quarter.setMultiply(quarter, quarter)
        assertQuatApprox(0f, 0f, 1f, 0f, quarter, 1e-3f)

        // multiply(other) mutates in place.
        val a = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val b = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        a.multiply(b)
        assertQuatApprox(0f, 0f, 1f, 0f, a, 1e-3f)
    }

    @Test
    fun quaternionSlerpInterpolatesAlongShortestArc() {
        val identity = MutableQuat(0f, 0f, 0f, 1f)
        val q90 = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val out = MutableQuat()

        // Endpoints.
        MutableQuat.slerp(out, identity, q90, 0f)
        assertQuatApprox(0f, 0f, 0f, 1f, out)
        MutableQuat.slerp(out, identity, q90, 1f)
        assertQuatApprox(q90.x, q90.y, q90.z, q90.w, out)

        // Halfway is a 45 deg rotation.
        MutableQuat.slerp(out, identity, q90, 0.5f)
        val half = sin(PI.toFloat() / 8f)
        val halfW = cos(PI.toFloat() / 8f)
        assertQuatApprox(0f, 0f, half, halfW, out)
        assertApprox(1f, out.length())

        // Quarter and three-quarter maintain unit length and monotonic angle.
        MutableQuat.slerp(out, identity, q90, 0.25f)
        assertApprox(1f, out.length())
        val quarterAngle = 2f * kotlin.math.acos(out.w.coerceIn(-1f, 1f))
        assertApprox(PI.toFloat() / 8f, quarterAngle, 1e-3f)

        MutableQuat.slerp(out, identity, q90, 0.75f)
        assertApprox(1f, out.length())
        val threeQuarterAngle = 2f * kotlin.math.acos(out.w.coerceIn(-1f, 1f))
        assertApprox(3f * PI.toFloat() / 8f, threeQuarterAngle, 1e-3f)
    }

    @Test
    fun quaternionSlerpTakesShortestPathAndIsAliasSafe() {
        val q90 = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val identity = MutableQuat(0f, 0f, 0f, 1f)
        // -q90 represents the same rotation as q90, but is on the opposite hemisphere.
        val negated = MutableQuat(-q90.x, -q90.y, -q90.z, -q90.w)
        val out = MutableQuat()
        out.setSlerp(identity, negated, 0.5f)
        val half = sin(PI.toFloat() / 8f)
        val halfW = cos(PI.toFloat() / 8f)
        assertQuatApprox(0f, 0f, half, halfW, out)
        assertApprox(1f, out.length())

        // Alias-safe when destination is the "from" quaternion.
        val fromAlias = MutableQuat(0f, 0f, 0f, 1f)
        fromAlias.setSlerp(fromAlias, q90, 0.5f)
        assertQuatApprox(0f, 0f, half, halfW, fromAlias)

        // Alias-safe when destination is the "to" quaternion.
        val toAlias = MutableQuat(q90.x, q90.y, q90.z, q90.w)
        toAlias.setSlerp(identity, toAlias, 0.5f)
        assertQuatApprox(0f, 0f, half, halfW, toAlias)

        // Slerp between nearly identical quats exercises the linear fallback.
        val q91 = MutableQuat().setFromAxisAngle(0f, 0f, 1f, (PI.toFloat() / 2f) + 1e-5f)
        out.setSlerp(q90, q91, 0.5f)
        assertApprox(1f, out.length())
        assertApprox(q90.x, out.x, 1e-4f)
        assertApprox(q90.y, out.y, 1e-4f)
    }

    // ── Matrix4x4Scratch ────────────────────────────────────────────────────

    @Test
    fun matrixIdentityAndTRSComposition() {
        val identity = Matrix4x4Scratch().setIdentity()
        assertIdentity(identity)
        val p = MutableVec3(1f, 2f, 3f)
        identity.transformPoint(p)
        assertVecApprox(1f, 2f, 3f, p)

        // T * R(z, 90) * S(2, 3, 4) applied to (1, 0, 0):
        // scale -> (2, 0, 0); rotate -> (0, 2, 0); translate (10, 20, 30) -> (10, 22, 30).
        val q = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val m = Matrix4x4Scratch().setTRS(
            10f, 20f, 30f,
            q.x, q.y, q.z, q.w,
            2f, 3f, 4f,
        )
        // Column-major layout: translation at 12..14, bottom row 0,0,0,1.
        assertApprox(10f, m.data[12])
        assertApprox(20f, m.data[13])
        assertApprox(30f, m.data[14])
        assertApprox(1f, m.data[15])
        assertApprox(0f, m.data[3])
        assertApprox(0f, m.data[7])
        assertApprox(0f, m.data[11])
        // Column 0 has length |sx|, column 1 |sy|, column 2 |sz|.
        assertApprox(2f, sqrt(m.data[0] * m.data[0] + m.data[1] * m.data[1] + m.data[2] * m.data[2]))
        assertApprox(3f, sqrt(m.data[4] * m.data[4] + m.data[5] * m.data[5] + m.data[6] * m.data[6]))
        assertApprox(4f, sqrt(m.data[8] * m.data[8] + m.data[9] * m.data[9] + m.data[10] * m.data[10]))

        val point = MutableVec3(1f, 0f, 0f)
        m.transformPoint(point)
        assertVecApprox(10f, 22f, 30f, point)

        // MutableVec3/MutableQuat overload matches the scalar overload.
        val translation = MutableVec3(10f, 20f, 30f)
        val scale = MutableVec3(2f, 3f, 4f)
        val m2 = Matrix4x4Scratch().setTRS(translation, q, scale)
        assertMatrixApprox(m, m2)
    }

    @Test
    fun matrixTRSNormalizesQuaternionInput() {
        val a = Matrix4x4Scratch().setTRS(
            0f, 0f, 0f,
            0f, 0f, 0f, 2f,
            1f, 1f, 1f,
        )
        assertIdentity(a, 1e-5f)

        val b = Matrix4x4Scratch().setTRS(
            0f, 0f, 0f,
            0f, 0f, 2f, 2f,
            1f, 1f, 1f,
        )
        val q = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val c = Matrix4x4Scratch().setTRS(0f, 0f, 0f, q.x, q.y, q.z, q.w, 1f, 1f, 1f)
        assertMatrixApprox(c, b, 1e-5f)

        val degenerate = Matrix4x4Scratch().setTRS(
            1f, 2f, 3f,
            0f, 0f, 0f, 0f,
            1f, 1f, 1f,
        )
        val pt = MutableVec3(1f, 1f, 1f)
        degenerate.transformPoint(pt)
        assertVecApprox(2f, 3f, 4f, pt)
    }

    @Test
    fun matrixMultiplyOrderAndAliasSafety() {
        val translate = Matrix4x4Scratch().setTRS(
            1f, 2f, 3f,
            0f, 0f, 0f, 1f,
            1f, 1f, 1f,
        )
        val q = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val rotate = Matrix4x4Scratch().setTRS(
            0f, 0f, 0f,
            q.x, q.y, q.z, q.w,
            1f, 1f, 1f,
        )

        // translate * rotate applies rotate first, then translate.
        val tr = Matrix4x4Scratch().copyFrom(translate).multiply(rotate)
        val p1 = MutableVec3(1f, 0f, 0f)
        tr.transformPoint(p1)
        assertVecApprox(1f, 3f, 3f, p1)

        // rotate * translate applies translate first, then rotate.
        val rt = Matrix4x4Scratch().setMultiply(rotate, translate)
        val p2 = MutableVec3(1f, 0f, 0f)
        rt.transformPoint(p2)
        assertVecApprox(-2f, 2f, 3f, p2)

        // In-place post- and pre-multiply match.
        val post = Matrix4x4Scratch().copyFrom(translate).multiply(rotate)
        val pre = Matrix4x4Scratch().copyFrom(translate).preMultiply(rotate)
        assertMatrixApprox(tr, post)
        assertMatrixApprox(rt, pre)

        // Aliasing both operands with the destination: R^2 = 180 deg about Z.
        val r = Matrix4x4Scratch().copyFrom(rotate)
        r.setMultiply(r, r)
        val p3 = MutableVec3(1f, 0f, 0f)
        r.transformPoint(p3)
        assertVecApprox(-1f, 0f, 0f, p3, 1e-3f)
    }

    @Test
    fun matrixInverseRoundTripsTRSAndGeneralMatrices() {
        val q = MutableQuat().setFromAxisAngle(1f, 2f, 3f, 1.1f)
        val trs = Matrix4x4Scratch().setTRS(
            5f, -2f, 7f,
            q.x, q.y, q.z, q.w,
            2f, 0.5f, 3f,
        )
        val inverse = Matrix4x4Scratch().copyFrom(trs)
        assertTrue(inverse.invert())

        val product = Matrix4x4Scratch().setMultiply(trs, inverse)
        assertIdentity(product, 1e-3f)
        val product2 = Matrix4x4Scratch().setMultiply(inverse, trs)
        assertIdentity(product2, 1e-3f)

        val point = MutableVec3(0.3f, -1.2f, 2.4f)
        trs.transformPoint(point)
        // Point was moved away from its original location...
        assertFalse(abs(point.x - 0.3f) < 1e-2f && abs(point.y + 1.2f) < 1e-2f)
        inverse.transformPoint(point)
        // ...and the inverse maps it exactly back.
        assertVecApprox(0.3f, -1.2f, 2.4f, point, 1e-3f)

        // Upper-triangular non-affine-ish matrix round trip.
        val general = Matrix4x4Scratch()
        val values = floatArrayOf(
            1f, 0f, 0f, 0f,
            2f, 1f, 0f, 0f,
            3f, 5f, 1f, 0f,
            4f, 6f, 7f, 1f,
        )
        values.copyInto(general.data)
        val generalInverse = Matrix4x4Scratch().copyFrom(general)
        assertTrue(generalInverse.invert())
        val generalProduct = Matrix4x4Scratch().setMultiply(general, generalInverse)
        assertIdentity(generalProduct, 1e-4f)

        // Singular matrix fails gracefully and becomes identity.
        val singular = Matrix4x4Scratch().setTRS(
            1f, 2f, 3f,
            0f, 0f, 0f, 1f,
            1f, 0f, 1f,
        )
        assertFalse(singular.invert())
        assertIdentity(singular)

        val zero = Matrix4x4Scratch()
        zero.data.fill(0f)
        assertFalse(zero.invert())
        assertIdentity(zero)
    }

    @Test
    fun matrixTransformDirectionIgnoresTranslation() {
        val q = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        val m = Matrix4x4Scratch().setTRS(
            100f, -50f, 25f,
            q.x, q.y, q.z, q.w,
            2f, 2f, 2f,
        )
        val dir = MutableVec3(1f, 0f, 0f)
        m.transformDirection(dir)
        // Rotated to +Y and scaled by 2; translation (100, -50, 25) is not applied.
        assertVecApprox(0f, 2f, 0f, dir)

        val point = MutableVec3(1f, 0f, 0f)
        m.transformPoint(point)
        assertVecApprox(100f, -48f, 25f, point)
    }

    @Test
    fun matrixPerspectiveProjectionLayoutAndPointMapping() {
        val projection = Matrix4x4Scratch().setPerspective(
            fovYRadians = PI.toFloat() / 2f,
            aspectRatio = 2f,
            near = 1f,
            far = 11f,
        )
        assertApprox(0.5f, projection.data[0]) // f / aspect = 1 / 2
        assertApprox(1f, projection.data[5])   // f = 1 / tan(45)
        assertApprox(-1.2f, projection.data[10])
        assertApprox(-1f, projection.data[11])
        assertApprox(-2.2f, projection.data[14])
        assertApprox(0f, projection.data[15])
        assertApprox(0f, projection.data[1])
        assertApprox(0f, projection.data[12])
        assertApprox(0f, projection.data[13])

        // Near plane maps to NDC z = -1, far plane to +1.
        val nearPoint = MutableVec3(0f, 0f, -1f)
        projection.transformPoint(nearPoint)
        assertVecApprox(0f, 0f, -1f, nearPoint)

        val farPoint = MutableVec3(0f, 0f, -11f)
        projection.transformPoint(farPoint)
        assertVecApprox(0f, 0f, 1f, farPoint)

        // Perspective divide on x/y.
        val sidePoint = MutableVec3(1f, 1f, -1f)
        projection.transformPoint(sidePoint)
        assertVecApprox(0.5f, 1f, -1f, sidePoint)
    }

    @Test
    fun matrixProjectionMultiplyComposesViewAndProjection() {
        // Camera sits at world z = +5 looking down -Z.
        val view = Matrix4x4Scratch().setTRS(
            0f, 0f, -5f,
            0f, 0f, 0f, 1f,
            1f, 1f, 1f,
        )
        val projection = Matrix4x4Scratch().setPerspective(
            fovYRadians = PI.toFloat() / 2f,
            aspectRatio = 1f,
            near = 1f,
            far = 11f,
        )

        // multiplyProjection: this = projection * view.
        val vp = Matrix4x4Scratch().copyFrom(view).multiplyProjection(projection)
        val vpDirect = Matrix4x4Scratch().setProjectionMultiply(view, projection)
        assertMatrixApprox(vpDirect, vp, 1e-5f)

        // Order must be P * V, not V * P.
        val wrongOrder = Matrix4x4Scratch().setMultiply(view, projection)
        var differs = false
        for (i in 0 until 16) {
            if (abs(vpDirect.data[i] - wrongOrder.data[i]) > 1e-4f) differs = true
        }
        assertTrue("P * V must differ from V * P for a translated view", differs)

        // World origin -> view z = -5 -> NDC z = 0.76.
        val worldOrigin = MutableVec3(0f, 0f, 0f)
        vp.transformPoint(worldOrigin)
        assertVecApprox(0f, 0f, 0.76f, worldOrigin, 1e-4f)

        // Point at world (0, 0, 4) -> view z = -1 (near plane) -> NDC z = -1.
        val nearWorld = MutableVec3(0f, 0f, 4f)
        vp.transformPoint(nearWorld)
        assertVecApprox(0f, 0f, -1f, nearWorld, 1e-4f)

        // Point at world (0, 0, -6) -> view z = -11 (far plane) -> NDC z = +1.
        val farWorld = MutableVec3(0f, 0f, -6f)
        vp.transformPoint(farWorld)
        assertVecApprox(0f, 0f, 1f, farWorld, 1e-4f)
    }

    @Test
    fun matrixOrthographicProjectionMapsBounds() {
        val ortho = Matrix4x4Scratch().setOrthographic(
            left = -2f,
            right = 2f,
            bottom = -1f,
            top = 1f,
            near = 1f,
            far = 5f,
        )
        val p = MutableVec3(-2f, -1f, -1f)
        ortho.transformPoint(p)
        assertVecApprox(-1f, -1f, -1f, p)

        val p2 = MutableVec3(2f, 1f, -5f)
        ortho.transformPoint(p2)
        assertVecApprox(1f, 1f, 1f, p2)
    }

    @Test(expected = IllegalArgumentException::class)
    fun matrixPerspectiveRejectsInvalidNearFar() {
        Matrix4x4Scratch().setPerspective(PI.toFloat() / 2f, 1f, 5f, 1f)
    }

    // ── FixedObjectPool ─────────────────────────────────────────────────────

    @Test
    fun poolPreallocatesCapacityAndTracksWatermarks() {
        var created = 0
        val pool = FixedObjectPool(
            capacity = 3,
            factory = {
                created += 1
                MutableVec3()
            },
            reset = { it.zero() },
        )
        assertEquals(3, created)
        assertEquals(3, pool.capacity)
        assertEquals(3, pool.availableCount)
        assertEquals(0, pool.inUseCount)
        assertEquals(0, pool.highWaterMark)
        assertEquals(0, pool.overflowCount)

        val a = pool.borrow()
        assertEquals(1, pool.highWaterMark)
        val b = pool.borrow()
        assertNotSame(a, b)
        assertEquals(2, pool.highWaterMark)
        assertEquals(2, pool.inUseCount)
        assertEquals(1, pool.availableCount)
        assertEquals(3, created)

        pool.release(a)
        pool.release(b)
        assertEquals(0, pool.inUseCount)
        assertEquals(3, pool.availableCount)
        assertEquals(2, pool.highWaterMark)
        assertEquals(0, pool.overflowCount)
    }

    @Test
    fun poolReusesReleasedInstanceAndResetsIt() {
        val pool = FixedObjectPool(
            capacity = 2,
            factory = { MutableVec3(99f, 99f, 99f) },
            reset = { it.zero() },
        )
        val borrowed = pool.borrow()
        assertVecApprox(99f, 99f, 99f, borrowed)
        borrowed.set(1f, 2f, 3f)
        pool.release(borrowed)
        assertVecApprox(0f, 0f, 0f, borrowed)

        val reused = pool.borrow()
        assertSame(borrowed, reused)
        assertVecApprox(0f, 0f, 0f, reused)
        pool.release(reused)
    }

    @Test
    fun poolOverflowAllocatesFallbackAndCounts() {
        var created = 0
        var resets = 0
        val pool = FixedObjectPool(
            capacity = 2,
            factory = {
                created += 1
                MutableVec3(created.toFloat(), 0f, 0f)
            },
            reset = {
                resets += 1
                it.zero()
            },
        )
        assertEquals(2, created)

        val a = pool.borrow()
        val b = pool.borrow()
        val c = pool.borrow() // overflow
        val d = pool.borrow() // second overflow
        assertEquals(4, created)
        assertEquals(2, pool.overflowCount)
        assertEquals(4, pool.inUseCount)
        assertEquals(4, pool.highWaterMark)
        assertEquals(0, pool.availableCount)
        assertNotSame(b, c)

        // Release all four: pool retains capacity 2, extras are dropped.
        pool.release(a)
        pool.release(b)
        pool.release(c)
        pool.release(d)
        assertEquals(4, resets)
        assertEquals(0, pool.inUseCount)
        assertEquals(2, pool.availableCount)
        assertEquals(4, pool.highWaterMark)
        assertEquals(2, pool.overflowCount)

        // Subsequent borrows stay within capacity and do not overflow again.
        val e = pool.borrow()
        val f = pool.borrow()
        assertEquals(4, created)
        assertEquals(2, pool.overflowCount)
        assertNotSame(e, f)
        pool.release(e)
        pool.release(f)
        assertEquals(0, pool.inUseCount)
    }

    @Test
    fun poolUseHelperReleasesOnSuccessAndException() {
        var resetCount = 0
        val pool = FixedObjectPool(
            capacity = 1,
            factory = { MutableVec3() },
            reset = {
                resetCount += 1
                it.zero()
            },
        )

        val result = pool.use { vec ->
            vec.set(4f, 5f, 6f)
            vec.length()
        }
        assertApprox(sqrt(16f + 25f + 36f), result)
        assertEquals(0, pool.inUseCount)
        assertEquals(1, pool.availableCount)
        assertEquals(1, resetCount)

        try {
            pool.use { vec ->
                vec.set(1f, 1f, 1f)
                throw IllegalStateException("boom")
            }
            fail("Expected IllegalStateException")
        } catch (expected: IllegalStateException) {
            assertEquals("boom", expected.message)
        }
        assertEquals(0, pool.inUseCount)
        assertEquals(1, pool.availableCount)
        assertEquals(2, resetCount)
        assertEquals(1, pool.highWaterMark)
        assertEquals(0, pool.overflowCount)
    }

    @Test
    fun poolNestedUseTracksHighWaterMarkAndOverflow() {
        val pool = FixedObjectPool(capacity = 1, factory = { MutableVec3() })
        val outer = pool.use { first ->
            first.set(1f, 0f, 0f)
            pool.use { second ->
                assertNotSame(first, second)
                assertEquals(2, pool.inUseCount)
                first.x + second.x
            }
        }
        assertApprox(1f, outer)
        assertEquals(0, pool.inUseCount)
        assertEquals(1, pool.availableCount)
        assertEquals(2, pool.highWaterMark)
        assertEquals(1, pool.overflowCount)
    }

    @Test
    fun poolZeroCapacityStillFallsBackOnBorrow() {
        val pool = FixedObjectPool(capacity = 0, factory = { MutableVec3(1f, 2f, 3f) })
        assertEquals(0, pool.availableCount)
        val item = pool.borrow()
        assertVecApprox(1f, 2f, 3f, item)
        assertEquals(1, pool.overflowCount)
        assertEquals(1, pool.highWaterMark)
        pool.release(item)
        assertEquals(0, pool.inUseCount)
        assertEquals(0, pool.availableCount)
    }

    @Test(expected = IllegalArgumentException::class)
    fun poolRejectsNegativeCapacity() {
        FixedObjectPool(capacity = -1, factory = { MutableVec3() })
    }

    // ── SpatialTransformBatch ───────────────────────────────────────────────

    @Test
    fun batchSupportsUpTo128PanelsAndValidatesRange() {
        assertEquals(128, SpatialTransformBatch.MAX_PANELS)
        val batch = SpatialTransformBatch(SpatialTransformBatch.MAX_PANELS)
        assertEquals(128, batch.maxPanels)
        assertEquals(128 * 3, batch.positions.size)
        assertEquals(128 * 4, batch.rotations.size)
        assertEquals(128 * 3, batch.scales.size)
        assertEquals(128, batch.curvatures.size)

        // Defaults: unit scale, identity rotation.
        assertEquals(1f, batch.scales[0])
        assertEquals(1f, batch.rotations[3])

        // panelCount is clamped to 0..maxPanels.
        batch.panelCount = 200
        assertEquals(128, batch.panelCount)
        batch.panelCount = -3
        assertEquals(0, batch.panelCount)

        for (bad in intArrayOf(0, -1, 129)) {
            try {
                SpatialTransformBatch(bad)
                fail("Expected maxPanels=$bad to be rejected")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun batchSetPanelGettersAndNormalization() {
        val batch = SpatialTransformBatch(4)
        val position = MutableVec3(1f, 2f, 3f)
        val rotation = MutableQuat(0f, 0f, 2f, 0f) // unnormalized 180 deg about Z
        val scale = MutableVec3(2f, 3f, 4f)
        batch.setPanel(1, position, rotation, scale, 0.25f)
        batch.panelCount = 2

        val outPos = MutableVec3()
        val outRot = MutableQuat()
        val outScale = MutableVec3()
        batch.getPosition(1, outPos)
        batch.getRotation(1, outRot)
        batch.getScale(1, outScale)
        assertVecApprox(1f, 2f, 3f, outPos)
        assertQuatApprox(0f, 0f, 1f, 0f, outRot)
        assertVecApprox(2f, 3f, 4f, outScale)
        assertApprox(0.25f, batch.getCurvature(1))

        // Individual setters overwrite only their component.
        batch.setPosition(2, 5f, 6f, 7f)
        batch.setRotation(2, 0f, 0f, 3f, 3f) // 90 deg about Z after normalization
        batch.setScale(2, 0.5f, 0.5f, 0.5f)
        batch.setCurvature(2, -0.1f)

        batch.getPosition(2, outPos)
        batch.getRotation(2, outRot)
        batch.getScale(2, outScale)
        assertVecApprox(5f, 6f, 7f, outPos)
        val s = sin(PI.toFloat() / 4f)
        val c = cos(PI.toFloat() / 4f)
        assertQuatApprox(0f, 0f, s, c, outRot)
        assertVecApprox(0.5f, 0.5f, 0.5f, outScale)
        assertApprox(-0.1f, batch.getCurvature(2))

        // Degenerate quaternion falls back to identity.
        batch.setRotation(3, 0f, 0f, 0f, 0f)
        batch.getRotation(3, outRot)
        assertQuatApprox(0f, 0f, 0f, 1f, outRot)

        // Accessors and mutators validate panel bounds.
        try {
            batch.setCurvature(4, 1f)
            fail("Expected index out of bounds")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            batch.getPosition(-1, outPos)
            fail("Expected index out of bounds")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun batchWriteMatrixComposesPanelTRS() {
        val batch = SpatialTransformBatch(8)
        val q = MutableQuat().setFromAxisAngle(0f, 0f, 1f, PI.toFloat() / 2f)
        batch.setPanel(
            5,
            10f, 20f, 30f,
            q.x, q.y, q.z, q.w,
            2f, 1f, 1f,
            0.5f,
        )
        val matrix = Matrix4x4Scratch()
        batch.writeMatrix(5, matrix)

        val expected = Matrix4x4Scratch().setTRS(
            10f, 20f, 30f,
            q.x, q.y, q.z, q.w,
            2f, 1f, 1f,
        )
        assertMatrixApprox(expected, matrix)

        // (1, 0, 0) -> scale -> (2, 0, 0) -> rotate 90 Z -> (0, 2, 0) -> translate -> (10, 22, 30).
        val point = MutableVec3(1f, 0f, 0f)
        matrix.transformPoint(point)
        assertVecApprox(10f, 22f, 30f, point)
    }

    @Test
    fun batchSinglePassUpdateCopiesAll128Panels() {
        val maxPanels = 128
        val batch = SpatialTransformBatch(maxPanels)
        val positionsRef = batch.positions
        val rotationsRef = batch.rotations
        val scalesRef = batch.scales
        val curvaturesRef = batch.curvatures

        val positionData = FloatArray(maxPanels * 3)
        val rotationData = FloatArray(maxPanels * 4)
        val scaleData = FloatArray(maxPanels * 3)
        val curvatureData = FloatArray(maxPanels)
        for (i in 0 until maxPanels) {
            positionsRef[i * 3] = -1f // sentinel to be overwritten
            val p3 = i * 3
            positionData[p3] = i * 0.5f
            positionData[p3 + 1] = -i.toFloat()
            positionData[p3 + 2] = i * 2f + 1f

            val p4 = i * 4
            val angle = i * 0.02f
            // Scale the quaternion by (i + 1) to verify normalization on write.
            val k = (i + 1).toFloat()
            rotationData[p4] = 0f
            rotationData[p4 + 1] = 0f
            rotationData[p4 + 2] = sin(angle * 0.5f) * k
            rotationData[p4 + 3] = cos(angle * 0.5f) * k

            scaleData[p3] = 1f + i * 0.01f
            scaleData[p3 + 1] = 1f
            scaleData[p3 + 2] = 0.5f + i * 0.005f

            curvatureData[i] = -0.02f * i
        }

        batch.batchUpdate(positionData, rotationData, scaleData, curvatureData, maxPanels)
        assertEquals(maxPanels, batch.panelCount)

        // Backing arrays are reused (fixed allocation).
        assertSame(positionsRef, batch.positions)
        assertSame(rotationsRef, batch.rotations)
        assertSame(scalesRef, batch.scales)
        assertSame(curvaturesRef, batch.curvatures)

        for (i in 0 until maxPanels) {
            val p3 = i * 3
            val p4 = i * 4
            assertApprox(positionData[p3], batch.positions[p3], 1e-6f, "pos x $i")
            assertApprox(positionData[p3 + 1], batch.positions[p3 + 1], 1e-6f, "pos y $i")
            assertApprox(positionData[p3 + 2], batch.positions[p3 + 2], 1e-6f, "pos z $i")

            val angle = i * 0.02f
            assertApprox(0f, batch.rotations[p4], 1e-4f, "qx $i")
            assertApprox(0f, batch.rotations[p4 + 1], 1e-4f, "qy $i")
            assertApprox(sin(angle * 0.5f), batch.rotations[p4 + 2], 1e-4f, "qz $i")
            assertApprox(cos(angle * 0.5f), batch.rotations[p4 + 3], 1e-4f, "qw $i")

            val qLen = sqrt(
                batch.rotations[p4] * batch.rotations[p4] +
                    batch.rotations[p4 + 1] * batch.rotations[p4 + 1] +
                    batch.rotations[p4 + 2] * batch.rotations[p4 + 2] +
                    batch.rotations[p4 + 3] * batch.rotations[p4 + 3],
            )
            assertApprox(1f, qLen, 1e-4f, "qLen $i")

            assertApprox(scaleData[p3], batch.scales[p3], 1e-6f, "scale x $i")
            assertApprox(scaleData[p3 + 1], batch.scales[p3 + 1], 1e-6f, "scale y $i")
            assertApprox(scaleData[p3 + 2], batch.scales[p3 + 2], 1e-6f, "scale z $i")
            assertApprox(curvatureData[i], batch.curvatures[i], 1e-6f, "curv $i")
        }

        // Matrix composition from batch storage matches direct TRS for a sample panel.
        val sample = 77
        val s = sample * 3
        val r = sample * 4
        val expected = Matrix4x4Scratch().setTRS(
            positionData[s], positionData[s + 1], positionData[s + 2],
            rotationData[r], rotationData[r + 1], rotationData[r + 2], rotationData[r + 3],
            scaleData[s], scaleData[s + 1], scaleData[s + 2],
        )
        val actual = Matrix4x4Scratch()
        batch.writeMatrix(sample, actual)
        assertMatrixApprox(expected, actual, 1e-3f)

        // A second update overwrites cleanly in the same storage.
        val smallPos = floatArrayOf(9f, 8f, 7f)
        val smallRot = floatArrayOf(0f, 0f, 0f, 1f)
        val smallScale = floatArrayOf(1f, 2f, 3f)
        val smallCurv = floatArrayOf(0.75f)
        batch.batchUpdate(smallPos, smallRot, smallScale, smallCurv, 1)
        assertEquals(1, batch.panelCount)
        assertApprox(9f, batch.positions[0])
        assertApprox(0.75f, batch.curvatures[0])
        // Panel 1 was not touched by the 1-panel update.
        assertApprox(0.5f, batch.positions[3])
    }

    @Test
    fun batchUpdateOverloadsAndDegenerateQuaternionHandling() {
        val batch = SpatialTransformBatch(8)
        val positionData = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f)
        val rotationData = floatArrayOf(
            0f, 0f, 0f, 0f, // degenerate -> identity
            0f, 0f, 1f, 1f, // non-unit 90 deg Z
        )
        val scaleData = floatArrayOf(1f, 1f, 1f, 2f, 2f, 2f)
        val curvatureData = floatArrayOf(0.1f, 0.2f)

        // Count inferred from curvature array length.
        batch.batchUpdate(positionData, rotationData, scaleData, curvatureData)
        assertEquals(2, batch.panelCount)
        assertApprox(1f, batch.positions[0])
        assertApprox(6f, batch.positions[5])
        assertQuatApprox(0f, 0f, 0f, 1f, batch.getRotation(0, MutableQuat()))
        val s = sin(PI.toFloat() / 4f)
        val c = cos(PI.toFloat() / 4f)
        assertQuatApprox(0f, 0f, s, c, batch.getRotation(1, MutableQuat()))
        assertApprox(0.2f, batch.getCurvature(1))

        // Count-first overload.
        batch.batchUpdate(1, positionData, rotationData, scaleData, curvatureData)
        assertEquals(1, batch.panelCount)
        assertApprox(0.1f, batch.getCurvature(0))
        // Panel 1 retains previous value because only one panel was updated.
        assertApprox(0.2f, batch.getCurvature(1))

        // Count 0 clears the active panel count without touching storage.
        batch.batchUpdate(
            FloatArray(0),
            FloatArray(0),
            FloatArray(0),
            FloatArray(0),
            0,
        )
        assertEquals(0, batch.panelCount)
        assertApprox(1f, batch.positions[0])
    }

    @Test
    fun batchUpdateValidatesCountAndArrayBounds() {
        val batch = SpatialTransformBatch(4)
        val pos = FloatArray(12)
        val rot = FloatArray(16)
        val scale = FloatArray(12)
        val curv = FloatArray(4)

        try {
            batch.batchUpdate(pos, rot, scale, curv, 5)
            fail("Expected count > maxPanels to fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            batch.batchUpdate(pos, rot, scale, curv, -1)
            fail("Expected negative count to fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            batch.batchUpdate(FloatArray(2), rot, scale, curv, 1)
            fail("Expected short position array to fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            batch.batchUpdate(pos, FloatArray(3), scale, curv, 1)
            fail("Expected short rotation array to fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            batch.batchUpdate(pos, rot, FloatArray(2), curv, 1)
            fail("Expected short scale array to fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            batch.batchUpdate(pos, rot, scale, FloatArray(0), 1)
            fail("Expected short curvature array to fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }
}
