package com.bloodaura.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Role of an XREAL Aura profile.
 *
 * [GUEST_DEMO] is a locked-down "hand the glasses to a friend for five minutes"
 * profile: it never sees the owner's OpenAI subscription token, private browser
 * tabs, notifications, clipboard, SSH keys or GitHub sessions.
 */
@Serializable
enum class UserProfileRole { OWNER, FAMILY_MEMBER, GUEST_DEMO }

/**
 * Persistent per-user configuration for the Aura headset. Spatial ergonomics
 * (IPD), voice and language preferences travel with the profile so switching
 * users does not disturb the owner's calibrated setup.
 */
@Serializable
data class AuraUserProfile(
    val userId: String,
    val displayName: String,
    val role: UserProfileRole,
    val preferredIpdMm: Float = 63.5f,
    val preferredVoiceId: String = "aura-default",
    val preferredLanguage: String = "en-US",
    val biometricEnrolled: Boolean = false,
    val autoLockTimeoutSec: Int = 60,
    val createdAtMs: Long = 0L,
) {
    val isGuest: Boolean get() = role == UserProfileRole.GUEST_DEMO
    val isOwner: Boolean get() = role == UserProfileRole.OWNER

    companion object {
        const val DEFAULT_OWNER_ID: String = "owner"
        const val DEFAULT_GUEST_ID: String = "guest-demo"
        const val DEFAULT_FAMILY_ID: String = "family"
        const val DEFAULT_IPD_MM: Float = 63.5f
        const val DEFAULT_AUTO_LOCK_TIMEOUT_SEC: Int = 60
        const val GUEST_AUTO_LOCK_TIMEOUT_SEC: Int = 120
    }
}

/** Capabilities that the guest sandbox can revoke from [GUEST_DEMO]. */
@Serializable
enum class SandboxCapability {
    OPENAI_SUBSCRIPTION_TOKEN,
    PRIVATE_BROWSER_TABS,
    NOTIFICATIONS,
    CLIPBOARD,
    SSH_KEYS,
    GITHUB_SESSIONS,
}

/** Snapshot of the isolation policy currently enforced for the active role. */
@Serializable
data class SandboxPolicyState(
    val restricted: Boolean = false,
    val allowedApps: Set<String> = emptySet(),
    val blockedCapabilities: Set<SandboxCapability> = emptySet(),
)

/**
 * Guest Demo sandbox policy.
 *
 * When the active profile is [UserProfileRole.GUEST_DEMO]:
 *  - OpenAI subscription token access is blocked.
 *  - Private browser tabs, notifications, clipboard, SSH sessions and GitHub
 *    accounts are hidden / denied.
 *  - Only the guest app allowlist is launchable: Blood XR 9 Worlds, IMAX Demo
 *    and YouTube.
 *
 * Owner and family profiles are unrestricted.
 */
class GuestSandboxPolicy(
    private val allowedApps: Set<String> = DEFAULT_ALLOWED_APPS,
) {
    init {
        require(allowedApps.isNotEmpty()) { "Guest allowlist must not be empty" }
    }

    /** Returns true when the role is sandboxed. */
    fun isGuest(role: UserProfileRole): Boolean = role == UserProfileRole.GUEST_DEMO

    fun allowsOpenAiSubscription(role: UserProfileRole): Boolean = !isGuest(role)

    fun allowsPrivateBrowserTabs(role: UserProfileRole): Boolean = !isGuest(role)

    fun allowsNotifications(role: UserProfileRole): Boolean = !isGuest(role)

    fun allowsClipboard(role: UserProfileRole): Boolean = !isGuest(role)

    fun allowsSsh(role: UserProfileRole): Boolean = !isGuest(role)

    fun allowsGitHub(role: UserProfileRole): Boolean = !isGuest(role)

    /** Whether [capability] may be used by [role]. */
    fun canAccess(role: UserProfileRole, capability: SandboxCapability): Boolean =
        !isGuest(role) || capability !in GUEST_BLOCKED_CAPABILITIES

    /** Whether [appId] may be launched by [role]. */
    fun isAppAllowed(role: UserProfileRole, appId: String): Boolean {
        if (!isGuest(role)) return true
        return appId in allowedApps
    }

    /**
     * Filters [installedApps] down to what [role] may see in the launcher.
     * Preserves the caller's ordering and removes duplicates.
     */
    fun allowedAppsFor(
        role: UserProfileRole,
        installedApps: Collection<String> = allowedApps,
    ): List<String> {
        val distinct = installedApps.distinct()
        return if (isGuest(role)) distinct.filter { it in allowedApps } else distinct
    }

    /** The complete guest allowlist (never empty). */
    fun guestAllowedApps(): Set<String> = allowedApps

    /** The set of capabilities revoked from guest profiles. */
    fun blockedCapabilities(role: UserProfileRole): Set<SandboxCapability> =
        if (isGuest(role)) GUEST_BLOCKED_CAPABILITIES else emptySet()

    /** Materializes the policy snapshot for a given role. */
    fun stateFor(role: UserProfileRole): SandboxPolicyState =
        if (isGuest(role)) {
            SandboxPolicyState(
                restricted = true,
                allowedApps = allowedApps,
                blockedCapabilities = GUEST_BLOCKED_CAPABILITIES,
            )
        } else {
            SandboxPolicyState(restricted = false)
        }

    companion object {
        const val APP_BLOOD_XR_9_WORLDS: String = "blood_xr_9_worlds"
        const val APP_IMAX_DEMO: String = "imax_demo"
        const val APP_YOUTUBE: String = "youtube"

        val DEFAULT_ALLOWED_APPS: Set<String> = linkedSetOf(
            APP_BLOOD_XR_9_WORLDS,
            APP_IMAX_DEMO,
            APP_YOUTUBE,
        )

        val GUEST_BLOCKED_CAPABILITIES: Set<SandboxCapability> = linkedSetOf(
            SandboxCapability.OPENAI_SUBSCRIPTION_TOKEN,
            SandboxCapability.PRIVATE_BROWSER_TABS,
            SandboxCapability.NOTIFICATIONS,
            SandboxCapability.CLIPBOARD,
            SandboxCapability.SSH_KEYS,
            SandboxCapability.GITHUB_SESSIONS,
        )
    }
}

