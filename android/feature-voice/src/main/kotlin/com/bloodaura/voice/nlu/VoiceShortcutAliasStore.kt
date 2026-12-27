package com.bloodaura.voice.nlu

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandCatalog
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.voice.macros.AuraCommandListSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.Locale
import java.util.UUID

/**
 * A user-defined spoken phrase that expands into an ordered sequence of Aura
 * protocol commands.
 *
 * [commands] are stored in exact dispatch order and are capped at
 * [VoiceShortcutAliasStore.MAX_COMMANDS_PER_SHORTCUT] (6) steps. Every step is
 * validated against the 24 canonical [AuraCommandCatalog.NAMES] before it is
 * persisted by [VoiceShortcutAliasStore].
 */
@Serializable
data class VoiceShortcutAlias(
    val id: String,
    val phrase: String,
    @Serializable(with = AuraCommandListSerializer::class)
    val commands: List<AuraCommand>,
    val spokenConfirmation: String = "",
    val usageCount: Int = 0,
    val lastUsedAtMs: Long? = null,
    val builtIn: Boolean = false,
)

/** How a spoken utterance matched a [VoiceShortcutAlias]. */
enum class ShortcutMatchKind {
    /** Matched after normalization (case, punctuation and whitespace folded). */
    EXACT,

    /** Matched within the configured Levenshtein edit tolerance. */
    FUZZY,
}

/** Result of resolving an utterance against the stored shortcut aliases. */
data class ShortcutMatch(
    val alias: VoiceShortcutAlias,
    val matchedPhrase: String,
    val kind: ShortcutMatchKind,
    val editDistance: Int,
    val score: Double,
)

/** A rejected entry produced while importing shortcut alias JSON. */
data class ShortcutImportRejection(
    val index: Int,
    val aliasId: String?,
    val reason: String,
)

/** Result of [VoiceShortcutAliasStore.importJson]. */
data class ShortcutImportResult(
    val imported: List<VoiceShortcutAlias>,
    val rejected: List<ShortcutImportRejection>,
    val error: String? = null,
) {
    val succeeded: Boolean get() = error == null
    val hasRejections: Boolean get() = rejected.isNotEmpty()
}

/** JSON document envelope used by [VoiceShortcutAliasStore.exportJson]. */
@Serializable
data class VoiceShortcutAliasDocument(
    val version: Int = VoiceShortcutAliasStore.SCHEMA_VERSION,
    val aliases: List<VoiceShortcutAlias>,
)

/**
 * Offline store for custom voice shortcut phrases ("movie night",
 * "coding bridge", "flight sleep", ...) that expand into ordered Aura protocol
 * command sequences.
 *
 * Features:
 *  - phrases are normalized (lowercase, punctuation folded, whitespace
 *    collapsed) for matching and duplicate detection;
 *  - exact normalized matching plus configurable Levenshtein fuzzy matching
 *    (default tolerance of 2 edits for noisy rooms);
 *  - a reserved wake-word collision guard so user phrases can never collide
 *    with "Hey Aura" / "Blood Aura" wake phrases;
 *  - six pre-seeded everyday shortcuts;
 *  - a per-alias usage frequency counter;
 *  - JSON export/import with per-entry validation and rejection reporting.
 *
 * All mutation and lookup operations are thread-safe.
 */
