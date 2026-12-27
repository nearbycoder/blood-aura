package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.openai.AuraToolExecutor
import com.bloodaura.openai.ToolExecutionResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Bridges OpenAI Responses API function calls to Blood Aura's shared
 * `AuraCommandBus` (all 24 spatial commands in `shared/protocol/aura_commands.json`).
 *
 * Every tool call becomes an `AuraCommand` via [AuraProtocolCodec.decodeFromElement]
 * and is dispatched atomically. The result JSON (`ok`, `summary`, `state`) is sent
 * back to the model as a `function_call_output`.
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
        val command = runCatching { AuraProtocolCodec.decodeFromElement(envelope) }.getOrElse { error ->
            return ToolExecutionResult(
                false,
                errorJson("Invalid arguments for $toolName: ${error.message ?: "could not decode AuraCommand"}"),
            )
        }
        val result = try {
            commandBus.dispatch(command)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return ToolExecutionResult(false, errorJson("$toolName failed: ${t.message ?: "unknown error"}"))
        }
        val output = buildJsonObject {
            put("ok", result.success)
            put("summary", result.summary)
            if (result.success) {
                put("state", result.stateJson)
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
