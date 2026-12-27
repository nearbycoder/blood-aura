package com.bloodaura.openai.personas

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One durable user preference or workspace fact stamped with its last update time. */
@Serializable
data class MemoryFact(
    val key: String,
    val value: String,
    val updatedAtEpochMs: Long = 0L,
)

/**
 * Serialized spatial memory state. Kept tiny and bounded so it can be persisted
 * as a single JSON file on the Aura compute puck and injected into every
 * OpenAI Subscription turn without bloating the prompt.
 */
@Serializable
data class SpatialMemoryState(
    val schemaVersion: Int = SpatialMemoryStore.SCHEMA_VERSION,
    val preferredApps: List<String> = emptyList(),
    val cinemaCurvatureDeg: Int? = null,
    /** Mode id (e.g. `imax_cinema`, `focus_pod`) -> preferred electrochromic dimming level 0..5. */
    val dimmingByMode: Map<String, Int> = emptyMap(),
    /** Custom workspace aliases, normalized lowercase, e.g. `"my coding setup"` -> snapshot name. */
    val aliases: Map<String, String> = emptyMap(),
    val facts: List<MemoryFact> = emptyList(),
    val activePersonaId: String? = null,
    val updatedAtEpochMs: Long = 0L,
)

/**
 * Persistent, JSON-serializable spatial memory store with automatic prompt
 * budget compaction.
 *
 * The store tracks the user's preferred apps, favorite cinema curvature,
 * dimming habits, named workspace aliases, and free-form facts. Every mutation
 * re-normalizes and bounds the state, and [promptContext] greedily packs the
 * highest-value entries into a strict character budget so the OpenAI
 * Subscription context stays fast and lean.
 */
