package com.bloodaura.neutts.hardening

import com.bloodaura.neutts.cache.CachedPhraseAudio
import com.bloodaura.neutts.cache.NeuTtsPhraseCache
import com.bloodaura.neutts.cache.PhraseCacheKey
import com.bloodaura.neutts.cloning.VoiceCloneQualityAnalyzer
import com.bloodaura.neutts.cloning.VoiceCloneQualityReport
import com.bloodaura.neutts.cloning.VoiceCloneVerdict
import com.bloodaura.neutts.lexicon.LexiconAddResult
import com.bloodaura.neutts.lexicon.NeuTtsPronunciationLexicon
import com.bloodaura.neutts.playback.BargeInReason
import com.bloodaura.neutts.playback.NeuTtsSpatialQueue
import com.bloodaura.neutts.playback.QueuedUtterance
import com.bloodaura.neutts.playback.SpatialVoiceAnchor
import com.bloodaura.neutts.playback.UtterancePriority
import com.bloodaura.neutts.prosody.NeuTtsProsodyProcessor
import com.bloodaura.neutts.prosody.PauseSegment
import com.bloodaura.neutts.prosody.ProsodySpeechPlan
import com.bloodaura.neutts.prosody.SpeakSegment
import com.bloodaura.neutts.prosody.pauseSampleCountAt24kHz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

class NeuTtsPipelineHardeningTest {

    private companion object {
        const val T0 = 10_000L
        const val SAMPLE_RATE = 24_000
    }

    // ------------------------------------------------------------------ 1. Prosody hardening

    private fun assertValidPlan(processor: NeuTtsProsodyProcessor, plan: ProsodySpeechPlan) {
        for (segment in plan.segments) {
            when (segment) {
                is PauseSegment -> {
                    val durationMs = segment.durationMs
                    assertTrue(
                        "pause duration out of bounds: $durationMs",
                        durationMs in 0..NeuTtsProsodyProcessor.MAX_BREAK_MS,
                    )
                    assertEquals("sampleCountAt24kHz", durationMs * 24, segment.sampleCountAt24kHz)
                    assertEquals(
                        "top-level helper",
                        durationMs * 24,
                        pauseSampleCountAt24kHz(durationMs),
                    )
                    assertEquals(
                        "samplesForDurationMs",
                        durationMs * 24,
                        NeuTtsProsodyProcessor.samplesForDurationMs(durationMs),
                    )
                    val pcm = NeuTtsProsodyProcessor.renderPausePcm24kHz(durationMs)
                    assertEquals("rendered pause PCM size", durationMs * 24, pcm.size)
                    assertEquals("plan pause PCM size", durationMs * 24, plan.renderPausePcm24kHz(durationMs).size)
                    if (pcm.isNotEmpty()) {
                        assertTrue("pause PCM must be digital silence", pcm.all { it == 0f })
                    }
                }

                is SpeakSegment -> {
                    assertTrue("speak text must not be blank", segment.text.isNotBlank())
                    assertTrue("speechRate finite", segment.speechRate.isFinite())
                    assertTrue(
                        "speechRate clamped",
                        segment.speechRate >= NeuTtsProsodyProcessor.MIN_SPEECH_RATE &&
                            segment.speechRate <= NeuTtsProsodyProcessor.MAX_SPEECH_RATE,
                    )
                    assertTrue("gain finite", segment.gainLinear.isFinite())
                    assertTrue(
                        "gain clamped",
                        segment.gainLinear in 0f..NeuTtsProsodyProcessor.MAX_GAIN,
                    )
                    assertTrue("languageHint non-empty", segment.languageHint.isNotBlank())
                }
            }
        }
        assertTrue("estimateDurationMs non-negative", plan.estimateDurationMs() >= 0L)
    }

    @Test
    fun prosodyMalformedSsmlFuzz150InputsNeverThrow() {
        val processor = NeuTtsProsodyProcessor()
        val seeding = listOf(
            "<break time=\"abc\"/><prosody rate=\"999%\"><<<<",
            "<prosody rate=\"999%\">unclosed <emphasis level=\"strong\">deep<say-as interpret-as=\"digits\">123",
            "<break time=\"-4s\"/><break time=\"Infinitys\"/><break time=\"NaNms\"/><break strength=\"\">",
            "<say-as interpret-as=\"characters\">C++ & 5%</say-as><emphasis>",
            "<prosody volume=\"+999dB\"><prosody rate=\"0\">zero</prosody>",
            "</prosody></emphasis></say-as><break/><break time=\"0ms\"/>",
            "<break time=\"1m\"/><break time=\"999999999999999999999s\"/>",
            "<speak><p>nested <unknown attr='x'>content</unknown></p></speak>",
            "<prosody rate=\"0.1x\"><emphasis level=\"reduced\">slow</emphasis></prosody>",
            "`inline` **bold** __under__ ~~strike~~ [link](https://example.com/a) test@example.com",
            "```kotlin\nval x = 1\n",
            ">>>><<<<>><<>>",
            "<prosody rate=\"2x\" volume=\"150%\">" + "<emphasis level=\"strong\">".repeat(25) + "nested",
        )
        val fragments = listOf(
            "<break", "<break time=", "<break time=\"abc\"/>", "<break time=\"350ms\"/>",
            "<break time=\"1.2s\"/>", "<break time=\"0ms\"/>", "<break strength=\"bogus\"/>",
            "<break strength=\"medium\"/>", "<prosody", "<prosody rate=\"999%\">",
            "<prosody rate=\"-1\">", "<prosody rate=\"0.5x\">", "<prosody volume=\"+999dB\">",
            "</prosody>", "</emphasis>", "</say-as>", "<emphasis level=\"strong\">",
            "</EMPHASIS>", "<say-as interpret-as=\"digits\">", "<say-as interpret-as=\"bogus\">",
            "<say-as interpret-as=\"characters\">", "<speak>", "</speak>", "<unknown attr=\"x\">",
            "</unknown>", "<<<<", ">>>>", "<", ">", "<>", "</>", "< break>", "&", "\$", "%",
            "123", "120Hz", "\$49.99", "14:30", "alpha ", "\n", "```", "| a | b |", "- bullet ",
            "# heading ", "*em*", "😀", "`code`", "<prosody rate=\"2\">", "\t",
        )

        val inputs = ArrayList<String>(150)
        inputs.addAll(seeding)
        val random = Random(0x5EEDCAFE)
        while (inputs.size < 150) {
            val parts = 1 + random.nextInt(12)
            val builder = StringBuilder()
            repeat(parts) {
                builder.append(fragments[random.nextInt(fragments.size)])
            }
            inputs.add(builder.toString())
        }
        assertEquals(150, inputs.size)

        for (input in inputs) {
            val plan = processor.compile(input)
            assertValidPlan(processor, plan)
            val processed = processor.process(input)
            assertEquals("compile/process alias must match", plan.segments, processed.segments)
            assertEquals(plan.estimateDurationMs(), processed.estimateDurationMs())
        }
    }

