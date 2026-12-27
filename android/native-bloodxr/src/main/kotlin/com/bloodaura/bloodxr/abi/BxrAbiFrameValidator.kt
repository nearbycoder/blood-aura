package com.bloodaura.bloodxr.abi

/**
 * bxr.abi v1 binary contract constants shared with `abi.h`.
 *
 * Instance layout detail: [INST_COLOR] at word 3 is a packed `unorm8x4` RGBA
 * word, not a float lane. It occupies the fourth slot before [INST_ROT] starts
 * at word 4, which is why the transform layout is 3+1+4+3+1 = 12 words.
 */
object BxrAbi {
    const val VERSION: Int = 1

    const val CFG_WORDS: Int = 16
    const val CFG_VERSION: Int = 0
    const val CFG_MAX_INSTANCES: Int = 1
    const val CFG_MAX_DRAWS: Int = 2
    const val CFG_MAX_EVENTS: Int = 3
    const val CFG_WANTS: Int = 4
    const val CFG_TARGET_HZ: Int = 5

    const val WANT_VR: Int = 1
    const val WANT_AR: Int = 2
    const val WANT_HANDS: Int = 4
    const val WANT_PLANES: Int = 8
    const val WANT_DEPTH: Int = 16
    const val WANT_LIGHT: Int = 32
    const val WANT_ANCHORS: Int = 64
    const val WANT_NO_MENU: Int = 128
    const val WANT_MENU_RIGHT: Int = 256
    const val WANT_RUN_ON: Int = 512
    const val KNOWN_WANTS_MASK: Int =
        WANT_VR or WANT_AR or WANT_HANDS or WANT_PLANES or WANT_DEPTH or
            WANT_LIGHT or WANT_ANCHORS or WANT_NO_MENU or WANT_MENU_RIGHT or
            WANT_RUN_ON

    const val MODE_FLAT: Int = 0
    const val MODE_VR: Int = 1
    const val MODE_AR: Int = 2

    const val BLEND_OPAQUE: Int = 0
    const val BLEND_ALPHA: Int = 1
    const val BLEND_ADDITIVE: Int = 2

    const val OUT_WORDS: Int = 32
    const val OUT_DRAWS: Int = 0
    const val OUT_INSTANCES: Int = 1
    const val OUT_EVENTS: Int = 2

    const val INSTANCE_STRIDE: Int = 12
    const val INST_POS: Int = 0
    const val INST_COLOR: Int = 3
    const val INST_ROT: Int = 4
    const val INST_SCALE: Int = 8
    const val INST_PARAM: Int = 11

    const val DRAW_STRIDE: Int = 4
    const val DRAW_MESH: Int = 0
    const val DRAW_MATERIAL: Int = 1
    const val DRAW_FIRST: Int = 2
    const val DRAW_COUNT: Int = 3

    const val EVENT_STRIDE: Int = 8
    const val ENV_WORDS: Int = 96
    const val ENV_SUN_DIR: Int = 0
    const val ENV_EXPOSURE: Int = 3
    const val ENV_FOG_END: Int = 11

    const val DEFAULT_MAX_INSTANCES: Int = 4096
    const val DEFAULT_MAX_DRAWS: Int = 512
    const val DEFAULT_MAX_EVENTS: Int = 128
    const val DEFAULT_TARGET_HZ: Int = 120
    const val MAX_INSTANCES_CAP: Int = 65536
    const val MAX_DRAWS_CAP: Int = 16384
    const val MAX_EVENTS_CAP: Int = 4096
    const val DEFAULT_QUARANTINE_THRESHOLD: Int = 3

    fun isSupportedTargetHz(hz: Int): Boolean = hz == 72 || hz == 90 || hz == 120

    /** Safe replacement for a non-finite environment word; colors fall back to black. */
    fun environmentFallback(index: Int): Float = when (index) {
        ENV_SUN_DIR + 1 -> 1f
        ENV_EXPOSURE -> 1f
        ENV_FOG_END -> 52f
        else -> 0f
    }
}

