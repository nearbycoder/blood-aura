package com.bloodaura.bloodxr.render

import android.content.Context
import com.bloodaura.bloodxr.BloodXrEngineBridge
import com.bloodaura.core.hardware.AudioRoutingState
import com.bloodaura.core.protocol.AuraXrSceneState
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.xr.BloodXrHost
import com.bloodaura.core.xr.WorldView
import com.bloodaura.core.xr.WorldViews
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.lang.ref.WeakReference

/** The worlds that come with the app: `tools/android-worlds.mjs` builds a library for each. */
object BundledWorlds {
    /** How far up to look at first, in radians: a chessboard is on a table, a planet in front of you. */
    private val lookUp = mapOf(
        "blood-aura" to -0.25f,
        "aura-pulse" to 0f,
        "aura-cinema" to -0.12f,
        "aura-zen" to -0.3f,
        "aura-solar" to -0.15f,
        "aura-beats" to 0f,
        "aura-whiteboard" to 0f,
        "aura-tabletop" to -0.6f,
        "aura-cyberdeck" to -0.1f,
        "aura-earth" to -0.05f,
        "aura-synth" to 0f,
        "aura-studio3d" to -0.12f,
    )

    val ids: Set<String> get() = lookUp.keys

    fun libraryFor(worldId: String): String = "libworld_${worldId.replace('-', '_')}.so"

    fun lookUpFor(worldId: String): Float = lookUp[worldId] ?: 0f
}

/**
 * Keeps one running world for every world window. Stepping into one on glasses puts the same world around
 * the person ([ImmersiveWorldActivity]); elsewhere the app shows it on the whole screen.
 */
class WorldHost(
    private val context: Context? = null,
    private val routing: StateFlow<AudioRoutingState> = MutableStateFlow(AudioRoutingState()),
) : BloodXrHost, WorldViews {
    private val sounds = context?.let { AndroidWorldSounds(it.applicationContext) }
    private val sessions = HashMap<String, WorldSession>()
    private val mounted = MutableStateFlow<String?>(null)
    private val around = MutableStateFlow<String?>(null)

    /** Glasses and headsets that run OpenXR, whichever kind they are. */
    private val hasHeadset = WorldNative.isLoaded &&
        context?.packageManager?.hasSystemFeature("android.software.xr.api.openxr") == true

    override val surrounding: StateFlow<String?> = around

    /** Called with a world's id when the person came out of it by the headset's own means. */
    @Volatile
    var onLeft: ((String) -> Unit)? = null
    @Volatile
    private var scene: AuraXrSceneState? = null

    override val mountedWorldId: StateFlow<String?> = mounted
    override val worldViews: WorldViews? get() = takeIf { WorldNative.isLoaded }

    override fun canShow(worldId: String): Boolean = BloodXrCatalog.included(worldId)?.id in BundledWorlds.ids

    override fun open(context: Context, worldId: String, windowId: String, touchable: Boolean): WorldView =
        WorldTextureView(context, session(worldId, windowId), touchable)

    @Synchronized
    private fun session(worldId: String, windowId: String): WorldSession {
        val id = BloodXrCatalog.included(worldId)?.id ?: worldId
        sessions[windowId]?.let { if (it.worldId == id) return it else it.release() }
        return WorldSession(id, BundledWorlds.libraryFor(id), BundledWorlds.lookUpFor(id), WorldSounds(sounds, routing)) { world ->
            if (id == STAGE) scene?.let { apply(it, world) }
        }.also { sessions[windowId] = it }
    }

    // The session itself starts with the first view, so a world nobody looks at costs nothing.
    override fun launchWorld(worldId: String, immersive: Boolean, windowId: String) {
        mounted.value = worldId
        if (!hasHeadset || !canShow(worldId)) return
        if (immersive) enterHeadset(worldId, windowId) else synchronized(this) { sessions[windowId] }?.leaveHeadset()
    }

    private fun enterHeadset(worldId: String, windowId: String) {
        if (!around.compareAndSet(null, windowId)) return
        current = WeakReference(this)
        val started = runCatching { context?.startActivity(ImmersiveWorldActivity.intent(context, worldId, windowId)) }
        // Nowhere to go: the app shows the world on its own screen instead.
        if (started.isFailure) around.value = null
    }

    internal fun sessionFor(worldId: String, windowId: String): WorldSession = session(worldId, windowId)

    /** [failed] keeps the window as it was, stepped into, so that the app takes over showing the world. */
    internal fun headsetEnded(worldId: String, windowId: String, failed: Boolean) {
        // Closing the window ends it too, and must not bring the window back.
        val open = synchronized(this) { windowId in sessions }
        if (around.compareAndSet(windowId, null) && open && !failed) onLeft?.invoke(worldId)
    }

    @Synchronized
    override fun closeWorld(worldId: String, windowId: String?) {
        if (windowId != null) sessions.remove(windowId)?.release()
        else sessions.filterValues { it.worldId == worldId }.keys.toList().forEach { sessions.remove(it)?.release() }
        if (mounted.value == worldId) mounted.value = null
    }

    @Synchronized
    override fun keepOnly(windowIds: Set<String>) {
        (sessions.keys - windowIds).forEach { sessions.remove(it)?.release() }
    }

    /** Only the main stage has colours and particles that can be changed. The others don't answer. */
    @Synchronized
    override fun mutateScene(scene: AuraXrSceneState) {
        val previous = this.scene
        this.scene = scene
        if (previous?.accentColorHex == scene.accentColorHex && previous.ambientParticles == scene.ambientParticles) return
        for (session in sessions.values) {
            if (session.worldId == STAGE) session.tell { apply(scene, it) }
        }
    }

    private fun apply(scene: AuraXrSceneState, world: Long) {
        BloodXrEngineBridge.parseHexColor(scene.accentColorHex)?.let {
            WorldNative.command(world, BloodXrEngineBridge.OP_SET_ACCENT, it, 0, 0f, 0f, 0f)
        }
        WorldNative.command(world, BloodXrEngineBridge.OP_SET_AMBIENT, if (scene.ambientParticles) 1 else 0, 0, 0f, 0f, 0f)
    }

    @Synchronized
    override fun recenter(includePinned: Boolean) {
        sessions.values.forEach { it.recenter() }
    }

    @Synchronized
    override fun release() {
        sessions.values.forEach { it.release() }
        sessions.clear()
        sounds?.release()
        mounted.value = null
    }

    internal companion object {
        private const val STAGE = "blood-aura"

        /** For the activity, which the system makes. */
        @Volatile
        var current: WeakReference<WorldHost>? = null
    }
}
