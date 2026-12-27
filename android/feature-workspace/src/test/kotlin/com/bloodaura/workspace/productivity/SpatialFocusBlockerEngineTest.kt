package com.bloodaura.workspace.productivity

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 14 W14-15 coverage for the spatial focus blocker: exact/wildcard
 * matching, GENTLE_NUDGE/AUTO_PARK/HARD_BLOCK strictness, urgent allowlists,
 * 15-second intentional break-glass cooldown with reason logging, spatial
 * overlay state and serializable stats/persistence.
 */
class SpatialFocusBlockerEngineTest {

    private val baseTime = 1_700_000_000_000L
    private val cooldown = FOCUS_BREAK_GLASS_COOLDOWN_MS
    private val passDuration = FOCUS_OVERRIDE_PASS_DURATION_MS

    private class TestClock(var nowMs: Long)

    private val testRules = listOf(
        FocusBlockerRule("com.instagram.android", FocusBlockerTargetKind.APP, "Instagram"),
        FocusBlockerRule("com.tiktok.music", FocusBlockerTargetKind.APP, "TikTok"),
        FocusBlockerRule("social.example", FocusBlockerTargetKind.DOMAIN, "Social"),
        FocusBlockerRule("*.chat.example", FocusBlockerTargetKind.DOMAIN, "Chat"),
        FocusBlockerRule("https://News.Example/feed", FocusBlockerTargetKind.DOMAIN, "News"),
    )

    private fun engineFor(
        clock: TestClock,
        strictness: FocusBlockerStrictness = FocusBlockerStrictness.AUTO_PARK,
        rules: List<FocusBlockerRule> = testRules,
        allowlist: List<FocusAllowlistEntry> = emptyList(),
        cooldownMs: Long = cooldown,
        passMs: Long = passDuration,
        nudgeMessage: String = FocusBlockerConfig().nudgeMessage,
        placement: FocusBlockerShieldPlacement = FocusBlockerShieldPlacement.PERIPHERAL_HUD,
        radius: Float = 2.0f,
        anchor: String = "focus-shield",
    ): SpatialFocusBlockerEngine = SpatialFocusBlockerEngine(
        initialConfig = FocusBlockerConfig(
            strictness = strictness,
            rules = rules,
            allowlist = allowlist,
            breakGlassCooldownMs = cooldownMs,
            overridePassDurationMs = passMs,
            nudgeMessage = nudgeMessage,
            shieldPlacement = placement,
            shieldRadiusMeters = radius,
            shieldAnchorLabel = anchor,
        ),
        clock = { clock.nowMs },
    )

    // ── Strictness metadata ─────────────────────────────────────────────────

    @Test
    fun strictness_fromWireSupportsSerialNamesLabelsAndEnumNames() {
        assertEquals(FocusBlockerStrictness.GENTLE_NUDGE, FocusBlockerStrictness.fromWire("gentle_nudge"))
        assertEquals(FocusBlockerStrictness.AUTO_PARK, FocusBlockerStrictness.fromWire("auto_park"))
        assertEquals(FocusBlockerStrictness.HARD_BLOCK, FocusBlockerStrictness.fromWire("HARD_BLOCK"))
        assertEquals(FocusBlockerStrictness.HARD_BLOCK, FocusBlockerStrictness.fromWire(" hard-block "))
        assertNull(FocusBlockerStrictness.fromWire("unknown"))
        assertNull(FocusBlockerStrictness.fromWire(null))
    }

    @Test
    fun strictness_exposesHumanLabels() {
        assertEquals("Gentle Nudge", FocusBlockerStrictness.GENTLE_NUDGE.label)
        assertEquals("Auto Park", FocusBlockerStrictness.AUTO_PARK.label)
        assertEquals("Hard Block", FocusBlockerStrictness.HARD_BLOCK.label)
    }

    // ── Rule normalization and matching ─────────────────────────────────────

    @Test
    fun appRule_normalizesAndMatchesExactPackageOnly() {
        val rule = FocusBlockerRule("  COM.Example.App  ", FocusBlockerTargetKind.APP, "  Example  ")
        val normalized = rule.normalized()
        assertEquals("com.example.app", normalized.pattern)
        assertEquals("Example", normalized.label)
        assertFalse(normalized.isWildcard)
        assertTrue(rule.matches("com.example.app"))
        assertTrue(rule.matches(" COM.EXAMPLE.APP "))
        assertFalse(rule.matches("com.example.app.extra"))
        assertFalse(rule.matches("com.example"))
    }

    @Test
    fun wildcardDomainRule_matchesSubdomainsButNotApexOrLookalikes() {
        val rule = FocusBlockerRule("*.Chat.Example", FocusBlockerTargetKind.DOMAIN, "Chat")
        assertEquals("*.chat.example", rule.normalizedPattern())
        assertTrue(rule.isWildcard)
        assertFalse(rule.matches("chat.example"))
        assertTrue(rule.matches("m.chat.example"))
        assertTrue(rule.matches("a.b.chat.example"))
        assertTrue(rule.matches("HTTPS://M.Chat.Example:443/room/1?x=2#top"))
        assertFalse(rule.matches("notchat.example"))
        assertFalse(rule.matches("evil.chat.example.attacker.com"))
        assertFalse(rule.matches("chat.example.evil.com"))
    }

    @Test
    fun exactDomainRule_normalizesUrlPatternAndTarget() {
        val rule = FocusBlockerRule("https://News.Example/feed", FocusBlockerTargetKind.DOMAIN, "")
        val normalized = rule.normalized()
        assertEquals("news.example", normalized.pattern)
        assertFalse(rule.isWildcard)
        assertTrue(rule.matches("news.example"))
        assertTrue(rule.matches("HTTPS://NEWS.EXAMPLE:443/story?x=1#top"))
        assertTrue(rule.matches("https://user@news.example/story"))
        assertFalse(rule.matches("m.news.example"))
        assertFalse(rule.matches("news.example.org"))
    }

    @Test
    fun blankRulePatternsNeverMatch() {
        assertFalse(FocusBlockerRule("   ", FocusBlockerTargetKind.APP).matches("com.example"))
        assertFalse(FocusBlockerRule("   ", FocusBlockerTargetKind.DOMAIN).matches("example.com"))
        assertEquals("", FocusBlockerRule("   ", FocusBlockerTargetKind.DOMAIN).normalizedPattern())
    }

    @Test
    fun ruleLookupHelpers_ignoreSessionStateAndReturnFirstMatch() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        val rule = engine.matchingRule("COM.INSTAGRAM.ANDROID")
        assertNotNull(rule)
        assertEquals("com.instagram.android", rule!!.pattern)
        assertEquals("Instagram", rule.displayLabel)

