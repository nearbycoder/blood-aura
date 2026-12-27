package com.bloodaura.voice.macros

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.UUID

/** Simple storage seam for custom macros so the engine can persist across launches and tests. */
interface VoiceMacroStore {
    fun load(): String?
    fun save(json: String)
}

/** In-memory [VoiceMacroStore] useful for tests and previews. */
class InMemoryVoiceMacroStore(initialJson: String? = null) : VoiceMacroStore {
    var json: String? = initialJson
        private set

    override fun load(): String? = json

    override fun save(json: String) {
        this.json = json
    }
}

/** File-backed [VoiceMacroStore] writing the exported macro JSON document to [file]. */
class JsonFileVoiceMacroStore(private val file: File) : VoiceMacroStore {
    override fun load(): String? = if (file.isFile) file.readText() else null

    override fun save(json: String) {
        file.parentFile?.mkdirs()
        file.writeText(json)
    }
}

/**
 * Voice macro automation, routines and smart-trigger engine.
 *
 * - Resolves spoken phrases via exact, normalized-substring, alias and fuzzy
 *   matching.
 * - Manages custom user macros (CRUD) with JSON export/import and optional
 *   persistent storage via [VoiceMacroStore].
 * - Executes macro steps sequentially or in parallel through [AuraCommandBus]
 *   with continue / stop / rollback failure policies (including per-step
 *   overrides).
 * - Listens for hardware and schedule events ([MacroTriggerEvent]) and runs
 *   matching [MacroAutomationRule]s. By default a Steam Deck plugged into USB-C
 *   DP-In auto-runs **Boss Fight**, and low battery (<=15%) auto-runs
 *   **Battery Saver**.
 */