/**
 * Data accumulated during a single guest demo session. Every field is wiped
 * when the glasses are removed (DoF sensor reports headset-off) or the owner
 * unlocks the headset.
 */
@Serializable
data class GuestSessionState(
    val guestUserId: String,
    val startedAtMs: Long,
    val browserTabs: List<String> = emptyList(),
    val notifications: List<String> = emptyList(),
    val clipboardItems: List<String> = emptyList(),
    val sshSessions: List<String> = emptyList(),
    val githubAccounts: List<String> = emptyList(),
    val openApps: Set<String> = emptySet(),
    val openAiTokenSessionActive: Boolean = false,
) {
    val isEmpty: Boolean
        get() = browserTabs.isEmpty() &&
            notifications.isEmpty() &&
            clipboardItems.isEmpty() &&
            sshSessions.isEmpty() &&
            githubAccounts.isEmpty() &&
            openApps.isEmpty() &&
            !openAiTokenSessionActive
}

/** Lock state machine states for the Compute Puck fingerprint / PIN gate. */
@Serializable
enum class BiometricLockState {
    UNLOCKED,
    LOCKED,
    BIOMETRIC_PENDING,
    LOCKOUT_COOLDOWN,
}

/** Reason the vault last locked. */
@Serializable
enum class LockReason {
    MANUAL,
    GLASSES_REMOVED,
    PUCK_POWER_BUTTON,
    AUTO_LOCK_TIMEOUT,
}

/** Result reported back by an Android BiometricPrompt wrapper. */
enum class BiometricAuthOutcome {
    AUTHENTICATED,
    FAILED,
    CANCELED,
    UNAVAILABLE,
}

/** Parameters handed to [BiometricAuthenticator] when asking for a fingerprint. */
data class BiometricAuthRequest(
    val profileId: String,
    val profileRole: UserProfileRole,
    val requireStrongBiometric: Boolean = true,
)

/**
 * Thin seam over Android's `BiometricPrompt` (or a fake in unit tests).
 * Production wiring launches `BiometricPrompt` on the host Activity owned by
 * the Compute Puck and invokes [onResult] with the terminal outcome.
 */
fun interface BiometricAuthenticator {
    fun authenticate(request: BiometricAuthRequest, onResult: (BiometricAuthOutcome) -> Unit)
}

/**
 * Salted, constant-time SHA-256 PIN hashing helpers.
 *
 * PINs are never stored in plaintext. A random per-PIN salt is generated,
 * hashed together with the PIN using SHA-256, and compared using a
 * constant-time byte-wise XOR accumulator (no early exit).
 */
object PinHashing {
    const val ALGORITHM: String = "SHA-256"
    const val SALT_BYTES: Int = 16

    /** Derives the SHA-256 digest of `salt || pinUtf8`. */
    fun deriveHash(pin: String, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance(ALGORITHM)
        digest.update(salt)
        digest.update(pin.toByteArray(Charsets.UTF_8))
        return digest.digest()
    }

