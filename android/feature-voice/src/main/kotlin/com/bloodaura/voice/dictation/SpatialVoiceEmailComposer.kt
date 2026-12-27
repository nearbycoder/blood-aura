package com.bloodaura.voice.dictation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.util.Locale

/** Stages of the hands-free spatial email drafting flow. */
@Serializable
enum class EmailComposerStage {
    IDLE,
    RECIPIENT,
    SUBJECT,
    BODY,
    REVIEW_CONFIRM,
    SENT,
}

/** Spoken tone presets available while drafting an email. */
@Serializable
enum class EmailTonePreset {
    CONCISE,
    PROFESSIONAL,
    WARM,
}

/**
 * Serializable snapshot of the email composer.
 *
 * All fields carry defaults so a snapshot round-trips across app restarts and
 * remains forward-compatible when new derived fields are added.
 */
@Serializable
data class EmailDraftSnapshot(
    val stage: EmailComposerStage = EmailComposerStage.IDLE,
    val recipient: String = "",
    val recipientValid: Boolean = false,
    val recipientError: String? = null,
    val subject: String = "",
    val body: String = "",
    val tone: EmailTonePreset = EmailTonePreset.PROFESSIONAL,
    val pendingSendRequested: Boolean = false,
    val lastReadBack: String? = null,
    val lastFeedback: String? = null,
    val lastCommand: String? = null,
    val sentAtEpochMillis: Long? = null,
    val revision: Long = 0L,
) {
    /** True only after [requestSend] armed sending during review. */
    val isSendArmed: Boolean
        get() = stage == EmailComposerStage.REVIEW_CONFIRM && pendingSendRequested

    /** Whether the draft currently satisfies the preconditions for arming send. */
    val canRequestSend: Boolean
        get() = stage == EmailComposerStage.REVIEW_CONFIRM && recipientValid && body.isNotBlank()

    /** Whether a confirmation would actually send right now. */
    val canConfirmSend: Boolean
        get() = isSendArmed && recipientValid && body.isNotBlank()
}

/** Result of normalizing and validating a spoken or typed email address. */
@Serializable
data class EmailAddressValidation(
    val isValid: Boolean,
    val normalized: String,
    val error: String? = null,
)

/** Bookkeeping record for a single sent email. */
@Serializable
data class SentEmail(
    val recipient: String,
    val subject: String,
    val body: String,
    val tone: EmailTonePreset,
    val sentAtEpochMillis: Long,
)

/** Outcome returned by every state-changing email composer call. */
data class EmailComposerResult(
    val applied: Boolean,
    val snapshot: EmailDraftSnapshot,
    val message: String? = null,
    val readBack: String? = null,
) {
    val stage: EmailComposerStage get() = snapshot.stage
    val success: Boolean get() = applied
}

/**
 * Normalizes spoken email addresses (for example "jane dot doe at example dot
 * com") and validates them against pragmatic RFC-style rules.
 */
object EmailAddressValidator {
    private const val MAX_TOTAL_LENGTH = 254
    private const val MAX_LOCAL_LENGTH = 64
    private const val MAX_DOMAIN_LENGTH = 253
    private const val MAX_LABEL_LENGTH = 63

    private val TRAILING_SPOKEN_PERIOD =
        Regex("\\b(?:full stop|period|comma)\\b\\s*$")
    private val SPOKEN_AT = Regex("\\s*\\bat\\b\\s*")
    private val SPOKEN_DOT = Regex("\\s*\\bdot\\b\\s*")
    private val SPOKEN_UNDERSCORE = Regex("\\s*\\bunderscore\\b\\s*")
    private val SPOKEN_DASH = Regex("\\s*\\b(?:dash|hyphen)\\b\\s*")
    private val SPOKEN_PLUS = Regex("\\s*\\bplus\\b\\s*")
    private val PUNCTUATION_SPACES = Regex("\\s*([@._+\\-])\\s*")

    private val LOCAL_PART_REGEX =
        Regex("^[a-z0-9_%+-]+(?:\\.[a-z0-9_%+-]+)*$")
    private val DOMAIN_LABEL_REGEX =
        Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
    private val TLD_REGEX = Regex("^[a-z]{2,63}$")

    /** Expands spoken tokens and strips sentence punctuation, without validating. */
    fun normalize(raw: String): String {
        val lowered = raw.trim().lowercase(Locale.ROOT).replace('’', '\'')
        if (lowered.isEmpty()) return ""
        var spoken = TRAILING_SPOKEN_PERIOD.replace(lowered, "")
        spoken = SPOKEN_AT.replace(spoken, "@")
        spoken = SPOKEN_DOT.replace(spoken, ".")
        spoken = SPOKEN_UNDERSCORE.replace(spoken, "_")
        spoken = SPOKEN_DASH.replace(spoken, "-")
        spoken = SPOKEN_PLUS.replace(spoken, "+")
        spoken = PUNCTUATION_SPACES.replace(spoken) { it.groupValues[1] }
        var text = spoken.trim('<', '>', '"', '\'', '(', ')', '[', ']')
        text = text.trimEnd('.', ',', ';', ':')
        return text.trim()
    }

    /** Returns true when [raw] normalizes to a valid email address. */
    fun isValid(raw: String): Boolean = validate(raw).isValid

