package com.bloodaura.core.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Every restorable slice of a Blood Aura profile. Sections are kept as opaque
 * UTF-8 strings (usually compact JSON) so the backup engine can migrate,
 * checksum, scrub and merge them without depending on feature modules.
 */
@Serializable
enum class BackupSection {
    OPTICAL_CALIBRATION,
    SPATIAL_ROOMS,
    WORKSPACE_TEMPLATES,
    VOICE_MACROS,
    GAME_PROFILES,
    SHORTCUTS,
    ACCESSIBILITY,
    THEME_AND_PREFS,
    PRONUNCIATION_LEXICON,
}

/**
 * Portable signed snapshot of a full Blood Aura XR profile.
 *
 * [sha256Checksum] is the canonical SHA-256 over the sorted section entries
 * (see [AuraProfileBackupEngine.computeChecksum]). Any modification to a
 * section payload or to the set of sections invalidates the checksum.
 */
@Serializable
data class AuraBackupBundle(
    val schemaVersion: Int = 1,
    val appVersion: String,
    val createdAtMs: Long,
    val deviceModel: String = "XREAL Aura",
    val sections: Map<BackupSection, String>,
    val sha256Checksum: String = "",
)

/**
 * Passphrase-encrypted wrapper for a backup bundle.
 *
 * [ciphertextBase64] contains the AES-256-GCM ciphertext followed by its
 * 128-bit authentication tag. The key is derived from the passphrase with
 * PBKDF2WithHmacSHA256 using [saltBase64] and [iterations].
 */
@Serializable
data class EncryptedBackupArchive(
    val formatVersion: Int = AuraProfileBackupEngine.ARCHIVE_FORMAT_VERSION,
    val kdf: String = AuraProfileBackupEngine.KDF_NAME,
    val iterations: Int,
    val saltBase64: String,
    val ivBase64: String,
    val ciphertextBase64: String,
)

/** Base class for all backup, restore, migration and encryption failures. */
open class BackupException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** Raised when a bundle checksum fails or secret material is detected on import. */
class BackupIntegrityException(
    message: String,
    cause: Throwable? = null,
) : BackupException(message, cause)

/** Raised when a payload is not a valid backup bundle or archive envelope. */
class BackupFormatException(
    message: String,
    cause: Throwable? = null,
) : BackupException(message, cause)

/** Raised when encryption/decryption fails (wrong passphrase or tampering). */
class BackupCryptoException(
    message: String,
    cause: Throwable? = null,
) : BackupException(message, cause)

/** Raised when a bundle uses a schema version outside the supported migration range. */
class UnsupportedSchemaVersionException(
    message: String,
    cause: Throwable? = null,
) : BackupException(message, cause)

/** Structured report of every secret entry removed or rejected by the stripper. */
data class SecretExclusionAudit(
    val scrubbedKeyCount: Int = 0,
    val scrubbedValueCount: Int = 0,
    val affectedSections: Set<BackupSection> = emptySet(),
    val scrubbedPaths: List<String> = emptyList(),
) {
    /** Total number of forbidden keys and secret-looking values scrubbed. */
    val totalScrubbed: Int get() = scrubbedKeyCount + scrubbedValueCount

    /** Alias for [totalScrubbed]. */
    val scrubbedCount: Int get() = totalScrubbed

    /** True when no secret material was found. */
    val isClean: Boolean get() = totalScrubbed == 0
}

/** Result of scrubbing all sections of a backup. */
data class SecretScrubResult(
    val sections: Map<BackupSection, String>,
    val audit: SecretExclusionAudit,
)

/** Bundle returned by [AuraProfileBackupEngine.createBundleWithAudit]. */
data class BackupCreationResult(
    val bundle: AuraBackupBundle,
    val audit: SecretExclusionAudit,
) {
    val checksum: String get() = bundle.sha256Checksum
    val clean: Boolean get() = audit.isClean
}

/** How selected sections are applied during a restore. */
enum class RestoreMode {
    /** Deep-merge JSON object payloads (backup wins) and keep local-only keys. */
    MERGE,

    /** Replace each selected section payload wholesale with the backup payload. */
    REPLACE,
}

/** Dry-run diff of a backup against the local profile. */
data class RestorePreview(
    val addedSections: Set<BackupSection>,
    val changedSections: Set<BackupSection>,
    val unchangedSections: Set<BackupSection>,
    val localOnlySections: Set<BackupSection> = emptySet(),
) {
    val hasChanges: Boolean get() = addedSections.isNotEmpty() || changedSections.isNotEmpty()
    val totalSections: Int get() = addedSections.size + changedSections.size + unchangedSections.size
}

/** Outcome of applying selected sections from a verified backup bundle. */
data class RestoreResult(
    val restoredSections: Set<BackupSection>,
    val skippedSections: Set<BackupSection>,
    val updatedSections: Set<BackupSection>,
    val mode: RestoreMode,
    val preview: RestorePreview,
    val sections: Map<BackupSection, String>,
)

/**
 * Mandatory secret-exclusion stripper.
 *
 * Walks JSON object/array payloads and plain-text payloads, removes forbidden
 * credential keys (OAuth/access/refresh tokens, SSH/PEM private keys, Wi-Fi
 * passwords/PSKs, client secrets, credentials, cookies, etc.), and redacts
 * secret-looking values (PEM blocks, Bearer tokens, JWTs and well-known token
 * prefixes). Secret values are never included in the audit or error messages.
 */
