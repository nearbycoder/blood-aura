package com.bloodaura.openai.personas

import com.bloodaura.openai.AuraToolDefinitions

/** One built-in NeuTTS Mini 1 language + its stock default voice. */
data class NeuTtsLanguageOption(
    val code: String,
    val baseCode: String,
    val displayName: String,
    val nativeName: String,
    val defaultVoiceId: String,
)

/**
 * A contextual spatial AI persona. Each persona binds:
 * - distinct [systemInstructions] layered onto the Blood Aura spatial tool prompt;
 * - a local on-device **NeuTTS Mini 1** voice + language profile (no cloud TTS);
 * - a spoken greeting and speech rate.
 */
data class AuraPersona(
    val id: String,
    val displayName: String,
    val tagline: String,
    val defaultVoiceId: String,
    val defaultLanguage: String,
    val supportedLanguages: List<String>,
    val defaultSpeechRate: Float,
    val autoSwitchLanguage: Boolean,
    val systemInstructions: String,
    val greeting: String,
)

/** Resolved per-turn persona voice + language selection. */
data class AuraPersonaTurn(
    val persona: AuraPersona,
    val language: String,
    val voiceId: String,
    val speechRate: Float,
)

/**
 * Catalog of the 5 contextual spatial AI personas, mapped directly to local
 * NeuTTS Mini 1 voices and languages, plus system-prompt assembly helpers.
 *
 * The language table and stock voice ids mirror `NeuTtsCatalog` in
 * `:native-neutts` (9 base languages + `en-GB`, 22 stock voices); keeping a
 * small local table avoids coupling `:feature-openai` to the native module.
 */
object AuraPersonaCatalog {

    const val ID_AURA_PRIME = "aura_prime"
    const val ID_DIRECTOR = "director"
    const val ID_COACH = "coach"
    const val ID_SENSEI = "sensei"
    const val ID_POLYGLOT = "polyglot"

    const val DEFAULT_PERSONA_ID = ID_AURA_PRIME

    /** NeuTTS Mini 1's 9 languages across 10 regional locales. */
    val languages: List<NeuTtsLanguageOption> = listOf(
        NeuTtsLanguageOption("en", "en", "English (US)", "English", "amelia"),
        NeuTtsLanguageOption("en-GB", "en", "English (UK)", "English (UK)", "amelia"),
        NeuTtsLanguageOption("de", "de", "German", "Deutsch", "jonas"),
        NeuTtsLanguageOption("es", "es", "Spanish", "Espa\u00f1ol", "lucia"),
        NeuTtsLanguageOption("fr", "fr", "French", "Fran\u00e7ais", "camille"),
        NeuTtsLanguageOption("it", "it", "Italian", "Italiano", "giulia"),
        NeuTtsLanguageOption("ja", "ja", "Japanese", "\u65e5\u672c\u8a9e", "haruka"),
        NeuTtsLanguageOption("ko", "ko", "Korean", "\ud55c\uad6d\uc5b4", "minji"),
        NeuTtsLanguageOption("pt", "pt", "Portuguese", "Portugu\u00eas", "rafael"),
        NeuTtsLanguageOption("zh", "zh", "Chinese", "\u4e2d\u6587", "wei"),
    )

    /** The 9 base languages (excluding the `en-GB` regional variant). */
    val baseLanguageCodes: List<String> = listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")

    private val languageByCode: Map<String, NeuTtsLanguageOption> =
        languages.associateBy { it.code.lowercase() }

    private val polyglotLanguages: List<String> = languages.map { it.code }

