package com.bloodaura.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceStreamChunkerTest {

    @Test
    fun emitsFirstClauseAtCommaForImmediateTts() {
        val chunker = SentenceStreamChunker()
        assertTrue(chunker.feedToken("Sure").isEmpty())
        assertEquals(listOf("Sure,"), chunker.feedToken(","))
        assertTrue(chunker.feedToken(" opening Chrome").isEmpty())
        assertEquals(listOf("opening Chrome now."), chunker.feedToken(" now."))
        assertNull(chunker.flush())
    }

    @Test
    fun splitsStreamingTokensAtSentenceBoundaries() {
        val chunker = SentenceStreamChunker()
        val out = mutableListOf<String>()
        listOf("Hello", " there.", " How", " are", " you", "?", " I", " am", " Aura.").forEach { token ->
            out += chunker.feedToken(token)
        }
        assertEquals(listOf("Hello there.", "How are you?", "I am Aura."), out)
        assertNull(chunker.flush())
    }

    @Test
    fun handlesMultipleSentencesInsideOneToken() {
        val chunks = SentenceStreamChunker.split("Done. Opened YouTube on the left!")
        assertEquals(listOf("Done.", "Opened YouTube on the left!"), chunks)
    }

    @Test
    fun doesNotSplitDecimals() {
        val chunker = SentenceStreamChunker()
        val out = mutableListOf<String>()
        listOf("It costs 3", ".5 dollars", " today.").forEach { out += chunker.feedToken(it) }
        assertEquals(listOf("It costs 3.5 dollars today."), out)
    }

    @Test
    fun handlesCjkPunctuationWithoutSpaces() {
        val chunker = SentenceStreamChunker()
        assertEquals(listOf("好的，"), chunker.feedToken("好的，"))
        assertEquals(listOf("我来打开浏览器。"), chunker.feedToken("我来打开浏览器。"))
        assertEquals(listOf("没有问题！"), chunker.feedToken("没有问题！"))
    }

    @Test
    fun enforcesMaxChunkLengthForPunctuationlessText() {
        val config = SentenceChunkerConfig(maxChunkChars = 60, softMaxChars = 30)
        val chunker = SentenceStreamChunker(config)
        val text = (1..30).joinToString(" ") { "word$it" }
        val chunks = mutableListOf<String>()
        chunks += chunker.feedToken(text)
        chunker.flush()?.let { chunks += it }
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= config.maxChunkChars })
        assertEquals(text.split(Regex("\\s+")).filter { it.isNotEmpty() }, chunks.joinToString(" ").split(Regex("\\s+")).filter { it.isNotEmpty() })
    }

    @Test
    fun flushReturnsRemainingPartialTextAndResets() {
        val chunker = SentenceStreamChunker()
        assertTrue(chunker.feedToken("partial answer without end").isEmpty())
        assertEquals("partial answer without end", chunker.flush())
        assertNull(chunker.flush())
        assertTrue(chunker.isEmpty)
    }

    @Test
    fun avoidsSplittingInsideUnspacedWords() {
        val chunker = SentenceStreamChunker()
        assertTrue(chunker.feedToken("Hello.World").isEmpty())
        assertEquals(listOf("Hello.World."), chunker.feedToken("."))
    }

    @Test
    fun shortAcknowledgmentAtEndOfBufferSpeaksImmediately() {
        val chunker = SentenceStreamChunker()
        assertEquals(listOf("Hi."), chunker.feedToken("Hi."))
        assertEquals(listOf("Yes!"), chunker.feedToken(" Yes!"))
    }

    @Test
    fun splitCompletesWholeText() {
        val chunks = SentenceStreamChunker.split("First sentence. Second clause, with a comma: and a colon. Final part")
        assertTrue(chunks.first() == "First sentence.")
        assertEquals("Final part", chunks.last())
        assertTrue(chunks.size >= 3)
    }

    @Test
    fun latePunctuationDoesNotBypassMaxChunkLength() {
        val config = SentenceChunkerConfig(maxChunkChars = 20, softMaxChars = 10)
        val chunker = SentenceStreamChunker(config)
        val chunks = mutableListOf<String>()
        chunks += chunker.feedToken("alpha beta gamma delta, epsilon.")
        chunker.flush()?.let { chunks += it }

        assertEquals(listOf("alpha beta gamma", "delta, epsilon."), chunks)
        assertTrue(chunks.all { it.length <= config.maxChunkChars })
    }

    @Test
    fun longSingleTokenIsCappedWithoutLosingWords() {
        val config = SentenceChunkerConfig()
        val text = "word ".repeat(60) + "done."
        val chunks = SentenceStreamChunker.split(text, config)

        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= config.maxChunkChars })
        assertEquals(
            text.split(Regex("\\s+")).filter { it.isNotEmpty() },
            chunks.joinToString(" ").split(Regex("\\s+")).filter { it.isNotEmpty() },
        )
    }
}
