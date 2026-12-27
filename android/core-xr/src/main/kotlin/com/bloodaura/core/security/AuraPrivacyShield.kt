package com.bloodaura.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Explicit user consent mechanisms accepted for an RGB AI camera capture. */
enum class CaptureConsent {
    /** Voice-confirmed single frame capture. */
    ONE_SHOT_VOICE,

    /** User physically pressed the shutter / capture control. */
    MANUAL_CAPTURE,

    /** A previously granted, revocable capture session covers this request. */
    SESSION_GRANTED,
}

/** Reasons an RGB AI camera capture request is silently denied. */
enum class CaptureDenialReason {
    PRIVACY_SHUTTER_ENGAGED,
    LED_SELF_CHECK_FAULT,
    INVALID_CALLER,
    INVALID_PURPOSE,
    EPHEMERAL_ONLY_REQUIRED,
    CONSENT_REQUIRED,
    SESSION_NOT_GRANTED,
}

/**
 * A request to capture an RGB AI camera frame.
 *
 * The request intentionally carries no pixel buffer: raw frame bytes never enter
 * the privacy controller or its audit trail.
 */
data class VisionCaptureRequest(
    val caller: String,
    val purpose: String,
    val ephemeralOnly: Boolean = true,
    val consent: CaptureConsent? = null,
)

/** Immutable, auditable record of one camera capture attempt (zero image bytes). */
data class CameraAccessAuditEntry(
    val timestampMs: Long,
    val caller: String,
    val purpose: String,
    val allowed: Boolean,
    val denialReason: CaptureDenialReason? = null,
    /** Absolute deadline (ms since epoch) at which an ephemeral frame must be deleted; null when denied. */
    val frameAutoDeletedMs: Long? = null,
)

/** Result of a camera access request. [frameLeaseId] is non-null only when allowed. */
data class CaptureDecision(
    val allowed: Boolean,
    val denialReason: CaptureDenialReason? = null,
    val auditEntry: CameraAccessAuditEntry,
    val frameLeaseId: Long? = null,
)

/** Observable hardware-enforced camera privacy state. */
data class CameraPrivacyState(
    val privacyLedActive: Boolean = false,
    val privacyShutterEngaged: Boolean = false,
    val ledSelfCheckFault: Boolean = false,
    val sessionConsentGranted: Boolean = false,
    val activeFrameLeases: Int = 0,
    val auditLog: List<CameraAccessAuditEntry> = emptyList(),
)

/**
 * Enforces the hardware privacy LED invariant, privacy shutter, LED self-check
 * and explicit-consent gate for the XREAL Aura front RGB AI camera.
 */
