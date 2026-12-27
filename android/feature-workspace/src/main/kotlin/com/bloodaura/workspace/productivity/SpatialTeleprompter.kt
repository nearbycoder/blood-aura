package com.bloodaura.workspace.productivity

import com.bloodaura.core.hardware.ElectrochromicDimmerController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

// ── Script / cue models ──────────────────────────────────────────────────────

/** Recognized speaker-script cue tags. */
enum class PrompterCueType {
    /** Explicit `[SLIDE 1: Intro]` (or `[SLIDE 2]`) boundary. */
    SLIDE,

    /** Automatic `[NEXT_SLIDE]` boundary. */
    NEXT_SLIDE,

    /** `[PAUSE 2s]` / `[PAUSE 500ms]` hold. */
    PAUSE,

    /** `[EMPHASIS]` start; active until `[/EMPHASIS]` or end of line. */
    EMPHASIS,

    /** `[/EMPHASIS]` end tag. */
    EMPHASIS_END,
}

/**
 * A parsed stage/speaker cue.
 *
 * @property slideNumber resolved slide number for [PrompterCueType.SLIDE] and
 * [PrompterCueType.NEXT_SLIDE] cues.
 * @property slideTitle explicit slide title, or `null` when none was supplied.
 * @property pauseSeconds resolved duration for [PrompterCueType.PAUSE] cues.
 * @property raw original tag contents without the surrounding brackets.
 */
data class PrompterCue(
    val type: PrompterCueType,
    val slideNumber: Int? = null,
    val slideTitle: String? = null,
    val pauseSeconds: Double = 0.0,
    val raw: String = "",
)

/** Kind of entry in the ordered [PrompterScript.tokens] stream. */
enum class PrompterTokenKind { WORD, CUE }

/**
 * One ordered entry in a parsed teleprompter stream: either a spoken word or
 * an inline cue. Cue tokens have zero or (for pauses) hold duration; word
 * tokens carry their parsed [wordIndex] and emphasis flag.
 */
data class PrompterToken(
    val kind: PrompterTokenKind,
    val text: String = "",
    val wordIndex: Int? = null,
    val cue: PrompterCue? = null,
    val emphasized: Boolean = false,
    val slideIndex: Int = 0,
    val estimatedStartSec: Double = 0.0,
    val estimatedEndSec: Double = 0.0,
) {
    val isWord: Boolean get() = kind == PrompterTokenKind.WORD
    val isCue: Boolean get() = kind == PrompterTokenKind.CUE
}

/** A spoken word with timing estimates derived from the parser WPM. */
data class PrompterWord(
    val index: Int,
    val text: String,
    val emphasized: Boolean = false,
    val slideIndex: Int = 0,
    val estimatedStartSec: Double = 0.0,
    val estimatedEndSec: Double = 0.0,
) {
    val durationSec: Double get() = (estimatedEndSec - estimatedStartSec).coerceAtLeast(0.0)
}

/** A slide/section spanning a contiguous range of words. */
data class PrompterSlide(
    val index: Int,
    val number: Int,
    val title: String = "",
    val startWordIndex: Int,
    val endWordIndexExclusive: Int,
) {
    val wordCount: Int get() = (endWordIndexExclusive - startWordIndex).coerceAtLeast(0)

    /** Short HUD banner, e.g. `Slide 1: Intro` or `Slide 2`. */
    val banner: String
        get() = if (title.isBlank()) "Slide $number" else "Slide $number: $title"
}

/** A pause hold that occurs before [beforeWordIndex] (may equal word count at the end). */
data class PrompterPause(
    val beforeWordIndex: Int,
    val seconds: Double,
)

/**
 * Immutable parsed teleprompter script.
 *
 * [tokens] preserves the exact interleaving of words and cues; [words], [cues],
 * [slides] and [pausePoints] are derived views for pacing and navigation.
 */
data class PrompterScript(
    val raw: String = "",
    val tokens: List<PrompterToken> = emptyList(),
    val words: List<PrompterWord> = emptyList(),
    val cues: List<PrompterCue> = emptyList(),
    val slides: List<PrompterSlide> = emptyList(),
    val pausePoints: List<PrompterPause> = emptyList(),
    val wpm: Int = TeleprompterScriptParser.DEFAULT_WPM,
    val estimatedDurationSec: Double = 0.0,
) {
    val wordCount: Int get() = words.size
    val cueCount: Int get() = cues.size
    val wordTexts: List<String> get() = words.map { it.text }
    val totalPauseSec: Double get() = pausePoints.sumOf { it.seconds }
    val speakingDurationSec: Double get() = wordCount * 60.0 / wpm.coerceAtLeast(1)

    /** Estimated total runtime at [wpm] including all parsed pause holds. */
    fun estimatedDurationSecAt(wpm: Int = this.wpm): Double {
        val safeWpm = wpm.coerceIn(SpatialTeleprompter.MIN_WPM, SpatialTeleprompter.MAX_WPM)
        return wordCount * 60.0 / safeWpm + totalPauseSec
    }

    /** Sum of pause durations attached at or before [wordIndex]. */
    fun pauseSecondsBeforeOrAt(wordIndex: Int): Double =
        pausePoints.filter { it.beforeWordIndex <= wordIndex }.sumOf { it.seconds }

    /** Slide containing [wordIndex], or `-1` when the script has no slides. */
    fun slideIndexForWord(wordIndex: Int): Int {
        if (slides.isEmpty()) return -1
        val index = slides.indexOfLast { it.startWordIndex <= wordIndex }
        return if (index >= 0) index else 0
    }

    fun slideAt(index: Int): PrompterSlide? = slides.getOrNull(index)
}

