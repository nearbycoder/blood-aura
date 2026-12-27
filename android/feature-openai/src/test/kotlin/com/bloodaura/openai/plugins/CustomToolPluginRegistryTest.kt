package com.bloodaura.openai.plugins

import com.bloodaura.openai.AuraToolDefinitions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomToolPluginRegistryTest {

    // ─────────────────────────── Helpers ───────────────────────────

    private fun sampleTool(
        name: String = "obs_switch_scene",
        description: String = "Switch the active OBS scene",
        parameters: List<ToolParamSpec> = listOf(
            ToolParamSpec(
                name = "scene",
                type = ToolParamType.STRING,
                description = "Target scene name",
                required = true,
                maxLength = 64,
            ),
        ),
        requiresUserConfirmation: Boolean = false,
        timeoutMs: Long = 5_000L,
        requiredPermission: PluginPermission? = null,
    ) = CustomToolDefinition(
        name = name,
        description = description,
        parameters = parameters,
        requiresUserConfirmation = requiresUserConfirmation,
        timeoutMs = timeoutMs,
        requiredPermission = requiredPermission,
    )

    private fun sampleManifest(
        pluginId: String = "obs_bridge",
        version: String = "1.0.0",
        author: String = "community_dev",
        displayName: String = "OBS Bridge",
        permissions: Set<PluginPermission> = setOf(PluginPermission.SMART_HOME),
        tools: List<CustomToolDefinition> = listOf(sampleTool()),
    ) = ToolPluginManifest(
        pluginId = pluginId,
        version = version,
        author = author,
        displayName = displayName,
        permissions = permissions,
        tools = tools,
    )

    private fun jsonObject(text: String): JsonObject =
        Json.parseToJsonElement(text).jsonObject

    private fun assertInvalid(result: ToolArgumentValidationResult): List<String> {
        return when (result) {
            is ToolArgumentValidationResult.Invalid -> result.errors
            is ToolArgumentValidationResult.Valid -> throw AssertionError("Expected invalid arguments, got $result")
        }
    }

    private fun assertValid(result: ToolArgumentValidationResult) {
        assertTrue("Expected valid arguments, got $result", result is ToolArgumentValidationResult.Valid)
    }

    private fun assertFailure(
        result: ToolExecutionResult,
        reason: ToolFailureReason,
    ): ToolExecutionResult.Failure {
        assertFalse("Expected failure $reason, got $result", result.ok)
        assertTrue("Expected failure but got $result", result is ToolExecutionResult.Failure)
        val failure = result as ToolExecutionResult.Failure
        assertEquals(reason, failure.reason)
        return failure
    }

    private fun assertSuccess(result: ToolExecutionResult): ToolExecutionResult.Success {
        assertTrue("Expected success, got $result", result.ok)
        assertTrue("Expected success but got $result", result is ToolExecutionResult.Success)
        return result as ToolExecutionResult.Success
    }

    private fun assertRegistrationFailure(result: PluginRegistrationResult): List<String> {
        assertTrue("Expected failure, got $result", result is PluginRegistrationResult.Failure)
        return (result as PluginRegistrationResult.Failure).errors
    }

    // ─────────────────────────── Manifest model & codec ───────────────────────────

    @Test
    fun manifestRoundTripsThroughJsonWithAllPermissionsAndParamTypes() {
        val manifest = ToolPluginManifest(
            pluginId = "home_assistant_bridge",
            version = "2.3.1",
            author = "aura_community",
            displayName = "Home Assistant Bridge",
            permissions = PluginPermission.entries.toSet(),
            tools = listOf(
                CustomToolDefinition(
                    name = "ha_call_service",
                    description = "Call a Home Assistant service",
                    parameters = listOf(
                        ToolParamSpec("entity", ToolParamType.STRING, "Entity id", required = true, maxLength = 80, regex = "^[a-z_]+\\.[a-z0-9_]+$"),
                        ToolParamSpec("brightness", ToolParamType.INTEGER, "Brightness", min = 0.0, max = 255.0),
                        ToolParamSpec("temperature", ToolParamType.NUMBER, "Target temp", min = 5.0, max = 35.0),
                        ToolParamSpec("flash", ToolParamType.BOOLEAN, "Flash lights"),
                        ToolParamSpec("mode", ToolParamType.ENUM, "Scene mode", enumValues = listOf("warm", "cool")),
                        ToolParamSpec("tags", ToolParamType.ARRAY, "Tags", itemType = ToolParamType.STRING, minItems = 0, maxItems = 5),
                    ),
                    requiresUserConfirmation = true,
                    timeoutMs = 8_000L,
                    requiredPermission = PluginPermission.SMART_HOME,
                ),
            ),
        )

        val encoded = ToolPluginManifestCodec.encode(manifest, prettyPrint = true)
        assertTrue(encoded.contains("\n"))
        assertTrue(encoded.contains("\"pluginId\": \"home_assistant_bridge\""))
        assertEquals(6, manifest.permissions.size)

        val decoded = ToolPluginManifestCodec.decode(encoded)
        assertTrue(decoded is ManifestDecodeResult.Success)
        assertEquals(manifest, (decoded as ManifestDecodeResult.Success).manifest)
    }

    @Test
    fun compactEncodingOmitsNullsAndDefaultsAreDecoded() {
        val manifest = sampleManifest(tools = listOf(sampleTool(name = "obs_switch_scene")))
        val encoded = ToolPluginManifestCodec.encode(manifest, prettyPrint = false)
        assertFalse(encoded.contains("\n"))
        assertFalse(encoded.contains("\"regex\""))
        assertFalse(encoded.contains("null"))
        // Minimal JSON without optional fields still decodes with schema defaults.
        val minimal = """{"pluginId":"obs_bridge","version":"1","author":"dev","displayName":"OBS","tools":[{"name":"obs_switch_scene","description":"Switch scene"}]}"""
        val result = ToolPluginManifestCodec.decode(minimal)
        assertTrue(result is ManifestDecodeResult.Success)
        val decoded = (result as ManifestDecodeResult.Success).manifest
        assertEquals(1, decoded.schemaVersion)
        assertEquals(5_000L, decoded.tools[0].timeoutMs)
        assertTrue(decoded.permissions.isEmpty())
    }

    @Test
    fun codecRejectsBlankAndMalformedJson() {
        val blank = ToolPluginManifestCodec.decode("   ")
        assertTrue(blank is ManifestDecodeResult.Failure)
        val malformed = ToolPluginManifestCodec.decode("{not json")
        assertTrue(malformed is ManifestDecodeResult.Failure)
        assertTrue((malformed as ManifestDecodeResult.Failure).errors.first().contains("Invalid plugin manifest JSON"))
    }

    @Test
    fun codecRejectsUnknownPermissionAndWrongShape() {
        val unknownPermission = """{"pluginId":"obs_bridge","version":"1","author":"dev","displayName":"OBS","permissions":["CAMERA_HIJACK"],"tools":[]}"""
        assertTrue(ToolPluginManifestCodec.decode(unknownPermission) is ManifestDecodeResult.Failure)
        val wrongShape = """["not","an","object"]"""
        assertTrue(ToolPluginManifestCodec.decode(wrongShape) is ManifestDecodeResult.Failure)
    }

    @Test
    fun codecValidatesManifestOnDecodeAndReturnsValidationErrors() {
        val reservedManifest = sampleManifest(
            tools = listOf(sampleTool(name = "open_app")),
        )
        val encoded = ToolPluginManifestCodec.encode(reservedManifest)
        val decoded = ToolPluginManifestCodec.decode(encoded)
        assertTrue(decoded is ManifestDecodeResult.Failure)
        assertTrue((decoded as ManifestDecodeResult.Failure).errors.any { it.contains("reserved") })

        // Validation can be skipped when raw parsing is desired.
        val raw = ToolPluginManifestCodec.decode(encoded, validate = false)
        assertTrue(raw is ManifestDecodeResult.Success)
    }

    @Test
    fun validatorAcceptsValidManifest() {
        val result = PluginManifestValidator.validate(sampleManifest())
        assertTrue(result.isValid)
        assertTrue(result.errors.isEmpty())
        assertEquals(24, PluginManifestValidator.RESERVED_TOOL_NAMES.size)
    }

    @Test
    fun validatorEnforcesToolNameRegexBoundaries() {
        val validShort = sampleManifest(tools = listOf(sampleTool(name = "abc")))
        assertTrue(PluginManifestValidator.validate(validShort).isValid)
        val validLong = sampleManifest(tools = listOf(sampleTool(name = "a" + "b".repeat(47))))
        assertEquals(48, validLong.tools[0].name.length)
        assertTrue(PluginManifestValidator.validate(validLong).isValid)

        listOf("", "ab", "Abc", "1abc", "has-hyphen", "has space", "tool.dot", "a" + "b".repeat(48)).forEach { badName ->
            val result = PluginManifestValidator.validate(sampleManifest(tools = listOf(sampleTool(name = badName))))
            assertFalse("Expected '$badName' to be rejected", result.isValid)
            assertTrue(result.errors.any { it.contains("Invalid tool name") })
        }
    }

    @Test
    fun validatorRejectsAll24ReservedCoreCommandNames() {
        val coreNames = AuraToolDefinitions.toolNames()
        assertEquals(24, coreNames.size)
        coreNames.forEach { coreName ->
            val manifest = sampleManifest(tools = listOf(sampleTool(name = coreName)))
            val result = PluginManifestValidator.validate(manifest)
            assertFalse("Core command $coreName must be rejected", result.isValid)
            assertTrue(result.errors.any { it.contains("reserved") && it.contains(coreName) })
        }
        assertEquals(coreNames.toSet(), PluginManifestValidator.RESERVED_TOOL_NAMES)
    }

    @Test
    fun validatorRejectsInvalidPluginIdAndBlankMetadata() {
        listOf("ab", "BadId", "1plugin", "dash-id", "").forEach { badId ->
            val result = PluginManifestValidator.validate(sampleManifest(pluginId = badId))
            assertFalse(result.isValid)
            assertTrue(result.errors.any { it.contains("Invalid pluginId") })
        }
        val blankMeta = ToolPluginManifest(
            pluginId = "obs_bridge",
            version = " ",
            author = "",
            displayName = " ",
            permissions = emptySet(),
            tools = listOf(sampleTool()),
        )
        val errors = PluginManifestValidator.validate(blankMeta).errors
        assertTrue(errors.any { it.contains("version") })
        assertTrue(errors.any { it.contains("author") })
        assertTrue(errors.any { it.contains("displayName") })

        val unsupported = sampleManifest().copy(schemaVersion = 99)
        assertFalse(PluginManifestValidator.validate(unsupported).isValid)
    }

    @Test
    fun validatorRejectsEmptyToolsBlankDescriptionsAndTooManyTools() {
        assertFalse(PluginManifestValidator.validate(sampleManifest(tools = emptyList())).isValid)
        assertFalse(
            PluginManifestValidator.validate(sampleManifest(tools = listOf(sampleTool(description = "  ")))).isValid,
        )
        assertFalse(
            PluginManifestValidator.validate(
                sampleManifest(tools = listOf(sampleTool(description = "x".repeat(513)))),
            ).isValid,
        )
        val manyTools = (0 until 65).map { i -> sampleTool(name = "custom_tool_$i") }
        val manyErrors = PluginManifestValidator.validate(sampleManifest(tools = manyTools)).errors
        assertTrue(manyErrors.any { it.contains("maximum is 64") })
    }

    @Test
    fun validatorRejectsDuplicateToolsAndDuplicateParameters() {
        val duplicateTools = sampleManifest(
            tools = listOf(sampleTool(name = "obs_switch_scene"), sampleTool(name = "obs_switch_scene")),
        )
        assertTrue(PluginManifestValidator.validate(duplicateTools).errors.any { it.contains("Duplicate tool name") })

        val duplicateParams = sampleManifest(
            tools = listOf(
                sampleTool(
                    parameters = listOf(
                        ToolParamSpec("scene", ToolParamType.STRING),
                        ToolParamSpec("scene", ToolParamType.STRING),
                    ),
                ),
            ),
        )
        assertTrue(PluginManifestValidator.validate(duplicateParams).errors.any { it.contains("Duplicate parameter") })

        val badParamName = sampleManifest(
            tools = listOf(sampleTool(parameters = listOf(ToolParamSpec("bad-name", ToolParamType.STRING)))),
        )
        assertTrue(PluginManifestValidator.validate(badParamName).errors.any { it.contains("Invalid parameter name") })
    }

    @Test
    fun validatorRejectsEnumWithoutValuesAndInvalidItemEnum() {
        val noValues = sampleManifest(
            tools = listOf(
                sampleTool(parameters = listOf(ToolParamSpec("mode", ToolParamType.ENUM))),
            ),
        )
        assertTrue(PluginManifestValidator.validate(noValues).errors.any { it.contains("must declare enumValues") })

        val itemEnum = sampleManifest(
            tools = listOf(
                sampleTool(
                    parameters = listOf(
                        ToolParamSpec("modes", ToolParamType.ARRAY, itemType = ToolParamType.ENUM),
                    ),
                ),
            ),
        )
        assertTrue(PluginManifestValidator.validate(itemEnum).errors.any { it.contains("ENUM itemType") })

        val duplicateEnums = sampleManifest(
            tools = listOf(
                sampleTool(
                    parameters = listOf(
                        ToolParamSpec("mode", ToolParamType.ENUM, enumValues = listOf("a", "a")),
                    ),
                ),
            ),
        )
        assertTrue(PluginManifestValidator.validate(duplicateEnums).errors.any { it.contains("duplicate enumValues") })
    }

    @Test
    fun validatorRejectsInvalidRegexNumericBoundsAndItemBounds() {
        val badRegex = sampleManifest(
            tools = listOf(
                sampleTool(parameters = listOf(ToolParamSpec("scene", ToolParamType.STRING, regex = "([unclosed"))),
            ),
        )
        assertTrue(PluginManifestValidator.validate(badRegex).errors.any { it.contains("invalid regex") })

        val badRange = sampleManifest(
            tools = listOf(
                sampleTool(parameters = listOf(ToolParamSpec("level", ToolParamType.INTEGER, min = 10.0, max = 5.0))),
            ),
        )
        assertTrue(PluginManifestValidator.validate(badRange).errors.any { it.contains("must not exceed max") })

        val badLength = sampleManifest(
            tools = listOf(
                sampleTool(parameters = listOf(ToolParamSpec("scene", ToolParamType.STRING, maxLength = 0))),
            ),
        )
        assertTrue(PluginManifestValidator.validate(badLength).errors.any { it.contains("maxLength must be positive") })

        val badItems = sampleManifest(
            tools = listOf(
                sampleTool(parameters = listOf(ToolParamSpec("tags", ToolParamType.ARRAY, minItems = 4, maxItems = 2))),
            ),
        )
        assertTrue(PluginManifestValidator.validate(badItems).errors.any { it.contains("minItems") })

        val nestedArray = sampleManifest(
            tools = listOf(
                sampleTool(parameters = listOf(ToolParamSpec("grid", ToolParamType.ARRAY, itemType = ToolParamType.ARRAY))),
            ),
        )
        assertTrue(PluginManifestValidator.validate(nestedArray).errors.any { it.contains("nested ARRAY") })
    }

    @Test
    fun validatorRejectsInvalidTimeoutsAndUndeclaredRequiredPermission() {
        listOf(0L, -1L, 60_001L).forEach { badTimeout ->
            val result = PluginManifestValidator.validate(
                sampleManifest(tools = listOf(sampleTool(timeoutMs = badTimeout))),
            )
            assertFalse(result.isValid)
            assertTrue(result.errors.any { it.contains("timeoutMs") })
        }

        val undeclared = sampleManifest(
            permissions = setOf(PluginPermission.WORKSPACE_READ),
            tools = listOf(sampleTool(requiredPermission = PluginPermission.SMART_HOME)),
        )
        assertTrue(
            PluginManifestValidator.validate(undeclared).errors.any {
                it.contains("requires SMART_HOME") && it.contains("not declared")
            },
        )

        val tooManyParams = sampleManifest(
            tools = listOf(
                sampleTool(
                    parameters = (0 until 33).map { i -> ToolParamSpec("p$i", ToolParamType.STRING) },
                ),
            ),
        )
        assertTrue(PluginManifestValidator.validate(tooManyParams).errors.any { it.contains("maximum is 32") })
    }

    // ─────────────────────────── Registry lifecycle & permissions ───────────────────────────

    @Test
    fun registerExposesPluginInStateFlowSummary() {
        val registry = CustomToolPluginRegistry()
        val flow: StateFlow<PluginRegistryState> = registry.state
        assertEquals(0, flow.value.pluginCount)

        val result = registry.register(sampleManifest(), { "switched" })
        assertTrue(result is PluginRegistrationResult.Success)
        val success = result as PluginRegistrationResult.Success
        assertEquals("obs_bridge", success.pluginId)
        assertEquals(listOf("obs_switch_scene"), success.toolNames)

        val state = registry.state.value
        assertEquals(1, state.pluginCount)
        assertEquals(1, state.enabledPluginCount)
        assertEquals(1, state.toolCount)
        assertEquals(1, state.enabledToolCount)
        val summary = state.plugins.getValue("obs_bridge")
        assertEquals("OBS Bridge", summary.displayNameOrManifest())
        assertEquals("OBS Bridge", summary.manifest.displayName)
        assertEquals(setOf(PluginPermission.SMART_HOME), summary.grantedPermissions)
        assertEquals(listOf("obs_switch_scene"), summary.toolNames)
        assertTrue(registry.isRegistered("obs_bridge"))
        assertTrue(registry.isEnabled("obs_bridge"))
    }

    private fun PluginSummary.displayNameOrManifest(): String = manifest.displayName

    @Test
    fun registerRejectsInvalidManifestAndLeavesStateUnchanged() {
        val registry = CustomToolPluginRegistry()
        val result = registry.register(sampleManifest(tools = listOf(sampleTool(name = "set_refresh_rate"))), { "x" })
        val errors = assertRegistrationFailure(result)
        assertTrue(errors.any { it.contains("reserved") })
        assertFalse(registry.isRegistered("obs_bridge"))
        assertEquals(0, registry.state.value.pluginCount)
    }

    @Test
    fun registerProtectsCoreNamesAndCustomReservedNames() {
        val registry = CustomToolPluginRegistry(
            reservedToolNames = AuraToolDefinitions.toolNames().toSet() + "custom_taken",
        )
        AuraToolDefinitions.toolNames().take(3).forEach { coreName ->
            val result = registry.register(sampleManifest(tools = listOf(sampleTool(name = coreName))), { "x" })
            assertRegistrationFailure(result)
        }
        val taken = registry.register(
            sampleManifest(pluginId = "other_plugin", tools = listOf(sampleTool(name = "custom_taken"))),
            { "x" },
        )
        assertTrue(assertRegistrationFailure(taken).any { it.contains("reserved") })
    }

    @Test
    fun registerRejectsToolNameCollisionAcrossPlugins() {
        val registry = CustomToolPluginRegistry()
        assertTrue(registry.register(sampleManifest(pluginId = "plugin_one"), { "one" }) is PluginRegistrationResult.Success)
        val collision = registry.register(
            sampleManifest(pluginId = "plugin_two", tools = listOf(sampleTool(name = "obs_switch_scene"))),
            { "two" },
            grantedPermissions = setOf(PluginPermission.SMART_HOME),
        )
        val errors = assertRegistrationFailure(collision)
        assertTrue(errors.any { it.contains("collision") && it.contains("plugin_one") })
        assertFalse(registry.isRegistered("plugin_two"))
    }

    @Test
    fun reRegisteringSamePluginReplacesManifestAndResetsCounters() = runBlocking {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(), { "v1" })
        registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Main"}"""))

        val updated = sampleManifest(
            version = "2.0.0",
            tools = listOf(sampleTool(name = "obs_save_replay")),
        )
        val result = registry.register(updated, { "v2" })
        assertTrue(result is PluginRegistrationResult.Success)
        val state = registry.state.value
        assertEquals(1, state.pluginCount)
        assertEquals(listOf("obs_save_replay"), state.plugins.getValue("obs_bridge").toolNames)
        assertEquals(0L, state.plugins.getValue("obs_bridge").totalCalls)
        assertFalse(registry.allToolNames().contains("obs_switch_scene"))
    }

    @Test
    fun unregisterRemovesPluginAndToolsFromExport() {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(), { "ok" })
        assertEquals(1, registry.openAiToolsJson().size)
        assertTrue(registry.unregister("obs_bridge"))
        assertFalse(registry.unregister("obs_bridge"))
        assertFalse(registry.isRegistered("obs_bridge"))
        assertEquals(0, registry.openAiToolsJson().size)
        assertTrue(registry.state.value.plugins.isEmpty())
    }

    @Test
    fun setEnabledTogglesStateExportAndExecution() = runBlocking {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(), { "ok" })
        assertTrue(registry.setEnabled("obs_bridge", false))
        assertFalse(registry.isEnabled("obs_bridge"))
        assertEquals(1, registry.state.value.toolCount)
        assertEquals(0, registry.state.value.enabledToolCount)
        assertEquals(1, registry.state.value.pluginCount)
        assertEquals(0, registry.state.value.enabledPluginCount)
        assertEquals(0, registry.openAiToolsJson().size)

        val disabled = registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Live"}"""))
        assertFailure(disabled, ToolFailureReason.PLUGIN_DISABLED)

        assertTrue(registry.setEnabled("obs_bridge", true))
        assertEquals(1, registry.openAiToolsJson().size)
        assertSuccess(registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Live"}""")))
        assertFalse(registry.setEnabled("missing_plugin", true))
    }

    @Test
    fun registerRejectsGrantingUndeclaredPermissions() {
        val registry = CustomToolPluginRegistry()
        val result = registry.register(
            sampleManifest(permissions = setOf(PluginPermission.WORKSPACE_READ)),
            { "ok" },
            grantedPermissions = setOf(PluginPermission.WORKSPACE_READ, PluginPermission.CLIPBOARD_READ),
        )
        val errors = assertRegistrationFailure(result)
        assertTrue(errors.any { it.contains("not declared") })
        assertFalse(registry.isRegistered("obs_bridge"))
    }

    @Test
    fun permissionGrantsAndRevokesGateToolExecution() = runBlocking {
        val registry = CustomToolPluginRegistry()
        val manifest = sampleManifest(
            permissions = setOf(PluginPermission.WORKSPACE_READ, PluginPermission.SMART_HOME),
            tools = listOf(sampleTool(requiredPermission = PluginPermission.SMART_HOME)),
        )
        registry.register(manifest, { "turned on" }, grantedPermissions = setOf(PluginPermission.WORKSPACE_READ))
        assertEquals(setOf(PluginPermission.WORKSPACE_READ), registry.grantedPermissions("obs_bridge"))
        assertFalse(registry.hasPermission("obs_bridge", PluginPermission.SMART_HOME))

        val args = jsonObject("""{"scene":"Main"}""")
        assertFailure(
            registry.execute("obs_bridge", "obs_switch_scene", args),
            ToolFailureReason.PERMISSION_DENIED,
        )

        // Undeclared permissions are ignored; declared requested permission is granted.
        assertTrue(registry.grantPermissions("obs_bridge", setOf(PluginPermission.SMART_HOME, PluginPermission.NETWORK_LAN)))
        assertEquals(
            setOf(PluginPermission.WORKSPACE_READ, PluginPermission.SMART_HOME),
            registry.grantedPermissions("obs_bridge"),
        )
        assertTrue(registry.hasPermission("obs_bridge", PluginPermission.SMART_HOME))
        assertEquals("turned on", assertSuccess(registry.execute("obs_bridge", "obs_switch_scene", args)).output)

        assertTrue(registry.revokePermissions("obs_bridge", setOf(PluginPermission.SMART_HOME)))
        assertFalse(registry.hasPermission("obs_bridge", PluginPermission.SMART_HOME))
        assertFailure(
            registry.execute("obs_bridge", "obs_switch_scene", args),
            ToolFailureReason.PERMISSION_DENIED,
        )
        assertFalse(registry.grantPermissions("missing_plugin", setOf(PluginPermission.SMART_HOME)))
        assertFalse(registry.revokePermissions("missing_plugin", setOf(PluginPermission.SMART_HOME)))
    }

    @Test
    fun pluginLimitIsEnforced() {
        val registry = CustomToolPluginRegistry(maxPlugins = 2)
        registry.register(sampleManifest(pluginId = "plugin_one", tools = listOf(sampleTool(name = "tool_one"))), { "1" })
        registry.register(sampleManifest(pluginId = "plugin_two", tools = listOf(sampleTool(name = "tool_two"))), { "2" })
        val third = registry.register(
            sampleManifest(pluginId = "plugin_three", tools = listOf(sampleTool(name = "tool_three"))),
            { "3" },
        )
        assertTrue(assertRegistrationFailure(third).any { it.contains("Plugin limit") })
        // Replacing an existing plugin is still allowed at capacity.
        val replace = registry.register(
            sampleManifest(pluginId = "plugin_one", tools = listOf(sampleTool(name = "tool_one_v2"))),
            { "1b" },
        )
        assertTrue(replace is PluginRegistrationResult.Success)
    }

    // ─────────────────────────── Argument validator ───────────────────────────

    private val fullParamTool = sampleTool(
        name = "ha_call_service",
        parameters = listOf(
            ToolParamSpec("entity", ToolParamType.STRING, required = true, maxLength = 20, regex = "^[a-z_]+\\.[a-z0-9_]+$"),
            ToolParamSpec("level", ToolParamType.INTEGER, required = true, min = 1.0, max = 10.0),
            ToolParamSpec("temperature", ToolParamType.NUMBER, min = 0.0, max = 100.0),
            ToolParamSpec("flash", ToolParamType.BOOLEAN),
            ToolParamSpec("mode", ToolParamType.ENUM, enumValues = listOf("warm", "cool"), required = true),
            ToolParamSpec("tags", ToolParamType.ARRAY, itemType = ToolParamType.STRING, minItems = 1, maxItems = 3, maxLength = 8),
        ),
    )

    @Test
    fun validatorAcceptsWellTypedArgumentsForAllParamTypes() {
        val result = ToolArgumentValidator.validate(
            fullParamTool,
            jsonObject(
                """{"entity":"light.kitchen","level":5,"temperature":22.5,"flash":true,"mode":"warm","tags":["a","bb"]}""",
            ),
        )
        assertValid(result)
        val valid = result as ToolArgumentValidationResult.Valid
        assertEquals("light.kitchen", valid.arguments["entity"]!!.jsonPrimitive.content)
    }

    @Test
    fun validatorRejectsMissingRequiredArguments() {
        val errors = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"level":3,"mode":"warm"}"""),
            ),
        )
        assertTrue(errors.any { it.contains("Missing required argument 'entity'") })
    }

    @Test
    fun validatorRejectsUnknownArguments() {
        val errors = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5,"mode":"warm","evalCommand":"rm -rf /"}"""),
            ),
        )
        assertTrue(errors.any { it.contains("Unknown argument 'evalCommand'") })
    }

    @Test
    fun validatorRejectsExplicitNullForOptionalAndRequiredArguments() {
        val errors = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":null,"level":5,"mode":"warm","flash":null}"""),
            ),
        )
        assertTrue(errors.any { it.contains("'entity' must not be null") })
        assertTrue(errors.any { it.contains("'flash' must not be null") })
    }

    @Test
    fun validatorStrictlyRejectsMismatchedScalarTypes() {
        val errors = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject(
                    """{"entity":123,"level":"5","temperature":"22.5","flash":"true","mode":1,"tags":"a"}""",
                ),
            ),
        )
        assertTrue(errors.any { it.contains("'entity' must be a string") })
        assertTrue(errors.any { it.contains("'level' must be an integer") })
        assertTrue(errors.any { it.contains("'temperature' must be a finite number") })
        assertTrue(errors.any { it.contains("'flash' must be a boolean") })
        assertTrue(errors.any { it.contains("'mode' must be a string enum value") })
        assertTrue(errors.any { it.contains("'tags' must be an array") })
    }

    @Test
    fun validatorRejectsFractionalIntegerAndOverflowInteger() {
        val fractional = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5.5,"mode":"warm"}"""),
            ),
        )
        assertTrue(fractional.any { it.contains("'level' must be an integer") })

        val overflow = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":999999999999999999999999,"mode":"warm"}"""),
            ),
        )
        assertTrue(overflow.any { it.contains("'level' is outside the supported integer range") })
    }

    @Test
    fun validatorEnforcesStringMaxLengthAndRegex() {
        val tooLong = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.very_long_entity_name","level":5,"mode":"warm"}"""),
            ),
        )
        assertTrue(tooLong.any { it.contains("'entity' exceeds maxLength 20") })

        val badPattern = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"LIGHT.Kitchen","level":5,"mode":"warm"}"""),
            ),
        )
        assertTrue(badPattern.any { it.contains("does not match pattern") })

        val good = ToolArgumentValidator.validate(
            fullParamTool,
            jsonObject("""{"entity":"sensor.office_temp","level":5,"mode":"warm"}"""),
        )
        assertValid(good)
    }

    @Test
    fun validatorEnforcesIntegerAndNumberBounds() {
        val intLow = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":0,"mode":"warm"}"""),
            ),
        )
        assertTrue(intLow.any { it.contains("'level' must be >= 1.0") })

        val intHigh = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":11,"mode":"warm"}"""),
            ),
        )
        assertTrue(intHigh.any { it.contains("'level' must be <= 10.0") })

        val numberLow = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5,"mode":"warm","temperature":-0.1}"""),
            ),
        )
        assertTrue(numberLow.any { it.contains("'temperature' must be >= 0.0") })

        val numberHigh = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5,"mode":"warm","temperature":100.5}"""),
            ),
        )
        assertTrue(numberHigh.any { it.contains("'temperature' must be <= 100.0") })
    }

    @Test
    fun validatorEnforcesEnumMembership() {
        val errors = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5,"mode":"disco"}"""),
            ),
        )
        assertTrue(errors.any { it.contains("must be one of") && it.contains("disco").not() })
        assertTrue(errors.any { it.contains("warm") && it.contains("cool") })
    }

    @Test
    fun validatorEnforcesArrayBoundsAndItemTypes() {
        val tooFew = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5,"mode":"warm","tags":[]}"""),
            ),
        )
        assertTrue(tooFew.any { it.contains("at least 1 items") })

        val tooMany = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5,"mode":"warm","tags":["a","b","c","d"]}"""),
            ),
        )
        assertTrue(tooMany.any { it.contains("at most 3 items") })

        val badItems = assertInvalid(
            ToolArgumentValidator.validate(
                fullParamTool,
                jsonObject("""{"entity":"light.kitchen","level":5,"mode":"warm","tags":["ok",5,"toolongvalue"]}"""),
            ),
        )
        assertTrue(badItems.any { it.contains("tags[1]") && it.contains("must be a string") })
        assertTrue(badItems.any { it.contains("tags[2]") && it.contains("maxLength 8") })
    }

    @Test
    fun validatorSupportsArrayOfEnumsAndIntegers() {
        val tool = sampleTool(
            name = "scene_apply",
            parameters = listOf(
                ToolParamSpec("modes", ToolParamType.ARRAY, itemType = ToolParamType.ENUM, enumValues = listOf("warm", "cool"), required = true, minItems = 1),
                ToolParamSpec("levels", ToolParamType.ARRAY, itemType = ToolParamType.INTEGER, min = 0.0, max = 5.0),
            ),
        )
        assertValid(
            ToolArgumentValidator.validate(tool, jsonObject("""{"modes":["warm","cool"],"levels":[0,5]}""")),
        )
        val errors = assertInvalid(
            ToolArgumentValidator.validate(tool, jsonObject("""{"modes":["warm","disco"],"levels":[1,9]}""")),
        )
        assertTrue(errors.any { it.contains("modes[1]") && it.contains("must be one of") })
        assertTrue(errors.any { it.contains("levels[1]") && it.contains("must be <= 5.0") })
    }

    @Test
    fun validatorValidateJsonHandlesBlankMalformedAndNonObjectInputs() {
        val blank = ToolArgumentValidator.validateJson(fullParamTool, "   ")
        val blankErrors = assertInvalid(blank)
        assertTrue(blankErrors.any { it.contains("Missing required argument") })

        val malformed = assertInvalid(ToolArgumentValidator.validateJson(fullParamTool, "{\"entity\":"))
        assertTrue(malformed.any { it.contains("Invalid JSON arguments") })

        val nonObject = assertInvalid(ToolArgumentValidator.validateJson(fullParamTool, "[]"))
        assertTrue(nonObject.any { it.contains("must be a JSON object") })

        assertValid(
            ToolArgumentValidator.validateJson(
                fullParamTool,
                """{"entity":"light.kitchen","level":2,"mode":"cool"}""",
            ),
        )
    }

    @Test
    fun validatorAcceptsToolWithNoParametersOnlyWithEmptyObject() {
        val noParams = sampleTool(name = "obs_get_status", parameters = emptyList())
        assertValid(ToolArgumentValidator.validate(noParams, JsonObject(emptyMap())))
        val errors = assertInvalid(ToolArgumentValidator.validate(noParams, jsonObject("""{"x":1}""")))
        assertTrue(errors.any { it.contains("Unknown argument 'x'") })
    }

    // ─────────────────────────── OpenAI schema export ───────────────────────────

    @Test
    fun schemaExporterProducesExactResponsesApiFunctionShape() {
        val exported = OpenAiToolSchemaExporter.exportTool(sampleTool(name = "obs_switch_scene"))
        assertEquals("function", exported["type"]!!.jsonPrimitive.content)
        assertEquals("obs_switch_scene", exported["name"]!!.jsonPrimitive.content)
        assertEquals("Switch the active OBS scene", exported["description"]!!.jsonPrimitive.content)
        val params = exported["parameters"]!!.jsonObject
        assertEquals("object", params["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("scene"), params["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        val sceneProp = params["properties"]!!.jsonObject["scene"]!!.jsonObject
        assertEquals("string", sceneProp["type"]!!.jsonPrimitive.content)
        assertEquals("Target scene name", sceneProp["description"]!!.jsonPrimitive.content)
        assertEquals(64, sceneProp["maxLength"]!!.jsonPrimitive.int)
        assertFalse(sceneProp.containsKey("minimum"))
    }

    @Test
    fun schemaExporterMapsAllParameterTypesAndConstraints() {
        val params = OpenAiToolSchemaExporter.exportParameters(fullParamTool.parameters)
        val props = params["properties"]!!.jsonObject

        val entity = props["entity"]!!.jsonObject
        assertEquals("string", entity["type"]!!.jsonPrimitive.content)
        assertEquals(20, entity["maxLength"]!!.jsonPrimitive.int)
        assertEquals("^[a-z_]+\\.[a-z0-9_]+$", entity["pattern"]!!.jsonPrimitive.content)

        val level = props["level"]!!.jsonObject
        assertEquals("integer", level["type"]!!.jsonPrimitive.content)
        assertEquals(1.0, level["minimum"]!!.jsonPrimitive.double, 0.0)
        assertEquals(10.0, level["maximum"]!!.jsonPrimitive.double, 0.0)

        val temp = props["temperature"]!!.jsonObject
        assertEquals("number", temp["type"]!!.jsonPrimitive.content)
        assertEquals(0.0, temp["minimum"]!!.jsonPrimitive.double, 0.0)
        assertEquals(100.0, temp["maximum"]!!.jsonPrimitive.double, 0.0)

        val flash = props["flash"]!!.jsonObject
        assertEquals("boolean", flash["type"]!!.jsonPrimitive.content)

        val mode = props["mode"]!!.jsonObject
        assertEquals("string", mode["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("warm", "cool"), mode["enum"]!!.jsonArray.map { it.jsonPrimitive.content })

        val tags = props["tags"]!!.jsonObject
        assertEquals("array", tags["type"]!!.jsonPrimitive.content)
        assertEquals("string", tags["items"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(8, tags["items"]!!.jsonObject["maxLength"]!!.jsonPrimitive.int)
        assertEquals(1, tags["minItems"]!!.jsonPrimitive.int)
        assertEquals(3, tags["maxItems"]!!.jsonPrimitive.int)

        assertEquals(
            listOf("entity", "level", "mode"),
            params["required"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun schemaExporterOmitsBlankDescriptionsEmptyRequiredAndNullConstraints() {
        val tool = sampleTool(
            name = "obs_get_status",
            description = "Get status",
            parameters = listOf(
                ToolParamSpec("verbose", ToolParamType.BOOLEAN, description = ""),
            ),
        )
        val exported = OpenAiToolSchemaExporter.exportTool(tool)
        val params = exported["parameters"]!!.jsonObject
        assertFalse(params.containsKey("required"))
        val verbose = params["properties"]!!.jsonObject["verbose"]!!.jsonObject
        assertFalse(verbose.containsKey("description"))
        assertEquals("boolean", verbose["type"]!!.jsonPrimitive.content)
        assertFalse(verbose.containsKey("minimum"))
    }

    @Test
    fun schemaExporterExportsArrayOfEnumsWithEnumValues() {
        val param = ToolParamSpec(
            "modes",
            ToolParamType.ARRAY,
            itemType = ToolParamType.ENUM,
            enumValues = listOf("warm", "cool"),
        )
        val exported = OpenAiToolSchemaExporter.exportParametersSchema(param)
        val items = exported["items"]!!.jsonObject
        assertEquals("string", items["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("warm", "cool"), items["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun schemaExporterExportsManifestAndRegistryOnlyEnabledPlugins() {
        val registry = CustomToolPluginRegistry()
        registry.register(
            sampleManifest(
                pluginId = "plugin_one",
                tools = listOf(
                    sampleTool(name = "obs_switch_scene"),
                    sampleTool(name = "obs_toggle_recording", parameters = emptyList()),
                ),
            ),
            { "ok" },
        )
        registry.register(
            sampleManifest(
                pluginId = "plugin_two",
                tools = listOf(sampleTool(name = "ha_turn_on")),
            ),
            { "ok" },
        )
        assertEquals(3, registry.openAiToolsJson().size)
        assertEquals(3, registry.enabledToolNames().size)

        registry.setEnabled("plugin_two", false)
        val exported = registry.openAiToolsJson()
        assertEquals(2, exported.size)
        assertTrue(exported.none { it.jsonObject["name"]!!.jsonPrimitive.content == "ha_turn_on" })
        assertEquals(
            listOf("obs_switch_scene", "obs_toggle_recording"),
            exported.map { it.jsonObject["name"]!!.jsonPrimitive.content },
        )

        val manifestTools = OpenAiToolSchemaExporter.exportManifest(registry.manifest("plugin_one")!!)
        assertEquals(2, manifestTools.size)
    }

    @Test
    fun mergedToolsJsonAppendsPluginToolsAfterAll24CoreTools() {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(pluginId = "plugin_one"), { "ok" })

        val merged = registry.mergedToolsJson()
        assertEquals(25, merged.size)
        assertEquals(24, AuraToolDefinitions.toolsJson().size)
        val names = merged.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(25, names.distinct().size)
        assertEquals(AuraToolDefinitions.toolNames(), names.take(24))
        assertEquals("obs_switch_scene", names.last())

        val customCore = AuraToolDefinitions.toolsJson().take(2).let { list ->
            kotlinx.serialization.json.JsonArray(list)
        }
        val withoutCore = registry.mergedToolsJson(coreTools = customCore, includeCore = false)
        assertEquals(1, withoutCore.size)
        val withCore = registry.mergedToolsJson(coreTools = customCore, includeCore = true)
        assertEquals(3, withCore.size)
    }

    // ─────────────────────────── Execution sandbox ───────────────────────────

    @Test
    fun executeRunsHandlerWithValidatedArgumentsAndUpdatesState() = runBlocking {
        val registry = CustomToolPluginRegistry()
        var captured: ToolInvocation? = null
        registry.register(sampleManifest(), handler = { invocation ->
            captured = invocation
            "Switched to ${invocation.arguments["scene"]!!.jsonPrimitive.content}"
        })

        val result = registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Gameplay"}"""))
        val success = assertSuccess(result)
        assertEquals("Switched to Gameplay", success.output)
        assertNotNull(captured)
        assertEquals("obs_bridge", captured!!.pluginId)
        assertEquals("obs_switch_scene", captured!!.tool.name)
        assertEquals("Gameplay", captured!!.arguments["scene"]!!.jsonPrimitive.content)

        val summary = registry.state.value.plugins.getValue("obs_bridge")
        assertEquals(1L, summary.totalCalls)
        assertEquals(0L, summary.failedCalls)
        assertEquals(1, summary.callsInCurrentWindow)
        assertNull(summary.lastError)
    }

    @Test
    fun executeToolResolvesGloballyUniqueToolName() {
        runBlocking {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(), { "switched" })
        val success = assertSuccess(
            registry.executeTool("obs_switch_scene", jsonObject("""{"scene":"Main"}""")),
        )
        assertEquals("switched", success.output)
        assertFailure(
            registry.executeTool("does_not_exist", JsonObject(emptyMap())),
            ToolFailureReason.UNKNOWN_TOOL,
        )
        }
    }

    @Test
    fun executeReturnsUnknownPluginAndUnknownToolFailures() {
        runBlocking {
        val registry = CustomToolPluginRegistry()
        assertFailure(
            registry.execute("missing", "obs_switch_scene", JsonObject(emptyMap())),
            ToolFailureReason.UNKNOWN_PLUGIN,
        )
        registry.register(sampleManifest(), { "ok" })
        assertFailure(
            registry.execute("obs_bridge", "missing_tool", JsonObject(emptyMap())),
            ToolFailureReason.UNKNOWN_TOOL,
        )
        }
    }

    @Test
    fun executeIsolatesHandlerExceptionsAndRecordsLastError() = runBlocking {
        val registry = CustomToolPluginRegistry()
        var calls = 0
        registry.register(sampleManifest(), {
            calls++
            if (calls == 1) throw IllegalStateException("OBS socket closed")
            "recovered"
        })
        val args = jsonObject("""{"scene":"Main"}""")

        val failure = assertFailure(
            registry.execute("obs_bridge", "obs_switch_scene", args),
            ToolFailureReason.EXECUTION_ERROR,
        )
        assertTrue(failure.message.contains("OBS socket closed"))
        val summary = registry.state.value.plugins.getValue("obs_bridge")
        assertEquals(1L, summary.totalCalls)
        assertEquals(1L, summary.failedCalls)
        assertTrue(summary.lastError!!.contains("OBS socket closed"))

        // The registry remains usable and a later success clears lastError.
        val success = assertSuccess(registry.execute("obs_bridge", "obs_switch_scene", args))
        assertEquals("recovered", success.output)
        val after = registry.state.value.plugins.getValue("obs_bridge")
        assertEquals(2L, after.totalCalls)
        assertEquals(1L, after.failedCalls)
        assertNull(after.lastError)
    }

    @Test
    fun executeIsolatesThrownErrorsFromBuggyPlugins() = runBlocking {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(), { throw AssertionError("plugin bug") })
        val failure = assertFailure(
            registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Main"}""")),
            ToolFailureReason.EXECUTION_ERROR,
        )
        assertTrue(failure.message.contains("plugin bug"))
        // Registry still serves other calls without crashing the voice loop.
        assertTrue(registry.isRegistered("obs_bridge"))
    }

    @Test
    fun executeTimesOutLongRunningHandlers() = runTest {
        val registry = CustomToolPluginRegistry()
        registry.register(
            sampleManifest(tools = listOf(sampleTool(timeoutMs = 25L))),
            {
                delay(10_000L)
                "too late"
            },
        )
        val failure = assertFailure(
            registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Main"}""")),
            ToolFailureReason.TIMEOUT,
        )
        assertTrue(failure.message.contains("timed out after 25ms"))
        val summary = registry.state.value.plugins.getValue("obs_bridge")
        assertEquals(1L, summary.failedCalls)
        assertTrue(summary.lastError!!.contains("timed out"))
    }

    @Test
    fun executeForcesUserConfirmationForDestructiveTools() = runBlocking {
        val registry = CustomToolPluginRegistry()
        var invoked = false
        registry.register(
            sampleManifest(tools = listOf(sampleTool(requiresUserConfirmation = true))),
            {
                invoked = true
                "deleted"
            },
        )
        val args = jsonObject("""{"scene":"Main"}""")
        assertFailure(
            registry.execute("obs_bridge", "obs_switch_scene", args),
            ToolFailureReason.CONFIRMATION_REQUIRED,
        )
        assertFalse(invoked)
        assertEquals(0L, registry.state.value.plugins.getValue("obs_bridge").totalCalls)

        val success = assertSuccess(
            registry.execute("obs_bridge", "obs_switch_scene", args, userConfirmed = true),
        )
        assertEquals("deleted", success.output)
        assertTrue(invoked)
    }

    @Test
    fun invalidArgumentsFailBeforeHandlerAndDoNotConsumeRateLimit() = runBlocking {
        val registry = CustomToolPluginRegistry(maxCallsPerMinute = 1)
        var invocations = 0
        registry.register(sampleManifest(), {
            invocations++
            "ok"
        })

        val failure = assertFailure(
            registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":5}""")),
            ToolFailureReason.INVALID_ARGUMENTS,
        )
        assertTrue(failure.errors.any { it.contains("must be a string") })
        assertEquals(0, invocations)
        assertEquals(0L, registry.state.value.plugins.getValue("obs_bridge").totalCalls)

        // The invalid call did not consume the single rate-limit slot.
        assertSuccess(registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Main"}""")))
        assertEquals(1, invocations)
    }

    @Test
    fun perPluginRateLimitBlocksExcessCallsAndRecoversAfterWindow() = runBlocking {
        var now = 1_000L
        val registry = CustomToolPluginRegistry(maxCallsPerMinute = 2, clock = { now })
        registry.register(sampleManifest(pluginId = "plugin_one", tools = listOf(sampleTool(name = "tool_one"))), { "one" })
        registry.register(sampleManifest(pluginId = "plugin_two", tools = listOf(sampleTool(name = "tool_two"))), { "two" })

        assertSuccess(registry.execute("plugin_one", "tool_one", jsonObject("""{"scene":"A"}""")))
        now += 5_000L
        assertSuccess(registry.execute("plugin_one", "tool_one", jsonObject("""{"scene":"B"}""")))
        val limited = assertFailure(
            registry.execute("plugin_one", "tool_one", jsonObject("""{"scene":"C"}""")),
            ToolFailureReason.RATE_LIMITED,
        )
        assertTrue(limited.message.contains("2 calls per minute"))

        // Other plugins have independent limits.
        assertSuccess(registry.execute("plugin_two", "tool_two", jsonObject("""{"scene":"A"}""")))
        assertEquals(2, registry.state.value.plugins.getValue("plugin_one").callsInCurrentWindow)

        // Once the oldest call is 60s old, a new call is allowed and the window is full again.
        now += 55_000L
        assertSuccess(registry.execute("plugin_one", "tool_one", jsonObject("""{"scene":"D"}""")))
        assertFailure(
            registry.execute("plugin_one", "tool_one", jsonObject("""{"scene":"E"}""")),
            ToolFailureReason.RATE_LIMITED,
        )

        // resetRateLimit clears the window immediately.
        assertTrue(registry.resetRateLimit("plugin_one"))
        assertSuccess(registry.execute("plugin_one", "tool_one", jsonObject("""{"scene":"G"}""")))
        assertFalse(registry.resetRateLimit("missing"))
    }

    @Test
    fun executeJsonAndExecuteToolJsonParseArgumentsAndReportMalformedJson() {
        runBlocking {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(), { invocation ->
            "scene=${invocation.arguments["scene"]!!.jsonPrimitive.content}"
        })
        val success = assertSuccess(
            registry.executeJson("obs_bridge", "obs_switch_scene", """{"scene":"Studio"}"""),
        )
        assertEquals("scene=Studio", success.output)

        val malformed = assertFailure(
            registry.executeJson("obs_bridge", "obs_switch_scene", "{broken"),
            ToolFailureReason.INVALID_ARGUMENTS,
        )
        assertTrue(malformed.message.contains("Invalid JSON"))
        assertFailure(
            registry.executeJson("missing", "obs_switch_scene", "{}"),
            ToolFailureReason.UNKNOWN_PLUGIN,
        )
        assertFailure(
            registry.executeJson("obs_bridge", "missing_tool", "{}"),
            ToolFailureReason.UNKNOWN_TOOL,
        )

        val byTool = assertSuccess(
            registry.executeToolJson("obs_switch_scene", """{"scene":"ByTool"}"""),
        )
        assertEquals("scene=ByTool", byTool.output)
        assertFailure(
            registry.executeToolJson("missing_tool", "{}"),
            ToolFailureReason.UNKNOWN_TOOL,
        )
        }
    }

    @Test
    fun handlerReturningEmptyStringIsStillSuccess() = runBlocking {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(), { "" })
        val success = assertSuccess(
            registry.execute("obs_bridge", "obs_switch_scene", jsonObject("""{"scene":"Main"}""")),
        )
        assertEquals("", success.output)
    }

    @Test
    fun registryImportsAndExportsManifestsAsJson() {
        val registry = CustomToolPluginRegistry()
        registry.register(sampleManifest(pluginId = "plugin_one", tools = listOf(sampleTool(name = "tool_one"))), { "1" })
        registry.register(sampleManifest(pluginId = "plugin_two", tools = listOf(sampleTool(name = "tool_two"))), { "2" })

        val exported = registry.exportManifestJson("plugin_one")
        assertNotNull(exported)
        val decoded = registry.importManifestJson(exported!!)
        assertTrue(decoded is ManifestDecodeResult.Success)
        assertEquals("plugin_one", (decoded as ManifestDecodeResult.Success).manifest.pluginId)
        assertNull(registry.exportManifestJson("missing"))

        val all = registry.exportAllManifestsJson()
        assertEquals(2, all.size)
        assertTrue(all[0].jsonObject.containsKey("tools"))
        assertTrue(all[1].jsonObject.containsKey("tools"))

        // Imported manifests bypassing validation still cannot be registered if invalid.
        val importedReserved = registry.importManifestJson(
            ToolPluginManifestCodec.encode(sampleManifest(tools = listOf(sampleTool(name = "open_app")))),
        )
        assertTrue(importedReserved is ManifestDecodeResult.Failure)
    }

    @Test
    fun stateFlowTracksMultiplePluginRegistrationsAndPermissions() {
        val registry = CustomToolPluginRegistry()
        registry.register(
            sampleManifest(pluginId = "plugin_one", tools = listOf(sampleTool(name = "tool_one"), sampleTool(name = "tool_one_b"))),
            { "1" },
        )
        registry.register(
            sampleManifest(pluginId = "plugin_two", tools = listOf(sampleTool(name = "tool_two"))),
            { "2" },
            grantedPermissions = emptySet(),
        )
        val state = registry.state.value
        assertEquals(2, state.pluginCount)
        assertEquals(2, state.enabledPluginCount)
        assertEquals(3, state.toolCount)
        assertEquals(3, state.enabledToolCount)
        assertTrue(state.plugins.getValue("plugin_two").grantedPermissions.isEmpty())
        assertEquals(3, registry.allToolNames().size)
        assertEquals(3, registry.enabledToolNames().size)
        assertEquals(listOf("plugin_one", "plugin_two"), registry.registeredPluginIds())

        assertTrue(registry.unregister("plugin_two"))
        assertEquals(1, registry.state.value.pluginCount)
        assertEquals(2, registry.state.value.toolCount)
        assertEquals(1, registry.state.value.enabledPluginCount)
    }

    @Test
    fun customToolWithNoRequiredPermissionRunsWhenPermissionsNotGranted() = runBlocking {
        val registry = CustomToolPluginRegistry()
        registry.register(
            sampleManifest(
                permissions = setOf(PluginPermission.AUDIO_NOTIFY),
                tools = listOf(sampleTool(name = "spotify_now_playing")),
            ),
            { "Song" },
            grantedPermissions = emptySet(),
        )
        val success = assertSuccess(
            registry.execute("obs_bridge", "spotify_now_playing", jsonObject("""{"scene":"Main"}""")),
        )
        assertEquals("Song", success.output)
    }
}
