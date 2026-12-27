package com.bloodaura.voice.interpreter

import com.bloodaura.neutts.NeuTtsSynthesisRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.time.Instant
import java.util.Locale

// ─────────────────────────────── Speakers ────────────────────────────────────

/**
 * The two participants in a face-to-face bilingual conversation.
 *
 * [WEARER] is the person wearing XREAL Aura; [INTERLOCUTOR] is the person
 * standing opposite them. The turn router uses the detected language to infer
 * the speaker automatically (or accepts an explicit role from a diarizer).
 */
@Serializable
enum class SpeakerRole(val badge: String) {
    WEARER("WEARER"),
    INTERLOCUTOR("INTERLOCUTOR");

    val other: SpeakerRole
        get() = if (this == WEARER) INTERLOCUTOR else WEARER
}

/** High-level operating state of the interpreter session. */
@Serializable
enum class InterpreterStatus {
    IDLE,
    LISTENING,
    PAUSED,
    ERROR,
}

/** Where a translated line came from. */
@Serializable
enum class TranslationSource {
    PHRASEBOOK,
    PLUGIN,
    NONE,
}

/** Export container formats for conversation history. */
enum class InterpreterExportFormat {
    MARKDOWN,
    JSON,
}

// ─────────────────────────── Language & voice catalogue ──────────────────────

/**
 * Languages and stock NeuTTS Mini 1 voice mapping used by the interpreter.
 *
 * All nine NeuTTS Mini 1 base languages are supported plus `en-GB` as a
 * regional variant. Default stock voices follow the interpreter routing table
 * (notably British English uses `oscar`, US English uses `amelia`).
 */
object InterpreterLanguages {
    const val ENGLISH_US: String = "en"
    const val ENGLISH_UK: String = "en-GB"

    /** The nine base NeuTTS Mini 1 languages in display order. */
    val baseLanguages: List<String> = listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")

