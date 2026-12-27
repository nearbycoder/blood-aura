package com.bloodaura.neutts.lexicon

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * A single pronunciation rewrite rule consumed by NeuTTS Mini 1 before synthesis.
 *
 * A rule replaces whole-word (or whole-phrase) occurrences of [term] with
 * [pronunciation]. Terms may contain spaces, hyphens, digits or symbols
 * (`"Micro-OLED"`, `"Wi-Fi 7"`, `"6DoF"`, `"PKCS#11"`, `"Q8_0"`) and are always
 * matched longest-first with strict word-boundary preservation, so `"OLED"`
 * never corrupts `"Micro-OLED"` and `"FOV"` never corrupts `"FOV90"`.
 *
 * @param term Written form to find in raw text (e.g. `"XREAL"`, `"kubectl"`).
 * @param pronunciation Spoken form handed to NeuTTS (e.g. `"ex-real"`, `"cube control"`).
 * @param language `"*"` for global rules, otherwise a NeuTTS locale (`"en"`, `"en-GB"`,
 *   `"de"`, `"es"`, `"fr"`, `"it"`, `"ja"`, `"ko"`, `"pt"`, `"zh"`). Base locales
 *   (`"en"`, `"ja"`, ...) apply to their regional variants (`"en-GB"`) unless a
 *   more specific rule exists.
 * @param caseSensitive When true only the exact casing of [term] matches.
 * @param priority Higher numbers win tie-breaks between rules for the same term.
 *   User entries always outrank built-ins before priority is considered.
 * @param builtIn True for curated entries in [NeuTtsBuiltInLexicon]; user entries are false.
 * @param notes Optional human-readable rationale shown in dictionary editors.
 */
@Serializable
data class PronunciationEntry(
    val term: String,
    val pronunciation: String,
    val language: String = GLOBAL_LANGUAGE,
    val caseSensitive: Boolean = false,
    val priority: Int = 0,
    val builtIn: Boolean = false,
    val notes: String = "",
) {
    companion object {
        const val GLOBAL_LANGUAGE: String = "*"

        /** Convenience factory for a user-authored entry. */
        fun user(
            term: String,
            pronunciation: String,
            language: String = GLOBAL_LANGUAGE,
            caseSensitive: Boolean = false,
            priority: Int = 0,
            notes: String = "",
        ): PronunciationEntry = PronunciationEntry(
            term = term,
            pronunciation = pronunciation,
            language = language,
            caseSensitive = caseSensitive,
            priority = priority,
            builtIn = false,
            notes = notes,
        )
    }
}

/** Serialized shape of a lexicon export/import document. */
@Serializable
data class LexiconDocument(
    val version: Int = 1,
    val entries: List<PronunciationEntry> = emptyList(),
)

/** One segment produced by [NeuTtsPronunciationLexicon.tokenize]. */
data class LexiconToken(
    val text: String,
    val entry: PronunciationEntry? = null,
) {
    val replaced: Boolean get() = entry != null

    /** What this token contributes to normalized text. */
    val replacement: String get() = entry?.pronunciation ?: text
}

/** Why a candidate entry overlaps an existing user entry or a built-in. */
enum class LexiconConflictKind {
    /** An identical user entry (same term casing + case-sensitivity + language) already exists. */
    DUPLICATE_USER_ENTRY,

    /** A user entry with the same term ignoring case / case-sensitivity flag already exists. */
    CASE_INSENSITIVE_SHADOW,

    /** The user entry will override a curated built-in entry for the same scope. */
    BUILT_IN_OVERRIDE,
}

/** Describes a collision detected by [NeuTtsPronunciationLexicon.conflictsFor]. */
data class LexiconConflict(
    val existing: PronunciationEntry,
    val incoming: PronunciationEntry,
    val kind: LexiconConflictKind,
    val description: String,
)

/** Outcome of [NeuTtsPronunciationLexicon.addEntry]. */
sealed interface LexiconAddResult {
    /** Entry was stored as a new user rule. [overrodeBuiltIn] is true when it shadows a built-in. */
    data class Added(
        val entry: PronunciationEntry,
        val overrodeBuiltIn: Boolean = false,
    ) : LexiconAddResult

    /** [replaceExisting] was true and an existing user rule with the same identity was replaced. */
    data class Replaced(
        val previous: PronunciationEntry,
        val entry: PronunciationEntry,
    ) : LexiconAddResult

    /** A duplicate user rule exists and [replaceExisting] was false. */
    data class Conflicted(
        val conflict: LexiconConflict,
    ) : LexiconAddResult

    /** The entry was malformed (blank term or blank pronunciation). */
    data class Invalid(
        val reason: String,
    ) : LexiconAddResult
}

/** Outcome of [NeuTtsPronunciationLexicon.importJson]. */
data class LexiconImportResult(
    val added: Int,
    val replaced: Int,
    val rejected: Int,
    val conflicts: List<LexiconConflict> = emptyList(),
    val errors: List<String> = emptyList(),
) {
    /** False only when the JSON document itself could not be decoded. */
    val success: Boolean get() = errors.none { it.startsWith("Invalid lexicon JSON") || it.startsWith("JSON input") }
}

/** Toggles for the normalization pipeline. */
data class LexiconNormalizationOptions(
    val useLexicon: Boolean = true,
    val expandUnits: Boolean = true,
    val expandVersions: Boolean = true,
    val splitCamelCase: Boolean = true,
    val collapseWhitespace: Boolean = true,
)

/**
 * Curated XR / display / AI / developer pronunciation dictionary for Blood Aura.
 *
 * Every entry is global (`"*"`) unless scoped to a NeuTTS locale:
 * - `"de"`: `Vulkan -> vul-kahn` (German pronunciation wins over the global entry)
 * - `"ja"`: katakana readings for XR/NeuTTS terminology
 *
 * The dictionary intentionally mixes case-sensitive brand rules (`XREAL`,
 * `OpenXR`, `NeuTTS`, `Vulkan`, `JSON`, `Bose`) with case-insensitive acronym
 * rules (`6DoF`, `FOV`, `PPD`, `GGUF`, `WASM`, `OLED`, `HDR10`, `HRTF`, `MTP`)
 * so both exact brands and casually-cased shorthand expand naturally.
 */
