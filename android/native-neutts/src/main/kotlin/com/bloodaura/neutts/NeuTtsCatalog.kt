package com.bloodaura.neutts

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * A spoken language supported by NeuTTS Mini 1.
 *
 * @param code ISO 639-1 code used by the native engine (or `en-GB` for British number/date reading).
 * @param baseCode ISO 639-1 base code used for matching voices.
 * @param defaultVoiceId First stock voice listed by Neuphonic for this language.
 * @param needsJapaneseDictionary Japanese text normalisation requires the `japanese/` dictionary folder.
 */
data class NeuTtsLanguage(
    val code: String,
    val baseCode: String,
    val displayName: String,
    val nativeName: String,
    val defaultVoiceId: String,
    val needsJapaneseDictionary: Boolean = false,
) {
    val flag: String
        get() = when (baseCode) {
            "en" -> "\uD83C\uDDEC\uD83C\uDDE7"
            "de" -> "\uD83C\uDDE9\uD83C\uDDEA"
            "es" -> "\uD83C\uDDEA\uD83C\uDDF8"
            "fr" -> "\uD83C\uDDEB\uD83C\uDDF7"
            "it" -> "\uD83C\uDDEE\uD83C\uDDF9"
            "ja" -> "\uD83C\uDDEF\uD83C\uDDF5"
            "ko" -> "\uD83C\uDDF0\uD83C\uDDF7"
            "pt" -> "\uD83C\uDDF5\uD83C\uDDF9"
            "zh" -> "\uD83C\uDDE8\uD83C\uDDF3"
            else -> "\uD83C\uDF10"
        }
}

/**
 * A built-in or cloned NeuTTS Mini 1 voice.
 *
 * @param transcript Exact words spoken in the `.mtv` reference recording (required by `neutts_voice_open`).
 * @param fileName `.mtv` file name on disk.
 */
data class NeuTtsVoice(
    val id: String,
    val displayName: String,
    val language: String,
    val gender: String,
    val transcript: String,
    val fileName: String,
    val description: String,
    val isCloned: Boolean = false,
    val createdAtEpochMs: Long = 0L,
) {
    val isFemale: Boolean get() = gender.equals("female", ignoreCase = true)
}

@Serializable
data class NeuTtsClonedVoiceMeta(
    val id: String,
    val displayName: String,
    val language: String,
    val transcript: String,
    val createdAtEpochMs: Long,
    val fileName: String,
)

/**
 * Complete NeuTTS Mini 1 catalogue: 9 languages (plus en-GB) and all 22 stock voices
 * from github.com/neuphonic/neutts (neutts/voices/voices.json + VOICES.md), plus
 * helpers for cloned voices stored as `.mtv` + `.meta.json` sidecars.
 */
object NeuTtsCatalog {

    const val HF_REPO_ID = "neuphonic/neutts-mini-1"
    const val HF_REVISION = "main"
    const val HF_RESOLVE_BASE = "https://huggingface.co/$HF_REPO_ID/resolve/$HF_REVISION"

    const val FILE_BACKBONE = "neutts-backbone-q8_0.gguf"
    const val FILE_DECODER = "neutts-decoder-q8_0.gguf"
    const val FILE_VOICE_ENCODER = "neutts-voice-encoder-q8_0.gguf"
    const val FILE_SHA256SUMS = "SHA256SUMS"
    const val ASSET_DATA_DIR = "neutts-data"
    const val ASSET_JAPANESE_DIR = "japanese"

    /** Stock `.mtv` voices live in the public GitHub repository, not the gated HF repo. */
    const val VOICE_DOWNLOAD_BASE = "https://raw.githubusercontent.com/neuphonic/neutts/508ae30ef672c0c523365d1671fbbd29851ada4d/neutts/voices"

    /** Approximate sizes (bytes) for progress planning; real Content-Length is used as soon as it is known. */
    const val APPROX_BACKBONE_BYTES = 54_083_840L
    const val APPROX_DECODER_BYTES = 24_452_704L
    const val APPROX_ENCODER_BYTES = 49_207_712L
    const val APPROX_VOICE_BYTES = 92_000L
    const val APPROX_JAPANESE_BYTES = 108_000_000L

    val JAPANESE_DICTIONARY_FILES: List<String> = listOf(
        "char.bin",
        "matrix.bin",
        "sys.dic",
        "unk.dic",
        "left-id.def",
        "right-id.def",
        "pos-id.def",
        "rewrite.def",
        "COPYING",
    )

