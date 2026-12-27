package com.bloodaura.workspace.lifestyle

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

// ────────────────────────────────────────────────────────────────────────────
// Shared limits + constants
// ────────────────────────────────────────────────────────────────────────────

const val RECIPE_MAX_TIMERS = 8
const val RECIPE_MAX_SERVINGS = 24
const val RECIPE_MAX_TIMER_SECONDS = 6 * 3600
const val RECIPE_MAX_TIMER_MS = RECIPE_MAX_TIMER_SECONDS * 1000L
const val RECIPE_MAX_ANNOUNCEMENT_HISTORY = 12
const val RECIPE_MAX_MINUTES = 24 * 60

private const val OUNCE_GRAMS = 28.349523125
private const val POUND_GRAMS = 453.59237
private const val CUP_ML = 240.0
private const val TABLESPOON_ML = 15.0
private const val TEASPOON_ML = 5.0
private const val FLUID_OUNCE_ML = 30.0
private const val PINT_ML = 480.0
private const val QUART_ML = 960.0

// ────────────────────────────────────────────────────────────────────────────
// Recipe models
// ────────────────────────────────────────────────────────────────────────────

/** One ingredient line in a recipe; quantities are authored in [unit]. */
@Serializable
data class RecipeIngredient(
    val name: String,
    val quantity: Double,
    val unit: String,
    val notes: String = "",
)

/**
 * One cook-along step. [index] is the 1-based step number shown to the cook,
 * [suggestedTimerSeconds] is the optional hands-free timer length, and
 * [temperatureC] is always stored in Celsius and converted for display.
 */
@Serializable
data class RecipeStep(
    val index: Int,
    val instruction: String,
    val suggestedTimerSeconds: Int? = null,
    val temperatureC: Int? = null,
    val checkable: Boolean = true,
    val timerLabel: String? = null,
)

/** A complete hands-free recipe pinned above the kitchen counter. */
@Serializable
data class SpatialRecipe(
    val id: String,
    val title: String,
    val servings: Int,
    val prepMinutes: Int,
    val cookMinutes: Int,
    val ingredients: List<RecipeIngredient>,
    val steps: List<RecipeStep>,
    val tags: List<String> = emptyList(),
)