// ── Script parser ────────────────────────────────────────────────────────────

/**
 * Parses speaker scripts with inline production cues into ordered tokens,
 * slides, pause points, exact word counts and speaking-time estimates.
 *
 * Supported tags:
 *  - `[SLIDE 1: Intro]` / `[SLIDE 2]`
 *  - `[NEXT_SLIDE]`
 *  - `[PAUSE 2s]` / `[PAUSE 500ms]` / `[PAUSE 2]` / `[PAUSE]` (1s)
 *  - `[EMPHASIS]...[/EMPHASIS]` (also auto-cleared at end of line)
 *
 * Unknown bracketed stage directions are ignored and never count as words.
 */
object TeleprompterScriptParser {
    const val DEFAULT_WPM: Int = 145
    const val MAX_PAUSE_SEC: Double = 600.0

    private val CUE_REGEX = Regex("""\[([^\[\]\n]+)\]""")
    private val SLIDE_REGEX =
        Regex("""^SLIDE(?:\s*(\d+))?(?:\s*:\s*(.*))?$""", RegexOption.IGNORE_CASE)
    private val NEXT_SLIDE_REGEX =
        Regex("""^NEXT[_\s]+SLIDE$""", RegexOption.IGNORE_CASE)
    private val PAUSE_REGEX =
        Regex(
            """^PAUSE(?:\s+([0-9]+(?:\.[0-9]+)?)\s*(ms|s|sec|secs|second|seconds)?)?$""",
            RegexOption.IGNORE_CASE,
        )
    private val WHITESPACE_REGEX = Regex("""\s+""")

    private data class SlideBuilder(
        val index: Int,
        val number: Int,
        val title: String,
        val startWordIndex: Int,
        var endWordIndexExclusive: Int,
    )

