package com.bloodaura.core.gestures

import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

enum class KeyboardLayer {
    LETTERS,
    SYMBOLS,
}

enum class KeyboardKeyKind {
    CHARACTER,
    SHIFT,
    BACKSPACE,
    SPACE,
    ENTER,
    LAYER_TOGGLE,
    VOICE_DICTATION,
}

enum class KeyInputMethod {
    /** Fingertip pushes through the key's 3D hitbox. */
    POKE,
    /** Subtle thumb-index pinch tap released over a hovered key. */
    PINCH_TAP,
}

enum class HapticPattern {
    LIGHT_TICK,
    MEDIUM_TAP,
    DOUBLE_TICK,
    LONG_PULSE,
    ERROR,
}

enum class AudioCue {
    KEY_CLICK,
    KEY_RELEASE,
    SWIPE_TICK,
    WORD_COMMIT,
    LAYER_SWITCH,
    VOICE_START,
    BACKSPACE,
    ERROR,
}

data class KeyboardFeedback(
    val haptic: HapticPattern,
    val audioCue: AudioCue,
)

/**
 * One key on the curved keyboard surface. Positions/normals are in meters in
 * Aura's head-relative frame (+Z forward, +Y up). The keyboard sits on a
 * cylinder of [AirKeyboardConfig.arcRadiusMeters] facing the viewer.
 */
data class AirKey(
    val id: String,
    val label: String,
    val kind: KeyboardKeyKind,
    val layer: KeyboardLayer,
    val center: Vec3,
    val normal: Vec3,
    val tangent: Vec3,
    val angleRad: Float,
    val widthMeters: Float,
    val heightMeters: Float,
    val row: Int,
    val col: Int,
)

data class AirKeyboardConfig(
    val arcRadiusMeters: Float = 0.42f,
    val arcWidthDeg: Float = 68f,
    val rowSpacingMeters: Float = 0.040f,
    val baseKeyWidthMeters: Float = 0.036f,
    val keyHeightMeters: Float = 0.034f,
    val keyGapMeters: Float = 0.005f,
    /** Keyboard vertical centre; negative places it at low-fatigue lap level. */
    val verticalOffsetMeters: Float = -0.10f,
    /** Maximum distance in front of the curved surface that still counts as hovering. */
    val hoverDepthMeters: Float = 0.085f,
    /** Finger must be within this distance of the surface (or past it) for a poke. */
    val pokeDepthMeters: Float = 0.015f,
    /** How far behind the key surface a finger may travel and still hit. */
    val surfaceToleranceMeters: Float = 0.015f,
    val pinchStartRatio: Float = 0.30f,
    val pinchReleaseRatio: Float = 0.46f,
    /** Maximum pinch duration for a pinch-tap. */
    val pinchTapMaxMillis: Long = 500L,
    /** Suppress a pinch-tap on a key that was just poked. */
    val sameKeyTapSuppressMillis: Long = 180L,
    val swipeMinDistanceMeters: Float = 0.08f,
    val swipeMinKeys: Int = 2,
    val predictionLimit: Int = 5,
    val minPalmScaleMeters: Float = 0.02f,
    val preferredHand: HandSide = HandSide.RIGHT,
    /** Override the built-in swipe dictionary (null uses [SwipeWordPredictor.DEFAULT_WORDS]). */
    val dictionary: List<String>? = null,
)

/**
 * Curved 3D keyboard geometry and hit testing.
 *
 * Hit testing is done in cylindrical coordinates around the keyboard arc:
 * tangential distance is `(theta - key.theta) * radius`, vertical distance is
 * `y - key.center.y`, and radial depth is `radius - sqrt(x^2 + z^2)` (positive
 * in front of the surface, toward the viewer).
 */
