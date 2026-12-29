package com.bloodaura.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.neutts.NeuTtsCatalog
import com.bloodaura.neutts.NeuTtsInstallState
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.openai.OpenAiAuthSession
import com.bloodaura.openai.OpenAiAuthState
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraButtonStyle
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraSection
import com.bloodaura.ui.AuraSelectablePill
import com.bloodaura.ui.AuraTextField
import com.bloodaura.ui.AuraTileShape
import com.bloodaura.ui.auraSelectable
import kotlinx.coroutines.launch

/** Everything the voice page can ask for. */
interface VoiceSettingsActions {
    fun signIn()
    fun cancelSignIn()
    fun signOut()
    fun useApiKey(key: String)
    fun selectVoice(voice: NeuTtsVoice)
    fun deleteVoice(voice: NeuTtsVoice)
    fun downloadModel(token: String)
    fun startClone(name: String, language: String)
    fun cancelClone()
}

/**
 * Account and voice settings, wired to a running [VoiceToVoiceOrchestrator].
 *
 * [onSelectVoice] goes to the shell's command bus rather than straight to the
 * engine, so the workspace state, the agent and this page always agree.
 * [howItTalks] is the shell's own speed and caption controls, shown after the account.
 */
@Composable
fun VoiceSettingsPanel(
    orchestrator: VoiceToVoiceOrchestrator,
    onSelectVoice: (voiceId: String, language: String) -> Unit,
    howItTalks: @Composable () -> Unit = {},
    withMicrophone: (() -> Unit) -> Unit = { it() },
) {
    val telemetry by orchestrator.telemetry.collectAsStateWithLifecycle()
    val auth by orchestrator.auth.authState.collectAsStateWithLifecycle()
    val cloned by orchestrator.tts.clonedVoices.collectAsStateWithLifecycle()
    val install by orchestrator.modelManager.state.collectAsStateWithLifecycle()
    val cloning by orchestrator.isCloning.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var askedToClone by remember { mutableStateOf(false) }

    val actions = remember(orchestrator, onSelectVoice, withMicrophone) {
        object : VoiceSettingsActions {
            override fun signIn() = orchestrator.launchOpenAiLogin()
            override fun cancelSignIn() = orchestrator.auth.cancelLogin()
            override fun signOut() = orchestrator.signOut()
            override fun useApiKey(key: String) = orchestrator.signInWithApiKey(key)
            override fun selectVoice(voice: NeuTtsVoice) = onSelectVoice(voice.id, voice.language)
            override fun deleteVoice(voice: NeuTtsVoice) {
                val wasActive = orchestrator.telemetry.value.activeVoiceId == voice.id
                orchestrator.tts.deleteClonedVoice(voice.id)
                // Never leave a voice selected that no longer exists.
                if (wasActive) NeuTtsCatalog.resolveVoice(null, voice.language).let { onSelectVoice(it.id, it.language) }
            }
            override fun downloadModel(token: String) {
                scope.launch { orchestrator.downloadNeuTtsModel(token) }
            }
            override fun startClone(name: String, language: String) = withMicrophone {
                askedToClone = true
                orchestrator.startVoiceClone(name, language)
            }
            override fun cancelClone() = orchestrator.cancelVoiceClone()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
        AccountSection(auth, telemetry.authConnected, actions)
        WorkspaceShortcuts(orchestrator::runLocalShortcut)
        howItTalks()
        if (orchestrator.tts is AndroidDeviceSpeech) {
            DeviceVoiceSection(
                telemetry.language, telemetry.state, actions, orchestrator::previewDeviceVoice,
            )
        } else {
            VoicePicker(NeuTtsCatalog.voices + cloned, telemetry.activeVoiceId, telemetry.language, actions)
            NaturalVoiceSection(install, actions)
            CloneSection(
                prompt = orchestrator.clonePromptSentence,
                recording = cloning,
                status = telemetry.partialTranscript,
                problem = telemetry.assistantCaption.takeIf { askedToClone && telemetry.state == VoiceState.ERROR },
                language = telemetry.language,
                actions = actions,
            )
        }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(AuraTileShape).background(AuraPalette.Raised).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) { content() }
}

@Composable
private fun Note(text: String, color: Color = AuraPalette.TextSecondary) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

@Composable
private fun Problem(text: String) {
    Row(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AuraIcons.Alert, contentDescription = null, tint = AuraPalette.Amber, modifier = Modifier.size(20.dp))
        Note(text, AuraPalette.TextPrimary)
    }
}

