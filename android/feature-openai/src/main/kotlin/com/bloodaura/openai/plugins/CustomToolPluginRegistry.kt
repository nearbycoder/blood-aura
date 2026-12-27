package com.bloodaura.openai.plugins

import com.bloodaura.openai.AuraToolDefinitions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

// ───────────────────────────────── Manifest & tool model ─────────────────────────────────

/** Capabilities a community plugin can request. Grants are always explicit and revocable. */
@Serializable
enum class PluginPermission {
    WORKSPACE_READ,
    WORKSPACE_WRITE,
    NETWORK_LAN,
    AUDIO_NOTIFY,
    CLIPBOARD_READ,
    SMART_HOME,
}

@Serializable
enum class ToolParamType {
    STRING,
    INTEGER,
    NUMBER,
    BOOLEAN,
    ENUM,
    ARRAY,
}

/**
 * Declarative description of one argument accepted by a custom plugin tool.
 * Numeric bounds apply to INTEGER/NUMBER, [maxLength]/[regex] apply to STRING,
 * [enumValues] applies to ENUM and ARRAY-of-ENUM, and [minItems]/[maxItems] apply to ARRAY.
 */
@Serializable
data class ToolParamSpec(
    val name: String,
    val type: ToolParamType,
    val description: String = "",
    val required: Boolean = false,
    val enumValues: List<String> = emptyList(),
    val min: Double? = null,
    val max: Double? = null,
    val maxLength: Int? = null,
    val regex: String? = null,
    val minItems: Int? = null,
    val maxItems: Int? = null,
    val itemType: ToolParamType? = null,
)

@Serializable
data class CustomToolDefinition(
    val name: String,
    val description: String = "",
    val parameters: List<ToolParamSpec> = emptyList(),
    val requiresUserConfirmation: Boolean = false,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val requiredPermission: PluginPermission? = null,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 5_000L
    }
}