    /** Normalizes and validates [raw], returning a structured result. */
    fun validate(raw: String): EmailAddressValidation {
        val normalized = normalize(raw)
        val error = when {
            normalized.isEmpty() -> "Email address is empty"
            normalized.length > MAX_TOTAL_LENGTH -> "Email address is too long"
            normalized.any { it.isWhitespace() } -> "Email address contains spaces"
            normalized.count { it == '@' } == 0 -> "Email address is missing @"
            normalized.count { it == '@' } > 1 -> "Email address must contain a single @"
            else -> validateParts(normalized)
        }
        return EmailAddressValidation(
            isValid = error == null,
            normalized = normalized,
            error = error,
        )
    }

    private fun validateParts(normalized: String): String? {
        val atIndex = normalized.indexOf('@')
        val local = normalized.substring(0, atIndex)
        val domain = normalized.substring(atIndex + 1)
        return when {
            local.isEmpty() -> "Email address is missing a local part"
            local.length > MAX_LOCAL_LENGTH -> "Email address local part is too long"
            !LOCAL_PART_REGEX.matches(local) -> "Email address local part is invalid"
            domain.isEmpty() -> "Email address is missing a domain"
            domain.length > MAX_DOMAIN_LENGTH -> "Email address domain is too long"
            else -> validateDomain(domain)
        }
    }

    private fun validateDomain(domain: String): String? {
        val labels = domain.split('.')
        if (labels.size < 2) {
            return "Email address domain must include a dot and a top-level domain"
        }
        if (labels.any { it.isEmpty() }) {
            return "Email address domain contains an empty label"
        }
        if (labels.any { it.length > MAX_LABEL_LENGTH }) {
            return "Email address domain label is too long"
        }
        if (labels.any { !DOMAIN_LABEL_REGEX.matches(it) }) {
            return "Email address domain label is invalid"
        }
        if (!TLD_REGEX.matches(labels.last())) {
            return "Email address top-level domain is invalid"
        }
        return null
    }
}

/**
 * Hands-free voice email composer for XREAL Aura spatial dictation.
 *
 * The composer is a strict sequential state machine:
 * `IDLE -> RECIPIENT -> SUBJECT -> BODY -> REVIEW_CONFIRM -> SENT`.
 * It understands spoken punctuation and editing commands, tone presets and a
 * two-step send gate. A single accidental utterance can never send an email:
 * [requestSend] only arms sending during review and [confirmSend] succeeds
 * only while that arming is still active. Every draft mutation (editing,
 * undo, clear, tone change, stage rewind) disarms the gate.
 */
