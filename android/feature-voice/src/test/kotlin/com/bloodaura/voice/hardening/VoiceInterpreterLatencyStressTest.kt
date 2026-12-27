package com.bloodaura.voice.hardening

import com.bloodaura.neutts.NeuTtsSynthesisRequest
import com.bloodaura.voice.interpreter.BilingualInterpreterEngine
import com.bloodaura.voice.interpreter.InterpreterConfig
import com.bloodaura.voice.interpreter.InterpreterHudCard
import com.bloodaura.voice.interpreter.InterpreterLanguages
import com.bloodaura.voice.interpreter.InterpreterPhrasebook
import com.bloodaura.voice.interpreter.InterpreterStatus
import com.bloodaura.voice.interpreter.InterpreterTurn
import com.bloodaura.voice.interpreter.PhrasebookEntry
import com.bloodaura.voice.interpreter.SpeakerRole
import com.bloodaura.voice.interpreter.TranslationSource
import com.bloodaura.voice.telemetry.LatencyStats
import com.bloodaura.voice.telemetry.SlaGrade
import com.bloodaura.voice.telemetry.StageBudgetStatus
import com.bloodaura.voice.telemetry.TurnLatencyBreakdown
import com.bloodaura.voice.telemetry.VoiceLatencyProfiler
import com.bloodaura.voice.telemetry.VoiceLatencySnapshot
import com.bloodaura.voice.telemetry.VoicePipelineStage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 11 stress and SLA hardening suite for the bilingual interpreter and the
 * voice-to-voice latency profiler.
 *
 * Everything is deterministic and runs entirely in-memory: injected clocks,
 * offline phrasebook hits and synthetic stage waterfalls only.
 */
class VoiceInterpreterLatencyStressTest {

    private val expectedVoices: Map<String, String> = mapOf(
        "en" to "amelia",
        "en-GB" to "oscar",
        "de" to "jonas",
        "es" to "lucia",
        "fr" to "camille",
        "it" to "giulia",
        "ja" to "haruka",
        "ko" to "minji",
        "pt" to "rafael",
        "zh" to "wei",
    )

    private val stockVoices: Set<String> = expectedVoices.values.toSet()

    // ───────────────────────── Engine stress helpers ─────────────────────────

    private fun pairWearerFor(language: String): String =
        if (language == "en" || language == "en-GB") "de" else "en"

    private fun assertStockVoice(expectedLanguage: String, actualVoiceId: String, context: String) {
        val expectedVoice = expectedVoices.getValue(expectedLanguage)
        assertEquals("$context voice mismatch for $expectedLanguage", expectedVoice, actualVoiceId)
        assertTrue("$context voice '$actualVoiceId' is not a stock NeuTTS Mini 1 voice", actualVoiceId in stockVoices)
    }

    private fun assertSuccessfulPhrasebookTurn(
        turn: InterpreterTurn,
        entry: PhrasebookEntry,
        expectedSource: String,
        expectedTarget: String,
        expectedSpeaker: SpeakerRole,
        context: String,
    ) {
        assertTrue("$context expected success: ${turn.error}", turn.success)
        assertEquals("$context source language", expectedSource, turn.sourceLanguage)
        assertEquals("$context target language", expectedTarget, turn.targetLanguage)
        assertEquals("$context speaker", expectedSpeaker, turn.speaker)
        assertEquals("$context speaker badge", expectedSpeaker.badge, turn.speakerBadge)
        assertEquals(
            "$context direction arrow",
            InterpreterLanguages.directionArrow(expectedSource, expectedTarget),
            turn.directionArrow,
        )
        assertEquals(
            "$context translation",
            entry.textFor(InterpreterLanguages.baseLanguage(expectedTarget)),
            turn.translatedText,
        )
        assertEquals("$context provider", "offline-phrasebook", turn.provider)
        assertEquals("$context translation source", TranslationSource.PHRASEBOOK, turn.translationSource)
        assertTrue("$context must be offline", turn.offline)
        assertTrue("$context must be spoken", turn.spoken)
        assertTrue("$context confidence", turn.confidence >= 0.9f)
        assertNull("$context unexpected error", turn.error)
        assertStockVoice(expectedTarget, turn.voiceId, context)

        val targetBase = InterpreterLanguages.baseLanguage(expectedTarget)
        if (InterpreterLanguages.requiresRomanization(expectedTarget)) {
            assertNotNull("$context missing target romanization", turn.romanization)
            assertEquals(
                "$context target romanization",
                entry.romanizationFor(targetBase),
                turn.romanization,
            )
        } else {
            assertNull("$context unexpected target romanization", turn.romanization)
        }

        val sourceBase = InterpreterLanguages.baseLanguage(expectedSource)
        if (InterpreterLanguages.requiresRomanization(expectedSource)) {
            assertNotNull("$context missing source romanization", turn.sourceRomanization)
            assertEquals(
                "$context source romanization",
                entry.romanizationFor(sourceBase),
                turn.sourceRomanization,
            )
        } else {
            assertNull("$context unexpected source romanization", turn.sourceRomanization)
        }
    }

    // ───────────────────────── Bilingual interpreter stress ──────────────────

    @Test
    fun allNineLanguagesPlusEnglishGbRunBidirectionalPhrasebookSessions() {
        val entries = InterpreterPhrasebook.entries
        assertTrue("Phrasebook unexpectedly small", entries.size >= 20)

        var now = 1_000L
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val cards = ArrayList<InterpreterHudCard>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(maxTranscriptEntries = 200),
            clock = { now },
            onHudCard = { cards.add(it) },
            onVoiceRequest = { requests.add(it) },
        )

        var totalTurns = 0
        val activeVoices = HashSet<String>()

