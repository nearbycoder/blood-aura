package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

// ── Public constants ────────────────────────────────────────────────────────

/** Default intentional waiting period before a break-glass override can be confirmed. */
const val FOCUS_BREAK_GLASS_COOLDOWN_MS: Long = 15_000L

/** Default duration of an active break-glass override pass. */
const val FOCUS_OVERRIDE_PASS_DURATION_MS: Long = 5 * 60_000L

/** Default reminder shown when a distraction is nudged rather than blocked. */
const val FOCUS_BLOCKER_DEFAULT_NUDGE_MESSAGE: String =
    "Distraction shield active — return to your focus session."

/** Built-in distraction rules used when no custom rule set is supplied. */
val FOCUS_BLOCKER_DEFAULT_RULES: List<FocusBlockerRule> = listOf(
    FocusBlockerRule("com.instagram.android", FocusBlockerTargetKind.APP, "Instagram"),
    FocusBlockerRule("com.tiktok.music", FocusBlockerTargetKind.APP, "TikTok"),
    FocusBlockerRule("com.twitter.android", FocusBlockerTargetKind.APP, "X"),
    FocusBlockerRule("com.reddit.frontpage", FocusBlockerTargetKind.APP, "Reddit"),
    FocusBlockerRule("*.facebook.com", FocusBlockerTargetKind.DOMAIN, "Facebook"),
    FocusBlockerRule("*.instagram.com", FocusBlockerTargetKind.DOMAIN, "Instagram web"),
    FocusBlockerRule("*.tiktok.com", FocusBlockerTargetKind.DOMAIN, "TikTok web"),
    FocusBlockerRule("*.youtube.com", FocusBlockerTargetKind.DOMAIN, "YouTube"),
    FocusBlockerRule("*.social.example", FocusBlockerTargetKind.DOMAIN, "Social"),
)

private const val FOCUS_BLOCKER_MAX_EVENTS: Int = 100
private const val FOCUS_BLOCKER_MAX_LOG_ENTRIES: Int = 200

// ── Targets, strictness and rules ───────────────────────────────────────────

/** What kind of identifier a rule, allowlist entry or access attempt refers to. */
@Serializable
enum class FocusBlockerTargetKind {
    APP,
    DOMAIN,
}

/** How strongly the focus shield reacts to a distracting target. */
@Serializable
enum class FocusBlockerStrictness(val wire: String, val label: String) {
    @SerialName("gentle_nudge")
    GENTLE_NUDGE("gentle_nudge", "Gentle Nudge"),

    @SerialName("auto_park")
    AUTO_PARK("auto_park", "Auto Park"),

    @SerialName("hard_block")
    HARD_BLOCK("hard_block", "Hard Block"),
    ;

