package com.bloodaura.workspace.lifestyle

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for the hands-free Spatial Kitchen & DIY companion: curated recipes,
 * serving scaling, metric/US conversion with kitchen fractions, concurrent
 * named timers with NeuTTS announcements, JSON import/export, state flow and
 * voice-only step navigation.
 */
class SpatialRecipeCompanionTest {

    private val minute = 60_000L

    private fun builtInEngine(
        recipeId: String = RecipeLibrary.STARTER_RECIPE_ID,
        system: IngredientUnitSystem = IngredientUnitSystem.METRIC,
        recipes: List<SpatialRecipe> = RecipeLibrary.builtInRecipes,
        clock: () -> Long = { 1_000L },
    ): SpatialRecipeCompanionEngine = SpatialRecipeCompanionEngine(
        initialRecipeId = recipeId,
        initialUnitSystem = system,
        recipes = recipes,
        clock = clock,
    )

    private fun stockRecipe(
        id: String = "stock-test",
        title: String = "Test Stock",
        servings: Int = 2,
        steps: List<RecipeStep> = listOf(
            RecipeStep(1, "Simmer the stock gently.", 300, 95, true, "Stock"),
            RecipeStep(2, "Season and strain.", null, null, true, null),
        ),
    ): SpatialRecipe = SpatialRecipe(
        id = id,
        title = title,
        servings = servings,
        prepMinutes = 5,
        cookMinutes = 15,
        ingredients = listOf(
            RecipeIngredient("Vegetable stock", 0.5, "cup", "unsalted"),
            RecipeIngredient("Carrot", 2.0, "piece", "chopped"),
        ),
        steps = steps,
        tags = listOf("test", "soup"),
    )

    private val customStockJson = """
        {
          "id": "house-vegetable-stock",
          "title": "House Vegetable Stock",
          "servings": 2,
          "prepMinutes": 5,
          "cookMinutes": 25,
          "ingredients": [
            {"name": "Vegetable stock", "quantity": 0.5, "unit": "cup", "notes": "unsalted"},
            {"name": "Carrot", "quantity": 2, "unit": "piece"}
          ],
          "steps": [
            {"index": 1, "instruction": "Simmer everything gently.", "suggestedTimerSeconds": 300, "temperatureC": 95, "checkable": true},
            {"index": 2, "instruction": "Season and strain.", "checkable": true}
          ],
          "tags": ["stock", "batch"]
        }
    """.trimIndent()

    // ── Models, library & normalization ────────────────────────────────────

