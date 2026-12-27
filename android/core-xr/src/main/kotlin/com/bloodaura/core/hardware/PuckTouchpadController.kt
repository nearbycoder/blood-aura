package com.bloodaura.core.hardware

import com.bloodaura.core.protocol.PuckTouchpadMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Raw capacitive events reported by the Snapdragon compute puck's touchpad. */
enum class PuckTouchAction { DOWN, MOVE, UP, TAP, DOUBLE_TAP, LONG_PRESS, SCROLL }

data class PuckTouchInput(
    val action: PuckTouchAction,
    /** Normalized horizontal delta (−1..1, + = right). */
    val dx: Float = 0f,
    /** Normalized vertical delta (−1..1, + = down). */
    val dy: Float = 0f,
    val timestampMillis: Long = 0L,
)

data class PuckCursorState(
    val cursorX: Float = 0f,
    val cursorY: Float = 0f,
    val mode: PuckTouchpadMode = PuckTouchpadMode.TRACKPAD,
    val isTouching: Boolean = false,
    val isScrolling: Boolean = false,
    val clickCount: Int = 0,
    val lastEventMillis: Long = 0L,
) {
    val cursorVisible: Boolean get() = mode != PuckTouchpadMode.SCROLL_WHEEL || isTouching
}

sealed interface PuckEvent {
    data class Move(val cursorX: Float, val cursorY: Float, val dx: Float, val dy: Float) : PuckEvent

    data class Click(
        val cursorX: Float,
        val cursorY: Float,
        val isDoubleClick: Boolean,
        val isLongPress: Boolean = false,
    ) : PuckEvent

    data class Scroll(val delta: Float) : PuckEvent

    data class ModeChanged(val mode: PuckTouchpadMode) : PuckEvent
}

/**
 * Compute Puck capacitive touchpad cursor + scroll controller.
 *
 *  - LASER_POINTER: gyro-assisted pointing; fine absolute nudges of the ray.
 *  - TRACKPAD: relative cursor motion with click / double-click.
 *  - SCROLL_WHEEL: vertical drag becomes smooth 120 Hz scroll deltas.
 */
class PuckTouchpadController(
    initialMode: PuckTouchpadMode = PuckTouchpadMode.TRACKPAD,
    private val sensitivity: Float = 1f,
) {
    private val _state = MutableStateFlow(PuckCursorState(mode = initialMode))
    val state: StateFlow<PuckCursorState> = _state

    fun setMode(mode: PuckTouchpadMode): List<PuckEvent> {
        if (_state.value.mode == mode) return emptyList()
        _state.value = _state.value.copy(
            mode = mode,
            isScrolling = mode == PuckTouchpadMode.SCROLL_WHEEL,
        )
        return listOf(PuckEvent.ModeChanged(mode))
    }

    fun reset() {
        _state.value = PuckCursorState(mode = _state.value.mode)
    }

    fun onInput(input: PuckTouchInput): List<PuckEvent> {
        val current = _state.value
        val events = mutableListOf<PuckEvent>()
        val scale = sensitivity.coerceIn(0.1f, 4f)
        when (input.action) {
            PuckTouchAction.DOWN -> {
                _state.value = current.copy(
                    isTouching = true,
                    isScrolling = current.mode == PuckTouchpadMode.SCROLL_WHEEL,
                    lastEventMillis = input.timestampMillis,
                )
            }

            PuckTouchAction.MOVE -> {
                if (current.mode == PuckTouchpadMode.SCROLL_WHEEL) {
                    val delta = -input.dy * scale
                    if (delta != 0f) {
                        events += PuckEvent.Scroll(delta)
                    }
                    _state.value = current.copy(
                        isScrolling = true,
                        lastEventMillis = input.timestampMillis,
                    )
                } else {
                    val gain = when (current.mode) {
                        PuckTouchpadMode.LASER_POINTER -> 0.65f
                        else -> 1.0f
                    }
                    val dx = input.dx * scale * gain
                    val dy = input.dy * scale * gain
                    val nextX = (current.cursorX + dx).coerceIn(-1f, 1f)
                    val nextY = (current.cursorY + dy).coerceIn(-1f, 1f)
                    if (dx != 0f || dy != 0f) {
                        events += PuckEvent.Move(nextX, nextY, dx, dy)
                    }
                    _state.value = current.copy(
                        cursorX = nextX,
                        cursorY = nextY,
                        isScrolling = false,
                        lastEventMillis = input.timestampMillis,
                    )
                }
            }

            PuckTouchAction.UP -> {
                _state.value = current.copy(
                    isTouching = false,
                    isScrolling = false,
                    lastEventMillis = input.timestampMillis,
                )
            }

            PuckTouchAction.SCROLL -> {
                val delta = -input.dy * scale
                if (delta != 0f) events += PuckEvent.Scroll(delta)
                _state.value = current.copy(
                    isScrolling = true,
                    lastEventMillis = input.timestampMillis,
                )
            }

            PuckTouchAction.TAP -> {
                _state.value = current.copy(
                    clickCount = current.clickCount + 1,
                    isTouching = false,
                    lastEventMillis = input.timestampMillis,
                )
                events += PuckEvent.Click(current.cursorX, current.cursorY, isDoubleClick = false)
            }

            PuckTouchAction.DOUBLE_TAP -> {
                _state.value = current.copy(
                    clickCount = current.clickCount + 2,
                    isTouching = false,
                    lastEventMillis = input.timestampMillis,
                )
                events += PuckEvent.Click(current.cursorX, current.cursorY, isDoubleClick = true)
            }

            PuckTouchAction.LONG_PRESS -> {
                _state.value = current.copy(
                    clickCount = current.clickCount + 1,
                    isTouching = false,
                    isScrolling = false,
                    lastEventMillis = input.timestampMillis,
                )
                events += PuckEvent.Click(
                    current.cursorX,
                    current.cursorY,
                    isDoubleClick = false,
                    isLongPress = true,
                )
            }
        }
        return events
    }
}