object SecretExclusionStripper {

    const val REDACTED: String = "[REDACTED]"

    private val json: Json = Json {
        isLenient = false
        ignoreUnknownKeys = true
    }

    private val ALLOWED_KEYS: Set<String> = setOf(
        "tokenizer",
        "tokenization",
        "tokens",
        "maxtokens",
        "tokencount",
        "tokenlimit",
        "tokenbudget",
        "passwordlessmode",
        "secretary",
    )

    private val TOKEN_COMPOUNDS: List<String> = listOf(
        "accesstoken",
        "refreshtoken",
        "idtoken",
        "authtoken",
        "oauthtoken",
        "bearertoken",
        "sessiontoken",
        "apitoken",
        "githubtoken",
        "devicetoken",
        "csrftoken",
        "xsrftoken",
        "securitytoken",
        "tokenvalue",
        "tokensecret",
        "tokenkey",
    )

    /** PEM private key block, including unclosed blocks. */
    private val PEM_PRIVATE_KEY_REGEX = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z0-9 ]*PRIVATE KEY-----|$)""",
    )

    private val BEARER_TOKEN_REGEX = Regex(
        """(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}""",
    )

    private val JWT_REGEX = Regex(
        """\beyJ[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{6,}\b""",
    )

    // Patterns are assembled from fragments so raw credential prefixes never
    // appear verbatim in source or logs.
    private val TOKEN_PREFIX_REGEX = Regex(
        "(?<![A-Za-z0-9])(?:" + listOf(
            "gh" + "[pousr]_[A-Za-z0-9]{10,}",
            "github" + "_pat_[A-Za-z0-9_]{10,}",
            "s" + "k-[A-Za-z0-9_-]{10,}",
            "AK" + "IA[0-9A-Z]{16}",
            "AS" + "IA[0-9A-Z]{16}",
            "xo" + "x[bpa]-[A-Za-z0-9-]{10,}",
            "ya" + "29\\.[A-Za-z0-9._-]{10,}",
            "AI" + "za[0-9A-Za-z_-]{20,}",
        ).joinToString("|") + ")(?![A-Za-z0-9])",
    )

    private val TEXT_KEY_VALUE_LINE = Regex(
        """(?m)^(\s*["']?([A-Za-z0-9_.-]+)["']?\s*[:=]\s*)(.*)$""",
    )

    private val TEXT_KEY_VALUE_INLINE = Regex(
        """(^|[\s,;{])(["']?)([A-Za-z0-9_.-]+)\2(\s*[:=]\s*)(["']?)([^\s,;}'"]+)\5""",
    )

    /**
     * Scrubs every forbidden key/value from [sections] and reports the count.
     * The returned map preserves the relative order of [sections]; clean
     * payloads are returned byte-for-byte unchanged.
     */
    fun scrub(sections: Map<BackupSection, String>): SecretScrubResult {
        val counter = ScrubCounter()
        val cleaned = LinkedHashMap<BackupSection, String>(sections.size)
        for ((section, payload) in sections) {
            cleaned[section] = scrubPayload(payload, section, counter)
        }
        return SecretScrubResult(cleaned, counter.toAudit())
    }

    /** Audits [sections] without returning sanitized payloads. */
    fun audit(sections: Map<BackupSection, String>): SecretExclusionAudit = scrub(sections).audit

    /** Returns true when [payload] contains any forbidden key or secret value. */
    fun containsSecrets(payload: String): Boolean =
        scrub(mapOf(BackupSection.THEME_AND_PREFS to payload)).audit.totalScrubbed > 0

    /** Case- and separator-insensitive forbidden credential key test. */
    fun isForbiddenKey(key: String): Boolean {
        val normalized = normalizeKey(key)
        if (normalized.isEmpty()) return false
        if (normalized in ALLOWED_KEYS) return false
        if (normalized.contains("tokenizer") ||
            normalized.contains("tokenization") ||
            normalized.contains("tokencount") ||
            normalized.contains("tokenlimit") ||
            normalized.contains("tokenbudget") ||
            normalized.contains("maxtoken")
        ) {
            return false
        }
        if (normalized.contains("passwordless")) return false
        if (normalized.contains("password") ||
            normalized.contains("passwd") ||
            normalized.contains("passphrase") ||
            normalized.contains("passcode")
        ) {
            return true
        }
        if (normalized == "pwd" || normalized.endsWith("pwd")) return true
        if (normalized.contains("secret")) return true
        if (normalized.contains("privatekey") || normalized.contains("privkey")) return true
        if (normalized.contains("private") && normalized.contains("key")) return true
        if (normalized.contains("ssh") &&
            (normalized.contains("private") || normalized.contains("key"))
        ) {
            return true
        }
        if (normalized.startsWith("idrsa") ||
            normalized.startsWith("ided25519") ||
            normalized.startsWith("idecdsa") ||
            normalized == "pem" ||
            normalized.endsWith("pem")
        ) {
            return true
        }
        if (normalized.contains("token") &&
            (normalized == "token" ||
                normalized.endsWith("token") ||
                normalized.startsWith("token") ||
                TOKEN_COMPOUNDS.any { normalized.contains(it) })
        ) {
            return true
        }
        if (normalized.contains("apikey") || normalized.contains("accesskey")) return true
        if (normalized.contains("credential")) return true
        if (normalized.contains("cookie")) return true
        if (normalized == "authorization" ||
            normalized.endsWith("authorization") ||
            normalized == "bearer"
        ) {
            return true
        }
        if (normalized == "psk" ||
            normalized.endsWith("psk") ||
            normalized.contains("wifipsk") ||
            normalized.contains("wpapsk")
        ) {
            return true
        }
        if ((normalized.contains("wifi") ||
                normalized.contains("wlan") ||
                normalized.contains("wpa") ||
                normalized.contains("network")) &&
            (normalized.contains("pass") ||
                normalized.contains("key") ||
                normalized.contains("secret") ||
                normalized.contains("cred") ||
                normalized.contains("pwd") ||
                normalized.contains("psk"))
        ) {
            return true
        }
        if (normalized == "otp" || normalized.endsWith("otp")) return true
        if (normalized.contains("seedphrase") || normalized.contains("mnemonic")) return true
        return false
    }

    /** True when a string value looks like a credential or private key. */
    fun looksLikeSecretValue(value: String): Boolean =
        PEM_PRIVATE_KEY_REGEX.containsMatchIn(value) ||
            BEARER_TOKEN_REGEX.containsMatchIn(value) ||
            JWT_REGEX.containsMatchIn(value) ||
            TOKEN_PREFIX_REGEX.containsMatchIn(value)

    private fun normalizeKey(key: String): String =
        key.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun scrubPayload(payload: String, section: BackupSection, counter: ScrubCounter): String {
        val container = parseJsonContainer(payload)
        if (container != null) {
            val cleaned = scrubJsonElement(container, "", section, counter)
            return if (cleaned == container) payload else cleaned.toString()
        }
        return scrubText(payload, section, counter)
    }

    private fun parseJsonContainer(payload: String): JsonElement? {
        val trimmed = payload.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null
        val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return null
        return if (parsed is JsonObject || parsed is JsonArray) parsed else null
    }

    private fun scrubJsonElement(
        element: JsonElement,
        path: String,
        section: BackupSection,
        counter: ScrubCounter,
    ): JsonElement = when (element) {
        is JsonObject -> scrubJsonObject(element, path, section, counter)
        is JsonArray -> scrubJsonArray(element, path, section, counter)
        is JsonPrimitive -> {
            if (element.isString && looksLikeSecretValue(element.content)) {
                counter.value(section, path.ifEmpty { "value" })
                JsonPrimitive(REDACTED)
            } else {
                element
            }
        }
    }

    private fun scrubJsonObject(
        obj: JsonObject,
        path: String,
        section: BackupSection,
        counter: ScrubCounter,
    ): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(obj.size)
        for ((key, value) in obj) {
            val childPath = if (path.isEmpty()) key else "$path.$key"
            if (isForbiddenKey(key)) {
                counter.key(section, childPath)
                continue
            }
            when (value) {
                is JsonObject -> out[key] = scrubJsonObject(value, childPath, section, counter)
                is JsonArray -> out[key] = scrubJsonArray(value, childPath, section, counter)
                is JsonPrimitive -> {
                    if (value.isString && looksLikeSecretValue(value.content)) {
                        counter.value(section, childPath)
                    } else {
                        out[key] = value
                    }
                }
            }
        }
        return JsonObject(out)
    }

    private fun scrubJsonArray(
        array: JsonArray,
        path: String,
        section: BackupSection,
        counter: ScrubCounter,
    ): JsonArray {
        val out = ArrayList<JsonElement>(array.size)
        array.forEachIndexed { index, item ->
            val childPath = "$path[$index]"
            when (item) {
                is JsonObject -> out.add(scrubJsonObject(item, childPath, section, counter))
                is JsonArray -> out.add(scrubJsonArray(item, childPath, section, counter))
                is JsonPrimitive -> {
                    if (item.isString && looksLikeSecretValue(item.content)) {
                        counter.value(section, childPath)
                        out.add(JsonPrimitive(REDACTED))
                    } else {
                        out.add(item)
                    }
                }
            }
        }
        return JsonArray(out)
    }

    private fun scrubText(text: String, section: BackupSection, counter: ScrubCounter): String {
        var out = text
        out = PEM_PRIVATE_KEY_REGEX.replace(out) {
            counter.value(section, "text.pem")
            REDACTED
        }
        out = BEARER_TOKEN_REGEX.replace(out) {
            counter.value(section, "text.bearer")
            "Bearer $REDACTED"
        }
        out = JWT_REGEX.replace(out) {
            counter.value(section, "text.jwt")
            REDACTED
        }
        out = TOKEN_PREFIX_REGEX.replace(out) {
            counter.value(section, "text.token")
            REDACTED
        }
        out = TEXT_KEY_VALUE_LINE.replace(out) { match ->
            val key = match.groupValues[2]
            if (isForbiddenKey(key)) {
                counter.key(section, "text.$key")
                REDACTED
            } else {
                match.value
            }
        }
        out = TEXT_KEY_VALUE_INLINE.replace(out) { match ->
            val key = match.groupValues[3]
            val value = match.groupValues[6]
            if (isForbiddenKey(key) && value != REDACTED) {
                counter.key(section, "text.$key")
                match.groupValues[1] + REDACTED
            } else {
                match.value
            }
        }
        return out
    }

    private class ScrubCounter {
        private var keyCount = 0
        private var valueCount = 0
        private val affected = linkedSetOf<BackupSection>()
        private val paths = mutableListOf<String>()

        fun key(section: BackupSection, path: String) {
            keyCount++
            affected += section
            paths += "${section.name}.$path"
        }

        fun value(section: BackupSection, path: String) {
            valueCount++
            affected += section
            paths += "${section.name}.$path"
        }

        fun toAudit(): SecretExclusionAudit = SecretExclusionAudit(
            scrubbedKeyCount = keyCount,
            scrubbedValueCount = valueCount,
            affectedSections = affected.toSet(),
            scrubbedPaths = paths.toList(),
        )
    }
}