    val languages: List<NeuTtsLanguage> = listOf(
        NeuTtsLanguage("en", "en", "English (US)", "English", "amelia"),
        NeuTtsLanguage("en-GB", "en", "English (UK)", "English (UK)", "amelia"),
        NeuTtsLanguage("de", "de", "German", "Deutsch", "jonas"),
        NeuTtsLanguage("es", "es", "Spanish", "Espa\u00f1ol", "lucia"),
        NeuTtsLanguage("fr", "fr", "French", "Fran\u00e7ais", "camille"),
        NeuTtsLanguage("it", "it", "Italian", "Italiano", "giulia"),
        NeuTtsLanguage("ja", "ja", "Japanese", "\u65e5\u672c\u8a9e", "haruka", needsJapaneseDictionary = true),
        NeuTtsLanguage("ko", "ko", "Korean", "\ud55c\uad6d\uc5b4", "minji"),
        NeuTtsLanguage("pt", "pt", "Portuguese", "Portugu\u00eas", "rafael"),
        NeuTtsLanguage("zh", "zh", "Chinese", "\u4e2d\u6587", "wei"),
    )

    val voices: List<NeuTtsVoice> = listOf(
        NeuTtsVoice("amelia", "Amelia", "en", "female", "It is part of the National Underground Railroad Network", "amelia.mtv", "Warm American female narrator"),
        NeuTtsVoice("oscar", "Oscar", "en", "male", "Bitcoin mining can be done with graphics cards", "oscar.mtv", "Calm American male narrator"),
        NeuTtsVoice("jonas", "Jonas", "de", "male", "jeden, vom K\u00f6nig bis zum einfachen B\u00fcrger.", "jonas.mtv", "Clear German male voice"),
        NeuTtsVoice("lena", "Lena", "de", "female", "Partikeln \u2013 Neutronen und Protonen.", "lena.mtv", "Bright German female voice"),
        NeuTtsVoice("felix", "Felix", "de", "male", "Man darf gespannt sein, was aus der Tastatur werden wird, wenn etwas", "felix.mtv", "Conversational German male voice"),
        NeuTtsVoice("lucia", "Luc\u00eda", "es", "female", "en las aves que todav\u00eda las asemejan a los dinosaurios.", "lucia.mtv", "Expressive Spanish female voice"),
        NeuTtsVoice("carmen", "Carmen", "es", "female", "Un ejemplo es visitar, tomar fotograf\u00edas", "carmen.mtv", "Natural Spanish female voice"),
        NeuTtsVoice("diego", "Diego", "es", "male", "Sus adeptos se proponen adoptar ciertas formas de vida", "diego.mtv", "Steady Spanish male voice"),
        NeuTtsVoice("camille", "Camille", "fr", "female", "Il peut \u00eatre tir\u00e9 en fil fin, qui peut \u00eatre tordu", "camille.mtv", "Soft French female voice"),
        NeuTtsVoice("chloe", "Chlo\u00e9", "fr", "female", "Il peut \u00eatre tir\u00e9 en fil fin, qui peut \u00eatre tordu et tress\u00e9.", "chloe.mtv", "Lively French female voice"),
        NeuTtsVoice("louis", "Louis", "fr", "male", "tr\u00e8s vivante des penchants spirituels de Muhammad.", "louis.mtv", "Mellow French male voice"),
        NeuTtsVoice("giulia", "Giulia", "it", "female", "Il termine acaro \u00e8 usato formalmente dagli entomologi", "giulia.mtv", "Clear Italian female voice"),
        NeuTtsVoice("marco", "Marco", "it", "male", "gli studenti possono accedere alle informazioni in qualsiasi momento.", "marco.mtv", "Friendly Italian male voice"),
        NeuTtsVoice("haruka", "Haruka", "ja", "female", "\u3053\u306e\u5171\u9cf4\u3067\u306f\u3001\u78c1\u5834\u3068\u96fb\u6ce2\u306e\u4f5c\u7528\u3067", "haruka.mtv", "Gentle Japanese female voice"),
        NeuTtsVoice("kenji", "Kenji", "ja", "male", "\u6606\u866b\u3068\u3044\u3046\u547c\u79f0\u3092\u6b63\u5f0f\u306a\u610f\u5473\u3067\u4f7f\u7528\u3057\u3066\u3044\u307e\u3059\u3002", "kenji.mtv", "Calm Japanese male voice"),
        NeuTtsVoice("minji", "Minji", "ko", "female", "\uc7a0\uc218\ud568\uc740 \ubb3c\ubc11\uc5d0\uc11c \uc6c0\uc9c1\uc774\ub3c4\ub85d \uc124\uacc4\ub41c \ubc30\uc774\uba70,", "minji.mtv", "Bright Korean female voice"),
        NeuTtsVoice("junho", "Junho", "ko", "male", "\uc774\uc2ed \uc138\uae30\uc758 \uc5f0\uad6c\uc5d0 \ub530\ub974\uba74 \uc228\uaca8\uc9c0\uac70\ub098 \ub098\ud0c0\ub098\ub294 \ub450 \uac00\uc9c0 \uc720\uc804\uc801", "junho.mtv", "Warm Korean male voice"),
        NeuTtsVoice("rafael", "Rafael", "pt", "male", "quil\u00f4metros de espessura no lado vis\u00edvel", "rafael.mtv", "Clear Brazilian Portuguese male voice"),
        NeuTtsVoice("beatriz", "Beatriz", "pt", "female", "pode decidir que criar um beb\u00ea n\u00e3o \u00e9 do interesse deles,", "beatriz.mtv", "Natural Brazilian Portuguese female voice"),
        NeuTtsVoice("wei", "Wei", "zh", "male", "\u539f\u5b50\u5982\u6b64\u5fae\u5c0f,\u4ee5\u81f3\u4e8e\u8fd9\u53e5\u8bdd\u672b\u5c3e\u7684\u53e5\u53f7\u5904\u53ef\u4ee5", "wei.mtv", "Clear Mandarin male voice"),
        NeuTtsVoice("mei", "Mei", "zh", "female", "\u8584\u5899\u4e0d\u53ef\u80fd\u957f\u65f6\u95f4\u62b5\u6297\u5f97\u4f4f\u4e00\u6b21\u575a\u51b3\u7684", "mei.mtv", "Warm Mandarin female voice"),
        NeuTtsVoice("hao", "Hao", "zh", "male", "\u571f\u8033\u5176\u4e09\u9762\u73af\u6d77\uff1a\u897f\u9762\u662f\u7231\u7434\u6d77\uff0c\u5317\u9762\u662f\u9ed1\u6d77", "hao.mtv", "Steady Mandarin male voice"),
    )