class AirKeyboardLayout(
    val config: AirKeyboardConfig = AirKeyboardConfig(),
) {
    private data class KeySpec(
        val id: String,
        val label: String,
        val kind: KeyboardKeyKind,
        val widthMultiplier: Float = 1f,
    )

    val arcWidthRad: Float = Math.toRadians(config.arcWidthDeg.toDouble()).toFloat()

    val keys: List<AirKey> = buildKeys()
    val letterKeys: List<AirKey> = keys.filter { it.layer == KeyboardLayer.LETTERS }
    val symbolKeys: List<AirKey> = keys.filter { it.layer == KeyboardLayer.SYMBOLS }

    private val byLayer: Map<KeyboardLayer, List<AirKey>> = mapOf(
        KeyboardLayer.LETTERS to letterKeys,
        KeyboardLayer.SYMBOLS to symbolKeys,
    )

    fun keysForLayer(layer: KeyboardLayer): List<AirKey> = byLayer[layer] ?: emptyList()

    fun key(id: String, layer: KeyboardLayer = KeyboardLayer.LETTERS): AirKey? =
        keysForLayer(layer).firstOrNull { it.id == id }

    /**
     * Returns the key hit by [point] on [layer]. With [requirePoke] = true the
     * point must be within [AirKeyboardConfig.pokeDepthMeters] of the surface
     * (or up to [AirKeyboardConfig.surfaceToleranceMeters] behind it); with the
     * default hover mode the larger hover depth is allowed for pinch-tap/swipe.
     */
    fun hitTest(
        point: Vec3,
        layer: KeyboardLayer = KeyboardLayer.LETTERS,
        requirePoke: Boolean = false,
    ): AirKey? {
        if (!point.isFinite) return null
        val radius = config.arcRadiusMeters
        val radialDistance = sqrt(point.x * point.x + point.z * point.z)
        if (radialDistance < 1e-4f) return null
        val depth = radius - radialDistance
        if (depth < -config.surfaceToleranceMeters) return null
        val maxDepth = if (requirePoke) config.pokeDepthMeters else config.hoverDepthMeters
        if (depth > maxDepth) return null
        val angle = atan2(point.x, point.z)
        if (abs(angle) > arcWidthRad) return null
        for (key in keysForLayer(layer)) {
            val tangential = (angle - key.angleRad) * radius
            val vertical = point.y - key.center.y
            if (abs(tangential) <= key.widthMeters / 2f &&
                abs(vertical) <= key.heightMeters / 2f
            ) {
                return key
            }
        }
        return null
    }

    private fun buildKeys(): List<AirKey> {
        val result = mutableListOf<AirKey>()
        addLayer(result, KeyboardLayer.LETTERS, letterRows())
        addLayer(result, KeyboardLayer.SYMBOLS, symbolRows())
        return result
    }

    private fun addLayer(
        output: MutableList<AirKey>,
        layer: KeyboardLayer,
        rows: List<List<KeySpec>>,
    ) {
        val radius = config.arcRadiusMeters
        val rowCount = rows.size
        for ((rowIndex, specs) in rows.withIndex()) {
            val widths = specs.map { config.baseKeyWidthMeters * it.widthMultiplier }
            val gaps = config.keyGapMeters * (specs.size - 1).coerceAtLeast(0)
            val totalLength = widths.sum() + gaps
            val totalAngle = totalLength / radius
            var cursor = -totalAngle / 2f
            val rowY = config.verticalOffsetMeters +
                ((rowCount - 1) / 2f - rowIndex) * config.rowSpacingMeters
            val gapAngle = config.keyGapMeters / radius
            for ((colIndex, spec) in specs.withIndex()) {
                val width = widths[colIndex]
                val angleWidth = width / radius
                val keyAngle = cursor + angleWidth / 2f
                cursor += angleWidth + gapAngle
                val sinA = sin(keyAngle)
                val cosA = cos(keyAngle)
                output += AirKey(
                    id = spec.id,
                    label = spec.label,
                    kind = spec.kind,
                    layer = layer,
                    center = Vec3(radius * sinA, rowY, radius * cosA),
                    normal = Vec3(-sinA, 0f, -cosA),
                    tangent = Vec3(cosA, 0f, -sinA),
                    angleRad = keyAngle,
                    widthMeters = width,
                    heightMeters = config.keyHeightMeters,
                    row = rowIndex,
                    col = colIndex,
                )
            }
        }
    }

    private fun letterRows(): List<List<KeySpec>> = listOf(
        "QWERTYUIOP".map { ch -> KeySpec(ch.toString(), ch.toString(), KeyboardKeyKind.CHARACTER) },
        "ASDFGHJKL".map { ch -> KeySpec(ch.toString(), ch.toString(), KeyboardKeyKind.CHARACTER) },
        buildList {
            add(KeySpec("SHIFT", "SHIFT", KeyboardKeyKind.SHIFT, 1.4f))
            for (ch in "ZXCVBNM") {
                add(KeySpec(ch.toString(), ch.toString(), KeyboardKeyKind.CHARACTER))
            }
            add(KeySpec("BACKSPACE", "DEL", KeyboardKeyKind.BACKSPACE, 1.5f))
        },
        listOf(
            KeySpec("LAYER", "?123", KeyboardKeyKind.LAYER_TOGGLE, 1.4f),
            KeySpec("SPACE", "SPACE", KeyboardKeyKind.SPACE, 3.6f),
            KeySpec("ENTER", "ENTER", KeyboardKeyKind.ENTER, 1.4f),
            KeySpec("VOICE", "VOICE", KeyboardKeyKind.VOICE_DICTATION, 1.6f),
        ),
    )

    private fun symbolRows(): List<List<KeySpec>> = listOf(
        "1234567890".map { ch -> KeySpec(ch.toString(), ch.toString(), KeyboardKeyKind.CHARACTER) },
        listOf("-", "/", ":", ";", "(", ")", "$", "&", "@", "%").map { label ->
            KeySpec(label, label, KeyboardKeyKind.CHARACTER)
        },
        buildList {
            add(KeySpec("SHIFT", "SHIFT", KeyboardKeyKind.SHIFT, 1.4f))
            for (label in listOf(",", ".", "?", "!", "'", "~")) {
                add(KeySpec(label, label, KeyboardKeyKind.CHARACTER))
            }
            add(KeySpec("BACKSPACE", "DEL", KeyboardKeyKind.BACKSPACE, 1.5f))
        },
        listOf(
            KeySpec("LAYER", "ABC", KeyboardKeyKind.LAYER_TOGGLE, 1.4f),
            KeySpec("SPACE", "SPACE", KeyboardKeyKind.SPACE, 3.6f),
            KeySpec("ENTER", "ENTER", KeyboardKeyKind.ENTER, 1.4f),
            KeySpec("VOICE", "VOICE", KeyboardKeyKind.VOICE_DICTATION, 1.6f),
        ),
    )
}