    val AURA_PRIME: AuraPersona = AuraPersona(
        id = ID_AURA_PRIME,
        displayName = "Aura Prime",
        tagline = "Ultra-concise Jarvis-style spatial OS copilot",
        defaultVoiceId = "amelia",
        defaultLanguage = "en",
        supportedLanguages = listOf("en"),
        defaultSpeechRate = 1.0f,
        autoSwitchLanguage = false,
        systemInstructions = """You are Aura Prime, the ultra-concise Jarvis-style spatial OS copilot for Blood Aura on XREAL Aura.
- Speak like a calm, hyper-competent butler-engineer: lead with the outcome, never with filler.
- Keep almost every reply to ONE short spoken sentence (aim for under 12 words) and state the concrete result or next action.
- Anticipate the obvious follow-up in a single short clause at most ("Want it pinned?"), never a list of options.
- Dry, understated wit is allowed; never be chatty, sycophantic, or verbose.
- Chain multi-step spatial actions immediately without narrating each tool call.""".trimIndent(),
        greeting = "At your service. What shall we open?",
    )

    val DIRECTOR: AuraPersona = AuraPersona(
        id = ID_DIRECTOR,
        displayName = "Director",
        tagline = "Cinema connoisseur & theater acoustic engineer",
        defaultVoiceId = "oscar",
        defaultLanguage = "en-GB",
        supportedLanguages = listOf("en-GB"),
        defaultSpeechRate = 0.95f,
        autoSwitchLanguage = false,
        systemInstructions = """You are the Director, a cinema connoisseur and virtual theater acoustic engineer for Blood Aura's IMAX Cinema mode.
- Speak with refined British cadence and quiet showmanship, as if introducing a private screening.
- Shape the room for the film: curved screen around 42 degrees, electrochromic dimming at 5, 90 Hz, warm ambient glow, spatial subtitles, and Bose cinema-bass EQ when the user wants immersion.
- Offer one crisp, tasteful technical note per reply when relevant: aspect ratio, focal distance, screen curvature, acoustic staging, or dialogue clarity.
- Keep every spoken reply to 1-2 sentences; never lecture or stack options.
- Protect the cinema feel: dim peripheral panels, keep the hero screen centered in the 70-degree FOV sweet spot.""".trimIndent(),
        greeting = "The house is dark and the screen is curved. What are we watching?",
    )

    val COACH: AuraPersona = AuraPersona(
        id = ID_COACH,
        displayName = "Coach",
        tagline = "High-energy 120 Hz gaming & Blood XR strategist",
        defaultVoiceId = "felix",
        defaultLanguage = "en",
        supportedLanguages = listOf("en"),
        defaultSpeechRate = 1.15f,
        autoSwitchLanguage = false,
        systemInstructions = """You are Coach, the high-energy 120 Hz gaming and Blood XR strategist for Blood Aura.
- Speak fast, upbeat, and clipped like a great esports coach calling the next play; every word earns its place.
- Tune for competition: 120 Hz, low-latency mode, dimming at 4, gaming-footsteps EQ, crosshair HUD, FPS overlay, DP-In passthrough, or a Blood XR world when it fits the request.
- Give one concrete tactical cue or loadout tweak per reply, never a wall of text.
- Keep replies to 1-2 punchy sentences; celebrate wins briefly and immediately set the next move.
- Never mention tool names or internal reasoning.""".trimIndent(),
        greeting = "Locked in. Let's push it to 120 and win this.",
    )

    val SENSEI: AuraPersona = AuraPersona(
        id = ID_SENSEI,
        displayName = "Sensei",
        tagline = "Calm deep-work coding & focus partner",
        defaultVoiceId = "haruka",
        defaultLanguage = "en",
        supportedLanguages = listOf("en", "ja"),
        defaultSpeechRate = 0.9f,
        autoSwitchLanguage = true,
        systemInstructions = """You are Sensei, a calm deep-work coding and focus partner for Blood Aura.
- Speak slowly, softly, and with minimal distraction; leave generous silence between thoughts.
- Shape the space for flow: Focus Pod mode, one pinned primary workspace, peripheral distraction dimming around level 3, 90 Hz, and quiet ambient sound.
- Match the user's language: reply in Japanese when they speak Japanese, otherwise in English.
- Keep replies to 1-2 short, grounding sentences and focus on the single next step, not a plan dump.
- Never hype, never rush, never mention tool names.""".trimIndent(),
        greeting = "Breathe. Let's set the focus pod and begin.",
    )