class VoiceMacroEngine(
    private val commandBus: AuraCommandBus,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val store: VoiceMacroStore? = null,
    builtIns: List<VoiceMacro> = BuiltInVoiceMacros.ALL,
    registerDefaultAutomations: Boolean = true,
    private val idGenerator: () -> String = { UUID.randomUUID().toString().take(8) },
) {
    val builtInMacros: List<VoiceMacro> = builtIns.map { it.copy(builtIn = true) }
    private val builtInIds: Set<String> = builtInMacros.map { it.id }.toSet()

    private val _customMacros = MutableStateFlow<List<VoiceMacro>>(emptyList())
    val customMacros: StateFlow<List<VoiceMacro>> = _customMacros.asStateFlow()

    private val _allMacros = MutableStateFlow(builtInMacros)
    val allMacros: StateFlow<List<VoiceMacro>> = _allMacros.asStateFlow()

    /** Alias for [allMacros]. */
    val macros: StateFlow<List<VoiceMacro>> get() = _allMacros

    private val _automationRules = MutableStateFlow(
        if (registerDefaultAutomations) {
            BuiltInVoiceMacros.DEFAULT_AUTOMATIONS.filter { it.macroId in builtInIds }
        } else {
            emptyList()
        },
    )
    val automationRules: StateFlow<List<MacroAutomationRule>> = _automationRules.asStateFlow()

    private val eventMutex = Mutex()
    private val lastRuleRunAt = mutableMapOf<String, Long>()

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

    init {
        val loaded = loadCustomMacrosFromStore()
        if (loaded.isNotEmpty()) {
            _customMacros.value = loaded
            publishAllMacros()
        }
    }

    // ── Macro lookup and CRUD ────────────────────────────────────────────────

    fun getMacro(id: String): VoiceMacro? = _allMacros.value.firstOrNull { it.id == id.trim() }

    fun listMacros(): List<VoiceMacro> = _allMacros.value

    fun listCustomMacros(): List<VoiceMacro> = _customMacros.value

    fun isBuiltIn(macroId: String): Boolean = macroId.trim() in builtInIds

    fun createCustomMacro(
        name: String,
        triggerPhrases: List<String>,
        steps: List<AuraCommand>,
        spokenConfirmation: String = "",
        iconGlyph: String = "✨",
        id: String? = null,
    ): VoiceMacro {
        val cleanName = name.trim()
        val resolvedId = id?.trim()?.takeIf { it.isNotEmpty() } ?: generateCustomId(cleanName)
        val macro = VoiceMacro(
            id = resolvedId,
            name = cleanName,
            triggerPhrases = triggerPhrases,
            steps = steps,
            spokenConfirmation = spokenConfirmation.ifBlank { "Running $cleanName." },
            iconGlyph = iconGlyph.ifBlank { "✨" },
            builtIn = false,
        )
        return saveCustomMacro(macro)
    }

    fun saveCustomMacro(macro: VoiceMacro): VoiceMacro {
        val sanitized = validateAndNormalizeCustomMacro(macro)
        val existing = _customMacros.value
        val updated = if (existing.any { it.id == sanitized.id }) {
            existing.map { if (it.id == sanitized.id) sanitized else it }
        } else {
            existing + sanitized
        }
        _customMacros.value = updated
        publishAllMacros()
        persistCustomMacros()
        return sanitized
    }

    fun upsertCustomMacro(macro: VoiceMacro): VoiceMacro = saveCustomMacro(macro)

    fun updateCustomMacro(macro: VoiceMacro): VoiceMacro = saveCustomMacro(macro)

    fun deleteCustomMacro(id: String): Boolean {
        val target = id.trim()
        val existing = _customMacros.value
        if (existing.none { it.id == target }) return false
        _customMacros.value = existing.filterNot { it.id == target }
        publishAllMacros()
        persistCustomMacros()
        return true
    }

    fun clearCustomMacros() {
        if (_customMacros.value.isEmpty()) return
        _customMacros.value = emptyList()
        publishAllMacros()
        persistCustomMacros()
    }

    private fun publishAllMacros() {
        _allMacros.value = builtInMacros + _customMacros.value
    }

    private fun isMacroIdTaken(candidate: String): Boolean =
        candidate in builtInIds || _customMacros.value.any { it.id == candidate }

    private fun generateCustomId(name: String): String {
        val slug = normalizePhrase(name).replace(' ', '-').take(24).ifEmpty { "macro" }
        val base = "custom-$slug"
        var attempt = 0
        while (true) {
            val suffix = if (attempt == 0) idGenerator().trim() else "${idGenerator().trim()}-$attempt"
            val candidate = if (suffix.isBlank()) base else "$base-$suffix"
            if (!isMacroIdTaken(candidate)) return candidate
            attempt++
        }
    }

    private fun validateAndNormalizeCustomMacro(macro: VoiceMacro): VoiceMacro {
        var id = macro.id.trim()
        if (id.isEmpty()) id = generateCustomId(macro.name)
        require(id !in builtInIds) { "Cannot create or overwrite built-in macro '$id'" }
        val name = macro.name.trim()
        require(name.isNotEmpty()) { "Macro name must not be blank" }
        val phrases = macro.triggerPhrases
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { normalizePhrase(it) }
        require(phrases.isNotEmpty()) { "Macro '$id' needs at least one trigger phrase" }
        require(macro.steps.isNotEmpty()) { "Macro '$id' needs at least one step" }
        return macro.copy(
            id = id,
            name = name,
            triggerPhrases = phrases,
            spokenConfirmation = macro.spokenConfirmation.trim().ifEmpty { "Running $name." },
            iconGlyph = macro.iconGlyph.ifBlank { "✨" },
            builtIn = false,
        )
    }

    // ── JSON export / import + storage ───────────────────────────────────────

    fun exportMacrosJson(includeBuiltIns: Boolean = false, pretty: Boolean = false): String {
        val list = if (includeBuiltIns) _allMacros.value else _customMacros.value
        val json = if (pretty) prettyJson else compactJson
        return json.encodeToString(ListSerializer(VoiceMacro.serializer()), list)
    }

    fun exportCustomMacrosJson(pretty: Boolean = false): String =
        exportMacrosJson(includeBuiltIns = false, pretty = pretty)

    /**
     * Imports macros from a JSON array (or `{"macros": [...]}` / single macro
     * object). Built-in entries are rejected so routines can never be
     * overwritten by an import.
     */
    fun importMacrosJson(json: String, replaceExisting: Boolean = false): MacroImportResult {
        val parsed = try {
            parseMacrosDocument(json)
        } catch (t: Throwable) {
            return MacroImportResult(
                imported = emptyList(),
                error = t.message ?: "Invalid macro JSON",
            )
        }
        val working = if (replaceExisting) mutableListOf() else _customMacros.value.toMutableList()
        val imported = mutableListOf<VoiceMacro>()
        val rejected = mutableListOf<MacroImportRejection>()
        parsed.forEachIndexed { index, raw ->
            if (raw.builtIn || raw.id.trim() in builtInIds) {
                rejected += MacroImportRejection(
                    index = index,
                    macroId = raw.id.trim().takeIf { it.isNotEmpty() },
                    reason = "Built-in macros cannot be imported or overwritten",
                )
                return@forEachIndexed
            }
            val normalized = try {
                validateAndNormalizeCustomMacro(raw)
            } catch (t: Throwable) {
                rejected += MacroImportRejection(
                    index = index,
                    macroId = raw.id.trim().takeIf { it.isNotEmpty() },
                    reason = t.message ?: "Invalid macro",
                )
                return@forEachIndexed
            }
            val existingIndex = working.indexOfFirst { it.id == normalized.id }
            if (existingIndex >= 0) {
                working[existingIndex] = normalized
            } else {
                working += normalized
            }
            imported += normalized
        }
        _customMacros.value = working
        publishAllMacros()
        persistCustomMacros()
        return MacroImportResult(imported = imported, rejected = rejected)
    }

    fun importMacrosJsonOrThrow(json: String, replaceExisting: Boolean = false): List<VoiceMacro> {
        val result = importMacrosJson(json, replaceExisting)
        val error = result.error
        if (error != null) throw SerializationException(error)
        return result.imported
    }

    private fun parseMacrosDocument(raw: String): List<VoiceMacro> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw SerializationException("Empty macro JSON")
        val root = compactJson.parseToJsonElement(trimmed)
        val elements: List<kotlinx.serialization.json.JsonElement> = when (root) {
            is JsonArray -> root.toList()
            is JsonObject -> {
                val macrosElement = root["macros"] ?: root["customMacros"]
                when (macrosElement) {
                    is JsonArray -> macrosElement.toList()
                    null -> listOf(root)
                    else -> throw SerializationException("Expected 'macros' to be a JSON array")
                }
            }
            else -> throw SerializationException("Expected a JSON array or object of macros")
        }
        return elements.mapIndexed { index, element ->
            try {
                compactJson.decodeFromJsonElement(VoiceMacro.serializer(), element)
            } catch (t: Throwable) {
                throw SerializationException(
                    "Invalid macro at index $index: ${t.message ?: t::class.simpleName}",
                    t,
                )
            }
        }
    }

    private fun loadCustomMacrosFromStore(): List<VoiceMacro> {
        val raw = runCatching { store?.load() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return emptyList()
        val parsed = runCatching { parseMacrosDocument(raw) }.getOrNull() ?: return emptyList()
        val result = mutableListOf<VoiceMacro>()
        parsed.forEach { macro ->
            if (macro.builtIn || macro.id.trim() in builtInIds) return@forEach
            val normalized = runCatching { validateAndNormalizeCustomMacro(macro) }.getOrNull() ?: return@forEach
            val existingIndex = result.indexOfFirst { it.id == normalized.id }
            if (existingIndex >= 0) {
                result[existingIndex] = normalized
            } else {
                result += normalized
            }
        }
        return result
    }

    private fun persistCustomMacros() {
        val target = store ?: return
        runCatching { target.save(exportMacrosJson(includeBuiltIns = false, pretty = true)) }
    }

    // ── Fuzzy voice trigger matching ─────────────────────────────────────────

    /** Returns the single best matching macro for [text], or `null` if nothing matches. */
    fun match(text: String): MacroMatch? = matchAll(text).firstOrNull()

    /** Returns every macro whose name, trigger phrases or aliases match [text], best first. */
    fun matchAll(text: String): List<MacroMatch> {
        val rawNorm = normalizePhrase(text)
        if (rawNorm.isEmpty()) return emptyList()
        val stripped = stripFillers(rawNorm)
        val inputVariants = linkedSetOf(rawNorm, stripped).filter { it.isNotEmpty() }
        if (!inputVariants.any { isMeaningfulInput(it) }) return emptyList()

        val bestByMacro = linkedMapOf<String, MacroMatch>()
        for (macro in _allMacros.value) {
            val match = bestMatchForMacro(macro, inputVariants) ?: continue
            val current = bestByMacro[macro.id]
            if (current == null || match.score > current.score) {
                bestByMacro[macro.id] = match
            }
        }
        return bestByMacro.values.sortedWith(
            compareByDescending<MacroMatch> { it.score }
                .thenByDescending { it.macro.builtIn }
                .thenBy { it.macro.id },
        )
    }

    private fun bestMatchForMacro(
        macro: VoiceMacro,
        inputVariants: List<String>,
    ): MacroMatch? {
        var best: MacroMatch? = null
        fun consider(phrase: String, kind: MacroMatchKind, score: Double) {
            val current = best
            if (current == null || score > current.score) {
                best = MacroMatch(
                    macro = macro,
                    matchedPhrase = phrase,
                    kind = kind,
                    score = score,
                )
            }
        }

        for (candidate in candidatesFor(macro)) {
            val cand = candidate.text
            val candTokens = cand.split(' ').filter { it.isNotEmpty() }
            for (input in inputVariants) {
                val inputTokens = input.split(' ').filter { it.isNotEmpty() }

                if (input == cand) {
                    val kind = if (candidate.exactKind == MacroMatchKind.ALIAS) {
                        MacroMatchKind.ALIAS
                    } else {
                        MacroMatchKind.EXACT
                    }
                    val base = if (kind == MacroMatchKind.EXACT) 1.0 else 0.95
                    consider(cand, kind, base + lengthBonus(cand))
                    continue
                }

                // Normalized substring: spoken text contains the whole trigger phrase / alias.
                if (cand.length >= 2 && containsWholePhrase(input, cand)) {
                    val isAlias = candidate.exactKind == MacroMatchKind.ALIAS
                    val kind = if (isAlias) MacroMatchKind.ALIAS else MacroMatchKind.NORMALIZED_SUBSTRING
                    val base = if (isAlias) 0.86 else 0.80
                    consider(cand, kind, base + lengthBonus(cand))
                    continue
                }

                // Spoken text is a whole-word fragment of a trigger (e.g. "movie" -> "movie night").
                if (input.length >= 3 && isMeaningfulInput(input) && containsWholePhrase(cand, input)) {
                    consider(cand, MacroMatchKind.NORMALIZED_SUBSTRING, 0.68 + lengthBonus(input))
                    continue
                }

                // Word-order-insensitive token containment.
                if (inputTokens.isNotEmpty() && candTokens.isNotEmpty()) {
                    val inputInCand = inputTokens.all { it in candTokens }
                    val candInInput = candTokens.all { it in inputTokens }
                    if (inputInCand || candInInput) {
                        val matched = if (candInInput) cand else input
                        consider(matched, MacroMatchKind.NORMALIZED_SUBSTRING, 0.72 + lengthBonus(cand) * 0.5)
                        continue
                    }
                }

                // Typo tolerance (edit-distance similarity).
                if (input.length >= 4 && cand.length >= 4) {
                    val similarity = similarity(input, cand)
                    if (similarity >= 0.78) {
                        consider(cand, MacroMatchKind.FUZZY, 0.42 + 0.35 * similarity)
                    }
                }
            }
        }
        return best
    }

    private fun candidatesFor(macro: VoiceMacro): List<PhraseCandidate> {
        val candidates = linkedMapOf<String, PhraseCandidate>()
        fun add(raw: String, exactKind: MacroMatchKind) {
            val normalized = normalizePhrase(raw)
            if (normalized.isEmpty()) return
            val existing = candidates[normalized]
            if (existing == null || (existing.exactKind == MacroMatchKind.ALIAS && exactKind == MacroMatchKind.EXACT)) {
                candidates[normalized] = PhraseCandidate(normalized, exactKind)
            }
        }
        macro.triggerPhrases.forEach { add(it, MacroMatchKind.EXACT) }
        add(macro.name, MacroMatchKind.EXACT)
        add(macro.id.replace('-', ' ').replace('_', ' '), MacroMatchKind.ALIAS)
        BuiltInVoiceMacros.ALIASES[macro.id].orEmpty().forEach { add(it, MacroMatchKind.ALIAS) }
        return candidates.values.toList()
    }

    private fun isMeaningfulInput(normalized: String): Boolean {
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty() || normalized.length < 2) return false
        return tokens.any { it !in WEAK_INPUT_WORDS }
    }

    // ── Execution ────────────────────────────────────────────────────────────

    /**
     * Executes a macro through [AuraCommandBus].
     *
     * @param mode sequential (ordered) or parallel dispatch.
     * @param failurePolicy default policy when a step fails.
     * @param stepFailurePolicies optional per-step overrides keyed by step index.
     */
    suspend fun executeMacro(
        macro: VoiceMacro,
        mode: MacroExecutionMode = MacroExecutionMode.SEQUENTIAL,
        failurePolicy: MacroFailurePolicy = MacroFailurePolicy.CONTINUE,
        stepFailurePolicies: Map<Int, MacroFailurePolicy> = emptyMap(),
        trigger: MacroTrigger? = null,
    ): MacroExecutionReport {
        val startedAt = clock()
        if (macro.steps.isEmpty()) {
            return MacroExecutionReport(
                macroId = macro.id,
                macroName = macro.name,
                trigger = trigger,
                mode = mode,
                stepResults = emptyList(),
                elapsedMs = (clock() - startedAt).coerceAtLeast(0L),
                spokenSummary = "Nothing to run for ${macro.name}.",
                error = "Macro has no steps",
            )
        }

        val before = commandBus.state.value
        val results = arrayOfNulls<MacroStepResult>(macro.steps.size)
        var rolledBack = false

        if (mode == MacroExecutionMode.PARALLEL) {
            val outcomes = coroutineScope {
                macro.steps.mapIndexed { index, command ->
                    async {
                        val stepStart = clock()
                        StepOutcome(index = index, result = dispatchSafely(command, index, stepStart))
                    }
                }.awaitAll()
            }
            outcomes.forEach { outcome -> results[outcome.index] = outcome.result }
            val failedOutcomes = outcomes.filter { !it.result.success }
            if (failedOutcomes.isNotEmpty()) {
                val firstFailedIndex = failedOutcomes.minOf { it.index }
                val policy = stepFailurePolicies[firstFailedIndex] ?: failurePolicy
                if (policy == MacroFailurePolicy.ROLLBACK) {
                    val succeededIndices = outcomes
                        .filter { it.result.success }
                        .sortedBy { it.index }
                        .map { it.index }
                    val rollback = rollbackSteps(macro, succeededIndices, before)
                    rollback.rolledBackIndices.forEach { idx ->
                        results[idx] = results[idx]?.copy(rolledBack = true)
                    }
                    rolledBack = rollback.allSucceeded
                }
            }
        } else {
            val successfulIndices = mutableListOf<Int>()
            var aborted = false
            for ((index, command) in macro.steps.withIndex()) {
                if (aborted) {
                    results[index] = MacroStepResult(
                        index = index,
                        command = command,
                        commandName = command.name,
                        success = false,
                        summary = "Skipped after earlier failure",
                        skipped = true,
                    )
                    continue
                }
                val stepResult = dispatchSafely(command, index, clock())
                results[index] = stepResult
                if (stepResult.success) {
                    successfulIndices += index
                } else {
                    when (stepFailurePolicies[index] ?: failurePolicy) {
                        MacroFailurePolicy.CONTINUE -> Unit
                        MacroFailurePolicy.STOP -> aborted = true
                        MacroFailurePolicy.ROLLBACK -> {
                            aborted = true
                            val rollback = rollbackSteps(macro, successfulIndices, before)
                            rollback.rolledBackIndices.forEach { idx ->
                                results[idx] = results[idx]?.copy(rolledBack = true)
                            }
                            rolledBack = rollback.allSucceeded
                        }
                    }
                }
            }
        }

        val finalResults = results.mapIndexed { index, result ->
            result ?: MacroStepResult(
                index = index,
                command = macro.steps[index],
                commandName = macro.steps[index].name,
                success = false,
                summary = "Step was not executed",
                skipped = true,
            )
        }
        val elapsed = (clock() - startedAt).coerceAtLeast(0L)
        return MacroExecutionReport(
            macroId = macro.id,
            macroName = macro.name,
            trigger = trigger,
            mode = mode,
            stepResults = finalResults,
            elapsedMs = elapsed,
            spokenSummary = buildSpokenSummary(macro, finalResults, rolledBack),
            rolledBack = rolledBack,
        )
    }

    suspend fun executeMacro(
        macroId: String,
        mode: MacroExecutionMode = MacroExecutionMode.SEQUENTIAL,
        failurePolicy: MacroFailurePolicy = MacroFailurePolicy.CONTINUE,
        stepFailurePolicies: Map<Int, MacroFailurePolicy> = emptyMap(),
        trigger: MacroTrigger? = null,
    ): MacroExecutionReport {
        val macro = getMacro(macroId)
        if (macro == null) {
            return MacroExecutionReport(
                macroId = macroId,
                macroName = macroId,
                trigger = trigger,
                mode = mode,
                stepResults = emptyList(),
                elapsedMs = 0L,
                spokenSummary = "I couldn't find a macro named $macroId.",
                error = "Unknown macro: $macroId",
            )
        }
        return executeMacro(macro, mode, failurePolicy, stepFailurePolicies, trigger)
    }

    suspend fun executeMacroById(
        macroId: String,
        mode: MacroExecutionMode = MacroExecutionMode.SEQUENTIAL,
        failurePolicy: MacroFailurePolicy = MacroFailurePolicy.CONTINUE,
        stepFailurePolicies: Map<Int, MacroFailurePolicy> = emptyMap(),
        trigger: MacroTrigger? = null,
    ): MacroExecutionReport = executeMacro(macroId, mode, failurePolicy, stepFailurePolicies, trigger)

    private data class StepOutcome(
        val index: Int,
        val result: MacroStepResult,
    )

    private data class RollbackOutcome(
        val rolledBackIndices: Set<Int>,
        val attempted: Int,
        val allSucceeded: Boolean,
    )

    private suspend fun dispatchSafely(
        command: AuraCommand,
        index: Int,
        startedAt: Long,
    ): MacroStepResult {
        return try {
            val result = commandBus.dispatch(command)
            val elapsed = (clock() - startedAt).coerceAtLeast(0L)
            MacroStepResult(
                index = index,
                command = command,
                commandName = command.name,
                success = result.success,
                summary = result.summary,
                stateJson = result.stateJson,
                elapsedMs = elapsed,
                error = if (result.success) null else result.summary,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            MacroStepResult(
                index = index,
                command = command,
                commandName = command.name,
                success = false,
                summary = "${command.name} failed: ${t.message ?: t::class.simpleName}",
                elapsedMs = (clock() - startedAt).coerceAtLeast(0L),
                error = t.message ?: t::class.simpleName ?: "unknown error",
            )
        }
    }

    private suspend fun rollbackSteps(
        macro: VoiceMacro,
        executedIndices: List<Int>,
        before: AuraWorkspaceState,
    ): RollbackOutcome {
        val pending = executedIndices.reversed()
            .mapNotNull { idx ->
                compensationFor(macro.steps[idx], before)?.let { idx to it }
            }
        // Restore the mode first because switch_mode has broad side effects, then compensate specifics.
        val ordered = pending.filter { it.second is SwitchModeCommand } +
            pending.filterNot { it.second is SwitchModeCommand }
        val rolled = mutableSetOf<Int>()
        var allOk = true
        for ((idx, command) in ordered) {
            val ok = try {
                commandBus.dispatch(command).success
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                false
            }
            if (ok) rolled += idx else allOk = false
        }
        return RollbackOutcome(
            rolledBackIndices = rolled,
            attempted = ordered.size,
            allSucceeded = ordered.isNotEmpty() && allOk,
        )
    }

    private fun compensationFor(command: AuraCommand, before: AuraWorkspaceState): AuraCommand? = when (command) {
        is SwitchModeCommand -> SwitchModeCommand(before.mode)
        is ArrangeWorkspaceCommand -> ArrangeWorkspaceCommand(
            layout = before.layout,
            radiusMeters = before.layoutRadiusMeters,
            curvatureDeg = before.layoutCurvatureDeg,
        )
        is SetElectrochromicDimmingCommand -> SetElectrochromicDimmingCommand(
            level = before.hardware.dimmingLevel,
            auto = before.hardware.autoDimming,
        )
        is SetRefreshRateCommand -> SetRefreshRateCommand(before.hardware.refreshRateHz)
        is SetDisplayBrightnessCommand -> SetDisplayBrightnessCommand(before.hardware.brightnessPercent)
        is AudioControlCommand -> AudioControlCommand(
            volumePercent = before.audio.volumePercent,
            mute = before.audio.muted,
            eqPreset = before.audio.eqPreset,
            spatialAnchorAudio = before.audio.spatialAnchorAudio,
        )
        is SetVoicePersonaCommand -> SetVoicePersonaCommand(
            voiceId = before.voice.voiceId,
            language = before.voice.language,
            speechRate = before.voice.speechRate,
            spatialCaptions = before.voice.spatialCaptions,
        )
        is MutateXrSceneCommand -> MutateXrSceneCommand(
            accentColorHex = before.xrScene.accentColorHex,
            gridIntensity = before.xrScene.gridIntensity,
            ambientParticles = before.xrScene.ambientParticles,
            backdrop = before.xrScene.backdrop,
        )
        is GamingProfileCommand -> GamingProfileCommand(
            dpInEnabled = before.gaming.dpInEnabled,
            lowLatencyMode = before.gaming.lowLatencyMode,
            fpsOverlay = before.gaming.fpsOverlay,
            crosshairHud = before.gaming.crosshairHud,
        )
        is CustomizeThemeCommand -> CustomizeThemeCommand(
            preset = before.theme.id,
            borderGlow = before.theme.borderGlow,
            panelOpacity = before.theme.panelOpacity,
        )
        is ToggleHandRaysCommand -> ToggleHandRaysCommand(
            raysVisible = before.input.raysVisible,
            palmMenuHand = before.input.palmMenuHand,
            puckTouchpadMode = before.input.puckTouchpadMode,
        )
        is RecenterSpaceCommand -> RecenterSpaceCommand(includePinned = true)
        is MediaControlCommand,
        is OpenAppCommand,
        is CloseAppCommand,
        is FocusWindowCommand,
        is MoveResizeWindowCommand,
        is PinWindowCommand,
        is LaunchBloodXrWorldCommand,
        is StartVoiceCloneCommand,
        is SaveWorkspaceSnapshotCommand,
        is LoadWorkspaceSnapshotCommand,
        is ListOpenWindowsCommand,
        is CaptureSpatialMomentCommand -> null
    }

    private fun buildSpokenSummary(
        macro: VoiceMacro,
        steps: List<MacroStepResult>,
        rolledBack: Boolean,
    ): String {
        val base = macro.spokenConfirmation.trim().ifEmpty { "Ran ${macro.name}." }
        val failed = steps.count { !it.success && !it.skipped }
        val skipped = steps.count { it.skipped }
        return when {
            rolledBack -> "$base Some steps failed, so I rolled everything back."
            failed > 0 -> buildString {
                append(base)
                append(" $failed step${if (failed == 1) "" else "s"} failed")
                if (skipped > 0) append(", $skipped skipped.")
                else append(".")
            }
            else -> base
        }
    }

    // ── Voice phrase entry points ────────────────────────────────────────────

    suspend fun handleVoicePhrase(
        text: String,
        mode: MacroExecutionMode = MacroExecutionMode.SEQUENTIAL,
        failurePolicy: MacroFailurePolicy = MacroFailurePolicy.CONTINUE,
        stepFailurePolicies: Map<Int, MacroFailurePolicy> = emptyMap(),
    ): VoiceMacroExecution? {
        val matched = match(text) ?: return null
        val trigger = MacroTrigger(
            event = MacroTriggerEvent.VOICE_PHRASE,
            text = text,
            timestampMillis = clock(),
        )
        val report = executeMacro(
            macro = matched.macro,
            mode = mode,
            failurePolicy = failurePolicy,
            stepFailurePolicies = stepFailurePolicies,
            trigger = trigger,
        )
        return VoiceMacroExecution(match = matched, report = report)
    }

    suspend fun onVoicePhrase(
        text: String,
        mode: MacroExecutionMode = MacroExecutionMode.SEQUENTIAL,
        failurePolicy: MacroFailurePolicy = MacroFailurePolicy.CONTINUE,
        stepFailurePolicies: Map<Int, MacroFailurePolicy> = emptyMap(),
    ): VoiceMacroExecution? = handleVoicePhrase(text, mode, failurePolicy, stepFailurePolicies)

    suspend fun executeVoicePhrase(
        text: String,
        mode: MacroExecutionMode = MacroExecutionMode.SEQUENTIAL,
        failurePolicy: MacroFailurePolicy = MacroFailurePolicy.CONTINUE,
        stepFailurePolicies: Map<Int, MacroFailurePolicy> = emptyMap(),
    ): MacroExecutionReport? = handleVoicePhrase(text, mode, failurePolicy, stepFailurePolicies)?.report

    // ── Event automations ────────────────────────────────────────────────────

    fun getAutomationRule(id: String): MacroAutomationRule? =
        _automationRules.value.firstOrNull { it.id == id.trim() }

    fun saveAutomationRule(rule: MacroAutomationRule): MacroAutomationRule {
        val normalized = rule.copy(
            id = rule.id.trim().ifEmpty { "rule-${rule.macroId.trim()}-${rule.event.name.lowercase()}" },
            macroId = rule.macroId.trim(),
            sourceContains = rule.sourceContains?.trim()?.takeIf { it.isNotEmpty() },
            gesture = rule.gesture?.trim()?.takeIf { it.isNotEmpty() },
            schedule = rule.schedule?.trim()?.takeIf { it.isNotEmpty() },
            phraseContains = rule.phraseContains?.trim()?.takeIf { it.isNotEmpty() },
        )
        require(normalized.macroId.isNotEmpty()) { "Automation rule macroId must not be blank" }
        require(normalized.id.isNotEmpty()) { "Automation rule id must not be blank" }
        val existing = _automationRules.value
        _automationRules.value = if (existing.any { it.id == normalized.id }) {
            existing.map { if (it.id == normalized.id) normalized else it }
        } else {
            existing + normalized
        }
        return normalized
    }

    fun addAutomationRule(rule: MacroAutomationRule): MacroAutomationRule = saveAutomationRule(rule)

    fun removeAutomationRule(id: String): Boolean {
        val target = id.trim()
        val existing = _automationRules.value
        if (existing.none { it.id == target }) return false
        _automationRules.value = existing.filterNot { it.id == target }
        lastRuleRunAt.remove(target)
        return true
    }

    fun clearAutomationRules() {
        _automationRules.value = emptyList()
        lastRuleRunAt.clear()
    }

    /** Dispatching entry point for any hardware or schedule event. */
    suspend fun handleEvent(trigger: MacroTrigger): List<MacroExecutionReport> = eventMutex.withLock {
        if (trigger.event == MacroTriggerEvent.VOICE_PHRASE) {
            val text = trigger.text.orEmpty()
            if (text.isBlank()) return@withLock emptyList()
            val matched = match(text) ?: return@withLock emptyList()
            return@withLock listOf(executeMacro(matched.macro, trigger = trigger))
        }
        val now = if (trigger.timestampMillis > 0L) trigger.timestampMillis else clock()
        val reports = mutableListOf<MacroExecutionReport>()
        for (rule in _automationRules.value) {
            if (!rule.enabled || rule.event != trigger.event) continue
            if (!ruleMatches(rule, trigger)) continue
            val last = lastRuleRunAt[rule.id]
            if (rule.cooldownMillis > 0L && last != null && now - last < rule.cooldownMillis) continue
            val macro = getMacro(rule.macroId) ?: continue
            lastRuleRunAt[rule.id] = now
            reports += executeMacro(macro, trigger = trigger.copy(timestampMillis = now))
        }
        reports
    }

    suspend fun handleEvent(
        event: MacroTriggerEvent,
        payload: String? = null,
        batteryPercent: Int? = null,
        timestampMillis: Long = 0L,
    ): List<MacroExecutionReport> = handleEvent(
        MacroTrigger(
            event = event,
            text = payload?.takeIf { event == MacroTriggerEvent.VOICE_PHRASE },
            sourceName = payload?.takeIf { event == MacroTriggerEvent.DP_IN_CONNECTED },
            gesture = payload?.takeIf { event == MacroTriggerEvent.PALM_GESTURE },
            schedule = payload?.takeIf { event == MacroTriggerEvent.TIME_SCHEDULE },
            batteryPercent = batteryPercent ?: payload?.takeIf { event == MacroTriggerEvent.BATTERY_LOW }?.toIntOrNull(),
            timestampMillis = timestampMillis,
        ),
    )

    suspend fun onDpInConnected(sourceName: String? = null): List<MacroExecutionReport> =
        handleEvent(MacroTrigger(MacroTriggerEvent.DP_IN_CONNECTED, sourceName = sourceName, timestampMillis = clock()))

    suspend fun onBatteryLow(batteryPercent: Int? = null): List<MacroExecutionReport> =
        handleEvent(
            MacroTrigger(
                MacroTriggerEvent.BATTERY_LOW,
                batteryPercent = batteryPercent,
                timestampMillis = clock(),
            ),
        )

    suspend fun onPalmGesture(gesture: String): List<MacroExecutionReport> =
        handleEvent(MacroTrigger(MacroTriggerEvent.PALM_GESTURE, gesture = gesture, timestampMillis = clock()))

    suspend fun onTimeSchedule(schedule: String): List<MacroExecutionReport> =
        handleEvent(MacroTrigger(MacroTriggerEvent.TIME_SCHEDULE, schedule = schedule, timestampMillis = clock()))

    private fun ruleMatches(rule: MacroAutomationRule, trigger: MacroTrigger): Boolean {
        when (rule.event) {
            MacroTriggerEvent.VOICE_PHRASE -> {
                if (!rule.phraseContains.isNullOrBlank()) {
                    val text = trigger.text ?: return false
                    val expected = normalizePhrase(rule.phraseContains)
                    if (expected.isEmpty() || !normalizePhrase(text).contains(expected)) return false
                }
            }
            MacroTriggerEvent.DP_IN_CONNECTED -> {
                if (!rule.sourceContains.isNullOrBlank()) {
                    val source = trigger.sourceName
                    if (!source.isNullOrBlank() && !sourceMatches(source, rule.sourceContains)) return false
                }
            }
            MacroTriggerEvent.PALM_GESTURE -> {
                if (!rule.gesture.isNullOrBlank()) {
                    val gesture = trigger.gesture ?: return false
                    if (!gestureMatches(gesture, rule.gesture)) return false
                }
            }
            MacroTriggerEvent.TIME_SCHEDULE -> {
                if (!rule.schedule.isNullOrBlank()) {
                    val schedule = trigger.schedule ?: return false
                    if (!scheduleMatches(schedule, rule.schedule)) return false
                }
            }
            MacroTriggerEvent.BATTERY_LOW -> {
                if (rule.maxBatteryPercent != null) {
                    val percent = trigger.batteryPercent
                    if (percent != null && percent > rule.maxBatteryPercent) return false
                }
            }
        }
        return true
    }

    private fun sourceMatches(source: String, expected: String): Boolean {
        val sourceNorm = normalizePhrase(source)
        val expectedNorm = normalizePhrase(expected)
        if (expectedNorm.isEmpty()) return true
        if (sourceNorm.contains(expectedNorm)) return true
        if (sourceNorm.replace(" ", "").contains(expectedNorm.replace(" ", ""))) return true
        val sourceTokens = sourceNorm.split(' ').filter { it.isNotEmpty() }
        val expectedTokens = expectedNorm.split(' ').filter { it.isNotEmpty() }
        return expectedTokens.isNotEmpty() && expectedTokens.all { expectedToken ->
            sourceTokens.any { token ->
                token == expectedToken || token.contains(expectedToken) || expectedToken.contains(token)
            }
        }
    }

    private fun gestureMatches(gesture: String, expected: String): Boolean {
        val actualNorm = normalizePhrase(gesture)
        val expectedNorm = normalizePhrase(expected)
        if (expectedNorm.isEmpty()) return true
        if (actualNorm == expectedNorm) return true
        return actualNorm.contains(expectedNorm) || expectedNorm.contains(actualNorm)
    }

    private fun scheduleMatches(actual: String, expected: String): Boolean {
        val a = actual.trim()
        val e = expected.trim()
        if (a.equals(e, ignoreCase = true)) return true
        val aParts = a.split(':')
        val eParts = e.split(':')
        if (aParts.size >= 2 && eParts.size >= 2) {
            val ah = aParts[0].toIntOrNull()
            val am = aParts[1].toIntOrNull()
            val eh = eParts[0].toIntOrNull()
            val em = eParts[1].toIntOrNull()
            return ah != null && am != null && ah == eh && am == em
        }
        return false
    }

    private data class PhraseCandidate(
        val text: String,
        val exactKind: MacroMatchKind,
    )
}

