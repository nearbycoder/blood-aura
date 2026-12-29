package com.bloodaura.bloodxr.render

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What a headset needs to give the app the whole room: an activity that draws nothing itself and lends
 * itself to the world. Coming out finishes it, and the workspace is there again behind it.
 */
class ImmersiveWorldActivity : Activity() {
    private var session: WorldSession? = null
    /** True while this activity still owns a headset it has to stop. */
    private val ownsHeadset = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val worldId = intent.getStringExtra(WORLD)
        val windowId = intent.getStringExtra(WINDOW)
        val host = WorldHost.current?.get()
        // The app was gone in between, and its world with it.
        if (worldId == null || windowId == null || host == null || host.surrounding.value != windowId) return finish()
        val opened = host.sessionFor(worldId, windowId)
        session = opened
        ownsHeadset.set(true)
        opened.enterHeadset(this) { problem ->
            ownsHeadset.set(false)
            try {
                host.headsetEnded(worldId, windowId, failed = problem != null)
            } catch (error: Exception) {
                Log.w(TAG, "Could not hand world $worldId back to the workspace", error)
            } finally {
                runOnUiThread(::finish)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // A stopped activity has already ended its headset. If it is brought back before the
        // finishing callback arrives, it must not resume over the workspace.
        if (!ownsHeadset.get() && session != null) finish()
    }

    /** Going back asks the headset first, which then ends it in its own time. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (ownsHeadset.get()) session?.leaveHeadset() else finish()
    }

    override fun onStop() {
        super.onStop()
        stopHeadset()
    }

    override fun onDestroy() {
        stopHeadset()
        session = null
        super.onDestroy()
    }

    /**
     * Stops the headset once. An activity that has already been told its headset ended must not stop
     * the same world again: the workspace may already have started a new activity for it.
     */
    private fun stopHeadset() {
        if (ownsHeadset.compareAndSet(true, false)) session?.endHeadset()
    }

    companion object {
        private const val TAG = "ImmersiveWorld"
        private const val WORLD = "world"
        private const val WINDOW = "window"

        internal fun intent(context: Context, worldId: String, windowId: String): Intent =
            Intent(context, ImmersiveWorldActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(WORLD, worldId)
                .putExtra(WINDOW, windowId)
    }
}