/**
 * Lightweight swipe-path word predictor. It uses a compact built-in dictionary
 * and scores words by first/last key anchors plus ordered subsequence matching,
 * which handles the way a swipe path collapses repeated letters
 * (e.g. H→E→L→O matches "hello").
 */
class SwipeWordPredictor(
    dictionary: Collection<String> = DEFAULT_WORDS,
) {
    private data class ScoredWord(val word: String, val score: Int, val order: Int)

    private val words: List<String> = dictionary
        .map { word -> word.lowercase().filter { it in 'a'..'z' } }
        .filter { it.length >= 2 }
        .distinct()
    private val order: Map<String, Int> = words.withIndex().associate { it.value to it.index }

    fun predict(pathKeyIds: List<String>, limit: Int = 5): List<String> {
        if (limit <= 0) return emptyList()
        val letters = pathKeyIds.mapNotNull { id ->
            id.lowercase().firstOrNull { it in 'a'..'z' }
        }
        if (letters.isEmpty()) return emptyList()
        val collapsed = mutableListOf<Char>()
        for (ch in letters) {
            if (collapsed.lastOrNull() != ch) collapsed += ch
        }
        val strict = words.mapNotNull { word -> score(word, collapsed, requireLast = true) }
        val ranked = if (strict.isNotEmpty()) {
            strict
        } else {
            words.mapNotNull { word -> score(word, collapsed, requireLast = false) }
        }
        return ranked
            .sortedWith(compareByDescending<ScoredWord> { it.score }.thenBy { it.order })
            .take(limit)
            .map { it.word }
    }

    private fun score(word: String, path: List<Char>, requireLast: Boolean): ScoredWord? {
        if (word.first() != path.first()) return null
        if (requireLast && word.last() != path.last()) return null

        var cursor = 0
        var matched = 0
        for (ch in path) {
            val index = word.indexOf(ch, cursor)
            if (index >= 0) {
                matched++
                cursor = index + 1
            }
        }
        val minMatch = max(1, (path.size + 1) / 2)
        if (matched < minMatch) return null

        val pathString = path.joinToString("")
        var score = 0
        if (requireLast) score += 20
        score += if (matched == path.size) 40 else matched * 6
        if (word.last() == path.last()) score += 30
        if (word == pathString) score += 100
        if (word.startsWith(pathString)) score += 45
        if (word.length == path.size) score += 12
        score -= abs(word.length - path.size) * 2
        return ScoredWord(word, score, order[word] ?: Int.MAX_VALUE)
    }

    companion object {
        val DEFAULT_WORDS: List<String> = listOf(
            "the", "and", "you", "that", "with", "have", "this", "from", "they", "know",
            "want", "good", "time", "look", "more", "word", "work", "help", "open", "close",
            "play", "pause", "next", "back", "home", "select", "search", "space", "enter",
            "shift", "hello", "world", "blood", "aura", "swipe", "keyboard", "voice", "gaze",
            "pinch", "spatial", "window", "panel", "cinema", "browser", "message", "please",
            "thanks", "quick", "brown", "fox", "jumps", "over", "lazy", "dog", "bright",
            "dim", "music", "video", "photo", "start", "stop", "send", "call", "text", "what",
            "when", "where", "which", "there", "here", "your", "about", "would", "could",
            "should", "still", "just", "like", "make", "take", "give", "find", "keep", "need",
            "feel", "turn", "move", "show", "hide", "read", "write", "speak", "listen", "sound",
            "light", "night", "today", "tomorrow", "morning", "evening", "system", "device",
            "screen", "target", "button", "window", "cursor", "motion", "filter", "smooth",
            "select", "commit", "delete", "return", "escape", "tab", "layer", "symbol",
        ).distinct()
    }
}

