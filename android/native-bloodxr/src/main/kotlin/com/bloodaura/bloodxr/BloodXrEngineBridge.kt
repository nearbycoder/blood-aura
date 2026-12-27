package com.bloodaura.bloodxr

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraXrSceneState
import com.bloodaura.core.xr.BloodXrHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/** Voice orb animation states understood by the Blood XR stage. */
enum class VoiceOrbState(val index: Int, val wire: String) {
    IDLE(0, "idle"),
    LISTENING(1, "listening"),
    THINKING(2, "thinking"),
    SPEAKING(3, "speaking");

    companion object {
        fun fromIndex(index: Int): VoiceOrbState = entries.firstOrNull { it.index == index } ?: IDLE
        fun fromWire(raw: String?): VoiceOrbState {
            val value = raw?.trim()?.lowercase() ?: return IDLE
            return entries.firstOrNull { it.wire == value || it.name.lowercase() == value } ?: IDLE
        }
    }
}

/** A Blood XR world hosted by bloodxr.com, with its native Android library slug. */
data class BloodXrWorld(
    val id: String,
    val title: String,
    val url: String,
    val nativeLibSlug: String,
    val modeIndex: Int,
    val immersiveDefault: Boolean = true,
    val tagline: String = "",
) {
    /** Native Android/BXR shared library name for offline bundling (`libbloodxr_<slug>.so`). */
    val nativeLibraryName: String
        get() = "libbloodxr_${nativeLibSlug.replace('-', '_')}.so"
}

/** The eight Blood XR worlds linked from Blood Aura. */
object BloodXrWorldCatalog {
    const val BASE_URL: String = "https://bloodxr.com"

    val worlds: List<BloodXrWorld> = listOf(
        BloodXrWorld(
            id = "aura-hub",
            title = "Aura Hub",
            url = "$BASE_URL/worlds/aura-hub",
            nativeLibSlug = "aura-hub",
            modeIndex = 0,
            tagline = "Central Blood XR portal lobby: jump into every spatial world.",
        ),
        BloodXrWorld(
            id = "blood-hunt",
            title = "Blood Hunt",
            url = "$BASE_URL/worlds/blood-hunt",
            nativeLibSlug = "blood-hunt",
            modeIndex = 2,
            tagline = "Visceral 3D hunting arena built on Blood XR.",
        ),
        BloodXrWorld(
            id = "veinshot",
            title = "VeinShot",
            url = "$BASE_URL/worlds/veinshot",
            nativeLibSlug = "veinshot",
            modeIndex = 2,
            tagline = "120 Hz arterial rail shooter through living vessels.",
        ),
        BloodXrWorld(
            id = "mechanic-vr",
            title = "Mechanic VR",
            url = "$BASE_URL/worlds/mechanic-vr",
            nativeLibSlug = "mechanic-vr",
            modeIndex = 3,
            tagline = "Bare-hand engine repair bay with zero-allocation parts.",
        ),
        BloodXrWorld(
            id = "bloodmart",
            title = "BloodMart",
            url = "$BASE_URL/worlds/bloodmart",
            nativeLibSlug = "bloodmart",
            modeIndex = 4,
            tagline = "Surreal mixed-reality convenience store sandbox.",
        ),
        BloodXrWorld(
            id = "hold-my-beer",
            title = "Hold My Beer",
            url = "$BASE_URL/worlds/hold-my-beer",
            nativeLibSlug = "hold-my-beer",
            modeIndex = 4,
            tagline = "Physics bar-room party game for hands and controllers.",
        ),
        BloodXrWorld(
            id = "interior-designer-vr",
            title = "Interior Designer VR",
            url = "$BASE_URL/worlds/interior-designer-vr",
            nativeLibSlug = "interior-designer-vr",
            modeIndex = 3,
            tagline = "Room-scale spatial interior and lighting studio.",
        ),
        BloodXrWorld(
            id = "stylist-vr",
            title = "Stylist VR",
            url = "$BASE_URL/worlds/stylist-vr",
            nativeLibSlug = "stylist-vr",
            modeIndex = 3,
            tagline = "Hair, wardrobe and colour styling mirror studio.",
        ),
    )

    fun all(): List<BloodXrWorld> = worlds

    fun byId(id: String): BloodXrWorld? {
        val key = id.trim().lowercase()
        return worlds.firstOrNull { it.id == key || it.nativeLibSlug == key }
    }