/** What the account line says. Kept apart from the UI so every state can be checked. */
internal fun accountTitle(session: OpenAiAuthSession?): String = when {
    session == null -> "Connected"
    session.isApiKey -> "Connected with an API key"
    else -> session.planLabel
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountSection(state: OpenAiAuthState, connected: Boolean, actions: VoiceSettingsActions) {
    val signedIn = connected || state is OpenAiAuthState.SignedIn || state is OpenAiAuthState.Refreshing
    val session = (state as? OpenAiAuthState.SignedIn)?.session
    AuraSection("Account") {
        Card(Modifier.testTag("account")) {
            when {
                state is OpenAiAuthState.SigningIn -> {
                    Text("Finish signing in", style = MaterialTheme.typography.titleMedium)
                    Note("A browser window is open. Come back here when you’re done.")
                    AuraButton("Cancel", actions::cancelSignIn)
                }
                signedIn -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(AuraIcons.Check, contentDescription = null, tint = AuraPalette.Success, modifier = Modifier.size(24.dp))
                    Column(Modifier.weight(1f)) {
                        Text(accountTitle(session), style = MaterialTheme.typography.titleMedium)
                        Text(
                            session?.email?.takeIf { it.isNotBlank() }
                                ?: if (session?.isApiKey == true) "Usage is billed to your OpenAI account." else "Ready to talk",
                            style = MaterialTheme.typography.bodySmall,
                            color = AuraPalette.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AuraButton("Sign out", actions::signOut)
                }
                else -> {
                    var useKey by remember { mutableStateOf(false) }
                    Text("Ask ChatGPT", style = MaterialTheme.typography.titleMedium)
                    Note("Sign in for conversation and more commands. You can use workspace shortcuts without an account.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AuraButton("Sign in with ChatGPT", actions::signIn, icon = AuraIcons.User, style = AuraButtonStyle.PRIMARY)
                        AuraButton(
                            if (useKey) "Hide API key" else "Use an API key instead", { useKey = !useKey }, style = AuraButtonStyle.QUIET,
                        )
                    }
                    if (useKey) SecretField("OpenAI API key", "Connect", actions::useApiKey)
                }
            }
            if (state is OpenAiAuthState.Error) Problem(state.message)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceVoiceSection(
    language: String,
    state: VoiceState,
    actions: VoiceSettingsActions,
    preview: suspend () -> Boolean,
) {
    var playing by remember(language) { mutableStateOf(false) }
    var message by remember(language) { mutableStateOf("") }
    LaunchedEffect(language, playing) {
        if (playing) {
            message = ""
            if (!preview()) message = "No sample played. Check your offline voices in Android settings."
            playing = false
        }
    }
    AuraSection("Device voice") {
        Card {
            Note("Replies use an installed Android voice. If there’s no offline voice for this language, you’ll see captions.")
            FlowRow(
                Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NeuTtsCatalog.baseLanguageCodes.forEach { code ->
                    AuraSelectablePill(languageName(code), NeuTtsCatalog.baseLanguage(language) == code, Aura.colors.primary) {
                        playing = false
                        message = ""
                        actions.selectVoice(NeuTtsCatalog.resolveVoice(null, code))
                    }
                }
            }
            AuraButton(
                if (playing) "Stop sample" else "Play sample",
                { playing = !playing },
                enabled = playing || state == VoiceState.IDLE || state == VoiceState.ERROR,
            )
            if (message.isNotBlank()) Note(message)
            Note("Custom voices and recording require a build with the NeuTTS library and model.", AuraPalette.TextMuted)
        }
    }
}

@Composable
internal fun WorkspaceShortcuts(runCommand: suspend (String) -> AuraCommandResult) {
    var text by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val submit = {
        val command = text.trim()
        if (!running && command.isNotEmpty()) {
            running = true
            focus.clearFocus()
            scope.launch {
                try {
                    val result = runCommand(command)
                    reply = result.summary
                    if (result.success) text = ""
                } finally {
                    running = false
                }
            }
        }
    }
    Card {
        Text("Workspace shortcuts", style = MaterialTheme.typography.titleMedium)
        Note("Try “Open Solar”, “Focus mode” or “Recenter”. To reopen a layout, type “Open space” and its full name. Typed shortcuts stay on this device and use no microphone.")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AuraTextField(
                text, { text = it; reply = "" }, "Type a shortcut", Modifier.weight(1f),
                enabled = !running,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            )
            AuraButton("Run", submit, style = AuraButtonStyle.PRIMARY, enabled = !running && text.isNotBlank())
        }
        if (reply.isNotEmpty()) Note(reply)
    }
}

/** A masked field with one button. The value leaves the screen as soon as it is used. */
@Composable
private fun SecretField(label: String, action: String, onUse: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    val use = {
        val secret = value.trim()
        if (secret.isNotEmpty()) {
            value = ""
            onUse(secret)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        AuraTextField(
            value, { value = it }, label, Modifier.weight(1f),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { use() }),
        )
        AuraButton(action, use, style = AuraButtonStyle.PRIMARY, enabled = value.isNotBlank())
    }
}

/** Voices for one language, or the recorded ones when [language] is null. */
internal fun voicesFor(voices: List<NeuTtsVoice>, language: String?): List<NeuTtsVoice> =
    if (language == null) voices.filter { it.isCloned } else voices.filter { !it.isCloned && it.language == language }

private fun languageName(code: String): String = if (code == "en") "English" else NeuTtsCatalog.language(code).displayName

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoicePicker(voices: List<NeuTtsVoice>, activeId: String, activeLanguage: String, actions: VoiceSettingsActions) {
    val active = voices.firstOrNull { it.id == activeId }
    var language by remember(activeId) {
        mutableStateOf(if (active?.isCloned == true) null else active?.language ?: NeuTtsCatalog.baseLanguage(activeLanguage))
    }
    val hasOwn = voices.any { it.isCloned }
    val shown = voicesFor(voices, language)
    AuraSection("Voice", detail = "Speech is made on this device, so nothing it says leaves the glasses to be spoken.") {
        FlowRow(
            Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (hasOwn) AuraSelectablePill("Your voices", language == null, Aura.colors.primary) { language = null }
            NeuTtsCatalog.baseLanguageCodes.forEach { code ->
                AuraSelectablePill(languageName(code), language == code, Aura.colors.primary) { language = code }
            }
        }
        shown.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { voice -> VoiceCard(voice, voice.id == activeId, actions, Modifier.weight(1f)) }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun VoiceCard(voice: NeuTtsVoice, selected: Boolean, actions: VoiceSettingsActions, modifier: Modifier) {
    var confirming by remember(voice.id) { mutableStateOf(false) }
    val rim = if (selected) Aura.colors.primary else Color.Transparent
    if (confirming) {
        Row(
            modifier.clip(AuraTileShape).background(AuraPalette.Raised).padding(start = 18.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Delete ${voice.displayName}?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            AuraButton("Keep", { confirming = false }, style = AuraButtonStyle.QUIET)
            AuraButton("Delete", { actions.deleteVoice(voice) })
        }
        return
    }
    Row(
        modifier.clip(AuraTileShape).background(AuraPalette.Raised).border(2.dp, rim, AuraTileShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .auraSelectable(selected, AuraTileShape) { actions.selectVoice(voice) }
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Text(voice.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (voice.isCloned) "Recorded by you, ${languageName(voice.language)}" else voice.description,
                style = MaterialTheme.typography.bodySmall,
                color = AuraPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (voice.isCloned) AuraIconButton(AuraIcons.Trash, "Delete ${voice.displayName}", { confirming = true }, Modifier.padding(end = 6.dp))
    }
}

/** The line under "Natural voice" for each stage of the install. */
internal fun installSummary(state: NeuTtsInstallState): String = when (state) {
    is NeuTtsInstallState.Ready ->
        if (state.usingFallback) "This build uses an installed Android voice where available."
        else "Installed and ready."
    is NeuTtsInstallState.NotInstalled ->
        "About 240 MB. It’s free, but you need a Hugging Face account: accept the license there, then paste a read token. The token is used once and never saved."
    is NeuTtsInstallState.Preparing -> "Getting ready…"
    is NeuTtsInstallState.Downloading -> "Downloading file ${state.fileIndex + 1} of ${state.fileCount}"
    is NeuTtsInstallState.Verifying -> "Checking the download…"
    is NeuTtsInstallState.Error -> "The download didn’t finish. You can try again with your token."
}

@Composable
fun NaturalVoiceSection(state: NeuTtsInstallState, actions: VoiceSettingsActions) {
    val links = LocalUriHandler.current
    AuraSection("Natural voice") {
        Card(Modifier.testTag("natural-voice")) {
            Note(installSummary(state))
            when (state) {
                is NeuTtsInstallState.Downloading -> ProgressLine(state.overallFraction, "Download")
                is NeuTtsInstallState.Verifying -> ProgressLine(state.overallFraction, "Download")
                is NeuTtsInstallState.NotInstalled, is NeuTtsInstallState.Error -> {
                    if (state is NeuTtsInstallState.Error) Problem(state.message)
                    AuraButton(
                        "Open the license page",
                        { runCatching { links.openUri("https://huggingface.co/${NeuTtsCatalog.HF_REPO_ID}") } },
                        icon = AuraIcons.Globe,
                    )
                    SecretField("Hugging Face read token", "Download", actions::downloadModel)
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun ProgressLine(fraction: Float, label: String) {
    val done = fraction.coerceIn(0f, 1f)
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).height(8.dp).clip(CircleShape).background(AuraPalette.Line).semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(done, 0f..1f)
            },
        ) { Box(Modifier.fillMaxWidth(done).height(8.dp).background(Aura.colors.primary)) }
        Text("${(done * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CloneSection(
    prompt: String,
    recording: Boolean,
    status: String,
    problem: String?,
    language: String,
    actions: VoiceSettingsActions,
) {
    var name by remember { mutableStateOf("") }
    AuraSection("Use your own voice", detail = "Read one sentence aloud. The recording is about six seconds and stays on this device.") {
        Card(Modifier.testTag("clone")) {
            Text("“$prompt”", style = MaterialTheme.typography.titleLarge)
            if (recording) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AuraIcons.Mic, contentDescription = null, tint = Aura.colors.primary, modifier = Modifier.size(24.dp))
                    Text(
                        status.ifBlank { "Recording…" },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    AuraButton("Cancel", actions::cancelClone)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AuraTextField(name, { name = it }, "Name this voice", Modifier.weight(1f))
                    AuraButton(
                        "Record",
                        {
                            actions.startClone(name.trim(), NeuTtsCatalog.baseLanguage(language))
                            name = ""
                        },
                        icon = AuraIcons.Mic, style = AuraButtonStyle.PRIMARY, enabled = name.isNotBlank(),
                    )
                }
            }
            if (problem != null) Problem(problem)
        }
    }
}