/** Violation report codes; bits match the C++ validator masks. */
enum class BxrAbiViolation(val code: String, val mask: Int) {
    CONFIG_TOO_SHORT("CONFIG_TOO_SHORT", 1 shl 0),
    VERSION_MISMATCH("VERSION_MISMATCH", 1 shl 1),
    MAX_INSTANCES_INVALID("MAX_INSTANCES_INVALID", 1 shl 2),
    MAX_DRAWS_INVALID("MAX_DRAWS_INVALID", 1 shl 3),
    MAX_EVENTS_INVALID("MAX_EVENTS_INVALID", 1 shl 4),
    TARGET_HZ_INVALID("TARGET_HZ_INVALID", 1 shl 5),
    WANTS_UNKNOWN_BITS("WANTS_UNKNOWN_BITS", 1 shl 6),
    OUT_HEADER_TOO_SHORT("OUT_HEADER_TOO_SHORT", 1 shl 7),
    INSTANCE_BUFFER_TOO_SHORT("INSTANCE_BUFFER_TOO_SHORT", 1 shl 8),
    DRAW_BUFFER_TOO_SHORT("DRAW_BUFFER_TOO_SHORT", 1 shl 9),
    EVENT_BUFFER_TOO_SHORT("EVENT_BUFFER_TOO_SHORT", 1 shl 10),
    ENV_BUFFER_TOO_SHORT("ENV_BUFFER_TOO_SHORT", 1 shl 11),
    INSTANCE_COUNT_OUT_OF_BOUNDS("INSTANCE_COUNT_OUT_OF_BOUNDS", 1 shl 12),
    DRAW_COUNT_OUT_OF_BOUNDS("DRAW_COUNT_OUT_OF_BOUNDS", 1 shl 13),
    EVENT_COUNT_OUT_OF_BOUNDS("EVENT_COUNT_OUT_OF_BOUNDS", 1 shl 14),
    DRAW_RANGE_OUT_OF_BOUNDS("DRAW_RANGE_OUT_OF_BOUNDS", 1 shl 15),
    INSTANCE_NON_FINITE("INSTANCE_NON_FINITE", 1 shl 16),
    INSTANCE_ROTATION_INVALID("INSTANCE_ROTATION_INVALID", 1 shl 17),
    ENVIRONMENT_NON_FINITE("ENVIRONMENT_NON_FINITE", 1 shl 18),
    AR_CLEAR_NOT_BLACK("AR_CLEAR_NOT_BLACK", 1 shl 19),
    ;

    companion object {
        @JvmStatic
        fun fromMask(mask: Int): Set<BxrAbiViolation> {
            if (mask == 0) return emptySet()
            val result = LinkedHashSet<BxrAbiViolation>()
            for (violation in entries) {
                if ((mask and violation.mask) != 0) result.add(violation)
            }
            return result
        }
    }
}

data class BxrFrameLimits(
    val maxInstances: Int = BxrAbi.DEFAULT_MAX_INSTANCES,
    val maxDraws: Int = BxrAbi.DEFAULT_MAX_DRAWS,
    val maxEvents: Int = BxrAbi.DEFAULT_MAX_EVENTS,
) {
    init {
        require(maxInstances in 1..BxrAbi.MAX_INSTANCES_CAP) {
            "maxInstances must be in 1..${BxrAbi.MAX_INSTANCES_CAP}"
        }
        require(maxDraws in 1..BxrAbi.MAX_DRAWS_CAP) {
            "maxDraws must be in 1..${BxrAbi.MAX_DRAWS_CAP}"
        }
        require(maxEvents in 1..BxrAbi.MAX_EVENTS_CAP) {
            "maxEvents must be in 1..${BxrAbi.MAX_EVENTS_CAP}"
        }
    }
}

