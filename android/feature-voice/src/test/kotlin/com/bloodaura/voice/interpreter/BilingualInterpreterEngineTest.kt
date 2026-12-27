package com.bloodaura.voice.interpreter

import com.bloodaura.neutts.NeuTtsSynthesisRequest
import kotlinx.serialization.json.Json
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

class BilingualInterpreterEngineTest {

    private fun fixedClock(start: Long = 1_000L): Pair<() -> Long, (Long) -> Unit> {
        var now = start
        return { now } to { value -> now = value }
    }

    // ───────────────────── Language & voice catalogue ────────────────────────

    @Test
    fun supportedLanguagesContainAllNineBaseLanguagesPlusEnglishGb() {
        assertEquals(9, InterpreterLanguages.baseLanguages.size)
        assertEquals(
            listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh"),
            InterpreterLanguages.baseLanguages,
        )
        assertEquals(10, InterpreterLanguages.supportedLanguages.size)
        assertTrue("en-GB" in InterpreterLanguages.supportedLanguages)
        assertTrue(InterpreterLanguages.baseLanguages.all { it in InterpreterLanguages.supportedLanguages })
    }

    @Test
    fun normalizeLanguageHandlesVariantsAndAliases() {
        assertEquals("en", InterpreterLanguages.normalize("en-US"))
        assertEquals("en", InterpreterLanguages.normalize("English"))
        assertEquals("en-GB", InterpreterLanguages.normalize("en_GB"))
        assertEquals("en-GB", InterpreterLanguages.normalize("en-gb"))
        assertEquals("en-GB", InterpreterLanguages.normalize("British English"))
        assertEquals("de", InterpreterLanguages.normalize("de-DE"))
        assertEquals("de", InterpreterLanguages.normalize("Deutsch"))
        assertEquals("es", InterpreterLanguages.normalize("es-MX"))
        assertEquals("es", InterpreterLanguages.normalize("Espa\u00f1ol"))
        assertEquals("fr", InterpreterLanguages.normalize("fr-FR"))
        assertEquals("it", InterpreterLanguages.normalize("it-IT"))
        assertEquals("ja", InterpreterLanguages.normalize("ja-JP"))
        assertEquals("ko", InterpreterLanguages.normalize("ko-KR"))
        assertEquals("pt", InterpreterLanguages.normalize("pt-BR"))
        assertEquals("zh", InterpreterLanguages.normalize("zh-CN"))
        assertEquals("zh", InterpreterLanguages.normalize("Mandarin"))
        assertEquals("en", InterpreterLanguages.normalize("xx-YY"))
        assertEquals("en", InterpreterLanguages.normalize(null))
        assertEquals("en", InterpreterLanguages.normalize("   "))
        assertNull(InterpreterLanguages.normalizeOrNull("xx-YY"))
        assertFalse(InterpreterLanguages.isSupported("klingon"))
        assertTrue(InterpreterLanguages.isSupported("en-GB"))
    }

    @Test
    fun defaultStockVoicesMatchNeuTtsMappingForEveryLanguage() {
        assertEquals("amelia", InterpreterLanguages.defaultVoiceFor("en"))
        assertEquals("oscar", InterpreterLanguages.defaultVoiceFor("en-GB"))
        assertEquals("jonas", InterpreterLanguages.defaultVoiceFor("de"))
        assertEquals("lucia", InterpreterLanguages.defaultVoiceFor("es"))
        assertEquals("camille", InterpreterLanguages.defaultVoiceFor("fr"))
        assertEquals("giulia", InterpreterLanguages.defaultVoiceFor("it"))
        assertEquals("haruka", InterpreterLanguages.defaultVoiceFor("ja"))
        assertEquals("minji", InterpreterLanguages.defaultVoiceFor("ko"))
        assertEquals("rafael", InterpreterLanguages.defaultVoiceFor("pt"))
        assertEquals("wei", InterpreterLanguages.defaultVoiceFor("zh"))
        for (language in InterpreterLanguages.supportedLanguages) {
            assertEquals(
                InterpreterLanguages.defaultVoiceFor(language),
                InterpreterLanguages.defaultVoiceId(language),
            )
        }
    }

    @Test
    fun directionArrowFormatsUppercaseLanguageCodes() {
        assertEquals("EN -> JA", InterpreterLanguages.directionArrow("en", "ja"))
        assertEquals("JA -> EN", InterpreterLanguages.directionArrow("ja", "en"))
        assertEquals("EN-GB -> DE", InterpreterLanguages.directionArrow("en_GB", "de-DE"))
        assertEquals("ZH -> PT", InterpreterLanguages.directionArrow("zh-CN", "pt-BR"))
    }

    @Test
    fun requiresRomanizationOnlyForJapaneseKoreanAndChinese() {
        assertTrue(InterpreterLanguages.requiresRomanization("ja"))
        assertTrue(InterpreterLanguages.requiresRomanization("ko"))
        assertTrue(InterpreterLanguages.requiresRomanization("zh"))
        assertTrue(InterpreterLanguages.requiresRomanization("zh-CN"))
        assertFalse(InterpreterLanguages.requiresRomanization("en"))
        assertFalse(InterpreterLanguages.requiresRomanization("en-GB"))
        assertFalse(InterpreterLanguages.requiresRomanization("de"))
        assertFalse(InterpreterLanguages.requiresRomanization("es"))
        assertFalse(InterpreterLanguages.requiresRomanization("fr"))
        assertFalse(InterpreterLanguages.requiresRomanization("it"))
        assertFalse(InterpreterLanguages.requiresRomanization("pt"))
    }

    @Test
    fun baseLanguageAndDisplayNamesResolveForAllLanguages() {
        assertEquals("en", InterpreterLanguages.baseLanguage("en-GB"))
        assertEquals("ja", InterpreterLanguages.baseLanguage("ja-JP"))
        assertEquals("English (US)", InterpreterLanguages.displayName("en"))
        assertEquals("English (UK)", InterpreterLanguages.displayName("en-GB"))
        assertEquals("Deutsch", InterpreterLanguages.nativeName("de"))
        assertEquals("\u65e5\u672c\u8a9e", InterpreterLanguages.nativeName("ja"))
    }

    // ───────────────────────── Auto language detection ───────────────────────

    @Test
    fun detectsJapaneseKoreanAndChineseByUnicodeScript() {
        val ja = InterpreterLanguageDetector.detect("こんにちは")
        assertEquals("ja", ja.language)
        assertTrue(ja.confidence >= 0.95f)

        val jaMixed = InterpreterLanguageDetector.detect("Wi-Fiはどこですか")
        assertEquals("ja", jaMixed.language)
        assertEquals(ScriptKind.MIXED, jaMixed.script)

        val ko = InterpreterLanguageDetector.detect("안녕하세요")
        assertEquals("ko", ko.language)
        assertTrue(ko.confidence >= 0.95f)
        assertEquals(ScriptKind.HANGUL, ko.script)

        val zh = InterpreterLanguageDetector.detect("你好")
        assertEquals("zh", zh.language)
        assertTrue(zh.confidence >= 0.95f)
        assertEquals(ScriptKind.HAN, zh.script)

        val zhSentence = InterpreterLanguageDetector.detect("火车站在哪里？")
        assertEquals("zh", zhSentence.language)
    }

    @Test
    fun detectsGermanAndSpanishByDiacriticsAndFunctionWords() {
        val de = InterpreterLanguageDetector.detect("Ich brauche einen Arzt, bitte")
        assertEquals("de", de.language)
        assertTrue(de.confidence > 0.7f)

        val deUmlaut = InterpreterLanguageDetector.detect("Sch\u00f6ne Gr\u00fc\u00dfe")
        assertEquals("de", deUmlaut.language)

        val es = InterpreterLanguageDetector.detect("\u00bfD\u00f3nde est\u00e1 la estaci\u00f3n de tren?")
        assertEquals("es", es.language)
        assertTrue(es.confidence > 0.7f)

        val esFunc = InterpreterLanguageDetector.detect("Necesito un m\u00e9dico")
        assertEquals("es", esFunc.language)
    }