class SpatialVoiceEmailComposer(
    initialTone: EmailTonePreset = EmailTonePreset.PROFESSIONAL,
    private val sentAtMillisProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    private val _snapshot = MutableStateFlow(EmailDraftSnapshot(tone = initialTone))
    val snapshot: StateFlow<EmailDraftSnapshot> = _snapshot.asStateFlow()

    private val _sentEmails = MutableStateFlow<List<SentEmail>>(emptyList())
    val sentEmails: StateFlow<List<SentEmail>> = _sentEmails.asStateFlow()

    val lastSentEmail: SentEmail? get() = _sentEmails.value.lastOrNull()

    private var stage: EmailComposerStage = EmailComposerStage.IDLE
    private var recipient: String = ""
    private var recipientValid: Boolean = false
    private var recipientError: String? = null
    private var subject: String = ""
    private var body: String = ""
    private var tone: EmailTonePreset = initialTone
    private var pendingSend: Boolean = false
    private var lastReadBack: String? = null
    private var lastFeedback: String? = null
    private var lastCommand: String? = null
    private var sentAtEpochMillis: Long? = null
    private var revision: Long = 0L
    private val sentList = ArrayList<SentEmail>()

    // ── Public read-only accessors ───────────────────────────────────────────

    val currentSnapshot: EmailDraftSnapshot get() = _snapshot.value
    val currentStage: EmailComposerStage get() = _snapshot.value.stage
    val currentTone: EmailTonePreset get() = _snapshot.value.tone

    // ── Lifecycle ────────────────────────────────────────────────────────────

    /** Starts a new draft by moving from IDLE into RECIPIENT. */
    fun start(): EmailComposerResult = synchronized(lock) { startLocked() }

    /** Discards any in-progress draft and returns to IDLE. Keeps tone by default. */
    fun reset(keepTone: Boolean = true): EmailComposerResult = synchronized(lock) {
        resetLocked(keepTone = keepTone, command = "reset")
    }

    /** Cancels any draft state and starts a fresh draft at RECIPIENT. */
    fun startNewDraft(): EmailComposerResult = synchronized(lock) { startNewDraftLocked() }

    // ── Recipient / subject / body ───────────────────────────────────────────

    /** Validates and sets the recipient, advancing to SUBJECT only when valid. */
    fun submitRecipient(raw: String): EmailComposerResult = synchronized(lock) {
        submitRecipientLocked(raw)
    }

    /** Sets the subject (empty allowed) and advances to BODY. */
    fun submitSubject(raw: String): EmailComposerResult = synchronized(lock) {
        submitSubjectLocked(raw)
    }

    /** Finishes the body and advances to REVIEW_CONFIRM (requires non-empty body). */
    fun submitBody(): EmailComposerResult = synchronized(lock) {
        submitBodyLocked(command = "review")
    }

    /** Aliases for [submitBody]. */
    fun finishBody(): EmailComposerResult = submitBody()
    fun reviewDraft(): EmailComposerResult = submitBody()

    /** Selects a tone preset for the draft. Disarms a pending send if changed. */
    fun setTone(newTone: EmailTonePreset): EmailComposerResult = synchronized(lock) {
        setToneLocked(newTone, command = "tone")
    }

    /** Removes the last sentence from the body (BODY or REVIEW_CONFIRM). */
    fun undoLastSentence(): EmailComposerResult = synchronized(lock) {
        undoLastSentenceLocked(command = "undo_sentence")
    }

    /** Clears the email body (BODY or REVIEW_CONFIRM). */
    fun clearBody(): EmailComposerResult = synchronized(lock) {
        clearBodyLocked(command = "clear_body")
    }

    // ── Read back ────────────────────────────────────────────────────────────

    /** Builds and records a spoken-style read-back of the current draft. */
    fun readBack(): EmailComposerResult = synchronized(lock) { readBackLocked() }

    // ── Two-step send gate ───────────────────────────────────────────────────

    /**
     * Step one of sending: arms the send gate while in REVIEW_CONFIRM.
     * Never transitions to SENT and never dispatches an email by itself.
     */
    fun requestSend(): EmailComposerResult = synchronized(lock) {
        requestSendLocked(command = "request_send")
    }

    /**
     * Step two of sending: sends only when [requestSend] is still armed.
     * Calling this without a pending request can never send anything.
     */
    fun confirmSend(): EmailComposerResult = synchronized(lock) {
        confirmSendLocked(command = "confirm_send")
    }

    /** Disarms a pending send request without changing the draft. */
    fun cancelSendRequest(): EmailComposerResult = synchronized(lock) {
        cancelSendRequestLocked(command = "cancel_send")
    }

    // ── Voice utterance entry point ──────────────────────────────────────────

    /** Alias for [processUtterance]. */
    fun dictate(raw: String): EmailComposerResult = processUtterance(raw)

    /**
     * Routes one finalized spoken utterance through the state machine:
     * global commands (tone, read back, cancel), the two-step send gate, then
     * stage-specific dictation and editing commands.
     */
    fun processUtterance(raw: String): EmailComposerResult = synchronized(lock) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            lastCommand = "empty"
            return finish(false, "Empty utterance")
        }
        val normalized = normalizeUtteranceCommand(trimmed)

        if (stage == EmailComposerStage.SENT) {
            if (normalized in EMAIL_START_COMMANDS) return startNewDraftLocked()
            if (normalized in EMAIL_READ_BACK_COMMANDS) return readBackLocked()
            lastCommand = "ignored_sent"
            return finish(false, "Email has already been sent. Say compose email to start a new draft")
        }

        if (normalized in EMAIL_START_COMMANDS) {
            if (stage == EmailComposerStage.IDLE) return startLocked()
            lastCommand = "start_rejected"
            return finish(false, "An email draft is already in progress. Say cancel draft to start over")
        }

        if (normalized in EMAIL_READ_BACK_COMMANDS) {
            if (stage == EmailComposerStage.IDLE) {
                lastCommand = "read_back"
                return finish(false, "No draft to read back")
            }
            return readBackLocked()
        }

        if (normalized in EMAIL_CANCEL_DRAFT_COMMANDS) {
            if (stage == EmailComposerStage.IDLE) {
                lastCommand = "cancel"
                return finish(false, "No draft to cancel")
            }
            return resetLocked(keepTone = true, command = "cancel_draft")
        }

        toneFromCommand(normalized)?.let { requestedTone ->
            return setToneLocked(requestedTone, command = "tone_spoken")
        }

        if (normalized in EMAIL_CONFIRM_SEND_COMMANDS) {
            if (stage == EmailComposerStage.REVIEW_CONFIRM) {
                return confirmSendLocked(command = "confirm_send_spoken")
            }
            lastCommand = "confirm_send_rejected"
            return finish(false, "No email was sent. Say send draft during review, then confirm send")
        }

        if (normalized in EMAIL_REQUEST_SEND_COMMANDS) {
            if (stage == EmailComposerStage.REVIEW_CONFIRM) {
                return requestSendLocked(command = "request_send_spoken")
            }
            lastCommand = "request_send_rejected"
            return finish(false, "Finish and review the draft before sending. No email was sent")
        }

        if (normalized in EMAIL_CANCEL_SEND_COMMANDS) {
            if (stage == EmailComposerStage.REVIEW_CONFIRM) {
                return cancelSendRequestLocked(command = "cancel_send_spoken")
            }
            lastCommand = "cancel_send"
            return finish(false, "No send request is pending. No email was sent")
        }

        return when (stage) {
            EmailComposerStage.IDLE -> {
                lastCommand = "unrecognized"
                finish(false, "No draft in progress. Say compose email to start")
            }

            EmailComposerStage.RECIPIENT -> {
                if (normalized in EMAIL_CLEAR_RECIPIENT_COMMANDS) {
                    recipient = ""
                    recipientValid = false
                    recipientError = null
                    lastCommand = "clear_recipient"
                    finish(true, "Recipient cleared")
                } else {
                    submitRecipientLocked(trimmed)
                }
            }

            EmailComposerStage.SUBJECT -> when {
                normalized in EMAIL_CLEAR_SUBJECT_COMMANDS -> {
                    subject = ""
                    lastCommand = "clear_subject"
                    finish(true, "Subject cleared")
                }

                normalized in EMAIL_SKIP_SUBJECT_COMMANDS -> {
                    subject = ""
                    stage = EmailComposerStage.BODY
                    pendingSend = false
                    lastCommand = "skip_subject"
                    finish(true, "Subject skipped. Dictate the email body")
                }

                normalized in EMAIL_NEXT_SUBJECT_COMMANDS -> {
                    stage = EmailComposerStage.BODY
                    pendingSend = false
                    lastCommand = "subject_next"
                    finish(true, "Dictate the email body")
                }

                else -> submitSubjectLocked(trimmed)
            }

            EmailComposerStage.BODY -> when {
                normalized in EMAIL_UNDO_BODY_COMMANDS ->
                    undoLastSentenceLocked(command = "undo_sentence_spoken")

                normalized in EMAIL_CLEAR_BODY_COMMANDS ->
                    clearBodyLocked(command = "clear_body_spoken")

                normalized in EMAIL_REVIEW_COMMANDS ->
                    submitBodyLocked(command = "review_spoken")

                else -> appendBodyUtteranceLocked(trimmed)
            }

            EmailComposerStage.REVIEW_CONFIRM -> when {
                normalized in EMAIL_EDIT_BODY_COMMANDS -> {
                    pendingSend = false
                    stage = EmailComposerStage.BODY
                    lastCommand = "edit_body"
                    finish(true, "Editing body")
                }

                normalized in EMAIL_EDIT_SUBJECT_COMMANDS -> {
                    pendingSend = false
                    stage = EmailComposerStage.SUBJECT
                    lastCommand = "edit_subject"
                    finish(true, "Editing subject")
                }

                normalized in EMAIL_EDIT_RECIPIENT_COMMANDS -> {
                    pendingSend = false
                    stage = EmailComposerStage.RECIPIENT
                    lastCommand = "edit_recipient"
                    finish(true, "Editing recipient")
                }

                normalized in EMAIL_UNDO_BODY_COMMANDS ->
                    undoLastSentenceLocked(command = "undo_sentence_spoken")

                normalized in EMAIL_CLEAR_BODY_COMMANDS ->
                    clearBodyLocked(command = "clear_body_spoken")

                else -> {
                    lastCommand = "review_unrecognized"
                    finish(
                        false,
                        "Draft is in review. Say read it back, request send, confirm send, " +
                            "edit body, or cancel send",
                    )
                }
            }

            EmailComposerStage.SENT -> {
                lastCommand = "ignored_sent"
                finish(false, "Email has already been sent")
            }
        }
    }

    // ── Locked lifecycle implementations ─────────────────────────────────────

    private fun startLocked(): EmailComposerResult {
        if (stage != EmailComposerStage.IDLE) {
            lastCommand = "start_rejected"
            return finish(false, "An email draft is already in progress")
        }
        stage = EmailComposerStage.RECIPIENT
        pendingSend = false
        lastCommand = "start"
        return finish(true, "Dictate the recipient email address")
    }

    private fun resetLocked(keepTone: Boolean, command: String): EmailComposerResult {
        clearDraftFields()
        stage = EmailComposerStage.IDLE
        if (!keepTone) tone = EmailTonePreset.PROFESSIONAL
        lastCommand = command
        return finish(true, "Email draft discarded")
    }

    private fun startNewDraftLocked(): EmailComposerResult {
        clearDraftFields()
        stage = EmailComposerStage.RECIPIENT
        lastCommand = "new_draft"
        return finish(true, "Dictate the recipient email address")
    }

    private fun clearDraftFields() {
        recipient = ""
        recipientValid = false
        recipientError = null
        subject = ""
        body = ""
        pendingSend = false
        lastReadBack = null
        sentAtEpochMillis = null
    }

    // ── Locked field implementations ─────────────────────────────────────────

    private fun submitRecipientLocked(raw: String): EmailComposerResult {
        if (stage != EmailComposerStage.RECIPIENT) {
            lastCommand = "recipient_rejected"
            return finish(false, "Recipient can only be set while awaiting a recipient")
        }
        val trimmed = raw.trim()
        val validation = EmailAddressValidator.validate(trimmed)
        if (!validation.isValid) {
            recipient = trimmed
            recipientValid = false
            recipientError = validation.error ?: "Invalid email address"
            lastCommand = "recipient_invalid"
            return finish(false, "Invalid email address: $recipientError")
        }
        recipient = validation.normalized
        recipientValid = true
        recipientError = null
        pendingSend = false
        stage = EmailComposerStage.SUBJECT
        lastCommand = "recipient"
        return finish(true, "Recipient set to $recipient. Dictate the subject")
    }

    private fun submitSubjectLocked(raw: String): EmailComposerResult {
        if (stage != EmailComposerStage.SUBJECT) {
            lastCommand = "subject_rejected"
            return finish(false, "Subject can only be set while awaiting a subject")
        }
        subject = formatSpokenSubject(raw)
        pendingSend = false
        stage = EmailComposerStage.BODY
        lastCommand = "subject"
        return finish(true, "Subject set. Dictate the email body")
    }

    private fun submitBodyLocked(command: String): EmailComposerResult {
        if (stage != EmailComposerStage.BODY) {
            lastCommand = "review_rejected"
            return finish(false, "Email body can only be finished from the body stage")
        }
        if (!recipientValid || recipient.isBlank()) {
            lastCommand = "review_rejected"
            return finish(false, "A valid recipient is required before review")
        }
        if (body.isBlank()) {
            lastCommand = "review_rejected"
            return finish(false, "Email body is empty")
        }
        pendingSend = false
        stage = EmailComposerStage.REVIEW_CONFIRM
        lastCommand = command
        return finish(true, "Review draft. Say read it back, request send, or edit body")
    }

    private fun appendBodyUtteranceLocked(raw: String): EmailComposerResult {
        if (stage != EmailComposerStage.BODY) {
            lastCommand = "body_rejected"
            return finish(false, "Email body is not active")
        }
        val updated = SpokenTextFormatter(body).apply { appendUtterance(raw) }.result()
        if (updated == body) {
            lastCommand = "body_noop"
            return finish(false, "No body change")
        }
        body = updated
        pendingSend = false
        lastCommand = "body"
        return finish(true, "Body updated")
    }

    private fun setToneLocked(newTone: EmailTonePreset, command: String): EmailComposerResult {
        if (stage == EmailComposerStage.SENT) {
            lastCommand = command
            return finish(false, "Email has already been sent")
        }
        if (tone == newTone) {
            lastCommand = command
            return finish(false, "Tone is already ${newTone.name.lowercase(Locale.ROOT)}")
        }
        tone = newTone
        pendingSend = false
        lastCommand = "$command:${newTone.name.lowercase(Locale.ROOT)}"
        return finish(true, "Tone set to ${newTone.name.lowercase(Locale.ROOT)}")
    }

    private fun undoLastSentenceLocked(command: String): EmailComposerResult {
        if (stage != EmailComposerStage.BODY && stage != EmailComposerStage.REVIEW_CONFIRM) {
            lastCommand = command
            return finish(false, "No body sentence to remove")
        }
        if (body.isBlank()) {
            lastCommand = command
            return finish(false, "Nothing to undo")
        }
        val updated = removeLastEmailSentence(body)
        if (updated == body) {
            lastCommand = command
            return finish(false, "Nothing to undo")
        }
        body = updated
        if (stage == EmailComposerStage.REVIEW_CONFIRM) pendingSend = false
        lastCommand = command
        return finish(true, "Last sentence removed")
    }

    private fun clearBodyLocked(command: String): EmailComposerResult {
        if (stage != EmailComposerStage.BODY && stage != EmailComposerStage.REVIEW_CONFIRM) {
            lastCommand = command
            return finish(false, "No body to clear")
        }
        if (body.isEmpty()) {
            lastCommand = command
            return finish(false, "Email body is already empty")
        }
        body = ""
        if (stage == EmailComposerStage.REVIEW_CONFIRM) pendingSend = false
        lastCommand = command
        return finish(true, "Email body cleared")
    }

    private fun readBackLocked(): EmailComposerResult {
        val text = buildReadBackText()
        lastReadBack = text
        lastCommand = "read_back"
        return finish(true, "Reading draft back", readBack = text)
    }

    // ── Locked two-step send gate ────────────────────────────────────────────

    private fun requestSendLocked(command: String): EmailComposerResult {
        lastCommand = command
        if (stage != EmailComposerStage.REVIEW_CONFIRM) {
            return finish(false, "Email is not in review; nothing was sent")
        }
        if (!recipientValid || recipient.isBlank()) {
            return finish(false, "Cannot send without a valid recipient")
        }
        if (body.isBlank()) {
            return finish(false, "Cannot send an empty email body")
        }
        if (pendingSend) {
            return finish(false, "Send is already armed. Say confirm send to send")
        }
        pendingSend = true
        return finish(
            true,
            "Send armed for $recipient. Say confirm send to send, or cancel send",
        )
    }

    private fun confirmSendLocked(command: String): EmailComposerResult {
        lastCommand = command
        if (stage == EmailComposerStage.SENT) {
            return finish(false, "Email has already been sent")
        }
        if (stage != EmailComposerStage.REVIEW_CONFIRM) {
            return finish(false, "Email is not ready to send; nothing was sent")
        }
        if (!pendingSend) {
            return finish(false, "Send was not requested; say send draft first")
        }
        if (!recipientValid || recipient.isBlank()) {
            pendingSend = false
            return finish(false, "Cannot send without a valid recipient")
        }
        if (body.isBlank()) {
            pendingSend = false
            return finish(false, "Cannot send an empty email body")
        }
        val timestamp = sentAtMillisProvider()
        val sent = SentEmail(
            recipient = recipient,
            subject = subject,
            body = body,
            tone = tone,
            sentAtEpochMillis = timestamp,
        )
        sentList.add(sent)
        _sentEmails.value = sentList.toList()
        pendingSend = false
        sentAtEpochMillis = timestamp
        stage = EmailComposerStage.SENT
        return finish(true, "Email sent to $recipient")
    }

    private fun cancelSendRequestLocked(command: String): EmailComposerResult {
        lastCommand = command
        if (stage != EmailComposerStage.REVIEW_CONFIRM || !pendingSend) {
            return finish(false, "No send request is pending; nothing was sent")
        }
        pendingSend = false
        return finish(true, "Send cancelled. Draft was not sent")
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun buildReadBackText(): String {
        val to = recipient.ifBlank { "(no recipient)" }
        val subjectText = subject.ifBlank { "(no subject)" }
        val bodyText = body.ifBlank { "(empty body)" }
        return "To: $to. Subject: $subjectText. Body: $bodyText"
    }

    private fun finish(
        applied: Boolean,
        message: String? = null,
        readBack: String? = null,
    ): EmailComposerResult {
        lastFeedback = message
        revision += 1L
        val snapshot = EmailDraftSnapshot(
            stage = stage,
            recipient = recipient,
            recipientValid = recipientValid,
            recipientError = recipientError,
            subject = subject,
            body = body,
            tone = tone,
            pendingSendRequested = pendingSend,
            lastReadBack = lastReadBack,
            lastFeedback = lastFeedback,
            lastCommand = lastCommand,
            sentAtEpochMillis = sentAtEpochMillis,
            revision = revision,
        )
        _snapshot.value = snapshot
        return EmailComposerResult(
            applied = applied,
            snapshot = snapshot,
            message = message,
            readBack = readBack,
        )
    }
}

