package com.bloodaura.neutts.playback

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

class NeuTtsSpatialQueueTest {

    private companion object {
        const val T0 = 1_000L
        val json = Json { encodeDefaults = true }
    }

    private class TestClock(var nowMs: Long = T0) {
        fun read(): Long = nowMs
    }

    private fun newQueue(
        interTurnGapMs: Long = NeuTtsSpatialQueue.DEFAULT_INTER_TURN_GAP_MS,
        declickRampSamples: Int = NeuTtsSpatialQueue.DEFAULT_DECLICK_RAMP_SAMPLES,
        clock: TestClock = TestClock(),
    ): NeuTtsSpatialQueue = NeuTtsSpatialQueue(
        interTurnGapMs = interTurnGapMs,
        declickRampSamples = declickRampSamples,
        clock = { clock.read() },
    )

    private fun utterance(
        id: String = "u1",
        text: String = "Hello from Aura",
        voiceId: String = "amelia",
        language: String = "en",
        priority: UtterancePriority = UtterancePriority.USER_DIALOGUE,
        anchor: SpatialVoiceAnchor = SpatialVoiceAnchor.HeadLockedCenter,
        speechRate: Float = 1f,
        interruptible: Boolean = true,
        createdAtMs: Long = T0,
        maxStaleMs: Long = QueuedUtterance.DEFAULT_MAX_STALE_MS,
        sequenceId: String? = null,
        sequenceIndex: Int = 0,
    ): QueuedUtterance = QueuedUtterance(
        id = id,
        text = text,
        voiceId = voiceId,
        language = language,
        priority = priority,
        anchor = anchor,
        speechRate = speechRate,
        interruptible = interruptible,
        createdAtMs = createdAtMs,
        maxStaleMs = maxStaleMs,
        sequenceId = sequenceId,
        sequenceIndex = sequenceIndex,
    )

    private fun stereoGainsOf(
        anchor: SpatialVoiceAnchor,
        listenerX: Float = 0f,
        listenerY: Float = 0f,
        listenerZ: Float = 0f,
        listenerYawDeg: Float = 0f,
    ): SpatialStereoGains = anchor.stereoGains(listenerX, listenerY, listenerZ, listenerYawDeg)

    // ── Spatial anchors & gains ─────────────────────────────────────────────