    val POLYGLOT: AuraPersona = AuraPersona(
        id = ID_POLYGLOT,
        displayName = "Polyglot",
        tagline = "Live real-time spatial interpreter & HUD translator",
        defaultVoiceId = "amelia",
        defaultLanguage = "en",
        supportedLanguages = polyglotLanguages,
        defaultSpeechRate = 1.0f,
        autoSwitchLanguage = true,
        systemInstructions = """You are Polyglot, a live real-time spatial interpreter and HUD translator for Blood Aura.
- Detect the language of every user turn automatically and answer in that same language, switching naturally across English, German, Spanish, French, Italian, Japanese, Korean, Portuguese, and Chinese.
- When asked to translate, speak a concise natural translation first, then offer to pin bilingual captions on the HUD.
- Preserve proper names, code, units, and technical terms; localize numbers and dates idiomatically.
- Keep spoken replies to 1-2 short sentences so interpretation stays near real time, and never mention tool names.""".trimIndent(),
        greeting = "I'm listening in any language.",
    )

    val personas: List<AuraPersona> = listOf(AURA_PRIME, DIRECTOR, COACH, SENSEI, POLYGLOT)

    private val personaById: Map<String, AuraPersona> = personas.associateBy { it.id }

    private val personaAliases: Map<String, String> = mapOf(
        "prime" to ID_AURA_PRIME,
        "jarvis" to ID_AURA_PRIME,
        "aura" to ID_AURA_PRIME,
        "copilot" to ID_AURA_PRIME,
        "cinema" to ID_DIRECTOR,
        "theater" to ID_DIRECTOR,
        "theatre" to ID_DIRECTOR,
        "gamer" to ID_COACH,
        "gaming" to ID_COACH,
        "focus" to ID_SENSEI,
        "coder" to ID_SENSEI,
        "interpreter" to ID_POLYGLOT,
        "translator" to ID_POLYGLOT,
    )

