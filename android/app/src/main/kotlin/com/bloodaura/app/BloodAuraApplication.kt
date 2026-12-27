package com.bloodaura.app

import android.app.Application

/**
 * Blood Aura process entry point. The spatial runtime (command bus, voice
 * bridge, snapshots, Blood XR host) is created lazily on first use so the
 * Android XR session starts as fast as possible.
 */
class BloodAuraApplication : Application() {
    val runtime: BloodAuraRuntime by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BloodAuraRuntime.create(this)
    }
}