    @Test
    fun `head locked center returns equal power center gains`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.HeadLockedCenter)
        assertEquals(0.70710677f, gains.left, 1e-4f)
        assertEquals(0.70710677f, gains.right, 1e-4f)
        assertEquals(1f, gains.distanceAttenuation, 0f)
        assertEquals(1f, gains.totalPower, 1e-4f)
        assertEquals(0f, gains.azimuthDeg, 0f)
        assertEquals(0f, gains.distanceMeters, 0f)
    }

    @Test
    fun `voice orb ahead pans center and attenuates with distance`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.VoiceOrbWorld(0f, 0f, -2f))
        assertEquals(2f, gains.distanceMeters, 1e-5f)
        assertEquals(0.5f, gains.distanceAttenuation, 1e-5f)
        assertEquals(0f, gains.azimuthDeg, 1e-4f)
        assertEquals(0.35355338f, gains.left, 1e-4f)
        assertEquals(0.35355338f, gains.right, 1e-4f)
        assertEquals(0.25f, gains.totalPower, 1e-4f)
    }

    @Test
    fun `voice orb to the right pans hard right`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.VoiceOrbWorld(2f, 0f, 0f))
        assertEquals(90f, gains.azimuthDeg, 1e-3f)
        assertEquals(0.5f, gains.right, 1e-4f)
        assertEquals(0f, gains.left, 1e-4f)
        assertEquals(0.25f, gains.totalPower, 1e-4f)
    }

    @Test
    fun `voice orb to the left pans hard left`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.VoiceOrbWorld(-2f, 0f, 0f))
        assertEquals(-90f, gains.azimuthDeg, 1e-3f)
        assertEquals(0.5f, gains.left, 1e-4f)
        assertEquals(0f, gains.right, 1e-4f)
    }

    @Test
    fun `voice orb behind centers with rear attenuation`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.VoiceOrbWorld(0f, 0f, 2f))
        assertEquals(180f, gains.azimuthDeg, 0.01f)
        assertEquals(0.5f, gains.distanceAttenuation, 1e-5f)
        assertEquals(0.35355338f, gains.left, 1e-3f)
        assertEquals(0.35355338f, gains.right, 1e-3f)
    }

    @Test
    fun `voice orb respects listener position`() {
        val gains = stereoGainsOf(
            SpatialVoiceAnchor.VoiceOrbWorld(2f, 0f, 0f),
            listenerX = 2f,
        )
        assertEquals(0f, gains.distanceMeters, 1e-5f)
        assertEquals(1f, gains.distanceAttenuation, 1e-5f)
        assertEquals(0f, gains.azimuthDeg, 1e-4f)
        assertEquals(0.70710677f, gains.left, 1e-4f)
        assertEquals(0.70710677f, gains.right, 1e-4f)
    }

    @Test
    fun `voice orb respects listener yaw when panning`() {
        // Facing +X (yaw 90), a source at -Z is to the listener's left.
        val gains = stereoGainsOf(
            SpatialVoiceAnchor.VoiceOrbWorld(0f, 0f, -2f),
            listenerYawDeg = 90f,
        )
        assertEquals(-90f, gains.azimuthDeg, 1e-3f)
        assertEquals(0.5f, gains.distanceAttenuation, 1e-5f)
        assertEquals(0.5f, gains.left, 1e-4f)
        assertEquals(0f, gains.right, 1e-4f)
    }

    @Test
    fun `voice orb includes elevation in distance`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.VoiceOrbWorld(0f, 3f, 0f))
        assertEquals(3f, gains.distanceMeters, 1e-5f)
        assertEquals(1f / 3f, gains.distanceAttenuation, 1e-5f)
        assertEquals(0.23570226f, gains.left, 1e-4f)
        assertEquals(0.23570226f, gains.right, 1e-4f)
        assertEquals(1f / 9f, gains.totalPower, 1e-4f)
    }

    @Test
    fun `panel anchored uses azimuth and distance`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.PanelAnchored("win-1", 90f, 2f))
        assertEquals(90f, gains.azimuthDeg, 0f)
        assertEquals(2f, gains.distanceMeters, 0f)
        assertEquals(0.5f, gains.distanceAttenuation, 1e-5f)
        assertEquals(0.5f, gains.right, 1e-4f)
        assertEquals(0f, gains.left, 1e-4f)
    }

    @Test
    fun `panel anchored left azimuth prefers left channel`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.PanelAnchored("win-2", -60f, 1f))
        assertEquals(1f, gains.distanceAttenuation, 1e-5f)
        assertTrue(gains.left > gains.right)
        assertEquals(1f, gains.totalPower, 1e-4f)
    }

    @Test
    fun `ear whisper left is unilateral with constant power bleed`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.EarWhisperLeft)
        val expectedMain = sqrt(1.0 - 0.15 * 0.15).toFloat()
        assertEquals(expectedMain, gains.left, 1e-4f)
        assertEquals(0.15f, gains.right, 1e-5f)
        assertEquals(1f, gains.totalPower, 1e-4f)
        assertEquals(1f, gains.distanceAttenuation, 0f)
        assertEquals(-90f, gains.azimuthDeg, 0f)
        assertTrue(gains.left > gains.right)
    }

    @Test
    fun `ear whisper right mirrors left`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.EarWhisperRight)
        val expectedMain = sqrt(1.0 - 0.15 * 0.15).toFloat()
        assertEquals(0.15f, gains.left, 1e-5f)
        assertEquals(expectedMain, gains.right, 1e-4f)
        assertEquals(1f, gains.totalPower, 1e-4f)
        assertEquals(90f, gains.azimuthDeg, 0f)
        assertTrue(gains.right > gains.left)
    }

    @Test
    fun `constant power pan holds across full azimuth sweep`() {
        var degrees = -180
        while (degrees <= 180) {
            val gains = stereoGainsOf(SpatialVoiceAnchor.PanelAnchored("w", degrees.toFloat(), 1f))
            assertEquals(1f, gains.totalPower, 1e-4f)
            degrees += 15
        }
        var pan = -1f
        while (pan <= 1f) {
            val (left, right) = SpatialVoiceAnchor.constantPowerPan(pan)
            assertEquals(1f, left * left + right * right, 1e-4f)
            pan += 0.25f
        }
    }

    @Test
    fun `distance attenuation follows inverse distance and clamps`() {
        assertEquals(1f, SpatialVoiceAnchor.distanceAttenuation(0f), 0f)
        assertEquals(1f, SpatialVoiceAnchor.distanceAttenuation(0.5f), 0f)
        assertEquals(1f, SpatialVoiceAnchor.distanceAttenuation(1f), 0f)
        assertEquals(0.5f, SpatialVoiceAnchor.distanceAttenuation(2f), 1e-6f)
        assertEquals(0.25f, SpatialVoiceAnchor.distanceAttenuation(4f), 1e-6f)
        assertEquals(0.1f, SpatialVoiceAnchor.distanceAttenuation(10f), 1e-6f)
        assertEquals(0f, SpatialVoiceAnchor.distanceAttenuation(20f), 0f)
        assertEquals(0f, SpatialVoiceAnchor.distanceAttenuation(25f), 0f)
        assertEquals(1f, SpatialVoiceAnchor.distanceAttenuation(-3f), 0f)
        assertEquals(0f, SpatialVoiceAnchor.distanceAttenuation(Float.NaN), 0f)
    }

    @Test
    fun `anchor companion factories match sealed variants`() {
        assertEquals(SpatialVoiceAnchor.HeadLockedCenter, SpatialVoiceAnchor.HEAD_LOCKED_CENTER)
        assertEquals(SpatialVoiceAnchor.EarWhisperLeft, SpatialVoiceAnchor.EAR_WHISPER_LEFT)
        assertEquals(SpatialVoiceAnchor.EarWhisperRight, SpatialVoiceAnchor.EAR_WHISPER_RIGHT)
        assertEquals(
            SpatialVoiceAnchor.VoiceOrbWorld(1f, 2f, 3f),
            SpatialVoiceAnchor.voiceOrbWorld(1f, 2f, 3f),
        )
        assertEquals(
            SpatialVoiceAnchor.PanelAnchored("win-7", 12f, 1.5f),
            SpatialVoiceAnchor.panelAnchored("win-7", 12f, 1.5f),
        )
    }

    @Test
    fun `spatial voice anchors serialize and deserialize all variants`() {
        val anchors: List<SpatialVoiceAnchor> = listOf(
            SpatialVoiceAnchor.HeadLockedCenter,
            SpatialVoiceAnchor.VoiceOrbWorld(1.5f, 0.25f, -3f),
            SpatialVoiceAnchor.PanelAnchored("win-9", -35f, 2.25f),
            SpatialVoiceAnchor.EarWhisperLeft,
            SpatialVoiceAnchor.EarWhisperRight,
        )
        for (anchor in anchors) {
            val encoded = json.encodeToString(SpatialVoiceAnchor.serializer(), anchor)
            val decoded = json.decodeFromString(SpatialVoiceAnchor.serializer(), encoded)
            assertEquals(anchor, decoded)
        }
    }

    @Test
    fun `spatial anchor JSON uses expected variant names`() {
        val cases: List<Pair<SpatialVoiceAnchor, String>> = listOf(
            SpatialVoiceAnchor.HeadLockedCenter to "HEAD_LOCKED_CENTER",
            SpatialVoiceAnchor.VoiceOrbWorld(1f, 2f, 3f) to "VOICE_ORB_WORLD",
            SpatialVoiceAnchor.PanelAnchored("w", 10f, 2f) to "PANEL_ANCHORED",
            SpatialVoiceAnchor.EarWhisperLeft to "EAR_WHISPER_LEFT",
            SpatialVoiceAnchor.EarWhisperRight to "EAR_WHISPER_RIGHT",
        )
        for ((anchor, expectedName) in cases) {
            val encoded = json.encodeToString(SpatialVoiceAnchor.serializer(), anchor)
            assertTrue(
                "expected $expectedName in $encoded",
                encoded.contains("\"type\":\"$expectedName\""),
            )
        }
    }

    @Test
    fun `master gain scales channels but not distance attenuation`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.VoiceOrbWorld(2f, 0f, 0f))
        val scaled = gains.withMasterGain(0.5f)
        assertEquals(0.25f, scaled.right, 1e-5f)
        assertEquals(0f, scaled.left, 1e-5f)
        assertEquals(0.5f, scaled.distanceAttenuation, 1e-5f)
        assertEquals(0.0625f, scaled.totalPower, 1e-5f)

        val clampedHigh = gains.withMasterGain(2f)
        assertEquals(gains.left, clampedHigh.left, 0f)
        assertEquals(gains.right, clampedHigh.right, 0f)
        val muted = gains.withMasterGain(-1f)
        assertEquals(0f, muted.left, 0f)
        assertEquals(0f, muted.right, 0f)
    }

    @Test
    fun `spatial stereo gains expose gain aliases`() {
        val gains = stereoGainsOf(SpatialVoiceAnchor.PanelAnchored("w", 30f, 2f))
        assertEquals(gains.left, gains.leftGain, 0f)
        assertEquals(gains.right, gains.rightGain, 0f)
    }

    // ── QueuedUtterance & staleness ─────────────────────────────────────────

    @Test
    fun `queued utterance clamps effective speech rate`() {
        assertEquals(0.5f, utterance(speechRate = 0.1f).effectiveSpeechRate, 0f)
        assertEquals(2.0f, utterance(speechRate = 3f).effectiveSpeechRate, 0f)
        assertEquals(1.25f, utterance(speechRate = 1.25f).effectiveSpeechRate, 0f)
    }

    @Test
    fun `blank utterance id is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            utterance(id = "   ")
        }
    }

    @Test
    fun `stale low priority notifications are detected past max stale`() {
        val notification = utterance(
            priority = UtterancePriority.NOTIFICATION_WHISPER,
            createdAtMs = T0,
            maxStaleMs = 1_000L,
        )
        val ambient = utterance(
            priority = UtterancePriority.AMBIENT_NARRATION,
            createdAtMs = T0,
            maxStaleMs = 1_000L,
        )
        assertFalse(notification.isStale(T0))
        assertFalse(notification.isStale(T0 + 1_000L))
        assertTrue(notification.isStale(T0 + 1_001L))
        assertFalse(ambient.isStale(T0 + 999L))
        assertTrue(ambient.isStale(T0 + 1_001L))
        assertEquals(1_001L, notification.ageMs(T0 + 1_001L))
    }

    @Test
    fun `higher priority lanes are never stale`() {
        val old = T0
        val now = T0 + 1_000_000L
        for (priority in listOf(
            UtterancePriority.EMERGENCY_ALERT,
            UtterancePriority.BARGE_IN_RESPONSE,
            UtterancePriority.USER_DIALOGUE,
        )) {
            val u = utterance(priority = priority, createdAtMs = old, maxStaleMs = 1L)
            assertFalse("$priority must not expire", u.isStale(now))
        }
    }

    @Test
    fun `zero max stale disables staleness`() {
        val u = utterance(
            priority = UtterancePriority.NOTIFICATION_WHISPER,
            createdAtMs = 0L,
            maxStaleMs = 0L,
        )
        assertFalse(u.isStale(1_000_000L))
        val negative = u.copy(maxStaleMs = -5L)
        assertFalse(negative.isStale(1_000_000L))
    }

    @Test
    fun `future createdAt timestamps are fresh`() {
        val u = utterance(
            priority = UtterancePriority.AMBIENT_NARRATION,
            createdAtMs = T0 + 2_000L,
            maxStaleMs = 1_000L,
        )
        assertFalse(u.isStale(T0))
        assertEquals(-2_000L, u.ageMs(T0))
    }

    @Test
    fun `stale notification is rejected at enqueue and counted`() {
        val clock = TestClock(T0)
        val q = newQueue(clock = clock)
        clock.nowMs = T0 + 1_500L
        val stale = utterance(
            id = "stale",
            priority = UtterancePriority.NOTIFICATION_WHISPER,
            createdAtMs = T0,
            maxStaleMs = 1_000L,
        )
        assertFalse(q.enqueue(stale))
        assertEquals(1L, q.state.value.droppedStaleCount)
        assertEquals(0L, q.state.value.enqueuedCount)
        assertTrue(q.state.value.queued.isEmpty())
        assertTrue(q.state.value.isEmpty)
    }

    @Test
    fun `fresh notification within max stale is accepted`() {
        val clock = TestClock(T0 + 1_000L)
        val q = newQueue(clock = clock)
        val fresh = utterance(
            id = "fresh",
            priority = UtterancePriority.NOTIFICATION_WHISPER,
            createdAtMs = T0,
            maxStaleMs = 1_000L,
        )
        assertTrue(q.enqueue(fresh))
        assertEquals(1, q.state.value.queued.size)
        assertEquals(0L, q.state.value.droppedStaleCount)
    }

    @Test
    fun `queued stale notification is pruned automatically on dequeue`() {
        val q = newQueue()
        val stale = utterance(
            id = "ambient",
            priority = UtterancePriority.AMBIENT_NARRATION,
            createdAtMs = T0,
            maxStaleMs = 1_000L,
        )
        assertTrue(q.enqueue(stale, nowMs = T0))
        assertNull(q.dequeue(nowMs = T0 + 1_500L))
        assertEquals(1L, q.state.value.droppedStaleCount)
        assertTrue(q.state.value.queued.isEmpty())
        assertNull(q.state.value.current)
    }

    @Test
    fun `pruneStale sweep drops only expired low priority items`() {
        val q = newQueue()
        assertTrue(
            q.enqueue(
                utterance(
                    id = "freshAmbient",
                    priority = UtterancePriority.AMBIENT_NARRATION,
                    createdAtMs = T0,
                    maxStaleMs = 5_000L,
                ),
                nowMs = T0,
            ),
        )
        assertTrue(
            q.enqueue(
                utterance(
                    id = "staleNotif",
                    priority = UtterancePriority.NOTIFICATION_WHISPER,
                    createdAtMs = T0,
                    maxStaleMs = 500L,
                ),
                nowMs = T0,
            ),
        )
        assertTrue(
            q.enqueue(
                utterance(
                    id = "user",
                    priority = UtterancePriority.USER_DIALOGUE,
                    createdAtMs = T0,
                    maxStaleMs = 1L,
                ),
                nowMs = T0,
            ),
        )
        val removed = q.pruneStale(nowMs = T0 + 1_000L)
        assertEquals(1, removed)
        assertEquals(1L, q.state.value.droppedStaleCount)
        assertEquals(listOf("user", "freshAmbient"), q.state.value.queued.map { it.id })
    }

    @Test
    fun `dequeue skips stale items and delivers next highest priority`() {
        val q = newQueue()
        assertTrue(
            q.enqueue(
                utterance(
                    id = "staleAmbient",
                    priority = UtterancePriority.AMBIENT_NARRATION,
                    createdAtMs = T0,
                    maxStaleMs = 100L,
                ),
                nowMs = T0,
            ),
        )
        assertTrue(
            q.enqueue(
                utterance(id = "dialogue", priority = UtterancePriority.USER_DIALOGUE, createdAtMs = T0),
                nowMs = T0,
            ),
        )
        val next = q.dequeue(nowMs = T0 + 500L)
        assertEquals("dialogue", next?.id)
        assertEquals(1L, q.state.value.droppedStaleCount)
    }

    @Test
    fun `queued utterance serialization round trips`() {
        val original = utterance(
            id = "serial-1",
            text = "Window moved",
            voiceId = "haruka",
            language = "ja",
            priority = UtterancePriority.BARGE_IN_RESPONSE,
            anchor = SpatialVoiceAnchor.PanelAnchored("win-4", -20f, 1.75f),
            speechRate = 1.2f,
            interruptible = false,
            createdAtMs = T0 + 33L,
            maxStaleMs = 2_500L,
            sequenceId = "seq-a",
            sequenceIndex = 2,
        )
        val encoded = json.encodeToString(QueuedUtterance.serializer(), original)
        val decoded = json.decodeFromString(QueuedUtterance.serializer(), encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun `queued utterance reports emergency flag and anchor gains`() {
        val user = utterance(priority = UtterancePriority.USER_DIALOGUE)
        val emergency = utterance(priority = UtterancePriority.EMERGENCY_ALERT)
        assertFalse(user.isEmergency)
        assertTrue(emergency.isEmergency)
        val anchor = SpatialVoiceAnchor.VoiceOrbWorld(2f, 0f, 0f)
        val u = utterance(anchor = anchor)
        assertEquals(0.5f, u.gains().right, 1e-4f)
        assertEquals(
            0.35355338f,
            u.gains(listenerYawDeg = 90f).left,
            1e-4f,
        )
    }

    @Test
    fun `barge in event serializes round trip`() {
        val q = newQueue()
        val event = q.bargeIn("user_speech", nowMs = T0)
        val encoded = json.encodeToString(BargeInEvent.serializer(), event)
        val decoded = json.decodeFromString(BargeInEvent.serializer(), encoded)
        assertEquals(event, decoded)
    }

    // ── Queue, priority, lifecycle & preemption ─────────────────────────────

    @Test
    fun `initial state is idle empty and uses default configuration`() {
        val q = NeuTtsSpatialQueue()
        val state = q.state.value
        assertNull(state.current)
        assertTrue(state.queued.isEmpty())
        assertFalse(state.paused)
        assertTrue(state.isIdle)
        assertFalse(state.isPlaying)
        assertTrue(state.isEmpty)
        assertEquals(0, state.pendingCount)
        assertEquals(120L, state.interTurnGapMs)
        assertEquals(120, state.declickRampSamples)
        assertNull(state.currentGains)
        assertNull(state.lastBargeIn)
        assertFalse(state.lastBargeInWithin10Ms)
        assertEquals(0L, state.enqueuedCount)
        assertEquals(0L, state.completedCount)
        assertTrue(q.bargeInHistory.isEmpty())
        assertNull(q.currentUtterance)
        assertNull(q.dequeue(nowMs = T0))
    }

    @Test
    fun `enqueue keeps priority lane order and FIFO within lane`() {
        val q = newQueue()
        assertTrue(q.enqueue(utterance(id = "amb1", priority = UtterancePriority.AMBIENT_NARRATION), nowMs = T0))
        assertTrue(q.enqueue(utterance(id = "notif1", priority = UtterancePriority.NOTIFICATION_WHISPER), nowMs = T0))
        assertTrue(q.enqueue(utterance(id = "user1", priority = UtterancePriority.USER_DIALOGUE), nowMs = T0))
        assertTrue(q.enqueue(utterance(id = "user2", priority = UtterancePriority.USER_DIALOGUE), nowMs = T0))
        assertTrue(q.enqueue(utterance(id = "barge1", priority = UtterancePriority.BARGE_IN_RESPONSE), nowMs = T0))

        assertEquals(
            listOf("barge1", "user1", "user2", "notif1", "amb1"),
            q.state.value.queued.map { it.id },
        )
        assertEquals(5L, q.state.value.enqueuedCount)
        assertEquals(5, q.state.value.pendingCount)
    }

    @Test
    fun `dequeue drains all lanes in priority order`() {
        val q = newQueue()
        q.enqueue(utterance(id = "amb", priority = UtterancePriority.AMBIENT_NARRATION), nowMs = T0)
        q.enqueue(utterance(id = "notif", priority = UtterancePriority.NOTIFICATION_WHISPER), nowMs = T0)
        q.enqueue(utterance(id = "user", priority = UtterancePriority.USER_DIALOGUE), nowMs = T0)
        q.enqueue(utterance(id = "barge", priority = UtterancePriority.BARGE_IN_RESPONSE), nowMs = T0)

        for (expectedId in listOf("barge", "user", "notif", "amb")) {
            val next = q.dequeue(nowMs = T0)
            assertEquals(expectedId, next?.id)
            assertNotNull(q.complete(nowMs = T0))
        }
        assertNull(q.dequeue(nowMs = T0))
        val state = q.state.value
        assertEquals(4L, state.startedCount)
        assertEquals(4L, state.completedCount)
        assertTrue(state.isEmpty)
    }

    @Test
    fun `queue alias delegates to enqueue`() {
        val q = newQueue()
        assertTrue(q.queue(utterance(id = "q1"), nowMs = T0))
        assertEquals(1L, q.state.value.enqueuedCount)
        assertEquals(listOf("q1"), q.state.value.queued.map { it.id })
        assertEquals("q1", q.dequeue(nowMs = T0)?.id)
    }

    @Test
    fun `dequeue returns null when queue is empty`() {
        val q = newQueue()
        assertNull(q.dequeue())
        assertTrue(q.state.value.isIdle)
        assertEquals(0L, q.state.value.startedCount)
    }

    @Test
    fun `dequeue returns null while an utterance is already current`() {
        val q = newQueue()
        q.enqueue(utterance(id = "u1"), nowMs = T0)
        q.enqueue(utterance(id = "u2"), nowMs = T0)
        assertEquals("u1", q.dequeue(nowMs = T0)?.id)
        assertNull(q.dequeue(nowMs = T0))
        assertEquals("u1", q.state.value.current?.id)
        assertEquals(listOf("u2"), q.state.value.queued.map { it.id })
    }

    @Test
    fun `enqueue rejects duplicate ids in pending and current`() {
        val q = newQueue()
        assertTrue(q.enqueue(utterance(id = "dup"), nowMs = T0))
        assertFalse(q.enqueue(utterance(id = "dup"), nowMs = T0))
        assertEquals(1L, q.state.value.enqueuedCount)
        assertEquals("dup", q.dequeue(nowMs = T0)?.id)
        assertFalse(q.enqueue(utterance(id = "dup"), nowMs = T0))
        assertEquals(1L, q.state.value.enqueuedCount)
        assertTrue(q.state.value.queued.isEmpty())
    }

    @Test
    fun `enqueueAll returns accepted count and orders lanes`() {
        val q = newQueue()
        val accepted = q.enqueueAll(
            listOf(
                utterance(id = "amb", priority = UtterancePriority.AMBIENT_NARRATION, createdAtMs = T0),
                utterance(id = "user", priority = UtterancePriority.USER_DIALOGUE, createdAtMs = T0),
                utterance(
                    id = "staleNotif",
                    priority = UtterancePriority.NOTIFICATION_WHISPER,
                    createdAtMs = T0,
                    maxStaleMs = 500L,
                ),
            ),
            nowMs = T0 + 1_000L,
        )
        assertEquals(2, accepted)
        assertEquals(listOf("user", "amb"), q.state.value.queued.map { it.id })
        assertEquals(1L, q.state.value.droppedStaleCount)
        assertEquals(2L, q.state.value.enqueuedCount)
    }

    @Test
    fun `complete clears current records completion and returns utterance`() {
        val q = newQueue()
        val u = utterance(id = "u1")
        q.enqueue(u, nowMs = T0)
        assertEquals(u, q.dequeue(nowMs = T0))
        val completed = q.complete("u1", nowMs = T0 + 10L)
        assertEquals(u, completed)
        val state = q.state.value
        assertNull(state.current)
        assertEquals(u, state.lastCompleted)
        assertEquals(1L, state.completedCount)
        assertEquals(1L, state.startedCount)
        assertTrue(state.isIdle)
        assertTrue(state.isEmpty)
    }

    @Test
    fun `complete with wrong utterance id leaves current untouched`() {
        val q = newQueue()
        val u = utterance(id = "u1")
        q.enqueue(u, nowMs = T0)
        q.dequeue(nowMs = T0)
        assertNull(q.complete("other", nowMs = T0))
        assertEquals("u1", q.state.value.current?.id)
        assertEquals(0L, q.state.value.completedCount)
        assertNull(q.state.value.lastCompleted)
    }

    @Test
    fun `complete without id completes whatever is current`() {
        val q = newQueue()
        q.enqueue(utterance(id = "u1"), nowMs = T0)
        q.dequeue(nowMs = T0)
        val completed = q.complete(nowMs = T0)
        assertEquals("u1", completed?.id)
        assertEquals(1L, q.state.value.completedCount)
        assertNull(q.state.value.current)
    }

    @Test
    fun `complete returns null when idle`() {
        val q = newQueue()
        assertNull(q.complete(nowMs = T0))
        assertEquals(0L, q.state.value.completedCount)
    }

    @Test
    fun `pause blocks dequeue and resume unlocks it`() {
        val q = newQueue()
        q.enqueue(utterance(id = "u1"), nowMs = T0)
        q.pause(nowMs = T0)
        assertTrue(q.state.value.paused)
        assertNull(q.dequeue(nowMs = T0))
        assertEquals(1, q.state.value.queued.size)
        assertNull(q.state.value.current)
        q.resume(nowMs = T0)
        assertFalse(q.state.value.paused)
        assertEquals("u1", q.dequeue(nowMs = T0)?.id)
    }

    @Test
    fun `pause keeps current utterance and marks playback not playing`() {
        val q = newQueue()
        q.enqueue(utterance(id = "u1"), nowMs = T0)
        assertEquals("u1", q.dequeue(nowMs = T0)?.id)
        assertTrue(q.state.value.isPlaying)
        q.pause(nowMs = T0)
        assertEquals("u1", q.state.value.current?.id)
        assertTrue(q.state.value.paused)
        assertFalse(q.state.value.isPlaying)
        assertNull(q.dequeue(nowMs = T0))
        q.resume(nowMs = T0)
        assertTrue(q.state.value.isPlaying)
    }

    @Test
    fun `emergency alert enqueued while idle starts immediately`() {
        val q = newQueue()
        val alert = utterance(id = "alert1", priority = UtterancePriority.EMERGENCY_ALERT)
        assertTrue(q.enqueue(alert, nowMs = T0))
        val state = q.state.value
        assertEquals("alert1", state.current?.id)
        assertTrue(state.queued.isEmpty())
        assertEquals(1L, state.startedCount)
        assertEquals(1L, state.enqueuedCount)
        assertEquals(0L, state.preemptionCount)
        assertFalse(state.paused)
        assertNull(q.dequeue(nowMs = T0))
    }

    @Test
    fun `emergency alert preempts currently playing utterance immediately`() {
        val q = newQueue()
        q.enqueue(utterance(id = "narrating", priority = UtterancePriority.USER_DIALOGUE), nowMs = T0)
        assertEquals("narrating", q.dequeue(nowMs = T0)?.id)
        val alert = utterance(id = "alert1", priority = UtterancePriority.EMERGENCY_ALERT)
        assertTrue(q.enqueue(alert, nowMs = T0))
        val state = q.state.value
        assertEquals("alert1", state.current?.id)
        assertEquals("narrating", state.lastPreempted?.id)
        assertEquals(1L, state.preemptionCount)
        assertEquals(2L, state.startedCount)
        assertEquals(2L, state.enqueuedCount)
        assertTrue(state.queued.isEmpty())
    }

    @Test
    fun `emergency alert while paused overrides pause and starts`() {
        val q = newQueue()
        q.enqueue(utterance(id = "u1"), nowMs = T0)
        q.dequeue(nowMs = T0)
        q.pause(nowMs = T0)
        assertTrue(q.state.value.paused)
        assertTrue(
            q.enqueue(
                utterance(id = "alert", priority = UtterancePriority.EMERGENCY_ALERT),
                nowMs = T0,
            ),
        )
        val state = q.state.value
        assertEquals("alert", state.current?.id)
        assertFalse(state.paused)
        assertTrue(state.isPlaying)
        assertEquals("u1", state.lastPreempted?.id)
        assertEquals(1L, state.preemptionCount)
    }

    @Test
    fun `second emergency queues behind active emergency without preempting`() {
        val q = newQueue()
        q.enqueue(utterance(id = "alert1", priority = UtterancePriority.EMERGENCY_ALERT), nowMs = T0)
        q.enqueue(utterance(id = "alert2", priority = UtterancePriority.EMERGENCY_ALERT), nowMs = T0)
        val state = q.state.value
        assertEquals("alert1", state.current?.id)
        assertEquals(listOf("alert2"), state.queued.map { it.id })
        assertEquals(0L, state.preemptionCount)
        assertEquals(1L, state.startedCount)
        assertEquals(2L, state.enqueuedCount)
        assertNotNull(q.complete(nowMs = T0))
        assertEquals("alert2", q.dequeue(nowMs = T0)?.id)
    }

    @Test
    fun `explicit preempt promotes utterance immediately and preserves pending`() {
        val q = newQueue()
        q.enqueue(utterance(id = "current"), nowMs = T0)
        q.dequeue(nowMs = T0)
        q.enqueue(utterance(id = "pending", priority = UtterancePriority.AMBIENT_NARRATION), nowMs = T0)
        val urgent = utterance(id = "urgent", priority = UtterancePriority.NOTIFICATION_WHISPER)
        assertTrue(q.preempt(urgent, nowMs = T0))
        val state = q.state.value
        assertEquals("urgent", state.current?.id)
        assertEquals("current", state.lastPreempted?.id)
        assertEquals(1L, state.preemptionCount)
        assertEquals(listOf("pending"), state.queued.map { it.id })
        assertEquals(2L, state.startedCount)
        assertEquals(3L, state.enqueuedCount)
    }

    @Test
    fun `preempt rejects stale utterance and leaves current intact`() {
        val q = newQueue()
        q.enqueue(utterance(id = "current"), nowMs = T0)
        q.dequeue(nowMs = T0)
        val stale = utterance(
            id = "staleNotif",
            priority = UtterancePriority.NOTIFICATION_WHISPER,
            createdAtMs = T0,
            maxStaleMs = 500L,
        )
        assertFalse(q.preempt(stale, nowMs = T0 + 1_000L))
        val state = q.state.value
        assertEquals("current", state.current?.id)
        assertEquals(1L, state.droppedStaleCount)
        assertEquals(0L, state.preemptionCount)
        assertEquals(1L, state.enqueuedCount)
        assertEquals(1L, state.startedCount)
    }

    @Test
    fun `preempt with same id as current is a no-op`() {
        val q = newQueue()
        val current = utterance(id = "u1")
        q.enqueue(current, nowMs = T0)
        q.dequeue(nowMs = T0)
        assertTrue(q.preempt(current, nowMs = T0))
        val state = q.state.value
        assertEquals("u1", state.current?.id)
        assertEquals(0L, state.preemptionCount)
        assertEquals(1L, state.enqueuedCount)
        assertEquals(1L, state.startedCount)
    }

    @Test
    fun `state exposes current anchor gains and listener aware gains`() {
        val q = newQueue()
        val anchor = SpatialVoiceAnchor.VoiceOrbWorld(2f, 0f, 0f)
        val u = utterance(anchor = anchor)
        q.enqueue(u, nowMs = T0)
        q.dequeue(nowMs = T0)

        val stateGains = q.state.value.currentGains
        assertNotNull(stateGains)
        assertEquals(0.5f, stateGains!!.right, 1e-4f)
        assertEquals(0f, stateGains.left, 1e-4f)

        val turned = q.activeStereoGains(listenerYawDeg = 90f)
        assertNotNull(turned)
        assertEquals(0.35355338f, turned!!.left, 1e-4f)
        assertEquals(0.35355338f, turned.right, 1e-4f)

        val direct = q.stereoGainsFor(u, listenerYawDeg = 90f)
        assertEquals(turned.left, direct.left, 1e-6f)
        assertEquals(turned.right, direct.right, 1e-6f)

        q.complete(nowMs = T0)
        assertNull(q.state.value.currentGains)
        assertNull(q.activeStereoGains())
    }

    @Test
    fun `clock injection drives default timestamps`() {
        val clock = TestClock(T0)
        val q = newQueue(clock = clock)
        assertTrue(q.enqueue(utterance(id = "user", createdAtMs = T0)))
        clock.nowMs = T0 + 5_000L
        val stale = utterance(
            id = "notif",
            priority = UtterancePriority.NOTIFICATION_WHISPER,
            createdAtMs = T0,
            maxStaleMs = 1_000L,
        )
        assertFalse(q.enqueue(stale))
        assertEquals(1L, q.state.value.droppedStaleCount)
        assertEquals(1L, q.state.value.enqueuedCount)
    }

    @Test
    fun `constructor rejects negative gap and ramp samples`() {
        assertThrows(IllegalArgumentException::class.java) {
            NeuTtsSpatialQueue(interTurnGapMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NeuTtsSpatialQueue(declickRampSamples = -1)
        }
    }

    // ── Barge-in ────────────────────────────────────────────────────────────

    @Test
    fun `bargeIn cancels current flushes interruptible items and reports counts`() {
        val q = newQueue()
        val current = utterance(id = "curr", priority = UtterancePriority.USER_DIALOGUE)
        assertTrue(q.enqueue(current, nowMs = T0))
        assertEquals("curr", q.dequeue(nowMs = T0)?.id)
        assertTrue(q.enqueue(utterance(id = "u1"), nowMs = T0))
        assertTrue(
            q.enqueue(
                utterance(id = "n1", priority = UtterancePriority.NOTIFICATION_WHISPER),
                nowMs = T0,
            ),
        )

        val event = q.bargeIn("user_speech", nowMs = T0)
        val state = q.state.value
        assertNull(state.current)
        assertTrue(state.queued.isEmpty())
        assertEquals("curr", event.cancelledUtteranceId)
        assertEquals(UtterancePriority.USER_DIALOGUE, event.cancelledPriority)
        assertEquals(2, event.flushedQueuedCount)
        assertEquals(0, event.preservedEmergencyCount)
        assertEquals(0, event.preservedNonInterruptibleCount)
        assertEquals(0, event.totalPreservedCount)
        assertEquals("user_speech", event.reason)
        assertEquals(T0, event.timestampMs)
        assertTrue(event.stopLatencyMicros >= 0L)
        assertTrue(event.within10MsBudget)
        assertEquals(1L, state.bargeInCount)
        assertEquals(2L, state.flushedOnBargeInCount)
        assertNull(q.dequeue(nowMs = T0))
    }

    @Test
    fun `bargeIn preserves queued emergency alerts`() {
        val q = newQueue()
        assertTrue(
            q.enqueue(utterance(id = "alert1", priority = UtterancePriority.EMERGENCY_ALERT), nowMs = T0),
        )
        assertTrue(
            q.enqueue(utterance(id = "alert2", priority = UtterancePriority.EMERGENCY_ALERT), nowMs = T0),
        )
        assertTrue(q.enqueue(utterance(id = "drop", priority = UtterancePriority.USER_DIALOGUE), nowMs = T0))

        val event = q.bargeIn("manual", nowMs = T0)
        assertNull(q.state.value.current)
        assertEquals(listOf("alert2"), q.state.value.queued.map { it.id })
        assertEquals(1, event.flushedQueuedCount)
        assertEquals(1, event.preservedEmergencyCount)
        assertEquals(0, event.preservedNonInterruptibleCount)
        assertEquals(1, event.totalPreservedCount)
        assertEquals("alert1", event.cancelledUtteranceId)
        assertEquals(UtterancePriority.EMERGENCY_ALERT, event.cancelledPriority)
        assertEquals("alert2", q.dequeue(nowMs = T0)?.id)
    }

    @Test
    fun `bargeIn preserves non interruptible queued utterances`() {
        val q = newQueue()
        q.enqueue(utterance(id = "curr"), nowMs = T0)
        q.dequeue(nowMs = T0)
        q.enqueue(utterance(id = "keep", interruptible = false), nowMs = T0)
        q.enqueue(utterance(id = "drop", interruptible = true), nowMs = T0)

        val event = q.bargeIn("user_speech", nowMs = T0)
        assertEquals(listOf("keep"), q.state.value.queued.map { it.id })
        assertEquals(1, event.flushedQueuedCount)
        assertEquals(0, event.preservedEmergencyCount)
        assertEquals(1, event.preservedNonInterruptibleCount)
        assertEquals(1, event.totalPreservedCount)
        assertEquals("curr", event.cancelledUtteranceId)
        assertEquals("keep", q.dequeue(nowMs = T0)?.id)
    }

    @Test
    fun `bargeIn with no current flushes pending queue`() {
        val q = newQueue()
        q.enqueue(utterance(id = "u1"), nowMs = T0)
        val event = q.bargeIn("manual", nowMs = T0)
        assertNull(event.cancelledUtteranceId)
        assertNull(event.cancelledPriority)
        assertEquals(1, event.flushedQueuedCount)
        assertNull(q.state.value.current)
        assertTrue(q.state.value.queued.isEmpty())
        assertEquals(1L, q.state.value.bargeInCount)
        assertEquals(1L, q.state.value.flushedOnBargeInCount)
        assertEquals(0L, q.state.value.startedCount)
    }

    @Test
    fun `bargeIn records sub ten millisecond stop latency metrics`() {
        val q = newQueue()
        q.enqueue(utterance(id = "curr"), nowMs = T0)
        q.dequeue(nowMs = T0)
        val event = q.bargeIn("user_speech", nowMs = T0)
        assertTrue(event.stopLatencyMicros >= 0L)
        assertTrue("latency was ${event.stopLatencyMicros} us", event.stopLatencyMicros < 10_000L)
        assertTrue(event.within10MsBudget)
        assertEquals(event.stopLatencyMicros / 1000f, event.stopLatencyMs, 0.0001f)
        val state = q.state.value
        assertEquals(event.stopLatencyMicros, state.lastBargeInLatencyMicros)
        assertTrue(state.maxBargeInLatencyMicros >= event.stopLatencyMicros)
        assertEquals(1L, state.bargeInUnder10MsCount)
        assertTrue(state.lastBargeInWithin10Ms)
        assertEquals(event.stopLatencyMs, state.lastBargeInLatencyMs, 0.0001f)
    }

    @Test
    fun `bargeIn emits event on shared flow history and state`() {
        val q = newQueue()
        val event = q.bargeIn("wake_word", nowMs = T0)
        val collected = runBlocking {
            withTimeout(1_000L) { q.bargeInEvents.first() }
        }
        assertEquals(event, collected)
        assertEquals(listOf(event), q.bargeInHistory)
        assertEquals(event, q.state.value.lastBargeIn)
    }

    @Test
    fun `bargeIn resets paused state`() {
        val q = newQueue()
        q.enqueue(utterance(id = "u1"), nowMs = T0)
        q.dequeue(nowMs = T0)
        q.pause(nowMs = T0)
        assertTrue(q.state.value.paused)
        q.bargeIn("manual", nowMs = T0)
        val state = q.state.value
        assertFalse(state.paused)
        assertNull(state.current)
        assertTrue(state.isIdle)
    }

    @Test
    fun `bargeIn typed reason maps to wire name`() {
        val q = newQueue()
        val event = q.bargeIn(BargeInReason.WAKE_WORD, nowMs = T0)
        assertEquals("wake_word", event.reason)
        assertEquals("emergency_alert", BargeInReason.EMERGENCY_ALERT.wireName)
    }

    @Test
    fun `bargeIn aggregates latency metrics across calls`() {
        val q = newQueue()
        val first = q.bargeIn("manual", nowMs = T0)
        val second = q.bargeIn("user_speech", nowMs = T0 + 1L)
        val state = q.state.value
        assertEquals(2L, state.bargeInCount)
        assertEquals(second, state.lastBargeIn)
        assertEquals(second.stopLatencyMicros, state.lastBargeInLatencyMicros)
        assertEquals(maxOf(first.stopLatencyMicros, second.stopLatencyMicros), state.maxBargeInLatencyMicros)
        assertEquals(2L, state.bargeInUnder10MsCount)
        assertEquals(listOf(first, second), q.bargeInHistory)
    }

    @Test
    fun `bargeIn prunes stale notifications before flushing`() {
        val q = newQueue()
        q.enqueue(utterance(id = "curr"), nowMs = T0)
        q.dequeue(nowMs = T0)
        q.enqueue(
            utterance(
                id = "staleNotif",
                priority = UtterancePriority.NOTIFICATION_WHISPER,
                createdAtMs = T0,
                maxStaleMs = 500L,
            ),
            nowMs = T0,
        )
        q.enqueue(
            utterance(
                id = "freshNotif",
                priority = UtterancePriority.NOTIFICATION_WHISPER,
                createdAtMs = T0,
                maxStaleMs = 2_000L,
            ),
            nowMs = T0,
        )
        val event = q.bargeIn("user_speech", nowMs = T0 + 1_000L)
        assertEquals(1, event.flushedQueuedCount)
        assertEquals(1L, q.state.value.droppedStaleCount)
        assertEquals("curr", event.cancelledUtteranceId)
        assertTrue(q.state.value.queued.isEmpty())
    }

    @Test
    fun `bargeIn preserves both emergency and non interruptible items with cancelled priority`() {
        val q = newQueue()
        q.enqueue(utterance(id = "alert1", priority = UtterancePriority.EMERGENCY_ALERT), nowMs = T0)
        q.enqueue(utterance(id = "alert2", priority = UtterancePriority.EMERGENCY_ALERT), nowMs = T0)
        q.enqueue(utterance(id = "keep", interruptible = false), nowMs = T0)
        q.enqueue(utterance(id = "drop", interruptible = true), nowMs = T0)

        val event = q.bargeIn("manual", nowMs = T0)
        assertEquals("alert1", event.cancelledUtteranceId)
        assertEquals(UtterancePriority.EMERGENCY_ALERT, event.cancelledPriority)
        assertEquals(1, event.preservedEmergencyCount)
        assertEquals(1, event.preservedNonInterruptibleCount)
        assertEquals(2, event.totalPreservedCount)
        assertEquals(1, event.flushedQueuedCount)
        assertEquals(listOf("alert2", "keep"), q.state.value.queued.map { it.id })
    }

    // ── Multi-voice dialogue & declick crossfade ────────────────────────────

    @Test
    fun `dialogue chains amelia haruka oscar with inter turn gaps`() {
        val q = newQueue(interTurnGapMs = 200L)
        val sequence = q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(voiceId = "amelia", text = "Boarding at gate B12"),
                DialogueTurn(voiceId = "haruka", text = "B12ゲートから搭乗します", language = "ja"),
                DialogueTurn(voiceId = "oscar", text = "Gate B12, boarding now"),
            ),
            interTurnGapMs = 200L,
            createdAtMs = T0,
        )
        assertEquals(3, sequence.turnCount)
        assertEquals(listOf("amelia", "haruka", "oscar"), sequence.speakers)
        assertTrue(sequence.isMultiVoice)
        assertEquals(400L, sequence.totalInterTurnGapMs)

        val first = q.dequeue(nowMs = T0)
        assertEquals("amelia", first?.voiceId)
        assertNotNull(q.complete(nowMs = T0 + 500L))

        assertNull(q.dequeue(nowMs = T0 + 699L))
        assertEquals(1L, q.state.value.interTurnGapRemainingMs)

        val second = q.dequeue(nowMs = T0 + 700L)
        assertEquals("haruka", second?.voiceId)
        assertEquals("ja", second?.language)
        assertNotNull(q.complete(nowMs = T0 + 1_000L))

        val third = q.dequeue(nowMs = T0 + 1_200L)
        assertEquals("oscar", third?.voiceId)
        assertNotNull(q.complete(nowMs = T0 + 1_500L))

        assertNull(q.dequeue(nowMs = T0 + 2_000L))
        assertEquals(0L, q.state.value.interTurnGapRemainingMs)
    }

    @Test
    fun `dialogue allows lower priority item to play during gap`() {
        val q = newQueue()
        q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(voiceId = "amelia", text = "One"),
                DialogueTurn(voiceId = "haruka", text = "Two"),
            ),
            interTurnGapMs = 500L,
            createdAtMs = T0,
        )
        assertEquals("amelia", q.dequeue(nowMs = T0)?.voiceId)
        assertNotNull(q.complete(nowMs = T0 + 100L))
        assertTrue(
            q.enqueue(
                utterance(
                    id = "notif",
                    priority = UtterancePriority.NOTIFICATION_WHISPER,
                    createdAtMs = T0 + 200L,
                ),
                nowMs = T0 + 200L,
            ),
        )
        val duringGap = q.dequeue(nowMs = T0 + 200L)
        assertEquals("notif", duringGap?.id)
        assertNotNull(q.complete(nowMs = T0 + 300L))

        assertNull(q.dequeue(nowMs = T0 + 599L))
        assertEquals(1L, q.state.value.interTurnGapRemainingMs)
        val second = q.dequeue(nowMs = T0 + 600L)
        assertEquals("haruka", second?.voiceId)
    }

    @Test
    fun `dialogue sequence metadata reports speakers and gaps`() {
        val q = newQueue(interTurnGapMs = 150L, declickRampSamples = 240)
        val twoTurn = q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(voiceId = "amelia", text = "One"),
                DialogueTurn(voiceId = "haruka", text = "Two"),
            ),
            interTurnGapMs = 150L,
            declickRampSamples = 240,
            createdAtMs = T0,
        )
        assertEquals(2, twoTurn.turnCount)
        assertEquals(listOf("amelia", "haruka"), twoTurn.speakers)
        assertTrue(twoTurn.isMultiVoice)
        assertEquals(150L, twoTurn.totalInterTurnGapMs)
        assertEquals(240, twoTurn.declickRampSamples)
        assertEquals(10f, twoTurn.declickRampDurationMs, 0.001f)

        val single = q.enqueueDialogue(
            turns = listOf(DialogueTurn(voiceId = "oscar", text = "Solo")),
            createdAtMs = T0,
        )
        assertEquals(1, single.turnCount)
        assertFalse(single.isMultiVoice)
        assertEquals(0L, single.totalInterTurnGapMs)
    }

    @Test
    fun `dialogue generated utterances carry sequence metadata and turn overrides`() {
        val q = newQueue(interTurnGapMs = 80L)
        val customAnchor = SpatialVoiceAnchor.VoiceOrbWorld(1f, 0f, -1f)
        val sequence = q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(
                    voiceId = "amelia",
                    text = "One",
                    language = "en",
                    anchor = SpatialVoiceAnchor.EarWhisperLeft,
                    speechRate = 1.1f,
                ),
                DialogueTurn(
                    voiceId = "haruka",
                    text = "Two",
                    language = "ja",
                    anchor = customAnchor,
                    speechRate = 0.9f,
                    priority = UtterancePriority.BARGE_IN_RESPONSE,
                    interruptible = false,
                ),
            ),
            sequenceId = "briefing",
            createdAtMs = T0,
        )
        val first = sequence.utterances[0]
        val second = sequence.utterances[1]
        assertEquals(listOf("briefing#0", "briefing#1"), sequence.utterances.map { it.id })
        assertEquals("briefing", first.sequenceId)
        assertEquals(0, first.sequenceIndex)
        assertEquals("briefing", second.sequenceId)
        assertEquals(1, second.sequenceIndex)
        assertEquals(SpatialVoiceAnchor.EarWhisperLeft, first.anchor)
        assertEquals(customAnchor, second.anchor)
        assertEquals("ja", second.language)
        assertFalse(second.interruptible)
        assertEquals(UtterancePriority.BARGE_IN_RESPONSE, second.priority)
        assertEquals(T0, first.createdAtMs)
        assertEquals(80L, sequence.interTurnGapMs)
        assertEquals("briefing", q.state.value.lastDialogue?.sequenceId)
    }

    @Test
    fun `dialogue zero gap allows immediate next turn`() {
        val q = newQueue(interTurnGapMs = 0L)
        val sequence = q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(voiceId = "amelia", text = "One"),
                DialogueTurn(voiceId = "oscar", text = "Two"),
            ),
            createdAtMs = T0,
        )
        assertEquals(0L, sequence.interTurnGapMs)
        assertEquals("amelia", q.dequeue(nowMs = T0)?.voiceId)
        assertNotNull(q.complete(nowMs = T0 + 100L))
        assertEquals("oscar", q.dequeue(nowMs = T0 + 100L)?.voiceId)
        assertEquals(0L, q.state.value.interTurnGapRemainingMs)
    }

    @Test
    fun `dialogue preserves turn order even if later turn has higher priority`() {
        val q = newQueue()
        q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(
                    voiceId = "amelia",
                    text = "one",
                    priority = UtterancePriority.AMBIENT_NARRATION,
                ),
                DialogueTurn(
                    voiceId = "haruka",
                    text = "two",
                    priority = UtterancePriority.USER_DIALOGUE,
                ),
            ),
            interTurnGapMs = 100L,
            createdAtMs = T0,
        )
        assertEquals("amelia", q.dequeue(nowMs = T0)?.voiceId)
        assertNotNull(q.complete(nowMs = T0 + 10L))
        assertEquals("haruka", q.dequeue(nowMs = T0 + 110L)?.voiceId)
    }

    @Test
    fun `dialogue bargeIn flushes remaining interruptible turns and cleans gates`() {
        val q = newQueue()
        val sequence = q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(voiceId = "amelia", text = "One"),
                DialogueTurn(voiceId = "haruka", text = "Two"),
                DialogueTurn(voiceId = "oscar", text = "Three"),
            ),
            interTurnGapMs = 200L,
            createdAtMs = T0,
        )
        assertEquals("amelia", q.dequeue(nowMs = T0)?.voiceId)
        val event = q.bargeIn("user_speech", nowMs = T0 + 50L)
        assertEquals("${sequence.sequenceId}#0", event.cancelledUtteranceId)
        assertEquals(2, event.flushedQueuedCount)
        assertTrue(q.state.value.queued.isEmpty())
        assertNull(q.dequeue(nowMs = T0 + 1_000L))

        // Reusing the sequence id after the flush must not inherit an old gate.
        val reused = q.enqueueDialogue(
            turns = listOf(DialogueTurn(voiceId = "oscar", text = "Again")),
            sequenceId = sequence.sequenceId,
            createdAtMs = T0 + 1_000L,
            nowMs = T0 + 1_000L,
        )
        assertEquals(sequence.sequenceId, reused.sequenceId)
        assertEquals("oscar", q.dequeue(nowMs = T0 + 1_000L)?.voiceId)
    }

    @Test
    fun `dialogue explicit sequence id and defaults use queue config`() {
        val q = newQueue(interTurnGapMs = 175L, declickRampSamples = 240)
        val auto = q.enqueueDialogue(
            turns = listOf(
                DialogueTurn(voiceId = "amelia", text = "One"),
                DialogueTurn(voiceId = "oscar", text = "Two"),
            ),
            createdAtMs = T0,
        )
        assertEquals("dialogue-1", auto.sequenceId)
        assertEquals(175L, auto.interTurnGapMs)
        assertEquals(240, auto.declickRampSamples)
        assertEquals(10f, auto.declickRampDurationMs, 0.001f)
        assertEquals(175L, q.state.value.interTurnGapMs)
        assertEquals(240, q.state.value.declickRampSamples)

        val explicit = q.enqueueDialogue(
            turns = listOf(DialogueTurn(voiceId = "haruka", text = "Three")),
            sequenceId = " custom-seq ",
            createdAtMs = T0,
        )
        assertEquals("custom-seq", explicit.sequenceId)
        assertEquals("custom-seq#0", explicit.utterances.first().id)
    }

    @Test
    fun `enqueueDialogue rejects empty turns and negative timing`() {
        val q = newQueue()
        assertThrows(IllegalArgumentException::class.java) {
            q.enqueueDialogue(emptyList<DialogueTurn>())
        }
        assertThrows(IllegalArgumentException::class.java) {
            q.enqueueDialogue(
                listOf(DialogueTurn(voiceId = "amelia", text = "hi")),
                interTurnGapMs = -1L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            q.enqueueDialogue(
                listOf(DialogueTurn(voiceId = "amelia", text = "hi")),
                declickRampSamples = -1,
            )
        }
        assertEquals(0L, q.state.value.enqueuedCount)
    }

    @Test
    fun `declickFadeOut fades tail linearly to zero without mutating input`() {
        val pcm = FloatArray(480) { 1f }
        val faded = declickFadeOut(pcm, rampSamples = 120)
        assertEquals(480, faded.size)
        assertFalse(faded === pcm)
        for (i in 0 until 360) {
            assertEquals(1f, faded[i], 0f)
        }
        assertEquals(1f, faded[360], 1e-6f)
        assertEquals(0.49579832f, faded[420], 1e-4f)
        assertEquals(0f, faded[479], 1e-6f)
        assertEquals(1f, pcm[479], 0f)
        for (i in 1 until 120) {
            assertTrue(faded[360 + i] <= faded[360 + i - 1] + 1e-6f)
        }
    }

    @Test
    fun `declickFadeOut default ramp spans five milliseconds at 24 kHz`() {
        val pcm = FloatArray(240) { 0.5f }
        val faded = declickFadeOut(pcm)
        assertEquals(24_000, NeuTtsSpatialQueue.SAMPLE_RATE)
        assertEquals(120, NeuTtsSpatialQueue.DEFAULT_DECLICK_RAMP_SAMPLES)
        assertEquals(5f, NeuTtsSpatialQueue.declickRampDurationMs(120), 0f)
        for (i in 0 until 120) {
            assertEquals(0.5f, faded[i], 0f)
        }
        assertEquals(0.5f, faded[120], 1e-6f)
        assertEquals(0f, faded[239], 1e-6f)
    }

    @Test
    fun `declickFadeOut handles empty zero and single sample ramps`() {
        val empty = declickFadeOut(FloatArray(0))
        assertEquals(0, empty.size)

        val original = floatArrayOf(0.25f, -0.5f, 0.75f)
        val unchanged = declickFadeOut(original, rampSamples = 0)
        assertTrue(unchanged.contentEquals(original))
        assertFalse(unchanged === original)

        val negativeRamp = declickFadeOut(original, rampSamples = -5)
        assertTrue(negativeRamp.contentEquals(original))

        val single = declickFadeOut(floatArrayOf(0.8f), rampSamples = 1)
        assertEquals(0f, single[0], 0f)
    }

    @Test
    fun `declickFadeOut clamps ramp larger than buffer and stays monotonic`() {
        val pcm = FloatArray(10) { 1f }
        val faded = declickFadeOut(pcm, rampSamples = 120)
        assertEquals(1f, faded[0], 1e-6f)
        assertEquals(0f, faded[9], 1e-6f)
        for (i in 1 until 10) {
            assertTrue(faded[i] <= faded[i - 1] + 1e-6f)
        }
        assertTrue(faded.all { it in 0f..1f })
    }

    @Test
    fun `declickFadeOut multiplies samples rather than overwriting them`() {
        val pcm = floatArrayOf(0.8f, -0.8f, 0.6f, 0.4f, -0.4f, 0.2f)
        val faded = declickFadeOut(pcm, rampSamples = 3)
        assertEquals(0.8f, faded[0], 0f)
        assertEquals(-0.8f, faded[1], 0f)
        assertEquals(0.6f, faded[2], 0f)
        assertEquals(0.4f, faded[3], 1e-6f)
        assertEquals(-0.2f, faded[4], 1e-6f)
        assertEquals(0f, faded[5], 1e-6f)
    }

    // ── Concurrency ─────────────────────────────────────────────────────────

    @Test
    fun `concurrent enqueues preserve all items and ordering`() {
        val q = newQueue()
        val threads = 4
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val ready = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)
        repeat(threads) { worker ->
            pool.execute {
                ready.countDown()
                try {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(perThread) { i ->
                        val u = utterance(
                            id = "w$worker-$i",
                            priority = UtterancePriority.USER_DIALOGUE,
                            createdAtMs = T0,
                        )
                        assertTrue(q.enqueue(u, nowMs = T0))
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertNull(failure.get())

        val state = q.state.value
        val total = threads * perThread
        assertEquals(total.toLong(), state.enqueuedCount)
        assertEquals(total, state.queued.size)
        assertEquals(total, state.queued.map { it.id }.distinct().size)
        assertTrue(state.queued.all { it.priority == UtterancePriority.USER_DIALOGUE })
    }

    @Test
    fun `concurrent bargeIns maintain queue accounting invariants`() {
        val q = newQueue()
        val threads = 4
        val perThread = 25
        val total = threads * perThread
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val ready = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)
        repeat(threads) { worker ->
            pool.execute {
                ready.countDown()
                try {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(perThread) { i ->
                        val u = utterance(
                            id = "w$worker-n$i",
                            priority = UtterancePriority.NOTIFICATION_WHISPER,
                            createdAtMs = T0,
                        )
                        assertTrue(q.enqueue(u, nowMs = T0))
                        val event = q.bargeIn("user_speech", nowMs = T0)
                        assertTrue(event.stopLatencyMicros >= 0L)
                        assertEquals(0, q.state.value.queued.count { it.priority == UtterancePriority.EMERGENCY_ALERT })
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS))
        assertNull(failure.get())

        val state = q.state.value
        assertEquals(total.toLong(), state.enqueuedCount)
        assertEquals(total.toLong(), state.bargeInCount)
        assertEquals(total.toLong(), state.flushedOnBargeInCount + state.queued.size.toLong())
        assertNull(state.current)
        assertTrue(state.queued.all { it.priority == UtterancePriority.NOTIFICATION_WHISPER })
    }
}
