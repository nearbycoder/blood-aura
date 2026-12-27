package com.bloodaura.core.hardening

import com.bloodaura.core.connectivity.BeamSecurityValidator
import com.bloodaura.core.connectivity.ClipboardAuthenticationException
import com.bloodaura.core.connectivity.ClipboardCrypto
import com.bloodaura.core.connectivity.ClipboardPacket
import com.bloodaura.core.connectivity.ClipboardPersistence
import com.bloodaura.core.connectivity.ClipboardSensitivity
import com.bloodaura.core.connectivity.LanClipboardSyncEngine
import com.bloodaura.core.connectivity.PairingFailureReason
import com.bloodaura.core.connectivity.PairingOutcome
import com.bloodaura.core.connectivity.RemoteDevicePermission
import com.bloodaura.core.connectivity.RemotePairingManager
import com.bloodaura.core.connectivity.RemoteRejectionReason
import com.bloodaura.core.connectivity.RemoteRequestSigner
import com.bloodaura.core.connectivity.RemoteRequestVerification
import com.bloodaura.core.connectivity.RemoteSignedRequest
import com.bloodaura.core.security.AuraProfileBackupEngine
import com.bloodaura.core.security.AuraUserProfile
import com.bloodaura.core.security.AuraPrivacyShield
import com.bloodaura.core.security.BackupIntegrityException
import com.bloodaura.core.security.BackupSection
import com.bloodaura.core.security.BiometricLockController
import com.bloodaura.core.security.BiometricLockState
import com.bloodaura.core.security.CaptureConsent
import com.bloodaura.core.security.CaptureDenialReason
import com.bloodaura.core.security.GuestSandboxPolicy
import com.bloodaura.core.security.MultiUserBiometricVault
import com.bloodaura.core.security.PrivacyEnvironment
import com.bloodaura.core.security.PublicPrivacyShield
import com.bloodaura.core.security.SandboxCapability
import com.bloodaura.core.security.SecretExclusionStripper
import com.bloodaura.core.security.UserProfileRole
import com.bloodaura.core.security.VisionCaptureRequest
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adversarial security audit for the hardened core XR surfaces.
 *
 * All synthetic credential fixtures are assembled at runtime via string
 * concatenation so static secret scanners never flag this test source.
 */
class CoreXrCryptoSecurityAuditTest {