/** Result of validating a bxr_boot config array. */
class BxrBootConfigResult(
    val violationsMask: Int,
    sanitized: IntArray,
) {
    private val words: IntArray = IntArray(BxrAbi.CFG_WORDS).also { target ->
        val copyCount = minOf(sanitized.size, target.size)
        for (i in 0 until copyCount) target[i] = sanitized[i]
    }

    val violations: Set<BxrAbiViolation> get() = BxrAbiViolation.fromMask(violationsMask)
    val isClean: Boolean get() = violationsMask == 0
    val sanitizedConfig: IntArray get() = words.copyOf()

    val version: Int get() = words[BxrAbi.CFG_VERSION]
    val maxInstances: Int get() = words[BxrAbi.CFG_MAX_INSTANCES]
    val maxDraws: Int get() = words[BxrAbi.CFG_MAX_DRAWS]
    val maxEvents: Int get() = words[BxrAbi.CFG_MAX_EVENTS]
    val wants: Int get() = words[BxrAbi.CFG_WANTS]
    val targetHz: Int get() = words[BxrAbi.CFG_TARGET_HZ]
    val limits: BxrFrameLimits get() = BxrFrameLimits(maxInstances, maxDraws, maxEvents)

    fun wantsFlag(bit: Int): Boolean = (wants and bit) != 0
    fun hasViolation(violation: BxrAbiViolation): Boolean =
        (violationsMask and violation.mask) != 0

    override fun equals(other: Any?): Boolean =
        other is BxrBootConfigResult &&
            violationsMask == other.violationsMask &&
            words.contentEquals(other.words)

    override fun hashCode(): Int = 31 * violationsMask + words.contentHashCode()

    override fun toString(): String =
        "BxrBootConfigResult(version=$version, limits=${limits}, " +
            "wants=0x${wants.toString(16)}, targetHz=$targetHz, " +
            "violations=${violations.map { it.code }})"
}

/** Reusable buffers matching the bridge's bxr.frame output arrays. */
class BxrAbiFrameBuffers(
    val out: IntArray,
    val inst: FloatArray,
    val draws: IntArray,
    val events: IntArray,
    val env: FloatArray,
) {
    companion object {
        fun allocate(limits: BxrFrameLimits = BxrFrameLimits()): BxrAbiFrameBuffers =
            BxrAbiFrameBuffers(
                out = IntArray(BxrAbi.OUT_WORDS),
                inst = FloatArray(limits.maxInstances * BxrAbi.INSTANCE_STRIDE),
                draws = IntArray(limits.maxDraws * BxrAbi.DRAW_STRIDE),
                events = IntArray(limits.maxEvents * BxrAbi.EVENT_STRIDE),
                env = FloatArray(BxrAbi.ENV_WORDS),
            )
    }
}

/** Result of validating/sanitizing one bxr.frame output. */
class BxrFrameValidationResult(
    val violationsMask: Int,
    val instanceCount: Int,
    val drawCount: Int,
    val eventCount: Int,
    val sanitizedInstances: Int,
    val sanitizedEnvironmentValues: Int,
    sanitizedClearColor: FloatArray,
) {
    private val clearColor: FloatArray = FloatArray(4) { index ->
        if (index < sanitizedClearColor.size) sanitizedClearColor[index] else 0f
    }

    val violations: Set<BxrAbiViolation> get() = BxrAbiViolation.fromMask(violationsMask)
    val isClean: Boolean get() = violationsMask == 0
    val sanitizedClearColor: FloatArray get() = clearColor.copyOf()

    fun hasViolation(violation: BxrAbiViolation): Boolean =
        (violationsMask and violation.mask) != 0

    override fun equals(other: Any?): Boolean =
        other is BxrFrameValidationResult &&
            violationsMask == other.violationsMask &&
            instanceCount == other.instanceCount &&
            drawCount == other.drawCount &&
            eventCount == other.eventCount &&
            sanitizedInstances == other.sanitizedInstances &&
            sanitizedEnvironmentValues == other.sanitizedEnvironmentValues &&
            clearColor.contentEquals(other.clearColor)

    override fun hashCode(): Int {
        var result = violationsMask
        result = 31 * result + instanceCount
        result = 31 * result + drawCount
        result = 31 * result + eventCount
        result = 31 * result + sanitizedInstances
        result = 31 * result + sanitizedEnvironmentValues
        result = 31 * result + clearColor.contentHashCode()
        return result
    }

    override fun toString(): String =
        "BxrFrameValidationResult(instances=$instanceCount, draws=$drawCount, " +
            "events=$eventCount, sanitizedInstances=$sanitizedInstances, " +
            "sanitizedEnv=$sanitizedEnvironmentValues, " +
            "violations=${violations.map { it.code }})"
}