@Serializable
data class ToolPluginManifest(
    val pluginId: String,
    val version: String,
    val author: String,
    val displayName: String,
    val permissions: Set<PluginPermission> = emptySet(),
    val tools: List<CustomToolDefinition> = emptyList(),
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

// ───────────────────────────────── Manifest validation ─────────────────────────────────

/** Result of validating a manifest before registration or import. */
data class PluginValidationResult(
    val errors: List<String>,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Validates plugin manifests and tool definitions. Tool names are restricted to
 * `^[a-z][a-z0-9_]{2,47}$` and may never shadow Blood Aura's 24 core commands.
 */
object PluginManifestValidator {
    const val MAX_TOOLS_PER_PLUGIN: Int = 64
    const val MAX_PARAMS_PER_TOOL: Int = 32
    const val MAX_DESCRIPTION_LENGTH: Int = 512
    const val MIN_TIMEOUT_MS: Long = 1L
    const val MAX_TIMEOUT_MS: Long = 60_000L

    val IDENTIFIER_REGEX: Regex = Regex("^[a-z][a-z0-9_]{2,47}$")
    val TOOL_NAME_REGEX: Regex = IDENTIFIER_REGEX
    val PARAM_NAME_REGEX: Regex = Regex("^[a-zA-Z_][a-zA-Z0-9_]{0,63}$")

    /** All 24 built-in Blood Aura voice commands that plugins must never override. */
    val RESERVED_TOOL_NAMES: Set<String> = AuraToolDefinitions.toolNames().toSet()

    fun validate(
        manifest: ToolPluginManifest,
        reservedToolNames: Set<String> = RESERVED_TOOL_NAMES,
    ): PluginValidationResult = PluginValidationResult(validateErrors(manifest, reservedToolNames))

    fun validateErrors(
        manifest: ToolPluginManifest,
        reservedToolNames: Set<String> = RESERVED_TOOL_NAMES,
    ): List<String> {
        val errors = mutableListOf<String>()

        if (manifest.schemaVersion != ToolPluginManifest.CURRENT_SCHEMA_VERSION) {
            errors += "Unsupported manifest schemaVersion ${manifest.schemaVersion}; expected ${ToolPluginManifest.CURRENT_SCHEMA_VERSION}"
        }
        if (!IDENTIFIER_REGEX.matches(manifest.pluginId)) {
            errors += "Invalid pluginId '${manifest.pluginId}': must match $IDENTIFIER_REGEX"
        }
        if (manifest.version.isBlank()) errors += "Manifest version must not be blank"
        if (manifest.author.isBlank()) errors += "Manifest author must not be blank"
        if (manifest.displayName.isBlank()) errors += "Manifest displayName must not be blank"
        if (manifest.displayName.length > 80) errors += "Manifest displayName is too long (max 80 characters)"
        if (manifest.tools.isEmpty()) errors += "Manifest must declare at least one tool"
        if (manifest.tools.size > MAX_TOOLS_PER_PLUGIN) {
            errors += "Manifest declares ${manifest.tools.size} tools; maximum is $MAX_TOOLS_PER_PLUGIN"
        }

        val seenToolNames = mutableSetOf<String>()
        manifest.tools.forEach { tool ->
            if (!TOOL_NAME_REGEX.matches(tool.name)) {
                errors += "Invalid tool name '${tool.name}': must match $TOOL_NAME_REGEX"
            }
            if (tool.name in reservedToolNames) {
                errors += "Tool name '${tool.name}' is reserved for a Blood Aura core command"
            }
            if (!seenToolNames.add(tool.name)) {
                errors += "Duplicate tool name '${tool.name}' in manifest"
            }
            if (tool.description.isBlank()) {
                errors += "Tool '${tool.name}' must have a non-blank description"
            } else if (tool.description.length > MAX_DESCRIPTION_LENGTH) {
                errors += "Tool '${tool.name}' description exceeds $MAX_DESCRIPTION_LENGTH characters"
            }
            if (tool.timeoutMs !in MIN_TIMEOUT_MS..MAX_TIMEOUT_MS) {
                errors += "Tool '${tool.name}' timeoutMs=${tool.timeoutMs} must be between $MIN_TIMEOUT_MS and $MAX_TIMEOUT_MS"
            }
            if (tool.requiredPermission != null && tool.requiredPermission !in manifest.permissions) {
                errors += "Tool '${tool.name}' requires ${tool.requiredPermission} which is not declared in manifest permissions"
            }
            if (tool.parameters.size > MAX_PARAMS_PER_TOOL) {
                errors += "Tool '${tool.name}' declares ${tool.parameters.size} parameters; maximum is $MAX_PARAMS_PER_TOOL"
            }

            val seenParams = mutableSetOf<String>()
            tool.parameters.forEach { param ->
                val prefix = "Tool '${tool.name}' parameter '${param.name}'"
                if (!PARAM_NAME_REGEX.matches(param.name)) {
                    errors += "Invalid parameter name '${param.name}' on tool '${tool.name}': must match $PARAM_NAME_REGEX"
                }
                if (!seenParams.add(param.name)) {
                    errors += "Duplicate parameter '${param.name}' on tool '${tool.name}'"
                }
                if (param.description.length > MAX_DESCRIPTION_LENGTH) {
                    errors += "$prefix description exceeds $MAX_DESCRIPTION_LENGTH characters"
                }
                if (param.type == ToolParamType.ENUM && param.enumValues.isEmpty()) {
                    errors += "$prefix of type ENUM must declare enumValues"
                }
                if (param.type == ToolParamType.ARRAY && param.itemType == ToolParamType.ARRAY) {
                    errors += "$prefix cannot use nested ARRAY itemType"
                }
                if (param.itemType == ToolParamType.ENUM && param.enumValues.isEmpty()) {
                    errors += "$prefix with ENUM itemType must declare enumValues"
                }
                if (param.enumValues.isNotEmpty() && param.enumValues.distinct().size != param.enumValues.size) {
                    errors += "$prefix has duplicate enumValues"
                }
                if (param.min != null && !param.min.isFinite()) {
                    errors += "$prefix min must be finite"
                }
                if (param.max != null && !param.max.isFinite()) {
                    errors += "$prefix max must be finite"
                }
                if (param.min != null && param.max != null && param.min > param.max) {
                    errors += "$prefix min (${param.min}) must not exceed max (${param.max})"
                }
                if (param.maxLength != null && param.maxLength < 1) {
                    errors += "$prefix maxLength must be positive"
                }
                if (param.minItems != null && param.minItems < 0) {
                    errors += "$prefix minItems must not be negative"
                }
                if (param.maxItems != null && param.maxItems < 0) {
                    errors += "$prefix maxItems must not be negative"
                }
                if (param.minItems != null && param.maxItems != null && param.minItems > param.maxItems) {
                    errors += "$prefix minItems (${param.minItems}) must not exceed maxItems (${param.maxItems})"
                }
                param.regex?.let { pattern ->
                    try {
                        Regex(pattern)
                    } catch (e: Exception) {
                        errors += "$prefix has invalid regex '$pattern': ${e.message ?: "syntax error"}"
                    }
                }
            }
        }
        return errors
    }

    fun validateManifest(manifest: ToolPluginManifest): List<String> {
        return validateErrors(manifest)
    }
}

// ───────────────────────────────── Sandboxed argument validation ─────────────────────────────────

sealed class ToolArgumentValidationResult {
    abstract val isValid: Boolean
    abstract val errors: List<String>

    data class Valid(val arguments: JsonObject) : ToolArgumentValidationResult() {
        override val isValid: Boolean = true
        override val errors: List<String> = emptyList()
    }

    data class Invalid(override val errors: List<String>) : ToolArgumentValidationResult() {
        override val isValid: Boolean = false
    }
}

/**
 * Pure, sandboxed validator for OpenAI tool-call arguments. It never trusts model
 * output: unknown fields are rejected, primitives are type-checked strictly, and
 * all declared bounds/enums/patterns are enforced before a plugin handler runs.
 */
object ToolArgumentValidator {

    private val INTEGER_LITERAL = Regex("^-?\\d+$")

    fun validate(
        tool: CustomToolDefinition,
        arguments: JsonObject,
    ): ToolArgumentValidationResult = validate(tool.parameters, arguments)

    fun validate(
        parameters: List<ToolParamSpec>,
        arguments: JsonObject,
    ): ToolArgumentValidationResult {
        val errors = mutableListOf<String>()
        val specsByName = parameters.associateBy { it.name }

        arguments.keys.forEach { key ->
            if (key !in specsByName) {
                errors += "Unknown argument '$key'"
            }
        }

        parameters.forEach { spec ->
            val value = arguments[spec.name]
            if (value == null) {
                if (spec.required) errors += "Missing required argument '${spec.name}'"
                return@forEach
            }
            if (value is JsonNull) {
                errors += "Argument '${spec.name}' must not be null"
                return@forEach
            }
            validateValue(spec, value, spec.name, errors)
        }

        return if (errors.isEmpty()) {
            ToolArgumentValidationResult.Valid(arguments)
        } else {
            ToolArgumentValidationResult.Invalid(errors)
        }
    }

    fun validateJson(
        tool: CustomToolDefinition,
        argumentsJson: String,
    ): ToolArgumentValidationResult {
        val element: JsonElement = try {
            Json.parseToJsonElement(argumentsJson.ifBlank { "{}" })
        } catch (e: Exception) {
            return ToolArgumentValidationResult.Invalid(
                listOf("Invalid JSON arguments: ${e.message ?: "parse error"}"),
            )
        }
        if (element !is JsonObject) {
            return ToolArgumentValidationResult.Invalid(listOf("Tool arguments must be a JSON object"))
        }
        return validate(tool, element)
    }

    private fun validateValue(
        spec: ToolParamSpec,
        value: JsonElement,
        path: String,
        errors: MutableList<String>,
    ) {
        when (spec.type) {
            ToolParamType.STRING -> validateString(spec, value, path, errors)
            ToolParamType.INTEGER -> validateInteger(spec, value, path, errors)
            ToolParamType.NUMBER -> validateNumber(spec, value, path, errors)
            ToolParamType.BOOLEAN -> validateBoolean(value, path, errors)
            ToolParamType.ENUM -> validateEnum(spec, value, path, errors)
            ToolParamType.ARRAY -> validateArray(spec, value, path, errors)
        }
    }

    private fun validateString(
        spec: ToolParamSpec,
        value: JsonElement,
        path: String,
        errors: MutableList<String>,
    ) {
        val primitive = value as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            errors += "Argument '$path' must be a string"
            return
        }
        val text = primitive.content
        spec.maxLength?.let { maxLength ->
            if (text.length > maxLength) {
                errors += "Argument '$path' exceeds maxLength $maxLength"
            }
        }
        spec.regex?.let { pattern ->
            try {
                if (!Regex(pattern).containsMatchIn(text)) {
                    errors += "Argument '$path' does not match pattern '$pattern'"
                }
            } catch (e: Exception) {
                errors += "Argument '$path' has invalid pattern '$pattern'"
            }
        }
    }

    private fun validateInteger(
        spec: ToolParamSpec,
        value: JsonElement,
        path: String,
        errors: MutableList<String>,
    ) {
        val primitive = value as? JsonPrimitive
        val content = primitive?.contentOrNull
        if (primitive == null || primitive.isString || content == null || !INTEGER_LITERAL.matches(content)) {
            errors += "Argument '$path' must be an integer"
            return
        }
        val parsed = content.toLongOrNull()
        if (parsed == null) {
            errors += "Argument '$path' is outside the supported integer range"
            return
        }
        validateNumericRange(spec, parsed.toDouble(), path, errors)
    }

    private fun validateNumber(
        spec: ToolParamSpec,
        value: JsonElement,
        path: String,
        errors: MutableList<String>,
    ) {
        val primitive = value as? JsonPrimitive
        val content = primitive?.contentOrNull
        val parsed = if (primitive != null && !primitive.isString && content != null) {
            content.toDoubleOrNull()
        } else {
            null
        }
        if (parsed == null || !parsed.isFinite()) {
            errors += "Argument '$path' must be a finite number"
            return
        }
        validateNumericRange(spec, parsed, path, errors)
    }

    private fun validateNumericRange(
        spec: ToolParamSpec,
        value: Double,
        path: String,
        errors: MutableList<String>,
    ) {
        spec.min?.let { min ->
            if (value < min) errors += "Argument '$path' must be >= $min"
        }
        spec.max?.let { max ->
            if (value > max) errors += "Argument '$path' must be <= $max"
        }
    }

    private fun validateBoolean(
        value: JsonElement,
        path: String,
        errors: MutableList<String>,
    ) {
        val primitive = value as? JsonPrimitive
        if (primitive == null || primitive.isString || (primitive.content != "true" && primitive.content != "false")) {
            errors += "Argument '$path' must be a boolean"
        }
    }

    private fun validateEnum(
        spec: ToolParamSpec,
        value: JsonElement,
        path: String,
        errors: MutableList<String>,
    ) {
        val primitive = value as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            errors += "Argument '$path' must be a string enum value"
            return
        }
        if (primitive.content !in spec.enumValues) {
            errors += "Argument '$path' must be one of ${spec.enumValues}"
        }
    }

    private fun validateArray(
        spec: ToolParamSpec,
        value: JsonElement,
        path: String,
        errors: MutableList<String>,
    ) {
        val array = value as? JsonArray
        if (array == null) {
            errors += "Argument '$path' must be an array"
            return
        }
        spec.minItems?.let { minItems ->
            if (array.size < minItems) errors += "Argument '$path' must contain at least $minItems items"
        }
        spec.maxItems?.let { maxItems ->
            if (array.size > maxItems) errors += "Argument '$path' must contain at most $maxItems items"
        }
        val itemSpec = spec.copy(
            type = spec.itemType ?: ToolParamType.STRING,
            required = true,
            minItems = null,
            maxItems = null,
        )
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            if (element is JsonNull) {
                errors += "Argument '$itemPath' must not be null"
            } else {
                validateValue(itemSpec, element, itemPath, errors)
            }
        }
    }
}