object NeuTtsBuiltInLexicon {

    /** Global (`"*"`) curated rules. */
    val globalEntries: List<PronunciationEntry> = listOf(
        // --- XR / spatial computing ---
        builtIn("XREAL", "ex-real", caseSensitive = true, notes = "XREAL Aura / glasses brand"),
        builtIn("OpenXR", "open X R", caseSensitive = true, notes = "Khronos XR runtime API"),
        builtIn("Android XR", "android X R", notes = "Google Android XR platform"),
        builtIn("Blood XR", "Blood X R", notes = "Blood Aura spatial OS layer"),
        builtIn("XR2", "X R two", notes = "Snapdragon XR2 platform"),
        builtIn("XR", "X R", notes = "Extended reality"),
        builtIn("6DoF", "six dof", notes = "Six degrees of freedom"),
        builtIn("3DoF", "three dof", notes = "Three degrees of freedom"),
        builtIn("DoF", "dof", notes = "Degrees of freedom"),
        builtIn("FOV", "field of view"),
        builtIn("PPD", "pixels per degree"),
        builtIn("PPI", "pixels per inch"),
        builtIn("IPD", "interpupillary distance"),
        builtIn("MTP", "motion to photon", notes = "Motion-to-photon latency"),
        builtIn("HRTF", "H R T F", notes = "Head-related transfer function"),
        builtIn("VRR", "V R R", notes = "Variable refresh rate"),
        builtIn("PCVR", "P C V R", notes = "PC-tethered virtual reality"),

        // --- displays / optics / audio ---
        builtIn("HDR10", "H D R ten"),
        builtIn("HDR", "H D R"),
        builtIn("Micro-OLED", "micro oh-led"),
        builtIn("AMOLED", "A M oh-led"),
        builtIn("OLED", "oh-led"),
        builtIn("MicroLED", "micro led"),
        builtIn("Mini-LED", "mini led"),
        builtIn("QLED", "Q led"),
        builtIn("LCD", "L C D"),
        builtIn("VR", "V R", caseSensitive = true),
        builtIn("AR", "A R", caseSensitive = true),
        builtIn("MR", "M R", caseSensitive = true, notes = "Mixed reality"),
        builtIn("Dolby", "doll-bee"),
        builtIn("Bose", "boze", caseSensitive = true),
        builtIn("Hi-Fi", "high fye"),
        builtIn("THX", "T H X"),
        builtIn("DTS", "D T S"),

        // --- connectivity / ports ---
        builtIn("Wi-Fi 7", "why fye seven"),
        builtIn("Wi-Fi 6E", "why fye six E"),
        builtIn("Wi-Fi", "why fye"),
        builtIn("WiFi", "why fye"),
        builtIn("USB-C DP", "U S B C display port", notes = "USB-C DisplayPort alt mode"),
        builtIn("USB-C", "U S B C"),
        builtIn("USB PD", "U S B P D", notes = "USB Power Delivery"),
        builtIn("USB4", "U S B four"),
        builtIn("USB", "U S B"),
        builtIn("DisplayPort", "display port"),
        builtIn("DP", "display port"),
        builtIn("HDMI", "H D M I"),

        // --- hardware / vendors ---
        builtIn("Snapdragon", "snap dragon"),
        builtIn("TrackIR", "track I R", notes = "Head tracking peripheral"),
        builtIn("SteamVR", "steam V R"),
        builtIn("OpenVR", "open V R"),
        builtIn("Vulkan", "vulcan", caseSensitive = true, notes = "Graphics API"),
        builtIn("OpenGL", "open G L", caseSensitive = true),
        builtIn("DirectX", "direct X"),

        // --- NeuTTS / AI / on-device inference ---
        builtIn("NeuTTS Mini 1", "new T T S mini one", caseSensitive = true),
        builtIn("NeuTTS", "new T T S", caseSensitive = true, notes = "Neuphonic TTS model"),
        builtIn("GGUF", "G G U F", notes = "llama.cpp quantized model format"),
        builtIn("Q8_0", "Q eight zero", notes = "GGUF 8-bit quantization tag"),
        builtIn("LLMs", "L L M's"),
        builtIn("LLM", "L L M"),
        builtIn("GPU", "G P U"),
        builtIn("NPU", "N P U"),
        builtIn("CPU", "C P U"),
        builtIn("TTS", "T T S"),
        builtIn("STT", "S T T"),
        builtIn("ASR", "A S R"),
        builtIn("PCM", "P C M", notes = "Raw audio samples"),
        builtIn("WASM", "wazzum", notes = "WebAssembly"),
        builtIn("AI", "A I", caseSensitive = true),
        builtIn("ML", "M L", caseSensitive = true),

        // --- developer tooling / serialization ---
        builtIn("JSONL", "jason lines", caseSensitive = true),
        builtIn("JSON", "jason", caseSensitive = true),
        builtIn("PKCS#11", "P K C S eleven"),
        builtIn("PKCS", "P K C S"),
        builtIn("PKCE", "pixie", notes = "OAuth proof key for code exchange"),
        builtIn("kubectl", "cube control"),
        builtIn("kubeconfig", "cube config"),
        builtIn("Kubernetes", "koo-ber-net-eez"),
        builtIn("K8s", "kates"),
        builtIn("Gradle", "gray-dull"),
        builtIn("Kotlin", "cot-lin"),
        builtIn("API", "A P I"),
        builtIn("SDK", "S D K"),
        builtIn("NDK", "N D K"),
        builtIn("JNI", "J N I"),
        builtIn("ABI", "A B I"),
        builtIn("APK", "A P K"),
        builtIn("AAR", "A A R"),
        builtIn("PC", "P C"),

        // --- gaming / retro ---
        builtIn("FPS", "frames per second"),
        builtIn("RPG", "R P G"),
        builtIn("NPC", "N P C"),
    )