    companion object {
        fun fromWire(raw: String?): FocusBlockerStrictness? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/**
 * A distraction rule. App rules match exact package names; domain rules match
 * exact hosts or wildcard subdomains such as `*.social.example` (which matches
 * `m.social.example` and `a.b.social.example`, but not the bare apex).
 */
@Serializable
data class FocusBlockerRule(
    val pattern: String,
    val kind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
    val label: String = "",
) {
    fun normalized(): FocusBlockerRule = when (kind) {
        FocusBlockerTargetKind.APP -> copy(
            pattern = normalizeFocusBlockerPackage(pattern),
            label = label.trim(),
        )

        FocusBlockerTargetKind.DOMAIN -> copy(
            pattern = normalizeFocusBlockerDomainPattern(pattern),
            label = label.trim(),
        )
    }

    fun normalizedPattern(): String = normalized().pattern

    fun matches(rawTarget: String): Boolean {
        val rule = normalized()
        if (rule.pattern.isEmpty()) return false
        return when (rule.kind) {
            FocusBlockerTargetKind.APP ->
                rule.pattern == normalizeFocusBlockerPackage(rawTarget)

            FocusBlockerTargetKind.DOMAIN ->
                focusBlockerDomainMatches(rule.pattern, rawTarget)
        }
    }

    val displayLabel: String get() = label.ifBlank { pattern }

    val isWildcard: Boolean
        get() = kind == FocusBlockerTargetKind.DOMAIN && pattern.trim().startsWith("*.")
}

/** Kinds of entries that may bypass the shield during a focus session. */
@Serializable
enum class FocusAllowlistKind {
    APP,
    DOMAIN,
    URGENT_CONTACT,
}

/**
 * An allowlisted app/domain or urgent contact. [urgentOnly] entries only pass
 * when the access request is marked urgent; use [urgentContact] for contacts
 * that should only bypass the shield during urgent situations.
 */
@Serializable
data class FocusAllowlistEntry(
    val kind: FocusAllowlistKind,
    val pattern: String,
    val label: String = "",
    val urgentOnly: Boolean = false,
) {
    fun normalized(): FocusAllowlistEntry = copy(
        pattern = when (kind) {
            FocusAllowlistKind.APP -> normalizeFocusBlockerPackage(pattern)
            FocusAllowlistKind.DOMAIN -> normalizeFocusBlockerDomainPattern(pattern)
            FocusAllowlistKind.URGENT_CONTACT -> pattern.trim().lowercase()
        },
        label = label.trim(),
    )

    fun matches(request: FocusBlockerAccessRequest): Boolean {
        val entry = normalized()
        if (entry.pattern.isEmpty()) return false
        if (entry.urgentOnly && !request.isUrgent) return false
        return when (entry.kind) {
            FocusAllowlistKind.APP ->
                request.targetKind == FocusBlockerTargetKind.APP &&
                    entry.pattern == normalizeFocusBlockerPackage(request.target)

            FocusAllowlistKind.DOMAIN ->
                request.targetKind == FocusBlockerTargetKind.DOMAIN &&
                    focusBlockerDomainMatches(entry.pattern, request.target)

            FocusAllowlistKind.URGENT_CONTACT -> {
                val contact = request.contactId?.trim()?.lowercase()
                !contact.isNullOrEmpty() && contact == entry.pattern
            }
        }
    }

    companion object {
        /** Creates an allowlist entry for a contact that only passes when urgent. */
        fun urgentContact(
            pattern: String,
            label: String = "",
        ): FocusAllowlistEntry = FocusAllowlistEntry(
            kind = FocusAllowlistKind.URGENT_CONTACT,
            pattern = pattern,
            label = label,
            urgentOnly = true,
        )
    }
}

/** A single attempt to open an app or domain while the shield may be active. */
@Serializable
data class FocusBlockerAccessRequest(
    val target: String,
    val targetKind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
    val contactId: String? = null,
    val isUrgent: Boolean = false,
) {
    companion object {
        fun app(
            packageName: String,
            contactId: String? = null,
            isUrgent: Boolean = false,
        ): FocusBlockerAccessRequest = FocusBlockerAccessRequest(
            target = packageName,
            targetKind = FocusBlockerTargetKind.APP,
            contactId = contactId,
            isUrgent = isUrgent,
        )

        fun domain(
            host: String,
            contactId: String? = null,
            isUrgent: Boolean = false,
        ): FocusBlockerAccessRequest = FocusBlockerAccessRequest(
            target = host,
            targetKind = FocusBlockerTargetKind.DOMAIN,
            contactId = contactId,
            isUrgent = isUrgent,
        )
    }
}

/** Engine configuration. All values are normalized by [normalized]. */
@Serializable
data class FocusBlockerConfig(
    val strictness: FocusBlockerStrictness = FocusBlockerStrictness.AUTO_PARK,
    val rules: List<FocusBlockerRule> = FOCUS_BLOCKER_DEFAULT_RULES,
    val allowlist: List<FocusAllowlistEntry> = emptyList(),
    val breakGlassCooldownMs: Long = FOCUS_BREAK_GLASS_COOLDOWN_MS,
    val overridePassDurationMs: Long = FOCUS_OVERRIDE_PASS_DURATION_MS,
    val nudgeMessage: String = FOCUS_BLOCKER_DEFAULT_NUDGE_MESSAGE,
    val shieldPlacement: FocusBlockerShieldPlacement = FocusBlockerShieldPlacement.PERIPHERAL_HUD,
    val shieldRadiusMeters: Float = 2.0f,
    val shieldAnchorLabel: String = "focus-shield",
) {
    fun normalized(): FocusBlockerConfig = copy(
        rules = rules
            .map { it.normalized() }
            .filter { it.pattern.isNotEmpty() }
            .distinctBy { it.kind to it.pattern },
        allowlist = allowlist
            .map { it.normalized() }
            .filter { it.pattern.isNotEmpty() }
            .distinctBy { Triple(it.kind, it.pattern, it.urgentOnly) },
        breakGlassCooldownMs = breakGlassCooldownMs.coerceAtLeast(0L),
        overridePassDurationMs = overridePassDurationMs.coerceAtLeast(1L),
        nudgeMessage = nudgeMessage.trim().ifEmpty { FOCUS_BLOCKER_DEFAULT_NUDGE_MESSAGE },
        shieldRadiusMeters = shieldRadiusMeters.coerceIn(0.25f, 20f),
        shieldAnchorLabel = shieldAnchorLabel.trim().ifEmpty { "focus-shield" },
    )
}

// ── Spatial overlay ─────────────────────────────────────────────────────────

/** Where the spatial focus shield surface is anchored in the XR workspace. */
@Serializable
enum class FocusBlockerShieldPlacement {
    ROOM_LOCK,
    PERIPHERAL_HUD,
    NEAR_HAND,
}

/** Snapshot describing the spatial shield overlay to render in XR. */
@Serializable
data class FocusBlockerSpatialOverlay(
    val visible: Boolean = false,
    val placement: FocusBlockerShieldPlacement = FocusBlockerShieldPlacement.PERIPHERAL_HUD,
    val anchorLabel: String = "focus-shield",
    val radiusMeters: Float = 2.0f,
    val strictness: FocusBlockerStrictness = FocusBlockerStrictness.AUTO_PARK,
    val statusMessage: String = "",
    val parkedTargetCount: Int = 0,
    val overrideActive: Boolean = false,
    val pendingBreakGlass: Boolean = false,
    val blockedAttempts: Int = 0,
)

// ── Stats, decisions and audit records ──────────────────────────────────────

/** Persisted shield telemetry. */
@Serializable
data class FocusBlockerStats(
    val blockedAttempts: Int = 0,
    val focusScorePercent: Int = 100,
    val overridesUsed: Int = 0,
) {
    fun normalized(): FocusBlockerStats = copy(
        blockedAttempts = blockedAttempts.coerceAtLeast(0),
        focusScorePercent = focusScorePercent.coerceIn(0, 100),
        overridesUsed = overridesUsed.coerceAtLeast(0),
    )

    companion object {
        /**
         * Computes a focus score from intercepted attempts and granted
         * overrides: all blocked = 100, equal parts = 50, all overrides = 0,
         * and no encounters = 100.
         */
        fun compute(blockedAttempts: Int, overridesUsed: Int): FocusBlockerStats {
            val blocked = blockedAttempts.coerceAtLeast(0)
            val overrides = overridesUsed.coerceAtLeast(0)
            val total = blocked + overrides
            val score = if (total == 0) {
                100
            } else {
                ((blocked * 100.0) / total.toDouble()).roundToInt().coerceIn(0, 100)
            }
            return FocusBlockerStats(
                blockedAttempts = blocked,
                focusScorePercent = score,
                overridesUsed = overrides,
            )
        }
    }
}

/** Outcome of evaluating an access request against the active shield. */
@Serializable
enum class FocusBlockerAction {
    ALLOWED,
    NUDGED,
    PARKED,
    BLOCKED,
    OVERRIDE,
    RESTORED,
}

/** Decision returned for a single access attempt. */
@Serializable
data class FocusBlockerDecision(
    val action: FocusBlockerAction,
    val allowed: Boolean,
    val target: String,
    val targetKind: FocusBlockerTargetKind,
    val strictness: FocusBlockerStrictness,
    val rule: FocusBlockerRule? = null,
    val allowlistEntry: FocusAllowlistEntry? = null,
    val nudgeMessage: String? = null,
    val override: FocusBreakGlassPass? = null,
    val timestampMs: Long = 0L,
)

/** Audit event recorded for intercepted/overridden/parked decisions. */
@Serializable
data class FocusBlockerEvent(
    val timestampMs: Long,
    val target: String,
    val targetKind: FocusBlockerTargetKind,
    val action: FocusBlockerAction,
    val rulePattern: String? = null,
    val strictness: FocusBlockerStrictness = FocusBlockerStrictness.AUTO_PARK,
)

// ── Break-glass override ────────────────────────────────────────────────────

/** A break-glass request waiting out the intentional cooldown. */
@Serializable
data class FocusBreakGlassRequest(
    val target: String,
    val targetKind: FocusBlockerTargetKind,
    val reason: String,
    val requestedAtMs: Long,
    val readyAtMs: Long,
) {
    fun isReady(nowMs: Long): Boolean = nowMs >= readyAtMs

    fun remainingCooldownMs(nowMs: Long): Long = (readyAtMs - nowMs).coerceAtLeast(0L)

    val cooldownMs: Long get() = (readyAtMs - requestedAtMs).coerceAtLeast(0L)
}

/** A granted time-limited override pass for one target. */
@Serializable
data class FocusBreakGlassPass(
    val target: String,
    val targetKind: FocusBlockerTargetKind,
    val reason: String,
    val requestedAtMs: Long,
    val grantedAtMs: Long,
    val expiresAtMs: Long,
) {
    fun isActiveAt(nowMs: Long): Boolean = nowMs >= grantedAtMs && nowMs < expiresAtMs

    fun remainingMs(nowMs: Long): Long = (expiresAtMs - nowMs).coerceAtLeast(0L)
}

/** Audit outcome for break-glass request/reason logging. */
@Serializable
enum class FocusBreakGlassLogOutcome {
    REQUESTED,
    GRANTED,
    CANCELLED,
    REVOKED,
    EXPIRED,
    SESSION_ENDED,
}

/** Logged break-glass transition including the user-supplied reason. */
@Serializable
data class FocusBreakGlassLogEntry(
    val timestampMs: Long,
    val target: String,
    val targetKind: FocusBlockerTargetKind,
    val reason: String,
    val outcome: FocusBreakGlassLogOutcome,
    val waitedMs: Long = 0L,
)

/** Status of a break-glass request/confirm/cancel/revoke call. */
enum class FocusBreakGlassStatus {
    PENDING,
    GRANTED,
    CANCELLED,
    REVOKED,
    REJECTED_NOT_IN_FOCUS,
    REJECTED_SHIELD_DISABLED,
    REJECTED_REASON_REQUIRED,
    REJECTED_NOT_SHIELDED,
    ALREADY_PENDING,
    ALREADY_ACTIVE,
    COOLDOWN_NOT_ELAPSED,
    NO_PENDING_REQUEST,
}

/** Result of a break-glass operation. */
data class FocusBreakGlassResult(
    val status: FocusBreakGlassStatus,
    val request: FocusBreakGlassRequest? = null,
    val pass: FocusBreakGlassPass? = null,
    val remainingCooldownMs: Long = 0L,
    val message: String = "",
) {
    val isSuccess: Boolean
        get() = status == FocusBreakGlassStatus.PENDING ||
            status == FocusBreakGlassStatus.GRANTED ||
            status == FocusBreakGlassStatus.CANCELLED ||
            status == FocusBreakGlassStatus.REVOKED

    val isGranted: Boolean get() = status == FocusBreakGlassStatus.GRANTED
}

// ── Observable engine state ─────────────────────────────────────────────────

/** Snapshot of the focus blocker engine. */
data class FocusBlockerState(
    val focusSessionActive: Boolean = false,
    val focusSessionLabel: String? = null,
    val strictness: FocusBlockerStrictness = FocusBlockerStrictness.AUTO_PARK,
    val shieldEnabled: Boolean = true,
    val parkedTargets: List<String> = emptyList(),
    val pendingBreakGlass: FocusBreakGlassRequest? = null,
    val activeOverride: FocusBreakGlassPass? = null,
    val stats: FocusBlockerStats = FocusBlockerStats(),
    val recentEvents: List<FocusBlockerEvent> = emptyList(),
    val breakGlassLog: List<FocusBreakGlassLogEntry> = emptyList(),
    val updatedAtMs: Long = 0L,
) {
    val isShieldActive: Boolean get() = focusSessionActive && shieldEnabled
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * Spatial distraction shield for active Focus sessions. Matches exact app
 * packages/domains and wildcard domain subdomains, enforces GENTLE_NUDGE /
 * AUTO_PARK / HARD_BLOCK strictness, honours allowlisted urgent contacts and
 * apps, and gates break-glass overrides behind a 15-second intentional
 * cooldown with full reason logging.
 *
 * All wall-clock reads go through [clock]; tests advance it explicitly.
 */
class SpatialFocusBlockerEngine(
    initialConfig: FocusBlockerConfig = FocusBlockerConfig(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private var config: FocusBlockerConfig = initialConfig.normalized()

    private val _state: MutableStateFlow<FocusBlockerState>

    /** Observable shield state. */
    val state: StateFlow<FocusBlockerState>

    init {
        val now = clock()
        _state = MutableStateFlow(
            FocusBlockerState(
                strictness = config.strictness,
                updatedAtMs = now,
            ),
        )
        state = _state
    }

    val currentState: FocusBlockerState get() = _state.value

    // ── Session lifecycle ────────────────────────────────────────────────────

    /** Starts an active Focus session. Returns false if one is already active. */
    fun startFocusSession(label: String = "Focus"): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        if (current.focusSessionActive) {
            false
        } else {
            _state.value = current.copy(
                focusSessionActive = true,
                focusSessionLabel = label.trim().ifEmpty { "Focus" },
                parkedTargets = emptyList(),
                pendingBreakGlass = null,
                activeOverride = null,
                strictness = config.strictness,
                updatedAtMs = now,
            )
            true
        }
    }

    /** Ends the Focus session, restoring parked targets and clearing overrides. */
    fun endFocusSession(): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        if (!current.focusSessionActive) {
            false
        } else {
            var log = current.breakGlassLog
            current.pendingBreakGlass?.let { pending ->
                log = appendFocusBlockerLog(
                    log,
                    FocusBreakGlassLogEntry(
                        timestampMs = now,
                        target = pending.target,
                        targetKind = pending.targetKind,
                        reason = pending.reason,
                        outcome = FocusBreakGlassLogOutcome.CANCELLED,
                        waitedMs = (now - pending.requestedAtMs).coerceAtLeast(0L),
                    ),
                )
            }
            current.activeOverride?.let { pass ->
                if (pass.isActiveAt(now)) {
                    log = appendFocusBlockerLog(
                        log,
                        FocusBreakGlassLogEntry(
                            timestampMs = now,
                            target = pass.target,
                            targetKind = pass.targetKind,
                            reason = pass.reason,
                            outcome = FocusBreakGlassLogOutcome.SESSION_ENDED,
                            waitedMs = (now - pass.grantedAtMs).coerceAtLeast(0L),
                        ),
                    )
                }
            }
            _state.value = current.copy(
                focusSessionActive = false,
                focusSessionLabel = null,
                parkedTargets = emptyList(),
                pendingBreakGlass = null,
                activeOverride = null,
                breakGlassLog = log,
                updatedAtMs = now,
            )
            true
        }
    }

    /** Forces expiry synchronization with the current clock. */
    fun refresh(): FocusBlockerState = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        _state.value
    }

    // ── Configuration ────────────────────────────────────────────────────────

    /** Replaces the configuration, preserving shield enabled state and stats. */
    fun updateConfig(newConfig: FocusBlockerConfig): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        config = newConfig.normalized()
        val current = _state.value
        _state.value = current.copy(
            strictness = config.strictness,
            updatedAtMs = now,
        )
        true
    }

