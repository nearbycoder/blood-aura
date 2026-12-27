package com.bloodaura.bloodxr.abi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BxrAbiFrameValidatorTest {

    private fun validConfig(): IntArray = IntArray(BxrAbi.CFG_WORDS).also { cfg ->
        cfg[BxrAbi.CFG_VERSION] = BxrAbi.VERSION
        cfg[BxrAbi.CFG_MAX_INSTANCES] = 16
        cfg[BxrAbi.CFG_MAX_DRAWS] = 8
        cfg[BxrAbi.CFG_MAX_EVENTS] = 4
        cfg[BxrAbi.CFG_WANTS] = BxrAbi.WANT_AR or BxrAbi.WANT_HANDS
        cfg[BxrAbi.CFG_TARGET_HZ] = 120
    }

    private fun limits(
        instances: Int = 16,
        draws: Int = 8,
        events: Int = 4,
    ): BxrFrameLimits = BxrFrameLimits(instances, draws, events)

    private fun writeInstance(
        frame: BxrAbiFrameBuffers,
        index: Int,
        px: Float = 1f,
        py: Float = 2f,
        pz: Float = 3f,
        colorBits: Int = 0xFF3B5CFF.toInt(),
        qx: Float = 0f,
        qy: Float = 0f,
        qz: Float = 0f,
        qw: Float = 1f,
        sx: Float = 1f,
        sy: Float = 1f,
        sz: Float = 1f,
        param: Float = 0.5f,
    ) {
        val base = index * BxrAbi.INSTANCE_STRIDE
        frame.inst[base + BxrAbi.INST_POS] = px
        frame.inst[base + BxrAbi.INST_POS + 1] = py
        frame.inst[base + BxrAbi.INST_POS + 2] = pz
        frame.inst[base + BxrAbi.INST_COLOR] = Float.fromBits(colorBits)
        frame.inst[base + BxrAbi.INST_ROT] = qx
        frame.inst[base + BxrAbi.INST_ROT + 1] = qy
        frame.inst[base + BxrAbi.INST_ROT + 2] = qz
        frame.inst[base + BxrAbi.INST_ROT + 3] = qw
        frame.inst[base + BxrAbi.INST_SCALE] = sx
        frame.inst[base + BxrAbi.INST_SCALE + 1] = sy
        frame.inst[base + BxrAbi.INST_SCALE + 2] = sz
        frame.inst[base + BxrAbi.INST_PARAM] = param
    }

    private fun frameWithOneInstance(
        limits: BxrFrameLimits = limits(),
    ): BxrAbiFrameBuffers = BxrAbiFrameBuffers.allocate(limits).also { frame ->
        frame.out[BxrAbi.OUT_INSTANCES] = 1
        frame.out[BxrAbi.OUT_DRAWS] = 1
        writeInstance(frame, 0)
        frame.draws[BxrAbi.DRAW_MESH] = 0
        frame.draws[BxrAbi.DRAW_MATERIAL] = 0
        frame.draws[BxrAbi.DRAW_FIRST] = 0
        frame.draws[BxrAbi.DRAW_COUNT] = 1
    }

    // ── Constants and boot config ─────────────────────────────────────────────

    @Test
    fun abiConstantsMatchGeneratedContract() {
        assertEquals(1, BxrAbi.VERSION)
        assertEquals(16, BxrAbi.CFG_WORDS)
        assertEquals(12, BxrAbi.INSTANCE_STRIDE)
        assertEquals(4, BxrAbi.DRAW_STRIDE)
        assertEquals(8, BxrAbi.EVENT_STRIDE)
        assertEquals(32, BxrAbi.OUT_WORDS)
        assertEquals(96, BxrAbi.ENV_WORDS)
        assertEquals(0, BxrAbi.INST_POS)
        assertEquals(3, BxrAbi.INST_COLOR)
        assertEquals(4, BxrAbi.INST_ROT)
        assertEquals(8, BxrAbi.INST_SCALE)
        assertEquals(11, BxrAbi.INST_PARAM)
        assertEquals(2, BxrAbi.MODE_AR)
        assertEquals(2, BxrAbi.BLEND_ADDITIVE)
        assertEquals(1023, BxrAbi.KNOWN_WANTS_MASK)
    }

    @Test
    fun validBootConfigIsCleanAndPreservesValues() {
        val result = validateBootConfig(validConfig())
        assertTrue(result.isClean)
        assertEquals(BxrAbi.VERSION, result.version)
        assertEquals(16, result.maxInstances)
        assertEquals(8, result.maxDraws)
        assertEquals(4, result.maxEvents)
        assertEquals(BxrAbi.WANT_AR or BxrAbi.WANT_HANDS, result.wants)
        assertEquals(120, result.targetHz)
        assertEquals(BxrFrameLimits(16, 8, 4), result.limits)
    }

    @Test
    fun bootConfigTooShortReportsViolationAndUsesDefaults() {
        val shortConfig = intArrayOf(BxrAbi.VERSION)
        val result = BxrAbiFrameValidator.validateBootConfig(shortConfig)
        assertFalse(result.isClean)
        assertTrue(result.hasViolation(BxrAbiViolation.CONFIG_TOO_SHORT))
        assertEquals(BxrAbi.VERSION, result.version)
        assertEquals(BxrAbi.DEFAULT_MAX_INSTANCES, result.maxInstances)
        assertEquals(BxrAbi.DEFAULT_MAX_DRAWS, result.maxDraws)
        assertEquals(BxrAbi.DEFAULT_MAX_EVENTS, result.maxEvents)
        assertEquals(BxrAbi.DEFAULT_TARGET_HZ, result.targetHz)
        assertEquals(0, result.wants)
    }

    @Test
    fun bootConfigVersionMismatchIsSanitizedToVersionOne() {
        val cfg = validConfig().also { it[BxrAbi.CFG_VERSION] = 2 }
        val result = validateBootConfig(cfg)
        assertTrue(result.hasViolation(BxrAbiViolation.VERSION_MISMATCH))
        assertEquals(BxrAbi.VERSION, result.sanitizedConfig[BxrAbi.CFG_VERSION])
    }

    @Test
    fun bootConfigRejectsNonPositiveMaxInstances() {
        for (value in listOf(0, -1, -4096)) {
            val cfg = validConfig().also { it[BxrAbi.CFG_MAX_INSTANCES] = value }
            val result = validateBootConfig(cfg)
            assertTrue(result.hasViolation(BxrAbiViolation.MAX_INSTANCES_INVALID))
            assertEquals(BxrAbi.DEFAULT_MAX_INSTANCES, result.maxInstances)
        }
    }

    @Test
    fun bootConfigRejectsOversizedMaxInstances() {
        val cfg = validConfig().also { it[BxrAbi.CFG_MAX_INSTANCES] = BxrAbi.MAX_INSTANCES_CAP + 1 }
        val result = validateBootConfig(cfg)
        assertTrue(result.hasViolation(BxrAbiViolation.MAX_INSTANCES_INVALID))
        assertEquals(BxrAbi.DEFAULT_MAX_INSTANCES, result.maxInstances)
    }

    @Test
    fun bootConfigRejectsInvalidMaxDraws() {
        val zero = validConfig().also { it[BxrAbi.CFG_MAX_DRAWS] = 0 }
        assertTrue(validateBootConfig(zero).hasViolation(BxrAbiViolation.MAX_DRAWS_INVALID))
        val huge = validConfig().also { it[BxrAbi.CFG_MAX_DRAWS] = BxrAbi.MAX_DRAWS_CAP + 1 }
        assertTrue(validateBootConfig(huge).hasViolation(BxrAbiViolation.MAX_DRAWS_INVALID))
    }

    @Test
    fun bootConfigRejectsInvalidMaxEvents() {
        val negative = validConfig().also { it[BxrAbi.CFG_MAX_EVENTS] = -3 }
        assertTrue(validateBootConfig(negative).hasViolation(BxrAbiViolation.MAX_EVENTS_INVALID))
        val huge = validConfig().also { it[BxrAbi.CFG_MAX_EVENTS] = BxrAbi.MAX_EVENTS_CAP + 1 }
        assertTrue(validateBootConfig(huge).hasViolation(BxrAbiViolation.MAX_EVENTS_INVALID))
    }

    @Test
    fun bootConfigAcceptsAllSupportedRefreshRates() {
        for (hz in listOf(72, 90, 120)) {
            val cfg = validConfig().also { it[BxrAbi.CFG_TARGET_HZ] = hz }
            val result = validateBootConfig(cfg)
            assertTrue("hz=$hz", result.isClean)
            assertEquals(hz, result.targetHz)
        }
    }

    @Test
    fun bootConfigRejectsUnsupportedRefreshRate() {
        for (hz in listOf(0, 60, 75, 144, -120)) {
            val cfg = validConfig().also { it[BxrAbi.CFG_TARGET_HZ] = hz }
            val result = validateBootConfig(cfg)
            assertTrue("hz=$hz", result.hasViolation(BxrAbiViolation.TARGET_HZ_INVALID))
            assertEquals(BxrAbi.DEFAULT_TARGET_HZ, result.targetHz)
        }
    }

    @Test
    fun bootConfigRejectsUnknownWantsBitsAndMasksThem() {
        val cfg = validConfig().also {
            it[BxrAbi.CFG_WANTS] = BxrAbi.WANT_VR or (1 shl 20)
        }
        val result = validateBootConfig(cfg)
        assertTrue(result.hasViolation(BxrAbiViolation.WANTS_UNKNOWN_BITS))
        assertEquals(BxrAbi.WANT_VR, result.wants)
    }

    @Test
    fun bootConfigAcceptsAllKnownWantsBits() {
        val cfg = validConfig().also { it[BxrAbi.CFG_WANTS] = BxrAbi.KNOWN_WANTS_MASK }
        val result = validateBootConfig(cfg)
        assertTrue(result.isClean)
        assertEquals(BxrAbi.KNOWN_WANTS_MASK, result.wants)
        assertTrue(result.wantsFlag(BxrAbi.WANT_AR))
        assertTrue(result.wantsFlag(BxrAbi.WANT_RUN_ON))
        assertFalse(result.wantsFlag(BxrAbi.WANT_HANDS) && result.wants == BxrAbi.WANT_AR)
    }

    @Test
    fun bootConfigAllowsZeroWants() {
        val cfg = validConfig().also { it[BxrAbi.CFG_WANTS] = 0 }
        val result = validateBootConfig(cfg)
        assertTrue(result.isClean)
        assertEquals(0, result.wants)
    }

    @Test
    fun bootConfigRejectsNegativeWants() {
        val cfg = validConfig().also { it[BxrAbi.CFG_WANTS] = -1 }
        val result = validateBootConfig(cfg)
        assertTrue(result.hasViolation(BxrAbiViolation.WANTS_UNKNOWN_BITS))
        assertEquals(BxrAbi.KNOWN_WANTS_MASK, result.wants)
    }

    @Test
    fun bootConfigIgnoresExtraTrailingWords() {
        val cfg = IntArray(BxrAbi.CFG_WORDS + 4) { 0 }
        validConfig().copyInto(cfg)
        assertTrue(validateBootConfig(cfg).isClean)
    }

    @Test
    fun bootConfigResultSanitizedArrayIsDefensiveCopy() {
        val result = validateBootConfig(validConfig())
        val copy = result.sanitizedConfig
        copy[BxrAbi.CFG_MAX_INSTANCES] = 999
        assertEquals(16, result.maxInstances)
        assertEquals(16, result.sanitizedConfig[BxrAbi.CFG_MAX_INSTANCES])
    }

    @Test
    fun violationReportCodesAreUniqueAndMapFromMask() {
        val codes = BxrAbiViolation.entries.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        assertEquals(BxrAbiViolation.entries.size, BxrAbiViolation.entries.map { it.mask }.toSet().size)
        val mask = BxrAbiViolation.VERSION_MISMATCH.mask or
            BxrAbiViolation.AR_CLEAR_NOT_BLACK.mask
        assertEquals(
            setOf(BxrAbiViolation.VERSION_MISMATCH, BxrAbiViolation.AR_CLEAR_NOT_BLACK),
            BxrAbiViolation.fromMask(mask),
        )
        assertTrue(BxrAbiViolation.fromMask(0).isEmpty())
    }

    // ── Clean frame and AR clear color ────────────────────────────────────────

    @Test
    fun cleanFrameIsLeftUntouchedAndNotQuarantined() {
        val frame = frameWithOneInstance()
        val snapshot = frame.inst.copyOf()
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.isClean)
        assertEquals(1, result.instanceCount)
        assertEquals(1, result.drawCount)
        assertEquals(0, result.sanitizedInstances)
        assertEquals(0, result.sanitizedEnvironmentValues)
        assertArrayEquals(snapshot, frame.inst, 0f)
        assertTrue(result.sanitizedClearColor.all { it == 0f })
    }

    @Test
    fun allocatedBuffersMatchLimits() {
        val frame = BxrAbiFrameBuffers.allocate(limits(instances = 5, draws = 3, events = 2))
        assertEquals(BxrAbi.OUT_WORDS, frame.out.size)
        assertEquals(5 * BxrAbi.INSTANCE_STRIDE, frame.inst.size)
        assertEquals(3 * BxrAbi.DRAW_STRIDE, frame.draws.size)
        assertEquals(2 * BxrAbi.EVENT_STRIDE, frame.events.size)
        assertEquals(BxrAbi.ENV_WORDS, frame.env.size)
    }

    @Test
    fun arNonBlackClearIsFlaggedAndSanitizedToBlack() {
        val frame = frameWithOneInstance()
        val clear = floatArrayOf(0.2f, 0.1f, 0.05f, 1f)
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits(),
            mode = BxrAbi.MODE_AR,
            blend = BxrAbi.BLEND_ADDITIVE,
            clearColor = clear,
        )
        assertTrue(result.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), result.sanitizedClearColor, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), clear, 0f)
    }

    @Test
    fun additiveClearColorIsForcedBlackEvenInVrMode() {
        val frame = frameWithOneInstance()
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits(),
            mode = BxrAbi.MODE_VR,
            blend = BxrAbi.BLEND_ADDITIVE,
            clearColor = floatArrayOf(1f, 1f, 1f, 1f),
        )
        assertTrue(result.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertTrue(result.sanitizedClearColor.all { it == 0f })
    }

    @Test
    fun vrOpaqueClearIsPreserved() {
        val frame = frameWithOneInstance()
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits(),
            mode = BxrAbi.MODE_VR,
            blend = BxrAbi.BLEND_OPAQUE,
            clearColor = floatArrayOf(0.1f, 0.2f, 0.3f, 1f),
        )
        assertTrue(result.isClean)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f, 1f), result.sanitizedClearColor, 0f)
    }

    @Test
    fun arClearWithNanIsFlagged() {
        val frame = frameWithOneInstance()
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits(),
            clearColor = floatArrayOf(Float.NaN, 0f, 0f, 0f),
        )
        assertTrue(result.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertTrue(result.sanitizedClearColor.all { it == 0f })
    }

    @Test
    fun arBlackRgbWithAlphaIsAcceptedAndAlphaSanitized() {
        val frame = frameWithOneInstance()
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits(),
            clearColor = floatArrayOf(0f, -0f, 0f, 0.75f),
        )
        assertTrue(result.isClean)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), result.sanitizedClearColor, 0f)
    }

    @Test
    fun cleanFrameIsNotModifiedEvenWithValidateFrameWrapper() {
        val frame = frameWithOneInstance()
        val snapshotOut = frame.out.copyOf()
        val validator = BxrAbiFrameValidator(limits())
        val result = validator.validateFrame(frame)
        assertTrue(result.isClean)
        assertFalse(validator.isQuarantined)
        assertEquals(0, validator.quarantine.totalCorruptFrames)
        assertArrayEquals(snapshotOut, frame.out)
    }

    // ── Count and buffer bounds ───────────────────────────────────────────────

    @Test
    fun instanceCountAboveMaxIsClampedAndReported() {
        val frame = frameWithOneInstance(limits(instances = 4, draws = 2, events = 2))
        frame.out[BxrAbi.OUT_INSTANCES] = 99
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame,
            limits(instances = 4, draws = 2, events = 2),
        )
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_COUNT_OUT_OF_BOUNDS))
        assertEquals(4, result.instanceCount)
        assertEquals(4, frame.out[BxrAbi.OUT_INSTANCES])
    }

    @Test
    fun negativeInstanceCountIsClampedToZero() {
        val frame = frameWithOneInstance()
        frame.out[BxrAbi.OUT_INSTANCES] = -5
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_COUNT_OUT_OF_BOUNDS))
        assertEquals(0, result.instanceCount)
        assertEquals(0, frame.out[BxrAbi.OUT_INSTANCES])
    }

    @Test
    fun drawCountAboveMaxIsClampedAndReported() {
        val frame = frameWithOneInstance()
        frame.out[BxrAbi.OUT_DRAWS] = 50
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_COUNT_OUT_OF_BOUNDS))
        assertEquals(8, result.drawCount)
        assertEquals(8, frame.out[BxrAbi.OUT_DRAWS])
    }

    @Test
    fun negativeDrawCountIsClampedToZero() {
        val frame = frameWithOneInstance()
        frame.out[BxrAbi.OUT_DRAWS] = -1
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_COUNT_OUT_OF_BOUNDS))
        assertEquals(0, result.drawCount)
    }

    @Test
    fun eventCountAboveMaxIsClampedAndReported() {
        val frame = frameWithOneInstance()
        frame.out[BxrAbi.OUT_EVENTS] = 100
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.EVENT_COUNT_OUT_OF_BOUNDS))
        assertEquals(4, result.eventCount)
        assertEquals(4, frame.out[BxrAbi.OUT_EVENTS])
    }

    @Test
    fun negativeEventCountIsClampedToZero() {
        val frame = frameWithOneInstance()
        frame.out[BxrAbi.OUT_EVENTS] = -9
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.EVENT_COUNT_OUT_OF_BOUNDS))
        assertEquals(0, result.eventCount)
    }

    @Test
    fun shortOutHeaderIsReportedAndSkipsCounts() {
        val frame = BxrAbiFrameBuffers(
            out = IntArray(4),
            inst = FloatArray(16 * BxrAbi.INSTANCE_STRIDE),
            draws = IntArray(8 * BxrAbi.DRAW_STRIDE),
            events = IntArray(4 * BxrAbi.EVENT_STRIDE),
            env = FloatArray(BxrAbi.ENV_WORDS),
        )
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.OUT_HEADER_TOO_SHORT))
        assertEquals(0, result.instanceCount)
        assertEquals(0, result.drawCount)
    }

    @Test
    fun shortInstanceBufferIsReportedAndClampsEffectiveCapacity() {
        val frame = BxrAbiFrameBuffers(
            out = IntArray(BxrAbi.OUT_WORDS).also {
                it[BxrAbi.OUT_INSTANCES] = 4
            },
            inst = FloatArray(2 * BxrAbi.INSTANCE_STRIDE),
            draws = IntArray(8 * BxrAbi.DRAW_STRIDE),
            events = IntArray(4 * BxrAbi.EVENT_STRIDE),
            env = FloatArray(BxrAbi.ENV_WORDS),
        )
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_BUFFER_TOO_SHORT))
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_COUNT_OUT_OF_BOUNDS))
        assertEquals(2, result.instanceCount)
        assertEquals(2, frame.out[BxrAbi.OUT_INSTANCES])
    }

    @Test
    fun shortDrawBufferIsReportedAndClampsEffectiveCapacity() {
        val frame = BxrAbiFrameBuffers(
            out = IntArray(BxrAbi.OUT_WORDS).also {
                it[BxrAbi.OUT_DRAWS] = 6
            },
            inst = FloatArray(16 * BxrAbi.INSTANCE_STRIDE),
            draws = IntArray(3 * BxrAbi.DRAW_STRIDE),
            events = IntArray(4 * BxrAbi.EVENT_STRIDE),
            env = FloatArray(BxrAbi.ENV_WORDS),
        )
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_BUFFER_TOO_SHORT))
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_COUNT_OUT_OF_BOUNDS))
        assertEquals(3, result.drawCount)
    }

    @Test
    fun shortEventBufferIsReported() {
        val frame = frameWithOneInstance()
        val shortFrame = BxrAbiFrameBuffers(
            out = frame.out,
            inst = frame.inst,
            draws = frame.draws,
            events = IntArray(2 * BxrAbi.EVENT_STRIDE),
            env = frame.env,
        )
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(shortFrame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.EVENT_BUFFER_TOO_SHORT))
    }

    @Test
    fun shortEnvBufferIsReported() {
        val frame = frameWithOneInstance()
        val shortFrame = BxrAbiFrameBuffers(
            out = frame.out,
            inst = frame.inst,
            draws = frame.draws,
            events = frame.events,
            env = FloatArray(10).also { it[BxrAbi.ENV_EXPOSURE] = Float.NaN },
        )
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(shortFrame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.ENV_BUFFER_TOO_SHORT))
        assertTrue(result.hasViolation(BxrAbiViolation.ENVIRONMENT_NON_FINITE))
        assertEquals(1f, shortFrame.env[BxrAbi.ENV_EXPOSURE], 0f)
    }

    // ── Instance sanitization ─────────────────────────────────────────────────

    @Test
    fun nanPositionIsReplacedWithZero() {
        val frame = frameWithOneInstance()
        frame.inst[BxrAbi.INST_POS + 1] = Float.NaN
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertEquals(1f, frame.inst[BxrAbi.INST_POS], 0f)
        assertEquals(0f, frame.inst[BxrAbi.INST_POS + 1], 0f)
        assertEquals(3f, frame.inst[BxrAbi.INST_POS + 2], 0f)
        assertEquals(1, result.sanitizedInstances)
    }

    @Test
    fun infinitePositionIsReplacedWithZero() {
        val frame = frameWithOneInstance()
        frame.inst[BxrAbi.INST_POS + 2] = Float.POSITIVE_INFINITY
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertEquals(0f, frame.inst[BxrAbi.INST_POS + 2], 0f)
    }

    @Test
    fun nanRotationIsReplacedWithIdentity() {
        val frame = frameWithOneInstance()
        val base = BxrAbi.INST_ROT
        frame.inst[base] = Float.NaN
        frame.inst[base + 1] = 0.2f
        frame.inst[base + 2] = 0.3f
        frame.inst[base + 3] = 0.4f
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertEquals(0f, frame.inst[base], 0f)
        assertEquals(0f, frame.inst[base + 1], 0f)
        assertEquals(0f, frame.inst[base + 2], 0f)
        assertEquals(1f, frame.inst[base + 3], 0f)
    }

    @Test
    fun infiniteRotationIsReplacedWithIdentity() {
        val frame = frameWithOneInstance()
        frame.inst[BxrAbi.INST_ROT + 3] = Float.NEGATIVE_INFINITY
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertEquals(0f, frame.inst[BxrAbi.INST_ROT], 0f)
        assertEquals(1f, frame.inst[BxrAbi.INST_ROT + 3], 0f)
    }

    @Test
    fun zeroRotationIsReplacedWithIdentityAndFlagged() {
        val frame = frameWithOneInstance()
        val base = BxrAbi.INST_ROT
        frame.inst[base] = 0f
        frame.inst[base + 1] = 0f
        frame.inst[base + 2] = 0f
        frame.inst[base + 3] = 0f
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_ROTATION_INVALID))
        assertEquals(1f, frame.inst[base + 3], 0f)
    }

    @Test
    fun nanScaleLanesAreReplacedWithOne() {
        val frame = frameWithOneInstance()
        val base = BxrAbi.INST_SCALE
        frame.inst[base] = Float.NaN
        frame.inst[base + 1] = 2.5f
        frame.inst[base + 2] = Float.POSITIVE_INFINITY
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertEquals(1f, frame.inst[base], 0f)
        assertEquals(2.5f, frame.inst[base + 1], 0f)
        assertEquals(1f, frame.inst[base + 2], 0f)
        assertEquals(1, result.sanitizedInstances)
    }

    @Test
    fun infiniteParamIsReplacedWithZero() {
        val frame = frameWithOneInstance()
        frame.inst[BxrAbi.INST_PARAM] = Float.POSITIVE_INFINITY
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertEquals(0f, frame.inst[BxrAbi.INST_PARAM], 0f)
    }

    @Test
    fun validInstancePackedWhiteColorIsNotTreatedAsNaN() {
        val frame = frameWithOneInstance()
        val base = BxrAbi.INST_COLOR
        frame.inst[base] = Float.fromBits(0xFFFFFFFF.toInt())
        assertTrue(frame.inst[base].isNaN())
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.isClean)
        assertEquals(0xFFFFFFFF.toInt(), frame.inst[base].toRawBits())
    }

    @Test
    fun sanitizedInstanceCountTracksModifiedInstances() {
        val frame = frameWithOneInstance(limits(instances = 4, draws = 2, events = 2))
        frame.out[BxrAbi.OUT_INSTANCES] = 3
        writeInstance(frame, 0)
        writeInstance(frame, 1)
        writeInstance(frame, 2)
        frame.inst[BxrAbi.INSTANCE_STRIDE + BxrAbi.INST_POS] = Float.NaN
        frame.inst[2 * BxrAbi.INSTANCE_STRIDE + BxrAbi.INST_SCALE] = Float.NaN
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame,
            limits(instances = 4, draws = 2, events = 2),
        )
        assertEquals(2, result.sanitizedInstances)
    }

    @Test
    fun onlyActiveInstancesAreScanned() {
        val frame = frameWithOneInstance()
        val staleIndex = BxrAbi.INSTANCE_STRIDE + BxrAbi.INST_POS
        frame.inst[staleIndex] = Float.NaN
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.isClean)
        assertTrue(frame.inst[staleIndex].isNaN())
    }

    @Test
    fun validNonUnitQuaternionIsLeftUntouched() {
        val frame = frameWithOneInstance()
        writeInstance(frame, 0, qx = 0f, qy = 0f, qz = 0f, qw = 2f)
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.isClean)
        assertEquals(2f, frame.inst[BxrAbi.INST_ROT + 3], 0f)
    }

    // ── Draw range validation ─────────────────────────────────────────────────

    @Test
    fun drawRangeAtExactBoundaryIsClean() {
        val frame = BxrAbiFrameBuffers.allocate(limits(instances = 4, draws = 2, events = 2))
        for (i in 0 until 3) writeInstance(frame, i)
        frame.out[BxrAbi.OUT_INSTANCES] = 3
        frame.out[BxrAbi.OUT_DRAWS] = 1
        frame.draws[BxrAbi.DRAW_FIRST] = 1
        frame.draws[BxrAbi.DRAW_COUNT] = 2
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame,
            limits(instances = 4, draws = 2, events = 2),
        )
        assertTrue(result.isClean)
    }

    @Test
    fun drawRangeOverflowIsClampedAndReported() {
        val frame = frameWithOneInstance()
        frame.out[BxrAbi.OUT_INSTANCES] = 1
        frame.draws[BxrAbi.DRAW_FIRST] = 0
        frame.draws[BxrAbi.DRAW_COUNT] = 5
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_RANGE_OUT_OF_BOUNDS))
        assertEquals(0, frame.draws[BxrAbi.DRAW_FIRST])
        assertEquals(1, frame.draws[BxrAbi.DRAW_COUNT])
    }

    @Test
    fun negativeDrawFirstIsClampedAndReported() {
        val frame = frameWithOneInstance()
        frame.draws[BxrAbi.DRAW_FIRST] = -3
        frame.draws[BxrAbi.DRAW_COUNT] = 1
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_RANGE_OUT_OF_BOUNDS))
        assertEquals(0, frame.draws[BxrAbi.DRAW_FIRST])
        assertEquals(1, frame.draws[BxrAbi.DRAW_COUNT])
    }

    @Test
    fun negativeDrawRangeCountIsClampedToZero() {
        val frame = frameWithOneInstance()
        frame.draws[BxrAbi.DRAW_FIRST] = 0
        frame.draws[BxrAbi.DRAW_COUNT] = -4
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_RANGE_OUT_OF_BOUNDS))
        assertEquals(0, frame.draws[BxrAbi.DRAW_COUNT])
    }

    @Test
    fun drawFirstBeyondInstancesIsClampedToEmpty() {
        val frame = frameWithOneInstance()
        frame.out[BxrAbi.OUT_INSTANCES] = 1
        frame.draws[BxrAbi.DRAW_FIRST] = 10
        frame.draws[BxrAbi.DRAW_COUNT] = 2
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_RANGE_OUT_OF_BOUNDS))
        assertEquals(1, frame.draws[BxrAbi.DRAW_FIRST])
        assertEquals(0, frame.draws[BxrAbi.DRAW_COUNT])
    }

    @Test
    fun onlyActiveDrawsAreValidated() {
        val frame = frameWithOneInstance()
        frame.draws[BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_FIRST] = 999
        frame.draws[BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT] = 999
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.isClean)
        assertEquals(999, frame.draws[BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT])
    }

    // ── Environment sanitization ──────────────────────────────────────────────

    @Test
    fun nanExposureFallsBackToOne() {
        val frame = frameWithOneInstance()
        frame.env[BxrAbi.ENV_EXPOSURE] = Float.NaN
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.ENVIRONMENT_NON_FINITE))
        assertEquals(1f, frame.env[BxrAbi.ENV_EXPOSURE], 0f)
        assertEquals(1, result.sanitizedEnvironmentValues)
    }

    @Test
    fun infiniteFogEndFallsBackToFiftyTwo() {
        val frame = frameWithOneInstance()
        frame.env[BxrAbi.ENV_FOG_END] = Float.NEGATIVE_INFINITY
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.ENVIRONMENT_NON_FINITE))
        assertEquals(52f, frame.env[BxrAbi.ENV_FOG_END], 0f)
    }

    @Test
    fun nanSunDirectionLaneFallsBackToUpAxis() {
        val frame = frameWithOneInstance()
        frame.env[BxrAbi.ENV_SUN_DIR] = Float.NaN
        frame.env[BxrAbi.ENV_SUN_DIR + 1] = Float.NaN
        frame.env[BxrAbi.ENV_SUN_DIR + 2] = Float.NaN
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.ENVIRONMENT_NON_FINITE))
        assertEquals(0f, frame.env[BxrAbi.ENV_SUN_DIR], 0f)
        assertEquals(1f, frame.env[BxrAbi.ENV_SUN_DIR + 1], 0f)
        assertEquals(0f, frame.env[BxrAbi.ENV_SUN_DIR + 2], 0f)
    }

    @Test
    fun nanEnvironmentColorsFallBackToBlack() {
        val frame = frameWithOneInstance()
        val indices = listOf(4, 8, 12, 16, 24)
        for (index in indices) frame.env[index] = Float.NaN
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.ENVIRONMENT_NON_FINITE))
        for (index in indices) assertEquals(0f, frame.env[index], 0f)
        assertEquals(indices.size, result.sanitizedEnvironmentValues)
    }

    @Test
    fun nanEnvironmentPaddingIsSanitizedToZero() {
        val frame = frameWithOneInstance()
        frame.env[BxrAbi.ENV_WORDS - 1] = Float.NaN
        val result = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits())
        assertTrue(result.hasViolation(BxrAbiViolation.ENVIRONMENT_NON_FINITE))
        assertEquals(0f, frame.env[BxrAbi.ENV_WORDS - 1], 0f)
    }

    // ── Quarantine counter ────────────────────────────────────────────────────

    @Test
    fun cleanFramesNeverQuarantine() {
        val quarantine = BxrPluginQuarantine(3)
        repeat(10) { assertFalse(quarantine.recordFrame(true)) }
        assertFalse(quarantine.isQuarantined)
        assertEquals(0, quarantine.consecutiveCorruptFrames)
        assertEquals(10L, quarantine.totalFrames)
        assertEquals(0L, quarantine.totalCorruptFrames)
        assertEquals(0, quarantine.quarantineCount)
    }

    @Test
    fun consecutiveCorruptFramesQuarantineAtThreshold() {
        val quarantine = BxrPluginQuarantine(3)
        assertFalse(quarantine.recordFrame(false))
        assertEquals(1, quarantine.consecutiveCorruptFrames)
        assertFalse(quarantine.recordFrame(false))
        assertEquals(2, quarantine.consecutiveCorruptFrames)
        assertTrue(quarantine.recordFrame(false))
        assertTrue(quarantine.isQuarantined)
        assertEquals(1, quarantine.quarantineCount)
        assertEquals(3, quarantine.consecutiveCorruptFrames)
        assertEquals(3L, quarantine.totalCorruptFrames)
    }

    @Test
    fun cleanFrameResetsConsecutiveCorruptStreak() {
        val quarantine = BxrPluginQuarantine(3)
        quarantine.recordFrame(false)
        quarantine.recordFrame(false)
        assertEquals(2, quarantine.consecutiveCorruptFrames)
        quarantine.recordFrame(true)
        assertEquals(0, quarantine.consecutiveCorruptFrames)
        assertFalse(quarantine.isQuarantined)
        quarantine.recordFrame(false)
        assertFalse(quarantine.isQuarantined)
        assertEquals(1, quarantine.consecutiveCorruptFrames)
    }

    @Test
    fun quarantineLatchesUntilReleased() {
        val quarantine = BxrPluginQuarantine(2)
        quarantine.recordFrame(false)
        assertTrue(quarantine.recordFrame(false))
        assertTrue(quarantine.isQuarantined)
        assertTrue(quarantine.recordFrame(true))
        assertTrue(quarantine.isQuarantined)
        assertEquals(1, quarantine.quarantineCount)
    }

    @Test
    fun releaseQuarantineResetsCounterAndAllowsRecovery() {
        val quarantine = BxrPluginQuarantine(2)
        quarantine.recordFrame(false)
        quarantine.recordFrame(false)
        assertTrue(quarantine.isQuarantined)
        quarantine.releaseQuarantine()
        assertFalse(quarantine.isQuarantined)
        assertEquals(0, quarantine.consecutiveCorruptFrames)
        assertFalse(quarantine.recordFrame(false))
        assertFalse(quarantine.isQuarantined)
    }

    @Test
    fun quarantineResetClearsAllStatistics() {
        val quarantine = BxrPluginQuarantine(2)
        quarantine.recordFrame(false)
        quarantine.recordFrame(false)
        quarantine.reset()
        assertFalse(quarantine.isQuarantined)
        assertEquals(0, quarantine.consecutiveCorruptFrames)
        assertEquals(0L, quarantine.totalFrames)
        assertEquals(0L, quarantine.totalCorruptFrames)
        assertEquals(0, quarantine.quarantineCount)
    }

    @Test
    fun validatorAutoQuarantinesCorruptFrames() {
        val limits = limits()
        val validator = BxrAbiFrameValidator(limits, quarantineThreshold = 2)
        val first = frameWithOneInstance(limits)
        first.inst[BxrAbi.INST_POS] = Float.NaN
        val firstResult = validator.validateFrame(first)
        assertTrue(firstResult.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertFalse(validator.isQuarantined)
        assertEquals(1, validator.consecutiveCorruptFrames)

        val second = frameWithOneInstance(limits)
        second.out[BxrAbi.OUT_INSTANCES] = 999
        val secondResult = validator.validateFrame(second)
        assertTrue(secondResult.hasViolation(BxrAbiViolation.INSTANCE_COUNT_OUT_OF_BOUNDS))
        assertTrue(validator.isQuarantined)
        assertEquals(2, validator.consecutiveCorruptFrames)
        assertEquals(2L, validator.quarantine.totalFrames)
        assertEquals(2L, validator.quarantine.totalCorruptFrames)

        validator.releaseQuarantine()
        assertFalse(validator.isQuarantined)
        val clean = validator.validateFrame(frameWithOneInstance(limits))
        assertTrue(clean.isClean)
        assertEquals(0, validator.consecutiveCorruptFrames)
    }

    @Test
    fun validatorThresholdMustBePositive() {
        assertThrows(IllegalArgumentException::class.java) {
            BxrPluginQuarantine(0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BxrPluginQuarantine(-2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BxrAbiFrameValidator(limits(), quarantineThreshold = 0)
        }
    }

    @Test
    fun limitsRejectOutOfRangeCapacities() {
        assertThrows(IllegalArgumentException::class.java) {
            BxrFrameLimits(maxInstances = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BxrFrameLimits(maxDraws = BxrAbi.MAX_DRAWS_CAP + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BxrFrameLimits(maxEvents = -1)
        }
    }
}