    fun forMode(modeIndex: Int): List<BloodXrWorld> = worlds.filter { it.modeIndex == modeIndex }

    fun nativeLibraryFor(id: String): String? = byId(id)?.nativeLibraryName
}

/** Per-frame counters returned by [BloodXrEngineBridge.step]. */
data class XrFrameSummary(
    val draws: Int,
    val instances: Int,
    val events: Int,
    val triangles: Int,
    val meshCount: Int,
    val materialCount: Int,
    val meshRevision: Int,
    val materialRevision: Int,
    val trapped: Boolean = false,
)

/** Mesh metadata from [BloodXrEngineBridge.meshInfo]. */
data class XrMeshInfo(
    val vertices: Int,
    val indices: Int,
    val revision: Int,
    val vertexRoom: Int,
    val indexRoom: Int,
)

/** Live stage telemetry decoded from `aura_state`. */
data class XrStageState(
    val modeIndex: Int,
    val openPanels: Int,
    val curvatureDeg: Float,
    val dimmingLevel: Int,
    val accentHex: Int,
    val voice: VoiceOrbState,
    val workspaceYawRad: Float,
    val ambientParticles: Boolean,
    val frames: Long,
    val timeMs: Int,
    val targetHz: Int,
    val focusSlot: Int,
    val launcherVisible: Boolean,
    val gridVisible: Boolean,
    val nativeStageLoaded: Boolean,
) {
    val accentHexString: String get() = "#%06X".format(accentHex and 0xFFFFFF)
}

/**
 * JNI bridge to `libbloodxr_host.so`, which in turn speaks bxr.abi v1 to the real Blood 0.0.22
 * spatial stage (`libblood_aura_xr.so`) or serves the embedded fallback scene descriptor.
 *
 * The bridge keeps reusable frame buffers so the 120 Hz OpenXR render loop allocates nothing.
 * Feed head/eye/hand data through [setHeadPose], [setEyeMatrices], [setHand] and call [step].
 */
class BloodXrEngineBridge(private val libraryPath: String? = null) : Closeable {

    private val handle: Long =
        if (hostLibraryLoaded) runCatching { nativeCreate(libraryPath) }.getOrDefault(0L) else 0L

    private val configWords: IntArray = IntArray(CFG_WORDS).also { words ->
        if (handle != 0L) runCatching { nativeConfig(handle, words) }
    }

    val abiVersion: Int get() = configWords[CFG_VERSION]
    val wants: Int get() = configWords[CFG_WANTS]
    val targetHz: Int get() = configWords[CFG_TARGET_HZ].takeIf { it > 0 } ?: 120
    val maxInstances: Int = configWords[CFG_MAX_INSTANCES].takeIf { it > 0 } ?: DEFAULT_MAX_INSTANCES
    val maxDraws: Int = configWords[CFG_MAX_DRAWS].takeIf { it > 0 } ?: DEFAULT_MAX_DRAWS
    val maxEvents: Int = configWords[CFG_MAX_EVENTS].takeIf { it > 0 } ?: DEFAULT_MAX_EVENTS

    /** True when the real `libblood_aura_xr.so` Blood stage is loaded (false = fallback descriptor). */
    val isNativeStageLoaded: Boolean
        get() = if (!usable) false else runCatching { nativeHasNativeLibrary(handle) }.getOrDefault(false)

    val isAvailable: Boolean get() = usable

    /** Reusable output buffers filled by [step]. */
    val outHeader: IntArray = IntArray(OUT_WORDS)
    val instanceBuffer: FloatArray = FloatArray(maxInstances * INSTANCE_STRIDE)
    val drawBuffer: IntArray = IntArray(maxDraws * DRAW_STRIDE)
    val eventBuffer: IntArray = IntArray(maxEvents * EVENT_STRIDE)
    val environmentBuffer: FloatArray = FloatArray(ENV_WORDS)
    val statusWords: IntArray = IntArray(STATUS_WORDS)
    private val materialBuffer: FloatArray = FloatArray(MAX_MATERIALS * MATERIAL_STRIDE)
    private val meshInfoBuffer: IntArray = IntArray(MESH_INFO_WORDS)
    private val headPoseBuffer: FloatArray = FloatArray(7)
    private val tempGripPose: FloatArray = FloatArray(7)
    private val tempAimPose: FloatArray = FloatArray(7)