    /**
     * Parses [script] at [wpm] (clamped to `80..240`). Estimated word timings
     * walk the token stream in order and include pause holds.
     */
    fun parse(script: String, wpm: Int = DEFAULT_WPM): PrompterScript {
        val safeWpm = wpm.coerceIn(SpatialTeleprompter.MIN_WPM, SpatialTeleprompter.MAX_WPM)
        val secPerWord = 60.0 / safeWpm

        val tokens = mutableListOf<PrompterToken>()
        val words = mutableListOf<PrompterWord>()
        val cues = mutableListOf<PrompterCue>()
        val pausePoints = mutableListOf<PrompterPause>()
        val slideBuilders = mutableListOf<SlideBuilder>()

        var currentTime = 0.0
        var emphasisActive = false

        fun activeSlideIndex(): Int = (slideBuilders.size - 1).coerceAtLeast(0)

        fun ensureImplicitSlide() {
            if (slideBuilders.isEmpty()) {
                slideBuilders += SlideBuilder(
                    index = 0,
                    number = 1,
                    title = "Opening",
                    startWordIndex = 0,
                    endWordIndexExclusive = 0,
                )
            }
        }

        fun startSlide(number: Int, title: String): Int {
            if (slideBuilders.isNotEmpty()) {
                slideBuilders[slideBuilders.lastIndex].endWordIndexExclusive = words.size
            }
            val index = slideBuilders.size
            slideBuilders += SlideBuilder(
                index = index,
                number = number,
                title = title,
                startWordIndex = words.size,
                endWordIndexExclusive = words.size,
            )
            return index
        }

        fun emitWord(rawWord: String) {
            if (rawWord.isEmpty() || rawWord.none { it.isLetterOrDigit() }) return
            ensureImplicitSlide()
            val slideIndex = slideBuilders.lastIndex
            val wordIndex = words.size
            val start = currentTime
            val end = start + secPerWord
            val emphasized = emphasisActive
            words += PrompterWord(
                index = wordIndex,
                text = rawWord,
                emphasized = emphasized,
                slideIndex = slideIndex,
                estimatedStartSec = start,
                estimatedEndSec = end,
            )
            tokens += PrompterToken(
                kind = PrompterTokenKind.WORD,
                text = rawWord,
                wordIndex = wordIndex,
                emphasized = emphasized,
                slideIndex = slideIndex,
                estimatedStartSec = start,
                estimatedEndSec = end,
            )
            slideBuilders[slideIndex].endWordIndexExclusive = words.size
            currentTime = end
        }

        fun emitCue(
            cue: PrompterCue,
            startSec: Double,
            endSec: Double,
            slideIndex: Int,
        ) {
            cues += cue
            tokens += PrompterToken(
                kind = PrompterTokenKind.CUE,
                text = cue.raw,
                cue = cue,
                slideIndex = slideIndex,
                estimatedStartSec = startSec,
                estimatedEndSec = endSec,
            )
        }

        fun processTextChunk(chunk: String) {
            if (chunk.isEmpty()) return
            val lines = chunk.split('\n')
            for ((lineIndex, rawLine) in lines.withIndex()) {
                val line = rawLine.trimEnd('\r')
                if (line.isNotBlank()) {
                    for (piece in line.split(WHITESPACE_REGEX)) {
                        if (piece.isNotEmpty()) emitWord(piece)
                    }
                }
                // An unmatched [EMPHASIS] only carries to the end of its line.
                if (lineIndex < lines.lastIndex) emphasisActive = false
            }
        }

        fun handleCue(rawContent: String) {
            val content = rawContent.trim()
            if (content.isEmpty()) return

            if (content.equals("/EMPHASIS", ignoreCase = true)) {
                emphasisActive = false
                emitCue(
                    PrompterCue(type = PrompterCueType.EMPHASIS_END, raw = content),
                    currentTime,
                    currentTime,
                    activeSlideIndex(),
                )
                return
            }
            if (content.equals("EMPHASIS", ignoreCase = true)) {
                emphasisActive = true
                emitCue(
                    PrompterCue(type = PrompterCueType.EMPHASIS, raw = content),
                    currentTime,
                    currentTime,
                    activeSlideIndex(),
                )
                return
            }

            if (NEXT_SLIDE_REGEX.matches(content)) {
                val number = (slideBuilders.lastOrNull()?.number ?: 0) + 1
                val newIndex = startSlide(number, "")
                emitCue(
                    PrompterCue(
                        type = PrompterCueType.NEXT_SLIDE,
                        slideNumber = number,
                        raw = content,
                    ),
                    currentTime,
                    currentTime,
                    newIndex,
                )
                return
            }

            val slideMatch = SLIDE_REGEX.matchEntire(content)
            if (slideMatch != null) {
                val explicitNumber = slideMatch.groupValues[1].toIntOrNull()
                val title = slideMatch.groupValues[2].trim()
                val number = explicitNumber ?: ((slideBuilders.lastOrNull()?.number ?: 0) + 1)
                val newIndex = startSlide(number, title)
                emitCue(
                    PrompterCue(
                        type = PrompterCueType.SLIDE,
                        slideNumber = number,
                        slideTitle = title,
                        raw = content,
                    ),
                    currentTime,
                    currentTime,
                    newIndex,
                )
                return
            }

            val pauseMatch = PAUSE_REGEX.matchEntire(content)
            if (pauseMatch != null) {
                val amount = pauseMatch.groupValues[1].toDoubleOrNull() ?: 1.0
                val unit = pauseMatch.groupValues[2].lowercase(Locale.ROOT)
                val seconds = (if (unit == "ms") amount / 1000.0 else amount)
                    .coerceIn(0.0, MAX_PAUSE_SEC)
                val start = currentTime
                currentTime += seconds
                if (seconds > 0.0) {
                    pausePoints += PrompterPause(
                        beforeWordIndex = words.size,
                        seconds = seconds,
                    )
                }
                emitCue(
                    PrompterCue(
                        type = PrompterCueType.PAUSE,
                        pauseSeconds = seconds,
                        raw = content,
                    ),
                    start,
                    currentTime,
                    activeSlideIndex(),
                )
                return
            }

            // Unknown bracketed tag: drop as an unspoken stage direction.
        }

        var cursor = 0
        for (match in CUE_REGEX.findAll(script)) {
            if (match.range.first > cursor) {
                processTextChunk(script.substring(cursor, match.range.first))
            }
            handleCue(match.groupValues[1])
            cursor = match.range.last + 1
        }
        if (cursor < script.length) {
            processTextChunk(script.substring(cursor))
        }

        if (slideBuilders.isNotEmpty()) {
            val last = slideBuilders.lastIndex
            slideBuilders[last].endWordIndexExclusive = maxOf(
                slideBuilders[last].startWordIndex,
                words.size,
            )
        }

        val slides = slideBuilders.map { builder ->
            PrompterSlide(
                index = builder.index,
                number = builder.number,
                title = builder.title,
                startWordIndex = builder.startWordIndex,
                endWordIndexExclusive = maxOf(
                    builder.startWordIndex,
                    builder.endWordIndexExclusive,
                ),
            )
        }

        return PrompterScript(
            raw = script,
            tokens = tokens,
            words = words,
            cues = cues,
            slides = slides,
            pausePoints = pausePoints,
            wpm = safeWpm,
            estimatedDurationSec = currentTime,
        )
    }

    /** Counts spoken words in [text], ignoring bracketed cue tags. */
    fun countWords(text: String): Int {
        if (text.isEmpty()) return 0
        val withoutCues = CUE_REGEX.replace(text, " ")
        return withoutCues
            .split(WHITESPACE_REGEX)
            .count { piece -> piece.isNotEmpty() && piece.any { it.isLetterOrDigit() } }
    }

    /** Speaking seconds for [wordCount] words at [wpm] (no pauses). */
    fun estimateSpeakingSeconds(
        wordCount: Int,
        wpm: Int = DEFAULT_WPM,
    ): Double {
        val safeWpm = wpm.coerceIn(SpatialTeleprompter.MIN_WPM, SpatialTeleprompter.MAX_WPM)
        return wordCount.coerceAtLeast(0) * 60.0 / safeWpm
    }
}

// ── Runtime models ───────────────────────────────────────────────────────────

/** How the teleprompter advances through the script. */
enum class PacingMode {
    /** Smooth auto-scroll at a constant configured WPM. */
    CONSTANT_WPM,

    /** Follows live speech-to-text alignment with a forward lookahead window. */
    VOICE_FOLLOW,
}