// ── Spoken command vocabularies ──────────────────────────────────────────────

private val EMAIL_START_COMMANDS = setOf(
    "compose email",
    "compose an email",
    "new email",
    "start email",
    "start an email",
    "start new email",
    "start a new email",
    "start new draft",
    "draft email",
    "draft an email",
    "draft a new email",
    "write email",
    "write an email",
    "write a new email",
    "new draft",
)

private val EMAIL_READ_BACK_COMMANDS = setOf(
    "read it back",
    "read back",
    "read that back",
    "read it back to me",
    "read draft",
    "read the draft",
    "read email",
    "read the email",
)

private val EMAIL_CANCEL_DRAFT_COMMANDS = setOf(
    "cancel",
    "cancel draft",
    "cancel the draft",
    "cancel email",
    "cancel the email",
    "discard draft",
    "discard the draft",
    "discard email",
    "start over",
    "reset draft",
    "delete draft",
)

private val EMAIL_REQUEST_SEND_COMMANDS = setOf(
    "send",
    "send it",
    "send email",
    "send the email",
    "send draft",
    "send the draft",
    "send message",
    "send the message",
    "send now",
    "request send",
    "ready to send",
    "arm send",
)

private val EMAIL_CONFIRM_SEND_COMMANDS = setOf(
    "confirm send",
    "confirm and send",
    "confirm email send",
    "yes confirm send",
)

