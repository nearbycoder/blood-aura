package com.bloodaura.bloodxr

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * One compiled Blood 0.0.26 WebAssembly XR world in the v2 manifest.
 *
 * Unlike the legacy percent-based catalog, [recommendedDimming] is the integer
 * electrochromic dimming level (`0` clear .. `5` cinema blackout) applied when
 * the world boots on XREAL Aura.
 */
@Serializable
data class WorldManifestEntryV2(
    val id: String,
    val wasmFileName: String,
    val displayName: String,
    val category: String,
    val targetHz: Int,
    val recommendedDimming: Int,
    val voiceAliases: List<String> = emptyList(),
    val multiplayerCapable: Boolean = false,
    val additiveVoidVerified: Boolean = true,
) {
    init {
        require(ID_PATTERN.matches(id)) {
            "World id '$id' must match ${ID_PATTERN.pattern}"
        }
        require(WASM_FILE_PATTERN.matches(wasmFileName)) {
            "WASM file name '$wasmFileName' must be a plain .wasm file name"
        }
        require(displayName.isNotBlank()) { "World displayName must not be blank" }
        require(category.isNotBlank()) { "World category must not be blank" }
        require(targetHz in SUPPORTED_REFRESH_HZ) {
            "targetHz must be one of $SUPPORTED_REFRESH_HZ (got $targetHz)"
        }
        require(recommendedDimming in 0..5) {
            "recommendedDimming must be within 0..5 (got $recommendedDimming)"
        }
        require(voiceAliases.all { it.isNotBlank() }) {
            "voiceAliases must not contain blank entries"
        }
    }

    /** File name without the `.wasm` suffix. */
    val wasmStem: String
        get() = wasmFileName.removeSuffix(".wasm")

    /** Alias matching the legacy catalog's title field. */
    val title: String
        get() = displayName

    companion object {
        private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
        private val WASM_FILE_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}\\.wasm$")
        val SUPPORTED_REFRESH_HZ: Set<Int> = setOf(90, 120)
    }
}

/**
 * V2 manifest for the twelve compiled Blood 0.0.26 WASM worlds bundled with
 * Blood Aura: the original nine plus `aura-earth`, `aura-synth` and
 * `aura-studio3d`.
 *
 * Provides voice-friendly fuzzy lookup ([resolveWorld]), category and 120 Hz
 * filtering, and a self-contained JSON manifest codec. All embedded worlds
 * render additively into a pure black void ([WorldManifestEntryV2.additiveVoidVerified]).
 */
object BloodXrWorldManifestV2 {

    const val SCHEMA_VERSION: Int = 2
    const val WORLD_COUNT: Int = 12
    const val CATALOG_NAME: String = "blood-aura-xr"

    const val CATEGORY_SPATIAL_OS: String = "spatial_os"
    const val CATEGORY_ARCADE_ACTION: String = "arcade_action"
    const val CATEGORY_CINEMA: String = "cinema"
    const val CATEGORY_MEDITATION: String = "meditation"
    const val CATEGORY_EDUCATION: String = "education"
    const val CATEGORY_MUSIC: String = "music"
    const val CATEGORY_PRODUCTIVITY: String = "productivity"
    const val CATEGORY_TABLETOP: String = "tabletop"
    const val CATEGORY_TELEMETRY: String = "telemetry"

