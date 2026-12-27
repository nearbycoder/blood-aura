package com.bloodaura.app

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.security.AuraPrivacyShield
import com.bloodaura.openai.plugins.CustomToolPluginRegistry
import com.bloodaura.openai.plugins.CustomToolDefinition
import com.bloodaura.voice.interpreter.BilingualInterpreterEngine
import com.bloodaura.voice.interpreter.InterpreterStatus
import com.bloodaura.voice.nlu.OfflineSpatialNluEngine
import com.bloodaura.voice.telemetry.VoiceLatencyProfiler
import com.bloodaura.voice.telemetry.VoicePipelineStage
import java.util.Locale

/**
 * Immutable routing decision for one natural-language voice utterance.
 *
 * @property handledOffline true when the decision was fully produced without
 *   needing a cloud LLM round-trip (an offline command, an offline privacy
 *   rejection, or an offline interpreter translation).
 * @property commands ordered spatial commands ready for `AuraCommandBus`.
 *   Privacy-blocked camera/capture commands are removed.
 * @property spokenReply confirmation, privacy denial, plugin notice or
 *   translated interpreter text to speak back to the wearer.
 * @property requiresCloudLlm true when the utterance is conversational,
 *   partially/unmatched offline, or matched an installed OpenAI plugin tool.
 * @property blockedByPrivacy true when at least one camera/capture command was
 *   rejected because the privacy shutter is engaged or the privacy LED has a
 *   self-check fault.
 * @property latencyMs total routing time in fractional milliseconds.
 * @property matchedIntent offline NLU intent, `"interpreter"`, a plugin tool
 *   name, or one of the offline fallback intents such as
 *   `"general_knowledge_query"` / `"unknown"` / `"empty"`.
 */
data class VoiceRouteDecision(
    val handledOffline: Boolean,
    val commands: List<AuraCommand>,
    val spokenReply: String,
    val requiresCloudLlm: Boolean,
    val blockedByPrivacy: Boolean,
    val latencyMs: Double,
    val matchedIntent: String,
)

/**
 * Offline-first voice command router for XREAL Aura.
 *
 * Routing priority:
 *  1. If the bilingual interpreter is active, delegate the utterance to
 *     [BilingualInterpreterEngine] and return its translated turn.
 *  2. Parse all 24 spatial commands offline with [OfflineSpatialNluEngine].
 *  3. Filter camera/capture commands through [AuraPrivacyShield] hardware state.
 *  4. If offline NLU found no command, look up installed OpenAI custom tools in
 *     [CustomToolPluginRegistry].
 *  5. Otherwise surface [VoiceRouteDecision.requiresCloudLlm] for conversational
 *     or unmatched utterances.
 *
 * Every routed utterance is timed with nanosecond monotonic resolution and
 * recorded into [VoiceLatencyProfiler] as a fractional-millisecond turn.
 */
