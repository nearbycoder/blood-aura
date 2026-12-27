package com.bloodaura.core.input

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Co-op player slot identities, fixed to four simultaneous local players. */
enum class CoopPlayerSlot(val number: Int) {
    P1(1),
    P2(2),
    P3(3),
    P4(4);

    val displayName: String get() = "Player $number"

    companion object {
        fun fromNumber(number: Int): CoopPlayerSlot? =
            entries.firstOrNull { it.number == number }
    }
}

/** Physical controller family detected from USB VID/PID or Bluetooth advertised name. */
enum class GamepadModel(val displayName: String) {
    SONY_DUALSENSE("Sony DualSense"),
    SONY_DUALSHOCK_4("Sony DualShock 4"),
    XBOX_WIRELESS_CONTROLLER("Xbox Wireless Controller"),
    XBOX_ELITE_SERIES_2("Xbox Elite Wireless Controller Series 2"),
    NINTENDO_SWITCH_PRO("Nintendo Switch Pro Controller"),
    NINTENDO_JOYCON_LEFT("Nintendo Joy-Con (L)"),
    NINTENDO_JOYCON_RIGHT("Nintendo Joy-Con (R)"),
    NINTENDO_JOYCON_PAIR("Nintendo Joy-Con Pair"),
    EIGHTBITDO_PRO("8BitDo Pro"),
    EIGHTBITDO_ULTIMATE("8BitDo Ultimate"),
    STEAM_DECK_VIRTUAL_CONTROLLER("Steam Deck Virtual Controller"),
    GENERIC_HID("Generic HID Gamepad"),
}

/** Effective control layout exposed to the spatial game window. */
enum class GamepadLayout {
    STANDARD_TWIN_STICK,
    PLAYSTATION_TWIN_STICK,
    XBOX_TWIN_STICK,
    SWITCH_PRO_TWIN_STICK,
    JOYCON_PAIR_TWIN_STICK,
    JOYCON_SIDEWAYS_MINI,
    STEAM_DECK_VIRTUAL_TWIN_STICK,
    GENERIC_TWIN_STICK;

    val hasFullTwinStickLayout: Boolean
        get() = this != JOYCON_SIDEWAYS_MINI
}

/** Where routed normalized input is delivered. */
enum class WindowRoutingMode {
    /** All four controllers drive the currently focused game window (couch co-op). */
    ALL_TO_FOCUSED_GAME,

    /** Each player slot targets its own split-screen / spatial game window. */
    PER_PLAYER_WINDOW,

    /** Classic pass-and-play: only the active hotseat player routes input. */
    HOTSEAT_PASS,
}

/** Response curve applied after deadzone removal to normalized stick/trigger values. */
enum class ResponseCurve {
    LINEAR,
    EXPONENTIAL,
    S_CURVE,
}

/** Controller transport hint. Detection itself only needs VID/PID and Bluetooth name. */
enum class ControllerTransport {
    USB,
    BLUETOOTH,
    VIRTUAL,
    UNKNOWN,
}

/** Standardized axes shared by every supported controller family. */
enum class GamepadAxis(val isTrigger: Boolean = false) {
    LEFT_STICK_X,
    LEFT_STICK_Y,
    RIGHT_STICK_X,
    RIGHT_STICK_Y,
    LEFT_TRIGGER(isTrigger = true),
    RIGHT_TRIGGER(isTrigger = true),
}

/** Standardized buttons shared by every supported controller family. */
enum class GamepadButton {
    A,
    B,
    X,
    Y,
    DPAD_UP,
    DPAD_DOWN,
    DPAD_LEFT,
    DPAD_RIGHT,
    LEFT_BUMPER,
    RIGHT_BUMPER,
    LEFT_STICK_CLICK,
    RIGHT_STICK_CLICK,
    START,
    BACK,
    GUIDE,
    SHARE,
    OPTIONS,
    CAPTURE,
    MUTE,
    PADDLE_1,
    PADDLE_2,
    PADDLE_3,
    PADDLE_4,
}

/**
 * Normalization pipeline configuration.
 *
 * - [radialDeadzone] removes a center circle from each analog stick.
 * - [axialDeadzone] removes per-axis drift after radial rescaling.
 * - [outerDeadzone] defines where an axis reaches full deflection.
 * - [responseCurve] shapes the post-deadzone response.
 * - [triggerHairThreshold] activates a digital hair-trigger state; [triggerReleaseThreshold]
 *   releases it (hysteresis).
 */
data class InputNormalizationConfig(
    val radialDeadzone: Float = 0.15f,
    val axialDeadzone: Float = 0.12f,
    val outerDeadzone: Float = 1.0f,
    val responseCurve: ResponseCurve = ResponseCurve.LINEAR,
    val exponentialExponent: Float = 2.0f,
    val triggerHairThreshold: Float = 0.08f,
    val triggerReleaseThreshold: Float = 0.04f,
) {
    init {
        require(radialDeadzone >= 0f && radialDeadzone < 1f) {
            "radialDeadzone must be in [0, 1)"
        }
        require(axialDeadzone >= 0f && axialDeadzone < 1f) {
            "axialDeadzone must be in [0, 1)"
        }
        require(outerDeadzone > radialDeadzone && outerDeadzone <= 1f) {
            "outerDeadzone must be greater than radialDeadzone and at most 1"
        }
        require(exponentialExponent > 0f) { "exponentialExponent must be positive" }
        require(triggerHairThreshold in 0f..1f) { "triggerHairThreshold must be in [0, 1]" }
        require(triggerReleaseThreshold in 0f..1f) { "triggerReleaseThreshold must be in [0, 1]" }
        require(triggerReleaseThreshold <= triggerHairThreshold) {
            "triggerReleaseThreshold must not exceed triggerHairThreshold"
        }
    }
}

/** USB/Bluetooth identity presented by a physical or virtual controller. */
data class GamepadHardwareInfo(
    val vendorId: Int? = null,
    val productId: Int? = null,
    val bluetoothName: String? = null,
    val transport: ControllerTransport = ControllerTransport.UNKNOWN,
)

/**
 * Deterministic controller detection table. USB VID/PID is authoritative when present;
 * otherwise the Bluetooth name is matched case-insensitively. Unknown hardware falls back
 * to [GamepadModel.GENERIC_HID].
 */
object GamepadDetector {
    const val SONY_VENDOR_ID: Int = 0x054C
    const val MICROSOFT_VENDOR_ID: Int = 0x045E
    const val NINTENDO_VENDOR_ID: Int = 0x057E
    const val EIGHTBITDO_VENDOR_ID: Int = 0x2DC8
    const val VALVE_VENDOR_ID: Int = 0x28DE

    const val DUALSENSE_PRODUCT_ID: Int = 0x0CE6
    const val DUALSHOCK4_PRODUCT_ID: Int = 0x05C4
    const val DUALSHOCK4_V2_PRODUCT_ID: Int = 0x09CC
    const val SWITCH_PRO_PRODUCT_ID: Int = 0x2009
    const val JOYCON_LEFT_PRODUCT_ID: Int = 0x2006
    const val JOYCON_RIGHT_PRODUCT_ID: Int = 0x2007
    const val STEAM_DECK_VIRTUAL_PRODUCT_ID: Int = 0x1142