    /** Locale-scoped rules that override or add to [globalEntries] for specific NeuTTS locales. */
    val scopedEntries: List<PronunciationEntry> = listOf(
        builtIn("Vulkan", "vul-kahn", language = "de", notes = "German pronunciation"),
        builtIn("XREAL", "エックスリアル", language = "ja", caseSensitive = true),
        builtIn("OpenXR", "オープンエックスアール", language = "ja", caseSensitive = true),
        builtIn("NeuTTS", "ニューティーティーエス", language = "ja", caseSensitive = true),
        builtIn("VR", "ブイアール", language = "ja"),
        builtIn("Wi-Fi", "ワイファイ", language = "ja"),
    )

    /** Every curated entry (global + locale-scoped). */
    val entries: List<PronunciationEntry> = globalEntries + scopedEntries

    val size: Int get() = entries.size

    /** Looks up a built-in by exact scope (language normalised, `"*"` for global). */
    fun find(term: String, language: String = PronunciationEntry.GLOBAL_LANGUAGE): PronunciationEntry? {
        val normalizedTerm = term.trim()
        if (normalizedTerm.isEmpty()) return null
        val scope = NeuTtsPronunciationLexicon.normalizeLanguageScope(language)
        return entries.firstOrNull {
            it.language == scope && it.term.equals(normalizedTerm, ignoreCase = true)
        }
    }

    private fun builtIn(
        term: String,
        pronunciation: String,
        language: String = PronunciationEntry.GLOBAL_LANGUAGE,
        caseSensitive: Boolean = false,
        priority: Int = 0,
        notes: String = "",
    ): PronunciationEntry = PronunciationEntry(
        term = term,
        pronunciation = pronunciation,
        language = language,
        caseSensitive = caseSensitive,
        priority = priority,
        builtIn = true,
        notes = notes,
    )
}

/**
 * Dynamic token normalizer for numbers, units, semantic versions and camelCase
 * identifiers that a lexicon alone cannot enumerate.
 *
 * Examples:
 * - `"120Hz"` -> `"120 hertz"`
 * - `"24kHz"` -> `"24 kilohertz"`
 * - `"47ms"` -> `"47 milliseconds"`
 * - `"1050 nits"` -> `"1050 nits"` (spacing normalised from `"1050nits"` too)
 * - `"v0.2.0"` -> `"version 0 point 2 point 0"`
 * - `"BloodAura"` -> `"Blood Aura"` (optional via [LexiconNormalizationOptions.splitCamelCase])
 *
 * The normalizer is stateless and safe to call from any thread.
 */
object DynamicTokenNormalizer {

    private val WHITESPACE = Regex("[\\s\\u00A0\\u2007\\u202F]+")

    private val ACRONYM_WORD_BOUNDARY = Regex("([A-Z]+)([A-Z][a-z])")
    private val LOWER_UPPER_BOUNDARY = Regex("([a-z])([A-Z])")

    private val VERSION_PATTERN = Regex("\\b[vV](\\d+(?:\\.\\d+)*)\\b")

    /**
     * Number followed by an optional space and a known unit.
     * The lookbehind blocks digits and decimal points (so `v0.2.0` and `3.14` are
     * never touched) while still allowing camelCase identifiers like `Aura120Hz`.
     */
    private val NUMBER_UNIT_PATTERN: Regex = run {
        val units = listOf(
            // frequency / latency
            "gigahertz", "megahertz", "kilohertz", "hertz", "GHz", "MHz", "kHz", "Hz",
            "milliseconds", "millisecond", "ms",
            "microseconds", "microsecond", "µs", "μs", "us", "ns",
            "frames per second", "fps",
            // display
            "nits", "nit", "pixels", "pixel", "px",
            "degrees Celsius", "degrees Fahrenheit", "°C", "°F", "°", "%",
            // audio / power
            "milliamp hours", "milliamp-hours", "mAh", "milliamps", "milliamp", "mA",
            "watt hours", "watt-hours", "Wh", "milliwatts", "milliwatt", "mW", "watts", "watt", "W",
            "kilovolts", "kilovolt", "kV", "volts", "volt", "V",
            "decibels", "decibel", "dB",
            // length / storage
            "millimeters", "millimeter", "mm", "centimeters", "centimeter", "cm",
            "kilometers", "kilometer", "km",
            "gigabytes", "gigabyte", "GB", "megabytes", "megabyte", "MB",
            "kilobytes", "kilobyte", "KB", "terabytes", "terabyte", "TB",
        )
        val unitAlternation = units.joinToString("|") { Regex.escape(it) }
        Regex(
            "(?<![0-9.])(\\d+(?:\\.\\d+)?)\\s*($unitAlternation)(?![A-Za-z0-9_])",
            RegexOption.IGNORE_CASE,
        )
    }