    @Test
    fun detectsFrenchAndItalianByDiacriticsAndFunctionWords() {
        val fr = InterpreterLanguageDetector.detect("O\u00f9 est la gare, s'il vous pla\u00eet ?")
        assertEquals("fr", fr.language)
        assertTrue(fr.confidence > 0.7f)

        val frFunc = InterpreterLanguageDetector.detect("Je voudrais une table pour deux")
        assertEquals("fr", frFunc.language)

        val it = InterpreterLanguageDetector.detect("Dov'\u00e8 la stazione dei treni?")
        assertEquals("it", it.language)
        assertTrue(it.confidence > 0.7f)

        val itFunc = InterpreterLanguageDetector.detect("Ho bisogno di un medico")
        assertEquals("it", itFunc.language)
    }

    @Test
    fun detectsPortugueseAndEnglishByFunctionWords() {
        val pt = InterpreterLanguageDetector.detect("Onde fica a esta\u00e7\u00e3o de trem?")
        assertEquals("pt", pt.language)
        assertTrue(pt.confidence > 0.7f)

        val en = InterpreterLanguageDetector.detect("Where is the train station?")
        assertEquals("en", en.language)
        assertTrue(en.confidence > 0.6f)
    }

    @Test
    fun detectsBritishEnglishBySpellingAndVocabularyMarkers() {
        val gb = InterpreterLanguageDetector.detect("Could you tell me where the tube station is, cheers?")
        assertEquals("en-GB", gb.language)
        assertTrue(gb.confidence > 0.6f)

        val gbSpelling = InterpreterLanguageDetector.detect("My favourite colour is grey")
        assertEquals("en-GB", gbSpelling.language)

        val us = InterpreterLanguageDetector.detect("Take the subway to the movie theater")
        assertEquals("en", us.language)
    }

    @Test
    fun detectsRomanizedJapaneseAndKoreanInput() {
        assertEquals("ja", InterpreterLanguageDetector.detect("konnichiwa").language)
        assertEquals("ko", InterpreterLanguageDetector.detect("annyeonghaseyo").language)
        assertEquals("ja", InterpreterLanguageDetector.detect("sumimasen doko desu ka").language)
    }

    @Test
    fun detectsAllNineLanguagesFromRepresentativeSentences() {
        val samples = mapOf(
            "en" to "Please call a doctor and tell them I need help",
            "de" to "Wo ist der Bahnhof und wie viel kostet das?",
            "es" to "Necesito un m\u00e9dico y una mesa para dos, por favor",
            "fr" to "Bonjour, je voudrais le menu et l'addition, s'il vous pla\u00eet",
            "it" to "Buongiorno, vorrei un tavolo per due e il conto",
            "ja" to "駅はどこですか？",
            "ko" to "기차역이 어디에 있습니까?",
            "pt" to "Bom dia, obrigado, onde fica o hospital?",
            "zh" to "请问医院在哪里？",
        )
        for ((expected, text) in samples) {
            val detected = InterpreterLanguageDetector.detect(text)
            assertEquals("Failed for $expected: $text", expected, detected.language)
            assertTrue(detected.confidence > 0.6f)
        }
    }

    @Test
    fun blankAndSignalFreeLatinTextReturnLowConfidenceFallback() {
        val blank = InterpreterLanguageDetector.detect("   ")
        assertEquals(0f, blank.confidence, 0.0001f)
        assertEquals(ScriptKind.UNKNOWN, blank.script)

        val gibberish = InterpreterLanguageDetector.detect("xyzzy qwerty plugh")
        assertEquals("en", gibberish.language)
        assertTrue(gibberish.confidence < 0.3f)
    }

    @Test
    fun detectScriptHandlesLatinAndMixedText() {
        assertEquals(ScriptKind.LATIN, InterpreterLanguageDetector.detectScript("Hello dort"))
        assertEquals(ScriptKind.KANA, InterpreterLanguageDetector.detectScript("こんにちは"))
        assertEquals(ScriptKind.HANGUL, InterpreterLanguageDetector.detectScript("안녕"))
        assertEquals(ScriptKind.HAN, InterpreterLanguageDetector.detectScript("你好"))
        assertEquals(ScriptKind.MIXED, InterpreterLanguageDetector.detectScript("AR眼镜"))
        assertEquals(ScriptKind.UNKNOWN, InterpreterLanguageDetector.detectScript("12345 !!!"))
    }

    // ───────────────────────── Offline phrasebook ────────────────────────────

    @Test
    fun phrasebookCoversAllNineLanguagesAndAllFiveCategories() {
        assertTrue(InterpreterPhrasebook.entries.size >= 20)
        val expectedLanguages = InterpreterLanguages.baseLanguages.toSet()
        for (entry in InterpreterPhrasebook.entries) {
            assertEquals(
                "Entry ${entry.id} must cover all 9 base languages",
                expectedLanguages,
                entry.translations.keys,
            )
            assertEquals(
                "Entry ${entry.id} must provide ja/ko/zh romanizations",
                setOf("ja", "ko", "zh"),
                entry.romanizations.keys,
            )
            assertTrue(entry.translations.values.all { it.isNotBlank() })
            assertTrue(entry.romanizations.values.all { it.isNotBlank() })
        }
        for (category in PhrasebookCategory.values()) {
            assertTrue(
                "Category $category should have phrases",
                InterpreterPhrasebook.entriesInCategory(category).isNotEmpty(),
            )
        }
        assertEquals(5, PhrasebookCategory.values().size)
    }

    @Test
    fun phrasebookTranslatesCorePhrasesAcrossEveryOrderedLanguagePair() {
        val hello = InterpreterPhrasebook.entry("greeting_hello")!!
        for (source in InterpreterLanguages.baseLanguages) {
            val sourcePhrase = hello.textFor(source)!!
            for (target in InterpreterLanguages.baseLanguages) {
                val match = InterpreterPhrasebook.lookup(sourcePhrase, source, target)
                assertNotNull("Missing $source -> $target for '$sourcePhrase'", match)
                assertEquals(hello.textFor(target), match!!.translatedText)
                assertTrue(match.confidence >= 0.95f)
                assertTrue(match.exact)
                if (target in setOf("ja", "ko", "zh")) {
                    assertEquals(hello.romanizationFor(target), match.romanization)
                }
            }
        }
    }

    @Test
    fun phrasebookCoversEveryEntryInAllLanguages() {
        for (entry in InterpreterPhrasebook.entries) {
            for (source in InterpreterLanguages.baseLanguages) {
                val translated = InterpreterPhrasebook.translate(
                    entry.textFor(source)!!,
                    source,
                    "en",
                )
                assertNotNull("Failed entry ${entry.id} $source -> en", translated)
                assertEquals(entry.textFor("en"), translated)
            }
        }
    }

    @Test
    fun phrasebookTreatsEnglishGbAsEnglishTargetAndSource() {
        val match = InterpreterPhrasebook.lookup("Hello", "en-GB", "de")
        assertNotNull(match)
        assertEquals("Hallo", match!!.translatedText)

        val reverse = InterpreterPhrasebook.lookup("Hallo", "de", "en-GB")
        assertNotNull(reverse)
        assertEquals("Hello", reverse!!.translatedText)
    }

    @Test
    fun phrasebookMatchesRomanizedJapaneseKoreanAndChinesePronunciation() {
        val ja = InterpreterPhrasebook.lookup("konnichiwa", "ja", "en")
        assertNotNull(ja)
        assertEquals("Hello", ja!!.translatedText)
        assertEquals("romanized", ja.matchKind)

        val ko = InterpreterPhrasebook.lookup("annyeonghaseyo", "ko", "en")
        assertNotNull(ko)
        assertEquals("Hello", ko!!.translatedText)

        val zh = InterpreterPhrasebook.lookup("ni hao", "zh", "en")
        assertNotNull(zh)
        assertEquals("Hello", zh!!.translatedText)
    }