    @Test
    fun prosodyHugeMarkdownCodeTablesAndEmojisNeverThrow() {
        val processor = NeuTtsProsodyProcessor()
        val codeBlock = "```kotlin\n" + "println(\"hello world\")\n".repeat(1500) + "```"
        val table = "| Col A | Col B |\n|---|---|\n" + "| 1 | 2 |\n".repeat(200)
        val emojis = "😀🚀🎉✨🔥 ".repeat(300)
        val input = "# Title\n$codeBlock\n$table\n$emojis\nFinal sentence."

        val plan = processor.compile(input)
        assertValidPlan(processor, plan)
        assertFalse(plan.isEmpty())

        val spoken = plan.segments.filterIsInstance<SpeakSegment>().joinToString(" ") { it.text }
        assertTrue(spoken.contains("Title"))
        assertTrue(spoken.contains("Final sentence"))
        assertFalse("fenced code block content must not be spoken", spoken.contains("println"))
        assertFalse("emoji pictographs must be stripped", spoken.contains("😀"))
    }

    @Test
    fun prosodyZeroLengthAndBlankInputsYieldEmptyValidPlan() {
        val processor = NeuTtsProsodyProcessor()
        assertEquals("", processor.stripMarkdown(""))
        assertEquals("", processor.normalizeText("   \t\n "))

        for (input in listOf("", " ", "\n\t  \n")) {
            val plan = processor.compile(input)
            assertTrue("blank input must compile empty: '$input'", plan.isEmpty())
            assertEquals(0L, plan.estimateDurationMs())
            assertValidPlan(processor, plan)
        }

        assertEquals(0, pauseSampleCountAt24kHz(0))
        assertEquals(0, pauseSampleCountAt24kHz(-1))
        assertEquals(0, NeuTtsProsodyProcessor.samplesForDurationMs(0))
        assertEquals(0, NeuTtsProsodyProcessor.samplesForDurationMs(-250))
        assertTrue(NeuTtsProsodyProcessor.renderPausePcm24kHz(0).isEmpty())
        assertTrue(NeuTtsProsodyProcessor.renderPausePcm24kHz(-50).isEmpty())
    }

    // ------------------------------------------------------------------ 2. Lexicon regex hardening

    @Test
    fun lexiconRegexMetacharacterTermsEscapeSafely() {
        val lexicon = NeuTtsPronunciationLexicon()
        val customTerms = linkedMapOf(
            "C++" to "see plus plus",
            "Wi-Fi 7" to "why fye seven",
            "A.I." to "ay eye",
            "\$USD" to "us dollar",
            "(test)" to "test in parens",
        )

        for ((term, pronunciation) in customTerms) {
            val result = lexicon.addEntry(term, pronunciation)
            assertTrue("adding '$term' must succeed: $result", result is LexiconAddResult.Added)
            val added = result as LexiconAddResult.Added
            assertEquals(term, added.entry.term)
            assertEquals(pronunciation, added.entry.pronunciation)
            if (term == "Wi-Fi 7") {
                assertTrue("Wi-Fi 7 should override the built-in", added.overrodeBuiltIn)
            }
            val stored = lexicon.findEntry(term)
            assertNotNull(stored)
            assertEquals(pronunciation, stored!!.pronunciation)
        }

        val input = "Use C++ (test) A.I. \$USD Wi-Fi 7 today"
        val expected = "Use see plus plus test in parens ay eye us dollar why fye seven today"
        val tokens = lexicon.tokenize(input)
        assertEquals("tokenize must be lossless", input, tokens.joinToString("") { it.text })
        assertEquals(expected, tokens.joinToString("") { it.replacement })

        // Repeated compilations exercise the cached compiled lexicon and must never throw
        // PatternSyntaxException for regex metacharacters in custom terms.
        repeat(50) {
            assertEquals(expected, lexicon.replaceTerms(input))
            assertEquals(expected, lexicon.normalize(input))
        }
        assertEquals(expected, lexicon.apply(input))
    }