class CameraPrivacyController(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val maxAuditEntries: Int = DEFAULT_MAX_AUDIT_ENTRIES,
    private val ephemeralFrameTtlMs: Long = DEFAULT_EPHEMERAL_FRAME_TTL_MS,
    private val onStateChanged: () -> Unit = {},
) {
    init {
        require(maxAuditEntries > 0) { "maxAuditEntries must be positive" }
        require(ephemeralFrameTtlMs > 0L) { "ephemeralFrameTtlMs must be positive" }
    }

    private val audit = ArrayDeque<CameraAccessAuditEntry>()
    private val activeLeases = LinkedHashMap<Long, Long>()
    private var nextLeaseId = 1L

    private var privacyLedActive = false
    private var privacyShutterEngaged = false
    private var ledSelfCheckFault = false
    private var sessionConsentGranted = false

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<CameraPrivacyState> = _state.asStateFlow()

    val auditLog: List<CameraAccessAuditEntry> get() = _state.value.auditLog

    fun setPrivacyShutterEngaged(engaged: Boolean) {
        if (privacyShutterEngaged == engaged) return
        privacyShutterEngaged = engaged
        publish()
    }

    fun setLedSelfCheckFault(fault: Boolean) {
        if (ledSelfCheckFault == fault) return
        ledSelfCheckFault = fault
        publish()
    }

    fun grantSessionConsent() {
        if (sessionConsentGranted) return
        sessionConsentGranted = true
        publish()
    }

    fun revokeSessionConsent() {
        if (!sessionConsentGranted) return
        sessionConsentGranted = false
        publish()
    }

    /**
     * Requests an RGB AI camera frame. Never throws: every refusal is a silent
     * denial that is still recorded in the audit log with no persisted frame.
     */
    fun requestCapture(request: VisionCaptureRequest): CaptureDecision {
        val timestamp = now()
        val reason = evaluate(request)
        if (reason != null) {
            val entry = CameraAccessAuditEntry(
                timestampMs = timestamp,
                caller = request.caller,
                purpose = request.purpose,
                allowed = false,
                denialReason = reason,
                frameAutoDeletedMs = null,
            )
            appendAudit(entry)
            publish()
            return CaptureDecision(
                allowed = false,
                denialReason = reason,
                auditEntry = entry,
                frameLeaseId = null,
            )
        }

        // Hardware invariant: an approved capture MUST assert the privacy LED.
        privacyLedActive = true
        val leaseId = nextLeaseId++
        val deadlineMs = timestamp + ephemeralFrameTtlMs
        activeLeases[leaseId] = deadlineMs
        val entry = CameraAccessAuditEntry(
            timestampMs = timestamp,
            caller = request.caller,
            purpose = request.purpose,
            allowed = true,
            denialReason = null,
            frameAutoDeletedMs = deadlineMs,
        )
        appendAudit(entry)
        publish()
        return CaptureDecision(
            allowed = true,
            denialReason = null,
            auditEntry = entry,
            frameLeaseId = leaseId,
        )
    }

    private fun evaluate(request: VisionCaptureRequest): CaptureDenialReason? {
        if (privacyShutterEngaged) return CaptureDenialReason.PRIVACY_SHUTTER_ENGAGED
        if (ledSelfCheckFault) return CaptureDenialReason.LED_SELF_CHECK_FAULT
        if (request.caller.isBlank()) return CaptureDenialReason.INVALID_CALLER
        if (request.purpose.isBlank()) return CaptureDenialReason.INVALID_PURPOSE
        if (!request.ephemeralOnly) return CaptureDenialReason.EPHEMERAL_ONLY_REQUIRED
        val consent = request.consent ?: return CaptureDenialReason.CONSENT_REQUIRED
        if (consent == CaptureConsent.SESSION_GRANTED && !sessionConsentGranted) {
            return CaptureDenialReason.SESSION_NOT_GRANTED
        }
        return null
    }

    /** Releases the in-memory frame lease after the ephemeral frame is consumed. */
    fun releaseFrameLease(leaseId: Long): Boolean {
        val removed = activeLeases.remove(leaseId) != null
        if (!removed) return false
        if (activeLeases.isEmpty()) privacyLedActive = false
        publish()
        return true
    }

    /** Drops expired ephemeral frame leases; returns the number of leases purged. */
    fun purgeExpiredFrameLeases(nowMs: Long = now()): Int {
        val expired = activeLeases.filterValues { deadline -> deadline <= nowMs }.keys.toList()
        if (expired.isEmpty()) return 0
        expired.forEach { activeLeases.remove(it) }
        if (activeLeases.isEmpty()) privacyLedActive = false
        publish()
        return expired.size
    }

    private fun appendAudit(entry: CameraAccessAuditEntry) {
        audit.addLast(entry)
        while (audit.size > maxAuditEntries) {
            audit.removeFirst()
        }
    }

    private fun snapshot(): CameraPrivacyState = CameraPrivacyState(
        privacyLedActive = privacyLedActive,
        privacyShutterEngaged = privacyShutterEngaged,
        ledSelfCheckFault = ledSelfCheckFault,
        sessionConsentGranted = sessionConsentGranted,
        activeFrameLeases = activeLeases.size,
        auditLog = audit.toList(),
    )

    private fun publish() {
        _state.value = snapshot()
        onStateChanged()
    }

    companion object {
        const val DEFAULT_MAX_AUDIT_ENTRIES: Int = 512
        const val DEFAULT_EPHEMERAL_FRAME_TTL_MS: Long = 5_000L
    }
}

