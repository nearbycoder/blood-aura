package com.bloodaura.voice.hardening

import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.voice.accessibility.SpatialUiNode
import com.bloodaura.voice.accessibility.UiActionExecutor
import com.bloodaura.voice.accessibility.VoiceAppActionBridge
import com.bloodaura.voice.accessibility.assignNumberLabels
import com.bloodaura.voice.accessibility.extractReadableSummary
import com.bloodaura.voice.dictation.SpatialDictationEngine
import com.bloodaura.voice.journal.TranscriptRedactor
import com.bloodaura.voice.journal.TranscriptSpeaker
import com.bloodaura.voice.journal.VoiceTranscriptJournal
import com.bloodaura.voice.nlu.OfflineSpatialNluEngine
import com.bloodaura.voice.stt.EndpointerConfig
import com.bloodaura.voice.stt.EndpointerFrameResult
import com.bloodaura.voice.stt.EndpointerUtterance
import com.bloodaura.voice.stt.OfflineWhisperSttEngine
import com.bloodaura.voice.stt.STT_FRAME_SAMPLES
import com.bloodaura.voice.stt.STT_SAMPLE_RATE_HZ
import com.bloodaura.voice.stt.SpeechEndpointer
import com.bloodaura.voice.stt.WhisperModelTier
import com.bloodaura.voice.wake.WAKE_HOP_SAMPLES
import com.bloodaura.voice.wake.WAKE_SAMPLE_RATE
import com.bloodaura.voice.wake.WAKE_WINDOW_SAMPLES
import com.bloodaura.voice.wake.WakeNeuralScorer
import com.bloodaura.voice.wake.WakeScorerConfig
import com.bloodaura.voice.wake.WakeWordPowerTier
import com.bloodaura.voice.wake.WakeWordScorer
import com.bloodaura.voice.wake.WakeWordSpotter
import com.bloodaura.voice.wake.WakeWordSpotterConfig
import com.bloodaura.voice.wake.WakeWordStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Deterministic seeded-PRNG hardening suite. Every test uses fixed seeds so failures
 * are reproducible, and nothing here touches Android APIs, the network or the clock.
 */
class VoicePipelineFuzzTest {

    // ─────────────────────────── shared helpers ───────────────────────────

    private fun randomWord(rng: Random, minLen: Int = 5, maxLen: Int = 11): String {
        val letters = "abcdefghijklmnopqrstuvwxyz"
        val length = minLen + rng.nextInt(maxLen - minLen + 1)
        return buildString(length) {
            repeat(length) { append(letters[rng.nextInt(letters.length)]) }
        }
    }