    @Test
    fun lexiconCoreXrTermsExpandConsistently() {
        val lexicon = NeuTtsPronunciationLexicon()
        val input = "XREAL 6DoF NeuTTS OpenXR GGUF"
        val expected = "ex-real six dof new T T S open X R G G U F"

        assertEquals(expected, lexicon.replaceTerms(input))
        assertEquals(expected, lexicon.normalize(input))
        repeat(25) {
            assertEquals(expected, lexicon.replaceTerms(input))
            assertEquals(expected, lexicon.normalize(input))
        }

        // Case-insensitive acronym rules expand consistently across casing variants.
        assertEquals("six dof", lexicon.replaceTerms("6dof"))
        assertEquals("G G U F", lexicon.replaceTerms("gguf"))
        assertEquals("X R", lexicon.replaceTerms("XR"))

        // Custom regex-metacharacter rules must not disturb curated XR expansions.
        assertTrue(lexicon.addEntry("C++", "see plus plus") is LexiconAddResult.Added)
        assertTrue(lexicon.addEntry("A.I.", "ay eye") is LexiconAddResult.Added)
        assertEquals(expected, lexicon.replaceTerms(input))
        assertEquals(
            "ex-real see plus plus ay eye six dof new T T S open X R G G U F",
            lexicon.replaceTerms("XREAL C++ A.I. 6DoF NeuTTS OpenXR GGUF"),
        )
    }

    // ------------------------------------------------------------------ 3. Spatial queue hardening

    private fun utterance(
        id: String,
        priority: UtterancePriority = UtterancePriority.USER_DIALOGUE,
        createdAtMs: Long = T0,
        maxStaleMs: Long = QueuedUtterance.DEFAULT_MAX_STALE_MS,
        interruptible: Boolean = true,
        anchor: SpatialVoiceAnchor = SpatialVoiceAnchor.HeadLockedCenter,
    ): QueuedUtterance = QueuedUtterance(
        id = id,
        text = "Utterance $id",
        voiceId = "amelia",
        language = "en",
        priority = priority,
        anchor = anchor,
        speechRate = 1f,
        interruptible = interruptible,
        createdAtMs = createdAtMs,
        maxStaleMs = maxStaleMs,
    )

    private data class ModelEntry(
        val utterance: QueuedUtterance,
        val sequence: Long,
    )

    private class QueueModel {
        var current: QueuedUtterance? = null
        val pending = ArrayList<ModelEntry>()
        var preemptions: Long = 0L
        var lastPreempted: QueuedUtterance? = null
        private var nextSequence = 0L

        fun pruneStale(nowMs: Long) {
            pending.removeAll { it.utterance.isStale(nowMs) }
        }

        fun enqueue(utterance: QueuedUtterance, nowMs: Long): Boolean {
            pruneStale(nowMs)
            if (utterance.isStale(nowMs)) return false
            if (current?.id == utterance.id) return false
            if (pending.any { it.utterance.id == utterance.id }) return false
            val entry = ModelEntry(utterance, nextSequence++)
            if (utterance.priority == UtterancePriority.EMERGENCY_ALERT) {
                val active = current
                if (active != null && active.priority == UtterancePriority.EMERGENCY_ALERT) {
                    insert(entry)
                    return true
                }
                if (active != null) {
                    preemptions++
                    lastPreempted = active
                }
                current = utterance
                return true
            }
            insert(entry)
            return true
        }

        fun bargeIn(nowMs: Long) {
            pruneStale(nowMs)
            current = null
            pending.removeAll {
                it.utterance.priority != UtterancePriority.EMERGENCY_ALERT && it.utterance.interruptible
            }
        }

        fun dequeue(nowMs: Long): QueuedUtterance? {
            pruneStale(nowMs)
            if (current != null) return null
            if (pending.isEmpty()) return null
            val next = pending.removeAt(0).utterance
            current = next
            return next
        }

        fun complete(nowMs: Long): QueuedUtterance? {
            pruneStale(nowMs)
            val active = current ?: return null
            current = null
            return active
        }

        private fun insert(entry: ModelEntry) {
            var index = 0
            while (index < pending.size && compareEntries(pending[index], entry) <= 0) {
                index++
            }
            pending.add(index, entry)
        }

        private fun compareEntries(a: ModelEntry, b: ModelEntry): Int {
            val byPriority = a.utterance.priority.ordinal.compareTo(b.utterance.priority.ordinal)
            return if (byPriority != 0) byPriority else a.sequence.compareTo(b.sequence)
        }
    }

    private fun assertMatchesModel(queue: NeuTtsSpatialQueue, model: QueueModel) {
        val state = queue.state.value
        assertEquals("current utterance", model.current, state.current)
        assertEquals("queued utterances", model.pending.map { it.utterance }, state.queued)
        assertEquals("isIdle", model.current == null, state.isIdle)
        assertEquals("isEmpty", model.current == null && model.pending.isEmpty(), state.isEmpty)
        assertEquals("pendingCount", model.pending.size, state.pendingCount)
        assertEquals("preemptionCount", model.preemptions, state.preemptionCount)
        assertEquals("lastPreempted", model.lastPreempted, state.lastPreempted)
    }

    private fun drainIds(queue: NeuTtsSpatialQueue, nowMs: Long): List<String> {
        val ids = ArrayList<String>()
        while (true) {
            val next = queue.dequeue(nowMs) ?: break
            ids.add(next.id)
            assertEquals(next, queue.complete(next.id, nowMs))
        }
        return ids
    }