    @Volatile
    private var released: Boolean = false

    private val usable: Boolean
        get() = hostLibraryLoaded && handle != 0L && !released

    init {
        if (handle != 0L) {
            // XREAL Aura defaults: 120 Hz, additive optics in AR, 1920x1200 per eye.
            configure(refreshHz = targetHz, mode = MODE_AR, blend = BLEND_ADDITIVE)
        }
    }

    /** Configures display refresh rate, xr mode, blend mode and per-eye resolution. */
    fun configure(
        refreshHz: Int = 120,
        mode: Int = MODE_AR,
        blend: Int = BLEND_ADDITIVE,
        eyeWidthPx: Int = 1920,
        eyeHeightPx: Int = 1200,
    ) {
        if (!usable) return
        runCatching { nativeConfigure(handle, refreshHz, mode, blend, eyeWidthPx, eyeHeightPx) }
    }

    fun setFrameTime(timeSeconds: Float, dtSeconds: Float) {
        if (!usable) return
        runCatching { nativeSetFrameTime(handle, timeSeconds, dtSeconds) }
    }

    /** Head pose in room space: position xyz (metres), quaternion xyzw. */
    fun setHeadPose(x: Float, y: Float, z: Float, qx: Float = 0f, qy: Float = 0f, qz: Float = 0f, qw: Float = 1f) {
        headPoseBuffer[0] = x
        headPoseBuffer[1] = y
        headPoseBuffer[2] = z
        headPoseBuffer[3] = qx
        headPoseBuffer[4] = qy
        headPoseBuffer[5] = qz
        headPoseBuffer[6] = qw
        if (!usable) return
        runCatching { nativeSetHead(handle, headPoseBuffer) }
    }

    fun setHeadPose(pose: FloatArray) {
        require(pose.size >= 7) { "pose needs 7 floats (xyz, quaternion xyzw)" }
        setHeadPose(pose[0], pose[1], pose[2], pose[3], pose[4], pose[5], pose[6])
    }

    /** Column-major 4x4 view and projection matrices for eye 0 (left) or 1 (right). */
    fun setEyeMatrices(eye: Int, view: FloatArray, projection: FloatArray) {
        require(eye == 0 || eye == 1) { "eye must be 0 (left) or 1 (right)" }
        require(view.size >= 16 && projection.size >= 16) { "matrices need 16 floats" }
        if (!usable) return
        runCatching { nativeSetEye(handle, eye, view, projection) }
    }

    fun setStereoEyes(
        leftView: FloatArray,
        leftProjection: FloatArray,
        rightView: FloatArray,
        rightProjection: FloatArray,
    ) {
        setEyeMatrices(0, leftView, leftProjection)
        setEyeMatrices(1, rightView, rightProjection)
    }

    /**
     * One hand record in bxr.abi layout. `joints` may carry 25 contract joints (200 floats) or
     * XREAL Aura's 26 tracked joints (208 floats); the first 25 WebXR-order joints are sent to Blood.
     */
    fun setHand(
        hand: Int,
        kind: Int,
        tracked: Int,
        buttons: Int = 0,
        trigger: Float = 0f,
        squeeze: Float = 0f,
        stickX: Float = 0f,
        stickY: Float = 0f,
        gripPose: FloatArray? = null,
        aimPose: FloatArray? = null,
        joints: FloatArray? = null,
    ) {
        require(hand == 0 || hand == 1) { "hand must be 0 (left) or 1 (right)" }
        if (!usable) return
        runCatching {
            nativeSetHand(
                handle, hand, kind, tracked, buttons, trigger, squeeze, stickX, stickY,
                gripPose, aimPose, joints,
            )
        }
    }

    /** Sets a tracked controller/hand from grip and aim poses with no joint array. */
    fun setHandPose(
        hand: Int,
        kind: Int,
        tracked: Int,
        gripPose: FloatArray,
        aimPose: FloatArray = gripPose,
        trigger: Float = 0f,
        squeeze: Float = 0f,
        buttons: Int = 0,
    ) {
        setHand(hand, kind, tracked, buttons, trigger, squeeze, 0f, 0f, gripPose, aimPose, null)
    }

