package com.bloodaura.bloodxr.perf

/**
 * 64-bit packed render key shared bit-for-bit with C++20
 * `bxr_mesh_batcher.hpp`:
 *
 * ```
 * [renderPass:2 | blendMode:2 | materialId:16 | meshId:16 | depthQuantized:16 | flags:12]
 *  63       62   61       60 59             44 43          28 27                 12 11        0
 * ```
 *
 * Ascending unsigned key order yields render passes in order, opaque before
 * transparent, identical material/mesh state contiguous, opaque depth
 * front-to-back (early-Z) and alpha/additive depth back-to-front.
 */
enum class BxrBlendMode(val code: Int) {
    OPAQUE(0),
    ALPHA_BLEND(1),
    ADDITIVE(2),
    RESERVED(3);

    val isTransparent: Boolean get() = this != OPAQUE

    companion object {
        fun fromCode(code: Int): BxrBlendMode = when (code and 0x3) {
            0 -> OPAQUE
            1 -> ALPHA_BLEND
            2 -> ADDITIVE
            else -> RESERVED
        }
    }
}

/** Logical fields decoded from a packed 64-bit sort key. */
data class BxrSortKeyFields(
    val renderPass: Int,
    val blendMode: BxrBlendMode,
    val materialId: Int,
    val meshId: Int,
    val depthQuantized: Int,
    val flags: Int,
)

/** Bit-exact Kotlin mirror of the C++20 `pack_sort_key` / `unpack_sort_key`. */
object BxrSortKey {
    const val RENDER_PASS_SHIFT = 62
    const val BLEND_MODE_SHIFT = 60
    const val MATERIAL_ID_SHIFT = 44
    const val MESH_ID_SHIFT = 28
    const val DEPTH_SHIFT = 12
    const val FLAGS_SHIFT = 0

    const val RENDER_PASS_MASK = 0x3
    const val BLEND_MODE_MASK = 0x3
    const val MATERIAL_ID_MASK = 0xFFFF
    const val MESH_ID_MASK = 0xFFFF
    const val DEPTH_MASK = 0xFFFF
    const val FLAGS_MASK = 0x0FFF

    const val MAX_DEPTH = 0xFFFF
    const val MAX_FLAGS = 0x0FFF

    /** Bits [63:28] identify a coalescable (renderPass, blend, material, mesh) group. */
    const val GROUP_SHIFT = 28

    /**
     * Packs logical fields into a 64-bit key. Transparent blend modes store the
     * complement of [depthQuantized] in the depth field so ascending unsigned
     * order sorts them back-to-front. Out-of-range fields are masked.
     */
    fun pack(
        renderPass: Int,
        blendMode: BxrBlendMode,
        materialId: Int,
        meshId: Int,
        depthQuantized: Int,
        flags: Int = 0,
    ): Long {
        val rp = renderPass and RENDER_PASS_MASK
        val bm = blendMode.code and BLEND_MODE_MASK
        val material = materialId and MATERIAL_ID_MASK
        val mesh = meshId and MESH_ID_MASK
        val depth = depthQuantized and DEPTH_MASK
        val flagBits = flags and FLAGS_MASK
        val storedDepth = if (bm == BxrBlendMode.OPAQUE.code) depth else (MAX_DEPTH - depth)
        return (rp.toLong() shl RENDER_PASS_SHIFT) or
            (bm.toLong() shl BLEND_MODE_SHIFT) or
            (material.toLong() shl MATERIAL_ID_SHIFT) or
            (mesh.toLong() shl MESH_ID_SHIFT) or
            (storedDepth.toLong() shl DEPTH_SHIFT) or
            flagBits.toLong()
    }

    /** Unpacks all logical fields; depth is un-complemented for transparent modes. */
    fun unpack(key: Long): BxrSortKeyFields = BxrSortKeyFields(
        renderPass = renderPass(key),
        blendMode = blendMode(key),
        materialId = materialId(key),
        meshId = meshId(key),
        depthQuantized = depthQuantized(key),
        flags = flags(key),
    )

    fun renderPass(key: Long): Int =
        ((key ushr RENDER_PASS_SHIFT) and RENDER_PASS_MASK.toLong()).toInt()

    fun blendModeCode(key: Long): Int =
        ((key ushr BLEND_MODE_SHIFT) and BLEND_MODE_MASK.toLong()).toInt()

    fun blendMode(key: Long): BxrBlendMode = BxrBlendMode.fromCode(blendModeCode(key))

    fun materialId(key: Long): Int =
        ((key ushr MATERIAL_ID_SHIFT) and MATERIAL_ID_MASK.toLong()).toInt()