    @Test
    fun spatialQueueStrictPriorityOrderAndFifoWithinLane() {
        val queue = NeuTtsSpatialQueue(clock = { T0 })
        val items = listOf(
            utterance("u1", UtterancePriority.USER_DIALOGUE),
            utterance("n1", UtterancePriority.NOTIFICATION_WHISPER),
            utterance("b1", UtterancePriority.BARGE_IN_RESPONSE),
            utterance("u2", UtterancePriority.USER_DIALOGUE),
            utterance("a1", UtterancePriority.AMBIENT_NARRATION),
            utterance("b2", UtterancePriority.BARGE_IN_RESPONSE),
            utterance("u3", UtterancePriority.USER_DIALOGUE),
            utterance("n2", UtterancePriority.NOTIFICATION_WHISPER),
        )
        for (item in items) {
            assertTrue(queue.enqueue(item, T0))
        }
        // Duplicate ids are rejected without disturbing the queue.
        assertFalse(queue.enqueue(utterance("u2", UtterancePriority.USER_DIALOGUE), T0))
        assertEquals(8, queue.state.value.queued.size)

        val drained = drainIds(queue, T0)
        assertEquals(
            listOf("b1", "b2", "u1", "u2", "u3", "n1", "n2", "a1"),
            drained,
        )
        assertTrue(queue.state.value.isEmpty)
        assertTrue(queue.state.value.isIdle)
        assertNull(queue.currentUtterance)
    }

    @Test
    fun spatialQueueEmergencyPreemptionBargeInAndStaleDropping() {
        val queue = NeuTtsSpatialQueue(clock = { T0 })
        val u1 = utterance("u1", UtterancePriority.USER_DIALOGUE)
        val u2 = utterance("u2", UtterancePriority.USER_DIALOGUE)
        val u3 = utterance("u3", UtterancePriority.USER_DIALOGUE, interruptible = false)
        assertTrue(queue.enqueue(u1, T0))
        assertTrue(queue.enqueue(u2, T0))
        assertEquals("u1", queue.dequeue(T0)?.id)
        assertNotNull(queue.currentUtterance)

        val e1 = utterance("e1", UtterancePriority.EMERGENCY_ALERT)
        val e2 = utterance("e2", UtterancePriority.EMERGENCY_ALERT)
        assertTrue(queue.enqueue(e1, T0 + 1))
        assertEquals("e1", queue.currentUtterance?.id)
        assertEquals("u1", queue.state.value.lastPreempted?.id)
        assertEquals(1L, queue.state.value.preemptionCount)
        assertTrue(queue.enqueue(e2, T0 + 2))
        assertTrue(queue.enqueue(u3, T0 + 3))
        assertEquals("e1", queue.currentUtterance?.id)
        assertEquals(listOf("e2", "u2", "u3"), queue.state.value.queued.map { it.id })

        val event = queue.bargeIn(BargeInReason.USER_SPEECH, T0 + 10)
        assertEquals(BargeInReason.USER_SPEECH.wireName, event.reason)
        assertEquals(T0 + 10, event.timestampMs)
        assertEquals("e1", event.cancelledUtteranceId)
        assertEquals(UtterancePriority.EMERGENCY_ALERT, event.cancelledPriority)
        assertEquals(1, event.flushedQueuedCount)
        assertEquals(1, event.preservedEmergencyCount)
        assertEquals(1, event.preservedNonInterruptibleCount)
        assertEquals(2, event.totalPreservedCount)
        assertEquals(
            event.stopLatencyMicros < NeuTtsSpatialQueue.BARGE_IN_BUDGET_MICROS,
            event.within10MsBudget,
        )
        assertNull(queue.currentUtterance)
        assertTrue(queue.state.value.isIdle)
        assertEquals(listOf("e2", "u3"), queue.state.value.queued.map { it.id })
        assertEquals(1L, queue.state.value.bargeInCount)
        assertEquals(1L, queue.state.value.flushedOnBargeInCount)
        assertEquals(event, queue.state.value.lastBargeIn)
        assertEquals(event, queue.bargeInHistory.lastOrNull())

        assertEquals(listOf("e2", "u3"), drainIds(queue, T0 + 11))
        assertTrue(queue.state.value.isEmpty)

        // Barge-in while completely idle must not leak active state.
        val idleEvent = queue.bargeIn(BargeInReason.MANUAL, T0 + 20)
        assertNull(idleEvent.cancelledUtteranceId)
        assertEquals(0, idleEvent.flushedQueuedCount)
        assertEquals(0, idleEvent.preservedEmergencyCount)
        assertNull(queue.currentUtterance)
        assertTrue(queue.state.value.isEmpty)
        assertTrue(queue.state.value.isIdle)

        // Stale low-priority items are dropped; high-priority items are never stale.
        val staleQueue = NeuTtsSpatialQueue(clock = { T0 })
        val oldStale = utterance(
            "stale-old",
            UtterancePriority.NOTIFICATION_WHISPER,
            createdAtMs = T0 - 5_000,
            maxStaleMs = 1_000,
        )
        assertFalse(staleQueue.enqueue(oldStale, T0))
        assertEquals(1L, staleQueue.state.value.droppedStaleCount)
        assertTrue(staleQueue.state.value.isEmpty)

        assertTrue(
            staleQueue.enqueue(
                utterance("n-fresh", UtterancePriority.NOTIFICATION_WHISPER, createdAtMs = T0, maxStaleMs = 1_000),
                T0,
            ),
        )
        assertTrue(
            staleQueue.enqueue(
                utterance("a-fresh", UtterancePriority.AMBIENT_NARRATION, createdAtMs = T0, maxStaleMs = 1_000),
                T0,
            ),
        )
        assertTrue(
            staleQueue.enqueue(
                utterance("u-high", UtterancePriority.USER_DIALOGUE, createdAtMs = T0, maxStaleMs = 1_000),
                T0,
            ),
        )
        assertTrue(
            staleQueue.enqueue(
                utterance("e-high", UtterancePriority.EMERGENCY_ALERT, createdAtMs = T0, maxStaleMs = 1),
                T0,
            ),
        )
        assertEquals("e-high", staleQueue.currentUtterance?.id)
        assertEquals(2, staleQueue.pruneStale(T0 + 1_001))
        assertEquals(3L, staleQueue.state.value.droppedStaleCount)
        assertEquals(listOf("u-high"), staleQueue.state.value.queued.map { it.id })
        assertEquals("e-high", staleQueue.currentUtterance?.id)
        assertEquals("e-high", staleQueue.complete("e-high", T0 + 1_001)?.id)
        assertEquals(listOf("u-high"), drainIds(staleQueue, T0 + 1_002))
        assertTrue(staleQueue.state.value.isEmpty)

        val highPriorityQueue = NeuTtsSpatialQueue(clock = { T0 })
        val ancientHigh = utterance(
            "ancient-high",
            UtterancePriority.BARGE_IN_RESPONSE,
            createdAtMs = 0L,
            maxStaleMs = 1L,
        )
        assertTrue(highPriorityQueue.enqueue(ancientHigh, 1_000_000L))
        assertEquals(0, highPriorityQueue.pruneStale(2_000_000L))
        assertEquals(listOf("ancient-high"), highPriorityQueue.state.value.queued.map { it.id })
    }