/** Spatial context used to decide bystander privacy protections. */
enum class PrivacyEnvironment {
    HOME,
    PUBLIC_TRANSIT,
    OFFICE_SHARED;

    val isPublicSpace: Boolean get() = this != HOME
}

/** Observable bystander/public-space privacy shield state. */
data class PublicPrivacyState(
    val environment: PrivacyEnvironment = PrivacyEnvironment.HOME,
    val screenMirroringAllowed: Boolean = true,
    val boseVolumePercent: Int = PublicPrivacyShield.DEFAULT_VOLUME_PERCENT,
    val notificationPreviewsAllowed: Boolean = true,
    val bluetoothEarbudsConnected: Boolean = false,
    val earbudsPromptVisible: Boolean = false,
    val panicBlackoutActive: Boolean = false,
    val sensitivePanelsVisible: Boolean = true,
)

/**
 * Protects bystanders in public transit and shared offices: blocks screen
 * casting, caps open-ear Bose volume, hides notification previews and offers
 * one-tap panic blackout of every sensitive panel.
 */
class PublicPrivacyShield(
    private val onStateChanged: () -> Unit = {},
) {
    private val _state = MutableStateFlow(PublicPrivacyState())
    val state: StateFlow<PublicPrivacyState> = _state.asStateFlow()

    fun setEnvironment(environment: PrivacyEnvironment) {
        val current = _state.value
        if (current.environment == environment) return
        val isPublic = environment.isPublicSpace
        val needsCap = isPublic && !current.bluetoothEarbudsConnected && current.boseVolumePercent > ANTI_LEAKAGE_VOLUME_CAP
        val volume = if (isPublic && !current.bluetoothEarbudsConnected) {
            current.boseVolumePercent.coerceAtMost(ANTI_LEAKAGE_VOLUME_CAP)
        } else {
            current.boseVolumePercent
        }
        _state.value = current.copy(
            environment = environment,
            screenMirroringAllowed = !isPublic,
            notificationPreviewsAllowed = !isPublic,
            boseVolumePercent = volume,
            earbudsPromptVisible = needsCap,
            panicBlackoutActive = false,
            sensitivePanelsVisible = true,
        )
        onStateChanged()
    }

    /** Sets the Bose open-ear volume, clamping to the anti-leakage cap in public spaces. */
    fun setBoseVolumePercent(requestedPercent: Int): Int {
        val clamped = requestedPercent.coerceIn(0, 100)
        val current = _state.value
        val openEarPublic = current.environment.isPublicSpace && !current.bluetoothEarbudsConnected
        val applied = if (openEarPublic) clamped.coerceAtMost(ANTI_LEAKAGE_VOLUME_CAP) else clamped
        val promptNeeded = openEarPublic && clamped > ANTI_LEAKAGE_VOLUME_CAP
        val next = current.copy(
            boseVolumePercent = applied,
            earbudsPromptVisible = if (openEarPublic) promptNeeded else false,
        )
        if (next != current) {
            _state.value = next
            onStateChanged()
        }
        return applied
    }

    fun setBluetoothEarbudsConnected(connected: Boolean): Int {
        val current = _state.value
        if (current.bluetoothEarbudsConnected == connected) {
            return current.boseVolumePercent
        }
        val needsCap = current.environment.isPublicSpace && !connected &&
            current.boseVolumePercent > ANTI_LEAKAGE_VOLUME_CAP
        val applied = if (current.environment.isPublicSpace && !connected) {
            current.boseVolumePercent.coerceAtMost(ANTI_LEAKAGE_VOLUME_CAP)
        } else {
            current.boseVolumePercent
        }
        _state.value = current.copy(
            bluetoothEarbudsConnected = connected,
            boseVolumePercent = applied,
            earbudsPromptVisible = needsCap,
        )
        onStateChanged()
        return applied
    }

    /** Returns true when screen mirroring is actually allowed in the current environment. */
    fun requestScreenMirroring(enabled: Boolean): Boolean {
        val current = _state.value
        val allowed = if (current.environment.isPublicSpace) false else enabled
        if (current.screenMirroringAllowed != allowed) {
            _state.value = current.copy(screenMirroringAllowed = allowed)
            onStateChanged()
        }
        return allowed
    }

    /** Returns true when notification previews are actually allowed in the current environment. */
    fun requestNotificationPreviews(enabled: Boolean): Boolean {
        val current = _state.value
        val allowed = if (current.environment.isPublicSpace) false else enabled
        if (current.notificationPreviewsAllowed != allowed) {
            _state.value = current.copy(notificationPreviewsAllowed = allowed)
            onStateChanged()
        }
        return allowed
    }

    /** Hides all sensitive panels and disables outward-facing channels immediately. */
    fun triggerPanicBlackout() {
        val current = _state.value
        if (current.panicBlackoutActive && !current.sensitivePanelsVisible &&
            !current.screenMirroringAllowed && !current.notificationPreviewsAllowed
        ) {
            return
        }
        _state.value = current.copy(
            panicBlackoutActive = true,
            sensitivePanelsVisible = false,
            screenMirroringAllowed = false,
            notificationPreviewsAllowed = false,
        )
        onStateChanged()
    }

    fun clearPanicBlackout() {
        val current = _state.value
        if (!current.panicBlackoutActive) return
        val isPublic = current.environment.isPublicSpace
        _state.value = current.copy(
            panicBlackoutActive = false,
            sensitivePanelsVisible = true,
            screenMirroringAllowed = !isPublic,
            notificationPreviewsAllowed = !isPublic,
        )
        onStateChanged()
    }

    companion object {
        const val ANTI_LEAKAGE_VOLUME_CAP: Int = 55
        const val DEFAULT_VOLUME_PERCENT: Int = 60
    }
}

