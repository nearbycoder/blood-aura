package com.bloodaura.bloodxr.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshBatchSchedulerTest {

    private fun key(
        renderPass: Int,
        blendMode: BxrBlendMode,
        materialId: Int,
        meshId: Int,
        depth: Int,
        flags: Int = 0,
    ): Long = BxrSortKey.pack(renderPass, blendMode, materialId, meshId, depth, flags)

    // --- Sort key bit layout / bit-exact C++ mirror ---

    @Test
    fun sortKey_packMatchesKnownBitLayoutForOpaque() {
        val packed = key(1, BxrBlendMode.OPAQUE, 0x1234, 0xABCD, 0x0F0F, 0x05A)
        assertEquals(0x41234ABCD0F0F05AL, packed)
    }

    @Test
    fun sortKey_packMatchesKnownBitLayoutForAdditive() {
        val packed = key(2, BxrBlendMode.ADDITIVE, 0x1234, 0xABCD, 0x0F0F, 0x05A)
        assertEquals(Long.MIN_VALUE or 0x21234ABCDF0F005AL, packed)
    }

    @Test
    fun sortKey_packMatchesKnownBitLayoutForAlphaAndReserved() {
        val pass3Alpha = Long.MIN_VALUE or 0x5FFFF0000FFFFFFFL
        val pass3Reserved = Long.MIN_VALUE or 0x7FFFF0000FFFFFFFL
        assertEquals(
            pass3Alpha,
            key(3, BxrBlendMode.ALPHA_BLEND, 0xFFFF, 0, 0, 0xFFF),
        )
        assertEquals(
            pass3Reserved,
            key(3, BxrBlendMode.RESERVED, 0xFFFF, 0, 0, 0xFFF),
        )
        assertEquals(0x1FFFF000L, key(0, BxrBlendMode.OPAQUE, 0, 1, 0xFFFF, 0))
    }

    @Test
    fun sortKey_unpackRoundTripsAllOpaqueFields() {
        val packed = key(1, BxrBlendMode.OPAQUE, 0x1234, 0xABCD, 0x0F0F, 0x05A)
        val fields = BxrSortKey.unpack(packed)
        assertEquals(1, fields.renderPass)
        assertEquals(BxrBlendMode.OPAQUE, fields.blendMode)
        assertEquals(0x1234, fields.materialId)
        assertEquals(0xABCD, fields.meshId)
        assertEquals(0x0F0F, fields.depthQuantized)
        assertEquals(0x05A, fields.flags)
    }

    @Test
    fun sortKey_unpackRoundTripsAllTransparentFields() {
        for (mode in listOf(BxrBlendMode.ALPHA_BLEND, BxrBlendMode.ADDITIVE, BxrBlendMode.RESERVED)) {
            val packed = key(2, mode, 0xBEEF, 0xCAFE, 0x0F0F, 0x0A5)
            val fields = BxrSortKey.unpack(packed)
            assertEquals(2, fields.renderPass)
            assertEquals(mode, fields.blendMode)
            assertEquals(0xBEEF, fields.materialId)
            assertEquals(0xCAFE, fields.meshId)
            assertEquals(0x0F0F, fields.depthQuantized)
            assertEquals(0x0A5, fields.flags)
        }
    }

    @Test
    fun sortKey_transparentModesStoreComplementedDepth() {
        val opaque = key(0, BxrBlendMode.OPAQUE, 1, 1, 0x0F0F)
        val alpha = key(0, BxrBlendMode.ALPHA_BLEND, 1, 1, 0x0F0F)
        val additive = key(0, BxrBlendMode.ADDITIVE, 1, 1, 0x0F0F)
        assertEquals(0x0F0F, BxrSortKey.encodedDepth(opaque))
        assertEquals(0xF0F0, BxrSortKey.encodedDepth(alpha))
        assertEquals(0xF0F0, BxrSortKey.encodedDepth(additive))
        assertEquals(0x0F0F, BxrSortKey.depthQuantized(alpha))
        assertEquals(0x0F0F, BxrSortKey.depthQuantized(additive))
    }

    @Test
    fun sortKey_masksOversizedFieldsToBitWidths() {
        val packed = BxrSortKey.pack(
            renderPass = 7,
            blendMode = BxrBlendMode.OPAQUE,
            materialId = 0x12345,
            meshId = 0x1ABCD,
            depthQuantized = 0x10005,
            flags = 0x1FFF,
        )
        val fields = BxrSortKey.unpack(packed)
        assertEquals(3, fields.renderPass)
        assertEquals(0x2345, fields.materialId)
        assertEquals(0xABCD, fields.meshId)
        assertEquals(5, fields.depthQuantized)
        assertEquals(0xFFF, fields.flags)
    }

    @Test
    fun sortKey_renderPassOccupiesTopTwoBits() {
        val p0 = key(0, BxrBlendMode.OPAQUE, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFF)
        val p1 = key(1, BxrBlendMode.OPAQUE, 0, 0, 0, 0)
        val p2 = key(2, BxrBlendMode.OPAQUE, 0, 0, 0, 0)
        val p3 = key(3, BxrBlendMode.OPAQUE, 0, 0, 0, 0)
        assertEquals(0x0FFFFFFFFFFFFFFFL, p0)
        assertEquals(0x4000000000000000L, p1)
        assertEquals(Long.MIN_VALUE, p2) // 2 << 62 sets the sign bit
        assertEquals(Long.MIN_VALUE or 0x4000000000000000L, p3)
        assertEquals(0, BxrSortKey.renderPass(p0))
        assertEquals(1, BxrSortKey.renderPass(p1))
        assertEquals(2, BxrSortKey.renderPass(p2))
        assertEquals(3, BxrSortKey.renderPass(p3))
    }

    @Test
    fun sortKey_flagsOccupyLowTwelveBits() {
        val packed = key(0, BxrBlendMode.OPAQUE, 0, 0, 0, 0xABC)
        assertEquals(0xABCL, packed)
        assertEquals(0xABC, BxrSortKey.flags(packed))
        assertEquals(0, BxrSortKey.depthQuantized(packed))
    }

    @Test
    fun sortKey_blendModeFromCodeCoversAllCodes() {
        assertEquals(BxrBlendMode.OPAQUE, BxrBlendMode.fromCode(0))
        assertEquals(BxrBlendMode.ALPHA_BLEND, BxrBlendMode.fromCode(1))
        assertEquals(BxrBlendMode.ADDITIVE, BxrBlendMode.fromCode(2))
        assertEquals(BxrBlendMode.RESERVED, BxrBlendMode.fromCode(3))
        assertEquals(BxrBlendMode.OPAQUE, BxrBlendMode.fromCode(4))
        assertEquals(BxrBlendMode.RESERVED, BxrBlendMode.fromCode(-1))
        assertFalse(BxrBlendMode.OPAQUE.isTransparent)
        assertTrue(BxrBlendMode.ALPHA_BLEND.isTransparent)
        assertTrue(BxrBlendMode.ADDITIVE.isTransparent)
        assertTrue(BxrBlendMode.RESERVED.isTransparent)
    }

    @Test
    fun sortKey_quantizeDepthClampsAndHandlesNaN() {
        assertEquals(0, BxrSortKey.quantizeDepth(0f))
        assertEquals(0, BxrSortKey.quantizeDepth(-0.5f))
        assertEquals(0, BxrSortKey.quantizeDepth(-100f))
        assertEquals(0xFFFF, BxrSortKey.quantizeDepth(1f))
        assertEquals(0xFFFF, BxrSortKey.quantizeDepth(5f))
        assertEquals(0xFFFF, BxrSortKey.quantizeDepth(Float.NaN))
        assertEquals(0x8000, BxrSortKey.quantizeDepth(0.5f))
        assertEquals(0x3333, BxrSortKey.quantizeDepth(0.2f))
    }

    @Test
    fun sortKey_dequantizeDepthRoundTrips() {
        assertEquals(0f, BxrSortKey.dequantizeDepth(0), 0f)
        assertEquals(1f, BxrSortKey.dequantizeDepth(0xFFFF), 0f)
        assertEquals(0.5f, BxrSortKey.dequantizeDepth(0x8000), 1e-5f)
        val normalized = 0.375f
        val quantized = BxrSortKey.quantizeDepth(normalized)
        assertEquals(normalized, BxrSortKey.dequantizeDepth(quantized), 1e-4f)
    }

    @Test
    fun sortKey_compareUnsignedHandlesHighBitSetKeys() {
        val pass0 = key(0, BxrBlendMode.OPAQUE, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFF)
        val pass1 = key(1, BxrBlendMode.OPAQUE, 0, 0, 0, 0)
        val pass2 = key(2, BxrBlendMode.OPAQUE, 0, 0, 0, 0)
        val pass3 = key(3, BxrBlendMode.OPAQUE, 0, 0, 0, 0)
        assertTrue(BxrSortKey.compareUnsigned(pass0, pass1) < 0)
        assertTrue(BxrSortKey.compareUnsigned(pass1, pass2) < 0)
        assertTrue(BxrSortKey.compareUnsigned(pass2, pass3) < 0)
        assertTrue(pass2 < 0L && pass0 > 0L) // signed comparison would be wrong
        assertEquals(0, BxrSortKey.compareUnsigned(pass2, pass2))
    }

    @Test
    fun sortKey_opaqueKeysSortFrontToBack() {
        val near = key(0, BxrBlendMode.OPAQUE, 1, 1, 100)
        val mid = key(0, BxrBlendMode.OPAQUE, 1, 1, 200)
        val far = key(0, BxrBlendMode.OPAQUE, 1, 1, 500)
        val sorted = listOf(far, mid, near).sortedWith { a, b -> BxrSortKey.compareUnsigned(a, b) }
        assertEquals(listOf(near, mid, far), sorted)
    }

    @Test
    fun sortKey_additiveKeysSortBackToFront() {
        val near = key(0, BxrBlendMode.ADDITIVE, 1, 1, 100)
        val mid = key(0, BxrBlendMode.ADDITIVE, 1, 1, 200)
        val far = key(0, BxrBlendMode.ADDITIVE, 1, 1, 500)
        val sorted = listOf(near, far, mid).sortedWith { a, b -> BxrSortKey.compareUnsigned(a, b) }
        assertEquals(listOf(far, mid, near), sorted)
    }

    @Test
    fun sortKey_alphaKeysSortBackToFront() {
        val near = key(0, BxrBlendMode.ALPHA_BLEND, 1, 1, 0)
        val far = key(0, BxrBlendMode.ALPHA_BLEND, 1, 1, 0xFFFF)
        assertTrue(BxrSortKey.compareUnsigned(far, near) < 0)
    }

    @Test
    fun sortKey_blendModeOrdersOpaqueBeforeTransparent() {
        val opaque = key(0, BxrBlendMode.OPAQUE, 0, 0, 0xFFFF)
        val alpha = key(0, BxrBlendMode.ALPHA_BLEND, 0, 0, 0)
        val additive = key(0, BxrBlendMode.ADDITIVE, 0, 0, 0)
        assertTrue(BxrSortKey.compareUnsigned(opaque, alpha) < 0)
        assertTrue(BxrSortKey.compareUnsigned(alpha, additive) < 0)
    }

    @Test
    fun sortKey_renderPassDominatesAllOtherFields() {
        val lowPassHighFields = key(0, BxrBlendMode.ADDITIVE, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFF)
        val highPassLowFields = key(1, BxrBlendMode.OPAQUE, 0, 0, 0, 0)
        assertTrue(BxrSortKey.compareUnsigned(lowPassHighFields, highPassLowFields) < 0)
    }

    @Test
    fun sortKey_blendModeDominatesMaterialAndMesh() {
        val opaqueHigh = key(0, BxrBlendMode.OPAQUE, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFF)
        val additiveLow = key(0, BxrBlendMode.ADDITIVE, 0, 0, 0, 0)
        assertTrue(BxrSortKey.compareUnsigned(opaqueHigh, additiveLow) < 0)
    }

    @Test
    fun sortKey_materialDominatesMesh() {
        val lowMaterial = key(0, BxrBlendMode.OPAQUE, 1, 0xFFFF, 0xFFFF, 0xFFF)
        val highMaterial = key(0, BxrBlendMode.OPAQUE, 2, 0, 0, 0)
        assertTrue(BxrSortKey.compareUnsigned(lowMaterial, highMaterial) < 0)
    }

    @Test
    fun sortKey_meshDominatesDepth() {
        val lowMesh = key(0, BxrBlendMode.OPAQUE, 1, 1, 0xFFFF, 0xFFF)
        val highMesh = key(0, BxrBlendMode.OPAQUE, 1, 2, 0, 0)
        assertTrue(BxrSortKey.compareUnsigned(lowMesh, highMesh) < 0)
    }

    @Test
    fun sortKey_depthDominatesFlags() {
        val near = key(0, BxrBlendMode.OPAQUE, 1, 1, 100, 0xFFF)
        val far = key(0, BxrBlendMode.OPAQUE, 1, 1, 101, 0)
        assertTrue(BxrSortKey.compareUnsigned(near, far) < 0)
    }

    @Test
    fun sortKey_groupIgnoresDepthAndFlags() {
        val a = key(2, BxrBlendMode.ADDITIVE, 42, 7, 0, 0)
        val b = key(2, BxrBlendMode.ADDITIVE, 42, 7, 0xFFFF, 0xFFF)
        assertEquals(BxrSortKey.group(a), BxrSortKey.group(b))
    }

    @Test
    fun sortKey_groupSeparatesAllGroupingFields() {
        val base = key(0, BxrBlendMode.OPAQUE, 1, 1, 0)
        assertTrue(BxrSortKey.group(base) != BxrSortKey.group(key(1, BxrBlendMode.OPAQUE, 1, 1, 0)))
        assertTrue(BxrSortKey.group(base) != BxrSortKey.group(key(0, BxrBlendMode.ALPHA_BLEND, 1, 1, 0)))
        assertTrue(BxrSortKey.group(base) != BxrSortKey.group(key(0, BxrBlendMode.OPAQUE, 2, 1, 0)))
        assertTrue(BxrSortKey.group(base) != BxrSortKey.group(key(0, BxrBlendMode.OPAQUE, 1, 2, 0)))
    }

    // --- Scheduler construction / empty state ---

    @Test
    fun scheduler_defaultsMatchCppFixedCapacities() {
        val scheduler = MeshBatchScheduler()
        assertEquals(1024, scheduler.maxInstances)
        assertEquals(128, scheduler.maxBatches)
        assertEquals(0, scheduler.instanceCount)
        assertEquals(0, scheduler.batchCount)
    }

    @Test
    fun scheduler_rejectsInvalidCapacities() {
        assertThrows(IllegalArgumentException::class.java) {
            MeshBatchScheduler(maxInstances = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MeshBatchScheduler(maxBatches = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MeshBatchScheduler(maxInstances = -4, maxBatches = -2)
        }
    }

    @Test
    fun scheduler_emptyBuildProducesZeroSummary() {
        val scheduler = MeshBatchScheduler()
        val summary = scheduler.buildBatches()
        assertEquals(0, summary.submissionAttempts)
        assertEquals(0, summary.instanceCount)
        assertEquals(0, summary.rejectedInstanceCount)
        assertEquals(0, summary.drawBatchCount)
        assertEquals(0, summary.totalBatchRunCount)
        assertEquals(0, summary.batchOverflowCount)
        assertEquals(0, summary.opaqueInstanceCount)
        assertEquals(0, summary.transparentInstanceCount)
        assertEquals(0, summary.opaqueBatchCount)
        assertEquals(0, summary.transparentBatchCount)
        assertEquals(0f, summary.drawCallReductionRatio, 0f)
        assertEquals(0, summary.naiveDrawCallCount)
        assertEquals(0, summary.drawCallsSaved)
        assertEquals(0f, summary.averageInstancesPerBatch, 0f)
        assertFalse(summary.overflowed)
        assertTrue(summary.isEmpty)
        assertEquals(summary, scheduler.summary)
    }

    // --- Coalescing ---

    @Test
    fun scheduler_singleInstanceProducesOneBatch() {
        val scheduler = MeshBatchScheduler()
        assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 3, 5, 100, 0, 77))
        val summary = scheduler.buildBatches()
        assertEquals(1, summary.instanceCount)
        assertEquals(1, summary.drawBatchCount)
        assertEquals(0f, summary.drawCallReductionRatio, 0f)
        assertEquals(1, summary.opaqueInstanceCount)
        assertEquals(1, summary.opaqueBatchCount)
        assertEquals(0, summary.transparentBatchCount)
        assertEquals(0, scheduler.batchFirstInstance(0))
        assertEquals(1, scheduler.batchInstanceCount(0))
        assertEquals(5, scheduler.batchMeshId(0))
        assertEquals(3, scheduler.batchMaterialId(0))
        assertEquals(BxrBlendMode.OPAQUE, scheduler.batchBlendMode(0))
        assertEquals(0, scheduler.batchRenderPass(0))
    }

    @Test
    fun scheduler_coalescesIdenticalGroup() {
        val scheduler = MeshBatchScheduler()
        repeat(5) { index ->
            assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 100 + index, 0, index))
        }
        val summary = scheduler.buildBatches()
        assertEquals(5, summary.instanceCount)
        assertEquals(1, summary.drawBatchCount)
        assertEquals(5, scheduler.batchInstanceCount(0))
        assertEquals(0.8f, summary.drawCallReductionRatio, 1e-6f)
    }

    @Test
    fun scheduler_coalescesAcrossDepthsAndFlags() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 10, 1)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 500, 7)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 250, 0xFFF)
        val summary = scheduler.buildBatches()
        assertEquals(1, summary.drawBatchCount)
        assertEquals(3, summary.opaqueInstanceCount)
    }

    @Test
    fun scheduler_separatesDifferentMesh() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 10)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 5, 10)
        val summary = scheduler.buildBatches()
        assertEquals(2, summary.drawBatchCount)
        assertEquals(2, summary.opaqueBatchCount)
        assertEquals(4, scheduler.batchMeshId(0))
        assertEquals(5, scheduler.batchMeshId(1))
    }

    @Test
    fun scheduler_separatesDifferentMaterial() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 10)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 3, 4, 10)
        val summary = scheduler.buildBatches()
        assertEquals(2, summary.drawBatchCount)
        assertEquals(2, scheduler.batchMaterialId(0))
        assertEquals(3, scheduler.batchMaterialId(1))
    }

    @Test
    fun scheduler_separatesDifferentBlendModes() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 10)
        scheduler.submitInstance(0, BxrBlendMode.ALPHA_BLEND, 2, 4, 10)
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 2, 4, 10)
        val summary = scheduler.buildBatches()
        assertEquals(3, summary.drawBatchCount)
        assertEquals(1, summary.opaqueBatchCount)
        assertEquals(2, summary.transparentBatchCount)
        assertEquals(1, summary.opaqueInstanceCount)
        assertEquals(2, summary.transparentInstanceCount)
        assertEquals(BxrBlendMode.OPAQUE, scheduler.batchBlendMode(0))
        assertEquals(BxrBlendMode.ALPHA_BLEND, scheduler.batchBlendMode(1))
        assertEquals(BxrBlendMode.ADDITIVE, scheduler.batchBlendMode(2))
    }

    @Test
    fun scheduler_separatesDifferentRenderPasses() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(1, BxrBlendMode.OPAQUE, 2, 4, 10)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 2, 4, 10)
        scheduler.submitInstance(1, BxrBlendMode.OPAQUE, 2, 4, 20)
        val summary = scheduler.buildBatches()
        assertEquals(2, summary.drawBatchCount)
        assertEquals(0, scheduler.batchRenderPass(0))
        assertEquals(1, scheduler.batchRenderPass(1))
        assertEquals(1, scheduler.batchInstanceCount(0))
        assertEquals(2, scheduler.batchInstanceCount(1))
    }

    // --- Ordering ---

    @Test
    fun scheduler_ordersOpaqueInstancesFrontToBack() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 0, 1, 900, 0, 90)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 0, 1, 100, 0, 10)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 0, 1, 500, 0, 50)
        scheduler.buildBatches()
        assertEquals(10, scheduler.sortedPayloadAt(0))
        assertEquals(50, scheduler.sortedPayloadAt(1))
        assertEquals(90, scheduler.sortedPayloadAt(2))
    }

    @Test
    fun scheduler_ordersAdditiveInstancesBackToFront() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 0, 1, 100, 0, 10)
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 0, 1, 900, 0, 90)
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 0, 1, 500, 0, 50)
        scheduler.buildBatches()
        assertEquals(90, scheduler.sortedPayloadAt(0))
        assertEquals(50, scheduler.sortedPayloadAt(1))
        assertEquals(10, scheduler.sortedPayloadAt(2))
    }

    @Test
    fun scheduler_ordersAlphaInstancesBackToFront() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.ALPHA_BLEND, 0, 1, 0, 0, 1)
        scheduler.submitInstance(0, BxrBlendMode.ALPHA_BLEND, 0, 1, 0xFFFF, 0, 2)
        scheduler.submitInstance(0, BxrBlendMode.ALPHA_BLEND, 0, 1, 0x8000, 0, 3)
        scheduler.buildBatches()
        assertEquals(2, scheduler.sortedPayloadAt(0))
        assertEquals(3, scheduler.sortedPayloadAt(1))
        assertEquals(1, scheduler.sortedPayloadAt(2))
    }

    @Test
    fun scheduler_ordersOpaqueThenAlphaThenAdditive() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 0, 1, 1, 0, 3)
        scheduler.submitInstance(0, BxrBlendMode.ALPHA_BLEND, 0, 1, 1, 0, 2)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 0, 1, 1, 0, 1)
        scheduler.buildBatches()
        assertEquals(1, scheduler.sortedPayloadAt(0))
        assertEquals(2, scheduler.sortedPayloadAt(1))
        assertEquals(3, scheduler.sortedPayloadAt(2))
    }

    @Test
    fun scheduler_ordersRenderPassesAscending() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(3, BxrBlendMode.OPAQUE, 0, 1, 1, 0, 3)
        scheduler.submitInstance(2, BxrBlendMode.OPAQUE, 0, 1, 1, 0, 2)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 0, 1, 1, 0, 0)
        scheduler.submitInstance(1, BxrBlendMode.OPAQUE, 0, 1, 1, 0, 1)
        scheduler.buildBatches()
        assertEquals(0, scheduler.sortedPayloadAt(0))
        assertEquals(1, scheduler.sortedPayloadAt(1))
        assertEquals(2, scheduler.sortedPayloadAt(2))
        assertEquals(3, scheduler.sortedPayloadAt(3))
        assertEquals(4, scheduler.batchCount)
    }

    @Test
    fun scheduler_preservesPayloadsThroughSorting() {
        val scheduler = MeshBatchScheduler()
        val payloads = IntArray(32) { 1000 - it * 7 }
        for (i in payloads.indices) {
            scheduler.submitInstance(i % 4, BxrBlendMode.OPAQUE, i % 3, i % 5, (i * 997) % 65536, 0, payloads[i])
        }
        scheduler.buildBatches()
        val seen = BooleanArray(32)
        for (i in 0 until 32) {
            val payload = scheduler.sortedPayloadAt(i)
            val original = payloads.indexOf(payload)
            assertTrue("payload $payload should be unique", original >= 0 && !seen[original])
            seen[original] = true
        }
        assertTrue(seen.all { it })
    }

    @Test
    fun scheduler_tieBreaksEqualKeysBySubmissionOrder() {
        val scheduler = MeshBatchScheduler()
        for (i in 0 until 4) {
            scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 300, 0, 50 + i)
        }
        scheduler.buildBatches()
        assertEquals(50, scheduler.sortedPayloadAt(0))
        assertEquals(51, scheduler.sortedPayloadAt(1))
        assertEquals(52, scheduler.sortedPayloadAt(2))
        assertEquals(53, scheduler.sortedPayloadAt(3))
        assertEquals(0, scheduler.sortedOrdinalAt(0))
        assertEquals(3, scheduler.sortedOrdinalAt(3))
    }

    // --- Reset / overflow / telemetry ---

    @Test
    fun scheduler_resetClearsAllStateAndAllowsReuse() {
        val scheduler = MeshBatchScheduler(maxInstances = 4, maxBatches = 2)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 10)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 3, 10)
        scheduler.buildBatches()
        assertEquals(2, scheduler.instanceCount)
        assertEquals(2, scheduler.batchCount)

        scheduler.reset()
        assertEquals(0, scheduler.instanceCount)
        assertEquals(0, scheduler.batchCount)
        assertEquals(0, scheduler.submissionAttempts)
        assertEquals(0, scheduler.rejectedInstanceCount)
        assertEquals(0, scheduler.totalBatchRunCount)
        assertEquals(0, scheduler.batchOverflowCount)
        assertEquals(0, scheduler.opaqueInstanceCount)
        assertEquals(0, scheduler.transparentInstanceCount)
        assertEquals(0, scheduler.opaqueBatchCount)
        assertEquals(0, scheduler.transparentBatchCount)
        assertEquals(0f, scheduler.drawCallReductionRatio, 0f)
        assertEquals(BatchScheduleSummary(), scheduler.summary)

        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 9, 8, 10, 0, 3)
        val summary = scheduler.buildBatches()
        assertEquals(1, summary.submissionAttempts)
        assertEquals(1, summary.drawBatchCount)
        assertEquals(3, scheduler.sortedPayloadAt(0))
        assertEquals(0, scheduler.sortedOrdinalAt(0))
    }

    @Test
    fun scheduler_rejectsInstancesBeyondCapacity() {
        val scheduler = MeshBatchScheduler(maxInstances = 3, maxBatches = 4)
        assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 10, 0, 1))
        assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 10, 0, 2))
        assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 3, 10, 0, 3))
        assertFalse(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 4, 10, 0, 4))
        assertFalse(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 5, 10, 0, 5))
        assertEquals(5, scheduler.submissionAttempts)
        assertEquals(2, scheduler.rejectedInstanceCount)
        assertEquals(3, scheduler.instanceCount)
        val summary = scheduler.buildBatches()
        assertEquals(3, summary.instanceCount)
        assertEquals(2, summary.rejectedInstanceCount)
        assertEquals(3, summary.drawBatchCount)
        assertTrue(summary.overflowed)
    }

    @Test
    fun scheduler_exactCapacityFillsWithoutRejection() {
        val scheduler = MeshBatchScheduler(maxInstances = 8, maxBatches = 2)
        for (i in 0 until 8) {
            assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, i * 100, 0, i))
        }
        val summary = scheduler.buildBatches()
        assertEquals(8, summary.instanceCount)
        assertEquals(0, summary.rejectedInstanceCount)
        assertEquals(1, summary.drawBatchCount)
        assertFalse(summary.overflowed)
    }

    @Test
    fun scheduler_batchOverflowTruncatesStoredBatchesAndCountsOverflow() {
        val scheduler = MeshBatchScheduler(maxInstances = 8, maxBatches = 2)
        for (i in 0 until 5) {
            assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, i + 1, 100, 0, i))
        }
        val summary = scheduler.buildBatches()
        assertEquals(5, summary.instanceCount)
        assertEquals(2, summary.drawBatchCount)
        assertEquals(5, summary.totalBatchRunCount)
        assertEquals(3, summary.batchOverflowCount)
        assertEquals(2, summary.opaqueBatchCount)
        assertEquals(5, summary.opaqueInstanceCount)
        assertEquals(0.6f, summary.drawCallReductionRatio, 1e-6f)
        assertTrue(summary.overflowed)
        assertEquals(2, scheduler.batchCount)
        assertEquals(1, scheduler.batchMeshId(0))
        assertEquals(2, scheduler.batchMeshId(1))
    }

    @Test
    fun scheduler_coalescesMixedSubmissionOrder() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 10, 400, 0, 1)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 11, 100, 0, 2)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 10, 100, 0, 3)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 11, 400, 0, 4)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 10, 250, 0, 5)
        val summary = scheduler.buildBatches()
        assertEquals(5, summary.instanceCount)
        assertEquals(2, summary.drawBatchCount)
        assertEquals(10, scheduler.batchMeshId(0))
        assertEquals(0, scheduler.batchFirstInstance(0))
        assertEquals(3, scheduler.batchInstanceCount(0))
        assertEquals(11, scheduler.batchMeshId(1))
        assertEquals(3, scheduler.batchFirstInstance(1))
        assertEquals(2, scheduler.batchInstanceCount(1))
        // Mesh 10 front-to-back payloads: 3 (100), 5 (250), 1 (400).
        assertEquals(3, scheduler.sortedPayloadAt(0))
        assertEquals(5, scheduler.sortedPayloadAt(1))
        assertEquals(1, scheduler.sortedPayloadAt(2))
    }

    @Test
    fun scheduler_computesDrawCallReductionRatio() {
        val scheduler = MeshBatchScheduler()
        // 6 instances in 2 batches -> 1 - 2/6 = 2/3.
        for (i in 0 until 3) {
            scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, i * 1000)
            scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, i * 1000)
        }
        val summary = scheduler.buildBatches()
        assertEquals(6, summary.instanceCount)
        assertEquals(2, summary.drawBatchCount)
        assertEquals(2f / 3f, summary.drawCallReductionRatio, 1e-6f)
        assertEquals(2f / 3f, scheduler.drawCallReductionRatio, 1e-6f)
        assertEquals(4, summary.drawCallsSaved)
        assertEquals(3f, summary.averageInstancesPerBatch, 1e-6f)
        assertEquals(6, summary.naiveDrawCallCount)
    }

    @Test
    fun scheduler_summaryHelpersComputeAveragesAndSavings() {
        val scheduler = MeshBatchScheduler()
        for (i in 0 until 4) {
            scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, i)
        }
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 1, 1, 0)
        val summary = scheduler.buildBatches()
        assertEquals(5, summary.instanceCount)
        assertEquals(2, summary.drawBatchCount)
        assertEquals(3, summary.drawCallsSaved)
        assertEquals(2.5f, summary.averageInstancesPerBatch, 1e-6f)
        assertEquals(0.6f, summary.drawCallReductionRatio, 1e-6f)
        assertFalse(summary.isEmpty)
        assertFalse(summary.overflowed)
    }

    @Test
    fun scheduler_summaryOverflowedFlagCoversBothOverflowTypes() {
        val instanceOverflow = MeshBatchScheduler(maxInstances = 1, maxBatches = 4)
        instanceOverflow.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 0)
        instanceOverflow.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 0)
        assertTrue(instanceOverflow.buildBatches().overflowed)

        val batchOverflow = MeshBatchScheduler(maxInstances = 4, maxBatches = 1)
        batchOverflow.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 0)
        batchOverflow.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 0)
        assertTrue(batchOverflow.buildBatches().overflowed)
    }

    @Test
    fun scheduler_batchAccessorsExposeBatchData() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(2, BxrBlendMode.ADDITIVE, 77, 88, 400, 0, 1)
        scheduler.submitInstance(2, BxrBlendMode.ADDITIVE, 77, 88, 100, 0, 2)
        scheduler.buildBatches()
        assertEquals(2, scheduler.batchRenderPass(0))
        assertEquals(88, scheduler.batchMeshId(0))
        assertEquals(77, scheduler.batchMaterialId(0))
        assertEquals(BxrBlendMode.ADDITIVE, scheduler.batchBlendMode(0))
        assertEquals(BxrBlendMode.ADDITIVE.code, scheduler.batchBlendModeCode(0))
        assertEquals(0, scheduler.batchFirstInstance(0))
        assertEquals(2, scheduler.batchInstanceCount(0))
        // Back-to-front: far (payload 1, depth 400) first.
        assertEquals(1, scheduler.sortedPayloadAt(0))
        assertEquals(2, scheduler.sortedPayloadAt(1))
    }

    @Test
    fun scheduler_batchAtMaterializesFullRecord() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(1, BxrBlendMode.ALPHA_BLEND, 12, 34, 500, 0, 5)
        scheduler.submitInstance(1, BxrBlendMode.ALPHA_BLEND, 12, 34, 200, 0, 6)
        scheduler.buildBatches()
        val batch = scheduler.batchAt(0)
        assertEquals(BxrDrawBatch(34, 12, BxrBlendMode.ALPHA_BLEND, 0, 2, 1), batch)
        assertEquals(34, batch.meshId)
        assertEquals(12, batch.materialId)
        assertEquals(BxrBlendMode.ALPHA_BLEND, batch.blendMode)
        assertEquals(0, batch.firstInstance)
        assertEquals(2, batch.instanceCount)
        assertEquals(1, batch.renderPass)
    }

    @Test
    fun scheduler_accessorsThrowOnOutOfBounds() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 10)
        scheduler.buildBatches()
        assertThrows(IndexOutOfBoundsException::class.java) { scheduler.batchMeshId(-1) }
        assertThrows(IndexOutOfBoundsException::class.java) { scheduler.batchMeshId(1) }
        assertThrows(IndexOutOfBoundsException::class.java) { scheduler.batchAt(1) }
        assertThrows(IndexOutOfBoundsException::class.java) { scheduler.sortedPayloadAt(-1) }
        assertThrows(IndexOutOfBoundsException::class.java) { scheduler.sortedPayloadAt(1) }
        assertThrows(IndexOutOfBoundsException::class.java) { scheduler.sortedSortKeyAt(1) }
        assertThrows(IndexOutOfBoundsException::class.java) { scheduler.sortedOrdinalAt(1) }
    }

    @Test
    fun scheduler_repeatedBuildIsIdempotent() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 300, 0, 1)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 100, 0, 2)
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 1, 2, 100, 0, 3)
        val first = scheduler.buildBatches()
        val second = scheduler.buildBatches()
        assertEquals(first, second)
        assertEquals(2, scheduler.batchCount)
        assertEquals(2, scheduler.sortedPayloadAt(0))
        assertEquals(1, scheduler.sortedPayloadAt(1))
        assertEquals(3, scheduler.sortedPayloadAt(2))
    }

    @Test
    fun scheduler_submitRawKeyOverloadMatchesFieldOverload() {
        val a = MeshBatchScheduler()
        val b = MeshBatchScheduler()
        val raw = key(1, BxrBlendMode.ADDITIVE, 9, 8, 1234, 0x77)
        assertTrue(a.submitInstance(1, BxrBlendMode.ADDITIVE, 9, 8, 1234, 0x77, 42))
        assertTrue(b.submitInstance(raw, 42))
        val sa = a.buildBatches()
        val sb = b.buildBatches()
        assertEquals(sa, sb)
        assertEquals(a.sortedSortKeyAt(0), b.sortedSortKeyAt(0))
        assertEquals(raw, a.sortedSortKeyAt(0))
        assertEquals(42, b.sortedPayloadAt(0))
    }

    @Test
    fun scheduler_handlesMaxCapacityDefaultScheduler() {
        val scheduler = MeshBatchScheduler()
        for (i in 0 until 1024) {
            assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, i * 64, 0, i))
        }
        assertFalse(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 0, 0, 9999))
        val summary = scheduler.buildBatches()
        assertEquals(1024, summary.instanceCount)
        assertEquals(1, summary.drawBatchCount)
        assertEquals(1, summary.rejectedInstanceCount)
        assertEquals(1f - 1f / 1024f, summary.drawCallReductionRatio, 1e-6f)
        assertEquals(0, scheduler.sortedPayloadAt(0))
        assertEquals(1023, scheduler.sortedPayloadAt(1023))
    }

    @Test
    fun scheduler_truncatesBatchesAtDefaultBatchLimit() {
        val scheduler = MeshBatchScheduler()
        for (i in 0 until 1024) {
            assertTrue(scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, i, 0, 0, i))
        }
        val summary = scheduler.buildBatches()
        assertEquals(1024, summary.instanceCount)
        assertEquals(128, summary.drawBatchCount)
        assertEquals(1024, summary.totalBatchRunCount)
        assertEquals(896, summary.batchOverflowCount)
        assertEquals(1f - 128f / 1024f, summary.drawCallReductionRatio, 1e-6f)
        assertTrue(summary.overflowed)
        assertEquals(128, scheduler.batchCount)
        assertEquals(127, scheduler.batchMeshId(127))
    }

    @Test
    fun scheduler_mixedTransparentCountsTelemetry() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 100)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 2, 100)
        scheduler.submitInstance(0, BxrBlendMode.ALPHA_BLEND, 2, 3, 100)
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 3, 4, 100)
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 3, 4, 200)
        scheduler.submitInstance(0, BxrBlendMode.ADDITIVE, 3, 4, 300)
        val summary = scheduler.buildBatches()
        assertEquals(6, summary.instanceCount)
        assertEquals(4, summary.drawBatchCount)
        assertEquals(2, summary.opaqueInstanceCount)
        assertEquals(4, summary.transparentInstanceCount)
        assertEquals(2, summary.opaqueBatchCount)
        assertEquals(2, summary.transparentBatchCount)
        assertEquals(1f - 4f / 6f, summary.drawCallReductionRatio, 1e-6f)
    }

    @Test
    fun scheduler_payloadCanBeNegativeAndArbitrary() {
        val scheduler = MeshBatchScheduler()
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 300, 0, Int.MIN_VALUE)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 100, 0, Int.MAX_VALUE)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 1, 1, 200, 0, -1)
        scheduler.buildBatches()
        assertEquals(Int.MAX_VALUE, scheduler.sortedPayloadAt(0))
        assertEquals(-1, scheduler.sortedPayloadAt(1))
        assertEquals(Int.MIN_VALUE, scheduler.sortedPayloadAt(2))
    }

    @Test
    fun scheduler_largeDepthValuesMaskedOnFieldOverload() {
        val scheduler = MeshBatchScheduler()
        // 70000 & 0xFFFF = 4464, negative renderPass 5 & 3 = 1, flags 0x1ABCD & 0xFFF = 0xBCD.
        scheduler.submitInstance(5, BxrBlendMode.OPAQUE, 0x1F0F0, 0x1ABCD, 70000, 0x1ABCD)
        scheduler.buildBatches()
        val unpacked = BxrSortKey.unpack(scheduler.sortedSortKeyAt(0))
        assertEquals(1, unpacked.renderPass)
        assertEquals(0xF0F0, unpacked.materialId)
        assertEquals(0xABCD, unpacked.meshId)
        assertEquals(4464, unpacked.depthQuantized)
        assertEquals(0xBCD, unpacked.flags)
    }

    @Test
    fun scheduler_unpackedKeyMatchesCppReferenceVectors() {
        val scheduler = MeshBatchScheduler()
        assertEquals(
            key(1, BxrBlendMode.OPAQUE, 0x1234, 0xABCD, 0x0F0F, 0x05A),
            0x41234ABCD0F0F05AL,
        )
        scheduler.submitInstance(1, BxrBlendMode.OPAQUE, 0x1234, 0xABCD, 0x0F0F, 0x05A, 1)
        scheduler.submitInstance(2, BxrBlendMode.ADDITIVE, 0x1234, 0xABCD, 0x0F0F, 0x05A, 2)
        scheduler.submitInstance(3, BxrBlendMode.ALPHA_BLEND, 0xFFFF, 0, 0, 0xFFF, 3)
        scheduler.submitInstance(0, BxrBlendMode.OPAQUE, 0, 1, 0xFFFF, 0, 4)
        scheduler.buildBatches()
        assertEquals(0x1FFFF000L, scheduler.sortedSortKeyAt(0))
        assertEquals(0x41234ABCD0F0F05AL, scheduler.sortedSortKeyAt(1))
        assertEquals(Long.MIN_VALUE or 0x21234ABCDF0F005AL, scheduler.sortedSortKeyAt(2))
        assertEquals(Long.MIN_VALUE or 0x5FFFF0000FFFFFFFL, scheduler.sortedSortKeyAt(3))
        assertEquals(4, scheduler.batchCount)
        // Different render passes dominate despite mesh/material differences.
        assertEquals(4, scheduler.sortedPayloadAt(0))
        assertEquals(1, scheduler.sortedPayloadAt(1))
        assertEquals(2, scheduler.sortedPayloadAt(2))
        assertEquals(3, scheduler.sortedPayloadAt(3))
    }
}
