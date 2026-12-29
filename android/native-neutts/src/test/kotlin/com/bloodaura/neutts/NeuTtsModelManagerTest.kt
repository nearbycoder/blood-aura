package com.bloodaura.neutts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NeuTtsModelManagerTest {

    private fun fakeClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()

    private fun okResponse(request: Request, body: ResponseBody): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body)
            .build()

    private fun bodyOf(bytes: ByteArray, declaredLength: Long): ResponseBody =
        object : ResponseBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = declaredLength
            override fun source(): BufferedSource = Buffer().write(bytes)
        }

    private fun writeGguf(file: File) {
        file.parentFile?.mkdirs()
        file.writeBytes("GGUF".toByteArray() + byteArrayOf(0, 0, 0, 1))
    }

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun voiceBytes(frames: Int = 1, width: Int = 512, events: Int = 1): ByteArray =
        ByteBuffer.allocate(16 + 512 * 4 + 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("MTV1".toByteArray())
            putInt(frames)
            putInt(width)
            putInt(events)
            putInt(capacity() - 4, -1)
        }.array()

    @Test fun deferredCheckReadsTheCurrentFilesOnceAndKeepsLaterInstallResults() = runBlocking {
        val dir = tempDir("neutts-startup")
        try {
            val client = fakeClient { throw java.net.UnknownHostException() }
            val manager = NeuTtsModelManager.forTesting(dir, client, deferInspection = true)
            assertEquals(NeuTtsInstallState.Checking, manager.state.value)
            writeGguf(manager.backboneFile)
            writeGguf(manager.decoderFile)
            manager.voicesDir.mkdirs()
            manager.stockVoiceFile("amelia").writeBytes(voiceBytes())
            manager.checkInstalledFiles()
            assertEquals(setOf("amelia"), manager.state.value.installedFiles()?.stockVoiceIds)
            assertTrue(manager.downloadVoices(listOf("oscar")).isFailure)
            manager.checkInstalledFiles()
            assertTrue(manager.state.value is NeuTtsInstallState.Error)
            assertEquals(setOf("amelia"), manager.state.value.installedFiles()?.stockVoiceIds)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun inspectInstallOnlyCountsCompleteCatalogVoices() {
        val dir = tempDir("neutts-inspect")
        try {
            val manager = NeuTtsModelManager.forTesting(dir)
            writeGguf(manager.backboneFile)
            writeGguf(manager.decoderFile)
            manager.voicesDir.mkdirs()
            manager.stockVoiceFile("amelia").writeBytes(voiceBytes())
            manager.stockVoiceFile("unknown").writeBytes(voiceBytes())
            for (invalid in listOf(
                ByteArray(2100), voiceBytes().dropLast(1).toByteArray(), voiceBytes(0),
                voiceBytes(-1), voiceBytes(width = 511), voiceBytes(events = 0), voiceBytes(events = -1),
            )) {
                manager.stockVoiceFile("oscar").writeBytes(invalid)
                val ready = manager.refreshState() as NeuTtsInstallState.Ready
                assertEquals(setOf("amelia"), ready.stockVoiceIds)
                assertEquals(1, ready.voiceFileCount)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun offlineInstallerShowsAnActionableMessageWithoutNetworkDiagnostics() = runBlocking {
        val dir = tempDir("neutts-offline")
        try {
            val client = fakeClient { throw java.net.UnknownHostException("transport detail") }
            val manager = NeuTtsModelManager.forTesting(dir, client)
            val result = manager.downloadVoices(listOf("amelia"))
            assertTrue(result.exceptionOrNull() is java.net.UnknownHostException)
            val state = manager.state.value as NeuTtsInstallState.Error
            assertTrue(state.message.contains("connection"))
            assertFalse(state.message.contains("transport detail"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun invalidVoiceCannotReplaceAWorkingVoiceOrHideOtherInstalledFiles() = runBlocking {
        val dir = tempDir("neutts-repair")
        try {
            val broken = voiceBytes(frames = 100)
            val manager = NeuTtsModelManager.forTesting(dir, fakeClient { okResponse(it, bodyOf(broken, broken.size.toLong())) })
            writeGguf(manager.backboneFile)
            writeGguf(manager.decoderFile)
            manager.voicesDir.mkdirs()
            val installed = manager.stockVoiceFile("oscar")
            installed.writeBytes(voiceBytes())
            val result = manager.downloadVoices(listOf("oscar"), overwrite = true)
            assertTrue(result.isFailure)
            val error = manager.state.value as NeuTtsInstallState.Error
            assertEquals(setOf("oscar"), error.installed?.stockVoiceIds)
            assertArrayEquals(voiceBytes(), installed.readBytes())
            assertFalse(File(manager.voicesDir, "oscar.mtv.part").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun truncatedVoiceDownloadIsRejectedAndLeavesNoPartialFile() = runBlocking {
        val dir = tempDir("neutts-model-truncated")
        try {
            val declaredLength = 2_048L
            val truncatedBytes = ByteArray(600) { 1 }
            val client = fakeClient { request ->
                okResponse(request, bodyOf(truncatedBytes, declaredLength))
            }
            val manager = NeuTtsModelManager.forTesting(dir, client)

            val result = manager.downloadVoices(listOf("amelia"))

            assertTrue("truncated download must fail", result.isFailure)
            assertTrue(result.exceptionOrNull() is IOException)
            assertFalse(
                "truncated voice must not be committed",
                manager.stockVoiceFile("amelia").exists(),
            )
            assertFalse(
                "partial download must be cleaned up",
                File(manager.voicesDir, "amelia.mtv.part").exists(),
            )
            assertNull(manager.progress.value)
            assertTrue(manager.state.value is NeuTtsInstallState.Error)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun successfulVoiceDownloadRestoresInstallStateInsteadOfStayingDownloading() = runBlocking {
        val dir = tempDir("neutts-model-voices-state")
        try {
            val voiceBytes = voiceBytes()
            val client = fakeClient { request ->
                okResponse(request, bodyOf(voiceBytes, voiceBytes.size.toLong()))
            }
            val manager = NeuTtsModelManager.forTesting(dir, client)
            writeGguf(manager.backboneFile)
            writeGguf(manager.decoderFile)
            assertTrue(manager.refreshState() is NeuTtsInstallState.Ready)

            val result = manager.downloadVoices(listOf("amelia"))

            assertTrue(result.isSuccess)
            assertEquals(1, result.getOrNull())
            assertTrue(manager.stockVoiceFile("amelia").length() >= 600L)
            assertTrue(
                "state must not stay Downloading after voices finish: ${manager.state.value}",
                manager.state.value is NeuTtsInstallState.Ready,
            )
            assertNull(manager.progress.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancelledVoiceDownloadRestoresInstallStateAndCleansPartialFile() = runBlocking {
        val dir = tempDir("neutts-model-cancel")
        try {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val chunk = ByteArray(64 * 1024) { 3 }
            val declaredLength = 200_000L
            val body = object : ResponseBody() {
                private var emitted = false
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength(): Long = declaredLength
                override fun source(): BufferedSource = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (!emitted) {
                            emitted = true
                            started.countDown()
                            release.await(5, TimeUnit.SECONDS)
                            val count = minOf(chunk.size.toLong(), byteCount).toInt()
                            sink.write(chunk, 0, count)
                            return count.toLong()
                        }
                        return -1L
                    }

                    override fun timeout(): Timeout = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
            }
            val client = fakeClient { request -> okResponse(request, body) }
            val manager = NeuTtsModelManager.forTesting(dir, client)
            writeGguf(manager.backboneFile)
            writeGguf(manager.decoderFile)
            assertTrue(manager.refreshState() is NeuTtsInstallState.Ready)

            val job = launch(Dispatchers.Default) {
                manager.downloadVoices(listOf("amelia"))
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()

            assertTrue(job.isCancelled)
            assertFalse(manager.stockVoiceFile("amelia").exists())
            assertFalse(File(manager.voicesDir, "amelia.mtv.part").exists())
            assertNull(manager.progress.value)
            assertTrue(
                "cancelled download must restore install state: ${manager.state.value}",
                manager.state.value is NeuTtsInstallState.Ready,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellationAtEndOfDownloadPreservesInstalledVoice() = runBlocking {
        val dir = tempDir("neutts-model-final-read")
        try {
            val download = Job()
            val body = object : ResponseBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = 600L
                override fun source(): BufferedSource = object : Source {
                    val data = Buffer().write(ByteArray(600) { 9 })
                    override fun read(sink: Buffer, byteCount: Long): Long =
                        data.read(sink, byteCount).also { if (it == -1L) download.cancel() }

                    override fun timeout(): Timeout = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
            }
            val manager = NeuTtsModelManager.forTesting(dir, fakeClient { okResponse(it, body) })
            val installed = manager.stockVoiceFile("amelia")
            val original = ByteArray(800) { 3 }
            installed.parentFile!!.mkdirs()
            installed.writeBytes(original)

            val job = launch(download) { manager.downloadVoices(listOf("amelia"), overwrite = true) }
            job.join()

            assertTrue(job.isCancelled)
            assertArrayEquals(original, installed.readBytes())
            assertEquals(listOf(installed), manager.voicesDir.listFiles()!!.toList())
            assertNull(manager.progress.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellingWhileWaitingForManifestClosesTheHttpCall() = runBlocking {
        val dir = tempDir("neutts-model-http-cancel")
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        try {
            val client = fakeClient {
                started.countDown()
                cancelled.await(5, TimeUnit.SECONDS)
                throw IOException("Request stopped")
            }.newBuilder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.countDown() }
            }).build()
            val manager = NeuTtsModelManager.forTesting(dir, client)
            val job = launch(Dispatchers.Default) { manager.downloadModel("test-token") }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancel()
            val closed = cancelled.await(2, TimeUnit.SECONDS)
            cancelled.countDown()
            job.join()
            assertTrue("Waiting request should close as soon as the download is cancelled", closed)
            assertFalse(manager.state.value is NeuTtsInstallState.Preparing)
            assertNull(manager.progress.value)
        } finally {
            cancelled.countDown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun verifiesMultiChunkModelBeforeReplacingAndReusesMatchingFiles() = runBlocking {
        val dir = tempDir("neutts-model-verify")
        try {
            val backbone = "GGUF".toByteArray() + ByteArray(141_195) { it.toByte() }
            val decoder = "GGUF".toByteArray() + ByteArray(89_435) { (it * 3).toByte() }
            val manifest = listOf(
                "${NeuTtsModelManager.sha256Hex(backbone)}  ${NeuTtsCatalog.FILE_BACKBONE}",
                "${NeuTtsModelManager.sha256Hex(decoder)}  ${NeuTtsCatalog.FILE_DECODER}",
            ).joinToString("\n").toByteArray()
            var attempts = 0
            val manager = NeuTtsModelManager.forTesting(dir, fakeClient { request ->
                val bytes = when (request.url.pathSegments.last()) {
                    NeuTtsCatalog.FILE_SHA256SUMS -> manifest
                    NeuTtsCatalog.FILE_BACKBONE ->
                        if (++attempts == 1) backbone.clone().also { it[it.lastIndex] = 1 } else backbone
                    else -> throw AssertionError("Unexpected download: ${request.url}")
                }
                okResponse(request, bodyOf(bytes, bytes.size.toLong()))
            })
            writeGguf(manager.backboneFile)
            val original = manager.backboneFile.readBytes()
            manager.decoderFile.writeBytes(decoder)
            val options = NeuTtsDownloadOptions(false, false, emptyList())

            val bad = manager.downloadModel("test-token", options)
            assertTrue(bad.exceptionOrNull()?.message.orEmpty().contains("SHA-256 mismatch"))
            assertArrayEquals(original, manager.backboneFile.readBytes())
            assertFalse(File(manager.rootDir, "${manager.backboneFile.name}.part").exists())
            assertTrue(manager.downloadModel("test-token", options).getOrThrow().modelFilesPresent)
            assertArrayEquals(backbone, manager.backboneFile.readBytes())
            assertTrue(manager.downloadModel("test-token", options).isSuccess)
            assertEquals(2, attempts)
            assertNull(manager.progress.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun inspectRequiresValidGgufHeadersAndCompleteJapaneseDictionary() {
        val dir = tempDir("neutts-model-inspect")
        try {
            val manager = NeuTtsModelManager.forTesting(dir)
            writeGguf(manager.decoderFile)
            manager.backboneFile.writeText("not-a-gguf")

            val invalidModelState = manager.refreshState()
            when (invalidModelState) {
                is NeuTtsInstallState.Ready -> assertFalse(invalidModelState.modelFilesPresent)
                is NeuTtsInstallState.NotInstalled -> assertTrue(
                    NeuTtsCatalog.FILE_BACKBONE in invalidModelState.missingModelFiles,
                )
                else -> throw AssertionError("unexpected state: $invalidModelState")
            }

            writeGguf(manager.backboneFile)
            manager.encoderFile.writeText("not-a-gguf")
            val invalidEncoder = manager.refreshState()
            assertTrue(invalidEncoder is NeuTtsInstallState.Ready)
            assertFalse((invalidEncoder as NeuTtsInstallState.Ready).hasVoiceEncoder)
            writeGguf(manager.encoderFile)
            val validEncoder = manager.refreshState()
            assertTrue(validEncoder is NeuTtsInstallState.Ready)
            assertTrue((validEncoder as NeuTtsInstallState.Ready).hasVoiceEncoder)

            File(manager.japaneseDir, "sys.dic").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(16) { 1 })
            }
            val partialJapanese = manager.refreshState()
            assertNotNull(partialJapanese)
            assertTrue(partialJapanese is NeuTtsInstallState.Ready)
            assertFalse(
                "only sys.dic must not count as a complete Japanese dictionary",
                (partialJapanese as NeuTtsInstallState.Ready).hasJapaneseDictionary,
            )

            NeuTtsCatalog.JAPANESE_DICTIONARY_FILES
                .filter { it != "sys.dic" }
                .forEach { name ->
                    File(manager.japaneseDir, name).writeBytes(ByteArray(4) { 1 })
                }
            val completeJapanese = manager.refreshState()
            assertTrue(completeJapanese is NeuTtsInstallState.Ready)
            assertTrue((completeJapanese as NeuTtsInstallState.Ready).hasJapaneseDictionary)
        } finally {
            dir.deleteRecursively()
        }
    }
}
