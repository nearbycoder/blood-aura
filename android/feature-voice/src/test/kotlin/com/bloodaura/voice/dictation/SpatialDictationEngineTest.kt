package com.bloodaura.voice.dictation

import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialDictationEngineTest {

    // ── Spoken punctuation ───────────────────────────────────────────────────

    @Test
    fun periodAttachesAndAutoCapitalizesNextSentence() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world period how are you")
        assertEquals("Hello world. How are you", engine.committedText)
    }

    @Test
    fun commaAttachesAndDoesNotCapitalizeNextWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello comma world")
        assertEquals("Hello, world", engine.committedText)
    }

    @Test
    fun questionMarkAndExclamationPointCapitalizeFollowingWords() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("how are you question mark great exclamation point thanks")
        assertEquals("How are you? Great! Thanks", engine.committedText)
    }

    @Test
    fun exclamationMarkAliasAndFullStopAliasWork() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("stop exclamation mark go full stop next")
        assertEquals("Stop! Go. Next", engine.committedText)
    }

    @Test
    fun colonAndSemicolonHaveCleanSpacing() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("note colon remember comma okay semicolon done")
        assertEquals("Note: remember, okay; done", engine.committedText)
    }

    @Test
    fun newLineBreaksLineAndCapitalizesNextWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello new line world")
        assertEquals("Hello\nWorld", engine.committedText)
    }

    @Test
    fun newLineSingleTokenAliasWorks() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("first newline second")
        assertEquals("First\nSecond", engine.committedText)
    }

    @Test
    fun newParagraphCreatesBlankLineAndCapitalizes() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello new paragraph second line")
        assertEquals("Hello\n\nSecond line", engine.committedText)
    }

    @Test
    fun openAndCloseQuoteWrapWordsWithoutExtraSpaces() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("he said open quote hi there close quote period")
        assertEquals("He said \"hi there\".", engine.committedText)
    }

    @Test
    fun punctuationBeforeCloseQuoteStaysInsideQuotes() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("he said open quote hi there period close quote")
        assertEquals("He said \"hi there.\"", engine.committedText)
    }

    @Test
    fun quoteMidSentenceDoesNotCapitalizeInsideQuote() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("say open quote hello close quote now")
        assertEquals("Say \"hello\" now", engine.committedText)
    }

    @Test
    fun dashIsEmDashWithSurroundingSpaces() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello dash world")
        assertEquals("Hello — world", engine.committedText)
    }

    @Test
    fun ellipsisAttachesDirectly() {
        val engine = SpatialDictationEngine()
        val result = engine.processUtterance("wait ellipsis what happened")
        assertEquals("Wait… What happened", engine.committedText)
        assertTrue(result.applied)
    }

    @Test
    fun hyphenAndApostropheAttachDirectly() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("well hyphen known don apostrophe t worry")
        assertEquals("Well-known don't worry", engine.committedText)
    }

    @Test
    fun spokenParensWrapProseContent() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("call open paren bob close paren")
        assertEquals("Call (bob)", engine.committedText)
    }

    @Test
    fun multipleSentencesWithMixedPunctuationRenderCleanly() {
        val engine = SpatialDictationEngine()
        engine.processUtterance(
            "hello comma world period how are you question mark i am fine exclamation point",
        )
        assertEquals("Hello, world. How are you? I am fine!", engine.committedText)
    }

    @Test
    fun autoCapitalizesFirstWordOfDocument() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello there")
        assertEquals("Hello there", engine.committedText)
    }

    @Test
    fun explicitCasingFromInputIsPreserved() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello NASA team")
        assertEquals("Hello NASA team", engine.committedText)
    }

    @Test
    fun punctuationOnlyUtteranceAppliesToExistingText() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("period")
        assertEquals("Hello world.", engine.committedText)
    }

    @Test
    fun emptyUtteranceIsIgnored() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        val actual = engine.processUtterance("   ")
        assertFalse(actual.applied)
        assertEquals("Hello", engine.committedText)
    }

    // ── Voice editing commands ───────────────────────────────────────────────

    @Test
    fun scratchThatUndoesLastUtterance() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.processUtterance("world")
        val result = engine.processUtterance("scratch that")
        assertTrue(result.applied)
        assertEquals("Hello", engine.committedText)
    }

    @Test
    fun undoAndRedoCommandsWalkHistory() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.processUtterance("world")
        engine.processUtterance("undo")
        assertEquals("Hello", engine.committedText)
        engine.processUtterance("redo")
        assertEquals("Hello world", engine.committedText)
    }

    @Test
    fun undoWithEmptyHistoryIsNoOp() {
        val engine = SpatialDictationEngine()
        val result = engine.processUtterance("undo")
        assertFalse(result.applied)
        assertEquals("", engine.committedText)
        assertFalse(engine.canUndo)
        assertEquals("Nothing to undo", result.message)
    }

    @Test
    fun redoWithEmptyHistoryIsNoOp() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        val result = engine.processUtterance("redo")
        assertFalse(result.applied)
        assertEquals("Hello", engine.committedText)
        assertFalse(engine.canRedo)
        assertEquals("Nothing to redo", result.message)
    }

    @Test
    fun newDictationClearsRedoStack() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.processUtterance("world")
        assertTrue(engine.undo())
        assertEquals("Hello", engine.committedText)
        assertTrue(engine.canRedo)
        engine.processUtterance("again")
        assertEquals("Hello again", engine.committedText)
        assertFalse(engine.canRedo)
        assertFalse(engine.redo())
    }

    @Test
    fun deleteLastWordRemovesTrailingToken() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val result = engine.processUtterance("delete last word")
        assertTrue(result.applied)
        assertEquals("Hello", engine.committedText)
    }

    @Test
    fun deleteLastWordRemovesAttachedTrailingPunctuation() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world period")
        engine.processUtterance("delete last word")
        assertEquals("Hello", engine.committedText)
    }

    @Test
    fun deleteLastWordPreservesCommaBeforeLastWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello comma world")
        engine.processUtterance("delete last word")
        assertEquals("Hello,", engine.committedText)
    }

    @Test
    fun deleteLastWordOnEmptyDocumentIsNoOp() {
        val engine = SpatialDictationEngine()
        val result = engine.processUtterance("delete last word")
        assertFalse(result.applied)
        assertEquals("", engine.committedText)
    }

    @Test
    fun deleteLastSentenceRemovesOnlyFinalSentence() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("first sentence period second sentence period third sentence period")
        val result = engine.processUtterance("delete last sentence")
        assertTrue(result.applied)
        assertEquals("First sentence. Second sentence.", engine.committedText)
    }

    @Test
    fun deleteLastSentenceRemovesUnterminatedFinalSentence() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("first sentence period second sentence")
        engine.processUtterance("delete last sentence")
        assertEquals("First sentence.", engine.committedText)
    }

    @Test
    fun deleteLastSentenceClearsSingleUnpunctuatedSentence() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("delete last sentence")
        assertEquals("", engine.committedText)
    }

    @Test
    fun selectAllThenDictationReplacesEverythingAndIsUndoable() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val selectResult = engine.processUtterance("select all")
        assertTrue(selectResult.applied)
        assertTrue(engine.state.value.isAllSelected)
        assertEquals("Hello world", engine.state.value.selectedText)

        engine.processUtterance("goodbye")
        assertEquals("Goodbye", engine.committedText)
        assertFalse(engine.state.value.isAllSelected)
        assertTrue(engine.undo())
        assertEquals("Hello world", engine.committedText)
    }

    @Test
    fun clearAllEmptiesTextAndCanBeUndone() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val result = engine.processUtterance("clear all")
        assertTrue(result.applied)
        assertEquals("", engine.committedText)
        assertFalse(engine.clearAll())
        assertTrue(engine.undo())
        assertEquals("Hello world", engine.committedText)
    }

    @Test
    fun clearAllOnEmptyDocumentIsNoOp() {
        val engine = SpatialDictationEngine()
        val result = engine.processUtterance("clear all")
        assertFalse(result.applied)
        assertEquals("", engine.committedText)
    }

    @Test
    fun capitalizeThatUppercasesLastWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val result = engine.processUtterance("capitalize that")
        assertTrue(result.applied)
        assertEquals("Hello World", engine.committedText)
    }

    @Test
    fun capitalizeThatWorksBeforeTrailingPunctuation() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world period")
        engine.processUtterance("capitalize that")
        assertEquals("Hello World.", engine.committedText)
    }

    @Test
    fun capitalizeThatOnEmptyDocumentIsNoOp() {
        val engine = SpatialDictationEngine()
        val result = engine.processUtterance("capitalize that")
        assertFalse(result.applied)
        assertEquals("", engine.committedText)
    }

    @Test
    fun allCapsConvertsExistingWordInPlace() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("open the api gateway")
        val result = engine.processUtterance("all caps api")
        assertTrue(result.applied)
        assertEquals("Open the API gateway", engine.committedText)
    }

    @Test
    fun allCapsAppendsUppercaseWordWhenAbsent() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("send to")
        val result = engine.processUtterance("all caps api")
        assertTrue(result.applied)
        assertEquals("Send to API", engine.committedText)
    }

    @Test
    fun allCapsThatUppercasesLastWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("all caps that")
        assertEquals("Hello WORLD", engine.committedText)
    }

    @Test
    fun inlineAllCapsWithinUtteranceUppercasesNextWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("send all caps api now")
        assertEquals("Send API now", engine.committedText)
    }

    @Test
    fun replaceOldWithNewEditsText() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val result = engine.processUtterance("replace world with team")
        assertTrue(result.applied)
        assertEquals("Hello team", engine.committedText)
    }

    @Test
    fun replaceOnlyMatchesWholeWords() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello cat concatenate")
        engine.processUtterance("replace cat with dog")
        assertEquals("Hello dog concatenate", engine.committedText)
    }

    @Test
    fun replaceHandlesMultiwordPhrase() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("send the weekly report now")
        engine.processUtterance("replace weekly report with daily summary")
        assertEquals("Send the daily summary now", engine.committedText)
    }

    @Test
    fun replaceIsCaseInsensitiveAndPreservesReplacementCasing() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("replace WORLD with Team")
        assertEquals("Hello Team", engine.committedText)
    }

    @Test
    fun replaceWithoutMatchReportsFailureAndLeavesTextIntact() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val result = engine.processUtterance("replace mars with venus")
        assertFalse(result.applied)
        assertEquals("Hello world", engine.committedText)
        assertNotNull(result.message)
        assertTrue(result.message!!.contains("No matching"))
    }

    @Test
    fun insertBeforeWordPlacesSubsequentDictationBeforeAnchor() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val position = engine.processUtterance("insert before world")
        assertTrue(position.applied)
        assertEquals(6, engine.state.value.insertCursorIndex)

        engine.processUtterance("big")
        assertEquals("Hello big world", engine.committedText)
    }

    @Test
    fun insertBeforeKeepsMultipleWordsInDictationOrder() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("insert before world")
        engine.processUtterance("big")
        engine.processUtterance("very")
        assertEquals("Hello big very world", engine.committedText)
    }

    @Test
    fun insertAfterWordInsertsFollowingDictationAfterAnchor() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("insert after hello")
        engine.processUtterance("big")
        assertEquals("Hello big world", engine.committedText)
    }

    @Test
    fun goToEndClearsInsertCursorAndAppendsAtEnd() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("insert before world")
        assertNotNull(engine.state.value.insertCursorIndex)
        val result = engine.processUtterance("go to end")
        assertTrue(result.applied)
        assertNull(engine.state.value.insertCursorIndex)
        engine.processUtterance("now")
        assertEquals("Hello world now", engine.committedText)
    }

    @Test
    fun insertTextBeforeInOneCommandEditsInPlace() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val result = engine.processUtterance("insert big before world")
        assertTrue(result.applied)
        assertEquals("Hello big world", engine.committedText)
        assertNull(engine.state.value.insertCursorIndex)
    }

    @Test
    fun insertTextAfterInOneCommandAppendsAfterAnchor() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("insert big after world")
        assertEquals("Hello world big", engine.committedText)
    }

    @Test
    fun insertBeforeMissingAnchorFailsWithoutChange() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        val result = engine.processUtterance("insert before missing")
        assertFalse(result.applied)
        assertEquals("Hello world", engine.committedText)
        assertNull(engine.state.value.insertCursorIndex)
        assertNotNull(result.message)
        assertTrue(result.message!!.contains("Could not find"))
    }

    // ── Smart code / tech modes ──────────────────────────────────────────────

    @Test
    fun camelCaseSpokenCommandProducesCamelIdentifier() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("camel case user profile")
        assertEquals("userProfile", engine.committedText)
    }

    @Test
    fun snakeCaseSpokenCommandProducesSnakeIdentifier() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("snake case frame rate")
        assertEquals("frame_rate", engine.committedText)
    }

    @Test
    fun pascalKebabAndScreamingSnakeCommandsTransformWords() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("pascal case user profile")
        assertEquals("UserProfile", engine.committedText)

        val kebab = SpatialDictationEngine()
        kebab.processUtterance("kebab case frame rate")
        assertEquals("frame-rate", kebab.committedText)

        val screaming = SpatialDictationEngine()
        screaming.processUtterance("screaming snake case max retry count")
        assertEquals("MAX_RETRY_COUNT", screaming.committedText)

        val constant = SpatialDictationEngine()
        constant.processUtterance("constant case api base url")
        assertEquals("API_BASE_URL", constant.committedText)
    }

    @Test
    fun caseCommandStopsAtSpokenPunctuation() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("camel case user profile period")
        assertEquals("userProfile.", engine.committedText)
    }

    @Test
    fun codeCamelModeJoinsPlainWordsIntoCamelCase() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.CODE_CAMEL)
        engine.processUtterance("user profile")
        assertEquals("userProfile", engine.committedText)
        assertEquals(DictationMode.CODE_CAMEL, engine.mode)
    }

    @Test
    fun codeSnakeModeJoinsPlainWordsIntoSnakeCase() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.CODE_SNAKE)
        engine.processUtterance("frame rate")
        assertEquals("frame_rate", engine.committedText)
        engine.processUtterance("max retry")
        assertEquals("frame_rate_max_retry", engine.committedText)
    }

    @Test
    fun codeCamelModeConvertsOpenParenArrowAndSemicolon() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.CODE_CAMEL)
        engine.processUtterance("open paren user profile close paren arrow value semicolon")
        assertEquals("(userProfile)->value;", engine.committedText)
    }

    @Test
    fun codeSnakeModeConvertsParensAndSemicolon() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.CODE_SNAKE)
        engine.processUtterance("open paren frame rate close paren semicolon")
        assertEquals("(frame_rate);", engine.committedText)
    }

    @Test
    fun codeModeSpokenDashBecomesHyphen() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.CODE_SNAKE)
        engine.processUtterance("frame dash rate")
        assertEquals("frame-rate", engine.committedText)
    }

    @Test
    fun terminalModeKeepsSpacesAndConvertsArrowAndSemicolon() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.TERMINAL)
        engine.processUtterance("git status arrow origin semicolon")
        assertEquals("git status -> origin;", engine.committedText)
    }

    @Test
    fun terminalModeDoesNotAutoCapitalize() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.TERMINAL)
        engine.processUtterance("hello world")
        assertEquals("hello world", engine.committedText)
    }

    @Test
    fun proseModeLeavesTechWordArrowAsLiteralWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("the arrow points north")
        assertEquals("The arrow points north", engine.committedText)
    }

    // ── Interim / partial hypothesis preview ─────────────────────────────────

    @Test
    fun interimHypothesisDoesNotMutateCommittedTextOrHistory() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        val before = engine.state.value
        engine.updateInterim("wor")
        val after = engine.state.value

        assertEquals("Hello", after.committedText)
        assertEquals("wor", after.interimText)
        assertEquals("Hello wor", after.displayText)
        assertTrue(after.hasInterim)
        assertEquals(before.wordCount, after.wordCount)
        assertEquals(before.characterCount, after.characterCount)
        assertEquals(before.undoDepth, after.undoDepth)
        assertTrue(after.revision > before.revision)
    }

    @Test
    fun repeatedIdenticalInterimDoesNotBumpRevision() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.updateInterim("world")
        val revision = engine.state.value.revision
        engine.updateInterim("world")
        assertEquals(revision, engine.state.value.revision)
    }

    @Test
    fun interimUpdatesReplaceEachOtherWithoutFlicker() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.updateInterim("w")
        assertEquals("Hello w", engine.state.value.displayText)
        engine.updateInterim("wo")
        assertEquals("Hello wo", engine.state.value.displayText)
        engine.updateInterim("wor")
        assertEquals("Hello wor", engine.state.value.displayText)
        engine.updateInterim("world")
        assertEquals("Hello world", engine.state.value.displayText)
        assertEquals("Hello", engine.committedText)
        assertEquals(1, engine.state.value.undoDepth)
    }

    @Test
    fun interimPreviewFormatsSpokenPunctuation() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.updateInterim("world period")
        val state = engine.state.value
        assertEquals("world.", state.interimText)
        assertEquals("Hello world.", state.displayText)
        assertEquals("Hello", state.committedText)
    }

    @Test
    fun interimPreviewRespectsAutoCapitalizationContext() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello period")
        engine.updateInterim("next")
        val state = engine.state.value
        assertEquals("Next", state.interimText)
        assertEquals("Hello. Next", state.displayText)
        assertEquals("Hello.", state.committedText)
    }

    @Test
    fun commitInterimCommitsHypothesisAndClearsPreview() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.updateInterim("world period")
        val result = engine.commitInterim()
        assertTrue(result.applied)
        assertEquals("Hello world.", engine.committedText)
        assertEquals("", engine.interimText)
        assertEquals("Hello world.", engine.displayText)
        assertFalse(engine.state.value.hasInterim)
        assertEquals(2, engine.state.value.undoDepth)
    }

    @Test
    fun commitInterimWithoutPartialIsNoOp() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        val result = engine.commitInterim()
        assertFalse(result.applied)
        assertEquals("Hello", engine.committedText)
        assertEquals("No interim hypothesis", result.message)
    }

    @Test
    fun clearInterimDropsPreviewOnly() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.updateInterim("wor")
        assertEquals("Hello wor", engine.displayText)
        engine.clearInterim()
        val state = engine.state.value
        assertEquals("Hello", state.committedText)
        assertEquals("", state.interimText)
        assertEquals("Hello", state.displayText)
        assertFalse(state.hasInterim)
        assertEquals(1, state.undoDepth)
    }

    @Test
    fun interimWorksInCodeMode() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.CODE_CAMEL)
        engine.updateInterim("user profile")
        assertEquals("userProfile", engine.state.value.interimText)
        assertEquals("userProfile", engine.state.value.displayText)
        assertEquals("", engine.committedText)
    }

    @Test
    fun finalUtteranceClearsStaleInterimPreview() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        engine.updateInterim("stale")
        engine.processUtterance("fresh")
        assertEquals("Hello fresh", engine.committedText)
        assertEquals("", engine.interimText)
        assertEquals("Hello fresh", engine.displayText)
    }

    // ── History, telemetry, mode and lifecycle ───────────────────────────────

    @Test
    fun undoAndRedoSnapshotsRestoreTextInOrder() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("one two")
        engine.processUtterance("three")
        assertEquals("One two three", engine.committedText)

        assertTrue(engine.undo())
        assertEquals("One two", engine.committedText)
        assertTrue(engine.undo())
        assertEquals("", engine.committedText)
        assertFalse(engine.canUndo)
        assertFalse(engine.undo())

        assertTrue(engine.redo())
        assertEquals("One two", engine.committedText)
        assertTrue(engine.redo())
        assertEquals("One two three", engine.committedText)
        assertFalse(engine.canRedo)
    }

    @Test
    fun undoHistoryDepthIsCappedAtFiftySnapshots() {
        val engine = SpatialDictationEngine()
        for (index in 1..60) {
            engine.processUtterance("word$index")
        }
        assertEquals(50, SpatialDictationEngine.MAX_HISTORY_DEPTH)
        assertEquals(50, engine.state.value.undoDepth)
        assertTrue(engine.canUndo)

        var undone = 0
        while (engine.undo()) undone++
        assertEquals(50, undone)
        assertEquals(10, engine.state.value.wordCount)
        assertEquals(50, engine.state.value.redoDepth)
        assertTrue(engine.redo())
        assertEquals(11, engine.state.value.wordCount)
    }

    @Test
    fun wordAndCharacterCountTelemetryTracksCommittedText() {
        val engine = SpatialDictationEngine()
        assertEquals(0, engine.state.value.wordCount)
        assertEquals(0, engine.state.value.characterCount)

        engine.processUtterance("hello world")
        assertEquals(2, engine.state.value.wordCount)
        assertEquals(11, engine.state.value.characterCount)

        engine.processUtterance("period")
        assertEquals(2, engine.state.value.wordCount)
        assertEquals(12, engine.state.value.characterCount)

        engine.processUtterance("delete last word")
        assertEquals(1, engine.state.value.wordCount)
        assertEquals(5, engine.state.value.characterCount)
    }

    @Test
    fun codeIdentifierTelemetryCountsAsSingleWord() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("camel case user profile")
        assertEquals("userProfile", engine.committedText)
        assertEquals(1, engine.state.value.wordCount)
        assertEquals("userProfile".length, engine.state.value.characterCount)
    }

    @Test
    fun modeSwitchingDoesNotAlterTextOrHistory() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello")
        val undoDepthBefore = engine.state.value.undoDepth
        engine.setMode(DictationMode.CODE_SNAKE)
        val state = engine.state.value
        assertEquals("Hello", state.committedText)
        assertEquals(DictationMode.CODE_SNAKE, state.mode)
        assertEquals("mode:code_snake", state.lastCommand)
        assertEquals(undoDepthBefore, state.undoDepth)

        val revision = state.revision
        engine.setMode(DictationMode.CODE_SNAKE)
        assertEquals(revision, engine.state.value.revision)
    }

    @Test
    fun resetClearsTextHistoryAndInterimButKeepsModeByDefault() {
        val engine = SpatialDictationEngine()
        engine.setMode(DictationMode.CODE_CAMEL)
        engine.processUtterance("user profile")
        engine.updateInterim("next")
        engine.reset()

        val state = engine.state.value
        assertEquals("", state.committedText)
        assertEquals("", state.interimText)
        assertEquals("", state.displayText)
        assertEquals(0, state.undoDepth)
        assertEquals(0, state.redoDepth)
        assertFalse(state.canUndo)
        assertFalse(state.canRedo)
        assertFalse(state.isAllSelected)
        assertNull(state.insertCursorIndex)
        assertEquals(DictationMode.CODE_CAMEL, state.mode)

        engine.reset(keepMode = false)
        assertEquals(DictationMode.PROSE, engine.mode)
    }

    @Test
    fun stateFlowIsExposedAndReflectsLifecycle() {
        val engine = SpatialDictationEngine()
        val flow: StateFlow<DictationState> = engine.state
        assertSame(flow, engine.state)
        assertEquals(DictationState().committedText, flow.value.committedText)

        engine.processUtterance("hello")
        assertEquals("Hello", flow.value.committedText)
        assertEquals("transcribe", flow.value.lastCommand)
        assertEquals("hello", flow.value.lastUtterance)

        engine.updateInterim("there")
        assertEquals("Hello there", flow.value.displayText)
        engine.clearInterim()
        assertEquals("Hello", flow.value.displayText)
    }

    @Test
    fun multipleCommandsCanBeInterleavedAcrossModes() {
        val engine = SpatialDictationEngine()
        engine.processUtterance("hello world")
        engine.processUtterance("replace world with team")
        engine.processUtterance("capitalize that")
        engine.processUtterance("period")
        assertEquals("Hello Team.", engine.committedText)

        engine.processUtterance("scratch that")
        assertEquals("Hello Team", engine.committedText)
        engine.processUtterance("delete last word")
        assertEquals("Hello", engine.committedText)
    }
}