    @Test
    fun phrasebookIgnoresCasePunctuationAndDiacriticsWhenMatching() {
        val match = InterpreterPhrasebook.lookup("  \u00a1HOLA!  ", "es", "en")
        assertNotNull(match)
        assertEquals("Hello", match!!.translatedText)
        assertTrue(match.exact)

        val french = InterpreterPhrasebook.lookup("O\u00f9 est la gare", "fr", "en")
        assertNotNull(french)
        assertEquals("Where is the train station?", french!!.translatedText)
    }

    @Test
    fun phrasebookFindsContainedPhraseInsideLongerUtterance() {
        val match = InterpreterPhrasebook.lookup("Could I see the menu, please?", "en", "es")
        assertNotNull(match)
        assertEquals("El men\u00fa, por favor", match!!.translatedText)
        assertFalse(match.exact)
        assertEquals("contained", match.matchKind)
        assertEquals(0.82f, match.confidence, 0.0001f)
    }

    @Test
    fun phrasebookFindsFuzzyTypoMatchWithLowerConfidence() {
        val match = InterpreterPhrasebook.lookup("Whre is the train station?", "en", "es")
        assertNotNull(match)
        assertEquals("\u00bfD\u00f3nde est\u00e1 la estaci\u00f3n de tren?", match!!.translatedText)
        assertFalse(match.exact)
        assertEquals("fuzzy", match.matchKind)
        assertTrue(match.confidence < 0.8f)
    }

    @Test
    fun phrasebookReturnsNullForUnknownOrOffTopicText() {
        assertNull(InterpreterPhrasebook.lookup("Quantum flux capacitor calibration", "en", "ja"))
        assertNull(InterpreterPhrasebook.lookup("", "en", "ja"))
        assertNull(InterpreterPhrasebook.lookup("!!!", "en", "ja"))
        assertNull(InterpreterPhrasebook.translate("Quantum flux capacitor calibration", "en", "es"))
    }

    @Test
    fun phrasebookLocalizedListingsIncludeRomanizationsForCjk() {
        val english = InterpreterPhrasebook.localizedPhrases("en")
        assertEquals(InterpreterPhrasebook.entries.size, english.size)
        assertTrue(english.all { it.language == "en" && it.romanization == null })

        val japanese = InterpreterPhrasebook.localizedPhrases("ja-JP")
        assertTrue(japanese.all { it.language == "ja" && !it.romanization.isNullOrBlank() })
        val hello = japanese.first { it.entryId == "greeting_hello" }
        assertEquals("こんにちは", hello.text)
        assertEquals("konnichiwa", hello.romanization)

        val chinese = InterpreterPhrasebook.localizedPhrases("zh")
        assertTrue(chinese.all { !it.romanization.isNullOrBlank() })

        val korean = InterpreterPhrasebook.localizedPhrases("ko")
        assertTrue(korean.all { !it.romanization.isNullOrBlank() })

        val british = InterpreterPhrasebook.localizedPhrases("en-GB")
        assertEquals("Hello", british.first { it.entryId == "greeting_hello" }.text)
    }

    @Test
    fun phrasebookDetectsLanguageWithConfiguredPairPreference() {
        assertEquals("en", InterpreterPhrasebook.detectLanguage("Hello", listOf("en", "ja")))
        assertEquals("en-GB", InterpreterPhrasebook.detectLanguage("Hello", listOf("en-GB", "ja")))
        assertEquals("ja", InterpreterPhrasebook.detectLanguage("こんにちは", listOf("en", "ja")))
        assertEquals("es", InterpreterPhrasebook.detectLanguage("Hola", listOf("en", "es")))
        assertEquals("it", InterpreterPhrasebook.detectLanguage("Ciao", listOf("en", "it")))
        assertEquals("pt", InterpreterPhrasebook.detectLanguage("Por favor", listOf("pt", "es")))
        assertEquals("es", InterpreterPhrasebook.detectLanguage("Por favor", listOf("es", "pt")))
        assertNull(InterpreterPhrasebook.detectLanguage("Quantum flux capacitor"))
    }

    @Test
    fun phrasebookEntryLookupAndTextHelpersWork() {
        val entry = InterpreterPhrasebook.entry("emergency_help")
        assertNotNull(entry)
        assertEquals(PhrasebookCategory.EMERGENCY, entry!!.category)
        assertEquals("Help!", InterpreterPhrasebook.textFor("emergency_help", "en"))
        assertEquals("Aiuto!", InterpreterPhrasebook.textFor("emergency_help", "it"))
        assertEquals("tasukete kudasai!", InterpreterPhrasebook.romanizationFor("emergency_help", "ja"))
        assertNull(InterpreterPhrasebook.textFor("missing_entry", "en"))
        assertNull(InterpreterPhrasebook.entry("missing_entry"))

        val tech = InterpreterPhrasebook.entriesInCategory(PhrasebookCategory.TECH_XR)
        assertTrue(tech.any { it.id == "tech_wifi_password" })
        assertTrue(tech.any { it.id == "tech_ar_glasses" })
        assertTrue(tech.any { it.id == "tech_translate_this" })
    }

    @Test
    fun romanizerProvidesFallbackHintsForKanaHangulAndCommonHan() {
        assertEquals("konnichiwa", InterpreterRomanizer.romanize("こんにちは", "ja"))
        assertEquals("konbanwa", InterpreterRomanizer.romanize("こんばんは", "ja"))
        assertEquals("arigatou", InterpreterRomanizer.romanize("ありがとう", "ja"))
        assertEquals("annyeonghaseyo", InterpreterRomanizer.romanize("안녕하세요", "ko"))
        assertEquals("gamsahamnida", InterpreterRomanizer.romanize("감사합니다", "ko"))
        assertEquals("wo xu yao yi sheng", InterpreterRomanizer.romanize("我需要医生", "zh"))
        assertEquals("ni hao", InterpreterRomanizer.romanize("你好", "zh"))
        assertNull(InterpreterRomanizer.romanize("Hello", "en"))
        assertNull(InterpreterRomanizer.romanize("", "ja"))
        assertNull(InterpreterRomanizer.romanize("xyz", "zh"))
    }

    // ───────────────────────── Engine initialization ─────────────────────────

    @Test
    fun defaultEnginePublishesInitialState() {
        val engine = BilingualInterpreterEngine()
        val state = engine.state.value
        assertEquals(InterpreterStatus.IDLE, state.status)
        assertEquals("en", state.wearerLanguage)
        assertEquals("ja", state.interlocutorLanguage)
        assertTrue(state.autoSpeak)
        assertFalse(state.isPaused)
        assertTrue(state.activeCards.isEmpty())
        assertTrue(state.transcript.isEmpty())
        assertNull(state.lastTurn)
        assertNull(state.lastError)
        assertEquals("EN -> JA", state.directionArrow)
        assertEquals(0, state.turnCount)
        assertNull(engine.lastSynthesisRequest)
        assertEquals(BilingualInterpreterEngine.SUPPORTED_LANGUAGES, InterpreterLanguages.supportedLanguages)
    }

    @Test
    fun secondaryConstructorAcceptsInitialLanguagePair() {
        val engine = BilingualInterpreterEngine("en-GB", "de")
        assertEquals("en-GB", engine.state.value.wearerLanguage)
        assertEquals("de", engine.state.value.interlocutorLanguage)
        assertEquals("EN-GB -> DE", engine.state.value.directionArrow)
    }

    // ───────────────────────── Direction & HUD routing ───────────────────────

