package com.bloodaura.neutts.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** The kind of on-device AI model pack managed by [OfflineModelManagerEngine]. */
@Serializable
enum class OfflineModelKind {
    /** NeuTTS Mini 1 GGUF text-to-speech model pack. */
    NEUTTS_TTS_GGUF,

    /** Local Whisper Tiny/Base speech-to-text model. */
    WHISPER_STT,

    /** Always-on local wake-word detector (e.g. "Hey Aura"). */
    WAKE_WORD,

    /** Per-language NeuTTS Mini 1 voice clone `.mtv` pack. */
    VOICE_CLONE,
}

/** Supported NeuTTS Mini 1 GGUF quantisation tiers. */
enum class TtsQuantization(val label: String) {
    Q4_K_M("q4_k_m"),
    Q8_0("q8_0"),
}

/** Supported local Whisper model sizes. */
enum class WhisperVariant(val label: String) {
    TINY("tiny"),
    BASE("base"),
}

/** Why a pack (or backup) is a candidate for reclamation. */
@Serializable
enum class ReclamationReason {
    STALE_LAST_KNOWN_GOOD,
    UNUSED_LANGUAGE_PACK,
    DUPLICATE_QUANTIZATION,
    DUPLICATE_VARIANT,
    OPTIONAL_PACK,
}

/**
 * Declarative description of a downloadable / installable model pack.
 *
 * The SHA-256 digest is pinned before activation. The file is staged, verified
 * and only then atomically moved into the active slot.
 */
@Serializable
data class ModelPackSpec(
    val id: String,
    val displayName: String,
    val kind: OfflineModelKind,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val language: String? = null,
    val quantization: String? = null,
    val variant: String? = null,
    val version: String = "1",
    val required: Boolean = false,
) {
    val normalizedSha256: String get() = sha256.trim().lowercase()
    val normalizedQuantization: String?
        get() = quantization?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val normalizedVariant: String?
        get() = variant?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
}

/** A verified pack currently active on disk. */
@Serializable
data class InstalledModelPack(
    val packId: String,
    val displayName: String,
    val kind: OfflineModelKind,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val language: String? = null,
    val quantization: String? = null,
    val variant: String? = null,
    val version: String = "1",
    val required: Boolean = false,
    val installedAtEpochMs: Long = 0L,
)

/** Suggested action that can free disk space inside the model quota. */
@Serializable
data class ReclamationSuggestion(
    val packId: String,
    val displayName: String,
    val kind: OfflineModelKind,
    val reclaimableBytes: Long,
    val reason: ReclamationReason,
    val removesActivePack: Boolean = true,
    val detail: String = "",
)

/**
 * Serializable snapshot of everything managed under the model root directory.
 *
 * Exposed via [OfflineModelManagerEngine.inventory] and persisted as
 * `offline-model-inventory.json` alongside the packs.
 */
@Serializable
data class OfflineModelInventory(
    val schemaVersion: Int = OfflineModelManagerEngine.INVENTORY_SCHEMA_VERSION,
    val quotaBytes: Long = OfflineModelCatalog.DEFAULT_QUOTA_BYTES,
    val usedBytes: Long = 0L,
    val activePacks: List<InstalledModelPack> = emptyList(),
    val lastKnownGoodPacks: List<InstalledModelPack> = emptyList(),
    val updatedAtEpochMs: Long = 0L,
) {
    val activeBytes: Long get() = activePacks.sumOf { it.sizeBytes }
    val lastKnownGoodBytes: Long get() = lastKnownGoodPacks.sumOf { it.sizeBytes }
    val freeBytes: Long get() = (quotaBytes - usedBytes).coerceAtLeast(0L)
    val overQuota: Boolean get() = usedBytes > quotaBytes

    fun activePack(packId: String): InstalledModelPack? =
        activePacks.firstOrNull { it.packId == packId }

    fun lastKnownGood(packId: String): InstalledModelPack? =
        lastKnownGoodPacks.firstOrNull { it.packId == packId }

    fun activeOfKind(kind: OfflineModelKind): List<InstalledModelPack> =
        activePacks.filter { it.kind == kind }

    fun activeForLanguage(language: String): InstalledModelPack? {
        val base = OfflineModelCatalog.normalizeLanguage(language) ?: return null
        return activePacks.firstOrNull {
            it.kind == OfflineModelKind.VOICE_CLONE &&
                OfflineModelCatalog.normalizeLanguage(it.language) == base
        }
    }
}

/** Result of staging + verifying + atomically activating a model pack. */
sealed interface ModelActivationResult {
    data class Activated(
        val pack: InstalledModelPack,
        val replacedPackId: String? = null,
        val usedBytes: Long,
        val quotaBytes: Long,
    ) : ModelActivationResult

    data class VerificationFailed(
        val packId: String,
        val expectedSha256: String,
        val actualSha256: String?,
        val reason: String,
        val rolledBackToLastKnownGood: Boolean = false,
        val restoredPack: InstalledModelPack? = null,
    ) : ModelActivationResult

    data class QuotaExceeded(
        val packId: String,
        val requiredBytes: Long,
        val availableBytes: Long,
        val overflowBytes: Long,
        val suggestions: List<ReclamationSuggestion> = emptyList(),
    ) : ModelActivationResult

    data class InvalidSpec(val packId: String, val message: String) : ModelActivationResult
    data class SourceMissing(val packId: String, val path: String) : ModelActivationResult
    data class Failed(val packId: String, val message: String) : ModelActivationResult
}