    private fun randomAlnum(rng: Random, length: Int): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz0123456789"
        return buildString(length) {
            repeat(length) { append(alphabet[rng.nextInt(alphabet.length)]) }
        }
    }

    private fun toneSamples(
        count: Int,
        amplitude: Float = 0.35f,
        frequencyHz: Double = 600.0,
    ): ShortArray = ShortArray(count) { index ->
        (Short.MAX_VALUE * amplitude * sin(2.0 * PI * frequencyHz * index / WAKE_SAMPLE_RATE)).toInt().toShort()
    }

    // ═══════════════════════════════════════════════════════════════════════
    // 1. OfflineSpatialNluEngine adversarial fuzz + deterministic compounds
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    fun nluFuzzGarbageUtterancesNeverCrashAndSignalCloudFallback() {
        val rng = Random(0x5717A11L)
        val engine = OfflineSpatialNluEngine()

        val emoji = listOf("🙂", "🚀", "🔥", "😀", "🧠", "🌊", "✨", "🎧", "🌀", "🫠", "🀄", "🧨")
        val symbols = listOf("!!!", "???", "###", "%%%", "***", "___", "~`^|\\", "<>[]{}", "±§©®", "\u0000\uFEFF")
        val sqlTokens = listOf(
            "SELECT", "*", "FROM", "users", "accounts", "WHERE", "1=1", "';", "DROP", "TABLE",
            "notes;", "--", "/*", "*/", "UNION", "ALL", "ORDER", "BY", "' OR '1'='1", "\"", "%", "_",
            "\$var", "{}", "[ ]", "`", "\\", ";",
        )
        val multilingual = listOf(
            "ventana", "música", "canción", "fenêtre", "musique", "chanson",
            "fenster", "musik", "lied", "窓", "音楽", "歌", "窗户", "音乐", "歌曲",
            "창문", "음악", "노래", "نافذة", "موسيقى", "खिड़की", "संगीत",
        )
        val fillerNoise = listOf(
            "qzxv", "vbrk", "plmn", "xzcv", "trwq", "klyp", "mnbv", "zxcd",
            "12345", "0.0", "999999999", "#fff", "%", ".", "~", "|", "@", "=",
        )

        val utterances = ArrayList<String>(324)

        // 80 emoji / symbol garbage strings.
        repeat(80) { index ->
            val sb = StringBuilder()
            val tokens = 1 + rng.nextInt(8)
            repeat(tokens) {
                if (rng.nextBoolean()) sb.append(emoji[rng.nextInt(emoji.size)])
                else sb.append(symbols[rng.nextInt(symbols.size)])
                if (rng.nextBoolean()) sb.append(' ')
            }
            utterances += sb.toString().trim() + if (index % 10 == 0) "🙂🙂🙂" else ""
        }

        // 80 SQL-like payloads.
        repeat(80) {
            val tokenCount = 4 + rng.nextInt(7)
            utterances += (0 until tokenCount)
                .joinToString(" ") { sqlTokens[rng.nextInt(sqlTokens.size)] }
        }

        // 80 very long adversarial strings.
        repeat(80) {
            val sb = StringBuilder()
            val tokenCount = 60 + rng.nextInt(40)
            repeat(tokenCount) {
                when (rng.nextInt(4)) {
                    0 -> sb.append(randomWord(rng, 2, 9))
                    1 -> sb.append(emoji[rng.nextInt(emoji.size)])
                    2 -> sb.append(fillerNoise[rng.nextInt(fillerNoise.size)])
                    else -> sb.append(sqlTokens[rng.nextInt(sqlTokens.size)])
                }
                sb.append(if (rng.nextInt(9) == 0) "\n" else " ")
            }
            utterances += sb.toString()
        }

        // 80 multilingual / mixed-script garbage strings.
        repeat(80) {
            val tokenCount = 2 + rng.nextInt(10)
            utterances += (0 until tokenCount).joinToString(" ") {
                when (rng.nextInt(5)) {
                    0 -> multilingual[rng.nextInt(multilingual.size)]
                    1 -> randomWord(rng)
                    2 -> emoji[rng.nextInt(emoji.size)]
                    3 -> fillerNoise[rng.nextInt(fillerNoise.size)]
                    else -> "x" + rng.nextInt(100_000)
                }
            }
        }

        // Fixed edge cases.
        utterances += listOf(
            "",
            "   ",
            "\t\n\r",
            "!!!",
            "🙂🙂🙂",
            "SELECT * FROM accounts WHERE 1=1; --",
            "ᚠᚢᚦᚨᚱᚲ 日本語 한국어 العربية",
            "a".repeat(800),
        )

        assertTrue("Expected 300+ fuzz utterances", utterances.size >= 300)

        for ((index, utterance) in utterances.withIndex()) {
            val first = engine.parse(utterance)
            val second = engine.parse(utterance)
            val interpreted = engine.interpret(utterance)

            assertEquals("Non-deterministic parse at #$index", first, second)
            assertEquals("interpret() diverged at #$index", first, interpreted)
            assertTrue("Non-finite confidence at #$index: ${first.confidence}", first.confidence.isFinite())
            assertTrue("Confidence out of range at #$index: ${first.confidence}", first.confidence in 0f..1f)
            assertTrue("Blank intent at #$index", first.matchedIntent.isNotBlank())
            assertTrue("Blank confirmation at #$index", first.spokenConfirmation.isNotBlank())

            if (first.commands.isEmpty()) {
                assertTrue(
                    "Unrecognized utterance #$index must request cloud fallback: " +
                        "'${utterance.take(80)}' -> ${first.matchedIntent}",
                    first.needsCloudFallback,
                )
                assertTrue(
                    "Unexpected intent for garbage at #$index: ${first.matchedIntent}",
                    first.matchedIntent in setOf("empty", "unknown", "general_knowledge_query"),
                )
            }
        }
    }

    @Test
    fun nluCompoundCommandsParseDeterministicallyInOrder() {
        val engine = OfflineSpatialNluEngine()
        val compounds = listOf(
            "Switch to cinema mode, dim to 5, and open Plex" to 3,
            "Open YouTube then increase volume to 70" to 2,
            "Dim to 5, open plex, play next track, and mute" to 4,
            "close all windows, set refresh rate to 120 hz, turn on hand rays, and recenter" to 4,
            "dim to 5 and open youtube" to 2,
            "ouvre spotify, augmente le volume" to 2,
        )

        for ((utterance, expectedCount) in compounds) {
            val baseline = engine.parse(utterance)
            assertFalse("Unexpected fallback for '$utterance'", baseline.needsCloudFallback)
            assertEquals("Command count for '$utterance'", expectedCount, baseline.commands.size)
            assertTrue(baseline.confidence.isFinite())

            repeat(4) {
                val again = engine.parse(utterance)
                assertEquals("Determinism failed for '$utterance'", baseline, again)
                assertEquals(baseline.commands.map { it::class.simpleName }, again.commands.map { it::class.simpleName })
                assertEquals(baseline.matchedIntent, again.matchedIntent)
                assertEquals(baseline.spokenConfirmation, again.spokenConfirmation)
            }
        }

        val cinema = engine.parse("Switch to cinema mode, dim to 5, and open Plex")
        assertEquals(5, (cinema.commands[1] as SetElectrochromicDimmingCommand).level)
    }

    // ═══════════════════════════════════════════════════════════════════════
    // 2. OfflineWhisperSttEngine / SpeechEndpointer adversarial PCM
    // ═══════════════════════════════════════════════════════════════════════

    private fun adversarialFrames(): List<Pair<String, List<FloatArray>>> {
        val rng = Random(0x57EE9A11L)
        return listOf(
            "silence" to List(40) { FloatArray(STT_FRAME_SAMPLES) },
            "dc_offset" to List(40) { FloatArray(STT_FRAME_SAMPLES) { 0.9f } },
            "full_scale_square" to List(40) { frame ->
                FloatArray(STT_FRAME_SAMPLES) { sample ->
                    if ((frame + sample) and 1 == 0) 1f else -1f
                }
            },
            "nan_pcm" to List(40) { FloatArray(STT_FRAME_SAMPLES) { Float.NaN } },
            "inf_pcm" to List(40) { frame ->
                FloatArray(STT_FRAME_SAMPLES) { sample ->
                    if ((frame + sample) and 1 == 0) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY
                }
            },
            "random_garbage" to List(20) {
                FloatArray(STT_FRAME_SAMPLES) {
                    when (rng.nextInt(5)) {
                        0 -> rng.nextFloat() * 4f - 2f
                        1 -> Float.MAX_VALUE * if (rng.nextBoolean()) 1f else -1f
                        2 -> Float.MIN_VALUE
                        3 -> 0f
                        else -> rng.nextFloat()
                    }
                }
            },
        )
    }

    private fun assertUtteranceBounds(
        utterance: EndpointerUtterance,
        config: EndpointerConfig,
        label: String,
    ) {
        assertEquals(label, config.sampleRateHz, utterance.sampleRateHz)
        assertTrue(
            "$label preRollSamples=${utterance.preRollSamples} config=${config.preRollSamples}",
            utterance.preRollSamples in 0..config.preRollSamples,
        )
        assertTrue(
            "$label preRollSamples=${utterance.preRollSamples} samples=${utterance.sampleCount}",
            utterance.preRollSamples <= utterance.sampleCount,
        )
        assertTrue(
            "$label sampleCount=${utterance.sampleCount} max=${config.maxUtteranceSamples}",
            utterance.sampleCount in 0..config.maxUtteranceSamples,
        )
        assertTrue("$label start after speech", utterance.startMs <= utterance.speechStartMs)
        assertTrue("$label speech after end", utterance.speechStartMs <= utterance.endMs)
        assertTrue("$label negative duration", utterance.durationMs >= 0L)
    }

    private fun assertFrameResult(
        result: EndpointerFrameResult,
        config: EndpointerConfig,
        label: String,
    ) {
        assertTrue("$label timestamp negative", result.timestampMs >= 0L)
        result.utterance?.let { assertUtteranceBounds(it, config, label) }
        if (result.speechStarted) {
            assertTrue("$label speechStarted while IDLE", result.state != com.bloodaura.voice.stt.EndpointerState.IDLE)
        }
    }

    @Test
    fun endpointerAdversarialPcmNeverCrashesOrLeaksPreRollBounds() {
        val config = EndpointerConfig()

        for ((label, frames) in adversarialFrames()) {
            val endpointer = SpeechEndpointer(config)
            var timeMs = 0L
            for (frame in frames) {
                val result = endpointer.processFrame(frame, timeMs)
                assertFrameResult(result, config, label)
                timeMs += frame.size * 1000L / config.sampleRateHz

                val inFlight = endpointer.currentUtteranceSamples()
                assertTrue(
                    "$label in-flight samples=${inFlight.size} max=${config.maxUtteranceSamples}",
                    inFlight.size <= config.maxUtteranceSamples,
                )
            }
            endpointer.flush(timeMs)?.let { assertUtteranceBounds(it, config, "$label flush") }
            endpointer.reset()
            assertFalse("$label endpointer still speaking after reset", endpointer.isSpeaking)
        }

        // Empty frames and oversized frames must stay safe too.
        val endpointer = SpeechEndpointer(config)
        val emptyResult = endpointer.processFrame(FloatArray(0), 0L)
        assertFrameResult(emptyResult, config, "empty")
        assertNull(emptyResult.utterance)

        // A single frame larger than the 300 ms pre-roll ring must be clipped, not leaked.
        val hugeSilence = FloatArray(config.preRollSamples + 777)
        endpointer.processFrame(hugeSilence, 0L)
        var cursor = 100L
        repeat(8) {
            val result = endpointer.processFrame(
                FloatArray(STT_FRAME_SAMPLES) { i ->
                    (0.3 * sin(2.0 * PI * 440.0 * i / config.sampleRateHz)).toFloat()
                },
                cursor,
            )
            assertFrameResult(result, config, "post-huge")
            cursor += 20L
        }
        repeat(30) {
            val result = endpointer.processFrame(FloatArray(STT_FRAME_SAMPLES), cursor)
            assertFrameResult(result, config, "post-huge-tail")
            cursor += 20L
        }
        endpointer.flush(cursor)?.let { assertUtteranceBounds(it, config, "post-huge-flush") }
    }

    @Test
    fun offlineWhisperSttEngineAdversarialPcmNeverCrashes() {
        val engine = OfflineWhisperSttEngine()
        assertTrue(engine.load(WhisperModelTier.TINY_Q5).isSuccess)
        assertTrue(engine.startListening())

        assertEquals(emptyList<Any>(), engine.feedPcmFrame(FloatArray(0), STT_SAMPLE_RATE_HZ, 0L))
        assertEquals(emptyList<Any>(), engine.feedPcmFrame(FloatArray(0), 48_000, 0L))

        var timeMs = 0L
        for ((label, frames) in adversarialFrames()) {
            for (frame in frames) {
                val segments = engine.feedPcmFrame(frame, STT_SAMPLE_RATE_HZ, timeMs)
                assertTrue(
                    "$label segment timing inverted",
                    segments.all { it.endMs >= it.startMs },
                )
                timeMs += frame.size * 1000L / STT_SAMPLE_RATE_HZ
            }
        }
        // Resampled 48 kHz adversarial input.
        for (frame in listOf(
            FloatArray(480) { Float.NaN },
            FloatArray(480) { if (it and 1 == 0) 1f else -1f },
            FloatArray(480) { Float.POSITIVE_INFINITY },
        )) {
            engine.feedPcmFrame(frame, 48_000, timeMs)
            timeMs += 10L
        }
        engine.flush(timeMs)
        engine.release()
        assertEquals(emptyList<Any>(), engine.feedPcmFrame(FloatArray(STT_FRAME_SAMPLES), STT_SAMPLE_RATE_HZ, timeMs))
    }

    // ═══════════════════════════════════════════════════════════════════════
    // 3. WakeWordSpotter adversarial frames + self-echo suppression
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    fun wakeSpotterHandlesTwoHundredAdversarialFramesPerPatternWithoutCrashing() {
        val config = WakeWordSpotterConfig(
            powerTier = WakeWordPowerTier.ALWAYS_ON_NPU,
            registerBuiltInPhrases = false,
        )
        val capacity = WAKE_SAMPLE_RATE * config.preWakeBufferMs / 1000
        val rng = Random(0x0A4E5EEDL)
        val frameSize = 320

        val patterns: List<Pair<String, (Int) -> ShortArray>> = listOf(
            "silence" to { _ -> ShortArray(frameSize) },
            "white_noise" to { _ ->
                ShortArray(frameSize) { (rng.nextInt(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt() + 1)).toShort() }
            },
            "extreme_clipping" to { frame ->
                ShortArray(frameSize) { sample ->
                    if ((frame + sample) and 1 == 0) Short.MAX_VALUE else Short.MIN_VALUE
                }
            },
            // 16-bit PCM cannot encode NaN; saturated bursts exercise the same degenerate path.
            "nan_equivalent_saturated_burst" to { frame ->
                ShortArray(frameSize) { sample ->
                    when ((frame + sample) % 4) {
                        0 -> Short.MAX_VALUE
                        1 -> Short.MIN_VALUE
                        2 -> 0
                        else -> if (frame and 1 == 0) Short.MAX_VALUE else Short.MIN_VALUE
                    }
                }
            },
        )

        for ((label, generator) in patterns) {
            val spotter = WakeWordSpotter(config = config)
            spotter.start()
            try {
                var timeMs = 0L
                for (frameIndex in 0 until 200) {
                    val frame = generator(frameIndex)
                    val event = spotter.process(frame, timestampMs = timeMs)
                    if (event != null) {
                        assertTrue("$label event preWake too large", event.preWakePcm.size <= capacity)
                        assertEquals(WAKE_SAMPLE_RATE, event.preWakeSampleRate)
                    }
                    assertTrue(
                        "$label preWake size out of bounds: ${spotter.preWakeBufferSizeSamples()}",
                        spotter.preWakeBufferSizeSamples() in 0..capacity,
                    )
                    assertTrue("$label snapshot too large", spotter.snapshotPreWakeAudio().size <= capacity)
                    timeMs += frame.size * 1000L / WAKE_SAMPLE_RATE
                }
                assertEquals(0, spotter.telemetry.value.triggerCount)
            } finally {
                spotter.close()
            }
        }

        // Direct NaN / infinity robustness at the scorer boundary.
        val scorer = WakeWordScorer(WakeScorerConfig())
        repeat(200) { index ->
            val result = scorer.skipFrame(Float.NaN, index.toLong() * 10L, assistantSpeaking = false)
            assertFalse("NaN frame triggered", result.triggered)
        }
        repeat(50) { index ->
            val result = scorer.skipFrame(
                Float.POSITIVE_INFINITY,
                10_000L + index.toLong() * 10L,
                assistantSpeaking = false,
            )
            assertFalse("Infinite frame triggered", result.triggered)
        }
    }

    @Test
    fun wakeSpotterSelfEchoSuppressionBlocksTriggersWhileTtsSpeaking() {
        val spotter = WakeWordSpotter(
            config = WakeWordSpotterConfig(
                powerTier = WakeWordPowerTier.ALWAYS_ON_NPU,
                consecutiveFrames = 2,
                registerBuiltInPhrases = false,
            ),
            neuralScorer = WakeNeuralScorer { 0.99f },
        )
        spotter.start()
        try {
            val speechLike = toneSamples(WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 10)
            val tailSilence = ShortArray(WAKE_HOP_SAMPLES * 3)

            spotter.setAssistantSpeaking(true)
            assertEquals(WakeWordStatus.SUPPRESSED_TTS, spotter.state.value.status)
            var timeMs = 1_000L
            repeat(12) {
                assertNull(spotter.process(speechLike, timestampMs = timeMs))
                timeMs += speechLike.size * 1000L / WAKE_SAMPLE_RATE
            }
            assertNull(spotter.process(tailSilence, timestampMs = timeMs))
            assertNull(spotter.pushToTalk(timestampMs = timeMs + 10L))
            assertEquals(0, spotter.telemetry.value.triggerCount)
            assertTrue(spotter.telemetry.value.rejectedTtsFrames > 0L)
            assertEquals(WakeWordStatus.SUPPRESSED_TTS, spotter.state.value.status)

            spotter.setAssistantSpeaking(false)
            assertEquals(WakeWordStatus.LISTENING, spotter.state.value.status)
            val event = spotter.process(speechLike, timestampMs = timeMs + 5_000L)
            assertNotNull("Expected wake trigger after TTS stopped", event)
            assertEquals(1, spotter.telemetry.value.triggerCount)
        } finally {
            spotter.close()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // 4. SpatialDictationEngine voice-edit fuzz
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    fun dictationFuzzSequencesNeverThrowOrCorruptCursorBounds() {
        val rng = Random(0xD1C7A710L)
        val engine = SpatialDictationEngine()
        val words = listOf(
            "alpha", "bravo", "project", "window", "meeting", "note", "hello", "world",
            "report", "budget", "team", "launch", "today", "tomorrow", "quick", "brown",
            "fox", "jumps", "data", "sync", "panel", "pinned", "xr", "aura",
        )
        val spokenPunctuation = listOf(
            "period", "comma", "question mark", "new line", "dash", "ellipsis",
            "open quote", "close quote", "colon", "semicolon",
        )
        fun pickWord(): String = words[rng.nextInt(words.size)]

        repeat(150) { sequenceIndex ->
            for (step in 0 until 10) {
                val choice = rng.nextInt(100)
                val utterance = when {
                    choice < 44 -> {
                        val count = 1 + rng.nextInt(4)
                        (0 until count).joinToString(" ") {
                            if (rng.nextInt(7) == 0) {
                                spokenPunctuation[rng.nextInt(spokenPunctuation.size)]
                            } else {
                                pickWord()
                            }
                        }
                    }
                    choice < 54 -> "scratch that"
                    choice < 64 -> "undo"
                    choice < 72 -> "redo"
                    choice < 86 -> "replace ${pickWord()} with ${pickWord()}"
                    choice < 95 -> "delete last word"
                    else -> "clear all"
                }

                val result = engine.processUtterance(utterance)
                val state = engine.state.value
                val length = state.committedText.length

                assertEquals(
                    "seq=$sequenceIndex step=$step result/state mismatch for '$utterance'",
                    state.committedText,
                    result.committedText,
                )
                assertEquals("seq=$sequenceIndex step=$step characterCount", length, state.characterCount)
                assertEquals("seq=$sequenceIndex step=$step displayText", state.committedText, state.displayText)
                assertTrue("seq=$sequenceIndex step=$step wordCount", state.wordCount >= 0)
                assertTrue("seq=$sequenceIndex step=$step undoDepth", state.undoDepth >= 0)
                assertTrue("seq=$sequenceIndex step=$step redoDepth", state.redoDepth >= 0)
                assertEquals(state.canUndo, state.undoDepth > 0)
                assertEquals(state.canRedo, state.redoDepth > 0)

                val cursor = state.insertCursorIndex
                if (cursor != null) {
                    assertTrue(
                        "seq=$sequenceIndex step=$step cursor=$cursor len=$length utterance='$utterance'",
                        cursor in 0 until length,
                    )
                }
            }

            // Undo everything then redo everything must keep cursor bounds valid.
            // History is capped at 50 snapshots, so after many sequences the restored
            // text is the oldest snapshot still retained rather than always empty.
            while (engine.state.value.canUndo) {
                engine.processUtterance("undo")
                val undone = engine.state.value
                undone.insertCursorIndex?.let { cursor ->
                    assertTrue(
                        "seq=$sequenceIndex undo cursor=$cursor len=${undone.committedText.length}",
                        cursor in 0 until undone.committedText.length,
                    )
                }
            }
            while (engine.state.value.canRedo) {
                engine.processUtterance("redo")
                val redone = engine.state.value
                redone.insertCursorIndex?.let { cursor ->
                    assertTrue(
                        "seq=$sequenceIndex redo cursor=$cursor len=${redone.committedText.length}",
                        cursor in 0 until redone.committedText.length,
                    )
                }
            }
        }

        val fresh = SpatialDictationEngine()
        assertFalse(fresh.processUtterance("undo").applied)
        assertFalse(fresh.processUtterance("redo").applied)
        assertFalse(fresh.processUtterance("delete last word").applied)
        assertFalse(fresh.processUtterance("clear all").applied)
        assertFalse(fresh.processUtterance("   ").applied)
    }

    // ═══════════════════════════════════════════════════════════════════════
    // 5. VoiceAppActionBridge password / PIN privacy guard
    // ═══════════════════════════════════════════════════════════════════════

    private class RecordingExecutor : UiActionExecutor {
        val spoken = mutableListOf<String>()
        val clicked = mutableListOf<SpatialUiNode>()
        val inputPairs = mutableListOf<Pair<SpatialUiNode, String>>()

        override fun click(node: SpatialUiNode): Boolean {
            clicked += node
            return true
        }

        override fun inputText(node: SpatialUiNode, text: String): Boolean {
            inputPairs += node to text
            return true
        }

        override fun speak(text: String) {
            spoken += text
        }
    }

    @Test
    fun passwordNodesNeverLeakTextInSummariesFeedbackOrLabels() {
        val rng = Random(0x900D5EC7L)
        val pinSecret = "PIN" + randomAlnum(rng, 12)
        val passwordValue = "pwd" + randomAlnum(rng, 14)
        val nestedSecret = "nested" + randomAlnum(rng, 10)
        val typedSecret = "typed" + randomAlnum(rng, 11)
        val secrets = listOf(pinSecret, passwordValue, nestedSecret, typedSecret)

        val pinNode = SpatialUiNode(
            nodeId = "pin",
            text = pinSecret,
            contentDescription = "PIN field",
            className = "android.widget.EditText",
            clickable = true,
            editable = true,
            focused = true,
            boundsLeft = 0,
            boundsTop = 100,
            boundsRight = 200,
            boundsBottom = 140,
            isPassword = true,
            children = listOf(
                SpatialUiNode(
                    nodeId = "pin-child",
                    text = nestedSecret,
                    boundsTop = 105,
                    boundsLeft = 5,
                    isPassword = true,
                ),
            ),
        )
        val passwordNode = SpatialUiNode(
            nodeId = "password",
            text = passwordValue,
            contentDescription = "Password field",
            className = "android.widget.EditText",
            clickable = true,
            editable = true,
            boundsLeft = 0,
            boundsTop = 160,
            boundsRight = 200,
            boundsBottom = 200,
            isPassword = true,
        )
        val tree = SpatialUiNode(
            nodeId = "root",
            className = "android.widget.FrameLayout",
            boundsLeft = 0,
            boundsTop = 0,
            boundsRight = 400,
            boundsBottom = 800,
            children = listOf(
                SpatialUiNode(nodeId = "title", text = "Sign in", boundsTop = 0),
                SpatialUiNode(nodeId = "email", text = "Email address", editable = true, boundsTop = 40),
                pinNode,
                passwordNode,
                SpatialUiNode(nodeId = "note", text = "Reset PIN required", boundsTop = 240),
            ),
        )

        // Direct summary must omit every sensitive field and its subtree.
        val summary = extractReadableSummary(tree)
        assertTrue(summary.contains("Sign in"))
        assertTrue(summary.contains("Email address"))
        assertTrue(summary.contains("Reset PIN required"))
        for (secret in secrets) {
            assertFalse("Summary leaked $secret", summary.contains(secret))
        }
        assertEquals("password field", pinNode.safeLabel)
        assertEquals("password field", passwordNode.safeLabel)

        // Number badge labels must use safe labels only.
        val labels = assignNumberLabels(tree)
        for (numbered in labels) {
            for (secret in secrets) {
                assertFalse("Numbered label leaked $secret", numbered.label.contains(secret))
            }
            if (numbered.node.isPassword) assertEquals("password field", numbered.label)
        }

        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)

        val shown = bridge.showNumbers(tree)
        assertTrue(shown.size >= 2)
        for (numbered in shown) {
            for (secret in secrets) assertFalse(numbered.label.contains(secret))
        }

        val readResult = bridge.handleUtterance("read this page", tree)
        assertTrue(readResult.success)
        assertNotNull(readResult.readAloudText)
        for (secret in secrets) {
            assertFalse("read feedback leaked $secret", readResult.spokenFeedback.contains(secret))
            assertFalse("readAloudText leaked $secret", readResult.readAloudText.orEmpty().contains(secret))
            assertFalse(
                "state lastReadAloudText leaked $secret",
                bridge.state.value.lastReadAloudText.orEmpty().contains(secret),
            )
            assertFalse(
                "state lastSpokenFeedback leaked $secret",
                bridge.state.value.lastSpokenFeedback.orEmpty().contains(secret),
            )
        }

        val clickResult = bridge.handleUtterance("Click PIN field", tree)
        assertTrue(clickResult.success)
        for (secret in secrets) {
            assertFalse("click feedback leaked $secret", clickResult.spokenFeedback.contains(secret))
            assertFalse(
                "click state feedback leaked $secret",
                bridge.state.value.lastSpokenFeedback.orEmpty().contains(secret),
            )
        }

        val typeResult = bridge.handleUtterance("Type $typedSecret", tree)
        assertTrue(typeResult.success)
        for (secret in secrets) {
            assertFalse("type feedback leaked $secret", typeResult.spokenFeedback.contains(secret))
            assertFalse(
                "type state intent leaked $secret",
                bridge.state.value.lastIntent?.text.orEmpty().contains(secret),
            )
            assertFalse(
                "type state raw utterance leaked $secret",
                bridge.state.value.lastIntent?.rawUtterance.orEmpty().contains(secret),
            )
            assertFalse(
                "type state feedback leaked $secret",
                bridge.state.value.lastSpokenFeedback.orEmpty().contains(secret),
            )
        }
        assertEquals("Text entered.", typeResult.spokenFeedback)
        assertEquals("[REDACTED]", bridge.state.value.lastIntent?.text)
        assertEquals("[REDACTED]", bridge.state.value.lastIntent?.rawUtterance)

        val clearResult = bridge.handleUtterance("clear text", tree)
        assertTrue(clearResult.success)
        for (secret in secrets) {
            assertFalse("clear feedback leaked $secret", clearResult.spokenFeedback.contains(secret))
            assertFalse(
                "clear state feedback leaked $secret",
                bridge.state.value.lastSpokenFeedback.orEmpty().contains(secret),
            )
        }

        for (spoken in executor.spoken) {
            for (secret in secrets) {
                assertFalse("Executor spoken text leaked $secret: $spoken", spoken.contains(secret))
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // 6. VoiceTranscriptJournal / TranscriptRedactor PII export guard
    // ═══════════════════════════════════════════════════════════════════════

    private fun buildAdversarialPii(rng: Random): Pair<String, List<String>> {
        val email = "user${rng.nextInt(100_000)}.${randomWord(rng, 4, 8)}@" +
            listOf("example.com", "mail.example.org", "inbox.test.net")[rng.nextInt(3)]
        val area = 200 + rng.nextInt(800)
        val exchange = 200 + rng.nextInt(800)
        val line = rng.nextInt(10_000).toString().padStart(4, '0')
        val phone = "($area) $exchange-$line"
        val cardDigits = buildString(16) { repeat(16) { append(rng.nextInt(10)) } }
        val card = cardDigits.chunked(4).joinToString(" ")
        val ssn = "${100 + rng.nextInt(900)}-${10 + rng.nextInt(90)}-" +
            rng.nextInt(10_000).toString().padStart(4, '0')
        val bearerToken = randomAlnum(rng, 24)
        val bearer = "Authorization: Bearer $bearerToken"
        val text = "Mail $email, call $phone, card $card, ssn $ssn, header $bearer."
        val secrets = listOf(email, phone, card, cardDigits, ssn, bearerToken)
        return text to secrets
    }

    @Test
    fun transcriptRedactorScrubsAdversarialPiiCompletely() {
        val rng = Random(0xF0111CE5L)
        repeat(25) { iteration ->
            val (text, secrets) = buildAdversarialPii(rng)
            val result = TranscriptRedactor.redactResult(text)

            assertTrue("Iteration $iteration not detected as sensitive", result.redacted)
            assertTrue("Iteration $iteration replacements=${result.replacements}", result.replacements >= 5)
            assertTrue("Iteration $iteration not marked changed", result.changed)
            for (secret in secrets) {
                assertFalse(
                    "Redactor leaked '$secret' at iteration $iteration: ${result.text}",
                    result.text.contains(secret),
                )
            }
            assertTrue(result.text.contains(TranscriptRedactor.EMAIL_MASK))
            assertTrue(result.text.contains(TranscriptRedactor.PHONE_MASK))
            assertTrue(result.text.contains(TranscriptRedactor.CARD_MASK))
            assertTrue(result.text.contains(TranscriptRedactor.SSN_MASK))
            assertTrue(result.text.contains(TranscriptRedactor.TOKEN_MASK))

            val secondPass = TranscriptRedactor.redactResult(result.text)
            assertFalse("Redaction not idempotent at iteration $iteration", secondPass.redacted)
            assertEquals(result.text, secondPass.text)
        }
    }

    @Test
    fun transcriptJournalExportsNeverLeakAdversarialPii() {
        val rng = Random(0xE8F0127L)
        val journal = VoiceTranscriptJournal(
            clock = { 1_000_000L },
            initialRedactOnStore = false,
        )
        val allSecrets = mutableListOf<String>()
        val samples = 5
        repeat(samples) { index ->
            val (text, secrets) = buildAdversarialPii(rng)
            allSecrets += secrets
            journal.record(
                sessionId = "session-$index",
                speaker = if (index % 2 == 0) TranscriptSpeaker.USER else TranscriptSpeaker.ASSISTANT,
                text = text,
                timestampMs = 10_000L + index,
                id = "turn-$index",
            )
        }
        assertTrue("Expected raw PII to be stored locally for the export test", journal.turns.isNotEmpty())

        val markdown = journal.exportMarkdown()
        val json = journal.exportJson()
        val srt = journal.exportSrt()

        for ((label, exported) in listOf("markdown" to markdown, "json" to json, "srt" to srt)) {
            for (secret in allSecrets) {
                assertFalse("$label export leaked '$secret'", exported.contains(secret))
            }
            assertTrue("$label export missing email mask", exported.contains(TranscriptRedactor.EMAIL_MASK))
            assertTrue("$label export missing phone mask", exported.contains(TranscriptRedactor.PHONE_MASK))
            assertTrue("$label export missing card mask", exported.contains(TranscriptRedactor.CARD_MASK))
            assertTrue("$label export missing ssn mask", exported.contains(TranscriptRedactor.SSN_MASK))
            assertTrue("$label export missing token mask", exported.contains(TranscriptRedactor.TOKEN_MASK))
        }
    }
}