    @Test
    fun spatialQueue100UtteranceStormMatchesExactModel() {
        var now = T0
        val queue = NeuTtsSpatialQueue(clock = { now })
        val model = QueueModel()
        val acceptedOrder = HashMap<String, Int>()
        val acceptedUtterances = HashMap<String, QueuedUtterance>()
        var acceptedCount = 0
        var staleRejections = 0

        fun enqueueBoth(item: QueuedUtterance, nowMs: Long, expectAccepted: Boolean) {
            val accepted = queue.enqueue(item, nowMs)
            assertEquals("enqueue result for ${item.id}", expectAccepted, accepted)
            assertEquals("model enqueue result for ${item.id}", expectAccepted, model.enqueue(item, nowMs))
            if (accepted) {
                acceptedOrder[item.id] = acceptedCount++
                acceptedUtterances[item.id] = item
            }
            assertMatchesModel(queue, model)
        }

        for (i in 0 until 100) {
            now = T0 + i + 1L

            // Avoid the emergency-while-idle priority inversion so strict per-lane FIFO holds.
            if (queue.currentUtterance == null &&
                model.pending.any { it.utterance.priority == UtterancePriority.EMERGENCY_ALERT }
            ) {
                val fromQueue = queue.dequeue(now)
                val fromModel = model.dequeue(now)
                assertNotNull(fromQueue)
                assertEquals(fromModel?.id, fromQueue?.id)
                assertMatchesModel(queue, model)
            }

            when {
                i % 13 == 5 -> {
                    val reason = if (i % 2 == 0) BargeInReason.USER_SPEECH else BargeInReason.WAKE_WORD
                    val event = queue.bargeIn(reason, now)
                    assertEquals(model.current?.id, event.cancelledUtteranceId)
                    model.bargeIn(now)
                    assertNull(queue.currentUtterance)
                    assertTrue(
                        queue.state.value.queued.all {
                            it.priority == UtterancePriority.EMERGENCY_ALERT || !it.interruptible
                        },
                    )
                    assertMatchesModel(queue, model)
                }

                i % 10 == 7 -> {
                    enqueueBoth(
                        utterance("emergency-$i", UtterancePriority.EMERGENCY_ALERT, createdAtMs = now),
                        now,
                        expectAccepted = true,
                    )
                }

                i % 11 == 3 -> {
                    staleRejections++
                    enqueueBoth(
                        utterance(
                            "stale-$i",
                            UtterancePriority.NOTIFICATION_WHISPER,
                            createdAtMs = now - 10_000,
                            maxStaleMs = 1_000,
                        ),
                        now,
                        expectAccepted = false,
                    )
                }

                i % 7 == 4 -> {
                    val active = model.current
                    val completed = queue.complete(active?.id, now)
                    val modelCompleted = model.complete(now)
                    assertEquals(modelCompleted, completed)
                    assertMatchesModel(queue, model)
                }

                i % 5 == 3 -> {
                    val fromQueue = queue.dequeue(now)
                    val fromModel = model.dequeue(now)
                    assertEquals(fromModel?.id, fromQueue?.id)
                    assertMatchesModel(queue, model)
                }

                else -> {
                    val priority = when (i % 4) {
                        0 -> UtterancePriority.USER_DIALOGUE
                        1 -> UtterancePriority.BARGE_IN_RESPONSE
                        2 -> UtterancePriority.NOTIFICATION_WHISPER
                        else -> UtterancePriority.AMBIENT_NARRATION
                    }
                    val lowPriority = priority.canBeDroppedWhenStale
                    val nonInterruptible = priority == UtterancePriority.USER_DIALOGUE && i % 9 == 0
                    enqueueBoth(
                        utterance(
                            "u-$i",
                            priority,
                            createdAtMs = now,
                            maxStaleMs = if (lowPriority) 60_000L else QueuedUtterance.DEFAULT_MAX_STALE_MS,
                            interruptible = !nonInterruptible,
                        ),
                        now,
                        expectAccepted = true,
                    )
                }
            }
        }

        assertTrue("storm must exercise preemptions", queue.state.value.preemptionCount > 0L)
        assertTrue("storm must exercise barge-ins", queue.state.value.bargeInCount > 0L)
        assertTrue("storm must drop stale items", queue.state.value.droppedStaleCount >= staleRejections.toLong())
        assertEquals(acceptedCount.toLong(), queue.state.value.enqueuedCount)

        val finished = ArrayList<String>()
        var guard = 0
        while (model.current != null || model.pending.isNotEmpty()) {
            guard++
            assertTrue("drain did not terminate", guard <= 200)
            if (model.current != null) {
                val active = queue.currentUtterance
                assertNotNull(active)
                assertEquals(model.current?.id, active?.id)
                assertEquals(active, queue.complete(active?.id, now))
                assertEquals(active, model.complete(now))
                finished.add(active!!.id)
            } else {
                val fromQueue = queue.dequeue(now)
                val fromModel = model.dequeue(now)
                assertNotNull(fromQueue)
                assertEquals(fromModel?.id, fromQueue?.id)
                finished.add(fromQueue!!.id)
            }
            assertMatchesModel(queue, model)
        }
        assertNull(queue.dequeue(now))
        assertNull(model.dequeue(now))
        assertTrue(queue.state.value.isEmpty)
        assertTrue(queue.state.value.isIdle)
        assertNull(queue.currentUtterance)
        assertTrue("some utterances should have completed", finished.isNotEmpty())

        // Strict FIFO within each priority lane among utterances that started/completed.
        for ((_, laneIds) in finished.groupBy { id -> acceptedUtterances.getValue(id).priority }) {
            val orders = laneIds.map { acceptedOrder.getValue(it) }
            assertEquals("lane FIFO violated for $laneIds", orders.sorted(), orders)
        }
    }