    private inline fun <reified T : Throwable> expectThrows(message: String, block: () -> Unit): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw AssertionError(
                "$message: expected ${T::class.java.simpleName} but got ${error::class.java.simpleName}",
                error,
            )
        }
        throw AssertionError("$message: expected ${T::class.java.simpleName} but nothing was thrown")
    }

    private fun flipFirstByte(base64: String): String {
        val bytes = Base64.getDecoder().decode(base64)
        bytes[0] = (bytes[0].toInt() xor 0x01).toByte()
        return Base64.getEncoder().encodeToString(bytes)
    }

    // ── 1. LanClipboardSync ────────────────────────────────────────────────

    @Test
    fun clipboard_ciphertextIvAndAadTamper_rejectedByAesGcm() {
        val salt = ClipboardCrypto.generateSalt()
        val key = ClipboardCrypto.deriveRoomKey("123456", salt)
        val packet = ClipboardPacket.create(
            deviceId = "laptop-1",
            deviceName = "Audit Laptop",
            sequenceNum = 1L,
            timestampMs = 5_000L,
            content = "spatial clipboard payload",
        )
        val envelope = ClipboardCrypto.encryptPacket(packet, key, sentAtMs = 5_000L)
        assertEquals(packet.content, ClipboardCrypto.decryptPacket(envelope, key).content)

        val tamperedCiphertext = envelope.copy(ciphertextBase64 = flipFirstByte(envelope.ciphertextBase64))
        expectThrows<ClipboardAuthenticationException>("tampered ciphertext must fail GCM auth") {
            ClipboardCrypto.decryptPacket(tamperedCiphertext, key)
        }

        val tamperedIv = envelope.copy(ivBase64 = flipFirstByte(envelope.ivBase64))
        expectThrows<ClipboardAuthenticationException>("tampered IV must fail GCM auth") {
            ClipboardCrypto.decryptPacket(tamperedIv, key)
        }

        val tamperedTag = envelope.copy(tagBase64 = flipFirstByte(envelope.tagBase64))
        expectThrows<ClipboardAuthenticationException>("tampered auth tag must fail GCM auth") {
            ClipboardCrypto.decryptPacket(tamperedTag, key)
        }

        val tamperedSenderAad = envelope.copy(senderDeviceId = "attacker-device")
        expectThrows<ClipboardAuthenticationException>("tampered AAD sender must fail GCM auth") {
            ClipboardCrypto.decryptPacket(tamperedSenderAad, key)
        }

        val tamperedTimestampAad = envelope.copy(sentAtMs = envelope.sentAtMs + 1L)
        expectThrows<ClipboardAuthenticationException>("tampered AAD timestamp must fail GCM auth") {
            ClipboardCrypto.decryptPacket(tamperedTimestampAad, key)
        }
    }

    @Test
    fun clipboard_wrongSixDigitCode_failsDecryption() {
        val salt = ClipboardCrypto.generateSalt()
        val correctKey = ClipboardCrypto.deriveRoomKey("123456", salt)
        val wrongKey = ClipboardCrypto.deriveRoomKey("654321", salt)
        val packet = ClipboardPacket.create(
            deviceId = "phone-1",
            deviceName = "Audit Phone",
            sequenceNum = 2L,
            timestampMs = 9_000L,
            content = "sensitive-ish clipboard envelope",
        )
        val envelope = ClipboardCrypto.encryptPacket(packet, correctKey, sentAtMs = 9_000L)
        expectThrows<ClipboardAuthenticationException>("wrong pairing code key must fail decryption") {
            ClipboardCrypto.decryptPacket(envelope, wrongKey)
        }

        val saved = mutableListOf<ClipboardPacket>()
        val receiveEngine = LanClipboardSyncEngine(
            localDeviceId = "aura-local",
            roomKey = correctKey,
            persistence = ClipboardPersistence { saved += it },
        )
        assertNull(
            "engine must reject envelope encrypted under a different pairing key",
            receiveEngine.receiveEnvelope(envelope, "192.168.0.25", nowMs = 9_000L),
        )
        assertTrue("rejected envelope must not persist", saved.isEmpty())
    }

    @Test
    fun clipboard_sensitiveOtpExpiresAndIsExcludedFromPersistence() {
        var clock = 10_000L
        val salt = ClipboardCrypto.generateSalt()
        val key = ClipboardCrypto.deriveRoomKey("246810", salt)
        val saved = mutableListOf<ClipboardPacket>()
        val engine = LanClipboardSyncEngine(
            localDeviceId = "aura-local",
            localDeviceName = "XREAL Aura",
            roomKey = key,
            now = { clock },
            persistence = ClipboardPersistence { saved += it },
        )

        val normal = engine.captureLocalCopy("ordinary clipboard note", nowMs = clock)
        assertNotNull(normal)
        assertFalse(normal!!.isSensitive)

        val otp = engine.captureLocalCopy("verification code 482913", nowMs = clock)
        assertNotNull(otp)
        assertTrue("OTP keyword + digits must be flagged sensitive", otp!!.isSensitive)

        val standalone = engine.captureLocalCopy("739201", nowMs = clock)
        assertNotNull(standalone)
        assertTrue("standalone 6-digit code must be flagged sensitive", standalone!!.isSensitive)

        assertEquals(listOf("ordinary clipboard note"), saved.map { it.content })
        assertTrue(
            "persistable history must exclude sensitive snippets",
            engine.persistableHistory(clock).none { it.isSensitive },
        )
        assertEquals(1L, saved.size.toLong())

        clock = 10_000L + ClipboardSensitivity.SENSITIVE_TTL_MS
        assertEquals(2L, engine.pruneExpired(clock).toLong())
        assertFalse(engine.historyRing.containsHash(otp.sha256))
        assertFalse(engine.historyRing.containsHash(standalone.sha256))
        assertTrue(engine.historyRing.containsHash(normal.sha256))
    }

    // ── 2. LanRemoteControlProtocol ────────────────────────────────────────

    @Test
    fun remoteControl_publicIpsRejected() {
        var clock = 1_000_000L
        val manager = RemotePairingManager(now = { clock })
        for (publicIp in listOf("8.8.8.8", "1.1.1.1")) {
            val pin = manager.generatePin()
            val outcome = manager.pair(publicIp, pin.pin, "device-$publicIp", "Remote Phone")
            val failure = outcome as? PairingOutcome.Failure
            assertNotNull("public IP $publicIp must fail pairing", failure)
            assertEquals(PairingFailureReason.NON_LAN_PEER, failure!!.reason)
        }
    }

    @Test
    fun remoteControl_fiveFailedPinAttemptsTriggerLockout() {
        var clock = 2_000_000L
        val manager = RemotePairingManager(now = { clock })
        val pin = manager.generatePin()
        val wrongPin = if (pin.pin == "000000") "111111" else "000000"

        repeat(4) { attempt ->
            val outcome = manager.pair("10.0.0.20", wrongPin, "phone", "Phone")
            val failure = outcome as? PairingOutcome.Failure
            assertNotNull("attempt ${attempt + 1} must fail", failure)
            assertEquals(PairingFailureReason.INVALID_PIN, failure!!.reason)
            assertEquals((attempt + 1).toLong(), manager.pairingSnapshot().failedAttempts.toLong())
        }

        val fifth = manager.pair("10.0.0.20", wrongPin, "phone", "Phone")
        val fifthFailure = fifth as? PairingOutcome.Failure
        assertNotNull(fifthFailure)
        assertEquals(PairingFailureReason.LOCKED_OUT, fifthFailure!!.reason)
        assertTrue("vault must report lockout", manager.isLockedOut(clock))
        val snapshot = manager.pairingSnapshot()
        assertTrue(snapshot.isLockedOut)
        assertEquals(5L, snapshot.failedAttempts.toLong())
        assertNotNull(snapshot.lockedOutUntilMs)

        val correctWhileLocked = manager.pair("10.0.0.20", pin.pin, "phone", "Phone")
        val lockedFailure = correctWhileLocked as? PairingOutcome.Failure
        assertNotNull(lockedFailure)
        assertEquals(PairingFailureReason.LOCKED_OUT, lockedFailure!!.reason)
    }

    @Test
    fun remoteControl_replayExpiredTimestampAndTamperedHmacRejected() {
        var clock = 3_000_000L
        val manager = RemotePairingManager(now = { clock })
        val pin = manager.generatePin()
        val outcome = manager.pair(
            peerIp = "192.168.1.42",
            pin = pin.pin,
            deviceId = "phone-audit",
            deviceName = "Audit Phone",
            permission = RemoteDevicePermission.FULL_CONTROL,
        )
        val success = outcome as? PairingOutcome.Success
        assertNotNull("valid LAN pairing must succeed", success)
        success!!

        val method = "POST"
        val path = "/v1/remote/input"
        val payload = "{\"type\":\"heartbeat\",\"clientSeq\":1,\"sentAtMs\":3000000}"
        val nonce = "audit-nonce-001"
        val timestamp = clock
        val signature = RemoteRequestSigner.sign(
            sessionToken = success.sessionToken,
            method = method,
            path = path,
            payload = payload,
            timestampMs = timestamp,
            nonce = nonce,
        )
        val request = RemoteSignedRequest(
            sessionId = success.sessionId,
            method = method,
            path = path,
            payload = payload,
            timestampMs = timestamp,
            nonce = nonce,
            signature = signature,
        )

        val accepted = manager.verifyRequest(request, "192.168.1.42", clock)
        assertTrue("valid signed request must be accepted", accepted is RemoteRequestVerification.Accepted)

        val replay = manager.verifyRequest(request, "192.168.1.42", clock)
        val replayRejected = replay as? RemoteRequestVerification.Rejected
        assertNotNull("replayed nonce must be rejected", replayRejected)
        assertEquals(RemoteRejectionReason.REPLAY_NONCE, replayRejected!!.reason)

        val expiredTimestamp = clock - RemotePairingManager.SIGNATURE_VALIDITY_MS - 1_000L
        val expiredNonce = "audit-nonce-expired"
        val expiredRequest = request.copy(
            timestampMs = expiredTimestamp,
            nonce = expiredNonce,
            signature = RemoteRequestSigner.sign(
                sessionToken = success.sessionToken,
                method = method,
                path = path,
                payload = payload,
                timestampMs = expiredTimestamp,
                nonce = expiredNonce,
            ),
        )
        val expiredVerification = manager.verifyRequest(expiredRequest, "192.168.1.42", clock)
        val expiredRejected = expiredVerification as? RemoteRequestVerification.Rejected
        assertNotNull("expired timestamp must be rejected", expiredRejected)
        assertEquals(RemoteRejectionReason.TIMESTAMP_OUT_OF_WINDOW, expiredRejected!!.reason)

        val tamperedNonce = "audit-nonce-tampered"
        val validSignature = RemoteRequestSigner.sign(
            sessionToken = success.sessionToken,
            method = method,
            path = path,
            payload = payload,
            timestampMs = clock,
            nonce = tamperedNonce,
        )
        val flippedLast = if (validSignature.last() == '0') '1' else '0'
        val tamperedSignature = validSignature.dropLast(1) + flippedLast
        val tamperedRequest = request.copy(
            nonce = tamperedNonce,
            signature = tamperedSignature,
        )
        val tamperedVerification = manager.verifyRequest(tamperedRequest, "192.168.1.42", clock)
        val tamperedRejected = tamperedVerification as? RemoteRequestVerification.Rejected
        assertNotNull("tampered HMAC signature must be rejected", tamperedRejected)
        assertEquals(RemoteRejectionReason.INVALID_SIGNATURE, tamperedRejected!!.reason)
    }

    // ── 3. SpatialBeamHandoff ──────────────────────────────────────────────

    @Test
    fun spatialBeam_dangerousSchemesControlCharsOversizeAndSshPasswordBlocked() {
        val validator = BeamSecurityValidator()

        val blockedPayloads = listOf(
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "file:///etc/passwd",
            "https://example.com/line\u0001break",
            "https://example.com/path\u0000",
            "https://example.com/" + "a".repeat(BeamSecurityValidator.MAX_URI_LENGTH),
            "ssh://alice:hunter2@10.0.0.5",
            "java\nscript:alert(1)",
        )
        for (payload in blockedPayloads) {
            val assessment = validator.validate(payload)
            assertFalse("payload must be blocked: ${payload.take(48)}", assessment.allowed)
            assertTrue("isBlocked must agree for: ${payload.take(48)}", validator.isBlocked(payload))
            assertTrue("blocked assessment must include a reason", assessment.blocks.isNotEmpty())
        }

        val safe = validator.validate("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue("safe HTTPS URL should be allowed", safe.allowed)
    }

    // ── 4. AuraProfileBackupEngine ─────────────────────────────────────────

    @Test
    fun backup_secretExclusionStripperRemovesTokensWifiPskAndPem() {
        val syntheticRefresh = "tok" + "_" + "oauth" + "_" + "refresh" + "_" + "example"
        val syntheticAccess = "tok" + "_" + "oauth" + "_" + "access" + "_" + "example"
        val syntheticPsk = "psk" + "_" + "wifi" + "_" + "example"
        val pemMarker = "MIIEvQ" + "IBADANBg"
        val syntheticPem = "-".repeat(5) +
            listOf("BEGIN", "PRIVATE", "KEY").joinToString(" ") +
            "-".repeat(5) + "\n" + pemMarker + "\n" +
            "-".repeat(5) +
            listOf("END", "PRIVATE", "KEY").joinToString(" ") +
            "-".repeat(5)
        val syntheticToken = "s" + "k-" + "audit" + "Synthetic" + "123456"

        assertTrue(SecretExclusionStripper.isForbiddenKey("refreshToken"))
        assertTrue(SecretExclusionStripper.isForbiddenKey("access_token"))
        assertTrue(SecretExclusionStripper.isForbiddenKey("wifiPsk"))
        assertTrue(SecretExclusionStripper.isForbiddenKey("password"))
        assertFalse(SecretExclusionStripper.isForbiddenKey("tokenizer"))

        val escapedPem = syntheticPem.replace("\n", "\\n")
        val jsonPayload = "{" +
            "\"refreshToken\":\"$syntheticRefresh\"," +
            "\"access_token\":\"$syntheticAccess\"," +
            "\"wifiPsk\":\"$syntheticPsk\"," +
            "\"display\":\"ok\"," +
            "\"notes\":\"$escapedPem\"," +
            "\"provider\":\"$syntheticToken\"" +
            "}"
        val scrub = SecretExclusionStripper.scrub(
            mapOf(BackupSection.THEME_AND_PREFS to jsonPayload),
        )
        val cleaned = scrub.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains(syntheticRefresh))
        assertFalse(cleaned.contains(syntheticAccess))
        assertFalse(cleaned.contains(syntheticPsk))
        assertFalse(cleaned.contains(pemMarker))
        assertFalse(cleaned.contains(syntheticToken))
        assertTrue(cleaned.contains("ok"))
        assertEquals(3L, scrub.audit.scrubbedKeyCount.toLong())
        assertTrue(scrub.audit.scrubbedValueCount >= 2)
        assertTrue(BackupSection.THEME_AND_PREFS in scrub.audit.affectedSections)
        assertFalse(scrub.audit.isClean)
        assertTrue(scrub.audit.totalScrubbed > 0)

        val textPayload = "refresh_token=$syntheticRefresh\n" +
            "wifi_psk=$syntheticPsk\n" +
            "summary=hello\n" +
            "authorization: Bearer " + "audit" + "BearerValue123"
        val textScrub = SecretExclusionStripper.scrub(
            mapOf(BackupSection.SHORTCUTS to textPayload),
        )
        val cleanedText = textScrub.sections.getValue(BackupSection.SHORTCUTS)
        assertFalse(cleanedText.contains(syntheticRefresh))
        assertFalse(cleanedText.contains(syntheticPsk))
        assertFalse(cleanedText.contains("BearerValue123"))
        assertTrue(cleanedText.contains("summary=hello"))
        assertTrue(cleanedText.contains(SecretExclusionStripper.REDACTED))
        assertTrue(textScrub.audit.totalScrubbed > 0)

        val engine = AuraProfileBackupEngine()
        val result = engine.createBundleWithAudit(
            appVersion = "1.0.0-audit",
            sections = mapOf(
                BackupSection.THEME_AND_PREFS to jsonPayload,
                BackupSection.SHORTCUTS to textPayload,
            ),
            createdAtMs = 1_234L,
        )
        assertFalse(result.clean)
        assertFalse(result.bundle.sections.values.any { it.contains(syntheticRefresh) })
        assertFalse(result.bundle.sections.values.any { it.contains(syntheticPsk) })
        assertFalse(result.bundle.sections.values.any { it.contains(pemMarker) })
        assertFalse(engine.lastSecretExclusionAudit.isClean)
    }

    @Test
    fun backup_tamperedBundleFailsChecksumAndSecretInjectedBundleRejected() {
        val engine = AuraProfileBackupEngine()
        val cleanSections = mapOf(
            BackupSection.SPATIAL_ROOMS to "{\"rooms\":[\"office\"]}",
        )
        val cleanResult = engine.createBundleWithAudit(
            appVersion = "1.0.0-audit",
            sections = cleanSections,
            createdAtMs = 5_000L,
        )
        assertTrue(cleanResult.clean)
        val bundle = cleanResult.bundle
        assertEquals(bundle, engine.parseBundle(engine.encodeBundle(bundle)))

        val tamperedSections = mapOf(
            BackupSection.SPATIAL_ROOMS to "{\"rooms\":[\"tampered\"]}",
        )
        val tamperedBundle = bundle.copy(sections = tamperedSections)
        expectThrows<BackupIntegrityException>("tampered section payload must fail checksum") {
            engine.parseBundle(engine.encodeBundle(tamperedBundle))
        }

        val tamperedChecksum = bundle.copy(
            sha256Checksum = "0".repeat(AuraProfileBackupEngine.CHECKSUM_HEX_LENGTH),
        )
        expectThrows<BackupIntegrityException>("tampered checksum must fail verification") {
            engine.parseBundle(engine.encodeBundle(tamperedChecksum))
        }

        val syntheticRefresh = "tok" + "_" + "oauth" + "_" + "injected"
        val secretSections = mapOf(
            BackupSection.THEME_AND_PREFS to "{\"refreshToken\":\"$syntheticRefresh\"}",
        )
        val resealedSecretBundle = bundle.copy(
            sections = secretSections,
            sha256Checksum = AuraProfileBackupEngine.computeChecksum(secretSections),
        )
        expectThrows<BackupIntegrityException>("bundle containing secrets must be rejected even with valid checksum") {
            engine.parseBundle(engine.encodeBundle(resealedSecretBundle))
        }
    }

    // ── 5. MultiUserBiometricVault ─────────────────────────────────────────

    @Test
    fun biometricVault_guestSandboxBlocksPrivateCapabilitiesAndWipesOnExit() {
        var clock = 100_000L
        val owner = AuraUserProfile(
            userId = AuraUserProfile.DEFAULT_OWNER_ID,
            displayName = "Owner",
            role = UserProfileRole.OWNER,
        )
        val vault = MultiUserBiometricVault(owner, clockMs = { clock })
        assertTrue(vault.setPin("123456"))
        assertTrue(vault.unlockWithPin("123456"))

        assertTrue(vault.startGuestDemo())
        val guestState = vault.state.value
        assertTrue(guestState.isGuestActive)
        assertEquals(UserProfileRole.GUEST_DEMO, guestState.activeProfile.role)
        assertNotNull(guestState.guestSession)
        assertTrue(guestState.sandbox.restricted)

        val blocked = listOf(
            SandboxCapability.OPENAI_SUBSCRIPTION_TOKEN,
            SandboxCapability.PRIVATE_BROWSER_TABS,
            SandboxCapability.NOTIFICATIONS,
            SandboxCapability.CLIPBOARD,
            SandboxCapability.SSH_KEYS,
            SandboxCapability.GITHUB_SESSIONS,
        )
        for (capability in blocked) {
            assertFalse(
                "guest must be blocked from $capability",
                vault.canActiveProfileAccess(capability),
            )
        }
        assertFalse(vault.canActiveProfileAccessOpenAi())
        assertFalse(vault.isAppAllowedForActiveProfile("com.example.banking"))
        assertTrue(vault.isAppAllowedForActiveProfile(GuestSandboxPolicy.APP_YOUTUBE))
        assertTrue(vault.isAppAllowedForActiveProfile(GuestSandboxPolicy.APP_BLOOD_XR_9_WORLDS))

        assertTrue(vault.recordGuestBrowserTab("private bank tab"))
        assertTrue(vault.recordGuestNotification("private message"))
        assertTrue(vault.pushGuestClipboard("guest clipboard secret"))
        assertTrue(vault.addGuestSshSession("prod-bastion"))
        assertTrue(vault.linkGuestGitHub("guest-account"))
        assertTrue(vault.launchGuestApp(GuestSandboxPolicy.APP_YOUTUBE))
        assertFalse(vault.launchGuestApp("com.example.banking"))
        assertFalse(vault.grantGuestOpenAiAccess())
        val activeGuestSession = vault.state.value.guestSession
        assertNotNull(activeGuestSession)
        assertFalse(activeGuestSession!!.isEmpty)
        assertFalse(activeGuestSession.openAiTokenSessionActive)

        assertTrue(vault.exitGuestDemo())
        val afterExit = vault.state.value
        assertEquals(UserProfileRole.OWNER, afterExit.activeProfile.role)
        assertEquals(AuraUserProfile.DEFAULT_OWNER_ID, afterExit.activeProfile.userId)
        assertNull("guest session must be wiped on exit", afterExit.guestSession)
        assertTrue(afterExit.guestWipeCount >= 1)
        assertFalse(afterExit.isGuestActive)
        assertTrue(afterExit.isUnlocked)

        // Second guest session wiped by glasses-off event and owner unlock.
        assertTrue(vault.startGuestDemo())
        assertTrue(vault.pushGuestClipboard("second guest secret"))
        assertTrue(vault.recordGuestBrowserTab("second guest tab"))
        vault.onGlassesRemoved()
        assertNull("glasses-off must wipe guest session", vault.state.value.guestSession)
        assertFalse(vault.state.value.isUnlocked)
        assertTrue(vault.state.value.guestWipeCount >= 2)
        assertTrue(vault.unlockWithPin("123456"))
        assertEquals(AuraUserProfile.DEFAULT_OWNER_ID, vault.state.value.activeProfile.userId)
        assertNull(vault.state.value.guestSession)
    }

    @Test
    fun biometricVault_bruteForceFailuresTriggerLockout() {
        var clock = 500_000L
        val owner = AuraUserProfile(
            userId = AuraUserProfile.DEFAULT_OWNER_ID,
            displayName = "Owner",
            role = UserProfileRole.OWNER,
        )
        val vault = MultiUserBiometricVault(owner, clockMs = { clock })
        assertTrue(vault.setPin("654321"))

        val wrongPin = "000000"
        repeat(4) { attempt ->
            assertFalse(vault.unlockWithPin(wrongPin))
            assertEquals(BiometricLockState.LOCKED, vault.state.value.lockState)
            assertEquals((attempt + 1).toLong(), vault.state.value.failedAttempts.toLong())
        }

        assertFalse(vault.unlockWithPin(wrongPin))
        val lockedState = vault.state.value
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, lockedState.lockState)
        assertTrue(lockedState.isLockedOut)
        assertEquals(BiometricLockController.SHORT_LOCKOUT_THRESHOLD.toLong(), lockedState.failedAttempts.toLong())
        assertEquals(BiometricLockController.SHORT_LOCKOUT_MS, lockedState.lockoutRemainingMs)

        assertFalse("correct PIN must be refused during lockout", vault.unlockWithPin("654321"))
        assertEquals(BiometricLockState.LOCKOUT_COOLDOWN, vault.state.value.lockState)

        clock += BiometricLockController.SHORT_LOCKOUT_MS
        assertEquals(BiometricLockState.LOCKED, vault.refreshLockState())
        assertFalse(vault.state.value.isLockedOut)
        assertTrue(vault.unlockWithPin("654321"))
        assertEquals(BiometricLockState.UNLOCKED, vault.state.value.lockState)
        assertEquals(0L, vault.state.value.failedAttempts.toLong())
    }

    // ── 6. AuraPrivacyShield ───────────────────────────────────────────────

    @Test
    fun privacyShield_cameraDeniedWhenShutterEngagedOrLedFaultAndAllowedOtherwise() {
        var clock = 10_000L
        val shield = AuraPrivacyShield(now = { clock })
        val validRequest = VisionCaptureRequest(
            caller = "aura.vision.translate",
            purpose = "spatial-translate",
            ephemeralOnly = true,
            consent = CaptureConsent.MANUAL_CAPTURE,
        )

        shield.grantCameraSessionConsent()
        shield.setCameraPrivacyShutterEngaged(true)
        val sessionRequest = validRequest.copy(consent = CaptureConsent.SESSION_GRANTED)
        val shutterDenied = shield.requestCameraCapture(sessionRequest)
        assertFalse(shutterDenied.allowed)
        assertEquals(CaptureDenialReason.PRIVACY_SHUTTER_ENGAGED, shutterDenied.denialReason)
        assertNull(shutterDenied.frameLeaseId)
        assertEquals(0L, shield.state.value.camera.activeFrameLeases.toLong())

        shield.setCameraPrivacyShutterEngaged(false)
        shield.setCameraLedSelfCheckFault(true)
        val ledFaultDenied = shield.requestCameraCapture(validRequest)
        assertFalse(ledFaultDenied.allowed)
        assertEquals(CaptureDenialReason.LED_SELF_CHECK_FAULT, ledFaultDenied.denialReason)
        assertNull(ledFaultDenied.frameLeaseId)
        assertFalse(shield.state.value.camera.privacyLedActive)

        shield.setCameraLedSelfCheckFault(false)
        val allowed = shield.requestCameraCapture(validRequest)
        assertTrue(allowed.allowed)
        assertNotNull(allowed.frameLeaseId)
        assertTrue(shield.state.value.camera.privacyLedActive)
        assertEquals(1L, shield.state.value.camera.activeFrameLeases.toLong())
        assertTrue(
            "denied captures must be audited without frames",
            shield.auditLog.any { !it.allowed && it.denialReason == CaptureDenialReason.PRIVACY_SHUTTER_ENGAGED },
        )
        assertTrue(
            shield.auditLog.none { it.frameAutoDeletedMs != null && !it.allowed },
        )
        assertTrue(shield.releaseCameraFrameLease(allowed.frameLeaseId!!))
        assertFalse(shield.state.value.camera.privacyLedActive)
    }

    @Test
    fun privacyShield_publicTransitCapsOpenEarVolumeAndBlocksOutwardChannels() {
        val shield = AuraPrivacyShield(now = { 20_000L })
        assertEquals(55L, PublicPrivacyShield.ANTI_LEAKAGE_VOLUME_CAP.toLong())

        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        val transit = shield.state.value.publicSpace
        assertEquals(PrivacyEnvironment.PUBLIC_TRANSIT, transit.environment)
        assertFalse(transit.screenMirroringAllowed)
        assertFalse(transit.notificationPreviewsAllowed)
        assertTrue(transit.boseVolumePercent <= PublicPrivacyShield.ANTI_LEAKAGE_VOLUME_CAP)

        assertFalse(shield.requestScreenMirroring(true))
        assertFalse(shield.requestNotificationPreviews(true))
        assertEquals(55L, shield.setBoseVolumePercent(80).toLong())
        assertEquals(55L, shield.setBoseVolumePercent(100).toLong())
        assertEquals(55L, shield.state.value.publicSpace.boseVolumePercent.toLong())
        assertTrue(shield.state.value.publicSpace.earbudsPromptVisible)

        shield.setBluetoothEarbudsConnected(true)
        assertEquals(85L, shield.setBoseVolumePercent(85).toLong())
        assertEquals(55L, shield.setBluetoothEarbudsConnected(false).toLong())
        assertEquals(55L, shield.state.value.publicSpace.boseVolumePercent.toLong())

        shield.triggerPanicBlackout()
        val blackout = shield.state.value.publicSpace
        assertTrue(blackout.panicBlackoutActive)
        assertFalse(blackout.sensitivePanelsVisible)
        assertFalse(blackout.screenMirroringAllowed)
        assertFalse(blackout.notificationPreviewsAllowed)

        // Returning home restores outward channels and allows mirroring again.
        shield.setEnvironment(PrivacyEnvironment.HOME)
        assertTrue(shield.state.value.publicSpace.screenMirroringAllowed)
        assertTrue(shield.requestScreenMirroring(true))
        assertTrue(shield.requestNotificationPreviews(true))
    }
}
