package com.bloodaura.core.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Result returned by [AuraCommandBus.dispatch].
 *
 * @param success whether the command was applied.
 * @param summary short human/voice-friendly description (also spoken by NeuTTS).
 * @param stateJson the complete workspace state after the command as JSON.
 */
data class AuraCommandResult(
    val success: Boolean,
    val summary: String,
    val stateJson: String = "{}",
)

/**
 * Single command surface shared by the spatial UI, the OpenAI Subscription
 * voice agent's tool-calling loop, the web simulator and hardware adapters.
 */
interface AuraCommandBus {
    /** Observable workspace state. */
    val state: StateFlow<AuraWorkspaceState>

    /**
     * Applies [command] atomically and emits the new state.
     * Must be safe to call from any coroutine dispatcher.
     */
    suspend fun dispatch(command: AuraCommand): AuraCommandResult

    /**
     * Local controls observe [state] directly and need only success and the summary.
     * Implementations may skip encoding [AuraCommandResult.stateJson] on this path.
     */
    suspend fun dispatchLocal(command: AuraCommand): AuraCommandResult = dispatch(command)

    /** Capture the state that produced this result for adapters that need a compact
     * response. A bus with concurrent writers should capture both under its lock. */
    suspend fun dispatchWithSnapshot(command: AuraCommand): Pair<AuraCommandResult, AuraWorkspaceState> =
        dispatchLocal(command) to state.value

    /** Removes a saved layout after local confirmation. Never exposed as a voice tool. */
    suspend fun deleteSnapshot(name: String): AuraCommandResult =
        AuraCommandResult(false, "This workspace can’t remove saved spaces.")

    /** Parks a window out of view without closing it. Not part of the voice protocol. */
    suspend fun minimizeWindow(windowId: String): AuraCommandResult =
        AuraCommandResult(false, "Parking windows is not supported here")
}

/** In-memory [AuraCommandBus] useful for previews and JVM tests. */
class InMemoryAuraCommandBus(
    initialState: AuraWorkspaceState = AuraWorkspaceState(),
) : AuraCommandBus {
    private val _state = MutableStateFlow(initialState)
    override val state: StateFlow<AuraWorkspaceState> = _state

    private val handlers = mutableListOf<suspend (AuraCommand) -> AuraCommandResult>()

    fun addHandler(handler: suspend (AuraCommand) -> AuraCommandResult) {
        handlers += handler
    }

    override suspend fun dispatch(command: AuraCommand): AuraCommandResult =
        handlers.firstOrNull()?.invoke(command)
            ?: AuraCommandResult(false, "No handler registered for ${command.name}")

    fun setState(state: AuraWorkspaceState) {
        _state.value = state
    }
}