    /** Changes strictness immediately. */
    fun setStrictness(strictness: FocusBlockerStrictness): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        config = config.copy(strictness = strictness)
        val current = _state.value
        _state.value = current.copy(strictness = strictness, updatedAtMs = now)
        true
    }

    /**
     * Enables or disables the shield. Disabling lifts parked targets and
     * cancels pending/active break-glass overrides. Returns false if unchanged.
     */
    fun setShieldEnabled(enabled: Boolean): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        if (current.shieldEnabled == enabled) {
            return@synchronized false
        }
        var log = current.breakGlassLog
        current.pendingBreakGlass?.let { pending ->
            log = appendFocusBlockerLog(
                log,
                FocusBreakGlassLogEntry(
                    timestampMs = now,
                    target = pending.target,
                    targetKind = pending.targetKind,
                    reason = pending.reason,
                    outcome = FocusBreakGlassLogOutcome.CANCELLED,
                    waitedMs = (now - pending.requestedAtMs).coerceAtLeast(0L),
                ),
            )
        }
        current.activeOverride?.let { pass ->
            if (pass.isActiveAt(now)) {
                log = appendFocusBlockerLog(
                    log,
                    FocusBreakGlassLogEntry(
                        timestampMs = now,
                        target = pass.target,
                        targetKind = pass.targetKind,
                        reason = pass.reason,
                        outcome = FocusBreakGlassLogOutcome.REVOKED,
                        waitedMs = (now - pass.grantedAtMs).coerceAtLeast(0L),
                    ),
                )
            }
        }
        _state.value = current.copy(
            shieldEnabled = enabled,
            parkedTargets = if (enabled) current.parkedTargets else emptyList(),
            pendingBreakGlass = null,
            activeOverride = null,
            breakGlassLog = log,
            updatedAtMs = now,
        )
        true
    }

    /** Adds a normalized distraction rule. Returns false if blank or duplicate. */
    fun addRule(rule: FocusBlockerRule): Boolean = synchronized(lock) {
        val normalized = rule.normalized()
        if (normalized.pattern.isEmpty()) return@synchronized false
        if (config.rules.any { it.kind == normalized.kind && it.pattern == normalized.pattern }) {
            return@synchronized false
        }
        config = config.copy(rules = config.rules + normalized)
        true
    }

    /** Removes a rule by pattern + kind. Returns false if not present. */
    fun removeRule(
        pattern: String,
        kind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
    ): Boolean = synchronized(lock) {
        val normalizedPattern = normalizeFocusBlockerTarget(pattern, kind)
        if (normalizedPattern.isEmpty()) return@synchronized false
        val next = config.rules.filterNot { it.kind == kind && it.pattern == normalizedPattern }
        if (next.size == config.rules.size) {
            false
        } else {
            config = config.copy(rules = next)
            true
        }
    }

    /** Replaces all distraction rules (normalized + deduplicated). */
    fun setRules(rules: List<FocusBlockerRule>): Boolean = synchronized(lock) {
        config = config.copy(rules = rules).normalized()
        true
    }

    /** Clears all distraction rules. */
    fun clearRules(): Boolean = setRules(emptyList())

    /** Adds a normalized allowlist entry. Returns false if blank or duplicate. */
    fun addAllowlistEntry(entry: FocusAllowlistEntry): Boolean = synchronized(lock) {
        val normalized = entry.normalized()
        if (normalized.pattern.isEmpty()) return@synchronized false
        val duplicate = config.allowlist.any {
            it.kind == normalized.kind &&
                it.pattern == normalized.pattern &&
                it.urgentOnly == normalized.urgentOnly
        }
        if (duplicate) {
            false
        } else {
            config = config.copy(allowlist = config.allowlist + normalized)
            true
        }
    }

    /** Removes an allowlist entry. Returns false if not present. */
    fun removeAllowlistEntry(
        kind: FocusAllowlistKind,
        pattern: String,
        urgentOnly: Boolean? = null,
    ): Boolean = synchronized(lock) {
        val normalizedPattern = when (kind) {
            FocusAllowlistKind.APP -> normalizeFocusBlockerPackage(pattern)
            FocusAllowlistKind.DOMAIN -> normalizeFocusBlockerDomainPattern(pattern)
            FocusAllowlistKind.URGENT_CONTACT -> pattern.trim().lowercase()
        }
        if (normalizedPattern.isEmpty()) return@synchronized false
        val next = config.allowlist.filterNot {
            it.kind == kind &&
                it.pattern == normalizedPattern &&
                (urgentOnly == null || it.urgentOnly == urgentOnly)
        }
        if (next.size == config.allowlist.size) {
            false
        } else {
            config = config.copy(allowlist = next)
            true
        }
    }

    // ── Access evaluation ────────────────────────────────────────────────────

    /** Evaluates an access attempt against the active shield. */
    fun evaluateAccess(request: FocusBlockerAccessRequest): FocusBlockerDecision = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        val target = normalizeFocusBlockerTarget(request.target, request.targetKind)

        if (!current.focusSessionActive || !current.shieldEnabled) {
            return@synchronized FocusBlockerDecision(
                action = FocusBlockerAction.ALLOWED,
                allowed = true,
                target = target,
                targetKind = request.targetKind,
                strictness = config.strictness,
                timestampMs = now,
            )
        }

        val normalizedRequest = request.copy(target = target)
        val allowEntry = config.allowlist.firstOrNull { it.matches(normalizedRequest) }
        if (allowEntry != null) {
            return@synchronized FocusBlockerDecision(
                action = FocusBlockerAction.ALLOWED,
                allowed = true,
                target = target,
                targetKind = request.targetKind,
                strictness = config.strictness,
                allowlistEntry = allowEntry,
                timestampMs = now,
            )
        }

        val pass = current.activeOverride
        if (pass != null && pass.isActiveAt(now) && pass.target == target && pass.targetKind == request.targetKind) {
            return@synchronized FocusBlockerDecision(
                action = FocusBlockerAction.OVERRIDE,
                allowed = true,
                target = target,
                targetKind = request.targetKind,
                strictness = config.strictness,
                rule = findMatchingRule(target, request.targetKind),
                override = pass,
                timestampMs = now,
            )
        }

        val rule = findMatchingRule(target, request.targetKind)
        if (rule == null) {
            return@synchronized FocusBlockerDecision(
                action = FocusBlockerAction.ALLOWED,
                allowed = true,
                target = target,
                targetKind = request.targetKind,
                strictness = config.strictness,
                timestampMs = now,
            )
        }

        val strictness = config.strictness
        val action = when (strictness) {
            FocusBlockerStrictness.GENTLE_NUDGE -> FocusBlockerAction.NUDGED
            FocusBlockerStrictness.AUTO_PARK -> FocusBlockerAction.PARKED
            FocusBlockerStrictness.HARD_BLOCK -> FocusBlockerAction.BLOCKED
        }
        val allowed = action == FocusBlockerAction.NUDGED
        val nextStats = FocusBlockerStats.compute(
            blockedAttempts = current.stats.blockedAttempts + 1,
            overridesUsed = current.stats.overridesUsed,
        )
        val event = FocusBlockerEvent(
            timestampMs = now,
            target = target,
            targetKind = request.targetKind,
            action = action,
            rulePattern = rule.pattern,
            strictness = strictness,
        )
        val nextParked = if (action == FocusBlockerAction.PARKED && target !in current.parkedTargets) {
            current.parkedTargets + target
        } else {
            current.parkedTargets
        }
        _state.value = current.copy(
            parkedTargets = nextParked,
            stats = nextStats,
            recentEvents = appendFocusBlockerEvent(current.recentEvents, event),
            updatedAtMs = now,
        )
        FocusBlockerDecision(
            action = action,
            allowed = allowed,
            target = target,
            targetKind = request.targetKind,
            strictness = strictness,
            rule = rule,
            nudgeMessage = if (action == FocusBlockerAction.NUDGED) config.nudgeMessage else null,
            timestampMs = now,
        )
    }

    /** Convenience overload for evaluating a raw target. */
    fun evaluateAccess(
        target: String,
        targetKind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
        contactId: String? = null,
        isUrgent: Boolean = false,
    ): FocusBlockerDecision = evaluateAccess(
        FocusBlockerAccessRequest(
            target = target,
            targetKind = targetKind,
            contactId = contactId,
            isUrgent = isUrgent,
        ),
    )

    /** First rule matching a target, if any (ignores shield/session state). */
    fun matchingRule(
        target: String,
        targetKind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
    ): FocusBlockerRule? = synchronized(lock) {
        val normalized = normalizeFocusBlockerTarget(target, targetKind)
        findMatchingRule(normalized, targetKind)
    }

    /** First allowlist entry matching an access request, if any. */
    fun matchingAllowlistEntry(request: FocusBlockerAccessRequest): FocusAllowlistEntry? =
        synchronized(lock) {
            val normalized = request.copy(
                target = normalizeFocusBlockerTarget(request.target, request.targetKind),
            )
            config.allowlist.firstOrNull { it.matches(normalized) }
        }

    /** Returns true when [target] matches a configured distraction rule. */
    fun isDistractingTarget(
        target: String,
        targetKind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
    ): Boolean = matchingRule(target, targetKind) != null

    // ── Parked targets ───────────────────────────────────────────────────────

    /** Restores one parked target. Returns false if it was not parked. */
    fun restoreParkedTarget(
        target: String,
        targetKind: FocusBlockerTargetKind? = null,
    ): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val normalized = if (targetKind != null) {
            normalizeFocusBlockerTarget(target, targetKind)
        } else {
            target.trim().lowercase()
        }
        if (normalized.isEmpty() || normalized !in current.parkedTargets) {
            return@synchronized false
        }
        val resolvedKind = targetKind
            ?: config.rules.firstOrNull { it.matches(normalized) }?.kind
            ?: FocusBlockerTargetKind.APP
        val event = FocusBlockerEvent(
            timestampMs = now,
            target = normalized,
            targetKind = resolvedKind,
            action = FocusBlockerAction.RESTORED,
            rulePattern = config.rules.firstOrNull {
                it.kind == resolvedKind && it.matches(normalized)
            }?.pattern,
            strictness = config.strictness,
        )
        _state.value = current.copy(
            parkedTargets = current.parkedTargets - normalized,
            recentEvents = appendFocusBlockerEvent(current.recentEvents, event),
            updatedAtMs = now,
        )
        true
    }

    /** Restores every parked target and returns the restored targets. */
    fun restoreAllParked(): List<String> = synchronized(lock) {
        val current = _state.value
        if (current.parkedTargets.isEmpty()) {
            return@synchronized emptyList()
        }
        val restored = current.parkedTargets
        val now = clock()
        _state.value = current.copy(
            parkedTargets = emptyList(),
            updatedAtMs = now,
        )
        restored
    }

    // ── Break-glass override ─────────────────────────────────────────────────

    /**
     * Logs an intentional break-glass request with a mandatory reason. The
     * request becomes confirmable after [FocusBlockerConfig.breakGlassCooldownMs]
     * (15 seconds by default).
     */
    fun requestBreakGlass(
        target: String,
        reason: String,
        targetKind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
    ): FocusBreakGlassResult = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        val normalizedTarget = normalizeFocusBlockerTarget(target, targetKind)
        val trimmedReason = reason.trim()

        if (!current.focusSessionActive) {
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.REJECTED_NOT_IN_FOCUS,
                message = "No active focus session",
            )
        }
        if (!current.shieldEnabled) {
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.REJECTED_SHIELD_DISABLED,
                message = "Focus shield is disabled",
            )
        }
        if (trimmedReason.isEmpty()) {
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.REJECTED_REASON_REQUIRED,
                message = "A reason is required for break-glass access",
            )
        }

        val existingPass = current.activeOverride
        if (existingPass != null && existingPass.isActiveAt(now)) {
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.ALREADY_ACTIVE,
                pass = existingPass,
                message = "A break-glass override is already active",
            )
        }

        val requestForAllowlist = FocusBlockerAccessRequest(
            target = normalizedTarget,
            targetKind = targetKind,
        )
        val allowlisted = config.allowlist.any { it.matches(requestForAllowlist) }
        if (normalizedTarget.isEmpty() ||
            findMatchingRule(normalizedTarget, targetKind) == null ||
            allowlisted
        ) {
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.REJECTED_NOT_SHIELDED,
                message = "Target is not blocked by an active rule",
            )
        }

        val pending = current.pendingBreakGlass
        if (pending != null) {
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.ALREADY_PENDING,
                request = pending,
                remainingCooldownMs = pending.remainingCooldownMs(now),
                message = "A break-glass request is already pending",
            )
        }

        val request = FocusBreakGlassRequest(
            target = normalizedTarget,
            targetKind = targetKind,
            reason = trimmedReason,
            requestedAtMs = now,
            readyAtMs = now + config.breakGlassCooldownMs,
        )
        val logEntry = FocusBreakGlassLogEntry(
            timestampMs = now,
            target = normalizedTarget,
            targetKind = targetKind,
            reason = trimmedReason,
            outcome = FocusBreakGlassLogOutcome.REQUESTED,
            waitedMs = 0L,
        )
        _state.value = current.copy(
            pendingBreakGlass = request,
            breakGlassLog = appendFocusBlockerLog(current.breakGlassLog, logEntry),
            updatedAtMs = now,
        )
        FocusBreakGlassResult(
            status = FocusBreakGlassStatus.PENDING,
            request = request,
            remainingCooldownMs = config.breakGlassCooldownMs,
            message = "Break-glass request logged; wait for cooldown before confirming",
        )
    }

    /**
     * Confirms the pending break-glass request once its cooldown has elapsed.
     * Grants a time-limited pass, increments `overridesUsed` and logs the grant.
     */
    fun confirmBreakGlass(): FocusBreakGlassResult = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        val pending = current.pendingBreakGlass ?: return@synchronized FocusBreakGlassResult(
            status = FocusBreakGlassStatus.NO_PENDING_REQUEST,
            message = "No pending break-glass request",
        )
        if (!current.focusSessionActive) {
            _state.value = current.copy(
                pendingBreakGlass = null,
                updatedAtMs = now,
            )
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.REJECTED_NOT_IN_FOCUS,
                request = pending,
                message = "No active focus session",
            )
        }
        if (now < pending.readyAtMs) {
            return@synchronized FocusBreakGlassResult(
                status = FocusBreakGlassStatus.COOLDOWN_NOT_ELAPSED,
                request = pending,
                remainingCooldownMs = pending.readyAtMs - now,
                message = "Break-glass cooldown still active",
            )
        }

        val pass = FocusBreakGlassPass(
            target = pending.target,
            targetKind = pending.targetKind,
            reason = pending.reason,
            requestedAtMs = pending.requestedAtMs,
            grantedAtMs = now,
            expiresAtMs = now + config.overridePassDurationMs,
        )
        val nextStats = FocusBlockerStats.compute(
            blockedAttempts = current.stats.blockedAttempts,
            overridesUsed = current.stats.overridesUsed + 1,
        )
        val logEntry = FocusBreakGlassLogEntry(
            timestampMs = now,
            target = pending.target,
            targetKind = pending.targetKind,
            reason = pending.reason,
            outcome = FocusBreakGlassLogOutcome.GRANTED,
            waitedMs = (now - pending.requestedAtMs).coerceAtLeast(0L),
        )
        _state.value = current.copy(
            pendingBreakGlass = null,
            activeOverride = pass,
            stats = nextStats,
            breakGlassLog = appendFocusBlockerLog(current.breakGlassLog, logEntry),
            updatedAtMs = now,
        )
        FocusBreakGlassResult(
            status = FocusBreakGlassStatus.GRANTED,
            request = pending,
            pass = pass,
            message = "Break-glass override granted",
        )
    }

    /** Cancels a pending break-glass request, logging the cancellation. */
    fun cancelPendingBreakGlass(): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        val pending = current.pendingBreakGlass ?: return@synchronized false
        val logEntry = FocusBreakGlassLogEntry(
            timestampMs = now,
            target = pending.target,
            targetKind = pending.targetKind,
            reason = pending.reason,
            outcome = FocusBreakGlassLogOutcome.CANCELLED,
            waitedMs = (now - pending.requestedAtMs).coerceAtLeast(0L),
        )
        _state.value = current.copy(
            pendingBreakGlass = null,
            breakGlassLog = appendFocusBlockerLog(current.breakGlassLog, logEntry),
            updatedAtMs = now,
        )
        true
    }

    /** Revokes the active override pass, logging the revocation. */
    fun revokeActiveOverride(): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        val pass = current.activeOverride ?: return@synchronized false
        val logEntry = FocusBreakGlassLogEntry(
            timestampMs = now,
            target = pass.target,
            targetKind = pass.targetKind,
            reason = pass.reason,
            outcome = FocusBreakGlassLogOutcome.REVOKED,
            waitedMs = (now - pass.grantedAtMs).coerceAtLeast(0L),
        )
        _state.value = current.copy(
            activeOverride = null,
            breakGlassLog = appendFocusBlockerLog(current.breakGlassLog, logEntry),
            updatedAtMs = now,
        )
        true
    }

    /** Milliseconds remaining until the pending request can be confirmed. */
    fun remainingBreakGlassCooldownMs(): Long = synchronized(lock) {
        val now = clock()
        val pending = _state.value.pendingBreakGlass ?: return@synchronized 0L
        pending.remainingCooldownMs(now)
    }

    /** True when a non-expired override pass exists for [target]. */
    fun hasActiveOverride(
        target: String,
        targetKind: FocusBlockerTargetKind = FocusBlockerTargetKind.APP,
    ): Boolean = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val pass = _state.value.activeOverride ?: return@synchronized false
        val normalized = normalizeFocusBlockerTarget(target, targetKind)
        pass.target == normalized && pass.targetKind == targetKind && pass.isActiveAt(now)
    }

    // ── Spatial overlay ──────────────────────────────────────────────────────

    /** Builds the current spatial shield overlay description for the XR host. */
    fun spatialOverlay(): FocusBlockerSpatialOverlay = synchronized(lock) {
        val now = clock()
        syncExpiry(now)
        val current = _state.value
        val active = current.isShieldActive
        val pass = current.activeOverride?.takeIf { it.isActiveAt(now) }
        val pending = current.pendingBreakGlass
        val parkedCount = current.parkedTargets.size
        val status = when {
            !current.focusSessionActive -> "Focus shield idle"
            !current.shieldEnabled -> "Shield paused"
            pass != null -> "Break-glass override active until ${pass.expiresAtMs}"
            pending != null -> if (now < pending.readyAtMs) {
                "Break-glass cooling down (${pending.readyAtMs - now} ms)"
            } else {
                "Break-glass ready to confirm"
            }

            parkedCount > 0 ->
                "${config.strictness.label}: $parkedCount parked · ${current.stats.blockedAttempts} intercepted"

            else ->
                "${config.strictness.label}: shield active · ${current.stats.blockedAttempts} intercepted"
        }
        FocusBlockerSpatialOverlay(
            visible = active,
            placement = config.shieldPlacement,
            anchorLabel = config.shieldAnchorLabel,
            radiusMeters = config.shieldRadiusMeters,
            strictness = config.strictness,
            statusMessage = status,
            parkedTargetCount = parkedCount,
            overrideActive = pass != null,
            pendingBreakGlass = pending != null,
            blockedAttempts = current.stats.blockedAttempts,
        )
    }

    // ── Persistence ──────────────────────────────────────────────────────────

    /** Serializes [FocusBlockerStats] as JSON. */
    fun exportStatsJson(): String = synchronized(lock) {
        statsJson.encodeToString(_state.value.stats)
    }

    /** Imports sanitized [FocusBlockerStats] from JSON. */
    fun importStatsJson(raw: String): Boolean = synchronized(lock) {
        if (raw.isBlank()) return@synchronized false
        val parsed = try {
            statsJson.decodeFromString<FocusBlockerStats>(raw)
        } catch (_: Exception) {
            null
        } ?: return@synchronized false
        val now = clock()
        val current = _state.value
        _state.value = current.copy(
            stats = parsed.normalized(),
            updatedAtMs = now,
        )
        true
    }

    /** Resets telemetry to its initial values. */
    fun resetStats(): FocusBlockerStats = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val fresh = FocusBlockerStats()
        _state.value = current.copy(stats = fresh, updatedAtMs = now)
        fresh
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    private fun findMatchingRule(
        normalizedTarget: String,
        targetKind: FocusBlockerTargetKind,
    ): FocusBlockerRule? = config.rules.firstOrNull {
        it.kind == targetKind && it.matches(normalizedTarget)
    }

    private fun syncExpiry(nowMs: Long) {
        val current = _state.value
        val pass = current.activeOverride ?: return
        if (nowMs >= pass.expiresAtMs) {
            val logEntry = FocusBreakGlassLogEntry(
                timestampMs = nowMs,
                target = pass.target,
                targetKind = pass.targetKind,
                reason = pass.reason,
                outcome = FocusBreakGlassLogOutcome.EXPIRED,
                waitedMs = (pass.expiresAtMs - pass.grantedAtMs).coerceAtLeast(0L),
            )
            _state.value = current.copy(
                activeOverride = null,
                breakGlassLog = appendFocusBlockerLog(current.breakGlassLog, logEntry),
                updatedAtMs = nowMs,
            )
        }
    }

    private companion object {
        val statsJson: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

// ── Normalization + matching helpers ────────────────────────────────────────

internal fun normalizeFocusBlockerPackage(raw: String): String =
    raw.trim().lowercase()

internal fun normalizeFocusBlockerDomainHost(raw: String): String {
    var value = raw.trim().lowercase()
    if (value.isEmpty()) return ""
    val schemeIndex = value.indexOf("://")
    if (schemeIndex >= 0) {
        value = value.substring(schemeIndex + 3)
    }
    val atIndex = value.indexOf('@')
    if (atIndex >= 0) {
        value = value.substring(atIndex + 1)
    }
    val cutIndex = value.indexOfFirst { it == '/' || it == '?' || it == '#' }
    if (cutIndex >= 0) {
        value = value.substring(0, cutIndex)
    }
    if (value.startsWith("[")) {
        val endBracket = value.indexOf(']')
        if (endBracket >= 0) {
            value = value.substring(0, endBracket + 1)
        }
    } else {
        val colonIndex = value.indexOf(':')
        if (colonIndex >= 0) {
            value = value.substring(0, colonIndex)
        }
    }
    return value.trim().trimEnd('.')
}

internal fun normalizeFocusBlockerDomainPattern(raw: String): String {
    val trimmed = raw.trim().lowercase()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("*.")) {
        val suffix = normalizeFocusBlockerDomainHost(trimmed.removePrefix("*."))
        return if (suffix.isEmpty()) "" else "*.$suffix"
    }
    return normalizeFocusBlockerDomainHost(trimmed)
}