    /** Convenience for bare 26-joint hands where the index fingertip drives pinches. */
    fun setTrackedHand(
        hand: Int,
        gripPose: FloatArray,
        aimPose: FloatArray,
        joints: FloatArray,
        pinching: Boolean,
    ) {
        setHand(
            hand = hand,
            kind = HAND_TRACKED_HAND,
            tracked = TRACKED_GRIP or TRACKED_AIM or TRACKED_JOINTS,
            buttons = if (pinching) BTN_TRIGGER else 0,
            trigger = if (pinching) 1f else 0f,
            squeeze = if (pinching) 1f else 0f,
            gripPose = gripPose,
            aimPose = aimPose,
            joints = joints,
        )
    }

    fun clearHand(hand: Int) {
        if (!usable) return
        runCatching {
            nativeSetHand(handle, hand, HAND_NONE, 0, 0, 0f, 0f, 0f, 0f, tempGripPose, tempAimPose, null)
        }
    }

    /** Steps the Blood XR stage one frame and fills [outHeader], [instanceBuffer], [drawBuffer], etc. */
    fun step(): XrFrameSummary {
        if (!usable) return EMPTY_FRAME
        val code = runCatching {
            nativeStep(handle, outHeader, instanceBuffer, drawBuffer, eventBuffer, environmentBuffer)
        }.getOrDefault(-3)
        return XrFrameSummary(
            draws = outHeader[OUT_DRAWS],
            instances = outHeader[OUT_INSTANCES],
            events = outHeader[OUT_EVENTS],
            triangles = outHeader[OUT_TRIANGLES],
            meshCount = outHeader[OUT_MESH_COUNT],
            materialCount = outHeader[OUT_MATERIAL_COUNT],
            meshRevision = outHeader[OUT_MESH_REV],
            materialRevision = outHeader[OUT_MATERIAL_REV],
            trapped = code < 0,
        )
    }

    fun meshInfo(meshId: Int): XrMeshInfo {
        if (!usable) return XrMeshInfo(0, 0, 0, 0, 0)
        runCatching { nativeMeshInfo(handle, meshId, meshInfoBuffer) }
        return XrMeshInfo(
            vertices = meshInfoBuffer[0],
            indices = meshInfoBuffer[1],
            revision = meshInfoBuffer[2],
            vertexRoom = meshInfoBuffer[3],
            indexRoom = meshInfoBuffer[4],
        )
    }

    fun copyMesh(meshId: Int, vertices: FloatArray, indices: IntArray) {
        if (!usable) return
        runCatching { nativeCopyMesh(handle, meshId, vertices, indices) }
    }

    /** Copies the stage material table (128 x 16 floats) into a new array. */
    fun copyMaterials(): FloatArray {
        if (usable) runCatching { nativeCopyMaterials(handle, materialBuffer) }
        return materialBuffer.copyOf()
    }

    fun copyMaterials(destination: FloatArray) {
        if (!usable) return
        runCatching { nativeCopyMaterials(handle, destination) }
    }

    /** Numeric `aura_command`. See [OP_SET_MODE] ... [OP_CLOSE_ALL]. Returns true on success. */
    fun command(op: Int, a: Int = 0, b: Int = 0, x: Float = 0f, y: Float = 0f, z: Float = 0f): Boolean {
        if (!usable) return false
        return runCatching { nativeCommand(handle, op, a, b, x, y, z) == 0 }.getOrDefault(false)
    }

    /** Text `aura_apply_command`: "mode imax_cinema", "curvature 36", "voice speaking". */
    fun applyCommand(command: String): Boolean {
        if (!usable) return false
        return runCatching { nativeApplyCommand(handle, command, statusWords) == 0 }.getOrDefault(false)
    }

    /** Tool call (`bxr_tool`) by OpenAI/protocol tool name and float arguments. */
    fun toolCall(name: String, vararg args: Float): Boolean {
        if (!usable) return false
        return runCatching { nativeTool(handle, name, args, statusWords) == 0 }.getOrDefault(false)
    }

    fun setMode(modeIndex: Int): Boolean = command(OP_SET_MODE, modeIndex)

    fun applyMode(mode: AuraMode): Boolean = setMode(mode.ordinal)

    fun addPanel(): Boolean = command(OP_ADD_PANEL)

    fun closePanel(index: Int = -1): Boolean =
        if (index < 0) command(OP_CLOSE_PANEL, 0, 0, -1f) else command(OP_CLOSE_PANEL, index)

    fun setCurvature(degrees: Float): Boolean = command(OP_SET_CURVATURE, 0, 0, degrees.coerceIn(0f, 60f))

