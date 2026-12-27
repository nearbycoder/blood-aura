package com.bloodaura.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AuraToolDefinitionsTest {

    @Test
    fun exposesAll24SpatialCommandsExactlyMatchingSharedProtocol() {
        assertEquals(24, AuraToolDefinitions.definitions.size)
        assertEquals(24, AuraToolDefinitions.COMMAND_COUNT)
        assertEquals(24, AuraToolDefinitions.toolNames().distinct().size)

        val shared = findSharedProtocol()
        val root = Json.parseToJsonElement(shared.readText()).jsonObject
        val commands = root["commands"]!!.jsonArray
        assertEquals(24, commands.size)

        commands.forEach { element ->
            val obj = element.jsonObject
            val name = obj["name"]!!.jsonPrimitive.content
            val def = AuraToolDefinitions.definition(name)
            assertNotNull("Missing tool definition for $name", def)
            assertEquals(obj["category"]!!.jsonPrimitive.content, def!!.category)
            assertEquals(obj["description"]!!.jsonPrimitive.content, def.description)
            assertEquals(obj["parameters"]!!.jsonObject, def.parameters)
        }
        assertEquals(
            commands.map { it.jsonObject["name"]!!.jsonPrimitive.content },
            AuraToolDefinitions.toolNames(),
        )
    }

    @Test
    fun toolsJsonUsesResponsesApiFunctionShape() {
        val tools = AuraToolDefinitions.toolsJson()
        assertEquals(24, tools.size)
        val first = tools[0].jsonObject
        assertEquals("function", first["type"]!!.jsonPrimitive.content)
        assertEquals("open_app", first["name"]!!.jsonPrimitive.content)
        assertTrue(first["description"]!!.jsonPrimitive.content.contains("spatial panel"))
        val params = first["parameters"]!!.jsonObject
        assertEquals("object", params["type"]!!.jsonPrimitive.content)
        assertTrue(params["required"]!!.jsonArray.any { it.jsonPrimitive.content == "target" })
    }

    @Test
    fun systemPromptTailoredToAuraSpatialController() {
        val prompt = AuraToolDefinitions.systemPrompt(
            workspaceSummary = "mode=imax_cinema; windows(1): id=win_1 title=\"YouTube\"",
            language = "en",
        )
        assertTrue(prompt.contains("XREAL Aura"))
        assertTrue(prompt.contains("NeuTTS Mini 1"))
        assertTrue(prompt.contains("open_app"))
        assertTrue(prompt.contains("Preferred response language: en"))
        assertTrue(prompt.contains("<workspace>"))
        assertTrue(prompt.contains("mode=imax_cinema"))
        assertTrue(prompt.contains("markdown"))
    }

    @Test
    fun buildsStatelessStreamingRequestBodyWithHistoryAndTools() {
        val input = listOf(
            AuraToolDefinitions.userMessageItem("Open YouTube"),
            AuraToolDefinitions.assistantMessageItem("Opening YouTube."),
            AuraToolDefinitions.functionCallItem("call_1", "open_app", "{\"target\":\"com.google.android.youtube\"}"),
            AuraToolDefinitions.functionCallOutputItem("call_1", "{\"ok\":true}"),
            AuraToolDefinitions.userMessageItem("Now switch to cinema"),
        )
        val body = AuraToolDefinitions.buildRequestBody(
            input = input,
            instructions = AuraToolDefinitions.systemPrompt(language = "fr"),
            model = "gpt-5.1-codex",
            maxOutputTokens = 512,
        )
        assertEquals("gpt-5.1-codex", body["model"]!!.jsonPrimitive.content)
        assertTrue(body["instructions"]!!.jsonPrimitive.content.contains("Preferred response language: fr"))
        assertEquals(5, body["input"]!!.jsonArray.size)
        assertEquals("user", body["input"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("function_call", body["input"]!!.jsonArray[2].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("call_1", body["input"]!!.jsonArray[2].jsonObject["call_id"]!!.jsonPrimitive.content)
        assertEquals("function_call_output", body["input"]!!.jsonArray[3].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(24, body["tools"]!!.jsonArray.size)
        assertEquals("auto", body["tool_choice"]!!.jsonPrimitive.content)
        assertTrue(body["parallel_tool_calls"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("false", body["store"]!!.jsonPrimitive.content)
        assertEquals("true", body["stream"]!!.jsonPrimitive.content)
        assertEquals("512", body["max_output_tokens"]!!.jsonPrimitive.content)
    }

    @Test
    fun functionItemsRoundTripArguments() {
        val call = AuraToolDefinitions.functionCallItem("call_x", "set_voice_persona", "")
        assertEquals("{}", call["arguments"]!!.jsonPrimitive.content)
        val user = AuraToolDefinitions.userMessageItem("Hello")
        val content = user["content"]!!.jsonArray[0].jsonObject
        assertEquals("input_text", content["type"]!!.jsonPrimitive.content)
        assertEquals("Hello", content["text"]!!.jsonPrimitive.content)
        val output = AuraToolDefinitions.functionCallOutputItem("call_x", "{\"ok\":true}")
        assertEquals("call_x", output["call_id"]!!.jsonPrimitive.contentOrNull)
        assertFalse(output["output"]!!.jsonPrimitive.content.isEmpty())
    }

    private fun findSharedProtocol(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            val candidate = File(dir, "shared/protocol/aura_commands.json")
            if (candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        error("Could not locate shared/protocol/aura_commands.json from ${System.getProperty("user.dir")}")
    }
}
