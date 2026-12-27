package com.bloodaura.openai.personas

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Base64

class PersonasAndMemoryTest {

    // ─────────────────────────── Persona catalog ───────────────────────────

    @Test
    fun `catalog exposes exactly five distinct personas with local NeuTTS voices`() {
        assertEquals(5, AuraPersonaCatalog.personas.size)
        assertEquals(5, AuraPersonaCatalog.personas.map { it.id }.toSet().size)
        assertEquals(5, AuraPersonaCatalog.personas.map { it.displayName }.toSet().size)
        // Prime/Director/Coach/Sensei have distinct fixed stock voices; Polyglot auto-selects per language.
        assertEquals(4, AuraPersonaCatalog.personas.map { it.defaultVoiceId }.toSet().size)

        val prime = AuraPersonaCatalog.persona("aura_prime")
        assertEquals("Aura Prime", prime.displayName)
        assertEquals("amelia", prime.defaultVoiceId)
        assertEquals("en", prime.defaultLanguage)

        val director = AuraPersonaCatalog.persona("director")
        assertEquals("Director", director.displayName)
        assertEquals("oscar", director.defaultVoiceId)
        assertEquals("en-GB", director.defaultLanguage)

        val coach = AuraPersonaCatalog.persona("coach")
        assertEquals("Coach", coach.displayName)
        assertEquals("felix", coach.defaultVoiceId)
        assertEquals("en", coach.defaultLanguage)

        val sensei = AuraPersonaCatalog.persona("sensei")
        assertEquals("Sensei", sensei.displayName)
        assertEquals("haruka", sensei.defaultVoiceId)
        assertEquals("en", sensei.defaultLanguage)
        assertEquals(listOf("en", "ja"), sensei.supportedLanguages)

        val polyglot = AuraPersonaCatalog.persona("polyglot")
        assertEquals("Polyglot", polyglot.displayName)
        assertTrue(polyglot.autoSwitchLanguage)
        assertEquals(9, polyglot.supportedLanguages.count { !it.contains('-') })
        assertEquals(
            setOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh"),
            AuraPersonaCatalog.baseLanguageCodes.toSet(),
        )
        assertTrue(polyglot.supportedLanguages.containsAll(AuraPersonaCatalog.baseLanguageCodes))
    }

    @Test
    fun `every persona has distinct non-blank spatial system instructions and greeting`() {
        val instructions = AuraPersonaCatalog.personas.map { it.systemInstructions }
        assertEquals(5, instructions.toSet().size)
        AuraPersonaCatalog.personas.forEach { persona ->
            assertTrue("${persona.id} instructions too short", persona.systemInstructions.length > 120)
            assertTrue("${persona.id} greeting blank", persona.greeting.isNotBlank())
            assertTrue("${persona.id} rate out of range", persona.defaultSpeechRate in 0.75f..1.5f)
            assertFalse("${persona.id} must not mention tool names", persona.systemInstructions.contains("function_call"))
        }
        // Persona character is visible in the instructions.
        assertTrue(AuraPersonaCatalog.AURA_PRIME.systemInstructions.contains("Jarvis", ignoreCase = true))
        assertTrue(AuraPersonaCatalog.DIRECTOR.systemInstructions.contains("cinema", ignoreCase = true))
        assertTrue(AuraPersonaCatalog.DIRECTOR.systemInstructions.contains("curvature", ignoreCase = true))
        assertTrue(AuraPersonaCatalog.COACH.systemInstructions.contains("120", ignoreCase = true))
        assertTrue(AuraPersonaCatalog.SENSEI.systemInstructions.contains("Focus Pod", ignoreCase = true))
        assertTrue(AuraPersonaCatalog.POLYGLOT.systemInstructions.contains("translat", ignoreCase = true))
    }

