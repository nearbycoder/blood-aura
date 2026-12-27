package com.bloodaura.workspace.capture

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialSessionRecorderTest {

    private fun parseObject(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun recordingOf(vararg events: RecordedEvent, durationMs: Long = 5_000L): SessionRecording =
        SessionRecording(
            id = "test-rec",
            startedAtMs = 1_000L,
            durationMs = durationMs,
            initialMode = AuraMode.COMMAND_CENTER,
            events = events.toList(),
        )

    // ── Model serialization ──────────────────────────────────────────────────

    @Test
    fun recordedEventAndSessionRecording_jsonRoundTrip() {
        val recording = SessionRecording(
            id = "rec-1",
            startedAtMs = 1_700_000_000_000L,
            durationMs = 12_500L,
            initialMode = AuraMode.FOCUS_POD,
            events = listOf(
                RecordedEvent(0L, RecordedEventKinds.HAND_GESTURE, """{"gesture":"pinch"}"""),
                RecordedEvent(2_500L, RecordedEventKinds.VOICE_CAPTION, """{"speaker":"aura","text":"Focus mode on"}"""),
            ),
        )

        val compact = SpatialSessionRecorder.exportJson(recording)
        val pretty = SpatialSessionRecorder.exportJson(recording, prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertTrue(compact.contains("focus_pod"))
        assertFalse(compact.contains("FOCUS_POD"))

        val importedCompact = SpatialSessionRecorder.importJson(compact)
        val importedPretty = SpatialSessionRecorder.importJson(pretty)
        assertEquals(recording, importedCompact)
        assertEquals(recording, importedPretty)
    }

    @Test
    fun importJson_toleratesUnknownKeysAndMalformedReturnsNull() {
        val json = """
            {
              "id": "imported",
              "startedAtMs": 42,
              "durationMs": 900,
              "initialMode": "hyper_gaming",
              "extraField": "ignored",
              "events": [
                {"offsetMs": 10, "kind": "hand_gesture", "payloadJson": "{}", "future": true}
              ]
            }
        """.trimIndent()
        val recording = SpatialSessionRecorder.importJson(json)
        assertEquals("imported", recording.id)
        assertEquals(AuraMode.HYPER_GAMING, recording.initialMode)
        assertEquals(1, recording.events.size)
        assertEquals(10L, recording.events.single().offsetMs)

        assertNull(SpatialSessionRecorder.importJsonOrNull("{not-json"))
        assertNull(SpatialSessionRecorder.importJsonOrNull("""{"id":"missing-fields"}"""))
    }

    @Test
    fun importJson_redactsSecretsInHistoricalPayloadsAndClampsNegatives() {
        val filename = SessionRecording(
            id = "legacy",
            startedAtMs = 0L,
            durationMs = -50L,
            events = listOf(
                RecordedEvent(
                    offsetMs = -10L,
                    kind = RecordedEventKinds.VOICE_CAPTION,
                    payloadJson = """{"speaker":"aura","text":"token=super-secret-123"}""",
                ),
            ),
        )
        val raw = SpatialSessionRecorder.exportJson(filename)
        val imported = SpatialSessionRecorder.importJson(raw)
        assertEquals(0L, imported.durationMs)
        assertEquals(0L, imported.events.single().offsetMs)
        assertFalse(imported.events.single().payloadJson.contains("super-secret-123"))
        assertTrue(imported.events.single().payloadJson.contains(SessionRedactor.MASK))
    }

    @Test
    fun eventsBetween_isInclusiveAndPreservesOrder() {
        val recording = recordingOf(
            RecordedEvent(100L, RecordedEventKinds.HAND_GESTURE, "{}"),
            RecordedEvent(500L, RecordedEventKinds.WINDOW_COMMAND, "{}"),
            RecordedEvent(1_000L, RecordedEventKinds.DIMMING_CHANGE, "{}"),
            RecordedEvent(1_500L, RecordedEventKinds.VOICE_CAPTION, "{}"),
        )
        val slice = recording.eventsBetween(500L, 1_500L)
        assertEquals(listOf(500L, 1_000L, 1_500L), slice.map { it.offsetMs })
        assertEquals(4, recording.eventCount)
    }

    // ── Full recording ───────────────────────────────────────────────────────

    @Test
    fun startStopRecording_capturesEventsWithRelativeOffsets() {
        var now = 1_000L
        val recorder = SpatialSessionRecorder(clock = { now })

        assertFalse(recorder.isRecording)
        assertTrue(recorder.startRecording(AuraMode.IMAX_CINEMA))
        assertTrue(recorder.isRecording)
        assertEquals(1_000L, recorder.recordingStartedAtMs)
        assertFalse(recorder.startRecording(AuraMode.FOCUS_POD))

        recorder.recordWindowCommand(
            OpenAppCommand(target = "com.android.chrome", kind = WindowKind.ANDROID_APP),
            atMs = 1_250L,
        )
        recorder.recordDimmingChange(level = 4, auto = true, atMs = 1_600L)
        recorder.recordHandGesture("pinch", "select panel", atMs = 2_000L)
        recorder.recordVoiceCaption("Open Chrome", atMs = 2_500L)

        now = 4_000L
        val recording = recorder.stopRecording()
        assertNotNull(recording)
        recording!!
        assertEquals(1_000L, recording.startedAtMs)
        assertEquals(3_000L, recording.durationMs)
        assertEquals(AuraMode.IMAX_CINEMA, recording.initialMode)
        assertEquals("recording-1000-1", recording.id)
        assertEquals(
            listOf(250L, 600L, 1_000L, 1_500L),
            recording.events.map { it.offsetMs },
        )
        assertEquals(
            listOf(
                RecordedEventKinds.WINDOW_COMMAND,
                RecordedEventKinds.DIMMING_CHANGE,
                RecordedEventKinds.HAND_GESTURE,
                RecordedEventKinds.VOICE_CAPTION,
            ),
            recording.events.map { it.kind },
        )
        assertFalse(recorder.isRecording)
        assertNull(recorder.recordingStartedAtMs)
        assertNull(recorder.stopRecording())
    }

    @Test
    fun stopRecording_durationCoversLateEventsAndClampsClockGoingBackwards() {
        val recorder = SpatialSessionRecorder()
        recorder.startRecording(atMs = 1_000L)
        recorder.recordHandGesture("swipe_left", atMs = 3_000L)
        val recording = recorder.stopRecording(atMs = 2_000L)!!
        assertEquals(2_000L, recording.durationMs)
        assertEquals(2_000L, recording.events.single().offsetMs)

        recorder.startRecording(atMs = 5_000L)
        recorder.recordHandGesture("tap", atMs = 4_900L)
        val second = recorder.stopRecording(atMs = 4_800L)!!
        assertEquals(0L, second.durationMs)
        assertEquals(0L, second.events.single().offsetMs)
    }

    @Test
    fun cancelRecording_discardsActiveSessionAndAllowsRestart() {
        val recorder = SpatialSessionRecorder()
        assertFalse(recorder.cancelRecording())
        assertTrue(recorder.startRecording(AuraMode.SPATIAL_PARTY, atMs = 100L))
        recorder.recordHandGesture("tap", atMs = 200L)
        assertTrue(recorder.cancelRecording())
        assertFalse(recorder.isRecording)
        assertNull(recorder.stopRecording(atMs = 300L))

        assertTrue(recorder.startRecording(AuraMode.HYPER_GAMING, atMs = 400L))
    }

    @Test
    fun recording_excludesEventsRecordedBeforeStartButClipIncludesThem() {
        val recorder = SpatialSessionRecorder()
        recorder.recordHandGesture("before", atMs = 99_000L)
        recorder.startRecording(atMs = 100_000L)
        recorder.recordHandGesture("during", atMs = 101_000L)
        val clip = recorder.clipLastSeconds(15, atMs = 102_000L)
        val recording = recorder.stopRecording(atMs = 102_000L)!!

        assertEquals(87_000L, clip.startedAtMs)
        assertEquals(listOf(12_000L, 14_000L), clip.events.map { it.offsetMs })
        assertEquals(2, clip.events.size)
        assertEquals(listOf(1_000L), recording.events.map { it.offsetMs })
        val duringPayload = parseObject(recording.events.single().payloadJson)
        assertEquals("during", duringPayload["gesture"]!!.jsonPrimitive.content)
    }

    @Test
    fun activeRecording_eventsStaySortedWithStableOrderForEqualOffsets() {
        val recorder = SpatialSessionRecorder()
        recorder.startRecording(atMs = 0L)
        recorder.recordHandGesture("first", atMs = 300L)
        recorder.recordHandGesture("second", atMs = 100L)
        recorder.recordHandGesture("third", atMs = 300L)
        val recording = recorder.stopRecording(atMs = 500L)!!

        assertEquals(listOf(100L, 300L, 300L), recording.events.map { it.offsetMs })
        assertEquals(
            listOf("second", "first", "third"),
            recording.events.map { parseObject(it.payloadJson)["gesture"]!!.jsonPrimitive.content },
        )
    }

    // ── Rolling ring buffer clips ────────────────────────────────────────────

    @Test
    fun clipLastSeconds_15And30SecondWindowsIncludeBoundaryAndDropOlderEvents() {
        val recorder = SpatialSessionRecorder()
        recorder.recordHandGesture("t1", atMs = 1_000L)
        recorder.recordHandGesture("t10", atMs = 10_000L)
        recorder.recordHandGesture("t20", atMs = 20_000L)
        recorder.recordHandGesture("t31", atMs = 31_000L)
        recorder.recordHandGesture("t44", atMs = 44_000L)
        recorder.recordHandGesture("t45", atMs = 45_000L)

        val clip15 = recorder.clipLastSeconds(15, atMs = 45_000L)
        assertEquals(30_000L, clip15.startedAtMs)
        assertEquals(15_000L, clip15.durationMs)
        assertEquals(listOf(1_000L, 14_000L, 15_000L), clip15.events.map { it.offsetMs })
        assertEquals(
            listOf("t31", "t44", "t45"),
            clip15.events.map { parseObject(it.payloadJson)["gesture"]!!.jsonPrimitive.content },
        )

        val clip30 = recorder.clipLastSeconds(30, atMs = 45_000L)
        assertEquals(15_000L, clip30.startedAtMs)
        assertEquals(30_000L, clip30.durationMs)
        assertEquals(listOf(5_000L, 16_000L, 29_000L, 30_000L), clip30.events.map { it.offsetMs })
        assertTrue(clip15.id != clip30.id)

        // Convenience helpers and boundary inclusion when an event sits exactly on windowStart.
        recorder.recordHandGesture("boundary", atMs = 60_000L)
        val exactBoundary = recorder.clipLast15Seconds(atMs = 75_000L)
        assertEquals(0L, exactBoundary.events.last().offsetMs)
        assertEquals("boundary", parseObject(exactBoundary.events.last().payloadJson)["gesture"]!!.jsonPrimitive.content)

        val atThirty = recorder.clipLast30Seconds(atMs = 45_000L)
        assertEquals(listOf(5_000L, 16_000L, 29_000L, 30_000L), atThirty.events.map { it.offsetMs })
    }

    @Test
    fun clipLastSeconds_usesModeActiveAtWindowStart() {
        val recorder = SpatialSessionRecorder()
        recorder.startRecording(AuraMode.COMMAND_CENTER, atMs = 0L)
        recorder.recordWindowCommand(SwitchModeCommand(AuraMode.IMAX_CINEMA), atMs = 5_000L)
        recorder.recordModeChange(AuraMode.FOCUS_POD, atMs = 30_000L)
        recorder.recordHandGesture("pinch", atMs = 32_000L)

        assertEquals(AuraMode.FOCUS_POD, recorder.currentMode)

        // Window [5_000, 20_000] starts exactly at the switch to IMAX.
        assertEquals(AuraMode.IMAX_CINEMA, recorder.clipLastSeconds(15, atMs = 20_000L).initialMode)
        // Window [4_000, 19_000] starts before the switch -> COMMAND_CENTER.
        assertEquals(AuraMode.COMMAND_CENTER, recorder.clipLastSeconds(15, atMs = 19_000L).initialMode)
        // Window [25_000, 40_000] starts before the FOCUS_POD change -> still IMAX.
        assertEquals(AuraMode.IMAX_CINEMA, recorder.clipLastSeconds(15, atMs = 40_000L).initialMode)
        // Window [30_000, 45_000] starts exactly at the FOCUS_POD change.
        assertEquals(AuraMode.FOCUS_POD, recorder.clipLastSeconds(15, atMs = 45_000L).initialMode)
        // Default mode before any mode event is COMMAND_CENTER.
        val fresh = SpatialSessionRecorder()
        fresh.recordHandGesture("tap", atMs = 1_000L)
        assertEquals(AuraMode.COMMAND_CENTER, fresh.clipLastSeconds(15, atMs = 2_000L).initialMode)
    }

    @Test
    fun clipLastSeconds_rejectsInvalidDurationsAndRespectsRetentionAndCapacity() {
        val recorder = SpatialSessionRecorder(maxBufferedEvents = 3)
        for (i in 1..5) {
            recorder.recordHandGesture("g$i", atMs = i * 1_000L)
        }
        assertEquals(3, recorder.bufferedEventCount)
        val clip = recorder.clipLastSeconds(15, atMs = 5_000L)
        assertEquals(listOf("g3", "g4", "g5"), clip.events.map { parseObject(it.payloadJson)["gesture"]!!.jsonPrimitive.content })

        val retentionRecorder = SpatialSessionRecorder(retentionMs = 10_000L)
        retentionRecorder.recordHandGesture("old", atMs = 1_000L)
        retentionRecorder.recordHandGesture("new", atMs = 20_000L)
        val retained = retentionRecorder.clipLastSeconds(15, atMs = 20_000L)
        assertEquals(1, retained.events.size)
        assertEquals("new", parseObject(retained.events.single().payloadJson)["gesture"]!!.jsonPrimitive.content)

        assertThrowsIllegalArgument { recorder.clipLastSeconds(0, atMs = 5_000L) }
        assertThrowsIllegalArgument { recorder.clipLastSeconds(-15, atMs = 5_000L) }
        assertThrowsIllegalArgument { SpatialSessionRecorder(retentionMs = 0L) }
        assertThrowsIllegalArgument { SpatialSessionRecorder(maxBufferedEvents = 0) }
    }

    @Test
    fun clearBuffer_keepsActiveRecordingIntactAndResetClearsEverything() {
        val recorder = SpatialSessionRecorder()
        recorder.startRecording(AuraMode.IMAX_CINEMA, atMs = 0L)
        recorder.recordHandGesture("a", atMs = 100L)
        recorder.clearBuffer()
        assertEquals(0, recorder.bufferedEventCount)
        assertTrue(recorder.isRecording)
        recorder.recordHandGesture("b", atMs = 200L)

        val clip = recorder.clipLastSeconds(15, atMs = 300L)
        assertEquals(1, clip.events.size)
        assertEquals(AuraMode.IMAX_CINEMA, clip.initialMode) // mode history survives clearBuffer

        recorder.reset()
        assertFalse(recorder.isRecording)
        assertEquals(0, recorder.bufferedEventCount)
        assertEquals(AuraMode.COMMAND_CENTER, recorder.currentMode)
        assertNull(recorder.stopRecording(atMs = 400L))
    }

    // ── Payload capture ──────────────────────────────────────────────────────

    @Test
    fun recordWindowCommand_encodesProtocolEnvelopes() {
        val recorder = SpatialSessionRecorder()
        val open = OpenAppCommand(target = "com.android.chrome", kind = WindowKind.ANDROID_APP)
        val close = CloseAppCommand(windowId = "win-7")
        recorder.startRecording(atMs = 0L)
        recorder.recordWindowCommand(open, atMs = 100L)
        recorder.recordWindowCommand(close, atMs = 200L)
        recorder.recordWindowCommand(ListOpenWindowsCommand, atMs = 300L)
        recorder.recordWindowCommand(SwitchModeCommand(AuraMode.HYPER_GAMING), atMs = 400L)
        val recording = recorder.stopRecording(atMs = 500L)!!

        val decoded = recording.events.map { AuraProtocolCodec.decode(it.payloadJson) }
        assertEquals(open, decoded[0])
        assertEquals(close, decoded[1])
        assertEquals(ListOpenWindowsCommand, decoded[2])
        assertEquals(SwitchModeCommand(AuraMode.HYPER_GAMING), decoded[3])
        assertEquals(AuraMode.HYPER_GAMING, recorder.currentMode)
    }

    @Test
    fun recordWindowCommand_redactsSecretsInsideTargetsAndUrls() {
        val recorder = SpatialSessionRecorder()
        val open = OpenAppCommand(
            target = "https://example.com/callback?token=supersecret123&tab=2",
            kind = WindowKind.WEB_PANEL,
        )
        recorder.recordWindowCommand(open, atMs = 1_000L)
        val event = recorder.clipLastSeconds(15, atMs = 2_000L).events.single()
        assertFalse(event.payloadJson.contains("supersecret123"))
        assertTrue(event.payloadJson.contains(SessionRedactor.MASK))
        assertTrue(event.payloadJson.contains("tab=2"))
        val decoded = AuraProtocolCodec.decode(event.payloadJson) as OpenAppCommand
        assertTrue(decoded.target.contains("token=${SessionRedactor.MASK}"))
    }

    @Test
    fun recordDimmingChange_clampsAndEncodesLevelAndAuto() {
        val recorder = SpatialSessionRecorder()
        recorder.recordDimmingChange(level = -3, auto = false, atMs = 100L)
        recorder.recordDimmingChange(level = 9, auto = true, atMs = 200L)
        recorder.recordDimmingChange(level = 3, atMs = 300L)
        val clip = recorder.clipLastSeconds(15, atMs = 500L)
        assertEquals(3, clip.events.size)
        val payloads = clip.events.map { parseObject(it.payloadJson) }
        assertEquals(0, payloads[0]["level"]!!.jsonPrimitive.int)
        assertFalse(payloads[0]["auto"]!!.jsonPrimitive.boolean)
        assertEquals(SpatialSessionRecorder.MAX_DIMMING_LEVEL, payloads[1]["level"]!!.jsonPrimitive.int)
        assertTrue(payloads[1]["auto"]!!.jsonPrimitive.boolean)
        assertEquals(3, payloads[2]["level"]!!.jsonPrimitive.int)
        assertFalse(payloads[2]["auto"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun recordHandGesture_encodesMarkerWithOptionalDetail() {
        val recorder = SpatialSessionRecorder()
        recorder.recordHandGesture("  pinch  ", atMs = 100L)
        recorder.recordHandGesture("palm_menu", "left hand open palm", atMs = 200L)
        val events = recorder.clipLastSeconds(15, atMs = 300L).events
        val first = parseObject(events[0].payloadJson)
        assertEquals("pinch", first["gesture"]!!.jsonPrimitive.content)
        assertNull(first["detail"])
        val second = parseObject(events[1].payloadJson)
        assertEquals("palm_menu", second["gesture"]!!.jsonPrimitive.content)
        assertEquals("left hand open palm", second["detail"]!!.jsonPrimitive.content)

        assertThrowsIllegalArgument { recorder.recordHandGesture("   ", atMs = 400L) }
    }

    @Test
    fun recordVoiceCaption_redactsApiKeysPasswordsBearerTokensAndJwt() {
        val recorder = SpatialSessionRecorder()
        val fakeOpenAiKey = "sk-" + "proj-abcdefgh12345678"
        val rawCaption = "Open YouTube. My API key is $fakeOpenAiKey, " +
            "my password is hunter2, call https://x.test/hook?token=abc123secret&ok=true, " +
            "and use Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijk"
        recorder.recordVoiceCaption(rawCaption, speaker = "aura", atMs = 1_000L)

        val event = recorder.clipLastSeconds(15, atMs = 2_000L).events.single()
        assertEquals(RecordedEventKinds.VOICE_CAPTION, event.kind)
        val payload = parseObject(event.payloadJson)
        val text = payload["text"]!!.jsonPrimitive.content
        assertEquals("aura", payload["speaker"]!!.jsonPrimitive.content)

        assertFalse(text.contains(fakeOpenAiKey))
        assertFalse(text.contains("hunter2"))
        assertFalse(text.contains("abc123secret"))
        assertFalse(text.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(text.contains("Open YouTube"))
        assertTrue(text.contains("https://x.test/hook?token=${SessionRedactor.MASK}&ok=true"))
        assertTrue(text.count { it == '[' } >= 4)
        assertFalse(event.payloadJson.contains("hunter2"))
    }

    @Test
    fun recordVoiceCaption_keepsQuotesValidJsonAndLeavesHarmlessSpeechAlone() {
        val recorder = SpatialSessionRecorder()
        recorder.recordVoiceCaption("""He said "hello" and api_key="abc12345"""", atMs = 100L)
        recorder.recordVoiceCaption("my password is superSecret99", atMs = 200L)
        recorder.recordVoiceCaption("The token is ready for the demo", atMs = 300L)
        recorder.recordVoiceCaption("Open Spotify and play jazz", atMs = 400L)
        val events = recorder.clipLastSeconds(15, atMs = 500L).events

        val first = parseObject(events[0].payloadJson)["text"]!!.jsonPrimitive.content
        assertTrue(first.contains("\"hello\""))
        assertFalse(first.contains("abc12345"))
        assertTrue(first.contains(SessionRedactor.MASK))

        val second = parseObject(events[1].payloadJson)["text"]!!.jsonPrimitive.content
        assertEquals("my password is ${SessionRedactor.MASK}", second)

        assertEquals(
            "The token is ready for the demo",
            parseObject(events[2].payloadJson)["text"]!!.jsonPrimitive.content,
        )
        assertEquals(
            "Open Spotify and play jazz",
            parseObject(events[3].payloadJson)["text"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun redactor_masksAdditionalTokenFormatsAndPreservesHarmlessText() {
        val fakeGh = "ghp_" + "abcdefghijklmnopqrstuvwxyz0123456789"
        val fakeAws = "AKIA" + "ABCDEFGHIJKLMNOP"
        val fakeSlack = "xoxb-" + "1234567890-abcdef"
        val text = "$fakeGh $fakeAws $fakeSlack passcode=letmein token: 987654321"
        val redacted = SessionRedactor.redact(text)
        for (secret in listOf("ghp_" + "abcdefghij", fakeAws, "xoxb-" + "1234567890", "letmein", "987654321")) {
            assertFalse("Leaked $secret in $redacted", redacted.contains(secret))
        }
        assertTrue(redacted.contains("passcode=${SessionRedactor.MASK}"))
        assertTrue(redacted.contains("token: ${SessionRedactor.MASK}"))

        val harmless = "Arrange my windows in panoramic arc at 24 degrees, user@example.com"
        assertEquals(harmless, SessionRedactor.redact(harmless))
        assertEquals("", SessionRedactor.redact(""))
        assertEquals(redacted, SessionRedactor.redact(redacted)) // idempotent
    }

    @Test
    fun recorderInstanceExportImportMatchesCompanionAndRoundTripsTimeline() {
        val recorder = SpatialSessionRecorder()
        recorder.startRecording(AuraMode.FOCUS_POD, atMs = 10_000L)
        recorder.recordWindowCommand(OpenAppCommand(target = "docs", kind = WindowKind.WEB_PANEL), atMs = 10_500L)
        recorder.recordDimmingChange(3, atMs = 11_000L)
        recorder.recordHandGesture("palm_menu", atMs = 11_500L)
        recorder.recordVoiceCaption("Dimming set to three", atMs = 12_000L)
        val recording = recorder.stopRecording(atMs = 15_000L)!!

        val exported = recorder.exportRecording(recording)
        val imported = recorder.importRecording(exported)
        assertEquals(recording, imported)
        assertEquals(SpatialSessionRecorder.exportJson(recording), exported)
    }

    // ── Deterministic replay cursor ──────────────────────────────────────────

    @Test
    fun replayCursor_1xEmitsEventsInOrderExactlyOnce() {
        val recording = recordingOf(
            RecordedEvent(100L, RecordedEventKinds.HAND_GESTURE, """{"gesture":"a"}"""),
            RecordedEvent(500L, RecordedEventKinds.WINDOW_COMMAND, """{"name":"open_app"}"""),
            RecordedEvent(500L, RecordedEventKinds.DIMMING_CHANGE, """{"level":2}"""),
            RecordedEvent(1_500L, RecordedEventKinds.VOICE_CAPTION, """{"text":"done"}"""),
            durationMs = 2_000L,
        )
        val cursor = SessionReplayCursor(recording)
        assertEquals(1.0, cursor.speed, 0.0)
        assertEquals(2_000L, cursor.timelineDurationMs)
        assertEquals(4, cursor.eventCount)
        assertEquals(0L, cursor.positionMs)
        assertEquals(4, cursor.remainingEventCount)
        assertEquals(100L, cursor.nextEvent!!.offsetMs)

        assertTrue(cursor.step(99L).isEmpty())
        assertEquals(99L, cursor.positionMs)
        assertEquals(listOf(100L), cursor.step(1L).map { it.offsetMs })

        val atFiveHundred = cursor.step(400L)
        assertEquals(listOf(500L, 500L), atFiveHundred.map { it.offsetMs })
        assertEquals(
            listOf(RecordedEventKinds.WINDOW_COMMAND, RecordedEventKinds.DIMMING_CHANGE),
            atFiveHundred.map { it.kind },
        )
        assertTrue(cursor.step(999L).isEmpty())
        assertEquals(listOf(1_500L), cursor.step(1L).map { it.offsetMs })
        assertEquals(4, cursor.emittedEventCount)
        assertEquals(0, cursor.remainingEventCount)
        assertNull(cursor.nextEvent)
        assertFalse(cursor.isFinished)

        assertTrue(cursor.step(10_000L).isEmpty())
        assertEquals(2_000L, cursor.positionMs)
        assertTrue(cursor.isFinished)
        assertEquals(4, cursor.emittedEvents().size)

        // Replaying from reset produces the identical sequence.
        cursor.reset()
        assertFalse(cursor.isFinished)
        assertEquals(listOf(100L, 500L, 500L, 1_500L), cursor.step(1_500L).map { it.offsetMs })
        assertFalse(cursor.isFinished)
        assertTrue(cursor.step(500L).isEmpty())
        assertTrue(cursor.isFinished)
    }

    @Test
    fun replayCursor_halfSpeedAndDoubleSpeedScaleElapsedTime() {
        val recording = recordingOf(
            RecordedEvent(500L, RecordedEventKinds.HAND_GESTURE, """{"gesture":"half"}"""),
            RecordedEvent(1_000L, RecordedEventKinds.HAND_GESTURE, """{"gesture":"full"}"""),
            RecordedEvent(2_000L, RecordedEventKinds.HAND_GESTURE, """{"gesture":"double"}"""),
            durationMs = 2_000L,
        )

        val slow = SessionReplayCursor(recording, SessionReplayCursor.SPEED_HALF)
        assertTrue(slow.step(999L).isEmpty())
        assertEquals(499L, slow.positionMs)
        val slowFirst = slow.step(1L)
        assertEquals(listOf(500L), slowFirst.map { it.offsetMs })
        assertEquals(500L, slow.positionMs)
        assertTrue(slow.step(999L).isEmpty())
        val slowSecond = slow.step(1L)
        assertEquals(listOf(1_000L), slowSecond.map { it.offsetMs })
        assertEquals(1_000L, slow.positionMs)
        assertEquals(listOf(2_000L), slow.step(2_000L).map { it.offsetMs })

        val fast = SessionReplayCursor(recording, SessionReplayCursor.SPEED_DOUBLE)
        assertTrue(fast.step(249L).isEmpty())
        assertEquals(498L, fast.positionMs)
        assertEquals(listOf(500L), fast.step(1L).map { it.offsetMs })
        assertEquals(500L, fast.positionMs)
        val both = fast.step(250L) // +500ms timeline -> lands on 1_000
        assertEquals(listOf(1_000L), both.map { it.offsetMs })
        assertEquals(1_000L, fast.positionMs)
        assertEquals(listOf(2_000L), fast.step(500L).map { it.offsetMs })
        assertTrue(fast.isFinished)

        assertEquals(
            listOf(0.5, 1.0, 2.0),
            SessionReplayCursor.SUPPORTED_SPEEDS,
        )
    }

    @Test
    fun replayCursor_speedCanChangeMidPlayback() {
        val recording = recordingOf(
            RecordedEvent(500L, RecordedEventKinds.HAND_GESTURE, "{}"),
            RecordedEvent(1_000L, RecordedEventKinds.HAND_GESTURE, "{}"),
            durationMs = 1_000L,
        )
        val cursor = SessionReplayCursor(recording, 0.5)
        assertTrue(cursor.step(200L).isEmpty()) // position 100
        cursor.speed = 2.0
        assertEquals(2.0, cursor.speed, 0.0)
        assertTrue(cursor.step(199L).isEmpty()) // position 498
        assertEquals(498L, cursor.positionMs)
        assertEquals(listOf(500L), cursor.step(1L).map { it.offsetMs }) // position 500
        assertEquals(listOf(1_000L), cursor.step(250L).map { it.offsetMs })
        assertTrue(cursor.isFinished)
    }

    @Test
    fun replayCursor_seekResetAdvanceToAndStepToEndBehaveDeterministically() {
        val recording = recordingOf(
            RecordedEvent(0L, RecordedEventKinds.MODE_CHANGE, """{"mode":"command_center"}"""),
            RecordedEvent(500L, RecordedEventKinds.HAND_GESTURE, "{}"),
            RecordedEvent(1_000L, RecordedEventKinds.HAND_GESTURE, "{}"),
            RecordedEvent(2_000L, RecordedEventKinds.HAND_GESTURE, "{}"),
            durationMs = 2_500L,
        )
        val cursor = SessionReplayCursor(recording)

        assertEquals(listOf(0L), cursor.step(0L).map { it.offsetMs })

        cursor.seekTo(500L)
        assertEquals(500L, cursor.positionMs)
        assertEquals(2, cursor.emittedEventCount)
        assertEquals(listOf(0L, 500L), cursor.emittedEvents().map { it.offsetMs })
        assertEquals(listOf(1_000L, 2_000L), cursor.remainingEvents().map { it.offsetMs })

        assertEquals(listOf(1_000L), cursor.step(500L).map { it.offsetMs })
        cursor.speed = 2.0
        assertEquals(listOf(2_000L), cursor.step(500L).map { it.offsetMs }) // +1000ms
        assertEquals(2_000L, cursor.positionMs)

        // Moving backwards rewinds without emitting.
        assertTrue(cursor.advanceTo(100L).isEmpty())
        assertEquals(100L, cursor.positionMs)
        assertEquals(1, cursor.emittedEventCount)
        cursor.speed = 1.0
        assertEquals(listOf(500L), cursor.step(400L).map { it.offsetMs })

        // Seeking to 0 rewinds completely so offset-0 events fire again.
        cursor.seekTo(0L)
        assertEquals(0, cursor.emittedEventCount)
        assertEquals(4, cursor.remainingEventCount)
        assertEquals(listOf(0L), cursor.step(0L).map { it.offsetMs })

        // Seeking beyond the end clamps and finishes.
        cursor.seekTo(99_999L)
        assertEquals(2_500L, cursor.positionMs)
        assertTrue(cursor.isFinished)
        assertEquals(0, cursor.remainingEventCount)

        // Seek into the middle marks <= target as emitted.
        cursor.seekTo(1_000L)
        assertEquals(3, cursor.emittedEventCount)
        assertEquals(2_000L, cursor.nextEvent!!.offsetMs)
        assertFalse(cursor.isFinished)

        cursor.reset()
        assertEquals(4, cursor.remainingEventCount)
        assertEquals(listOf(0L, 500L, 1_000L, 2_000L), cursor.stepToEnd().map { it.offsetMs })
        assertTrue(cursor.isFinished)
        assertTrue(cursor.stepToEnd().isEmpty())
    }

    @Test
    fun replayCursor_eventsBeyondDurationExtendTimelineEnd() {
        val recording = recordingOf(
            RecordedEvent(2_500L, RecordedEventKinds.HAND_GESTURE, "{}"),
            durationMs = 1_000L,
        )
        val cursor = SessionReplayCursor(recording)
        assertEquals(2_500L, cursor.timelineDurationMs)
        assertTrue(cursor.step(1_000L).isEmpty())
        assertTrue(cursor.step(1_499L).isEmpty())
        assertEquals(listOf(2_500L), cursor.step(1L).map { it.offsetMs })
        assertTrue(cursor.isFinished)
    }

    @Test
    fun replayCursor_rejectsInvalidSpeedAndNegativeTime() {
        val recording = recordingOf(RecordedEvent(100L, RecordedEventKinds.HAND_GESTURE, "{}"))
        assertThrowsIllegalArgument { SessionReplayCursor(recording, 0.0) }
        assertThrowsIllegalArgument { SessionReplayCursor(recording, -1.0) }
        assertThrowsIllegalArgument { SessionReplayCursor(recording, Double.NaN) }
        assertThrowsIllegalArgument { SessionReplayCursor(recording, Double.POSITIVE_INFINITY) }

        val cursor = SessionReplayCursor(recording, 1.0)
        assertThrowsIllegalArgument { cursor.speed = 0.0 }
        // Failed setter validation leaves the previous speed intact.
        assertEquals(1.0, cursor.speed, 0.0)
        cursor.speed = 0.25
        assertEquals(0.25, cursor.speed, 0.0)

        assertThrowsIllegalArgument { cursor.step(-1L) }
        assertThrowsIllegalArgument { cursor.advanceTo(-1L) }
        assertNull(Json.parseToJsonElement(recording.events.single().payloadJson).jsonObject["missing"])
    }

    @Test
    fun replayCursor_emptyRecordingIsImmediatelyFinished() {
        val recording = SessionRecording(
            id = "empty",
            startedAtMs = 0L,
            durationMs = 0L,
            initialMode = AuraMode.COMMAND_CENTER,
            events = emptyList(),
        )
        val cursor = SessionReplayCursor(recording)
        assertTrue(cursor.isFinished)
        assertTrue(cursor.step(100L).isEmpty())
        assertTrue(cursor.stepToEnd().isEmpty())
        assertNull(cursor.nextEvent)
        assertEquals(0, cursor.eventCount)
        assertEquals(0, cursor.remainingEventCount)
        cursor.reset()
        assertTrue(cursor.isFinished)
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        var thrown = false
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            thrown = true
        }
        assertTrue("Expected IllegalArgumentException", thrown)
    }
}
