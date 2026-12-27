package com.bloodaura.openai.perf

import com.bloodaura.openai.AuraToolDefinitions
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// ---------------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------------

/**
 * The volatile part of Blood Aura's spatial workspace that changes between
 * turns. It intentionally excludes the immutable system instructions and tool
 * schemas so those can stay in the prompt-cache prefix.
 *
 * Canonicalization ([canonical]) trims/dedupes/sorts open windows and
 * normalizes the mode so semantically identical states always hash and diff
 * the same way.
 */
@Serializable
data class PromptWorkspaceState(
    val openWindows: List<String> = emptyList(),
    val mode: String = DEFAULT_MODE,
    val dimming: Int = DEFAULT_DIMMING,
    val refreshHz: Int = DEFAULT_REFRESH_HZ,
) {
    fun canonical(): PromptWorkspaceState = copy(
        openWindows = openWindows.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .toList(),
        mode = mode.trim().lowercase(Locale.ROOT).ifEmpty { DEFAULT_MODE },
        dimming = dimming.coerceIn(MIN_DIMMING, MAX_DIMMING),
        refreshHz = if (refreshHz > 0) refreshHz else DEFAULT_REFRESH_HZ,
    )

    companion object {
        const val DEFAULT_MODE: String = "command_center"
        const val DEFAULT_DIMMING: Int = 2
        const val DEFAULT_REFRESH_HZ: Int = 90
        const val MIN_DIMMING: Int = 0
        const val MAX_DIMMING: Int = 5
    }
}

/**
 * Minimal workspace patch emitted by [WorkspaceDeltaEncoder].
 *
 * When [fullSnapshot] is true every field is populated (first turn, explicit
 * reset, or a reset back to [PromptWorkspaceState.DEFAULT_MODE]). Otherwise
 * only fields that differ from the previous workspace state are non-null.
 */
@Serializable
data class WorkspaceDelta(
    val fullSnapshot: Boolean = false,
    val openWindows: List<String>? = null,
    val mode: String? = null,
    val dimming: Int? = null,
    val refreshHz: Int? = null,
) {
    /** Names of the workspace fields carried by this delta. */
    val changedFields: Set<String>
        get() = buildSet {
            if (fullSnapshot) {
                add(FIELD_OPEN_WINDOWS)
                add(FIELD_MODE)
                add(FIELD_DIMMING)
                add(FIELD_REFRESH_HZ)
            } else {
                if (openWindows != null) add(FIELD_OPEN_WINDOWS)
                if (mode != null) add(FIELD_MODE)
                if (dimming != null) add(FIELD_DIMMING)
                if (refreshHz != null) add(FIELD_REFRESH_HZ)
            }
        }

    /** True when no field changed since the previous workspace state. */
    val isEmpty: Boolean
        get() = !fullSnapshot &&
            openWindows == null &&
            mode == null &&
            dimming == null &&
            refreshHz == null

    companion object {
        const val FIELD_OPEN_WINDOWS: String = "openWindows"
        const val FIELD_MODE: String = "mode"
        const val FIELD_DIMMING: String = "dimming"
        const val FIELD_REFRESH_HZ: String = "refreshHz"

        /** Full snapshot of [state] (canonicalized) covering every field. */
        fun fullSnapshotOf(state: PromptWorkspaceState): WorkspaceDelta {
            val normalized = state.canonical()
            return WorkspaceDelta(
                fullSnapshot = true,
                openWindows = normalized.openWindows,
                mode = normalized.mode,
                dimming = normalized.dimming,
                refreshHz = normalized.refreshHz,
            )
        }
    }
}

/**
 * Cumulative prompt-cache telemetry for one [OpenAiPromptCacheOptimizer].
 *
 * - [totalTurns]: number of optimized turns since creation / [OpenAiPromptCacheOptimizer.reset].
 * - [stablePrefixHits]: turns whose SHA-256 prefix matched the previous turn
 *   (the first turn is always a miss, so this is at most `totalTurns - 1`).
 * - [estimatedTokensSaved]: accumulated dynamic-context tokens avoided by
 *   sending deltas instead of a full workspace snapshot on every turn.
 * - [hitRatePercent]: `stablePrefixHits / totalTurns * 100` (0.0 before any turn).
 * - [lastPrefixHash]: lowercase hex SHA-256 of the last sent stable prefix.
 */