    /** The twelve compiled worlds in canonical launcher order. */
    val worlds: List<WorldManifestEntryV2> = listOf(
        WorldManifestEntryV2(
            id = "blood-aura",
            wasmFileName = "blood-aura.wasm",
            displayName = "Blood Aura Stage",
            category = CATEGORY_SPATIAL_OS,
            targetHz = 120,
            recommendedDimming = 1,
            voiceAliases = listOf(
                "stage",
                "aura stage",
                "blood aura",
                "blood aura stage",
                "spatial os",
                "stage home",
                "hub",
                "home",
                "workspace",
                "spatial workspace",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-pulse",
            wasmFileName = "aura-pulse.wasm",
            displayName = "Aura Pulse",
            category = CATEGORY_ARCADE_ACTION,
            targetHz = 120,
            recommendedDimming = 1,
            voiceAliases = listOf(
                "pulse",
                "aura pulse",
                "arcade",
                "arcade action",
                "shooter",
                "rail shooter",
                "action",
                "vein shot",
                "reflex",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-cinema",
            wasmFileName = "aura-cinema.wasm",
            displayName = "Aura Cinema",
            category = CATEGORY_CINEMA,
            targetHz = 90,
            recommendedDimming = 5,
            voiceAliases = listOf(
                "cinema",
                "aura cinema",
                "imax",
                "imax cinema",
                "cinema dome",
                "movie",
                "movies",
                "theater",
                "theatre",
                "film",
                "blackout theater",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-zen",
            wasmFileName = "aura-zen.wasm",
            displayName = "Aura Zen",
            category = CATEGORY_MEDITATION,
            targetHz = 90,
            recommendedDimming = 3,
            voiceAliases = listOf(
                "zen",
                "aura zen",
                "zen garden",
                "meditation",
                "meditate",
                "relax",
                "relaxation",
                "calm",
                "mindfulness",
                "breathing",
            ),
            multiplayerCapable = false,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-solar",
            wasmFileName = "aura-solar.wasm",
            displayName = "Aura Solar",
            category = CATEGORY_EDUCATION,
            targetHz = 120,
            recommendedDimming = 2,
            voiceAliases = listOf(
                "solar",
                "aura solar",
                "solar system",
                "orrery",
                "planets",
                "planetary",
                "space",
                "astronomy",
                "science",
                "orbit",
                "kepler",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-beats",
            wasmFileName = "aura-beats.wasm",
            displayName = "Aura Beats",
            category = CATEGORY_MUSIC,
            targetHz = 120,
            recommendedDimming = 2,
            voiceAliases = listOf(
                "beats",
                "aura beats",
                "beat grid",
                "beat",
                "music",
                "instrument",
                "beat sequencer",
                "sequencer",
                "drum",
                "drum machine",
                "pads",
                "step sequencer",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-whiteboard",
            wasmFileName = "aura-whiteboard.wasm",
            displayName = "Aura Whiteboard",
            category = CATEGORY_PRODUCTIVITY,
            targetHz = 120,
            recommendedDimming = 0,
            voiceAliases = listOf(
                "whiteboard",
                "aura whiteboard",
                "white board",
                "air sculpting",
                "3d sculpt",
                "draw",
                "sketch",
                "sketching",
                "productivity",
                "canvas",
                "drawing canvas",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-tabletop",
            wasmFileName = "aura-tabletop.wasm",
            displayName = "Aura Tabletop",
            category = CATEGORY_TABLETOP,
            targetHz = 90,
            recommendedDimming = 1,
            voiceAliases = listOf(
                "tabletop",
                "aura tabletop",
                "table top",
                "chess",
                "holographic chess",
                "board game",
                "board games",
                "strategy",
                "checkers",
                "chess board",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-cyberdeck",
            wasmFileName = "aura-cyberdeck.wasm",
            displayName = "Aura Cyberdeck",
            category = CATEGORY_TELEMETRY,
            targetHz = 120,
            recommendedDimming = 3,
            voiceAliases = listOf(
                "cyberdeck",
                "aura cyberdeck",
                "cyber deck",
                "deck",
                "telemetry",
                "holographic telemetry",
                "hud",
                "diagnostics",
                "console",
                "telemetry deck",
            ),
            multiplayerCapable = false,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-earth",
            wasmFileName = "aura-earth.wasm",
            displayName = "Aura Earth",
            category = CATEGORY_EDUCATION,
            targetHz = 90,
            recommendedDimming = 2,
            voiceAliases = listOf(
                "earth",
                "aura earth",
                "earth globe",
                "globe",
                "planet earth",
                "world globe",
                "3d globe",
                "geo globe",
                "holographic earth",
                "cities",
                "satellites",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-synth",
            wasmFileName = "aura-synth.wasm",
            displayName = "Aura Synth",
            category = CATEGORY_MUSIC,
            targetHz = 120,
            recommendedDimming = 2,
            voiceAliases = listOf(
                "synth",
                "aura synth",
                "modular synth",
                "modular synthesizer",
                "synthesizer",
                "synthesis",
                "patch cable",
                "rack synth",
                "synth rack",
                "spatial synth",
                "oscillator",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
        WorldManifestEntryV2(
            id = "aura-studio3d",
            wasmFileName = "aura-studio3d.wasm",
            displayName = "Aura Studio 3D",
            category = CATEGORY_PRODUCTIVITY,
            targetHz = 120,
            recommendedDimming = 0,
            voiceAliases = listOf(
                "studio 3d",
                "aura studio 3d",
                "studio3d",
                "studio",
                "voxel",
                "voxel sculptor",
                "sculptor",
                "voxel studio",
                "voxel builder",
                "voxel cad",
                "3d studio",
                "cad",
                "turntable",
                "3d modeling",
                "symmetry mirror",
            ),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        ),
    )

    /** Alias for [worlds]. */
    val entries: List<WorldManifestEntryV2>
        get() = worlds

    /** Canonical world ids in manifest order. */
    val worldIds: List<String>
        get() = worlds.map { it.id }

    /** All worlds by id, WASM file name or `.wasm` stem (case-insensitive). */
    fun all(): List<WorldManifestEntryV2> = worlds

    fun byId(id: String): WorldManifestEntryV2? {
        val key = id.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return null
        return worlds.firstOrNull {
            it.id.lowercase(Locale.ROOT) == key || it.wasmFileName.lowercase(Locale.ROOT) == key
        }
    }

    fun byWasmFileName(fileName: String): WorldManifestEntryV2? {
        val key = fileName.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return null
        return worlds.firstOrNull { it.wasmFileName.lowercase(Locale.ROOT) == key }
    }

    /** Worlds whose category matches [category] case-insensitively. */
    fun filterByCategory(category: String): List<WorldManifestEntryV2> {
        val key = category.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return emptyList()
        return worlds.filter { it.category.lowercase(Locale.ROOT) == key }
    }

    /** Alias for [filterByCategory]. */
    fun byCategory(category: String): List<WorldManifestEntryV2> = filterByCategory(category)

    /** Worlds that target an exact refresh tier (90 or 120). */
    fun filterByRefreshRate(targetHz: Int): List<WorldManifestEntryV2> =
        worlds.filter { it.targetHz == targetHz }

    /** Worlds that run at the 120 Hz fast tier. */
    fun filter120Hz(): List<WorldManifestEntryV2> = filterByRefreshRate(120)

    /** Alias for [filter120Hz]. */
    fun worldsAt120Hz(): List<WorldManifestEntryV2> = filter120Hz()

    /** Alias for [filter120Hz]. */
    fun at120Hz(): List<WorldManifestEntryV2> = filter120Hz()

    /**
     * Resolves a natural-language / voice query to the best matching world.
     *
     * Understands ids, display names, categories, voice aliases, polite command
     * prefixes ("open", "launch", "show me", ...) and small typos. Returns null
     * for blank or unmatchable queries.
     */
    fun resolveWorld(query: String): WorldManifestEntryV2? = searchWorlds(query).firstOrNull()

    /** Returns all worlds ranked by fuzzy-match score for [query]. */
    fun searchWorlds(query: String): List<WorldManifestEntryV2> {
        val raw = normalize(query)
        if (raw.isEmpty()) return emptyList()
        val stripped = stripCommandWords(raw)
        val compactStripped = stripped.replace(" ", "")
        val compactRaw = raw.replace(" ", "")
        if (compactStripped.isEmpty() && compactRaw.isEmpty()) return emptyList()

        val scored = worlds.mapNotNull { entry ->
            val best = max(
                scoreEntry(entry, stripped, compactStripped),
                scoreEntry(entry, raw, compactRaw),
            )
            if (best >= MIN_MATCH_SCORE) entry to best else null
        }
        return scored
            .sortedWith(compareByDescending<Pair<WorldManifestEntryV2, Int>> { it.second }.thenBy { orderOf(it.first) })
            .map { it.first }
    }

    /** Alias for [searchWorlds]. */
    fun search(query: String): List<WorldManifestEntryV2> = searchWorlds(query)

    /** Serializes the complete 12-world manifest as a JSON document. */
    fun exportManifestJson(pretty: Boolean = true): String {
        val root = buildJsonObject {
            put("schemaVersion", JsonPrimitive(SCHEMA_VERSION))
            put("catalog", JsonPrimitive(CATALOG_NAME))
            put("worldCount", JsonPrimitive(worlds.size))
            put(
                "worlds",
                buildJsonArray {
                    for (entry in worlds) add(entry.toJsonObject())
                },
            )
        }
        return Json { prettyPrint = pretty }.encodeToString(JsonElement.serializer(), root)
    }

    /**
     * Parses a manifest produced by [exportManifestJson] (or a compatible
     * document) and returns its world entries in document order.
     *
     * Accepts either the wrapper object with a `worlds` array or a bare JSON
     * array of entries. Throws [IllegalArgumentException] on malformed JSON,
     * unsupported schema versions or invalid entries.
     */
    fun parseManifestJson(json: String): List<WorldManifestEntryV2> {
        val root = try {
            Json.parseToJsonElement(json)
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed world manifest JSON: ${e.message}", e)
        }
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> {
                val schema = (root["schemaVersion"] as? JsonPrimitive)?.intOrNull
                if (schema != null && schema != SCHEMA_VERSION) {
                    throw IllegalArgumentException(
                        "Unsupported manifest schemaVersion $schema; expected $SCHEMA_VERSION",
                    )
                }
                root["worlds"] as? JsonArray
                    ?: throw IllegalArgumentException("Manifest is missing 'worlds' array")
            }
            else -> throw IllegalArgumentException("Manifest root must be a JSON object or array")
        }
        return array.mapIndexed { index, element -> parseEntry(element, index) }
    }

    private fun WorldManifestEntryV2.toJsonObject(): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("wasmFileName", JsonPrimitive(wasmFileName))
        put("displayName", JsonPrimitive(displayName))
        put("category", JsonPrimitive(category))
        put("targetHz", JsonPrimitive(targetHz))
        put("recommendedDimming", JsonPrimitive(recommendedDimming))
        put(
            "voiceAliases",
            buildJsonArray {
                for (alias in voiceAliases) add(JsonPrimitive(alias))
            },
        )
        put("multiplayerCapable", JsonPrimitive(multiplayerCapable))
        put("additiveVoidVerified", JsonPrimitive(additiveVoidVerified))
    }

    private fun parseEntry(element: JsonElement, index: Int): WorldManifestEntryV2 {
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("World entry $index must be a JSON object")

        fun requiredString(key: String): String {
            val primitive = obj[key] as? JsonPrimitive
            if (primitive == null || !primitive.isString) {
                throw IllegalArgumentException("World entry $index is missing string field '$key'")
            }
            return primitive.content
        }

        fun requiredInt(key: String): Int {
            val primitive = obj[key] as? JsonPrimitive
            return primitive?.intOrNull
                ?: throw IllegalArgumentException("World entry $index is missing integer field '$key'")
        }

        fun optionalBoolean(key: String, default: Boolean): Boolean {
            val primitive = obj[key] ?: return default
            if (primitive !is JsonPrimitive || primitive.isString) {
                throw IllegalArgumentException("World entry $index field '$key' must be a boolean")
            }
            return primitive.booleanOrNull
                ?: throw IllegalArgumentException("World entry $index field '$key' must be a boolean")
        }

        val aliases = when (val aliasValue = obj["voiceAliases"]) {
            null -> emptyList()
            is JsonArray -> aliasValue.mapIndexed { aliasIndex, aliasElement ->
                val primitive = aliasElement as? JsonPrimitive
                if (primitive == null || !primitive.isString) {
                    throw IllegalArgumentException(
                        "World entry $index voiceAliases[$aliasIndex] must be a string",
                    )
                }
                primitive.content
            }
            else -> throw IllegalArgumentException("World entry $index field 'voiceAliases' must be an array")
        }

        return try {
            WorldManifestEntryV2(
                id = requiredString("id"),
                wasmFileName = requiredString("wasmFileName"),
                displayName = requiredString("displayName"),
                category = requiredString("category"),
                targetHz = requiredInt("targetHz"),
                recommendedDimming = requiredInt("recommendedDimming"),
                voiceAliases = aliases,
                multiplayerCapable = optionalBoolean("multiplayerCapable", false),
                additiveVoidVerified = optionalBoolean("additiveVoidVerified", true),
            )
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("World entry $index is invalid: ${e.message}", e)
        }
    }

    private fun orderOf(entry: WorldManifestEntryV2): Int {
        val index = worlds.indexOfFirst { it.id == entry.id }
        return if (index >= 0) index else worlds.size
    }

    private fun scoreEntry(
        entry: WorldManifestEntryV2,
        query: String,
        compactQuery: String,
    ): Int {
        if (query.isEmpty()) return 0
        val candidates = ArrayList<String>(entry.voiceAliases.size + 8)
        candidates += entry.id
        candidates += entry.id.replace('-', ' ').replace('_', ' ')
        candidates += entry.wasmStem
        candidates += entry.displayName
        candidates += entry.category
        candidates += entry.category.replace('_', ' ')
        candidates += entry.voiceAliases

        var best = 0
        for (rawCandidate in candidates) {
            val candidate = normalize(rawCandidate)
            if (candidate.isEmpty()) continue
            val score = scoreCandidate(query, compactQuery, candidate)
            if (score > best) best = score
        }
        return best
    }

    private fun scoreCandidate(query: String, compactQuery: String, candidate: String): Int {
        if (query == candidate) return EXACT_MATCH_SCORE
        val compactCandidate = candidate.replace(" ", "")
        if (compactQuery == compactCandidate) return EXACT_MATCH_SCORE - 5

        var best = 0
        val queryTokens = query.split(' ')
        val candidateTokens = candidate.split(' ')

        if (candidate.startsWith(query) || candidate.endsWith(query)) {
            best = max(best, PREFIX_MATCH_SCORE + (query.length * 4).coerceAtMost(80))
        }
        if (candidate.contains(query)) {
            best = max(best, SUBSTRING_MATCH_SCORE + (query.length * 2).coerceAtMost(60))
        }
        if (query.contains(candidate) && candidate.length >= 3) {
            best = max(best, 520 + candidate.length)
        }

        val exactTokenMatches = queryTokens.count { it in candidateTokens }
        if (exactTokenMatches == queryTokens.size) {
            best = max(best, ALL_TOKENS_MATCH_SCORE + exactTokenMatches * 15)
        } else if (exactTokenMatches > 0) {
            val ratio = exactTokenMatches.toFloat() / queryTokens.size.toFloat()
            best = max(best, (PARTIAL_TOKEN_MATCH_SCORE * ratio).toInt())
        }

        // Token-level typo tolerance.
        var tokenSimilaritySum = 0f
        for (token in queryTokens) {
            var tokenBest = 0f
            for (candidateToken in candidateTokens) {
                val sim = similarity(token, candidateToken)
                if (sim > tokenBest) tokenBest = sim
            }
            tokenSimilaritySum += tokenBest
        }
        val tokenAvg = tokenSimilaritySum / queryTokens.size.toFloat()
        if (tokenAvg >= 0.62f) {
            best = max(best, (FUZZY_TOKEN_MATCH_SCORE * tokenAvg).toInt())
        }

        // Compact whole-string typo tolerance (handles "cybrdeck", "studo3d", etc.).
        val compactSimilarity = similarity(compactQuery, compactCandidate)
        if (compactSimilarity >= 0.66f) {
            best = max(best, (FUZZY_COMPACT_MATCH_SCORE * compactSimilarity).toInt())
        }
        return best
    }

    private val COMMAND_WORDS: Set<String> = setOf(
        "open",
        "launch",
        "start",
        "show",
        "switch",
        "go",
        "enter",
        "load",
        "play",
        "view",
        "jump",
        "take",
        "bring",
        "put",
        "please",
        "to",
        "me",
        "the",
        "world",
        "mode",
        "up",
        "on",
    )

    private fun stripCommandWords(normalized: String): String {
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        val kept = tokens.dropWhile { it in COMMAND_WORDS }
        return if (kept.isEmpty()) normalized else kept.joinToString(" ")
    }

    private fun normalize(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        val out = StringBuilder(lower.length)
        var pendingSpace = false
        for (ch in lower) {
            if (ch in 'a'..'z' || ch in '0'..'9') {
                if (pendingSpace && out.isNotEmpty()) out.append(' ')
                out.append(ch)
                pendingSpace = false
            } else {
                pendingSpace = true
            }
        }
        return out.toString().trim()
    }

    private fun similarity(a: String, b: String): Float {
        if (a == b) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val distance = levenshtein(a, b)
        val longest = max(a.length, b.length)
        if (longest == 0) return 1f
        return 1f - (distance.toFloat() / longest.toFloat())
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        val previous = IntArray(n + 1) { it }
        val current = IntArray(n + 1)
        for (i in 1..m) {
            current[0] = i
            val ca = a[i - 1]
            for (j in 1..n) {
                val cost = if (ca == b[j - 1]) 0 else 1
                current[j] = min(
                    min(current[j - 1] + 1, previous[j] + 1),
                    previous[j - 1] + cost,
                )
            }
            System.arraycopy(current, 0, previous, 0, n + 1)
        }
        return previous[n]
    }

    private const val EXACT_MATCH_SCORE = 1000
    private const val PREFIX_MATCH_SCORE = 700
    private const val SUBSTRING_MATCH_SCORE = 640
    private const val ALL_TOKENS_MATCH_SCORE = 740
    private const val PARTIAL_TOKEN_MATCH_SCORE = 540
    private const val FUZZY_TOKEN_MATCH_SCORE = 560
    private const val FUZZY_COMPACT_MATCH_SCORE = 620
    private const val MIN_MATCH_SCORE = 350
}