    /**
     * Length-independent constant-time comparison. Runs over `max(a.size,
     * b.size)` bytes and folds every mismatch into [diff], so timing does not
     * reveal the first differing byte or the expected length.
     */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        var diff = a.size xor b.size
        val max = maxOf(a.size, b.size)
        for (i in 0 until max) {
            val x = if (i < a.size) a[i].toInt() else 0
            val y = if (i < b.size) b[i].toInt() else 0
            diff = diff or (x xor y)
        }
        return diff == 0
    }

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(HEX_CHARS[(b.toInt() ushr 4) and 0x0F])
            sb.append(HEX_CHARS[b.toInt() and 0x0F])
        }
        return sb.toString()
    }

    fun fromHex(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private const val HEX_CHARS = "0123456789abcdef"
}

/** Stored verifier material for a PIN. Contains no plaintext PIN. */
@Serializable
data class PinCredential(
    val algorithm: String = PinHashing.ALGORITHM,
    val saltHex: String,
    val hashHex: String,
) {
    fun saltBytes(): ByteArray = PinHashing.fromHex(saltHex) ?: ByteArray(0)
    fun hashBytes(): ByteArray = PinHashing.fromHex(hashHex) ?: ByteArray(0)
}

/**
 * Compute Puck fingerprint + PIN lock state machine.
 *
 * State flow:
 * ```
 * UNLOCKED -> LOCKED -> BIOMETRIC_PENDING -> LOCKOUT_COOLDOWN
 *      ^          |              |                   |
 *      +----------+--------------+-------------------+
 *             successful auth / lockout expiry
 * ```
 *
 * Escalation with deterministic injected clock:
 *  - 5 consecutive failed fingerprint/PIN attempts -> 30 s lockout.
 *  - 10 consecutive failures -> 5 minute lockout.
 *  - Any successful auth resets the failure counter.
 *  - `onGlassesRemoved()` / `onPuckPowerButtonTap()` lock immediately.
 *
 * PINs are verified with [PinHashing] in constant time; only the salted
 * SHA-256 digest is retained.
 */