/** Trims, validates and reindexes a recipe into a safe cook-along document. */
fun SpatialRecipe.normalized(): SpatialRecipe {
    val cleanTitle = title.trim().ifEmpty { "Untitled Recipe" }
    val cleanId = id.trim().ifEmpty {
        val slug = cleanTitle.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        if (slug.isEmpty()) "custom-recipe" else "custom-$slug"
    }
    val cleanIngredients = ingredients.mapNotNull { ingredient ->
        val name = ingredient.name.trim()
        val quantity = ingredient.quantity
        if (name.isEmpty() || quantity.isNaN() || quantity.isInfinite() || quantity <= 0.0) {
            null
        } else {
            ingredient.copy(
                name = name,
                quantity = quantity,
                unit = ingredient.unit.trim(),
                notes = ingredient.notes.trim(),
            )
        }
    }
    val cleanSteps = steps
        .mapNotNull { step ->
            val instruction = step.instruction.trim()
            if (instruction.isEmpty()) null else step.copy(instruction = instruction)
        }
        .mapIndexed { position, step ->
            step.copy(
                index = position + 1,
                suggestedTimerSeconds = step.suggestedTimerSeconds?.let { seconds ->
                    if (seconds > 0) seconds.coerceAtMost(RECIPE_MAX_TIMER_SECONDS) else null
                },
                temperatureC = step.temperatureC?.coerceIn(-50, 500),
                timerLabel = step.timerLabel?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    val cleanTags = tags
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase(Locale.US) }

    return copy(
        id = cleanId,
        title = cleanTitle,
        servings = servings.coerceIn(1, RECIPE_MAX_SERVINGS),
        prepMinutes = prepMinutes.coerceIn(0, RECIPE_MAX_MINUTES),
        cookMinutes = cookMinutes.coerceIn(0, RECIPE_MAX_MINUTES),
        ingredients = cleanIngredients,
        steps = cleanSteps,
        tags = cleanTags,
    )
}

/** Measurement system toggled by voice or UI. */
@Serializable
enum class IngredientUnitSystem(val label: String, val temperatureSymbol: String) {
    METRIC("Metric", "°C"),
    US_CUSTOMARY("US Customary", "°F"),
    ;

    fun toggled(): IngredientUnitSystem = if (this == METRIC) US_CUSTOMARY else METRIC

    companion object {
        fun fromWire(raw: String?): IngredientUnitSystem? {
            val key = raw?.trim()?.lowercase(Locale.US)?.replace('_', ' ') ?: return null
            return when (key) {
                "metric", "grams", "gram", "g", "celsius", "c" -> METRIC
                "us", "us customary", "uscustomary", "imperial", "customary", "fahrenheit", "oz", "cups" -> US_CUSTOMARY
                else -> null
            }
        }
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Kitchen unit conversion + fraction formatting
// ────────────────────────────────────────────────────────────────────────────

private enum class UnitFamily { MASS, VOLUME, TEMPERATURE, OTHER }

private data class UnitDefinition(
    val family: UnitFamily,
    val metric: Boolean,
    val factorToBase: Double,
    val canonicalUnit: String,
)

private val METRIC_UNITS = setOf("g", "kg", "ml", "l")
private val INVARIANT_UNITS = setOf("g", "kg", "ml", "l", "oz", "lb", "tbsp", "tsp", "fl oz")

private val PLURAL_TO_SINGULAR = mapOf(
    "cups" to "cup",
    "pints" to "pint",
    "quarts" to "quart",
    "cloves" to "clove",
    "slices" to "slice",
    "pieces" to "piece",
    "pinches" to "pinch",
    "bunches" to "bunch",
    "sprigs" to "sprig",
    "stalks" to "stalk",
    "leaves" to "leaf",
    "eggs" to "egg",
    "cans" to "can",
    "jars" to "jar",
    "bottles" to "bottle",
    "sticks" to "stick",
    "scoops" to "scoop",
    "dashes" to "dash",
    "handfuls" to "handful",
    "fillets" to "fillet",
    "heads" to "head",
    "packets" to "packet",
    "packages" to "package",
)

private val SINGULAR_TO_PLURAL = mapOf(
    "cup" to "cups",
    "pint" to "pints",
    "quart" to "quarts",
    "clove" to "cloves",
    "slice" to "slices",
    "piece" to "pieces",
    "pinch" to "pinches",
    "bunch" to "bunches",
    "sprig" to "sprigs",
    "stalk" to "stalks",
    "leaf" to "leaves",
    "egg" to "eggs",
    "can" to "cans",
    "jar" to "jars",
    "bottle" to "bottles",
    "stick" to "sticks",
    "scoop" to "scoops",
    "dash" to "dashes",
    "handful" to "handfuls",
    "fillet" to "fillets",
    "head" to "heads",
    "packet" to "packets",
    "package" to "packages",
)

private fun lookupUnitDefinition(rawUnit: String): UnitDefinition? {
    val key = rawUnit.trim().lowercase(Locale.US).replace(".", "").replace("°", "").trim()
    if (key.isEmpty()) return null
    return when (key) {
        "g", "gram", "grams", "gr" -> UnitDefinition(UnitFamily.MASS, true, 1.0, "g")
        "kg", "kilogram", "kilograms" -> UnitDefinition(UnitFamily.MASS, true, 1000.0, "kg")
        "oz", "ounce", "ounces" -> UnitDefinition(UnitFamily.MASS, false, OUNCE_GRAMS, "oz")
        "lb", "lbs", "pound", "pounds" -> UnitDefinition(UnitFamily.MASS, false, POUND_GRAMS, "lb")
        "ml", "milliliter", "milliliters", "millilitre", "millilitres" -> UnitDefinition(UnitFamily.VOLUME, true, 1.0, "ml")
        "l", "liter", "liters", "litre", "litres" -> UnitDefinition(UnitFamily.VOLUME, true, 1000.0, "l")
        "tsp", "teaspoon", "teaspoons", "t" -> UnitDefinition(UnitFamily.VOLUME, false, TEASPOON_ML, "tsp")
        "tbsp", "tablespoon", "tablespoons", "tbs" -> UnitDefinition(UnitFamily.VOLUME, false, TABLESPOON_ML, "tbsp")
        "cup", "cups", "c" -> UnitDefinition(UnitFamily.VOLUME, false, CUP_ML, "cup")
        "fl oz", "floz", "fluid ounce", "fluid ounces" -> UnitDefinition(UnitFamily.VOLUME, false, FLUID_OUNCE_ML, "fl oz")
        "pint", "pints", "pt" -> UnitDefinition(UnitFamily.VOLUME, false, PINT_ML, "pint")
        "quart", "quarts", "qt" -> UnitDefinition(UnitFamily.VOLUME, false, QUART_ML, "quart")
        "celsius", "centigrade" -> UnitDefinition(UnitFamily.TEMPERATURE, true, 1.0, "°C")
        "f", "fahrenheit" -> UnitDefinition(UnitFamily.TEMPERATURE, false, 1.0, "°F")
        else -> null
    }
}

private fun canonicalUnit(rawUnit: String): String {
    val trimmed = rawUnit.trim().lowercase(Locale.US)
    if (trimmed.isEmpty()) return ""
    lookupUnitDefinition(trimmed)?.let { return it.canonicalUnit }
    return PLURAL_TO_SINGULAR[trimmed] ?: trimmed
}

/** A quantity resolved into a display unit; [unit] is canonical singular. */
data class ConvertedMeasurement(
    val quantity: Double,
    val unit: String,
    val converted: Boolean,
)

/**
 * Converts between metric (`g`, `ml`, `°C`) and US Customary (`oz`, `cups`,
 * `tbsp`, `tsp`, `°F`) using kitchen-friendly exact factors. Unknown/count
 * units such as `clove` or `piece` pass through untouched.
 */
object KitchenUnitConverter {

    fun convert(
        quantity: Double,
        unit: String,
        targetSystem: IngredientUnitSystem,
    ): ConvertedMeasurement {
        val safe = if (quantity.isNaN() || quantity.isInfinite()) 0.0 else quantity
        val definition = lookupUnitDefinition(unit)
        if (definition == null) {
            return ConvertedMeasurement(safe, canonicalUnit(unit), false)
        }
        val currentSystem = if (definition.metric) IngredientUnitSystem.METRIC else IngredientUnitSystem.US_CUSTOMARY
        if (currentSystem == targetSystem) {
            return ConvertedMeasurement(safe, definition.canonicalUnit, false)
        }
        return when (definition.family) {
            UnitFamily.MASS -> {
                val grams = safe * definition.factorToBase
                if (targetSystem == IngredientUnitSystem.METRIC) {
                    ConvertedMeasurement(grams, "g", true)
                } else {
                    ConvertedMeasurement(grams / OUNCE_GRAMS, "oz", true)
                }
            }

            UnitFamily.VOLUME -> {
                val milliliters = safe * definition.factorToBase
                if (targetSystem == IngredientUnitSystem.METRIC) {
                    ConvertedMeasurement(milliliters, "ml", true)
                } else {
                    when {
                        milliliters >= CUP_ML * 0.25 ->
                            ConvertedMeasurement(milliliters / CUP_ML, "cup", true)

                        milliliters >= TABLESPOON_ML ->
                            ConvertedMeasurement(milliliters / TABLESPOON_ML, "tbsp", true)

                        else ->
                            ConvertedMeasurement(milliliters / TEASPOON_ML, "tsp", true)
                    }
                }
            }

            UnitFamily.TEMPERATURE, UnitFamily.OTHER ->
                ConvertedMeasurement(safe, definition.canonicalUnit, false)
        }
    }
}

/**
 * Formats kitchen quantities as clean fractions (`1/4`, `1/3`, `1/2`, `2/3`,
 * `3/4`, `1 1/2`, ...) and metric weights/volumes as tidy whole numbers.
 */
object KitchenQuantityFormatter {

    private val FRACTION_CANDIDATES: List<Pair<Double, String>> = listOf(
        0.0 to "",
        1.0 / 8.0 to "1/8",
        1.0 / 4.0 to "1/4",
        1.0 / 3.0 to "1/3",
        3.0 / 8.0 to "3/8",
        1.0 / 2.0 to "1/2",
        5.0 / 8.0 to "5/8",
        2.0 / 3.0 to "2/3",
        3.0 / 4.0 to "3/4",
        7.0 / 8.0 to "7/8",
        1.0 to "",
    )

    /** Snaps a quantity to the nearest kitchen fraction, e.g. `1.5 -> 1 1/2`. */
    fun formatFraction(value: Double): String {
        if (value.isNaN() || value.isInfinite() || value <= 0.0) return "0"
        val whole = floor(value).toInt()
        val fractionPart = value - whole
        var bestDiff = Double.MAX_VALUE
        var bestWhole = whole
        var bestLabel = ""
        for ((candidate, label) in FRACTION_CANDIDATES) {
            val diff = abs(fractionPart - candidate)
            if (diff < bestDiff - 1e-12) {
                bestDiff = diff
                bestLabel = label
                bestWhole = if (candidate >= 1.0) whole + 1 else whole
            }
        }
        if (bestLabel.isEmpty()) {
            if (bestWhole == 0) return formatDecimal(value, 2)
            return bestWhole.toString()
        }
        return if (bestWhole == 0) bestLabel else "$bestWhole $bestLabel"
    }

    /** Rounds a metric weight/volume to a clean kitchen number. */
    fun formatMetricValue(value: Double): String {
        if (value.isNaN() || value.isInfinite() || value <= 0.0) return "0"
        val decimals = if (value >= 10.0) 0 else 1
        return formatDecimal(value, decimals)
    }

    /** Formats [quantity] using the convention of [unit] (`g`/`kg`/`ml`/`l` vs fractions). */
    fun formatQuantity(quantity: Double, unit: String): String {
        val safe = if (quantity.isNaN() || quantity.isInfinite() || quantity < 0.0) 0.0 else quantity
        val canonical = canonicalUnit(unit)
        return if (canonical in METRIC_UNITS) formatMetricValue(safe) else formatFraction(safe)
    }

    /**
     * Returns the display plural for [canonicalUnit] based on the formatted
     * amount. Kitchen grammar treats `1/2`, `3/4` and `1` as singular
     * (`1/2 cup`) and mixed/whole values above one as plural (`1 1/2 cups`).
     */
    fun pluralizeUnit(canonicalUnit: String, formattedQuantity: String): String {
        val unit = canonicalUnit(canonicalUnit)
        if (unit.isEmpty() || unit in INVARIANT_UNITS) return unit
        if (isSingularFormattedQuantity(formattedQuantity)) return unit
        return SINGULAR_TO_PLURAL[unit] ?: genericPlural(unit)
    }

    private fun isSingularFormattedQuantity(formattedQuantity: String): Boolean {
        val text = formattedQuantity.trim()
        if (text.isEmpty()) return true
        if (text.contains(' ')) return false
        val slash = text.indexOf('/')
        if (slash > 0) {
            val numerator = text.substring(0, slash).toDoubleOrNull() ?: return false
            val denominator = text.substring(slash + 1).toDoubleOrNull() ?: return false
            return denominator > 0.0 && numerator <= denominator + 1e-9
        }
        val numeric = text.toDoubleOrNull() ?: return true
        return numeric <= 1.0 + 1e-9
    }

    fun convertTemperature(celsius: Double, system: IngredientUnitSystem): Double =
        if (system == IngredientUnitSystem.US_CUSTOMARY) celsius * 9.0 / 5.0 + 32.0 else celsius

    fun formatTemperature(celsius: Double, system: IngredientUnitSystem): String {
        val converted = convertTemperature(celsius, system)
        val rounded = round(converted).toInt()
        return "$rounded${system.temperatureSymbol}"
    }

    /** `540 -> "9 minutes"`, `270 -> "4 minutes 30 seconds"`. */
    fun formatDurationSpoken(seconds: Int): String {
        val total = seconds.coerceAtLeast(0)
        if (total == 0) return "0 seconds"
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        val parts = mutableListOf<String>()
        if (hours > 0) parts += if (hours == 1) "1 hour" else "$hours hours"
        if (minutes > 0) parts += if (minutes == 1) "1 minute" else "$minutes minutes"
        if (secs > 0) parts += if (secs == 1) "1 second" else "$secs seconds"
        return parts.joinToString(" ")
    }

    /** `540_000 -> "9:00"`, `270_000 -> "4:30"`, rounds partial seconds up. */
    fun formatClock(remainingMs: Long): String {
        val safe = remainingMs.coerceAtLeast(0L)
        val totalSeconds = (safe + 999L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    /** NeuTTS-ready description of a step including temperature and timer hint. */
    fun describeStep(step: RecipeStep, system: IngredientUnitSystem): String {
        val parts = mutableListOf<String>()
        val instruction = step.instruction.trim().ifEmpty { "No instruction." }
        parts += if (instruction.endsWith(".") || instruction.endsWith("!") || instruction.endsWith("?")) {
            instruction
        } else {
            "$instruction."
        }
        step.temperatureC?.let { celsius ->
            parts += "Target temperature ${formatTemperature(celsius.toDouble(), system)}."
        }
        step.suggestedTimerSeconds?.takeIf { it > 0 }?.let { seconds ->
            parts += "Suggested timer: ${formatDurationSpoken(seconds)}."
        }
        return parts.joinToString(" ")
    }

    private fun formatDecimal(value: Double, decimals: Int): String {
        val rounded = BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (rounded.compareTo(BigDecimal.ZERO) == 0) "0" else rounded.toPlainString()
    }

    private fun genericPlural(singular: String): String {
        return when {
            singular.endsWith("ch") || singular.endsWith("sh") || singular.endsWith("x") ||
                singular.endsWith("s") || singular.endsWith("z") -> singular + "es"

            singular.length > 1 && singular.endsWith("y") &&
                singular[singular.length - 2] !in "aeiou" -> singular.dropLast(1) + "ies"

            else -> singular + "s"
        }
    }
}

/** One scaled, converted, render-ready ingredient line. */
data class ScaledIngredient(
    val name: String,
    val baseQuantity: Double,
    val baseUnit: String,
    val quantity: Double,
    val unit: String,
    val formattedQuantity: String,
    val quantityText: String,
    val displayText: String,
    val notes: String = "",
    val converted: Boolean = false,
)

/** Scales an ingredient to [targetServings] and converts it to [system]. */
object RecipeDisplayFormatter {
    fun scaleIngredient(
        ingredient: RecipeIngredient,
        baseServings: Int,
        targetServings: Int,
        system: IngredientUnitSystem,
    ): ScaledIngredient {
        val safeBase = baseServings.coerceAtLeast(1)
        val safeTarget = targetServings.coerceAtLeast(1)
        val factor = safeTarget.toDouble() / safeBase.toDouble()
        val scaled = (ingredient.quantity * factor).coerceAtLeast(0.0)
        val converted = KitchenUnitConverter.convert(scaled, ingredient.unit, system)
        val formatted = KitchenQuantityFormatter.formatQuantity(converted.quantity, converted.unit)
        val displayUnit = KitchenQuantityFormatter.pluralizeUnit(converted.unit, formatted)
        val quantityText = if (displayUnit.isEmpty()) formatted else "$formatted $displayUnit"
        val name = ingredient.name.trim()
        val notes = ingredient.notes.trim()
        val baseText = if (quantityText.isEmpty()) name else "$quantityText $name"
        val displayText = if (notes.isEmpty()) baseText else "$baseText ($notes)"
        return ScaledIngredient(
            name = name,
            baseQuantity = ingredient.quantity,
            baseUnit = ingredient.unit.trim(),
            quantity = converted.quantity,
            unit = displayUnit,
            formattedQuantity = formatted,
            quantityText = quantityText,
            displayText = displayText,
            notes = notes,
            converted = converted.converted,
        )
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Concurrent spatial timers
// ────────────────────────────────────────────────────────────────────────────

@Serializable
enum class KitchenTimerStatus { RUNNING, PAUSED, COMPLETED }

/** One floating kitchen timer pinned in the cook-along window. */
@Serializable
data class KitchenTimer(
    val id: String,
    val label: String,
    val totalDurationMs: Long,
    val remainingMs: Long,
    val status: KitchenTimerStatus = KitchenTimerStatus.RUNNING,
    val stepIndex: Int? = null,
    val addedMs: Long = 0L,
) {
    val isRunning: Boolean get() = status == KitchenTimerStatus.RUNNING
    val isPaused: Boolean get() = status == KitchenTimerStatus.PAUSED
    val isCompleted: Boolean get() = status == KitchenTimerStatus.COMPLETED
    val remainingSeconds: Int get() = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
    val formattedRemaining: String get() = KitchenQuantityFormatter.formatClock(remainingMs)
    val progress: Float
        get() = if (totalDurationMs <= 0L) {
            1f
        } else {
            ((totalDurationMs - remainingMs).toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
        }
}

/** A NeuTTS announcement emitted when a timer finishes. */
@Serializable
data class KitchenAnnouncement(
    val id: String,
    val timerId: String,
    val label: String,
    val spokenText: String,
)

/**
 * Deterministic multi-timer manager supporting up to [maxTimers] concurrent
 * named timers. Time only advances through [tick], which makes it fully
 * testable without wall-clock flakiness.
 */
class KitchenTimerManager(
    maxTimers: Int = RECIPE_MAX_TIMERS,
    private val onAnnouncement: (KitchenAnnouncement) -> Unit = {},
) {
    private val capacity = maxTimers.coerceIn(1, RECIPE_MAX_TIMERS)
    private val lock = Any()
    private val _timers = mutableListOf<KitchenTimer>()
    private var nextTimerId = 1L
    private var nextAnnouncementId = 1L

    val timers: List<KitchenTimer>
        get() = synchronized(lock) { _timers.toList() }

    val size: Int
        get() = synchronized(lock) { _timers.size }

    val activeCount: Int
        get() = synchronized(lock) { _timers.count { it.status != KitchenTimerStatus.COMPLETED } }

    fun start(label: String, durationSeconds: Int): KitchenTimer? {
        if (durationSeconds <= 0 || durationSeconds > RECIPE_MAX_TIMER_SECONDS) return null
        return startMs(label, durationSeconds.toLong() * 1000L)
    }

    fun startMs(label: String, durationMs: Long, stepIndex: Int? = null): KitchenTimer? {
        if (durationMs <= 0L || durationMs > RECIPE_MAX_TIMER_MS) return null
        return synchronized(lock) {
            if (_timers.size >= capacity) return@synchronized null
            val timer = KitchenTimer(
                id = "timer-${nextTimerId++}",
                label = normalizeLabel(label),
                totalDurationMs = durationMs,
                remainingMs = durationMs,
                status = KitchenTimerStatus.RUNNING,
                stepIndex = stepIndex,
            )
            _timers += timer
            timer
        }
    }

    /** Finds a timer by id, exact label, or partial label (case-insensitive). */
    fun find(idOrLabel: String): KitchenTimer? = synchronized(lock) {
        val index = indexOfLocked(idOrLabel) ?: return@synchronized null
        _timers[index]
    }

    fun pause(idOrLabel: String): KitchenTimer? = synchronized(lock) {
        val index = indexOfLocked(idOrLabel) ?: return@synchronized null
        val timer = _timers[index]
        if (timer.status != KitchenTimerStatus.RUNNING) return@synchronized null
        val updated = timer.copy(status = KitchenTimerStatus.PAUSED)
        _timers[index] = updated
        updated
    }

    fun resume(idOrLabel: String): KitchenTimer? = synchronized(lock) {
        val index = indexOfLocked(idOrLabel) ?: return@synchronized null
        val timer = _timers[index]
        if (timer.status != KitchenTimerStatus.PAUSED) return@synchronized null
        val updated = timer.copy(status = KitchenTimerStatus.RUNNING)
        _timers[index] = updated
        updated
    }

    /** Extends a running or paused timer; completed timers cannot be extended. */
    fun addTime(idOrLabel: String, seconds: Int): KitchenTimer? = synchronized(lock) {
        if (seconds <= 0 || seconds > RECIPE_MAX_TIMER_SECONDS) return@synchronized null
        val index = indexOfLocked(idOrLabel) ?: return@synchronized null
        val timer = _timers[index]
        if (timer.status == KitchenTimerStatus.COMPLETED) return@synchronized null
        val addMs = seconds.toLong() * 1000L
        if (timer.totalDurationMs > RECIPE_MAX_TIMER_MS - addMs) return@synchronized null
        val updated = timer.copy(
            totalDurationMs = timer.totalDurationMs + addMs,
            remainingMs = timer.remainingMs + addMs,
            addedMs = timer.addedMs + addMs,
        )
        _timers[index] = updated
        updated
    }

    fun dismiss(idOrLabel: String): KitchenTimer? = synchronized(lock) {
        val index = indexOfLocked(idOrLabel) ?: return@synchronized null
        _timers.removeAt(index)
    }

    fun clear(): List<KitchenTimer> = synchronized(lock) {
        val removed = _timers.toList()
        _timers.clear()
        removed
    }

    /**
     * Advances every running timer by [elapsedMs]. Returns timers that reached
     * zero during this tick and emits a NeuTTS completion announcement for
     * each of them exactly once.
     */
    fun tick(elapsedMs: Long): List<KitchenTimer> {
        if (elapsedMs <= 0L) return emptyList()
        val completed = mutableListOf<KitchenTimer>()
        val announcements = mutableListOf<KitchenAnnouncement>()
        synchronized(lock) {
            for (index in _timers.indices) {
                val timer = _timers[index]
                if (timer.status != KitchenTimerStatus.RUNNING) continue
                val nextRemaining = (timer.remainingMs - elapsedMs).coerceAtLeast(0L)
                if (nextRemaining == 0L) {
                    val done = timer.copy(remainingMs = 0L, status = KitchenTimerStatus.COMPLETED)
                    _timers[index] = done
                    completed += done
                    announcements += KitchenAnnouncement(
                        id = "announcement-${nextAnnouncementId++}",
                        timerId = done.id,
                        label = done.label,
                        spokenText = announcementTextFor(done.label),
                    )
                } else {
                    _timers[index] = timer.copy(remainingMs = nextRemaining)
                }
            }
        }
        announcements.forEach { onAnnouncement(it) }
        return completed
    }

    /** Resolves a timer index under [lock]; caller must hold [lock]. */
    private fun indexOfLocked(idOrLabel: String): Int? {
        val query = idOrLabel.trim().lowercase(Locale.US)
        if (query.isEmpty()) return null
        val byId = _timers.indexOfFirst { it.id.lowercase(Locale.US) == query }
        if (byId >= 0) return byId
        val byExactLabel = _timers.indexOfFirst { it.label.lowercase(Locale.US) == query }
        if (byExactLabel >= 0) return byExactLabel
        val activePartial = _timers.indexOfFirst { timer ->
            timer.status != KitchenTimerStatus.COMPLETED &&
                (timer.label.lowercase(Locale.US).contains(query) || query.contains(timer.label.lowercase(Locale.US)))
        }
        if (activePartial >= 0) return activePartial
        val anyPartial = _timers.indexOfFirst { timer ->
            timer.label.lowercase(Locale.US).contains(query) || query.contains(timer.label.lowercase(Locale.US))
        }
        return if (anyPartial >= 0) anyPartial else null
    }

    companion object {
        fun normalizeLabel(raw: String): String {
            val collapsed = raw.trim().replace(Regex("\\s+"), " ")
            val withoutSuffix = if (
                collapsed.lowercase(Locale.US).endsWith(" timer") &&
                collapsed.length > " timer".length
            ) {
                collapsed.dropLast(" timer".length).trim()
            } else {
                collapsed
            }
            val base = withoutSuffix.ifEmpty { "Timer" }.take(40).trim()
            if (base.isEmpty()) return "Timer"
            return base.split(' ')
                .filter { it.isNotEmpty() }
                .joinToString(" ") { word ->
                    if (word == word.lowercase(Locale.US)) {
                        word[0].uppercaseChar() + word.substring(1)
                    } else {
                        word
                    }
                }
        }

        fun announcementTextFor(label: String): String {
            val trimmed = label.trim()
            return if (trimmed.isEmpty() || trimmed.equals("Timer", ignoreCase = true)) {
                "Your timer is done."
            } else {
                "$trimmed timer is done."
            }
        }
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Curated starter recipes
// ────────────────────────────────────────────────────────────────────────────

/** Three curated hands-free starter recipes plus fuzzy recipe lookup. */
object RecipeLibrary {
    const val STARTER_RECIPE_ID = "weeknight-tomato-basil-pasta"
    const val PANCAKES_RECIPE_ID = "buttermilk-pancakes"
    const val SALMON_RECIPE_ID = "sheet-pan-lemon-herb-salmon"

    val builtInRecipes: List<SpatialRecipe> = listOf(
        SpatialRecipe(
            id = STARTER_RECIPE_ID,
            title = "Weeknight Tomato Basil Pasta",
            servings = 2,
            prepMinutes = 10,
            cookMinutes = 20,
            ingredients = listOf(
                RecipeIngredient("Spaghetti", 200.0, "g", "dried"),
                RecipeIngredient("Cherry tomatoes", 300.0, "g", "halved"),
                RecipeIngredient("Olive oil", 30.0, "ml", "extra virgin"),
                RecipeIngredient("Garlic", 2.0, "clove", "thinly sliced"),
                RecipeIngredient("Fresh basil", 15.0, "g", "torn"),
                RecipeIngredient("Parmesan", 40.0, "g", "finely grated"),
                RecipeIngredient("Fine salt", 5.0, "g", "plus more for pasta water"),
                RecipeIngredient("Black pepper", 2.0, "g", "freshly cracked"),
            ),
            steps = listOf(
                RecipeStep(
                    index = 1,
                    instruction = "Bring a large pot of salted water to a boil and cook the spaghetti until al dente.",
                    suggestedTimerSeconds = 540,
                    temperatureC = 100,
                    checkable = true,
                    timerLabel = "Pasta",
                ),
                RecipeStep(
                    index = 2,
                    instruction = "Warm the olive oil in a wide pan over medium heat and gently sizzle the garlic until fragrant.",
                    suggestedTimerSeconds = 60,
                    temperatureC = 160,
                    checkable = true,
                    timerLabel = "Garlic",
                ),
                RecipeStep(
                    index = 3,
                    instruction = "Add the cherry tomatoes and cook until they burst and release their juices.",
                    suggestedTimerSeconds = 300,
                    temperatureC = 180,
                    checkable = true,
                    timerLabel = "Sauce",
                ),
                RecipeStep(
                    index = 4,
                    instruction = "Drain the pasta, reserving a splash of pasta water, and toss with the tomatoes, basil, and reserved water.",
                    checkable = true,
                ),
                RecipeStep(
                    index = 5,
                    instruction = "Season with salt and pepper, fold in the Parmesan, and serve hot.",
                    checkable = true,
                ),
            ),
            tags = listOf("pasta", "vegetarian", "weeknight"),
        ),
        SpatialRecipe(
            id = PANCAKES_RECIPE_ID,
            title = "Buttermilk Pancakes",
            servings = 2,
            prepMinutes = 10,
            cookMinutes = 15,
            ingredients = listOf(
                RecipeIngredient("All-purpose flour", 1.5, "cups"),
                RecipeIngredient("Buttermilk", 1.0, "cup"),
                RecipeIngredient("Large egg", 1.0, "piece", "room temperature"),
                RecipeIngredient("Unsalted butter", 2.0, "tbsp", "melted"),
                RecipeIngredient("Granulated sugar", 1.0, "tbsp"),
                RecipeIngredient("Baking powder", 2.0, "tsp"),
                RecipeIngredient("Baking soda", 0.5, "tsp"),
                RecipeIngredient("Fine salt", 0.25, "tsp"),
            ),
            steps = listOf(
                RecipeStep(
                    index = 1,
                    instruction = "Whisk the flour, sugar, baking powder, baking soda, and salt together in a large bowl.",
                    checkable = true,
                ),
                RecipeStep(
                    index = 2,
                    instruction = "Whisk the buttermilk, egg, and melted butter, then fold into the dry ingredients until just combined.",
                    checkable = true,
                ),
                RecipeStep(
                    index = 3,
                    instruction = "Rest the batter while the griddle heats so the flour hydrates.",
                    suggestedTimerSeconds = 300,
                    temperatureC = 190,
                    checkable = true,
                    timerLabel = "Batter Rest",
                ),
                RecipeStep(
                    index = 4,
                    instruction = "Pour quarter-cup portions onto the hot griddle and flip when bubbles pop on the surface.",
                    suggestedTimerSeconds = 120,
                    temperatureC = 190,
                    checkable = true,
                    timerLabel = "Pancakes",
                ),
                RecipeStep(
                    index = 5,
                    instruction = "Stack the pancakes on a warm plate and serve with maple syrup.",
                    checkable = true,
                ),
            ),
            tags = listOf("breakfast", "vegetarian", "griddle"),
        ),
        SpatialRecipe(
            id = SALMON_RECIPE_ID,
            title = "Sheet-Pan Lemon Herb Salmon",
            servings = 4,
            prepMinutes = 10,
            cookMinutes = 18,
            ingredients = listOf(
                RecipeIngredient("Salmon fillets", 4.0, "piece", "skin-on, about 150 g each"),
                RecipeIngredient("Olive oil", 45.0, "ml", "divided"),
                RecipeIngredient("Lemon", 1.0, "piece", "halved"),
                RecipeIngredient("Garlic", 3.0, "clove", "minced"),
                RecipeIngredient("Fresh dill", 10.0, "g", "chopped"),
                RecipeIngredient("Asparagus", 400.0, "g", "trimmed"),
                RecipeIngredient("Sea salt", 4.0, "g"),
                RecipeIngredient("Black pepper", 2.0, "g"),
            ),
            steps = listOf(
                RecipeStep(
                    index = 1,
                    instruction = "Heat the oven and line a sheet pan with parchment.",
                    suggestedTimerSeconds = 600,
                    temperatureC = 210,
                    checkable = true,
                    timerLabel = "Oven Preheat",
                ),
                RecipeStep(
                    index = 2,
                    instruction = "Toss the asparagus with half the olive oil, garlic, salt, and pepper and spread onto the sheet pan.",
                    checkable = true,
                ),
                RecipeStep(
                    index = 3,
                    instruction = "Rub the salmon with the remaining olive oil, dill, and lemon juice and nestle onto the pan.",
                    checkable = true,
                ),
                RecipeStep(
                    index = 4,
                    instruction = "Roast until the salmon flakes easily and the asparagus is tender.",
                    suggestedTimerSeconds = 1080,
                    temperatureC = 210,
                    checkable = true,
                    timerLabel = "Oven Roast",
                ),
                RecipeStep(
                    index = 5,
                    instruction = "Rest the salmon for two minutes, squeeze over lemon, and serve.",
                    suggestedTimerSeconds = 120,
                    checkable = true,
                    timerLabel = "Rest",
                ),
            ),
            tags = listOf("dinner", "seafood", "sheet-pan"),
        ),
    )

    fun findById(recipes: List<SpatialRecipe>, id: String): SpatialRecipe? {
        val key = id.trim().lowercase(Locale.US)
        if (key.isEmpty()) return null
        return recipes.firstOrNull { it.id.lowercase(Locale.US) == key }
    }

    /** Fuzzy recipe lookup by id, exact title, or token subset of the title. */
    fun findRecipe(recipes: List<SpatialRecipe>, query: String): SpatialRecipe? {
        val raw = query.trim().lowercase(Locale.US)
        if (raw.isEmpty()) return null
        val normalizedQuery = normalizeSearchText(raw)
        if (normalizedQuery.isEmpty()) return null
        val queryTokens = tokenizeSearch(normalizedQuery)
        var best: SpatialRecipe? = null
        var bestScore = 0
        for (recipe in recipes) {
            val id = recipe.id.lowercase(Locale.US)
            val titleNormalized = normalizeSearchText(recipe.title)
            val titleTokens = tokenizeSearch(titleNormalized)
            val score = when {
                id == raw || normalizeSearchText(recipe.id) == normalizedQuery -> 1000

                titleNormalized == normalizedQuery -> 900

                queryTokens.isNotEmpty() && queryTokens.all { queryToken ->
                    titleTokens.any { titleToken -> stemSearchToken(titleToken) == stemSearchToken(queryToken) }
                } -> 800 + (100 - titleNormalized.length).coerceAtLeast(0)

                titleNormalized.contains(normalizedQuery) || normalizedQuery.contains(titleNormalized) -> 700

                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                best = recipe
            }
        }
        return best
    }
}

// ────────────────────────────────────────────────────────────────────────────
// JSON import / export
// ────────────────────────────────────────────────────────────────────────────

/** Compact/pretty JSON codec for recipe import/export. */
object SpatialRecipeJson {
    private val compactJson = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
        isLenient = true
        coerceInputValues = true
    }
    private val prettyJson = Json(from = compactJson) {
        prettyPrint = true
    }

    fun encode(recipe: SpatialRecipe, pretty: Boolean = false): String =
        (if (pretty) prettyJson else compactJson)
            .encodeToString(SpatialRecipe.serializer(), recipe.normalized())

    fun encodeList(recipes: List<SpatialRecipe>, pretty: Boolean = false): String =
        (if (pretty) prettyJson else compactJson)
            .encodeToString(ListSerializer(SpatialRecipe.serializer()), recipes.map { it.normalized() })

    fun decode(raw: String?): SpatialRecipe? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        runCatching {
            compactJson.decodeFromString(SpatialRecipe.serializer(), text)
        }.getOrNull()?.let { return it.normalized() }
        runCatching {
            val root = compactJson.parseToJsonElement(text) as? JsonObject ?: return@runCatching null
            val recipeElement = root["recipe"] ?: return@runCatching null
            compactJson.decodeFromString(SpatialRecipe.serializer(), recipeElement.toString())
        }.getOrNull()?.let { return it.normalized() }
        runCatching {
            compactJson.decodeFromString(ListSerializer(SpatialRecipe.serializer()), text).firstOrNull()
        }.getOrNull()?.let { return it.normalized() }
        return null
    }

    fun decodeAll(raw: String?): List<SpatialRecipe> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        runCatching {
            compactJson.decodeFromString(ListSerializer(SpatialRecipe.serializer()), text)
        }.getOrNull()?.let { list -> return list.map { it.normalized() } }
        runCatching {
            val root = compactJson.parseToJsonElement(text) as? JsonObject ?: return@runCatching emptyList()
            val recipesElement = root["recipes"]
            if (recipesElement != null) {
                compactJson.decodeFromString(ListSerializer(SpatialRecipe.serializer()), recipesElement.toString())
                    .map { it.normalized() }
            } else {
                val recipeElement = root["recipe"] ?: return@runCatching emptyList()
                listOf(
                    compactJson.decodeFromString(SpatialRecipe.serializer(), recipeElement.toString()).normalized(),
                )
            }
        }.getOrNull()?.let { list -> if (list.isNotEmpty()) return list }
        decode(text)?.let { return listOf(it) }
        return emptyList()
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Companion state + voice models
// ────────────────────────────────────────────────────────────────────────────

/**
 * Where the recipe window floats: pinned cleanly above the kitchen counter at
 * dimming level `0` (fully transparent electrochromic glass).
 */
@Serializable
data class SpatialRecipePlacement(
    val anchor: String = "kitchen_counter",
    val pinnedAboveCounter: Boolean = true,
    val dimmingLevel: Int = 0,
    val distanceMeters: Float = 1.15f,
    val widthMeters: Float = 0.92f,
    val heightMeters: Float = 0.58f,
    val tiltDegrees: Float = -10f,
)

/** Render-ready snapshot of the hands-free kitchen companion. */
data class RecipeCompanionState(
    val recipe: SpatialRecipe,
    val recipes: List<SpatialRecipe> = listOf(recipe),
    val baseServings: Int = recipe.servings,
    val servings: Int = recipe.servings,
    val unitSystem: IngredientUnitSystem = IngredientUnitSystem.METRIC,
    val currentStepIndex: Int = 0,
    val steps: List<RecipeStep> = recipe.steps,
    val currentStep: RecipeStep? = recipe.steps.firstOrNull(),
    val checkedStepIndices: Set<Int> = emptySet(),
    val scaledIngredients: List<ScaledIngredient> = emptyList(),
    val timers: List<KitchenTimer> = emptyList(),
    val lastAnnouncement: String? = null,
    val announcements: List<KitchenAnnouncement> = emptyList(),
    val completed: Boolean = false,
    val placement: SpatialRecipePlacement = SpatialRecipePlacement(),
    val revision: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val stepCount: Int get() = steps.size
    val currentStepNumber: Int get() = currentStep?.index ?: 0
    val checkedStepCount: Int get() = steps.count { it.checkable && it.index in checkedStepIndices }
    val checkableStepCount: Int get() = steps.count { it.checkable }
    val activeTimerCount: Int get() = timers.count { it.status != KitchenTimerStatus.COMPLETED }
    val canGoNext: Boolean get() = currentStepIndex < steps.lastIndex
    val canGoPrevious: Boolean get() = currentStepIndex > 0
    val allStepsChecked: Boolean
        get() = steps.isNotEmpty() && steps.all { !it.checkable || it.index in checkedStepIndices }
    val progressFraction: Float
        get() = if (checkableStepCount == 0) 0f else checkedStepCount.toFloat() / checkableStepCount.toFloat()
    val totalMinutes: Int get() = recipe.prepMinutes + recipe.cookMinutes
    val dimmingLevel: Int get() = placement.dimmingLevel
    val pinnedAboveCounter: Boolean get() = placement.pinnedAboveCounter
}

enum class RecipeVoiceIntent {
    NEXT_STEP,
    PREVIOUS_STEP,
    GO_TO_STEP,
    REPEAT_STEP,
    CHECK_OFF_STEP,
    LOOKUP_INGREDIENT,
    START_STEP_TIMER,
    START_TIMER,
    PAUSE_TIMER,
    RESUME_TIMER,
    ADD_TIMER_TIME,
    DISMISS_TIMER,
    LIST_TIMERS,
    SCALE_SERVINGS,
    CONVERT_UNITS,
    QUERY_TEMPERATURE,
    START_RECIPE,
    UNKNOWN,
}

data class RecipeVoiceOutcome(
    val handled: Boolean,
    val intent: RecipeVoiceIntent,
    val spokenFeedback: String,
    val state: RecipeCompanionState,
)

// ────────────────────────────────────────────────────────────────────────────
// Text matching helpers
// ────────────────────────────────────────────────────────────────────────────

private val INGREDIENT_QUERY_STOPWORDS = setOf(
    "how", "much", "many", "of", "the", "a", "an", "some", "do", "i", "we", "you",
    "need", "needs", "should", "use", "add", "put", "in", "into", "for", "this",
    "recipe", "left", "have", "has", "is", "are", "to", "and", "goes", "it",
)

private fun normalizeSearchText(raw: String): String =
    raw.trim().lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private fun tokenizeSearch(normalized: String): List<String> =
    normalizeSearchText(normalized).split(' ').filter { it.isNotEmpty() }

private fun stemSearchToken(token: String): String {
    val lower = token.lowercase(Locale.US)
    return when {
        lower.length > 3 && lower.endsWith("ies") -> lower.dropLast(3) + "y"
        lower.length > 3 && (lower.endsWith("oes") || lower.endsWith("ches") ||
            lower.endsWith("shes") || lower.endsWith("xes") || lower.endsWith("zes")) -> lower.dropLast(2)

        lower.length > 2 && lower.endsWith("s") && !lower.endsWith("ss") -> lower.dropLast(1)
        else -> lower
    }
}

private fun findIngredientMatch(query: String, ingredients: List<ScaledIngredient>): ScaledIngredient? {
    val queryTokens = tokenizeSearch(query).filter { it !in INGREDIENT_QUERY_STOPWORDS }
    if (queryTokens.isEmpty()) return null
    val queryPhrase = queryTokens.joinToString(" ")
    var best: ScaledIngredient? = null
    var bestScore = 0
    for (ingredient in ingredients) {
        val nameNormalized = normalizeSearchText(ingredient.name)
        val nameTokens = tokenizeSearch(nameNormalized)
        val stemmedNameTokens = nameTokens.map { stemSearchToken(it) }
        val score = when {
            nameNormalized == queryPhrase -> 1000

            queryTokens.all { queryToken ->
                stemmedNameTokens.any { it == stemSearchToken(queryToken) }
            } -> 900 + (60 - nameNormalized.length).coerceAtLeast(0)

            nameNormalized.contains(queryPhrase) -> 750 + (60 - nameNormalized.length).coerceAtLeast(0)

            queryTokens.any { queryToken ->
                stemmedNameTokens.any { it == stemSearchToken(queryToken) }
            } -> 500

            else -> 0
        }
        if (score > bestScore) {
            bestScore = score
            best = ingredient
        }
    }
    return best
}

// ────────────────────────────────────────────────────────────────────────────
// Voice parsing helpers
// ────────────────────────────────────────────────────────────────────────────

private val NUMBER_WORD_VALUES: Map<String, Int> = mapOf(
    "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
    "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
    "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
    "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
    "nineteen" to 19, "twenty" to 20, "thirty" to 30, "forty" to 40,
    "fifty" to 50, "sixty" to 60,
)

private val NUMBER_TOKEN_PATTERN: String = NUMBER_WORD_VALUES.keys.joinToString("|")

private val DURATION_PART_REGEX = Regex(
    "(\\d+|$NUMBER_TOKEN_PATTERN)\\s*(?:more\\s+)?(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)\\b",
)

private val CLOCK_DURATION_REGEX = Regex("\\b(\\d{1,2}):(\\d{2})\\b")

private const val RECIPE_START_PATTERN =
    "start|open|load|switch to|select|begin|restart|cook|make"

private val START_RECIPE_REGEX = Regex(
    "^(?:$RECIPE_START_PATTERN)\\s+(?:the\\s+)?recipe(?:\\s+(.+))?$",
)

private val START_RECIPE_REVERSE_REGEX = Regex(
    "^(?:open|load|switch to|select)\\s+(.+?)\\s+recipe$",
)

private val ADD_TIME_WITH_TARGET_REGEX = Regex(
    "^(?:add|give me|put)\\s+(.+?)\\s+(?:to|on)\\s+(?:the\\s+)?(.+?)(?:\\s+timer)?$",
)

private val ADD_TIME_NO_TARGET_REGEX = Regex(
    "^(?:add|give me|put)\\s+(.+?)(?:\\s+to\\s+(?:the\\s+)?timer)?$",
)

private val CALLED_TIMER_LABEL_REGEX = Regex("(?:called|named)\\s+(.+?)(?:\\s+for\\s+.*)?$")

private val TIMER_CONTROL_STOPWORDS = setOf(
    "timer", "timers", "the", "a", "an", "my", "please", "for", "of", "on", "from", "just", "now",
)

private val TIMER_LABEL_STOPWORDS = setOf(
    "start", "set", "begin", "run", "create", "a", "an", "the", "for", "please",
    "another", "new", "more", "and",
)

private val TIMER_DURATION_TOKENS = setOf(
    "hour", "hours", "hr", "hrs", "h", "minute", "minutes", "min", "mins", "m",
    "second", "seconds", "sec", "secs", "s",
)

private fun normalizeVoicePhrase(raw: String): String =
    raw.trim().lowercase(Locale.US)
        .replace("’", "")
        .replace("'", "")
        .replace(Regex("[?!.,;]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private fun parseNumberToken(token: String): Int? {
    val trimmed = token.trim().lowercase(Locale.US)
    if (trimmed.isEmpty()) return null
    return trimmed.toIntOrNull() ?: NUMBER_WORD_VALUES[trimmed]
}

private fun parseDurationSeconds(text: String): Int {
    var total = 0
    val lower = text.lowercase(Locale.US)
    for (match in DURATION_PART_REGEX.findAll(lower)) {
        val value = parseNumberToken(match.groupValues[1]) ?: continue
        val unit = match.groupValues[2]
        val multiplier = when {
            unit.startsWith("h") -> 3600
            unit.startsWith("m") -> 60
            else -> 1
        }
        total += value * multiplier
    }
    if (total == 0) {
        val clock = CLOCK_DURATION_REGEX.find(lower)
        if (clock != null) {
            val minutes = clock.groupValues[1].toIntOrNull() ?: 0
            val seconds = clock.groupValues[2].toIntOrNull() ?: 0
            total = minutes * 60 + seconds
        }
    }
    return total
}

// ────────────────────────────────────────────────────────────────────────────
// Engine
// ────────────────────────────────────────────────────────────────────────────

/**
 * Hands-free spatial recipe companion.
 *
 * - Exposes [state] as a [StateFlow] with scaled/converted ingredients,
 *   deterministic step navigation, and live timers.
 * - Voice navigation handles next/repeat/previous/go-to step, check off step,
 *   `"How much flour?"` ingredient lookup, step/manual timers, unit toggles,
 *   serving scaling, recipe switching, JSON import/export, and temperature
 *   queries.
 */
class SpatialRecipeCompanionEngine(
    initialRecipeId: String = RecipeLibrary.STARTER_RECIPE_ID,
    initialUnitSystem: IngredientUnitSystem = IngredientUnitSystem.METRIC,
    recipes: List<SpatialRecipe> = RecipeLibrary.builtInRecipes,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val pendingAnnouncements = mutableListOf<KitchenAnnouncement>()
    private val timerManager = KitchenTimerManager(
        maxTimers = RECIPE_MAX_TIMERS,
        onAnnouncement = { announcement ->
            synchronized(lock) { pendingAnnouncements += announcement }
        },
    )
    private val _state: MutableStateFlow<RecipeCompanionState>
    val state: StateFlow<RecipeCompanionState>

    init {
        val normalizedCatalog = normalizeCatalog(recipes)
        val catalog = normalizedCatalog.ifEmpty { normalizeCatalog(RecipeLibrary.builtInRecipes) }
        val requested = initialRecipeId.ifBlank { RecipeLibrary.STARTER_RECIPE_ID }
        val selected = RecipeLibrary.findById(catalog, requested)
            ?: RecipeLibrary.findRecipe(catalog, requested)
            ?: catalog.first()
        val now = clock()
        val initial = RecipeCompanionState(
            recipe = selected,
            recipes = catalog,
            baseServings = selected.servings,
            servings = selected.servings,
            unitSystem = initialUnitSystem,
            updatedAtMillis = now,
        )
        _state = MutableStateFlow(deriveState(initial))
        state = _state.asStateFlow()
    }

    // ── Recipe selection + catalog ─────────────────────────────────────────

    fun selectRecipe(recipeId: String): Boolean {
        val current = state.value
        val match = RecipeLibrary.findById(current.recipes, recipeId)
            ?: RecipeLibrary.findRecipe(current.recipes, recipeId)
            ?: return false
        synchronized(lock) {
            timerManager.clear()
            pendingAnnouncements.clear()
        }
        commit { s ->
            s.copy(
                recipe = match,
                currentStepIndex = 0,
                checkedStepIndices = emptySet(),
                servings = match.servings,
                timers = emptyList(),
                lastAnnouncement = null,
                announcements = emptyList(),
            )
        }
        return true
    }

    /** Imports one recipe (or replaces an existing id), selects it, and returns it. */
    fun importRecipeJson(raw: String): SpatialRecipe? {
        val decoded = SpatialRecipeJson.decode(raw) ?: return null
        val current = state.value
        val updatedCatalog = current.recipes.toMutableList()
        val existingIndex = updatedCatalog.indexOfFirst { it.id.equals(decoded.id, ignoreCase = true) }
        if (existingIndex >= 0) {
            updatedCatalog[existingIndex] = decoded
        } else {
            updatedCatalog += decoded
        }
        synchronized(lock) {
            timerManager.clear()
            pendingAnnouncements.clear()
        }
        commit { s ->
            s.copy(
                recipes = updatedCatalog,
                recipe = decoded,
                currentStepIndex = 0,
                checkedStepIndices = emptySet(),
                servings = decoded.servings,
                timers = emptyList(),
                lastAnnouncement = null,
                announcements = emptyList(),
            )
        }
        return decoded
    }

    fun exportRecipeJson(recipeId: String? = null, pretty: Boolean = false): String {
        val s = state.value
        val recipe = if (recipeId.isNullOrBlank()) {
            s.recipe
        } else {
            RecipeLibrary.findById(s.recipes, recipeId)
                ?: RecipeLibrary.findRecipe(s.recipes, recipeId)
                ?: s.recipe
        }
        return SpatialRecipeJson.encode(recipe, pretty)
    }

    // ── Scaling + unit conversion ──────────────────────────────────────────

    fun setServings(servings: Int): RecipeCompanionState =
        commit { it.copy(servings = servings.coerceIn(1, RECIPE_MAX_SERVINGS)) }

    fun scaleServings(delta: Int): RecipeCompanionState =
        setServings(state.value.servings + delta)

    fun increaseServings(): RecipeCompanionState = scaleServings(1)

    fun decreaseServings(): RecipeCompanionState = scaleServings(-1)

    fun setUnitSystem(system: IngredientUnitSystem): RecipeCompanionState =
        commit { it.copy(unitSystem = system) }

    fun toggleUnitSystem(): RecipeCompanionState = setUnitSystem(state.value.unitSystem.toggled())

    // ── Step navigation ────────────────────────────────────────────────────

    fun nextStep(): RecipeCompanionState {
        val s = state.value
        if (s.steps.isEmpty() || s.currentStepIndex >= s.steps.lastIndex) return s
        return commit { it.copy(currentStepIndex = s.currentStepIndex + 1) }
    }

    fun previousStep(): RecipeCompanionState {
        val s = state.value
        if (s.steps.isEmpty() || s.currentStepIndex <= 0) return s
        return commit { it.copy(currentStepIndex = s.currentStepIndex - 1) }
    }

    /** Jumps to a 1-based step number matching [RecipeStep.index]. */
    fun goToStep(stepNumber: Int): RecipeCompanionState {
        val s = state.value
        val position = s.steps.indexOfFirst { it.index == stepNumber }
        if (position < 0) return s
        return commit { it.copy(currentStepIndex = position) }
    }

    /** Jumps to a 0-based position in the recipe's step list. */
    fun goToStepAt(position: Int): RecipeCompanionState {
        val s = state.value
        if (position !in s.steps.indices) return s
        return commit { it.copy(currentStepIndex = position) }
    }

    /** Repeats the current step without mutating the state. */
    fun repeatStep(): RecipeCompanionState = state.value

    /**
     * Checks off the current step (when checkable) and advances to the next
     * unchecked step, wrapping back around if needed.
     */
    fun checkOffCurrentStep(): RecipeCompanionState {
        val s = state.value
        val step = s.currentStep ?: return s
        if (!step.checkable) return s
        if (step.index in s.checkedStepIndices) {
            val nextPosition = findNextUncheckedPosition(s.steps, s.checkedStepIndices, s.currentStepIndex)
            return if (nextPosition != null) {
                commit { it.copy(currentStepIndex = nextPosition) }
            } else {
                s
            }
        }
        val checked = s.checkedStepIndices + step.index
        val nextPosition = findNextUncheckedPosition(s.steps, checked, s.currentStepIndex)
        return commit { st ->
            st.copy(
                checkedStepIndices = checked,
                currentStepIndex = nextPosition ?: st.currentStepIndex,
            )
        }
    }

    fun resetSteps(): RecipeCompanionState =
        commit { it.copy(currentStepIndex = 0, checkedStepIndices = emptySet()) }

    /** Finds a scaled/converted ingredient by name for `"How much ...?"`. */
    fun lookupIngredient(query: String): ScaledIngredient? =
        findIngredientMatch(query, state.value.scaledIngredients)

    // ── Timers ─────────────────────────────────────────────────────────────

    fun startTimer(label: String, durationSeconds: Int): KitchenTimer? =
        startTimerMs(label, durationSeconds.toLong() * 1000L)

    fun startTimerMs(
        label: String,
        durationMs: Long,
        stepIndex: Int? = null,
    ): KitchenTimer? {
        if (durationMs <= 0L || durationMs > RECIPE_MAX_TIMER_MS) return null
        val timer = timerManager.startMs(label, durationMs, stepIndex) ?: return null
        commit { it.copy(timers = timerManager.timers) }
        return timer
    }

    fun startTimerForCurrentStep(): KitchenTimer? {
        val s = state.value
        val step = s.currentStep ?: return null
        val seconds = step.suggestedTimerSeconds ?: return null
        if (seconds <= 0) return null
        val label = step.timerLabel?.takeIf { it.isNotBlank() } ?: "Step ${step.index}"
        return startTimerMs(label, seconds.toLong() * 1000L, stepIndex = step.index)
    }

    fun pauseTimer(idOrLabel: String): KitchenTimer? {
        val updated = timerManager.pause(idOrLabel) ?: return null
        commit { it.copy(timers = timerManager.timers) }
        return updated
    }

    fun resumeTimer(idOrLabel: String): KitchenTimer? {
        val updated = timerManager.resume(idOrLabel) ?: return null
        commit { it.copy(timers = timerManager.timers) }
        return updated
    }

    fun addTimerTime(idOrLabel: String, seconds: Int): KitchenTimer? {
        val updated = timerManager.addTime(idOrLabel, seconds) ?: return null
        commit { it.copy(timers = timerManager.timers) }
        return updated
    }

    fun dismissTimer(idOrLabel: String): KitchenTimer? {
        val removed = timerManager.dismiss(idOrLabel) ?: return null
        commit { it.copy(timers = timerManager.timers) }
        return removed
    }

    fun dismissAllTimers(): List<KitchenTimer> {
        val removed = timerManager.clear()
        if (removed.isNotEmpty()) {
            commit { it.copy(timers = emptyList()) }
        }
        return removed
    }

    /** Advances all running timers deterministically; returns newly completed ones. */
    fun tick(elapsedMs: Long): List<KitchenTimer> {
        val completed = timerManager.tick(elapsedMs)
        val freshAnnouncements = synchronized(lock) {
            val drained = pendingAnnouncements.toList()
            pendingAnnouncements.clear()
            drained
        }
        val before = state.value
        val updatedTimers = timerManager.timers
        if (updatedTimers == before.timers && freshAnnouncements.isEmpty()) return completed
        commit { s ->
            s.copy(
                timers = updatedTimers,
                lastAnnouncement = freshAnnouncements.lastOrNull()?.spokenText ?: s.lastAnnouncement,
                announcements = (freshAnnouncements.asReversed() + s.announcements)
                    .take(RECIPE_MAX_ANNOUNCEMENT_HISTORY),
            )
        }
        return completed
    }

    // ── Voice commands ─────────────────────────────────────────────────────

    /**
     * Applies a natural-language hands-free command and returns the spoken
     * response plus updated state. Unrecognized phrases are safe no-ops.
     */
    fun handleVoiceCommand(phrase: String): RecipeVoiceOutcome {
        val normalized = normalizeVoicePhrase(phrase)
        if (normalized.isEmpty()) {
            return voiceResult(false, RecipeVoiceIntent.UNKNOWN, "I didn't hear a recipe command.")
        }

        // 1. Start a timer for the current step.
        if (isStepTimerCommand(normalized)) {
            val s = state.value
            val step = s.currentStep
                ?: return voiceResult(true, RecipeVoiceIntent.START_STEP_TIMER, "There is no active step.")
            val seconds = step.suggestedTimerSeconds
            if (seconds == null || seconds <= 0) {
                return voiceResult(
                    true,
                    RecipeVoiceIntent.START_STEP_TIMER,
                    "Step ${step.index} has no suggested timer.",
                )
            }
            val started = startTimerForCurrentStep()
            if (started == null) {
                return voiceResult(
                    true,
                    RecipeVoiceIntent.START_STEP_TIMER,
                    "All ${RECIPE_MAX_TIMERS} timer slots are busy. Dismiss a timer first.",
                )
            }
            return voiceResult(
                true,
                RecipeVoiceIntent.START_STEP_TIMER,
                timerStartedSpeech(started.label, seconds),
            )
        }

        // 2. Add time to an existing timer.
        parseAddTimeCommand(normalized)?.let { request ->
            val s = state.value
            if (s.timers.isEmpty()) {
                return voiceResult(true, RecipeVoiceIntent.ADD_TIMER_TIME, "There are no timers running.")
            }
            val target = resolveTimerTarget(request.target)
            if (target == null) {
                val speech = if (request.target == null) {
                    "Which timer should I add time to? ${timerChoices()}"
                } else {
                    "I couldn't find a timer called ${request.target}."
                }
                return voiceResult(true, RecipeVoiceIntent.ADD_TIMER_TIME, speech)
            }
            val updated = addTimerTime(target.id, request.seconds)
            val speech = if (updated == null) {
                when (target.status) {
                    KitchenTimerStatus.COMPLETED -> "${target.label} timer is already done."
                    else -> "I couldn't add time to ${target.label}."
                }
            } else {
                "Added ${KitchenQuantityFormatter.formatDurationSpoken(request.seconds)} to ${updated.label}. " +
                    "${updated.formattedRemaining} remaining."
            }
            return voiceResult(true, RecipeVoiceIntent.ADD_TIMER_TIME, speech)
        }

        // 3. Pause, resume, or dismiss a timer.
        parseTimerControl(normalized)?.let { request ->
            if (request.action == TimerControlAction.DISMISS && request.dismissAll) {
                val removed = dismissAllTimers()
                val speech = if (removed.isEmpty()) {
                    "There are no timers to dismiss."
                } else {
                    "Dismissed ${removed.size} ${if (removed.size == 1) "timer" else "timers"}."
                }
                return voiceResult(true, RecipeVoiceIntent.DISMISS_TIMER, speech)
            }
            val s = state.value
            if (s.timers.isEmpty()) {
                return voiceResult(true, request.action.intent, "There are no timers running.")
            }
            val timer = resolveTimerTarget(request.target)
            if (timer == null) {
                val speech = if (request.target == null) {
                    "Which timer? ${timerChoices()}"
                } else {
                    "I couldn't find a timer called ${request.target}."
                }
                return voiceResult(true, request.action.intent, speech)
            }
            return when (request.action) {
                TimerControlAction.PAUSE -> {
                    val paused = pauseTimer(timer.id)
                    val speech = if (paused != null) {
                        "Paused ${paused.label} timer at ${paused.formattedRemaining}."
                    } else {
                        when (timer.status) {
                            KitchenTimerStatus.COMPLETED -> "${timer.label} timer is already done."
                            KitchenTimerStatus.PAUSED -> "${timer.label} timer is already paused."
                            else -> "I couldn't pause ${timer.label}."
                        }
                    }
                    voiceResult(true, RecipeVoiceIntent.PAUSE_TIMER, speech)
                }

                TimerControlAction.RESUME -> {
                    val resumed = resumeTimer(timer.id)
                    val speech = if (resumed != null) {
                        "Resumed ${resumed.label} timer. ${resumed.formattedRemaining} remaining."
                    } else {
                        when (timer.status) {
                            KitchenTimerStatus.COMPLETED -> "${timer.label} timer is already done."
                            KitchenTimerStatus.RUNNING -> "${timer.label} timer is already running."
                            else -> "I couldn't resume ${timer.label}."
                        }
                    }
                    voiceResult(true, RecipeVoiceIntent.RESUME_TIMER, speech)
                }

                TimerControlAction.DISMISS -> {
                    dismissTimer(timer.id)
                    voiceResult(true, RecipeVoiceIntent.DISMISS_TIMER, "Dismissed ${timer.label} timer.")
                }
            }
        }

        // 4. Start a named/duration timer.
        if (isTimerStartCommand(normalized)) {
            val seconds = parseDurationSeconds(normalized)
            if (seconds <= 0) {
                return voiceResult(true, RecipeVoiceIntent.START_TIMER, "How long should I set the timer for?")
            }
            if (seconds > RECIPE_MAX_TIMER_SECONDS) {
                return voiceResult(true, RecipeVoiceIntent.START_TIMER, "Timers can run for at most 6 hours.")
            }
            val label = extractTimerLabel(normalized)
            val started = startTimer(label.ifBlank { "Timer" }, seconds)
            if (started == null) {
                return voiceResult(
                    true,
                    RecipeVoiceIntent.START_TIMER,
                    "All ${RECIPE_MAX_TIMERS} timer slots are busy. Dismiss a timer first.",
                )
            }
            return voiceResult(true, RecipeVoiceIntent.START_TIMER, timerStartedSpeech(started.label, seconds))
        }

        // 5. List or query timers.
        if (isListTimersCommand(normalized)) {
            val timers = state.value.timers
            if (timers.isEmpty()) {
                return voiceResult(true, RecipeVoiceIntent.LIST_TIMERS, "There are no timers running.")
            }
            val parts = timers.map { timer ->
                val suffix = when (timer.status) {
                    KitchenTimerStatus.PAUSED -> " paused"
                    KitchenTimerStatus.COMPLETED -> " done"
                    else -> ""
                }
                "${timer.label} ${timer.formattedRemaining}$suffix"
            }
            return voiceResult(true, RecipeVoiceIntent.LIST_TIMERS, "Timers: ${parts.joinToString(", ")}.")
        }

        // 6. Ingredient lookup: "How much flour?"
        if (normalized.startsWith("how much") || normalized.startsWith("how many")) {
            val query = extractIngredientQuery(normalized)
            if (query.isBlank()) {
                return voiceResult(false, RecipeVoiceIntent.UNKNOWN, "Which ingredient should I look up?")
            }
            val found = lookupIngredient(query)
            val speech = if (found == null) {
                "I couldn't find $query in ${state.value.recipe.title}."
            } else {
                "You need ${found.quantityText} of ${found.name}."
            }
            return voiceResult(true, RecipeVoiceIntent.LOOKUP_INGREDIENT, speech)
        }

        // 7. Check off the current step.
        if (isCheckOffCommand(normalized)) {
            val s = state.value
            val step = s.currentStep
                ?: return voiceResult(true, RecipeVoiceIntent.CHECK_OFF_STEP, "There is no active step.")
            if (!step.checkable) {
                return voiceResult(
                    true,
                    RecipeVoiceIntent.CHECK_OFF_STEP,
                    "This step is just a note, so there's nothing to check off.",
                )
            }
            if (step.index in s.checkedStepIndices) {
                return voiceResult(
                    true,
                    RecipeVoiceIntent.CHECK_OFF_STEP,
                    "Step ${step.index} is already checked off.",
                )
            }
            val after = checkOffCurrentStep()
            val speech = if (after.completed) {
                "Checked off step ${step.index}. All done! Enjoy your ${after.recipe.title}."
            } else {
                val next = after.currentStep
                if (next == null) {
                    "Checked off step ${step.index}."
                } else {
                    "Checked off step ${step.index}. Next: step ${next.index} of ${after.stepCount}. " +
                        KitchenQuantityFormatter.describeStep(next, after.unitSystem)
                }
            }
            return voiceResult(true, RecipeVoiceIntent.CHECK_OFF_STEP, speech)
        }

        // 8. Repeat the current step.
        if (isRepeatCommand(normalized)) {
            val s = state.value
            val step = s.currentStep
                ?: return voiceResult(true, RecipeVoiceIntent.REPEAT_STEP, "There is no active step.")
            return voiceResult(true, RecipeVoiceIntent.REPEAT_STEP, stepSpeech(s))
        }

        // 9. Go back a step.
        if (isPreviousCommand(normalized)) {
            val s = state.value
            if (s.steps.isEmpty()) {
                return voiceResult(true, RecipeVoiceIntent.PREVIOUS_STEP, "This recipe has no steps.")
            }
            if (s.currentStepIndex <= 0) {
                return voiceResult(true, RecipeVoiceIntent.PREVIOUS_STEP, "You're on the first step.")
            }
            val updated = previousStep()
            return voiceResult(true, RecipeVoiceIntent.PREVIOUS_STEP, stepSpeech(updated))
        }

        // 10. Go to a specific step number.
        parseGoToStep(normalized)?.let { stepNumber ->
            val s = state.value
            if (stepNumber !in 1..s.stepCount) {
                return voiceResult(
                    true,
                    RecipeVoiceIntent.GO_TO_STEP,
                    "There is no step $stepNumber. This recipe has ${s.stepCount} steps.",
                )
            }
            val updated = goToStep(stepNumber)
            return voiceResult(true, RecipeVoiceIntent.GO_TO_STEP, stepSpeech(updated))
        }

        // 11. Next step.
        if (isNextCommand(normalized)) {
            val s = state.value
            if (s.steps.isEmpty()) {
                return voiceResult(true, RecipeVoiceIntent.NEXT_STEP, "This recipe has no steps.")
            }
            if (s.currentStepIndex < s.steps.lastIndex) {
                val updated = nextStep()
                return voiceResult(true, RecipeVoiceIntent.NEXT_STEP, stepSpeech(updated))
            }
            val speech = if (s.completed) {
                "All steps are complete. Enjoy your ${s.recipe.title}."
            } else {
                "You're already on the last step. Say repeat step or check off step."
            }
            return voiceResult(true, RecipeVoiceIntent.NEXT_STEP, speech)
        }

        // 12. Temperature query.
        if (isTemperatureQuery(normalized)) {
            val s = state.value
            val step = s.currentStep
                ?: return voiceResult(true, RecipeVoiceIntent.QUERY_TEMPERATURE, "There is no active step.")
            val celsius = step.temperatureC
            val speech = if (celsius == null) {
                "This step doesn't specify a temperature."
            } else {
                "Step ${step.index} targets ${KitchenQuantityFormatter.formatTemperature(celsius.toDouble(), s.unitSystem)}."
            }
            return voiceResult(true, RecipeVoiceIntent.QUERY_TEMPERATURE, speech)
        }

        // 13. Metric / US Customary conversion.
        parseUnitCommand(normalized)?.let { system ->
            setUnitSystem(system)
            val speech = if (system == IngredientUnitSystem.METRIC) {
                "Switched to Metric. Ingredients are shown in grams and milliliters."
            } else {
                "Switched to US Customary. Ingredients are shown in cups, ounces, tablespoons, and teaspoons."
            }
            return voiceResult(true, RecipeVoiceIntent.CONVERT_UNITS, speech)
        }

        // 14. Serving scaling.
        parseServingsCommand(normalized)?.let { requestedServings ->
            val updated = setServings(requestedServings)
            val actual = updated.servings
            val servingWord = if (actual == 1) "serving" else "servings"
            val first = updated.scaledIngredients.firstOrNull()
            val speech = if (first == null) {
                "Scaled to $actual $servingWord."
            } else {
                "Scaled to $actual $servingWord. You now need ${first.quantityText} of ${first.name}."
            }
            return voiceResult(true, RecipeVoiceIntent.SCALE_SERVINGS, speech)
        }

        // 15. Start / switch recipe.
        parseStartRecipeCommand(normalized)?.let { request ->
            val query = request.query
            if (query.isNullOrBlank()) {
                selectRecipe(state.value.recipe.id)
                return voiceResult(
                    true,
                    RecipeVoiceIntent.START_RECIPE,
                    "Starting ${state.value.recipe.title} from step 1. ${stepSpeech(state.value)}",
                )
            }
            val found = RecipeLibrary.findRecipe(state.value.recipes, query)
            if (found == null) {
                return voiceResult(
                    true,
                    RecipeVoiceIntent.START_RECIPE,
                    "I couldn't find a recipe called $query.",
                )
            }
            selectRecipe(found.id)
            return voiceResult(
                true,
                RecipeVoiceIntent.START_RECIPE,
                "Loaded ${found.title}. ${stepSpeech(state.value)}",
            )
        }

        return voiceResult(
            false,
            RecipeVoiceIntent.UNKNOWN,
            "I didn't catch that. Try next step, repeat step, check off step, or ask how much flour.",
        )
    }

    // ── Internal plumbing ──────────────────────────────────────────────────

    private fun commit(transform: (RecipeCompanionState) -> RecipeCompanionState): RecipeCompanionState {
        synchronized(lock) {
            val before = _state.value
            val derived = deriveState(transform(before))
            if (derived == before) return before
            val next = derived.copy(
                revision = before.revision + 1,
                updatedAtMillis = clock(),
            )
            _state.value = next
            return next
        }
    }

    private fun voiceResult(
        handled: Boolean,
        intent: RecipeVoiceIntent,
        speech: String,
    ): RecipeVoiceOutcome = RecipeVoiceOutcome(
        handled = handled,
        intent = intent,
        spokenFeedback = speech,
        state = state.value,
    )

    private fun stepSpeech(s: RecipeCompanionState): String {
        val step = s.currentStep ?: return "This recipe has no steps."
        return "Step ${step.index} of ${s.stepCount}. " +
            KitchenQuantityFormatter.describeStep(step, s.unitSystem)
    }

    private fun timerStartedSpeech(label: String, seconds: Int): String {
        val duration = KitchenQuantityFormatter.formatDurationSpoken(seconds)
        return if (label.equals("Timer", ignoreCase = true)) {
            "Started a timer for $duration."
        } else {
            "Started $label timer for $duration."
        }
    }

    private fun resolveTimerTarget(query: String?): KitchenTimer? {
        if (query.isNullOrBlank()) {
            val live = timerManager.timers.filter { it.status != KitchenTimerStatus.COMPLETED }
            return if (live.size == 1) live.first() else null
        }
        return timerManager.find(query)
    }

    private fun timerChoices(): String {
        val labels = timerManager.timers
            .filter { it.status != KitchenTimerStatus.COMPLETED }
            .map { it.label }
        return if (labels.isEmpty()) "there are no active timers." else "${labels.joinToString(", ")}."
    }

    private fun isStepTimerCommand(normalized: String): Boolean {
        val words = normalized.split(' ')
        if (!words.contains("timer")) return false
        val mentionsStep = normalized.contains("this step") ||
            normalized.contains("current step") ||
            normalized.contains("step timer") ||
            normalized.contains("step's timer") ||
            normalized.contains("timer for the step") ||
            normalized.contains("timer for step")
        if (!mentionsStep) return false
        if (normalized == "step timer") return true
        val firstWord = words.firstOrNull().orEmpty()
        val startsLikeStart = firstWord in setOf("start", "set", "begin", "run", "create", "add")
        return startsLikeStart || normalized.startsWith("timer for")
    }

    private fun parseAddTimeCommand(normalized: String): AddTimeRequest? {
        if (normalized.startsWith("add ") || normalized.startsWith("give me ") || normalized.startsWith("put ")) {
            // "add a timer for 5 minutes" belongs to the start-timer flow.
            if (!normalized.contains(" to ") && !normalized.contains(" on ")) {
                val words = normalized.split(' ')
                if (words.contains("timer") || words.contains("timers")) return null
            }
        } else {
            return null
        }

        ADD_TIME_WITH_TARGET_REGEX.find(normalized)?.let { match ->
            val seconds = parseDurationSeconds(match.groupValues[1])
            if (seconds > 0) {
                val target = cleanTimerTarget(match.groupValues[2])
                return AddTimeRequest(seconds, target)
            }
        }
        ADD_TIME_NO_TARGET_REGEX.find(normalized)?.let { match ->
            val seconds = parseDurationSeconds(match.groupValues[1])
            if (seconds > 0) {
                return AddTimeRequest(seconds, null)
            }
        }
        return null
    }

    private fun cleanTimerTarget(raw: String): String? {
        val tokens = raw.trim().lowercase(Locale.US).split(' ')
            .filter { it.isNotEmpty() && it !in TIMER_CONTROL_STOPWORDS }
        val joined = tokens.joinToString(" ").trim()
        if (joined.isEmpty() || joined == "it") return null
        return joined
    }

    private fun parseTimerControl(normalized: String): TimerControlRequest? {
        val first = normalized.substringBefore(' ').trim()
        val action = when (first) {
            "pause" -> TimerControlAction.PAUSE
            "resume" -> TimerControlAction.RESUME
            "dismiss", "cancel", "remove", "clear", "delete" -> TimerControlAction.DISMISS
            else -> return null
        }
        val rest = normalized.substringAfter(' ', "").trim()
        val words = normalized.split(' ')
        val mentionsTimer = words.contains("timer") || words.contains("timers")
        if (action == TimerControlAction.DISMISS && (
                rest == "all" || normalized.contains("all timers") ||
                    normalized.contains("every timer") || normalized.contains("all timer")
                )
        ) {
            return TimerControlRequest(action, null, dismissAll = true)
        }
        val tokens = rest.split(' ').filter { it.isNotEmpty() && it !in TIMER_CONTROL_STOPWORDS }
        val target = tokens.joinToString(" ").ifBlank { null }
        if (!mentionsTimer && target == null) return null
        if (!mentionsTimer && resolveTimerTarget(target) == null) return null
        return TimerControlRequest(action, target, dismissAll = false)
    }

    private fun isTimerStartCommand(normalized: String): Boolean {
        if (normalized.startsWith("timer for ")) return true
        val words = normalized.split(' ')
        if (!words.contains("timer") && !words.contains("timers")) return false
        val first = words.firstOrNull().orEmpty()
        return first in setOf("start", "set", "begin", "run", "create", "add", "new")
    }

    private fun extractTimerLabel(normalized: String): String {
        CALLED_TIMER_LABEL_REGEX.find(normalized)?.let { match ->
            val called = match.groupValues[1].trim()
            if (called.isNotEmpty()) {
                val tokens = called.split(' ').filter { it.isNotEmpty() && it !in TIMER_LABEL_STOPWORDS }
                if (tokens.isNotEmpty()) return tokens.joinToString(" ")
            }
        }
        val prefix = normalized.substringBefore("timer", "").trim()
        if (prefix.isEmpty()) return ""
        val tokens = prefix.split(' ')
            .filter { token ->
                token.isNotEmpty() &&
                    token !in TIMER_LABEL_STOPWORDS &&
                    token !in TIMER_DURATION_TOKENS &&
                    parseNumberToken(token) == null
            }
        return tokens.joinToString(" ").trim()
    }

    private fun isListTimersCommand(normalized: String): Boolean {
        if (normalized in setOf(
                "timers", "list timers", "what timers", "what timer", "timer status",
                "timer list", "show timers", "check timers", "active timers",
            )
        ) {
            return true
        }
        if (normalized.startsWith("what timers") || normalized.startsWith("which timers") ||
            normalized.startsWith("list timer") || normalized.startsWith("show timer") ||
            normalized.startsWith("which timer")
        ) {
            return true
        }
        val words = normalized.split(' ')
        val mentionsTimer = words.contains("timer") || words.contains("timers")
        return mentionsTimer && (normalized.contains("left") ||
            normalized.contains("remaining") ||
            normalized.contains("status") ||
            normalized.contains("running") ||
            normalized.contains("active"))
    }

    private fun extractIngredientQuery(normalized: String): String {
        var query = normalized.removePrefix("how much").removePrefix("how many").trim()
        query = query.replace(Regex("^(?:of\\s+|the\\s+|some\\s+|for\\s+|my\\s+)+"), "").trim()
        query = query.replace(
            Regex("\\s+(?:do i need|do we need|do you need|should i use|should i add|is needed|goes in|in this recipe|for this recipe)$"),
            "",
        ).trim()
        return query
    }

    private fun isCheckOffCommand(normalized: String): Boolean {
        if (normalized.contains("check off") || normalized.contains("checkoff")) return true
        if (normalized.contains("check") && normalized.contains("off")) return true
        if (normalized.contains("mark") && normalized.contains("done")) return true
        if (normalized.contains("complete step") || normalized.contains("finish step")) return true
        return normalized in setOf(
            "check step", "check this step", "done with this step", "step done", "done step",
        )
    }

    private fun isRepeatCommand(normalized: String): Boolean {
        if (normalized in setOf(
                "repeat", "repeat step", "repeat that", "say again", "say that again",
                "read it again", "read that again", "what was that",
            )
        ) {
            return true
        }
        return normalized.startsWith("repeat step") || normalized.startsWith("repeat that step")
    }

    private fun isPreviousCommand(normalized: String): Boolean {
        if (normalized in setOf(
                "previous", "previous step", "go back", "back", "back one step", "step back",
                "go back a step", "previous one",
            )
        ) {
            return true
        }
        return normalized.startsWith("previous step") || normalized.startsWith("go back")
    }

    private fun parseGoToStep(normalized: String): Int? {
        val patterns = listOf(
            Regex("^(?:go to|skip to|jump to|take me to|switch to)\\s+step\\s+(\\d+|$NUMBER_TOKEN_PATTERN)$"),
            Regex("^step\\s+(\\d+|$NUMBER_TOKEN_PATTERN)$"),
            Regex("^(?:go to|skip to|jump to)\\s+(\\d+|$NUMBER_TOKEN_PATTERN)$"),
        )
        for (pattern in patterns) {
            val match = pattern.find(normalized) ?: continue
            parseNumberToken(match.groupValues[1])?.let { return it }
        }
        return null
    }

    private fun isNextCommand(normalized: String): Boolean {
        if (normalized in setOf(
                "next", "next step", "next one", "continue", "move on", "forward",
                "advance", "advance step", "go to next step", "continue to next step",
            )
        ) {
            return true
        }
        return normalized.startsWith("next step") || normalized == "next please"
    }

    private fun isTemperatureQuery(normalized: String): Boolean {
        return normalized.contains("temperature") ||
            normalized == "temp" ||
            normalized.contains("what temp") ||
            normalized.contains("how hot")
    }

    private fun parseUnitCommand(normalized: String): IngredientUnitSystem? {
        val mentionsMetric = normalized.contains("metric") ||
            normalized.contains("gram") ||
            normalized.contains("celsius") ||
            normalized.contains("kilogram") ||
            normalized.contains("milliliter") ||
            normalized == "ml"
        val mentionsUs = normalized.contains("us customary") ||
            normalized.contains("customary") ||
            normalized.contains("imperial") ||
            normalized.contains("fahrenheit") ||
            normalized.contains("cups") ||
            normalized.contains("ounces") ||
            normalized.contains("tablespoons") ||
            normalized.contains("teaspoons")
        val isConversionPhrase = normalized.contains("convert") ||
            normalized.contains("switch") ||
            normalized.contains("change") ||
            normalized.startsWith("use ") ||
            normalized == "metric" ||
            normalized == "imperial" ||
            normalized == "us customary" ||
            normalized == "cups" ||
            normalized == "grams" ||
            normalized.contains(" to ")
        if (!isConversionPhrase) return null
        if (mentionsMetric && !mentionsUs) return IngredientUnitSystem.METRIC
        if (mentionsUs && !mentionsMetric) return IngredientUnitSystem.US_CUSTOMARY
        return when (normalized) {
            "metric" -> IngredientUnitSystem.METRIC
            "imperial", "us customary" -> IngredientUnitSystem.US_CUSTOMARY
            else -> null
        }
    }

    private fun parseServingsCommand(normalized: String): Int? {
        val hasServingKeyword = normalized.contains("serving") ||
            normalized.contains("serves") ||
            normalized.contains("scale to") ||
            normalized.contains("scale it to") ||
            normalized.contains("people") ||
            normalized.contains("portions") ||
            normalized.contains("make it for") ||
            normalized.contains("make for")
        if (!hasServingKeyword) return null
        val patterns = listOf(
            Regex("(?:scale(?: it)? to|servings?|serves|makes?|for)\\s+(\\d+|$NUMBER_TOKEN_PATTERN)"),
            Regex("(\\d+|$NUMBER_TOKEN_PATTERN)\\s+(?:servings?|people|portions?)"),
        )
        for (pattern in patterns) {
            val match = pattern.find(normalized) ?: continue
            val value = parseNumberToken(match.groupValues[1])
            if (value != null) return value
        }
        return null
    }

    private fun parseStartRecipeCommand(normalized: String): RecipeStartRequest? {
        START_RECIPE_REGEX.find(normalized)?.let { match ->
            val query = match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            return RecipeStartRequest(query)
        }
        START_RECIPE_REVERSE_REGEX.find(normalized)?.let { match ->
            val query = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
            if (query != null) return RecipeStartRequest(query)
        }
        return null
    }

    private fun findNextUncheckedPosition(
        steps: List<RecipeStep>,
        checked: Set<Int>,
        fromPosition: Int,
    ): Int? {
        if (steps.isEmpty()) return null
        for (offset in 1..steps.size) {
            val position = (fromPosition + offset) % steps.size
            val candidate = steps[position]
            if (candidate.checkable && candidate.index !in checked) return position
        }
        return null
    }

    private fun deriveState(state: RecipeCompanionState): RecipeCompanionState {
        val recipe = state.recipe
        val steps = recipe.steps
        val validIndices = steps.map { it.index }.toSet()
        val checked = state.checkedStepIndices.filter { it in validIndices }.toSet()
        val currentIndex = if (steps.isEmpty()) 0 else state.currentStepIndex.coerceIn(0, steps.lastIndex)
        val clampedServings = state.servings.coerceIn(1, RECIPE_MAX_SERVINGS)
        val scaled = recipe.ingredients.map { ingredient ->
            RecipeDisplayFormatter.scaleIngredient(
                ingredient = ingredient,
                baseServings = recipe.servings,
                targetServings = clampedServings,
                system = state.unitSystem,
            )
        }
        val completed = steps.isNotEmpty() && steps.all { !it.checkable || it.index in checked }
        return state.copy(
            baseServings = recipe.servings,
            servings = clampedServings,
            steps = steps,
            currentStepIndex = currentIndex,
            currentStep = if (steps.isEmpty()) null else steps[currentIndex],
            checkedStepIndices = checked,
            scaledIngredients = scaled,
            completed = completed,
        )
    }

    private fun normalizeCatalog(recipes: List<SpatialRecipe>): List<SpatialRecipe> {
        val byId = LinkedHashMap<String, SpatialRecipe>()
        for (raw in recipes) {
            val normalized = raw.normalized()
            byId[normalized.id.lowercase(Locale.US)] = normalized
        }
        return byId.values.toList()
    }

    private enum class TimerControlAction(val intent: RecipeVoiceIntent) {
        PAUSE(RecipeVoiceIntent.PAUSE_TIMER),
        RESUME(RecipeVoiceIntent.RESUME_TIMER),
        DISMISS(RecipeVoiceIntent.DISMISS_TIMER),
    }

    private data class TimerControlRequest(
        val action: TimerControlAction,
        val target: String?,
        val dismissAll: Boolean,
    )

    private data class AddTimeRequest(
        val seconds: Int,
        val target: String?,
    )

    private data class RecipeStartRequest(
        val query: String?,
    )
}