/** Result of an explicit rollback to the last-known-good copy of a pack. */
sealed interface RollbackResult {
    data class RolledBack(
        val pack: InstalledModelPack,
        val replacedActivePackId: String? = null,
    ) : RollbackResult

    data class NoLastKnownGood(val packId: String) : RollbackResult
    data class VerificationFailed(val packId: String, val reason: String) : RollbackResult
    data class Failed(val packId: String, val reason: String) : RollbackResult
}

/** Result of re-hashing an active pack and repairing it when possible. */
data class PackVerificationResult(
    val packId: String,
    val valid: Boolean,
    val rolledBack: Boolean,
    val restoredPack: InstalledModelPack? = null,
    val actualSha256: String? = null,
    val message: String,
) {
    val usable: Boolean get() = valid || rolledBack
}

/**
 * Default catalogue of on-device AI model packs for the XREAL Aura Compute Puck.
 *
 * The SHA-256 values are deterministic release placeholders; production builds
 * should override them from the signed release manifest before activation.
 */
object OfflineModelCatalog {
    /** Default storage budget: 2 GiB. */
    const val DEFAULT_QUOTA_BYTES: Long = 2L * 1024L * 1024L * 1024L

    val supportedLanguages: List<String> = listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")

    private val languageDisplayNames: Map<String, String> = linkedMapOf(
        "en" to "English",
        "de" to "German",
        "es" to "Spanish",
        "fr" to "French",
        "it" to "Italian",
        "ja" to "Japanese",
        "ko" to "Korean",
        "pt" to "Portuguese",
        "zh" to "Chinese",
    )

    fun languageDisplayName(language: String): String? {
        val base = normalizeLanguage(language) ?: return null
        return languageDisplayNames[base]
    }

    /** Normalises BCP-47 tags such as `en-GB`, `pt_BR`, `zh-Hans` to one of the 9 base languages. */
    fun normalizeLanguage(raw: String?): String? {
        val value = raw?.trim()?.lowercase().orEmpty()
        if (value.isEmpty()) return null
        val base = value.substringBefore('-').substringBefore('_')
        return base.takeIf { it in supportedLanguages }
    }

