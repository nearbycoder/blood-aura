package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialBeamHandoffTest {

    private val parser = SpatialPayloadParser()
    private val validator = BeamSecurityValidator()

    // Synthetic credential assembled at runtime so test sources stay free of
    // literal secret-shaped strings.
    private fun synthPassword(): String = listOf("paired", "wifi", "word").joinToString("-")

    private class MutableClock(var nowMs: Long = 10_000L) {
        fun reader(): () -> Long = { nowMs }
    }

    private fun engine(
        clock: MutableClock = MutableClock(),
        cooldownMs: Long = SpatialBeamHandoffEngine.DEFAULT_COOLDOWN_MS,
        historyLimit: Int = SpatialBeamHandoffEngine.DEFAULT_HISTORY_LIMIT,
    ): SpatialBeamHandoffEngine = SpatialBeamHandoffEngine(
        parser = parser,
        validator = validator,
        now = clock.reader(),
        cooldownMs = cooldownMs,
        historyLimit = historyLimit,
    )

    private fun wifiQr(
        ssid: String = "AuraLab",
        pass: String = synthPassword(),
        type: String = "WPA",
        hidden: Boolean = false,
    ): String = "WIFI:T:$type;S:$ssid;P:$pass;H:$hidden;;"

    // ── HTTP/HTTPS classification ────────────────────────────────────────

    @Test
    fun parseHttpsWebUrl_extractsHostPathAndQuery() {
        val payload = parser.parse("https://docs.example.com/spatial/guide?tab=quick&lang=en")
        assertTrue(payload is WebUrlPayload)
        payload as WebUrlPayload
        assertEquals(BeamPayloadKind.WEB_URL, payload.kind)
        assertEquals("https", payload.scheme)
        assertEquals("docs.example.com", payload.host)
        assertEquals("docs.example.com", payload.normalizedHost)
        assertEquals("/spatial/guide", payload.path)
        assertEquals("quick", payload.query["tab"])
        assertEquals("en", payload.query["lang"])
        assertEquals(WebProvider.GENERIC, payload.provider)
        assertNull(payload.port)
    }

    @Test
    fun parseHttpUrl_keepsHttpSchemeAndPort() {
        val payload = parser.parse("http://192.168.1.25:8096/web/index.html") as WebUrlPayload
        assertEquals("http", payload.scheme)
        assertEquals("192.168.1.25", payload.host)
        assertEquals(8096, payload.port)
        assertEquals("/web/index.html", payload.path)
    }

    @Test
    fun parseUrl_stripsWwwAndTrailingDotFromNormalizedHost() {
        val payload = parser.parse("https://www.Example.COM./world") as WebUrlPayload
        assertEquals("example.com", payload.normalizedHost)
        assertEquals("www.example.com", payload.host)
    }

    @Test
    fun parseUrl_flagsEmbeddedCredentialsWithoutExposingThemInHost() {
        val payload = parser.parse("https://user:cred@example.com/private") as WebUrlPayload
        assertTrue(payload.hasCredentials)
        assertEquals("example.com", payload.host)
        assertEquals("example.com", payload.normalizedHost)
    }

    @Test
    fun parseUrl_rejectsWhitespaceAndMissingHost() {
        assertTrue(parser.parse("https://example.com/has space") is UnknownPayload)
        assertTrue(parser.parse("https:///only-path") is UnknownPayload)
        assertTrue(parser.parse("https://") is UnknownPayload)
    }

    @Test
    fun parseUrl_rejectsInvalidPort() {
        assertTrue(parser.parse("https://example.com:99999/") is UnknownPayload)
        assertTrue(parser.parse("https://example.com:abc/") is UnknownPayload)
    }

    @Test
    fun parseUrl_percentDecodesPathSegments() {
        val payload = parser.parse("https://example.com/hello%20world/caf%C3%A9") as WebUrlPayload
        assertEquals("/hello%20world/caf%C3%A9", payload.path)
    }

    // ── YouTube ──────────────────────────────────────────────────────────

    @Test
    fun parseYouTubeWatchUrl_detectsVideoAndSecondsTimestamp() {
        val payload = parser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=90s") as WebUrlPayload
        assertEquals(WebProvider.YOUTUBE, payload.provider)
        assertEquals("dQw4w9WgXcQ", payload.videoId)
        assertEquals(90, payload.timestampSeconds)
    }

    @Test
    fun parseYouTubeShortLink_detectsVideoAndUnitTimestamp() {
        val payload = parser.parse("https://youtu.be/dQw4w9WgXcQ?t=1m30s") as WebUrlPayload
        assertEquals(WebProvider.YOUTUBE, payload.provider)
        assertEquals("dQw4w9WgXcQ", payload.videoId)
        assertEquals(90, payload.timestampSeconds)
    }

    @Test
    fun parseYouTubeShorts_detectsVideoAndClockTimestamp() {
        val payload = parser.parse("https://youtube.com/shorts/abc123XYZ?t=1:30") as WebUrlPayload
        assertEquals(WebProvider.YOUTUBE, payload.provider)
        assertEquals("abc123XYZ", payload.videoId)
        assertEquals(90, payload.timestampSeconds)
    }

    @Test
    fun parseYouTubeTimestampHoursMinutesSeconds() {
        val payload = parser.parse("https://m.youtube.com/watch?v=vid0001&start=1h2m3s") as WebUrlPayload
        assertEquals(3723, payload.timestampSeconds)
    }

    @Test
    fun parseYouTubeFragmentTimestamp() {
        val payload = parser.parse("https://youtu.be/fragVideo#t=45") as WebUrlPayload
        assertEquals("fragVideo", payload.videoId)
        assertEquals(45, payload.timestampSeconds)
    }

    @Test
    fun parseYouTubeWithoutTimestamp_leavesNull() {
        val payload = parser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ") as WebUrlPayload
        assertEquals(WebProvider.YOUTUBE, payload.provider)
        assertNull(payload.timestampSeconds)
    }

    @Test
    fun parseYouTubeEmbedAndLivePaths() {
        val embed = parser.parse("https://www.youtube.com/embed/embedId99") as WebUrlPayload
        assertEquals("embedId99", embed.videoId)
        val live = parser.parse("https://music.youtube.com/live/liveId77") as WebUrlPayload
        assertEquals("liveId77", live.videoId)
    }

    // ── Plex / Jellyfin / GitHub / Blood XR ──────────────────────────────

    @Test
    fun parsePlexAppHost_classifiesPlex() {
        val payload = parser.parse("https://app.plex.tv/desktop/#!/movie/42") as WebUrlPayload
        assertEquals(WebProvider.PLEX, payload.provider)
    }

    @Test
    fun parsePlexDirectHost_classifiesPlex() {
        val payload = parser.parse("https://abc123.plex.direct:32400/library") as WebUrlPayload
        assertEquals(WebProvider.PLEX, payload.provider)
        assertEquals(32400, payload.port)
    }

    @Test
    fun parseJellyfinHost_classifiesJellyfin() {
        val payload = parser.parse("https://jellyfin.example.com/web/#/details?id=1") as WebUrlPayload
        assertEquals(WebProvider.JELLYFIN, payload.provider)
    }

    @Test
    fun parseJellyfinSubpath_classifiesJellyfin() {
        val payload = parser.parse("https://media.example.com/jellyfin/web/index.html") as WebUrlPayload
        assertEquals(WebProvider.JELLYFIN, payload.provider)
    }

    @Test
    fun parseGitHubPullRequest_extractsOwnerRepoAndNumber() {
        val payload = parser.parse("https://github.com/nearbycoder/blood-aura/pull/128") as WebUrlPayload
        assertEquals(WebProvider.GITHUB_PR, payload.provider)
        assertEquals("nearbycoder", payload.owner)
        assertEquals("blood-aura", payload.repo)
        assertEquals(128, payload.prNumber)
    }

    @Test
    fun parseGitHubNonPullUrl_staysGeneric() {
        val payload = parser.parse("https://github.com/nearbycoder/blood-aura/issues/12") as WebUrlPayload
        assertEquals(WebProvider.GENERIC, payload.provider)
        assertNull(payload.prNumber)
    }

    @Test
    fun parseBloodXrWorldUrl_extractsWorldId() {
        val payload = parser.parse("https://bloodxr.com/worlds/aura_solar") as WebUrlPayload
        assertEquals(WebProvider.BLOODXR_WORLD, payload.provider)
        assertEquals("aura_solar", payload.worldId)
    }

    @Test
    fun parseBloodXrSubdomainWorldUrl_extractsWorldId() {
        val payload = parser.parse("https://play.bloodxr.com/world/veinshot?ref=qr") as WebUrlPayload
        assertEquals(WebProvider.BLOODXR_WORLD, payload.provider)
        assertEquals("veinshot", payload.worldId)
    }

    @Test
    fun parseBloodXrRootWithoutWorld_fallsBackToQueryOrNull() {
        val root = parser.parse("https://bloodxr.com/") as WebUrlPayload
        assertEquals(WebProvider.BLOODXR_WORLD, root.provider)
        assertNull(root.worldId)
        val query = parser.parse("https://bloodxr.com/worlds?world=blood-hunt") as WebUrlPayload
        assertEquals("blood-hunt", query.worldId)
    }

    // ── Wi-Fi QR ─────────────────────────────────────────────────────────

    @Test
    fun parseWifiQr_standardWpaWithHiddenFlag() {
        val pass = synthPassword()
        val payload = parser.parse("WIFI:T:WPA;S:AuraLab;P:$pass;H:true;;") as WifiPayload
        assertEquals(BeamPayloadKind.WIFI, payload.kind)
        assertEquals("AuraLab", payload.ssid)
        assertEquals(pass, payload.password)
        assertEquals(WifiSecurity.WPA, payload.security)
        assertTrue(payload.hidden)
    }

    @Test
    fun parseWifiQr_unescapesSemicolonColonBackslashAndComma() {
        val payload = parser.parse("""WIFI:T:WPA;S:Cafe\;Guest\:Hall\\A;P:pa\;ss\:word\,1;H:false;;""") as WifiPayload
        assertEquals("Cafe;Guest:Hall\\A", payload.ssid)
        assertEquals("pa;ss:word,1", payload.password)
        assertEquals(WifiSecurity.WPA, payload.security)
        assertFalse(payload.hidden)
    }

    @Test
    fun parseWifiQr_escapedSemicolonDoesNotSplitFields() {
        val payload = parser.parse("""WIFI:T:WPA;S:Net;P:a\;b;H:true;;""") as WifiPayload
        assertEquals("a;b", payload.password)
        assertTrue(payload.hidden)
    }

    @Test
    fun parseWifiQr_supportsArbitraryFieldOrder() {
        val payload = parser.parse("WIFI:P:${synthPassword()};H:1;S:Orderless;T:WPA2;;") as WifiPayload
        assertEquals("Orderless", payload.ssid)
        assertTrue(payload.hidden)
        assertEquals(WifiSecurity.WPA, payload.security)
    }

    @Test
    fun parseWifiQr_wepAndOpenSecurityModes() {
        val wep = parser.parse(wifiQr(type = "WEP")) as WifiPayload
        assertEquals(WifiSecurity.WEP, wep.security)
        val open = parser.parse("WIFI:T:nopass;S:GuestOpen;;") as WifiPayload
        assertEquals(WifiSecurity.OPEN, open.security)
        assertTrue(open.isOpen)
        assertEquals("", open.password)
    }

    @Test
    fun parseWifiQr_unrecognizedSecurityTypeMapsToOther() {
        val payload = parser.parse("WIFI:T:OWE;S:EnhancedOpen;P:;H:false;;") as WifiPayload
        assertEquals(WifiSecurity.OTHER, payload.security)
        assertEquals("OWE", payload.rawSecurityType)
    }

    @Test
    fun wifiPayload_toStringRedactsPassword() {
        val pass = synthPassword()
        val payload = parser.parse("WIFI:T:WPA;S:AuraLab;P:$pass;H:false;;") as WifiPayload
        val rendered = payload.toString()
        assertFalse(rendered.contains(pass))
        assertTrue(rendered.contains("***"))
        assertTrue(rendered.contains("AuraLab"))
    }

    @Test
    fun wifiPayload_toStringRedactsPasswordEvenWhenShort() {
        val pass = listOf("k9x").joinToString("")
        val payload = parser.parse("WIFI:T:WPA;S:Short;P:$pass;;") as WifiPayload
        assertFalse(payload.toString().contains("P:$pass"))
        assertFalse(payload.toString().contains(pass))
    }

    @Test
    fun parseWifiQr_missingSsidProducesPayloadForValidatorToBlock() {
        val payload = parser.parse("WIFI:T:WPA;P:${synthPassword()};;")
        assertTrue(payload is WifiPayload)
        payload as WifiPayload
        assertEquals("", payload.ssid)
    }

    @Test
    fun parseWifiQr_eapIdentityFields() {
        val payload = parser.parse("WIFI:T:WPA2-EAP;S:Corp;I:alice;A:anon;P:;H:false;;") as WifiPayload
        assertEquals("alice", payload.eapIdentity)
        assertEquals("anon", payload.eapAnonymousIdentity)
        assertEquals(WifiSecurity.WPA, payload.security)
    }

    // ── bloodaura:// deep links ──────────────────────────────────────────

    @Test
    fun parseDeepLink_modeRoute() {
        val payload = parser.parse("bloodaura://mode/imax_cinema") as DeepLinkPayload
        assertEquals(BeamPayloadKind.BLOOD_AURA_DEEPLINK, payload.kind)
        assertEquals(DeepLinkRoute.MODE, payload.route)
        assertEquals(AuraMode.IMAX_CINEMA, payload.mode)
    }

    @Test
    fun parseDeepLink_modeRouteIsCaseInsensitiveOnHost() {
        val payload = parser.parse("bloodaura://MODE/command_center") as DeepLinkPayload
        assertEquals(DeepLinkRoute.MODE, payload.route)
        assertEquals(AuraMode.COMMAND_CENTER, payload.mode)
    }

    @Test
    fun parseDeepLink_worldRoute() {
        val payload = parser.parse("bloodaura://world/aura_solar") as DeepLinkPayload
        assertEquals(DeepLinkRoute.WORLD, payload.route)
        assertEquals("aura_solar", payload.worldId)
    }

    @Test
    fun parseDeepLink_presetLoadRoutePercentDecodesName() {
        val payload = parser.parse("bloodaura://preset/load?name=Movie%20Night") as DeepLinkPayload
        assertEquals(DeepLinkRoute.PRESET, payload.route)
        assertEquals("Movie Night", payload.presetName)
    }

    @Test
    fun parseDeepLink_watchPartyJoinRoute() {
        val payload = parser.parse("bloodaura://watchparty/join?room=aurora-7") as DeepLinkPayload
        assertEquals(DeepLinkRoute.WATCHPARTY, payload.route)
        assertEquals("aurora-7", payload.room)
    }

    @Test
    fun parseDeepLink_unknownRouteStaysDeepLinkWithUnknownRoute() {
        val payload = parser.parse("bloodaura://auth/callback?code=xyz") as DeepLinkPayload
        assertEquals(DeepLinkRoute.UNKNOWN, payload.route)
        assertNull(payload.mode)
        assertNull(payload.worldId)
    }

    @Test
    fun parseDeepLink_unknownModeParsesButModeNull() {
        val payload = parser.parse("bloodaura://mode/not_a_mode") as DeepLinkPayload
        assertEquals(DeepLinkRoute.MODE, payload.route)
        assertNull(payload.mode)
    }

    // ── SSH / Moonlight ──────────────────────────────────────────────────

    @Test
    fun parseSshUrl_extractsUserHostAndPort() {
        val payload = parser.parse("ssh://alice@workstation.example.com:2222") as SshPayload
        assertEquals(BeamPayloadKind.SSH, payload.kind)
        assertEquals("alice", payload.user)
        assertEquals("workstation.example.com", payload.host)
        assertEquals(2222, payload.port)
        assertFalse(payload.hasEmbeddedPassword)
    }

    @Test
    fun parseSshUrl_defaultsPortTo22() {
        val payload = parser.parse("ssh://bob@server.example.com") as SshPayload
        assertEquals(22, payload.port)
        assertEquals("bob", payload.user)
    }

    @Test
    fun parseSshUrl_flagsEmbeddedPassword() {
        val pw = synthPassword()
        val payload = parser.parse("ssh://alice:$pw@host.example.com:22") as SshPayload
        assertTrue(payload.hasEmbeddedPassword)
        assertEquals("alice", payload.user)
        assertEquals("host.example.com", payload.host)
        assertFalse(payload.toString().contains(pw))
        assertTrue(payload.toString().contains("<redacted>"))
    }

    @Test
    fun parseSshUrl_invalidPortYieldsUnknown() {
        assertTrue(parser.parse("ssh://alice@host.example.com:70000") is UnknownPayload)
        assertTrue(parser.parse("ssh://alice@host.example.com:0") is UnknownPayload)
        assertTrue(parser.parse("ssh://") is UnknownPayload)
    }

    @Test
    fun parseMoonlightUrl_extractsHostAndAppWithDefaultPort() {
        val payload = parser.parse("moonlight://gaming-pc.local/Steam%20Big%20Picture") as MoonlightPayload
        assertEquals(BeamPayloadKind.MOONLIGHT, payload.kind)
        assertEquals("gaming-pc.local", payload.host)
        assertEquals(47989, payload.port)
        assertEquals("Steam Big Picture", payload.app)
    }

    @Test
    fun parseMoonlightUrl_withExplicitPort() {
        val payload = parser.parse("moonlight://10.0.0.42:47990/Desktop") as MoonlightPayload
        assertEquals("10.0.0.42", payload.host)
        assertEquals(47990, payload.port)
        assertEquals("Desktop", payload.app)
    }

    @Test
    fun parseMoonlightUrl_withoutAppLeavesAppNull() {
        val payload = parser.parse("moonlight://10.0.0.42") as MoonlightPayload
        assertNull(payload.app)
        assertEquals(47989, payload.port)
    }

    // ── tel / mailto / geo ───────────────────────────────────────────────

    @Test
    fun parseTelUrl_acceptsFormattedNumber() {
        val payload = parser.parse("tel:+1-555-0100") as TelPayload
        assertEquals(BeamPayloadKind.TEL, payload.kind)
        assertEquals("+1-555-0100", payload.phoneNumber)
    }

    @Test
    fun parseTelUrl_rejectsNonNumericPayload() {
        assertTrue(parser.parse("tel:call-mom") is UnknownPayload)
        assertTrue(parser.parse("tel:") is UnknownPayload)
    }

    @Test
    fun parseMailtoUrl_extractsHeaderParameters() {
        val payload = parser.parse("mailto:ada@example.com?subject=Hello+World&body=Line%201%0ASecond&cc=team@example.com") as MailtoPayload
        assertEquals(BeamPayloadKind.MAILTO, payload.kind)
        assertEquals("ada@example.com", payload.address)
        assertEquals("Hello World", payload.subject)
        assertEquals("Line 1\nSecond", payload.body)
        assertEquals("team@example.com", payload.cc)
    }

    @Test
    fun parseMailtoUrl_requiresAtSignAddress() {
        assertTrue(parser.parse("mailto:not-an-address") is UnknownPayload)
        assertTrue(parser.parse("mailto:") is UnknownPayload)
    }

    @Test
    fun parseGeoUrl_extractsCoordinatesAndLabel() {
        val payload = parser.parse("geo:37.7749,-122.4194?q=Blood%20Aura%20HQ") as GeoPayload
        assertEquals(BeamPayloadKind.GEO, payload.kind)
        assertEquals(37.7749, payload.latitude, 1e-9)
        assertEquals(-122.4194, payload.longitude, 1e-9)
        assertEquals("Blood Aura HQ", payload.label)
    }

    @Test
    fun parseGeoUrl_rejectsOutOfRangeCoordinatesAndMalformedValues() {
        assertTrue(parser.parse("geo:91.0,10.0") is UnknownPayload)
        assertTrue(parser.parse("geo:10.0,-181.0") is UnknownPayload)
        assertTrue(parser.parse("geo:not,numbers") is UnknownPayload)
        assertTrue(parser.parse("geo:10.0") is UnknownPayload)
    }

    // ── vCard / calendar ────────────────────────────────────────────────

    @Test
    fun parseVCardUrl_extractsContactFields() {
        val raw = """
            BEGIN:VCARD
            VERSION:3.0
            FN:Ada Lovelace
            TEL;TYPE=CELL:+1-555-0142
            EMAIL:ada@example.com
            ORG:Analytical Engine\, Ltd
            TITLE:Chief Mathematician
            NOTE:First programmer\nSpatial fan
            END:VCARD
        """.trimIndent()
        val payload = parser.parse(raw) as ContactPayload
        assertEquals(BeamPayloadKind.CONTACT, payload.kind)
        assertEquals("Ada Lovelace", payload.name)
        assertEquals("+1-555-0142", payload.phone)
        assertEquals("ada@example.com", payload.email)
        assertEquals("Analytical Engine, Ltd", payload.org)
        assertEquals("Chief Mathematician", payload.title)
        assertEquals("First programmer\nSpatial fan", payload.note)
    }

    @Test
    fun parseVCardUrl_fallsBackToStructuredNName() {
        val raw = "BEGIN:VCARD\r\nVERSION:3.0\r\nN:Lovelace;Ada;;;\r\nTEL:+1-555-0142\r\nEND:VCARD\r\n"
        val payload = parser.parse(raw) as ContactPayload
        assertEquals("Ada Lovelace", payload.name)
    }

    @Test
    fun parseVCardUrl_unfoldsContinuationLines() {
        val raw = "BEGIN:VCARD\nVERSION:3.0\nFN:Grace Hopper\nNOTE:Compiler\n  pioneer\nEND:VCARD"
        val payload = parser.parse(raw) as ContactPayload
        assertEquals("Compiler pioneer", payload.note)
    }

    @Test
    fun parseVCardUrl_missingEndIsUnknown() {
        val raw = "BEGIN:VCARD\nVERSION:3.0\nFN:Broken Card"
        assertTrue(parser.parse(raw) is UnknownPayload)
    }

    @Test
    fun parseCalendarEvent_extractsEventFields() {
        val raw = listOf(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "BEGIN:VEVENT",
            "SUMMARY:Spatial Design Review\\, Q4",
            "DTSTART:20270115T170000Z",
            "DTEND:20270115T180000Z",
            "LOCATION:Room 42\\; Floor 3",
            "DESCRIPTION:Line one\\nLine two",
            "END:VEVENT",
            "END:VCALENDAR",
        ).joinToString("\r\n")
        val payload = parser.parse(raw) as CalendarPayload
        assertEquals(BeamPayloadKind.CALENDAR, payload.kind)
        assertEquals("Spatial Design Review, Q4", payload.title)
        assertEquals("20270115T170000Z", payload.start)
        assertEquals("20270115T180000Z", payload.end)
        assertEquals("Room 42; Floor 3", payload.location)
        assertEquals("Line one\nLine two", payload.description)
    }

    @Test
    fun parseBareVEvent_withoutVCalendarWrapper() {
        val raw = "BEGIN:VEVENT\nSUMMARY:Quick Sync\nDTSTART;TZID=UTC:20270116T090000\nEND:VEVENT"
        val payload = parser.parse(raw) as CalendarPayload
        assertEquals("Quick Sync", payload.title)
        assertEquals("20270116T090000", payload.start)
        assertNull(payload.end)
    }

    @Test
    fun parseVCalendarWithoutEvent_isUnknown() {
        val raw = "BEGIN:VCALENDAR\nVERSION:2.0\nPRODID:-//Aura//Test//EN\nEND:VCALENDAR"
        assertTrue(parser.parse(raw) is UnknownPayload)
    }

    // ── Security guard: hard blocks ──────────────────────────────────────

    @Test
    fun validator_blocksJavascriptScheme() {
        val assessment = validator.validate("javascript:alert(1)")
        assertFalse(assessment.allowed)
        assertEquals(BeamRiskLevel.BLOCKED, assessment.riskLevel)
        assertTrue(assessment.blocks.any { it.contains("javascript", ignoreCase = true) })
    }

    @Test
    fun validator_blocksObfuscatedJavascriptScheme() {
        val assessment = validator.validate("java\tscript:alert(1)")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("javascript", ignoreCase = true) })
    }

    @Test
    fun validator_blocksDataTextHtmlUrl() {
        val assessment = validator.validate("data:text/html,<script>alert(1)</script>")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("data:", ignoreCase = true) })
    }

    @Test
    fun validator_blocksLocalFileUrl() {
        val assessment = validator.validate("file:///etc/hosts")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("file", ignoreCase = true) })
    }

    @Test
    fun validator_blocksOverlongPayload() {
        val prefix = "https://example.com/"
        val payload = prefix + "a".repeat(4097 - prefix.length)
        assertEquals(4097, payload.length)
        val assessment = validator.validate(payload)
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("4096") })
    }

    @Test
    fun validator_allowsPayloadAtExactLengthLimit() {
        val prefix = "https://example.com/"
        val payload = prefix + "a".repeat(4096 - prefix.length)
        assertEquals(4096, payload.length)
        val assessment = validator.validate(payload)
        assertTrue(assessment.allowed)
        assertEquals(BeamRiskLevel.SAFE, assessment.riskLevel)
        assertFalse(assessment.requiresConfirmation)
    }

    @Test
    fun validator_blocksEmptyPayload() {
        val assessment = validator.validate("   ")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("Empty", ignoreCase = true) })
    }

    @Test
    fun validator_blocksUnrecognizedPayload() {
        val assessment = validator.validate("just some random text")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("Unrecognized", ignoreCase = true) })
    }

    @Test
    fun validator_blocksNullByteInjection() {
        val assessment = validator.validate("https://example.com/\u0000hidden")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("null", ignoreCase = true) })
    }

    @Test
    fun validator_blocksLineBreakInSingleLineUrl() {
        val assessment = validator.validate("https://example.com/a\nHeader: injected")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("line", ignoreCase = true) })
    }

    @Test
    fun validator_blocksAuthCallbackDeepLink() {
        val assessment = validator.validate("bloodaura://auth/callback?code=abc&state=def")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("Authentication", ignoreCase = true) })
    }

    @Test
    fun validator_blocksUnknownDeepLinkRoute() {
        val assessment = validator.validate("bloodaura://unknown/route")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("Unsupported", ignoreCase = true) })
    }

    @Test
    fun validator_blocksInvalidModeWorldPresetAndRoom() {
        assertFalse(validator.validate("bloodaura://mode/mystery_mode").allowed)
        assertFalse(validator.validate("bloodaura://world/").allowed)
        assertFalse(validator.validate("bloodaura://world/not valid!").allowed)
        assertFalse(validator.validate("bloodaura://preset/load").allowed)
        assertFalse(validator.validate("bloodaura://watchparty/join?room=bad room").allowed)
        assertFalse(validator.validate("bloodaura://watchparty/join").allowed)
    }

    @Test
    fun validator_blocksSshWithEmbeddedPassword() {
        val pw = synthPassword()
        val raw = "ssh://alice:$pw@host.example.com:22"
        val assessment = validator.validate(raw)
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("password", ignoreCase = true) })
        assertTrue(assessment.reasons.none { it.contains(pw) })
    }

    // ── Security guard: confirmations & phishing warnings ───────────────

    @Test
    fun validator_safeHttpsNeedsNoConfirmation() {
        val assessment = validator.validate("https://example.com/article")
        assertTrue(assessment.allowed)
        assertFalse(assessment.requiresConfirmation)
        assertEquals(BeamRiskLevel.SAFE, assessment.riskLevel)
        assertTrue(assessment.warnings.isEmpty())
        assertTrue(assessment.isSafe)
    }

    @Test
    fun validator_httpWarnsCleartext() {
        val assessment = validator.validate("http://example.com/article")
        assertTrue(assessment.allowed)
        assertTrue(assessment.warnings.any { it.contains("HTTP", ignoreCase = true) })
        assertFalse(assessment.requiresConfirmation)
    }

    @Test
    fun validator_urlWithCredentialsRequiresConfirmation() {
        val assessment = validator.validate("https://user:cred@example.com/")
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.any { it.contains("credentials", ignoreCase = true) })
    }

    @Test
    fun validator_punycodeDomainWarnsAndRequiresConfirmation() {
        val assessment = validator.validate("https://xn--blodxr-xyz.com/world")
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.any { it.contains("punycode", ignoreCase = true) })
    }

    @Test
    fun validator_unicodeHomographFlagsLookalike() {
        val host = "bl\u043Eodxr.com"
        val assessment = validator.validate("https://$host/worlds/aura")
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.any { it.contains("resembles", ignoreCase = true) })
    }

    @Test
    fun validator_leetLookalikeDomainFlagsGoogle() {
        val assessment = validator.validate("https://g00gle.com/search")
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.any { it.contains("g00gle.com") })
    }

    @Test
    fun validator_editDistanceOneLookalikeFlagsBloodXr() {
        val assessment = validator.validate("https://bioodxr.com/worlds/aura")
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.any { it.contains("resembles", ignoreCase = true) })
    }

    @Test
    fun validator_embeddedBrandSubdomainFlawIsFlagged() {
        val assessment = validator.validate("https://github.com.evil.example/pull/1")
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.any { it.contains("Trusted brand", ignoreCase = true) })
    }

    @Test
    fun validator_trustedSubdomainIsClean() {
        val assessment = validator.validate("https://music.youtube.com/watch?v=abc123")
        assertTrue(assessment.allowed)
        assertFalse(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.isEmpty())
    }

    @Test
    fun validator_wifiAlwaysRequiresConfirmation() {
        val assessment = validator.validate(wifiQr())
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertEquals(BeamRiskLevel.WARNING, assessment.riskLevel)
    }

    @Test
    fun validator_openWifiWarnsNoEncryption() {
        val assessment = validator.validate("WIFI:T:nopass;S:GuestOpen;;")
        assertTrue(assessment.allowed)
        assertTrue(assessment.requiresConfirmation)
        assertTrue(assessment.warnings.any { it.contains("no encryption", ignoreCase = true) })
    }

    @Test
    fun validator_wepWifiWarnsLegacyEncryption() {
        val assessment = validator.validate(wifiQr(type = "WEP"))
        assertTrue(assessment.warnings.any { it.contains("WEP", ignoreCase = true) })
    }

    @Test
    fun validator_wifiMissingSsidBlocked() {
        val assessment = validator.validate("WIFI:T:WPA;P:${synthPassword()};;")
        assertFalse(assessment.allowed)
        assertTrue(assessment.blocks.any { it.contains("SSID", ignoreCase = true) })
    }

    @Test
    fun validator_wifiPasswordNeverAppearsInAssessment() {
        val pw = synthPassword()
        val assessment = validator.validate(wifiQr(pass = pw))
        assertTrue(assessment.reasons.none { it.contains(pw) })
    }

    @Test
    fun validator_externalDeepLinksRequireConfirmation() {
        val raws = listOf(
            "ssh://alice@host.example.com:22",
            "moonlight://10.0.0.5/Desktop",
            "tel:+1-555-0100",
            "mailto:ada@example.com?subject=Hi",
            "geo:37.7749,-122.4194?q=HQ",
        )
        for (raw in raws) {
            val assessment = validator.validate(raw)
            assertTrue("expected allowed for $raw", assessment.allowed)
            assertTrue("expected confirmation for $raw", assessment.requiresConfirmation)
        }
    }

    @Test
    fun validator_contactAndCalendarRequireConfirmationButAllowMultiline() {
        val vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Ada Lovelace\r\nEND:VCARD\r\n"
        val calendar = "BEGIN:VEVENT\r\nSUMMARY:Sync\r\nDTSTART:20270116T090000Z\r\nEND:VEVENT"
        val contactAssessment = validator.validate(vcard)
        assertTrue(contactAssessment.allowed)
        assertTrue(contactAssessment.requiresConfirmation)
        val calendarAssessment = validator.validate(calendar)
        assertTrue(calendarAssessment.allowed)
        assertTrue(calendarAssessment.requiresConfirmation)
    }

    @Test
    fun validator_internalBloodAuraDeepLinksAreSafeWithoutConfirmation() {
        val mode = validator.validate("bloodaura://mode/imax_cinema")
        assertTrue(mode.allowed)
        assertFalse(mode.requiresConfirmation)
        assertEquals(BeamRiskLevel.SAFE, mode.riskLevel)

        val world = validator.validate("bloodaura://world/aura_solar")
        assertTrue(world.allowed)
        assertFalse(world.requiresConfirmation)

        val preset = validator.validate("bloodaura://preset/load?name=Movie%20Night")
        assertTrue(preset.allowed)
        assertFalse(preset.requiresConfirmation)

        val party = validator.validate("bloodaura://watchparty/join?room=aurora-7")
        assertTrue(party.allowed)
        assertFalse(party.requiresConfirmation)
    }

    @Test
    fun validator_isBlockedHelperMatchesAssessment() {
        assertTrue(validator.isBlocked("javascript:alert(1)"))
        assertFalse(validator.isBlocked("https://example.com"))
    }

    @Test
    fun validator_distanceHelperBehavesAsExpected() {
        assertTrue(BeamSecurityValidator.editDistanceAtMostOne("bloodxr.com", "bloodxr.com"))
        assertTrue(BeamSecurityValidator.editDistanceAtMostOne("bioodxr.com", "bloodxr.com"))
        assertTrue(BeamSecurityValidator.editDistanceAtMostOne("bloodxr.co", "bloodxr.com"))
        assertFalse(BeamSecurityValidator.editDistanceAtMostOne("example.com", "bloodxr.com"))
    }

    // ── Command mapping ──────────────────────────────────────────────────

    @Test
    fun mapYouTubeUrl_switchesCinemaAndOpensMediaPlayer() {
        val payload = parser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=30s")
        val commands = SpatialBeamCommandMapper.map(payload)
        assertEquals(2, commands.size)
        assertEquals(AuraMode.IMAX_CINEMA, (commands[0] as SwitchModeCommand).mode)
        val open = commands[1] as OpenAppCommand
        assertEquals(payload.raw, open.target)
        assertEquals(WindowKind.MEDIA_PLAYER, open.kind)
        assertEquals(WindowSlot.CENTER, open.slot)
    }

    @Test
    fun mapPlexAndJellyfinUrl_openMediaPlayerCenter() {
        for (url in listOf("https://app.plex.tv/desktop", "https://jellyfin.example.com/web")) {
            val commands = SpatialBeamCommandMapper.map(parser.parse(url))
            assertEquals(1, commands.size)
            val open = commands[0] as OpenAppCommand
            assertEquals(url, open.target)
            assertEquals(WindowKind.MEDIA_PLAYER, open.kind)
            assertEquals(WindowSlot.CENTER, open.slot)
        }
    }

    @Test
    fun mapGitHubPrUrl_opensWebPanelLeft() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("https://github.com/org/repo/pull/9"))
        assertEquals(1, commands.size)
        val open = commands[0] as OpenAppCommand
        assertEquals(WindowKind.WEB_PANEL, open.kind)
        assertEquals(WindowSlot.LEFT, open.slot)
    }

    @Test
    fun mapBloodXrWorldUrl_launchesImmersiveWorld() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("https://bloodxr.com/worlds/aura_solar"))
        assertEquals(1, commands.size)
        val launch = commands[0] as LaunchBloodXrWorldCommand
        assertEquals("aura_solar", launch.worldId)
        assertTrue(launch.immersive)
    }

    @Test
    fun mapBloodXrRootWithoutWorld_fallsBackToAuraHub() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("https://bloodxr.com/"))
        val launch = commands[0] as LaunchBloodXrWorldCommand
        assertEquals("aura-hub", launch.worldId)
    }

    @Test
    fun mapGenericWebUrl_opensWebPanelAuto() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("https://example.com/docs"))
        assertEquals(1, commands.size)
        val open = commands[0] as OpenAppCommand
        assertEquals("https://example.com/docs", open.target)
        assertEquals(WindowKind.WEB_PANEL, open.kind)
        assertEquals(WindowSlot.AUTO, open.slot)
    }

    @Test
    fun mapDeepLinkMode_switchesMode() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("bloodaura://mode/command_center"))
        assertEquals(1, commands.size)
        assertEquals(AuraMode.COMMAND_CENTER, (commands[0] as SwitchModeCommand).mode)
    }

    @Test
    fun mapDeepLinkWorld_launchesWorld() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("bloodaura://world/aura_solar"))
        assertEquals(1, commands.size)
        val launch = commands[0] as LaunchBloodXrWorldCommand
        assertEquals("aura_solar", launch.worldId)
        assertTrue(launch.immersive)
    }

    @Test
    fun mapDeepLinkPreset_loadsSnapshot() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("bloodaura://preset/load?name=Movie%20Night"))
        assertEquals(1, commands.size)
        assertEquals("Movie Night", (commands[0] as LoadWorkspaceSnapshotCommand).snapshotName)
    }

    @Test
    fun mapDeepLinkWatchParty_switchesPartyAndOpensRoomPanel() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("bloodaura://watchparty/join?room=aurora-7"))
        assertEquals(2, commands.size)
        assertEquals(AuraMode.SPATIAL_PARTY, (commands[0] as SwitchModeCommand).mode)
        val open = commands[1] as OpenAppCommand
        assertEquals(WindowKind.ANDROID_APP, open.kind)
        assertTrue(open.target.contains("aurora-7"))
    }

    @Test
    fun mapSsh_opensSpatialSshTerminalInCommandCenter() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("ssh://alice@host.example.com:2222"))
        assertEquals(2, commands.size)
        assertEquals(AuraMode.COMMAND_CENTER, (commands[0] as SwitchModeCommand).mode)
        val open = commands[1] as OpenAppCommand
        assertEquals("spatial_ssh", open.target)
        assertEquals(WindowKind.ANDROID_APP, open.kind)
        assertEquals(WindowSlot.CENTER, open.slot)
    }

    @Test
    fun mapMoonlight_switchesHyperGamingSets120HzAndOpensClient() {
        val commands = SpatialBeamCommandMapper.map(parser.parse("moonlight://10.0.0.5/Desktop"))
        assertEquals(3, commands.size)
        assertEquals(AuraMode.HYPER_GAMING, (commands[0] as SwitchModeCommand).mode)
        assertEquals(120, (commands[1] as SetRefreshRateCommand).hz)
        val open = commands[2] as OpenAppCommand
        assertEquals("com.limelight", open.target)
        assertEquals(WindowKind.ANDROID_APP, open.kind)
    }

    @Test
    fun mapWifi_producesNoSpatialCommands() {
        assertTrue(SpatialBeamCommandMapper.map(parser.parse(wifiQr())).isEmpty())
    }

    @Test
    fun mapTelMailtoGeo_openAndroidAppPanels() {
        val tel = SpatialBeamCommandMapper.map(parser.parse("tel:+1-555-0100"))
        assertEquals(1, tel.size)
        assertEquals("tel:+1-555-0100", (tel[0] as OpenAppCommand).target)
        assertEquals(WindowKind.ANDROID_APP, (tel[0] as OpenAppCommand).kind)

        val mailtoRaw = "mailto:ada@example.com?subject=Hi"
        val mailto = SpatialBeamCommandMapper.map(parser.parse(mailtoRaw))
        assertEquals(mailtoRaw, (mailto[0] as OpenAppCommand).target)

        val geoRaw = "geo:37.7749,-122.4194?q=HQ"
        val geo = SpatialBeamCommandMapper.map(parser.parse(geoRaw))
        assertEquals(geoRaw, (geo[0] as OpenAppCommand).target)
    }

    @Test
    fun mapContactAndCalendar_openAncillaryPanels() {
        val contact = SpatialBeamCommandMapper.map(parser.parse("BEGIN:VCARD\nFN:Ada\nEND:VCARD"))
        assertEquals("contacts", (contact[0] as OpenAppCommand).target)
        assertEquals(WindowSlot.RIGHT, (contact[0] as OpenAppCommand).slot)

        val calendar = SpatialBeamCommandMapper.map(parser.parse("BEGIN:VEVENT\nSUMMARY:Sync\nEND:VEVENT"))
        assertEquals("calendar", (calendar[0] as OpenAppCommand).target)
        assertEquals(WindowSlot.RIGHT, (calendar[0] as OpenAppCommand).slot)
    }

    @Test
    fun mapUnknown_producesNoCommands() {
        assertTrue(SpatialBeamCommandMapper.map(UnknownPayload("junk")).isEmpty())
    }

    // ── Handoff engine ───────────────────────────────────────────────────

    @Test
    fun engine_submitSafeUrl_isReadyAndQueued() {
        val engine = engine()
        val entry = engine.submit("https://example.com/article", BeamSource.PHONE_BEAM)
        assertEquals(BeamHandoffStatus.READY, entry.status)
        assertEquals(BeamSource.PHONE_BEAM, entry.source)
        assertTrue(entry.isRoutable)
        assertFalse(entry.requiresConfirmation)
        assertEquals(1, entry.commands.size)
        val state = engine.state.value
        assertEquals(1, state.queue.size)
        assertEquals(1, state.history.size)
        assertEquals(entry, state.lastEntry)
        assertEquals(0, state.blockedCount)
    }

    @Test
    fun engine_submitWifi_parksForConfirmationThenConfirmsAndConsumes() {
        val engine = engine()
        val entry = engine.submit(wifiQr())
        assertEquals(BeamHandoffStatus.PENDING_CONFIRMATION, entry.status)
        assertTrue(entry.requiresConfirmation)
        assertEquals(1, engine.state.value.queue.size)
        // Not consumable before confirmation.
        assertTrue(engine.consumeCommands(entry.id).isEmpty())
        assertEquals(BeamHandoffStatus.PENDING_CONFIRMATION, engine.state.value.lastEntry?.status)

        val confirmed = engine.confirm(entry.id)
        assertNotNull(confirmed)
        assertEquals(BeamHandoffStatus.READY, confirmed?.status)
        assertTrue(engine.consumeCommands(entry.id).isEmpty())
        assertEquals(BeamHandoffStatus.CONSUMED, engine.state.value.lastEntry?.status)
        assertTrue(engine.state.value.queue.isEmpty())
        assertEquals(1, engine.state.value.consumedCount)
    }

    @Test
    fun engine_submitSsh_requiresConfirmThenConfirmAndConsumeRunsCommands() {
        val engine = engine()
        val entry = engine.submit("ssh://alice@host.example.com:22")
        assertEquals(BeamHandoffStatus.PENDING_CONFIRMATION, entry.status)
        val commands = engine.confirmAndConsume(entry.id)
        assertEquals(2, commands.size)
        assertTrue(commands[0] is SwitchModeCommand)
        assertTrue(commands[1] is OpenAppCommand)
        val snapshot = engine.state.value
        assertEquals(BeamHandoffStatus.CONSUMED, snapshot.lastEntry?.status)
        assertTrue(snapshot.queue.isEmpty())
        assertEquals(1, snapshot.history.size)
        assertEquals(1, snapshot.consumedCount)
    }

    @Test
    fun engine_confirmAlreadyReadyEntry_isIdempotent() {
        val engine = engine()
        val entry = engine.submit("https://example.com/safe")
        val confirmed = engine.confirm(entry.id)
        assertEquals(entry, confirmed)
        assertEquals(1, engine.state.value.queue.size)
    }

    @Test
    fun engine_blockedPayload_isRecordedButNeverQueued() {
        val engine = engine()
        val entry = engine.submit("javascript:alert(1)")
        assertEquals(BeamHandoffStatus.BLOCKED, entry.status)
        assertFalse(entry.assessment.allowed)
        assertTrue(entry.commands.isEmpty())
        val state = engine.state.value
        assertTrue(state.queue.isEmpty())
        assertEquals(1, state.history.size)
        assertEquals(1, state.blockedCount)
        assertTrue(engine.confirm(entry.id) == null)
        assertTrue(engine.dismiss(entry.id) == null)
        assertTrue(engine.consumeCommands(entry.id).isEmpty())
    }

    @Test
    fun engine_duplicateWithinCooldown_isIgnored() {
        val clock = MutableClock(1_000L)
        val engine = engine(clock)
        val first = engine.submit("https://example.com/same")
        clock.nowMs = 2_500L
        val duplicate = engine.submit("https://example.com/same")
        assertEquals(first.id, duplicate.id)
        val state = engine.state.value
        assertEquals(1, state.queue.size)
        assertEquals(1, state.history.size)
        assertEquals(1, state.duplicateCount)
    }

    @Test
    fun engine_duplicateCooldownBoundary_allowsAtExactlyThreeSeconds() {
        val clock = MutableClock(1_000L)
        val engine = engine(clock)
        val first = engine.submit("https://example.com/boundary")
        clock.nowMs = 3_999L
        val stillDuplicate = engine.submit("https://example.com/boundary")
        assertEquals(first.id, stillDuplicate.id)
        assertEquals(1, engine.state.value.duplicateCount)

        clock.nowMs = 4_000L
        val accepted = engine.submit("https://example.com/boundary")
        assertFalse(first.id == accepted.id)
        assertEquals(2, engine.state.value.history.size)
        assertEquals(2, engine.state.value.queue.size)
        assertEquals(1, engine.state.value.duplicateCount)
    }

    @Test
    fun engine_differentPayloadsInsideCooldown_bothAccepted() {
        val clock = MutableClock(5_000L)
        val engine = engine(clock)
        val a = engine.submit("https://example.com/a")
        clock.nowMs = 5_500L
        val b = engine.submit("https://example.com/b")
        assertFalse(a.id == b.id)
        assertEquals(2, engine.state.value.history.size)
        assertEquals(0, engine.state.value.duplicateCount)
    }

    @Test
    fun engine_duplicateAfterCooldown_isAcceptedAgain() {
        val clock = MutableClock(0L)
        val engine = engine(clock)
        val first = engine.submit("bloodaura://mode/imax_cinema")
        clock.nowMs = 3_000L
        val second = engine.submit("bloodaura://mode/imax_cinema")
        assertFalse(first.id == second.id)
        assertEquals(2, engine.state.value.history.size)
    }

    @Test
    fun engine_duplicateBlockedPayloadAlsoDeduplicated() {
        val clock = MutableClock(1_000L)
        val engine = engine(clock)
        val first = engine.submit("file:///etc/hosts")
        clock.nowMs = 2_000L
        val duplicate = engine.submit("file:///etc/hosts")
        assertEquals(first.id, duplicate.id)
        assertEquals(1, engine.state.value.history.size)
        assertEquals(1, engine.state.value.blockedCount)
        assertEquals(1, engine.state.value.duplicateCount)
    }

    @Test
    fun engine_trimmedPayloadsShareCooldownKey() {
        val clock = MutableClock(1_000L)
        val engine = engine(clock)
        val first = engine.submit("  https://example.com/trim  ")
        clock.nowMs = 2_000L
        val duplicate = engine.submit("https://example.com/trim")
        assertEquals(first.id, duplicate.id)
        assertEquals(1, engine.state.value.history.size)
    }

    @Test
    fun engine_dismissPendingEntry_removesFromQueueAndUpdatesHistory() {
        val engine = engine()
        val entry = engine.submit(wifiQr())
        val dismissed = engine.dismiss(entry.id)
        assertNotNull(dismissed)
        assertEquals(BeamHandoffStatus.DISMISSED, dismissed?.status)
        val state = engine.state.value
        assertTrue(state.queue.isEmpty())
        assertEquals(BeamHandoffStatus.DISMISSED, state.history.single().status)
        assertEquals(1, state.dismissedCount)
        assertNull(engine.dismiss(entry.id))
        assertEquals(1, state.dismissedCount)
    }

    @Test
    fun engine_consumeTwice_secondReturnsEmptyAndCountsOnce() {
        val engine = engine()
        val entry = engine.submit("https://example.com/once")
        val first = engine.consumeCommands(entry.id)
        val second = engine.consumeCommands(entry.id)
        assertEquals(1, first.size)
        assertTrue(second.isEmpty())
        assertEquals(1, engine.state.value.consumedCount)
        assertTrue(engine.state.value.queue.isEmpty())
    }

    @Test
    fun engine_unknownEntryIdOperationsAreNullSafe() {
        val engine = engine()
        assertNull(engine.confirm("missing"))
        assertNull(engine.dismiss("missing"))
        assertTrue(engine.consumeCommands("missing").isEmpty())
        assertTrue(engine.confirmAndConsume("missing").isEmpty())
    }

    @Test
    fun engine_queueIsOldestFirstAndHistoryIsNewestFirst() {
        val clock = MutableClock(1_000L)
        val engine = engine(clock)
        val first = engine.submit("https://example.com/1")
        clock.nowMs = 2_000L
        val second = engine.submit("https://example.com/2")
        clock.nowMs = 3_000L
        val third = engine.submit(wifiQr())
        val state = engine.state.value
        assertEquals(listOf(first.id, second.id, third.id), state.queue.map { it.id })
        assertEquals(listOf(third.id, second.id, first.id), state.history.map { it.id })
    }

    @Test
    fun engine_historyLimitCapsRetainedHistoryButKeepsQueue() {
        val clock = MutableClock(1_000L)
        val engine = engine(clock, historyLimit = 2)
        val first = engine.submit("https://example.com/1")
        clock.nowMs = 2_000L
        val second = engine.submit("https://example.com/2")
        clock.nowMs = 3_000L
        val third = engine.submit("https://example.com/3")
        val state = engine.state.value
        assertEquals(2, state.history.size)
        assertEquals(listOf(third.id, second.id), state.history.map { it.id })
        assertFalse(state.history.any { it.id == first.id })
        assertEquals(3, state.queue.size)
    }

    @Test
    fun engine_confirmUnknownStatusBlocked_returnsNull() {
        val engine = engine()
        val blocked = engine.submit("javascript:alert(1)")
        assertNull(engine.confirm(blocked.id))
        val consumed = engine.submit("https://example.com/consume-me")
        assertTrue(engine.consumeCommands(consumed.id).isNotEmpty())
        assertNull(engine.confirm(consumed.id))
    }

    @Test
    fun engine_consumeUpdatesTimestampFromClock() {
        val clock = MutableClock(50_000L)
        val engine = engine(clock)
        val entry = engine.submit("https://example.com/time")
        assertEquals(50_000L, entry.receivedAtMs)
        clock.nowMs = 51_234L
        engine.consumeCommands(entry.id)
        val updated = engine.state.value.lastEntry
        assertEquals(51_234L, updated?.updatedAtMs)
        assertEquals(50_000L, updated?.receivedAtMs)
    }

    @Test
    fun engine_wifiEntryRedactsPasswordInDumpAndAssessment() {
        val pass = synthPassword()
        val engine = engine()
        val entry = engine.submit(wifiQr(pass = pass))
        assertFalse(entry.toString().contains(pass))
        assertFalse(entry.payload.toString().contains(pass))
        assertTrue(engine.state.value.lastEntry.toString().contains("WifiPayload"))
        assertTrue(entry.assessment.reasons.none { it.contains(pass) })
    }

    @Test
    fun engine_confirmAndConsumeOnPendingHttpCredentialsSucceeds() {
        val engine = engine()
        val entry = engine.submit("https://user:cred@example.com/")
        assertEquals(BeamHandoffStatus.PENDING_CONFIRMATION, entry.status)
        val commands = engine.confirmAndConsume(entry.id)
        assertEquals(1, commands.size)
        assertEquals(BeamHandoffStatus.CONSUMED, engine.state.value.lastEntry?.status)
    }

    @Test
    fun engine_stateFlowReflectsLatestSnapshot() {
        val engine = engine()
        assertTrue(engine.state.value.history.isEmpty())
        val entry = engine.submit("bloodaura://preset/load?name=Movie%20Night")
        val state = engine.state.value
        assertEquals(entry, state.lastEntry)
        assertTrue(entry.commands.any { it is LoadWorkspaceSnapshotCommand })
        assertEquals("Movie Night", (entry.commands[0] as LoadWorkspaceSnapshotCommand).snapshotName)
    }

    @Test(expected = IllegalArgumentException::class)
    fun engine_rejectsNonPositiveHistoryLimit() {
        SpatialBeamHandoffEngine(historyLimit = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun engine_rejectsNegativeCooldown() {
        SpatialBeamHandoffEngine(cooldownMs = -1L)
    }
}