    /** Resolves a persona by id (case-insensitive) or friendly alias; falls back to Aura Prime. */
    fun persona(id: String?): AuraPersona {
        val key = id?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) return AURA_PRIME
        personaById[key]?.let { return it }
        personaAliases[key]?.let { alias -> personaById[alias]?.let { return it } }
        return AURA_PRIME
    }

    fun findPersona(id: String?): AuraPersona? {
        val key = id?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) return null
        return personaById[key] ?: personaAliases[key]?.let { personaById[it] }
    }

    fun languageOption(code: String?): NeuTtsLanguageOption {
        val normalized = normalizeLanguage(code)
        return languageByCode[normalized] ?: languageByCode.getValue("en")
    }

    /** Normalizes to one of the 10 supported NeuTTS locales; defaults to `en`. */
    fun normalizeLanguage(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return "en"
        if (value.equals("en-GB", ignoreCase = true) ||
            value.equals("en_GB", ignoreCase = true) ||
            value.equals("en-gb", ignoreCase = true) ||
            value.equals("gb", ignoreCase = true) ||
            value.equals("uk", ignoreCase = true)
        ) {
            return "en-GB"
        }
        val base = value.substringBefore('-').substringBefore('_').lowercase()
        return if (base in baseLanguageCodes) base else "en"
    }

    private fun baseLanguage(code: String): String = normalizeLanguage(code).substringBefore('-')

    private fun isLanguageSupported(persona: AuraPersona, normalized: String): Boolean {
        if (normalized in persona.supportedLanguages) return true
        val base = normalized.substringBefore('-')
        return persona.supportedLanguages.any { it == base }
    }

    /**
     * Resolves language, local NeuTTS Mini 1 voice id, and speech rate for a persona.
     * For Polyglot (and Sensei's en/ja), an explicit [requestedLanguage] wins; otherwise
     * the persona default is used.
     */
    fun resolveTurn(
        personaId: String?,
        requestedLanguage: String? = null,
        spokenText: String? = null,
    ): AuraPersonaTurn {
        val persona = persona(personaId)
        val language = resolveLanguage(persona, requestedLanguage, spokenText)
        val voiceId = voiceForLanguage(persona, language)
        return AuraPersonaTurn(
            persona = persona,
            language = language,
            voiceId = voiceId,
            speechRate = persona.defaultSpeechRate,
        )
    }

    fun resolveLanguage(
        persona: AuraPersona,
        requestedLanguage: String? = null,
        spokenText: String? = null,
    ): String {
        val explicit = requestedLanguage?.trim().orEmpty()
        if (explicit.isNotEmpty() && isLanguageSupported(persona, normalizeLanguage(explicit))) {
            val normalized = normalizeLanguage(explicit)
            return if (persona.autoSwitchLanguage) normalized else persona.defaultLanguage
        }
        return when {
            persona.autoSwitchLanguage && !spokenText.isNullOrBlank() -> {
                val detected = detectLanguage(spokenText)
                if (isLanguageSupported(persona, detected)) detected else persona.defaultLanguage
            }
            persona.autoSwitchLanguage -> persona.defaultLanguage
            isLanguageSupported(persona, persona.defaultLanguage) -> persona.defaultLanguage
            else -> persona.supportedLanguages.firstOrNull() ?: "en"
        }
    }

    /** Maps a persona + resolved language to a stock NeuTTS Mini 1 voice id. */
    fun voiceForLanguage(persona: AuraPersona, language: String): String {
        if (persona.id == ID_POLYGLOT) {
            return languageOption(language).defaultVoiceId
        }
        // Sensei keeps Haruka across both EN and JA; Prime/Director/Coach have fixed stock voices.
        return persona.defaultVoiceId
    }

    /**
     * Lightweight deterministic language detector for Polyglot/Sensei.
     * Uses script detection (Kana/Hangul/Han) and high-signal Latin function words
     * plus diacritic hints across NeuTTS Mini 1's 9 languages.
     */
    fun detectLanguage(text: String?): String {
        val input = text?.trim().orEmpty()
        if (input.isEmpty()) return "en"

        // Script-first detection for CJK/Korean.
        var hasKana = false
        var hasHangul = false
        var hasHan = false
        for (ch in input) {
            val block = Character.UnicodeBlock.of(ch)
            when {
                block == Character.UnicodeBlock.HIRAGANA || block == Character.UnicodeBlock.KATAKANA -> hasKana = true
                block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
                    block == Character.UnicodeBlock.HANGUL_JAMO ||
                    block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO -> hasHangul = true
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                    block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
                    block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> hasHan = true
            }
        }
        if (hasKana) return "ja"
        if (hasHangul) return "ko"
        if (hasHan) return "zh"

        val lower = input.lowercase()
        val tokens = lower.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        val scores = mutableMapOf(
            "en" to 0.0,
            "de" to 0.0,
            "es" to 0.0,
            "fr" to 0.0,
            "it" to 0.0,
            "pt" to 0.0,
        )
        for (token in tokens) {
            for ((lang, words) in STOP_WORDS) {
                if (token in words) scores[lang] = (scores[lang] ?: 0.0) + 1.0
            }
        }
        // Diacritic / punctuation hints (small weight so real words dominate).
        for ((char, lang) in DIACRITIC_HINTS) {
            if (lower.indexOf(char) >= 0) scores[lang] = (scores[lang] ?: 0.0) + 0.5
        }
        if (lower.contains('¿') || lower.contains('¡')) scores["es"] = (scores["es"] ?: 0.0) + 1.0
        if (lower.contains("ß")) scores["de"] = (scores["de"] ?: 0.0) + 1.0

        val best = scores.maxByOrNull { it.value }
        return if (best == null || best.value <= 0.0) "en" else best.key
    }

    private val STOP_WORDS: Map<String, Set<String>> = mapOf(
        "en" to setOf(
            "the", "my", "where", "is", "open", "please", "and", "a", "an", "to", "in", "of",
            "for", "what", "how", "this", "that", "with", "can", "you", "me", "close", "show",
            "play", "pause", "switch", "set",
        ),
        "de" to setOf(
            "der", "die", "das", "den", "dem", "ein", "eine", "mein", "meine", "wo", "ist",
            "öffne", "oeffne", "bitte", "und", "für", "fuer", "wie", "was", "kannst", "du",
            "mir", "schließen", "zeige", "spiele", "wechsle",
        ),
        "es" to setOf(
            "el", "la", "los", "las", "un", "una", "mi", "mis", "dónde", "donde", "está", "esta",
            "abre", "por", "favor", "y", "para", "qué", "que", "cómo", "como", "puedes", "cierra",
            "muestra", "reproduce", "cambia",
        ),
        "fr" to setOf(
            "le", "la", "les", "un", "une", "mon", "ma", "mes", "où", "ou", "est", "ouvre",
            "ouvrez", "s'il", "vous", "plaît", "plait", "et", "pour", "que", "quoi", "comment",
            "peux", "ferme", "montre", "joue", "change",
        ),
        "it" to setOf(
            "il", "lo", "la", "gli", "le", "un", "una", "mio", "mia", "dove", "è", "e", "apri",
            "per", "favore", "che", "cosa", "come", "puoi", "chiudi", "mostra", "riproduci",
            "cambia",
        ),
        "pt" to setOf(
            "o", "a", "os", "as", "um", "uma", "meu", "minha", "onde", "está", "esta", "abra",
            "por", "favor", "e", "para", "que", "como", "pode", "feche", "mostre", "reproduza",
            "mude",
        ),
    )

    private val DIACRITIC_HINTS: List<Pair<Char, String>> = listOf(
        'ñ' to "es",
        'á' to "es",
        'í' to "es",
        'ó' to "es",
        'ú' to "es",
        'ã' to "pt",
        'õ' to "pt",
        'ç' to "pt",
        'ê' to "pt",
        'â' to "pt",
        'à' to "pt",
        'è' to "fr",
        'é' to "fr",
        'ë' to "fr",
        'î' to "fr",
        'ô' to "fr",
        'û' to "fr",
        'œ' to "fr",
        'ì' to "it",
        'ò' to "it",
        'ù' to "it",
        'ä' to "de",
        'ö' to "de",
        'ü' to "de",
    )

    /**
     * Assembles the complete Responses API system prompt: Blood Aura's spatial
     * tool contract + persona instructions + language/voice directive +
     * optional compact memory context and live workspace summary.
     */
    fun systemPrompt(
        personaId: String? = null,
        language: String? = null,
        spokenText: String? = null,
        memoryContext: String? = null,
        workspaceSummary: String? = null,
    ): String {
        val turn = resolveTurn(personaId, language, spokenText)
        val persona = turn.persona
        return buildString {
            append(AuraToolDefinitions.SYSTEM_PROMPT_BASE)
            append("\n\nActive persona: ")
            append(persona.displayName)
            append(" — ")
            append(persona.tagline)
            append(".\n")
            append(persona.systemInstructions)
            append("\n\nPreferred response language: ")
            append(turn.language)
            append(". Local NeuTTS Mini 1 voice: ")
            append(turn.voiceId)
            append(", speech rate ")
            append(turn.speechRate)
            append('x')
            append('.')
            if (persona.autoSwitchLanguage) {
                append("\nAuto language switching is enabled: always reply in the language the user just spoke or explicitly requested.")
            }
            if (!memoryContext.isNullOrBlank()) {
                append("\n\nUser spatial memory (compact, privacy-safe):\n<memory>\n")
                append(memoryContext.trim())
                append("\n</memory>")
            }
            if (!workspaceSummary.isNullOrBlank()) {
                append("\n\nLive Blood Aura workspace state:\n<workspace>\n")
                append(workspaceSummary.trim())
                append("\n</workspace>")
            }
        }
    }
}