    fun meshId(key: Long): Int =
        ((key ushr MESH_ID_SHIFT) and MESH_ID_MASK.toLong()).toInt()

    /** Raw on-key depth bits [27:12] without un-complementing. */
    fun encodedDepth(key: Long): Int =
        ((key ushr DEPTH_SHIFT) and DEPTH_MASK.toLong()).toInt()

    /** Logical depth, 0 = near, 65535 = far. */
    fun depthQuantized(key: Long): Int {
        val encoded = encodedDepth(key)
        return if (blendModeCode(key) == BxrBlendMode.OPAQUE.code) {
            encoded
        } else {
            MAX_DEPTH - encoded
        }
    }

    fun flags(key: Long): Int = (key and FLAGS_MASK.toLong()).toInt()

    fun group(key: Long): Long = key ushr GROUP_SHIFT

    /** Unsigned ascending comparison of two packed keys. */
    fun compareUnsigned(a: Long, b: Long): Int {
        if (a == b) return 0
        // Flipping the sign bit maps unsigned order onto signed order.
        return if ((a xor Long.MIN_VALUE) < (b xor Long.MIN_VALUE)) -1 else 1
    }

    /** Quantizes normalized linear depth [0, 1] to 16 bits; NaN maps to far. */
    fun quantizeDepth(normalizedDepth: Float): Int {
        if (normalizedDepth.isNaN()) return MAX_DEPTH
        if (normalizedDepth <= 0f) return 0
        if (normalizedDepth >= 1f) return MAX_DEPTH
        return (normalizedDepth * 65535f + 0.5f).toInt().coerceIn(0, MAX_DEPTH)
    }

    fun dequantizeDepth(depthQuantized: Int): Float =
        (depthQuantized and DEPTH_MASK) * (1f / 65535f)
}

/** Compact instanced draw record materialized for callers/tests (not per-frame hot path). */
data class BxrDrawBatch(
    val meshId: Int,
    val materialId: Int,
    val blendMode: BxrBlendMode,
    val firstInstance: Int,
    val instanceCount: Int,
    val renderPass: Int = 0,
)

/** Per-frame telemetry returned by [MeshBatchScheduler.buildBatches]. */
data class BatchScheduleSummary(
    val submissionAttempts: Int = 0,
    val instanceCount: Int = 0,
    val rejectedInstanceCount: Int = 0,
    val drawBatchCount: Int = 0,
    val totalBatchRunCount: Int = 0,
    val batchOverflowCount: Int = 0,
    val opaqueInstanceCount: Int = 0,
    val transparentInstanceCount: Int = 0,
    val opaqueBatchCount: Int = 0,
    val transparentBatchCount: Int = 0,
    val drawCallReductionRatio: Float = 0f,
) {
    /** Unbatched baseline: one indexed draw call per submitted instance. */
    val naiveDrawCallCount: Int get() = instanceCount

    /** Draw calls eliminated versus [naiveDrawCallCount]. */
    val drawCallsSaved: Int get() = instanceCount - drawBatchCount

    val averageInstancesPerBatch: Float
        get() = if (drawBatchCount == 0) 0f else instanceCount.toFloat() / drawBatchCount

    val overflowed: Boolean
        get() = rejectedInstanceCount > 0 || batchOverflowCount > 0

    val isEmpty: Boolean get() = instanceCount == 0
}

/**
 * Allocation-free primitive-array instanced mesh batcher mirroring C++20
 * [bloodxr::perf::BxrMeshBatcher]. Storage is fixed and preallocated; each
 * frame calls [reset], [submitInstance] for every visible instance, then
 * [buildBatches] to heapsort by unsigned 64-bit key and coalesce contiguous
 * draw groups. Only [buildBatches] allocates its single immutable summary.
 */
