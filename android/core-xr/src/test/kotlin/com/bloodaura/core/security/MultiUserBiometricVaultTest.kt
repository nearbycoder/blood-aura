package com.bloodaura.core.security

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiUserBiometricVaultTest {

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private var nowMs: Long = 1_000_000L
    private val clock: () -> Long = { nowMs }

    private val owner = AuraUserProfile(
        userId = "owner-1",
        displayName = "Owner",
        role = UserProfileRole.OWNER,
        preferredIpdMm = 64.0f,
        preferredVoiceId = "owner-voice",
        preferredLanguage = "en-US",
        biometricEnrolled = true,
        autoLockTimeoutSec = 60,
        createdAtMs = 100L,
    )

    private val family = AuraUserProfile(
        userId = "family-1",
        displayName = "Family",
        role = UserProfileRole.FAMILY_MEMBER,
        preferredIpdMm = 61.0f,
        preferredVoiceId = "family-voice",
        preferredLanguage = "es-ES",
        biometricEnrolled = true,
        autoLockTimeoutSec = 90,
        createdAtMs = 200L,
    )

    private val guestProfile = AuraUserProfile(
        userId = "guest-1",
        displayName = "Demo Guest",
        role = UserProfileRole.GUEST_DEMO,
        preferredIpdMm = 63.5f,
        preferredVoiceId = "guest-voice",
        preferredLanguage = "en-US",
        biometricEnrolled = false,
        autoLockTimeoutSec = 120,
        createdAtMs = 300L,
    )

    private fun controller(
        initialState: BiometricLockState = BiometricLockState.LOCKED,
        salt: ByteArray = ByteArray(16) { (it + 1).toByte() },
    ) = BiometricLockController(
        clockMs = clock,
        saltSource = { salt.copyOf() },
        initialState = initialState,
    )

    private fun vault(
        authenticator: BiometricAuthenticator? = null,
        policy: GuestSandboxPolicy = GuestSandboxPolicy(),
        initialState: BiometricLockState = BiometricLockState.LOCKED,
    ) = MultiUserBiometricVault(
        ownerProfile = owner,
        clockMs = clock,
        lockController = controller(initialState),
        authenticator = authenticator,
        sandboxPolicy = policy,
    )

    private fun unlockedVault(
        authenticator: BiometricAuthenticator? = null,
    ): MultiUserBiometricVault {
        val v = vault(authenticator = authenticator)
        assertTrue(v.setPin("1234"))
        assertTrue(v.unlockWithPin("1234"))
        return v
    }

    private fun unlock(v: MultiUserBiometricVault, pin: String = "1234") {
        assertTrue(v.unlockWithPin(pin))
    }

    private fun failPin(v: MultiUserBiometricVault, times: Int, wrongPin: String = "0000") {
        repeat(times) {
            assertFalse(v.unlockWithPin(wrongPin))
        }
    }

    // ── Profile model & serialization ────────────────────────────────────────

    @Test
    fun profileDefaultsAndRoleFlags() {
        val profile = AuraUserProfile(
            userId = "u1",
            displayName = "User",
            role = UserProfileRole.FAMILY_MEMBER,
        )
        assertEquals(63.5f, profile.preferredIpdMm, 0.001f)
        assertEquals("aura-default", profile.preferredVoiceId)
        assertEquals("en-US", profile.preferredLanguage)
        assertFalse(profile.biometricEnrolled)
        assertEquals(60, profile.autoLockTimeoutSec)
        assertEquals(0L, profile.createdAtMs)
        assertFalse(profile.isGuest)
        assertFalse(profile.isOwner)
        assertTrue(guestProfile.isGuest)
        assertTrue(owner.isOwner)
    }

    @Test
    fun profileJsonRoundTripPreservesAllFields() {
        val json = Json.encodeToString(AuraUserProfile.serializer(), guestProfile)
        val decoded = Json.decodeFromString(AuraUserProfile.serializer(), json)
        assertEquals(guestProfile, decoded)
    }

    @Test
    fun vaultStateJsonRoundTripPreservesGuestSandbox() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1", "Demo Guest"))
        assertTrue(v.launchGuestApp(GuestSandboxPolicy.APP_YOUTUBE))
        assertTrue(v.recordGuestBrowserTab("demo tab"))
        val state = v.state.value
        val json = Json.encodeToString(BiometricVaultState.serializer(), state)
        val decoded = Json.decodeFromString(BiometricVaultState.serializer(), json)
        assertEquals(state, decoded)
    }

    @Test
    fun vaultStartsLockedWithOwnerActiveAndNoPin() {
        val v = vault()
        val state = v.state.value
        assertEquals(owner, state.activeProfile)
        assertEquals(listOf(owner), state.profiles)
        assertEquals(BiometricLockState.LOCKED, state.lockState)
        assertEquals(0, state.failedAttempts)
        assertEquals(0L, state.lockoutRemainingMs)
        assertNull(state.guestSession)
        assertFalse(state.hasPin)
        assertFalse(state.sandbox.restricted)
    }

    @Test
    fun initialProfileMustBeOwner() {
        var threw = false
        try {
            MultiUserBiometricVault(ownerProfile = family, clockMs = clock)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun addProfileRejectsDuplicateUserId() {
        val v = vault()
        assertFalse(v.addProfile(family.copy(userId = owner.userId)))
        assertEquals(1, v.state.value.profiles.size)
    }

    @Test
    fun addProfileRejectsSecondOwner() {
        val v = vault()
        assertFalse(v.addProfile(owner.copy(userId = "owner-2", displayName = "Other Owner")))
        assertTrue(v.addProfile(family))
        assertEquals(2, v.state.value.profiles.size)
    }

    @Test
    fun addAndUpdateProfileReflectedInState() {
        val v = vault()
        assertTrue(v.addProfile(family))
        assertNotNull(v.profile(family.userId))
        assertTrue(v.updateProfile(family.copy(displayName = "Updated Family")))
        assertEquals("Updated Family", v.profile(family.userId)?.displayName)
        assertEquals(2, v.profilesSnapshot().size)
    }

    @Test
    fun updateProfileRejectsUnknownAndOwnerDemotion() {
        val v = vault()
        assertFalse(v.updateProfile(family))
        assertFalse(v.updateProfile(owner.copy(role = UserProfileRole.FAMILY_MEMBER)))
        assertEquals(owner, v.state.value.activeProfile)
    }

    @Test
    fun removeProfileProtectsOwnerAndActiveProfile() {
        val v = vault()
        assertTrue(v.addProfile(family))
        assertTrue(v.addProfile(guestProfile))
        assertFalse(v.removeProfile(owner.userId))
        assertFalse(v.removeProfile(owner.userId))
        assertTrue(v.removeProfile(family.userId))
        assertTrue(v.removeProfile(guestProfile.userId))
        assertFalse(v.removeProfile("does-not-exist"))
    }

    @Test
    fun removeProfileRejectsActiveProfile() {
        val v = unlockedVault()
        assertTrue(v.addProfile(family))
        assertTrue(v.switchProfile(family.userId))
        assertFalse(v.removeProfile(family.userId))
        assertEquals(family, v.state.value.activeProfile)
    }

    @Test
    fun updatingActiveGuestToFamilyWipesGuestSession() {
        val v = unlockedVault()
        assertTrue(v.addProfile(guestProfile))
        assertTrue(v.switchProfile(guestProfile.userId))
        assertNotNull(v.state.value.guestSession)
        assertTrue(v.updateProfile(guestProfile.copy(role = UserProfileRole.FAMILY_MEMBER)))
        assertNull(v.state.value.guestSession)
        assertEquals(1, v.state.value.guestWipeCount)
        assertFalse(v.state.value.sandbox.restricted)
    }

    // ── Guest sandbox policy ─────────────────────────────────────────────────

    @Test
    fun guestBlocksOpenAiSubscriptionToken() {
        val policy = GuestSandboxPolicy()
        assertFalse(policy.allowsOpenAiSubscription(UserProfileRole.GUEST_DEMO))
        assertFalse(
            policy.canAccess(UserProfileRole.GUEST_DEMO, SandboxCapability.OPENAI_SUBSCRIPTION_TOKEN),
        )
        assertTrue(policy.allowsOpenAiSubscription(UserProfileRole.OWNER))
        assertTrue(policy.allowsOpenAiSubscription(UserProfileRole.FAMILY_MEMBER))
    }

    @Test
    fun guestBlocksPrivateBrowserTabs() {
        val policy = GuestSandboxPolicy()
        assertFalse(policy.allowsPrivateBrowserTabs(UserProfileRole.GUEST_DEMO))
        assertTrue(policy.allowsPrivateBrowserTabs(UserProfileRole.OWNER))
    }

    @Test
    fun guestBlocksNotifications() {
        val policy = GuestSandboxPolicy()
        assertFalse(policy.allowsNotifications(UserProfileRole.GUEST_DEMO))
        assertTrue(policy.allowsNotifications(UserProfileRole.FAMILY_MEMBER))
    }

    @Test
    fun guestBlocksClipboard() {
        val policy = GuestSandboxPolicy()
        assertFalse(policy.allowsClipboard(UserProfileRole.GUEST_DEMO))
        assertTrue(policy.allowsClipboard(UserProfileRole.OWNER))
    }

    @Test
    fun guestBlocksSshKeys() {
        val policy = GuestSandboxPolicy()
        assertFalse(policy.allowsSsh(UserProfileRole.GUEST_DEMO))
        assertFalse(policy.canAccess(UserProfileRole.GUEST_DEMO, SandboxCapability.SSH_KEYS))
        assertTrue(policy.allowsSsh(UserProfileRole.FAMILY_MEMBER))
    }

    @Test
    fun guestBlocksGitHubSessions() {
        val policy = GuestSandboxPolicy()
        assertFalse(policy.allowsGitHub(UserProfileRole.GUEST_DEMO))
        assertFalse(policy.canAccess(UserProfileRole.GUEST_DEMO, SandboxCapability.GITHUB_SESSIONS))
        assertTrue(policy.allowsGitHub(UserProfileRole.OWNER))
    }

    @Test
    fun guestBlocksEverySensitiveCapability() {
        val policy = GuestSandboxPolicy()
        for (capability in SandboxCapability.entries) {
            assertFalse(
                "Guest should not access $capability",
                policy.canAccess(UserProfileRole.GUEST_DEMO, capability),
            )
            assertTrue(policy.canAccess(UserProfileRole.OWNER, capability))
            assertTrue(policy.canAccess(UserProfileRole.FAMILY_MEMBER, capability))
        }
        assertEquals(
            SandboxCapability.entries.toSet(),
            policy.blockedCapabilities(UserProfileRole.GUEST_DEMO),
        )
        assertTrue(policy.blockedCapabilities(UserProfileRole.OWNER).isEmpty())
    }

    @Test
    fun guestAllowlistHasExactlyTheThreeDemoApps() {
        val policy = GuestSandboxPolicy()
        assertEquals(3, policy.guestAllowedApps().size)
        assertTrue(policy.guestAllowedApps().contains(GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS))
        assertTrue(policy.guestAllowedApps().contains(GuestSandboxPolicy.APP_IMAX_DEMO))
        assertTrue(policy.guestAllowedApps().contains(GuestSandboxPolicy.APP_YOUTUBE))
        assertEquals("blood_xr_9_worlds", GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS)
        assertEquals("imax_demo", GuestSandboxPolicy.APP_IMAX_DEMO)
        assertEquals("youtube", GuestSandboxPolicy.APP_YOUTUBE)
    }

    @Test
    fun guestAppLaunchPolicyOnlyAllowsAllowlist() {
        val policy = GuestSandboxPolicy()
        assertTrue(policy.isAppAllowed(UserProfileRole.GUEST_DEMO, GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS))
        assertTrue(policy.isAppAllowed(UserProfileRole.GUEST_DEMO, GuestSandboxPolicy.APP_IMAX_DEMO))
        assertTrue(policy.isAppAllowed(UserProfileRole.GUEST_DEMO, GuestSandboxPolicy.APP_YOUTUBE))
        assertFalse(policy.isAppAllowed(UserProfileRole.GUEST_DEMO, "terminal"))
        assertFalse(policy.isAppAllowed(UserProfileRole.GUEST_DEMO, "settings"))
        assertTrue(policy.isAppAllowed(UserProfileRole.OWNER, "terminal"))
    }

    @Test
    fun allowedAppsForGuestFiltersInstalledCatalog() {
        val policy = GuestSandboxPolicy()
        val installed = listOf(
            "terminal",
            GuestSandboxPolicy.APP_YOUTUBE,
            "mail",
            GuestSandboxPolicy.APP_IMAX_DEMO,
            GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS,
            GuestSandboxPolicy.APP_YOUTUBE,
        )
        val guestApps = policy.allowedAppsFor(UserProfileRole.GUEST_DEMO, installed)
        assertEquals(
            listOf(
                GuestSandboxPolicy.APP_YOUTUBE,
                GuestSandboxPolicy.APP_IMAX_DEMO,
                GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS,
            ),
            guestApps,
        )
        val ownerApps = policy.allowedAppsFor(UserProfileRole.OWNER, installed)
        assertEquals(5, ownerApps.size)
    }

    @Test
    fun stateForGuestIsRestrictedAndOtherRolesUnrestricted() {
        val policy = GuestSandboxPolicy()
        val guestState = policy.stateFor(UserProfileRole.GUEST_DEMO)
        assertTrue(guestState.restricted)
        assertEquals(GuestSandboxPolicy.DEFAULT_ALLOWED_APPS, guestState.allowedApps)
        assertEquals(SandboxCapability.entries.toSet(), guestState.blockedCapabilities)

        val ownerState = policy.stateFor(UserProfileRole.OWNER)
        assertFalse(ownerState.restricted)
        assertTrue(ownerState.blockedCapabilities.isEmpty())
        assertTrue(ownerState.allowedApps.isEmpty())

        val familyState = policy.stateFor(UserProfileRole.FAMILY_MEMBER)
        assertFalse(familyState.restricted)
    }

    @Test
    fun customAllowlistIsHonored() {
        val policy = GuestSandboxPolicy(allowedApps = setOf(GuestSandboxPolicy.APP_IMAX_DEMO))
        assertEquals(setOf(GuestSandboxPolicy.APP_IMAX_DEMO), policy.guestAllowedApps())
        assertTrue(policy.isAppAllowed(UserProfileRole.GUEST_DEMO, GuestSandboxPolicy.APP_IMAX_DEMO))
        assertFalse(policy.isAppAllowed(UserProfileRole.GUEST_DEMO, GuestSandboxPolicy.APP_YOUTUBE))
    }

    @Test
    fun emptyAllowlistIsRejected() {
        var threw = false
        try {
            GuestSandboxPolicy(allowedApps = emptySet())
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    // ── Guest session lifecycle & isolation ──────────────────────────────────

    @Test
    fun startGuestDemoRequiresUnlockedVault() {
        val v = vault()
        assertFalse(v.startGuestDemo("guest-1", "Demo Guest"))
        assertNull(v.state.value.guestSession)
        assertEquals(owner, v.state.value.activeProfile)
    }

    @Test
    fun startGuestDemoActivatesGuestSandboxAndSession() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1", "Demo Guest"))
        val state = v.state.value
        assertEquals(UserProfileRole.GUEST_DEMO, state.activeProfile.role)
        assertEquals("guest-1", state.activeProfile.userId)
        assertTrue(state.isGuestActive)
        assertNotNull(state.guestSession)
        assertEquals("guest-1", state.guestSession?.guestUserId)
        assertEquals(nowMs, state.guestSession?.startedAtMs)
        assertTrue(state.guestSession?.isEmpty == true)
        assertTrue(state.sandbox.restricted)
        assertEquals(GuestSandboxPolicy.DEFAULT_ALLOWED_APPS, state.sandbox.allowedApps)
        assertFalse(state.sandbox.blockedCapabilities.isEmpty())
    }

    @Test
    fun startGuestDemoAutoCreatesGuestProfileWithGuestTimeout() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo())
        val guest = v.state.value.activeProfile
        assertEquals(AuraUserProfile.DEFAULT_GUEST_ID, guest.userId)
        assertEquals(UserProfileRole.GUEST_DEMO, guest.role)
        assertEquals(AuraUserProfile.GUEST_AUTO_LOCK_TIMEOUT_SEC, guest.autoLockTimeoutSec)
        assertEquals(2, v.state.value.profiles.size)
    }

    @Test
    fun startGuestDemoRejectsUserIdBelongingToNonGuest() {
        val v = unlockedVault()
        assertTrue(v.addProfile(family))
        assertFalse(v.startGuestDemo(family.userId))
        assertEquals(owner, v.state.value.activeProfile)
    }

    @Test
    fun guestCanLaunchAllowlistedAppsOnly() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.launchGuestApp(GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS))
        assertTrue(v.launchGuestApp(GuestSandboxPolicy.APP_IMAX_DEMO))
        assertTrue(v.launchGuestApp(GuestSandboxPolicy.APP_YOUTUBE))
        assertFalse(v.launchGuestApp("terminal"))
        assertFalse(v.launchGuestApp("settings"))
        assertEquals(GuestSandboxPolicy.DEFAULT_ALLOWED_APPS, v.state.value.guestSession?.openApps)
    }

    @Test
    fun guestCannotAcquireOpenAiTokenSession() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertFalse(v.grantGuestOpenAiAccess())
        assertFalse(v.state.value.guestSession?.openAiTokenSessionActive == true)
        assertFalse(v.canActiveProfileAccessOpenAi())
        assertFalse(v.canActiveProfileAccess(SandboxCapability.OPENAI_SUBSCRIPTION_TOKEN))
        assertFalse(v.isAppAllowedForActiveProfile("openai"))
    }

    @Test
    fun activeGuestRecordsSessionDataThatRemainsIsolated() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.recordGuestBrowserTab("blood xr walkthrough"))
        assertTrue(v.recordGuestNotification("Demo started"))
        assertTrue(v.pushGuestClipboard("guest note"))
        assertTrue(v.addGuestSshSession("guest@demo"))
        assertTrue(v.linkGuestGitHub("guest-demo"))
        val session = v.state.value.guestSession
        assertNotNull(session)
        assertEquals(listOf("blood xr walkthrough"), session?.browserTabs)
        assertEquals(listOf("Demo started"), session?.notifications)
        assertEquals(listOf("guest note"), session?.clipboardItems)
        assertEquals(listOf("guest@demo"), session?.sshSessions)
        assertEquals(listOf("guest-demo"), session?.githubAccounts)
        assertFalse(session?.isEmpty == true)
    }

    @Test
    fun guestSessionMutationsAreDeniedWhileLocked() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.recordGuestNotification("before lock"))
        v.onPuckPowerButtonTap()
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertFalse(v.recordGuestNotification("after lock"))
        assertFalse(v.pushGuestClipboard("blocked"))
        assertFalse(v.launchGuestApp(GuestSandboxPolicy.APP_YOUTUBE))
        assertEquals(listOf("before lock"), v.state.value.guestSession?.notifications)
        assertTrue(v.state.value.guestSession?.openApps?.isEmpty() == true)
    }

    @Test
    fun guestGlassesOffAutoWipesAllSessionState() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.recordGuestBrowserTab("private tab"))
        assertTrue(v.recordGuestNotification("secret notification"))
        assertTrue(v.pushGuestClipboard("sensitive clipboard"))
        assertTrue(v.addGuestSshSession("prod-server"))
        assertTrue(v.linkGuestGitHub("owner-github"))
        assertTrue(v.launchGuestApp(GuestSandboxPolicy.APP_YOUTUBE))
        assertFalse(v.grantGuestOpenAiAccess())
        assertNotNull(v.state.value.guestSession)

        v.onGlassesRemoved()

        val state = v.state.value
        assertEquals(BiometricLockState.LOCKED, state.lockState)
        assertNull(state.guestSession)
        assertEquals(1, state.guestWipeCount)
        assertEquals(nowMs, state.lastGuestWipeAtMs)
        assertEquals(LockReason.GLASSES_REMOVED, state.lastLockReason)
    }

    @Test
    fun glassesOffWithNoGuestSessionDoesNotIncrementWipeCount() {
        val v = unlockedVault()
        v.onGlassesRemoved()
        assertEquals(0, v.state.value.guestWipeCount)
        assertNull(v.state.value.lastGuestWipeAtMs)
    }

    @Test
    fun glassesOffWipesGuestSessionEvenIfAlreadyLockedByPuckTap() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.pushGuestClipboard("guest secret"))
        v.onPuckPowerButtonTap()
        assertNotNull(v.state.value.guestSession)
        v.onGlassesRemoved()
        assertNull(v.state.value.guestSession)
        assertEquals(1, v.state.value.guestWipeCount)
    }

    @Test
    fun ownerUnlockWithPinWipesGuestSessionAndRestoresOwner() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.pushGuestClipboard("guest secret"))
        v.lock()
        assertNotNull(v.state.value.guestSession)
        unlock(v)
        val state = v.state.value
        assertEquals(owner, state.activeProfile)
        assertNull(state.guestSession)
        assertEquals(1, state.guestWipeCount)
        assertFalse(state.sandbox.restricted)
    }

    @Test
    fun ownerUnlockWithBiometricWipesGuestSessionAndRestoresOwner() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.addGuestSshSession("guest@host"))
        v.lock()
        assertTrue(v.beginBiometricUnlock())
        assertEquals(BiometricLockState.BIOMETRIC_PENDING, v.state.value.lockState)
        assertTrue(v.completeBiometricUnlock(true))
        val state = v.state.value
        assertEquals(owner, state.activeProfile)
        assertNull(state.guestSession)
        assertEquals(1, state.guestWipeCount)
        assertEquals(BiometricLockState.UNLOCKED, state.lockState)
    }

    @Test
    fun puckPowerTapLocksButPreservesGuestSession() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.recordGuestNotification("keep until owner unlock"))
        v.onPuckPowerButtonTap()
        val state = v.state.value
        assertEquals(BiometricLockState.LOCKED, state.lockState)
        assertEquals(LockReason.PUCK_POWER_BUTTON, state.lastLockReason)
        assertNotNull(state.guestSession)
        assertEquals(0, state.guestWipeCount)
    }

    @Test
    fun manualLockDoesNotWipeGuestSession() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.pushGuestClipboard("still here"))
        v.lock(LockReason.MANUAL)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(LockReason.MANUAL, v.state.value.lastLockReason)
        assertNotNull(v.state.value.guestSession)
        assertEquals(0, v.state.value.guestWipeCount)
    }

    @Test
    fun startingSecondGuestDemoWipesPreviousSession() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.recordGuestBrowserTab("first session"))
        assertTrue(v.startGuestDemo("guest-1"))
        assertEquals(1, v.state.value.guestWipeCount)
        assertTrue(v.state.value.guestSession?.isEmpty == true)
        assertEquals("guest-1", v.state.value.activeProfile.userId)
    }

    @Test
    fun switchingProfileRequiresUnlockedState() {
        val v = unlockedVault()
        assertTrue(v.addProfile(family))
        v.lock()
        assertFalse(v.switchProfile(family.userId))
        assertEquals(owner, v.state.value.activeProfile)
        unlock(v)
        assertTrue(v.switchProfile(family.userId))
        assertEquals(family, v.state.value.activeProfile)
    }

    @Test
    fun switchingProfileToUnknownReturnsFalse() {
        val v = unlockedVault()
        assertFalse(v.switchProfile("missing"))
        assertEquals(owner, v.state.value.activeProfile)
    }

    @Test
    fun switchingFromGuestToFamilyWipesGuestSession() {
        val v = unlockedVault()
        assertTrue(v.addProfile(family))
        assertTrue(v.addProfile(guestProfile))
        assertTrue(v.switchProfile(guestProfile.userId))
        assertTrue(v.pushGuestClipboard("guest secret"))
        assertTrue(v.switchProfile(family.userId))
        assertEquals(family, v.state.value.activeProfile)
        assertNull(v.state.value.guestSession)
        assertEquals(1, v.state.value.guestWipeCount)
        assertFalse(v.state.value.sandbox.restricted)
    }

    @Test
    fun exitGuestDemoWipesSessionAndReturnsToOwner() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.recordGuestBrowserTab("guest tab"))
        assertTrue(v.exitGuestDemo())
        assertEquals(owner, v.state.value.activeProfile)
        assertNull(v.state.value.guestSession)
        assertEquals(1, v.state.value.guestWipeCount)
    }

    @Test
    fun exitGuestDemoRequiresUnlocked() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        v.onPuckPowerButtonTap()
        assertFalse(v.exitGuestDemo())
        assertEquals(UserProfileRole.GUEST_DEMO, v.state.value.activeProfile.role)
    }

    @Test
    fun profileSwitchPreservesSpatialPreferences() {
        val v = unlockedVault()
        assertTrue(v.addProfile(family))
        assertTrue(v.switchProfile(family.userId))
        val active = v.state.value.activeProfile
        assertEquals(61.0f, active.preferredIpdMm, 0.001f)
        assertEquals("family-voice", active.preferredVoiceId)
        assertEquals("es-ES", active.preferredLanguage)
    }

    // ── PIN hashing & constant-time verifier ─────────────────────────────────

    @Test
    fun setPinAcceptsFourToEightDigits() {
        val c = controller()
        assertTrue(c.setPin("1234"))
        assertTrue(c.setPin("12345678"))
        assertFalse(c.setPin("123"))
        assertFalse(c.setPin("123456789"))
        assertFalse(c.setPin("12ab"))
        assertFalse(c.setPin(""))
        assertFalse(c.setPin("12 4"))
    }

    @Test
    fun verifyPinMatchesOnlyCorrectPin() {
        val c = controller()
        assertTrue(c.setPin("4826"))
        assertTrue(c.verifyPin("4826"))
        assertFalse(c.verifyPin("4827"))
        assertFalse(c.verifyPin(""))
        assertFalse(c.verifyPin("48260"))
    }

    @Test
    fun verifyPinReturnsFalseWhenNoPinConfigured() {
        val c = controller()
        assertFalse(c.hasPin)
        assertFalse(c.verifyPin("1234"))
        assertNull(c.pinCredential)
    }

    @Test
    fun pinCredentialUsesSha256AndNeverStoresPlaintext() {
        val c = controller(salt = ByteArray(16) { 0x2A })
        assertTrue(c.setPin("7391"))
        val cred = c.pinCredential
        assertNotNull(cred)
        assertEquals("SHA-256", cred!!.algorithm)
        assertEquals(PinHashing.ALGORITHM, cred.algorithm)
        assertEquals(32, cred.saltHex.length)
        assertEquals(64, cred.hashHex.length)
        assertFalse(cred.saltHex.contains("7391"))
        assertFalse(cred.hashHex.contains("7391"))
        assertFalse(cred.toString().contains("7391"))
        assertNotNull(PinHashing.fromHex(cred.saltHex))
        assertNotNull(PinHashing.fromHex(cred.hashHex))
    }

    @Test
    fun pinHashesAreSaltedDifferentlyForSamePin() {
        val c1 = controller(salt = ByteArray(16) { 1 })
        val c2 = controller(salt = ByteArray(16) { 2 })
        assertTrue(c1.setPin("1234"))
        assertTrue(c2.setPin("1234"))
        assertNotEquals(c1.pinCredential?.saltHex, c2.pinCredential?.saltHex)
        assertNotEquals(c1.pinCredential?.hashHex, c2.pinCredential?.hashHex)
        assertTrue(c1.verifyPin("1234"))
        assertTrue(c2.verifyPin("1234"))
    }

    @Test
    fun replacingPinUsesFreshSaltAndInvalidatesOldPin() {
        var call = 0
        val c = BiometricLockController(
            clockMs = clock,
            saltSource = {
                call += 1
                ByteArray(16) { call.toByte() }
            },
        )
        assertTrue(c.setPin("1111"))
        val first = c.pinCredential
        assertTrue(c.setPin("1111"))
        val second = c.pinCredential
        assertNotEquals(first?.saltHex, second?.saltHex)
        assertTrue(c.verifyPin("1111"))
        assertTrue(c.setPin("2222"))
        assertFalse(c.verifyPin("1111"))
        assertTrue(c.verifyPin("2222"))
    }

    @Test
    fun clearPinRemovesVerifier() {
        val c = controller()
        assertTrue(c.setPin("2468"))
        c.clearPin()
        assertFalse(c.hasPin)
        assertNull(c.pinCredential)
        assertFalse(c.verifyPin("2468"))
    }

    @Test
    fun pinMatchesDerivedHashDirectly() {
        val salt = ByteArray(16) { (it * 3).toByte() }
        val c = controller(salt = salt)
        assertTrue(c.setPin("9090"))
        val expected = PinHashing.toHex(PinHashing.deriveHash("9090", salt))
        assertEquals(expected, c.pinCredential?.hashHex)
        assertNotEquals(PinHashing.toHex(expected.toByteArray()), c.pinCredential?.hashHex)
    }

    @Test
    fun deriveHashIsDeterministicAndSaltSensitive() {
        val saltA = ByteArray(16) { 7 }
        val saltB = ByteArray(16) { 8 }
        val h1 = PinHashing.deriveHash("1234", saltA)
        val h2 = PinHashing.deriveHash("1234", saltA)
        val h3 = PinHashing.deriveHash("1234", saltB)
        val h4 = PinHashing.deriveHash("1235", saltA)
        assertEquals(32, h1.size)
        assertTrue(h1.contentEquals(h2))
        assertFalse(h1.contentEquals(h3))
        assertFalse(h1.contentEquals(h4))
    }

    @Test
    fun constantTimeEqualsHandlesEqualDifferentAndLengthMismatch() {
        assertTrue(PinHashing.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 3)))
        assertFalse(PinHashing.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 4)))
        assertFalse(PinHashing.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2)))
        assertFalse(PinHashing.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2, 3)))
        assertTrue(PinHashing.constantTimeEquals(byteArrayOf(), byteArrayOf()))
    }

    @Test
    fun hexEncodeDecodeRoundTripAndRejectsMalformed() {
        val bytes = ByteArray(16) { (it * 17 - 5).toByte() }
        val hex = PinHashing.toHex(bytes)
        assertEquals(32, hex.length)
        val decoded = PinHashing.fromHex(hex)
        assertNotNull(decoded)
        assertTrue(bytes.contentEquals(decoded))
        assertNull(PinHashing.fromHex("abc"))
        assertNull(PinHashing.fromHex("zz"))
        assertEquals("00ff", PinHashing.toHex(byteArrayOf(0, -1)))
    }

    // ── Lock state machine & lockout escalation ──────────────────────────────

    @Test
    fun correctPinUnlocksFromLockedAndResetsFailures() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 3)
        assertEquals(3, v.state.value.failedAttempts)
        unlock(v)
        val state = v.state.value
        assertEquals(BiometricLockState.UNLOCKED, state.lockState)
        assertEquals(0, state.failedAttempts)
        assertEquals(0L, state.lockoutRemainingMs)
    }

    @Test
    fun failedPinIncrementsConsecutiveFailureCount() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 1)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(1, v.state.value.failedAttempts)
        failPin(v, 1, wrongPin = "9999")
        assertEquals(2, v.state.value.failedAttempts)
    }

    @Test
    fun submitPinWithoutEnrolledPinDoesNotCountFailure() {
        val v = vault()
        assertFalse(v.unlockWithPin("1234"))
        assertEquals(0, v.state.value.failedAttempts)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
    }

    @Test
    fun fourFailuresKeepStateLockedWithoutCooldown() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 4)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(4, v.state.value.failedAttempts)
        assertEquals(0L, v.state.value.lockoutRemainingMs)
    }

    @Test
    fun fifthFailureEntersThirtySecondLockout() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 5)
        val state = v.state.value
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, state.lockState)
        assertEquals(5, state.failedAttempts)
        assertTrue(state.isLockedOut)
        assertEquals(30_000L, state.lockoutRemainingMs)
    }

    @Test
    fun correctPinIsRejectedDuringLockoutWithoutIncrementingFailures() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 5)
        nowMs += 10_000L
        assertFalse(v.unlockWithPin("1234"))
        val state = v.state.value
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, state.lockState)
        assertEquals(5, state.failedAttempts)
        assertEquals(20_000L, state.lockoutRemainingMs)
    }

    @Test
    fun lockoutExpiresAfterThirtySecondsAndAllowsUnlock() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 5)
        nowMs += 29_999L
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, v.refreshLockState())
        assertEquals(1L, v.state.value.lockoutRemainingMs)
        nowMs += 1L
        assertEquals(BiometricLockState.LOCKED, v.refreshLockState())
        assertEquals(0L, v.state.value.lockoutRemainingMs)
        assertEquals(5, v.state.value.failedAttempts)
        unlock(v)
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        assertEquals(0, v.state.value.failedAttempts)
    }

    @Test
    fun tenFailuresEscalateToFiveMinuteLockout() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 5)
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, v.state.value.lockState)
        assertEquals(30_000L, v.state.value.lockoutRemainingMs)

        for (expectedFailures in 6..9) {
            nowMs += BiometricLockController.SHORT_LOCKOUT_MS
            assertEquals(BiometricLockState.LOCKED, v.refreshLockState())
            failPin(v, 1)
            val state = v.state.value
            assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, state.lockState)
            assertEquals(expectedFailures, state.failedAttempts)
            assertEquals(BiometricLockController.SHORT_LOCKOUT_MS, state.lockoutRemainingMs)
        }

        nowMs += BiometricLockController.SHORT_LOCKOUT_MS
        assertEquals(BiometricLockState.LOCKED, v.refreshLockState())
        failPin(v, 1)
        val escalated = v.state.value
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, escalated.lockState)
        assertEquals(10, escalated.failedAttempts)
        assertEquals(BiometricLockController.LONG_LOCKOUT_MS, escalated.lockoutRemainingMs)
        assertEquals(300_000L, escalated.lockoutRemainingMs)
    }

    @Test
    fun fiveMinuteLockoutRejectsCorrectPinUntilDeadline() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        // Drive straight to failure 10.
        failPin(v, 5)
        for (i in 6..9) {
            nowMs += BiometricLockController.SHORT_LOCKOUT_MS
            v.refreshLockState()
            failPin(v, 1)
        }
        nowMs += BiometricLockController.SHORT_LOCKOUT_MS
        v.refreshLockState()
        failPin(v, 1)
        assertEquals(10, v.state.value.failedAttempts)

        nowMs += 299_999L
        assertFalse(v.unlockWithPin("1234"))
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, v.state.value.lockState)
        assertEquals(1L, v.state.value.lockoutRemainingMs)

        nowMs += 1L
        unlock(v)
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        assertEquals(0, v.state.value.failedAttempts)
    }

    @Test
    fun lockPreservesActiveLockoutCooldown() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 5)
        v.lock()
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, v.state.value.lockState)
        assertTrue(v.state.value.lockoutRemainingMs > 0L)
    }

    @Test
    fun successResetsFailureCounterSoFourMoreFailuresStayLocked() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 4)
        unlock(v)
        v.lock()
        failPin(v, 4)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(4, v.state.value.failedAttempts)
    }

    @Test
    fun biometricAuthTransitionsLockedToPending() {
        val v = vault()
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertTrue(v.beginBiometricUnlock())
        assertEquals(BiometricLockState.BIOMETRIC_PENDING, v.state.value.lockState)
        assertFalse(v.beginBiometricUnlock())
    }

    @Test
    fun biometricAuthCannotBeginWhenUnlockedOrLockedOut() {
        val v = unlockedVault()
        assertFalse(v.beginBiometricUnlock())
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        v.lock()
        failPin(v, 5)
        assertFalse(v.beginBiometricUnlock())
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, v.state.value.lockState)
    }

    @Test
    fun successfulBiometricUnlocksAndResetsFailures() {
        val v = vault()
        failPin(v, 3)
        assertTrue(v.beginBiometricUnlock())
        assertTrue(v.completeBiometricUnlock(true))
        val state = v.state.value
        assertEquals(BiometricLockState.UNLOCKED, state.lockState)
        assertEquals(0, state.failedAttempts)
    }

    @Test
    fun failedBiometricCountsTowardLockoutThreshold() {
        val v = vault()
        repeat(4) {
            assertTrue(v.beginBiometricUnlock())
            assertFalse(v.completeBiometricUnlock(false))
            assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        }
        assertEquals(4, v.state.value.failedAttempts)
        assertTrue(v.beginBiometricUnlock())
        assertFalse(v.completeBiometricUnlock(false))
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, v.state.value.lockState)
        assertEquals(5, v.state.value.failedAttempts)
        assertEquals(30_000L, v.state.value.lockoutRemainingMs)
    }

    @Test
    fun canceledBiometricReturnsToLockedWithoutFailure() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        failPin(v, 2)
        assertTrue(v.beginBiometricUnlock())
        assertTrue(v.cancelBiometricUnlock())
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(2, v.state.value.failedAttempts)
        assertFalse(v.cancelBiometricUnlock())
    }

    @Test
    fun biometricCompletionIgnoredWhenNotPending() {
        val v = vault()
        assertFalse(v.completeBiometricUnlock(true))
        assertFalse(v.completeBiometricUnlock(false))
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(0, v.state.value.failedAttempts)
    }

    @Test
    fun pinFallbackUnlocksFromPendingState() {
        val v = vault()
        assertTrue(v.setPin("1234"))
        assertTrue(v.beginBiometricUnlock())
        assertEquals(BiometricLockState.BIOMETRIC_PENDING, v.state.value.lockState)
        unlock(v)
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
    }

    @Test
    fun manualLockAndGlassesAndPuckTapLockImmediately() {
        val v = unlockedVault()
        v.lock()
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        unlock(v)
        v.onGlassesRemoved()
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(LockReason.GLASSES_REMOVED, v.state.value.lastLockReason)
        unlock(v)
        v.onPuckPowerButtonTap()
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(LockReason.PUCK_POWER_BUTTON, v.state.value.lastLockReason)
    }

    @Test
    fun lockFromBiometricPendingCancelsPendingPrompt() {
        val v = vault()
        assertTrue(v.beginBiometricUnlock())
        v.onGlassesRemoved()
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertFalse(v.completeBiometricUnlock(true))
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
    }

    @Test
    fun wrongPinWhileUnlockedDoesNotIncrementFailures() {
        val v = unlockedVault()
        assertFalse(v.unlockWithPin("0000"))
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        assertEquals(0, v.state.value.failedAttempts)
    }

    @Test
    fun unlockWithPinCorrectWhileUnlockedReturnsTrue() {
        val v = unlockedVault()
        assertTrue(v.unlockWithPin("1234"))
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
    }

    @Test
    fun controllerDirectStateMachineTransitions() {
        val c = BiometricLockController(clockMs = clock, saltSource = { ByteArray(16) { 5 } })
        c.setPin("4321")
        assertEquals(BiometricLockState.LOCKED, c.state.value)
        assertTrue(c.beginBiometricAuth())
        assertEquals(BiometricLockState.BIOMETRIC_PENDING, c.state.value)
        assertFalse(c.beginBiometricAuth())
        assertTrue(c.completeBiometricAuth(false))
        assertEquals(BiometricLockState.LOCKED, c.state.value)
        assertEquals(1, c.failedAttemptCount)
        assertTrue(c.beginBiometricAuth())
        assertTrue(c.completeBiometricAuth(true))
        assertEquals(BiometricLockState.UNLOCKED, c.state.value)
        assertEquals(0, c.failedAttemptCount)
        c.onGlassesRemoved()
        assertEquals(BiometricLockState.LOCKED, c.state.value)
        c.onPuckPowerButtonTap()
        assertEquals(BiometricLockState.LOCKED, c.state.value)
        c.refresh()
        assertEquals(BiometricLockState.LOCKED, c.state.value)
        assertEquals(0L, c.remainingLockoutMs())
        assertEquals(nowMs, c.nowMs())
    }

    @Test
    fun controllerInitialPendingOrCooldownNormalizesToLocked() {
        assertEquals(
            BiometricLockState.LOCKED,
            controller(initialState = BiometricLockState.BIOMETRIC_PENDING).state.value,
        )
        assertEquals(
            BiometricLockState.LOCKED,
            controller(initialState = BiometricLockState.LOCKOUT_COOLDOWN).state.value,
        )
        assertEquals(
            BiometricLockState.UNLOCKED,
            controller(initialState = BiometricLockState.UNLOCKED).state.value,
        )
    }

    // ── BiometricAuthenticator wiring ─────────────────────────────────────────

    @Test
    fun biometricAuthenticatorSuccessUnlocksVaultAndCarriesRequest() {
        var capturedRequest: BiometricAuthRequest? = null
        val authenticator = BiometricAuthenticator { request, onResult ->
            capturedRequest = request
            onResult(BiometricAuthOutcome.AUTHENTICATED)
        }
        val v = vault(authenticator = authenticator)
        var callbackResult: Boolean? = null
        assertTrue(v.unlockWithBiometric { callbackResult = it })
        assertEquals(true, callbackResult)
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        assertEquals(owner.userId, capturedRequest?.profileId)
        assertEquals(UserProfileRole.OWNER, capturedRequest?.profileRole)
        assertTrue(capturedRequest?.requireStrongBiometric == true)
    }

    @Test
    fun biometricAuthenticatorFailureIncrementsAttempts() {
        val authenticator = BiometricAuthenticator { _, onResult ->
            onResult(BiometricAuthOutcome.FAILED)
        }
        val v = vault(authenticator = authenticator)
        var callbackResult: Boolean? = null
        assertTrue(v.unlockWithBiometric { callbackResult = it })
        assertEquals(false, callbackResult)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(1, v.state.value.failedAttempts)
    }

    @Test
    fun biometricAuthenticatorCancelDoesNotCountFailure() {
        val authenticator = BiometricAuthenticator { _, onResult ->
            onResult(BiometricAuthOutcome.CANCELED)
        }
        val v = vault(authenticator = authenticator)
        var callbackResult: Boolean? = null
        assertTrue(v.unlockWithBiometric { callbackResult = it })
        assertEquals(false, callbackResult)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(0, v.state.value.failedAttempts)
    }

    @Test
    fun biometricAuthenticatorUnavailableCountsFailure() {
        val authenticator = BiometricAuthenticator { _, onResult ->
            onResult(BiometricAuthOutcome.UNAVAILABLE)
        }
        val v = vault(authenticator = authenticator)
        assertTrue(v.unlockWithBiometric())
        assertEquals(1, v.state.value.failedAttempts)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
    }

    @Test
    fun unlockWithBiometricReturnsFalseWithoutAuthenticator() {
        val v = vault(authenticator = null)
        var called = false
        assertFalse(v.unlockWithBiometric { called = true })
        assertEquals(false, called)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
    }

    @Test
    fun unlockWithBiometricDeniedWhileLockedOut() {
        val authenticator = BiometricAuthenticator { _, onResult ->
            onResult(BiometricAuthOutcome.AUTHENTICATED)
        }
        val v = vault(authenticator = authenticator)
        assertTrue(v.setPin("1234"))
        failPin(v, 5)
        var callbackResult: Boolean? = null
        assertFalse(v.unlockWithBiometric { callbackResult = it })
        assertEquals(false, callbackResult)
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, v.state.value.lockState)
        assertEquals(5, v.state.value.failedAttempts)
    }

    @Test
    fun handleBiometricOutcomeAppliesAllOutcomes() {
        val v = vault()
        assertTrue(v.beginBiometricUnlock())
        assertFalse(v.handleBiometricOutcome(BiometricAuthOutcome.CANCELED))
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertTrue(v.beginBiometricUnlock())
        assertFalse(v.handleBiometricOutcome(BiometricAuthOutcome.UNAVAILABLE))
        assertEquals(1, v.state.value.failedAttempts)
        assertTrue(v.beginBiometricUnlock())
        assertTrue(v.handleBiometricOutcome(BiometricAuthOutcome.AUTHENTICATED))
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
    }

    // ── Auto-lock & activity ─────────────────────────────────────────────────

    @Test
    fun autoLockFiresAfterActiveProfileTimeout() {
        val v = unlockedVault()
        nowMs += 59_999L
        assertFalse(v.enforceAutoLock())
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        nowMs += 1L
        assertTrue(v.enforceAutoLock())
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
        assertEquals(LockReason.AUTO_LOCK_TIMEOUT, v.state.value.lastLockReason)
        assertFalse(v.enforceAutoLock())
    }

    @Test
    fun recordActivityResetsAutoLockTimer() {
        val v = unlockedVault()
        nowMs += 40_000L
        v.recordActivity()
        nowMs += 40_000L
        assertFalse(v.enforceAutoLock())
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
    }

    @Test
    fun guestTimeoutDiffersFromOwnerTimeout() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        nowMs += 60_000L
        assertFalse(v.enforceAutoLock())
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        nowMs += 60_000L
        assertTrue(v.enforceAutoLock())
        assertEquals(BiometricLockState.LOCKED, v.state.value.lockState)
    }

    @Test
    fun zeroTimeoutDisablesAutoLock() {
        assertTrue(owner.autoLockTimeoutSec > 0)
        val v = MultiUserBiometricVault(
            ownerProfile = owner.copy(autoLockTimeoutSec = 0),
            clockMs = clock,
            lockController = controller(),
        )
        assertTrue(v.setPin("1234"))
        unlock(v)
        nowMs += 10_000_000L
        assertFalse(v.enforceAutoLock())
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
    }

    @Test
    fun guestAndOwnerCapabilityQueriesReflectActiveProfile() {
        val v = unlockedVault()
        assertTrue(v.canActiveProfileAccessOpenAi())
        assertTrue(v.canActiveProfileAccess(SandboxCapability.SSH_KEYS))
        assertTrue(v.isAppAllowedForActiveProfile("terminal"))
        assertEquals(
            listOf("terminal", GuestSandboxPolicy.APP_YOUTUBE),
            v.allowedAppsForActiveProfile(listOf("terminal", GuestSandboxPolicy.APP_YOUTUBE)),
        )

        assertTrue(v.startGuestDemo("guest-1"))
        assertFalse(v.canActiveProfileAccessOpenAi())
        assertFalse(v.canActiveProfileAccess(SandboxCapability.CLIPBOARD))
        assertFalse(v.canActiveProfileAccess(SandboxCapability.PRIVATE_BROWSER_TABS))
        assertFalse(v.canActiveProfileAccess(SandboxCapability.NOTIFICATIONS))
        assertFalse(v.canActiveProfileAccess(SandboxCapability.GITHUB_SESSIONS))
        assertFalse(v.isAppAllowedForActiveProfile("terminal"))
        assertTrue(v.isAppAllowedForActiveProfile(GuestSandboxPolicy.APP_IMAX_DEMO))
        assertEquals(
            listOf(GuestSandboxPolicy.APP_YOUTUBE),
            v.allowedAppsForActiveProfile(listOf("terminal", GuestSandboxPolicy.APP_YOUTUBE)),
        )
        assertEquals(3, v.guestAllowedApps().size)
    }

    @Test
    fun stateFlowEmitsUpdatedSnapshots() {
        val v = vault()
        val initial = v.state.value
        assertTrue(v.setPin("1234"))
        assertNotEquals(initial, v.state.value)
        assertTrue(v.state.value.hasPin)
        assertTrue(v.unlockWithPin("1234"))
        assertEquals(BiometricLockState.UNLOCKED, v.state.value.lockState)
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.state.value.sandbox.restricted)
        v.onGlassesRemoved()
        assertEquals(1, v.state.value.guestWipeCount)
        assertNull(v.state.value.guestSession)
    }

    @Test
    fun grantGuestOpenAiAccessNeverEnablesSessionForGuest() {
        val v = unlockedVault()
        assertTrue(v.startGuestDemo("guest-1"))
        assertTrue(v.launchGuestApp(GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS))
        assertFalse(v.grantGuestOpenAiAccess())
        assertFalse(v.state.value.guestSession?.openAiTokenSessionActive == true)
        assertEquals(
            setOf(GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS),
            v.state.value.guestSession?.openApps,
        )
    }
}