internal fun normalizeFocusBlockerTarget(
    raw: String,
    targetKind: FocusBlockerTargetKind,
): String = when (targetKind) {
    FocusBlockerTargetKind.APP -> normalizeFocusBlockerPackage(raw)
    FocusBlockerTargetKind.DOMAIN -> normalizeFocusBlockerDomainHost(raw)
}

internal fun focusBlockerDomainMatches(pattern: String, rawTarget: String): Boolean {
    val normalizedPattern = normalizeFocusBlockerDomainPattern(pattern)
    val target = normalizeFocusBlockerDomainHost(rawTarget)
    if (normalizedPattern.isEmpty() || target.isEmpty()) return false
    return if (normalizedPattern.startsWith("*.")) {
        val suffix = normalizedPattern.removePrefix("*.")
        suffix.isNotEmpty() &&
            target.length > suffix.length + 1 &&
            target.endsWith(".$suffix")
    } else {
        target == normalizedPattern
    }
}

private fun appendFocusBlockerEvent(
    list: List<FocusBlockerEvent>,
    event: FocusBlockerEvent,
): List<FocusBlockerEvent> = (list + event).takeLast(FOCUS_BLOCKER_MAX_EVENTS)

private fun appendFocusBlockerLog(
    list: List<FocusBreakGlassLogEntry>,
    entry: FocusBreakGlassLogEntry,
): List<FocusBreakGlassLogEntry> = (list + entry).takeLast(FOCUS_BLOCKER_MAX_LOG_ENTRIES)