    /** Every accepted language code, including the British English variant. */
    val supportedLanguages: List<String> = listOf("en", "en-GB", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")

    private val displayNames: Map<String, String> = mapOf(
        "en" to "English (US)",
        "en-GB" to "English (UK)",
        "de" to "German",
        "es" to "Spanish",
        "fr" to "French",
        "it" to "Italian",
        "ja" to "Japanese",
        "ko" to "Korean",
        "pt" to "Portuguese",
        "zh" to "Chinese",
    )

    private val nativeNames: Map<String, String> = mapOf(
        "en" to "English",
        "en-GB" to "English (UK)",
        "de" to "Deutsch",
        "es" to "Espa\u00f1ol",
        "fr" to "Fran\u00e7ais",
        "it" to "Italiano",
        "ja" to "\u65e5\u672c\u8a9e",
        "ko" to "\ud55c\uad6d\uc5b4",
        "pt" to "Portugu\u00eas",
        "zh" to "\u4e2d\u6587",
    )

    private val defaultVoices: Map<String, String> = mapOf(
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

    private val aliases: Map<String, String> = mapOf(
        "english" to "en",
        "english (us)" to "en",
        "american english" to "en",
        "english (uk)" to "en-GB",
        "british english" to "en-GB",
        "british" to "en-GB",
        "uk" to "en-GB",
        "en-uk" to "en-GB",
        "deutsch" to "de",
        "german" to "de",
        "espanol" to "es",
        "espa\u00f1ol" to "es",
        "spanish" to "es",
        "francais" to "fr",
        "fran\u00e7ais" to "fr",
        "french" to "fr",
        "italian" to "it",
        "italiano" to "it",
        "japanese" to "ja",
        "\u65e5\u672c\u8a9e" to "ja",
        "korean" to "ko",
        "\ud55c\uad6d\uc5b4" to "ko",
        "portuguese" to "pt",
        "portugues" to "pt",
        "portugu\u00eas" to "pt",
        "chinese" to "zh",
        "mandarin" to "zh",
        "\u4e2d\u6587" to "zh",
    )

    private val romanizedLanguages: Set<String> = setOf("ja", "ko", "zh")

    /** Returns a normalized supported language code, or `null` for unknown input. */
    fun normalizeOrNull(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-') ?: return null
        if (value.isEmpty()) return null
        if (value == "en-gb") return ENGLISH_UK
        aliases[value]?.let { return it }
        val base = value.substringBefore('-')
        if (base in baseLanguages) return base
        return null
    }

    /** Returns a normalized supported language code, fallback to `en`. */
    fun normalize(raw: String?): String = normalizeOrNull(raw) ?: ENGLISH_US

    /** Alias for [normalize]. */
    fun normalizeLanguage(raw: String?): String = normalize(raw)

    /** The ISO 639-1 base language code (e.g. `en-GB` -> `en`). */
    fun baseLanguage(language: String?): String =
        normalize(language).substringBefore('-')

    /** Default stock NeuTTS Mini 1 voice for [language]. */
    fun defaultVoiceFor(language: String?): String {
        val code = normalize(language)
        return defaultVoices[code] ?: defaultVoices[ENGLISH_US] ?: "amelia"
    }

    /** Alias for [defaultVoiceFor]. */
    fun defaultVoiceId(language: String?): String = defaultVoiceFor(language)

    fun displayName(language: String?): String = displayNames[normalize(language)] ?: "English (US)"

    fun nativeName(language: String?): String = nativeNames[normalize(language)] ?: "English"

    fun isSupported(raw: String?): Boolean = normalizeOrNull(raw) != null

    /** True for languages whose translated line benefits from a romanized hint. */
    fun requiresRomanization(language: String?): Boolean =
        baseLanguage(language) in romanizedLanguages

    /** Formats a HUD direction arrow such as `EN -> JA` or `EN-GB -> DE`. */
    fun directionArrow(sourceLanguage: String?, targetLanguage: String?): String =
        "${normalize(sourceLanguage).uppercase(Locale.ROOT)} -> ${normalize(targetLanguage).uppercase(Locale.ROOT)}"

    /** Folds diacritics and strips combining marks for lenient matching/detection. */
    fun foldDiacritics(text: String): String {
        if (text.isEmpty()) return text
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val stripped = decomposed.replace(COMBINING_MARKS_REGEX, "")
        return stripped
    }

    private val COMBINING_MARKS_REGEX = Regex("\\p{M}+")
}

// ─────────────────────────── HUD card & turn models ──────────────────────────

/**
 * One dual-pane spatial subtitle card projected into Aura's additive optics.
 *
 * The card carries both the spoken source line and the translated line, an
 * optional romanization/phonetic hint for Japanese/Korean/Chinese, the speaker
 * badge, the language direction arrow, confidence, the NeuTTS Mini 1 voice that
 * speaks the translation, and a display TTL used for automatic HUD aging.
 */
@Serializable
data class InterpreterHudCard(
    val id: String,
    val sourceText: String,
    val translatedText: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val speaker: SpeakerRole,
    val speakerBadge: String,
    val directionArrow: String,
    val romanization: String? = null,
    val sourceRomanization: String? = null,
    val confidence: Float,
    val voiceId: String,
    val createdAtMs: Long,
    val displayTtlMs: Long,
    val isOffline: Boolean = false,
    val provider: String = "",
) {
    companion object {
        const val DEFAULT_TTL_MS: Long = 6_000L
        const val DEFAULT_FADE_MS: Long = 800L
    }

    /** Absolute timestamp at which this card disappears from the HUD. */
    val expiresAtMs: Long
        get() = createdAtMs + displayTtlMs.coerceAtLeast(0L)

    fun ageMs(nowMs: Long): Long = (nowMs - createdAtMs).coerceAtLeast(0L)

    fun remainingTtlMs(nowMs: Long): Long = (expiresAtMs - nowMs).coerceAtLeast(0L)

    fun isActiveAt(nowMs: Long): Boolean = nowMs >= createdAtMs && nowMs < expiresAtMs

    fun isExpiredAt(nowMs: Long): Boolean = nowMs >= expiresAtMs

    /** Fade opacity for additive-optics rendering; fades out over the tail. */
    fun opacityAt(nowMs: Long = createdAtMs): Float {
        if (!isActiveAt(nowMs)) return 0f
        val remaining = remainingTtlMs(nowMs).toFloat()
        val fadeWindow = minOf(DEFAULT_FADE_MS.toFloat(), displayTtlMs.toFloat().coerceAtLeast(1f))
        return (remaining / fadeWindow).coerceIn(0f, 1f)
    }

    /** True when the translated language normally needs romanization. */
    val requiresRomanization: Boolean
        get() = InterpreterLanguages.requiresRomanization(targetLanguage)
}

/** One recorded conversation turn in the transcript history. */
@Serializable
data class InterpreterTurn(
    val id: String,
    val sequence: Int,
    val timestampMs: Long,
    val speaker: SpeakerRole,
    val speakerBadge: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val directionArrow: String,
    val sourceText: String,
    val translatedText: String,
    val romanization: String? = null,
    val sourceRomanization: String? = null,
    val confidence: Float = 0f,
    val voiceId: String,
    val provider: String,
    val translationSource: TranslationSource,
    val offline: Boolean = false,
    val spoken: Boolean = false,
    val success: Boolean = true,
    val error: String? = null,
)

/** Immutable snapshot published through [BilingualInterpreterEngine.state]. */
@Serializable
data class InterpreterState(
    val status: InterpreterStatus = InterpreterStatus.IDLE,
    val wearerLanguage: String = InterpreterLanguages.ENGLISH_US,
    val interlocutorLanguage: String = "ja",
    val autoSpeak: Boolean = true,
    val isPaused: Boolean = false,
    val activeCards: List<InterpreterHudCard> = emptyList(),
    val transcript: List<InterpreterTurn> = emptyList(),
    val lastTurn: InterpreterTurn? = null,
    val lastError: String? = null,
) {
    /** Direction arrow for the wearer's next turn. */
    val directionArrow: String
        get() = InterpreterLanguages.directionArrow(wearerLanguage, interlocutorLanguage)

    val turnCount: Int
        get() = transcript.size

    /** Cards that have not aged out at [nowMs]. */
    fun visibleCardsAt(nowMs: Long): List<InterpreterHudCard> =
        activeCards.filter { !it.isExpiredAt(nowMs) }
}

/** Engine configuration. */
data class InterpreterConfig(
    val wearerLanguage: String = InterpreterLanguages.ENGLISH_US,
    val interlocutorLanguage: String = "ja",
    val autoSpeak: Boolean = true,
    val cardTtlMs: Long = InterpreterHudCard.DEFAULT_TTL_MS,
    val maxActiveCards: Int = 3,
    val maxTranscriptEntries: Int = 200,
    val phrasebookEnabled: Boolean = true,
    val preferOfflinePhrasebook: Boolean = true,
    val speechRate: Float = 1f,
    /** When true, the engine never invokes the plug-in translator (airplane mode). */
    val offlineOnly: Boolean = false,
)

/** Serialized transcript JSON envelope. */
@Serializable
data class InterpreterTranscriptDocument(
    val schema: String = "bloodaura.interpreter.transcript.v1",
    val exportedAtMs: Long,
    val wearerLanguage: String,
    val interlocutorLanguage: String,
    val autoSpeak: Boolean,
    val turnCount: Int,
    val turns: List<InterpreterTurn>,
)

// ───────────────────────────── Translation plug-in ───────────────────────────

/** Result returned by a plug-in translator implementation. */
data class InterpreterTranslation(
    val text: String,
    val romanization: String? = null,
    val confidence: Float = 1f,
    val provider: String = "plugin",
    val offline: Boolean = false,
)

/**
 * Pluggable translation seam. Implementations may call an on-device model, a
 * cloud service, or a test double. Return `null` (or blank text) when the
 * translator cannot handle the utterance so the engine can report failure.
 */
fun interface InterpreterTranslator {
    fun translate(text: String, sourceLanguage: String, targetLanguage: String): InterpreterTranslation?
}

/** Convenience adapter for simple string-returning translators. */
fun stringInterpreterTranslator(
    block: (text: String, sourceLanguage: String, targetLanguage: String) -> String?,
): InterpreterTranslator = InterpreterTranslator { text, source, target ->
    block(text, source, target)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { InterpreterTranslation(text = it) }
}

// ─────────────────────────── Offline travel phrasebook ───────────────────────

@Serializable
enum class PhrasebookCategory {
    GREETINGS,
    DIRECTIONS,
    RESTAURANT,
    EMERGENCY,
    TECH_XR,
}

/** One canonical phrase with translations for all nine base languages. */
@Serializable
data class PhrasebookEntry(
    val id: String,
    val category: PhrasebookCategory,
    val translations: Map<String, String>,
    val romanizations: Map<String, String> = emptyMap(),
) {
    fun textFor(language: String?): String? =
        translations[InterpreterLanguages.baseLanguage(language)]

    fun romanizationFor(language: String?): String? =
        romanizations[InterpreterLanguages.baseLanguage(language)]

    fun supportedLanguages(): Set<String> = translations.keys
}

/** A phrase localized for one language, used by phrasebook browsing UIs. */
data class LocalizedPhrase(
    val entryId: String,
    val category: PhrasebookCategory,
    val language: String,
    val text: String,
    val romanization: String? = null,
)

/** Result of an offline phrasebook lookup. */
data class PhrasebookMatch(
    val entry: PhrasebookEntry,
    val sourceLanguage: String,
    val targetLanguage: String,
    val sourceText: String,
    val translatedText: String,
    val romanization: String? = null,
    val confidence: Float = 1f,
    val exact: Boolean = true,
    val matchKind: String = "exact",
)

/**
 * Built-in offline travel/essential phrasebook across all nine NeuTTS
 * languages: greetings, directions, restaurant, emergency and tech/XR phrases.
 * Works with no network connection and includes romanization hints for
 * Japanese, Korean and Chinese.
 */
object InterpreterPhrasebook {

    private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private fun entry(
        id: String,
        category: PhrasebookCategory,
        en: String,
        de: String,
        es: String,
        fr: String,
        it: String,
        ja: String,
        ko: String,
        pt: String,
        zh: String,
        jaRo: String,
        koRo: String,
        zhRo: String,
    ): PhrasebookEntry = PhrasebookEntry(
        id = id,
        category = category,
        translations = mapOf(
            "en" to en,
            "de" to de,
            "es" to es,
            "fr" to fr,
            "it" to it,
            "ja" to ja,
            "ko" to ko,
            "pt" to pt,
            "zh" to zh,
        ),
        romanizations = mapOf(
            "ja" to jaRo,
            "ko" to koRo,
            "zh" to zhRo,
        ),
    )

    val entries: List<PhrasebookEntry> = listOf(
        // ── Greetings ────────────────────────────────────────────────────────
        entry(
            id = "greeting_hello",
            category = PhrasebookCategory.GREETINGS,
            en = "Hello",
            de = "Hallo",
            es = "Hola",
            fr = "Bonjour",
            it = "Ciao",
            ja = "\u3053\u3093\u306b\u3061\u306f",
            ko = "\uc548\ub155\ud558\uc138\uc694",
            pt = "Ol\u00e1",
            zh = "\u4f60\u597d",
            jaRo = "konnichiwa",
            koRo = "annyeonghaseyo",
            zhRo = "n\u01d0 h\u01ceo",
        ),
        entry(
            id = "greeting_thank_you",
            category = PhrasebookCategory.GREETINGS,
            en = "Thank you",
            de = "Danke",
            es = "Gracias",
            fr = "Merci",
            it = "Grazie",
            ja = "\u3042\u308a\u304c\u3068\u3046\u3054\u3056\u3044\u307e\u3059",
            ko = "\uac10\uc0ac\ud569\ub2c8\ub2e4",
            pt = "Obrigado",
            zh = "\u8c22\u8c22",
            jaRo = "arigatou gozaimasu",
            koRo = "gamsahamnida",
            zhRo = "xi\u00e8xie",
        ),
        entry(
            id = "greeting_please",
            category = PhrasebookCategory.GREETINGS,
            en = "Please",
            de = "Bitte",
            es = "Por favor",
            fr = "S'il vous pla\u00eet",
            it = "Per favore",
            ja = "\u304a\u9858\u3044\u3057\u307e\u3059",
            ko = "\ubd80\ud0c1\ud569\ub2c8\ub2e4",
            pt = "Por favor",
            zh = "\u8bf7",
            jaRo = "onegaishimasu",
            koRo = "butakhamnida",
            zhRo = "q\u01d0ng",
        ),
        entry(
            id = "greeting_goodbye",
            category = PhrasebookCategory.GREETINGS,
            en = "Goodbye",
            de = "Auf Wiedersehen",
            es = "Adi\u00f3s",
            fr = "Au revoir",
            it = "Arrivederci",
            ja = "\u3055\u3088\u3046\u306a\u3089",
            ko = "\uc548\ub155\ud788 \uac00\uc138\uc694",
            pt = "Tchau",
            zh = "\u518d\u89c1",
            jaRo = "sayounara",
            koRo = "annyeonghi gaseyo",
            zhRo = "z\u00e0iji\u00e0n",
        ),
        entry(
            id = "greeting_excuse_me",
            category = PhrasebookCategory.GREETINGS,
            en = "Excuse me",
            de = "Entschuldigung",
            es = "Disculpe",
            fr = "Excusez-moi",
            it = "Mi scusi",
            ja = "\u3059\u307f\u307e\u305b\u3093",
            ko = "\uc2e4\ub840\ud569\ub2c8\ub2e4",
            pt = "Com licen\u00e7a",
            zh = "\u6253\u6270\u4e00\u4e0b",
            jaRo = "sumimasen",
            koRo = "sillyehamnida",
            zhRo = "d\u01cer\u01ceo y\u00edxi\u00e0",
        ),
        entry(
            id = "greeting_nice_to_meet",
            category = PhrasebookCategory.GREETINGS,
            en = "Nice to meet you",
            de = "Freut mich",
            es = "Mucho gusto",
            fr = "Enchant\u00e9",
            it = "Piacere",
            ja = "\u306f\u3058\u3081\u307e\u3057\u3066",
            ko = "\ub9cc\ub098\uc11c \ubc18\uac11\uc2b5\ub2c8\ub2e4",
            pt = "Prazer em conhec\u00ea-lo",
            zh = "\u5f88\u9ad8\u5174\u8ba4\u8bc6\u4f60",
            jaRo = "hajimemashite",
            koRo = "mannaseo bangapseumnida",
            zhRo = "h\u011bn g\u0101ox\u00ecng r\u00e8nshi n\u01d0",
        ),
        // ── Directions ───────────────────────────────────────────────────────
        entry(
            id = "directions_train_station",
            category = PhrasebookCategory.DIRECTIONS,
            en = "Where is the train station?",
            de = "Wo ist der Bahnhof?",
            es = "\u00bfD\u00f3nde est\u00e1 la estaci\u00f3n de tren?",
            fr = "O\u00f9 est la gare ?",
            it = "Dov'\u00e8 la stazione dei treni?",
            ja = "\u99c5\u306f\u3069\u3053\u3067\u3059\u304b\uff1f",
            ko = "\uae30\ucc28\uc5ed\uc774 \uc5b4\ub514\uc5d0 \uc788\uc2b5\ub2c8\uae4c?",
            pt = "Onde fica a esta\u00e7\u00e3o de trem?",
            zh = "\u706b\u8f66\u7ad9\u5728\u54ea\u91cc\uff1f",
            jaRo = "eki wa doko desu ka?",
            koRo = "gichayeogi eodie isseumnikka?",
            zhRo = "hu\u01d4ch\u0113zh\u00e0n z\u00e0i n\u01cel\u01d0?",
        ),
        entry(
            id = "directions_how_much",
            category = PhrasebookCategory.DIRECTIONS,
            en = "How much does it cost?",
            de = "Wie viel kostet das?",
            es = "\u00bfCu\u00e1nto cuesta?",
            fr = "Combien \u00e7a co\u00fbte ?",
            it = "Quanto costa?",
            ja = "\u3044\u304f\u3089\u3067\u3059\u304b\uff1f",
            ko = "\uc5bc\ub9c8\uc785\ub2c8\uae4c?",
            pt = "Quanto custa?",
            zh = "\u591a\u5c11\u94b1\uff1f",
            jaRo = "ikura desu ka?",
            koRo = "eolmaimnikka?",
            zhRo = "du\u014dsh\u01ceo qi\u00e1n?",
        ),
        entry(
            id = "directions_turn_left",
            category = PhrasebookCategory.DIRECTIONS,
            en = "Turn left",
            de = "Links abbiegen",
            es = "Gire a la izquierda",
            fr = "Tournez \u00e0 gauche",
            it = "Gira a sinistra",
            ja = "\u5de6\u306b\u66f2\u304c\u3063\u3066\u304f\u3060\u3055\u3044",
            ko = "\uc67c\ucfe1\uc73c\ub85c \uac00\uc138\uc694",
            pt = "Vire \u00e0 esquerda",
            zh = "\u5411\u5de6\u8f6c",
            jaRo = "hidari ni magatte kudasai",
            koRo = "oenjjogeuro gaseyo",
            zhRo = "xi\u00e0ng zu\u01d2 zhu\u01cen",
        ),
        entry(
            id = "directions_turn_right",
            category = PhrasebookCategory.DIRECTIONS,
            en = "Turn right",
            de = "Rechts abbiegen",
            es = "Gire a la derecha",
            fr = "Tournez \u00e0 droite",
            it = "Gira a destra",
            ja = "\u53f3\u306b\u66f2\u304c\u3063\u3066\u304f\u3060\u3055\u3044",
            ko = "\uc624\ub978\ucfe1\uc73c\ub85c \uac00\uc138\uc694",
            pt = "Vire \u00e0 direita",
            zh = "\u5411\u53f3\u8f6c",
            jaRo = "migi ni magatte kudasai",
            koRo = "oreunjjogeuro gaseyo",
            zhRo = "xi\u00e0ng y\u00f2u zhu\u01cen",
        ),
        entry(
            id = "directions_go_straight",
            category = PhrasebookCategory.DIRECTIONS,
            en = "Go straight",
            de = "Geradeaus gehen",
            es = "Siga recto",
            fr = "Allez tout droit",
            it = "Vai dritto",
            ja = "\u307e\u3063\u3059\u3050\u884c\u3063\u3066\u304f\u3060\u3055\u3044",
            ko = "\uc9c1\uc9c4\ud558\uc138\uc694",
            pt = "Siga em frente",
            zh = "\u4e00\u76f4\u8d70",
            jaRo = "massugu itte kudasai",
            koRo = "jikjinhaseyo",
            zhRo = "y\u00eczh\u00ed z\u01d2u",
        ),
        // ── Restaurant ───────────────────────────────────────────────────────
        entry(
            id = "restaurant_table_for_two",
            category = PhrasebookCategory.RESTAURANT,
            en = "A table for two, please",
            de = "Einen Tisch f\u00fcr zwei, bitte",
            es = "Una mesa para dos, por favor",
            fr = "Une table pour deux, s'il vous pla\u00eet",
            it = "Un tavolo per due, per favore",
            ja = "\u4e8c\u4eba\u306e\u30c6\u30fc\u30d6\u30eb\u3092\u304a\u9858\u3044\u3057\u307e\u3059",
            ko = "\ub450 \uba85 \uc790\ub9ac \ubd80\ud0c1\ud569\ub2c8\ub2e4",
            pt = "Uma mesa para dois, por favor",
            zh = "\u8bf7\u7ed9\u6211\u4eec\u4e00\u5f20\u4e24\u4eba\u684c",
            jaRo = "futari no teeburu o onegaishimasu",
            koRo = "du myeong jari butakhamnida",
            zhRo = "q\u01d0ng g\u011bij\u01d2 w\u01d9men y\u00ec zh\u0101ng li\u01ceng r\u00e9n zhu\u014d",
        ),
        entry(
            id = "restaurant_menu",
            category = PhrasebookCategory.RESTAURANT,
            en = "The menu, please",
            de = "Die Speisekarte, bitte",
            es = "El men\u00fa, por favor",
            fr = "Le menu, s'il vous pla\u00eet",
            it = "Il men\u00f9, per favore",
            ja = "\u30e1\u30cb\u30e5\u30fc\u3092\u304a\u9858\u3044\u3057\u307e\u3059",
            ko = "\uba54\ub274\ud310 \ubd80\ud0c1\ud569\ub2c8\ub2e4",
            pt = "O card\u00e1pio, por favor",
            zh = "\u8bf7\u7ed9\u6211\u83dc\u5355",
            jaRo = "menyuu o onegaishimasu",
            koRo = "menyupan butakhamnida",
            zhRo = "q\u01d0ng g\u011bi w\u01d2 c\u00e0id\u0101n",
        ),
        entry(
            id = "restaurant_vegetarian",
            category = PhrasebookCategory.RESTAURANT,
            en = "I am vegetarian",
            de = "Ich bin Vegetarier",
            es = "Soy vegetariano",
            fr = "Je suis v\u00e9g\u00e9tarien",
            it = "Sono vegetariano",
            ja = "\u79c1\u306f\u30d9\u30b8\u30bf\u30ea\u30a2\u30f3\u3067\u3059",
            ko = "\uc800\ub294 \ucc44\uc2dd\uc8fc\uc758\uc790\uc785\ub2c8\ub2e4",
            pt = "Sou vegetariano",
            zh = "\u6211\u662f\u7d20\u98df\u8005",
            jaRo = "watashi wa bejitarian desu",
            koRo = "jeoneun chaesikjuuijaimnida",
            zhRo = "w\u01d2 sh\u00ec s\u00f9sh\u00edzh\u011b",
        ),
        entry(
            id = "restaurant_water",
            category = PhrasebookCategory.RESTAURANT,
            en = "Water, please",
            de = "Wasser, bitte",
            es = "Agua, por favor",
            fr = "De l'eau, s'il vous pla\u00eet",
            it = "Acqua, per favore",
            ja = "\u304a\u6c34\u3092\u304f\u3060\u3055\u3044",
            ko = "\ubb3c \uc8fc\uc138\uc694",
            pt = "\u00c1gua, por favor",
            zh = "\u8bf7\u7ed9\u6211\u6c34",
            jaRo = "omizu o kudasai",
            koRo = "mul juseyo",
            zhRo = "q\u01d0ng g\u011bi w\u01d2 shu\u01d0",
        ),
        entry(
            id = "restaurant_bill",
            category = PhrasebookCategory.RESTAURANT,
            en = "The bill, please",
            de = "Die Rechnung, bitte",
            es = "La cuenta, por favor",
            fr = "L'addition, s'il vous pla\u00eet",
            it = "Il conto, per favore",
            ja = "\u304a\u4f1a\u8a08\u3092\u304a\u9858\u3044\u3057\u307e\u3059",
            ko = "\uacc4\uc0b0\uc11c \uc8fc\uc138\uc694",
            pt = "A conta, por favor",
            zh = "\u8bf7\u7ed3\u8d26",
            jaRo = "okaikei o onegaishimasu",
            koRo = "gyesanseo juseyo",
            zhRo = "q\u01d0ng ji\u00e9zh\u00e0ng",
        ),
        // ── Emergency ────────────────────────────────────────────────────────
        entry(
            id = "emergency_help",
            category = PhrasebookCategory.EMERGENCY,
            en = "Help!",
            de = "Hilfe!",
            es = "\u00a1Ayuda!",
            fr = "Au secours !",
            it = "Aiuto!",
            ja = "\u52a9\u3051\u3066\u304f\u3060\u3055\u3044\uff01",
            ko = "\ub3c4\uc640\uc8fc\uc138\uc694!",
            pt = "Socorro!",
            zh = "\u6551\u547d\uff01",
            jaRo = "tasukete kudasai!",
            koRo = "dowajuseyo!",
            zhRo = "ji\u00f9m\u00ecng!",
        ),
        entry(
            id = "emergency_doctor",
            category = PhrasebookCategory.EMERGENCY,
            en = "I need a doctor",
            de = "Ich brauche einen Arzt",
            es = "Necesito un m\u00e9dico",
            fr = "J'ai besoin d'un m\u00e9decin",
            it = "Ho bisogno di un medico",
            ja = "\u533b\u8005\u304c\u5fc5\u8981\u3067\u3059",
            ko = "\uc758\uc0ac\uac00 \ud544\uc694\ud569\ub2c8\ub2e4",
            pt = "Preciso de um m\u00e9dico",
            zh = "\u6211\u9700\u8981\u533b\u751f",
            jaRo = "isha ga hitsuyou desu",
            koRo = "uisaga piryohamnida",
            zhRo = "w\u01d2 x\u016by\u00e0o y\u012bsh\u0113ng",
        ),
        entry(
            id = "emergency_hospital",
            category = PhrasebookCategory.EMERGENCY,
            en = "Where is the hospital?",
            de = "Wo ist das Krankenhaus?",
            es = "\u00bfD\u00f3nde est\u00e1 el hospital?",
            fr = "O\u00f9 est l'h\u00f4pital ?",
            it = "Dov'\u00e8 l'ospedale?",
            ja = "\u75c5\u9662\u306f\u3069\u3053\u3067\u3059\u304b\uff1f",
            ko = "\ubcc4\uc6d0\uc774 \uc5b4\ub514\uc5d0 \uc788\uc2b5\ub2c8\uae4c?",
            pt = "Onde fica o hospital?",
            zh = "\u533b\u9662\u5728\u54ea\u91cc\uff1f",
            jaRo = "byouin wa doko desu ka?",
            koRo = "byeongwoni eodie isseumnikka?",
            zhRo = "y\u012byu\u00e0n z\u00e0i n\u01cel\u01d0?",
        ),
        entry(
            id = "emergency_police",
            category = PhrasebookCategory.EMERGENCY,
            en = "Call the police",
            de = "Rufen Sie die Polizei",
            es = "Llame a la polic\u00eda",
            fr = "Appelez la police",
            it = "Chiami la polizia",
            ja = "\u8b66\u5bdf\u3092\u547c\u3093\u3067\u304f\u3060\u3055\u3044",
            ko = "\uacbd\ucc30\uc744 \ubd88\ub7ec \uc8fc\uc138\uc694",
            pt = "Chame a pol\u00edcia",
            zh = "\u8bf7\u53eb\u8b66\u5bdf",
            jaRo = "keisatsu o yonde kudasai",
            koRo = "gyeongchareul bulleo juseyo",
            zhRo = "q\u01d0ng ji\u00e0o j\u01d0ngch\u00e1",
        ),
        entry(
            id = "emergency_peanut_allergy",
            category = PhrasebookCategory.EMERGENCY,
            en = "I am allergic to peanuts",
            de = "Ich bin allergisch gegen Erdn\u00fcsse",
            es = "Soy al\u00e9rgico a los cacahuetes",
            fr = "Je suis allergique aux arachides",
            it = "Sono allergico alle arachidi",
            ja = "\u30d4\u30fc\u30ca\u30c3\u30c4\u30a2\u30ec\u30eb\u30ae\u30fc\u304c\u3042\u308a\u307e\u3059",
            ko = "\ub545\ucf69 \uc54c\ub808\ub974\uae30\uac00 \uc788\uc2b5\ub2c8\ub2e4",
            pt = "Sou al\u00e9rgico a amendoim",
            zh = "\u6211\u5bf9\u82b1\u751f\u8fc7\u654f",
            jaRo = "piinattsu arerugii ga arimasu",
            koRo = "ttangkong allereugiga itseumnida",
            zhRo = "w\u01d2 du\u00ec hu\u0101sh\u0113ng gu\u00f2m\u01d0n",
        ),
        // ── Tech / XR ────────────────────────────────────────────────────────
        entry(
            id = "tech_wifi_password",
            category = PhrasebookCategory.TECH_XR,
            en = "What is the Wi-Fi password?",
            de = "Wie lautet das WLAN-Passwort?",
            es = "\u00bfCu\u00e1l es la contrase\u00f1a del Wi-Fi?",
            fr = "Quel est le mot de passe Wi-Fi ?",
            it = "Qual \u00e8 la password del Wi-Fi?",
            ja = "Wi-Fi\u306e\u30d1\u30b9\u30ef\u30fc\u30c9\u306f\u4f55\u3067\u3059\u304b\uff1f",
            ko = "\uc640\uc774\ud30c\uc774 \ube44\ubc00\ubc88\ud638\uac00 \ubb34\uc5c7\uc785\ub2c8\uae4c?",
            pt = "Qual \u00e9 a senha do Wi-Fi?",
            zh = "Wi-Fi\u5bc6\u7801\u662f\u4ec0\u4e48\uff1f",
            jaRo = "wai-fai no pasuwaado wa nan desu ka?",
            koRo = "waipai bimilbeonhoga mueosimnikka?",
            zhRo = "Wi-Fi m\u00ecm\u01ce sh\u00ec sh\u00e9nme?",
        ),
        entry(
            id = "tech_where_to_charge",
            category = PhrasebookCategory.TECH_XR,
            en = "Where can I charge my device?",
            de = "Wo kann ich mein Ger\u00e4t aufladen?",
            es = "\u00bfD\u00f3nde puedo cargar mi dispositivo?",
            fr = "O\u00f9 puis-je charger mon appareil ?",
            it = "Dove posso caricare il dispositivo?",
            ja = "\u30c7\u30d0\u30a4\u30b9\u3092\u5145\u96fb\u3067\u304d\u308b\u5834\u6240\u306f\u3069\u3053\u3067\u3059\u304b\uff1f",
            ko = "\uae30\uae30\ub97c \ucda9\uc804\ud560 \uc218 \uc788\ub294 \uacf3\uc774 \uc5b4\ub514\uc785\ub2c8\uae4c?",
            pt = "Onde posso carregar meu dispositivo?",
            zh = "\u6211\u5728\u54ea\u91cc\u53ef\u4ee5\u7ed9\u8bbe\u5907\u5145\u7535\uff1f",
            jaRo = "debaisu o juuden dekiru basho wa doko desu ka?",
            koRo = "gigireul chungjeonhal su inneun gosi eodimnikka?",
            zhRo = "w\u01d2 z\u00e0i n\u01cel\u01d0 k\u011by\u01d0 g\u011bi sh\u00e8b\u00e8i ch\u014dngdi\u00e0n?",
        ),
        entry(
            id = "tech_ar_glasses",
            category = PhrasebookCategory.TECH_XR,
            en = "These are my AR glasses",
            de = "Das ist meine AR-Brille",
            es = "Estas son mis gafas de realidad aumentada",
            fr = "Ce sont mes lunettes de r\u00e9alit\u00e9 augment\u00e9e",
            it = "Questi sono i miei occhiali AR",
            ja = "\u3053\u308c\u306f\u79c1\u306eAR\u30b0\u30e9\u30b9\u3067\u3059",
            ko = "\uc774\uac83\uc740 \uc81c AR \uc548\uacbd\uc785\ub2c8\ub2e4",
            pt = "Estes s\u00e3o meus \u00f3culos de RA",
            zh = "\u8fd9\u662f\u6211\u7684AR\u773c\u955c",
            jaRo = "kore wa watashi no e-aru gurasu desu",
            koRo = "igeoseun je AR angyeongimnida",
            zhRo = "zh\u00e8 sh\u00ec w\u01d2 de AR y\u01cenj\u00ecng",
        ),
        entry(
            id = "tech_translate_this",
            category = PhrasebookCategory.TECH_XR,
            en = "Can you translate this?",
            de = "K\u00f6nnen Sie das \u00fcbersetzen?",
            es = "\u00bfPuede traducir esto?",
            fr = "Pouvez-vous traduire ceci ?",
            it = "Pu\u00f2 tradurre questo?",
            ja = "\u3053\u308c\u3092\u7ffb\u8a33\u3057\u3066\u3082\u3089\u3048\u307e\u3059\u304b\uff1f",
            ko = "\uc774\uac83\uc744 \ubc88\uc5ed\ud574 \uc8fc\uc2dc\uaca0\uc2b5\ub2c8\uae4c?",
            pt = "Pode traduzir isto?",
            zh = "\u4f60\u80fd\u7ffb\u8bd1\u8fd9\u4e2a\u5417\uff1f",
            jaRo = "kore o hon'yaku shite moraemasu ka?",
            koRo = "igeoseul beonyeokhae jusigetseumnikka?",
            zhRo = "n\u01d0 n\u00e9ng f\u0101ny\u00ec zh\u00e8ge ma?",
        ),
        entry(
            id = "tech_speak_slowly",
            category = PhrasebookCategory.TECH_XR,
            en = "Please speak slowly",
            de = "Bitte sprechen Sie langsam",
            es = "Hable despacio, por favor",
            fr = "Parlez lentement, s'il vous pla\u00eet",
            it = "Parli lentamente, per favore",
            ja = "\u3086\u3063\u304f\u308a\u8a71\u3057\u3066\u304f\u3060\u3055\u3044",
            ko = "\ucc9c\ucc9c\ud788 \ub9d0\uc500\ud574 \uc8fc\uc138\uc694",
            pt = "Fale devagar, por favor",
            zh = "\u8bf7\u8bf4\u6162\u4e00\u70b9",
            jaRo = "yukkuri hanashite kudasai",
            koRo = "cheoncheonhi malsseumhae juseyo",
            zhRo = "q\u01d0ng shu\u014d m\u00e0n y\u00ecdi\u01cen",
        ),
    )

    private val entryById: Map<String, PhrasebookEntry> = entries.associateBy { it.id }

    internal val entriesByLanguage: Map<String, Map<String, String>> = buildMap {
        val allEntries = InterpreterPhrasebook.entries
        for (language in InterpreterLanguages.baseLanguages) {
            val map = LinkedHashMap<String, String>()
            for (phraseEntry in allEntries) {
                val phrase = phraseEntry.translations[language] ?: continue
                map[normalizeForLookup(phrase)] = phraseEntry.id
            }
            put(language, map)
        }
    }

    fun entry(id: String): PhrasebookEntry? = entryById[id.trim()]

    fun entriesInCategory(category: PhrasebookCategory): List<PhrasebookEntry> =
        entries.filter { it.category == category }

    fun textFor(entryId: String, language: String): String? =
        entry(entryId)?.textFor(language)

    fun romanizationFor(entryId: String, language: String): String? =
        entry(entryId)?.romanizationFor(language)

    fun localizedPhrases(language: String): List<LocalizedPhrase> {
        val code = InterpreterLanguages.normalize(language)
        val base = InterpreterLanguages.baseLanguage(code)
        return entries.mapNotNull { entry ->
            val text = entry.translations[base] ?: return@mapNotNull null
            LocalizedPhrase(
                entryId = entry.id,
                category = entry.category,
                language = code,
                text = text,
                romanization = entry.romanizations[base],
            )
        }
    }

    /** Normalizes text for case/punctuation/diacritic-insensitive phrase lookup. */
    fun normalizeForLookup(raw: String): String {
        val lowered = raw.lowercase(Locale.ROOT)
        val folded = InterpreterLanguages.foldDiacritics(lowered)
        val cleaned = NON_WORD_REGEX.replace(folded, " ")
        return WHITESPACE_REGEX.replace(cleaned, " ").trim()
    }

    /** Exact phrasebook entry for [text] in [language], if any. */
    fun exactEntryFor(text: String, language: String): PhrasebookEntry? {
        val base = InterpreterLanguages.baseLanguage(language)
        val norm = normalizeForLookup(text)
        if (norm.isEmpty()) return null
        for (entry in entries) {
            val phrase = entry.translations[base] ?: continue
            if (normalizeForLookup(phrase) == norm) return entry
            val romanization = entry.romanizations[base]
            if (romanization != null && normalizeForLookup(romanization) == norm) return entry
        }
        return null
    }

    /** Finds an exact phrasebook romanization for translated text in ja/ko/zh. */
    fun romanizationForText(text: String, language: String): String? {
        val base = InterpreterLanguages.baseLanguage(language)
        if (!InterpreterLanguages.requiresRomanization(base)) return null
        val norm = normalizeForLookup(text)
        if (norm.isEmpty()) return null
        for (entry in entries) {
            val phrase = entry.translations[base] ?: continue
            if (normalizeForLookup(phrase) == norm) return entry.romanizations[base]
        }
        return null
    }

    /** Detects the language of an exact phrasebook phrase, preferring [preferredLanguages]. */
    fun detectLanguage(text: String, preferredLanguages: Collection<String> = emptyList()): String? {
        val norm = normalizeForLookup(text)
        if (norm.isEmpty()) return null
        val preferred = preferredLanguages.mapNotNull { InterpreterLanguages.normalizeOrNull(it) }
        if (preferred.isNotEmpty()) {
            val match = exactMatchOrdered(norm, preferred)
            if (match != null) return match
        }
        val remaining = InterpreterLanguages.supportedLanguages.filterNot { it in preferred }
        return exactMatchOrdered(norm, remaining)
    }

    private fun exactMatchOrdered(norm: String, languages: List<String>): String? {
        for (language in languages) {
            val base = InterpreterLanguages.baseLanguage(language)
            for (entry in entries) {
                val phrase = entry.translations[base] ?: continue
                if (normalizeForLookup(phrase) == norm) return language
                val romanization = entry.romanizations[base]
                if (romanization != null && normalizeForLookup(romanization) == norm) return language
            }
        }
        return null
    }

    /** Translates [text] from [sourceLanguage] to [targetLanguage] using the offline phrasebook. */
    fun translate(text: String, sourceLanguage: String, targetLanguage: String): String? =
        lookup(text, sourceLanguage, targetLanguage)?.translatedText

    /**
     * Looks up [text] in the offline phrasebook. Matches exact phrases, romanized
     * pronunciations, contained phrases and lightly misspelled phrases in order,
     * returning null when no confident match exists.
     */
    fun lookup(text: String, sourceLanguage: String, targetLanguage: String): PhrasebookMatch? {
        val source = InterpreterLanguages.normalize(sourceLanguage)
        val target = InterpreterLanguages.normalize(targetLanguage)
        val sourceBase = InterpreterLanguages.baseLanguage(source)
        val targetBase = InterpreterLanguages.baseLanguage(target)
        val norm = normalizeForLookup(text)
        if (norm.isEmpty()) return null

        // 1. Exact phrase or romanized pronunciation match.
        var romanizedMatch: PhrasebookMatch? = null
        for (entry in entries) {
            val sourcePhrase = entry.translations[sourceBase] ?: continue
            val targetPhrase = entry.translations[targetBase] ?: continue
            val sourceNorm = normalizeForLookup(sourcePhrase)
            val romanization = entry.romanizations[sourceBase]
            val romanizationNorm = romanization?.let { normalizeForLookup(it) }
            if (norm == sourceNorm) {
                return matchFor(
                    entry = entry,
                    source = source,
                    target = target,
                    sourceText = sourcePhrase,
                    targetPhrase = targetPhrase,
                    confidence = if (sourceBase == targetBase) 0.99f else 0.97f,
                    exact = true,
                    kind = "exact",
                )
            }
            if (romanizationNorm != null && norm == romanizationNorm) {
                romanizedMatch = matchFor(
                    entry = entry,
                    source = source,
                    target = target,
                    sourceText = sourcePhrase,
                    targetPhrase = targetPhrase,
                    confidence = 0.92f,
                    exact = true,
                    kind = "romanized",
                )
            }
        }
        if (romanizedMatch != null) return romanizedMatch

        // 2. Whole phrase contained inside a longer utterance.
        var bestContained: PhrasebookMatch? = null
        var bestContainedLength = 0
        for (entry in entries) {
            val sourcePhrase = entry.translations[sourceBase] ?: continue
            val targetPhrase = entry.translations[targetBase] ?: continue
            val sourceNorm = normalizeForLookup(sourcePhrase)
            if (sourceNorm.isEmpty()) continue
            val contained = norm.contains(sourceNorm) || (sourceNorm.contains(norm) && norm.length >= 4)
            if (!contained) continue
            val candidateLength = minOf(sourceNorm.length, norm.length)
            if (candidateLength > bestContainedLength) {
                bestContainedLength = candidateLength
                bestContained = matchFor(
                    entry = entry,
                    source = source,
                    target = target,
                    sourceText = sourcePhrase,
                    targetPhrase = targetPhrase,
                    confidence = 0.82f,
                    exact = false,
                    kind = "contained",
                )
            }
        }
        if (bestContained != null) return bestContained

        // 3. Fuzzy edit-distance / token-overlap match.
        var bestFuzzy: PhrasebookMatch? = null
        var bestScore = 0.0
        val tokens = norm.split(' ').filter { it.isNotEmpty() }
        for (entry in entries) {
            val sourcePhrase = entry.translations[sourceBase] ?: continue
            val targetPhrase = entry.translations[targetBase] ?: continue
            val sourceNorm = normalizeForLookup(sourcePhrase)
            if (sourceNorm.isEmpty()) continue
            val score = fuzzyScore(norm, tokens, sourceNorm)
            if (score < 0.72) continue
            if (score > bestScore) {
                bestScore = score
                bestFuzzy = matchFor(
                    entry = entry,
                    source = source,
                    target = target,
                    sourceText = sourcePhrase,
                    targetPhrase = targetPhrase,
                    confidence = (0.55f + (score.toFloat() * 0.2f)).coerceAtMost(0.78f),
                    exact = false,
                    kind = "fuzzy",
                )
            }
        }
        return bestFuzzy
    }

    private fun matchFor(
        entry: PhrasebookEntry,
        source: String,
        target: String,
        sourceText: String,
        targetPhrase: String,
        confidence: Float,
        exact: Boolean,
        kind: String,
    ): PhrasebookMatch {
        val targetBase = InterpreterLanguages.baseLanguage(target)
        val romanization = entry.romanizations[targetBase]
            ?: InterpreterRomanizer.romanize(targetPhrase, target)
        return PhrasebookMatch(
            entry = entry,
            sourceLanguage = source,
            targetLanguage = target,
            sourceText = sourceText,
            translatedText = targetPhrase,
            romanization = romanization,
            confidence = confidence,
            exact = exact,
            matchKind = kind,
        )
    }

    private fun fuzzyScore(norm: String, tokens: List<String>, candidateNorm: String): Double {
        val maxLen = maxOf(norm.length, candidateNorm.length)
        if (maxLen == 0) return 0.0
        val similarity = 1.0 - levenshtein(norm, candidateNorm).toDouble() / maxLen.toDouble()
        if (tokens.isEmpty()) return similarity
        val candidateTokens = candidateNorm.split(' ').filter { it.isNotEmpty() }
        val shared = tokens.toSet().intersect(candidateTokens.toSet()).size
        val union = tokens.toSet().union(candidateTokens.toSet()).size
        val jaccard = if (union == 0) 0.0 else shared.toDouble() / union.toDouble()
        return maxOf(similarity, jaccard)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

}

// ─────────────────────────── Romanization helper ─────────────────────────────

/**
 * Lightweight on-device romanization/phonetic hint generator for Japanese
 * kana, Korean Hangul and common Chinese characters. Phrasebook entries carry
 * hand-authored romanizations; this provides best-effort hints for arbitrary
 * plug-in translations.
 */
object InterpreterRomanizer {

    fun needsRomanization(language: String?): Boolean =
        InterpreterLanguages.requiresRomanization(language)

    fun romanize(text: String, language: String): String? {
        if (text.isBlank()) return null
        val base = InterpreterLanguages.baseLanguage(language)
        val result = when (base) {
            "ja" -> romanizeJapanese(text)
            "ko" -> romanizeKorean(text)
            "zh" -> romanizeChinese(text)
            else -> null
        }
        return result?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }
    }

    // ── Japanese kana ────────────────────────────────────────────────────────

    private val kanaTable: Map<String, String> = mapOf(
        // Hiragana
        "あ" to "a", "い" to "i", "う" to "u", "え" to "e", "お" to "o",
        "か" to "ka", "き" to "ki", "く" to "ku", "け" to "ke", "こ" to "ko",
        "さ" to "sa", "し" to "shi", "す" to "su", "せ" to "se", "そ" to "so",
        "た" to "ta", "ち" to "chi", "つ" to "tsu", "て" to "te", "と" to "to",
        "な" to "na", "に" to "ni", "ぬ" to "nu", "ね" to "ne", "の" to "no",
        "は" to "ha", "ひ" to "hi", "ふ" to "fu", "へ" to "he", "ほ" to "ho",
        "ま" to "ma", "み" to "mi", "む" to "mu", "め" to "me", "も" to "mo",
        "や" to "ya", "ゆ" to "yu", "よ" to "yo",
        "ら" to "ra", "り" to "ri", "る" to "ru", "れ" to "re", "ろ" to "ro",
        "わ" to "wa", "を" to "o", "ん" to "n",
        "が" to "ga", "ぎ" to "gi", "ぐ" to "gu", "げ" to "ge", "ご" to "go",
        "ざ" to "za", "じ" to "ji", "ず" to "zu", "ぜ" to "ze", "ぞ" to "zo",
        "だ" to "da", "ぢ" to "ji", "づ" to "zu", "で" to "de", "ど" to "do",
        "ば" to "ba", "び" to "bi", "ぶ" to "bu", "べ" to "be", "ぼ" to "bo",
        "ぱ" to "pa", "ぴ" to "pi", "ぷ" to "pu", "ぺ" to "pe", "ぽ" to "po",
        // Katakana
        "ア" to "a", "イ" to "i", "ウ" to "u", "エ" to "e", "オ" to "o",
        "カ" to "ka", "キ" to "ki", "ク" to "ku", "ケ" to "ke", "コ" to "ko",
        "サ" to "sa", "シ" to "shi", "ス" to "su", "セ" to "se", "ソ" to "so",
        "タ" to "ta", "チ" to "chi", "ツ" to "tsu", "テ" to "te", "ト" to "to",
        "ナ" to "na", "ニ" to "ni", "ヌ" to "nu", "ネ" to "ne", "ノ" to "no",
        "ハ" to "ha", "ヒ" to "hi", "フ" to "fu", "ヘ" to "he", "ホ" to "ho",
        "マ" to "ma", "ミ" to "mi", "ム" to "mu", "メ" to "me", "モ" to "mo",
        "ヤ" to "ya", "ユ" to "yu", "ヨ" to "yo",
        "ラ" to "ra", "リ" to "ri", "ル" to "ru", "レ" to "re", "ロ" to "ro",
        "ワ" to "wa", "ヲ" to "o", "ン" to "n",
        "ガ" to "ga", "ギ" to "gi", "グ" to "gu", "ゲ" to "ge", "ゴ" to "go",
        "ザ" to "za", "ジ" to "ji", "ズ" to "zu", "ゼ" to "ze", "ゾ" to "zo",
        "ダ" to "da", "ヂ" to "ji", "ヅ" to "zu", "デ" to "de", "ド" to "do",
        "バ" to "ba", "ビ" to "bi", "ブ" to "bu", "ベ" to "be", "ボ" to "bo",
        "パ" to "pa", "ピ" to "pi", "プ" to "pu", "ペ" to "pe", "ポ" to "po",
        "ヴ" to "vu",
    )

    private val kanaDigraphs: Map<String, String> = mapOf(
        "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
        "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho",
        "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho",
        "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
        "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
        "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
        "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
        "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
        "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo",
        "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
        "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo",
        "シャ" to "sha", "シュ" to "shu", "ショ" to "sho",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho",
        "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo",
        "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo",
        "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo",
        "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo",
    )

    private fun romanizeJapanese(text: String): String? {
        val special = when (text.trim()) {
            "こんにちは" -> "konnichiwa"
            "こんばんは" -> "konbanwa"
            else -> null
        }
        if (special != null) return special
        val out = StringBuilder()
        var i = 0
        var sawKana = false
        var sawUnknown = false
        while (i < text.length) {
            val ch = text[i]
            if (ch == 'っ' || ch == 'ッ') {
                val next = if (i + 1 < text.length) text[i + 1] else null
                val nextRomaji = next?.let { kanaDigraphs["$it"] ?: kanaTable[it.toString()] }
                if (nextRomaji != null && nextRomaji.isNotEmpty()) {
                    out.append(nextRomaji.first())
                    sawKana = true
                }
                i++
                continue
            }
            if (ch == 'ー' || ch == '・' || ch == ' ') {
                if (ch == ' ') out.append(' ')
                i++
                continue
            }
            if (i + 1 < text.length) {
                val pair = text.substring(i, i + 2)
                val digraph = kanaDigraphs[pair]
                if (digraph != null) {
                    out.append(digraph)
                    sawKana = true
                    i += 2
                    continue
                }
            }
            val single = kanaTable[ch.toString()]
            if (single != null) {
                out.append(single)
                sawKana = true
                i++
                continue
            }
            if (ch.isLetterOrDigit()) {
                val pinyin = HAN_PINYIN[ch]
                if (pinyin != null) {
                    out.append(pinyin)
                    sawKana = true
                    i++
                    continue
                }
                sawUnknown = true
            }
            i++
        }
        return if (sawKana && !sawUnknown) out.toString() else null
    }

    // ── Korean Hangul ────────────────────────────────────────────────────────

    private val hangulInitials = arrayOf(
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h",
    )
    private val hangulMedials = arrayOf(
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo",
        "u", "wo", "we", "wi", "yu", "eu", "ui", "i",
    )
    private val hangulFinals = arrayOf(
        "", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l", "l", "l", "l", "l", "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t",
    )

    private fun romanizeKorean(text: String): String? {
        val out = StringBuilder()
        var sawHangul = false
        var sawUnknown = false
        val chars = text.toList()
        for ((index, ch) in chars.withIndex()) {
            if (ch in '\uAC00'..'\uD7A3') {
                val code = ch.code - 0xAC00
                val initial = code / 588
                val medial = (code % 588) / 28
                val final = code % 28
                out.append(hangulInitials[initial])
                out.append(hangulMedials[medial])
                val nextInitial = chars.getOrNull(index + 1)?.let { next ->
                    if (next in '\uAC00'..'\uD7A3') {
                        (next.code - 0xAC00) / 588
                    } else {
                        null
                    }
                }
                var finalSound = hangulFinals[final]
                // Basic Korean nasal assimilation before ㄴ/ㅁ.
                if (nextInitial == 2 || nextInitial == 6) {
                    finalSound = when (final) {
                        17 -> "m" // ㅂ + ㄴ/ㅁ -> ㅁ
                        1, 2, 3, 24 -> "ng" // ㄱ + ㄴ/ㅁ -> ㅇ
                        7, 19, 20, 22, 23, 25, 27 -> "n" // ㄷ/ㅅ/ㅆ/ㅈ/ㅊ/ㅋ/ㅌ -> ㄴ
                        else -> finalSound
                    }
                }
                out.append(finalSound)
                sawHangul = true
            } else if (ch.isWhitespace()) {
                out.append(' ')
            } else if (ch.isLetterOrDigit()) {
                // Keep embedded Latin (e.g. AR) and digits as-is.
                if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9') {
                    out.append(ch)
                } else {
                    sawUnknown = true
                }
            }
        }
        return if (sawHangul && !sawUnknown) out.toString() else null
    }

    // ── Chinese Han → pinyin hint ────────────────────────────────────────────

    private val HAN_PINYIN: Map<Char, String> = buildMap {
        fun add(pinyin: String, vararg chars: Char) {
            for (ch in chars) put(ch, pinyin)
        }
        add("ni", '你', '您')
        add("hao", '好')
        add("xie", '谢')
        add("qing", '请')
        add("zai", '再', '在')
        add("jian", '见')
        add("da", '打')
        add("rao", '扰')
        add("yi", '一', '医', '意')
        add("xia", '下')
        add("hen", '很')
        add("gao", '高')
        add("xing", '兴')
        add("ren", '认', '人')
        add("shi", '识', '是', '食', '什', '室')
        add("huo", '火')
        add("che", '车')
        add("zhan", '站')
        add("na", '哪')
        add("li", '里')
        add("duo", '多')
        add("shao", '少')
        add("qian", '钱')
        add("xiang", '向')
        add("zuo", '左', '做')
        add("zhuan", '转')
        add("you", '右')
        add("zhi", '直')
        add("zou", '走')
        add("gei", '给')
        add("wo", '我')
        add("men", '们')
        add("zhang", '张')
        add("liang", '两')
        add("zhuo", '桌')
        add("cai", '菜')
        add("dan", '单')
        add("su", '素')
        add("zhe", '者', '这')
        add("shui", '水')
        add("jie", '结')
        add("zhang", '账')
        add("jiu", '救')
        add("ming", '命')
        add("xu", '需')
        add("yao", '要')
        add("sheng", '生')
        add("yuan", '院')
        add("jiao", '叫')
        add("jing", '警')
        add("cha", '察')
        add("dui", '对')
        add("hua", '花')
        add("guo", '过')
        add("min", '敏')
        add("mi", '密', '米')
        add("ma", '码', '吗')
        add("shen", '什', '身')
        add("me", '么')
        add("ke", '可')
        add("yi", '以')
        add("she", '设')
        add("bei", '备')
        add("chong", '充')
        add("dian", '电')
        add("de", '的')
        add("yan", '眼')
        add("jing", '镜')
        add("neng", '能')
        add("fan", '翻')
        add("yi", '译')
        add("ge", '个')
        add("shuo", '说')
        add("man", '慢')
        add("dian", '点')
        add("zhong", '中')
        add("wen", '文')
        add("ying", '英')
        add("yu", '语')
        add("ri", '日')
        add("ben", '本')
        add("han", '韩')
        add("guo", '国')
        add("fa", '法')
        add("de", '德')
        add("xi", '西')
        add("pu", '葡')
        add("tao", '萄')
        add("ya", '牙')
        add("ji", '机', '几', '街')
        add("chang", '场')
        add("fan", '饭')
        add("dian", '店')
        add("jiu", '酒')
        add("bin", '宾')
        add("guan", '馆')
        add("xi", '洗')
        add("shou", '手')
        add("jian", '间')
        add("ce", '厕')
        add("suo", '所')
        add("chu", '出')
        add("zu", '租')
        add("di", '地')
        add("tie", '铁')
        add("fei", '飞', '非')
        add("piao", '票')
        add("hu", '护')
        add("zhao", '照')
        add("lv", '旅')
        add("bang", '帮')
        add("zhu", '助')
        add("wei", '危')
        add("xian", '险')
        add("teng", '疼')
        add("tong", '痛')
        add("yao", '药')
        add("you", '有')
        add("mei", '没')
        add("bu", '不')
        add("tai", '太')
        add("xie", '写')
        add("ting", '听')
        add("dong", '懂')
        add("hui", '会')
        add("shuo", '说')
        add("hao", '号')
        add("wu", '五')
        add("liu", '六')
        add("qi", '七')
        add("ba", '八')
        add("jiu", '九')
        add("shi", '十')
        add("bai", '百')
        add("wan", '万')
    }

    private fun romanizeChinese(text: String): String? {
        val out = StringBuilder()
        var sawHan = false
        var sawUnknown = false
        for (ch in text) {
            if (ch in '\u4E00'..'\u9FFF') {
                val pinyin = HAN_PINYIN[ch]
                if (pinyin == null) {
                    sawUnknown = true
                } else {
                    if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                    out.append(pinyin)
                    sawHan = true
                }
            } else if (ch.isWhitespace()) {
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            } else if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9') {
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                out.append(ch)
            }
        }
        return if (sawHan && !sawUnknown) out.toString() else null
    }
}

