package com.bloodaura.voice.nlu

import com.bloodaura.core.protocol.AuraCommandCatalog
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceShortcutAliasStoreTest {

    private fun store(
        seedDefaults: Boolean = false,
        fuzzyMaxEdits: Int = VoiceShortcutAliasStore.DEFAULT_FUZZY_MAX_EDITS,
        fuzzyMinSimilarity: Float = VoiceShortcutAliasStore.DEFAULT_FUZZY_MIN_SIMILARITY,
        reservedWakePhrases: List<String> = VoiceShortcutAliasStore.DEFAULT_RESERVED_WAKE_PHRASES,
        clock: () -> Long = { 1_000L },
        idGenerator: () -> String = sequentialIds(),
    ): VoiceShortcutAliasStore = VoiceShortcutAliasStore(
        fuzzyMaxEdits = fuzzyMaxEdits,
        fuzzyMinSimilarity = fuzzyMinSimilarity,
        reservedWakePhrases = reservedWakePhrases,
        seedDefaults = seedDefaults,
        clock = clock,
        idGenerator = idGenerator,
    )

    private fun sequentialIds(): () -> String {
        var counter = 0
        return { "id${++counter}" }
    }

    private fun dim(level: Int) = SetElectrochromicDimmingCommand(level = level)

    private fun sixCommands() = listOf(
        SwitchModeCommand(AuraMode.FOCUS_POD),
        dim(2),
        SetDisplayBrightnessCommand(percent = 50),
        SetRefreshRateCommand(hz = 90),
        MediaControlCommand(action = MediaAction.PAUSE),
        ListOpenWindowsCommand,
    )

    private fun sevenCommands() = sixCommands() + RecenterSpaceCommand()

    // ── Pre-seeded everyday shortcuts ────────────────────────────────────────

    @Test
    fun seededStoreExposesSixEverydayShortcutsUsingCanonicalCommands() {
        val store = store(seedDefaults = true)
        val aliases = store.aliases

        assertEquals(6, store.size)
        assertEquals(VoiceShortcutAliasStore.DEFAULT_SEEDED_SHORTCUT_IDS, aliases.map { it.id })
        assertEquals(
            listOf(
                "movie night",
                "coding bridge",
                "flight sleep",
                "morning brief",
                "party mode",
                "game on",
            ),
            aliases.map { it.phrase },
        )
        assertEquals(6, aliases.map { VoiceShortcutAliasStore.normalizePhrase(it.phrase) }.toSet().size)
        assertTrue(aliases.all { it.builtIn })
        assertTrue(aliases.all { it.commands.isNotEmpty() })
        assertTrue(aliases.all { it.commands.size <= 6 })
        assertTrue(aliases.all { it.spokenConfirmation.isNotBlank() })
        aliases.forEach { alias ->
            assertTrue(alias.commands.all { VoiceShortcutAliasStore.isCanonicalCommandName(it.name) })
            assertFalse(store.wouldCollideWithWakeWord(alias.phrase))
        }
        assertNotNull(store.findByPhrase("movie night"))
        assertNotNull(store.findByPhrase("Coding Bridge!"))
        assertNotNull(store.findByPhrase("flight sleep"))
    }

    // ── Creation and command validation ──────────────────────────────────────

    @Test
    fun createAliasPreservesOrderedCommandsUpToSixSteps() {
        val store = store()
        val commands = sixCommands()
        val alias = store.createAlias(
            phrase = "  launch cockpit  ",
            commands = commands,
            id = "cockpit",
        )

        assertEquals("cockpit", alias.id)
        assertEquals("launch cockpit", alias.phrase)
        assertEquals(commands, alias.commands)
        assertEquals(
            listOf(
                "switch_mode",
                "set_electrochromic_dimming",
                "set_display_brightness",
                "set_refresh_rate",
                "media_control",
                "list_open_windows",
            ),
            alias.commands.map { it.name },
        )
        assertEquals("Running launch cockpit.", alias.spokenConfirmation)
        assertEquals(0, alias.usageCount)
        assertNull(alias.lastUsedAtMs)
        assertFalse(alias.builtIn)
        assertEquals(1, store.size)
        assertEquals(alias, store.getAlias("cockpit"))
    }

    @Test
    fun createAliasRejectsEmptySequencesAndMoreThanSixCommands() {
        val store = store()

        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("empty sequence", emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("too many steps", sevenCommands())
        }
        assertEquals(0, store.size)
        assertEquals(6, VoiceShortcutAliasStore.MAX_COMMANDS_PER_SHORTCUT)
    }

    @Test
    fun createAliasRejectsBlankPhrasesAndOverlongPhrases() {
        val store = store()

        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("   ", listOf(dim(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("!!!", listOf(dim(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("a", listOf(dim(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("x".repeat(VoiceShortcutAliasStore.MAX_PHRASE_LENGTH + 1), listOf(dim(1)))
        }
        assertEquals(0, store.size)
    }

    @Test
    fun createAliasRejectsDuplicatePhraseAfterNormalizationAndDuplicateIds() {
        val store = store()
        store.createAlias("Launch Music", listOf(dim(1)), id = "launch")

        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("  launch   music!! ", listOf(dim(2)), id = "other")
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("different phrase", listOf(dim(2)), id = "launch")
        }
        assertEquals(1, store.size)

        val seeded = store(seedDefaults = true)
        assertThrows(IllegalArgumentException::class.java) {
            seeded.createAlias("Movie Night", listOf(dim(3)), id = "custom-movie")
        }
    }

    @Test
    fun canonicalCommandValidationExposesAll24ProtocolCommands() {
        val names = VoiceShortcutAliasStore.CANONICAL_COMMAND_NAMES
        assertEquals(24, names.size)
        assertEquals(24, names.toSet().size)
        assertEquals(AuraCommandCatalog.NAMES, names)
        names.forEach { name ->
            assertTrue("'$name' should be canonical", VoiceShortcutAliasStore.isCanonicalCommandName(name))
        }
        assertFalse(VoiceShortcutAliasStore.isCanonicalCommandName("teleport_user"))
        assertFalse(VoiceShortcutAliasStore.isCanonicalCommandName("open_panel"))
        assertFalse(VoiceShortcutAliasStore.isCanonicalCommandName(""))
    }

    // ── Reserved wake-word collision guard ───────────────────────────────────

    @Test
    fun wakeWordCollisionsAreRejectedButInnocentNearbyWordsAreAllowed() {
        val store = store()

        listOf(
            "aura",
            "AURA!",
            "hey aura",
            "Hey, Aura?",
            "hey blood aura",
            "ok aura please",
            "blood aura movie night",
            "hey auras",
        ).forEach { phrase ->
            assertThrows(
                "Expected wake collision guard to reject '$phrase'",
                IllegalArgumentException::class.java,
            ) {
                store.createAlias(phrase, listOf(dim(1)))
            }
        }
        assertEquals(0, store.size)

        assertTrue(store.wouldCollideWithWakeWord("Hey Aura"))
        assertTrue(store.wouldCollideWithWakeWord("ok aura"))
        assertFalse(store.wouldCollideWithWakeWord("movie night"))
        assertFalse(store.wouldCollideWithWakeWord("aurora night"))

        val aurora = store.createAlias("aurora night", listOf(dim(1)))
        assertEquals("aurora night", aurora.phrase)
    }

    @Test
    fun wakeWordReservedListIsConfigurable() {
        val store = store(reservedWakePhrases = listOf("Computer"))

        assertTrue(store.wouldCollideWithWakeWord("hey computer"))
        assertThrows(IllegalArgumentException::class.java) {
            store.createAlias("Hey Computer!", listOf(dim(1)))
        }

        // The default "aura" list was replaced, so this phrase is now allowed.
        val allowed = store.createAlias("hey aura", listOf(dim(1)))
        assertEquals("hey aura", allowed.phrase)
        assertEquals(1, store.size)
    }

    // ── Normalized exact matching ────────────────────────────────────────────

    @Test
    fun normalizedExactMatchingFoldsCasePunctuationAndWhitespace() {
        val store = store()
        val alias = store.createAlias("movie night", listOf(dim(5)), id = "movie")

        val match = store.match("  MOVIE   NIGHT!!! ")
        assertNotNull(match)
        assertEquals(alias.id, match!!.alias.id)
        assertEquals("movie night", match.matchedPhrase)
        assertEquals(ShortcutMatchKind.EXACT, match.kind)
        assertEquals(0, match.editDistance)
        assertEquals(1.0, match.score, 0.0001)

        assertEquals(alias, store.findByPhrase("Movie-Night"))
        assertEquals(alias, store.resolve("movie night"))
        assertNull(store.match("quantum tax return"))
        assertNull(store.match("   "))
    }

    // ── Fuzzy / Levenshtein matching ─────────────────────────────────────────

    @Test
    fun fuzzyMatchingSupportsConfigurableOneAndTwoEditTolerance() {
        val twoEditStore = store(fuzzyMaxEdits = 2)
        twoEditStore.createAlias("movie night", listOf(dim(5)), id = "movie")
        twoEditStore.createAlias("coding bridge", listOf(dim(2)), id = "code")
        twoEditStore.createAlias("flight sleep", listOf(dim(5)), id = "flight")

        val oneEdit = twoEditStore.match("movie nigh")!!
        assertEquals("movie", oneEdit.alias.id)
        assertEquals(ShortcutMatchKind.FUZZY, oneEdit.kind)
        assertEquals(1, oneEdit.editDistance)

        val twoEdit = twoEditStore.match("movi nigh")!!
        assertEquals("movie", twoEdit.alias.id)
        assertEquals(ShortcutMatchKind.FUZZY, twoEdit.kind)
        assertEquals(2, twoEdit.editDistance)

        val flightNoisy = twoEditStore.match("fligt slep")!!
        assertEquals("flight", flightNoisy.alias.id)
        assertEquals(2, flightNoisy.editDistance)

        // Per-call threshold override tightens tolerance to one edit.
        assertNull(twoEditStore.match("movi nigh", maxEdits = 1))
        assertNotNull(twoEditStore.match("movie nigh", maxEdits = 1))
    }

    @Test
    fun fuzzyMatchingCanBeDisabledOrTightenedBySimilarity() {
        val exactOnly = store(fuzzyMaxEdits = 0)
        exactOnly.createAlias("movie night", listOf(dim(5)), id = "movie")
        assertNotNull(exactOnly.match("Movie Night!"))
        assertNull(exactOnly.match("movie nigh"))

        val oneEditStore = store(fuzzyMaxEdits = 1)
        oneEditStore.createAlias("movie night", listOf(dim(5)), id = "movie")
        assertNull(oneEditStore.match("movi nigh"))
        assertNotNull(oneEditStore.match("movie nigh"))

        val strictSimilarity = store(fuzzyMaxEdits = 2, fuzzyMinSimilarity = 0.95f)
        strictSimilarity.createAlias("movie night", listOf(dim(5)), id = "movie")
        assertNull(strictSimilarity.match("movie nigh"))
        assertNotNull(strictSimilarity.match("movie night"))

        // Per-call override enables fuzzy matching on an exact-only store.
        val override = exactOnly.match("movi nigh", maxEdits = 2, minSimilarity = 0.6f)
        assertNotNull(override)
        assertEquals(2, override!!.editDistance)
    }

    @Test
    fun matchAllOrdersExactBeforeFuzzyAndUsageBreaksFuzzyTies() {
        val store = store()
        store.createAlias("code mode", listOf(dim(1)), id = "base")
        store.createAlias("code modem", listOf(dim(2)), id = "longer")

        val matches = store.matchAll("code mode")
        assertEquals(2, matches.size)
        assertEquals(ShortcutMatchKind.EXACT, matches[0].kind)
        assertEquals("base", matches[0].alias.id)
        assertEquals(ShortcutMatchKind.FUZZY, matches[1].kind)
        assertEquals("longer", matches[1].alias.id)
        assertEquals(1, matches[1].editDistance)

        // Equal-distance ties fall back to usage frequency.
        val tieStore = store()
        tieStore.createAlias("cat nap", listOf(dim(1)), id = "nap")
        tieStore.createAlias("cat nip", listOf(dim(2)), id = "nip")
        assertEquals("nap", tieStore.match("cat nep")!!.alias.id)
        assertNotNull(tieStore.recordUsage("nip"))
        assertEquals("nip", tieStore.match("cat nep")!!.alias.id)
    }

    // ── Usage frequency counter ──────────────────────────────────────────────

    @Test
    fun usageFrequencyTracksResolutionsAndSortsMostUsed() {
        var now = 100L
        val store = store(clock = { now })
        store.createAlias("dim lights", listOf(dim(4)), id = "dim")
        store.createAlias("open map", listOf(OpenAppCommand(target = "maps")), id = "map")

        now = 110L
        assertEquals(1, store.recordUsage("dim")!!.usageCount)
        assertEquals(110L, store.getAlias("dim")!!.lastUsedAtMs)
        now = 120L
        assertEquals(2, store.recordUsage("dim")!!.usageCount)
        now = 130L
        assertEquals(1, store.match("open map", recordUsage = true)!!.alias.usageCount)
        now = 140L
        assertEquals(3, store.resolveAndRecordUsage("DIM LIGHTS!")!!.alias.usageCount)
        assertEquals(3, store.usageCount("dim"))
        assertEquals(1, store.usageCount("map"))

        // Plain match/resolve lookups do not mutate counters.
        assertNotNull(store.match("dim lights"))
        assertNotNull(store.resolve("open map"))
        assertEquals(3, store.usageCount("dim"))
        assertEquals(1, store.usageCount("map"))

        assertNull(store.resolveAndRecordUsage("completely unknown phrase"))
        assertNull(store.recordUsage("missing-id"))
        assertEquals(0, store.usageCount("missing-id"))

        assertEquals(listOf("dim", "map"), store.mostUsed().map { it.id })
        assertEquals(listOf("dim"), store.mostUsed(1).map { it.id })
        assertTrue(store.mostUsed(0).isEmpty())

        store.resetUsageCounts()
        assertEquals(0, store.usageCount("dim"))
        assertNull(store.getAlias("dim")!!.lastUsedAtMs)
        assertTrue(store.mostUsed().isEmpty())
    }

    // ── CRUD, upsert and defaults ────────────────────────────────────────────

    @Test
    fun updateUpsertAndRemoveMaintainValidationAndUsage() {
        val store = store()
        store.createAlias("work setup", listOf(dim(1)), id = "work")
        store.recordUsage("work")
        store.recordUsage("work")

        val updated = store.updateAlias(
            id = "work",
            phrase = "deep work",
            commands = listOf(dim(4), RecenterSpaceCommand()),
        )
        assertEquals("deep work", updated.phrase)
        assertEquals(2, updated.usageCount)
        assertEquals("Running deep work.", updated.spokenConfirmation)
        assertEquals(listOf("set_electrochromic_dimming", "recenter_space"), updated.commands.map { it.name })

        store.createAlias("other thing", listOf(dim(2)), id = "other")
        assertThrows(IllegalArgumentException::class.java) {
            store.updateAlias("work", "OTHER THING!", listOf(dim(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.updateAlias("missing", "new phrase", listOf(dim(1)))
        }

        val upsertedExisting = store.upsertAlias(
            VoiceShortcutAlias(
                id = "other",
                phrase = "even other thing",
                commands = listOf(RecenterSpaceCommand()),
                spokenConfirmation = "Recentered.",
            ),
        )
        assertEquals("even other thing", upsertedExisting.phrase)
        assertEquals("Recentered.", upsertedExisting.spokenConfirmation)

        val upsertedNew = store.upsertAlias(
            VoiceShortcutAlias(
                id = "",
                phrase = "brand new phrase",
                commands = listOf(RecenterSpaceCommand()),
            ),
        )
        assertTrue(upsertedNew.id.startsWith("shortcut-brand-new-phrase-"))
        assertEquals(3, store.size)
        assertThrows(IllegalArgumentException::class.java) {
            store.upsertAlias(
                VoiceShortcutAlias(
                    id = "new-conflict",
                    phrase = "deep work",
                    commands = listOf(RecenterSpaceCommand()),
                ),
            )
        }

        assertTrue(store.removeAlias("work"))
        assertFalse(store.removeAlias("work"))
        assertNull(store.getAlias("work"))
        assertEquals(2, store.size)
    }

    @Test
    fun resetAndRestoreDefaultsManageSeededShortcuts() {
        val store = store(seedDefaults = true)
        store.removeAlias(VoiceShortcutAliasStore.DEFAULT_MOVIE_NIGHT_ID)
        store.createAlias("custom phrase", listOf(dim(1)), id = "custom")
        assertEquals(6, store.size)

        val restored = store.restoreDefaultAliases()
        assertEquals(listOf(VoiceShortcutAliasStore.DEFAULT_MOVIE_NIGHT_ID), restored.map { it.id })
        assertEquals(7, store.size)
        assertTrue(store.restoreDefaultAliases().isEmpty())

        store.resetToDefaults()
        assertEquals(VoiceShortcutAliasStore.DEFAULT_SEEDED_SHORTCUT_IDS, store.aliases.map { it.id })
        assertTrue(store.aliases.all { it.builtIn })
        assertNull(store.getAlias("custom"))

        store.clearAliases()
        assertEquals(0, store.size)
    }

    // ── JSON export / import ─────────────────────────────────────────────────

    @Test
    fun jsonExportAndImportRoundTripPreservesAliasesAndUsage() {
        var now = 5_000L
        val original = store(seedDefaults = true, clock = { now })
        original.recordUsage(VoiceShortcutAliasStore.DEFAULT_MOVIE_NIGHT_ID)
        original.recordUsage(VoiceShortcutAliasStore.DEFAULT_MOVIE_NIGHT_ID)
        now = 6_000L
        original.createAlias(
            phrase = "dim theater",
            commands = listOf(SwitchModeCommand(AuraMode.IMAX_CINEMA), dim(5)),
            spokenConfirmation = "Theater dimmed.",
            id = "dim-theater",
        )
        original.recordUsage("dim-theater")

        val exported = original.exportJson(includeBuiltIns = true, pretty = true)
        assertTrue(exported.contains("\"version\": 1"))
        assertTrue(exported.contains("\"movie night\""))
        assertTrue(exported.contains("\"set_electrochromic_dimming\""))
        assertTrue(exported.contains("\"open_app\""))
        assertTrue(exported.contains("\"usageCount\": 2"))

        val restored = store(seedDefaults = false, idGenerator = sequentialIds())
        val result = restored.importJson(exported, replaceExisting = true)
        assertNull(result.error)
        assertTrue(result.rejected.isEmpty())
        assertEquals(7, result.imported.size)
        assertEquals(original.aliases, restored.aliases)
        assertEquals(2, restored.usageCount(VoiceShortcutAliasStore.DEFAULT_MOVIE_NIGHT_ID))
        assertEquals(1, restored.usageCount("dim-theater"))
        assertEquals(6_000L, restored.getAlias("dim-theater")!!.lastUsedAtMs)
        assertEquals("Theater dimmed.", restored.getAlias("dim-theater")!!.spokenConfirmation)
    }

    @Test
    fun exportCanExcludeBuiltInsAndImportSupportsArraysAndSingleObjects() {
        val original = store(seedDefaults = true)
        original.createAlias("dim theater", listOf(dim(5)), id = "dim-theater")

        val customOnly = original.exportJson(includeBuiltIns = false)
        assertFalse(customOnly.contains("\"movie night\""))
        assertTrue(customOnly.contains("\"dim theater\""))

        val restored = store(seedDefaults = false)
        val result = restored.importJson(customOnly, replaceExisting = true)
        assertNull(result.error)
        assertEquals(1, restored.size)
        assertEquals("dim-theater", restored.aliases.single().id)

        val arrayJson = """
            [
              {
                "id": "array-one",
                "phrase": "array alias",
                "commands": [
                  {"name": "recenter_space", "parameters": {}}
                ]
              }
            ]
        """.trimIndent()
        assertEquals(1, store(seedDefaults = false).importJson(arrayJson).imported.size)

        val singleJson = """
            {
              "id": "single-one",
              "phrase": "single alias",
              "commands": [
                {"name": "list_open_windows", "parameters": {}}
              ]
            }
        """.trimIndent()
        val singleResult = store(seedDefaults = false).importJson(singleJson)
        assertEquals(1, singleResult.imported.size)
        assertEquals("single alias", singleResult.imported.single().phrase)
    }

    @Test
    fun jsonImportValidatesCanonicalCommandsLimitsWakeWordsAndDuplicates() {
        val repeatedCommands = (1..7).joinToString(",") {
            """{"name":"set_electrochromic_dimming","parameters":{"level":$it}}"""
        }
        val doc = """
            {
              "version": 1,
              "aliases": [
                {
                  "id": "dim",
                  "phrase": "dim lights",
                  "commands": [
                    {"name": "set_electrochromic_dimming", "parameters": {"level": 4}}
                  ]
                },
                {
                  "id": "bad-command",
                  "phrase": "warp space",
                  "commands": [
                    {"name": "teleport_user", "parameters": {}}
                  ]
                },
                {
                  "id": "too-many",
                  "phrase": "too many steps",
                  "commands": [$repeatedCommands]
                },
                {
                  "id": "wake-collision",
                  "phrase": "Hey Aura",
                  "commands": [
                    {"name": "list_open_windows", "parameters": {}}
                  ]
                },
                {
                  "id": "blank-phrase",
                  "phrase": "   ",
                  "commands": [
                    {"name": "list_open_windows", "parameters": {}}
                  ]
                },
                {
                  "id": "duplicate",
                  "phrase": "  DIM   LIGHTS!! ",
                  "commands": [
                    {"name": "list_open_windows", "parameters": {}}
                  ]
                },
                {
                  "id": "missing-slot",
                  "phrase": "missing slot",
                  "commands": [
                    {"name": "open_app", "parameters": {}}
                  ]
                }
              ]
            }
        """.trimIndent()

        val store = store(seedDefaults = false)
        val result = store.importJson(doc)

        assertNull(result.error)
        assertTrue(result.succeeded)
        assertEquals(listOf("dim"), result.imported.map { it.id })
        assertEquals(6, result.rejected.size)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), result.rejected.map { it.index })
        assertTrue(result.rejected[0].reason.contains("teleport_user"))
        assertTrue(result.rejected[1].reason.contains("at most 6"))
        assertTrue(result.rejected[2].reason.contains("wake"))
        assertTrue(result.rejected[4].reason.contains("already defined"))
        assertEquals("missing-slot", result.rejected[5].aliasId)
        assertEquals(listOf("dim"), store.aliases.map { it.id })
        assertNotNull(store.getAlias("dim"))
        assertNull(store.getAlias("bad-command"))
        assertTrue(result.hasRejections)
    }

    @Test
    fun malformedJsonReturnsErrorAndOrThrowVariantThrows() {
        val store = store(seedDefaults = false)

        val invalid = store.importJson("{not valid json")
        assertNotNull(invalid.error)
        assertTrue(invalid.imported.isEmpty())
        assertFalse(invalid.succeeded)

        val empty = store.importJson("   ")
        assertNotNull(empty.error)

        val wrongShape = store.importJson("""{"unexpected": []}""")
        assertNotNull(wrongShape.error)

        assertThrows(SerializationException::class.java) {
            store.importJsonOrThrow("{not valid json")
        }

        val partiallyInvalid = """
            [
              {"id": "bad", "phrase": "hey aura", "commands": [{"name": "list_open_windows", "parameters": {}}]}
            ]
        """.trimIndent()
        assertThrows(SerializationException::class.java) {
            store.importJsonOrThrow(partiallyInvalid)
        }
        assertEquals(0, store.size)
    }

    @Test
    fun importMergesByDefaultAndReplacesWhenRequested() {
        val store = store(seedDefaults = false)
        store.createAlias("one", listOf(dim(1)), id = "one")

        val mergeJson = """
            [
              {
                "id": "one",
                "phrase": "one updated",
                "commands": [{"name": "set_electrochromic_dimming", "parameters": {"level": 3}}]
              },
              {
                "id": "two",
                "phrase": "two",
                "commands": [{"name": "recenter_space", "parameters": {}}]
              }
            ]
        """.trimIndent()
        val merged = store.importJson(mergeJson, replaceExisting = false)
        assertEquals(2, merged.imported.size)
        assertEquals(setOf("one", "two"), store.aliases.map { it.id }.toSet())
        assertEquals("one updated", store.getAlias("one")!!.phrase)
        assertTrue((store.getAlias("one")!!.commands.single() as SetElectrochromicDimmingCommand).level == 3)

        val replaceJson = """
            [
              {
                "id": "three",
                "phrase": "three",
                "commands": [{"name": "list_open_windows", "parameters": {}}]
              }
            ]
        """.trimIndent()
        val replaced = store.importJson(replaceJson, replaceExisting = true)
        assertEquals(listOf("three"), replaced.imported.map { it.id })
        assertEquals(listOf("three"), store.aliases.map { it.id })
    }

    // ── Configuration validation ─────────────────────────────────────────────

    @Test
    fun constructorRejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException::class.java) {
            VoiceShortcutAliasStore(fuzzyMaxEdits = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceShortcutAliasStore(fuzzyMaxEdits = VoiceShortcutAliasStore.MAX_FUZZY_EDITS + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceShortcutAliasStore(fuzzyMinSimilarity = 1.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceShortcutAliasStore(fuzzyMinSimilarity = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceShortcutAliasStore(maxCommandsPerShortcut = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceShortcutAliasStore(maxCommandsPerShortcut = 7)
        }
    }
}