// ───────────────────────────────── OpenAI schema export ─────────────────────────────────

/** Compiles custom tool definitions into OpenAI Responses API function-tool JSON. */
object OpenAiToolSchemaExporter {

    fun exportTool(tool: CustomToolDefinition): JsonObject = buildJsonObject {
        put("type", "function")
        put("name", tool.name)
        put("description", tool.description)
        put("parameters", exportParameters(tool.parameters))
    }

    fun exportParameters(parameters: List<ToolParamSpec>): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            parameters.forEach { spec ->
                put(spec.name, exportParameterSchema(spec))
            }
        }
        val required = parameters.filter { it.required }.map { it.name }
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(it) } })
        }
    }

    fun exportParametersSchema(spec: ToolParamSpec): JsonObject = exportParameterSchema(spec)

    private fun exportParameterSchema(spec: ToolParamSpec): JsonObject = buildJsonObject {
        if (spec.description.isNotBlank()) {
            put("description", spec.description)
        }
        when (spec.type) {
            ToolParamType.STRING -> {
                put("type", "string")
                spec.maxLength?.let { put("maxLength", it) }
                spec.regex?.let { put("pattern", it) }
            }
            ToolParamType.INTEGER -> {
                put("type", "integer")
                spec.min?.let { put("minimum", it) }
                spec.max?.let { put("maximum", it) }
            }
            ToolParamType.NUMBER -> {
                put("type", "number")
                spec.min?.let { put("minimum", it) }
                spec.max?.let { put("maximum", it) }
            }
            ToolParamType.BOOLEAN -> put("type", "boolean")
            ToolParamType.ENUM -> {
                put("type", "string")
                put("enum", buildJsonArray { spec.enumValues.forEach { add(it) } })
            }
            ToolParamType.ARRAY -> {
                put("type", "array")
                put("items", exportArrayItemsSchema(spec))
                spec.minItems?.let { put("minItems", it) }
                spec.maxItems?.let { put("maxItems", it) }
            }
        }
    }

    private fun exportArrayItemsSchema(spec: ToolParamSpec): JsonObject {
        val itemType = spec.itemType ?: ToolParamType.STRING
        if (itemType == ToolParamType.ARRAY) {
            return buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
            }
        }
        return exportParameterSchema(
            spec.copy(
                type = itemType,
                description = "",
                required = false,
                minItems = null,
                maxItems = null,
            ),
        )
    }

    fun exportManifest(manifest: ToolPluginManifest): JsonArray = buildJsonArray {
        manifest.tools.forEach { tool -> add(exportTool(tool)) }
    }

    fun exportAll(manifests: Iterable<ToolPluginManifest>): JsonArray = buildJsonArray {
        manifests.forEach { manifest ->
            manifest.tools.forEach { tool -> add(exportTool(tool)) }
        }
    }
}