// ─────────────────────── Auto language-direction detector ────────────────────

enum class ScriptKind {
    LATIN,
    HANGUL,
    HAN,
    KANA,
    MIXED,
    UNKNOWN,
}

data class DetectedLanguage(
    val language: String,
    val confidence: Float,
    val script: ScriptKind = ScriptKind.UNKNOWN,
)

/**
 * On-device language classifier using Unicode script ranges, diacritic signals
 * and function-word/lexicon scoring across all nine NeuTTS languages plus
 * `en-GB` spelling markers. Deterministic and network-free.
 */
object InterpreterLanguageDetector {

    private val languageOrder: List<String> = listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")

    private val wordSets: Map<String, Set<String>> = mapOf(
        "en" to words(
            "the", "this", "that", "these", "those", "is", "are", "were", "been", "have", "has", "had",
            "do", "does", "did", "would", "could", "should", "can", "you", "he", "she", "we", "they",
            "my", "your", "his", "our", "their", "what", "where", "when", "why", "how", "who", "which",
            "and", "but", "not", "yes", "with", "from", "without", "for", "about", "into", "hello", "hi",
            "hey", "goodbye", "bye", "thanks", "thank", "please", "sorry", "excuse", "welcome", "need",
            "want", "like", "know", "understand", "speak", "talk", "say", "tell", "ask", "help", "call",
            "find", "go", "get", "come", "take", "give", "make", "doctor", "hospital", "police", "water",
            "menu", "bill", "check", "table", "food", "train", "station", "left", "right", "straight",
            "slowly", "fast", "wifi", "password", "charge", "charger", "device", "glasses", "translate",
            "translation", "cost", "price", "good", "morning", "afternoon", "evening", "night", "nice",
            "meet", "very", "here", "there", "today", "tomorrow", "now", "a", "an", "of", "to", "in", "on",
            "at", "by", "or", "as", "if", "so", "up", "out", "all", "some", "many", "much", "more", "less",
            "this", "those", "am", "be", "being", "will", "may", "might", "must",
        ),
        "de" to words(
            "der", "die", "das", "den", "dem", "des", "und", "ist", "sind", "nicht", "kein", "keine", "ich",
            "du", "er", "sie", "wir", "ihr", "mein", "meine", "dein", "bitte", "danke", "hallo", "tschuss",
            "ja", "nein", "wo", "wie", "was", "wer", "wann", "warum", "welche", "ein", "eine", "einen",
            "einem", "einer", "mit", "fur", "auf", "von", "zu", "bin", "bist", "habe", "hast", "hat",
            "haben", "brauche", "brauchen", "konnen", "kann", "sprechen", "langsam", "ubersetzen",
            "krankenhaus", "arzt", "polizei", "wasser", "rechnung", "speisekarte", "bahnhof", "links",
            "rechts", "geradeaus", "kostet", "helfen", "hilfe", "guten", "morgen", "tag", "abend", "nacht",
            "freut", "mich", "entschuldigung", "gehen", "fahren", "woher", "wohin", "viel", "tisch", "zwei",
            "menu", "wifi", "passwort", "laden", "gerat", "brille", "ubersetzung", "verstehen", "spreche",
            "problem", "es", "in", "an", "am", "im", "als", "auch", "noch", "schon", "sehr", "hier", "dort",
            "heute", "morgen", "gestern", "gut", "schlecht", "bitte", "danke", "wollen", "will", "mussen",
            "konnen", "durfen", "sollen", "mogen", "essen", "trinken", "bezahlen", "karte", "zimmer",
            "hotel", "flughafen", "zug", "auto", "strasse", "links", "rechts", "essen", "restaurant",
        ),
        "es" to words(
            "el", "la", "los", "las", "un", "una", "unos", "unas", "es", "esta", "estan", "soy", "eres",
            "somos", "son", "tengo", "tiene", "necesito", "necesita", "puede", "puedo", "por", "favor",
            "para", "con", "sin", "hola", "gracias", "adios", "buenos", "buenas", "dias", "tardes", "noches",
            "si", "donde", "como", "que", "cuanto", "cuanta", "cuesta", "agua", "menu", "cuenta", "mesa",
            "dos", "estacion", "tren", "izquierda", "derecha", "recto", "hospital", "medico", "medica",
            "policia", "ayuda", "socorro", "alergico", "alergica", "cacahuetes", "hablar", "despacio",
            "traducir", "contrasena", "cargar", "dispositivo", "gafas", "mucho", "gusto", "disculpe",
            "quiero", "bien", "mal", "aqui", "alli", "hoy", "manana", "noche", "comida", "restaurante",
            "factura", "precio", "viene", "va", "al", "del", "mi", "tu", "su", "nuestro", "pero", "porque",
            "cuando", "quien", "cual", "poco", "mas", "muy", "de", "en", "y", "o", "no", "se", "lo", "le",
            "les", "nos", "te", "me", "yo", "el", "ella", "nosotros", "ustedes", "tambien", "solo", "todo",
            "toda", "hotel", "avion", "tren", "coche", "calle", "playa", "ciudad", "pueblo", "tienda",
        ),
        "fr" to words(
            "le", "la", "les", "un", "une", "des", "du", "de", "et", "est", "sont", "suis", "es", "vous",
            "nous", "ils", "elles", "je", "tu", "il", "elle", "on", "mon", "ma", "mes", "votre", "vos",
            "notre", "avec", "pour", "sans", "dans", "sur", "sous", "bonjour", "bonsoir", "merci", "revoir",
            "salut", "oui", "non", "ou", "comment", "combien", "quoi", "que", "qui", "quand", "pourquoi",
            "plait", "eau", "menu", "addition", "table", "deux", "gare", "train", "gauche", "droite", "tout",
            "droit", "hopital", "medecin", "police", "aide", "secours", "allergique", "arachides", "parler",
            "lentement", "traduire", "mot", "passe", "charger", "appareil", "lunettes", "enchante",
            "excusez", "pouvez", "besoin", "veux", "voudrais", "sais", "comprends", "parlez", "parle",
            "cherche", "trouver", "bien", "tres", "ici", "aujourd", "hui", "demain", "soir", "matin",
            "repas", "restaurant", "prix", "coute", "carte", "plat", "vegetarien", "vegetarienne", "allergie",
            "docteur", "urgence", "travail", "voyage", "hotel", "aeroport", "avion", "billet", "passeport",
            "bagage", "rue", "route", "pont", "musee", "eglise", "banque", "magasin", "boulangerie",
            "fromage", "pain", "vin", "cafe", "lait", "sucre", "sel", "poivre", "s", "c", "j", "l", "d",
            "n", "y", "en", "au", "aux", "ce", "cet", "cette", "ces", "son", "sa", "ses", "leur", "leurs",
            "tres", "aussi", "encore", "deja", "toujours", "jamais", "beaucoup", "peu", "trop", "assez",
        ),
        "it" to words(
            "il", "lo", "gli", "le", "la", "un", "una", "uno", "e", "sono", "sei", "siamo", "siete", "ho",
            "hai", "ha", "abbiamo", "bisogno", "vorrei", "voglio", "posso", "puo", "dove", "come", "quanto",
            "quanta", "cosa", "che", "chi", "quando", "perche", "acqua", "menu", "conto", "tavolo", "due",
            "stazione", "treno", "sinistra", "destra", "dritto", "ospedale", "medico", "polizia", "aiuto",
            "allergico", "allergica", "arachidi", "parlare", "lentamente", "tradurre", "password", "caricare",
            "dispositivo", "occhiali", "piacere", "scusi", "favore", "buongiorno", "buonasera", "ciao",
            "grazie", "arrivederci", "si", "no", "con", "per", "senza", "nel", "nella", "mio", "mia", "tuo",
            "tua", "questo", "questa", "quello", "quella", "molto", "poco", "bene", "male", "qui", "li",
            "oggi", "domani", "sera", "mattina", "notte", "pranzo", "cena", "ristorante", "prezzo", "costa",
            "camera", "vegetariano", "vegetariana", "allergia", "dottore", "urgenza", "lavoro", "viaggio",
            "albergo", "hotel", "aeroporto", "aereo", "biglietto", "passaporto", "bagaglio", "strada",
            "via", "ponte", "museo", "chiesa", "banca", "negozio", "pane", "formaggio", "vino", "caffe",
            "latte", "zucchero", "sale", "pepe", "dov", "dei", "delle", "degli", "del", "della", "dello",
            "al", "alla", "allo", "ai", "alle", "dagli", "dai", "dal", "dalla", "in", "su", "tra", "fra",
            "non", "ma", "anche", "ancora", "gia", "sempre", "mai", "molto", "troppo", "abbastanza",
        ),
        "pt" to words(
            "o", "a", "os", "as", "um", "uma", "uns", "umas", "e", "sao", "sou", "voce", "eu", "ele", "ela",
            "nos", "meu", "minha", "seu", "sua", "com", "para", "sem", "na", "no", "nas", "nos", "obrigado",
            "obrigada", "ola", "tchau", "adeus", "sim", "nao", "onde", "como", "quanto", "quanta", "custa",
            "agua", "menu", "cardapio", "conta", "mesa", "dois", "estacao", "trem", "esquerda", "direita",
            "frente", "hospital", "medico", "medica", "policia", "socorro", "ajuda", "alergico", "alergica",
            "amendoim", "falar", "devagar", "traduzir", "senha", "carregar", "dispositivo", "oculos",
            "prazer", "desculpe", "pode", "favor", "bom", "boa", "dia", "tarde", "noite", "preciso", "precisa",
            "quero", "gostaria", "saber", "entender", "fale", "fala", "procuro", "encontrar", "fica", "esta",
            "estao", "muito", "pouco", "bem", "mal", "aqui", "ali", "hoje", "amanha", "manha", "almoco",
            "janta", "restaurante", "preco", "quarto", "vegetariano", "vegetariana", "alergia", "doutor",
            "emergencia", "trabalho", "viagem", "hotel", "aeroporto", "aviao", "bilhete", "passaporte",
            "bagagem", "rua", "estrada", "ponte", "museu", "igreja", "banco", "loja", "pao", "queijo", "vinho",
            "cafe", "leite", "acucar", "sal", "pimenta", "que", "de", "em", "do", "da", "dos", "das", "ao",
            "pelo", "pela", "porque", "quando", "quem", "qual", "mas", "tambem", "ja", "ainda", "so", "todo",
            "toda", "tudo", "nao", "sim", "voce", "voces", "eles", "elas", "meu", "minha", "este", "esta",
            "isso", "isto", "aqui", "ali", "la", "muito", "pouco", "bem", "mal",
        ),
        "ja" to words(
            "konnichiwa", "arigatou", "arigato", "onegaishimasu", "sayounara", "sumimasen",
            "hajimemashite", "doko", "desu", "ka", "ikura", "eki", "hidari", "migi", "massugu",
            "tasukete", "isha", "hitsuyou", "byouin", "keisatsu", "yonde", "kudasai", "watashi",
            "bejitarian", "omizu", "okaikei", "futari", "teeburu", "menyuu", "wai", "fai", "pasuwaado",
            "nan", "debaisu", "juuden", "basho", "kore", "hon", "yaku", "yukkuri", "hanashite", "hai",
            "iie", "wakarimasen", "ohayou", "konbanwa", "oyasumi", "itadakimasu", "gochisousama",
            "gurasu", "arerugii", "piinattsu", "moraimasu", "moraemasu", "shite", "dekiru", "hitsuyou",
        ),
        "ko" to words(
            "annyeonghaseyo", "annyeong", "gamsahamnida", "kamsahamnida", "butakhamnida",
            "sillyehamnida", "mannaseo", "bangapseumnida", "gichayeok", "eodie", "isseumnikka",
            "eolmaimnikka", "oenjjogeuro", "oreunjjogeuro", "jikjinhaseyo", "menyupan", "chaesikjuuija",
            "juseyo", "gyesanseo", "dowajuseyo", "uisaga", "piryohamnida", "byeongwoni", "gyeongchareul",
            "bulleo", "ttangkong", "allereugiga", "itseumnida", "waipai", "bimilbeonhoga", "mueosimnikka",
            "gigireul", "chungjeonhal", "inneungosi", "igeoseun", "angyeongimnida", "igeoseul",
            "beonyeokhae", "jusigetseumnikka", "cheoncheonhi", "malsseumhae", "haseyo", "jeoneun", "ne",
            "ye", "hangugeo", "eodiseoyo", "eolmayeyo", "joesonghamnida", "eopsseoyo", "algyeyo",
        ),
        "zh" to words(
            "nihao", "nihaoma", "xiexie", "zaijian", "duoshao", "huochezhan", "bangzhu", "jiuyuan",
            "woyao", "yisheng", "yiyuan", "jingcha", "huasheng", "guomin", "mima", "fanyi", "yanjing",
            "qingwen", "zaijian", "qing", "xiexie", "duibuqi", "meiguanxi", "shifou", "zenme", "shenme",
            "nali", "zheli", "duoshao", "qian", "renminbi", "meiyuan", "jiudian", "fandian", "jichang",
            "huoche", "ditie", "chuzuche", "gongjiao", "feiji", "piao", "huzhao", "lvxing", "bangzhu",
        ),
    )

