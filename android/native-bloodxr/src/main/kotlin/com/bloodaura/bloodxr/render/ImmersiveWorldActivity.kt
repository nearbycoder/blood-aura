package com.bloodaura.bloodxr.render

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * What a headset needs to give the app the whole room: an activity that draws nothing itself and lends
 * itself to the world. Coming out finishes it, and the workspace is there again behind it.
 */
class ImmersiveWorldActivity : Activity() {
    private var session: WorldSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val worldId = intent.getStringExtra(WORLD)
        val windowId = intent.getStringExtra(WINDOW)
        val host = WorldHost.current?.get()
        // The app was gone in between, and its world with it.
        if (worldId == null || windowId == null || host == null || host.surrounding.value != windowId) return finish()
        session = host.sessionFor(worldId, windowId).also {
            it.enterHeadset(this) { problem ->
                host.headsetEnded(worldId, windowId, failed = problem != null)
                runOnUiThread(::finish)
            }
        }
    }

    /** Going back asks the headset first, which then ends it in its own time. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        session?.leaveHeadset() ?: finish()
    }

    override fun onStop() {
        super.onStop()
        session?.endHeadset()
    }

    companion object {
        private const val WORLD = "world"
        private const val WINDOW = "window"

        internal fun intent(context: Context, worldId: String, windowId: String): Intent =
            Intent(context, ImmersiveWorldActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(WORLD, worldId)
                .putExtra(WINDOW, windowId)
    }
}