    @Test
    fun builtInLibrary_hasThreeCuratedRecipes() {
        val recipes = RecipeLibrary.builtInRecipes
        assertEquals(3, recipes.size)
        assertEquals(3, recipes.map { it.id }.distinct().size)
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, RecipeLibrary.STARTER_RECIPE_ID)
        assertEquals("Weeknight Tomato Basil Pasta", recipes[0].title)
        assertEquals("Buttermilk Pancakes", recipes[1].title)
        assertEquals("Sheet-Pan Lemon Herb Salmon", recipes[2].title)
        recipes.forEach { recipe ->
            assertTrue(recipe.ingredients.isNotEmpty())
            assertTrue(recipe.steps.isNotEmpty())
            assertTrue(recipe.tags.isNotEmpty())
            assertEquals(recipe, recipe.normalized())
        }
    }

    @Test
    fun builtInRecipes_coverTimersAndTemperatures() {
        val allSteps = RecipeLibrary.builtInRecipes.flatMap { it.steps }
        assertTrue(allSteps.any { (it.suggestedTimerSeconds ?: 0) > 0 })
        assertTrue(allSteps.any { it.temperatureC != null })
        val pasta = RecipeLibrary.findById(RecipeLibrary.builtInRecipes, RecipeLibrary.STARTER_RECIPE_ID)!!
        val firstStep = pasta.steps.first()
        assertEquals(540, firstStep.suggestedTimerSeconds)
        assertEquals("Pasta", firstStep.timerLabel)
        assertEquals(100, firstStep.temperatureC)

        val salmon = RecipeLibrary.findById(RecipeLibrary.builtInRecipes, RecipeLibrary.SALMON_RECIPE_ID)!!
        assertEquals(210, salmon.steps.first().temperatureC)
        assertEquals("Oven Roast", salmon.steps[3].timerLabel)
        assertEquals(1080, salmon.steps[3].suggestedTimerSeconds)
    }

    @Test
    fun recipeLibrary_findsByIdTitleAndTokenSubset() {
        val recipes = RecipeLibrary.builtInRecipes
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, RecipeLibrary.findById(recipes, "  BUTTERMILK-PANCAKES ")!!.id)
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, RecipeLibrary.findRecipe(recipes, "buttermilk pancakes")!!.id)
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, RecipeLibrary.findRecipe(recipes, "pancakes")!!.id)
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, RecipeLibrary.findRecipe(recipes, "tomato pasta")!!.id)
        assertEquals(RecipeLibrary.SALMON_RECIPE_ID, RecipeLibrary.findRecipe(recipes, "lemon herb salmon")!!.id)
        assertNull(RecipeLibrary.findRecipe(recipes, "chocolate souffle"))
        assertNull(RecipeLibrary.findRecipe(recipes, "   "))
        assertNull(RecipeLibrary.findById(recipes, ""))
    }

    @Test
    fun recipeNormalization_trimsClampsFiltersAndReindexes() {
        val messy = SpatialRecipe(
            id = "   ",
            title = "  Spicy Noodles  ",
            servings = 99,
            prepMinutes = -5,
            cookMinutes = 99_999,
            ingredients = listOf(
                RecipeIngredient("  Noodles ", 100.0, " g ", " dry "),
                RecipeIngredient("", 1.0, "g"),
                RecipeIngredient("Salt", 0.0, "g"),
                RecipeIngredient("Oil", Double.NaN, "ml"),
            ),
            steps = listOf(
                RecipeStep(9, "  Boil water  ", -10, 900, true, "  "),
                RecipeStep(4, "   ", 60, 100, true, null),
                RecipeStep(2, "Serve.", 999_999, null, false, "  Serve "),
            ),
            tags = listOf(" spicy ", "Spicy", "", "fast"),
        )
        val normalized = messy.normalized()
        assertEquals("custom-spicy-noodles", normalized.id)
        assertEquals("Spicy Noodles", normalized.title)
        assertEquals(RECIPE_MAX_SERVINGS, normalized.servings)
        assertEquals(0, normalized.prepMinutes)
        assertEquals(RECIPE_MAX_MINUTES, normalized.cookMinutes)
        assertEquals(1, normalized.ingredients.size)
        assertEquals("Noodles", normalized.ingredients.single().name)
        assertEquals("g", normalized.ingredients.single().unit)
        assertEquals("dry", normalized.ingredients.single().notes)
        assertEquals(2, normalized.steps.size)
        assertEquals(1, normalized.steps[0].index)
        assertEquals("Boil water", normalized.steps[0].instruction)
        assertNull(normalized.steps[0].suggestedTimerSeconds)
        assertEquals(500, normalized.steps[0].temperatureC)
        assertNull(normalized.steps[0].timerLabel)
        assertEquals(2, normalized.steps[1].index)
        assertEquals(RECIPE_MAX_TIMER_SECONDS, normalized.steps[1].suggestedTimerSeconds)
        assertFalse(normalized.steps[1].checkable)
        assertEquals("Serve", normalized.steps[1].timerLabel)
        assertEquals(listOf("spicy", "fast"), normalized.tags)
    }

    @Test
    fun recipeNormalization_generatesCustomIdWhenTitleHasNoSlug() {
        val recipe = SpatialRecipe(
            id = " ",
            title = "!!!",
            servings = 0,
            prepMinutes = 0,
            cookMinutes = 0,
            ingredients = emptyList(),
            steps = emptyList(),
        ).normalized()
        assertEquals("custom-recipe", recipe.id)
        assertEquals(1, recipe.servings)
        assertEquals("!!!", recipe.title)
    }

    @Test
    fun unitSystemEnum_togglesAndParsesWireValues() {
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, IngredientUnitSystem.METRIC.toggled())
        assertEquals(IngredientUnitSystem.METRIC, IngredientUnitSystem.US_CUSTOMARY.toggled())
        assertEquals(IngredientUnitSystem.METRIC, IngredientUnitSystem.fromWire("metric"))
        assertEquals(IngredientUnitSystem.METRIC, IngredientUnitSystem.fromWire(" GRAMS "))
        assertEquals(IngredientUnitSystem.METRIC, IngredientUnitSystem.fromWire("celsius"))
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, IngredientUnitSystem.fromWire("us_customary"))
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, IngredientUnitSystem.fromWire("US Customary"))
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, IngredientUnitSystem.fromWire("imperial"))
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, IngredientUnitSystem.fromWire("fahrenheit"))
        assertNull(IngredientUnitSystem.fromWire("kelvin"))
        assertNull(IngredientUnitSystem.fromWire(null))
        assertEquals("°C", IngredientUnitSystem.METRIC.temperatureSymbol)
        assertEquals("°F", IngredientUnitSystem.US_CUSTOMARY.temperatureSymbol)
    }

    @Test
    fun placementDefaults_pinWindowAboveCounterAtDimmingZero() {
        val placement = SpatialRecipePlacement()
        assertEquals("kitchen_counter", placement.anchor)
        assertTrue(placement.pinnedAboveCounter)
        assertEquals(0, placement.dimmingLevel)
        assertTrue(placement.distanceMeters > 0f)
        assertTrue(placement.widthMeters > 0f)
        assertTrue(placement.heightMeters > 0f)
        assertTrue(placement.tiltDegrees < 0f)

        val engine = builtInEngine()
        val state = engine.state.value
        assertEquals(0, state.dimmingLevel)
        assertTrue(state.pinnedAboveCounter)
        assertEquals("kitchen_counter", state.placement.anchor)
    }

    // ── Kitchen fraction + metric formatting ───────────────────────────────

    @Test
    fun fractionFormatter_formatsCommonKitchenFractions() {
        assertEquals("1/4", KitchenQuantityFormatter.formatFraction(0.25))
        assertEquals("1/3", KitchenQuantityFormatter.formatFraction(1.0 / 3.0))
        assertEquals("1/2", KitchenQuantityFormatter.formatFraction(0.5))
        assertEquals("2/3", KitchenQuantityFormatter.formatFraction(2.0 / 3.0))
        assertEquals("3/4", KitchenQuantityFormatter.formatFraction(0.75))
        assertEquals("1/8", KitchenQuantityFormatter.formatFraction(0.125))
        assertEquals("3/8", KitchenQuantityFormatter.formatFraction(0.375))
        assertEquals("5/8", KitchenQuantityFormatter.formatFraction(0.625))
        assertEquals("7/8", KitchenQuantityFormatter.formatFraction(0.875))
    }

    @Test
    fun fractionFormatter_formatsWholeAndMixedNumbers() {
        assertEquals("1 1/2", KitchenQuantityFormatter.formatFraction(1.5))
        assertEquals("2", KitchenQuantityFormatter.formatFraction(2.0))
        assertEquals("4 1/2", KitchenQuantityFormatter.formatFraction(4.5))
        assertEquals("1 1/3", KitchenQuantityFormatter.formatFraction(1.0 / 3.0 + 1.0))
        assertEquals("2", KitchenQuantityFormatter.formatFraction(1.999))
        assertEquals("0", KitchenQuantityFormatter.formatFraction(0.0))
        assertEquals("0", KitchenQuantityFormatter.formatFraction(-2.0))
        assertEquals("0", KitchenQuantityFormatter.formatFraction(Double.NaN))
        assertEquals("0.04", KitchenQuantityFormatter.formatFraction(0.04))
    }

    @Test
    fun metricFormatter_roundsKitchenFriendly() {
        assertEquals("240", KitchenQuantityFormatter.formatMetricValue(240.0))
        assertEquals("7.5", KitchenQuantityFormatter.formatMetricValue(7.5))
        assertEquals("5", KitchenQuantityFormatter.formatMetricValue(5.0))
        assertEquals("118", KitchenQuantityFormatter.formatMetricValue(118.3))
        assertEquals("1.3", KitchenQuantityFormatter.formatMetricValue(1.25))
        assertEquals("0", KitchenQuantityFormatter.formatMetricValue(0.0))
        assertEquals("0", KitchenQuantityFormatter.formatMetricValue(Double.POSITIVE_INFINITY))
        assertEquals("240", KitchenQuantityFormatter.formatQuantity(240.0, "g"))
        assertEquals("1 1/2", KitchenQuantityFormatter.formatQuantity(1.5, "cups"))
    }

    @Test
    fun pluralization_handlesUnitsAndCounts() {
        assertEquals("cup", KitchenQuantityFormatter.pluralizeUnit("cup", "1"))
        assertEquals("cup", KitchenQuantityFormatter.pluralizeUnit("cup", "1/2"))
        assertEquals("cup", KitchenQuantityFormatter.pluralizeUnit("cup", "3/4"))
        assertEquals("cups", KitchenQuantityFormatter.pluralizeUnit("cup", "1 1/2"))
        assertEquals("cups", KitchenQuantityFormatter.pluralizeUnit("cup", "2"))
        assertEquals("clove", KitchenQuantityFormatter.pluralizeUnit("clove", "1"))
        assertEquals("cloves", KitchenQuantityFormatter.pluralizeUnit("cloves", "2"))
        assertEquals("piece", KitchenQuantityFormatter.pluralizeUnit("piece", "1/2"))
        assertEquals("pieces", KitchenQuantityFormatter.pluralizeUnit("piece", "3"))
        assertEquals("leaves", KitchenQuantityFormatter.pluralizeUnit("leaf", "2"))
        assertEquals("pinches", KitchenQuantityFormatter.pluralizeUnit("pinch", "2"))
        assertEquals("g", KitchenQuantityFormatter.pluralizeUnit("g", "200"))
        assertEquals("tbsp", KitchenQuantityFormatter.pluralizeUnit("tbsp", "2"))
        assertEquals("", KitchenQuantityFormatter.pluralizeUnit("  ", "2"))
    }

    // ── Unit conversion ────────────────────────────────────────────────────

    @Test
    fun converter_metricToUsCustomary() {
        val flour = KitchenUnitConverter.convert(240.0, "g", IngredientUnitSystem.US_CUSTOMARY)
        assertTrue(flour.converted)
        assertEquals("oz", flour.unit)
        assertEquals("8 1/2", KitchenQuantityFormatter.formatFraction(flour.quantity))

        val water = KitchenUnitConverter.convert(240.0, "ml", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("cup", water.unit)
        assertEquals(1.0, water.quantity, 1e-9)

        val stock = KitchenUnitConverter.convert(360.0, "ml", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("cup", stock.unit)
        assertEquals(1.5, stock.quantity, 1e-9)

        val sauce = KitchenUnitConverter.convert(60.0, "ml", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("cup", sauce.unit)
        assertEquals(0.25, sauce.quantity, 1e-9)

        val oil = KitchenUnitConverter.convert(30.0, "ml", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("tbsp", oil.unit)
        assertEquals(2.0, oil.quantity, 1e-9)

        val spoonful = KitchenUnitConverter.convert(15.0, "ml", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("tbsp", spoonful.unit)
        assertEquals(1.0, spoonful.quantity, 1e-9)

        val yeast = KitchenUnitConverter.convert(5.0, "ml", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("tsp", yeast.unit)
        assertEquals(1.0, yeast.quantity, 1e-9)

        val salt = KitchenUnitConverter.convert(10.0, "ml", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("tsp", salt.unit)
        assertEquals(2.0, salt.quantity, 1e-9)

        val hundredGrams = KitchenUnitConverter.convert(100.0, "g", IngredientUnitSystem.US_CUSTOMARY)
        assertEquals("3 1/2", KitchenQuantityFormatter.formatFraction(hundredGrams.quantity))
    }

    @Test
    fun converter_usCustomaryToMetric() {
        val cup = KitchenUnitConverter.convert(1.0, "cup", IngredientUnitSystem.METRIC)
        assertTrue(cup.converted)
        assertEquals("ml", cup.unit)
        assertEquals(240.0, cup.quantity, 1e-9)

        val cups = KitchenUnitConverter.convert(1.5, "cups", IngredientUnitSystem.METRIC)
        assertEquals("ml", cups.unit)
        assertEquals(360.0, cups.quantity, 1e-9)

        val halfCup = KitchenUnitConverter.convert(0.5, "cup", IngredientUnitSystem.METRIC)
        assertEquals(120.0, halfCup.quantity, 1e-9)

        val tbsp = KitchenUnitConverter.convert(1.0, "tbsp", IngredientUnitSystem.METRIC)
        assertEquals("ml", tbsp.unit)
        assertEquals(15.0, tbsp.quantity, 1e-9)

        val tsp = KitchenUnitConverter.convert(1.0, "teaspoon", IngredientUnitSystem.METRIC)
        assertEquals("ml", tsp.unit)
        assertEquals(5.0, tsp.quantity, 1e-9)

        val ounce = KitchenUnitConverter.convert(1.0, "oz", IngredientUnitSystem.METRIC)
        assertEquals("g", ounce.unit)
        assertEquals(28.349523125, ounce.quantity, 1e-6)

        val pound = KitchenUnitConverter.convert(1.0, "lb", IngredientUnitSystem.METRIC)
        assertEquals("g", pound.unit)
        assertEquals(453.59237, pound.quantity, 1e-5)

        val grams = KitchenUnitConverter.convert(8.0, "ounces", IngredientUnitSystem.METRIC)
        assertEquals("g", grams.unit)
        assertEquals(226.796185, grams.quantity, 1e-5)
    }

    @Test
    fun converter_preservesSameSystemAndCountUnits() {
        val sameUs = KitchenUnitConverter.convert(1.5, "cups", IngredientUnitSystem.US_CUSTOMARY)
        assertFalse(sameUs.converted)
        assertEquals("cup", sameUs.unit)
        assertEquals(1.5, sameUs.quantity, 1e-9)

        val sameMetric = KitchenUnitConverter.convert(200.0, "g", IngredientUnitSystem.METRIC)
        assertFalse(sameMetric.converted)
        assertEquals("g", sameMetric.unit)
        assertEquals(200.0, sameMetric.quantity, 1e-9)

        val cloves = KitchenUnitConverter.convert(2.0, "cloves", IngredientUnitSystem.US_CUSTOMARY)
        assertFalse(cloves.converted)
        assertEquals("clove", cloves.unit)
        assertEquals(2.0, cloves.quantity, 1e-9)

        val blank = KitchenUnitConverter.convert(3.0, "", IngredientUnitSystem.METRIC)
        assertFalse(blank.converted)
        assertEquals("", blank.unit)
        assertEquals(3.0, blank.quantity, 1e-9)

        val liters = KitchenUnitConverter.convert(1.0, "L", IngredientUnitSystem.METRIC)
        assertFalse(liters.converted)
        assertEquals("l", liters.unit)
    }

    @Test
    fun converter_temperatureConversionAndFormatting() {
        assertEquals(392.0, KitchenQuantityFormatter.convertTemperature(200.0, IngredientUnitSystem.US_CUSTOMARY), 1e-9)
        assertEquals(32.0, KitchenQuantityFormatter.convertTemperature(0.0, IngredientUnitSystem.US_CUSTOMARY), 1e-9)
        assertEquals(100.0, KitchenQuantityFormatter.convertTemperature(100.0, IngredientUnitSystem.METRIC), 1e-9)
        assertEquals("392°F", KitchenQuantityFormatter.formatTemperature(200.0, IngredientUnitSystem.US_CUSTOMARY))
        assertEquals("32°F", KitchenQuantityFormatter.formatTemperature(0.0, IngredientUnitSystem.US_CUSTOMARY))
        assertEquals("212°F", KitchenQuantityFormatter.formatTemperature(100.0, IngredientUnitSystem.US_CUSTOMARY))
        assertEquals("100°C", KitchenQuantityFormatter.formatTemperature(100.0, IngredientUnitSystem.METRIC))
        assertEquals("374°F", KitchenQuantityFormatter.formatTemperature(190.0, IngredientUnitSystem.US_CUSTOMARY))
    }

    @Test
    fun durationAndClockFormatting() {
        assertEquals("9 minutes", KitchenQuantityFormatter.formatDurationSpoken(540))
        assertEquals("4 minutes 30 seconds", KitchenQuantityFormatter.formatDurationSpoken(270))
        assertEquals("1 minute", KitchenQuantityFormatter.formatDurationSpoken(60))
        assertEquals("1 second", KitchenQuantityFormatter.formatDurationSpoken(1))
        assertEquals("45 seconds", KitchenQuantityFormatter.formatDurationSpoken(45))
        assertEquals("1 hour", KitchenQuantityFormatter.formatDurationSpoken(3600))
        assertEquals("1 hour 1 minute 1 second", KitchenQuantityFormatter.formatDurationSpoken(3661))
        assertEquals("0 seconds", KitchenQuantityFormatter.formatDurationSpoken(0))

        assertEquals("0:00", KitchenQuantityFormatter.formatClock(0L))
        assertEquals("0:01", KitchenQuantityFormatter.formatClock(1L))
        assertEquals("9:00", KitchenQuantityFormatter.formatClock(540_000L))
        assertEquals("4:30", KitchenQuantityFormatter.formatClock(270_000L))
        assertEquals("4:30", KitchenQuantityFormatter.formatClock(269_001L))
        assertEquals("1:00:00", KitchenQuantityFormatter.formatClock(3_600_000L))
    }

    @Test
    fun describeStep_includesTemperatureAndTimerInActiveSystem() {
        val step = RecipeStep(2, "Whisk gently", 120, 190, true, null)
        assertEquals(
            "Whisk gently. Target temperature 190°C. Suggested timer: 2 minutes.",
            KitchenQuantityFormatter.describeStep(step, IngredientUnitSystem.METRIC),
        )
        assertEquals(
            "Whisk gently. Target temperature 374°F. Suggested timer: 2 minutes.",
            KitchenQuantityFormatter.describeStep(step, IngredientUnitSystem.US_CUSTOMARY),
        )
        val plain = RecipeStep(3, "Serve hot.", null, null, true, null)
        assertEquals("Serve hot.", KitchenQuantityFormatter.describeStep(plain, IngredientUnitSystem.METRIC))
    }

    @Test
    fun scaleIngredient_scalesAndConvertsFlour() {
        val flour = RecipeIngredient("All-purpose flour", 0.5, "cup")
        val usScaled = RecipeDisplayFormatter.scaleIngredient(
            flour,
            baseServings = 2,
            targetServings = 6,
            system = IngredientUnitSystem.US_CUSTOMARY,
        )
        assertEquals("1 1/2", usScaled.formattedQuantity)
        assertEquals("cups", usScaled.unit)
        assertEquals("1 1/2 cups", usScaled.quantityText)
        assertEquals("1 1/2 cups All-purpose flour", usScaled.displayText)
        assertEquals(1.5, usScaled.quantity, 1e-9)
        assertFalse(usScaled.converted)

        val metricScaled = RecipeDisplayFormatter.scaleIngredient(
            flour,
            baseServings = 2,
            targetServings = 6,
            system = IngredientUnitSystem.METRIC,
        )
        assertEquals("360", metricScaled.formattedQuantity)
        assertEquals("ml", metricScaled.unit)
        assertEquals("360 ml", metricScaled.quantityText)
        assertEquals("360 ml All-purpose flour", metricScaled.displayText)
        assertTrue(metricScaled.converted)
    }

    @Test
    fun scaleIngredient_convertsMetricToUsAndKeepsNotes() {
        val parmesan = RecipeIngredient("Parmesan", 240.0, "g", "finely grated")
        val us = RecipeDisplayFormatter.scaleIngredient(
            parmesan,
            baseServings = 2,
            targetServings = 2,
            system = IngredientUnitSystem.US_CUSTOMARY,
        )
        assertEquals("8 1/2", us.formattedQuantity)
        assertEquals("oz", us.unit)
        assertEquals("8 1/2 oz Parmesan (finely grated)", us.displayText)
        assertTrue(us.converted)

        val egg = RecipeIngredient("Large egg", 1.0, "piece")
        val threeEggs = RecipeDisplayFormatter.scaleIngredient(
            egg,
            baseServings = 2,
            targetServings = 6,
            system = IngredientUnitSystem.METRIC,
        )
        assertEquals("3 pieces", threeEggs.quantityText)
        assertEquals("3 pieces Large egg", threeEggs.displayText)
        assertFalse(threeEggs.converted)
    }

    // ── KitchenTimerManager ────────────────────────────────────────────────

    @Test
    fun timerManager_startsNamedTimersWithClockFormatting() {
        val manager = KitchenTimerManager()
        val pasta = manager.start("Pasta", 540)!!
        val roast = manager.start("Oven Roast", 35 * 60)!!
        val sauce = manager.start("Sauce", 4 * 60 + 30)!!
        assertEquals("9:00", pasta.formattedRemaining)
        assertEquals("35:00", roast.formattedRemaining)
        assertEquals("4:30", sauce.formattedRemaining)
        assertEquals(3, manager.size)
        assertEquals(3, manager.activeCount)
        assertEquals(KitchenTimerStatus.RUNNING, pasta.status)
        assertEquals("Pasta timer is done.", KitchenTimerManager.announcementTextFor("Pasta"))
        assertEquals("Your timer is done.", KitchenTimerManager.announcementTextFor("Timer"))
    }

    @Test
    fun timerManager_enforcesMaxEightTimers_andFreesSlotsOnDismiss() {
        val manager = KitchenTimerManager()
        repeat(RECIPE_MAX_TIMERS) { index ->
            assertNotNull(manager.start("Timer ${index + 1}", 60))
        }
        assertEquals(RECIPE_MAX_TIMERS, manager.size)
        assertNull(manager.start("Ninth", 60))
        assertNotNull(manager.dismiss("Timer 3"))
        assertEquals(RECIPE_MAX_TIMERS - 1, manager.size)
        assertNotNull(manager.start("Replacement", 60))
        assertNull(manager.start("Overflow", 60))
    }

    @Test
    fun timerManager_capacityClampsToEight() {
        val wide = KitchenTimerManager(maxTimers = 99)
        repeat(RECIPE_MAX_TIMERS) { wide.start("T$it", 30) }
        assertNull(wide.start("Overflow", 30))

        val tiny = KitchenTimerManager(maxTimers = 0)
        assertNotNull(tiny.start("Only", 30))
        assertNull(tiny.start("Second", 30))
    }

    @Test
    fun timerManager_tickDecrementsRunningTimersOnly() {
        val manager = KitchenTimerManager()
        manager.start("A", 60)
        manager.start("B", 120)
        manager.pause("B")
        val completed = manager.tick(30_000)
        assertTrue(completed.isEmpty())
        val a = manager.find("A")!!
        val b = manager.find("B")!!
        assertEquals(30_000L, a.remainingMs)
        assertEquals("0:30", a.formattedRemaining)
        assertEquals(0.5f, a.progress, 1e-4f)
        assertEquals(120_000L, b.remainingMs)
        assertEquals("2:00", b.formattedRemaining)
        assertEquals(KitchenTimerStatus.PAUSED, b.status)
        assertTrue(manager.tick(0).isEmpty())
        assertTrue(manager.tick(-5_000).isEmpty())
    }

    @Test
    fun timerManager_pauseFreezesAndResumeContinues() {
        val manager = KitchenTimerManager()
        val timer = manager.start("Pasta", 180)!!
        manager.tick(30_000)
        val paused = manager.pause("Pasta")!!
        assertEquals(KitchenTimerStatus.PAUSED, paused.status)
        assertEquals(150_000L, paused.remainingMs)
        assertNull(manager.pause("Pasta"))
        assertTrue(manager.tick(60_000).isEmpty())
        assertEquals(150_000L, manager.find(timer.id)!!.remainingMs)
        val resumed = manager.resume(timer.id)!!
        assertEquals(KitchenTimerStatus.RUNNING, resumed.status)
        assertNull(manager.resume(timer.id))
        manager.tick(30_000)
        assertEquals(120_000L, manager.find("Pasta")!!.remainingMs)
        assertEquals("2:00", manager.find("Pasta")!!.formattedRemaining)
    }

    @Test
    fun timerManager_addTimeExtendsRemainingAndTotal() {
        val manager = KitchenTimerManager()
        val timer = manager.start("Sauce", 270)!!
        manager.tick(30_000)
        val added = manager.addTime("Sauce", 60)!!
        assertEquals(300_000L, added.remainingMs)
        assertEquals(330_000L, added.totalDurationMs)
        assertEquals(60_000L, added.addedMs)
        assertEquals("5:00", added.formattedRemaining)
        assertNull(manager.addTime("Sauce", 0))
        assertNull(manager.addTime("Sauce", -10))
        assertNull(manager.addTime("Sauce", RECIPE_MAX_TIMER_SECONDS + 1))
        assertEquals(timer.id, added.id)
        val paused = manager.pause("Sauce")!!
        val extendedPaused = manager.addTime("Sauce", 30)!!
        assertEquals(KitchenTimerStatus.PAUSED, extendedPaused.status)
        assertEquals(330_000L, extendedPaused.remainingMs)
        assertEquals(paused.label, extendedPaused.label)
    }

    @Test
    fun timerManager_rejectsOperationsOnCompletedTimers() {
        val manager = KitchenTimerManager()
        manager.start("Bread", 10)
        manager.tick(10_000)
        val completed = manager.find("Bread")!!
        assertEquals(KitchenTimerStatus.COMPLETED, completed.status)
        assertEquals(0L, completed.remainingMs)
        assertEquals("0:00", completed.formattedRemaining)
        assertNull(manager.addTime("Bread", 60))
        assertNull(manager.pause("Bread"))
        assertNull(manager.resume("Bread"))
        assertNotNull(manager.dismiss("Bread"))
        assertTrue(manager.timers.isEmpty())
    }

    @Test
    fun timerManager_tickCompletesTimersAndAnnouncesOnce() {
        val announcements = mutableListOf<KitchenAnnouncement>()
        val manager = KitchenTimerManager(onAnnouncement = { announcements += it })
        manager.start("Pasta", 540)
        manager.start("Sauce", 270)
        val first = manager.tick(300_000)
        assertEquals(listOf("Sauce"), first.map { it.label })
        assertEquals(1, announcements.size)
        assertEquals("Sauce timer is done.", announcements[0].spokenText)
        assertEquals("Sauce", announcements[0].label)
        assertTrue(announcements[0].id.isNotBlank())
        assertEquals(KitchenTimerStatus.COMPLETED, manager.find("Sauce")!!.status)
        assertEquals("4:00", manager.find("Pasta")!!.formattedRemaining)

        val second = manager.tick(240_000)
        assertEquals(listOf("Pasta"), second.map { it.label })
        assertEquals(2, announcements.size)
        assertEquals("Pasta timer is done.", announcements[1].spokenText)

        assertTrue(manager.tick(60_000).isEmpty())
        assertEquals(2, announcements.size)
    }

    @Test
    fun timerManager_defaultLabelAnnouncesGenericText() {
        val announcements = mutableListOf<KitchenAnnouncement>()
        val manager = KitchenTimerManager(onAnnouncement = { announcements += it })
        val timer = manager.start("   ", 30)!!
        assertEquals("Timer", timer.label)
        manager.tick(30_000)
        assertEquals("Your timer is done.", announcements.single().spokenText)
    }

    @Test
    fun timerManager_rejectsInvalidDurations() {
        val manager = KitchenTimerManager()
        assertNull(manager.start("Zero", 0))
        assertNull(manager.start("Negative", -5))
        assertNull(manager.start("Too long", RECIPE_MAX_TIMER_SECONDS + 1))
        assertNull(manager.startMs("Milliseconds zero", 0L))
        assertNull(manager.startMs("Milliseconds over", RECIPE_MAX_TIMER_MS + 1))
        assertNotNull(manager.start("Exactly max", RECIPE_MAX_TIMER_SECONDS))
        assertTrue(manager.timers.isNotEmpty())
    }

    @Test
    fun timerManager_normalizesLabels() {
        assertEquals("Pasta", KitchenTimerManager.normalizeLabel("  pasta   timer "))
        assertEquals("Oven Roast", KitchenTimerManager.normalizeLabel("Oven Roast"))
        assertEquals("Oven Roast", KitchenTimerManager.normalizeLabel("oven roast timer"))
        assertEquals("Timer", KitchenTimerManager.normalizeLabel(""))
        assertEquals("Timer", KitchenTimerManager.normalizeLabel("   "))
        assertEquals("Timer", KitchenTimerManager.normalizeLabel("timer"))
        val long = KitchenTimerManager.normalizeLabel("a".repeat(80))
        assertEquals(40, long.length)
        assertTrue(long.first().isUpperCase())
        assertEquals("Your timer is done.", KitchenTimerManager.announcementTextFor(""))
        assertEquals("Pasta timer is done.", KitchenTimerManager.announcementTextFor("Pasta"))
    }

    @Test
    fun timerManager_findsByPartialLabelAndCaseInsensitive() {
        val manager = KitchenTimerManager()
        val timer = manager.start("Oven Roast", 600)!!
        assertEquals(timer.id, manager.find("oven roast")!!.id)
        assertEquals(timer.id, manager.find(timer.id)!!.id)
        assertEquals(timer.id, manager.find("roast")!!.id)
        assertEquals("Oven Roast", manager.find("oven")!!.label)
        assertNull(manager.find("nonexistent"))
        assertNull(manager.find("   "))
    }

    @Test
    fun timerManager_clearReturnsRemovedTimers() {
        val manager = KitchenTimerManager()
        manager.start("A", 60)
        manager.start("B", 120)
        val removed = manager.clear()
        assertEquals(listOf("A", "B"), removed.map { it.label })
        assertTrue(manager.timers.isEmpty())
        assertTrue(manager.clear().isEmpty())
    }

    // ── Engine state, scaling & navigation ─────────────────────────────────

    @Test
    fun engine_initialState_hasStarterRecipeAtDimmingZero() {
        val engine = builtInEngine(clock = { 5_000L })
        val state = engine.state.value
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, state.recipe.id)
        assertEquals("Weeknight Tomato Basil Pasta", state.recipe.title)
        assertEquals(2, state.baseServings)
        assertEquals(2, state.servings)
        assertEquals(IngredientUnitSystem.METRIC, state.unitSystem)
        assertEquals(1, state.currentStepNumber)
        assertEquals(0, state.currentStepIndex)
        assertEquals(5, state.stepCount)
        assertEquals(8, state.scaledIngredients.size)
        assertEquals("200 g", state.scaledIngredients.first().quantityText)
        assertEquals("200 g Spaghetti (dried)", state.scaledIngredients.first().displayText)
        assertEquals(30, state.totalMinutes)
        assertEquals(0f, state.progressFraction, 1e-6f)
        assertEquals(0, state.dimmingLevel)
        assertTrue(state.pinnedAboveCounter)
        assertTrue(state.timers.isEmpty())
        assertNull(state.lastAnnouncement)
        assertTrue(state.announcements.isEmpty())
        assertFalse(state.completed)
        assertEquals(0L, state.revision)
        assertEquals(5_000L, state.updatedAtMillis)
    }

    @Test
    fun engine_exposesStateFlowAndTracksRevisionAndClock() = runTest {
        var now = 5_000L
        val engine = SpatialRecipeCompanionEngine(clock = { now })
        assertEquals(5_000L, engine.state.value.updatedAtMillis)
        assertEquals(0L, engine.state.value.revision)
        val initial = engine.state.first()
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, initial.recipe.id)

        now = 9_000L
        val updated = engine.setServings(4)
        assertEquals(1L, updated.revision)
        assertEquals(9_000L, updated.updatedAtMillis)
        assertEquals(4, engine.state.first().servings)

        val unchanged = engine.setServings(4)
        assertEquals(1L, unchanged.revision)
        assertEquals(updated, unchanged)
    }

    @Test
    fun engine_voiceUsesInjectedClockAndRevisionIncrements() {
        var now = 100L
        val engine = SpatialRecipeCompanionEngine(clock = { now })
        now = 250L
        val outcome = engine.handleVoiceCommand("Next step")
        assertTrue(outcome.handled)
        assertEquals(1L, outcome.state.revision)
        assertEquals(250L, outcome.state.updatedAtMillis)
        val repeated = engine.handleVoiceCommand("Repeat step")
        assertEquals(1L, repeated.state.revision)
    }

    @Test
    fun engine_scalingServings_scalesAllIngredients() {
        val engine = builtInEngine()
        val scaled = engine.setServings(6)
        assertEquals(6, scaled.servings)
        val byName = scaled.scaledIngredients.associateBy { it.name }
        assertEquals("600 g", byName.getValue("Spaghetti").quantityText)
        assertEquals("900 g", byName.getValue("Cherry tomatoes").quantityText)
        assertEquals("90 ml", byName.getValue("Olive oil").quantityText)
        assertEquals("6 cloves", byName.getValue("Garlic").quantityText)
        assertEquals("45 g", byName.getValue("Fresh basil").quantityText)
        assertEquals("120 g", byName.getValue("Parmesan").quantityText)
        assertEquals("15 g", byName.getValue("Fine salt").quantityText)
        assertEquals("6 g", byName.getValue("Black pepper").quantityText)

        assertEquals(1, engine.setServings(0).servings)
        assertEquals(100, engine.state.value.scaledIngredients.first().quantity.let { it.toInt() })
        assertEquals(RECIPE_MAX_SERVINGS, engine.setServings(999).servings)
        assertEquals("2400 g", engine.state.value.scaledIngredients.first().quantityText)
        assertEquals(1, engine.scaleServings(-100).servings)
        assertEquals("100 g", engine.state.value.scaledIngredients.first().quantityText)
        assertEquals("1 clove", engine.state.value.scaledIngredients.first { it.name == "Garlic" }.quantityText)
    }

    @Test
    fun engine_scaleServings_increaseDecreaseAndClamp() {
        val engine = builtInEngine()
        assertEquals(3, engine.increaseServings().servings)
        assertEquals(4, engine.increaseServings().servings)
        assertEquals(3, engine.decreaseServings().servings)
        val one = engine.scaleServings(-99)
        assertEquals(1, one.servings)
        assertEquals("100 g", one.scaledIngredients.first().quantityText)
        assertEquals("1 clove", one.scaledIngredients.first { it.name == "Garlic" }.quantityText)
        assertEquals(RECIPE_MAX_SERVINGS, engine.scaleServings(500).servings)
    }

    @Test
    fun engine_toggleUnitSystem_convertsIngredientsAndBack() {
        val engine = builtInEngine()
        val us = engine.toggleUnitSystem()
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, us.unitSystem)
        val byName = us.scaledIngredients.associateBy { it.name }
        assertEquals("7 oz", byName.getValue("Spaghetti").quantityText)
        assertEquals("2 tbsp", byName.getValue("Olive oil").quantityText)
        assertEquals("2 cloves", byName.getValue("Garlic").quantityText)
        assertTrue(byName.getValue("Spaghetti").converted)
        assertFalse(byName.getValue("Garlic").converted)

        val metric = engine.setUnitSystem(IngredientUnitSystem.METRIC)
        assertEquals("200 g", metric.scaledIngredients.first().quantityText)
        assertEquals("30 ml", metric.scaledIngredients.first { it.name == "Olive oil" }.quantityText)
    }

    @Test
    fun engine_customRecipe_twoToSixServings_convertsCups() {
        val recipe = stockRecipe()
        val usEngine = builtInEngine(
            recipeId = recipe.id,
            system = IngredientUnitSystem.US_CUSTOMARY,
            recipes = listOf(recipe),
        )
        assertEquals("1/2 cup", usEngine.state.value.scaledIngredients.first().quantityText)
        val six = usEngine.setServings(6)
        assertEquals("1 1/2 cups", six.scaledIngredients.first().quantityText)
        assertEquals("6 pieces", six.scaledIngredients[1].quantityText)
        assertEquals("1 1/2 cups Vegetable stock (unsalted)", six.scaledIngredients.first().displayText)

        val metricEngine = builtInEngine(
            recipeId = recipe.id,
            system = IngredientUnitSystem.METRIC,
            recipes = listOf(recipe),
        )
        assertEquals("120 ml", metricEngine.state.value.scaledIngredients.first().quantityText)
        assertEquals("360 ml", metricEngine.setServings(6).scaledIngredients.first().quantityText)
    }

    @Test
    fun engine_stepNavigation_nextPreviousGoToAndBounds() {
        val engine = builtInEngine()
        val step2 = engine.nextStep()
        assertEquals(2, step2.currentStepNumber)
        assertEquals(1, step2.currentStepIndex)
        assertTrue(step2.canGoNext)
        assertTrue(step2.canGoPrevious)

        val last = engine.goToStep(5)
        assertEquals(5, last.currentStepNumber)
        assertFalse(last.canGoNext)
        val revisionAtLast = last.revision
        assertEquals(last, engine.nextStep())
        assertEquals(revisionAtLast, engine.state.value.revision)

        assertEquals(4, engine.previousStep().currentStepNumber)
        assertEquals(1, engine.goToStep(1).currentStepNumber)
        val revisionAtFirst = engine.state.value.revision
        assertEquals(engine.state.value, engine.previousStep())
        assertEquals(revisionAtFirst, engine.state.value.revision)

        assertEquals(3, engine.goToStepAt(2).currentStepIndex.let { it + 1 })
        assertEquals(5, engine.goToStep(5).currentStepNumber)
        assertEquals(5, engine.goToStep(99).currentStepNumber)
        assertEquals(5, engine.goToStepAt(-1).currentStepNumber)
        assertEquals(5, engine.goToStepAt(9).currentStepNumber)
    }

    @Test
    fun engine_checkOffStep_advancesAndCompletesRecipe() {
        val engine = builtInEngine()
        val afterFirst = engine.checkOffCurrentStep()
        assertEquals(setOf(1), afterFirst.checkedStepIndices)
        assertEquals(2, afterFirst.currentStepNumber)
        assertEquals(1, afterFirst.checkedStepCount)
        assertFalse(afterFirst.completed)
        assertEquals(0.2f, afterFirst.progressFraction, 1e-4f)

        repeat(4) { engine.checkOffCurrentStep() }
        val done = engine.state.value
        assertTrue(done.completed)
        assertTrue(done.allStepsChecked)
        assertEquals(5, done.checkedStepCount)
        assertEquals(1f, done.progressFraction, 1e-4f)
        assertEquals(5, done.currentStepNumber)

        val revisionAtDone = done.revision
        assertEquals(done, engine.checkOffCurrentStep())
        assertEquals(revisionAtDone, engine.state.value.revision)
    }

    @Test
    fun engine_nonCheckableSteps_areSkippedForCompletion() {
        val recipe = SpatialRecipe(
            id = "note-test",
            title = "Note Test",
            servings = 2,
            prepMinutes = 1,
            cookMinutes = 1,
            ingredients = listOf(RecipeIngredient("Water", 200.0, "ml")),
            steps = listOf(
                RecipeStep(1, "First real step.", checkable = true),
                RecipeStep(2, "Just a heads up.", checkable = false),
                RecipeStep(3, "Final real step.", checkable = true),
            ),
        )
        val engine = builtInEngine(recipes = listOf(recipe), recipeId = "note-test")
        val afterFirst = engine.checkOffCurrentStep()
        assertEquals(setOf(1), afterFirst.checkedStepIndices)
        assertEquals(3, afterFirst.currentStepNumber)
        assertFalse(afterFirst.completed)
        assertEquals(2, afterFirst.checkableStepCount)
        assertEquals(0.5f, afterFirst.progressFraction, 1e-4f)

        engine.goToStep(2)
        val atNote = engine.state.value
        assertEquals(atNote, engine.checkOffCurrentStep())

        engine.goToStep(3)
        val completed = engine.checkOffCurrentStep()
        assertTrue(completed.completed)
        assertEquals(setOf(1, 3), completed.checkedStepIndices)
        assertTrue(completed.allStepsChecked)
        assertEquals(2, completed.checkedStepCount)
        assertEquals(1f, completed.progressFraction, 1e-4f)
    }

    @Test
    fun engine_resetSteps_clearsChecksAndCompletion() {
        val engine = builtInEngine()
        repeat(5) { engine.checkOffCurrentStep() }
        assertTrue(engine.state.value.completed)
        val reset = engine.resetSteps()
        assertEquals(0, reset.currentStepIndex)
        assertTrue(reset.checkedStepIndices.isEmpty())
        assertFalse(reset.completed)
        assertEquals(0f, reset.progressFraction, 1e-4f)
    }

    @Test
    fun engine_recipeWithoutSteps_staysSafe() {
        val recipe = SpatialRecipe(
            id = "empty-steps",
            title = "Empty Steps",
            servings = 2,
            prepMinutes = 1,
            cookMinutes = 1,
            ingredients = listOf(RecipeIngredient("Water", 100.0, "ml")),
            steps = emptyList(),
        )
        val engine = builtInEngine(recipes = listOf(recipe), recipeId = "empty-steps")
        val state = engine.state.value
        assertNull(state.currentStep)
        assertEquals(0, state.stepCount)
        assertEquals(state, engine.nextStep())
        assertEquals(state, engine.previousStep())
        assertEquals(state, engine.checkOffCurrentStep())
        assertNull(engine.startTimerForCurrentStep())
        val outcome = engine.handleVoiceCommand("next step")
        assertEquals("This recipe has no steps.", outcome.spokenFeedback)
        assertNull(engine.importRecipeJson("{}"))
    }

    // ── Engine timers ──────────────────────────────────────────────────────

    @Test
    fun engine_startTimerForCurrentStep_usesStepMetadata() {
        val engine = builtInEngine()
        val timer = engine.startTimerForCurrentStep()!!
        assertEquals("Pasta", timer.label)
        assertEquals("9:00", timer.formattedRemaining)
        assertEquals(1, timer.stepIndex)
        assertEquals(1, engine.state.value.timers.size)
        assertEquals(1, engine.state.value.activeTimerCount)

        engine.goToStep(4)
        assertNull(engine.startTimerForCurrentStep())

        engine.goToStep(2)
        val garlic = engine.startTimerForCurrentStep()!!
        assertEquals("Garlic", garlic.label)
        assertEquals("1:00", garlic.formattedRemaining)
        assertEquals(2, engine.state.value.timers.size)
    }

    @Test
    fun engine_timerLifecycle_updatesStateAndAnnouncesCompletion() {
        val engine = builtInEngine()
        val started = engine.startTimer("Pasta", 540)!!
        assertEquals("Pasta", started.label)
        assertEquals("9:00", started.formattedRemaining)
        val revAfterStart = engine.state.value.revision

        assertTrue(engine.tick(90_000).isEmpty())
        assertEquals("7:30", engine.state.value.timers.single().formattedRemaining)
        assertEquals(450_000L, engine.state.value.timers.single().remainingMs)
        assertTrue(engine.state.value.revision > revAfterStart)

        val paused = engine.pauseTimer("Pasta")!!
        assertEquals(KitchenTimerStatus.PAUSED, paused.status)
        assertEquals(KitchenTimerStatus.PAUSED, engine.state.value.timers.single().status)
        assertNull(engine.pauseTimer("Pasta"))

        engine.tick(60_000)
        assertEquals(450_000L, engine.state.value.timers.single().remainingMs)

        val resumed = engine.resumeTimer("Pasta")!!
        assertEquals(KitchenTimerStatus.RUNNING, resumed.status)
        assertNull(engine.resumeTimer("Pasta"))

        val extended = engine.addTimerTime("Pasta", 60)!!
        assertEquals(510_000L, extended.remainingMs)
        assertEquals("8:30", extended.formattedRemaining)
        assertNull(engine.addTimerTime("Pasta", 0))

        val completed = engine.tick(510_000)
        assertEquals(1, completed.size)
        val done = engine.state.value.timers.single()
        assertEquals(KitchenTimerStatus.COMPLETED, done.status)
        assertEquals("0:00", done.formattedRemaining)
        assertEquals("Pasta timer is done.", engine.state.value.lastAnnouncement)
        assertEquals(1, engine.state.value.announcements.size)
        assertEquals("Pasta timer is done.", engine.state.value.announcements.single().spokenText)
        assertEquals("Pasta", engine.state.value.announcements.single().label)

        engine.tick(1_000)
        assertEquals(1, engine.state.value.announcements.size)
        assertNull(engine.addTimerTime("Pasta", 30))
        val removed = engine.dismissTimer("Pasta")!!
        assertEquals("Pasta", removed.label)
        assertTrue(engine.state.value.timers.isEmpty())
        assertEquals("Pasta timer is done.", engine.state.value.lastAnnouncement)
    }

    @Test
    fun engine_concurrentNamedTimers_matchSpecExamples() {
        val engine = builtInEngine()
        engine.startTimer("Pasta", 9 * 60)
        engine.startTimer("Oven Roast", 35 * 60)
        engine.startTimer("Sauce", 4 * 60 + 30)
        val byLabel = engine.state.value.timers.associateBy { it.label }
        assertEquals("9:00", byLabel.getValue("Pasta").formattedRemaining)
        assertEquals("35:00", byLabel.getValue("Oven Roast").formattedRemaining)
        assertEquals("4:30", byLabel.getValue("Sauce").formattedRemaining)

        engine.tick(2 * minute + 30_000)
        val later = engine.state.value.timers.associateBy { it.label }
        assertEquals("6:30", later.getValue("Pasta").formattedRemaining)
        assertEquals("32:30", later.getValue("Oven Roast").formattedRemaining)
        assertEquals("2:00", later.getValue("Sauce").formattedRemaining)

        engine.addTimerTime("Oven Roast", 120)
        engine.pauseTimer("Sauce")
        engine.dismissTimer("Pasta")
        val updated = engine.state.value.timers.associateBy { it.label }
        assertEquals(2, updated.size)
        assertEquals("34:30", updated.getValue("Oven Roast").formattedRemaining)
        assertEquals(KitchenTimerStatus.PAUSED, updated.getValue("Sauce").status)
    }

    @Test
    fun engine_dismissAllTimers_clearsAndCommits() {
        val engine = builtInEngine()
        engine.startTimer("A", 60)
        engine.startTimer("B", 120)
        val removed = engine.dismissAllTimers()
        assertEquals(listOf("A", "B"), removed.map { it.label })
        assertTrue(engine.state.value.timers.isEmpty())
        assertEquals(0, engine.state.value.activeTimerCount)
        assertTrue(engine.dismissAllTimers().isEmpty())
    }

    @Test
    fun engine_selectRecipe_resetsSessionAndKeepsUnitSystem() {
        val engine = builtInEngine(system = IngredientUnitSystem.US_CUSTOMARY)
        engine.setServings(4)
        engine.startTimer("Pasta", 540)
        engine.checkOffCurrentStep()
        assertTrue(engine.state.value.checkedStepIndices.isNotEmpty())
        assertTrue(engine.state.value.timers.isNotEmpty())

        assertTrue(engine.selectRecipe(RecipeLibrary.PANCAKES_RECIPE_ID))
        val state = engine.state.value
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, state.recipe.id)
        assertEquals("Buttermilk Pancakes", state.recipe.title)
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, state.unitSystem)
        assertEquals(2, state.servings)
        assertEquals(0, state.currentStepIndex)
        assertTrue(state.checkedStepIndices.isEmpty())
        assertTrue(state.timers.isEmpty())
        assertNull(state.lastAnnouncement)
        assertEquals("1 1/2 cups", state.scaledIngredients.first().quantityText)
        assertFalse(engine.selectRecipe("does-not-exist"))
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, engine.state.value.recipe.id)
    }

    // ── Ingredient lookup + JSON import/export ─────────────────────────────

    @Test
    fun engine_lookupIngredient_matchesNamesPluralsAndUnits() {
        val engine = builtInEngine(system = IngredientUnitSystem.US_CUSTOMARY)
        engine.selectRecipe(RecipeLibrary.PANCAKES_RECIPE_ID)
        val flour = engine.lookupIngredient("How much flour?")
        assertNotNull(flour)
        assertEquals("All-purpose flour", flour!!.name)
        assertEquals("1 1/2 cups", flour.quantityText)
        assertEquals("1 1/2 cups", flour.quantityText)

        val butter = engine.lookupIngredient("butter")
        assertNotNull(butter)
        assertEquals("Unsalted butter", butter!!.name)

        val sugar = engine.lookupIngredient("how many grams of sugar")
        assertNotNull(sugar)
        assertEquals("Granulated sugar", sugar!!.name)

        val egg = engine.lookupIngredient("eggs")
        assertNotNull(egg)
        assertEquals("Large egg", egg!!.name)

        val pastaEngine = builtInEngine()
        val tomato = pastaEngine.lookupIngredient("tomato")
        assertNotNull(tomato)
        assertEquals("Cherry tomatoes", tomato!!.name)
        assertEquals("300 g", tomato.quantityText)

        assertNull(pastaEngine.lookupIngredient("saffron"))
        assertNull(pastaEngine.lookupIngredient("   "))
        assertNull(pastaEngine.lookupIngredient("how much do i need"))
    }

    @Test
    fun engine_importRecipeJson_addsSelectsAndExports() {
        val engine = builtInEngine(system = IngredientUnitSystem.US_CUSTOMARY)
        val imported = engine.importRecipeJson(customStockJson)
        assertNotNull(imported)
        assertEquals("house-vegetable-stock", imported!!.id)
        assertEquals("House Vegetable Stock", imported.title)
        assertEquals(2, imported.steps.size)
        val state = engine.state.value
        assertEquals("house-vegetable-stock", state.recipe.id)
        assertEquals(4, state.recipes.size)
        assertEquals(1, state.currentStepNumber)
        assertEquals(0, state.currentStepIndex)
        assertEquals("1/2 cup", state.scaledIngredients.first().quantityText)
        assertEquals(120.0, KitchenUnitConverter.convert(0.5, "cup", IngredientUnitSystem.METRIC).quantity, 1e-9)

        val exported = engine.exportRecipeJson()
        assertTrue(exported.contains("house-vegetable-stock"))
        assertTrue(exported.contains("House Vegetable Stock"))
        assertTrue(exported.contains("Simmer everything gently."))
        val pretty = engine.exportRecipeJson(pretty = true)
        assertTrue(pretty.contains("\n"))
        assertEquals("house-vegetable-stock", SpatialRecipeJson.decode(exported)!!.id)

        val bad = engine.importRecipeJson("{not json")
        assertNull(bad)
        assertEquals("house-vegetable-stock", engine.state.value.recipe.id)
        assertEquals(4, engine.state.value.recipes.size)
    }

    @Test
    fun engine_importRecipeJson_replacesExistingIdWithoutDuplicating() {
        val engine = builtInEngine()
        engine.importRecipeJson(customStockJson)
        val replacement = customStockJson.replace("House Vegetable Stock", "Roasted Vegetable Stock")
        val imported = engine.importRecipeJson(replacement)
        assertNotNull(imported)
        assertEquals("Roasted Vegetable Stock", imported!!.title)
        assertEquals(4, engine.state.value.recipes.size)
        assertEquals("Roasted Vegetable Stock", engine.state.value.recipe.title)
        assertEquals("house-vegetable-stock", engine.state.value.recipe.id)
    }

    @Test
    fun engine_exportRecipeJson_canTargetCatalogRecipe() {
        val engine = builtInEngine()
        engine.selectRecipe(RecipeLibrary.SALMON_RECIPE_ID)
        val salmonJson = engine.exportRecipeJson(RecipeLibrary.SALMON_RECIPE_ID)
        assertTrue(salmonJson.contains("Sheet-Pan Lemon Herb Salmon"))
        val fallback = engine.exportRecipeJson("missing-recipe")
        assertTrue(fallback.contains("Sheet-Pan Lemon Herb Salmon"))
    }

    @Test
    fun engine_invalidInitialRecipe_fallsBackToStarterOrFirstAvailable() {
        val fallback = builtInEngine(recipeId = "does-not-exist")
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, fallback.state.value.recipe.id)

        val fuzzy = builtInEngine(recipeId = "buttermilk pancakes")
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, fuzzy.state.value.recipe.id)

        val customOnly = builtInEngine(recipeId = "missing", recipes = listOf(stockRecipe()))
        assertEquals("stock-test", customOnly.state.value.recipe.id)

        val noRecipes = builtInEngine(recipes = emptyList())
        assertEquals(3, noRecipes.state.value.recipes.size)
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, noRecipes.state.value.recipe.id)
    }

    // ── JSON codec ─────────────────────────────────────────────────────────

    @Test
    fun recipeJson_roundTripsCompactAndPretty() {
        val pancakes = RecipeLibrary.builtInRecipes[1]
        val encoded = SpatialRecipeJson.encode(pancakes)
        assertTrue(encoded.contains("Buttermilk Pancakes"))
        assertFalse(encoded.contains("\n"))
        val decoded = SpatialRecipeJson.decode(encoded)
        assertEquals(pancakes.normalized(), decoded)

        val pretty = SpatialRecipeJson.encode(pancakes, pretty = true)
        assertTrue(pretty.contains("\n"))
        assertEquals(pancakes.normalized(), SpatialRecipeJson.decode(pretty))

        val unnormalized = stockRecipe(id = "  spaced-id  ", title = "  Spaced Title  ")
        val decodedSpaced = SpatialRecipeJson.decode(SpatialRecipeJson.encode(unnormalized))!!
        assertEquals("spaced-id", decodedSpaced.id)
        assertEquals("Spaced Title", decodedSpaced.title)
    }

    @Test
    fun recipeJson_decodesEnvelopeListAndEnvelopeOfRecipes() {
        val pancakes = RecipeLibrary.builtInRecipes[1]
        val encoded = SpatialRecipeJson.encode(pancakes)
        assertEquals(pancakes.normalized(), SpatialRecipeJson.decode("""{"recipe": $encoded}"""))
        assertEquals(pancakes.normalized(), SpatialRecipeJson.decode("[$encoded]"))

        val allEncoded = SpatialRecipeJson.encodeList(RecipeLibrary.builtInRecipes)
        val decodedList = SpatialRecipeJson.decodeAll(allEncoded)
        assertEquals(3, decodedList.size)
        assertEquals(RecipeLibrary.builtInRecipes.map { it.normalized() }, decodedList)

        val envelope = """{"recipes": $allEncoded}"""
        assertEquals(3, SpatialRecipeJson.decodeAll(envelope).size)

        val singleEnvelope = """{"recipe": $encoded}"""
        assertEquals(1, SpatialRecipeJson.decodeAll(singleEnvelope).size)

        val onlyRecipe = """{"recipe": ${SpatialRecipeJson.encode(RecipeLibrary.builtInRecipes[0])}}"""
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, SpatialRecipeJson.decodeAll(onlyRecipe).single().id)
    }

    @Test
    fun recipeJson_handlesMalformedAndEmptySafely() {
        assertNull(SpatialRecipeJson.decode(null))
        assertNull(SpatialRecipeJson.decode(""))
        assertNull(SpatialRecipeJson.decode("   "))
        assertNull(SpatialRecipeJson.decode("{not json"))
        assertNull(SpatialRecipeJson.decode("{}"))
        assertNull(SpatialRecipeJson.decode("""{"recipe": "oops"}"""))
        assertTrue(SpatialRecipeJson.decodeAll(null).isEmpty())
        assertTrue(SpatialRecipeJson.decodeAll("nonsense").isEmpty())
        assertTrue(SpatialRecipeJson.decodeAll("[]").isEmpty())
        assertTrue(SpatialRecipeJson.decodeAll("""{"recipes": []}""").isEmpty())
    }

    // ── Voice navigation & kitchen commands ────────────────────────────────

    @Test
    fun voice_nextStep_speaksStepAndAdvances() {
        val engine = builtInEngine()
        val outcome = engine.handleVoiceCommand("Next step")
        assertTrue(outcome.handled)
        assertEquals(RecipeVoiceIntent.NEXT_STEP, outcome.intent)
        assertEquals(2, outcome.state.currentStepNumber)
        assertTrue(outcome.spokenFeedback.startsWith("Step 2 of 5."))
        assertTrue(outcome.spokenFeedback.contains("Target temperature 160°C."))
        assertTrue(outcome.spokenFeedback.contains("Suggested timer: 1 minute."))
        assertEquals(outcome.state, engine.state.value)
    }

    @Test
    fun voice_nextStep_atLastStep_reportsWithoutAdvancing() {
        val engine = builtInEngine()
        engine.goToStep(5)
        val before = engine.state.value
        val outcome = engine.handleVoiceCommand("next")
        assertTrue(outcome.handled)
        assertEquals(RecipeVoiceIntent.NEXT_STEP, outcome.intent)
        assertEquals("You're already on the last step. Say repeat step or check off step.", outcome.spokenFeedback)
        assertEquals(before, outcome.state)
    }

    @Test
    fun voice_previousStep_andGoToSpecificStep() {
        val engine = builtInEngine()
        val first = engine.handleVoiceCommand("previous step")
        assertEquals(RecipeVoiceIntent.PREVIOUS_STEP, first.intent)
        assertEquals("You're on the first step.", first.spokenFeedback)

        engine.goToStep(3)
        val back = engine.handleVoiceCommand("go back")
        assertEquals(RecipeVoiceIntent.PREVIOUS_STEP, back.intent)
        assertEquals(2, back.state.currentStepNumber)

        val go = engine.handleVoiceCommand("Go to step 4")
        assertTrue(go.handled)
        assertEquals(RecipeVoiceIntent.GO_TO_STEP, go.intent)
        assertEquals(4, go.state.currentStepNumber)
        assertTrue(go.spokenFeedback.startsWith("Step 4 of 5."))

        val wordNumber = engine.handleVoiceCommand("step five")
        assertEquals(RecipeVoiceIntent.GO_TO_STEP, wordNumber.intent)
        assertEquals(5, wordNumber.state.currentStepNumber)

        val missing = engine.handleVoiceCommand("skip to step 9")
        assertEquals(RecipeVoiceIntent.GO_TO_STEP, missing.intent)
        assertEquals("There is no step 9. This recipe has 5 steps.", missing.spokenFeedback)
        assertEquals(5, missing.state.currentStepNumber)
    }

    @Test
    fun voice_repeatStep_repeatsCurrentInstruction() {
        val engine = builtInEngine()
        val outcome = engine.handleVoiceCommand("repeat step")
        assertTrue(outcome.handled)
        assertEquals(RecipeVoiceIntent.REPEAT_STEP, outcome.intent)
        assertTrue(outcome.spokenFeedback.startsWith("Step 1 of 5."))
        assertTrue(outcome.spokenFeedback.contains("Bring a large pot of salted water"))
        assertTrue(outcome.spokenFeedback.contains("Target temperature 100°C."))
        assertTrue(outcome.spokenFeedback.contains("Suggested timer: 9 minutes."))
        assertEquals(0L, outcome.state.revision)
    }

    @Test
    fun voice_checkOffStep_announcesProgressAndCompletion() {
        val engine = builtInEngine()
        val first = engine.handleVoiceCommand("check off step")
        assertTrue(first.handled)
        assertEquals(RecipeVoiceIntent.CHECK_OFF_STEP, first.intent)
        assertEquals(setOf(1), first.state.checkedStepIndices)
        assertEquals(2, first.state.currentStepNumber)
        assertTrue(first.spokenFeedback.startsWith("Checked off step 1. Next: step 2 of 5."))

        val already = engine.handleVoiceCommand("mark step done")
        // Current step is 2, so this checks off step 2 rather than repeating step 1.
        assertEquals(setOf(1, 2), already.state.checkedStepIndices)

        repeat(3) { engine.handleVoiceCommand("check off this step") }
        val done = engine.state.value
        assertTrue(done.completed)
        val lastOutcome = engine.handleVoiceCommand("check step")
        assertTrue(lastOutcome.handled)
        assertEquals(RecipeVoiceIntent.CHECK_OFF_STEP, lastOutcome.intent)
        assertEquals("Step 5 is already checked off.", lastOutcome.spokenFeedback)

        val fresh = builtInEngine()
        fresh.goToStep(5)
        repeat(4) { fresh.goToStep(4 - it).let { fresh.checkOffCurrentStep() } }
        fresh.goToStep(5)
        val completion = fresh.handleVoiceCommand("check off step")
        assertTrue(completion.state.completed)
        assertEquals("Checked off step 5. All done! Enjoy your Weeknight Tomato Basil Pasta.", completion.spokenFeedback)
    }

    @Test
    fun voice_lookupIngredient_answersScaledQuantity() {
        val engine = builtInEngine(recipeId = RecipeLibrary.PANCAKES_RECIPE_ID, system = IngredientUnitSystem.US_CUSTOMARY)
        val outcome = engine.handleVoiceCommand("How much flour?")
        assertTrue(outcome.handled)
        assertEquals(RecipeVoiceIntent.LOOKUP_INGREDIENT, outcome.intent)
        assertEquals("You need 1 1/2 cups of All-purpose flour.", outcome.spokenFeedback)

        engine.handleVoiceCommand("scale to 6 servings")
        val scaled = engine.handleVoiceCommand("how much flour do I need?")
        assertEquals("You need 4 1/2 cups of All-purpose flour.", scaled.spokenFeedback)

        val butter = engine.handleVoiceCommand("how much butter?")
        assertEquals("You need 6 tbsp of Unsalted butter.", butter.spokenFeedback)

        val tomatoes = builtInEngine().handleVoiceCommand("How many cherry tomatoes?")
        assertEquals("You need 300 g of Cherry tomatoes.", tomatoes.spokenFeedback)
    }

    @Test
    fun voice_lookupIngredient_unknownAndMissingQuery() {
        val engine = builtInEngine()
        val unknown = engine.handleVoiceCommand("How much saffron?")
        assertTrue(unknown.handled)
        assertEquals(RecipeVoiceIntent.LOOKUP_INGREDIENT, unknown.intent)
        assertEquals("I couldn't find saffron in Weeknight Tomato Basil Pasta.", unknown.spokenFeedback)

        val missing = engine.handleVoiceCommand("how much")
        assertFalse(missing.handled)
        assertEquals(RecipeVoiceIntent.UNKNOWN, missing.intent)
        assertEquals("Which ingredient should I look up?", missing.spokenFeedback)
    }

    @Test
    fun voice_startTimerForThisStep_startsNamedStepTimer() {
        val engine = builtInEngine()
        val outcome = engine.handleVoiceCommand("start timer for this step")
        assertTrue(outcome.handled)
        assertEquals(RecipeVoiceIntent.START_STEP_TIMER, outcome.intent)
        assertEquals("Started Pasta timer for 9 minutes.", outcome.spokenFeedback)
        val timer = outcome.state.timers.single()
        assertEquals("Pasta", timer.label)
        assertEquals("9:00", timer.formattedRemaining)
        assertEquals(1, timer.stepIndex)

        engine.goToStep(4)
        val noTimer = engine.handleVoiceCommand("set a timer for this step")
        assertEquals(RecipeVoiceIntent.START_STEP_TIMER, noTimer.intent)
        assertEquals("Step 4 has no suggested timer.", noTimer.spokenFeedback)
    }

    @Test
    fun voice_startNamedAndCompoundTimers() {
        val engine = builtInEngine()
        val pasta = engine.handleVoiceCommand("start pasta timer for 9 minutes")
        assertEquals(RecipeVoiceIntent.START_TIMER, pasta.intent)
        assertEquals("Started Pasta timer for 9 minutes.", pasta.spokenFeedback)
        assertEquals("9:00", pasta.state.timers.single().formattedRemaining)

        val sauce = engine.handleVoiceCommand("set a timer for 4 minutes 30 seconds called sauce")
        assertEquals("Started Sauce timer for 4 minutes 30 seconds.", sauce.spokenFeedback)
        assertEquals("Sauce", sauce.state.timers.last().label)
        assertEquals("4:30", sauce.state.timers.last().formattedRemaining)

        val roast = engine.handleVoiceCommand("start oven roast timer for 35 minutes")
        assertEquals("Started Oven Roast timer for 35 minutes.", roast.spokenFeedback)
        assertEquals("35:00", roast.state.timers.last().formattedRemaining)
        assertEquals(listOf("Pasta", "Sauce", "Oven Roast"), roast.state.timers.map { it.label })

        val generic = engine.handleVoiceCommand("set a timer for 5 minutes")
        assertEquals("Started a timer for 5 minutes.", generic.spokenFeedback)
        assertEquals("Timer", generic.state.timers.last().label)

        val clock = engine.handleVoiceCommand("start a timer for 4:30")
        assertEquals("Started a timer for 4 minutes 30 seconds.", clock.spokenFeedback)
        assertEquals("4:30", clock.state.timers.last().formattedRemaining)

        val missingDuration = engine.handleVoiceCommand("start timer")
        assertTrue(missingDuration.handled)
        assertEquals("How long should I set the timer for?", missingDuration.spokenFeedback)
    }

    @Test
    fun voice_timerControls_pauseResumeAddAndDismiss() {
        val engine = builtInEngine()
        engine.startTimer("Pasta", 540)
        engine.startTimer("Sauce", 270)
        engine.tick(90_000)

        val pause = engine.handleVoiceCommand("pause pasta timer")
        assertEquals(RecipeVoiceIntent.PAUSE_TIMER, pause.intent)
        assertEquals("Paused Pasta timer at 7:30.", pause.spokenFeedback)
        assertEquals(KitchenTimerStatus.PAUSED, pause.state.timers.first { it.label == "Pasta" }.status)

        val resume = engine.handleVoiceCommand("resume pasta")
        assertEquals(RecipeVoiceIntent.RESUME_TIMER, resume.intent)
        assertEquals("Resumed Pasta timer. 7:30 remaining.", resume.spokenFeedback)
        assertTrue(resume.state.timers.first { it.label == "Pasta" }.isRunning)

        val add = engine.handleVoiceCommand("add 2 minutes to pasta")
        assertEquals(RecipeVoiceIntent.ADD_TIMER_TIME, add.intent)
        assertEquals("Added 2 minutes to Pasta. 9:30 remaining.", add.spokenFeedback)

        val addSauce = engine.handleVoiceCommand("add 30 seconds to the sauce timer")
        assertEquals("Added 30 seconds to Sauce. 3:30 remaining.", addSauce.spokenFeedback)

        val list = engine.handleVoiceCommand("list timers")
        assertEquals(RecipeVoiceIntent.LIST_TIMERS, list.intent)
        assertEquals("Timers: Pasta 9:30, Sauce 3:30.", list.spokenFeedback)

        val dismiss = engine.handleVoiceCommand("dismiss pasta timer")
        assertEquals(RecipeVoiceIntent.DISMISS_TIMER, dismiss.intent)
        assertEquals("Dismissed Pasta timer.", dismiss.spokenFeedback)
        assertEquals(1, dismiss.state.timers.size)

        val dismissAll = engine.handleVoiceCommand("dismiss all timers")
        assertEquals("Dismissed 1 timer.", dismissAll.spokenFeedback)
        assertTrue(dismissAll.state.timers.isEmpty())
        assertEquals("There are no timers to dismiss.", engine.handleVoiceCommand("dismiss all timers").spokenFeedback)
    }

    @Test
    fun voice_timerControlEdgeMessages() {
        val engine = builtInEngine()
        val none = engine.handleVoiceCommand("pause pasta timer")
        assertEquals("There are no timers running.", none.spokenFeedback)

        engine.startTimer("Pasta", 60)
        engine.startTimer("Sauce", 60)
        assertEquals("Paused Pasta timer at 1:00.", engine.handleVoiceCommand("pause pasta timer").spokenFeedback)
        assertEquals("Pasta timer is already paused.", engine.handleVoiceCommand("pause pasta timer").spokenFeedback)
        assertEquals("Paused Sauce timer at 1:00.", engine.handleVoiceCommand("pause sauce timer").spokenFeedback)
        assertEquals("Resumed Sauce timer. 1:00 remaining.", engine.handleVoiceCommand("resume sauce").spokenFeedback)
        assertEquals("Sauce timer is already running.", engine.handleVoiceCommand("resume sauce timer").spokenFeedback)
        assertEquals("I couldn't find a timer called blender.", engine.handleVoiceCommand("pause blender timer").spokenFeedback)
        assertEquals("Which timer? Pasta, Sauce.", engine.handleVoiceCommand("pause timer").spokenFeedback)

        val completed = engine.tick(60_000)
        assertEquals(1, completed.size)
        assertEquals("Sauce timer is done.", engine.state.value.lastAnnouncement)
        assertEquals("Sauce timer is already done.", engine.handleVoiceCommand("pause sauce timer").spokenFeedback)
        assertEquals("Sauce timer is already done.", engine.handleVoiceCommand("add 1 minute to sauce").spokenFeedback)
        assertEquals("Resumed Pasta timer. 1:00 remaining.", engine.handleVoiceCommand("resume pasta").spokenFeedback)
        assertEquals("Paused Pasta timer at 1:00.", engine.handleVoiceCommand("pause timer").spokenFeedback)
        engine.handleVoiceCommand("resume pasta")
        val pastaDone = engine.tick(60_000)
        assertEquals(1, pastaDone.size)
        assertEquals("Pasta timer is done.", engine.state.value.lastAnnouncement)
    }

    @Test
    fun voice_timerBusyLimitAndHourCap() {
        val engine = builtInEngine()
        repeat(8) { index -> engine.startTimer("Timer ${index + 1}", 60) }
        assertEquals(8, engine.state.value.timers.size)
        val busy = engine.handleVoiceCommand("start timer for 5 minutes")
        assertEquals(RecipeVoiceIntent.START_TIMER, busy.intent)
        assertEquals("All 8 timer slots are busy. Dismiss a timer first.", busy.spokenFeedback)
        assertNull(engine.startTimer("Ninth", 30))

        val stepBusy = engine.handleVoiceCommand("start timer for this step")
        assertEquals("All 8 timer slots are busy. Dismiss a timer first.", stepBusy.spokenFeedback)

        val empty = builtInEngine()
        val tooLong = empty.handleVoiceCommand("start a timer for 7 hours")
        assertEquals("Timers can run for at most 6 hours.", tooLong.spokenFeedback)
        assertTrue(empty.state.value.timers.isEmpty())
    }

    @Test
    fun voice_convertUnitsAndScaleServings() {
        val engine = builtInEngine()
        val us = engine.handleVoiceCommand("convert to US customary")
        assertTrue(us.handled)
        assertEquals(RecipeVoiceIntent.CONVERT_UNITS, us.intent)
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, us.state.unitSystem)
        assertEquals("7 oz", us.state.scaledIngredients.first { it.name == "Spaghetti" }.quantityText)
        assertEquals("2 tbsp", us.state.scaledIngredients.first { it.name == "Olive oil" }.quantityText)

        val scale = engine.handleVoiceCommand("scale to 6 servings")
        assertEquals(RecipeVoiceIntent.SCALE_SERVINGS, scale.intent)
        assertEquals(6, scale.state.servings)
        assertEquals("Scaled to 6 servings. You now need 21 1/8 oz of Spaghetti.", scale.spokenFeedback)

        val cafe = engine.handleVoiceCommand("use cups")
        assertEquals(IngredientUnitSystem.US_CUSTOMARY, cafe.state.unitSystem)
        val metric = engine.handleVoiceCommand("switch to metric")
        assertEquals(IngredientUnitSystem.METRIC, metric.state.unitSystem)
        assertEquals("600 g", metric.state.scaledIngredients.first().quantityText)

        val half = engine.handleVoiceCommand("serves 3")
        assertEquals(3, half.state.servings)
        assertEquals("300 g", half.state.scaledIngredients.first().quantityText)

        val single = engine.handleVoiceCommand("scale to 1 serving")
        assertEquals(1, single.state.servings)
        assertEquals("Scaled to 1 serving. You now need 100 g of Spaghetti.", single.spokenFeedback)

        val wordNumber = engine.handleVoiceCommand("6 servings")
        assertEquals(6, wordNumber.state.servings)
    }

    @Test
    fun voice_startRecipeByNameAndRestart() {
        val engine = builtInEngine()
        engine.startTimer("Pasta", 540)
        val switched = engine.handleVoiceCommand("start recipe buttermilk pancakes")
        assertTrue(switched.handled)
        assertEquals(RecipeVoiceIntent.START_RECIPE, switched.intent)
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, switched.state.recipe.id)
        assertTrue(switched.spokenFeedback.startsWith("Loaded Buttermilk Pancakes. Step 1 of 5."))
        assertTrue(switched.state.timers.isEmpty())
        assertEquals(2, switched.state.servings)

        val unknown = engine.handleVoiceCommand("start recipe chocolate souffle")
        assertEquals(RecipeVoiceIntent.START_RECIPE, unknown.intent)
        assertEquals("I couldn't find a recipe called chocolate souffle.", unknown.spokenFeedback)
        assertEquals(RecipeLibrary.PANCAKES_RECIPE_ID, unknown.state.recipe.id)

        val reverse = engine.handleVoiceCommand("switch to tomato pasta recipe")
        assertEquals(RecipeLibrary.STARTER_RECIPE_ID, reverse.state.recipe.id)
        assertTrue(reverse.spokenFeedback.startsWith("Loaded Weeknight Tomato Basil Pasta."))

        engine.goToStep(3)
        val restart = engine.handleVoiceCommand("start recipe")
        assertTrue(restart.handled)
        assertEquals(RecipeVoiceIntent.START_RECIPE, restart.intent)
        assertEquals(1, restart.state.currentStepNumber)
        assertTrue(restart.spokenFeedback.startsWith("Starting Weeknight Tomato Basil Pasta from step 1."))
    }

    @Test
    fun voice_temperatureQuery_respectsUnitSystem() {
        val engine = builtInEngine()
        val metric = engine.handleVoiceCommand("what's the temperature?")
        assertTrue(metric.handled)
        assertEquals(RecipeVoiceIntent.QUERY_TEMPERATURE, metric.intent)
        assertEquals("Step 1 targets 100°C.", metric.spokenFeedback)

        engine.handleVoiceCommand("convert to fahrenheit")
        val us = engine.handleVoiceCommand("what temperature")
        assertEquals("Step 1 targets 212°F.", us.spokenFeedback)

        engine.goToStep(4)
        val none = engine.handleVoiceCommand("how hot is it")
        assertEquals(RecipeVoiceIntent.QUERY_TEMPERATURE, none.intent)
        assertEquals("This step doesn't specify a temperature.", none.spokenFeedback)
    }

    @Test
    fun voice_unknownAndBlankPhrasesAreSafeNoOps() {
        val engine = builtInEngine()
        val before = engine.state.value
        val unknown = engine.handleVoiceCommand("open the pod bay doors")
        assertFalse(unknown.handled)
        assertEquals(RecipeVoiceIntent.UNKNOWN, unknown.intent)
        assertTrue(unknown.spokenFeedback.startsWith("I didn't catch that."))
        assertEquals(before, unknown.state)
        assertEquals(before, engine.state.value)

        val blank = engine.handleVoiceCommand("   ")
        assertFalse(blank.handled)
        assertEquals(RecipeVoiceIntent.UNKNOWN, blank.intent)
        assertEquals("I didn't hear a recipe command.", blank.spokenFeedback)
        assertEquals(before, engine.state.value)
    }

    @Test
    fun voice_timerPauseGenericWhenSingleTimerExists() {
        val engine = builtInEngine()
        engine.startTimer("Pasta", 540)
        val paused = engine.handleVoiceCommand("pause timer")
        assertEquals(RecipeVoiceIntent.PAUSE_TIMER, paused.intent)
        assertEquals("Paused Pasta timer at 9:00.", paused.spokenFeedback)
        assertEquals(KitchenTimerStatus.PAUSED, paused.state.timers.single().status)
    }

    @Test
    fun voice_addTimeWithoutTargetUsesSoleTimer() {
        val engine = builtInEngine()
        engine.startTimer("Pasta", 540)
        engine.tick(60_000)
        val added = engine.handleVoiceCommand("add 1 minute")
        assertEquals(RecipeVoiceIntent.ADD_TIMER_TIME, added.intent)
        assertEquals("Added 1 minute to Pasta. 9:00 remaining.", added.spokenFeedback)
        assertEquals("9:00", added.state.timers.single().formattedRemaining)
    }

    @Test
    fun voice_timerStatusQueryListsRemainingTime() {
        val engine = builtInEngine()
        assertEquals("There are no timers running.", engine.handleVoiceCommand("what timers are running").spokenFeedback)
        engine.startTimer("Pasta", 540)
        engine.startTimer("Sauce", 270)
        engine.pauseTimer("Sauce")
        val status = engine.handleVoiceCommand("timer status")
        assertEquals(RecipeVoiceIntent.LIST_TIMERS, status.intent)
        assertEquals("Timers: Pasta 9:00, Sauce 4:30 paused.", status.spokenFeedback)
        engine.tick(30_000)
        val left = engine.handleVoiceCommand("how much time is left on pasta timer")
        assertEquals(RecipeVoiceIntent.LIST_TIMERS, left.intent)
        assertTrue(left.spokenFeedback.contains("Pasta 8:30"))
    }
}