    // ------------------------------------------------------------------ 4. Phrase cache hardening

    private fun cachedAudio(seed: Float, samples: Int = 100): CachedPhraseAudio =
        CachedPhraseAudio(
            pcm24kHz = FloatArray(samples) { seed },
            wordTimings = emptyList(),
        )

    @Test
    fun phraseCacheChurn500EntriesRespectsByteCeilingAndHitsDeterministically() {
        val maxBytes = 2_000
        val entryBytes = 400
        val cache = NeuTtsPhraseCache(maxBytes = maxBytes, prewarmPhrases = emptyList())
        var maxObservedBytes = 0

        for (i in 0 until 500) {
            val key = PhraseCacheKey.of(
                voiceId = "Voice-$i",
                language = "en_US",
                text = "Phrase\u00A0number\u2007 $i ",
                speechRate = 1f,
            )
            val audio = cachedAudio(i.toFloat())
            assertEquals(entryBytes, audio.byteSize)
            assertTrue("put $i must succeed", cache.put(key, audio))
            assertTrue("bytes ceiling exceeded at $i: ${cache.bytes}", cache.bytes <= maxBytes)
            assertTrue("entry ceiling exceeded at $i: ${cache.size}", cache.size <= maxBytes / entryBytes)
            assertEquals("bytes/telemetry mismatch at $i", cache.bytes, cache.telemetry().bytesUsed)
            if (cache.bytes > maxObservedBytes) maxObservedBytes = cache.bytes
        }

        assertEquals(maxBytes, maxObservedBytes)
        assertEquals(5, cache.size)
        assertEquals(maxBytes, cache.bytes)

        val churnTelemetry = cache.telemetry()
        assertEquals(5, churnTelemetry.entries)
        assertEquals(maxBytes, churnTelemetry.bytesUsed)
        assertEquals(maxBytes, churnTelemetry.maxBytes)
        assertEquals(495L, churnTelemetry.evictions)
        assertEquals(0L, churnTelemetry.hits)
        assertEquals(0L, churnTelemetry.misses)

        // Only the most recent 5 entries survive the LRU churn.
        cache.resetTelemetry()
        for (i in 495 until 500) {
            val lookupKey = PhraseCacheKey.of(
                voiceId = " voice-$i ",
                language = "EN-us",
                text = "  PHRASE   number $i",
                speechRate = 1f,
            )
            assertEquals(
                PhraseCacheKey.of("voice-$i", "en-us", "phrase number $i", 1f),
                lookupKey,
            )
            assertTrue("recent entry $i must be present", cache.contains(lookupKey))
            val hit = cache.get(lookupKey)
            assertNotNull("recent entry $i must hit", hit)
            val hitAudio = hit!!
            assertEquals(i.toFloat(), hitAudio.pcm24kHz[0], 0f)
            assertTrue("recent entry $i samples", hitAudio.pcm24kHz.all { it == i.toFloat() })
            // Deterministic repeated lookup.
            assertEquals(hitAudio, cache.get(lookupKey))
        }

        val hitsTelemetry = cache.telemetry()
        assertEquals(10L, hitsTelemetry.hits)
        assertEquals(0L, hitsTelemetry.misses)
        assertEquals(1f, hitsTelemetry.hitRate, 1e-6f)
        // durationMs for 100 samples at 24 kHz is 4 ms, accumulated across 10 hits.
        assertEquals(40L, hitsTelemetry.savedSynthesisMs)

        // Evicted early entries stay absent under Unicode-normalized lookup variants.
        val evictedKey = PhraseCacheKey.of(" voice-0 ", "EN_us", "PHRASE\u00A0number\u2007 0", 1f)
        assertFalse(cache.contains(evictedKey))
        assertNull(cache.get(evictedKey))
        val afterMiss = cache.telemetry()
        assertEquals(10L, afterMiss.hits)
        assertEquals(1L, afterMiss.misses)
        assertEquals(10f / 11f, afterMiss.hitRate, 1e-6f)
        assertEquals(maxBytes, cache.bytes)
        assertEquals(5, cache.size)
    }

