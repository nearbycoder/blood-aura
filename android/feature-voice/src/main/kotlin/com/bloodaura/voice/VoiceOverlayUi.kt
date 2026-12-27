package com.bloodaura.voice

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.neutts.NeuTtsCatalog
import com.bloodaura.neutts.NeuTtsDownloadProgress
import com.bloodaura.neutts.NeuTtsInstallState
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.openai.OpenAiAuthMode
import com.bloodaura.openai.OpenAiAuthSession
import com.bloodaura.openai.OpenAiAuthState
import kotlinx.coroutines.launch

/** Additive-optics-safe palette for XREAL Aura (no opaque cards, luminous rims only). */
object AuraPalette {
    val Crimson = Color(0xFFFF3B5C)
    val Cyan = Color(0xFF38BDF8)
    val Gold = Color(0xFFF5B942)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextMuted = Color(0xFF94A3B8)
    val Hairline = Color(0x33FFFFFF)
    val Transparent = Color(0x00000000)
}

@Composable
fun AuraOverlayTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = AuraPalette.Crimson,
            onPrimary = Color.White,
            secondary = AuraPalette.Cyan,
            onSecondary = Color(0xFF03131C),
            tertiary = AuraPalette.Gold,
            background = AuraPalette.Transparent,
            onBackground = AuraPalette.TextPrimary,
            surface = AuraPalette.Transparent,
            onSurface = AuraPalette.TextPrimary,
            surfaceVariant = Color(0x221A1A24),
            onSurfaceVariant = AuraPalette.TextMuted,
            outline = AuraPalette.Cyan.copy(alpha = 0.55f),
            error = AuraPalette.Crimson,
        ),
        content = content,
    )
}

private fun rimModifier(accent: Color = AuraPalette.Crimson, shape: RoundedCornerShape = RoundedCornerShape(18.dp)): Modifier =
    Modifier.border(
        width = 1.5.dp,
        brush = Brush.horizontalGradient(listOf(accent, AuraPalette.Cyan, accent.copy(alpha = 0.5f))),
        shape = shape,
    )

// ----------------------------- voice orb -----------------------------

/**
 * Floating luminous crimson/cyan voice orb for XREAL Aura's additive optics.
 * Pure transparent fill; reacts to `waveformRms` and [VoiceState].
 */
