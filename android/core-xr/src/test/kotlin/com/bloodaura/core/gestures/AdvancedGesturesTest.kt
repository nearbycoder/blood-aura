package com.bloodaura.core.gestures

import com.bloodaura.core.hardware.GazeRay
import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class AdvancedGesturesTest {

    // ── Shared fixtures ─────────────────────────────────────────────────────

    private fun baseMicroJoints(): MutableMap<HandJointType, Vec3> = linkedMapOf(
        HandJointType.WRIST to Vec3(0f, 0f, 0f),
        HandJointType.PALM to Vec3(0f, 0f, 0.05f),
        HandJointType.MIDDLE_PROXIMAL to Vec3(0f, 0f, 0.105f),
        HandJointType.INDEX_PROXIMAL to Vec3(0.032f, 0f, 0.100f),
        HandJointType.INDEX_INTERMEDIATE to Vec3(0.032f, 0f, 0.150f),
        HandJointType.INDEX_DISTAL to Vec3(0.032f, 0f, 0.180f),
        HandJointType.INDEX_TIP to Vec3(0.032f, 0f, 0.200f),
        HandJointType.MIDDLE_TIP to Vec3(0f, 0f, 0.211f),
        HandJointType.RING_TIP to Vec3(-0.024f, 0f, 0.200f),
        HandJointType.LITTLE_TIP to Vec3(-0.048f, 0f, 0.173f),
        HandJointType.THUMB_TIP to Vec3(0.095f, 0f, 0.095f),
    )

    private val openThumb = Vec3(0.095f, 0f, 0.095f)
    private val indexTip = Vec3(0.032f, 0f, 0.200f)

    private fun microHand(
        thumbTip: Vec3,
        side: HandSide = HandSide.RIGHT,
    ): HandSnapshot {
        val joints = baseMicroJoints()
        joints[HandJointType.THUMB_TIP] = thumbTip
        return HandSnapshot(side = side, joints = joints)
    }

    private fun frame(t: Long, vararg hands: HandSnapshot): HandFrame =
        HandFrame(timestampMillis = t, hands = hands.toList())

    private fun pointerHand(
        indexTipPoint: Vec3,
        pinch: Boolean,
        side: HandSide = HandSide.RIGHT,
    ): HandSnapshot {
        val joints = linkedMapOf(
            HandJointType.WRIST to Vec3.ZERO,
            HandJointType.PALM to Vec3(0f, 0f, 0.05f),
            HandJointType.MIDDLE_PROXIMAL to Vec3(0f, 0f, 0.105f),
            HandJointType.INDEX_PROXIMAL to Vec3(0.03f, 0f, 0.09f),
            HandJointType.INDEX_TIP to indexTipPoint,
            HandJointType.THUMB_TIP to if (pinch) {
                indexTipPoint + Vec3(-0.01f, 0f, 0f)
            } else {
                indexTipPoint + Vec3(-0.06f, 0f, -0.02f)
            },
        )
        return HandSnapshot(side = side, joints = joints)
    }

    private fun pinchHand(
        pinch: Boolean,
        side: HandSide = HandSide.RIGHT,
    ): HandSnapshot {
        val tip = Vec3(0.032f, 0f, 0.200f)
        return pointerHand(tip, pinch, side)
    }

    private fun hoverPoint(key: AirKey, depth: Float = 0.05f): Vec3 =
        key.center + key.normal * depth

    private fun pokePoint(key: AirKey, depth: Float = 0.005f): Vec3 =
        key.center + key.normal * depth

    private fun gazeRayAt(x: Float, y: Float = 0f, z: Float = 3f): GazeRay =
        GazeRay(origin = Vec3.ZERO, direction = Vec3(x, y, z).normalized())

    private fun target(
        id: String,
        x: Float,
        panelId: String? = "cinema",
        half: Float = 0.01f,
    ): GazeTarget = GazeTarget(
        id = id,
        panelId = panelId,
        center = Vec3(x, 0f, 3f),
        halfWidthMeters = half,
        halfHeightMeters = half,
    )

    private fun variance(values: List<Float>): Double {
        if (values.isEmpty()) return 0.0
        val mean = values.sumOf { it.toDouble() } / values.size
        var sum = 0.0
        for (v in values) {
            val d = v.toDouble() - mean
            sum += d * d
        }
        return sum / values.size
    }

    // ── MicroGestureRecognizer ─────────────────────────────────────────────

    @Test
    fun microGestures_indexThumbQuickTap_emitsSelect() {
        val recognizer = MicroGestureRecognizer()
        val contact = Vec3(0.040f, 0f, 0.205f)

        assertTrue(recognizer.process(frame(0, microHand(openThumb))).isEmpty())
        assertTrue(recognizer.process(frame(16, microHand(contact))).isEmpty())

        val releaseEvents = recognizer.process(frame(80, microHand(openThumb)))
        val select = releaseEvents.filterIsInstance<MicroGestureEvent.Select>().single()
        assertEquals(MicroGestureType.SELECT, select.type)
        assertEquals(HandSide.RIGHT, select.hand)
        assertEquals(80L, select.timestampMillis)
        assertEquals(MicroGestureType.SELECT, recognizer.state.value.lastGesture)

        // A long press on the index finger is not a quick tap.
        recognizer.process(frame(140, microHand(contact)))
        val longRelease = recognizer.process(frame(600, microHand(openThumb)))
        assertTrue(longRelease.filterIsInstance<MicroGestureEvent.Select>().isEmpty())
    }

    @Test
    fun microGestures_middleThumbSnap_emitsBack() {
        val recognizer = MicroGestureRecognizer()
        val contact = Vec3(0.008f, 0f, 0.213f)

        assertTrue(recognizer.process(frame(0, microHand(openThumb))).isEmpty())
        assertTrue(recognizer.process(frame(16, microHand(contact))).isEmpty())

        val releaseEvents = recognizer.process(frame(32, microHand(openThumb)))
        val back = releaseEvents.filterIsInstance<MicroGestureEvent.Back>().single()
        assertEquals(MicroGestureType.BACK, back.type)
        assertEquals(HandSide.RIGHT, back.hand)
        assertEquals(32L, back.timestampMillis)
        assertTrue(releaseEvents.filterIsInstance<MicroGestureEvent.Select>().isEmpty())

        // Holding the middle finger contact too long is not a snap.
        recognizer.process(frame(100, microHand(contact)))
        val longRelease = recognizer.process(frame(420, microHand(openThumb)))
        assertTrue(longRelease.filterIsInstance<MicroGestureEvent.Back>().isEmpty())
    }

    @Test
    fun microGestures_ringThumbDoubleTap_emitsSummonVoiceOrb() {
        val recognizer = MicroGestureRecognizer()
        val contact = Vec3(-0.020f, 0f, 0.204f)

        recognizer.process(frame(0, microHand(openThumb)))
        assertTrue(recognizer.process(frame(16, microHand(contact))).isEmpty())
        assertTrue(recognizer.process(frame(80, microHand(openThumb))).isEmpty())

        assertTrue(recognizer.process(frame(160, microHand(contact))).isEmpty())
        val secondRelease = recognizer.process(frame(220, microHand(openThumb)))
        val summon = secondRelease.filterIsInstance<MicroGestureEvent.SummonVoiceOrb>().single()
        assertEquals(MicroGestureType.SUMMON_VOICE_ORB, summon.type)
        assertEquals(220L, summon.timestampMillis)

        // A single later tap does not summon again.
        recognizer.process(frame(1000, microHand(contact)))
        assertTrue(
            recognizer.process(frame(1050, microHand(openThumb)))
                .filterIsInstance<MicroGestureEvent.SummonVoiceOrb>().isEmpty(),
        )
        // Two taps separated by more than the double-tap window do not combine.
        recognizer.process(frame(1600, microHand(contact)))
        assertTrue(
            recognizer.process(frame(1650, microHand(openThumb)))
                .filterIsInstance<MicroGestureEvent.SummonVoiceOrb>().isEmpty(),
        )
    }

    @Test
    fun microGestures_pinkyThumbHold_emitsToggleDimmingWheelOnce() {
        val recognizer = MicroGestureRecognizer()
        val contact = Vec3(-0.044f, 0f, 0.177f)

        recognizer.process(frame(0, microHand(openThumb)))
        recognizer.process(frame(16, microHand(contact)))
        assertTrue(recognizer.process(frame(200, microHand(contact))).isEmpty())
        assertTrue(recognizer.process(frame(420, microHand(contact))).isEmpty())

        val holdEvents = recognizer.process(frame(440, microHand(contact)))
        val toggle = holdEvents.filterIsInstance<MicroGestureEvent.ToggleDimmingWheel>().single()
        assertEquals(MicroGestureType.TOGGLE_DIMMING_WHEEL, toggle.type)
        assertEquals(440L, toggle.timestampMillis)

        // Latched until release.
        assertTrue(
            recognizer.process(frame(600, microHand(contact)))
                .filterIsInstance<MicroGestureEvent.ToggleDimmingWheel>().isEmpty(),
        )
        assertTrue(recognizer.process(frame(620, microHand(openThumb))).isEmpty())

        // Releasing re-arms the hold.
        recognizer.process(frame(700, microHand(contact)))
        val secondHold = recognizer.process(frame(1140, microHand(contact)))
        assertEquals(
            1,
            secondHold.filterIsInstance<MicroGestureEvent.ToggleDimmingWheel>().size,
        )
    }

    @Test
    fun microGestures_thumbSlideAlongIndex_emitsContinuousPrecisionScroll() {
        val recognizer = MicroGestureRecognizer()
        val onTip = Vec3(0.032f, 0f, 0.200f)

        recognizer.process(frame(0, microHand(openThumb)))
        recognizer.process(frame(16, microHand(onTip)))

        // First 4 mm is below the 8 mm activation threshold.
        val belowActivation = recognizer.process(frame(32, microHand(Vec3(0.032f, 0f, 0.196f))))
        assertTrue(belowActivation.filterIsInstance<MicroGestureEvent.PrecisionScroll>().isEmpty())
        assertNull(recognizer.state.value.activeScrollHand)

        // Crossing 8 mm activates scrolling and emits the accumulated delta.
        val activated = recognizer.process(frame(48, microHand(Vec3(0.032f, 0f, 0.192f))))
        val firstScroll = activated.filterIsInstance<MicroGestureEvent.PrecisionScroll>().single()
        assertTrue(firstScroll.delta < 0f)
        assertEquals(firstScroll.delta, firstScroll.cumulativeDelta, 1e-4f)
        assertEquals(HandSide.RIGHT, recognizer.state.value.activeScrollHand)

        // Further sliding emits continuous incremental deltas.
        val continued = recognizer.process(frame(64, microHand(Vec3(0.032f, 0f, 0.188f))))
        val secondScroll = continued.filterIsInstance<MicroGestureEvent.PrecisionScroll>().single()
        assertTrue(secondScroll.delta < 0f)
        assertEquals(firstScroll.cumulativeDelta + secondScroll.delta, secondScroll.cumulativeDelta, 1e-4f)
        assertTrue(abs(secondScroll.delta) < abs(firstScroll.delta))

        val release = recognizer.process(frame(80, microHand(openThumb)))
        val ended = release.filterIsInstance<MicroGestureEvent.PrecisionScrollEnded>().single()
        assertEquals(secondScroll.cumulativeDelta, ended.totalDelta, 1e-4f)
        assertTrue(release.filterIsInstance<MicroGestureEvent.Select>().isEmpty())
        assertNull(recognizer.state.value.activeScrollHand)
    }

    // ── OneEuroFilter3D ────────────────────────────────────────────────────

    @Test
    fun oneEuro_passesFirstSampleAndHandlesInvalidTimestamps() {
        val filter = OneEuroFilter3D()
        assertFalse(filter.isInitialized)
        assertNull(filter.current)

        val first = Vec3(0.1f, 0.2f, 0.3f)
        val out = filter.filter(first, 0f)
        assertEquals(first.x, out.x, 1e-6f)
        assertEquals(first.y, out.y, 1e-6f)
        assertEquals(first.z, out.z, 1e-6f)
        assertTrue(filter.isInitialized)
        assertEquals(out, filter.current)

        // Duplicate and out-of-order timestamps hold the previous output.
        assertEquals(out, filter.filter(Vec3(9f, 9f, 9f), 0f))
        assertEquals(out, filter.filter(Vec3(9f, 9f, 9f), -1f))

        // Non-finite input never poisons the filter state.
        val afterNan = filter.filter(Vec3(Float.NaN, 0f, 0f), 0.016f)
        assertTrue(afterNan.isFinite)

        filter.reset()
        assertFalse(filter.isInitialized)
        val restarted = filter.filter(Vec3(2f, 3f, 4f), 1f)
        assertEquals(2f, restarted.x, 1e-6f)
    }

    @Test
    fun oneEuro_constantSignalConvergesExactly() {
        val filter = OneEuroFilter3D(minCutoffHz = 1f, beta = 0.5f)
        val constant = Vec3(1.5f, -0.5f, 2.5f)
        filter.filter(constant, 0f)
        for (i in 1..120) {
            val out = filter.filter(constant, i / 60f)
            assertEquals(constant.x, out.x, 1e-5f)
            assertEquals(constant.y, out.y, 1e-5f)
            assertEquals(constant.z, out.z, 1e-5f)
        }
    }

    @Test
    fun oneEuro_stepResponseSmoothsThenConverges() {
        val filter = OneEuroFilter3D(minCutoffHz = 1f, beta = 0f, derivativeCutoffHz = 1f)
        filter.filter(Vec3.ZERO, 0f)
        val target = Vec3(1f, 0f, 0f)
        var previous = 0f
        var afterFirstStep = 0f
        var finalValue = 0f
        for (i in 1..300) {
            val out = filter.filter(target, i / 60f)
            if (i == 1) afterFirstStep = out.x
            assertTrue("filter should rise monotonically", out.x >= previous - 1e-6f)
            assertTrue("filter must not overshoot", out.x <= 1.0001f)
            previous = out.x
            finalValue = out.x
        }
        assertTrue(afterFirstStep > 0f)
        assertTrue("step should be smoothed: $afterFirstStep", afterFirstStep < 0.25f)
        assertTrue("filter should converge: $finalValue", finalValue > 0.99f)
    }

    @Test
    fun oneEuro_fastMotionRaisesCutoffAndTracksFaster() {
        val stationary = OneEuroFilter3D(minCutoffHz = 1f, beta = 0f)
        val adaptive = OneEuroFilter3D(minCutoffHz = 1f, beta = 2f)
        for (i in 0..5) {
            val t = i / 60f
            stationary.filter(Vec3.ZERO, t)
            adaptive.filter(Vec3.ZERO, t)
        }
        val stepTime = 6 / 60f
        val stationaryOut = stationary.filter(Vec3(1f, 0f, 0f), stepTime)
        val adaptiveOut = adaptive.filter(Vec3(1f, 0f, 0f), stepTime)
        assertTrue(
            "adaptive filter should respond faster: ${adaptiveOut.x} vs ${stationaryOut.x}",
            adaptiveOut.x > stationaryOut.x + 0.1f,
        )
    }

    @Test
    fun oneEuro_reducesHighFrequencyJitterVariance() {
        val filter = OneEuroFilter3D(minCutoffHz = 1f, beta = 0.7f, derivativeCutoffHz = 1f)
        val rawXs = mutableListOf<Float>()
        val filteredXs = mutableListOf<Float>()
        for (i in 0..119) {
            val jitter = if (i % 2 == 0) 0.005f else -0.005f
            val raw = Vec3(0.5f + jitter, 0f, 0f)
            val out = filter.filter(raw, i / 60f)
            if (i >= 10) {
                rawXs += raw.x
                filteredXs += out.x
            }
        }
        val rawVariance = variance(rawXs)
        val filteredVariance = variance(filteredXs)
        assertTrue(rawVariance > 0.0)
        assertTrue(
            "One-Euro should damp jitter: raw=$rawVariance filtered=$filteredVariance",
            filteredVariance < rawVariance * 0.5,
        )
    }

    // ── SpatialAirKeyboard ─────────────────────────────────────────────────

    @Test
    fun airKeyboard_layoutIsCurvedWithQwertyAndSymbolLayers() {
        val config = AirKeyboardConfig()
        val layout = AirKeyboardLayout(config)

        assertEquals(32, layout.letterKeys.size)
        assertEquals(32, layout.symbolKeys.size)
        assertEquals(64, layout.keys.size)
        assertNotNull(layout.key("Q", KeyboardLayer.LETTERS))
        assertNotNull(layout.key("P", KeyboardLayer.LETTERS))
        assertNotNull(layout.key("1", KeyboardLayer.SYMBOLS))
        assertNotNull(layout.key("VOICE", KeyboardLayer.LETTERS))
        assertNotNull(layout.key("VOICE", KeyboardLayer.SYMBOLS))

        val q = layout.key("Q", KeyboardLayer.LETTERS)!!
        val p = layout.key("P", KeyboardLayer.LETTERS)!!
        val t = layout.key("T", KeyboardLayer.LETTERS)!!
        assertTrue(q.center.x < 0f)
        assertTrue(p.center.x > 0f)
        assertTrue(t.center.x > q.center.x)
        assertTrue(p.center.x > t.center.x)
        assertTrue("edges curve back toward viewer", q.center.z < t.center.z)
        assertTrue("keys sit below eye line", q.center.y < 0f)
        assertTrue("normal faces the viewer", q.normal.z < 0f)
        assertTrue(
            "key centre lies on the curved surface",
            abs(sqrt(q.center.x * q.center.x + q.center.z * q.center.z) - config.arcRadiusMeters) < 1e-4f,
        )

        // Hitbox checks: hover band vs poke band and key boundaries.
        assertEquals(q, layout.hitTest(hoverPoint(q, 0.05f), KeyboardLayer.LETTERS))
        assertNull(layout.hitTest(hoverPoint(q, 0.05f), KeyboardLayer.LETTERS, requirePoke = true))
        assertEquals(q, layout.hitTest(pokePoint(q, 0.005f), KeyboardLayer.LETTERS, requirePoke = true))
        assertEquals(p, layout.hitTest(hoverPoint(p, 0.03f), KeyboardLayer.LETTERS))
        assertNull(layout.hitTest(hoverPoint(q, 0.20f), KeyboardLayer.LETTERS))
        assertNull(layout.hitTest(Vec3(0f, q.center.y, 0.20f), KeyboardLayer.LETTERS))
        assertNull(layout.hitTest(Vec3(0f, 5f, 0.42f), KeyboardLayer.LETTERS))
    }

    @Test
    fun airKeyboard_pokeTypingHandlesShiftSymbolsBackspaceAndVoice() {
        val keyboard = SpatialAirKeyboard()
        val layout = keyboard.layout
        val far = Vec3(0f, -0.35f, 0.25f)

        fun press(t: Long, point: Vec3): List<AirKeyboardEvent> =
            keyboard.process(frame(t, pointerHand(point, pinch = false)))

        // Enter q via poke (unshifted letters are lowercase).
        assertTrue(press(0, far).isEmpty())
        val qEvents = press(16, pokePoint(layout.key("Q", KeyboardLayer.LETTERS)!!))
        val qEntered = qEvents.filterIsInstance<AirKeyboardEvent.KeyEntered>().single()
        assertEquals(KeyInputMethod.POKE, qEntered.method)
        assertEquals("q", qEntered.insertedText)
        assertEquals("q", keyboard.state.value.text)
        assertEquals(HapticPattern.LIGHT_TICK, qEntered.feedback?.haptic)
        assertEquals(AudioCue.KEY_CLICK, qEntered.feedback?.audioCue)

        // Staying deep on the same key does not repeat.
        assertTrue(
            press(32, pokePoint(layout.key("Q", KeyboardLayer.LETTERS)!!))
                .filterIsInstance<AirKeyboardEvent.KeyEntered>().isEmpty(),
        )

        // Jumping directly to W fires w.
        val wEvents = press(48, pokePoint(layout.key("W", KeyboardLayer.LETTERS)!!))
        assertEquals("w", wEvents.filterIsInstance<AirKeyboardEvent.KeyEntered>().single().insertedText)
        assertEquals("qw", keyboard.state.value.text)

        press(64, far)
        val delEvents = press(80, pokePoint(layout.key("BACKSPACE", KeyboardLayer.LETTERS)!!))
        val del = delEvents.filterIsInstance<AirKeyboardEvent.KeyEntered>().single()
        assertEquals("", del.insertedText)
        assertEquals("q", keyboard.state.value.text)
        assertEquals(AudioCue.BACKSPACE, del.feedback?.audioCue)

        // Shift is one-shot for the next letter.
        press(96, far)
        press(112, pokePoint(layout.key("SHIFT", KeyboardLayer.LETTERS)!!))
        assertTrue(keyboard.state.value.shiftActive)
        press(128, far)
        val aEvents = press(144, pokePoint(layout.key("A", KeyboardLayer.LETTERS)!!))
        assertEquals("A", aEvents.filterIsInstance<AirKeyboardEvent.KeyEntered>().single().insertedText)
        assertFalse(keyboard.state.value.shiftActive)
        assertEquals("qA", keyboard.state.value.text)

        // Toggle to the symbol layer, type "1", and toggle back.
        press(160, far)
        press(176, pokePoint(layout.key("LAYER", KeyboardLayer.LETTERS)!!))
        assertEquals(KeyboardLayer.SYMBOLS, keyboard.state.value.layer)
        press(192, pokePoint(layout.key("1", KeyboardLayer.SYMBOLS)!!))
        assertEquals("qA1", keyboard.state.value.text)
        press(208, far)
        press(224, pokePoint(layout.key("LAYER", KeyboardLayer.SYMBOLS)!!))
        assertEquals(KeyboardLayer.LETTERS, keyboard.state.value.layer)

        // Voice-dictation handoff key.
        press(240, far)
        val voiceEvents = press(256, pokePoint(layout.key("VOICE", KeyboardLayer.LETTERS)!!))
        val voice = voiceEvents.filterIsInstance<AirKeyboardEvent.VoiceDictationRequested>().single()
        assertEquals("VOICE", voice.key.id)
        assertEquals(HandSide.RIGHT, voice.hand)
        assertEquals(HapticPattern.LONG_PULSE, voice.feedback?.haptic)
        assertEquals(AudioCue.VOICE_START, voice.feedback?.audioCue)
        assertEquals("qA1", keyboard.state.value.text)
    }

    @Test
    fun airKeyboard_pinchTapEntersHoveredKeyWithoutPoke() {
        val keyboard = SpatialAirKeyboard()
        val layout = keyboard.layout
        val g = layout.key("G", KeyboardLayer.LETTERS)!!
        val hover = hoverPoint(g, 0.05f)

        val hoverEvents = keyboard.process(frame(0, pointerHand(hover, pinch = false)))
        val hovered = hoverEvents.filterIsInstance<AirKeyboardEvent.KeyHovered>().single()
        assertEquals("G", hovered.key.id)
        assertTrue(hoverEvents.filterIsInstance<AirKeyboardEvent.KeyEntered>().isEmpty())
        assertEquals("G", keyboard.state.value.hoveredKeyId)

        // Pinch starts over the hovered key; nothing committed until release.
        val pinchStartEvents = keyboard.process(frame(16, pointerHand(hover, pinch = true)))
        assertTrue(pinchStartEvents.filterIsInstance<AirKeyboardEvent.KeyEntered>().isEmpty())
        assertTrue(keyboard.state.value.pinching)
        assertEquals(listOf("G"), keyboard.state.value.swipePathIds)

        val releaseEvents = keyboard.process(frame(48, pointerHand(hover, pinch = false)))
        val entered = releaseEvents.filterIsInstance<AirKeyboardEvent.KeyEntered>().single()
        assertEquals(KeyInputMethod.PINCH_TAP, entered.method)
        assertEquals("g", entered.insertedText)
        assertEquals("g", keyboard.state.value.text)
        assertFalse(keyboard.state.value.pinching)

        // Poke H, then a quick pinch on H is suppressed to avoid double entry.
        keyboard.process(frame(64, framePointerFar()))
        val h = layout.key("H", KeyboardLayer.LETTERS)!!
        val hPoke = keyboard.process(frame(80, pointerHand(pokePoint(h), pinch = false)))
        assertEquals("h", hPoke.filterIsInstance<AirKeyboardEvent.KeyEntered>().single().insertedText)
        assertEquals("gh", keyboard.state.value.text)
        keyboard.process(frame(96, pointerHand(hoverPoint(h), pinch = false)))
        keyboard.process(frame(112, pointerHand(hoverPoint(h), pinch = true)))
        val suppressed = keyboard.process(frame(128, pointerHand(hoverPoint(h), pinch = false)))
        assertTrue(suppressed.filterIsInstance<AirKeyboardEvent.KeyEntered>().isEmpty())
        assertEquals("gh", keyboard.state.value.text)
    }

    private fun framePointerFar(): HandSnapshot =
        pointerHand(Vec3(0f, -0.35f, 0.25f), pinch = false)

    @Test
    fun airKeyboard_swipePathPredictsAndCommitsWords() {
        val keyboard = SpatialAirKeyboard(AirKeyboardConfig(swipeMinDistanceMeters = 0.08f))
        val layout = keyboard.layout
        val far = Vec3(0f, -0.35f, 0.25f)

        fun key(id: String): AirKey = layout.key(id, KeyboardLayer.LETTERS)!!
        fun swipePoint(id: String): Vec3 = hoverPoint(key(id), 0.04f)

        // Swipe H → E → L → O while pinching.
        var t = 0L
        val hStart = keyboard.process(frame(t, pointerHand(swipePoint("H"), pinch = true)))
        assertTrue(hStart.filterIsInstance<AirKeyboardEvent.KeyEntered>().isEmpty())
        assertTrue(keyboard.state.value.pinching)
        assertEquals(listOf("H"), keyboard.state.value.swipePathIds)

        val path = listOf("E", "L", "O")
        for (id in path) {
            t += 16
            val events = keyboard.process(frame(t, pointerHand(swipePoint(id), pinch = true)))
            assertTrue(events.filterIsInstance<AirKeyboardEvent.KeyEntered>().isEmpty())
        }
        t += 16
        assertEquals(listOf("H", "E", "L", "O"), keyboard.state.value.swipePathIds)
        assertNotNull(keyboard.state.value.swipePredictions.firstOrNull())
        assertEquals("hello", keyboard.state.value.swipePredictions.first())

        val commitEvents = keyboard.process(frame(t, pointerHand(swipePoint("O"), pinch = false)))
        val swipe = commitEvents.filterIsInstance<AirKeyboardEvent.SwipeCompleted>().single()
        assertEquals("hello", swipe.committedWord)
        assertEquals("hello ", swipe.insertedText)
        assertEquals(listOf("H", "E", "L", "O"), swipe.keys.map { it.id })
        assertEquals(HapticPattern.DOUBLE_TICK, swipe.feedback?.haptic)
        assertEquals(AudioCue.WORD_COMMIT, swipe.feedback?.audioCue)
        assertEquals("hello ", keyboard.state.value.text)
        assertEquals("hello", keyboard.state.value.lastCommittedWord)
        assertFalse(keyboard.state.value.pinching)
        assertTrue(keyboard.state.value.swipePathIds.isEmpty())

        // Second swipe: W → O → R → L → D.
        t += 16
        keyboard.process(frame(t, pointerHand(far, pinch = false)))
        t += 16
        keyboard.process(frame(t, pointerHand(swipePoint("W"), pinch = true)))
        for (id in listOf("O", "R", "L", "D")) {
            t += 16
            keyboard.process(frame(t, pointerHand(swipePoint(id), pinch = true)))
        }
        assertEquals("world", keyboard.state.value.swipePredictions.first())
        t += 16
        val secondCommit = keyboard.process(frame(t, pointerHand(swipePoint("D"), pinch = false)))
        val secondSwipe = secondCommit.filterIsInstance<AirKeyboardEvent.SwipeCompleted>().single()
        assertEquals("world", secondSwipe.committedWord)
        assertEquals("hello world ", keyboard.state.value.text)
    }

    @Test
    fun swipePredictor_scoresBuiltInDictionary() {
        val predictor = SwipeWordPredictor()
        assertEquals("hello", predictor.predict(listOf("H", "E", "L", "O")).first())
        assertEquals("world", predictor.predict(listOf("w", "o", "r", "l", "d")).first())
        assertEquals("blood", predictor.predict(listOf("B", "L", "O", "D")).first())
        assertTrue(predictor.predict(emptyList()).isEmpty())
        assertTrue(predictor.predict(listOf("1", "2")).isEmpty())
        val limited = predictor.predict(listOf("H", "E", "L", "O"), limit = 2)
        assertTrue(limited.size <= 2)
        assertEquals("hello", limited.first())
    }

    // ── GazePinchFusionResolver ────────────────────────────────────────────

    private fun gazeConfig(
        minCutoffHz: Float = 1f,
        beta: Float = 0.7f,
        derivativeCutoffHz: Float = 1f,
        eyeWeight: Float = 0.65f,
    ): GazeFusionConfig = GazeFusionConfig(
        minCutoffHz = minCutoffHz,
        beta = beta,
        derivativeCutoffHz = derivativeCutoffHz,
        eyeWeight = eyeWeight,
        magneticRadiusDeg = 0.5f,
        magneticHysteresisDeg = 0.35f,
        dwellMillis = 120L,
        releaseGraceMillis = 100L,
    )

    @Test
    fun gazeFusion_magneticDwellLocksSmallDistantTarget() {
        val resolver = GazePinchFusionResolver(
            initialTargets = listOf(target("A", 0f), target("B", 0.05f)),
            initialConfig = gazeConfig(),
        )
        val events = mutableListOf<GazeFusionEvent>()
        // 0.02 m off-centre is outside the 0.01 m half-width but inside magnetic capture.
        for (i in 0..15) {
            val t = i * 16L
            events += resolver.update(t, headRay = gazeRayAt(0.02f), eyeRay = null, handFrame = null)
            if (t < 120L) {
                assertNull(resolver.state.value.lockedTargetId)
            }
        }
        val focus = events.filterIsInstance<GazeFusionEvent.FocusChanged>().single()
        assertNull(focus.previousTargetId)
        assertEquals("A", focus.targetId)
        assertEquals("cinema", focus.panelId)
        assertNotNull(focus.gazePoint)
        assertEquals(3.0f, focus.distanceMeters ?: 0f, 0.02f)

        val state = resolver.state.value
        assertEquals("A", state.lockedTargetId)
        assertEquals("cinema", state.lockedPanelId)
        assertEquals("A", state.candidateTargetId)
        assertEquals(1f, state.dwellProgress, 1e-4f)
        assertNotNull(state.filteredRay)
        assertEquals(3.0f, state.distanceMeters ?: 0f, 0.02f)
    }

    @Test
    fun gazeFusion_hysteresisKeepsAnchorUntilClearSwitchAndDwell() {
        val resolver = GazePinchFusionResolver(
            initialTargets = listOf(target("A", 0f), target("B", 0.05f)),
            initialConfig = gazeConfig(minCutoffHz = 20f, beta = 0f, derivativeCutoffHz = 20f),
        )
        var t = 0L
        repeat(10) {
            resolver.update(t, headRay = gazeRayAt(0f), eyeRay = null, handFrame = null)
            t += 16L
        }
        assertEquals("A", resolver.state.value.lockedTargetId)

        // Between A and B: B has a smaller angular error, but not enough to beat hysteresis.
        repeat(12) {
            val events = resolver.update(t, headRay = gazeRayAt(0.03f), eyeRay = null, handFrame = null)
            assertTrue(events.filterIsInstance<GazeFusionEvent.FocusChanged>().isEmpty())
            assertEquals("A", resolver.state.value.lockedTargetId)
            t += 16L
        }

        // Aim squarely at B: A falls outside its extended capture radius, then B locks after dwell.
        val switchEvents = mutableListOf<GazeFusionEvent>()
        repeat(14) {
            switchEvents += resolver.update(t, headRay = gazeRayAt(0.05f), eyeRay = null, handFrame = null)
            t += 16L
        }
        val focusEvents = switchEvents.filterIsInstance<GazeFusionEvent.FocusChanged>()
        assertEquals(1, focusEvents.size)
        assertEquals("A", focusEvents.single().previousTargetId)
        assertEquals("B", focusEvents.single().targetId)
        assertEquals("B", resolver.state.value.lockedTargetId)
    }

    @Test
    fun gazeFusion_releaseGraceDelaysUnlockAfterAimingAway() {
        val resolver = GazePinchFusionResolver(
            initialTargets = listOf(target("A", 0f)),
            initialConfig = gazeConfig(minCutoffHz = 20f, beta = 0f, derivativeCutoffHz = 20f),
        )
        var t = 0L
        repeat(10) {
            resolver.update(t, headRay = gazeRayAt(0f), eyeRay = null, handFrame = null)
            t += 16L
        }
        assertEquals("A", resolver.state.value.lockedTargetId)

        val away = gazeRayAt(0.5f)
        val earlyEvents = mutableListOf<GazeFusionEvent>()
        repeat(4) {
            earlyEvents += resolver.update(t, headRay = away, eyeRay = null, handFrame = null)
            t += 16L
        }
        assertTrue(earlyEvents.filterIsInstance<GazeFusionEvent.FocusChanged>().isEmpty())
        assertEquals("A", resolver.state.value.lockedTargetId)

        val lateEvents = mutableListOf<GazeFusionEvent>()
        repeat(8) {
            lateEvents += resolver.update(t, headRay = away, eyeRay = null, handFrame = null)
            t += 16L
        }
        val focus = lateEvents.filterIsInstance<GazeFusionEvent.FocusChanged>().single()
        assertEquals("A", focus.previousTargetId)
        assertNull(focus.targetId)
        assertNull(resolver.state.value.lockedTargetId)
        assertNull(resolver.state.value.candidateTargetId)
        assertEquals(0f, resolver.state.value.dwellProgress, 1e-4f)
    }

    @Test
    fun gazeFusion_pinchSelectsLockedTargetOncePerPinch() {
        val resolver = GazePinchFusionResolver(
            initialTargets = listOf(target("A", 0f, panelId = "browser")),
            initialConfig = gazeConfig(minCutoffHz = 20f, beta = 0f, derivativeCutoffHz = 20f),
        )
        val ray = gazeRayAt(0f)
        var t = 0L
        repeat(10) {
            resolver.update(t, headRay = ray, eyeRay = null, handFrame = null)
            t += 16L
        }
        assertEquals("A", resolver.state.value.lockedTargetId)

        val pinchFrame1 = frame(t, pinchHand(pinch = true))
        val selectEvents = resolver.update(t, headRay = ray, eyeRay = null, handFrame = pinchFrame1)
        val selected = selectEvents.filterIsInstance<GazeFusionEvent.PinchSelected>().single()
        assertEquals("A", selected.targetId)
        assertEquals("browser", selected.panelId)
        assertEquals(HandSide.RIGHT, selected.hand)
        assertTrue(selected.locked)
        assertEquals(3.0f, selected.distanceMeters, 0.02f)
        assertTrue(resolver.state.value.pinchActive)
        assertEquals(HandSide.RIGHT, resolver.state.value.pinchingHand)
        t += 16L

        // Held pinch does not re-fire.
        val held = resolver.update(t, headRay = ray, eyeRay = null, handFrame = frame(t, pinchHand(pinch = true)))
        assertTrue(held.filterIsInstance<GazeFusionEvent.PinchSelected>().isEmpty())
        t += 16L

        // Release then pinch again fires a second selection.
        resolver.update(t, headRay = ray, eyeRay = null, handFrame = frame(t, pinchHand(pinch = false)))
        assertFalse(resolver.state.value.pinchActive)
        t += 16L
        val second = resolver.update(
            t,
            headRay = ray,
            eyeRay = null,
            handFrame = frame(t, pinchHand(pinch = true)),
        )
        assertEquals(1, second.filterIsInstance<GazeFusionEvent.PinchSelected>().size)
    }

    @Test
    fun gazeFusion_pinchBeforeLockSelectsMagneticCandidate() {
        val resolver = GazePinchFusionResolver(
            initialTargets = listOf(target("A", 0f)),
            initialConfig = gazeConfig(),
        )
        val ray = gazeRayAt(0.02f)
        val events = resolver.update(0L, headRay = ray, eyeRay = null, handFrame = frame(0L, pinchHand(pinch = true)))
        val selected = events.filterIsInstance<GazeFusionEvent.PinchSelected>().single()
        assertEquals("A", selected.targetId)
        assertFalse(selected.locked)
        assertNull(resolver.state.value.lockedTargetId)
    }

    @Test
    fun gazeFusion_eyeRayWeightOverridesHeadRay() {
        val resolver = GazePinchFusionResolver(
            initialTargets = listOf(target("A", 0f)),
            initialConfig = gazeConfig(minCutoffHz = 20f, beta = 0f, derivativeCutoffHz = 20f, eyeWeight = 1f),
        )
        var t = 0L
        repeat(10) {
            resolver.update(t, headRay = gazeRayAt(1f), eyeRay = gazeRayAt(0f), handFrame = null)
            t += 16L
        }
        assertEquals("A", resolver.state.value.lockedTargetId)
    }

    @Test
    fun gazeFusion_oneEuroSmoothsRayJitter() {
        val resolver = GazePinchFusionResolver(
            initialTargets = emptyList(),
            initialConfig = gazeConfig(),
        )
        val rawXs = mutableListOf<Float>()
        val filteredXs = mutableListOf<Float>()
        for (i in 0..119) {
            val t = i * 16L
            val jitter = if (i % 2 == 0) 0.003f else -0.003f
            val ray = gazeRayAt(jitter)
            val events = resolver.update(t, headRay = ray, eyeRay = null, handFrame = null)
            assertTrue(events.isEmpty())
            if (i >= 10) {
                rawXs += ray.direction.normalized().x
                filteredXs += resolver.state.value.filteredRay!!.direction.x
            }
        }
        val rawVariance = variance(rawXs)
        val filteredVariance = variance(filteredXs)
        assertTrue(rawVariance > 0.0)
        assertTrue(
            "filtered ray should be calmer: raw=$rawVariance filtered=$filteredVariance",
            filteredVariance < rawVariance * 0.5,
        )
    }
}
