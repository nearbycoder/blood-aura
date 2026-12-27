package com.bloodaura.workspace.templates

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.workspace.AuraCommandDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceTemplateLibraryTest {

    private val expectedIds = listOf(
        "full_stack_dev",
        "day_trader_wall",
        "movie_chat_lounge",
        "streamer_studio",
        "sim_cockpit",
        "research_desk",
        "music_producer",
        "sports_quad_box",
        "retro_arcade",
        "smart_home_wall",
        "travel_cinema_pod",
        "bloodxr_creator",
    )

    private fun customTemplate(
        id: String = "custom_studio",
        name: String = "Custom Studio",
        category: String = "custom",
        description: String = "A custom multi-app workspace.",
        mode: AuraMode = AuraMode.COMMAND_CENTER,
        layout: WorkspaceLayout = WorkspaceLayout.PANORAMIC_ARC,
        dimming: Int = 2,
        refreshHz: Int = 90,
        theme: ThemePresetId = ThemePresetId.BLOOD_CRIMSON,
        windows: List<TemplateWindowSpec> = listOf(
            TemplateWindowSpec(
                target = "https://github.com",
                kind = WindowKind.WEB_PANEL,
                slot = WindowSlot.CENTER,
                widthMeters = 0.9f,
                aspectRatio = 1.6f,
                curveDeg = 24f,
                title = "GitHub",
            ),
            TemplateWindowSpec(
                target = "com.google.android.gm",
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.RIGHT,
            ),
        ),
    ): WorkspaceTemplate = WorkspaceTemplate(
        id = id,
        name = name,
        category = category,
        description = description,
        mode = mode,
        layout = layout,
        dimming = dimming,
        refreshHz = refreshHz,
        theme = theme,
        windows = windows,
    )

    private fun library(): WorkspaceTemplateLibrary = WorkspaceTemplateLibrary()

    private fun minimalTemplateJson(
        id: String = "json_custom",
        windowsJson: String = """[{"target":"https://example.com","kind":"web_panel"}]""",
        dimming: Int = 2,
        refreshHz: Int = 90,
    ): String = """{"id":"$id","name":"Test Template","category":"custom","description":"Test description.","mode":"command_center","layout":"panoramic_arc","dimming":$dimming,"refreshHz":$refreshHz,"theme":"blood_crimson","windows":$windowsJson}"""

    // ── Curated catalog ──────────────────────────────────────────────────────

    @Test
    fun builtInCatalog_hasTwelveCuratedBlueprintsInOrder() {
        val builtIns = library().builtInTemplates()
        assertEquals(12, builtIns.size)
        assertEquals(expectedIds, builtIns.map { it.id })
        assertEquals(expectedIds, WorkspaceTemplateLibrary.BUILT_IN_TEMPLATES.map { it.id })
        assertEquals(expectedIds, WorkspaceTemplateLibrary.builtIns().map { it.id })
        assertEquals(12, library().allTemplates().size)
        assertEquals(12, library().size())
    }

    @Test
    fun builtInTemplates_areAllValidWithUniqueIdsAndRichMetadata() {
        val builtIns = library().builtInTemplates()
        assertEquals(12, builtIns.map { it.id }.toSet().size)
        assertEquals(12, builtIns.map { it.name }.toSet().size)
        for (template in builtIns) {
            val errors = library().validate(template)
            assertTrue("${template.id} should be valid: $errors", errors.isEmpty())
            assertTrue("${template.id} name blank", template.name.isNotBlank())
            assertTrue("${template.id} category blank", template.category.isNotBlank())
            assertTrue("${template.id} description blank", template.description.isNotBlank())
            assertTrue("${template.id} has too few windows", template.windows.size >= 3)
            assertEquals(template.category, template.normalizedCategory)
            assertTrue(template.dimming in 0..5)
            assertTrue(template.refreshHz in listOf(72, 90, 120))
            assertTrue(template.windows.all { it.target.isNotBlank() && it.kind != null })
            assertTrue(template.windows.any { it.title != null })
            // First window is the hero/focused panel.
            assertEquals(WindowSlot.CENTER, template.windows.first().slot)
            assertTrue(library().isBuiltIn(template.id))
            assertFalse(library().isCustom(template.id))
        }
    }

    @Test
    fun builtInTemplates_coverEveryModeLayoutKindThemeAndRefreshRate() {
        val builtIns = library().builtInTemplates()
        assertEquals(AuraMode.entries.toSet(), builtIns.map { it.mode }.toSet())
        assertEquals(WorkspaceLayout.entries.toSet(), builtIns.map { it.layout }.toSet())
        assertEquals(ThemePresetId.entries.toSet(), builtIns.map { it.theme }.toSet())
        assertEquals(WindowKind.entries.toSet(), builtIns.flatMap { it.windows }.mapNotNull { it.kind }.toSet())
        assertEquals(setOf(72, 90, 120), builtIns.map { it.refreshHz }.toSet())
    }

    @Test
    fun specificBuiltIns_haveExpectedModeLayoutAndWindows() {
        val lib = library()

        val dev = lib.templateById("full_stack_dev")!!
        assertEquals(AuraMode.COMMAND_CENTER, dev.mode)
        assertEquals(WorkspaceLayout.PANORAMIC_ARC, dev.layout)
        assertEquals(ThemePresetId.PRISM_CYAN, dev.theme)
        assertEquals(5, dev.windows.size)
        assertEquals("https://github.com", dev.windows.first().target)
        assertEquals(WindowKind.WEB_PANEL, dev.windows.first().kind)

        val trader = lib.templateById("day_trader_wall")!!
        assertEquals(WorkspaceLayout.TIERED_WALL, trader.layout)
        assertEquals(6, trader.windows.size)
        assertEquals(ThemePresetId.OBSIDIAN_GOLD, trader.theme)

        val lounge = lib.templateById("movie_chat_lounge")!!
        assertEquals(AuraMode.IMAX_CINEMA, lounge.mode)
        assertEquals(WorkspaceLayout.CINEMA_HERO, lounge.layout)
        assertEquals(5, lounge.dimming)
        assertEquals(WindowKind.MEDIA_PLAYER, lounge.windows.first().kind)
        assertEquals(42f, lounge.windows.first().curveDeg!!, 0.001f)

        val cockpit = lib.templateById("sim_cockpit")!!
        assertEquals(AuraMode.HYPER_GAMING, cockpit.mode)
        assertEquals(WorkspaceLayout.GAMING_COCKPIT, cockpit.layout)
        assertEquals(120, cockpit.refreshHz)
        assertEquals(4, cockpit.dimming)
        assertEquals(WindowKind.DP_IN_STREAM, cockpit.windows.first().kind)
        assertEquals("dp_in", cockpit.windows.first().target)

        val sports = lib.templateById("sports_quad_box")!!
        assertEquals(4, sports.windows.size)
        assertEquals(WorkspaceLayout.TIERED_WALL, sports.layout)
        assertTrue(sports.windows.all { it.widthMeters == sports.windows.first().widthMeters })

        val retro = lib.templateById("retro_arcade")!!
        assertEquals(2, retro.windows.count { it.kind == WindowKind.BLOOD_XR_WORLD })

        val smartHome = lib.templateById("smart_home_wall")!!
        assertEquals(72, smartHome.refreshHz)
        assertEquals(AuraMode.SPATIAL_PARTY, smartHome.mode)

        val travel = lib.templateById("travel_cinema_pod")!!
        assertEquals(72, travel.refreshHz)
        assertEquals(AuraMode.IMAX_CINEMA, travel.mode)
        assertEquals(WindowKind.MEDIA_PLAYER, travel.windows.first().kind)

        val creator = lib.templateById("bloodxr_creator")!!
        assertEquals(WorkspaceLayout.CAROUSEL_RING, creator.layout)
        assertEquals("aura-hub", creator.windows.first().target)
        assertEquals(WindowKind.BLOOD_XR_WORLD, creator.windows.first().kind)
    }

    // ── Search & category filters ────────────────────────────────────────────

    @Test
    fun categories_areNormalizedSortedAndCounted() {
        val lib = library()
        val categories = lib.categories()
        assertTrue(categories.containsAll(listOf("productivity", "finance", "cinema", "creator", "gaming", "creative", "sports", "smart_home", "travel", "blood_xr")))
        assertEquals(categories.sorted(), categories)
        assertEquals(categories.distinct(), categories)
        val counts = lib.categoryCounts()
        assertEquals(2, counts["productivity"])
        assertEquals(2, counts["gaming"])
        assertEquals(1, counts["finance"])
        assertEquals(counts.values.sum(), lib.allTemplates().size)
    }

    @Test
    fun byCategory_filtersCaseInsensitivelyAndNormalizesSeparators() {
        val lib = library()
        assertEquals(listOf("day_trader_wall"), lib.byCategory("finance").map { it.id })
        assertEquals(setOf("sim_cockpit", "retro_arcade"), lib.byCategory("gaming").map { it.id }.toSet())
        assertEquals(setOf("sim_cockpit", "retro_arcade"), lib.byCategory("GAMING").map { it.id }.toSet())
        assertEquals(listOf("smart_home_wall"), lib.byCategory("smart-home").map { it.id })
        assertEquals(listOf("smart_home_wall"), lib.byCategory("  Smart Home  ").map { it.id })
        assertEquals(listOf("full_stack_dev", "research_desk"), lib.byCategory("productivity").map { it.id })
        assertTrue(lib.byCategory("nonexistent").isEmpty())
    }

    @Test
    fun search_matchesNameDescriptionModeLayoutThemeAndWindows() {
        val lib = library()
        assertEquals(expectedIds, lib.search().map { it.id })
        assertEquals(expectedIds, lib.search("   ").map { it.id })

        assertEquals(listOf("full_stack_dev"), lib.search("full-stack").map { it.id })
        assertEquals(listOf("full_stack_dev"), lib.search("FULL_STACK_DEV").map { it.id })
        assertEquals(listOf("day_trader_wall"), lib.search("tradingview").map { it.id })
        assertEquals(listOf("movie_chat_lounge", "travel_cinema_pod"), lib.search("netflix").map { it.id })
        assertEquals(setOf("movie_chat_lounge", "travel_cinema_pod"), lib.search("imax cinema").map { it.id }.toSet())
        assertEquals(setOf("retro_arcade", "bloodxr_creator"), lib.search("blood_xr_world").map { it.id }.toSet())
        assertEquals(listOf("sim_cockpit"), lib.search("low-latency").map { it.id })
        assertEquals(listOf("sim_cockpit"), lib.search("dp_in").map { it.id })
        assertTrue(lib.search("obsidian gold streaming").isEmpty())
        assertTrue(lib.search("obsidian gold not-a-real-word").isEmpty())
        assertTrue(lib.search("zzzz-no-match").isEmpty())
    }

    @Test
    fun search_combinesQueryAndCategoryAndSupportsHelpers() {
        val lib = library()
        assertEquals(listOf("retro_arcade"), lib.search("blood_xr_world", "gaming").map { it.id })
        assertEquals(listOf("day_trader_wall"), lib.search(category = "finance").map { it.id })
        assertEquals(lib.allTemplates().size, lib.search(category = "all").size)
        assertEquals(lib.allTemplates().size, lib.search(category = "*").size)
        assertEquals(listOf("travel_cinema_pod"), lib.filter(query = "offline", category = "travel").map { it.id })
        assertEquals(listOf("retro_arcade"), lib.searchInCategory("gaming", "hold my beer").map { it.id })
        assertTrue(lib.search("blood_xr_world", "finance").isEmpty())
    }

    @Test
    fun search_includesCustomTemplates() {
        val lib = library()
        assertTrue(lib.registerCustom(customTemplate(id = "my_piano_rig", name = "Piano Rig", category = "Music Studio")))
        assertTrue(lib.search("piano").any { it.id == "my_piano_rig" })
        assertEquals(listOf("my_piano_rig"), lib.byCategory("music-studio").map { it.id })
        assertEquals(listOf("my_piano_rig"), lib.byCategory("music_studio").map { it.id })
        assertTrue("music_studio" in lib.categories())
        assertEquals(13, lib.search(category = "all").size)
    }

    // ── Command compilation ──────────────────────────────────────────────────

    @Test
    fun toCommands_emitsDeterministicBatchForTemplate() {
        val lib = library()
        val template = lib.templateById("full_stack_dev")!!
        val commands = lib.toCommands("full_stack_dev")

        assertEquals(5 + template.windows.size, commands.size)
        assertEquals(SwitchModeCommand(AuraMode.COMMAND_CENTER), commands[0])
        assertEquals(
            ArrangeWorkspaceCommand(
                layout = WorkspaceLayout.PANORAMIC_ARC,
                radiusMeters = WorkspaceLayout.PANORAMIC_ARC.defaultRadiusMeters,
                curvatureDeg = WorkspaceLayout.PANORAMIC_ARC.defaultCurvatureDeg,
            ),
            commands[1],
        )
        assertEquals(SetElectrochromicDimmingCommand(level = 2), commands[2])
        assertEquals(SetRefreshRateCommand(hz = 90), commands[3])
        assertEquals(CustomizeThemeCommand(preset = ThemePresetId.PRISM_CYAN), commands[4])

        val opens = commands.filterIsInstance<OpenAppCommand>()
        assertEquals(template.windows.size, opens.size)
        assertEquals(
            template.windows.map { OpenAppCommand(it.target, it.kind, it.slot, it.widthMeters, it.aspectRatio, it.curveDeg) },
            opens,
        )
        // Commands are unique instances in window order.
        assertEquals(template.windows.map { it.target }, opens.map { it.target })
    }

    @Test
    fun toCommands_worksForAllBuiltInsAndCaseInsensitiveIds() {
        val lib = library()
        for (template in lib.builtInTemplates()) {
            val commands = lib.toCommands(template.id)
            assertEquals("${template.id} command count", 5 + template.windows.size, commands.size)
            assertEquals(SwitchModeCommand(template.mode), commands.first())
            assertTrue(commands.any { it is ArrangeWorkspaceCommand })
            assertTrue(commands.any { it == SetElectrochromicDimmingCommand(level = template.dimming) })
            assertTrue(commands.any { it == SetRefreshRateCommand(hz = template.refreshHz) })
            assertTrue(commands.any { it == CustomizeThemeCommand(preset = template.theme) })
            assertEquals(template.windows.size, commands.count { it is OpenAppCommand })

            val arrange = commands.filterIsInstance<ArrangeWorkspaceCommand>().single()
            assertEquals(template.layout, arrange.layout)
            assertEquals(template.layout.defaultRadiusMeters, arrange.radiusMeters!!, 0.001f)
            assertEquals(template.layout.defaultCurvatureDeg, arrange.curvatureDeg!!, 0.001f)

            assertEquals(commands, lib.toCommands(template.id.uppercase()))
            assertEquals(commands, lib.compile(template.id))
            assertEquals(commands, lib.commandsFor(template.id))
            assertEquals(commands, template.toCommands().let { direct ->
                // Template-level compile uses identical ordering.
                direct
            })
        }
    }

    @Test
    fun toCommands_unknownIdReturnsEmptyList() {
        val lib = library()
        assertTrue(lib.toCommands("does_not_exist").isEmpty())
        assertTrue(lib.toCommands("").isEmpty())
        assertTrue(lib.toCommands("   ").isEmpty())
    }

    @Test
    fun toCommands_compilesCustomTemplateIncludingOptionalBounds() {
        val lib = library()
        val template = customTemplate(
            mode = AuraMode.HYPER_GAMING,
            layout = WorkspaceLayout.GAMING_COCKPIT,
            dimming = 4,
            refreshHz = 120,
            theme = ThemePresetId.NEON_ARCADE,
            windows = listOf(
                TemplateWindowSpec(
                    target = "  veinshot  ",
                    kind = WindowKind.BLOOD_XR_WORLD,
                    slot = WindowSlot.CENTER,
                    widthMeters = 1.25f,
                    aspectRatio = 1.777f,
                    curveDeg = 30f,
                ),
                TemplateWindowSpec(target = "dp_in", kind = WindowKind.DP_IN_STREAM, slot = WindowSlot.LOWER),
            ),
        )
        assertTrue(lib.registerCustom(template))
        val commands = lib.toCommands("custom_studio")
        assertEquals(7, commands.size)
        assertEquals(SwitchModeCommand(AuraMode.HYPER_GAMING), commands[0])
        val arrange = commands.filterIsInstance<ArrangeWorkspaceCommand>().single()
        assertEquals(WorkspaceLayout.GAMING_COCKPIT, arrange.layout)
        assertEquals(SetRefreshRateCommand(120), commands.filterIsInstance<SetRefreshRateCommand>().single())
        assertEquals(SetElectrochromicDimmingCommand(level = 4), commands.filterIsInstance<SetElectrochromicDimmingCommand>().single())
        assertEquals(CustomizeThemeCommand(preset = ThemePresetId.NEON_ARCADE), commands.filterIsInstance<CustomizeThemeCommand>().single())
        val opens = commands.filterIsInstance<OpenAppCommand>()
        assertEquals("veinshot", opens[0].target)
        assertEquals(WindowKind.BLOOD_XR_WORLD, opens[0].kind)
        assertEquals(1.25f, opens[0].widthMeters!!, 0.001f)
        assertEquals(1.777f, opens[0].aspectRatio!!, 0.001f)
        assertEquals(30f, opens[0].curveDeg!!, 0.001f)
        assertEquals("dp_in", opens[1].target)
        assertEquals(WindowKind.DP_IN_STREAM, opens[1].kind)
        assertEquals(WindowSlot.LOWER, opens[1].slot)
        assertNull(opens[1].widthMeters)
        // Direct overload behaves identically.
        assertEquals(commands, lib.toCommands(template))
    }

    // ── Custom registration & validation ────────────────────────────────────

    @Test
    fun registerCustom_validTemplateAddsToListAndLookup() {
        val lib = library()
        val template = customTemplate()
        assertTrue(lib.registerCustom(template))
        assertEquals(13, lib.allTemplates().size)
        assertEquals(1, lib.customTemplates().size)
        assertEquals(13, lib.size())
        assertEquals(template, lib.templateById("custom_studio"))
        assertEquals(template, lib["custom_studio"])
        assertEquals(template, lib.templateById("CUSTOM_STUDIO"))
        assertTrue(lib.isCustom("custom_studio"))
        assertFalse(lib.isBuiltIn("custom_studio"))
        assertEquals("custom_studio", lib.allTemplates().last().id)
        // Duplicate rejected when replacement disabled.
        assertFalse(lib.registerCustom(template.copy(name = "Replacement"), replaceExisting = false))
        assertEquals("Custom Studio", lib.templateById("custom_studio")!!.name)
        // Duplicate replaces by default.
        assertTrue(lib.registerCustom(template.copy(name = "Replacement")))
        assertEquals("Replacement", lib.templateById("custom_studio")!!.name)
        assertEquals(13, lib.size())
    }

    @Test
    fun registerCustom_initialTemplatesConstructorRegistersValidOnes() {
        val valid = customTemplate(id = "constructor_custom")
        val invalid = customTemplate(id = "invalid_custom", dimming = 9)
        val lib = WorkspaceTemplateLibrary(listOf(valid, invalid))
        assertEquals(13, lib.size())
        assertEquals(listOf("constructor_custom"), lib.customTemplates().map { it.id })
        assertNull(lib.templateById("invalid_custom"))
    }

    @Test
    fun registerCustom_rejectsBuiltInIdAndInvalidTemplates() {
        val lib = library()
        assertFalse(lib.registerCustom(customTemplate(id = "full_stack_dev")))
        assertFalse(lib.registerCustom(customTemplate(id = "FULL_STACK_DEV")))
        assertEquals(12, lib.size())
        assertEquals(WorkspaceTemplateLibrary.builtInById("full_stack_dev"), lib.templateById("full_stack_dev"))

        assertFalse(lib.registerCustom(customTemplate(id = "")))
        assertFalse(lib.registerCustom(customTemplate(id = "   ")))
        assertFalse(lib.registerCustom(customTemplate(id = "bad id")))
        assertFalse(lib.registerCustom(customTemplate(id = "bad!id")))
        assertFalse(lib.registerCustom(customTemplate(id = "a".repeat(65))))
        assertFalse(lib.registerCustom(customTemplate(name = "  ")))
        assertFalse(lib.registerCustom(customTemplate(category = "  ")))
        assertFalse(lib.registerCustom(customTemplate(dimming = -1)))
        assertFalse(lib.registerCustom(customTemplate(dimming = 6)))
        assertFalse(lib.registerCustom(customTemplate(refreshHz = 60)))
        assertFalse(lib.registerCustom(customTemplate(refreshHz = 144)))
        assertFalse(lib.registerCustom(customTemplate(windows = emptyList())))
        assertTrue(lib.customTemplates().isEmpty())
        assertEquals(12, lib.size())
    }

    @Test
    fun validate_reportsEveryFieldProblem() {
        val lib = library()
        val invalid = customTemplate(
            id = "bad id!",
            name = " ",
            category = " ",
            dimming = 9,
            refreshHz = 100,
            windows = listOf(
                TemplateWindowSpec(
                    target = "  ",
                    widthMeters = 0.1f,
                    aspectRatio = 9f,
                    curveDeg = 90f,
                ),
                TemplateWindowSpec(
                    target = "com.example.app",
                    widthMeters = Float.NaN,
                    aspectRatio = 0.1f,
                    curveDeg = -5f,
                ),
            ),
        )
        val errors = lib.validate(invalid)
        assertFalse(lib.isValid(invalid))
        assertTrue(errors.any { it.contains("id") })
        assertTrue(errors.any { it.contains("name") })
        assertTrue(errors.any { it.contains("category") })
        assertTrue(errors.any { it.contains("dimming") })
        assertTrue(errors.any { it.contains("refreshHz") })
        assertTrue(errors.any { it.contains("windows[0].target") })
        assertTrue(errors.any { it.contains("windows[0].widthMeters") })
        assertTrue(errors.any { it.contains("windows[0].aspectRatio") })
        assertTrue(errors.any { it.contains("windows[0].curveDeg") })
        assertTrue(errors.any { it.contains("windows[1].widthMeters") })
        assertTrue(errors.any { it.contains("windows[1].aspectRatio") })
        assertTrue(errors.any { it.contains("windows[1].curveDeg") })
        assertTrue(errors.size >= 12)
        assertFalse(lib.isValid(customTemplate(windows = listOf(TemplateWindowSpec(target = "x", widthMeters = 4.1f)))))
        assertFalse(lib.isValid(customTemplate(windows = listOf(TemplateWindowSpec(target = "x", aspectRatio = 3.5f)))))
        assertFalse(lib.isValid(customTemplate(windows = listOf(TemplateWindowSpec(target = "x", curveDeg = 61f)))))
        assertFalse(lib.isValid(customTemplate(windows = listOf(TemplateWindowSpec(target = "x", widthMeters = Float.POSITIVE_INFINITY)))))
        // Boundary values are accepted.
        assertTrue(
            lib.isValid(
                customTemplate(
                    id = "a",
                    dimming = 0,
                    refreshHz = 72,
                    windows = listOf(
                        TemplateWindowSpec(
                            target = "x",
                            widthMeters = 0.35f,
                            aspectRatio = 0.5f,
                            curveDeg = 0f,
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            lib.isValid(
                customTemplate(
                    id = "a".repeat(64),
                    dimming = 5,
                    refreshHz = 120,
                    windows = listOf(
                        TemplateWindowSpec(
                            target = "x",
                            widthMeters = 4.0f,
                            aspectRatio = 3.2f,
                            curveDeg = 60f,
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun validationAccessibleViaCompanionAndInstance() {
        val lib = library()
        val good = customTemplate()
        assertTrue(WorkspaceTemplateLibrary.validate(good).isEmpty())
        assertTrue(WorkspaceTemplateLibrary.validateTemplate(lib.templateById("retro_arcade")!!).isEmpty())
        assertNotNull(WorkspaceTemplateLibrary.builtInById("retro_arcade"))
        assertNull(WorkspaceTemplateLibrary.builtInById("custom_studio"))
    }

    @Test
    fun removeCustom_removesOnlyCustomTemplatesAndNeverBuiltIns() {
        val lib = library()
        assertTrue(lib.registerCustom(customTemplate(id = "one")))
        assertTrue(lib.registerCustom(customTemplate(id = "two")))
        assertTrue(lib.removeCustom("ONE"))
        assertNull(lib.templateById("one"))
        assertEquals(13, lib.size())
        assertTrue(lib.remove("two"))
        assertFalse(lib.removeCustom("two"))
        assertFalse(lib.removeCustom("full_stack_dev"))
        assertNotNull(lib.templateById("full_stack_dev"))
        assertEquals(12, lib.size())

        assertTrue(lib.registerCustom(customTemplate(id = "three")))
        assertEquals(1, lib.clearCustom())
        assertTrue(lib.customTemplates().isEmpty())
        assertEquals(12, lib.size())
        assertFalse(lib.unregister("three"))
        assertNotNull(lib.templateById("bloodxr_creator"))
    }

    // ── JSON export / import ─────────────────────────────────────────────────

    @Test
    fun exportJson_singleTemplateRoundTripsThroughFreshLibrary() {
        val source = library()
        assertTrue(source.registerCustom(customTemplate(id = "roundtrip_custom", category = "My Category")))
        val exported = source.exportJson("roundtrip_custom")
        assertNotNull(exported)
        assertTrue(exported!!.contains("\"id\": \"roundtrip_custom\""))
        assertTrue(exported.contains("\"category\": \"my_category\""))

        assertTrue(source.removeCustom("roundtrip_custom"))
        assertNull(source.templateById("roundtrip_custom"))

        val restored = source.importJson(exported)
        assertNotNull(restored)
        assertEquals("roundtrip_custom", restored!!.id)
        assertEquals("Custom Studio", restored.name)
        assertEquals("my_category", restored.category)
        assertEquals(source.templateById("roundtrip_custom"), restored)
        assertEquals(exported, source.exportJson("roundtrip_custom"))

        // Also imports cleanly into a brand-new library.
        val fresh = library()
        val freshImported = fresh.importJson(exported)
        assertEquals(restored, freshImported)
        assertEquals(1, fresh.customTemplates().size)
        assertEquals(source.toCommands("roundtrip_custom"), fresh.toCommands("roundtrip_custom"))
    }

    @Test
    fun exportJson_builtInRoundTripsAsNoOpAndUnknownReturnsNull() {
        val lib = library()
        val exported = lib.exportJson("full_stack_dev")
        assertNotNull(exported)
        assertNull(lib.exportJson("missing_template"))
        assertNull(lib.exportTemplateJson("missing_template"))

        val detail = lib.importJsonDetailed(exported!!)
        assertTrue(detail is TemplateImportResult.Success)
        assertEquals(listOf("full_stack_dev"), (detail as TemplateImportResult.Success).templates.map { it.id })
        // Built-in was not duplicated into custom templates.
        assertTrue(lib.customTemplates().isEmpty())
        assertEquals(12, lib.size())
        // Re-exported JSON is stable.
        assertEquals(exported, lib.exportJson("full_stack_dev"))
    }

    @Test
    fun exportAllJson_containsArchiveAndRestoresCustomTemplates() {
        val source = library()
        assertTrue(source.registerCustom(customTemplate(id = "custom_a", name = "Alpha")))
        assertTrue(source.registerCustom(customTemplate(id = "custom_b", name = "Beta")))

        val all = source.exportAllJson()
        assertTrue(all.contains("\"schemaVersion\": 1"))
        assertTrue(all.contains("\"custom_a\""))
        assertTrue(all.contains("\"custom_b\""))
        assertTrue(all.contains("\"full_stack_dev\""))

        val customOnly = source.exportCustomJson()
        assertFalse(customOnly.contains("\"full_stack_dev\""))
        assertTrue(customOnly.contains("\"custom_a\""))

        val destination = library()
        val detailed = destination.importJsonDetailed(customOnly)
        assertTrue(detailed is TemplateImportResult.Success)
        assertEquals(setOf("custom_a", "custom_b"), destination.customTemplates().map { it.id }.toSet())
        assertEquals(14, destination.size())
        assertEquals(source.toCommands("custom_b"), destination.toCommands("custom_b"))

        // Full archive also imports cleanly (built-ins are identical no-ops).
        val destination2 = library()
        val importedAll = destination2.importAllJson(all)
        assertEquals(14, importedAll.size)
        assertEquals(2, destination2.customTemplates().size)
        assertEquals(14, destination2.size())

        // Array payload is supported too.
        val single = source.exportJson("custom_a")!!
        val arrayPayload = "[$single]"
        val destination3 = library()
        assertNotNull(destination3.importJson(arrayPayload))
        assertEquals(listOf("custom_a"), destination3.customTemplates().map { it.id })
    }

    @Test
    fun importJson_normalizesTextAndReplacesExistingCustom() {
        val lib = library()
        val valid = customTemplate(id = "custom_whitespace", name = "Original")
        lib.registerCustom(valid)

        val json = lib.exportJson("custom_whitespace")!!
            .replace("\"name\": \"Original\"", "\"name\": \"  Renamed  \"")
            .replace("\"category\": \"custom\"", "\"category\": \"My Studio\"")
        val imported = lib.importJson(json)
        assertNotNull(imported)
        assertEquals("Renamed", imported!!.name)
        assertEquals("my_studio", imported.category)
        assertEquals(1, lib.customTemplates().size)
        assertEquals("custom_whitespace", lib.templateById("custom_whitespace")!!.id)
    }

    @Test
    fun importJson_rejectsMalformedAndStructurallyInvalidPayloads() {
        val lib = library()
        assertNull(lib.importJson(""))
        assertNull(lib.importJson("   "))
        assertNull(lib.importJson("{not json"))
        assertNull(lib.importJson("[]"))
        assertNull(lib.importJson("""{"schemaVersion":1,"templates":[]}"""))
        assertNull(lib.importJson("""{"foo":"bar"}"""))
        assertNull(lib.importJson("42"))

        // Missing required field.
        val missingField = lib.exportJson("full_stack_dev")!!
            .replaceFirst("\"windows\"", "\"removed_windows\"")
        assertNull(lib.importJson(missingField))

        // Invalid enum and bounds.
        val valid = lib.exportJson("full_stack_dev")!!
        assertNull(lib.importJson(minimalTemplateJson(dimming = 7)))
        assertNull(lib.importJson(minimalTemplateJson(refreshHz = 100)))
        assertNull(lib.importJson(minimalTemplateJson(windowsJson = """[{"target":"https://example.com","widthMeters":9.0}]""")))
        assertNull(lib.importJson(minimalTemplateJson(windowsJson = """[{"target":"https://example.com","aspectRatio":9.0}]""")))
        assertNull(lib.importJson(minimalTemplateJson(windowsJson = """[{"target":"https://example.com","curveDeg":90.0}]""")))
        assertNull(lib.importJson(minimalTemplateJson(windowsJson = """[{"target":"   "}]""")))
        assertNull(lib.importJson(valid.replace("\"mode\": \"command_center\"", "\"mode\": \"warp_drive\"")))
        assertNull(lib.importJson(minimalTemplateJson(windowsJson = "[]")))
        assertTrue(lib.customTemplates().isEmpty())
        assertEquals(12, lib.size())
    }

    @Test
    fun importJson_rejectsInvalidCustomAndReservedBuiltInOverrideAtomically() {
        val lib = library()
        val source = library()
        source.registerCustom(customTemplate(id = "valid_custom", name = "Valid"))

        val validCustomJson = minimalTemplateJson(id = "valid_custom")
        val emptyWindowsJson = minimalTemplateJson(id = "broken_custom", windowsJson = "[]")
        val badArchive = """{"schemaVersion": 1, "templates": [$validCustomJson, $emptyWindowsJson]}"""
        val detail = lib.importJsonDetailed(badArchive)
        assertTrue(detail is TemplateImportResult.Failure)
        assertTrue((detail as TemplateImportResult.Failure).errors.any { it.contains("windows") })
        assertTrue((detail as TemplateImportResult.Failure).errors.any { it.contains("templates[1]") })
        assertTrue("atomic import must not register anything", lib.customTemplates().isEmpty())

        // Duplicate ids within one payload are rejected.
        val dupArchive = "[$validCustomJson, $validCustomJson]"
        val dupResult = lib.importJsonDetailed(dupArchive)
        assertTrue(dupResult is TemplateImportResult.Failure)
        assertTrue((dupResult as TemplateImportResult.Failure).errors.any { it.contains("duplicate") })
        assertTrue(lib.customTemplates().isEmpty())

        // Attempting to override a built-in with different content is rejected.
        val builtIn = library().exportJson("full_stack_dev")!!
        val alteredBuiltIn = builtIn.replace("\"name\": \"Full-Stack Dev Studio\"", "\"name\": \"Hijacked\"")
        assertNull(lib.importJson(alteredBuiltIn))
        assertEquals("Full-Stack Dev Studio", lib.templateById("full_stack_dev")!!.name)
        assertNull(lib.importJson(builtIn.replace("\"dimming\": 2", "\"dimming\": 3").replace("\"id\": \"full_stack_dev\"", "\"id\": \"full_stack_dev\"")))

        // Valid single custom import still works afterwards.
        assertNotNull(lib.importJson(validCustomJson))
        assertEquals(listOf("valid_custom"), lib.customTemplates().map { it.id })
    }

    @Test
    fun importJsonDetailed_errorMessagesAreDescriptive() {
        val lib = library()
        val blank = lib.importJsonDetailed("nope")
        assertTrue(blank is TemplateImportResult.Failure)
        assertTrue((blank as TemplateImportResult.Failure).errors.isNotEmpty())
        assertTrue(blank.errors.first().contains("JSON") || blank.errors.first().contains("template"))

        val notObject = lib.importJsonDetailed("42")
        assertTrue(notObject is TemplateImportResult.Failure)
        assertTrue((notObject as TemplateImportResult.Failure).errors.isNotEmpty())

        val exported = lib.exportJson("sim_cockpit")!!
        val badRefresh = lib.importJsonDetailed(exported.replace("\"refreshHz\": 120", "\"refreshHz\": 30"))
        assertTrue(badRefresh is TemplateImportResult.Failure)
        assertTrue((badRefresh as TemplateImportResult.Failure).errors.any { it.contains("refreshHz") })
    }

    // ── End-to-end: compiled commands actually drive the dispatcher ──────────

    @Test
    fun everyBuiltInTemplate_toCommandsRunsCleanlyThroughDispatcher() = runTest {
        val lib = library()
        for (template in lib.builtInTemplates()) {
            val dispatcher = AuraCommandDispatcher()
            val commands = lib.toCommands(template.id)
            for (command in commands) {
                val result = dispatcher.dispatch(command)
                assertTrue("${template.id} failed on ${command.name}: ${result.summary}", result.success)
            }
            val state = dispatcher.state.value
            assertEquals("${template.id} mode", template.mode, state.mode)
            assertEquals("${template.id} layout", template.layout, state.layout)
            assertEquals("${template.id} layout curvature", template.layout.defaultCurvatureDeg, state.layoutCurvatureDeg, 0.001f)
            assertEquals("${template.id} layout radius", template.layout.defaultRadiusMeters, state.layoutRadiusMeters, 0.001f)
            assertEquals("${template.id} dimming", template.dimming, state.hardware.dimmingLevel)
            assertEquals("${template.id} refresh", template.refreshHz, state.hardware.refreshRateHz)
            assertEquals("${template.id} theme", template.theme, state.theme.id)
            assertEquals("${template.id} window count", template.windows.size, state.windows.size)
            assertEquals(
                "${template.id} window targets",
                template.windows.map { it.target },
                state.windows.map { it.target },
            )
            assertEquals(
                "${template.id} window kinds",
                template.windows.map { it.kind },
                state.windows.map { it.kind },
            )
            assertNotNull("${template.id} focused window", state.focusedWindowId)
        }
    }

    @Test
    fun customTemplate_toCommandsRunsCleanlyThroughDispatcher() = runTest {
        val lib = library()
        val template = customTemplate(
            id = "dispatcher_custom",
            mode = AuraMode.FOCUS_POD,
            layout = WorkspaceLayout.STACKED_FOCUS,
            dimming = 3,
            refreshHz = 120,
            theme = ThemePresetId.PURE_MINIMAL,
            windows = listOf(
                TemplateWindowSpec("https://github.com", WindowKind.WEB_PANEL, WindowSlot.CENTER, 1.0f, 1.6f, 12f),
                TemplateWindowSpec("com.discord", WindowKind.ANDROID_APP, WindowSlot.RIGHT),
            ),
        )
        assertTrue(lib.registerCustom(template))
        val dispatcher = AuraCommandDispatcher()
        val results = lib.toCommands("dispatcher_custom").map { dispatcher.dispatch(it) }
        assertTrue(results.all { it.success })
        val state = dispatcher.state.value
        assertEquals(AuraMode.FOCUS_POD, state.mode)
        assertEquals(WorkspaceLayout.STACKED_FOCUS, state.layout)
        assertEquals(3, state.hardware.dimmingLevel)
        assertEquals(120, state.hardware.refreshRateHz)
        assertEquals(ThemePresetId.PURE_MINIMAL, state.theme.id)
        assertEquals(2, state.windows.size)
        assertEquals(listOf("https://github.com", "com.discord"), state.windows.map { it.target })
        // Every compiled command is a named protocol command from the catalog.
        val names = lib.toCommands("dispatcher_custom").map { it.name }
        assertEquals(
            listOf("switch_mode", "arrange_workspace", "set_electrochromic_dimming", "set_refresh_rate", "customize_theme", "open_app", "open_app"),
            names,
        )
    }

    @Test
    fun templateWindowSpec_helpersTrimAndCompile() {
        val spec = TemplateWindowSpec(
            target = "  https://example.com  ",
            kind = WindowKind.WEB_PANEL,
            slot = WindowSlot.LEFT,
            widthMeters = 0.8f,
            aspectRatio = 1.6f,
            curveDeg = 20f,
            title = "  Example  ",
        )
        val normalized = spec.normalized()
        assertEquals("https://example.com", normalized.target)
        assertEquals("Example", normalized.title)
        assertEquals(
            OpenAppCommand(
                target = "https://example.com",
                kind = WindowKind.WEB_PANEL,
                slot = WindowSlot.LEFT,
                widthMeters = 0.8f,
                aspectRatio = 1.6f,
                curveDeg = 20f,
            ),
            spec.toOpenAppCommand(),
        )
        assertNull(spec.copy(title = "   ").normalized().title)
    }
}
