package com.bloodaura.voice.macros

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraProtocolCodec
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.listSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/**
 * JSON serializer for a single [AuraCommand].
 *
 * [AuraCommand] is a sealed interface defined in `:core-xr` whose subtypes are
 * individually `@Serializable` but the interface itself is not polymorphically
 * serializable. We therefore encode each command using the shared wire envelope
 * from [AuraProtocolCodec] (`{"name": "...", "parameters": {...}}`) which is
 * already the canonical protocol representation used across Blood Aura.
 */
object AuraCommandSerializer : KSerializer<AuraCommand> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun serialize(encoder: Encoder, value: AuraCommand) {
        encoder.encodeSerializableValue(JsonElement.serializer(), commandToJsonElement(value))
    }

    override fun deserialize(decoder: Decoder): AuraCommand {
        val element = decoder.decodeSerializableValue(JsonElement.serializer())
        return AuraProtocolCodec.decodeFromElement(element)
    }
}

/** JSON serializer for `List<AuraCommand>` stored on [VoiceMacro.steps]. */
object AuraCommandListSerializer : KSerializer<List<AuraCommand>> {
    override val descriptor: SerialDescriptor =
        listSerialDescriptor(JsonElement.serializer().descriptor)

    override fun serialize(encoder: Encoder, value: List<AuraCommand>) {
        val array = JsonArray(value.map(::commandToJsonElement))
        encoder.encodeSerializableValue(JsonElement.serializer(), array)
    }

    override fun deserialize(decoder: Decoder): List<AuraCommand> {
        val element = decoder.decodeSerializableValue(JsonElement.serializer())
        val array = element as? JsonArray
            ?: throw SerializationException(
                "Expected a JSON array of Aura command envelopes, got ${element::class.simpleName}",
            )
        return array.mapIndexed { index, item ->
            try {
                AuraProtocolCodec.decodeFromElement(item)
            } catch (t: Throwable) {
                throw SerializationException(
                    "Invalid Aura command at index $index: ${t.message ?: t::class.simpleName}",
                    t,
                )
            }
        }
    }
}

internal fun commandToJsonElement(command: AuraCommand): JsonElement =
    Json.parseToJsonElement(AuraProtocolCodec.encode(command))

/**
 * A voice-triggered routine made of ordered [AuraCommand] steps.
 *
 * Built-in routines ship in [BuiltInVoiceMacros]; users can add/edit/delete
 * custom routines through [VoiceMacroEngine].
 */
@Serializable
data class VoiceMacro(
    val id: String,
    val name: String,
    val triggerPhrases: List<String>,
    @Serializable(with = AuraCommandListSerializer::class)
    val steps: List<AuraCommand>,
    val spokenConfirmation: String,
    val iconGlyph: String = "⚡",
    val builtIn: Boolean = false,
)

/** Kernel event classes understood by the macro automation engine. */
@Serializable
enum class MacroTriggerEvent {
    VOICE_PHRASE,
    DP_IN_CONNECTED,
    BATTERY_LOW,
    PALM_GESTURE,
    TIME_SCHEDULE,
}

/** How a macro's steps are dispatched through [com.bloodaura.core.protocol.AuraCommandBus]. */
@Serializable
enum class MacroExecutionMode {
    SEQUENTIAL,
    PARALLEL,
}

/** What to do after a step fails. */
@Serializable
enum class MacroFailurePolicy {
    /** Record the failure and continue with the remaining steps. */
    CONTINUE,

    /** Stop executing further steps (remaining steps are marked skipped). */
    STOP,

    /** Stop and compensate already-applied reversible steps from the pre-macro state. */
    ROLLBACK,
}

/** How a spoken phrase matched a [VoiceMacro]. */
enum class MacroMatchKind {
    EXACT,
    NORMALIZED_SUBSTRING,
    ALIAS,
    FUZZY,
}

/** A ranked fuzzy match between a spoken phrase and a [VoiceMacro]. */
data class MacroMatch(
    val macro: VoiceMacro,
    val matchedPhrase: String,
    val kind: MacroMatchKind,
    val score: Double,
)

/** A single executed (or skipped) macro step. */
@Serializable
data class MacroStepResult(
    val index: Int,
    @Serializable(with = AuraCommandSerializer::class)
    val command: AuraCommand,
    val commandName: String,
    val success: Boolean,
    val summary: String,
    val stateJson: String = "{}",
    val elapsedMs: Long = 0L,
    val skipped: Boolean = false,
    val rolledBack: Boolean = false,
    val error: String? = null,
)

/** Outcome of executing one [VoiceMacro]. */
@Serializable
data class MacroExecutionReport(
    val macroId: String,
    val macroName: String,
    val trigger: MacroTrigger? = null,
    val mode: MacroExecutionMode = MacroExecutionMode.SEQUENTIAL,
    val stepResults: List<MacroStepResult>,
    val elapsedMs: Long,
    val spokenSummary: String,
    val rolledBack: Boolean = false,
    val error: String? = null,
) {
    /** True when every step succeeded and nothing was rolled back. */
    val succeeded: Boolean
        get() = error == null &&
            stepResults.isNotEmpty() &&
            stepResults.all { it.success && !it.rolledBack }

    /** Alias for [succeeded]. */
    val success: Boolean get() = succeeded

    val failedStepCount: Int get() = stepResults.count { !it.success && !it.skipped }

    val skippedStepCount: Int get() = stepResults.count { it.skipped }
}

/** A concrete trigger payload delivered to [VoiceMacroEngine.handleEvent]. */
@Serializable
data class MacroTrigger(
    val event: MacroTriggerEvent,
    val text: String? = null,
    val sourceName: String? = null,
    val gesture: String? = null,
    val batteryPercent: Int? = null,
    val schedule: String? = null,
    val timestampMillis: Long = 0L,
)

/**
 * Event-driven automation rule: run [macroId] whenever [event] arrives and the
 * optional filters match.
 */
@Serializable
data class MacroAutomationRule(
    val id: String,
    val macroId: String,
    val event: MacroTriggerEvent,
    val enabled: Boolean = true,
    /** For [MacroTriggerEvent.DP_IN_CONNECTED]: source name must contain this text (tokens order-independent). */
    val sourceContains: String? = null,
    /** For [MacroTriggerEvent.PALM_GESTURE]: gesture name to match. */
    val gesture: String? = null,
    /** For [MacroTriggerEvent.TIME_SCHEDULE]: `HH:mm` schedule slot to match. */
    val schedule: String? = null,
    /** For [MacroTriggerEvent.VOICE_PHRASE]: optional phrase substring filter. */
    val phraseContains: String? = null,
    /** For [MacroTriggerEvent.BATTERY_LOW]: only trigger when battery is at or below this percentage. */
    val maxBatteryPercent: Int? = null,
    /** Minimum interval between repeated firings of this rule; 0 disables throttling. */
    val cooldownMillis: Long = 0L,
)

/** Result of resolving a phrase to a macro and executing it. */
data class VoiceMacroExecution(
    val match: MacroMatch,
    val report: MacroExecutionReport,
)

/** Reason a macro entry was rejected during JSON import. */
data class MacroImportRejection(
    val index: Int,
    val macroId: String?,
    val reason: String,
)

/** Result of importing macros from JSON. */
data class MacroImportResult(
    val imported: List<VoiceMacro>,
    val rejected: List<MacroImportRejection> = emptyList(),
    val error: String? = null,
) {
    val success: Boolean get() = error == null
    val importedCount: Int get() = imported.size
    val rejectedCount: Int get() = rejected.size
}