    private val britishMarkers: Set<String> = words(
        "colour", "colours", "favour", "favourite", "honour", "honours", "centre", "centres", "metre",
        "metres", "litre", "litres", "theatre", "theatres", "organise", "organised", "realise", "realised",
        "recognise", "recognised", "apologise", "travelling", "travelled", "cancelled", "programme",
        "programmes", "licence", "defence", "offence", "whilst", "lift", "lifts", "tube", "queue", "holiday",
        "holidays", "football", "chips", "biscuit", "biscuits", "bloody", "mate", "cheers", "brilliant",
        "rubbish", "flat", "torch", "mobile", "mobiles", "boot", "lorry", "petrol", "autumn", "fortnight",
        "cheque", "grey", "tyre", "tyres", "kerb", "jewellery", "storey", "diarrhoea", "aluminium",
        "maths", "nappy", "pram", "postcode", "underground", "pavement", "chemist", "crisps", "sweets",
        "trainers", "jumper", "waistcoat", "banger", "bonnet", "windscreen", "caravan", "cottage",
    )

    private val americanMarkers: Set<String> = words(
        "color", "colors", "favor", "favorite", "honor", "center", "centers", "meter", "meters", "liter",
        "theater", "theaters", "organize", "organized", "realize", "realized", "recognize", "recognized",
        "apologize", "traveling", "traveled", "canceled", "program", "programs", "license", "defense",
        "offense", "elevator", "apartment", "truck", "trucks", "gas", "vacation", "vacations", "cookie",
        "cookies", "fries", "soccer", "sidewalk", "subway", "flashlight", "cellphone", "stroller",
        "eraser", "diaper", "mailman", "movie", "movies", "candy", "eggplant", "zucchini", "cilantro",
        "garbage", "trash", "freeway", "highway", "parking", "restroom", "bathroom", "fall", "sneakers",
        "sweater", "vest", "hood", "trunk", "windshield", "trailer", "yard", "closet", "vacuum",
    )