// ── Fuzzy matching helpers ───────────────────────────────────────────────────

private val WEAK_INPUT_WORDS: Set<String> = setOf(
    "hey", "aura", "ok", "okay", "please", "the", "a", "an", "to", "for", "me",
    "can", "you", "could", "would", "just", "now", "mode", "on", "off", "turn",
    "switch", "start", "run", "activate", "trigger", "launch", "execute", "enable",
    "use", "do", "it", "go", "and", "my", "some", "this", "of", "with",
)

private val LEADING_FILLERS: List<String> = listOf(
    "hey aura", "ok aura", "okay aura", "aura",
    "could you please", "can you please", "would you please",
    "could you", "can you", "would you",
    "go ahead and", "please", "just",
    "switch to the", "switch to", "switch",
    "turn on the", "turn on", "throw on",
    "activate the", "activate",
    "trigger the", "trigger",
    "execute the", "execute",
    "launch the", "launch",
    "enable the", "enable",
    "start the", "start",
    "run the", "run",
    "hey", "ok", "okay",
)

private val TRAILING_FILLERS: List<String> = listOf(
    "please", "for me", "now", "thanks", "thank you",
)

private fun normalizePhrase(raw: String): String =
    raw.lowercase()
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

private fun stripFillers(normalized: String): String {
    var current = normalized.trim()
    var changed = true
    while (changed && current.isNotEmpty()) {
        changed = false
        for (filler in LEADING_FILLERS) {
            if (current == filler) {
                current = ""
                changed = true
                break
            }
            if (current.startsWith("$filler ")) {
                current = current.removePrefix("$filler ").trim()
                changed = true
                break
            }
        }
    }
    changed = true
    while (changed && current.isNotEmpty()) {
        changed = false
        for (filler in TRAILING_FILLERS) {
            if (current == filler) {
                current = ""
                changed = true
                break
            }
            if (current.endsWith(" $filler")) {
                current = current.removeSuffix(" $filler").trim()
                changed = true
                break
            }
        }
    }
    return current.ifEmpty { normalized }
}

private fun containsWholePhrase(haystack: String, needle: String): Boolean {
    if (needle.isEmpty() || haystack.isEmpty()) return false
    return " $haystack ".contains(" $needle ")
}

private fun lengthBonus(text: String): Double =
    text.length.coerceAtMost(40) * 0.0005

private fun similarity(a: String, b: String): Double {
    val maxLen = maxOf(a.length, b.length)
    if (maxLen == 0) return 1.0
    val distance = levenshteinDistance(a, b)
    return 1.0 - distance.toDouble() / maxLen.toDouble()
}

private fun levenshteinDistance(a: String, b: String): Int {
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