class BiometricLockController(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val saltSource: () -> ByteArray = {
        ByteArray(PinHashing.SALT_BYTES).also { DEFAULT_RANDOM.nextBytes(it) }
    },
    initialState: BiometricLockState = BiometricLockState.LOCKED,
) {
    private var credential: PinCredential? = null
    private var failedAttempts: Int = 0
    private var lockoutUntilMs: Long? = null

    private val _state = MutableStateFlow(normalizeInitialState(initialState))
    val state: StateFlow<BiometricLockState> = _state

    /** Number of consecutive failed auth attempts since the last success. */
    val failedAttemptCount: Int
        @Synchronized get() = failedAttempts

    /** True when a PIN verifier has been enrolled. */
    val hasPin: Boolean
        @Synchronized get() = credential != null

    /** Current stored verifier material, or null if no PIN is set. */
    val pinCredential: PinCredential?
        @Synchronized get() = credential

    /**
     * Enrolls or replaces the PIN. Accepts 4-8 ASCII digits. Returns false for
     * any other input. Never stores the plaintext PIN.
     */
    @Synchronized
    fun setPin(pin: String): Boolean {
        if (!isValidPinFormat(pin)) return false
        val salt = saltSource().copyOf()
        if (salt.isEmpty()) return false
        val hash = PinHashing.deriveHash(pin, salt)
        credential = PinCredential(
            algorithm = PinHashing.ALGORITHM,
            saltHex = PinHashing.toHex(salt),
            hashHex = PinHashing.toHex(hash),
        )
        return true
    }

    @Synchronized
    fun clearPin() {
        credential = null
    }

    /**
     * Pure constant-time PIN verification against the stored salted hash.
     * Does not mutate lock state or attempt counters.
     */
    @Synchronized
    fun verifyPin(pin: String): Boolean {
        val stored = credential ?: return false
        val salt = stored.saltBytes()
        val expected = stored.hashBytes()
        if (salt.isEmpty() || expected.isEmpty()) return false
        val candidate = PinHashing.deriveHash(pin, salt)
        return PinHashing.constantTimeEquals(candidate, expected)
    }

    /**
     * Submits a PIN through the lock state machine.
     *
     * - While an active lockout cooldown is running the attempt is ignored
     *   (returns false) and does not increment the failure counter.
     * - A successful PIN transitions to UNLOCKED and resets failures.
     * - A failed PIN increments failures and may enter LOCKOUT_COOLDOWN.
     * - When already UNLOCKED the PIN is verified without affecting lockout.
     */
    @Synchronized
    fun submitPin(pin: String): Boolean {
        refresh()
        val current = _state.value
        if (current == BiometricLockState.LOCKOUT_COOLDOWN) return false
        if (current == BiometricLockState.UNLOCKED) return verifyPin(pin)
        if (credential == null) return false
        val matches = verifyPin(pin)
        if (matches) {
            resetAttempts()
            _state.value = BiometricLockState.UNLOCKED
        } else {
            registerFailure()
        }
        return matches
    }

    /**
     * Begins a fingerprint prompt. Only allowed from LOCKED (after an expired
     * cooldown has been refreshed back to LOCKED).
     */
    @Synchronized
    fun beginBiometricAuth(): Boolean {
        refresh()
        if (_state.value != BiometricLockState.LOCKED) return false
        _state.value = BiometricLockState.BIOMETRIC_PENDING
        return true
    }

    /**
     * Completes a pending fingerprint prompt. Returns true if the result was
     * applied (state was BIOMETRIC_PENDING), false if ignored.
     */
    @Synchronized
    fun completeBiometricAuth(authenticated: Boolean): Boolean {
        if (_state.value != BiometricLockState.BIOMETRIC_PENDING) return false
        if (authenticated) {
            resetAttempts()
            _state.value = BiometricLockState.UNLOCKED
        } else {
            registerFailure()
        }
        return true
    }

    /** Cancels a pending fingerprint prompt without counting a failure. */
    @Synchronized
    fun cancelBiometricAuth(): Boolean {
        if (_state.value != BiometricLockState.BIOMETRIC_PENDING) return false
        _state.value = BiometricLockState.LOCKED
        return true
    }

    /**
     * Locks immediately (manual lock, glasses removed, or puck power tap).
     * An active lockout cooldown is preserved rather than cleared.
     */
    @Synchronized
    fun lock() {
        refresh()
        if (_state.value == BiometricLockState.LOCKOUT_COOLDOWN) return
        _state.value = BiometricLockState.LOCKED
    }

    /** DoF headset-off event: instant lock. */
    @Synchronized
    fun onGlassesRemoved() {
        lock()
    }

    /** Manual Compute Puck power-button tap: instant lock. */
    @Synchronized
    fun onPuckPowerButtonTap() {
        lock()
    }

    /**
     * Re-evaluates a lockout deadline against the injected clock. If the
     * cooldown has elapsed, transitions LOCKOUT_COOLDOWN -> LOCKED while
     * preserving the consecutive failure counter. Returns the refreshed state.
     */
    @Synchronized
    fun refresh(): BiometricLockState {
        val until = lockoutUntilMs
        if (_state.value == BiometricLockState.LOCKOUT_COOLDOWN) {
            val now = clockMs()
            if (until == null || now >= until) {
                lockoutUntilMs = null
                _state.value = BiometricLockState.LOCKED
            }
        }
        return _state.value
    }

    /** Remaining cooldown in milliseconds (0 when not in cooldown). */
    @Synchronized
    fun remainingLockoutMs(): Long {
        refresh()
        if (_state.value != BiometricLockState.LOCKOUT_COOLDOWN) return 0L
        val until = lockoutUntilMs ?: return 0L
        return (until - clockMs()).coerceAtLeast(0L)
    }

    /** Current clock reading used for deterministic lock calculations. */
    fun nowMs(): Long = clockMs()

    private fun registerFailure() {
        failedAttempts += 1
        val now = clockMs()
        when {
            failedAttempts >= LONG_LOCKOUT_THRESHOLD -> {
                lockoutUntilMs = now + LONG_LOCKOUT_MS
                _state.value = BiometricLockState.LOCKOUT_COOLDOWN
            }
            failedAttempts >= SHORT_LOCKOUT_THRESHOLD -> {
                lockoutUntilMs = now + SHORT_LOCKOUT_MS
                _state.value = BiometricLockState.LOCKOUT_COOLDOWN
            }
            else -> {
                lockoutUntilMs = null
                _state.value = BiometricLockState.LOCKED
            }
        }
    }

    private fun resetAttempts() {
        failedAttempts = 0
        lockoutUntilMs = null
    }

    private fun normalizeInitialState(initialState: BiometricLockState): BiometricLockState =
        when (initialState) {
            BiometricLockState.UNLOCKED -> BiometricLockState.UNLOCKED
            BiometricLockState.LOCKED,
            BiometricLockState.BIOMETRIC_PENDING,
            BiometricLockState.LOCKOUT_COOLDOWN
            -> BiometricLockState.LOCKED
        }

    companion object {
        const val PIN_MIN_LENGTH: Int = 4
        const val PIN_MAX_LENGTH: Int = 8
        const val SHORT_LOCKOUT_THRESHOLD: Int = 5
        const val LONG_LOCKOUT_THRESHOLD: Int = 10
        const val SHORT_LOCKOUT_MS: Long = 30_000L
        const val LONG_LOCKOUT_MS: Long = 300_000L

        private val DEFAULT_RANDOM = SecureRandom()

        fun isValidPinFormat(pin: String): Boolean {
            if (pin.length !in PIN_MIN_LENGTH..PIN_MAX_LENGTH) return false
            for (ch in pin) {
                if (ch < '0' || ch > '9') return false
            }
            return true
        }
    }
}

