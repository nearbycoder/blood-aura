package com.bloodaura.voice.nlu

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.NeuVoiceCatalog
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PalmMenuHand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.PuckTouchpadMode
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.protocol.XrBackdrop
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Result of an offline natural-language interpretation.
 *
 * [commands] are ready to dispatch against the shared protocol command bus in
 * exact utterance order (compound utterances yield multiple commands).
 * [needsCloudFallback] is `true` when the utterance is open-ended or uncertain
 * (e.g. "What's the capital of Japan?") so an online caller can hand the text
 * to OpenAI while airplane-mode callers simply keep executing local spatial
 * control.
 */
data class OfflineNluResult(
    val commands: List<AuraCommand>,
    val confidence: Float,
    val matchedIntent: String,
    val spokenConfirmation: String,
    val needsCloudFallback: Boolean,
)

/**
 * 100% offline, zero-network spatial intent parser for all 24 Blood Aura
 * protocol commands.
 *
 * Designed for airplane mode: every matcher is a deterministic keyword, slot
 * and pattern parser backed by precompiled regexes and catalog lookup tables.
 * No network, reflection, disk, Android API or ML runtime is touched, so a
 * typical utterance parses in well under a millisecond.
 *
 * ## Supported natural language
 * - English plus common multilingual keywords (Spanish, French, German,
 *   Japanese, Chinese, Korean).
 * - Compound commands separated by commas, sentence punctuation or "and"/"then".
 * - Slots: dimming levels 0..5 ("max dimming" = 5, "clear" = 0, "level 3" = 3,
 *   "darker"/"brighter" relative intent), refresh rates 72/90/120 Hz, display
 *   brightness %, volume %, media transport/seek, app aliases, Blood XR worlds,
 *   voice personas/languages, workspace layout/radius/curvature, panel move /
 *   resize / curve, themes, XR backdrops/colors/grid/particles, gaming flags,
 *   hand rays / palm menu / puck mode, snapshots and captures.
 * - Open-ended questions are flagged with [OfflineNluResult.needsCloudFallback].
 */
class OfflineSpatialNluEngine(
    private val confidenceThreshold: Float = DEFAULT_CONFIDENCE_THRESHOLD,
) {
    /** Parses [utterance] into zero or more ordered [AuraCommand]s. */
    fun parse(utterance: String): OfflineNluResult = parseInternal(utterance, confidenceThreshold)

    /** Alias for [parse] for callers that prefer "interpret" wording. */
    fun interpret(utterance: String): OfflineNluResult = parse(utterance)

    /**
     * Require a complete match before acting without a connected account. The general
     * parser may extract just part of a longer, negated or multi-step request.
     */
    internal fun workspaceShortcut(utterance: String, savedSpaces: List<String> = emptyList()): AuraCommand? {
        if (utterance.length > 160) return null
        val request = stripWakeWord(utterance).replace(WHITESPACE_RE, " ").trim()
            .lowercase(Locale.ROOT).removePrefix("please ")
        if (request.startsWith("open space ")) {
            // Restoring replaces the current layout. Only accept a complete, unambiguous name.
            val name = request.removePrefix("open space ")
            val spoken = name.trimEnd('.', '!', '?')
            val saved = savedSpaces.singleOrNull {
                val candidate = it.lowercase(Locale.ROOT).replace(WHITESPACE_RE, " ")
                candidate == name || candidate == spoken
            } ?: return null
            return LoadWorkspaceSnapshotCommand(saved)
        }
        val text = request.trimEnd('.', '!', '?').removeSuffix(" please").trim()
        if (text in RECENTER_PHRASES) return RecenterSpaceCommand()

        val verb = LAUNCH_WORLD_VERBS.firstOrNull { text.startsWith("$it ") }
        if (verb != null) {
            val name = text.removePrefix("$verb ")
            val id = WORLD_ALIASES.firstOrNull { it.phrase == name }?.worldId ?: BloodXrCatalog.idFor(name)
            val world = BloodXrCatalog.included(id) ?: return null
            return LaunchBloodXrWorldCommand(world.id)
        }

        val target = text.removePrefix("switch to ")
        // Bare words such as "zen" are also world names.
        if (target == text && !target.endsWith(" mode") && AuraMode.entries.none { it.label.equals(target, true) }) {
            return null
        }
        return MODE_ALIASES.firstOrNull { it.phrase == target }?.let { SwitchModeCommand(it.value) }
    }

    /** True: the engine never performs network I/O. */
    val isFullyOffline: Boolean get() = true

    companion object {
        const val DEFAULT_CONFIDENCE_THRESHOLD: Float = 0.62f
        const val ENGINE_VERSION: String = "1.0.0"

        private val DEFAULT_ENGINE = OfflineSpatialNluEngine()

        /** Convenience entry point: `OfflineSpatialNluEngine.parse("open youtube")`. */
        fun parse(utterance: String): OfflineNluResult =
            DEFAULT_ENGINE.parseInternal(utterance, DEFAULT_CONFIDENCE_THRESHOLD)

        fun interpret(utterance: String): OfflineNluResult = parse(utterance)
    }

    private fun parseInternal(utterance: String, threshold: Float): OfflineNluResult {
        val cleanedRaw = stripWakeWord(utterance)
        val rawClauses = splitClauses(cleanedRaw)

        val parsed = ArrayList<ParsedClause>()
        val unparsed = ArrayList<String>()
        for (rawClause in rawClauses) {
            val normalized = stripFillers(normalizeClause(rawClause))
            if (normalized.isEmpty()) continue
            val clause = parseClause(normalized)
            if (clause != null) parsed.add(clause) else unparsed.add(normalized)
        }

        if (parsed.isEmpty()) {
            if (unparsed.isEmpty()) {
                return OfflineNluResult(
                    commands = emptyList(),
                    confidence = 0.05f,
                    matchedIntent = "empty",
                    spokenConfirmation = "I didn't catch a command. Try saying open YouTube or dim to five.",
                    needsCloudFallback = true,
                )
            }
            val questionLike = unparsed.any { looksLikeQuestionOrGeneralKnowledge(it) }
            val intent = if (questionLike) "general_knowledge_query" else "unknown"
            return OfflineNluResult(
                commands = emptyList(),
                confidence = 0.12f,
                matchedIntent = intent,
                spokenConfirmation = if (questionLike) {
                    "That needs an internet connection. I can still control your windows and apps offline."
                } else {
                    "I didn't understand that offline. Try a spatial command like open YouTube or dim to five."
                },
                needsCloudFallback = true,
            )
        }

        val commands = ArrayList<AuraCommand>()
        val intents = ArrayList<String>()
        val confirmations = ArrayList<String>()
        var minConfidence = 1f
        var offlineHandledOnly = true
        for (clause in parsed) {
            commands.addAll(clause.commands)
            intents.addAll(clause.intents)
            if (clause.confirmation.isNotBlank()) confirmations.add(clause.confirmation)
            if (clause.confidence < minConfidence) minConfidence = clause.confidence
            if (clause.commands.isNotEmpty() || !clause.offlineOnly) offlineHandledOnly = false
        }

        val hasUnparsed = unparsed.isNotEmpty()
        val unparsedIntent = if (unparsed.any { looksLikeQuestionOrGeneralKnowledge(it) }) {
            "general_knowledge_query"
        } else {
            "unknown"
        }
        if (hasUnparsed) intents.add(unparsedIntent)

        val confidence = if (hasUnparsed) minOf(minConfidence, 0.45f) else minConfidence
        val spoken = buildString {
            append(confirmations.joinToString(" "))
            if (hasUnparsed) {
                if (isNotEmpty()) append(" ")
                append("Some of that needs an internet connection.")
            }
        }.trim().ifEmpty { "Okay." }

        val noCommandsAndNotOfflineHandled = commands.isEmpty() && !offlineHandledOnly
        val needsFallback = hasUnparsed || noCommandsAndNotOfflineHandled || confidence < threshold

        return OfflineNluResult(
            commands = commands,
            confidence = confidence,
            matchedIntent = intents.joinToString("+").ifEmpty { "unknown" },
            spokenConfirmation = spoken,
            needsCloudFallback = needsFallback,
        )
    }
}

// ═════════════════════════════════════════════════════════════════════════════
// Internal clause model
// ═════════════════════════════════════════════════════════════════════════════

private data class ParsedClause(
    val commands: List<AuraCommand>,
    val intents: List<String>,
    val confidence: Float,
    val confirmation: String,
    val offlineOnly: Boolean = false,
)

private data class AliasTarget(
    val target: String,
    val kind: WindowKind,
    val label: String,
)

private data class AppAlias(val phrase: String, val target: AliasTarget)

private data class WorldAlias(val phrase: String, val worldId: String)

private data class SimpleAlias<T>(val phrase: String, val value: T)

// ═════════════════════════════════════════════════════════════════════════════
// Text normalization, phrase matching, clause splitting
// ═════════════════════════════════════════════════════════════════════════════

private val WHITESPACE_RE = Regex("""\s+""")
private val PRIMARY_SPLIT_RE = Regex("""(?<=\S)\.(?=\s|$)|[,;!?\n\r、。！？]+""")
private val CONJUNCTION_SPLIT_RE = Regex("""\s+(?:and then|then|plus|and)\s+""")
private val NUMBER_RE = Regex("""\d+(?:\.\d+)?""")
private val PERCENT_RE = Regex("""(\d{1,3}(?:\.\d+)?)\s*%""")
private val HEX_COLOR_RE = Regex("""#[0-9a-f]{3,8}""")