@Serializable
data class PromptCacheMetrics(
    val totalTurns: Int = 0,
    val stablePrefixHits: Int = 0,
    val estimatedTokensSaved: Int = 0,
    val hitRatePercent: Double = 0.0,
    val lastPrefixHash: String = "",
)

/**
 * One optimized prompt ready to be sent to the OpenAI Responses API.
 *
 * [stablePrefix] (immutable system instructions + canonically sorted tool
 * schemas) is placed first so OpenAI's automatic prefix cache can reuse it;
 * the compact volatile [deltaBlock] sits at the tail.
 */
@Serializable
data class PromptCacheRequest(
    val stablePrefix: String,
    val prefixHash: String,
    val workspaceDelta: WorkspaceDelta,
    val deltaBlock: String,
    val prompt: String,
    val fullSnapshotTokens: Int,
    val deltaTokens: Int,
    val prefixHit: Boolean,
) {
    /** Dynamic-context tokens saved by delta encoding this turn. */
    val tokensSaved: Int
        get() = (fullSnapshotTokens - deltaTokens).coerceAtLeast(0)

    /** Percentage reduction vs. resending the full workspace snapshot. */
    val dynamicReductionPercent: Double
        get() = if (fullSnapshotTokens <= 0) {
            0.0
        } else {
            tokensSaved.toDouble() * 100.0 / fullSnapshotTokens.toDouble()
        }
}

// ---------------------------------------------------------------------------
// Workspace delta encoder
// ---------------------------------------------------------------------------

/**
 * Stateful diff encoder for Blood Aura's volatile workspace fields
 * (open windows, mode, electrochromic dimming, refresh Hz).
 *
 * The first call after creation or [reset] emits a full snapshot, as does an
 * explicit [encode] with `forceFullSnapshot = true` or a reset of the mode back
 * to [PromptWorkspaceState.DEFAULT_MODE]. All other calls emit only the fields
 * that changed, shrinking the dynamic prompt tail substantially.
 *
 * All methods are `@Synchronized`; callers may drive it from one streaming
 * coroutine or multiple tool-result threads safely.
 */
class WorkspaceDeltaEncoder {

    private var previous: PromptWorkspaceState? = null

    /** True once a baseline snapshot has been recorded. */
    @get:Synchronized
    val hasBaseline: Boolean
        get() = previous != null

    /** Last canonical state encoded, or null before the first encode / after reset. */
    @Synchronized
    fun previousState(): PromptWorkspaceState? = previous

    /** Clears the baseline so the next [encode] produces a full snapshot. */
    @Synchronized
    fun reset() {
        previous = null
    }

    /**
     * Encodes [current] against the previous baseline. A full snapshot is
     * emitted on the first call, when [forceFullSnapshot] is true, or when the
     * workspace returns to [PromptWorkspaceState.DEFAULT_MODE].
     */
    @Synchronized
    fun encode(
        current: PromptWorkspaceState,
        forceFullSnapshot: Boolean = false,
    ): WorkspaceDelta {
        val normalized = current.canonical()
        val baseline = previous
        val modeReset = baseline != null &&
            baseline.mode != normalized.mode &&
            normalized.mode == PromptWorkspaceState.DEFAULT_MODE
        previous = normalized
        if (baseline == null || forceFullSnapshot || modeReset) {
            return WorkspaceDelta.fullSnapshotOf(normalized)
        }
        return WorkspaceDelta(
            fullSnapshot = false,
            openWindows = normalized.openWindows.takeIf { it != baseline.openWindows },
            mode = normalized.mode.takeIf { it != baseline.mode },
            dimming = normalized.dimming.takeIf { it != baseline.dimming },
            refreshHz = normalized.refreshHz.takeIf { it != baseline.refreshHz },
        )
    }

