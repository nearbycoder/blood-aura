package com.bloodaura.workspace.devtools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SpatialLogStreamAnalyzerTest {

    companion object {
        private val REF_TIME: Long = Instant.parse("2026-12-27T00:00:00Z").toEpochMilli()
    }

    private fun analyzer(
        capacity: Int = 100,
        clock: () -> Long = { REF_TIME },
        burstThreshold: Int = SpatialLogStreamAnalyzer.DEFAULT_BURST_THRESHOLD,
        burstWindowMs: Long = SpatialLogStreamAnalyzer.DEFAULT_BURST_WINDOW_MS,
        maxClusters: Int = SpatialLogStreamAnalyzer.DEFAULT_MAX_CLUSTERS,
    ): SpatialLogStreamAnalyzer = SpatialLogStreamAnalyzer(
        capacity = capacity,
        clock = clock,
        burstThreshold = burstThreshold,
        burstWindowMs = burstWindowMs,
        maxClusters = maxClusters,
    )

    private fun errorJson(
        ts: Long,
        tag: String = "Burst",
        msg: String = "boom",
        level: String = "error",
    ): String = """{"ts":$ts,"level":"$level","tag":"$tag","msg":"$msg"}"""

    private fun exceptionJson(
        ts: Long,
        tag: String = "VoiceOrch",
        exception: String = "java.lang.IllegalStateException: audio underrun",
        frame: String = "com.bloodaura.voice.Pipeline.tick(Pipeline.kt:77)",
    ): String = """{"ts":$ts,"level":"error","tag":"$tag","msg":"$exception","stack":"\tat $frame"}"""

    // ── LogLineParser: threadtime ───────────────────────────────────────────

    @Test
    fun parseThreadTime_extractsAllFields() {
        val line = "12-26 23:14:08.123  1234  5678 E BloodXrHost: Frame spike"
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(LogLineFormat.THREADTIME, entry.format)
        assertEquals(Instant.parse("2026-12-26T23:14:08.123Z").toEpochMilli(), entry.timestampMs)
        assertEquals(LogSeverity.ERROR, entry.severity)
        assertEquals("BloodXrHost", entry.tag)
        assertEquals("Frame spike", entry.message)
        assertEquals(1234, entry.pid ?: -1)
        assertEquals(5678, entry.tid ?: -1)
        assertEquals(line, entry.raw)
        assertNull(entry.exceptionClass)
        assertNull(entry.topFrame)
        assertEquals(0L, entry.id)
    }

    @Test
    fun parseThreadTime_mapsEveryLogcatSeverity() {
        val levels = listOf(
            'V' to LogSeverity.VERBOSE,
            'D' to LogSeverity.DEBUG,
            'I' to LogSeverity.INFO,
            'W' to LogSeverity.WARN,
            'E' to LogSeverity.ERROR,
            'A' to LogSeverity.ASSERT,
            'F' to LogSeverity.ASSERT,
        )
        for ((code, expected) in levels) {
            val line = "12-26 23:14:08.123  10  20 $code Tag: message"
            assertEquals(expected, LogLineParser.parse(line, REF_TIME).severity)
        }
    }

    @Test
    fun parseThreadTime_preservesColonsInMessageAndTrimsTag() {
        val line = "12-26 23:14:08.123  1  2 I My Tag : key:value:tail"
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(LogLineFormat.THREADTIME, entry.format)
        assertEquals("My Tag", entry.tag)
        assertEquals("key:value:tail", entry.message)
    }

    @Test
    fun parseThreadTime_acceptsNoSpaceAfterColonAndLeadingWhitespace() {
        val line = "  12-26 23:14:08.123  1  2 W Net:Cut"
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals("Net", entry.tag)
        assertEquals("Cut", entry.message)
        assertEquals(line, entry.raw)
    }

    @Test
    fun parseThreadTime_invalidDateFallsBackToSuppliedTimestamp() {
        val line = "13-40 25:99:99.000  1  2 E BadDate: still parsed"
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(LogLineFormat.THREADTIME, entry.format)
        assertEquals(REF_TIME, entry.timestampMs)
        assertEquals("BadDate", entry.tag)
        assertEquals("still parsed", entry.message)
    }

    @Test
    fun parseThreadTime_missingYearUsesFallbackYear() {
        val line = "01-02 03:04:05.006  7  8 D Clock: tick"
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(Instant.parse("2026-01-02T03:04:05.006Z").toEpochMilli(), entry.timestampMs)
    }

    // ── LogLineParser: JSON ─────────────────────────────────────────────────

    @Test
    fun parseJson_extractsStructuredFields() {
        val line = """{"ts":1766790848123,"level":"error","tag":"VoiceOrch","msg":"STT timeout","pid":42,"tid":7,"session":"abc"}"""
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(LogLineFormat.JSON, entry.format)
        assertEquals(1766790848123L, entry.timestampMs)
        assertEquals(LogSeverity.ERROR, entry.severity)
        assertEquals("VoiceOrch", entry.tag)
        assertEquals("STT timeout", entry.message)
        assertEquals(42, entry.pid ?: -1)
        assertEquals(7, entry.tid ?: -1)
        assertEquals(line, entry.raw)
        assertEquals("abc", entry.fields["session"])
    }

    @Test
    fun parseJson_epochSecondsAreConvertedToMillis() {
        val entry = LogLineParser.parse(
            """{"ts":1700000000,"level":"info","tag":"T","msg":"seconds"}""",
            REF_TIME,
        )
        assertEquals(1_700_000_000_000L, entry.timestampMs)
    }

    @Test
    fun parseJson_isoZTimestampIsParsed() {
        val entry = LogLineParser.parse(
            """{"ts":"2026-12-26T23:14:08.123Z","level":"warn","tag":"T","msg":"iso"}""",
            REF_TIME,
        )
        assertEquals(Instant.parse("2026-12-26T23:14:08.123Z").toEpochMilli(), entry.timestampMs)
        assertEquals(LogSeverity.WARN, entry.severity)
    }

    @Test
    fun parseJson_spaceSeparatedTimestampIsTreatedAsUtcLocal() {
        val entry = LogLineParser.parse(
            """{"timestamp":"2026-12-26 23:14:08.123","severity":"DEBUG","logger":"Render","message":"late"}""",
            REF_TIME,
        )
        assertEquals(Instant.parse("2026-12-26T23:14:08.123Z").toEpochMilli(), entry.timestampMs)
        assertEquals(LogSeverity.DEBUG, entry.severity)
        assertEquals("Render", entry.tag)
        assertEquals("late", entry.message)
    }

    @Test
    fun parseJson_aliasesForLevelTagMessageProcessAndThread() {
        val entry = LogLineParser.parse(
            """{"time":1700000000000,"lvl":"warning","component":"Scene","text":"frame late","process":99,"thread":3}""",
            REF_TIME,
        )
        assertEquals(1_700_000_000_000L, entry.timestampMs)
        assertEquals(LogSeverity.WARN, entry.severity)
        assertEquals("Scene", entry.tag)
        assertEquals("frame late", entry.message)
        assertEquals(99, entry.pid ?: -1)
        assertEquals(3, entry.tid ?: -1)
    }

    @Test
    fun parseJson_missingOptionalFieldsUseSafeDefaults() {
        val entry = LogLineParser.parse("""{"foo":"bar"}""", REF_TIME)
        assertEquals(LogLineFormat.JSON, entry.format)
        assertEquals(REF_TIME, entry.timestampMs)
        assertEquals(LogSeverity.INFO, entry.severity)
        assertEquals(LogLineParser.TAG_JSON, entry.tag)
        assertEquals("", entry.message)
        assertNull(entry.pid)
        assertNull(entry.tid)
        assertEquals("bar", entry.fields["foo"])
    }

    @Test
    fun parseJson_decodesEscapesAndUnicode() {
        val line = """{"ts":1700000000000,"level":"ERROR","tag":"Json\"Tag","msg":"boom\nline2\t\u263A"}"""
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals("Json\"Tag", entry.tag)
        assertEquals("boom\nline2\t\u263A", entry.message)
    }

    @Test
    fun parseJson_falseFatalMapsToAssert() {
        val entry = LogLineParser.parse(
            """{"ts":1700000000000,"level":"FATAL","tag":"T","msg":"crash"}""",
            REF_TIME,
        )
        assertEquals(LogSeverity.ASSERT, entry.severity)
    }

    @Test
    fun parseJson_malformedFallsBackToPlainWithoutThrowing() {
        val line = """{"ts":123,"level":"error","tag":"""
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(LogLineFormat.PLAIN, entry.format)
        assertEquals(line, entry.raw)
        assertEquals(line, entry.message)
        assertEquals(REF_TIME, entry.timestampMs)
        assertEquals(LogLineParser.TAG_PLAIN, entry.tag)
    }

    @Test
    fun parseJson_arrayLineFallsBackToPlain() {
        val line = """[1,2,3]"""
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(LogLineFormat.PLAIN, entry.format)
        assertEquals(line, entry.message)
    }

    // ── LogLineParser: plain + exceptions ───────────────────────────────────

    @Test
    fun parsePlain_preservesRawLineExactly() {
        val line = "  free-form diagnostic line  "
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals(LogLineFormat.PLAIN, entry.format)
        assertEquals(line, entry.raw)
        assertEquals(line, entry.message)
        assertEquals(LogSeverity.INFO, entry.severity)
        assertEquals(LogLineParser.TAG_PLAIN, entry.tag)
        assertEquals(REF_TIME, entry.timestampMs)
        assertNull(entry.pid)
        assertNull(entry.tid)
    }

    @Test
    fun parsePlain_blankLineDoesNotThrow() {
        val entry = LogLineParser.parse("", REF_TIME)
        assertEquals(LogLineFormat.PLAIN, entry.format)
        assertEquals("", entry.raw)
        assertEquals("", entry.message)
    }

    @Test
    fun parsePlain_extractsInlineException() {
        val line = "java.lang.IllegalStateException: boom"
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals("java.lang.IllegalStateException", entry.exceptionClass)
        assertNull(entry.topFrame)
        assertEquals(LogLineFormat.PLAIN, entry.format)
    }

    @Test
    fun extractException_readsCausedByHeaderAndTopFrame() {
        val text = "Caused by: java.io.IOException: disk full\n" +
            "\tat com.bloodaura.io.Disk.write(Disk.kt:42)\n" +
            "\tat com.bloodaura.io.Main.run(Main.kt:10)"
        val signature = LogLineParser.extractException(text)
        assertNotNull(signature)
        assertEquals("java.io.IOException", signature?.className)
        assertEquals("com.bloodaura.io.Disk.write(Disk.kt:42)", signature?.topFrame)
        assertEquals("disk full", signature?.detail)
    }

    @Test
    fun extractException_handlesExceptionInThreadPrefix() {
        val text = "Exception in thread \"main\" java.lang.NullPointerException: nope\n" +
            "\tat com.foo.Bar.baz(Bar.kt:7)"
        val signature = LogLineParser.extractException(text)
        assertEquals("java.lang.NullPointerException", signature?.className)
        assertEquals("com.foo.Bar.baz(Bar.kt:7)", signature?.topFrame)
        assertEquals("nope", signature?.detail)
    }

    @Test
    fun extractException_handlesNestedKotlinClassAndSuspendFrame() {
        val text = "kotlinx.coroutines.TimeoutCancellationException: timed out\n" +
            "\tat com.foo.Work\$run\$1.invokeSuspend(Work.kt:12)"
        val signature = LogLineParser.extractException(text)
        assertEquals("kotlinx.coroutines.TimeoutCancellationException", signature?.className)
        assertEquals("com.foo.Work\$run\$1.invokeSuspend(Work.kt:12)", signature?.topFrame)
    }

    @Test
    fun extractException_headerOnlyLeavesTopFrameNull() {
        val signature = LogLineParser.extractException("java.lang.IllegalArgumentException: bad input")
        assertEquals("java.lang.IllegalArgumentException", signature?.className)
        assertNull(signature?.topFrame)
        assertEquals("bad input", signature?.detail)
    }

    @Test
    fun extractException_nonExceptionTextReturnsNull() {
        assertNull(LogLineParser.extractException("Frame spike at the bridge"))
        assertNull(LogLineParser.extractException(""))
    }

    @Test
    fun extractException_stackFramesWithoutHeaderReturnNull() {
        assertNull(LogLineParser.extractException("\tat com.foo.Bar.baz(Bar.kt:1)"))
    }

    @Test
    fun extractException_stripsJpmsModulePrefix() {
        val text = "java.base/java.lang.IllegalStateException: x\n" +
            "\tat java.base/java.lang.Thread.run(Thread.java:840)"
        val signature = LogLineParser.extractException(text)
        assertEquals("java.lang.IllegalStateException", signature?.className)
        assertTrue(signature?.topFrame.orEmpty().endsWith("java.lang.Thread.run(Thread.java:840)"))
    }

    @Test
    fun parseJson_stackFieldExtractsExceptionAndFrame() {
        val line = """{"ts":1700000000000,"level":"error","tag":"Net","msg":"request failed","stack":"java.io.IOException: reset\n\tat com.bloodaura.net.Client.get(Client.kt:88)"}"""
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals("java.io.IOException", entry.exceptionClass)
        assertEquals("com.bloodaura.net.Client.get(Client.kt:88)", entry.topFrame)
        assertTrue(entry.stackTrace.orEmpty().contains("Client.kt:88"))
    }

    @Test
    fun parseJson_exceptionAndTopFrameFieldsAreHonored() {
        val line = """{"ts":1700000000000,"level":"error","tag":"X","msg":"failed","exception":"com.foo.CustomException: bad","topFrame":"com.foo.Bar.run(Bar.kt:3)"}"""
        val entry = LogLineParser.parse(line, REF_TIME)
        assertEquals("com.foo.CustomException", entry.exceptionClass)
        assertEquals("com.foo.Bar.run(Bar.kt:3)", entry.topFrame)
    }

    @Test
    fun exceptionSignature_handlesCausedByAfterOuterHeader() {
        val text = "com.foo.OuterException: outer\n" +
            "Caused by: java.io.IOException: inner\n" +
            "\tat com.foo.Inner.read(Inner.kt:5)"
        val signature = LogLineParser.extractException(text)
        assertEquals("com.foo.OuterException", signature?.className)
        assertEquals("com.foo.Inner.read(Inner.kt:5)", signature?.topFrame)
        assertEquals("outer", signature?.detail)
    }

    // ── Analyzer: buffer, state, ingest ─────────────────────────────────────

    @Test
    fun initial_stateIsEmptyAndDefaultsTo5000Capacity() {
        assertEquals(5_000, SpatialLogStreamAnalyzer.DEFAULT_CAPACITY)
        assertEquals(10, SpatialLogStreamAnalyzer.DEFAULT_BURST_THRESHOLD)
        assertEquals(10_000L, SpatialLogStreamAnalyzer.DEFAULT_BURST_WINDOW_MS)
        val state = analyzer().state.value
        assertTrue(state.entries.isEmpty())
        assertFalse(state.hasEntries)
        assertFalse(state.hasActiveFilter)
        assertEquals(0, state.bufferedCount)
        assertEquals(0L, state.totalIngested)
        assertEquals(0L, state.totalDropped)
        assertEquals(0, state.errorCount)
        assertEquals(0L, state.totalErrorCount)
        assertTrue(state.clusters.isEmpty())
        assertTrue(state.burstAlerts.isEmpty())
        assertTrue(state.bookmarks.isEmpty())
        assertNull(state.queryError)
        assertEquals(0L, state.lastIngestedAtMs)
    }

    @Test
    fun ringBuffer_keepsNewestEntriesAndCountsDrops() {
        val engine = analyzer(capacity = 3)
        for (i in 0 until 5) {
            engine.ingestLine("plain $i", REF_TIME)
        }
        val state = engine.state.value
        assertEquals(3, state.bufferedCount)
        assertEquals(5L, state.totalIngested)
        assertEquals(2L, state.totalDropped)
        assertEquals(listOf("plain 2", "plain 3", "plain 4"), state.entries.map { it.message })
        assertEquals(listOf(3L, 4L, 5L), state.entries.map { it.id })
    }

    @Test
    fun ingestLine_blankLineIsIgnoredAndReturnsNull() {
        val engine = analyzer()
        assertNull(engine.ingestLine("   ", REF_TIME))
        assertNull(engine.ingestLine("", REF_TIME))
        assertEquals(0L, engine.state.value.totalIngested)
        assertTrue(engine.state.value.entries.isEmpty())
    }

    @Test
    fun ingestLines_splitsCrLfSkipsBlanksAndCoalescesState() {
        val engine = analyzer()
        val entries = engine.ingestLines("one\r\n\n  \ntwo\rthree", REF_TIME)
        assertEquals(3, entries.size)
        assertEquals(listOf("one", "two", "three"), entries.map { it.message })
        assertEquals(3L, engine.state.value.totalIngested)
        assertEquals(3, engine.state.value.entries.size)
    }

    @Test
    fun ingestLine_usesClockAsFallbackTimestampForPlainLines() {
        val engine = analyzer(clock = { REF_TIME + 321L })
        val entry = engine.ingestLine("plain")
        assertEquals(REF_TIME + 321L, entry?.timestampMs)
        assertEquals(REF_TIME + 321L, engine.state.value.lastIngestedAtMs)
    }

    @Test
    fun ingestLine_usesReceivedAtOverrideAndParsesJsonTimestamp() {
        val engine = analyzer()
        val plain = engine.ingestLine("plain", REF_TIME - 50L)
        assertEquals(REF_TIME - 50L, plain?.timestampMs)
        val json = engine.ingestLine("""{"ts":1700000000000,"level":"info","tag":"T","msg":"m"}""", REF_TIME)
        assertEquals(1_700_000_000_000L, json?.timestampMs)
        assertEquals(1_700_000_000_000L, engine.state.value.lastIngestedAtMs)
    }

    @Test
    fun clear_resetsLogsCountersBookmarksAndClustersButKeepsFilter() {
        val engine = analyzer(capacity = 4)
        engine.setMinSeverity(LogSeverity.ERROR)
        val error = engine.ingestLine(errorJson(1_000L, msg = "boom"), REF_TIME)
        engine.ingestLine(errorJson(2_000L, msg = "boom"), REF_TIME)
        engine.bookmark(error!!.id, "note")
        engine.clear()
        val state = engine.state.value
        assertTrue(state.entries.isEmpty())
        assertEquals(0, state.bufferedCount)
        assertEquals(0L, state.totalIngested)
        assertEquals(0L, state.totalDropped)
        assertEquals(0, state.errorCount)
        assertEquals(0L, state.totalErrorCount)
        assertTrue(state.clusters.isEmpty())
        assertTrue(state.burstAlerts.isEmpty())
        assertTrue(state.bookmarks.isEmpty())
        assertEquals(0L, state.lastIngestedAtMs)
        assertEquals(LogSeverity.ERROR, state.filter.minSeverity)
        val next = engine.ingestLine("plain", REF_TIME)
        assertEquals(1L, next?.id)
        assertTrue(engine.state.value.entries.isEmpty())
    }

    // ── Analyzer: filters ───────────────────────────────────────────────────

    @Test
    fun filter_minSeverityShowsOnlyAtOrAboveThreshold() {
        val engine = analyzer()
        engine.ingestLines(
            "12-26 23:14:08.000  1  1 V Tag: v\n" +
                "12-26 23:14:08.001  1  1 D Tag: d\n" +
                "12-26 23:14:08.002  1  1 I Tag: i\n" +
                "12-26 23:14:08.003  1  1 W Tag: w\n" +
                "12-26 23:14:08.004  1  1 E Tag: e\n" +
                "12-26 23:14:08.005  1  1 A Tag: a",
            REF_TIME,
        )
        engine.setMinSeverity(LogSeverity.WARN)
        assertEquals(listOf("w", "e", "a"), engine.state.value.entries.map { it.message })
        assertEquals(LogSeverity.WARN, engine.state.value.filter.minSeverity)
    }

    @Test
    fun filter_severityRangeIsInclusiveOnBothEnds() {
        val engine = analyzer()
        engine.ingestLines(
            "12-26 23:14:08.000  1  1 V Tag: v\n" +
                "12-26 23:14:08.001  1  1 I Tag: i\n" +
                "12-26 23:14:08.002  1  1 W Tag: w\n" +
                "12-26 23:14:08.003  1  1 E Tag: e\n" +
                "12-26 23:14:08.004  1  1 A Tag: a",
            REF_TIME,
        )
        engine.setSeverityRange(LogSeverity.INFO, LogSeverity.ERROR)
        assertEquals(listOf("i", "w", "e"), engine.state.value.entries.map { it.message })
        engine.clearFilter()
        assertEquals(5, engine.state.value.entries.size)
        assertFalse(engine.state.value.hasActiveFilter)
    }

    @Test
    fun filter_tagIncludeIsCaseInsensitiveAndSupportsWildcards() {
        val engine = analyzer()
        engine.ingestLines(
            "12-26 23:14:08.000  1  1 I VoiceOrch: a\n" +
                "12-26 23:14:08.001  1  1 I BloodXrHost: b\n" +
                "12-26 23:14:08.002  1  1 I Render: c",
            REF_TIME,
        )
        engine.setTagFilter(setOf("voiceorch"))
        assertEquals(listOf("a"), engine.state.value.entries.map { it.message })
        engine.setTagFilter(setOf("*Xr*"))
        assertEquals(listOf("b"), engine.state.value.entries.map { it.message })
        engine.setTagFilter(setOf("VoiceOrch", "Render"))
        assertEquals(listOf("a", "c"), engine.state.value.entries.map { it.message })
    }

    @Test
    fun filter_tagExcludeWinsOverInclude() {
        val engine = analyzer()
        engine.ingestLines(
            "12-26 23:14:08.000  1  1 I VoiceOrch: a\n" +
                "12-26 23:14:08.001  1  1 I BloodXrHost: b\n" +
                "12-26 23:14:08.002  1  1 I Render: c",
            REF_TIME,
        )
        engine.setTagFilter(setOf("*"), setOf("voiceorch", "Render"))
        assertEquals(listOf("b"), engine.state.value.entries.map { it.message })
    }

    @Test
    fun filter_pidAndTidSelectMatchingEntriesOnly() {
        val engine = analyzer()
        engine.ingestLines(
            """{"ts":1000,"level":"info","tag":"T","msg":"p1t1","pid":100,"tid":1}""" + "\n" +
                """{"ts":1001,"level":"info","tag":"T","msg":"p1t2","pid":100,"tid":2}""" + "\n" +
                """{"ts":1002,"level":"info","tag":"T","msg":"p2t1","pid":200,"tid":1}""" + "\n" +
                """{"ts":1003,"level":"info","tag":"T","msg":"nopid"}""",
            REF_TIME,
        )
        engine.setProcessFilter(pid = 100)
        assertEquals(listOf("p1t1", "p1t2"), engine.state.value.entries.map { it.message })
        engine.setProcessFilter(tid = 1)
        assertEquals(listOf("p1t1", "p2t1"), engine.state.value.entries.map { it.message })
        engine.setProcessFilter(pid = 100, tid = 2)
        assertEquals(listOf("p1t2"), engine.state.value.entries.map { it.message })
        assertEquals(100, engine.state.value.filter.pid ?: -1)
        assertEquals(2, engine.state.value.filter.tid ?: -1)
    }

    @Test
    fun filter_substringQueryIsCaseInsensitiveAcrossTagAndMessage() {
        val engine = analyzer()
        engine.ingestLines(
            """{"ts":1000,"level":"error","tag":"VoiceOrch","msg":"STT TIMEOUT"}""" + "\n" +
                """{"ts":1001,"level":"info","tag":"Render","msg":"frame complete"}""",
            REF_TIME,
        )
        engine.setQuery("timeout")
        assertEquals(listOf("STT TIMEOUT"), engine.state.value.entries.map { it.message })
        engine.setQuery("VOICEORCH")
        assertEquals(listOf("STT TIMEOUT"), engine.state.value.entries.map { it.message })
        engine.clearQuery()
        assertEquals(2, engine.state.value.entries.size)
    }

    @Test
    fun filter_regexQueryMatchesAndIsCaseInsensitive() {
        val engine = analyzer()
        engine.ingestLines(
            """{"ts":1000,"level":"error","tag":"VoiceOrch","msg":"STT timeout"}""" + "\n" +
                """{"ts":1001,"level":"warn","tag":"Render","msg":"frame dropped"}""" + "\n" +
                """{"ts":1002,"level":"info","tag":"Render","msg":"all good"}""",
            REF_TIME,
        )
        engine.setQuery("timeout|dropped", LogQueryMode.REGEX)
        assertEquals(listOf("STT timeout", "frame dropped"), engine.state.value.entries.map { it.message })
        assertNull(engine.state.value.queryError)
        engine.setQuery("ALL\\s+GOOD", LogQueryMode.REGEX)
        assertEquals(listOf("all good"), engine.state.value.entries.map { it.message })
    }

    @Test
    fun filter_invalidRegexDoesNotThrowAndFallsBackToSubstring() {
        val engine = analyzer()
        engine.ingestLines("plain [unclosed\nplain normal", REF_TIME)
        engine.setQuery("[unclosed", LogQueryMode.REGEX)
        val state = engine.state.value
        assertNotNull(state.queryError)
        assertTrue(state.queryError.orEmpty().isNotBlank())
        assertEquals(listOf("plain [unclosed"), state.entries.map { it.message })
        engine.setQuery("(", LogQueryMode.REGEX)
        assertNotNull(engine.state.value.queryError)
        assertTrue(engine.state.value.entries.isEmpty())
    }

    @Test
    fun filter_changesApplyRetroactivelyToBufferedEntries() {
        val engine = analyzer()
        engine.ingestLines(
            "12-26 23:14:08.000  1  1 I Keep: first\n" +
                "12-26 23:14:08.001  1  1 E Drop: second\n" +
                "12-26 23:14:08.002  1  1 I Keep: third",
            REF_TIME,
        )
        engine.updateFilter { it.copy(minSeverity = LogSeverity.ERROR, query = "second") }
        assertEquals(listOf("second"), engine.state.value.entries.map { it.message })
        engine.clearFilter()
        assertEquals(3, engine.state.value.entries.size)
    }

    @Test
    fun filter_combinedCriteriaIntersect() {
        val engine = analyzer()
        engine.ingestLines(
            """{"ts":1000,"level":"error","tag":"VoiceOrch","msg":"timeout","pid":7}""" + "\n" +
                """{"ts":1001,"level":"error","tag":"VoiceOrch","msg":"timeout","pid":8}""" + "\n" +
                """{"ts":1002,"level":"error","tag":"Render","msg":"timeout","pid":7}""" + "\n" +
                """{"ts":1003,"level":"info","tag":"VoiceOrch","msg":"timeout","pid":7}""" + "\n" +
                """{"ts":1004,"level":"error","tag":"VoiceOrch","msg":"other","pid":7}""",
            REF_TIME,
        )
        engine.setFilter(
            LogFilter(
                minSeverity = LogSeverity.ERROR,
                includeTags = setOf("Voice*"),
                pid = 7,
                query = "timeout",
            )
        )
        assertEquals(listOf(1000L), engine.state.value.entries.map { it.timestampMs })
    }

    // ── Analyzer: error clustering + bursts ─────────────────────────────────

    @Test
    fun clusters_groupRepeatingExceptionSignatures() {
        val engine = analyzer()
        engine.ingestLines(
            exceptionJson(1_000L) + "\n" +
                exceptionJson(1_500L, exception = "java.lang.IllegalStateException: different detail") + "\n" +
                exceptionJson(2_000L),
            REF_TIME,
        )
        val state = engine.state.value
        assertEquals(1, state.clusters.size)
        val cluster = state.clusters[0]
        assertEquals("java.lang.IllegalStateException @ com.bloodaura.voice.Pipeline.tick(Pipeline.kt:77)", cluster.signature)
        assertEquals(3, cluster.count)
        assertEquals(1_000L, cluster.firstSeenMs)
        assertEquals(2_000L, cluster.lastSeenMs)
        assertEquals("java.lang.IllegalStateException: audio underrun", cluster.sampleMessage)
        assertEquals("java.lang.IllegalStateException", cluster.exceptionClass)
        assertEquals("com.bloodaura.voice.Pipeline.tick(Pipeline.kt:77)", cluster.topFrame)
    }

    @Test
    fun clusters_normalizeNumbersHexAndUuidsInPlainErrorMessages() {
        val engine = analyzer()
        engine.ingestLines(
            errorJson(1_000L, tag = "Render", msg = "Frame 123 dropped at 0xDEADBEEF") + "\n" +
                errorJson(2_000L, tag = "Render", msg = "Frame 456 dropped at 0xCAFE") + "\n" +
                errorJson(3_000L, tag = "Render", msg = "Request 8f0e1c2a-1111-2222-3333-444455556666 failed"),
            REF_TIME,
        )
        val clusters = engine.state.value.clusters
        assertEquals(2, clusters.size)
        val frameCluster = clusters.firstOrNull { it.signature == "Render: Frame <n> dropped at <hex>" }
        assertNotNull(frameCluster)
        assertEquals(2, frameCluster?.count ?: 0)
        assertEquals("Render: Request <uuid> failed", clusters.lastOrNull { it.signature.contains("Request") }?.signature)
    }

    @Test
    fun clusters_keepDifferentTopFramesSeparate() {
        val engine = analyzer()
        engine.ingestLines(
            exceptionJson(1_000L, frame = "com.bloodaura.voice.A.run(A.kt:1)") + "\n" +
                exceptionJson(2_000L, frame = "com.bloodaura.voice.B.run(B.kt:2)") + "\n" +
                exceptionJson(3_000L, frame = "com.bloodaura.voice.A.run(A.kt:1)"),
            REF_TIME,
        )
        val clusters = engine.state.value.clusters
        assertEquals(2, clusters.size)
        assertEquals(2, clusters.first { it.topFrame == "com.bloodaura.voice.A.run(A.kt:1)" }.count)
        assertEquals(1, clusters.first { it.topFrame == "com.bloodaura.voice.B.run(B.kt:2)" }.count)
    }

    @Test
    fun clusters_ignoreNonErrorSeverities() {
        val engine = analyzer()
        engine.ingestLines(
            errorJson(1_000L, level = "warn", msg = "same") + "\n" +
                errorJson(2_000L, level = "info", msg = "same"),
            REF_TIME,
        )
        val state = engine.state.value
        assertTrue(state.clusters.isEmpty())
        assertEquals(0, state.errorCount)
        assertEquals(0L, state.totalErrorCount)
    }

    @Test
    fun clusters_areSortedByCountThenLastSeen() {
        val engine = analyzer()
        engine.ingestLines(
            errorJson(1_000L, tag = "A", msg = "a1") + "\n" +
                errorJson(2_000L, tag = "B", msg = "b1") + "\n" +
                errorJson(3_000L, tag = "B", msg = "b1"),
            REF_TIME,
        )
        val clusters = engine.state.value.clusters
        assertEquals("B: b1", clusters[0].signature)
        assertEquals(2, clusters[0].count)
        assertEquals("A: a1", clusters[1].signature)
    }

    @Test
    fun clusters_capEvictsLeastRecentlySeenSignature() {
        val engine = analyzer(maxClusters = 2)
        engine.ingestLines(
            errorJson(1_000L, tag = "A", msg = "a") + "\n" +
                errorJson(2_000L, tag = "B", msg = "b") + "\n" +
                errorJson(3_000L, tag = "C", msg = "c"),
            REF_TIME,
        )
        val signatures = engine.state.value.clusters.map { it.signature }
        assertEquals(2, signatures.size)
        assertFalse(signatures.contains("A: a"))
        assertTrue(signatures.contains("B: b"))
        assertTrue(signatures.contains("C: c"))
    }

    @Test
    fun burstAlert_firesAtTenErrorsInsideTenSeconds() {
        val engine = analyzer()
        val lines = (0 until 10).joinToString("\n") { i -> errorJson(10_000L + i * 1_000L) }
        engine.ingestLines(lines, REF_TIME)
        val state = engine.state.value
        assertEquals(1, state.burstAlerts.size)
        val alert = state.burstAlerts[0]
        assertEquals(10, alert.count)
        assertEquals(10, alert.threshold)
        assertEquals(10_000L, alert.windowMs)
        assertEquals(10_000L, alert.windowStartMs)
        assertEquals(19_000L, alert.detectedAtMs)
        assertEquals(listOf("Burst: boom"), alert.signatures)
    }

    @Test
    fun burstAlert_boundaryAtExactlyTenSecondsStillFires() {
        val engine = analyzer()
        val offsets = listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L, 6_000L, 7_000L, 8_000L, 10_000L)
        val lines = offsets.joinToString("\n") { offset -> errorJson(50_000L + offset) }
        engine.ingestLines(lines, REF_TIME)
        assertEquals(1, engine.state.value.burstAlerts.size)
        assertEquals(50_000L, engine.state.value.burstAlerts[0].windowStartMs)
        assertEquals(60_000L, engine.state.value.burstAlerts[0].detectedAtMs)
    }

    @Test
    fun burstAlert_nineErrorsDoNotFire() {
        val engine = analyzer()
        val lines = (0 until 9).joinToString("\n") { i -> errorJson(10_000L + i * 100L) }
        engine.ingestLines(lines, REF_TIME)
        assertTrue(engine.state.value.burstAlerts.isEmpty())
        assertEquals(9, engine.state.value.errorCount)
    }

    @Test
    fun burstAlert_errorsSpreadBeyondWindowDoNotFire() {
        val engine = analyzer()
        val lines = (0 until 10).joinToString("\n") { i -> errorJson(10_000L + i * 1_200L) }
        engine.ingestLines(lines, REF_TIME)
        assertTrue(engine.state.value.burstAlerts.isEmpty())
        assertEquals(1, engine.state.value.clusters.size)
        assertEquals(10, engine.state.value.clusters[0].count)
    }

    @Test
    fun burstAlert_cooldownPreventsDuplicateAlertForSameBurst() {
        val engine = analyzer()
        val first = (0 until 10).joinToString("\n") { errorJson(10_000L) }
        engine.ingestLines(first, REF_TIME)
        engine.ingestLine(errorJson(10_500L), REF_TIME)
        assertEquals(1, engine.state.value.burstAlerts.size)
        val nextBurst = (0 until 10).joinToString("\n") { i -> errorJson(21_000L + i * 10L) }
        engine.ingestLines(nextBurst, REF_TIME)
        val alerts = engine.state.value.burstAlerts
        assertEquals(2, alerts.size)
        assertEquals(10, alerts[1].count)
        assertTrue(alerts[1].windowStartMs >= 21_000L)
    }

    @Test
    fun burstAlert_reportsTopSignaturesInWindow() {
        val engine = analyzer()
        val lines = (0 until 10).joinToString("\n") { i ->
            val tag = if (i < 6) "Dup" else "Other"
            errorJson(10_000L + i * 100L, tag = tag, msg = "m")
        }
        engine.ingestLines(lines, REF_TIME)
        val alert = engine.state.value.burstAlerts.single()
        assertEquals("Dup: m", alert.signatures.first())
        assertEquals(2, alert.signatures.size)
    }

    @Test
    fun burstAlert_respectsCustomThresholdAndWindow() {
        val engine = analyzer(burstThreshold = 3, burstWindowMs = 1_000L)
        engine.ingestLines(errorJson(10_000L) + "\n" + errorJson(10_400L) + "\n" + errorJson(10_900L), REF_TIME)
        val alert = engine.state.value.burstAlerts.single()
        assertEquals(3, alert.count)
        assertEquals(3, alert.threshold)
        assertEquals(1_000L, alert.windowMs)
    }

    @Test
    fun errorCounts_trackBufferEvictionSeparatelyFromCumulativeTotal() {
        val engine = analyzer(capacity = 3)
        engine.ingestLine(errorJson(1_000L, msg = "e1"), REF_TIME)
        engine.ingestLine("info", REF_TIME)
        engine.ingestLine(errorJson(3_000L, msg = "e3"), REF_TIME)
        assertEquals(2, engine.state.value.errorCount)
        assertEquals(2L, engine.state.value.totalErrorCount)
        engine.ingestLine("info4", REF_TIME)
        assertEquals(1, engine.state.value.errorCount)
        assertEquals(2L, engine.state.value.totalErrorCount)
        assertEquals(1L, engine.state.value.totalDropped)
        engine.ingestLine(errorJson(5_000L, msg = "e5"), REF_TIME)
        assertEquals(2, engine.state.value.errorCount)
        assertEquals(3L, engine.state.value.totalErrorCount)
    }

    // ── Analyzer: bookmarks ─────────────────────────────────────────────────

    @Test
    fun bookmark_capturesEntrySnapshotAndIsIdempotent() {
        val engine = analyzer()
        val entry = engine.ingestLine("12-26 23:14:08.123  1  2 E Audio: underrun", REF_TIME)!!
        val bookmark = engine.bookmark(entry.id, "audio bug")
        assertNotNull(bookmark)
        assertEquals(1L, bookmark?.id)
        assertEquals(entry.id, bookmark?.entryId)
        assertEquals("audio bug", bookmark?.label)
        assertEquals(REF_TIME, bookmark?.createdAtMs)
        assertEquals(entry.timestampMs, bookmark?.timestampMs)
        assertEquals(LogSeverity.ERROR, bookmark?.severity)
        assertEquals("Audio", bookmark?.tag)
        assertEquals("underrun", bookmark?.message)
        assertEquals(entry.raw, bookmark?.raw)
        assertEquals(1, engine.state.value.bookmarks.size)
        val again = engine.bookmark(entry.id, "ignored")
        assertEquals(1L, again?.id)
        assertEquals("audio bug", again?.label)
        assertEquals(1, engine.state.value.bookmarks.size)
    }

    @Test
    fun bookmark_missingEntryReturnsNull() {
        val engine = analyzer()
        assertNull(engine.bookmark(999L, "nope"))
        assertTrue(engine.state.value.bookmarks.isEmpty())
    }

    @Test
    fun bookmark_defaultLabelUsesSeverityAndTag() {
        val engine = analyzer()
        val entry = engine.ingestLine(errorJson(1_000L, tag = "Voice", msg = "x"), REF_TIME)!!
        val bookmark = engine.bookmark(entry.id)
        assertEquals("ERROR/Voice", bookmark?.label)
    }

    @Test
    fun bookmark_removeAndClear() {
        val engine = analyzer()
        val e1 = engine.ingestLine(errorJson(1_000L, msg = "a"), REF_TIME)!!
        val e2 = engine.ingestLine(errorJson(2_000L, msg = "b"), REF_TIME)!!
        val b1 = engine.bookmark(e1.id)!!
        val b2 = engine.bookmark(e2.id)!!
        assertTrue(engine.removeBookmark(b1.id))
        assertEquals(listOf(b2.id), engine.state.value.bookmarks.map { it.id })
        assertFalse(engine.removeBookmark(999L))
        engine.clearBookmarks()
        assertTrue(engine.state.value.bookmarks.isEmpty())
    }

    @Test
    fun bookmark_survivesRingEviction() {
        val engine = analyzer(capacity = 1)
        val first = engine.ingestLine("first moment", REF_TIME)!!
        val bookmark = engine.bookmark(first.id, "keep")!!
        engine.ingestLine("second moment", REF_TIME)
        val state = engine.state.value
        assertEquals(listOf("second moment"), state.entries.map { it.message })
        assertEquals(1, state.bookmarks.size)
        assertEquals(bookmark.id, state.bookmarks[0].id)
        assertEquals("first moment", state.bookmarks[0].message)
    }

    // ── Analyzer: exports ───────────────────────────────────────────────────

    @Test
    fun exportFiltered_plainTextRespectsActiveFilter() {
        val engine = analyzer()
        engine.ingestLines(
            "12-26 23:14:08.000  1  1 I Info: one\n" +
                "12-26 23:14:08.001  1  1 E Error: two\n" +
                "12-26 23:14:08.002  1  1 A Fatal: three",
            REF_TIME,
        )
        engine.setMinSeverity(LogSeverity.ERROR)
        assertEquals(
            "12-26 23:14:08.001  1  1 E Error: two\n12-26 23:14:08.002  1  1 A Fatal: three",
            engine.exportFiltered(),
        )
        assertEquals(
            "12-26 23:14:08.000  1  1 I Info: one\n" +
                "12-26 23:14:08.001  1  1 E Error: two\n" +
                "12-26 23:14:08.002  1  1 A Fatal: three",
            engine.exportAll(),
        )
    }

    @Test
    fun exportEmpty_returnsEmptyString() {
        val engine = analyzer()
        assertEquals("", engine.exportFiltered(LogExportFormat.PLAIN_TEXT))
        assertEquals("", engine.exportFiltered(LogExportFormat.JSONL))
        assertEquals("", engine.exportAll(LogExportFormat.JSONL))
    }

    @Test
    fun exportWithFilter_appliesAdHocFilterWithoutMutatingState() {
        val engine = analyzer()
        engine.ingestLines(
            errorJson(1_000L, tag = "A", msg = "alpha") + "\n" +
                errorJson(2_000L, tag = "B", msg = "beta"),
            REF_TIME,
        )
        val exported = engine.exportWithFilter(
            LogFilter(includeTags = setOf("B")),
            LogExportFormat.JSONL,
        )
        assertTrue(exported.contains("\"tag\":\"B\""))
        assertFalse(exported.contains("\"tag\":\"A\""))
        assertEquals(2, engine.state.value.entries.size)
        assertFalse(engine.state.value.hasActiveFilter)
    }

    @Test
    fun exportJsonl_isValidRoundTrippableStructuredLog() {
        val engine = analyzer()
        val line = """{"ts":1700000000000,"level":"error","tag":"VoiceOrch","msg":"line1\nline2","pid":1,"tid":2,"exception":"java.lang.IllegalStateException: boom","topFrame":"com.foo.Bar.run(Bar.kt:1)"}"""
        engine.ingestLine(line, REF_TIME)
        val exported = engine.exportFiltered(LogExportFormat.JSONL)
        assertFalse(exported.contains("\n"))
        assertTrue(exported.contains("\"level\":\"ERROR\""))
        assertTrue(exported.contains("\"msg\":\"line1\\nline2\""))
        val reparsed = LogLineParser.parse(exported, REF_TIME)
        assertEquals(LogLineFormat.JSON, reparsed.format)
        assertEquals(1_700_000_000_000L, reparsed.timestampMs)
        assertEquals(LogSeverity.ERROR, reparsed.severity)
        assertEquals("VoiceOrch", reparsed.tag)
        assertEquals("line1\nline2", reparsed.message)
        assertEquals(1, reparsed.pid ?: -1)
        assertEquals(2, reparsed.tid ?: -1)
        assertEquals("java.lang.IllegalStateException", reparsed.exceptionClass)
        assertEquals("com.foo.Bar.run(Bar.kt:1)", reparsed.topFrame)
    }

    @Test
    fun exportJsonl_escapesQuotesBackslashesAndControlsForPlainLines() {
        val engine = analyzer()
        val original = "plain \"quote\" \\ slash\tend"
        engine.ingestLine(original, REF_TIME)
        val exported = engine.exportFiltered(LogExportFormat.JSONL)
        assertTrue(exported.contains("\\\"quote\\\""))
        assertTrue(exported.contains("\\\\ slash\\tend"))
        val reparsed = LogLineParser.parse(exported, REF_TIME)
        assertEquals(original, reparsed.message)
        assertEquals(LogLineParser.TAG_PLAIN, reparsed.tag)
        assertEquals(LogSeverity.INFO, reparsed.severity)
        assertEquals(REF_TIME, reparsed.timestampMs)
    }

    @Test
    fun exportJsonl_multipleEntriesOnePerLine() {
        val engine = analyzer()
        engine.ingestLines(errorJson(1_000L, msg = "one") + "\n" + errorJson(2_000L, msg = "two"), REF_TIME)
        val lines = engine.exportAll(LogExportFormat.JSONL).split("\n")
        assertEquals(2, lines.size)
        for (line in lines) {
            val parsed = LogLineParser.parse(line, REF_TIME)
            assertEquals(LogLineFormat.JSON, parsed.format)
            assertEquals(LogSeverity.ERROR, parsed.severity)
        }
    }
}