        InterpreterLanguages.supportedLanguages.forEachIndexed { langIndex, language ->
            val wearer = pairWearerFor(language)
            engine.setLanguages(wearer, language)
            assertEquals(wearer, engine.state.value.wearerLanguage)
            assertEquals(language, engine.state.value.interlocutorLanguage)

            val wearerBase = InterpreterLanguages.baseLanguage(wearer)
            val languageBase = InterpreterLanguages.baseLanguage(language)

            repeat(20) { iteration ->
                val entry = entries[(iteration + langIndex) % entries.size]

                // Wearer speaks -> interlocutor's language.
                val wearerText = entry.textFor(wearerBase)!!
                now += 250L
                val wearerRaw = engine.handleWearerUtterance(wearerText)
                assertNotNull(
                    "Wearer turn missing for $wearer -> $language entry=${entry.id}",
                    wearerRaw,
                )
                val wearerTurn = wearerRaw!!
                assertSuccessfulPhrasebookTurn(
                    turn = wearerTurn,
                    entry = entry,
                    expectedSource = wearer,
                    expectedTarget = language,
                    expectedSpeaker = SpeakerRole.WEARER,
                    context = "$wearer -> $language ${entry.id}",
                )
                assertEquals(totalTurns + 1, requests.size)
                val wearerRequest = requests.last()
                assertEquals(language, wearerRequest.language)
                assertEquals(entry.textFor(languageBase), wearerRequest.text)
                assertStockVoice(language, wearerRequest.voiceId!!, "wearer request $wearer -> $language")
                assertEquals(wearerTurn.voiceId, wearerRequest.voiceId)
                assertEquals("card-${totalTurns + 1}", cards.last().id)
                assertEquals(wearerTurn.voiceId, cards.last().voiceId)
                activeVoices += wearerTurn.voiceId
                totalTurns += 1

                // Interlocutor replies -> wearer's language.
                val interlocutorText = entry.textFor(languageBase)!!
                now += 250L
                val interlocutorRaw = engine.handleInterlocutorUtterance(interlocutorText)
                assertNotNull(
                    "Interlocutor turn missing for $language -> $wearer entry=${entry.id}",
                    interlocutorRaw,
                )
                val interlocutorTurn = interlocutorRaw!!
                assertSuccessfulPhrasebookTurn(
                    turn = interlocutorTurn,
                    entry = entry,
                    expectedSource = language,
                    expectedTarget = wearer,
                    expectedSpeaker = SpeakerRole.INTERLOCUTOR,
                    context = "$language -> $wearer ${entry.id}",
                )
                val interlocutorRequest = requests.last()
                assertEquals(wearer, interlocutorRequest.language)
                assertEquals(entry.textFor(wearerBase), interlocutorRequest.text)
                assertStockVoice(wearer, interlocutorRequest.voiceId!!, "interlocutor request $language -> $wearer")
                assertEquals(interlocutorTurn.voiceId, interlocutorRequest.voiceId)
                assertEquals("card-${totalTurns + 1}", cards.last().id)
                assertEquals(interlocutorTurn.voiceId, cards.last().voiceId)
                activeVoices += interlocutorTurn.voiceId
                totalTurns += 1
            }

            val state = engine.state.value
            assertEquals(InterpreterStatus.LISTENING, state.status)
            assertNull(state.lastError)
            assertEquals(
                wearer,
                state.lastTurn!!.targetLanguage,
            )
            assertEquals(SpeakerRole.INTERLOCUTOR, state.lastTurn!!.speaker)
            assertTrue("Transcript must be capped at 200", state.transcript.size <= 200)
            assertTrue(state.activeCards.size <= 3)
            assertEquals(InterpreterLanguages.directionArrow(wearer, language), state.directionArrow)
        }