// ───────────────────────────────── Manifest JSON codec ─────────────────────────────────

sealed class ManifestDecodeResult {
    data class Success(val manifest: ToolPluginManifest) : ManifestDecodeResult()
    data class Failure(val errors: List<String>) : ManifestDecodeResult()
}

/** JSON import/export for community plugin manifests. */
object ToolPluginManifestCodec {

    private val compactJson = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    private val prettyJson = Json {
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
    }

    fun encode(manifest: ToolPluginManifest, prettyPrint: Boolean = false): String {
        return (if (prettyPrint) prettyJson else compactJson).encodeToString(
            ToolPluginManifest.serializer(),
            manifest,
        )
    }

    fun decode(
        json: String,
        validate: Boolean = true,
        reservedToolNames: Set<String> = PluginManifestValidator.RESERVED_TOOL_NAMES,
    ): ManifestDecodeResult {
        if (json.isBlank()) {
            return ManifestDecodeResult.Failure(listOf("Manifest JSON must not be blank"))
        }
        val manifest = try {
            compactJson.decodeFromString(ToolPluginManifest.serializer(), json)
        } catch (e: Exception) {
            return ManifestDecodeResult.Failure(
                listOf("Invalid plugin manifest JSON: ${e.message ?: "parse error"}"),
            )
        }
        if (validate) {
            val errors = PluginManifestValidator.validateErrors(manifest, reservedToolNames)
            if (errors.isNotEmpty()) return ManifestDecodeResult.Failure(errors)
        }
        return ManifestDecodeResult.Success(manifest)
    }
}