    private val TOKEN_REGEX = Regex("[\\p{L}]+")
    private val KANA_REGEX = Regex("[\\u3041-\\u3096\\u309D-\\u309F\\u30A1-\\u30FA\\u30FD-\\u30FF]")
    private val HANGUL_REGEX = Regex("[\\uAC00-\\uD7A3\\u1100-\\u11FF\\u3130-\\u318F]")
    private val HAN_REGEX = Regex("[\\u4E00-\\u9FFF\\u3400-\\u4DBF\\uF900-\\uFAFF]")

    private fun words(vararg values: String): Set<String> =
        values.mapTo(HashSet()) { InterpreterLanguages.foldDiacritics(it.lowercase(Locale.ROOT)) }

    fun detectScript(text: String): ScriptKind {
        var latin = 0
        var hangul = 0
        var han = 0
        var kana = 0
        for (ch in text) {
            when {
                ch in '\uAC00'..'\uD7A3' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F' -> hangul++
                ch in '\u3041'..'\u3096' || ch in '\u309D'..'\u309F' ||
                    ch in '\u30A1'..'\u30FA' || ch in '\u30FD'..'\u30FF' -> kana++
                ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch in '\uF900'..'\uFAFF' -> han++
                ch.isLetter() -> latin++
            }
        }
        val scripts = listOf(latin, hangul, han, kana).count { it > 0 }
        if (scripts == 0) return ScriptKind.UNKNOWN
        if (scripts > 1) return ScriptKind.MIXED
        return when {
            hangul > 0 -> ScriptKind.HANGUL
            kana > 0 -> ScriptKind.KANA
            han > 0 -> ScriptKind.HAN
            latin > 0 -> ScriptKind.LATIN
            else -> ScriptKind.UNKNOWN
        }
    }