        assertTrue("Expected 200+ turns, ran $totalTurns", totalTurns >= 200)
        assertEquals(400, totalTurns)
        assertEquals(400, requests.size)
        assertEquals(400, cards.size)
        assertEquals(200, engine.state.value.transcript.size)
        assertEquals("turn-400", engine.state.value.lastTurn!!.id)
        assertTrue(activeVoices.containsAll(stockVoices))
        assertTrue(engine.state.value.transcript.all { it.success })
        assertTrue(engine.state.value.transcript.all { it.translationSource == TranslationSource.PHRASEBOOK })
    }

    @Test
    fun offlinePhrasebookHitsAreDeterministicAcrossRepeatedTurnsAndFreshEngines() {
        val entry = InterpreterPhrasebook.entry("greeting_thank_you")!!

        for (language in InterpreterLanguages.supportedLanguages) {
            val wearer = pairWearerFor(language)
            val text = entry.textFor(InterpreterLanguages.baseLanguage(wearer))!!

            val engineA = BilingualInterpreterEngine(
                config = InterpreterConfig(
                    wearerLanguage = wearer,
                    interlocutorLanguage = language,
                    offlineOnly = true,
                ),
                clock = { 42_000L },
            )
            val engineB = BilingualInterpreterEngine(
                config = InterpreterConfig(
                    wearerLanguage = wearer,
                    interlocutorLanguage = language,
                    offlineOnly = true,
                ),
                clock = { 99_000L },
            )

            val a1 = engineA.handleWearerUtterance(text)!!
            val a2 = engineA.handleWearerUtterance(text)!!
            val b1 = engineB.handleWearerUtterance(text)!!

            assertEquals("$wearer -> $language translation", a1.translatedText, a2.translatedText)
            assertEquals("$wearer -> $language translation across engines", a1.translatedText, b1.translatedText)
            assertEquals(a1.voiceId, a2.voiceId)
            assertEquals(a1.voiceId, b1.voiceId)
            assertEquals(a1.sourceLanguage, b1.sourceLanguage)
            assertEquals(a1.targetLanguage, b1.targetLanguage)
            assertEquals(a1.directionArrow, b1.directionArrow)
            assertEquals(a1.translationSource, b1.translationSource)
            assertEquals(TranslationSource.PHRASEBOOK, a1.translationSource)
            assertEquals(a1.confidence, b1.confidence, 0.0001f)
            assertStockVoice(language, a1.voiceId, "$wearer -> $language")
        }
    }

    @Test
    fun engineNeverCrashesOnEmptyMixedScriptEmojiOrOverlongInputs() {
        var now = 10_000L
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "ja"),
            clock = { now },
            onVoiceRequest = { requests.add(it) },
        )

        assertNull(engine.handleUtterance(""))
        assertNull(engine.handleUtterance("   \t\n  "))
        assertNull(engine.handleWearerUtterance(""))
        assertNull(engine.handleInterlocutorUtterance("   "))
        assertEquals(0, engine.state.value.transcript.size)
        assertTrue(requests.isEmpty())

        val weirdInputs = listOf(
            "\uD83D\uDE00\uD83C\uDF89\uD83D\uDE80",
            "!!! ??? ...",
            "12345 67890",
            "Hello \u3053\u3093\u306b\u3061\u306f \uC548\uB155\uD558\uC138\uC694 \u4F60\u597D \uD83D\uDE00",
            "Wi-Fi \u5BC6\u7801\u662F\u4EC0\u4E48\uFF1F\uD83D\uDE00",
            "   \u200B  ",
            "\u041F\u0440\u0438\u0432\u0435\u0442 \u043C\u0438\u0440",
            "\u0645\u0631\u062D\u0628\u0627 \u0628\u0627\u0644\u0639\u0627\u0644\u0645",
            "a".repeat(512),
            "Hello ".repeat(200),
        )
        val supported = InterpreterLanguages.supportedLanguages.toSet()

        for ((index, input) in weirdInputs.withIndex()) {
            now += 100L
            val outcome = runCatching { engine.handleUtterance(input) }
            assertTrue(
                "Engine crashed on weird input #$index '${input.take(32)}': ${outcome.exceptionOrNull()}",
                outcome.isSuccess,
            )
            val turn = outcome.getOrNull() ?: continue
            assertTrue("Invalid source language for input #$index", turn.sourceLanguage in supported)
            assertTrue("Invalid target language for input #$index", turn.targetLanguage in supported)
            assertEquals(
                InterpreterLanguages.directionArrow(turn.sourceLanguage, turn.targetLanguage),
                turn.directionArrow,
            )
            assertTrue("Non-stock voice for input #$index", turn.voiceId in stockVoices)
            assertEquals("Invalid badge for input #$index", turn.speaker.badge, turn.speakerBadge)
            if (turn.success) {
                assertTrue(turn.translatedText.isNotBlank())
                assertTrue(turn.confidence in 0f..1f)
            } else {
                assertEquals("", turn.translatedText)
                assertEquals(TranslationSource.NONE, turn.translationSource)
                assertEquals(0f, turn.confidence, 0.0001f)
                assertTrue(turn.error != null)
            }
        }

        // Mixed-script and emoji noise must not poison subsequent routing.
        now += 100L
        val recovery = requireNotNull(engine.handleUtterance("Hello"))
        assertTrue(recovery.success)
        assertEquals("en", recovery.sourceLanguage)
        assertEquals("ja", recovery.targetLanguage)
        assertEquals("\u3053\u3093\u306B\u3061\u306F", recovery.translatedText)
        assertEquals("haruka", recovery.voiceId)
        assertEquals(TranslationSource.PHRASEBOOK, recovery.translationSource)
        assertEquals(InterpreterStatus.LISTENING, engine.state.value.status)
        assertNull(engine.state.value.lastError)
        assertNull(engine.handleUtterance(" \n\t "))
    }

    @Test
    fun rapidLanguagePairSwitchingUpdatesSpeakerRoutingForEveryPairCombination() {
        val languages = InterpreterLanguages.supportedLanguages
        val hello = InterpreterPhrasebook.entry("greeting_hello")!!
        val thanks = InterpreterPhrasebook.entry("greeting_thank_you")!!

        var now = 100_000L
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(maxTranscriptEntries = 200),
            clock = { now },
            onVoiceRequest = { requests.add(it) },
        )

        var pairCount = 0
        for (wearer in languages) {
            for (interlocutor in languages) {
                if (wearer == interlocutor) continue
                pairCount += 1
                val entry = if (pairCount % 2 == 0) hello else thanks
                val sameBase = InterpreterLanguages.baseLanguage(wearer) ==
                    InterpreterLanguages.baseLanguage(interlocutor)

                engine.setLanguages(wearer, interlocutor)
                val configured = engine.state.value
                assertEquals(wearer, configured.wearerLanguage)
                assertEquals(interlocutor, configured.interlocutorLanguage)
                assertEquals(
                    InterpreterLanguages.directionArrow(wearer, interlocutor),
                    configured.directionArrow,
                )

                val wearerBase = InterpreterLanguages.baseLanguage(wearer)
                val interlocutorBase = InterpreterLanguages.baseLanguage(interlocutor)
                val wearerText = entry.textFor(wearerBase)!!
                val interlocutorText = entry.textFor(interlocutorBase)!!

                // Wearer turn after the switch.
                now += 50L
                val wearerTurn = requireNotNull(
                    if (sameBase) {
                        engine.handleUtterance(
                            wearerText,
                            speaker = SpeakerRole.WEARER,
                            timestampMs = now,
                            sourceLanguageHint = wearer,
                        )
                    } else {
                        engine.handleWearerUtterance(wearerText, timestampMs = now)
                    },
                ) { "Wearer turn missing for $wearer -> $interlocutor" }
                assertSuccessfulPhrasebookTurn(
                    turn = wearerTurn,
                    entry = entry,
                    expectedSource = wearer,
                    expectedTarget = interlocutor,
                    expectedSpeaker = SpeakerRole.WEARER,
                    context = "switch $wearer -> $interlocutor wearer",
                )
                val wearerRequest = requests.last()
                assertEquals(interlocutor, wearerRequest.language)
                assertStockVoice(interlocutor, wearerRequest.voiceId!!, "switch request $wearer -> $interlocutor")
                assertEquals(wearerTurn.voiceId, wearerRequest.voiceId)

                // Interlocutor reply after the switch.
                now += 50L
                val interlocutorTurn = requireNotNull(
                    if (sameBase) {
                        engine.handleUtterance(
                            interlocutorText,
                            speaker = SpeakerRole.INTERLOCUTOR,
                            timestampMs = now,
                            sourceLanguageHint = interlocutor,
                        )
                    } else {
                        engine.handleInterlocutorUtterance(interlocutorText, timestampMs = now)
                    },
                ) { "Interlocutor turn missing for $interlocutor -> $wearer" }
                assertSuccessfulPhrasebookTurn(
                    turn = interlocutorTurn,
                    entry = entry,
                    expectedSource = interlocutor,
                    expectedTarget = wearer,
                    expectedSpeaker = SpeakerRole.INTERLOCUTOR,
                    context = "switch $interlocutor -> $wearer interlocutor",
                )
                val interlocutorRequest = requests.last()
                assertEquals(wearer, interlocutorRequest.language)
                assertStockVoice(wearer, interlocutorRequest.voiceId!!, "switch request $interlocutor -> $wearer")
                assertEquals(interlocutorTurn.voiceId, interlocutorRequest.voiceId)

                // Swapping languages must reverse the routing table and voice selection.
                engine.swapLanguages()
                val swapped = engine.state.value
                assertEquals(interlocutor, swapped.wearerLanguage)
                assertEquals(wearer, swapped.interlocutorLanguage)
                assertEquals(
                    InterpreterLanguages.directionArrow(interlocutor, wearer),
                    swapped.directionArrow,
                )

                now += 50L
                val swappedText = entry.textFor(interlocutorBase)!!
                val swappedTurn = requireNotNull(
                    if (sameBase) {
                        engine.handleUtterance(
                            swappedText,
                            speaker = SpeakerRole.WEARER,
                            timestampMs = now,
                            sourceLanguageHint = interlocutor,
                        )
                    } else {
                        engine.handleWearerUtterance(swappedText, timestampMs = now)
                    },
                ) { "Swapped wearer turn missing for $interlocutor -> $wearer" }
                assertSuccessfulPhrasebookTurn(
                    turn = swappedTurn,
                    entry = entry,
                    expectedSource = interlocutor,
                    expectedTarget = wearer,
                    expectedSpeaker = SpeakerRole.WEARER,
                    context = "swapped $interlocutor -> $wearer",
                )
                val swappedRequest = requests.last()
                assertEquals(wearer, swappedRequest.language)
                assertStockVoice(wearer, swappedRequest.voiceId!!, "swapped request $interlocutor -> $wearer")
                assertEquals(swappedTurn.voiceId, swappedRequest.voiceId)

                // Routing stability: languages remain swapped and transcript stays bounded.
                val finalState = engine.state.value
                assertEquals(interlocutor, finalState.wearerLanguage)
                assertEquals(wearer, finalState.interlocutorLanguage)
                assertEquals(swappedTurn, finalState.lastTurn)
                assertTrue(finalState.transcript.size <= 200)
                assertEquals(InterpreterStatus.LISTENING, finalState.status)
                assertNull(finalState.lastError)
            }
        }

        assertEquals(90, pairCount)
        assertTrue(requests.size >= 270)
        assertTrue(engine.state.value.transcript.all { it.success })
        assertTrue(engine.state.value.transcript.all { it.translationSource == TranslationSource.PHRASEBOOK })
    }

    // ───────────────────────── Latency profiler stress ───────────────────────

    private val onlineNormalStages: Map<VoicePipelineStage, Double> = mapOf(
        VoicePipelineStage.WAKE_DETECT to 14.0,
        VoicePipelineStage.STT_ENDPOINT_TO_FINAL to 70.0,
        VoicePipelineStage.OPENAI_TTFT to 395.0,
        VoicePipelineStage.FIRST_SENTENCE_CHUNK to 145.0,
        VoicePipelineStage.NEUTTS_TTFA to 47.0,
        VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 8.0,
        VoicePipelineStage.TOOL_EXECUTION to 8.0,
        VoicePipelineStage.BARGE_IN_STOP to 4.0,
    )

    private val phraseCacheFastStages: Map<VoicePipelineStage, Double> = mapOf(
        VoicePipelineStage.WAKE_DETECT to 3.0,
        VoicePipelineStage.STT_ENDPOINT_TO_FINAL to 20.0,
        VoicePipelineStage.OPENAI_TTFT to 38.0,
        VoicePipelineStage.FIRST_SENTENCE_CHUNK to 43.6,
        VoicePipelineStage.NEUTTS_TTFA to 0.4,
        VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 0.4,
        VoicePipelineStage.TOOL_EXECUTION to 0.5,
        VoicePipelineStage.BARGE_IN_STOP to 0.2,
    )

    private val offlineAirplaneStages: Map<VoicePipelineStage, Double> = mapOf(
        VoicePipelineStage.WAKE_DETECT to 5.0,
        VoicePipelineStage.STT_ENDPOINT_TO_FINAL to 30.0,
        VoicePipelineStage.OPENAI_TTFT to 0.0,
        VoicePipelineStage.FIRST_SENTENCE_CHUNK to 70.0,
        VoicePipelineStage.NEUTTS_TTFA to 47.5,
        VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 11.5,
        VoicePipelineStage.TOOL_EXECUTION to 4.0,
        VoicePipelineStage.BARGE_IN_STOP to 2.0,
    )

    @Test
    fun thousandTurnMixedRegimeStressVerifiesWindowPercentilesGradesAndJson() {
        var now = 1_000L
        val profiler = VoiceLatencyProfiler(clockMs = { now }, windowSize = 100)
        val gradeCounts = mutableMapOf<SlaGrade, Int>()

        for (index in 0 until 1_000) {
            now += 250L
            val slot = index % 10
            val turnId = "voice-${index + 1}"
            val turn: TurnLatencyBreakdown

            when {
                slot < 6 -> {
                    turn = profiler.recordTurn(
                        stageMs = onlineNormalStages,
                        cacheHit = false,
                        offlineNlu = false,
                        turnId = turnId,
                    )
                    assertEquals("$turnId ttfa", 595.0, turn.voiceToVoiceTtfaMs!!, 1e-9)
                    assertEquals("$turnId grade", SlaGrade.WARN, turn.grade)
                    assertTrue("$turnId within SLAs", turn.withinSla)
                    assertTrue("$turnId failed stages", turn.failedStages.isEmpty())
                    assertEquals(
                        "$turnId bottleneck",
                        VoicePipelineStage.OPENAI_TTFT,
                        turn.bottleneckStage,
                    )
                    assertFalse(turn.cacheHit)
                    assertFalse(turn.offlineNlu)
                }

                slot < 8 -> {
                    turn = profiler.recordTurn(
                        stageMs = phraseCacheFastStages,
                        cacheHit = true,
                        offlineNlu = false,
                        turnId = turnId,
                    )
                    assertEquals("$turnId ttfa", 82.4, turn.voiceToVoiceTtfaMs!!, 1e-9)
                    assertEquals("$turnId TTS ttfa", 0.4, turn.ms(VoicePipelineStage.NEUTTS_TTFA)!!, 1e-9)
                    assertEquals("$turnId grade", SlaGrade.PASS, turn.grade)
                    assertTrue("$turnId within SLAs", turn.withinSla)
                    assertTrue("$turnId failed stages", turn.failedStages.isEmpty())
                    assertEquals(
                        "$turnId bottleneck",
                        VoicePipelineStage.FIRST_SENTENCE_CHUNK,
                        turn.bottleneckStage,
                    )
                    assertTrue(turn.cacheHit)
                    assertFalse(turn.offlineNlu)
                    assertFalse("82.4 ms total is not sub-millisecond", turn.isSubMillisecondCacheHit)
                }

                else -> {
                    turn = profiler.recordTurn(
                        stageMs = offlineAirplaneStages,
                        cacheHit = false,
                        offlineNlu = true,
                        turnId = turnId,
                    )
                    assertEquals("$turnId ttfa", 129.0, turn.voiceToVoiceTtfaMs!!, 1e-9)
                    assertEquals("$turnId grade", SlaGrade.PASS, turn.grade)
                    assertTrue("$turnId within SLAs", turn.withinSla)
                    assertTrue("$turnId failed stages", turn.failedStages.isEmpty())
                    assertEquals(
                        "$turnId bottleneck",
                        VoicePipelineStage.NEUTTS_TTFA,
                        turn.bottleneckStage,
                    )
                    assertFalse(turn.cacheHit)
                    assertTrue(turn.offlineNlu)
                }
            }

            gradeCounts[turn.grade] = (gradeCounts[turn.grade] ?: 0) + 1
        }

        assertEquals(600, gradeCounts[SlaGrade.WARN] ?: 0)
        assertEquals(400, gradeCounts[SlaGrade.PASS] ?: 0)
        assertEquals(0, gradeCounts[SlaGrade.FAIL] ?: 0)

        val snapshot = profiler.snapshot.value
        assertEquals(100, snapshot.windowLimit)
        assertEquals(100, snapshot.windowTurnCount)
        assertEquals(1000L, snapshot.totalTurnsRecorded)
        assertEquals(100, snapshot.recentTurns.size)
        assertEquals("voice-901", snapshot.recentTurns.first().turnId)
        assertEquals("voice-1000", snapshot.recentTurns.last().turnId)
        assertEquals(snapshot.recentTurns.last(), snapshot.lastTurn)
        assertEquals(SlaGrade.PASS, snapshot.latestGrade)
        assertEquals(SlaGrade.PASS, snapshot.grade)
        assertEquals(251_000L, snapshot.generatedAtMs)
        assertEquals(0.2, snapshot.cacheHitRate, 1e-9)
        assertEquals(0.2, snapshot.offlineNluRate, 1e-9)
        assertFalse(snapshot.hasRegression)
        assertFalse(snapshot.regressionDetected)
        assertTrue(snapshot.regressions.isEmpty())
        assertNull(snapshot.overallRegression)
        assertEquals(VoicePipelineStage.OPENAI_TTFT, snapshot.worstStageByP95)
        assertEquals(129.0, snapshot.latestVoiceToVoiceTtfaMs!!, 1e-9)
        assertEquals(595.0, snapshot.p95VoiceToVoiceMs!!, 1e-9)

        assertEquals(VoicePipelineStage.entries.toSet(), snapshot.stageStats.keys)
        snapshot.stageStats.forEach { (stage, stats) ->
            assertEquals("${stage.name} samples", 100, stats.sampleCount)
            assertEquals(stage.targetMs, stats.targetMs, 0.0)
            assertTrue("${stage.name} p50 <= p95", stats.p50Ms <= stats.p95Ms + 1e-9)
            assertTrue("${stage.name} p95 <= p99", stats.p95Ms <= stats.p99Ms + 1e-9)
            assertTrue("${stage.name} min <= mean", stats.minMs <= stats.meanMs + 1e-9)
            assertTrue("${stage.name} mean <= max", stats.meanMs <= stats.maxMs + 1e-9)
            assertTrue("${stage.name} p50 in range", stats.p50Ms >= stats.minMs - 1e-9 && stats.p50Ms <= stats.maxMs + 1e-9)
            assertEquals(stats, snapshot.statsFor(stage))
        }

        val openAi = snapshot.stageStats.getValue(VoicePipelineStage.OPENAI_TTFT)
        assertEquals(0.0, openAi.minMs, 1e-9)
        assertEquals(43.6, snapshot.stageStats.getValue(VoicePipelineStage.FIRST_SENTENCE_CHUNK).minMs, 1e-9)
        assertEquals(395.0, openAi.p50Ms, 1e-9)
        assertEquals(395.0, openAi.p95Ms, 1e-9)
        assertEquals(395.0, openAi.p99Ms, 1e-9)
        assertEquals(244.6, openAi.meanMs, 1e-9)
        assertEquals(SlaGrade.WARN, openAi.budgetStatus)
        assertFalse(openAi.regressionDetected)

        val chunk = snapshot.stageStats.getValue(VoicePipelineStage.FIRST_SENTENCE_CHUNK)
        assertEquals(145.0, chunk.p50Ms, 1e-9)
        assertEquals(145.0, chunk.p95Ms, 1e-9)
        assertEquals(SlaGrade.WARN, chunk.budgetStatus)

        val neuTts = snapshot.stageStats.getValue(VoicePipelineStage.NEUTTS_TTFA)
        assertEquals(47.0, neuTts.p50Ms, 1e-9)
        assertEquals(47.5, neuTts.p95Ms, 1e-9)
        assertEquals(47.5, neuTts.p99Ms, 1e-9)
        assertEquals(SlaGrade.PASS, neuTts.budgetStatus)

        val audio = snapshot.stageStats.getValue(VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY)
        assertEquals(8.0, audio.p50Ms, 1e-9)
        assertEquals(11.5, audio.p95Ms, 1e-9)
        assertEquals(SlaGrade.PASS, audio.budgetStatus)

        val overall = requireNotNull(snapshot.overallStats)
        assertEquals(100, overall.sampleCount)
        assertEquals(705.0, overall.targetMs, 0.0)
        assertEquals(82.4, overall.minMs, 1e-9)
        assertEquals(595.0, overall.maxMs, 1e-9)
        assertEquals(595.0, overall.p50Ms, 1e-9)
        assertEquals(595.0, overall.p95Ms, 1e-9)
        assertEquals(595.0, overall.p99Ms, 1e-9)
        assertEquals(399.28, overall.meanMs, 1e-9)
        assertEquals(SlaGrade.WARN, overall.budgetStatus)
        assertTrue(overall.meetsSlaAtP95)
        assertFalse(overall.regressionDetected)
        assertTrue(overall.p50Ms <= overall.p95Ms + 1e-9)
        assertTrue(overall.p95Ms <= overall.p99Ms + 1e-9)

        assertEquals(60, snapshot.bottleneckCounts[VoicePipelineStage.OPENAI_TTFT])
        assertEquals(20, snapshot.bottleneckCounts[VoicePipelineStage.FIRST_SENTENCE_CHUNK])
        assertEquals(20, snapshot.bottleneckCounts[VoicePipelineStage.NEUTTS_TTFA])
        assertEquals(100, snapshot.bottleneckCounts.values.sum())

        // JSON telemetry export is parseable and structurally valid.
        val root = Json.parseToJsonElement(profiler.exportJson()).jsonObject
        assertEquals(1, root["schemaVersion"]!!.jsonPrimitive.int)
        assertEquals(251_000L, root["generatedAtMs"]!!.jsonPrimitive.double.toLong())
        assertEquals("PASS", root["grade"]!!.jsonPrimitive.content)
        assertFalse(root["regressionDetected"]!!.jsonPrimitive.boolean)
        assertEquals(0.2, root["cacheHitRate"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(0.2, root["offlineNluRate"]!!.jsonPrimitive.double, 1e-9)

        val window = root["window"]!!.jsonObject
        assertEquals(100, window["limit"]!!.jsonPrimitive.int)
        assertEquals(100, window["size"]!!.jsonPrimitive.int)
        assertEquals(1000, window["totalTurnsRecorded"]!!.jsonPrimitive.int)

        val latest = root["latestTurn"]!!.jsonObject
        assertEquals("voice-1000", latest["turnId"]!!.jsonPrimitive.content)
        assertEquals("PASS", latest["grade"]!!.jsonPrimitive.content)
        assertEquals(129.0, latest["voiceToVoiceTtfaMs"]!!.jsonPrimitive.double, 1e-9)
        assertFalse(latest["cacheHit"]!!.jsonPrimitive.boolean)
        assertTrue(latest["offlineNlu"]!!.jsonPrimitive.boolean)
        assertEquals("NEUTTS_TTFA", latest["bottleneckStage"]!!.jsonPrimitive.content)
        assertEquals(251_000L, latest["recordedAtMs"]!!.jsonPrimitive.double.toLong())
        val latestStages = latest["stages"]!!.jsonObject
        assertEquals(8, latestStages.size)
        val latestNeuTts = latestStages["NEUTTS_TTFA"]!!.jsonObject
        assertEquals(47.5, latestNeuTts["ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(60.0, latestNeuTts["targetMs"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("PASS", latestNeuTts["status"]!!.jsonPrimitive.content)
        val latestOpenAi = latestStages["OPENAI_TTFT"]!!.jsonObject
        assertEquals(0.0, latestOpenAi["ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("PASS", latestOpenAi["status"]!!.jsonPrimitive.content)

        val rolling = root["rolling"]!!.jsonObject
        assertEquals(705.0, rolling["overallTargetMs"]!!.jsonPrimitive.double, 1e-9)
        val rollingOverall = rolling["overall"]!!.jsonObject
        assertEquals(100, rollingOverall["sampleCount"]!!.jsonPrimitive.int)
        assertEquals(595.0, rollingOverall["p50Ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(595.0, rollingOverall["p95Ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(595.0, rollingOverall["p99Ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("WARN", rollingOverall["p95BudgetStatus"]!!.jsonPrimitive.content)
        assertFalse(rollingOverall["regressionDetected"]!!.jsonPrimitive.boolean)
        val rollingStages = rolling["stages"]!!.jsonObject
        assertEquals(8, rollingStages.size)
        val rollingNeuTts = rollingStages["NEUTTS_TTFA"]!!.jsonObject
        assertEquals(47.0, rollingNeuTts["p50Ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(47.5, rollingNeuTts["p95Ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("PASS", rollingNeuTts["p95BudgetStatus"]!!.jsonPrimitive.content)
        val rollingOpenAi = rollingStages["OPENAI_TTFT"]!!.jsonObject
        assertEquals(395.0, rollingOpenAi["p95Ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("WARN", rollingOpenAi["p95BudgetStatus"]!!.jsonPrimitive.content)

        assertEquals(0, root["regressions"]!!.jsonArray.size)
        val bottleneckJson = root["bottleneckCounts"]!!.jsonObject
        assertEquals(60, bottleneckJson["OPENAI_TTFT"]!!.jsonPrimitive.int)
        assertEquals(20, bottleneckJson["FIRST_SENTENCE_CHUNK"]!!.jsonPrimitive.int)
        assertEquals(20, bottleneckJson["NEUTTS_TTFA"]!!.jsonPrimitive.int)
        val recentJson = root["recentTurns"]!!.jsonArray
        assertEquals(100, recentJson.size)
        assertEquals("voice-1000", recentJson.last().jsonObject["turnId"]!!.jsonPrimitive.content)

        // A genuinely sub-millisecond cached phrase hit is recognized.
        val subMsTurn = VoiceLatencyProfiler(clockMs = { 5L }).recordTurn(
            stageMs = mapOf(
                VoicePipelineStage.NEUTTS_TTFA to 0.4,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 0.4,
            ),
            cacheHit = true,
            offlineNlu = true,
            turnId = "cache-sub-ms",
        )
        assertEquals(0.8, subMsTurn.voiceToVoiceTtfaMs!!, 1e-9)
        assertTrue(subMsTurn.isSubMillisecondCacheHit)
        assertEquals(SlaGrade.PASS, subMsTurn.grade)
    }

    @Test
    fun oneStageSpikePastBudgetIsIdentifiedAsExactBottleneckForEveryStage() {
        for (spikeStage in VoicePipelineStage.entries) {
            val stages = VoicePipelineStage.entries
                .associateWith { stage -> stage.targetMs * 0.5 }
                .toMutableMap()
            stages[spikeStage] = spikeStage.targetMs * 1.5

            val profiler = VoiceLatencyProfiler(clockMs = { 7L })
            val turn = profiler.recordTurn(stages, turnId = "spike-${spikeStage.name}")

            assertEquals("${spikeStage.name} grade", SlaGrade.FAIL, turn.grade)
            assertFalse("${spikeStage.name} withinSla", turn.withinSla)
            assertEquals(
                "${spikeStage.name} failed stages",
                listOf(spikeStage),
                turn.failedStages,
            )
            assertTrue("${spikeStage.name} warning stages", turn.warningStages.isEmpty())
            assertEquals(
                "${spikeStage.name} bottleneck",
                spikeStage,
                turn.bottleneckStage,
            )
            assertEquals(
                "${spikeStage.name} status",
                StageBudgetStatus.FAIL,
                turn.stageStatus(spikeStage),
            )
            assertEquals(
                "${spikeStage.name} utilization",
                1.5,
                turn.utilization(spikeStage)!!,
                1e-9,
            )
            assertTrue("${spikeStage.name} bottleneck share", turn.bottleneckShare!! > 0.0)
            VoicePipelineStage.entries
                .filter { it != spikeStage }
                .forEach { other ->
                    assertEquals(
                        "${spikeStage.name} / ${other.name} status",
                        StageBudgetStatus.PASS,
                        turn.stageStatus(other),
                    )
                }

            val snapshot = profiler.snapshot.value
            assertEquals(turn, snapshot.lastTurn)
            assertEquals(spikeStage, snapshot.lastTurn!!.bottleneckStage)
            assertEquals(1, snapshot.bottleneckCounts[spikeStage])
            assertEquals(1, snapshot.bottleneckCounts.values.sum())
            assertEquals(SlaGrade.FAIL, snapshot.latestGrade)
        }
    }

    @Test
    fun slaGradingThresholdsAreExactForPassWarnAndFail() {
        val warnAt80 = TurnLatencyBreakdown.create(
            "warn-80",
            mapOf(VoicePipelineStage.WAKE_DETECT to 24.0),
        )
        assertEquals(SlaGrade.WARN, warnAt80.grade)
        assertTrue(warnAt80.withinSla)
        assertEquals(
            StageBudgetStatus.WARN,
            warnAt80.stageStatus(VoicePipelineStage.WAKE_DETECT),
        )
        assertEquals(listOf(VoicePipelineStage.WAKE_DETECT), warnAt80.warningStages)
        assertTrue(warnAt80.failedStages.isEmpty())

        val below80 = TurnLatencyBreakdown.create(
            "below-80",
            mapOf(VoicePipelineStage.WAKE_DETECT to 23.999),
        )
        assertEquals(SlaGrade.PASS, below80.grade)
        assertTrue(below80.withinSla)
        assertEquals(
            StageBudgetStatus.PASS,
            below80.stageStatus(VoicePipelineStage.WAKE_DETECT),
        )
        assertTrue(below80.warningStages.isEmpty())
        assertTrue(below80.failedStages.isEmpty())

        val exactlyAtBudget = TurnLatencyBreakdown.create(
            "exact-budget",
            mapOf(VoicePipelineStage.BARGE_IN_STOP to 10.0),
        )
        assertEquals(SlaGrade.WARN, exactlyAtBudget.grade)
        assertTrue(exactlyAtBudget.withinSla)
        assertEquals(
            StageBudgetStatus.WARN,
            exactlyAtBudget.stageStatus(VoicePipelineStage.BARGE_IN_STOP),
        )
        assertTrue("Exactly at budget is WARN, not FAIL", exactlyAtBudget.failedStages.isEmpty())
        assertEquals(
            listOf(VoicePipelineStage.BARGE_IN_STOP),
            exactlyAtBudget.warningStages,
        )

        val justOverBudget = TurnLatencyBreakdown.create(
            "over-budget",
            mapOf(VoicePipelineStage.BARGE_IN_STOP to 10.001),
        )
        assertEquals(SlaGrade.FAIL, justOverBudget.grade)
        assertFalse(justOverBudget.withinSla)
        assertEquals(
            StageBudgetStatus.FAIL,
            justOverBudget.stageStatus(VoicePipelineStage.BARGE_IN_STOP),
        )
        assertEquals(
            listOf(VoicePipelineStage.BARGE_IN_STOP),
            justOverBudget.failedStages,
        )
        assertTrue(justOverBudget.warningStages.isEmpty())

        // Worst-stage rule dominates: a single FAIL makes the whole turn FAIL.
        val mixed = TurnLatencyBreakdown.create(
            "mixed",
            mapOf(
                VoicePipelineStage.WAKE_DETECT to 24.0, // WARN
                VoicePipelineStage.OPENAI_TTFT to 450.1, // FAIL
                VoicePipelineStage.NEUTTS_TTFA to 10.0, // PASS
            ),
        )
        assertEquals(SlaGrade.FAIL, mixed.grade)
        assertEquals(listOf(VoicePipelineStage.WAKE_DETECT), mixed.warningStages)
        assertEquals(listOf(VoicePipelineStage.OPENAI_TTFT), mixed.failedStages)
        assertEquals(VoicePipelineStage.OPENAI_TTFT, mixed.bottleneckStage)
    }

    @Test
    fun activeTurnLifecycleSpikeTriggersRegressionAlertAndJsonReport() {
        var now = 1_000L
        val profiler = VoiceLatencyProfiler(clockMs = { now })
        val id = profiler.startTurn(turnId = "spike-turn", cacheHit = false, offlineNlu = false)
        profiler.recordStage(id, VoicePipelineStage.WAKE_DETECT, 12.0)
        profiler.recordStage(id, VoicePipelineStage.STT_ENDPOINT_TO_FINAL, 60.0)
        profiler.recordStage(id, VoicePipelineStage.OPENAI_TTFT, 600.0)
        profiler.recordStage(id, VoicePipelineStage.FIRST_SENTENCE_CHUNK, 90.0)
        profiler.recordStage(id, VoicePipelineStage.NEUTTS_TTFA, 47.0)
        profiler.recordStage(id, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY, 8.0)
        profiler.recordStage(id, VoicePipelineStage.TOOL_EXECUTION, 6.0)
        profiler.recordStage(id, VoicePipelineStage.BARGE_IN_STOP, 3.0)
        now += 100L
        val turn = requireNotNull(profiler.finishTurn(id))

        assertEquals("spike-turn", turn.turnId)
        assertEquals(SlaGrade.FAIL, turn.grade)
        assertEquals(listOf(VoicePipelineStage.OPENAI_TTFT), turn.failedStages)
        assertEquals(VoicePipelineStage.OPENAI_TTFT, turn.bottleneckStage)
        assertEquals(745.0, turn.voiceToVoiceTtfaMs!!, 1e-9)
        assertEquals(1_100L, turn.recordedAtMs)

        val snapshot = profiler.snapshot.value
        assertEquals(turn, snapshot.lastTurn)
        assertEquals(SlaGrade.FAIL, snapshot.latestGrade)
        assertEquals(1, snapshot.windowTurnCount)
        assertTrue(snapshot.hasRegression)
        assertEquals(listOf(VoicePipelineStage.OPENAI_TTFT), snapshot.regressedStages)
        assertNull(snapshot.overallRegression)
        val alert = snapshot.regressions.single()
        assertEquals(VoicePipelineStage.OPENAI_TTFT, alert.stage)
        assertEquals(600.0, alert.p95Ms, 1e-9)
        assertEquals(450.0, alert.targetMs, 1e-9)
        assertEquals(562.5, alert.allowedMaxMs, 1e-9)
        assertEquals(150.0, alert.excessMs, 1e-9)
        assertEquals(((600.0 / 450.0) - 1.0) * 100.0, alert.excessPercent, 1e-9)
        assertEquals("OPENAI_TTFT", alert.label)

        val root = Json.parseToJsonElement(profiler.exportJson()).jsonObject
        assertEquals("FAIL", root["grade"]!!.jsonPrimitive.content)
        assertTrue(root["regressionDetected"]!!.jsonPrimitive.boolean)
        val regressions = root["regressions"]!!.jsonArray
        assertEquals(1, regressions.size)
        val alertJson = regressions.single().jsonObject
        assertEquals("OPENAI_TTFT", alertJson["stage"]!!.jsonPrimitive.content)
        assertFalse(alertJson["isOverall"]!!.jsonPrimitive.boolean)
        assertEquals(600.0, alertJson["p95Ms"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(562.5, alertJson["allowedMaxMs"]!!.jsonPrimitive.double, 1e-9)
        val latest = root["latestTurn"]!!.jsonObject
        assertEquals("FAIL", latest["grade"]!!.jsonPrimitive.content)
        assertEquals("OPENAI_TTFT", latest["bottleneckStage"]!!.jsonPrimitive.content)
        assertEquals(
            "FAIL",
            latest["stages"]!!.jsonObject["OPENAI_TTFT"]!!.jsonObject["status"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun customRollingWindowBoundsAndPercentileMonotonicityOverManyTurns() {
        var now = 0L
        val profiler = VoiceLatencyProfiler(clockMs = { now }, windowSize = 7)
        val openAiValues = doubleArrayOf(11.0, 23.5, 44.25, 58.0, 72.75, 96.0, 130.0)

        for (index in 0 until 100) {
            now += 500L
            val stages = mapOf(
                VoicePipelineStage.WAKE_DETECT to 5.0 + (index % 3),
                VoicePipelineStage.STT_ENDPOINT_TO_FINAL to 40.0 + (index % 7),
                VoicePipelineStage.OPENAI_TTFT to openAiValues[index % openAiValues.size] + (index % 5) * 0.1,
                VoicePipelineStage.FIRST_SENTENCE_CHUNK to 80.0 + (index % 4),
                VoicePipelineStage.NEUTTS_TTFA to 30.0 + (index % 10) * 0.5,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 4.0 + (index % 6) * 0.25,
                VoicePipelineStage.TOOL_EXECUTION to 8.0 + (index % 5) * 0.5,
                VoicePipelineStage.BARGE_IN_STOP to 3.0 + (index % 3) * 0.25,
            )
            val turn = profiler.recordTurn(
                stageMs = stages,
                cacheHit = index % 5 == 0,
                offlineNlu = index % 4 == 0,
                turnId = "w-$index",
            )
            assertEquals(now, turn.recordedAtMs)

            val snapshot = profiler.snapshot.value
            assertEquals(minOf(index + 1, 7), snapshot.windowTurnCount)
            assertEquals(7, snapshot.windowLimit)
            assertTrue(snapshot.recentTurns.size <= 7)
            assertEquals((index + 1).toLong(), snapshot.totalTurnsRecorded)
            assertEquals("w-$index", snapshot.lastTurn!!.turnId)
            assertEquals(snapshot.recentTurns.last(), snapshot.lastTurn)
            assertTrue(snapshot.recentTurns.all { it.voiceToVoiceTtfaMs != null })
            if (index >= 6) {
                assertEquals(
                    listOf(
                        "w-${index - 6}",
                        "w-${index - 5}",
                        "w-${index - 4}",
                        "w-${index - 3}",
                        "w-${index - 2}",
                        "w-${index - 1}",
                        "w-$index",
                    ),
                    snapshot.recentTurns.map { it.turnId },
                )
            }
        }

        val snapshot: VoiceLatencySnapshot = profiler.currentSnapshot()
        assertEquals(7, snapshot.windowLimit)
        assertEquals(7, snapshot.windowTurnCount)
        assertEquals(100L, snapshot.totalTurnsRecorded)
        assertEquals(7, snapshot.recentTurns.size)
        assertEquals("w-93", snapshot.recentTurns.first().turnId)
        assertEquals("w-99", snapshot.recentTurns.last().turnId)
        assertEquals(50_000L, snapshot.generatedAtMs)

        fun assertMonotonic(stats: LatencyStats?, label: String) {
            val s = requireNotNull(stats) { "$label stats missing" }
            assertEquals("$label sample count", 7, s.sampleCount)
            assertTrue("$label p50 <= p95", s.p50Ms <= s.p95Ms + 1e-9)
            assertTrue("$label p95 <= p99", s.p95Ms <= s.p99Ms + 1e-9)
            assertTrue("$label min <= p50", s.minMs <= s.p50Ms + 1e-9)
            assertTrue("$label p99 <= max", s.p99Ms <= s.maxMs + 1e-9)
            assertTrue("$label min <= mean", s.minMs <= s.meanMs + 1e-9)
            assertTrue("$label mean <= max", s.meanMs <= s.maxMs + 1e-9)
        }

        VoicePipelineStage.entries.forEach { stage ->
            val stats = snapshot.statsFor(stage)
            assertMonotonic(stats, stage.name)
            assertEquals(stage.targetMs, stats!!.targetMs, 0.0)
        }
        assertMonotonic(snapshot.overallStats, "overall")
        assertEquals(VoicePipelineStage.VOICE_TO_VOICE_TARGET_MS, snapshot.overallStats!!.targetMs, 0.0)

        val expectedCacheHits = snapshot.recentTurns.count { it.cacheHit }
        val expectedOfflineNlu = snapshot.recentTurns.count { it.offlineNlu }
        assertEquals(expectedCacheHits / 7.0, snapshot.cacheHitRate, 1e-9)
        assertEquals(expectedOfflineNlu / 7.0, snapshot.offlineNluRate, 1e-9)
        assertEquals(7, snapshot.bottleneckCounts.values.sum())
        assertEquals(
            snapshot.recentTurns.count { it.bottleneckStage == VoicePipelineStage.OPENAI_TTFT },
            snapshot.bottleneckCounts[VoicePipelineStage.OPENAI_TTFT] ?: 0,
        )

        val root = Json.parseToJsonElement(profiler.exportJson()).jsonObject
        assertEquals(7, root["window"]!!.jsonObject["limit"]!!.jsonPrimitive.int)
        assertEquals(7, root["window"]!!.jsonObject["size"]!!.jsonPrimitive.int)
        assertEquals(100, root["window"]!!.jsonObject["totalTurnsRecorded"]!!.jsonPrimitive.int)
        assertEquals(7, root["recentTurns"]!!.jsonArray.size)
        assertEquals(8, root["rolling"]!!.jsonObject["stages"]!!.jsonObject.size)
    }
}
