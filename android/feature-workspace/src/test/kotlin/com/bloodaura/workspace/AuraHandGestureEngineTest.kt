package com.bloodaura.workspace

import com.bloodaura.core.hardware.AuraHandGestureEngine
import com.bloodaura.core.hardware.FlickDirection
import com.bloodaura.core.hardware.GazeRay
import com.bloodaura.core.hardware.GestureEvent
import com.bloodaura.core.hardware.GestureType
import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandGestureConfig
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.PuckEvent
import com.bloodaura.core.hardware.PuckTouchAction
import com.bloodaura.core.hardware.PuckTouchInput
import com.bloodaura.core.hardware.PuckTouchpadController
import com.bloodaura.core.hardware.Vec3
import com.bloodaura.core.protocol.PalmMenuHand
import com.bloodaura.core.protocol.PuckTouchpadMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AuraHandGestureEngineTest {

    // ── 26-joint synthetic hand fixture ────────────────────────────────────

    private fun hand(
        side: HandSide = HandSide.LEFT,
        origin: Vec3 = Vec3.ZERO,
        pinch: Boolean = false,
        pinchGap: Float = 0.012f,
        palmUp: Boolean = true,
        fingersExtended: Boolean = true,
    ): HandSnapshot {
        val mirror = if (side == HandSide.LEFT) 1f else -1f
        val flip = if (palmUp) 1f else -1f
        val sx = mirror * flip
        fun p(x: Float, z: Float): Vec3 = origin + Vec3(sx * x, 0f, z)
        val joints = LinkedHashMap<HandJointType, Vec3>()
        joints[HandJointType.WRIST] = origin
        joints[HandJointType.PALM] = p(0f, 0.05f)

        // OpenXR 26-joint layout: per finger METACARPAL → PROXIMAL (knuckle) → INTERMEDIATE → DISTAL → TIP.
        data class Finger(
            val x: Float,
            val baseZ: Float,
            val lengths: List<Float>,
            val meta: HandJointType,
            val proximal: HandJointType,
            val intermediate: HandJointType,
            val distal: HandJointType,
            val tip: HandJointType,
        )

        val fingers = listOf(
            Finger(0.032f, 0.100f, listOf(0.050f, 0.030f, 0.020f), HandJointType.INDEX_METACARPAL, HandJointType.INDEX_PROXIMAL, HandJointType.INDEX_INTERMEDIATE, HandJointType.INDEX_DISTAL, HandJointType.INDEX_TIP),
            Finger(0.000f, 0.105f, listOf(0.056f, 0.034f, 0.022f), HandJointType.MIDDLE_METACARPAL, HandJointType.MIDDLE_PROXIMAL, HandJointType.MIDDLE_INTERMEDIATE, HandJointType.MIDDLE_DISTAL, HandJointType.MIDDLE_TIP),
            Finger(-0.024f, 0.100f, listOf(0.050f, 0.030f, 0.020f), HandJointType.RING_METACARPAL, HandJointType.RING_PROXIMAL, HandJointType.RING_INTERMEDIATE, HandJointType.RING_DISTAL, HandJointType.RING_TIP),
            Finger(-0.048f, 0.093f, listOf(0.042f, 0.024f, 0.014f), HandJointType.LITTLE_METACARPAL, HandJointType.LITTLE_PROXIMAL, HandJointType.LITTLE_INTERMEDIATE, HandJointType.LITTLE_DISTAL, HandJointType.LITTLE_TIP),
        )
        val lengthScale = if (fingersExtended) 1f else 0.18f
        for (finger in fingers) {
            joints[finger.meta] = p(finger.x * 0.55f, finger.baseZ - 0.055f)
            joints[finger.proximal] = p(finger.x, finger.baseZ)
            var z = finger.baseZ
            val scales = finger.lengths.map { it * lengthScale }
            z += scales[0]
            joints[finger.intermediate] = p(finger.x, z)
            z += scales[1]
            joints[finger.distal] = p(finger.x, z)
            z += scales[2]
            joints[finger.tip] = p(finger.x, z)
        }
        // Thumb chain
        joints[HandJointType.THUMB_METACARPAL] = p(0.024f, 0.025f)
        joints[HandJointType.THUMB_PROXIMAL] = p(0.052f, 0.048f)
        joints[HandJointType.THUMB_DISTAL] = p(0.072f, 0.070f)
        val indexTip = joints.getValue(HandJointType.INDEX_TIP)
        joints[HandJointType.THUMB_TIP] = if (pinch) {
            indexTip + Vec3(pinchGap, 0f, 0f)
        } else {
            p(0.095f, 0.095f)
        }
        return HandSnapshot(side = side, joints = joints)
    }

    private fun frame(t: Long, vararg hands: HandSnapshot): HandFrame = HandFrame(t, hands.toList())

    // ── Joint model ────────────────────────────────────────────────────────

    @Test
    fun handModel_hasTwentySixOpenXrJoints() {
        assertEquals(26, HandJointType.entries.size)
        assertEquals(26, HandJointType.ALL.size)
        val fixture = hand()
        assertEquals(26, fixture.joints.size)
        assertEquals(HandJointType.entries.toSet(), fixture.joints.keys)
        assertEquals(HandJointType.INDEX_TIP, HandJointType.fromOpenXrName("INDEX_TIP"))
        assertEquals(HandJointType.THUMB_METACARPAL, HandJointType.fromOpenXrName("thumb_metacarpal"))
        assertEquals(null, HandJointType.fromOpenXrName("NOT_A_JOINT"))
    }

    // ── Pinch + drag ───────────────────────────────────────────────────────

    @Test
    fun pinchDrag_emitsStartDragAndEndEvents() {
        val engine = AuraHandGestureEngine()
        // Hover frame (no pinch yet)
        assertTrue(engine.process(frame(0, hand(pinch = false))).isEmpty())
        assertEquals(HandSide.LEFT, engine.state.value.trackedHands.single())
        assertEquals(GestureType.HOVER, engine.state.value.activeGesture)

        val startEvents = engine.process(frame(16, hand(pinch = true)))
        val started = startEvents.filterIsInstance<GestureEvent.PinchStarted>().single()
        assertEquals(HandSide.LEFT, started.hand)
        assertEquals(16L, started.timestampMillis)
        assertTrue(abs(started.midpoint.z - 0.19f) < 0.03f)
        assertTrue(engine.state.value.pinchActive)
        assertEquals(GestureType.PINCH_DRAG, engine.state.value.activeGesture)

        val dragEvents = engine.process(frame(32, hand(origin = Vec3(0.05f, -0.02f, 0.03f), pinch = true)))
        val drag = dragEvents.filterIsInstance<GestureEvent.PinchDrag>().single()
        assertEquals(0.05f, drag.delta.x, 0.001f)
        assertEquals(-0.02f, drag.delta.y, 0.001f)
        assertEquals(0.03f, drag.delta.z, 0.001f)
        assertEquals(HandSide.LEFT, drag.hand)
        assertTrue(drag.yawDeltaDeg > 0f)
        assertTrue(drag.pitchDeltaDeg < 0f)
        assertEquals(null, drag.targetWindowId)

        val endEvents = engine.process(frame(48, hand(origin = Vec3(0.07f, -0.02f, 0.03f), pinch = false)))
        val ended = endEvents.filterIsInstance<GestureEvent.PinchEnded>().single()
        assertEquals(HandSide.LEFT, ended.hand)
        assertFalse(engine.state.value.pinchActive)
        assertEquals(GestureType.HOVER, engine.state.value.activeGesture)
    }

    @Test
    fun pinch_usesHysteresisBetweenStartAndRelease() {
        val engine = AuraHandGestureEngine(HandGestureConfig())
        engine.process(frame(0, hand(pinch = false)))
        assertTrue(engine.process(frame(16, hand(pinch = true, pinchGap = 0.012f))).any { it is GestureEvent.PinchStarted })

        // 0.04 / 0.105 = 0.38 -> between start (0.30) and release (0.46): stays pinched.
        val loose = engine.process(frame(32, hand(pinch = true, pinchGap = 0.040f)))
        assertTrue(loose.none { it is GestureEvent.PinchEnded })
        assertTrue(engine.state.value.pinchActive)

        // 0.06 / 0.105 = 0.57 -> above release threshold.
        val released = engine.process(frame(48, hand(pinch = true, pinchGap = 0.060f)))
        assertTrue(released.any { it is GestureEvent.PinchEnded })
        assertFalse(engine.state.value.pinchActive)

        // A finger resting loosely near the thumb does not trigger a pinch.
        val resting = engine.process(frame(64, hand(pinch = true, pinchGap = 0.040f)))
        assertTrue(resting.none { it is GestureEvent.PinchStarted })
    }

    @Test
    fun pinchDrag_attachesNearHoveredWindowTarget() {
        val engine = AuraHandGestureEngine()
        val start = engine.process(
            frame(0, hand(pinch = true)),
            nearTargetWindowId = "win-chrome",
        ).filterIsInstance<GestureEvent.PinchStarted>().single()
        assertEquals("win-chrome", start.targetWindowId)

        val drag = engine.process(
            frame(16, hand(origin = Vec3(0.04f, 0.01f, 0.02f), pinch = true)),
            nearTargetWindowId = "win-chrome",
        ).filterIsInstance<GestureEvent.PinchDrag>().single()
        assertEquals("win-chrome", drag.targetWindowId)
        assertEquals("win-chrome", engine.state.value.pinchTargetWindowId)

        val end = engine.process(
            frame(32, hand(origin = Vec3(0.04f, 0.01f, 0.02f), pinch = false)),
            nearTargetWindowId = "win-chrome",
        ).filterIsInstance<GestureEvent.PinchEnded>().single()
        assertEquals("win-chrome", end.targetWindowId)
        assertEquals(null, engine.state.value.pinchTargetWindowId)
    }

    // ── Two-hand pinch + pull/twist ────────────────────────────────────────

    @Test
    fun twoHandPinch_pullScalesAndTwistBendsCurvature() {
        val engine = AuraHandGestureEngine()
        // Both hands pinch 0.20 m apart.
        val frame0 = engine.process(
            frame(0, hand(HandSide.LEFT, Vec3.ZERO, pinch = true), hand(HandSide.RIGHT, Vec3(0.20f, 0f, 0f), pinch = true)),
        )
        assertEquals(2, frame0.count { it is GestureEvent.PinchStarted })
        assertTrue(frame0.none { it is GestureEvent.TwoHandTransform })
        assertTrue(engine.state.value.twoHandActive)
        assertEquals(GestureType.TWO_HAND_TRANSFORM, engine.state.value.activeGesture)

        // Pinch midpoints sit 0.038 m inward on the left and 0.026 m inward on the right.
        val leftMidOffset = 0.038f
        val rightMidOffset = -0.026f
        val d0 = 0.20f + rightMidOffset - leftMidOffset
        val dx1 = 0.25f + rightMidOffset - leftMidOffset
        val d1 = kotlin.math.hypot(dx1.toDouble(), 0.05).toFloat()
        val twist1 = Math.toDegrees(kotlin.math.atan2(0.05, dx1.toDouble())).toFloat()

        // Pull right hand out to (0.25, 0.05): distance grows and the line twists ~15°.
        val frame1 = engine.process(
            frame(16, hand(HandSide.LEFT, Vec3.ZERO, pinch = true), hand(HandSide.RIGHT, Vec3(0.25f, 0.05f, 0f), pinch = true)),
        )
        val transform1 = frame1.filterIsInstance<GestureEvent.TwoHandTransform>().single()
        assertEquals(d1 / d0, transform1.scaleDelta, 0.01f)
        assertEquals(twist1, transform1.twistDeg, 0.2f)
        assertEquals(transform1.twistDeg, transform1.curveDeltaDeg, 0.001f)
        assertTrue(frame1.none { it is GestureEvent.PinchDrag })

        // Straighten the line out at 0.30 m: scale grows, twist unwinds back to zero.
        val frame2 = engine.process(
            frame(32, hand(HandSide.LEFT, Vec3.ZERO, pinch = true), hand(HandSide.RIGHT, Vec3(0.30f, 0f, 0f), pinch = true)),
        )
        val transform2 = frame2.filterIsInstance<GestureEvent.TwoHandTransform>().single()
        val dx2 = 0.30f + rightMidOffset - leftMidOffset
        assertEquals(dx2 / d1, transform2.scaleDelta, 0.01f)
        assertEquals(-twist1, transform2.twistDeg, 0.2f)

        // Release right hand: transform ends and single-hand mode resumes.
        val frame3 = engine.process(
            frame(48, hand(HandSide.LEFT, Vec3.ZERO, pinch = true), hand(HandSide.RIGHT, Vec3(0.30f, 0f, 0f), pinch = false)),
        )
        assertTrue(frame3.any { it is GestureEvent.TwoHandTransformEnded })
        assertFalse(engine.state.value.twoHandActive)
        assertTrue(frame3.any { it is GestureEvent.PinchEnded && it.hand == HandSide.RIGHT })
        assertEquals(HandSide.LEFT, engine.state.value.pinchHand)
    }

    // ── Palm-up radial menu ────────────────────────────────────────────────

    @Test
    fun palmRadialMenu_bloomsAfterDwellOnLeftHandOnly() {
        val engine = AuraHandGestureEngine()
        val left = hand(HandSide.LEFT, palmUp = true, fingersExtended = true)
        val right = hand(HandSide.RIGHT, palmUp = true, fingersExtended = true)

        assertTrue(engine.process(frame(0, left, right)).isEmpty())
        assertTrue(engine.process(frame(160, left, right)).isEmpty())
        assertFalse(engine.state.value.palmMenuVisible)

        val bloom = engine.process(frame(330, left, right))
        val opened = bloom.filterIsInstance<GestureEvent.PalmMenuOpened>().single()
        assertEquals(HandSide.LEFT, opened.hand)
        assertEquals(0.05f, opened.anchor.z, 0.01f)
        assertTrue(engine.state.value.palmMenuVisible)
        assertEquals(HandSide.LEFT, engine.state.value.palmMenuHand)
        assertEquals(GestureType.PALM_MENU, engine.state.value.activeGesture)

        // Holding the palm open does not re-trigger.
        assertTrue(engine.process(frame(420, left, right)).none { it is GestureEvent.PalmMenuOpened })

        // Turning the palm down closes the wheel.
        val closed = engine.process(frame(450, hand(HandSide.LEFT, palmUp = false), right))
        assertTrue(closed.any { it is GestureEvent.PalmMenuClosed })
        assertFalse(engine.state.value.palmMenuVisible)
    }

    @Test
    fun palmRadialMenu_requiresExtendedFingersAndRespectsHandPreference() {
        val engine = AuraHandGestureEngine()
        // Palm up but fingers curled into a loose fist: no menu.
        repeat(8) { i ->
            val events = engine.process(
                frame(i * 100L, hand(HandSide.LEFT, palmUp = true, fingersExtended = false)),
            )
            assertTrue(events.none { it is GestureEvent.PalmMenuOpened })
        }
        assertFalse(engine.state.value.palmMenuVisible)

        // Reconfigure to the right hand: left palm-up is ignored, right blooms.
        engine.setPalmMenuHands(PalmMenuHand.RIGHT)
        val left = hand(HandSide.LEFT, palmUp = true, fingersExtended = true)
        val right = hand(HandSide.RIGHT, palmUp = true, fingersExtended = true)
        assertTrue(engine.process(frame(0, left, right)).none { it is GestureEvent.PalmMenuOpened })
        assertTrue(engine.process(frame(200, left, right)).none { it is GestureEvent.PalmMenuOpened })
        val bloom = engine.process(frame(400, left, right))
        val opened = bloom.filterIsInstance<GestureEvent.PalmMenuOpened>().single()
        assertEquals(HandSide.RIGHT, opened.hand)
        assertTrue(engine.state.value.palmMenuVisible)

        // Both hands mode allows either.
        engine.reset()
        engine.setPalmMenuHands(PalmMenuHand.BOTH)
        assertTrue(engine.process(frame(0, left)).isEmpty())
        assertTrue(engine.process(frame(330, left)).any { it is GestureEvent.PalmMenuOpened && it.hand == HandSide.LEFT })
    }

    @Test
    fun palmMenu_dismissesWhenHandStartsPinching() {
        val engine = AuraHandGestureEngine()
        engine.process(frame(0, hand(HandSide.LEFT, palmUp = true)))
        engine.process(frame(330, hand(HandSide.LEFT, palmUp = true)))
        assertTrue(engine.state.value.palmMenuVisible)

        val events = engine.process(frame(350, hand(HandSide.LEFT, palmUp = false, pinch = true)))
        assertTrue(events.any { it is GestureEvent.PalmMenuClosed })
        assertTrue(events.any { it is GestureEvent.PinchStarted })
        assertFalse(engine.state.value.palmMenuVisible)
        assertEquals(GestureType.PINCH_DRAG, engine.state.value.activeGesture)
    }

    // ── Wrist flick ────────────────────────────────────────────────────────

    @Test
    fun wristFlick_classifiesDirectionsWithCooldown() {
        val engine = AuraHandGestureEngine()
        val palmDown = { origin: Vec3 -> hand(HandSide.LEFT, origin = origin, palmUp = false) }
        engine.process(frame(0, palmDown(Vec3.ZERO)))
        val left = engine.process(frame(60, palmDown(Vec3(-0.18f, 0f, 0f))))
        val leftFlick = left.filterIsInstance<GestureEvent.WristFlick>().single()
        assertEquals(FlickDirection.LEFT, leftFlick.direction)
        assertEquals(3f, leftFlick.speedMetersPerSec, 0.1f)
        assertEquals(FlickDirection.LEFT, engine.state.value.lastFlickDirection)
        assertEquals(GestureType.WRIST_FLICK, engine.state.value.activeGesture)

        // Within the 450 ms cooldown another fast motion does not fire.
        engine.process(frame(76, palmDown(Vec3(-0.36f, 0f, 0f))))
        val duringCooldown = engine.process(frame(120, palmDown(Vec3(-0.18f, 0f, 0f))))
        assertTrue(duringCooldown.none { it is GestureEvent.WristFlick })

        // After cooldown, a rightward flick fires.
        engine.process(frame(600, palmDown(Vec3(-0.36f, 0f, 0f))))
        val right = engine.process(frame(660, palmDown(Vec3(-0.18f, 0f, 0f))))
        assertEquals(FlickDirection.RIGHT, right.filterIsInstance<GestureEvent.WristFlick>().single().direction)

        // Upward flick.
        engine.process(frame(1300, palmDown(Vec3(0f, 0f, 0f))))
        val up = engine.process(frame(1360, palmDown(Vec3(0f, 0.18f, 0f))))
        assertEquals(FlickDirection.UP, up.filterIsInstance<GestureEvent.WristFlick>().single().direction)

        // Diagonal flick without a dominant axis is ignored when the threshold is strict.
        val strict = AuraHandGestureEngine(HandGestureConfig(flickAxisThreshold = 0.8f))
        val strictPalmDown = { origin: Vec3 -> hand(HandSide.LEFT, origin = origin, palmUp = false) }
        strict.process(frame(0, strictPalmDown(Vec3.ZERO)))
        val diagonal = strict.process(frame(60, strictPalmDown(Vec3(0.13f, 0.13f, 0f))))
        assertTrue(diagonal.none { it is GestureEvent.WristFlick })
    }

    @Test
    fun wristFlick_isSuppressedWhilePinching() {
        val engine = AuraHandGestureEngine()
        engine.process(frame(0, hand(HandSide.LEFT, origin = Vec3.ZERO, pinch = true, palmUp = false)))
        val events = engine.process(
            frame(60, hand(HandSide.LEFT, origin = Vec3(-0.18f, 0f, 0f), pinch = true, palmUp = false)),
        )
        assertTrue(events.none { it is GestureEvent.WristFlick })
        assertTrue(events.any { it is GestureEvent.PinchDrag })
    }

    // ── Gaze + pinch distant click ─────────────────────────────────────────

    @Test
    fun gazePinch_emitsDistantClickAndSuppressesDrag() {
        val engine = AuraHandGestureEngine()
        val gaze = GazeRay(origin = Vec3(0f, 0f, 0f), direction = Vec3(0f, 0f, 1f))
        val clickEvents = engine.process(
            frame(0, hand(HandSide.LEFT, pinch = true, palmUp = false)),
            gaze = gaze,
            gazeTargetWindowId = "win-cinema",
        )
        val click = clickEvents.filterIsInstance<GestureEvent.DistantPinchClick>().single()
        assertEquals(HandSide.LEFT, click.hand)
        assertEquals("win-cinema", click.targetWindowId)
        assertEquals(Vec3.FORWARD, click.gazeDirection)
        assertTrue(clickEvents.none { it is GestureEvent.PinchStarted })
        assertEquals(GestureType.DISTANT_CLICK, engine.state.value.activeGesture)

        // Moving the hand while engaged in a distant click does not drag.
        val moving = engine.process(
            frame(16, hand(HandSide.LEFT, origin = Vec3(0.05f, 0f, 0f), pinch = true, palmUp = false)),
            gaze = gaze,
            gazeTargetWindowId = "win-cinema",
        )
        assertTrue(moving.isEmpty())

        // Releasing produces no drag/ended events for a distant click.
        val released = engine.process(
            frame(32, hand(HandSide.LEFT, pinch = false, palmUp = false)),
            gaze = gaze,
            gazeTargetWindowId = "win-cinema",
        )
        assertTrue(released.none { it is GestureEvent.PinchEnded })
        assertFalse(engine.state.value.pinchActive)

        // Without a gaze target the next pinch becomes a regular near pinch.
        val near = engine.process(
            frame(48, hand(HandSide.LEFT, pinch = true, palmUp = false)),
        )
        assertTrue(near.any { it is GestureEvent.PinchStarted && it.targetWindowId == null })
    }

    @Test
    fun distantClick_canBeDisabledInConfig() {
        val engine = AuraHandGestureEngine(HandGestureConfig(distantPinchEnabled = false))
        val events = engine.process(
            frame(0, hand(HandSide.LEFT, pinch = true, palmUp = false)),
            gaze = GazeRay(),
            gazeTargetWindowId = "win-cinema",
        )
        assertTrue(events.none { it is GestureEvent.DistantPinchClick })
        assertTrue(events.any { it is GestureEvent.PinchStarted })
    }

    // ── Hand loss / reset ──────────────────────────────────────────────────

    @Test
    fun handLoss_emitsPinchEndedAndHandLost() {
        val engine = AuraHandGestureEngine()
        engine.process(frame(0, hand(pinch = true, palmUp = false)))
        assertTrue(engine.state.value.pinchActive)
        val events = engine.process(frame(16))
        assertTrue(events.any { it is GestureEvent.PinchEnded && it.hand == HandSide.LEFT })
        assertTrue(events.any { it is GestureEvent.HandLost && it.hand == HandSide.LEFT })
        assertTrue(engine.state.value.trackedHands.isEmpty())
        assertEquals(GestureType.NONE, engine.state.value.activeGesture)
        assertFalse(engine.state.value.pinchActive)
    }

    @Test
    fun handLoss_closesOwnedPalmMenu() {
        val engine = AuraHandGestureEngine()
        engine.process(frame(0, hand(HandSide.LEFT, palmUp = true)))
        engine.process(frame(330, hand(HandSide.LEFT, palmUp = true)))
        assertTrue(engine.state.value.palmMenuVisible)
        val events = engine.process(frame(350))
        assertTrue(events.any { it is GestureEvent.PalmMenuClosed })
        assertTrue(events.any { it is GestureEvent.HandLost })
        assertFalse(engine.state.value.palmMenuVisible)
        assertEquals(null, engine.state.value.palmMenuHand)
    }

    @Test
    fun reset_clearsAllTransientState() {
        val engine = AuraHandGestureEngine()
        engine.process(frame(0, hand(pinch = true, palmUp = false)))
        assertTrue(engine.state.value.pinchActive)
        engine.reset()
        assertEquals(GestureType.NONE, engine.state.value.activeGesture)
        assertFalse(engine.state.value.pinchActive)
        assertTrue(engine.state.value.trackedHands.isEmpty())
        // After a reset the same pinch starts a fresh gesture.
        val events = engine.process(frame(100, hand(pinch = true, palmUp = false)))
        assertTrue(events.any { it is GestureEvent.PinchStarted })
    }

    // ── Tracking-session gap (XR pause / session recreation) ───────────────

    @Test
    fun sessionGap_endsStalePinchAndStartsFreshGesture() {
        val engine = AuraHandGestureEngine()
        val initial = engine.process(
            frame(0, hand(HandSide.LEFT, Vec3.ZERO, pinch = true, palmUp = false)),
        )
        val firstStart = initial.filterIsInstance<GestureEvent.PinchStarted>().single()
        assertTrue(engine.state.value.pinchActive)

        // XR tracking resumes after a pause with a pinched hand somewhere new.
        val resumed = engine.process(
            frame(5_000, hand(HandSide.LEFT, Vec3(0.20f, 0f, 0f), pinch = true, palmUp = false)),
        )
        assertTrue(resumed.any { it is GestureEvent.PinchEnded && it.hand == HandSide.LEFT })
        assertTrue(resumed.none { it is GestureEvent.HandLost })
        assertTrue(resumed.none { it is GestureEvent.PinchDrag })
        val restarted = resumed.filterIsInstance<GestureEvent.PinchStarted>().single()
        assertEquals(HandSide.LEFT, restarted.hand)
        assertEquals(firstStart.midpoint.x + 0.20f, restarted.midpoint.x, 0.001f)
        assertTrue(engine.state.value.pinchActive)
        assertEquals(HandSide.LEFT, engine.state.value.pinchHand)
    }

    @Test
    fun sessionGap_closesStalePalmMenuAndRestartsDwell() {
        val engine = AuraHandGestureEngine()
        val left = hand(HandSide.LEFT, palmUp = true, fingersExtended = true)
        engine.process(frame(0, left))
        assertTrue(engine.process(frame(330, left)).any { it is GestureEvent.PalmMenuOpened })
        assertTrue(engine.state.value.palmMenuVisible)

        val resumed = engine.process(frame(5_000, left))
        assertTrue(resumed.any { it is GestureEvent.PalmMenuClosed && it.hand == HandSide.LEFT })
        assertTrue(resumed.none { it is GestureEvent.PalmMenuOpened })
        assertTrue(resumed.none { it is GestureEvent.HandLost })
        assertFalse(engine.state.value.palmMenuVisible)

        // Dwell restarts from the resumed frame instead of using the pre-pause timer.
        assertTrue(engine.process(frame(5_160, left)).none { it is GestureEvent.PalmMenuOpened })
        assertTrue(engine.process(frame(5_330, left)).any { it is GestureEvent.PalmMenuOpened })
    }

    @Test
    fun sessionGap_endsTwoHandTransformAndResetsBaseline() {
        val engine = AuraHandGestureEngine()
        engine.process(
            frame(
                0,
                hand(HandSide.LEFT, Vec3.ZERO, pinch = true),
                hand(HandSide.RIGHT, Vec3(0.20f, 0f, 0f), pinch = true),
            ),
        )
        assertTrue(engine.state.value.twoHandActive)

        // Resume with both hands pinched at completely different positions. The old
        // baseline must not turn the jump into a huge scale/twist delta.
        val resumed = engine.process(
            frame(
                5_000,
                hand(HandSide.LEFT, Vec3(0.50f, 0.10f, 0f), pinch = true),
                hand(HandSide.RIGHT, Vec3(0.90f, 0.10f, 0f), pinch = true),
            ),
        )
        assertTrue(resumed.any { it is GestureEvent.TwoHandTransformEnded })
        assertEquals(2, resumed.count { it is GestureEvent.PinchEnded })
        assertEquals(2, resumed.count { it is GestureEvent.PinchStarted })
        assertTrue(resumed.none { it is GestureEvent.TwoHandTransform })
        assertTrue(engine.state.value.twoHandActive)

        val settled = engine.process(
            frame(
                5_016,
                hand(HandSide.LEFT, Vec3(0.50f, 0.10f, 0f), pinch = true),
                hand(HandSide.RIGHT, Vec3(0.90f, 0.10f, 0f), pinch = true),
            ),
        )
        val transform = settled.filterIsInstance<GestureEvent.TwoHandTransform>().single()
        assertEquals(1f, transform.scaleDelta, 0.001f)
        assertEquals(0f, transform.twistDeg, 0.001f)
    }

    // ── Compute Puck touchpad controller ───────────────────────────────────

    @Test
    fun puckTrackpad_movesClampsAndClicks() {
        val puck = PuckTouchpadController()
        assertEquals(PuckTouchpadMode.TRACKPAD, puck.state.value.mode)
        val move = puck.onInput(PuckTouchInput(PuckTouchAction.MOVE, dx = 0.2f, dy = -0.3f, timestampMillis = 10))
        assertEquals(listOf<PuckEvent>(PuckEvent.Move(0.2f, -0.3f, 0.2f, -0.3f)), move)
        assertEquals(0.2f, puck.state.value.cursorX, 0.001f)
        assertEquals(-0.3f, puck.state.value.cursorY, 0.001f)

        // Cursor clamps to [-1, 1].
        val clamped = puck.onInput(PuckTouchInput(PuckTouchAction.MOVE, dx = 5f, dy = -5f, timestampMillis = 20))
        val moved = clamped.filterIsInstance<PuckEvent.Move>().single()
        assertEquals(1f, moved.cursorX, 0.001f)
        assertEquals(-1f, moved.cursorY, 0.001f)

        val tap = puck.onInput(PuckTouchInput(PuckTouchAction.TAP, timestampMillis = 30))
        assertEquals(PuckEvent.Click(1f, -1f, isDoubleClick = false), tap.single())
        val doubleTap = puck.onInput(PuckTouchInput(PuckTouchAction.DOUBLE_TAP, timestampMillis = 40))
        assertEquals(PuckEvent.Click(1f, -1f, isDoubleClick = true), doubleTap.single())
        val longPress = puck.onInput(PuckTouchInput(PuckTouchAction.LONG_PRESS, timestampMillis = 50))
        assertEquals(PuckEvent.Click(1f, -1f, isDoubleClick = false, isLongPress = true), longPress.single())
        assertEquals(4, puck.state.value.clickCount)

        puck.onInput(PuckTouchInput(PuckTouchAction.DOWN, timestampMillis = 60))
        assertTrue(puck.state.value.isTouching)
        puck.onInput(PuckTouchInput(PuckTouchAction.UP, timestampMillis = 70))
        assertFalse(puck.state.value.isTouching)
    }

    @Test
    fun puckScrollWheel_emitsScrollDeltasWithoutMovingCursor() {
        val puck = PuckTouchpadController()
        val changed = puck.setMode(PuckTouchpadMode.SCROLL_WHEEL)
        assertEquals(listOf<PuckEvent>(PuckEvent.ModeChanged(PuckTouchpadMode.SCROLL_WHEEL)), changed)
        assertTrue(puck.state.value.isScrolling)
        assertTrue(puck.setMode(PuckTouchpadMode.SCROLL_WHEEL).isEmpty())

        val scroll = puck.onInput(PuckTouchInput(PuckTouchAction.SCROLL, dy = -0.5f, timestampMillis = 10))
        assertEquals(listOf<PuckEvent>(PuckEvent.Scroll(0.5f)), scroll)
        val drag = puck.onInput(PuckTouchInput(PuckTouchAction.MOVE, dx = 0.4f, dy = -0.25f, timestampMillis = 20))
        assertEquals(listOf<PuckEvent>(PuckEvent.Scroll(0.25f)), drag)
        assertEquals(0f, puck.state.value.cursorX, 0.001f)
        assertEquals(0f, puck.state.value.cursorY, 0.001f)

        puck.onInput(PuckTouchInput(PuckTouchAction.UP, timestampMillis = 30))
        assertFalse(puck.state.value.isScrolling)
    }

    @Test
    fun puckLaserPointer_isSlowerAndSensitivityApplies() {
        val puck = PuckTouchpadController()
        puck.setMode(PuckTouchpadMode.LASER_POINTER)
        val events = puck.onInput(PuckTouchInput(PuckTouchAction.MOVE, dx = 0.2f, dy = 0.1f))
        val move = events.filterIsInstance<PuckEvent.Move>().single()
        assertEquals(0.13f, move.cursorX, 0.001f)
        assertEquals(0.065f, move.cursorY, 0.001f)

        val sensitive = PuckTouchpadController(sensitivity = 2f)
        val fast = sensitive.onInput(PuckTouchInput(PuckTouchAction.MOVE, dx = 0.1f, dy = -0.1f))
        assertEquals(0.2f, fast.filterIsInstance<PuckEvent.Move>().single().cursorX, 0.001f)

        sensitive.onInput(PuckTouchInput(PuckTouchAction.MOVE, dx = 0.5f, dy = 0.5f))
        assertTrue(sensitive.state.value.cursorX > 0f)
        sensitive.reset()
        assertEquals(0f, sensitive.state.value.cursorX, 0.001f)
        assertNotNull(sensitive.state.value.mode)
    }
}