enum class TeleprompterStatus { IDLE, RUNNING, PAUSED, FINISHED }

/** Result of aligning one batch of live STT words in voice-follow mode. */
data class VoiceAlignmentReport(
    val matchedWords: Int = 0,
    val adLibWords: Int = 0,
    val advancedWords: Int = 0,
    val cursor: Int = 0,
    val finished: Boolean = false,
)

/**
 * Observable presenter HUD snapshot.
 *
 * @property paceDeltaSec positive when ahead of target pace, negative when behind.
 * @property paceLabel human-readable delta, e.g. `+12s ahead` / `-8s behind`.
 * @property angularWidthDeg angular width of the narrow eye-contact column.
 * @property eyeContactColumnValid true while the column is `<= 18°`.
 * @property recommendedDimmingLevel always 0 or 1 so the audience can see the
 * presenter's eyes through the additive optics.
 */
data class TeleprompterState(
    val status: TeleprompterStatus = TeleprompterStatus.IDLE,
    val pacingMode: PacingMode = PacingMode.CONSTANT_WPM,
    val wpm: Int = SpatialTeleprompter.DEFAULT_WPM,
    val totalWords: Int = 0,
    val activeWordIndex: Int = 0,
    val wordProgress: Float = 0f,
    val currentWord: String = "",
    val upcomingWords: List<String> = emptyList(),
    val currentWordEmphasized: Boolean = false,
    val currentSlideIndex: Int = 0,
    val currentSlide: PrompterSlide? = null,
    val currentSlideBanner: String = "",
    val slides: List<PrompterSlide> = emptyList(),
    val elapsedSec: Double = 0.0,
    val targetElapsedSec: Double = 0.0,
    val paceDeltaSec: Double = 0.0,
    val paceLabel: String = "On pace",
    val progressFraction: Float = 0f,
    val progressPercent: Int = 0,
    val pauseHoldRemainingSec: Double = 0.0,
    val isHoldingPause: Boolean = false,
    val lastMatchedWord: String? = null,
    val adLibWordCount: Int = 0,
    val matchedWordCount: Int = 0,
    val liveWpm: Double? = null,
    val angularWidthDeg: Float = SpatialTeleprompter.DEFAULT_ANGULAR_WIDTH_DEG,
    val eyeContactColumnValid: Boolean = true,
    val recommendedDimmingLevel: Int = 0,
    val ambientLux: Float? = null,
    val lookaheadWords: Int = SpatialTeleprompter.DEFAULT_LOOKAHEAD_WORDS,
)

// ── Teleprompter engine ──────────────────────────────────────────────────────

/**
 * Spatial teleprompter & invisible speaker-notes HUD engine for XREAL Aura.
 *
 * Designed for clear dimming-0/1 additive optics so the presenter keeps eye
 * contact with the audience or webcam while reading floating notes in a narrow
 * (`<= 18°`) column.
 *
 * - [tick] advances the constant-WPM scroll, honoring `[PAUSE Ns]` holds.
 * - [feedSpokenTranscript] aligns live STT words within a forward lookahead
 *   window in [PacingMode.VOICE_FOLLOW], skipping ahead on fast speech and
 *   pausing on ad-libs.
 * - All operations publish a new [TeleprompterState] to [state].
 */
