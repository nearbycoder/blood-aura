package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.AndroidAppCatalog
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.WebAppCatalog
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.openai.AuraToolExecutor
import com.bloodaura.openai.ToolExecutionResult
import com.bloodaura.voice.nlu.knownWorldId
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Bridges OpenAI Responses API function calls to Blood Aura's shared
 * `AuraCommandBus` (all 24 spatial commands in `shared/protocol/aura_commands.json`).
 *
 * Every tool call becomes an `AuraCommand` via [AuraProtocolCodec.decodeFromElement]
 * and is dispatched atomically. Send a small receipt for that exact revision.
 * Only list_open_windows enumerates every window in its summary.
 */
class AuraCommandBusToolExecutor(
    private val commandBus: AuraCommandBus,
) : AuraToolExecutor {

    override suspend fun execute(toolName: String, arguments: JsonObject): ToolExecutionResult {
        if (!AuraProtocolCodec.isKnownCommand(toolName)) {
            return ToolExecutionResult(false, errorJson("Unknown Blood Aura command: $toolName"))
        }
        val envelope = buildJsonObject {
            put("name", toolName)
            put("parameters", arguments)
        }
        val decoded = runCatching { AuraProtocolCodec.decodeFromElement(envelope) }.getOrElse { error ->
            return ToolExecutionResult(
                false,
                errorJson("Invalid arguments for $toolName: ${error.message ?: "could not decode AuraCommand"}"),
            )
        }
        val command = when (val resolution = resolveCommand(decoded)) {
            is Resolution.Reject -> return ToolExecutionResult(false, errorJson(resolution.message))
            is Resolution.Dispatch -> resolution.command
        }
        val (result, snapshot) = try {
            commandBus.dispatchWithSnapshot(command)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return ToolExecutionResult(false, errorJson("$toolName failed: ${t.message ?: "unknown error"}"))
        }
        val output = buildJsonObject {
            put("ok", result.success)
            put("summary", result.summary)
            if (result.success) {
                // Keep the string-valued state field without re-encoding every window,
                // private web URL, caption and saved layout on each tool round.
                val state = buildJsonObject {
                    put("revision", snapshot.revision)
                    put("mode", snapshot.mode.wire)
                    put("layout", snapshot.layout.wire)
                    put("windowCount", snapshot.windows.size)
                    put("focusedWindowId", snapshot.focusedWindowId)
                    put("activeWorldId", snapshot.activeWorldId)
                    put("brightnessPercent", snapshot.hardware.brightnessPercent)
                    put("dimmingLevel", snapshot.hardware.dimmingLevel)
                    put("refreshRateHz", snapshot.hardware.refreshRateHz)
                    put("volumePercent", snapshot.audio.volumePercent)
                    put("muted", snapshot.audio.muted)
                }
                put("state", state.toString())
            } else {
                put("error", result.summary)
            }
        }.toString()
        return ToolExecutionResult(result.success, output)
    }

    private fun errorJson(message: String): String = buildJsonObject {
        put("ok", false)
        put("error", message)
    }.toString()
}

/**
 * Canonicalizes spoken/display world and app names before dispatch so the model's
 * optional `kind` or shorthand does not open the wrong panel. Unknown app targets
 * still reach the dispatcher unchanged for its normal fallback behaviour.
 */
private sealed interface Resolution {
    data class Dispatch(val command: AuraCommand) : Resolution
    data class Reject(val message: String) : Resolution
}

private fun resolveCommand(command: AuraCommand): Resolution {
    val name = when (command) {
        is LaunchBloodXrWorldCommand -> command.worldId
        is OpenAppCommand -> command.target
        else -> return Resolution.Dispatch(command)
    }.trim()
    val kind = (command as? OpenAppCommand)?.kind
    val prefixed = name.startsWith("bloodxr:", ignoreCase = true)
    val worldOnly = command is LaunchBloodXrWorldCommand || kind == WindowKind.BLOOD_XR_WORLD ||
        (kind == null && prefixed)
    val raw = if (worldOnly && prefixed) name.substringAfter(':').trim().trim('/') else name
    val world = if (kind == null || worldOnly) knownWorldId(raw) else null
    val web = WebAppCatalog.ENTRIES.firstOrNull { it.id.equals(raw, true) || it.label.equals(raw, true) }
    val pkg = AndroidAppCatalog.packageFor(raw)

    if (worldOnly && world == null && (web != null || pkg != null)) {
        return Resolution.Reject("Unknown Blood XR world. Use open_app with the matching app kind for apps.")
    }
    if (command is LaunchBloodXrWorldCommand) return Resolution.Dispatch(command.copy(worldId = world ?: raw))
    if (command !is OpenAppCommand) return Resolution.Dispatch(command)
    val resolved = when {
        worldOnly -> command.copy(target = world ?: raw, kind = WindowKind.BLOOD_XR_WORLD)
        kind == null && world != null && (web != null || pkg != null) ->
            return Resolution.Reject("Ambiguous open_app target. Specify an app kind or a unique package or world id.")
        world != null -> command.copy(target = world, kind = WindowKind.BLOOD_XR_WORLD)
        // Follow the dispatcher's preference for known web IDs unless a kind is explicit.
        web != null && (kind == null || kind == WindowKind.WEB_PANEL) ->
            command.copy(target = web.id, kind = WindowKind.WEB_PANEL)
        pkg != null && (kind == null || kind == WindowKind.ANDROID_APP) ->
            command.copy(target = pkg, kind = WindowKind.ANDROID_APP)
        else -> command
    }
    return Resolution.Dispatch(resolved)
}