enum class PrivacyIndicatorColor {
    NONE,
    /** Camera (or mic + camera) in use: Android-style green privacy indicator. */
    GREEN,
    /** Microphone only in use: Android-style amber privacy indicator. */
    AMBER,
}

/** Unified mic + camera indicator banner mirrored in Aura's upper peripheral HUD. */
data class PrivacyIndicatorState(
    val microphoneInUse: Boolean = false,
    val microphoneHardwareMuted: Boolean = false,
    val cameraInUse: Boolean = false,
    val cameraPrivacyLedActive: Boolean = false,
    val cameraLedFault: Boolean = false,
    val privacyShutterEngaged: Boolean = false,
    val bannerVisible: Boolean = false,
    val indicatorColor: PrivacyIndicatorColor = PrivacyIndicatorColor.NONE,
    val hudBannerText: String? = null,
)

/** Aggregated privacy shield snapshot exposed to the rest of Aura. */
data class PrivacyShieldState(
    val camera: CameraPrivacyState = CameraPrivacyState(),
    val publicSpace: PublicPrivacyState = PublicPrivacyState(),
    val indicator: PrivacyIndicatorState = PrivacyIndicatorState(),
    val auditLog: List<CameraAccessAuditEntry> = emptyList(),
)

/**
 * Facade uniting camera privacy enforcement, bystander public-space shielding,
 * hardware mic mute and the peripheral HUD privacy indicator banner.
 */