class SpatialMemoryStore(
    initialState: SpatialMemoryState = SpatialMemoryState(),
    val promptBudgetChars: Int = DEFAULT_PROMPT_BUDGET_CHARS,
    private val maxPreferredApps: Int = DEFAULT_MAX_PREFERRED_APPS,
    private val maxAliases: Int = DEFAULT_MAX_ALIASES,
    private val maxFacts: Int = DEFAULT_MAX_FACTS,
    private val maxDimmingModes: Int = DEFAULT_MAX_DIMMING_MODES,
    private val maxValueChars: Int = DEFAULT_MAX_VALUE_CHARS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var state: SpatialMemoryState = normalizeState(initialState)

    @Synchronized
    fun snapshot(): SpatialMemoryState = state

    @Synchronized
    fun replace(newState: SpatialMemoryState) {
        state = normalizeState(newState)
    }

    @Synchronized
    fun clear() {
        state = SpatialMemoryState(updatedAtEpochMs = clock())
    }

    // ------------------------- mutations -------------------------

    /** Adds or promotes a preferred app (most-recent-first, deduplicated, bounded). */
    @Synchronized
    fun upsertPreferredApp(app: String): SpatialMemoryState {
        val cleaned = cleanText(app)
        if (cleaned.isEmpty()) return state
        val key = cleaned.lowercase()
        val updated = (listOf(cleaned) + state.preferredApps.filterNot { it.lowercase() == key })
            .take(maxPreferredApps)
        state = normalizeState(
            state.copy(
                preferredApps = updated,
                updatedAtEpochMs = clock(),
            ),
        )
        return state
    }

    @Synchronized
    fun removePreferredApp(app: String): SpatialMemoryState {
        val key = cleanText(app).lowercase()
        if (key.isEmpty()) return state
        state = state.copy(
            preferredApps = state.preferredApps.filterNot { it.lowercase() == key },
            updatedAtEpochMs = clock(),
        )
        return state
    }

    /** Stores the user's favorite IMAX cinema screen curvature in degrees (0..60). */
    @Synchronized
    fun recordCinemaCurvature(degrees: Int): SpatialMemoryState {
        state = normalizeState(
            state.copy(
                cinemaCurvatureDeg = degrees.coerceIn(0, 60),
                updatedAtEpochMs = clock(),
            ),
        )
        return state
    }

    /** Records a dimming habit for a Blood Aura mode (`imax_cinema`, `focus_pod`, ...). */
    @Synchronized
    fun recordDimmingHabit(mode: String, level: Int): SpatialMemoryState {
        val normalizedMode = normalizeMode(mode)
        if (normalizedMode.isEmpty()) return state
        val updated = LinkedHashMap(state.dimmingByMode)
        updated.remove(normalizedMode)
        updated[normalizedMode] = level.coerceIn(0, 5)
        val bounded = updated.entries.toList()
            .takeLast(maxDimmingModes.coerceAtLeast(0))
            .associate { it.key to it.value }
        state = normalizeState(
            state.copy(
                dimmingByMode = bounded,
                updatedAtEpochMs = clock(),
            ),
        )
        return state
    }

    /** Stores a named workspace alias such as `"my coding setup"` -> `"Focus Pod Coding"`. */
    @Synchronized
    fun upsertAlias(alias: String, target: String): SpatialMemoryState {
        val key = normalizeAlias(alias)
        val value = cleanText(target)
        if (key.isEmpty() || value.isEmpty()) return state
        val updated = LinkedHashMap(state.aliases)
        updated.remove(key)
        updated[key] = value
        val bounded = updated.entries.toList()
            .takeLast(maxAliases.coerceAtLeast(0))
            .associate { it.key to it.value }
        state = normalizeState(
            state.copy(
                aliases = bounded,
                updatedAtEpochMs = clock(),
            ),
        )
        return state
    }

    @Synchronized
    fun removeAlias(alias: String): SpatialMemoryState {
        val key = normalizeAlias(alias)
        if (key.isEmpty()) return state
        state = state.copy(
            aliases = state.aliases.filterKeys { it != key },
            updatedAtEpochMs = clock(),
        )
        return state
    }

    /** Upserts a free-form fact; most-recent-first, deduplicated by key, bounded. */
    @Synchronized
    fun upsertFact(key: String, value: String): SpatialMemoryState {
        val normalizedKey = normalizeAlias(key)
        val cleanedValue = cleanText(value)
        if (normalizedKey.isEmpty() || cleanedValue.isEmpty()) return state
        val fact = MemoryFact(normalizedKey, cleanedValue, clock())
        val updated = (listOf(fact) + state.facts.filterNot { it.key == normalizedKey })
            .take(maxFacts.coerceAtLeast(0))
        state = normalizeState(
            state.copy(
                facts = updated,
                updatedAtEpochMs = clock(),
            ),
        )
        return state
    }

    @Synchronized
    fun setActivePersona(personaId: String): SpatialMemoryState {
        val resolved = AuraPersonaCatalog.persona(personaId).id
        state = state.copy(activePersonaId = resolved, updatedAtEpochMs = clock())
        return state
    }

    // ------------------------- recall -------------------------

    @Synchronized
    fun recallAlias(alias: String): String? {
        val key = normalizeAlias(alias)
        if (key.isEmpty()) return null
        state.aliases[key]?.let { return it }
        // Partial recall: query contained in a single alias, or a single alias contained in query.
        val containsQuery = state.aliases.filterKeys { it.contains(key) || key.contains(it) }
        return if (containsQuery.size == 1) containsQuery.values.first() else null
    }

    @Synchronized
    fun recallFact(key: String): String? {
        val normalizedKey = normalizeAlias(key)
        if (normalizedKey.isEmpty()) return null
        return state.facts.firstOrNull { it.key == normalizedKey }?.value
    }

    @Synchronized
    fun dimmingFor(mode: String): Int? = state.dimmingByMode[normalizeMode(mode)]

    @Synchronized
    fun hasPreferredApp(app: String): Boolean {
        val key = cleanText(app).lowercase()
        return key.isNotEmpty() && state.preferredApps.any { it.lowercase() == key }
    }

    // ------------------------- compaction -------------------------

    /** Explicitly prunes/normalizes stored state back within configured bounds. */
    @Synchronized
    fun compact(): SpatialMemoryState {
        state = normalizeState(state)
        return state
    }

    /**
     * Formats memory into a compact multi-line block that strictly fits within
     * [maxChars] (defaults to [promptBudgetChars]). Highest-value durable prefs
     * and custom workspace aliases are emitted first; lower-priority facts are
     * dropped deterministically when the budget is exhausted.
     */
    @Synchronized
    fun promptContext(maxChars: Int = promptBudgetChars): String {
        val budget = maxChars.coerceAtLeast(0)
        if (budget == 0) return ""
        val compacted = normalizeState(state)
        val candidates = buildList {
            compacted.aliases.forEach { (alias, target) ->
                add("Alias \"$alias\" -> $target")
            }
            if (compacted.preferredApps.isNotEmpty()) {
                add("Preferred apps: ${compacted.preferredApps.joinToString(", ")}")
            }
            compacted.cinemaCurvatureDeg?.let { add("Favorite cinema curvature: ${it}deg") }
            if (compacted.dimmingByMode.isNotEmpty()) {
                add(
                    "Dimming habits: " + compacted.dimmingByMode.entries.joinToString(", ") {
                        "${it.key}=${it.value}"
                    },
                )
            }
            compacted.facts.forEach { fact ->
                add("Fact ${fact.key}: ${fact.value}")
            }
        }
        val emitted = mutableListOf<String>()
        for (line in candidates) {
            val candidate = (emitted + line).joinToString("\n")
            if (candidate.length <= budget) {
                emitted += line
            }
        }
        return emitted.joinToString("\n")
    }

    // ------------------------- persistence -------------------------

    fun toJson(prettyPrint: Boolean = false): String {
        val formatter = if (prettyPrint) prettyJson else compactJson
        return formatter.encodeToString(SpatialMemoryState.serializer(), snapshot())
    }

    fun saveToFile(file: File) {
        file.parentFile?.mkdirs()
        file.writeText(toJson(prettyPrint = true))
    }

    private fun normalizeState(input: SpatialMemoryState): SpatialMemoryState {
        val preferredApps = input.preferredApps
            .map { cleanText(it) }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .take(maxPreferredApps.coerceAtLeast(0))
        val aliases = LinkedHashMap<String, String>()
        input.aliases.forEach { (rawAlias, rawTarget) ->
            val alias = normalizeAlias(rawAlias)
            val target = cleanText(rawTarget)
            if (alias.isNotEmpty() && target.isNotEmpty()) aliases[alias] = target
        }
        val boundedAliases = aliases.entries.toList()
            .takeLast(maxAliases.coerceAtLeast(0))
            .associate { it.key to it.value }
        val seenFactKeys = HashSet<String>()
        val facts = input.facts.mapNotNull { fact ->
            val key = normalizeAlias(fact.key)
            val value = cleanText(fact.value)
            if (key.isEmpty() || value.isEmpty() || !seenFactKeys.add(key)) return@mapNotNull null
            MemoryFact(key, value, fact.updatedAtEpochMs)
        }.take(maxFacts.coerceAtLeast(0))
        val dimming = input.dimmingByMode.entries.mapNotNull { (rawMode, level) ->
            val mode = normalizeMode(rawMode)
            if (mode.isEmpty()) null else mode to level.coerceIn(0, 5)
        }.toMap().entries.toList()
            .takeLast(maxDimmingModes.coerceAtLeast(0))
            .associate { it.key to it.value }
        return input.copy(
            schemaVersion = SCHEMA_VERSION,
            preferredApps = preferredApps,
            cinemaCurvatureDeg = input.cinemaCurvatureDeg?.coerceIn(0, 60),
            dimmingByMode = dimming,
            aliases = boundedAliases,
            facts = facts,
            activePersonaId = input.activePersonaId?.takeIf { it.isNotBlank() },
        )
    }

    private fun cleanText(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").take(maxValueChars.coerceAtLeast(1))

    private fun normalizeAlias(raw: String): String =
        cleanText(raw).lowercase()

    private fun normalizeMode(raw: String): String =
        raw.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').take(maxValueChars.coerceAtLeast(1))

    companion object {
        const val SCHEMA_VERSION: Int = 1
        const val DEFAULT_PROMPT_BUDGET_CHARS: Int = 640
        const val DEFAULT_MAX_PREFERRED_APPS: Int = 12
        const val DEFAULT_MAX_ALIASES: Int = 16
        const val DEFAULT_MAX_FACTS: Int = 24
        const val DEFAULT_MAX_DIMMING_MODES: Int = 8
        const val DEFAULT_MAX_VALUE_CHARS: Int = 120

        private val compactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        private val prettyJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        /** Restores persisted memory; malformed/corrupt JSON safely falls back to an empty store. */
        fun fromJson(
            raw: String?,
            promptBudgetChars: Int = DEFAULT_PROMPT_BUDGET_CHARS,
            clock: () -> Long = { System.currentTimeMillis() },
        ): SpatialMemoryStore {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) {
                return SpatialMemoryStore(promptBudgetChars = promptBudgetChars, clock = clock)
            }
            val decoded = runCatching {
                compactJson.decodeFromString(SpatialMemoryState.serializer(), text)
            }.getOrNull()
            return SpatialMemoryStore(
                initialState = decoded ?: SpatialMemoryState(),
                promptBudgetChars = promptBudgetChars,
                clock = clock,
            )
        }

        fun loadFromFile(
            file: File,
            promptBudgetChars: Int = DEFAULT_PROMPT_BUDGET_CHARS,
            clock: () -> Long = { System.currentTimeMillis() },
        ): SpatialMemoryStore {
            val raw = runCatching { if (file.isFile) file.readText() else null }.getOrNull()
            return fromJson(raw, promptBudgetChars, clock)
        }
    }
}