    @Test
    fun phraseCacheUnicodeNormalizationLruAndOversizedRejection() {
        val k1 = PhraseCacheKey.of(" Amelia ", " EN_gb ", "Cinema\u00A0mode\u202Factive", 1f)
        val k2 = PhraseCacheKey.of("amelia", "en-GB", "  cinema   mode\tactive  ", 1f)
        assertEquals(k1, k2)
        assertEquals("cinema mode active", k1.normalizedText)
        assertEquals(k1.hashCode(), k2.hashCode())

        val cache = NeuTtsPhraseCache(maxBytes = 1_200, prewarmPhrases = emptyList())
        val a = cachedAudio(1f)
        val b = cachedAudio(2f)
        val c = cachedAudio(3f)
        val d = cachedAudio(4f)
        assertTrue(cache.put(PhraseCacheKey.of("v", "en", "alpha"), a))
        assertTrue(cache.put(PhraseCacheKey.of("v", "en", "bravo\u00A0"), b))
        assertTrue(cache.put(PhraseCacheKey.of("v", "en", "charlie"), c))
        assertEquals(1_200, cache.bytes)

        // Accessing 'a' refreshes its LRU position.
        assertEquals(a, cache.get(PhraseCacheKey.of("V", "EN", "ALPHA", 1f)))
        // contains() must not mutate LRU order or telemetry.
        val beforeContains = cache.telemetry()
        assertTrue(cache.contains(PhraseCacheKey.of("v", "en", "  alpha  ", 1f)))
        assertEquals(beforeContains, cache.telemetry())

        assertTrue(cache.put(PhraseCacheKey.of("v", "en", "delta"), d))
        assertTrue(cache.contains(PhraseCacheKey.of("v", "en", "alpha")))
        assertFalse("least recently used entry must be evicted", cache.contains(PhraseCacheKey.of("v", "en", "bravo")))
        assertTrue(cache.contains(PhraseCacheKey.of("v", "en", "charlie")))
        assertTrue(cache.contains(PhraseCacheKey.of("v", "en", "delta")))
        assertEquals(1_200, cache.bytes)
        assertEquals(3, cache.size)
        assertEquals(1L, cache.telemetry().evictions)

        val oversized = cachedAudio(9f, samples = 400) // 1600 bytes > 1200 ceiling
        assertTrue(oversized.byteSize > 1_200)
        assertFalse(cache.put(PhraseCacheKey.of("v", "en", "too-big"), oversized))
        assertFalse(cache.contains(PhraseCacheKey.of("v", "en", "too-big")))
        assertEquals(1_200, cache.bytes)
        assertEquals(3, cache.size)

        // Unicode variants map to the same cached entry and hit deterministically.
        val unicodeHit = cache.get(
            PhraseCacheKey.of("v", "en", "ALPHA\u00A0\u2007\u202F", 1f),
        )
        assertEquals(a, unicodeHit)
        assertEquals(cache.telemetry().hits, 2L)
    }

    // ------------------------------------------------------------------ 5. Voice clone analyzer hardening

    private fun assertCleanReport(report: VoiceCloneQualityReport, expectedSamples: Int? = null) {
        if (expectedSamples != null) assertEquals(expectedSamples, report.sampleCount)
        assertTrue("sampleRateHz positive", report.sampleRateHz > 0)
        assertTrue("durationSeconds finite", report.durationSeconds.isFinite())
        assertTrue("durationSeconds non-negative", report.durationSeconds >= 0.0)
        assertTrue("activeSpeechRatio finite", report.activeSpeechRatio.isFinite())
        assertTrue("activeSpeechRatio range", report.activeSpeechRatio in 0.0..1.0)
        assertTrue("peakDbfs finite", report.peakDbfs.isFinite())
        assertTrue("rmsDbfs finite", report.rmsDbfs.isFinite())
        assertTrue("crestFactorDb finite", report.crestFactorDb.isFinite())
        assertTrue("dcOffset finite", report.dcOffset.isFinite())
        assertTrue("clippedPercent finite", report.clippedPercent.isFinite())
        assertTrue("clippedPercent range", report.clippedPercent in 0.0..100.0)
        assertTrue("clippedSamples range", report.clippedSamples in 0..report.sampleCount)
        assertTrue("clippedRuns non-negative", report.clippedRuns >= 0)
        assertTrue("snrDb finite", report.snrDb.isFinite())
        assertTrue("medianPitchHz finite", report.medianPitchHz.isFinite())
        assertTrue("voicedFrameRatio finite", report.voicedFrameRatio.isFinite())
        assertTrue("voicedFrameRatio range", report.voicedFrameRatio in 0.0..1.0)
        assertTrue("pitchStabilityPercent finite", report.pitchStabilityPercent.isFinite())
        assertTrue("pitchStabilityPercent range", report.pitchStabilityPercent in 0.0..100.0)
        assertTrue("readinessScore range", report.readinessScore in 0..100)
        assertNotNull("verdict", report.verdict)
        assertNotNull("tips", report.tips)
    }