class AuraPrivacyShield(
    now: () -> Long = { System.currentTimeMillis() },
    maxAuditEntries: Int = CameraPrivacyController.DEFAULT_MAX_AUDIT_ENTRIES,
    ephemeralFrameTtlMs: Long = CameraPrivacyController.DEFAULT_EPHEMERAL_FRAME_TTL_MS,
) {
    private var initialized = false
    private var microphoneRequested = false
    private var microphoneHardwareMuted = false

    val camera: CameraPrivacyController
    val publicSpace: PublicPrivacyShield

    private val _state: MutableStateFlow<PrivacyShieldState>

    init {
        camera = CameraPrivacyController(
            now = now,
            maxAuditEntries = maxAuditEntries,
            ephemeralFrameTtlMs = ephemeralFrameTtlMs,
            onStateChanged = { refresh() },
        )
        publicSpace = PublicPrivacyShield(onStateChanged = { refresh() })
        _state = MutableStateFlow(buildState())
        initialized = true
    }

    val state: StateFlow<PrivacyShieldState> = _state.asStateFlow()
    val auditLog: List<CameraAccessAuditEntry> get() = _state.value.auditLog

    // ----- Camera privacy -----

    fun requestCameraCapture(request: VisionCaptureRequest): CaptureDecision =
        camera.requestCapture(request)

    fun releaseCameraFrameLease(leaseId: Long): Boolean = camera.releaseFrameLease(leaseId)

    fun purgeExpiredCameraFrames(nowMs: Long): Int = camera.purgeExpiredFrameLeases(nowMs)

    fun setCameraPrivacyShutterEngaged(engaged: Boolean) {
        camera.setPrivacyShutterEngaged(engaged)
    }

    fun setCameraLedSelfCheckFault(fault: Boolean) {
        camera.setLedSelfCheckFault(fault)
    }

    fun grantCameraSessionConsent() {
        camera.grantSessionConsent()
    }

    fun revokeCameraSessionConsent() {
        camera.revokeSessionConsent()
    }

    // ----- Microphone hardware mute -----

    /** Returns true when the microphone activity state was applied. */
    fun setMicrophoneActive(active: Boolean): Boolean {
        if (active && microphoneHardwareMuted) {
            if (microphoneRequested) {
                microphoneRequested = false
                refresh()
            }
            return false
        }
        if (microphoneRequested != active) {
            microphoneRequested = active
            refresh()
        }
        return true
    }

    fun setMicrophoneHardwareMuted(muted: Boolean) {
        if (microphoneHardwareMuted == muted) return
        microphoneHardwareMuted = muted
        if (muted) microphoneRequested = false
        refresh()
    }

    // ----- Public-space bystander shield -----

    fun setEnvironment(environment: PrivacyEnvironment) {
        publicSpace.setEnvironment(environment)
    }

    fun setBoseVolumePercent(requestedPercent: Int): Int =
        publicSpace.setBoseVolumePercent(requestedPercent)

    fun setBluetoothEarbudsConnected(connected: Boolean): Int =
        publicSpace.setBluetoothEarbudsConnected(connected)

    fun requestScreenMirroring(enabled: Boolean): Boolean =
        publicSpace.requestScreenMirroring(enabled)

    fun requestNotificationPreviews(enabled: Boolean): Boolean =
        publicSpace.requestNotificationPreviews(enabled)

    fun triggerPanicBlackout() {
        publicSpace.triggerPanicBlackout()
    }

    fun clearPanicBlackout() {
        publicSpace.clearPanicBlackout()
    }

    private fun refresh() {
        if (!initialized) return
        _state.value = buildState()
    }

    private fun buildState(): PrivacyShieldState {
        val cameraState = camera.state.value
        val publicState = publicSpace.state.value
        val microphoneInUse = microphoneRequested && !microphoneHardwareMuted
        val cameraInUse = cameraState.activeFrameLeases > 0
        val color = when {
            cameraInUse -> PrivacyIndicatorColor.GREEN
            microphoneInUse -> PrivacyIndicatorColor.AMBER
            else -> PrivacyIndicatorColor.NONE
        }
        val bannerText = when {
            cameraInUse && microphoneInUse -> "Camera + microphone in use"
            cameraInUse -> "Camera in use"
            microphoneInUse -> "Microphone in use"
            else -> null
        }
        val indicator = PrivacyIndicatorState(
            microphoneInUse = microphoneInUse,
            microphoneHardwareMuted = microphoneHardwareMuted,
            cameraInUse = cameraInUse,
            cameraPrivacyLedActive = cameraState.privacyLedActive,
            cameraLedFault = cameraState.ledSelfCheckFault,
            privacyShutterEngaged = cameraState.privacyShutterEngaged,
            bannerVisible = bannerText != null,
            indicatorColor = color,
            hudBannerText = bannerText,
        )
        return PrivacyShieldState(
            camera = cameraState,
            publicSpace = publicState,
            indicator = indicator,
            auditLog = cameraState.auditLog,
        )
    }
}
