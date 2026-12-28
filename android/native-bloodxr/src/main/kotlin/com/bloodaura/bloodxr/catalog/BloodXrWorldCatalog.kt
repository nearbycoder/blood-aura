package com.bloodaura.bloodxr.catalog

import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Unified 9-world Blood XR catalog, WebAssembly manifest verifier and integrity registry.
 *
 * The bundled worlds are compiled from Blood 0.0.25 (`wasm32-unknown-unknown`) and target the
 * XREAL Aura refresh tiers (90 Hz / 120 Hz). Third-party community worlds can be registered at
 * runtime as long as their WASM header, size and SHA-256 digest pass [WasmBinaryInspector].
 *
 * Built-in entries are immutable and protected: they can never be overwritten, uninstalled or
 * shadowed by community manifests.
 */
enum class BloodXrWorldCategory(
    val id: String,
    val displayName: String,
) {
    SPATIAL_OS("spatial_os", "Spatial OS Stage"),
    ARCADE_ACTION("arcade_action", "Arcade Action"),
    CINEMA("cinema", "IMAX Cinema Dome"),
    MEDITATION("meditation", "Meditation & Relaxation"),
    EDUCATION("education", "Interactive Orrery & Education"),
    MUSIC("music", "Spatial Music Instrument"),
    PRODUCTIVITY("productivity", "3D Air Sculpting & Productivity"),
    TABLETOP("tabletop", "Tabletop Strategy & Board Games"),
    TELEMETRY("telemetry", "Holographic Telemetry Deck"),
    COMMUNITY("community", "Community World");

    companion object {
        /** Resolves a category from its wire id, enum name, or display name. */
        fun fromWire(raw: String?): BloodXrWorldCategory? {
            val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
            if (value.isEmpty()) return null
            return entries.firstOrNull {
                it.id == value ||
                    it.name.lowercase(Locale.ROOT) == value ||
                    it.displayName.lowercase(Locale.ROOT) == value
            }
        }
    }
}

/** Metadata for one Blood XR WASM world. */
data class BloodXrWorldEntry(
    val id: String,
    val title: String,
    val tagline: String,
    val wasmFileName: String,
    val category: BloodXrWorldCategory,
    val targetHz: Int,
    val supportsArAdditive: Boolean,
    val supportsVr: Boolean,
    val supportsBareHands: Boolean,
    val recommendedDimming: Float,
    val estimatedMemoryPages: Int,
    val abiVersion: Int = BloodXrWorldCatalog.ABI_VERSION,
    val voiceAliases: List<String> = emptyList(),
    val isBuiltIn: Boolean = false,
) {
    init {
        require(ID_PATTERN.matches(id)) {
            "World id '$id' must match ${ID_PATTERN.pattern}"
        }
        require(title.isNotBlank()) { "World title must not be blank" }
        require(tagline.isNotBlank()) { "World tagline must not be blank" }
        require(WASM_FILE_PATTERN.matches(wasmFileName)) {
            "WASM file name '$wasmFileName' must be a plain .wasm file name"
        }
        require(targetHz in SUPPORTED_REFRESH_HZ) {
            "targetHz must be one of $SUPPORTED_REFRESH_HZ (got $targetHz)"
        }
        require(recommendedDimming.isFinite() && recommendedDimming in 0f..1f) {
            "recommendedDimming must be within 0..1 (got $recommendedDimming)"
        }
        require(estimatedMemoryPages in 1..MAX_MEMORY_PAGES) {
            "estimatedMemoryPages must be within 1..$MAX_MEMORY_PAGES (got $estimatedMemoryPages)"
        }
        require(abiVersion >= 1) { "abiVersion must be positive (got $abiVersion)" }
        require(voiceAliases.all { it.isNotBlank() }) { "voiceAliases must not contain blank entries" }
    }

    /** File name without the `.wasm` suffix. */
    val wasmStem: String
        get() = wasmFileName.removeSuffix(".wasm")

    /** Approximate linear-memory footprint derived from 64 KiB WASM pages. */
    val estimatedMemoryBytes: Long
        get() = estimatedMemoryPages.toLong() * WASM_PAGE_BYTES

    companion object {
        private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
        private val WASM_FILE_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}\\.wasm$")
        private val SUPPORTED_REFRESH_HZ = setOf(72, 90, 120)
        private const val MAX_MEMORY_PAGES = 4096
        const val WASM_PAGE_BYTES = 65_536L
    }
}

/** A community world record stored by an integrity-verifying catalog. */
data class BloodXrCommunityWorldRecord(
    val entry: BloodXrWorldEntry,
    val sha256Hex: String? = null,
    val byteSize: Long? = null,
)

/** Reason a [WasmBinaryInspector] inspection did not pass. */
enum class WasmBinaryFailure {
    TOO_SHORT,
    TOO_LARGE,
    INVALID_MAGIC,
    UNSUPPORTED_VERSION,
    INVALID_SHA256_FORMAT,
    SHA256_MISMATCH,
}

/** Outcome of inspecting and optionally hashing a WASM binary. */
data class WasmInspectionResult(
    val byteSize: Int,
    val sha256Hex: String,
    val magicValid: Boolean,
    val versionValid: Boolean,
    val declaredVersion: Int?,
    val failure: WasmBinaryFailure?,
    val message: String,
    val expectedSha256: String? = null,
) {
    val isValid: Boolean
        get() = failure == null

    val headerValid: Boolean
        get() = byteSize >= WasmBinaryInspector.WASM_HEADER_BYTES && magicValid && versionValid

    companion object {
        const val EMPTY_SHA256 = ""
    }
}

/**
 * Verifies WebAssembly binary magic (`0x00 0x61 0x73 0x6D`), version 1
 * (`0x01 0x00 0x00 0x00`), the 16 MB size ceiling and SHA-256 manifest digests.
 */
