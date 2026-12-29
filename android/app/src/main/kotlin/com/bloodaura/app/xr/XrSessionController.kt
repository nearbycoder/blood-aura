package com.bloodaura.app.xr

import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType as XrJoint
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.SessionCreateResult
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.manifest.FEATURE_XR_API_OPENXR
import androidx.xr.runtime.manifest.FEATURE_XR_API_SPATIAL
import androidx.xr.runtime.manifest.HAND_TRACKING
import androidx.xr.scenecore.scene
import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import java.util.EnumMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private fun ComponentActivity.supportsXr(): Boolean =
    packageManager.hasSystemFeature(FEATURE_XR_API_SPATIAL) ||
        packageManager.hasSystemFeature(FEATURE_XR_API_OPENXR)

private fun ComponentActivity.granted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

internal fun ComponentActivity.missingAuraPermissions(): List<String> = buildList {
    if (supportsXr() && !granted(HAND_TRACKING)) add(HAND_TRACKING)
}

// PALM and WRIST have different positions in the two enums. Match once, outside the frame loop.
private val jointTypes = XrJoint.entries.map { HandJointType.fromOpenXrName(it.name) }
internal fun XrJoint.toAuraJoint(): HandJointType? = jointTypes[ordinal]

// The Session and its Hand streams are cached per activity. On resume a StateFlow replays its
// last pre-pause state, so emit the initial value as "not tracked" instead of a stale pose.
internal fun <T, R> Flow<T>?.freshSnapshots(transform: (T) -> R?): Flow<R?> {
    val upstream = this ?: return flowOf(null)
    return flow {
        var initial = true
        upstream.collect { item ->
            val value: R? = if (initial) {
                initial = false
                null
            } else {
                transform(item)
            }
            emit(value)
        }
    }
}

private fun Flow<Hand.State>?.snapshots(side: HandSide): Flow<HandSnapshot?> =
    freshSnapshots { it.toSnapshot(side) }

internal suspend fun collectHandFrames(
    left: Flow<HandSnapshot?>,
    right: Flow<HandSnapshot?>,
    onFrame: (HandFrame) -> Unit,
) {
    var handsVisible = false
    try {
        combine(left, right) { l, r ->
            HandFrame(System.currentTimeMillis(), listOfNotNull(l, r))
        }.collect { frame ->
            handsVisible = frame.hands.isNotEmpty()
            onFrame(frame)
        }
    } finally {
        // On pause or a failed stream there may be no next frame to close a
        // palm menu or release a pinch. End the gesture now, before resuming.
        if (handsVisible) onFrame(HandFrame(System.currentTimeMillis(), emptyList()))
    }
}

private fun Hand.State.toSnapshot(side: HandSide): HandSnapshot? {
    if (trackingState != TrackingState.TRACKING) return null
    val joints = EnumMap<HandJointType, Vec3>(HandJointType::class.java)
    for ((joint, pose) in handJoints) {
        val type = joint.toAuraJoint() ?: continue
        val translation = pose.translation
        joints[type] = Vec3(translation.x, translation.y, -translation.z)
    }
    if (joints.isEmpty()) return null
    return HandSnapshot(side = side, joints = joints, tracked = true)
}

/**
 * Owns the Jetpack XR runtime [Session] used by Blood Aura:
 *  - creates the session for the activity, which is the same one Compose for XR
 *    uses; any other context would get a second session with no scene
 *  - enables [HandTrackingMode.BOTH] for the corner SLAM/hand cameras
 *  - touches the SceneCore scene graph (`session.scene`)
 *  - streams ARCore for Jetpack XR's 26-joint hand state into the pure
 *    [com.bloodaura.core.hardware.AuraHandGestureEngine] via [HandFrame]
 *
 * Coordinate conversion: OpenXR/ARCore uses −Z forward; Blood Aura's canonical
 * spatial pose frame uses +Z forward, so joint z is negated.
 */
class XrSessionController(
    private val activity: ComponentActivity,
    private val scope: CoroutineScope,
    private val createSession: suspend (ComponentActivity) -> SessionCreateResult = { Session.create(context = it) },
) {
    @Volatile
    var session: Session? = null
        private set

    @Volatile
    var lastError: String? = null
        private set

    private var tracking: Job? = null

    fun start(onFrame: (HandFrame) -> Unit) {
        if (tracking?.isActive == true || !activity.supportsXr() || !activity.granted(HAND_TRACKING)) return
        lastError = null
        // Creation and both streams share one lifetime, including a stop during a suspended create().
        tracking = scope.launch {
            try {
                val result = createSession(activity)
                ensureActive()
                if (result !is SessionCreateSuccess) {
                    unavailable("Jetpack XR session unavailable: $result")
                    return@launch
                }
                val created = result.session
                session = created
                if (created.config.handTracking != HandTrackingMode.BOTH) {
                    val config = Config.Builder(created.config).setHandTracking(HandTrackingMode.BOTH).build()
                    val configured = created.configure(config)
                    if (configured !is SessionConfigureSuccess) {
                        unavailable("Hand tracking unavailable: $configured")
                        return@launch
                    }
                }
                runCatching { created.scene }.onFailure { Log.w(TAG, "SceneCore scene unavailable", it) }
                val left = runCatching { Hand.left(created).state }.getOrNull()
                val right = runCatching { Hand.right(created).state }.getOrNull()
                if (left == null && right == null) {
                    unavailable("The XR session has no hand streams")
                    return@launch
                }
                // Convert only the hand that changed. The other snapshot is immutable and can be reused.
                collectHandFrames(left.snapshots(HandSide.LEFT), right.snapshots(HandSide.RIGHT), onFrame)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                unavailable("XR hand tracking failed", error)
            } catch (error: LinkageError) {
                unavailable("XR runtime unavailable", error)
            }
        }
    }

    fun stop() {
        tracking?.cancel()
        tracking = null
        // Jetpack XR ties the shared Session to the activity's lifecycle.
        session = null
    }

    private fun unavailable(message: String, error: Throwable? = null) {
        lastError = message
        Log.w(TAG, message, error)
    }

    companion object {
        private const val TAG = "AuraXrSession"
    }
}