    @Test
    fun `persona alias lookup resolves and unknown ids fall back to Aura Prime`() {
        assertEquals("director", AuraPersonaCatalog.persona("Cinema").id)
        assertEquals("coach", AuraPersonaCatalog.persona("gaming").id)
        assertEquals("sensei", AuraPersonaCatalog.persona("coder").id)
        assertEquals("polyglot", AuraPersonaCatalog.persona("translator").id)
        assertEquals("aura_prime", AuraPersonaCatalog.persona("unknown-persona").id)
        assertEquals("aura_prime", AuraPersonaCatalog.persona(null).id)
        assertEquals("aura_prime", AuraPersonaCatalog.persona("").id)
        assertNull(AuraPersonaCatalog.findPersona("does-not-exist"))
        assertNotNull(AuraPersonaCatalog.findPersona("sensei"))
    }

    @Test
    fun `language normalization supports nine NeuTTS languages and en-GB`() {
        assertEquals("en-GB", AuraPersonaCatalog.normalizeLanguage("en-gb"))
        assertEquals("en-GB", AuraPersonaCatalog.normalizeLanguage("en_GB"))
        assertEquals("ja", AuraPersonaCatalog.normalizeLanguage("ja-JP"))
        assertEquals("zh", AuraPersonaCatalog.normalizeLanguage("zh-CN"))
        assertEquals("fr", AuraPersonaCatalog.normalizeLanguage("FR"))
        assertEquals("en", AuraPersonaCatalog.normalizeLanguage("xx"))
        assertEquals("en", AuraPersonaCatalog.normalizeLanguage(null))
        assertEquals("jonas", AuraPersonaCatalog.languageOption("de").defaultVoiceId)
        assertEquals("haruka", AuraPersonaCatalog.languageOption("ja").defaultVoiceId)
        assertEquals("wei", AuraPersonaCatalog.languageOption("zh").defaultVoiceId)
        assertEquals("minji", AuraPersonaCatalog.languageOption("ko").defaultVoiceId)
        assertEquals("giulia", AuraPersonaCatalog.languageOption("it").defaultVoiceId)
        assertEquals("lucia", AuraPersonaCatalog.languageOption("es").defaultVoiceId)
        assertEquals("camille", AuraPersonaCatalog.languageOption("fr").defaultVoiceId)
        assertEquals("rafael", AuraPersonaCatalog.languageOption("pt").defaultVoiceId)
    }

    @Test
    fun `polyglot auto-switches voice and language across all nine NeuTTS languages`() {
        val expected = mapOf(
            "Where is my cinema?" to ("en" to "amelia"),
            "Öffne bitte mein Kino" to ("de" to "jonas"),
            "¿Dónde está mi cine?" to ("es" to "lucia"),
            "Ouvrez mon cinéma, s'il vous plaît" to ("fr" to "camille"),
            "Apri il cinema per favore" to ("it" to "giulia"),
            "映画を開いてください" to ("ja" to "haruka"),
            "한국어 자막을 켜줘" to ("ko" to "minji"),
            "Abra meu cinema por favor" to ("pt" to "rafael"),
            "请打开我的电影院" to ("zh" to "wei"),
        )
        expected.forEach { (text, languageAndVoice) ->
            val turn = AuraPersonaCatalog.resolveTurn("polyglot", spokenText = text)
            assertEquals("detected language for: $text", languageAndVoice.first, turn.language)
            assertEquals("voice for: $text", languageAndVoice.second, turn.voiceId)
            assertEquals("polyglot", turn.persona.id)
        }
    }

    @Test
    fun `language detection covers scripts and Latin heuristics`() {
        assertEquals("ja", AuraPersonaCatalog.detectLanguage("こんにちは"))
        assertEquals("ko", AuraPersonaCatalog.detectLanguage("안녕하세요"))
        assertEquals("zh", AuraPersonaCatalog.detectLanguage("你好"))
        assertEquals("ja", AuraPersonaCatalog.detectLanguage("カタカナ"))
        assertEquals("en", AuraPersonaCatalog.detectLanguage("Open my coding workspace"))
        assertEquals("en", AuraPersonaCatalog.detectLanguage(""))
    }