class AuraCommandRouter(
    val nluEngine: OfflineSpatialNluEngine = OfflineSpatialNluEngine(),
    val latencyProfiler: VoiceLatencyProfiler = VoiceLatencyProfiler(),
    val privacyShield: AuraPrivacyShield = AuraPrivacyShield(),
    val pluginRegistry: CustomToolPluginRegistry = CustomToolPluginRegistry(),
    val interpreterEngine: BilingualInterpreterEngine = BilingualInterpreterEngine(),
    private val nanoTime: () -> Long = { System.nanoTime() },
) {
    @Volatile
    private var interpreterActiveOverride: Boolean? = null

    /** Explicitly enables or disables interpreter delegation, overriding engine status. */
    fun setInterpreterActive(active: Boolean) {
        interpreterActiveOverride = active
    }

    fun enableInterpreterMode() = setInterpreterActive(true)

    fun disableInterpreterMode() = setInterpreterActive(false)

    /** Routes [utterance] and returns an immutable [VoiceRouteDecision]. */
    fun route(utterance: String): VoiceRouteDecision {
        val startedNanos = nanoTime()
        val trimmed = utterance.trim()
        val decision = routeInternal(trimmed)
        val elapsedNanos = (nanoTime() - startedNanos).coerceAtLeast(0L)
        val latencyMs = elapsedNanos / 1_000_000.0
        recordLatency(elapsedNanos, decision.handledOffline)
        return decision.copy(latencyMs = latencyMs)
    }

    /** Alias for [route]. */
    fun routeUtterance(utterance: String): VoiceRouteDecision = route(utterance)

    /** Alias for [route]. */
    fun processUtterance(utterance: String): VoiceRouteDecision = route(utterance)

    /** Alias for [route]. */
    fun handleUtterance(utterance: String): VoiceRouteDecision = route(utterance)

    /** Alias for [route]. */
    fun decide(utterance: String): VoiceRouteDecision = route(utterance)

    private fun routeInternal(trimmed: String): VoiceRouteDecision {
        if (trimmed.isNotEmpty() && isInterpreterActive()) {
            val turn = interpreterEngine.handleUtterance(trimmed)
            if (turn != null) {
                val translated = turn.translatedText.trim()
                val reply = when {
                    turn.success && translated.isNotEmpty() -> translated
                    turn.error != null -> turn.error!!
                    translated.isNotEmpty() -> translated
                    else -> "Translation unavailable."
                }
                return VoiceRouteDecision(
                    handledOffline = turn.offline,
                    commands = emptyList(),
                    spokenReply = reply,
                    requiresCloudLlm = false,
                    blockedByPrivacy = false,
                    latencyMs = 0.0,
                    matchedIntent = INTERPRETER_INTENT,
                )
            }
        }

        val nlu = nluEngine.parse(trimmed)
        val cameraState = privacyShield.state.value.camera
        val privacyBlocked = cameraState.privacyShutterEngaged || cameraState.ledSelfCheckFault

        val allowedCommands = ArrayList<AuraCommand>(nlu.commands.size)
        var blockedByPrivacy = false
        for (command in nlu.commands) {
            if (privacyBlocked && isCameraOrCaptureCommand(command)) {
                blockedByPrivacy = true
            } else {
                allowedCommands += command
            }
        }

        if (!blockedByPrivacy && allowedCommands.isEmpty() && trimmed.isNotEmpty()) {
            val pluginMatch = findPluginTool(trimmed)
            if (pluginMatch != null) {
                return VoiceRouteDecision(
                    handledOffline = false,
                    commands = emptyList(),
                    spokenReply =
                        "Plugin tool '${pluginMatch.name}' is ready for the cloud assistant.",
                    requiresCloudLlm = true,
                    blockedByPrivacy = false,
                    latencyMs = 0.0,
                    matchedIntent = pluginMatch.name,
                )
            }
        }

        val requiresCloudLlm = nlu.needsCloudFallback
        val handledOffline = !requiresCloudLlm
        val spokenReply = if (blockedByPrivacy) {
            val denial = privacyDenialMessage(cameraState.privacyShutterEngaged, cameraState.ledSelfCheckFault)
            if (allowedCommands.isEmpty()) {
                denial
            } else {
                listOf(nlu.spokenConfirmation, denial)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
            }
        } else {
            nlu.spokenConfirmation
        }

        return VoiceRouteDecision(
            handledOffline = handledOffline,
            commands = allowedCommands.toList(),
            spokenReply = spokenReply,
            requiresCloudLlm = requiresCloudLlm,
            blockedByPrivacy = blockedByPrivacy,
            latencyMs = 0.0,
            matchedIntent = nlu.matchedIntent,
        )
    }

    private fun isInterpreterActive(): Boolean {
        interpreterActiveOverride?.let { return it }
        return when (interpreterEngine.state.value.status) {
            InterpreterStatus.LISTENING, InterpreterStatus.ERROR -> true
            InterpreterStatus.IDLE, InterpreterStatus.PAUSED -> false
        }
    }

    private fun isCameraOrCaptureCommand(command: AuraCommand): Boolean = when (command) {
        is CaptureSpatialMomentCommand -> true
        is OpenAppCommand -> command.target.trim().lowercase(Locale.ROOT) == "camera"
        else -> false
    }

    private fun privacyDenialMessage(shutterEngaged: Boolean, ledFault: Boolean): String = when {
        shutterEngaged && ledFault ->
            "Camera capture is blocked: the privacy shutter is engaged and the camera LED self-check has a fault."
        shutterEngaged ->
            "Camera capture is blocked: the privacy shutter is engaged."
        else ->
            "Camera capture is blocked: the camera LED self-check has a fault."
    }

    private fun findPluginTool(utterance: String): CustomToolDefinition? {
        val utteranceNorm = normalizeForMatch(utterance)
        if (utteranceNorm.isEmpty()) return null
        val utteranceTokens = utteranceNorm.split(' ').filter { it.isNotEmpty() }.toSet()
        val enabledPlugins = pluginRegistry.state.value.plugins.values.filter { it.enabled }
        var best: CustomToolDefinition? = null
        var bestScore = 0
        for (plugin in enabledPlugins) {
            for (tool in plugin.manifest.tools) {
                val toolNorm = normalizeForMatch(tool.name)
                if (toolNorm.isEmpty()) continue
                val toolTokens = toolNorm.split(' ').filter { it.isNotEmpty() }
                val phraseMatch = utteranceNorm == toolNorm || utteranceNorm.contains(toolNorm)
                val tokenMatch = toolTokens.isNotEmpty() &&
                    toolTokens.all { token -> token in utteranceTokens }
                if (!phraseMatch && !tokenMatch) continue
                val score = toolNorm.length + if (phraseMatch) 1_000 else 0
                if (score > bestScore) {
                    bestScore = score
                    best = tool
                }
            }
        }
        return best
    }

    private fun normalizeForMatch(text: String): String =
        text.lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
            .replace(WHITESPACE_REGEX, " ")

    private fun recordLatency(elapsedNanos: Long, handledOffline: Boolean) {
        val turnId = latencyProfiler.startTurn(offlineNlu = handledOffline)
        latencyProfiler.recordStageNanos(turnId, ROUTING_STAGE, elapsedNanos)
        latencyProfiler.finishTurn(turnId)
    }

    companion object {
        const val INTERPRETER_INTENT: String = "interpreter"
        val ROUTING_STAGE: VoicePipelineStage = VoicePipelineStage.TOOL_EXECUTION

        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