private val EMAIL_CANCEL_SEND_COMMANDS = setOf(
    "cancel send",
    "cancel sending",
    "cancel the send",
    "don't send",
    "do not send",
    "never mind send",
    "nevermind send",
    "disarm send",
    "abort send",
)

private val EMAIL_UNDO_BODY_COMMANDS = setOf(
    "scratch that",
    "scratch this",
    "undo last sentence",
    "undo that sentence",
    "undo that",
    "delete last sentence",
    "remove last sentence",
    "strike that",
)

private val EMAIL_CLEAR_BODY_COMMANDS = setOf(
    "clear body",
    "clear the body",
    "delete body",
    "delete the body",
    "erase body",
    "erase the body",
    "empty body",
)

private val EMAIL_REVIEW_COMMANDS = setOf(
    "done",
    "finish",
    "finished",
    "review",
    "review draft",
    "review the draft",
    "review it",
    "review email",
    "review the email",
    "that's it",
    "move to review",
    "next",
)

private val EMAIL_NEXT_SUBJECT_COMMANDS = setOf(
    "next",
    "continue",
    "done",
    "skip",
)

private val EMAIL_SKIP_SUBJECT_COMMANDS = setOf(
    "skip subject",
    "no subject",
    "without subject",
    "without a subject",
)