    @Test
    fun `non-polyglot personas keep their mapped voice and supported language`() {
        val director = AuraPersonaCatalog.resolveTurn("director", requestedLanguage = "en")
        assertEquals("director", director.persona.id)
        assertEquals("en-GB", director.language)
        assertEquals("oscar", director.voiceId)

        val coach = AuraPersonaCatalog.resolveTurn("coach", spokenText = "switch to Focus Pod")
        assertEquals("en", coach.language)
        assertEquals("felix", coach.voiceId)

        val prime = AuraPersonaCatalog.resolveTurn("aura_prime", requestedLanguage = "ja")
        assertEquals("en", prime.language)
        assertEquals("amelia", prime.voiceId)

        // Sensei supports en + ja with Haruka and detects Japanese automatically.
        val senseiEn = AuraPersonaCatalog.resolveTurn("sensei", spokenText = "open my focus setup")
        assertEquals("en", senseiEn.language)
        assertEquals("haruka", senseiEn.voiceId)
        val senseiJa = AuraPersonaCatalog.resolveTurn("sensei", spokenText = "集中モードにして")
        assertEquals("ja", senseiJa.language)
        assertEquals("haruka", senseiJa.voiceId)
        val senseiExplicit = AuraPersonaCatalog.resolveTurn("sensei", requestedLanguage = "ja")
        assertEquals("ja", senseiExplicit.language)
    }

    // ─────────────────────────── Prompt assembly ───────────────────────────

    @Test
    fun `system prompt layers persona instructions voice language memory and workspace`() {
        val prompt = AuraPersonaCatalog.systemPrompt(
            personaId = "director",
            language = "en-GB",
            memoryContext = "Favorite cinema curvature: 42deg",
            workspaceSummary = "mode=imax_cinema; windows(1): title=\"Dune\"",
        )
        assertTrue(prompt.contains("You are Blood Aura"))
        assertTrue(prompt.contains("Active persona: Director"))
        assertTrue(prompt.contains(AuraPersonaCatalog.DIRECTOR.systemInstructions))
        assertTrue(prompt.contains("Preferred response language: en-GB"))
        assertTrue(prompt.contains("Local NeuTTS Mini 1 voice: oscar"))
        assertTrue(prompt.contains("<memory>"))
        assertTrue(prompt.contains("Favorite cinema curvature: 42deg"))
        assertTrue(prompt.contains("<workspace>"))
        assertTrue(prompt.contains("mode=imax_cinema"))
        assertFalse(prompt.contains("<memory>\n\n</memory>"))
    }

    @Test
    fun `system prompt omits empty optional blocks and includes auto language note for polyglot`() {
        val prompt = AuraPersonaCatalog.systemPrompt(
            personaId = "polyglot",
            spokenText = "Ouvrez mon cinéma",
        )
        assertTrue(prompt.contains("Active persona: Polyglot"))
        assertTrue(prompt.contains("Preferred response language: fr"))
        assertTrue(prompt.contains("Local NeuTTS Mini 1 voice: camille"))
        assertTrue(prompt.contains("Auto language switching is enabled"))
        assertFalse(prompt.contains("<memory>"))
        assertFalse(prompt.contains("<workspace>"))
    }

    @Test
    fun `system prompt uses compacted memory context`() {
        val store = SpatialMemoryStore(promptBudgetChars = 140, clock = { 1_000L })
        store.upsertAlias("my coding setup", "Focus Pod Coding")
        store.recordCinemaCurvature(42)
        store.upsertPreferredApp("YouTube")
        store.recordDimmingHabit("imax_cinema", 5)
        repeat(10) { store.upsertFact("fact_$it", "value_$it") }

        val memory = store.promptContext()
        assertTrue(memory.length <= 140)
        assertTrue(memory.contains("my coding setup"))
        assertFalse(memory.contains("value_9"))

        val prompt = AuraPersonaCatalog.systemPrompt(
            personaId = "sensei",
            memoryContext = memory,
        )
        assertTrue(prompt.contains(memory))
    }

