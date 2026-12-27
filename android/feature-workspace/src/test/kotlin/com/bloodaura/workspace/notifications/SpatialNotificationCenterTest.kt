package com.bloodaura.workspace.notifications

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.FlickDirection
import com.bloodaura.core.hardware.GestureEvent
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.protocol.AuraMode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialNotificationCenterTest {

    private fun notification(
        id: String = "n1",
        packageName: String = "com.example.chat",
        appName: String = "Chat",
        title: String = "Sarah",
        body: String = "Running five minutes late",
        priority: NotificationPriority = NotificationPriority.NORMAL,
        timestampMs: Long = 0L,
        spokenSummary: String? = null,
        actionDeepLink: String? = null,
        dismissed: Boolean = false,
        snoozedUntilMs: Long? = null,
        contactId: String? = null,
    ): SpatialNotification = SpatialNotification(
        id = id,
        packageName = packageName,
        appName = appName,
        title = title,
        body = body,
        priority = priority,
        timestampMs = timestampMs,
        spokenSummary = spokenSummary,
        actionDeepLink = actionDeepLink,
        dismissed = dismissed,
        snoozedUntilMs = snoozedUntilMs,
        contactId = contactId,
    )

    @Test
    fun initialState_isEmptyInCommandCenter() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        val state = center.state.value

        assertEquals(AuraMode.COMMAND_CENTER, state.mode)
        assertEquals(DndShieldPolicy(), state.shieldPolicy)
        assertTrue(state.notifications.isEmpty())
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.queuedSilently.isEmpty())
        assertTrue(state.focusBatch.isEmpty())
        assertTrue(state.edgeGlows.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertEquals(0L, state.revision)
        assertEquals(1_000L, state.updatedAtMillis)
        assertFalse(state.dndShieldActive)
        assertNull(state.activeWhisper)
        assertEquals(0, state.unreadCount)
        assertEquals(0, state.pendingWhisperCount)
    }

    @Test
    fun postNormal_surfacesUpperPeripheralToastAndWhisper() {
        val emissions = mutableListOf<NotificationCenterState>()
        val center = SpatialNotificationCenter(
            clock = { 2_000L },
            onStateChanged = { emissions += it },
        )

        val state = center.post(notification(id = "n1"))

        assertEquals(1, state.notifications.size)
        val stored = state.notifications.single()
        assertEquals("n1", stored.id)
        assertEquals(2_000L, stored.timestampMs)
        assertFalse(stored.dismissed)

        val toast = state.visibleToasts.single()
        assertEquals("n1", toast.id)
        assertEquals(NotificationPriority.NORMAL, toast.priority)
        assertEquals(2_000L, toast.createdAtMillis)
        assertEquals(2_000L + NotificationPriority.NORMAL.defaultToastDurationMs, toast.expiresAtMillis)
        assertTrue(toast.pose.isInFront)
        assertTrue(toast.inComfortCone)
        assertTrue(toast.fitsComfortCone)
        assertTrue(toast.inUpperPeripheralBand)
        assertTrue(toast.inUpperPeripheralComfortBand)
        assertTrue(toast.inFov)
        assertTrue(toast.elevationDeg >= 8f)
        assertTrue(toast.elevationDeg <= 17f)
        assertTrue(kotlin.math.abs(toast.azimuthDeg) <= AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f)
        assertEquals(0, toast.slotIndex)

        val whisper = state.whisperQueue.single()
        assertEquals("n1", whisper.notificationId)
        assertEquals("Chat. Sarah. Running five minutes late", whisper.text)
        assertEquals(NotificationPriority.NORMAL, whisper.priority)
        assertEquals("whisper", whisper.voiceStyle)
        assertTrue(whisper.estimatedDurationMs in 700L..8_000L)
        assertEquals(whisper, state.activeWhisper)
        assertEquals(whisper, state.currentWhisper)

        assertEquals(1L, state.revision)
        assertEquals(2_000L, state.updatedAtMillis)
        assertEquals(1, state.unreadCount)
        assertEquals(1, emissions.size)
        assertEquals(state, emissions.single())
        assertEquals(state, center.state.value)
    }

    @Test
    fun ambient_doesNotEnqueueWhisper() {
        val center = SpatialNotificationCenter(clock = { 100L })
        val state = center.post(notification(id = "ambient", priority = NotificationPriority.AMBIENT))

        assertEquals(1, state.visibleToasts.size)
        assertTrue(state.whisperQueue.isEmpty())
        assertNull(state.activeWhisper)
    }

    @Test
    fun spokenSummary_formatsConciseTtsText() {
        val explicit = notification(
            spokenSummary = "  **Urgent** from\nSarah https://example.com/very/long/link   ",
        )
        assertEquals("Urgent from Sarah link", SpatialNotificationCenter.spokenSummaryFor(explicit))

        val explicitEmpty = notification(spokenSummary = "   ")
        assertEquals("Chat. Sarah. Running five minutes late", SpatialNotificationCenter.spokenSummaryFor(explicitEmpty))

        val longBody = "word ".repeat(80)
        val long = notification(title = "Long update", body = longBody)
        val summary = SpatialNotificationCenter.spokenSummaryFor(long)
        assertTrue(summary.length <= SpatialNotificationCenter.MAX_SPOKEN_SUMMARY_CHARS)
        assertTrue(summary.endsWith("..."))
        assertFalse(summary.contains("\n"))

        val onlyApp = notification(title = "", body = "")
        assertEquals("New notification from Chat", SpatialNotificationCenter.spokenSummaryFor(onlyApp))

        val everythingBlank = notification(appName = "", packageName = "", title = "", body = "")
        assertEquals("New notification", SpatialNotificationCenter.spokenSummaryFor(everythingBlank))

        val packageFallback = notification(appName = "", packageName = "com.example.messages", title = "Hi", body = "")
        assertEquals("messages. Hi", SpatialNotificationCenter.spokenSummaryFor(packageFallback))

        val shortDuration = SpatialNotificationCenter.estimateSpeechDurationMs("Hi there")
        val longDuration = SpatialNotificationCenter.estimateSpeechDurationMs("word ".repeat(200))
        assertTrue(shortDuration in 700L..8_000L)
        assertTrue(longDuration > shortDuration)
        assertEquals(8_000L, longDuration)
    }

    @Test
    fun whisperQueue_prioritizesAndPreemptsAndCompletes() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        center.post(notification(id = "normal", priority = NotificationPriority.NORMAL), nowMillis = 1_000L)
        var state = center.post(notification(id = "critical", priority = NotificationPriority.CRITICAL), nowMillis = 1_100L)
        assertEquals(listOf("critical", "normal"), state.whisperQueue.map { it.notificationId })
        assertEquals("critical", state.activeWhisper?.notificationId)

        state = center.post(notification(id = "urgent", priority = NotificationPriority.URGENT), nowMillis = 1_200L)
        assertEquals(listOf("critical", "urgent", "normal"), state.whisperQueue.map { it.notificationId })
        assertTrue(state.whisperQueue.first().isUrgent)

        val consumed = center.completeWhisper(nowMillis = 1_300L)
        assertNotNull(consumed)
        assertEquals("critical", consumed?.notificationId)
        assertEquals(listOf("urgent", "normal"), center.state.value.whisperQueue.map { it.notificationId })

        val urgentWhisper = center.state.value.whisperQueue.first { it.notificationId == "urgent" }
        val removed = center.completeWhisper(urgentWhisper.id, nowMillis = 1_400L)
        assertEquals(urgentWhisper, removed)
        assertEquals(listOf("normal"), center.state.value.whisperQueue.map { it.notificationId })

        val active = center.consumeWhisper(nowMillis = 1_500L)
        assertEquals("normal", active?.notificationId)
        assertNull(center.completeWhisper(nowMillis = 1_600L))
        assertTrue(center.state.value.whisperQueue.isEmpty())

        center.post(notification(id = "again", priority = NotificationPriority.NORMAL), nowMillis = 2_000L)
        center.clearWhisperQueue(nowMillis = 2_100L)
        assertTrue(center.state.value.whisperQueue.isEmpty())
    }

    @Test
    fun duplicateId_replacesInboxToastAndWhisper() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        center.post(notification(id = "same", body = "First"), nowMillis = 1_000L)

        val state = center.post(
            notification(id = "same", body = "Updated body", priority = NotificationPriority.URGENT),
            nowMillis = 1_050L,
        )

        assertEquals(1, state.notifications.size)
        assertEquals("Updated body", state.notifications.single().body)
        assertEquals(NotificationPriority.URGENT, state.notifications.single().priority)
        assertEquals(1, state.visibleToasts.size)
        assertEquals(NotificationPriority.URGENT, state.visibleToasts.single().priority)
        assertEquals(1, state.whisperQueue.size)
        assertEquals("Chat. Sarah. Updated body", state.whisperQueue.single().text)
        assertEquals(1_050L, state.visibleToasts.single().createdAtMillis)
    }

    @Test
    fun tick_autoExpiresToastsAndReflowsRemainingSlots() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        center.post(notification(id = "normal", priority = NotificationPriority.NORMAL), nowMillis = 1_000L)
        var state = center.post(notification(id = "ambient", priority = NotificationPriority.AMBIENT), nowMillis = 1_100L)

        // Priority ordering keeps NORMAL in slot 0 and AMBIENT in slot 1.
        assertEquals(2, state.visibleToasts.size)
        assertEquals("normal", state.visibleToasts[0].id)
        assertEquals("ambient", state.visibleToasts[1].id)
        assertTrue(state.visibleToasts.all { it.inUpperPeripheralBand })

        // AMBIENT expires at 1_100 + 2_400 = 3_500.
        state = center.tick(nowMillis = 3_499L)
        assertEquals(2, state.visibleToasts.size)
        state = center.tick(nowMillis = 3_500L)
        assertEquals(1, state.visibleToasts.size)
        assertEquals("normal", state.visibleToasts.single().id)
        assertEquals(0, state.visibleToasts.single().slotIndex)
        // Expiry hides the toast but keeps the notification unread in the inbox.
        assertEquals(2, state.activeNotifications.size)

        // NORMAL expires at 1_000 + 3_600 = 4_600.
        state = center.tick(nowMillis = 4_599L)
        assertEquals(1, state.visibleToasts.size)
        state = center.tick(nowMillis = 4_600L)
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isNotEmpty())
    }

    @Test
    fun maxVisibleToasts_capsStackAndKeepsHighestPriority() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        for (i in 1..4) {
            center.post(
                notification(id = "n$i", priority = NotificationPriority.NORMAL),
                nowMillis = 1_000L + i,
            )
        }
        var state = center.post(notification(id = "crit", priority = NotificationPriority.CRITICAL), nowMillis = 2_000L)

        assertEquals(3, state.visibleToasts.size)
        assertEquals("crit", state.visibleToasts.first().id)
        assertEquals(NotificationPriority.CRITICAL, state.visibleToasts.first().priority)
        assertEquals(setOf(0, 1, 2), state.visibleToasts.map { it.slotIndex }.toSet())
        assertTrue(state.visibleToasts.all { it.inUpperPeripheralBand && it.fitsComfortCone })
        assertEquals(5, state.activeNotifications.size)

        state = center.tick(nowMillis = 2_000L + NotificationPriority.CRITICAL.defaultToastDurationMs)
        assertTrue(state.visibleToasts.isEmpty())
    }

    @Test
    fun wristFlick_dismissesFrontToastAndRemovesQueues() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        center.post(notification(id = "first"), nowMillis = 1_000L)
        var state = center.post(notification(id = "second"), nowMillis = 1_100L)
        assertEquals("second", state.visibleToasts.first().id)

        assertTrue(center.onWristFlick(FlickDirection.RIGHT, nowMillis = 1_200L))
        state = center.state.value
        assertEquals(1, state.visibleToasts.size)
        assertEquals("first", state.visibleToasts.single().id)
        assertTrue(state.notificationById("second")!!.dismissed)
        assertFalse(state.notificationById("first")!!.dismissed)
        assertTrue(state.whisperQueue.none { it.notificationId == "second" })
        assertEquals(1, state.unreadCount)

        assertTrue(center.onWristFlick(FlickDirection.LEFT, nowMillis = 1_300L))
        state = center.state.value
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.notificationById("first")!!.dismissed)
        assertTrue(state.whisperQueue.isEmpty())

        assertFalse(center.onWristFlick(FlickDirection.RIGHT, nowMillis = 1_400L))
    }

    @Test
    fun wristFlickGestureEventsAndGlowFallback() {
        val center = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.IMAX_CINEMA,
        )
        center.post(notification(id = "crit", priority = NotificationPriority.CRITICAL), nowMillis = 1_000L)
        assertEquals(1, center.state.value.edgeGlows.size)

        // A wrist flick over a critical edge glow acknowledges it.
        val flick = GestureEvent.WristFlick(
            timestampMillis = 1_100L,
            hand = HandSide.RIGHT,
            direction = FlickDirection.RIGHT,
            speedMetersPerSec = 2.4f,
        )
        assertTrue(center.onWristFlick(flick))
        assertTrue(center.state.value.edgeGlows.isEmpty())
        assertTrue(center.state.value.notificationById("crit")!!.dismissed)
        assertFalse(center.onGestureEvent(GestureEvent.HandLost(1_200L, HandSide.LEFT)))

        // In command center a gesture event dismisses the active toast.
        val command = SpatialNotificationCenter(clock = { 2_000L })
        command.post(notification(id = "toast"), nowMillis = 2_000L)
        val upFlick = GestureEvent.WristFlick(
            timestampMillis = 2_100L,
            hand = HandSide.LEFT,
            direction = FlickDirection.UP,
            speedMetersPerSec = 2.0f,
        )
        assertTrue(command.onGestureEvent(upFlick))
        assertTrue(command.state.value.notificationById("toast")!!.dismissed)
    }

    @Test
    fun snooze_hidesToastAndWhisperThenWakesAtDeadline() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        center.post(notification(id = "n1"), nowMillis = 1_000L)
        assertTrue(center.snooze("n1", durationMillis = 5_000L, nowMillis = 1_000L))

        var state = center.state.value
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertEquals(6_000L, state.notifications.single().snoozedUntilMs)
        assertFalse(state.notifications.single().dismissed)

        state = center.tick(nowMillis = 5_999L)
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertEquals(6_000L, state.notifications.single().snoozedUntilMs)

        state = center.tick(nowMillis = 6_000L)
        assertNull(state.notifications.single().snoozedUntilMs)
        assertEquals(1, state.visibleToasts.size)
        assertEquals(6_000L, state.visibleToasts.single().createdAtMillis)
        assertEquals(6_000L + NotificationPriority.NORMAL.defaultToastDurationMs, state.visibleToasts.single().expiresAtMillis)
        assertEquals(1, state.whisperQueue.size)

        assertFalse(center.snooze("missing", 1_000L, nowMillis = 7_000L))
    }

    @Test
    fun snoozeUntil_andUnsnooze() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        center.post(notification(id = "n1"), nowMillis = 1_000L)
        assertTrue(center.snoozeUntil("n1", untilMillis = 10_000L, nowMillis = 1_000L))
        assertEquals(10_000L, center.state.value.notifications.single().snoozedUntilMs)

        var state = center.tick(nowMillis = 9_999L)
        assertTrue(state.visibleToasts.isEmpty())
        state = center.tick(nowMillis = 10_000L)
        assertEquals(1, state.visibleToasts.size)

        // Snooze again and wake immediately via unsnooze.
        assertTrue(center.snooze("n1", 60_000L, nowMillis = 10_100L))
        assertTrue(center.state.value.visibleToasts.isEmpty())
        assertTrue(center.unsnooze("n1", nowMillis = 10_200L))
        state = center.state.value
        assertNull(state.notifications.single().snoozedUntilMs)
        assertEquals(1, state.visibleToasts.size)
        assertEquals(1, state.whisperQueue.size)
        assertTrue(state.visibleToasts.single().inUpperPeripheralBand)
    }

    @Test
    fun incomingSnoozedOrDismissedNotification_waitsOrStaysDismissed() {
        val center = SpatialNotificationCenter(clock = { 1_000L })
        center.post(notification(id = "dismissed", dismissed = true), nowMillis = 1_000L)
        center.post(notification(id = "future", snoozedUntilMs = 4_000L), nowMillis = 1_000L)

        var state = center.state.value
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertTrue(state.notificationById("dismissed")!!.dismissed)
        assertEquals(4_000L, state.notificationById("future")!!.snoozedUntilMs)
        assertEquals(0, state.unreadCount)
        assertEquals(1, state.activeNotifications.size)

        state = center.tick(nowMillis = 4_000L)
        assertNull(state.notificationById("future")!!.snoozedUntilMs)
        assertEquals(1, state.visibleToasts.size)
        assertEquals("future", state.visibleToasts.single().id)
        assertTrue(state.whisperQueue.any { it.notificationId == "future" })
        assertTrue(state.whisperQueue.none { it.notificationId == "dismissed" })
    }

    @Test
    fun cinemaDnd_queuesAmbientNormalUrgentSilentlyAndOnlyGlowsCritical() {
        val center = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.IMAX_CINEMA,
        )
        assertTrue(center.state.value.dndShieldActive)

        center.post(notification(id = "ambient", priority = NotificationPriority.AMBIENT), nowMillis = 1_000L)
        center.post(notification(id = "normal", priority = NotificationPriority.NORMAL), nowMillis = 1_050L)
        var state = center.post(notification(id = "urgent", priority = NotificationPriority.URGENT), nowMillis = 1_100L)

        assertEquals(listOf("ambient", "normal", "urgent"), state.queuedSilently.map { it.id })
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertTrue(state.edgeGlows.isEmpty())
        assertEquals(3, state.activeNotifications.size)

        state = center.post(notification(id = "critical", priority = NotificationPriority.CRITICAL), nowMillis = 1_200L)
        assertEquals(1, state.edgeGlows.size)
        val glow = state.edgeGlows.single()
        assertEquals("critical", glow.notificationId)
        assertEquals(SpatialNotificationCenter.EDGE_GLOW_COLOR_HEX, glow.colorHex)
        assertEquals(SpatialNotificationCenter.CRITICAL_EDGE_GLOW_DURATION_MS + 1_200L, glow.expiresAtMillis)
        assertTrue(glow.inFov)
        assertFalse(glow.inComfortCone)
        assertTrue(glow.intensity > 0.5f)
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertEquals(listOf("ambient", "normal", "urgent"), state.queuedSilently.map { it.id })

        state = center.tick(nowMillis = 1_200L + SpatialNotificationCenter.CRITICAL_EDGE_GLOW_DURATION_MS)
        assertTrue(state.edgeGlows.isEmpty())
        assertTrue(state.activeNotifications.any { it.id == "critical" })

        // Hyper Gaming shares the same DND rules.
        val gaming = SpatialNotificationCenter(clock = { 2_000L }, mode = AuraMode.HYPER_GAMING)
        gaming.post(notification(id = "g-normal"), nowMillis = 2_000L)
        gaming.post(notification(id = "g-critical", priority = NotificationPriority.CRITICAL), nowMillis = 2_100L)
        assertEquals(listOf("g-normal"), gaming.state.value.queuedSilently.map { it.id })
        assertEquals(listOf("g-critical"), gaming.state.value.edgeGlows.map { it.notificationId })
        assertTrue(gaming.state.value.visibleToasts.isEmpty())
        assertTrue(gaming.state.value.whisperQueue.isEmpty())
    }

    @Test
    fun dndShieldPolicy_decisionsAreModeAwareAndDeterministic() {
        val normal = notification(priority = NotificationPriority.NORMAL)
        val urgent = notification(priority = NotificationPriority.URGENT)
        val critical = notification(priority = NotificationPriority.CRITICAL)
        val policy = DndShieldPolicy()

        assertFalse(policy.isShieldedMode(AuraMode.COMMAND_CENTER))
        assertFalse(policy.isShieldedMode(AuraMode.SPATIAL_PARTY))
        assertTrue(policy.isShieldedMode(AuraMode.IMAX_CINEMA))
        assertTrue(policy.isShieldedMode(AuraMode.HYPER_GAMING))
        assertTrue(policy.isShieldedMode(AuraMode.FOCUS_POD))
        assertTrue(policy.usesCinemaGamingShield(AuraMode.HYPER_GAMING))
        assertTrue(policy.batchesInFocusPod(AuraMode.FOCUS_POD))

        val surface = policy.decide(normal, AuraMode.COMMAND_CENTER)
        assertEquals(DndDelivery.SURFACE, surface.delivery)
        assertTrue(surface.showToast)
        assertTrue(surface.speakWhisper)
        assertFalse(surface.isSilenced)
        assertTrue(policy.shouldSurface(normal, AuraMode.SPATIAL_PARTY))
        assertFalse(policy.shouldSpeak(notification(priority = NotificationPriority.AMBIENT), AuraMode.SPATIAL_PARTY))

        val queued = policy.decide(urgent, AuraMode.IMAX_CINEMA)
        assertEquals(DndDelivery.QUEUE_SILENT, queued.delivery)
        assertTrue(queued.queueSilently)
        assertFalse(queued.showToast)
        assertFalse(queued.speakWhisper)

        val glow = policy.decide(critical, AuraMode.HYPER_GAMING)
        assertEquals(DndDelivery.PERIPHERAL_EDGE_GLOW, glow.delivery)
        assertTrue(glow.edgeGlow)
        assertFalse(glow.showToast)
        assertFalse(glow.speakWhisper)
        assertTrue(glow.isSurfaced)
        assertTrue(policy.shouldSurface(critical, AuraMode.IMAX_CINEMA))

        val disabledGlow = DndShieldPolicy(cinemaGamingEdgeGlowEnabled = false)
            .decide(critical, AuraMode.IMAX_CINEMA)
        assertEquals(DndDelivery.QUEUE_SILENT, disabledGlow.delivery)
        assertFalse(disabledGlow.edgeGlow)

        val batched = policy.decide(critical, AuraMode.FOCUS_POD)
        assertEquals(DndDelivery.BATCH_UNTIL_BREAK, batched.delivery)
        assertTrue(batched.batchUntilBreak)
        assertFalse(batched.showToast)
        assertFalse(batched.speakWhisper)

        val disabled = DndShieldPolicy(enabled = false).decide(normal, AuraMode.IMAX_CINEMA)
        assertEquals(DndDelivery.SURFACE, disabled.delivery)
        assertTrue(disabled.showToast)
        assertTrue(disabled.speakWhisper)

        assertEquals(DndDelivery.SURFACE, policy.evaluate(AuraMode.SPATIAL_PARTY, critical).delivery)
        assertEquals(
            NotificationPriority.CRITICAL,
            NotificationPriority.fromWire("CRITICAL"),
        )
        assertNull(NotificationPriority.fromWire("nope"))
    }

    @Test
    fun vipAllowlist_bypassesCinemaGamingAndFocusShield() {
        val policy = DndShieldPolicy(
            vipPackages = setOf("  COM.WHATSAPP  "),
            vipContacts = setOf("Mom", "alice@example.com"),
        ).normalized()
        assertEquals(setOf("com.whatsapp"), policy.vipPackages)
        assertEquals(setOf("mom", "alice@example.com"), policy.vipContacts)
        assertEquals(policy.vipPackages, policy.vipApps)
        assertEquals(policy.vipPackages, policy.allowlistedPackages)
        assertEquals(policy.vipContacts, policy.allowlistedContacts)

        val whatsapp = notification(
            id = "wa",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            priority = NotificationPriority.NORMAL,
        )
        val mom = notification(
            id = "mom",
            packageName = "com.example.chat",
            appName = "Chat",
            title = "Mom: Dinner?",
            contactId = "MOM",
        )
        val alice = notification(
            id = "alice",
            packageName = "com.example.mail",
            appName = "Mail",
            title = "Alice",
            contactId = "alice@example.com",
        )
        val slack = notification(id = "slack", packageName = "com.Slack", appName = "Slack")

        assertTrue(policy.isVipPackage(whatsapp))
        assertTrue(policy.isVipContact(mom))
        assertTrue(policy.isVipContact(alice))
        assertTrue(policy.isVip(whatsapp))
        assertFalse(policy.isVip(slack))

        val cinema = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.IMAX_CINEMA,
            policy = policy,
        )
        cinema.post(whatsapp, nowMillis = 1_000L)
        var state = cinema.state.value
        assertEquals(1, state.visibleToasts.size)
        assertEquals("wa", state.visibleToasts.single().id)
        assertEquals(1, state.whisperQueue.size)
        assertTrue(state.queuedSilently.isEmpty())
        assertTrue(state.edgeGlows.isEmpty())

        cinema.post(mom, nowMillis = 1_100L)
        state = cinema.state.value
        assertEquals(2, state.visibleToasts.size)
        assertTrue(state.queuedSilently.isEmpty())
        assertTrue(state.whisperQueue.any { it.notificationId == "mom" })

        // Without contactId, the contact token in the title still matches.
        val momByTitle = mom.copy(id = "mom-title", contactId = null, title = "Mom - call me")
        assertTrue(policy.isVipContact(momByTitle))
        cinema.post(momByTitle, nowMillis = 1_200L)
        state = cinema.state.value
        assertEquals(3, state.visibleToasts.size)
        assertTrue(state.queuedSilently.isEmpty())

        // Ambient VIP bypasses DND as a toast but stays silent.
        cinema.post(
            whatsapp.copy(id = "wa-ambient", priority = NotificationPriority.AMBIENT),
            nowMillis = 1_300L,
        )
        state = cinema.state.value
        assertTrue(state.whisperQueue.none { it.notificationId == "wa-ambient" })
        assertTrue(state.queuedSilently.isEmpty())

        // Non-VIP still respects the shield.
        cinema.post(slack, nowMillis = 1_400L)
        assertEquals(listOf("slack"), cinema.state.value.queuedSilently.map { it.id })
    }

    @Test
    fun focusPod_batchesUntilBreakThenSurfaces() {
        val center = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.FOCUS_POD,
        )
        center.post(notification(id = "ambient", priority = NotificationPriority.AMBIENT), nowMillis = 1_000L)
        center.post(notification(id = "normal", priority = NotificationPriority.NORMAL), nowMillis = 1_050L)
        center.post(notification(id = "urgent", priority = NotificationPriority.URGENT), nowMillis = 1_100L)
        var state = center.post(notification(id = "critical", priority = NotificationPriority.CRITICAL), nowMillis = 1_150L)

        assertEquals(listOf("ambient", "normal", "urgent", "critical"), state.focusBatch.map { it.id })
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertTrue(state.edgeGlows.isEmpty())
        assertTrue(state.queuedSilently.isEmpty())
        assertTrue(state.dndShieldActive)

        state = center.flushFocusBatch(nowMillis = 5_000L)
        assertTrue(state.focusBatch.isEmpty())
        assertEquals(3, state.visibleToasts.size)
        assertEquals(
            listOf("critical", "urgent", "normal"),
            state.visibleToasts.map { it.id },
        )
        assertTrue(state.visibleToasts.all { it.inUpperPeripheralBand })
        assertEquals(
            listOf("critical", "urgent", "normal"),
            state.whisperQueue.map { it.notificationId },
        )
        assertEquals(4, state.activeNotifications.size)
        assertFalse(state.notificationById("ambient")!!.dismissed)
    }

    @Test
    fun focusPod_vipBypassesBatchAndClearFocusBatchDismisses() {
        val center = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.FOCUS_POD,
            policy = DndShieldPolicy(vipContacts = setOf("Boss")),
        )
        center.post(notification(id = "batched"), nowMillis = 1_000L)
        center.post(
            notification(id = "vip", title = "Boss", contactId = "boss", priority = NotificationPriority.URGENT),
            nowMillis = 1_050L,
        )

        var state = center.state.value
        assertEquals(listOf("batched"), state.focusBatch.map { it.id })
        assertEquals(listOf("vip"), state.visibleToasts.map { it.id })
        assertEquals(listOf("vip"), state.whisperQueue.map { it.notificationId })

        state = center.clearFocusBatch(nowMillis = 2_000L)
        assertTrue(state.focusBatch.isEmpty())
        assertTrue(state.notificationById("batched")!!.dismissed)
        assertFalse(state.notificationById("vip")!!.dismissed)
        assertEquals(1, state.visibleToasts.size)

        // Policy edits are live and normalized.
        center.addVipContact("  Carol ")
        assertTrue(center.state.value.shieldPolicy.vipContacts.contains("carol"))
        center.post(notification(id = "carol", title = "Carol", contactId = "CAROL"), nowMillis = 2_100L)
        assertEquals(2, center.state.value.visibleToasts.size)
        center.removeVipContact("carol")
        center.post(notification(id = "carol-2", title = "Carol", contactId = "CAROL"), nowMillis = 2_200L)
        assertTrue(center.state.value.focusBatch.any { it.id == "carol-2" })

        center.addVipPackage("com.example.chat")
        center.post(notification(id = "pkg", packageName = "com.example.chat"), nowMillis = 2_300L)
        assertTrue(center.state.value.visibleToasts.any { it.id == "pkg" })
        center.removeVipPackage("com.example.chat")
        center.post(notification(id = "pkg-2", packageName = "com.example.chat"), nowMillis = 2_400L)
        assertTrue(center.state.value.focusBatch.any { it.id == "pkg-2" })
    }

    @Test
    fun modeSwitch_clearsDistractionsAndDisableShieldBypasses() {
        var now = 1_000L
        val center = SpatialNotificationCenter(clock = { now })

        center.post(notification(id = "normal"), nowMillis = 1_000L)
        assertTrue(center.state.value.visibleToasts.isNotEmpty())
        assertTrue(center.state.value.whisperQueue.isNotEmpty())

        center.setMode(AuraMode.IMAX_CINEMA, nowMillis = 1_100L)
        var state = center.state.value
        assertEquals(AuraMode.IMAX_CINEMA, state.mode)
        assertTrue(state.visibleToasts.isEmpty())
        assertTrue(state.whisperQueue.isEmpty())
        assertTrue(state.dndShieldActive)

        now = 1_200L
        center.post(notification(id = "queued"), nowMillis = 1_200L)
        assertEquals(listOf("queued"), center.state.value.queuedSilently.map { it.id })

        center.setMode(AuraMode.COMMAND_CENTER, nowMillis = 1_300L)
        state = center.state.value
        assertFalse(state.dndShieldActive)
        assertEquals(listOf("queued"), state.queuedSilently.map { it.id })
        center.post(notification(id = "fresh"), nowMillis = 1_300L)
        assertEquals(1, center.state.value.visibleToasts.size)
        assertEquals("fresh", center.state.value.visibleToasts.single().id)

        // Disabling the shield makes cinema surface normally.
        center.setMode(AuraMode.IMAX_CINEMA, nowMillis = 1_400L)
        center.setShieldEnabled(false, nowMillis = 1_500L)
        assertFalse(center.state.value.dndShieldActive)
        center.post(notification(id = "bypass", priority = NotificationPriority.URGENT), nowMillis = 1_500L)
        assertEquals("bypass", center.state.value.visibleToasts.single().id)
        assertTrue(center.state.value.whisperQueue.any { it.notificationId == "bypass" })

        center.setShieldEnabled(true, nowMillis = 1_600L)
        center.post(notification(id = "held", priority = NotificationPriority.URGENT), nowMillis = 1_600L)
        assertTrue(center.state.value.queuedSilently.any { it.id == "held" })
    }

    @Test
    fun releaseQueuedNotifications_surfacesSilencedInbox() {
        val center = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.HYPER_GAMING,
        )
        center.post(notification(id = "a", priority = NotificationPriority.AMBIENT), nowMillis = 1_000L)
        center.post(notification(id = "b", priority = NotificationPriority.NORMAL), nowMillis = 1_100L)
        center.post(notification(id = "c", priority = NotificationPriority.URGENT), nowMillis = 1_200L)
        assertEquals(3, center.state.value.queuedSilently.size)

        val state = center.releaseQueuedNotifications(nowMillis = 2_000L)
        assertTrue(state.queuedSilently.isEmpty())
        assertEquals(3, state.visibleToasts.size)
        assertEquals(listOf("c", "b"), state.whisperQueue.map { it.notificationId })
        assertTrue(state.visibleToasts.all { it.inUpperPeripheralBand })
    }

    @Test
    fun dismissAndBatchClear_clearEverySurface() {
        val center = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.IMAX_CINEMA,
        )
        center.post(notification(id = "q1"), nowMillis = 1_000L)
        center.post(notification(id = "c1", priority = NotificationPriority.CRITICAL), nowMillis = 1_100L)
        assertTrue(center.dismiss("q1", nowMillis = 1_200L))
        assertFalse(center.dismiss("missing", nowMillis = 1_200L))
        assertEquals(listOf("c1"), center.state.value.edgeGlows.map { it.notificationId })
        assertTrue(center.state.value.queuedSilently.isEmpty())
        assertTrue(center.state.value.notificationById("q1")!!.dismissed)

        center.setMode(AuraMode.COMMAND_CENTER, nowMillis = 1_300L)
        center.post(notification(id = "t1"), nowMillis = 1_300L)
        center.post(notification(id = "t2", priority = NotificationPriority.CRITICAL), nowMillis = 1_400L)
        assertTrue(center.state.value.visibleToasts.isNotEmpty())
        assertTrue(center.state.value.whisperQueue.isNotEmpty())

        val cleared = center.batchClear(nowMillis = 2_000L)
        assertTrue(cleared.notifications.all { it.dismissed })
        assertTrue(cleared.activeNotifications.isEmpty())
        assertTrue(cleared.visibleToasts.isEmpty())
        assertTrue(cleared.whisperQueue.isEmpty())
        assertTrue(cleared.edgeGlows.isEmpty())
        assertTrue(cleared.queuedSilently.isEmpty())
        assertTrue(cleared.focusBatch.isEmpty())
        assertEquals(0, cleared.unreadCount)

        // New notifications still work after a batch clear.
        val fresh = center.post(notification(id = "fresh"), nowMillis = 2_100L)
        assertEquals(1, fresh.visibleToasts.size)
        assertEquals("fresh", fresh.visibleToasts.single().id)
        assertTrue(center.clearAll(nowMillis = 2_200L).activeNotifications.isEmpty())
        assertTrue(center.clearBatch(nowMillis = 2_300L).activeNotifications.isEmpty())
    }

    @Test
    fun upperPeripheralBand_andEdgeGlowGeometry_fitTheOptics() {
        for (slot in SpatialNotificationCenter.TOAST_SLOTS_DEG.indices) {
            val pose = SpatialNotificationCenter.upperPeripheralToastPose(slot)
            val toast = SpatialToast(
                notification = notification(),
                pose = pose,
                slotIndex = slot,
            )
            assertTrue("slot $slot front", pose.isInFront)
            assertTrue("slot $slot cone", toast.fitsComfortCone)
            assertTrue("slot $slot band", toast.inUpperPeripheralBand)
            assertTrue("slot $slot fov", toast.inFov)
            assertTrue(toast.elevationDeg in 11f..16f)
            assertTrue(kotlin.math.abs(toast.azimuthDeg) <= 17f)
            val (widthDeg, _) = AuraHardwareProfile.angularSizeDeg(pose)
            assertTrue(kotlin.math.abs(toast.azimuthDeg) + widthDeg / 2f <= AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f)
        }

        for (edge in PeripheralEdge.entries) {
            val pose = SpatialNotificationCenter.peripheralEdgeGlowPose(edge)
            val glow = PeripheralEdgeGlow(
                id = "g",
                notificationId = "n",
                edge = edge,
                pose = pose,
                createdAtMillis = 1_000L,
                expiresAtMillis = 2_000L,
            )
            assertFalse("edge $edge should stay peripheral", glow.inComfortCone)
            assertTrue("edge $edge inside FOV", glow.inFov)
            assertTrue(glow.remainingMillis(1_500L) == 500L)
            assertFalse(glow.isExpired(1_999L))
            assertTrue(glow.isExpired(2_000L))
        }
        assertEquals(PeripheralEdge.TOP_LEFT, PeripheralEdge.fromWire("top-left"))
        assertNull(PeripheralEdge.fromWire("nowhere"))
    }

    @Test
    fun toastTimingAndRevision_updateDeterministically() {
        var now = 10L
        val emissions = mutableListOf<NotificationCenterState>()
        val center = SpatialNotificationCenter(
            clock = { now },
            onStateChanged = { emissions += it },
        )
        now = 20L
        var state = center.post(notification(id = "n1"), nowMillis = now)
        assertEquals(1L, state.revision)
        assertEquals(20L, state.updatedAtMillis)
        assertEquals(20L + NotificationPriority.NORMAL.defaultToastDurationMs, state.visibleToasts.single().expiresAtMillis)

        // Tick with nothing expired is a no-op and keeps the revision stable.
        state = center.tick(nowMillis = 100L)
        assertEquals(1L, state.revision)
        assertEquals(20L, state.updatedAtMillis)

        now = 110L
        assertTrue(center.snooze("n1", 1_000L, nowMillis = now))
        // snooze returns Boolean; inspect the published state.
        val afterSnooze = center.state.value
        assertEquals(2L, afterSnooze.revision)
        assertEquals(110L, afterSnooze.updatedAtMillis)
        assertEquals(1_110L, afterSnooze.notifications.single().snoozedUntilMs)
        assertEquals(2, emissions.size)
        assertEquals(afterSnooze, center.state.value)
    }

    @Test
    fun stateSnapshot_roundTripsThroughJson() {
        val center = SpatialNotificationCenter(
            clock = { 1_000L },
            mode = AuraMode.IMAX_CINEMA,
            policy = DndShieldPolicy(vipPackages = setOf("com.whatsapp"), vipContacts = setOf("Mom")),
        )
        val state = center.post(
            notification(id = "n1", priority = NotificationPriority.CRITICAL, actionDeepLink = "bloodaura://chat/1"),
            nowMillis = 1_000L,
        )
        val json = Json.encodeToString(NotificationCenterState.serializer(), state)
        val decoded = Json.decodeFromString(NotificationCenterState.serializer(), json)
        assertEquals(state, decoded)
        assertEquals(1, decoded.edgeGlows.size)
        assertEquals("bloodaura://chat/1", decoded.notifications.single().actionDeepLink)
        assertEquals(setOf("com.whatsapp"), decoded.shieldPolicy.vipPackages)
        assertEquals(setOf("mom"), decoded.shieldPolicy.vipContacts)
    }
}
