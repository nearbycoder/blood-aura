package com.bloodaura.voice.dictation

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialVoiceEmailComposerTest {

    private fun composer(
        tone: EmailTonePreset = EmailTonePreset.PROFESSIONAL,
        clock: () -> Long = { 1_700_000_000_000L },
    ): SpatialVoiceEmailComposer = SpatialVoiceEmailComposer(
        initialTone = tone,
        sentAtMillisProvider = clock,
    )

    private fun SpatialVoiceEmailComposer.beginToBody(
        recipient: String = "alice@example.com",
        subject: String = "Quarterly update",
    ) {
        assertTrue(start().applied)
        assertTrue(submitRecipient(recipient).applied)
        assertTrue(submitSubject(subject).applied)
    }

    private fun SpatialVoiceEmailComposer.beginToReview(
        recipient: String = "alice@example.com",
        subject: String = "Quarterly update",
        bodyUtterance: String = "hello team period",
    ) {
        beginToBody(recipient, subject)
        assertTrue(processUtterance(bodyUtterance).applied)
        assertTrue(submitBody().applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, currentStage)
    }

    private fun bodyAfter(vararg utterances: String): String {
        val composer = composer()
        composer.beginToBody()
        utterances.forEach { utterance ->
            assertTrue(
                "Utterance should apply: $utterance",
                composer.processUtterance(utterance).applied,
            )
        }
        return composer.snapshot.value.body
    }

    // ── Initial state and enums ──────────────────────────────────────────────

    @Test
    fun initialStateIsIdleWithDocumentedDefaults() {
        val composer = composer()
        val snapshot = composer.snapshot.value

        assertEquals(EmailComposerStage.IDLE, snapshot.stage)
        assertEquals("", snapshot.recipient)
        assertFalse(snapshot.recipientValid)
        assertNull(snapshot.recipientError)
        assertEquals("", snapshot.subject)
        assertEquals("", snapshot.body)
        assertEquals(EmailTonePreset.PROFESSIONAL, snapshot.tone)
        assertFalse(snapshot.pendingSendRequested)
        assertFalse(snapshot.isSendArmed)
        assertFalse(snapshot.canRequestSend)
        assertFalse(snapshot.canConfirmSend)
        assertNull(snapshot.lastReadBack)
        assertNull(snapshot.lastFeedback)
        assertNull(snapshot.lastCommand)
        assertNull(snapshot.sentAtEpochMillis)
        assertEquals(0L, snapshot.revision)
        assertTrue(composer.sentEmails.value.isEmpty())
        assertNull(composer.lastSentEmail)
    }

    @Test
    fun initialToneIsRespected() {
        assertEquals(EmailTonePreset.WARM, composer(tone = EmailTonePreset.WARM).currentTone)
        assertEquals(EmailTonePreset.CONCISE, composer(tone = EmailTonePreset.CONCISE).currentTone)
    }

    @Test
    fun stateAndToneEnumsExposeRequiredNames() {
        assertEquals(
            listOf("IDLE", "RECIPIENT", "SUBJECT", "BODY", "REVIEW_CONFIRM", "SENT"),
            EmailComposerStage.values().map { it.name },
        )
        assertEquals(
            listOf("CONCISE", "PROFESSIONAL", "WARM"),
            EmailTonePreset.values().map { it.name },
        )
    }

    // ── Full flow and two-step send gate ─────────────────────────────────────

    @Test
    fun fullHandsFreeFlowReachesSentOnlyAfterRequestAndConfirm() {
        val composer = composer(clock = { 42_000L })

        assertTrue(composer.processUtterance("compose email").applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)

        val recipientResult = composer.processUtterance("alice at example dot com")
        assertTrue(recipientResult.applied)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)
        assertEquals("alice@example.com", composer.snapshot.value.recipient)
        assertTrue(composer.snapshot.value.recipientValid)

        val subjectResult = composer.processUtterance("quarterly update")
        assertTrue(subjectResult.applied)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
        assertEquals("Quarterly update", composer.snapshot.value.subject)

        val bodyResult = composer.processUtterance("hello team comma thanks for the update period")
        assertTrue(bodyResult.applied)
        assertEquals("Hello team, thanks for the update.", composer.snapshot.value.body)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)

        assertTrue(composer.processUtterance("done").applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.snapshot.value.canRequestSend)
        assertFalse(composer.snapshot.value.canConfirmSend)

        val armResult = composer.processUtterance("send it")
        assertTrue(armResult.applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertTrue(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.snapshot.value.isSendArmed)
        assertTrue(composer.snapshot.value.canConfirmSend)
        assertTrue(composer.sentEmails.value.isEmpty())

        val confirmResult = composer.processUtterance("confirm send")
        assertTrue(confirmResult.applied)
        assertEquals(EmailComposerStage.SENT, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertEquals(42_000L, composer.snapshot.value.sentAtEpochMillis)

        val sent = composer.sentEmails.value.single()
        assertEquals("alice@example.com", sent.recipient)
        assertEquals("Quarterly update", sent.subject)
        assertEquals("Hello team, thanks for the update.", sent.body)
        assertEquals(EmailTonePreset.PROFESSIONAL, sent.tone)
        assertEquals(42_000L, sent.sentAtEpochMillis)
        assertEquals(sent, composer.lastSentEmail)
    }

    @Test
    fun confirmSendWithoutRequestNeverSends() {
        val composer = composer()
        composer.beginToReview()

        val direct = composer.confirmSend()
        assertFalse(direct.applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.sentEmails.value.isEmpty())
        assertNotNull(direct.message)

        val spoken = composer.processUtterance("confirm send")
        assertFalse(spoken.applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertTrue(composer.sentEmails.value.isEmpty())
    }

    @Test
    fun requestSendOnlyArmsAndNeverSendsByItself() {
        val composer = composer()
        composer.beginToReview()

        val request = composer.requestSend()
        assertTrue(request.applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertTrue(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.sentEmails.value.isEmpty())
        assertNull(composer.snapshot.value.sentAtEpochMillis)
        assertTrue(request.message!!.contains("confirm send"))
    }

    @Test
    fun confirmingTwiceOrSpeakingConfirmAgainDoesNotDuplicateSend() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)
        assertEquals(1, composer.sentEmails.value.size)

        assertFalse(composer.confirmSend().applied)
        assertFalse(composer.processUtterance("confirm send").applied)
        assertFalse(composer.processUtterance("send it").applied)
        assertFalse(composer.requestSend().applied)
        assertEquals(1, composer.sentEmails.value.size)
        assertEquals(EmailComposerStage.SENT, composer.currentStage)
    }

    @Test
    fun repeatingRequestSendWhileArmedKeepsGateArmedWithoutSending() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val second = composer.requestSend()
        assertFalse(second.applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertTrue(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.sentEmails.value.isEmpty())

        assertTrue(composer.confirmSend().applied)
        assertEquals(1, composer.sentEmails.value.size)
    }

    @Test
    fun sendPhrasesOutsideReviewAreRejectedAndNeverDictatedOrSent() {
        val idle = composer()
        assertFalse(idle.processUtterance("send it").applied)
        assertFalse(idle.processUtterance("confirm send").applied)
        assertEquals(EmailComposerStage.IDLE, idle.currentStage)
        assertTrue(idle.sentEmails.value.isEmpty())

        val recipientStage = composer()
        recipientStage.start()
        assertFalse(recipientStage.processUtterance("send email").applied)
        assertEquals(EmailComposerStage.RECIPIENT, recipientStage.currentStage)
        assertTrue(recipientStage.sentEmails.value.isEmpty())

        val subjectStage = composer()
        subjectStage.start()
        subjectStage.submitRecipient("alice@example.com")
        assertFalse(subjectStage.processUtterance("confirm send").applied)
        assertFalse(subjectStage.processUtterance("send draft").applied)
        assertEquals(EmailComposerStage.SUBJECT, subjectStage.currentStage)
        assertTrue(subjectStage.sentEmails.value.isEmpty())

        val bodyStage = composer()
        bodyStage.beginToBody()
        assertTrue(bodyStage.processUtterance("hello period").applied)
        assertFalse(bodyStage.processUtterance("send it").applied)
        assertEquals("Hello.", bodyStage.snapshot.value.body)
        assertEquals(EmailComposerStage.BODY, bodyStage.currentStage)
        assertFalse(bodyStage.processUtterance("confirm send").applied)
        assertEquals("Hello.", bodyStage.snapshot.value.body)
        assertEquals(EmailComposerStage.BODY, bodyStage.currentStage)
        assertTrue(bodyStage.sentEmails.value.isEmpty())
    }

    @Test
    fun sendRequestsBeforeReviewFailWithoutArming() {
        val composer = composer()
        composer.beginToBody()
        composer.processUtterance("hello period")

        val request = composer.requestSend()
        assertFalse(request.applied)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
        assertTrue(composer.sentEmails.value.isEmpty())
    }

    // ── Disarming on every mutation ──────────────────────────────────────────

    @Test
    fun editingBodyAfterArmingDisarmsSendGate() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.snapshot.value.pendingSendRequested)

        val edit = composer.processUtterance("edit body")
        assertTrue(edit.applied)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)

        assertTrue(composer.processUtterance("more details period").applied)
        assertTrue(composer.submitBody().applied)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertFalse(composer.confirmSend().applied)
        assertTrue(composer.sentEmails.value.isEmpty())

        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)
        assertEquals(1, composer.sentEmails.value.size)
    }

    @Test
    fun undoingSentenceInReviewDisarmsSendGate() {
        val composer = composer()
        composer.beginToReview(bodyUtterance = "one period two period")
        assertEquals("One. Two.", composer.snapshot.value.body)
        assertTrue(composer.requestSend().applied)

        val undo = composer.processUtterance("scratch that")
        assertTrue(undo.applied)
        assertEquals("One.", composer.snapshot.value.body)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)

        assertFalse(composer.confirmSend().applied)
        assertTrue(composer.sentEmails.value.isEmpty())
    }

    @Test
    fun clearingBodyInReviewDisarmsGateAndBlocksEmptySend() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val clear = composer.processUtterance("clear body")
        assertTrue(clear.applied)
        assertEquals("", composer.snapshot.value.body)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)

        assertFalse(composer.confirmSend().applied)
        assertFalse(composer.requestSend().applied)
        assertFalse(composer.snapshot.value.canRequestSend)
        assertTrue(composer.sentEmails.value.isEmpty())
    }

    @Test
    fun toneChangeAfterArmingDisarmsSendGate() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val toneResult = composer.processUtterance("make it concise")
        assertTrue(toneResult.applied)
        assertEquals(EmailTonePreset.CONCISE, composer.snapshot.value.tone)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)

        assertFalse(composer.confirmSend().applied)
        assertTrue(composer.sentEmails.value.isEmpty())
    }

    @Test
    fun selectingSameToneWhileArmedKeepsGateArmed() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val sameTone = composer.setTone(EmailTonePreset.PROFESSIONAL)
        assertFalse(sameTone.applied)
        assertTrue(composer.snapshot.value.pendingSendRequested)

        assertTrue(composer.confirmSend().applied)
        assertEquals(1, composer.sentEmails.value.size)
    }

    @Test
    fun rewindingToSubjectOrRecipientDisarmsSendGate() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        assertTrue(composer.processUtterance("edit subject").applied)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.submitSubject("new subject").applied)
        assertTrue(composer.submitBody().applied)
        assertFalse(composer.confirmSend().applied)

        assertTrue(composer.requestSend().applied)
        assertTrue(composer.processUtterance("edit recipient").applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.submitRecipient("bob@example.org").applied)
        assertTrue(composer.processUtterance("skip subject").applied)
        assertTrue(composer.submitBody().applied)
        assertFalse(composer.confirmSend().applied)
        assertTrue(composer.sentEmails.value.isEmpty())
    }

    @Test
    fun cancelSendDisarmsAndAllowsReArming() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val cancel = composer.processUtterance("cancel send")
        assertTrue(cancel.applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertFalse(composer.confirmSend().applied)
        assertTrue(composer.sentEmails.value.isEmpty())

        assertFalse(composer.processUtterance("don't send").applied)
        assertFalse(composer.cancelSendRequest().applied)

        assertTrue(composer.requestSend().applied)
        assertTrue(composer.cancelSendRequest().applied)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertFalse(composer.confirmSend().applied)

        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)
        assertEquals(1, composer.sentEmails.value.size)
    }

    @Test
    fun curlyApostropheCancelSendCommandIsRecognized() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val result = composer.processUtterance("don’t send")
        assertTrue(result.applied)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
    }

    @Test
    fun cancellingDraftDisarmsAndDiscards() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val cancel = composer.processUtterance("cancel")
        assertTrue(cancel.applied)
        assertEquals(EmailComposerStage.IDLE, composer.currentStage)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertEquals("", composer.snapshot.value.recipient)
        assertEquals("", composer.snapshot.value.subject)
        assertEquals("", composer.snapshot.value.body)
        assertFalse(composer.confirmSend().applied)
        assertTrue(composer.sentEmails.value.isEmpty())
    }

    // ── Recipient validation ─────────────────────────────────────────────────

    @Test
    fun recipientValidationAcceptsStandardAndSpokenAddresses() {
        val validCases = listOf(
            "alice@example.com" to "alice@example.com",
            "Alice.Smith+tag@Example.COM" to "alice.smith+tag@example.com",
            "jane dot doe at example dot com" to "jane.doe@example.com",
            "john underscore doe at example dash mail dot co dot uk" to
                "john_doe@example-mail.co.uk",
            "user plus tag at example dot org" to "user+tag@example.org",
            "  bob@sub.example.org.  " to "bob@sub.example.org",
            "a@b.co" to "a@b.co",
            "a_b-c%d@example.com" to "a_b-c%d@example.com",
            "alice at example dot com period" to "alice@example.com",
            "<carol@example.net>" to "carol@example.net",
        )
        validCases.forEach { (raw, expected) ->
            val validation = EmailAddressValidator.validate(raw)
            assertTrue("Expected valid: $raw -> ${validation.error}", validation.isValid)
            assertEquals("Normalized mismatch for $raw", expected, validation.normalized)
            assertNull(validation.error)
            assertTrue(EmailAddressValidator.isValid(raw))
        }
    }

    @Test
    fun recipientValidationRejectsMalformedAddresses() {
        val longLocal = "a".repeat(65) + "@example.com"
        val longLabel = "a".repeat(64) + ".com"
        val invalidCases = listOf(
            "",
            "   ",
            "not-an-email",
            "alice@",
            "@example.com",
            "alice@@example.com",
            "alice@example",
            "alice@example.c",
            "alice@example.123",
            "alice..bob@example.com",
            ".alice@example.com",
            "alice.@example.com",
            "alice@example..com",
            "alice@.example.com",
            "alice@-example.com",
            "alice@example-.com",
            "alice@exam_ple.com",
            "alice doe@example.com",
            "alice@example.com extra",
            "alice@example.com, extra",
            longLocal,
            "alice@$longLabel",
        )
        invalidCases.forEach { raw ->
            val validation = EmailAddressValidator.validate(raw)
            assertFalse("Expected invalid: $raw", validation.isValid)
            assertNotNull("Expected an error for: $raw", validation.error)
            assertFalse(validation.error.isNullOrBlank())
            assertFalse(EmailAddressValidator.isValid(raw))
        }
    }

    @Test
    fun invalidRecipientStaysInRecipientStageAndRetryAdvances() {
        val composer = composer()
        assertTrue(composer.start().applied)

        val bad = composer.submitRecipient("alice@")
        assertFalse(bad.applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertEquals("alice@", composer.snapshot.value.recipient)
        assertFalse(composer.snapshot.value.recipientValid)
        assertNotNull(composer.snapshot.value.recipientError)
        assertTrue(bad.message!!.contains("Invalid email address"))

        val retry = composer.processUtterance("alice at example dot com")
        assertTrue(retry.applied)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)
        assertEquals("alice@example.com", composer.snapshot.value.recipient)
        assertTrue(composer.snapshot.value.recipientValid)
        assertNull(composer.snapshot.value.recipientError)
    }

    @Test
    fun emptyRecipientIsRejectedAndClearRecipientResetsField() {
        val composer = composer()
        composer.start()

        val empty = composer.submitRecipient("   ")
        assertFalse(empty.applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertFalse(composer.snapshot.value.recipientValid)
        assertTrue(composer.snapshot.value.recipientError!!.contains("empty"))

        assertTrue(composer.submitRecipient("alice@example.com").applied)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)

        // Recipient submission is stage gated.
        assertFalse(composer.submitRecipient("bob@example.com").applied)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)
        assertEquals("alice@example.com", composer.snapshot.value.recipient)

        val second = composer()
        second.start()
        assertTrue(second.processUtterance("clear recipient").applied)
        assertEquals(EmailComposerStage.RECIPIENT, second.currentStage)
        assertEquals("", second.snapshot.value.recipient)
        assertFalse(second.snapshot.value.recipientValid)
    }

    @Test
    fun recipientSubmissionBeforeStartIsRejected() {
        val composer = composer()
        val result = composer.submitRecipient("alice@example.com")
        assertFalse(result.applied)
        assertEquals(EmailComposerStage.IDLE, composer.currentStage)
        assertEquals("", composer.snapshot.value.recipient)
    }

    // ── Subject handling ─────────────────────────────────────────────────────

    @Test
    fun subjectDictationFormatsPunctuationAndAdvancesToBody() {
        val composer = composer()
        composer.start()
        composer.submitRecipient("alice@example.com")

        val result = composer.processUtterance("re: quarterly update")
        assertTrue(result.applied)
        assertEquals("Re: quarterly update", composer.snapshot.value.subject)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
    }

    @Test
    fun subjectWithSpokenCommaFormatsCleanly() {
        val composer = composer()
        composer.start()
        composer.submitRecipient("alice@example.com")
        assertTrue(composer.submitSubject("hello comma world").applied)
        assertEquals("Hello, world", composer.snapshot.value.subject)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
    }

    @Test
    fun skipSubjectAdvancesWithEmptySubject() {
        val composer = composer()
        composer.start()
        composer.submitRecipient("alice@example.com")

        val skip = composer.processUtterance("skip subject")
        assertTrue(skip.applied)
        assertEquals("", composer.snapshot.value.subject)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
    }

    @Test
    fun nextCommandInSubjectStageAdvancesKeepingExistingSubject() {
        val composer = composer()
        composer.beginToReview(subject = "Original subject")
        assertTrue(composer.processUtterance("edit subject").applied)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)

        val next = composer.processUtterance("next")
        assertTrue(next.applied)
        assertEquals("Original subject", composer.snapshot.value.subject)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
    }

    @Test
    fun clearSubjectVoiceCommandEmptiesSubjectWithoutAdvancing() {
        val composer = composer()
        composer.start()
        composer.submitRecipient("alice@example.com")

        val clear = composer.processUtterance("clear subject")
        assertTrue(clear.applied)
        assertEquals("", composer.snapshot.value.subject)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)
    }

    @Test
    fun submitSubjectOutsideSubjectStageIsRejected() {
        val composer = composer()
        composer.start()
        val result = composer.submitSubject("Hello")
        assertFalse(result.applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertEquals("", composer.snapshot.value.subject)
    }

    // ── Spoken punctuation in body ───────────────────────────────────────────

    @Test
    fun spokenPeriodAndQuestionMarkAutoCapitalizeSentences() {
        assertEquals(
            "Hello world. How are you?",
            bodyAfter("hello world period how are you question mark"),
        )
        assertEquals(
            "Stop! Go. Next",
            bodyAfter("stop exclamation mark go full stop next"),
        )
        assertEquals(
            "Wait... What",
            bodyAfter("wait ellipsis what"),
        )
    }

    @Test
    fun spokenCommaColonAndSemicolonSpacingIsClean() {
        assertEquals("Hello, world.", bodyAfter("hello comma world period"))
        assertEquals(
            "Note: remember, okay; done",
            bodyAfter("note colon remember comma okay semicolon done"),
        )
        assertEquals("A; b", bodyAfter("a semi colon b"))
    }

    @Test
    fun spokenNewLineAndNewParagraphInsertBreaks() {
        assertEquals("Hello\nWorld", bodyAfter("hello new line world"))
        assertEquals("Hello\n\nWorld", bodyAfter("hello new paragraph world"))
        assertEquals("Hello\nWorld", bodyAfter("hello newline world"))
    }

    @Test
    fun standaloneNewParagraphPersistsBreakForNextUtterance() {
        val composer = composer()
        composer.beginToBody()
        assertTrue(composer.processUtterance("hello world period").applied)
        assertTrue(composer.processUtterance("new paragraph").applied)
        assertEquals("Hello world.\n\n", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("second paragraph period").applied)
        assertEquals("Hello world.\n\nSecond paragraph.", composer.snapshot.value.body)
    }

    @Test
    fun spokenQuotesAndDashAndApostropheAndHyphenFormatting() {
        assertEquals(
            "He said \"hi there\".",
            bodyAfter("he said open quote hi there close quote period"),
        )
        assertEquals(
            "He said \"hi there.\"",
            bodyAfter("he said open quote hi there period close quote"),
        )
        assertEquals(
            "Say \"hello\" now",
            bodyAfter("say open quote hello close quote now"),
        )
        assertEquals("Hello — world", bodyAfter("hello dash world"))
        assertEquals("It's fine", bodyAfter("it apostrophe s fine"))
        assertEquals("Well-known", bodyAfter("well hyphen known"))
    }

    @Test
    fun multipleDictationUtterancesAppendWithSentenceAwareCapitalization() {
        val composer = composer()
        composer.beginToBody()

        assertTrue(composer.processUtterance("first sentence").applied)
        assertEquals("First sentence", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("second sentence period").applied)
        assertEquals("First sentence second sentence.", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("third sentence.").applied)
        assertEquals(
            "First sentence second sentence. Third sentence.",
            composer.snapshot.value.body,
        )
    }

    // ── Editing commands ─────────────────────────────────────────────────────

    @Test
    fun scratchThatRemovesOnlyTheLastSentenceRepeatedly() {
        val composer = composer()
        composer.beginToBody()
        assertTrue(composer.processUtterance("first sentence period second sentence period").applied)
        assertEquals("First sentence. Second sentence.", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("scratch that").applied)
        assertEquals("First sentence.", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("scratch that.").applied)
        assertEquals("", composer.snapshot.value.body)

        val extra = composer.processUtterance("scratch that")
        assertFalse(extra.applied)
        assertNotNull(extra.message)
        assertEquals("", composer.snapshot.value.body)
    }

    @Test
    fun undoLastSentenceHandlesUnpunctuatedAndParagraphBoundaries() {
        assertEquals("", bodyAfterText("hello world", "undo last sentence"))
        assertEquals(
            "One.",
            bodyAfterText("one period two period", "undo last sentence"),
        )
        assertEquals(
            "Intro",
            bodyAfterText("intro new paragraph second line", "scratch that"),
        )
        assertEquals(
            "Line one",
            bodyAfterText("line one new line line two", "remove last sentence"),
        )
    }

    private fun bodyAfterText(initialUtterance: String, editCommand: String): String {
        val composer = composer()
        composer.beginToBody()
        assertTrue(composer.processUtterance(initialUtterance).applied)
        assertTrue(composer.processUtterance(editCommand).applied)
        return composer.snapshot.value.body
    }

    @Test
    fun undoLastSentenceAliasesWork() {
        val composer = composer()
        composer.beginToBody()
        composer.processUtterance("one period two period three period")

        assertTrue(composer.processUtterance("delete last sentence").applied)
        assertEquals("One. Two.", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("strike that").applied)
        assertEquals("One.", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("undo that").applied)
        assertEquals("", composer.snapshot.value.body)
    }

    @Test
    fun clearBodyClearsAllTextAndRejectsWhenAlreadyEmpty() {
        val composer = composer()
        composer.beginToBody()
        composer.processUtterance("hello period world period")
        assertEquals("Hello. World.", composer.snapshot.value.body)

        val cleared = composer.processUtterance("clear body")
        assertTrue(cleared.applied)
        assertEquals("", composer.snapshot.value.body)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)

        val again = composer.processUtterance("clear body")
        assertFalse(again.applied)
        assertEquals("", composer.snapshot.value.body)
    }

    @Test
    fun undoAndClearWhenOutsideBodyAreRejected() {
        val composer = composer()
        assertFalse(composer.undoLastSentence().applied)
        assertFalse(composer.clearBody().applied)

        composer.start()
        assertFalse(composer.processUtterance("scratch that").applied)
        assertFalse(composer.processUtterance("clear body").applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
    }

    // ── Read it back ─────────────────────────────────────────────────────────

    @Test
    fun readItBackReturnsFullDraftWithoutChangingStage() {
        val composer = composer()
        composer.beginToReview(
            recipient = "alice@example.com",
            subject = "Quarterly update",
            bodyUtterance = "hello team period",
        )

        val result = composer.processUtterance("read it back")
        assertTrue(result.applied)
        val expected = "To: alice@example.com. Subject: Quarterly update. Body: Hello team."
        assertEquals(expected, result.readBack)
        assertEquals(expected, composer.snapshot.value.lastReadBack)
        assertEquals("Reading draft back", composer.snapshot.value.lastFeedback)
        assertEquals("read_back", composer.snapshot.value.lastCommand)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
    }

    @Test
    fun readBackAtRecipientStageUsesPlaceholders() {
        val composer = composer()
        composer.start()

        val result = composer.processUtterance("read it back")
        assertTrue(result.applied)
        assertEquals(
            "To: (no recipient). Subject: (no subject). Body: (empty body)",
            result.readBack,
        )
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
    }

    @Test
    fun readItBackInIdleIsRejected() {
        val composer = composer()
        val result = composer.processUtterance("read it back")
        assertFalse(result.applied)
        assertNull(result.readBack)
        assertNull(composer.snapshot.value.lastReadBack)
        assertEquals(EmailComposerStage.IDLE, composer.currentStage)
    }

    @Test
    fun readItBackPreservesArmedSendGate() {
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)

        val read = composer.processUtterance("read it back")
        assertTrue(read.applied)
        assertNotNull(read.readBack)
        assertTrue(composer.snapshot.value.pendingSendRequested)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)

        assertTrue(composer.confirmSend().applied)
        assertEquals(1, composer.sentEmails.value.size)
    }

    // ── Tone presets ─────────────────────────────────────────────────────────

    @Test
    fun tonePresetsCanBeSetDirectlyAndBySpokenCommands() {
        val composer = composer()
        composer.start()

        assertTrue(composer.processUtterance("make it concise").applied)
        assertEquals(EmailTonePreset.CONCISE, composer.currentTone)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)

        assertTrue(composer.processUtterance("professional tone").applied)
        assertEquals(EmailTonePreset.PROFESSIONAL, composer.currentTone)

        assertTrue(composer.processUtterance("be warm").applied)
        assertEquals(EmailTonePreset.WARM, composer.currentTone)

        val same = composer.processUtterance("warm tone")
        assertFalse(same.applied)
        assertEquals(EmailTonePreset.WARM, composer.currentTone)

        assertTrue(composer.setTone(EmailTonePreset.CONCISE).applied)
        assertEquals(EmailTonePreset.CONCISE, composer.currentTone)
    }

    @Test
    fun toneWordInsideSentenceIsDictatedNotTreatedAsCommand() {
        val body = bodyAfter("the warm sun period")
        assertEquals("The warm sun.", body)
        val composer = composer()
        composer.beginToBody()
        composer.processUtterance("the warm sun period")
        assertEquals(EmailTonePreset.PROFESSIONAL, composer.currentTone)

        val standalone = composer();
        standalone.beginToBody()
        assertTrue(standalone.processUtterance("warm").applied)
        assertEquals(EmailTonePreset.WARM, standalone.currentTone)
        assertEquals("", standalone.snapshot.value.body)
    }

    @Test
    fun sentEmailCarriesSelectedTone() {
        val composer = composer(tone = EmailTonePreset.WARM)
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)
        assertEquals(EmailTonePreset.WARM, composer.sentEmails.value.single().tone)
    }

    @Test
    fun toneCannotChangeAfterSent() {
        val composer = composer()
        composer.beginToReview(bodyUtterance = "hello period")
        composer.processUtterance("warm")
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)

        assertFalse(composer.setTone(EmailTonePreset.CONCISE).applied)
        assertFalse(composer.processUtterance("make it concise").applied)
        assertEquals(EmailTonePreset.WARM, composer.currentTone)
        assertEquals(EmailTonePreset.WARM, composer.snapshot.value.tone)
    }

    // ── Review stage behavior ────────────────────────────────────────────────

    @Test
    fun submitBodyRequiresNonEmptyBody() {
        val composer = composer()
        composer.start()
        composer.submitRecipient("alice@example.com")
        composer.processUtterance("skip subject")

        val direct = composer.submitBody()
        assertFalse(direct.applied)
        assertNotNull(direct.message)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)

        val spoken = composer.processUtterance("done")
        assertFalse(spoken.applied)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
    }

    @Test
    fun submitBodyOutsideBodyStageIsRejected() {
        val composer = composer()
        composer.start()
        val result = composer.submitBody()
        assertFalse(result.applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
    }

    @Test
    fun reviewEditingCommandsRewindAndReturnToReview() {
        val composer = composer()
        composer.beginToReview()

        assertTrue(composer.processUtterance("edit body").applied)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
        assertTrue(composer.processUtterance("more detail period").applied)
        assertEquals("Hello team. More detail.", composer.snapshot.value.body)
        assertTrue(composer.processUtterance("review draft").applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)

        assertTrue(composer.processUtterance("edit subject").applied)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)
        assertTrue(composer.processUtterance("next").applied)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
        assertTrue(composer.processUtterance("finish").applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)

        assertTrue(composer.processUtterance("edit recipient").applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertTrue(composer.processUtterance("bob at example dot org").applied)
        assertEquals("bob@example.org", composer.snapshot.value.recipient)
        assertEquals(EmailComposerStage.SUBJECT, composer.currentStage)
        assertTrue(composer.processUtterance("skip subject").applied)
        assertTrue(composer.processUtterance("done").applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)

        assertTrue(composer.processUtterance("go back").applied)
        assertEquals(EmailComposerStage.BODY, composer.currentStage)
        assertTrue(composer.processUtterance("done").applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
    }

    @Test
    fun unrecognizedReviewUtteranceDoesNotMutateOrSend() {
        val composer = composer()
        composer.beginToReview()
        val before = composer.snapshot.value

        val result = composer.processUtterance("maybe later actually")
        assertFalse(result.applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertEquals(before.recipient, composer.snapshot.value.recipient)
        assertEquals(before.subject, composer.snapshot.value.subject)
        assertEquals(before.body, composer.snapshot.value.body)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.sentEmails.value.isEmpty())
        assertNotNull(result.message)
    }

    // ── Lifecycle: start, reset, sent state, history ─────────────────────────

    @Test
    fun startIsOnlyAllowedFromIdle() {
        val composer = composer()
        assertTrue(composer.start().applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)

        val second = composer.start()
        assertFalse(second.applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertNotNull(second.message)
    }

    @Test
    fun spokenStartCommandsOnlyWorkFromIdleOrSent() {
        val composer = composer()
        assertTrue(composer.processUtterance("Compose email.").applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)

        val duringDraft = composer.processUtterance("new email")
        assertFalse(duringDraft.applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertEquals("", composer.snapshot.value.recipient)
    }

    @Test
    fun resetClearsDraftAndKeepsToneByDefault() {
        val composer = composer(tone = EmailTonePreset.WARM)
        composer.beginToReview()
        composer.requestSend()

        val result = composer.reset()
        assertTrue(result.applied)
        assertEquals(EmailComposerStage.IDLE, composer.currentStage)
        assertEquals("", composer.snapshot.value.recipient)
        assertEquals("", composer.snapshot.value.subject)
        assertEquals("", composer.snapshot.value.body)
        assertFalse(composer.snapshot.value.recipientValid)
        assertNull(composer.snapshot.value.recipientError)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertNull(composer.snapshot.value.lastReadBack)
        assertNull(composer.snapshot.value.sentAtEpochMillis)
        assertEquals(EmailTonePreset.WARM, composer.currentTone)
        assertEquals("reset", composer.snapshot.value.lastCommand)

        assertTrue(composer.start().applied)
        composer.submitRecipient("alice@example.com")
        val clearedTone = composer.reset(keepTone = false)
        assertTrue(clearedTone.applied)
        assertEquals(EmailTonePreset.PROFESSIONAL, composer.currentTone)
    }

    @Test
    fun cancelAndDiscardVoiceCommandsReturnToIdle() {
        val idle = composer()
        assertFalse(idle.processUtterance("cancel").applied)
        assertEquals(EmailComposerStage.IDLE, idle.currentStage)

        val midBody = composer()
        midBody.beginToBody()
        midBody.processUtterance("hello period")
        assertTrue(midBody.processUtterance("start over").applied)
        assertEquals(EmailComposerStage.IDLE, midBody.currentStage)
        assertEquals("", midBody.snapshot.value.body)

        val inReview = composer()
        inReview.beginToReview()
        assertTrue(inReview.processUtterance("discard draft").applied)
        assertEquals(EmailComposerStage.IDLE, inReview.currentStage)
        assertEquals("", inReview.snapshot.value.recipient)
    }

    @Test
    fun composeAfterSentStartsFreshDraftWhilePreservingSentHistory() {
        val composer = composer()
        composer.beginToReview()
        composer.processUtterance("warm")
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)
        assertEquals(EmailComposerStage.SENT, composer.currentStage)

        val sentResult = composer.processUtterance("hello there")
        assertFalse(sentResult.applied)
        assertEquals(EmailComposerStage.SENT, composer.currentStage)

        val newDraft = composer.processUtterance("compose email")
        assertTrue(newDraft.applied)
        assertEquals(EmailComposerStage.RECIPIENT, composer.currentStage)
        assertEquals("", composer.snapshot.value.recipient)
        assertEquals("", composer.snapshot.value.subject)
        assertEquals("", composer.snapshot.value.body)
        assertNull(composer.snapshot.value.sentAtEpochMillis)
        assertFalse(composer.snapshot.value.pendingSendRequested)
        assertEquals(EmailTonePreset.WARM, composer.currentTone)
        assertEquals(1, composer.sentEmails.value.size)
        assertEquals("alice@example.com", composer.lastSentEmail!!.recipient)
    }

    @Test
    fun sentStageReadsBackSentDraftAndRejectsFieldEdits() {
        val composer = composer()
        composer.beginToReview(bodyUtterance = "hello period")
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)

        val read = composer.processUtterance("read it back")
        assertTrue(read.applied)
        assertEquals(
            "To: alice@example.com. Subject: Quarterly update. Body: Hello.",
            read.readBack,
        )
        assertEquals(EmailComposerStage.SENT, composer.currentStage)

        assertFalse(composer.submitRecipient("bob@example.com").applied)
        assertFalse(composer.submitSubject("Nope").applied)
        assertFalse(composer.submitBody().applied)
        assertFalse(composer.undoLastSentence().applied)
        assertFalse(composer.clearBody().applied)
        assertEquals(EmailComposerStage.SENT, composer.currentStage)
        assertEquals("alice@example.com", composer.snapshot.value.recipient)
    }

    @Test
    fun injectedClockDrivesSuccessiveSendTimestamps() {
        var now = 1_000L
        val composer = composer(clock = { now })

        composer.beginToReview(recipient = "first@example.com", bodyUtterance = "one period")
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)
        assertEquals(1_000L, composer.sentEmails.value.single().sentAtEpochMillis)

        now = 2_000L
        assertTrue(composer.processUtterance("new email").applied)
        assertTrue(composer.submitRecipient("second@example.com").applied)
        assertTrue(composer.submitSubject("Second").applied)
        assertTrue(composer.processUtterance("two period").applied)
        assertTrue(composer.submitBody().applied)
        assertTrue(composer.processUtterance("warm").applied)
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)

        assertEquals(2, composer.sentEmails.value.size)
        val first = composer.sentEmails.value[0]
        val second = composer.sentEmails.value[1]
        assertEquals("first@example.com", first.recipient)
        assertEquals(1_000L, first.sentAtEpochMillis)
        assertEquals("second@example.com", second.recipient)
        assertEquals(2_000L, second.sentAtEpochMillis)
        assertEquals(EmailTonePreset.WARM, second.tone)
        assertEquals(second, composer.lastSentEmail)
        assertEquals(2_000L, composer.snapshot.value.sentAtEpochMillis)
    }

    // ── General robustness ───────────────────────────────────────────────────

    @Test
    fun emptyUtteranceIsRejectedWithoutChangingStage() {
        val composer = composer()
        val result = composer.processUtterance("   ")
        assertFalse(result.applied)
        assertEquals("Empty utterance", result.message)
        assertEquals("empty", composer.snapshot.value.lastCommand)
        assertEquals(EmailComposerStage.IDLE, composer.currentStage)
        assertTrue(result.snapshot.revision > 0)
    }

    @Test
    fun revisionIncrementsAndSnapshotFlowMatchesResults() {
        val composer = composer()
        val initialRevision = composer.snapshot.value.revision

        val start = composer.start()
        assertTrue(start.applied)
        assertEquals(initialRevision + 1, start.snapshot.revision)
        assertEquals(start.snapshot, composer.snapshot.value)

        val recipient = composer.submitRecipient("alice@example.com")
        assertEquals(start.snapshot.revision + 1, recipient.snapshot.revision)
        assertEquals(recipient.snapshot, composer.snapshot.value)
        assertEquals("recipient", recipient.snapshot.lastCommand)
        assertEquals(recipient.message, recipient.snapshot.lastFeedback)
    }

    @Test
    fun commandNormalizationHandlesCaseWhitespaceAndTrailingPunctuation() {
        val composer = composer()
        assertTrue(composer.processUtterance("  Compose   Email! ").applied)
        assertTrue(composer.processUtterance("  Alice AT Example DOT com. ").applied)
        assertTrue(composer.processUtterance("  Quarterly Update? ").applied)
        assertEquals("Quarterly Update?", composer.snapshot.value.subject)
        assertTrue(composer.processUtterance("  hello   there  ").applied)
        assertEquals("Hello there", composer.snapshot.value.body)

        assertTrue(composer.processUtterance("  scratch   that. ").applied)
        assertEquals("", composer.snapshot.value.body)
        assertTrue(composer.processUtterance("one period two period").applied)
        assertTrue(composer.processUtterance("  REVIEW   DRAFT! ").applied)
        assertEquals(EmailComposerStage.REVIEW_CONFIRM, composer.currentStage)
        assertTrue(composer.processUtterance("  Request   Send. ").applied)
        assertTrue(composer.snapshot.value.pendingSendRequested)
        assertTrue(composer.processUtterance("  Confirm   Send! ").applied)
        assertEquals(EmailComposerStage.SENT, composer.currentStage)
    }

    @Test
    fun snapshotsAreImmutableCopiesAcrossUpdates() {
        val composer = composer()
        val initial = composer.snapshot.value
        composer.start()
        composer.submitRecipient("alice@example.com")

        assertEquals(EmailComposerStage.IDLE, initial.stage)
        assertEquals("", initial.recipient)
        assertEquals(EmailComposerStage.SUBJECT, composer.snapshot.value.stage)
        assertFalse(initial == composer.snapshot.value)
    }

    // ── Serialization ────────────────────────────────────────────────────────

    @Test
    fun emailDraftSnapshotSerializationRoundTrips() {
        val json = Json { encodeDefaults = true }
        val composer = composer(clock = { 9_999L })
        composer.beginToReview(
            recipient = "alice@example.com",
            subject = "Quarterly update",
            bodyUtterance = "hello team period",
        )
        composer.processUtterance("warm")
        composer.processUtterance("read it back")
        assertTrue(composer.requestSend().applied)
        assertTrue(composer.confirmSend().applied)
        val snapshot = composer.snapshot.value
        assertEquals(EmailComposerStage.SENT, snapshot.stage)

        val encoded = json.encodeToString(EmailDraftSnapshot.serializer(), snapshot)
        assertTrue(encoded.contains("\"stage\":\"SENT\""))
        assertTrue(encoded.contains("\"tone\":\"WARM\""))

        val decoded = json.decodeFromString(EmailDraftSnapshot.serializer(), encoded)
        assertEquals(snapshot, decoded)
        assertTrue(decoded.recipientValid)
        assertFalse(decoded.pendingSendRequested)
        assertEquals(9_999L, decoded.sentAtEpochMillis)
    }

    @Test
    fun emailDraftSnapshotDecodesFromMinimalJsonUsingDefaults() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(
            EmailDraftSnapshot.serializer(),
            """{"stage":"BODY","recipient":"alice@example.com","recipientValid":true,"body":"Hi"}""",
        )
        assertEquals(EmailComposerStage.BODY, decoded.stage)
        assertEquals("alice@example.com", decoded.recipient)
        assertTrue(decoded.recipientValid)
        assertEquals("Hi", decoded.body)
        assertEquals("", decoded.subject)
        assertNull(decoded.recipientError)
        assertEquals(EmailTonePreset.PROFESSIONAL, decoded.tone)
        assertFalse(decoded.pendingSendRequested)
        assertNull(decoded.lastReadBack)
        assertNull(decoded.lastFeedback)
        assertNull(decoded.lastCommand)
        assertNull(decoded.sentAtEpochMillis)
        assertEquals(0L, decoded.revision)
    }

    @Test
    fun armedReviewSnapshotSerializesPendingGateState() {
        val json = Json { encodeDefaults = true }
        val composer = composer()
        composer.beginToReview()
        assertTrue(composer.requestSend().applied)
        val armed = composer.snapshot.value
        assertTrue(armed.isSendArmed)

        val encoded = json.encodeToString(EmailDraftSnapshot.serializer(), armed)
        val decoded = json.decodeFromString(EmailDraftSnapshot.serializer(), encoded)
        assertTrue(decoded.pendingSendRequested)
        assertTrue(decoded.isSendArmed)
        assertTrue(decoded.canRequestSend)
        assertTrue(decoded.canConfirmSend)
        assertEquals(armed, decoded)
    }

    @Test
    fun sentEmailAndValidationResultsRoundTrip() {
        val json = Json { encodeDefaults = true }
        val sent = SentEmail(
            recipient = "alice@example.com",
            subject = "Hi",
            body = "Hello",
            tone = EmailTonePreset.CONCISE,
            sentAtEpochMillis = 123L,
        )
        val encodedSent = json.encodeToString(SentEmail.serializer(), sent)
        assertEquals(sent, json.decodeFromString(SentEmail.serializer(), encodedSent))

        val validation = EmailAddressValidator.validate("jane dot doe at example dot com")
        val encodedValidation = json.encodeToString(EmailAddressValidation.serializer(), validation)
        val decodedValidation =
            json.decodeFromString(EmailAddressValidation.serializer(), encodedValidation)
        assertEquals(validation, decodedValidation)
        assertTrue(decodedValidation.isValid)
        assertNull(decodedValidation.error)
    }
}