/**
 * Signed full-OS configuration backup, migration bundle and selective restore
 * engine for Blood Aura XR profiles.
 *
 * Guarantees:
 *  - Every bundle is passed through [SecretExclusionStripper] before sealing;
 *    forbidden credential keys are removed and reported in a
 *    [SecretExclusionAudit]. Imported bundles that contain secret material are
 *    rejected.
 *  - Every bundle carries a canonical SHA-256 checksum over its sorted section
 *    entries. Tampered or corrupted bundles are rejected on import, preview and
 *    restore.
 *  - Optional AES-256-GCM archive encryption derives a 256-bit key from a
 *    passphrase using PBKDF2WithHmacSHA256, a random 16-byte salt and a random
 *    12-byte IV, authenticating the archive header as AAD.
 *  - Older schema versions are migrated forward through a versioned migration
 *    chain; future schema versions are rejected.
 *  - [previewRestore] produces a dry-run added/changed/unchanged diff and
 *    [restoreSections] applies only the requested sections using merge or
 *    replace semantics.
 */
class AuraProfileBackupEngine(
    pbkdf2Iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
    initialSections: Map<BackupSection, String> = emptyMap(),
) {
    private val lock = Any()
    private val localSections = LinkedHashMap<BackupSection, String>()
    private val pbkdf2Iterations: Int = pbkdf2Iterations
    private val secureRandom = SecureRandom()

    @Volatile
    private var lastAudit: SecretExclusionAudit = SecretExclusionAudit()

    init {
        require(pbkdf2Iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            "PBKDF2 iterations must be in $MIN_PBKDF2_ITERATIONS..$MAX_PBKDF2_ITERATIONS"
        }
        localSections.putAll(initialSections)
    }

    /** Count from the most recent bundle creation or sanitization pass. */
    val lastSecretExclusionAudit: SecretExclusionAudit get() = lastAudit

    // ── Local profile state ──────────────────────────────────────────────

    /** Snapshot of the local profile sections known to this engine. */
    fun localSections(): Map<BackupSection, String> = synchronized(lock) { localSections.toMap() }

    fun setLocalSections(sections: Map<BackupSection, String>) {
        synchronized(lock) {
            localSections.clear()
            localSections.putAll(sections)
        }
    }

    fun putLocalSection(section: BackupSection, payload: String) {
        synchronized(lock) { localSections[section] = payload }
    }

    fun removeLocalSection(section: BackupSection) {
        synchronized(lock) { localSections.remove(section) }
    }

    fun clearLocalSections() {
        synchronized(lock) { localSections.clear() }
    }

    // ── Bundle creation + secret exclusion ───────────────────────────────

    /**
     * Creates a sealed backup bundle from [sections]. Forbidden secrets are
     * stripped before the checksum is computed; the audit count is available
     * via [lastSecretExclusionAudit] and [createBundleWithAudit].
     */
    fun createBundle(
        appVersion: String,
        sections: Map<BackupSection, String>,
        createdAtMs: Long = System.currentTimeMillis(),
        deviceModel: String = DEFAULT_DEVICE_MODEL,
    ): AuraBackupBundle {
        val result = createBundleWithAudit(appVersion, sections, createdAtMs, deviceModel)
        lastAudit = result.audit
        return result.bundle
    }

    /** Same as [createBundle] but returns the [SecretExclusionAudit] alongside. */
    fun createBundleWithAudit(
        appVersion: String,
        sections: Map<BackupSection, String>,
        createdAtMs: Long = System.currentTimeMillis(),
        deviceModel: String = DEFAULT_DEVICE_MODEL,
    ): BackupCreationResult {
        val scrubbed = SecretExclusionStripper.scrub(sections)
        val bundle = AuraBackupBundle(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            appVersion = appVersion,
            createdAtMs = createdAtMs,
            deviceModel = deviceModel,
            sections = scrubbed.sections,
            sha256Checksum = checksumOf(scrubbed.sections),
        )
        lastAudit = scrubbed.audit
        return BackupCreationResult(bundle, scrubbed.audit)
    }

    /** Alias for [createBundle]. */
    fun buildBundle(
        appVersion: String,
        sections: Map<BackupSection, String>,
        createdAtMs: Long = System.currentTimeMillis(),
        deviceModel: String = DEFAULT_DEVICE_MODEL,
    ): AuraBackupBundle = createBundle(appVersion, sections, createdAtMs, deviceModel)

    /** Scrubs [sections] through the mandatory secret-exclusion stripper. */
    fun scrubSections(sections: Map<BackupSection, String>): SecretScrubResult =
        SecretExclusionStripper.scrub(sections)

    /** Scrubs a bundle's sections and re-seals it with a fresh checksum. */
    fun sanitizeBundle(bundle: AuraBackupBundle): BackupCreationResult {
        val scrubbed = SecretExclusionStripper.scrub(bundle.sections)
        val sanitized = bundle.copy(
            sections = scrubbed.sections,
            sha256Checksum = checksumOf(scrubbed.sections),
        )
        lastAudit = scrubbed.audit
        return BackupCreationResult(sanitized, scrubbed.audit)
    }

    /** Computes the canonical checksum for [bundle]'s current sections. */
    fun computeChecksum(bundle: AuraBackupBundle): String = checksumOf(bundle.sections)

    // ── Serialization / import ───────────────────────────────────────────

    /** Serializes [bundle] as plain JSON (or pretty-printed JSON). */
    fun encodeBundle(bundle: AuraBackupBundle, prettyPrint: Boolean = false): String =
        (if (prettyPrint) prettyJson else json).encodeToString(AuraBackupBundle.serializer(), bundle)

    /**
     * Parses, migrates (when needed), verifies and secret-checks a bundle JSON.
     * Rejects corrupted JSON, unknown/future schema versions, tampered
     * checksums and any bundle that still contains forbidden secret material.
     */
    fun parseBundle(jsonText: String, allowMigration: Boolean = true): AuraBackupBundle {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) throw BackupFormatException("Backup bundle text is empty")
        val root = parseJsonObject(trimmed) ?: throw BackupFormatException("Malformed backup bundle JSON")
        val decoded = try {
            json.decodeFromJsonElement(AuraBackupBundle.serializer(), root)
        } catch (e: Exception) {
            throw BackupFormatException("Malformed backup bundle", e)
        }
        if (decoded.schemaVersion < MIN_SUPPORTED_SCHEMA_VERSION ||
            decoded.schemaVersion > CURRENT_SCHEMA_VERSION
        ) {
            throw UnsupportedSchemaVersionException(
                "Unsupported backup schema version ${decoded.schemaVersion}; " +
                    "supported range is $MIN_SUPPORTED_SCHEMA_VERSION..$CURRENT_SCHEMA_VERSION",
            )
        }
        val resolved = if (decoded.schemaVersion < CURRENT_SCHEMA_VERSION) {
            if (!allowMigration) {
                throw UnsupportedSchemaVersionException(
                    "Backup schema version ${decoded.schemaVersion} requires migration to v$CURRENT_SCHEMA_VERSION",
                )
            }
            migrateBundle(decoded, CURRENT_SCHEMA_VERSION)
        } else {
            decoded
        }
        verifyChecksum(resolved)
        requireNoSecrets(resolved)
        return resolved
    }

    /** Alias for [parseBundle]. */
    fun decodeBundle(jsonText: String, allowMigration: Boolean = true): AuraBackupBundle =
        parseBundle(jsonText, allowMigration)

    // ── Passphrase encryption ────────────────────────────────────────────

    /**
     * Serializes [bundle] and encrypts it with AES-256-GCM under a key derived
     * from [passphrase] via PBKDF2WithHmacSHA256. Returns an encrypted archive
     * JSON envelope carrying the iteration count, 16-byte salt and 12-byte IV.
     */
    fun encryptBundle(
        bundle: AuraBackupBundle,
        passphrase: String,
        prettyPrint: Boolean = false,
    ): String {
        require(passphrase.isNotEmpty()) { "Passphrase must not be empty" }
        val plaintext = encodeBundle(bundle, prettyPrint = false).toByteArray(Charsets.UTF_8)
        val salt = ByteArray(SALT_BYTES).also { bytes ->
            synchronized(secureRandom) { secureRandom.nextBytes(bytes) }
        }
        val iv = ByteArray(IV_BYTES).also { bytes ->
            synchronized(secureRandom) { secureRandom.nextBytes(bytes) }
        }
        val saltBase64 = Base64.getEncoder().encodeToString(salt)
        val ivBase64 = Base64.getEncoder().encodeToString(iv)
        val key = deriveKey(passphrase, salt, pbkdf2Iterations)
        try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(key, AES_ALGORITHM),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            cipher.updateAAD(archiveAad(pbkdf2Iterations, saltBase64, ivBase64))
            val combined = cipher.doFinal(plaintext)
            val archive = EncryptedBackupArchive(
                formatVersion = ARCHIVE_FORMAT_VERSION,
                kdf = KDF_NAME,
                iterations = pbkdf2Iterations,
                saltBase64 = saltBase64,
                ivBase64 = ivBase64,
                ciphertextBase64 = Base64.getEncoder().encodeToString(combined),
            )
            return (if (prettyPrint) prettyJson else json)
                .encodeToString(EncryptedBackupArchive.serializer(), archive)
        } catch (e: GeneralSecurityException) {
            throw BackupCryptoException("Failed to encrypt backup archive", e)
        } finally {
            key.fill(0)
        }
    }

    /** Alias for [encryptBundle]. */
    fun encryptArchive(
        bundle: AuraBackupBundle,
        passphrase: String,
        prettyPrint: Boolean = false,
    ): String = encryptBundle(bundle, passphrase, prettyPrint)

    /**
     * Decrypts an archive produced by [encryptBundle] and returns its plain
     * bundle JSON. Throws [BackupCryptoException] on wrong passphrase or any
     * header/ciphertext tampering, and [BackupFormatException] on malformed
     * envelope JSON.
     */
    fun decryptArchive(archiveJson: String, passphrase: String): String {
        if (passphrase.isEmpty()) {
            throw BackupCryptoException("Passphrase is required for encrypted backup archives")
        }
        val trimmed = archiveJson.trim()
        val root = parseJsonObject(trimmed)
            ?: throw BackupFormatException("Malformed encrypted backup archive JSON")
        val archive = try {
            json.decodeFromJsonElement(EncryptedBackupArchive.serializer(), root)
        } catch (e: Exception) {
            throw BackupFormatException("Malformed encrypted backup archive", e)
        }
        if (archive.formatVersion != ARCHIVE_FORMAT_VERSION) {
            throw UnsupportedSchemaVersionException(
                "Unsupported encrypted backup archive format version ${archive.formatVersion}",
            )
        }
        if (archive.kdf != KDF_NAME) {
            throw BackupCryptoException("Unsupported archive KDF: ${archive.kdf}")
        }
        if (archive.iterations !in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            throw BackupCryptoException("Invalid archive PBKDF2 iteration count: ${archive.iterations}")
        }
        val salt = decodeBase64(archive.saltBase64, "salt")
        val iv = decodeBase64(archive.ivBase64, "iv")
        val ciphertext = decodeBase64(archive.ciphertextBase64, "ciphertext")
        if (salt.size != SALT_BYTES) {
            throw BackupCryptoException("Invalid archive salt size: ${salt.size}")
        }
        if (iv.size != IV_BYTES) {
            throw BackupCryptoException("Invalid archive IV size: ${iv.size}")
        }
        if (ciphertext.size < GCM_TAG_BYTES) {
            throw BackupCryptoException("Encrypted archive ciphertext is truncated")
        }
        val key = deriveKey(passphrase, salt, archive.iterations)
        try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, AES_ALGORITHM),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            cipher.updateAAD(
                archiveAad(archive.iterations, archive.saltBase64, archive.ivBase64),
            )
            val plaintext = cipher.doFinal(ciphertext)
            return String(plaintext, Charsets.UTF_8)
        } catch (e: AEADBadTagException) {
            throw BackupCryptoException(
                "Archive authentication failed: wrong passphrase or tampered archive",
                e,
            )
        } catch (e: GeneralSecurityException) {
            throw BackupCryptoException("Failed to decrypt backup archive", e)
        } finally {
            key.fill(0)
        }
    }

    /**
     * Exports [bundle] as plain JSON when [passphrase] is null, or as an
     * AES-256-GCM encrypted archive when a passphrase is supplied.
     */
    fun exportBundle(
        bundle: AuraBackupBundle,
        passphrase: String? = null,
        prettyPrint: Boolean = false,
    ): String = if (passphrase == null) {
        encodeBundle(bundle, prettyPrint)
    } else {
        encryptBundle(bundle, passphrase, prettyPrint)
    }

    /**
     * Imports a plain or encrypted bundle payload. Encrypted archives are
     * auto-detected and require [passphrase]. Decrypted/plain bundles are
     * migrated, checksum-verified and secret-checked before returning.
     */
    fun importBundle(payload: String, passphrase: String? = null): AuraBackupBundle {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) throw BackupFormatException("Backup payload is empty")
        val root = parseJsonObject(trimmed)
            ?: throw BackupFormatException("Malformed backup payload JSON")
        val encrypted = root.containsKey("ciphertextBase64") &&
            root.containsKey("saltBase64") &&
            root.containsKey("ivBase64")
        val bundleJson = if (encrypted) {
            val pass = passphrase
                ?: throw BackupCryptoException("Encrypted backup archive requires a passphrase")
            decryptArchive(trimmed, pass)
        } else {
            trimmed
        }
        return parseBundle(bundleJson)
    }

    // ── Schema migration ─────────────────────────────────────────────────

    /**
     * Migrates [bundle] forward to [targetVersion] (default: current schema).
     *
     * Schema v0 (pre-release) had no canonical checksum; v0 -> v1 compacts
     * JSON section payloads, scrubs forbidden secrets and seals the bundle
     * with the canonical checksum. Downgrades and future versions are rejected.
     */
    fun migrateBundle(
        bundle: AuraBackupBundle,
        targetVersion: Int = CURRENT_SCHEMA_VERSION,
    ): AuraBackupBundle {
        if (bundle.schemaVersion < MIN_SUPPORTED_SCHEMA_VERSION ||
            bundle.schemaVersion > CURRENT_SCHEMA_VERSION
        ) {
            throw UnsupportedSchemaVersionException(
                "Unsupported backup schema version ${bundle.schemaVersion}",
            )
        }
        if (targetVersion < MIN_SUPPORTED_SCHEMA_VERSION || targetVersion > CURRENT_SCHEMA_VERSION) {
            throw UnsupportedSchemaVersionException(
                "Unsupported target backup schema version $targetVersion",
            )
        }
        if (bundle.schemaVersion > targetVersion) {
            throw BackupFormatException(
                "Cannot downgrade backup schema from v${bundle.schemaVersion} to v$targetVersion",
            )
        }
        var current = bundle
        var version = bundle.schemaVersion
        while (version < targetVersion) {
            val step = MIGRATIONS[version]
                ?: throw UnsupportedSchemaVersionException(
                    "No migration path from backup schema v$version to v${version + 1}",
                )
            current = step(current)
            version++
        }
        return current
    }

    // ── Preview + selective restore ──────────────────────────────────────

    /** Dry-run diff of [bundle] against this engine's local profile. */
    fun previewRestore(bundle: AuraBackupBundle): RestorePreview = synchronized(lock) {
        val resolved = validateForRestore(bundle)
        previewOf(resolved.sections, localSections)
    }

    /** Dry-run diff of [bundle] against an explicit local section map. */
    fun previewRestore(
        bundle: AuraBackupBundle,
        currentSections: Map<BackupSection, String>,
    ): RestorePreview = synchronized(lock) {
        val resolved = validateForRestore(bundle)
        previewOf(resolved.sections, currentSections)
    }

    /**
     * Applies only [selectedSections] from [bundle] to the local profile.
     *
     * Sections selected but absent from the bundle are reported in
     * [RestoreResult.skippedSections]. The bundle must pass migration,
     * checksum verification and secret checks first; a rejected bundle leaves
     * local state untouched.
     */
    fun restoreSections(
        bundle: AuraBackupBundle,
        selectedSections: Set<BackupSection>,
        mode: RestoreMode = RestoreMode.REPLACE,
    ): RestoreResult = synchronized(lock) {
        val resolved = validateForRestore(bundle)
        val preview = previewOf(resolved.sections, localSections)
        val restored = linkedSetOf<BackupSection>()
        val skipped = linkedSetOf<BackupSection>()
        val updated = linkedSetOf<BackupSection>()
        if (selectedSections.isEmpty()) {
            return RestoreResult(
                restoredSections = emptySet(),
                skippedSections = emptySet(),
                updatedSections = emptySet(),
                mode = mode,
                preview = preview,
                sections = localSections.toMap(),
            )
        }
        for (section in BackupSection.entries) {
            if (section !in selectedSections) continue
            val incoming = resolved.sections[section]
            if (incoming == null) {
                skipped += section
                continue
            }
            val existing = localSections[section]
            val merged = mergePayload(existing, incoming, mode)
            localSections[section] = merged
            restored += section
            if (existing == null || !payloadsEquivalent(existing, merged)) {
                updated += section
            }
        }
        RestoreResult(
            restoredSections = restored.toSet(),
            skippedSections = skipped.toSet(),
            updatedSections = updated.toSet(),
            mode = mode,
            preview = preview,
            sections = localSections.toMap(),
        )
    }

    /** Applies every section present in [bundle]. */
    fun restoreAll(
        bundle: AuraBackupBundle,
        mode: RestoreMode = RestoreMode.REPLACE,
    ): RestoreResult = restoreSections(bundle, bundle.sections.keys, mode)

    // ── Internal helpers ─────────────────────────────────────────────────

    private fun validateForRestore(bundle: AuraBackupBundle): AuraBackupBundle {
        if (bundle.schemaVersion < MIN_SUPPORTED_SCHEMA_VERSION ||
            bundle.schemaVersion > CURRENT_SCHEMA_VERSION
        ) {
            throw UnsupportedSchemaVersionException(
                "Unsupported backup schema version ${bundle.schemaVersion}",
            )
        }
        val resolved = if (bundle.schemaVersion < CURRENT_SCHEMA_VERSION) {
            migrateBundle(bundle, CURRENT_SCHEMA_VERSION)
        } else {
            bundle
        }
        verifyChecksum(resolved)
        requireNoSecrets(resolved)
        return resolved
    }

    private fun verifyChecksum(bundle: AuraBackupBundle) {
        val expected = bundle.sha256Checksum.trim().lowercase(Locale.ROOT)
        val actual = checksumOf(bundle.sections)
        val validFormat = expected.length == CHECKSUM_HEX_LENGTH &&
            expected.all { it in '0'..'9' || it in 'a'..'f' }
        if (!validFormat ||
            !MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))
        ) {
            throw BackupIntegrityException(
                "Backup bundle checksum verification failed: bundle is corrupted or tampered",
            )
        }
    }

    private fun requireNoSecrets(bundle: AuraBackupBundle) {
        val audit = SecretExclusionStripper.audit(bundle.sections)
        if (!audit.isClean) {
            throw BackupIntegrityException(
                "Backup bundle failed secret-exclusion verification: " +
                    "${audit.totalScrubbed} forbidden secret entr" +
                    (if (audit.totalScrubbed == 1) "y" else "ies") + " detected",
            )
        }
    }

    private fun previewOf(
        incoming: Map<BackupSection, String>,
        current: Map<BackupSection, String>,
    ): RestorePreview {
        val added = linkedSetOf<BackupSection>()
        val changed = linkedSetOf<BackupSection>()
        val unchanged = linkedSetOf<BackupSection>()
        for (section in BackupSection.entries) {
            val incomingPayload = incoming[section] ?: continue
            val localPayload = current[section]
            when {
                localPayload == null -> added += section
                payloadsEquivalent(localPayload, incomingPayload) -> unchanged += section
                else -> changed += section
            }
        }
        val localOnly = linkedSetOf<BackupSection>()
        for (section in BackupSection.entries) {
            if (section in current && section !in incoming) localOnly += section
        }
        return RestorePreview(
            addedSections = added.toSet(),
            changedSections = changed.toSet(),
            unchangedSections = unchanged.toSet(),
            localOnlySections = localOnly.toSet(),
        )
    }

    private fun mergePayload(existing: String?, incoming: String, mode: RestoreMode): String {
        if (existing == null || mode == RestoreMode.REPLACE) return incoming
        val existingObj = parseJsonObject(existing) ?: return incoming
        val incomingObj = parseJsonObject(incoming) ?: return incoming
        return mergeJsonObjects(existingObj, incomingObj).toString()
    }

    private fun mergeJsonObjects(base: JsonObject, overlay: JsonObject): JsonObject {
        val merged = LinkedHashMap<String, JsonElement>(base)
        for ((key, value) in overlay) {
            val existing = merged[key]
            merged[key] = if (existing is JsonObject && value is JsonObject) {
                mergeJsonObjects(existing, value)
            } else {
                value
            }
        }
        return JsonObject(merged)
    }

    private fun payloadsEquivalent(first: String, second: String): Boolean {
        if (first == second) return true
        if (first.trim() == second.trim()) return true
        val firstElement = parseAnyJsonOrNull(first)
        val secondElement = parseAnyJsonOrNull(second)
        if (firstElement != null && secondElement != null) return firstElement == secondElement
        return false
    }

    private fun parseJsonObject(text: String): JsonObject? =
        parseAnyJsonOrNull(text) as? JsonObject

    private fun parseAnyJsonOrNull(text: String): JsonElement? =
        runCatching { json.parseToJsonElement(text.trim()) }.getOrNull()

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, AES_KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_NAME)
            factory.generateSecret(spec).encoded
        } catch (e: GeneralSecurityException) {
            throw BackupCryptoException("Failed to derive archive key", e)
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun archiveAad(iterations: Int, saltBase64: String, ivBase64: String): ByteArray =
        "AuraBackupArchive|$ARCHIVE_FORMAT_VERSION|$KDF_NAME|$iterations|$saltBase64|$ivBase64"
            .toByteArray(Charsets.UTF_8)

    private fun decodeBase64(raw: String, field: String): ByteArray =
        try {
            Base64.getDecoder().decode(raw)
        } catch (e: IllegalArgumentException) {
            throw BackupFormatException("Malformed base64 in archive $field", e)
        }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val MIN_SUPPORTED_SCHEMA_VERSION: Int = 0
        const val DEFAULT_DEVICE_MODEL: String = "XREAL Aura"

        const val CHECKSUM_ALGORITHM: String = "SHA-256"
        const val CHECKSUM_HEX_LENGTH: Int = 64

        const val KDF_NAME: String = "PBKDF2WithHmacSHA256"
        const val AES_ALGORITHM: String = "AES"
        const val CIPHER_TRANSFORMATION: String = "AES/GCM/NoPadding"
        const val AES_KEY_BITS: Int = 256
        const val SALT_BYTES: Int = 16
        const val IV_BYTES: Int = 12
        const val GCM_TAG_BITS: Int = 128
        const val GCM_TAG_BYTES: Int = 16
        const val DEFAULT_PBKDF2_ITERATIONS: Int = 120_000
        const val MIN_PBKDF2_ITERATIONS: Int = 1_000
        const val MAX_PBKDF2_ITERATIONS: Int = 5_000_000

        const val ARCHIVE_FORMAT_VERSION: Int = 1

        private const val HEX = "0123456789abcdef"

        private val json: Json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            explicitNulls = false
            isLenient = false
        }

        private val prettyJson: Json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            explicitNulls = false
            isLenient = false
            prettyPrint = true
        }

        private val MIGRATIONS: Map<Int, (AuraBackupBundle) -> AuraBackupBundle> = mapOf(
            0 to ::migrateV0ToV1,
        )

        private fun migrateV0ToV1(bundle: AuraBackupBundle): AuraBackupBundle {
            val scrubbed = SecretExclusionStripper.scrub(bundle.sections)
            val normalized = LinkedHashMap<BackupSection, String>(scrubbed.sections.size)
            for ((section, payload) in scrubbed.sections) {
                normalized[section] = canonicalizePayload(payload)
            }
            return bundle.copy(
                schemaVersion = 1,
                sections = normalized,
                sha256Checksum = computeChecksum(normalized),
            )
        }

        private fun canonicalizePayload(payload: String): String {
            val trimmed = payload.trim()
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return payload
            val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return payload
            return if (parsed is JsonObject || parsed is JsonArray) parsed.toString() else payload
        }

        /**
         * Canonical SHA-256 checksum over sorted section entries.
         *
         * Entries are ordered by [BackupSection.name]. For each entry the
         * digest absorbs the UTF-8 section name, a NUL separator, the UTF-8
         * payload and a trailing NUL separator. The result is 64 lowercase
         * hex characters.
         */
        fun computeChecksum(sections: Map<BackupSection, String>): String = checksumOf(sections)

        /** Companion alias used internally by instance methods. */
        internal fun checksumOf(sections: Map<BackupSection, String>): String {
            val digest = MessageDigest.getInstance(CHECKSUM_ALGORITHM)
            val sorted = sections.entries.sortedBy { it.key.name }
            for ((section, payload) in sorted) {
                digest.update(section.name.toByteArray(Charsets.UTF_8))
                digest.update(0)
                digest.update(payload.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            return toHex(digest.digest())
        }

        /** Lowercase hex SHA-256 of arbitrary bytes. */
        fun sha256Hex(bytes: ByteArray): String =
            toHex(MessageDigest.getInstance(CHECKSUM_ALGORITHM).digest(bytes))

        private fun toHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            var index = 0
            for (byte in bytes) {
                val value = byte.toInt() and 0xFF
                out[index++] = HEX[value ushr 4]
                out[index++] = HEX[value and 0x0F]
            }
            return String(out)
        }
    }
}