/**
 * Tracks consecutive corrupt frames from one plugin. Once
 * [corruptFrameThreshold] consecutive frames are corrupt the plugin is
 * quarantined and stays latched until [releaseQuarantine] or [reset] is called.
 */
class BxrPluginQuarantine(
    val corruptFrameThreshold: Int = BxrAbi.DEFAULT_QUARANTINE_THRESHOLD,
) {
    init {
        require(corruptFrameThreshold > 0) {
            "corruptFrameThreshold must be positive"
        }
    }

    var consecutiveCorruptFrames: Int = 0
        private set
    var isQuarantined: Boolean = false
        private set
    var totalFrames: Long = 0L
        private set
    var totalCorruptFrames: Long = 0L
        private set
    var quarantineCount: Int = 0
        private set

    /** Records one frame; returns true when the plugin is quarantined. */
    @Synchronized
    fun recordFrame(isClean: Boolean): Boolean {
        totalFrames += 1L
        if (isClean) {
            if (!isQuarantined) {
                consecutiveCorruptFrames = 0
            }
            return isQuarantined
        }
        totalCorruptFrames += 1L
        if (!isQuarantined) {
            if (consecutiveCorruptFrames < corruptFrameThreshold) {
                consecutiveCorruptFrames += 1
            }
            if (consecutiveCorruptFrames >= corruptFrameThreshold) {
                isQuarantined = true
                quarantineCount += 1
            }
        }
        return isQuarantined
    }

    @Synchronized
    fun releaseQuarantine() {
        consecutiveCorruptFrames = 0
        isQuarantined = false
    }

    @Synchronized
    fun reset() {
        consecutiveCorruptFrames = 0
        isQuarantined = false
        totalFrames = 0L
        totalCorruptFrames = 0L
        quarantineCount = 0
    }
}

/**
 * Validates bxr.abi v1 boot configs and frame outputs, sanitizing them in place
 * and quarantining a plugin after repeated corrupt frames.
 */
