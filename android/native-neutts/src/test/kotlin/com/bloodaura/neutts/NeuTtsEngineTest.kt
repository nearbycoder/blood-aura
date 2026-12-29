package com.bloodaura.neutts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class NeuTtsEngineTest {

    private class FakeNative : NeuTtsEngineNative {
        override var isLibraryLoaded: Boolean = true
        override var isNativeEngineAvailable: Boolean = false
        override var engineName: String = "fake"
        var version: String = "test-version"
        var lastError: String = ""
        var cancelCalls: Int = 0
        var synthCalls: Int = 0
        var modelOpenAttempts: Int = 0
        var voiceOpenAttempts: Int = 0
        val models = ArrayList<NeuTtsNativeBridge.NativeModel>()
        val voices = ArrayList<NeuTtsNativeBridge.NativeVoice>()
        var beforeOpenModel: () -> Unit = {}
        var failVoicePath: String? = null
        var synth: (
            NeuTtsNativeBridge.NativeModel,
            NeuTtsNativeBridge.NativeVoice,
            String,
            String,
            Long,
            NeuTtsStreamCallbacks?,
        ) -> Int = { _, _, _, _, _, _ -> 0 }

        override fun version(): String = version
        override fun lastError(): String = lastError
        override fun statusName(statusCode: Int): String = if (statusCode == 0) "OK" else "STATUS_$statusCode"
        override fun requestCancel() {
            cancelCalls++
        }

        override fun openModel(
            backbonePath: String,
            decoderPath: String,
            dataDir: String,
            nThreads: Int,
            telemetry: Boolean,
        ): NeuTtsNativeBridge.NativeModel {
            modelOpenAttempts++
            beforeOpenModel()
            val opened = NeuTtsNativeBridge.NativeModel(modelOpenAttempts.toLong())
            models += opened
            return opened
        }

        override fun openVoice(
            model: NeuTtsNativeBridge.NativeModel,
            voicePath: String,
            transcript: String,
            language: String,
        ): NeuTtsNativeBridge.NativeVoice {
            voiceOpenAttempts++
            val blocked = failVoicePath
            if (blocked != null && voicePath.endsWith(blocked)) {
                throw NeuTtsException(-1, "voice open failed")
            }
            val opened = NeuTtsNativeBridge.NativeVoice(model, voiceOpenAttempts.toLong())
            voices += opened
            return opened
        }

        override fun synthesizeStream(
            model: NeuTtsNativeBridge.NativeModel,
            voice: NeuTtsNativeBridge.NativeVoice,
            text: String,
            language: String,
            seed: Long,
            callbacks: NeuTtsStreamCallbacks?,
        ): Int {
            synthCalls++
            return synth(model, voice, text, language, seed, callbacks)
        }

        var create: (File) -> Int = { it.writeBytes(byteArrayOf(1, 2, 3)); 0 }

        override fun createVoice(
            model: NeuTtsNativeBridge.NativeModel,
            encoderPath: String,
            samples: FloatArray,
            sampleRate: Int,
            transcript: String,
            language: String,
            outPath: String,
        ): Int = create(File(outPath))
    }

    private class FakeAudioOutput : NeuTtsAudioOutput {
        private val lock = Any()
        private val frameList = ArrayList<Float>()
        private val speeds = ArrayList<Float>()

        @Volatile
        override var playState: Int = 2

        val frames: List<Float>
            get() = synchronized(lock) { frameList.toList() }
        val speedChanges: List<Float>
            get() = synchronized(lock) { speeds.toList() }

        override fun play() {
            playState = 3
        }

        override fun pause() {
            playState = 2
        }

        override fun flush() {
            synchronized(lock) { frameList.clear() }
        }

        override fun writeFloat(samples: FloatArray, offset: Int, size: Int, blocking: Boolean): Int {
            synchronized(lock) {
                for (i in offset until offset + size) frameList.add(samples[i])
            }
            return size
        }

        override fun setSpeed(speed: Float) {
            synchronized(lock) { speeds.add(speed) }
        }

        override fun release() {
            playState = 0
        }
    }

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun writeGguf(file: File) {
        file.parentFile?.mkdirs()
        file.writeBytes("GGUF".toByteArray() + byteArrayOf(0, 0, 0, 1))
    }

    private fun writeVoice(manager: NeuTtsModelManager, voiceId: String) {
        val file = manager.stockVoiceFile(voiceId)
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(32) { it.toByte() })
    }

    @Test
    fun modelFreeFallbackSkipsBundledAssetsAndReusesModelAndVoice() = runBlocking {
        val dir = tempDir("neutts-engine-fallback")
        val native = FakeNative().apply { isNativeEngineAvailable = false }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        val output = FakeAudioOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val engine = NeuTtsEngine(manager, player, native)
        try {
            val loaded = engine.load("amelia", "en")
            assertTrue("load failed: ${loaded.exceptionOrNull()}", loaded.isSuccess)
            assertTrue(engine.isLoaded)
            val ready = engine.state.value as NeuTtsEngineState.Ready
            assertTrue(ready.usingFallback)
            assertEquals("test-version", ready.engineVersion)
            assertFalse(
                "model-free fallback must not copy/lock bundled assets",
                manager.rootDir.exists(),
            )
            assertEquals(1, native.modelOpenAttempts)
            assertEquals(1, native.voiceOpenAttempts)

            repeat(3) { assertTrue(engine.load("amelia", "en").isSuccess) }
            assertTrue(engine.setVoice("amelia", "en").isSuccess)
            assertEquals("model must not be reopened for repeat loads", 1, native.modelOpenAttempts)
            assertEquals("voice must not be reopened for repeat loads", 1, native.voiceOpenAttempts)

            assertTrue(engine.setVoice("oscar", "en").isSuccess)
            assertEquals(1, native.modelOpenAttempts)
            assertEquals(2, native.voiceOpenAttempts)
            assertFalse("previous voice should close after successful switch", native.voices[0].isOpen)
            assertTrue(native.voices[1].isOpen)
            assertEquals("oscar", engine.activeVoiceId.value)
            assertFalse(manager.rootDir.exists())
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedVoiceSwitchKeepsWorkingVoiceAndDoesNotReloadModel() = runBlocking {
        val dir = tempDir("neutts-engine-switch")
        val native = FakeNative().apply { isNativeEngineAvailable = true }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        writeGguf(manager.backboneFile)
        writeGguf(manager.decoderFile)
        writeVoice(manager, "amelia")
        writeVoice(manager, "oscar")
        val output = FakeAudioOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val engine = NeuTtsEngine(manager, player, native)
        try {
            assertTrue(engine.load("amelia", "en").isSuccess)
            val firstVoice = native.voices.single()
            val firstModel = native.models.single()

            native.failVoicePath = "oscar.mtv"
            val failed = engine.setVoice("oscar", "en")
            assertTrue(failed.isFailure)
            assertTrue("failed switch must keep old voice open", firstVoice.isOpen)
            assertTrue("failed switch must keep model open", firstModel.isOpen)
            assertTrue(engine.isLoaded)
            assertEquals("amelia", engine.activeVoiceId.value)
            assertEquals(1, native.modelOpenAttempts)
            assertEquals(2, native.voiceOpenAttempts)
            assertEquals(1, native.voices.size)
            assertTrue(engine.state.value is NeuTtsEngineState.Error)

            native.failVoicePath = null
            assertTrue(engine.setVoice("oscar", "en").isSuccess)
            assertFalse(firstVoice.isOpen)
            assertEquals(1, native.modelOpenAttempts)
            assertEquals(3, native.voiceOpenAttempts)
            assertEquals(2, native.voices.size)
            assertTrue(native.voices.last().isOpen)
            assertEquals("oscar", engine.activeVoiceId.value)
            assertTrue(engine.state.value is NeuTtsEngineState.Ready)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellingLoadDuringModelOpenClosesHalfOpenedModelAndRestoresState() = runBlocking {
        val dir = tempDir("neutts-engine-load-cancel")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val native = FakeNative().apply {
            isNativeEngineAvailable = true
            beforeOpenModel = {
                entered.countDown()
                assertTrue("test did not release openModel", release.await(5, TimeUnit.SECONDS))
            }
        }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        writeGguf(manager.backboneFile)
        writeGguf(manager.decoderFile)
        writeVoice(manager, "amelia")
        val output = FakeAudioOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val engine = NeuTtsEngine(manager, player, native)
        try {
            val job = launch(Dispatchers.Default) { engine.load("amelia", "en") }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()

            assertTrue(job.isCancelled)
            assertEquals(1, native.modelOpenAttempts)
            assertFalse("cancelled load must close the opened model", native.models.single().isOpen)
            assertFalse(engine.isLoaded)
            assertEquals(NeuTtsEngineState.Unloaded, engine.state.value)
        } finally {
            release.countDown()
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancelledSpeechCollectorStopsNativeCallbackAndRestoresReady() = runBlocking {
        val dir = tempDir("neutts-engine-speak-cancel")
        val native = FakeNative().apply { isNativeEngineAvailable = false }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        val output = FakeAudioOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val engine = NeuTtsEngine(manager, player, native)
        try {
            assertTrue(engine.load("amelia", "en").isSuccess)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val callbackRan = AtomicBoolean(false)
            val stopped = AtomicBoolean(false)
            native.synth = { _, _, _, _, _, callbacks ->
                entered.countDown()
                assertTrue("test did not release synthesize", release.await(5, TimeUnit.SECONDS))
                val keepGoing = callbacks!!.onAudio(floatArrayOf(0.2f, 0.2f))
                callbackRan.set(true)
                if (!keepGoing) stopped.set(true)
                if (keepGoing) callbacks.onWord(0, "late", 0.0, 0.1)
                0
            }

            val collectJob = launch(Dispatchers.Default) {
                engine.speak(
                    NeuTtsSynthesisRequest(text = "hello", playAudio = true, speechRate = 1.6f),
                ).collect {}
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            collectJob.cancel()
            release.countDown()
            collectJob.join()

            assertTrue(callbackRan.get())
            assertTrue("cancelled collector must stop native callback", stopped.get())
            assertTrue("cancelled callback must not write audio", output.frames.isEmpty())
            assertTrue(
                "cancelled speech must restore Ready: ${engine.state.value}",
                engine.state.value is NeuTtsEngineState.Ready,
            )

            native.synth = { _, _, _, _, _, callbacks ->
                callbacks!!.onWord(0, "hi", 0.0, 0.1)
                assertTrue(callbacks.onAudio(floatArrayOf(0.1f, 0.1f)))
                assertTrue(callbacks.onAudio(floatArrayOf(0.05f)))
                0
            }
            val telemetry = engine.speakToCompletion(NeuTtsSynthesisRequest(text = "hi", playAudio = true))
            assertNotNull(telemetry)
            assertFalse(telemetry!!.cancelled)
            assertEquals(2, telemetry.chunkCount)
            assertEquals(1, telemetry.wordCount)
            assertTrue(engine.state.value is NeuTtsEngineState.Ready)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun stopAndFlushDuringPreparationPreventsStaleSynthesis() = runBlocking {
        val dir = tempDir("neutts-engine-stop-prepare")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val native = FakeNative().apply {
            isNativeEngineAvailable = true
            beforeOpenModel = {
                entered.countDown()
                assertTrue("test did not release openModel", release.await(5, TimeUnit.SECONDS))
            }
        }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        writeGguf(manager.backboneFile)
        writeGguf(manager.decoderFile)
        writeVoice(manager, "amelia")
        val output = FakeAudioOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val engine = NeuTtsEngine(manager, player, native)
        try {
            val events = ArrayList<NeuTtsEvent>()
            val job = launch(Dispatchers.Default) {
                engine.speak(NeuTtsSynthesisRequest(text = "hello")).collect { events += it }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            engine.stopAndFlush()
            release.countDown()
            job.join()

            assertEquals(0, native.synthCalls)
            assertTrue("stopped preparation must not emit events: $events", events.isEmpty())
            assertFalse(engine.state.value is NeuTtsEngineState.Speaking)
            assertFalse(engine.state.value is NeuTtsEngineState.Error)
            assertTrue(engine.state.value is NeuTtsEngineState.Ready)
            assertTrue(native.cancelCalls > 0)
        } finally {
            release.countDown()
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun speakMissingNativeWeightsReportsFailureInsteadOfStayingLoading() = runBlocking {
        val dir = tempDir("neutts-engine-missing")
        val native = FakeNative().apply { isNativeEngineAvailable = true }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        val output = FakeAudioOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val engine = NeuTtsEngine(manager, player, native)
        try {
            val events = engine.speak(NeuTtsSynthesisRequest(text = "hello")).toList()
            val failed = events.single() as NeuTtsEvent.Failed
            assertTrue(failed.message.contains("model files are missing"))
            assertTrue(engine.state.value is NeuTtsEngineState.Error)
            assertEquals(0, native.synthCalls)
            assertEquals(0, native.modelOpenAttempts)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun slowCollectorsReceiveEveryChunkWordAndFinalResult() = runBlocking {
        val dir = tempDir("neutts-slow-reader")
        val native = FakeNative()
        val engine = NeuTtsEngine(NeuTtsModelManager.forTesting(dir), NeuTtsAudioPlayer(), native)
        try {
            native.synth = { _, _, _, _, _, callbacks ->
                repeat(128) { index ->
                    callbacks!!.onWord(index, "word", index.toDouble(), index + 0.25)
                    check(callbacks.onAudio(floatArrayOf(index.toFloat())))
                }
                0
            }
            val events = withTimeout(5_000) {
                engine.speak(NeuTtsSynthesisRequest("chunked", playAudio = false))
                    .buffer(1).onEach { delay(1) }.toList()
            }
            val indices = (0 until 128).toList()
            assertEquals(indices, events.filterIsInstance<NeuTtsEvent.Word>().map { it.timing.index })
            assertEquals(indices, events.filterIsInstance<NeuTtsEvent.AudioChunk>().map { it.sequence })
            assertEquals(128, (events.last() as NeuTtsEvent.Completed).telemetry.chunkCount)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun stoppingAlsoDiscardsQueuedSentencesAndKeepsTheNextTurnUsable() = runBlocking {
        val dir = tempDir("neutts-queued-speech")
        val native = FakeNative()
        val engine = NeuTtsEngine(NeuTtsModelManager.forTesting(dir), NeuTtsAudioPlayer(), native)
        val entered = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val spoken = mutableListOf<String>()
        try {
            native.synth = { _, _, text, _, _, _ ->
                spoken += text
                entered.complete(Unit)
                check(resume.await(5, TimeUnit.SECONDS))
                0
            }
            val first = launch { engine.speak(NeuTtsSynthesisRequest("first", playAudio = false)).collect() }
            withTimeout(5_000) { entered.await() }
            val queued = launch(Dispatchers.Unconfined) {
                engine.speak(NeuTtsSynthesisRequest("stale", playAudio = false)).collect()
            }
            engine.stopAndFlush()
            resume.countDown()
            first.join()
            queued.join()
            engine.speak(NeuTtsSynthesisRequest("next", playAudio = false)).collect()
            assertEquals(listOf("first", "next"), spoken)
        } finally {
            resume.countDown()
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun customSpeechRateIsResetAfterPlaybackCompletes() = runBlocking {
        val dir = tempDir("neutts-engine-rate")
        val native = FakeNative().apply { isNativeEngineAvailable = false }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        val output = FakeAudioOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val engine = NeuTtsEngine(manager, player, native)
        try {
            assertTrue(engine.load("amelia", "en").isSuccess)
            native.synth = { _, _, _, _, _, callbacks ->
                assertTrue(callbacks!!.onAudio(floatArrayOf(0.1f, 0.1f)))
                0
            }
            val telemetry = engine.speakToCompletion(
                NeuTtsSynthesisRequest(text = "hello", playAudio = true, speechRate = 1.75f),
            )
            assertNotNull(telemetry)
            assertEquals(listOf(1.75f), output.speedChanges)

            player.write(floatArrayOf(0.25f))
            assertEquals(
                "speechRate must return to 1x after an utterance",
                1f,
                output.speedChanges.last(),
                0f,
            )
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun stopCanInterruptAFullChannelWithoutWaitingForTheCaptionReader() = runBlocking {
        val dir = tempDir("neutts-blocked-listener")
        val native = FakeNative()
        val engine = NeuTtsEngine(NeuTtsModelManager.forTesting(dir), NeuTtsAudioPlayer(), native)
        val entered = CompletableDeferred<Unit>()
        val releaseReader = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Boolean>()
        try {
            native.synth = { _, _, _, _, _, callbacks ->
                callbacks!!.onWord(0, "hi", 0.0, 0.1)
                entered.complete(Unit)
                stopped.complete(!callbacks.onAudio(floatArrayOf(0.1f)))
                0
            }
            val collector = launch {
                engine.speak(NeuTtsSynthesisRequest("hi", playAudio = false))
                    .buffer(0).collect { releaseReader.await() }
            }
            withTimeout(5_000) { entered.await() }
            engine.stopAndFlush()
            assertTrue(withTimeout(5_000) { stopped.await() })
            releaseReader.complete(Unit)
            withTimeout(5_000) { collector.join() }
            assertTrue(engine.state.value is NeuTtsEngineState.Ready)
        } finally {
            releaseReader.complete(Unit)
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun closingFromInsideSynthesisWaitsForNativeToUnwindBeforeFreeingHandles() = runBlocking {
        val dir = tempDir("neutts-callback-close")
        val native = FakeNative()
        val engine = NeuTtsEngine(NeuTtsModelManager.forTesting(dir), NeuTtsAudioPlayer(), native)
        try {
            val stillOpen = CompletableDeferred<Boolean>()
            native.synth = { model, voice, _, _, _, _ ->
                engine.close()
                stillOpen.complete(model.isOpen && voice.isOpen)
                0
            }
            withTimeout(5_000) {
                engine.speak(NeuTtsSynthesisRequest("bye", playAudio = false)).collect()
                assertTrue(stillOpen.await())
                engine.state.first { it == NeuTtsEngineState.Unloaded }
            }
            assertFalse(native.models.single().isOpen)
            assertFalse(native.voices.single().isOpen)
            engine.close()
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun deletingTheCurrentCloneWaitsForPlaybackThenSelectsAStockVoice() = runBlocking {
        val dir = tempDir("neutts-delete-playing")
        val manager = NeuTtsModelManager.forTesting(dir)
        val native = FakeNative()
        val engine = NeuTtsEngine(manager, NeuTtsAudioPlayer(), native)
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            val clone = engine.cloneVoice("My Voice", FloatArray(120_000), transcript = "hello").getOrThrow()
            engine.setVoice(clone.id).getOrThrow()
            val active = native.voices.last()
            native.synth = { _, _, _, _, _, _ ->
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                0
            }
            val speech = launch { engine.speak(NeuTtsSynthesisRequest("hi", playAudio = false)).collect() }
            withTimeout(5_000) { entered.await() }
            val deletion = async(Dispatchers.Unconfined) { engine.deleteClonedVoice(clone.id) }
            assertTrue("native voice must live through synthesis", active.isOpen)
            assertTrue(manager.voiceFile(clone).isFile)
            release.countDown()
            speech.join()
            assertTrue(deletion.await())
            assertFalse(active.isOpen)
            assertFalse(manager.voiceFile(clone).exists())
            assertTrue(engine.clonedVoices.value.isEmpty())
            assertTrue(NeuTtsCatalog.voices.any { it.id == engine.activeVoiceId.value })
            assertFalse(engine.state.value is NeuTtsEngineState.Ready && !engine.isLoaded)
            assertFalse(engine.deleteClonedVoice(clone.id))
        } finally {
            release.countDown()
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedCloneLeavesNoPartialRecordingAndDoesNotOverwriteUnregisteredFiles() = runBlocking {
        val dir = tempDir("neutts-partial-clone")
        val manager = NeuTtsModelManager.forTesting(dir)
        val native = FakeNative()
        val engine = NeuTtsEngine(manager, NeuTtsAudioPlayer(), native)
        try {
            val folder = manager.clonedVoicesDir.apply { mkdirs() }
            val existing = File(folder, "cloned_same.mtv").apply { writeText("original") }
            native.create = { it.writeText("incomplete"); 4 }
            assertTrue(engine.cloneVoice("Same", FloatArray(120_000), transcript = "hello").isFailure)
            assertEquals("original", existing.readText())
            assertEquals(listOf(existing), folder.listFiles()!!.toList())
            assertFalse(engine.deleteClonedVoice("cloned_same"))
            assertTrue(existing.exists())
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun concurrentColdLoadsShareOneModelAndOneVoice() = runBlocking {
        val dir = tempDir("neutts-parallel-start")
        val native = FakeNative().apply { isNativeEngineAvailable = true }
        val manager = NeuTtsModelManager.forTesting(dir, deferInspection = true)
        writeGguf(manager.backboneFile)
        writeGguf(manager.decoderFile)
        writeVoice(manager, "amelia")
        val engine = NeuTtsEngine(manager, NeuTtsAudioPlayer(), native)
        try {
            val loads = List(32) { async { engine.load("amelia", "en") } }
            loads.forEach { it.await().getOrThrow() }
            assertEquals(1, native.modelOpenAttempts)
            assertEquals(1, native.voiceOpenAttempts)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cloneMetadataMustReferToItsOwnNonEmptyVoiceFile() {
        val dir = tempDir("neutts-bad-metadata")
        try {
            val file = File(dir, "cloned_alice.mtv").apply { writeText("voice") }
            val meta = NeuTtsClonedVoiceMeta(
                id = "cloned_alice", displayName = "Alice", language = "en",
                transcript = "hi", createdAtEpochMs = 123, fileName = file.name,
            )
            val alice = File(dir, "cloned_alice.meta.json")
            NeuTtsCatalog.writeClonedVoiceMeta(meta, alice)
            NeuTtsCatalog.writeClonedVoiceMeta(meta.copy(id = "cloned_bob"), File(dir, "cloned_bob.meta.json"))
            NeuTtsCatalog.writeClonedVoiceMeta(meta.copy(id = "amelia"), File(dir, "amelia.meta.json"))
            NeuTtsCatalog.writeClonedVoiceMeta(meta, File(dir, "cloned_extra.meta.json"))
            assertEquals(listOf("cloned_alice"), NeuTtsCatalog.parseClonedVoices(dir).map { it.id })
            file.writeBytes(byteArrayOf())
            assertTrue(NeuTtsCatalog.parseClonedVoices(dir).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