sealed interface AirKeyboardEvent {
    val timestampMillis: Long
    val feedback: KeyboardFeedback?

    data class KeyHovered(
        override val timestampMillis: Long,
        val key: AirKey,
        override val feedback: KeyboardFeedback? = null,
    ) : AirKeyboardEvent

    data class KeyEntered(
        override val timestampMillis: Long,
        val key: AirKey,
        val method: KeyInputMethod,
        val insertedText: String,
        val resultingText: String,
        override val feedback: KeyboardFeedback?,
    ) : AirKeyboardEvent

    data class SwipeCompleted(
        override val timestampMillis: Long,
        val keys: List<AirKey>,
        val predictions: List<String>,
        val committedWord: String?,
        val insertedText: String,
        override val feedback: KeyboardFeedback?,
    ) : AirKeyboardEvent

    data class VoiceDictationRequested(
        override val timestampMillis: Long,
        val key: AirKey,
        val hand: HandSide,
        override val feedback: KeyboardFeedback?,
    ) : AirKeyboardEvent
}

data class AirKeyboardState(
    val layer: KeyboardLayer = KeyboardLayer.LETTERS,
    val shiftActive: Boolean = false,
    val text: String = "",
    val hoveredKeyId: String? = null,
    val pointerInsideKeyboard: Boolean = false,
    val pinching: Boolean = false,
    val swipeActive: Boolean = false,
    val swipePathIds: List<String> = emptyList(),
    val swipePredictions: List<String> = emptyList(),
    val lastCommittedWord: String? = null,
)

/**
 * Interactive curved 3D air keyboard controller.
 *
 * Input vocabulary:
 *  - **Fingertip poke**: index tip enters the key's poke depth band → key entry
 *    immediately ([KeyInputMethod.POKE]).
 *  - **Pinch-tap**: thumb-index pinch starts over a key, releases without
 *    traversing the keyboard → key entry on release ([KeyInputMethod.PINCH_TAP]).
 *  - **Swipe**: pinch held while the index tip glides across keys → word
 *    prediction preview live, top candidate committed on release.
 *  - **Voice handoff**: the VOICE key emits [AirKeyboardEvent.VoiceDictationRequested].
 *
 * Every semantic event carries the haptic/audio [KeyboardFeedback] pulse the
 * app should play.
 */