// ───────────────────────────────── Execution types ─────────────────────────────────

data class ToolInvocation(
    val pluginId: String,
    val manifest: ToolPluginManifest,
    val tool: CustomToolDefinition,
    val arguments: JsonObject,
)

typealias CustomToolHandler = suspend (ToolInvocation) -> String

enum class ToolFailureReason {
    UNKNOWN_PLUGIN,
    PLUGIN_DISABLED,
    UNKNOWN_TOOL,
    PERMISSION_DENIED,
    CONFIRMATION_REQUIRED,
    INVALID_ARGUMENTS,
    RATE_LIMITED,
    TIMEOUT,
    EXECUTION_ERROR,
}

sealed class ToolExecutionResult {
    abstract val ok: Boolean

    data class Success(
        val output: String,
        val durationMs: Long = 0L,
    ) : ToolExecutionResult() {
        override val ok: Boolean = true
    }

    data class Failure(
        val reason: ToolFailureReason,
        val message: String,
        val errors: List<String> = emptyList(),
        val durationMs: Long = 0L,
    ) : ToolExecutionResult() {
        override val ok: Boolean = false
    }
}

sealed class PluginRegistrationResult {
    data class Success(val pluginId: String, val toolNames: List<String>) : PluginRegistrationResult()
    data class Failure(val errors: List<String>) : PluginRegistrationResult()
}

/** Immutable snapshot of one registered plugin for UI/diagnostics. */
data class PluginSummary(
    val pluginId: String,
    val manifest: ToolPluginManifest,
    val enabled: Boolean,
    val grantedPermissions: Set<PluginPermission>,
    val toolNames: List<String>,
    val callsInCurrentWindow: Int,
    val totalCalls: Long,
    val failedCalls: Long,
    val lastError: String? = null,
)

/** Immutable registry snapshot exposed as [CustomToolPluginRegistry.state]. */
data class PluginRegistryState(
    val plugins: Map<String, PluginSummary> = emptyMap(),
    val toolCount: Int = 0,
    val enabledToolCount: Int = 0,
) {
    val pluginCount: Int get() = plugins.size
    val enabledPluginCount: Int get() = plugins.values.count { it.enabled }
}

// ───────────────────────────────── Execution sandbox / registry ─────────────────────────────────

/**
 * Registry and execution sandbox for community OpenAI tool plugins.
 *
 * Guarantees:
 * - All 24 built-in Blood Aura command names are permanently reserved (and tool names are
 *   unique across plugins).
 * - Arguments are validated against the declared JSON schema before any handler runs.
 * - Explicit permission grants, per-tool confirmation gates, per-plugin rolling rate limit
 *   (calls per 60s), and coroutine timeouts are enforced.
 * - Handler exceptions/timeouts are isolated into [ToolExecutionResult.Failure] so a buggy
 *   plugin can never crash the voice loop.
 */