class VoiceShortcutAliasStore(
    val fuzzyMaxEdits: Int = DEFAULT_FUZZY_MAX_EDITS,
    val fuzzyMinSimilarity: Float = DEFAULT_FUZZY_MIN_SIMILARITY,
    val maxCommandsPerShortcut: Int = MAX_COMMANDS_PER_SHORTCUT,
    reservedWakePhrases: List<String> = DEFAULT_RESERVED_WAKE_PHRASES,
    seedDefaults: Boolean = true,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString().take(8) },
) {
    init {
        require(fuzzyMaxEdits in 0..MAX_FUZZY_EDITS) {
            "fuzzyMaxEdits must be in 0..$MAX_FUZZY_EDITS, got $fuzzyMaxEdits"
        }
        require(fuzzyMinSimilarity in 0f..1f) {
            "fuzzyMinSimilarity must be in 0..1, got $fuzzyMinSimilarity"
        }
        require(maxCommandsPerShortcut in 1..MAX_COMMANDS_PER_SHORTCUT) {
            "maxCommandsPerShortcut must be in 1..$MAX_COMMANDS_PER_SHORTCUT, got $maxCommandsPerShortcut"
        }
    }

    private val lock = Any()
    private val reservedWakeNormalized: List<String> = reservedWakePhrases
        .map(::normalizePhrase)
        .filter { it.isNotEmpty() }
        .distinct()

    private val aliasesList: MutableList<VoiceShortcutAlias> =
        if (seedDefaults) buildDefaultAliases().toMutableList() else mutableListOf()

    private val compactJson: Json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val prettyJson: Json = Json(from = compactJson) {
        prettyPrint = true
    }

    // ── Read access ──────────────────────────────────────────────────────────

    /** Snapshot of all aliases (built-in defaults plus user shortcuts). */
    val aliases: List<VoiceShortcutAlias>
        get() = synchronized(lock) { aliasesList.toList() }

    val size: Int get() = synchronized(lock) { aliasesList.size }

    fun listAliases(): List<VoiceShortcutAlias> = aliases

    fun getAlias(id: String): VoiceShortcutAlias? = synchronized(lock) {
        val target = id.trim()
        aliasesList.firstOrNull { it.id == target }
    }

    /** Exact normalized lookup only (no fuzzy tolerance). */
    fun findByPhrase(phrase: String): VoiceShortcutAlias? = synchronized(lock) {
        val normalized = normalizePhrase(phrase)
        if (normalized.isEmpty()) return null
        aliasesList.firstOrNull { normalizePhrase(it.phrase) == normalized }
    }

    fun usageCount(id: String): Int = getAlias(id)?.usageCount ?: 0

    /** Aliases with at least one recorded use, most frequently used first. */
    fun mostUsed(limit: Int = 5): List<VoiceShortcutAlias> = synchronized(lock) {
        if (limit <= 0) return emptyList()
        aliasesList
            .filter { it.usageCount > 0 }
            .sortedWith(
                compareByDescending<VoiceShortcutAlias> { it.usageCount }
                    .thenByDescending { it.lastUsedAtMs ?: Long.MIN_VALUE }
                    .thenBy { it.phrase },
            )
            .take(limit)
    }

    // ── CRUD ─────────────────────────────────────────────────────────────────

    fun createAlias(
        phrase: String,
        commands: List<AuraCommand>,
        spokenConfirmation: String = "",
        id: String? = null,
    ): VoiceShortcutAlias = synchronized(lock) {
        insertAliasLocked(
            VoiceShortcutAlias(
                id = id?.trim().orEmpty(),
                phrase = phrase,
                commands = commands,
                spokenConfirmation = spokenConfirmation,
            ),
        )
    }

    /** Alias for [createAlias] with a declarative name. */
    fun addAlias(
        phrase: String,
        commands: List<AuraCommand>,
        spokenConfirmation: String = "",
        id: String? = null,
    ): VoiceShortcutAlias = createAlias(phrase, commands, spokenConfirmation, id)

    /** Inserts a fully constructed alias, rejecting an existing id or phrase. */
    fun addAlias(alias: VoiceShortcutAlias): VoiceShortcutAlias = synchronized(lock) {
        insertAliasLocked(alias)
    }

    /** Updates an existing alias by id, preserving its usage statistics. */
    fun updateAlias(
        id: String,
        phrase: String,
        commands: List<AuraCommand>,
        spokenConfirmation: String = "",
    ): VoiceShortcutAlias = synchronized(lock) {
        val targetId = id.trim()
        val current = aliasesList.firstOrNull { it.id == targetId }
            ?: throw IllegalArgumentException("Unknown shortcut alias id '$targetId'")
        val candidate = validateAliasLocked(
            current.copy(
                phrase = phrase,
                commands = commands,
                spokenConfirmation = spokenConfirmation,
            ),
            current.id,
        )
        requireNoPhraseConflictLocked(candidate)
        val index = aliasesList.indexOfFirst { it.id == targetId }
        aliasesList[index] = candidate
        candidate
    }

    /** Inserts or replaces an alias by id. */
    fun upsertAlias(alias: VoiceShortcutAlias): VoiceShortcutAlias = synchronized(lock) {
        val working = aliasesList.toList()
        val requestedId = alias.id.trim()
        val resolvedId = if (requestedId.isEmpty()) {
            allocateIdLocked(alias.phrase, working)
        } else {
            requestedId
        }
        val candidate = validateAliasLocked(alias, resolvedId)
        requireNoPhraseConflictLocked(candidate)
        val index = aliasesList.indexOfFirst { it.id == candidate.id }
        if (index >= 0) {
            aliasesList[index] = candidate
        } else {
            aliasesList.add(candidate)
        }
        candidate
    }

    fun removeAlias(id: String): Boolean = synchronized(lock) {
        val target = id.trim()
        val index = aliasesList.indexOfFirst { it.id == target }
        if (index < 0) return false
        aliasesList.removeAt(index)
        true
    }

    fun clearAliases() {
        synchronized(lock) {
            aliasesList.clear()
        }
    }

    /** Removes all aliases (custom and defaults) and re-seeds the six defaults. */
    fun resetToDefaults() {
        synchronized(lock) {
            aliasesList.clear()
            aliasesList.addAll(buildDefaultAliases())
        }
    }

    /** Re-adds any missing default shortcuts without touching custom aliases. */
    fun restoreDefaultAliases(): List<VoiceShortcutAlias> = synchronized(lock) {
        val restored = mutableListOf<VoiceShortcutAlias>()
        for (default in buildDefaultAliases()) {
            val idTaken = aliasesList.any { it.id == default.id }
            val phraseTaken = aliasesList.any {
                normalizePhrase(it.phrase) == normalizePhrase(default.phrase)
            }
            if (!idTaken && !phraseTaken) {
                aliasesList.add(default)
                restored.add(default)
            }
        }
        restored
    }

    // ── Matching ─────────────────────────────────────────────────────────────

    /** Returns the single best matching alias, or `null` when nothing matches. */
    fun match(
        phrase: String,
        maxEdits: Int = fuzzyMaxEdits,
        minSimilarity: Float = fuzzyMinSimilarity,
        recordUsage: Boolean = false,
    ): ShortcutMatch? = synchronized(lock) {
        val best = matchAllLocked(
            phrase = phrase,
            maxEdits = maxEdits,
            minSimilarity = minSimilarity,
            limit = 1,
        ).firstOrNull() ?: return null
        if (!recordUsage) return best
        val index = aliasesList.indexOfFirst { it.id == best.alias.id }
        if (index < 0) return best
        val updated = aliasesList[index].copy(
            usageCount = aliasesList[index].usageCount + 1,
            lastUsedAtMs = clock(),
        )
        aliasesList[index] = updated
        best.copy(alias = updated)
    }

    /** Returns all matching aliases ordered best-first (exact, then closest fuzzy). */
    fun matchAll(
        phrase: String,
        maxEdits: Int = fuzzyMaxEdits,
        minSimilarity: Float = fuzzyMinSimilarity,
        limit: Int = Int.MAX_VALUE,
    ): List<ShortcutMatch> = synchronized(lock) {
        matchAllLocked(phrase, maxEdits, minSimilarity, limit)
    }

    /** Resolves an utterance and increments the winning alias's usage counter. */
    fun resolveAndRecordUsage(phrase: String): ShortcutMatch? =
        match(phrase, recordUsage = true)

    /** Resolves an utterance to its alias without recording usage. */
    fun resolve(phrase: String): VoiceShortcutAlias? = match(phrase)?.alias

    /** Increments the usage frequency counter for [aliasId]. */
    fun recordUsage(aliasId: String): VoiceShortcutAlias? = synchronized(lock) {
        val target = aliasId.trim()
        val index = aliasesList.indexOfFirst { it.id == target }
        if (index < 0) return null
        val updated = aliasesList[index].copy(
            usageCount = aliasesList[index].usageCount + 1,
            lastUsedAtMs = clock(),
        )
        aliasesList[index] = updated
        updated
    }

    fun resetUsageCounts() {
        synchronized(lock) {
            for (index in aliasesList.indices) {
                aliasesList[index] = aliasesList[index].copy(
                    usageCount = 0,
                    lastUsedAtMs = null,
                )
            }
        }
    }

    // ── Wake-word guard ──────────────────────────────────────────────────────

    /** True when [phrase] collides with a reserved wake phrase. */
    fun wouldCollideWithWakeWord(phrase: String): Boolean =
        isReservedWakeCollision(normalizePhrase(phrase))

    // ── JSON export / import ─────────────────────────────────────────────────

    fun exportJson(includeBuiltIns: Boolean = true, pretty: Boolean = false): String {
        val list = synchronized(lock) {
            if (includeBuiltIns) aliasesList.toList() else aliasesList.filterNot { it.builtIn }
        }
        val document = VoiceShortcutAliasDocument(
            version = SCHEMA_VERSION,
            aliases = list,
        )
        val json = if (pretty) prettyJson else compactJson
        return json.encodeToString(document)
    }

    /**
     * Imports aliases from a JSON array, a `{"aliases": [...]}` document or a
     * single alias object. Invalid entries (unknown protocol command names,
     * more than [maxCommandsPerShortcut] steps, wake-word collisions, blank
     * phrases or duplicate phrases) are rejected individually.
     */
    fun importJson(raw: String, replaceExisting: Boolean = false): ShortcutImportResult {
        val elements = try {
            parseImportElements(raw)
        } catch (t: Throwable) {
            return ShortcutImportResult(
                imported = emptyList(),
                rejected = emptyList(),
                error = t.message ?: "Invalid shortcut alias JSON",
            )
        }

        synchronized(lock) {
            val working = if (replaceExisting) mutableListOf() else aliasesList.toMutableList()
            val imported = mutableListOf<VoiceShortcutAlias>()
            val rejected = mutableListOf<ShortcutImportRejection>()

            elements.forEachIndexed { index, element ->
                val decoded = try {
                    compactJson.decodeFromJsonElement(VoiceShortcutAlias.serializer(), element)
                } catch (t: Throwable) {
                    rejected += ShortcutImportRejection(
                        index = index,
                        aliasId = extractAliasId(element),
                        reason = "Invalid alias at index $index: ${t.message ?: t::class.simpleName}",
                    )
                    return@forEachIndexed
                }

                val candidate = try {
                    val requestedId = decoded.id.trim()
                    val resolvedId = if (requestedId.isEmpty()) {
                        allocateIdLocked(decoded.phrase, working)
                    } else {
                        requestedId
                    }
                    validateAliasLocked(decoded, resolvedId)
                } catch (t: Throwable) {
                    rejected += ShortcutImportRejection(
                        index = index,
                        aliasId = decoded.id.trim().takeIf { it.isNotEmpty() },
                        reason = t.message ?: "Invalid alias",
                    )
                    return@forEachIndexed
                }

                val normalizedCandidatePhrase = normalizePhrase(candidate.phrase)
                val phraseConflict = working.any {
                    it.id != candidate.id && normalizePhrase(it.phrase) == normalizedCandidatePhrase
                }
                if (phraseConflict) {
                    rejected += ShortcutImportRejection(
                        index = index,
                        aliasId = candidate.id,
                        reason = "Shortcut phrase '${candidate.phrase}' is already defined",
                    )
                    return@forEachIndexed
                }

                val existingIndex = working.indexOfFirst { it.id == candidate.id }
                if (existingIndex >= 0) {
                    working[existingIndex] = candidate
                } else {
                    working += candidate
                }
                imported += candidate
            }

            aliasesList.clear()
            aliasesList.addAll(working)
            return ShortcutImportResult(imported = imported, rejected = rejected)
        }
    }

    fun importJsonOrThrow(raw: String, replaceExisting: Boolean = false): List<VoiceShortcutAlias> {
        val result = importJson(raw, replaceExisting)
        val error = result.error
        if (error != null) throw SerializationException(error)
        if (result.rejected.isNotEmpty()) {
            val first = result.rejected.first()
            throw SerializationException(first.reason)
        }
        return result.imported
    }

    // ── Internal validation / matching helpers ───────────────────────────────

    private fun insertAliasLocked(input: VoiceShortcutAlias): VoiceShortcutAlias {
        val working = aliasesList.toList()
        val requestedId = input.id.trim()
        val resolvedId = if (requestedId.isEmpty()) {
            allocateIdLocked(input.phrase, working)
        } else {
            requestedId
        }
        require(aliasesList.none { it.id == resolvedId }) {
            "Shortcut alias id '$resolvedId' already exists"
        }
        val candidate = validateAliasLocked(input, resolvedId)
        requireNoPhraseConflictLocked(candidate)
        aliasesList.add(candidate)
        return candidate
    }

    private fun validateAliasLocked(
        input: VoiceShortcutAlias,
        resolvedId: String,
    ): VoiceShortcutAlias {
        val id = resolvedId.trim()
        require(id.isNotEmpty()) { "Shortcut alias id must not be blank" }
        val phrase = input.phrase.trim()
        require(phrase.isNotEmpty()) { "Shortcut phrase must not be blank" }
        require(phrase.length <= MAX_PHRASE_LENGTH) {
            "Shortcut phrase must be at most $MAX_PHRASE_LENGTH characters"
        }
        val normalized = normalizePhrase(phrase)
        require(normalized.isNotEmpty()) { "Shortcut phrase must contain letters or numbers" }
        require(normalized.length >= 2) {
            "Shortcut phrase must contain at least 2 letters or numbers"
        }
        require(!isReservedWakeCollision(normalized)) {
            "Shortcut phrase '$phrase' collides with a reserved wake word"
        }
        val commands = input.commands.toList()
        require(commands.isNotEmpty()) { "Shortcut '$phrase' needs at least one command" }
        require(commands.size <= maxCommandsPerShortcut) {
            "Shortcut '$phrase' supports at most $maxCommandsPerShortcut commands, got ${commands.size}"
        }
        commands.forEachIndexed { index, command ->
            val name = command.name
            require(isCanonicalCommandName(name)) {
                "Command at index $index is not one of the 24 canonical Aura commands: '$name'"
            }
        }
        val confirmation = input.spokenConfirmation.trim()
            .ifEmpty { "Running $phrase." }
        return input.copy(
            id = id,
            phrase = phrase,
            commands = commands,
            spokenConfirmation = confirmation,
            usageCount = input.usageCount.coerceAtLeast(0),
        )
    }

    private fun requireNoPhraseConflictLocked(candidate: VoiceShortcutAlias) {
        val normalizedCandidate = normalizePhrase(candidate.phrase)
        val conflict = aliasesList.firstOrNull {
            it.id != candidate.id && normalizePhrase(it.phrase) == normalizedCandidate
        }
        require(conflict == null) {
            "Shortcut phrase '${candidate.phrase}' is already defined by '${conflict?.id}'"
        }
    }

    private fun isReservedWakeCollision(normalized: String): Boolean {
        if (normalized.isEmpty() || reservedWakeNormalized.isEmpty()) return false
        val padded = " $normalized "
        val guardEdits = minOf(fuzzyMaxEdits, 1)
        for (reserved in reservedWakeNormalized) {
            if (normalized == reserved) return true
            if (padded.contains(" $reserved ")) return true
            if (guardEdits > 0) {
                val lengthGap = normalized.length - reserved.length
                val plausibleTypo = lengthGap in -MAX_WAKE_LENGTH_GAP..MAX_WAKE_LENGTH_GAP
                if (plausibleTypo && levenshteinDistance(normalized, reserved) <= guardEdits) {
                    return true
                }
            }
        }
        return false
    }

    private fun matchAllLocked(
        phrase: String,
        maxEdits: Int,
        minSimilarity: Float,
        limit: Int,
    ): List<ShortcutMatch> {
        if (limit <= 0) return emptyList()
        val input = normalizePhrase(phrase)
        if (input.isEmpty()) return emptyList()
        val effectiveMaxEdits = maxEdits.coerceAtLeast(0)
        val effectiveMinSimilarity = minSimilarity.coerceIn(0f, 1f)
        val matches = mutableListOf<ShortcutMatch>()

        for (alias in aliasesList) {
            val candidate = normalizePhrase(alias.phrase)
            if (candidate.isEmpty()) continue
            if (input == candidate) {
                matches += ShortcutMatch(
                    alias = alias,
                    matchedPhrase = alias.phrase,
                    kind = ShortcutMatchKind.EXACT,
                    editDistance = 0,
                    score = 1.0,
                )
                continue
            }
            if (effectiveMaxEdits <= 0) continue
            val maxLength = maxOf(input.length, candidate.length)
            if (maxLength < 3) continue
            val lengthAllowedEdits = if (maxLength <= 3) minOf(effectiveMaxEdits, 1) else effectiveMaxEdits
            val distance = levenshteinDistance(input, candidate)
            if (distance > lengthAllowedEdits) continue
            val similarity = 1.0 - distance.toDouble() / maxLength.toDouble()
            if (similarity < effectiveMinSimilarity) continue
            matches += ShortcutMatch(
                alias = alias,
                matchedPhrase = alias.phrase,
                kind = ShortcutMatchKind.FUZZY,
                editDistance = distance,
                score = similarity * 0.9,
            )
        }

        return matches
            .sortedWith(
                compareBy<ShortcutMatch> { it.editDistance }
                    .thenByDescending { it.score }
                    .thenByDescending { it.alias.usageCount }
                    .thenBy { it.alias.phrase },
            )
            .take(limit)
    }

    private fun allocateIdLocked(
        phrase: String,
        working: List<VoiceShortcutAlias>,
    ): String {
        val slug = normalizePhrase(phrase)
            .replace(' ', '-')
            .take(24)
            .ifEmpty { "shortcut" }
        val base = "shortcut-$slug"
        var attempt = 0
        while (attempt < 10_000) {
            val token = idGenerator().trim()
            val candidate = when {
                token.isNotEmpty() && attempt == 0 -> "$base-$token"
                token.isNotEmpty() -> "$base-$token-$attempt"
                attempt == 0 -> base
                else -> "$base-$attempt"
            }
            if (working.none { it.id == candidate }) return candidate
            attempt++
        }
        return "$base-${UUID.randomUUID().toString().take(8)}"
    }

    private fun parseImportElements(raw: String): List<JsonElement> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw SerializationException("Empty shortcut alias JSON")
        val root = compactJson.parseToJsonElement(trimmed)
        return when (root) {
            is JsonArray -> root.toList()
            is JsonObject -> {
                val aliasesElement = root["aliases"] ?: root["shortcuts"]
                when (aliasesElement) {
                    is JsonArray -> aliasesElement.toList()
                    null -> {
                        if (root.containsKey("phrase") || root.containsKey("commands")) {
                            listOf(root)
                        } else {
                            throw SerializationException("Expected an 'aliases' JSON array")
                        }
                    }
                    else -> throw SerializationException("Expected 'aliases' to be a JSON array")
                }
            }
            else -> throw SerializationException("Expected a JSON array or object of shortcut aliases")
        }
    }

    private fun extractAliasId(element: JsonElement): String? =
        ((element as? JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)
            ?.content
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun buildDefaultAliases(): List<VoiceShortcutAlias> = listOf(
        VoiceShortcutAlias(
            id = DEFAULT_MOVIE_NIGHT_ID,
            phrase = "movie night",
            commands = listOf(
                SwitchModeCommand(AuraMode.IMAX_CINEMA),
                SetElectrochromicDimmingCommand(level = 5),
                OpenAppCommand(
                    target = "plex",
                    kind = WindowKind.MEDIA_PLAYER,
                    slot = WindowSlot.CENTER,
                ),
                AudioControlCommand(eqPreset = AudioEqPreset.CINEMA_BASS),
            ),
            spokenConfirmation = "Movie Night ready: IMAX Cinema, dimming five, Plex center, Cinema Bass.",
            builtIn = true,
        ),
        VoiceShortcutAlias(
            id = DEFAULT_CODING_BRIDGE_ID,
            phrase = "coding bridge",
            commands = listOf(
                SwitchModeCommand(AuraMode.COMMAND_CENTER),
                SetElectrochromicDimmingCommand(level = 2),
                OpenAppCommand(
                    target = "github",
                    kind = WindowKind.WEB_PANEL,
                    slot = WindowSlot.LEFT,
                ),
                OpenAppCommand(
                    target = "terminal",
                    kind = WindowKind.ANDROID_APP,
                    slot = WindowSlot.RIGHT,
                ),
                ArrangeWorkspaceCommand(WorkspaceLayout.PANORAMIC_ARC),
            ),
            spokenConfirmation = "Coding Bridge ready: GitHub left, Terminal right, Panoramic Arc.",
            builtIn = true,
        ),
        VoiceShortcutAlias(
            id = DEFAULT_FLIGHT_SLEEP_ID,
            phrase = "flight sleep",
            commands = listOf(
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SetElectrochromicDimmingCommand(level = 5),
                SetDisplayBrightnessCommand(percent = 12),
                SetRefreshRateCommand(hz = 72),
                MediaControlCommand(action = MediaAction.PAUSE),
                AudioControlCommand(mute = true),
            ),
            spokenConfirmation = "Flight Sleep on: Focus Pod, dimming five, brightness twelve, media paused.",
            builtIn = true,
        ),
        VoiceShortcutAlias(
            id = DEFAULT_MORNING_BRIEF_ID,
            phrase = "morning brief",
            commands = listOf(
                SwitchModeCommand(AuraMode.COMMAND_CENTER),
                SetElectrochromicDimmingCommand(level = 2),
                SetDisplayBrightnessCommand(percent = 85),
                OpenAppCommand(
                    target = "calendar",
                    kind = WindowKind.ANDROID_APP,
                    slot = WindowSlot.LEFT,
                ),
                OpenAppCommand(
                    target = "news",
                    kind = WindowKind.WEB_PANEL,
                    slot = WindowSlot.RIGHT,
                ),
            ),
            spokenConfirmation = "Morning Brief ready: calendar and news side by side.",
            builtIn = true,
        ),
        VoiceShortcutAlias(
            id = DEFAULT_PARTY_MODE_ID,
            phrase = "party mode",
            commands = listOf(
                SwitchModeCommand(AuraMode.SPATIAL_PARTY),
                SetElectrochromicDimmingCommand(level = 1),
                OpenAppCommand(
                    target = "spotify",
                    kind = WindowKind.MEDIA_PLAYER,
                    slot = WindowSlot.CENTER,
                ),
                AudioControlCommand(
                    eqPreset = AudioEqPreset.BOSE_SPATIAL,
                    spatialAnchorAudio = true,
                ),
                MutateXrSceneCommand(
                    accentColorHex = "#FF3B5C",
                    ambientParticles = true,
                ),
            ),
            spokenConfirmation = "Party Mode on: Spatial Sandbox, Spotify center, ambient particles.",
            builtIn = true,
        ),
        VoiceShortcutAlias(
            id = DEFAULT_GAME_ON_ID,
            phrase = "game on",
            commands = listOf(
                SwitchModeCommand(AuraMode.HYPER_GAMING),
                SetRefreshRateCommand(hz = 120),
                GamingProfileCommand(
                    dpInEnabled = true,
                    lowLatencyMode = true,
                    fpsOverlay = true,
                    crosshairHud = true,
                ),
                AudioControlCommand(eqPreset = AudioEqPreset.GAMING_FOOTSTEPS),
                OpenAppCommand(
                    target = "dp_in",
                    kind = WindowKind.DP_IN_STREAM,
                    slot = WindowSlot.CENTER,
                ),
            ),
            spokenConfirmation = "Game On: Hyper Gaming, 120 hertz, DP-In center, low latency.",
            builtIn = true,
        ),
    )

    companion object {
        const val MAX_COMMANDS_PER_SHORTCUT: Int = 6
        const val DEFAULT_FUZZY_MAX_EDITS: Int = 2
        const val MAX_FUZZY_EDITS: Int = 4
        const val DEFAULT_FUZZY_MIN_SIMILARITY: Float = 0.6f
        const val MAX_PHRASE_LENGTH: Int = 80
        const val SCHEMA_VERSION: Int = 1
        private const val MAX_WAKE_LENGTH_GAP: Int = 2

        const val DEFAULT_MOVIE_NIGHT_ID: String = "movie-night"
        const val DEFAULT_CODING_BRIDGE_ID: String = "coding-bridge"
        const val DEFAULT_FLIGHT_SLEEP_ID: String = "flight-sleep"
        const val DEFAULT_MORNING_BRIEF_ID: String = "morning-brief"
        const val DEFAULT_PARTY_MODE_ID: String = "party-mode"
        const val DEFAULT_GAME_ON_ID: String = "game-on"

        val DEFAULT_SEEDED_SHORTCUT_IDS: List<String> = listOf(
            DEFAULT_MOVIE_NIGHT_ID,
            DEFAULT_CODING_BRIDGE_ID,
            DEFAULT_FLIGHT_SLEEP_ID,
            DEFAULT_MORNING_BRIEF_ID,
            DEFAULT_PARTY_MODE_ID,
            DEFAULT_GAME_ON_ID,
        )

        /** Phrases that belong to the always-on wake-word front end. */
        val DEFAULT_RESERVED_WAKE_PHRASES: List<String> = listOf(
            "aura",
            "hey aura",
            "ok aura",
            "okay aura",
            "hi aura",
            "blood aura",
            "hey blood aura",
        )

        /** Canonical protocol command names accepted in shortcut sequences. */
        val CANONICAL_COMMAND_NAMES: List<String> = AuraCommandCatalog.NAMES

        fun isCanonicalCommandName(name: String): Boolean = name in AuraCommandCatalog.NAMES

        /** Lowercase, punctuation-folded, whitespace-collapsed phrase form. */
        fun normalizePhrase(raw: String): String =
            raw.lowercase(Locale.ROOT)
                .replace(NON_ALNUM_REGEX, " ")
                .trim()
                .replace(WHITESPACE_REGEX, " ")

        fun levenshteinDistance(a: String, b: String): Int {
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
                    val deletion = previous[j] + 1
                    val insertion = current[j - 1] + 1
                    val substitution = previous[j - 1] + cost
                    current[j] = minOf(deletion, insertion, substitution)
                }
                val swap = previous
                previous = current
                current = swap
            }
            return previous[b.length]
        }

        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