class SpatialAirKeyboard(
    val config: AirKeyboardConfig = AirKeyboardConfig(),
    private val predictor: SwipeWordPredictor =
        SwipeWordPredictor(config.dictionary ?: SwipeWordPredictor.DEFAULT_WORDS),
) {
    val layout: AirKeyboardLayout = AirKeyboardLayout(config)

    private val _state = MutableStateFlow(AirKeyboardState())
    val state: StateFlow<AirKeyboardState> = _state

    private var pinchActive: Boolean = false
    private var pinchStartMs: Long = 0L
    private var pinchStartKey: AirKey? = null
    private var pinchSuppressed: Boolean = false
    private var pinchPathDistance: Float = 0f
    private var pinchLastPointer: Vec3? = null
    private val pinchPathPoints = mutableListOf<Vec3>()
    private val pinchKeys = mutableListOf<AirKey>()

    private var heldPokeKeyId: String? = null
    private var lastPokeKeyId: String? = null
    private var lastPokeAtMs: Long = Long.MIN_VALUE / 4

    fun reset() {
        pinchActive = false
        pinchStartKey = null
        pinchSuppressed = false
        pinchPathDistance = 0f
        pinchLastPointer = null
        pinchPathPoints.clear()
        pinchKeys.clear()
        heldPokeKeyId = null
        lastPokeKeyId = null
        lastPokeAtMs = Long.MIN_VALUE / 4
        _state.value = AirKeyboardState()
    }

    fun onHandFrame(frame: HandFrame, hand: HandSide? = null): List<AirKeyboardEvent> =
        process(frame, hand)

    /** Feeds a hand frame and returns every keyboard event produced this frame. */
    fun process(frame: HandFrame, hand: HandSide? = null): List<AirKeyboardEvent> {
        val t = frame.timestampMillis
        val events = mutableListOf<AirKeyboardEvent>()
        val snapshot = selectHand(frame, hand)
        if (snapshot == null) {
            cancelPinch()
            publishState(t, events, pointer = null, pointerInside = false)
            return events
        }
        val wrist = snapshot[HandJointType.WRIST]
        val thumbTip = snapshot[HandJointType.THUMB_TIP]
        val indexTip = snapshot[HandJointType.INDEX_TIP]
        if (wrist == null || thumbTip == null || indexTip == null) {
            cancelPinch()
            publishState(t, events, pointer = null, pointerInside = false)
            return events
        }
        val anchor = snapshot[HandJointType.MIDDLE_PROXIMAL]
            ?: snapshot[HandJointType.INDEX_PROXIMAL]
            ?: snapshot[HandJointType.PALM]
            ?: wrist
        val palmScale = max(wrist.distanceTo(anchor), config.minPalmScaleMeters)
        val pinchRatio = thumbTip.distanceTo(indexTip) / palmScale
        val pointer = indexTip
        val layer = _state.value.layer

        val wasPinching = pinchActive
        if (!pinchActive) {
            if (pinchRatio <= config.pinchStartRatio) {
                val hovered = layout.hitTest(pointer, layer, requirePoke = false)
                startPinch(hovered, pointer, t)
            }
        } else {
            val hovered = layout.hitTest(pointer, layer, requirePoke = false)
            trackPinch(pointer, hovered)
            if (pinchRatio >= config.pinchReleaseRatio) {
                finalizePinch(pointer, hovered, t, snapshot.side, events)
            }
        }

        val suppressPoke = wasPinching || pinchActive
        if (suppressPoke) {
            val hoverAfterPinch = layout.hitTest(pointer, _state.value.layer, requirePoke = false)
            heldPokeKeyId = hoverAfterPinch?.id
        } else {
            val hoverKey = layout.hitTest(pointer, _state.value.layer, requirePoke = false)
            if (hoverKey == null) {
                heldPokeKeyId = null
            } else if (heldPokeKeyId != hoverKey.id) {
                val pokeKey = layout.hitTest(pointer, _state.value.layer, requirePoke = true)
                if (pokeKey != null && pokeKey.id == hoverKey.id) {
                    heldPokeKeyId = pokeKey.id
                    lastPokeKeyId = pokeKey.id
                    lastPokeAtMs = t
                    events += enterKey(pokeKey, KeyInputMethod.POKE, t, snapshot.side)
                }
            }
        }

        val finalPointerInside = layout.hitTest(pointer, _state.value.layer, requirePoke = false) != null
        publishState(t, events, pointer = pointer, pointerInside = finalPointerInside)
        return events
    }

    private fun startPinch(hovered: AirKey?, pointer: Vec3, t: Long) {
        pinchActive = true
        pinchStartMs = t
        pinchStartKey = hovered
        pinchSuppressed = hovered != null &&
            hovered.id == lastPokeKeyId &&
            t - lastPokeAtMs <= config.sameKeyTapSuppressMillis
        pinchPathDistance = 0f
        pinchLastPointer = pointer
        pinchPathPoints.clear()
        pinchPathPoints += pointer
        pinchKeys.clear()
        if (hovered != null) pinchKeys += hovered
    }

    private fun trackPinch(pointer: Vec3, hovered: AirKey?) {
        val last = pinchLastPointer
        if (last != null) {
            val step = pointer.distanceTo(last)
            if (step.isFinite()) pinchPathDistance += step
        }
        pinchLastPointer = pointer
        pinchPathPoints += pointer
        if (hovered != null) {
            val previous = pinchKeys.lastOrNull()
            if (previous == null || previous.id != hovered.id || previous.layer != hovered.layer) {
                pinchKeys += hovered
            }
        }
    }

    private fun finalizePinch(
        pointer: Vec3,
        hovered: AirKey?,
        t: Long,
        hand: HandSide,
        events: MutableList<AirKeyboardEvent>,
    ) {
        val letterKeys = pinchKeys.filter {
            it.kind == KeyboardKeyKind.CHARACTER &&
                it.label.firstOrNull()?.isLetter() == true
        }
        val distinctLetters = letterKeys.map { it.id.lowercase() }.distinct()
        val isSwipe = distinctLetters.size >= config.swipeMinKeys &&
            pinchPathDistance >= config.swipeMinDistanceMeters
        if (isSwipe) {
            val predictions = predictor.predict(
                pathKeyIds = letterKeys.map { it.label },
                limit = config.predictionLimit,
            )
            val committed = predictions.firstOrNull()
            val feedback: KeyboardFeedback
            val insertedText: String
            if (committed != null) {
                insertedText = "$committed "
                val newText = _state.value.text + insertedText
                feedback = KeyboardFeedback(HapticPattern.DOUBLE_TICK, AudioCue.WORD_COMMIT)
                _state.value = _state.value.copy(
                    text = newText,
                    lastCommittedWord = committed,
                )
            } else {
                insertedText = ""
                feedback = KeyboardFeedback(HapticPattern.ERROR, AudioCue.ERROR)
            }
            events += AirKeyboardEvent.SwipeCompleted(
                timestampMillis = t,
                keys = pinchKeys.toList(),
                predictions = predictions,
                committedWord = committed,
                insertedText = insertedText,
                feedback = feedback,
            )
        } else {
            val startKey = pinchStartKey
            val duration = t - pinchStartMs
            if (startKey != null && !pinchSuppressed && duration <= config.pinchTapMaxMillis) {
                events += enterKey(startKey, KeyInputMethod.PINCH_TAP, t, hand)
            }
        }
        clearPinch()
    }

    private fun clearPinch() {
        pinchActive = false
        pinchStartKey = null
        pinchSuppressed = false
        pinchPathDistance = 0f
        pinchLastPointer = null
        pinchPathPoints.clear()
        pinchKeys.clear()
    }

    private fun cancelPinch() {
        clearPinch()
        heldPokeKeyId = null
    }

    private fun enterKey(
        key: AirKey,
        method: KeyInputMethod,
        timestampMillis: Long,
        hand: HandSide,
    ): AirKeyboardEvent {
        val current = _state.value
        var layer = current.layer
        var shift = current.shiftActive
        var text = current.text
        var inserted = ""

        if (key.kind == KeyboardKeyKind.VOICE_DICTATION) {
            val feedback = KeyboardFeedback(HapticPattern.LONG_PULSE, AudioCue.VOICE_START)
            return AirKeyboardEvent.VoiceDictationRequested(
                timestampMillis = timestampMillis,
                key = key,
                hand = hand,
                feedback = feedback,
            )
        }

        val feedback: KeyboardFeedback = when (key.kind) {
            KeyboardKeyKind.CHARACTER -> {
                val isLetter = key.label.firstOrNull()?.isLetter() == true
                val useUpper = layer == KeyboardLayer.LETTERS && shift && isLetter
                inserted = when {
                    useUpper -> key.label.uppercase()
                    layer == KeyboardLayer.LETTERS && isLetter -> key.label.lowercase()
                    else -> key.label
                }
                text += inserted
                if (useUpper) shift = false
                KeyboardFeedback(HapticPattern.LIGHT_TICK, AudioCue.KEY_CLICK)
            }
            KeyboardKeyKind.SHIFT -> {
                shift = !shift
                KeyboardFeedback(HapticPattern.MEDIUM_TAP, AudioCue.KEY_CLICK)
            }
            KeyboardKeyKind.BACKSPACE -> {
                if (text.isNotEmpty()) text = text.dropLast(1)
                KeyboardFeedback(HapticPattern.LIGHT_TICK, AudioCue.BACKSPACE)
            }
            KeyboardKeyKind.SPACE -> {
                inserted = " "
                text += inserted
                KeyboardFeedback(HapticPattern.LIGHT_TICK, AudioCue.KEY_CLICK)
            }
            KeyboardKeyKind.ENTER -> {
                inserted = "\n"
                text += inserted
                KeyboardFeedback(HapticPattern.MEDIUM_TAP, AudioCue.KEY_CLICK)
            }
            KeyboardKeyKind.LAYER_TOGGLE -> {
                layer = if (layer == KeyboardLayer.LETTERS) KeyboardLayer.SYMBOLS else KeyboardLayer.LETTERS
                shift = false
                KeyboardFeedback(HapticPattern.LIGHT_TICK, AudioCue.LAYER_SWITCH)
            }
            KeyboardKeyKind.VOICE_DICTATION -> {
                // Handled above.
                KeyboardFeedback(HapticPattern.LONG_PULSE, AudioCue.VOICE_START)
            }
        }

        _state.value = _state.value.copy(
            layer = layer,
            shiftActive = shift,
            text = text,
        )
        return AirKeyboardEvent.KeyEntered(
            timestampMillis = timestampMillis,
            key = key,
            method = method,
            insertedText = inserted,
            resultingText = text,
            feedback = feedback,
        )
    }

    private fun publishState(
        timestampMillis: Long,
        events: MutableList<AirKeyboardEvent>,
        pointer: Vec3?,
        pointerInside: Boolean,
    ) {
        val current = _state.value
        val hovered = if (pointer != null) {
            layout.hitTest(pointer, current.layer, requirePoke = false)
        } else {
            null
        }
        val previousHovered = current.hoveredKeyId
        val swipeIds = if (pinchActive) pinchKeys.map { it.id } else emptyList()
        val predictions = if (pinchActive) {
            predictor.predict(
                pathKeyIds = pinchKeys
                    .filter { it.kind == KeyboardKeyKind.CHARACTER }
                    .map { it.label },
                limit = config.predictionLimit,
            )
        } else {
            emptyList()
        }
        _state.value = current.copy(
            hoveredKeyId = hovered?.id,
            pointerInsideKeyboard = pointerInside,
            pinching = pinchActive,
            swipeActive = pinchActive,
            swipePathIds = swipeIds,
            swipePredictions = predictions,
        )
        if (hovered != null && hovered.id != previousHovered) {
            events += AirKeyboardEvent.KeyHovered(
                timestampMillis = timestampMillis,
                key = hovered,
            )
        }
    }

    private fun selectHand(frame: HandFrame, requested: HandSide?): HandSnapshot? {
        val preferred = requested ?: config.preferredHand
        return frame.hand(preferred) ?: frame.hands.firstOrNull { it.isValid }
    }
}