    fun setDimming(level: Int): Boolean = command(OP_SET_DIMMING, level.coerceIn(0, 5))

    fun setAccent(hex: Int): Boolean = command(OP_SET_ACCENT, hex and 0xFFFFFF)

    fun setAccentHex(hex: String): Boolean {
        val parsed = parseHexColor(hex) ?: return false
        return setAccent(parsed)
    }

    fun setVoice(state: VoiceOrbState): Boolean = command(OP_SET_VOICE, state.index)

    fun setVoice(state: Int): Boolean = command(OP_SET_VOICE, state.coerceIn(0, 3))

    fun recenter(): Boolean = command(OP_RECENTER)

    fun setPanelCount(count: Int): Boolean = command(OP_SET_PANEL_COUNT, count.coerceIn(0, 16))

    fun setAmbient(enabled: Boolean): Boolean = command(OP_SET_AMBIENT, if (enabled) 1 else 0)

    fun focusPanel(index: Int): Boolean = command(OP_FOCUS_PANEL, index)

    fun closeAllPanels(): Boolean = command(OP_CLOSE_ALL)

    /** Applies the shared protocol's XR scene mutation to the running 3D stage. */
    fun mutateScene(scene: AuraXrSceneState): Boolean {
        var ok = setAccentHex(scene.accentColorHex)
        ok = setAmbient(scene.ambientParticles) && ok
        return ok
    }

    /** Reads the current stage telemetry via `aura_state`. */
    fun state(): XrStageState {
        if (!usable) {
            return XrStageState(
                modeIndex = 0, openPanels = 0, curvatureDeg = 0f, dimmingLevel = 0,
                accentHex = 0xFF3B5C, voice = VoiceOrbState.IDLE, workspaceYawRad = 0f,
                ambientParticles = false, frames = 0L, timeMs = 0, targetHz = targetHz,
                focusSlot = 0, launcherVisible = false, gridVisible = false, nativeStageLoaded = false,
            )
        }
        runCatching { nativeState(handle, statusWords) }
        return statusToState()
    }

    fun stateWords(): IntArray {
        if (usable) runCatching { nativeState(handle, statusWords) }
        return statusWords.copyOf()
    }

    private fun statusToState(): XrStageState {
        val yawBits = statusWords[STATUS_WORKSPACE_YAW]
        return XrStageState(
            modeIndex = statusWords[STATUS_MODE],
            openPanels = statusWords[STATUS_OPEN_PANELS],
            curvatureDeg = statusWords[STATUS_CURVATURE] / 100f,
            dimmingLevel = statusWords[STATUS_DIMMING],
            accentHex = statusWords[STATUS_ACCENT] and 0xFFFFFF,
            voice = VoiceOrbState.fromIndex(statusWords[STATUS_VOICE]),
            workspaceYawRad = Float.fromBits(yawBits),
            ambientParticles = statusWords[STATUS_AMBIENT] != 0,
            frames = statusWords[STATUS_FRAMES].toLong() and 0xFFFFFFFFL,
            timeMs = statusWords[STATUS_TIME_MS],
            targetHz = statusWords[STATUS_TARGET_HZ].takeIf { it > 0 } ?: targetHz,
            focusSlot = statusWords[STATUS_FOCUS_SLOT],
            launcherVisible = statusWords[STATUS_LAUNCHER] != 0,
            gridVisible = statusWords[STATUS_GRID] != 0,
            nativeStageLoaded = isNativeStageLoaded,
        )
    }

    override fun close() {
        if (released) return
        released = true
        if (hostLibraryLoaded && handle != 0L) runCatching { nativeDestroy(handle) }
    }

