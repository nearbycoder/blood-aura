package com.bloodaura.workspace.templates

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/**
 * One panel inside a curated [WorkspaceTemplate].
 *
 * Fields mirror [OpenAppCommand] so every spec compiles one-to-one into an
 * executable `open_app` protocol command. [title] is an optional display label
 * for the template gallery; the runtime derives the live window title from
 * [target] and [kind] when the panel is opened.
 */
@Serializable
data class TemplateWindowSpec(
    val target: String,
    val kind: WindowKind? = null,
    val slot: WindowSlot = WindowSlot.AUTO,
    val widthMeters: Float? = null,
    val aspectRatio: Float? = null,
    val curveDeg: Float? = null,
    val title: String? = null,
) {
    /** Trims user/imported text without changing the executable semantics. */
    fun normalized(): TemplateWindowSpec = copy(
        target = target.trim(),
        title = title?.trim()?.takeIf { it.isNotEmpty() },
    )

    /** Compiles this panel spec into an executable `open_app` command. */
    fun toOpenAppCommand(): OpenAppCommand = OpenAppCommand(
        target = target.trim(),
        kind = kind,
        slot = slot,
        widthMeters = widthMeters,
        aspectRatio = aspectRatio,
        curveDeg = curveDeg,
    )
}

/**
 * A one-tap multi-app XREAL Aura workspace blueprint.
 *
 * A template captures the experience preset ([mode]), spatial arrangement
 * ([layout]), electrochromic [dimming] level (0..5), display [refreshHz]
 * (72 / 90 / 120), chrome [theme] and the ordered list of app/web/XR panels
 * ([windows]) that should open together.
 */
@Serializable
data class WorkspaceTemplate(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val mode: AuraMode,
    val layout: WorkspaceLayout,
    val dimming: Int,
    val refreshHz: Int,
    val theme: ThemePresetId,
    val windows: List<TemplateWindowSpec>,
) {
    /** Canonical lowercase snake_case category used for filtering/grouping. */
    val normalizedCategory: String get() = WorkspaceTemplateLibrary.normalizeCategory(category)

    /** Trims and canonicalizes fields so equal templates serialize identically. */
    fun normalized(): WorkspaceTemplate = copy(
        id = id.trim().lowercase(Locale.US),
        name = name.trim(),
        category = WorkspaceTemplateLibrary.normalizeCategory(category),
        description = description.trim(),
        windows = windows.map { it.normalized() },
    )

    /**
     * Compiles the template into an ordered, executable protocol batch:
     * mode → layout arrangement → dimming → refresh rate → theme → app panels.
     */
    fun toCommands(): List<AuraCommand> = buildList {
        add(SwitchModeCommand(mode))
        add(
            ArrangeWorkspaceCommand(
                layout = layout,
                radiusMeters = layout.defaultRadiusMeters,
                curvatureDeg = layout.defaultCurvatureDeg,
            ),
        )
        add(SetElectrochromicDimmingCommand(level = dimming))
        add(SetRefreshRateCommand(hz = refreshHz))
        add(CustomizeThemeCommand(preset = theme))
        windows.forEach { add(it.toOpenAppCommand()) }
    }
}

/** Result of importing one or more templates from JSON. */
sealed interface TemplateImportResult {
    data class Success(val templates: List<WorkspaceTemplate>) : TemplateImportResult {
        /** Convenience accessor for single-template imports. */
        val template: WorkspaceTemplate? get() = templates.firstOrNull()
    }

    data class Failure(val errors: List<String>) : TemplateImportResult
}

@Serializable
private data class TemplateArchive(
    val schemaVersion: Int = 1,
    val templates: List<WorkspaceTemplate> = emptyList(),
)

/**
 * Curated Workspace Blueprint & Template Library for XREAL Aura.
 *
 * Ships 12 built-in multi-app blueprints and supports:
 *  - full-text [search] and [byCategory] filtering,
 *  - compiling any template into an executable [AuraCommand] batch via [toCommands],
 *  - registering and removing custom templates (built-ins are immutable),
 *  - JSON export/import with structural, range and reserved-id validation.
 *
 * All public methods are thread-safe; custom templates preserve registration
 * order after the built-ins.
 */