private fun Char.isAsciiWordChar(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

/** Boundary-aware phrase test: ASCII phrases respect word boundaries, CJK does not. */
private fun hasPhrase(text: String, phrase: String): Boolean {
    if (phrase.isEmpty()) return false
    val first = phrase[0]
    val last = phrase[phrase.length - 1]
    val checkStart = first.isAsciiWordChar()
    val checkEnd = last.isAsciiWordChar()
    var from = 0
    while (true) {
        val idx = text.indexOf(phrase, from)
        if (idx < 0) return false
        val beforeOk = !checkStart || idx == 0 || !text[idx - 1].isAsciiWordChar()
        val end = idx + phrase.length
        val afterOk = !checkEnd || end >= text.length || !text[end].isAsciiWordChar()
        if (beforeOk && afterOk) return true
        from = idx + 1
    }
}

private fun indexOfPhrase(text: String, phrase: String): Int {
    if (phrase.isEmpty()) return -1
    val first = phrase[0]
    val last = phrase[phrase.length - 1]
    val checkStart = first.isAsciiWordChar()
    val checkEnd = last.isAsciiWordChar()
    var from = 0
    while (true) {
        val idx = text.indexOf(phrase, from)
        if (idx < 0) return -1
        val beforeOk = !checkStart || idx == 0 || !text[idx - 1].isAsciiWordChar()
        val end = idx + phrase.length
        val afterOk = !checkEnd || end >= text.length || !text[end].isAsciiWordChar()
        if (beforeOk && afterOk) return idx
        from = idx + 1
    }
}

private fun hasAnyPhrase(text: String, phrases: Collection<String>): Boolean {
    for (phrase in phrases) if (hasPhrase(text, phrase)) return true
    return false
}

private fun findVerbRest(text: String, verbs: List<String>): String? {
    var bestIdx = Int.MAX_VALUE
    var bestLen = 0
    for (verb in verbs) {
        val idx = indexOfPhrase(text, verb)
        if (idx in 0 until bestIdx) {
            bestIdx = idx
            bestLen = verb.length
        } else if (idx == bestIdx && verb.length > bestLen) {
            bestLen = verb.length
        }
    }
    if (bestIdx == Int.MAX_VALUE) return null
    return text.substring(bestIdx + bestLen).trim()
}

private fun hasPrefixWord(text: String, words: Collection<String>): Boolean {
    for (word in words) {
        if (text == word || text.startsWith("$word ")) return true
    }
    return false
}

private fun normalizeClause(raw: String): String {
    val lower = raw.lowercase(Locale.ROOT)
    val sb = StringBuilder(lower.length)
    for (ch in lower) {
        when {
            ch == '\'' || ch == '\u2019' -> Unit // drop apostrophes: what's -> whats
            ch.isLetterOrDigit() || ch == '#' || ch == '%' || ch == '.' -> sb.append(ch)
            else -> sb.append(' ')
        }
    }
    return WHITESPACE_RE.replace(sb.toString(), " ").trim()
}

private val WAKE_PREFIXES = listOf(
    "hey blood aura", "okay blood aura", "ok blood aura", "hey aura",
    "okay aura", "ok aura", "blood aura", "hey", "aura",
).sortedByDescending { it.length }

private val WAKE_PREFIX_WORDS: List<Pair<String, List<String>>> =
    WAKE_PREFIXES.map { it to it.split(' ') }

private val WAKE_SEPARATORS = charArrayOf(
    ' ', '\t', '\n', '\r', ',', ':', ';', '-', '\u2013', '\u2014', '.', '!', '?',
)

private fun wakePrefixEnd(lower: String, words: List<String>): Int? {
    var index = 0
    for ((wordIndex, word) in words.withIndex()) {
        if (wordIndex > 0) {
            val separatorStart = index
            while (index < lower.length && WAKE_SEPARATORS.contains(lower[index])) index++
            if (index == separatorStart) return null
        }
        if (!lower.regionMatches(index, word, 0, word.length)) return null
        index += word.length
    }
    if (index < lower.length && lower[index].isLetterOrDigit()) return null
    return index
}

private fun stripWakeWord(raw: String): String {
    val trimmed = raw.trim()
    val lower = trimmed.lowercase(Locale.ROOT)
    for ((prefix, words) in WAKE_PREFIX_WORDS) {
        val endIdx = wakePrefixEnd(lower, words) ?: continue
        val restLower = lower.substring(endIdx).trimStart(*WAKE_SEPARATORS)
        if (prefix == "aura" && restLower.startsWith("pulse")) continue
        return trimmed.substring(endIdx).trimStart(*WAKE_SEPARATORS).ifEmpty { trimmed }
    }
    return trimmed
}

private val LEADING_FILLERS = listOf(
    "can you", "could you", "would you", "will you", "please", "kindly",
    "hey aura", "ok aura", "aura", "hey", "okay", "ok", "and then", "then",
    "also", "plus", "and", "now", "por favor", "bitte",
).sortedByDescending { it.length }

private fun stripFillers(text: String): String {
    var s = text.trim()
    var changed = true
    while (changed && s.isNotEmpty()) {
        changed = false
        for (filler in LEADING_FILLERS) {
            if (s == filler) return ""
            if (s.startsWith("$filler ")) {
                s = s.substring(filler.length + 1).trim()
                changed = true
                break
            }
        }
    }
    for (tail in listOf(" please", " por favor", " bitte")) {
        if (s.endsWith(tail)) s = s.removeSuffix(tail).trim()
    }
    return s
}

private val COMMAND_CUE_PREFIXES = listOf(
    "open", "close", "dim", "switch", "set", "turn", "show", "take", "save",
    "load", "launch", "start", "play", "pause", "resume", "mute", "unmute",
    "increase", "decrease", "make", "move", "resize", "focus", "pin", "unpin",
    "recenter", "reset", "arrange", "capture", "record", "list", "what",
    "whats", "use", "change", "enable", "disable", "toggle", "speak", "talk",
    "clone", "zoom", "enlarge", "shrink", "bring", "put", "enter", "activate",
    "lock", "unlock", "delete", "brighten", "darken", "lower", "raise", "skip",
    "next", "previous", "rewind", "seek", "stop", "help", "explain", "select",
    "apply", "customize", "customise", "adjust", "give", "add", "create",
    "remember", "restore", "clear", "restore", "display", "reopen", "close",
    "choose", "recenter", "launch",
    // Multilingual cues
    "abre", "abrir", "cierra", "cerrar", "enfoca", "cambia", "cambiar", "pon",
    "quita", "sube", "baja", "aumenta", "disminuye", "activa", "desactiva",
    "muestra", "guarda", "guardar", "carga", "cargar", "inicia", "lanza",
    "reproduce", "pausa", "siguiente", "anterior", "silencia", "recentrar",
    "ouvre", "ouvrir", "ferme", "fermer", "mets", "mettre", "change", "change",
    "augmente", "baisse", "coupe", "joue", "arrete", "suivant", "precedent",
    "active", "desactive", "montre", "sauvegarde", "charge", "lance", "demarre",
    "recentrer",
    "offne", "offnen", "schliesse", "schliessen", "erhohe", "verringere",
    "spiele", "pausiere", "weiter", "stumm", "aktiviere", "deaktiviere",
    "andere", "zeige", "speichere", "lade", "starte", "verkleinere",
    "recent", "zentrieren",
    "開いて", "開く", "閉じて", "閉じる", "暗く", "明るく", "音量", "再生",
    "一時停止", "次", "前", "ミュート", "写真", "保存", "読み込み", "初期化",
    "テーマ", "起動", "大きく", "小さく", "戻して",
    "打开", "关闭", "调暗", "调亮", "音量", "播放", "暂停", "下一首", "上一首",
    "静音", "拍照", "截图", "保存", "加载", "重置", "主题", "放大", "缩小",
    "开启", "进入",
    "열어", "닫아", "어둡게", "밝게", "볼륨", "재생", "일시정지", "다음",
    "이전", "음소거", "사진", "저장", "불러오기", "초기화", "테마", "시작",
    "키워", "줄여",
)

private fun splitClauses(raw: String): List<String> {
    val primary = raw.split(PRIMARY_SPLIT_RE)
    val result = ArrayList<String>()
    for (segment in primary) {
        val trimmed = segment.trim()
        if (trimmed.isEmpty()) continue
        result.addAll(splitConjunctions(trimmed))
    }
    return result
}

private fun splitConjunctions(segment: String): List<String> {
    val out = ArrayList<String>()
    var rest = segment.trim()
    while (true) {
        val match = CONJUNCTION_SPLIT_RE.find(rest) ?: break
        val left = rest.substring(0, match.range.first).trim()
        val right = rest.substring(match.range.last + 1).trim()
        if (left.isEmpty()) break
        val rightNorm = stripFillers(normalizeClause(right))
        if (rightNorm.isNotEmpty() && hasPrefixWord(rightNorm, COMMAND_CUE_PREFIXES)) {
            out.add(left)
            rest = right
        } else {
            break
        }
    }
    out.add(rest)
    return out.filter { it.isNotBlank() }
}

// ═════════════════════════════════════════════════════════════════════════════
// Shared slot helpers
// ═════════════════════════════════════════════════════════════════════════════

private fun firstNumber(text: String): Float? =
    NUMBER_RE.find(text)?.value?.toFloatOrNull()

private fun hasNumber(text: String): Boolean = NUMBER_RE.containsMatchIn(text)

private fun clampInt(value: Int, min: Int, max: Int): Int = when {
    value < min -> min
    value > max -> max
    else -> value
}

private val OFF_PHRASES = listOf(
    "off", "disable", "disabled", "hide", "hidden", "invisible", "turn off",
    "switch off", "shut off", "deactivate", "stop", "without", "remove", "no",
    "apagar", "apaga", "desactivar", "desactiva", "ocultar", "oculta", "quitar",
    "quita", "sin", "eteindre", "desactiver", "desactive", "cacher", "couper",
    "coupe", "sans", "aus", "ausschalten", "deaktivieren", "deaktiviere",
    "ausblenden", "verstecken", "ohne", "非表示", "オフ", "消す", "隐藏", "关闭",
    "关", "숨기", "숨겨", "끄기", "꺼",
)

private val ON_PHRASES = listOf(
    "on", "enable", "enabled", "show", "visible", "turn on", "switch on",
    "activate", "start", "with", "display", "mostrar", "muestra", "activar",
    "activa", "encender", "enciende", "visible", "afficher", "montre", "activer",
    "active", "allumer", "einschalten", "aktiviere", "aktivieren", "anzeigen",
    "zeige", "オン", "表示", "开启", "打开", "开", "켜", "보이",
)

private fun parseOnOff(text: String, default: Boolean = true): Boolean {
    if (hasAnyPhrase(text, OFF_PHRASES)) return false
    if (hasAnyPhrase(text, ON_PHRASES)) return true
    return default
}

private fun extractSlot(text: String): WindowSlot = when {
    hasAnyPhrase(text, listOf("left", "left side", "leftward", "izquierda", "gauche", "links", "左", "왼쪽")) -> WindowSlot.LEFT
    hasAnyPhrase(text, listOf("right", "right side", "rightward", "derecha", "droite", "rechts", "右", "오른쪽")) -> WindowSlot.RIGHT
    hasAnyPhrase(text, listOf("center", "centre", "middle", "centro", "mitte", "中央", "中间", "가운데")) -> WindowSlot.CENTER
    hasAnyPhrase(text, listOf("upper", "top", "arriba", "oben", "上", "위")) -> WindowSlot.UPPER
    hasAnyPhrase(text, listOf("lower", "bottom", "abajo", "unten", "下", "아래")) -> WindowSlot.LOWER
    hasAnyPhrase(text, listOf("free", "floating", "float", "libre", "flottant", "frei", "フリー", "自由")) -> WindowSlot.FREE
    else -> WindowSlot.AUTO
}

private val SLOT_WORDS = setOf(
    "left", "right", "center", "centre", "middle", "upper", "top", "lower",
    "bottom", "free", "floating", "float", "side", "slot", "izquierda",
    "derecha", "centro", "arriba", "abajo", "gauche", "droite", "haut", "bas",
    "links", "rechts", "oben", "unten", "frei", "左", "右", "上", "下", "中",
    "왼쪽", "오른쪽", "위", "아래",
)

private val TARGET_STOP_TOKENS = setOf(
    "the", "a", "an", "my", "our", "this", "that", "app", "application",
    "window", "panel", "please", "for", "me", "on", "in", "at", "to", "of",
    "with", "into", "onto", "up", "and", "also", "new", "it", "is", "a",
    "un", "una", "el", "la", "los", "las", "de", "del", "en", "mi", "mis",
    "le", "la", "les", "du", "des", "mon", "ma", "mes", "sur", "dans",
    "der", "die", "das", "den", "dem", "ein", "eine", "mein", "meine", "auf",
    "im", "an", "zum", "zur", "front", "forward", "side", "slot", "wide",
    "width", "meter", "meters", "metre", "metres", "m", "curve", "curved",
    "degrees", "degree", "deg", "by", "as", "named", "called", "name",
) + SLOT_WORDS

private fun cleanTargetTokens(text: String): String =
    text.split(' ')
        .map { it.trim() }
        .filter { it.isNotEmpty() && it !in TARGET_STOP_TOKENS && !it.all { c -> c.isDigit() } }
        .joinToString(" ")

private fun extractWindowIdNumber(text: String): String? {
    val match = Regex("""\bwindow\s+(?:id\s+|number\s+|no\s+|#\s*)?(\d+)""").find(text) ?: return null
    return match.groupValues[1]
}

private val URL_DOMAIN_RE = Regex("""([a-z0-9-]+(?:\.[a-z0-9-]+)+)""")

private fun extractUrlTarget(text: String): String? {
    val match = URL_DOMAIN_RE.find(text) ?: return null
    val domain = match.groupValues[1]
    return if (hasPhrase(text, "https") || hasPhrase(text, "http") || hasPhrase(text, "www")) {
        "https://$domain"
    } else {
        domain
    }
}

// ═════════════════════════════════════════════════════════════════════════════
// Catalogues: apps, worlds, voices, languages, modes, themes, backdrops, colors
// ═════════════════════════════════════════════════════════════════════════════

private fun appGroup(target: String, kind: WindowKind, label: String, phrases: List<String>): List<AppAlias> =
    phrases.map { AppAlias(it, AliasTarget(target, kind, label)) }

private val APP_ALIASES: List<AppAlias> = listOf(
    appGroup("youtube-music", WindowKind.MEDIA_PLAYER, "YouTube Music", listOf("youtube music", "yt music")),
    appGroup("youtube", WindowKind.MEDIA_PLAYER, "YouTube", listOf("youtube", "you tube", "yt")),
    appGroup("netflix", WindowKind.MEDIA_PLAYER, "Netflix", listOf("netflix")),
    appGroup("plex", WindowKind.MEDIA_PLAYER, "Plex", listOf("plex media server", "plex")),
    appGroup("prime-video", WindowKind.MEDIA_PLAYER, "Prime Video", listOf("amazon prime video", "prime video", "amazon prime")),
    appGroup("disney-plus", WindowKind.MEDIA_PLAYER, "Disney+", listOf("disney plus", "disney")),
    appGroup("twitch", WindowKind.MEDIA_PLAYER, "Twitch", listOf("twitch")),
    appGroup("spotify", WindowKind.MEDIA_PLAYER, "Spotify", listOf("spotify")),
    appGroup("hulu", WindowKind.MEDIA_PLAYER, "Hulu", listOf("hulu")),
    appGroup("apple-tv", WindowKind.MEDIA_PLAYER, "Apple TV", listOf("apple tv", "apple plus")),
    appGroup("docs", WindowKind.WEB_PANEL, "Google Docs", listOf("google docs", "google document", "docs", "document")),
    appGroup("gmail", WindowKind.WEB_PANEL, "Gmail", listOf("gmail", "google mail", "email", "mail")),
    appGroup("calendar", WindowKind.WEB_PANEL, "Calendar", listOf("google calendar", "calendar")),
    appGroup("maps", WindowKind.WEB_PANEL, "Google Maps", listOf("google maps", "maps")),
    appGroup("github", WindowKind.WEB_PANEL, "GitHub", listOf("github", "git hub")),
    appGroup("drive", WindowKind.WEB_PANEL, "Google Drive", listOf("google drive", "drive")),
    appGroup("play-store", WindowKind.WEB_PANEL, "Google Play Store", listOf("google play store", "google play", "play store", "playstore")),
    appGroup("chrome", WindowKind.ANDROID_APP, "Chrome", listOf("google chrome", "chrome", "web browser", "browser")),
    appGroup("discord", WindowKind.ANDROID_APP, "Discord", listOf("discord")),
    appGroup("steam", WindowKind.ANDROID_APP, "Steam", listOf("steam")),
    appGroup("whatsapp", WindowKind.ANDROID_APP, "WhatsApp", listOf("whatsapp", "whats app")),
    appGroup("instagram", WindowKind.ANDROID_APP, "Instagram", listOf("instagram", "insta")),
    appGroup("tiktok", WindowKind.ANDROID_APP, "TikTok", listOf("tiktok", "tik tok")),
    appGroup("telegram", WindowKind.ANDROID_APP, "Telegram", listOf("telegram")),
    appGroup("signal", WindowKind.ANDROID_APP, "Signal", listOf("signal")),
    appGroup("reddit", WindowKind.ANDROID_APP, "Reddit", listOf("reddit")),
    appGroup("twitter", WindowKind.ANDROID_APP, "X", listOf("twitter", "x app")),
    appGroup("facebook", WindowKind.ANDROID_APP, "Facebook", listOf("facebook")),
    appGroup("snapchat", WindowKind.ANDROID_APP, "Snapchat", listOf("snapchat")),
    appGroup("linkedin", WindowKind.ANDROID_APP, "LinkedIn", listOf("linkedin")),
    appGroup("slack", WindowKind.ANDROID_APP, "Slack", listOf("slack")),
    appGroup("notion", WindowKind.ANDROID_APP, "Notion", listOf("notion")),
    appGroup("figma", WindowKind.ANDROID_APP, "Figma", listOf("figma")),
    appGroup("zoom", WindowKind.ANDROID_APP, "Zoom", listOf("zoom app", "zoom meetings")),
    appGroup("settings", WindowKind.ANDROID_APP, "Settings", listOf("settings", "setting")),
    appGroup("camera", WindowKind.ANDROID_APP, "Camera", listOf("camera")),
    appGroup("photos", WindowKind.ANDROID_APP, "Photos", listOf("google photos", "photos", "gallery")),
    appGroup("phone", WindowKind.ANDROID_APP, "Phone", listOf("phone", "dialer")),
    appGroup("messages", WindowKind.ANDROID_APP, "Messages", listOf("messages", "messaging", "sms")),
    appGroup("clock", WindowKind.ANDROID_APP, "Clock", listOf("clock", "alarm")),
    appGroup("calculator", WindowKind.ANDROID_APP, "Calculator", listOf("calculator", "calc")),
    appGroup("files", WindowKind.ANDROID_APP, "Files", listOf("file manager", "my files", "files")),
    appGroup("notes", WindowKind.ANDROID_APP, "Notes", listOf("google keep", "keep notes", "notes")),
    appGroup("contacts", WindowKind.ANDROID_APP, "Contacts", listOf("contacts")),
    appGroup("terminal", WindowKind.ANDROID_APP, "Terminal", listOf("terminal", "shell")),
    appGroup("recorder", WindowKind.ANDROID_APP, "Voice Recorder", listOf("voice recorder", "recorder")),
    appGroup("music", WindowKind.ANDROID_APP, "Music", listOf("music app", "music player")),
    appGroup(
        "dp_in",
        WindowKind.DP_IN_STREAM,
        "USB-C DP-In",
        listOf(
            "dp in", "dpin", "usb c dp", "usb c", "capture card", "video capture",
            "console input", "playstation", "ps5", "xbox", "nintendo switch",
            "steam deck", "hdmi",
        ),
    ),
).flatten().sortedByDescending { it.phrase.length }

private fun findAppAlias(text: String): AliasTarget? {
    for (entry in APP_ALIASES) {
        if (hasPhrase(text, entry.phrase)) return entry.target
    }
    return null
}

private val WORLD_ALIASES: List<WorldAlias> = (BloodXrCatalog.WORLDS.flatMap { world ->
    listOf(normalizeClause(world.title) to world.id, normalizeClause(world.id) to world.id)
} + listOf(
    "aura hub" to "aura-hub",
    "aura-hub" to "aura-hub",
    "blood hunt" to "blood-hunt",
    "bloodhunt" to "blood-hunt",
    "vein shot" to "veinshot",
    "veinshot" to "veinshot",
    "mechanic vr" to "mechanic-vr",
    "mechanic-vr" to "mechanic-vr",
    "mechanic" to "mechanic-vr",
    "blood mart" to "bloodmart",
    "bloodmart" to "bloodmart",
    "hold my beer" to "hold-my-beer",
    "interior designer vr" to "interior-designer-vr",
    "interior designer" to "interior-designer-vr",
    "stylist vr" to "stylist-vr",
    "stylist" to "stylist-vr",
    "aurapulse" to "aura-pulse",
    "solar system" to "aura-solar",
    "solar" to "aura-solar",
    "cinema world" to "aura-cinema",
    "cinema" to "aura-cinema",
    "aura studio" to "aura-studio3d",
    "zen garden" to "aura-zen",
    "chess" to "aura-tabletop",
    "globe" to "aura-earth",
    "studio 3d" to "aura-studio3d",
    "studio3d" to "aura-studio3d",
    "modular synth" to "aura-synth",
    "synth" to "aura-synth",
)).distinct().map { WorldAlias(it.first, it.second) }.sortedByDescending { it.phrase.length }

/** Match a whole spoken name. Never fold a URL or package into a world name. */
internal fun knownWorldId(name: String): String? {
    val key = name.trim().lowercase()
    if (key.isEmpty() || key.any { !it.isLetterOrDigit() && it !in " -_" }) return null
    val direct = BloodXrCatalog.idFor(key)
    if (BloodXrCatalog.isWorld(direct)) return direct
    val normalized = normalizeClause(key.replace('_', ' '))
    return WORLD_ALIASES.firstOrNull { it.phrase == normalized }?.worldId?.takeIf(BloodXrCatalog::isWorld)
}

private fun findWorld(text: String): WorldAlias? {
    for (entry in WORLD_ALIASES) {
        if (entry.phrase == "cinema" && hasPhrase(text, "cinema mode")) continue
        if (entry.phrase == "mechanic" && hasPhrase(text, "mechanic vr")) continue
        if (hasPhrase(text, entry.phrase)) return entry
    }
    // Short titles are only unambiguous when they are the entire target.
    // In particular, "open Google Earth" should still open the Android app.
    val verb = LAUNCH_WORLD_VERBS.firstOrNull { text.startsWith("$it ") } ?: return null
    val name = text.substring(verb.length + 1)
    val world = BloodXrCatalog.included(BloodXrCatalog.idFor(name)) ?: return null
    return WorldAlias(name, world.id)
}

private val VOICE_ALIASES: List<Pair<String, String>> = buildList {
    for (voice in NeuVoiceCatalog.BUILT_IN) add(voice.id to voice.id)
    add("lucía" to "lucia")
    add("chloé" to "chloe")
}.distinct().sortedByDescending { it.first.length }

private fun findVoiceId(text: String): String? {
    for ((alias, id) in VOICE_ALIASES) {
        if (hasPhrase(text, alias)) return id
    }
    return null
}

private val LANGUAGE_ALIASES: List<SimpleAlias<String>> = listOf(
    SimpleAlias("british english", "en-GB"),
    SimpleAlias("uk english", "en-GB"),
    SimpleAlias("en gb", "en-GB"),
    SimpleAlias("english", "en"),
    SimpleAlias("ingles", "en"),
    SimpleAlias("anglais", "en"),
    SimpleAlias("englisch", "en"),
    SimpleAlias("英语", "en"),
    SimpleAlias("英語", "en"),
    SimpleAlias("영어", "en"),
    SimpleAlias("french", "fr"),
    SimpleAlias("frances", "fr"),
    SimpleAlias("français", "fr"),
    SimpleAlias("francais", "fr"),
    SimpleAlias("französisch", "fr"),
    SimpleAlias("franzosisch", "fr"),
    SimpleAlias("法语", "fr"),
    SimpleAlias("法語", "fr"),
    SimpleAlias("フランス語", "fr"),
    SimpleAlias("프랑스어", "fr"),
    SimpleAlias("german", "de"),
    SimpleAlias("aleman", "de"),
    SimpleAlias("allemand", "de"),
    SimpleAlias("deutsch", "de"),
    SimpleAlias("德语", "de"),
    SimpleAlias("ドイツ語", "de"),
    SimpleAlias("독일어", "de"),
    SimpleAlias("spanish", "es"),
    SimpleAlias("espanol", "es"),
    SimpleAlias("español", "es"),
    SimpleAlias("espagnol", "es"),
    SimpleAlias("spanisch", "es"),
    SimpleAlias("西班牙语", "es"),
    SimpleAlias("スペイン語", "es"),
    SimpleAlias("스페인어", "es"),
    SimpleAlias("portuguese", "pt"),
    SimpleAlias("portugues", "pt"),
    SimpleAlias("português", "pt"),
    SimpleAlias("portugais", "pt"),
    SimpleAlias("portugiesisch", "pt"),
    SimpleAlias("葡萄牙语", "pt"),
    SimpleAlias("ポルトガル語", "pt"),
    SimpleAlias("포르투갈어", "pt"),
    SimpleAlias("italian", "it"),
    SimpleAlias("italiano", "it"),
    SimpleAlias("italien", "it"),
    SimpleAlias("italienisch", "it"),
    SimpleAlias("意大利语", "it"),
    SimpleAlias("イタリア語", "it"),
    SimpleAlias("이탈리아어", "it"),
    SimpleAlias("korean", "ko"),
    SimpleAlias("coreano", "ko"),
    SimpleAlias("coréen", "ko"),
    SimpleAlias("koreanisch", "ko"),
    SimpleAlias("韩语", "ko"),
    SimpleAlias("韓国語", "ko"),
    SimpleAlias("한국어", "ko"),
    SimpleAlias("chinese", "zh"),
    SimpleAlias("mandarin", "zh"),
    SimpleAlias("chino", "zh"),
    SimpleAlias("chinois", "zh"),
    SimpleAlias("chinesisch", "zh"),
    SimpleAlias("中文", "zh"),
    SimpleAlias("汉语", "zh"),
    SimpleAlias("中国語", "zh"),
    SimpleAlias("중국어", "zh"),
    SimpleAlias("japanese", "ja"),
    SimpleAlias("japones", "ja"),
    SimpleAlias("japonais", "ja"),
    SimpleAlias("japanisch", "ja"),
    SimpleAlias("日语", "ja"),
    SimpleAlias("日本語", "ja"),
    SimpleAlias("일본어", "ja"),
).sortedByDescending { it.phrase.length }

private fun findLanguage(text: String): String? {
    for (entry in LANGUAGE_ALIASES) {
        if (hasPhrase(text, entry.phrase)) return entry.value
    }
    return null
}

private val MODE_ALIASES: List<SimpleAlias<AuraMode>> = listOf(
    SimpleAlias("command center", AuraMode.COMMAND_CENTER),
    SimpleAlias("command centre", AuraMode.COMMAND_CENTER),
    SimpleAlias("productivity mode", AuraMode.COMMAND_CENTER),
    SimpleAlias("workspace mode", AuraMode.COMMAND_CENTER),
    SimpleAlias("work mode", AuraMode.COMMAND_CENTER),
    SimpleAlias("default mode", AuraMode.COMMAND_CENTER),
    SimpleAlias("normal mode", AuraMode.COMMAND_CENTER),
    SimpleAlias("centro de control", AuraMode.COMMAND_CENTER),
    SimpleAlias("centre de commande", AuraMode.COMMAND_CENTER),
    SimpleAlias("kommandozentrale", AuraMode.COMMAND_CENTER),
    SimpleAlias("コマンドセンター", AuraMode.COMMAND_CENTER),
    SimpleAlias("指挥中心", AuraMode.COMMAND_CENTER),
    SimpleAlias("명령 센터", AuraMode.COMMAND_CENTER),
    SimpleAlias("imax cinema", AuraMode.IMAX_CINEMA),
    SimpleAlias("imax mode", AuraMode.IMAX_CINEMA),
    SimpleAlias("imax", AuraMode.IMAX_CINEMA),
    SimpleAlias("cinema mode", AuraMode.IMAX_CINEMA),
    SimpleAlias("cinema", AuraMode.IMAX_CINEMA),
    SimpleAlias("movie mode", AuraMode.IMAX_CINEMA),
    SimpleAlias("movie", AuraMode.IMAX_CINEMA),
    SimpleAlias("theater mode", AuraMode.IMAX_CINEMA),
    SimpleAlias("theatre mode", AuraMode.IMAX_CINEMA),
    SimpleAlias("modo cine", AuraMode.IMAX_CINEMA),
    SimpleAlias("modo cinema", AuraMode.IMAX_CINEMA),
    SimpleAlias("mode cinema", AuraMode.IMAX_CINEMA),
    SimpleAlias("mode cinéma", AuraMode.IMAX_CINEMA),
    SimpleAlias("kino modus", AuraMode.IMAX_CINEMA),
    SimpleAlias("kinomodus", AuraMode.IMAX_CINEMA),
    SimpleAlias("kino", AuraMode.IMAX_CINEMA),
    SimpleAlias("シネマモード", AuraMode.IMAX_CINEMA),
    SimpleAlias("映画モード", AuraMode.IMAX_CINEMA),
    SimpleAlias("电影模式", AuraMode.IMAX_CINEMA),
    SimpleAlias("影院模式", AuraMode.IMAX_CINEMA),
    SimpleAlias("시네마 모드", AuraMode.IMAX_CINEMA),
    SimpleAlias("영화 모드", AuraMode.IMAX_CINEMA),
    SimpleAlias("hyper gaming", AuraMode.HYPER_GAMING),
    SimpleAlias("gaming mode", AuraMode.HYPER_GAMING),
    SimpleAlias("game mode", AuraMode.HYPER_GAMING),
    SimpleAlias("gaming", AuraMode.HYPER_GAMING),
    SimpleAlias("game", AuraMode.HYPER_GAMING),
    SimpleAlias("fps mode", AuraMode.HYPER_GAMING),
    SimpleAlias("modo gaming", AuraMode.HYPER_GAMING),
    SimpleAlias("modo juego", AuraMode.HYPER_GAMING),
    SimpleAlias("mode jeu", AuraMode.HYPER_GAMING),
    SimpleAlias("jeu", AuraMode.HYPER_GAMING),
    SimpleAlias("spielmodus", AuraMode.HYPER_GAMING),
    SimpleAlias("spiel modus", AuraMode.HYPER_GAMING),
    SimpleAlias("ゲームモード", AuraMode.HYPER_GAMING),
    SimpleAlias("游戏模式", AuraMode.HYPER_GAMING),
    SimpleAlias("게임 모드", AuraMode.HYPER_GAMING),
    SimpleAlias("focus pod", AuraMode.FOCUS_POD),
    SimpleAlias("focus mode", AuraMode.FOCUS_POD),
    SimpleAlias("zen mode", AuraMode.FOCUS_POD),
    SimpleAlias("deep work", AuraMode.FOCUS_POD),
    SimpleAlias("deep focus", AuraMode.FOCUS_POD),
    SimpleAlias("concentration mode", AuraMode.FOCUS_POD),
    SimpleAlias("focus", AuraMode.FOCUS_POD),
    SimpleAlias("zen", AuraMode.FOCUS_POD),
    SimpleAlias("modo concentracion", AuraMode.FOCUS_POD),
    SimpleAlias("mode concentration", AuraMode.FOCUS_POD),
    SimpleAlias("fokus modus", AuraMode.FOCUS_POD),
    SimpleAlias("fokus", AuraMode.FOCUS_POD),
    SimpleAlias("フォーカスモード", AuraMode.FOCUS_POD),
    SimpleAlias("专注模式", AuraMode.FOCUS_POD),
    SimpleAlias("집중 모드", AuraMode.FOCUS_POD),
    SimpleAlias("spatial party", AuraMode.SPATIAL_PARTY),
    SimpleAlias("spatial sandbox", AuraMode.SPATIAL_PARTY),
    SimpleAlias("party mode", AuraMode.SPATIAL_PARTY),
    SimpleAlias("party", AuraMode.SPATIAL_PARTY),
    SimpleAlias("social mode", AuraMode.SPATIAL_PARTY),
    SimpleAlias("sandbox mode", AuraMode.SPATIAL_PARTY),
    SimpleAlias("sandbox", AuraMode.SPATIAL_PARTY),
    SimpleAlias("mixed reality mode", AuraMode.SPATIAL_PARTY),
    SimpleAlias("modo fiesta", AuraMode.SPATIAL_PARTY),
    SimpleAlias("mode fete", AuraMode.SPATIAL_PARTY),
    SimpleAlias("party modus", AuraMode.SPATIAL_PARTY),
    SimpleAlias("パーティーモード", AuraMode.SPATIAL_PARTY),
    SimpleAlias("派对模式", AuraMode.SPATIAL_PARTY),
    SimpleAlias("파티 모드", AuraMode.SPATIAL_PARTY),
).sortedByDescending { it.phrase.length }

private val MODE_WORDS = listOf(
    "mode", "modo", "mode", "modus", "preset", "モード", "模式", "모드", "profile",
)

private val SWITCH_ACTION_CUES = listOf(
    "switch", "switch to", "change to", "change", "go to", "enter", "activate",
    "enable", "turn on", "set", "use", "put me in", "take me to", "move to",
    "cambia", "cambiar", "pasar", "ponme en", "activa", "passer", "mettre",
    "aller en", "active", "wechsel", "wechsle", "andere", "gehe zu", "aktiviere",
    "切替", "切り替え", "切り替えて", "切换到", "切换", "进入", "전환", "바꿔",
)

private val THEME_ALIASES: List<SimpleAlias<ThemePresetId>> = listOf(
    SimpleAlias("blood crimson", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("crimson theme", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("red theme", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("blood theme", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("crimson", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("scarlet", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("red", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("rojo", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("roja", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("rouge", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("rot", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("红色", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("赤", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("빨강", ThemePresetId.BLOOD_CRIMSON),
    SimpleAlias("prism cyan", ThemePresetId.PRISM_CYAN),
    SimpleAlias("cyan theme", ThemePresetId.PRISM_CYAN),
    SimpleAlias("blue theme", ThemePresetId.PRISM_CYAN),
    SimpleAlias("prism", ThemePresetId.PRISM_CYAN),
    SimpleAlias("cyan", ThemePresetId.PRISM_CYAN),
    SimpleAlias("blue", ThemePresetId.PRISM_CYAN),
    SimpleAlias("azul", ThemePresetId.PRISM_CYAN),
    SimpleAlias("bleu", ThemePresetId.PRISM_CYAN),
    SimpleAlias("blau", ThemePresetId.PRISM_CYAN),
    SimpleAlias("蓝色", ThemePresetId.PRISM_CYAN),
    SimpleAlias("青", ThemePresetId.PRISM_CYAN),
    SimpleAlias("파랑", ThemePresetId.PRISM_CYAN),
    SimpleAlias("obsidian gold", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("gold theme", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("obsidian", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("golden", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("gold", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("yellow", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("amarillo", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("jaune", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("gelb", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("金色", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("金", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("노랑", ThemePresetId.OBSIDIAN_GOLD),
    SimpleAlias("pure minimal", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("minimal theme", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("white theme", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("light theme", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("minimalist", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("minimal", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("white", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("blanco", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("blanc", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("weiß", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("白色", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("白", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("하양", ThemePresetId.PURE_MINIMAL),
    SimpleAlias("neon arcade", ThemePresetId.NEON_ARCADE),
    SimpleAlias("neon theme", ThemePresetId.NEON_ARCADE),
    SimpleAlias("arcade theme", ThemePresetId.NEON_ARCADE),
    SimpleAlias("cyberpunk theme", ThemePresetId.NEON_ARCADE),
    SimpleAlias("neon", ThemePresetId.NEON_ARCADE),
    SimpleAlias("arcade", ThemePresetId.NEON_ARCADE),
    SimpleAlias("pink", ThemePresetId.NEON_ARCADE),
    SimpleAlias("purple", ThemePresetId.NEON_ARCADE),
    SimpleAlias("magenta", ThemePresetId.NEON_ARCADE),
    SimpleAlias("rosa", ThemePresetId.NEON_ARCADE),
    SimpleAlias("violet", ThemePresetId.NEON_ARCADE),
    SimpleAlias("霓虹", ThemePresetId.NEON_ARCADE),
    SimpleAlias("ネオン", ThemePresetId.NEON_ARCADE),
    SimpleAlias("네온", ThemePresetId.NEON_ARCADE),
).sortedByDescending { it.phrase.length }

private val THEME_WORDS = listOf(
    "theme", "themes", "tema", "thème", "thema", "color scheme",
    "colour scheme", "ui", "interface", "design", "skin", "テーマ", "主题",
    "테마", "外观",
)

private val THEME_ACTION_CUES = listOf(
    "make", "set", "change", "switch", "use", "apply", "enable", "turn",
    "customize", "customise", "pon", "cambia", "mettre", "passer", "ändere",
    "andere", "wechsel", "切换", "设置", "바꿔", "set",
)

private val BACKDROP_ALIASES: List<SimpleAlias<XrBackdrop>> = listOf(
    SimpleAlias("passthrough clear", XrBackdrop.PASSTHROUGH_CLEAR),
    SimpleAlias("passthrough", XrBackdrop.PASSTHROUGH_CLEAR),
    SimpleAlias("pass through", XrBackdrop.PASSTHROUGH_CLEAR),
    SimpleAlias("clear backdrop", XrBackdrop.PASSTHROUGH_CLEAR),
    SimpleAlias("real world backdrop", XrBackdrop.PASSTHROUGH_CLEAR),
    SimpleAlias("transparent backdrop", XrBackdrop.PASSTHROUGH_CLEAR),
    SimpleAlias("crimson nebula", XrBackdrop.CRIMSON_NEBULA),
    SimpleAlias("blood nebula", XrBackdrop.CRIMSON_NEBULA),
    SimpleAlias("red nebula", XrBackdrop.CRIMSON_NEBULA),
    SimpleAlias("nebula", XrBackdrop.CRIMSON_NEBULA),
    SimpleAlias("cyber deck", XrBackdrop.CYBER_DECK),
    SimpleAlias("cyberdeck", XrBackdrop.CYBER_DECK),
    SimpleAlias("cyberpunk backdrop", XrBackdrop.CYBER_DECK),
    SimpleAlias("cyber backdrop", XrBackdrop.CYBER_DECK),
    SimpleAlias("midnight cinema", XrBackdrop.MIDNIGHT_CINEMA),
    SimpleAlias("midnight backdrop", XrBackdrop.MIDNIGHT_CINEMA),
    SimpleAlias("midnight theater", XrBackdrop.MIDNIGHT_CINEMA),
    SimpleAlias("orbital ring", XrBackdrop.ORBITAL_RING),
    SimpleAlias("orbit ring", XrBackdrop.ORBITAL_RING),
    SimpleAlias("orbital backdrop", XrBackdrop.ORBITAL_RING),
).sortedByDescending { it.phrase.length }

private val COLOR_WORDS: List<SimpleAlias<String>> = listOf(
    SimpleAlias("crimson", "#FF3B5C"),
    SimpleAlias("red", "#FF3B5C"),
    SimpleAlias("rojo", "#FF3B5C"),
    SimpleAlias("rouge", "#FF3B5C"),
    SimpleAlias("rot", "#FF3B5C"),
    SimpleAlias("红色", "#FF3B5C"),
    SimpleAlias("赤", "#FF3B5C"),
    SimpleAlias("빨강", "#FF3B5C"),
    SimpleAlias("cyan", "#38BDF8"),
    SimpleAlias("teal", "#38BDF8"),
    SimpleAlias("celeste", "#38BDF8"),
    SimpleAlias("青色", "#38BDF8"),
    SimpleAlias("蓝", "#38BDF8"),
    SimpleAlias("blue", "#3B82F6"),
    SimpleAlias("azul", "#3B82F6"),
    SimpleAlias("bleu", "#3B82F6"),
    SimpleAlias("blau", "#3B82F6"),
    SimpleAlias("蓝色", "#3B82F6"),
    SimpleAlias("青", "#3B82F6"),
    SimpleAlias("파랑", "#3B82F6"),
    SimpleAlias("green", "#22C55E"),
    SimpleAlias("verde", "#22C55E"),
    SimpleAlias("vert", "#22C55E"),
    SimpleAlias("grün", "#22C55E"),
    SimpleAlias("绿色", "#22C55E"),
    SimpleAlias("绿", "#22C55E"),
    SimpleAlias("초록", "#22C55E"),
    SimpleAlias("gold", "#F5B942"),
    SimpleAlias("golden", "#F5B942"),
    SimpleAlias("yellow", "#F5B942"),
    SimpleAlias("amarillo", "#F5B942"),
    SimpleAlias("jaune", "#F5B942"),
    SimpleAlias("gelb", "#F5B942"),
    SimpleAlias("金色", "#F5B942"),
    SimpleAlias("金", "#F5B942"),
    SimpleAlias("노랑", "#F5B942"),
    SimpleAlias("purple", "#A78BFA"),
    SimpleAlias("violet", "#A78BFA"),
    SimpleAlias("morado", "#A78BFA"),
    SimpleAlias("紫色", "#A78BFA"),
    SimpleAlias("보라", "#A78BFA"),
    SimpleAlias("pink", "#FF2DAA"),
    SimpleAlias("magenta", "#FF2DAA"),
    SimpleAlias("rosa", "#FF2DAA"),
    SimpleAlias("粉色", "#FF2DAA"),
    SimpleAlias("분홍", "#FF2DAA"),
    SimpleAlias("orange", "#FF7A45"),
    SimpleAlias("naranja", "#FF7A45"),
    SimpleAlias("orange", "#FF7A45"),
    SimpleAlias("橙色", "#FF7A45"),
    SimpleAlias("white", "#FFFFFF"),
    SimpleAlias("blanco", "#FFFFFF"),
    SimpleAlias("blanc", "#FFFFFF"),
    SimpleAlias("weiß", "#FFFFFF"),
    SimpleAlias("白色", "#FFFFFF"),
    SimpleAlias("白", "#FFFFFF"),
    SimpleAlias("하양", "#FFFFFF"),
).sortedByDescending { it.phrase.length }

private fun findColorHex(text: String): String? {
    val hex = HEX_COLOR_RE.find(text)?.value?.uppercase(Locale.ROOT)
    if (hex != null) {
        return if (hex.length == 4) {
            "#" + hex.substring(1).map { "$it$it" }.joinToString("")
        } else {
            hex.take(7)
        }
    }
    for (entry in COLOR_WORDS) {
        if (hasPhrase(text, entry.phrase)) return entry.value
    }
    return null
}

// ═════════════════════════════════════════════════════════════════════════════
// Verb / direction vocabularies
// ═════════════════════════════════════════════════════════════════════════════

private val OPEN_VERBS = listOf(
    "open up", "open", "launch", "start", "show me", "show", "display",
    "bring up", "put up", "fire up", "run", "reopen",
    "abre", "abrir", "lanza", "lanzar", "inicia", "iniciar", "muestra",
    "mostrar", "ouvre", "ouvrir", "lance", "lancer", "démarre", "demarre",
    "affiche", "afficher", "öffne", "öffnen", "oeffne", "starte", "starten",
    "zeige", "anzeigen", "開いて", "開く", "起動して", "起動", "表示して",
    "打开", "开启", "启动", "显示", "열어", "열어줘", "실행", "시작", "보여",
).sortedByDescending { it.length }

private val CLOSE_VERBS = listOf(
    "close", "dismiss", "kill", "quit", "shut down", "shut", "remove", "exit",
    "get rid of", "clear", "cerrar", "cierra", "quita", "fermer", "ferme",
    "schließen", "schliessen", "schließe", "beenden", "entfernen", "閉じて",
    "閉じる", "关闭", "关掉", "退出", "닫아", "닫아줘", "종료",
).sortedByDescending { it.length }

private val FOCUS_VERBS = listOf(
    "focus on", "focus", "bring attention to", "look at", "highlight",
    "enfoca en", "enfoca", "focus sur", "fokussiere", "fokussieren", "zeige fokus auf",
    "フォーカスして", "フォーカス", "聚焦", "聚焦到", "포커스", "포커스해",
).sortedByDescending { it.length }

private val PIN_VERBS = listOf(
    "unpin", "pin", "lock window", "lock",
    "desanclar", "anclar", "fijar", "fija", "desfijar", "désépingler", "épingler",
    "epingler", "fixer", "losmachen", "anheften", "befestigen", "固定を解除",
    "固定", "ピン留め", "고정 해제", "고정",
).sortedByDescending { it.length }

private val MOVE_VERBS = listOf(
    "reposition", "move", "shift", "nudge", "slide", "resize", "scale",
    "enlarge", "shrink", "zoom", "adjust", "stretch", "grow", "expand",
    "reduce", "mueve", "mover", "desplaza", "redimensiona", "agrandar",
    "agranda", "encoger", "acercar", "alejar", "déplace", "deplace",
    "déplacer", "redimensionner", "agrandir", "réduire", "reduire", "verschiebe",
    "verschieben", "bewege", "bewegen", "vergrößere", "vergrößern", "verkleinere",
    "verkleinern", "skaliere", "動かして", "動かす", "移動", "大きくして",
    "大きく", "小さく", "リサイズ", "拡大", "縮小", "移动", "挪动", "放大",
    "缩小", "调整", "이동", "옮겨", "키워", "줄여", "크게", "작게", "조절",
).sortedByDescending { it.length }

private val DIRECTION_PHRASES = listOf(
    "left", "leftward", "to the left", "izquierda", "gauche", "links", "左",
    "왼쪽",
    "right", "rightward", "to the right", "derecha", "droite", "rechts", "右",
    "오른쪽",
    "up", "upward", "higher", "above", "arriba", "haut", "oben", "上", "위",
    "down", "downward", "lower", "below", "abajo", "bas", "unten", "下", "아래",
    "closer", "nearer", "forward", "toward me", "towards me", "come closer",
    "cerca", "acercar", "plus près", "plus pres", "näher", "naher", "近く",
    "近づけて", "靠近", "가까이",
    "farther", "further", "further away", "away", "back", "backward",
    "backwards", "lejos", "alejar", "loin", "arrière", "weiter weg", "entfernt",
    "遠く", "遠ざけて", "远", "멀리", "뒤로",
)

private val SIZE_PHRASES = listOf(
    "bigger", "larger", "maximize", "maximise", "fullscreen", "full screen",
    "enlarge", "grow", "expand", "zoom in", "resize", "scale", "double",
    "double size", "twice as big", "más grande", "mas grande", "agrandir",
    "plus grand", "größer", "großer", "vergrößern", "大きく", "拡大", "放大",
    "키워", "크게",
    "smaller", "minimize", "minimise", "shrink", "reduce", "zoom out",
    "half size", "más pequeño", "mas pequeno", "réduire", "reduire",
    "plus petit", "kleiner", "verkleinern", "小さく", "縮小", "缩小", "줄여",
    "작게",
)

private val CURVE_WORDS = listOf("curve", "curved", "curvature", "bend", "curvar", "courber", "krümmen", "曲げて", "弯曲")

// ═════════════════════════════════════════════════════════════════════════════
// Clause matchers (ordered from most specific to most generic)
// ═════════════════════════════════════════════════════════════════════════════

private const val CAPABILITIES_SPEECH =
    "I work fully offline with 24 spatial commands: open and close apps, focus and arrange windows, " +
        "move, resize and pin panels, switch modes, control dimming, refresh rate, brightness, media and audio, " +
        "launch Blood XR worlds, mutate the XR scene, tune gaming, voice, themes, snapshots, hand rays, " +
        "list windows, and capture spatial moments."

private val CAPABILITY_PHRASES = listOf(
    "what can you do", "what can blood aura do", "what can you help with",
    "what can i say", "what commands", "list commands", "list capabilities",
    "show capabilities", "explain capabilities", "capabilities",
    "what are your capabilities", "what are your commands", "voice commands",
    "command list", "available commands", "supported commands",
    "what do you support", "what can i ask you", "how do i use this",
    "how does blood aura work", "what are your features", "help", "help me",
)

private val CAPABILITY_BLOCKER_CUES = listOf(
    "open", "launch", "close", "dim", "switch", "play", "pause", "resume",
    "volume", "mute", "unmute", "brightness", "refresh", "theme", "capture",
    "record", "save", "load", "move", "resize", "pin", "unpin", "arrange",
    "recenter", "hand rays", "voice", "gaming", "world", "photo", "screenshot",
    "set", "turn", "change", "increase", "decrease", "abre", "cierra", "ouvre",
    "ferme", "öffne", "打开", "关闭", "播放", "保存", "読み込",
)

private fun matchCapabilities(t: String): ParsedClause? {
    if (!hasAnyPhrase(t, CAPABILITY_PHRASES)) return null
    if (hasAnyPhrase(t, CAPABILITY_BLOCKER_CUES)) return null
    if (findAppAlias(t) != null || findWorld(t) != null) return null
    return ParsedClause(
        commands = emptyList(),
        intents = listOf("explain_capabilities"),
        confidence = 0.94f,
        confirmation = CAPABILITIES_SPEECH,
        offlineOnly = true,
    )
}

// ── 23. list_open_windows ────────────────────────────────────────────────────

private val LIST_WINDOW_PHRASES = listOf(
    "list open windows", "list windows", "list apps", "list open apps",
    "list state", "list my windows", "whats open", "what s open", "what is open",
    "whats on screen", "what is on screen", "what windows", "what apps are open",
    "show open windows", "show my windows", "show windows", "show open apps",
    "which windows", "open windows list", "workspace status", "show state",
    "mis ventanas", "que esta abierto", "qué está abierto", "quelles fenetres",
    "quelles fenêtres", "fenster auflisten", "offene fenster", "開いているウィンドウ",
    "ウィンドウ一覧", "打开窗口", "窗口列表", "열린 창", "창 목록", "상태",
)

private fun matchListWindows(t: String): ParsedClause? {
    val matched = hasAnyPhrase(t, LIST_WINDOW_PHRASES) ||
        t == "status" || t == "open windows" || t == "list" ||
        (hasAnyPhrase(t, listOf("list", "show", "whats", "what")) &&
            hasAnyPhrase(t, listOf("window", "windows", "open apps", "state")) &&
            !hasAnyPhrase(t, listOf("theme", "voice", "command", "capabilit")))
    if (!matched) return null
    return ParsedClause(
        commands = listOf(ListOpenWindowsCommand),
        intents = listOf("list_open_windows"),
        confidence = 0.95f,
        confirmation = "Listing your open windows.",
    )
}

// ── 17. start_voice_clone ────────────────────────────────────────────────────

private val CLONE_WORDS = listOf("clone", "cloning", "clonar", "cloner", "klonen", "克隆", "クローン", "복제")
private val VOICE_WORDS = listOf("voice", "voices", "voz", "voix", "stimme", "声音", "声", "목소리")

private fun matchVoiceClone(t: String): ParsedClause? {
    if (!hasAnyPhrase(t, CLONE_WORDS)) return null
    if (!hasAnyPhrase(t, VOICE_WORDS) && !hasPhrase(t, "me")) return null
    val asMatch = Regex("""\b(?:named|called|name it|name|as)\s+(.+)$""").find(t)
    val rawName = asMatch?.groupValues?.get(1)?.let { cleanSnapshotName(it) }.orEmpty()
    val voiceName = rawName.ifBlank { "my-voice" }
    val language = findLanguage(t)
    return ParsedClause(
        commands = listOf(StartVoiceCloneCommand(voiceName = voiceName, language = language)),
        intents = listOf("start_voice_clone"),
        confidence = 0.94f,
        confirmation = "Starting a voice clone named $voiceName.",
    )
}

// ── 24. capture_spatial_moment ───────────────────────────────────────────────

private val PHOTO_WORDS = listOf(
    "photo", "picture", "screenshot", "screen shot", "selfie", "snapshot photo",
    "foto", "fotografía", "fotografia", "photographie", "bild", "写真", "照片",
    "拍照", "截图", "截屏", "사진", "스크린샷",
)
private val CLIP_TRIGGERS = listOf(
    "clip", "video clip", "record", "recording", "reel", "record video",
    "capture video", "take a video", "15 second", "fifteen second", "15 seconds",
    "15s", "clipe", "video", "vidéo", "aufnahme", "aufnehmen", "動画", "録画",
    "视频", "录像", "영상", "녹화",
)
private val CAPTURE_VERBS = listOf(
    "take", "capture", "snap", "shoot", "grab", "record", "save", "tomar",
    "toma", "captura", "capturar", "capturer", "prendre", "aufnehmen", "machen",
    "撮影", "撮って", "拍", "찍어", "캡처",
)

private fun matchCapture(t: String): ParsedClause? {
    if (hasAnyPhrase(t, CLONE_WORDS)) return null

    val hasPhotoWord = hasAnyPhrase(t, PHOTO_WORDS)
    val hasCaptureVerb = hasAnyPhrase(t, CAPTURE_VERBS)
    val exactPhoto = t == "photo" || t == "screenshot" || t == "foto" ||
        t == "写真" || t == "照片" || t == "拍照" || t == "截图" || t == "사진"
    val genericCapture = hasAnyPhrase(
        t,
        listOf("capture spatial moment", "capture moment", "spatial moment", "capture this", "capture"),
    )
    val photoIntent = (hasPhotoWord && (hasCaptureVerb || exactPhoto ||
        hasAnyPhrase(t, listOf("screenshot", "screen shot", "capture", "snap", "截图", "截屏")))) ||
        (genericCapture && !hasAnyPhrase(t, listOf("clip", "record", "recording", "video", "reel", "録画", "录像")))

    val clipVerb = hasAnyPhrase(t, listOf("record", "recording", "clip", "reel", "15 second", "fifteen second", "capture video", "take a video", "video clip", "録画", "录像", "녹화"))
    val genericVideo = hasAnyPhrase(t, listOf("video", "vidéo", "動画", "视频", "영상")) && hasCaptureVerb && !hasPhotoWord
    val clipIntent = (clipVerb && !genericCapture) || genericVideo || (clipVerb && hasAnyPhrase(t, listOf("clip", "record", "recording", "video", "reel", "15 second", "録画", "录像")))

    if (!photoIntent && !clipIntent) return null
    val kind = when {
        photoIntent && !clipVerb -> CaptureKind.PHOTO
        photoIntent && hasAnyPhrase(t, listOf("screenshot", "photo", "picture", "foto", "写真", "照片")) &&
            !hasAnyPhrase(t, listOf("clip", "record", "video", "録画", "录像")) -> CaptureKind.PHOTO
        else -> CaptureKind.CLIP_15S
    }
    val confirmation = if (kind == CaptureKind.PHOTO) {
        "Capturing a spatial photo."
    } else {
        "Recording a 15-second spatial clip."
    }
    return ParsedClause(
        commands = listOf(CaptureSpatialMomentCommand(kind)),
        intents = listOf("capture_spatial_moment"),
        confidence = 0.94f,
        confirmation = confirmation,
    )
}

// ── 18/19. save/load_workspace_snapshot ──────────────────────────────────────

private val SNAPSHOT_CONTEXT_WORDS = listOf(
    "workspace", "workspaces", "snapshot", "snapshots", "preset", "presets",
    "layout", "layouts", "setup", "setups", "arrangement", "escritorio",
    "espace de travail", "arbeitsbereich", "ワークスペース", "工作区", "작업 공간",
)

private val SNAPSHOT_STOP_TOKENS = setOf(
    "save", "load", "restore", "recall", "remember", "store", "workspace",
    "workspaces", "snapshot", "snapshots", "preset", "presets", "layout",
    "layouts", "setup", "setups", "arrangement", "this", "current", "active",
    "my", "the", "a", "an", "please", "as", "named", "called", "name", "it",
    "to", "from", "of", "back", "bring", "open", "switch", "go", "use",
    "guardar", "guarda", "cargar", "carga", "restaurar", "recuperar",
    "sauvegarder", "sauvegarde", "charger", "charge", "restaurer", "rappeler",
    "speichern", "speichere", "laden", "lade", "wiederherstellen", "abrufen",
    "保存", "加载", "读取", "恢复", "保存する", "呼び出す", "セーブ", "読み込み",
    "復元", "저장", "불러오기", "복원", "로드",
)

private fun cleanSnapshotName(raw: String): String {
    var s = raw.trim()
    for (tail in listOf(" please", " por favor", " bitte")) {
        if (s.endsWith(tail)) s = s.removeSuffix(tail).trim()
    }
    return s.trim()
}

private fun extractSnapshotName(t: String, verbs: List<String>): String {
    val asMatch = Regex("""\b(?:as|named|called|name it|name)\s+(.+)$""").find(t)
    if (asMatch != null) {
        val direct = cleanSnapshotName(asMatch.groupValues[1])
        if (direct.isNotBlank()) return direct
    }
    var remainder = stripFillers(t)
    // Remove the verb anywhere it occurs (prefix language variants).
    for (verb in verbs) {
        val idx = indexOfPhrase(remainder, verb)
        if (idx >= 0) {
            remainder = remainder.substring(idx + verb.length).trim()
            break
        }
    }
    val tokens = remainder.split(' ').filter { it.isNotEmpty() && it !in SNAPSHOT_STOP_TOKENS }
    return tokens.joinToString(" ").ifBlank { "default" }
}

private fun matchSaveSnapshot(t: String): ParsedClause? {
    if (!hasAnyPhrase(t, SNAPSHOT_CONTEXT_WORDS)) return null
    val saveVerbs = listOf(
        "save", "remember", "store", "guardar", "guarda", "sauvegarder", "sauvegarde",
        "enregistrer", "enregistre", "speichern", "speichere", "保存", "セーブ", "저장",
    )
    if (!hasAnyPhrase(t, saveVerbs)) return null
    if (hasAnyPhrase(t, listOf("load", "restore", "cargar", "charger", "laden", "加载", "불러오기", "読み込み"))) return null
    val name = extractSnapshotName(t, saveVerbs)
    return ParsedClause(
        commands = listOf(SaveWorkspaceSnapshotCommand(snapshotName = name)),
        intents = listOf("save_workspace_snapshot"),
        confidence = 0.94f,
        confirmation = "Saving workspace snapshot $name.",
    )
}

private fun matchLoadSnapshot(t: String): ParsedClause? {
    if (!hasAnyPhrase(t, SNAPSHOT_CONTEXT_WORDS)) return null
    val loadVerbs = listOf(
        "load", "restore", "recall", "bring back", "cargar", "carga", "restaurar",
        "recuperar", "charger", "charge", "restaurer", "rappeler", "laden", "lade",
        "wiederherstellen", "abrufen", "加载", "读取", "恢复", "呼び出す", "読み込み",
        "復元", "불러오기", "복원", "로드",
    )
    val openWorkspaceCues = listOf("open", "switch to", "go to", "use", "abre", "ouvre", "öffne", "打开", "열어")
    val hasLoadVerb = hasAnyPhrase(t, loadVerbs)
    val hasOpenCue = hasAnyPhrase(t, openWorkspaceCues)
    if (!hasLoadVerb && !hasOpenCue) return null
    if (!hasLoadVerb && hasAnyPhrase(t, saveVerbsForLoadGuard)) return null
    val verbs = if (hasLoadVerb) loadVerbs else openWorkspaceCues
    val name = extractSnapshotName(t, verbs)
    return ParsedClause(
        commands = listOf(LoadWorkspaceSnapshotCommand(snapshotName = name)),
        intents = listOf("load_workspace_snapshot"),
        confidence = 0.94f,
        confirmation = "Loading workspace snapshot $name.",
    )
}

private val saveVerbsForLoadGuard = listOf("save", "remember", "store", "guardar", "sauvegarder", "speichern", "保存", "저장")

// ── 20. recenter_space ───────────────────────────────────────────────────────

private val RECENTER_PHRASES = listOf(
    "recenter", "re centre", "recenter space", "recenter view", "recenter everything",
    "reset view", "reset my view", "reset position", "reset orientation",
    "reset workspace", "reset space", "reset everything", "center view",
    "center my view", "center workspace", "center space", "center everything",
    "recentrar", "recentrer", "zentrieren", "neu zentrieren", "中央に戻",
    "位置をリセット", "リセット", "重置视角", "重置", "回到中心", "중앙 정렬", "초기화",
)

private fun matchRecenter(t: String): ParsedClause? {
    if (!hasAnyPhrase(t, RECENTER_PHRASES)) return null
    val includePinned = hasAnyPhrase(
        t,
        listOf(
            "including pinned", "with pinned", "pinned too", "and pinned",
            "including the pinned", "everything", "all windows", "all panels",
            "incluyendo fijadas", "avec les epinglees", "avec les épinglées",
            "inklusive angeheftete", "ピン留めも", "包括固定", "고정된 창도",
        ),
    )
    return ParsedClause(
        commands = listOf(RecenterSpaceCommand(includePinned = includePinned)),
        intents = listOf("recenter_space"),
        confidence = 0.95f,
        confirmation = if (includePinned) {
            "Recentering your workspace, including pinned windows."
        } else {
            "Recentering your workspace."
        },
    )
}

// ── 13. launch_blood_xr_world ────────────────────────────────────────────────

private val LAUNCH_WORLD_VERBS = listOf(
    "launch", "start", "enter", "open", "load", "play", "run", "jump into",
    "jump in", "step inside", "step into", "take me to", "take me into", "teleport to", "teleport", "go to", "begin", "visit",
    "lanza", "lanzar", "inicia", "iniciar", "entra", "entrar", "abre", "abrir",
    "juega", "ouvre", "ouvrir", "lance", "lancer", "entre", "entrer", "joue",
    "öffne", "öffnen", "starte", "starten", "betrete", "spiele", "起動", "開いて",
    "入って", "プレイ", "进入", "打开", "启动", "玩", "열어", "시작", "들어가",
)

private val WORLD_WORDS = listOf(
    "world", "xr world", "blood xr", "xr", "mundo", "monde", "welt", "ワールド",
    "世界", "월드",
)

private val NON_LAUNCH_WORDS = listOf(
    "close", "dismiss", "kill", "quit", "shut", "remove", "pin", "unpin",
    "focus", "move", "resize", "make", "volume", "mute", "dim", "brightness",
    "theme", "list", "save", "capture", "record", "photo", "screenshot",
    "arrange", "layout", "recenter", "reset", "voice", "persona", "clone",
    "dimming", "refresh", "brightness", "settings", "profile", "gaming",
)

private val STRONG_LAUNCH_VERBS = listOf("launch", "start", "enter", "jump into", "jump in", "teleport", "lanza", "inicia", "entra", "lance", "entre", "starte", "起動", "进入", "启动", "열어", "시작")

private fun matchLaunchWorld(t: String): ParsedClause? {
    val world = findWorld(t) ?: return null
    val hasLaunchVerb = hasAnyPhrase(t, LAUNCH_WORLD_VERBS)
    val hasWorldWord = hasAnyPhrase(t, WORLD_WORDS)
    if (!hasLaunchVerb && !hasWorldWord) return null
    if (hasAnyPhrase(t, listOf("mode", "modo", "modus", "モード", "模式", "모드")) && !hasWorldWord) {
        if (hasAnyPhrase(t, listOf("gaming", "game", "cinema", "focus", "party", "command"))) return null
    }
    if (hasAnyPhrase(t, NON_LAUNCH_WORDS) && !hasAnyPhrase(t, STRONG_LAUNCH_VERBS)) return null
    val immersive = hasAnyPhrase(t, listOf("immersive", "immerive", "immersion", "full immersion", "vr mode", "step inside", "step into", "take me to", "take me into", "inmersivo", "immersif", "immersiv", "イマーシブ", "沉浸", "몰입")) &&
        !hasAnyPhrase(t, listOf("non immersive", "non-immersive", "windowed", "not immersive", "without immersion"))
    return ParsedClause(
        commands = listOf(LaunchBloodXrWorldCommand(worldId = world.worldId, immersive = immersive)),
        intents = listOf("launch_blood_xr_world"),
        confidence = 0.96f,
        confirmation = "Launching ${BloodXrCatalog.titleFor(world.worldId)}.",
    )
}

// ── 15. gaming_profile ───────────────────────────────────────────────────────

private val CROSSHAIR_PHRASES = listOf(
    "crosshair", "cross hair", "crosshair hud", "aim reticle", "reticle",
    "mira", "réticule", "reticule", "fadenkreuz", "照準", "准星", "조준선",
)
private val FPS_OVERLAY_PHRASES = listOf(
    "fps overlay", "fps counter", "fps hud", "fps display", "show fps",
    "frame counter", "contador de fps", "compteur fps", "fps anzeige",
    "fps 表示", "帧率显示", "fps 표시",
)
private val LOW_LATENCY_PHRASES = listOf(
    "low latency", "low latency mode", "latency mode", "baja latencia",
    "faible latence", "niedrige latenz", "低遅延", "低延迟", "저지연",
)
private val DP_IN_PHRASES = listOf(
    "dp in", "dpin", "usb c dp", "usb c", "console input", "external display",
    "capture input", "entrada dp", "entrée dp", "dp eingang", "dp入力",
    "dp输入", "dp 입력",
)
private val PROFILE_PHRASES = listOf(
    "gaming profile", "game profile", "gaming hud", "gaming settings",
    "gaming overlay", "gamer profile", "perfil gamer", "profil de jeu",
    "gaming profil", "ゲーミングプロファイル", "游戏配置", "게이밍 프로필",
)

private fun matchGamingProfile(t: String): ParsedClause? {
    val profile = hasAnyPhrase(t, PROFILE_PHRASES)
    val crosshair = hasAnyPhrase(t, CROSSHAIR_PHRASES)
    val fps = hasAnyPhrase(t, FPS_OVERLAY_PHRASES)
    val lowLatency = hasAnyPhrase(t, LOW_LATENCY_PHRASES)
    val dpIn = hasAnyPhrase(t, DP_IN_PHRASES)
    if (!profile && !crosshair && !fps && !lowLatency && !dpIn) return null

    if (!profile && !crosshair && !fps && !lowLatency && dpIn &&
        hasAnyPhrase(t, listOf("open", "launch", "start", "show", "bring up", "put up", "display"))
    ) {
        return null // "open dp in" is handled as open_app
    }
    if (hasAnyPhrase(t, listOf("open", "launch")) && !hasAnyPhrase(t, listOf("profile", "hud", "overlay", "crosshair", "low latency", "fps", "enable", "disable", "turn on", "turn off", "toggle", "set"))) {
        return null
    }

    val enabled = parseOnOff(t, default = true)
    val command = if (profile && !crosshair && !fps && !lowLatency && !dpIn) {
        GamingProfileCommand(
            dpInEnabled = enabled,
            lowLatencyMode = enabled,
            fpsOverlay = enabled,
            crosshairHud = enabled,
        )
    } else {
        GamingProfileCommand(
            dpInEnabled = if (dpIn) enabled else null,
            lowLatencyMode = if (lowLatency) enabled else null,
            fpsOverlay = if (fps) enabled else null,
            crosshairHud = if (crosshair) enabled else null,
        )
    }
    return ParsedClause(
        commands = listOf(command),
        intents = listOf("gaming_profile"),
        confidence = 0.92f,
        confirmation = if (enabled) "Gaming profile updated." else "Gaming profile features disabled.",
    )
}

// ── 16. set_voice_persona ────────────────────────────────────────────────────

private val VOICE_TRIGGER_PHRASES = listOf(
    "voice", "voz", "voix", "stimme", "声音", "声", "목소리", "speak", "speaking",
    "talk", "talking", "habla", "hablar", "parle", "parler", "sprechen", "language",
    "idioma", "langue", "sprache", "语言", "言語", "언어", "accent",
)
private val RATE_PHRASES = listOf(
    "speak faster", "talk faster", "speak slower", "talk slower", "faster",
    "slower", "speed up", "slow down", "speech rate", "voice speed",
    "speaking rate", "speaking speed", "speech speed", "habla mas rapido",
    "habla más rápido", "más despacio", "mas despacio", "parle plus vite",
    "plus lentement", "schneller", "langsamer", "速く", "遅く", "快一点",
    "慢一点", "빨리", "천천히",
)
private val SPATIAL_CAPTION_PHRASES = listOf(
    "spatial captions", "spatial caption", "live captions", "live caption",
    "3d captions", "空间字幕", "空間キャプション", "공간 캡션",
)

private fun matchVoicePersona(t: String): ParsedClause? {
    val hasVoiceTrigger = hasAnyPhrase(t, VOICE_TRIGGER_PHRASES)
    val voiceId = findVoiceId(t)
    val language = findLanguage(t)
    val captions = hasAnyPhrase(t, SPATIAL_CAPTION_PHRASES)
    val rateCue = hasAnyPhrase(t, RATE_PHRASES)

    val voiceSelected = voiceId != null && (
        hasVoiceTrigger || hasAnyPhrase(
            t,
            listOf("use", "switch to", "change to", "set", "make it", "habla como", "parle comme"),
        )
    )
    val languageSelected = language != null && (
        hasVoiceTrigger || hasAnyPhrase(t, listOf("in ", "switch language", "set language", "change language", "language to"))
    )
    val rateSelected = rateCue && hasAnyPhrase(t, VOICE_WORDS + listOf("speak", "talk", "speaking", "talking", "habla", "parle", "sprechen"))
    if (!voiceSelected && !languageSelected && !captions && !rateSelected) return null

    val rate = if (rateSelected) extractSpeechRate(t) else null
    val spatialCaptions = if (captions) parseOnOff(t, default = true) else null
    if (voiceId == null && language == null && rate == null && spatialCaptions == null) return null

    val parts = ArrayList<String>()
    if (voiceSelected) parts.add("Switching voice to ${NeuVoiceCatalog.labelFor(voiceId!!)}.")
    if (languageSelected) parts.add("Language set to ${languageName(language!!)}.")
    if (rate != null) parts.add("Speech rate set to ${rate}x.")
    if (spatialCaptions != null) parts.add("Spatial captions ${if (spatialCaptions) "on" else "off"}.")
    return ParsedClause(
        commands = listOf(
            SetVoicePersonaCommand(
                voiceId = if (voiceSelected) voiceId else null,
                language = if (languageSelected) language else null,
                speechRate = rate,
                spatialCaptions = spatialCaptions,
            ),
        ),
        intents = listOf("set_voice_persona"),
        confidence = 0.93f,
        confirmation = parts.joinToString(" "),
    )
}

private fun extractSpeechRate(t: String): Float {
    val explicit = Regex("""(?:rate|speed)\D{0,6}(\d+(?:\.\d+)?)""").find(t)?.groupValues?.get(1)?.toFloatOrNull()
    if (explicit != null) return explicit.coerceIn(0.5f, 2.0f)
    if (hasAnyPhrase(t, listOf("faster", "speed up", "quicker", "rapido", "rápido", "vite", "schneller", "速く", "快一点", "빨리"))) return 1.25f
    if (hasAnyPhrase(t, listOf("slower", "slow down", "despacio", "lentement", "langsamer", "遅く", "慢一点", "천천히"))) return 0.8f
    if (hasAnyPhrase(t, listOf("normal speed", "normal rate", "default speed", "reset speed"))) return 1.0f
    return 1.0f
}

private fun languageName(code: String): String = when (code) {
    "en" -> "English"
    "en-GB" -> "British English"
    "fr" -> "French"
    "de" -> "German"
    "es" -> "Spanish"
    "pt" -> "Portuguese"
    "it" -> "Italian"
    "ko" -> "Korean"
    "zh" -> "Chinese"
    "ja" -> "Japanese"
    else -> code
}

// ── 22. customize_theme ──────────────────────────────────────────────────────

private fun findThemeAlias(text: String): SimpleAlias<ThemePresetId>? {
    for (entry in THEME_ALIASES) {
        if (hasPhrase(text, entry.phrase)) return entry
    }
    return null
}

private fun extractUnitAfter(t: String, anchors: List<String>): Float? {
    val pattern = Regex("""(?:${anchors.joinToString("|") { Regex.escape(it) }})\D{0,12}(\d+(?:\.\d+)?)\s*(%?)""")
    val match = pattern.find(t) ?: return null
    val value = match.groupValues[1].toFloatOrNull() ?: return null
    val percent = match.groupValues[2] == "%" || value > 1.0001f
    return if (percent) (value / 100f).coerceIn(0f, 1f) else value.coerceIn(0f, 1f)
}

private fun matchTheme(t: String): ParsedClause? {
    val themeWord = hasAnyPhrase(t, THEME_WORDS)
    val actionCue = hasAnyPhrase(t, THEME_ACTION_CUES)
    val glowMention = hasPhrase(t, "border glow") || (hasPhrase(t, "glow") && (hasNumber(t) || hasAnyPhrase(t, listOf("on", "off", "max", "full", "half"))))
    val opacityMention = hasPhrase(t, "panel opacity") || hasPhrase(t, "opacity") ||
        hasAnyPhrase(t, listOf("transparent panels", "translucent panels", "opaque panels", "see through panels"))
    val presetEntry = findThemeAlias(t)

    val distinctivePreset = presetEntry != null && hasAnyPhrase(
        t,
        listOf("blood crimson", "prism cyan", "obsidian gold", "pure minimal", "neon arcade", "crimson", "prism", "obsidian", "neon"),
    )
    val presetAccepted = presetEntry != null && (
        themeWord || actionCue ||
            t == presetEntry.phrase ||
            distinctivePreset && (themeWord || actionCue || t.split(' ').size <= 2)
        )
    if (!glowMention && !opacityMention && !presetAccepted) return null

    val borderGlow = if (glowMention) {
        extractUnitAfter(t, listOf("border glow", "glow"))
            ?: when {
                hasAnyPhrase(t, listOf("off", "disable", "hidden", "apagar", "aus")) -> 0f
                hasAnyPhrase(t, listOf("on", "enable", "max", "full", "bright", "encender")) -> 1f
                hasPhrase(t, "half") -> 0.5f
                else -> 0.5f
            }
    } else {
        null
    }
    val panelOpacity = if (opacityMention) {
        extractUnitAfter(t, listOf("panel opacity", "opacity"))
            ?: when {
                hasAnyPhrase(t, listOf("transparent", "translucent", "see through", "glass")) -> 0.5f
                hasAnyPhrase(t, listOf("opaque", "solid", "invisible")) ->
                    if (hasPhrase(t, "invisible")) 0f else 1f
                else -> 0.5f
            }
    } else {
        null
    }
    val preset = if (presetAccepted) presetEntry?.value else null
    if (preset == null && borderGlow == null && panelOpacity == null) return null

    val confirmation = when {
        preset != null -> "Theme set to ${preset.label}."
        else -> "Theme updated."
    }
    return ParsedClause(
        commands = listOf(
            CustomizeThemeCommand(
                preset = preset,
                borderGlow = borderGlow,
                panelOpacity = panelOpacity,
            ),
        ),
        intents = listOf("customize_theme"),
        confidence = 0.92f,
        confirmation = confirmation,
    )
}

// ── 4. arrange_workspace ─────────────────────────────────────────────────────

private val ARRANGE_TRIGGERS = listOf(
    "arrange", "rearrange", "arrange workspace", "organize", "organise", "tile",
    "layout", "workspace layout", "set layout", "change layout", "reorder",
    "align windows", "grid layout", "arrange windows", "organizar", "organiser",
    "anordnen", "verteilen", "kacheln", "整列", "並べ替え", "布局", "排列", "정렬",
)

private val ARRANGE_GUARD_OPEN = listOf("open", "launch", "close", "play", "capture")

private fun matchArrangeWorkspace(t: String): ParsedClause? {
    if (!hasAnyPhrase(t, ARRANGE_TRIGGERS)) return null
    if (hasAnyPhrase(t, ARRANGE_GUARD_OPEN) && !hasAnyPhrase(t, listOf("arrange", "layout", "tile", "organize", "organise"))) return null

    val layout = when {
        hasAnyPhrase(t, listOf("stacked focus", "stacked", "focus layout", "single column", "stacked_focus")) -> WorkspaceLayout.STACKED_FOCUS
        hasAnyPhrase(t, listOf("gaming cockpit", "cockpit", "gaming layout", "gaming_cockpit")) -> WorkspaceLayout.GAMING_COCKPIT
        hasAnyPhrase(t, listOf("carousel ring", "carousel", "ring layout", "ring", "circle", "carousel_ring")) -> WorkspaceLayout.CAROUSEL_RING
        hasAnyPhrase(t, listOf("tiered wall", "tiered", "wall", "grid", "tiered_wall")) -> WorkspaceLayout.TIERED_WALL
        hasAnyPhrase(t, listOf("cinema hero", "cinema layout", "theater layout", "theatre layout", "cinema_hero")) -> WorkspaceLayout.CINEMA_HERO
        hasAnyPhrase(t, listOf("panoramic arc", "panoramic", "panorama", "arc", "semi circle", "semicircle", "panoramic_arc")) -> WorkspaceLayout.PANORAMIC_ARC
        else -> WorkspaceLayout.PANORAMIC_ARC
    }

    val radius = extractArrangementRadius(t)
    val curvature = extractCurvature(t)
    val deltas = ArrayList<String>()
    if (radius != null) deltas.add("radius ${radius}m")
    if (curvature != null) deltas.add("curvature ${curvature} degrees")
    val suffix = if (deltas.isEmpty()) "" else " (${deltas.joinToString(", ")})"
    return ParsedClause(
        commands = listOf(
            ArrangeWorkspaceCommand(
                layout = layout,
                radiusMeters = radius,
                curvatureDeg = curvature,
            ),
        ),
        intents = listOf("arrange_workspace"),
        confidence = 0.93f,
        confirmation = "Arranging windows in ${layout.label}$suffix.",
    )
}

private fun extractArrangementRadius(t: String): Float? {
    val patterns = listOf(
        Regex("""(?:radius|distance|distance of)\s*(?:of|to|at|=)?\s*(\d+(?:\.\d+)?)\s*(?:m|meter|meters|metre|metres)?"""),
        Regex("""(\d+(?:\.\d+)?)\s*(?:m|meter|meters|metre|metres)\s*(?:away|radius|out)?"""),
    )
    for (pattern in patterns) {
        val match = pattern.find(t) ?: continue
        val value = match.groupValues[1].toFloatOrNull() ?: continue
        return value.coerceIn(1.0f, 4.5f)
    }
    return null
}

private val CURVATURE_PATTERNS = listOf(
    Regex("""(?:curvature|curve|curved|bend)\D{0,10}(\d+(?:\.\d+)?)"""),
    Regex("""(\d+(?:\.\d+)?)\s*(?:degree|degrees|deg)\s*(?:curve|curvature|curved|bend)"""),
    Regex("""(\d+(?:\.\d+)?)\s*(?:degree|degrees|deg)"""),
)

private fun extractCurvature(t: String, allowBareDegrees: Boolean = false): Float? {
    for ((index, pattern) in CURVATURE_PATTERNS.withIndex()) {
        if (index == 2 && !allowBareDegrees) continue
        val match = pattern.find(t) ?: continue
        val value = match.groupValues[1].toFloatOrNull() ?: continue
        return value.coerceIn(0f, 60f)
    }
    return null
}

// ── 21. toggle_hand_rays ─────────────────────────────────────────────────────

private val RAY_WORDS = listOf(
    "hand rays", "hand ray", "hand tracking", "hand laser", "hand lasers",
    "pointer rays", "ray visibility", "hand pointers", "hand tracking rays",
    "rayos de mano", "rayons de main", "handstrahlen", "ハンドレイ", "手部射线",
    "핸드 레이",
)

private val PALM_MENU_WORDS = listOf("palm menu", "palette menu", "palm ui", "menu en palma", "menu paume", "handflächenmenü", "パームメニュー", "手掌菜单", "팜 메뉴")
private val PUCK_WORDS = listOf("puck", "laser pointer", "laser mode", "pointer mode", "touchpad mode", "trackpad mode", "scroll wheel", "scroll mode")
private val LEFT_HAND_WORDS = listOf("left", "left hand", "izquierda", "gauche", "links", "左", "왼쪽")
private val RIGHT_HAND_WORDS = listOf("right", "right hand", "derecha", "droite", "rechts", "右", "오른쪽")

private fun matchHandRays(t: String): ParsedClause? {
    val rayMention = hasAnyPhrase(t, RAY_WORDS)
    val palmMention = hasAnyPhrase(t, PALM_MENU_WORDS) || (hasPhrase(t, "palm") && hasAnyPhrase(t, listOf("menu", "hand")))
    val puckMention = hasAnyPhrase(t, PUCK_WORDS)
    if (!rayMention && !palmMention && !puckMention) return null

    val parts = ArrayList<String>()
    val raysVisible = if (rayMention) parseOnOff(t, default = true).also { value ->
        parts.add("Hand rays ${if (value) "on" else "off"}.")
    } else {
        null
    }

    val palmMenuHand = if (palmMention) {
        val hasLeft = hasAnyPhrase(t, LEFT_HAND_WORDS)
        val hasRight = hasAnyPhrase(t, RIGHT_HAND_WORDS)
        val hasBoth = hasAnyPhrase(t, listOf("both", "both hands", "ambas", "les deux", "beide", "両方", "双手", "양손"))
        when {
            hasBoth || (hasLeft && hasRight) -> PalmMenuHand.BOTH
            hasLeft -> PalmMenuHand.LEFT
            hasRight -> PalmMenuHand.RIGHT
            else -> null
        }?.also { hand ->
            parts.add("Palm menu set to ${hand.wire} hand.")
        }
    } else {
        null
    }

    val puckMode = if (puckMention) {
        when {
            hasAnyPhrase(t, listOf("laser pointer", "laser", "pointer")) -> PuckTouchpadMode.LASER_POINTER
            hasAnyPhrase(t, listOf("scroll wheel", "scroll")) -> PuckTouchpadMode.SCROLL_WHEEL
            hasAnyPhrase(t, listOf("trackpad", "touchpad")) -> PuckTouchpadMode.TRACKPAD
            else -> null
        }?.also { mode ->
            parts.add("Puck mode set to ${mode.label}.")
        }
    } else {
        null
    }

    if (raysVisible == null && palmMenuHand == null && puckMode == null) return null
    return ParsedClause(
        commands = listOf(
            ToggleHandRaysCommand(
                raysVisible = raysVisible,
                palmMenuHand = palmMenuHand,
                puckTouchpadMode = puckMode,
            ),
        ),
        intents = listOf("toggle_hand_rays"),
        confidence = 0.92f,
        confirmation = parts.joinToString(" "),
    )
}

// ── 14. mutate_xr_scene ──────────────────────────────────────────────────────

private fun matchXrScene(t: String): ParsedClause? {
    val sceneMention = hasAnyPhrase(
        t,
        listOf(
            "xr scene", "scene", "backdrop", "background", "accent color",
            "accent colour", "accent", "grid intensity", "grid", "ambient particles",
            "particles", "passthrough", "pass through",
        ),
    ) || findBackdropAlias(t) != null
    if (!sceneMention) return null

    var accentColorHex: String? = null
    if (hasAnyPhrase(t, listOf("accent", "scene color", "scene colour", "xr color", "xr colour", "neon color", "neon colour")) || HEX_COLOR_RE.containsMatchIn(t)) {
        accentColorHex = findColorHex(t)
    }

    var gridIntensity: Float? = null
    if (hasPhrase(t, "grid")) {
        val numeric = extractUnitAfter(t, listOf("grid intensity", "grid strength", "grid"))
        gridIntensity = when {
            numeric != null -> numeric
            hasAnyPhrase(t, listOf("grid off", "disable grid", "hide grid", "grid hidden", "turn off grid", "grid zero")) -> 0f
            hasAnyPhrase(t, listOf("grid on", "enable grid", "show grid", "grid max", "maximum grid", "full grid", "turn on grid")) -> 1f
            hasAnyPhrase(t, listOf("increase grid", "raise grid", "boost grid", "stronger grid", "more grid", "higher grid")) -> 0.8f
            hasAnyPhrase(t, listOf("decrease grid", "lower grid", "reduce grid", "weaker grid", "less grid")) -> 0.2f
            hasAnyPhrase(t, listOf("grid intensity", "grid strength")) -> 0.5f
            else -> null
        }
    }

    var ambientParticles: Boolean? = null
    if (hasPhrase(t, "particles") || hasPhrase(t, "particle")) {
        ambientParticles = parseOnOff(t, default = true)
    }

    var backdrop: XrBackdrop? = null
    if (hasAnyPhrase(t, listOf("passthrough", "pass through"))) {
        backdrop = if (hasAnyPhrase(t, listOf("off", "disable", "turn off", "hide", "stop", "apagar", "desactivar"))) {
            XrBackdrop.CRIMSON_NEBULA
        } else {
            XrBackdrop.PASSTHROUGH_CLEAR
        }
    } else {
        backdrop = findBackdropAlias(t)?.value
    }

    if (accentColorHex == null && gridIntensity == null && ambientParticles == null && backdrop == null) return null
    val parts = ArrayList<String>()
    if (accentColorHex != null) parts.add("Accent color set to $accentColorHex.")
    if (gridIntensity != null) parts.add("Grid intensity set to $gridIntensity.")
    if (ambientParticles != null) parts.add("Ambient particles ${if (ambientParticles) "on" else "off"}.")
    if (backdrop != null) parts.add("XR backdrop set to ${backdrop.label}.")
    return ParsedClause(
        commands = listOf(
            MutateXrSceneCommand(
                accentColorHex = accentColorHex,
                gridIntensity = gridIntensity,
                ambientParticles = ambientParticles,
                backdrop = backdrop,
            ),
        ),
        intents = listOf("mutate_xr_scene"),
        confidence = 0.92f,
        confirmation = parts.joinToString(" "),
    )
}

private fun findBackdropAlias(text: String): SimpleAlias<XrBackdrop>? {
    for (entry in BACKDROP_ALIASES) {
        if (hasPhrase(text, entry.phrase)) return entry
    }
    return null
}

// ── 7. switch_mode ───────────────────────────────────────────────────────────

private fun matchSwitchMode(t: String): ParsedClause? {
    val hasModeWord = hasAnyPhrase(t, MODE_WORDS)
    val hasSwitchCue = hasAnyPhrase(t, SWITCH_ACTION_CUES)
    for (entry in MODE_ALIASES) {
        if (!hasPhrase(t, entry.phrase)) continue
        val exact = t == entry.phrase || t == "${entry.phrase} now"
        // "focus on youtube" / "gaming audio" etc. must not be hijacked by a bare alias.
        if (!hasModeWord && !hasSwitchCue && !exact) continue
        if (entry.phrase == "focus" && t.startsWith("focus ") && !hasModeWord && !hasSwitchCue) continue
        if (entry.phrase == "focus" && hasAnyPhrase(t, listOf("focus on", "focus into", "focus window"))) continue
        return ParsedClause(
            commands = listOf(SwitchModeCommand(entry.value)),
            intents = listOf("switch_mode"),
            confidence = 0.96f,
            confirmation = "Switching to ${entry.value.label}.",
        )
    }
    return null
}

// ── 6. pin_window ────────────────────────────────────────────────────────────

private fun matchPin(t: String): ParsedClause? {
    val verbRest = findVerbRest(t, PIN_VERBS) ?: return null
    val unpin = hasAnyPhrase(t, listOf("unpin", "unlock", "desanclar", "desfijar", "désépingler", "losmachen", "固定を解除", "고정 해제"))
    val anchorMode = when {
        hasAnyPhrase(t, listOf("body follow", "body", "follow me", "follows me", "seguir", "suivre", "folgen", "フォローミー", "跟随", "따라와")) -> AnchorMode.BODY_FOLLOW
        hasAnyPhrase(t, listOf("head hud", "head-hud", "hud", "head locked", "head lock", "head-locked", "cabeza", "tête", "kopf", "ヘッド", "头部", "헤드")) -> AnchorMode.HEAD_HUD
        else -> AnchorMode.WORLD_6DOF
    }
    val windowId = extractWindowIdNumber(t)
        ?: findAppAlias(verbRest)?.target
        ?: findAppAlias(t)?.target
        ?: "active"
    val label = if (unpin) "Unpinning the window." else "Pinning to ${anchorMode.label}."
    return ParsedClause(
        commands = listOf(PinWindowCommand(windowId = windowId, anchorMode = anchorMode)),
        intents = listOf("pin_window"),
        confidence = 0.9f,
        confirmation = label,
    )
}

// ── 5. move_resize_window ────────────────────────────────────────────────────

private fun matchMoveResize(t: String): ParsedClause? {
    val moveWord = hasAnyPhrase(t, MOVE_VERBS)
    val sizeWord = hasAnyPhrase(t, SIZE_PHRASES)
    val directionWord = hasAnyPhrase(t, DIRECTION_PHRASES)
    val curveNumber = hasNumber(t) && hasAnyPhrase(t, CURVE_WORDS)
    val curveExplicit = hasAnyPhrase(t, CURVE_WORDS) && hasAnyPhrase(t, listOf("curve it", "bend it", "curve the window", "bend the window", "curve window"))
    val curveCue = curveNumber || curveExplicit
    val makeCue = hasAnyPhrase(t, listOf("make", "move", "shift", "bring", "pull", "push", "nudge", "slide", "resize", "scale"))
    val bareDirection = t in setOf("bigger", "smaller", "larger", "closer", "farther", "further", "nearer", "maximize", "minimize", "shrink", "enlarge")

    val triggered = sizeWord || curveCue || (moveWord && directionWord) ||
        (makeCue && (directionWord || sizeWord)) || bareDirection
    if (!triggered) return null
    // Never hijack a plain "open/close ..." utterance.
    if (hasAnyPhrase(t, listOf("open", "launch", "close", "play", "pause", "theme", "capture", "save", "load")) &&
        !moveWord && !sizeWord && !directionWord && !sizeWord
    ) return null

    val hasLeft = hasAnyPhrase(t, listOf("left", "leftward", "izquierda", "gauche", "links", "左", "왼쪽"))
    val hasRight = hasAnyPhrase(t, listOf("right", "rightward", "derecha", "droite", "rechts", "右", "오른쪽"))
    val hasUp = hasAnyPhrase(t, listOf("up", "upward", "higher", "above", "arriba", "haut", "oben", "上", "위"))
    val hasDown = hasAnyPhrase(t, listOf("down", "downward", "lower", "below", "abajo", "bas", "unten", "下", "아래"))
    val hasCloser = hasAnyPhrase(t, listOf("closer", "nearer", "forward", "toward me", "towards me", "come closer", "cerca", "acercar", "plus près", "plus pres", "näher", "naher", "近く", "近づけて", "靠近", "가까이"))
    val hasFarther = hasAnyPhrase(t, listOf("farther", "further", "further away", "away", "back", "backward", "backwards", "lejos", "alejar", "loin", "arrière", "weiter weg", "entfernt", "遠く", "遠ざけて", "远", "멀리", "뒤로"))

    val distance = extractDistanceMeters(t)
    val little = hasAnyPhrase(t, listOf("a little", "slightly", "a bit", "un poco", "un peu", "ein wenig", "少し", "一点", "조금"))
    val lots = hasAnyPhrase(t, listOf("a lot", "much", "far", "way", "mucho", "beaucoup", "viel", "たくさん", "很多", "많이"))
    val baseStep = when {
        distance != null -> distance
        little -> 0.12f
        lots -> 0.6f
        else -> 0.3f
    }

    var x: Float? = null
    var y: Float? = null
    var z: Float? = null
    if (hasLeft && !hasRight) x = -baseStep
    if (hasRight && !hasLeft) x = baseStep
    if (hasUp && !hasDown) y = minOf(baseStep, 0.3f).coerceAtLeast(0.1f)
    if (hasDown && !hasUp) y = -minOf(baseStep, 0.3f).coerceAtLeast(0.1f)
    val depthStep = if (distance != null) distance else if (little) 0.12f else if (lots) 0.5f else 0.25f
    if (hasCloser && !hasFarther) z = -depthStep
    if (hasFarther && !hasCloser) z = depthStep

    var scale: Float? = null
    val percent = PERCENT_RE.find(t)?.groupValues?.get(1)?.toFloatOrNull()
    val resizeIntent = sizeWord || hasAnyPhrase(t, listOf("resize", "scale", "make it", "size"))
    if (percent != null && (resizeIntent || (!hasLeft && !hasRight && !hasUp && !hasDown && !hasCloser && !hasFarther))) {
        scale = (percent / 100f).coerceIn(0.4f, 3.0f)
    }
    if (scale == null) {
        val explicitScale = Regex("""(?:scale|resize|size)\s*(?:to|at|=)?\s*(\d+(?:\.\d+)?)""").find(t)?.groupValues?.get(1)?.toFloatOrNull()
            ?: Regex("""(\d+(?:\.\d+)?)\s*(?:x|times)\b""").find(t)?.groupValues?.get(1)?.toFloatOrNull()
        if (explicitScale != null && (resizeIntent || explicitScale > 0.1f)) {
            scale = explicitScale.coerceIn(0.4f, 3.0f)
        }
    }
    if (scale == null && sizeWord) {
        scale = when {
            hasAnyPhrase(t, listOf("smaller", "minimize", "minimise", "shrink", "reduce", "zoom out", "half size", "más pequeño", "mas pequeno", "réduire", "reduire", "plus petit", "kleiner", "verkleinern", "小さく", "縮小", "缩小", "줄여", "작게")) -> 0.8f
            hasAnyPhrase(t, listOf("maximize", "maximise", "fullscreen", "full screen", "double", "double size", "twice as big")) -> 2.0f
            else -> 1.25f
        }
        if (hasPhrase(t, "half") && hasAnyPhrase(t, listOf("size", "big", "scale"))) scale = 0.5f
        if (hasAnyPhrase(t, listOf("minimize", "minimise"))) scale = 0.5f
    }

    var curveDeg: Float? = null
    if (curveCue) {
        curveDeg = extractCurvature(t) ?: 20f
    }

    if (x == null && y == null && z == null && scale == null && curveDeg == null) return null

    val windowId = extractWindowIdNumber(t)
        ?: findAppAlias(t)?.target
        ?: "active"

    val parts = ArrayList<String>()
    if (x != null && x < 0) parts.add("left") else if (x != null) parts.add("right")
    if (y != null && y > 0) parts.add("up") else if (y != null) parts.add("down")
    if (z != null && z < 0) parts.add("closer") else if (z != null) parts.add("farther")
    if (scale != null) parts.add("scale ${scale}x")
    if (curveDeg != null) parts.add("curve ${curveDeg} degrees")
    return ParsedClause(
        commands = listOf(
            MoveResizeWindowCommand(
                windowId = windowId,
                x = x,
                y = y,
                z = z,
                scale = scale,
                curveDeg = curveDeg,
            ),
        ),
        intents = listOf("move_resize_window"),
        confidence = 0.9f,
        confirmation = "Adjusting the window: ${parts.joinToString(", ")}.",
    )
}

private fun extractDistanceMeters(t: String): Float? {
    val match = Regex("""(\d+(?:\.\d+)?)\s*(m|meter|meters|metre|metres|cm|centimeter|centimeters|centimetres|in|inch|inches)\b""").find(t) ?: return null
    val value = match.groupValues[1].toFloatOrNull() ?: return null
    return when (match.groupValues[2]) {
        "cm", "centimeter", "centimeters", "centimetres" -> value / 100f
        "in", "inch", "inches" -> value * 0.0254f
        else -> value
    }.coerceIn(0.05f, 3.0f)
}

// ── 10. set_display_brightness ───────────────────────────────────────────────

private val BRIGHTNESS_WORDS = listOf(
    "brightness", "screen brightness", "display brightness", "brillo",
    "brillo de pantalla", "luminosité", "luminosite", "helligkeit",
    "bildschirmhelligkeit", "亮度", "屏幕亮度", "明るさ", "画面の明るさ",
    "밝기", "화면 밝기",
)
private val SCREEN_WORDS = listOf(
    "screen", "display", "monitor", "pantalla", "écran", "ecran", "bildschirm",
    "画面", "屏幕", "화면",
)
private val BRIGHT_ACTION_WORDS = listOf(
    "brighter", "darker", "dimmer", "dim", "bright", "dark", "brighten",
    "darken", "más brillante", "mas brillante", "plus lumineux", "heller",
    "dunkler", "明るく", "暗く", "调亮", "调暗", "밝게", "어둡게",
)

private fun matchBrightness(t: String): ParsedClause? {
    val mention = hasAnyPhrase(t, BRIGHTNESS_WORDS) ||
        (hasAnyPhrase(t, SCREEN_WORDS) && hasAnyPhrase(t, BRIGHT_ACTION_WORDS))
    if (!mention) return null
    // "clear the screen" is a workspace clear, not brightness.
    if (hasPhrase(t, "clear") && !hasAnyPhrase(t, listOf("bright", "dim", "dark"))) return null

    val percentRaw = PERCENT_RE.find(t)?.groupValues?.get(1)?.toFloatOrNull()
    val anyNumber = firstNumber(t)
    var percent: Int = when {
        percentRaw != null -> percentRaw.roundToInt()
        anyNumber != null && !hasAnyPhrase(t, listOf("by the way")) -> {
            if (hasPhrase(t, "by") && hasAnyPhrase(t, listOf("increase", "raise", "up", "brighter", "brighten"))) {
                (50f + anyNumber).roundToInt()
            } else if (hasPhrase(t, "by") && hasAnyPhrase(t, listOf("decrease", "lower", "down", "dimmer", "darker", "dim"))) {
                (50f - anyNumber).roundToInt()
            } else {
                anyNumber.roundToInt()
            }
        }
        hasAnyPhrase(t, listOf("max", "maximum", "full", "brightest", "100")) -> 100
        hasAnyPhrase(t, listOf("min", "minimum", "lowest", "darkest", "zero", "0")) -> 0
        hasAnyPhrase(t, listOf("half", "medium", "mid")) -> 50
        hasAnyPhrase(t, listOf("increase", "raise", "up", "brighter", "brighten", "more", "sube", "aumenta", "plus", "heller", "明るく", "调亮", "밝게")) -> 80
        hasAnyPhrase(t, listOf("decrease", "lower", "down", "dimmer", "darker", "dim", "less", "baja", "disminuye", "moins", "dunkler", "暗く", "调暗", "어둡게")) -> 25
        else -> 50
    }
    percent = clampInt(percent, 0, 100)
    val confidence = when {
        percentRaw != null || anyNumber != null -> 0.95f
        hasAnyPhrase(t, listOf("max", "maximum", "full", "min", "minimum", "brightest", "darkest", "half")) -> 0.93f
        else -> 0.86f
    }
    return ParsedClause(
        commands = listOf(SetDisplayBrightnessCommand(percent = percent)),
        intents = listOf("set_display_brightness"),
        confidence = confidence,
        confirmation = "Brightness set to $percent percent.",
    )
}

// ── 8. set_electrochromic_dimming ────────────────────────────────────────────

private val DIMMING_WORDS = listOf(
    "dim", "dims", "dimming", "dimmed", "dimmer", "tint", "tinted", "tint level",
    "electrochromic", "lens", "lenses", "darker", "darken", "brighter",
    "brighten", "shade", "darkness", "oscurecer", "atenuar", "assombrir",
    "sombre", "abdunkeln", "dunkler", "heller", "暗く", "明るく", "调暗", "调亮",
    "变暗", "어둡게", "밝게",
)
private val CLEAR_DIMMING_PHRASES = listOf(
    "clear view", "clear vision", "clear lens", "clear lenses", "clear tint",
    "clear passthrough", "transparent", "transparent mode", "see through",
    "no tint", "crystal clear", "fully clear", "full clear", "clear eyes",
    "清彻", "清澈", "透明", "クリア", "투명",
)

private fun matchDimming(t: String): ParsedClause? {
    val audioGuard = hasAnyPhrase(t, listOf("volume", "vol", "audio", "sound", "mute", "eq", "equalizer"))
    val dimMention = hasAnyPhrase(t, DIMMING_WORDS) || hasPhrase(t, "clear") || (hasPhrase(t, "level") && !audioGuard)
    if (!dimMention) return null
    // "clear all / clear workspace / clear the screen" is a workspace clear.
    if (hasPhrase(t, "clear") && hasAnyPhrase(t, listOf("all", "windows", "workspace", "everything", "apps", "panels", "screen", "close", "dismiss", "전부", "全部", "所有"))) {
        if (!hasAnyPhrase(t, CLEAR_DIMMING_PHRASES)) return null
    }

    if (hasAnyPhrase(t, listOf("auto dimming", "dimming auto", "automatic dimming", "auto dim", "auto tint", "dim auto", "auto oscurecer", "自动调光"))) {
        return ParsedClause(
            commands = listOf(SetElectrochromicDimmingCommand(level = null, auto = true)),
            intents = listOf("set_electrochromic_dimming"),
            confidence = 0.95f,
            confirmation = "Auto dimming engaged.",
        )
    }

    val isClear = t == "clear" ||
        hasAnyPhrase(t, CLEAR_DIMMING_PHRASES) ||
        (hasPhrase(t, "clear") && !hasAnyPhrase(t, listOf("all", "windows", "workspace", "everything", "apps", "panels", "screen"))) ||
        Regex("""(?:dim|dimming|tint|level|electrochromic)\s+(?:to\s+|at\s+)?0\b""").containsMatchIn(t)

    val level: Int
    val confidence: Float
    if (isClear) {
        level = 0
        confidence = 0.95f
    } else {
        val percentDim = Regex("""(?:dim|dimming|tint|level|darken|oscurecer|assombrir|abdunkeln|electrochromic)\D{0,15}(\d{1,3})\s*%""").find(t)
            ?.groupValues?.get(1)?.toFloatOrNull()
        val numberDim = Regex("""(?:dim|dims|dimming|tint|tinted|level|darken|darkness|electrochromic|shade|oscurecer|atenuar|assombrir|abdunkeln|tönung|暗く|调暗|어둡게)\D{0,15}(\d)""").find(t)
            ?.groupValues?.get(1)?.toIntOrNull()
        when {
            percentDim != null -> {
                level = clampInt((percentDim / 20f).roundToInt(), 0, 5)
                confidence = 0.93f
            }
            numberDim != null -> {
                level = clampInt(numberDim, 0, 5)
                confidence = 0.95f
            }
            hasAnyPhrase(t, listOf("max dimming", "max tint", "maximum dimming", "maximum tint", "max level", "full dimming", "full tint", "blackout", "darkest", "maximum", "max", "max out", "fully dim", "completely dark", "total blackout", "max oscurecer", "au maximum", "maximal", "最大", "最暗", "最大调暗")) -> {
                level = 5
                confidence = 0.94f
            }
            hasAnyPhrase(t, listOf("medium", "half", "mid dimming", "middle dimming", "half tint")) -> {
                level = 3
                confidence = 0.85f
            }
            hasAnyPhrase(t, listOf("darker", "dim more", "more dim", "increase dimming", "dimmer", "darker tint", "stronger dimming", "heavy dimming", "high dimming", "más oscuro", "plus sombre", "dunkler", "더 어둡게")) -> {
                level = 4
                confidence = 0.78f
            }
            hasAnyPhrase(t, listOf("brighter", "less dim", "lighter", "decrease dimming", "lighter tint", "light dimming", "low dimming", "soft dimming", "más claro", "plus clair", "heller", "더 밝게")) -> {
                level = 1
                confidence = 0.78f
            }
            hasAnyPhrase(t, listOf("medium high", "four")) -> {
                level = 4
                confidence = 0.85f
            }
            hasAnyPhrase(t, listOf("three")) -> {
                level = 3
                confidence = 0.85f
            }
            hasAnyPhrase(t, listOf("two")) -> {
                level = 2
                confidence = 0.85f
            }
            hasAnyPhrase(t, listOf("one")) -> {
                level = 1
                confidence = 0.85f
            }
            else -> {
                level = 3
                confidence = 0.82f
            }
        }
    }
    return ParsedClause(
        commands = listOf(SetElectrochromicDimmingCommand(level = level, auto = null)),
        intents = listOf("set_electrochromic_dimming"),
        confidence = confidence,
        confirmation = "Dimming set to $level.",
    )
}

// ── 9. set_refresh_rate ──────────────────────────────────────────────────────

private val REFRESH_WORDS = listOf(
    "refresh rate", "refresh", "hz", "hertz", "frame rate", "frames per second",
    "tasa de refresco", "frecuencia", "fréquence", "frequenz",
    "bildwiederholrate", "リフレッシュレート", "刷新率", "주사율", "주파수",
)

private fun matchRefreshRate(t: String): ParsedClause? {
    val hzNumber = Regex("""\d+(?:\.\d+)?\s*(?:hz|hertz)""").containsMatchIn(t)
    val fpsNumber = Regex("""\d{2,3}\s*fps""").containsMatchIn(t)
    if (!hasAnyPhrase(t, REFRESH_WORDS) && !hzNumber && !fpsNumber) return null
    if (hasAnyPhrase(t, listOf("fps overlay", "fps counter", "fps hud"))) return null

    val explicit = Regex("""(\d{2,3})\s*(?:hz|hertz|fps)""").find(t)?.groupValues?.get(1)?.toIntOrNull()
        ?: Regex("""(?:refresh(?:\s+rate)?|rate|hz|fps)\D{0,10}(\d{2,3})""").find(t)?.groupValues?.get(1)?.toIntOrNull()
        ?: if (hasAnyPhrase(t, REFRESH_WORDS)) firstNumber(t)?.toInt() else null

    val target = when {
        explicit != null -> snapRefreshRate(explicit)
        hasAnyPhrase(t, listOf("high refresh", "max refresh", "maximum refresh", "performance", "gaming refresh", "fast refresh", "highest", "120")) -> 120
        hasAnyPhrase(t, listOf("low refresh", "battery", "power saver", "power save", "battery saver", "eco", "lowest", "72")) -> 72
        else -> 90
    }
    return ParsedClause(
        commands = listOf(SetRefreshRateCommand(hz = target)),
        intents = listOf("set_refresh_rate"),
        confidence = 0.94f,
        confirmation = "Refresh rate set to $target hertz.",
    )
}

private fun snapRefreshRate(value: Int): Int {
    val allowed = intArrayOf(72, 90, 120)
    return allowed.minByOrNull { abs(it - value) } ?: 90
}

// ── 11. media_control ────────────────────────────────────────────────────────

private val SUBTITLE_WORDS = listOf(
    "subtitles", "subtitle", "closed captions", "captions", "caption",
    "sous titres", "subtitulos", "subtítulos", "untertitel", "字幕", "자막",
)
private val AMBIENT_GLOW_WORDS = listOf(
    "ambient glow", "ambient light", "screen glow", "ambient lighting",
    "glow effect", "ambient backlight", "resplandor ambiental", "lueur ambiante",
    "umgebungslicht", "アンビエントグロー", "环境光", "앰비언트 글로우",
)

private fun matchMedia(t: String): ParsedClause? {
    if (hasAnyPhrase(t, listOf("open", "launch", "start")) && findAppAlias(t) != null) return null
    // Spatial captions belong to set_voice_persona (handled earlier), skip here.
    if (hasAnyPhrase(t, listOf("spatial captions", "spatial caption", "live captions", "live caption"))) return null

    if (hasAnyPhrase(t, SUBTITLE_WORDS)) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.TOGGLE_SUBTITLES)),
            intents = listOf("media_control"),
            confidence = 0.94f,
            confirmation = "Toggling subtitles.",
        )
    }
    if (hasAnyPhrase(t, AMBIENT_GLOW_WORDS)) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.TOGGLE_AMBIENT_GLOW)),
            intents = listOf("media_control"),
            confidence = 0.94f,
            confirmation = "Toggling ambient glow.",
        )
    }

    val seconds = extractSeconds(t)
    val forwardCue = hasAnyPhrase(
        t,
        listOf(
            "seek forward", "seek ahead", "fast forward", "skip forward", "skip ahead",
            "jump ahead", "jump forward", "go forward", "forward 10 seconds",
            "adelantar", "avanzar", "avancer", "vorspulen", "早送り", "快进", "앞으로",
        ),
    ) || (seconds != null && hasAnyPhrase(t, listOf("forward", "ahead", "adelante", "avant", "vorwärts", "vorwarts", "送り", "快进")))
    val backwardCue = hasAnyPhrase(
        t,
        listOf(
            "seek back", "seek backward", "rewind", "skip back", "skip backward",
            "jump back", "back 10 seconds", "retroceder", "rebobinar",
            "reculer", "retour arrière", "retour arriere", "zurückspulen",
            "zuruckspulen", "巻き戻し", "快退", "되감기",
        ),
    ) || (seconds != null && hasAnyPhrase(t, listOf("back", "backward", "backwards", "atrás", "atras", "arrière", "zurück", "zuruck", "戻る", "往回")))

    if (forwardCue) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.SEEK_FORWARD, seconds = seconds)),
            intents = listOf("media_control"),
            confidence = 0.92f,
            confirmation = if (seconds != null) "Seeking forward ${seconds}s." else "Seeking forward.",
        )
    }
    if (backwardCue) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.SEEK_BACK, seconds = seconds)),
            intents = listOf("media_control"),
            confidence = 0.92f,
            confirmation = if (seconds != null) "Seeking back ${seconds}s." else "Rewinding.",
        )
    }

    val previousCue = hasAnyPhrase(
        t,
        listOf(
            "previous track", "previous song", "previous video", "prev track", "last track",
            "last song", "previous", "previous episode", "anterior", "précédent", "precedent",
            "vorheriger", "vorherige", "前の曲", "上一首", "이전",
        ),
    )
    if (previousCue) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.PREVIOUS)),
            intents = listOf("media_control"),
            confidence = 0.94f,
            confirmation = "Going to the previous track.",
        )
    }

    val nextCue = hasAnyPhrase(
        t,
        listOf(
            "next track", "next song", "next video", "next episode", "next",
            "skip track", "skip song", "skip", "siguiente", "suivant", "nächste",
            "nachste", "nächster", "nachster", "次の曲", "次へ", "下一首", "다음",
        ),
    )
    if (nextCue) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.NEXT)),
            intents = listOf("media_control"),
            confidence = 0.94f,
            confirmation = "Skipping to the next track.",
        )
    }

    if (hasAnyPhrase(t, listOf("toggle playback", "toggle play", "play pause", "pause play", "play or pause", "toggle media"))) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.TOGGLE)),
            intents = listOf("media_control"),
            confidence = 0.93f,
            confirmation = "Toggling playback.",
        )
    }

    // "play <known app>" opens the app rather than toggling transport.
    if (hasPhrase(t, "play")) {
        val rest = findVerbRest(t, listOf("play")) ?: ""
        if (rest.isNotEmpty() && findAppAlias(rest) != null &&
            !hasAnyPhrase(rest, listOf("track", "song", "playback", "pause", "resume"))
        ) {
            return null
        }
    }

    val pauseCue = hasAnyPhrase(
        t,
        listOf(
            "pause", "pause playback", "pause music", "pause video", "stop",
            "stop playback", "stop music", "stop video", "freeze", "hold playback",
            "pausa", "pausar", "pausieren", "arrête", "arrete", "一時停止", "停止",
            "暂停", "일시정지", "정지",
        ),
    )
    if (pauseCue) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.PAUSE)),
            intents = listOf("media_control"),
            confidence = 0.93f,
            confirmation = "Paused.",
        )
    }

    val playCue = hasAnyPhrase(
        t,
        listOf(
            "resume", "resume playback", "continue playback", "continue",
            "play", "start playback", "reproduce", "reproducir", "joue", "jouer",
            "lecture", "weiter abspielen", "再生", "播放", "재생",
        ),
    )
    if (playCue) {
        return ParsedClause(
            commands = listOf(MediaControlCommand(action = MediaAction.PLAY)),
            intents = listOf("media_control"),
            confidence = 0.93f,
            confirmation = "Playing.",
        )
    }
    return null
}

private fun extractSeconds(t: String): Float? {
    val match = Regex("""(\d+(?:\.\d+)?)\s*(?:seconds?|secs?|s)(?![a-z])""").find(t) ?: return null
    return match.groupValues[1].toFloatOrNull()?.coerceIn(1f, 600f)
}

// ── 12. audio_control ────────────────────────────────────────────────────────

private val AUDIO_WORDS = listOf(
    "volume", "vol", "volumen", "lautstärke", "lautstarke", "音量", "볼륨",
    "mute", "unmute", "muted", "silence", "silencio", "silenciar", "muet",
    "stumm", "ミュート", "静音", "음소거", "audio", "sound", "sonido", "son",
    "ton", "sound audio", "音频", "音效", "오디오",
)
private val LOUDER_WORDS = listOf(
    "louder", "quieter", "softer", "turn it up", "turn it down", "turn up",
    "turn down", "volume up", "volume down", "más alto", "mas alto", "más bajo",
    "mas bajo", "plus fort", "moins fort", "lauter", "leiser", "もっと大きく",
    "もっと小さく", "大声点", "小声点", "더 크게", "더 작게",
)
private val EQ_CINEMA_WORDS = listOf(
    "cinema bass", "bass boost", "bass", "bajos", "graves", "bass verstärken",
    "低音", "저음",
)
private val EQ_GAMING_WORDS = listOf(
    "gaming footsteps", "footsteps", "footstep", "gaming eq", "gaming audio",
    "game audio", "game eq", "pasos", "bruits de pas", "schritte", "足音",
    "脚步声", "발소리",
)
private val EQ_VOICE_WORDS = listOf(
    "voice clarity", "clarity", "podcast eq", "podcast", "voice eq", "voz clara",
    "voix claire", "stimme klar", "ボイス", "人声清晰", "음성 선명",
)
private val EQ_BOSE_WORDS = listOf(
    "bose spatial", "spatial eq", "spatial preset", "spatial audio preset",
    "bose", "espacial eq", "spatial eq", "spatial audio eq",
)

private fun matchAudio(t: String): ParsedClause? {
    val audioMention = hasAnyPhrase(t, AUDIO_WORDS) ||
        hasAnyPhrase(t, LOUDER_WORDS) ||
        hasAnyPhrase(t, EQ_CINEMA_WORDS) || hasAnyPhrase(t, EQ_GAMING_WORDS) ||
        hasAnyPhrase(t, EQ_VOICE_WORDS) || hasAnyPhrase(t, EQ_BOSE_WORDS) ||
        hasAnyPhrase(t, listOf("equalizer", "ecualizador", "égaliseur", "equaliser", "eq preset", "anchor audio", "spatial audio", "spatial anchor"))
    if (!audioMention) return null

    val parts = ArrayList<String>()

    var eqPreset: AudioEqPreset? = null
    when {
        hasAnyPhrase(t, EQ_GAMING_WORDS) -> eqPreset = AudioEqPreset.GAMING_FOOTSTEPS
        hasAnyPhrase(t, EQ_VOICE_WORDS) -> eqPreset = AudioEqPreset.VOICE_CLARITY
        hasAnyPhrase(t, EQ_CINEMA_WORDS) -> eqPreset = AudioEqPreset.CINEMA_BASS
        hasAnyPhrase(t, EQ_BOSE_WORDS) -> eqPreset = AudioEqPreset.BOSE_SPATIAL
    }
    // "spatial audio on/off" is the spatial anchor flag, not the Bose preset.
    if (eqPreset == AudioEqPreset.BOSE_SPATIAL &&
        hasAnyPhrase(t, listOf("spatial audio", "anchor audio", "spatial anchor")) &&
        hasAnyPhrase(t, OFF_PHRASES + ON_PHRASES + listOf("toggle")) &&
        !hasAnyPhrase(t, listOf("bose", "preset", "eq"))
    ) {
        eqPreset = null
    }
    if (eqPreset != null) parts.add("Audio EQ set to ${eqPreset.label}.")

    var mute: Boolean? = null
    when {
        hasAnyPhrase(t, listOf("unmute", "un-mute", "mute off", "turn off mute", "disable mute", "sound on", "audio on", "silence off", "desmutear", "activer le son", "ton an", "静音解除", "取消静音", "음소거 해제")) -> {
            mute = false
            parts.add("Audio unmuted.")
        }
        hasAnyPhrase(t, listOf("mute", "muted", "silence", "silenciar", "silencia", "silencio", "muet", "stumm", "ミュート", "静音", "음소거")) ||
            (hasAnyPhrase(t, listOf("audio off", "sound off", "turn off audio", "turn off sound"))) -> {
            mute = true
            parts.add("Audio muted.")
        }
    }

    var volume: Int? = null
    val volumeCue = hasPhrase(t, "volume") || hasPhrase(t, "vol") || hasPhrase(t, "volumen") ||
        hasPhrase(t, "lautstärke") || hasPhrase(t, "lautstarke") || hasPhrase(t, "音量") ||
        hasPhrase(t, "볼륨") || hasAnyPhrase(t, LOUDER_WORDS)
    if (volumeCue) {
        val percentRaw = PERCENT_RE.find(t)?.groupValues?.get(1)?.toFloatOrNull()
        val explicit = Regex("""(?:volume|vol|volumen|lautstärke|lautstarke|音量|볼륨)\D{0,12}(\d{1,3})""").find(t)?.groupValues?.get(1)?.toIntOrNull()
        volume = when {
            percentRaw != null -> percentRaw.roundToInt()
            explicit != null -> explicit
            hasAnyPhrase(t, listOf("max volume", "maximum volume", "full volume", "volume max", "max vol", "100")) -> 100
            hasAnyPhrase(t, listOf("min volume", "minimum volume", "volume min", "lowest volume", "0")) -> 0
            hasAnyPhrase(t, listOf("half volume", "medium volume", "volume half")) -> 50
            hasAnyPhrase(t, listOf("louder", "turn it up", "turn up", "volume up", "increase volume", "raise volume", "volume increase", "más alto", "mas alto", "más volumen", "plus fort", "augmente", "lauter", "erhöhe", "sube", "aumenta", "大きく", "大声点", "더 크게")) -> 80
            hasAnyPhrase(t, listOf("quieter", "softer", "turn it down", "turn down", "volume down", "decrease volume", "lower volume", "volume decrease", "más bajo", "mas bajo", "menos volumen", "moins fort", "baisse", "leiser", "verringere", "baja", "disminuye", "小さく", "小声点", "더 작게")) -> 30
            else -> null
        }
        if (volume != null) {
            volume = clampInt(volume, 0, 100)
            parts.add("Volume set to $volume percent.")
        }
    }

    var spatialAnchorAudio: Boolean? = null
    val anchorPhrase = hasAnyPhrase(t, listOf("anchor audio", "spatial anchor", "audio anchor", "anker audio", "anclaje de audio", "spatial audio anchor"))
    val spatialAudioToggle = hasAnyPhrase(t, listOf("spatial audio", "spatial audio anchor")) &&
        hasAnyPhrase(t, OFF_PHRASES + ON_PHRASES + listOf("toggle", "anchor"))
    if (anchorPhrase || spatialAudioToggle) {
        spatialAnchorAudio = parseOnOff(t, default = true)
        parts.add("Spatial audio anchor ${if (spatialAnchorAudio) "on" else "off"}.")
    }

    if (mute == null && volume == null && eqPreset == null && spatialAnchorAudio == null) return null
    return ParsedClause(
        commands = listOf(
            AudioControlCommand(
                volumePercent = volume,
                mute = mute,
                eqPreset = eqPreset,
                spatialAnchorAudio = spatialAnchorAudio,
            ),
        ),
        intents = listOf("audio_control"),
        confidence = 0.92f,
        confirmation = parts.joinToString(" "),
    )
}

// ── 3. focus_window ──────────────────────────────────────────────────────────

private fun matchFocusWindow(t: String): ParsedClause? {
    var targetText: String? = null
    if (hasAnyPhrase(t, listOf("bring", "move")) && hasAnyPhrase(t, listOf("to front", "to the front", "to center", "to centre", "forward", "to the center"))) {
        val rest = findVerbRest(t, listOf("bring", "move", "trae", "amène", "bringe")) ?: ""
        targetText = rest
            .replace(Regex("""\bto the front\b|\bto front\b|\bforward\b|\bto the center\b|\bto center\b|\bto the centre\b|\bto centre\b"""), " ")
            .trim()
    } else {
        val rest = findVerbRest(t, FOCUS_VERBS) ?: return null
        targetText = rest
    }
    val cleaned = targetText.trim()
    if (cleaned.isEmpty() || cleaned in setOf("this", "it", "current", "active", "window", "the window", "this window", "current window", "active window")) {
        return ParsedClause(
            commands = listOf(FocusWindowCommand(windowId = "active", titleMatch = null)),
            intents = listOf("focus_window"),
            confidence = 0.86f,
            confirmation = "Focusing the active window.",
        )
    }
    val numericId = extractWindowIdNumber("window $cleaned")
    if (numericId != null && (cleaned.startsWith("window ") || cleaned.all { it.isDigit() })) {
        return ParsedClause(
            commands = listOf(FocusWindowCommand(windowId = numericId, titleMatch = null)),
            intents = listOf("focus_window"),
            confidence = 0.92f,
            confirmation = "Focusing window $numericId.",
        )
    }
    val alias = findAppAlias(cleaned) ?: findAppAlias(t)
    val title = alias?.label ?: cleanTargetTokens(cleaned).ifBlank { null }
    if (title == null) return null
    return ParsedClause(
        commands = listOf(FocusWindowCommand(windowId = null, titleMatch = title)),
        intents = listOf("focus_window"),
        confidence = 0.9f,
        confirmation = "Focusing $title.",
    )
}

// ── 2. close_app ─────────────────────────────────────────────────────────────

private fun matchCloseApp(t: String): ParsedClause? {
    val rest = findVerbRest(t, CLOSE_VERBS) ?: return null
    val closedByClear = hasPhrase(t, "clear")
    val closeAll = rest.split(' ').contains("all") ||
        hasAnyPhrase(rest, listOf("everything", "every window", "all windows", "all apps", "all panels", "all of them", "todo", "tout", "alles", "全部", "所有", "전부")) ||
        (closedByClear && hasAnyPhrase(rest, listOf("workspace", "windows", "apps", "panels", "screen", "everything")))
    if (closedByClear && !closeAll) return null

    if (closeAll) {
        return ParsedClause(
            commands = listOf(CloseAppCommand(closeAll = true)),
            intents = listOf("close_app"),
            confidence = 0.95f,
            confirmation = "Closing all non-pinned windows.",
        )
    }

    val numericId = extractWindowIdNumber(rest) ?: extractWindowIdNumber(t)
    if (numericId != null) {
        return ParsedClause(
            commands = listOf(CloseAppCommand(windowId = numericId, titleMatch = null, closeAll = false)),
            intents = listOf("close_app"),
            confidence = 0.93f,
            confirmation = "Closing window $numericId.",
        )
    }

    val trimmed = rest.trim()
    if (trimmed in setOf("this", "it", "current", "active", "this window", "current window", "active window", "the window", "window")) {
        return ParsedClause(
            commands = listOf(CloseAppCommand(windowId = "active", titleMatch = null, closeAll = false)),
            intents = listOf("close_app"),
            confidence = 0.86f,
            confirmation = "Closing the active window.",
        )
    }

    // "close youtube and spotify" → two close commands.
    val parts = rest.split(Regex("""\s+and\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size > 1) {
        val commands = ArrayList<AuraCommand>()
        val labels = ArrayList<String>()
        for (part in parts) {
            val alias = findAppAlias(part)
            val title = alias?.label ?: cleanTargetTokens(part).ifBlank { null } ?: continue
            commands.add(CloseAppCommand(windowId = null, titleMatch = title, closeAll = false))
            labels.add(title)
        }
        if (commands.isNotEmpty()) {
            return ParsedClause(
                commands = commands,
                intents = List(commands.size) { "close_app" },
                confidence = 0.92f,
                confirmation = "Closing ${labels.joinToString(", ")}.",
            )
        }
    }

    val alias = findAppAlias(rest) ?: findAppAlias(t)
    val title = alias?.label ?: cleanTargetTokens(rest).ifBlank { null }
    if (title == null) {
        return ParsedClause(
            commands = listOf(CloseAppCommand(windowId = "active", titleMatch = null, closeAll = false)),
            intents = listOf("close_app"),
            confidence = 0.8f,
            confirmation = "Closing the active window.",
        )
    }
    return ParsedClause(
        commands = listOf(CloseAppCommand(windowId = null, titleMatch = title, closeAll = false)),
        intents = listOf("close_app"),
        confidence = if (alias != null) 0.94f else 0.86f,
        confirmation = "Closing $title.",
    )
}

// ── 1. open_app ──────────────────────────────────────────────────────────────

private val WIDTH_PATTERNS = listOf(
    Regex("""(\d+(?:\.\d+)?)\s*(?:m|meter|meters|metre|metres)\s*(?:wide|width)"""),
    Regex("""(?:width|wide)\s*(?:of|to)?\s*(\d+(?:\.\d+)?)\s*(?:m|meter|meters|metre|metres)?"""),
)
private val WIDTH_CLEAN = Regex("""(?:\d+(?:\.\d+)?\s*(?:m|meter|meters|metre|metres)\s*(?:wide|width)|(?:width|wide)\s*(?:of|to)?\s*\d+(?:\.\d+)?\s*(?:m|meter|meters|metre|metres)?)""")
private val CURVE_CLEAN = Regex("""(?:curve|curved|curvature|bend)\D{0,10}\d+(?:\.\d+)?(?:\s*(?:degree|degrees|deg))?""")

private fun extractOpenWidth(t: String): Float? {
    for (pattern in WIDTH_PATTERNS) {
        val match = pattern.find(t) ?: continue
        val value = match.groupValues[1].toFloatOrNull() ?: continue
        return value.coerceIn(0.35f, 4.0f)
    }
    return null
}

private fun matchOpenApp(t: String): ParsedClause? {
    // "play <known app>" opens the media app.
    var verbRest: String? = findVerbRest(t, OPEN_VERBS)
    var viaPlay = false
    if (verbRest == null && hasPhrase(t, "play")) {
        val rest = findVerbRest(t, listOf("play")) ?: return null
        if (rest.isNotEmpty() && findAppAlias(rest) != null && !hasAnyPhrase(t, listOf("next", "previous", "pause", "resume", "seek", "rewind", "playback"))) {
            verbRest = rest
            viaPlay = true
        }
    }
    if (verbRest == null) return null

    val slot = extractSlot(t)
    val width = extractOpenWidth(t)
    val curve = if (hasAnyPhrase(t, CURVE_WORDS) && hasNumber(t)) extractCurvature(t) else null
    var rest = verbRest
    rest = WIDTH_CLEAN.replace(rest, " ")
    rest = CURVE_CLEAN.replace(rest, " ")
    rest = rest.trim().ifEmpty { verbRest.trim() }

    val targets = rest.split(Regex("""\s+and\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
    val commands = ArrayList<AuraCommand>()
    val labels = ArrayList<String>()
    val confidences = ArrayList<Float>()

    for (part in targets) {
        val alias = findAppAlias(part)
        if (alias != null) {
            val open = OpenAppCommand(
                target = alias.target,
                kind = alias.kind,
                slot = slot,
                widthMeters = width,
                aspectRatio = null,
                curveDeg = curve,
            )
            commands.add(open)
            labels.add(alias.label)
            confidences.add(0.95f)
            continue
        }
        // A raw URL / domain.
        val url = extractUrlTarget(part)
        if (url != null) {
            commands.add(
                OpenAppCommand(
                    target = url,
                    kind = WindowKind.WEB_PANEL,
                    slot = slot,
                    widthMeters = width,
                    aspectRatio = null,
                    curveDeg = curve,
                ),
            )
            labels.add(url)
            confidences.add(0.88f)
            continue
        }
        // Multi-word target still containing a known alias plus unknown words.
        val embeddedAlias = findAppAlias(part)
        if (embeddedAlias != null) {
            commands.add(
                OpenAppCommand(
                    target = embeddedAlias.target,
                    kind = embeddedAlias.kind,
                    slot = slot,
                    widthMeters = width,
                    aspectRatio = null,
                    curveDeg = curve,
                ),
            )
            labels.add(embeddedAlias.label)
            confidences.add(0.93f)
            continue
        }
        val cleaned = cleanTargetTokens(part)
        if (cleaned.isBlank()) continue
        val kind = if (hasAnyPhrase(part, listOf("dp in", "usb c", "hdmi", "console"))) WindowKind.DP_IN_STREAM else WindowKind.ANDROID_APP
        val target = if (kind == WindowKind.DP_IN_STREAM) "dp_in" else cleaned
        commands.add(
            OpenAppCommand(
                target = target,
                kind = kind,
                slot = slot,
                widthMeters = width,
                aspectRatio = null,
                curveDeg = curve,
            ),
        )
        labels.add(target.replaceFirstChar { it.uppercase(Locale.ROOT) })
        confidences.add(if (viaPlay) 0.82f else 0.78f)
    }

    if (commands.isEmpty()) return null
    val confidence = confidences.minOrNull() ?: 0.9f
    val slotNote = if (slot != WindowSlot.AUTO) " on the ${slot.wire} slot" else ""
    return ParsedClause(
        commands = commands,
        intents = List(commands.size) { "open_app" },
        confidence = confidence,
        confirmation = "Opening ${labels.joinToString(", ")}$slotNote.",
    )
}

// ═════════════════════════════════════════════════════════════════════════════
// Clause dispatch + cloud fallback classification
// ═════════════════════════════════════════════════════════════════════════════

private fun parseClause(t: String): ParsedClause? {
    matchCapabilities(t)?.let { return it }
    matchListWindows(t)?.let { return it }
    matchVoiceClone(t)?.let { return it }
    matchCapture(t)?.let { return it }
    matchSaveSnapshot(t)?.let { return it }
    matchLoadSnapshot(t)?.let { return it }
    matchRecenter(t)?.let { return it }
    matchLaunchWorld(t)?.let { return it }
    matchGamingProfile(t)?.let { return it }
    matchVoicePersona(t)?.let { return it }
    matchArrangeWorkspace(t)?.let { return it }
    matchHandRays(t)?.let { return it }
    matchXrScene(t)?.let { return it }
    matchTheme(t)?.let { return it }
    matchSwitchMode(t)?.let { return it }
    matchPin(t)?.let { return it }
    matchMoveResize(t)?.let { return it }
    matchBrightness(t)?.let { return it }
    matchDimming(t)?.let { return it }
    matchRefreshRate(t)?.let { return it }
    matchMedia(t)?.let { return it }
    matchAudio(t)?.let { return it }
    matchFocusWindow(t)?.let { return it }
    matchCloseApp(t)?.let { return it }
    matchOpenApp(t)?.let { return it }
    return null
}

private val GENERAL_QUESTION_STARTS = listOf(
    "what", "whats", "who", "whos", "where", "when", "why", "how", "which",
    "is", "are", "can", "could", "do", "does", "did", "should",
    "will", "would", "tell me", "explain", "translate", "calculate", "define",
    "write", "summarize", "summarise", "describe", "recommend", "suggest",
    "search for", "look up", "find out", "remind me", "give me an idea",
    "que", "qué", "como", "cómo", "quien", "quién", "donde", "dónde",
    "cuando", "cuándo", "por que", "por qué", "quoi", "comment", "qui",
    "pourquoi", "où", "quand", "was", "wer", "wie", "warum", "wo", "wann",
    "是什么", "为什么", "怎么", "谁是", "哪里", "什么时候",
    "とは", "なぜ", "どう", "誰", "どこ", "いつ",
    "뭐", "뭔", "왜", "어떻게", "누구", "어디", "언제",
)

private val GENERAL_KNOWLEDGE_CUES = listOf(
    "capital of", "population of", "weather", "news", "joke", "recipe",
    "meaning of", "definition of", "history of", "stock price", "bitcoin",
    "exchange rate", "score of", "who won", "who is", "who was", "what year",
    "how many", "how much", "how far", "how old", "how tall", "how long",
    "tell me about", "tell me a", "translate", "calculate", "solve", "convert",
    "summarize", "write an essay", "write a poem", "write code", "explain",
    "recommend a", "suggest a", "what is the meaning", "what does",
)

private fun looksLikeQuestionOrGeneralKnowledge(t: String): Boolean {
    val trimmed = t.trim()
    if (trimmed.isEmpty()) return false
    if (hasPrefixWord(trimmed, GENERAL_QUESTION_STARTS)) return true
    if (trimmed.endsWith("?")) return true
    if (hasAnyPhrase(trimmed, GENERAL_KNOWLEDGE_CUES)) return true
    return false
}