class CustomToolPluginRegistry(
    private val reservedToolNames: Set<String> = PluginManifestValidator.RESERVED_TOOL_NAMES,
    private val maxCallsPerMinute: Int = DEFAULT_MAX_CALLS_PER_MINUTE,
    private val maxPlugins: Int = DEFAULT_MAX_PLUGINS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(maxCallsPerMinute > 0) { "maxCallsPerMinute must be positive" }
        require(maxPlugins > 0) { "maxPlugins must be positive" }
    }

    private class Entry(
        val manifest: ToolPluginManifest,
        var handler: CustomToolHandler,
        var enabled: Boolean,
        var grantedPermissions: Set<PluginPermission>,
    ) {
        val timestamps: ArrayDeque<Long> = ArrayDeque()
        var totalCalls: Long = 0L
        var failedCalls: Long = 0L
        var lastError: String? = null
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()

    private val _state = MutableStateFlow(PluginRegistryState())
    val state: StateFlow<PluginRegistryState> = _state.asStateFlow()

    // ── Registration / lifecycle ──

    fun register(
        manifest: ToolPluginManifest,
        handler: CustomToolHandler,
        grantedPermissions: Set<PluginPermission> = manifest.permissions,
        enabled: Boolean = true,
    ): PluginRegistrationResult {
        val errors = mutableListOf<String>()
        errors += PluginManifestValidator.validateErrors(manifest, reservedToolNames)

        val undeclaredGrants = grantedPermissions - manifest.permissions
        if (undeclaredGrants.isNotEmpty()) {
            errors += "Cannot grant permissions not declared in manifest: $undeclaredGrants"
        }
        if (errors.isNotEmpty()) {
            return PluginRegistrationResult.Failure(errors)
        }

        synchronized(lock) {
            val existing = entries[manifest.pluginId]
            if (existing == null && entries.size >= maxPlugins) {
                return PluginRegistrationResult.Failure(
                    listOf("Plugin limit reached ($maxPlugins); unregister a plugin first"),
                )
            }
            val collidingNames = mutableListOf<String>()
            entries.forEach { (otherId, other) ->
                if (otherId == manifest.pluginId) return@forEach
                val otherTools = other.manifest.tools.map { it.name }.toSet()
                manifest.tools.forEach { tool ->
                    if (tool.name in otherTools) {
                        collidingNames += "${tool.name} (already provided by '$otherId')"
                    }
                }
            }
            if (collidingNames.isNotEmpty()) {
                return PluginRegistrationResult.Failure(
                    collidingNames.map { "Tool name collision: $it" },
                )
            }

            val entry = Entry(
                manifest = manifest,
                handler = handler,
                enabled = enabled,
                grantedPermissions = grantedPermissions.intersect(manifest.permissions),
            )
            entries[manifest.pluginId] = entry
            publishStateLocked()
        }
        return PluginRegistrationResult.Success(manifest.pluginId, manifest.tools.map { it.name })
    }

    fun unregister(pluginId: String): Boolean {
        synchronized(lock) {
            val removed = entries.remove(pluginId) != null
            if (removed) publishStateLocked()
            return removed
        }
    }

    fun setEnabled(pluginId: String, enabled: Boolean): Boolean {
        synchronized(lock) {
            val entry = entries[pluginId] ?: return false
            entry.enabled = enabled
            publishStateLocked()
            return true
        }
    }

    fun isEnabled(pluginId: String): Boolean = synchronized(lock) { entries[pluginId]?.enabled == true }

    fun isRegistered(pluginId: String): Boolean = synchronized(lock) { entries.containsKey(pluginId) }

    fun manifest(pluginId: String): ToolPluginManifest? = synchronized(lock) { entries[pluginId]?.manifest }

    fun registeredPluginIds(): List<String> = synchronized(lock) { entries.keys.toList() }

    fun allToolNames(): List<String> = synchronized(lock) {
        entries.values.flatMap { entry -> entry.manifest.tools.map { it.name } }
    }

    fun enabledToolNames(): List<String> = synchronized(lock) {
        entries.values.filter { it.enabled }.flatMap { entry -> entry.manifest.tools.map { it.name } }
    }

    // ── Permissions ──

    fun grantedPermissions(pluginId: String): Set<PluginPermission> = synchronized(lock) {
        entries[pluginId]?.grantedPermissions ?: emptySet()
    }

    fun hasPermission(pluginId: String, permission: PluginPermission): Boolean = synchronized(lock) {
        entries[pluginId]?.let { entry ->
            entry.enabled && permission in entry.grantedPermissions
        } == true
    }

    /**
     * Grants requested permissions to an existing plugin. Permissions not declared by the
     * manifest are ignored, so a plugin can never gain more capability than it asked for.
     */
    fun grantPermissions(pluginId: String, permissions: Set<PluginPermission>): Boolean {
        synchronized(lock) {
            val entry = entries[pluginId] ?: return false
            val allowed = permissions.intersect(entry.manifest.permissions)
            entry.grantedPermissions = entry.grantedPermissions + allowed
            publishStateLocked()
            return true
        }
    }

    fun revokePermissions(pluginId: String, permissions: Set<PluginPermission>): Boolean {
        synchronized(lock) {
            val entry = entries[pluginId] ?: return false
            entry.grantedPermissions = entry.grantedPermissions - permissions
            publishStateLocked()
            return true
        }
    }

    /** Clears recorded rate-limit timestamps for a plugin (e.g. manual user retry). */
    fun resetRateLimit(pluginId: String): Boolean {
        synchronized(lock) {
            val entry = entries[pluginId] ?: return false
            entry.timestamps.clear()
            publishStateLocked()
            return true
        }
    }

    // ── Manifest JSON import/export ──

    fun exportManifestJson(pluginId: String, prettyPrint: Boolean = true): String? {
        val manifest = manifest(pluginId) ?: return null
        return ToolPluginManifestCodec.encode(manifest, prettyPrint)
    }

    fun importManifestJson(json: String): ManifestDecodeResult =
        ToolPluginManifestCodec.decode(json, validate = true, reservedToolNames = reservedToolNames)

    fun exportAllManifestsJson(): JsonArray = buildJsonArray {
        val manifests = synchronized(lock) { entries.values.map { it.manifest } }
        manifests.forEach { manifest ->
            add(Json.parseToJsonElement(ToolPluginManifestCodec.encode(manifest, prettyPrint = false)))
        }
    }

    // ── OpenAI schema export ──

    /** Tool schemas for all enabled plugins, ready to append to `AuraToolDefinitions.toolsJson()`. */
    fun openAiToolsJson(): JsonArray = buildJsonArray {
        val manifests = synchronized(lock) {
            entries.values.filter { it.enabled }.map { it.manifest }
        }
        manifests.forEach { manifest ->
            manifest.tools.forEach { tool -> add(OpenAiToolSchemaExporter.exportTool(tool)) }
        }
    }

    /** Core Blood Aura tools followed by enabled plugin tools (names are guaranteed unique). */
    fun mergedToolsJson(): JsonArray = buildJsonArray {
        AuraToolDefinitions.toolsJson().forEach { add(it) }
        openAiToolsJson().forEach { add(it) }
    }

    fun mergedToolsJson(coreTools: JsonArray, includeCore: Boolean = true): JsonArray = buildJsonArray {
        if (includeCore) coreTools.forEach { add(it) }
        openAiToolsJson().forEach { add(it) }
    }

    // ── Execution ──

    suspend fun execute(
        pluginId: String,
        toolName: String,
        arguments: JsonObject = JsonObject(emptyMap()),
        userConfirmed: Boolean = false,
    ): ToolExecutionResult {
        val entry = synchronized(lock) { entries[pluginId] }
            ?: return ToolExecutionResult.Failure(
                ToolFailureReason.UNKNOWN_PLUGIN,
                "Unknown plugin '$pluginId'",
            )
        return executeEntry(entry, pluginId, toolName, arguments, userConfirmed)
    }

    /** Resolves a tool by its globally unique OpenAI function name across all registered plugins. */
    suspend fun executeTool(
        toolName: String,
        arguments: JsonObject = JsonObject(emptyMap()),
        userConfirmed: Boolean = false,
    ): ToolExecutionResult {
        val resolved = synchronized(lock) {
            entries.values.firstOrNull { entry -> entry.manifest.tools.any { it.name == toolName } }
        } ?: return ToolExecutionResult.Failure(
            ToolFailureReason.UNKNOWN_TOOL,
            "Unknown plugin tool '$toolName'",
        )
        return executeEntry(resolved, resolved.manifest.pluginId, toolName, arguments, userConfirmed)
    }

    suspend fun executeJson(
        pluginId: String,
        toolName: String,
        argumentsJson: String,
        userConfirmed: Boolean = false,
    ): ToolExecutionResult {
        val entry = synchronized(lock) { entries[pluginId] }
            ?: return ToolExecutionResult.Failure(
                ToolFailureReason.UNKNOWN_PLUGIN,
                "Unknown plugin '$pluginId'",
            )
        return executeJsonOnEntry(entry, pluginId, toolName, argumentsJson, userConfirmed)
    }

    suspend fun executeToolJson(
        toolName: String,
        argumentsJson: String,
        userConfirmed: Boolean = false,
    ): ToolExecutionResult {
        val resolved = synchronized(lock) {
            entries.values.firstOrNull { entry -> entry.manifest.tools.any { it.name == toolName } }
        } ?: return ToolExecutionResult.Failure(
            ToolFailureReason.UNKNOWN_TOOL,
            "Unknown plugin tool '$toolName'",
        )
        return executeJsonOnEntry(
            resolved,
            resolved.manifest.pluginId,
            toolName,
            argumentsJson,
            userConfirmed,
        )
    }

    private suspend fun executeJsonOnEntry(
        entry: Entry,
        pluginId: String,
        toolName: String,
        argumentsJson: String,
        userConfirmed: Boolean,
    ): ToolExecutionResult {
        val tool = entry.manifest.tools.firstOrNull { it.name == toolName }
        if (tool == null) {
            return ToolExecutionResult.Failure(
                ToolFailureReason.UNKNOWN_TOOL,
                "Plugin '$pluginId' has no tool '$toolName'",
            )
        }
        return when (val parsed = ToolArgumentValidator.validateJson(tool, argumentsJson)) {
            is ToolArgumentValidationResult.Valid -> executeEntry(entry, pluginId, toolName, parsed.arguments, userConfirmed)
            is ToolArgumentValidationResult.Invalid -> ToolExecutionResult.Failure(
                ToolFailureReason.INVALID_ARGUMENTS,
                "Invalid arguments for '$toolName': ${parsed.errors.joinToString("; ")}",
                errors = parsed.errors,
            )
        }
    }

    private suspend fun executeEntry(
        entry: Entry,
        pluginId: String,
        toolName: String,
        rawArguments: JsonObject,
        userConfirmed: Boolean,
    ): ToolExecutionResult {
        val tool: CustomToolDefinition
        val validatedArguments: JsonObject
        val handler: CustomToolHandler
        val timeoutMs: Long

        synchronized(lock) {
            if (!entry.enabled) {
                return ToolExecutionResult.Failure(
                    ToolFailureReason.PLUGIN_DISABLED,
                    "Plugin '$pluginId' is disabled",
                )
            }
            tool = entry.manifest.tools.firstOrNull { it.name == toolName }
                ?: return ToolExecutionResult.Failure(
                    ToolFailureReason.UNKNOWN_TOOL,
                    "Plugin '$pluginId' has no tool '$toolName'",
                )
            val requiredPermission = tool.requiredPermission
            if (requiredPermission != null && requiredPermission !in entry.grantedPermissions) {
                return ToolExecutionResult.Failure(
                    ToolFailureReason.PERMISSION_DENIED,
                    "Tool '$toolName' requires permission $requiredPermission which has not been granted",
                )
            }
            if (tool.requiresUserConfirmation && !userConfirmed) {
                return ToolExecutionResult.Failure(
                    ToolFailureReason.CONFIRMATION_REQUIRED,
                    "Tool '$toolName' requires explicit user confirmation before execution",
                )
            }

            when (val validation = ToolArgumentValidator.validate(tool, rawArguments)) {
                is ToolArgumentValidationResult.Invalid -> return ToolExecutionResult.Failure(
                    ToolFailureReason.INVALID_ARGUMENTS,
                    "Invalid arguments for '$toolName': ${validation.errors.joinToString("; ")}",
                    errors = validation.errors,
                )
                is ToolArgumentValidationResult.Valid -> validatedArguments = validation.arguments
            }

            val now = clock()
            pruneTimestamps(entry, now)
            if (entry.timestamps.size >= maxCallsPerMinute) {
                return ToolExecutionResult.Failure(
                    ToolFailureReason.RATE_LIMITED,
                    "Plugin '$pluginId' exceeded rate limit of $maxCallsPerMinute calls per minute",
                )
            }
            entry.timestamps.addLast(now)
            entry.totalCalls += 1L
            handler = entry.handler
            timeoutMs = tool.timeoutMs.coerceIn(
                PluginManifestValidator.MIN_TIMEOUT_MS,
                PluginManifestValidator.MAX_TIMEOUT_MS,
            )
            publishStateLocked()
        }

        val invocation = ToolInvocation(
            pluginId = pluginId,
            manifest = entry.manifest,
            tool = tool,
            arguments = validatedArguments,
        )
        val startedAt = clock()
        val returned = try {
            val outcome = withTimeoutOrNull(timeoutMs) {
                HandlerOutcome.Returned(handler(invocation))
            }
            outcome
        } catch (t: Throwable) {
            if (t is CancellationException) {
                currentCoroutineContext().ensureActive()
            }
            val message = sanitizeError(t)
            val failure = ToolExecutionResult.Failure(
                ToolFailureReason.EXECUTION_ERROR,
                "Plugin '$pluginId' tool '$toolName' failed: $message",
                durationMs = (clock() - startedAt).coerceAtLeast(0L),
            )
            recordOutcome(entry, pluginId, error = failure.message)
            return failure
        }

        return if (returned == null) {
            val message = "Plugin '$pluginId' tool '$toolName' timed out after ${timeoutMs}ms"
            recordOutcome(entry, pluginId, error = message)
            ToolExecutionResult.Failure(
                ToolFailureReason.TIMEOUT,
                message,
                durationMs = (clock() - startedAt).coerceAtLeast(0L),
            )
        } else {
            recordOutcome(entry, pluginId, error = null)
            ToolExecutionResult.Success(
                output = returned.value,
                durationMs = (clock() - startedAt).coerceAtLeast(0L),
            )
        }
    }

    private sealed class HandlerOutcome {
        data class Returned(val value: String) : HandlerOutcome()
    }

    private fun sanitizeError(t: Throwable): String {
        val raw = t.message?.takeIf { it.isNotBlank() } ?: t::class.simpleName ?: "unknown error"
        return raw.take(MAX_ERROR_CHARS)
    }

    private fun pruneTimestamps(entry: Entry, now: Long) {
        while (entry.timestamps.isNotEmpty() && now - entry.timestamps.first() >= RATE_WINDOW_MS) {
            entry.timestamps.removeFirst()
        }
    }

    private fun recordOutcome(entry: Entry, pluginId: String, error: String?) {
        synchronized(lock) {
            if (entries[pluginId] !== entry) return
            if (error == null) {
                entry.lastError = null
            } else {
                entry.failedCalls += 1L
                entry.lastError = error
            }
            publishStateLocked()
        }
    }

    private fun publishStateLocked() {
        val now = clock()
        val summaries = LinkedHashMap<String, PluginSummary>()
        var toolCount = 0
        var enabledToolCount = 0
        entries.forEach { (pluginId, entry) ->
            pruneTimestamps(entry, now)
            val tools = entry.manifest.tools
            toolCount += tools.size
            if (entry.enabled) enabledToolCount += tools.size
            summaries[pluginId] = PluginSummary(
                pluginId = pluginId,
                manifest = entry.manifest,
                enabled = entry.enabled,
                grantedPermissions = entry.grantedPermissions,
                toolNames = tools.map { it.name },
                callsInCurrentWindow = entry.timestamps.size,
                totalCalls = entry.totalCalls,
                failedCalls = entry.failedCalls,
                lastError = entry.lastError,
            )
        }
        _state.value = PluginRegistryState(
            plugins = summaries,
            toolCount = toolCount,
            enabledToolCount = enabledToolCount,
        )
    }

    companion object {
        const val DEFAULT_MAX_CALLS_PER_MINUTE: Int = 30
        const val DEFAULT_MAX_PLUGINS: Int = 32
        const val RATE_WINDOW_MS: Long = 60_000L
        private const val MAX_ERROR_CHARS: Int = 500
    }
}