    private val dualSensePids = setOf(DUALSENSE_PRODUCT_ID, 0x0DF2)
    private val dualShock4Pids = setOf(DUALSHOCK4_PRODUCT_ID, DUALSHOCK4_V2_PRODUCT_ID, 0x05C5)
    private val xboxElitePids = setOf(0x0B00, 0x0B22, 0x0B05)
    private val xboxWirelessPids = setOf(0x0B12, 0x0B13, 0x0B20, 0x02FD, 0x02E0)
    private val eightBitDoUltimatePids = setOf(0x3105, 0x3106, 0x301B)
    private val eightBitDoProPids = setOf(0x6001, 0x6012, 0x3002)
    private val steamDeckPids = setOf(STEAM_DECK_VIRTUAL_PRODUCT_ID, 0x1205, 0x1206)

    fun detect(hardware: GamepadHardwareInfo): GamepadModel =
        detect(hardware.vendorId, hardware.productId, hardware.bluetoothName)

    fun detect(
        vendorId: Int? = null,
        productId: Int? = null,
        bluetoothName: String? = null,
    ): GamepadModel {
        if (vendorId != null && productId != null) {
            val byUsb = detectUsb(vendorId, productId)
            if (byUsb != null) return byUsb
        }
        return detectBluetoothName(bluetoothName) ?: GamepadModel.GENERIC_HID
    }

    private fun detectUsb(vendorId: Int, productId: Int): GamepadModel? = when (vendorId) {
        SONY_VENDOR_ID -> when {
            productId in dualSensePids -> GamepadModel.SONY_DUALSENSE
            productId in dualShock4Pids -> GamepadModel.SONY_DUALSHOCK_4
            else -> null
        }
        MICROSOFT_VENDOR_ID -> when {
            productId in xboxElitePids -> GamepadModel.XBOX_ELITE_SERIES_2
            productId in xboxWirelessPids -> GamepadModel.XBOX_WIRELESS_CONTROLLER
            else -> null
        }
        NINTENDO_VENDOR_ID -> when (productId) {
            SWITCH_PRO_PRODUCT_ID -> GamepadModel.NINTENDO_SWITCH_PRO
            JOYCON_LEFT_PRODUCT_ID -> GamepadModel.NINTENDO_JOYCON_LEFT
            JOYCON_RIGHT_PRODUCT_ID -> GamepadModel.NINTENDO_JOYCON_RIGHT
            else -> null
        }
        EIGHTBITDO_VENDOR_ID -> when {
            productId in eightBitDoUltimatePids -> GamepadModel.EIGHTBITDO_ULTIMATE
            productId in eightBitDoProPids -> GamepadModel.EIGHTBITDO_PRO
            else -> null
        }
        VALVE_VENDOR_ID -> if (productId in steamDeckPids) {
            GamepadModel.STEAM_DECK_VIRTUAL_CONTROLLER
        } else {
            null
        }
        else -> null
    }

    private fun detectBluetoothName(bluetoothName: String?): GamepadModel? {
        val name = bluetoothName?.trim()?.lowercase().orEmpty()
        if (name.isEmpty()) return null
        return when {
            "dualsense" in name -> GamepadModel.SONY_DUALSENSE
            "dualshock" in name || "ps4" in name || name == "wireless controller" ->
                GamepadModel.SONY_DUALSHOCK_4
            "elite series 2" in name || "xbox elite" in name -> GamepadModel.XBOX_ELITE_SERIES_2
            "xbox" in name -> GamepadModel.XBOX_WIRELESS_CONTROLLER
            "joy-con (l)" in name || "joycon (l)" in name ||
                "joy-con l" in name || "joycon l" in name -> GamepadModel.NINTENDO_JOYCON_LEFT
            "joy-con (r)" in name || "joycon (r)" in name ||
                "joy-con r" in name || "joycon r" in name -> GamepadModel.NINTENDO_JOYCON_RIGHT
            "nintendo switch pro" in name || "pro controller" in name ||
                "switch pro" in name -> GamepadModel.NINTENDO_SWITCH_PRO
            "8bitdo" in name && "ultimate" in name -> GamepadModel.EIGHTBITDO_ULTIMATE
            "8bitdo" in name || "pro 2" in name || "pro+" in name -> GamepadModel.EIGHTBITDO_PRO
            "steam deck" in name || "steam virtual" in name ->
                GamepadModel.STEAM_DECK_VIRTUAL_CONTROLLER
            else -> null
        }
    }

    fun layoutFor(model: GamepadModel): GamepadLayout = when (model) {
        GamepadModel.SONY_DUALSENSE,
        GamepadModel.SONY_DUALSHOCK_4,
        -> GamepadLayout.PLAYSTATION_TWIN_STICK
        GamepadModel.XBOX_WIRELESS_CONTROLLER,
        GamepadModel.XBOX_ELITE_SERIES_2,
        -> GamepadLayout.XBOX_TWIN_STICK
        GamepadModel.NINTENDO_SWITCH_PRO -> GamepadLayout.SWITCH_PRO_TWIN_STICK
        GamepadModel.NINTENDO_JOYCON_LEFT,
        GamepadModel.NINTENDO_JOYCON_RIGHT,
        -> GamepadLayout.JOYCON_SIDEWAYS_MINI
        GamepadModel.NINTENDO_JOYCON_PAIR -> GamepadLayout.JOYCON_PAIR_TWIN_STICK
        GamepadModel.EIGHTBITDO_PRO,
        GamepadModel.EIGHTBITDO_ULTIMATE,
        -> GamepadLayout.STANDARD_TWIN_STICK
        GamepadModel.STEAM_DECK_VIRTUAL_CONTROLLER -> GamepadLayout.STEAM_DECK_VIRTUAL_TWIN_STICK
        GamepadModel.GENERIC_HID -> GamepadLayout.GENERIC_TWIN_STICK
    }
}

/** Result of applying radial/axial deadzones plus a response curve to a stick pair. */
data class NormalizedStickPair(val x: Float, val y: Float)

/**
 * Pure, deterministic input normalization math shared by the router runtime and tests.
 * Runtime call sites use the allocation-free internal overloads that write into caller buffers.
 */
object GamepadNormalizer {
    fun applyResponseCurve(
        value: Float,
        curve: ResponseCurve,
        exponentialExponent: Float = 2f,
    ): Float {
        val clamped = value.coerceIn(-1f, 1f)
        if (clamped == 0f) return 0f
        val sign = if (clamped < 0f) -1f else 1f
        val magnitude = abs(clamped)
        val shaped = when (curve) {
            ResponseCurve.LINEAR -> magnitude
            ResponseCurve.EXPONENTIAL ->
                magnitude.toDouble().pow(exponentialExponent.toDouble()).toFloat()
            ResponseCurve.S_CURVE -> {
                val t = magnitude
                3f * t * t - 2f * t * t * t
            }
        }
        return sign * shaped
    }