    // ─────────────────────────── Spatial memory store ───────────────────────────

    @Test
    fun `memory store upserts and recalls aliases apps curvature dimming and facts`() {
        var now = 100L
        val store = SpatialMemoryStore(clock = { now += 5; now })

        store.upsertPreferredApp("YouTube")
        store.upsertPreferredApp("Slack")
        store.upsertPreferredApp("youtube") // dedupe case-insensitively, promoted to front
        assertEquals(listOf("youtube", "Slack"), store.snapshot().preferredApps)
        assertTrue(store.hasPreferredApp("YOUTUBE"))
        store.removePreferredApp("slack")
        assertEquals(listOf("youtube"), store.snapshot().preferredApps)

        store.recordCinemaCurvature(42)
        assertEquals(42, store.snapshot().cinemaCurvatureDeg)
        store.recordCinemaCurvature(99)
        assertEquals(60, store.snapshot().cinemaCurvatureDeg)

        store.recordDimmingHabit("IMAX Cinema", 5)
        store.recordDimmingHabit("focus_pod", 9)
        assertEquals(5, store.dimmingFor("imax_cinema"))
        assertEquals(5, store.dimmingFor("focus_pod"))
        assertEquals(mapOf("imax_cinema" to 5, "focus_pod" to 5), store.snapshot().dimmingByMode)

        store.upsertAlias("  My Coding Setup ", "Focus Pod Coding")
        assertEquals("Focus Pod Coding", store.recallAlias("my coding setup"))
        assertEquals("Focus Pod Coding", store.recallAlias("my coding"))
        assertNull(store.recallAlias("nonexistent"))
        store.removeAlias("MY CODING SETUP")
        assertNull(store.recallAlias("my coding setup"))

        store.upsertFact("Favorite editor", "Neovim")
        assertEquals("Neovim", store.recallFact("favorite editor"))
        store.upsertFact("favorite editor", "Android Studio")
        assertEquals("Android Studio", store.recallFact("favorite editor"))
        assertEquals(1, store.snapshot().facts.size)

        store.setActivePersona("director")
        assertEquals("director", store.snapshot().activePersonaId)

        assertEquals(5, store.dimmingFor("focus_pod"))
        store.clear()
        assertTrue(store.snapshot().aliases.isEmpty())
        assertTrue(store.snapshot().facts.isEmpty())
    }

    @Test
    fun `memory store compacts bounded collections automatically`() {
        val store = SpatialMemoryStore(
            maxPreferredApps = 3,
            maxAliases = 3,
            maxFacts = 4,
            maxDimmingModes = 2,
            clock = { 1L },
        )
        listOf("App1", "App2", "App3", "App4", "App5").forEach { store.upsertPreferredApp(it) }
        assertEquals(listOf("App5", "App4", "App3"), store.snapshot().preferredApps)

        (1..6).forEach { store.upsertAlias("ws $it", "Snapshot $it") }
        assertEquals(setOf("ws 4", "ws 5", "ws 6"), store.snapshot().aliases.keys)
        assertNull(store.recallAlias("ws 1"))

        (1..8).forEach { store.upsertFact("k$it", "v$it") }
        assertEquals(4, store.snapshot().facts.size)
        assertEquals(setOf("k8", "k7", "k6", "k5"), store.snapshot().facts.map { it.key }.toSet())

        store.recordDimmingHabit("imax_cinema", 5)
        store.recordDimmingHabit("focus_pod", 3)
        store.recordDimmingHabit("command_center", 2)
        assertEquals(setOf("focus_pod", "command_center"), store.snapshot().dimmingByMode.keys)
        // Touching an existing mode refreshes recency.
        store.recordDimmingHabit("focus_pod", 4)
        assertEquals(setOf("command_center", "focus_pod"), store.snapshot().dimmingByMode.keys)
    }