        val wildcard = engine.matchingRule("https://m.chat.example/dm", FocusBlockerTargetKind.DOMAIN)
        assertNotNull(wildcard)
        assertEquals("*.chat.example", wildcard!!.pattern)
        assertNull(engine.matchingRule("example.org", FocusBlockerTargetKind.DOMAIN))
        assertTrue(engine.isDistractingTarget("com.tiktok.music"))
        assertFalse(engine.isDistractingTarget("com.tiktok.music", FocusBlockerTargetKind.DOMAIN))
    }

    @Test
    fun accessRequestFactories_assignExpectedKinds() {
        val app = FocusBlockerAccessRequest.app("com.instagram.android", contactId = "mom", isUrgent = true)
        assertEquals(FocusBlockerTargetKind.APP, app.targetKind)
        assertEquals("mom", app.contactId)
        assertTrue(app.isUrgent)

        val domain = FocusBlockerAccessRequest.domain("m.chat.example")
        assertEquals(FocusBlockerTargetKind.DOMAIN, domain.targetKind)
        assertEquals("m.chat.example", domain.target)
    }

    // ── Session lifecycle ───────────────────────────────────────────────────

    @Test
    fun accessOutsideFocusSession_isAllowedWithoutStatsOrEvents() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, strictness = FocusBlockerStrictness.HARD_BLOCK)
        val decision = engine.evaluateAccess("com.instagram.android")
        assertEquals(FocusBlockerAction.ALLOWED, decision.action)
        assertTrue(decision.allowed)
        assertNull(decision.rule)
        assertNull(decision.nudgeMessage)
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)
        assertTrue(engine.state.value.recentEvents.isEmpty())
        assertFalse(engine.state.value.isShieldActive)
    }

    @Test
    fun startFocusSession_rejectsDuplicateAndNormalizesLabel() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        assertTrue(engine.startFocusSession("  Deep Work  "))
        assertTrue(engine.state.value.focusSessionActive)
        assertEquals("Deep Work", engine.state.value.focusSessionLabel)
        assertTrue(engine.state.value.isShieldActive)
        assertEquals(baseTime, engine.state.value.updatedAtMs)

        assertFalse(engine.startFocusSession("Other"))
        assertEquals("Deep Work", engine.state.value.focusSessionLabel)

        assertTrue(engine.endFocusSession())
        assertFalse(engine.endFocusSession())
        assertFalse(engine.state.value.focusSessionActive)
        assertNull(engine.state.value.focusSessionLabel)

        assertTrue(engine.startFocusSession("   "))
        assertEquals("Focus", engine.state.value.focusSessionLabel)
    }

    // ── Strictness behavior ─────────────────────────────────────────────────

    @Test
    fun gentleNudge_allowsAccessWithReminderAndCountsInterception() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, strictness = FocusBlockerStrictness.GENTLE_NUDGE)
        engine.startFocusSession()

        val decision = engine.evaluateAccess("com.instagram.android")
        assertEquals(FocusBlockerAction.NUDGED, decision.action)
        assertTrue(decision.allowed)
        assertEquals(FOCUS_BLOCKER_DEFAULT_NUDGE_MESSAGE, decision.nudgeMessage)
        assertEquals("com.instagram.android", decision.target)
        assertEquals(FocusBlockerStrictness.GENTLE_NUDGE, decision.strictness)
        assertEquals("com.instagram.android", decision.rule?.pattern)
        assertTrue(engine.state.value.parkedTargets.isEmpty())
        assertEquals(FocusBlockerStats(1, 100, 0), engine.state.value.stats)

        engine.evaluateAccess("com.instagram.android")
        assertEquals(2, engine.state.value.stats.blockedAttempts)
        assertEquals(2, engine.state.value.recentEvents.size)
    }

    @Test
    fun gentleNudge_usesConfiguredMessageAndLeavesNonMatchesUntouched() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            strictness = FocusBlockerStrictness.GENTLE_NUDGE,
            nudgeMessage = "  Back to the outline  ",
        )
        engine.startFocusSession()

        val nudge = engine.evaluateAccess("com.tiktok.music")
        assertEquals("Back to the outline", nudge.nudgeMessage)

        val allowed = engine.evaluateAccess("com.other.app")
        assertEquals(FocusBlockerAction.ALLOWED, allowed.action)
        assertTrue(allowed.allowed)
        assertNull(allowed.nudgeMessage)
        assertEquals(1, engine.state.value.stats.blockedAttempts)
    }

    @Test
    fun autoPark_deniesTargetsParksThemAndDeduplicatesParkedList() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, strictness = FocusBlockerStrictness.AUTO_PARK)
        engine.startFocusSession()

        val first = engine.evaluateAccess("  COM.Instagram.Android  ")
        assertEquals(FocusBlockerAction.PARKED, first.action)
        assertFalse(first.allowed)
        assertEquals("com.instagram.android", first.target)
        assertNull(first.nudgeMessage)
        assertEquals(listOf("com.instagram.android"), engine.state.value.parkedTargets)
        assertEquals(1, engine.state.value.stats.blockedAttempts)

        val second = engine.evaluateAccess("com.instagram.android")
        assertEquals(FocusBlockerAction.PARKED, second.action)
        assertEquals(listOf("com.instagram.android"), engine.state.value.parkedTargets)
        assertEquals(2, engine.state.value.stats.blockedAttempts)

        val web = engine.evaluateAccess("https://news.example/story", FocusBlockerTargetKind.DOMAIN)
        assertEquals(FocusBlockerAction.PARKED, web.action)
        assertEquals("news.example", web.target)
        assertEquals(
            listOf("com.instagram.android", "news.example"),
            engine.state.value.parkedTargets,
        )
    }

    @Test
    fun hardBlock_deniesAccessWithoutParkingTarget() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, strictness = FocusBlockerStrictness.HARD_BLOCK)
        engine.startFocusSession()

        val decision = engine.evaluateAccess("com.tiktok.music")
        assertEquals(FocusBlockerAction.BLOCKED, decision.action)
        assertFalse(decision.allowed)
        assertEquals("com.tiktok.music", decision.rule?.pattern)
        assertTrue(engine.state.value.parkedTargets.isEmpty())
        assertEquals(1, engine.state.value.stats.blockedAttempts)
        assertNull(decision.nudgeMessage)
    }

    @Test
    fun nonMatchingTargetsAndWrongKinds_areAllowed() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, strictness = FocusBlockerStrictness.HARD_BLOCK)
        engine.startFocusSession()

        assertEquals(FocusBlockerAction.ALLOWED, engine.evaluateAccess("com.other.app").action)
        assertEquals(FocusBlockerAction.ALLOWED, engine.evaluateAccess("notes.example", FocusBlockerTargetKind.DOMAIN).action)
        assertEquals(
            FocusBlockerAction.ALLOWED,
            engine.evaluateAccess("com.instagram.android", FocusBlockerTargetKind.DOMAIN).action,
        )
        assertEquals(
            FocusBlockerAction.ALLOWED,
            engine.evaluateAccess("m.social.example", FocusBlockerTargetKind.DOMAIN).action,
        )
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)
        assertTrue(engine.state.value.recentEvents.isEmpty())
    }

    @Test
    fun setStrictness_changesDecisionImmediatelyWithoutResettingStats() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, strictness = FocusBlockerStrictness.GENTLE_NUDGE)
        engine.startFocusSession()
        assertEquals(FocusBlockerAction.NUDGED, engine.evaluateAccess("com.instagram.android").action)

        assertTrue(engine.setStrictness(FocusBlockerStrictness.AUTO_PARK))
        assertEquals(FocusBlockerStrictness.AUTO_PARK, engine.state.value.strictness)
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.instagram.android").action)
        assertEquals(listOf("com.instagram.android"), engine.state.value.parkedTargets)

        assertTrue(engine.setStrictness(FocusBlockerStrictness.HARD_BLOCK))
        assertEquals(FocusBlockerAction.BLOCKED, engine.evaluateAccess("com.instagram.android").action)
        assertEquals(3, engine.state.value.stats.blockedAttempts)
    }

    @Test
    fun setShieldEnabled_disablingAllowsTargetsRestoresParkedAndCancelsPending() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.instagram.android").action)
        val requested = engine.requestBreakGlass("com.tiktok.music", "Need a quick message check")
        assertEquals(FocusBreakGlassStatus.PENDING, requested.status)

        assertTrue(engine.setShieldEnabled(false))
        assertFalse(engine.state.value.shieldEnabled)
        assertTrue(engine.state.value.parkedTargets.isEmpty())
        assertNull(engine.state.value.pendingBreakGlass)
        assertNull(engine.state.value.activeOverride)
        assertEquals(
            listOf(FocusBreakGlassLogOutcome.REQUESTED, FocusBreakGlassLogOutcome.CANCELLED),
            engine.state.value.breakGlassLog.map { it.outcome },
        )

        val allowed = engine.evaluateAccess("com.instagram.android")
        assertEquals(FocusBlockerAction.ALLOWED, allowed.action)
        assertTrue(allowed.allowed)
        assertEquals(1, engine.state.value.stats.blockedAttempts)

        assertTrue(engine.setShieldEnabled(true))
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.instagram.android").action)
        assertEquals(2, engine.state.value.stats.blockedAttempts)
    }

    @Test
    fun setShieldDisabled_revokesActiveOverride() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs += cooldown
        assertEquals(FocusBreakGlassStatus.GRANTED, engine.confirmBreakGlass().status)
        assertTrue(engine.hasActiveOverride("com.instagram.android"))

        assertTrue(engine.setShieldEnabled(false))
        assertNull(engine.state.value.activeOverride)
        assertFalse(engine.hasActiveOverride("com.instagram.android"))
        assertEquals(
            FocusBreakGlassLogOutcome.REVOKED,
            engine.state.value.breakGlassLog.last().outcome,
        )

        assertTrue(engine.setShieldEnabled(true))
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.instagram.android").action)
        assertEquals(1, engine.state.value.stats.overridesUsed)
    }

    @Test
    fun setShieldEnabled_sameValueReturnsFalse() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        assertFalse(engine.setShieldEnabled(true))
        assertTrue(engine.setShieldEnabled(false))
        assertFalse(engine.setShieldEnabled(false))
        assertTrue(engine.setShieldEnabled(true))
    }

    // ── Allowlists ──────────────────────────────────────────────────────────

    @Test
    fun allowlistedApp_bypassesMatchingRuleWithoutCountingAttempt() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            allowlist = listOf(
                FocusAllowlistEntry(FocusAllowlistKind.APP, " Com.Instagram.Android ", " Instagram "),
            ),
        )
        engine.startFocusSession()

        val decision = engine.evaluateAccess("COM.INSTAGRAM.ANDROID")
        assertEquals(FocusBlockerAction.ALLOWED, decision.action)
        assertTrue(decision.allowed)
        assertNull(decision.rule)
        val entry = decision.allowlistEntry
        assertNotNull(entry)
        assertEquals(FocusAllowlistKind.APP, entry!!.kind)
        assertEquals("com.instagram.android", entry.pattern)
        assertEquals("Instagram", entry.label)
        assertFalse(entry.urgentOnly)
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)
        assertTrue(engine.state.value.recentEvents.isEmpty())
    }

    @Test
    fun allowlistedDomain_bypassesExactAndWildcardRules_beforeRuleMatching() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            rules = listOf(
                FocusBlockerRule("social.example", FocusBlockerTargetKind.DOMAIN),
                FocusBlockerRule("*.allowed.example", FocusBlockerTargetKind.DOMAIN),
            ),
            allowlist = listOf(
                FocusAllowlistEntry(FocusAllowlistKind.DOMAIN, "https://Social.Example/home", "Social pass"),
                FocusAllowlistEntry(FocusAllowlistKind.DOMAIN, "*.allowed.example", "Allowed"),
            ),
        )
        engine.startFocusSession()

        val exact = engine.evaluateAccess("https://SOCIAL.EXAMPLE/feed", FocusBlockerTargetKind.DOMAIN)
        assertEquals(FocusBlockerAction.ALLOWED, exact.action)
        assertNotNull(exact.allowlistEntry)
        assertEquals("social.example", exact.allowlistEntry!!.pattern)

        val wildcard = engine.evaluateAccess("a.b.allowed.example", FocusBlockerTargetKind.DOMAIN)
        assertEquals(FocusBlockerAction.ALLOWED, wildcard.action)
        assertNotNull(wildcard.allowlistEntry)
        assertTrue(engine.state.value.recentEvents.isEmpty())
        assertEquals(0, engine.state.value.stats.blockedAttempts)
    }

    @Test
    fun urgentContactAllowlist_isUrgentOnlyAndMatchesContactId() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            allowlist = listOf(
                FocusAllowlistEntry.urgentContact("  MOM  ", "Mom"),
            ),
        )
        engine.startFocusSession()

        val nonUrgent = engine.evaluateAccess(
            "com.instagram.android",
            contactId = "mom",
            isUrgent = false,
        )
        assertEquals(FocusBlockerAction.PARKED, nonUrgent.action)
        assertFalse(nonUrgent.allowed)

        val urgent = engine.evaluateAccess(
            "com.instagram.android",
            contactId = " MOM ",
            isUrgent = true,
        )
        assertEquals(FocusBlockerAction.ALLOWED, urgent.action)
        assertTrue(urgent.allowed)
        assertEquals(FocusAllowlistKind.URGENT_CONTACT, urgent.allowlistEntry?.kind)
        assertTrue(urgent.allowlistEntry!!.urgentOnly)

        val otherContact = engine.evaluateAccess(
            "com.instagram.android",
            contactId = "dad",
            isUrgent = true,
        )
        assertEquals(FocusBlockerAction.PARKED, otherContact.action)

        val noContact = engine.evaluateAccess(
            "com.instagram.android",
            contactId = null,
            isUrgent = true,
        )
        assertEquals(FocusBlockerAction.PARKED, noContact.action)
        assertEquals(3, engine.state.value.stats.blockedAttempts)
    }

    @Test
    fun urgentContactAllowlist_nonUrgentVariantAllowsRoutineAccess() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            allowlist = listOf(
                FocusAllowlistEntry(
                    kind = FocusAllowlistKind.URGENT_CONTACT,
                    pattern = "Boss",
                    urgentOnly = false,
                ),
            ),
        )
        engine.startFocusSession()

        val routine = engine.evaluateAccess("com.instagram.android", contactId = "boss", isUrgent = false)
        assertEquals(FocusBlockerAction.ALLOWED, routine.action)
        assertFalse(routine.allowlistEntry!!.urgentOnly)

        val stranger = engine.evaluateAccess("com.instagram.android", contactId = "stranger", isUrgent = false)
        assertEquals(FocusBlockerAction.PARKED, stranger.action)
    }

    @Test
    fun urgentOnlyAppAllowlist_requiresUrgentFlag() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            allowlist = listOf(
                FocusAllowlistEntry(
                    kind = FocusAllowlistKind.APP,
                    pattern = "com.instagram.android",
                    urgentOnly = true,
                ),
            ),
        )
        engine.startFocusSession()

        assertEquals(
            FocusBlockerAction.PARKED,
            engine.evaluateAccess("com.instagram.android", isUrgent = false).action,
        )
        val urgent = engine.evaluateAccess("com.instagram.android", isUrgent = true)
        assertEquals(FocusBlockerAction.ALLOWED, urgent.action)
        assertNotNull(urgent.allowlistEntry)
    }

    @Test
    fun matchingAllowlistEntry_normalizesRequests() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            allowlist = listOf(
                FocusAllowlistEntry(FocusAllowlistKind.DOMAIN, "m.chat.example", "Chat DM"),
                FocusAllowlistEntry(FocusAllowlistKind.APP, "com.slack", "Slack"),
            ),
        )
        val domainEntry = engine.matchingAllowlistEntry(
            FocusBlockerAccessRequest.domain("HTTPS://M.Chat.Example:443/room"),
        )
        assertNotNull(domainEntry)
        assertEquals("Chat DM", domainEntry!!.label)

        val appEntry = engine.matchingAllowlistEntry(
            FocusBlockerAccessRequest.app(" COM.SLACK "),
        )
        assertNotNull(appEntry)
        assertEquals("com.slack", appEntry!!.pattern)

        assertNull(engine.matchingAllowlistEntry(FocusBlockerAccessRequest.app("com.other")))
    }

    // ── Rule / allowlist management ─────────────────────────────────────────

    @Test
    fun addRule_normalizesRejectsBlankAndDuplicates_andRemoveRuleMatchesNormalized() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, rules = emptyList())
        assertTrue(engine.addRule(FocusBlockerRule(" COM.Foo.App ", FocusBlockerTargetKind.APP, " Foo ")))
        assertFalse(engine.addRule(FocusBlockerRule("com.foo.app", FocusBlockerTargetKind.APP)))
        assertFalse(engine.addRule(FocusBlockerRule("   ", FocusBlockerTargetKind.APP)))
        assertTrue(engine.addRule(FocusBlockerRule("*.Bar.Example", FocusBlockerTargetKind.DOMAIN)))

        val foo = engine.matchingRule("com.foo.app")
        assertNotNull(foo)
        assertEquals("Foo", foo!!.label)
        val bar = engine.matchingRule("x.bar.example", FocusBlockerTargetKind.DOMAIN)
        assertNotNull(bar)
        assertEquals("*.bar.example", bar!!.pattern)

        assertTrue(engine.removeRule("COM.FOO.APP"))
        assertNull(engine.matchingRule("com.foo.app"))
        assertFalse(engine.removeRule("com.foo.app"))
        assertTrue(engine.removeRule("*.BAR.EXAMPLE", FocusBlockerTargetKind.DOMAIN))
        assertFalse(engine.removeRule("   ", FocusBlockerTargetKind.DOMAIN))
    }

    @Test
    fun setRulesAndClearRules_replaceRuleSet() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.instagram.android").action)

        assertTrue(
            engine.setRules(
                listOf(
                    FocusBlockerRule("com.new.app", FocusBlockerTargetKind.APP),
                    FocusBlockerRule(" COM.NEW.APP ", FocusBlockerTargetKind.APP),
                ),
            ),
        )
        assertEquals(FocusBlockerAction.ALLOWED, engine.evaluateAccess("com.instagram.android").action)
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.new.app").action)

        assertTrue(engine.clearRules())
        assertEquals(FocusBlockerAction.ALLOWED, engine.evaluateAccess("com.new.app").action)
        assertNull(engine.matchingRule("com.new.app"))
    }

    @Test
    fun addAndRemoveAllowlistEntries_normalizeAndHandleDuplicates() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, allowlist = emptyList())
        assertTrue(engine.addAllowlistEntry(FocusAllowlistEntry(FocusAllowlistKind.APP, " Com.Instagram.Android ")))
        assertFalse(engine.addAllowlistEntry(FocusAllowlistEntry(FocusAllowlistKind.APP, "com.instagram.android")))
        assertFalse(engine.addAllowlistEntry(FocusAllowlistEntry(FocusAllowlistKind.APP, "  ")))
        assertTrue(engine.addAllowlistEntry(FocusAllowlistEntry.urgentContact("Mom")))

        val appEntry = engine.matchingAllowlistEntry(FocusBlockerAccessRequest.app("com.instagram.android"))
        assertNotNull(appEntry)

        assertTrue(engine.removeAllowlistEntry(FocusAllowlistKind.APP, "COM.INSTAGRAM.ANDROID"))
        assertFalse(engine.removeAllowlistEntry(FocusAllowlistKind.APP, "com.instagram.android"))
        assertFalse(
            engine.removeAllowlistEntry(
                FocusAllowlistKind.URGENT_CONTACT,
                "mom",
                urgentOnly = false,
            ),
        )
        assertTrue(engine.removeAllowlistEntry(FocusAllowlistKind.URGENT_CONTACT, "MOM"))
        assertNull(
            engine.matchingAllowlistEntry(
                FocusBlockerAccessRequest.app("com.instagram.android", contactId = "mom", isUrgent = true),
            ),
        )
    }

    // ── Break-glass override ────────────────────────────────────────────────

    @Test
    fun breakGlass_rejectedOutsideFocusAndWhenShieldDisabled() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)

        val noFocus = engine.requestBreakGlass("com.instagram.android", "Urgent call")
        assertEquals(FocusBreakGlassStatus.REJECTED_NOT_IN_FOCUS, noFocus.status)
        assertFalse(noFocus.isSuccess)
        assertEquals(FocusBreakGlassStatus.NO_PENDING_REQUEST, engine.confirmBreakGlass().status)
        assertFalse(engine.cancelPendingBreakGlass())
        assertFalse(engine.revokeActiveOverride())
        assertEquals(0L, engine.remainingBreakGlassCooldownMs())
        assertFalse(engine.hasActiveOverride("com.instagram.android"))

        engine.startFocusSession()
        engine.setShieldEnabled(false)
        val disabled = engine.requestBreakGlass("com.instagram.android", "Urgent call")
        assertEquals(FocusBreakGlassStatus.REJECTED_SHIELD_DISABLED, disabled.status)
        assertNull(engine.state.value.pendingBreakGlass)
        assertTrue(engine.state.value.breakGlassLog.isEmpty())
    }

    @Test
    fun breakGlass_rejectedForBlankReasonUnshieldedTargetAndAllowlistedTarget() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()

        val blankReason = engine.requestBreakGlass("com.instagram.android", "   ")
        assertEquals(FocusBreakGlassStatus.REJECTED_REASON_REQUIRED, blankReason.status)
        assertNull(engine.state.value.pendingBreakGlass)
        assertTrue(engine.state.value.breakGlassLog.isEmpty())

        val unshielded = engine.requestBreakGlass("com.not.blocked", "Need it")
        assertEquals(FocusBreakGlassStatus.REJECTED_NOT_SHIELDED, unshielded.status)
        val blankTarget = engine.requestBreakGlass("   ", "Need it")
        assertEquals(FocusBreakGlassStatus.REJECTED_NOT_SHIELDED, blankTarget.status)

        engine.addAllowlistEntry(FocusAllowlistEntry(FocusAllowlistKind.APP, "com.instagram.android"))
        val allowlisted = engine.requestBreakGlass("com.instagram.android", "Need it")
        assertEquals(FocusBreakGlassStatus.REJECTED_NOT_SHIELDED, allowlisted.status)
        assertNull(engine.state.value.pendingBreakGlass)
        assertTrue(engine.state.value.breakGlassLog.isEmpty())
    }

    @Test
    fun breakGlass_pendingLogsReasonAndUsesFifteenSecondDefaultCooldown() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()

        assertEquals(15_000L, FOCUS_BREAK_GLASS_COOLDOWN_MS)
        val result = engine.requestBreakGlass("  COM.Instagram.Android  ", "  Family emergency  ")
        assertEquals(FocusBreakGlassStatus.PENDING, result.status)
        assertTrue(result.isSuccess)
        val request = result.request
        assertNotNull(request)
        assertEquals("com.instagram.android", request!!.target)
        assertEquals(FocusBlockerTargetKind.APP, request.targetKind)
        assertEquals("Family emergency", request.reason)
        assertEquals(baseTime, request.requestedAtMs)
        assertEquals(baseTime + 15_000L, request.readyAtMs)
        assertEquals(15_000L, request.cooldownMs)
        assertEquals(15_000L, result.remainingCooldownMs)
        assertFalse(request.isReady(baseTime + 14_999L))
        assertTrue(request.isReady(baseTime + 15_000L))
        assertEquals(request, engine.state.value.pendingBreakGlass)
        assertEquals(15_000L, engine.remainingBreakGlassCooldownMs())
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)

        assertEquals(1, engine.state.value.breakGlassLog.size)
        val log = engine.state.value.breakGlassLog.single()
        assertEquals(baseTime, log.timestampMs)
        assertEquals("com.instagram.android", log.target)
        assertEquals("Family emergency", log.reason)
        assertEquals(FocusBreakGlassLogOutcome.REQUESTED, log.outcome)
        assertEquals(0L, log.waitedMs)

        val duringCooldown = engine.evaluateAccess("com.instagram.android")
        assertEquals(FocusBlockerAction.PARKED, duringCooldown.action)
        assertEquals(1, engine.state.value.stats.blockedAttempts)
    }

    @Test
    fun breakGlass_confirmBeforeCooldownRejectedWithRemainingTimeAndNoStats() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "Urgent call")

        clock.nowMs = baseTime + 14_999L
        val early = engine.confirmBreakGlass()
        assertEquals(FocusBreakGlassStatus.COOLDOWN_NOT_ELAPSED, early.status)
        assertFalse(early.isSuccess)
        assertEquals(1L, early.remainingCooldownMs)
        assertNotNull(early.request)
        assertNull(early.pass)
        assertNull(engine.state.value.activeOverride)
        assertNotNull(engine.state.value.pendingBreakGlass)
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)
        assertEquals(1, engine.state.value.breakGlassLog.size)
        assertFalse(engine.hasActiveOverride("com.instagram.android"))
    }

    @Test
    fun breakGlass_confirmAtExactlyCooldownGrantsPassAndLogsWait() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "Urgent call")

        clock.nowMs = baseTime + 15_000L
        val result = engine.confirmBreakGlass()
        assertEquals(FocusBreakGlassStatus.GRANTED, result.status)
        assertTrue(result.isGranted)
        assertTrue(result.isSuccess)
        val pass = result.pass
        assertNotNull(pass)
        assertEquals("com.instagram.android", pass!!.target)
        assertEquals("Urgent call", pass.reason)
        assertEquals(baseTime, pass.requestedAtMs)
        assertEquals(baseTime + 15_000L, pass.grantedAtMs)
        assertEquals(baseTime + 15_000L + passDuration, pass.expiresAtMs)
        assertEquals(pass, engine.state.value.activeOverride)
        assertNull(engine.state.value.pendingBreakGlass)
        assertEquals(FocusBlockerStats(0, 0, 1), engine.state.value.stats)
        assertTrue(engine.hasActiveOverride("com.instagram.android"))

        val log = engine.state.value.breakGlassLog
        assertEquals(
            listOf(FocusBreakGlassLogOutcome.REQUESTED, FocusBreakGlassLogOutcome.GRANTED),
            log.map { it.outcome },
        )
        assertEquals(15_000L, log.last().waitedMs)
        assertEquals("Urgent call", log.last().reason)
        assertEquals(baseTime + 15_000L, log.last().timestampMs)
    }

    @Test
    fun breakGlass_overrideAllowsOnlyTargetAndExpiresAfterPassDuration() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs = baseTime + 15_000L
        val grantedAt = clock.nowMs
        val grant = engine.confirmBreakGlass()
        val pass = grant.pass!!

        val overrideDecision = engine.evaluateAccess("com.instagram.android")
        assertEquals(FocusBlockerAction.OVERRIDE, overrideDecision.action)
        assertTrue(overrideDecision.allowed)
        assertEquals(pass, overrideDecision.override)
        assertEquals("com.instagram.android", overrideDecision.target)
        assertEquals("com.instagram.android", overrideDecision.rule?.pattern)
        assertEquals(1, engine.state.value.stats.blockedAttempts)
        assertEquals(1, engine.state.value.stats.overridesUsed)
        assertEquals(50, engine.state.value.stats.focusScorePercent)

        val otherTarget = engine.evaluateAccess("com.tiktok.music")
        assertEquals(FocusBlockerAction.PARKED, otherTarget.action)
        assertEquals(2, engine.state.value.stats.blockedAttempts)
        assertEquals(67, engine.state.value.stats.focusScorePercent)
        assertEquals(passDuration, pass.expiresAtMs - grantedAt)

        clock.nowMs = pass.expiresAtMs - 1L
        assertTrue(engine.hasActiveOverride("com.instagram.android"))
        assertEquals(FocusBlockerAction.OVERRIDE, engine.evaluateAccess("com.instagram.android").action)

        clock.nowMs = pass.expiresAtMs
        assertFalse(engine.hasActiveOverride("com.instagram.android"))
        val expiredDecision = engine.evaluateAccess("com.instagram.android")
        assertEquals(FocusBlockerAction.PARKED, expiredDecision.action)
        assertFalse(expiredDecision.allowed)
        assertNull(expiredDecision.override)
        assertNull(engine.state.value.activeOverride)
    }

    @Test
    fun breakGlass_overrideExpiryLogsExpiredOnceAndShieldEnforcesAgain() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs = baseTime + 15_000L
        val pass = engine.confirmBreakGlass().pass!!
        clock.nowMs = pass.expiresAtMs + 500L

        val refreshed = engine.refresh()
        assertNull(refreshed.activeOverride)
        assertEquals(FocusBreakGlassLogOutcome.EXPIRED, refreshed.breakGlassLog.last().outcome)
        assertEquals(passDuration, refreshed.breakGlassLog.last().waitedMs)
        assertEquals("Urgent call", refreshed.breakGlassLog.last().reason)
        assertEquals(
            FocusBlockerAction.PARKED,
            engine.evaluateAccess("com.instagram.android").action,
        )
        engine.refresh()
        assertEquals(
            1,
            engine.state.value.breakGlassLog.count { it.outcome == FocusBreakGlassLogOutcome.EXPIRED },
        )
    }

    @Test
    fun breakGlass_duplicatePendingRequestDoesNotResetCooldownOrReason() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "First reason")
        clock.nowMs = baseTime + 5_000L

        val other = engine.requestBreakGlass("com.tiktok.music", "Second reason")
        assertEquals(FocusBreakGlassStatus.ALREADY_PENDING, other.status)
        assertFalse(other.isSuccess)
        assertEquals("com.instagram.android", other.request?.target)
        assertEquals("First reason", other.request?.reason)
        assertEquals(10_000L, other.remainingCooldownMs)
        assertEquals(baseTime + 15_000L, other.request?.readyAtMs)

        val same = engine.requestBreakGlass("com.instagram.android", "New reason")
        assertEquals(FocusBreakGlassStatus.ALREADY_PENDING, same.status)
        assertEquals("First reason", engine.state.value.pendingBreakGlass?.reason)
        assertEquals(1, engine.state.value.breakGlassLog.size)

        clock.nowMs = baseTime + 15_000L
        val granted = engine.confirmBreakGlass()
        assertEquals(FocusBreakGlassStatus.GRANTED, granted.status)
        assertEquals("First reason", granted.pass?.reason)
    }

    @Test
    fun breakGlass_requestWhileOverrideActiveReturnsAlreadyActive() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs = baseTime + 15_000L
        val pass = engine.confirmBreakGlass().pass!!

        val another = engine.requestBreakGlass("com.tiktok.music", "Second reason")
        assertEquals(FocusBreakGlassStatus.ALREADY_ACTIVE, another.status)
        assertFalse(another.isSuccess)
        assertEquals(pass, another.pass)
        assertNull(engine.state.value.pendingBreakGlass)
        assertEquals(2, engine.state.value.breakGlassLog.size)
    }

    @Test
    fun breakGlass_cancelPendingLogsCancellationAndConfirmFails() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs = baseTime + 3_000L

        assertTrue(engine.cancelPendingBreakGlass())
        assertFalse(engine.cancelPendingBreakGlass())
        assertNull(engine.state.value.pendingBreakGlass)
        assertEquals(
            listOf(FocusBreakGlassLogOutcome.REQUESTED, FocusBreakGlassLogOutcome.CANCELLED),
            engine.state.value.breakGlassLog.map { it.outcome },
        )
        assertEquals(3_000L, engine.state.value.breakGlassLog.last().waitedMs)
        assertEquals(0L, engine.remainingBreakGlassCooldownMs())

        clock.nowMs = baseTime + 20_000L
        val confirm = engine.confirmBreakGlass()
        assertEquals(FocusBreakGlassStatus.NO_PENDING_REQUEST, confirm.status)
        assertEquals(0, engine.state.value.stats.overridesUsed)

        val fresh = engine.requestBreakGlass("com.instagram.android", "Try again")
        assertEquals(FocusBreakGlassStatus.PENDING, fresh.status)
    }

    @Test
    fun breakGlass_revokeActiveOverrideLogsRevocationAndReEnforcesShield() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs = baseTime + 15_000L
        val pass = engine.confirmBreakGlass().pass!!
        clock.nowMs = pass.grantedAtMs + 1_000L

        assertTrue(engine.revokeActiveOverride())
        assertFalse(engine.revokeActiveOverride())
        assertNull(engine.state.value.activeOverride)
        assertFalse(engine.hasActiveOverride("com.instagram.android"))
        assertEquals(FocusBreakGlassLogOutcome.REVOKED, engine.state.value.breakGlassLog.last().outcome)
        assertEquals(1_000L, engine.state.value.breakGlassLog.last().waitedMs)
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.instagram.android").action)
        assertEquals(1, engine.state.value.stats.overridesUsed)
    }

    @Test
    fun breakGlass_configurableAndZeroCooldownWork() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock, cooldownMs = 5_000L)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs = baseTime + 4_999L
        assertEquals(FocusBreakGlassStatus.COOLDOWN_NOT_ELAPSED, engine.confirmBreakGlass().status)
        clock.nowMs = baseTime + 5_000L
        assertEquals(FocusBreakGlassStatus.GRANTED, engine.confirmBreakGlass().status)

        val zeroClock = TestClock(baseTime)
        val zeroEngine = engineFor(zeroClock, cooldownMs = 0L)
        zeroEngine.startFocusSession()
        val pending = zeroEngine.requestBreakGlass("com.instagram.android", "Immediate rule test")
        assertEquals(FocusBreakGlassStatus.PENDING, pending.status)
        assertEquals(baseTime, pending.request?.readyAtMs)
        assertEquals(0L, zeroEngine.remainingBreakGlassCooldownMs())
        assertEquals(FocusBreakGlassStatus.GRANTED, zeroEngine.confirmBreakGlass().status)
    }

    @Test
    fun breakGlass_expiredPassIsIgnoredWhenRequestingNewOverride() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.requestBreakGlass("com.instagram.android", "First")
        clock.nowMs = baseTime + 15_000L
        val firstPass = engine.confirmBreakGlass().pass!!
        clock.nowMs = firstPass.expiresAtMs

        val second = engine.requestBreakGlass("com.tiktok.music", "Second")
        assertEquals(FocusBreakGlassStatus.PENDING, second.status)
        assertNull(engine.state.value.activeOverride)
        assertEquals(
            FocusBreakGlassLogOutcome.EXPIRED,
            engine.state.value.breakGlassLog[2].outcome,
        )
    }

    @Test
    fun breakGlass_endFocusSessionClearsPendingAndActivePass() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        engine.requestBreakGlass("com.tiktok.music", "Pending reason")
        assertTrue(engine.endFocusSession())
        assertNull(engine.state.value.pendingBreakGlass)
        assertTrue(engine.state.value.parkedTargets.isEmpty())
        assertEquals(
            FocusBreakGlassLogOutcome.CANCELLED,
            engine.state.value.breakGlassLog.last().outcome,
        )

        assertTrue(engine.startFocusSession())
        engine.evaluateAccess("com.instagram.android")
        engine.requestBreakGlass("com.instagram.android", "Active reason")
        clock.nowMs = baseTime + 15_000L
        assertEquals(FocusBreakGlassStatus.GRANTED, engine.confirmBreakGlass().status)
        assertTrue(engine.endFocusSession())
        assertNull(engine.state.value.activeOverride)
        assertEquals(
            FocusBreakGlassLogOutcome.SESSION_ENDED,
            engine.state.value.breakGlassLog.last().outcome,
        )
        assertFalse(engine.hasActiveOverride("com.instagram.android"))
    }

    // ── Stats and focus score ───────────────────────────────────────────────

    @Test
    fun focusScore_isDerivedFromBlockedAttemptsAndOverrides() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)

        repeat(3) { engine.evaluateAccess("com.instagram.android") }
        assertEquals(FocusBlockerStats(3, 100, 0), engine.state.value.stats)

        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        clock.nowMs = baseTime + 15_000L
        engine.confirmBreakGlass()
        assertEquals(FocusBlockerStats(3, 75, 1), engine.state.value.stats)

        clock.nowMs = baseTime + 15_000L + passDuration
        engine.evaluateAccess("com.tiktok.music")
        assertEquals(FocusBlockerStats(4, 80, 1), engine.state.value.stats)
    }

    @Test
    fun focusBlockerStatsCompute_handlesEdgeCases() {
        assertEquals(FocusBlockerStats(0, 100, 0), FocusBlockerStats.compute(0, 0))
        assertEquals(FocusBlockerStats(5, 100, 0), FocusBlockerStats.compute(5, 0))
        assertEquals(FocusBlockerStats(0, 0, 5), FocusBlockerStats.compute(0, 5))
        assertEquals(FocusBlockerStats(1, 50, 1), FocusBlockerStats.compute(1, 1))
        assertEquals(FocusBlockerStats(1, 33, 2), FocusBlockerStats.compute(1, 2))
        assertEquals(FocusBlockerStats(2, 67, 1), FocusBlockerStats.compute(2, 1))
        assertEquals(FocusBlockerStats(0, 100, 0), FocusBlockerStats.compute(-3, -4))
        assertEquals(
            FocusBlockerStats(0, 100, 0),
            FocusBlockerStats(blockedAttempts = -3, focusScorePercent = 150, overridesUsed = -4).normalized(),
        )
    }

    @Test
    fun resetStats_restoresDefaultTelemetry() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        assertEquals(1, engine.state.value.stats.blockedAttempts)

        clock.nowMs += 500L
        val reset = engine.resetStats()
        assertEquals(FocusBlockerStats(0, 100, 0), reset)
        assertEquals(reset, engine.state.value.stats)
        assertEquals(clock.nowMs, engine.state.value.updatedAtMs)
    }

    // ── Parked target restoration ───────────────────────────────────────────

    @Test
    fun restoreParkedTarget_andRestoreAllParked_removeTargetsAndLogRestoration() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        engine.evaluateAccess("com.tiktok.music")
        assertEquals(
            listOf("com.instagram.android", "com.tiktok.music"),
            engine.state.value.parkedTargets,
        )

        clock.nowMs += 1_000L
        assertTrue(engine.restoreParkedTarget("COM.INSTAGRAM.ANDROID", FocusBlockerTargetKind.APP))
        assertFalse(engine.restoreParkedTarget("com.instagram.android"))
        assertEquals(listOf("com.tiktok.music"), engine.state.value.parkedTargets)
        val restoreEvent = engine.state.value.recentEvents.last()
        assertEquals(FocusBlockerAction.RESTORED, restoreEvent.action)
        assertEquals("com.instagram.android", restoreEvent.target)
        assertEquals("com.instagram.android", restoreEvent.rulePattern)
        assertEquals(clock.nowMs, restoreEvent.timestampMs)

        val restored = engine.restoreAllParked()
        assertEquals(listOf("com.tiktok.music"), restored)
        assertTrue(engine.state.value.parkedTargets.isEmpty())
        assertTrue(engine.restoreAllParked().isEmpty())
    }

    @Test
    fun restoreParkedTarget_withoutKindUsesNormalizedKey() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("m.chat.example", FocusBlockerTargetKind.DOMAIN)
        assertEquals(listOf("m.chat.example"), engine.state.value.parkedTargets)

        assertTrue(engine.restoreParkedTarget(" M.CHAT.EXAMPLE "))
        assertTrue(engine.state.value.parkedTargets.isEmpty())
        val event = engine.state.value.recentEvents.last()
        assertEquals(FocusBlockerAction.RESTORED, event.action)
        assertEquals(FocusBlockerTargetKind.DOMAIN, event.targetKind)
        assertEquals("*.chat.example", event.rulePattern)
    }

    // ── Events and config updates ───────────────────────────────────────────

    @Test
    fun recentEvents_recordDecisionMetadataAndAreCapped() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()

        engine.evaluateAccess("com.instagram.android")
        clock.nowMs += 100L
        engine.evaluateAccess("https://m.chat.example/room", FocusBlockerTargetKind.DOMAIN)
        clock.nowMs += 100L
        engine.setStrictness(FocusBlockerStrictness.GENTLE_NUDGE)
        engine.evaluateAccess("com.instagram.android")

        val events = engine.state.value.recentEvents
        assertEquals(3, events.size)
        val first = events[0]
        assertEquals(baseTime, first.timestampMs)
        assertEquals("com.instagram.android", first.target)
        assertEquals(FocusBlockerTargetKind.APP, first.targetKind)
        assertEquals(FocusBlockerAction.PARKED, first.action)
        assertEquals("com.instagram.android", first.rulePattern)
        assertEquals(FocusBlockerStrictness.AUTO_PARK, first.strictness)

        val second = events[1]
        assertEquals("m.chat.example", second.target)
        assertEquals(FocusBlockerTargetKind.DOMAIN, second.targetKind)
        assertEquals("*.chat.example", second.rulePattern)

        val third = events[2]
        assertEquals(FocusBlockerAction.NUDGED, third.action)
        assertEquals(FocusBlockerStrictness.GENTLE_NUDGE, third.strictness)

        engine.addAllowlistEntry(FocusAllowlistEntry(FocusAllowlistKind.APP, "com.instagram.android"))
        engine.evaluateAccess("com.instagram.android")
        assertEquals(3, engine.state.value.recentEvents.size)

        repeat(105) { engine.evaluateAccess("com.tiktok.music") }
        assertEquals(100, engine.state.value.recentEvents.size)
        assertEquals("com.tiktok.music", engine.state.value.recentEvents.last().target)
    }

    @Test
    fun updateConfig_replacesRulesAndStrictnessWhilePreservingStatsAndShieldToggle() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        engine.setShieldEnabled(false)

        val applied = engine.updateConfig(
            FocusBlockerConfig(
                strictness = FocusBlockerStrictness.HARD_BLOCK,
                rules = listOf(FocusBlockerRule("example.org", FocusBlockerTargetKind.DOMAIN)),
            ),
        )
        assertTrue(applied)
        assertEquals(FocusBlockerStrictness.HARD_BLOCK, engine.state.value.strictness)
        assertFalse(engine.state.value.shieldEnabled)
        assertEquals(1, engine.state.value.stats.blockedAttempts)

        engine.setShieldEnabled(true)
        assertEquals(FocusBlockerAction.ALLOWED, engine.evaluateAccess("com.instagram.android").action)
        val blocked = engine.evaluateAccess("https://EXAMPLE.ORG/page", FocusBlockerTargetKind.DOMAIN)
        assertEquals(FocusBlockerAction.BLOCKED, blocked.action)
        assertEquals("example.org", blocked.target)
    }

    // ── Spatial overlay ─────────────────────────────────────────────────────

    @Test
    fun spatialOverlay_reflectsIdleActiveParkedPendingAndOverrideStates() {
        val clock = TestClock(baseTime)
        val engine = engineFor(
            clock,
            strictness = FocusBlockerStrictness.AUTO_PARK,
            placement = FocusBlockerShieldPlacement.ROOM_LOCK,
            radius = 3.5f,
            anchor = "deep-work-wall",
        )

        val idle = engine.spatialOverlay()
        assertFalse(idle.visible)
        assertEquals("Focus shield idle", idle.statusMessage)
        assertEquals(FocusBlockerShieldPlacement.ROOM_LOCK, idle.placement)
        assertEquals("deep-work-wall", idle.anchorLabel)
        assertEquals(3.5f, idle.radiusMeters, 0.0001f)
        assertEquals(FocusBlockerStrictness.AUTO_PARK, idle.strictness)
        assertEquals(0, idle.parkedTargetCount)
        assertFalse(idle.overrideActive)
        assertFalse(idle.pendingBreakGlass)
        assertEquals(0, idle.blockedAttempts)

        engine.startFocusSession()
        val active = engine.spatialOverlay()
        assertTrue(active.visible)
        assertTrue(active.statusMessage.contains("Auto Park"))
        assertTrue(active.statusMessage.contains("0 intercepted"))

        engine.evaluateAccess("com.instagram.android")
        val parked = engine.spatialOverlay()
        assertEquals(1, parked.parkedTargetCount)
        assertEquals(1, parked.blockedAttempts)
        assertTrue(parked.statusMessage.contains("1 parked"))

        engine.requestBreakGlass("com.instagram.android", "Urgent call")
        val cooling = engine.spatialOverlay()
        assertTrue(cooling.pendingBreakGlass)
        assertFalse(cooling.overrideActive)
        assertTrue(cooling.statusMessage.contains("cooling down"))

        clock.nowMs = baseTime + 15_000L
        val ready = engine.spatialOverlay()
        assertTrue(ready.pendingBreakGlass)
        assertTrue(ready.statusMessage.contains("ready to confirm"))

        engine.confirmBreakGlass()
        clock.nowMs += 1_000L
        val overriding = engine.spatialOverlay()
        assertTrue(overriding.visible)
        assertTrue(overriding.overrideActive)
        assertFalse(overriding.pendingBreakGlass)
        assertTrue(overriding.statusMessage.contains("override active"))
    }

    @Test
    fun spatialOverlay_whenShieldDisabledIsHiddenAndPaused() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        engine.setShieldEnabled(false)

        val overlay = engine.spatialOverlay()
        assertFalse(overlay.visible)
        assertEquals("Shield paused", overlay.statusMessage)
        assertEquals(0, overlay.parkedTargetCount)
        assertEquals(1, overlay.blockedAttempts)
    }

    // ── Config normalization ────────────────────────────────────────────────

    @Test
    fun configNormalization_clampsValuesDeduplicatesAndDropsBlanks() {
        val raw = FocusBlockerConfig(
            strictness = FocusBlockerStrictness.HARD_BLOCK,
            rules = listOf(
                FocusBlockerRule("  COM.Example.App ", FocusBlockerTargetKind.APP, " Ex "),
                FocusBlockerRule("com.example.app", FocusBlockerTargetKind.APP),
                FocusBlockerRule("   ", FocusBlockerTargetKind.APP),
                FocusBlockerRule("*.Social.Example", FocusBlockerTargetKind.DOMAIN, " Social "),
            ),
            allowlist = listOf(
                FocusAllowlistEntry(FocusAllowlistKind.APP, " Com.Urgent.App ", " Urgent "),
                FocusAllowlistEntry(FocusAllowlistKind.APP, "com.urgent.app"),
                FocusAllowlistEntry(FocusAllowlistKind.DOMAIN, "   "),
            ),
            breakGlassCooldownMs = -10L,
            overridePassDurationMs = 0L,
            nudgeMessage = "   ",
            shieldRadiusMeters = 0f,
            shieldAnchorLabel = "   ",
        )
        val normalized = raw.normalized()
        assertEquals(FocusBlockerStrictness.HARD_BLOCK, normalized.strictness)
        assertEquals(2, normalized.rules.size)
        assertEquals("com.example.app", normalized.rules[0].pattern)
        assertEquals("Ex", normalized.rules[0].label)
        assertEquals("*.social.example", normalized.rules[1].pattern)
        assertEquals("Social", normalized.rules[1].label)
        assertEquals(1, normalized.allowlist.size)
        assertEquals("com.urgent.app", normalized.allowlist[0].pattern)
        assertEquals("Urgent", normalized.allowlist[0].label)
        assertEquals(0L, normalized.breakGlassCooldownMs)
        assertEquals(1L, normalized.overridePassDurationMs)
        assertEquals(FOCUS_BLOCKER_DEFAULT_NUDGE_MESSAGE, normalized.nudgeMessage)
        assertEquals(0.25f, normalized.shieldRadiusMeters, 0.0001f)
        assertEquals("focus-shield", normalized.shieldAnchorLabel)

        val engine = SpatialFocusBlockerEngine(raw, clock = { baseTime })
        assertEquals(FocusBlockerStrictness.HARD_BLOCK, engine.state.value.strictness)
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)

        val high = raw.copy(
            shieldRadiusMeters = 999f,
            nudgeMessage = "  Stay focused  ",
            shieldAnchorLabel = " hud ",
        ).normalized()
        assertEquals(20f, high.shieldRadiusMeters, 0.0001f)
        assertEquals("Stay focused", high.nudgeMessage)
        assertEquals("hud", high.shieldAnchorLabel)
    }

    // ── Stats serialization / persistence ───────────────────────────────────

    @Test
    fun focusBlockerStats_serializesWithExpectedFieldNames() {
        val json = Json { encodeDefaults = true }
        val stats = FocusBlockerStats(blockedAttempts = 4, focusScorePercent = 80, overridesUsed = 1)
        val encoded = json.encodeToString(FocusBlockerStats.serializer(), stats)
        assertTrue(encoded.contains("\"blockedAttempts\":4"))
        assertTrue(encoded.contains("\"focusScorePercent\":80"))
        assertTrue(encoded.contains("\"overridesUsed\":1"))

        val decoded = json.decodeFromString(FocusBlockerStats.serializer(), encoded)
        assertEquals(stats, decoded)

        val defaultDecoded = json.decodeFromString(
            FocusBlockerStats.serializer(),
            "{}",
        )
        assertEquals(FocusBlockerStats(0, 100, 0), defaultDecoded)
    }

    @Test
    fun statsJson_exportImportRoundTripAndMalformedInputRejected() {
        val clock = TestClock(baseTime)
        val source = engineFor(clock)
        source.startFocusSession()
        source.evaluateAccess("com.instagram.android")
        source.evaluateAccess("com.tiktok.music")
        val exported = source.exportStatsJson()
        assertTrue(exported.contains("\"blockedAttempts\":2"))
        assertTrue(exported.contains("\"focusScorePercent\":100"))
        assertTrue(exported.contains("\"overridesUsed\":0"))

        val target = engineFor(TestClock(baseTime))
        assertTrue(target.importStatsJson(exported))
        assertEquals(FocusBlockerStats(2, 100, 0), target.state.value.stats)

        assertFalse(target.importStatsJson("not json at all"))
        assertFalse(target.importStatsJson(""))
        assertFalse(target.importStatsJson("   "))
        assertEquals(FocusBlockerStats(2, 100, 0), target.state.value.stats)
    }

    @Test
    fun statsJson_importSanitizesOutOfRangeValuesAndIgnoresUnknownKeys() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        assertTrue(
            engine.importStatsJson(
                """{"blockedAttempts":-5,"focusScorePercent":250,"overridesUsed":-2,"legacy":true}""",
            ),
        )
        assertEquals(FocusBlockerStats(0, 100, 0), engine.state.value.stats)

        assertTrue(
            engine.importStatsJson(
                """{"blockedAttempts":3,"focusScorePercent":-20,"overridesUsed":1}""",
            ),
        )
        assertEquals(FocusBlockerStats(3, 0, 1), engine.state.value.stats)

        val custom = engineFor(clock)
        assertTrue(custom.importStatsJson("""{"blockedAttempts":3,"focusScorePercent":77,"overridesUsed":1}"""))
        assertEquals(FocusBlockerStats(3, 77, 1), custom.state.value.stats)
    }

    @Test
    fun statsJson_importRestoresSanitizedStatsIntoActiveEngine() {
        val clock = TestClock(baseTime)
        val engine = engineFor(clock)
        engine.startFocusSession()
        engine.evaluateAccess("com.instagram.android")
        clock.nowMs += 2_000L

        assertTrue(engine.importStatsJson("""{"blockedAttempts":7,"focusScorePercent":88,"overridesUsed":1}"""))
        assertEquals(FocusBlockerStats(7, 88, 1), engine.state.value.stats)
        assertEquals(baseTime + 2_000L, engine.state.value.updatedAtMs)
        assertEquals(FocusBlockerAction.PARKED, engine.evaluateAccess("com.tiktok.music").action)
        assertEquals(8, engine.state.value.stats.blockedAttempts)
    }
}
