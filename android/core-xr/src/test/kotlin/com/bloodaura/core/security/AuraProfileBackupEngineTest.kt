package com.bloodaura.core.security

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AuraProfileBackupEngineTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun engine(
        iterations: Int = 1_000,
        initialSections: Map<BackupSection, String> = emptyMap(),
    ): AuraProfileBackupEngine =
        AuraProfileBackupEngine(pbkdf2Iterations = iterations, initialSections = initialSections)

    private fun sampleSections(): Map<BackupSection, String> = linkedMapOf(
        BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5,"eyeReliefMm":12.0}""",
        BackupSection.SPATIAL_ROOMS to """{"rooms":[{"id":"desk","name":"Desk"}]}""",
        BackupSection.WORKSPACE_TEMPLATES to """{"templates":[{"id":"focus","windows":3}]}""",
        BackupSection.VOICE_MACROS to """{"macros":[{"phrase":"open mail","action":"open_app"}]}""",
        BackupSection.GAME_PROFILES to """{"profiles":[{"id":"steam","latencyMs":16}]}""",
        BackupSection.SHORTCUTS to """{"shortcuts":[{"chord":"meta+k","action":"command_palette"}]}""",
        BackupSection.ACCESSIBILITY to """{"textScale":1.2,"captions":true}""",
        BackupSection.THEME_AND_PREFS to """{"theme":"blood-moon","accent":"#d90429"}""",
        BackupSection.PRONUNCIATION_LEXICON to """{"entries":[{"word":"XREAL","phonemes":"eks-ree-ul"}]}""",
    )

    private fun cleanBundle(
        engine: AuraProfileBackupEngine = engine(),
        sections: Map<BackupSection, String> = sampleSections(),
        appVersion: String = "1.4.0",
        createdAtMs: Long = 1_735_000_000_000L,
    ): AuraBackupBundle = engine.createBundle(
        appVersion = appVersion,
        sections = sections,
        createdAtMs = createdAtMs,
    )

    private fun parseObj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun decodeArchive(text: String): EncryptedBackupArchive =
        json.decodeFromString(EncryptedBackupArchive.serializer(), text)

    private fun encodeArchive(archive: EncryptedBackupArchive): String =
        json.encodeToString(EncryptedBackupArchive.serializer(), archive)

    private fun flipBase64Char(value: String, index: Int = 0): String {
        val raw = Base64.getDecoder().decode(value)
        raw[index] = (raw[index].toInt() xor 0x01).toByte()
        return Base64.getEncoder().encodeToString(raw)
    }

    // ── Bundle model + serialization ────────────────────────────────────────

    @Test
    fun bundleDefaultsSchemaVersionAndDeviceModel() {
        val bundle = AuraBackupBundle(
            appVersion = "2.0.0",
            createdAtMs = 42L,
            sections = mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"dark"}"""),
            sha256Checksum = "",
        )
        assertEquals(1, bundle.schemaVersion)
        assertEquals("XREAL Aura", bundle.deviceModel)
        assertEquals("2.0.0", bundle.appVersion)
        assertEquals(42L, bundle.createdAtMs)
        assertEquals("", bundle.sha256Checksum)
    }

    @Test
    fun backupSectionEnumCoversAllFullOsConfigurationAreas() {
        assertEquals(9, BackupSection.entries.size)
        assertEquals(
            setOf(
                "OPTICAL_CALIBRATION",
                "SPATIAL_ROOMS",
                "WORKSPACE_TEMPLATES",
                "VOICE_MACROS",
                "GAME_PROFILES",
                "SHORTCUTS",
                "ACCESSIBILITY",
                "THEME_AND_PREFS",
                "PRONUNCIATION_LEXICON",
            ),
            BackupSection.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun encodeAndParseRoundTripPreservesBundle() {
        val backupEngine = engine()
        val original = cleanBundle(backupEngine)
        val encoded = backupEngine.encodeBundle(original)
        val parsed = backupEngine.parseBundle(encoded)
        assertEquals(original, parsed)
    }

    @Test
    fun prettyPrintedJsonRoundTrips() {
        val backupEngine = engine()
        val original = cleanBundle(backupEngine)
        val pretty = backupEngine.encodeBundle(original, prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertEquals(original, backupEngine.parseBundle(pretty))
    }

    @Test
    fun encodePreservesEverySectionPayload() {
        val backupEngine = engine()
        val sections = sampleSections()
        val original = cleanBundle(backupEngine, sections)
        val parsed = backupEngine.parseBundle(backupEngine.encodeBundle(original))
        assertEquals(BackupSection.entries.toSet(), parsed.sections.keys)
        for ((section, payload) in sections) {
            assertEquals(payload, parsed.sections[section])
        }
    }

    @Test
    fun emptySectionBundleIsValidAndParses() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine, emptyMap())
        assertEquals(64, bundle.sha256Checksum.length)
        val parsed = backupEngine.parseBundle(backupEngine.encodeBundle(bundle))
        assertTrue(parsed.sections.isEmpty())
    }

    @Test
    fun createBundleSetsMetadataAndDefaults() {
        val backupEngine = engine()
        val custom = backupEngine.createBundle(
            appVersion = "3.1.2",
            sections = mapOf(BackupSection.SHORTCUTS to """{"shortcuts":[]}"""),
            createdAtMs = 123_456L,
            deviceModel = "XREAL Aura Pro",
        )
        assertEquals(1, custom.schemaVersion)
        assertEquals("3.1.2", custom.appVersion)
        assertEquals(123_456L, custom.createdAtMs)
        assertEquals("XREAL Aura Pro", custom.deviceModel)

        val defaulted = backupEngine.createBundle(
            appVersion = "3.1.2",
            sections = mapOf(BackupSection.SHORTCUTS to """{"shortcuts":[]}"""),
            createdAtMs = 123_456L,
        )
        assertEquals("XREAL Aura", defaulted.deviceModel)
    }

    @Test
    fun createBundleWithAuditReportsCleanAudit() {
        val backupEngine = engine()
        val result = backupEngine.createBundleWithAudit(
            appVersion = "1.0.0",
            sections = sampleSections(),
            createdAtMs = 99L,
        )
        assertTrue(result.clean)
        assertTrue(result.audit.isClean)
        assertEquals(0, result.audit.totalScrubbed)
        assertEquals(0, result.audit.scrubbedKeyCount)
        assertEquals(0, result.audit.scrubbedValueCount)
        assertTrue(result.audit.affectedSections.isEmpty())
        assertEquals(result.bundle.sha256Checksum, result.checksum)
        assertEquals(result.audit, backupEngine.lastSecretExclusionAudit)
    }

    @Test
    fun createBundleLeavesCleanPayloadsByteForByte() {
        val backupEngine = engine()
        val messyClean = "{\n  \"theme\" : \"blood-moon\",\n  \"captionScale\" : 1.25\n}"
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.THEME_AND_PREFS to messyClean),
        )
        assertEquals(messyClean, bundle.sections[BackupSection.THEME_AND_PREFS])
    }

    // ── Canonical checksum integrity ────────────────────────────────────────

    @Test
    fun checksumIsLowercaseSha256Hex() {
        val checksum = AuraProfileBackupEngine.computeChecksum(sampleSections())
        assertEquals(64, checksum.length)
        assertTrue(checksum.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun checksumIsIndependentOfMapInsertionOrder() {
        val forward = linkedMapOf(
            BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}""",
            BackupSection.SPATIAL_ROOMS to """{"rooms":[]}""",
            BackupSection.SHORTCUTS to """{"shortcuts":[]}""",
        )
        val reverse = linkedMapOf(
            BackupSection.SHORTCUTS to """{"shortcuts":[]}""",
            BackupSection.SPATIAL_ROOMS to """{"rooms":[]}""",
            BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}""",
        )
        assertEquals(
            AuraProfileBackupEngine.computeChecksum(forward),
            AuraProfileBackupEngine.computeChecksum(reverse),
        )
    }

    @Test
    fun checksumChangesWhenAPayloadChanges() {
        val base = sampleSections()
        val changed = base.toMutableMap().apply {
            put(BackupSection.OPTICAL_CALIBRATION, """{"ipdMm":65.0,"eyeReliefMm":12.0}""")
        }
        assertNotEquals(
            AuraProfileBackupEngine.computeChecksum(base),
            AuraProfileBackupEngine.computeChecksum(changed),
        )
    }

    @Test
    fun checksumChangesWhenSectionIsAddedOrRemoved() {
        val base = sampleSections()
        val added = base.toMutableMap().apply {
            put(BackupSection.THEME_AND_PREFS, """{"theme":"aurora"}""")
        }
        val removed = base.toMutableMap().apply {
            remove(BackupSection.THEME_AND_PREFS)
        }
        val baseChecksum = AuraProfileBackupEngine.computeChecksum(base)
        assertNotEquals(baseChecksum, AuraProfileBackupEngine.computeChecksum(added))
        assertNotEquals(baseChecksum, AuraProfileBackupEngine.computeChecksum(removed))
    }

    @Test
    fun checksumMatchesKnownGoldenValue() {
        val sections = mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}""")
        assertEquals(
            "320212b7b0468c3ab32138da765dad324ff43fad837146f4e15945a21c4f7ddf",
            AuraProfileBackupEngine.computeChecksum(sections),
        )
    }

    @Test
    fun instanceComputeChecksumMatchesSealedBundle() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        assertEquals(bundle.sha256Checksum, backupEngine.computeChecksum(bundle))
    }

    @Test
    fun sha256HexMatchesKnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AuraProfileBackupEngine.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
    }

    // ── Corruption / tamper rejection ───────────────────────────────────────

    @Test
    fun parseRejectsTamperedSectionPayload() {
        val backupEngine = engine()
        val original = cleanBundle(backupEngine)
        val tampered = original.copy(
            sections = original.sections + (
                BackupSection.THEME_AND_PREFS to """{"theme":"evil-red","accent":"#000000"}"""
                ),
        )
        val encoded = backupEngine.encodeBundle(tampered)
        assertThrows(BackupIntegrityException::class.java) {
            backupEngine.parseBundle(encoded)
        }
    }

    @Test
    fun parseRejectsTamperedChecksum() {
        val backupEngine = engine()
        val original = cleanBundle(backupEngine)
        val tampered = original.copy(sha256Checksum = "0".repeat(64))
        assertThrows(BackupIntegrityException::class.java) {
            backupEngine.parseBundle(backupEngine.encodeBundle(tampered))
        }
    }

    @Test
    fun parseRejectsMissingChecksum() {
        val backupEngine = engine()
        val original = cleanBundle(backupEngine)
        val unsigned = original.copy(sha256Checksum = "")
        assertThrows(BackupIntegrityException::class.java) {
            backupEngine.parseBundle(backupEngine.encodeBundle(unsigned))
        }
    }

    @Test
    fun parseRejectsMalformedJson() {
        val backupEngine = engine()
        assertThrows(BackupFormatException::class.java) {
            backupEngine.parseBundle("{\"schemaVersion\": 1, \"sections\": ")
        }
        assertThrows(BackupFormatException::class.java) {
            backupEngine.parseBundle("{not-json}")
        }
    }

    @Test
    fun parseRejectsEmptyInput() {
        val backupEngine = engine()
        assertThrows(BackupFormatException::class.java) {
            backupEngine.parseBundle("   ")
        }
    }

    @Test
    fun parseRejectsNonObjectJson() {
        val backupEngine = engine()
        assertThrows(BackupFormatException::class.java) {
            backupEngine.parseBundle("[1,2,3]")
        }
    }

    @Test
    fun parseRejectsMissingSectionsField() {
        val backupEngine = engine()
        val payload = """{"schemaVersion":1,"appVersion":"1.0","createdAtMs":1,"sha256Checksum":"x"}"""
        assertThrows(BackupFormatException::class.java) {
            backupEngine.parseBundle(payload)
        }
    }

    @Test
    fun parseRejectsUnknownSectionName() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine, mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"dark"}"""))
        val encoded = backupEngine.encodeBundle(bundle).replace("THEME_AND_PREFS", "NOT_A_SECTION")
        assertThrows(BackupFormatException::class.java) {
            backupEngine.parseBundle(encoded)
        }
    }

    @Test
    fun parseRejectsFutureSchemaVersion() {
        val backupEngine = engine()
        val future = cleanBundle(backupEngine).copy(schemaVersion = 2)
        assertThrows(UnsupportedSchemaVersionException::class.java) {
            backupEngine.parseBundle(backupEngine.encodeBundle(future))
        }
    }

    @Test
    fun parseRejectsNegativeSchemaVersion() {
        val backupEngine = engine()
        val old = cleanBundle(backupEngine).copy(schemaVersion = -1)
        assertThrows(UnsupportedSchemaVersionException::class.java) {
            backupEngine.parseBundle(backupEngine.encodeBundle(old))
        }
    }

    @Test
    fun parseRejectsBundleContainingSecretsEvenWithValidChecksum() {
        val backupEngine = engine()
        val secretSections = mapOf(
            BackupSection.THEME_AND_PREFS to """{"theme":"dark","access_token":"hidden-value"}""",
        )
        val crafted = AuraBackupBundle(
            schemaVersion = 1,
            appVersion = "1.0.0",
            createdAtMs = 1L,
            deviceModel = "XREAL Aura",
            sections = secretSections,
            sha256Checksum = AuraProfileBackupEngine.computeChecksum(secretSections),
        )
        assertThrows(BackupIntegrityException::class.java) {
            backupEngine.parseBundle(backupEngine.encodeBundle(crafted))
        }
    }

    // ── Secret-exclusion stripper ───────────────────────────────────────────

    @Test
    fun stripperRemovesOAuthAccessTokenKey() {
        val payload = """{"theme":"dark","access_token":"oauth-value"}"""
        val result = SecretExclusionStripper.scrub(
            mapOf(BackupSection.THEME_AND_PREFS to payload),
        )
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains("access_token"))
        assertFalse(cleaned.contains("oauth-value"))
        assertEquals("dark", parseObj(cleaned)["theme"]?.jsonPrimitive?.content)
        assertEquals(1, result.audit.scrubbedKeyCount)
        assertEquals(0, result.audit.scrubbedValueCount)
        assertEquals(1, result.audit.totalScrubbed)
        assertEquals(setOf(BackupSection.THEME_AND_PREFS), result.audit.affectedSections)
        assertFalse(result.audit.isClean)
    }

    @Test
    fun stripperRemovesCamelCaseRefreshToken() {
        val payload = """{"refreshToken":"refresh-abc","theme":"dark"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains("refreshToken"))
        assertFalse(cleaned.contains("refresh-abc"))
        assertEquals(1, result.audit.scrubbedKeyCount)
    }

    @Test
    fun stripperRemovesNestedOAuthSecretsAndClientSecret() {
        val payload = """{"oauth":{"access_token":"a","refresh_token":"r","client_secret":"c"},"theme":"dark"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        val obj = parseObj(cleaned)
        assertEquals("dark", obj["theme"]?.jsonPrimitive?.content)
        val oauth = obj["oauth"]?.jsonObject
        assertNotNull(oauth)
        assertTrue(oauth!!.isEmpty())
        assertFalse(cleaned.contains("access_token"))
        assertFalse(cleaned.contains("refresh_token"))
        assertFalse(cleaned.contains("client_secret"))
        assertEquals(3, result.audit.scrubbedKeyCount)
        assertEquals(3, result.audit.totalScrubbed)
    }

    @Test
    fun stripperRemovesWifiPasswordsFromNetworkArrays() {
        val payload = """{"networks":[{"ssid":"Home","wifi_password":"hunter2"},{"ssid":"Cafe","wpa_psk":"s3cr3t"}]}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains("wifi_password"))
        assertFalse(cleaned.contains("wpa_psk"))
        assertFalse(cleaned.contains("hunter2"))
        assertFalse(cleaned.contains("s3cr3t"))
        assertTrue(cleaned.contains("Home"))
        assertTrue(cleaned.contains("Cafe"))
        assertEquals(2, result.audit.scrubbedKeyCount)
    }

    @Test
    fun stripperRemovesSshPrivateKeyKeys() {
        val payload = """{"ssh_private_key":"placeholder-key-body","host":"workstation"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.SHORTCUTS to payload))
        val cleaned = result.sections.getValue(BackupSection.SHORTCUTS)
        assertFalse(cleaned.contains("ssh_private_key"))
        assertFalse(cleaned.contains("placeholder-key-body"))
        assertTrue(cleaned.contains("workstation"))
        assertEquals(1, result.audit.scrubbedKeyCount)
    }

    @Test
    fun stripperRemovesPemPrivateKeyValueUnderInnocentKey() {
        val payload =
            """{"note":"-----BEGIN OPENSSH PRIVATE KEY-----\nAAAAB3NzaC1lZDI1NTE5\n-----END OPENSSH PRIVATE KEY-----","theme":"dark"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains("PRIVATE KEY"))
        assertFalse(cleaned.contains("AAAAB3NzaC1lZDI1NTE5"))
        assertFalse(cleaned.contains("note"))
        assertEquals("dark", parseObj(cleaned)["theme"]?.jsonPrimitive?.content)
        assertEquals(1, result.audit.scrubbedValueCount)
        assertEquals(1, result.audit.totalScrubbed)
    }

    @Test
    fun stripperRemovesBearerTokenValue() {
        val payload = """{"header":"Bearer abcdefgh12345678","theme":"dark"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains("Bearer"))
        assertFalse(cleaned.contains("abcdefgh12345678"))
        assertEquals(1, result.audit.scrubbedValueCount)
    }

    @Test
    fun stripperRemovesJwtLookingValue() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijklmnop"
        val payload = """{"blob":"$jwt","theme":"dark"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains(jwt))
        assertFalse(cleaned.contains("eyJhbGci"))
        assertEquals(1, result.audit.scrubbedValueCount)
    }

    @Test
    fun stripperRemovesWellKnownTokenPrefixValue() {
        val token = "gh" + "p_" + "AbCdEfGhIjKlMnOpQrStUvWx"
        val payload = """{"blob":"$token","theme":"dark"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains(token))
        assertFalse(cleaned.contains("AbCdEfGhIjKlMnOp"))
        assertEquals(1, result.audit.scrubbedValueCount)
    }

    @Test
    fun stripperRedactsSecretValuesInsideArrays() {
        val payload = """["ok","Bearer abcdefgh12345678"]"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertTrue(cleaned.contains("ok"))
        assertTrue(cleaned.contains(SecretExclusionStripper.REDACTED))
        assertFalse(cleaned.contains("abcdefgh12345678"))
        assertEquals(1, result.audit.scrubbedValueCount)
    }

    @Test
    fun stripperScrubsPlainTextKeyValueLines() {
        val payload = "room=desk\nwifi_password=hunter2\nmode=cinema"
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.SHORTCUTS to payload))
        val cleaned = result.sections.getValue(BackupSection.SHORTCUTS)
        assertFalse(cleaned.contains("hunter2"))
        assertFalse(cleaned.contains("wifi_password"))
        assertTrue(cleaned.contains("room=desk"))
        assertTrue(cleaned.contains("mode=cinema"))
        assertTrue(cleaned.contains(SecretExclusionStripper.REDACTED))
        assertEquals(1, result.audit.scrubbedKeyCount)
    }

    @Test
    fun stripperScrubsPlainTextBearerTokenAndPemBlock() {
        val pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIBOgIBAAJBAK\n-----END RSA PRIVATE KEY-----"
        val payload = "header: Bearer abcdefgh12345678\n$pem\ntheme=dark"
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains("abcdefgh12345678"))
        assertFalse(cleaned.contains("MIIBOgIBAAJBAK"))
        assertTrue(cleaned.contains("theme=dark"))
        assertEquals(2, result.audit.scrubbedValueCount)
    }

    @Test
    fun stripperLeavesCleanConfigurationKeysUntouched() {
        val payload = """{"passwordlessMode":true,"tokenizer":"wordpiece","maxTokens":512,"wifiSsid":"Home","clientId":"public-id","oauthProvider":"google","refreshIntervalMs":30000,"theme":"dark"}"""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        assertEquals(payload, result.sections.getValue(BackupSection.THEME_AND_PREFS))
        assertTrue(result.audit.isClean)
    }

    @Test
    fun stripperForbiddenKeyDetectionHandlesNormalizedVariants() {
        val forbidden = listOf(
            "access_token",
            "refreshToken",
            "id_token",
            "authTokenValue",
            "client_secret",
            "oauthSecret",
            "wifi_password",
            "wifiPassphrase",
            "wifiPsk",
            "wpaPass",
            "ssh_private_key",
            "privateKey",
            "apiKey",
            "credential",
            "session_cookie",
            "authorization",
            "passphrase",
            "seedPhrase",
        )
        for (key in forbidden) {
            assertTrue("Expected forbidden key: $key", SecretExclusionStripper.isForbiddenKey(key))
        }
        val allowed = listOf(
            "theme",
            "ipdMm",
            "rooms",
            "tokenizer",
            "maxTokens",
            "tokenCount",
            "wifiSsid",
            "clientId",
            "oauthProvider",
            "passwordlessMode",
            "author",
            "refreshIntervalMs",
            "pronunciationLexicon",
        )
        for (key in allowed) {
            assertFalse("Expected allowed key: $key", SecretExclusionStripper.isForbiddenKey(key))
        }
    }

    @Test
    fun stripperLeavesCleanPayloadByteForByte() {
        val payload = "{\n  \"theme\" : \"blood-moon\",\n  \"accent\" : \"#d90429\"\n}"
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        assertEquals(payload, result.sections.getValue(BackupSection.THEME_AND_PREFS))
        assertEquals(0, result.audit.totalScrubbed)
        assertTrue(result.audit.isClean)
    }

    @Test
    fun createBundleStripsSecretsAndFlagsAuditCount() {
        val backupEngine = engine()
        val infected = mapOf(
            BackupSection.THEME_AND_PREFS to """{"theme":"dark","oauth":{"access_token":"oauth-leak-value","refresh_token":"refresh-leak-value"},"wifi_password":"hunter2"}""",
            BackupSection.SHORTCUTS to """{"note":"-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----","shortcuts":[]}""",
            BackupSection.VOICE_MACROS to """{"macros":[]}""",
        )
        val result = backupEngine.createBundleWithAudit(
            appVersion = "1.5.0",
            sections = infected,
            createdAtMs = 10L,
        )
        assertFalse(result.clean)
        assertEquals(3, result.audit.scrubbedKeyCount)
        assertEquals(1, result.audit.scrubbedValueCount)
        assertEquals(4, result.audit.totalScrubbed)
        assertEquals(
            setOf(BackupSection.THEME_AND_PREFS, BackupSection.SHORTCUTS),
            result.audit.affectedSections,
        )
        assertFalse(
            result.audit.scrubbedPaths.any {
                it.contains("oauth-leak-value") ||
                    it.contains("refresh-leak-value") ||
                    it.contains("hunter2")
            },
        )

        val serialized = backupEngine.encodeBundle(result.bundle)
        assertFalse(serialized.contains("access_token"))
        assertFalse(serialized.contains("refresh_token"))
        assertFalse(serialized.contains("oauth-leak-value"))
        assertFalse(serialized.contains("refresh-leak-value"))
        assertFalse(serialized.contains("hunter2"))
        assertFalse(serialized.contains("PRIVATE KEY"))
        assertEquals("dark", parseObj(result.bundle.sections.getValue(BackupSection.THEME_AND_PREFS))["theme"]?.jsonPrimitive?.content)
        // The sealed bundle itself is valid and importable.
        assertEquals(result.bundle, backupEngine.parseBundle(serialized))
    }

    @Test
    fun createBundleExposesLastAuditCount() {
        val backupEngine = engine()
        backupEngine.createBundle(
            appVersion = "1.0.0",
            sections = mapOf(
                BackupSection.THEME_AND_PREFS to """{"refresh_token":"r"}""",
            ),
            createdAtMs = 1L,
        )
        assertEquals(1, backupEngine.lastSecretExclusionAudit.totalScrubbed)
        assertEquals(1, backupEngine.lastSecretExclusionAudit.scrubbedKeyCount)
    }

    @Test
    fun sanitizeBundleReSealsPreviouslyInfectedBundle() {
        val backupEngine = engine()
        val infectedSections = mapOf(
            BackupSection.THEME_AND_PREFS to """{"theme":"dark","access_token":"bad"}""",
        )
        val infected = AuraBackupBundle(
            schemaVersion = 1,
            appVersion = "1.0.0",
            createdAtMs = 2L,
            sections = infectedSections,
            sha256Checksum = "not-a-valid-checksum",
        )
        val sanitized = backupEngine.sanitizeBundle(infected)
        assertEquals(1, sanitized.audit.totalScrubbed)
        assertFalse(sanitized.bundle.sections.getValue(BackupSection.THEME_AND_PREFS).contains("access_token"))
        val reparsed = backupEngine.parseBundle(backupEngine.encodeBundle(sanitized.bundle))
        assertEquals(sanitized.bundle, reparsed)
    }

    @Test
    fun containsSecretsHelperDetectsSecretAndCleanPayloads() {
        assertTrue(SecretExclusionStripper.containsSecrets("""{"wifi_password":"hunter2"}"""))
        assertFalse(SecretExclusionStripper.containsSecrets("""{"theme":"dark"}"""))
    }

    @Test
    fun stripperRedactsUnparseableJsonLookingText() {
        val payload = """{"theme":"dark","access_token":"leaked-value""""
        val result = SecretExclusionStripper.scrub(mapOf(BackupSection.THEME_AND_PREFS to payload))
        val cleaned = result.sections.getValue(BackupSection.THEME_AND_PREFS)
        assertFalse(cleaned.contains("leaked-value"))
        assertFalse(cleaned.contains("access_token"))
        assertTrue(result.audit.totalScrubbed > 0)
    }

    // ── Schema migration ────────────────────────────────────────────────────

    @Test
    fun migrateV0CompactsPayloadsAndSealsChecksum() {
        val backupEngine = engine()
        val prettyPayload = "{\n  \"ipdMm\" : 64.0,\n  \"eyeReliefMm\" : 12.0\n}"
        val legacy = AuraBackupBundle(
            schemaVersion = 0,
            appVersion = "0.9.0",
            createdAtMs = 5L,
            deviceModel = "XREAL Aura",
            sections = mapOf(BackupSection.OPTICAL_CALIBRATION to prettyPayload),
            sha256Checksum = "",
        )
        val migrated = backupEngine.migrateBundle(legacy)
        assertEquals(1, migrated.schemaVersion)
        assertEquals("""{"ipdMm":64.0,"eyeReliefMm":12.0}""", migrated.sections.getValue(BackupSection.OPTICAL_CALIBRATION))
        assertEquals(
            AuraProfileBackupEngine.computeChecksum(migrated.sections),
            migrated.sha256Checksum,
        )
        assertEquals(migrated, backupEngine.parseBundle(backupEngine.encodeBundle(migrated)))
    }

    @Test
    fun migrateV0ScrubsSecretsBeforeSealing() {
        val backupEngine = engine()
        val legacy = AuraBackupBundle(
            schemaVersion = 0,
            appVersion = "0.9.0",
            createdAtMs = 5L,
            sections = mapOf(
                BackupSection.THEME_AND_PREFS to """{"theme":"dark","access_token":"legacy-token"}""",
            ),
            sha256Checksum = "",
        )
        val migrated = backupEngine.migrateBundle(legacy)
        assertEquals(1, migrated.schemaVersion)
        assertFalse(migrated.sections.getValue(BackupSection.THEME_AND_PREFS).contains("access_token"))
        assertFalse(migrated.sections.getValue(BackupSection.THEME_AND_PREFS).contains("legacy-token"))
        assertEquals(migrated, backupEngine.parseBundle(backupEngine.encodeBundle(migrated)))
    }

    @Test
    fun parseBundleAutomaticallyMigratesLegacyV0() {
        val backupEngine = engine()
        val legacy = AuraBackupBundle(
            schemaVersion = 0,
            appVersion = "0.9.0",
            createdAtMs = 123L,
            sections = mapOf(
                BackupSection.SHORTCUTS to "{ \"shortcuts\" : [] }",
            ),
            sha256Checksum = "",
        )
        val parsed = backupEngine.parseBundle(backupEngine.encodeBundle(legacy))
        assertEquals(1, parsed.schemaVersion)
        assertEquals("""{"shortcuts":[]}""", parsed.sections.getValue(BackupSection.SHORTCUTS))
        assertEquals(
            AuraProfileBackupEngine.computeChecksum(parsed.sections),
            parsed.sha256Checksum,
        )
    }

    @Test
    fun parseBundleCanRejectLegacyMigrationWhenDisabled() {
        val backupEngine = engine()
        val legacy = AuraBackupBundle(
            schemaVersion = 0,
            appVersion = "0.9.0",
            createdAtMs = 123L,
            sections = mapOf(BackupSection.SHORTCUTS to """{"shortcuts":[]}"""),
            sha256Checksum = "",
        )
        assertThrows(UnsupportedSchemaVersionException::class.java) {
            backupEngine.parseBundle(backupEngine.encodeBundle(legacy), allowMigration = false)
        }
    }

    @Test
    fun migrateBundleIsNoOpAtCurrentSchemaVersion() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        assertEquals(bundle, backupEngine.migrateBundle(bundle))
        assertEquals(bundle, backupEngine.migrateBundle(bundle, targetVersion = 1))
    }

    @Test
    fun migrateBundleRejectsFutureTargetAndSourceVersions() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        assertThrows(UnsupportedSchemaVersionException::class.java) {
            backupEngine.migrateBundle(bundle, targetVersion = 2)
        }
        assertThrows(UnsupportedSchemaVersionException::class.java) {
            backupEngine.migrateBundle(bundle.copy(schemaVersion = 7))
        }
    }

    @Test
    fun migrateBundleRejectsDowngrade() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine).copy(schemaVersion = 1)
        assertThrows(BackupFormatException::class.java) {
            backupEngine.migrateBundle(bundle, targetVersion = 0)
        }
    }

    // ── Passphrase encryption ───────────────────────────────────────────────

    @Test
    fun encryptAndDecryptRoundTrip() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = backupEngine.encryptBundle(bundle, "correct horse battery staple")
        val plaintext = backupEngine.decryptArchive(archive, "correct horse battery staple")
        assertEquals(bundle, backupEngine.parseBundle(plaintext))
    }

    @Test
    fun encryptedArchiveCarriesPbkdf2MetadataAndExpectedSizes() {
        val backupEngine = engine(iterations = 2_000)
        val bundle = cleanBundle(backupEngine)
        val archiveText = backupEngine.encryptBundle(bundle, "passphrase-123")
        val archive = decodeArchive(archiveText)
        assertEquals(1, archive.formatVersion)
        assertEquals("PBKDF2WithHmacSHA256", archive.kdf)
        assertEquals(2_000, archive.iterations)
        assertEquals(16, Base64.getDecoder().decode(archive.saltBase64).size)
        assertEquals(12, Base64.getDecoder().decode(archive.ivBase64).size)
        assertTrue(Base64.getDecoder().decode(archive.ciphertextBase64).size > 16)
    }

    @Test
    fun encryptedArchiveDoesNotLeakPlaintextSections() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = backupEngine.encryptBundle(bundle, "passphrase-123")
        assertFalse(archive.contains("OPTICAL_CALIBRATION"))
        assertFalse(archive.contains("ipdMm"))
        assertFalse(archive.contains("Desk"))
        assertFalse(archive.contains("blood-moon"))
    }

    @Test
    fun encryptUsesFreshSaltAndIvEveryTime() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val firstText = backupEngine.encryptBundle(bundle, "passphrase-123")
        val secondText = backupEngine.encryptBundle(bundle, "passphrase-123")
        val first = decodeArchive(firstText)
        val second = decodeArchive(secondText)
        assertNotEquals(first.saltBase64, second.saltBase64)
        assertNotEquals(first.ivBase64, second.ivBase64)
        assertNotEquals(first.ciphertextBase64, second.ciphertextBase64)
        assertEquals(bundle, backupEngine.parseBundle(backupEngine.decryptArchive(firstText, "passphrase-123")))
        assertEquals(bundle, backupEngine.parseBundle(backupEngine.decryptArchive(secondText, "passphrase-123")))
    }

    @Test
    fun decryptWithWrongPassphraseFailsWithCryptoException() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = backupEngine.encryptBundle(bundle, "right-passphrase")
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(archive, "wrong-passphrase")
        }
    }

    @Test
    fun decryptWithTamperedCiphertextFails() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = decodeArchive(backupEngine.encryptBundle(bundle, "passphrase-123"))
        val tampered = archive.copy(ciphertextBase64 = flipBase64Char(archive.ciphertextBase64))
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(encodeArchive(tampered), "passphrase-123")
        }
    }

    @Test
    fun decryptWithTamperedIterationsHeaderFails() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = decodeArchive(backupEngine.encryptBundle(bundle, "passphrase-123"))
        val tampered = archive.copy(iterations = archive.iterations + 1_000)
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(encodeArchive(tampered), "passphrase-123")
        }
    }

    @Test
    fun decryptWithTamperedSaltOrIvHeaderFails() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = decodeArchive(backupEngine.encryptBundle(bundle, "passphrase-123"))
        val saltTampered = archive.copy(saltBase64 = flipBase64Char(archive.saltBase64))
        val ivTampered = archive.copy(ivBase64 = flipBase64Char(archive.ivBase64))
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(encodeArchive(saltTampered), "passphrase-123")
        }
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(encodeArchive(ivTampered), "passphrase-123")
        }
    }

    @Test
    fun decryptRejectsMalformedArchiveJson() {
        val backupEngine = engine()
        assertThrows(BackupFormatException::class.java) {
            backupEngine.decryptArchive("{not json", "passphrase-123")
        }
        assertThrows(BackupFormatException::class.java) {
            backupEngine.decryptArchive("""{"formatVersion":1}""", "passphrase-123")
        }
    }

    @Test
    fun decryptRejectsEmptyPassphrase() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = backupEngine.encryptBundle(bundle, "passphrase-123")
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(archive, "")
        }
    }

    @Test
    fun decryptRejectsInvalidSaltAndIvSizes() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = decodeArchive(backupEngine.encryptBundle(bundle, "passphrase-123"))
        val badSalt = archive.copy(saltBase64 = Base64.getEncoder().encodeToString(ByteArray(8)))
        val badIv = archive.copy(ivBase64 = Base64.getEncoder().encodeToString(ByteArray(8)))
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(encodeArchive(badSalt), "passphrase-123")
        }
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(encodeArchive(badIv), "passphrase-123")
        }
    }

    @Test
    fun decryptRejectsUnsupportedArchiveFormatOrKdf() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = decodeArchive(backupEngine.encryptBundle(bundle, "passphrase-123"))
        assertThrows(UnsupportedSchemaVersionException::class.java) {
            backupEngine.decryptArchive(encodeArchive(archive.copy(formatVersion = 99)), "passphrase-123")
        }
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.decryptArchive(encodeArchive(archive.copy(kdf = "MD5")), "passphrase-123")
        }
    }

    @Test
    fun encryptRejectsEmptyPassphrase() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        assertThrows(IllegalArgumentException::class.java) {
            backupEngine.encryptBundle(bundle, "")
        }
    }

    @Test
    fun engineRejectsOutOfRangePbkdf2Iterations() {
        assertThrows(IllegalArgumentException::class.java) {
            AuraProfileBackupEngine(pbkdf2Iterations = 999)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AuraProfileBackupEngine(pbkdf2Iterations = 5_000_001)
        }
    }

    @Test
    fun decryptUsesIterationsStoredInArchiveNotEngineDefault() {
        val encryptingEngine = engine(iterations = 1_000)
        val decryptingEngine = engine(iterations = 3_000)
        val bundle = cleanBundle(encryptingEngine)
        val archive = encryptingEngine.encryptBundle(bundle, "passphrase-123")
        val plaintext = decryptingEngine.decryptArchive(archive, "passphrase-123")
        assertEquals(bundle, decryptingEngine.parseBundle(plaintext))
    }

    @Test
    fun defaultEngineSealsWithDefaultIterationCount() {
        val backupEngine = AuraProfileBackupEngine()
        val bundle = cleanBundle(backupEngine)
        val archive = decodeArchive(backupEngine.encryptBundle(bundle, "passphrase-123"))
        assertEquals(AuraProfileBackupEngine.DEFAULT_PBKDF2_ITERATIONS, archive.iterations)
        assertEquals(120_000, archive.iterations)
    }

    @Test
    fun exportAndImportPlainBundleRoundTrips() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val exported = backupEngine.exportBundle(bundle)
        assertEquals(bundle, backupEngine.importBundle(exported))
    }

    @Test
    fun exportAndImportEncryptedBundleRoundTrips() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val exported = backupEngine.exportBundle(bundle, passphrase = "passphrase-123")
        assertTrue(exported.contains("ciphertextBase64"))
        assertEquals(bundle, backupEngine.importBundle(exported, passphrase = "passphrase-123"))
    }

    @Test
    fun importEncryptedBundleRequiresCorrectPassphrase() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val exported = backupEngine.exportBundle(bundle, passphrase = "passphrase-123")
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.importBundle(exported)
        }
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.importBundle(exported, passphrase = "wrong")
        }
    }

    @Test
    fun importRejectsTamperedEncryptedArchive() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val archive = decodeArchive(backupEngine.encryptBundle(bundle, "passphrase-123"))
        val tampered = encodeArchive(archive.copy(ciphertextBase64 = flipBase64Char(archive.ciphertextBase64)))
        assertThrows(BackupCryptoException::class.java) {
            backupEngine.importBundle(tampered, passphrase = "passphrase-123")
        }
    }

    @Test
    fun importRejectsEmptyPayload() {
        val backupEngine = engine()
        assertThrows(BackupFormatException::class.java) {
            backupEngine.importBundle("  ", passphrase = "passphrase-123")
        }
    }

    // ── Preview + selective restore ─────────────────────────────────────────

    @Test
    fun previewShowsAddedSections() {
        val backupEngine = engine()
        val bundle = cleanBundle(
            backupEngine,
            mapOf(
                BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}""",
                BackupSection.THEME_AND_PREFS to """{"theme":"dark"}""",
            ),
        )
        val preview = backupEngine.previewRestore(bundle)
        assertEquals(
            setOf(BackupSection.OPTICAL_CALIBRATION, BackupSection.THEME_AND_PREFS),
            preview.addedSections,
        )
        assertTrue(preview.changedSections.isEmpty())
        assertTrue(preview.unchangedSections.isEmpty())
        assertTrue(preview.localOnlySections.isEmpty())
        assertTrue(preview.hasChanges)
        assertEquals(2, preview.totalSections)
    }

    @Test
    fun previewShowsChangedAndUnchangedSections() {
        val sections = sampleSections()
        val backupEngine = engine(initialSections = sections)
        val bundle = cleanBundle(
            backupEngine,
            sections + (BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":66.0,"eyeReliefMm":12.0}"""),
        )
        val preview = backupEngine.previewRestore(bundle)
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), preview.changedSections)
        assertEquals(8, preview.unchangedSections.size)
        assertTrue(preview.addedSections.isEmpty())
        assertTrue(preview.hasChanges)
        assertEquals(9, preview.totalSections)
    }

    @Test
    fun previewShowsUnchangedWhenLocalMatchesBackup() {
        val sections = sampleSections()
        val backupEngine = engine(initialSections = sections)
        val bundle = cleanBundle(backupEngine, sections)
        val preview = backupEngine.previewRestore(bundle)
        assertTrue(preview.addedSections.isEmpty())
        assertTrue(preview.changedSections.isEmpty())
        assertEquals(BackupSection.entries.toSet(), preview.unchangedSections)
        assertFalse(preview.hasChanges)
    }

    @Test
    fun previewReportsLocalOnlySections() {
        val backupEngine = engine(
            initialSections = mapOf(
                BackupSection.ACCESSIBILITY to """{"textScale":1.4}""",
                BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}""",
            ),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}"""),
        )
        val preview = backupEngine.previewRestore(bundle)
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), preview.unchangedSections)
        assertEquals(setOf(BackupSection.ACCESSIBILITY), preview.localOnlySections)
        assertEquals(1, preview.totalSections)
    }

    @Test
    fun previewTreatsSemanticallyEqualJsonAsUnchanged() {
        val backupEngine = engine(
            initialSections = mapOf(
                BackupSection.THEME_AND_PREFS to """{"theme":"dark","accent":"#d90429"}""",
            ),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.THEME_AND_PREFS to """{ "accent" : "#d90429" , "theme" : "dark" }"""),
        )
        val preview = backupEngine.previewRestore(bundle)
        assertEquals(setOf(BackupSection.THEME_AND_PREFS), preview.unchangedSections)
        assertTrue(preview.changedSections.isEmpty())
    }

    @Test
    fun previewWithExplicitCurrentSectionsUsesProvidedMap() {
        val backupEngine = engine(
            initialSections = mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"local"}"""),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"backup"}"""),
        )
        val explicit = backupEngine.previewRestore(
            bundle,
            mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"backup"}"""),
        )
        assertEquals(setOf(BackupSection.THEME_AND_PREFS), explicit.unchangedSections)
        assertTrue(explicit.changedSections.isEmpty())
        // Engine local state was not consulted or modified.
        assertEquals(
            mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"local"}"""),
            backupEngine.localSections(),
        )
    }

    @Test
    fun previewRejectsTamperedBundle() {
        val backupEngine = engine()
        val bundle = cleanBundle(backupEngine)
        val tampered = bundle.copy(
            sections = bundle.sections + (BackupSection.THEME_AND_PREFS to """{"theme":"evil"}"""),
        )
        assertThrows(BackupIntegrityException::class.java) {
            backupEngine.previewRestore(tampered)
        }
    }

    @Test
    fun previewRejectsSecretContainingBundleWithValidChecksum() {
        val backupEngine = engine()
        val sections = mapOf(BackupSection.THEME_AND_PREFS to """{"wifi_password":"hunter2"}""")
        val crafted = AuraBackupBundle(
            appVersion = "1.0.0",
            createdAtMs = 1L,
            sections = sections,
            sha256Checksum = AuraProfileBackupEngine.computeChecksum(sections),
        )
        assertThrows(BackupIntegrityException::class.java) {
            backupEngine.previewRestore(crafted)
        }
    }

    @Test
    fun previewMigratesLegacyBundle() {
        val backupEngine = engine(
            initialSections = mapOf(BackupSection.SHORTCUTS to """{"shortcuts":[]}"""),
        )
        val legacy = AuraBackupBundle(
            schemaVersion = 0,
            appVersion = "0.9.0",
            createdAtMs = 1L,
            sections = mapOf(BackupSection.SHORTCUTS to """{ "shortcuts" : [] }"""),
            sha256Checksum = "",
        )
        val preview = backupEngine.previewRestore(legacy)
        assertEquals(setOf(BackupSection.SHORTCUTS), preview.unchangedSections)
    }

    @Test
    fun restoreSectionsReplacesOnlySelectedSections() {
        val backupEngine = engine(
            initialSections = mapOf(
                BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":60.0}""",
                BackupSection.SPATIAL_ROOMS to """{"rooms":[{"id":"old"}]}""",
                BackupSection.ACCESSIBILITY to """{"textScale":1.0}""",
            ),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(
                BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}""",
                BackupSection.SPATIAL_ROOMS to """{"rooms":[{"id":"new"}]}""",
            ),
        )
        val result = backupEngine.restoreSections(
            bundle,
            selectedSections = setOf(BackupSection.OPTICAL_CALIBRATION),
        )
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), result.restoredSections)
        assertTrue(result.skippedSections.isEmpty())
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), result.updatedSections)
        assertEquals(RestoreMode.REPLACE, result.mode)
        assertEquals(
            """{"ipdMm":64.5}""",
            result.sections.getValue(BackupSection.OPTICAL_CALIBRATION),
        )
        assertEquals(
            """{"rooms":[{"id":"old"}]}""",
            result.sections.getValue(BackupSection.SPATIAL_ROOMS),
        )
        assertEquals(
            """{"textScale":1.0}""",
            result.sections.getValue(BackupSection.ACCESSIBILITY),
        )
        assertEquals(result.sections, backupEngine.localSections())
    }

    @Test
    fun restoreSectionsDefaultModeReplacesWholeSection() {
        val backupEngine = engine(
            initialSections = mapOf(
                BackupSection.SPATIAL_ROOMS to """{"rooms":[{"id":"old"}],"localOnly":true}""",
            ),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.SPATIAL_ROOMS to """{"rooms":[{"id":"new"}]}"""),
        )
        backupEngine.restoreSections(bundle, setOf(BackupSection.SPATIAL_ROOMS))
        assertEquals(
            """{"rooms":[{"id":"new"}]}""",
            backupEngine.localSections().getValue(BackupSection.SPATIAL_ROOMS),
        )
    }

    @Test
    fun restoreSectionsSkipsSectionsMissingFromBundle() {
        val backupEngine = engine()
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}"""),
        )
        val result = backupEngine.restoreSections(
            bundle,
            setOf(BackupSection.OPTICAL_CALIBRATION, BackupSection.GAME_PROFILES),
        )
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), result.restoredSections)
        assertEquals(setOf(BackupSection.GAME_PROFILES), result.skippedSections)
        assertNull(result.sections[BackupSection.GAME_PROFILES])
    }

    @Test
    fun restoreSectionsEmptySelectionIsNoOp() {
        val local = mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"local"}""")
        val backupEngine = engine(initialSections = local)
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.THEME_AND_PREFS to """{"theme":"backup"}"""),
        )
        val result = backupEngine.restoreSections(bundle, emptySet())
        assertTrue(result.restoredSections.isEmpty())
        assertTrue(result.skippedSections.isEmpty())
        assertTrue(result.updatedSections.isEmpty())
        assertEquals(local, result.sections)
        assertEquals(local, backupEngine.localSections())
    }

    @Test
    fun restoreSectionsAddsMissingLocalSection() {
        val backupEngine = engine()
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}"""),
        )
        val result = backupEngine.restoreSections(
            bundle,
            setOf(BackupSection.OPTICAL_CALIBRATION),
        )
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), result.restoredSections)
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), result.updatedSections)
        assertEquals(
            """{"ipdMm":64.5}""",
            backupEngine.localSections().getValue(BackupSection.OPTICAL_CALIBRATION),
        )
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), result.preview.addedSections)
    }

    @Test
    fun restoreSectionsMergeDeepMergesJsonObjects() {
        val backupEngine = engine(
            initialSections = mapOf(
                BackupSection.SPATIAL_ROOMS to
                    """{"rooms":[{"id":"desk"}],"layout":{"scale":1,"wallpaper":"dark"},"keep":"local"}""",
            ),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(
                BackupSection.SPATIAL_ROOMS to
                    """{"rooms":[{"id":"couch"}],"layout":{"scale":2},"extra":true}""",
            ),
        )
        val result = backupEngine.restoreSections(
            bundle,
            setOf(BackupSection.SPATIAL_ROOMS),
            mode = RestoreMode.MERGE,
        )
        val merged = parseObj(result.sections.getValue(BackupSection.SPATIAL_ROOMS))
        assertEquals("local", merged["keep"]?.jsonPrimitive?.content)
        assertEquals(true, merged["extra"]?.jsonPrimitive?.boolean)
        assertEquals("couch", merged["rooms"]!!.jsonArrayOfFirst()["id"]?.jsonPrimitive?.content)
        val layout = merged["layout"]!!.jsonObject
        assertEquals(2, layout["scale"]?.jsonPrimitive?.int)
        assertEquals("dark", layout["wallpaper"]?.jsonPrimitive?.content)
    }

    @Test
    fun restoreSectionsMergeReplacesArraysAndPrimitives() {
        val backupEngine = engine(
            initialSections = mapOf(
                BackupSection.SHORTCUTS to """{"chord":"old","list":[1,2,3],"nested":{"a":1,"b":2}}""",
            ),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(
                BackupSection.SHORTCUTS to """{"chord":"new","list":[9],"nested":{"a":5}}""",
            ),
        )
        val result = backupEngine.restoreSections(
            bundle,
            setOf(BackupSection.SHORTCUTS),
            mode = RestoreMode.MERGE,
        )
        val merged = parseObj(result.sections.getValue(BackupSection.SHORTCUTS))
        assertEquals("new", merged["chord"]?.jsonPrimitive?.content)
        assertEquals(1, (merged["list"] as JsonArray).size)
        val nested = merged["nested"]!!.jsonObject
        assertEquals(5, nested["a"]?.jsonPrimitive?.int)
        assertEquals(2, nested["b"]?.jsonPrimitive?.int)
    }

    @Test
    fun restoreSectionsMergeFallsBackToReplaceForNonJsonPayloads() {
        val backupEngine = engine(
            initialSections = mapOf(BackupSection.THEME_AND_PREFS to "plain-old"),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.THEME_AND_PREFS to "plain-new"),
        )
        backupEngine.restoreSections(
            bundle,
            setOf(BackupSection.THEME_AND_PREFS),
            mode = RestoreMode.MERGE,
        )
        assertEquals(
            "plain-new",
            backupEngine.localSections().getValue(BackupSection.THEME_AND_PREFS),
        )
    }

    @Test
    fun restoreSectionsMergeReplacesNonObjectJsonPayloads() {
        val backupEngine = engine(
            initialSections = mapOf(BackupSection.WORKSPACE_TEMPLATES to """[1,2]"""),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.WORKSPACE_TEMPLATES to """[3]"""),
        )
        backupEngine.restoreSections(
            bundle,
            setOf(BackupSection.WORKSPACE_TEMPLATES),
            mode = RestoreMode.MERGE,
        )
        assertEquals(
            """[3]""",
            backupEngine.localSections().getValue(BackupSection.WORKSPACE_TEMPLATES),
        )
    }

    @Test
    fun restoreSectionsDoesNotMutateLocalStateOnTamperedBundle() {
        val local = mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":60.0}""")
        val backupEngine = engine(initialSections = local)
        val clean = cleanBundle(
            backupEngine,
            mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}"""),
        )
        val tampered = clean.copy(
            sections = mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":99.0}"""),
        )
        assertThrows(BackupIntegrityException::class.java) {
            backupEngine.restoreSections(tampered, setOf(BackupSection.OPTICAL_CALIBRATION))
        }
        assertEquals(local, backupEngine.localSections())
    }

    @Test
    fun restoreSectionsMigratesLegacyBundle() {
        val backupEngine = engine()
        val legacy = AuraBackupBundle(
            schemaVersion = 0,
            appVersion = "0.9.0",
            createdAtMs = 1L,
            sections = mapOf(BackupSection.OPTICAL_CALIBRATION to "{ \"ipdMm\" : 63.0 }"),
            sha256Checksum = "",
        )
        val result = backupEngine.restoreSections(legacy, setOf(BackupSection.OPTICAL_CALIBRATION))
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), result.updatedSections)
        assertEquals(
            """{"ipdMm":63.0}""",
            backupEngine.localSections().getValue(BackupSection.OPTICAL_CALIBRATION),
        )
    }

    @Test
    fun restoreSectionsReportsUnchangedSelectedSectionAsRestoredButNotUpdated() {
        val payload = """{"theme":"dark"}"""
        val backupEngine = engine(
            initialSections = mapOf(BackupSection.THEME_AND_PREFS to payload),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.THEME_AND_PREFS to payload),
        )
        val result = backupEngine.restoreSections(bundle, setOf(BackupSection.THEME_AND_PREFS))
        assertEquals(setOf(BackupSection.THEME_AND_PREFS), result.restoredSections)
        assertTrue(result.updatedSections.isEmpty())
        assertEquals(payload, backupEngine.localSections().getValue(BackupSection.THEME_AND_PREFS))
        assertTrue(result.preview.unchangedSections.contains(BackupSection.THEME_AND_PREFS))
    }

    @Test
    fun restoreAllAppliesEveryBundleSectionAndKeepsLocalOnlySections() {
        val backupEngine = engine(
            initialSections = mapOf(
                BackupSection.ACCESSIBILITY to """{"textScale":1.6}""",
                BackupSection.THEME_AND_PREFS to """{"theme":"old"}""",
            ),
        )
        val bundleSections = mapOf(
            BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}""",
            BackupSection.THEME_AND_PREFS to """{"theme":"new"}""",
        )
        val bundle = cleanBundle(backupEngine, bundleSections)
        val result = backupEngine.restoreAll(bundle)
        assertEquals(bundleSections.keys, result.restoredSections)
        assertEquals(bundleSections, backupEngine.localSections().filterKeys { it in bundleSections })
        assertEquals(
            """{"textScale":1.6}""",
            backupEngine.localSections().getValue(BackupSection.ACCESSIBILITY),
        )
    }

    @Test
    fun restoreUpdatesPreviewOnSubsequentDryRun() {
        val backupEngine = engine(
            initialSections = mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":60.0}"""),
        )
        val bundle = cleanBundle(
            backupEngine,
            mapOf(BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5}"""),
        )
        val before = backupEngine.previewRestore(bundle)
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), before.changedSections)
        backupEngine.restoreSections(bundle, setOf(BackupSection.OPTICAL_CALIBRATION))
        val after = backupEngine.previewRestore(bundle)
        assertEquals(setOf(BackupSection.OPTICAL_CALIBRATION), after.unchangedSections)
        assertFalse(after.hasChanges)
    }

    @Test
    fun localSectionManagementHelpersWork() {
        val backupEngine = engine()
        backupEngine.putLocalSection(BackupSection.THEME_AND_PREFS, """{"theme":"dark"}""")
        assertEquals(
            """{"theme":"dark"}""",
            backupEngine.localSections().getValue(BackupSection.THEME_AND_PREFS),
        )
        backupEngine.removeLocalSection(BackupSection.THEME_AND_PREFS)
        assertTrue(backupEngine.localSections().isEmpty())
        backupEngine.setLocalSections(sampleSections())
        assertEquals(9, backupEngine.localSections().size)
        backupEngine.clearLocalSections()
        assertTrue(backupEngine.localSections().isEmpty())
    }

    @Test
    fun readmeStyleEndToEndFlow() {
        // Build a profile, strip secrets, export encrypted, import on a new
        // device, preview and selectively restore only selected sections.
        val oldDevice = engine()
        val localProfile = mapOf(
            BackupSection.OPTICAL_CALIBRATION to """{"ipdMm":64.5,"eyeReliefMm":12.0}""",
            BackupSection.SPATIAL_ROOMS to """{"rooms":[{"id":"desk","name":"Desk"}]}""",
            BackupSection.THEME_AND_PREFS to """{"theme":"blood-moon"}""",
            BackupSection.VOICE_MACROS to """{"oauth":{"refresh_token":"leaked"},"macros":[]}""",
        )
        val creation = oldDevice.createBundleWithAudit(
            appVersion = "1.6.0",
            sections = localProfile,
            createdAtMs = 777L,
        )
        assertEquals(1, creation.audit.totalScrubbed)
        val archive = oldDevice.exportBundle(creation.bundle, passphrase = "migrate-me")
        assertFalse(archive.contains("leaked"))

        val newDevice = engine(iterations = 2_000)
        newDevice.putLocalSection(BackupSection.ACCESSIBILITY, """{"textScale":1.2}""")
        val imported = newDevice.importBundle(archive, passphrase = "migrate-me")
        val preview = newDevice.previewRestore(imported)
        assertEquals(
            setOf(
                BackupSection.OPTICAL_CALIBRATION,
                BackupSection.SPATIAL_ROOMS,
                BackupSection.THEME_AND_PREFS,
                BackupSection.VOICE_MACROS,
            ),
            preview.addedSections,
        )
        assertEquals(setOf(BackupSection.ACCESSIBILITY), preview.localOnlySections)

        val restored = newDevice.restoreSections(
            imported,
            setOf(BackupSection.OPTICAL_CALIBRATION, BackupSection.THEME_AND_PREFS),
        )
        assertEquals(
            setOf(BackupSection.OPTICAL_CALIBRATION, BackupSection.THEME_AND_PREFS),
            restored.restoredSections,
        )
        assertTrue(newDevice.localSections().containsKey(BackupSection.ACCESSIBILITY))
        assertFalse(newDevice.localSections().containsKey(BackupSection.SPATIAL_ROOMS))
        assertEquals(
            """{"ipdMm":64.5,"eyeReliefMm":12.0}""",
            newDevice.localSections().getValue(BackupSection.OPTICAL_CALIBRATION),
        )
    }

    private fun kotlinx.serialization.json.JsonElement.jsonArrayOfFirst(): JsonObject =
        (this as JsonArray)[0].jsonObject
}
