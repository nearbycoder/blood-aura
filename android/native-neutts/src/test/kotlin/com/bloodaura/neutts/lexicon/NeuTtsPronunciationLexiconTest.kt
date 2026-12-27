package com.bloodaura.neutts.lexicon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class NeuTtsPronunciationLexiconTest {

    private fun lexicon() = NeuTtsPronunciationLexicon()

    private fun added(result: LexiconAddResult): LexiconAddResult.Added {
        assertTrue("Expected Added but was $result", result is LexiconAddResult.Added)
        return result as LexiconAddResult.Added
    }

    private fun replaced(result: LexiconAddResult): LexiconAddResult.Replaced {
        assertTrue("Expected Replaced but was $result", result is LexiconAddResult.Replaced)
        return result as LexiconAddResult.Replaced
    }

    private fun conflicted(result: LexiconAddResult): LexiconAddResult.Conflicted {
        assertTrue("Expected Conflicted but was $result", result is LexiconAddResult.Conflicted)
        return result as LexiconAddResult.Conflicted
    }

    // ------------------------------------------------------------ built-in dictionary

    @Test
    fun `built in dictionary has at least forty curated entries`() {
        assertTrue(
            "Expected 40+ global entries, found ${NeuTtsBuiltInLexicon.globalEntries.size}",
            NeuTtsBuiltInLexicon.globalEntries.size >= 40,
        )
        assertTrue(NeuTtsBuiltInLexicon.scopedEntries.isNotEmpty())
        assertTrue(NeuTtsBuiltInLexicon.size > NeuTtsBuiltInLexicon.globalEntries.size)
        assertTrue(NeuTtsBuiltInLexicon.entries.all { it.builtIn })
        assertTrue(NeuTtsBuiltInLexicon.globalEntries.all { it.language == "*" })
        assertTrue(NeuTtsBuiltInLexicon.entries.all { it.term.isNotBlank() && it.pronunciation.isNotBlank() })
    }

    @Test
    fun `built in lexicon find helper resolves global and scoped entries`() {
        val xreal = NeuTtsBuiltInLexicon.find("xreal")
        assertNotNull(xreal)
        assertEquals("XREAL", xreal!!.term)
        assertEquals("ex-real", xreal.pronunciation)
        assertEquals("*", xreal.language)

        val deVulkan = NeuTtsBuiltInLexicon.find("VULKAN", "DE")
        assertNotNull(deVulkan)
        assertEquals("vul-kahn", deVulkan!!.pronunciation)
        assertEquals("de", deVulkan.language)

        assertNull(NeuTtsBuiltInLexicon.find("   "))
        assertNull(NeuTtsBuiltInLexicon.find("does-not-exist"))
    }

    @Test
    fun `xreal expands as a case sensitive brand and protects substrings`() {
        val lex = lexicon()
        assertEquals("ex-real Aura", lex.normalize("XREAL Aura"))
        assertEquals("xreal Aura", lex.normalize("xreal Aura"))
        assertEquals("XREALity", lex.replaceTerms("XREALity"))
        assertEquals("xreal", lex.replaceTerms("xreal"))
        assertEquals(
            "XREALity ex-real",
            lex.normalize("XREALity XREAL", options = LexiconNormalizationOptions(splitCamelCase = false)),
        )
    }

    @Test
    fun `openxr and xr family expand with longest match first`() {
        val lex = lexicon()
        assertEquals("open X R", lex.normalize("OpenXR"))
        assertEquals("android X R", lex.normalize("Android XR"))
        assertEquals("Blood X R", lex.normalize("Blood XR"))
        assertEquals("X R two", lex.normalize("XR2"))
        assertEquals("X R", lex.normalize("XR"))
        // Case-sensitive OpenXR does not match arbitrary lowercase text.
        assertEquals("openxr", lex.normalize("openxr"))
    }

    @Test
    fun `degrees of freedom acronyms expand longest first`() {
        val lex = lexicon()
        assertEquals("six dof and three dof", lex.normalize("6DoF and 3DoF"))
        assertEquals("dof", lex.normalize("DoF"))
        assertEquals("16DoF six dof", lex.replaceTerms("16DoF 6DoF"))
        assertEquals("33DoF", lex.replaceTerms("33DoF"))
        assertEquals("six dof", lex.normalize("6dof"))
    }

    @Test
    fun `neutts and gguf model terminology expand`() {
        val lex = lexicon()
        assertEquals("new T T S mini one", lex.normalize("NeuTTS Mini 1"))
        assertEquals("new T T S", lex.normalize("NeuTTS"))
        assertEquals("new T T S model", lex.normalize("NeuTTS model"))
        assertEquals("G G U F", lex.normalize("GGUF"))
        assertEquals("G G U F", lex.normalize("gguf"))
        assertEquals("Q eight zero", lex.replaceTerms("q8_0"))
        assertEquals(
            "model-Q eight zero.G G U F",
            lex.replaceTerms("model-q8_0.gguf"),
        )
    }

    @Test
    fun `oauth and dev tooling terms expand naturally`() {
        val lex = lexicon()
        assertEquals("pixie", lex.normalize("PKCE"))
        assertEquals("pixie", lex.normalize("pkce"))
        assertEquals("P K C S eleven", lex.normalize("PKCS#11"))
        assertEquals("P K C S", lex.normalize("PKCS"))
        assertEquals("P K C S eleven", lex.normalize("pkcs#11"))
        assertEquals("cube control apply", lex.normalize("kubectl apply"))
        assertEquals("cube config", lex.normalize("kubeconfig"))
        assertEquals("koo-ber-net-eez", lex.normalize("Kubernetes"))
        assertEquals("kates", lex.normalize("K8s"))
        assertEquals("kates", lex.normalize("k8s"))
        assertEquals("wazzum", lex.normalize("WASM"))
        assertEquals("wazzum", lex.normalize("wasm"))
        assertEquals("gray-dull", lex.normalize("Gradle"))
        assertEquals("cot-lin", lex.normalize("Kotlin"))
    }

    @Test
    fun `display acronyms and hdr rules expand longest first`() {
        val lex = lexicon()
        assertEquals("oh-led", lex.normalize("OLED"))
        assertEquals("micro oh-led", lex.normalize("Micro-OLED"))
        assertEquals("micro oh-led", lex.normalize("micro-oled"))
        assertEquals("A M oh-led", lex.normalize("AMOLED"))
        assertEquals("micro led", lex.normalize("MicroLED"))
        assertEquals("mini led", lex.normalize("Mini-LED"))
        assertEquals("Q led", lex.normalize("QLED"))
        assertEquals("L C D", lex.normalize("LCD"))
        assertEquals("H D R ten", lex.normalize("HDR10"))
        assertEquals("H D R ten", lex.normalize("hdr10"))
        assertEquals("H D R", lex.normalize("HDR"))
        assertEquals("HDR100 H D R ten", lex.normalize("HDR100 HDR10"))
    }

    @Test
    fun `fov ppd and optical terms expand`() {
        val lex = lexicon()
        assertEquals("pixels per degree and field of view", lex.normalize("PPD and FOV"))
        assertEquals("pixels per degree and field of view", lex.normalize("ppd and fov"))
        assertEquals("pixels per inch", lex.normalize("PPI"))
        assertEquals("interpupillary distance", lex.normalize("IPD"))
        assertEquals("FOV90 field of view", lex.normalize("FOV90 FOV"))
        assertEquals("V R R and P C V R", lex.normalize("VRR and PCVR"))
    }

    @Test
    fun `audio latency and frame rate terms expand`() {
        val lex = lexicon()
        assertEquals("motion to photon", lex.normalize("MTP"))
        assertEquals("H R T F", lex.normalize("HRTF"))
        assertEquals("P C M", lex.normalize("PCM"))
        assertEquals("frames per second", lex.normalize("FPS"))
        assertEquals("60 frames per second", lex.normalize("60 FPS"))
        assertEquals("60 frames per second", lex.normalize("60fps"))
        assertEquals("60 frames per second", lex.normalize("60FPS"))
    }

    @Test
    fun `brand and graphics api rules expand with intended casing`() {
        val lex = lexicon()
        assertEquals("boze", lex.normalize("Bose"))
        assertEquals("bose", lex.normalize("bose"))
        assertEquals("BOSE", lex.normalize("BOSE"))
        assertEquals("vulcan", lex.normalize("Vulkan"))
        assertEquals("vulkan", lex.normalize("vulkan"))
        assertEquals("open G L", lex.normalize("OpenGL"))
        assertEquals("opengl", lex.normalize("opengl"))
        assertEquals("direct X", lex.normalize("DirectX"))
        assertEquals("doll-bee", lex.normalize("Dolby"))
        assertEquals("high fye", lex.normalize("Hi-Fi"))
        assertEquals("track I R", lex.normalize("TrackIR"))
        assertEquals("track I R", lex.normalize("trackir"))
        assertEquals("steam V R", lex.normalize("SteamVR"))
        assertEquals("snap dragon", lex.normalize("Snapdragon"))
    }

    @Test
    fun `wifi usb and connectivity terms expand longest first`() {
        val lex = lexicon()
        assertEquals("why fye seven", lex.normalize("Wi-Fi 7"))
        assertEquals("why fye six E", lex.normalize("Wi-Fi 6E"))
        assertEquals("why fye 6", lex.normalize("Wi-Fi 6"))
        assertEquals("why fye", lex.normalize("Wi-Fi"))
        assertEquals("why fye", lex.normalize("WiFi"))
        assertEquals("why fye", lex.normalize("wifi"))
        assertEquals(
            "U S B C display port",
            lex.normalize("USB-C DP"),
        )
        assertEquals("U S B C", lex.normalize("USB-C"))
        assertEquals("U S B P D", lex.normalize("USB PD"))
        assertEquals("U S B four", lex.normalize("USB4"))
        assertEquals("U S B", lex.normalize("USB"))
        assertEquals("display port", lex.normalize("DisplayPort"))
        assertEquals("display port", lex.normalize("DP"))
        assertEquals("H D M I", lex.normalize("HDMI"))
    }

    @Test
    fun `ai gaming and platform acronyms expand`() {
        val lex = lexicon()
        assertEquals("A I", lex.normalize("AI"))
        assertEquals("ai", lex.normalize("ai"))
        assertEquals("M L", lex.normalize("ML"))
        assertEquals("12 ml", lex.normalize("12 ml"))
        assertEquals("L L M", lex.normalize("LLM"))
        assertEquals("L L M's", lex.normalize("LLMs"))
        assertEquals("G P U and N P U and C P U", lex.normalize("GPU and NPU and CPU"))
        assertEquals("TTSSTTASR", lex.replaceTerms("TTSSTTASR"))
        assertEquals("T T S, S T T, A S R", lex.normalize("TTS, STT, ASR"))
        assertEquals("R P G and N P C", lex.normalize("RPG and NPC"))
        assertEquals(
            "A P I S D K N D K J N I A B I A P K A A R",
            lex.replaceTerms("API SDK NDK JNI ABI APK AAR"),
        )
        assertEquals("P C", lex.normalize("PC"))
    }

    // ------------------------------------------------------------ language scoping

    @Test
    fun `japanese scoped entries override global built ins`() {
        val lex = lexicon()
        assertEquals(
            "エックスリアル オープンエックスアール ニューティーティーエス ブイアール ワイファイ",
            lex.normalize("XREAL OpenXR NeuTTS VR Wi-Fi", "ja"),
        )
        // en still gets the global readings.
        assertEquals("ex-real open X R new T T S V R why fye", lex.normalize("XREAL OpenXR NeuTTS VR Wi-Fi", "en"))
    }

    @Test
    fun `japanese falls back to global entries without scoped overrides`() {
        val lex = lexicon()
        assertEquals("field of view G G U F six dof", lex.normalize("FOV GGUF 6DoF", "ja"))
    }

    @Test
    fun `german vulkan override applies only to german`() {
        val lex = lexicon()
        assertEquals("vulcan", lex.normalize("Vulkan", "en"))
        assertEquals("vul-kahn", lex.normalize("Vulkan", "de"))
        assertEquals("vul-kahn", lex.normalize("vulkan", "de"))
        assertEquals("vulcan", lex.normalize("Vulkan", "fr"))
    }

    @Test
    fun `base locale entry applies to regional locale`() {
        val lex = lexicon()
        added(lex.addEntry("Gadget", "gadget-global", language = "*"))
        added(lex.addEntry("Gadget", "gadget-en", language = "en"))

        assertEquals("gadget-en", lex.normalize("Gadget", "en-GB"))
        assertEquals("gadget-en", lex.normalize("Gadget", "en-US"))
        assertEquals("gadget-en", lex.normalize("Gadget", "en"))
        assertEquals("gadget-global", lex.normalize("Gadget", "ja"))
        assertEquals("gadget-global", lex.normalize("Gadget", "de"))
    }

    @Test
    fun `exact locale beats base locale and global`() {
        val lex = lexicon()
        added(lex.addEntry("Gadget", "gadget-global", language = "*"))
        added(lex.addEntry("Gadget", "gadget-en", language = "en"))
        added(lex.addEntry("Gadget", "gadget-en-gb", language = "en-GB"))

        assertEquals("gadget-en-gb", lex.normalize("Gadget", "en-GB"))
        assertEquals("gadget-en-gb", lex.normalize("Gadget", "en_gb"))
        assertEquals("gadget-en", lex.normalize("Gadget", "en-US"))
        assertEquals("gadget-en", lex.normalize("Gadget", "en"))
        assertEquals("gadget-global", lex.normalize("Gadget", "ja"))
    }

    @Test
    fun `scoped entries with other languages do not leak`() {
        val lex = lexicon()
        added(lex.addEntry("Wibble", "wibble-de", language = "de"))
        added(lex.addEntry("Wibble", "wibble-ja", language = "ja"))

        assertEquals("Wibble", lex.normalize("Wibble", "en"))
        assertEquals("wibble-de", lex.normalize("Wibble", "de"))
        assertEquals("wibble-de", lex.normalize("Wibble", "de-AT"))
        assertEquals("wibble-ja", lex.normalize("Wibble", "ja"))
        assertEquals("Wibble", lex.normalize("Wibble", "fr"))
    }

    @Test
    fun `language codes normalize underscores and casing`() {
        val lex = lexicon()
        added(lex.addEntry("Gizmo", "gizmo-gb", language = "en_GB"))
        assertEquals("gizmo-gb", lex.normalize("Gizmo", "EN-gb"))
        val stored = lex.findEntry("Gizmo", "en-GB")
        assertNotNull(stored)
        assertEquals("en-gb", stored!!.language)
    }

    @Test
    fun `list entries filters by language scope`() {
        val lex = lexicon()

        val ja = lex.listEntries(language = "ja")
        assertTrue(ja.any { it.term == "XREAL" && it.pronunciation == "エックスリアル" })
        assertTrue(ja.any { it.term == "FOV" && it.pronunciation == "field of view" })
        assertFalse(ja.any { it.term == "Vulkan" && it.pronunciation == "vul-kahn" })
        assertTrue(ja.any { it.term == "Vulkan" && it.pronunciation == "vulcan" })

        val de = lex.listEntries(language = "de")
        assertTrue(de.any { it.term == "Vulkan" && it.pronunciation == "vul-kahn" })
        assertTrue(de.any { it.term == "Vulkan" && it.pronunciation == "vulcan" })
        assertFalse(de.any { it.term == "XREAL" && it.pronunciation == "エックスリアル" })

        val en = lex.listEntries(language = "en")
        assertTrue(en.any { it.term == "Vulkan" && it.pronunciation == "vulcan" })
        assertFalse(en.any { it.term == "Vulkan" && it.pronunciation == "vul-kahn" })
        assertFalse(en.any { it.term == "XREAL" && it.pronunciation == "エックスリアル" })

        // Wildcard query lists only global entries.
        val global = lex.listEntries(language = "*")
        assertTrue(global.isNotEmpty())
        assertTrue(global.all { it.language == "*" })
    }

    // ------------------------------------------------------------ longest match + boundaries

    @Test
    fun `longest match wins for overlapping display terms`() {
        val lex = lexicon()
        assertEquals(
            "micro oh-led oh-led micro oh-led",
            lex.replaceTerms("Micro-OLED OLED micro-oled"),
        )
    }

    @Test
    fun `longest match wins for wifi and usb phrases`() {
        val lex = lexicon()
        assertEquals(
            "why fye seven why fye six E why fye",
            lex.replaceTerms("Wi-Fi 7 Wi-Fi 6E Wi-Fi"),
        )
        assertEquals(
            "U S B C display port U S B C U S B P D U S B four U S B",
            lex.replaceTerms("USB-C DP USB-C USB PD USB4 USB"),
        )
    }

    @Test
    fun `longest match wins for pkcs and jsonl`() {
        val lex = lexicon()
        assertEquals("P K C S eleven P K C S", lex.replaceTerms("PKCS#11 PKCS"))
        assertEquals("jason lines jason", lex.replaceTerms("JSONL JSON"))
        assertEquals("new T T S mini one new T T S", lex.replaceTerms("NeuTTS Mini 1 NeuTTS"))
    }

    @Test
    fun `whole word boundaries protect unrelated words and identifiers`() {
        val lex = lexicon()
        val untouched = "XREALity FOV90 16DoF HDR100 USBX Q8_0X PKCSX my_FOV_value FOV_value"
        // No lexicon replacement at all, regardless of dynamic camelCase splitting.
        assertEquals(0, lex.tokenize(untouched).count { it.replaced })
        assertEquals(untouched, lex.replaceTerms(untouched))
        assertEquals(
            untouched,
            lex.normalize(untouched, options = LexiconNormalizationOptions(splitCamelCase = false)),
        )
    }

    @Test
    fun `punctuation parentheses and symbols are preserved`() {
        val lex = lexicon()
        assertEquals(
            "(open X R), field of view! [six dof]; why fye seven?",
            lex.normalize("(OpenXR), FOV! [6DoF]; Wi-Fi 7?"),
        )
        assertEquals(
            "\"ex-real\" / 'vulcan' — G G U F.",
            lex.normalize("\"XREAL\" / 'Vulkan' — GGUF."),
        )
    }

    @Test
    fun `tokenize round trips source and marks replaced spans`() {
        val lex = lexicon()
        val source = "Use Micro-OLED, 6DoF!"
        val tokens = lex.tokenize(source)
        assertEquals(source, tokens.joinToString("") { it.text })
        assertEquals("Use micro oh-led, six dof!", tokens.joinToString("") { it.replacement })

        val replaced = tokens.filter { it.replaced }
        assertEquals(listOf("Micro-OLED", "6DoF"), replaced.map { it.text })
        assertEquals(listOf("micro oh-led", "six dof"), replaced.map { it.replacement })
        assertEquals("Micro-OLED", replaced[0].entry?.term)
        assertEquals(2, replaced.size)
        assertTrue(tokens.first { !it.replaced }.text == "Use ")
    }

    @Test
    fun `tokenize handles blank and unmatched input`() {
        val lex = lexicon()
        assertTrue(lex.tokenize("").isEmpty())
        val plain = lex.tokenize("plain words only.")
        assertEquals(1, plain.size)
        assertFalse(plain[0].replaced)
        assertNull(plain[0].entry)
        assertEquals("plain words only.", plain[0].replacement)
    }

    @Test
    fun `replaceTerms performs only lexicon replacement without dynamic expansion`() {
        val lex = lexicon()
        assertEquals("120Hz six dof v0.2.0", lex.replaceTerms("120Hz 6DoF v0.2.0"))
        assertEquals("120 hertz six dof version 0 point 2 point 0", lex.normalize("120Hz 6DoF v0.2.0"))
        assertEquals("", lex.replaceTerms(""))
    }

    // ------------------------------------------------------------ user CRUD

    @Test
    fun `addEntry stores trimmed normalized user entry`() {
        val lex = lexicon()
        val result = added(
            lex.addEntry(
                term = "  BloodAura  ",
                pronunciation = "  blood aura  ",
                language = "EN_us",
                caseSensitive = true,
                priority = 7,
                notes = "  product name ",
            ),
        )
        assertEquals("BloodAura", result.entry.term)
        assertEquals("blood aura", result.entry.pronunciation)
        assertEquals("en-us", result.entry.language)
        assertTrue(result.entry.caseSensitive)
        assertEquals(7, result.entry.priority)
        assertFalse(result.entry.builtIn)
        assertEquals("product name", result.entry.notes)
        assertFalse(result.overrodeBuiltIn)
        assertEquals(1, lex.userEntryCount)
        assertEquals(1, lex.listUserEntries().size)
        assertEquals("blood aura", lex.normalize("BloodAura", "en-US"))
        // Wrong locale does not apply the custom entry.
        assertEquals("Blood Aura", lex.normalize("BloodAura", "en"))
    }

    @Test
    fun `addEntry via entry object forces builtIn false`() {
        val lex = lexicon()
        val entry = PronunciationEntry(
            term = "Zed",
            pronunciation = "zed-rule",
            builtIn = true,
            language = "*",
        )
        val result = added(lex.addEntry(entry))
        assertFalse(result.entry.builtIn)
        val stored = lex.findEntry("Zed")
        assertNotNull(stored)
        assertFalse(stored!!.builtIn)
        assertEquals("zed-rule", lex.normalize("Zed"))
    }

    @Test
    fun `removeEntry removes only user entries`() {
        val lex = lexicon()
        added(lex.addEntry("FooBar", "foo bar"))
        assertEquals(1, lex.userEntryCount)
        assertTrue(lex.removeEntry("foobar"))
        assertFalse(lex.removeEntry("foobar"))
        assertEquals(0, lex.userEntryCount)
        assertEquals("Foo Bar", lex.normalize("FooBar"))

        // Built-ins cannot be removed.
        assertFalse(lex.removeEntry("FOV"))
        assertFalse(lex.removeEntry("FOV", "*"))
        assertEquals("field of view", lex.normalize("FOV"))
        assertNotNull(lex.findEntry("FOV"))
    }

    @Test
    fun `clearUserEntries removes custom rules but keeps built ins`() {
        val lex = lexicon()
        added(lex.addEntry("Alpha", "alpha-custom"))
        added(lex.addEntry("Beta", "beta-custom"))
        assertEquals(2, lex.userEntryCount)

        lex.clearUserEntries()
        assertEquals(0, lex.userEntryCount)
        assertTrue(lex.listUserEntries().isEmpty())
        assertEquals("Alpha", lex.normalize("Alpha"))
        assertEquals("field of view", lex.normalize("FOV"))
        assertEquals(lex.builtInCount, lex.listEntries(includeBuiltIns = true).size)
    }

    @Test
    fun `addEntry rejects blank or oversized fields`() {
        val lex = lexicon()
        assertTrue(lex.addEntry("   ", "something") is LexiconAddResult.Invalid)
        assertTrue(lex.addEntry("Something", "   ") is LexiconAddResult.Invalid)
        assertTrue(lex.addEntry("", "x") is LexiconAddResult.Invalid)
        assertTrue(lex.addEntry("T".repeat(161), "pron") is LexiconAddResult.Invalid)
        assertTrue(lex.addEntry("LongPron", "p".repeat(241)) is LexiconAddResult.Invalid)
        // Validation failures do not create entries.
        assertEquals(0, lex.userEntryCount)
        assertNull(lex.findEntry("LongPron"))
        assertTrue(lex.addEntry("Term", "pron") is LexiconAddResult.Added)
        assertEquals(1, lex.userEntryCount)
    }

    @Test
    fun `user override beats built in`() {
        val lex = lexicon()
        val result = added(lex.addEntry("FOV", "eff oh vee"))
        assertTrue(result.overrodeBuiltIn)
        assertEquals("eff oh vee and eff oh vee", lex.normalize("FOV and fov"))

        val found = lex.findEntry("FOV")
        assertNotNull(found)
        assertFalse(found!!.builtIn)
        assertEquals("eff oh vee", found.pronunciation)

        val listed = lex.listEntries(includeBuiltIns = true)
        val fovEntries = listed.filter { it.term.equals("FOV", ignoreCase = true) }
        assertEquals(1, fovEntries.size)
        assertFalse(fovEntries[0].builtIn)
        // User entries are listed first.
        assertFalse(listed.first().builtIn)

        assertTrue(lex.removeEntry("FOV"))
        assertEquals("field of view", lex.normalize("FOV"))
        assertTrue(lex.findEntry("FOV")!!.builtIn)
    }

    @Test
    fun `user override of case sensitive brand covers casings when case insensitive`() {
        val lex = lexicon()
        assertEquals("xreal", lex.normalize("xreal"))
        val result = added(lex.addEntry("XREAL", "ex-real custom", caseSensitive = false))
        assertTrue(result.overrodeBuiltIn)
        assertEquals("ex-real custom ex-real custom", lex.normalize("XREAL xreal"))
    }

    @Test
    fun `case sensitive user override leaves built in active for other casing`() {
        val lex = lexicon()
        val result = added(lex.addEntry("fov", "lowercase eff oh vee", caseSensitive = true))
        assertTrue(result.overrodeBuiltIn)
        assertEquals("lowercase eff oh vee field of view", lex.normalize("fov FOV"))
    }

    @Test
    fun `duplicate user entry reports conflict and does not overwrite`() {
        val lex = lexicon()
        added(lex.addEntry("Shader", "shader-one"))

        val caseShadow = conflicted(lex.addEntry("shader", "shader-two"))
        assertEquals(LexiconConflictKind.CASE_INSENSITIVE_SHADOW, caseShadow.conflict.kind)
        assertEquals("shader-one", lex.findEntry("Shader")!!.pronunciation)

        val duplicate = conflicted(lex.addEntry("Shader", "shader-three"))
        assertEquals(LexiconConflictKind.DUPLICATE_USER_ENTRY, duplicate.conflict.kind)
        assertEquals("shader-one", lex.findEntry("Shader")!!.pronunciation)
        assertEquals(1, lex.userEntryCount)

        // Same term in another language scope is not a conflict.
        added(lex.addEntry("Shader", "shader-de", language = "de"))
        assertEquals(2, lex.userEntryCount)
        assertEquals("shader-de", lex.normalize("Shader", "de"))
        assertEquals("shader-one", lex.normalize("Shader", "en"))
    }

    @Test
    fun `conflictsFor reports built in overrides and user collisions`() {
        val lex = lexicon()
        val builtInProbe = PronunciationEntry.user("FOV", "eff oh vee")
        val builtInConflicts = lex.conflictsFor(builtInProbe)
        assertEquals(1, builtInConflicts.size)
        assertEquals(LexiconConflictKind.BUILT_IN_OVERRIDE, builtInConflicts[0].kind)
        assertTrue(builtInConflicts[0].existing.builtIn)
        assertTrue(builtInConflicts[0].description.contains("overrides built-in"))

        added(lex.addEntry("Shader", "shader-one"))
        val caseConflicts = lex.conflictsFor(PronunciationEntry.user("SHADER", "shader-two"))
        assertEquals(1, caseConflicts.size)
        assertEquals(LexiconConflictKind.CASE_INSENSITIVE_SHADOW, caseConflicts[0].kind)
        assertFalse(caseConflicts[0].existing.builtIn)

        val duplicateConflicts = lex.conflictsFor(PronunciationEntry.user("Shader", "shader-three"))
        assertEquals(1, duplicateConflicts.size)
        assertEquals(LexiconConflictKind.DUPLICATE_USER_ENTRY, duplicateConflicts[0].kind)

        // Invalid probe has no conflicts.
        assertTrue(lex.conflictsFor(PronunciationEntry.user("  ", "x")).isEmpty())
    }

    @Test
    fun `replaceExisting replaces conflicting user entry`() {
        val lex = lexicon()
        added(lex.addEntry("Shader", "one"))
        val result = replaced(lex.addEntry("SHADER", "two", replaceExisting = true))
        assertEquals("Shader", result.previous.term)
        assertEquals("one", result.previous.pronunciation)
        assertEquals("SHADER", result.entry.term)
        assertEquals("two", result.entry.pronunciation)
        assertEquals("two", lex.normalize("Shader"))
        assertEquals(1, lex.userEntryCount)

        // Replacing a built-in override also works.
        added(lex.addEntry("FOV", "eff oh vee"))
        val second = replaced(lex.addEntry("FOV", "field of vision", replaceExisting = true))
        assertEquals("eff oh vee", second.previous.pronunciation)
        assertEquals("field of vision", lex.normalize("fov"))
    }

    @Test
    fun `priority ordering decides between user scopes`() {
        val lex = lexicon()
        added(lex.addEntry("Zeta", "global-low", language = "*", priority = 0))
        added(lex.addEntry("Zeta", "en-high", language = "en", priority = 10))
        assertEquals("en-high", lex.normalize("Zeta", "en"))
        assertEquals("global-low", lex.normalize("Zeta", "ja"))

        replaced(lex.addEntry("Zeta", "global-high", language = "*", priority = 50, replaceExisting = true))
        assertEquals("global-high", lex.normalize("Zeta", "en"))
        assertEquals("global-high", lex.normalize("Zeta", "de"))
    }

    @Test
    fun `equal priority prefers more specific locale`() {
        val lex = lexicon()
        added(lex.addEntry("Omega", "omega-global", language = "*", priority = 0))
        added(lex.addEntry("Omega", "omega-gb", language = "en-GB", priority = 0))
        added(lex.addEntry("Omega", "omega-en", language = "en", priority = 0))

        assertEquals("omega-gb", lex.normalize("Omega", "en-GB"))
        assertEquals("omega-en", lex.normalize("Omega", "en-US"))
        assertEquals("omega-en", lex.normalize("Omega", "en"))
        assertEquals("omega-global", lex.normalize("Omega", "ja"))
    }

    @Test
    fun `user global override beats built in locale entry`() {
        val lex = lexicon()
        added(lex.addEntry("Vulkan", "vulcan-user", language = "*"))
        assertEquals("vulcan-user", lex.normalize("Vulkan", "de"))
        assertEquals("vulcan-user", lex.normalize("Vulkan", "en"))

        // A user de-specific entry beats the user global entry for German.
        added(lex.addEntry("Vulkan", "vulkan-de-user", language = "de"))
        assertEquals("vulkan-de-user", lex.normalize("Vulkan", "de"))
        assertEquals("vulcan-user", lex.normalize("Vulkan", "en"))
    }

    @Test
    fun `listEntries can exclude built ins and findEntry respects scope`() {
        val lex = lexicon()
        assertTrue(lex.listEntries(includeBuiltIns = false).isEmpty())
        added(lex.addEntry("Custom", "custom"))
        assertEquals(1, lex.listEntries(includeBuiltIns = false).size)
        assertEquals(lex.builtInCount + 1, lex.listEntries(includeBuiltIns = true).size)

        assertNotNull(lex.findEntry("FOV"))
        assertNotNull(lex.findEntry("FOV", "*"))
        assertNull(lex.findEntry("FOV", "en"))
        assertEquals("vul-kahn", lex.findEntry("Vulkan", "de")?.pronunciation)
        assertEquals("vulcan", lex.findEntry("Vulkan", "*")?.pronunciation)
        assertNull(lex.findEntry("", "*"))
    }

    @Test
    fun `initial user entries are accepted as user rules`() {
        val lex = NeuTtsPronunciationLexicon(
            initialUserEntries = listOf(
                PronunciationEntry.user("FOV", "custom fov"),
                PronunciationEntry.user("  ", "invalid"),
            ),
        )
        assertEquals(1, lex.userEntryCount)
        assertEquals("custom fov", lex.normalize("FOV"))
        assertEquals("custom fov", lex.findEntry("FOV")!!.pronunciation)
    }

    // ------------------------------------------------------------ JSON import / export

    @Test
    fun `exportJson exports only user entries by default and round trips`() {
        val source = lexicon()
        added(source.addEntry("BloodAura", "blood aura", language = "en", caseSensitive = true, priority = 5, notes = "brand"))
        added(source.addEntry("Zeta", "zee-ta", language = "*"))

        val json = source.exportJson()
        assertTrue(json.contains("\"term\": \"BloodAura\""))
        assertTrue(json.contains("\"pronunciation\": \"blood aura\""))
        assertTrue(json.contains("\"language\": \"en\""))
        assertTrue(json.contains("\"caseSensitive\": true"))
        assertTrue(json.contains("\"priority\": 5"))
        assertTrue(json.contains("\"notes\": \"brand\""))
        assertFalse(json.contains("field of view"))
        assertTrue(json.contains("\n"))

        val target = lexicon()
        val result = target.importJson(json)
        assertTrue(result.success)
        assertEquals(2, result.added)
        assertEquals(0, result.replaced)
        assertEquals(0, result.rejected)
        assertTrue(result.errors.isEmpty())
        assertTrue(result.conflicts.isEmpty())
        assertEquals(2, target.userEntryCount)
        assertEquals("blood aura", target.normalize("BloodAura", "en"))
        assertEquals("blood aura", target.normalize("BloodAura", "en-US"))
        assertEquals("zee-ta", target.normalize("Zeta"))
        assertTrue(target.listUserEntries().none { it.builtIn })
    }

    @Test
    fun `exportJson compact and includeBuiltIns options`() {
        val lex = lexicon()
        added(lex.addEntry("Custom", "custom"))
        val compact = lex.exportJson(prettyPrint = false)
        assertFalse(compact.contains("\n"))
        assertTrue(compact.contains("\"term\":\"Custom\""))
        assertTrue(compact.startsWith("{") && compact.endsWith("}"))

        val withBuiltIns = lex.exportJson(includeBuiltIns = true, prettyPrint = false)
        assertTrue(withBuiltIns.contains("\"term\":\"FOV\""))
        assertTrue(withBuiltIns.contains("\"term\":\"XREAL\""))
        assertTrue(withBuiltIns.contains("\"builtIn\":true"))
        assertTrue(withBuiltIns.length > compact.length)
    }

    @Test
    fun `empty export imports cleanly`() {
        val lex = lexicon()
        val json = lex.exportJson()
        val result = lex.importJson(json)
        assertEquals(0, result.added)
        assertEquals(0, result.rejected)
        assertTrue(result.success)
        assertEquals(0, lex.userEntryCount)
    }

    @Test
    fun `importJson accepts bare array and fills default fields`() {
        val lex = lexicon()
        val result = lex.importJson("""[{"term":"VibeCheck","pronunciation":"vibe check"}]""")
        assertTrue(result.success)
        assertEquals(1, result.added)
        val entry = lex.findEntry("VibeCheck")
        assertNotNull(entry)
        assertEquals("*", entry!!.language)
        assertFalse(entry.caseSensitive)
        assertEquals(0, entry.priority)
        assertFalse(entry.builtIn)
        assertEquals("", entry.notes)
        assertEquals("vibe check", lex.normalize("VibeCheck"))
    }

    @Test
    fun `importJson ignores unknown fields and forces imported entries to user rules`() {
        val lex = lexicon()
        val json = """
            {
              "version": 1,
              "unknownTopLevel": true,
              "entries": [
                {
                  "term": "XREAL",
                  "pronunciation": "custom ex-real",
                  "language": "*",
                  "builtIn": true,
                  "unknownField": 42
                }
              ]
            }
        """.trimIndent()
        val result = lex.importJson(json)
        assertTrue(result.success)
        assertEquals(1, result.added)
        val stored = lex.findEntry("XREAL")
        assertNotNull(stored)
        assertFalse(stored!!.builtIn)
        assertEquals("custom ex-real", stored.pronunciation)
        assertEquals("custom ex-real custom ex-real", lex.normalize("XREAL xreal"))
    }

    @Test
    fun `importJson detects conflicts without replaceExisting and replaces with flag`() {
        val lex = lexicon()
        val first = """{"entries":[{"term":"Shader","pronunciation":"shader-one"}]}"""
        val conflictJson = """{"entries":[{"term":"shader","pronunciation":"shader-two"}]}"""

        assertEquals(1, lex.importJson(first).added)

        val conflict = lex.importJson(conflictJson)
        assertEquals(0, conflict.added)
        assertEquals(1, conflict.rejected)
        assertEquals(1, conflict.conflicts.size)
        assertEquals(LexiconConflictKind.CASE_INSENSITIVE_SHADOW, conflict.conflicts[0].kind)
        assertEquals("shader-one", lex.normalize("Shader"))

        val replace = lex.importJson(conflictJson, replaceExisting = true)
        assertEquals(0, replace.added)
        assertEquals(1, replace.replaced)
        assertEquals(0, replace.rejected)
        assertEquals("shader-two", lex.normalize("Shader"))
        assertEquals(1, lex.userEntryCount)
    }

    @Test
    fun `importJson reports malformed input without mutating dictionary`() {
        val lex = lexicon()
        added(lex.addEntry("Keep", "keep-me"))

        val malformed = lex.importJson("{not valid json")
        assertFalse(malformed.success)
        assertEquals(0, malformed.added)
        assertTrue(malformed.errors.isNotEmpty())
        assertTrue(malformed.errors[0].startsWith("Invalid lexicon JSON"))

        val empty = lex.importJson("   ")
        assertFalse(empty.success)
        assertTrue(empty.errors[0].contains("empty"))

        val wrongShape = lex.importJson("42")
        assertFalse(wrongShape.success)
        assertTrue(wrongShape.errors.isNotEmpty())

        assertEquals(1, lex.userEntryCount)
        assertEquals("keep-me", lex.normalize("Keep"))
    }

    @Test
    fun `importJson rejects invalid entries but keeps valid ones`() {
        val lex = lexicon()
        val json = """
            [
              {"term": "", "pronunciation": "blank term"},
              {"term": "ValidOne", "pronunciation": "valid one"},
              {"term": "BlankPron", "pronunciation": "   "}
            ]
        """.trimIndent()
        val result = lex.importJson(json)
        assertTrue(result.success)
        assertEquals(1, result.added)
        assertEquals(2, result.rejected)
        assertEquals(2, result.errors.size)
        assertTrue(result.errors[0].startsWith("Entry 0"))
        assertTrue(result.errors[1].startsWith("Entry 2"))
        assertEquals("valid one", lex.normalize("ValidOne"))
        assertEquals(1, lex.userEntryCount)
    }

    // ------------------------------------------------------------ dynamic normalizer

    @Test
    fun `dynamic units expand refresh latency and frequency`() {
        val lex = lexicon()
        assertEquals("120 hertz", lex.normalize("120Hz"))
        assertEquals("120 hertz", lex.normalize("120 Hz"))
        assertEquals("24 kilohertz", lex.normalize("24kHz"))
        assertEquals("24 kilohertz", lex.normalize("24 kHz"))
        assertEquals("47 milliseconds", lex.normalize("47ms"))
        assertEquals("47 milliseconds", lex.normalize("47 ms"))
        assertEquals("120 hertz 24 kilohertz 47 milliseconds", lex.normalize("120Hz 24kHz 47ms"))
    }

    @Test
    fun `dynamic units cover audio display power and storage sizes`() {
        val lex = lexicon()
        assertEquals("60 frames per second", lex.normalize("60fps"))
        assertEquals("500 milliamp hours", lex.normalize("500mAh"))
        assertEquals("2.4 gigahertz", lex.normalize("2.4GHz"))
        assertEquals("10 gigabytes", lex.normalize("10GB"))
        assertEquals("12 millimeters", lex.normalize("12mm"))
        assertEquals("5 degrees Celsius", lex.normalize("5°C"))
        assertEquals("50 percent", lex.normalize("50%"))
        assertEquals("3.5 milliseconds", lex.normalize("3.5 ms"))
        assertEquals("45 decibels", lex.normalize("45dB"))
        assertEquals("32 gigabytes", lex.normalize("32 GB"))
    }

    @Test
    fun `dynamic normalizer preserves nits and normalizes spacing`() {
        val lex = lexicon()
        assertEquals("1050 nits", lex.normalize("1050 nits"))
        assertEquals("1050 nits", lex.normalize("1050nits"))
        assertEquals("1050 nits", lex.normalize("1050 NITS"))
        assertEquals("1050 nits", DynamicTokenNormalizer.expandUnits("1050nits"))
    }

    @Test
    fun `dynamic versions expand semantic versions`() {
        val lex = lexicon()
        assertEquals("version 0 point 2 point 0", lex.normalize("v0.2.0"))
        assertEquals("version 2", lex.normalize("v2"))
        assertEquals(
            "Upgrade to version 2 and version 1 point 4 point 2.",
            lex.normalize("Upgrade to v2 and v1.4.2."),
        )
        assertEquals("dev2.0", lex.normalize("dev2.0"))
        assertEquals("v2Beta", lex.normalize("v2Beta"))
        assertEquals("version 2 Beta", lex.normalize("v2 Beta"))
        assertEquals("version 3 point 1", DynamicTokenNormalizer.expandVersions("v3.1"))
    }

    @Test
    fun `camel case identifiers split when enabled`() {
        val lex = lexicon()
        assertEquals("Blood Aura", lex.normalize("BloodAura"))
        assertEquals("Blood Aura", lex.normalize("BloodAura", options = LexiconNormalizationOptions()))
        assertEquals(
            "BloodAura",
            lex.normalize("BloodAura", options = LexiconNormalizationOptions(splitCamelCase = false)),
        )
        assertEquals(
            "HTTP Server Open XR Blood Aura",
            lex.normalize(
                "HTTPServer OpenXR BloodAura",
                options = LexiconNormalizationOptions(useLexicon = false),
            ),
        )
        assertEquals("i OS", DynamicTokenNormalizer.splitCamelCase("iOS"))
        assertEquals("JSON FOV", DynamicTokenNormalizer.splitCamelCase("JSON FOV"))
    }

    @Test
    fun `lexicon spans are protected from dynamic and camel processing`() {
        val lex = lexicon()
        assertEquals("ex-real 120 hertz", lex.normalize("XREAL 120Hz"))
        assertEquals("micro oh-led 24 kilohertz", lex.normalize("Micro-OLED 24kHz"))
        added(lex.addEntry("BloodAura", "blood aura custom"))
        assertEquals("blood aura custom 120 hertz", lex.normalize("BloodAura 120Hz"))
        // Replacement text containing a version-like token is not re-processed.
        added(lex.addEntry("VersionTag", "version v9"))
        assertEquals("version v9", lex.normalize("VersionTag"))
    }

    @Test
    fun `normalization options can selectively disable stages`() {
        val lex = lexicon()
        assertEquals(
            "120Hz six dof",
            lex.normalize("120Hz 6DoF", options = LexiconNormalizationOptions(expandUnits = false)),
        )
        assertEquals(
            "v0.2.0 six dof",
            lex.normalize("v0.2.0 6DoF", options = LexiconNormalizationOptions(expandVersions = false)),
        )
        assertEquals(
            "BloodAura 120 hertz",
            lex.normalize("BloodAura 120Hz", options = LexiconNormalizationOptions(splitCamelCase = false)),
        )
        assertEquals(
            "120Hz",
            lex.normalize(
                "120Hz",
                options = LexiconNormalizationOptions(
                    useLexicon = false,
                    expandUnits = false,
                    expandVersions = false,
                    splitCamelCase = false,
                    collapseWhitespace = false,
                ),
            ),
        )
        assertEquals(
            "  field of view \t  pixels per degree  ",
            lex.normalize(
                "  FOV \t  PPD  ",
                options = LexiconNormalizationOptions(collapseWhitespace = false),
            ),
        )
    }

    @Test
    fun `normalization collapses unicode whitespace and preserves punctuation`() {
        val lex = lexicon()
        assertEquals(
            "field of view and pixels per degree",
            lex.normalize("  FOV\u00A0and\u2007\t\tPPD  "),
        )
        assertEquals("", lex.normalize(""))
        assertEquals("", lex.normalize("   \t\n "))
        assertEquals("plain text.", lex.normalize("plain text."))
    }

    @Test
    fun `combined spatial sentence normalizes end to end`() {
        val lex = lexicon()
        val source = "XREAL's 6DoF OpenXR headset runs at 120Hz on Micro-OLED HDR10 at 1050 nits " +
            "with 24kHz audio and 47ms MTP on v0.2.0, BloodAura."
        val expected = "ex-real's six dof open X R headset runs at 120 hertz on micro oh-led H D R ten " +
            "at 1050 nits with 24 kilohertz audio and 47 milliseconds motion to photon " +
            "on version 0 point 2 point 0, Blood Aura."
        assertEquals(expected, lex.normalize(source))
        assertEquals(expected, lex.apply(source))
    }

    @Test
    fun `dynamic tokenizer works standalone and is reusable`() {
        assertEquals("120 hertz", DynamicTokenNormalizer.expandUnits("120Hz"))
        assertEquals("24 kilohertz", DynamicTokenNormalizer.expandUnits("24kHz"))
        assertEquals("47 milliseconds", DynamicTokenNormalizer.expandUnits("47ms"))
        assertEquals("a b", DynamicTokenNormalizer.collapseWhitespace("  a \n b  "))
        assertEquals("version 3 point 1", DynamicTokenNormalizer.expandVersions("v3.1"))
        assertEquals("Blood Aura", DynamicTokenNormalizer.splitCamelCase("BloodAura"))
        assertEquals(
            "Blood Aura at 120 hertz",
            DynamicTokenNormalizer.expand("Blood Aura at 120Hz"),
        )
        assertEquals(
            "BloodAura at 120Hz",
            DynamicTokenNormalizer.expand(
                "BloodAura at 120Hz",
                LexiconNormalizationOptions(
                    expandUnits = false,
                    expandVersions = false,
                    splitCamelCase = false,
                ),
            ),
        )
    }

    // ------------------------------------------------------------ thread safety

    @Test
    fun `concurrent add normalize and remove stay consistent`() {
        val lex = lexicon()
        val threads = 4
        val iterations = 60
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val ready = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)

        repeat(threads) { worker ->
            pool.execute {
                ready.countDown()
                try {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(iterations) { i ->
                        val term = "ConcurrentTerm${worker}X$i"
                        val pronunciation = "concurrent term $worker $i"
                        val result = lex.addEntry(term, pronunciation)
                        assertTrue(result is LexiconAddResult.Added)
                        assertEquals("field of view 120 hertz", lex.normalize("FOV 120Hz", "en"))
                        assertEquals(pronunciation, lex.normalize(term, "en"))
                        assertTrue(lex.removeEntry(term))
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
        assertNull("worker failed: ${failure.get()}", failure.get())
        assertEquals(0, lex.userEntryCount)
        assertEquals("ex-real", lex.normalize("XREAL"))
    }
}