class WorkspaceTemplateLibrary(
    initialCustomTemplates: List<WorkspaceTemplate> = emptyList(),
) {
    private val lock = Any()
    private val customTemplates = mutableListOf<WorkspaceTemplate>()

    init {
        initialCustomTemplates.forEach { registerCustom(it) }
    }

    // ── Inventory ────────────────────────────────────────────────────────────

    /** The 12 immutable curated blueprints shipped with the app. */
    fun builtInTemplates(): List<WorkspaceTemplate> = BUILT_IN_TEMPLATES

    /** Custom templates registered at runtime, in registration order. */
    fun customTemplates(): List<WorkspaceTemplate> = synchronized(lock) { customTemplates.toList() }

    /** Built-ins followed by custom templates. */
    fun allTemplates(): List<WorkspaceTemplate> = builtInTemplates() + customTemplates()

    fun all(): List<WorkspaceTemplate> = allTemplates()

    fun templates(): List<WorkspaceTemplate> = allTemplates()

    fun size(): Int = builtInTemplates().size + synchronized(lock) { customTemplates.size }

    operator fun get(id: String): WorkspaceTemplate? = templateById(id)

    fun templateById(id: String): WorkspaceTemplate? {
        val key = id.trim().lowercase(Locale.US)
        if (key.isEmpty()) return null
        builtInTemplates().firstOrNull { it.id == key }?.let { return it }
        return synchronized(lock) {
            customTemplates.firstOrNull { it.id.equals(key, ignoreCase = true) }
        }
    }

    fun findById(id: String): WorkspaceTemplate? = templateById(id)

    fun isBuiltIn(id: String): Boolean {
        val key = id.trim().lowercase(Locale.US)
        return BUILT_IN_TEMPLATES.any { it.id == key }
    }

    fun isCustom(id: String): Boolean {
        val key = id.trim().lowercase(Locale.US)
        return synchronized(lock) { customTemplates.any { it.id.equals(key, ignoreCase = true) } }
    }

    // ── Search / filter ──────────────────────────────────────────────────────

    /**
     * Case-insensitive full-text search across id, name, category, description,
     * mode/layout labels and window targets. All whitespace-separated query
     * tokens must match. Passing [category] narrows to that category
     * (`"all"` or blank means every category).
     */
    fun search(query: String = "", category: String? = null): List<WorkspaceTemplate> {
        val categoryKey = normalizeCategory(category.orEmpty())
        val filterCategory = categoryKey.isNotEmpty() && categoryKey != "all" && categoryKey != "*"
        val tokens = query.trim().lowercase(Locale.US)
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        return allTemplates().filter { template ->
            if (filterCategory && template.normalizedCategory != categoryKey) return@filter false
            if (tokens.isEmpty()) return@filter true
            val haystack = searchText(template)
            tokens.all { haystack.contains(it) }
        }
    }

    fun filter(query: String? = null, category: String? = null): List<WorkspaceTemplate> =
        search(query = query.orEmpty(), category = category)

    fun byCategory(category: String): List<WorkspaceTemplate> = search(category = category)

    fun searchInCategory(category: String, query: String = ""): List<WorkspaceTemplate> =
        search(query = query, category = category)

    /** Distinct normalized categories across built-in and custom templates. */
    fun categories(): List<String> =
        allTemplates().map { it.normalizedCategory }.filter { it.isNotEmpty() }.distinct().sorted()

    fun categoryCounts(): Map<String, Int> {
        val counts = linkedMapOf<String, Int>()
        allTemplates().forEach { template ->
            val key = template.normalizedCategory
            if (key.isNotEmpty()) counts[key] = (counts[key] ?: 0) + 1
        }
        return counts
    }

    private fun searchText(template: WorkspaceTemplate): String = buildString {
        append(template.id).append(' ')
        append(template.name).append(' ')
        append(template.category).append(' ')
        append(template.normalizedCategory).append(' ')
        append(template.description).append(' ')
        append(template.mode.name).append(' ').append(template.mode.wire).append(' ').append(template.mode.label).append(' ')
        append(template.layout.name).append(' ').append(template.layout.wire).append(' ').append(template.layout.label).append(' ')
        append(template.theme.name).append(' ').append(template.theme.wire).append(' ').append(template.theme.label).append(' ')
        template.windows.forEach { window ->
            append(window.target).append(' ')
            window.title?.let { append(it).append(' ') }
            window.kind?.let { append(it.wire).append(' ').append(it.label).append(' ') }
        }
    }.lowercase(Locale.US)

    // ── Compilation ──────────────────────────────────────────────────────────

    /**
     * Compiles the template with [templateId] into an ordered executable
     * [AuraCommand] batch. Returns an empty list when no such template exists.
     */
    fun toCommands(templateId: String): List<AuraCommand> {
        val template = templateById(templateId)?.normalized() ?: return emptyList()
        return template.toCommands()
    }

    fun toCommands(template: WorkspaceTemplate): List<AuraCommand> = template.normalized().toCommands()

    fun compile(templateId: String): List<AuraCommand> = toCommands(templateId)

    fun commandsFor(templateId: String): List<AuraCommand> = toCommands(templateId)

    // ── Custom template management ───────────────────────────────────────────

    /**
     * Validates and registers a custom template. Built-in ids are reserved and
     * rejected. When a custom template with the same id exists it is replaced
     * unless [replaceExisting] is `false`.
     */
    fun registerCustom(template: WorkspaceTemplate, replaceExisting: Boolean = true): Boolean {
        if (validate(template).isNotEmpty()) return false
        val normalized = template.normalized()
        if (isBuiltIn(normalized.id)) return false
        synchronized(lock) {
            val index = customTemplates.indexOfFirst { it.id.equals(normalized.id, ignoreCase = true) }
            if (index >= 0) {
                if (!replaceExisting) return false
                customTemplates[index] = normalized
            } else {
                customTemplates.add(normalized)
            }
        }
        return true
    }

    fun register(template: WorkspaceTemplate, replaceExisting: Boolean = true): Boolean =
        registerCustom(template, replaceExisting)

    fun addCustom(template: WorkspaceTemplate, replaceExisting: Boolean = true): Boolean =
        registerCustom(template, replaceExisting)

    /** Removes a custom template by id. Built-in templates can never be removed. */
    fun removeCustom(id: String): Boolean {
        val key = id.trim().lowercase(Locale.US)
        if (key.isEmpty() || isBuiltIn(key)) return false
        synchronized(lock) {
            val index = customTemplates.indexOfFirst { it.id.equals(key, ignoreCase = true) }
            if (index < 0) return false
            customTemplates.removeAt(index)
            return true
        }
    }

    fun remove(id: String): Boolean = removeCustom(id)

    fun unregister(id: String): Boolean = removeCustom(id)

    fun clearCustom(): Int = synchronized(lock) {
        val count = customTemplates.size
        customTemplates.clear()
        count
    }

    // ── Validation ───────────────────────────────────────────────────────────

    /**
     * Returns human-readable validation errors; an empty list means [template]
     * is valid. Ranges match `shared/protocol/aura_commands.json` and
     * [AuraHardwareProfile].
     */
    fun validate(template: WorkspaceTemplate): List<String> = validateTemplate(template)

    fun validateTemplate(template: WorkspaceTemplate): List<String> = companionValidate(template)

    fun isValid(template: WorkspaceTemplate): Boolean = validate(template).isEmpty()

    // ── JSON export / import ─────────────────────────────────────────────────

    /** Serializes the template with [templateId] as pretty standalone JSON. */
    fun exportJson(templateId: String): String? {
        val template = templateById(templateId)?.normalized() ?: return null
        return exportJson(template)
    }

    /** Serializes [template] as pretty standalone JSON. */
    fun exportJson(template: WorkspaceTemplate): String =
        AuraJson.pretty.encodeToString(template.normalized())

    fun exportTemplateJson(templateId: String): String? = exportJson(templateId)

    /**
     * Serializes the library as a JSON archive
     * (`{ "schemaVersion": 1, "templates": [...] }`).
     */
    fun exportAllJson(includeBuiltIn: Boolean = true): String {
        val templates = if (includeBuiltIn) allTemplates() else customTemplates()
        return AuraJson.pretty.encodeToString(TemplateArchive(templates = templates.map { it.normalized() }))
    }

    fun exportCustomJson(): String = exportAllJson(includeBuiltIn = false)

    /**
     * Imports a single template object, a JSON array of templates, or a
     * `{ "templates": [...] }` archive. Validation is atomic: if any template
     * is invalid, nothing is registered and [TemplateImportResult.Failure] is
     * returned. Identical copies of built-in templates are accepted as no-ops;
     * attempts to override a built-in with different content are rejected.
     */
    fun importJsonDetailed(json: String): TemplateImportResult {
        if (json.isBlank()) return TemplateImportResult.Failure(listOf("JSON payload is empty"))

        val element = runCatching { AuraJson.state.parseToJsonElement(json) }
            .getOrElse { error ->
                return TemplateImportResult.Failure(listOf("Invalid JSON: ${error.message ?: error::class.simpleName}"))
            }

        val decoded: List<WorkspaceTemplate> = runCatching {
            when (element) {
                is JsonArray -> AuraJson.state.decodeFromString(
                    ListSerializer(WorkspaceTemplate.serializer()),
                    element.toString(),
                )

                is JsonObject -> {
                    if (element.containsKey("templates")) {
                        AuraJson.state.decodeFromString(TemplateArchive.serializer(), element.toString()).templates
                    } else {
                        listOf(AuraJson.state.decodeFromString(WorkspaceTemplate.serializer(), element.toString()))
                    }
                }

                else -> error("Expected a JSON template object or array")
            }
        }.getOrElse { error ->
            return TemplateImportResult.Failure(
                listOf("Invalid template schema: ${error.message ?: error::class.simpleName}"),
            )
        }

        if (decoded.isEmpty()) {
            return TemplateImportResult.Failure(listOf("No templates found in JSON payload"))
        }

        val errors = mutableListOf<String>()
        val normalizedTemplates = mutableListOf<WorkspaceTemplate>()
        val seenIds = mutableSetOf<String>()

        decoded.forEachIndexed { index, template ->
            val prefix = if (decoded.size > 1) "templates[$index]: " else ""
            val normalized = template.normalized()
            val templateErrors = validate(template)
            if (templateErrors.isNotEmpty()) {
                errors += templateErrors.map { prefix + it }
            }
            if (!seenIds.add(normalized.id)) {
                errors += "${prefix}duplicate template id '${normalized.id}'"
            }
            val builtIn = BUILT_IN_TEMPLATES.firstOrNull { it.id == normalized.id }
            if (builtIn != null && builtIn != normalized) {
                errors += "${prefix}id '${normalized.id}' is reserved for a built-in template"
            }
            normalizedTemplates += normalized
        }

        if (errors.isNotEmpty()) return TemplateImportResult.Failure(errors)

        synchronized(lock) {
            normalizedTemplates.forEach { normalized ->
                if (isBuiltIn(normalized.id)) return@forEach
                val index = customTemplates.indexOfFirst { it.id.equals(normalized.id, ignoreCase = true) }
                if (index >= 0) customTemplates[index] = normalized else customTemplates.add(normalized)
            }
        }
        return TemplateImportResult.Success(normalizedTemplates)
    }

    /** Imports JSON and returns the first imported template, or `null` on failure. */
    fun importJson(json: String): WorkspaceTemplate? =
        (importJsonDetailed(json) as? TemplateImportResult.Success)?.template

    /** Imports JSON and returns every imported template, or an empty list on failure. */
    fun importAllJson(json: String): List<WorkspaceTemplate> =
        (importJsonDetailed(json) as? TemplateImportResult.Success)?.templates ?: emptyList()

    fun importTemplateJson(json: String): WorkspaceTemplate? = importJson(json)

    // ── Built-in catalog ─────────────────────────────────────────────────────

    companion object {
        const val ARCHIVE_SCHEMA_VERSION: Int = 1
        private const val MAX_ID_LENGTH: Int = 64
        private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")

        /** Normalizes a category label into lowercase snake_case. */
        fun normalizeCategory(raw: String): String =
            raw.trim().lowercase(Locale.US).replace(Regex("[\\s-]+"), "_")

        fun builtIns(): List<WorkspaceTemplate> = BUILT_IN_TEMPLATES

        fun builtInById(id: String): WorkspaceTemplate? {
            val key = id.trim().lowercase(Locale.US)
            return BUILT_IN_TEMPLATES.firstOrNull { it.id == key }
        }

        /** Validates a template against protocol and hardware bounds. */
        fun validate(template: WorkspaceTemplate): List<String> = companionValidate(template)

        fun validateTemplate(template: WorkspaceTemplate): List<String> = companionValidate(template)

        private fun companionValidate(template: WorkspaceTemplate): List<String> {
            val errors = mutableListOf<String>()

            val id = template.id.trim()
            if (id.isEmpty()) {
                errors += "id must not be blank"
            } else if (id.length > MAX_ID_LENGTH || !ID_REGEX.matches(id)) {
                errors += "id must be 1..$MAX_ID_LENGTH characters of letters, digits, '_' or '-' and start alphanumeric (got '$id')"
            }

            if (template.name.isBlank()) errors += "name must not be blank"
            if (template.category.isBlank()) errors += "category must not be blank"

            if (template.dimming !in AuraHardwareProfile.DIMMING_LEVELS) {
                errors += "dimming must be between ${AuraHardwareProfile.DIMMING_LEVELS.first} and " +
                    "${AuraHardwareProfile.DIMMING_LEVELS.last} (got ${template.dimming})"
            }

            if (template.refreshHz !in AuraHardwareProfile.REFRESH_RATES) {
                errors += "refreshHz must be one of ${AuraHardwareProfile.REFRESH_RATES.joinToString(", ")} " +
                    "(got ${template.refreshHz})"
            }

            if (template.windows.isEmpty()) {
                errors += "windows must contain at least one window"
            }

            template.windows.forEachIndexed { index, window ->
                val prefix = "windows[$index]"
                if (window.target.isBlank()) {
                    errors += "$prefix.target must not be blank"
                }
                validateOptionalRange(
                    errors = errors,
                    label = "$prefix.widthMeters",
                    value = window.widthMeters,
                    min = AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
                    max = AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
                )
                validateOptionalRange(
                    errors = errors,
                    label = "$prefix.aspectRatio",
                    value = window.aspectRatio,
                    min = AuraHardwareProfile.MIN_ASPECT_RATIO,
                    max = AuraHardwareProfile.MAX_ASPECT_RATIO,
                )
                validateOptionalRange(
                    errors = errors,
                    label = "$prefix.curveDeg",
                    value = window.curveDeg,
                    min = AuraHardwareProfile.MIN_CURVE_DEG,
                    max = AuraHardwareProfile.MAX_CURVE_DEG,
                )
            }

            return errors
        }

        private fun validateOptionalRange(
            errors: MutableList<String>,
            label: String,
            value: Float?,
            min: Float,
            max: Float,
        ) {
            if (value == null) return
            if (!value.isFinite() || value < min || value > max) {
                errors += "$label must be within $min..$max (got $value)"
            }
        }

        private fun window(
            target: String,
            kind: WindowKind,
            slot: WindowSlot,
            widthMeters: Float? = null,
            aspectRatio: Float? = null,
            curveDeg: Float? = null,
            title: String? = null,
        ): TemplateWindowSpec = TemplateWindowSpec(
            target = target,
            kind = kind,
            slot = slot,
            widthMeters = widthMeters,
            aspectRatio = aspectRatio,
            curveDeg = curveDeg,
            title = title,
        )

        private const val WIDE_ASPECT: Float = 16f / 10f
        private const val CINEMA_ASPECT: Float = 2.0f
        private const val TV_ASPECT: Float = 16f / 9f

        /** 12 curated multi-app XREAL Aura blueprints. */
        val BUILT_IN_TEMPLATES: List<WorkspaceTemplate> = listOf(
            WorkspaceTemplate(
                id = "full_stack_dev",
                name = "Full-Stack Dev Studio",
                category = "productivity",
                description = "Five-panel panoramic engineering arc with docs, repo, browser research and calendar at arm's reach.",
                mode = AuraMode.COMMAND_CENTER,
                layout = WorkspaceLayout.PANORAMIC_ARC,
                dimming = 2,
                refreshHz = 90,
                theme = ThemePresetId.PRISM_CYAN,
                windows = listOf(
                    window("https://github.com", WindowKind.WEB_PANEL, WindowSlot.CENTER, 1.10f, WIDE_ASPECT, 24f, "GitHub"),
                    window("https://docs.google.com", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.78f, WIDE_ASPECT, 24f, "Google Docs"),
                    window("https://stackoverflow.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.78f, WIDE_ASPECT, 24f, "Stack Overflow"),
                    window("com.google.android.gm", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.68f, WIDE_ASPECT, 18f, "Gmail"),
                    window("https://calendar.google.com", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.68f, WIDE_ASPECT, 18f, "Calendar"),
                ),
            ),
            WorkspaceTemplate(
                id = "day_trader_wall",
                name = "Day Trader Wall",
                category = "finance",
                description = "Tiered six-panel market wall with live charts, news feeds, watchlists and calendar reminders.",
                mode = AuraMode.COMMAND_CENTER,
                layout = WorkspaceLayout.TIERED_WALL,
                dimming = 2,
                refreshHz = 90,
                theme = ThemePresetId.OBSIDIAN_GOLD,
                windows = listOf(
                    window("https://www.tradingview.com", WindowKind.WEB_PANEL, WindowSlot.CENTER, 1.15f, 1.7f, 18f, "TradingView"),
                    window("https://www.bloomberg.com", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.95f, 1.7f, 18f, "Bloomberg"),
                    window("https://finance.yahoo.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.95f, 1.7f, 18f, "Yahoo Finance"),
                    window("https://www.google.com/finance", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.90f, WIDE_ASPECT, 16f, "Google Finance"),
                    window("https://calendar.google.com", WindowKind.WEB_PANEL, WindowSlot.UPPER, 0.75f, WIDE_ASPECT, 16f, "Calendar"),
                    window("com.google.android.gm", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.68f, WIDE_ASPECT, 16f, "Gmail"),
                ),
            ),
            WorkspaceTemplate(
                id = "movie_chat_lounge",
                name = "Movie & Chat Lounge",
                category = "cinema",
                description = "IMAX-scale hero screen at cinema blackout with Discord, music and a streaming browse panel tucked beside it.",
                mode = AuraMode.IMAX_CINEMA,
                layout = WorkspaceLayout.CINEMA_HERO,
                dimming = 5,
                refreshHz = 90,
                theme = ThemePresetId.BLOOD_CRIMSON,
                windows = listOf(
                    window("media:movie-night", WindowKind.MEDIA_PLAYER, WindowSlot.CENTER, 2.60f, CINEMA_ASPECT, 42f, "Movie Night"),
                    window("com.discord", WindowKind.ANDROID_APP, WindowSlot.RIGHT, 0.68f, WIDE_ASPECT, 24f, "Discord"),
                    window("com.spotify.music", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.60f, WIDE_ASPECT, 20f, "Spotify"),
                    window("https://www.netflix.com", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.72f, WIDE_ASPECT, 24f, "Netflix"),
                ),
            ),
            WorkspaceTemplate(
                id = "streamer_studio",
                name = "Streamer Studio",
                category = "creator",
                description = "Broadcast control wall with Twitch dashboard, Streamlabs alerts, YouTube studio, camera preview and chat.",
                mode = AuraMode.COMMAND_CENTER,
                layout = WorkspaceLayout.TIERED_WALL,
                dimming = 3,
                refreshHz = 90,
                theme = ThemePresetId.NEON_ARCADE,
                windows = listOf(
                    window("https://dashboard.twitch.tv", WindowKind.WEB_PANEL, WindowSlot.CENTER, 1.20f, 1.7f, 18f, "Twitch Dashboard"),
                    window("https://streamlabs.com", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.90f, 1.7f, 18f, "Streamlabs"),
                    window("https://www.youtube.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.90f, 1.7f, 18f, "YouTube Studio"),
                    window("com.android.camera", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.72f, WIDE_ASPECT, 16f, "Camera Preview"),
                    window("com.discord", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.68f, WIDE_ASPECT, 16f, "Discord"),
                ),
            ),
            WorkspaceTemplate(
                id = "sim_cockpit",
                name = "Sim Racing Cockpit",
                category = "gaming",
                description = "120Hz low-latency cockpit with the USB-C DP-In sim feed as hero and auxiliary streams left and right.",
                mode = AuraMode.HYPER_GAMING,
                layout = WorkspaceLayout.GAMING_COCKPIT,
                dimming = 4,
                refreshHz = 120,
                theme = ThemePresetId.BLOOD_CRIMSON,
                windows = listOf(
                    window("dp_in", WindowKind.DP_IN_STREAM, WindowSlot.CENTER, 1.80f, TV_ASPECT, 30f, "USB-C DP-In Sim Feed"),
                    window("https://www.twitch.tv", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.72f, WIDE_ASPECT, 30f, "Twitch"),
                    window("https://discord.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.72f, WIDE_ASPECT, 30f, "Discord"),
                    window("https://www.youtube.com", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.80f, WIDE_ASPECT, 24f, "YouTube"),
                ),
            ),
            WorkspaceTemplate(
                id = "research_desk",
                name = "Research Desk",
                category = "productivity",
                description = "Focus Pod with a centered reading pane, side-by-side papers, docs and calendar kept in layered depth.",
                mode = AuraMode.FOCUS_POD,
                layout = WorkspaceLayout.STACKED_FOCUS,
                dimming = 3,
                refreshHz = 90,
                theme = ThemePresetId.PURE_MINIMAL,
                windows = listOf(
                    window("https://scholar.google.com", WindowKind.WEB_PANEL, WindowSlot.CENTER, 1.05f, WIDE_ASPECT, 12f, "Google Scholar"),
                    window("https://arxiv.org", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.75f, WIDE_ASPECT, 12f, "arXiv"),
                    window("https://docs.google.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.75f, WIDE_ASPECT, 12f, "Research Notes"),
                    window("https://calendar.google.com", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.66f, WIDE_ASPECT, 12f, "Calendar"),
                    window("com.google.android.gm", WindowKind.ANDROID_APP, WindowSlot.UPPER, 0.68f, WIDE_ASPECT, 12f, "Gmail"),
                ),
            ),
            WorkspaceTemplate(
                id = "music_producer",
                name = "Music Producer Ring",
                category = "creative",
                description = "Carousel ring studio with Spotify, SoundCloud, YouTube references, Bandcamp crates and YouTube Music.",
                mode = AuraMode.COMMAND_CENTER,
                layout = WorkspaceLayout.CAROUSEL_RING,
                dimming = 1,
                refreshHz = 90,
                theme = ThemePresetId.NEON_ARCADE,
                windows = listOf(
                    window("https://open.spotify.com", WindowKind.WEB_PANEL, WindowSlot.CENTER, 0.95f, WIDE_ASPECT, 20f, "Spotify"),
                    window("https://soundcloud.com", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.80f, WIDE_ASPECT, 20f, "SoundCloud"),
                    window("https://www.youtube.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.85f, WIDE_ASPECT, 20f, "YouTube"),
                    window("com.google.android.apps.youtube.music", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.68f, WIDE_ASPECT, 20f, "YouTube Music"),
                    window("https://bandcamp.com", WindowKind.WEB_PANEL, WindowSlot.UPPER, 0.75f, WIDE_ASPECT, 20f, "Bandcamp"),
                ),
            ),
            WorkspaceTemplate(
                id = "sports_quad_box",
                name = "Sports Quad Box",
                category = "sports",
                description = "Four equal tiered panels for simultaneous game day coverage across ESPN, Fox Sports, CBS Sports and YouTube.",
                mode = AuraMode.COMMAND_CENTER,
                layout = WorkspaceLayout.TIERED_WALL,
                dimming = 3,
                refreshHz = 90,
                theme = ThemePresetId.OBSIDIAN_GOLD,
                windows = listOf(
                    window("https://www.espn.com", WindowKind.WEB_PANEL, WindowSlot.CENTER, 0.95f, 1.75f, 18f, "ESPN"),
                    window("https://www.foxsports.com", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.95f, 1.75f, 18f, "Fox Sports"),
                    window("https://www.cbssports.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.95f, 1.75f, 18f, "CBS Sports"),
                    window("https://www.youtube.com", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.95f, 1.75f, 18f, "YouTube"),
                ),
            ),
            WorkspaceTemplate(
                id = "retro_arcade",
                name = "Retro Arcade Rig",
                category = "gaming",
                description = "120Hz gaming cockpit mixing Blood XR worlds Aura Pulse and Aura Beats with Twitch and Discord side panels.",
                mode = AuraMode.HYPER_GAMING,
                layout = WorkspaceLayout.GAMING_COCKPIT,
                dimming = 4,
                refreshHz = 120,
                theme = ThemePresetId.NEON_ARCADE,
                windows = listOf(
                    window("aura-pulse", WindowKind.BLOOD_XR_WORLD, WindowSlot.CENTER, 1.25f, TV_ASPECT, 30f, "Aura Pulse"),
                    window("https://www.twitch.tv", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.72f, WIDE_ASPECT, 30f, "Twitch"),
                    window("aura-beats", WindowKind.BLOOD_XR_WORLD, WindowSlot.RIGHT, 1.00f, TV_ASPECT, 30f, "Aura Beats"),
                    window("com.discord", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.65f, WIDE_ASPECT, 24f, "Discord"),
                ),
            ),
            WorkspaceTemplate(
                id = "smart_home_wall",
                name = "Smart Home Wall",
                category = "smart_home",
                description = "Battery-friendly 72Hz Home Assistant wall with climate, calendar, weather and Messages at the perimeter.",
                mode = AuraMode.SPATIAL_PARTY,
                layout = WorkspaceLayout.TIERED_WALL,
                dimming = 1,
                refreshHz = 72,
                theme = ThemePresetId.PRISM_CYAN,
                windows = listOf(
                    window("http://homeassistant.local:8123", WindowKind.WEB_PANEL, WindowSlot.CENTER, 1.10f, WIDE_ASPECT, 18f, "Home Assistant"),
                    window("https://calendar.google.com", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.80f, WIDE_ASPECT, 18f, "Calendar"),
                    window("https://www.weather.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.80f, WIDE_ASPECT, 18f, "Weather"),
                    window("https://www.accuweather.com", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.75f, WIDE_ASPECT, 18f, "AccuWeather"),
                    window("com.google.android.apps.messaging", WindowKind.ANDROID_APP, WindowSlot.UPPER, 0.65f, WIDE_ASPECT, 18f, "Messages"),
                ),
            ),
            WorkspaceTemplate(
                id = "travel_cinema_pod",
                name = "Travel Cinema Pod",
                category = "travel",
                description = "72Hz IMAX cinema pod for flights and hotels with offline movies, maps, Netflix, Spotify and Mail.",
                mode = AuraMode.IMAX_CINEMA,
                layout = WorkspaceLayout.CINEMA_HERO,
                dimming = 5,
                refreshHz = 72,
                theme = ThemePresetId.OBSIDIAN_GOLD,
                windows = listOf(
                    window("media:inflight-cinema", WindowKind.MEDIA_PLAYER, WindowSlot.CENTER, 2.50f, CINEMA_ASPECT, 42f, "Inflight Cinema"),
                    window("https://www.google.com/maps", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.70f, WIDE_ASPECT, 24f, "Maps"),
                    window("https://www.netflix.com", WindowKind.WEB_PANEL, WindowSlot.RIGHT, 0.72f, WIDE_ASPECT, 24f, "Netflix"),
                    window("https://open.spotify.com", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.62f, WIDE_ASPECT, 20f, "Spotify"),
                    window("com.google.android.gm", WindowKind.ANDROID_APP, WindowSlot.LOWER, 0.62f, WIDE_ASPECT, 20f, "Gmail"),
                ),
            ),
            WorkspaceTemplate(
                id = "bloodxr_creator",
                name = "Blood XR Creator Deck",
                category = "blood_xr",
                description = "Spatial Sandbox carousel around the Aura Stage world with camera capture, Twitch, YouTube and Docs for content creators.",
                mode = AuraMode.SPATIAL_PARTY,
                layout = WorkspaceLayout.CAROUSEL_RING,
                dimming = 1,
                refreshHz = 90,
                theme = ThemePresetId.BLOOD_CRIMSON,
                windows = listOf(
                    window("blood-aura", WindowKind.BLOOD_XR_WORLD, WindowSlot.CENTER, 1.25f, TV_ASPECT, 24f, "Aura Stage"),
                    window("https://www.twitch.tv", WindowKind.WEB_PANEL, WindowSlot.LEFT, 0.78f, WIDE_ASPECT, 20f, "Twitch"),
                    window("com.android.camera", WindowKind.ANDROID_APP, WindowSlot.RIGHT, 0.68f, WIDE_ASPECT, 20f, "Camera"),
                    window("https://www.youtube.com", WindowKind.WEB_PANEL, WindowSlot.LOWER, 0.85f, WIDE_ASPECT, 20f, "YouTube"),
                    window("https://docs.google.com", WindowKind.WEB_PANEL, WindowSlot.UPPER, 0.72f, WIDE_ASPECT, 20f, "Content Docs"),
                ),
            ),
        )
    }
}