/** Complete observable snapshot of the multi-user biometric vault. */
@Serializable
data class BiometricVaultState(
    val activeProfile: AuraUserProfile,
    val profiles: List<AuraUserProfile>,
    val lockState: BiometricLockState = BiometricLockState.LOCKED,
    val failedAttempts: Int = 0,
    val lockoutRemainingMs: Long = 0L,
    val guestSession: GuestSessionState? = null,
    val guestWipeCount: Int = 0,
    val lastGuestWipeAtMs: Long? = null,
    val sandbox: SandboxPolicyState = SandboxPolicyState(),
    val hasPin: Boolean = false,
    val lastLockReason: LockReason? = null,
) {
    val isGuestActive: Boolean get() = activeProfile.role == UserProfileRole.GUEST_DEMO
    val isUnlocked: Boolean get() = lockState == BiometricLockState.UNLOCKED
    val isLockedOut: Boolean get() = lockState == BiometricLockState.LOCKOUT_COOLDOWN
}

/**
 * Multi-user guest mode, Compute Puck biometric gate and workspace isolation
 * vault.
 *
 * Responsibilities:
 *  - Owns the list of [AuraUserProfile]s and the active profile.
 *  - Drives [BiometricLockController] for fingerprint/PIN unlock and lockout.
 *  - Enforces [GuestSandboxPolicy] whenever a [UserProfileRole.GUEST_DEMO]
 *    profile is active: blocks OpenAI subscription tokens, hides private
 *    browser tabs / notifications / clipboard / SSH / GitHub, and restricts
 *    launching to the allowlist (Blood XR 9 Worlds, IMAX Demo, YouTube).
 *  - Auto-wipes all [GuestSessionState] when the glasses are removed or when
 *    the owner successfully unlocks the headset.
 *
 * Exposes [state] as a [StateFlow]. All state mutations are synchronized.
 */
