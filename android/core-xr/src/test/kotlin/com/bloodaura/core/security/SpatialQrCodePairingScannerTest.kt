package com.bloodaura.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class SpatialQrCodePairingScannerTest {

    private class FakeClock(var nowMs: Long = 1_700_000_000_000L) {
        fun reader(): () -> Long = { nowMs }
    }

    private val fixedNow = 1_700_000_000_000L
    private val validFingerprint = "0123456789abcdef".repeat(4)
    private val validPin = "482913"

    private fun scanner(
        clock: FakeClock = FakeClock(fixedNow),
        defaultTtlMs: Long = SpatialQrCodePairingScanner.DEFAULT_TTL_MS,
        maxFutureSkewMs: Long = SpatialQrCodePairingScanner.MAX_FUTURE_SKEW_MS,
        maxPayloadLength: Int = SpatialQrCodePairingScanner.MAX_PAYLOAD_LENGTH,
        nonceRetentionMs: Long = SpatialQrCodePairingScanner.NONCE_RETENTION_MS,
        maxRememberedNonces: Int = SpatialQrCodePairingScanner.MAX_REMEMBERED_NONCES,
    ): SpatialQrCodePairingScanner = SpatialQrCodePairingScanner(
        now = clock.reader(),
        random = SecureRandom(),
        defaultTtlMs = defaultTtlMs,
        maxFutureSkewMs = maxFutureSkewMs,
        maxPayloadLength = maxPayloadLength,
        nonceRetentionMs = nonceRetentionMs,
        maxRememberedNonces = maxRememberedNonces,
    )

    private fun pairingUri(
        host: String = "192.168.1.42",
        port: String = "8443",
        pin: String = validPin,
        fp: String = validFingerprint,
        exp: String = (fixedNow + 60_000L).toString(),
        nonce: String? = "nonce-0001",
        keyOrder: List<String> = listOf("host", "port", "pin", "fp", "exp", "nonce"),
    ): String {
        val values = mapOf(
            "host" to host,
            "port" to port,
            "pin" to pin,
            "fp" to fp,
            "exp" to exp,
            "nonce" to nonce,
        )
        val query = keyOrder.mapNotNull { key ->
            val value = values[key] ?: return@mapNotNull null
            "$key=$value"
        }.joinToString("&")
        return "bloodaura://pair?$query"
    }

    private fun withoutParam(uri: String, key: String): String {
        val prefix = "bloodaura://pair?"
        val query = uri.removePrefix(prefix)
            .split('&')
            .filterNot { it.startsWith("$key=") }
            .joinToString("&")
        return prefix + query
    }

    private fun accepted(result: QrPairingResult): QrPairingPayload {
        assertTrue("Expected Accepted but was $result", result is QrPairingResult.Accepted)
        return (result as QrPairingResult.Accepted).pairing
    }

    private fun rejectionReason(result: QrPairingResult): QrPairingRejectionReason {
        assertTrue("Expected Rejected but was $result", result is QrPairingResult.Rejected)
        return (result as QrPairingResult.Rejected).reason
    }

    private fun assertRejected(
        expected: QrPairingRejectionReason,
        payload: String,
        scanner: SpatialQrCodePairingScanner = scanner(),
        nowMs: Long = fixedNow,
    ) {
        val result = scanner.preview(payload, nowMs)
        assertEquals("Unexpected rejection for payload=$payload result=$result", expected, rejectionReason(result))
    }

    // -------------------- Generation and round-trip --------------------

    @Test
    fun generateDefaultPairingUriRoundTrips() {
        val clock = FakeClock(fixedNow)
        val scanner = scanner(clock)
        val uri = scanner.generatePairingUri(
            host = "192.168.1.42",
            pin = validPin,
            fingerprint = validFingerprint,
        )

        assertTrue(uri.startsWith("bloodaura://pair?"))
        assertTrue(uri.contains("host=192.168.1.42"))
        assertTrue(uri.contains("port=8443"))
        assertTrue(uri.contains("pin=482913"))
        assertTrue(uri.contains("fp=$validFingerprint"))
        assertTrue(uri.contains("exp=${fixedNow + SpatialQrCodePairingScanner.DEFAULT_TTL_MS}"))
        assertTrue(uri.contains("&nonce="))

        val payload = accepted(scanner.scan(uri))
        assertEquals("192.168.1.42", payload.host)
        assertEquals(8443, payload.port)
        assertEquals(validPin, payload.pin)
        assertEquals(validFingerprint, payload.fingerprint)
        assertEquals(validFingerprint, payload.fp)
        assertEquals(fixedNow + SpatialQrCodePairingScanner.DEFAULT_TTL_MS, payload.expiresAtMs)
        assertEquals(payload.expiresAtMs, payload.exp)
        assertEquals(32, payload.nonce.length)
        assertTrue(payload.nonce.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun generateWithExplicitOptionsNormalizesHostAndFingerprint() {
        val scanner = scanner()
        val uri = scanner.generatePairingUri(
            host = "Aura-Puck.LOCAL",
            pin = "000000",
            fingerprint = validFingerprint.uppercase(),
            port = 9443,
            ttlMs = 30_000L,
            nonce = "explicit_nonce-1",
            nowMs = fixedNow,
        )

        assertTrue(uri.contains("host=aura-puck.local"))
        assertTrue(uri.contains("port=9443"))
        assertTrue(uri.contains("pin=000000"))
        assertTrue(uri.contains("fp=$validFingerprint"))
        assertTrue(uri.contains("exp=${fixedNow + 30_000L}"))
        assertTrue(uri.endsWith("&nonce=explicit_nonce-1"))

        val payload = accepted(scanner.scan(uri))
        assertEquals("aura-puck.local", payload.host)
        assertEquals(9443, payload.port)
        assertEquals(validFingerprint, payload.fingerprint)
        assertEquals("explicit_nonce-1", payload.nonce)
    }

    @Test
    fun generatedUrisUseUniqueNonces() {
        val scanner = scanner()
        val first = scanner.generatePairingUri("10.0.0.5", validPin, validFingerprint)
        val second = scanner.generatePairingUri("10.0.0.5", validPin, validFingerprint)

        assertFalse(first == second)
        val firstPayload = accepted(scanner.scan(first))
        val secondPayload = accepted(scanner.scan(second))
        assertFalse(firstPayload.nonce == secondPayload.nonce)
    }

    @Test
    fun generateRejectsInvalidInputs() {
        val scanner = scanner()

        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("8.8.8.8", validPin, validFingerprint)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("example.com", validPin, validFingerprint)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("192.168.1.1", "12345", validFingerprint)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("192.168.1.1", validPin, "abc")
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("192.168.1.1", validPin, validFingerprint, port = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("192.168.1.1", validPin, validFingerprint, port = 65536)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("192.168.1.1", validPin, validFingerprint, ttlMs = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri(
                "192.168.1.1",
                validPin,
                validFingerprint,
                ttlMs = SpatialQrCodePairingScanner.MAX_FUTURE_SKEW_MS + 1L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("192.168.1.1", validPin, validFingerprint, nonce = "bad nonce")
        }
        assertThrows(IllegalArgumentException::class.java) {
            scanner.generatePairingUri("192.168.1.1", validPin, validFingerprint, nonce = "x".repeat(129))
        }
    }

    @Test
    fun constructorRejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException::class.java) {
            SpatialQrCodePairingScanner(defaultTtlMs = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialQrCodePairingScanner(defaultTtlMs = 600_001L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialQrCodePairingScanner(maxFutureSkewMs = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialQrCodePairingScanner(maxPayloadLength = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialQrCodePairingScanner(maxRememberedNonces = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialQrCodePairingScanner(maxFutureSkewMs = 60_000L, nonceRetentionMs = 59_999L)
        }
    }

    // -------------------- Host validation --------------------

    @Test
    fun acceptsRfc1918LoopbackAndLocalHosts() {
        val scanner = scanner()
        val allowedHosts = listOf(
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.0.1",
            "192.168.1.42",
            "127.0.0.1",
            "127.255.255.254",
            "localhost",
            "aura-puck.local",
            "AURA-PUCK.LOCAL",
            "puck-1.room.local",
        )
        allowedHosts.forEachIndexed { index, host ->
            val uri = pairingUri(host = host, nonce = "host-$index")
            val payload = accepted(scanner.scan(uri, fixedNow))
            assertEquals(host.lowercase(), payload.host)
        }
    }

    @Test
    fun rejectsPublicNonPrivateAndSpecialIpv4Ranges() {
        val rejectedHosts = listOf(
            "8.8.8.8",
            "1.1.1.1",
            "11.0.0.1",
            "172.15.255.255",
            "172.32.0.1",
            "192.169.1.1",
            "192.167.1.1",
            "169.254.1.1",
            "100.64.0.1",
            "0.0.0.0",
            "224.0.0.1",
            "255.255.255.255",
            "198.18.0.1",
        )
        val scanner = scanner()
        for (host in rejectedHosts) {
            val result = scanner.preview(pairingUri(host = host), fixedNow)
            assertEquals(
                "host=$host result=$result",
                QrPairingRejectionReason.NON_LAN_HOST,
                rejectionReason(result),
            )
        }
    }

    @Test
    fun rejectsPublicAndNonLocalHostnames() {
        val rejectedHosts = listOf(
            "example.com",
            "aura.example.com",
            "aura.local.example.com",
            "aura.local.evil",
            "localhost.evil",
            "local",
            "puck",
            "google.com",
        )
        val scanner = scanner()
        for (host in rejectedHosts) {
            val result = scanner.preview(pairingUri(host = host), fixedNow)
            assertEquals(
                "host=$host result=$result",
                QrPairingRejectionReason.NON_LAN_HOST,
                rejectionReason(result),
            )
        }
    }

    @Test
    fun rejectsMalformedHosts() {
        val malformedHosts = listOf(
            ".local",
            "foo.local.",
            ".foo.local",
            "foo..local",
            "-foo.local",
            "foo-.local",
            "foo_bar.local",
            "192.168.001.001",
            "192.168.1.256",
            "192.168.1",
            "192.168.1.1.1",
            "192.168.1.1:80",
            "::1",
            "[::1]",
            "999.999.999.999",
            "1.2.3",
            "%31%32%37.0.0.1",
        )
        val scanner = scanner()
        for (host in malformedHosts) {
            val result = scanner.preview(pairingUri(host = host), fixedNow)
            assertEquals(
                "host=$host result=$result",
                QrPairingRejectionReason.INVALID_HOST,
                rejectionReason(result),
            )
        }
    }

    @Test
    fun hostLengthAndLabelLimitsAreEnforced() {
        val longButValid = ("a".repeat(60) + ".").repeat(4) + "local" // 249 chars
        assertTrue(longButValid.length <= 253)
        assertTrue(SpatialQrCodePairingScanner.isAllowedHost(longButValid))

        val overlongLabel = "a".repeat(64) + ".local"
        assertTrue(overlongLabel.length <= 253)
        assertEquals(
            QrPairingRejectionReason.INVALID_HOST,
            rejectionReason(scanner().preview(pairingUri(host = overlongLabel), fixedNow)),
        )
        val tooLong = "a".repeat(250) + ".local"
        assertTrue(tooLong.length > 253)
        assertEquals(
            QrPairingRejectionReason.INVALID_HOST,
            rejectionReason(scanner().preview(pairingUri(host = tooLong), fixedNow)),
        )
    }

    // -------------------- Scheme, route and query shape --------------------

    @Test
    fun rejectsNonBloodauraSchemes() {
        val query = "host=192.168.1.42&port=8443&pin=$validPin&fp=$validFingerprint&exp=${fixedNow + 60_000}&nonce=n1"
        val payloads = listOf(
            "https://pair?$query",
            "http://pair?$query",
            "javascript://pair?$query",
            "file://pair?$query",
            "intent://pair?$query",
            "BLOODAURA://pair?$query",
            "bloodaura-evil://pair?$query",
            "evilbloodaura://pair?$query",
            "bloodaura:/pair?$query",
            "pair?$query",
            "",
            "   ",
        )
        for (payload in payloads) {
            val result = scanner().preview(payload, fixedNow)
            val expected = when {
                payload.isEmpty() -> QrPairingRejectionReason.EMPTY_PAYLOAD
                payload == "   " -> QrPairingRejectionReason.INVALID_CHARACTER
                else -> QrPairingRejectionReason.INVALID_SCHEME
            }
            assertEquals("payload=$payload result=$result", expected, rejectionReason(result))
        }
    }

    @Test
    fun rejectsWrongRouteAndMissingQuery() {
        val query = "host=192.168.1.42&port=8443&pin=$validPin&fp=$validFingerprint&exp=${fixedNow + 60_000}&nonce=n1"
        val scanner = scanner()
        assertEquals(
            QrPairingRejectionReason.INVALID_ROUTE,
            rejectionReason(scanner.preview("bloodaura://pairing?$query", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_ROUTE,
            rejectionReason(scanner.preview("bloodaura://pair/?$query", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_ROUTE,
            rejectionReason(scanner.preview("bloodaura://evil?$query", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_ROUTE,
            rejectionReason(scanner.preview("bloodaura://PAIR?$query", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_ROUTE,
            rejectionReason(scanner.preview("bloodaura://user@pair?$query", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_QUERY,
            rejectionReason(scanner.preview("bloodaura://pair", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.MISSING_PARAMETER,
            rejectionReason(scanner.preview("bloodaura://pair?", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_QUERY,
            rejectionReason(scanner.preview("bloodaura://pair?$query#fragment", fixedNow)),
        )
    }

    @Test
    fun rejectsMalformedQueryParameters() {
        val scanner = scanner()
        val base = pairingUri()
        assertEquals(
            QrPairingRejectionReason.INVALID_QUERY,
            rejectionReason(scanner.preview("$base&", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_QUERY,
            rejectionReason(scanner.preview(base.replace("host=192.168.1.42", "host"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_QUERY,
            rejectionReason(scanner.preview(base.replace("pin=$validPin", "pin=$validPin=x"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.UNKNOWN_PARAMETER,
            rejectionReason(scanner.preview("$base&extra=1", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.DUPLICATE_PARAMETER,
            rejectionReason(scanner.preview("$base&pin=$validPin", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.DUPLICATE_PARAMETER,
            rejectionReason(scanner.preview("$base&n=nonce-alias", fixedNow)),
        )
    }

    @Test
    fun rejectsMissingRequiredParameters() {
        val scanner = scanner()
        val payloads = listOf(
            withoutParam(pairingUri(), "host"),
            withoutParam(pairingUri(), "port"),
            withoutParam(pairingUri(), "pin"),
            withoutParam(pairingUri(), "fp"),
            withoutParam(pairingUri(), "exp"),
            "bloodaura://pair?host=192.168.1.42&port=8443&pin=$validPin&fp=$validFingerprint&exp=${fixedNow + 60_000}&host=10.0.0.1",
        )
        // The first five are missing a required parameter; the last is a duplicate host.
        for (payload in payloads.dropLast(1)) {
            assertEquals(
                "payload=$payload",
                QrPairingRejectionReason.MISSING_PARAMETER,
                rejectionReason(scanner.preview(payload, fixedNow)),
            )
        }
        assertEquals(
            QrPairingRejectionReason.DUPLICATE_PARAMETER,
            rejectionReason(scanner.preview(payloads.last(), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.UNKNOWN_PARAMETER,
            rejectionReason(scanner.preview("${pairingUri()}&foo=bar", fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.MISSING_PARAMETER,
            rejectionReason(scanner.preview(pairingUri().replace("pin=$validPin", "pin="), fixedNow)),
        )
    }

    @Test
    fun acceptsParametersInAnyOrderAndNonceAlias() {
        val scanner = scanner()
        val uri = pairingUri(
            keyOrder = listOf("nonce", "exp", "fp", "pin", "port", "host"),
            nonce = null,
        ) + "&n=alias-nonce-1"
        val payload = accepted(scanner.scan(uri, fixedNow))
        assertEquals("192.168.1.42", payload.host)
        assertEquals("alias-nonce-1", payload.nonce)
    }

    // -------------------- Field validation --------------------

    @Test
    fun validatesPort() {
        val scanner = scanner()
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "0"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "65536"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "-1"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "080"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "08080"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "abc"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "12a"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "123456"), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.INVALID_PORT,
            rejectionReason(scanner.preview(pairingUri(port = "80.5"), fixedNow)),
        )

        assertEquals(
            1,
            accepted(scanner.scan(pairingUri(port = "1", nonce = "port-1"), fixedNow)).port,
        )
        assertEquals(
            65535,
            accepted(scanner.scan(pairingUri(port = "65535", nonce = "port-65535"), fixedNow)).port,
        )
    }

    @Test
    fun validatesSixDigitPin() {
        val scanner = scanner()
        val invalidPins = listOf(
            "12345",
            "1234567",
            "12345a",
            "abcdef",
            "123 45",
            "123-45",
            "12.345",
            "00000",
        )
        for (pin in invalidPins) {
            if (pin.contains(' ')) continue // handled by global character rejection
            val result = scanner.preview(pairingUri(pin = pin), fixedNow)
            assertEquals(
                "pin=$pin result=$result",
                QrPairingRejectionReason.INVALID_PIN,
                rejectionReason(result),
            )
        }
        assertEquals(
            QrPairingRejectionReason.INVALID_CHARACTER,
            rejectionReason(scanner.preview(pairingUri(pin = "123 456"), fixedNow)),
        )
    }

    @Test
    fun acceptsBoundaryPins() {
        val scanner = scanner()
        assertEquals(
            "000000",
            accepted(scanner.scan(pairingUri(pin = "000000", nonce = "pin-zero"), fixedNow)).pin,
        )
        assertEquals(
            "999999",
            accepted(scanner.scan(pairingUri(pin = "999999", nonce = "pin-nine"), fixedNow)).pin,
        )
    }

    @Test
    fun validates64HexFingerprint() {
        val scanner = scanner()
        val invalidFingerprints = listOf(
            "a".repeat(63),
            "a".repeat(65),
            "g".repeat(64),
            "z".repeat(64),
            "0123456789abcdef".repeat(3) + "0123456789abcde_",
            "aa:bb:cc:dd:ee:ff",
            "a".repeat(32),
            "a".repeat(63) + "-",
        )
        for (fp in invalidFingerprints) {
            val result = scanner.preview(pairingUri(fp = fp), fixedNow)
            assertEquals(
                "fp=$fp result=$result",
                QrPairingRejectionReason.INVALID_FINGERPRINT,
                rejectionReason(result),
            )
        }
    }

    @Test
    fun normalizesUppercaseFingerprint() {
        val scanner = scanner()
        val upper = validFingerprint.uppercase()
        val payload = accepted(scanner.scan(pairingUri(fp = upper), fixedNow))
        assertEquals(validFingerprint, payload.fingerprint)
        assertEquals(64, payload.fingerprint.length)
    }

    // -------------------- Expiry and skew --------------------

    @Test
    fun rejectsExpiredTimestamps() {
        val scanner = scanner()
        val expiredAtNow = pairingUri(exp = fixedNow.toString())
        assertEquals(
            QrPairingRejectionReason.EXPIRED_URI,
            rejectionReason(scanner.preview(expiredAtNow, fixedNow)),
        )
        val expiredInPast = pairingUri(exp = (fixedNow - 1L).toString())
        assertEquals(
            QrPairingRejectionReason.EXPIRED_URI,
            rejectionReason(scanner.preview(expiredInPast, fixedNow)),
        )
        val later = pairingUri(exp = (fixedNow + 60_000L).toString())
        assertEquals(
            QrPairingRejectionReason.EXPIRED_URI,
            rejectionReason(scanner.preview(later, fixedNow + 60_000L)),
        )
        assertEquals(
            QrPairingRejectionReason.EXPIRED_URI,
            rejectionReason(scanner.preview(later, fixedNow + 600_000L)),
        )
    }

    @Test
    fun rejectsExcessiveFutureSkewAtBoundary() {
        val scanner = scanner()
        val maxSkew = SpatialQrCodePairingScanner.MAX_FUTURE_SKEW_MS
        val atLimit = pairingUri(exp = (fixedNow + maxSkew).toString())
        assertEquals(fixedNow + maxSkew, accepted(scanner.scan(atLimit, fixedNow)).expiresAtMs)

        val overLimit = pairingUri(exp = (fixedNow + maxSkew + 1L).toString())
        assertEquals(
            QrPairingRejectionReason.FUTURE_SKEW,
            rejectionReason(scanner.preview(overLimit, fixedNow)),
        )
    }

    @Test
    fun respectsConfigurableFutureSkew() {
        val scanner = scanner(
            defaultTtlMs = 5_000L,
            maxFutureSkewMs = 10_000L,
            nonceRetentionMs = 10_000L,
        )
        val atLimit = pairingUri(exp = (fixedNow + 10_000L).toString())
        assertEquals(fixedNow + 10_000L, accepted(scanner.scan(atLimit, fixedNow)).expiresAtMs)

        val overLimit = pairingUri(exp = (fixedNow + 10_001L).toString())
        assertEquals(
            QrPairingRejectionReason.FUTURE_SKEW,
            rejectionReason(scanner.preview(overLimit, fixedNow)),
        )
    }

    @Test
    fun rejectsMalformedExpiryValues() {
        val scanner = scanner()
        val invalidExpiry = listOf(
            "abc",
            "-1",
            "+1",
            "1.5",
            "0",
            "0001",
            "9999999999999999999",
            "9223372036854775808",
            "99999999999999999999",
        )
        for (exp in invalidExpiry) {
            val result = scanner.preview(pairingUri(exp = exp), fixedNow)
            assertEquals(
                "exp=$exp result=$result",
                QrPairingRejectionReason.INVALID_EXPIRY,
                rejectionReason(result),
            )
        }
    }

    // -------------------- Nonce and replay protection --------------------

    @Test
    fun rejectsReplayedNonce() {
        val scanner = scanner()
        val uri = pairingUri(nonce = "single-use-nonce")

        assertTrue(scanner.scan(uri, fixedNow) is QrPairingResult.Accepted)
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scanner.scan(uri, fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scanner.scan(uri, fixedNow + 1_000L)),
        )
    }

    @Test
    fun validateAndValidateAndConsumeAlsoConsumeNonce() {
        val scannerA = scanner()
        val uriA = pairingUri(nonce = "alias-validate")
        assertTrue(scannerA.validate(uriA, fixedNow) is QrPairingResult.Accepted)
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scannerA.validateAndConsume(uriA, fixedNow)),
        )

        val scannerB = scanner()
        val uriB = pairingUri(nonce = "alias-consume")
        assertTrue(scannerB.validateAndConsume(uriB, fixedNow) is QrPairingResult.Accepted)
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scannerB.scan(uriB, fixedNow)),
        )
    }

    @Test
    fun nonceAliasStillTriggersReplayRejection() {
        val scanner = scanner()
        val withNonce = pairingUri(nonce = "same-nonce")
        val withAlias = withNonce.replace("&nonce=same-nonce", "&n=same-nonce")
        assertTrue(scanner.scan(withNonce, fixedNow) is QrPairingResult.Accepted)
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scanner.scan(withAlias, fixedNow)),
        )
    }

    @Test
    fun differentNoncesForSamePairingAreIndependent() {
        val scanner = scanner()
        assertTrue(scanner.scan(pairingUri(nonce = "nonce-a"), fixedNow) is QrPairingResult.Accepted)
        assertTrue(scanner.scan(pairingUri(nonce = "nonce-b"), fixedNow) is QrPairingResult.Accepted)
        assertEquals(2, scanner.consumedNonceCount)
    }

    @Test
    fun missingNonceIsDerivedAndStillReplayProtected() {
        val scanner = scanner()
        val uri = pairingUri(nonce = null)
        assertFalse(uri.contains("nonce="))

        val first = accepted(scanner.scan(uri, fixedNow))
        assertEquals(32, first.nonce.length)
        assertTrue(first.nonce.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scanner.scan(uri, fixedNow)),
        )
    }

    @Test
    fun previewDoesNotConsumeNonceAndReportsConsumedNonces() {
        val scanner = scanner()
        val uri = pairingUri(nonce = "preview-nonce")

        val firstPreview = accepted(scanner.preview(uri, fixedNow))
        assertEquals("preview-nonce", firstPreview.nonce)
        assertEquals(0, scanner.consumedNonceCount)
        val secondPreview = accepted(scanner.preview(uri, fixedNow))
        assertEquals(firstPreview, secondPreview)
        assertEquals(0, scanner.consumedNonceCount)

        accepted(scanner.scan(uri, fixedNow))
        assertEquals(1, scanner.consumedNonceCount)
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scanner.preview(uri, fixedNow)),
        )
    }

    @Test
    fun rejectedPayloadDoesNotConsumeNonce() {
        val scanner = scanner()
        val expired = pairingUri(exp = (fixedNow - 1_000L).toString(), nonce = "reusable-nonce")
        assertEquals(
            QrPairingRejectionReason.EXPIRED_URI,
            rejectionReason(scanner.scan(expired, fixedNow)),
        )
        assertEquals(0, scanner.consumedNonceCount)

        val validLater = pairingUri(exp = (fixedNow + 60_000L).toString(), nonce = "reusable-nonce")
        assertTrue(scanner.scan(validLater, fixedNow + 30_000L) is QrPairingResult.Accepted)
        assertEquals(1, scanner.consumedNonceCount)
    }

    @Test
    fun invalidPayloadDoesNotConsumeNonce() {
        val scanner = scanner()
        val invalid = pairingUri(host = "8.8.8.8", nonce = "nonce-for-invalid")
        assertEquals(
            QrPairingRejectionReason.NON_LAN_HOST,
            rejectionReason(scanner.scan(invalid, fixedNow)),
        )
        assertEquals(0, scanner.consumedNonceCount)

        val valid = pairingUri(host = "192.168.1.42", nonce = "nonce-for-invalid")
        assertTrue(scanner.scan(valid, fixedNow) is QrPairingResult.Accepted)
    }

    @Test
    fun rejectsInvalidNonces() {
        val scanner = scanner()
        val invalidNonces = listOf(
            "bad/nonce",
            "bad:nonce",
            "bad+nonce",
            "bad%nonce",
            "x".repeat(129),
        )
        for (nonce in invalidNonces) {
            val result = scanner.preview(pairingUri(nonce = nonce), fixedNow)
            assertEquals(
                "nonce=$nonce result=$result",
                QrPairingRejectionReason.INVALID_NONCE,
                rejectionReason(result),
            )
        }
        assertEquals(
            QrPairingRejectionReason.MISSING_PARAMETER,
            rejectionReason(scanner.preview(pairingUri(nonce = ""), fixedNow)),
        )
    }

    @Test
    fun replayCacheIsBounded() {
        val scanner = scanner(
            defaultTtlMs = 5_000L,
            maxFutureSkewMs = 10_000L,
            nonceRetentionMs = 10_000L,
            maxRememberedNonces = 2,
        )
        val exp = (fixedNow + 5_000L).toString()
        assertTrue(scanner.scan(pairingUri(nonce = "one", exp = exp), fixedNow) is QrPairingResult.Accepted)
        assertTrue(scanner.scan(pairingUri(nonce = "two", exp = exp), fixedNow) is QrPairingResult.Accepted)
        assertTrue(scanner.scan(pairingUri(nonce = "three", exp = exp), fixedNow) is QrPairingResult.Accepted)
        assertEquals(2, scanner.consumedNonceCount)
        // The two most recent nonces remain blocked.
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scanner.scan(pairingUri(nonce = "two", exp = exp), fixedNow)),
        )
        assertEquals(
            QrPairingRejectionReason.REPLAYED_NONCE,
            rejectionReason(scanner.scan(pairingUri(nonce = "three", exp = exp), fixedNow)),
        )
    }

    // -------------------- Payload size and character enforcement --------------------

    @Test
    fun rejectsOversizedPayload() {
        val scanner = scanner()
        val oversized = pairingUri() + "&padding=" + "a".repeat(SpatialQrCodePairingScanner.MAX_PAYLOAD_LENGTH)
        assertTrue(oversized.length > SpatialQrCodePairingScanner.MAX_PAYLOAD_LENGTH)
        assertEquals(
            QrPairingRejectionReason.PAYLOAD_TOO_LARGE,
            rejectionReason(scanner.preview(oversized, fixedNow)),
        )

        val tightScanner = scanner(maxPayloadLength = 80)
        val generated = tightScanner.generatePairingUri("192.168.1.42", validPin, validFingerprint)
        assertTrue(generated.length > 80)
        assertEquals(
            QrPairingRejectionReason.PAYLOAD_TOO_LARGE,
            rejectionReason(tightScanner.preview(generated, fixedNow)),
        )
    }

    @Test
    fun rejectsEmptyPayload() {
        assertEquals(
            QrPairingRejectionReason.EMPTY_PAYLOAD,
            rejectionReason(scanner().preview("", fixedNow)),
        )
    }

    @Test
    fun rejectsControlCharactersAnywhereInPayload() {
        val scanner = scanner()
        val base = pairingUri()
        val controlChars = listOf('\u0000', '\n', '\r', '\t', '\u0007', '\u001F', '\u007F')
        for (ch in controlChars) {
            val prefix = "$ch$base"
            val suffix = "$base$ch"
            val middle = base.replace("&port=", "${ch}&port=")
            for (payload in listOf(prefix, suffix, middle)) {
                val result = scanner.preview(payload, fixedNow)
                assertEquals(
                    "char=U+${ch.code.toString(16)} payload=$payload result=$result",
                    QrPairingRejectionReason.CONTROL_CHARACTER,
                    rejectionReason(result),
                )
            }
        }
    }

    @Test
    fun rejectsSpacesAndNonAsciiCharacters() {
        val scanner = scanner()
        val payloads = listOf(
            " ${pairingUri()}",
            "${pairingUri()} ",
            pairingUri().replace("&port=", " &port="),
            pairingUri().replace("pin=$validPin", "pin=１２３４５６"),
            pairingUri().replace("host=192.168.1.42", "host=192.168.1.42\u00A0"),
            pairingUri() + "é",
        )
        for (payload in payloads) {
            val result = scanner.preview(payload, fixedNow)
            assertEquals(
                "payload=$payload result=$result",
                QrPairingRejectionReason.INVALID_CHARACTER,
                rejectionReason(result),
            )
        }
    }

    // -------------------- Static helpers and redaction --------------------

    @Test
    fun staticValidatorsMatchParsingRules() {
        assertTrue(SpatialQrCodePairingScanner.isAllowedHost("192.168.1.1"))
        assertTrue(SpatialQrCodePairingScanner.isAllowedHost("10.0.0.1"))
        assertTrue(SpatialQrCodePairingScanner.isAllowedHost("172.16.0.1"))
        assertTrue(SpatialQrCodePairingScanner.isAllowedHost("127.0.0.1"))
        assertTrue(SpatialQrCodePairingScanner.isAllowedHost("localhost"))
        assertTrue(SpatialQrCodePairingScanner.isAllowedHost("aura.local"))
        assertFalse(SpatialQrCodePairingScanner.isAllowedHost("8.8.8.8"))
        assertFalse(SpatialQrCodePairingScanner.isAllowedHost("example.com"))
        assertFalse(SpatialQrCodePairingScanner.isAllowedHost(null))
        assertFalse(SpatialQrCodePairingScanner.isAllowedHost(""))

        assertTrue(SpatialQrCodePairingScanner.isValidPin("123456"))
        assertTrue(SpatialQrCodePairingScanner.isValidPin("000000"))
        assertFalse(SpatialQrCodePairingScanner.isValidPin("12345"))
        assertFalse(SpatialQrCodePairingScanner.isValidPin("1234567"))
        assertFalse(SpatialQrCodePairingScanner.isValidPin("12345a"))
        assertFalse(SpatialQrCodePairingScanner.isValidPin(null))

        assertTrue(SpatialQrCodePairingScanner.isValidFingerprint(validFingerprint))
        assertTrue(SpatialQrCodePairingScanner.isValidFingerprint(validFingerprint.uppercase()))
        assertFalse(SpatialQrCodePairingScanner.isValidFingerprint("a".repeat(63)))
        assertFalse(SpatialQrCodePairingScanner.isValidFingerprint("g".repeat(64)))
        assertFalse(SpatialQrCodePairingScanner.isValidFingerprint(null))

        assertTrue(SpatialQrCodePairingScanner.isValidNonce("abc-123_XYZ.~"))
        assertFalse(SpatialQrCodePairingScanner.isValidNonce(""))
        assertFalse(SpatialQrCodePairingScanner.isValidNonce(null))
        assertFalse(SpatialQrCodePairingScanner.isValidNonce("bad nonce"))
        assertFalse(SpatialQrCodePairingScanner.isValidNonce("x".repeat(129)))
    }

    @Test
    fun payloadToStringRedactsPin() {
        val scanner = scanner()
        val payload = accepted(scanner.scan(pairingUri(), fixedNow))
        val rendered = payload.toString()
        assertFalse(rendered.contains(validPin))
        assertTrue(rendered.contains("pin=***"))
        assertTrue(rendered.contains("192.168.1.42"))
    }

    @Test
    fun acceptedPayloadExposesNotNullableFields() {
        val scanner = scanner()
        val payload = accepted(scanner.scan(pairingUri(), fixedNow))
        assertNotNull(payload.nonce)
        assertEquals(60_000L, payload.expiresAtMs - fixedNow)
        assertEquals(QrPairingRejectionReason.entries.size, QrPairingRejectionReason.entries.toSet().size)
    }
}
