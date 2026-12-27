package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialClipboardHistoryGridTest {

    private var now = 1_768_473_000_000L
    private var nextId = 0

    private fun grid(
        maxEntries: Int = SpatialClipboardHistoryGrid.DEFAULT_MAX_ENTRIES,
        shelfColumns: Int = SpatialClipboardHistoryGrid.SHELF_COLUMNS,
        shelfRows: Int = SpatialClipboardHistoryGrid.SHELF_ROWS,
    ): SpatialClipboardHistoryGrid {
        nextId = 0
        return SpatialClipboardHistoryGrid(
            maxEntries = maxEntries,
            clock = { now },
            idGenerator = {
                nextId += 1
                "clip-$nextId"
            },
            shelfColumns = shelfColumns,
            shelfRows = shelfRows,
        )
    }

    // Build synthetic credentials at runtime so no live-looking secret literal
    // ever appears in this source file.
    private fun syntheticChunk(
        length: Int,
        alphabet: String = "aB3dE5fG7hJ9kLmN2pQ4rS6tU8vW",
    ): String = buildString(length) {
        for (i in 0 until length) append(alphabet[i % alphabet.length])
    }

    private fun syntheticOtp(): String = listOf("4", "8", "2", "9", "1", "3").joinToString("")

    private fun syntheticBearer(): String = "Bearer " + syntheticChunk(28)

    private fun syntheticApiKey(): String = "s" + "k" + "-" + syntheticChunk(28)

    private fun ids(list: List<SpatialClipboardEntry>): List<String> = list.map { it.id }

    // ── Automatic classification ───────────────────────────────────────────

    @Test
    fun plainText_isClassifiedAsText() {
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify("Pick up dry cleaning"))
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify("hello world"))
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify(""))
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify("   "))
    }

    @Test
    fun urls_areClassifiedAsUrl() {
        assertEquals(
            ClipboardContentKind.URL,
            SpatialClipboardHistoryGrid.classify("https://example.com/docs?q=1"),
        )
        assertEquals(
            ClipboardContentKind.URL,
            SpatialClipboardHistoryGrid.classify("http://localhost:8080/api"),
        )
        assertEquals(
            ClipboardContentKind.URL,
            SpatialClipboardHistoryGrid.classify("www.example.com/path"),
        )
        assertEquals(
            ClipboardContentKind.TEXT,
            SpatialClipboardHistoryGrid.classify("Visit https://example.com later"),
        )
    }

    @Test
    fun hexColors_areClassifiedAsHexColor() {
        assertEquals(ClipboardContentKind.HEX_COLOR, SpatialClipboardHistoryGrid.classify("#fff"))
        assertEquals(ClipboardContentKind.HEX_COLOR, SpatialClipboardHistoryGrid.classify("#A1B2C3"))
        assertEquals(ClipboardContentKind.HEX_COLOR, SpatialClipboardHistoryGrid.classify("#a1b2c3d4"))
        // Six numeric hex digits remain a color, not an OTP code.
        assertEquals(ClipboardContentKind.HEX_COLOR, SpatialClipboardHistoryGrid.classify("#123456"))
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify("#abcd"))
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify("#12345"))
    }

    @Test
    fun validJson_objectsAndArrays_areClassifiedAsJson() {
        assertEquals(
            ClipboardContentKind.JSON,
            SpatialClipboardHistoryGrid.classify("""{"name":"Aura","items":[1,2,3]}"""),
        )
        assertEquals(
            ClipboardContentKind.JSON,
            SpatialClipboardHistoryGrid.classify("""[1, 2, 3]"""),
        )
        assertEquals(
            ClipboardContentKind.TEXT,
            SpatialClipboardHistoryGrid.classify("""{"name": }"""),
        )
    }

    @Test
    fun codeSnippets_areClassifiedAsCode() {
        assertEquals(
            ClipboardContentKind.CODE,
            SpatialClipboardHistoryGrid.classify("fun greet(name: String) = \"Hi \$name\""),
        )
        assertEquals(
            ClipboardContentKind.CODE,
            SpatialClipboardHistoryGrid.classify("```kotlin\nval x = 1\n```"),
        )
        assertEquals(
            ClipboardContentKind.CODE,
            SpatialClipboardHistoryGrid.classify("SELECT * FROM users WHERE id = 1"),
        )
        assertEquals(
            ClipboardContentKind.CODE,
            SpatialClipboardHistoryGrid.classify("<div class=\"card\">Hello</div>"),
        )
        assertEquals(
            ClipboardContentKind.CODE,
            SpatialClipboardHistoryGrid.classify("print(\"hello\")"),
        )
        assertEquals(
            ClipboardContentKind.CODE,
            SpatialClipboardHistoryGrid.classify("x => x + 1"),
        )
    }

    @Test
    fun sensitiveContent_isDetectedBeforeOtherKinds() {
        val otp = syntheticOtp()
        assertEquals(
            ClipboardContentKind.SENSITIVE_SECRET,
            SpatialClipboardHistoryGrid.classify("Your verification code is $otp."),
        )
        assertEquals(
            ClipboardContentKind.SENSITIVE_SECRET,
            SpatialClipboardHistoryGrid.classify("""{"code": $otp}"""),
        )
        assertEquals(
            ClipboardContentKind.SENSITIVE_SECRET,
            SpatialClipboardHistoryGrid.classify(syntheticBearer()),
        )
        assertEquals(
            ClipboardContentKind.SENSITIVE_SECRET,
            SpatialClipboardHistoryGrid.classify("Authorization: " + syntheticBearer()),
        )
        assertEquals(
            ClipboardContentKind.SENSITIVE_SECRET,
            SpatialClipboardHistoryGrid.classify(syntheticApiKey()),
        )
    }

    @Test
    fun sixDigitOtp_isDetectedStandaloneOnly() {
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, SpatialClipboardHistoryGrid.classify("123456"))
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, SpatialClipboardHistoryGrid.classify("PIN: 048291"))
        // Digits embedded in longer numbers, decimals or URL paths are not OTPs.
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify("1234567"))
        assertEquals(ClipboardContentKind.TEXT, SpatialClipboardHistoryGrid.classify("version 1.123456"))
        assertEquals(
            ClipboardContentKind.URL,
            SpatialClipboardHistoryGrid.classify("https://example.com/code/123456"),
        )
    }

    @Test
    fun apiKeyPatterns_areDetectedWithoutRealCredentials() {
        val githubLike = "gh" + "p_" + syntheticChunk(24)
        val awsLike = "AK" + "IA" + "ABCDEFGHIJKLMNOP"
        val jwtLike = listOf("eyJ" + "abcdefgh", "abcdefgh", "abcdefgh").joinToString(".")
        val assignment = "api" + "Key = \"" + syntheticChunk(24) + "\""
        val secretAssignment = "pass" + "word: " + syntheticChunk(16)

        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, SpatialClipboardHistoryGrid.classify(githubLike))
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, SpatialClipboardHistoryGrid.classify(awsLike))
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, SpatialClipboardHistoryGrid.classify(jwtLike))
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, SpatialClipboardHistoryGrid.classify(assignment))
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, SpatialClipboardHistoryGrid.classify(secretAssignment))
        assertTrue(SpatialClipboardHistoryGrid.isSensitiveContent(syntheticBearer()))
        assertFalse(SpatialClipboardHistoryGrid.isSensitiveContent("just some ordinary words"))
    }

    // ── Preview & privacy shield ───────────────────────────────────────────

    @Test
    fun nonSensitivePreview_flattensWhitespaceAndTruncates() {
        val g = grid()
        val flat = g.add("  hello\n\tworld   again  ")!!
        assertEquals("hello\n\tworld   again", flat.content)
        assertEquals("hello world again", flat.preview)
        assertFalse(flat.masked)
        assertFalse(flat.isSensitive)

        val long = g.add("a".repeat(120))!!
        assertEquals(SpatialClipboardHistoryGrid.PREVIEW_MAX_CHARS + 3, long.preview.length)
        assertEquals("a".repeat(SpatialClipboardHistoryGrid.PREVIEW_MAX_CHARS) + "...", long.preview)
        assertTrue(long.preview.endsWith("..."))
    }

    @Test
    fun sensitivePreview_isAlwaysMasked() {
        val g = grid()
        val otp = syntheticOtp()
        val otpEntry = g.add("Your OTP is $otp", nowMs = now)!!
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, otpEntry.kind)
        assertTrue(otpEntry.masked)
        assertTrue(otpEntry.isSensitive)
        assertEquals(SpatialClipboardHistoryGrid.MASKED_PREVIEW, otpEntry.preview)
        assertFalse(otpEntry.preview.contains(otp))
        assertFalse(otpEntry.preview.contains("OTP"))
        assertNotNull(otpEntry.expiresAtMs)
        assertEquals(now + SpatialClipboardHistoryGrid.SENSITIVE_RETENTION_MS, otpEntry.expiresAtMs)

        val key = syntheticApiKey()
        val keyEntry = g.add(key, nowMs = now + 1)!!
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, keyEntry.kind)
        assertEquals(SpatialClipboardHistoryGrid.MASKED_PREVIEW, keyEntry.preview)
        assertFalse(keyEntry.preview.contains(key))

        val bearer = syntheticBearer()
        val bearerEntry = g.add(bearer, nowMs = now + 2)!!
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, bearerEntry.kind)
        assertFalse(bearerEntry.preview.contains("Bearer"))
        assertFalse(bearerEntry.preview.contains(bearer.removePrefix("Bearer ")))
        // Raw content stays available in memory only while the entry is live.
        assertEquals(bearer, g.contentOf(bearerEntry.id, nowMs = now + 3))
    }

    @Test
    fun sensitiveEntries_cannotBePinned() {
        val g = grid()
        val secret = g.add(syntheticApiKey(), nowMs = now)!!
        val normal = g.add("normal note", nowMs = now + 1)!!

        assertFalse(g.pin(secret.id, nowMs = now + 2))
        assertFalse(g.entryById(secret.id, nowMs = now + 2)!!.pinned)
        assertFalse(g.pin("missing-id", nowMs = now + 2))

        assertTrue(g.pin(normal.id, nowMs = now + 3))
        assertTrue(g.entryById(normal.id, nowMs = now + 3)!!.pinned)
        assertTrue(g.pin(normal.id, nowMs = now + 3))
        assertEquals(listOf(normal.id, secret.id), ids(g.entries))
    }

    // ── Sensitive expiry & purging ─────────────────────────────────────────

    @Test
    fun sensitiveEntry_isPurgedAtThirtySeconds() {
        val g = grid()
        val secret = g.add(syntheticOtp(), nowMs = now)!!
        val normal = g.add("keep me", nowMs = now)!!

        assertEquals(0, g.purgeExpired(now + 29_999))
        assertNotNull(g.entryById(secret.id, nowMs = now + 29_999))
        assertNotNull(g.entryById(normal.id, nowMs = now + 29_999))

        assertEquals(1, g.purgeExpired(now + 30_000))
        assertNull(g.entryById(secret.id, nowMs = now + 30_000))
        assertNotNull(g.entryById(normal.id, nowMs = now + 30_000))
        assertEquals(listOf(normal.id), ids(g.state.value.entries))
        // Normal entries never expire.
        assertEquals(0, g.purgeExpired(now + 3_600_000))
        assertNotNull(g.entryById(normal.id, nowMs = now + 3_600_000))
    }

    @Test
    fun readsAndMutations_autoPurgeExpiredSensitiveEntries() {
        val g = grid()
        val secret = g.add(syntheticApiKey(), nowMs = now)!!
        val normal = g.add("normal", nowMs = now + 1)!!

        now += 29_999
        assertEquals(2, g.entries.size)
        now += 1
        // The entries getter purges automatically using the injected clock.
        assertEquals(listOf(normal.id), ids(g.entries))
        assertNull(g.entryById(secret.id, nowMs = now))
        assertEquals(0, g.purgeExpired(now))
    }

    @Test
    fun snapshotAndQuery_triggerAutoPurge() {
        val g = grid()
        val secret = g.add("Your code is " + syntheticOtp(), nowMs = now)!!
        now += 30_000
        val snapshot = g.snapshot()
        assertTrue(snapshot.entries.isEmpty())
        assertTrue(g.query("").isEmpty())
        assertNull(g.entryById(secret.id, nowMs = now))
        assertTrue(g.state.value.entries.isEmpty())
    }

    @Test
    fun recopyingSensitiveEntry_refreshesExpiryAndKeepsId() {
        val g = grid()
        val content = "token=" + syntheticChunk(20)
        val first = g.add(content, nowMs = now)!!
        assertEquals(ClipboardContentKind.SENSITIVE_SECRET, first.kind)

        val recopied = g.add(content, nowMs = now + 20_000)!!
        assertEquals(first.id, recopied.id)
        assertEquals(1, g.entries.size)
        assertEquals(now + 50_000, recopied.expiresAtMs)
        assertEquals(first.createdAtMs, recopied.createdAtMs)
        assertEquals(now + 20_000, recopied.copiedAtMs)

        assertEquals(0, g.purgeExpired(now + 49_999))
        assertEquals(1, g.purgeExpired(now + 50_000))
        assertTrue(g.state.value.entries.isEmpty())
    }

    @Test
    fun multipleSensitiveEntries_purgeIndependently() {
        val g = grid()
        val older = g.add(syntheticOtp(), nowMs = now)!!
        val newer = g.add(syntheticBearer(), nowMs = now + 10_000)!!

        assertEquals(1, g.purgeExpired(now + 30_000))
        assertNull(g.entryById(older.id, nowMs = now + 30_000))
        assertNotNull(g.entryById(newer.id, nowMs = now + 30_000))
        assertEquals(1, g.purgeExpired(now + 40_000))
        assertNull(g.entryById(newer.id, nowMs = now + 40_000))
        assertTrue(g.state.value.entries.isEmpty())
    }

    // ── Dedupe, ordering, pinning & capacity ──────────────────────────────

    @Test
    fun duplicateIsBumpedToTopWithoutDuplicating() {
        val g = grid()
        val a = g.add("first", nowMs = now)!!
        val b = g.add("second", nowMs = now + 1)!!
        assertEquals(listOf(b.id, a.id), ids(g.entries))

        val again = g.add("first", nowMs = now + 2)!!
        assertEquals(a.id, again.id)
        assertEquals(2, g.entries.size)
        assertEquals(listOf(a.id, b.id), ids(g.entries))
        assertEquals(now + 2, again.copiedAtMs)
        assertEquals(now, again.createdAtMs)
        assertEquals(1, g.entries.count { it.content == "first" })
    }

    @Test
    fun duplicateDetection_trimsSurroundingWhitespace() {
        val g = grid()
        val first = g.add("  shared text  ", nowMs = now)!!
        assertEquals("shared text", first.content)

        val second = g.add("shared text\n", nowMs = now + 1)!!
        assertEquals(first.id, second.id)
        assertEquals(1, g.entries.size)
    }

    @Test
    fun blankContent_isRejected() {
        val g = grid()
        assertNull(g.add("", nowMs = now))
        assertNull(g.add("   \n\t ", nowMs = now))
        assertTrue(g.state.value.entries.isEmpty())
    }

    @Test
    fun pinsStayAtTopAndUnpinRestoresRecencyOrder() {
        val g = grid()
        val a = g.add("alpha", nowMs = now)!!
        val b = g.add("beta", nowMs = now + 1)!!
        val c = g.add("gamma", nowMs = now + 2)!!
        assertEquals(listOf(c.id, b.id, a.id), ids(g.entries))

        assertTrue(g.pin(a.id, nowMs = now + 3))
        assertEquals(listOf(a.id, c.id, b.id), ids(g.entries))

        val d = g.add("delta", nowMs = now + 4)!!
        assertEquals(listOf(a.id, d.id, c.id, b.id), ids(g.entries))

        // Unpinning restores a to its original (oldest) recency slot.
        assertTrue(g.unpin(a.id, nowMs = now + 5))
        assertEquals(listOf(d.id, c.id, b.id, a.id), ids(g.entries))
        assertFalse(g.entryById(a.id, nowMs = now + 5)!!.pinned)

        // Re-pin and copy a duplicate: the pinned duplicate stays at the top
        // without creating a second entry.
        assertTrue(g.pin(a.id, nowMs = now + 6))
        val aAgain = g.add("alpha", nowMs = now + 7)!!
        assertEquals(a.id, aAgain.id)
        assertEquals(listOf(a.id, d.id, c.id, b.id), ids(g.entries))
        assertEquals(4, g.entries.size)

        // Unpin again / missing ids are safe.
        assertTrue(g.unpin("missing", nowMs = now + 8).not())
        assertTrue(g.unpin(a.id, nowMs = now + 8))
        assertTrue(g.unpin(a.id, nowMs = now + 8))
    }

    @Test
    fun defaultCapacityIsSixty() {
        val g = grid()
        assertEquals(60, g.maxEntries)
        assertEquals(60, g.capacity)
        for (i in 1..65) {
            g.add("item-$i", nowMs = now + i)
        }
        assertEquals(60, g.entries.size)
        assertEquals("item-65", g.entries.first().content)
        assertEquals("item-6", g.entries.last().content)
        assertTrue(g.entries.none { it.content == "item-1" })
    }

    @Test
    fun customCapacity_evictsOldestUnpinnedFirst() {
        val g = grid(maxEntries = 3)
        val a = g.add("alpha", nowMs = now)!!
        val b = g.add("beta", nowMs = now + 1)!!
        val c = g.add("gamma", nowMs = now + 2)!!
        assertTrue(g.pin(a.id, nowMs = now + 3))

        val d = g.add("delta", nowMs = now + 4)!!
        assertEquals(3, g.entries.size)
        // Oldest unpinned entry b is evicted, pinned alpha survives.
        assertEquals(listOf(a.id, d.id, c.id), ids(g.entries))
        assertNull(g.entryById(b.id, nowMs = now + 4))
    }

    @Test
    fun capacityIsCoercedToAtLeastOne() {
        val g = grid(maxEntries = 0)
        assertEquals(1, g.capacity)
        g.add("one", nowMs = now)
        g.add("two", nowMs = now + 1)
        assertEquals(1, g.entries.size)
        assertEquals("two", g.entries.first().content)
    }

    @Test
    fun removeAndClear_respectPinnedEntries() {
        val g = grid()
        val a = g.add("alpha", nowMs = now)!!
        val b = g.add("beta", nowMs = now + 1)!!
        val c = g.add("gamma", nowMs = now + 2)!!
        g.pin(a.id, nowMs = now + 3)

        assertTrue(g.remove(c.id, nowMs = now + 4))
        assertFalse(g.remove(c.id, nowMs = now + 4))
        assertEquals(listOf(a.id, b.id), ids(g.entries))

        assertEquals(1, g.clear(keepPinned = true, nowMs = now + 5))
        assertEquals(listOf(a.id), ids(g.entries))
        assertEquals(1, g.clear(nowMs = now + 6))
        assertTrue(g.entries.isEmpty())
    }

    @Test
    fun sourceApp_isTrimmedAndOptional() {
        val g = grid()
        val withSource = g.add("note", nowMs = now, sourceApp = "  Notes App  ")!!
        assertEquals("Notes App", withSource.sourceApp)
        val blankSource = g.add("other", nowMs = now + 1, sourceApp = "   ")!!
        assertNull(blankSource.sourceApp)
    }

    @Test
    fun stateFlowReflectsMutations() {
        val g = grid()
        val entry = g.add("stream me", nowMs = now)!!
        assertEquals(listOf(entry.id), ids(g.state.value.entries))
        assertEquals(1, g.state.value.size)
        assertTrue(g.state.value.byKind(ClipboardContentKind.TEXT).isNotEmpty())
        assertEquals(entry.id, g.state.value.entryById(entry.id)?.id)
        g.pin(entry.id, nowMs = now + 1)
        assertEquals(1, g.state.value.pinnedEntries.size)
        g.remove(entry.id, nowMs = now + 2)
        assertTrue(g.state.value.entries.isEmpty())
    }

    // ── Category filter & fuzzy search ─────────────────────────────────────

    @Test
    fun categoryFilter_returnsOnlyMatchingKind() {
        val g = grid()
        val text = g.add("plain words", nowMs = now)!!
        val url = g.add("https://example.com", nowMs = now + 1)!!
        val color = g.add("#ff00aa", nowMs = now + 2)!!
        val json = g.add("""{"ok":true}""", nowMs = now + 3)!!
        val code = g.add("val answer = 42", nowMs = now + 4)!!

        assertEquals(listOf(text.id), ids(g.filterByCategory(ClipboardContentKind.TEXT)))
        assertEquals(listOf(url.id), ids(g.filterByCategory(ClipboardContentKind.URL)))
        assertEquals(listOf(color.id), ids(g.filterByCategory(ClipboardContentKind.HEX_COLOR)))
        assertEquals(listOf(json.id), ids(g.filterByCategory(ClipboardContentKind.JSON)))
        assertEquals(listOf(code.id), ids(g.filterByCategory(ClipboardContentKind.CODE)))
        assertTrue(g.filterByCategory(ClipboardContentKind.SENSITIVE_SECRET).isEmpty())
        assertEquals(5, g.filterByCategory(null).size)
    }

    @Test
    fun fuzzySearch_isCaseInsensitiveSubstringAndSubsequence() {
        val g = grid()
        val a = g.add("Spatial Clipboard Grid", nowMs = now)!!
        val b = g.add("Blood Aura Workspace", nowMs = now + 1)!!
        val c = g.add("Unrelated grocery list", nowMs = now + 2)!!

        assertEquals(listOf(a.id), ids(g.fuzzySearch("clipboard")))
        assertEquals(listOf(a.id), ids(g.fuzzySearch("CLIP")))
        // Subsequence match: s ... c ... g.
        assertEquals(listOf(a.id), ids(g.fuzzySearch("scg")))
        // Subsequence match: b ... a ... w.
        assertEquals(listOf(b.id), ids(g.fuzzySearch("baw")))
        // Multi-token fuzzy search is order independent.
        assertEquals(listOf(b.id), ids(g.fuzzySearch("work aura")))
        assertTrue(g.fuzzySearch("zzzz").isEmpty())
        assertEquals(3, g.query("").size)
        assertFalse(ids(g.fuzzySearch("spatial")).contains(c.id))
    }

    @Test
    fun fuzzySearch_combinesWithCategoryAndPreservesShelfOrder() {
        val g = grid()
        val text = g.add("project alpha note", nowMs = now)!!
        val url = g.add("https://project.example.com", nowMs = now + 1)!!
        val code = g.add("val project = 1", nowMs = now + 2)!!
        g.pin(text.id, nowMs = now + 3)

        val all = g.fuzzySearch("project")
        assertEquals(listOf(text.id, code.id, url.id), ids(all))
        assertEquals(listOf(url.id), ids(g.fuzzySearch("project", category = ClipboardContentKind.URL)))
        assertEquals(listOf(text.id, code.id), ids(g.fuzzySearch("proj", category = null).filter {
            it.kind == ClipboardContentKind.TEXT || it.kind == ClipboardContentKind.CODE
        }))
    }

    @Test
    fun searchDoesNotLeakSensitiveRawContent() {
        val g = grid()
        val otp = syntheticOtp()
        val key = syntheticApiKey()
        val secret = g.add("Your OTP is $otp", nowMs = now)!!
        val secretKey = g.add(key, nowMs = now + 1)!!
        val normal = g.add("sensitive topic notes", nowMs = now + 2)!!

        assertTrue(g.fuzzySearch(otp).isEmpty())
        assertTrue(g.fuzzySearch(key.take(10)).isEmpty())
        assertTrue(g.fuzzySearch("Bearer").isEmpty())
        // Masked entries remain discoverable by their generic preview/label.
        val maskedHits = g.fuzzySearch("sensitive")
        assertTrue(ids(maskedHits).contains(secret.id))
        assertTrue(ids(maskedHits).contains(secretKey.id))
        assertTrue(ids(maskedHits).contains(normal.id))
    }

    // ── 3D spatial shelf layout ────────────────────────────────────────────

    @Test
    fun slotFor_laysOutColumnsRowsAndDepthShelves() {
        val g = grid()
        val s0 = g.slotFor(0)
        assertEquals(0, s0.index)
        assertEquals(0, s0.column)
        assertEquals(0, s0.row)
        assertEquals(0, s0.shelf)
        assertEquals(-0.42f, s0.xMeters, 0.0001f)
        assertEquals(0.22f, s0.yMeters, 0.0001f)
        assertEquals(0f, s0.zMeters, 0.0001f)

        val s3 = g.slotFor(3)
        assertEquals(3, s3.column)
        assertEquals(0, s3.row)
        assertEquals(0.42f, s3.xMeters, 0.0001f)

        val s4 = g.slotFor(4)
        assertEquals(0, s4.column)
        assertEquals(1, s4.row)
        assertEquals(0f, s4.yMeters, 0.0001f)

        val s11 = g.slotFor(11)
        assertEquals(3, s11.column)
        assertEquals(2, s11.row)
        assertEquals(-0.22f, s11.yMeters, 0.0001f)

        val s12 = g.slotFor(12)
        assertEquals(0, s12.column)
        assertEquals(0, s12.row)
        assertEquals(1, s12.shelf)
        assertEquals(SpatialClipboardHistoryGrid.SHELF_SPACING_METERS, -s12.zMeters, 0.0001f)
    }

    @Test
    fun customShelfDimensions_changeLayout() {
        val g = grid(shelfColumns = 2, shelfRows = 2)
        val s4 = g.slotFor(4)
        assertEquals(1, s4.shelf)
        assertEquals(0, s4.column)
        assertEquals(0, s4.row)
        assertEquals(-0.14f, s4.xMeters, 0.0001f)
        assertEquals(0.11f, s4.yMeters, 0.0001f)
        assertEquals(-0.35f, s4.zMeters, 0.0001f)
    }

    @Test
    fun slotOf_tracksReorderingAndMissingEntries() {
        val g = grid()
        val a = g.add("alpha", nowMs = now)!!
        val b = g.add("beta", nowMs = now + 1)!!
        // b is index 0, a is index 1.
        assertEquals(0, g.slotOf(b.id)!!.column)
        assertEquals(1, g.slotOf(a.id)!!.column)
        assertNull(g.slotOf("missing"))

        g.pin(a.id, nowMs = now + 2)
        assertEquals(0, g.slotOf(a.id)!!.column)
        assertEquals(1, g.slotOf(b.id)!!.column)
    }

    @Test
    fun shelfSlots_coversAllLiveEntries() {
        val g = grid()
        for (i in 0..14) g.add("entry number $i", nowMs = now + i)
        val slots = g.shelfSlots()
        assertEquals(15, slots.size)
        assertEquals(listOf(0, 1), slots.map { it.shelf }.distinct().sorted())
        assertEquals(12, slots.count { it.shelf == 0 })
        assertEquals(3, slots.count { it.shelf == 1 })
        assertTrue(slots.all { it.index == slots.indexOf(it) })
    }

    // ── Snapshot persistence ───────────────────────────────────────────────

    @Test
    fun snapshot_excludesSensitiveEntries() {
        val g = grid()
        val normal = g.add("ordinary note", nowMs = now)!!
        val otp = syntheticOtp()
        val key = syntheticApiKey()
        val bearer = syntheticBearer()
        val secret = g.add("OTP $otp", nowMs = now + 1)!!
        g.add(key, nowMs = now + 2)
        g.add(bearer, nowMs = now + 3)

        val snapshot = g.snapshot(nowMs = now + 10)
        assertEquals(SpatialClipboardHistoryGrid.SNAPSHOT_SCHEMA_VERSION, snapshot.schemaVersion)
        assertEquals(now + 10, snapshot.savedAtMs)
        assertEquals(60, snapshot.maxEntries)
        assertEquals(listOf(normal.id), ids(snapshot.entries))
        assertFalse(snapshot.entries.any { it.isSensitive })
        assertTrue(ids(snapshot.entries).none { it == secret.id })

        val json = g.exportSnapshotJson(nowMs = now + 10)
        assertFalse(json.contains(otp))
        assertFalse(json.contains(key))
        assertFalse(json.contains(bearer))
        assertFalse(json.contains(bearer.removePrefix("Bearer ")))
        assertFalse(json.contains(secret.id))
        assertTrue(json.contains("ordinary note"))
    }

    @Test
    fun exportAndRestoreRoundTrip() {
        val g = grid()
        val note = g.add("Plain note", nowMs = now)!!
        val url = g.add("https://example.com/path", nowMs = now + 1)!!
        g.add(syntheticBearer(), nowMs = now + 2)
        val color = g.add("#123456", nowMs = now + 3)!!
        val jsonEntry = g.add("""{"ok":true}""", nowMs = now + 4)!!
        g.pin(note.id, nowMs = now + 5)

        val json = g.exportSnapshotJson(nowMs = now + 10)
        val decoded = AuraJson.state.decodeFromString(ClipboardGridSnapshot.serializer(), json)
        assertEquals(4, decoded.entries.size)
        assertEquals(SpatialClipboardHistoryGrid.SNAPSHOT_SCHEMA_VERSION, decoded.schemaVersion)
        assertTrue(decoded.entries.none { it.isSensitive })

        val restored = grid()
        assertEquals(4, restored.restoreSnapshotJson(json, nowMs = now + 20))
        val entries = restored.entries
        assertEquals(4, entries.size)
        assertEquals(ClipboardContentKind.URL, entries.first { it.id == url.id }.kind)
        assertEquals(ClipboardContentKind.HEX_COLOR, entries.first { it.id == color.id }.kind)
        assertEquals(ClipboardContentKind.JSON, entries.first { it.id == jsonEntry.id }.kind)
        val restoredNote = entries.first { it.content == "Plain note" }
        assertTrue(restoredNote.pinned)
        assertEquals("Plain note", restoredNote.preview)
    }

    @Test
    fun restore_rejectsSensitiveContentEvenIfLabeledBenign() {
        val otp = syntheticOtp()
        val secretEvent = ClipboardGridSnapshot(
            entries = listOf(
                SpatialClipboardEntry(
                    id = "evil-1",
                    kind = ClipboardContentKind.TEXT,
                    content = "Your code is $otp",
                    preview = "Your code is $otp",
                ),
                SpatialClipboardEntry(
                    id = "evil-2",
                    kind = ClipboardContentKind.SENSITIVE_SECRET,
                    content = "ordinary text",
                    preview = "ordinary text",
                    masked = true,
                ),
            ),
        )
        val g = grid()
        assertEquals(0, g.restoreSnapshot(secretEvent, nowMs = now))
        assertTrue(g.entries.isEmpty())
        assertTrue(g.state.value.entries.isEmpty())
    }

    @Test
    fun restoreMerge_skipsDuplicatesAndMergeFalseReplaces() {
        val source = grid()
        source.add("Shared note", nowMs = now)
        source.add("Fresh note", nowMs = now + 1)
        val snapshot = source.snapshot(nowMs = now + 2)

        val target = grid()
        val existing = target.add("Shared note", nowMs = now + 3)!!
        target.add("Existing only", nowMs = now + 4)!!

        val merged = target.restoreSnapshot(snapshot, merge = true, nowMs = now + 5)
        assertEquals(1, merged)
        assertEquals(3, target.entries.size)
        assertEquals(1, target.entries.count { it.content == "Shared note" })
        assertNotNull(target.entries.firstOrNull { it.content == "Fresh note" })
        assertEquals(existing.id, target.entries.first { it.content == "Shared note" }.id)

        val replacement = target.restoreSnapshot(snapshot, merge = false, nowMs = now + 6)
        assertEquals(2, replacement)
        assertEquals(2, target.entries.size)
        assertNull(target.entries.firstOrNull { it.content == "Existing only" })
    }

    @Test
    fun restore_respectsCapacityAndMalformedJsonIsIgnored() {
        val g = grid(maxEntries = 2)
        g.add("keep", nowMs = now)
        assertEquals(0, g.restoreSnapshotJson("not json at all", merge = true, nowMs = now + 1))
        assertEquals(1, g.entries.size)

        val source = grid()
        source.add("one", nowMs = now)
        source.add("two", nowMs = now + 1)
        source.add("three", nowMs = now + 2)
        val snapshot = source.snapshot(nowMs = now + 3)

        assertEquals(3, g.restoreSnapshot(snapshot, merge = false, nowMs = now + 4))
        assertEquals(2, g.entries.size)
        assertEquals(listOf("three", "two"), g.entries.map { it.content })
    }
}