class WasmBinaryInspector(
    val maxBinaryBytes: Int = MAX_WASM_BYTES,
) {
    init {
        require(maxBinaryBytes >= WASM_HEADER_BYTES) {
            "maxBinaryBytes must be at least $WASM_HEADER_BYTES (got $maxBinaryBytes)"
        }
    }

    /** Inspects header, size guard and computes the SHA-256 digest without manifest comparison. */
    fun inspect(bytes: ByteArray): WasmInspectionResult {
        val size = bytes.size
        if (size > maxBinaryBytes) {
            return WasmInspectionResult(
                byteSize = size,
                sha256Hex = WasmInspectionResult.EMPTY_SHA256,
                magicValid = hasMagic(bytes),
                versionValid = false,
                declaredVersion = readDeclaredVersion(bytes),
                failure = WasmBinaryFailure.TOO_LARGE,
                message = "WASM binary is $size bytes, exceeding the $maxBinaryBytes byte limit",
            )
        }

        val hash = sha256Hex(bytes)
        if (size < WASM_HEADER_BYTES) {
            return WasmInspectionResult(
                byteSize = size,
                sha256Hex = hash,
                magicValid = false,
                versionValid = false,
                declaredVersion = null,
                failure = WasmBinaryFailure.TOO_SHORT,
                message = "WASM binary is $size bytes; a header requires $WASM_HEADER_BYTES bytes",
            )
        }

        val magic = hasMagic(bytes)
        val declared = readDeclaredVersion(bytes)
        val versionOk = declared == SUPPORTED_WASM_VERSION

        if (!magic) {
            return WasmInspectionResult(
                byteSize = size,
                sha256Hex = hash,
                magicValid = false,
                versionValid = versionOk,
                declaredVersion = declared,
                failure = WasmBinaryFailure.INVALID_MAGIC,
                message = "Invalid WASM magic bytes; expected 00 61 73 6D",
            )
        }
        if (!versionOk) {
            return WasmInspectionResult(
                byteSize = size,
                sha256Hex = hash,
                magicValid = true,
                versionValid = false,
                declaredVersion = declared,
                failure = WasmBinaryFailure.UNSUPPORTED_VERSION,
                message = "Unsupported WASM version $declared; expected $SUPPORTED_WASM_VERSION",
            )
        }
        return WasmInspectionResult(
            byteSize = size,
            sha256Hex = hash,
            magicValid = true,
            versionValid = true,
            declaredVersion = declared,
            failure = null,
            message = "OK",
        )
    }

    /** Inspects the binary and verifies its SHA-256 digest against a manifest value. */
    fun inspectWithExpectedHash(bytes: ByteArray, expectedSha256: String): WasmInspectionResult {
        val base = inspect(bytes)
        val normalized = expectedSha256.trim().lowercase(Locale.ROOT)
        val formatValid = SHA256_PATTERN.matches(normalized)
        val withExpected = base.copy(expectedSha256 = normalized)
        if (base.failure != null) return withExpected
        if (!formatValid) {
            return withExpected.copy(
                failure = WasmBinaryFailure.INVALID_SHA256_FORMAT,
                message = "Manifest SHA-256 must be 64 hexadecimal characters (got '${expectedSha256.trim()}')",
            )
        }
        if (base.sha256Hex != normalized) {
            return withExpected.copy(
                failure = WasmBinaryFailure.SHA256_MISMATCH,
                message = "SHA-256 mismatch: expected $normalized but computed ${base.sha256Hex}",
            )
        }
        return withExpected.copy(message = "OK")
    }

    /** Convenience boolean form of [inspectWithExpectedHash]. */
    fun verify(bytes: ByteArray, expectedSha256: String): Boolean =
        inspectWithExpectedHash(bytes, expectedSha256).isValid

    /** Convenience boolean header/size check (no manifest digest comparison). */
    fun verifyHeader(bytes: ByteArray): Boolean = inspect(bytes).failure == null

    /** Lower-case hexadecimal SHA-256 digest of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val value = b.toInt() and 0xFF
            out.append(HEX_DIGITS[value ushr 4])
            out.append(HEX_DIGITS[value and 0x0F])
        }
        return out.toString()
    }

    private fun hasMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        return bytes[0] == WASM_MAGIC[0] &&
            bytes[1] == WASM_MAGIC[1] &&
            bytes[2] == WASM_MAGIC[2] &&
            bytes[3] == WASM_MAGIC[3]
    }

    private fun readDeclaredVersion(bytes: ByteArray): Int? {
        if (bytes.size < WASM_HEADER_BYTES) return null
        return (bytes[4].toInt() and 0xFF) or
            ((bytes[5].toInt() and 0xFF) shl 8) or
            ((bytes[6].toInt() and 0xFF) shl 16) or
            ((bytes[7].toInt() and 0xFF) shl 24)
    }

    companion object {
        const val MAX_WASM_BYTES: Int = 16 * 1024 * 1024
        const val WASM_HEADER_BYTES: Int = 8
        const val SUPPORTED_WASM_VERSION: Int = 1

        private val WASM_MAGIC = byteArrayOf(0x00, 0x61, 0x73, 0x6D)
        private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")
        private const val HEX_DIGITS = "0123456789abcdef"

        /** Fast check for a well-formed lower/upper-case SHA-256 hex string. */
        fun isValidSha256Hex(raw: String?): Boolean =
            raw != null && SHA256_PATTERN.matches(raw.trim().lowercase(Locale.ROOT))

        /** Builds a minimal valid 8-byte WASM v1 header for tests/tools. */
        fun minimalWasmHeader(): ByteArray =
            byteArrayOf(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00)
    }
}

/** Failure reasons for community world installation. */
enum class BloodXrInstallFailure {
    BUILT_IN_PROTECTED,
    BUILT_IN_FLAG_FORBIDDEN,
    UNSUPPORTED_ABI,
    DUPLICATE_ID,
    DUPLICATE_WASM_FILE,
    INVALID_WASM,
    SHA256_MISMATCH,
}

/** Result of attempting to install a community world. */
sealed class BloodXrInstallResult {
    data class Installed(
        val entry: BloodXrWorldEntry,
        val sha256Hex: String,
        val byteSize: Long,
    ) : BloodXrInstallResult()

    data class Rejected(
        val failure: BloodXrInstallFailure,
        val message: String,
        val inspection: WasmInspectionResult? = null,
    ) : BloodXrInstallResult()
}

/** Reasons an entry in an imported manifest was rejected. */
enum class BloodXrManifestRejectReason {
    BUILT_IN_PROTECTED,
    INVALID_ENTRY,
    UNSUPPORTED_ABI,
    DUPLICATE_ID,
    DUPLICATE_WASM_FILE,
    INVALID_SHA256,
    INVALID_BYTE_SIZE,
}

/** One rejected manifest record. */
data class BloodXrManifestRejection(
    val index: Int,
    val id: String?,
    val reason: BloodXrManifestRejectReason,
    val message: String,
)

/** Outcome of importing a catalog manifest JSON document. */
data class BloodXrManifestImportResult(
    val success: Boolean,
    val importedIds: List<String> = emptyList(),
    val skippedBuiltInIds: List<String> = emptyList(),
    val rejected: List<BloodXrManifestRejection> = emptyList(),
    val errorMessage: String? = null,
)

/**
 * Catalog/registry of built-in and community Blood XR WASM worlds.
 *
 * Instances start with the nine protected built-in worlds and own a mutable list of verified
 * community worlds. All public operations are synchronized on the catalog instance.
 */