    /** Lowercased unit spelling -> spoken expansion. */
    private val UNIT_EXPANSIONS: Map<String, String> = mapOf(
        "ghz" to "gigahertz",
        "mhz" to "megahertz",
        "khz" to "kilohertz",
        "hz" to "hertz",
        "hertz" to "hertz",
        "kilohertz" to "kilohertz",
        "megahertz" to "megahertz",
        "gigahertz" to "gigahertz",
        "ms" to "milliseconds",
        "millisecond" to "milliseconds",
        "milliseconds" to "milliseconds",
        "µs" to "microseconds",
        "μs" to "microseconds",
        "us" to "microseconds",
        "microsecond" to "microseconds",
        "microseconds" to "microseconds",
        "ns" to "nanoseconds",
        "fps" to "frames per second",
        "frames per second" to "frames per second",
        "nits" to "nits",
        "nit" to "nits",
        "px" to "pixels",
        "pixel" to "pixels",
        "pixels" to "pixels",
        "db" to "decibels",
        "decibel" to "decibels",
        "decibels" to "decibels",
        "mah" to "milliamp hours",
        "milliamp hours" to "milliamp hours",
        "milliamp-hours" to "milliamp hours",
        "milliamp" to "milliamps",
        "milliamps" to "milliamps",
        "ma" to "milliamps",
        "wh" to "watt hours",
        "watt hours" to "watt hours",
        "watt-hours" to "watt hours",
        "mw" to "milliwatts",
        "milliwatt" to "milliwatts",
        "milliwatts" to "milliwatts",
        "w" to "watts",
        "watt" to "watts",
        "watts" to "watts",
        "kv" to "kilovolts",
        "kilovolt" to "kilovolts",
        "kilovolts" to "kilovolts",
        "v" to "volts",
        "volt" to "volts",
        "volts" to "volts",
        "mm" to "millimeters",
        "millimeter" to "millimeters",
        "millimeters" to "millimeters",
        "cm" to "centimeters",
        "centimeter" to "centimeters",
        "centimeters" to "centimeters",
        "km" to "kilometers",
        "kilometer" to "kilometers",
        "kilometers" to "kilometers",
        "gb" to "gigabytes",
        "gigabyte" to "gigabytes",
        "gigabytes" to "gigabytes",
        "mb" to "megabytes",
        "megabyte" to "megabytes",
        "megabytes" to "megabytes",
        "kb" to "kilobytes",
        "kilobyte" to "kilobytes",
        "kilobytes" to "kilobytes",
        "tb" to "terabytes",
        "terabyte" to "terabytes",
        "terabytes" to "terabytes",
        "°c" to "degrees Celsius",
        "degrees celsius" to "degrees Celsius",
        "°f" to "degrees Fahrenheit",
        "degrees fahrenheit" to "degrees Fahrenheit",
        "°" to "degrees",
        "%" to "percent",
    )

    /** Trims and collapses all whitespace (including Unicode spaces) to single spaces. */
    fun collapseWhitespace(text: String): String =
        text.trim { it.isWhitespace() || it == '\u00A0' || it == '\u2007' || it == '\u202F' }
            .replace(WHITESPACE, " ")

    /** Expands `120Hz`, `24kHz`, `47ms`, `60fps`, `1050nits`, `500mAh`, etc. */
    fun expandUnits(text: String): String {
        if (text.isEmpty()) return text
        return NUMBER_UNIT_PATTERN.replace(text) { match ->
            val number = match.groupValues[1]
            val unitRaw = match.groupValues[2]
            val expansion = UNIT_EXPANSIONS[unitRaw.lowercase(Locale.ROOT)]
            if (expansion == null) match.value else "$number $expansion"
        }
    }

    /** Expands `v0.2.0` -> `version 0 point 2 point 0` and `v2` -> `version 2`. */
    fun expandVersions(text: String): String {
        if (text.isEmpty()) return text
        return VERSION_PATTERN.replace(text) { match ->
            val digits = match.groupValues[1]
            if (digits.contains('.')) {
                "version " + digits.replace(".", " point ")
            } else {
                "version $digits"
            }
        }
    }

    /**
     * Splits camelCase / PascalCase and acronym-prefixed identifiers:
     * `BloodAura` -> `Blood Aura`, `HTTPServer` -> `HTTP Server`, `iOS` -> `i OS`.
     * All-uppercase acronyms (`JSON`, `FOV`) are left untouched.
     */
    fun splitCamelCase(text: String): String {
        if (text.isEmpty()) return text
        var out = ACRONYM_WORD_BOUNDARY.replace(text) { match ->
            "${match.groupValues[1]} ${match.groupValues[2]}"
        }
        out = LOWER_UPPER_BOUNDARY.replace(out) { match ->
            "${match.groupValues[1]} ${match.groupValues[2]}"
        }
        return out
    }

    /**
     * Runs the dynamic normalizer. Units and versions are expanded before
     * camelCase splitting so tokens like `24kHz` survive intact.
     */
    fun normalize(
        text: String,
        options: LexiconNormalizationOptions = LexiconNormalizationOptions(),
    ): String {
        if (text.isEmpty()) return ""
        var out = text
        if (options.expandUnits) out = expandUnits(out)
        if (options.splitCamelCase) out = splitCamelCase(out)
        if (options.expandVersions) out = expandVersions(out)
        if (options.collapseWhitespace) out = collapseWhitespace(out)
        return out
    }

    /** Alias for [normalize]. */
    fun expand(
        text: String,
        options: LexiconNormalizationOptions = LexiconNormalizationOptions(),
    ): String = normalize(text, options)
}

/**
 * Custom pronunciation lexicon, acronym expander and tech/XR phonetic dictionary
 * for NeuTTS Mini 1.
 *
 * ### Matching semantics
 * - Rules are applied **longest-match-first** at each word boundary, so
 *   `Micro-OLED` beats `OLED`, `HDR10` beats `HDR`, and `Wi-Fi 7` beats `Wi-Fi`.
 * - Boundaries require the characters immediately before and after a term to be
 *   non-word characters (anything other than a letter, digit or `_`). Substrings
 *   inside unrelated words are never rewritten (`FOV90`, `16DoF`, `XREALity`).
 * - Matching is greedy left-to-right; the replacement text of a rule is never
 *   re-scanned by the lexicon, the dynamic normalizer or camelCase splitting.
 *
 * ### Ordering
 * Candidates matching the requested language (`"*"`, base locale and exact locale)
 * are ranked by:
 * 1. User entries before built-ins (user overrides always win).
 * 2. Higher [PronunciationEntry.priority].
 * 3. More specific locale scope: exact (`"en-GB"`) > base (`"en"`) > global (`"*"`).
 * 4. Case-sensitive rules before case-insensitive ones.
 * 5. Insertion order for deterministic ties.
 *
 * ### Thread safety
 * All reads and mutations are guarded by an internal monitor; compiled lookup
 * tables are cached per language and invalidated on every mutation.
 */