private val EMAIL_CLEAR_SUBJECT_COMMANDS = setOf(
    "clear subject",
    "clear the subject",
    "delete subject",
)

private val EMAIL_CLEAR_RECIPIENT_COMMANDS = setOf(
    "clear recipient",
    "clear the recipient",
    "delete recipient",
)

private val EMAIL_EDIT_BODY_COMMANDS = setOf(
    "edit body",
    "edit the body",
    "change body",
    "change the body",
    "back to body",
    "go back",
    "back",
)

private val EMAIL_EDIT_SUBJECT_COMMANDS = setOf(
    "edit subject",
    "edit the subject",
    "change subject",
    "change the subject",
    "back to subject",
)

private val EMAIL_EDIT_RECIPIENT_COMMANDS = setOf(
    "edit recipient",
    "edit the recipient",
    "change recipient",
    "change the recipient",
    "back to recipient",
)

private val EMAIL_COMMAND_WHITESPACE = Regex("\\s+")

private fun normalizeUtteranceCommand(raw: String): String =
    raw.lowercase(Locale.ROOT)
        .replace('’', '\'')
        .replace(EMAIL_COMMAND_WHITESPACE, " ")
        .trim()
        .trimEnd('.', '!', '?', ',', ';', ':')

private fun toneFromCommand(normalized: String): EmailTonePreset? = when (normalized) {
    "concise",
    "concise tone",
    "tone concise",
    "set tone concise",
    "set tone to concise",
    "be concise",
    "make it concise",
    "make it shorter",
    "shorter" -> EmailTonePreset.CONCISE

    "professional",
    "professional tone",
    "tone professional",
    "set tone professional",
    "set tone to professional",
    "be professional",
    "make it professional",
    "more professional" -> EmailTonePreset.PROFESSIONAL

    "warm",
    "warm tone",
    "tone warm",
    "set tone warm",
    "set tone to warm",
    "be warm",
    "make it warm",
    "warmer",
    "friendlier" -> EmailTonePreset.WARM

    else -> null
}