class BloodXrWorldCatalog(
    initialCommunityRecords: List<BloodXrCommunityWorldRecord> = emptyList(),
) {
    private val builtIns: List<BloodXrWorldEntry> = builtInWorlds
    private val builtInIds: Set<String> = builtIns.map { it.id }.toSet()
    private val builtInWasmNames: Set<String> = builtIns.map { it.wasmFileName.lowercase(Locale.ROOT) }.toSet()
    private val community = mutableListOf<BloodXrCommunityWorldRecord>()
    private val inspector = WasmBinaryInspector()

    init {
        for (record in initialCommunityRecords) {
            val entry = record.entry
            if (!entry.isBuiltIn && entry.id !in builtInIds) {
                val id = entry.id.lowercase(Locale.ROOT)
                val wasm = entry.wasmFileName.lowercase(Locale.ROOT)
                if (community.none { it.entry.id.lowercase(Locale.ROOT) == id } &&
                    wasm !in builtInWasmNames &&
                    community.none { it.entry.wasmFileName.lowercase(Locale.ROOT) == wasm }
                ) {
                    community += record.copy(entry = entry.copy(isBuiltIn = false))
                }
            }
        }
    }

    /** All worlds: the nine built-ins first, then installed community worlds in install order. */
    @Synchronized
    fun all(): List<BloodXrWorldEntry> = builtIns + community.map { it.entry }

    /** Alias for [all]. */
    @Synchronized
    fun worlds(): List<BloodXrWorldEntry> = all()

    /** The nine bundled worlds only. */
    fun builtIns(): List<BloodXrWorldEntry> = builtIns

    /** Installed third-party worlds only. */
    @Synchronized
    fun communityWorlds(): List<BloodXrWorldEntry> = community.map { it.entry }

    /** Installed community records including their verified digests and sizes. */
    @Synchronized
    fun communityRecords(): List<BloodXrCommunityWorldRecord> = community.toList()

    /** Looks up a world by id or WASM file name (case-insensitive). */
    @Synchronized
    fun byId(id: String): BloodXrWorldEntry? {
        val key = id.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return null
        return builtIns.firstOrNull {
            it.id.lowercase(Locale.ROOT) == key || it.wasmFileName.lowercase(Locale.ROOT) == key
        } ?: community.firstOrNull {
            it.entry.id.lowercase(Locale.ROOT) == key ||
                it.entry.wasmFileName.lowercase(Locale.ROOT) == key
        }?.entry
    }

    /** Finds a world by its bundled `.wasm` file name. */
    @Synchronized
    fun byWasmFileName(fileName: String): BloodXrWorldEntry? {
        val key = fileName.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return null
        return all().firstOrNull { it.wasmFileName.lowercase(Locale.ROOT) == key }
    }

    /** Manifest record for a world id, including SHA-256 for verified community worlds. */
    @Synchronized
    fun recordFor(id: String): BloodXrCommunityWorldRecord? {
        val key = id.trim().lowercase(Locale.ROOT)
        val builtIn = builtIns.firstOrNull { it.id.lowercase(Locale.ROOT) == key }
        if (builtIn != null) return BloodXrCommunityWorldRecord(builtIn)
        return community.firstOrNull { it.entry.id.lowercase(Locale.ROOT) == key }
    }

    /** True if [id] names a protected built-in world. */
    fun isBuiltIn(id: String): Boolean = id.trim().lowercase(Locale.ROOT) in builtInIds

    /** True if [id] names an installed community world. */
    @Synchronized
    fun isCommunityInstalled(id: String): Boolean {
        val key = id.trim().lowercase(Locale.ROOT)
        return community.any { it.entry.id.lowercase(Locale.ROOT) == key }
    }

    /** Worlds in the given category, built-ins first in canonical order. */
    @Synchronized
    fun byCategory(category: BloodXrWorldCategory): List<BloodXrWorldEntry> =
        all().filter { it.category == category }

    /** Alias for [byCategory]. */
    @Synchronized
    fun filterByCategory(category: BloodXrWorldCategory): List<BloodXrWorldEntry> =
        byCategory(category)

    /** Category lookup accepting wire id, enum name or display name. */
    @Synchronized
    fun filterByCategory(categoryId: String): List<BloodXrWorldEntry> {
        val category = BloodXrWorldCategory.fromWire(categoryId) ?: return emptyList()
        return byCategory(category)
    }

    /**
     * Resolves a natural-language / voice query to the best matching world.
     *
     * Understands ids, titles, taglines, category names, voice aliases and small typos.
     * Returns null for blank or unmatchable queries.
     */
    @Synchronized
    fun resolveWorld(query: String): BloodXrWorldEntry? = search(query).firstOrNull()

    /** Returns all worlds ranked by fuzzy-match score for [query]. */
    @Synchronized
    fun search(query: String): List<BloodXrWorldEntry> {
        val normalizedQuery = normalizeQuery(query)
        if (normalizedQuery.isEmpty()) return emptyList()
        val compactQuery = normalizedQuery.replace(" ", "")
        if (compactQuery.isEmpty()) return emptyList()

        val scored = all().mapNotNull { entry ->
            val score = scoreWorld(entry, normalizedQuery, compactQuery)
            if (score >= MIN_MATCH_SCORE) entry to score else null
        }
        return scored
            .sortedWith(compareByDescending<Pair<BloodXrWorldEntry, Int>> { it.second }.thenBy { orderOf(it.first) })
            .map { it.first }
    }

    /** Alias for [search]. */
    @Synchronized
    fun searchWorlds(query: String): List<BloodXrWorldEntry> = search(query)

    /**
     * Verifies and registers a community world.
     *
     * Built-in ids and WASM file names are protected and can never be replaced. The binary must
     * carry a valid WASM v1 header, stay within the 16 MB guard and match [expectedSha256] when
     * supplied.
     */
    @Synchronized
    fun installCommunityWorld(
        entry: BloodXrWorldEntry,
        wasmBytes: ByteArray,
        expectedSha256: String? = null,
    ): BloodXrInstallResult {
        val idKey = entry.id.lowercase(Locale.ROOT)
        val wasmKey = entry.wasmFileName.lowercase(Locale.ROOT)

        if (entry.isBuiltIn) {
            return BloodXrInstallResult.Rejected(
                BloodXrInstallFailure.BUILT_IN_FLAG_FORBIDDEN,
                "Community world '${entry.id}' must set isBuiltIn=false",
            )
        }
        if (idKey in builtInIds || wasmKey in builtInWasmNames) {
            return BloodXrInstallResult.Rejected(
                BloodXrInstallFailure.BUILT_IN_PROTECTED,
                "Built-in world id or WASM file name is protected: '${entry.id}' / '${entry.wasmFileName}'",
            )
        }
        if (entry.abiVersion != ABI_VERSION) {
            return BloodXrInstallResult.Rejected(
                BloodXrInstallFailure.UNSUPPORTED_ABI,
                "Unsupported ABI version ${entry.abiVersion}; expected $ABI_VERSION",
            )
        }
        if (community.any { it.entry.id.lowercase(Locale.ROOT) == idKey }) {
            return BloodXrInstallResult.Rejected(
                BloodXrInstallFailure.DUPLICATE_ID,
                "Community world id '${entry.id}' is already installed",
            )
        }
        if (community.any { it.entry.wasmFileName.lowercase(Locale.ROOT) == wasmKey }) {
            return BloodXrInstallResult.Rejected(
                BloodXrInstallFailure.DUPLICATE_WASM_FILE,
                "Community WASM file '${entry.wasmFileName}' is already registered",
            )
        }

        val inspection = if (expectedSha256 == null) {
            inspector.inspect(wasmBytes)
        } else {
            inspector.inspectWithExpectedHash(wasmBytes, expectedSha256)
        }
        if (!inspection.isValid) {
            val failure = when (inspection.failure) {
                WasmBinaryFailure.SHA256_MISMATCH,
                WasmBinaryFailure.INVALID_SHA256_FORMAT,
                -> BloodXrInstallFailure.SHA256_MISMATCH
                else -> BloodXrInstallFailure.INVALID_WASM
            }
            return BloodXrInstallResult.Rejected(failure, inspection.message, inspection)
        }

        val installed = entry.copy(isBuiltIn = false)
        community += BloodXrCommunityWorldRecord(
            entry = installed,
            sha256Hex = inspection.sha256Hex,
            byteSize = inspection.byteSize.toLong(),
        )
        return BloodXrInstallResult.Installed(
            entry = installed,
            sha256Hex = inspection.sha256Hex,
            byteSize = inspection.byteSize.toLong(),
        )
    }

    /** Alias for [installCommunityWorld]. */
    @Synchronized
    fun registerCommunityWorld(
        entry: BloodXrWorldEntry,
        wasmBytes: ByteArray,
        expectedSha256: String? = null,
    ): BloodXrInstallResult = installCommunityWorld(entry, wasmBytes, expectedSha256)

    /**
     * Uninstalls a community world. Returns false for built-ins (which are protected), unknown
     * ids and blank ids.
     */
    @Synchronized
    fun uninstallCommunityWorld(id: String): Boolean {
        val key = id.trim().lowercase(Locale.ROOT)
        if (key.isEmpty() || key in builtInIds) return false
        val index = community.indexOfFirst { it.entry.id.lowercase(Locale.ROOT) == key }
        if (index < 0) return false
        community.removeAt(index)
        return true
    }

    /** Alias for [uninstallCommunityWorld]. */
    @Synchronized
    fun uninstallWorld(id: String): Boolean = uninstallCommunityWorld(id)

    /** Alias for [uninstallCommunityWorld]; built-ins are protected and never removed. */
    @Synchronized
    fun uninstall(id: String): Boolean = uninstallCommunityWorld(id)

    /** Removes all community worlds; built-ins always remain. Returns removed ids. */
    @Synchronized
    fun clearCommunityWorlds(): List<String> {
        val removed = community.map { it.entry.id }
        community.clear()
        return removed
    }

    /**
     * Verifies a world's binary against its manifest digest (or computed digest when null).
     * Also rejects entries whose ABI version is not supported.
     */
    @Synchronized
    fun verifyWorldBinary(
        entry: BloodXrWorldEntry,
        wasmBytes: ByteArray,
        expectedSha256: String? = null,
    ): WasmInspectionResult {
        if (entry.abiVersion != ABI_VERSION) {
            return WasmInspectionResult(
                byteSize = wasmBytes.size,
                sha256Hex = "",
                magicValid = false,
                versionValid = false,
                declaredVersion = null,
                failure = WasmBinaryFailure.UNSUPPORTED_VERSION,
                message = "Unsupported world ABI version ${entry.abiVersion}; expected $ABI_VERSION",
            )
        }
        return if (expectedSha256 == null) {
            inspector.inspect(wasmBytes)
        } else {
            inspector.inspectWithExpectedHash(wasmBytes, expectedSha256)
        }
    }

    /**
     * Exports the full catalog manifest (built-ins plus community worlds with verified SHA-256
     * digests and byte sizes) as JSON.
     */
    @Synchronized
    fun exportManifestJson(): String {
        val worldValues = ArrayList<JsonValue>(builtIns.size + community.size)
        for (entry in builtIns) {
            worldValues += entry.toJsonValue(
                sha256Hex = null,
                byteSize = null,
            )
        }
        for (record in community) {
            worldValues += record.entry.toJsonValue(
                sha256Hex = record.sha256Hex,
                byteSize = record.byteSize,
            )
        }
        val root = JsonObj(
            linkedMapOf(
                "schemaVersion" to JsonNum(MANIFEST_SCHEMA_VERSION.toString()),
                "catalog" to JsonStr(CATALOG_NAME),
                "abiVersion" to JsonNum(ABI_VERSION.toString()),
                "worlds" to JsonArr(worldValues),
            ),
        )
        return root.stringify(pretty = true)
    }

    /**
     * Imports community worlds from a manifest produced by [exportManifestJson] (or a compatible
     * third-party manifest). Built-ins in the document are validated and skipped; forged overrides
     * of built-ins are rejected. Malformed JSON or a wrong schema fails cleanly.
     */
    @Synchronized
    fun importManifestJson(json: String): BloodXrManifestImportResult {
        val rootValue = try {
            JsonParser(json).parse()
        } catch (e: ManifestParseException) {
            return BloodXrManifestImportResult(
                success = false,
                errorMessage = "Malformed catalog manifest JSON: ${e.message}",
            )
        }
        val root = rootValue as? JsonObj ?: return BloodXrManifestImportResult(
            success = false,
            errorMessage = "Catalog manifest root must be a JSON object",
        )

        val schema = root.intOrNull("schemaVersion")
            ?: return BloodXrManifestImportResult(
                success = false,
                errorMessage = "Catalog manifest is missing integer schemaVersion",
            )
        if (schema != MANIFEST_SCHEMA_VERSION) {
            return BloodXrManifestImportResult(
                success = false,
                errorMessage = "Unsupported manifest schemaVersion $schema; expected $MANIFEST_SCHEMA_VERSION",
            )
        }
        val manifestAbi = root.intOrNull("abiVersion")
        if (manifestAbi != null && manifestAbi != ABI_VERSION) {
            return BloodXrManifestImportResult(
                success = false,
                errorMessage = "Unsupported manifest abiVersion $manifestAbi; expected $ABI_VERSION",
            )
        }
        val worldsValue = root.fields["worlds"] as? JsonArr
            ?: return BloodXrManifestImportResult(
                success = false,
                errorMessage = "Catalog manifest is missing 'worlds' array",
            )

        val imported = mutableListOf<String>()
        val skippedBuiltIns = mutableListOf<String>()
        val rejected = mutableListOf<BloodXrManifestRejection>()

        worldsValue.items.forEachIndexed { index, item ->
            val idHint = (item as? JsonObj)?.stringOrNull("id")
            val obj = item as? JsonObj
            if (obj == null) {
                rejected += BloodXrManifestRejection(
                    index = index,
                    id = idHint,
                    reason = BloodXrManifestRejectReason.INVALID_ENTRY,
                    message = "World entry must be a JSON object",
                )
                return@forEachIndexed
            }

            val entry = try {
                parseEntryFromJson(obj)
            } catch (e: IllegalArgumentException) {
                rejected += BloodXrManifestRejection(
                    index = index,
                    id = idHint,
                    reason = BloodXrManifestRejectReason.INVALID_ENTRY,
                    message = e.message ?: "Invalid world entry",
                )
                return@forEachIndexed
            }

            val idKey = entry.id.lowercase(Locale.ROOT)
            val wasmKey = entry.wasmFileName.lowercase(Locale.ROOT)
            val knownBuiltIn = builtIns.firstOrNull { it.id == entry.id }

            if (knownBuiltIn != null) {
                if (entry == knownBuiltIn) {
                    skippedBuiltIns += entry.id
                } else if (idKey in builtInIds) {
                    rejected += BloodXrManifestRejection(
                        index = index,
                        id = entry.id,
                        reason = BloodXrManifestRejectReason.BUILT_IN_PROTECTED,
                        message = "Built-in world '${entry.id}' cannot be modified by a manifest",
                    )
                }
                return@forEachIndexed
            }

            if (entry.isBuiltIn) {
                rejected += BloodXrManifestRejection(
                    index = index,
                    id = entry.id,
                    reason = BloodXrManifestRejectReason.BUILT_IN_PROTECTED,
                    message = "Only bundled worlds may set isBuiltIn=true",
                )
                return@forEachIndexed
            }
            if (idKey in builtInIds || wasmKey in builtInWasmNames) {
                rejected += BloodXrManifestRejection(
                    index = index,
                    id = entry.id,
                    reason = BloodXrManifestRejectReason.BUILT_IN_PROTECTED,
                    message = "Community world cannot shadow built-in id or WASM file name",
                )
                return@forEachIndexed
            }
            if (entry.abiVersion != ABI_VERSION) {
                rejected += BloodXrManifestRejection(
                    index = index,
                    id = entry.id,
                    reason = BloodXrManifestRejectReason.UNSUPPORTED_ABI,
                    message = "Unsupported world ABI version ${entry.abiVersion}; expected $ABI_VERSION",
                )
                return@forEachIndexed
            }
            if (community.any { it.entry.id.lowercase(Locale.ROOT) == idKey }) {
                rejected += BloodXrManifestRejection(
                    index = index,
                    id = entry.id,
                    reason = BloodXrManifestRejectReason.DUPLICATE_ID,
                    message = "Community world id '${entry.id}' is already installed",
                )
                return@forEachIndexed
            }
            if (community.any { it.entry.wasmFileName.lowercase(Locale.ROOT) == wasmKey }) {
                rejected += BloodXrManifestRejection(
                    index = index,
                    id = entry.id,
                    reason = BloodXrManifestRejectReason.DUPLICATE_WASM_FILE,
                    message = "Community WASM file '${entry.wasmFileName}' is already registered",
                )
                return@forEachIndexed
            }

            val shaValue = obj.fields["sha256"]
            val sha256: String? = when (shaValue) {
                null, is JsonNull -> null
                else -> {
                    val raw = (shaValue as? JsonStr)?.value
                    if (!WasmBinaryInspector.isValidSha256Hex(raw)) {
                        rejected += BloodXrManifestRejection(
                            index = index,
                            id = entry.id,
                            reason = BloodXrManifestRejectReason.INVALID_SHA256,
                            message = "Manifest sha256 must be 64 hexadecimal characters",
                        )
                        return@forEachIndexed
                    }
                    raw!!.trim().lowercase(Locale.ROOT)
                }
            }
            val byteSizeValue = obj.fields["byteSize"]
            val byteSize: Long? = when (byteSizeValue) {
                null, is JsonNull -> null
                else -> {
                    val raw = (byteSizeValue as? JsonNum)?.raw
                    val parsed = raw?.toLongOrNull()
                    if (parsed == null || parsed < 0L) {
                        rejected += BloodXrManifestRejection(
                            index = index,
                            id = entry.id,
                            reason = BloodXrManifestRejectReason.INVALID_BYTE_SIZE,
                            message = "Manifest byteSize must be a non-negative integer",
                        )
                        return@forEachIndexed
                    }
                    parsed
                }
            }

            community += BloodXrCommunityWorldRecord(
                entry = entry.copy(isBuiltIn = false),
                sha256Hex = sha256,
                byteSize = byteSize,
            )
            imported += entry.id
        }

        return BloodXrManifestImportResult(
            success = true,
            importedIds = imported,
            skippedBuiltInIds = skippedBuiltIns,
            rejected = rejected,
        )
    }

    private fun orderOf(entry: BloodXrWorldEntry): Int {
        val builtInIndex = builtIns.indexOfFirst { it.id == entry.id }
        if (builtInIndex >= 0) return builtInIndex
        val communityIndex = community.indexOfFirst { it.entry.id == entry.id }
        return builtIns.size + max(communityIndex, 0)
    }

    private fun scoreWorld(
        entry: BloodXrWorldEntry,
        query: String,
        compactQuery: String,
    ): Int {
        val candidates = ArrayList<String>(entry.voiceAliases.size + 7)
        candidates += entry.id
        candidates += entry.title
        candidates += entry.tagline
        candidates += entry.wasmStem
        candidates += entry.category.id
        candidates += entry.category.displayName
        candidates += entry.id.replace('_', ' ').replace('-', ' ')
        candidates += entry.voiceAliases

        var best = 0
        for (rawCandidate in candidates) {
            val candidate = normalizeQuery(rawCandidate)
            if (candidate.isEmpty()) continue
            val score = scoreCandidate(query, compactQuery, candidate)
            if (score > best) best = score
        }
        return best
    }

    private fun scoreCandidate(query: String, compactQuery: String, candidate: String): Int {
        if (query == candidate) return EXACT_MATCH_SCORE
        val compactCandidate = candidate.replace(" ", "")
        if (compactQuery == compactCandidate) return EXACT_MATCH_SCORE - 5

        var best = 0
        val queryTokens = query.split(' ')
        val candidateTokens = candidate.split(' ')

        if (candidate.startsWith(query) || candidate.endsWith(query)) {
            best = max(best, PREFIX_MATCH_SCORE + (query.length * 4).coerceAtMost(80))
        }
        if (candidate.contains(query)) {
            best = max(best, SUBSTRING_MATCH_SCORE + (query.length * 2).coerceAtMost(60))
        }
        if (query.contains(candidate) && candidate.length >= 3) {
            best = max(best, 520 + candidate.length)
        }

        val exactTokenMatches = queryTokens.count { it in candidateTokens }
        if (exactTokenMatches == queryTokens.size) {
            best = max(best, ALL_TOKENS_MATCH_SCORE + exactTokenMatches * 15)
        } else if (exactTokenMatches > 0) {
            val ratio = exactTokenMatches.toFloat() / queryTokens.size.toFloat()
            best = max(best, (PARTIAL_TOKEN_MATCH_SCORE * ratio).toInt())
        }

        // Token-level typo tolerance.
        if (queryTokens.isNotEmpty()) {
            var tokenSimilaritySum = 0f
            for (token in queryTokens) {
                var tokenBest = 0f
                for (candidateToken in candidateTokens) {
                    val sim = similarity(token, candidateToken)
                    if (sim > tokenBest) tokenBest = sim
                }
                tokenSimilaritySum += tokenBest
            }
            val tokenAvg = tokenSimilaritySum / queryTokens.size.toFloat()
            if (tokenAvg >= 0.62f) {
                best = max(best, (FUZZY_TOKEN_MATCH_SCORE * tokenAvg).toInt())
            }
        }

        // Compact whole-string typo tolerance (handles "cybrdeck", "cinem", etc.).
        val compactSimilarity = similarity(compactQuery, compactCandidate)
        if (compactSimilarity >= 0.66f) {
            best = max(best, (FUZZY_COMPACT_MATCH_SCORE * compactSimilarity).toInt())
        }
        return best
    }

    companion object {
        const val ABI_VERSION: Int = 1
        const val MANIFEST_SCHEMA_VERSION: Int = 1
        const val CATALOG_NAME: String = "blood-aura-xr"
        const val MAX_WASM_BYTES: Int = WasmBinaryInspector.MAX_WASM_BYTES
        const val BUILT_IN_WORLD_COUNT: Int = 9

        private const val EXACT_MATCH_SCORE = 1000
        private const val PREFIX_MATCH_SCORE = 700
        private const val SUBSTRING_MATCH_SCORE = 640
        private const val ALL_TOKENS_MATCH_SCORE = 740
        private const val PARTIAL_TOKEN_MATCH_SCORE = 540
        private const val FUZZY_TOKEN_MATCH_SCORE = 560
        private const val FUZZY_COMPACT_MATCH_SCORE = 620
        private const val MIN_MATCH_SCORE = 350

        /** The nine compiled Blood 0.0.25 WASM worlds bundled with Blood Aura. */
        val builtInWorlds: List<BloodXrWorldEntry> = listOf(
            BloodXrWorldEntry(
                id = "blood_aura_stage",
                title = "Blood Aura Stage",
                tagline = "120 Hz Spatial OS Stage with additive holograms and live voice orb.",
                wasmFileName = "blood-aura.wasm",
                category = BloodXrWorldCategory.SPATIAL_OS,
                targetHz = 120,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = true,
                recommendedDimming = 0.10f,
                estimatedMemoryPages = 128,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "stage",
                    "aura stage",
                    "blood aura",
                    "blood aura stage",
                    "spatial os",
                    "stage home",
                    "hub",
                    "home",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_pulse",
                title = "Aura Pulse",
                tagline = "120 Hz arcade action rail shooter with rhythmic neon targets.",
                wasmFileName = "aura-pulse.wasm",
                category = BloodXrWorldCategory.ARCADE_ACTION,
                targetHz = 120,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = false,
                recommendedDimming = 0.25f,
                estimatedMemoryPages = 96,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "pulse",
                    "aura pulse",
                    "arcade",
                    "arcade action",
                    "shooter",
                    "rail shooter",
                    "action",
                    "vein shot",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_cinema",
                title = "Aura Cinema",
                tagline = "90 Hz IMAX Cinema Dome with deep lens dimming for movie nights.",
                wasmFileName = "aura-cinema.wasm",
                category = BloodXrWorldCategory.CINEMA,
                targetHz = 90,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = false,
                recommendedDimming = 0.85f,
                estimatedMemoryPages = 160,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "cinema",
                    "aura cinema",
                    "imax",
                    "imax cinema",
                    "cinema dome",
                    "movie",
                    "movies",
                    "theater",
                    "theatre",
                    "film",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_zen",
                title = "Aura Zen",
                tagline = "90 Hz meditation and relaxation garden with breathing-guided visuals.",
                wasmFileName = "aura-zen.wasm",
                category = BloodXrWorldCategory.MEDITATION,
                targetHz = 90,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = true,
                recommendedDimming = 0.55f,
                estimatedMemoryPages = 64,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "zen",
                    "aura zen",
                    "zen garden",
                    "meditation",
                    "meditate",
                    "relax",
                    "relaxation",
                    "calm",
                    "mindfulness",
                    "breathing",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_solar",
                title = "Aura Solar",
                tagline = "120 Hz interactive orrery and space education system with orbiting planets.",
                wasmFileName = "aura-solar.wasm",
                category = BloodXrWorldCategory.EDUCATION,
                targetHz = 120,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = true,
                recommendedDimming = 0.40f,
                estimatedMemoryPages = 128,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "solar",
                    "aura solar",
                    "solar system",
                    "orrery",
                    "planets",
                    "space",
                    "astronomy",
                    "education",
                    "science",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_beats",
                title = "Aura Beats",
                tagline = "120 Hz spatial music instrument with a floating beat grid and synth pads.",
                wasmFileName = "aura-beats.wasm",
                category = BloodXrWorldCategory.MUSIC,
                targetHz = 120,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = true,
                recommendedDimming = 0.30f,
                estimatedMemoryPages = 96,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "beats",
                    "aura beats",
                    "beat grid",
                    "beat",
                    "music",
                    "instrument",
                    "synth",
                    "sequencer",
                    "drum",
                    "pads",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_whiteboard",
                title = "Aura Whiteboard",
                tagline = "120 Hz 3D air sculpting and productivity canvas for bare-hand sketching.",
                wasmFileName = "aura-whiteboard.wasm",
                category = BloodXrWorldCategory.PRODUCTIVITY,
                targetHz = 120,
                supportsArAdditive = true,
                supportsVr = false,
                supportsBareHands = true,
                recommendedDimming = 0.05f,
                estimatedMemoryPages = 192,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "whiteboard",
                    "aura whiteboard",
                    "white board",
                    "sculpt",
                    "air sculpting",
                    "3d sculpt",
                    "draw",
                    "sketch",
                    "productivity",
                    "canvas",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_tabletop",
                title = "Aura Tabletop",
                tagline = "90 Hz tabletop strategy and board games arena with holographic chess.",
                wasmFileName = "aura-tabletop.wasm",
                category = BloodXrWorldCategory.TABLETOP,
                targetHz = 90,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = true,
                recommendedDimming = 0.20f,
                estimatedMemoryPages = 80,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "tabletop",
                    "aura tabletop",
                    "table top",
                    "chess",
                    "holographic chess",
                    "board game",
                    "board games",
                    "strategy",
                    "checkers",
                ),
                isBuiltIn = true,
            ),
            BloodXrWorldEntry(
                id = "aura_cyberdeck",
                title = "Aura Cyberdeck",
                tagline = "120 Hz holographic telemetry deck with live diagnostics panels in space.",
                wasmFileName = "aura-cyberdeck.wasm",
                category = BloodXrWorldCategory.TELEMETRY,
                targetHz = 120,
                supportsArAdditive = true,
                supportsVr = true,
                supportsBareHands = false,
                recommendedDimming = 0.50f,
                estimatedMemoryPages = 144,
                abiVersion = ABI_VERSION,
                voiceAliases = listOf(
                    "cyberdeck",
                    "aura cyberdeck",
                    "cyber deck",
                    "deck",
                    "telemetry",
                    "holographic telemetry",
                    "hud",
                    "diagnostics",
                    "console",
                ),
                isBuiltIn = true,
            ),
        )

        /** Alias exposing the bundled worlds as an immutable list. */
        fun builtInCatalog(): List<BloodXrWorldEntry> = builtInWorlds

        /** Finds a built-in world by id or WASM file name. */
        fun findBuiltIn(id: String): BloodXrWorldEntry? {
            val key = id.trim().lowercase(Locale.ROOT)
            if (key.isEmpty()) return null
            return builtInWorlds.firstOrNull {
                it.id.lowercase(Locale.ROOT) == key || it.wasmFileName.lowercase(Locale.ROOT) == key
            }
        }

        /** Resolves a query against the nine bundled worlds only. */
        fun resolveBuiltIn(query: String): BloodXrWorldEntry? =
            BloodXrWorldCatalog().resolveWorld(query)

        private fun normalizeQuery(raw: String): String {
            val lower = raw.lowercase(Locale.ROOT)
            val out = StringBuilder(lower.length)
            var pendingSpace = false
            for (ch in lower) {
                if (ch in 'a'..'z' || ch in '0'..'9') {
                    if (pendingSpace && out.isNotEmpty()) out.append(' ')
                    out.append(ch)
                    pendingSpace = false
                } else {
                    pendingSpace = true
                }
            }
            return out.toString().trim()
        }

        private fun similarity(a: String, b: String): Float {
            if (a == b) return 1f
            if (a.isEmpty() || b.isEmpty()) return 0f
            val distance = levenshtein(a, b)
            val longest = max(a.length, b.length)
            if (longest == 0) return 1f
            return 1f - (distance.toFloat() / longest.toFloat())
        }

        private fun levenshtein(a: String, b: String): Int {
            val m = a.length
            val n = b.length
            if (m == 0) return n
            if (n == 0) return m
            val previous = IntArray(n + 1) { it }
            val current = IntArray(n + 1)
            for (i in 1..m) {
                current[0] = i
                val ca = a[i - 1]
                for (j in 1..n) {
                    val cost = if (ca == b[j - 1]) 0 else 1
                    current[j] = min(
                        min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost,
                    )
                }
                System.arraycopy(current, 0, previous, 0, n + 1)
            }
            return previous[n]
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Manifest JSON codec (self-contained; no external serialization dependency).
// ---------------------------------------------------------------------------------------------

private fun BloodXrWorldEntry.toJsonValue(sha256Hex: String?, byteSize: Long?): JsonObj {
    val fields = linkedMapOf<String, JsonValue>(
        "id" to JsonStr(id),
        "title" to JsonStr(title),
        "tagline" to JsonStr(tagline),
        "wasmFileName" to JsonStr(wasmFileName),
        "category" to JsonStr(category.id),
        "targetHz" to JsonNum(targetHz.toString()),
        "supportsArAdditive" to JsonBool(supportsArAdditive),
        "supportsVr" to JsonBool(supportsVr),
        "supportsBareHands" to JsonBool(supportsBareHands),
        "recommendedDimming" to JsonNum(formatFloat(recommendedDimming)),
        "estimatedMemoryPages" to JsonNum(estimatedMemoryPages.toString()),
        "abiVersion" to JsonNum(abiVersion.toString()),
        "voiceAliases" to JsonArr(voiceAliases.map { JsonStr(it) }),
        "isBuiltIn" to JsonBool(isBuiltIn),
    )
    if (sha256Hex != null) fields["sha256"] = JsonStr(sha256Hex)
    if (byteSize != null) fields["byteSize"] = JsonNum(byteSize.toString())
    return JsonObj(fields)
}

private fun formatFloat(value: Float): String =
    value.toString().lowercase(Locale.ROOT)

private fun parseEntryFromJson(obj: JsonObj): BloodXrWorldEntry {
    fun requiredString(key: String): String =
        (obj.fields[key] as? JsonStr)?.value
            ?: throw IllegalArgumentException("Missing or non-string field '$key'")

    fun requiredInt(key: String): Int =
        obj.intOrNull(key)
            ?: throw IllegalArgumentException("Missing or non-integer field '$key'")

    fun requiredBool(key: String): Boolean =
        (obj.fields[key] as? JsonBool)?.value
            ?: throw IllegalArgumentException("Missing or non-boolean field '$key'")

    fun requiredFloat(key: String): Float {
        val raw = (obj.fields[key] as? JsonNum)?.raw
            ?: throw IllegalArgumentException("Missing or non-number field '$key'")
        val parsed = raw.toFloatOrNull()
            ?: throw IllegalArgumentException("Invalid number for '$key': $raw")
        if (!parsed.isFinite()) throw IllegalArgumentException("Non-finite number for '$key'")
        return parsed
    }

    val categoryRaw = requiredString("category")
    val category = BloodXrWorldCategory.fromWire(categoryRaw)
        ?: throw IllegalArgumentException("Unknown category '$categoryRaw'")

    val aliasesValue = obj.fields["voiceAliases"]
    val aliases: List<String> = when (aliasesValue) {
        null -> emptyList()
        is JsonArr -> aliasesValue.items.map { item ->
            (item as? JsonStr)?.value
                ?: throw IllegalArgumentException("voiceAliases must contain only strings")
        }
        else -> throw IllegalArgumentException("voiceAliases must be an array")
    }

    val isBuiltIn = (obj.fields["isBuiltIn"] as? JsonBool)?.value
        ?: throw IllegalArgumentException("Missing or non-boolean field 'isBuiltIn'")

    return try {
        BloodXrWorldEntry(
            id = requiredString("id"),
            title = requiredString("title"),
            tagline = requiredString("tagline"),
            wasmFileName = requiredString("wasmFileName"),
            category = category,
            targetHz = requiredInt("targetHz"),
            supportsArAdditive = requiredBool("supportsArAdditive"),
            supportsVr = requiredBool("supportsVr"),
            supportsBareHands = requiredBool("supportsBareHands"),
            recommendedDimming = requiredFloat("recommendedDimming"),
            estimatedMemoryPages = requiredInt("estimatedMemoryPages"),
            abiVersion = requiredInt("abiVersion"),
            voiceAliases = aliases,
            isBuiltIn = isBuiltIn,
        )
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException(e.message ?: "Invalid world entry", e)
    }
}

private sealed interface JsonValue

private fun JsonValue.stringify(pretty: Boolean): String = renderJson(this, pretty, 0)

private data class JsonObj(val fields: Map<String, JsonValue>) : JsonValue {
    fun stringOrNull(key: String): String? = (fields[key] as? JsonStr)?.value

    fun intOrNull(key: String): Int? {
        val raw = (fields[key] as? JsonNum)?.raw ?: return null
        return raw.toIntOrNull()
    }
}

private data class JsonArr(val items: List<JsonValue>) : JsonValue
private data class JsonStr(val value: String) : JsonValue
private data class JsonNum(val raw: String) : JsonValue
private data class JsonBool(val value: Boolean) : JsonValue
private data object JsonNull : JsonValue

private fun renderJson(value: JsonValue, pretty: Boolean, depth: Int): String {
    val indentUnit = "  "
    fun indent(level: Int): String = indentUnit.repeat(level)

    return when (value) {
        is JsonNull -> "null"
        is JsonBool -> if (value.value) "true" else "false"
        is JsonNum -> value.raw
        is JsonStr -> encodeJsonString(value.value)
        is JsonArr -> {
            if (value.items.isEmpty()) return "[]"
            if (!pretty) {
                return value.items.joinToString(prefix = "[", postfix = "]", separator = ",") {
                    it.stringify(false)
                }
            }
            val body = value.items.joinToString(separator = ",\n") {
                indent(depth + 1) + it.stringify(true)
            }
            "[\n$body\n${indent(depth)}]"
        }
        is JsonObj -> {
            if (value.fields.isEmpty()) return "{}"
            if (!pretty) {
                return value.fields.entries.joinToString(prefix = "{", postfix = "}", separator = ",") {
                    "${encodeJsonString(it.key)}:${it.value.stringify(false)}"
                }
            }
            val body = value.fields.entries.joinToString(separator = ",\n") {
                "${indent(depth + 1)}${encodeJsonString(it.key)}: ${it.value.stringify(true)}"
            }
            "{\n$body\n${indent(depth)}}"
        }
    }
}

private fun encodeJsonString(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('"')
    for (ch in value) {
        when (ch) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else -> {
                if (ch.code < 0x20) {
                    out.append("\\u")
                    out.append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(ch)
                }
            }
        }
    }
    out.append('"')
    return out.toString()
}

private class ManifestParseException(message: String) : Exception(message)

private class JsonParser(private val source: String) {
    private var index = 0

    fun parse(): JsonValue {
        skipWhitespace()
        if (index >= source.length) fail("Empty document")
        val value = parseValue(0)
        skipWhitespace()
        if (index != source.length) fail("Unexpected trailing content at offset $index")
        return value
    }

    private fun parseValue(depth: Int): JsonValue {
        if (depth > MAX_DEPTH) fail("JSON nesting is too deep")
        skipWhitespace()
        if (index >= source.length) fail("Unexpected end of input")
        return when (val ch = source[index]) {
            '{' -> parseObject(depth + 1)
            '[' -> parseArray(depth + 1)
            '"' -> JsonStr(parseString())
            't' -> parseLiteral("true", JsonBool(true))
            'f' -> parseLiteral("false", JsonBool(false))
            'n' -> parseLiteral("null", JsonNull)
            else -> {
                if (ch == '-' || ch in '0'..'9') parseNumber() else fail("Unexpected character '$ch' at offset $index")
            }
        }
    }

    private fun parseObject(depth: Int): JsonObj {
        expect('{')
        skipWhitespace()
        val fields = LinkedHashMap<String, JsonValue>()
        if (peek() == '}') {
            index++
            return JsonObj(fields)
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("Expected object key string at offset $index")
            val key = parseString()
            skipWhitespace()
            expect(':')
            val value = parseValue(depth)
            fields[key] = value
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                '}' -> {
                    index++
                    return JsonObj(fields)
                }
                else -> fail("Expected ',' or '}' at offset $index")
            }
        }
    }

    private fun parseArray(depth: Int): JsonArr {
        expect('[')
        skipWhitespace()
        val items = ArrayList<JsonValue>()
        if (peek() == ']') {
            index++
            return JsonArr(items)
        }
        while (true) {
            items += parseValue(depth)
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                ']' -> {
                    index++
                    return JsonArr(items)
                }
                else -> fail("Expected ',' or ']' at offset $index")
            }
        }
    }

    private fun parseString(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            if (index >= source.length) fail("Unterminated string")
            val ch = source[index++]
            when (ch) {
                '"' -> return out.toString()
                '\\' -> {
                    if (index >= source.length) fail("Unterminated escape sequence")
                    when (val escaped = source[index++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > source.length) fail("Truncated unicode escape")
                            val hex = source.substring(index, index + 4)
                            if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                fail("Invalid unicode escape '\\u$hex'")
                            }
                            out.append(hex.toInt(16).toChar())
                            index += 4
                        }
                        else -> fail("Invalid escape '\\$escaped'")
                    }
                }
                else -> {
                    if (ch.code < 0x20) fail("Unescaped control character in string")
                    out.append(ch)
                }
            }
        }
    }

    private fun parseNumber(): JsonNum {
        val start = index
        if (peek() == '-') index++
        if (index >= source.length) fail("Invalid number")
        if (peek() == '0') {
            index++
        } else if (peek() in '1'..'9') {
            while (index < source.length && source[index] in '0'..'9') index++
        } else {
            fail("Invalid number at offset $index")
        }
        if (peek() == '.') {
            index++
            if (index >= source.length || source[index] !in '0'..'9') fail("Invalid fractional number")
            while (index < source.length && source[index] in '0'..'9') index++
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            if (index >= source.length || source[index] !in '0'..'9') fail("Invalid exponent")
            while (index < source.length && source[index] in '0'..'9') index++
        }
        return JsonNum(source.substring(start, index))
    }

    private fun parseLiteral(text: String, value: JsonValue): JsonValue {
        if (!source.startsWith(text, index)) fail("Expected '$text' at offset $index")
        index += text.length
        return value
    }

    private fun skipWhitespace() {
        while (index < source.length) {
            when (source[index]) {
                ' ', '\t', '\n', '\r' -> index++
                else -> return
            }
        }
    }

    private fun expect(expected: Char) {
        if (index >= source.length || source[index] != expected) {
            fail("Expected '$expected' at offset $index")
        }
        index++
    }

    private fun peek(): Char? = if (index < source.length) source[index] else null

    private fun fail(message: String): Nothing = throw ManifestParseException(message)

    companion object {
        private const val MAX_DEPTH = 64
    }
}