    val voiceById: Map<String, NeuTtsVoice> = voices.associateBy { it.id }
    val languageByCode: Map<String, NeuTtsLanguage> = languages.associateBy { it.code }
    val baseLanguageCodes: List<String> = listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")

    fun voice(id: String): NeuTtsVoice? = voiceById[id.lowercase()]

    fun language(code: String): NeuTtsLanguage = languageByCode[code] ?: language("en")

    fun normalizeLanguage(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return "en"
        if (value.equals("en-GB", ignoreCase = true) || value.equals("en_GB", ignoreCase = true)) return "en-GB"
        val base = value.substringBefore('-').substringBefore('_').lowercase()
        return if (base in baseLanguageCodes) base else "en"
    }

    fun baseLanguage(code: String?): String = normalizeLanguage(code).substringBefore('-')

    fun voicesForLanguage(language: String?): List<NeuTtsVoice> {
        val base = baseLanguage(language)
        return voices.filter { it.language == base }
    }

    /** Resolves a voice id or falls back to the default stock voice for [language]. */
    fun resolveVoice(voiceId: String?, language: String?): NeuTtsVoice {
        val base = baseLanguage(language)
        val requested = voiceId?.trim()?.lowercase()
        if (!requested.isNullOrEmpty()) {
            voiceById[requested]?.let { return it }
        }
        val lang = language(base)
        return voiceById[lang.defaultVoiceId] ?: voices.first()
    }

    fun availableStockVoiceCount(): Int = voices.size
    fun supportedLanguageCount(): Int = baseLanguageCodes.size

    // ------------------------- cloned voice metadata -------------------------

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val cloneId = Regex("cloned_[a-z0-9_]+")

    fun clonedVoiceId(displayName: String, existingIds: Set<String>): String {
        val slug = displayName.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(24)
            .ifEmpty { "voice" }
        val base = "cloned_$slug"
        if (base !in existingIds) return base
        var index = 2
        while ("${base}_$index" in existingIds) index++
        return "${base}_$index"
    }

    fun parseClonedVoices(clonedDir: File): List<NeuTtsVoice> {
        val files = clonedDir.listFiles(java.io.FileFilter { f -> f.isFile && f.name.endsWith(".meta.json") }) ?: return emptyList()
        return files.mapNotNull { metaFile ->
            runCatching {
                val meta = json.decodeFromString(NeuTtsClonedVoiceMeta.serializer(), metaFile.readText())
                if (!cloneId.matches(meta.id) || metaFile.name != "${meta.id}.meta.json" ||
                    meta.fileName != "${meta.id}.mtv"
                ) return@runCatching null
                val mtv = File(clonedDir, meta.fileName)
                if (!mtv.isFile || mtv.length() == 0L) return@runCatching null
                NeuTtsVoice(
                    id = meta.id,
                    displayName = meta.displayName,
                    language = normalizeLanguage(meta.language),
                    gender = "custom",
                    transcript = meta.transcript,
                    fileName = meta.fileName,
                    description = "Local cloned voice (.mtv)",
                    isCloned = true,
                    createdAtEpochMs = meta.createdAtEpochMs,
                )
            }.getOrNull()
        }.sortedByDescending { it.createdAtEpochMs }
    }

    fun writeClonedVoiceMeta(meta: NeuTtsClonedVoiceMeta, metaFile: File) {
        metaFile.writeText(json.encodeToString(NeuTtsClonedVoiceMeta.serializer(), meta))
    }
}