    /** Convenience: [encode] followed by [render]. */
    @Synchronized
    fun encodeBlock(
        current: PromptWorkspaceState,
        forceFullSnapshot: Boolean = false,
    ): String = render(encode(current, forceFullSnapshot))

    companion object {
        /** Renders [delta] as a compact, key-sorted JSON prompt block. */
        fun render(delta: WorkspaceDelta): String {
            val body = buildJsonObject {
                delta.dimming?.let { put(WorkspaceDelta.FIELD_DIMMING, it) }
                delta.mode?.let { put(WorkspaceDelta.FIELD_MODE, it) }
                delta.openWindows?.let { windows ->
                    put(
                        WorkspaceDelta.FIELD_OPEN_WINDOWS,
                        JsonArray(windows.map { JsonPrimitive(it) }),
                    )
                }
                delta.refreshHz?.let { put(WorkspaceDelta.FIELD_REFRESH_HZ, it) }
            }.toString()
            return if (delta.fullSnapshot) {
                "<workspace_snapshot>$body</workspace_snapshot>"
            } else {
                "<workspace_delta>$body</workspace_delta>"
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Prompt cache optimizer
// ---------------------------------------------------------------------------

/**
 * Maximizes OpenAI Responses API prompt-cache hit rates for Blood Aura.
 *
 * Prompt layout:
 *  1. **Stable prefix (first, byte-identical across turns):** immutable system
 *     instructions + all Aura tool schemas canonically sorted by tool name
 *     (JSON keys recursively sorted, numbers normalized). The prefix's SHA-256
 *     fingerprint is tracked across consecutive turns.
 *  2. **Volatile tail (last):** compact [WorkspaceDeltaEncoder] output carrying
 *     only changed workspace fields, or a full snapshot on first turn/reset.
 *
 * Because only the tail changes, OpenAI's automatic prompt caching can reuse
 * the prefix token-by-token while dynamic workspace tokens drop by 50-80% on
 * typical single-field mutations.
 */
class OpenAiPromptCacheOptimizer(
    systemInstructions: String = AuraToolDefinitions.systemPrompt(),
    toolSchemas: JsonArray = AuraToolDefinitions.toolsJson(),
) {
    private val canonicalToolSchemas: JsonArray = canonicalizeToolSchemas(toolSchemas)
    private val stablePrefix: String
    private val prefixHash: String
    private val encoder = WorkspaceDeltaEncoder()

    private var lastPrefixHash: String? = null
    private var totalTurns: Int = 0
    private var stablePrefixHits: Int = 0
    private var estimatedTokensSaved: Int = 0

    init {
        require(systemInstructions.isNotBlank()) {
            "systemInstructions must not be blank"
        }
        stablePrefix = buildStablePrefixFromCanonical(systemInstructions, canonicalToolSchemas)
        prefixHash = sha256Hex(stablePrefix)
    }

    /** Immutable, canonically ordered system + tools prefix placed first in every prompt. */
    val stablePrefixText: String
        get() = stablePrefix

    /** Lowercase hex SHA-256 of [stablePrefixText]. */
    val prefixFingerprint: String
        get() = prefixHash

    /** Number of canonicalized tool schemas embedded in the stable prefix. */
    val toolCount: Int
        get() = canonicalToolSchemas.size

    /**
     * Optimizes one turn for [workspace]. The returned request hashes only the
     * immutable prefix; the workspace state is rendered into a minimal delta
     * block at the tail.
     */
    @Synchronized
    fun optimize(
        workspace: PromptWorkspaceState,
        forceFullSnapshot: Boolean = false,
    ): PromptCacheRequest {
        val normalized = workspace.canonical()
        val delta = encoder.encode(normalized, forceFullSnapshot)
        val deltaBlock = WorkspaceDeltaEncoder.render(delta)
        val fullSnapshotBlock = WorkspaceDeltaEncoder.render(WorkspaceDelta.fullSnapshotOf(normalized))
        val fullSnapshotTokens = TokenBudgetEstimator.estimateText(fullSnapshotBlock)
        val deltaTokens = TokenBudgetEstimator.estimateText(deltaBlock)
        val prefixHit = lastPrefixHash == prefixHash

        totalTurns++
        if (prefixHit) stablePrefixHits++
        estimatedTokensSaved += (fullSnapshotTokens - deltaTokens).coerceAtLeast(0)
        lastPrefixHash = prefixHash

        return PromptCacheRequest(
            stablePrefix = stablePrefix,
            prefixHash = prefixHash,
            workspaceDelta = delta,
            deltaBlock = deltaBlock,
            prompt = "$stablePrefix\n\n$deltaBlock",
            fullSnapshotTokens = fullSnapshotTokens,
            deltaTokens = deltaTokens,
            prefixHit = prefixHit,
        )
    }

    /** Snapshot of cumulative cache-hit and token-savings telemetry. */
    @Synchronized
    fun metrics(): PromptCacheMetrics = PromptCacheMetrics(
        totalTurns = totalTurns,
        stablePrefixHits = stablePrefixHits,
        estimatedTokensSaved = estimatedTokensSaved,
        hitRatePercent = if (totalTurns == 0) {
            0.0
        } else {
            stablePrefixHits.toDouble() * 100.0 / totalTurns.toDouble()
        },
        lastPrefixHash = lastPrefixHash.orEmpty(),
    )

    /**
     * Full reset (barge-in / new conversation): clears the workspace baseline,
     * prefix-hit tracking, and cumulative metrics.
     */
    @Synchronized
    fun reset() {
        encoder.reset()
        lastPrefixHash = null
        totalTurns = 0
        stablePrefixHits = 0
        estimatedTokensSaved = 0
    }

    /**
     * Resets only the workspace delta baseline so the next [optimize] sends a
     * full workspace snapshot, while preserving cumulative metrics.
     */
    @Synchronized
    fun resetWorkspaceBaseline() {
        encoder.reset()
    }

    companion object {
        /**
         * Canonically orders tool schemas by normalized tool name and
         * recursively sorts each schema's JSON object keys, making the prefix
         * independent of input ordering and JSON formatting.
         */
        fun canonicalizeToolSchemas(toolSchemas: JsonArray): JsonArray {
            if (toolSchemas.isEmpty()) return JsonArray(emptyList())
            val keyed: List<Triple<String, String, JsonElement>> = toolSchemas.map { element ->
                val canonicalJson = ToolCallDeduplicator.canonicalArguments(element.toString())
                val name = ((element as? JsonObject)?.get("name") as? JsonPrimitive)
                    ?.contentOrNull
                    ?.trim()
                    ?.lowercase(Locale.ROOT)
                    .orEmpty()
                Triple(name, canonicalJson, Json.parseToJsonElement(canonicalJson))
            }.sortedWith(compareBy({ it.first }, { it.second }))
            return JsonArray(keyed.map { it.third })
        }

        /**
         * Builds the stable prompt prefix: normalized system instructions
         * followed by the canonical tool-schema array.
         */
        fun buildStablePrefix(systemInstructions: String, toolSchemas: JsonArray): String =
            buildStablePrefixFromCanonical(
                systemInstructions = systemInstructions,
                canonicalToolSchemas = canonicalizeToolSchemas(toolSchemas),
            )

        private fun buildStablePrefixFromCanonical(
            systemInstructions: String,
            canonicalToolSchemas: JsonArray,
        ): String {
            val normalizedSystem = systemInstructions
                .trim()
                .replace("\r\n", "\n")
                .replace('\r', '\n')
            return buildString {
                append("<aura_system_instructions>\n")
                append(normalizedSystem)
                append("\n</aura_system_instructions>\n<aura_tools>\n")
                append(canonicalToolSchemas.toString())
                append("\n</aura_tools>")
            }
        }

        /** Lowercase hex SHA-256 of the UTF-8 bytes of [text]. */
        fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
            val hex = "0123456789abcdef"
            val out = CharArray(digest.size * 2)
            for (index in digest.indices) {
                val value = digest[index].toInt() and 0xFF
                out[index * 2] = hex[value ushr 4]
                out[index * 2 + 1] = hex[value and 0x0F]
            }
            return String(out)
        }
    }
}