    companion object {
        // bxr.abi v1 contract constants.
        const val ABI_VERSION: Int = 1
        const val CFG_WORDS: Int = 16
        const val CFG_VERSION: Int = 0
        const val CFG_MAX_INSTANCES: Int = 1
        const val CFG_MAX_DRAWS: Int = 2
        const val CFG_MAX_EVENTS: Int = 3
        const val CFG_WANTS: Int = 4
        const val CFG_TARGET_HZ: Int = 5
        const val WANT_VR: Int = 1
        const val WANT_AR: Int = 2
        const val WANT_HANDS: Int = 4
        const val WANT_PLANES: Int = 8
        const val WANT_DEPTH: Int = 16
        const val WANT_LIGHT: Int = 32
        const val WANT_ANCHORS: Int = 64
        const val MODE_FLAT: Int = 0
        const val MODE_VR: Int = 1
        const val MODE_AR: Int = 2
        const val BLEND_OPAQUE: Int = 0
        const val BLEND_ALPHA: Int = 1
        const val BLEND_ADDITIVE: Int = 2
        const val DEVICE_ANDROID_XR: Int = 3
        const val HAND_NONE: Int = 0
        const val HAND_CONTROLLER: Int = 1
        const val HAND_TRACKED_HAND: Int = 2
        const val TRACKED_GRIP: Int = 1
        const val TRACKED_AIM: Int = 2
        const val TRACKED_JOINTS: Int = 4
        const val BTN_TRIGGER: Int = 1
        const val BTN_SQUEEZE: Int = 2
        const val JOINT_COUNT_CONTRACT: Int = 25
        const val JOINT_COUNT_AURA: Int = 26
        const val JOINT_STRIDE: Int = 8
        const val OUT_WORDS: Int = 32
        const val OUT_DRAWS: Int = 0
        const val OUT_INSTANCES: Int = 1
        const val OUT_EVENTS: Int = 2
        const val OUT_MESH_REV: Int = 3
        const val OUT_MESH_COUNT: Int = 4
        const val OUT_MATERIAL_REV: Int = 5
        const val OUT_MATERIAL_COUNT: Int = 6
        const val OUT_TRIANGLES: Int = 10
        const val INSTANCE_STRIDE: Int = 12
        const val INST_POS: Int = 0
        const val INST_COLOR: Int = 3
        const val INST_ROT: Int = 4
        const val INST_SCALE: Int = 8
        const val INST_PARAM: Int = 11
        const val DRAW_STRIDE: Int = 4
        const val DRAW_MESH: Int = 0
        const val DRAW_MATERIAL: Int = 1
        const val DRAW_FIRST: Int = 2
        const val DRAW_COUNT: Int = 3
        const val MAX_MATERIALS: Int = 128
        const val MATERIAL_STRIDE: Int = 16
        const val ENV_WORDS: Int = 96
        const val MESH_INFO_WORDS: Int = 5
        const val EVENT_STRIDE: Int = 8
        const val DEFAULT_MAX_INSTANCES: Int = 4096
        const val DEFAULT_MAX_DRAWS: Int = 512
        const val DEFAULT_MAX_EVENTS: Int = 128

        // aura_command opcodes.
        const val OP_SET_MODE: Int = 0
        const val OP_ADD_PANEL: Int = 1
        const val OP_CLOSE_PANEL: Int = 2
        const val OP_SET_CURVATURE: Int = 3
        const val OP_SET_DIMMING: Int = 4
        const val OP_SET_ACCENT: Int = 5
        const val OP_SET_VOICE: Int = 6
        const val OP_SET_YAW: Int = 7
        const val OP_RECENTER: Int = 8
        const val OP_SET_PANEL_COUNT: Int = 9
        const val OP_SET_AMBIENT: Int = 10
        const val OP_TOGGLE_VOICE: Int = 11
        const val OP_FOCUS_PANEL: Int = 12
        const val OP_CLOSE_ALL: Int = 13

        // aura_state word indices.
        const val STATUS_WORDS: Int = 16
        const val STATUS_VERSION: Int = 0
        const val STATUS_MODE: Int = 1
        const val STATUS_OPEN_PANELS: Int = 2
        const val STATUS_CURVATURE: Int = 3
        const val STATUS_DIMMING: Int = 4
        const val STATUS_ACCENT: Int = 5
        const val STATUS_VOICE: Int = 6
        const val STATUS_WORKSPACE_YAW: Int = 7
        const val STATUS_AMBIENT: Int = 8
        const val STATUS_FRAMES: Int = 9
        const val STATUS_TIME_MS: Int = 10
        const val STATUS_TARGET_HZ: Int = 11
        const val STATUS_FOCUS_SLOT: Int = 12
        const val STATUS_LAUNCHER: Int = 13
        const val STATUS_GRID: Int = 14

        private val EMPTY_FRAME = XrFrameSummary(0, 0, 0, 0, 0, 0, 0, 0)

        private var hostLibraryLoaded: Boolean = false

        init {
            hostLibraryLoaded = runCatching {
                System.loadLibrary("bloodxr_host")
                true
            }.getOrDefault(false)
        }

        internal fun parseHexColor(raw: String?): Int? {
            if (raw == null) return null
            var text = raw.trim().lowercase()
            if (text.startsWith("#")) text = text.substring(1)
            if (text.startsWith("0x")) text = text.substring(2)
            if (text.length != 6) return null
            return text.toIntOrNull(16)?.and(0xFFFFFF)
        }

        @JvmStatic external fun nativeCreate(libraryPath: String?): Long
        @JvmStatic external fun nativeDestroy(handle: Long)
        @JvmStatic external fun nativeHasNativeLibrary(handle: Long): Boolean
        @JvmStatic external fun nativeConfig(handle: Long, out: IntArray): Int
        @JvmStatic external fun nativeConfigure(
            handle: Long, refreshHz: Int, mode: Int, blend: Int, eyeWidth: Int, eyeHeight: Int,
        ): Int
        @JvmStatic external fun nativeSetFrameTime(handle: Long, timeSeconds: Float, dtSeconds: Float): Int
        @JvmStatic external fun nativeSetHead(handle: Long, pose: FloatArray): Int
        @JvmStatic external fun nativeSetEye(
            handle: Long, eye: Int, view: FloatArray, projection: FloatArray,
        ): Int
        @JvmStatic external fun nativeSetHand(
            handle: Long, hand: Int, kind: Int, tracked: Int, buttons: Int,
            trigger: Float, squeeze: Float, stickX: Float, stickY: Float,
            gripPose: FloatArray?, aimPose: FloatArray?, joints: FloatArray?,
        ): Int
        @JvmStatic external fun nativeStep(
            handle: Long, out: IntArray, instances: FloatArray, draws: IntArray,
            events: IntArray, env: FloatArray,
        ): Int
        @JvmStatic external fun nativeMeshInfo(handle: Long, meshId: Int, out: IntArray): Int
        @JvmStatic external fun nativeCopyMesh(
            handle: Long, meshId: Int, vertices: FloatArray, indices: IntArray,
        ): Int
        @JvmStatic external fun nativeCopyMaterials(handle: Long, out: FloatArray): Int
        @JvmStatic external fun nativeCommand(
            handle: Long, op: Int, a: Int, b: Int, x: Float, y: Float, z: Float,
        ): Int
        @JvmStatic external fun nativeApplyCommand(
            handle: Long, command: String, outStatus: IntArray,
        ): Int
        @JvmStatic external fun nativeState(handle: Long, outStatus: IntArray): Int
        @JvmStatic external fun nativeTool(
            handle: Long, name: String, args: FloatArray, outStatus: IntArray,
        ): Int
    }
}

