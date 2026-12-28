package com.bloodaura.bloodxr.catalog

import com.bloodaura.bloodxr.BloodXrWorldManifestV2
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrWorldCatalogTest {

    private val inspector = WasmBinaryInspector()

    private fun wasmBytes(payloadSize: Int = 32, magic: Int = 0x6D, version: Int = 1): ByteArray {
        val bytes = ByteArray(8 + payloadSize)
        bytes[0] = 0x00
        bytes[1] = 0x61
        bytes[2] = 0x73
        bytes[3] = magic.toByte()
        bytes[4] = (version and 0xFF).toByte()
        bytes[5] = ((version ushr 8) and 0xFF).toByte()
        bytes[6] = ((version ushr 16) and 0xFF).toByte()
        bytes[7] = ((version ushr 24) and 0xFF).toByte()
        for (i in 8 until bytes.size) {
            bytes[i] = (i * 31).toByte()
        }
        return bytes
    }

    private fun communityEntry(
        id: String = "community_orb",
        title: String = "Community Orb",
        tagline: String = "A community-built holographic orb garden.",
        wasmFileName: String = "community-orb.wasm",
        category: BloodXrWorldCategory = BloodXrWorldCategory.COMMUNITY,
        targetHz: Int = 90,
        abiVersion: Int = 1,
        aliases: List<String> = listOf("orb", "community orb", "orb garden"),
        isBuiltIn: Boolean = false,
    ): BloodXrWorldEntry = BloodXrWorldEntry(
        id = id,
        title = title,
        tagline = tagline,
        wasmFileName = wasmFileName,
        category = category,
        targetHz = targetHz,
        supportsArAdditive = true,
        supportsVr = false,
        supportsBareHands = true,
        recommendedDimming = 0.25f,
        estimatedMemoryPages = 64,
        abiVersion = abiVersion,
        voiceAliases = aliases,
        isBuiltIn = isBuiltIn,
    )

    private fun minimalManifest(worldJson: String): String = """
        {
          "schemaVersion": 1,
          "catalog": "blood-aura-xr",
          "abiVersion": 1,
          "worlds": [ $worldJson ]
        }
    """.trimIndent()

    private fun validCommunityJson(
        id: String = "community_orb",
        wasmFileName: String = "community-orb.wasm",
        isBuiltIn: Boolean = false,
        abiVersion: Int = 1,
        sha256: String? = null,
        byteSize: String? = null,
    ): String {
        val shaField = if (sha256 != null) """, "sha256": "$sha256" """ else ""
        val sizeField = if (byteSize != null) """, "byteSize": $byteSize""" else ""
        return """
            {
              "id": "$id",
              "title": "Community Orb",
              "tagline": "Community hologram garden",
              "wasmFileName": "$wasmFileName",
              "category": "community",
              "targetHz": 90,
              "supportsArAdditive": true,
              "supportsVr": false,
              "supportsBareHands": true,
              "recommendedDimming": 0.25,
              "estimatedMemoryPages": 64,
              "abiVersion": $abiVersion,
              "voiceAliases": ["orb"],
              "isBuiltIn": $isBuiltIn
              $shaField
              $sizeField
            }
        """.trimIndent()
    }

    // ---------------------------------------------------------------------------------------
    // Built-in 12-world catalog
    // ---------------------------------------------------------------------------------------

    @Test
    fun builtInCatalog_containsExactlyTwelveWorlds() {
        assertEquals(12, BloodXrWorldCatalog.BUILT_IN_WORLD_COUNT)
        assertEquals(12, BloodXrWorldCatalog.builtInWorlds.size)
        assertEquals(12, BloodXrWorldCatalog().builtIns().size)
    }

    @Test
    fun everyBundledWorldHasTheSameFileRateAndVoiceNameInBothCatalogs() {
        val catalog = BloodXrWorldCatalog()
        val worlds = BloodXrWorldManifestV2.all()
        assertEquals(worlds.map { it.wasmFileName }, catalog.builtIns().map { it.wasmFileName })
        for (world in worlds) {
            val entry = catalog.byId(world.id)
            assertEquals(world.displayName, entry?.title)
            assertEquals(world.targetHz, entry?.targetHz)
            assertEquals(world.wasmFileName, catalog.resolveWorld(world.displayName)?.wasmFileName)
            assertEquals(world.wasmFileName, catalog.resolveWorld(world.id)?.wasmFileName)
        }
    }

    @Test
    fun builtInCatalog_idsAndWasmFilesMatchSpecification() {
        val expected = linkedMapOf(
            "blood_aura_stage" to "blood-aura.wasm",
            "aura_pulse" to "aura-pulse.wasm",
            "aura_cinema" to "aura-cinema.wasm",
            "aura_zen" to "aura-zen.wasm",
            "aura_solar" to "aura-solar.wasm",
            "aura_beats" to "aura-beats.wasm",
            "aura_whiteboard" to "aura-whiteboard.wasm",
            "aura_tabletop" to "aura-tabletop.wasm",
            "aura_cyberdeck" to "aura-cyberdeck.wasm",
            "aura_earth" to "aura-earth.wasm",
            "aura_synth" to "aura-synth.wasm",
            "aura_studio3d" to "aura-studio3d.wasm",
        )
        assertEquals(expected.keys.toList(), BloodXrWorldCatalog.builtInWorlds.map { it.id })
        for ((id, wasm) in expected) {
            val entry = BloodXrWorldCatalog.findBuiltIn(id)
            assertNotNull("Missing built-in $id", entry)
            assertEquals(wasm, entry!!.wasmFileName)
            assertEquals(wasm.removeSuffix(".wasm"), entry.wasmStem)
        }
    }

    @Test
    fun builtInCatalog_targetRefreshRatesMatchSpecification() {
        val expectedHz = mapOf(
            "blood_aura_stage" to 120,
            "aura_pulse" to 120,
            "aura_cinema" to 90,
            "aura_zen" to 90,
            "aura_solar" to 120,
            "aura_beats" to 120,
            "aura_whiteboard" to 120,
            "aura_tabletop" to 90,
            "aura_cyberdeck" to 120,
            "aura_earth" to 90,
            "aura_synth" to 120,
            "aura_studio3d" to 120,
        )
        for ((id, hz) in expectedHz) {
            assertEquals("Wrong Hz for $id", hz, BloodXrWorldCatalog.findBuiltIn(id)!!.targetHz)
        }
    }

    @Test
    fun builtInCatalog_categoriesMatchSpecification() {
        val expected = mapOf(
            "blood_aura_stage" to BloodXrWorldCategory.SPATIAL_OS,
            "aura_pulse" to BloodXrWorldCategory.ARCADE_ACTION,
            "aura_cinema" to BloodXrWorldCategory.CINEMA,
            "aura_zen" to BloodXrWorldCategory.MEDITATION,
            "aura_solar" to BloodXrWorldCategory.EDUCATION,
            "aura_beats" to BloodXrWorldCategory.MUSIC,
            "aura_whiteboard" to BloodXrWorldCategory.PRODUCTIVITY,
            "aura_tabletop" to BloodXrWorldCategory.TABLETOP,
            "aura_cyberdeck" to BloodXrWorldCategory.TELEMETRY,
            "aura_earth" to BloodXrWorldCategory.EDUCATION,
            "aura_synth" to BloodXrWorldCategory.MUSIC,
            "aura_studio3d" to BloodXrWorldCategory.PRODUCTIVITY,
        )
        for ((id, category) in expected) {
            assertEquals(category, BloodXrWorldCatalog.findBuiltIn(id)!!.category)
        }
        assertEquals(9, BloodXrWorldCatalog.builtInWorlds.map { it.category }.toSet().size)
    }

    @Test
    fun builtInCatalog_allEntriesHaveAbiOneAndBuiltInFlag() {
        for (entry in BloodXrWorldCatalog.builtInWorlds) {
            assertEquals(BloodXrWorldCatalog.ABI_VERSION, entry.abiVersion)
            assertEquals(1, entry.abiVersion)
            assertTrue(entry.isBuiltIn)
        }
    }

    @Test
    fun builtInCatalog_idsAndWasmFileNamesAreUnique() {
        val entries = BloodXrWorldCatalog.builtInWorlds
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(entries.size, entries.map { it.wasmFileName.lowercase() }.toSet().size)
    }

    @Test
    fun builtInCatalog_flagsTitlesAndDimmingAreSane() {
        for (entry in BloodXrWorldCatalog.builtInWorlds) {
            assertTrue(entry.title.isNotBlank())
            assertTrue(entry.tagline.isNotBlank())
            assertTrue(entry.supportsArAdditive || entry.supportsVr || entry.supportsBareHands)
            assertTrue(entry.recommendedDimming in 0f..1f)
            assertTrue(entry.estimatedMemoryPages > 0)
            assertTrue(entry.estimatedMemoryBytes > 0L)
            assertTrue(entry.voiceAliases.isNotEmpty())
        }
        val cinema = BloodXrWorldCatalog.findBuiltIn("aura_cinema")!!
        assertTrue(cinema.recommendedDimming >= 0.8f)
        val whiteboard = BloodXrWorldCatalog.findBuiltIn("aura_whiteboard")!!
        assertTrue(whiteboard.supportsBareHands)
        assertTrue(whiteboard.recommendedDimming <= 0.1f)
    }

    @Test
    fun builtInCatalog_estimatedMemoryBytesUses64KiBPages() {
        val entry = BloodXrWorldCatalog.findBuiltIn("aura_zen")!!
        assertEquals(entry.estimatedMemoryPages.toLong() * 65_536L, entry.estimatedMemoryBytes)
    }

    @Test
    fun entryValidation_rejectsMalformedIdsAndTitles() {
        assertThrows(IllegalArgumentException::class.java) { communityEntry(id = "Bad Upper") }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(id = "-leading") }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(id = "a".repeat(65)) }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(title = "  ") }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(tagline = "") }
    }

    @Test
    fun entryValidation_rejectsUnsafeWasmFileNames() {
        assertThrows(IllegalArgumentException::class.java) { communityEntry(wasmFileName = "../evil.wasm") }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(wasmFileName = "dir/evil.wasm") }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(wasmFileName = "evil.txt") }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(wasmFileName = ".wasm") }
    }

    @Test
    fun entryValidation_rejectsUnsupportedRefreshDimmingMemoryAbiAndAliases() {
        assertThrows(IllegalArgumentException::class.java) { communityEntry(targetHz = 60) }
        assertThrows(IllegalArgumentException::class.java) {
            communityEntry().copy(recommendedDimming = 1.01f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            communityEntry().copy(recommendedDimming = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            communityEntry().copy(estimatedMemoryPages = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            communityEntry().copy(estimatedMemoryPages = 4097)
        }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(abiVersion = 0) }
        assertThrows(IllegalArgumentException::class.java) { communityEntry(aliases = listOf(" ")) }
    }

    @Test
    fun categoryFromWire_acceptsIdsEnumNamesAndDisplayNames() {
        assertEquals(BloodXrWorldCategory.CINEMA, BloodXrWorldCategory.fromWire("cinema"))
        assertEquals(BloodXrWorldCategory.TABLETOP, BloodXrWorldCategory.fromWire("TABLETOP"))
        assertEquals(BloodXrWorldCategory.SPATIAL_OS, BloodXrWorldCategory.fromWire("Spatial OS Stage"))
        assertNull(BloodXrWorldCategory.fromWire("not-a-category"))
        assertNull(BloodXrWorldCategory.fromWire(null))
        assertNull(BloodXrWorldCategory.fromWire("   "))
    }

    @Test
    fun catalogByWasmFileName_andByWasmNameLookupWork() {
        val catalog = BloodXrWorldCatalog()
        assertEquals("aura_solar", catalog.byWasmFileName("aura-solar.wasm")?.id)
        assertEquals("aura_solar", catalog.byId("AURA-SOLAR.WASM")?.id)
        assertNull(catalog.byWasmFileName("missing.wasm"))
        assertNull(catalog.byId(""))
    }

    // ---------------------------------------------------------------------------------------
    // Voice alias and fuzzy search
    // ---------------------------------------------------------------------------------------

    @Test
    fun resolveWorld_matchesRequiredVoiceAliasPhrases() {
        val catalog = BloodXrWorldCatalog()
        val cases = mapOf(
            "zen garden" to "aura_zen",
            "solar system" to "aura_solar",
            "chess" to "aura_tabletop",
            "beat grid" to "aura_beats",
            "whiteboard" to "aura_whiteboard",
            "cyber deck" to "aura_cyberdeck",
            "pulse" to "aura_pulse",
            "cinema" to "aura_cinema",
        )
        for ((query, expectedId) in cases) {
            assertEquals("Query '$query'", expectedId, catalog.resolveWorld(query)?.id)
        }
    }

    @Test
    fun resolveWorld_isCaseAndPunctuationInsensitive() {
        val catalog = BloodXrWorldCatalog()
        assertEquals("aura_zen", catalog.resolveWorld("  ZEN, GARDEN!  ")?.id)
        assertEquals("aura_cyberdeck", catalog.resolveWorld("Cyber-Deck")?.id)
        assertEquals("blood_aura_stage", catalog.resolveWorld("Blood Aura")?.id)
        assertEquals("aura_cinema", catalog.resolveWorld("IMAX")?.id)
    }

    @Test
    fun resolveWorld_matchesStageMeditationOrreryTelemetryAndProductivityAliases() {
        val catalog = BloodXrWorldCatalog()
        assertEquals("blood_aura_stage", catalog.resolveWorld("spatial os")?.id)
        assertEquals("blood_aura_stage", catalog.resolveWorld("stage")?.id)
        assertEquals("aura_zen", catalog.resolveWorld("meditation")?.id)
        assertEquals("aura_solar", catalog.resolveWorld("orrery")?.id)
        assertEquals("aura_cyberdeck", catalog.resolveWorld("telemetry")?.id)
        assertEquals("aura_whiteboard", catalog.resolveWorld("air sculpting")?.id)
        assertEquals("aura_tabletop", catalog.resolveWorld("board games")?.id)
        assertEquals("aura_synth", catalog.resolveWorld("synth")?.id)
        assertEquals("aura_studio3d", catalog.resolveWorld("studio 3d")?.id)
        assertEquals("aura_earth", catalog.resolveWorld("globe")?.id)
        assertEquals("aura_pulse", catalog.resolveWorld("arcade")?.id)
        assertEquals("aura_cinema", catalog.resolveWorld("movie")?.id)
    }

    @Test
    fun resolveWorld_handlesSmallTyposFuzzily() {
        val catalog = BloodXrWorldCatalog()
        assertEquals("aura_cyberdeck", catalog.resolveWorld("cybrdeck")?.id)
        assertEquals("aura_cinema", catalog.resolveWorld("cinem")?.id)
        assertEquals("aura_zen", catalog.resolveWorld("meditaton")?.id)
        assertEquals("aura_solar", catalog.resolveWorld("solar systm")?.id)
    }

    @Test
    fun resolveWorld_returnsNullForBlankAndUnrelatedQueries() {
        val catalog = BloodXrWorldCatalog()
        assertNull(catalog.resolveWorld(""))
        assertNull(catalog.resolveWorld("   "))
        assertNull(catalog.resolveWorld("quantum banana flamenco"))
        assertNull(catalog.resolveWorld("xyzzyqwerty"))
    }

    @Test
    fun search_returnsRankedMatchesWithExactFirst() {
        val catalog = BloodXrWorldCatalog()
        val results = catalog.search("zen garden")
        assertTrue(results.isNotEmpty())
        assertEquals("aura_zen", results.first().id)
    }

    @Test
    fun search_returnsEmptyForBlankQuery() {
        assertTrue(BloodXrWorldCatalog().search("  ").isEmpty())
        assertTrue(BloodXrWorldCatalog().searchWorlds("").isEmpty())
    }

    @Test
    fun categoryFiltering_returnsMatchingWorldsViaEnumAndString() {
        val catalog = BloodXrWorldCatalog()
        val cinema = catalog.byCategory(BloodXrWorldCategory.CINEMA)
        assertEquals(listOf("aura_cinema"), cinema.map { it.id })
        assertEquals(listOf("aura_pulse"), catalog.filterByCategory("arcade_action").map { it.id })
        assertEquals(listOf("aura_beats", "aura_synth"), catalog.filterByCategory("Spatial Music Instrument").map { it.id })
        assertEquals(listOf("blood_aura_stage"), catalog.filterByCategory("spatial_os").map { it.id })
        assertTrue(catalog.filterByCategory("bogus").isEmpty())
    }

    @Test
    fun catalogExposesNewListInstancesWithoutLettingCallersMutateState() {
        val catalog = BloodXrWorldCatalog()
        val all = catalog.all()
        assertEquals(12, all.size)
        assertEquals(12, catalog.worlds().size)
        assertTrue(catalog.communityWorlds().isEmpty())
        assertEquals(BloodXrWorldCatalog.builtInWorlds, BloodXrWorldCatalog.builtInCatalog())
    }

    // ---------------------------------------------------------------------------------------
    // WasmBinaryInspector
    // ---------------------------------------------------------------------------------------

    @Test
    fun wasmInspector_acceptsMinimalValidHeader() {
        val header = WasmBinaryInspector.minimalWasmHeader()
        assertArrayEquals(byteArrayOf(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00), header)
        val result = inspector.inspect(header)
        assertTrue(result.isValid)
        assertTrue(result.headerValid)
        assertTrue(result.magicValid)
        assertTrue(result.versionValid)
        assertEquals(1, result.declaredVersion)
        assertEquals(8, result.byteSize)
        assertNull(result.failure)
    }

    @Test
    fun wasmInspector_acceptsLargerValidBinaryAndComputesDigest() {
        val bytes = wasmBytes(payloadSize = 256)
        val result = inspector.inspect(bytes)
        assertTrue(result.isValid)
        assertEquals(264, result.byteSize)
        assertEquals(inspector.sha256Hex(bytes), result.sha256Hex)
        assertEquals(64, result.sha256Hex.length)
    }

    @Test
    fun wasmInspector_rejectsShortAndEmptyInputs() {
        for (size in 0..7) {
            val result = inspector.inspect(ByteArray(size))
            assertFalse("size=$size", result.isValid)
            assertEquals("size=$size", WasmBinaryFailure.TOO_SHORT, result.failure)
            assertFalse(result.headerValid)
        }
    }

    @Test
    fun wasmInspector_rejectsInvalidMagicBytes() {
        val result = inspector.inspect(wasmBytes(magic = 0x6E))
        assertEquals(WasmBinaryFailure.INVALID_MAGIC, result.failure)
        assertFalse(result.magicValid)
        assertFalse(result.isValid)
    }

    @Test
    fun wasmInspector_rejectsUnsupportedVersionAndBigEndianVersion() {
        assertEquals(WasmBinaryFailure.UNSUPPORTED_VERSION, inspector.inspect(wasmBytes(version = 0)).failure)
        assertEquals(WasmBinaryFailure.UNSUPPORTED_VERSION, inspector.inspect(wasmBytes(version = 2)).failure)
        val bigEndian = wasmBytes()
        bigEndian[4] = 0x00
        bigEndian[5] = 0x00
        bigEndian[6] = 0x00
        bigEndian[7] = 0x01
        val result = inspector.inspect(bigEndian)
        assertEquals(WasmBinaryFailure.UNSUPPORTED_VERSION, result.failure)
        assertEquals(16777216, result.declaredVersion)
    }

    @Test
    fun wasmInspector_rejectsBinaryOverMaximumSize() {
        val huge = ByteArray(WasmBinaryInspector.MAX_WASM_BYTES + 1)
        val header = WasmBinaryInspector.minimalWasmHeader()
        System.arraycopy(header, 0, huge, 0, header.size)
        val result = inspector.inspect(huge)
        assertEquals(WasmBinaryFailure.TOO_LARGE, result.failure)
        assertEquals(huge.size, result.byteSize)
        assertTrue(result.magicValid)
        assertFalse(result.isValid)
    }

    @Test
    fun wasmInspector_acceptsBinaryExactlyAtMaximumSize() {
        val limit = 16
        val custom = WasmBinaryInspector(maxBinaryBytes = limit)
        val exactly = wasmBytes(payloadSize = limit - 8)
        assertTrue(custom.inspect(exactly).isValid)
        val tooBig = wasmBytes(payloadSize = limit - 7)
        assertEquals(WasmBinaryFailure.TOO_LARGE, custom.inspect(tooBig).failure)
    }

    @Test
    fun wasmInspector_rejectsInvalidMaxLimitConfiguration() {
        assertThrows(IllegalArgumentException::class.java) { WasmBinaryInspector(maxBinaryBytes = 7) }
    }

    @Test
    fun wasmInspector_sha256MatchesKnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            inspector.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun wasmInspector_sha256MatchesMessageDigestForBinary() {
        val bytes = wasmBytes(48)
        val expected = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, inspector.sha256Hex(bytes))
    }

    @Test
    fun wasmInspector_verifiesExpectedHashCaseInsensitively() {
        val bytes = wasmBytes()
        val hash = inspector.sha256Hex(bytes)
        assertTrue(inspector.verify(bytes, hash))
        assertTrue(inspector.verify(bytes, hash.uppercase()))
        assertTrue(inspector.verify(bytes, "  $hash  "))
        val result = inspector.inspectWithExpectedHash(bytes, hash.uppercase())
        assertTrue(result.isValid)
        assertEquals(hash, result.expectedSha256)
        assertNull(result.failure)
    }

    @Test
    fun wasmInspector_rejectsHashMismatchAndMalformedHash() {
        val bytes = wasmBytes()
        val wrong = "0".repeat(64)
        val mismatch = inspector.inspectWithExpectedHash(bytes, wrong)
        assertEquals(WasmBinaryFailure.SHA256_MISMATCH, mismatch.failure)
        assertFalse(inspector.verify(bytes, wrong))
        assertFalse(inspector.verify(bytes, "not-a-hash"))
        assertEquals(
            WasmBinaryFailure.INVALID_SHA256_FORMAT,
            inspector.inspectWithExpectedHash(bytes, "abc").failure,
        )
        assertFalse(inspector.verify(bytes, "g".repeat(64)))
    }

    @Test
    fun wasmInspector_headerFailureTakesPrecedenceOverHashFailure() {
        val badMagic = wasmBytes(magic = 0x00)
        val result = inspector.inspectWithExpectedHash(badMagic, "not-a-hash")
        assertEquals(WasmBinaryFailure.INVALID_MAGIC, result.failure)
    }

    @Test
    fun wasmInspector_verifyHeaderAndSha256HexValidatorBehaveCorrectly() {
        assertTrue(inspector.verifyHeader(wasmBytes()))
        assertFalse(inspector.verifyHeader(ByteArray(4)))
        assertTrue(WasmBinaryInspector.isValidSha256Hex("A".repeat(64)))
        assertTrue(WasmBinaryInspector.isValidSha256Hex("0".repeat(64)))
        assertFalse(WasmBinaryInspector.isValidSha256Hex(null))
        assertFalse(WasmBinaryInspector.isValidSha256Hex("0".repeat(63)))
        assertFalse(WasmBinaryInspector.isValidSha256Hex("z".repeat(64)))
    }

    @Test
    fun wasmInspector_tooLargeDoesNotComputeDigest() {
        val huge = ByteArray(32)
        val header = WasmBinaryInspector.minimalWasmHeader()
        System.arraycopy(header, 0, huge, 0, header.size)
        val custom = WasmBinaryInspector(maxBinaryBytes = 16)
        val result = custom.inspect(huge)
        assertEquals(WasmBinaryFailure.TOO_LARGE, result.failure)
        assertEquals(WasmInspectionResult.EMPTY_SHA256, result.sha256Hex)
    }

    // ---------------------------------------------------------------------------------------
    // Community install / uninstall and integrity verification
    // ---------------------------------------------------------------------------------------

    @Test
    fun installCommunityWorld_registersValidWorldWithDigestRecord() {
        val catalog = BloodXrWorldCatalog()
        val entry = communityEntry()
        val bytes = wasmBytes(64)
        val result = catalog.installCommunityWorld(entry, bytes)
        assertTrue(result is BloodXrInstallResult.Installed)
        val installed = result as BloodXrInstallResult.Installed
        assertEquals(entry.id, installed.entry.id)
        assertFalse(installed.entry.isBuiltIn)
        assertEquals(inspector.sha256Hex(bytes), installed.sha256Hex)
        assertEquals(bytes.size.toLong(), installed.byteSize)
        assertEquals(13, catalog.all().size)
        assertEquals(listOf("community_orb"), catalog.communityWorlds().map { it.id })
        assertTrue(catalog.isCommunityInstalled("community_orb"))
        assertNotNull(catalog.byId("community_orb"))
        val record = catalog.recordFor("community_orb")!!
        assertEquals(installed.sha256Hex, record.sha256Hex)
        assertEquals(bytes.size.toLong(), record.byteSize)
    }

    @Test
    fun installCommunityWorld_verifiesMatchingExpectedSha256() {
        val catalog = BloodXrWorldCatalog()
        val bytes = wasmBytes(24)
        val hash = inspector.sha256Hex(bytes)
        val result = catalog.registerCommunityWorld(communityEntry(), bytes, hash.uppercase())
        assertTrue(result is BloodXrInstallResult.Installed)
        assertEquals(hash, (result as BloodXrInstallResult.Installed).sha256Hex)
    }

    @Test
    fun installCommunityWorld_rejectsSha256MismatchAndMalformedDigest() {
        val catalog = BloodXrWorldCatalog()
        val bytes = wasmBytes(24)
        val mismatch = catalog.installCommunityWorld(communityEntry(), bytes, "f".repeat(64))
        assertTrue(mismatch is BloodXrInstallResult.Rejected)
        val rejected = mismatch as BloodXrInstallResult.Rejected
        assertEquals(BloodXrInstallFailure.SHA256_MISMATCH, rejected.failure)
        assertEquals(WasmBinaryFailure.SHA256_MISMATCH, rejected.inspection?.failure)
        assertTrue(catalog.communityWorlds().isEmpty())

        val malformed = catalog.installCommunityWorld(communityEntry(), bytes, "xyz")
        assertEquals(
            BloodXrInstallFailure.SHA256_MISMATCH,
            (malformed as BloodXrInstallResult.Rejected).failure,
        )
        assertEquals(WasmBinaryFailure.INVALID_SHA256_FORMAT, malformed.inspection?.failure)
    }

    @Test
    fun installCommunityWorld_rejectsInvalidWasmHeadersAndSize() {
        val catalog = BloodXrWorldCatalog()
        val cases = listOf(
            ByteArray(0) to WasmBinaryFailure.TOO_SHORT,
            ByteArray(7) to WasmBinaryFailure.TOO_SHORT,
            wasmBytes(magic = 0x00) to WasmBinaryFailure.INVALID_MAGIC,
            wasmBytes(version = 2) to WasmBinaryFailure.UNSUPPORTED_VERSION,
        )
        for ((bytes, expectedFailure) in cases) {
            val result = catalog.installCommunityWorld(communityEntry(), bytes)
            assertTrue(result is BloodXrInstallResult.Rejected)
            val rejected = result as BloodXrInstallResult.Rejected
            assertEquals(BloodXrInstallFailure.INVALID_WASM, rejected.failure)
            assertEquals(expectedFailure, rejected.inspection?.failure)
        }
        assertTrue(catalog.communityWorlds().isEmpty())
    }

    @Test
    fun installCommunityWorld_rejectsOversizedWasm() {
        val catalog = BloodXrWorldCatalog()
        val huge = ByteArray(WasmBinaryInspector.MAX_WASM_BYTES + 1)
        val header = WasmBinaryInspector.minimalWasmHeader()
        System.arraycopy(header, 0, huge, 0, header.size)
        val result = catalog.installCommunityWorld(communityEntry(), huge)
        assertTrue(result is BloodXrInstallResult.Rejected)
        val rejected = result as BloodXrInstallResult.Rejected
        assertEquals(BloodXrInstallFailure.INVALID_WASM, rejected.failure)
        assertEquals(WasmBinaryFailure.TOO_LARGE, rejected.inspection?.failure)
    }

    @Test
    fun installCommunityWorld_protectsBuiltInIdsAndWasmFiles() {
        val catalog = BloodXrWorldCatalog()
        val bytes = wasmBytes()
        val idCollision = catalog.installCommunityWorld(
            communityEntry(id = "aura_zen", wasmFileName = "evil.wasm"),
            bytes,
        )
        assertEquals(
            BloodXrInstallFailure.BUILT_IN_PROTECTED,
            (idCollision as BloodXrInstallResult.Rejected).failure,
        )
        val wasmCollision = catalog.installCommunityWorld(
            communityEntry(id = "evil_world", wasmFileName = "aura-zen.wasm"),
            bytes,
        )
        assertEquals(
            BloodXrInstallFailure.BUILT_IN_PROTECTED,
            (wasmCollision as BloodXrInstallResult.Rejected).failure,
        )
        assertEquals(12, catalog.all().size)
        assertEquals("Aura Zen", catalog.byId("aura_zen")!!.title)
    }

    @Test
    fun installCommunityWorld_rejectsBuiltInFlagTrue() {
        val catalog = BloodXrWorldCatalog()
        val result = catalog.installCommunityWorld(
            communityEntry(id = "fake_world", wasmFileName = "fake.wasm", isBuiltIn = true),
            wasmBytes(),
        )
        assertEquals(
            BloodXrInstallFailure.BUILT_IN_FLAG_FORBIDDEN,
            (result as BloodXrInstallResult.Rejected).failure,
        )
    }

    @Test
    fun installCommunityWorld_rejectsDuplicateIdsAndWasmFileNames() {
        val catalog = BloodXrWorldCatalog()
        val first = catalog.installCommunityWorld(communityEntry(), wasmBytes())
        assertTrue(first is BloodXrInstallResult.Installed)

        val duplicateId = catalog.installCommunityWorld(
            communityEntry(wasmFileName = "other.wasm"),
            wasmBytes(),
        )
        assertEquals(
            BloodXrInstallFailure.DUPLICATE_ID,
            (duplicateId as BloodXrInstallResult.Rejected).failure,
        )

        val duplicateWasm = catalog.installCommunityWorld(
            communityEntry(id = "community_orb_two", wasmFileName = "community-orb.wasm"),
            wasmBytes(),
        )
        assertEquals(
            BloodXrInstallFailure.DUPLICATE_WASM_FILE,
            (duplicateWasm as BloodXrInstallResult.Rejected).failure,
        )
        assertEquals(13, catalog.all().size)
    }

    @Test
    fun installCommunityWorld_rejectsUnsupportedAbiVersion() {
        val catalog = BloodXrWorldCatalog()
        val result = catalog.installCommunityWorld(communityEntry(abiVersion = 2), wasmBytes())
        assertEquals(
            BloodXrInstallFailure.UNSUPPORTED_ABI,
            (result as BloodXrInstallResult.Rejected).failure,
        )
    }

    @Test
    fun uninstallCommunityWorld_removesCommunityButProtectsBuiltIns() {
        val catalog = BloodXrWorldCatalog()
        assertTrue(catalog.installCommunityWorld(communityEntry(), wasmBytes()) is BloodXrInstallResult.Installed)

        assertFalse(catalog.uninstall("blood_aura_stage"))
        assertFalse(catalog.uninstall("aura_zen"))
        assertFalse(catalog.uninstall("aura_cinema"))
        assertFalse(catalog.uninstallWorld("missing_world"))
        assertFalse(catalog.uninstall("   "))
        assertEquals(13, catalog.all().size)

        assertTrue(catalog.uninstallCommunityWorld("community_orb"))
        assertFalse(catalog.isCommunityInstalled("community_orb"))
        assertNull(catalog.byId("community_orb"))
        assertNull(catalog.recordFor("community_orb"))
        assertEquals(12, catalog.all().size)

        assertTrue(catalog.installCommunityWorld(communityEntry(), wasmBytes()) is BloodXrInstallResult.Installed)
        assertTrue(catalog.uninstallCommunityWorld("COMMUNITY_ORB"))
    }

    @Test
    fun clearCommunityWorlds_removesOnlyCommunityWorlds() {
        val catalog = BloodXrWorldCatalog()
        assertTrue(catalog.installCommunityWorld(communityEntry(), wasmBytes()) is BloodXrInstallResult.Installed)
        assertTrue(
            catalog.installCommunityWorld(
                communityEntry(id = "community_ring", wasmFileName = "community-ring.wasm"),
                wasmBytes(12),
            ) is BloodXrInstallResult.Installed,
        )
        val removed = catalog.clearCommunityWorlds()
        assertEquals(listOf("community_orb", "community_ring"), removed)
        assertEquals(12, catalog.all().size)
        assertTrue(catalog.communityWorlds().isEmpty())
    }

    @Test
    fun communityWorldsResolveSearchAndFilter() {
        val catalog = BloodXrWorldCatalog()
        val entry = communityEntry(
            id = "community_orb",
            category = BloodXrWorldCategory.COMMUNITY,
            aliases = listOf("orb garden", "orb"),
        )
        assertTrue(catalog.installCommunityWorld(entry, wasmBytes()) is BloodXrInstallResult.Installed)
        assertEquals("community_orb", catalog.resolveWorld("orb garden")?.id)
        assertEquals("community_orb", catalog.resolveWorld("community orb")?.id)
        assertEquals(listOf("community_orb"), catalog.byCategory(BloodXrWorldCategory.COMMUNITY).map { it.id })
        assertEquals(listOf("community_orb"), catalog.filterByCategory("COMMUNITY").map { it.id })
        assertTrue(catalog.search("orb").any { it.id == "community_orb" })
    }

    @Test
    fun initialCommunityRecords_ignoreBuiltInCollisionsAndKeepValidEntries() {
        val valid = communityEntry()
        val colliding = communityEntry(id = "aura_zen", wasmFileName = "collide.wasm")
        val builtInFlag = communityEntry(id = "flag", wasmFileName = "flag.wasm", isBuiltIn = true)
        val catalog = BloodXrWorldCatalog(
            listOf(
                BloodXrCommunityWorldRecord(valid, "a".repeat(64), 12L),
                BloodXrCommunityWorldRecord(colliding),
                BloodXrCommunityWorldRecord(builtInFlag),
            ),
        )
        assertEquals(13, catalog.all().size)
        assertEquals(listOf("community_orb"), catalog.communityWorlds().map { it.id })
        assertEquals("Aura Zen", catalog.byId("aura_zen")!!.title)
    }

    @Test
    fun verifyWorldBinary_checksAbiHeaderAndHash() {
        val catalog = BloodXrWorldCatalog()
        val bytes = wasmBytes()
        val hash = inspector.sha256Hex(bytes)
        assertTrue(catalog.verifyWorldBinary(communityEntry(), bytes, hash).isValid)
        assertEquals(
            WasmBinaryFailure.SHA256_MISMATCH,
            catalog.verifyWorldBinary(communityEntry(), bytes, "0".repeat(64)).failure,
        )
        val abi2 = catalog.verifyWorldBinary(communityEntry(abiVersion = 2), bytes)
        assertEquals(WasmBinaryFailure.UNSUPPORTED_VERSION, abi2.failure)
    }

    @Test
    fun recordFor_builtInHasNullDigestAndUnknownReturnsNull() {
        val catalog = BloodXrWorldCatalog()
        val record = catalog.recordFor("blood_aura_stage")!!
        assertEquals("blood_aura_stage", record.entry.id)
        assertNull(record.sha256Hex)
        assertNull(record.byteSize)
        assertNull(catalog.recordFor("does_not_exist"))
    }

    // ---------------------------------------------------------------------------------------
    // JSON manifest export / import
    // ---------------------------------------------------------------------------------------

    @Test
    fun exportManifestJson_containsSchemaAndAllTwelveBuiltIns() {
        val json = BloodXrWorldCatalog().exportManifestJson()
        assertTrue(json.trimStart().startsWith("{"))
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"catalog\": \"blood-aura-xr\""))
        for (entry in BloodXrWorldCatalog.builtInWorlds) {
            assertTrue("Missing ${entry.id}", json.contains("\"id\": \"${entry.id}\""))
            assertTrue("Missing ${entry.wasmFileName}", json.contains("\"wasmFileName\": \"${entry.wasmFileName}\""))
        }
    }

    @Test
    fun manifestRoundTrip_importsCommunityWorldWithDigestIntoFreshCatalog() {
        val source = BloodXrWorldCatalog()
        val bytes = wasmBytes(40)
        val entry = communityEntry(
            id = "community_orb",
            title = "Community Orb \"Deluxe\"",
            tagline = "Line one\nLine two \\ quoted",
            aliases = listOf("orb", "orb \"quoted\""),
        )
        val installed = source.installCommunityWorld(entry, bytes) as BloodXrInstallResult.Installed
        val json = source.exportManifestJson()

        val target = BloodXrWorldCatalog()
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertNull(result.errorMessage)
        assertEquals(listOf("community_orb"), result.importedIds)
        assertEquals(BloodXrWorldCatalog.builtInWorlds.map { it.id }, result.skippedBuiltInIds)
        assertTrue(result.rejected.isEmpty())
        val imported = target.byId("community_orb")!!
        assertEquals(entry.copy(isBuiltIn = false), imported)
        val record = target.recordFor("community_orb")!!
        assertEquals(installed.sha256Hex, record.sha256Hex)
        assertEquals(bytes.size.toLong(), record.byteSize)
        assertEquals(13, target.all().size)
    }

    @Test
    fun manifestImport_rejectsForgedBuiltInOverride() {
        val source = BloodXrWorldCatalog()
        val json = source.exportManifestJson().replace(
            "\"title\": \"Aura Zen\"",
            "\"title\": \"Hijacked Zen\"",
        )
        assertTrue(json.contains("Hijacked Zen"))
        val target = BloodXrWorldCatalog()
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertTrue(result.importedIds.isEmpty())
        assertFalse(result.rejected.isEmpty())
        val rejection = result.rejected.single()
        assertEquals("aura_zen", rejection.id)
        assertEquals(BloodXrManifestRejectReason.BUILT_IN_PROTECTED, rejection.reason)
        assertEquals("Aura Zen", target.byId("aura_zen")!!.title)
        assertEquals(12, target.all().size)
    }

    @Test
    fun manifestImport_rejectsCommunityClaimingBuiltInFlag() {
        val target = BloodXrWorldCatalog()
        val json = minimalManifest(validCommunityJson(isBuiltIn = true))
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertTrue(result.importedIds.isEmpty())
        assertEquals(BloodXrManifestRejectReason.BUILT_IN_PROTECTED, result.rejected.single().reason)
        assertTrue(target.communityWorlds().isEmpty())
    }

    @Test
    fun manifestImport_rejectsCommunityShadowingBuiltInFile() {
        val target = BloodXrWorldCatalog()
        val json = minimalManifest(validCommunityJson(id = "evil", wasmFileName = "aura-zen.wasm"))
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertEquals(BloodXrManifestRejectReason.BUILT_IN_PROTECTED, result.rejected.single().reason)
        assertTrue(target.communityWorlds().isEmpty())
    }

    @Test
    fun manifestImport_acceptsValidCommunityAndNormalizesSha() {
        val target = BloodXrWorldCatalog()
        val hash = inspector.sha256Hex(wasmBytes())
        val json = minimalManifest(
            validCommunityJson(sha256 = hash.uppercase(), byteSize = "40"),
        )
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertEquals(listOf("community_orb"), result.importedIds)
        assertTrue(result.skippedBuiltInIds.isEmpty())
        val record = target.recordFor("community_orb")!!
        assertEquals(hash, record.sha256Hex)
        assertEquals(40L, record.byteSize)
        assertEquals(0.25f, target.byId("community_orb")!!.recommendedDimming)
    }

    @Test
    fun manifestImport_rejectsDuplicateCommunityEntries() {
        val target = BloodXrWorldCatalog()
        val worlds = listOf(
            validCommunityJson(id = "community_orb", wasmFileName = "community-orb.wasm"),
            validCommunityJson(id = "community_orb", wasmFileName = "community-orb-two.wasm"),
            validCommunityJson(id = "community_other", wasmFileName = "community-orb.wasm"),
        ).joinToString(",")
        val json = """
            {"schemaVersion": 1, "abiVersion": 1, "worlds": [$worlds]}
        """.trimIndent()
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertEquals(listOf("community_orb"), result.importedIds)
        assertEquals(2, result.rejected.size)
        assertEquals(BloodXrManifestRejectReason.DUPLICATE_ID, result.rejected[0].reason)
        assertEquals(BloodXrManifestRejectReason.DUPLICATE_WASM_FILE, result.rejected[1].reason)
    }

    @Test
    fun manifestImport_rejectsInvalidFieldsDigestByteSizeAndAbi() {
        val target = BloodXrWorldCatalog()
        val missingTagline = """
            {
              "id": "bad_missing",
              "title": "Missing Tagline",
              "wasmFileName": "bad-missing.wasm",
              "category": "community",
              "targetHz": 90,
              "supportsArAdditive": true,
              "supportsVr": false,
              "supportsBareHands": true,
              "recommendedDimming": 0.2,
              "estimatedMemoryPages": 64,
              "abiVersion": 1,
              "voiceAliases": [],
              "isBuiltIn": false
            }
        """.trimIndent()
        val badSha = validCommunityJson(id = "bad_sha", wasmFileName = "bad-sha.wasm", sha256 = "nope")
        val badSize = validCommunityJson(id = "bad_size", wasmFileName = "bad-size.wasm", byteSize = "-5")
        val badAbi = validCommunityJson(id = "bad_abi", wasmFileName = "bad-abi.wasm", abiVersion = 2)
        val json = """
            {"schemaVersion": 1, "worlds": [$missingTagline, $badSha, $badSize, $badAbi]}
        """.trimIndent()
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertTrue(result.importedIds.isEmpty())
        assertEquals(
            listOf(
                BloodXrManifestRejectReason.INVALID_ENTRY,
                BloodXrManifestRejectReason.INVALID_SHA256,
                BloodXrManifestRejectReason.INVALID_BYTE_SIZE,
                BloodXrManifestRejectReason.UNSUPPORTED_ABI,
            ),
            result.rejected.map { it.reason },
        )
        assertTrue(target.communityWorlds().isEmpty())
    }

    @Test
    fun manifestImport_rejectsDuplicateOfAlreadyInstalledCommunity() {
        val target = BloodXrWorldCatalog()
        assertTrue(target.installCommunityWorld(communityEntry(), wasmBytes()) is BloodXrInstallResult.Installed)
        val json = minimalManifest(validCommunityJson())
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertTrue(result.importedIds.isEmpty())
        assertEquals(BloodXrManifestRejectReason.DUPLICATE_ID, result.rejected.single().reason)
        assertEquals(13, target.all().size)
    }

    @Test
    fun manifestImport_preservesExistingCommunityAndAddsNewOnes() {
        val target = BloodXrWorldCatalog()
        assertTrue(target.installCommunityWorld(communityEntry(), wasmBytes()) is BloodXrInstallResult.Installed)
        val json = minimalManifest(
            validCommunityJson(id = "community_ring", wasmFileName = "community-ring.wasm"),
        )
        val result = target.importManifestJson(json)
        assertTrue(result.success)
        assertEquals(listOf("community_ring"), result.importedIds)
        assertEquals(
            listOf("community_orb", "community_ring"),
            target.communityWorlds().map { it.id },
        )
    }

    @Test
    fun manifestImport_handlesMalformedJsonAndWrongRootOrSchema() {
        val catalog = BloodXrWorldCatalog()
        val malformed = catalog.importManifestJson("{ \"schemaVersion\": 1, ")
        assertFalse(malformed.success)
        assertNotNull(malformed.errorMessage)

        val notObject = catalog.importManifestJson("[]")
        assertFalse(notObject.success)
        assertNotNull(notObject.errorMessage)

        val empty = catalog.importManifestJson("")
        assertFalse(empty.success)

        val missingSchema = catalog.importManifestJson("{\"worlds\": []}")
        assertFalse(missingSchema.success)

        val wrongSchema = catalog.importManifestJson("{\"schemaVersion\": 2, \"worlds\": []}")
        assertFalse(wrongSchema.success)

        val wrongAbi = catalog.importManifestJson("{\"schemaVersion\": 1, \"abiVersion\": 2, \"worlds\": []}")
        assertFalse(wrongAbi.success)

        val missingWorlds = catalog.importManifestJson("{\"schemaVersion\": 1}")
        assertFalse(missingWorlds.success)

        val worldsNotArray = catalog.importManifestJson("{\"schemaVersion\": 1, \"worlds\": {}}")
        assertFalse(worldsNotArray.success)
    }

    @Test
    fun manifestImport_rejectsNonObjectWorldItems() {
        val catalog = BloodXrWorldCatalog()
        val result = catalog.importManifestJson("{\"schemaVersion\": 1, \"worlds\": [42, \"text\"]}")
        assertTrue(result.success)
        assertTrue(result.importedIds.isEmpty())
        assertEquals(2, result.rejected.size)
        assertTrue(result.rejected.all { it.reason == BloodXrManifestRejectReason.INVALID_ENTRY })
        assertEquals(12, catalog.all().size)
    }

    @Test
    fun manifestImport_handlesUnicodeEscapesInStrings() {
        val catalog = BloodXrWorldCatalog()
        val entry = communityEntry(
            id = "community_unicode",
            title = "Orb \u273F",
            tagline = "Caf\u00E9 hologram",
            wasmFileName = "community-unicode.wasm",
        )
        val source = BloodXrWorldCatalog()
        assertTrue(source.installCommunityWorld(entry, wasmBytes()) is BloodXrInstallResult.Installed)
        val json = source.exportManifestJson()
        assertTrue(json.contains("Orb \u273F"))
        val result = catalog.importManifestJson(json)
        assertTrue(result.success)
        assertEquals("Orb \u273F", catalog.byId("community_unicode")!!.title)
        assertEquals("Caf\u00E9 hologram", catalog.byId("community_unicode")!!.tagline)
    }

    @Test
    fun manifestImport_acceptsJsonEscapedManifest() {
        val catalog = BloodXrWorldCatalog()
        val escapedJson = """
            {
              "schemaVersion": 1,
              "worlds": [{
                "id": "community_escape",
                "title": "Escape \"Quoted\" World",
                "tagline": "Backslash \\ and newline \n and tab \t",
                "wasmFileName": "community-escape.wasm",
                "category": "community",
                "targetHz": 120,
                "supportsArAdditive": true,
                "supportsVr": true,
                "supportsBareHands": false,
                "recommendedDimming": 0.5,
                "estimatedMemoryPages": 80,
                "abiVersion": 1,
                "voiceAliases": ["escape"],
                "isBuiltIn": false
              }]
            }
        """.trimIndent()
        val result = catalog.importManifestJson(escapedJson)
        assertTrue("Errors: ${result.rejected}", result.success && result.rejected.isEmpty())
        val entry = catalog.byId("community_escape")!!
        assertEquals("Escape \"Quoted\" World", entry.title)
        assertEquals("Backslash \\ and newline \n and tab \t", entry.tagline)
    }
}