    @Test
    fun wearerEnglishUtteranceAutoRoutesToJapaneseWithHudCard() {
        var now = 5_000L
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val cards = ArrayList<InterpreterHudCard>()
        val engine = BilingualInterpreterEngine(
            clock = { now },
            onHudCard = { cards.add(it) },
            onVoiceRequest = { requests.add(it) },
        )

        val turn = engine.handleUtterance("  Hello  ")
        assertNotNull(turn)
        turn!!
        assertEquals(SpeakerRole.WEARER, turn.speaker)
        assertEquals("WEARER", turn.speakerBadge)
        assertEquals("en", turn.sourceLanguage)
        assertEquals("ja", turn.targetLanguage)
        assertEquals("EN -> JA", turn.directionArrow)
        assertEquals("Hello", turn.sourceText)
        assertEquals("こんにちは", turn.translatedText)
        assertEquals("konnichiwa", turn.romanization)
        assertNull(turn.sourceRomanization)
        assertEquals("haruka", turn.voiceId)
        assertEquals("offline-phrasebook", turn.provider)
        assertEquals(TranslationSource.PHRASEBOOK, turn.translationSource)
        assertTrue(turn.offline)
        assertTrue(turn.spoken)
        assertTrue(turn.success)
        assertTrue(turn.confidence >= 0.95f)

        val state = engine.state.value
        assertEquals(InterpreterStatus.LISTENING, state.status)
        assertEquals(1, state.transcript.size)
        assertEquals(turn, state.lastTurn)
        assertEquals(1, state.activeCards.size)
        val card = state.activeCards.single()
        assertEquals(card, cards.single())
        assertEquals(turn.id, "turn-1")
        assertEquals("card-1", card.id)
        assertEquals("Hello", card.sourceText)
        assertEquals("こんにちは", card.translatedText)
        assertEquals("EN -> JA", card.directionArrow)
        assertEquals("WEARER", card.speakerBadge)
        assertEquals("haruka", card.voiceId)
        assertEquals(5_000L, card.createdAtMs)
        assertEquals(InterpreterHudCard.DEFAULT_TTL_MS, card.displayTtlMs)
        assertEquals("konnichiwa", card.romanization)
        assertTrue(card.requiresRomanization)
        assertTrue(card.isActiveAt(5_000L))
        assertFalse(card.isExpiredAt(5_000L))

        assertEquals(1, requests.size)
        val request = requests.single()
        assertEquals("こんにちは", request.text)
        assertEquals("ja", request.language)
        assertEquals("haruka", request.voiceId)
        assertEquals(1f, request.speechRate, 0.0001f)
        assertTrue(request.playAudio)
        assertEquals(request, engine.lastSynthesisRequest)
    }

    @Test
    fun interlocutorJapaneseUtteranceAutoRoutesBackToEnglish() {
        val engine = BilingualInterpreterEngine()
        val turn = engine.handleUtterance("こんにちは", timestampMs = 2_000L)
        assertNotNull(turn)
        turn!!
        assertEquals(SpeakerRole.INTERLOCUTOR, turn.speaker)
        assertEquals("INTERLOCUTOR", turn.speakerBadge)
        assertEquals("ja", turn.sourceLanguage)
        assertEquals("en", turn.targetLanguage)
        assertEquals("JA -> EN", turn.directionArrow)
        assertEquals("Hello", turn.translatedText)
        assertEquals("konnichiwa", turn.sourceRomanization)
        assertNull(turn.romanization)
        assertEquals("amelia", turn.voiceId)
        assertEquals("EN", turn.targetLanguage.uppercase())
        val card = engine.state.value.activeCards.single()
        assertFalse(card.requiresRomanization)
        assertEquals("JA -> EN", card.directionArrow)
        assertEquals("amelia", engine.state.value.lastTurn!!.voiceId)
    }

    @Test
    fun autoDirectionWorksAcrossGermanSpanishFrenchItalianPortugueseAndChinese() {
        val engine = BilingualInterpreterEngine(wearerLanguage = "en", interlocutorLanguage = "de")
        val deToEn = engine.handleUtterance("Hallo")
        assertNotNull(deToEn)
        assertEquals("de", deToEn!!.sourceLanguage)
        assertEquals("en", deToEn.targetLanguage)
        assertEquals("DE -> EN", deToEn.directionArrow)
        assertEquals("Hello", deToEn.translatedText)
        assertEquals(SpeakerRole.INTERLOCUTOR, deToEn.speaker)

        val esEngine = BilingualInterpreterEngine("en", "es")
        val esTurn = esEngine.handleUtterance("\u00bfD\u00f3nde est\u00e1 la estaci\u00f3n de tren?")
        assertNotNull(esTurn)
        assertEquals("es", esTurn!!.sourceLanguage)
        assertEquals("en", esTurn.targetLanguage)
        assertEquals("ES -> EN", esTurn.directionArrow)
        assertEquals("Where is the train station?", esTurn.translatedText)

        val frEngine = BilingualInterpreterEngine("en", "fr")
        val frTurn = frEngine.handleUtterance("Bonjour")
        assertNotNull(frTurn)
        assertEquals("fr", frTurn!!.sourceLanguage)
        assertEquals("Bonjour -> Hello", "${frTurn.sourceText} -> ${frTurn.translatedText}")
        assertEquals("FR -> EN", frTurn.directionArrow)

        val itEngine = BilingualInterpreterEngine("en", "it")
        val itTurn = itEngine.handleUtterance("Grazie")
        assertNotNull(itTurn)
        assertEquals("it", itTurn!!.sourceLanguage)
        assertEquals("Thank you", itTurn.translatedText)

        val ptEngine = BilingualInterpreterEngine("en", "pt")
        val ptTurn = ptEngine.handleUtterance("Obrigado")
        assertNotNull(ptTurn)
        assertEquals("pt", ptTurn!!.sourceLanguage)
        assertEquals("Thank you", ptTurn.translatedText)

        val zhEngine = BilingualInterpreterEngine("en", "zh")
        val zhTurn = zhEngine.handleUtterance("你好")
        assertNotNull(zhTurn)
        assertEquals("zh", zhTurn!!.sourceLanguage)
        assertEquals("Hello", zhTurn.translatedText)
        assertEquals("nǐ hǎo", zhTurn.sourceRomanization)
        assertEquals("EN -> ZH", zhEngine.state.value.directionArrow)
        assertEquals("nǐ hǎo", zhTurn.sourceRomanization)
    }