/**
 * [BloodXrHost] implementation backed by [BloodXrEngineBridge], ready to bind in
 * `AuraModuleSlots.bloodXrHostFactory`.
 */
class BloodXrEngineHost(
    val bridge: BloodXrEngineBridge = BloodXrEngineBridge(),
) : BloodXrHost, Closeable {

    private val mounted = MutableStateFlow<String?>(null)
    override val mountedWorldId: StateFlow<String?> = mounted

    var currentWorld: BloodXrWorld? = null
        private set

    var immersive: Boolean = true
        private set

    override fun launchWorld(worldId: String, immersive: Boolean, windowId: String) {
        val world = BloodXrWorldCatalog.byId(worldId)
        this.immersive = immersive
        this.currentWorld = world
        bridge.configure(
            refreshHz = bridge.targetHz,
            mode = BloodXrEngineBridge.MODE_AR,
            blend = BloodXrEngineBridge.BLEND_ADDITIVE,
        )
        if (world != null) {
            bridge.setMode(world.modeIndex)
        } else {
            bridge.setMode(0)
        }
        mounted.value = world?.id ?: worldId
    }

    override fun closeWorld(worldId: String, windowId: String?) {
        val active = mounted.value
        if (windowId == null || active == null || active == worldId) {
            mounted.value = null
            currentWorld = null
        }
    }

    override fun mutateScene(scene: AuraXrSceneState) {
        bridge.mutateScene(scene)
    }

    override fun recenter(includePinned: Boolean) {
        bridge.recenter()
    }

    override fun release() {
        mounted.value = null
        currentWorld = null
        bridge.close()
    }

    override fun close() = release()
}