    fun detect(text: String): DetectedLanguage {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return DetectedLanguage(InterpreterLanguages.ENGLISH_US, 0f, ScriptKind.UNKNOWN)
        }

        val hangulCount = countMatches(trimmed, HANGUL_REGEX)
        val kanaCount = countMatches(trimmed, KANA_REGEX)
        val hanCount = countMatches(trimmed, HAN_REGEX)
        val latinCount = trimmed.count { it.isLetter() } - hangulCount - kanaCount - hanCount

        if (hangulCount > 0 && hangulCount >= maxOf(latinCount, hanCount, kanaCount)) {
            return DetectedLanguage("ko", 0.99f, ScriptKind.HANGUL)
        }
        if (kanaCount > 0) {
            return DetectedLanguage("ja", 0.99f, if (hanCount > 0 || latinCount > 0) ScriptKind.MIXED else ScriptKind.KANA)
        }
        if (hanCount > 0 && hanCount >= latinCount) {
            return DetectedLanguage("zh", 0.97f, ScriptKind.HAN)
        }
        if (latinCount <= 0) {
            return DetectedLanguage(InterpreterLanguages.ENGLISH_US, 0.15f, ScriptKind.UNKNOWN)
        }

        val scores = scoreLatin(trimmed)
        val sorted = scores.entries.sortedWith(
            compareByDescending<Map.Entry<String, Double>> { it.value }
                .thenBy { languageOrder.indexOf(it.key).let { index -> if (index < 0) 99 else index } },
        )
        val best = sorted.first()
        if (best.value <= 0.0) {
            return DetectedLanguage(InterpreterLanguages.ENGLISH_US, 0.15f, ScriptKind.LATIN)
        }
        val second = sorted.getOrNull(1)?.value ?: 0.0
        val gap = (best.value - second).coerceAtLeast(0.0)
        val ratio = best.value / (best.value + 1.5)
        val margin = (gap / (best.value + 0.0001)).coerceIn(0.0, 1.0)
        val confidence = (0.35 + 0.45 * ratio + 0.2 * margin).coerceIn(0.2, 0.98).toFloat()
        return DetectedLanguage(best.key, confidence, ScriptKind.LATIN)
    }

    /** Exposes the deterministic Latin-script scoring table for diagnostics/tests. */
    fun scoreLatin(text: String): Map<String, Double> {
        val folded = InterpreterLanguages.foldDiacritics(text.lowercase(Locale.ROOT))
        val tokens = TOKEN_REGEX.findAll(folded).map { it.value }.toList()
        val scores = LinkedHashMap<String, Double>()
        for (language in languageOrder) {
            var score = 0.0
            val lexicon = wordSets[language].orEmpty()
            for (token in tokens) {
                if (token in lexicon) score += 1.0
            }
            scores[language] = score
        }

        // Diacritic and script-orthography signals on the original text.
        val lower = text.lowercase(Locale.ROOT)
        addSignal(scores, "de", countAny(lower, "äöü") * 1.4)
        if ('ß' in lower) addSignal(scores, "de", 4.0)
        if ('ñ' in lower) addSignal(scores, "es", 5.0)
        if ('¿' in lower || '¡' in lower) addSignal(scores, "es", 4.0)
        if ('ã' in lower || 'õ' in lower) addSignal(scores, "pt", 5.0)
        if ('ç' in lower) {
            addSignal(scores, "fr", 2.0)
            addSignal(scores, "pt", 1.0)
        }
        if ('œ' in lower) addSignal(scores, "fr", 5.0)
        val frenchAccents = lower.count { it in "èêëâîôû" }
        if (frenchAccents > 0) addSignal(scores, "fr", minOf(frenchAccents, 3) * 1.5)
        if ('ù' in lower) {
            addSignal(scores, "fr", 1.0)
            addSignal(scores, "it", 1.0)
        }
        if ('à' in lower) {
            addSignal(scores, "fr", 1.0)
            addSignal(scores, "it", 1.0)
            addSignal(scores, "pt", 0.4)
        }
        if ('ì' in lower || 'ò' in lower) addSignal(scores, "it", 2.2)
        if ('é' in lower) {
            addSignal(scores, "es", 0.6)
            addSignal(scores, "fr", 0.6)
            addSignal(scores, "it", 0.4)
            addSignal(scores, "pt", 0.4)
        }
        if (lower.any { it in "áíóú" }) {
            addSignal(scores, "es", 0.8)
            addSignal(scores, "pt", 0.3)
        }
        if (lower.contains("ção")) addSignal(scores, "pt", 2.5)
        if (lower.contains("ñ")) addSignal(scores, "es", 1.0)
        if (lower.contains("gli") || lower.contains("zione")) addSignal(scores, "it", 1.2)
        if (lower.contains("sch") || lower.contains("ich") || lower.contains("lich")) addSignal(scores, "de", 0.8)
        if (lower.contains("qu'") || lower.contains("c'est") || lower.contains("j'ai")) addSignal(scores, "fr", 1.5)

        // Token suffix patterns for additional Latin-script discrimination.
        for (token in tokens) {
            when {
                token.endsWith("eau") || token.endsWith("eaux") || token.endsWith("aux") ||
                    token.endsWith("oux") || token.endsWith("eux") -> addSignal(scores, "fr", 0.7)
                token.endsWith("zione") || token.endsWith("zioni") -> addSignal(scores, "it", 1.0)
                token.endsWith("ung") || token.endsWith("keit") || token.endsWith("chen") ||
                    token.endsWith("schaft") -> addSignal(scores, "de", 0.8)
                token.endsWith("cion") || token.endsWith("ciones") -> addSignal(scores, "es", 1.0)
                token.endsWith("cao") || token.endsWith("coes") -> addSignal(scores, "pt", 0.8)
                token.endsWith("ing") && token.length > 5 -> addSignal(scores, "en", 0.5)
            }
        }

        // British vs American English markers.
        val gbMatches = tokens.count { it in britishMarkers }
        val usMatches = tokens.count { it in americanMarkers }
        if (usMatches > 0) addSignal(scores, "en", usMatches * 1.2)
        if (gbMatches > 0) {
            val enScore = scores["en"] ?: 0.0
            scores["en-GB"] = enScore + gbMatches * 1.8 + 0.6
        }
        return scores
    }

    private fun countAny(text: String, chars: String): Int =
        text.count { it in chars }

    private fun addSignal(scores: MutableMap<String, Double>, language: String, delta: Double) {
        if (delta <= 0.0) return
        scores[language] = (scores[language] ?: 0.0) + delta
    }

    private fun countMatches(text: String, regex: Regex): Int =
        regex.findAll(text).sumOf { it.value.length }
}