    @Test
    fun `prompt budget compaction fits strict character budget and prioritizes aliases`() {
        val store = SpatialMemoryStore(promptBudgetChars = 160, clock = { 1L })
        store.upsertAlias("my coding setup", "Focus Pod Coding")
        store.upsertAlias("movie night", "IMAX Cinema")
        store.upsertPreferredApp("YouTube")
        store.upsertPreferredApp("Slack")
        store.recordCinemaCurvature(42)
        store.recordDimmingHabit("imax_cinema", 5)
        store.recordDimmingHabit("focus_pod", 3)
        repeat(20) { store.upsertFact("key_$it", "a fairly long remembered value number $it") }

        val context = store.promptContext()
        assertTrue("context length ${context.length} exceeded budget", context.length <= 160)
        assertTrue(context.contains("Alias \"my coding setup\" -> Focus Pod Coding"))
        assertTrue(context.contains("Alias \"movie night\" -> IMAX Cinema"))
        assertTrue(context.contains("Preferred apps:"))
        assertFalse(context.contains("key_19"))

        // A tighter budget only keeps the highest-priority lines.
        val tiny = store.promptContext(maxChars = 60)
        assertTrue(tiny.length <= 60)
        assertTrue(tiny.contains("my coding setup"))
        assertFalse(tiny.contains("movie night"))

        assertEquals("", store.promptContext(maxChars = 0))
        // Empty store emits nothing.
        assertEquals("", SpatialMemoryStore(clock = { 1L }).promptContext())
    }

    @Test
    fun `memory store round trips through JSON and file persistence`() {
        val store = SpatialMemoryStore(clock = { 1234L })
        store.upsertPreferredApp("YouTube")
        store.upsertAlias("my coding setup", "Focus Pod Coding")
        store.recordCinemaCurvature(42)
        store.recordDimmingHabit("imax_cinema", 5)
        store.upsertFact("wifi", "studio")
        store.setActivePersona("sensei")

        val json = store.toJson(prettyPrint = true)
        assertTrue(json.contains("\"schemaVersion\": 1"))
        val restored = SpatialMemoryStore.fromJson(json, clock = { 9999L })
        assertEquals(store.snapshot(), restored.snapshot())
        assertEquals("Focus Pod Coding", restored.recallAlias("my coding setup"))
        assertEquals(5, restored.dimmingFor("imax_cinema"))

        val tempFile = File.createTempFile("spatial-memory", ".json")
        try {
            store.saveToFile(tempFile)
            val fromFile = SpatialMemoryStore.loadFromFile(tempFile, clock = { 1L })
            assertEquals(store.snapshot(), fromFile.snapshot())
        } finally {
            tempFile.delete()
        }

        // Corrupt or empty JSON safely recovers to an empty store.
        val corrupt = SpatialMemoryStore.fromJson("{not-valid-json")
        assertTrue(corrupt.snapshot().aliases.isEmpty())
        assertNull(corrupt.snapshot().cinemaCurvatureDeg)
        val empty = SpatialMemoryStore.fromJson(null)
        assertTrue(empty.snapshot().preferredApps.isEmpty())
        assertTrue(SpatialMemoryStore.loadFromFile(File("/nonexistent/blood-aura-memory.json")).snapshot().facts.isEmpty())
    }

    // ─────────────────────────── Privacy-first vision ───────────────────────────

    private fun jpegBytes(size: Int = 16): ByteArray {
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        return header + ByteArray(size.coerceAtLeast(0)) { it.toByte() }
    }

    private fun sampleFrame(
        width: Int = 4000,
        height: Int = 3000,
        metadata: Map<String, String> = mapOf(
            "gps_lat" to "37.7749",
            "gps_lon" to "-122.4194",
            "deviceSerial" to "XAURA-0001",
            "orientation" to "Landscape",
            "exif_owner" to "nearby",
        ),
    ) = CameraFrame(
        jpegBytes = jpegBytes(),
        width = width,
        height = height,
        capturedAtEpochMs = 5_000L,
        metadata = metadata,
    )