// ── Spoken punctuation formatting for subject/body ───────────────────────────

private enum class SpokenPunctuationKind {
    PERIOD,
    COMMA,
    QUESTION_MARK,
    EXCLAMATION_POINT,
    COLON,
    SEMICOLON,
    OPEN_QUOTE,
    CLOSE_QUOTE,
    DASH,
    PARAGRAPH,
    NEWLINE,
    APOSTROPHE,
    HYPHEN,
    ELLIPSIS,
}

private val SPOKEN_PUNCTUATION_PHRASES: List<Pair<List<String>, SpokenPunctuationKind>> = listOf(
    listOf("new", "paragraph") to SpokenPunctuationKind.PARAGRAPH,
    listOf("new", "line") to SpokenPunctuationKind.NEWLINE,
    listOf("newline") to SpokenPunctuationKind.NEWLINE,
    listOf("full", "stop") to SpokenPunctuationKind.PERIOD,
    listOf("period") to SpokenPunctuationKind.PERIOD,
    listOf("comma") to SpokenPunctuationKind.COMMA,
    listOf("question", "mark") to SpokenPunctuationKind.QUESTION_MARK,
    listOf("exclamation", "point") to SpokenPunctuationKind.EXCLAMATION_POINT,
    listOf("exclamation", "mark") to SpokenPunctuationKind.EXCLAMATION_POINT,
    listOf("exclamation") to SpokenPunctuationKind.EXCLAMATION_POINT,
    listOf("colon") to SpokenPunctuationKind.COLON,
    listOf("semicolon") to SpokenPunctuationKind.SEMICOLON,
    listOf("semi", "colon") to SpokenPunctuationKind.SEMICOLON,
    listOf("open", "quote") to SpokenPunctuationKind.OPEN_QUOTE,
    listOf("open", "quotes") to SpokenPunctuationKind.OPEN_QUOTE,
    listOf("quote", "open") to SpokenPunctuationKind.OPEN_QUOTE,
    listOf("close", "quote") to SpokenPunctuationKind.CLOSE_QUOTE,
    listOf("close", "quotes") to SpokenPunctuationKind.CLOSE_QUOTE,
    listOf("quote", "close") to SpokenPunctuationKind.CLOSE_QUOTE,
    listOf("end", "quote") to SpokenPunctuationKind.CLOSE_QUOTE,
    listOf("em", "dash") to SpokenPunctuationKind.DASH,
    listOf("dash") to SpokenPunctuationKind.DASH,
    listOf("hyphen") to SpokenPunctuationKind.HYPHEN,
    listOf("apostrophe") to SpokenPunctuationKind.APOSTROPHE,
    listOf("ellipsis") to SpokenPunctuationKind.ELLIPSIS,
).sortedByDescending { it.first.size }

private val EMAIL_WORD_WHITESPACE = Regex("\\s+")

private fun formatSpokenSubject(raw: String): String =
    SpokenTextFormatter().apply { appendUtterance(raw) }.result()
        .replace(EMAIL_COMMAND_WHITESPACE, " ")
        .trim()

private class SpokenTextFormatter(initialText: String = "") {
    private val out = StringBuilder()
    private var capitalizeNext: Boolean
    private var noSpaceBeforeNext: Boolean = false

    init {
        out.append(initialText.trimEnd(' ', '\t'))
        capitalizeNext = computeCapitalizeNext(out)
    }

    fun appendUtterance(raw: String) {
        val tokens = raw.trim().split(EMAIL_WORD_WHITESPACE).filter { it.isNotEmpty() }
        var index = 0
        while (index < tokens.size) {
            val match = findPunctuationPhrase(tokens, index)
            if (match != null) {
                appendPunctuation(match.second)
                index += match.first
            } else {
                appendWord(tokens[index])
                index += 1
            }
        }
    }

    fun result(): String = out.toString().trimEnd(' ', '\t')

    private fun findPunctuationPhrase(
        tokens: List<String>,
        startIndex: Int,
    ): Pair<Int, SpokenPunctuationKind>? {
        for ((phrase, kind) in SPOKEN_PUNCTUATION_PHRASES) {
            if (startIndex + phrase.size > tokens.size) continue
            var matches = true
            for (offset in phrase.indices) {
                if (normalizeSpokenToken(tokens[startIndex + offset]) != phrase[offset]) {
                    matches = false
                    break
                }
            }
            if (matches) return phrase.size to kind
        }
        return null
    }