// ──────────────────────────────── Engine ─────────────────────────────────────

/**
 * Real-time face-to-face 9-language (plus `en-GB`) conversation interpreter.
 *
 * Pipeline:
 *  1. Auto-detect the spoken language (script + diacritics + function words +
 *     phrasebook hint) or accept an explicit [SpeakerRole].
 *  2. Route the turn between the wearer and interlocutor (`A -> B` or `B -> A`).
 *  3. Translate via the offline phrasebook first for instant airplane-mode core
 *     phrases, falling back to the plug-in [InterpreterTranslator].
 *  4. Publish a dual-pane [InterpreterHudCard] with romanization for ja/ko/zh,
 *     speaker badge, direction arrow, confidence, NeuTTS voice and display TTL.
 *  5. Route the translated text to NeuTTS Mini 1 using the target language's
 *     default stock voice when auto-speak is enabled.
 *  6. Append the turn to transcript history with Markdown/JSON export.
 */
class BilingualInterpreterEngine(
    config: InterpreterConfig = InterpreterConfig(),
    translator: InterpreterTranslator? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val voiceIdResolver: (String) -> String = { InterpreterLanguages.defaultVoiceFor(it) },
    private val onHudCard: ((InterpreterHudCard) -> Unit)? = null,
    private val onVoiceRequest: ((NeuTtsSynthesisRequest) -> Unit)? = null,
    private val onTurn: ((InterpreterTurn) -> Unit)? = null,
) {
    constructor(
        wearerLanguage: String,
        interlocutorLanguage: String,
        translator: InterpreterTranslator? = null,
    ) : this(
        config = InterpreterConfig(
            wearerLanguage = wearerLanguage,
            interlocutorLanguage = interlocutorLanguage,
        ),
        translator = translator,
    )

    var translator: InterpreterTranslator? = translator

    private val config: InterpreterConfig = config.copy(
        wearerLanguage = InterpreterLanguages.normalize(config.wearerLanguage),
        interlocutorLanguage = InterpreterLanguages.normalize(config.interlocutorLanguage),
        cardTtlMs = config.cardTtlMs.coerceAtLeast(0L),
        maxActiveCards = config.maxActiveCards.coerceAtLeast(1),
        maxTranscriptEntries = config.maxTranscriptEntries.coerceAtLeast(1),
        speechRate = config.speechRate.coerceIn(0.5f, 2.0f),
    )

    private val lock = Any()
    private var cardCounter: Long = 0L
    private var turnCounter: Long = 0L

    @Volatile
    var lastSynthesisRequest: NeuTtsSynthesisRequest? = null
        private set

    private val _state = MutableStateFlow(
        InterpreterState(
            status = InterpreterStatus.IDLE,
            wearerLanguage = this.config.wearerLanguage,
            interlocutorLanguage = this.config.interlocutorLanguage,
            autoSpeak = this.config.autoSpeak,
            isPaused = false,
        ),
    )

    /** Observable interpreter state. */
    val state: StateFlow<InterpreterState> = _state.asStateFlow()

    /** Alias for [state]. */
    val interpreterState: StateFlow<InterpreterState> get() = state

    // ── Session configuration ────────────────────────────────────────────────

    @Synchronized
    fun setLanguages(wearerLanguage: String, interlocutorLanguage: String): InterpreterState {
        val wearer = InterpreterLanguages.normalize(wearerLanguage)
        val interlocutor = InterpreterLanguages.normalize(interlocutorLanguage)
        _state.value = _state.value.copy(
            wearerLanguage = wearer,
            interlocutorLanguage = interlocutor,
        )
        return _state.value
    }

    fun setWearerLanguage(language: String): InterpreterState =
        setLanguages(language, _state.value.interlocutorLanguage)

    fun setInterlocutorLanguage(language: String): InterpreterState =
        setLanguages(_state.value.wearerLanguage, language)

    @Synchronized
    fun swapLanguages(): InterpreterState {
        val current = _state.value
        _state.value = current.copy(
            wearerLanguage = current.interlocutorLanguage,
            interlocutorLanguage = current.wearerLanguage,
        )
        return _state.value
    }

    fun swapSpeakerLanguages(): InterpreterState = swapLanguages()

    @Synchronized
    fun setAutoSpeak(enabled: Boolean): InterpreterState {
        _state.value = _state.value.copy(autoSpeak = enabled)
        return _state.value
    }

    fun setAutoSpeakEnabled(enabled: Boolean): InterpreterState = setAutoSpeak(enabled)

    @Synchronized
    fun toggleAutoSpeak(): Boolean {
        val enabled = !_state.value.autoSpeak
        _state.value = _state.value.copy(autoSpeak = enabled)
        return enabled
    }

    @Synchronized
    fun pause(): InterpreterState {
        val current = _state.value
        _state.value = current.copy(
            isPaused = true,
            status = InterpreterStatus.PAUSED,
            activeCards = emptyList(),
        )
        return _state.value
    }

    @Synchronized
    fun resume(): InterpreterState {
        val current = _state.value
        _state.value = current.copy(
            isPaused = false,
            status = InterpreterStatus.LISTENING,
            lastError = null,
        )
        return _state.value
    }

    @Synchronized
    fun setPaused(paused: Boolean): InterpreterState =
        if (paused) pause() else resume()

    fun setPrivacyPause(paused: Boolean): InterpreterState = setPaused(paused)

    @Synchronized
    fun togglePaused(): Boolean {
        val next = !_state.value.isPaused
        setPaused(next)
        return next
    }

    @JvmName("setInterpreterTranslator")
    fun setTranslator(translator: InterpreterTranslator?) {
        this.translator = translator
    }

    // ── Turn routing & translation ───────────────────────────────────────────

    fun interpret(
        text: String,
        speaker: SpeakerRole? = null,
        timestampMs: Long = clock(),
        sourceLanguageHint: String? = null,
    ): InterpreterTurn? = handleUtterance(text, speaker, timestampMs, sourceLanguageHint)

    fun submitUtterance(
        text: String,
        speaker: SpeakerRole? = null,
        timestampMs: Long = clock(),
        sourceLanguageHint: String? = null,
    ): InterpreterTurn? = handleUtterance(text, speaker, timestampMs, sourceLanguageHint)

    fun onUtterance(
        text: String,
        speaker: SpeakerRole? = null,
        timestampMs: Long = clock(),
        sourceLanguageHint: String? = null,
    ): InterpreterTurn? = handleUtterance(text, speaker, timestampMs, sourceLanguageHint)

    fun processUtterance(
        text: String,
        speaker: SpeakerRole? = null,
        timestampMs: Long = clock(),
        sourceLanguageHint: String? = null,
    ): InterpreterTurn? = handleUtterance(text, speaker, timestampMs, sourceLanguageHint)

    fun handleWearerUtterance(
        text: String,
        timestampMs: Long = clock(),
    ): InterpreterTurn? = handleUtterance(
        text = text,
        speaker = SpeakerRole.WEARER,
        timestampMs = timestampMs,
    )

    fun handleInterlocutorUtterance(
        text: String,
        timestampMs: Long = clock(),
    ): InterpreterTurn? = handleUtterance(
        text = text,
        speaker = SpeakerRole.INTERLOCUTOR,
        timestampMs = timestampMs,
    )

    /**
     * Processes one spoken utterance from either side of the conversation.
     * Returns `null` for blank input or while privacy pause is active.
     */
    fun handleUtterance(
        text: String,
        speaker: SpeakerRole? = null,
        timestampMs: Long = clock(),
        sourceLanguageHint: String? = null,
    ): InterpreterTurn? {
        val clean = WHITESPACE_REGEX.replace(text.trim(), " ")
        if (clean.isEmpty()) return null

        synchronized(lock) {
            expireCardsLocked(timestampMs)
            val current = _state.value
            if (current.isPaused) return null

            val wearer = current.wearerLanguage
            val interlocutor = current.interlocutorLanguage

            val detection = InterpreterLanguageDetector.detect(clean)
            val phrasebookLanguage = if (config.phrasebookEnabled) {
                InterpreterPhrasebook.detectLanguage(clean, preferredLanguages = listOf(wearer, interlocutor))
            } else {
                null
            }

            val reliableDetected = detection.language.takeIf { detection.confidence >= 0.35f }
            val pairDetected = reliableDetected?.let { matchPairLanguage(it, wearer, interlocutor) }
            val pairPhrasebook = phrasebookLanguage?.let { matchPairLanguage(it, wearer, interlocutor) }
            val fallbackSpeaker = current.lastTurn?.speaker?.other ?: SpeakerRole.WEARER

            val sourceLanguage = when {
                sourceLanguageHint != null -> InterpreterLanguages.normalize(sourceLanguageHint)
                pairPhrasebook != null -> pairPhrasebook
                pairDetected != null -> pairDetected
                speaker != null -> languageForSpeaker(speaker, wearer, interlocutor)
                reliableDetected != null -> InterpreterLanguages.normalize(reliableDetected)
                else -> languageForSpeaker(fallbackSpeaker, wearer, interlocutor)
            }

            val resolvedSpeaker = when {
                speaker != null -> speaker
                sourceLanguage == wearer -> SpeakerRole.WEARER
                sourceLanguage == interlocutor -> SpeakerRole.INTERLOCUTOR
                else -> fallbackSpeaker
            }

            val targetLanguage = when {
                sourceLanguage == wearer -> interlocutor
                sourceLanguage == interlocutor -> wearer
                resolvedSpeaker == SpeakerRole.WEARER -> interlocutor
                else -> wearer
            }

            val direction = InterpreterLanguages.directionArrow(sourceLanguage, targetLanguage)
            val voiceId = resolveVoiceId(targetLanguage)
            val sourceRomanization = if (InterpreterLanguages.requiresRomanization(sourceLanguage)) {
                InterpreterPhrasebook.exactEntryFor(clean, sourceLanguage)?.romanizationFor(sourceLanguage)
                    ?: InterpreterRomanizer.romanize(clean, sourceLanguage)
            } else {
                null
            }

            val offlineMatch = if (config.phrasebookEnabled) {
                InterpreterPhrasebook.lookup(clean, sourceLanguage, targetLanguage)
            } else {
                null
            }

            var pluginError: String? = null
            var resolved: ResolvedTranslation? = null

            if (config.preferOfflinePhrasebook) {
                if (offlineMatch != null) resolved = offlineMatch.toResolved()
                if (resolved == null && !config.offlineOnly) {
                    val pluginResult = tryPlugin(clean, sourceLanguage, targetLanguage)
                    pluginError = pluginResult.second
                    resolved = pluginResult.first
                }
            } else {
                if (!config.offlineOnly) {
                    val pluginResult = tryPlugin(clean, sourceLanguage, targetLanguage)
                    pluginError = pluginResult.second
                    resolved = pluginResult.first
                }
                if (resolved == null && offlineMatch != null) resolved = offlineMatch.toResolved()
            }

            val turnTimestamp = timestampMs
            val sequence = synchronized(lock) { turnCounter }.toInt()
            val turnId = "turn-${turnCounter + 1}"
            val cardId = "card-${cardCounter + 1}"

            if (resolved == null) {
                val error = when {
                    pluginError != null -> "Translation failed: $pluginError"
                    else -> "No translation available for '$clean' ($sourceLanguage -> $targetLanguage)"
                }
                val failedTurn = InterpreterTurn(
                    id = turnId,
                    sequence = sequence,
                    timestampMs = turnTimestamp,
                    speaker = resolvedSpeaker,
                    speakerBadge = resolvedSpeaker.badge,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    directionArrow = direction,
                    sourceText = clean,
                    translatedText = "",
                    romanization = null,
                    sourceRomanization = sourceRomanization,
                    confidence = 0f,
                    voiceId = voiceId,
                    provider = "none",
                    translationSource = TranslationSource.NONE,
                    offline = config.offlineOnly,
                    spoken = false,
                    success = false,
                    error = error,
                )
                turnCounter += 1
                val updatedTranscript = appendTurn(current.transcript, failedTurn)
                _state.value = current.copy(
                    status = InterpreterStatus.ERROR,
                    transcript = updatedTranscript,
                    lastTurn = failedTurn,
                    lastError = error,
                )
                invokeTurnSink(failedTurn)
                return failedTurn
            }

            turnCounter += 1
            cardCounter += 1

            val translatedText = resolved.text.trim()
            val romanization = if (InterpreterLanguages.requiresRomanization(targetLanguage)) {
                resolved.romanization?.trim()?.takeIf { it.isNotEmpty() }
                    ?: InterpreterPhrasebook.romanizationForText(translatedText, targetLanguage)
                    ?: InterpreterRomanizer.romanize(translatedText, targetLanguage)
            } else {
                resolved.romanization?.trim()?.takeIf { it.isNotEmpty() }
            }

            val createdAt = turnTimestamp
            val ttl = config.cardTtlMs
            val card = InterpreterHudCard(
                id = cardId,
                sourceText = clean,
                translatedText = translatedText,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                speaker = resolvedSpeaker,
                speakerBadge = resolvedSpeaker.badge,
                directionArrow = direction,
                romanization = romanization,
                sourceRomanization = sourceRomanization,
                confidence = resolved.confidence.coerceIn(0f, 1f),
                voiceId = voiceId,
                createdAtMs = createdAt,
                displayTtlMs = ttl,
                isOffline = resolved.offline,
                provider = resolved.provider,
            )

            val shouldSpeak = current.autoSpeak && !current.isPaused
            val turn = InterpreterTurn(
                id = turnId,
                sequence = sequence,
                timestampMs = turnTimestamp,
                speaker = resolvedSpeaker,
                speakerBadge = resolvedSpeaker.badge,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                directionArrow = direction,
                sourceText = clean,
                translatedText = translatedText,
                romanization = romanization,
                sourceRomanization = sourceRomanization,
                confidence = resolved.confidence.coerceIn(0f, 1f),
                voiceId = voiceId,
                provider = resolved.provider,
                translationSource = resolved.source,
                offline = resolved.offline,
                spoken = shouldSpeak,
                success = true,
                error = null,
            )

            val activeCards = (current.visibleCardsAt(timestampMs) + card)
                .takeLast(config.maxActiveCards)
            val updatedTranscript = appendTurn(current.transcript, turn)

            var synthesisRequest: NeuTtsSynthesisRequest? = null
            if (shouldSpeak) {
                synthesisRequest = NeuTtsSynthesisRequest(
                    text = translatedText,
                    language = targetLanguage,
                    voiceId = voiceId,
                    seed = 0L,
                    speechRate = config.speechRate,
                    playAudio = true,
                )
                lastSynthesisRequest = synthesisRequest
            }

            _state.value = current.copy(
                status = InterpreterStatus.LISTENING,
                activeCards = activeCards,
                transcript = updatedTranscript,
                lastTurn = turn,
                lastError = null,
            )

            invokeCardSink(card)
            invokeTurnSink(turn)
            if (synthesisRequest != null) {
                invokeVoiceSink(synthesisRequest)
            }
            return turn
        }
    }

    private fun tryPlugin(
        text: String,
        sourceLanguage: String,
        targetLanguage: String,
    ): Pair<ResolvedTranslation?, String?> {
        val activeTranslator = translator ?: return null to null
        return try {
            val result = activeTranslator.translate(text, sourceLanguage, targetLanguage)
            val translated = result?.text?.trim()?.takeIf { it.isNotEmpty() }
            if (result == null || translated == null) {
                null to null
            } else {
                val confidence = if (result.confidence.isFinite()) {
                    result.confidence.coerceIn(0f, 1f)
                } else {
                    0f
                }
                ResolvedTranslation(
                    text = translated,
                    romanization = result.romanization?.trim()?.takeIf { it.isNotEmpty() },
                    confidence = confidence,
                    provider = result.provider.trim().ifEmpty { "plugin" },
                    offline = result.offline,
                    source = TranslationSource.PLUGIN,
                ) to null
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            null to (t.message ?: t::class.simpleName ?: "unknown error")
        }
    }

    private fun PhrasebookMatch.toResolved(): ResolvedTranslation = ResolvedTranslation(
        text = translatedText,
        romanization = romanization,
        confidence = confidence,
        provider = "offline-phrasebook",
        offline = true,
        source = TranslationSource.PHRASEBOOK,
    )

    private data class ResolvedTranslation(
        val text: String,
        val romanization: String?,
        val confidence: Float,
        val provider: String,
        val offline: Boolean,
        val source: TranslationSource,
    )

    private fun matchPairLanguage(candidate: String, wearer: String, interlocutor: String): String? {
        val normalized = InterpreterLanguages.normalize(candidate)
        if (normalized == wearer) return wearer
        if (normalized == interlocutor) return interlocutor
        val base = InterpreterLanguages.baseLanguage(normalized)
        if (InterpreterLanguages.baseLanguage(wearer) == base) return wearer
        if (InterpreterLanguages.baseLanguage(interlocutor) == base) return interlocutor
        return null
    }

    private fun languageForSpeaker(speaker: SpeakerRole, wearer: String, interlocutor: String): String =
        if (speaker == SpeakerRole.WEARER) wearer else interlocutor

    private fun resolveVoiceId(language: String): String {
        val resolved = voiceIdResolver(language).trim()
        return resolved.ifEmpty { InterpreterLanguages.defaultVoiceFor(language) }
    }

    private fun appendTurn(transcript: List<InterpreterTurn>, turn: InterpreterTurn): List<InterpreterTurn> {
        val appended = transcript + turn
        return if (appended.size > config.maxTranscriptEntries) {
            appended.takeLast(config.maxTranscriptEntries)
        } else {
            appended
        }
    }

    // ── HUD card aging ───────────────────────────────────────────────────────

    @Synchronized
    fun tick(nowMs: Long = clock()): InterpreterState {
        expireCardsLocked(nowMs)
        return _state.value
    }

    private fun expireCardsLocked(nowMs: Long) {
        val current = _state.value
        if (current.activeCards.isEmpty()) return
        val alive = current.activeCards.filter { !it.isExpiredAt(nowMs) }
        if (alive.size != current.activeCards.size) {
            _state.value = current.copy(activeCards = alive)
        }
    }

    fun activeCardsAt(nowMs: Long = clock()): List<InterpreterHudCard> =
        _state.value.activeCards.filter { !it.isExpiredAt(nowMs) }

    @Synchronized
    fun dismissCard(cardId: String): Boolean {
        val current = _state.value
        val target = cardId.trim()
        val filtered = current.activeCards.filterNot { it.id == target }
        if (filtered.size == current.activeCards.size) return false
        _state.value = current.copy(activeCards = filtered)
        return true
    }

    @Synchronized
    fun clearActiveCards(): InterpreterState {
        val current = _state.value
        if (current.activeCards.isNotEmpty()) {
            _state.value = current.copy(activeCards = emptyList())
        }
        return _state.value
    }

    // ── Transcript history & export ──────────────────────────────────────────

    @Synchronized
    fun clearTranscript(): InterpreterState {
        val current = _state.value
        _state.value = current.copy(
            transcript = emptyList(),
            lastTurn = null,
            lastError = null,
        )
        return _state.value
    }

    fun clearHistory(): InterpreterState = clearTranscript()

    @Synchronized
    fun reset(): InterpreterState {
        val current = _state.value
        _state.value = current.copy(
            status = if (current.isPaused) InterpreterStatus.PAUSED else InterpreterStatus.IDLE,
            activeCards = emptyList(),
            transcript = emptyList(),
            lastTurn = null,
            lastError = null,
        )
        lastSynthesisRequest = null
        return _state.value
    }

    fun exportTranscript(
        format: InterpreterExportFormat,
        pretty: Boolean = true,
        timestampMs: Long = clock(),
    ): String = when (format) {
        InterpreterExportFormat.MARKDOWN -> exportTranscriptMarkdown(timestampMs)
        InterpreterExportFormat.JSON -> exportTranscriptJson(pretty, timestampMs)
    }

    fun exportTranscriptJson(
        pretty: Boolean = true,
        timestampMs: Long = clock(),
    ): String {
        val snapshot = _state.value
        val document = InterpreterTranscriptDocument(
            exportedAtMs = timestampMs,
            wearerLanguage = snapshot.wearerLanguage,
            interlocutorLanguage = snapshot.interlocutorLanguage,
            autoSpeak = snapshot.autoSpeak,
            turnCount = snapshot.transcript.size,
            turns = snapshot.transcript,
        )
        val json = Json {
            prettyPrint = pretty
            encodeDefaults = true
            explicitNulls = false
        }
        return json.encodeToString(InterpreterTranscriptDocument.serializer(), document)
    }

    fun exportTranscriptMarkdown(timestampMs: Long = clock()): String {
        val snapshot = _state.value
        val builder = StringBuilder()
        builder.appendLine("# Blood Aura Live Interpreter Transcript")
        builder.appendLine()
        builder.appendLine("- **Wearer language:** ${InterpreterLanguages.displayName(snapshot.wearerLanguage)} (${snapshot.wearerLanguage})")
        builder.appendLine("- **Interlocutor language:** ${InterpreterLanguages.displayName(snapshot.interlocutorLanguage)} (${snapshot.interlocutorLanguage})")
        builder.appendLine("- **Auto-speak:** ${if (snapshot.autoSpeak) "on" else "off"}")
        builder.appendLine("- **Exported at:** ${formatTimestamp(timestampMs)}")
        builder.appendLine("- **Turns:** ${snapshot.transcript.size}")
        if (snapshot.transcript.isEmpty()) {
            builder.appendLine()
            builder.appendLine("_No conversation turns recorded._")
            return builder.toString().trimEnd() + "\n"
        }
        for ((index, turn) in snapshot.transcript.withIndex()) {
            builder.appendLine()
            builder.appendLine(
                "## ${index + 1}. ${turn.speakerBadge} \u00b7 ${turn.directionArrow} \u00b7 ${formatTimestamp(turn.timestampMs)}",
            )
            builder.appendLine()
            builder.appendLine("- **Source (${turn.sourceLanguage.uppercase(Locale.ROOT)}):** ${escapeMarkdown(turn.sourceText)}")
            if (!turn.sourceRomanization.isNullOrBlank()) {
                builder.appendLine("- **Source pronunciation:** ${escapeMarkdown(turn.sourceRomanization)}")
            }
            if (turn.success) {
                builder.appendLine("- **Translation (${turn.targetLanguage.uppercase(Locale.ROOT)}):** ${escapeMarkdown(turn.translatedText)}")
                if (!turn.romanization.isNullOrBlank()) {
                    builder.appendLine("- **Pronunciation:** ${escapeMarkdown(turn.romanization)}")
                }
                builder.appendLine("- **Confidence:** ${formatConfidence(turn.confidence)}")
                builder.appendLine("- **Voice:** `${turn.voiceId}` (${escapeMarkdown(turn.provider)}, ${if (turn.offline) "offline" else "online"})")
                builder.appendLine("- **Spoken:** ${if (turn.spoken) "yes" else "no"}")
            } else {
                builder.appendLine("- **Translation:** unavailable${turn.error?.let { " (${escapeMarkdown(it)})" }.orEmpty()}")
            }
        }
        return builder.toString().trimEnd() + "\n"
    }

    fun exportMarkdown(timestampMs: Long = clock()): String = exportTranscriptMarkdown(timestampMs)

    fun exportJson(pretty: Boolean = true, timestampMs: Long = clock()): String =
        exportTranscriptJson(pretty, timestampMs)

    private fun escapeMarkdown(raw: String): String =
        raw.replace("\r", " ").replace("\n", " ").replace("|", "\\|").trim()

    private fun formatConfidence(confidence: Float): String =
        "${(confidence.coerceIn(0f, 1f) * 100f).toInt()}%"

    private fun formatTimestamp(epochMs: Long): String =
        runCatching { Instant.ofEpochMilli(epochMs).toString() }.getOrElse { epochMs.toString() }

    private fun invokeCardSink(card: InterpreterHudCard) {
        onHudCard?.let { callback -> runCatching { callback(card) } }
    }

    private fun invokeTurnSink(turn: InterpreterTurn) {
        onTurn?.let { callback -> runCatching { callback(turn) } }
    }

    private fun invokeVoiceSink(request: NeuTtsSynthesisRequest) {
        onVoiceRequest?.let { callback -> runCatching { callback(request) } }
    }

    companion object {
        const val DEFAULT_CARD_TTL_MS: Long = InterpreterHudCard.DEFAULT_TTL_MS
        val SUPPORTED_LANGUAGES: List<String> = InterpreterLanguages.supportedLanguages

        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
