package com.bloodaura.voice.journal

import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VoiceTranscriptJournalTest {

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun turn(
        id: String,
        text: String = "hello",
        sessionId: String = "session-1",
        timestampMs: Long = 1_000L,
        speaker: TranscriptSpeaker = TranscriptSpeaker.USER,
        language: String = "en",
        voiceId: String? = null,
        tools: List<String> = emptyList(),
        latencyMs: Long = 0L,
        pinned: Boolean = false,
        redacted: Boolean = false,
    ): TranscriptTurn = TranscriptTurn(
        id = id,
        sessionId = sessionId,
        timestampMs = timestampMs,
        speaker = speaker,
        text = text,
        language = language,
        voiceId = voiceId,
        executedToolNames = tools,
        latencyMs = latencyMs,
        pinned = pinned,
        redacted = redacted,
    )

    /** Builds synthetic token strings at runtime so secret scanners never see literal keys. */
    private fun fakeOpenAiKey(): String = "s" + "k-" + "proj-" + "abcdefgh12345678"
    private fun fakeGithubToken(): String = "g" + "hp_" + "abcdefghijklmnopqrstuvwxyz0123456789"
    private fun fakeAwsKey(): String = "AK" + "IA" + "ABCDEFGHIJKLMNOP"
    private fun fakeSlackToken(): String = "xox" + "b-" + "1234567890-abcdef"
    private fun fakeGoogleKey(): String = "AI" + "za" + "SyA1234567890abcdefghijklmnopqrstuv"
    private fun fakeHfToken(): String = "h" + "f_" + "abcdefghijklmnopqrstuvwxyz"
    private fun fakeJwt(): String =
        "eyJhbGciOiJIUzI1NiJ9." +
            "eyJzdWIiOiIxMjM0NTY3ODkwIn0." +
            "SflKxwRJSMeKKF2QT4fwpMeJf36POk6y"

    private val archiveJson: Json = Json { ignoreUnknownKeys = true }

    private fun parseArchive(json: String): TranscriptArchive =
        archiveJson.decodeFromString(TranscriptArchive.serializer(), json)

    // ── TranscriptTurn model ────────────────────────────────────────────────

    @Test
    fun speakerEnumContainsTheFourRequiredRoles() {
        assertEquals(
            listOf("USER", "ASSISTANT", "TOOL", "SYSTEM"),
            TranscriptSpeaker.values().map { it.name },
        )
    }

    @Test
    fun transcriptTurnDefaultsMatchContract() {
        val turn = TranscriptTurn(
            id = "turn-1",
            sessionId = "session-1",
            timestampMs = 123L,
            speaker = TranscriptSpeaker.USER,
            text = "hello world",
        )
        assertEquals("en", turn.language)
        assertNull(turn.voiceId)
        assertTrue(turn.executedToolNames.isEmpty())
        assertEquals(0L, turn.latencyMs)
        assertFalse(turn.pinned)
        assertFalse(turn.redacted)
        assertFalse(turn.isPinned)
        assertFalse(turn.isRedacted)
        assertFalse(turn.hasExecutedTools)
        assertEquals(2, turn.wordCount)
        assertEquals("hello world", turn.text)
        assertEquals(TranscriptSpeaker.USER, turn.speaker)
    }

    @Test
    fun transcriptTurnSerializationRoundTripsDefaultsAndValues() {
        val json = Json { encodeDefaults = true }
        val turn = TranscriptTurn(
            id = "turn-9",
            sessionId = "sess-3",
            timestampMs = 42L,
            speaker = TranscriptSpeaker.ASSISTANT,
            text = "Opening the window",
            language = "es",
            voiceId = "oscar",
            executedToolNames = listOf("open_app", "focus_window"),
            latencyMs = 321L,
            pinned = true,
            redacted = true,
        )
        val encoded = json.encodeToString(TranscriptTurn.serializer(), turn)
        val decoded = json.decodeFromString(TranscriptTurn.serializer(), encoded)
        assertEquals(turn, decoded)

        val minimal = json.decodeFromString(
            TranscriptTurn.serializer(),
            """{"id":"i","sessionId":"s","timestampMs":1,"speaker":"TOOL","text":"x"}""",
        )
        assertEquals(TranscriptSpeaker.TOOL, minimal.speaker)
        assertEquals("en", minimal.language)
        assertNull(minimal.voiceId)
        assertTrue(minimal.executedToolNames.isEmpty())
        assertFalse(minimal.pinned)
        assertFalse(minimal.redacted)
    }

    @Test
    fun transcriptTurnComputedHelpersReflectContent() {
        val rich = TranscriptTurn(
            id = "r",
            sessionId = "s",
            timestampMs = 10L,
            speaker = TranscriptSpeaker.ASSISTANT,
            text = "one two three",
            voiceId = "oscar",
            executedToolNames = listOf("open_app"),
            pinned = true,
            redacted = true,
        )
        assertEquals(3, rich.wordCount)
        assertTrue(rich.hasExecutedTools)
        assertTrue(rich.isPinned)
        assertTrue(rich.isRedacted)
        assertEquals(0, TranscriptTurn("i", "s", 0L, TranscriptSpeaker.USER, "   ").wordCount)
    }

    // ── TranscriptRedactor ──────────────────────────────────────────────────

    @Test
    fun redactorScrubsEmailAddresses() {
        val result = TranscriptRedactor.redactResult(
            "Write to jane.doe+test@example.com or bob@sub.example.org today.",
        )
        assertTrue(result.redacted)
        assertEquals(2, result.replacements)
        assertFalse(result.text.contains("jane.doe"))
        assertFalse(result.text.contains("example.com"))
        assertFalse(result.text.contains("bob@sub"))
        assertTrue(result.text.contains(TranscriptRedactor.EMAIL_MASK))
        assertEquals(
            "Write to ${TranscriptRedactor.EMAIL_MASK} or ${TranscriptRedactor.EMAIL_MASK} today.",
            result.text,
        )
    }

    @Test
    fun redactorScrubsUsAndInternationalPhoneNumbers() {
        val result = TranscriptRedactor.redactResult(
            "Call (555) 123-4567, +1 415-555-2671, +44 20 7946 0958 or 555-1234.",
        )
        assertTrue(result.redacted)
        assertEquals(4, result.replacements)
        assertFalse(result.text.contains("555"))
        assertFalse(result.text.contains("2671"))
        assertFalse(result.text.contains("7946"))
        assertFalse(result.text.contains("1234"))
        assertEquals(
            "Call ${TranscriptRedactor.PHONE_MASK}, ${TranscriptRedactor.PHONE_MASK}, " +
                "${TranscriptRedactor.PHONE_MASK} or ${TranscriptRedactor.PHONE_MASK}.",
            result.text,
        )
    }

    @Test
    fun redactorScrubsSixteenDigitCreditCardRunsBothShapes() {
        val spaced = "4111 1111 1111 1111"
        val dashed = "4111-1111-1111-1111"
        val contiguous = "4111111111111111"
        val result = TranscriptRedactor.redactResult("Cards: $spaced, $dashed and $contiguous.")
        assertTrue(result.redacted)
        assertEquals(3, result.replacements)
        assertFalse(result.text.contains("4111"))
        assertFalse(result.text.contains("1111"))
        assertEquals(
            "Cards: ${TranscriptRedactor.CARD_MASK}, ${TranscriptRedactor.CARD_MASK} and ${TranscriptRedactor.CARD_MASK}.",
            result.text,
        )
        // Only 16-digit shapes are card numbers; a 15-digit run is left alone.
        val fifteen = "411111111111111"
        assertEquals(fifteen, TranscriptRedactor.redact(fifteen))
    }

    @Test
    fun redactorScrubsSocialSecurityNumbers() {
        val result = TranscriptRedactor.redactResult("SSN 123-45-6789 and 999-99-9999 are private.")
        assertTrue(result.redacted)
        assertEquals(2, result.replacements)
        assertFalse(result.text.contains("123-45"))
        assertFalse(result.text.contains("6789"))
        assertFalse(result.text.contains("999-99"))
        assertEquals(
            "SSN ${TranscriptRedactor.SSN_MASK} and ${TranscriptRedactor.SSN_MASK} are private.",
            result.text,
        )
    }

    @Test
    fun redactorScrubsBearerTokens() {
        val token = "AbCdEf" + "123456" + "GhIjKl"
        val result = TranscriptRedactor.redactResult("Use Bearer $token for requests.")
        assertTrue(result.redacted)
        assertFalse(result.text.contains(token))
        assertEquals("Use Bearer ${TranscriptRedactor.TOKEN_MASK} for requests.", result.text)
    }

    @Test
    fun redactorScrubsProviderAndJwtTokens() {
        val openAi = fakeOpenAiKey()
        val github = fakeGithubToken()
        val aws = fakeAwsKey()
        val slack = fakeSlackToken()
        val google = fakeGoogleKey()
        val hf = fakeHfToken()
        val jwt = fakeJwt()
        val input = "openai=$openAi gh=$github aws=$aws slack=$slack google=$google hf=$hf jwt=$jwt"
        val result = TranscriptRedactor.redactResult(input)
        assertTrue(result.redacted)
        assertEquals(7, result.replacements)
        for (secret in listOf(openAi, github, aws, slack, google, hf, jwt)) {
            assertFalse("Leaked secret in ${result.text}", result.text.contains(secret))
        }
        assertFalse(result.text.contains("proj-"))
        assertFalse(result.text.contains("abcdefghijklmnopqrstuvwxyz"))
        assertTrue(result.text.contains(TranscriptRedactor.TOKEN_MASK))
    }

    @Test
    fun redactorScrubsKeyValueSecretsWithoutBreakingJson() {
        val input =
            "api_key=abc12345 password: hunter2 {\"token\": \"rawSecret99\"} " +
                "and token='quotedSecret77' &access_token=refreshMe88"
        val result = TranscriptRedactor.redactResult(input)
        assertTrue(result.redacted)
        for (secret in listOf("abc12345", "hunter2", "rawSecret99", "quotedSecret77", "refreshMe88")) {
            assertFalse("Leaked $secret in ${result.text}", result.text.contains(secret))
        }
        assertTrue(result.text.contains("api_key=${TranscriptRedactor.TOKEN_MASK}"))
        assertTrue(result.text.contains("password: ${TranscriptRedactor.TOKEN_MASK}"))
        assertTrue(result.text.contains("\"token\": \"${TranscriptRedactor.TOKEN_MASK}\""))
        assertTrue(result.text.contains("token='${TranscriptRedactor.TOKEN_MASK}'"))
        assertTrue(result.text.contains("&access_token=${TranscriptRedactor.TOKEN_MASK}"))
    }

    @Test
    fun redactorScrubsSpokenPasswordsConservatively() {
        val result = TranscriptRedactor.redactResult(
            "my password is hunter2 but The token is ready for the demo",
        )
        assertTrue(result.redacted)
        assertFalse(result.text.contains("hunter2"))
        assertTrue(result.text.contains("my password is ${TranscriptRedactor.TOKEN_MASK}"))
        assertTrue(result.text.contains("The token is ready for the demo"))
    }

    @Test
    fun redactorLeavesHarmlessSpeechDatesVersionsAndIpsUntouched() {
        val harmless =
            "Meeting on 2026-12-26 at 10:30, version 2.4.1, IP 192.168.1.100, " +
                "order 12345, uuid 550e8400-e29b-41d4-a716-446655440000"
        assertEquals(harmless, TranscriptRedactor.redact(harmless))
        assertFalse(TranscriptRedactor.containsSensitive(harmless))
        assertEquals(
            "Open Spotify and play jazz",
            TranscriptRedactor.redact("Open Spotify and play jazz"),
        )
    }

    @Test
    fun redactorIsIdempotentAndReportsReplacementsInResult() {
        val email = "a@b.co"
        val result = TranscriptRedactor.redactResult("Contact $email")
        assertTrue(result.redacted)
        assertTrue(result.changed)
        assertEquals(1, result.replacements)
        assertEquals("Contact ${TranscriptRedactor.EMAIL_MASK}", result.text)

        assertEquals(result.text, TranscriptRedactor.redact(result.text))
        val again = TranscriptRedactor.redactResult(result.text)
        assertFalse(again.redacted)
        assertEquals(0, again.replacements)
        assertEquals(result.text, again.text)
    }

    @Test
    fun redactorHandlesEmptyTextAndExposesSensitiveDetection() {
        val empty = TranscriptRedactor.redactResult("")
        assertEquals("", empty.text)
        assertFalse(empty.redacted)
        assertEquals(0, empty.replacements)
        assertEquals("", TranscriptRedactor.redact(""))
        assertEquals("   ", TranscriptRedactor.redact("   "))
        assertFalse(TranscriptRedactor.containsSensitive(""))
        assertTrue(TranscriptRedactor.containsSensitive("mail me at x@y.io"))
    }

    @Test
    fun redactorTurnScrubsTextSessionVoiceAndTools() {
        val raw = TranscriptTurn(
            id = "turn-1",
            sessionId = "owner@example.com",
            timestampMs = 5L,
            speaker = TranscriptSpeaker.USER,
            text = "Email owner@example.com",
            voiceId = "voice@example.com",
            executedToolNames = listOf("open_app", "notify a@b.co"),
        )
        val safe = TranscriptRedactor.redactTurn(raw)
        assertTrue(safe.redacted)
        assertEquals("turn-1", safe.id)
        assertEquals(TranscriptRedactor.EMAIL_MASK, safe.sessionId)
        assertEquals("Email ${TranscriptRedactor.EMAIL_MASK}", safe.text)
        assertEquals(TranscriptRedactor.EMAIL_MASK, safe.voiceId)
        assertEquals(listOf("open_app", "notify ${TranscriptRedactor.EMAIL_MASK}"), safe.executedToolNames)
        assertEquals(TranscriptSpeaker.USER, safe.speaker)
        assertEquals(5L, safe.timestampMs)
    }

    @Test
    fun redactorTurnLeavesCleanAndAlreadyRedactedTurnsUntouched() {
        val clean = TranscriptTurn("t", "s", 1L, TranscriptSpeaker.USER, "hello")
        val safeClean = TranscriptRedactor.redactTurn(clean)
        assertEquals(clean, safeClean)
        assertFalse(safeClean.redacted)

        val masked = TranscriptTurn(
            id = "t2",
            sessionId = "s",
            timestampMs = 2L,
            speaker = TranscriptSpeaker.USER,
            text = "Call ${TranscriptRedactor.PHONE_MASK}",
            redacted = true,
        )
        val safeMasked = TranscriptRedactor.redactTurn(masked)
        assertEquals(masked, safeMasked)
        assertTrue(safeMasked.redacted)

        val rawEmail = TranscriptTurn("t3", "s", 3L, TranscriptSpeaker.USER, "mail a@b.co")
        assertTrue(TranscriptRedactor.redactTurn(rawEmail).redacted)
    }

    // ── Journal recording ───────────────────────────────────────────────────

    @Test
    fun addTurnStoresTurnAndPublishesStateFlowState() {
        val journal = VoiceTranscriptJournal(clock = { 1_000L })
        val stored = journal.addTurn(turn("t1", text = "hello there", sessionId = "s1", timestampMs = 900L))

        val state = journal.state.value
        assertEquals(1, state.turnCount)
        assertFalse(state.isEmpty)
        assertTrue(state.isNotEmpty)
        assertEquals(stored, state.latestTurn)
        assertEquals(1L, state.totalAppendedCount)
        assertEquals(listOf("s1"), state.sessionIds)
        assertEquals(1, state.sessionCount)
        assertEquals(stored, journal.turnById("t1"))
        assertEquals(listOf(stored), journal.turns)
        assertEquals(1, journal.turnCount)
        assertEquals(TranscriptRetentionPolicy.DEFAULT, journal.policy)
        assertTrue(journal.redactOnStore)
    }

    @Test
    fun recordConvenienceGeneratesIdAndUsesClock() {
        val now = 5_000L
        var ids = 0
        val journal = VoiceTranscriptJournal(clock = { now }, idGenerator = { "gen-${++ids}" })

        val recorded = journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.ASSISTANT,
            text = "Hi there",
            language = "en-US",
            voiceId = "oscar",
            executedToolNames = listOf("open_app"),
            latencyMs = 420L,
            pinned = true,
        )
        assertEquals("gen-1", recorded.id)
        assertEquals(5_000L, recorded.timestampMs)
        assertTrue(recorded.pinned)
        assertEquals("oscar", recorded.voiceId)
        assertEquals(listOf("open_app"), recorded.executedToolNames)
        assertEquals(420L, recorded.latencyMs)
        assertEquals("en-US", recorded.language)

        val custom = journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "next",
            id = "custom-id",
            timestampMs = 4_500L,
        )
        assertEquals("custom-id", custom.id)
        assertEquals(4_500L, custom.timestampMs)
        assertEquals(listOf("custom-id", "gen-1"), journal.state.value.turns.map { it.id })

        val blankId = journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "blank id",
            id = "   ",
            timestampMs = 5_100L,
        )
        assertEquals("gen-2", blankId.id)
    }

    @Test
    fun addTurnKeepsChronologicalOrderIncludingOutOfOrderInsertion() {
        val journal = VoiceTranscriptJournal(clock = { 1_000L })
        journal.addTurn(turn("c", timestampMs = 300L))
        journal.addTurn(turn("a", timestampMs = 100L))
        journal.addTurn(turn("b", timestampMs = 200L))
        journal.addTurn(turn("b2", timestampMs = 200L))
        assertEquals(listOf("a", "b", "b2", "c"), journal.state.value.turns.map { it.id })

        journal.addTurn(turn("newest", timestampMs = 250L))
        assertEquals(listOf("a", "b", "b2", "newest", "c"), journal.state.value.turns.map { it.id })
    }

    @Test
    fun addTurnUpsertsDuplicateIdsWithoutDuplicatingEntries() {
        val journal = VoiceTranscriptJournal(clock = { 1_000L })
        journal.addTurn(turn("same", text = "first", timestampMs = 1_000L))
        journal.addTurn(turn("same", text = "second", timestampMs = 1_500L))
        assertEquals(1, journal.state.value.turnCount)
        assertEquals("second", journal.state.value.turns.single().text)
        assertEquals(1_500L, journal.state.value.turns.single().timestampMs)
        assertEquals(2L, journal.state.value.totalAppendedCount)
    }

    @Test
    fun addTurnNormalizesMetadataAndRejectsBlankIdentifiers() {
        val journal = VoiceTranscriptJournal(clock = { 1_000L })
        val stored = journal.addTurn(
            TranscriptTurn(
                id = "  id-1  ",
                sessionId = "  session-1 ",
                timestampMs = 10L,
                speaker = TranscriptSpeaker.USER,
                text = "hello",
                language = "  ",
                voiceId = "  ",
                executedToolNames = listOf(" open_app ", "", "   "),
                latencyMs = -50L,
            ),
        )
        assertEquals("id-1", stored.id)
        assertEquals("session-1", stored.sessionId)
        assertEquals("en", stored.language)
        assertNull(stored.voiceId)
        assertEquals(listOf("open_app"), stored.executedToolNames)
        assertEquals(0L, stored.latencyMs)

        try {
            journal.addTurn(turn("   ", sessionId = "s"))
            fail("blank id should be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("id"))
        }
        try {
            journal.addTurn(turn("ok-id", sessionId = "   "))
            fail("blank sessionId should be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("sessionId"))
        }
        assertEquals(1, journal.state.value.turnCount)
    }

    // ── Redaction integration ───────────────────────────────────────────────

    @Test
    fun recordRedactsSensitiveTextBeforeStoringByDefault() {
        val journal = VoiceTranscriptJournal(clock = { 10_000L })
        assertTrue(journal.redactOnStore)
        val stored = journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "Email me at jane@example.com",
            timestampMs = 9_000L,
        )
        assertTrue(stored.redacted)
        assertEquals("Email me at ${TranscriptRedactor.EMAIL_MASK}", stored.text)
        assertFalse(journal.state.value.turns.single().text.contains("jane@example.com"))
        assertFalse(stored.text.contains("jane@example.com"))
    }

    @Test
    fun localRedactionDisabledStoresRawTextButAllExportsStillRedact() {
        val rawEmail = "jane@example.com"
        val journal = VoiceTranscriptJournal(
            clock = { 10_000L },
            initialRedactOnStore = false,
        )
        assertFalse(journal.redactOnStore)
        val stored = journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "Reach $rawEmail now",
            timestampMs = 9_000L,
        )
        assertFalse(stored.redacted)
        assertTrue(journal.state.value.turns.single().text.contains(rawEmail))

        val markdown = journal.exportMarkdown()
        val json = journal.exportJson()
        val srt = journal.exportSrt()
        for (exported in listOf(markdown, json, srt)) {
            assertFalse("Secret leaked in export: $exported", exported.contains(rawEmail))
            assertTrue(exported.contains(TranscriptRedactor.EMAIL_MASK))
        }
        // Local storage remains raw until redaction is enabled or data is wiped.
        assertTrue(journal.state.value.turns.single().text.contains(rawEmail))
    }

    @Test
    fun enablingRedactionLaterScrubsExistingStoredTurns() {
        val journal = VoiceTranscriptJournal(
            clock = { 10_000L },
            initialRedactOnStore = false,
        )
        journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "mail me at jane@example.com",
            timestampMs = 9_000L,
        )
        assertFalse(journal.state.value.turns.single().redacted)

        journal.setRedactOnStore(true)
        val scrubbed = journal.state.value.turns.single()
        assertTrue(scrubbed.redacted)
        assertEquals("mail me at ${TranscriptRedactor.EMAIL_MASK}", scrubbed.text)
        assertTrue(journal.redactOnStore)

        journal.setRedactOnStore(false)
        assertFalse(journal.redactOnStore)
        assertTrue(journal.state.value.turns.single().redacted)
        assertEquals("mail me at ${TranscriptRedactor.EMAIL_MASK}", journal.state.value.turns.single().text)

        val next = journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "call 415-555-2671",
            timestampMs = 9_500L,
        )
        assertFalse(next.redacted)
        assertTrue(next.text.contains("415-555-2671"))
    }

    // ── Search & filtering ──────────────────────────────────────────────────

    private fun searchFixture(): VoiceTranscriptJournal {
        val journal = VoiceTranscriptJournal(clock = { 10_000L })
        journal.addTurn(
            turn(
                id = "a",
                text = "Play Jazz Music",
                sessionId = "s1",
                timestampMs = 100L,
                speaker = TranscriptSpeaker.USER,
                language = "en",
                tools = listOf("play_media"),
                pinned = true,
            ),
        )
        journal.addTurn(
            turn(
                id = "b",
                text = "jazz playlist ready",
                sessionId = "s1",
                timestampMs = 200L,
                speaker = TranscriptSpeaker.ASSISTANT,
                language = "EN",
                tools = listOf("play_media"),
            ),
        )
        journal.addTurn(
            turn(
                id = "c",
                text = "Set brightness",
                sessionId = "s2",
                timestampMs = 300L,
                speaker = TranscriptSpeaker.SYSTEM,
                language = "es",
                pinned = true,
            ),
        )
        journal.addTurn(
            turn(
                id = "d",
                text = "Jazz volume up",
                sessionId = "s2",
                timestampMs = 400L,
                speaker = TranscriptSpeaker.TOOL,
                language = "es",
                tools = listOf("set_volume"),
            ),
        )
        return journal
    }

    @Test
    fun searchMatchesCaseInsensitiveQueryAndMultipleTerms() {
        val journal = searchFixture()
        assertEquals(listOf("a", "b", "d"), journal.search("jazz").map { it.id })
        assertEquals(listOf("a"), journal.search("JAZZ music").map { it.id })
        assertEquals(listOf("d"), journal.search("jazz VOLUME").map { it.id })
        assertTrue(journal.search("nonexistent").isEmpty())
        assertTrue(journal.search("jazz", sessionId = "s2").map { it.id } == listOf("d"))
    }

    @Test
    fun searchWithEmptyQueryReturnsAllTurnsChronologically() {
        val journal = searchFixture()
        assertEquals(listOf("a", "b", "c", "d"), journal.search().map { it.id })
        assertEquals(listOf("a", "b", "c", "d"), journal.search(TranscriptSearchFilter()).map { it.id })
        assertEquals(
            journal.search().map { it.id },
            journal.filterTurns(TranscriptSearchFilter()).map { it.id },
        )
    }

    @Test
    fun filterTurnsAliasDelegatesToSearch() {
        val journal = searchFixture()
        val filter = TranscriptSearchFilter(sessionId = "s2", speaker = TranscriptSpeaker.TOOL)
        assertEquals(listOf("d"), journal.filterTurns(filter).map { it.id })
        assertEquals(journal.search(filter), journal.filterTurns(filter))
    }

    @Test
    fun searchFiltersBySessionId() {
        val journal = searchFixture()
        assertEquals(listOf("a", "b"), journal.search(sessionId = "s1").map { it.id })
        assertEquals(listOf("c", "d"), journal.search(sessionId = "s2").map { it.id })
        assertTrue(journal.search(sessionId = "missing").isEmpty())
    }

    @Test
    fun searchFiltersBySpeaker() {
        val journal = searchFixture()
        assertEquals(
            listOf("b"),
            journal.search(speaker = TranscriptSpeaker.ASSISTANT).map { it.id },
        )
        assertEquals(
            listOf("a"),
            journal.search(speaker = TranscriptSpeaker.USER).map { it.id },
        )
        assertEquals(
            listOf("c"),
            journal.search(speaker = TranscriptSpeaker.SYSTEM).map { it.id },
        )
        assertEquals(
            listOf("d"),
            journal.search(speaker = TranscriptSpeaker.TOOL).map { it.id },
        )
    }

    @Test
    fun searchFiltersByLanguageCaseInsensitively() {
        val journal = searchFixture()
        assertEquals(listOf("a", "b"), journal.search(language = "en").map { it.id })
        assertEquals(listOf("a", "b"), journal.search(language = "En").map { it.id })
        assertEquals(listOf("c", "d"), journal.search(language = "es").map { it.id })
        assertTrue(journal.search(language = "fr").isEmpty())
    }

    @Test
    fun searchFiltersPinnedOnlyAndToolExecutedOnly() {
        val journal = searchFixture()
        assertEquals(listOf("a", "c"), journal.search(pinnedOnly = true).map { it.id })
        assertEquals(listOf("a", "b", "d"), journal.search(toolExecutedOnly = true).map { it.id })
        assertEquals(
            listOf("a"),
            journal.search(pinnedOnly = true, toolExecutedOnly = true).map { it.id },
        )
    }

    @Test
    fun searchFiltersInclusiveDateRange() {
        val journal = searchFixture()
        assertEquals(listOf("b", "c"), journal.search(fromMs = 200L, toMs = 300L).map { it.id })
        assertEquals(listOf("c", "d"), journal.search(fromMs = 250L).map { it.id })
        assertEquals(listOf("a"), journal.search(toMs = 150L).map { it.id })
        assertEquals(listOf("a", "b", "c", "d"), journal.search(fromMs = 100L, toMs = 400L).map { it.id })
        assertTrue(journal.search(fromMs = 500L).isEmpty())
        assertTrue(journal.search(toMs = 50L).isEmpty())
        assertTrue(journal.search(fromMs = 300L, toMs = 200L).isEmpty())
        val filter = TranscriptSearchFilter(fromMs = 100L, toMs = 300L)
        assertTrue(filter.hasDateRange)
        assertTrue(TranscriptSearchFilter().hasQuery.not())
    }

    @Test
    fun searchCombinesQueryAndAllFilters() {
        val journal = searchFixture()
        val combined = TranscriptSearchFilter(
            query = "play jazz",
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            language = "en",
            pinnedOnly = true,
            toolExecutedOnly = true,
            fromMs = 50L,
            toMs = 150L,
        )
        assertEquals(listOf("a"), journal.search(combined).map { it.id })
        assertEquals(
            listOf("a"),
            journal.search(
                query = "play jazz",
                sessionId = "s1",
                speaker = TranscriptSpeaker.USER,
                language = "en",
                pinnedOnly = true,
                toolExecutedOnly = true,
                fromMs = 50L,
                toMs = 150L,
            ).map { it.id },
        )
        // Adding a conflicting speaker leaves no matches.
        assertEquals(
            emptyList<String>(),
            journal.search(combined.copy(speaker = TranscriptSpeaker.ASSISTANT)).map { it.id },
        )
        assertTrue(TranscriptSearchFilter(query = " ").hasQuery.not())
    }

    @Test
    fun searchSupportsNewestFirstAndNoMatchReturnsEmpty() {
        val journal = searchFixture()
        assertEquals(listOf("d", "c", "b", "a"), journal.search(newestFirst = true).map { it.id })
        assertEquals(
            listOf("d", "b", "a"),
            journal.search(query = "jazz", newestFirst = true).map { it.id },
        )
        assertTrue(journal.search(query = "zzz").isEmpty())
    }

    // ── Retention & policy ──────────────────────────────────────────────────

    @Test
    fun policyDefaultsAndPresetDurationsAreCorrect() {
        val default = TranscriptRetentionPolicy()
        assertEquals(2_000, default.maxTurns)
        assertEquals(2_000, TranscriptRetentionPolicy.DEFAULT_MAX_TURNS)
        assertEquals(30L * 86_400_000L, default.ttlMs)
        assertEquals(TranscriptRetentionPolicy.DAY_MS, 86_400_000L)
        assertEquals(7L * 86_400_000L, TranscriptRetentionPolicy.SEVEN_DAYS.ttlMs)
        assertEquals(TranscriptRetentionPolicy.TTL_7_DAYS_MS, TranscriptRetentionPolicy.SEVEN_DAYS.ttlMs)
        assertEquals(TranscriptRetentionPolicy.TTL_30_DAYS_MS, TranscriptRetentionPolicy.THIRTY_DAYS.ttlMs)
        assertEquals(TranscriptRetentionPolicy.TTL_90_DAYS_MS, TranscriptRetentionPolicy.NINETY_DAYS.ttlMs)
        assertEquals(TranscriptRetentionPolicy.THIRTY_DAYS, TranscriptRetentionPolicy.DEFAULT)

        val ephemeral = TranscriptRetentionPolicy.EPHEMERAL_NO_SAVE
        assertTrue(ephemeral.ephemeralNoSave)
        assertTrue(ephemeral.isEphemeralNoSave)
        assertNull(ephemeral.ttlMs)
        assertFalse(ephemeral.hasTtl)

        val custom = TranscriptRetentionPolicy.forTtlDays(14, maxTurns = 50)
        assertEquals(14L * TranscriptRetentionPolicy.DAY_MS, custom.ttlMs)
        assertEquals(50, custom.maxTurns)
        assertTrue(TranscriptRetentionPolicy(ttlMs = null).hasTtl.not())
    }

    @Test
    fun policyRejectsInvalidMaxTurnsAndTtl() {
        try {
            TranscriptRetentionPolicy(maxTurns = 0)
            fail("maxTurns = 0 must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maxTurns"))
        }
        try {
            TranscriptRetentionPolicy(maxTurns = -3)
            fail("negative maxTurns must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maxTurns"))
        }
        try {
            TranscriptRetentionPolicy(ttlMs = 0L)
            fail("ttlMs = 0 must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("ttlMs"))
        }
        try {
            TranscriptRetentionPolicy(ttlMs = -10L)
            fail("negative ttlMs must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("ttlMs"))
        }
        try {
            TranscriptRetentionPolicy.forTtlDays(0)
            fail("forTtlDays(0) must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("days"))
        }
    }

    @Test
    fun maxTurnsCapEvictsOldestUnpinnedTurns() {
        val journal = VoiceTranscriptJournal(
            clock = { 1_000L },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 3, ttlMs = null),
        )
        (1..5).forEach { index ->
            journal.addTurn(turn("t$index", timestampMs = index.toLong()))
        }
        assertEquals(listOf("t3", "t4", "t5"), journal.state.value.turns.map { it.id })
        assertEquals(2L, journal.state.value.evictedByCapCount)
        assertEquals(0L, journal.state.value.purgedByTtlCount)
        assertEquals(5L, journal.state.value.totalAppendedCount)
        assertEquals(2L, journal.state.value.totalRemovedCount)
    }

    @Test
    fun pinnedTurnsAreExemptFromCapEviction() {
        val journal = VoiceTranscriptJournal(
            clock = { 1_000L },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 3, ttlMs = null),
        )
        journal.addTurn(turn("t1", timestampMs = 1L, pinned = true))
        journal.addTurn(turn("t2", timestampMs = 2L))
        journal.addTurn(turn("t3", timestampMs = 3L))
        journal.addTurn(turn("t4", timestampMs = 4L))
        journal.addTurn(turn("t5", timestampMs = 5L))
        assertEquals(listOf("t1", "t4", "t5"), journal.state.value.turns.map { it.id })
        assertEquals(2L, journal.state.value.evictedByCapCount)

        val allPinned = VoiceTranscriptJournal(
            clock = { 1_000L },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 2, ttlMs = null),
        )
        (1..3).forEach { index ->
            allPinned.addTurn(turn("p$index", timestampMs = index.toLong(), pinned = true))
        }
        assertEquals(3, allPinned.state.value.turnCount)
        assertEquals(0L, allPinned.state.value.evictedByCapCount)
    }

    @Test
    fun unpinningTurnTriggersCapEvictionWhenOverLimit() {
        val journal = VoiceTranscriptJournal(
            clock = { 1_000L },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 2, ttlMs = null),
        )
        (1..3).forEach { index ->
            journal.addTurn(turn("p$index", timestampMs = index.toLong(), pinned = true))
        }
        assertEquals(3, journal.state.value.turnCount)

        assertTrue(journal.unpin("p1"))
        assertEquals(listOf("p2", "p3"), journal.state.value.turns.map { it.id })
        assertEquals(1L, journal.state.value.evictedByCapCount)
    }

    @Test
    fun ttlPurgesExpiredUnpinnedTurnsAndKeepsFreshOnes() {
        var now = 10_000L
        val journal = VoiceTranscriptJournal(
            clock = { now },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 100, ttlMs = 1_000L),
        )
        journal.addTurn(turn("old", timestampMs = 9_500L))
        journal.addTurn(turn("fresh", timestampMs = 9_900L))
        assertEquals(listOf("old", "fresh"), journal.state.value.turns.map { it.id })

        now = 10_600L
        val result = journal.applyRetention()
        assertEquals(1, result.purgedByTtlCount)
        assertEquals(0, result.evictedByCapCount)
        assertEquals(1, result.totalRemoved)
        assertTrue(result.changed)
        assertEquals(listOf("fresh"), journal.state.value.turns.map { it.id })
        assertEquals(1L, journal.state.value.purgedByTtlCount)
        assertEquals(10_600L, journal.state.value.lastPurgeAtMs)
        assertEquals(0, journal.purgeExpired())
    }

    @Test
    fun ttlBoundaryExpiresAtExactTtlAge() {
        var now = 4_000L
        val journal = VoiceTranscriptJournal(
            clock = { now },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 100, ttlMs = 1_000L),
        )
        journal.addTurn(turn("boundary", timestampMs = 4_000L))
        journal.addTurn(turn("justInside", timestampMs = 4_001L))

        now = 5_000L
        val result = journal.applyRetention(nowMs = 5_000L)
        assertEquals(1, result.purgedByTtlCount)
        assertEquals(listOf("justInside"), journal.state.value.turns.map { it.id })

        now = 5_001L
        assertEquals(1, journal.applyRetention().purgedByTtlCount)
        assertTrue(journal.state.value.turns.isEmpty())
    }

    @Test
    fun pinnedTurnsAreExemptFromTtlExpiry() {
        var now = 1_000L
        val journal = VoiceTranscriptJournal(
            clock = { now },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 100, ttlMs = 100L),
        )
        journal.addTurn(turn("pinned", timestampMs = 500L, pinned = true))
        journal.addTurn(turn("unpinned", timestampMs = 950L))

        now = 2_000L
        val result = journal.applyRetention()
        assertEquals(1, result.purgedByTtlCount)
        assertEquals(listOf("pinned"), journal.state.value.turns.map { it.id })

        // Unpinning an expired turn removes it immediately.
        now = 2_500L
        assertTrue(journal.unpin("pinned"))
        assertTrue(journal.state.value.turns.isEmpty())
        assertEquals(2L, journal.state.value.purgedByTtlCount)
    }

    @Test
    fun pinUnpinToggleAndUnknownIdsBehaveAsExpected() {
        val journal = VoiceTranscriptJournal(clock = { 1_000L })
        val recorded = journal.record(
            sessionId = "s",
            speaker = TranscriptSpeaker.USER,
            text = "pin me",
            timestampMs = 900L,
        )
        assertFalse(recorded.pinned)
        assertTrue(journal.pin(recorded.id))
        assertTrue(journal.state.value.turns.single().pinned)
        assertTrue(journal.pin(recorded.id))

        assertEquals(false, journal.togglePin(recorded.id))
        assertFalse(journal.state.value.turns.single().pinned)
        assertEquals(true, journal.togglePin(recorded.id))
        assertTrue(journal.state.value.turns.single().pinned)

        assertNull(journal.togglePin("missing"))
        assertFalse(journal.pin("missing"))
        assertFalse(journal.unpin("missing"))
        assertFalse(journal.setPinned("missing", true))
        assertTrue(journal.unpin(recorded.id))
        assertFalse(journal.state.value.turns.single().pinned)
        assertTrue(journal.unpin(recorded.id))
    }

    @Test
    fun ephemeralNoSaveNeverLoadsOrSavesButKeepsMemoryTurns() {
        val initialJson =
            """{"turns":[{"id":"persisted","sessionId":"s","timestampMs":1,"speaker":"USER","text":"old"}]}"""
        val store = InMemoryTranscriptJournalStore(initialJson)
        val journal = VoiceTranscriptJournal(
            store = store,
            clock = { 1_000L },
            initialPolicy = TranscriptRetentionPolicy.EPHEMERAL_NO_SAVE,
        )
        assertTrue(journal.state.value.turns.isEmpty())
        assertEquals(0, store.saveCount)
        assertEquals(initialJson, store.json)

        val stored = journal.record(
            sessionId = "s",
            speaker = TranscriptSpeaker.USER,
            text = "memory only",
            timestampMs = 900L,
        )
        assertEquals("memory only", stored.text)
        assertEquals(1, journal.turnCount)
        assertTrue(journal.turns.single().text.contains("memory only"))

        assertTrue(journal.pin(stored.id))
        journal.setRedactOnStore(true)
        journal.exportMarkdown()
        journal.exportJson()
        journal.exportSrt()
        assertEquals(0, store.saveCount)
        assertEquals(initialJson, store.json)

        journal.wipeAll()
        assertEquals(0, journal.turnCount)
        assertEquals(0, store.saveCount)
        assertEquals(1, store.clearCount)
        assertNull(store.json)
    }

    @Test
    fun switchingToEphemeralClearsStoreAndStopsSavingUntilDisabled() {
        val store = InMemoryTranscriptJournalStore()
        val journal = VoiceTranscriptJournal(
            store = store,
            clock = { 1_000L },
            initialPolicy = TranscriptRetentionPolicy.THIRTY_DAYS,
        )
        journal.record(
            sessionId = "s",
            speaker = TranscriptSpeaker.USER,
            text = "saved",
            timestampMs = 900L,
        )
        assertNotNull(store.json)
        val savesBefore = store.saveCount
        assertTrue(savesBefore >= 1)

        journal.setRetentionPolicy(TranscriptRetentionPolicy.EPHEMERAL_NO_SAVE)
        assertEquals(1, store.clearCount)
        assertNull(store.json)
        assertTrue(journal.policy.ephemeralNoSave)

        journal.record(
            sessionId = "s",
            speaker = TranscriptSpeaker.USER,
            text = "memory",
            timestampMs = 950L,
        )
        assertEquals(savesBefore, store.saveCount)
        assertEquals(2, journal.turnCount)

        journal.setRetentionPolicy(TranscriptRetentionPolicy.SEVEN_DAYS)
        assertEquals(savesBefore + 1, store.saveCount)
        assertNotNull(store.json)
        val reloaded = VoiceTranscriptJournal(store = store, clock = { 1_000L })
        assertEquals(2, reloaded.turnCount)
        assertEquals(TranscriptRetentionPolicy.SEVEN_DAYS.ttlMs, reloaded.policy.ttlMs)
    }

    @Test
    fun wipeAllClearsTurnsCountersAndStoreButKeepsConfig() {
        val store = InMemoryTranscriptJournalStore()
        val journal = VoiceTranscriptJournal(
            store = store,
            clock = { 10_000L },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 2, ttlMs = null),
            initialRedactOnStore = false,
        )
        journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "one",
            timestampMs = 1L,
            pinned = true,
        )
        journal.record(sessionId = "s1", speaker = TranscriptSpeaker.ASSISTANT, text = "two", timestampMs = 2L)
        journal.record(sessionId = "s2", speaker = TranscriptSpeaker.SYSTEM, text = "three", timestampMs = 3L)
        assertEquals(3L, journal.state.value.totalAppendedCount)
        assertNotNull(store.json)
        val savesBeforeWipe = store.saveCount
        assertEquals(3, savesBeforeWipe)

        journal.wipeAll()
        val state = journal.state.value
        assertTrue(state.turns.isEmpty())
        assertEquals(0L, state.totalAppendedCount)
        assertEquals(0L, state.evictedByCapCount)
        assertEquals(0L, state.purgedByTtlCount)
        assertEquals(0L, state.lastPurgeAtMs)
        assertNull(store.json)
        assertEquals(1, store.clearCount)
        assertEquals(2, state.policy.maxTurns)
        assertFalse(state.redactOnStore)
        assertNull(state.policy.ttlMs)

        val after = journal.record(
            sessionId = "s3",
            speaker = TranscriptSpeaker.USER,
            text = "fresh",
            timestampMs = 20L,
        )
        assertEquals(1, journal.turnCount)
        assertEquals("fresh", after.text)
        assertNotNull(store.json)
        assertEquals(savesBeforeWipe + 1, store.saveCount)
    }

    @Test
    fun wipeSessionRemovesOnlyTargetSessionIncludingPinned() {
        val store = InMemoryTranscriptJournalStore()
        val journal = VoiceTranscriptJournal(store = store, clock = { 10_000L })
        journal.addTurn(turn("a", sessionId = "s1", timestampMs = 100L, pinned = true))
        journal.addTurn(turn("b", sessionId = "s1", timestampMs = 200L))
        journal.addTurn(turn("c", sessionId = "s2", timestampMs = 300L))

        assertEquals(2, journal.wipeSession("s1"))
        assertEquals(listOf("c"), journal.state.value.turns.map { it.id })
        assertNotNull(store.json)
        assertEquals(0, journal.wipeSession("missing"))
        assertEquals(1, journal.wipeSession("s2"))
        assertTrue(journal.state.value.turns.isEmpty())
    }

    @Test
    fun purgeExpiredRunsAutomaticallyOnAddSearchAndExport() {
        var now = 850L
        val journal = VoiceTranscriptJournal(
            clock = { now },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 10, ttlMs = 100L),
        )
        journal.addTurn(turn("old", timestampMs = 800L))
        assertEquals(listOf("old"), journal.state.value.turns.map { it.id })

        // Auto purge on add.
        now = 1_050L
        journal.addTurn(turn("new", timestampMs = 1_000L))
        assertEquals(listOf("new"), journal.state.value.turns.map { it.id })
        assertEquals(1L, journal.state.value.purgedByTtlCount)

        // Auto purge on search.
        now = 1_150L
        assertTrue(journal.search("new").isEmpty())
        assertEquals(2L, journal.state.value.purgedByTtlCount)

        // Auto purge on export.
        journal.addTurn(turn("latest", timestampMs = 1_140L))
        assertEquals(1, journal.turnCount)
        now = 1_300L
        val markdown = journal.exportMarkdown()
        assertFalse(markdown.contains("latest"))
        assertTrue(markdown.contains("_No transcript turns._"))
        assertEquals(3L, journal.state.value.purgedByTtlCount)
    }

    @Test
    fun searchExcludesTurnsExpiredByTtlWithoutExplicitPurge() {
        var now = 450L
        val journal = VoiceTranscriptJournal(
            clock = { now },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 10, ttlMs = 100L),
        )
        journal.addTurn(turn("old", text = "expiring", timestampMs = 400L))
        journal.addTurn(turn("live", text = "staying", timestampMs = 450L))
        now = 540L
        assertEquals(listOf("live"), journal.search().map { it.id })
        assertTrue(journal.search("expiring").isEmpty())
        assertEquals(1, journal.turnCount)
        assertEquals(1L, journal.state.value.purgedByTtlCount)
    }

    // ── Persistence ─────────────────────────────────────────────────────────

    @Test
    fun storeRoundTripRestoresTurnsPolicyRedactionAndCounters() {
        val store = InMemoryTranscriptJournalStore()
        val now = 10_000L
        val policy = TranscriptRetentionPolicy(maxTurns = 50, ttlMs = TranscriptRetentionPolicy.TTL_7_DAYS_MS)
        val journal = VoiceTranscriptJournal(
            store = store,
            clock = { now },
            initialPolicy = policy,
            initialRedactOnStore = false,
        )
        journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.USER,
            text = "hello",
            timestampMs = 9_000L,
        )
        val assistant = journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.ASSISTANT,
            text = "world",
            timestampMs = 9_100L,
            voiceId = "oscar",
            executedToolNames = listOf("open_app"),
            latencyMs = 250L,
        )
        journal.pin(assistant.id)
        assertNotNull(store.json)

        val restored = VoiceTranscriptJournal(
            store = store,
            clock = { now },
            initialPolicy = TranscriptRetentionPolicy.NINETY_DAYS,
            initialRedactOnStore = true,
        )
        assertEquals(journal.state.value.turns, restored.state.value.turns)
        assertEquals(50, restored.policy.maxTurns)
        assertEquals(TranscriptRetentionPolicy.TTL_7_DAYS_MS, restored.policy.ttlMs)
        assertFalse(restored.redactOnStore)
        assertEquals(2L, restored.state.value.totalAppendedCount)
        assertEquals(1, restored.state.value.pinnedCount)
        assertEquals("oscar", restored.turnById(assistant.id)!!.voiceId)
    }

    @Test
    fun storeRestoresLegacyPlainTurnArrayAndRedactsOnLoad() {
        val legacyJson = """
            [
              {"id":"a","sessionId":"s1","timestampMs":100,"speaker":"USER","text":"email me at jane@example.com"},
              {"id":"b","sessionId":"s1","timestampMs":200,"speaker":"ASSISTANT","text":"ok"}
            ]
        """.trimIndent()
        val store = InMemoryTranscriptJournalStore(legacyJson)
        val journal = VoiceTranscriptJournal(
            store = store,
            clock = { 1_000L },
            initialPolicy = TranscriptRetentionPolicy.THIRTY_DAYS,
            initialRedactOnStore = true,
        )
        assertEquals(2, journal.turnCount)
        val a = journal.turnById("a")!!
        assertEquals("email me at ${TranscriptRedactor.EMAIL_MASK}", a.text)
        assertTrue(a.redacted)
        assertFalse(journal.turnById("b")!!.redacted)
        assertNotNull(store.json)
        assertTrue(store.json!!.contains("\"turns\""))
        assertTrue(store.json!!.contains("\"policy\""))
    }

    @Test
    fun corruptStoreJsonIsIgnoredGracefully() {
        val corrupt = "{not valid json"
        val store = InMemoryTranscriptJournalStore(corrupt)
        val journal = VoiceTranscriptJournal(store = store, clock = { 1_000L })
        assertTrue(journal.state.value.turns.isEmpty())
        assertEquals(corrupt, store.json)

        val wrongShape = InMemoryTranscriptJournalStore("""{"foo": 1}""")
        val second = VoiceTranscriptJournal(store = wrongShape, clock = { 1_000L })
        assertTrue(second.state.value.turns.isEmpty())

        journal.record(sessionId = "s", speaker = TranscriptSpeaker.USER, text = "recovered", timestampMs = 900L)
        assertEquals(1, journal.turnCount)
        assertNotNull(store.json)
        assertTrue(store.json!!.contains("recovered"))
    }

    @Test
    fun journalInitPurgesExpiredStoredTurnsAndRewritesSnapshot() {
        val store = InMemoryTranscriptJournalStore()
        val policy = TranscriptRetentionPolicy(maxTurns = 10, ttlMs = 100L)
        val first = VoiceTranscriptJournal(store = store, clock = { 1_000L }, initialPolicy = policy)
        first.record(
            sessionId = "s",
            speaker = TranscriptSpeaker.USER,
            text = "old",
            timestampMs = 950L,
        )
        assertEquals(1, first.turnCount)

        val second = VoiceTranscriptJournal(store = store, clock = { 1_500L })
        assertTrue(second.state.value.turns.isEmpty())
        assertEquals(1L, second.state.value.purgedByTtlCount)
        assertEquals(1_500L, second.state.value.lastPurgeAtMs)

        val third = VoiceTranscriptJournal(store = store, clock = { 1_500L })
        assertTrue(third.state.value.turns.isEmpty())
        assertEquals(1L, third.state.value.purgedByTtlCount)
    }

    @Test
    fun jsonFileStoreCreatesParentDirectoryRoundTripsAndClears() {
        val tempDir = Files.createTempDirectory("blood-aura-transcript-journal").toFile()
        try {
            val file = File(tempDir, "nested/transcript.json")
            val store = JsonFileTranscriptJournalStore(file)
            assertNull(store.load())

            val journal = VoiceTranscriptJournal(store = store, clock = { 5_000L })
            journal.record(
                sessionId = "file-session",
                speaker = TranscriptSpeaker.USER,
                text = "saved to disk",
                timestampMs = 4_900L,
            )
            assertTrue(file.isFile)

            val restored = VoiceTranscriptJournal(
                store = JsonFileTranscriptJournalStore(file),
                clock = { 5_000L },
            )
            assertEquals(1, restored.turnCount)
            assertEquals("saved to disk", restored.turns.single().text)

            restored.wipeAll()
            assertFalse(file.exists())
            assertNull(store.load())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ── Exporters ───────────────────────────────────────────────────────────

    @Test
    fun markdownExportContainsTitleMetadataSpeakersAndRedactedText() {
        val turns = listOf(
            turn(
                id = "t1",
                text = "Email jane@example.com",
                sessionId = "s1",
                timestampMs = 1_000L,
                speaker = TranscriptSpeaker.USER,
                pinned = true,
            ),
            turn(
                id = "t2",
                text = "Done.",
                sessionId = "s1",
                timestampMs = 61_000L,
                speaker = TranscriptSpeaker.ASSISTANT,
                language = "en-US",
                voiceId = "oscar",
                tools = listOf("open_app", "play_media"),
                latencyMs = 420L,
            ),
        )
        val markdown = TranscriptExporter.exportMarkdown(
            turns = turns,
            title = "My Transcript",
            exportedAtMs = 1_000L,
        )
        assertTrue(markdown.startsWith("# My Transcript\n\n"))
        assertTrue(markdown.contains("Exported: 1970-01-01T00:00:01Z"))
        assertTrue(markdown.contains("Turns: 2"))
        assertTrue(markdown.contains("Sessions: 1"))
        assertTrue(markdown.contains("Privacy: sensitive content redacted"))
        assertTrue(markdown.contains("### 1. USER — 1970-01-01T00:00:01Z"))
        assertTrue(markdown.contains("Email ${TranscriptRedactor.EMAIL_MASK}"))
        assertFalse(markdown.contains("jane@example.com"))
        assertTrue(markdown.contains("### 2. ASSISTANT — 1970-01-01T00:01:01Z"))
        assertTrue(markdown.contains("session: `s1`"))
        assertTrue(markdown.contains("language: `en-US`"))
        assertTrue(markdown.contains("voice: `oscar`"))
        assertTrue(markdown.contains("latency: `420 ms`"))
        assertTrue(markdown.contains("tools: `open_app`, `play_media`"))
        assertTrue(markdown.contains("pinned"))
        assertTrue(markdown.endsWith("\n"))
    }

    @Test
    fun markdownExportHandlesEmptyInputAndMetadataToggle() {
        val empty = TranscriptExporter.exportMarkdown(
            turns = emptyList(),
            title = "   ",
            exportedAtMs = 0L,
        )
        assertTrue(empty.startsWith("# Voice Transcript"))
        assertTrue(empty.contains("Turns: 0"))
        assertTrue(empty.contains("_No transcript turns._"))

        val minimal = TranscriptExporter.exportMarkdown(
            turns = listOf(turn("a", text = "just text")),
            title = "Clean",
            includeMetadata = false,
        )
        assertTrue(minimal.startsWith("# Clean"))
        assertTrue(minimal.contains("### 1. USER"))
        assertTrue(minimal.contains("just text"))
        assertFalse(minimal.contains("Exported:"))
        assertFalse(minimal.contains("session:"))
        assertFalse(minimal.contains("Privacy:"))
    }

    @Test
    fun journalExportFiltersBySessionIdAcrossFormats() {
        val journal = VoiceTranscriptJournal(clock = { 10_000L })
        journal.record(sessionId = "s1", speaker = TranscriptSpeaker.USER, text = "alpha", timestampMs = 1_000L)
        journal.record(sessionId = "s2", speaker = TranscriptSpeaker.USER, text = "beta", timestampMs = 2_000L)
        journal.record(
            sessionId = "s1",
            speaker = TranscriptSpeaker.ASSISTANT,
            text = "gamma",
            timestampMs = 3_000L,
        )

        val markdownS2 = journal.exportMarkdown(sessionId = "s2")
        assertTrue(markdownS2.contains("beta"))
        assertFalse(markdownS2.contains("alpha"))
        assertFalse(markdownS2.contains("gamma"))
        assertTrue(markdownS2.contains("Turns: 1"))

        val archiveS1 = parseArchive(journal.exportJson(sessionId = "s1"))
        assertEquals(listOf("alpha", "gamma"), archiveS1.turns.map { it.text })
        assertTrue(archiveS1.exportedAtMs == 10_000L)

        val srtS2 = journal.exportSrt(sessionId = "s2")
        assertTrue(srtS2.contains("beta"))
        assertFalse(srtS2.contains("alpha"))
        assertFalse(srtS2.contains("gamma"))
    }

    @Test
    fun jsonExportProducesRedactedArchiveWithMetadataAndRoundTrips() {
        val turns = listOf(
            turn(
                id = "t1",
                text = "mail jane@example.com",
                timestampMs = 1_000L,
                tools = listOf("open_app"),
            ),
        )
        val json = TranscriptExporter.exportJson(turns, exportedAtMs = 12_345L)
        assertTrue(json.contains("\"redacted\": true"))
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"exportedAtMs\": 12345"))
        assertFalse(json.contains("jane@example.com"))
        assertTrue(json.contains(TranscriptRedactor.EMAIL_MASK))

        val archive = parseArchive(json)
        assertEquals(1, archive.schemaVersion)
        assertEquals(12_345L, archive.exportedAtMs)
        assertTrue(archive.redacted)
        assertEquals(1, archive.turnCount)
        assertTrue(archive.turns.single().redacted)
        assertEquals(listOf("open_app"), archive.turns.single().executedToolNames)

        val reparsed = TranscriptExporter.importJson(json)
        assertEquals(archive.turns, reparsed)

        val compact = TranscriptExporter.exportJson(turns, exportedAtMs = 1L, pretty = false)
        assertFalse(compact.contains("\n"))
        assertTrue(compact.length < json.length)
        assertEquals(archive.turns, TranscriptExporter.importJson(compact))
    }

    @Test
    fun exporterAlwaysRedactsEveryFormat() {
        val rawPhone = "415-555-2671"
        val rawEmail = "jane@example.com"
        val rawTurn = turn(
            id = "raw",
            text = "Phone $rawPhone email $rawEmail",
            timestampMs = 1_000L,
        )
        val outputs = listOf(
            TranscriptExporter.exportMarkdown(listOf(rawTurn)),
            TranscriptExporter.exportJson(listOf(rawTurn)),
            TranscriptExporter.exportSrt(listOf(rawTurn)),
        )
        for (output in outputs) {
            assertFalse(output.contains(rawPhone))
            assertFalse(output.contains(rawEmail))
            assertTrue(output.contains(TranscriptRedactor.PHONE_MASK))
            assertTrue(output.contains(TranscriptRedactor.EMAIL_MASK))
        }
    }

    @Test
    fun jsonImportMergesTurnsAndUpsertsById() {
        val journal = VoiceTranscriptJournal(clock = { 10_000L })
        journal.addTurn(turn("existing", text = "keep", timestampMs = 1_000L))
        journal.addTurn(turn("shared", text = "old text", timestampMs = 1_500L))

        val payload = """
            [
              {"id":"shared","sessionId":"s2","timestampMs":2500,"speaker":"USER","text":"new text"},
              {"id":"new-1","sessionId":"s2","timestampMs":2000,"speaker":"ASSISTANT","text":"fresh",
               "language":"es","executedToolNames":["open_app"],"latencyMs":123}
            ]
        """.trimIndent()
        val result = journal.importJson(payload)
        assertTrue(result.success)
        assertNull(result.error)
        assertEquals(2, result.importedCount)
        assertEquals(3, journal.turnCount)
        assertEquals(listOf("existing", "new-1", "shared"), journal.state.value.turns.map { it.id })
        assertEquals("new text", journal.turnById("shared")!!.text)
        assertEquals("s2", journal.turnById("shared")!!.sessionId)
        assertEquals(2_500L, journal.turnById("shared")!!.timestampMs)
        assertEquals("es", journal.turnById("new-1")!!.language)
        assertEquals(123L, journal.turnById("new-1")!!.latencyMs)
        assertEquals(listOf("open_app"), journal.turnById("new-1")!!.executedToolNames)
        assertEquals(4L, journal.state.value.totalAppendedCount)
    }

    @Test
    fun jsonImportWithReplaceExistingResetsPreviousTurnsAndCounters() {
        val journal = VoiceTranscriptJournal(clock = { 10_000L })
        journal.addTurn(turn("old", text = "old", timestampMs = 1L))

        val emptyReplace = journal.importJson("""{"turns":[]}""", replaceExisting = true)
        assertTrue(emptyReplace.success)
        assertEquals(0, emptyReplace.importedCount)
        assertTrue(journal.state.value.turns.isEmpty())
        assertEquals(0L, journal.state.value.totalAppendedCount)

        journal.addTurn(turn("old2", text = "x", timestampMs = 2L))
        val replaced = journal.importJson(
            """{"turns":[{"id":"new","sessionId":"s9","timestampMs":3000,"speaker":"TOOL","text":"imported"}]}""",
            replaceExisting = true,
        )
        assertTrue(replaced.success)
        assertEquals(1, replaced.importedCount)
        assertEquals(listOf("new"), journal.state.value.turns.map { it.id })
        assertEquals(TranscriptSpeaker.TOOL, journal.state.value.turns.single().speaker)
        assertEquals(1L, journal.state.value.totalAppendedCount)
    }

    @Test
    fun jsonImportRejectsInvalidPayloadsWithoutMutatingState() {
        val journal = VoiceTranscriptJournal(clock = { 10_000L })
        journal.addTurn(turn("keep", text = "stay", timestampMs = 900L))

        for (bad in listOf("", "{not json", "[] trailing", """{"turns": "oops"}""", "123")) {
            val result = journal.importJson(bad)
            assertFalse("Expected failure for: $bad", result.success)
            assertNotNull(result.error)
            assertTrue(result.imported.isEmpty())
        }
        val missingField = journal.importJson("""{"turns":[{"id":"x"}]}""")
        assertFalse(missingField.success)
        assertEquals(1, journal.turnCount)
        assertEquals("stay", journal.state.value.turns.single().text)

        try {
            journal.importJsonOrThrow("{bad")
            fail("malformed payload should throw")
        } catch (expected: SerializationException) {
            assertTrue(expected.message!!.isNotEmpty())
        }
    }

    @Test
    fun jsonImportEnforcesRetentionPolicy() {
        val journal = VoiceTranscriptJournal(
            clock = { 10_000L },
            initialPolicy = TranscriptRetentionPolicy(maxTurns = 2, ttlMs = null),
        )
        val source = (1..4).map { index ->
            turn("t$index", text = "turn $index", timestampMs = index.toLong())
        }
        val exported = TranscriptExporter.exportJson(source, exportedAtMs = 0L)
        val result = journal.importJson(exported)
        assertTrue(result.success)
        assertEquals(4, result.importedCount)
        assertEquals(listOf("t3", "t4"), journal.state.value.turns.map { it.id })
        assertEquals(2L, journal.state.value.evictedByCapCount)
    }

    @Test
    fun jsonImportSanitizesExternalSecretsAndSingleTurnPayloads() {
        val journal = VoiceTranscriptJournal(clock = { 10_000L })
        val singleTurnJson = """
            {"id":"solo","sessionId":"s1","timestampMs":500,"speaker":"USER","text":"reach jane@example.com"}
        """.trimIndent()
        val result = journal.importJson(singleTurnJson)
        assertTrue(result.success)
        assertEquals(1, result.importedCount)
        val stored = journal.state.value.turns.single()
        assertEquals("reach ${TranscriptRedactor.EMAIL_MASK}", stored.text)
        assertTrue(stored.redacted)
        assertFalse(stored.text.contains("jane@example.com"))
    }

    @Test
    fun srtExportFormatsSequentialCuesWithMillisecondTimingsAndSpeaker() {
        val turns = listOf(
            turn("a", text = "Hello world", timestampMs = 1_000L, speaker = TranscriptSpeaker.USER),
            turn("b", text = "Reply here", timestampMs = 65_001L, speaker = TranscriptSpeaker.ASSISTANT),
            turn("c", text = "Tool done", timestampMs = 65_001L, speaker = TranscriptSpeaker.TOOL),
        )
        val srt = TranscriptExporter.exportSrt(turns)
        val expected = """
            1
            00:00:01,000 --> 00:00:02,200
            [USER] Hello world

            2
            00:01:05,001 --> 00:01:06,201
            [ASSISTANT] Reply here

            3
            00:01:05,001 --> 00:01:06,201
            [TOOL] Tool done
        """.trimIndent() + "\n"
        assertEquals(expected, srt)
    }

    @Test
    fun srtExportHandlesMultilineTextBlankLinesAndNextCueBounding() {
        val multiline = "Line one\n\nLine two\n   \nLine three"
        val turns = listOf(
            turn("a", text = multiline, timestampMs = 0L, speaker = TranscriptSpeaker.USER),
            turn("b", text = "Long " + "x".repeat(200), timestampMs = 100L, speaker = TranscriptSpeaker.ASSISTANT),
        )
        val srt = TranscriptExporter.exportSrt(turns)
        assertTrue(srt.contains("[USER] Line one\nLine two\nLine three"))
        assertTrue(srt.contains("00:00:00,000 --> 00:00:00,100"))
        assertTrue(srt.contains("00:00:00,100 --> 00:00:08,100"))
        assertTrue(srt.endsWith("\n"))

        val emptyCue = TranscriptExporter.exportSrt(
            listOf(turn("e", text = "", timestampMs = 0L, speaker = TranscriptSpeaker.TOOL)),
        )
        assertTrue(emptyCue.contains("[TOOL] (empty)"))
        assertTrue(emptyCue.contains("00:00:00,000 --> 00:00:01,200"))
    }

    @Test
    fun srtExportIsEmptyForNoTurnsRedactsSecretsAndFormatsHours() {
        assertTrue(TranscriptExporter.exportSrt(emptyList()).isEmpty())
        assertEquals("", VoiceTranscriptJournal(clock = { 1L }).exportSrt())

        val rawEmail = "jane@example.com"
        val srt = TranscriptExporter.exportSrt(
            listOf(turn("a", text = "Call me at $rawEmail.", timestampMs = 1_000L)),
        )
        assertFalse(srt.contains(rawEmail))
        assertTrue(srt.contains("[USER] Call me at ${TranscriptRedactor.EMAIL_MASK}."))

        val hourCue = TranscriptExporter.exportSrt(
            listOf(turn("h", text = "Hour mark", timestampMs = 3_661_005L, speaker = TranscriptSpeaker.SYSTEM)),
        )
        assertTrue(hourCue.startsWith("1\n01:01:01,005 --> 01:01:02,205\n[SYSTEM] Hour mark"))
    }

    @Test
    fun exporterObjectSortsChronologicallyForAllFormats() {
        val turns = listOf(
            turn("b", text = "second", timestampMs = 2_000L),
            turn("a", text = "first", timestampMs = 1_000L),
        )
        val srt = TranscriptExporter.exportSrt(turns)
        assertTrue(srt.startsWith("1\n00:00:01,000"))
        assertTrue(srt.indexOf("first") < srt.indexOf("second"))

        val markdown = TranscriptExporter.exportMarkdown(turns)
        assertTrue(markdown.indexOf("first") < markdown.indexOf("second"))

        val archive = parseArchive(TranscriptExporter.exportJson(turns))
        assertEquals(listOf("a", "b"), archive.turns.map { it.id })
    }
}