class NeuTtsPronunciationLexicon(
    initialUserEntries: List<PronunciationEntry> = emptyList(),
    builtInEntries: List<PronunciationEntry> = NeuTtsBuiltInLexicon.entries,
) {

    private val lock = Any()
    private val userEntries = ArrayList<PronunciationEntry>()
    private val builtInEntries: List<PronunciationEntry> = builtInEntries.mapNotNull { entry ->
        if (validateEntry(entry) != null) return@mapNotNull null
        entry.copy(
            term = entry.term.trim(),
            pronunciation = entry.pronunciation.trim(),
            language = normalizeLanguageScope(entry.language),
            builtIn = true,
        )
    }
    private val compiledCache = HashMap<String, CompiledLexicon>()

    init {
        for (entry in initialUserEntries) {
            if (validateEntry(entry) != null) continue
            val normalized = normalizeUserEntry(entry)
            userEntries.removeAll { sameIdentity(it, normalized) }
            userEntries.add(normalized)
        }
    }

    /** Number of curated built-in entries available to this lexicon. */
    val builtInCount: Int get() = builtInEntries.size

    /** Number of user-authored entries currently stored. */
    val userEntryCount: Int get() = synchronized(lock) { userEntries.size }

    // ------------------------------------------------------------------ CRUD

    /**
     * Adds a user-authored rule. User entries always outrank built-ins.
     *
     * @param replaceExisting when true, an existing user entry with the same
     *   identity (same language + term ignoring case) is replaced instead of
     *   returning [LexiconAddResult.Conflicted].
     * @return [LexiconAddResult.Added] (with [LexiconAddResult.Added.overrodeBuiltIn]
     *   when shadowing a built-in), [LexiconAddResult.Replaced],
     *   [LexiconAddResult.Conflicted] or [LexiconAddResult.Invalid].
     */
    fun addEntry(
        term: String,
        pronunciation: String,
        language: String = PronunciationEntry.GLOBAL_LANGUAGE,
        caseSensitive: Boolean = false,
        priority: Int = 0,
        notes: String = "",
        replaceExisting: Boolean = false,
    ): LexiconAddResult = addEntry(
        PronunciationEntry(
            term = term,
            pronunciation = pronunciation,
            language = language,
            caseSensitive = caseSensitive,
            priority = priority,
            builtIn = false,
            notes = notes,
        ),
        replaceExisting = replaceExisting,
    )

    /** Adds [entry] as a user rule (the [PronunciationEntry.builtIn] flag is forced to false). */
    fun addEntry(entry: PronunciationEntry, replaceExisting: Boolean = false): LexiconAddResult {
        val problem = validateEntry(entry)
        if (problem != null) return LexiconAddResult.Invalid(problem)
        val normalized = normalizeUserEntry(entry)
        synchronized(lock) {
            val existingUser = userEntries.firstOrNull { sameIdentity(it, normalized) }
            val conflicts = conflictsForLocked(normalized)
            val hardConflict = conflicts.firstOrNull {
                it.kind == LexiconConflictKind.DUPLICATE_USER_ENTRY ||
                    it.kind == LexiconConflictKind.CASE_INSENSITIVE_SHADOW
            }
            if (existingUser != null) {
                if (!replaceExisting) {
                    return LexiconAddResult.Conflicted(hardConflict ?: buildUserConflict(existingUser, normalized))
                }
                userEntries.removeAll { sameIdentity(it, normalized) }
                userEntries.add(normalized)
                invalidateCacheLocked()
                return LexiconAddResult.Replaced(existingUser, normalized)
            }
            if (hardConflict != null) {
                // Defensive: identity lookup and conflict scan should always agree.
                return LexiconAddResult.Conflicted(hardConflict)
            }
            userEntries.add(normalized)
            invalidateCacheLocked()
            val overrodeBuiltIn = conflicts.any { it.kind == LexiconConflictKind.BUILT_IN_OVERRIDE }
            return LexiconAddResult.Added(normalized, overrodeBuiltIn)
        }
    }

    /**
     * Removes the user entry for [term] in [language] (case-insensitive term
     * match). Built-in entries cannot be removed and return false.
     */
    fun removeEntry(term: String, language: String = PronunciationEntry.GLOBAL_LANGUAGE): Boolean {
        val key = term.trim()
        if (key.isEmpty()) return false
        val scope = normalizeLanguageScope(language)
        return synchronized(lock) {
            val removed = userEntries.removeAll {
                it.language == scope && it.term.equals(key, ignoreCase = true)
            }
            if (removed) invalidateCacheLocked()
            removed
        }
    }

    /** Removes every user-authored entry. Built-in entries are untouched. */
    fun clearUserEntries() {
        synchronized(lock) {
            if (userEntries.isNotEmpty()) {
                userEntries.clear()
                invalidateCacheLocked()
            }
        }
    }

    /**
     * Lists stored dictionary entries, user entries first.
     *
     * @param includeBuiltIns include curated built-ins.
     * @param language when non-null, only entries whose scope applies to that
     *   NeuTTS locale are returned (global `"*"`, base locale and exact locale).
     *   Rules sharing the same scope and term collapse to the winning user rule;
     *   locale variants of the same term remain listed separately.
     */
    fun listEntries(
        includeBuiltIns: Boolean = true,
        language: String? = null,
    ): List<PronunciationEntry> = synchronized(lock) {
        val chain = language?.let { queryLocaleChain(it) }
        val source = ArrayList<PronunciationEntry>(userEntries.size + builtInEntries.size)
        source.addAll(userEntries)
        if (includeBuiltIns) source.addAll(builtInEntries)

        val applicable = if (chain == null) {
            source
        } else {
            source.filter { specificityOf(it.language, chain) > 0 }
        }

        // Same scope + term (ignoring case) is one identity: user entries win.
        val winners = LinkedHashMap<String, PronunciationEntry>()
        for (entry in applicable) {
            val key = entry.language + "\u0000" + entry.term.lowercase(Locale.ROOT)
            val previous = winners[key]
            if (previous == null || compareRank(entry, previous, 1, 1) < 0) {
                winners[key] = entry
            }
        }
        winners.values.sortedWith(
            compareBy<PronunciationEntry> { it.builtIn }
                .thenByDescending { it.priority }
                .thenBy { it.term.lowercase(Locale.ROOT) }
                .thenBy { it.language },
        )
    }

    /** Returns only the user-authored entries, ordered user-first by priority then term. */
    fun listUserEntries(): List<PronunciationEntry> = synchronized(lock) {
        userEntries.sortedWith(
            compareByDescending<PronunciationEntry> { it.priority }
                .thenBy { it.term.lowercase(Locale.ROOT) }
                .thenBy { it.language },
        )
    }

    /**
     * Finds the stored rule for [term] in the exact [language] scope (`"*"` for
     * global). User entries win over built-ins. Does not apply locale fallback;
     * use [listEntries] with a language for effective resolution.
     */
    fun findEntry(term: String, language: String = PronunciationEntry.GLOBAL_LANGUAGE): PronunciationEntry? {
        val key = term.trim()
        if (key.isEmpty()) return null
        val scope = normalizeLanguageScope(language)
        return synchronized(lock) {
            userEntries.firstOrNull { it.language == scope && it.term.equals(key, ignoreCase = true) }
                ?: builtInEntries.firstOrNull { it.language == scope && it.term.equals(key, ignoreCase = true) }
        }
    }

    /**
     * Detects collisions for a prospective entry without mutating the dictionary.
     * Returns every overlapping user entry (`DUPLICATE_USER_ENTRY` /
     * `CASE_INSENSITIVE_SHADOW`) and built-in override (`BUILT_IN_OVERRIDE`).
     */
    fun conflictsFor(entry: PronunciationEntry): List<LexiconConflict> {
        if (validateEntry(entry) != null) return emptyList()
        val normalized = normalizeUserEntry(entry)
        return synchronized(lock) { conflictsForLocked(normalized) }
    }

    // -------------------------------------------------------------- tokenizer

    /**
     * Splits [text] into raw and replaced tokens using longest-match-first
     * rules for [language]. Concatenating every token's original [LexiconToken.text]
     * yields [text] losslessly; concatenating [LexiconToken.replacement] yields
     * the lexicon-only rewrite (see [replaceTerms]).
     */
    fun tokenize(text: String, language: String = "en"): List<LexiconToken> {
        if (text.isEmpty()) return emptyList()
        val compiled = compiledFor(language)
        return tokenizeInternal(text, compiled)
    }

    /** Applies only the lexicon rewrite for [language], preserving all other characters. */
    fun replaceTerms(text: String, language: String = "en"): String {
        if (text.isEmpty()) return text
        val compiled = compiledFor(language)
        val tokens = tokenizeInternal(text, compiled)
        val out = StringBuilder(text.length)
        for (token in tokens) out.append(token.replacement)
        return out.toString()
    }

    // ------------------------------------------------------------ normalizing

    /**
     * Full normalization pipeline for text handed to NeuTTS Mini 1:
     * 1. Collapse whitespace (when enabled).
     * 2. Longest-match lexicon rewrite (protected spans are not re-processed).
     * 3. Dynamic expansion of units (`120Hz` -> `120 hertz`), semantic versions
     *    (`v0.2.0` -> `version 0 point 2 point 0`) and camelCase identifiers
     *    (`BloodAura` -> `Blood Aura`) on the non-replaced spans.
     * 4. Final whitespace cleanup.
     */
    fun normalize(
        text: String,
        language: String = "en",
        options: LexiconNormalizationOptions = LexiconNormalizationOptions(),
    ): String {
        if (text.isEmpty()) return ""
        if (!options.useLexicon && !options.expandUnits && !options.expandVersions &&
            !options.splitCamelCase && !options.collapseWhitespace
        ) {
            return text
        }
        val source = if (options.collapseWhitespace) DynamicTokenNormalizer.collapseWhitespace(text) else text
        if (source.isEmpty()) return ""

        if (!options.useLexicon) {
            return DynamicTokenNormalizer.normalize(source, options)
        }

        val compiled = compiledFor(language)
        val tokens = tokenizeInternal(source, compiled)
        val segmentOptions = if (options.collapseWhitespace) {
            options.copy(collapseWhitespace = false)
        } else {
            options
        }
        val out = StringBuilder(source.length + 16)
        for (token in tokens) {
            if (token.replaced) {
                out.append(token.replacement)
            } else {
                out.append(DynamicTokenNormalizer.normalize(token.text, segmentOptions))
            }
        }
        val result = out.toString()
        return if (options.collapseWhitespace) DynamicTokenNormalizer.collapseWhitespace(result) else result
    }

    /** Alias for [normalize]. */
    fun apply(
        text: String,
        language: String = "en",
        options: LexiconNormalizationOptions = LexiconNormalizationOptions(),
    ): String = normalize(text, language, options)

    // ------------------------------------------------------------ JSON import/export

    /**
     * Exports the dictionary as JSON (`{"version":1,"entries":[...]}`).
     *
     * @param includeBuiltIns include curated built-ins in the export. Defaults
     *   to false so backups only contain the user's custom dictionary.
     * @param prettyPrint indent the JSON for human editing / storage.
     */
    fun exportJson(includeBuiltIns: Boolean = false, prettyPrint: Boolean = true): String {
        val entries = listEntries(includeBuiltIns = includeBuiltIns)
        val document = LexiconDocument(version = JSON_VERSION, entries = entries)
        val serializer = if (prettyPrint) PrettyJson else CompactJson
        return serializer.encodeToString(LexiconDocument.serializer(), document)
    }

    /**
     * Imports entries from either a [LexiconDocument] object
     * (`{"version":1,"entries":[...]}`) or a bare JSON array of entries.
     *
     * Decoding is atomic: malformed JSON or an empty document leaves the
     * dictionary untouched and reports an error. Unknown JSON fields are ignored
     * and every imported entry becomes a user entry (`builtIn = false`).
     *
     * @param replaceExisting when true, entries duplicating existing user
     *   identities replace them; when false they are rejected and reported in
     *   [LexiconImportResult.conflicts].
     */
    fun importJson(jsonText: String, replaceExisting: Boolean = false): LexiconImportResult {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) {
            return LexiconImportResult(
                added = 0,
                replaced = 0,
                rejected = 0,
                errors = listOf("JSON input is empty"),
            )
        }
        val decoded: List<PronunciationEntry> = try {
            if (trimmed.startsWith("[")) {
                LenientJson.decodeFromString(ListSerializer(PronunciationEntry.serializer()), trimmed)
            } else {
                LenientJson.decodeFromString(LexiconDocument.serializer(), trimmed).entries
            }
        } catch (t: Throwable) {
            return LexiconImportResult(
                added = 0,
                replaced = 0,
                rejected = 0,
                errors = listOf("Invalid lexicon JSON: ${t.message ?: t.javaClass.simpleName}"),
            )
        }

        var added = 0
        var replaced = 0
        var rejected = 0
        val conflicts = ArrayList<LexiconConflict>()
        val errors = ArrayList<String>()

        synchronized(lock) {
            for ((index, raw) in decoded.withIndex()) {
                val candidate = raw.copy(builtIn = false)
                val problem = validateEntry(candidate)
                if (problem != null) {
                    rejected++
                    errors.add("Entry $index: $problem")
                    continue
                }
                val normalized = normalizeUserEntry(candidate)
                val existing = userEntries.firstOrNull { sameIdentity(it, normalized) }
                if (existing != null) {
                    if (!replaceExisting) {
                        conflicts.add(buildUserConflict(existing, normalized))
                        rejected++
                        continue
                    }
                    userEntries.removeAll { sameIdentity(it, normalized) }
                    userEntries.add(normalized)
                    replaced++
                } else {
                    userEntries.add(normalized)
                    added++
                }
            }
            if (added > 0 || replaced > 0) invalidateCacheLocked()
        }

        return LexiconImportResult(
            added = added,
            replaced = replaced,
            rejected = rejected,
            conflicts = conflicts,
            errors = errors,
        )
    }

    // ---------------------------------------------------------------- internals

    private data class CompiledCandidate(
        val entry: PronunciationEntry,
        val specificity: Int,
        val order: Int,
    )

    private class CompiledLexicon(val buckets: Map<Char, List<CompiledCandidate>>)

    private fun compiledFor(language: String): CompiledLexicon {
        val chain = queryLocaleChain(language)
        val cacheKey = chain.joinToString("|")
        synchronized(lock) {
            compiledCache[cacheKey]?.let { return it }

            val candidates = ArrayList<CompiledCandidate>(userEntries.size + builtInEntries.size)
            var order = 0
            for (entry in userEntries) {
                val spec = specificityOf(entry.language, chain)
                if (spec > 0) candidates.add(CompiledCandidate(entry, spec, order++))
            }
            for (entry in builtInEntries) {
                val spec = specificityOf(entry.language, chain)
                if (spec > 0) candidates.add(CompiledCandidate(entry, spec, order++))
            }

            // Keep every candidate (including locale variants and user/build-in
            // pairs). Ranking resolves ties only when both actually match the
            // same input span, so a case-sensitive override never disables a
            // case-insensitive built-in for differently-cased text.
            val buckets = HashMap<Char, MutableList<CompiledCandidate>>()
            for (candidate in candidates) {
                val term = candidate.entry.term
                if (term.isEmpty()) continue
                val first = term.lowercase(Locale.ROOT).firstOrNull() ?: continue
                buckets.getOrPut(first) { ArrayList() }.add(candidate)
            }

            val frozen = HashMap<Char, List<CompiledCandidate>>(buckets.size)
            for ((first, list) in buckets) {
                list.sortWith(
                    compareByDescending<CompiledCandidate> { it.entry.term.length }
                        .then(CANDIDATE_RANK),
                )
                frozen[first] = list
            }
            val compiled = CompiledLexicon(frozen)
            compiledCache[cacheKey] = compiled
            return compiled
        }
    }

    private fun tokenizeInternal(text: String, compiled: CompiledLexicon): List<LexiconToken> {
        if (text.isEmpty()) return emptyList()
        if (compiled.buckets.isEmpty()) return listOf(LexiconToken(text, null))

        val tokens = ArrayList<LexiconToken>()
        val raw = StringBuilder()
        val length = text.length
        var i = 0
        while (i < length) {
            val leftBoundary = i == 0 || !isWordChar(text[i - 1])
            var matched: CompiledCandidate? = null
            if (leftBoundary) {
                val candidates = compiled.buckets[text[i].lowercaseChar()]
                if (candidates != null) {
                    for (candidate in candidates) {
                        val term = candidate.entry.term
                        val end = i + term.length
                        if (end > length) continue
                        if (end < length && isWordChar(text[end])) continue
                        val matches = if (candidate.entry.caseSensitive) {
                            text.regionMatches(i, term, 0, term.length, ignoreCase = false)
                        } else {
                            text.regionMatches(i, term, 0, term.length, ignoreCase = true)
                        }
                        if (matches) {
                            matched = candidate
                            break
                        }
                    }
                }
            }
            val hit = matched
            if (hit != null) {
                if (raw.isNotEmpty()) {
                    tokens.add(LexiconToken(raw.toString(), null))
                    raw.setLength(0)
                }
                val term = hit.entry.term
                tokens.add(LexiconToken(text.substring(i, i + term.length), hit.entry))
                i += term.length
            } else {
                raw.append(text[i])
                i++
            }
        }
        if (raw.isNotEmpty()) tokens.add(LexiconToken(raw.toString(), null))
        return tokens
    }

    private fun conflictsForLocked(incoming: PronunciationEntry): List<LexiconConflict> {
        val result = ArrayList<LexiconConflict>()
        for (existing in userEntries) {
            if (!sameIdentity(existing, incoming)) continue
            val exactDuplicate = existing.term == incoming.term &&
                existing.caseSensitive == incoming.caseSensitive
            if (exactDuplicate) {
                result.add(
                    LexiconConflict(
                        existing = existing,
                        incoming = incoming,
                        kind = LexiconConflictKind.DUPLICATE_USER_ENTRY,
                        description = "User entry '${existing.term}' already exists for '${existing.language}'.",
                    ),
                )
            } else {
                result.add(
                    LexiconConflict(
                        existing = existing,
                        incoming = incoming,
                        kind = LexiconConflictKind.CASE_INSENSITIVE_SHADOW,
                        description = "User entry '${existing.term}' (caseSensitive=${existing.caseSensitive}) " +
                            "shadows '${incoming.term}' (caseSensitive=${incoming.caseSensitive}) for '${incoming.language}'.",
                    ),
                )
            }
        }
        for (builtIn in builtInEntries) {
            if (!sameIdentity(builtIn, incoming)) continue
            result.add(
                LexiconConflict(
                    existing = builtIn,
                    incoming = incoming,
                    kind = LexiconConflictKind.BUILT_IN_OVERRIDE,
                    description = "User entry '${incoming.term}' overrides built-in '${builtIn.term}' " +
                        "('${builtIn.pronunciation}') for '${builtIn.language}'.",
                ),
            )
        }
        return result
    }

    private fun invalidateCacheLocked() {
        compiledCache.clear()
    }

    private fun buildUserConflict(existing: PronunciationEntry, incoming: PronunciationEntry): LexiconConflict {
        val exactDuplicate = existing.term == incoming.term && existing.caseSensitive == incoming.caseSensitive
        return LexiconConflict(
            existing = existing,
            incoming = incoming,
            kind = if (exactDuplicate) {
                LexiconConflictKind.DUPLICATE_USER_ENTRY
            } else {
                LexiconConflictKind.CASE_INSENSITIVE_SHADOW
            },
            description = if (exactDuplicate) {
                "User entry '${existing.term}' already exists for '${existing.language}'."
            } else {
                "User entry '${existing.term}' shadows '${incoming.term}' for '${incoming.language}'."
            },
        )
    }

    companion object {
        const val JSON_VERSION: Int = 1

        private val PrettyJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }
        private val CompactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }
        private val LenientJson = Json {
            ignoreUnknownKeys = true
            isLenient = false
            coerceInputValues = false
        }

        private val CANDIDATE_RANK: Comparator<CompiledCandidate> =
            compareBy<CompiledCandidate> { it.entry.builtIn }
                .thenByDescending { it.entry.priority }
                .thenByDescending { it.specificity }
                .thenByDescending { it.entry.caseSensitive }
                .thenBy { it.order }

        /** Ranking used to collapse same-identity entries in [listEntries]. */
        private fun compareRank(
            a: PronunciationEntry,
            b: PronunciationEntry,
            aSpec: Int,
            bSpec: Int,
        ): Int {
            if (a.builtIn != b.builtIn) return if (a.builtIn) 1 else -1
            if (a.priority != b.priority) return b.priority.compareTo(a.priority)
            if (aSpec != bSpec) return bSpec.compareTo(aSpec)
            if (a.caseSensitive != b.caseSensitive) return if (a.caseSensitive) -1 else 1
            val byTerm = a.term.lowercase(Locale.ROOT).compareTo(b.term.lowercase(Locale.ROOT))
            if (byTerm != 0) return byTerm
            return a.language.compareTo(b.language)
        }

        private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

        private fun sameIdentity(a: PronunciationEntry, b: PronunciationEntry): Boolean =
            a.language == b.language && a.term.equals(b.term, ignoreCase = true)

        /** Normalizes `"*"` or a locale code (`en_GB` -> `en-gb`, empty -> `*`). */
        internal fun normalizeLanguageScope(raw: String?): String {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty() || value == "*") return PronunciationEntry.GLOBAL_LANGUAGE
            return value.replace('_', '-').lowercase(Locale.ROOT)
        }

        /**
         * Lookup chain for a query locale: `["en-gb", "en", "*"]` for `"en-GB"`,
         * `["en", "*"]` for `"en"`, `["*"]` for `"*"` / blank.
         */
        private fun queryLocaleChain(language: String?): List<String> {
            val value = language?.trim().orEmpty().replace('_', '-').lowercase(Locale.ROOT)
            if (value.isEmpty() || value == "*") return listOf("*")
            val base = value.substringBefore('-')
            return if (base.isNotEmpty() && base != value) listOf(value, base, "*") else listOf(value, "*")
        }

        /**
         * Specificity of an entry scope for [chain]:
         * 3 = exact locale, 2 = base locale (for regional queries), 1 = global, 0 = not applicable.
         */
        private fun specificityOf(entryLanguage: String, chain: List<String>): Int {
            val scope = normalizeLanguageScope(entryLanguage)
            if (scope == "*") return if ("*" in chain) 1 else 0
            if (chain.isEmpty()) return 0
            if (chain[0] == scope) return 3
            if (chain.size >= 3 && chain[1] == scope) return 2
            return 0
        }

        private fun validateEntry(entry: PronunciationEntry): String? = when {
            entry.term.isBlank() -> "Term must not be blank."
            entry.term.trim().length > MAX_TERM_LENGTH ->
                "Term must be at most $MAX_TERM_LENGTH characters."
            entry.pronunciation.isBlank() -> "Pronunciation must not be blank."
            entry.pronunciation.trim().length > MAX_PRONUNCIATION_LENGTH ->
                "Pronunciation must be at most $MAX_PRONUNCIATION_LENGTH characters."
            else -> null
        }

        private fun normalizeUserEntry(entry: PronunciationEntry): PronunciationEntry = PronunciationEntry(
            term = entry.term.trim(),
            pronunciation = entry.pronunciation.trim(),
            language = normalizeLanguageScope(entry.language),
            caseSensitive = entry.caseSensitive,
            priority = entry.priority,
            builtIn = false,
            notes = entry.notes.trim(),
        )

        private const val MAX_TERM_LENGTH = 160
        private const val MAX_PRONUNCIATION_LENGTH = 240
    }
}