    @Test
    fun `vision frames are rejected when explicit per-turn opt-in is false`() {
        val ctx = PrivacyVisionContext()
        val frame = sampleFrame()
        val noOptIn = VisionTurnConsent(explicitOptIn = false, privacyLedAcknowledged = true)

        try {
            ctx.prepareFrame(frame, noOptIn)
            fail("Expected VisionPrivacyException without explicit opt-in")
        } catch (e: VisionPrivacyException) {
            assertTrue(e.message!!.contains("opt-in", ignoreCase = true))
        }
        try {
            ctx.buildVisionUserItem("what is this?", listOf(frame), noOptIn)
            fail("Expected VisionPrivacyException from buildVisionUserItem")
        } catch (e: VisionPrivacyException) {
            assertTrue(e.message!!.contains("opt-in", ignoreCase = true))
        }
    }

    @Test
    fun `vision frames are rejected when hardware privacy LED acknowledgement is inactive`() {
        val ctx = PrivacyVisionContext()
        val frame = sampleFrame()
        val ledOff = VisionTurnConsent(explicitOptIn = true, privacyLedAcknowledged = false)

        try {
            ctx.prepareFrame(frame, ledOff)
            fail("Expected VisionPrivacyException without privacy LED acknowledgement")
        } catch (e: VisionPrivacyException) {
            assertTrue(e.message!!.contains("privacy LED", ignoreCase = true))
        }
        try {
            ctx.prepareTurn(listOf(frame), ledOff)
            fail("Expected VisionPrivacyException from prepareTurn")
        } catch (e: VisionPrivacyException) {
            assertTrue(e.message!!.contains("privacy LED", ignoreCase = true))
        }
        // Fully denied consent also fails.
        try {
            ctx.prepareFrame(frame, VisionTurnConsent.DENIED)
            fail("Expected VisionPrivacyException for denied consent")
        } catch (e: VisionPrivacyException) {
            assertTrue(e.message!!.contains("opt-in", ignoreCase = true))
        }
    }

    @Test
    fun `granted consent resizes frames and redacts metadata`() {
        var resizeCall: Triple<Int, Int, Int>? = null
        val resizer = VisionImageResizer { bytes, w, h ->
            resizeCall = Triple(bytes.size, w, h)
            jpegBytes(8)
        }
        val ctx = PrivacyVisionContext(maxDimension = 1280, resizer = resizer)
        val prepared = ctx.prepareFrame(sampleFrame(), VisionTurnConsent.granted("turn-1"))

        assertEquals(1280, prepared.width)
        assertEquals(960, prepared.height)
        assertEquals(4000, prepared.originalWidth)
        assertEquals(3000, prepared.originalHeight)
        assertTrue(prepared.wasResized)
        assertEquals(20, resizeCall?.first ?: -1) // resizer received original payload bytes
        assertEquals(1280, resizeCall?.second)
        assertEquals(960, resizeCall?.third)

        // GPS, serial and owner metadata are stripped; only safe orientation survives.
        assertEquals(mapOf("orientation" to "landscape"), prepared.metadata)
        assertFalse(prepared.metadata.containsKey("gps_lat"))
        assertFalse(prepared.metadata.containsKey("deviceSerial"))
        assertEquals(4, prepared.redactedMetadataKeys)
    }

    @Test
    fun `small frames are not resized and metadata is still sanitized`() {
        val ctx = PrivacyVisionContext(resizer = { _, _, _ -> fail("resizer must not be called"); jpegBytes() })
        val frame = CameraFrame(
            jpegBytes = jpegBytes(),
            width = 640,
            height = 480,
            metadata = mapOf("orientation" to "Portrait", "gps" to "secret", "orientation_copy" to "x"),
        )
        val prepared = ctx.prepareFrame(frame, VisionTurnConsent.granted())
        assertFalse(prepared.wasResized)
        assertEquals(640, prepared.width)
        assertEquals(480, prepared.height)
        assertEquals(mapOf("orientation" to "portrait"), prepared.metadata)
        assertEquals(2, prepared.redactedMetadataKeys)
    }

