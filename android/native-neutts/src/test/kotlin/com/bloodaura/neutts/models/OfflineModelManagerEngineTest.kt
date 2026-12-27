package com.bloodaura.neutts.models

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class OfflineModelManagerEngineTest {

    private lateinit var tempDir: File
    private lateinit var rootDir: File
    private lateinit var sourceDir: File
    private var now: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("offline-model-manager-test").toFile()
        rootDir = File(tempDir, "models-root")
        sourceDir = File(tempDir, "sources")
        sourceDir.mkdirs()
        now = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // ------------------------------------------------------------ helpers

    private fun createEngine(
        quotaBytes: Long = OfflineModelManagerEngine.DEFAULT_QUOTA_BYTES,
        catalog: List<ModelPackSpec> = OfflineModelCatalog.defaultPacks,
    ): OfflineModelManagerEngine = OfflineModelManagerEngine(
        rootDir = rootDir,
        quotaBytes = quotaBytes,
        clock = { now },
        catalog = catalog,
    )

    private fun bytes(size: Int, seed: Int = 1): ByteArray =
        ByteArray(size) { i -> ((i * 31 + seed * 17) and 0xFF).toByte() }

    private fun writeSource(name: String, content: ByteArray): File {
        val file = File(sourceDir, name)
        file.parentFile?.mkdirs()
        file.writeBytes(content)
        return file
    }

    private fun spec(
        id: String,
        content: ByteArray,
        kind: OfflineModelKind = OfflineModelKind.NEUTTS_TTS_GGUF,
        fileName: String = "$id.bin",
        sizeBytes: Long = content.size.toLong(),
        sha256: String = OfflineModelManagerEngine.sha256Hex(content),
        language: String? = null,
        quantization: String? = null,
        variant: String? = null,
        version: String = "1",
        required: Boolean = false,
    ): ModelPackSpec = ModelPackSpec(
        id = id,
        displayName = "Pack $id",
        kind = kind,
        fileName = fileName,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        language = language,
        quantization = quantization,
        variant = variant,
        version = version,
        required = required,
    )

    private fun activate(
        engine: OfflineModelManagerEngine,
        spec: ModelPackSpec,
        content: ByteArray,
        sourceName: String = "${spec.id}-${System.nanoTime()}.bin",
    ): ModelActivationResult = engine.activate(spec, writeSource(sourceName, content))

    private fun assertNoStagingFiles() {
        val staging = File(rootDir, ".staging")
        val files = staging.walkTopDown().filter { it.isFile }.toList()
        assertTrue("Expected no staged files, found $files", files.isEmpty())
    }

    // ------------------------------------------------------------ catalogue

    @Test
    fun `default quota is two gibibytes`() {
        assertEquals(2L * 1024L * 1024L * 1024L, OfflineModelManagerEngine.DEFAULT_QUOTA_BYTES)
        assertEquals(OfflineModelManagerEngine.DEFAULT_QUOTA_BYTES, OfflineModelCatalog.DEFAULT_QUOTA_BYTES)
    }

    @Test
    fun `catalogue covers TTS quantisations whisper variants wake word and nine language packs`() {
        val packs = OfflineModelCatalog.defaultPacks
        val tts = packs.filter { it.kind == OfflineModelKind.NEUTTS_TTS_GGUF }
        assertEquals(
            setOf(TtsQuantization.Q4_K_M.name, TtsQuantization.Q8_0.name),
            tts.mapNotNull { it.quantization }.toSet(),
        )
        assertEquals(2, tts.size)

        val stt = packs.filter { it.kind == OfflineModelKind.WHISPER_STT }
        assertEquals(
            setOf(WhisperVariant.TINY.name, WhisperVariant.BASE.name),
            stt.mapNotNull { it.variant }.toSet(),
        )
        assertEquals(2, stt.size)

        val wake = packs.filter { it.kind == OfflineModelKind.WAKE_WORD }
        assertEquals(1, wake.size)

        val voices = packs.filter { it.kind == OfflineModelKind.VOICE_CLONE }
        assertEquals(9, voices.size)
        assertEquals(
            setOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh"),
            voices.mapNotNull { it.language }.toSet(),
        )
        assertTrue(voices.all { it.fileName.endsWith(".mtv") })

        packs.forEach { pack ->
            assertTrue("Bad id ${pack.id}", Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}").matches(pack.id))
            assertTrue("Bad sha for ${pack.id}", OfflineModelManagerEngine.isValidSha256Hex(pack.sha256))
            assertTrue("Bad size for ${pack.id}", pack.sizeBytes > 0L)
            assertFalse("File name must not contain directories", pack.fileName.contains('/'))
        }
    }

    @Test
    fun `catalogue lookup helpers normalise language tags`() {
        assertEquals(OfflineModelKind.VOICE_CLONE, OfflineModelCatalog.voiceClonePack("en-GB")?.kind)
        assertEquals("voice-clone-en", OfflineModelCatalog.voiceClonePack("en-GB")?.id)
        assertEquals("voice-clone-pt", OfflineModelCatalog.voiceClonePack("pt_BR")?.id)
        assertEquals("voice-clone-zh", OfflineModelCatalog.voiceClonePack("zh-Hans-CN")?.id)
        assertNull(OfflineModelCatalog.voiceClonePack("xx"))
        assertNull(OfflineModelCatalog.voiceClonePack("  "))
        assertNull(OfflineModelCatalog.normalizeLanguage("klingon"))

        assertEquals(TtsQuantization.Q4_K_M.name, OfflineModelCatalog.ttsPack(TtsQuantization.Q4_K_M).quantization)
        assertEquals(TtsQuantization.Q8_0.name, OfflineModelCatalog.ttsPack(TtsQuantization.Q8_0).quantization)
        assertEquals("whisper-tiny", OfflineModelCatalog.sttPack(WhisperVariant.TINY).id)
        assertEquals("whisper-base", OfflineModelCatalog.sttPack(WhisperVariant.BASE).id)
        assertEquals(OfflineModelKind.WAKE_WORD, OfflineModelCatalog.wakeWord().kind)
        assertNotNull(OfflineModelCatalog.specFor("neutts-mini-q8_0"))
        assertNull(OfflineModelCatalog.specFor("does-not-exist"))
        assertEquals(1, OfflineModelCatalog.packsForLanguage("en").size)
        assertEquals("voice-clone-en", OfflineModelCatalog.packsForLanguage("en-GB").single().id)
        assertTrue(OfflineModelCatalog.packsForLanguage("xx").isEmpty())
    }

    // ------------------------------------------------------------ activation

    @Test
    fun `activate verifies digest and promotes pack atomically`() {
        val engine = createEngine()
        val content = bytes(1024, seed = 7)
        val packSpec = spec("neutts-mini-q8_0", content, quantization = "Q8_0", required = true)

        val result = activate(engine, packSpec, content)

        assertTrue(result is ModelActivationResult.Activated)
        result as ModelActivationResult.Activated
        assertEquals("neutts-mini-q8_0", result.pack.packId)
        assertEquals(1024L, result.pack.sizeBytes)
        assertEquals(OfflineModelManagerEngine.sha256Hex(content), result.pack.sha256)
        assertEquals(now, result.pack.installedAtEpochMs)
        assertNull(result.replacedPackId)
        assertEquals(1024L, result.usedBytes)
        assertEquals(OfflineModelManagerEngine.DEFAULT_QUOTA_BYTES, result.quotaBytes)

        val file = engine.activeFile("neutts-mini-q8_0")
        assertNotNull(file)
        assertTrue(file!!.isFile)
        assertTrue(content.contentEquals(file.readBytes()))

        val inv = engine.inventory
        assertEquals(1, inv.activePacks.size)
        assertEquals(1024L, inv.usedBytes)
        assertEquals(inv.quotaBytes - 1024L, inv.freeBytes)
        assertFalse(inv.overQuota)
        assertNull(inv.lastKnownGood("neutts-mini-q8_0"))
        assertNotNull(inv.activePack("neutts-mini-q8_0"))
        assertEquals(result.pack, inv.activePack("neutts-mini-q8_0"))
        assertNoStagingFiles()
    }

    @Test
    fun `uppercase expected digest is accepted and stored lowercase`() {
        val engine = createEngine()
        val content = bytes(512, seed = 3)
        val packSpec = spec(
            "case-test",
            content,
            sha256 = OfflineModelManagerEngine.sha256Hex(content).uppercase(),
        )
        val result = activate(engine, packSpec, content)
        assertTrue(result is ModelActivationResult.Activated)
        result as ModelActivationResult.Activated
        assertEquals(OfflineModelManagerEngine.sha256Hex(content).lowercase(), result.pack.sha256)
    }

    @Test
    fun `sha mismatch is rejected without touching active pack`() {
        val engine = createEngine()
        val good = bytes(700, seed = 1)
        val goodSpec = spec("tts", good)
        assertTrue(activate(engine, goodSpec, good) is ModelActivationResult.Activated)

        val tampered = bytes(700, seed = 2)
        val badSpec = spec("tts", good, version = "2")
        val result = engine.activate(badSpec, writeSource("tampered.bin", tampered))

        assertTrue(result is ModelActivationResult.VerificationFailed)
        result as ModelActivationResult.VerificationFailed
        assertEquals("tts", result.packId)
        assertEquals(goodSpec.sha256.lowercase(), result.expectedSha256)
        assertEquals(OfflineModelManagerEngine.sha256Hex(tampered), result.actualSha256)
        assertTrue(result.reason.contains("SHA-256"))
        assertFalse(result.rolledBackToLastKnownGood)
        assertNull(result.restoredPack)

        // Original active remains intact and is still the only version.
        val inv = engine.inventory
        assertEquals("1", inv.activePack("tts")?.version)
        assertNull(inv.lastKnownGood("tts"))
        assertEquals(700L, inv.usedBytes)
        assertTrue(good.contentEquals(engine.activeFile("tts")!!.readBytes()))
        assertNoStagingFiles()
    }

    @Test
    fun `fresh activation with sha mismatch leaves no active or staged data`() {
        val engine = createEngine()
        val expected = bytes(400, seed = 1)
        val actual = bytes(400, seed = 2)
        val result = engine.activate(spec("fresh", expected), writeSource("bad.bin", actual))

        assertTrue(result is ModelActivationResult.VerificationFailed)
        assertTrue(engine.inventory.activePacks.isEmpty())
        assertEquals(0L, engine.inventory.usedBytes)
        assertNoStagingFiles()
        assertNull(engine.activeFile("fresh"))
    }

    @Test
    fun `size mismatch is rejected before staging and reports actual digest`() {
        val engine = createEngine()
        val content = bytes(300, seed = 5)
        val badSizeSpec = spec("sized", content, sizeBytes = 301L)
        val result = engine.activate(badSizeSpec, writeSource("sized.bin", content))

        assertTrue(result is ModelActivationResult.VerificationFailed)
        result as ModelActivationResult.VerificationFailed
        assertTrue(result.reason.contains("Size mismatch"))
        assertEquals(OfflineModelManagerEngine.sha256Hex(content), result.actualSha256)
        assertTrue(engine.inventory.activePacks.isEmpty())
        assertNoStagingFiles()
    }

    @Test
    fun `missing source returns SourceMissing`() {
        val engine = createEngine()
        val content = bytes(100)
        val result = engine.activate(spec("missing", content), File(sourceDir, "nope.bin"))
        assertTrue(result is ModelActivationResult.SourceMissing)
        result as ModelActivationResult.SourceMissing
        assertEquals("missing", result.packId)
        assertTrue(engine.inventory.activePacks.isEmpty())
        assertEquals(0L, engine.inventory.usedBytes)
    }

    @Test
    fun `invalid specs are rejected with InvalidSpec`() {
        val engine = createEngine()
        val content = bytes(64)
        val source = writeSource("valid.bin", content)

        val invalidSpecs = listOf(
            spec("bad", content, sha256 = "abc"),
            spec("bad", content, sha256 = "z".repeat(64)),
            spec("../escape", content),
            spec("a/b", content),
            spec("dots", content, fileName = "../evil.gguf"),
            spec("slash", content, fileName = "nested/file.gguf"),
            spec("negative", content, sizeBytes = -1L),
            spec("", content),
            spec("clone", content, kind = OfflineModelKind.VOICE_CLONE, language = "xx"),
            spec("ttsquant", content, kind = OfflineModelKind.NEUTTS_TTS_GGUF, quantization = "Q3_K"),
            spec("sttvariant", content, kind = OfflineModelKind.WHISPER_STT, variant = "large"),
        )
        invalidSpecs.forEach { bad ->
            val result = engine.activate(bad, source)
            assertTrue("Expected InvalidSpec for ${bad.id}", result is ModelActivationResult.InvalidSpec)
        }
        assertTrue(engine.inventory.activePacks.isEmpty())
        assertEquals(0L, engine.inventory.usedBytes)
        assertFalse(File(tempDir, "escape").exists())
        assertNoStagingFiles()
    }

    @Test
    fun `install is an alias for activate`() {
        val engine = createEngine()
        val content = bytes(128)
        val result = engine.install(spec("alias", content), writeSource("alias.bin", content))
        assertTrue(result is ModelActivationResult.Activated)
        assertNotNull(engine.activeFile("alias"))
    }

    // ------------------------------------------------------------ quota

    @Test
    fun `activation over quota is rejected and suggests reclamation`() {
        val engine = createEngine(quotaBytes = 1000L)
        val existingBytes = bytes(300, seed = 1)
        val existingSpec = spec(
            "voice-clone-fr",
            existingBytes,
            kind = OfflineModelKind.VOICE_CLONE,
            language = "fr",
        )
        assertTrue(activate(engine, existingSpec, existingBytes) is ModelActivationResult.Activated)

        val largeBytes = bytes(800, seed = 2)
        val largeSpec = spec("large", largeBytes)
        val result = engine.activate(largeSpec, writeSource("large.bin", largeBytes))

        assertTrue(result is ModelActivationResult.QuotaExceeded)
        result as ModelActivationResult.QuotaExceeded
        assertEquals("large", result.packId)
        assertEquals(1100L, result.requiredBytes)
        assertEquals(700L, result.availableBytes)
        assertEquals(100L, result.overflowBytes)
        assertTrue(result.suggestions.any { it.packId == "voice-clone-fr" })
        assertTrue(result.suggestions.all { it.reclaimableBytes > 0L })

        val inv = engine.inventory
        assertEquals(1, inv.activePacks.size)
        assertEquals(300L, inv.usedBytes)
        assertNull(engine.activeFile("large"))
        assertNoStagingFiles()
    }

    @Test
    fun `activation exactly at quota succeeds`() {
        val engine = createEngine(quotaBytes = 1000L)
        val content = bytes(1000, seed = 4)
        val result = activate(engine, spec("exact", content), content)
        assertTrue(result is ModelActivationResult.Activated)
        assertEquals(1000L, engine.inventory.usedBytes)
        assertEquals(0L, engine.inventory.freeBytes)
        assertFalse(engine.inventory.overQuota)
    }

    @Test
    fun `replacing active pack accounts for discarded last-known-good in quota projection`() {
        val engine = createEngine(quotaBytes = 1300L)
        val v1 = bytes(500, seed = 1)
        val s1 = spec("tts", v1, version = "1")
        assertTrue(activate(engine, s1, v1) is ModelActivationResult.Activated)

        val v2 = bytes(600, seed = 2)
        val s2 = spec("tts", v2, version = "2")
        assertTrue(activate(engine, s2, v2) is ModelActivationResult.Activated)
        // active v2 (600) + lkg v1 (500) = 1100 used
        assertEquals(1100L, engine.inventory.usedBytes)
        assertEquals("1", engine.inventory.lastKnownGood("tts")?.version)

        // Replacing v2 would drop old lkg v1 and keep v2 as lkg:
        // projected = new 700 + old active 600 = 1300, fits exactly.
        val v3 = bytes(700, seed = 3)
        val s3 = spec("tts", v3, version = "3")
        val result = activate(engine, s3, v3)
        assertTrue("Expected activation at exact projected quota, got $result", result is ModelActivationResult.Activated)
        val inv = engine.inventory
        assertEquals("3", inv.activePack("tts")?.version)
        assertEquals("2", inv.lastKnownGood("tts")?.version)
        assertEquals(1300L, inv.usedBytes)
        // Old lkg v1 file is gone, only v3 active and v2 lkg remain.
        assertEquals(2, rootDir.resolve("packs/tts").walkTopDown().filter { it.isFile }.count())
    }

    @Test
    fun `replacement over quota preserves previous active and lkg`() {
        val engine = createEngine(quotaBytes = 1000L)
        val v1 = bytes(400, seed = 1)
        val s1 = spec("tts", v1, version = "1")
        assertTrue(activate(engine, s1, v1) is ModelActivationResult.Activated)
        val v2 = bytes(500, seed = 2)
        val s2 = spec("tts", v2, version = "2")
        assertTrue(activate(engine, s2, v2) is ModelActivationResult.Activated)

        val tooBig = bytes(1001, seed = 3)
        val result = engine.activate(spec("tts", tooBig, version = "3"), writeSource("big.bin", tooBig))
        assertTrue(result is ModelActivationResult.QuotaExceeded)
        val inv = engine.inventory
        assertEquals("2", inv.activePack("tts")?.version)
        assertEquals("1", inv.lastKnownGood("tts")?.version)
        assertTrue(v2.contentEquals(engine.activeFile("tts")!!.readBytes()))
        assertTrue(v1.contentEquals(engine.lastKnownGoodFile("tts")!!.readBytes()))
        assertNoStagingFiles()
    }

    // ------------------------------------------------------------ rollback + verify

    @Test
    fun `explicit rollback restores last-known-good and clears backup`() {
        val engine = createEngine()
        val v1 = bytes(500, seed = 1)
        val v2 = bytes(600, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)

        val rollback = engine.rollbackToLastKnownGood("tts")
        assertTrue(rollback is RollbackResult.RolledBack)
        rollback as RollbackResult.RolledBack
        assertEquals("1", rollback.pack.version)
        assertEquals("tts", rollback.replacedActivePackId)

        val inv = engine.inventory
        assertEquals("1", inv.activePack("tts")?.version)
        assertNull(inv.lkgPackOrNull("tts"))
        assertEquals(500L, inv.usedBytes)
        assertTrue(v1.contentEquals(engine.activeFile("tts")!!.readBytes()))
        assertNull(engine.lastKnownGoodFile("tts"))

        val again = engine.rollbackToLastKnownGood("tts")
        assertTrue(again is RollbackResult.NoLastKnownGood)
    }

    @Test
    fun `rollback without backup returns NoLastKnownGood`() {
        val engine = createEngine()
        val content = bytes(100)
        assertTrue(activate(engine, spec("only", content), content) is ModelActivationResult.Activated)
        val result = engine.rollbackToLastKnownGood("only")
        assertTrue(result is RollbackResult.NoLastKnownGood)
        assertNotNull(engine.activeFile("only"))
    }

    @Test
    fun `verifyPack returns valid for healthy active pack`() {
        val engine = createEngine()
        val content = bytes(256)
        assertTrue(activate(engine, spec("healthy", content), content) is ModelActivationResult.Activated)
        val result = engine.verifyPack("healthy")
        assertTrue(result.valid)
        assertFalse(result.rolledBack)
        assertTrue(result.usable)
        assertEquals("healthy", result.restoredPack?.packId)
        assertEquals(OfflineModelManagerEngine.sha256Hex(content), result.actualSha256)
    }

    @Test
    fun `verifyPack rejects unknown pack`() {
        val engine = createEngine()
        val result = engine.verifyPack("unknown")
        assertFalse(result.valid)
        assertFalse(result.rolledBack)
        assertFalse(result.usable)
        assertNull(result.restoredPack)
    }

    @Test
    fun `verifyPack rolls back corrupt active to last-known-good`() {
        val engine = createEngine()
        val v1 = bytes(500, seed = 1)
        val v2 = bytes(600, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)

        val active = engine.activeFile("tts")!!
        active.writeBytes(bytes(600, seed = 99))

        val result = engine.verifyPack("tts")
        assertFalse(result.valid)
        assertTrue(result.rolledBack)
        assertTrue(result.usable)
        assertEquals("1", result.restoredPack?.version)
        assertEquals(OfflineModelManagerEngine.sha256Hex(bytes(600, seed = 99)), result.actualSha256)

        val inv = engine.inventory
        assertEquals("1", inv.activePack("tts")?.version)
        assertNull(inv.lkgPackOrNull("tts"))
        assertEquals(500L, inv.usedBytes)
        assertTrue(v1.contentEquals(engine.activeFile("tts")!!.readBytes()))
    }

    @Test
    fun `verifyPack removes corrupt active when no valid backup exists`() {
        val engine = createEngine()
        val content = bytes(400, seed = 1)
        assertTrue(activate(engine, spec("solo", content), content) is ModelActivationResult.Activated)
        engine.activeFile("solo")!!.writeBytes(bytes(400, seed = 2))

        val result = engine.verifyPack("solo")
        assertFalse(result.valid)
        assertFalse(result.rolledBack)
        assertFalse(result.usable)
        assertNull(result.restoredPack)
        assertTrue(engine.inventory.activePacks.isEmpty())
        assertNull(engine.activeFile("solo"))
        assertEquals(0L, engine.inventory.usedBytes)
    }

    @Test
    fun `verifyPack removes corrupt active when backup is also corrupt`() {
        val engine = createEngine()
        val v1 = bytes(300, seed = 1)
        val v2 = bytes(400, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)
        engine.activeFile("tts")!!.writeBytes(bytes(400, seed = 3))
        engine.lastKnownGoodFile("tts")!!.writeBytes(bytes(300, seed = 4))

        val result = engine.verifyPack("tts")
        assertFalse(result.valid)
        assertFalse(result.rolledBack)
        assertTrue(engine.inventory.activePacks.isEmpty())
    }

    @Test
    fun `explicit rollback fails when backup digest no longer matches`() {
        val engine = createEngine()
        val v1 = bytes(200, seed = 1)
        val v2 = bytes(300, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)
        engine.lastKnownGoodFile("tts")!!.writeBytes(bytes(200, seed = 5))

        val result = engine.rollbackToLastKnownGood("tts")
        assertTrue(result is RollbackResult.VerificationFailed)
        // Active v2 remains untouched.
        assertEquals("2", engine.inventory.activePack("tts")?.version)
        assertTrue(v2.contentEquals(engine.activeFile("tts")!!.readBytes()))
    }

    @Test
    fun `verifyAll repairs multiple packs independently`() {
        val engine = createEngine()
        val a = bytes(200, seed = 1)
        val b1 = bytes(300, seed = 2)
        val b2 = bytes(350, seed = 3)
        val c = bytes(400, seed = 4)
        assertTrue(activate(engine, spec("a", a), a) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("b", b1, version = "1"), b1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("b", b2, version = "2"), b2) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("c", c), c) is ModelActivationResult.Activated)

        engine.activeFile("b")!!.writeBytes(bytes(350, seed = 9))
        engine.activeFile("c")!!.writeBytes(bytes(400, seed = 9))

        val results = engine.verifyAll().associateBy { it.packId }
        assertEquals(setOf("a", "b", "c"), results.keys)
        assertTrue(results["a"]!!.valid)
        assertTrue(results["b"]!!.rolledBack)
        assertFalse(results["b"]!!.valid)
        assertFalse(results["c"]!!.usable)

        val inv = engine.inventory
        assertEquals(setOf("a", "b"), inv.activePacks.map { it.packId }.toSet())
        assertEquals("1", inv.activePack("b")?.version)
        // a (200) + rolled-back b1 (300) only.
        assertEquals(500L, inv.usedBytes)
    }

    @Test
    fun `failed activation rolls back to last-known-good when active was corrupt`() {
        val engine = createEngine()
        val v1 = bytes(200, seed = 1)
        val v2 = bytes(300, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)

        // Corrupt the active copy so the failed activation must repair it.
        engine.activeFile("tts")!!.writeBytes(bytes(300, seed = 8))
        val bad = bytes(250, seed = 9)
        val badSpec = spec("tts", bytes(250, seed = 7), version = "3")
        val result = engine.activate(badSpec, writeSource("bad-v3.bin", bad))

        assertTrue(result is ModelActivationResult.VerificationFailed)
        result as ModelActivationResult.VerificationFailed
        assertTrue(result.rolledBackToLastKnownGood)
        assertEquals("1", result.restoredPack?.version)
        assertEquals("1", engine.inventory.activePack("tts")?.version)
        assertNull(engine.inventory.lkgPackOrNull("tts"))
        assertTrue(v1.contentEquals(engine.activeFile("tts")!!.readBytes()))
        assertNoStagingFiles()
    }

    // ------------------------------------------------------------ reclamation

    private fun buildMixedInstall(engine: OfflineModelManagerEngine): Map<String, ModelPackSpec> {
        val specs = mutableMapOf<String, ModelPackSpec>()
        // TTS Q8 with an LKG backup (v1 500 -> v2 600).
        val q8v1 = bytes(500, seed = 1)
        val q8Spec1 = spec(
            "neutts-mini-q8_0",
            q8v1,
            kind = OfflineModelKind.NEUTTS_TTS_GGUF,
            quantization = "Q8_0",
            version = "1",
            required = true,
        )
        val q8v2 = bytes(600, seed = 2)
        val q8Spec2 = spec(
            "neutts-mini-q8_0",
            q8v2,
            kind = OfflineModelKind.NEUTTS_TTS_GGUF,
            quantization = "Q8_0",
            version = "2",
            required = true,
        )
        assertTrue(activate(engine, q8Spec1, q8v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, q8Spec2, q8v2) is ModelActivationResult.Activated)
        specs["neutts-mini-q8_0"] = q8Spec2

        val q4 = bytes(400, seed = 3)
        val q4Spec = spec(
            "neutts-mini-q4_k_m",
            q4,
            kind = OfflineModelKind.NEUTTS_TTS_GGUF,
            quantization = "Q4_K_M",
            required = false,
        )
        assertTrue(activate(engine, q4Spec, q4) is ModelActivationResult.Activated)
        specs["neutts-mini-q4_k_m"] = q4Spec

        val tiny = bytes(300, seed = 4)
        val tinySpec = spec(
            "whisper-tiny",
            tiny,
            kind = OfflineModelKind.WHISPER_STT,
            variant = "TINY",
            required = true,
        )
        assertTrue(activate(engine, tinySpec, tiny) is ModelActivationResult.Activated)
        specs["whisper-tiny"] = tinySpec

        val base = bytes(350, seed = 5)
        val baseSpec = spec(
            "whisper-base",
            base,
            kind = OfflineModelKind.WHISPER_STT,
            variant = "BASE",
            required = false,
        )
        assertTrue(activate(engine, baseSpec, base) is ModelActivationResult.Activated)
        specs["whisper-base"] = baseSpec

        val wake = bytes(100, seed = 6)
        val wakeSpec = spec("wake-word", wake, kind = OfflineModelKind.WAKE_WORD, required = true)
        assertTrue(activate(engine, wakeSpec, wake) is ModelActivationResult.Activated)
        specs["wake-word"] = wakeSpec

        val en = bytes(200, seed = 7)
        val enSpec = spec(
            "voice-clone-en",
            en,
            kind = OfflineModelKind.VOICE_CLONE,
            language = "en",
        )
        assertTrue(activate(engine, enSpec, en) is ModelActivationResult.Activated)
        specs["voice-clone-en"] = enSpec

        val de = bytes(250, seed = 8)
        val deSpec = spec(
            "voice-clone-de",
            de,
            kind = OfflineModelKind.VOICE_CLONE,
            language = "de",
        )
        assertTrue(activate(engine, deSpec, de) is ModelActivationResult.Activated)
        specs["voice-clone-de"] = deSpec
        return specs
    }

    @Test
    fun `reclamation suggestions report stale backups unused languages and duplicates`() {
        val engine = createEngine()
        buildMixedInstall(engine)

        val suggestions = engine.reclamationSuggestions(
            activeLanguages = setOf("en"),
            preferredTtsQuantization = "Q8_0",
            preferredSttVariant = "TINY",
        )
        val byKey = suggestions.associateBy { it.packId to it.reason }

        val lkg = byKey["neutts-mini-q8_0" to ReclamationReason.STALE_LAST_KNOWN_GOOD]
        assertNotNull(lkg)
        assertEquals(500L, lkg!!.reclaimableBytes)
        assertFalse(lkg.removesActivePack)

        val q4 = byKey["neutts-mini-q4_k_m" to ReclamationReason.DUPLICATE_QUANTIZATION]
        assertNotNull(q4)
        assertEquals(400L, q4!!.reclaimableBytes)
        assertTrue(q4.removesActivePack)

        val base = byKey["whisper-base" to ReclamationReason.DUPLICATE_VARIANT]
        assertNotNull(base)
        assertEquals(350L, base!!.reclaimableBytes)

        val de = byKey["voice-clone-de" to ReclamationReason.UNUSED_LANGUAGE_PACK]
        assertNotNull(de)
        assertEquals(250L, de!!.reclaimableBytes)

        // Active preferred/required packs are not reclaimable.
        assertFalse(suggestions.any { it.packId == "neutts-mini-q8_0" && it.removesActivePack })
        assertFalse(suggestions.any { it.packId == "whisper-tiny" })
        assertFalse(suggestions.any { it.packId == "voice-clone-en" })
        assertFalse(suggestions.any { it.packId == "wake-word" })

        // Ordered largest reclaimable bytes first.
        assertEquals(suggestions.map { it.reclaimableBytes }.sortedDescending(), suggestions.map { it.reclaimableBytes })
        assertEquals(500L, suggestions.first().reclaimableBytes)
    }

    @Test
    fun `preferred TTS and STT choices flip which duplicate is suggested`() {
        val engine = createEngine()
        buildMixedInstall(engine)

        val preferQ4 = engine.reclamationSuggestions(
            activeLanguages = setOf("en", "de"),
            preferredTtsQuantization = "Q4_K_M",
            preferredSttVariant = "BASE",
        )
        assertTrue(preferQ4.any { it.packId == "neutts-mini-q8_0" && it.reason == ReclamationReason.DUPLICATE_QUANTIZATION })
        assertFalse(preferQ4.any { it.packId == "neutts-mini-q4_k_m" && it.reason == ReclamationReason.DUPLICATE_QUANTIZATION })
        assertTrue(preferQ4.any { it.packId == "whisper-tiny" && it.reason == ReclamationReason.DUPLICATE_VARIANT })
        assertFalse(preferQ4.any { it.packId == "whisper-base" && it.reason == ReclamationReason.DUPLICATE_VARIANT })
        assertFalse(preferQ4.any { it.reason == ReclamationReason.UNUSED_LANGUAGE_PACK })
    }

    @Test
    fun `reclamation without preferences keeps required variants and suggests optional duplicate`() {
        val engine = createEngine()
        buildMixedInstall(engine)

        val suggestions = engine.reclamationSuggestions()
        assertTrue(suggestions.any { it.packId == "neutts-mini-q4_k_m" && it.reason == ReclamationReason.DUPLICATE_QUANTIZATION })
        assertTrue(suggestions.any { it.packId == "whisper-base" && it.reason == ReclamationReason.DUPLICATE_VARIANT })
        assertTrue(suggestions.any { it.packId == "voice-clone-en" && it.reason == ReclamationReason.UNUSED_LANGUAGE_PACK })
        assertTrue(suggestions.any { it.packId == "voice-clone-de" && it.reason == ReclamationReason.UNUSED_LANGUAGE_PACK })
        assertFalse(suggestions.any { it.packId == "neutts-mini-q8_0" && it.removesActivePack })
        assertFalse(suggestions.any { it.packId == "whisper-tiny" })
    }

    @Test
    fun `single installed core pack is never suggested for reclamation`() {
        val engine = createEngine()
        val tts = bytes(500)
        val stt = bytes(300)
        val wake = bytes(50)
        assertTrue(activate(engine, spec("only-tts", tts, kind = OfflineModelKind.NEUTTS_TTS_GGUF), tts) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("only-stt", stt, kind = OfflineModelKind.WHISPER_STT), stt) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("only-wake", wake, kind = OfflineModelKind.WAKE_WORD), wake) is ModelActivationResult.Activated)

        assertTrue(engine.reclamationSuggestions(activeLanguages = setOf("en")).isEmpty())
    }

    @Test
    fun `reclaim removes optional pack and frees quota`() {
        val engine = createEngine(quotaBytes = 1000L)
        val tts = bytes(500, seed = 1)
        assertTrue(activate(engine, spec("tts", tts, required = true), tts) is ModelActivationResult.Activated)
        val fr = bytes(300, seed = 2)
        assertTrue(
            activate(
                engine,
                spec("voice-clone-fr", fr, kind = OfflineModelKind.VOICE_CLONE, language = "fr"),
                fr,
            ) is ModelActivationResult.Activated,
        )
        val suggestion = engine.reclamationSuggestions(activeLanguages = setOf("en"))
            .first { it.packId == "voice-clone-fr" }

        val freed = engine.reclaim(suggestion)
        assertEquals(300L, freed)
        assertEquals(500L, engine.inventory.usedBytes)
        assertEquals(500L, engine.inventory.freeBytes)
        assertNull(engine.activeFile("voice-clone-fr"))
    }

    @Test
    fun `reclaiming stale backup preserves active model`() {
        val engine = createEngine()
        val v1 = bytes(400, seed = 1)
        val v2 = bytes(500, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)

        val suggestion = engine.reclamationSuggestions()
            .first { it.reason == ReclamationReason.STALE_LAST_KNOWN_GOOD }
        val freed = engine.reclaim(suggestion)

        assertEquals(400L, freed)
        assertEquals("2", engine.inventory.activePack("tts")?.version)
        assertNull(engine.inventory.lkgPackOrNull("tts"))
        assertEquals(500L, engine.inventory.usedBytes)
        assertTrue(v2.contentEquals(engine.activeFile("tts")!!.readBytes()))
    }

    @Test
    fun `discardLastKnownGood removes only the backup`() {
        val engine = createEngine()
        val v1 = bytes(400, seed = 1)
        val v2 = bytes(500, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)

        assertEquals(400L, engine.discardLastKnownGood("tts"))
        assertNull(engine.lastKnownGoodPack("tts"))
        assertNotNull(engine.activePack("tts"))
        assertEquals(0L, engine.discardLastKnownGood("tts"))
    }

    @Test
    fun `reclaimForFreeBytes applies suggestions until target reached`() {
        val engine = createEngine(quotaBytes = 1000L)
        val tts = bytes(500, seed = 1)
        assertTrue(activate(engine, spec("tts", tts, required = true), tts) is ModelActivationResult.Activated)
        val en = bytes(200, seed = 2)
        assertTrue(
            activate(
                engine,
                spec("voice-clone-en", en, kind = OfflineModelKind.VOICE_CLONE, language = "en"),
                en,
            ) is ModelActivationResult.Activated,
        )
        val de = bytes(300, seed = 3)
        assertTrue(
            activate(
                engine,
                spec("voice-clone-de", de, kind = OfflineModelKind.VOICE_CLONE, language = "de"),
                de,
            ) is ModelActivationResult.Activated,
        )
        // used 1000, free 0
        val applied = engine.reclaimForFreeBytes(targetFreeBytes = 250L, activeLanguages = setOf("en"))
        assertEquals(listOf("voice-clone-de"), applied.map { it.packId })
        assertTrue(engine.inventory.freeBytes >= 250L)
        assertNotNull(engine.activeFile("voice-clone-en"))
        assertNull(engine.activeFile("voice-clone-de"))
    }

    // ------------------------------------------------------------ persistence

    @Test
    fun `inventory persists and reloads across engine instances`() {
        val engine1 = createEngine(quotaBytes = 5000L)
        val v1 = bytes(400, seed = 1)
        val v2 = bytes(500, seed = 2)
        assertTrue(activate(engine1, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine1, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)
        val inv1 = engine1.inventory

        val inventoryFile = File(rootDir, "offline-model-inventory.json")
        assertTrue(inventoryFile.isFile)

        val engine2 = createEngine(quotaBytes = 5000L)
        val inv2 = engine2.inventory
        assertEquals(inv1.activePacks, inv2.activePacks)
        assertEquals(inv1.lastKnownGoodPacks, inv2.lastKnownGoodPacks)
        assertEquals(inv1.usedBytes, inv2.usedBytes)
        assertEquals(inv1.quotaBytes, inv2.quotaBytes)
        assertEquals("2", inv2.activePack("tts")?.version)
        assertEquals("1", inv2.lastKnownGood("tts")?.version)

        // Rollback still works on the reloaded engine.
        val rollback = engine2.rollbackToLastKnownGood("tts")
        assertTrue(rollback is RollbackResult.RolledBack)
        assertTrue(v1.contentEquals(engine2.activeFile("tts")!!.readBytes()))
    }

    @Test
    fun `inventory is serializable round trip`() {
        val engine = createEngine()
        val content = bytes(321, seed = 4)
        val spec = spec(
            "voice-clone-ja",
            content,
            kind = OfflineModelKind.VOICE_CLONE,
            language = "ja",
            version = "1.2.0",
        )
        assertTrue(activate(engine, spec, content) is ModelActivationResult.Activated)
        val inventory = engine.inventory

        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(OfflineModelInventory.serializer(), inventory)
        assertTrue(encoded.contains("\"schemaVersion\":1"))
        assertTrue(encoded.contains("\"quotaBytes\""))
        assertTrue(encoded.contains("voice-clone-ja"))

        val decoded = json.decodeFromString(OfflineModelInventory.serializer(), encoded)
        assertEquals(inventory, decoded)
        assertEquals(inventory.freeBytes, decoded.freeBytes)
        assertEquals(inventory.activeBytes, decoded.activeBytes)
        assertEquals("ja", decoded.activeForLanguage("ja-JP")?.language)
        assertEquals(1, decoded.activeOfKind(OfflineModelKind.VOICE_CLONE).size)
    }

    @Test
    fun `setQuotaBytes updates inventory and rejects non-positive budgets`() {
        val engine = createEngine(quotaBytes = 1000L)
        val content = bytes(300)
        assertTrue(activate(engine, spec("p", content), content) is ModelActivationResult.Activated)

        val updated = engine.setQuotaBytes(500L)
        assertEquals(500L, updated.quotaBytes)
        assertEquals(200L, updated.freeBytes)
        assertFalse(updated.overQuota)

        val low = engine.setQuotaBytes(100L)
        assertEquals(100L, low.quotaBytes)
        assertEquals(0L, low.freeBytes)
        assertTrue(low.overQuota)

        var threw = false
        try {
            engine.setQuotaBytes(0L)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(100L, engine.quotaBytes)
    }

    @Test
    fun `initial quota validation rejects non-positive values`() {
        var threw = false
        try {
            OfflineModelManagerEngine(rootDir = rootDir, quotaBytes = 0L)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `removePack frees all bytes and clears active and backup`() {
        val engine = createEngine()
        val v1 = bytes(300, seed = 1)
        val v2 = bytes(400, seed = 2)
        assertTrue(activate(engine, spec("tts", v1, version = "1"), v1) is ModelActivationResult.Activated)
        assertTrue(activate(engine, spec("tts", v2, version = "2"), v2) is ModelActivationResult.Activated)

        val freed = engine.removePack("tts")
        assertEquals(700L, freed)
        assertTrue(engine.inventory.activePacks.isEmpty())
        assertTrue(engine.inventory.lastKnownGoodPacks.isEmpty())
        assertEquals(0L, engine.inventory.usedBytes)
        assertEquals(0L, engine.removePack("tts"))
    }

    @Test
    fun `concurrent activations respect quota and consistent accounting`() {
        val engine = createEngine(quotaBytes = 10_000L)
        val threads = 4
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val ready = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)

        repeat(threads) { worker ->
            pool.execute {
                ready.countDown()
                try {
                    start.await(5, TimeUnit.SECONDS)
                    val content = bytes(1_000, seed = worker + 10)
                    val packSpec = spec("pack-$worker", content)
                    val result = engine.activate(packSpec, writeSource("pack-$worker.bin", content))
                    assertTrue("Worker $worker failed: $result", result is ModelActivationResult.Activated)
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
        assertNull(failure.get())

        val inv = engine.inventory
        assertEquals(4, inv.activePacks.size)
        assertEquals(4_000L, inv.usedBytes)
        assertEquals(6_000L, inv.freeBytes)
        assertNoStagingFiles()
    }

    // ------------------------------------------------------------ test helper

    private fun OfflineModelInventory.lkgPackOrNull(packId: String): InstalledModelPack? = lastKnownGood(packId)
}
