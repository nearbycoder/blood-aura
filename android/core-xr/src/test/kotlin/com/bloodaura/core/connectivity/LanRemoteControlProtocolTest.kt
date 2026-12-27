package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LanRemoteControlProtocolTest {

    private class MutableClock(var nowMs: Long = 1_000_000L) {
        fun reader(): () -> Long = { nowMs }

        fun advance(deltaMs: Long) {
            nowMs += deltaMs
        }
    }

    private fun manager(clock: MutableClock = MutableClock()): RemotePairingManager =
        RemotePairingManager(now = clock.reader())

    private fun wrongPinFor(pin: String): String =
        if (pin == "000000") "000001" else "000000"

    private fun singlePair(
        manager: RemotePairingManager,
        clock: MutableClock,
        peerIp: String = "192.168.1.42",
        deviceId: String = "iphone-1",
        deviceName: String = "iPhone 15 Pro",
        permission: RemoteDevicePermission = RemoteDevicePermission.INPUT_ONLY,
    ): PairingOutcome.Success {
        clock.advance(10L)
        val pin = manager.generatePin()
        val outcome = manager.pair(peerIp, pin.pin, deviceId, deviceName, permission)
        assertTrue("Expected pairing success but was $outcome", outcome is PairingOutcome.Success)
        return outcome as PairingOutcome.Success
    }

    private fun newServer(
        clock: MutableClock = MutableClock(),
        maxMessagesPerWindow: Int = LanRemoteControlServerLogic.DEFAULT_MAX_MESSAGES_PER_WINDOW,
        rateLimitWindowMs: Long = LanRemoteControlServerLogic.DEFAULT_RATE_LIMIT_WINDOW_MS,
        onAuraCommand: ((AuraCommand, RemoteSession) -> Unit)? = null,
        onBeamUrl: ((String, String, RemoteSession) -> Unit)? = null,
        onInput: ((RemoteControlMessage, RemoteSession) -> Unit)? = null,
    ): LanRemoteControlServerLogic = LanRemoteControlServerLogic(
        now = clock.reader(),
        pairingManager = RemotePairingManager(now = clock.reader()),
        maxMessagesPerWindow = maxMessagesPerWindow,
        rateLimitWindowMs = rateLimitWindowMs,
        onAuraCommand = onAuraCommand,
        onBeamUrl = onBeamUrl,
        onInput = onInput,
    )

    private fun LanRemoteControlServerLogic.pairSuccess(
        peerIp: String = "192.168.1.42",
        deviceId: String = "iphone-1",
        deviceName: String = "iPhone 15 Pro",
        permission: RemoteDevicePermission = RemoteDevicePermission.INPUT_ONLY,
    ): PairingOutcome.Success {
        val pin = startPairing()
        val outcome = pairDevice(peerIp, pin.pin, deviceId, deviceName, permission)
        assertTrue("Expected pairing success but was $outcome", outcome is PairingOutcome.Success)
        return outcome as PairingOutcome.Success
    }

    private fun signedRequest(
        session: RemoteSession,
        token: String,
        payload: String,
        timestampMs: Long,
        nonce: String = "nonce-0001",
        method: String = "POST",
        path: String = "/remote/message",
    ): RemoteSignedRequest {
        val signature = RemoteRequestSigner.sign(
            sessionToken = token,
            method = method,
            path = path,
            payload = payload,
            timestampMs = timestampMs,
            nonce = nonce,
        )
        return RemoteSignedRequest(
            sessionId = session.sessionId,
            method = method,
            path = path,
            payload = payload,
            timestampMs = timestampMs,
            nonce = nonce,
            signature = signature,
        )
    }

    private fun flipFirstHexChar(hex: String): String {
        val first = hex.first()
        val replacement = if (first == '0') '1' else '0'
        return replacement + hex.drop(1)
    }

    // ── 6-digit PIN generation, TTL and attempts ─────────────────────────

    @Test
    fun generatePin_producesSixDigitsWith90SecondTtl() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()

        assertTrue(pin.pin.matches(Regex("\\d{6}")))
        assertEquals(6, pin.pin.length)
        assertEquals(clock.nowMs, pin.issuedAtMs)
        assertEquals(90_000L, pin.expiresAtMs - pin.issuedAtMs)
        assertEquals(90_000L, pin.ttlMs)
        assertTrue(pin.isValidAt(clock.nowMs))
        assertFalse(pin.isExpired(clock.nowMs))
        assertEquals(90_000L, pin.remainingMs(clock.nowMs))
    }

    @Test
    fun generatePin_replacesPreviousPinAndClearsLockoutState() {
        val clock = MutableClock()
        val manager = manager(clock)
        val first = manager.generatePin()
        val wrong = wrongPinFor(first.pin)
        repeat(5) { manager.pair("192.168.1.42", wrong, "phone", "Phone") }
        assertTrue(manager.isLockedOut())

        val second = manager.generatePin()
        assertFalse(manager.isLockedOut())
        assertEquals(0, manager.pairingSnapshot().failedAttempts)
        val outcome = manager.pair("192.168.1.42", second.pin, "phone", "Phone")
        assertTrue(outcome is PairingOutcome.Success)
    }

    @Test
    fun generatePin_usesRandomSourceAcrossCalls() {
        val manager = manager(MutableClock())
        val pins = (1..40).map { manager.generatePin().pin }.toSet()
        assertTrue("Expected varied PINs, got $pins", pins.size > 1)
        assertTrue(pins.all { it.matches(Regex("\\d{6}")) })
    }

    @Test
    fun currentPin_isVisibleUntilTtlThenExpires() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()
        clock.advance(89_999L)
        assertEquals(pin, manager.currentPin())
        clock.advance(1L)
        assertNull(manager.currentPin())
        assertTrue(pin.isExpired(clock.nowMs))
        assertNull(manager.pairingSnapshot().activePin)
        assertEquals(0L, pin.remainingMs(clock.nowMs))
    }

    // ── Pairing exchange and failure modes ───────────────────────────────

    @Test
    fun pair_validPinExchangesFor256BitSessionToken() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()
        clock.advance(250L)

        val outcome = manager.pair(
            peerIp = "192.168.1.42",
            pin = pin.pin,
            deviceId = "iphone-1",
            deviceName = "iPhone 15 Pro",
            permission = RemoteDevicePermission.FULL_CONTROL,
        )

        assertTrue(outcome is PairingOutcome.Success)
        val success = outcome as PairingOutcome.Success
        assertEquals(32, Base64.getUrlDecoder().decode(success.sessionToken).size)
        assertEquals(256, RemotePairingManager.SESSION_TOKEN_BITS)
        assertEquals(success.sessionToken, success.signingKey)
        assertTrue(success.sessionId.startsWith("sess-"))
        assertEquals("iphone-1", success.session.deviceId)
        assertEquals("iPhone 15 Pro", success.session.deviceName)
        assertEquals("192.168.1.42", success.session.peerIp)
        assertEquals(RemoteDevicePermission.FULL_CONTROL, success.session.permission)
        assertEquals(clock.nowMs, success.session.issuedAtMs)
        assertEquals(clock.nowMs + RemotePairingManager.DEFAULT_SESSION_TTL_MS, success.session.expiresAtMs)
        assertEquals(success.session, manager.session(success.sessionId))
        assertEquals(RemoteSessionState.ACTIVE, manager.sessionStatus(success.sessionId))
        assertEquals(1, manager.sessions().size)
    }

    @Test
    fun pair_consumesPinAfterSingleSuccessfulUse() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()
        val first = manager.pair("192.168.1.42", pin.pin, "iphone-1", "iPhone")
        assertTrue(first is PairingOutcome.Success)

        val second = manager.pair("192.168.1.43", pin.pin, "pixel-1", "Pixel")
        assertTrue(second is PairingOutcome.Failure)
        assertEquals(PairingFailureReason.PIN_NOT_ACTIVE, (second as PairingOutcome.Failure).reason)
        assertEquals(1, manager.sessions().size)
    }

    @Test
    fun pair_rejectsExpiredPin() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()
        clock.advance(90_000L)

        val outcome = manager.pair("192.168.1.42", pin.pin, "iphone-1", "iPhone")
        assertTrue(outcome is PairingOutcome.Failure)
        assertEquals(PairingFailureReason.PIN_EXPIRED, (outcome as PairingOutcome.Failure).reason)
        assertEquals(0, manager.sessions().size)
    }

    @Test
    fun pair_rejectsWrongPinWithoutConsumingValidPin() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()
        val wrong = wrongPinFor(pin.pin)

        val failed = manager.pair("192.168.1.42", wrong, "iphone-1", "iPhone")
        assertTrue(failed is PairingOutcome.Failure)
        assertEquals(PairingFailureReason.INVALID_PIN, (failed as PairingOutcome.Failure).reason)
        assertEquals(1, manager.pairingSnapshot().failedAttempts)
        assertNotNull(manager.currentPin())

        val success = manager.pair("192.168.1.42", pin.pin, "iphone-1", "iPhone")
        assertTrue(success is PairingOutcome.Success)
        assertEquals(0, manager.pairingSnapshot().failedAttempts)
    }

    @Test
    fun pair_locksOutAfterFiveFailedAttemptsAndRecoversAfterLockout() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()
        val wrong = wrongPinFor(pin.pin)

        repeat(4) { index ->
            val failure = manager.pair("192.168.1.42", wrong, "iphone-1", "iPhone")
            assertTrue(failure is PairingOutcome.Failure)
            assertEquals(PairingFailureReason.INVALID_PIN, (failure as PairingOutcome.Failure).reason)
            assertEquals(index + 1, manager.pairingSnapshot().failedAttempts)
        }

        val fifth = manager.pair("192.168.1.42", wrong, "iphone-1", "iPhone")
        assertTrue(fifth is PairingOutcome.Failure)
        assertEquals(PairingFailureReason.LOCKED_OUT, (fifth as PairingOutcome.Failure).reason)
        assertTrue(manager.isLockedOut())
        val snapshot = manager.pairingSnapshot()
        assertTrue(snapshot.isLockedOut)
        assertEquals(clock.nowMs + 60_000L, snapshot.lockedOutUntilMs)
        assertEquals(5, snapshot.failedAttempts)

        val duringLockout = manager.pair("192.168.1.42", pin.pin, "iphone-1", "iPhone")
        assertTrue(duringLockout is PairingOutcome.Failure)
        assertEquals(PairingFailureReason.LOCKED_OUT, (duringLockout as PairingOutcome.Failure).reason)

        clock.advance(60_001L)
        assertFalse(manager.isLockedOut())
        val afterLockout = manager.pair("192.168.1.42", pin.pin, "iphone-1", "iPhone")
        assertTrue(afterLockout is PairingOutcome.Success)
    }

    @Test
    fun pair_rejectsNonLanPeersAndKeepsPinUsable() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()

        for (badIp in listOf("8.8.8.8", "172.32.0.1", "192.169.1.5", "11.0.0.1", "127.0.0.2", "203.0.113.7")) {
            val outcome = manager.pair(badIp, pin.pin, "iphone-1", "iPhone")
            assertTrue("Expected failure for $badIp", outcome is PairingOutcome.Failure)
            assertEquals(PairingFailureReason.NON_LAN_PEER, (outcome as PairingOutcome.Failure).reason)
        }
        assertEquals(0, manager.pairingSnapshot().failedAttempts)
        assertNotNull(manager.currentPin())

        val success = manager.pair("10.0.0.23", pin.pin, "iphone-1", "iPhone")
        assertTrue(success is PairingOutcome.Success)
    }

    @Test
    fun pair_enforcesThreeDeviceLimitAndReplacingSameDeviceFreesOldSession() {
        val clock = MutableClock()
        val manager = manager(clock)
        val first = singlePair(manager, clock, deviceId = "iphone", deviceName = "iPhone")
        singlePair(manager, clock, deviceId = "macbook", deviceName = "MacBook")
        singlePair(manager, clock, deviceId = "pixel", deviceName = "Pixel")
        assertEquals(3, manager.sessions().size)

        clock.advance(10L)
        val extraPin = manager.generatePin()
        val fourth = manager.pair("192.168.1.50", extraPin.pin, "ipad", "iPad")
        assertTrue(fourth is PairingOutcome.Failure)
        assertEquals(PairingFailureReason.MAX_DEVICES_REACHED, (fourth as PairingOutcome.Failure).reason)
        assertEquals(3, manager.sessions().size)

        // Same device re-pairs using the still-active PIN, replacing its old session.
        val replacement = manager.pair(
            "192.168.1.42",
            extraPin.pin,
            "iphone",
            "iPhone 16 Pro",
            RemoteDevicePermission.FULL_CONTROL,
        )
        assertTrue(replacement is PairingOutcome.Success)
        val success = replacement as PairingOutcome.Success
        assertEquals(3, manager.sessions().size)
        assertEquals("iPhone 16 Pro", success.session.deviceName)
        assertEquals(RemoteDevicePermission.FULL_CONTROL, success.session.permission)
        assertEquals(RemoteSessionState.REVOKED, manager.sessionStatus(first.sessionId))
        assertNull(manager.session(first.sessionId))

        val oldRequest = signedRequest(
            session = first.session,
            token = first.sessionToken,
            payload = "{}",
            timestampMs = clock.nowMs,
            nonce = "old-nonce",
        )
        val verification = manager.verifyRequest(oldRequest, "192.168.1.42")
        assertTrue(verification is RemoteRequestVerification.Rejected)
        assertEquals(RemoteRejectionReason.SESSION_REVOKED, (verification as RemoteRequestVerification.Rejected).reason)
    }

    @Test
    fun pair_rejectsBlankDeviceFields() {
        val clock = MutableClock()
        val manager = manager(clock)
        val pin = manager.generatePin()

        val blankId = manager.pair("192.168.1.42", pin.pin, "   ", "iPhone")
        assertEquals(PairingFailureReason.INVALID_REQUEST, (blankId as PairingOutcome.Failure).reason)
        val blankName = manager.pair("192.168.1.42", pin.pin, "iphone", "  ")
        assertEquals(PairingFailureReason.INVALID_REQUEST, (blankName as PairingOutcome.Failure).reason)
        assertNotNull(manager.currentPin())

        val success = manager.pair("192.168.1.42", pin.pin, "iphone", "iPhone")
        assertTrue(success is PairingOutcome.Success)
    }

    // ── Sessions, revoke and expiry ──────────────────────────────────────

    @Test
    fun revokeSession_immediatelyInvalidatesSessionAndSignedRequests() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = clock.nowMs,
            nonce = "nonce-revoke",
        )

        assertTrue(manager.revokeSession(success.sessionId))
        assertFalse(manager.revokeSession(success.sessionId))
        assertNull(manager.session(success.sessionId))
        assertEquals(RemoteSessionState.REVOKED, manager.sessionStatus(success.sessionId))
        val verification = manager.verifyRequest(request, "192.168.1.42")
        assertTrue(verification is RemoteRequestVerification.Rejected)
        assertEquals(RemoteRejectionReason.SESSION_REVOKED, (verification as RemoteRequestVerification.Rejected).reason)
    }

    @Test
    fun session_expiresAfter24Hours() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        val expiresAt = success.session.expiresAtMs

        clock.advance(RemotePairingManager.DEFAULT_SESSION_TTL_MS - 1L)
        assertNotNull(manager.session(success.sessionId))
        assertEquals(RemoteSessionState.ACTIVE, manager.sessionStatus(success.sessionId))
        assertEquals(1L, manager.session(success.sessionId)!!.remainingMs(clock.nowMs))

        clock.advance(1L)
        assertNull(manager.session(success.sessionId))
        assertEquals(RemoteSessionState.EXPIRED, manager.sessionStatus(success.sessionId))
        assertTrue(manager.sessions().isEmpty())
        assertEquals(expiresAt, clock.nowMs)

        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = clock.nowMs,
            nonce = "expired-nonce",
        )
        val verification = manager.verifyRequest(request, "192.168.1.42")
        assertTrue(verification is RemoteRequestVerification.Rejected)
        assertEquals(RemoteRejectionReason.SESSION_EXPIRED, (verification as RemoteRequestVerification.Rejected).reason)
    }

    @Test
    fun revokeDeviceAndRevokeAllRemoveMatchingSessions() {
        val clock = MutableClock()
        val manager = manager(clock)
        val phone1 = singlePair(manager, clock, deviceId = "iphone", deviceName = "iPhone")
        val phone2 = singlePair(manager, clock, deviceId = "iphone", deviceName = "iPhone")
        // Second pairing for same device replaced the first, so seed another distinct device.
        assertEquals(RemoteSessionState.REVOKED, manager.sessionStatus(phone1.sessionId))
        val mac = singlePair(manager, clock, deviceId = "macbook", deviceName = "MacBook")
        assertEquals(2, manager.sessions().size)

        assertEquals(0, manager.revokeDevice("unknown"))
        assertEquals(1, manager.revokeDevice("iphone"))
        assertEquals(RemoteSessionState.REVOKED, manager.sessionStatus(phone2.sessionId))
        assertEquals(RemoteSessionState.ACTIVE, manager.sessionStatus(mac.sessionId))
        assertEquals(1, manager.sessions().size)

        assertEquals(1, manager.revokeAll())
        assertEquals(RemoteSessionState.REVOKED, manager.sessionStatus(mac.sessionId))
        assertEquals(0, manager.sessions().size)
    }

    @Test
    fun updateSessionPermission_switchesBetweenInputOnlyAndFullControl() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        assertEquals(RemoteDevicePermission.INPUT_ONLY, success.session.permission)

        val updated = manager.updateSessionPermission(
            success.sessionId,
            RemoteDevicePermission.FULL_CONTROL,
        )
        assertNotNull(updated)
        assertEquals(RemoteDevicePermission.FULL_CONTROL, updated!!.permission)
        assertTrue(updated.hasFullControl())
        assertEquals(RemoteDevicePermission.FULL_CONTROL, manager.session(success.sessionId)!!.permission)
        assertNull(manager.updateSessionPermission("sess-missing", RemoteDevicePermission.FULL_CONTROL))
    }

    @Test
    fun pairingSnapshot_tracksActiveSessionCountAndFailedAttempts() {
        val clock = MutableClock()
        val manager = manager(clock)
        singlePair(manager, clock, deviceId = "macbook", deviceName = "MacBook")
        val pin = manager.generatePin()
        manager.pair("192.168.1.42", wrongPinFor(pin.pin), "iphone", "iPhone")

        val snapshot = manager.pairingSnapshot()
        assertEquals(1, snapshot.activeSessionCount)
        assertEquals(1, snapshot.failedAttempts)
        assertEquals(5, snapshot.maxFailedAttempts)
        assertEquals(pin, snapshot.activePin)
        assertFalse(snapshot.isLockedOut)
        assertNull(snapshot.lockedOutUntilMs)
    }

    // ── LAN-only guard ───────────────────────────────────────────────────

    @Test
    fun lanGuard_acceptsPrivateSubnetsAndLoopback() {
        val allowed = listOf(
            "192.168.0.1",
            "192.168.1.42",
            "192.168.255.254",
            "10.0.0.1",
            "10.255.255.255",
            "172.16.0.1",
            "172.20.10.4",
            "172.31.255.254",
            "127.0.0.1",
        )
        for (ip in allowed) {
            assertTrue("Should accept $ip", RemoteLanGuard.isLanAddress(ip))
            assertTrue("Should accept $ip", RemotePairingManager.isLanPeer(ip))
            assertEquals(ip, RemoteLanGuard.requireLanAddress(ip))
        }
    }

    @Test
    fun lanGuard_rejectsPublicMalformedAndIpv6Addresses() {
        val rejected = listOf(
            null,
            "",
            "   ",
            "8.8.8.8",
            "1.1.1.1",
            "172.15.255.255",
            "172.32.0.1",
            "192.169.0.1",
            "11.0.0.1",
            "127.0.0.2",
            "127.1.0.1",
            "0.0.0.0",
            "192.168.1",
            "192.168.1.2.3",
            "192.168.1.256",
            "192.168.01.1",
            "192.168.-1.1",
            "abc.def.ghi.jkl",
            "::1",
            "fe80::1",
        )
        for (ip in rejected) {
            assertFalse("Should reject ${ip ?: "null"}", RemoteLanGuard.isLanAddress(ip))
            assertFalse("Should reject ${ip ?: "null"}", RemotePairingManager.isLanPeer(ip))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteLanGuard.requireLanAddress("8.8.8.8")
        }
    }

    // ── HMAC-SHA256 request signing and replay protection ────────────────

    @Test
    fun signer_canonicalStringHasDocumentedLayout() {
        val canonical = RemoteRequestSigner.canonicalString(
            method = "post",
            path = "/remote/message",
            timestampMs = 1_700_000_000_000L,
            nonce = "nonce-42",
            payload = """{"a":1}""",
        )
        assertEquals("POST\n/remote/message\n1700000000000\nnonce-42\n{\"a\":1}", canonical)
    }

    @Test
    fun signer_signatureIs64LowercaseHexAndVerifies() {
        val tokenBytes = ByteArray(32) { ((it * 7 + 3) and 0xFF).toByte() }
        val token = RemoteRequestSigner.encodeToken(tokenBytes)
        val signature = RemoteRequestSigner.sign(
            sessionToken = token,
            method = "POST",
            path = "/remote/message",
            payload = """{"type":"heartbeat"}""",
            timestampMs = 1_700_000_000_000L,
            nonce = "nonce-1",
        )
        assertEquals(64, signature.length)
        assertTrue(signature.matches(Regex("[0-9a-f]{64}")))
        assertTrue(
            RemoteRequestSigner.verify(
                sessionToken = token,
                method = "POST",
                path = "/remote/message",
                payload = """{"type":"heartbeat"}""",
                timestampMs = 1_700_000_000_000L,
                nonce = "nonce-1",
                signature = signature,
            ),
        )
        assertFalse(
            RemoteRequestSigner.verify(
                sessionToken = token,
                method = "POST",
                path = "/remote/message",
                payload = """{"type":"heartbeat2"}""",
                timestampMs = 1_700_000_000_000L,
                nonce = "nonce-1",
                signature = signature,
            ),
        )
    }

    @Test
    fun signer_signatureChangesWithEverySignedField() {
        val tokenBytes = ByteArray(32) { (it + 1).toByte() }
        val token = RemoteRequestSigner.encodeToken(tokenBytes)
        val base = RemoteRequestSigner.sign(token, "POST", "/a", "body", 1_000L, "n1")
        val variants = listOf(
            RemoteRequestSigner.sign(token, "GET", "/a", "body", 1_000L, "n1"),
            RemoteRequestSigner.sign(token, "POST", "/b", "body", 1_000L, "n1"),
            RemoteRequestSigner.sign(token, "POST", "/a", "body2", 1_000L, "n1"),
            RemoteRequestSigner.sign(token, "POST", "/a", "body", 1_001L, "n1"),
            RemoteRequestSigner.sign(token, "POST", "/a", "body", 1_000L, "n2"),
        )
        for (variant in variants) {
            assertFalse(base == variant)
            assertEquals(64, variant.length)
        }
    }

    @Test
    fun signer_verifyWithWrongTokenOrMalformedSignatureReturnsFalse() {
        val tokenA = RemoteRequestSigner.encodeToken(ByteArray(32) { 1 })
        val tokenB = RemoteRequestSigner.encodeToken(ByteArray(32) { 2 })
        val signature = RemoteRequestSigner.sign(tokenA, "POST", "/x", "p", 5_000L, "n")
        assertFalse(RemoteRequestSigner.verify(tokenB, "POST", "/x", "p", 5_000L, "n", signature))
        assertFalse(RemoteRequestSigner.verify(tokenA, "POST", "/x", "p", 5_000L, "n", "zz" + signature.drop(2)))
        assertFalse(RemoteRequestSigner.verify(tokenA, "POST", "/x", "p", 5_000L, "n", signature.dropLast(2)))
        assertTrue(RemoteRequestSigner.constantTimeEquals(signature, signature))
        assertFalse(RemoteRequestSigner.constantTimeEquals(signature, flipFirstHexChar(signature)))
    }

    @Test
    fun signer_requireTokenBytesRejectsMalformedOrWrongLengthTokens() {
        assertThrows(IllegalArgumentException::class.java) {
            RemoteRequestSigner.requireTokenBytes("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteRequestSigner.requireTokenBytes("not-valid-base64-!!!")
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteRequestSigner.requireTokenBytes(RemoteRequestSigner.encodeToken(ByteArray(16) { 5 }))
        }
        assertEquals(32, RemoteRequestSigner.requireTokenBytes(
            RemoteRequestSigner.encodeToken(ByteArray(32) { 5 }),
        ).size)
    }

    @Test
    fun verifyRequest_acceptsValidSignedRequestAndUpdatesLastSeen() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        clock.advance(500L)
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = """{"type":"heartbeat"}""",
            timestampMs = clock.nowMs,
            nonce = "nonce-accepted",
        )
        val verification = manager.verifyRequest(request, "192.168.1.42")
        assertTrue(verification is RemoteRequestVerification.Accepted)
        val accepted = verification as RemoteRequestVerification.Accepted
        assertEquals(success.sessionId, accepted.session.sessionId)
        assertEquals(clock.nowMs, accepted.session.lastSeenAtMs)
        assertEquals(clock.nowMs, manager.session(success.sessionId)!!.lastSeenAtMs)
    }

    @Test
    fun verifyRequest_rejectsReplayedNonce() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = clock.nowMs,
            nonce = "nonce-replay",
        )
        assertTrue(manager.verifyRequest(request, "192.168.1.42") is RemoteRequestVerification.Accepted)
        val replay = manager.verifyRequest(request, "192.168.1.42")
        assertTrue(replay is RemoteRequestVerification.Rejected)
        assertEquals(RemoteRejectionReason.REPLAY_NONCE, (replay as RemoteRequestVerification.Rejected).reason)
    }

    @Test
    fun verifyRequest_allowsNonceAfterRetentionWindowWithFreshSignature() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        val first = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = clock.nowMs,
            nonce = "reusable-nonce",
        )
        assertTrue(manager.verifyRequest(first, "192.168.1.42") is RemoteRequestVerification.Accepted)

        clock.advance(RemotePairingManager.NONCE_RETENTION_MS + 1L)
        val second = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = clock.nowMs,
            nonce = "reusable-nonce",
        )
        val verification = manager.verifyRequest(second, "192.168.1.42")
        assertTrue(verification is RemoteRequestVerification.Accepted)
    }

    @Test
    fun verifyRequest_rejectsTamperedPayloadPathNonceAndSignature() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        val valid = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = """{"type":"heartbeat"}""",
            timestampMs = clock.nowMs,
            nonce = "nonce-tamper",
        )

        val tamperedPayload = valid.copy(payload = """{"type":"keyboard"}""")
        val tamperedPath = valid.copy(path = "/admin")
        val tamperedNonce = valid.copy(nonce = "other-nonce")
        val tamperedSignature = valid.copy(signature = flipFirstHexChar(valid.signature))

        for (request in listOf(tamperedPayload, tamperedPath, tamperedNonce, tamperedSignature)) {
            val verification = manager.verifyRequest(request, "192.168.1.42")
            assertTrue(verification is RemoteRequestVerification.Rejected)
            assertEquals(RemoteRejectionReason.INVALID_SIGNATURE, (verification as RemoteRequestVerification.Rejected).reason)
        }
        // Failed signatures must not burn the nonce.
        assertTrue(manager.verifyRequest(valid, "192.168.1.42") is RemoteRequestVerification.Accepted)
    }

    @Test
    fun verifyRequest_rejectsStaleAndFutureTimestamps() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        val now = clock.nowMs

        val stale = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = now - RemotePairingManager.SIGNATURE_VALIDITY_MS - 1L,
            nonce = "stale",
        )
        val staleResult = manager.verifyRequest(stale, "192.168.1.42")
        assertEquals(
            RemoteRejectionReason.TIMESTAMP_OUT_OF_WINDOW,
            (staleResult as RemoteRequestVerification.Rejected).reason,
        )

        val future = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = now + RemotePairingManager.SIGNATURE_VALIDITY_MS + 1L,
            nonce = "future",
        )
        val futureResult = manager.verifyRequest(future, "192.168.1.42")
        assertEquals(
            RemoteRejectionReason.TIMESTAMP_OUT_OF_WINDOW,
            (futureResult as RemoteRequestVerification.Rejected).reason,
        )

        val boundary = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = now - RemotePairingManager.SIGNATURE_VALIDITY_MS,
            nonce = "boundary",
        )
        assertTrue(manager.verifyRequest(boundary, "192.168.1.42") is RemoteRequestVerification.Accepted)
    }

    @Test
    fun verifyRequest_rejectsNonLanPeerAndUnknownSessionAndMalformedFields() {
        val clock = MutableClock()
        val manager = manager(clock)
        val success = singlePair(manager, clock)
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "{}",
            timestampMs = clock.nowMs,
            nonce = "lan-check",
        )

        val public = manager.verifyRequest(request, "203.0.113.20")
        assertEquals(
            RemoteRejectionReason.NON_LAN_PEER,
            (public as RemoteRequestVerification.Rejected).reason,
        )

        val unknown = manager.verifyRequest(request.copy(sessionId = "sess-unknown"), "192.168.1.42")
        assertEquals(
            RemoteRejectionReason.UNKNOWN_SESSION,
            (unknown as RemoteRequestVerification.Rejected).reason,
        )
        val blankNonce = manager.verifyRequest(request.copy(nonce = " "), "192.168.1.42")
        assertEquals(
            RemoteRejectionReason.INVALID_REQUEST,
            (blankNonce as RemoteRequestVerification.Rejected).reason,
        )
        val longNonce = manager.verifyRequest(
            request.copy(nonce = "n".repeat(RemotePairingManager.MAX_NONCE_LENGTH + 1)),
            "192.168.1.42",
        )
        assertEquals(
            RemoteRejectionReason.INVALID_REQUEST,
            (longNonce as RemoteRequestVerification.Rejected).reason,
        )
        val blankMethod = manager.verifyRequest(request.copy(method = ""), "192.168.1.42")
        assertEquals(
            RemoteRejectionReason.INVALID_REQUEST,
            (blankMethod as RemoteRequestVerification.Rejected).reason,
        )

        // None of the rejected attempts consumed the nonce or changed the peer check.
        assertTrue(manager.verifyRequest(request, "192.168.1.42") is RemoteRequestVerification.Accepted)
    }

    // ── Remote control message wire codec and validation ─────────────────

    @Test
    fun trackpadDelta_roundTripsAllFields() {
        val message = RemoteControlMessage.TrackpadDelta(
            dx = 12.5f,
            dy = -3.25f,
            scrollDx = 1.5f,
            scrollDy = -2f,
            fingers = 2,
            tapKind = RemoteTapKind.TWO_FINGER_TAP,
        )
        val json = RemoteControlMessage.encode(message)
        assertTrue(json.contains("\"type\":\"trackpad\""))
        assertEquals(message, RemoteControlMessage.decode(json))
        assertEquals(message, RemoteControlMessage.decodeOrNull(json))
    }

    @Test
    fun keyboardText_roundTripsModifiersAndComputesMetaBits() {
        val message = RemoteControlMessage.KeyboardText(
            text = "hello Aura",
            keyCode = 0,
            modifiers = setOf(RemoteKeyModifier.SHIFT, RemoteKeyModifier.CTRL),
        )
        val decoded = RemoteControlMessage.decode(RemoteControlMessage.encode(message))
        assertEquals(message, decoded)
        assertEquals(RemoteKeyModifier.SHIFT.metaBit or RemoteKeyModifier.CTRL.metaBit, message.modifierBits)
        assertEquals(
            RemoteKeyModifier.SHIFT.metaBit or RemoteKeyModifier.CTRL.metaBit,
            (decoded as RemoteControlMessage.KeyboardText).modifierBits,
        )
    }

    @Test
    fun executeAuraCommand_roundTripsAndParsesProtocolCommand() {
        val commandJson = """{"name":"set_electrochromic_dimming","parameters":{"level":45}}"""
        val message = RemoteControlMessage.ExecuteAuraCommand(commandJson)
        val decoded = RemoteControlMessage.decode(RemoteControlMessage.encode(message))
        assertTrue(decoded is RemoteControlMessage.ExecuteAuraCommand)
        val parsed = (decoded as RemoteControlMessage.ExecuteAuraCommand).parseCommandOrNull()
        assertTrue(parsed is SetElectrochromicDimmingCommand)
        assertEquals(45, (parsed as SetElectrochromicDimmingCommand).level)
        assertEquals(parsed, decoded.requireCommand())
    }

    @Test
    fun executeAuraCommand_decodeAlsoAcceptsCommandObjectForm() {
        val json = """{"type":"execute_command","command":{"name":"set_display_brightness","parameters":{"percent":70}}}"""
        val decoded = RemoteControlMessage.decode(json)
        assertTrue(decoded is RemoteControlMessage.ExecuteAuraCommand)
        val command = (decoded as RemoteControlMessage.ExecuteAuraCommand).parseCommandOrNull()
        assertTrue(command is SetDisplayBrightnessCommand)
        assertEquals(70, (command as SetDisplayBrightnessCommand).percent)
    }

    @Test
    fun beamUrl_roundTripsUrlAndTitle() {
        val message = RemoteControlMessage.BeamUrl(
            url = "https://example.com/aura/docs?tab=remote",
            title = "Aura Companion Docs",
        )
        val decoded = RemoteControlMessage.decode(RemoteControlMessage.encode(message))
        assertEquals(message, decoded)
    }

    @Test
    fun mediaKey_roundTripsAndNormalizesStringActions() {
        val message = RemoteControlMessage.MediaKey(MediaAction.PLAY)
        assertEquals(message, RemoteControlMessage.decode(RemoteControlMessage.encode(message)))
        assertEquals(MediaAction.NEXT, RemoteControlMessage.MediaKey("next").action)
        assertEquals(MediaAction.TOGGLE_SUBTITLES, RemoteControlMessage.MediaKey("toggle-subtitles").action)
        assertThrows(IllegalArgumentException::class.java) {
            RemoteControlMessage.MediaKey("rewind-nonsense")
        }
    }

    @Test
    fun heartbeat_roundTripsClientSequenceAndTimestamp() {
        val message = RemoteControlMessage.Heartbeat(clientSeq = 42L, sentAtMs = 1_700_000_000_000L)
        assertEquals(message, RemoteControlMessage.decode(RemoteControlMessage.encode(message)))
    }

    @Test
    fun codec_rejectsMalformedJsonUnknownTypesAndNonObjects() {
        assertNull(RemoteControlMessage.decodeOrNull("not json"))
        assertNull(RemoteControlMessage.decodeOrNull("[]"))
        assertNull(RemoteControlMessage.decodeOrNull("\"text\""))
        assertNull(RemoteControlMessage.decodeOrNull("""{"type":"unknown_kind"}"""))
        assertNull(RemoteControlMessage.decodeOrNull("""{"dx":1.0}"""))
        assertThrows(IllegalArgumentException::class.java) {
            RemoteControlMessage.decode("""{"type":"nope"}""")
        }
    }

    @Test
    fun codec_rejectsMissingFieldsAndUnknownEnums() {
        assertNull(RemoteControlMessage.decodeOrNull("""{"type":"trackpad","dx":1.0}"""))
        assertNull(RemoteControlMessage.decodeOrNull("""{"type":"trackpad","dx":"1","dy":2}"""))
        assertNull(
            RemoteControlMessage.decodeOrNull(
                """{"type":"trackpad","dx":1,"dy":2,"tapKind":"wiggle"}""",
            ),
        )
        assertNull(RemoteControlMessage.decodeOrNull("""{"type":"keyboard"}"""))
        assertNull(
            RemoteControlMessage.decodeOrNull(
                """{"type":"keyboard","text":"a","modifiers":["hyper"]}""",
            ),
        )
        assertNull(RemoteControlMessage.decodeOrNull("""{"type":"media_key","action":"rewind"}"""))
        assertNull(RemoteControlMessage.decodeOrNull("""{"type":"beam_url","url":""}"""))
        assertNull(RemoteControlMessage.decodeOrNull("""{"type":"heartbeat","clientSeq":1}"""))
    }

    @Test
    fun codecAndValidatorRejectSemanticallyInvalidMessages() {
        val invalid = listOf(
            RemoteControlMessage.TrackpadDelta(dx = Float.NaN, dy = 1f),
            RemoteControlMessage.TrackpadDelta(dx = 1f, dy = Float.POSITIVE_INFINITY),
            RemoteControlMessage.TrackpadDelta(dx = 1f, dy = 1f, fingers = 0),
            RemoteControlMessage.TrackpadDelta(dx = 1f, dy = 1f, fingers = 6),
            RemoteControlMessage.TrackpadDelta(dx = 1f, dy = 1f, scrollDy = 200_000f),
            RemoteControlMessage.KeyboardText(text = "", keyCode = 0),
            RemoteControlMessage.KeyboardText(text = "a".repeat(4097)),
            RemoteControlMessage.KeyboardText(text = "", keyCode = -1),
            RemoteControlMessage.ExecuteAuraCommand("{}"),
            RemoteControlMessage.ExecuteAuraCommand(""),
            RemoteControlMessage.BeamUrl("javascript:alert(1)"),
            RemoteControlMessage.BeamUrl("not a url"),
            RemoteControlMessage.Heartbeat(clientSeq = -1L, sentAtMs = 0L),
            RemoteControlMessage.Heartbeat(clientSeq = 1L, sentAtMs = -1L),
        )
        for (message in invalid) {
            assertNotNull("Expected validation error for $message", RemoteMessageValidator.errorFor(message))
            assertThrows(IllegalArgumentException::class.java) {
                RemoteControlMessageCodec.encode(message)
            }
        }
    }

    @Test
    fun validator_acceptsValidUrlsAndRejectsUnsafeSchemes() {
        val valid = listOf(
            "http://example.com",
            "https://example.com/aura?x=1#frag",
            "https://192.168.1.10:8443/path",
            "https://sub.example.org/remote",
        )
        for (url in valid) {
            assertTrue("Expected valid URL: $url", RemoteMessageValidator.isValidBeamUrl(url))
            assertEquals(
                null,
                RemoteMessageValidator.errorFor(RemoteControlMessage.BeamUrl(url, "Title")),
            )
        }
        val invalid = listOf(
            "",
            "   ",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "ftp://example.com/file",
            "data:text/html,hi",
            "https://",
            "https://exa mple.com",
            "//example.com/no-scheme",
            "https://example.com/" + "a".repeat(2100),
        )
        for (url in invalid) {
            assertFalse("Expected invalid URL: $url", RemoteMessageValidator.isValidBeamUrl(url))
            assertNotNull(RemoteMessageValidator.errorFor(RemoteControlMessage.BeamUrl(url, "Title")))
        }
    }

    @Test
    fun validator_acceptsTextOnlyAndKeyCodeOnlyKeyboardInput() {
        assertNull(
            RemoteMessageValidator.errorFor(
                RemoteControlMessage.KeyboardText(text = "hello"),
            ),
        )
        assertNull(
            RemoteMessageValidator.errorFor(
                RemoteControlMessage.KeyboardText(
                    text = "",
                    keyCode = 66,
                    modifiers = setOf(RemoteKeyModifier.SHIFT),
                ),
            ),
        )
    }

    // ── Server state, pairing and input dispatch ─────────────────────────

    @Test
    fun server_initialStateIsIdleWithThreeDeviceCapacity() {
        val server = newServer()
        val state = server.state.value

        assertEquals("XREAL Aura", state.localDeviceName)
        assertTrue(state.devices.isEmpty())
        assertEquals(3, state.maxDevices)
        assertEquals(3, server.maxDevices)
        assertEquals(3, LanRemoteControlServerLogic.DEFAULT_MAX_PAIRED_DEVICES)
        assertTrue(state.hasCapacity)
        assertFalse(state.pairingActive)
        assertNull(state.pairingPin)
        assertNull(state.pairingExpiresAtMs)
        assertFalse(state.pairingLockedOut)
        assertEquals(0, state.processedMessages)
        assertEquals(0, state.rejectedMessages)
        assertEquals(0, state.rateLimitedMessages)
        assertEquals(0, state.commandsDispatched)
        assertEquals(0, state.heartbeatsReceived)
        assertNull(state.lastEvent)
    }

    @Test
    fun server_startPairingPublishesPinInStateAndCancelClearsIt() {
        val clock = MutableClock()
        val server = newServer(clock)
        val pin = server.startPairing()
        val state = server.state.value

        assertEquals(pin.pin, state.pairingPin)
        assertEquals(pin.expiresAtMs, state.pairingExpiresAtMs)
        assertTrue(state.pairingActive)
        assertTrue(pin.pin.matches(Regex("\\d{6}")))

        server.cancelPairing()
        assertNull(server.state.value.pairingPin)
        assertFalse(server.state.value.pairingActive)
    }

    @Test
    fun server_pairDevicePublishesSessionAndDevicePairedEvent() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess(
            deviceId = "iphone-1",
            deviceName = "iPhone 15 Pro",
            permission = RemoteDevicePermission.FULL_CONTROL,
        )
        val state = server.state.value

        assertEquals(1, state.pairedDeviceCount)
        assertEquals(success.session.sessionId, state.devices.single().sessionId)
        assertEquals(RemoteDevicePermission.FULL_CONTROL, state.devices.single().permission)
        assertNull(state.pairingPin)
        val event = state.lastEvent
        assertTrue(event is LanRemoteEvent.DevicePaired)
        event as LanRemoteEvent.DevicePaired
        assertEquals("iphone-1", event.deviceId)
        assertEquals("iPhone 15 Pro", event.deviceName)
        assertEquals("192.168.1.42", event.peerIp)
        assertEquals(RemoteDevicePermission.FULL_CONTROL, event.permission)
    }

    @Test
    fun server_trackpadDeltaIsAcceptedAndForwardedToInputCallback() {
        val clock = MutableClock()
        val inputs = mutableListOf<Pair<RemoteControlMessage, RemoteSession>>()
        val server = newServer(clock, onInput = { message, session -> inputs.add(message to session) })
        val success = server.pairSuccess()
        val delta = RemoteControlMessage.TrackpadDelta(
            dx = 4.5f,
            dy = -2.25f,
            scrollDx = 0f,
            scrollDy = 1.5f,
            fingers = 2,
            tapKind = RemoteTapKind.NONE,
        )
        clock.advance(25L)

        val result = server.handleMessage(success.sessionId, "192.168.1.42", delta)

        assertTrue(result is RemoteDispatchResult.Accepted)
        result as RemoteDispatchResult.Accepted
        assertEquals(delta, result.message)
        assertNull(result.auraCommand)
        assertEquals(25L + success.session.issuedAtMs, result.timestampMs)
        assertEquals(delta, inputs.single().first)
        assertEquals(success.sessionId, inputs.single().second.sessionId)
        val state = server.state.value
        assertEquals(1, state.processedMessages)
        assertEquals(0, state.rejectedMessages)
        assertEquals(clock.nowMs, state.lastMessageAtMs)
        assertTrue(state.lastEvent is LanRemoteEvent.InputReceived)
    }

    @Test
    fun server_keyboardTextAndMediaKeyAreAcceptedAsInput() {
        val clock = MutableClock()
        val inputs = mutableListOf<RemoteControlMessage>()
        val server = newServer(clock, onInput = { message, _ -> inputs.add(message) })
        val success = server.pairSuccess()

        val keyboard = RemoteControlMessage.KeyboardText(
            text = "Spatial",
            keyCode = 0,
            modifiers = setOf(RemoteKeyModifier.SHIFT),
        )
        val media = RemoteControlMessage.MediaKey(MediaAction.NEXT)
        assertTrue(server.handleMessage(success.sessionId, "192.168.1.42", keyboard) is RemoteDispatchResult.Accepted)
        assertTrue(server.handleMessage(success.sessionId, "192.168.1.42", media) is RemoteDispatchResult.Accepted)

        assertEquals(listOf(keyboard, media), inputs)
        assertEquals(2, server.state.value.processedMessages)
        assertEquals(2, server.state.value.recentEvents.count { it is LanRemoteEvent.InputReceived })
    }

    @Test
    fun server_heartbeatUpdatesCountersAndEvent() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        clock.advance(500L)
        val heartbeat = RemoteControlMessage.Heartbeat(clientSeq = 7L, sentAtMs = clock.nowMs)

        val result = server.handleMessage(success.sessionId, "192.168.1.42", heartbeat)

        assertTrue(result is RemoteDispatchResult.Accepted)
        val state = server.state.value
        assertEquals(1, state.processedMessages)
        assertEquals(1, state.heartbeatsReceived)
        assertEquals(clock.nowMs, state.lastHeartbeatAtMs)
        val event = state.lastEvent as LanRemoteEvent.HeartbeatReceived
        assertEquals(7L, event.clientSeq)
        assertEquals(clock.nowMs, event.sentAtMs)
        assertEquals(success.sessionId, event.sessionId)
    }

    @Test
    fun server_executeAuraCommandValidatesAndDispatchesThroughCodec() {
        val clock = MutableClock()
        val dispatched = mutableListOf<Pair<AuraCommand, RemoteSession>>()
        val server = newServer(clock, onAuraCommand = { command, session -> dispatched.add(command to session) })
        val success = server.pairSuccess(permission = RemoteDevicePermission.FULL_CONTROL)
        val commandJson = """{"name":"set_electrochromic_dimming","parameters":{"level":35}}"""

        val result = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.ExecuteAuraCommand(commandJson),
        )

        assertTrue(result is RemoteDispatchResult.Accepted)
        result as RemoteDispatchResult.Accepted
        val command = result.auraCommand
        assertTrue(command is SetElectrochromicDimmingCommand)
        assertEquals(35, (command as SetElectrochromicDimmingCommand).level)
        assertEquals(1, dispatched.size)
        assertEquals(command, dispatched.single().first)
        assertEquals(success.sessionId, dispatched.single().second.sessionId)

        val state = server.state.value
        assertEquals(1, state.commandsDispatched)
        assertEquals(1, state.processedMessages)
        val event = state.lastEvent as LanRemoteEvent.AuraCommandDispatched
        assertEquals(command, event.command)
        assertEquals(commandJson, event.commandJson)
    }

    @Test
    fun server_executeAuraCommandRejectsInvalidAndUnknownCommands() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess(permission = RemoteDevicePermission.FULL_CONTROL)

        val invalid = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.ExecuteAuraCommand("not json at all"),
        )
        val unknown = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.ExecuteAuraCommand("""{"name":"launch_missiles","parameters":{}}"""),
        )
        val missingParams = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.ExecuteAuraCommand("""{"name":"set_display_brightness","parameters":{}}"""),
        )

        assertEquals(RemoteRejectionReason.INVALID_COMMAND, (invalid as RemoteDispatchResult.Rejected).reason)
        assertEquals(RemoteRejectionReason.INVALID_COMMAND, (unknown as RemoteDispatchResult.Rejected).reason)
        assertEquals(RemoteRejectionReason.INVALID_COMMAND, (missingParams as RemoteDispatchResult.Rejected).reason)
        val state = server.state.value
        assertEquals(0, state.commandsDispatched)
        assertEquals(0, state.processedMessages)
        assertEquals(3, state.rejectedMessages)
        assertEquals(RemoteRejectionReason.INVALID_COMMAND, state.lastRejectionReason)
    }

    @Test
    fun server_inputOnlyPermissionBlocksCommandAndBeamUrlButAllowsInput() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess(permission = RemoteDevicePermission.INPUT_ONLY)

        val commandResult = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.ExecuteAuraCommand(
                """{"name":"set_display_brightness","parameters":{"percent":50}}""",
            ),
        )
        val beamResult = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.BeamUrl("https://example.com", "Example"),
        )
        val inputResult = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.TrackpadDelta(1f, 2f),
        )

        assertEquals(RemoteRejectionReason.PERMISSION_DENIED, (commandResult as RemoteDispatchResult.Rejected).reason)
        assertEquals(RemoteRejectionReason.PERMISSION_DENIED, (beamResult as RemoteDispatchResult.Rejected).reason)
        assertTrue(inputResult is RemoteDispatchResult.Accepted)
        val state = server.state.value
        assertEquals(2, state.rejectedMessages)
        assertEquals(1, state.processedMessages)
        assertEquals(0, state.commandsDispatched)
    }

    @Test
    fun server_fullControlAllowsBeamUrlAndInvokesCallback() {
        val clock = MutableClock()
        val beamed = mutableListOf<Triple<String, String, RemoteSession>>()
        val server = newServer(clock, onBeamUrl = { url, title, session -> beamed.add(Triple(url, title, session)) })
        val success = server.pairSuccess(permission = RemoteDevicePermission.FULL_CONTROL)

        val result = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.BeamUrl("https://example.com/aura?x=1", "Aura Docs"),
        )

        assertTrue(result is RemoteDispatchResult.Accepted)
        val event = server.state.value.lastEvent as LanRemoteEvent.UrlBeamed
        assertEquals("https://example.com/aura?x=1", event.url)
        assertEquals("Aura Docs", event.title)
        assertEquals(1, beamed.size)
        assertEquals("https://example.com/aura?x=1", beamed.single().first)
        assertEquals("Aura Docs", beamed.single().second)
        assertEquals(success.sessionId, beamed.single().third.sessionId)
    }

    @Test
    fun server_beamUrlRejectsUnsafeOrMalformedUrls() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess(permission = RemoteDevicePermission.FULL_CONTROL)

        val unsafe = listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/html,hello",
            "https://",
            "ftp://example.com/file",
        )
        for (url in unsafe) {
            val result = server.handleMessage(
                success.sessionId,
                "192.168.1.42",
                RemoteControlMessage.BeamUrl(url, "Bad"),
            )
            assertEquals(
                "Expected INVALID_URL for $url",
                RemoteRejectionReason.INVALID_URL,
                (result as RemoteDispatchResult.Rejected).reason,
            )
        }
        val good = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.BeamUrl("http://192.168.1.10:8080/remote", "Local"),
        )
        assertTrue(good is RemoteDispatchResult.Accepted)
        assertEquals(unsafe.size, server.state.value.rejectedMessages)
        assertEquals(1, server.state.value.processedMessages)
    }

    @Test
    fun server_rejectsNonLanPeersUnknownSessionsAndInvalidMessages() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()

        val nonLan = server.handleMessage(
            success.sessionId,
            "8.8.8.8",
            RemoteControlMessage.Heartbeat(1L, clock.nowMs),
        )
        val unknown = server.handleMessage(
            "sess-unknown",
            "192.168.1.42",
            RemoteControlMessage.Heartbeat(2L, clock.nowMs),
        )
        val invalidKeyboard = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.KeyboardText(text = "", keyCode = 0),
        )
        val invalidDelta = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.TrackpadDelta(dx = Float.NaN, dy = 0f),
        )

        assertEquals(RemoteRejectionReason.NON_LAN_PEER, (nonLan as RemoteDispatchResult.Rejected).reason)
        assertEquals(RemoteRejectionReason.UNKNOWN_SESSION, (unknown as RemoteDispatchResult.Rejected).reason)
        assertEquals(RemoteRejectionReason.INVALID_MESSAGE, (invalidKeyboard as RemoteDispatchResult.Rejected).reason)
        assertEquals(RemoteRejectionReason.INVALID_MESSAGE, (invalidDelta as RemoteDispatchResult.Rejected).reason)
        val state = server.state.value
        assertEquals(4, state.rejectedMessages)
        assertEquals(0, state.processedMessages)
        assertEquals(4, state.recentEvents.count { it is LanRemoteEvent.MessageRejected })
    }

    @Test
    fun server_revokesSingleSessionAndKicksDeviceInstantly() {
        val clock = MutableClock()
        val server = newServer(clock)
        val phone = server.pairSuccess(deviceId = "iphone", deviceName = "iPhone")
        val mac = server.pairSuccess(deviceId = "macbook", deviceName = "MacBook")
        assertEquals(2, server.state.value.pairedDeviceCount)

        assertTrue(server.revokeSession(phone.sessionId))
        assertFalse(server.revokeSession(phone.sessionId))
        val revokedResult = server.handleMessage(
            phone.sessionId,
            "192.168.1.42",
            RemoteControlMessage.Heartbeat(1L, clock.nowMs),
        )
        assertEquals(RemoteRejectionReason.SESSION_REVOKED, (revokedResult as RemoteDispatchResult.Rejected).reason)

        assertEquals(1, server.kickDevice("macbook"))
        assertEquals(0, server.kickDevice("macbook"))
        val kickedResult = server.handleMessage(
            mac.sessionId,
            "192.168.1.42",
            RemoteControlMessage.Heartbeat(2L, clock.nowMs),
        )
        assertEquals(RemoteRejectionReason.SESSION_REVOKED, (kickedResult as RemoteDispatchResult.Rejected).reason)
        assertEquals(0, server.state.value.pairedDeviceCount)
        assertEquals(2, server.state.value.recentEvents.count { it is LanRemoteEvent.DeviceRevoked })
    }

    @Test
    fun server_revokeAllClearsAllDevices() {
        val clock = MutableClock()
        val server = newServer(clock)
        server.pairSuccess(deviceId = "iphone", deviceName = "iPhone")
        server.pairSuccess(deviceId = "macbook", deviceName = "MacBook")
        server.pairSuccess(deviceId = "pixel", deviceName = "Pixel")
        assertEquals(3, server.state.value.pairedDeviceCount)

        assertEquals(3, server.revokeAll())
        assertEquals(0, server.state.value.pairedDeviceCount)
        assertEquals(3, server.state.value.recentEvents.count { it is LanRemoteEvent.DeviceRevoked })
    }

    @Test
    fun server_kickFreesSlotForNewCompanionDevice() {
        val clock = MutableClock()
        val server = newServer(clock)
        server.pairSuccess(deviceId = "iphone", deviceName = "iPhone")
        server.pairSuccess(deviceId = "macbook", deviceName = "MacBook")
        server.pairSuccess(deviceId = "pixel", deviceName = "Pixel")

        val pin = server.startPairing()
        val fourth = server.pairDevice("192.168.1.60", pin.pin, "ipad", "iPad")
        assertTrue(fourth is PairingOutcome.Failure)
        assertEquals(PairingFailureReason.MAX_DEVICES_REACHED, (fourth as PairingOutcome.Failure).reason)
        assertEquals(3, server.state.value.pairedDeviceCount)

        assertEquals(1, server.kickDevice("pixel"))
        // The failed pairing did not consume the PIN, so the new device can use it.
        val replacement = server.pairDevice(
            "192.168.1.60",
            pin.pin,
            "ipad",
            "iPad",
            RemoteDevicePermission.FULL_CONTROL,
        )
        assertTrue(replacement is PairingOutcome.Success)
        assertEquals(3, server.state.value.pairedDeviceCount)
        assertTrue(server.state.value.devices.any { it.deviceId == "ipad" })
    }

    @Test
    fun server_updatePermissionTogglesFullControlAccess() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess(permission = RemoteDevicePermission.INPUT_ONLY)
        val beam = RemoteControlMessage.BeamUrl("https://example.com", "Example")

        val denied = server.handleMessage(success.sessionId, "192.168.1.42", beam)
        assertEquals(RemoteRejectionReason.PERMISSION_DENIED, (denied as RemoteDispatchResult.Rejected).reason)

        val updated = server.updatePermission(success.sessionId, RemoteDevicePermission.FULL_CONTROL)
        assertNotNull(updated)
        assertEquals(RemoteDevicePermission.FULL_CONTROL, server.state.value.devices.single().permission)

        val allowed = server.handleMessage(success.sessionId, "192.168.1.42", beam)
        assertTrue(allowed is RemoteDispatchResult.Accepted)
    }

    // ── Per-session rate limiting ────────────────────────────────────────

    @Test
    fun server_rateLimitsFloodPerSessionAndRecoversAfterWindow() {
        val clock = MutableClock()
        val server = newServer(clock, maxMessagesPerWindow = 3, rateLimitWindowMs = 1_000L)
        val success = server.pairSuccess()

        repeat(3) { seq ->
            val result = server.handleMessage(
                success.sessionId,
                "192.168.1.42",
                RemoteControlMessage.Heartbeat(seq.toLong(), clock.nowMs),
            )
            assertTrue("Message $seq should be accepted", result is RemoteDispatchResult.Accepted)
        }
        val flood = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.Heartbeat(99L, clock.nowMs),
        )
        assertEquals(RemoteRejectionReason.RATE_LIMITED, (flood as RemoteDispatchResult.Rejected).reason)
        assertEquals(3, server.state.value.processedMessages)
        assertEquals(1, server.state.value.rejectedMessages)
        assertEquals(1, server.state.value.rateLimitedMessages)
        assertEquals(RemoteRejectionReason.RATE_LIMITED, server.state.value.lastRejectionReason)

        clock.advance(1_001L)
        val recovered = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.Heartbeat(100L, clock.nowMs),
        )
        assertTrue(recovered is RemoteDispatchResult.Accepted)
        assertEquals(4, server.state.value.processedMessages)
        assertEquals(1, server.state.value.rateLimitedMessages)
    }

    @Test
    fun server_rateLimitIsIndependentPerPairedDevice() {
        val clock = MutableClock()
        val server = newServer(clock, maxMessagesPerWindow = 2, rateLimitWindowMs = 1_000L)
        val phone = server.pairSuccess(deviceId = "iphone", deviceName = "iPhone")
        val mac = server.pairSuccess(deviceId = "macbook", deviceName = "MacBook")

        repeat(2) { seq ->
            assertTrue(
                server.handleMessage(
                    phone.sessionId,
                    "192.168.1.42",
                    RemoteControlMessage.Heartbeat(seq.toLong(), clock.nowMs),
                ) is RemoteDispatchResult.Accepted,
            )
        }
        val phoneFlood = server.handleMessage(
            phone.sessionId,
            "192.168.1.42",
            RemoteControlMessage.Heartbeat(9L, clock.nowMs),
        )
        assertEquals(RemoteRejectionReason.RATE_LIMITED, (phoneFlood as RemoteDispatchResult.Rejected).reason)

        val macMessage = server.handleMessage(
            mac.sessionId,
            "192.168.1.43",
            RemoteControlMessage.Heartbeat(1L, clock.nowMs),
        )
        assertTrue(macMessage is RemoteDispatchResult.Accepted)
    }

    @Test
    fun server_eventHistoryIsBoundedToConfiguredCapacity() {
        val clock = MutableClock()
        val server = newServer(clock, maxMessagesPerWindow = 500)
        val success = server.pairSuccess()
        val historySize = LanRemoteControlServerLogic.MAX_EVENT_HISTORY

        repeat(historySize + 15) { seq ->
            val result = server.handleMessage(
                success.sessionId,
                "192.168.1.42",
                RemoteControlMessage.Heartbeat(seq.toLong(), clock.nowMs),
            )
            assertTrue(result is RemoteDispatchResult.Accepted)
        }
        val state = server.state.value
        assertEquals(historySize, state.recentEvents.size)
        assertTrue(state.lastEvent is LanRemoteEvent.HeartbeatReceived)
        assertEquals((historySize + 14).toLong(), (state.lastEvent as LanRemoteEvent.HeartbeatReceived).clientSeq)
    }

    // ── Signed request pipeline end-to-end ───────────────────────────────

    @Test
    fun server_signedRequestEndToEndDispatchesAuraCommand() {
        val clock = MutableClock()
        val dispatched = mutableListOf<AuraCommand>()
        val server = newServer(clock, onAuraCommand = { command, _ -> dispatched.add(command) })
        val success = server.pairSuccess(permission = RemoteDevicePermission.FULL_CONTROL)
        val payload = RemoteControlMessage.encode(
            RemoteControlMessage.ExecuteAuraCommand(
                """{"name":"set_display_brightness","parameters":{"percent":70}}""",
            ),
        )
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = payload,
            timestampMs = clock.nowMs,
            nonce = "signed-1",
        )

        val result = server.handleSignedRequest(request, "192.168.1.42")

        assertTrue(result is RemoteDispatchResult.Accepted)
        result as RemoteDispatchResult.Accepted
        val command = result.auraCommand
        assertTrue(command is SetDisplayBrightnessCommand)
        assertEquals(70, (command as SetDisplayBrightnessCommand).percent)
        assertEquals(listOf(command), dispatched)
        assertEquals(1, server.state.value.commandsDispatched)
        assertEquals(1, server.state.value.processedMessages)
    }

    @Test
    fun server_signedRequestReplayIsRejectedAndRecorded() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        val payload = RemoteControlMessage.encode(RemoteControlMessage.Heartbeat(1L, clock.nowMs))
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = payload,
            timestampMs = clock.nowMs,
            nonce = "replay-nonce",
        )

        assertTrue(server.handleSignedRequest(request, "192.168.1.42") is RemoteDispatchResult.Accepted)
        val replay = server.handleSignedRequest(request, "192.168.1.42")
        assertEquals(RemoteRejectionReason.REPLAY_NONCE, (replay as RemoteDispatchResult.Rejected).reason)
        val state = server.state.value
        assertEquals(1, state.processedMessages)
        assertEquals(1, state.rejectedMessages)
        val event = state.lastEvent as LanRemoteEvent.MessageRejected
        assertEquals(RemoteRejectionReason.REPLAY_NONCE, event.reason)
    }

    @Test
    fun server_signedRequestTamperedSignatureRejectedAndDoesNotBurnNonce() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        val payload = RemoteControlMessage.encode(RemoteControlMessage.KeyboardText(text = "ok"))
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = payload,
            timestampMs = clock.nowMs,
            nonce = "tamper-nonce",
        )
        val tampered = request.copy(signature = flipFirstHexChar(request.signature))

        val rejected = server.handleSignedRequest(tampered, "192.168.1.42")
        assertEquals(RemoteRejectionReason.INVALID_SIGNATURE, (rejected as RemoteDispatchResult.Rejected).reason)
        assertEquals(1, server.state.value.rejectedMessages)

        val accepted = server.handleSignedRequest(request, "192.168.1.42")
        assertTrue(accepted is RemoteDispatchResult.Accepted)
        assertEquals(1, server.state.value.processedMessages)
    }

    @Test
    fun server_signedRequestInvalidPayloadRejected() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = "not a remote control message",
            timestampMs = clock.nowMs,
            nonce = "bad-payload",
        )

        val result = server.handleSignedRequest(request, "192.168.1.42")
        assertEquals(RemoteRejectionReason.INVALID_MESSAGE, (result as RemoteDispatchResult.Rejected).reason)
        val state = server.state.value
        assertEquals(1, state.rejectedMessages)
        assertEquals(0, state.processedMessages)
    }

    @Test
    fun server_signedRequestNonLanPeerRejectedWithoutBurningNonce() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        val payload = RemoteControlMessage.encode(RemoteControlMessage.Heartbeat(5L, clock.nowMs))
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = payload,
            timestampMs = clock.nowMs,
            nonce = "lan-nonce",
        )

        val rejected = server.handleSignedRequest(request, "198.51.100.9")
        assertEquals(RemoteRejectionReason.NON_LAN_PEER, (rejected as RemoteDispatchResult.Rejected).reason)
        assertEquals(1, server.state.value.rejectedMessages)

        val accepted = server.handleSignedRequest(request, "192.168.1.42")
        assertTrue(accepted is RemoteDispatchResult.Accepted)
    }

    @Test
    fun server_signedRequestFromRevokedSessionRejected() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        val payload = RemoteControlMessage.encode(RemoteControlMessage.Heartbeat(1L, clock.nowMs))
        val request = signedRequest(
            session = success.session,
            token = success.sessionToken,
            payload = payload,
            timestampMs = clock.nowMs,
            nonce = "revoked-nonce",
        )
        assertEquals(1, server.kickDevice(success.session.deviceId))

        val result = server.handleSignedRequest(request, "192.168.1.42")
        assertEquals(RemoteRejectionReason.SESSION_REVOKED, (result as RemoteDispatchResult.Rejected).reason)
        assertEquals(1, server.state.value.rejectedMessages)
    }

    @Test
    fun server_handleEncodedMessageDecodesValidJsonAndRejectsMalformed() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        val json = RemoteControlMessage.encode(RemoteControlMessage.KeyboardText(text = "encoded"))

        val accepted = server.handleEncodedMessage(success.sessionId, "192.168.1.42", json)
        assertTrue(accepted is RemoteDispatchResult.Accepted)
        val rejected = server.handleEncodedMessage(success.sessionId, "192.168.1.42", "{not valid")
        assertEquals(RemoteRejectionReason.INVALID_MESSAGE, (rejected as RemoteDispatchResult.Rejected).reason)
        assertEquals(1, server.state.value.processedMessages)
        assertEquals(1, server.state.value.rejectedMessages)
    }

    @Test
    fun server_refreshPrunesExpiredSessionsAndReportsExpiredMessages() {
        val clock = MutableClock()
        val server = newServer(clock)
        val success = server.pairSuccess()
        assertEquals(1, server.state.value.pairedDeviceCount)

        clock.advance(RemotePairingManager.DEFAULT_SESSION_TTL_MS)
        val refreshed = server.refresh()
        assertEquals(0, refreshed.pairedDeviceCount)
        assertTrue(refreshed.devices.isEmpty())

        val expiredResult = server.handleMessage(
            success.sessionId,
            "192.168.1.42",
            RemoteControlMessage.Heartbeat(1L, clock.nowMs),
        )
        assertEquals(RemoteRejectionReason.SESSION_EXPIRED, (expiredResult as RemoteDispatchResult.Rejected).reason)
    }

    @Test
    fun server_pairingFailureUpdatesLockoutStateAndStateFlow() {
        val clock = MutableClock()
        val server = newServer(clock)
        val pin = server.startPairing()
        val wrong = wrongPinFor(pin.pin)
        repeat(5) {
            val outcome = server.pairDevice("192.168.1.42", wrong, "iphone", "iPhone")
            assertTrue(outcome is PairingOutcome.Failure)
        }
        val state = server.state.value
        assertTrue(state.pairingLockedOut)
        assertEquals(5, state.pairingFailedAttempts)
        assertFalse(server.state.value.devices.isNotEmpty())
    }

    @Test
    fun server_threeDevicesCanBePairedWithMixedPermissions() {
        val clock = MutableClock()
        val server = newServer(clock)
        val iphone = server.pairSuccess(
            peerIp = "192.168.1.10",
            deviceId = "iphone",
            deviceName = "iPhone 15 Pro",
            permission = RemoteDevicePermission.INPUT_ONLY,
        )
        val macbook = server.pairSuccess(
            peerIp = "192.168.1.11",
            deviceId = "macbook",
            deviceName = "MacBook Pro",
            permission = RemoteDevicePermission.FULL_CONTROL,
        )
        val pixel = server.pairSuccess(
            peerIp = "10.0.0.44",
            deviceId = "pixel",
            deviceName = "Pixel 9",
            permission = RemoteDevicePermission.FULL_CONTROL,
        )
        val state = server.state.value
        assertEquals(3, state.pairedDeviceCount)
        assertFalse(state.hasCapacity)
        assertEquals(setOf("iphone", "macbook", "pixel"), state.devices.map { it.deviceId }.toSet())
        assertEquals(
            RemoteDevicePermission.INPUT_ONLY,
            state.devices.first { it.sessionId == iphone.sessionId }.permission,
        )
        assertEquals(RemoteDevicePermission.FULL_CONTROL, state.devices.first { it.sessionId == macbook.sessionId }.permission)
        assertEquals(RemoteDevicePermission.FULL_CONTROL, state.devices.first { it.sessionId == pixel.sessionId }.permission)
        assertEquals(3, server.pairingManager.sessions().size)
        // Distinct Source IPs and devices all route independently.
        assertTrue(
            server.handleMessage(pixel.sessionId, "10.0.0.44", RemoteControlMessage.TrackpadDelta(1f, 1f))
                is RemoteDispatchResult.Accepted,
        )
        assertTrue(
            server.handleMessage(macbook.sessionId, "192.168.1.11", RemoteControlMessage.Heartbeat(1L, clock.nowMs))
                is RemoteDispatchResult.Accepted,
        )
        assertTrue(
            server.handleMessage(iphone.sessionId, "192.168.1.10", RemoteControlMessage.MediaKey(MediaAction.PAUSE))
                is RemoteDispatchResult.Accepted,
        )
        assertEquals(3, server.state.value.processedMessages)
    }
}