    @Test
    fun analyzerEmptyAndOneSamplePcmReturnCleanRejection() {
        val empty = VoiceCloneQualityAnalyzer.analyze(FloatArray(0), SAMPLE_RATE)
        assertCleanReport(empty, expectedSamples = 0)
        assertEquals(0.0, empty.durationSeconds, 0.0)
        assertEquals(0, empty.sampleCount)
        assertEquals(0, empty.readinessScore)
        assertFalse(empty.hasVoicedSpeech)
        assertFalse(empty.hasClipping)
        assertFalse(empty.hasDcOffset)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, empty.verdict)

        // Invalid sample rate falls back to target rate and never throws.
        val emptyBadRate = VoiceCloneQualityAnalyzer.analyze(FloatArray(0), 0)
        assertCleanReport(emptyBadRate, expectedSamples = 0)
        assertEquals(VoiceCloneQualityAnalyzer.TARGET_SAMPLE_RATE, emptyBadRate.sampleRateHz)
        assertEquals(0.0, emptyBadRate.durationSeconds, 0.0)

        val oneSample = VoiceCloneQualityAnalyzer.analyze(floatArrayOf(0.25f), SAMPLE_RATE)
        assertCleanReport(oneSample, expectedSamples = 1)
        assertFalse(oneSample.hasVoicedSpeech)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, oneSample.verdict)

        val oneNan = VoiceCloneQualityAnalyzer.analyze(floatArrayOf(Float.NaN), SAMPLE_RATE)
        assertCleanReport(oneNan, expectedSamples = 1)
        assertEquals(0.0, oneNan.dcOffset, 0.0)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, oneNan.verdict)
    }

    @Test
    fun analyzerSilenceDcOffsetAndClippingReturnCleanDiagnostics() {
        val silent = VoiceCloneQualityAnalyzer.analyze(FloatArray(SAMPLE_RATE * 2), SAMPLE_RATE)
        assertCleanReport(silent, expectedSamples = SAMPLE_RATE * 2)
        assertEquals(0.0, silent.activeSpeechRatio, 0.0)
        assertEquals(0.0, silent.dcOffset, 0.0)
        assertFalse(silent.hasDcOffset)
        assertFalse(silent.hasClipping)
        assertFalse(silent.hasVoicedSpeech)
        assertEquals(0, silent.readinessScore)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, silent.verdict)
        assertTrue(silent.peakDbfs <= -60.0)
        assertTrue(silent.rmsDbfs <= -60.0)

        val dc = VoiceCloneQualityAnalyzer.analyze(
            FloatArray(SAMPLE_RATE * 2) { 0.15f },
            SAMPLE_RATE,
        )
        assertCleanReport(dc, expectedSamples = SAMPLE_RATE * 2)
        assertEquals(0.15, dc.dcOffset, 1e-6)
        assertTrue(dc.hasDcOffset)
        assertFalse(dc.hasClipping)
        assertFalse(dc.hasVoicedSpeech)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, dc.verdict)
        assertTrue(dc.tips.contains("Remove DC offset or move away from electrical hum"))

        val clipped = VoiceCloneQualityAnalyzer.analyze(
            FloatArray(SAMPLE_RATE * 2) { i ->
                val t = i.toDouble() / SAMPLE_RATE
                (4.0 * sin(2.0 * PI * 180.0 * t)).toFloat().coerceIn(-1f, 1f)
            },
            SAMPLE_RATE,
        )
        assertCleanReport(clipped, expectedSamples = SAMPLE_RATE * 2)
        assertTrue("heavily clipped waveform must be flagged", clipped.hasClipping)
        assertTrue(clipped.clippedSamples > 0)
        assertTrue(clipped.clippedRuns > 0)
        assertTrue("clipped percent should be high", clipped.clippedPercent > 30.0)
        assertTrue(clipped.tips.contains("Speak slightly softer to avoid clipping"))
        assertTrue(clipped.verdict != VoiceCloneVerdict.STUDIO_READY)
    }

    @Test
    fun analyzerNanAndInfSamplesNeverThrowAndStayFinite() {
        val mixed = FloatArray(SAMPLE_RATE * 2) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            when (i % 97) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                2 -> Float.NEGATIVE_INFINITY
                else -> (0.4 * sin(2.0 * PI * 220.0 * t)).toFloat()
            }
        }
        val mixedReport = VoiceCloneQualityAnalyzer.analyze(mixed, SAMPLE_RATE)
        assertCleanReport(mixedReport, expectedSamples = mixed.size)

        val allNonFinite = FloatArray(256) { i ->
            when (i % 3) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                else -> Float.NEGATIVE_INFINITY
            }
        }
        val nonFiniteReport = VoiceCloneQualityAnalyzer.analyze(allNonFinite, SAMPLE_RATE)
        assertCleanReport(nonFiniteReport, expectedSamples = allNonFinite.size)
        assertEquals(0.0, nonFiniteReport.dcOffset, 0.0)
        assertEquals(0.0, nonFiniteReport.activeSpeechRatio, 0.0)
        assertEquals(0, nonFiniteReport.readinessScore)
        assertFalse(nonFiniteReport.hasVoicedSpeech)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, nonFiniteReport.verdict)
    }
}