    private fun placeholderDigest(seed: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("blood-aura-offline-model:$seed".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    val ttsQ4Pack: ModelPackSpec = ModelPackSpec(
        id = "neutts-mini-q4_k_m",
        displayName = "NeuTTS Mini 1 (Q4_K_M)",
        kind = OfflineModelKind.NEUTTS_TTS_GGUF,
        fileName = "neutts-mini-1-q4_k_m.gguf",
        sizeBytes = 84_934_656L,
        sha256 = placeholderDigest("neutts-mini-q4_k_m:1.0.0"),
        quantization = TtsQuantization.Q4_K_M.name,
        version = "1.0.0",
        required = false,
    )

    val ttsQ8Pack: ModelPackSpec = ModelPackSpec(
        id = "neutts-mini-q8_0",
        displayName = "NeuTTS Mini 1 (Q8_0)",
        kind = OfflineModelKind.NEUTTS_TTS_GGUF,
        fileName = "neutts-mini-1-q8_0.gguf",
        sizeBytes = 128_000_000L,
        sha256 = placeholderDigest("neutts-mini-q8_0:1.0.0"),
        quantization = TtsQuantization.Q8_0.name,
        version = "1.0.0",
        required = true,
    )

    val whisperTinyPack: ModelPackSpec = ModelPackSpec(
        id = "whisper-tiny",
        displayName = "Whisper Tiny (local STT)",
        kind = OfflineModelKind.WHISPER_STT,
        fileName = "ggml-whisper-tiny.bin",
        sizeBytes = 77_700_000L,
        sha256 = placeholderDigest("whisper-tiny:1.0.0"),
        variant = WhisperVariant.TINY.name,
        version = "1.0.0",
        required = true,
    )

    val whisperBasePack: ModelPackSpec = ModelPackSpec(
        id = "whisper-base",
        displayName = "Whisper Base (local STT)",
        kind = OfflineModelKind.WHISPER_STT,
        fileName = "ggml-whisper-base.bin",
        sizeBytes = 148_000_000L,
        sha256 = placeholderDigest("whisper-base:1.0.0"),
        variant = WhisperVariant.BASE.name,
        version = "1.0.0",
        required = false,
    )

    val wakeWordPack: ModelPackSpec = ModelPackSpec(
        id = "wake-word-hey-aura",
        displayName = "Hey Aura Wake-Word Detector",
        kind = OfflineModelKind.WAKE_WORD,
        fileName = "hey-aura-wakeword.onnx",
        sizeBytes = 1_250_000L,
        sha256 = placeholderDigest("wake-word-hey-aura:1.0.0"),
        version = "1.0.0",
        required = true,
    )

    val voiceClonePacks: List<ModelPackSpec> = supportedLanguages.map { language ->
        val display = languageDisplayNames[language] ?: language
        ModelPackSpec(
            id = "voice-clone-$language",
            displayName = "Voice Clone Pack ($display)",
            kind = OfflineModelKind.VOICE_CLONE,
            fileName = "voice-clone-$language.mtv",
            sizeBytes = 2_400_000L,
            sha256 = placeholderDigest("voice-clone-$language:1.0.0"),
            language = language,
            version = "1.0.0",
            required = false,
        )
    }

    val defaultPacks: List<ModelPackSpec> = listOf(
        ttsQ4Pack,
        ttsQ8Pack,
        whisperTinyPack,
        whisperBasePack,
        wakeWordPack,
    ) + voiceClonePacks

    private val byId: Map<String, ModelPackSpec> = defaultPacks.associateBy { it.id }
    private val voiceByLanguage: Map<String, ModelPackSpec> =
        voiceClonePacks.associateBy { it.language.orEmpty() }

    fun specFor(id: String): ModelPackSpec? = byId[id]

    fun ttsPack(quantization: TtsQuantization): ModelPackSpec =
        if (quantization == TtsQuantization.Q4_K_M) ttsQ4Pack else ttsQ8Pack

    fun sttPack(variant: WhisperVariant): ModelPackSpec =
        if (variant == WhisperVariant.TINY) whisperTinyPack else whisperBasePack

    fun wakeWord(): ModelPackSpec = wakeWordPack

    fun voiceClonePack(language: String): ModelPackSpec? =
        normalizeLanguage(language)?.let { voiceByLanguage[it] }

    fun packsForLanguage(language: String): List<ModelPackSpec> {
        val base = normalizeLanguage(language) ?: return emptyList()
        return defaultPacks.filter { it.language == base }
    }
}

/**
 * Manages on-device AI model packs for the XREAL Aura Compute Puck.
 *
 * Features:
 *  - Model catalogue for NeuTTS Mini 1 GGUF (`Q4_K_M`, `Q8_0`), Whisper-Tiny/Base
 *    local STT, the "Hey Aura" wake-word detector and 9-language `.mtv` voice
 *    clone packs.
 *  - Hard storage quota (2 GiB by default) enforced before any bytes are committed.
 *  - SHA-256 verification of a staged copy before atomic activation.
 *  - Last-known-good backup of the previous active version, with automatic or
 *    explicit rollback if verification fails.
 *  - Deterministic free-space reclamation suggestions.
 *  - Serializable [OfflineModelInventory] snapshots persisted to disk.
 *
 * On-disk layout under [rootDir]:
 * ```
 * offline-model-inventory.json
 * packs/<packId>/active/<fileName>
 * packs/<packId>/lkg/<fileName>        (last-known-good rollback copy)
 * .staging/<packId>/<fileName>.part
 * ```
 */
class OfflineModelManagerEngine(
    val rootDir: File,
    quotaBytes: Long = OfflineModelCatalog.DEFAULT_QUOTA_BYTES,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val catalog: List<ModelPackSpec> = OfflineModelCatalog.defaultPacks,
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val packsDir: File = File(rootDir, "packs")
    private val stagingDir: File = File(rootDir, ".staging")
    private val inventoryFile: File = File(rootDir, INVENTORY_FILE_NAME)

    private val activePacks = linkedMapOf<String, InstalledModelPack>()
    private val lkgPacks = linkedMapOf<String, InstalledModelPack>()
    private val catalogById: Map<String, ModelPackSpec> = catalog.associateBy { it.id }

    private var lastUpdatedAt: Long = 0L

    var quotaBytes: Long = quotaBytes
        private set

    init {
        require(quotaBytes > 0L) { "quotaBytes must be positive" }
        rootDir.mkdirs()
        packsDir.mkdirs()
        stagingDir.mkdirs()
        lastUpdatedAt = clock()
        loadInventoryLocked()
    }

    // ------------------------------ public queries ------------------------------

    /** Serializable snapshot of the active and last-known-good packs plus quota usage. */
    val inventory: OfflineModelInventory
        get() = synchronized(lock) { buildInventoryLocked() }

    fun activePack(packId: String): InstalledModelPack? =
        synchronized(lock) { activePacks[packId] }

    fun lastKnownGoodPack(packId: String): InstalledModelPack? =
        synchronized(lock) { lkgPacks[packId] }

    /** Active file for [packId], or `null` if the pack is not active. */
    fun activeFile(packId: String): File? =
        synchronized(lock) { activePacks[packId]?.let { activeFileFor(it) } }

    /** Last-known-good backup file for [packId], or `null` if none exists. */
    fun lastKnownGoodFile(packId: String): File? =
        synchronized(lock) { lkgPacks[packId]?.let { lkgFileFor(it) } }

    fun catalogSpec(packId: String): ModelPackSpec? = catalogById[packId]

    // ------------------------------ activation ------------------------------

    /**
     * Verifies [source] against [spec], enforces the storage quota, stages the
     * bytes, re-verifies the staged copy and atomically promotes it to active.
     *
     * If the previous active copy was corrupt and the new payload fails
     * verification, the engine automatically rolls back to the last-known-good
     * copy (when one is available).
     */
    fun activate(spec: ModelPackSpec, source: File): ModelActivationResult =
        synchronized(lock) { activateLocked(spec, source) }

    /** Alias for [activate] for callers that think in terms of installation. */
    fun install(spec: ModelPackSpec, source: File): ModelActivationResult = activate(spec, source)

    private fun activateLocked(spec: ModelPackSpec, source: File): ModelActivationResult {
        val validationError = validateSpec(spec)
        if (validationError != null) {
            return ModelActivationResult.InvalidSpec(spec.id, validationError)
        }
        val expectedSha = spec.normalizedSha256
        if (!source.isFile) {
            return ModelActivationResult.SourceMissing(spec.id, source.absolutePath)
        }

        val existingActive = activePacks[spec.id]
        val existingLkg = lkgPacks[spec.id]

        // Size pre-check before staging any bytes.
        if (spec.sizeBytes > 0L && source.length() != spec.sizeBytes) {
            val failure = handleVerificationFailureLocked(
                packId = spec.id,
                spec = spec,
                expectedSha = expectedSha,
                actualSha = digestOrNull(source),
                reason = "Size mismatch: expected ${spec.sizeBytes} bytes, got ${source.length()} bytes",
                existingActive = existingActive,
                existingLkg = existingLkg,
            )
            return failure
        }

        val newBytes = source.length().coerceAtLeast(0L)
        val existingActiveBytes = existingActive?.let { safeLength(activeFileFor(it)) } ?: 0L
        val existingLkgBytes = existingLkg?.let { safeLength(lkgFileFor(it)) } ?: 0L
        val currentUsed = usedBytesLocked()
        val othersBytes = (currentUsed - existingActiveBytes - existingLkgBytes).coerceAtLeast(0L)
        // When replacing active, the old active becomes the new LKG and the old LKG is discarded.
        val projectedUsed = othersBytes + newBytes + existingActiveBytes
        if (projectedUsed > quotaBytes) {
            val overflow = projectedUsed - quotaBytes
            return ModelActivationResult.QuotaExceeded(
                packId = spec.id,
                requiredBytes = projectedUsed,
                availableBytes = (quotaBytes - currentUsed).coerceAtLeast(0L),
                overflowBytes = overflow,
                suggestions = computeSuggestionsLocked(
                    activeLanguages = emptySet(),
                    preferredTtsQuantization = null,
                    preferredSttVariant = null,
                    requiredFreeBytes = overflow,
                ),
            )
        }

        // Stage a private copy; verification happens on the staged bytes so a
        // concurrent mutation of the source cannot slip past the digest check.
        val stagingParent = File(stagingDir, spec.id)
        val staging = File(stagingParent, "${spec.fileName}.part")
        deleteRecursively(staging)
        stagingParent.mkdirs()
        val copied = runCatching {
            source.inputStream().use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            staging.isFile
        }.getOrDefault(false)
        if (!copied) {
            deleteRecursively(staging)
            return ModelActivationResult.Failed(spec.id, "Unable to stage ${source.name} for activation")
        }

        if (spec.sizeBytes > 0L && staging.length() != spec.sizeBytes) {
            return handleVerificationFailureLocked(
                packId = spec.id,
                spec = spec,
                expectedSha = expectedSha,
                actualSha = digestOrNull(staging),
                reason = "Staged size mismatch: expected ${spec.sizeBytes} bytes, got ${staging.length()} bytes",
                existingActive = existingActive,
                existingLkg = existingLkg,
                cleanup = staging,
            )
        }

        val actualSha = runCatching { sha256Hex(staging) }.getOrNull()
        if (actualSha == null || !actualSha.equals(expectedSha, ignoreCase = true)) {
            return handleVerificationFailureLocked(
                packId = spec.id,
                spec = spec,
                expectedSha = expectedSha,
                actualSha = actualSha,
                reason = if (actualSha == null) {
                    "Unable to hash staged file"
                } else {
                    "SHA-256 mismatch for ${spec.fileName}"
                },
                existingActive = existingActive,
                existingLkg = existingLkg,
                cleanup = staging,
            )
        }

        // Atomic promotion: move old active -> lkg, staged file -> active.
        val packDir = packDirFor(spec.id)
        val activeDir = File(packDir, ACTIVE_DIR)
        val lkgDir = File(packDir, LKG_DIR)
        val hadExistingActive = existingActive != null && activeDir.exists()
        try {
            packDir.mkdirs()
            deleteRecursively(lkgDir)
            if (hadExistingActive) {
                if (!moveDirectory(activeDir, lkgDir)) {
                    deleteRecursively(staging)
                    return ModelActivationResult.Failed(spec.id, "Unable to archive previous active pack")
                }
            } else {
                deleteRecursively(activeDir)
            }
            if (!activeDir.mkdirs() && !activeDir.isDirectory) {
                restoreActiveDirAfterFailure(hadExistingActive, activeDir, lkgDir)
                deleteRecursively(staging)
                return ModelActivationResult.Failed(spec.id, "Unable to create active pack directory")
            }
            val target = File(activeDir, spec.fileName)
            if (!moveFile(staging, target)) {
                restoreActiveDirAfterFailure(hadExistingActive, activeDir, lkgDir)
                deleteRecursively(staging)
                return ModelActivationResult.Failed(spec.id, "Unable to move verified pack into active slot")
            }
        } catch (t: Throwable) {
            restoreActiveDirAfterFailure(hadExistingActive, activeDir, lkgDir)
            deleteRecursively(staging)
            return ModelActivationResult.Failed(spec.id, t.message ?: "Activation failed")
        } finally {
            cleanupStagingParent(stagingParent)
        }

        val installed = spec.toInstalledPack(actualSha.lowercase(), clock())
        activePacks[spec.id] = installed
        if (existingActive != null) {
            lkgPacks[spec.id] = existingActive
        } else {
            lkgPacks.remove(spec.id)
        }
        persistLocked()
        return ModelActivationResult.Activated(
            pack = installed,
            replacedPackId = existingActive?.packId,
            usedBytes = usedBytesLocked(),
            quotaBytes = quotaBytes,
        )
    }

    private fun handleVerificationFailureLocked(
        packId: String,
        spec: ModelPackSpec,
        expectedSha: String,
        actualSha: String?,
        reason: String,
        existingActive: InstalledModelPack?,
        existingLkg: InstalledModelPack?,
        cleanup: File? = null,
    ): ModelActivationResult.VerificationFailed {
        if (cleanup != null) deleteRecursively(cleanup)
        cleanupStagingParent(File(stagingDir, spec.id))
        var rolledBack = false
        var restored: InstalledModelPack? = null
        if (existingActive != null && existingLkg != null) {
            val activeValid = fileMatches(existingActive, activeFileFor(existingActive))
            if (!activeValid && fileMatches(existingLkg, lkgFileFor(existingLkg))) {
                val restoredPack = restoreLkgLocked(existingLkg)
                if (restoredPack != null) {
                    restored = restoredPack
                    rolledBack = true
                }
            }
        }
        return ModelActivationResult.VerificationFailed(
            packId = packId,
            expectedSha256 = expectedSha,
            actualSha256 = actualSha,
            reason = reason,
            rolledBackToLastKnownGood = rolledBack,
            restoredPack = restored,
        )
    }

    private fun restoreActiveDirAfterFailure(hadExistingActive: Boolean, activeDir: File, lkgDir: File) {
        deleteRecursively(activeDir)
        if (hadExistingActive && lkgDir.exists()) {
            moveDirectory(lkgDir, activeDir)
        }
    }

    // ------------------------------ verification + rollback ------------------------------

    /**
     * Re-hashes the active copy of [packId]. If it no longer matches the pinned
     * digest, the engine rolls back to the last-known-good copy when valid,
     * otherwise removes the corrupt active pack.
     */
    fun verifyPack(packId: String): PackVerificationResult =
        synchronized(lock) { verifyPackLocked(packId) }

    private fun verifyPackLocked(packId: String): PackVerificationResult {
        val active = activePacks[packId]
            ?: return PackVerificationResult(
                packId = packId,
                valid = false,
                rolledBack = false,
                message = "Pack $packId is not active",
            )
        val activeFile = activeFileFor(active)
        if (fileMatches(active, activeFile)) {
            return PackVerificationResult(
                packId = packId,
                valid = true,
                rolledBack = false,
                restoredPack = active,
                actualSha256 = active.sha256,
                message = "Pack verified",
            )
        }

        val actualSha = digestOrNull(activeFile)
        val lkg = lkgPacks[packId]
        if (lkg != null && fileMatches(lkg, lkgFileFor(lkg))) {
            val restored = restoreLkgLocked(lkg)
            if (restored != null) {
                return PackVerificationResult(
                    packId = packId,
                    valid = false,
                    rolledBack = true,
                    restoredPack = restored,
                    actualSha256 = actualSha,
                    message = "Verification failed; rolled back to last-known-good ${lkg.version}",
                )
            }
        }

        // No usable rollback copy: drop the corrupt active pack from the inventory.
        deleteRecursively(File(packDirFor(packId), ACTIVE_DIR))
        deleteRecursively(File(packDirFor(packId), LKG_DIR))
        activePacks.remove(packId)
        lkgPacks.remove(packId)
        removeDirIfEmpty(packDirFor(packId))
        persistLocked()
        return PackVerificationResult(
            packId = packId,
            valid = false,
            rolledBack = false,
            restoredPack = null,
            actualSha256 = actualSha,
            message = "Verification failed and no valid last-known-good copy is available",
        )
    }

    /** Re-verifies every active pack in deterministic order, repairing when possible. */
    fun verifyAll(): List<PackVerificationResult> = synchronized(lock) {
        activePacks.keys.toList().sorted().map { verifyPackLocked(it) }
    }

    /** Explicitly restores the last-known-good copy of [packId] as active. */
    fun rollbackToLastKnownGood(packId: String): RollbackResult = synchronized(lock) {
        val lkg = lkgPacks[packId] ?: return RollbackResult.NoLastKnownGood(packId)
        if (!fileMatches(lkg, lkgFileFor(lkg))) {
            return RollbackResult.VerificationFailed(
                packId,
                "Last-known-good copy of $packId failed SHA-256 verification",
            )
        }
        val previousActiveId = activePacks[packId]?.packId
        val restored = restoreLkgLocked(lkg)
            ?: return RollbackResult.Failed(packId, "Unable to restore last-known-good copy")
        return RollbackResult.RolledBack(restored, previousActiveId)
    }

    private fun restoreLkgLocked(lkg: InstalledModelPack): InstalledModelPack? {
        val packDir = packDirFor(lkg.packId)
        val activeDir = File(packDir, ACTIVE_DIR)
        val lkgDir = File(packDir, LKG_DIR)
        val lkgFile = File(lkgDir, lkg.fileName)
        val activeFile = File(activeDir, lkg.fileName)
        deleteRecursively(activeDir)
        if (!activeDir.mkdirs() && !activeDir.isDirectory) return null
        if (!moveFile(lkgFile, activeFile)) {
            deleteRecursively(activeDir)
            return null
        }
        deleteRecursively(lkgDir)
        activePacks[lkg.packId] = lkg
        lkgPacks.remove(lkg.packId)
        persistLocked()
        return lkg
    }

    // ------------------------------ reclamation ------------------------------

    /**
     * Computes ordered free-space reclamation candidates.
     *
     * @param activeLanguages languages currently pinned by the user; voice clone
     *   packs outside this set are reported as unused. An empty set treats all
     *   voice clone packs as optional candidates.
     * @param preferredTtsQuantization when both TTS quantisations are installed,
     *   the other one is suggested as a duplicate. When `null`, non-required
     *   duplicates are suggested.
     * @param preferredSttVariant when both Whisper variants are installed, the
     *   other one is suggested as a duplicate. When `null`, non-required
     *   duplicates are suggested.
     * @param requiredFreeBytes how much additional space the caller wants to
     *   free (used to annotate and prioritise, and echoed into quota failures).
     */
    fun reclamationSuggestions(
        activeLanguages: Set<String> = emptySet(),
        preferredTtsQuantization: String? = null,
        preferredSttVariant: String? = null,
        requiredFreeBytes: Long = 0L,
    ): List<ReclamationSuggestion> = synchronized(lock) {
        computeSuggestionsLocked(
            activeLanguages = activeLanguages,
            preferredTtsQuantization = preferredTtsQuantization,
            preferredSttVariant = preferredSttVariant,
            requiredFreeBytes = requiredFreeBytes,
        )
    }

    private fun computeSuggestionsLocked(
        activeLanguages: Set<String>,
        preferredTtsQuantization: String?,
        preferredSttVariant: String?,
        requiredFreeBytes: Long,
    ): List<ReclamationSuggestion> {
        val normalizedLanguages = activeLanguages.mapNotNull { OfflineModelCatalog.normalizeLanguage(it) }.toSet()
        val ttsPreferred = preferredTtsQuantization?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val sttPreferred = preferredSttVariant?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val ttsPacks = activePacks.values.filter { it.kind == OfflineModelKind.NEUTTS_TTS_GGUF }
        val sttPacks = activePacks.values.filter { it.kind == OfflineModelKind.WHISPER_STT }
        val suggestions = mutableListOf<ReclamationSuggestion>()

        // Rollback backups consume quota too and are always reclaimable without
        // touching the active model.
        lkgPacks.values.sortedBy { it.packId }.forEach { lkg ->
            val bytes = safeLength(lkgFileFor(lkg))
            if (bytes > 0L) {
                suggestions += ReclamationSuggestion(
                    packId = lkg.packId,
                    displayName = "Last-known-good: ${lkg.displayName}",
                    kind = lkg.kind,
                    reclaimableBytes = bytes,
                    reason = ReclamationReason.STALE_LAST_KNOWN_GOOD,
                    removesActivePack = false,
                    detail = "Rollback backup of version ${lkg.version}",
                )
            }
        }

        activePacks.values.sortedBy { it.packId }.forEach { pack ->
            val bytes = safeLength(activeFileFor(pack))
            if (bytes <= 0L) return@forEach
            val spec = catalogById[pack.packId]
            val required = spec?.required ?: pack.required
            val reason: ReclamationReason?
            val detail: String
            when (pack.kind) {
                OfflineModelKind.VOICE_CLONE -> {
                    val language = OfflineModelCatalog.normalizeLanguage(pack.language)
                    val unused = language == null ||
                        normalizedLanguages.isEmpty() ||
                        language !in normalizedLanguages
                    if (unused) {
                        reason = ReclamationReason.UNUSED_LANGUAGE_PACK
                        detail = "Voice clone pack for ${pack.language ?: "unknown language"} is not in the active language set"
                    } else {
                        reason = null
                        detail = ""
                    }
                }

                OfflineModelKind.NEUTTS_TTS_GGUF -> {
                    val isDuplicate = ttsPacks.size > 1 && if (ttsPreferred != null) {
                        pack.quantization?.trim()?.lowercase() != ttsPreferred
                    } else {
                        !required
                    }
                    if (isDuplicate) {
                        reason = ReclamationReason.DUPLICATE_QUANTIZATION
                        detail = "Alternative NeuTTS quantisation ${pack.quantization ?: pack.packId}"
                    } else {
                        reason = null
                        detail = ""
                    }
                }

                OfflineModelKind.WHISPER_STT -> {
                    val isDuplicate = sttPacks.size > 1 && if (sttPreferred != null) {
                        pack.variant?.trim()?.lowercase() != sttPreferred
                    } else {
                        !required
                    }
                    if (isDuplicate) {
                        reason = ReclamationReason.DUPLICATE_VARIANT
                        detail = "Alternative Whisper variant ${pack.variant ?: pack.packId}"
                    } else {
                        reason = null
                        detail = ""
                    }
                }

                OfflineModelKind.WAKE_WORD -> {
                    reason = if (!required && activePacks.values.count { it.kind == OfflineModelKind.WAKE_WORD } > 1) {
                        ReclamationReason.OPTIONAL_PACK
                    } else {
                        null
                    }
                    detail = "Optional wake-word pack"
                }
            }
            if (reason != null) {
                suggestions += ReclamationSuggestion(
                    packId = pack.packId,
                    displayName = pack.displayName,
                    kind = pack.kind,
                    reclaimableBytes = bytes,
                    reason = reason,
                    removesActivePack = true,
                    detail = detail,
                )
            }
        }

        // If the caller asked for a specific amount, keep the largest wins first.
        // `requiredFreeBytes` is intentionally part of the sort tie-break metadata
        // via detail for UI display; deterministic ordering is bytes desc, id asc.
        return suggestions.sortedWith(
            compareByDescending<ReclamationSuggestion> { it.reclaimableBytes }
                .thenBy { it.packId }
                .thenBy { it.reason.name },
        ).also { list ->
            if (requiredFreeBytes > 0L) {
                // no-op for ordering; list is already deterministic
            }
        }
    }

    /**
     * Executes a [ReclamationSuggestion] returned by [reclamationSuggestions].
     * Returns the number of bytes freed.
     */
    fun reclaim(suggestion: ReclamationSuggestion): Long = synchronized(lock) {
        if (suggestion.reason == ReclamationReason.STALE_LAST_KNOWN_GOOD && !suggestion.removesActivePack) {
            discardLastKnownGoodLocked(suggestion.packId)
        } else {
            removePackLocked(suggestion.packId)
        }
    }

    /**
     * Reclaims suggestions until at least [targetFreeBytes] are available under
     * the quota (or no more candidates exist). Returns the applied suggestions.
     */
    fun reclaimForFreeBytes(
        targetFreeBytes: Long,
        activeLanguages: Set<String> = emptySet(),
        preferredTtsQuantization: String? = null,
        preferredSttVariant: String? = null,
    ): List<ReclamationSuggestion> = synchronized(lock) {
        val target = targetFreeBytes.coerceAtLeast(0L)
        val applied = mutableListOf<ReclamationSuggestion>()
        var guard = 0
        while (buildInventoryLocked().freeBytes < target && guard++ < 1_000) {
            val next = computeSuggestionsLocked(
                activeLanguages = activeLanguages,
                preferredTtsQuantization = preferredTtsQuantization,
                preferredSttVariant = preferredSttVariant,
                requiredFreeBytes = (target - buildInventoryLocked().freeBytes).coerceAtLeast(1L),
            ).firstOrNull() ?: break
            val before = usedBytesLocked()
            if (next.reason == ReclamationReason.STALE_LAST_KNOWN_GOOD && !next.removesActivePack) {
                discardLastKnownGoodLocked(next.packId)
            } else {
                removePackLocked(next.packId)
            }
            val freed = (before - usedBytesLocked()).coerceAtLeast(0L)
            if (freed <= 0L) break
            applied += next
        }
        applied
    }

    /** Deletes the last-known-good backup of [packId], keeping the active pack. */
    fun discardLastKnownGood(packId: String): Long =
        synchronized(lock) { discardLastKnownGoodLocked(packId) }

    private fun discardLastKnownGoodLocked(packId: String): Long {
        val lkgDir = File(packDirFor(packId), LKG_DIR)
        val bytes = dirSize(lkgDir)
        deleteRecursively(lkgDir)
        val removed = lkgPacks.remove(packId)
        removeDirIfEmpty(packDirFor(packId))
        if (removed != null || bytes > 0L) persistLocked()
        return bytes
    }

    /** Removes an installed pack (active and backup) and returns bytes freed. */
    fun removePack(packId: String): Long = synchronized(lock) { removePackLocked(packId) }

    private fun removePackLocked(packId: String): Long {
        val bytes = dirSize(packDirFor(packId))
        deleteRecursively(packDirFor(packId))
        activePacks.remove(packId)
        lkgPacks.remove(packId)
        persistLocked()
        return bytes
    }

    /** Updates the storage quota budget. */
    fun setQuotaBytes(newQuotaBytes: Long): OfflineModelInventory = synchronized(lock) {
        require(newQuotaBytes > 0L) { "quotaBytes must be positive" }
        quotaBytes = newQuotaBytes
        persistLocked()
        buildInventoryLocked()
    }

    // ------------------------------ persistence ------------------------------

    private fun loadInventoryLocked() {
        val loaded = runCatching {
            if (!inventoryFile.isFile) return@runCatching null
            json.decodeFromString(OfflineModelInventory.serializer(), inventoryFile.readText())
        }.getOrNull() ?: return
        loaded.activePacks.forEach { pack ->
            if (activeFileFor(pack).isFile) activePacks[pack.packId] = pack
        }
        loaded.lastKnownGoodPacks.forEach { pack ->
            if (lkgFileFor(pack).isFile) lkgPacks[pack.packId] = pack
        }
        if (loaded.updatedAtEpochMs > 0L) lastUpdatedAt = loaded.updatedAtEpochMs
    }

    private fun persistLocked() {
        lastUpdatedAt = clock()
        val snapshot = buildInventoryLocked()
        runCatching {
            rootDir.mkdirs()
            val tmp = File(rootDir, "$INVENTORY_FILE_NAME.tmp")
            tmp.writeText(json.encodeToString(OfflineModelInventory.serializer(), snapshot))
            moveFile(tmp, inventoryFile)
        }
    }

    private fun buildInventoryLocked(): OfflineModelInventory = OfflineModelInventory(
        schemaVersion = INVENTORY_SCHEMA_VERSION,
        quotaBytes = quotaBytes,
        usedBytes = usedBytesLocked(),
        activePacks = activePacks.values.sortedBy { it.packId },
        lastKnownGoodPacks = lkgPacks.values.sortedBy { it.packId },
        updatedAtEpochMs = lastUpdatedAt,
    )

    // ------------------------------ validation + helpers ------------------------------

    private fun validateSpec(spec: ModelPackSpec): String? {
        if (spec.id.isBlank() || !PACK_ID_REGEX.matches(spec.id)) {
            return "Invalid pack id '${spec.id}': must match ${PACK_ID_REGEX.pattern}"
        }
        if (spec.fileName.isBlank() || spec.fileName == "." || spec.fileName == ".." ||
            spec.fileName.contains('/') || spec.fileName.contains('\\')
        ) {
            return "Invalid file name '${spec.fileName}'"
        }
        if (!isValidSha256Hex(spec.sha256)) {
            return "Invalid SHA-256 digest for ${spec.id}: expected 64 hex characters"
        }
        if (spec.sizeBytes < 0L) {
            return "Invalid sizeBytes for ${spec.id}: must be non-negative"
        }
        if (spec.kind == OfflineModelKind.VOICE_CLONE) {
            if (OfflineModelCatalog.normalizeLanguage(spec.language) == null) {
                return "Invalid voice clone language '${spec.language}'"
            }
        }
        if (spec.kind == OfflineModelKind.NEUTTS_TTS_GGUF && !spec.quantization.isNullOrBlank()) {
            val quant = spec.normalizedQuantization
            val allowed = TtsQuantization.values().map { it.name.lowercase() }
            if (quant !in allowed) {
                return "Unsupported NeuTTS quantisation '${spec.quantization}'"
            }
        }
        if (spec.kind == OfflineModelKind.WHISPER_STT && !spec.variant.isNullOrBlank()) {
            val variant = spec.normalizedVariant
            val allowed = WhisperVariant.values().map { it.name.lowercase() }
            if (variant !in allowed) {
                return "Unsupported Whisper variant '${spec.variant}'"
            }
        }
        return null
    }

    private fun ModelPackSpec.toInstalledPack(verifiedSha: String, timestampMs: Long): InstalledModelPack =
        InstalledModelPack(
            packId = id,
            displayName = displayName,
            kind = kind,
            fileName = fileName,
            sizeBytes = sizeBytes,
            sha256 = verifiedSha,
            language = OfflineModelCatalog.normalizeLanguage(language) ?: language,
            quantization = quantization,
            variant = variant,
            version = version,
            required = required,
            installedAtEpochMs = timestampMs,
        )

    private fun packDirFor(packId: String): File = File(packsDir, packId)

    private fun activeFileFor(pack: InstalledModelPack): File =
        File(File(packDirFor(pack.packId), ACTIVE_DIR), pack.fileName)

    private fun lkgFileFor(pack: InstalledModelPack): File =
        File(File(packDirFor(pack.packId), LKG_DIR), pack.fileName)

    private fun fileMatches(pack: InstalledModelPack, file: File): Boolean {
        if (!file.isFile) return false
        if (pack.sizeBytes > 0L && file.length() != pack.sizeBytes) return false
        val actual = runCatching { sha256Hex(file) }.getOrNull() ?: return false
        return actual.equals(pack.sha256, ignoreCase = true)
    }

    private fun digestOrNull(file: File): String? =
        if (file.isFile) runCatching { sha256Hex(file) }.getOrNull() else null

    private fun usedBytesLocked(): Long {
        if (!rootDir.exists()) return 0L
        return rootDir.walkTopDown()
            .filter { it.isFile }
            .filter { it != inventoryFile && !it.name.endsWith(".tmp") }
            .filter { !isUnder(it, stagingDir) }
            .sumOf { it.length() }
    }

    private fun isUnder(file: File, dir: File): Boolean {
        val dirPath = dir.absolutePath + File.separator
        return file.absolutePath.startsWith(dirPath)
    }

    private fun safeLength(file: File): Long = if (file.isFile) file.length() else 0L

    private fun dirSize(file: File): Long = when {
        !file.exists() -> 0L
        file.isFile -> file.length()
        else -> file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun deleteRecursively(file: File) {
        runCatching { if (file.exists()) file.deleteRecursively() }
    }

    private fun removeDirIfEmpty(dir: File) {
        runCatching {
            val children = dir.listFiles()
            if (dir.isDirectory && children != null && children.isEmpty()) dir.delete()
        }
    }

    private fun cleanupStagingParent(dir: File) {
        removeDirIfEmpty(dir)
    }

    private fun moveFile(source: File, target: File): Boolean {
        if (!source.isFile) return false
        target.parentFile?.mkdirs()
        val replaced = runCatching {
            if (target.exists()) target.delete()
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.recoverCatching {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrDefault(false)
        if (replaced && target.isFile && !source.exists()) return true
        return runCatching {
            source.copyTo(target, overwrite = true)
            val ok = target.isFile && target.length() == source.length()
            if (ok) source.delete()
            ok
        }.getOrDefault(false)
    }

    private fun moveDirectory(source: File, target: File): Boolean {
        if (!source.exists()) return false
        target.parentFile?.mkdirs()
        val moved = runCatching {
            if (target.exists()) target.deleteRecursively()
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.recoverCatching {
            Files.move(source.toPath(), target.toPath())
            true
        }.getOrDefault(false)
        if (moved && !source.exists() && target.exists()) return true
        return runCatching {
            if (target.exists()) target.deleteRecursively()
            source.copyRecursively(target, overwrite = true)
            source.deleteRecursively()
            target.exists()
        }.getOrDefault(false)
    }

    companion object {
        const val INVENTORY_SCHEMA_VERSION: Int = 1
        const val INVENTORY_FILE_NAME: String = "offline-model-inventory.json"
        const val DEFAULT_QUOTA_BYTES: Long = OfflineModelCatalog.DEFAULT_QUOTA_BYTES

        private const val ACTIVE_DIR = "active"
        private const val LKG_DIR = "lkg"
        private val PACK_ID_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

        fun isValidSha256Hex(value: String?): Boolean {
            val trimmed = value?.trim() ?: return false
            return trimmed.length == 64 && trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
