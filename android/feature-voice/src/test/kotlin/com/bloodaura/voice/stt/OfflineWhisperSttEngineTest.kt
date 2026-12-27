package com.bloodaura.voice.stt

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class OfflineWhisperSttEngineTest {

    // ────────────────────────────── helpers ──────────────────────────────

    private fun sineSamples(
        count: Int,
        amplitude: Float = 0.25f,
        frequencyHz: Double = 220.0,
        sampleRateHz: Int = STT_SAMPLE_RATE_HZ,
        startSample: Long = 0L,
    ): FloatArray = FloatArray(count) { index ->
        (amplitude * sin(2.0 * PI * frequencyHz * (startSample + index) / sampleRateHz)).toFloat()
    }

    private fun sineFrame(
        amplitude: Float = 0.25f,
        frequencyHz: Double = 220.0,
        sampleRateHz: Int = STT_SAMPLE_RATE_HZ,
        startSample: Long = 0L,
        frameSize: Int = STT_FRAME_SAMPLES,
    ): FloatArray = sineSamples(frameSize, amplitude, frequencyHz, sampleRateHz, startSample)

    private fun sineFrames(
        count: Int,
        amplitude: Float = 0.25f,
        frequencyHz: Double = 220.0,
        sampleRateHz: Int = STT_SAMPLE_RATE_HZ,
        frameSize: Int = STT_FRAME_SAMPLES,
        startFrame: Int = 0,
    ): List<FloatArray> = List(count) { offset ->
        sineFrame(
            amplitude = amplitude,
            frequencyHz = frequencyHz,
            sampleRateHz = sampleRateHz,
            startSample = (startFrame + offset).toLong() * frameSize,
            frameSize = frameSize,
        )
    }

    private fun silenceFrames(count: Int, frameSize: Int = STT_FRAME_SAMPLES): List<FloatArray> =
        List(count) { FloatArray(frameSize) }

    private fun markerFrame(value: Float, frameSize: Int = STT_FRAME_SAMPLES): FloatArray =
        FloatArray(frameSize) { value }

    private fun noiseFrames(
        count: Int,
        amplitude: Float = 0.3f,
        frameSize: Int = STT_FRAME_SAMPLES,
    ): List<FloatArray> {
        var seed = 0x5DEECE66DL
        return List(count) {
            FloatArray(frameSize) {
                seed = seed * 6364136223846793005L + 1442695040888963407L
                val normalized = ((seed ushr 33).toInt() % 20001 - 10000) / 10000f
                normalized * amplitude
            }
        }
    }

    private fun flatten(frames: List<FloatArray>): FloatArray {
        val total = frames.sumOf { it.size }
        val out = FloatArray(total)
        var cursor = 0
        for (frame in frames) {
            System.arraycopy(frame, 0, out, cursor, frame.size)
            cursor += frame.size
        }
        return out
    }

    private fun feedEndpointer(
        endpointer: SpeechEndpointer,
        frames: List<FloatArray>,
        startMs: Long = 0L,
    ): List<EndpointerFrameResult> {
        var cursor = startMs
        val results = ArrayList<EndpointerFrameResult>(frames.size)
        for (frame in frames) {
            results.add(endpointer.processFrame(frame, cursor))
            cursor += frame.size * 1000L / endpointer.config.sampleRateHz
        }
        return results
    }

    private fun feedEngine(
        engine: OfflineWhisperSttEngine,
        frames: List<FloatArray>,
        sampleRateHz: Int = STT_SAMPLE_RATE_HZ,
        startMs: Long = 0L,
    ): List<SttTranscriptSegment> {
        var cursor = startMs
        val segments = ArrayList<SttTranscriptSegment>()
        for (frame in frames) {
            segments.addAll(engine.feedPcmFrame(frame, sampleRateHz, cursor))
            cursor += frame.size * 1000L / sampleRateHz
        }
        return segments
    }

    private fun speechUtteranceFrames(
        preRollSilence: Int = 15,
        speech: Int = 30,
        tailSilence: Int = 30,
        frameSize: Int = STT_FRAME_SAMPLES,
        sampleRateHz: Int = STT_SAMPLE_RATE_HZ,
    ): List<FloatArray> =
        silenceFrames(preRollSilence, frameSize) +
            sineFrames(speech, sampleRateHz = sampleRateHz, frameSize = frameSize) +
            silenceFrames(tailSilence, frameSize)

    // ────────────────────────── Whisper model tiers ────────────────────────

    @Test
    fun whisperModelTierExposesSizesLatenciesAndStreamingFlags() {
        assertEquals(39, WhisperModelTier.TINY_Q5.sizeMb)
        assertEquals(45, WhisperModelTier.TINY_Q5.latencyMs)
        assertFalse(WhisperModelTier.TINY_Q5.streaming)
        assertFalse(WhisperModelTier.TINY_Q5.isStreaming)

        assertEquals(74, WhisperModelTier.BASE_Q5.sizeMb)
        assertEquals(85, WhisperModelTier.BASE_Q5.latencyMs)
        assertFalse(WhisperModelTier.BASE_Q5.streaming)

        assertEquals(190, WhisperModelTier.SMALL_Q5.sizeMb)
        assertEquals(180, WhisperModelTier.SMALL_Q5.latencyMs)
        assertFalse(WhisperModelTier.SMALL_Q5.streaming)

        assertEquals(65, WhisperModelTier.SHERPA_TRANSDUCER_STREAMING.sizeMb)
        assertEquals(22, WhisperModelTier.SHERPA_TRANSDUCER_STREAMING.latencyMs)
        assertTrue(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING.streaming)
        assertTrue(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING.isStreaming)

        assertEquals(4, WhisperModelTier.entries.size)
        for (tier in WhisperModelTier.entries) {
            assertEquals(tier.sizeMb, tier.modelSizeMb)
            assertEquals(tier.latencyMs, tier.estimatedLatencyMs)
            assertTrue(tier.displayName.isNotBlank())
            assertTrue(tier.supportsNpu)
        }
        assertTrue(WhisperModelTier.TARGET_ACCELERATOR.contains("NPU"))
        assertTrue(WhisperModelTier.TARGET_ACCELERATOR.contains("ARM64"))
    }

    @Test
    fun whisperModelTierSerializesRoundTripAndResolvesNames() {
        val json = Json
        for (tier in WhisperModelTier.entries) {
            val encoded = json.encodeToString(tier)
            assertEquals("\"${tier.name}\"", encoded)
            assertEquals(tier, json.decodeFromString<WhisperModelTier>(encoded))
            assertEquals(tier, WhisperModelTier.fromName(tier.name.lowercase()))
        }
        assertEquals(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING, WhisperModelTier.fromName("sherpa-transducer-streaming"))
        assertEquals(WhisperModelTier.TINY_Q5, WhisperModelTier.fromName(" tiny q5 "))
        assertNull(WhisperModelTier.fromName("unknown"))
        assertNull(WhisperModelTier.fromName(null))
    }

    @Test
    fun whisperModelTierBestFitWithinBudget() {
        assertEquals(WhisperModelTier.TINY_Q5, WhisperModelTier.bestFitWithin(0))
        assertEquals(WhisperModelTier.TINY_Q5, WhisperModelTier.bestFitWithin(50))
        assertEquals(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING, WhisperModelTier.bestFitWithin(70))
        assertEquals(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING, WhisperModelTier.bestFitWithin(500))
    }

    // ───────────────────────── Endpointer config ───────────────────────────

    @Test
    fun endpointerConfigDefaultsMatchVoiceCommandProfile() {
        val config = EndpointerConfig()
        assertEquals(16_000, config.sampleRateHz)
        assertEquals(320, config.frameSamples)
        assertEquals(20L, config.frameDurationMs)
        assertEquals(120, config.minSpeechMs)
        assertEquals(550, config.endpointSilenceMs)
        assertEquals(300, config.preRollMs)
        assertEquals(30_000, config.maxUtteranceMs)
        assertEquals(1_920, config.minSpeechSamples)
        assertEquals(8_800, config.endpointSilenceSamples)
        assertEquals(4_800, config.preRollSamples)
        assertEquals(480_000, config.maxUtteranceSamples)
        assertEquals(28, (config.endpointSilenceSamples + 319) / 320)
    }

    @Test
    fun endpointerConfigModesFastVsLongDictation() {
        val fast = EndpointerConfig.fastCommand()
        val conversation = EndpointerConfig.forMode(EndpointingMode.CONVERSATION)
        val dictation = EndpointerConfig.longDictation()

        assertTrue(fast.endpointSilenceMs < conversation.endpointSilenceMs)
        assertTrue(dictation.endpointSilenceMs > conversation.endpointSilenceMs)
        assertEquals(300, fast.endpointSilenceMs)
        assertEquals(550, conversation.endpointSilenceMs)
        assertEquals(1_100, dictation.endpointSilenceMs)
        assertEquals(EndpointerConfig.fastCommand(), EndpointerConfig.forMode(EndpointingMode.FAST_COMMAND))
        assertEquals(EndpointerConfig.longDictation(), EndpointerConfig.forMode(EndpointingMode.LONG_DICTATION))
        assertEquals(700, EndpointerConfig().withEndpointSilenceMs(700).endpointSilenceMs)
    }

    @Test
    fun endpointerConfigValidatesBounds() {
        assertEquals(700, EndpointerConfig().withEndpointSilenceMs(700).endpointSilenceMs)
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(sampleRateHz = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(frameSamples = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(minSpeechMs = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(endpointSilenceMs = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(preRollMs = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(maxUtteranceMs = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(energyThreshold = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(maxZeroCrossingRate = 1.2f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(noiseFloorMultiplier = 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig(initialNoiseFloor = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointerConfig().withEndpointSilenceMs(0)
        }
    }

    // ──────────────────────────── Audio resampler ──────────────────────────

    @Test
    fun audioResamplerPassesThrough16kAsCopy() {
        val input = floatArrayOf(0.1f, -0.2f, 0.3f, -0.4f)
        val output = AudioResampler16k.resample(input, 16_000)
        assertArrayEquals(input, output, 0f)
        assertFalse(input === output)
        assertArrayEquals(input, AudioResampler16k.resampleTo16k(input, 16_000), 0f)
    }

    @Test
    fun audioResamplerDownsamples48kTo16kPreservingSpeechTone() {
        val tone = sineSamples(9_600, amplitude = 0.25f, frequencyHz = 440.0, sampleRateHz = 48_000)
        val output = AudioResampler16k.resample(tone, 48_000)
        assertEquals(3_200, output.size)
        val inputRms = SpeechEndpointer.computeRms(tone.copyOfRange(1_000, 9_000))
        val outputRms = SpeechEndpointer.computeRms(output.copyOfRange(350, 3_000))
        assertEquals(inputRms, outputRms, 0.015f)
        assertTrue(outputRms > 0.15f)
    }

    @Test
    fun audioResamplerDownsamples24kTo16k() {
        val tone = sineSamples(9_600, amplitude = 0.25f, frequencyHz = 440.0, sampleRateHz = 24_000)
        val output = AudioResampler16k.resample(tone, 24_000)
        assertEquals(6_400, output.size)
        val inputRms = SpeechEndpointer.computeRms(tone.copyOfRange(1_000, 9_000))
        val outputRms = SpeechEndpointer.computeRms(output.copyOfRange(700, 6_000))
        assertEquals(inputRms, outputRms, 0.015f)
    }

    @Test
    fun audioResamplerAntiAliasAttenuatesHighFrequencyFoldedTone() {
        val highTone = sineSamples(48_000, amplitude = 0.5f, frequencyHz = 12_000.0, sampleRateHz = 48_000)
        val output = AudioResampler16k.resample(highTone, 48_000)
        assertEquals(16_000, output.size)
        val outputRms = SpeechEndpointer.computeRms(output.copyOfRange(200, 15_500))
        val inputRms = SpeechEndpointer.computeRms(highTone.copyOfRange(600, 46_500))
        assertTrue("output rms=$outputRms input rms=$inputRms", outputRms < inputRms * 0.05f)

        val passband = sineSamples(48_000, amplitude = 0.5f, frequencyHz = 1_000.0, sampleRateHz = 48_000)
        val passOutput = AudioResampler16k.resample(passband, 48_000)
        val passRms = SpeechEndpointer.computeRms(passOutput.copyOfRange(200, 15_500))
        assertTrue(passRms > 0.3f)
        val coeffs = AudioResampler16k.lowPassCoefficients(48_000, 16_000)
        assertEquals(63, coeffs.size)
        assertEquals(1f, coeffs.sum(), 0.001f)
    }

    @Test
    fun audioResamplerUpsamplesAndHandlesEdgeInputs() {
        val tone = sineSamples(1_600, amplitude = 0.4f, frequencyHz = 300.0, sampleRateHz = 8_000)
        val output = AudioResampler16k.resample(tone, 8_000)
        assertEquals(3_200, output.size)
        assertTrue(SpeechEndpointer.computeRms(output.copyOfRange(100, 3_100)) > 0.2f)

        assertEquals(0, AudioResampler16k.resample(FloatArray(0), 48_000).size)
        assertEquals(1, AudioResampler16k.resample(floatArrayOf(0.5f), 48_000).size)
        assertTrue(
            AudioResampler16k.resample(floatArrayOf(0.5f, -0.5f), 48_000).isNotEmpty(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            AudioResampler16k.resample(floatArrayOf(0.1f), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioResampler16k.resample(floatArrayOf(0.1f), 16_000, 0)
        }
    }

    @Test
    fun audioResamplerPcm16ConvenienceResamplesTo16k() {
        val shortTone = ShortArray(9_600) { index ->
            (16_000.0 * sin(2.0 * PI * 500.0 * index / 48_000.0)).toInt().toShort()
        }
        val output = AudioResampler16k.resamplePcm16(shortTone, 48_000)
        assertEquals(3_200, output.size)
        assertTrue(SpeechEndpointer.computeRms(output) > 0.15f)
        assertTrue(SpeechEndpointer.computeRms(output) < 0.6f)
        assertEquals(0, AudioResampler16k.resamplePcm16(ShortArray(0), 48_000).size)
    }

    // ─────────────────────────── Speech endpointer ─────────────────────────

    @Test
    fun speechEndpointerSilenceStaysIdleWithTelemetry() {
        val endpointer = SpeechEndpointer()
        val results = feedEndpointer(endpointer, silenceFrames(10))
        assertTrue(results.all { !it.isSpeech && !it.speechStarted && it.utterance == null })
        assertTrue(results.all { it.state == EndpointerState.IDLE && it.reason == null })
        assertTrue(results.all { it.rms == 0f && it.zeroCrossingRate == 0f })
        assertFalse(endpointer.isSpeaking)
        assertFalse(endpointer.isCandidatePending)
        assertNull(endpointer.flush())
        assertEquals(endpointer.noiseFloor, results.last().noiseFloor, 0f)
        assertTrue(results.last().noiseFloor < EndpointerConfig().initialNoiseFloor)
    }

    @Test
    fun speechEndpointerRequiresMinSpeechBeforeOnset() {
        val endpointer = SpeechEndpointer()
        val results = feedEndpointer(endpointer, sineFrames(8))
        val onsetIndices = results.withIndex().filter { it.value.speechStarted }.map { it.index }
        assertEquals(listOf(5), onsetIndices)
        assertEquals(EndpointerState.IDLE, results[4].state)
        assertTrue(results[4].isSpeech)
        assertEquals(EndpointerState.SPEECH, results[5].state)
        assertTrue(endpointer.isSpeaking)
        assertTrue(results[5].isSpeech)
        assertFalse(results[6].speechStarted)
        assertFalse(results[7].speechStarted)
        assertTrue(results.all { it.utterance == null })
    }

    @Test
    fun speechEndpointerDiscardsSubMinimumBlipWithoutOnset() {
        val endpointer = SpeechEndpointer()
        val results = feedEndpointer(endpointer, sineFrames(5) + silenceFrames(10))
        assertTrue(results.none { it.speechStarted })
        assertTrue(results.none { it.utterance != null })
        assertFalse(endpointer.isSpeaking)
        assertFalse(endpointer.isCandidatePending)
        assertEquals(EndpointerState.IDLE, endpointer.state)
        assertTrue(results.all { it.state == EndpointerState.IDLE })

        // A real utterance afterwards still works.
        val speech = feedEndpointer(endpointer, sineFrames(6, startFrame = 20), 600L)
        assertTrue(speech.last().speechStarted)
        assertEquals(EndpointerState.SPEECH, endpointer.state)
    }

    @Test
    fun speechEndpointerCapturesFull300msPreRoll() {
        val config = EndpointerConfig()
        val endpointer = SpeechEndpointer(config)
        val markerFrames = List(20) { index -> markerFrame((index + 1) * 0.0001f) }
        val preResults = feedEndpointer(endpointer, markerFrames)
        assertTrue(preResults.all { !it.isSpeech && it.utterance == null })

        val speech = sineFrames(6)
        val speechResults = feedEndpointer(endpointer, speech, 400L)
        assertEquals(5, speechResults.indexOfFirst { it.speechStarted })
        val tailResults = feedEndpointer(endpointer, silenceFrames(30), 520L)
        val utterance = tailResults.mapNotNull { it.utterance }.single()

        assertEquals(EndpointReason.TRAILING_SILENCE, utterance.reason)
        assertEquals(4_800, utterance.preRollSamples)
        assertEquals(config.preRollSamples, utterance.preRollSamples)
        assertEquals(6_720, utterance.sampleCount)
        assertEquals(100L, utterance.startMs)
        assertEquals(400L, utterance.speechStartMs)
        assertEquals(520L, utterance.endMs)
        assertEquals(420L, utterance.durationMs)

        val expectedPreRoll = flatten(markerFrames.takeLast(15))
        assertArrayEquals(expectedPreRoll, utterance.samples.copyOfRange(0, 4_800), 0.000001f)
        assertArrayEquals(flatten(speech), utterance.samples.copyOfRange(4_800, 6_720), 0.000001f)
    }

    @Test
    fun speechEndpointerPreRollWhenStreamShorterThan300ms() {
        val endpointer = SpeechEndpointer()
        val markers = List(4) { index -> markerFrame(0.0015f + index * 0.0001f) }
        feedEndpointer(endpointer, markers)
        val speech = sineFrames(6)
        val onset = feedEndpointer(endpointer, speech, 80L)
        assertTrue(onset.last().speechStarted)
        val tail = feedEndpointer(endpointer, silenceFrames(30), 200L)
        val utterance = tail.mapNotNull { it.utterance }.single()
        assertEquals(1_280, utterance.preRollSamples)
        assertEquals(1_280 + 1_920, utterance.sampleCount)
        assertEquals(0L, utterance.startMs)
        assertEquals(80L, utterance.speechStartMs)
        assertEquals(200L, utterance.endMs)
        assertArrayEquals(flatten(markers), utterance.samples.copyOfRange(0, 1_280), 0.000001f)
    }

    @Test
    fun speechEndpointerEndpointsAfter550msTrailingSilence() {
        val endpointer = SpeechEndpointer()
        val onset = feedEndpointer(endpointer, sineFrames(6))
        assertTrue(onset.last().speechStarted)
        val tail = feedEndpointer(endpointer, silenceFrames(30), 120L)
        assertTrue(tail.take(27).all { it.utterance == null && it.state == EndpointerState.SPEECH })
        val endpointResult = tail[27]
        assertEquals(EndpointerState.IDLE, endpointResult.state)
        assertEquals(EndpointReason.TRAILING_SILENCE, endpointResult.reason)
        val utterance = endpointResult.utterance
        assertNotNull(utterance)
        assertTrue(utterance!!.durationMs > 0L)
        assertEquals(1_920, utterance.sampleCount)
        assertEquals(0L, utterance.startMs)
        assertEquals(120L, utterance.endMs)
        assertEquals(120L, utterance.durationMs)
        assertEquals(EndpointReason.TRAILING_SILENCE, utterance.reason)
        assertFalse(endpointer.isSpeaking)
    }

    @Test
    fun speechEndpointerFastCommandVsLongDictationEndpointFrames() {
        val fast = SpeechEndpointer(EndpointerConfig().withEndpointSilenceMs(300))
        val long = SpeechEndpointer(EndpointerConfig().withEndpointSilenceMs(1_100))
        feedEndpointer(fast, sineFrames(6))
        feedEndpointer(long, sineFrames(6))
        val fastTail = feedEndpointer(fast, silenceFrames(60), 120L)
        val longTail = feedEndpointer(long, silenceFrames(60), 120L)
        val fastIndex = fastTail.indexOfFirst { it.utterance != null }
        val longIndex = longTail.indexOfFirst { it.utterance != null }
        assertEquals(14, fastIndex) // 15 frames = 300 ms
        assertEquals(54, longIndex) // 55 frames = 1100 ms
        assertEquals(EndpointReason.TRAILING_SILENCE, fastTail[fastIndex].utterance!!.reason)
        assertEquals(EndpointReason.TRAILING_SILENCE, longTail[longIndex].utterance!!.reason)
    }

    @Test
    fun speechEndpointerBriefPauseResetsTrailingSilence() {
        val endpointer = SpeechEndpointer()
        feedEndpointer(endpointer, sineFrames(6))
        val pause = feedEndpointer(endpointer, silenceFrames(10), 120L)
        assertTrue(pause.none { it.utterance != null })
        val moreSpeech = feedEndpointer(endpointer, sineFrames(5, startFrame = 30), 320L)
        assertTrue(moreSpeech.none { it.utterance != null })
        val tail = feedEndpointer(endpointer, silenceFrames(30), 420L)
        assertTrue(tail.take(27).none { it.utterance != null })
        val utterance = tail[27].utterance
        assertNotNull(utterance)
        assertEquals(21 * 320, utterance!!.sampleCount)
        assertEquals(420L, utterance.endMs)
        assertEquals(420L, utterance.durationMs)
        assertEquals(EndpointReason.TRAILING_SILENCE, utterance.reason)
    }

    @Test
    fun speechEndpointerCustomShortMaxUtteranceCap() {
        val config = EndpointerConfig(
            maxUtteranceMs = 500,
            preRollMs = 300,
            minSpeechMs = 120,
        )
        val endpointer = SpeechEndpointer(config)
        feedEndpointer(endpointer, silenceFrames(20))
        val speech = feedEndpointer(endpointer, sineFrames(10), 400L)
        val utterance = speech.mapNotNull { it.utterance }.single()
        assertEquals(EndpointReason.MAX_UTTERANCE_DURATION, utterance.reason)
        assertEquals(8_000, utterance.sampleCount)
        assertEquals(4_800, utterance.preRollSamples)
        assertEquals(500L, utterance.durationMs)
        assertTrue(speech.single { it.utterance != null }.reason == EndpointReason.MAX_UTTERANCE_DURATION)
        assertFalse(endpointer.isSpeaking)
    }

    @Test
    fun speechEndpointerDefault30SecondUtteranceCap() {
        val config = EndpointerConfig()
        val endpointer = SpeechEndpointer(config)
        var time = 0L
        var emittedEnergy: EndpointerUtterance? = null
        var emittedIndex = -1
        for (index in 0 until 1_520) {
            val frame = sineFrame(startSample = index.toLong() * 320)
            val result = endpointer.processFrame(frame, time)
            time += 20L
            if (result.utterance != null) {
                emittedEnergy = result.utterance
                emittedIndex = index
                break
            }
        }
        assertNotNull(emittedEnergy)
        assertEquals(1_499, emittedIndex)
        assertEquals(480_000, emittedEnergy!!.sampleCount)
        assertEquals(EndpointReason.MAX_UTTERANCE_DURATION, emittedEnergy.reason)
        assertEquals(30_000L, emittedEnergy.durationMs)
        assertTrue(emittedEnergy.durationMs <= config.maxUtteranceMs)
    }

    @Test
    fun speechEndpointerFlushFinalizesActiveUtteranceAndDropsCandidates() {
        val endpointer = SpeechEndpointer()
        feedEndpointer(endpointer, sineFrames(6))
        val trailing = feedEndpointer(endpointer, silenceFrames(10), 120L)
        assertTrue(trailing.none { it.utterance != null })
        val flushed = endpointer.flush()
        assertNotNull(flushed)
        assertEquals(EndpointReason.FLUSH, flushed!!.reason)
        assertEquals(1_920, flushed.sampleCount)
        assertEquals(120L, flushed.endMs)
        assertEquals(120L, flushed.durationMs)
        assertFalse(endpointer.isSpeaking)
        assertNull(endpointer.flush())

        val pending = SpeechEndpointer()
        feedEndpointer(pending, sineFrames(3))
        assertTrue(pending.isCandidatePending)
        assertNull(pending.flush())
        assertFalse(pending.isCandidatePending)
        val onset = feedEndpointer(pending, sineFrames(6), 500L)
        assertTrue(onset.last().speechStarted)
    }

    @Test
    fun speechEndpointerResetClearsStateAndNoiseFloor() {
        val config = EndpointerConfig()
        val endpointer = SpeechEndpointer(config)
        feedEndpointer(endpointer, sineFrames(6))
        feedEndpointer(endpointer, silenceFrames(3), 120L)
        assertTrue(endpointer.isSpeaking)
        assertTrue(endpointer.currentUtteranceSamples().isNotEmpty())

        endpointer.reset()
        assertFalse(endpointer.isSpeaking)
        assertFalse(endpointer.isCandidatePending)
        assertTrue(endpointer.currentUtteranceSamples().isEmpty())
        assertNull(endpointer.currentCaptureStartMs())
        assertNull(endpointer.currentSpeechStartMs())
        assertEquals(config.initialNoiseFloor, endpointer.noiseFloor, 0.00001f)
        assertNull(endpointer.flush())

        val fresh = feedEndpointer(endpointer, sineFrames(6), 1_000L)
        assertEquals(5, fresh.indexOfFirst { it.speechStarted })
    }

    @Test
    fun speechEndpointerRejectsHighZcrNoiseAndAlternatingSignal() {
        val endpointer = SpeechEndpointer()
        val noiseResults = feedEndpointer(endpointer, noiseFrames(40, 0.3f))
        assertTrue(noiseResults.all { !it.isSpeech && !it.speechStarted && it.utterance == null })
        assertTrue(noiseResults.all { it.zeroCrossingRate > 0.40f })

        val alternating = List(10) {
            FloatArray(320) { index -> if (index % 2 == 0) 0.3f else -0.3f }
        }
        val alternatingResults = feedEndpointer(endpointer, alternating, 1_000L)
        assertTrue(alternatingResults.all { !it.isSpeech && !it.speechStarted })
        assertTrue(alternatingResults.all { it.zeroCrossingRate == 1f })
        assertEquals(EndpointerState.IDLE, endpointer.state)

        val tone = endpointer.processFrame(sineFrame(), 2_000L)
        assertTrue(tone.isSpeech)
        assertTrue(tone.rms > 0.15f)
        assertTrue(tone.zeroCrossingRate < 0.1f)
    }

    @Test
    fun speechEndpointerAdaptiveNoiseFloorRaisesThreshold() {
        val config = EndpointerConfig()
        val endpointer = SpeechEndpointer(config)
        val background = feedEndpointer(endpointer, sineFrames(200, amplitude = 0.01f))
        assertTrue(background.all { !it.isSpeech && !it.speechStarted })
        assertTrue(endpointer.noiseFloor > 0.006f)
        val raisedThreshold = maxOf(config.energyThreshold, endpointer.noiseFloor * config.noiseFloorMultiplier)
        assertTrue(raisedThreshold > 0.02f)

        val moderate = feedEndpointer(endpointer, sineFrames(30, amplitude = 0.02f, startFrame = 300), 4_000L)
        assertTrue(moderate.all { !it.isSpeech && !it.speechStarted })
        assertEquals(EndpointerState.IDLE, endpointer.state)

        val loud = feedEndpointer(
            endpointer,
            sineFrames(6, amplitude = 0.1f, startFrame = 400),
            4_600L,
        )
        assertTrue(loud.last().speechStarted)
        assertTrue(loud.last().rms > raisedThreshold)
    }

    @Test
    fun speechEndpointerTimestampsIncludePreRollAndSpeechOnset() {
        val endpointer = SpeechEndpointer()
        val pre = feedEndpointer(endpointer, silenceFrames(20), 1_000L)
        assertTrue(pre.none { it.speechStarted })
        val speech = feedEndpointer(endpointer, sineFrames(6), 1_400L)
        assertEquals(5, speech.indexOfFirst { it.speechStarted })
        assertEquals(1_500L, speech[5].timestampMs)
        val tail = feedEndpointer(endpointer, silenceFrames(30), 1_520L)
        val utterance = tail.mapNotNull { it.utterance }.single()
        assertEquals(1_100L, utterance.startMs)
        assertEquals(1_400L, utterance.speechStartMs)
        assertEquals(1_520L, utterance.endMs)
        assertEquals(420L, utterance.durationMs)
        assertEquals(2_120L, endpointer.currentEndMs)
    }

    @Test
    fun speechEndpointerCurrentUtteranceSnapshotGrowsAndClears() {
        val endpointer = SpeechEndpointer(EndpointerConfig(preRollMs = 0))
        feedEndpointer(endpointer, sineFrames(6))
        assertTrue(endpointer.isSpeaking)
        assertEquals(1_920, endpointer.currentUtteranceSamples().size)
        assertEquals(0L, endpointer.currentCaptureStartMs())
        assertEquals(0L, endpointer.currentSpeechStartMs())
        assertEquals(120L, endpointer.currentEndMs)

        feedEndpointer(endpointer, sineFrames(3, startFrame = 6), 120L)
        assertEquals(2_880, endpointer.currentUtteranceSamples().size)
        assertEquals(180L, endpointer.currentEndMs)

        val tail = feedEndpointer(endpointer, silenceFrames(28), 180L)
        assertNotNull(tail.last().utterance)
        assertTrue(endpointer.currentUtteranceSamples().isEmpty())
        assertNull(endpointer.currentCaptureStartMs())
        assertNull(endpointer.currentSpeechStartMs())
    }

    @Test
    fun speechEndpointerProcessesTenMillisecondFrames() {
        val config = EndpointerConfig(frameSamples = 160, preRollMs = 300, minSpeechMs = 120)
        val endpointer = SpeechEndpointer(config)
        val shortFrames = sineFrames(12, frameSize = 160)
        val eleven = feedEndpointer(endpointer, shortFrames.take(11))
        assertTrue(eleven.none { it.speechStarted })
        val twelfth = endpointer.processFrame(shortFrames.last(), 110L)
        assertTrue(twelfth.speechStarted)
        assertEquals(EndpointerState.SPEECH, twelfth.state)
        val tail = feedEndpointer(endpointer, List(60) { FloatArray(160) }, 120L)
        val endpointIndex = tail.indexOfFirst { it.utterance != null }
        assertEquals(54, endpointIndex) // 55 * 10 ms = 550 ms
        val utterance = tail[endpointIndex].utterance!!
        assertEquals(EndpointReason.TRAILING_SILENCE, utterance.reason)
        assertEquals(1_920, utterance.sampleCount)
        assertEquals(120L, utterance.durationMs)
    }

    @Test
    fun speechEndpointerEmptyFrameIsNoOp() {
        val endpointer = SpeechEndpointer()
        val before = endpointer.noiseFloor
        val result = endpointer.processFrame(FloatArray(0), 123L)
        assertEquals(123L, result.timestampMs)
        assertFalse(result.isSpeech)
        assertFalse(result.speechStarted)
        assertNull(result.utterance)
        assertEquals(EndpointerState.IDLE, result.state)
        assertEquals(before, endpointer.noiseFloor, 0f)
        assertFalse(endpointer.isSpeaking)
    }

    // ───────────────────── Language ID + confidence ────────────────────────

    @Test
    fun languageIdentifierSupportsAllNineNeuTtsLanguages() {
        val expected = listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")
        assertEquals(expected, OfflineLanguageIdentifier.SUPPORTED_LANGUAGES)
        for (language in expected) {
            assertTrue(language, OfflineLanguageIdentifier.isSupported(language))
            assertEquals(language, OfflineLanguageIdentifier.normalizeLanguageTag(language))
            val result = OfflineLanguageIdentifier.identify("", language)
            assertEquals(language, result.language)
            assertTrue(result.confidence in 0f..1f)
            assertFalse(result.alternatives.containsKey(language))
            assertTrue(HeuristicOfflineSttDecoderBackend.tokensFor(language).isNotEmpty())
        }
    }

    @Test
    fun languageIdentifierNormalizesBcp47Tags() {
        assertEquals("en", OfflineLanguageIdentifier.normalizeLanguageTag("en-US"))
        assertEquals("en", OfflineLanguageIdentifier.normalizeLanguageTag("en_GB"))
        assertEquals("de", OfflineLanguageIdentifier.normalizeLanguageTag("de-DE"))
        assertEquals("es", OfflineLanguageIdentifier.normalizeLanguageTag("es-ES"))
        assertEquals("fr", OfflineLanguageIdentifier.normalizeLanguageTag("fr-FR"))
        assertEquals("it", OfflineLanguageIdentifier.normalizeLanguageTag("it-IT"))
        assertEquals("ja", OfflineLanguageIdentifier.normalizeLanguageTag("ja-JP"))
        assertEquals("ko", OfflineLanguageIdentifier.normalizeLanguageTag("ko-KR"))
        assertEquals("pt", OfflineLanguageIdentifier.normalizeLanguageTag("pt-BR"))
        assertEquals("zh", OfflineLanguageIdentifier.normalizeLanguageTag("zh-CN"))
        assertEquals("zh", OfflineLanguageIdentifier.normalizeLanguageTag("zh-Hans-CN"))
        assertEquals("zh", OfflineLanguageIdentifier.normalizeLanguageTag(" ZH_tw "))
        assertNull(OfflineLanguageIdentifier.normalizeLanguageTag("ru-RU"))
        assertNull(OfflineLanguageIdentifier.normalizeLanguageTag(""))
        assertNull(OfflineLanguageIdentifier.normalizeLanguageTag(null))
        assertFalse(OfflineLanguageIdentifier.isSupported("ru"))
        assertFalse(OfflineLanguageIdentifier.isSupported(null))
    }

    @Test
    fun languageIdentifierDetectsScriptsAndDiacritics() {
        val ja = OfflineLanguageIdentifier.identify("こんにちは世界")
        assertEquals("ja", ja.language)
        assertTrue(ja.confidence > 0.9f)
        assertEquals("ko", OfflineLanguageIdentifier.identify("안녕하세요 오라").language)
        assertEquals("zh", OfflineLanguageIdentifier.identify("你好奥拉").language)

        assertEquals("de", OfflineLanguageIdentifier.identify("hallo, ich bin bereit").language)
        assertEquals("es", OfflineLanguageIdentifier.identify("hola, ¿cómo estás?").language)
        assertEquals("pt", OfflineLanguageIdentifier.identify("obrigado, voce").language)
        assertEquals("fr", OfflineLanguageIdentifier.identify("bonjour, merci").language)
        assertEquals("it", OfflineLanguageIdentifier.identify("ciao, grazie mille").language)
        assertEquals("en", OfflineLanguageIdentifier.identify("hello, please continue").language)

        assertEquals("de", OfflineLanguageIdentifier.identify("Straße").language)
        assertEquals("es", OfflineLanguageIdentifier.identify("mañana").language)
        assertEquals("pt", OfflineLanguageIdentifier.identify("coração").language)
        assertEquals("fr", OfflineLanguageIdentifier.identify("garçon").language)
    }

    @Test
    fun languageIdentifierDefaultsAndHandlesHintVsText() {
        val fallback = OfflineLanguageIdentifier.identify("", null)
        assertEquals("en", fallback.language)
        assertEquals(0.55f, fallback.confidence, 0.01f)
        assertTrue(fallback.alternatives.isNotEmpty())
        assertEquals("en", OfflineLanguageIdentifier.detectLanguage("..."))

        val hinted = OfflineLanguageIdentifier.identify("", "it")
        assertEquals("it", hinted.language)
        assertTrue(hinted.confidence > 0.8f)

        val scriptOverridesHint = OfflineLanguageIdentifier.identify("こんにちは", "en")
        assertEquals("ja", scriptOverridesHint.language)
        assertTrue(scriptOverridesHint.confidence > 0.9f)
        assertTrue(scriptOverridesHint.alternatives.containsKey("en"))

        val weakTextKeepsHint = OfflineLanguageIdentifier.identify("hello world", "de")
        assertEquals("de", weakTextKeepsHint.language)

        val strongTextOverridesHint = OfflineLanguageIdentifier.identify("hello aura voice ready please", "de")
        assertEquals("en", strongTextOverridesHint.language)
    }

    @Test
    fun confidenceScorerRangesAndMonotonicFactors() {
        assertEquals(0f, SttConfidenceScorer.score(0, 0.2f, 0.1f, true, WhisperModelTier.BASE_Q5), 0f)
        assertEquals(0f, SttConfidenceScorer.score(1_000, 0f, 0.1f, true, WhisperModelTier.BASE_Q5), 0f)
        assertEquals(0f, SttConfidenceScorer.score(10, 1e-6f, 0.1f, true, WhisperModelTier.BASE_Q5), 0f)

        val partial = SttConfidenceScorer.score(500, 0.15f, 0.15f, false, WhisperModelTier.BASE_Q5)
        val final = SttConfidenceScorer.score(500, 0.15f, 0.15f, true, WhisperModelTier.BASE_Q5)
        assertTrue(partial in 0f..1f)
        assertTrue(final in 0f..1f)
        assertTrue(final > partial)

        val short = SttConfidenceScorer.score(200, 0.15f, 0.15f, true, WhisperModelTier.BASE_Q5)
        val long = SttConfidenceScorer.score(1_200, 0.15f, 0.15f, true, WhisperModelTier.BASE_Q5)
        assertTrue(long > short)

        val quiet = SttConfidenceScorer.score(500, 0.03f, 0.15f, true, WhisperModelTier.BASE_Q5)
        val loud = SttConfidenceScorer.score(500, 0.25f, 0.15f, true, WhisperModelTier.BASE_Q5)
        assertTrue(loud > quiet)

        val tiny = SttConfidenceScorer.score(1_000, 0.15f, 0.15f, true, WhisperModelTier.TINY_Q5)
        val base = SttConfidenceScorer.score(1_000, 0.15f, 0.15f, true, WhisperModelTier.BASE_Q5)
        val small = SttConfidenceScorer.score(1_000, 0.15f, 0.15f, true, WhisperModelTier.SMALL_Q5)
        assertTrue(small > base)
        assertTrue(base > tiny)

        val centeredZcr = SttConfidenceScorer.score(1_000, 0.15f, 0.17f, true, WhisperModelTier.BASE_Q5)
        val edgeZcr = SttConfidenceScorer.score(1_000, 0.15f, 0.35f, true, WhisperModelTier.BASE_Q5)
        assertTrue(centeredZcr > edgeZcr)

        val active = SttConfidenceScorer.score(
            1_000, 0.15f, 0.15f, true, WhisperModelTier.BASE_Q5, activeRatio = 1f,
        )
        val sparse = SttConfidenceScorer.score(
            1_000, 0.15f, 0.15f, true, WhisperModelTier.BASE_Q5, activeRatio = 0.2f,
        )
        assertTrue(active > sparse)

        assertEquals(
            0.99f,
            SttConfidenceScorer.score(10_000, 10f, 0.17f, true, WhisperModelTier.SMALL_Q5, 1f),
            0.0001f,
        )
        val lowExtreme = SttConfidenceScorer.score(1, 0.0001f, 1f, false, WhisperModelTier.TINY_Q5, 0f)
        assertTrue(lowExtreme >= 0.02f && lowExtreme <= 0.30f)
    }

    // ──────────────────────── Heuristic local backend ──────────────────────

    @Test
    fun heuristicBackendAnalyzesAudioFeatures() {
        val tone = sineSamples(16_000, amplitude = 0.25f, frequencyHz = 220.0)
        val features = HeuristicOfflineSttDecoderBackend.analyze(tone, 16_000)
        assertEquals(16_000, features.sampleCount)
        assertEquals(1_000L, features.durationMs)
        assertEquals(0.1768f, features.rms, 0.005f)
        assertEquals(0.0275f, features.zeroCrossingRate, 0.01f)
        assertEquals(50, features.totalFrameCount)
        assertEquals(50, features.activeFrameCount)
        assertEquals(1f, features.activeFrameRatio, 0.0001f)

        val silent = HeuristicOfflineSttDecoderBackend.analyze(FloatArray(3_200), 16_000)
        assertEquals(200L, silent.durationMs)
        assertEquals(0f, silent.rms, 0f)
        assertEquals(0, silent.activeFrameCount)
        assertEquals(10, silent.totalFrameCount)
        assertEquals(0f, silent.activeFrameRatio, 0f)

        val empty = HeuristicOfflineSttDecoderBackend.analyze(FloatArray(0), 16_000)
        assertEquals(0, empty.sampleCount)
        assertEquals(0L, empty.durationMs)
        assertEquals(0, empty.totalFrameCount)
        assertEquals(0f, empty.activeFrameRatio, 0f)

        assertThrows(IllegalArgumentException::class.java) {
            HeuristicOfflineSttDecoderBackend.analyze(FloatArray(10), 0)
        }
    }

    @Test
    fun heuristicBackendDeterministicTranscriptsAcrossNineLanguages() {
        val backend = HeuristicOfflineSttDecoderBackend(latencyOverrideMs = 17L)
        assertEquals("heuristic-local-v1", backend.name)
        val speech = sineSamples(6_400, amplitude = 0.25f, frequencyHz = 220.0) // 400 ms
        for (language in OfflineLanguageIdentifier.SUPPORTED_LANGUAGES) {
            val request = SttDecodeRequest(
                samples = speech,
                sampleRateHz = 16_000,
                languageHint = language,
                isFinal = true,
                tier = WhisperModelTier.BASE_Q5,
                startMs = 0L,
                endMs = 400L,
            )
            val first = backend.decode(request)
            val second = backend.decode(request)
            assertEquals(first, second)
            assertEquals(language, first.language)
            assertEquals(17L, first.decodeLatencyMs)
            assertTrue(first.text.isNotBlank())
            assertTrue(first.confidence > 0.4f)
            val tokens = HeuristicOfflineSttDecoderBackend.tokensFor(language)
            val separator = if (language == "ja" || language == "zh") "" else " "
            assertEquals(tokens.take(2).joinToString(separator), first.text)
            assertEquals(first.text, HeuristicOfflineSttDecoderBackend.transcriptFor(language, 400L))
        }
    }

    @Test
    fun heuristicBackendDurationScalesTokensAndPartialsPrefix() {
        assertEquals(1, HeuristicOfflineSttDecoderBackend.wordCountFor(0))
        assertEquals(1, HeuristicOfflineSttDecoderBackend.wordCountFor(100))
        assertEquals(2, HeuristicOfflineSttDecoderBackend.wordCountFor(400))
        assertEquals(5, HeuristicOfflineSttDecoderBackend.wordCountFor(900))
        assertEquals(12, HeuristicOfflineSttDecoderBackend.wordCountFor(30_000))
        assertEquals("hello", HeuristicOfflineSttDecoderBackend.transcriptFor("en", 100))
        assertEquals("hello aura", HeuristicOfflineSttDecoderBackend.transcriptFor("en", 400))
        assertEquals(
            "hello aura voice assistant ready",
            HeuristicOfflineSttDecoderBackend.transcriptFor("en", 900),
        )
        assertEquals("こんにちはオーラ", HeuristicOfflineSttDecoderBackend.transcriptFor("ja", 400))
        assertTrue(
            HeuristicOfflineSttDecoderBackend.transcriptFor("en", 3_000)
                .endsWith("continue"),
        )
        assertEquals(12, HeuristicOfflineSttDecoderBackend.transcriptFor("en", 3_000).split(" ").size)

        val backend = HeuristicOfflineSttDecoderBackend()
        val partialRequest = SttDecodeRequest(
            samples = sineSamples(3_520, amplitude = 0.25f), // 220 ms
            sampleRateHz = 16_000,
            languageHint = "en",
            isFinal = false,
            tier = WhisperModelTier.BASE_Q5,
            startMs = 0L,
            endMs = 220L,
        )
        val partial1 = backend.decode(partialRequest)
        val partial2 = backend.decode(partialRequest.copy(samples = sineSamples(8_000, 0.25f), endMs = 500L))
        assertEquals("hello", partial1.text)
        assertEquals("hello aura voice", partial2.text)
        assertTrue(partial2.text.startsWith(partial1.text))
        assertTrue(partial2.confidence > partial1.confidence)
    }

    @Test
    fun heuristicBackendHandlesSilenceEmptyOverrideAndLatency() {
        val backend = HeuristicOfflineSttDecoderBackend()
        val emptyRequest = SttDecodeRequest(
            samples = FloatArray(0),
            sampleRateHz = 16_000,
            languageHint = "de-DE",
            isFinal = true,
            tier = WhisperModelTier.BASE_Q5,
            startMs = 0L,
            endMs = 0L,
        )
        val emptyResult = backend.decode(emptyRequest)
        assertEquals("", emptyResult.text)
        assertEquals("de", emptyResult.language)
        assertEquals(0f, emptyResult.confidence, 0f)
        assertEquals(0L, emptyResult.decodeLatencyMs)

        val silentResult = backend.decode(emptyRequest.copy(samples = FloatArray(1_600), languageHint = "es"))
        assertEquals("", silentResult.text)
        assertEquals("es", silentResult.language)
        assertEquals(0f, silentResult.confidence, 0f)

        val override = HeuristicOfflineSttDecoderBackend(
            transcriptOverride = { _, _ -> "こんにちは世界" },
            latencyOverrideMs = 7L,
        )
        val overrideResult = override.decode(
            SttDecodeRequest(
                samples = sineSamples(3_200, amplitude = 0.25f),
                sampleRateHz = 16_000,
                languageHint = null,
                isFinal = false,
                tier = WhisperModelTier.SMALL_Q5,
                startMs = 100L,
                endMs = 300L,
            ),
        )
        assertEquals("こんにちは世界", overrideResult.text)
        assertEquals("ja", overrideResult.language)
        assertEquals(7L, overrideResult.decodeLatencyMs)
        assertTrue(overrideResult.confidence > 0f)

        val hintWins = HeuristicOfflineSttDecoderBackend(
            transcriptOverride = { _, _ -> "hello aura" },
        ).decode(
            SttDecodeRequest(
                samples = sineSamples(3_200, amplitude = 0.25f),
                sampleRateHz = 16_000,
                languageHint = "fr-FR",
                isFinal = true,
                tier = WhisperModelTier.BASE_Q5,
                startMs = 0L,
                endMs = 200L,
            ),
        )
        assertEquals("fr", hintWins.language)
        assertEquals("hello aura", hintWins.text)

        val oneSecond = sineSamples(16_000, amplitude = 0.25f)
        fun latencyFor(tier: WhisperModelTier): Long = backend.decode(
            SttDecodeRequest(
                samples = oneSecond,
                sampleRateHz = 16_000,
                languageHint = "en",
                isFinal = true,
                tier = tier,
                startMs = 0L,
                endMs = 1_000L,
            ),
        ).decodeLatencyMs
        assertEquals(26L, latencyFor(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING))
        assertEquals(54L, latencyFor(WhisperModelTier.TINY_Q5))
        assertEquals(94L, latencyFor(WhisperModelTier.BASE_Q5))
        assertEquals(189L, latencyFor(WhisperModelTier.SMALL_Q5))
    }

    @Test
    fun heuristicBackendTracksPrepareAndRelease() {
        val backend = HeuristicOfflineSttDecoderBackend()
        assertNull(backend.lastPreparedTier)
        assertNull(backend.lastPreparedLanguageHint)
        backend.prepare(WhisperModelTier.SMALL_Q5, "de")
        assertEquals(WhisperModelTier.SMALL_Q5, backend.lastPreparedTier)
        assertEquals("de", backend.lastPreparedLanguageHint)
        backend.release()
        assertNull(backend.lastPreparedTier)
        assertNull(backend.lastPreparedLanguageHint)
    }

    // ─────────────────────── OfflineWhisperSttEngine ───────────────────────

    @Test
    fun engineStartsUnloadedAndIgnoresFramesUntilLoaded() {
        val engine = OfflineWhisperSttEngine()
        assertEquals(OfflineSttState.UNLOADED, engine.state.value)
        assertNull(engine.activeTier)
        assertNull(engine.languageHint)
        assertNull(engine.latestLanguageId)
        assertEquals(9, engine.supportedLanguages.size)
        assertTrue(engine.feedPcmFrame(sineFrame(), 16_000, 0L).isEmpty())
        assertEquals(OfflineSttState.UNLOADED, engine.state.value)
        assertFalse(engine.startListening())
        assertFalse(engine.stopListening())
        assertTrue(engine.flush().isEmpty())
        assertEquals(OfflineSttState.UNLOADED, engine.state.value)
    }

    @Test
    fun engineLoadTransitionsLoadingToReadyAndReleaseToUnloaded() {
        val statesDuringPrepare = ArrayList<OfflineSttState>()
        var engineRef: OfflineWhisperSttEngine? = null
        val backend = object : OfflineSttDecoderBackend {
            override fun prepare(tier: WhisperModelTier, languageHint: String?) {
                statesDuringPrepare.add(engineRef?.state?.value ?: OfflineSttState.UNLOADED)
            }

            override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult =
                OfflineSttDecodeResult("ok", "en", 0.9f, 5L)

            override fun release() {}
        }
        val engine = OfflineWhisperSttEngine(backend = backend)
        engineRef = engine
        val result = engine.load(WhisperModelTier.BASE_Q5, "de-DE")
        assertTrue(result.isSuccess)
        assertEquals(listOf<OfflineSttState>(OfflineSttState.LOADING), statesDuringPrepare)
        assertEquals(OfflineSttState.READY, engine.state.value)
        assertEquals(WhisperModelTier.BASE_Q5, engine.activeTier)
        assertEquals("de", engine.languageHint)
        engine.release()
        assertEquals(OfflineSttState.UNLOADED, engine.state.value)
        assertNull(engine.activeTier)
        assertNull(engine.languageHint)
    }

    @Test
    fun engineLoadFailureAndUnsupportedLanguageEnterError() {
        var prepareCalls = 0
        val failing = object : OfflineSttDecoderBackend {
            override fun prepare(tier: WhisperModelTier, languageHint: String?) {
                prepareCalls++
                throw IllegalStateException("model file missing")
            }

            override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult =
                OfflineSttDecodeResult("", "en", 0f, 0L)
        }
        val engine = OfflineWhisperSttEngine(backend = failing)
        val failed = engine.load(WhisperModelTier.TINY_Q5)
        assertTrue(failed.isFailure)
        assertEquals(1, prepareCalls)
        assertNull(engine.activeTier)
        val errorState = engine.state.value
        assertTrue(errorState is OfflineSttState.ERROR)
        assertEquals("model file missing", (errorState as OfflineSttState.ERROR).message)
        assertTrue(engine.feedPcmFrame(sineFrame(), 16_000, 0L).isEmpty())
        assertEquals(errorState, engine.state.value)

        var unsupportedPrepareCalls = 0
        val untouched = object : OfflineSttDecoderBackend {
            override fun prepare(tier: WhisperModelTier, languageHint: String?) {
                unsupportedPrepareCalls++
            }

            override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult =
                OfflineSttDecodeResult("", "en", 0f, 0L)
        }
        val second = OfflineWhisperSttEngine(backend = untouched)
        val unsupported = second.load(WhisperModelTier.BASE_Q5, "ru-RU")
        assertTrue(unsupported.isFailure)
        assertEquals(0, unsupportedPrepareCalls)
        assertTrue(second.state.value is OfflineSttState.ERROR)
        assertTrue((second.state.value as OfflineSttState.ERROR).message.contains("Unsupported"))
        assertNull(second.activeTier)
        assertFalse(second.setLanguageHint("ru"))
        assertTrue(second.setLanguageHint("fr-FR"))
        assertEquals("fr", second.languageHint)
        assertTrue(second.setLanguageHint(null))
        assertNull(second.languageHint)
    }

    @Test
    fun engineStartStopListeningTransitions() {
        val engine = OfflineWhisperSttEngine()
        engine.load(WhisperModelTier.BASE_Q5, "en")
        assertEquals(OfflineSttState.READY, engine.state.value)
        assertFalse(engine.stopListening())
        assertTrue(engine.startListening())
        assertEquals(OfflineSttState.LISTENING, engine.state.value)
        assertTrue(engine.startListening())
        assertEquals(OfflineSttState.LISTENING, engine.state.value)
        assertTrue(engine.stopListening())
        assertEquals(OfflineSttState.READY, engine.state.value)
        assertFalse(engine.stopListening())
        engine.release()
        assertFalse(engine.startListening())
    }

    @Test
    fun engineEndToEndEmitsPartialsAndFinalAt16k() {
        val engine = OfflineWhisperSttEngine(
            backend = HeuristicOfflineSttDecoderBackend(),
            endpointerConfig = EndpointerConfig(),
            partialDecodeIntervalMs = 200L,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        val segments = feedEngine(engine, speechUtteranceFrames())

        val partials = segments.filter { !it.isFinal }
        val finals = segments.filter { it.isFinal }
        assertEquals(2, partials.size)
        assertEquals(1, finals.size)
        assertEquals("hello aura voice", partials[0].text)
        assertEquals("hello aura voice assistant", partials[1].text)
        assertEquals(620L, partials[0].endMs)
        assertEquals(820L, partials[1].endMs)

        val final = finals.single()
        assertEquals(OfflineSttState.LISTENING, engine.state.value)
        assertEquals("hello aura voice assistant ready", final.text)
        assertEquals("en", final.language)
        assertTrue(final.confidence > 0.7f)
        assertEquals(0L, final.startMs)
        assertEquals(900L, final.endMs)
        assertEquals(900L, final.durationMs)
        assertEquals(85L, final.decodeLatencyMs)
        assertTrue(final.text.startsWith(partials.last().text))
        assertNotNull(engine.latestLanguageId)
        assertEquals("en", engine.latestLanguageId?.language)
        assertTrue(partials.all { it.language == "en" && it.confidence in 0f..1f })
    }

    @Test
    fun engineResamples48kAnd24kPcmEndToEnd() {
        val expected = "hello aura voice assistant ready"

        val engine48 = OfflineWhisperSttEngine(
            backend = HeuristicOfflineSttDecoderBackend(),
            endpointerConfig = EndpointerConfig(),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine48.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        val frames48 = speechUtteranceFrames(
            frameSize = 960,
            sampleRateHz = 48_000,
        )
        val segments48 = feedEngine(engine48, frames48, sampleRateHz = 48_000)
        val final48 = segments48.single()
        assertTrue(final48.isFinal)
        assertEquals(expected, final48.text)
        assertEquals("en", final48.language)
        assertEquals(900L, final48.durationMs)

        val engine24 = OfflineWhisperSttEngine(
            backend = HeuristicOfflineSttDecoderBackend(),
            endpointerConfig = EndpointerConfig(),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine24.load(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING, "en").isSuccess)
        val frames24 = speechUtteranceFrames(
            frameSize = 480,
            sampleRateHz = 24_000,
        )
        val segments24 = feedEngine(engine24, frames24, sampleRateHz = 24_000)
        val final24 = segments24.single()
        assertEquals(expected, final24.text)
        assertEquals("en", final24.language)
        assertEquals(22L, final24.decodeLatencyMs)
        assertEquals(900L, final24.durationMs)
    }

    @Test
    fun engineBuffersArbitraryChunkSizesAcrossCalls() {
        val engine = OfflineWhisperSttEngine(
            backend = HeuristicOfflineSttDecoderBackend(),
            endpointerConfig = EndpointerConfig(),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        val audio = flatten(speechUtteranceFrames())
        val smallChunk = 400
        val segments = ArrayList<SttTranscriptSegment>()
        var offset = 0
        while (offset < audio.size) {
            val end = minOf(audio.size, offset + smallChunk)
            val chunk = audio.copyOfRange(offset, end)
            val timestampMs = offset * 1000L / 16_000
            segments.addAll(engine.feedPcmFrame(chunk, 16_000, timestampMs))
            offset = end
        }
        val final = segments.single()
        assertTrue(final.isFinal)
        assertEquals("hello aura voice assistant ready", final.text)
        assertEquals(0L, final.startMs)
        assertEquals(900L, final.endMs)
    }

    @Test
    fun engineSupportsAllNineLanguageHints() {
        for (language in OfflineLanguageIdentifier.SUPPORTED_LANGUAGES) {
            val engine = OfflineWhisperSttEngine(
                backend = HeuristicOfflineSttDecoderBackend(),
                endpointerConfig = EndpointerConfig(preRollMs = 0),
                partialDecodeIntervalMs = 0L,
            )
            assertTrue(engine.load(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING, language).isSuccess)
            val segments = feedEngine(engine, sineFrames(6) + silenceFrames(30))
            val final = segments.single()
            assertEquals(language, final.language)
            assertEquals(
                HeuristicOfflineSttDecoderBackend.tokensFor(language).first(),
                final.text,
            )
            assertTrue(final.confidence > 0.5f)
            assertEquals(22L, final.decodeLatencyMs)
            assertEquals(OfflineSttState.LISTENING, engine.state.value)
        }
    }

    @Test
    fun engineMockBackendSeesPartialFinalRequestsAndDecodingState() {
        val requests = ArrayList<SttDecodeRequest>()
        val statesDuringDecode = ArrayList<OfflineSttState>()
        val statesDuringPrepare = ArrayList<OfflineSttState>()
        var engineRef: OfflineWhisperSttEngine? = null
        val backend = object : OfflineSttDecoderBackend {
            override fun prepare(tier: WhisperModelTier, languageHint: String?) {
                statesDuringPrepare.add(engineRef?.state?.value ?: OfflineSttState.UNLOADED)
            }

            override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult {
                requests.add(request)
                statesDuringDecode.add(engineRef?.state?.value ?: OfflineSttState.UNLOADED)
                return OfflineSttDecodeResult(
                    text = if (request.isFinal) "final piece" else "partial ${request.endMs}",
                    language = "en",
                    confidence = 0.9f,
                    decodeLatencyMs = 12L,
                )
            }
        }
        val engine = OfflineWhisperSttEngine(
            backend = backend,
            endpointerConfig = EndpointerConfig(preRollMs = 0),
            partialDecodeIntervalMs = 100L,
        )
        engineRef = engine
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en-US").isSuccess)
        assertEquals(listOf<OfflineSttState>(OfflineSttState.LOADING), statesDuringPrepare)
        assertEquals("en", engine.languageHint)

        val firstSegments = feedEngine(engine, sineFrames(20) + silenceFrames(28))
        assertEquals(3, requests.size)
        assertEquals(listOf(false, false, true), requests.map { it.isFinal })
        assertEquals(listOf(220L, 320L, 400L), requests.map { it.endMs })
        assertEquals(listOf(0L, 0L, 0L), requests.map { it.startMs })
        assertEquals(listOf(3_520, 5_120, 6_400), requests.map { it.samples.size })
        assertTrue(requests.all { it.tier == WhisperModelTier.BASE_Q5 })
        assertTrue(requests.all { it.sampleRateHz == 16_000 })
        assertTrue(requests.all { it.languageHint == "en" })
        assertTrue(requests.all { it.utteranceIndex == 0 })
        assertEquals(
            listOf<OfflineSttState>(
                OfflineSttState.DECODING,
                OfflineSttState.DECODING,
                OfflineSttState.DECODING,
            ),
            statesDuringDecode,
        )
        assertEquals(3, firstSegments.size)
        assertFalse(firstSegments[0].isFinal)
        assertTrue(firstSegments[2].isFinal)
        assertEquals("final piece", firstSegments[2].text)
        assertEquals(12L, firstSegments[2].decodeLatencyMs)
        assertEquals(0.9f, firstSegments[2].confidence, 0.0001f)
        assertEquals(OfflineSttState.LISTENING, engine.state.value)

        val secondSegments = feedEngine(engine, sineFrames(6) + silenceFrames(28), startMs = 2_000L)
        assertEquals(4, requests.size)
        val secondRequest = requests.last()
        assertTrue(secondRequest.isFinal)
        assertEquals(1, secondRequest.utteranceIndex)
        assertEquals(2_000L, secondRequest.startMs)
        assertEquals(2_120L, secondRequest.endMs)
        assertEquals(1, secondSegments.size)
        assertEquals("final piece", secondSegments.single().text)
    }

    @Test
    fun engineDecodeErrorEntersErrorAndCanRecoverAfterReload() {
        var shouldFail = true
        var decodeCalls = 0
        var prepareCalls = 0
        val backend = object : OfflineSttDecoderBackend {
            override fun prepare(tier: WhisperModelTier, languageHint: String?) {
                prepareCalls++
            }

            override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult {
                decodeCalls++
                if (shouldFail) throw IllegalStateException("decoder crashed")
                return OfflineSttDecodeResult("recovered", "en", 0.8f, 5L)
            }
        }
        val engine = OfflineWhisperSttEngine(
            backend = backend,
            endpointerConfig = EndpointerConfig(preRollMs = 0),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        val failedSegments = feedEngine(engine, sineFrames(6) + silenceFrames(28))
        assertTrue(failedSegments.isEmpty())
        val errorState = engine.state.value
        assertTrue(errorState is OfflineSttState.ERROR)
        assertEquals("decoder crashed", (errorState as OfflineSttState.ERROR).message)
        assertNotNull(errorState.cause)
        assertEquals(1, decodeCalls)

        assertTrue(engine.feedPcmFrame(sineFrame(), 16_000, 5_000L).isEmpty())
        assertTrue(engine.state.value is OfflineSttState.ERROR)

        shouldFail = false
        assertTrue(engine.load(WhisperModelTier.SMALL_Q5, "en").isSuccess)
        assertEquals(2, prepareCalls)
        assertEquals(OfflineSttState.READY, engine.state.value)
        val recovered = feedEngine(engine, sineFrames(6) + silenceFrames(28), startMs = 8_000L)
        val final = recovered.single()
        assertEquals("recovered", final.text)
        assertTrue(final.isFinal)
        assertEquals(OfflineSttState.LISTENING, engine.state.value)
        assertEquals(2, decodeCalls)
    }

    @Test
    fun engineBlankOrInvalidBackendOutputIsSanitized() {
        var response = OfflineSttDecodeResult("   ", "xx", Float.NaN, -5L)
        val backend = object : OfflineSttDecoderBackend {
            override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult = response
        }
        val engine = OfflineWhisperSttEngine(
            backend = backend,
            endpointerConfig = EndpointerConfig(preRollMs = 0),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "fr").isSuccess)

        val blankSegments = feedEngine(engine, sineFrames(6) + silenceFrames(28))
        assertTrue(blankSegments.isEmpty())
        assertEquals(OfflineSttState.LISTENING, engine.state.value)

        response = OfflineSttDecodeResult("bonjour", "xx", Float.NaN, -5L)
        val invalidLanguage = feedEngine(engine, sineFrames(6) + silenceFrames(28), startMs = 2_000L)
        val segment = invalidLanguage.single()
        assertEquals("bonjour", segment.text)
        assertEquals("fr", segment.language)
        assertEquals(0f, segment.confidence, 0f)
        assertEquals(0L, segment.decodeLatencyMs)
        assertTrue(segment.isFinal)

        response = OfflineSttDecodeResult("clamped", "de-DE", 5f, -10L)
        val clamped = feedEngine(engine, sineFrames(6) + silenceFrames(28), startMs = 4_000L).single()
        assertEquals("clamped", clamped.text)
        assertEquals("de", clamped.language)
        assertEquals(1f, clamped.confidence, 0f)
        assertEquals(0L, clamped.decodeLatencyMs)
    }

    @Test
    fun engineNonContinuousModeReturnsReadyAfterFinal() {
        val backend = object : OfflineSttDecoderBackend {
            override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult =
                OfflineSttDecodeResult("cmd", "en", 0.9f, 3L)
        }
        val engine = OfflineWhisperSttEngine(
            backend = backend,
            endpointerConfig = EndpointerConfig(preRollMs = 0),
            partialDecodeIntervalMs = 0L,
            continuousListening = false,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        assertEquals(OfflineSttState.READY, engine.state.value)
        // One-shot mode ignores frames until startListening() is called.
        assertTrue(feedEngine(engine, sineFrames(6)).isEmpty())
        assertEquals(OfflineSttState.READY, engine.state.value)

        assertTrue(engine.startListening())
        assertEquals(OfflineSttState.LISTENING, engine.state.value)
        val first = feedEngine(engine, sineFrames(6) + silenceFrames(30))
        assertEquals(1, first.size)
        assertEquals("cmd", first.single().text)
        assertTrue(first.single().isFinal)
        assertEquals(OfflineSttState.READY, engine.state.value)

        assertTrue(engine.startListening())
        val second = feedEngine(engine, sineFrames(6) + silenceFrames(30), startMs = 5_000L)
        assertEquals(1, second.size)
        assertEquals("cmd", second.single().text)
        assertEquals(OfflineSttState.READY, engine.state.value)
    }

    @Test
    fun engineFlushEmitsFinalForActiveUtterance() {
        val engine = OfflineWhisperSttEngine(
            backend = HeuristicOfflineSttDecoderBackend(),
            endpointerConfig = EndpointerConfig(preRollMs = 0),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        val partialSegments = feedEngine(engine, sineFrames(15))
        assertTrue(partialSegments.isEmpty())
        assertEquals(OfflineSttState.LISTENING, engine.state.value)

        val flushed = engine.flush()
        val final = flushed.single()
        assertTrue(final.isFinal)
        assertEquals("hello aura", final.text)
        assertEquals("en", final.language)
        assertEquals(0L, final.startMs)
        assertEquals(300L, final.endMs)
        assertEquals(OfflineSttState.LISTENING, engine.state.value)
        assertTrue(engine.flush().isEmpty())
    }

    @Test
    fun engineShortPcmOverloadMatchesFloatPipeline() {
        val engine = OfflineWhisperSttEngine(
            backend = HeuristicOfflineSttDecoderBackend(),
            endpointerConfig = EndpointerConfig(),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        val frameCount = 75
        val sampleRate = 48_000
        val frameSize = 960
        val segments = ArrayList<SttTranscriptSegment>()
        var timestamp = 0L
        for (index in 0 until frameCount) {
            val isSpeech = index in 15 until 45
            val floats = if (isSpeech) {
                sineFrame(
                    amplitude = 0.25f,
                    frequencyHz = 220.0,
                    sampleRateHz = sampleRate,
                    startSample = (index - 15).toLong() * frameSize,
                    frameSize = frameSize,
                )
            } else {
                FloatArray(frameSize)
            }
            val shorts = ShortArray(frameSize) { i -> (floats[i] * 32767f).toInt().toShort() }
            segments.addAll(engine.feedPcm16Frame(shorts, sampleRate, timestamp))
            timestamp += frameSize * 1000L / sampleRate
        }
        val final = segments.single()
        assertTrue(final.isFinal)
        assertEquals("hello aura voice assistant ready", final.text)
        assertEquals("en", final.language)
        assertEquals(900L, final.durationMs)
    }

    @Test
    fun engineAbortUtteranceDropsActiveSpeechWithoutEmitting() {
        val engine = OfflineWhisperSttEngine(
            backend = HeuristicOfflineSttDecoderBackend(),
            endpointerConfig = EndpointerConfig(preRollMs = 0),
            partialDecodeIntervalMs = 0L,
        )
        assertTrue(engine.load(WhisperModelTier.BASE_Q5, "en").isSuccess)
        assertTrue(feedEngine(engine, sineFrames(12)).isEmpty())
        engine.abortUtterance()
        val afterAbort = feedEngine(engine, silenceFrames(30), startMs = 240L)
        assertTrue(afterAbort.isEmpty())
        assertEquals(OfflineSttState.LISTENING, engine.state.value)

        val fresh = feedEngine(engine, sineFrames(6) + silenceFrames(28), startMs = 2_000L)
        val final = fresh.single()
        assertTrue(final.isFinal)
        assertEquals("hello", final.text)
        assertEquals(2_000L, final.startMs)
        assertEquals(2_120L, final.endMs)
    }

    @Test
    fun engineTierDrivesReportedDecodeLatency() {
        fun latencyFor(tier: WhisperModelTier): Long {
            val engine = OfflineWhisperSttEngine(
                backend = HeuristicOfflineSttDecoderBackend(),
                endpointerConfig = EndpointerConfig(preRollMs = 0),
                partialDecodeIntervalMs = 0L,
            )
            assertTrue(engine.load(tier, "en").isSuccess)
            return feedEngine(engine, sineFrames(6) + silenceFrames(28)).single().decodeLatencyMs
        }
        val streaming = latencyFor(WhisperModelTier.SHERPA_TRANSDUCER_STREAMING)
        val tiny = latencyFor(WhisperModelTier.TINY_Q5)
        val base = latencyFor(WhisperModelTier.BASE_Q5)
        val small = latencyFor(WhisperModelTier.SMALL_Q5)
        assertEquals(22L, streaming)
        assertEquals(45L, tiny)
        assertEquals(85L, base)
        assertEquals(180L, small)
        assertTrue(streaming < tiny && tiny < base && base < small)
        assertTrue(abs(streaming - 22L) == 0L)
    }
}