    private fun appendWord(raw: String) {
        if (raw.isEmpty()) return
        if (out.isNotEmpty() && !noSpaceBeforeNext) {
            val last = out.last()
            if (last != '\n' && last != ' ' && last != '\t' && last != '(') {
                out.append(' ')
            }
        }
        val word = if (capitalizeNext) capitalizeEmailWord(raw) else raw
        out.append(word)
        capitalizeNext = false
        noSpaceBeforeNext = false
    }

    private fun appendPunctuation(kind: SpokenPunctuationKind) {
        when (kind) {
            SpokenPunctuationKind.PERIOD -> appendTerminator('.')
            SpokenPunctuationKind.COMMA -> appendInlinePunctuation(',')
            SpokenPunctuationKind.QUESTION_MARK -> appendTerminator('?')
            SpokenPunctuationKind.EXCLAMATION_POINT -> appendTerminator('!')
            SpokenPunctuationKind.COLON -> appendInlinePunctuation(':')
            SpokenPunctuationKind.SEMICOLON -> appendInlinePunctuation(';')
            SpokenPunctuationKind.OPEN_QUOTE -> appendOpenQuote()
            SpokenPunctuationKind.CLOSE_QUOTE -> appendCloseQuote()
            SpokenPunctuationKind.DASH -> appendDash()
            SpokenPunctuationKind.PARAGRAPH -> appendParagraph()
            SpokenPunctuationKind.NEWLINE -> appendNewline()
            SpokenPunctuationKind.APOSTROPHE -> appendTightSymbol('\'')
            SpokenPunctuationKind.HYPHEN -> appendTightSymbol('-')
            SpokenPunctuationKind.ELLIPSIS -> appendEllipsis()
        }
    }

    private fun appendTerminator(symbol: Char) {
        trimTrailingSpaces()
        out.append(symbol)
        capitalizeNext = true
        noSpaceBeforeNext = false
    }

    private fun appendInlinePunctuation(symbol: Char) {
        trimTrailingSpaces()
        out.append(symbol)
        noSpaceBeforeNext = false
    }

    private fun appendOpenQuote() {
        if (out.isNotEmpty()) {
            val last = out.last()
            if (last != '\n' && last != ' ' && last != '\t' && last != '(') {
                out.append(' ')
            }
        }
        out.append('"')
        noSpaceBeforeNext = true
    }

    private fun appendCloseQuote() {
        trimTrailingSpaces()
        out.append('"')
        noSpaceBeforeNext = false
    }

    private fun appendTightSymbol(symbol: Char) {
        trimTrailingSpaces()
        out.append(symbol)
        noSpaceBeforeNext = true
    }

    private fun appendDash() {
        trimTrailingSpaces()
        if (out.isNotEmpty() && out.last() != '\n') out.append(' ')
        out.append('—')
        out.append(' ')
        capitalizeNext = false
        noSpaceBeforeNext = true
    }

    private fun appendParagraph() {
        while (out.isNotEmpty() &&
            (out.last() == ' ' || out.last() == '\t' || out.last() == '\n')
        ) {
            out.setLength(out.length - 1)
        }
        if (out.isNotEmpty()) out.append("\n\n")
        capitalizeNext = true
        noSpaceBeforeNext = false
    }

    private fun appendNewline() {
        trimTrailingSpaces()
        if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
        capitalizeNext = true
        noSpaceBeforeNext = false
    }

    private fun appendEllipsis() {
        trimTrailingSpaces()
        out.append("...")
        capitalizeNext = true
        noSpaceBeforeNext = false
    }

    private fun trimTrailingSpaces() {
        while (out.isNotEmpty() && (out.last() == ' ' || out.last() == '\t')) {
            out.setLength(out.length - 1)
        }
    }
}

private fun normalizeSpokenToken(token: String): String =
    token.lowercase(Locale.ROOT).trim('.', ',', '!', '?', ';', ':', '"', '(', ')')

private fun capitalizeEmailWord(value: String): String {
    if (value.isEmpty() || !value[0].isLowerCase()) return value
    return value[0].uppercaseChar() + value.substring(1)
}

private fun computeCapitalizeNext(text: CharSequence): Boolean {
    var index = text.length - 1
    while (index >= 0 &&
        (text[index] == ' ' || text[index] == '\t' || text[index] == '"' ||
            text[index] == '\'' || text[index] == ')' || text[index] == ']')
    ) {
        index -= 1
    }
    if (index < 0) return true
    val last = text[index]
    return last == '\n' || last in ".!?…"
}

/**
 * Removes the final sentence from [text], keeping earlier sentences intact.
 * Handles sentence terminators, closing quotes and paragraph/newline breaks.
 */
private fun removeLastEmailSentence(text: String): String {
    var end = text.length
    while (end > 0 &&
        (text[end - 1].isWhitespace() || text[end - 1] in "\"')]}»”’")
    ) {
        end -= 1
    }
    while (end > 0 && text[end - 1] in ".!?…") {
        end -= 1
    }

    var boundary = -1
    for (index in end - 1 downTo 0) {
        val ch = text[index]
        if (ch == '\n') {
            boundary = index
            break
        }
        if (ch in ".!?…" && index + 1 < end && text[index + 1].isWhitespace()) {
            boundary = index
            break
        }
    }
    if (boundary < 0) return ""
    val keepEnd = if (text[boundary] == '\n') boundary else boundary + 1
    return text.substring(0, keepEnd).trimEnd()
}
