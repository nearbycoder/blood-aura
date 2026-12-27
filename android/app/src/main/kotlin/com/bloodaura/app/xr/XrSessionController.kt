package com.bloodaura.app.xr

import android.content.Context
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import androidx.xr.arcore.Hand
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.scenecore.scene
import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Owns the Jetpack XR runtime [Session] used by Blood Aura:
 *  - creates the session off the main thread
 *  - enables [HandTrackingMode.BOTH] for the corner SLAM/hand cameras
 *  - touches the SceneCore scene graph (`session.scene`)
 *  - streams ARCore for Jetpack XR's 26-joint hand state into the pure
 *    [com.bloodaura.core.hardware.AuraHandGestureEngine] via [HandFrame]
 *
 * Coordinate conversion: OpenXR/ARCore uses −Z forward; Blood Aura's canonical
 * spatial pose frame uses +Z forward, so joint z is negated.
 */
class XrSessionController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    @Volatile
    var session: Session? = null
        private set

    @Volatile
    var lastError: String? = null
        private set

    private var handTrackingJob: Job? = null
    private var started = false

    fun start(
        lifecycleOwner: LifecycleOwner?,
        onFrame: (HandFrame) -> Unit,
    ) {
        if (started) return
        started = true
        scope.launch {
            val result = runCatching {
                Session.create(
                    context = context,
                    lifecycleOwner = lifecycleOwner ?: (context as LifecycleOwner),
                )
            }.getOrNull()
            when (result) {
                is SessionCreateSuccess -> {
                    val created = result.session
                    session = created
                    configureHandTracking(created)
                    // Ensure the SceneCore scene graph (ActivitySpace) is attached.
                    runCatching { created.scene }
                        .onFailure { Log.w(TAG, "SceneCore scene unavailable", it) }
                    startHandTracking(created, onFrame)
                }
                null -> {
                    val msg = "Jetpack XR session creation failed"
                    lastError = msg
                    Log.w(TAG, msg)
                }
                else -> {
                    lastError = result.toString()
                    Log.w(TAG, "Jetpack XR session unavailable: $lastError")
                }
            }
        }
    }

    fun stop() {
        started = false
        handTrackingJob?.cancel()
        handTrackingJob = null
        session = null
    }

    private fun configureHandTracking(session: Session) {
        runCatching {
            val config = Config.Builder(session.config)
                .setHandTracking(HandTrackingMode.BOTH)
                .build()
            session.configure(config)
        }.onFailure { Log.w(TAG, "Hand tracking configuration failed", it) }
    }

    private fun startHandTracking(session: Session, onFrame: (HandFrame) -> Unit) {
        handTrackingJob?.cancel()
        handTrackingJob = scope.launch {
            runCatching {
                val left = runCatching { Hand.left(session).state }.getOrNull()
                val right = runCatching { Hand.right(session).state }.getOrNull()
                if (left == null && right == null) return@launch
                val leftFlow: Flow<Hand.State?> = left ?: MutableStateFlow<Hand.State?>(null)
                val rightFlow: Flow<Hand.State?> = right ?: MutableStateFlow<Hand.State?>(null)
                combine(leftFlow, rightFlow) { leftState, rightState ->
                    val snapshots = buildList {
                        leftState?.toSnapshot(HandSide.LEFT)?.let { add(it) }
                        rightState?.toSnapshot(HandSide.RIGHT)?.let { add(it) }
                    }
                    HandFrame(
                        timestampMillis = System.currentTimeMillis(),
                        hands = snapshots,
                    )
                }.collect { frame ->
                    onFrame(frame)
                }
            }.onFailure { Log.w(TAG, "Hand tracking stream ended", it) }
        }
    }

    private fun Hand.State.toSnapshot(side: HandSide): HandSnapshot? {
        if (trackingState != TrackingState.TRACKING) return null
        val joints = HashMap<HandJointType, Vec3>()
        for ((joint, pose) in handJoints) {
            val jointName = joint.toString().substringAfterLast('.').uppercase()
            val type = HandJointType.fromOpenXrName(jointName) ?: continue
            val translation = pose.translation
            joints[type] = Vec3(translation.x, translation.y, -translation.z)
        }
        if (joints.isEmpty()) return null
        return HandSnapshot(side = side, joints = joints, tracked = true)
    }

    companion object {
        private const val TAG = "AuraXrSession"
    }
}