class MeshBatchScheduler(
    val maxInstances: Int = DEFAULT_MAX_INSTANCES,
    val maxBatches: Int = DEFAULT_MAX_BATCHES,
) {
    init {
        require(maxInstances > 0) { "maxInstances must be positive" }
        require(maxBatches > 0) { "maxBatches must be positive" }
    }

    private val instanceKeys = LongArray(maxInstances)
    private val instancePayloads = IntArray(maxInstances)
    private val instanceOrdinals = IntArray(maxInstances)

    private val batchMeshIds = IntArray(maxBatches)
    private val batchMaterialIds = IntArray(maxBatches)
    private val batchBlendCodes = IntArray(maxBatches)
    private val batchRenderPasses = IntArray(maxBatches)
    private val batchFirstInstances = IntArray(maxBatches)
    private val batchInstanceCounts = IntArray(maxBatches)

    private var nextOrdinal = 0

    private var lastSummary = BatchScheduleSummary()

    var instanceCount: Int = 0
        private set

    var batchCount: Int = 0
        private set

    var submissionAttempts: Int = 0
        private set

    var rejectedInstanceCount: Int = 0
        private set

    var totalBatchRunCount: Int = 0
        private set

    var batchOverflowCount: Int = 0
        private set

    var opaqueInstanceCount: Int = 0
        private set

    var transparentInstanceCount: Int = 0
        private set

    var opaqueBatchCount: Int = 0
        private set

    var transparentBatchCount: Int = 0
        private set

    var drawCallReductionRatio: Float = 0f
        private set

    val summary: BatchScheduleSummary get() = lastSummary

    /** Clears queued instances, built batches and all per-frame telemetry. */
    fun reset() {
        instanceCount = 0
        batchCount = 0
        nextOrdinal = 0
        submissionAttempts = 0
        rejectedInstanceCount = 0
        clearBatchStats()
        lastSummary = BatchScheduleSummary()
    }

    /**
     * Submits an instance described by logical fields; packs its sort key.
     * Returns false when the fixed instance capacity is full.
     */
    fun submitInstance(
        renderPass: Int,
        blendMode: BxrBlendMode,
        materialId: Int,
        meshId: Int,
        depthQuantized: Int,
        flags: Int = 0,
        payload: Int = 0,
    ): Boolean {
        submissionAttempts++
        val key = BxrSortKey.pack(
            renderPass = renderPass,
            blendMode = blendMode,
            materialId = materialId,
            meshId = meshId,
            depthQuantized = depthQuantized,
            flags = flags,
        )
        return appendInstance(key, payload)
    }

    /** Submits an instance whose sort key was packed by the caller. */
    fun submitInstance(sortKey: Long, payload: Int = 0): Boolean {
        submissionAttempts++
        return appendInstance(sortKey, payload)
    }

    /**
     * Heapsorts queued instances by unsigned 64-bit render key (tie-broken by
     * submission order) and coalesces contiguous draw groups into batches.
     * Returns this frame's [BatchScheduleSummary].
     */
    fun buildBatches(): BatchScheduleSummary {
        batchCount = 0
        clearBatchStats()
        sortInstances()

        var index = 0
        while (index < instanceCount) {
            val group = instanceKeys[index] ushr BxrSortKey.GROUP_SHIFT
            var end = index + 1
            while (end < instanceCount &&
                (instanceKeys[end] ushr BxrSortKey.GROUP_SHIFT) == group
            ) {
                end++
            }

            val key = instanceKeys[index]
            val blendCode = BxrSortKey.blendModeCode(key)
            val runLength = end - index
            val transparent = blendCode != BxrBlendMode.OPAQUE.code
            if (transparent) {
                transparentInstanceCount += runLength
            } else {
                opaqueInstanceCount += runLength
            }
            totalBatchRunCount++

            if (batchCount < maxBatches) {
                val batchIndex = batchCount
                batchMeshIds[batchIndex] = BxrSortKey.meshId(key)
                batchMaterialIds[batchIndex] = BxrSortKey.materialId(key)
                batchBlendCodes[batchIndex] = blendCode
                batchRenderPasses[batchIndex] = BxrSortKey.renderPass(key)
                batchFirstInstances[batchIndex] = index
                batchInstanceCounts[batchIndex] = runLength
                batchCount++
                if (transparent) {
                    transparentBatchCount++
                } else {
                    opaqueBatchCount++
                }
            } else {
                batchOverflowCount++
            }
            index = end
        }

        drawCallReductionRatio = if (instanceCount == 0) {
            0f
        } else {
            val ratio = 1.0 - batchCount.toDouble() / instanceCount.toDouble()
            ratio.toFloat().coerceIn(0f, 1f)
        }

        return BatchScheduleSummary(
            submissionAttempts = submissionAttempts,
            instanceCount = instanceCount,
            rejectedInstanceCount = rejectedInstanceCount,
            drawBatchCount = batchCount,
            totalBatchRunCount = totalBatchRunCount,
            batchOverflowCount = batchOverflowCount,
            opaqueInstanceCount = opaqueInstanceCount,
            transparentInstanceCount = transparentInstanceCount,
            opaqueBatchCount = opaqueBatchCount,
            transparentBatchCount = transparentBatchCount,
            drawCallReductionRatio = drawCallReductionRatio,
        ).also { lastSummary = it }
    }

    // --- Sorted instance accessors (primitive, allocation-free) ---

    fun sortedSortKeyAt(index: Int): Long {
        checkInstanceIndex(index)
        return instanceKeys[index]
    }

    fun sortedPayloadAt(index: Int): Int {
        checkInstanceIndex(index)
        return instancePayloads[index]
    }

    fun sortedOrdinalAt(index: Int): Int {
        checkInstanceIndex(index)
        return instanceOrdinals[index]
    }

    // --- Built batch accessors (primitive, allocation-free) ---

    fun batchMeshId(index: Int): Int {
        checkBatchIndex(index)
        return batchMeshIds[index]
    }

    fun batchMaterialId(index: Int): Int {
        checkBatchIndex(index)
        return batchMaterialIds[index]
    }

    fun batchBlendMode(index: Int): BxrBlendMode {
        checkBatchIndex(index)
        return BxrBlendMode.fromCode(batchBlendCodes[index])
    }

    fun batchBlendModeCode(index: Int): Int {
        checkBatchIndex(index)
        return batchBlendCodes[index]
    }

    fun batchRenderPass(index: Int): Int {
        checkBatchIndex(index)
        return batchRenderPasses[index]
    }

    fun batchFirstInstance(index: Int): Int {
        checkBatchIndex(index)
        return batchFirstInstances[index]
    }

    fun batchInstanceCount(index: Int): Int {
        checkBatchIndex(index)
        return batchInstanceCounts[index]
    }

    /** Materializes one batch record; intended for tests/telemetry, not hot path. */
    fun batchAt(index: Int): BxrDrawBatch {
        checkBatchIndex(index)
        return BxrDrawBatch(
            meshId = batchMeshIds[index],
            materialId = batchMaterialIds[index],
            blendMode = BxrBlendMode.fromCode(batchBlendCodes[index]),
            firstInstance = batchFirstInstances[index],
            instanceCount = batchInstanceCounts[index],
            renderPass = batchRenderPasses[index],
        )
    }

    private fun appendInstance(sortKey: Long, payload: Int): Boolean {
        if (instanceCount >= maxInstances) {
            rejectedInstanceCount++
            return false
        }
        val slot = instanceCount
        instanceKeys[slot] = sortKey
        instancePayloads[slot] = payload
        instanceOrdinals[slot] = nextOrdinal
        nextOrdinal++
        instanceCount++
        return true
    }

    private fun clearBatchStats() {
        totalBatchRunCount = 0
        batchOverflowCount = 0
        opaqueInstanceCount = 0
        transparentInstanceCount = 0
        opaqueBatchCount = 0
        transparentBatchCount = 0
        drawCallReductionRatio = 0f
    }

    private fun isLess(lhs: Int, rhs: Int): Boolean {
        val lhsKey = instanceKeys[lhs]
        val rhsKey = instanceKeys[rhs]
        if (lhsKey != rhsKey) {
            return BxrSortKey.compareUnsigned(lhsKey, rhsKey) < 0
        }
        return instanceOrdinals[lhs] < instanceOrdinals[rhs]
    }

    private fun swapInstances(a: Int, b: Int) {
        if (a == b) return
        val key = instanceKeys[a]
        instanceKeys[a] = instanceKeys[b]
        instanceKeys[b] = key

        val payload = instancePayloads[a]
        instancePayloads[a] = instancePayloads[b]
        instancePayloads[b] = payload

        val ordinal = instanceOrdinals[a]
        instanceOrdinals[a] = instanceOrdinals[b]
        instanceOrdinals[b] = ordinal
    }

    private fun siftDown(rootIn: Int, endExclusive: Int) {
        var root = rootIn
        while (true) {
            val left = root * 2 + 1
            if (left >= endExclusive) return
            var largest = root
            if (isLess(largest, left)) {
                largest = left
            }
            val right = left + 1
            if (right < endExclusive && isLess(largest, right)) {
                largest = right
            }
            if (largest == root) return
            swapInstances(root, largest)
            root = largest
        }
    }

    private fun sortInstances() {
        val count = instanceCount
        if (count <= 1) return
        var start = count / 2 - 1
        while (start >= 0) {
            siftDown(start, count)
            start--
        }
        var end = count - 1
        while (end > 0) {
            swapInstances(0, end)
            siftDown(0, end)
            end--
        }
    }

    private fun checkInstanceIndex(index: Int) {
        if (index < 0 || index >= instanceCount) {
            throw IndexOutOfBoundsException("instance index $index out of bounds for $instanceCount")
        }
    }

    private fun checkBatchIndex(index: Int) {
        if (index < 0 || index >= batchCount) {
            throw IndexOutOfBoundsException("batch index $index out of bounds for $batchCount")
        }
    }

    companion object {
        const val DEFAULT_MAX_INSTANCES = 1024
        const val DEFAULT_MAX_BATCHES = 128
    }
}
