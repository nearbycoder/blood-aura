package com.bloodaura.workspace.devtools

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class SpatialCodeSnippetShelfTest {

    private companion object {
        const val BASE_TIME = 1_800_000_000_000L
        const val DAY_MS = 24L * 60L * 60L * 1000L
        const val HOUR_MS = 60L * 60L * 1000L
    }

    private var now = BASE_TIME
    private var nextId = 0

    private fun shelf(
        seedDefaults: Boolean = false,
        idPrefix: String = "snip",
    ): SpatialCodeSnippetShelf {
        nextId = 0
        return SpatialCodeSnippetShelf(
            clock = { now },
            idGenerator = {
                nextId += 1
                "$idPrefix-$nextId"
            },
            seedDefaults = seedDefaults,
        )
    }

    private fun requireSnippet(shelf: SpatialCodeSnippetShelf, id: String): CodeSnippet =
        requireNotNull(shelf.get(id)) { "Expected snippet $id to exist" }

    private fun assertClose(expected: Double, actual: Double, tolerance: Double = 1e-9) {
        assertEquals(expected, actual, tolerance)
    }

    // ── Seed vault ─────────────────────────────────────────────────────────

    @Test
    fun seedDefaults_preSeedsBloodGitAdbAndXrSnippets() {
        val vault = shelf(seedDefaults = true)
        val snippets = vault.snippets
        assertTrue("expected a rich default vault", snippets.size >= 12)
        assertEquals(snippets.size, vault.state.value.size)
        assertFalse(vault.state.value.isEmpty)

        val ids = snippets.map { it.id }
        assertEquals("seed ids must be unique", ids.size, ids.toSet().size)
        assertTrue(ids.all { it.startsWith("seed-") })

        // Every seed is non-blank and has a description/tags.
        assertTrue(snippets.all { it.title.isNotBlank() && it.code.isNotBlank() })
        assertTrue(snippets.all { it.description.isNotBlank() && it.tags.isNotEmpty() })
        assertTrue(snippets.all { it.createdAtMs == BASE_TIME && it.updatedAtMs == BASE_TIME })
        assertTrue(snippets.all { it.useCount == 0 && it.lastUsedAtMs == null })

        // Categories requested by the task: XR, git, adb, Blood CLI.
        val tags = vault.state.value.tags
        assertTrue("xr" in tags)
        assertTrue("git" in tags)
        assertTrue("adb" in tags)
        assertTrue("blood" in tags)

        val languages = vault.state.value.languages
        assertTrue(SnippetLanguage.BLOOD in languages)
        assertTrue(SnippetLanguage.SHELL in languages)
        assertTrue(SnippetLanguage.GIT in languages)
        assertTrue(SnippetLanguage.ADB in languages)

        assertTrue(vault.state.value.favoriteCount >= 2)

        // Representative commands from the bundled seeds.
        assertTrue(requireSnippet(vault, "seed-blood-check").code.startsWith("blood check "))
        assertTrue(requireSnippet(vault, "seed-blood-test").code.startsWith("blood test "))
        assertTrue(requireSnippet(vault, "seed-blood-build-wasm").code.contains("--target wasm32-unknown-unknown"))
        assertTrue(requireSnippet(vault, "seed-blood-build-android").code.contains("--target android-arm64"))
        assertTrue(requireSnippet(vault, "seed-blood-map").code.startsWith("blood map --sig "))
        assertTrue(requireSnippet(vault, "seed-git-undo-commit").code.startsWith("git reset --soft "))
        assertTrue(requireSnippet(vault, "seed-git-log").code.startsWith("git log "))
        assertTrue(requireSnippet(vault, "seed-git-branch-contains").code.startsWith("git branch --contains "))
        assertEquals(
            "adb logcat -s BloodXrHost BloodAuraXr BloodXrReload",
            requireSnippet(vault, "seed-adb-xr-logs").code,
        )
        assertTrue(requireSnippet(vault, "seed-adb-meminfo").code.contains("dumpsys meminfo"))
        assertTrue(requireSnippet(vault, "seed-adb-install").code.contains("adb install -r"))
        assertTrue(requireSnippet(vault, "seed-adb-xr-display").code.contains("dumpsys display"))
        assertEquals(SnippetLanguage.BLOOD, requireSnippet(vault, "seed-blood-workspace").language)
    }

    @Test
    fun seedDefaults_canBeDisabledForAnEmptyVault() {
        val vault = shelf(seedDefaults = false)
        assertTrue(vault.snippets.isEmpty())
        assertTrue(vault.state.value.isEmpty)
        assertEquals(0, vault.state.value.size)
        assertEquals(0, vault.state.value.favoriteCount)
        assertTrue(vault.state.value.languages.isEmpty())
        assertTrue(vault.state.value.tags.isEmpty())
        assertNull(vault.get("seed-blood-check"))
    }

    @Test
    fun defaultSnippets_isStableAndStampsProvidedTimestamp() {
        val generated = SpatialCodeSnippetShelf.defaultSnippets(123_456L)
        assertEquals(shelf(seedDefaults = true).snippets.size, generated.size)
        assertTrue(generated.all { it.createdAtMs == 123_456L && it.updatedAtMs == 123_456L })
        assertEquals(generated.map { it.id }, generated.map { it.id }.distinct())
        assertEquals(generated.map { it.id }, SpatialCodeSnippetShelf.defaultSnippets(999L).map { it.id })
    }

    @Test
    fun seedTemplates_exposeExpectedVariablesAndDefaults() {
        val vault = shelf(seedDefaults = true)

        val check = requireSnippet(vault, "seed-blood-check")
        assertTrue(check.isTemplate)
        assertEquals(listOf("package"), check.templateVariables.map { it.name })
        assertEquals("xr-engine", check.templateVariables.single().defaultValue)
        assertTrue(check.requiredVariables.isEmpty())

        val install = requireSnippet(vault, "seed-adb-install")
        assertEquals(listOf("apk"), install.templateVariables.map { it.name })
        assertNull(install.templateVariables.single().defaultValue)
        assertEquals(listOf("apk"), install.requiredVariables.map { it.name })

        val workspace = requireSnippet(vault, "seed-blood-workspace")
        assertEquals(listOf("members", "toolchain"), workspace.templateVariables.map { it.name })
        assertEquals("\"vendor/blood-xr/engine/*\", \"xr-engine\"", workspace.templateVariables[0].defaultValue)
        assertEquals("0.0.22", workspace.templateVariables[1].defaultValue)

        val branch = requireSnippet(vault, "seed-git-branch-contains")
        assertEquals("HEAD", branch.templateVariables.single().defaultValue)
    }

    // ── Language enum ──────────────────────────────────────────────────────

    @Test
    fun snippetLanguage_fromWireResolvesNamesAliasesAndUnknowns() {
        assertEquals(SnippetLanguage.BLOOD, SnippetLanguage.fromWire("BLOOD"))
        assertEquals(SnippetLanguage.BLOOD, SnippetLanguage.fromWire(" bloodlang "))
        assertEquals(SnippetLanguage.KOTLIN, SnippetLanguage.fromWire("kotlin"))
        assertEquals(SnippetLanguage.KOTLIN, SnippetLanguage.fromWire("kt"))
        assertEquals(SnippetLanguage.SHELL, SnippetLanguage.fromWire("Bash"))
        assertEquals(SnippetLanguage.SHELL, SnippetLanguage.fromWire("zsh"))
        assertEquals(SnippetLanguage.SHELL, SnippetLanguage.fromWire("shell-script"))
        assertEquals(SnippetLanguage.ADB, SnippetLanguage.fromWire("adb-shell"))
        assertEquals(SnippetLanguage.ADB, SnippetLanguage.fromWire("android"))
        assertEquals(SnippetLanguage.GIT, SnippetLanguage.fromWire("git"))
        assertEquals(SnippetLanguage.JSON, SnippetLanguage.fromWire("json"))
        assertEquals(SnippetLanguage.TEXT, SnippetLanguage.fromWire("plaintext"))
        assertEquals(SnippetLanguage.TEXT, SnippetLanguage.fromWire("none"))
        assertEquals(SnippetLanguage.OTHER, SnippetLanguage.fromWire("other"))
        assertEquals(SnippetLanguage.OTHER, SnippetLanguage.fromWire("brainforth"))
        assertEquals(SnippetLanguage.OTHER, SnippetLanguage.fromWire(""))
        assertEquals(SnippetLanguage.OTHER, SnippetLanguage.fromWire("   "))
        assertEquals(SnippetLanguage.OTHER, SnippetLanguage.fromWire(null))

        assertEquals(SnippetLanguage.SHELL, SnippetLanguage.fromWireOrNull("sh"))
        assertEquals(SnippetLanguage.KOTLIN, SnippetLanguage.fromWireOrNull("Kotlin"))
        assertNull(SnippetLanguage.fromWireOrNull("brainforth"))
        assertNull(SnippetLanguage.fromWireOrNull("other"))
        assertNull(SnippetLanguage.fromWireOrNull(null))

        assertTrue(SnippetLanguage.SHELL.isShellLike)
        assertTrue(SnippetLanguage.GIT.isShellLike)
        assertTrue(SnippetLanguage.ADB.isShellLike)
        assertFalse(SnippetLanguage.KOTLIN.isShellLike)
        assertFalse(SnippetLanguage.BLOOD.isShellLike)
        assertFalse(SnippetLanguage.JSON.isShellLike)
        assertTrue(SnippetLanguage.entries.all { it.label.isNotBlank() })
    }

    @Test
    fun snippetLanguage_serializesByEnumNameAndDegradesUnknownStrings() {
        assertEquals("\"ADB\"", Json.encodeToString(SnippetLanguage.ADB))
        assertEquals("\"BLOOD\"", Json.encodeToString(SnippetLanguage.BLOOD))
        assertEquals(SnippetLanguage.BLOOD, Json.decodeFromString<SnippetLanguage>("\"BLOOD\""))
        assertEquals(SnippetLanguage.SHELL, Json.decodeFromString<SnippetLanguage>("\"bash\""))
        assertEquals(SnippetLanguage.KOTLIN, Json.decodeFromString<SnippetLanguage>("\"kt\""))
        assertEquals(SnippetLanguage.OTHER, Json.decodeFromString<SnippetLanguage>("\"mystery-lang\""))
        assertEquals(SnippetLanguage.OTHER, Json.decodeFromString<SnippetLanguage>("\"\""))
    }

    // ── CRUD: add ──────────────────────────────────────────────────────────

    @Test
    fun add_storesNormalizedSnippetWithTimestampsAndStats() {
        val vault = shelf()
        val created = vault.add(
            title = "  Deploy   debug\tAPK  ",
            code = "adb install -r app.apk\n",
            language = SnippetLanguage.ADB,
            description = "  Reinstall in place  ",
            tags = listOf(" #Deploy ", "adb", "DEPLOY", "", " # "),
            favorite = true,
            nowMillis = 1000L,
        )
        assertNotNull(created)
        created!!
        assertEquals("snip-1", created.id)
        assertEquals("Deploy debug APK", created.title)
        assertEquals("adb install -r app.apk\n", created.code)
        assertEquals("Reinstall in place", created.description)
        assertEquals(SnippetLanguage.ADB, created.language)
        assertEquals(listOf("deploy", "adb"), created.tags)
        assertTrue(created.favorite)
        assertEquals(0, created.useCount)
        assertEquals(1000L, created.createdAtMs)
        assertEquals(1000L, created.updatedAtMs)
        assertNull(created.lastUsedAtMs)

        assertEquals(created, vault.get("snip-1"))
        assertEquals(listOf(created), vault.snippets)
        assertEquals(listOf(created), vault.state.value.snippets)
        assertTrue(vault.contains("snip-1"))
    }

    @Test
    fun add_rejectsBlankTitleOrBlankCodeWithoutMutatingShelf() {
        val vault = shelf()
        assertNull(vault.add("   ", "echo hi"))
        assertNull(vault.add("", "echo hi"))
        assertNull(vault.add("Title", "   \n\t "))
        assertNull(vault.add("", ""))
        assertTrue(vault.snippets.isEmpty())
        assertEquals(0, vault.state.value.size)

        val accepted = vault.add("Title", "  leading space kept")
        assertNotNull(accepted)
        assertEquals("  leading space kept", accepted!!.code)
        assertEquals(1, vault.snippets.size)
    }

    @Test
    fun add_generatesUniqueIdsWhenGeneratorCollidesOrReturnsBlank() {
        var call = 0
        val vault = SpatialCodeSnippetShelf(
            clock = { now },
            idGenerator = {
                call += 1
                when (call) {
                    1, 2 -> "dup"
                    3, 4 -> "   "
                    else -> "fresh"
                }
            },
            seedDefaults = false,
        )
        val first = vault.add("First", "code 1")!!
        val second = vault.add("Second", "code 2")!!
        val third = vault.add("Third", "code 3")!!
        val fourth = vault.add("Fourth", "code 4")!!
        val fifth = vault.add("Fifth", "code 5")!!

        assertEquals("dup", first.id)
        assertEquals("dup-2", second.id)
        assertEquals("snip-local-1", third.id)
        assertEquals("snip-local-2", fourth.id)
        assertEquals("fresh", fifth.id)
        assertEquals(5, vault.snippets.map { it.id }.toSet().size)
    }

    @Test
    fun add_normalizesTagHashesCasePathsAndDuplicates() {
        val vault = shelf()
        val created = vault.add(
            title = "Tagged",
            code = "code",
            tags = listOf("#Bug", "bug", "##PERF", "  #XR/AR  ", "  ", "#"),
        )!!
        assertEquals(listOf("bug", "perf", "xr/ar"), created.tags)
    }

    // ── CRUD: read / update / delete / favorite ─────────────────────────────

    @Test
    fun getAndContains_trimIdsAndRejectBlanksAndMissingIds() {
        val vault = shelf()
        val created = vault.add("Title", "code")!!
        assertEquals(created, vault.get("snip-1"))
        assertEquals(created, vault.get("  snip-1  "))
        assertTrue(vault.contains(" snip-1 "))
        assertNull(vault.get("missing"))
        assertNull(vault.get(""))
        assertNull(vault.get("   "))
        assertFalse(vault.contains(""))
        assertFalse(vault.contains("missing"))
        assertEquals(created, vault.state.value.byId("snip-1"))
        assertNull(vault.state.value.byId("missing"))
    }

    @Test
    fun update_changesOnlySuppliedFieldsAndPreservesStatsAndFavorite() {
        val vault = shelf()
        val created = vault.add(
            title = "Old title",
            code = "echo {{a}}",
            language = SnippetLanguage.SHELL,
            description = "old description",
            tags = listOf("old"),
            favorite = false,
            nowMillis = 100L,
        )!!
        vault.favorite(created.id, true)
        vault.recordUse(created.id, 150L)

        val renamed = vault.update(created.id, title = "  New   title  ", nowMillis = 200L)!!
        assertEquals("New title", renamed.title)
        assertEquals(created.code, renamed.code)
        assertEquals(SnippetLanguage.SHELL, renamed.language)
        assertEquals("old description", renamed.description)
        assertEquals(listOf("old"), renamed.tags)
        assertTrue(renamed.favorite)
        assertEquals(1, renamed.useCount)
        assertEquals(150L, renamed.lastUsedAtMs)
        assertEquals(100L, renamed.createdAtMs)
        assertEquals(200L, renamed.updatedAtMs)
        assertEquals(renamed, vault.get(created.id))

        val recoded = vault.update(
            id = created.id,
            code = "adb install -r {{apk}}",
            language = SnippetLanguage.ADB,
            description = "  new description  ",
            tags = listOf("#Deploy", "deploy"),
            nowMillis = 300L,
        )!!
        assertEquals("New title", recoded.title)
        assertEquals("adb install -r {{apk}}", recoded.code)
        assertEquals(SnippetLanguage.ADB, recoded.language)
        assertEquals("new description", recoded.description)
        assertEquals(listOf("deploy"), recoded.tags)
        assertEquals(300L, recoded.updatedAtMs)
        assertTrue(recoded.favorite)
        assertEquals(1, recoded.useCount)
        assertEquals(150L, recoded.lastUsedAtMs)
    }

    @Test
    fun update_canClearDescriptionAndTags() {
        val vault = shelf()
        val created = vault.add(
            title = "Title",
            code = "code",
            description = "description",
            tags = listOf("a", "b"),
        )!!
        val cleared = vault.update(created.id, description = "", tags = emptyList())!!
        assertEquals("", cleared.description)
        assertTrue(cleared.tags.isEmpty())
        assertEquals("Title", cleared.title)
        assertEquals("code", cleared.code)
    }

    @Test
    fun update_rejectsInvalidOrMissingTargetsWithoutMutation() {
        val vault = shelf()
        val created = vault.add("Title", "code", description = "d", tags = listOf("t"), nowMillis = 10L)!!
        val before = vault.snippets

        assertNull(vault.update("missing", title = "X"))
        assertNull(vault.update("   ", title = "X"))
        assertNull(vault.update(created.id, title = "   "))
        assertNull(vault.update(created.id, code = " \n "))
        assertNull(vault.update(created.id, title = "Valid", code = "  "))
        assertEquals(before, vault.snippets)
        assertEquals(created, vault.get(created.id))
    }

    @Test
    fun delete_removesSnippetAndReportsWhetherAnythingWasDeleted() {
        val vault = shelf()
        val first = vault.add("First", "code 1")!!
        val second = vault.add("Second", "code 2")!!

        assertTrue(vault.delete("  ${first.id}  "))
        assertNull(vault.get(first.id))
        assertEquals(listOf(second), vault.snippets)
        assertEquals(1, vault.state.value.size)

        assertFalse(vault.delete(first.id))
        assertFalse(vault.delete(""))
        assertFalse(vault.delete("   "))
        assertFalse(vault.delete("missing"))
        assertEquals(listOf(second), vault.snippets)

        assertTrue(vault.delete(second.id))
        assertTrue(vault.snippets.isEmpty())
    }

    @Test
    fun favorite_setsClearsAndTogglesFlagWithoutTouchingContentOrStats() {
        val vault = shelf()
        val created = vault.add("Title", "code", nowMillis = 100L)!!
        assertEquals(100L, created.updatedAtMs)

        val favorited = vault.favorite(created.id)!!
        assertTrue(favorited.favorite)
        assertEquals(100L, favorited.updatedAtMs)
        assertEquals(0, favorited.useCount)

        assertTrue(vault.favorite(created.id, true)!!.favorite)
        assertEquals(favorited, vault.favorite(created.id, true))
        assertFalse(vault.favorite(created.id, false)!!.favorite)
        assertFalse(vault.get(created.id)!!.favorite)

        assertTrue(vault.toggleFavorite(created.id)!!.favorite)
        assertTrue(vault.get(created.id)!!.favorite)
        assertFalse(vault.toggleFavorite(created.id)!!.favorite)
        assertFalse(vault.get(created.id)!!.favorite)

        assertNull(vault.favorite("missing"))
        assertNull(vault.favorite("   "))
        assertNull(vault.toggleFavorite("missing"))
        assertNull(vault.toggleFavorite(""))
    }

    @Test
    fun recordUse_incrementsCountStampsLastUseAndPreservesOtherFields() {
        val vault = shelf()
        val created = vault.add("Title", "code", nowMillis = 100L, favorite = true)!!

        val first = vault.recordUse(created.id, nowMillis = 500L)!!
        assertEquals(1, first.useCount)
        assertEquals(500L, first.lastUsedAtMs)
        assertEquals(100L, first.createdAtMs)
        assertEquals(100L, first.updatedAtMs)
        assertTrue(first.favorite)
        assertEquals("code", first.code)

        val second = vault.recordUse(created.id, nowMillis = 900L)!!
        assertEquals(2, second.useCount)
        assertEquals(900L, second.lastUsedAtMs)
        assertEquals(100L, second.updatedAtMs)

        // Default nowMillis comes from the injected clock.
        now = 1200L
        val third = vault.recordUse(created.id)!!
        assertEquals(3, third.useCount)
        assertEquals(1200L, third.lastUsedAtMs)

        assertNull(vault.recordUse("missing"))
        assertNull(vault.recordUse("   "))
    }

    @Test
    fun recordUse_saturatesAtIntMaxInsteadOfOverflowing() {
        val vault = shelf()
        val result = vault.importBackup(
            SnippetShelfBackup(
                snippets = listOf(
                    CodeSnippet(
                        id = "maxed",
                        title = "Maxed",
                        code = "echo max",
                        language = SnippetLanguage.SHELL,
                        useCount = Int.MAX_VALUE,
                        createdAtMs = 1L,
                        updatedAtMs = 2L,
                        lastUsedAtMs = 10L,
                    ),
                ),
            ),
            nowMillis = 100L,
        )
        assertTrue(result is SnippetImportResult.Success)
        val updated = vault.recordUse("maxed", nowMillis = 200L)!!
        assertEquals(Int.MAX_VALUE, updated.useCount)
        assertEquals(200L, updated.lastUsedAtMs)
        assertTrue(vault.frecencyScore("maxed", 200L)!! > 0.0)
    }

    @Test
    fun stateFlow_exposesImmutableSnapshotsAcrossMutations() {
        val vault = shelf()
        val initial = vault.state.value
        assertTrue(initial.isEmpty)

        val created = vault.add("Title", "code", nowMillis = 10L)!!
        val afterAdd = vault.state.value
        assertEquals(listOf(created), afterAdd.snippets)
        assertTrue(initial.isEmpty)

        val updated = vault.update(created.id, title = "Changed", nowMillis = 20L)!!
        assertEquals(listOf(updated), vault.state.value.snippets)
        assertEquals("Title", afterAdd.snippets.single().title)

        vault.favorite(created.id, true)
        vault.recordUse(created.id, 30L)
        val enriched = vault.state.value.snippets.single()
        assertTrue(enriched.favorite)
        assertEquals(1, enriched.useCount)
        assertEquals(30L, enriched.lastUsedAtMs)
        assertEquals("Changed", enriched.title)

        vault.delete(created.id)
        assertTrue(vault.state.value.isEmpty)
        assertEquals(1, enriched.useCount)
    }

    @Test
    fun shelfState_derivesFavoritesLanguagesTagsAndById() {
        val vault = shelf()
        val first = vault.add("A", "a", language = SnippetLanguage.SHELL, tags = listOf("xr", "z"), favorite = true)!!
        val second = vault.add("B", "b", language = SnippetLanguage.GIT, tags = listOf("git", "xr"), favorite = true)!!
        val third = vault.add("C", "c", language = SnippetLanguage.SHELL, tags = listOf("XR", "xr"))!!

        val state = vault.state.value
        assertEquals(3, state.size)
        assertFalse(state.isEmpty)
        assertEquals(2, state.favoriteCount)
        assertEquals(listOf(first, second), state.favorites)
        assertEquals(listOf(SnippetLanguage.SHELL, SnippetLanguage.GIT), state.languages)
        assertEquals(listOf("git", "xr", "z"), state.tags)
        assertEquals(third, state.byId(third.id))
        assertNull(state.byId("nope"))
    }

    @Test
    fun snippetTemplateProperties_exposeVariablesAndRequiredSplit() {
        val template = CodeSnippet(
            id = "t",
            title = "Template",
            code = "echo {{msg:hi}} {{who}} {{msg}}",
            language = SnippetLanguage.SHELL,
        )
        assertTrue(template.isTemplate)
        assertEquals(listOf("msg", "who"), template.templateVariables.map { it.name })
        assertEquals(2, template.templateVariables[0].occurrences)
        assertEquals("hi", template.templateVariables[0].defaultValue)
        assertTrue(template.templateVariables[0].hasDefault)
        assertFalse(template.templateVariables[0].required)
        assertEquals("{{msg:hi}}", template.templateVariables[0].placeholder)
        assertEquals(listOf("who"), template.requiredVariables.map { it.name })
        assertEquals("{{who}}", template.templateVariables[1].placeholder)

        val plain = CodeSnippet(id = "p", title = "Plain", code = "adb devices")
        assertFalse(plain.isTemplate)
        assertTrue(plain.templateVariables.isEmpty())
        assertTrue(plain.requiredVariables.isEmpty())
    }

    // ── Template extraction ────────────────────────────────────────────────

    @Test
    fun extractVariables_findsRequiredAndDefaultedInFirstAppearanceOrder() {
        val variables = SnippetTemplateEngine.extractVariables("{{a}} {{b:bee}} {{c}} {{a}}")
        assertEquals(listOf("a", "b", "c"), variables.map { it.name })
        assertEquals(2, variables[0].occurrences)
        assertNull(variables[0].defaultValue)
        assertTrue(variables[0].required)
        assertFalse(variables[0].hasDefault)
        assertEquals("{{a}}", variables[0].placeholder)

        assertEquals(1, variables[1].occurrences)
        assertEquals("bee", variables[1].defaultValue)
        assertFalse(variables[1].required)
        assertTrue(variables[1].hasDefault)
        assertEquals("{{b:bee}}", variables[1].placeholder)

        assertEquals(1, variables[2].occurrences)
        assertNull(variables[2].defaultValue)
        assertTrue(variables[2].required)
    }

    @Test
    fun extractVariables_mergesDefaultsAcrossRepeatedOccurrences() {
        val defaultLater = SnippetTemplateEngine.extractVariables("{{env}} {{env:debug}} {{env:release}}")
            .single()
        assertEquals("env", defaultLater.name)
        assertEquals("debug", defaultLater.defaultValue)
        assertEquals(3, defaultLater.occurrences)
        assertFalse(defaultLater.required)

        val defaultFirst = SnippetTemplateEngine.extractVariables("{{env:debug}} {{env}}").single()
        assertEquals("debug", defaultFirst.defaultValue)
        assertEquals(2, defaultFirst.occurrences)
    }

    @Test
    fun extractVariables_supportsColonsWhitespaceAndEmptyDefaults() {
        val variables = SnippetTemplateEngine.extractVariables(
            "curl {{url:http://localhost:8080/api}} {{ name : default value }} {{empty:}} {{nested:a:b:c}} {{ padded }}",
        )
        assertEquals(listOf("url", "name", "empty", "nested", "padded"), variables.map { it.name })
        assertEquals("http://localhost:8080/api", variables[0].defaultValue)
        assertEquals("default value", variables[1].defaultValue)
        assertEquals("", variables[2].defaultValue)
        assertTrue(variables[2].hasDefault)
        assertFalse(variables[2].required)
        assertEquals("a:b:c", variables[3].defaultValue)
        assertNull(variables[4].defaultValue)
        assertTrue(variables[4].required)
    }

    @Test
    fun extractVariables_ignoresInvalidAndUnclosedPlaceholders() {
        val variables = SnippetTemplateEngine.extractVariables(
            "{{}} {{ }} {{:x}} {{bad name}} {{1abc}} {{a b:c}} {{unclosed {{ok}}",
        )
        assertEquals(listOf("ok"), variables.map { it.name })
        assertNull(variables.single().defaultValue)
        assertEquals(1, variables.single().occurrences)

        assertTrue(SnippetTemplateEngine.extractVariables("no placeholders here").isEmpty())
        assertTrue(SnippetTemplateEngine.extractVariables("").isEmpty())
        assertTrue(SnippetTemplateEngine.extractVariables("{{unclosed only").isEmpty())
        assertTrue(SnippetTemplateEngine.extractVariables("{{{tricky}}}").isEmpty())

        val adjacent = SnippetTemplateEngine.extractVariables("{{a}}{{b:c}}")
        assertEquals(listOf("a", "b"), adjacent.map { it.name })
        assertEquals("c", adjacent[1].defaultValue)
    }

    // ── Template expansion ─────────────────────────────────────────────────

    @Test
    fun expandTemplate_substitutesSuppliedValuesAndMergedDefaults() {
        val result = SnippetTemplateEngine.expandTemplate(
            "blood check {{pkg}} --out {{out:dist/app}} --repeat {{pkg}}",
            mapOf("pkg" to "xr-engine"),
        )
        assertEquals("blood check xr-engine --out dist/app --repeat xr-engine", result.text)
        assertEquals(listOf("pkg"), result.resolvedVariables)
        assertEquals(listOf("out"), result.defaultedVariables)
        assertTrue(result.unresolvedVariables.isEmpty())
        assertTrue(result.isFullyResolved)
        assertFalse(result.hasUnresolved)

        // A default declared on a later occurrence applies to the whole variable.
        val merged = SnippetTemplateEngine.expandTemplate("{{env}} {{env:debug}}")
        assertEquals("debug debug", merged.text)
        assertEquals(listOf("env"), merged.defaultedVariables)
        assertTrue(merged.isFullyResolved)
    }

    @Test
    fun expandTemplate_leavesUnresolvedPlaceholdersIntactAndReportsThemOnce() {
        val template = "adb install -r {{apk}} # {{note}} {{apk}}"
        val untouched = SnippetTemplateEngine.expandTemplate(template)
        assertEquals(template, untouched.text)
        assertTrue(untouched.resolvedVariables.isEmpty())
        assertTrue(untouched.defaultedVariables.isEmpty())
        assertEquals(listOf("apk", "note"), untouched.unresolvedVariables)
        assertFalse(untouched.isFullyResolved)
        assertTrue(untouched.hasUnresolved)

        val partial = SnippetTemplateEngine.expandTemplate(template, mapOf("apk" to "app.apk"))
        assertEquals("adb install -r app.apk # {{note}} app.apk", partial.text)
        assertEquals(listOf("apk"), partial.resolvedVariables)
        assertTrue(partial.defaultedVariables.isEmpty())
        assertEquals(listOf("note"), partial.unresolvedVariables)
    }

    @Test
    fun expandTemplate_explicitEmptyValueOverridesDefaultAndExtraVariablesAreIgnored() {
        val empty = SnippetTemplateEngine.expandTemplate("{{x:fallback}}", mapOf("x" to ""))
        assertEquals("", empty.text)
        assertEquals(listOf("x"), empty.resolvedVariables)
        assertTrue(empty.defaultedVariables.isEmpty())
        assertTrue(empty.isFullyResolved)

        val blank = SnippetTemplateEngine.expandTemplate("a{{x:fallback}}b", mapOf("x" to " "))
        assertEquals("a b", blank.text)

        val extras = SnippetTemplateEngine.expandTemplate(
            "{{known:ok}}",
            mapOf("known" to "yes", "unused" to "ignored", "another" to ""),
        )
        assertEquals("yes", extras.text)
        assertEquals(listOf("known"), extras.resolvedVariables)
        assertEquals(listOf("known"), extras.resolvedVariables.distinct())
    }

    @Test
    fun expandTemplate_valuesAreLiteralAndNeverRecursivelyExpanded() {
        val payload = "\$1 \\n {{b}} {{missing}} }} \$&"
        val result = SnippetTemplateEngine.expandTemplate(
            "echo {{a}} {{b}}",
            mapOf("a" to "{{b}}", "b" to payload),
        )
        assertEquals("echo {{b}} $payload", result.text)
        assertEquals(listOf("a", "b"), result.resolvedVariables)
        assertTrue(result.unresolvedVariables.isEmpty())
        assertTrue(result.isFullyResolved)

        // Placeholder-shaped caller values are not re-scanned or resolved.
        assertTrue(result.text.contains("{{missing}}"))
        assertFalse("missing" in result.unresolvedVariables)
        assertTrue(result.text.contains("{{b}}"))
    }

    @Test
    fun expandTemplate_treatsInvalidPlaceholdersAsLiteralText() {
        val result = SnippetTemplateEngine.expandTemplate(
            "{{}} {{bad name}} {{:x}} {{ok}} {{unclosed",
            mapOf("ok" to "yes"),
        )
        assertEquals("{{}} {{bad name}} {{:x}} yes {{unclosed", result.text)
        assertEquals(listOf("ok"), result.resolvedVariables)
        assertTrue(result.defaultedVariables.isEmpty())
        assertTrue(result.unresolvedVariables.isEmpty())
        assertTrue(result.isFullyResolved)
    }

    @Test
    fun expandTemplate_withoutPlaceholdersReturnsInputUnchanged() {
        val plain = SnippetTemplateEngine.expandTemplate("adb devices -l")
        assertEquals("adb devices -l", plain.text)
        assertTrue(plain.resolvedVariables.isEmpty())
        assertTrue(plain.defaultedVariables.isEmpty())
        assertTrue(plain.unresolvedVariables.isEmpty())
        assertTrue(plain.isFullyResolved)

        val empty = SnippetTemplateEngine.expandTemplate("")
        assertEquals("", empty.text)
        assertTrue(empty.isFullyResolved)
    }

    @Test
    fun expandTemplate_usesDefaultsContainingColonsAndTrimsWhitespace() {
        val result = SnippetTemplateEngine.expandTemplate(
            "open {{url:http://localhost:8080/a}} {{ label : hello world }}",
        )
        assertEquals("open http://localhost:8080/a hello world", result.text)
        assertEquals(listOf("url", "label"), result.defaultedVariables)
        assertTrue(result.isFullyResolved)
    }

    @Test
    fun expandSnippet_expandsStoredSnippetWithoutMutatingStats() {
        val vault = shelf()
        val created = vault.add(
            title = "Run tests",
            code = "blood test {{package:xr-engine}}",
            language = SnippetLanguage.SHELL,
            nowMillis = 100L,
        )!!

        val defaulted = vault.expandSnippet(created.id)!!
        assertEquals(created.id, defaulted.snippetId)
        assertEquals("blood test xr-engine", defaulted.text)
        assertTrue(defaulted.resolvedVariables.isEmpty())
        assertEquals(listOf("package"), defaulted.defaultedVariables)
        assertTrue(defaulted.isFullyResolved)

        val resolved = vault.expandSnippet(created.id, mapOf("package" to "demo"))!!
        assertEquals("blood test demo", resolved.text)
        assertEquals(listOf("package"), resolved.resolvedVariables)
        assertTrue(resolved.defaultedVariables.isEmpty())

        val snapshot = vault.get(created.id)!!
        assertEquals(0, snapshot.useCount)
        assertNull(snapshot.lastUsedAtMs)
        assertEquals(100L, snapshot.updatedAtMs)

        assertNull(vault.expandSnippet("missing"))
        assertNull(vault.expandSnippet("   "))

        val variables = vault.variablesOf(created.id)!!
        assertEquals(listOf("package"), variables.map { it.name })
        assertEquals("xr-engine", variables.single().defaultValue)
        assertNull(vault.variablesOf("missing"))
    }

    @Test
    fun expandSnippet_keepsRequiredPlaceholderWhenCallerOmitsIt() {
        val vault = shelf()
        val created = vault.add(title = "Install", code = "adb install -r {{apk}} # {{note:prod}}")!!

        val result = vault.expandSnippet(created.id)!!
        assertEquals("adb install -r {{apk}} # prod", result.text)
        assertEquals(listOf("note"), result.defaultedVariables)
        assertEquals(listOf("apk"), result.unresolvedVariables)
        assertFalse(result.isFullyResolved)
        assertEquals(0, vault.get(created.id)!!.useCount)
    }

    @Test
    fun useSnippet_expandsAndRecordsUse() {
        val vault = shelf()
        val created = vault.add(title = "Install", code = "adb install -r {{apk}}", nowMillis = 100L)!!

        val used = vault.useSnippet(created.id, mapOf("apk" to "app-debug.apk"), nowMillis = 700L)!!
        assertEquals(created.id, used.snippetId)
        assertEquals("adb install -r app-debug.apk", used.text)
        assertEquals(listOf("apk"), used.resolvedVariables)

        val stored = vault.get(created.id)!!
        assertEquals(1, stored.useCount)
        assertEquals(700L, stored.lastUsedAtMs)
        assertEquals(100L, stored.updatedAtMs)

        val second = vault.useSnippet(created.id, nowMillis = 900L)!!
        assertEquals("adb install -r {{apk}}", second.text)
        assertEquals(listOf("apk"), second.unresolvedVariables)
        assertEquals(2, vault.get(created.id)!!.useCount)
        assertEquals(900L, vault.get(created.id)!!.lastUsedAtMs)

        assertNull(vault.useSnippet("missing"))
        assertNull(vault.useSnippet("  "))
        assertEquals(1, vault.snippets.size)
    }

    // ── Filtering ──────────────────────────────────────────────────────────

    private data class SampleVault(
        val shelf: SpatialCodeSnippetShelf,
        val blood: CodeSnippet,
        val adb: CodeSnippet,
        val git: CodeSnippet,
        val kotlin: CodeSnippet,
    )

    private fun sampleVault(): SampleVault {
        val vault = shelf()
        val blood = vault.add(
            title = "Blood XR typecheck",
            code = "blood check xr-engine",
            language = SnippetLanguage.SHELL,
            description = "compiler pass",
            tags = listOf("blood", "xr", "check"),
            favorite = true,
            nowMillis = 100L,
        )!!
        val adb = vault.add(
            title = "Install APK",
            code = "adb install -r app.apk",
            language = SnippetLanguage.ADB,
            description = "reinstall package",
            tags = listOf("adb", "deploy"),
            nowMillis = 200L,
        )!!
        val git = vault.add(
            title = "Pretty git log",
            code = "git log --oneline --graph",
            language = SnippetLanguage.GIT,
            description = "history graph",
            tags = listOf("git", "xr"),
            favorite = true,
            nowMillis = 300L,
        )!!
        val kotlin = vault.add(
            title = "Kotlin hot path",
            code = "fun step() = 0",
            language = SnippetLanguage.KOTLIN,
            description = "zero allocation helper",
            tags = listOf("kotlin", "perf"),
            nowMillis = 400L,
        )!!
        return SampleVault(vault, blood, adb, git, kotlin)
    }

    @Test
    fun filter_byLanguageTagAndFavoriteKeepsShelfOrder() {
        val (vault, blood, adb, git, kotlin) = sampleVault()

        assertEquals(listOf(blood), vault.filter(language = SnippetLanguage.SHELL))
        assertEquals(listOf(adb), vault.filter(language = SnippetLanguage.ADB))
        assertEquals(listOf(git), vault.filter(language = SnippetLanguage.GIT))
        assertEquals(listOf(kotlin), vault.filter(language = SnippetLanguage.KOTLIN))
        assertTrue(vault.filter(language = SnippetLanguage.BLOOD).isEmpty())

        assertEquals(listOf(blood, git), vault.filter(tag = "xr"))
        assertEquals(listOf(blood, git), vault.filter(tag = " #XR "))
        assertEquals(listOf(git), vault.filter(tag = "##git"))

        assertEquals(listOf(blood, git), vault.filter(favoriteOnly = true))
        assertEquals(listOf(git), vault.filter(language = SnippetLanguage.GIT, tag = "xr", favoriteOnly = true))
        assertTrue(vault.filter(language = SnippetLanguage.ADB, favoriteOnly = true).isEmpty())
        assertTrue(vault.filter(tag = "does-not-exist").isEmpty())

        // Blank tag and no criteria return the whole shelf in order.
        assertEquals(listOf(blood, adb, git, kotlin), vault.filter())
        assertEquals(listOf(blood, adb, git, kotlin), vault.filter(tag = "   "))
        assertTrue(shelf().filter(language = SnippetLanguage.SHELL).isEmpty())
    }

    @Test
    fun filter_byQueryMatchesAllFieldsAndRequiresEveryTerm() {
        val sample = sampleVault()
        val vault = sample.shelf

        assertEquals(listOf(sample.blood), vault.filter(query = "blood"))
        assertEquals(listOf(sample.blood), vault.filter(query = "BLOOD"))
        assertEquals(listOf(sample.blood), vault.filter(query = "compiler"))
        assertEquals(listOf(sample.adb), vault.filter(query = "apk"))
        assertEquals(listOf(sample.adb), vault.filter(query = "reinstall"))
        assertEquals(listOf(sample.git), vault.filter(query = "history graph"))
        assertEquals(listOf(sample.git), vault.filter(query = "xr git"))
        assertEquals(listOf(sample.blood), vault.filter(query = "XR CHECK"))
        assertEquals(listOf(sample.kotlin), vault.filter(query = "kotlin perf"))
        // Language label / name are searchable too.
        assertEquals(listOf(sample.blood), vault.filter(query = "shell"))
        assertEquals(listOf(sample.blood), vault.filter(query = "  blood   xr  "))

        assertTrue(vault.filter(query = "nonexistent").isEmpty())
        // Terms are ANDed: "blood" matches blood only, "apk" matches adb only.
        assertTrue(vault.filter(query = "blood apk").isEmpty())
        // Query combines with structural filters.
        assertEquals(listOf(sample.git), vault.filter(tag = "xr", favoriteOnly = true, query = "graph"))
        assertTrue(vault.filter(language = SnippetLanguage.SHELL, query = "apk").isEmpty())

        assertEquals(
            listOf(sample.blood, sample.adb, sample.git, sample.kotlin),
            vault.filter(query = "   "),
        )
    }

    // ── Frecency ranking ───────────────────────────────────────────────────

    @Test
    fun frecencyScore_isZeroWithoutUsesAndPositiveAfterUse() {
        val vault = shelf()
        val created = vault.add("Title", "code")!!
        assertEquals(0.0, vault.frecencyScore(created, BASE_TIME), 0.0)
        assertEquals(0.0, vault.frecencyScore(created.id, BASE_TIME)!!, 0.0)

        vault.recordUse(created.id, BASE_TIME)
        val fresh = requireSnippet(vault, created.id)
        assertClose(1.0 + ln(2.0), vault.frecencyScore(fresh, BASE_TIME))
        assertNull(vault.frecencyScore("missing", BASE_TIME))
    }

    @Test
    fun frecencyScore_decaysByHalfEveryHalfLifeWithAFloor() {
        val vault = shelf()
        val created = vault.add("Title", "code")!!
        vault.recordUse(created.id, BASE_TIME)
        val used = requireSnippet(vault, created.id)
        val frequency = 1.0 + ln(2.0)
        val floor = SpatialCodeSnippetShelf.MIN_RECENCY_WEIGHT
        val halfLife = SpatialCodeSnippetShelf.RECENCY_HALF_LIFE_MS
        assertEquals(DAY_MS * 7L, halfLife)

        val fresh = vault.frecencyScore(used, BASE_TIME)
        assertClose(frequency, fresh)

        val oneHalfLife = vault.frecencyScore(used, BASE_TIME + halfLife)
        assertClose(frequency * (floor + (1.0 - floor) * 0.5), oneHalfLife)
        assertTrue(oneHalfLife < fresh)

        val twoHalfLives = vault.frecencyScore(used, BASE_TIME + 2L * halfLife)
        assertClose(frequency * (floor + (1.0 - floor) * 0.25), twoHalfLives)
        assertTrue(twoHalfLives < oneHalfLife)

        val ancient = vault.frecencyScore(used, BASE_TIME + 500L * DAY_MS)
        assertTrue(ancient >= frequency * floor - 1e-12)
        assertTrue(ancient <= frequency * (floor + 1e-9))
        assertTrue(ancient > 0.0)

        // Future last-use timestamps (clock skew) clamp to full recency.
        val future = requireSnippet(vault, created.id).copy(lastUsedAtMs = BASE_TIME + DAY_MS)
        assertClose(frequency, vault.frecencyScore(future, BASE_TIME))
    }

    @Test
    fun frecencyScore_fallsBackToUpdatedAtThenFloorForImportedSnippets() {
        val vault = shelf()
        val noTimestamps = CodeSnippet(
            id = "imported",
            title = "Imported",
            code = "echo hi",
            useCount = 3,
            updatedAtMs = 0L,
            lastUsedAtMs = null,
        )
        val frequency = 1.0 + ln(4.0)
        assertClose(frequency * SpatialCodeSnippetShelf.MIN_RECENCY_WEIGHT, vault.frecencyScore(noTimestamps, BASE_TIME))

        val updatedFallback = noTimestamps.copy(updatedAtMs = BASE_TIME - DAY_MS * 7L)
        val expected = frequency * (SpatialCodeSnippetShelf.MIN_RECENCY_WEIGHT +
            (1.0 - SpatialCodeSnippetShelf.MIN_RECENCY_WEIGHT) * 0.5)
        assertClose(expected, vault.frecencyScore(updatedFallback, BASE_TIME))

        val lastUsedWins = updatedFallback.copy(lastUsedAtMs = BASE_TIME)
        assertClose(frequency, vault.frecencyScore(lastUsedWins, BASE_TIME))

        val zeroUses = noTimestamps.copy(useCount = 0, lastUsedAtMs = BASE_TIME)
        assertEquals(0.0, vault.frecencyScore(zeroUses, BASE_TIME), 0.0)
    }

    @Test
    fun rankedSnippets_moreRecentUseWinsAtEqualFrequency() {
        val vault = shelf()
        val older = vault.add("Older", "code a")!!
        val recent = vault.add("Recent", "code b")!!
        val oldest = vault.add("Oldest", "code c")!!
        val unused = vault.add("Unused", "code d")!!

        vault.recordUse(older.id, BASE_TIME - 6L * DAY_MS)
        vault.recordUse(recent.id, BASE_TIME - HOUR_MS)
        vault.recordUse(oldest.id, BASE_TIME - 20L * DAY_MS)

        val ranked = vault.rankedSnippets(nowMillis = BASE_TIME)
        assertEquals(listOf(recent.id, older.id, oldest.id, unused.id), ranked.map { it.id })
        assertTrue(vault.frecencyScore(recent.id, BASE_TIME)!! > vault.frecencyScore(older.id, BASE_TIME)!!)
        assertTrue(vault.frecencyScore(older.id, BASE_TIME)!! > vault.frecencyScore(oldest.id, BASE_TIME)!!)
        assertTrue(vault.frecencyScore(oldest.id, BASE_TIME)!! > 0.0)
        assertEquals(0.0, vault.frecencyScore(unused.id, BASE_TIME)!!, 0.0)
    }

    @Test
    fun rankedSnippets_moreFrequentUseWinsAtEqualRecency() {
        val vault = shelf()
        val frequent = vault.add("Frequent", "code a")!!
        val once = vault.add("Once", "code b")!!
        val unused = vault.add("Unused", "code c")!!

        repeat(5) { vault.recordUse(frequent.id, BASE_TIME) }
        vault.recordUse(once.id, BASE_TIME)

        val ranked = vault.rankedSnippets(nowMillis = BASE_TIME)
        assertEquals(listOf(frequent.id, once.id, unused.id), ranked.map { it.id })
        assertClose(1.0 + ln(6.0), vault.frecencyScore(frequent.id, BASE_TIME)!!)
        assertClose(1.0 + ln(2.0), vault.frecencyScore(once.id, BASE_TIME)!!)
    }

    @Test
    fun rankedSnippets_combinesFrequencyAndRecencyInsteadOfSortingByOneAlone() {
        val vault = shelf()
        val recentOnce = vault.add("Recent once", "a")!!
        val ancientTen = vault.add("Ancient ten", "b")!!
        val unused = vault.add("Unused", "c")!!

        vault.recordUse(recentOnce.id, BASE_TIME - HOUR_MS)
        repeat(10) { vault.recordUse(ancientTen.id, BASE_TIME - 60L * DAY_MS) }

        val ranked = vault.rankedSnippets(nowMillis = BASE_TIME)
        // Recency still loses to a large enough frequency gap at these settings:
        // ancientTen = (1 + ln 11) * ~0.0525 ≈ 0.178 < recentOnce = 1 + ln 2 ≈ 1.693.
        assertTrue(vault.frecencyScore(recentOnce.id, BASE_TIME)!! > vault.frecencyScore(ancientTen.id, BASE_TIME)!!)
        assertEquals(listOf(recentOnce.id, ancientTen.id, unused.id), ranked.map { it.id })

        // A week later the recent snippet has decayed but is still ahead; far in
        // the future both are dominated by the floor, where 10 uses beat 1 use.
        val farFuture = BASE_TIME + 500L * DAY_MS
        val futureRanked = vault.rankedSnippets(nowMillis = farFuture)
        assertEquals(listOf(ancientTen.id, recentOnce.id, unused.id), futureRanked.map { it.id })
    }

    @Test
    fun rankedSnippets_tiesBreakByFavoriteThenTitleAndId() {
        val vault = shelf()
        val zeta = vault.add("zeta", "a")!!
        val alpha = vault.add("Alpha", "b")!!
        val betaFavorite = vault.add("beta", "c")!!
        vault.favorite(betaFavorite.id, true)

        // All unused (score 0): favorite first, then case-insensitive title.
        assertEquals(
            listOf(betaFavorite.id, alpha.id, zeta.id),
            vault.rankedSnippets(nowMillis = BASE_TIME).map { it.id },
        )

        // Same use stats: favorite still breaks the frecency tie.
        vault.recordUse(zeta.id, BASE_TIME)
        vault.recordUse(alpha.id, BASE_TIME)
        vault.recordUse(betaFavorite.id, BASE_TIME)
        assertEquals(
            listOf(betaFavorite.id, alpha.id, zeta.id),
            vault.rankedSnippets(nowMillis = BASE_TIME).map { it.id },
        )
    }

    @Test
    fun rankedSnippets_appliesFiltersLimitAndClockDrivenOrder() {
        val sample = sampleVault()
        val vault = sample.shelf
        vault.recordUse(sample.kotlin.id, BASE_TIME - 4L * DAY_MS)
        vault.recordUse(sample.adb.id, BASE_TIME - 2L * DAY_MS)
        vault.recordUse(sample.blood.id, BASE_TIME - DAY_MS)

        val all = vault.rankedSnippets(nowMillis = BASE_TIME)
        assertEquals(sample.blood.id, all.first().id)
        assertEquals(4, all.size)

        assertEquals(
            listOf(sample.blood.id, sample.adb.id),
            vault.rankedSnippets(nowMillis = BASE_TIME, limit = 2).map { it.id },
        )
        assertTrue(vault.rankedSnippets(nowMillis = BASE_TIME, limit = 0).isEmpty())
        assertTrue(vault.rankedSnippets(nowMillis = BASE_TIME, limit = -3).isEmpty())
        assertEquals(all.map { it.id }, vault.rankedSnippets(nowMillis = BASE_TIME, limit = 99).map { it.id })

        // Filters run before ranking.
        val favorites = vault.rankedSnippets(nowMillis = BASE_TIME, favoriteOnly = true)
        assertEquals(listOf(sample.blood.id, sample.git.id), favorites.map { it.id })
        assertEquals(
            listOf(sample.adb.id),
            vault.rankedSnippets(nowMillis = BASE_TIME, tag = "deploy").map { it.id },
        )
        assertEquals(
            listOf(sample.blood.id, sample.adb.id),
            vault.rankedSnippets(nowMillis = BASE_TIME, query = "e", limit = 2).map { it.id },
        )
        assertEquals(
            listOf(sample.kotlin.id),
            vault.rankedSnippets(nowMillis = BASE_TIME, language = SnippetLanguage.KOTLIN).map { it.id },
        )
        assertTrue(vault.rankedSnippets(nowMillis = BASE_TIME, tag = "missing").isEmpty())

        // The default nowMillis also comes from the injected clock.
        now = BASE_TIME
        assertEquals(all.map { it.id }, vault.rankedSnippets().map { it.id })
    }

    @Test
    fun recordUse_dynamicallyReshufflesRankedSnippets() {
        val vault = shelf()
        val alpha = vault.add("Alpha", "a")!!
        val beta = vault.add("Beta", "b")!!
        val gamma = vault.add("Gamma", "c")!!

        assertEquals(
            listOf(alpha.id, beta.id, gamma.id),
            vault.rankedSnippets(nowMillis = BASE_TIME).map { it.id },
        )

        vault.recordUse(gamma.id, BASE_TIME - HOUR_MS)
        assertEquals(
            listOf(gamma.id, alpha.id, beta.id),
            vault.rankedSnippets(nowMillis = BASE_TIME).map { it.id },
        )

        vault.recordUse(alpha.id, BASE_TIME)
        vault.recordUse(alpha.id, BASE_TIME)
        assertEquals(
            listOf(alpha.id, gamma.id, beta.id),
            vault.rankedSnippets(nowMillis = BASE_TIME).map { it.id },
        )
        assertTrue(vault.frecencyScore(alpha.id, BASE_TIME)!! > vault.frecencyScore(gamma.id, BASE_TIME)!!)
    }

    // ── JSON export / import ───────────────────────────────────────────────

    private fun successfulImport(result: SnippetImportResult): SnippetImportResult.Success {
        assertTrue("expected Success but was $result", result is SnippetImportResult.Success)
        return result as SnippetImportResult.Success
    }

    private fun failedImport(result: SnippetImportResult): SnippetImportResult.Failure {
        assertTrue("expected Failure but was $result", result is SnippetImportResult.Failure)
        return result as SnippetImportResult.Failure
    }

    @Test
    fun exportJson_writesVersionedEnvelopeAndRoundTripsAllFields() {
        val source = shelf(seedDefaults = true)
        val added = source.add(
            title = "Deploy",
            code = "adb install -r {{apk}}",
            language = SnippetLanguage.ADB,
            description = "Install debug build",
            tags = listOf("Deploy", "#adb"),
            favorite = true,
            nowMillis = BASE_TIME + 100L,
        )!!
        source.recordUse("seed-blood-check", BASE_TIME + 200L)
        source.recordUse(added.id, BASE_TIME + 300L)

        val pretty = source.exportJson(pretty = true, nowMillis = BASE_TIME + 400L)
        val compact = source.exportJson(pretty = false, nowMillis = BASE_TIME + 400L)
        assertTrue(pretty.contains("\n"))
        assertFalse(compact.contains("\n"))

        val root = Json.parseToJsonElement(pretty).jsonObject
        assertEquals(1, root.getValue("schemaVersion").jsonPrimitive.int)
        assertEquals(BASE_TIME + 400L, root.getValue("exportedAtMs").jsonPrimitive.long)
        assertEquals(source.snippets.size, root.getValue("snippets").jsonArray.size)

        val decodedPretty = Json.decodeFromString<SnippetShelfBackup>(pretty)
        val decodedCompact = Json.decodeFromString<SnippetShelfBackup>(compact)
        assertEquals(decodedPretty, decodedCompact)
        assertEquals(source.snippets, decodedPretty.snippets)
        assertEquals(BASE_TIME + 400L, decodedPretty.exportedAtMs)

        val restored = shelf(seedDefaults = false)
        val result = successfulImport(restored.importJson(pretty))
        assertEquals(SnippetImportMode.MERGE, result.mode)
        assertEquals(source.snippets.size, result.imported)
        assertEquals(0, result.updated)
        assertEquals(0, result.skipped)
        assertEquals(source.snippets.size, result.total)
        assertEquals(source.snippets, restored.snippets)
        assertEquals(source.state.value, restored.state.value)

        // Export -> import into another fresh shelf also round-trips compact form.
        val restoredCompact = shelf(seedDefaults = false)
        successfulImport(restoredCompact.importJson(compact, nowMillis = BASE_TIME + 999L))
        assertEquals(source.snippets, restoredCompact.snippets)
    }

    @Test
    fun exportJson_roundTripsSpecialCharactersAndUnicode() {
        val source = shelf()
        val code = "echo \"hello $1 \\\\ {{name}}\" && echo '日本語 🚀' // ünïcode\nline2"
        val created = source.add(
            title = "Quote \" and backslash \\ and tab\t",
            code = code,
            language = SnippetLanguage.SHELL,
            description = "desc with \"quotes\" and\nnewlines",
            tags = listOf("émoji", "tag-two"),
            nowMillis = 55L,
        )!!
        // Titles collapse whitespace (the trailing tab becomes a single space, then trim).
        assertEquals("Quote \" and backslash \\ and tab", created.title)
        val json = source.exportJson(nowMillis = 66L)
        val restored = shelf()
        successfulImport(restored.importJson(json))
        val copy = restored.get(created.id)!!
        assertEquals(created, copy)
        assertEquals("Quote \" and backslash \\ and tab", copy.title)
        assertEquals(code, copy.code)
        assertEquals(listOf("émoji", "tag-two"), copy.tags)
    }

    @Test
    fun exportJson_emptyShelfProducesValidEmptyBackup() {
        val empty = shelf()
        val json = empty.exportJson(nowMillis = 42L)
        val backup = Json.decodeFromString<SnippetShelfBackup>(json)
        assertEquals(SpatialCodeSnippetShelf.BACKUP_SCHEMA_VERSION, backup.schemaVersion)
        assertEquals(42L, backup.exportedAtMs)
        assertTrue(backup.snippets.isEmpty())

        val target = shelf(seedDefaults = true)
        val result = successfulImport(target.importJson(json, mode = SnippetImportMode.REPLACE))
        assertTrue(target.snippets.isEmpty())
        assertEquals(0, result.total)
        assertEquals(0, result.imported)
    }

    private fun backupJson(vararg snippets: CodeSnippet, exportedAtMs: Long = BASE_TIME): String =
        Json { encodeDefaults = true }.encodeToString(
            SnippetShelfBackup(
                schemaVersion = SpatialCodeSnippetShelf.BACKUP_SCHEMA_VERSION,
                exportedAtMs = exportedAtMs,
                snippets = snippets.toList(),
            ),
        )

    @Test
    fun importJson_mergeAddsNewReplacesNewerAndSkipsOlderOrEqual() {
        val target = shelf()
        successfulImport(
            target.importBackup(
                SnippetShelfBackup(
                    snippets = listOf(
                        CodeSnippet(id = "a", title = "A old", code = "a()", language = SnippetLanguage.SHELL, createdAtMs = 10L, updatedAtMs = 100L),
                        CodeSnippet(id = "d", title = "D keep", code = "d()", language = SnippetLanguage.GIT, createdAtMs = 10L, updatedAtMs = 100L),
                    ),
                ),
            ),
        )

        val payload = backupJson(
            CodeSnippet(id = "a", title = "A new", code = "a(1)", language = SnippetLanguage.KOTLIN, tags = listOf("#New"), createdAtMs = 10L, updatedAtMs = 200L),
            CodeSnippet(id = "d", title = "D stale", code = "d(2)", language = SnippetLanguage.GIT, createdAtMs = 10L, updatedAtMs = 100L),
            CodeSnippet(id = "e", title = "E new", code = "e()", language = SnippetLanguage.BLOOD, createdAtMs = 20L, updatedAtMs = 50L),
            CodeSnippet(id = "f", title = "F new", code = "f()", language = SnippetLanguage.JSON, createdAtMs = 20L, updatedAtMs = 40L),
        )
        val result = successfulImport(target.importJson(payload, mode = SnippetImportMode.MERGE, nowMillis = BASE_TIME))
        assertEquals(SnippetImportMode.MERGE, result.mode)
        assertEquals(2, result.imported)
        assertEquals(1, result.updated)
        assertEquals(1, result.skipped)
        assertEquals(4, result.total)
        assertEquals(listOf("a", "d", "e", "f"), target.snippets.map { it.id })

        val a = requireSnippet(target, "a")
        assertEquals("A new", a.title)
        assertEquals("a(1)", a.code)
        assertEquals(SnippetLanguage.KOTLIN, a.language)
        assertEquals(listOf("new"), a.tags)
        assertEquals(200L, a.updatedAtMs)
        assertEquals(10L, a.createdAtMs)
        assertEquals("D keep", requireSnippet(target, "d").title)
        assertEquals("e()", requireSnippet(target, "e").code)
        assertEquals("f()", requireSnippet(target, "f").code)

        // Merging an older revision of an existing id is a no-op.
        val stalePayload = backupJson(
            CodeSnippet(id = "a", title = "A older", code = "a(0)", createdAtMs = 10L, updatedAtMs = 150L),
        )
        val stale = successfulImport(target.importJson(stalePayload, nowMillis = BASE_TIME))
        assertEquals(0, stale.imported)
        assertEquals(0, stale.updated)
        assertEquals(1, stale.skipped)
        assertEquals(4, stale.total)
        assertEquals("A new", requireSnippet(target, "a").title)
    }

    @Test
    fun importJson_mergeSameBackupIsIdempotent() {
        val source = shelf(seedDefaults = true)
        source.recordUse("seed-git-log", BASE_TIME - HOUR_MS)
        source.favorite("seed-adb-install", true)
        val json = source.exportJson(nowMillis = BASE_TIME)
        val before = source.snippets

        val result = successfulImport(source.importJson(json, mode = SnippetImportMode.MERGE, nowMillis = BASE_TIME + 10_000L))
        assertEquals(0, result.imported)
        assertEquals(0, result.updated)
        assertEquals(before.size, result.skipped)
        assertEquals(before.size, result.total)
        assertEquals(before, source.snippets)
    }

    @Test
    fun importJson_mergeHandlesDuplicateIdsWithinSinglePayload() {
        val target = shelf()
        val payload = backupJson(
            CodeSnippet(id = "x", title = "First", code = "first()", createdAtMs = 1L, updatedAtMs = 100L),
            CodeSnippet(id = "x", title = "Second", code = "second()", createdAtMs = 1L, updatedAtMs = 200L),
            CodeSnippet(id = "x", title = "Stale third", code = "third()", createdAtMs = 1L, updatedAtMs = 150L),
        )
        val result = successfulImport(target.importJson(payload, nowMillis = BASE_TIME))
        assertEquals(1, result.imported)
        assertEquals(1, result.updated)
        assertEquals(1, result.skipped)
        assertEquals(1, result.total)
        assertEquals("Second", requireSnippet(target, "x").title)
        assertEquals("second()", requireSnippet(target, "x").code)
    }

    @Test
    fun importJson_replaceRebuildsShelfAndDropsExistingSnippets() {
        val target = shelf(seedDefaults = true)
        val originalCount = target.snippets.size
        assertTrue(originalCount > 2)

        val payload = backupJson(
            CodeSnippet(id = "only-1", title = "Only one", code = "one()", language = SnippetLanguage.BLOOD, tags = listOf("#A"), createdAtMs = 5L, updatedAtMs = 6L),
            CodeSnippet(id = "only-2", title = "Only two", code = "two()", language = SnippetLanguage.KOTLIN, createdAtMs = 7L, updatedAtMs = 8L),
        )
        val result = successfulImport(target.importJson(payload, mode = SnippetImportMode.REPLACE, nowMillis = BASE_TIME))
        assertEquals(SnippetImportMode.REPLACE, result.mode)
        assertEquals(2, result.imported)
        assertEquals(0, result.updated)
        assertEquals(0, result.skipped)
        assertEquals(2, result.total)
        assertEquals(listOf("only-1", "only-2"), target.snippets.map { it.id })
        assertNull(target.get("seed-blood-check"))
        assertEquals(listOf("a"), requireSnippet(target, "only-1").tags)

        // Duplicate ids within a replace payload: later entries win, in order.
        val duplicates = backupJson(
            CodeSnippet(id = "dup", title = "First", code = "first()", createdAtMs = 1L, updatedAtMs = 100L),
            CodeSnippet(id = "other", title = "Other", code = "other()", createdAtMs = 1L, updatedAtMs = 50L),
            CodeSnippet(id = "dup", title = "Second", code = "second()", createdAtMs = 1L, updatedAtMs = 90L),
        )
        val deduped = successfulImport(target.importJson(duplicates, mode = SnippetImportMode.REPLACE, nowMillis = BASE_TIME))
        assertEquals(2, deduped.imported)
        assertEquals(1, deduped.updated)
        assertEquals(0, deduped.skipped)
        assertEquals(2, deduped.total)
        assertEquals(listOf("dup", "other"), target.snippets.map { it.id })
        assertEquals("Second", requireSnippet(target, "dup").title)
    }

    @Test
    fun importBackup_skipsInvalidEntriesAndNormalizesFields() {
        val target = shelf()
        val payload = SnippetShelfBackup(
            snippets = listOf(
                CodeSnippet(id = "bad-title", title = "   ", code = "code()"),
                CodeSnippet(id = "bad-code", title = "Title", code = " \n\t "),
                CodeSnippet(
                    id = "  good  ",
                    title = "  Spaced   title  ",
                    code = "adb install -r {{apk}}",
                    description = "  description  ",
                    language = SnippetLanguage.ADB,
                    tags = listOf("#Deploy", "deploy", " ", "#"),
                    favorite = true,
                    useCount = -7,
                    createdAtMs = -1L,
                    updatedAtMs = 0L,
                    lastUsedAtMs = -5L,
                ),
                CodeSnippet(
                    id = "   ",
                    title = "Generated id",
                    code = "echo generated",
                    language = SnippetLanguage.SHELL,
                    createdAtMs = 0L,
                    updatedAtMs = 0L,
                ),
            ),
        )
        val result = successfulImport(
            target.importBackup(payload, mode = SnippetImportMode.MERGE, nowMillis = 7_000L),
        )
        assertEquals(2, result.imported)
        assertEquals(0, result.updated)
        assertEquals(2, result.skipped)
        assertEquals(2, result.total)

        val good = requireSnippet(target, "good")
        assertEquals("Spaced title", good.title)
        assertEquals("adb install -r {{apk}}", good.code)
        assertEquals("description", good.description)
        assertEquals(SnippetLanguage.ADB, good.language)
        assertEquals(listOf("deploy"), good.tags)
        assertTrue(good.favorite)
        assertEquals(0, good.useCount)
        assertEquals(7_000L, good.createdAtMs)
        assertEquals(7_000L, good.updatedAtMs)
        assertNull(good.lastUsedAtMs)

        val generated = requireSnippet(target, "snip-1")
        assertEquals("Generated id", generated.title)
        assertEquals(7_000L, generated.createdAtMs)
        assertEquals(7_000L, generated.updatedAtMs)
        assertNull(target.get("   "))
        assertNull(target.get("bad-title"))
        assertNull(target.get("bad-code"))
    }

    @Test
    fun importJson_generatesCollisionFreeIdsForBlankIds() {
        val target = SpatialCodeSnippetShelf(
            clock = { now },
            idGenerator = { "snip-1" },
            seedDefaults = false,
        )
        val existing = target.add("Existing", "code")!!
        assertEquals("snip-1", existing.id)

        val payload = backupJson(
            CodeSnippet(id = "  ", title = "Blank one", code = "one()"),
            CodeSnippet(id = "", title = "Blank two", code = "two()"),
        )
        val result = successfulImport(target.importJson(payload, nowMillis = 500L))
        assertEquals(2, result.imported)
        assertEquals(3, result.total)
        assertEquals(listOf("snip-1", "snip-1-2", "snip-1-3"), target.snippets.map { it.id })
        assertEquals("Blank one", requireSnippet(target, "snip-1-2").title)
        assertEquals("Blank two", requireSnippet(target, "snip-1-3").title)
    }

    @Test
    fun importJson_toleratesUnknownLanguageAliasesUnknownFieldsAndMissingFields() {
        val payload = """
            {
              "schemaVersion": 1,
              "exportedAtMs": 123,
              "futureTopLevelField": {"nested": true},
              "snippets": [
                {"id": "u1", "title": "Unknown lang", "code": "???", "language": "BRAINFORTH", "extra": 42},
                {"id": "u2", "title": "Bash alias", "code": "echo hi", "language": "bash", "tags": ["#One"]},
                {"id": "u3", "title": "Missing code"},
                {"id": "u4", "title": "Kotlin", "code": "val x = 1", "language": "KT"}
              ]
            }
        """.trimIndent()
        val target = shelf()
        val result = successfulImport(target.importJson(payload, nowMillis = 9_000L))
        assertEquals(3, result.imported)
        assertEquals(0, result.updated)
        assertEquals(1, result.skipped)
        assertEquals(3, result.total)
        assertEquals(listOf("u1", "u2", "u4"), target.snippets.map { it.id })

        val u1 = requireSnippet(target, "u1")
        assertEquals(SnippetLanguage.OTHER, u1.language)
        assertEquals("???", u1.code)
        assertTrue(u1.tags.isEmpty())
        assertFalse(u1.favorite)
        assertEquals(0, u1.useCount)
        assertEquals(9_000L, u1.createdAtMs)
        assertEquals(9_000L, u1.updatedAtMs)
        assertNull(u1.lastUsedAtMs)

        assertEquals(SnippetLanguage.SHELL, requireSnippet(target, "u2").language)
        assertEquals(listOf("one"), requireSnippet(target, "u2").tags)
        assertEquals(SnippetLanguage.KOTLIN, requireSnippet(target, "u4").language)
        assertNull(target.get("u3"))
    }

    @Test
    fun importJson_failuresLeaveShelfUntouchedAndReturnReadableErrors() {
        val target = shelf()
        val existing = target.add("Existing", "echo hi", nowMillis = 10L)!!
        val before = target.snippets

        fun assertFailure(json: String): SnippetImportResult.Failure {
            val failure = failedImport(target.importJson(json, nowMillis = 999L))
            assertTrue("error should be non-blank", failure.error.isNotBlank())
            assertEquals(before, target.snippets)
            return failure
        }

        assertFailure("")
        assertFailure("   \n ")
        assertFailure("{not json")
        assertFailure("[]")
        assertFailure("\"just a string\"")
        assertFailure("""{"schemaVersion": 2, "snippets": []}""")
        assertFailure("""{"schemaVersion": 0, "snippets": []}""")
        assertFailure("""{"schemaVersion": -1, "snippets": []}""")
        assertFailure("""{"schemaVersion": 99, "snippets": [{"id":"a","title":"t","code":"c"}]}""")
        assertFailure("""{"schemaVersion": "one", "snippets": []}""")
        assertFailure("""{"snippets": [{"id":"a","title":"t","code":"c","language":123}]}""")
        assertFailure("""{"snippets": "not-an-array"}""")

        val schemaFailure = assertFailure("""{"schemaVersion": 2, "snippets": []}""")
        assertTrue(schemaFailure.error.contains("schema", ignoreCase = true))

        assertEquals(listOf(existing), target.snippets)
        assertEquals(existing, target.get(existing.id))

        val directFailure = failedImport(
            target.importBackup(SnippetShelfBackup(schemaVersion = 5, snippets = emptyList())),
        )
        assertTrue(directFailure.error.contains("5"))
        assertEquals(before, target.snippets)
    }

    @Test
    fun importJson_emptyObjectIsAcceptedAsEmptyBackup() {
        val target = shelf()
        val existing = target.add("Existing", "echo hi", nowMillis = 10L)!!
        val result = successfulImport(target.importJson("{}", nowMillis = 500L))
        assertEquals(0, result.imported)
        assertEquals(0, result.updated)
        assertEquals(0, result.skipped)
        assertEquals(1, result.total)
        assertEquals(listOf(existing), target.snippets)
    }

    // ── Syntax tokenizer ───────────────────────────────────────────────────

    private fun assertSpansTile(source: String, spans: List<SyntaxSpan>) {
        assertEquals(source, spans.joinToString("") { it.text })
        var expectedStart = 0
        for (span in spans) {
            assertTrue("span text must not be empty", span.text.isNotEmpty())
            assertEquals(expectedStart, span.start)
            assertEquals(span.start + span.text.length, span.end)
            assertEquals(span.text.length, span.length)
            expectedStart = span.end
        }
        assertEquals(source.length, expectedStart)
        for (index in 1 until spans.size) {
            val previous = spans[index - 1]
            val current = spans[index]
            assertTrue(previous.end <= current.start)
            assertNotEquals("adjacent spans of the same kind should merge", previous.kind, current.kind)
        }
    }

    private fun assertTokens(
        source: String,
        language: SnippetLanguage,
        vararg expected: Pair<String, SyntaxSpanKind>,
    ) {
        val spans = SnippetSyntaxTokenizer.tokenize(source, language)
        assertEquals(expected.toList(), spans.map { it.text to it.kind })
        assertSpansTile(source, spans)
    }

    @Test
    fun tokenize_kotlinHighlightsKeywordsCommentsStringsAndNumbers() {
        val source = "fun greet(name: String) = \"Hi \$name\" // note\nval n = 42 /* block\ncomment */\nfun other() = 1.5"
        assertTokens(
            source,
            SnippetLanguage.KOTLIN,
            "fun" to SyntaxSpanKind.KEYWORD,
            " greet(name: String) = " to SyntaxSpanKind.PLAIN,
            "\"Hi \$name\"" to SyntaxSpanKind.STRING,
            " " to SyntaxSpanKind.PLAIN,
            "// note" to SyntaxSpanKind.COMMENT,
            "\n" to SyntaxSpanKind.PLAIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " n = " to SyntaxSpanKind.PLAIN,
            "42" to SyntaxSpanKind.NUMBER,
            " " to SyntaxSpanKind.PLAIN,
            "/* block\ncomment */" to SyntaxSpanKind.COMMENT,
            "\n" to SyntaxSpanKind.PLAIN,
            "fun" to SyntaxSpanKind.KEYWORD,
            " other() = " to SyntaxSpanKind.PLAIN,
            "1.5" to SyntaxSpanKind.NUMBER,
        )
    }

    @Test
    fun tokenize_kotlinSupportsNestedBlockCommentsAndRawTripleQuotedStrings() {
        val source = "/* outer /* inner */ still outer */ val s = \"\"\"raw \"quoted\" // not comment\nline2\"\"\" + 'x'"
        assertTokens(
            source,
            SnippetLanguage.KOTLIN,
            "/* outer /* inner */ still outer */" to SyntaxSpanKind.COMMENT,
            " " to SyntaxSpanKind.PLAIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " s = " to SyntaxSpanKind.PLAIN,
            "\"\"\"raw \"quoted\" // not comment\nline2\"\"\"" to SyntaxSpanKind.STRING,
            " + " to SyntaxSpanKind.PLAIN,
            "'x'" to SyntaxSpanKind.STRING,
        )
    }

    @Test
    fun tokenize_identifiersContainingKeywordsStayPlainAndKeywordsInStringsCommentsAreIgnored() {
        assertTokens(
            "val functional = returnValue + iffy + val_",
            SnippetLanguage.KOTLIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " functional = returnValue + iffy + val_" to SyntaxSpanKind.PLAIN,
        )
        assertTokens(
            "val s = \"val fun\" // val fun",
            SnippetLanguage.KOTLIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " s = " to SyntaxSpanKind.PLAIN,
            "\"val fun\"" to SyntaxSpanKind.STRING,
            " " to SyntaxSpanKind.PLAIN,
            "// val fun" to SyntaxSpanKind.COMMENT,
        )
    }

    @Test
    fun tokenize_handlesEscapedQuotesAndUnterminatedStrings() {
        assertTokens(
            "val s = \"a\\\"b\" // c",
            SnippetLanguage.KOTLIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " s = " to SyntaxSpanKind.PLAIN,
            "\"a\\\"b\"" to SyntaxSpanKind.STRING,
            " " to SyntaxSpanKind.PLAIN,
            "// c" to SyntaxSpanKind.COMMENT,
        )

        // Unterminated single-line string ends at the newline so the next line recovers.
        assertTokens(
            "val s = \"abc\ndef",
            SnippetLanguage.KOTLIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " s = " to SyntaxSpanKind.PLAIN,
            "\"abc" to SyntaxSpanKind.STRING,
            "\ndef" to SyntaxSpanKind.PLAIN,
        )

        // Unterminated string at EOF is one trailing STRING span.
        assertTokens("\"abc", SnippetLanguage.KOTLIN, "\"abc" to SyntaxSpanKind.STRING)
    }

    @Test
    fun tokenize_unterminatedBlockCommentsConsumeToEndOfInput() {
        assertTokens(
            "val x = 1 /* never closed\nval y = 2",
            SnippetLanguage.KOTLIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " x = " to SyntaxSpanKind.PLAIN,
            "1" to SyntaxSpanKind.NUMBER,
            " " to SyntaxSpanKind.PLAIN,
            "/* never closed\nval y = 2" to SyntaxSpanKind.COMMENT,
        )
        assertTokens(
            "/* a /* b */",
            SnippetLanguage.KOTLIN,
            "/* a /* b */" to SyntaxSpanKind.COMMENT,
        )
    }

    @Test
    fun tokenize_shellHighlightsHashCommentsAndQuotedStrings() {
        val source = "# deploy\necho \"Hello # not comment\" && adb install -r 'app 1.apk' # trailing\necho \"a\\\"b\" # done"
        assertTokens(
            source,
            SnippetLanguage.SHELL,
            "# deploy" to SyntaxSpanKind.COMMENT,
            "\n" to SyntaxSpanKind.PLAIN,
            "echo" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "\"Hello # not comment\"" to SyntaxSpanKind.STRING,
            " && adb install -r " to SyntaxSpanKind.PLAIN,
            "'app 1.apk'" to SyntaxSpanKind.STRING,
            " " to SyntaxSpanKind.PLAIN,
            "# trailing" to SyntaxSpanKind.COMMENT,
            "\n" to SyntaxSpanKind.PLAIN,
            "echo" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "\"a\\\"b\"" to SyntaxSpanKind.STRING,
            " " to SyntaxSpanKind.PLAIN,
            "# done" to SyntaxSpanKind.COMMENT,
        )
    }

    @Test
    fun tokenize_gitAndAdbHighlightCommandsAndSkipFlags() {
        assertTokens(
            "git log --oneline -n 20 # recent",
            SnippetLanguage.GIT,
            "git" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "log" to SyntaxSpanKind.KEYWORD,
            " --oneline -n " to SyntaxSpanKind.PLAIN,
            "20" to SyntaxSpanKind.NUMBER,
            " " to SyntaxSpanKind.PLAIN,
            "# recent" to SyntaxSpanKind.COMMENT,
        )
        assertTokens(
            "git reset --soft HEAD~2",
            SnippetLanguage.GIT,
            "git" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "reset" to SyntaxSpanKind.KEYWORD,
            " --soft HEAD~" to SyntaxSpanKind.PLAIN,
            "2" to SyntaxSpanKind.NUMBER,
        )
        assertTokens(
            "adb shell dumpsys meminfo com.bloodaura # mem",
            SnippetLanguage.ADB,
            "adb" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "shell" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "dumpsys" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "meminfo" to SyntaxSpanKind.KEYWORD,
            " com.bloodaura " to SyntaxSpanKind.PLAIN,
            "# mem" to SyntaxSpanKind.COMMENT,
        )
    }

    @Test
    fun tokenize_jsonHighlightsStringsBooleansNullAndNumbers() {
        val source = "{\"ok\": true, \"n\": -12.5, \"s\": \"text # not comment // nor\", \"none\": null, \"nested\": [false, 0]}"
        assertTokens(
            source,
            SnippetLanguage.JSON,
            "{" to SyntaxSpanKind.PLAIN,
            "\"ok\"" to SyntaxSpanKind.STRING,
            ": " to SyntaxSpanKind.PLAIN,
            "true" to SyntaxSpanKind.KEYWORD,
            ", " to SyntaxSpanKind.PLAIN,
            "\"n\"" to SyntaxSpanKind.STRING,
            ": -" to SyntaxSpanKind.PLAIN,
            "12.5" to SyntaxSpanKind.NUMBER,
            ", " to SyntaxSpanKind.PLAIN,
            "\"s\"" to SyntaxSpanKind.STRING,
            ": " to SyntaxSpanKind.PLAIN,
            "\"text # not comment // nor\"" to SyntaxSpanKind.STRING,
            ", " to SyntaxSpanKind.PLAIN,
            "\"none\"" to SyntaxSpanKind.STRING,
            ": " to SyntaxSpanKind.PLAIN,
            "null" to SyntaxSpanKind.KEYWORD,
            ", " to SyntaxSpanKind.PLAIN,
            "\"nested\"" to SyntaxSpanKind.STRING,
            ": [" to SyntaxSpanKind.PLAIN,
            "false" to SyntaxSpanKind.KEYWORD,
            ", " to SyntaxSpanKind.PLAIN,
            "0" to SyntaxSpanKind.NUMBER,
            "]}" to SyntaxSpanKind.PLAIN,
        )
    }

    @Test
    fun tokenize_bloodHighlightsDocCommentsKeywordsStringsAndNumbers() {
        val source = "/// docs\npub fn step(h: u64) -> u64 {\n    let x = 0x2a\n    if x > 10 { return x }\n    \"str\"\n}"
        assertTokens(
            source,
            SnippetLanguage.BLOOD,
            "/// docs" to SyntaxSpanKind.COMMENT,
            "\n" to SyntaxSpanKind.PLAIN,
            "pub" to SyntaxSpanKind.KEYWORD,
            " " to SyntaxSpanKind.PLAIN,
            "fn" to SyntaxSpanKind.KEYWORD,
            " step(h: u64) -> u64 {\n    " to SyntaxSpanKind.PLAIN,
            "let" to SyntaxSpanKind.KEYWORD,
            " x = " to SyntaxSpanKind.PLAIN,
            "0" to SyntaxSpanKind.NUMBER,
            "x2a\n    " to SyntaxSpanKind.PLAIN,
            "if" to SyntaxSpanKind.KEYWORD,
            " x > " to SyntaxSpanKind.PLAIN,
            "10" to SyntaxSpanKind.NUMBER,
            " { " to SyntaxSpanKind.PLAIN,
            "return" to SyntaxSpanKind.KEYWORD,
            " x }\n    " to SyntaxSpanKind.PLAIN,
            "\"str\"" to SyntaxSpanKind.STRING,
            "\n}" to SyntaxSpanKind.PLAIN,
        )
    }

    @Test
    fun tokenize_plainTextOtherAndEmptyInput() {
        assertTrue(SnippetSyntaxTokenizer.tokenize("", SnippetLanguage.KOTLIN).isEmpty())
        assertTrue(SnippetSyntaxTokenizer.tokenize("", SnippetLanguage.TEXT).isEmpty())

        val plain = SnippetSyntaxTokenizer.tokenize("just plain text 123 // no \"quotes\"", SnippetLanguage.TEXT)
        assertEquals(1, plain.size)
        assertEquals("just plain text 123 // no \"quotes\"", plain.single().text)
        assertEquals(SyntaxSpanKind.PLAIN, plain.single().kind)
        assertEquals(0, plain.single().start)
        assertEquals(plain.single().text.length, plain.single().end)
        assertFalse(plain.single().isHighlighted)

        assertTokens(
            "namespace X // raw",
            SnippetLanguage.OTHER,
            "namespace X // raw" to SyntaxSpanKind.PLAIN,
        )
    }

    @Test
    fun tokenize_snippetOverloadUsesSnippetLanguage() {
        val kotlinSnippet = CodeSnippet(
            id = "k",
            title = "Kotlin",
            code = "val x = 1 // c",
            language = SnippetLanguage.KOTLIN,
        )
        assertTokens(
            kotlinSnippet.code,
            SnippetLanguage.KOTLIN,
            "val" to SyntaxSpanKind.KEYWORD,
            " x = " to SyntaxSpanKind.PLAIN,
            "1" to SyntaxSpanKind.NUMBER,
            " " to SyntaxSpanKind.PLAIN,
            "// c" to SyntaxSpanKind.COMMENT,
        )
        assertEquals(
            SnippetSyntaxTokenizer.tokenize(kotlinSnippet.code, SnippetLanguage.KOTLIN),
            SnippetSyntaxTokenizer.tokenize(kotlinSnippet),
        )
    }

    @Test
    fun tokenize_everySeedAndComplexSampleIsLosslessAndTilesInput() {
        val samples = SpatialCodeSnippetShelf.defaultSnippets(1L) + listOf(
            CodeSnippet(
                id = "complex-kotlin",
                title = "Complex",
                code = "/* a /* b */ c */ fun f() = \"\"\"x\n\"\"\" + '\\n' + 1.5e10 // tail",
                language = SnippetLanguage.KOTLIN,
            ),
            CodeSnippet(
                id = "complex-shell",
                title = "Complex shell",
                code = "if true; then echo 'unterminated\n# still a comment\n",
                language = SnippetLanguage.SHELL,
            ),
            CodeSnippet(
                id = "complex-json",
                title = "Complex JSON",
                code = "{\"a\": [1, 2.5e-3, -4, true, false, null, \"\\\"escaped\\\"\"]}",
                language = SnippetLanguage.JSON,
            ),
        )
        for (snippet in samples) {
            val spans = SnippetSyntaxTokenizer.tokenize(snippet)
            assertSpansTile(snippet.code, spans)
            assertTrue(spans.isNotEmpty())
            for (span in spans) {
                assertEquals(span.kind != SyntaxSpanKind.PLAIN, span.isHighlighted)
            }
        }
    }

    // ── Additive-optics card styling ───────────────────────────────────────

    @Test
    fun cardOptics_hasDistinctOpaqueVisibleGlyphColorsForEveryKind() {
        val colors = SyntaxSpanKind.entries.map { SnippetCardOptics.glyphArgbFor(it) }
        assertEquals(SyntaxSpanKind.entries.size, colors.toSet().size)
        for ((kind, color) in SyntaxSpanKind.entries.zip(colors)) {
            assertEquals("alpha for $kind", 0xFF, (color ushr 24) and 0xFF)
            assertFalse("$kind must be visible on additive optics", SnippetCardOptics.isAdditiveTransparent(color))
            val span = SyntaxSpan("x", kind, 0, 1)
            assertEquals(color, SnippetCardOptics.glyphArgbFor(span))
            assertTrue(span.isHighlighted == (kind != SyntaxSpanKind.PLAIN))
        }
        assertEquals(SnippetCardOptics.PLAIN_ARGB, SnippetCardOptics.glyphArgbFor(SyntaxSpanKind.PLAIN))
        assertEquals(SnippetCardOptics.KEYWORD_ARGB, SnippetCardOptics.glyphArgbFor(SyntaxSpanKind.KEYWORD))
        assertEquals(SnippetCardOptics.COMMENT_ARGB, SnippetCardOptics.glyphArgbFor(SyntaxSpanKind.COMMENT))
        assertEquals(SnippetCardOptics.STRING_ARGB, SnippetCardOptics.glyphArgbFor(SyntaxSpanKind.STRING))
        assertEquals(SnippetCardOptics.NUMBER_ARGB, SnippetCardOptics.glyphArgbFor(SyntaxSpanKind.NUMBER))
    }

    @Test
    fun cardOptics_makesDarkBackgroundsTransparentOnWaveguides() {
        assertEquals(SnippetCardOptics.TRANSPARENT_BACKGROUND_ARGB, SnippetCardOptics.backgroundArgbForDisplay(0xFF000000.toInt()))
        assertEquals(SnippetCardOptics.TRANSPARENT_BACKGROUND_ARGB, SnippetCardOptics.backgroundArgbForDisplay(0x00000000))
        assertEquals(SnippetCardOptics.TRANSPARENT_BACKGROUND_ARGB, SnippetCardOptics.backgroundArgbForDisplay(0xFF080808.toInt()))
        assertEquals(SnippetCardOptics.TRANSPARENT_BACKGROUND_ARGB, SnippetCardOptics.backgroundArgbForDisplay(0x00040506))

        assertTrue(SnippetCardOptics.isAdditiveTransparent(0xFF000000.toInt()))
        assertTrue(SnippetCardOptics.isAdditiveTransparent(0x00080808))
        assertFalse(SnippetCardOptics.isAdditiveTransparent(0xFF090909.toInt()))
        assertFalse(SnippetCardOptics.isAdditiveTransparent(0x00FFFFFF))

        assertEquals(0xFF090909.toInt(), SnippetCardOptics.backgroundArgbForDisplay(0xFF090909.toInt()))
        assertEquals(0xFF112233.toInt(), SnippetCardOptics.backgroundArgbForDisplay(0x00112233))
        assertEquals(0xFFFFFFFF.toInt(), SnippetCardOptics.backgroundArgbForDisplay(0x10FFFFFF))
        assertEquals(8, SnippetCardOptics.MAX_TRANSPARENT_CHANNEL)
        assertEquals(0, SnippetCardOptics.TRANSPARENT_BACKGROUND_ARGB)
    }

    @Test
    fun cardOptics_mapsTokenizedSpansToPaletteColors() {
        val code = "val x = \"s\" // c\n42"
        val spans = SnippetSyntaxTokenizer.tokenize(code, SnippetLanguage.KOTLIN)
        assertSpansTile(code, spans)
        val byKind = spans.associateBy { it.kind }
        assertEquals(SnippetCardOptics.KEYWORD_ARGB, SnippetCardOptics.glyphArgbFor(byKind.getValue(SyntaxSpanKind.KEYWORD)))
        assertEquals(SnippetCardOptics.PLAIN_ARGB, SnippetCardOptics.glyphArgbFor(byKind.getValue(SyntaxSpanKind.PLAIN)))
        assertEquals(SnippetCardOptics.STRING_ARGB, SnippetCardOptics.glyphArgbFor(byKind.getValue(SyntaxSpanKind.STRING)))
        assertEquals(SnippetCardOptics.COMMENT_ARGB, SnippetCardOptics.glyphArgbFor(byKind.getValue(SyntaxSpanKind.COMMENT)))
        assertEquals(SnippetCardOptics.NUMBER_ARGB, SnippetCardOptics.glyphArgbFor(byKind.getValue(SyntaxSpanKind.NUMBER)))
        assertEquals(
            listOf(
                SnippetCardOptics.KEYWORD_ARGB,
                SnippetCardOptics.PLAIN_ARGB,
                SnippetCardOptics.STRING_ARGB,
                SnippetCardOptics.PLAIN_ARGB,
                SnippetCardOptics.COMMENT_ARGB,
                SnippetCardOptics.PLAIN_ARGB,
                SnippetCardOptics.NUMBER_ARGB,
            ),
            spans.map { SnippetCardOptics.glyphArgbFor(it) },
        )
    }
}