class MultiUserBiometricVault(
    ownerProfile: AuraUserProfile,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val lockController: BiometricLockController = BiometricLockController(clockMs = clockMs),
    private val authenticator: BiometricAuthenticator? = null,
    private val sandboxPolicy: GuestSandboxPolicy = GuestSandboxPolicy(),
) {
    private val mutex = Any()

    private val profiles: MutableList<AuraUserProfile> = mutableListOf()
    private var activeProfile: AuraUserProfile
    private var guestSession: GuestSessionState? = null
    private var guestWipeCount: Int = 0
    private var lastGuestWipeAtMs: Long? = null
    private var lastLockReason: LockReason? = null
    private var lastActivityMs: Long = clockMs()

    private val _state: MutableStateFlow<BiometricVaultState>
    val state: StateFlow<BiometricVaultState>

    init {
        require(ownerProfile.role == UserProfileRole.OWNER) {
            "Initial profile must have role OWNER"
        }
        profiles += ownerProfile
        activeProfile = ownerProfile
        _state = MutableStateFlow(buildStateLocked())
        state = _state
    }

    // ── Profile management ───────────────────────────────────────────────────

    /** Adds a non-duplicate profile. Only one OWNER profile is permitted. */
    fun addProfile(profile: AuraUserProfile): Boolean = synchronized(mutex) {
        if (profiles.any { it.userId == profile.userId }) return false
        if (profile.role == UserProfileRole.OWNER && profiles.any { it.role == UserProfileRole.OWNER }) {
            return false
        }
        profiles += profile
        publishLocked()
        true
    }

    /** Replaces an existing profile with the same userId. */
    fun updateProfile(profile: AuraUserProfile): Boolean = synchronized(mutex) {
        val index = profiles.indexOfFirst { it.userId == profile.userId }
        if (index < 0) return false
        val previous = profiles[index]
        if (previous.role == UserProfileRole.OWNER && profile.role != UserProfileRole.OWNER) {
            return false
        }
        profiles[index] = profile
        if (activeProfile.userId == profile.userId) {
            val wasGuest = activeProfile.role == UserProfileRole.GUEST_DEMO
            activeProfile = profile
            if (wasGuest && profile.role != UserProfileRole.GUEST_DEMO) {
                wipeGuestSessionLocked()
            }
        }
        publishLocked()
        true
    }

    /** Removes a registered profile. The active profile and owner cannot be removed. */
    fun removeProfile(userId: String): Boolean = synchronized(mutex) {
        val index = profiles.indexOfFirst { it.userId == userId }
        if (index < 0) return false
        val profile = profiles[index]
        if (profile.role == UserProfileRole.OWNER) return false
        if (profile.userId == activeProfile.userId) return false
        profiles.removeAt(index)
        publishLocked()
        true
    }

    fun profile(userId: String): AuraUserProfile? = synchronized(mutex) {
        profiles.firstOrNull { it.userId == userId }
    }

    fun profilesSnapshot(): List<AuraUserProfile> = synchronized(mutex) { profiles.toList() }

    /**
     * Switches the active profile. Requires the vault to be UNLOCKED.
     *
     * Switching away from a guest profile wipes its session. Switching to a
     * guest profile always starts a fresh guest session.
     */
    fun switchProfile(userId: String): Boolean = synchronized(mutex) {
        lockController.refresh()
        if (lockController.state.value != BiometricLockState.UNLOCKED) {
            publishLocked()
            return false
        }
        val target = profiles.firstOrNull { it.userId == userId }
        if (target == null) {
            publishLocked()
            return false
        }
        if (activeProfile.userId == target.userId &&
            activeProfile.role != UserProfileRole.GUEST_DEMO &&
            guestSession == null
        ) {
            publishLocked()
            return true
        }
        if (activeProfile.role == UserProfileRole.GUEST_DEMO || guestSession != null) {
            wipeGuestSessionLocked()
        }
        if (target.role == UserProfileRole.GUEST_DEMO) {
            guestSession = GuestSessionState(
                guestUserId = target.userId,
                startedAtMs = clockMs(),
            )
        }
        activeProfile = target
        lastActivityMs = clockMs()
        publishLocked()
        true
    }

    // ── Guest demo lifecycle ─────────────────────────────────────────────────

    /**
     * Starts a Guest Demo sandbox session. Requires the vault to be UNLOCKED
     * (the owner hands off an unlocked headset to the guest). Any previous
     * guest session is wiped first. A default guest profile is auto-created if
     * no profile with [guestUserId] exists.
     */
    fun startGuestDemo(
        guestUserId: String = AuraUserProfile.DEFAULT_GUEST_ID,
        displayName: String = "Guest Demo",
    ): Boolean = synchronized(mutex) {
        lockController.refresh()
        if (lockController.state.value != BiometricLockState.UNLOCKED) {
            publishLocked()
            return false
        }
        val existing = profiles.firstOrNull { it.userId == guestUserId }
        val guestProfile = when {
            existing == null -> AuraUserProfile(
                userId = guestUserId,
                displayName = displayName,
                role = UserProfileRole.GUEST_DEMO,
                autoLockTimeoutSec = AuraUserProfile.GUEST_AUTO_LOCK_TIMEOUT_SEC,
                createdAtMs = clockMs(),
            ).also { profiles += it }
            existing.role != UserProfileRole.GUEST_DEMO -> {
                publishLocked()
                return false
            }
            else -> existing
        }
        if (guestSession != null) {
            wipeGuestSessionLocked()
        }
        guestSession = GuestSessionState(
            guestUserId = guestProfile.userId,
            startedAtMs = clockMs(),
        )
        activeProfile = guestProfile
        lastActivityMs = clockMs()
        publishLocked()
        true
    }

    /**
     * Explicitly exits guest mode from an unlocked vault, wiping the session
     * and returning to the OWNER profile.
     */
    fun exitGuestDemo(): Boolean = synchronized(mutex) {
        lockController.refresh()
        if (lockController.state.value != BiometricLockState.UNLOCKED) {
            publishLocked()
            return false
        }
        val wasGuest = activeProfile.role == UserProfileRole.GUEST_DEMO || guestSession != null
        wipeGuestSessionLocked()
        val owner = profiles.firstOrNull { it.role == UserProfileRole.OWNER }
        if (owner != null) {
            activeProfile = owner
            lastActivityMs = clockMs()
        }
        publishLocked()
        wasGuest && owner != null
    }

    /** Records a private browser tab opened during the guest demo. */
    fun recordGuestBrowserTab(title: String): Boolean = updateGuestSession { session ->
        session.copy(browserTabs = session.browserTabs + title)
    }

    /** Records a notification surfaced during the guest demo. */
    fun recordGuestNotification(text: String): Boolean = updateGuestSession { session ->
        session.copy(notifications = session.notifications + text)
    }

    /** Pushes clipboard content during the guest demo. */
    fun pushGuestClipboard(text: String): Boolean = updateGuestSession { session ->
        session.copy(clipboardItems = session.clipboardItems + text)
    }

    /** Adds an SSH session opened during the guest demo. */
    fun addGuestSshSession(host: String): Boolean = updateGuestSession { session ->
        session.copy(sshSessions = session.sshSessions + host)
    }

    /** Links a GitHub account during the guest demo. */
    fun linkGuestGitHub(account: String): Boolean = updateGuestSession { session ->
        session.copy(githubAccounts = session.githubAccounts + account)
    }

    /** Launches an allowlisted app in the guest sandbox; rejects others. */
    fun launchGuestApp(appId: String): Boolean {
        synchronized(mutex) {
            lockController.refresh()
            val session = guestSession ?: return false
            if (activeProfile.role != UserProfileRole.GUEST_DEMO) return false
            if (lockController.state.value != BiometricLockState.UNLOCKED) return false
            if (!sandboxPolicy.isAppAllowed(UserProfileRole.GUEST_DEMO, appId)) {
                return false
            }
            guestSession = session.copy(openApps = session.openApps + appId)
            lastActivityMs = clockMs()
            publishLocked()
            return true
        }
    }

    /**
     * Guest profiles can never acquire an OpenAI subscription token session.
     * Always returns false for GUEST_DEMO and leaves state untouched.
     */
    fun grantGuestOpenAiAccess(): Boolean = synchronized(mutex) {
        if (activeProfile.role == UserProfileRole.GUEST_DEMO) {
            return false
        }
        val session = guestSession ?: return false
        guestSession = session.copy(openAiTokenSessionActive = false)
        publishLocked()
        false
    }

    // ── Sandbox queries ──────────────────────────────────────────────────────

    fun canActiveProfileAccess(capability: SandboxCapability): Boolean = synchronized(mutex) {
        sandboxPolicy.canAccess(activeProfile.role, capability)
    }

    fun canActiveProfileAccessOpenAi(): Boolean = synchronized(mutex) {
        sandboxPolicy.allowsOpenAiSubscription(activeProfile.role)
    }

    fun isAppAllowedForActiveProfile(appId: String): Boolean = synchronized(mutex) {
        sandboxPolicy.isAppAllowed(activeProfile.role, appId)
    }

    fun allowedAppsForActiveProfile(installedApps: Collection<String>): List<String> = synchronized(mutex) {
        sandboxPolicy.allowedAppsFor(activeProfile.role, installedApps)
    }

    fun guestAllowedApps(): Set<String> = sandboxPolicy.guestAllowedApps()

    // ── Biometric / PIN lock gate ────────────────────────────────────────────

    fun setPin(pin: String): Boolean = synchronized(mutex) {
        val ok = lockController.setPin(pin)
        publishLocked()
        ok
    }

    fun clearPin() = synchronized(mutex) {
        lockController.clearPin()
        publishLocked()
    }

    /** Starts the BIOMETRIC_PENDING state; false if not in LOCKED. */
    fun beginBiometricUnlock(): Boolean = synchronized(mutex) {
        val started = lockController.beginBiometricAuth()
        publishLocked()
        started
    }

    /**
     * Completes a biometric prompt started via [beginBiometricUnlock] or
     * directly through a BiometricAuthenticator. Returns true only when the
     * vault is now UNLOCKED as a result.
     */
    fun completeBiometricUnlock(authenticated: Boolean): Boolean = synchronized(mutex) {
        val handled = lockController.completeBiometricAuth(authenticated)
        if (handled && authenticated) onUnlockSuccessLocked()
        publishLocked()
        handled && authenticated
    }

    fun cancelBiometricUnlock(): Boolean = synchronized(mutex) {
        val canceled = lockController.cancelBiometricAuth()
        publishLocked()
        canceled
    }

    /** Applies a BiometricPrompt outcome to the lock state machine. */
    fun handleBiometricOutcome(outcome: BiometricAuthOutcome): Boolean = synchronized(mutex) {
        val unlocked = when (outcome) {
            BiometricAuthOutcome.AUTHENTICATED -> {
                val handled = lockController.completeBiometricAuth(true)
                if (handled) onUnlockSuccessLocked()
                handled
            }
            BiometricAuthOutcome.FAILED,
            BiometricAuthOutcome.UNAVAILABLE
            -> {
                lockController.completeBiometricAuth(false)
                false
            }
            BiometricAuthOutcome.CANCELED -> {
                lockController.cancelBiometricAuth()
                false
            }
        }
        publishLocked()
        unlocked
    }

    /**
     * Drives the injected [BiometricAuthenticator] (Android BiometricPrompt
     * wiring) and applies its outcome. Returns true if the prompt was started.
     */
    fun unlockWithBiometric(onComplete: (Boolean) -> Unit = {}): Boolean {
        val delegate = authenticator ?: return false
        val start: Pair<Boolean, BiometricAuthRequest> = synchronized(mutex) {
            val started = lockController.beginBiometricAuth()
            val request = BiometricAuthRequest(
                profileId = activeProfile.userId,
                profileRole = activeProfile.role,
            )
            publishLocked()
            started to request
        }
        if (!start.first) {
            onComplete(false)
            return false
        }
        delegate.authenticate(start.second) { outcome ->
            val success = handleBiometricOutcome(outcome)
            onComplete(success)
        }
        return true
    }

    /** Submits a PIN through the lock state machine. */
    fun unlockWithPin(pin: String): Boolean = synchronized(mutex) {
        val unlocked = lockController.submitPin(pin)
        if (unlocked) onUnlockSuccessLocked()
        publishLocked()
        unlocked
    }

    /** Manual lock (or forced lock with an explicit reason). */
    fun lock(reason: LockReason = LockReason.MANUAL) = synchronized(mutex) {
        lockController.lock()
        lastLockReason = reason
        if (reason == LockReason.GLASSES_REMOVED) {
            wipeGuestSessionLocked()
        }
        publishLocked()
    }

    /** DoF headset-off: instant lock + auto-wipe of guest session state. */
    fun onGlassesRemoved() = synchronized(mutex) {
        lockController.onGlassesRemoved()
        lastLockReason = LockReason.GLASSES_REMOVED
        wipeGuestSessionLocked()
        publishLocked()
    }

    /** Compute Puck power-button tap: instant lock. */
    fun onPuckPowerButtonTap() = synchronized(mutex) {
        lockController.onPuckPowerButtonTap()
        lastLockReason = LockReason.PUCK_POWER_BUTTON
        publishLocked()
    }

    /** Refreshes a lockout cooldown against the injected clock. */
    fun refreshLockState(): BiometricLockState = synchronized(mutex) {
        val refreshed = lockController.refresh()
        publishLocked()
        refreshed
    }

    /** Marks recent user activity for auto-lock timeout tracking. */
    fun recordActivity() = synchronized(mutex) {
        lastActivityMs = clockMs()
    }

    /**
     * Enforces the active profile's auto-lock timeout. Returns true when this
     * call transitions the vault from UNLOCKED to LOCKED. A timeout <= 0
     * disables auto-lock. Auto-lock does not wipe a guest session by itself
     * (glasses-off and owner unlock are the wipe triggers).
     */
    fun enforceAutoLock(): Boolean = synchronized(mutex) {
        lockController.refresh()
        if (lockController.state.value != BiometricLockState.UNLOCKED) {
            publishLocked()
            return false
        }
        val timeoutSec = activeProfile.autoLockTimeoutSec
        val now = clockMs()
        if (timeoutSec > 0 && now - lastActivityMs >= timeoutSec.toLong() * 1_000L) {
            lockController.lock()
            lastLockReason = LockReason.AUTO_LOCK_TIMEOUT
            publishLocked()
            true
        } else {
            publishLocked()
            false
        }
    }

    // ── Internal state helpers ───────────────────────────────────────────────

    private fun onUnlockSuccessLocked() {
        lastActivityMs = clockMs()
        if (activeProfile.role == UserProfileRole.GUEST_DEMO || guestSession != null) {
            wipeGuestSessionLocked()
            val owner = profiles.firstOrNull { it.role == UserProfileRole.OWNER }
            if (owner != null) {
                activeProfile = owner
            }
        }
    }

    private fun wipeGuestSessionLocked() {
        if (guestSession == null) return
        guestSession = null
        guestWipeCount += 1
        lastGuestWipeAtMs = clockMs()
    }

    private fun updateGuestSession(
        transform: (GuestSessionState) -> GuestSessionState,
    ): Boolean = synchronized(mutex) {
        lockController.refresh()
        val session = guestSession ?: return false
        if (activeProfile.role != UserProfileRole.GUEST_DEMO) return false
        if (lockController.state.value != BiometricLockState.UNLOCKED) return false
        guestSession = transform(session)
        lastActivityMs = clockMs()
        publishLocked()
        true
    }

    private fun publishLocked() {
        _state.value = buildStateLocked()
    }

    private fun buildStateLocked(): BiometricVaultState {
        lockController.refresh()
        val lockState = lockController.state.value
        return BiometricVaultState(
            activeProfile = activeProfile,
            profiles = profiles.toList(),
            lockState = lockState,
            failedAttempts = lockController.failedAttemptCount,
            lockoutRemainingMs = lockController.remainingLockoutMs(),
            guestSession = guestSession,
            guestWipeCount = guestWipeCount,
            lastGuestWipeAtMs = lastGuestWipeAtMs,
            sandbox = sandboxPolicy.stateFor(activeProfile.role),
            hasPin = lockController.hasPin,
            lastLockReason = lastLockReason,
        )
    }
}