    @Test
    fun `vision input formats clean OpenAI Responses API input_image blocks`() {
        val ctx = PrivacyVisionContext(maxDimension = 1280, resizer = { _, _, _ -> jpegBytes(8) })
        val frame = sampleFrame()
        val item = ctx.buildVisionUserItem(
            text = "What am I looking at?",
            frames = listOf(frame),
            consent = VisionTurnConsent.granted("turn-2"),
            detail = VisionImageDetail.HIGH,
        )

        assertEquals("message", item["type"]?.jsonPrimitive?.content)
        assertEquals("user", item["role"]?.jsonPrimitive?.content)
        val content = item["content"]!!.jsonArray
        assertEquals(2, content.size)

        val textBlock = content[0].jsonObject
        assertEquals("input_text", textBlock["type"]?.jsonPrimitive?.content)
        assertEquals("What am I looking at?", textBlock["text"]?.jsonPrimitive?.content)

        val imageBlock = content[1].jsonObject
        assertEquals("input_image", imageBlock["type"]?.jsonPrimitive?.content)
        assertEquals("high", imageBlock["detail"]?.jsonPrimitive?.content)
        val imageUrl = imageBlock["image_url"]!!.jsonPrimitive.content
        assertTrue(imageUrl.startsWith("data:image/jpeg;base64,"))
        val decoded = Base64.getDecoder().decode(imageUrl.substringAfter("base64,"))
        assertTrue(decoded.contentEquals(jpegBytes(8)))
        // No metadata leaks into the API JSON.
        val rawJson = Json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), item)
        assertFalse(rawJson.contains("gps"))
        assertFalse(rawJson.contains("deviceSerial"))
        assertFalse(rawJson.contains("nearby"))
    }

    @Test
    fun `vision contract rejects invalid frames and empty turn skips consent`() {
        val ctx = PrivacyVisionContext(maxFrameBytes = 32)
        val consent = VisionTurnConsent.granted()
        assertTrue(ctx.prepareTurn(emptyList(), VisionTurnConsent.DENIED).isEmpty())

        // Non-JPEG payload.
        try {
            ctx.prepareFrame(CameraFrame(byteArrayOf(1, 2, 3, 4), 100, 100), consent)
            fail("Expected non-JPEG rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("JPEG", ignoreCase = true))
        }
        // Empty payload.
        try {
            ctx.prepareFrame(CameraFrame(ByteArray(0), 100, 100), consent)
            fail("Expected empty frame rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("empty", ignoreCase = true))
        }
        // Oversized payload.
        try {
            ctx.prepareFrame(CameraFrame(jpegBytes(64), 100, 100), consent)
            fail("Expected size-limit rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("exceeds", ignoreCase = true))
        }
        // Invalid dimensions.
        try {
            ctx.prepareFrame(CameraFrame(jpegBytes(), 0, 100), consent)
            fail("Expected dimension rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("dimensions", ignoreCase = true))
        }
        // Invalid resizer output.
        val badResizerCtx = PrivacyVisionContext(maxDimension = 1280, resizer = { _, _, _ -> ByteArray(0) })
        try {
            badResizerCtx.prepareFrame(sampleFrame(), consent)
            fail("Expected empty-resize rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("empty", ignoreCase = true))
        }
    }

    @Test
    fun `vision audit record reports granted frame counts only when consent active`() {
        var now = 0L
        val ctx = PrivacyVisionContext(clock = { now += 10; now })
        val denied = ctx.consentAwareAudit(VisionTurnConsent.DENIED, 3)
        assertFalse(denied.granted)
        assertEquals(0, denied.frameCount)

        val granted = ctx.consentAwareAudit(VisionTurnConsent.granted("turn-9"), 2)
        assertTrue(granted.granted)
        assertEquals(2, granted.frameCount)
        assertEquals("turn-9", granted.turnId)
    }
}