    internal fun applyAxialDeadzone(value: Float, deadzone: Float): Float {
        if (value == 0f) return 0f
        val magnitude = abs(value)
        if (magnitude <= deadzone) return 0f
        val rescaled = ((magnitude - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        return if (value < 0f) -rescaled else rescaled
    }

    internal fun normalizeStickPairInto(
        rawX: Float,
        rawY: Float,
        config: InputNormalizationConfig,
        out: FloatArray,
    ) {
        val radial = config.radialDeadzone
        val outer = config.outerDeadzone
        val magnitude = sqrt(rawX * rawX + rawY * rawY)
        var x = 0f
        var y = 0f
        if (magnitude > radial && magnitude > 0f) {
            val clampedMagnitude = magnitude.coerceAtMost(1f)
            val rescaled = ((clampedMagnitude - radial) / (outer - radial)).coerceIn(0f, 1f)
            val scale = rescaled / magnitude
            x = rawX * scale
            y = rawY * scale
        }
        x = applyAxialDeadzone(x, config.axialDeadzone)
        y = applyAxialDeadzone(y, config.axialDeadzone)
        out[0] = applyResponseCurve(x, config.responseCurve, config.exponentialExponent)
        out[1] = applyResponseCurve(y, config.responseCurve, config.exponentialExponent)
    }

    fun normalizeStickPair(
        rawX: Float,
        rawY: Float,
        config: InputNormalizationConfig,
    ): NormalizedStickPair {
        val out = FloatArray(2)
        normalizeStickPairInto(rawX, rawY, config, out)
        return NormalizedStickPair(out[0], out[1])
    }

    internal fun triggerActiveAfter(
        rawValue: Float,
        wasActive: Boolean,
        config: InputNormalizationConfig,
    ): Boolean = if (wasActive) {
        rawValue > config.triggerReleaseThreshold
    } else {
        rawValue >= config.triggerHairThreshold
    }

    internal fun triggerValue(
        rawValue: Float,
        active: Boolean,
        config: InputNormalizationConfig,
    ): Float {
        if (!active) return 0f
        val span = (1f - config.triggerReleaseThreshold).coerceAtLeast(0.0001f)
        val remapped = ((rawValue - config.triggerReleaseThreshold) / span).coerceIn(0f, 1f)
        return applyResponseCurve(remapped, config.responseCurve, config.exponentialExponent)
    }
}

/** Discrete input event emitted by a physical controller. */
sealed class GamepadInputEvent {
    abstract val timestampMillis: Long

    data class Button(
        val button: GamepadButton,
        val pressed: Boolean,
        override val timestampMillis: Long = 0L,
    ) : GamepadInputEvent()

    data class Axis(
        val axis: GamepadAxis,
        val value: Float,
        override val timestampMillis: Long = 0L,
    ) : GamepadInputEvent()
}

/** Normalized input event after deadzones, response curves and trigger hysteresis. */
sealed class NormalizedGamepadInput {
    data class Button(
        val button: GamepadButton,
        val pressed: Boolean,
    ) : NormalizedGamepadInput()

    data class Axis(
        val axis: GamepadAxis,
        val value: Float,
        val triggerHairActive: Boolean = false,
    ) : NormalizedGamepadInput()
}

/** Input event resolved to a player slot and spatial window target. */
data class RoutedGamepadEvent(
    val deviceId: String,
    val virtualDeviceId: String,
    val slot: CoopPlayerSlot,
    val model: GamepadModel,
    val layout: GamepadLayout,
    val routingMode: WindowRoutingMode,
    val targetWindowId: String,
    val timestampMillis: Long,
    val event: NormalizedGamepadInput,
) {
    val playerNumber: Int get() = slot.number
}

/**
 * Mutable, reusable button/axis snapshot backing a virtual player. Updates write directly
 * into preallocated arrays so per-event normalization allocates nothing.
 */
class GamepadInputSnapshot internal constructor() {
    private val buttons = BooleanArray(GamepadButton.entries.size)
    private val axes = FloatArray(GamepadAxis.entries.size)
    private val triggerHair = BooleanArray(2)

    fun isPressed(button: GamepadButton): Boolean = buttons[button.ordinal]

    fun axis(axis: GamepadAxis): Float = axes[axis.ordinal]

    fun isTriggerHairActive(axis: GamepadAxis): Boolean = when (axis) {
        GamepadAxis.LEFT_TRIGGER -> triggerHair[0]
        GamepadAxis.RIGHT_TRIGGER -> triggerHair[1]
        else -> false
    }

    val pressedButtons: Set<GamepadButton>
        get() = GamepadButton.entries.filterTo(LinkedHashSet()) { buttons[it.ordinal] }

    val axisValues: Map<GamepadAxis, Float>
        get() {
            val result = LinkedHashMap<GamepadAxis, Float>(GamepadAxis.entries.size)
            for (axis in GamepadAxis.entries) result[axis] = axes[axis.ordinal]
            return result
        }

    /** Immutable copy for consumers; not used on the hot update path. */
    fun copy(): GamepadSnapshot = GamepadSnapshot(
        buttons.copyOf(),
        axes.copyOf(),
        triggerHair.copyOf(),
    )

    internal fun buttonsBackingArray(): BooleanArray = buttons

    internal fun axesBackingArray(): FloatArray = axes

    internal fun triggerHairBackingArray(): BooleanArray = triggerHair

    internal fun setButton(button: GamepadButton, pressed: Boolean) {
        buttons[button.ordinal] = pressed
    }

    internal fun setAxis(axis: GamepadAxis, value: Float) {
        axes[axis.ordinal] = value
    }

    internal fun setTriggerHairActive(axis: GamepadAxis, active: Boolean) {
        when (axis) {
            GamepadAxis.LEFT_TRIGGER -> triggerHair[0] = active
            GamepadAxis.RIGHT_TRIGGER -> triggerHair[1] = active
            else -> Unit
        }
    }

    internal fun reset() {
        buttons.fill(false)
        axes.fill(0f)
        triggerHair.fill(false)
    }
}

/** Immutable snapshot value (content equality) for UI/replay consumers. */
class GamepadSnapshot internal constructor(
    private val buttons: BooleanArray,
    private val axes: FloatArray,
    private val triggerHair: BooleanArray,
) {
    fun isPressed(button: GamepadButton): Boolean = buttons[button.ordinal]

    fun axis(axis: GamepadAxis): Float = axes[axis.ordinal]

    fun isTriggerHairActive(axis: GamepadAxis): Boolean = when (axis) {
        GamepadAxis.LEFT_TRIGGER -> triggerHair[0]
        GamepadAxis.RIGHT_TRIGGER -> triggerHair[1]
        else -> false
    }

    val pressedButtons: Set<GamepadButton>
        get() = GamepadButton.entries.filterTo(LinkedHashSet()) { buttons[it.ordinal] }

    val axisValues: Map<GamepadAxis, Float>
        get() {
            val result = LinkedHashMap<GamepadAxis, Float>(GamepadAxis.entries.size)
            for (axis in GamepadAxis.entries) result[axis] = axes[axis.ordinal]
            return result
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GamepadSnapshot) return false
        return buttons.contentEquals(other.buttons) &&
            axes.contentEquals(other.axes) &&
            triggerHair.contentEquals(other.triggerHair)
    }

    override fun hashCode(): Int {
        var result = buttons.contentHashCode()
        result = 31 * result + axes.contentHashCode()
        result = 31 * result + triggerHair.contentHashCode()
        return result
    }

    override fun toString(): String =
        "GamepadSnapshot(buttons=$pressedButtons, axes=$axisValues)"
}

/** A merged Left + Right Joy-Con pair occupying one virtual player slot. */
data class JoyConPairState(
    val virtualDeviceId: String,
    val leftDeviceId: String,
    val rightDeviceId: String,
    val slot: CoopPlayerSlot,
    val active: Boolean,
    val layout: GamepadLayout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
)

/** Occupied player slot and the physical controllers feeding it. */
data class CoopPlayerAssignment(
    val slot: CoopPlayerSlot,
    val virtualDeviceId: String,
    val physicalDeviceIds: List<String>,
    val model: GamepadModel,
    val layout: GamepadLayout,
)

/** Connected (or recently disconnected) physical controller state. */
data class ControllerConnectionState(
    val deviceId: String,
    val model: GamepadModel,
    val layout: GamepadLayout,
    val slot: CoopPlayerSlot?,
    val virtualDeviceId: String?,
    val pairedDeviceId: String?,
    val connected: Boolean,
    val pollingRateHz: Int,
    val lastEventTimestampMillis: Long,
    val snapshot: GamepadInputSnapshot,
)

/** Pause grace notice raised when a controller drops out mid-session. */
data class DisconnectGraceNotice(
    val deviceId: String,
    val virtualDeviceId: String,
    val slot: CoopPlayerSlot,
    val disconnectedAtMillis: Long,
    val graceDeadlineMillis: Long,
    val message: String,
) {
    fun isExpired(nowMillis: Long): Boolean = nowMillis >= graceDeadlineMillis
}

/** Immutable router state exposed through [MultiGamepadCoopRouter.state]. */
data class CoopRouterState(
    val routingMode: WindowRoutingMode = WindowRoutingMode.ALL_TO_FOCUSED_GAME,
    val focusedWindowId: String? = null,
    val playerWindows: Map<CoopPlayerSlot, String> = emptyMap(),
    val slots: Map<CoopPlayerSlot, CoopPlayerAssignment> = emptyMap(),
    val controllers: Map<String, ControllerConnectionState> = emptyMap(),
    val joyConPairs: Map<String, JoyConPairState> = emptyMap(),
    val gracePauses: List<DisconnectGraceNotice> = emptyList(),
    val rememberedSlots: Map<String, CoopPlayerSlot> = emptyMap(),
    val hotseatActiveSlot: CoopPlayerSlot? = null,
    val revision: Long = 0L,
) {
    val assignedPlayerCount: Int get() = slots.size

    val connectedControllerCount: Int
        get() = controllers.values.count { it.connected }

    fun assignmentForSlot(slot: CoopPlayerSlot): CoopPlayerAssignment? = slots[slot]

    fun controllerForDevice(deviceId: String): ControllerConnectionState? = controllers[deviceId]

    fun controllerForSlot(slot: CoopPlayerSlot): ControllerConnectionState? =
        slots[slot]?.physicalDeviceIds
            ?.firstNotNullOfOrNull { controllers[it] }
}

/**
 * Multi-controller Bluetooth/USB local co-op router for up to four simultaneous players.
 *
 * Responsibilities:
 * - Detect controller family from USB VID/PID and Bluetooth name.
 * - Assign deterministic P1..P4 slots, reclaim previous slots on reconnect, and support manual swaps.
 * - Merge a Joy-Con L + R pair into one twin-stick virtual player (and split back to two
 *   sideways mini controllers).
 * - Route normalized input to a focused window, per-player windows, or the active hotseat turn.
 * - Normalize sticks/triggers with zero-allocation in-place snapshot updates and estimate polling Hz.
 */
class MultiGamepadCoopRouter(
    val normalizationConfig: InputNormalizationConfig = InputNormalizationConfig(),
    val disconnectGraceMillis: Long = DEFAULT_DISCONNECT_GRACE_MILLIS,
) {
    init {
        require(disconnectGraceMillis >= 0L) { "disconnectGraceMillis must be non-negative" }
    }

    private val lock = Any()
    private val _state = MutableStateFlow(CoopRouterState())
    val state: StateFlow<CoopRouterState> = _state.asStateFlow()

    private val virtualRuntimes = mutableMapOf<String, VirtualInputRuntime>()
    private val pollingEstimators = mutableMapOf<String, PollingRateEstimator>()
    private val pairByDevice = mutableMapOf<String, String>()
    private val rememberedSlots = mutableMapOf<String, CoopPlayerSlot>()

    // ── Connection lifecycle ──────────────────────────────────────────────

    fun connectController(
        deviceId: String,
        hardware: GamepadHardwareInfo,
        timestampMillis: Long = 0L,
    ): CoopPlayerSlot? = connectController(
        deviceId = deviceId,
        vendorId = hardware.vendorId,
        productId = hardware.productId,
        bluetoothName = hardware.bluetoothName,
        timestampMillis = timestampMillis,
    )

    fun connectController(
        deviceId: String,
        vendorId: Int? = null,
        productId: Int? = null,
        bluetoothName: String? = null,
        timestampMillis: Long = 0L,
    ): CoopPlayerSlot? = synchronized(lock) {
        if (deviceId.isBlank()) return@synchronized null
        var s = purgeExpiredGrace(_state.value, timestampMillis)
        val existing = s.controllers[deviceId]
        if (existing != null && existing.connected) {
            if (s !== _state.value) commit(s)
            return@synchronized existing.slot
        }

        // Paired Joy-Con reconnect path: restore the shared virtual slot if the partner is present.
        val existingPair = pairByDevice[deviceId]?.let { s.joyConPairs[it] }
        if (existingPair != null) {
            val partnerId = if (existingPair.leftDeviceId == deviceId) {
                existingPair.rightDeviceId
            } else {
                existingPair.leftDeviceId
            }
            val partner = s.controllers[partnerId]
            if (partner != null && partner.connected) {
                val pairId = existingPair.virtualDeviceId
                val allowed = setOf(pairId, existingPair.leftDeviceId, existingPair.rightDeviceId)
                val candidate = claimableSlot(s, existingPair.slot, allowed)
                    ?: CoopPlayerSlot.entries.firstOrNull { isSlotClaimable(s, it, allowed) }
                    ?: run {
                        if (s !== _state.value) commit(s)
                        return@synchronized null
                    }
                val isLeftSide = existingPair.leftDeviceId == deviceId
                val detected = GamepadDetector.detect(vendorId, productId, bluetoothName)
                val sideModel = if (isLeftSide) {
                    GamepadModel.NINTENDO_JOYCON_LEFT
                } else {
                    GamepadModel.NINTENDO_JOYCON_RIGHT
                }
                val model = if (detected == sideModel) detected else sideModel
                val runtime = VirtualInputRuntime()
                virtualRuntimes[pairId] = runtime
                pollingEstimators[deviceId] = PollingRateEstimator()
                val updatedControllers = s.controllers.toMutableMap()
                updatedControllers[deviceId] = ControllerConnectionState(
                    deviceId = deviceId,
                    model = model,
                    layout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
                    slot = candidate,
                    virtualDeviceId = pairId,
                    pairedDeviceId = partnerId,
                    connected = true,
                    pollingRateHz = 0,
                    lastEventTimestampMillis = 0L,
                    snapshot = runtime.snapshot,
                )
                updatedControllers[partnerId] = partner.copy(
                    slot = candidate,
                    virtualDeviceId = pairId,
                    pairedDeviceId = deviceId,
                    layout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
                    snapshot = runtime.snapshot,
                )
                val pairState = existingPair.copy(
                    slot = candidate,
                    active = true,
                    layout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
                )
                val assignment = CoopPlayerAssignment(
                    slot = candidate,
                    virtualDeviceId = pairId,
                    physicalDeviceIds = listOf(existingPair.leftDeviceId, existingPair.rightDeviceId),
                    model = GamepadModel.NINTENDO_JOYCON_PAIR,
                    layout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
                )
                rememberedSlots[existingPair.leftDeviceId] = candidate
                rememberedSlots[existingPair.rightDeviceId] = candidate
                val newSlots = s.slots + (candidate to assignment)
                val grace = s.gracePauses.filterNot { it.virtualDeviceId == pairId }
                val hotseat = normalizeHotseat(s.routingMode, s.hotseatActiveSlot, newSlots)
                commit(
                    s.copy(
                        slots = newSlots,
                        controllers = updatedControllers,
                        joyConPairs = s.joyConPairs + (pairId to pairState),
                        gracePauses = grace,
                        hotseatActiveSlot = hotseat,
                    ),
                )
                return@synchronized candidate
            } else {
                // Partner vanished too: dissolve the stale pair and treat this Joy-Con as standalone.
                val pairId = existingPair.virtualDeviceId
                s = s.copy(
                    joyConPairs = s.joyConPairs - pairId,
                    gracePauses = s.gracePauses.filterNot { it.virtualDeviceId == pairId },
                )
                pairByDevice.remove(existingPair.leftDeviceId)
                pairByDevice.remove(existingPair.rightDeviceId)
                virtualRuntimes.remove(pairId)
            }
        }

        val model = GamepadDetector.detect(vendorId, productId, bluetoothName)
        val layout = GamepadDetector.layoutFor(model)
        val preferred = rememberedSlots[deviceId] ?: existing?.slot
        val allowedIds = setOf(deviceId)
        val candidate = claimableSlot(s, preferred, allowedIds)
            ?: CoopPlayerSlot.entries.firstOrNull { isSlotClaimable(s, it, allowedIds) }
            ?: run {
                if (s !== _state.value) commit(s)
                return@synchronized null
            }

        val runtime = VirtualInputRuntime()
        virtualRuntimes[deviceId] = runtime
        pollingEstimators[deviceId] = PollingRateEstimator()
        val assignment = CoopPlayerAssignment(
            slot = candidate,
            virtualDeviceId = deviceId,
            physicalDeviceIds = listOf(deviceId),
            model = model,
            layout = layout,
        )
        val controllerState = ControllerConnectionState(
            deviceId = deviceId,
            model = model,
            layout = layout,
            slot = candidate,
            virtualDeviceId = deviceId,
            pairedDeviceId = null,
            connected = true,
            pollingRateHz = 0,
            lastEventTimestampMillis = 0L,
            snapshot = runtime.snapshot,
        )
        rememberedSlots[deviceId] = candidate
        val newControllers = s.controllers + (deviceId to controllerState)
        val newSlots = s.slots + (candidate to assignment)
        val grace = s.gracePauses.filterNot {
            it.virtualDeviceId == deviceId || it.deviceId == deviceId
        }
        val hotseat = normalizeHotseat(s.routingMode, s.hotseatActiveSlot, newSlots)
        commit(
            s.copy(
                slots = newSlots,
                controllers = newControllers,
                gracePauses = grace,
                hotseatActiveSlot = hotseat,
            ),
        )
        candidate
    }

    fun disconnectController(deviceId: String, timestampMillis: Long = 0L): Boolean =
        synchronized(lock) {
            var s = purgeExpiredGrace(_state.value, timestampMillis)
            val controller = s.controllers[deviceId]
            if (controller == null || !controller.connected) {
                if (s !== _state.value) commit(s)
                return@synchronized false
            }

            val pairId = pairByDevice[deviceId]
            val pair = pairId?.let { s.joyConPairs[it] }
            if (pair != null && pair.active) {
                val partnerId = if (pair.leftDeviceId == deviceId) {
                    pair.rightDeviceId
                } else {
                    pair.leftDeviceId
                }
                val runtime = virtualRuntimes[pair.virtualDeviceId]
                runtime?.reset()
                val updatedControllers = s.controllers.toMutableMap()
                updatedControllers[deviceId] = controller.copy(
                    slot = null,
                    virtualDeviceId = null,
                    pairedDeviceId = partnerId,
                    connected = false,
                    pollingRateHz = 0,
                    lastEventTimestampMillis = 0L,
                )
                val partner = updatedControllers[partnerId]
                if (partner != null) {
                    updatedControllers[partnerId] = partner.copy(
                        slot = null,
                        virtualDeviceId = null,
                        pairedDeviceId = deviceId,
                        layout = GamepadLayout.JOYCON_SIDEWAYS_MINI,
                    )
                }
                pollingEstimators[deviceId] = PollingRateEstimator()
                rememberedSlots[pair.leftDeviceId] = pair.slot
                rememberedSlots[pair.rightDeviceId] = pair.slot
                val newSlots = s.slots - pair.slot
                val grace = s.gracePauses.filterNot { it.virtualDeviceId == pair.virtualDeviceId } +
                    graceNotice(deviceId, pair.virtualDeviceId, pair.slot, timestampMillis)
                val updatedPairs = s.joyConPairs + (
                    pair.virtualDeviceId to pair.copy(active = false)
                    )
                commit(
                    s.copy(
                        slots = newSlots,
                        controllers = updatedControllers,
                        joyConPairs = updatedPairs,
                        gracePauses = grace,
                        hotseatActiveSlot = normalizeHotseat(
                            s.routingMode,
                            s.hotseatActiveSlot,
                            newSlots,
                        ),
                    ),
                )
                return@synchronized true
            }

            if (pair != null && !pair.active) {
                // One half of an already-paused pair disconnected: just mark it absent.
                pollingEstimators[deviceId] = PollingRateEstimator()
                commit(
                    s.copy(
                        controllers = s.controllers + (
                            deviceId to controller.copy(
                                connected = false,
                                slot = null,
                                virtualDeviceId = null,
                                pairedDeviceId = null,
                                pollingRateHz = 0,
                            )
                            ),
                    ),
                )
                return@synchronized true
            }

            val slot = controller.slot
            if (slot == null) {
                if (s !== _state.value) commit(s)
                return@synchronized false
            }
            val runtime = virtualRuntimes[controller.virtualDeviceId ?: deviceId]
            runtime?.reset()
            pollingEstimators[deviceId] = PollingRateEstimator()
            rememberedSlots[deviceId] = slot
            val newSlots = s.slots - slot
            val grace = s.gracePauses.filterNot {
                it.virtualDeviceId == deviceId || it.slot == slot
            } + graceNotice(deviceId, controller.virtualDeviceId ?: deviceId, slot, timestampMillis)
            val updatedController = controller.copy(
                slot = null,
                virtualDeviceId = null,
                connected = false,
                pollingRateHz = 0,
                lastEventTimestampMillis = 0L,
            )
            commit(
                s.copy(
                    slots = newSlots,
                    controllers = s.controllers + (deviceId to updatedController),
                    gracePauses = grace,
                    hotseatActiveSlot = normalizeHotseat(
                        s.routingMode,
                        s.hotseatActiveSlot,
                        newSlots,
                    ),
                ),
            )
            true
        }

    fun expireGrace(nowMillis: Long): Boolean = synchronized(lock) {
        val current = _state.value
        val purged = purgeExpiredGrace(current, nowMillis)
        if (purged === current) {
            false
        } else {
            commit(purged)
            true
        }
    }

    /** Alias for host clocks that tick the router explicitly. */
    fun tick(nowMillis: Long): Boolean = expireGrace(nowMillis)

    private fun purgeExpiredGrace(state: CoopRouterState, nowMillis: Long): CoopRouterState {
        if (state.gracePauses.none { it.isExpired(nowMillis) }) return state
        return state.copy(
            gracePauses = state.gracePauses.filterNot { it.isExpired(nowMillis) },
        )
    }

    private fun graceNotice(
        deviceId: String,
        virtualDeviceId: String,
        slot: CoopPlayerSlot,
        timestampMillis: Long,
    ): DisconnectGraceNotice = DisconnectGraceNotice(
        deviceId = deviceId,
        virtualDeviceId = virtualDeviceId,
        slot = slot,
        disconnectedAtMillis = timestampMillis,
        graceDeadlineMillis = timestampMillis + disconnectGraceMillis,
        message = "Player ${slot.number} controller disconnected - game paused " +
            "(grace ${disconnectGraceMillis} ms)",
    )

    private fun isSlotClaimable(
        state: CoopRouterState,
        slot: CoopPlayerSlot,
        allowedGraceIds: Set<String>,
    ): Boolean {
        if (state.slots.containsKey(slot)) return false
        return state.gracePauses.none { notice ->
            notice.slot == slot &&
                notice.virtualDeviceId !in allowedGraceIds &&
                notice.deviceId !in allowedGraceIds
        }
    }

    private fun claimableSlot(
        state: CoopRouterState,
        preferred: CoopPlayerSlot?,
        allowedGraceIds: Set<String>,
    ): CoopPlayerSlot? {
        if (preferred != null && isSlotClaimable(state, preferred, allowedGraceIds)) {
            return preferred
        }
        return null
    }

    private fun normalizeHotseat(
        mode: WindowRoutingMode,
        current: CoopPlayerSlot?,
        slots: Map<CoopPlayerSlot, CoopPlayerAssignment>,
    ): CoopPlayerSlot? {
        if (mode != WindowRoutingMode.HOTSEAT_PASS) return null
        if (current != null && slots.containsKey(current)) return current
        return CoopPlayerSlot.entries.firstOrNull { slots.containsKey(it) }
    }

    // ── Joy-Con pairing / splitting ───────────────────────────────────────

    /** Merges a connected Joy-Con (L) and Joy-Con (R) into one twin-stick virtual player. */
    fun pairJoyCons(leftId: String, rightId: String): String? = synchronized(lock) {
        if (leftId.isBlank() || rightId.isBlank() || leftId == rightId) {
            return@synchronized null
        }
        val s = _state.value
        val left = s.controllers[leftId] ?: return@synchronized null
        val right = s.controllers[rightId] ?: return@synchronized null
        if (!left.connected || !right.connected) return@synchronized null
        if (left.model != GamepadModel.NINTENDO_JOYCON_LEFT) return@synchronized null
        if (right.model != GamepadModel.NINTENDO_JOYCON_RIGHT) return@synchronized null
        if (pairByDevice.containsKey(leftId) || pairByDevice.containsKey(rightId)) {
            return@synchronized null
        }
        val leftSlot = left.slot ?: return@synchronized null
        val rightSlot = right.slot ?: return@synchronized null
        if (left.virtualDeviceId != leftId || right.virtualDeviceId != rightId) {
            return@synchronized null
        }
        val pairSlot = if (leftSlot.number <= rightSlot.number) leftSlot else rightSlot
        val freedSlot = if (pairSlot == leftSlot) rightSlot else leftSlot
        val pairId = joyConPairVirtualId(leftId, rightId)
        val runtime = VirtualInputRuntime()
        virtualRuntimes.remove(leftId)
        virtualRuntimes.remove(rightId)
        virtualRuntimes[pairId] = runtime

        val assignment = CoopPlayerAssignment(
            slot = pairSlot,
            virtualDeviceId = pairId,
            physicalDeviceIds = listOf(leftId, rightId),
            model = GamepadModel.NINTENDO_JOYCON_PAIR,
            layout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
        )
        val newSlots = s.slots - leftSlot - rightSlot + (pairSlot to assignment)
        val updatedControllers = s.controllers.toMutableMap()
        updatedControllers[leftId] = left.copy(
            slot = pairSlot,
            virtualDeviceId = pairId,
            pairedDeviceId = rightId,
            layout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
            snapshot = runtime.snapshot,
        )
        updatedControllers[rightId] = right.copy(
            slot = pairSlot,
            virtualDeviceId = pairId,
            pairedDeviceId = leftId,
            layout = GamepadLayout.JOYCON_PAIR_TWIN_STICK,
            snapshot = runtime.snapshot,
        )
        val pairState = JoyConPairState(
            virtualDeviceId = pairId,
            leftDeviceId = leftId,
            rightDeviceId = rightId,
            slot = pairSlot,
            active = true,
        )
        pairByDevice[leftId] = pairId
        pairByDevice[rightId] = pairId
        rememberedSlots[leftId] = pairSlot
        rememberedSlots[rightId] = pairSlot
        val grace = s.gracePauses.filterNot {
            it.slot == freedSlot || it.slot == pairSlot ||
                it.deviceId == leftId || it.deviceId == rightId
        }
        val hotseatCurrent = when (s.hotseatActiveSlot) {
            null -> null
            freedSlot -> pairSlot
            else -> s.hotseatActiveSlot
        }
        val hotseat = normalizeHotseat(s.routingMode, hotseatCurrent, newSlots)
        commit(
            s.copy(
                slots = newSlots,
                controllers = updatedControllers,
                joyConPairs = s.joyConPairs + (pairId to pairState),
                gracePauses = grace,
                hotseatActiveSlot = hotseat,
            ),
        )
        pairId
    }

    /**
     * Splits a merged Joy-Con pair back into two independent sideways mini controllers.
     * Returns the two assigned slots (left first, right second) or an empty list if no
     * free slot is available or the pair does not exist / is paused.
     */
    fun splitJoyCons(pairOrDeviceId: String): List<CoopPlayerSlot> = synchronized(lock) {
        val s = _state.value
        val pairId = when {
            s.joyConPairs.containsKey(pairOrDeviceId) -> pairOrDeviceId
            pairByDevice.containsKey(pairOrDeviceId) -> pairByDevice[pairOrDeviceId]
            else -> null
        } ?: return@synchronized emptyList()
        val pair = s.joyConPairs[pairId] ?: return@synchronized emptyList()
        if (!pair.active) return@synchronized emptyList()
        val left = s.controllers[pair.leftDeviceId] ?: return@synchronized emptyList()
        val right = s.controllers[pair.rightDeviceId] ?: return@synchronized emptyList()
        if (!left.connected || !right.connected) return@synchronized emptyList()
        val occupiedOtherSlots = s.slots.keys.filter { it != pair.slot }
        if (occupiedOtherSlots.size >= MAX_PLAYERS - 1) return@synchronized emptyList()
        val leftSlot = pair.slot
        val rightSlot = CoopPlayerSlot.entries.firstOrNull { slot ->
            slot != leftSlot && slot !in occupiedOtherSlots &&
                s.gracePauses.none { it.slot == slot && it.virtualDeviceId != pairId }
        } ?: return@synchronized emptyList()

        val leftRuntime = VirtualInputRuntime()
        val rightRuntime = VirtualInputRuntime()
        virtualRuntimes.remove(pairId)
        virtualRuntimes[left.deviceId] = leftRuntime
        virtualRuntimes[right.deviceId] = rightRuntime
        val leftAssignment = CoopPlayerAssignment(
            slot = leftSlot,
            virtualDeviceId = left.deviceId,
            physicalDeviceIds = listOf(left.deviceId),
            model = GamepadModel.NINTENDO_JOYCON_LEFT,
            layout = GamepadLayout.JOYCON_SIDEWAYS_MINI,
        )
        val rightAssignment = CoopPlayerAssignment(
            slot = rightSlot,
            virtualDeviceId = right.deviceId,
            physicalDeviceIds = listOf(right.deviceId),
            model = GamepadModel.NINTENDO_JOYCON_RIGHT,
            layout = GamepadLayout.JOYCON_SIDEWAYS_MINI,
        )
        val newSlots = s.slots - leftSlot + (leftSlot to leftAssignment) + (rightSlot to rightAssignment)
        val updatedControllers = s.controllers.toMutableMap()
        updatedControllers[left.deviceId] = left.copy(
            slot = leftSlot,
            virtualDeviceId = left.deviceId,
            pairedDeviceId = null,
            layout = GamepadLayout.JOYCON_SIDEWAYS_MINI,
            snapshot = leftRuntime.snapshot,
        )
        updatedControllers[right.deviceId] = right.copy(
            slot = rightSlot,
            virtualDeviceId = right.deviceId,
            pairedDeviceId = null,
            layout = GamepadLayout.JOYCON_SIDEWAYS_MINI,
            snapshot = rightRuntime.snapshot,
        )
        pairByDevice.remove(pair.leftDeviceId)
        pairByDevice.remove(pair.rightDeviceId)
        rememberedSlots[left.deviceId] = leftSlot
        rememberedSlots[right.deviceId] = rightSlot
        val hotseatCurrent = if (s.hotseatActiveSlot == pair.slot) leftSlot else s.hotseatActiveSlot
        commit(
            s.copy(
                slots = newSlots,
                controllers = updatedControllers,
                joyConPairs = s.joyConPairs - pairId,
                hotseatActiveSlot = normalizeHotseat(s.routingMode, hotseatCurrent, newSlots),
            ),
        )
        listOf(leftSlot, rightSlot)
    }

    fun splitJoyCons(leftId: String, rightId: String): List<CoopPlayerSlot> =
        splitJoyCons(joyConPairVirtualId(leftId, rightId))

    fun joyConPairVirtualId(leftId: String, rightId: String): String =
        "$JOYCON_PAIR_PREFIX$leftId+$rightId"

    // ── Slot management ───────────────────────────────────────────────────

    /** Manual roster swap. If one side is empty the assignment moves into the empty slot. */
    fun swapSlots(slotA: CoopPlayerSlot, slotB: CoopPlayerSlot): Boolean = synchronized(lock) {
        if (slotA == slotB) return@synchronized false
        val s = _state.value
        val a = s.slots[slotA]
        val b = s.slots[slotB]
        if (a == null && b == null) return@synchronized false

        val newSlots = s.slots.toMutableMap()
        newSlots.remove(slotA)
        newSlots.remove(slotB)
        if (a != null) newSlots[slotB] = a.copy(slot = slotB)
        if (b != null) newSlots[slotA] = b.copy(slot = slotA)

        val updatedControllers = s.controllers.toMutableMap()
        if (a != null) {
            for (deviceId in a.physicalDeviceIds) {
                val controller = updatedControllers[deviceId] ?: continue
                updatedControllers[deviceId] = controller.copy(slot = slotB)
                rememberedSlots[deviceId] = slotB
            }
        }
        if (b != null) {
            for (deviceId in b.physicalDeviceIds) {
                val controller = updatedControllers[deviceId] ?: continue
                updatedControllers[deviceId] = controller.copy(slot = slotA)
                rememberedSlots[deviceId] = slotA
            }
        }

        var updatedPairs = s.joyConPairs
        if (a != null) {
            val pair = updatedPairs[a.virtualDeviceId]
            if (pair != null) {
                updatedPairs = updatedPairs + (a.virtualDeviceId to pair.copy(slot = slotB))
            }
        }
        if (b != null) {
            val pair = updatedPairs[b.virtualDeviceId]
            if (pair != null) {
                updatedPairs = updatedPairs + (b.virtualDeviceId to pair.copy(slot = slotA))
            }
        }

        val grace = s.gracePauses.filterNot { it.slot == slotA || it.slot == slotB }
        val hotseat = normalizeHotseat(s.routingMode, s.hotseatActiveSlot, newSlots)
        commit(
            s.copy(
                slots = newSlots,
                controllers = updatedControllers,
                joyConPairs = updatedPairs,
                gracePauses = grace,
                hotseatActiveSlot = hotseat,
            ),
        )
        true
    }

    fun setRoutingMode(mode: WindowRoutingMode): Unit = synchronized(lock) {
        val s = _state.value
        if (s.routingMode == mode) return@synchronized
        val hotseat = if (mode == WindowRoutingMode.HOTSEAT_PASS) {
            normalizeHotseat(mode, s.hotseatActiveSlot, s.slots)
        } else {
            null
        }
        commit(s.copy(routingMode = mode, hotseatActiveSlot = hotseat))
    }

    fun setFocusedWindow(windowId: String?): Unit = synchronized(lock) {
        val s = _state.value
        if (s.focusedWindowId == windowId) return@synchronized
        commit(s.copy(focusedWindowId = windowId))
    }

    fun setPlayerWindow(slot: CoopPlayerSlot, windowId: String?): Unit = synchronized(lock) {
        val s = _state.value
        val updated = if (windowId == null) {
            s.playerWindows - slot
        } else {
            s.playerWindows + (slot to windowId)
        }
        if (updated == s.playerWindows) return@synchronized
        commit(s.copy(playerWindows = updated))
    }

    fun clearPlayerWindows(): Unit = synchronized(lock) {
        val s = _state.value
        if (s.playerWindows.isEmpty()) return@synchronized
        commit(s.copy(playerWindows = emptyMap()))
    }

    fun setHotseatActiveSlot(slot: CoopPlayerSlot?): Boolean = synchronized(lock) {
        val s = _state.value
        if (slot != null && !s.slots.containsKey(slot)) return@synchronized false
        if (s.hotseatActiveSlot == slot) return@synchronized true
        commit(s.copy(hotseatActiveSlot = slot))
        true
    }

    /** Rotates the hotseat turn to the next occupied player slot, wrapping P4 -> P1. */
    fun advanceHotseatTurn(): CoopPlayerSlot? = synchronized(lock) {
        val s = _state.value
        val occupied = CoopPlayerSlot.entries.filter { s.slots.containsKey(it) }
        if (occupied.isEmpty()) {
            if (s.hotseatActiveSlot != null) commit(s.copy(hotseatActiveSlot = null))
            return@synchronized null
        }
        val current = s.hotseatActiveSlot
        val next = if (current == null) {
            occupied.first()
        } else {
            val index = occupied.indexOf(current)
            if (index < 0) occupied.first() else occupied[(index + 1) % occupied.size]
        }
        if (s.routingMode == WindowRoutingMode.HOTSEAT_PASS || current == null) {
            commit(s.copy(hotseatActiveSlot = next))
        }
        next
    }

    // ── Input routing and normalization ───────────────────────────────────

    /**
     * Routes one physical event for [deviceId] through the normalization pipeline and returns
     * the resolved target window event, or `null` when the controller is unknown/disconnected,
     * not the active hotseat player, targets a missing window, or sends an axis not owned by
     * its half of a merged Joy-Con pair.
     */
    fun routeInput(deviceId: String, event: GamepadInputEvent): RoutedGamepadEvent? =
        synchronized(lock) {
            val s = _state.value
            val controller = s.controllers[deviceId] ?: return@synchronized null
            if (!controller.connected) return@synchronized null
            val slot = controller.slot ?: return@synchronized null
            val assignment = s.slots[slot] ?: return@synchronized null
            if (deviceId !in assignment.physicalDeviceIds) return@synchronized null

            val estimator = pollingEstimators.getOrPut(deviceId) { PollingRateEstimator() }
            estimator.record(event.timestampMillis)
            val pollingRate = estimator.estimatedHz()

            if (s.routingMode == WindowRoutingMode.HOTSEAT_PASS &&
                s.hotseatActiveSlot != slot
            ) {
                return@synchronized null
            }
            val targetWindow = resolveTargetWindow(s, slot) ?: return@synchronized null

            val pair = s.joyConPairs[assignment.virtualDeviceId]
            if (pair != null && event is GamepadInputEvent.Axis) {
                val isLeftDevice = pair.leftDeviceId == deviceId
                val ownsAxis = when (event.axis) {
                    GamepadAxis.LEFT_STICK_X,
                    GamepadAxis.LEFT_STICK_Y,
                    GamepadAxis.LEFT_TRIGGER,
                    -> isLeftDevice
                    GamepadAxis.RIGHT_STICK_X,
                    GamepadAxis.RIGHT_STICK_Y,
                    GamepadAxis.RIGHT_TRIGGER,
                    -> !isLeftDevice
                }
                if (!ownsAxis) return@synchronized null
            }

            val runtime = virtualRuntimes[assignment.virtualDeviceId]
                ?: return@synchronized null
            val normalized: NormalizedGamepadInput = when (event) {
                is GamepadInputEvent.Button -> {
                    runtime.snapshot.setButton(event.button, event.pressed)
                    NormalizedGamepadInput.Button(event.button, event.pressed)
                }
                is GamepadInputEvent.Axis -> {
                    val value = runtime.applyAxis(event.axis, event.value, normalizationConfig)
                    NormalizedGamepadInput.Axis(
                        axis = event.axis,
                        value = value,
                        triggerHairActive = event.axis.isTrigger &&
                            runtime.snapshot.isTriggerHairActive(event.axis),
                    )
                }
            }

            val updatedControllers = s.controllers.toMutableMap()
            updatedControllers[deviceId] = controller.copy(
                layout = assignment.layout,
                pollingRateHz = pollingRate,
                lastEventTimestampMillis = event.timestampMillis,
                snapshot = runtime.snapshot,
            )
            commit(s.copy(controllers = updatedControllers))
            RoutedGamepadEvent(
                deviceId = deviceId,
                virtualDeviceId = assignment.virtualDeviceId,
                slot = slot,
                model = assignment.model,
                layout = assignment.layout,
                routingMode = s.routingMode,
                targetWindowId = targetWindow,
                timestampMillis = event.timestampMillis,
                event = normalized,
            )
        }

    private fun resolveTargetWindow(state: CoopRouterState, slot: CoopPlayerSlot): String? {
        val candidate = when (state.routingMode) {
            WindowRoutingMode.ALL_TO_FOCUSED_GAME -> state.focusedWindowId
            WindowRoutingMode.PER_PLAYER_WINDOW -> state.playerWindows[slot]
            WindowRoutingMode.HOTSEAT_PASS -> state.playerWindows[slot] ?: state.focusedWindowId
        }
        return candidate?.takeIf { it.isNotBlank() }
    }

    /** Latest polling estimate in Hz for a controller (0 until at least two timestamps exist). */
    fun pollingRateHz(deviceId: String): Int = synchronized(lock) {
        pollingEstimators[deviceId]?.estimatedHz()
            ?: _state.value.controllers[deviceId]?.pollingRateHz
            ?: 0
    }

    /** Immutable copy of a controller's current normalized snapshot. */
    fun snapshotFor(deviceId: String): GamepadSnapshot? = synchronized(lock) {
        _state.value.controllers[deviceId]?.snapshot?.copy()
    }

    private fun commit(state: CoopRouterState): CoopRouterState {
        val next = state.copy(
            rememberedSlots = rememberedSlots.toMap(),
            revision = _state.value.revision + 1L,
        )
        _state.value = next
        return next
    }

    private class VirtualInputRuntime {
        private val rawAxes = FloatArray(GamepadAxis.entries.size)
        private val triggerActive = BooleanArray(2)
        private val scratch = FloatArray(2)
        val snapshot = GamepadInputSnapshot()

        fun applyAxis(
            axis: GamepadAxis,
            rawValue: Float,
            config: InputNormalizationConfig,
        ): Float = when (axis) {
            GamepadAxis.LEFT_STICK_X,
            GamepadAxis.LEFT_STICK_Y,
            -> {
                rawAxes[axis.ordinal] = rawValue.coerceIn(-1f, 1f)
                GamepadNormalizer.normalizeStickPairInto(
                    rawAxes[GamepadAxis.LEFT_STICK_X.ordinal],
                    rawAxes[GamepadAxis.LEFT_STICK_Y.ordinal],
                    config,
                    scratch,
                )
                snapshot.setAxis(GamepadAxis.LEFT_STICK_X, scratch[0])
                snapshot.setAxis(GamepadAxis.LEFT_STICK_Y, scratch[1])
                if (axis == GamepadAxis.LEFT_STICK_X) scratch[0] else scratch[1]
            }
            GamepadAxis.RIGHT_STICK_X,
            GamepadAxis.RIGHT_STICK_Y,
            -> {
                rawAxes[axis.ordinal] = rawValue.coerceIn(-1f, 1f)
                GamepadNormalizer.normalizeStickPairInto(
                    rawAxes[GamepadAxis.RIGHT_STICK_X.ordinal],
                    rawAxes[GamepadAxis.RIGHT_STICK_Y.ordinal],
                    config,
                    scratch,
                )
                snapshot.setAxis(GamepadAxis.RIGHT_STICK_X, scratch[0])
                snapshot.setAxis(GamepadAxis.RIGHT_STICK_Y, scratch[1])
                if (axis == GamepadAxis.RIGHT_STICK_X) scratch[0] else scratch[1]
            }
            GamepadAxis.LEFT_TRIGGER,
            GamepadAxis.RIGHT_TRIGGER,
            -> {
                val clamped = rawValue.coerceIn(0f, 1f)
                rawAxes[axis.ordinal] = clamped
                val index = if (axis == GamepadAxis.LEFT_TRIGGER) 0 else 1
                val active = GamepadNormalizer.triggerActiveAfter(
                    clamped,
                    triggerActive[index],
                    config,
                )
                triggerActive[index] = active
                val value = GamepadNormalizer.triggerValue(clamped, active, config)
                snapshot.setAxis(axis, value)
                snapshot.setTriggerHairActive(axis, active)
                value
            }
        }

        fun reset() {
            rawAxes.fill(0f)
            triggerActive.fill(false)
            snapshot.reset()
        }
    }

    /**
     * Fixed-capacity ring buffer estimating polling rate from recent event timestamps.
     * Records no timestamps list allocations.
     */
    private class PollingRateEstimator(private val capacity: Int = 17) {
        init {
            require(capacity >= 2)
        }

        private val timestamps = LongArray(capacity)
        private var count = 0
        private var nextIndex = 0

        fun record(timestampMillis: Long) {
            timestamps[nextIndex] = timestampMillis
            nextIndex = (nextIndex + 1) % capacity
            if (count < capacity) count++
        }

        fun estimatedHz(): Int {
            if (count < 2) return 0
            val oldestIndex = if (count < capacity) 0 else nextIndex
            val newestIndex = (nextIndex - 1 + capacity) % capacity
            val span = timestamps[newestIndex] - timestamps[oldestIndex]
            if (span <= 0L) return 0
            val intervals = count - 1
            return ((intervals * 1000L) / span).toInt()
        }
    }

    companion object {
        const val MAX_PLAYERS: Int = 4
        const val DEFAULT_DISCONNECT_GRACE_MILLIS: Long = 30_000L
        const val JOYCON_PAIR_PREFIX: String = "joycon-pair:"
    }
}