@Composable
fun AuraVoiceOrb(
    telemetry: VoiceTelemetry,
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
    onClick: (() -> Unit)? = null,
) {
    val rms by animateFloatAsState(
        targetValue = telemetry.waveformRms.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 80),
        label = "voice-orb-rms",
    )
    val state = telemetry.state
    val accent = when (state) {
        VoiceState.IDLE -> Color(0xFF64748B)
        VoiceState.LISTENING -> AuraPalette.Cyan
        VoiceState.THINKING -> AuraPalette.Cyan
        VoiceState.SPEAKING -> AuraPalette.Crimson
        VoiceState.CLONING -> AuraPalette.Gold
        VoiceState.ERROR -> AuraPalette.Crimson
    }
    val secondary = if (state == VoiceState.SPEAKING) AuraPalette.Cyan else AuraPalette.Crimson
    val transition = rememberInfiniteTransition(label = "voice-orb-spin")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "voice-orb-phase",
    )
    val active = state == VoiceState.LISTENING || state == VoiceState.THINKING || state == VoiceState.SPEAKING
    val clickAction = onClick
    val clickableModifier = if (clickAction != null) {
        Modifier.clickable { clickAction() }.semantics { contentDescription = "Voice orb, ${state.name.lowercase()}" }
    } else {
        Modifier.semantics { contentDescription = "Voice orb, ${state.name.lowercase()}" }
    }

    Box(modifier = modifier.size(size).then(clickableModifier), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val base = this.size.minDimension * 0.27f
            val reaction = 1f + rms * 0.32f

            // Luminous additive halo (no shadows).
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.30f + 0.35f * rms), AuraPalette.Transparent),
                    center = center,
                    radius = base * 2.6f,
                ),
                radius = base * 2.6f,
                center = center,
            )

            if (active) {
                val ringRadius = base * (1.45f + 0.12f * rms)
                drawArc(
                    color = accent.copy(alpha = 0.9f),
                    startAngle = phase * 360f,
                    sweepAngle = if (state == VoiceState.THINKING) 80f else 120f,
                    useCenter = false,
                    topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
                    size = Size(ringRadius * 2f, ringRadius * 2f),
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
                )
                val outerRadius = base * (1.85f + 0.08f * rms)
                drawArc(
                    color = secondary.copy(alpha = 0.65f),
                    startAngle = -phase * 300f + 90f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(center.x - outerRadius, center.y - outerRadius),
                    size = Size(outerRadius * 2f, outerRadius * 2f),
                    style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            val orbRadius = base * reaction
            drawCircle(color = accent.copy(alpha = 0.95f), radius = orbRadius, center = center, style = Stroke(width = 2.dp.toPx()))
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.42f + 0.25f * rms), accent.copy(alpha = 0.08f)),
                    center = center,
                    radius = orbRadius * 0.92f,
                ),
                radius = orbRadius * 0.92f,
                center = center,
            )

            // Minimal microphone glyph.
            val micWidth = base * 0.26f
            val micHeight = base * 0.50f
            drawRoundRect(
                color = AuraPalette.TextPrimary.copy(alpha = 0.92f),
                topLeft = Offset(center.x - micWidth / 2f, center.y - base * 0.42f),
                size = Size(micWidth, micHeight),
                cornerRadius = CornerRadius(micWidth / 2f, micWidth / 2f),
            )
            val cradleR = base * 0.30f
            drawArc(
                color = AuraPalette.TextPrimary.copy(alpha = 0.92f),
                startAngle = 20f,
                sweepAngle = 140f,
                useCenter = false,
                topLeft = Offset(center.x - cradleR, center.y - cradleR + base * 0.06f),
                size = Size(cradleR * 2f, cradleR * 2f),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
            drawLine(
                color = AuraPalette.TextPrimary.copy(alpha = 0.92f),
                start = Offset(center.x, center.y + base * 0.40f),
                end = Offset(center.x, center.y + base * 0.58f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

// ------------------------- spatial subtitle bar -------------------------

private val WORD_REGEX = Regex("\\S+|\\s+")

/** Highlights the active NeuTTS Mini 1 word inside the streaming assistant caption. */
fun highlightCaption(caption: String, activeWordIndex: Int): AnnotatedString = buildAnnotatedString {
    if (activeWordIndex < 0 || caption.isEmpty()) {
        append(caption)
        return@buildAnnotatedString
    }
    var wordIndex = 0
    WORD_REGEX.findAll(caption).forEach { match ->
        val token = match.value
        if (token.isBlank()) {
            append(token)
        } else {
            if (wordIndex == activeWordIndex) {
                withStyle(
                    SpanStyle(
                        color = AuraPalette.Cyan,
                        fontWeight = FontWeight.ExtraBold,
                        textDecoration = TextDecoration.Underline,
                    ),
                ) { append(token) }
            } else {
                append(token)
            }
            wordIndex++
        }
    }
}

/**
 * Word-highlighted live spatial subtitle bar. Assistant caption words light up
 * in real time from NeuTTS [com.bloodaura.neutts.NeuTtsWordTiming] events; the
 * user's partial transcript floats above in prism cyan.
 */
@Composable
fun SpatialSubtitleBar(
    telemetry: VoiceTelemetry,
    modifier: Modifier = Modifier,
) {
    val caption = telemetry.assistantCaption
    val partial = telemetry.partialTranscript
    if (caption.isBlank() && partial.isBlank()) return
    val highlighted = remember(caption, telemetry.activeWordIndex) {
        highlightCaption(caption, telemetry.activeWordIndex)
    }
    Column(
        modifier = modifier
            .widthIn(max = 680.dp)
            .rimModifier()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (partial.isNotBlank()) {
            Text(
                text = partial,
                color = AuraPalette.Cyan.copy(alpha = 0.9f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
        }
        if (caption.isNotBlank()) {
            Text(
                text = highlighted,
                color = AuraPalette.TextPrimary,
                fontSize = 20.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

// ------------------------- OpenAI account card -------------------------

/**
 * OpenAI Subscription OAuth 2.0 PKCE login + account status card with a
 * bring-your-own API key fallback.
 */
@Composable
fun OpenAiAccountCard(
    authState: OpenAiAuthState,
    authConnected: Boolean,
    session: OpenAiAuthSession? = null,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit = {},
    onSignOut: () -> Unit,
    onApiKeySubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showApiKey by remember { mutableStateOf(false) }
    var apiKey by remember { mutableStateOf("") }
    val signingIn = authState is OpenAiAuthState.SigningIn
    val error = (authState as? OpenAiAuthState.Error)?.message
    val signedIn = authConnected || authState is OpenAiAuthState.SignedIn
    val activeSession = session ?: (authState as? OpenAiAuthState.SignedIn)?.session
    val statusAccent = when {
        error != null -> AuraPalette.Crimson
        signedIn -> AuraPalette.Cyan
        else -> AuraPalette.TextMuted
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .rimModifier(accent = if (signedIn) AuraPalette.Cyan else AuraPalette.Crimson)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.size(10.dp)) {
                drawCircle(color = statusAccent)
                drawCircle(color = statusAccent.copy(alpha = 0.35f), radius = size.minDimension * 0.9f)
            }
            Text(
                text = "OPENAI SUBSCRIPTION",
                color = AuraPalette.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (signedIn) "CONNECTED" else if (signingIn) "SIGNING IN" else "NOT CONNECTED",
                color = statusAccent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
        }

        if (signedIn && activeSession != null) {
            Text(
                text = activeSession.planLabel,
                color = AuraPalette.Cyan,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val detail = buildString {
                activeSession.email?.takeIf { it.isNotBlank() }?.let { append(it).append(" · ") }
                if (activeSession.mode == OpenAiAuthMode.API_KEY) {
                    append("Standard Responses API (API key)")
                } else {
                    append("ChatGPT OAuth PKCE")
                    activeSession.accountId?.takeIf { it.isNotBlank() }?.let { accountId ->
                        append(" · acct ")
                        append(accountId.take(12))
                        append("…")
                    }
                }
            }
            Text(text = detail, color = AuraPalette.TextMuted, fontSize = 12.sp)

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onSignOut) { Text("Sign out") }
                TextButton(onClick = { showApiKey = !showApiKey }) {
                    Text(if (showApiKey) "Hide API key" else "Switch to API key", color = AuraPalette.Cyan)
                }
            }
        } else {
            Text(
                text = "Sign in once with your ChatGPT plan. OAuth 2.0 PKCE opens in a Custom Tab and " +
                    "returns to 127.0.0.1:1455 — tokens stay encrypted in Android Keystore.",
                color = AuraPalette.TextMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            if (signingIn) {
                Text(
                    text = "Waiting for the browser callback…",
                    color = AuraPalette.Cyan,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                OutlinedButton(onClick = onCancelSignIn) { Text("Cancel sign-in") }
            } else {
                Button(
                    onClick = onSignIn,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AuraPalette.Crimson.copy(alpha = 0.85f),
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Sign in with ChatGPT", fontWeight = FontWeight.Bold)
                }
            }
            TextButton(onClick = { showApiKey = !showApiKey }) {
                Text(if (showApiKey) "Hide API key option" else "Use an API key instead", color = AuraPalette.Cyan)
            }
        }

        if (showApiKey) {
            Text(
                text = "Fallback: bring your own OpenAI API key (api.openai.com/v1/responses).",
                color = AuraPalette.TextMuted,
                fontSize = 11.sp,
            )
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("OpenAI API key (sk-…)") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Button(
                onClick = {
                    val key = apiKey.trim()
                    if (key.isNotEmpty()) {
                        onApiKeySubmit(key)
                        apiKey = ""
                    }
                },
                enabled = apiKey.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraPalette.Cyan.copy(alpha = 0.85f), contentColor = Color(0xFF041018)),
            ) {
                Text("Connect with API key", fontWeight = FontWeight.Bold)
            }
        }

        if (error != null) {
            Text(text = error, color = AuraPalette.Crimson, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

// ------------------------- NeuTTS Voice Studio -------------------------

/**
 * NeuTTS Mini 1 Voice Studio: model download manager (Hugging Face gated Q8_0
 * with progress + SHA verification), all 22 built-in voices across 9 languages,
 * cloned voices, and 5–8 s on-device voice cloning recorder.
 */
@Composable
fun NeuTtsVoiceStudioPanel(
    installState: NeuTtsInstallState,
    downloadProgress: NeuTtsDownloadProgress?,
    voices: List<NeuTtsVoice>,
    activeVoiceId: String,
    activeLanguage: String,
    isCloning: Boolean,
    clonePrompt: String,
    cloneStatus: String = "",
    onSelectVoice: (NeuTtsVoice) -> Unit,
    onDownloadModel: (String) -> Unit,
    onDownloadVoices: () -> Unit = {},
    onStartClone: (String, String) -> Unit,
    onCancelClone: () -> Unit,
    onDeleteClonedVoice: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var hfToken by remember { mutableStateOf("") }
    var languageFilter by remember { mutableStateOf<String?>(NeuTtsCatalog.baseLanguage(activeLanguage)) }
    var cloneName by remember { mutableStateOf("") }
    var cloneLanguage by remember { mutableStateOf(NeuTtsCatalog.baseLanguage(activeLanguage)) }
    val downloading = installState is NeuTtsInstallState.Downloading || installState is NeuTtsInstallState.Verifying
    val stockVoices = remember(voices, languageFilter) {
        voices.filter { !it.isCloned && (languageFilter == null || it.language == languageFilter) }
    }
    val clonedVoices = remember(voices) { voices.filter { it.isCloned } }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .rimModifier()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "NEUTTS MINI 1 · VOICE STUDIO",
                color = AuraPalette.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "22 voices · 9 languages",
                color = AuraPalette.Cyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // -------- install / download status --------
        when (installState) {
            is NeuTtsInstallState.Ready -> {
                val mode = if (installState.usingFallback) {
                    "Fallback synth (drop neutts.aar for neural voice)"
                } else {
                    "Native NeuTTS Mini 1 · ${installState.engineVersion}"
                }
                Text(
                    text = if (installState.modelFilesPresent) "Model ready · $mode" else "Ready · $mode",
                    color = if (installState.usingFallback) AuraPalette.Gold else AuraPalette.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "voices on device=${installState.voiceFileCount} · encoder=${installState.hasVoiceEncoder} · japanese=${installState.hasJapaneseDictionary}",
                    color = AuraPalette.TextMuted,
                    fontSize = 11.sp,
                )
            }
            is NeuTtsInstallState.NotInstalled -> {
                Text(
                    text = "Model files not installed (${installState.missingModelFiles.joinToString(", ")})",
                    color = AuraPalette.Crimson,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "Accept the license at huggingface.co/${NeuTtsCatalog.HF_REPO_ID}, then paste a read token below. " +
                        "The token is used once for the download and never stored.",
                    color = AuraPalette.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
            is NeuTtsInstallState.Preparing -> Text(installState.message, color = AuraPalette.Cyan, fontSize = 12.sp)
            is NeuTtsInstallState.Downloading -> Text(
                text = "${installState.file} · ${installState.fileIndex + 1}/${installState.fileCount} · ${(installState.overallFraction * 100).toInt()}%",
                color = AuraPalette.Cyan,
                fontSize = 12.sp,
            )
            is NeuTtsInstallState.Verifying -> Text("Verifying SHA-256 · ${installState.file}", color = AuraPalette.Gold, fontSize = 12.sp)
            is NeuTtsInstallState.Error -> Text(installState.message, color = AuraPalette.Crimson, fontSize = 12.sp)
        }

        if (downloadProgress != null) {
            val fraction = downloadProgress.overallFraction.coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
                color = AuraPalette.Cyan,
                trackColor = Color.White.copy(alpha = 0.08f),
            )
        }

        OutlinedTextField(
            value = hfToken,
            onValueChange = { hfToken = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !downloading,
            label = { Text("Hugging Face read token (hf_…)") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    val token = hfToken.trim()
                    if (token.isNotEmpty()) {
                        onDownloadModel(token)
                        hfToken = ""
                    }
                },
                enabled = hfToken.trim().isNotEmpty() && !downloading,
                colors = ButtonDefaults.buttonColors(containerColor = AuraPalette.Crimson.copy(alpha = 0.85f), contentColor = Color.White),
            ) {
                Text(if (downloading) "Downloading…" else "Download Q8_0 model")
            }
            OutlinedButton(onClick = onDownloadVoices, enabled = !downloading) {
                Text("Download 22 voices")
            }
        }

        Spacer(Modifier.height(2.dp))

        // -------- language filter --------
        Text("VOICES", color = AuraPalette.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LanguageChip(
                label = "All",
                selected = languageFilter == null,
                onClick = { languageFilter = null },
            )
            NeuTtsCatalog.baseLanguageCodes.take(5).forEach { code ->
                val lang = NeuTtsCatalog.language(code)
                LanguageChip(
                    label = code.uppercase(),
                    selected = languageFilter == code,
                    onClick = { languageFilter = code },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeuTtsCatalog.baseLanguageCodes.drop(5).forEach { code ->
                LanguageChip(
                    label = code.uppercase(),
                    selected = languageFilter == code,
                    onClick = { languageFilter = code },
                )
            }
        }

        stockVoices.forEach { voice ->
            VoiceRow(
                voice = voice,
                selected = voice.id == activeVoiceId,
                onClick = { onSelectVoice(voice) },
            )
        }

        if (clonedVoices.isNotEmpty()) {
            Text(
                text = "CLONED VOICES",
                color = AuraPalette.Gold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
            )
            clonedVoices.forEach { voice ->
                VoiceRow(
                    voice = voice,
                    selected = voice.id == activeVoiceId,
                    onClick = { onSelectVoice(voice) },
                    trailing = {
                        Text(
                            text = "Remove",
                            color = AuraPalette.Crimson,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clickable { onDeleteClonedVoice(voice.id) }
                                .padding(6.dp),
                        )
                    },
                )
            }
        }

        Spacer(Modifier.height(2.dp))

        // -------- 5-8 s local voice cloning --------
        Text(
            text = "CLONE YOUR VOICE · 5–8 s ON-DEVICE",
            color = AuraPalette.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
        )
        Text(
            text = "Read aloud: “$clonePrompt”",
            color = AuraPalette.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AuraPalette.Gold.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                .padding(12.dp),
        )
        OutlinedTextField(
            value = cloneName,
            onValueChange = { cloneName = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !isCloning,
            label = { Text("New voice name (e.g. “My Voice”)") },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Language", color = AuraPalette.TextMuted, fontSize = 11.sp)
            NeuTtsCatalog.baseLanguageCodes.take(5).forEach { code ->
                LanguageChip(
                    label = code.uppercase(),
                    selected = cloneLanguage == code,
                    onClick = { if (!isCloning) cloneLanguage = code },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            NeuTtsCatalog.baseLanguageCodes.drop(5).forEach { code ->
                LanguageChip(
                    label = code.uppercase(),
                    selected = cloneLanguage == code,
                    onClick = { if (!isCloning) cloneLanguage = code },
                )
            }
        }
        if (isCloning) {
            Text(
                text = cloneStatus.ifBlank { "Recording 6-second sample from Aura's 4-mic array…" },
                color = AuraPalette.Gold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = AuraPalette.Gold,
                trackColor = Color.White.copy(alpha = 0.08f),
            )
            OutlinedButton(onClick = onCancelClone) { Text("Cancel recording") }
        } else {
            Button(
                onClick = { onStartClone(cloneName.trim().ifEmpty { "My Voice" }, cloneLanguage) },
                colors = ButtonDefaults.buttonColors(containerColor = AuraPalette.Gold.copy(alpha = 0.9f), contentColor = Color(0xFF1A1200)),
            ) {
                Text("Record 6 s & Clone Voice", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LanguageChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val accent = if (selected) AuraPalette.Cyan else AuraPalette.TextMuted
    Box(
        modifier = Modifier
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = accent.copy(alpha = if (selected) 0.95f else 0.35f),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) AuraPalette.Cyan else AuraPalette.TextMuted,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

@Composable
private fun VoiceRow(
    voice: NeuTtsVoice,
    selected: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(12.dp)
    val accent = if (selected) AuraPalette.Crimson else Color.White.copy(alpha = 0.12f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(width = if (selected) 1.5.dp else 1.dp, color = accent, shape = shape)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "${voice.displayName}  ·  ${voice.gender}  ·  ${voice.language}",
                color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextPrimary.copy(alpha = 0.86f),
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
            Text(
                text = "${voice.id} — ${voice.description}",
                color = AuraPalette.TextMuted,
                fontSize = 11.sp,
            )
        }
        if (selected) {
            Text("ACTIVE", color = AuraPalette.Crimson, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
        trailing?.invoke()
    }
}

// ---------------------- composed full HUD overlay ----------------------

/**
 * Living spatial HUD overlay wired to a [VoiceToVoiceOrchestrator]:
 * orb + live word-timed subtitles + OpenAI login card + NeuTTS Voice Studio.
 */
@Composable
fun AuraVoiceAndOpenAiPanel(
    orchestrator: VoiceToVoiceOrchestrator,
    modifier: Modifier = Modifier,
) {
    val telemetry by orchestrator.telemetry.collectAsStateWithLifecycle()
    val authState by orchestrator.auth.authState.collectAsStateWithLifecycle()
    val clonedVoices by orchestrator.tts.clonedVoices.collectAsStateWithLifecycle()
    val installState by orchestrator.modelManager.state.collectAsStateWithLifecycle()
    val progress by orchestrator.modelManager.progress.collectAsStateWithLifecycle()
    val isCloning by orchestrator.isCloning.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val allVoices = remember(clonedVoices) { NeuTtsCatalog.voices + clonedVoices }

    AuraOverlayTheme {
        Column(
            modifier = modifier
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AuraVoiceOrb(
                telemetry = telemetry,
                onClick = {
                    when (telemetry.state) {
                        VoiceState.IDLE, VoiceState.ERROR -> orchestrator.startListening()
                        VoiceState.LISTENING -> orchestrator.stopListening()
                        VoiceState.THINKING, VoiceState.SPEAKING -> orchestrator.bargeIn()
                        VoiceState.CLONING -> orchestrator.cancelVoiceClone()
                    }
                },
            )
            Text(
                text = when (telemetry.state) {
                    VoiceState.IDLE -> "Tap the orb or say “Hey Aura”"
                    VoiceState.LISTENING -> "Listening…"
                    VoiceState.THINKING -> "Thinking with OpenAI…"
                    VoiceState.SPEAKING -> "Speaking with NeuTTS Mini 1 · TTFA ${"%.0f".format(telemetry.ttfaMs)} ms"
                    VoiceState.CLONING -> "Cloning voice on-device…"
                    VoiceState.ERROR -> "Voice error"
                },
                color = AuraPalette.TextMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )

            SpatialSubtitleBar(telemetry = telemetry, modifier = Modifier.fillMaxWidth())

            OpenAiAccountCard(
                authState = authState,
                authConnected = telemetry.authConnected,
                session = (authState as? OpenAiAuthState.SignedIn)?.session,
                onSignIn = { orchestrator.launchOpenAiLogin() },
                onCancelSignIn = { orchestrator.auth.cancelLogin() },
                onSignOut = { orchestrator.signOut() },
                onApiKeySubmit = { key -> runCatching { orchestrator.signInWithApiKey(key) } },
                modifier = Modifier.fillMaxWidth(),
            )

            NeuTtsVoiceStudioPanel(
                installState = installState,
                downloadProgress = progress,
                voices = allVoices,
                activeVoiceId = telemetry.activeVoiceId,
                activeLanguage = telemetry.language,
                isCloning = isCloning,
                clonePrompt = orchestrator.clonePromptSentence,
                cloneStatus = telemetry.partialTranscript,
                onSelectVoice = { voice ->
                    val targetLanguage = if (voice.language == "en" && telemetry.language == "en-GB") "en-GB" else voice.language
                    scope.launch {
                        runCatching { orchestrator.setVoicePersona(voice.id, targetLanguage, 1f) }
                    }
                },
                onDownloadModel = { token ->
                    scope.launch { orchestrator.downloadNeuTtsModel(token) }
                },
                onDownloadVoices = {
                    scope.launch { orchestrator.downloadNeuTtsVoices() }
                },
                onStartClone = { name, language -> orchestrator.startVoiceClone(name, language) },
                onCancelClone = { orchestrator.cancelVoiceClone() },
                onDeleteClonedVoice = { id -> orchestrator.tts.deleteClonedVoice(id) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun Modifier.rimModifier(
    accent: Color = AuraPalette.Crimson,
    cornerRadius: Dp = 16.dp,
    borderWidth: Dp = 1.5.dp,
): Modifier = this.border(
    width = borderWidth,
    brush = Brush.linearGradient(
        colors = listOf(
            accent.copy(alpha = 0.85f),
            AuraPalette.Cyan.copy(alpha = 0.75f),
        ),
    ),
    shape = RoundedCornerShape(cornerRadius),
)