class SpatialTeleprompter(
    initialScript: String = "",
    initialWpm: Int = DEFAULT_WPM,
    initialPacingMode: PacingMode = PacingMode.CONSTANT_WPM,
    lookaheadWords: Int = DEFAULT_LOOKAHEAD_WORDS,
    angularWidthDeg: Float = DEFAULT_ANGULAR_WIDTH_DEG,
    initialAmbientLux: Float? = null,
) {
    private var wpmValue: Int = initialWpm.coerceIn(MIN_WPM, MAX_WPM)
    private var pacingModeValue: PacingMode = initialPacingMode
    private var lookaheadWordsValue: Int = lookaheadWords.coerceIn(1, 60)
    private var angularWidthValue: Float =
        angularWidthDeg.coerceIn(MIN_ANGULAR_WIDTH_DEG, MAX_ANGULAR_WIDTH_DEG)
    private var ambientLuxValue: Float? =
        if (initialAmbientLux != null && initialAmbientLux.isNaN()) null else initialAmbientLux

    private var scriptValue: PrompterScript =
        TeleprompterScriptParser.parse(initialScript, wpmValue)

    private var statusValue: TeleprompterStatus = TeleprompterStatus.IDLE
    private var wordCursor: Double = 0.0
    private var voiceCursor: Int = 0
    private var elapsedSec: Double = 0.0
    private var targetElapsedSec: Double = 0.0
    private var sessionStartWordIndex: Int = 0
    private var pauseHoldRemainingSec: Double = 0.0
    private var nextPauseIndex: Int = 0
    private var lastMatchedWordValue: String? = null
    private var adLibWordCountValue: Int = 0
    private var matchedWordCountValue: Int = 0

    private val _state = MutableStateFlow(buildState())
    val state: StateFlow<TeleprompterState> = _state

    /** Most recently parsed script. */
    val script: PrompterScript get() = scriptValue

    /** Currently configured constant-scroll WPM. */
    val wpm: Int get() = wpmValue

    /** Current runtime status. */
    val status: TeleprompterStatus get() = statusValue

    // ── Script loading & transport ───────────────────────────────────────────

    /** Parses and loads [rawScript], resetting position to the start. */
    fun loadScript(rawScript: String) {
        scriptValue = TeleprompterScriptParser.parse(rawScript, wpmValue)
        resetPosition(TeleprompterStatus.IDLE)
        publish()
    }

    /** Rewinds to the first word and pauses/idles. */
    fun restart() {
        resetPosition(TeleprompterStatus.IDLE)
        publish()
    }

    /** Starts playback; resumes when paused and restarts when finished. */
    fun start() {
        if (scriptValue.wordCount == 0) {
            statusValue = TeleprompterStatus.FINISHED
            publish()
            return
        }
        if (statusValue == TeleprompterStatus.FINISHED) {
            resetPosition(TeleprompterStatus.RUNNING)
        } else {
            statusValue = TeleprompterStatus.RUNNING
        }
        publish()
    }

    /** Pauses a running scroll, preserving cursor and elapsed time. */
    fun pause() {
        if (statusValue == TeleprompterStatus.RUNNING) {
            statusValue = TeleprompterStatus.PAUSED
            publish()
        }
    }

    /** Resumes a paused scroll. */
    fun resume() {
        if (statusValue == TeleprompterStatus.PAUSED) {
            statusValue = TeleprompterStatus.RUNNING
            publish()
        }
    }

    /** Running → paused, paused/idle → running, finished → restarted running. */
    fun togglePause() {
        when (statusValue) {
            TeleprompterStatus.RUNNING -> {
                statusValue = TeleprompterStatus.PAUSED
                publish()
            }
            TeleprompterStatus.PAUSED -> {
                statusValue = TeleprompterStatus.RUNNING
                publish()
            }
            TeleprompterStatus.IDLE -> start()
            TeleprompterStatus.FINISHED -> {
                resetPosition(TeleprompterStatus.RUNNING)
                publish()
            }
        }
    }

    // ── Pacing controls ──────────────────────────────────────────────────────

    /** Sets scroll speed, clamped to `80..240` WPM. Returns the applied value. */
    fun setWpm(wpm: Int): Int {
        val clamped = wpm.coerceIn(MIN_WPM, MAX_WPM)
        if (clamped != wpmValue) {
            wpmValue = clamped
            publish()
        }
        return clamped
    }

    /** Increases speed by [stepWpm] (default 10), clamped to 240 WPM. */
    fun speedUp(stepWpm: Int = WPM_STEP): Int =
        setWpm(wpmValue + stepWpm.coerceAtLeast(1))

    /** Decreases speed by [stepWpm] (default 10), clamped to 80 WPM. */
    fun slowDown(stepWpm: Int = WPM_STEP): Int =
        setWpm(wpmValue - stepWpm.coerceAtLeast(1))

    /** Switches between constant auto-scroll and voice-follow alignment. */
    fun setPacingMode(mode: PacingMode) {
        if (pacingModeValue == mode) return
        pauseHoldRemainingSec = 0.0
        when (mode) {
            PacingMode.VOICE_FOLLOW -> {
                voiceCursor = floor(wordCursor).toInt().coerceIn(0, scriptValue.wordCount)
            }
            PacingMode.CONSTANT_WPM -> {
                val cursor = voiceCursor.coerceIn(0, scriptValue.wordCount)
                wordCursor = cursor.toDouble()
                targetElapsedSec = elapsedSec
                nextPauseIndex = scriptValue.pausePoints
                    .indexOfFirst { it.beforeWordIndex >= cursor }
                    .let { if (it < 0) scriptValue.pausePoints.size else it }
            }
        }
        pacingModeValue = mode
        publish()
    }

    /** Sets the forward lookahead window size (clamped to `1..60`). */
    fun setLookaheadWords(count: Int): Int {
        val clamped = count.coerceIn(1, 60)
        if (clamped != lookaheadWordsValue) {
            lookaheadWordsValue = clamped
            publish()
        }
        return clamped
    }

    // ── HUD / optics controls ────────────────────────────────────────────────

    /**
     * Sets the eye-contact column angular width, clamped to `6..18°`. The HUD
     * column is never allowed wider than [MAX_ANGULAR_WIDTH_DEG].
     */
    fun setAngularWidth(deg: Float): Float {
        angularWidthValue = if (deg.isNaN()) {
            DEFAULT_ANGULAR_WIDTH_DEG
        } else {
            deg.coerceIn(MIN_ANGULAR_WIDTH_DEG, MAX_ANGULAR_WIDTH_DEG)
        }
        publish()
        return angularWidthValue
    }

    /**
     * Updates ambient lux; recommends clear passthrough (0) indoors and light
     * tint (1) only in bright environments — never a dark tint.
     */
    fun onAmbientLuxChanged(lux: Float) {
        ambientLuxValue = if (lux.isNaN()) null else lux
        publish()
    }

    /**
     * Applies the HUD's 0/1 dimming recommendation to [dimmer] so the
     * presenter's eyes remain visible to the audience.
     */
    fun applyRecommendedDimming(dimmer: ElectrochromicDimmerController): Int {
        val level = recommendedDimmingForLux(ambientLuxValue)
            .coerceIn(MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL)
        return dimmer.setLevel(level)
    }

    // ── Slide navigation ─────────────────────────────────────────────────────

    /** Jumps to the 0-based slide [slideIndex], resetting session timing to it. */
    fun jumpToSlide(slideIndex: Int): Boolean {
        val slide = scriptValue.slides.getOrNull(slideIndex) ?: return false
        return seekToWord(slide.startWordIndex)
    }

    /** Jumps to the first slide whose resolved number equals [slideNumber]. */
    fun jumpToSlideNumber(slideNumber: Int): Boolean {
        val index = scriptValue.slides.indexOfFirst { it.number == slideNumber }
        if (index < 0) return false
        return jumpToSlide(index)
    }

    /** Jumps to the next slide, if one exists. */
    fun nextSlide(): Boolean {
        if (scriptValue.slides.isEmpty()) return false
        val current = scriptValue.slideIndexForWord(rawCursorIndex())
        if (current < 0 || current >= scriptValue.slides.lastIndex) return false
        return jumpToSlide(current + 1)
    }

    /** Jumps to the previous slide, if one exists. */
    fun previousSlide(): Boolean {
        if (scriptValue.slides.isEmpty()) return false
        val current = scriptValue.slideIndexForWord(rawCursorIndex())
        if (current <= 0) return false
        return jumpToSlide(current - 1)
    }

    /** Seeks to [wordIndex] (clamped to the script) and resets session timing. */
    fun seekToWord(wordIndex: Int): Boolean {
        if (scriptValue.wordCount == 0) return false
        val clamped = wordIndex.coerceIn(0, scriptValue.wordCount)
        wordCursor = clamped.toDouble()
        voiceCursor = clamped
        elapsedSec = 0.0
        targetElapsedSec = 0.0
        sessionStartWordIndex = clamped
        pauseHoldRemainingSec = 0.0
        nextPauseIndex = scriptValue.pausePoints
            .indexOfFirst { it.beforeWordIndex >= clamped }
            .let { if (it < 0) scriptValue.pausePoints.size else it }
        lastMatchedWordValue = null
        if (statusValue == TeleprompterStatus.FINISHED) {
            statusValue = TeleprompterStatus.PAUSED
        }
        if (clamped >= scriptValue.wordCount && statusValue == TeleprompterStatus.RUNNING) {
            statusValue = TeleprompterStatus.FINISHED
        }
        publish()
        return true
    }

    // ── Constant-WPM tick ────────────────────────────────────────────────────

    /**
     * Advances the teleprompter by [dtSec] seconds while [TeleprompterStatus.RUNNING].
     *
     * In [PacingMode.CONSTANT_WPM] the word cursor moves smoothly at the
     * configured WPM and holds cleanly at each `[PAUSE Ns]` boundary. In
     * [PacingMode.VOICE_FOLLOW] only elapsed time advances; the cursor follows
     * speech via [feedSpokenTranscript].
     */
    fun tick(dtSec: Double) {
        if (statusValue != TeleprompterStatus.RUNNING) return
        if (dtSec.isNaN() || dtSec <= 0.0) return
        if (scriptValue.wordCount == 0) {
            statusValue = TeleprompterStatus.FINISHED
            publish()
            return
        }
        if (pacingModeValue == PacingMode.VOICE_FOLLOW) {
            elapsedSec += dtSec
            publish()
            return
        }

        val totalWords = scriptValue.wordCount.toDouble()
        val wps = wpmValue / 60.0
        var remaining = dtSec
        var guard = 0

        while (remaining > EPSILON &&
            statusValue == TeleprompterStatus.RUNNING &&
            guard++ < 10_000
        ) {
            if (pauseHoldRemainingSec > EPSILON) {
                val used = min(remaining, pauseHoldRemainingSec)
                pauseHoldRemainingSec -= used
                remaining -= used
                elapsedSec += used
                targetElapsedSec += used
                if (pauseHoldRemainingSec <= EPSILON) pauseHoldRemainingSec = 0.0
                continue
            }

            // Defensive: skip pauses already behind the cursor.
            while (nextPauseIndex < scriptValue.pausePoints.size &&
                scriptValue.pausePoints[nextPauseIndex].beforeWordIndex <
                wordCursor - EPSILON
            ) {
                nextPauseIndex++
            }

            val nextPause = scriptValue.pausePoints.getOrNull(nextPauseIndex)
            if (nextPause != null &&
                nextPause.beforeWordIndex <= wordCursor + EPSILON
            ) {
                nextPauseIndex++
                pauseHoldRemainingSec = nextPause.seconds
                continue
            }

            if (wordCursor >= totalWords - EPSILON) {
                wordCursor = totalWords
                statusValue = TeleprompterStatus.FINISHED
                break
            }

            val maxWords = wps * remaining
            if (nextPause != null &&
                nextPause.beforeWordIndex.toDouble() <= wordCursor + maxWords + EPSILON
            ) {
                val distance = (nextPause.beforeWordIndex - wordCursor).coerceAtLeast(0.0)
                val used = distance / wps
                wordCursor = nextPause.beforeWordIndex.coerceAtMost(scriptValue.wordCount).toDouble()
                elapsedSec += used
                targetElapsedSec += used
                remaining = (remaining - used).let { if (it <= EPSILON) 0.0 else it }
                continue
            }

            val nextCursor = min(totalWords, wordCursor + maxWords)
            val distance = (nextCursor - wordCursor).coerceAtLeast(0.0)
            val used = distance / wps
            wordCursor = nextCursor
            elapsedSec += used
            targetElapsedSec += used
            remaining = (remaining - used).let { if (it <= EPSILON) 0.0 else it }

            if (wordCursor >= totalWords - EPSILON) {
                wordCursor = totalWords
                val trailing = scriptValue.pausePoints.getOrNull(nextPauseIndex)
                if (trailing == null) {
                    statusValue = TeleprompterStatus.FINISHED
                    break
                }
            }
        }

        if (statusValue == TeleprompterStatus.RUNNING &&
            wordCursor >= totalWords - EPSILON &&
            pauseHoldRemainingSec <= EPSILON
        ) {
            val trailing = scriptValue.pausePoints.getOrNull(nextPauseIndex)
            if (trailing == null) {
                wordCursor = totalWords
                statusValue = TeleprompterStatus.FINISHED
            }
        }

        publish()
    }

    // ── Voice-follow alignment ───────────────────────────────────────────────

    /**
     * Feeds live STT words in [PacingMode.VOICE_FOLLOW]. Each spoken word is
     * fuzzy-matched inside the forward lookahead window starting at the current
     * cursor; matching advances/skips the cursor, while unmatched ad-lib words
     * leave the cursor paused in place.
     *
     * No-op (zero report) outside voice-follow mode or while not running.
     */
    fun feedSpokenTranscript(words: List<String>): VoiceAlignmentReport {
        if (pacingModeValue != PacingMode.VOICE_FOLLOW ||
            statusValue != TeleprompterStatus.RUNNING
        ) {
            return VoiceAlignmentReport(
                cursor = rawCursorIndex(),
                finished = statusValue == TeleprompterStatus.FINISHED,
            )
        }
        val total = scriptValue.wordCount
        if (total == 0) {
            statusValue = TeleprompterStatus.FINISHED
            publish()
            return VoiceAlignmentReport(cursor = 0, finished = true)
        }

        var matched = 0
        var adLib = 0
        var advanced = 0

        for (rawWord in words) {
            val spoken = normalizeWord(rawWord)
            if (spoken.isEmpty()) continue

            val start = voiceCursor
            val endExclusive = min(total, start + lookaheadWordsValue)
            var bestIndex = -1
            var bestDistance = Int.MAX_VALUE

            for (index in start until endExclusive) {
                val candidate = normalizeWord(scriptValue.words[index].text)
                if (candidate.isEmpty()) continue
                val distance = matchDistance(spoken, candidate)
                if (distance < bestDistance) {
                    bestDistance = distance
                    bestIndex = index
                    if (distance == 0) break
                }
            }

            if (bestIndex >= 0) {
                val newCursor = bestIndex + 1
                advanced += (newCursor - voiceCursor).coerceAtLeast(0)
                voiceCursor = newCursor
                matched++
                matchedWordCountValue++
                lastMatchedWordValue = scriptValue.words[bestIndex].text
                if (voiceCursor >= total) {
                    voiceCursor = total
                    statusValue = TeleprompterStatus.FINISHED
                    break
                }
            } else {
                adLib++
                adLibWordCountValue++
            }
        }

        publish()
        return VoiceAlignmentReport(
            matchedWords = matched,
            adLibWords = adLib,
            advancedWords = advanced,
            cursor = voiceCursor,
            finished = statusValue == TeleprompterStatus.FINISHED,
        )
    }

    /** Convenience wrapper splitting [text] on whitespace for voice alignment. */
    fun feedSpokenText(text: String): VoiceAlignmentReport =
        feedSpokenTranscript(text.split(WHITESPACE_REGEX))

    // ── Internal helpers ─────────────────────────────────────────────────────

    private fun resetPosition(status: TeleprompterStatus) {
        statusValue = status
        wordCursor = 0.0
        voiceCursor = 0
        elapsedSec = 0.0
        targetElapsedSec = 0.0
        sessionStartWordIndex = 0
        pauseHoldRemainingSec = 0.0
        nextPauseIndex = 0
        lastMatchedWordValue = null
        adLibWordCountValue = 0
        matchedWordCountValue = 0
    }

    private fun rawCursorIndex(): Int = when (pacingModeValue) {
        PacingMode.CONSTANT_WPM -> floor(wordCursor).toInt()
        PacingMode.VOICE_FOLLOW -> voiceCursor
    }

    private fun voiceTargetAt(wordIndex: Int): Double {
        val clamped = wordIndex.coerceIn(0, scriptValue.wordCount)
        return clamped * 60.0 / wpmValue + scriptValue.pauseSecondsBeforeOrAt(clamped)
    }

    private fun voiceTargetElapsed(): Double =
        (voiceTargetAt(voiceCursor) - voiceTargetAt(sessionStartWordIndex))
            .coerceAtLeast(0.0)

    private fun publish() {
        _state.value = buildState()
    }

    private fun buildState(): TeleprompterState {
        val total = scriptValue.wordCount
        val rawCursor = rawCursorIndex()
        val activeIndex = if (total == 0) 0 else rawCursor.coerceIn(0, total - 1)
        val activeWord = scriptValue.words.getOrNull(activeIndex)
        val slideIndex = scriptValue.slideIndexForWord(activeIndex)
        val slide = scriptValue.slides.getOrNull(slideIndex)

        val target = when (pacingModeValue) {
            PacingMode.CONSTANT_WPM -> targetElapsedSec
            PacingMode.VOICE_FOLLOW -> voiceTargetElapsed()
        }
        val delta = target - elapsedSec
        val progress = when (pacingModeValue) {
            PacingMode.CONSTANT_WPM ->
                if (total == 0) 0.0 else wordCursor / total.toDouble()
            PacingMode.VOICE_FOLLOW ->
                if (total == 0) 0.0 else voiceCursor.toDouble() / total.toDouble()
        }.coerceIn(0.0, 1.0)

        val wordFraction = when (pacingModeValue) {
            PacingMode.CONSTANT_WPM -> (wordCursor - floor(wordCursor)).toFloat()
            PacingMode.VOICE_FOLLOW -> 0f
        }.coerceIn(0f, 1f)

        val upcoming = if (total == 0 || activeIndex >= total) {
            emptyList()
        } else {
            scriptValue.words
                .drop(activeIndex)
                .take(lookaheadWordsValue)
                .map { it.text }
        }

        return TeleprompterState(
            status = statusValue,
            pacingMode = pacingModeValue,
            wpm = wpmValue,
            totalWords = total,
            activeWordIndex = activeIndex,
            wordProgress = wordFraction,
            currentWord = activeWord?.text ?: "",
            upcomingWords = upcoming,
            currentWordEmphasized = activeWord?.emphasized ?: false,
            currentSlideIndex = slideIndex.coerceAtLeast(0),
            currentSlide = slide,
            currentSlideBanner = slide?.banner ?: "",
            slides = scriptValue.slides,
            elapsedSec = elapsedSec,
            targetElapsedSec = target,
            paceDeltaSec = delta,
            paceLabel = formatPaceLabel(delta),
            progressFraction = progress.toFloat(),
            progressPercent = (progress * 100.0).roundToInt().coerceIn(0, 100),
            pauseHoldRemainingSec = pauseHoldRemainingSec,
            isHoldingPause = pauseHoldRemainingSec > 0.0,
            lastMatchedWord = lastMatchedWordValue,
            adLibWordCount = adLibWordCountValue,
            matchedWordCount = matchedWordCountValue,
            liveWpm = if (pacingModeValue == PacingMode.VOICE_FOLLOW && elapsedSec >= 0.1) {
                matchedWordCountValue * 60.0 / elapsedSec
            } else {
                null
            },
            angularWidthDeg = angularWidthValue,
            eyeContactColumnValid = angularWidthValue <= MAX_ANGULAR_WIDTH_DEG,
            recommendedDimmingLevel = recommendedDimmingForLux(ambientLuxValue),
            ambientLux = ambientLuxValue,
            lookaheadWords = lookaheadWordsValue,
        )
    }

    companion object {
        const val MIN_WPM: Int = 80
        const val MAX_WPM: Int = 240
        const val DEFAULT_WPM: Int = TeleprompterScriptParser.DEFAULT_WPM
        const val WPM_STEP: Int = 10

        const val DEFAULT_LOOKAHEAD_WORDS: Int = 12

        const val MIN_ANGULAR_WIDTH_DEG: Float = 6f
        const val MAX_ANGULAR_WIDTH_DEG: Float = 18f
        const val DEFAULT_ANGULAR_WIDTH_DEG: Float = 14f

        const val MIN_DIMMING_LEVEL: Int = 0
        const val MAX_DIMMING_LEVEL: Int = 1
        const val BRIGHT_LUX_THRESHOLD: Float = 150f

        private const val EPSILON: Double = 1e-9
        private val WHITESPACE_REGEX = Regex("""\s+""")

        /** Teleprompter dimming recommendation: always 0 (clear) or 1 (light tint). */
        fun recommendedDimmingForLux(lux: Float?): Int =
            if (lux != null && !lux.isNaN() && lux >= BRIGHT_LUX_THRESHOLD) {
                MAX_DIMMING_LEVEL
            } else {
                MIN_DIMMING_LEVEL
            }

        private fun formatPaceLabel(deltaSec: Double): String {
            val rounded = deltaSec.roundToInt()
            return when {
                rounded > 0 -> "+${rounded}s ahead"
                rounded < 0 -> "${rounded}s behind"
                else -> "On pace"
            }
        }

        private fun normalizeWord(raw: String): String =
            raw.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

        private fun matchDistance(spoken: String, candidate: String): Int {
            if (spoken == candidate) return 0
            val minLen = min(spoken.length, candidate.length)
            if (minLen < 3) return Int.MAX_VALUE
            val maxLen = maxOf(spoken.length, candidate.length)
            val distance = levenshtein(spoken, candidate)
            val threshold = when {
                maxLen <= 4 -> 1
                maxLen <= 12 -> 2
                else -> 3
            }
            return if (distance <= threshold) distance else Int.MAX_VALUE
        }

        private fun levenshtein(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            var previous = IntArray(b.length + 1) { it }
            var current = IntArray(b.length + 1)
            for (i in 1..a.length) {
                current[0] = i
                val charA = a[i - 1]
                for (j in 1..b.length) {
                    val cost = if (charA == b[j - 1]) 0 else 1
                    current[j] = min(
                        min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost,
                    )
                }
                val swap = previous
                previous = current
                current = swap
            }
            return previous[b.length]
        }
    }
}
