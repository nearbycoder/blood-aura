package com.bloodaura.bloodxr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrWorldManifestV2Test {

    private val manifest = BloodXrWorldManifestV2

    private val expectedIds = listOf(
        "blood-aura",
        "aura-pulse",
        "aura-cinema",
        "aura-zen",
        "aura-solar",
        "aura-beats",
        "aura-whiteboard",
        "aura-tabletop",
        "aura-cyberdeck",
        "aura-earth",
        "aura-synth",
        "aura-studio3d",
    )

    // ---------------------------------------------------------------------------------------
    // Catalog contents
    // ---------------------------------------------------------------------------------------

    @Test
    fun manifest_declaresExactlyTwelveCompiledWorldsInOrder() {
        assertEquals(12, BloodXrWorldManifestV2.WORLD_COUNT)
        assertEquals(12, manifest.worlds.size)
        assertEquals(12, manifest.entries.size)
        assertEquals(12, manifest.all().size)
        assertEquals(expectedIds, manifest.worlds.map { it.id })
        assertEquals(expectedIds, manifest.worldIds)
    }

    @Test
    fun manifest_entriesHaveCompleteMetadata() {
        for (entry in manifest.worlds) {
            assertEquals("${entry.id}.wasm", entry.wasmFileName)
            assertEquals(entry.id, entry.wasmStem)
            assertTrue("Blank display name for ${entry.id}", entry.displayName.isNotBlank())
            assertEquals(entry.displayName, entry.title)
            assertTrue("Blank category for ${entry.id}", entry.category.isNotBlank())
            assertTrue("Bad Hz for ${entry.id}", entry.targetHz in setOf(90, 120))
            assertTrue("Bad dimming for ${entry.id}", entry.recommendedDimming in 0..5)
            assertTrue("No voice aliases for ${entry.id}", entry.voiceAliases.isNotEmpty())
            assertTrue(
                "Blank alias for ${entry.id}",
                entry.voiceAliases.none { it.isBlank() },
            )
            assertTrue("Additive void not verified for ${entry.id}", entry.additiveVoidVerified)
        }
    }

    @Test
    fun manifest_idsFilenamesAndDisplayNamesAreUnique() {
        val entries = manifest.worlds
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(entries.size, entries.map { it.wasmFileName.lowercase() }.toSet().size)
        assertEquals(entries.size, entries.map { it.displayName.lowercase() }.toSet().size)
    }

    @Test
    fun manifest_refreshRatesAndDimmingMatchSpecification() {
        val expectedHz = mapOf(
            "blood-aura" to 120,
            "aura-pulse" to 120,
            "aura-cinema" to 90,
            "aura-zen" to 90,
            "aura-solar" to 120,
            "aura-beats" to 120,
            "aura-whiteboard" to 120,
            "aura-tabletop" to 90,
            "aura-cyberdeck" to 120,
            "aura-earth" to 90,
            "aura-synth" to 120,
            "aura-studio3d" to 120,
        )
        for ((id, hz) in expectedHz) {
            assertEquals("Wrong Hz for $id", hz, manifest.byId(id)!!.targetHz)
        }
        assertEquals(5, manifest.byId("aura-cinema")!!.recommendedDimming)
        assertEquals(0, manifest.byId("aura-whiteboard")!!.recommendedDimming)
        assertEquals(0, manifest.byId("aura-studio3d")!!.recommendedDimming)
        assertTrue(manifest.byId("aura-tabletop")!!.multiplayerCapable)
        assertFalse(manifest.byId("aura-zen")!!.multiplayerCapable)
    }

    @Test
    fun manifest_lookupByIdAndWasmFileNameIsCaseInsensitive() {
        assertEquals("aura-earth", manifest.byId("AURA-EARTH")?.id)
        assertEquals("aura-earth", manifest.byId("aura-earth.wasm")?.id)
        assertEquals("aura-synth", manifest.byWasmFileName("aura-synth.wasm")?.id)
        assertEquals("aura-studio3d", manifest.byWasmFileName("AURA-STUDIO3D.WASM")?.id)
        assertNull(manifest.byId(""))
        assertNull(manifest.byId("   "))
        assertNull(manifest.byId("missing-world"))
        assertNull(manifest.byWasmFileName("missing.wasm"))
    }

    // ---------------------------------------------------------------------------------------
    // Voice alias / fuzzy resolution
    // ---------------------------------------------------------------------------------------

    @Test
    fun resolveWorld_handlesRequiredVoicePhrases() {
        assertEquals("aura-earth", manifest.resolveWorld("open earth globe")?.id)
        assertEquals("aura-synth", manifest.resolveWorld("launch modular synth")?.id)
        assertEquals("aura-studio3d", manifest.resolveWorld("voxel sculptor")?.id)
    }

    @Test
    fun resolveWorld_handlesAllOriginalWorldAliases() {
        val cases = mapOf(
            "blood aura" to "blood-aura",
            "spatial os" to "blood-aura",
            "stage" to "blood-aura",
            "pulse" to "aura-pulse",
            "arcade action" to "aura-pulse",
            "rail shooter" to "aura-pulse",
            "imax" to "aura-cinema",
            "movie night" to "aura-cinema",
            "zen garden" to "aura-zen",
            "meditation" to "aura-zen",
            "solar system" to "aura-solar",
            "orrery" to "aura-solar",
            "beat grid" to "aura-beats",
            "drum machine" to "aura-beats",
            "air sculpting" to "aura-whiteboard",
            "whiteboard" to "aura-whiteboard",
            "holographic chess" to "aura-tabletop",
            "board games" to "aura-tabletop",
            "cyber deck" to "aura-cyberdeck",
            "telemetry" to "aura-cyberdeck",
            "earth globe" to "aura-earth",
            "globe" to "aura-earth",
            "modular synth" to "aura-synth",
            "synthesizer" to "aura-synth",
            "studio 3d" to "aura-studio3d",
            "voxel cad" to "aura-studio3d",
        )
        for ((query, expectedId) in cases) {
            assertEquals("Query '$query'", expectedId, manifest.resolveWorld(query)?.id)
        }
    }

    @Test
    fun resolveWorld_isCasePunctuationAndCommandPrefixInsensitive() {
        assertEquals("aura-zen", manifest.resolveWorld("  ZEN, GARDEN!  ")?.id)
        assertEquals("aura-solar", manifest.resolveWorld("AURA-SOLAR")?.id)
        assertEquals("aura-cyberdeck", manifest.resolveWorld("Cyber-Deck")?.id)
        assertEquals("aura-cinema", manifest.resolveWorld("Please open the cinema world")?.id)
        assertEquals("aura-tabletop", manifest.resolveWorld("start holographic chess")?.id)
        assertEquals("aura-studio3d", manifest.resolveWorld("show me the voxel sculptor")?.id)
        assertEquals("aura-earth", manifest.resolveWorld("launch the earth globe")?.id)
    }

    @Test
    fun resolveWorld_handlesSmallTyposFuzzily() {
        assertEquals("aura-cyberdeck", manifest.resolveWorld("cybrdeck")?.id)
        assertEquals("aura-cinema", manifest.resolveWorld("cinem")?.id)
        assertEquals("aura-zen", manifest.resolveWorld("meditaton")?.id)
        assertEquals("aura-solar", manifest.resolveWorld("solar systm")?.id)
        assertEquals("aura-studio3d", manifest.resolveWorld("voxel sculpter")?.id)
        assertEquals("aura-earth", manifest.resolveWorld("earth glob")?.id)
    }

    @Test
    fun resolveWorld_returnsNullForBlankAndUnrelatedQueries() {
        assertNull(manifest.resolveWorld(""))
        assertNull(manifest.resolveWorld("   "))
        assertNull(manifest.resolveWorld("quantum banana flamenco"))
        assertNull(manifest.resolveWorld("xyzzyqwerty"))
        assertTrue(manifest.searchWorlds("  ").isEmpty())
        assertTrue(manifest.search("").isEmpty())
    }

    @Test
    fun searchWorlds_ranksExactAliasFirst() {
        val results = manifest.searchWorlds("modular synth")
        assertTrue(results.isNotEmpty())
        assertEquals("aura-synth", results.first().id)
        assertEquals("aura-earth", manifest.search("globe").first().id)
    }

    // ---------------------------------------------------------------------------------------
    // Category and refresh-rate filters
    // ---------------------------------------------------------------------------------------

    @Test
    fun filterByCategory_groupsTheTwelveWorlds() {
        assertEquals(
            listOf("aura-solar", "aura-earth"),
            manifest.filterByCategory("education").map { it.id },
        )
        assertEquals(
            listOf("aura-beats", "aura-synth"),
            manifest.filterByCategory("MUSIC").map { it.id },
        )
        assertEquals(
            listOf("aura-whiteboard", "aura-studio3d"),
            manifest.byCategory("productivity").map { it.id },
        )
        assertEquals(listOf("blood-aura"), manifest.filterByCategory("spatial_os").map { it.id })
        assertEquals(listOf("aura-pulse"), manifest.filterByCategory("arcade_action").map { it.id })
        assertEquals(listOf("aura-cinema"), manifest.filterByCategory("cinema").map { it.id })
        assertEquals(listOf("aura-zen"), manifest.filterByCategory("meditation").map { it.id })
        assertEquals(listOf("aura-tabletop"), manifest.filterByCategory("tabletop").map { it.id })
        assertEquals(listOf("aura-cyberdeck"), manifest.filterByCategory("telemetry").map { it.id })
        assertTrue(manifest.filterByCategory("bogus").isEmpty())
        assertTrue(manifest.filterByCategory("  ").isEmpty())
    }

    @Test
    fun filter120Hz_returnsOnlyFastTierWorlds() {
        val fast = manifest.filter120Hz()
        assertEquals(
            listOf(
                "blood-aura",
                "aura-pulse",
                "aura-solar",
                "aura-beats",
                "aura-whiteboard",
                "aura-cyberdeck",
                "aura-synth",
                "aura-studio3d",
            ),
            fast.map { it.id },
        )
        assertTrue(fast.all { it.targetHz == 120 })
        assertEquals(fast, manifest.worldsAt120Hz())
        assertEquals(fast, manifest.at120Hz())
        assertEquals(
            listOf("aura-cinema", "aura-zen", "aura-tabletop", "aura-earth"),
            manifest.filterByRefreshRate(90).map { it.id },
        )
        assertTrue(manifest.filterByRefreshRate(60).isEmpty())
    }

    // ---------------------------------------------------------------------------------------
    // JSON export / parse
    // ---------------------------------------------------------------------------------------

    @Test
    fun exportManifestJson_containsSchemaAndAllWorlds() {
        val json = manifest.exportManifestJson()
        assertTrue(json.trimStart().startsWith("{"))
        assertTrue(json.contains("\"schemaVersion\": 2"))
        assertTrue(json.contains("\"catalog\": \"blood-aura-xr\""))
        assertTrue(json.contains("\"worldCount\": 12"))
        for (entry in manifest.worlds) {
            assertTrue("Missing id ${entry.id}", json.contains("\"id\": \"${entry.id}\""))
            assertTrue("Missing wasm ${entry.wasmFileName}", json.contains("\"wasmFileName\": \"${entry.wasmFileName}\""))
            assertTrue(json.contains("\"displayName\": \"${entry.displayName}\""))
            assertTrue(json.contains("\"additiveVoidVerified\": true"))
        }
        val compact = manifest.exportManifestJson(pretty = false)
        assertFalse(compact.contains("\n"))
    }

    @Test
    fun manifestJson_roundTripsAllTwelveWorlds() {
        val parsed = manifest.parseManifestJson(manifest.exportManifestJson())
        assertEquals(12, parsed.size)
        assertEquals(manifest.worlds, parsed)
        for ((original, decoded) in manifest.worlds.zip(parsed)) {
            assertEquals(original.id, decoded.id)
            assertEquals(original.wasmFileName, decoded.wasmFileName)
            assertEquals(original.displayName, decoded.displayName)
            assertEquals(original.category, decoded.category)
            assertEquals(original.targetHz, decoded.targetHz)
            assertEquals(original.recommendedDimming, decoded.recommendedDimming)
            assertEquals(original.voiceAliases, decoded.voiceAliases)
            assertEquals(original.multiplayerCapable, decoded.multiplayerCapable)
            assertTrue(decoded.additiveVoidVerified)
        }
    }

    @Test
    fun parseManifestJson_acceptsBareWorldsArray() {
        val json = manifest.exportManifestJson(pretty = false)
        val worldsArray = Json.parseToJsonElement(json).jsonObject["worlds"]
        assertNotNull(worldsArray)
        assertEquals(manifest.worlds, manifest.parseManifestJson(worldsArray.toString()))
    }

    @Test
    fun parseManifestJson_preservesEscapedAndUnicodeValues() {
        val entry = WorldManifestEntryV2(
            id = "custom-world",
            wasmFileName = "custom-world.wasm",
            displayName = "Custom \"Quoted\" Orb \u273F",
            category = "community",
            targetHz = 120,
            recommendedDimming = 4,
            voiceAliases = listOf("orb", "orb \"quoted\"", "Caf\u00E9"),
            multiplayerCapable = true,
            additiveVoidVerified = true,
        )
        val json = """[${entryAsJson(entry)}]"""
        val parsed = manifest.parseManifestJson(json)
        assertEquals(listOf(entry), parsed)
    }

    private fun entryAsJson(entry: WorldManifestEntryV2): String {
        fun quote(value: String): String = buildString {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    else -> append(ch)
                }
            }
            append('"')
        }
        val aliases = entry.voiceAliases.joinToString(",") { quote(it) }
        return """
            {
              "id": ${quote(entry.id)},
              "wasmFileName": ${quote(entry.wasmFileName)},
              "displayName": ${quote(entry.displayName)},
              "category": ${quote(entry.category)},
              "targetHz": ${entry.targetHz},
              "recommendedDimming": ${entry.recommendedDimming},
              "voiceAliases": [$aliases],
              "multiplayerCapable": ${entry.multiplayerCapable},
              "additiveVoidVerified": ${entry.additiveVoidVerified}
            }
        """.trimIndent()
    }

    @Test
    fun parseManifestJson_rejectsMalformedJsonAndUnsupportedVersions() {
        assertThrows(IllegalArgumentException::class.java) { manifest.parseManifestJson("{") }
        assertThrows(IllegalArgumentException::class.java) { manifest.parseManifestJson("") }
        assertThrows(IllegalArgumentException::class.java) { manifest.parseManifestJson("\"text\"") }
        assertThrows(IllegalArgumentException::class.java) {
            manifest.parseManifestJson("{\"schemaVersion\": 2}")
        }
        val wrongVersion = manifest.exportManifestJson(pretty = false)
            .replace("\"schemaVersion\":2", "\"schemaVersion\":1")
        assertTrue(wrongVersion.contains("\"schemaVersion\":1"))
        assertThrows(IllegalArgumentException::class.java) {
            manifest.parseManifestJson(wrongVersion)
        }
    }

    @Test
    fun parseManifestJson_rejectsInvalidEntries() {
        val missingField = """[{"id":"x","wasmFileName":"x.wasm","displayName":"X"}]"""
        assertThrows(IllegalArgumentException::class.java) {
            manifest.parseManifestJson(missingField)
        }
        val notObject = """[42]"""
        assertThrows(IllegalArgumentException::class.java) {
            manifest.parseManifestJson(notObject)
        }
        val badHz = """[{
            "id":"x","wasmFileName":"x.wasm","displayName":"X","category":"music",
            "targetHz":60,"recommendedDimming":1,"voiceAliases":[],
            "multiplayerCapable":false,"additiveVoidVerified":true
        }]"""
        assertThrows(IllegalArgumentException::class.java) {
            manifest.parseManifestJson(badHz)
        }
        val badDimming = """[{
            "id":"x","wasmFileName":"x.wasm","displayName":"X","category":"music",
            "targetHz":90,"recommendedDimming":6,"voiceAliases":[],
            "multiplayerCapable":false,"additiveVoidVerified":true
        }]"""
        assertThrows(IllegalArgumentException::class.java) {
            manifest.parseManifestJson(badDimming)
        }
        val aliasNotString = """[{
            "id":"x","wasmFileName":"x.wasm","displayName":"X","category":"music",
            "targetHz":90,"recommendedDimming":1,"voiceAliases":[1],
            "multiplayerCapable":false,"additiveVoidVerified":true
        }]"""
        assertThrows(IllegalArgumentException::class.java) {
            manifest.parseManifestJson(aliasNotString)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Entry validation
    // ---------------------------------------------------------------------------------------

    @Test
    fun entryValidation_rejectsMalformedMetadata() {
        val base = manifest.worlds.first()
        assertThrows(IllegalArgumentException::class.java) { base.copy(id = "Bad Upper") }
        assertThrows(IllegalArgumentException::class.java) { base.copy(wasmFileName = "../evil.wasm") }
        assertThrows(IllegalArgumentException::class.java) { base.copy(wasmFileName = "evil.txt") }
        assertThrows(IllegalArgumentException::class.java) { base.copy(displayName = "  ") }
        assertThrows(IllegalArgumentException::class.java) { base.copy(category = "") }
        assertThrows(IllegalArgumentException::class.java) { base.copy(targetHz = 60) }
        assertThrows(IllegalArgumentException::class.java) { base.copy(targetHz = 72) }
        assertThrows(IllegalArgumentException::class.java) { base.copy(recommendedDimming = -1) }
        assertThrows(IllegalArgumentException::class.java) { base.copy(recommendedDimming = 6) }
        assertThrows(IllegalArgumentException::class.java) { base.copy(voiceAliases = listOf(" ")) }
    }
}
