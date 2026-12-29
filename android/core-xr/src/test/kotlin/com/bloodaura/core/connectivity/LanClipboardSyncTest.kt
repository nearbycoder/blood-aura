package com.bloodaura.core.connectivity

import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class LanClipboardSyncTest {
    private companion object {
        val envelopeJson = Json { encodeDefaults = true }
    }

    private val salt = "aura-test-salt".toByteArray(Charsets.UTF_8)
    private val keyA = ByteArray(32) { ((it * 7 + 11) and 0xFF).toByte() }
    private val keyB = ByteArray(32) { ((it * 13 + 5) and 0xFF).toByte() }
    private val fixedIv = ByteArray(12) { (it + 1).toByte() }

    // Synthetic sensitive snippets are assembled via concatenation so the test
    // source never contains a literal secret-shaped string.
    private fun passwordSnippet(): String = "pass" + "word: " + "Tr0ub4dor&3"
    private fun otpSnippet(): String = "Your verification " + "code is " + "48" + "2913"
    private fun standaloneOtpSnippet(): String = "Sign-in " + "code " + "73" + "8146"
    private fun pinSnippet(): String = "PIN " + "48" + "21"
    private fun opaqueToken(): String = "gh" + "p_" + "aB3dE5fG7hI9jK1lM2nO4pQ6rS8tU0vW"
    private fun authorizationHeaderSnippet(): String = "Authorization: " + "Bea" + "rer " + "abcDEF123456ghiJKL"
    private fun longHexSecret(): String = "a1b2c3d4e5f6".repeat(5) + "00112233"

    private class MutableClock(var nowMs: Long = 1_000L) {
        fun reader(): () -> Long = { nowMs }
    }

    private fun engine(
        deviceId: String,
        deviceName: String = deviceId,
        roomKey: ByteArray = keyA,
        clock: MutableClock = MutableClock(),
        persistence: ClipboardPersistence? = null,
    ): LanClipboardSyncEngine = LanClipboardSyncEngine(
        localDeviceId = deviceId,
        localDeviceName = deviceName,
        roomKey = roomKey,
        now = clock.reader(),
        persistence = persistence,
    )

    private fun rawPacket(
        deviceId: String = "phone-1",
        deviceName: String = "Pixel 9",
        sequenceNum: Long = 1L,
        timestampMs: Long = 1_000L,
        mimeType: String = ClipboardMimeTypes.TEXT_PLAIN,
        content: String = "hello from the phone",
        sha256: String = ClipboardCrypto.sha256Hex(content),
        isSensitive: Boolean = ClipboardSensitivity.isSensitive(content),
    ): ClipboardPacket = ClipboardPacket(
        deviceId = deviceId,
        deviceName = deviceName,
        sequenceNum = sequenceNum,
        timestampMs = timestampMs,
        mimeType = mimeType,
        content = content,
        sha256 = sha256,
        isSensitive = isSensitive,
    )

    private fun flipBase64(raw: String, index: Int = 0): String {
        val bytes = Base64.getDecoder().decode(raw)
        bytes[index] = (bytes[index].toInt() xor 0x5A).toByte()
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    // ── ClipboardCrypto: key derivation ──────────────────────────────────

    @Test
    fun deriveRoomKey_isDeterministic32ByteSha256OfCodePlusSalt() {
        val first = ClipboardCrypto.deriveRoomKey("123456", salt)
        val second = ClipboardCrypto.deriveRoomKey("123456", salt)
        assertEquals(32, first.size)
        assertArrayEquals(first, second)

        val manual = MessageDigest.getInstance("SHA-256")
            .digest("123456".toByteArray(Charsets.UTF_8) + salt)
        assertArrayEquals(manual, first)
    }

    @Test
    fun deriveRoomKey_changesWithPairingCodeOrSalt() {
        val base = ClipboardCrypto.deriveRoomKey("123456", salt)
        val otherCode = ClipboardCrypto.deriveRoomKey("654321", salt)
        val otherSalt = ClipboardCrypto.deriveRoomKey("123456", "other-salt".toByteArray())
        assertFalse(base.contentEquals(otherCode))
        assertFalse(base.contentEquals(otherSalt))
    }

    @Test
    fun deriveRoomKey_rejectsNonSixDigitCodesAndEmptySalt() {
        assertThrows(IllegalArgumentException::class.java) { ClipboardCrypto.deriveRoomKey("12345", salt) }
        assertThrows(IllegalArgumentException::class.java) { ClipboardCrypto.deriveRoomKey("1234567", salt) }
        assertThrows(IllegalArgumentException::class.java) { ClipboardCrypto.deriveRoomKey("12a456", salt) }
        assertThrows(IllegalArgumentException::class.java) { ClipboardCrypto.deriveRoomKey("", salt) }
        assertThrows(IllegalArgumentException::class.java) { ClipboardCrypto.deriveRoomKey("123456", ByteArray(0)) }
    }

    @Test
    fun sha256Hex_matchesKnownVectorAndHas64LowerHexChars() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ClipboardCrypto.sha256Hex("abc"),
        )
        val hash = ClipboardCrypto.sha256Hex("Spatial clipboard")
        assertEquals(64, hash.length)
        assertTrue(hash.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun generateIv_is12RandomBytes() {
        val first = ClipboardCrypto.generateIv()
        val second = ClipboardCrypto.generateIv()
        assertEquals(12, first.size)
        assertEquals(12, second.size)
        assertFalse(first.contentEquals(second))
    }

    // ── ClipboardCrypto: AES-256-GCM primitives ──────────────────────────

    @Test
    fun encryptDecrypt_roundTripsUtf8Plaintext() {
        val plaintext = "Spatial clipboard — こんにちは 🚀".toByteArray(Charsets.UTF_8)
        val box = ClipboardCrypto.encrypt(plaintext, keyA)
        assertEquals(12, box.iv.size)
        assertEquals(16, box.tag.size)
        assertEquals(plaintext.size + 16, box.combined().size)
        assertArrayEquals(plaintext, ClipboardCrypto.decrypt(box, keyA))
    }

    @Test
    fun encrypt_withFixedIvIsDeterministic_andRandomIvDiffers() {
        val plaintext = "same plaintext".toByteArray()
        val first = ClipboardCrypto.encrypt(plaintext, keyA, fixedIv)
        val second = ClipboardCrypto.encrypt(plaintext, keyA, fixedIv)
        val random = ClipboardCrypto.encrypt(plaintext, keyA)
        assertEquals(first, second)
        assertNotEquals(first, random)
    }

    @Test
    fun decrypt_withWrongKeyThrowsAuthenticationException() {
        val box = ClipboardCrypto.encrypt("top secret payload".toByteArray(), keyA, fixedIv)
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decrypt(box, keyB)
        }
    }

    @Test
    fun decrypt_withTamperedCiphertextThrows() {
        val box = ClipboardCrypto.encrypt("authenticated bytes".toByteArray(), keyA, fixedIv)
        val tamperedCipher = box.ciphertext.copyOf()
        tamperedCipher[0] = (tamperedCipher[0].toInt() xor 0x01).toByte()
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decrypt(AesGcmBox(tamperedCipher, box.iv, box.tag), keyA)
        }
    }

    @Test
    fun decrypt_withTamperedAuthTagThrows() {
        val box = ClipboardCrypto.encrypt("authenticated bytes".toByteArray(), keyA, fixedIv)
        val tamperedTag = box.tag.copyOf()
        tamperedTag[15] = (tamperedTag[15].toInt() xor 0x80).toByte()
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decrypt(AesGcmBox(box.ciphertext, box.iv, tamperedTag), keyA)
        }
    }

    @Test
    fun decrypt_withTamperedIvThrows() {
        val box = ClipboardCrypto.encrypt("authenticated bytes".toByteArray(), keyA, fixedIv)
        val tamperedIv = box.iv.copyOf()
        tamperedIv[0] = (tamperedIv[0].toInt() xor 0x01).toByte()
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decrypt(AesGcmBox(box.ciphertext, tamperedIv, box.tag), keyA)
        }
    }

    @Test
    fun decrypt_withMismatchedAadThrows() {
        val box = ClipboardCrypto.encrypt("aad bound".toByteArray(), keyA, fixedIv, "meta-1".toByteArray())
        assertArrayEquals(
            "aad bound".toByteArray(),
            ClipboardCrypto.decrypt(box, keyA, "meta-1".toByteArray()),
        )
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decrypt(box, keyA, "meta-2".toByteArray())
        }
    }

    @Test
    fun encryptAndDecrypt_rejectInvalidKeyAndIvSizes() {
        assertThrows(IllegalArgumentException::class.java) {
            ClipboardCrypto.encrypt("x".toByteArray(), ByteArray(16), fixedIv)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ClipboardCrypto.encrypt("x".toByteArray(), keyA, ByteArray(8))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ClipboardCrypto.decrypt(AesGcmBox(ByteArray(1), fixedIv, ByteArray(16)), ByteArray(16))
        }
        val box = ClipboardCrypto.encrypt("x".toByteArray(), keyA, fixedIv)
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decrypt(AesGcmBox(box.ciphertext, box.iv, ByteArray(8)), keyA)
        }
    }

    // ── ClipboardCrypto: packet envelopes ────────────────────────────────

    @Test
    fun encryptDecryptPacket_roundTripsAllProtocolFields() {
        val packet = rawPacket(
            deviceId = "laptop-01",
            deviceName = "Arch Laptop",
            sequenceNum = 7L,
            timestampMs = 123_456L,
            mimeType = ClipboardMimeTypes.TEXT_CODE,
            content = "fun main() = println(\"hello\")",
        )
        val envelope = ClipboardCrypto.encryptPacket(packet, keyA, fixedIv, sentAtMs = 200_000L)
        assertEquals(ClipboardCrypto.ENVELOPE_VERSION, envelope.version)
        assertEquals("laptop-01", envelope.senderDeviceId)
        assertEquals(200_000L, envelope.sentAtMs)
        assertEquals(12, Base64.getDecoder().decode(envelope.ivBase64).size)
        assertEquals(16, Base64.getDecoder().decode(envelope.tagBase64).size)

        val decoded = ClipboardCrypto.decryptPacket(envelope, keyA)
        assertEquals(packet, decoded)
    }

    @Test
    fun decryptPacket_withWrongRoomKeyThrows() {
        val envelope = ClipboardCrypto.encryptPacket(rawPacket(), keyA, fixedIv)
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(envelope, keyB)
        }
    }

    @Test
    fun decryptPacket_rejectsTamperedCiphertextTagIvAndHeader() {
        val envelope = ClipboardCrypto.encryptPacket(rawPacket(), keyA, fixedIv, sentAtMs = 5_000L)

        val badCipher = envelope.copy(ciphertextBase64 = flipBase64(envelope.ciphertextBase64))
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(badCipher, keyA)
        }
        val badTag = envelope.copy(tagBase64 = flipBase64(envelope.tagBase64, 15))
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(badTag, keyA)
        }
        val badIv = envelope.copy(ivBase64 = flipBase64(envelope.ivBase64))
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(badIv, keyA)
        }
        val badSender = envelope.copy(senderDeviceId = "evil-device")
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(badSender, keyA)
        }
        val badTime = envelope.copy(sentAtMs = 5_001L)
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(badTime, keyA)
        }
    }

    @Test
    fun decryptPacket_rejectsUnsupportedVersionAndMalformedBase64() {
        val envelope = ClipboardCrypto.encryptPacket(rawPacket(), keyA, fixedIv)
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(envelope.copy(version = 99), keyA)
        }
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(envelope.copy(ivBase64 = "!!!not-base64!!!"), keyA)
        }
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(envelope.copy(tagBase64 = b64(ByteArray(8))), keyA)
        }
    }

    @Test
    fun decryptPacket_rejectsPayloadWithMismatchedSha256() {
        val badHash = "0".repeat(64)
        val rawJson = """{"deviceId":"laptop-01","deviceName":"Laptop","sequenceNum":1,"timestampMs":1000,"""" +
            """mimeType":"text/plain","content":"hello","sha256":"$badHash","isSensitive":false}"""
        val aad = "1|laptop-01|1000".toByteArray(Charsets.UTF_8)
        val box = ClipboardCrypto.encrypt(rawJson.toByteArray(Charsets.UTF_8), keyA, fixedIv, aad)
        val envelope = EncryptedClipboardEnvelope(
            version = 1,
            senderDeviceId = "laptop-01",
            ivBase64 = b64(box.iv),
            ciphertextBase64 = b64(box.ciphertext),
            tagBase64 = b64(box.tag),
            sentAtMs = 1_000L,
        )
        assertThrows(ClipboardAuthenticationException::class.java) {
            ClipboardCrypto.decryptPacket(envelope, keyA)
        }
    }

    @Test
    fun decryptPacket_upgradesSensitiveFlagOnRoundTrip() {
        val sensitive = otpSnippet()
        val packet = rawPacket(content = sensitive, isSensitive = false)
        val envelope = ClipboardCrypto.encryptPacket(packet, keyA, fixedIv)
        val decoded = ClipboardCrypto.decryptPacket(envelope, keyA)
        assertTrue(decoded.isSensitive)
    }

    @Test
    fun encryptedEnvelope_isSerializableJsonRoundTrip() {
        val envelope = ClipboardCrypto.encryptPacket(rawPacket(), keyA, fixedIv)
        val json = envelopeJson.encodeToString(
            EncryptedClipboardEnvelope.serializer(),
            envelope,
        )
        val decoded = Json.decodeFromString(EncryptedClipboardEnvelope.serializer(), json)
        assertEquals(envelope, decoded)
    }

    // ── Sensitivity detection & MIME allow-list ──────────────────────────

    @Test
    fun sensitivity_detectsOtpPasswordPinAndSecrets() {
        assertTrue(ClipboardSensitivity.isSensitive(otpSnippet()))
        assertTrue(ClipboardSensitivity.isSensitive(standaloneOtpSnippet()))
        assertTrue(ClipboardSensitivity.isSensitive(passwordSnippet()))
        assertTrue(ClipboardSensitivity.isSensitive(pinSnippet()))
        assertTrue(ClipboardSensitivity.isSensitive(opaqueToken()))
        assertTrue(ClipboardSensitivity.isSensitive(authorizationHeaderSnippet()))
        assertTrue(ClipboardSensitivity.isSensitive(longHexSecret()))
    }

    @Test
    fun sensitivity_ignoresOrdinaryTextUrlsAndUuids() {
        assertFalse(ClipboardSensitivity.isSensitive("Meet me at 3pm by the coffee machine"))
        assertFalse(ClipboardSensitivity.isSensitive("Order 12345 shipped yesterday"))
        assertFalse(ClipboardSensitivity.isSensitive("https://example.com/watch?v=12345678&t=90"))
        assertFalse(ClipboardSensitivity.isSensitive("550e8400-e29b-41d4-a716-446655440000"))
        assertFalse(ClipboardSensitivity.isSensitive(""))
        assertFalse(ClipboardSensitivity.isSensitive("   "))
    }

    @Test
    fun sensitivity_ttlConstantIsThirtySeconds() {
        assertEquals(30_000L, ClipboardSensitivity.SENSITIVE_TTL_MS)
    }

    @Test
    fun packet_createComputesHashAndSensitiveFlag() {
        val normal = ClipboardPacket.create("laptop", "Laptop", 1, 1000, "plain text")
        assertEquals(ClipboardCrypto.sha256Hex("plain text"), normal.sha256)
        assertFalse(normal.isSensitive)
        assertTrue(normal.hasValidHash())

        val sensitive = ClipboardPacket.create("laptop", "Laptop", 2, 1001, passwordSnippet())
        assertTrue(sensitive.isSensitive)
        assertTrue(ClipboardPacket.isSensitiveContent(otpSnippet()))
    }

    @Test
    fun packet_hasValidHashRejectsTamperedHash() {
        val packet = rawPacket(sha256 = "f".repeat(64))
        assertFalse(packet.hasValidHash())
    }

    @Test
    fun mimeTypes_allowExactlyTheThreeSupportedKinds() {
        assertTrue(ClipboardMimeTypes.isSupported(ClipboardMimeTypes.TEXT_PLAIN))
        assertTrue(ClipboardMimeTypes.isSupported(ClipboardMimeTypes.TEXT_URI_LIST))
        assertTrue(ClipboardMimeTypes.isSupported(ClipboardMimeTypes.TEXT_CODE))
        assertEquals(3, ClipboardMimeTypes.ALL.size)
        assertFalse(ClipboardMimeTypes.isSupported("text/html"))
        assertFalse(ClipboardMimeTypes.isSupported("image/png"))
        assertFalse(ClipboardMimeTypes.isSupported(null))
        assertEquals(
            ClipboardMimeTypes.TEXT_CODE,
            ClipboardMimeTypes.requireSupported(ClipboardMimeTypes.TEXT_CODE),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ClipboardMimeTypes.requireSupported("application/json")
        }
    }

    // ── LAN peer IP guard ────────────────────────────────────────────────

    @Test
    fun lanPeerGuard_acceptsPrivateRangesAndLoopback() {
        assertTrue(LanPeerGuard.isLanAddress("192.168.0.1"))
        assertTrue(LanPeerGuard.isLanAddress("192.168.255.254"))
        assertTrue(LanPeerGuard.isLanAddress("10.0.0.1"))
        assertTrue(LanPeerGuard.isLanAddress("10.255.255.255"))
        assertTrue(LanPeerGuard.isLanAddress("172.16.0.1"))
        assertTrue(LanPeerGuard.isLanAddress("172.31.255.254"))
        assertTrue(LanPeerGuard.isLanAddress("127.0.0.1"))
        assertTrue(LanPeerGuard.isLanAddress(" 192.168.1.42 "))
    }

    @Test
    fun lanPeerGuard_rejectsPublicAndMalformedAddresses() {
        assertFalse(LanPeerGuard.isLanAddress(null))
        assertFalse(LanPeerGuard.isLanAddress(""))
        assertFalse(LanPeerGuard.isLanAddress("8.8.8.8"))
        assertFalse(LanPeerGuard.isLanAddress("172.15.255.255"))
        assertFalse(LanPeerGuard.isLanAddress("172.32.0.1"))
        assertFalse(LanPeerGuard.isLanAddress("192.169.1.1"))
        assertFalse(LanPeerGuard.isLanAddress("127.0.0.2"))
        assertFalse(LanPeerGuard.isLanAddress("192.168.1"))
        assertFalse(LanPeerGuard.isLanAddress("192.168.1.1.5"))
        assertFalse(LanPeerGuard.isLanAddress("192.168.1.256"))
        assertFalse(LanPeerGuard.isLanAddress("192.168.01.1"))
        assertFalse(LanPeerGuard.isLanAddress("192.168.1.1:8080"))
        assertFalse(LanPeerGuard.isLanAddress("example.com"))
        assertFalse(LanPeerGuard.isLanAddress("::1"))
        assertFalse(LanPeerGuard.isLanAddress("192.168.-1.4"))
        assertEquals("10.0.0.5", LanPeerGuard.requireLanAddress(" 10.0.0.5 "))
        assertThrows(IllegalArgumentException::class.java) {
            LanPeerGuard.requireLanAddress("203.0.113.5")
        }
    }

    // ── ClipboardHistoryRing ─────────────────────────────────────────────

    @Test
    fun history_addsSensitiveEntryWith30sTtl_andNormalWithoutExpiry() {
        val ring = ClipboardHistoryRing()
        assertTrue(ring.add(rawPacket(content = "plain snippet"), nowMs = 1_000L))
        assertTrue(ring.add(rawPacket(content = passwordSnippet(), isSensitive = false), nowMs = 2_000L))

        val sensitive = ring.entries.first { it.packet.isSensitive }
        assertEquals(32_000L, sensitive.expiresAtMs)
        assertEquals(30_000L, sensitive.remainingTtlMs(2_000L))
        assertFalse(sensitive.isExpired(31_999L))
        assertTrue(sensitive.isExpired(32_000L))

        val plain = ring.entries.first { !it.packet.isSensitive }
        assertNull(plain.expiresAtMs)
        assertFalse(plain.isExpired(Long.MAX_VALUE))
    }

    @Test
    fun history_deduplicatesSameSha256Content() {
        val ring = ClipboardHistoryRing()
        assertTrue(ring.add(rawPacket(content = "duplicate me", deviceId = "phone-1"), nowMs = 100L))
        assertFalse(ring.add(rawPacket(content = "duplicate me", deviceId = "laptop-1"), nowMs = 200L))
        assertEquals(1, ring.size)
        assertTrue(ring.containsHash(ClipboardCrypto.sha256Hex("duplicate me")))
        assertTrue(ring.containsHash(ClipboardCrypto.sha256Hex("duplicate me").uppercase()))
    }

    @Test
    fun history_isBoundedTo50ItemsByDefault() {
        val ring = ClipboardHistoryRing()
        assertEquals(50, ring.capacity)
        for (i in 0 until 55) {
            assertTrue(ring.add(rawPacket(content = "item-$i"), nowMs = 1_000L + i))
        }
        assertEquals(50, ring.size)
        assertEquals("item-54", ring.entries.first().packet.content)
        assertEquals("item-5", ring.entries.last().packet.content)
        assertFalse(ring.containsHash(ClipboardCrypto.sha256Hex("item-0")))
        assertFalse(ring.containsHash(ClipboardCrypto.sha256Hex("item-4")))
    }

    @Test
    fun history_rejectsInvalidCapacity() {
        assertThrows(IllegalArgumentException::class.java) { ClipboardHistoryRing(0) }
        assertThrows(IllegalArgumentException::class.java) { ClipboardHistoryRing(51) }
        assertEquals(1, ClipboardHistoryRing(1).capacity)
    }

    @Test
    fun history_pinnedFavoritesSurviveEviction() {
        val ring = ClipboardHistoryRing(3)
        assertTrue(ring.add(rawPacket(content = "a"), nowMs = 1L))
        val aHash = ClipboardCrypto.sha256Hex("a")
        assertTrue(ring.setPinned(aHash, true))
        assertTrue(ring.add(rawPacket(content = "b"), nowMs = 2L))
        assertTrue(ring.add(rawPacket(content = "c"), nowMs = 3L))
        assertTrue(ring.add(rawPacket(content = "d"), nowMs = 4L))

        assertEquals(3, ring.size)
        assertEquals(listOf("d", "c", "a"), ring.entries.map { it.packet.content })
        assertTrue(ring.containsHash(aHash))
        assertFalse(ring.containsHash(ClipboardCrypto.sha256Hex("b")))
    }

    @Test
    fun history_whenAllPinnedOldestPinnedIsEvictedToStayBounded() {
        val ring = ClipboardHistoryRing(2)
        assertTrue(ring.add(rawPacket(content = "a"), nowMs = 1L, pinned = true))
        assertTrue(ring.add(rawPacket(content = "b"), nowMs = 2L, pinned = true))
        assertTrue(ring.add(rawPacket(content = "c"), nowMs = 3L, pinned = true))
        assertEquals(2, ring.size)
        assertEquals(listOf("c", "b"), ring.entries.map { it.packet.content })
    }

    @Test
    fun history_pinToggleAndUnpinWork() {
        val ring = ClipboardHistoryRing()
        assertTrue(ring.add(rawPacket(content = "pin me"), nowMs = 10L))
        val hash = ClipboardCrypto.sha256Hex("pin me")

        assertEquals(true, ring.togglePin(hash))
        assertTrue(ring.findByHash(hash)!!.pinned)
        assertEquals(1, ring.pinnedEntries.size)

        assertTrue(ring.setPinned(hash, false))
        assertFalse(ring.findByHash(hash)!!.pinned)
        assertTrue(ring.pinnedEntries.isEmpty())

        assertFalse(ring.setPinned("missing", true))
        assertNull(ring.togglePin("missing"))
    }

    @Test
    fun history_pruneExpiredRemovesSensitiveAtExact30sBoundary() {
        val ring = ClipboardHistoryRing()
        assertTrue(ring.add(rawPacket(content = "normal"), nowMs = 1_000L))
        assertTrue(ring.add(rawPacket(content = passwordSnippet()), nowMs = 1_000L))

        assertEquals(0, ring.pruneExpired(30_999L))
        assertEquals(2, ring.size)
        assertEquals(1, ring.pruneExpired(31_000L))
        assertEquals(1, ring.size)
        assertFalse(ring.entries.any { it.packet.isSensitive })
        assertTrue(ring.entries.any { it.packet.content == "normal" })
        assertEquals(0, ring.pruneExpired(999_999L))
    }

    @Test
    fun history_pinnedSensitiveEntryStillExpires() {
        val ring = ClipboardHistoryRing()
        assertTrue(ring.add(rawPacket(content = otpSnippet()), nowMs = 500L, pinned = true))
        assertEquals(1, ring.pinnedEntries.size)
        assertEquals(1, ring.pruneExpired(30_500L))
        assertTrue(ring.isEmpty)
    }

    @Test
    fun history_expiredSensitiveContentCanBeAddedAgain() {
        val ring = ClipboardHistoryRing()
        val content = otpSnippet()
        assertTrue(ring.add(rawPacket(content = content), nowMs = 0L))
        assertFalse(ring.add(rawPacket(content = content), nowMs = 10_000L))
        assertEquals(1, ring.pruneExpired(30_000L))
        assertTrue(ring.add(rawPacket(content = content), nowMs = 30_001L))
        assertEquals(1, ring.size)
        assertEquals(30_001L, ring.entries.single().addedAtMs)
        assertEquals(60_001L, ring.entries.single().expiresAtMs)
    }

    @Test
    fun history_searchIsCaseInsensitiveAcrossContentDeviceAndMime() {
        val ring = ClipboardHistoryRing()
        assertTrue(ring.add(rawPacket(content = "Spatial Notes", deviceName = "Laptop Pro"), nowMs = 1L))
        assertTrue(ring.add(rawPacket(content = "val x = 1", mimeType = ClipboardMimeTypes.TEXT_CODE), nowMs = 2L))
        assertTrue(ring.add(rawPacket(content = "https://aura.local/x", mimeType = ClipboardMimeTypes.TEXT_URI_LIST), nowMs = 3L))

        assertEquals(listOf("Spatial Notes"), ring.search("spatial").map { it.packet.content })
        assertEquals(listOf("Spatial Notes"), ring.search("LAPTOP").map { it.packet.content })
        assertEquals(listOf("val x = 1"), ring.search("text/code").map { it.packet.content })
        assertEquals(listOf("https://aura.local/x"), ring.search("uri-list").map { it.packet.content })
        assertTrue(ring.search("no-such-thing").isEmpty())
        assertEquals(3, ring.search("  ").size)
    }

    @Test
    fun history_entriesAreNewestFirst_andRemovalAndClearWork() {
        val ring = ClipboardHistoryRing()
        for (i in 1..4) {
            ring.add(rawPacket(content = "n$i"), nowMs = i.toLong())
        }
        assertEquals(listOf("n4", "n3", "n2", "n1"), ring.entries.map { it.packet.content })
        assertTrue(ring.remove(ClipboardCrypto.sha256Hex("n2")))
        assertFalse(ring.remove("missing"))
        assertEquals(listOf("n4", "n3", "n1"), ring.entries.map { it.packet.content })

        ring.setPinned(ClipboardCrypto.sha256Hex("n3"), true)
        assertEquals(2, ring.clear(keepPinned = true))
        assertEquals(listOf("n3"), ring.entries.map { it.packet.content })
        assertEquals(1, ring.clear())
        assertTrue(ring.isEmpty)
    }

    @Test
    fun history_persistableEntriesExcludeSensitiveSnippets() {
        val ring = ClipboardHistoryRing()
        assertTrue(ring.add(rawPacket(content = "safe note"), nowMs = 1L))
        assertTrue(ring.add(rawPacket(content = passwordSnippet()), nowMs = 2L))
        assertTrue(ring.add(rawPacket(content = opaqueToken()), nowMs = 3L))

        val persistable = ring.persistableEntries()
        assertEquals(listOf("safe note"), persistable.map { it.packet.content })
        assertEquals(listOf("safe note"), ring.persistablePackets().map { it.content })
    }

    // ── LanClipboardSyncEngine ───────────────────────────────────────────

    @Test
    fun engine_initialStateIsEmptyAndExposesLocalIdentity() {
        val engine = engine("aura-1", "XREAL Aura")
        val state = engine.state.value
        assertEquals("aura-1", state.localDeviceId)
        assertEquals("XREAL Aura", state.localDeviceName)
        assertTrue(state.history.isEmpty())
        assertTrue(state.peers.isEmpty())
        assertEquals(0L, state.localSequenceNum)
        assertEquals(0, state.acceptedCount)
        assertEquals(0, state.rejectedCount)
        assertEquals(0, state.duplicateDropCount)
        assertEquals(0, state.echoDropCount)
        assertEquals(0, state.expiredPurgedCount)
        assertNull(state.lastSyncedAtMs)
    }

    @Test
    fun engine_rejectsInvalidRoomKeyAndBlankDeviceId() {
        assertThrows(IllegalArgumentException::class.java) {
            LanClipboardSyncEngine("aura-1", "Aura", ByteArray(16))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanClipboardSyncEngine("   ", "Aura", keyA)
        }
    }

    @Test
    fun engine_captureLocalCopyIncrementsSequenceAndUpdatesStateFlow() {
        val clock = MutableClock(1_000L)
        val saved = mutableListOf<ClipboardPacket>()
        val engine = engine("laptop-1", "Laptop", clock = clock, persistence = ClipboardPersistence { saved.add(it) })

        val first = engine.captureLocalCopy("First snippet")
        assertNotNull(first)
        assertEquals("laptop-1", first!!.deviceId)
        assertEquals("Laptop", first.deviceName)
        assertEquals(1L, first.sequenceNum)
        assertEquals(1_000L, first.timestampMs)
        assertEquals(ClipboardMimeTypes.TEXT_PLAIN, first.mimeType)
        assertEquals(ClipboardCrypto.sha256Hex("First snippet"), first.sha256)
        assertFalse(first.isSensitive)

        clock.nowMs = 2_000L
        val second = engine.captureLocalCopy("Second snippet", ClipboardMimeTypes.TEXT_CODE)
        assertNotNull(second)
        assertEquals(2L, second!!.sequenceNum)
        assertEquals(ClipboardMimeTypes.TEXT_CODE, second.mimeType)

        val state = engine.state.value
        assertEquals(2L, state.localSequenceNum)
        assertEquals(2, state.history.size)
        assertEquals("Second snippet", state.history.first().packet.content)
        assertEquals(listOf(first, second), saved)
    }

    @Test
    fun engine_captureLocalCopyDeduplicatesAndSkipsBlankContent() {
        val engine = engine("laptop-1")
        assertNull(engine.captureLocalCopy(""))
        assertEquals(0L, engine.state.value.localSequenceNum)

        val first = engine.captureLocalCopy("repeated note")
        assertNotNull(first)
        assertNull(engine.captureLocalCopy("repeated note"))
        assertEquals(1L, engine.state.value.localSequenceNum)
        assertEquals(1, engine.state.value.duplicateDropCount)
        assertEquals(1, engine.state.value.history.size)
    }

    @Test
    fun engine_captureLocalCopyRejectsUnsupportedMimeType() {
        val engine = engine("laptop-1")
        assertThrows(IllegalArgumentException::class.java) {
            engine.captureLocalCopy("<b>hi</b>", "text/html")
        }
        assertNull(engine.captureLocalCopy(""))
    }

    @Test
    fun engine_localSensitiveSnippetGetsTtlAndNeverPersists() {
        val clock = MutableClock(1_000L)
        val saved = mutableListOf<ClipboardPacket>()
        val engine = engine("phone-1", "Pixel", clock = clock, persistence = ClipboardPersistence { saved.add(it) })

        val packet = engine.captureLocalCopy(passwordSnippet(), ClipboardMimeTypes.TEXT_PLAIN)
        assertNotNull(packet)
        assertTrue(packet!!.isSensitive)
        assertTrue(saved.isEmpty())

        val entry = engine.state.value.history.single()
        assertEquals(31_000L, entry.expiresAtMs)
        assertEquals(30_000L, entry.remainingTtlMs(1_000L))
        assertEquals(1, engine.state.value.sensitiveCount)
        assertTrue(engine.persistableHistory(1_000L).isEmpty())
    }

    @Test
    fun engine_registerPeerEnforcesLanGuardAndRefreshesExistingPeer() {
        val clock = MutableClock(5_000L)
        val engine = engine("aura-1", "XREAL Aura", clock = clock)

        assertFalse(engine.registerPeer("phone-1", "Pixel", "8.8.8.8"))
        assertFalse(engine.registerPeer("aura-1", "Self", "192.168.1.2"))
        assertFalse(engine.registerPeer("", "Nobody", "192.168.1.2"))
        assertFalse(engine.registerPeer("phone-1", "Pixel", "192.168.1.999"))
        assertTrue(engine.state.value.peers.isEmpty())

        assertTrue(engine.registerPeer("phone-1", "Pixel", "192.168.1.20"))
        clock.nowMs = 6_000L
        assertTrue(engine.registerPeer("phone-1", "Pixel 9 Pro", " 10.0.0.7 ", nowMs = 6_000L))
        assertEquals(1, engine.state.value.peers.size)
        val peer = engine.state.value.peers.single()
        assertEquals("phone-1", peer.deviceId)
        assertEquals("Pixel 9 Pro", peer.deviceName)
        assertEquals("10.0.0.7", peer.ipAddress)
        assertEquals(6_000L, peer.lastSeenMs)
        assertTrue(engine.removePeer("phone-1"))
        assertFalse(engine.removePeer("phone-1"))
        assertTrue(engine.state.value.peers.isEmpty())
    }

    @Test
    fun engine_encryptAndReceiveEnvelopeSyncsBetweenDevices() {
        val clockLaptop = MutableClock(1_000L)
        val clockAura = MutableClock(2_000L)
        val savedLaptop = mutableListOf<ClipboardPacket>()
        val savedAura = mutableListOf<ClipboardPacket>()
        val laptop = engine("laptop-1", "Laptop", clock = clockLaptop, persistence = ClipboardPersistence { savedLaptop.add(it) })
        val aura = engine("aura-1", "XREAL Aura", clock = clockAura, persistence = ClipboardPersistence { savedAura.add(it) })

        val outgoing = laptop.captureLocalCopy("Design review at 4pm")
        assertNotNull(outgoing)
        val envelope = laptop.encryptOutgoing(outgoing!!, iv = fixedIv)
        val received = aura.receiveEnvelope(envelope, "192.168.1.20", nowMs = 2_500L)

        assertNotNull(received)
        assertEquals(outgoing, received)
        val state = aura.state.value
        assertEquals(1, state.acceptedCount)
        assertEquals(1, state.history.size)
        assertEquals(2_500L, state.lastSyncedAtMs)
        assertEquals("laptop-1", state.history.single().packet.deviceId)
        val peer = state.peers.single()
        assertEquals("laptop-1", peer.deviceId)
        assertEquals("Laptop", peer.deviceName)
        assertEquals("192.168.1.20", peer.ipAddress)
        assertEquals(1L, peer.lastSequenceNum)
        assertEquals(1, savedLaptop.size)
        assertEquals(1, savedAura.size)
    }

    @Test
    fun engine_receiveEnvelopeRejectsNonLanSenderIp() {
        val laptop = engine("laptop-1", "Laptop")
        val aura = engine("aura-1", "XREAL Aura")
        val packet = laptop.captureLocalCopy("private note")!!
        val envelope = laptop.encryptOutgoing(packet, iv = fixedIv)

        assertNull(aura.receiveEnvelope(envelope, "8.8.8.8", nowMs = 2_000L))
        assertNull(aura.receiveEnvelope(envelope, "172.32.1.1", nowMs = 2_000L))
        assertNull(aura.receiveEnvelope(envelope, "not-an-ip", nowMs = 2_000L))
        assertEquals(3, aura.state.value.rejectedCount)
        assertTrue(aura.state.value.history.isEmpty())
    }

    @Test
    fun engine_receiveEnvelopeRejectsWrongKeyAndTamperedEnvelopes() {
        val laptop = engine("laptop-1", "Laptop", roomKey = keyA)
        val aura = engine("aura-1", "XREAL Aura", roomKey = keyB)
        val packet = laptop.captureLocalCopy("secret note")!!
        val envelope = laptop.encryptOutgoing(packet, iv = fixedIv)

        assertNull(aura.receiveEnvelope(envelope, "192.168.1.20", nowMs = 2_000L))

        val sameKeyAura = engine("aura-2", "XREAL Aura", roomKey = keyA)
        val tamperedTag = envelope.copy(tagBase64 = flipBase64(envelope.tagBase64, 7))
        assertNull(sameKeyAura.receiveEnvelope(tamperedTag, "192.168.1.20", nowMs = 2_000L))
        val tamperedCipher = envelope.copy(ciphertextBase64 = flipBase64(envelope.ciphertextBase64, 2))
        assertNull(sameKeyAura.receiveEnvelope(tamperedCipher, "192.168.1.20", nowMs = 2_000L))
        val tamperedHeader = envelope.copy(senderDeviceId = "spoofed")
        assertNull(sameKeyAura.receiveEnvelope(tamperedHeader, "192.168.1.20", nowMs = 2_000L))

        assertEquals(3, sameKeyAura.state.value.rejectedCount)
        assertTrue(sameKeyAura.state.value.history.isEmpty())
    }

    @Test
    fun engine_receiveEnvelopeIgnoresOwnEchoWithoutAccepting() {
        val clock = MutableClock(1_000L)
        val aura = engine("aura-1", "XREAL Aura", clock = clock)
        val packet = aura.captureLocalCopy("local snippet")!!
        val envelope = aura.encryptOutgoing(packet, iv = fixedIv)

        assertNull(aura.receiveEnvelope(envelope, "192.168.1.50", nowMs = 1_500L))
        assertEquals(1, aura.state.value.echoDropCount)
        assertEquals(0, aura.state.value.acceptedCount)
        assertEquals(0, aura.state.value.rejectedCount)
        assertEquals(1, aura.state.value.history.size)
    }

    @Test
    fun engine_receivePacketDropsDuplicateShaAndRepeatedPackets() {
        val clock = MutableClock(2_000L)
        val saved = mutableListOf<ClipboardPacket>()
        val aura = engine("aura-1", "XREAL Aura", clock = clock, persistence = ClipboardPersistence { saved.add(it) })
        val packet = rawPacket(sequenceNum = 3L, timestampMs = 1_500L, content = "duplicate drop")

        val first = aura.receivePacket(packet, "192.168.1.20", nowMs = 2_000L)
        assertNotNull(first)
        val second = aura.receivePacket(packet.copy(sequenceNum = 4L, timestampMs = 1_900L), "192.168.1.21", nowMs = 2_100L)
        assertNull(second)

        val state = aura.state.value
        assertEquals(1, state.acceptedCount)
        assertEquals(1, state.duplicateDropCount)
        assertEquals(1, state.history.size)
        assertEquals(1, saved.size)
    }

    @Test
    fun engine_receivePacketIgnoresEchoFromOwnDeviceId() {
        val aura = engine("aura-1", "XREAL Aura")
        val echo = rawPacket(deviceId = "aura-1", deviceName = "XREAL Aura", content = "echo content")
        assertNull(aura.receivePacket(echo, "192.168.1.20", nowMs = 3_000L))
        assertEquals(1, aura.state.value.echoDropCount)
        assertEquals(0, aura.state.value.acceptedCount)
        assertEquals(0, aura.state.value.rejectedCount)
        assertTrue(aura.state.value.history.isEmpty())
    }

    @Test
    fun engine_receivePacketRejectsBadHashUnsupportedMimeAndBlankFields() {
        val aura = engine("aura-1", "XREAL Aura")
        val base = rawPacket(content = "integrity matters")

        assertNull(aura.receivePacket(base.copy(sha256 = "0".repeat(64)), "192.168.1.20", nowMs = 1_000L))
        assertNull(aura.receivePacket(base.copy(content = "integrity changed"), "192.168.1.20", nowMs = 1_000L))
        assertNull(aura.receivePacket(base.copy(mimeType = "text/html"), "192.168.1.20", nowMs = 1_000L))
        assertNull(aura.receivePacket(base.copy(deviceId = " "), "192.168.1.20", nowMs = 1_000L))
        assertNull(aura.receivePacket(base.copy(content = ""), "192.168.1.20", nowMs = 1_000L))

        assertEquals(5, aura.state.value.rejectedCount)
        assertTrue(aura.state.value.history.isEmpty())
        assertTrue(aura.state.value.peers.isEmpty())
    }

    @Test
    fun engine_receivePacketAutoFlagsSensitiveAndNeverPersistsIt() {
        val clock = MutableClock(10_000L)
        val saved = mutableListOf<ClipboardPacket>()
        val aura = engine("aura-1", "XREAL Aura", clock = clock, persistence = ClipboardPersistence { saved.add(it) })
        val lyingSender = rawPacket(content = otpSnippet(), isSensitive = false)

        val received = aura.receivePacket(lyingSender, "192.168.1.20", nowMs = 10_000L)
        assertNotNull(received)
        assertTrue(received!!.isSensitive)
        assertTrue(saved.isEmpty())
        val entry = aura.state.value.history.single()
        assertTrue(entry.packet.isSensitive)
        assertEquals(40_000L, entry.expiresAtMs)
        assertTrue(aura.persistableHistory(10_000L).isEmpty())
    }

    @Test
    fun engine_sensitivePacketCanSyncAgainOnlyAfterExpiry() {
        val aura = engine("aura-1", "XREAL Aura")
        val content = standaloneOtpSnippet()
        val packet = rawPacket(sequenceNum = 1L, content = content)

        assertNotNull(aura.receivePacket(packet, "192.168.1.20", nowMs = 1_000L))
        assertNull(aura.receivePacket(packet.copy(sequenceNum = 2L), "192.168.1.20", nowMs = 20_000L))
        assertEquals(1, aura.state.value.duplicateDropCount)

        val again = aura.receivePacket(packet.copy(sequenceNum = 3L), "192.168.1.20", nowMs = 31_000L)
        assertNotNull(again)
        assertEquals(2, aura.state.value.acceptedCount)
        assertEquals(1, aura.state.value.expiredPurgedCount)
        assertEquals(1, aura.state.value.history.size)
    }

    @Test
    fun engine_pruneExpiredPurgesSensitiveItemsAndUpdatesState() {
        val clock = MutableClock(1_000L)
        val aura = engine("aura-1", "XREAL Aura", clock = clock)
        assertNotNull(aura.captureLocalCopy("permanent"))
        assertNotNull(aura.captureLocalCopy(passwordSnippet()))
        assertEquals(2, aura.state.value.history.size)

        assertEquals(0, aura.pruneExpired(30_999L))
        assertEquals(2, aura.state.value.history.size)
        assertEquals(1, aura.pruneExpired(31_000L))
        val state = aura.state.value
        assertEquals(1, state.expiredPurgedCount)
        assertEquals(listOf("permanent"), state.history.map { it.packet.content })
        assertEquals(0, aura.pruneExpired(999_999L))
    }

    @Test
    fun engine_pinToggleAndSearchUpdateState() {
        val clock = MutableClock(1_000L)
        val aura = engine("aura-1", "XREAL Aura", clock = clock)
        val first = aura.captureLocalCopy("Spatial Whiteboard")!!
        assertNotNull(aura.captureLocalCopy("Lunch order"))

        assertTrue(aura.setPinned(first.sha256, true))
        assertEquals(1, aura.state.value.pinnedCount)
        assertEquals(false, aura.togglePin(first.sha256))
        assertEquals(0, aura.state.value.pinnedCount)
        assertFalse(aura.setPinned("missing", true))
        assertNull(aura.togglePin("missing"))

        assertEquals(listOf("Lunch order"), aura.search("lunch", nowMs = 2_000L).map { it.packet.content })
        assertEquals(
            listOf("Lunch order", "Spatial Whiteboard"),
            aura.search("  ", nowMs = 2_000L).map { it.packet.content },
        )
        assertTrue(aura.search("nothing here", nowMs = 2_000L).isEmpty())
    }

    @Test
    fun engine_clearHistoryHonorsKeepPinned() {
        val clock = MutableClock(1_000L)
        val aura = engine("aura-1", "XREAL Aura", clock = clock)
        val keep = aura.captureLocalCopy("keep pinned")!!
        assertNotNull(aura.captureLocalCopy("drop unpinned"))
        assertTrue(aura.setPinned(keep.sha256, true))

        assertEquals(1, aura.clearHistory(keepPinned = true))
        assertEquals(listOf("keep pinned"), aura.state.value.history.map { it.packet.content })
        assertEquals(1, aura.state.value.pinnedCount)
        assertEquals(1, aura.clearHistory())
        assertTrue(aura.state.value.history.isEmpty())
    }

    @Test
    fun engine_twoDevicesDoNotPingPongOrDuplicateContent() {
        val clockLaptop = MutableClock(1_000L)
        val clockAura = MutableClock(2_000L)
        val laptop = engine("laptop-1", "Laptop", clock = clockLaptop)
        val aura = engine("aura-1", "XREAL Aura", clock = clockAura)

        val laptopPacket = laptop.captureLocalCopy("shared link https://aura.local/doc")!!
        val envelope = laptop.encryptOutgoing(laptopPacket, iv = fixedIv)
        val onAura = aura.receiveEnvelope(envelope, "192.168.1.20", nowMs = 2_500L)!!
        assertEquals(laptopPacket.sha256, onAura.sha256)

        // Echoing the received packet back to the laptop must be dropped as self-echo.
        assertNull(laptop.receivePacket(onAura, "192.168.1.21", nowMs = 2_600L))
        assertEquals(1, laptop.state.value.echoDropCount)

        // Capturing the same content on Aura is deduplicated locally.
        assertNull(aura.captureLocalCopy("shared link https://aura.local/doc", nowMs = 2_700L))
        assertEquals(1, aura.state.value.duplicateDropCount)

        // A genuinely new snippet flows the other direction exactly once.
        val auraPacket = aura.captureLocalCopy("Reply from Aura", ClipboardMimeTypes.TEXT_PLAIN, nowMs = 3_000L)!!
        assertEquals(1L, auraPacket.sequenceNum)
        val returnEnvelope = aura.encryptOutgoing(auraPacket, iv = fixedIv)
        val onLaptop = laptop.receiveEnvelope(returnEnvelope, "192.168.1.21", nowMs = 3_100L)
        assertNotNull(onLaptop)
        assertEquals("Reply from Aura", onLaptop!!.content)
        assertEquals(2, laptop.state.value.history.size)
        assertEquals(1, laptop.state.value.acceptedCount)
        assertEquals(1, aura.state.value.acceptedCount)
        assertNull(laptop.receiveEnvelope(returnEnvelope, "192.168.1.21", nowMs = 3_200L))
        assertEquals(1, laptop.state.value.duplicateDropCount)
    }

    @Test
    fun engine_fromPairingCodeDerivesCompatibleKeyAndRejectsWrongCode() {
        val salt = "living-room".toByteArray(Charsets.UTF_8)
        val laptop = LanClipboardSyncEngine.fromPairingCode("laptop-1", "Laptop", "123456", salt)
        val aura = LanClipboardSyncEngine.fromPairingCode("aura-1", "XREAL Aura", "123456", salt)
        val intruder = LanClipboardSyncEngine.fromPairingCode("intruder-1", "Intruder", "654321", salt)

        val packet = laptop.captureLocalCopy("paired secret-free note")!!
        val envelope = laptop.encryptOutgoing(packet, iv = fixedIv)

        assertNull(intruder.receiveEnvelope(envelope, "192.168.1.20", nowMs = 2_000L))
        assertEquals(1, intruder.state.value.rejectedCount)

        val received = aura.receiveEnvelope(envelope, "192.168.1.20", nowMs = 2_000L)
        assertNotNull(received)
        assertEquals("paired secret-free note", received!!.content)
    }

    @Test
    fun engine_mimeTypesAndMetadataRoundTripAcrossEnvelope() {
        val laptop = engine("laptop-1", "Laptop")
        val aura = engine("aura-1", "XREAL Aura")
        val uri = laptop.captureLocalCopy("file:///srv/share/spec.pdf", ClipboardMimeTypes.TEXT_URI_LIST)!!
        val code = laptop.captureLocalCopy("val answer = 42", ClipboardMimeTypes.TEXT_CODE)!!

        val receivedUri = aura.receiveEnvelope(laptop.encryptOutgoing(uri, iv = fixedIv), "192.168.1.20", nowMs = 2_000L)!!
        val receivedCode = aura.receiveEnvelope(laptop.encryptOutgoing(code, iv = fixedIv), "192.168.1.20", nowMs = 2_100L)!!

        assertEquals(ClipboardMimeTypes.TEXT_URI_LIST, receivedUri.mimeType)
        assertEquals(ClipboardMimeTypes.TEXT_CODE, receivedCode.mimeType)
        assertEquals("laptop-1", receivedUri.deviceId)
        assertEquals("Laptop", receivedUri.deviceName)
        assertEquals(2, aura.state.value.history.size)
        assertEquals("val answer = 42", aura.state.value.history.first().packet.content)
    }
}