    @Test
    fun englishGbTargetRoutesToOscarVoiceAndBritishDirectionArrow() {
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "de", interlocutorLanguage = "en-GB"),
            onVoiceRequest = { requests.add(it) },
        )
        val turn = engine.handleUtterance("Hallo", timestampMs = 500L)
        assertNotNull(turn)
        turn!!
        assertEquals("de", turn.sourceLanguage)
        assertEquals("en-GB", turn.targetLanguage)
        assertEquals("DE -> EN-GB", turn.directionArrow)
        assertEquals("Hello", turn.translatedText)
        assertEquals("oscar", turn.voiceId)
        assertEquals(SpeakerRole.WEARER, turn.speaker)
        assertEquals(1, requests.size)
        assertEquals("oscar", requests.single().voiceId)
        assertEquals("en-GB", requests.single().language)
        assertEquals("Hello", requests.single().text)

        val gbEngine = BilingualInterpreterEngine("en-GB", "ja")
        val gbTurn = gbEngine.handleUtterance("Hello")
        assertNotNull(gbTurn)
        assertEquals("en-GB", gbTurn!!.sourceLanguage)
        assertEquals("ja", gbTurn.targetLanguage)
        assertEquals("EN-GB -> JA", gbTurn.directionArrow)
        assertEquals("haruka", gbTurn.voiceId)
    }

    @Test
    fun explicitSpeakerRoleRoutesAmbiguousUtteranceThroughPlugin() {
        val calls = ArrayList<Triple<String, String, String>>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "de"),
            translator = InterpreterTranslator { text, source, target ->
                calls.add(Triple(text, source, target))
                InterpreterTranslation(text = "OK", confidence = 0.6f, provider = "test-mt")
            },
        )
        val turn = engine.handleUtterance("OK", speaker = SpeakerRole.INTERLOCUTOR)
        assertNotNull(turn)
        assertEquals(SpeakerRole.INTERLOCUTOR, turn!!.speaker)
        assertEquals("de", turn.sourceLanguage)
        assertEquals("en", turn.targetLanguage)
        assertEquals("DE -> EN", turn.directionArrow)
        assertEquals("OK", turn.translatedText)
        assertEquals(listOf(Triple("OK", "de", "en")), calls)

        val wearerTurn = engine.handleUtterance("OK", speaker = SpeakerRole.WEARER)
        assertNotNull(wearerTurn)
        assertEquals(SpeakerRole.WEARER, wearerTurn!!.speaker)
        assertEquals("en", wearerTurn.sourceLanguage)
        assertEquals("de", wearerTurn.targetLanguage)
        assertEquals("EN -> DE", wearerTurn.directionArrow)
    }

    @Test
    fun convenienceWearerAndInterlocutorEntryPointsRouteCorrectly() {
        val engine = BilingualInterpreterEngine("en", "fr")
        val wearerTurn = engine.handleWearerUtterance("Thank you")
        assertNotNull(wearerTurn)
        assertEquals(SpeakerRole.WEARER, wearerTurn!!.speaker)
        assertEquals("en", wearerTurn.sourceLanguage)
        assertEquals("fr", wearerTurn.targetLanguage)
        assertEquals("Merci", wearerTurn.translatedText)
        assertEquals("camille", wearerTurn.voiceId)

        val interlocutorTurn = engine.handleInterlocutorUtterance("Au revoir")
        assertNotNull(interlocutorTurn)
        assertEquals(SpeakerRole.INTERLOCUTOR, interlocutorTurn!!.speaker)
        assertEquals("fr", interlocutorTurn.sourceLanguage)
        assertEquals("en", interlocutorTurn.targetLanguage)
        assertEquals("Goodbye", interlocutorTurn.translatedText)
        assertEquals("amelia", interlocutorTurn.voiceId)
    }

    @Test
    fun explicitSourceLanguageHintOverridesAutomaticDetection() {
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "es"),
            translator = InterpreterTranslator { text, source, target ->
                InterpreterTranslation(text = "$source>$target:$text")
            },
        )
        val turn = engine.handleUtterance("Hello", sourceLanguageHint = "fr")
        assertNotNull(turn)
        assertEquals("fr", turn!!.sourceLanguage)
        assertEquals("es", turn.targetLanguage)
        assertEquals("FR -> ES", turn.directionArrow)
        assertEquals("fr>es:Hello", turn.translatedText)
    }

    @Test
    fun stateFlowPublishesEverySuccessfulTurnInOrder() {
        var now = 1_000L
        val engine = BilingualInterpreterEngine(clock = { now })
        engine.handleUtterance("Hello")
        now = 2_000L
        engine.handleUtterance("Thank you")
        now = 3_000L
        engine.handleUtterance("こんにちは")

        val state = engine.state.value
        assertEquals(3, state.transcript.size)
        assertEquals(listOf("turn-1", "turn-2", "turn-3"), state.transcript.map { it.id })
        assertEquals(listOf(0, 1, 2), state.transcript.map { it.sequence })
        assertEquals(listOf("Hello", "Thank you", "こんにちは"), state.transcript.map { it.sourceText })
        assertEquals(listOf("WEARER", "WEARER", "INTERLOCUTOR"), state.transcript.map { it.speakerBadge })
        assertEquals(state.transcript.last(), state.lastTurn)
        assertEquals(3, engine.state.value.activeCards.size)
        assertNull(state.lastError)
        assertEquals(InterpreterStatus.LISTENING, state.status)
    }

    // ───────────────────────── Speech routing & toggles ──────────────────────

    @Test
    fun autoSpeakOffSuppressesSpeechRequestButStillBuildsCard() {
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(autoSpeak = false),
            onVoiceRequest = { requests.add(it) },
        )
        val turn = engine.handleUtterance("Hello")
        assertNotNull(turn)
        assertFalse(turn!!.spoken)
        assertTrue(turn.success)
        assertTrue(requests.isEmpty())
        assertNull(engine.lastSynthesisRequest)
        assertEquals(1, engine.state.value.activeCards.size)
        assertFalse(engine.state.value.autoSpeak)
    }

    @Test
    fun toggleAutoSpeakFlipsStateAndAffectsSubsequentTurns() {
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = BilingualInterpreterEngine(onVoiceRequest = { requests.add(it) })
        assertFalse(engine.toggleAutoSpeak())
        assertFalse(engine.state.value.autoSpeak)
        val offTurn = engine.handleUtterance("Hello")
        assertNotNull(offTurn)
        assertFalse(offTurn!!.spoken)
        assertTrue(requests.isEmpty())

        assertTrue(engine.toggleAutoSpeak())
        assertTrue(engine.state.value.autoSpeak)
        val onTurn = engine.handleUtterance("Thank you")
        assertNotNull(onTurn)
        assertTrue(onTurn!!.spoken)
        assertEquals(1, requests.size)
        assertEquals("ありがとうございます", requests.single().text)
        assertEquals("ja", requests.single().language)
        assertEquals("haruka", requests.single().voiceId)

        engine.setAutoSpeak(false)
        assertFalse(engine.state.value.autoSpeak)
        engine.setAutoSpeakEnabled(true)
        assertTrue(engine.state.value.autoSpeak)
    }

    @Test
    fun customVoiceResolverAndSpeechRateFeedNeuTtsRequestAndCard() {
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(speechRate = 1.25f),
            voiceIdResolver = { language -> "custom-$language" },
            onVoiceRequest = { requests.add(it) },
        )
        val turn = engine.handleUtterance("Hello")
        assertNotNull(turn)
        assertEquals("custom-ja", turn!!.voiceId)
        assertEquals("custom-ja", engine.state.value.activeCards.single().voiceId)
        val request = requests.single()
        assertEquals("custom-ja", request.voiceId)
        assertEquals("ja", request.language)
        assertEquals(1.25f, request.speechRate, 0.0001f)
        assertTrue(request.playAudio)
        assertEquals(0L, request.seed)
    }

    @Test
    fun voiceRoutingCoversAllNineTargetLanguages() {
        val expectedVoices = mapOf(
            "en" to "amelia",
            "de" to "jonas",
            "es" to "lucia",
            "fr" to "camille",
            "it" to "giulia",
            "ja" to "haruka",
            "ko" to "minji",
            "pt" to "rafael",
            "zh" to "wei",
        )
        for ((target, voice) in expectedVoices) {
            val requests = ArrayList<NeuTtsSynthesisRequest>()
            val wearer = if (target == "en") "de" else "en"
            val sourceText = if (target == "en") "Hallo" else "Hello"
            val engine = BilingualInterpreterEngine(
                config = InterpreterConfig(wearerLanguage = wearer, interlocutorLanguage = target),
                onVoiceRequest = { requests.add(it) },
            )
            val turn = engine.handleUtterance(sourceText)
            assertNotNull("No turn for target $target", turn)
            assertEquals(wearer, turn!!.sourceLanguage)
            assertEquals(target, turn.targetLanguage)
            assertEquals(voice, turn.voiceId)
            assertEquals(InterpreterLanguages.directionArrow(wearer, target), turn.directionArrow)
            assertEquals(1, requests.size)
            assertEquals(voice, requests.single().voiceId)
            assertEquals(target, requests.single().language)
        }
    }

    // ───────────────────────── Plug-in translator seam ───────────────────────

    @Test
    fun pluginTranslatorIsUsedWhenPhrasebookMisses() {
        val calls = ArrayList<Triple<String, String, String>>()
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val translator = InterpreterTranslator { text, source, target ->
            calls.add(Triple(text, source, target))
            InterpreterTranslation(
                text = "Calibraci\u00f3n del capacitor de flujo cu\u00e1ntico",
                confidence = 0.87f,
                provider = "mock-mt",
                offline = false,
            )
        }
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "es"),
            translator = translator,
            onVoiceRequest = { requests.add(it) },
        )
        val turn = engine.handleUtterance("Quantum flux capacitor calibration")
        assertNotNull(turn)
        assertEquals(
            listOf(Triple("Quantum flux capacitor calibration", "en", "es")),
            calls,
        )
        assertEquals("Calibraci\u00f3n del capacitor de flujo cu\u00e1ntico", turn!!.translatedText)
        assertEquals(0.87f, turn.confidence, 0.0001f)
        assertEquals("mock-mt", turn.provider)
        assertEquals(TranslationSource.PLUGIN, turn.translationSource)
        assertFalse(turn.offline)
        assertEquals("lucia", turn.voiceId)
        assertEquals(1, requests.size)
        assertEquals("Calibraci\u00f3n del capacitor de flujo cu\u00e1ntico", requests.single().text)
        assertEquals("es", requests.single().language)
        assertEquals("lucia", requests.single().voiceId)
    }

    @Test
    fun pluginRomanizationIsPreferredAndFallbackRomanizerFillsCjk() {
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "zh"),
            translator = InterpreterTranslator { _, _, _ ->
                InterpreterTranslation(
                    text = "我需要医生",
                    confidence = 0.8f,
                    provider = "mock-zh",
                )
            },
        )
        val turn = engine.handleUtterance("Quantum emergency")
        assertNotNull(turn)
        assertEquals("我需要医生", turn!!.translatedText)
        assertEquals("wǒ xūyào yīshēng", turn.romanization)
        assertEquals("wei", turn.voiceId)

        val romanized = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "ja"),
            translator = InterpreterTranslator { _, _, _ ->
                InterpreterTranslation(
                    text = "ありがとう",
                    romanization = "arigato (custom)",
                    provider = "mock-ja",
                )
            },
        ).handleUtterance("Custom thanks")
        assertNotNull(romanized)
        assertEquals("arigatou", InterpreterRomanizer.romanize(romanized!!.translatedText, "ja"))
        assertEquals("arigato (custom)", romanized.romanization)
    }

    @Test
    fun pluginFailureIsCaughtAndRecordedAsFailedTurn() {
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val cards = ArrayList<InterpreterHudCard>()
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "ja"),
            translator = InterpreterTranslator { _, _, _ -> throw IllegalStateException("network down") },
            onVoiceRequest = { requests.add(it) },
            onHudCard = { cards.add(it) },
        )
        val turn = engine.handleUtterance("Quantum flux capacitor calibration", timestampMs = 700L)
        assertNotNull(turn)
        assertFalse(turn!!.success)
        assertEquals("", turn.translatedText)
        assertEquals(TranslationSource.NONE, turn.translationSource)
        assertEquals("none", turn.provider)
        assertEquals(0f, turn.confidence, 0.0001f)
        assertFalse(turn.spoken)
        assertTrue(turn.error!!.contains("network down"))
        assertTrue(requests.isEmpty())
        assertTrue(cards.isEmpty())
        assertTrue(engine.state.value.activeCards.isEmpty())
        assertEquals(InterpreterStatus.ERROR, engine.state.value.status)
        assertEquals(turn.error, engine.state.value.lastError)
        assertEquals(1, engine.state.value.transcript.size)
        assertEquals(turn, engine.state.value.lastTurn)
    }

    @Test
    fun pluginBlankOrNullResultsAreTreatedAsUnavailable() {
        val saysBlank = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "es"),
            translator = InterpreterTranslator { _, _, _ -> InterpreterTranslation("   ") },
        )
        val blankTurn = saysBlank.handleUtterance("Quantum flux capacitor calibration")
        assertNotNull(blankTurn)
        assertFalse(blankTurn!!.success)
        assertTrue(saysBlank.state.value.lastError!!.contains("No translation available"))

        val saysNull = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "es"),
            translator = InterpreterTranslator { _, _, _ -> null },
        )
        val nullTurn = saysNull.handleUtterance("Quantum flux capacitor calibration")
        assertNotNull(nullTurn)
        assertFalse(nullTurn!!.success)
        assertEquals(0, saysNull.state.value.activeCards.size)
    }

    @Test
    fun preferOfflinePhrasebookFalseLetsPluginOverridePhrasebook() {
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(
                wearerLanguage = "en",
                interlocutorLanguage = "ja",
                preferOfflinePhrasebook = false,
            ),
            translator = InterpreterTranslator { text, _, _ ->
                InterpreterTranslation(text = "PLUGIN:$text", provider = "plugin-first")
            },
        )
        val turn = engine.handleUtterance("Hello")
        assertNotNull(turn)
        assertEquals("PLUGIN:Hello", turn!!.translatedText)
        assertEquals(TranslationSource.PLUGIN, turn.translationSource)
        assertEquals("plugin-first", turn.provider)
        assertTrue(engine.state.value.activeCards.single().romanization == null)
    }

    @Test
    fun offlineOnlyModeNeverCallsPluginAndUsesPhrasebook() {
        var pluginCalls = 0
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(
                wearerLanguage = "en",
                interlocutorLanguage = "es",
                offlineOnly = true,
            ),
            translator = InterpreterTranslator { _, _, _ ->
                pluginCalls++
                InterpreterTranslation(text = "should not be used")
            },
        )
        val phrasebookTurn = engine.handleUtterance("Hello")
        assertNotNull(phrasebookTurn)
        assertEquals("Hola", phrasebookTurn!!.translatedText)
        assertEquals(TranslationSource.PHRASEBOOK, phrasebookTurn.translationSource)
        assertTrue(phrasebookTurn.offline)

        val missTurn = engine.handleUtterance("Quantum flux capacitor calibration")
        assertNotNull(missTurn)
        assertFalse(missTurn!!.success)
        assertEquals(0, pluginCalls)
    }

    @Test
    fun phrasebookDisabledFallsBackToPlugin() {
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(
                wearerLanguage = "en",
                interlocutorLanguage = "fr",
                phrasebookEnabled = false,
            ),
            translator = InterpreterTranslator { text, _, _ ->
                InterpreterTranslation(text = "FR:$text", confidence = 0.7f, provider = "only-plugin")
            },
        )
        val turn = engine.handleUtterance("Hello")
        assertNotNull(turn)
        assertEquals("FR:Hello", turn!!.translatedText)
        assertEquals(TranslationSource.PLUGIN, turn.translationSource)
    }

    @Test
    fun failedTranslationDoesNotCreateCardButNextSuccessRecovers() {
        var useFailure = true
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "it"),
            translator = InterpreterTranslator { text, _, _ ->
                if (useFailure && text == "Quantum flux capacitor") null
                else InterpreterTranslation(text = "Recovered", provider = "mock")
            },
        )
        val failed = engine.handleUtterance("Quantum flux capacitor")
        assertNotNull(failed)
        assertFalse(failed!!.success)
        assertEquals(InterpreterStatus.ERROR, engine.state.value.status)
        assertEquals(0, engine.state.value.activeCards.size)

        useFailure = false
        val recovered = engine.handleUtterance("Quantum flux capacitor")
        assertNotNull(recovered)
        assertTrue(recovered!!.success)
        assertEquals("Recovered", recovered.translatedText)
        assertEquals(InterpreterStatus.LISTENING, engine.state.value.status)
        assertNull(engine.state.value.lastError)
        assertEquals(1, engine.state.value.activeCards.size)
        assertEquals("amelia", recovered.voiceId)
        assertEquals("amelia", engine.state.value.activeCards.single().voiceId)
    }

    // ───────────────────────── Privacy pause & language swap ─────────────────

    @Test
    fun pauseClearsHudBlocksUtterancesAndResumeRestoresListening() {
        var now = 1_000L
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = BilingualInterpreterEngine(clock = { now }, onVoiceRequest = { requests.add(it) })
        val first = engine.handleUtterance("Hello")
        assertNotNull(first)
        assertEquals(1, engine.state.value.activeCards.size)
        assertEquals(1, engine.state.value.transcript.size)

        val pausedState = engine.pause()
        assertTrue(pausedState.isPaused)
        assertEquals(InterpreterStatus.PAUSED, pausedState.status)
        assertTrue(pausedState.activeCards.isEmpty())
        assertEquals(1, engine.state.value.transcript.size)

        now = 2_000L
        assertNull(engine.handleUtterance("Thank you"))
        assertNull(engine.handleWearerUtterance("Goodbye"))
        assertEquals(1, engine.state.value.transcript.size)
        assertEquals(first, engine.state.value.lastTurn)
        assertTrue(engine.state.value.activeCards.isEmpty())
        assertTrue(requests.size == 1)

        val resumed = engine.resume()
        assertFalse(resumed.isPaused)
        assertEquals(InterpreterStatus.LISTENING, resumed.status)
        val next = engine.handleUtterance("Thank you")
        assertNotNull(next)
        assertTrue(next!!.success)
        assertEquals("ありがとうございます", next.translatedText)
        assertEquals(2, engine.state.value.transcript.size)
        assertEquals(2, requests.size)
    }

    @Test
    fun togglePausedAndSetPrivacyPauseAliasesWork() {
        val engine = BilingualInterpreterEngine()
        assertTrue(engine.togglePaused())
        assertTrue(engine.state.value.isPaused)
        assertFalse(engine.togglePaused())
        assertFalse(engine.state.value.isPaused)

        engine.setPrivacyPause(true)
        assertTrue(engine.state.value.isPaused)
        engine.setPrivacyPause(false)
        assertFalse(engine.state.value.isPaused)
        engine.setPaused(true)
        assertEquals(InterpreterStatus.PAUSED, engine.state.value.status)
        engine.setPaused(false)
        assertEquals(InterpreterStatus.LISTENING, engine.state.value.status)
    }

    @Test
    fun swapLanguagesReversesDirectionsAndPreservesTranscript() {
        val engine = BilingualInterpreterEngine("en", "ja")
        val first = engine.handleUtterance("Hello")
        assertNotNull(first)
        assertEquals("EN -> JA", first!!.directionArrow)
        assertEquals(1, engine.state.value.transcript.size)

        val swapped = engine.swapLanguages()
        assertEquals("ja", swapped.wearerLanguage)
        assertEquals("en", swapped.interlocutorLanguage)
        assertEquals("JA -> EN", swapped.directionArrow)
        assertEquals(1, swapped.transcript.size)
        assertEquals(first, swapped.transcript.single())

        val next = engine.handleUtterance("こんにちは")
        assertNotNull(next)
        assertEquals(SpeakerRole.WEARER, next!!.speaker)
        assertEquals("ja", next.sourceLanguage)
        assertEquals("en", next.targetLanguage)
        assertEquals("JA -> EN", next.directionArrow)
        assertEquals("Hello", next.translatedText)
        assertEquals("amelia", next.voiceId)

        engine.swapSpeakerLanguages()
        assertEquals("en", engine.state.value.wearerLanguage)
        assertEquals("ja", engine.state.value.interlocutorLanguage)
    }

    @Test
    fun setLanguagesNormalizesUnknownCodesAndUpdatesState() {
        val engine = BilingualInterpreterEngine()
        val state = engine.setLanguages("xx-YY", "de-DE")
        assertEquals("en", state.wearerLanguage)
        assertEquals("de", state.interlocutorLanguage)
        assertEquals("EN -> DE", state.directionArrow)

        engine.setWearerLanguage("fr-FR")
        engine.setInterlocutorLanguage("pt-BR")
        assertEquals("fr", engine.state.value.wearerLanguage)
        assertEquals("pt", engine.state.value.interlocutorLanguage)
    }

    // ───────────────────────── HUD card aging & TTL ──────────────────────────

    @Test
    fun hudCardAgesOutAtTtlBoundaryAndTickEvictsExpiredCards() {
        var now = 1_000L
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(cardTtlMs = 1_000L),
            clock = { now },
        )
        val turn = engine.handleUtterance("Hello")
        assertNotNull(turn)
        val card = engine.state.value.activeCards.single()
        assertEquals(1_000L, card.createdAtMs)
        assertEquals(1_000L, card.displayTtlMs)
        assertEquals(2_000L, card.expiresAtMs)
        assertTrue(card.isActiveAt(1_000L))
        assertTrue(card.isActiveAt(1_999L))
        assertFalse(card.isActiveAt(2_000L))
        assertTrue(card.isExpiredAt(2_000L))
        assertEquals(1_000L, card.remainingTtlMs(1_000L))
        assertEquals(1L, card.remainingTtlMs(1_999L))
        assertEquals(0L, card.remainingTtlMs(5_000L))

        assertEquals(1, engine.activeCardsAt(1_999L).size)
        assertTrue(engine.activeCardsAt(2_000L).isEmpty())
        assertEquals(1, engine.state.value.activeCards.size)

        now = 1_500L
        assertEquals(1, engine.tick().activeCards.size)
        now = 2_000L
        assertTrue(engine.tick().activeCards.isEmpty())
    }

    @Test
    fun hudCardOpacityFadesOnlyInTailWindow() {
        val card = InterpreterHudCard(
            id = "c1",
            sourceText = "Hello",
            translatedText = "\u3053\u3093\u306b\u3061\u306f",
            sourceLanguage = "en",
            targetLanguage = "ja",
            speaker = SpeakerRole.WEARER,
            speakerBadge = "WEARER",
            directionArrow = "EN -> JA",
            romanization = "konnichiwa",
            confidence = 0.97f,
            voiceId = "haruka",
            createdAtMs = 1_000L,
            displayTtlMs = 6_000L,
        )
        assertEquals(1f, card.opacityAt(1_000L), 0.0001f)
        assertEquals(1f, card.opacityAt(5_000L), 0.0001f)
        assertEquals(1f, card.opacityAt(6_200L), 0.0001f) // 800ms remaining / 800ms fade window
        assertEquals(0.5f, card.opacityAt(6_600L), 0.0001f)
        assertEquals(0f, card.opacityAt(7_000L), 0.0001f)
        assertEquals(0f, card.opacityAt(999L), 0.0001f)
        assertEquals(4_000L, card.ageMs(5_000L))
        assertTrue(card.requiresRomanization)
    }

    @Test
    fun newTurnExpiresAgedCardsBeforeAppendingAndRespectsMaxActiveCards() {
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(cardTtlMs = 1_000L, maxActiveCards = 2),
            clock = { 1_000L },
        )
        engine.handleUtterance("Hello", timestampMs = 1_000L)
        engine.handleUtterance("Thank you", timestampMs = 1_500L)
        // Bypass clock by passing explicit timestamps; third turn at 1_800 keeps all three.
        engine.handleUtterance("Goodbye", timestampMs = 1_800L)
        val ids = engine.state.value.activeCards.map { it.id }
        assertEquals(listOf("card-2", "card-3"), ids)

        // At t=2_600 card-2 (created 1_500, ttl 1_000 => expires 2_500) is gone.
        engine.handleUtterance("Please", timestampMs = 2_600L)
        val after = engine.state.value.activeCards
        assertEquals(2, after.size)
        assertEquals(listOf("card-3", "card-4"), after.map { it.id })
    }

    @Test
    fun dismissCardAndClearActiveCardsManageHud() {
        val engine = BilingualInterpreterEngine()
        engine.handleUtterance("Hello", timestampMs = 1_000L)
        engine.handleUtterance("Thank you", timestampMs = 1_100L)
        val cards = engine.state.value.activeCards
        assertEquals(2, cards.size)
        assertTrue(engine.dismissCard(cards[0].id))
        assertFalse(engine.dismissCard(cards[0].id))
        assertEquals(listOf(cards[1].id), engine.state.value.activeCards.map { it.id })
        assertTrue(engine.clearActiveCards().activeCards.isEmpty())
        assertEquals(2, engine.state.value.transcript.size)
    }

    // ───────────────────────── Transcript history & export ───────────────────

    @Test
    fun transcriptHistoryRespectsMaxEntriesAndClearResetsLastTurn() {
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(maxTranscriptEntries = 2),
        )
        engine.handleUtterance("Hello", timestampMs = 1_000L)
        engine.handleUtterance("Thank you", timestampMs = 1_100L)
        engine.handleUtterance("Goodbye", timestampMs = 1_200L)
        val transcript = engine.state.value.transcript
        assertEquals(2, transcript.size)
        assertEquals(listOf("turn-2", "turn-3"), transcript.map { it.id })
        assertEquals("Goodbye", engine.state.value.lastTurn!!.sourceText)

        val cleared = engine.clearHistory()
        assertTrue(cleared.transcript.isEmpty())
        assertNull(cleared.lastTurn)
        assertNull(cleared.lastError)
        assertEquals(0, cleared.turnCount)
    }

    @Test
    fun markdownExportIncludesDirectionRomanizationVoiceConfidenceAndSource() {
        var now = 1_000L
        val engine = BilingualInterpreterEngine(clock = { now })
        engine.handleUtterance("Hello")
        now = 2_000L
        engine.handleUtterance("こんにちは")
        now = 3_000L
        val markdown = engine.exportTranscriptMarkdown()

        assertTrue(markdown.startsWith("# Blood Aura Live Interpreter Transcript"))
        assertTrue(markdown.contains("**Wearer language:** English (US) (en)"))
        assertTrue(markdown.contains("**Interlocutor language:** Japanese (ja)"))
        assertTrue(markdown.contains("**Turns:** 2"))
        assertTrue(markdown.contains("1. WEARER \u00b7 EN -> JA"))
        assertTrue(markdown.contains("2. INTERLOCUTOR \u00b7 JA -> EN"))
        assertTrue(markdown.contains("**Source (EN):** Hello"))
        assertTrue(markdown.contains("**Translation (JA):** こんにちは"))
        assertTrue(markdown.contains("**Pronunciation:** konnichiwa"))
        assertTrue(markdown.contains("**Confidence:** 97%"))
        assertTrue(markdown.contains("`haruka`"))
        assertTrue(markdown.contains("`amelia`"))
        assertTrue(markdown.contains("offline"))
        assertTrue(markdown.contains("**Spoken:** yes"))
        assertTrue(markdown.endsWith("\n"))
    }

    @Test
    fun markdownExportEscapesPipesAndNewlinesAndHandlesEmptyTranscript() {
        val empty = BilingualInterpreterEngine()
        val emptyMd = empty.exportMarkdown(timestampMs = 42L)
        assertTrue(emptyMd.contains("_No conversation turns recorded._"))

        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "es"),
            translator = InterpreterTranslator { _, _, _ ->
                InterpreterTranslation(text = "line one | line two\nline three", provider = "mock|mt")
            },
        )
        engine.handleUtterance("Quantum flux capacitor")
        val md = engine.exportTranscriptMarkdown()
        assertTrue(md.contains("line one \\| line two line three"))
        assertTrue(md.contains("mock\\|mt"))
    }

    @Test
    fun jsonExportIsValidSerializedTranscriptWithTurnFields() {
        val engine = BilingualInterpreterEngine()
        engine.handleUtterance("Hello", timestampMs = 1_000L)
        engine.handleUtterance("こんにちは", timestampMs = 2_000L)
        val jsonText = engine.exportJson(pretty = true, timestampMs = 3_000L)
        assertTrue(jsonText.contains("\n"))

        val root = Json.parseToJsonElement(jsonText).jsonObject
        assertEquals("bloodaura.interpreter.transcript.v1", root["schema"]!!.jsonPrimitive.content)
        assertEquals(3_000L, root["exportedAtMs"]!!.jsonPrimitive.content.toLong())
        assertEquals("en", root["wearerLanguage"]!!.jsonPrimitive.content)
        assertEquals("ja", root["interlocutorLanguage"]!!.jsonPrimitive.content)
        assertEquals(2, root["turnCount"]!!.jsonPrimitive.int)
        val turns = root["turns"]!!.jsonArray
        assertEquals(2, turns.size)

        val first = turns[0].jsonObject
        assertEquals("turn-1", first["id"]!!.jsonPrimitive.content)
        assertEquals("WEARER", first["speaker"]!!.jsonPrimitive.content)
        assertEquals("EN -> JA", first["directionArrow"]!!.jsonPrimitive.content)
        assertEquals("Hello", first["sourceText"]!!.jsonPrimitive.content)
        assertEquals("こんにちは", first["translatedText"]!!.jsonPrimitive.content)
        assertEquals("konnichiwa", first["romanization"]!!.jsonPrimitive.content)
        assertEquals("haruka", first["voiceId"]!!.jsonPrimitive.content)
        assertEquals("PHRASEBOOK", first["translationSource"]!!.jsonPrimitive.content)

        val compact = engine.exportTranscript(InterpreterExportFormat.JSON, pretty = false, timestampMs = 3_000L)
        assertFalse(compact.contains("\n"))
        assertEquals(2, Json.parseToJsonElement(compact).jsonObject["turns"]!!.jsonArray.size)
    }

    @Test
    fun exportFormatDispatchHandlesMarkdownAndJson() {
        val engine = BilingualInterpreterEngine()
        engine.handleUtterance("Hello", timestampMs = 1_000L)
        val md = engine.exportTranscript(InterpreterExportFormat.MARKDOWN, timestampMs = 2_000L)
        val json = engine.exportTranscript(InterpreterExportFormat.JSON, pretty = false, timestampMs = 2_000L)
        assertTrue(md.startsWith("# Blood Aura"))
        assertTrue(json.startsWith("{"))
        assertTrue(md.contains("**Turns:** 1"))
    }

    // ───────────────────────── Input validation & reset ──────────────────────

    @Test
    fun blankUtteranceIsIgnoredWithoutMutatingState() {
        val engine = BilingualInterpreterEngine()
        val before = engine.state.value
        assertNull(engine.handleUtterance(""))
        assertNull(engine.handleUtterance("   \n\t "))
        assertEquals(before, engine.state.value)
        assertTrue(engine.state.value.transcript.isEmpty())
        assertTrue(engine.state.value.activeCards.isEmpty())
        assertNull(engine.lastSynthesisRequest)
    }

    @Test
    fun gibberishWithoutPluginFailsGracefullyAndRecordsError() {
        val cards = ArrayList<InterpreterHudCard>()
        val engine = BilingualInterpreterEngine(onHudCard = { cards.add(it) })
        val turn = engine.handleUtterance("Quantum flux capacitor calibration")
        assertNotNull(turn)
        assertFalse(turn!!.success)
        assertTrue(turn.error!!.contains("No translation available"))
        assertEquals(TranslationSource.NONE, turn.translationSource)
        assertTrue(cards.isEmpty())
        assertEquals(InterpreterStatus.ERROR, engine.state.value.status)
        assertEquals(1, engine.state.value.transcript.size)
        assertEquals(turn, engine.state.value.lastTurn)
        assertEquals("haruka", turn.voiceId)
    }

    @Test
    fun resetClearsTranscriptCardsAndSynthesisRequestButKeepsLanguages() {
        val engine = BilingualInterpreterEngine("en", "fr")
        engine.handleUtterance("Hello", timestampMs = 1_000L)
        assertNotNull(engine.lastSynthesisRequest)
        assertEquals(1, engine.state.value.transcript.size)
        assertEquals(1, engine.state.value.activeCards.size)

        val reset = engine.reset()
        assertEquals("en", reset.wearerLanguage)
        assertEquals("fr", reset.interlocutorLanguage)
        assertTrue(reset.transcript.isEmpty())
        assertTrue(reset.activeCards.isEmpty())
        assertNull(reset.lastTurn)
        assertNull(reset.lastError)
        assertEquals(InterpreterStatus.IDLE, reset.status)
        assertNull(engine.lastSynthesisRequest)
    }

    @Test
    fun turnHistoryAlternatesFallbackSpeakerForOutOfPairUtterance() {
        val engine = BilingualInterpreterEngine(
            config = InterpreterConfig(wearerLanguage = "en", interlocutorLanguage = "ja"),
            translator = InterpreterTranslator { text, source, target ->
                InterpreterTranslation(text = "$target:$text", provider = "mock")
            },
        )
        val first = engine.handleUtterance("Quantum flux capacitor calibration")
        assertNotNull(first)
        assertEquals(SpeakerRole.WEARER, first!!.speaker)
        assertEquals("en", first.sourceLanguage)
        assertEquals("ja", first.targetLanguage)

        val second = engine.handleUtterance("Quantum flux capacitor calibration")
        assertNotNull(second)
        assertEquals(SpeakerRole.INTERLOCUTOR, second!!.speaker)
        assertEquals("ja", second.sourceLanguage)
        assertEquals("en", second.targetLanguage)
        assertEquals("JA -> EN", second.directionArrow)
    }
}
