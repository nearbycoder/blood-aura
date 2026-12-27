package com.bloodaura.workspace.notifications

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.FlickDirection
import com.bloodaura.core.hardware.GestureEvent
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialPose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Priority tier for an incoming spatial notification. */
@Serializable
enum class NotificationPriority(
    val wire: String,
    val label: String,
    val rank: Int,
    val defaultToastDurationMs: Long,
    val spokenByDefault: Boolean,
) {
    @SerialName("ambient")
    AMBIENT("ambient", "Ambient", 0, 2_400L, spokenByDefault = false),

    @SerialName("normal")
    NORMAL("normal", "Normal", 1, 3_600L, spokenByDefault = true),

    @SerialName("urgent")
    URGENT("urgent", "Urgent", 2, 5_200L, spokenByDefault = true),

    @SerialName("critical")
    CRITICAL("critical", "Critical", 3, 7_200L, spokenByDefault = true),
    ;

    val isUrgentOrHigher: Boolean get() = ordinal >= URGENT.ordinal

    companion object {
        fun fromWire(raw: String?): NotificationPriority? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * One notification delivered to the spatial notification center.
 *
 * The field order matches the Android notification intent bridge so existing
 * callers can construct positions without named arguments. [contactId] is an
 * optional conversation / sender key used by the DND VIP contact allowlist.
 */
@Serializable
data class SpatialNotification(
    val id: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val body: String = "",
    val priority: NotificationPriority = NotificationPriority.NORMAL,
    val timestampMs: Long = 0L,
    val spokenSummary: String? = null,
    val actionDeepLink: String? = null,
    val dismissed: Boolean = false,
    val snoozedUntilMs: Long? = null,
    val contactId: String? = null,
) {
    val isActive: Boolean get() = !dismissed

    fun isSnoozedAt(nowMillis: Long): Boolean = snoozedUntilMs?.let { it > nowMillis } == true
}

/** Delivery chosen by [DndShieldPolicy] for a notification in a given mode. */
@Serializable
enum class DndDelivery(val wire: String) {
    @SerialName("surface")
    SURFACE("surface"),

    @SerialName("vip_bypass")
    VIP_BYPASS("vip_bypass"),

    @SerialName("queue_silent")
    QUEUE_SILENT("queue_silent"),

    @SerialName("peripheral_edge_glow")
    PERIPHERAL_EDGE_GLOW("peripheral_edge_glow"),

    @SerialName("batch_until_break")
    BATCH_UNTIL_BREAK("batch_until_break"),
    ;
}

/** Deterministic DND decision for one notification. */
@Serializable
data class DndDecision(
    val delivery: DndDelivery,
    val showToast: Boolean,
    val speakWhisper: Boolean,
    val edgeGlow: Boolean,
    val queueSilently: Boolean,
    val batchUntilBreak: Boolean,
    val vipBypass: Boolean = false,
) {
    val action: DndDelivery get() = delivery

    val isSurfaced: Boolean get() = showToast || edgeGlow

    val isSilenced: Boolean get() = queueSilently || batchUntilBreak || edgeGlow
}

/**
 * Mode-aware Do-Not-Disturb shield for the spatial workspace.
 *
 *  - [AuraMode.IMAX_CINEMA] / [AuraMode.HYPER_GAMING]: `AMBIENT`, `NORMAL` and
 *    `URGENT` notifications are queued silently; `CRITICAL` alerts surface only
 *    as a peripheral edge glow so the film / game stays unobstructed.
 *  - [AuraMode.FOCUS_POD]: notifications are batched until the focus break.
 *  - [vipPackages] / [vipContacts]: VIP apps and contacts bypass DND in every
 *    shielded mode and are surfaced as a regular toast + whisper.
 *
 * In [AuraMode.COMMAND_CENTER] and [AuraMode.SPATIAL_PARTY] everything
 * surfaces normally.
 */
@Serializable
data class DndShieldPolicy(
    val enabled: Boolean = true,
    val vipPackages: Set<String> = emptySet(),
    val vipContacts: Set<String> = emptySet(),
    val cinemaGamingEdgeGlowEnabled: Boolean = true,
) {
    val vipApps: Set<String> get() = vipPackages
    val allowlistedPackages: Set<String> get() = vipPackages
    val allowlistedContacts: Set<String> get() = vipContacts
    val isDndShieldAvailable: Boolean get() = enabled

    private val normalizedPackages: Set<String>
        get() = vipPackages.map(::normalizeToken).filter { it.isNotEmpty() }.toSet()

    private val normalizedContacts: Set<String>
        get() = vipContacts.map(::normalizeToken).filter { it.isNotEmpty() }.toSet()

    fun normalized(): DndShieldPolicy = copy(
        vipPackages = normalizedPackages,
        vipContacts = normalizedContacts,
    )

    fun withVipPackage(packageName: String): DndShieldPolicy {
        val token = normalizeToken(packageName)
        if (token.isEmpty()) return this
        return copy(vipPackages = normalizedPackages + token)
    }

    fun withoutVipPackage(packageName: String): DndShieldPolicy {
        val token = normalizeToken(packageName)
        return copy(vipPackages = normalizedPackages - token)
    }

    fun withVipContact(contact: String): DndShieldPolicy {
        val token = normalizeToken(contact)
        if (token.isEmpty()) return this
        return copy(vipContacts = normalizedContacts + token)
    }

    fun withoutVipContact(contact: String): DndShieldPolicy {
        val token = normalizeToken(contact)
        return copy(vipContacts = normalizedContacts - token)
    }

    /** True when [mode] uses any form of DND shielding while enabled. */
    fun isShieldedMode(mode: AuraMode): Boolean = enabled && mode in SHIELD_MODES

    fun usesCinemaGamingShield(mode: AuraMode): Boolean =
        enabled && (mode == AuraMode.IMAX_CINEMA || mode == AuraMode.HYPER_GAMING)

    fun batchesInFocusPod(mode: AuraMode): Boolean = enabled && mode == AuraMode.FOCUS_POD

    fun isVipPackage(notification: SpatialNotification): Boolean {
        val allowed = normalizedPackages
        if (allowed.isEmpty()) return false
        val pkg = normalizeToken(notification.packageName)
        val app = normalizeToken(notification.appName)
        return (pkg.isNotEmpty() && pkg in allowed) || (app.isNotEmpty() && app in allowed)
    }

    fun isVipContact(notification: SpatialNotification): Boolean {
        val allowed = normalizedContacts
        if (allowed.isEmpty()) return false
        val candidates = LinkedHashSet<String>()
        notification.contactId?.let { candidates += normalizeToken(it) }
        candidates += normalizeToken(notification.appName)

        val title = normalizeToken(notification.title)
        if (title.isNotEmpty()) {
            candidates += title
            // "Mom: Dinner?" / "Message from Mom" / "Mom - call me"
            val head = title.substringBefore(':').substringBefore('—').substringBefore('–').trim()
            if (head.isNotEmpty()) candidates += head
            val withoutPrefix = title.removePrefix("message from ").removePrefix("from ").trim()
            if (withoutPrefix.isNotEmpty()) candidates += withoutPrefix
            title.split(Regex("[^a-z0-9@._+-]+"))
                .filter { it.isNotEmpty() }
                .forEach { candidates += it }
        }
        return candidates.any { it.isNotEmpty() && it in allowed }
    }

    fun isVip(notification: SpatialNotification): Boolean =
        isVipPackage(notification) || isVipContact(notification)

    /**
     * Resolves how [notification] should be delivered in [mode]. [nowMillis]
     * is reserved for time-windowed VIP rules and keeps the API deterministic.
     */
    fun decide(
        notification: SpatialNotification,
        mode: AuraMode,
        nowMillis: Long = 0L,
    ): DndDecision {
        if (!enabled) {
            return DndDecision(
                delivery = DndDelivery.SURFACE,
                showToast = true,
                speakWhisper = notification.priority.spokenByDefault,
                edgeGlow = false,
                queueSilently = false,
                batchUntilBreak = false,
            )
        }

        if (!isShieldedMode(mode)) {
            return DndDecision(
                delivery = DndDelivery.SURFACE,
                showToast = true,
                speakWhisper = notification.priority.spokenByDefault,
                edgeGlow = false,
                queueSilently = false,
                batchUntilBreak = false,
            )
        }

        if (isVip(notification)) {
            return DndDecision(
                delivery = DndDelivery.VIP_BYPASS,
                showToast = true,
                speakWhisper = notification.priority.spokenByDefault,
                edgeGlow = false,
                queueSilently = false,
                batchUntilBreak = false,
                vipBypass = true,
            )
        }

        return when (mode) {
            AuraMode.IMAX_CINEMA, AuraMode.HYPER_GAMING -> when (notification.priority) {
                NotificationPriority.CRITICAL -> if (cinemaGamingEdgeGlowEnabled) {
                    DndDecision(
                        delivery = DndDelivery.PERIPHERAL_EDGE_GLOW,
                        showToast = false,
                        speakWhisper = false,
                        edgeGlow = true,
                        queueSilently = false,
                        batchUntilBreak = false,
                    )
                } else {
                    DndDecision(
                        delivery = DndDelivery.QUEUE_SILENT,
                        showToast = false,
                        speakWhisper = false,
                        edgeGlow = false,
                        queueSilently = true,
                        batchUntilBreak = false,
                    )
                }

                NotificationPriority.AMBIENT,
                NotificationPriority.NORMAL,
                NotificationPriority.URGENT,
                -> DndDecision(
                    delivery = DndDelivery.QUEUE_SILENT,
                    showToast = false,
                    speakWhisper = false,
                    edgeGlow = false,
                    queueSilently = true,
                    batchUntilBreak = false,
                )
            }

            AuraMode.FOCUS_POD -> DndDecision(
                delivery = DndDelivery.BATCH_UNTIL_BREAK,
                showToast = false,
                speakWhisper = false,
                edgeGlow = false,
                queueSilently = false,
                batchUntilBreak = true,
            )

            AuraMode.COMMAND_CENTER, AuraMode.SPATIAL_PARTY -> DndDecision(
                delivery = DndDelivery.SURFACE,
                showToast = true,
                speakWhisper = notification.priority.spokenByDefault,
                edgeGlow = false,
                queueSilently = false,
                batchUntilBreak = false,
            )
        }
    }

    fun evaluate(
        notification: SpatialNotification,
        mode: AuraMode,
        nowMillis: Long = 0L,
    ): DndDecision = decide(notification, mode, nowMillis)

    fun evaluate(
        mode: AuraMode,
        notification: SpatialNotification,
        nowMillis: Long = 0L,
    ): DndDecision = decide(notification, mode, nowMillis)

    fun shouldSurface(notification: SpatialNotification, mode: AuraMode): Boolean {
        val decision = decide(notification, mode)
        return decision.showToast || decision.edgeGlow
    }

    fun shouldSpeak(notification: SpatialNotification, mode: AuraMode): Boolean =
        decide(notification, mode).speakWhisper

    companion object {
        val SHIELD_MODES: Set<AuraMode> = setOf(
            AuraMode.IMAX_CINEMA,
            AuraMode.HYPER_GAMING,
            AuraMode.FOCUS_POD,
        )

        val NO_SHIELD: DndShieldPolicy = DndShieldPolicy(enabled = false)

        private fun normalizeToken(raw: String?): String =
            raw?.trim()?.lowercase().orEmpty()
    }
}

/** Edge of the peripheral FOV used for critical DND glows. */
@Serializable
enum class PeripheralEdge(val wire: String, val yawDeg: Float) {
    @SerialName("top_right")
    TOP_RIGHT("top_right", 28.5f),

    @SerialName("top_left")
    TOP_LEFT("top_left", -28.5f),

    @SerialName("right")
    RIGHT("right", 28.5f),

    @SerialName("left")
    LEFT("left", -28.5f),
    ;

    companion object {
        fun fromWire(raw: String?): PeripheralEdge? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** Subtle critical-only additive glow at the edge of the 70° FOV. */
@Serializable
data class PeripheralEdgeGlow(
    val id: String,
    val notificationId: String,
    val edge: PeripheralEdge = PeripheralEdge.TOP_RIGHT,
    val pose: SpatialPose,
    val colorHex: String = "#FF3B5C",
    val intensity: Float = 0.82f,
    val createdAtMillis: Long = 0L,
    val expiresAtMillis: Long = 0L,
) {
    val azimuthDeg: Float get() = pose.azimuthDeg
    val elevationDeg: Float get() = pose.elevationDeg
    val distanceMeters: Float get() = pose.distanceMeters
    val inFov: Boolean get() = AuraHardwareProfile.isPanelFullyInFov(pose)
    val inComfortCone: Boolean get() = AuraHardwareProfile.isInComfortCone(azimuthDeg, elevationDeg)

    fun isExpired(nowMillis: Long): Boolean = expiresAtMillis <= nowMillis

    fun remainingMillis(nowMillis: Long): Long = (expiresAtMillis - nowMillis).coerceAtLeast(0L)
}

/** A floating toast card placed in the upper-peripheral comfort band. */
@Serializable
data class SpatialToast(
    val notification: SpatialNotification,
    val pose: SpatialPose,
    val slotIndex: Int = 0,
    val createdAtMillis: Long = 0L,
    val expiresAtMillis: Long = 0L,
) {
    val id: String get() = notification.id
    val priority: NotificationPriority get() = notification.priority
    val azimuthDeg: Float get() = pose.azimuthDeg
    val elevationDeg: Float get() = pose.elevationDeg
    val distanceMeters: Float get() = pose.distanceMeters

    val inComfortCone: Boolean
        get() = AuraHardwareProfile.isInComfortCone(azimuthDeg, elevationDeg)

    /** True when the entire toast rectangle stays inside the 54° × 34° cone. */
    val fitsComfortCone: Boolean
        get() {
            val (widthDeg, heightDeg) = AuraHardwareProfile.angularSizeDeg(pose)
            return abs(azimuthDeg) + widthDeg / 2f <= AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f &&
                abs(elevationDeg) + heightDeg / 2f <= AuraHardwareProfile.COMFORT_CONE_V_DEG / 2f
        }

    val inUpperPeripheralBand: Boolean
        get() = fitsComfortCone &&
            elevationDeg >= SpatialNotificationCenter.UPPER_PERIPHERAL_BAND_MIN_ELEVATION_DEG

    val inUpperPeripheralComfortBand: Boolean get() = inUpperPeripheralBand

    val inFov: Boolean get() = AuraHardwareProfile.isPanelFullyInFov(pose)

    fun isExpired(nowMillis: Long): Boolean = expiresAtMillis <= nowMillis

    fun remainingMillis(nowMillis: Long): Long = (expiresAtMillis - nowMillis).coerceAtLeast(0L)
}

/** One queued local NeuTTS whisper utterance. */
@Serializable
data class SpokenWhisper(
    val id: String,
    val notificationId: String,
    val text: String,
    val priority: NotificationPriority = NotificationPriority.NORMAL,
    val queuedAtMillis: Long = 0L,
    val estimatedDurationMs: Long = 1_200L,
    val voiceStyle: String = "whisper",
) {
    val summary: String get() = text
    val spokenSummary: String get() = text
    val isUrgent: Boolean get() = priority.isUrgentOrHigher
}

/** Complete observable snapshot of the spatial notification center. */
@Serializable
data class NotificationCenterState(
    val mode: AuraMode = AuraMode.COMMAND_CENTER,
    val shieldPolicy: DndShieldPolicy = DndShieldPolicy(),
    val notifications: List<SpatialNotification> = emptyList(),
    val visibleToasts: List<SpatialToast> = emptyList(),
    val queuedSilently: List<SpatialNotification> = emptyList(),
    val focusBatch: List<SpatialNotification> = emptyList(),
    val edgeGlows: List<PeripheralEdgeGlow> = emptyList(),
    val whisperQueue: List<SpokenWhisper> = emptyList(),
    val revision: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val activeNotifications: List<SpatialNotification> get() = notifications.filter { !it.dismissed }
    val inbox: List<SpatialNotification> get() = activeNotifications
    val unreadNotifications: List<SpatialNotification>
        get() = activeNotifications.filter { it.snoozedUntilMs == null }
    val unreadCount: Int get() = unreadNotifications.size

    val activeToasts: List<SpatialToast> get() = visibleToasts
    val visibleNotifications: List<SpatialToast> get() = visibleToasts
    val hasVisibleToasts: Boolean get() = visibleToasts.isNotEmpty()

    val queuedNotifications: List<SpatialNotification> get() = queuedSilently
    val batchedNotifications: List<SpatialNotification> get() = focusBatch
    val peripheralEdgeGlows: List<PeripheralEdgeGlow> get() = edgeGlows

    val spokenWhisperQueue: List<SpokenWhisper> get() = whisperQueue
    val activeWhisper: SpokenWhisper? get() = whisperQueue.firstOrNull()
    val currentWhisper: SpokenWhisper? get() = activeWhisper
    val pendingWhisperCount: Int get() = whisperQueue.size

    val dndShieldActive: Boolean
        get() = shieldPolicy.enabled && shieldPolicy.isShieldedMode(mode)
    val isDndShielded: Boolean get() = dndShieldActive
    val totalSuppressedCount: Int get() = queuedSilently.size + focusBatch.size

    fun notificationById(id: String): SpatialNotification? = notifications.firstOrNull { it.id == id }

    fun toastById(id: String): SpatialToast? = visibleToasts.firstOrNull { it.notification.id == id }

    fun whisperById(id: String): SpokenWhisper? = whisperQueue.firstOrNull { it.id == id }
}

/**
 * Additive-optics Spatial Notification Center for XREAL Aura.
 *
 * Owns:
 *  - inbox + DND-aware delivery through [DndShieldPolicy],
 *  - auto-expiring floating toasts in the upper-peripheral comfort band,
 *  - wrist-flick dismiss and timed snooze / wake,
 *  - a priority-ordered local NeuTTS whisper queue with concise summaries,
 *  - critical peripheral edge glows and batched focus/clear workflows.
 */
class SpatialNotificationCenter(
    private val clock: () -> Long = { System.currentTimeMillis() },
    mode: AuraMode = AuraMode.COMMAND_CENTER,
    policy: DndShieldPolicy = DndShieldPolicy(),
    private val onStateChanged: (NotificationCenterState) -> Unit = {},
    maxVisibleToasts: Int = MAX_VISIBLE_TOASTS,
) {
    private val toastCapacity: Int = maxVisibleToasts.coerceIn(1, TOAST_SLOTS_DEG.size)

    private val _state = MutableStateFlow(
        NotificationCenterState(
            mode = mode,
            shieldPolicy = policy.normalized(),
            updatedAtMillis = clock(),
        ),
    )
    val state: StateFlow<NotificationCenterState> = _state

    val current: NotificationCenterState get() = _state.value
    val currentMode: AuraMode get() = _state.value.mode
    val policy: DndShieldPolicy get() = _state.value.shieldPolicy
    val shieldPolicy: DndShieldPolicy get() = _state.value.shieldPolicy
    val activeWhisper: SpokenWhisper? get() = _state.value.activeWhisper

    // ── Incoming notifications ──────────────────────────────────────────────

    /** Posts a notification, applying the current mode's DND shield policy. */
    fun post(
        notification: SpatialNotification,
        nowMillis: Long = clock(),
    ): NotificationCenterState = receive(notification, nowMillis)

    /** Alias for [post]. */
    fun receive(
        notification: SpatialNotification,
        nowMillis: Long = clock(),
    ): NotificationCenterState {
        var next = pruneExpired(_state.value, nowMillis)
        next = wakeDueSnoozes(next, nowMillis)

        val normalized = notification.copy(
            timestampMs = if (notification.timestampMs > 0L) notification.timestampMs else nowMillis,
        )
        val deduped = next.copy(
            notifications = next.notifications.filterNot { it.id == normalized.id },
            visibleToasts = next.visibleToasts.filterNot { it.notification.id == normalized.id },
            queuedSilently = next.queuedSilently.filterNot { it.id == normalized.id },
            focusBatch = next.focusBatch.filterNot { it.id == normalized.id },
            edgeGlows = next.edgeGlows.filterNot { it.notificationId == normalized.id },
            whisperQueue = next.whisperQueue.filterNot { it.notificationId == normalized.id },
        )
        val withInbox = deduped.copy(
            notifications = (listOf(normalized) + deduped.notifications).take(MAX_INBOX_NOTIFICATIONS),
        )

        val delivered = when {
            normalized.dismissed -> withInbox
            normalized.snoozedUntilMs != null && normalized.snoozedUntilMs > nowMillis -> withInbox
            else -> {
                val ready = if (normalized.snoozedUntilMs != null) {
                    withInbox.copy(
                        notifications = withInbox.notifications.map { item ->
                            if (item.id == normalized.id) item.copy(snoozedUntilMs = null) else item
                        },
                    )
                } else {
                    withInbox
                }
                val target = ready.notifications.first { it.id == normalized.id }
                deliver(ready, target, nowMillis)
            }
        }
        publish(delivered, nowMillis)
        return _state.value
    }

    /** Alias for [post]. */
    fun notify(
        notification: SpatialNotification,
        nowMillis: Long = clock(),
    ): NotificationCenterState = receive(notification, nowMillis)

    // ── Mode & DND shield ───────────────────────────────────────────────────

    fun setMode(mode: AuraMode, nowMillis: Long = clock()): NotificationCenterState {
        var next = pruneExpired(_state.value, nowMillis)
        next = wakeDueSnoozes(next, nowMillis)
        val shielded = next.shieldPolicy.isShieldedMode(mode)
        val cinemaOrGaming = mode == AuraMode.IMAX_CINEMA || mode == AuraMode.HYPER_GAMING
        val updated = next.copy(
            mode = mode,
            // Entering a shielded mode immediately stops active toasts / whispers.
            visibleToasts = if (shielded) emptyList() else next.visibleToasts,
            whisperQueue = if (shielded) emptyList() else next.whisperQueue,
            edgeGlows = if (cinemaOrGaming) next.edgeGlows else emptyList(),
        )
        if (updated == _state.value) return _state.value
        publish(updated, nowMillis)
        return _state.value
    }

    fun setAuraMode(mode: AuraMode, nowMillis: Long = clock()): NotificationCenterState =
        setMode(mode, nowMillis)

    fun updateShieldPolicy(
        policy: DndShieldPolicy,
        nowMillis: Long = clock(),
    ): NotificationCenterState {
        val normalized = policy.normalized()
        val currentState = _state.value
        val updated = currentState.copy(shieldPolicy = normalized)
        if (updated == currentState) return currentState
        publish(updated, nowMillis)
        return _state.value
    }

    fun setShieldEnabled(enabled: Boolean, nowMillis: Long = clock()): NotificationCenterState =
        updateShieldPolicy(_state.value.shieldPolicy.copy(enabled = enabled), nowMillis)

    fun addVipPackage(packageName: String, nowMillis: Long = clock()): NotificationCenterState =
        updateShieldPolicy(_state.value.shieldPolicy.withVipPackage(packageName), nowMillis)

    fun removeVipPackage(packageName: String, nowMillis: Long = clock()): NotificationCenterState =
        updateShieldPolicy(_state.value.shieldPolicy.withoutVipPackage(packageName), nowMillis)

    fun addVipContact(contact: String, nowMillis: Long = clock()): NotificationCenterState =
        updateShieldPolicy(_state.value.shieldPolicy.withVipContact(contact), nowMillis)

    fun removeVipContact(contact: String, nowMillis: Long = clock()): NotificationCenterState =
        updateShieldPolicy(_state.value.shieldPolicy.withoutVipContact(contact), nowMillis)

    // ── Toast expiry & snooze wake ──────────────────────────────────────────

    /** Expires toasts / edge glows and wakes any snoozes due at [nowMillis]. */
    fun tick(nowMillis: Long = clock()): NotificationCenterState {
        val currentState = _state.value
        var next = pruneExpired(currentState, nowMillis)
        next = wakeDueSnoozes(next, nowMillis)
        if (next == currentState) return currentState
        publish(next, nowMillis)
        return _state.value
    }

    fun expireToasts(nowMillis: Long = clock()): NotificationCenterState = tick(nowMillis)

    // ── Dismiss, wrist flick, snooze ────────────────────────────────────────

    /** Permanently dismisses a notification and removes it from every queue. */
    fun dismiss(id: String, nowMillis: Long = clock()): Boolean {
        var currentState = pruneExpired(_state.value, nowMillis)
        currentState = wakeDueSnoozes(currentState, nowMillis)
        val exists = currentState.notifications.any { it.id == id }
        if (!exists) {
            if (currentState != _state.value) publish(currentState, nowMillis)
            return false
        }
        val updated = dismissInState(currentState, id)
        publish(updated, nowMillis)
        return true
    }

    fun dismissNotification(id: String, nowMillis: Long = clock()): Boolean = dismiss(id, nowMillis)

    /**
     * Wrist-flick dismiss: closes the front-most toast (or critical edge glow)
     * and marks its notification dismissed. Any flick direction acknowledges
     * the alert; left/right map naturally to the hand-gesture engine.
     */
    fun onWristFlick(
        direction: FlickDirection = FlickDirection.RIGHT,
        nowMillis: Long = clock(),
    ): Boolean {
        var currentState = pruneExpired(_state.value, nowMillis)
        currentState = wakeDueSnoozes(currentState, nowMillis)
        val targetId = currentState.visibleToasts.firstOrNull()?.notification?.id
            ?: currentState.edgeGlows.firstOrNull()?.notificationId
            ?: return false.also {
                if (currentState != _state.value) publish(currentState, nowMillis)
            }
        val updated = dismissInState(currentState, targetId)
        publish(updated, nowMillis)
        return true
    }

    fun onWristFlick(event: GestureEvent.WristFlick): Boolean =
        onWristFlick(event.direction, event.timestampMillis)

    fun onGestureEvent(event: GestureEvent): Boolean = when (event) {
        is GestureEvent.WristFlick -> onWristFlick(event.direction, event.timestampMillis)
        else -> false
    }

    fun onGestureEvent(event: GestureEvent, nowMillis: Long): Boolean = when (event) {
        is GestureEvent.WristFlick -> onWristFlick(event.direction, nowMillis)
        else -> false
    }

    /** Snoozes [id] for [durationMillis] from [nowMillis]. */
    fun snooze(
        id: String,
        durationMillis: Long = DEFAULT_SNOOZE_DURATION_MS,
        nowMillis: Long = clock(),
    ): Boolean = snoozeUntil(id, nowMillis + durationMillis.coerceAtLeast(0L), nowMillis)

    /** Snoozes [id] until an absolute timestamp. */
    fun snoozeUntil(
        id: String,
        untilMillis: Long,
        nowMillis: Long = clock(),
    ): Boolean {
        var currentState = pruneExpired(_state.value, nowMillis)
        currentState = wakeDueSnoozes(currentState, nowMillis)
        val target = currentState.notifications.firstOrNull { it.id == id && !it.dismissed }
        if (target == null) {
            if (currentState != _state.value) publish(currentState, nowMillis)
            return false
        }
        val updatedNotification = target.copy(snoozedUntilMs = untilMillis)
        val updated = currentState.copy(
            notifications = currentState.notifications.map {
                if (it.id == id) updatedNotification else it
            },
            visibleToasts = currentState.visibleToasts.filterNot { it.notification.id == id },
            queuedSilently = currentState.queuedSilently.filterNot { it.id == id },
            focusBatch = currentState.focusBatch.filterNot { it.id == id },
            edgeGlows = currentState.edgeGlows.filterNot { it.notificationId == id },
            whisperQueue = currentState.whisperQueue.filterNot { it.notificationId == id },
        )
        publish(reflowStateToasts(updated), nowMillis)
        return true
    }

    /** Clears the snooze immediately and re-delivers the notification. */
    fun unsnooze(id: String, nowMillis: Long = clock()): Boolean {
        var currentState = pruneExpired(_state.value, nowMillis)
        currentState = wakeDueSnoozes(currentState, nowMillis)
        val target = currentState.notifications.firstOrNull {
            it.id == id && !it.dismissed && it.snoozedUntilMs != null
        } ?: return false
        val cleared = target.copy(snoozedUntilMs = null)
        val next = currentState.copy(
            notifications = currentState.notifications.map {
                if (it.id == id) cleared else it
            },
        )
        val delivered = deliver(next, cleared, nowMillis)
        publish(delivered, nowMillis)
        return true
    }

    // ── NeuTTS whisper queue ────────────────────────────────────────────────

    /** Removes the active (or a specific) whisper after local TTS finishes it. */
    fun completeWhisper(
        whisperId: String? = null,
        nowMillis: Long = clock(),
    ): SpokenWhisper? {
        val currentState = _state.value
        if (currentState.whisperQueue.isEmpty()) return null
        val index = if (whisperId == null) {
            0
        } else {
            currentState.whisperQueue.indexOfFirst { it.id == whisperId }
        }
        if (index < 0) return null
        val removed = currentState.whisperQueue[index]
        val updated = currentState.copy(
            whisperQueue = currentState.whisperQueue.filterIndexed { i, _ -> i != index },
        )
        publish(updated, nowMillis)
        return removed
    }

    fun completeActiveWhisper(nowMillis: Long = clock()): SpokenWhisper? =
        completeWhisper(null, nowMillis)

    fun consumeWhisper(nowMillis: Long = clock()): SpokenWhisper? =
        completeWhisper(null, nowMillis)

    fun clearWhisperQueue(nowMillis: Long = clock()): NotificationCenterState {
        val currentState = _state.value
        if (currentState.whisperQueue.isEmpty()) return currentState
        publish(currentState.copy(whisperQueue = emptyList()), nowMillis)
        return _state.value
    }

    /** Formats a concise, TTS-safe spoken summary for [notification]. */
    fun formatSpokenSummary(notification: SpatialNotification): String =
        spokenSummaryFor(notification)

    // ── Focus / queue / batch clear ─────────────────────────────────────────

    /** Ends a Focus Pod batch and surfaces every batched notification. */
    fun flushFocusBatch(nowMillis: Long = clock()): NotificationCenterState {
        var currentState = pruneExpired(_state.value, nowMillis)
        currentState = wakeDueSnoozes(currentState, nowMillis)
        val batched = currentState.focusBatch
        if (batched.isEmpty()) {
            if (currentState != _state.value) {
                publish(currentState, nowMillis)
                return _state.value
            }
            return currentState
        }
        var next = currentState.copy(focusBatch = emptyList())
        for (queued in batched) {
            val target = next.notifications.firstOrNull { it.id == queued.id && !it.dismissed }
                ?: continue
            if (target.snoozedUntilMs != null && target.snoozedUntilMs > nowMillis) continue
            next = surfaceForced(next, target, nowMillis)
        }
        publish(next, nowMillis)
        return _state.value
    }

    fun endFocusBreak(nowMillis: Long = clock()): NotificationCenterState =
        flushFocusBatch(nowMillis)

    fun releaseFocusBatch(nowMillis: Long = clock()): NotificationCenterState =
        flushFocusBatch(nowMillis)

    /** Dismisses every notification waiting in the Focus Pod batch. */
    fun clearFocusBatch(nowMillis: Long = clock()): NotificationCenterState {
        val currentState = _state.value
        val ids = currentState.focusBatch.map { it.id }.toSet()
        if (ids.isEmpty()) return currentState
        val updated = currentState.copy(
            notifications = currentState.notifications.map {
                if (it.id in ids) it.copy(dismissed = true) else it
            },
            visibleToasts = currentState.visibleToasts.filterNot { it.notification.id in ids },
            focusBatch = emptyList(),
            edgeGlows = currentState.edgeGlows.filterNot { it.notificationId in ids },
            whisperQueue = currentState.whisperQueue.filterNot { it.notificationId in ids },
        )
        publish(reflowStateToasts(updated), nowMillis)
        return _state.value
    }

    /** Surfaces every notification that was silently queued by cinema/gaming DND. */
    fun releaseQueuedNotifications(nowMillis: Long = clock()): NotificationCenterState {
        var currentState = pruneExpired(_state.value, nowMillis)
        currentState = wakeDueSnoozes(currentState, nowMillis)
        val queued = currentState.queuedSilently
        if (queued.isEmpty()) {
            if (currentState != _state.value) {
                publish(currentState, nowMillis)
                return _state.value
            }
            return currentState
        }
        var next = currentState.copy(queuedSilently = emptyList())
        for (item in queued) {
            val target = next.notifications.firstOrNull { it.id == item.id && !it.dismissed }
                ?: continue
            if (target.snoozedUntilMs != null && target.snoozedUntilMs > nowMillis) continue
            next = surfaceForced(next, target, nowMillis)
        }
        publish(next, nowMillis)
        return _state.value
    }

    fun flushQueuedNotifications(nowMillis: Long = clock()): NotificationCenterState =
        releaseQueuedNotifications(nowMillis)

    /** Batch clear: dismisses everything, stops toasts/glows and empties all queues. */
    fun clearAll(nowMillis: Long = clock()): NotificationCenterState {
        val currentState = _state.value
        val updated = currentState.copy(
            notifications = currentState.notifications.map {
                if (it.dismissed) it else it.copy(dismissed = true)
            },
            visibleToasts = emptyList(),
            queuedSilently = emptyList(),
            focusBatch = emptyList(),
            edgeGlows = emptyList(),
            whisperQueue = emptyList(),
        )
        publish(updated, nowMillis)
        return _state.value
    }

    fun batchClear(nowMillis: Long = clock()): NotificationCenterState = clearAll(nowMillis)

    fun clearBatch(nowMillis: Long = clock()): NotificationCenterState = clearAll(nowMillis)

    // ── Internal state transitions ──────────────────────────────────────────

    private fun publish(next: NotificationCenterState, nowMillis: Long) {
        val published = next.copy(
            revision = _state.value.revision + 1,
            updatedAtMillis = nowMillis,
        )
        _state.value = published
        onStateChanged(published)
    }

    private fun deliver(
        state: NotificationCenterState,
        notification: SpatialNotification,
        nowMillis: Long,
    ): NotificationCenterState {
        val decision = state.shieldPolicy.decide(notification, state.mode, nowMillis)
        var next = state
        if (decision.showToast) next = addToast(next, notification, nowMillis)
        if (decision.edgeGlow) next = addEdgeGlow(next, notification, nowMillis)
        if (decision.queueSilently) {
            next = next.copy(
                queuedSilently = next.queuedSilently.filterNot { it.id == notification.id } + notification,
            )
        }
        if (decision.batchUntilBreak) {
            next = next.copy(
                focusBatch = next.focusBatch.filterNot { it.id == notification.id } + notification,
            )
        }
        if (decision.speakWhisper) next = addWhisper(next, notification, nowMillis)
        return next
    }

    private fun surfaceForced(
        state: NotificationCenterState,
        notification: SpatialNotification,
        nowMillis: Long,
    ): NotificationCenterState {
        var next = addToast(state, notification, nowMillis)
        if (notification.priority.spokenByDefault) {
            next = addWhisper(next, notification, nowMillis)
        }
        return next
    }

    private fun addToast(
        state: NotificationCenterState,
        notification: SpatialNotification,
        nowMillis: Long,
    ): NotificationCenterState {
        val toast = SpatialToast(
            notification = notification,
            pose = upperPeripheralToastPose(0),
            slotIndex = 0,
            createdAtMillis = nowMillis,
            expiresAtMillis = nowMillis + notification.priority.defaultToastDurationMs,
        )
        val combined = listOf(toast) + state.visibleToasts.filterNot {
            it.notification.id == notification.id
        }
        val prioritized = combined
            .sortedWith(
                compareByDescending<SpatialToast> { it.priority.rank }
                    .thenByDescending { it.createdAtMillis },
            )
            .take(toastCapacity)
        return state.copy(visibleToasts = reflowToasts(prioritized))
    }

    private fun addWhisper(
        state: NotificationCenterState,
        notification: SpatialNotification,
        nowMillis: Long,
    ): NotificationCenterState {
        val text = spokenSummaryFor(notification)
        if (text.isBlank()) return state
        val whisper = SpokenWhisper(
            id = "whisper-${notification.id}-$nowMillis",
            notificationId = notification.id,
            text = text,
            priority = notification.priority,
            queuedAtMillis = nowMillis,
            estimatedDurationMs = estimateSpeechDurationMs(text),
        )
        val combined = (state.whisperQueue.filterNot { it.notificationId == notification.id } + whisper)
            .sortedWith(
                compareByDescending<SpokenWhisper> { it.priority.rank }
                    .thenBy { it.queuedAtMillis },
            )
        return state.copy(whisperQueue = combined)
    }

    private fun addEdgeGlow(
        state: NotificationCenterState,
        notification: SpatialNotification,
        nowMillis: Long,
    ): NotificationCenterState {
        val edge = if (notification.id.hashCode() and 1 == 0) {
            PeripheralEdge.TOP_RIGHT
        } else {
            PeripheralEdge.TOP_LEFT
        }
        val glow = PeripheralEdgeGlow(
            id = "glow-${notification.id}",
            notificationId = notification.id,
            edge = edge,
            pose = peripheralEdgeGlowPose(edge),
            colorHex = if (notification.priority == NotificationPriority.CRITICAL) {
                EDGE_GLOW_COLOR_HEX
            } else {
                EDGE_GLOW_URGENT_COLOR_HEX
            },
            intensity = 0.82f,
            createdAtMillis = nowMillis,
            expiresAtMillis = nowMillis + CRITICAL_EDGE_GLOW_DURATION_MS,
        )
        val combined = state.edgeGlows.filterNot { it.notificationId == notification.id } + glow
        return state.copy(edgeGlows = combined.takeLast(MAX_VISIBLE_EDGE_GLOWS))
    }

    private fun pruneExpired(
        state: NotificationCenterState,
        nowMillis: Long,
    ): NotificationCenterState {
        val liveToasts = state.visibleToasts.filter { it.expiresAtMillis > nowMillis }
        val reflowedToasts = if (liveToasts.size != state.visibleToasts.size) {
            reflowToasts(liveToasts)
        } else {
            state.visibleToasts
        }
        val liveGlows = state.edgeGlows.filter { it.expiresAtMillis > nowMillis }
        if (reflowedToasts == state.visibleToasts && liveGlows == state.edgeGlows) return state
        return state.copy(visibleToasts = reflowedToasts, edgeGlows = liveGlows)
    }

    private fun wakeDueSnoozes(
        state: NotificationCenterState,
        nowMillis: Long,
    ): NotificationCenterState {
        val due = state.notifications
            .filter {
                !it.dismissed &&
                    it.snoozedUntilMs != null &&
                    it.snoozedUntilMs <= nowMillis
            }
            .sortedBy { it.snoozedUntilMs }
        if (due.isEmpty()) return state
        var next = state.copy(
            notifications = state.notifications.map { item ->
                if (!item.dismissed && item.snoozedUntilMs != null && item.snoozedUntilMs <= nowMillis) {
                    item.copy(snoozedUntilMs = null)
                } else {
                    item
                }
            },
        )
        for (item in due) {
            val target = next.notifications.firstOrNull { it.id == item.id } ?: continue
            next = deliver(next, target, nowMillis)
        }
        return next
    }

    private fun dismissInState(
        state: NotificationCenterState,
        id: String,
    ): NotificationCenterState {
        val updated = state.copy(
            notifications = state.notifications.map {
                if (it.id == id) it.copy(dismissed = true) else it
            },
            visibleToasts = state.visibleToasts.filterNot { it.notification.id == id },
            queuedSilently = state.queuedSilently.filterNot { it.id == id },
            focusBatch = state.focusBatch.filterNot { it.id == id },
            edgeGlows = state.edgeGlows.filterNot { it.notificationId == id },
            whisperQueue = state.whisperQueue.filterNot { it.notificationId == id },
        )
        return reflowStateToasts(updated)
    }

    private fun reflowStateToasts(state: NotificationCenterState): NotificationCenterState {
        val reflowed = reflowToasts(state.visibleToasts)
        return if (reflowed == state.visibleToasts) state else state.copy(visibleToasts = reflowed)
    }

    private fun reflowToasts(toasts: List<SpatialToast>): List<SpatialToast> =
        toasts.mapIndexed { index, toast ->
            val slot = index.coerceAtMost(TOAST_SLOTS_DEG.lastIndex)
            toast.copy(pose = upperPeripheralToastPose(slot), slotIndex = slot)
        }

    companion object {
        /** Default timed snooze duration (10 minutes). */
        const val DEFAULT_SNOOZE_DURATION_MS: Long = 10 * 60 * 1_000L

        /** How long a critical peripheral edge glow lingers in cinema / gaming. */
        const val CRITICAL_EDGE_GLOW_DURATION_MS: Long = 4_500L

        const val MAX_INBOX_NOTIFICATIONS: Int = 200
        const val MAX_VISIBLE_TOASTS: Int = 3
        const val MAX_VISIBLE_EDGE_GLOWS: Int = 3
        const val MAX_SPOKEN_SUMMARY_CHARS: Int = 120

        /** Upper-peripheral comfort band: above the central focus band (+8°). */
        const val UPPER_PERIPHERAL_BAND_MIN_ELEVATION_DEG: Float = 8f
        const val UPPER_PERIPHERAL_BAND_MAX_ELEVATION_DEG: Float =
            AuraHardwareProfile.COMFORT_CONE_V_DEG / 2f

        const val TOAST_DISTANCE_METERS: Float = 1.85f
        const val TOAST_WIDTH_METERS: Float = 0.44f
        const val TOAST_ASPECT_RATIO: Float = 3.2f
        const val TOAST_CURVE_DEG: Float = 18f

        /** Azimuth / elevation pairs for the three upper-peripheral toast slots. */
        val TOAST_SLOTS_DEG: List<Pair<Float, Float>> = listOf(
            16f to 12.5f,
            -16f to 12.5f,
            0f to 13.5f,
        )

        const val EDGE_GLOW_ELEVATION_DEG: Float = 11f
        const val EDGE_GLOW_DISTANCE_METERS: Float = 2.1f
        const val EDGE_GLOW_WIDTH_METERS: Float = 0.10f
        const val EDGE_GLOW_ASPECT_RATIO: Float = 6f
        const val EDGE_GLOW_COLOR_HEX: String = "#FF3B5C"
        const val EDGE_GLOW_URGENT_COLOR_HEX: String = "#F5B942"

        private val URL_REGEX = Regex("(https?://\\S+|www\\.\\S+)", RegexOption.IGNORE_CASE)
        private val MARKDOWN_REGEX = Regex("[*_`#>~]+")
        private val WHITESPACE_REGEX = Regex("\\s+")

        /** Pose for the toast slot in the upper-peripheral comfort band. */
        fun upperPeripheralToastPose(slotIndex: Int): SpatialPose {
            val slot = TOAST_SLOTS_DEG[slotIndex.coerceIn(0, TOAST_SLOTS_DEG.lastIndex)]
            return SpatialPose.fromSpherical(
                yawDeg = slot.first,
                elevationDeg = slot.second,
                radiusMeters = TOAST_DISTANCE_METERS,
                widthMeters = TOAST_WIDTH_METERS,
                aspectRatio = TOAST_ASPECT_RATIO,
                curveDeg = TOAST_CURVE_DEG,
            )
        }

        /** Pose for a critical peripheral edge glow just inside the 70° FOV. */
        fun peripheralEdgeGlowPose(edge: PeripheralEdge = PeripheralEdge.TOP_RIGHT): SpatialPose =
            SpatialPose.fromSpherical(
                yawDeg = edge.yawDeg,
                elevationDeg = EDGE_GLOW_ELEVATION_DEG,
                radiusMeters = EDGE_GLOW_DISTANCE_METERS,
                widthMeters = EDGE_GLOW_WIDTH_METERS,
                aspectRatio = EDGE_GLOW_ASPECT_RATIO,
                curveDeg = 18f,
            )

        /**
         * Builds a concise TTS sentence for [notification]. Explicit
         * [SpatialNotification.spokenSummary] wins; otherwise the app name,
         * title and body are cleaned of markdown / URLs and trimmed at a word
         * boundary to [MAX_SPOKEN_SUMMARY_CHARS].
         */
        fun spokenSummaryFor(notification: SpatialNotification): String {
            val explicit = notification.spokenSummary?.let(::cleanSpokenText)
            val raw = if (!explicit.isNullOrBlank()) {
                explicit
            } else {
                val app = cleanSpokenText(notification.appName)
                    .ifEmpty { cleanSpokenText(notification.packageName.substringAfterLast('.')) }
                    .ifEmpty { cleanSpokenText(notification.packageName) }
                val title = cleanSpokenText(notification.title)
                val body = cleanSpokenText(notification.body)
                when {
                    title.isNotEmpty() && body.isNotEmpty() && !body.equals(title, ignoreCase = true) -> {
                        if (app.isNotEmpty()) "$app. $title. $body" else "$title. $body"
                    }
                    title.isNotEmpty() -> if (app.isNotEmpty()) "$app. $title" else title
                    body.isNotEmpty() -> if (app.isNotEmpty()) "$app. $body" else body
                    app.isNotEmpty() -> "New notification from $app"
                    else -> "New notification"
                }
            }
            return truncateSpokenText(raw, MAX_SPOKEN_SUMMARY_CHARS)
        }

        /** Rough local TTS duration estimate used to pace whisper captions. */
        fun estimateSpeechDurationMs(text: String): Long {
            val words = text.trim().split(WHITESPACE_REGEX).count { it.isNotEmpty() }.coerceAtLeast(1)
            return (words * 360L + 400L).coerceIn(700L, 8_000L)
        }

        private fun cleanSpokenText(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val withoutUrls = URL_REGEX.replace(raw, " link ")
            val withoutMarkdown = MARKDOWN_REGEX.replace(withoutUrls, " ")
            return WHITESPACE_REGEX.replace(withoutMarkdown, " ").trim()
        }

        private fun truncateSpokenText(text: String, maxChars: Int): String {
            val clean = cleanSpokenText(text)
            if (clean.length <= maxChars) return clean
            val budget = (maxChars - 3).coerceAtLeast(1)
            val cut = clean.take(budget)
            val boundary = cut.lastIndexOfAny(charArrayOf(' ', ',', ';', ':', '.', '-'))
            val trimmed = if (boundary >= budget / 2) {
                cut.substring(0, boundary)
            } else {
                cut
            }.trimEnd(' ', ',', ';', ':', '.', '-', '–', '—')
            return if (trimmed.isEmpty()) cut + "..." else "$trimmed..."
        }
    }
}