class BxrAbiFrameValidator(
    val limits: BxrFrameLimits = BxrFrameLimits(),
    val mode: Int = BxrAbi.MODE_AR,
    val blend: Int = BxrAbi.BLEND_ADDITIVE,
    quarantineThreshold: Int = BxrAbi.DEFAULT_QUARANTINE_THRESHOLD,
) {
    val quarantine: BxrPluginQuarantine = BxrPluginQuarantine(quarantineThreshold)

    val isQuarantined: Boolean get() = quarantine.isQuarantined
    val consecutiveCorruptFrames: Int get() = quarantine.consecutiveCorruptFrames

    /** Validates/sanitizes a frame and records the result in the quarantine counter. */
    @Synchronized
    fun validateFrame(
        frame: BxrAbiFrameBuffers,
        clearColor: FloatArray? = null,
    ): BxrFrameValidationResult {
        val result = validateAndSanitizeFrame(
            frame = frame,
            limits = limits,
            mode = mode,
            blend = blend,
            clearColor = clearColor,
        )
        quarantine.recordFrame(result.isClean)
        return result
    }

    @Synchronized
    fun reset() {
        quarantine.reset()
    }

    @Synchronized
    fun releaseQuarantine() {
        quarantine.releaseQuarantine()
    }

    companion object {
        /** Validates a bxr_boot config array, returning a sanitized fallback config. */
        @JvmStatic
        fun validateBootConfig(config: IntArray): BxrBootConfigResult {
            val sanitized = IntArray(BxrAbi.CFG_WORDS)
            sanitized[BxrAbi.CFG_VERSION] = BxrAbi.VERSION
            sanitized[BxrAbi.CFG_MAX_INSTANCES] = BxrAbi.DEFAULT_MAX_INSTANCES
            sanitized[BxrAbi.CFG_MAX_DRAWS] = BxrAbi.DEFAULT_MAX_DRAWS
            sanitized[BxrAbi.CFG_MAX_EVENTS] = BxrAbi.DEFAULT_MAX_EVENTS
            sanitized[BxrAbi.CFG_TARGET_HZ] = BxrAbi.DEFAULT_TARGET_HZ
            sanitized[BxrAbi.CFG_WANTS] = 0

            val copyCount = minOf(config.size, BxrAbi.CFG_WORDS)
            for (i in 0 until copyCount) {
                sanitized[i] = config[i]
            }

            var violations = 0
            fun present(index: Int): Boolean = index < config.size

            if (config.size < BxrAbi.CFG_WORDS) {
                violations = violations or BxrAbiViolation.CONFIG_TOO_SHORT.mask
            }

            if (present(BxrAbi.CFG_VERSION) &&
                config[BxrAbi.CFG_VERSION] != BxrAbi.VERSION
            ) {
                violations = violations or BxrAbiViolation.VERSION_MISMATCH.mask
            }
            sanitized[BxrAbi.CFG_VERSION] = BxrAbi.VERSION

            fun validateLimit(
                word: Int,
                fallback: Int,
                cap: Int,
                violation: BxrAbiViolation,
            ) {
                if (!present(word)) {
                    sanitized[word] = fallback
                    return
                }
                val value = config[word]
                if (value <= 0 || value > cap) {
                    violations = violations or violation.mask
                    sanitized[word] = fallback
                } else {
                    sanitized[word] = value
                }
            }
            validateLimit(
                BxrAbi.CFG_MAX_INSTANCES,
                BxrAbi.DEFAULT_MAX_INSTANCES,
                BxrAbi.MAX_INSTANCES_CAP,
                BxrAbiViolation.MAX_INSTANCES_INVALID,
            )
            validateLimit(
                BxrAbi.CFG_MAX_DRAWS,
                BxrAbi.DEFAULT_MAX_DRAWS,
                BxrAbi.MAX_DRAWS_CAP,
                BxrAbiViolation.MAX_DRAWS_INVALID,
            )
            validateLimit(
                BxrAbi.CFG_MAX_EVENTS,
                BxrAbi.DEFAULT_MAX_EVENTS,
                BxrAbi.MAX_EVENTS_CAP,
                BxrAbiViolation.MAX_EVENTS_INVALID,
            )

            sanitized[BxrAbi.CFG_TARGET_HZ] = BxrAbi.DEFAULT_TARGET_HZ
            if (present(BxrAbi.CFG_TARGET_HZ)) {
                val hz = config[BxrAbi.CFG_TARGET_HZ]
                if (BxrAbi.isSupportedTargetHz(hz)) {
                    sanitized[BxrAbi.CFG_TARGET_HZ] = hz
                } else {
                    violations = violations or BxrAbiViolation.TARGET_HZ_INVALID.mask
                }
            }

            sanitized[BxrAbi.CFG_WANTS] = 0
            if (present(BxrAbi.CFG_WANTS)) {
                val wants = config[BxrAbi.CFG_WANTS]
                if (wants < 0 || (wants and BxrAbi.KNOWN_WANTS_MASK.inv()) != 0) {
                    violations = violations or BxrAbiViolation.WANTS_UNKNOWN_BITS.mask
                }
                sanitized[BxrAbi.CFG_WANTS] = wants and BxrAbi.KNOWN_WANTS_MASK
            }

            return BxrBootConfigResult(violations, sanitized)
        }

        /**
         * Validates/sanitizes one frame in place. Clean frames are untouched.
         * If [clearColor] is provided, its sanitized AR/additive value is
         * written back to the array as well as returned in the result.
         */
        @JvmStatic
        fun validateAndSanitizeFrame(
            frame: BxrAbiFrameBuffers,
            limits: BxrFrameLimits = BxrFrameLimits(),
            mode: Int = BxrAbi.MODE_AR,
            blend: Int = BxrAbi.BLEND_ADDITIVE,
            clearColor: FloatArray? = null,
        ): BxrFrameValidationResult {
            var violations = 0
            var sanitizedInstances = 0
            var sanitizedEnvValues = 0

            val requestedClear = FloatArray(4) { index ->
                if (clearColor != null && index < clearColor.size) clearColor[index] else 0f
            }
            val sanitizedClear = if (mode == BxrAbi.MODE_AR ||
                blend == BxrAbi.BLEND_ADDITIVE
            ) {
                if (!isPureBlackRgb(requestedClear)) {
                    violations = violations or BxrAbiViolation.AR_CLEAR_NOT_BLACK.mask
                }
                floatArrayOf(0f, 0f, 0f, 0f)
            } else {
                requestedClear
            }
            if (clearColor != null && clearColor.size >= 4) {
                for (index in 0 until 4) clearColor[index] = sanitizedClear[index]
            }

            if (frame.inst.size < limits.maxInstances * BxrAbi.INSTANCE_STRIDE) {
                violations = violations or BxrAbiViolation.INSTANCE_BUFFER_TOO_SHORT.mask
            }
            val instCap = minOf(
                limits.maxInstances,
                frame.inst.size / BxrAbi.INSTANCE_STRIDE,
            )

            if (frame.draws.size < limits.maxDraws * BxrAbi.DRAW_STRIDE) {
                violations = violations or BxrAbiViolation.DRAW_BUFFER_TOO_SHORT.mask
            }
            val drawCap = minOf(
                limits.maxDraws,
                frame.draws.size / BxrAbi.DRAW_STRIDE,
            )

            if (frame.events.size < limits.maxEvents * BxrAbi.EVENT_STRIDE) {
                violations = violations or BxrAbiViolation.EVENT_BUFFER_TOO_SHORT.mask
            }
            val eventCap = minOf(
                limits.maxEvents,
                frame.events.size / BxrAbi.EVENT_STRIDE,
            )

            val envAvailable = minOf(frame.env.size, BxrAbi.ENV_WORDS)
            if (frame.env.size < BxrAbi.ENV_WORDS) {
                violations = violations or BxrAbiViolation.ENV_BUFFER_TOO_SHORT.mask
            }

            var instanceCount = 0
            var drawCount = 0
            var eventCount = 0
            if (frame.out.size < BxrAbi.OUT_WORDS) {
                violations = violations or BxrAbiViolation.OUT_HEADER_TOO_SHORT.mask
            } else {
                fun clampCount(
                    word: Int,
                    cap: Int,
                    violation: BxrAbiViolation,
                ): Int {
                    val value = frame.out[word]
                    if (value < 0) {
                        violations = violations or violation.mask
                        frame.out[word] = 0
                        return 0
                    }
                    if (value > cap) {
                        violations = violations or violation.mask
                        frame.out[word] = cap
                        return cap
                    }
                    return value
                }
                instanceCount = clampCount(
                    BxrAbi.OUT_INSTANCES,
                    instCap,
                    BxrAbiViolation.INSTANCE_COUNT_OUT_OF_BOUNDS,
                )
                drawCount = clampCount(
                    BxrAbi.OUT_DRAWS,
                    drawCap,
                    BxrAbiViolation.DRAW_COUNT_OUT_OF_BOUNDS,
                )
                eventCount = clampCount(
                    BxrAbi.OUT_EVENTS,
                    eventCap,
                    BxrAbiViolation.EVENT_COUNT_OUT_OF_BOUNDS,
                )
            }

            for (i in 0 until instanceCount) {
                val base = i * BxrAbi.INSTANCE_STRIDE
                var modified = false

                for (lane in 0 until 3) {
                    val index = base + BxrAbi.INST_POS + lane
                    if (!frame.inst[index].isFinite()) {
                        frame.inst[index] = 0f
                        violations = violations or BxrAbiViolation.INSTANCE_NON_FINITE.mask
                        modified = true
                    }
                }

                // INST_COLOR is a packed unorm8x4 word; white (0xffffffff) has
                // NaN float bits, so it must never be tested as a float lane.

                val rotBase = base + BxrAbi.INST_ROT
                var rotationNonFinite = false
                for (lane in 0 until 4) {
                    if (!frame.inst[rotBase + lane].isFinite()) {
                        rotationNonFinite = true
                        break
                    }
                }
                if (rotationNonFinite) {
                    frame.inst[rotBase] = 0f
                    frame.inst[rotBase + 1] = 0f
                    frame.inst[rotBase + 2] = 0f
                    frame.inst[rotBase + 3] = 1f
                    violations = violations or BxrAbiViolation.INSTANCE_NON_FINITE.mask
                    modified = true
                } else {
                    val x = frame.inst[rotBase].toDouble()
                    val y = frame.inst[rotBase + 1].toDouble()
                    val z = frame.inst[rotBase + 2].toDouble()
                    val w = frame.inst[rotBase + 3].toDouble()
                    val lengthSquared = x * x + y * y + z * z + w * w
                    if (!lengthSquared.isFinite() || lengthSquared <= 1e-12) {
                        frame.inst[rotBase] = 0f
                        frame.inst[rotBase + 1] = 0f
                        frame.inst[rotBase + 2] = 0f
                        frame.inst[rotBase + 3] = 1f
                        violations = violations or
                            BxrAbiViolation.INSTANCE_ROTATION_INVALID.mask
                        modified = true
                    }
                }

                for (lane in 0 until 3) {
                    val index = base + BxrAbi.INST_SCALE + lane
                    if (!frame.inst[index].isFinite()) {
                        frame.inst[index] = 1f
                        violations = violations or BxrAbiViolation.INSTANCE_NON_FINITE.mask
                        modified = true
                    }
                }

                val paramIndex = base + BxrAbi.INST_PARAM
                if (!frame.inst[paramIndex].isFinite()) {
                    frame.inst[paramIndex] = 0f
                    violations = violations or BxrAbiViolation.INSTANCE_NON_FINITE.mask
                    modified = true
                }

                if (modified) {
                    sanitizedInstances += 1
                }
            }

            for (d in 0 until drawCount) {
                val base = d * BxrAbi.DRAW_STRIDE
                var first = frame.draws[base + BxrAbi.DRAW_FIRST]
                var count = frame.draws[base + BxrAbi.DRAW_COUNT]
                val valid = first >= 0 &&
                    count >= 0 &&
                    first <= instanceCount &&
                    count <= instanceCount - first
                if (!valid) {
                    violations = violations or
                        BxrAbiViolation.DRAW_RANGE_OUT_OF_BOUNDS.mask
                    if (first < 0) first = 0
                    if (first > instanceCount) first = instanceCount
                    if (count < 0) count = 0
                    if (count > instanceCount - first) count = instanceCount - first
                    frame.draws[base + BxrAbi.DRAW_FIRST] = first
                    frame.draws[base + BxrAbi.DRAW_COUNT] = count
                }
            }

            for (i in 0 until envAvailable) {
                if (!frame.env[i].isFinite()) {
                    frame.env[i] = BxrAbi.environmentFallback(i)
                    violations = violations or
                        BxrAbiViolation.ENVIRONMENT_NON_FINITE.mask
                    sanitizedEnvValues += 1
                }
            }

            return BxrFrameValidationResult(
                violationsMask = violations,
                instanceCount = instanceCount,
                drawCount = drawCount,
                eventCount = eventCount,
                sanitizedInstances = sanitizedInstances,
                sanitizedEnvironmentValues = sanitizedEnvValues,
                sanitizedClearColor = sanitizedClear,
            )
        }

        private fun isPureBlackRgb(color: FloatArray): Boolean =
            color[0].isFinite() && color[1].isFinite() && color[2].isFinite() &&
                color[0] == 0f && color[1] == 0f && color[2] == 0f
    }
}

/** Top-level convenience wrapper matching [BxrAbiFrameValidator.validateBootConfig]. */
fun validateBootConfig(config: IntArray): BxrBootConfigResult =
    BxrAbiFrameValidator.validateBootConfig(config)

/** Top-level convenience wrapper matching [BxrAbiFrameValidator.validateAndSanitizeFrame]. */
fun validateAndSanitizeFrame(
    frame: BxrAbiFrameBuffers,
    limits: BxrFrameLimits = BxrFrameLimits(),
    mode: Int = BxrAbi.MODE_AR,
    blend: Int = BxrAbi.BLEND_ADDITIVE,
    clearColor: FloatArray? = null,
): BxrFrameValidationResult = BxrAbiFrameValidator.validateAndSanitizeFrame(
    frame = frame,
    limits = limits,
    mode = mode,
    blend = blend,
    clearColor = clearColor,
)
