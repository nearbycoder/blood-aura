package com.bloodaura.workspace.hardening

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.workspace.devtools.ApiAssertion
import com.bloodaura.workspace.devtools.ApiCollection
import com.bloodaura.workspace.devtools.ApiEnvironment
import com.bloodaura.workspace.devtools.ApiHttpExecutor
import com.bloodaura.workspace.devtools.ApiRedactor
import com.bloodaura.workspace.devtools.ApiRequestSpec
import com.bloodaura.workspace.devtools.ApiResponse
import com.bloodaura.workspace.devtools.CurlCodec
import com.bloodaura.workspace.devtools.EnvironmentInterpolator
import com.bloodaura.workspace.devtools.HttpVerb
import com.bloodaura.workspace.devtools.RequestInterpolator
import com.bloodaura.workspace.devtools.ResponseTiming
import com.bloodaura.workspace.devtools.SpatialApiWorkbench
import com.bloodaura.workspace.notifications.NotificationPriority
import com.bloodaura.workspace.notifications.SpatialNotification
import com.bloodaura.workspace.notifications.SpatialNotificationCenter
import com.bloodaura.workspace.physics.FlickGesture
import com.bloodaura.workspace.physics.SpatialWindowPhysicsConfig
import com.bloodaura.workspace.physics.SpatialWindowPhysicsEngine
import com.bloodaura.workspace.physics.WindowPhysicsBody
import com.bloodaura.workspace.productivity.CaptureItem
import com.bloodaura.workspace.productivity.CaptureKind
import com.bloodaura.workspace.productivity.CaptureRestoreResult
import com.bloodaura.workspace.productivity.KanbanBoardState
import com.bloodaura.workspace.productivity.KanbanPriority
import com.bloodaura.workspace.productivity.SpatialKanbanEngine
import com.bloodaura.workspace.productivity.SpatialQuickCaptureInbox
import com.bloodaura.workspace.smarthome.ConfirmationChannel
import com.bloodaura.workspace.smarthome.HomeAssistantCodec
import com.bloodaura.workspace.smarthome.HomeAssistantConnection
import com.bloodaura.workspace.smarthome.HomeAssistantServiceCall
import com.bloodaura.workspace.smarthome.LanEndpointDeniedException
import com.bloodaura.workspace.smarthome.SmartEntityDomain
import com.bloodaura.workspace.smarthome.SmartHomeDelivery
import com.bloodaura.workspace.smarthome.SmartHomeInputSource
import com.bloodaura.workspace.smarthome.SmartHomeIntent
import com.bloodaura.workspace.smarthome.SmartHomeScene
import com.bloodaura.workspace.smarthome.SmartHomeSpatialController
import com.bloodaura.workspace.smarthome.SmartHomeTransport
import com.bloodaura.workspace.smarthome.SpatialSmartEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Wave 11 hardening: state-integrity and stress coverage across the spatial
 * workspace engines. Exercises heavy deterministic mutation loops while real
 * StateFlow collectors observe every published snapshot from background threads.
 */
class WorkspaceConcurrencyStressTest {

    // ── Shared test helpers ──────────────────────────────────────────────────

    private class RecordingSmartHomeTransport : SmartHomeTransport {
        val calls = mutableListOf<HomeAssistantServiceCall>()
        var respond: (HomeAssistantServiceCall) -> SmartHomeDelivery = {
            SmartHomeDelivery(delivered = true)
        }

        override fun send(call: HomeAssistantServiceCall): SmartHomeDelivery {
            calls += call
            return respond(call)
        }
    }

    private class RecordingApiExecutor(
        var response: (ApiRequestSpec) -> ApiResponse = {
            ApiResponse(statusCode = 200, body = """{"ok":true}""")
        },
    ) : ApiHttpExecutor {
        val requests = mutableListOf<ApiRequestSpec>()

        override suspend fun execute(request: ApiRequestSpec): ApiResponse {
            requests += request
            return response(request)
        }
    }

    private fun <T> observeStateFlow(
        flow: StateFlow<T>,
        collectors: Int = 2,
        validate: (T) -> Unit = {},
        block: () -> Unit,
    ) {
        val failure = AtomicReference<Throwable?>(null)
        val started = CountDownLatch(collectors)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val jobs = List(collectors) {
            scope.launch {
                try {
                    flow.collect { snapshot ->
                        started.countDown()
                        validate(snapshot)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        try {
            assertTrue(
                "StateFlow collectors did not receive initial state",
                started.await(2, TimeUnit.SECONDS),
            )
            block()
        } finally {
            runBlocking {
                jobs.forEach { it.cancelAndJoin() }
            }
            scope.cancel()
        }
        failure.get()?.let { error ->
            throw AssertionError("StateFlow collector failed: ${error.message}", error)
        }
    }

    private fun assertKanbanIntegrity(state: KanbanBoardState) {
        assertEquals(
            "column ids must be unique",
            state.columns.size,
            state.columns.map { it.id }.toSet().size,
        )
        assertEquals(
            "card ids must be unique",
            state.cards.size,
            state.cards.map { it.id }.toSet().size,
        )
        val cardsById = state.cards.associateBy { it.id }
        val placed = mutableSetOf<String>()
        for (column in state.columns) {
            assertEquals(
                "duplicate cardIds in column ${column.id}",
                column.cardIds.size,
                column.cardIds.toSet().size,
            )
            for (cardId in column.cardIds) {
                val card = cardsById[cardId]
                assertNotNull("column ${column.id} references missing card $cardId", card)
                assertFalse("wall card $cardId must not also live in ${column.id}", card!!.onWall)
                assertTrue("card $cardId placed in multiple columns", placed.add(cardId))
            }
        }
        for (card in state.cards) {
            if (card.onWall) {
                assertFalse("wall card ${card.id} must be detached from columns", card.id in placed)
            } else {
                assertTrue("board card ${card.id} must belong to a column", card.id in placed)
            }
        }
    }

    private fun spatialEntity(
        entityId: String,
        friendlyName: String,
        domain: SmartEntityDomain,
        roomId: String = "room",
        state: String = "unknown",
        locked: Boolean? = null,
        brightnessPct: Int? = null,
    ): SpatialSmartEntity = SpatialSmartEntity(
        entityId = entityId,
        friendlyName = friendlyName,
        domain = domain,
        roomId = roomId,
        state = state,
        locked = locked,
        brightnessPct = brightnessPct,
    )

    // ── 1. SpatialWindowPhysics ──────────────────────────────────────────────

    @Test
    fun windowPhysics_1000Step120HzStressConvergesWithoutNaNAndEnergyExplosion() {
        val config = SpatialWindowPhysicsConfig(refreshRateHz = 120)
        assertEquals(120, config.refreshRateHz)
        val engine = SpatialWindowPhysicsEngine(config)
        engine.addWindows(
            listOf(
                WindowPhysicsBody(
                    windowId = "ballistic",
                    x = 0.2f,
                    y = 0.4f,
                    z = -2.1f,
                    vx = 60_000f,
                    vy = -45_000f,
                    vz = -80_000f,
                ),
                WindowPhysicsBody(
                    windowId = "orbiter",
                    x = 1.2f,
                    y = 0.1f,
                    z = -1.8f,
                    yawDeg = 10f,
                    angularVelDeg = 12_000f,
                ),
                WindowPhysicsBody(
                    windowId = "dragged",
                    x = 0f,
                    y = 0f,
                    z = -2.1f,
                ),
                WindowPhysicsBody(
                    windowId = "sleeper",
                    x = -0.5f,
                    y = -0.2f,
                    z = -2.5f,
                    sleeping = true,
                ),
            ),
        )

        // Extreme drag positions clamp into the elastic comfort volume.
        engine.grabWindow("dragged")
        assertTrue("dragged" in engine.grabbedIds)
        val clampedNear = engine.dragWindow("dragged", x = 50f, y = -40f, z = 99f)
        assertEquals(config.nearComfortZ, clampedNear.z, 1e-4f)
        assertEquals(50f, clampedNear.x, 0f)
        assertEquals(-40f, clampedNear.y, 0f)
        assertFalse(clampedNear.sleeping)

        val clampedFar = engine.dragWindow("dragged", x = 3f, y = 2f, z = -999f)
        assertEquals(config.farComfortZ, clampedFar.z, 1e-4f)

        val draggedFlick = engine.releaseWindow(
            windowId = "dragged",
            vx = 25_000f,
            vy = 30_000f,
            vz = -20_000f,
            angularVelDeg = -9_000f,
        )
        assertEquals(FlickGesture.CLOSE, draggedFlick)

        // Release an absurd velocity / angular impulse and let drag + soft
        // boundary restitution absorb it over 1,000 fixed steps.
        engine.grabWindow("ballistic")
        engine.dragWindow("ballistic", x = 0f, y = 0f, z = -2.1f)
        val extremeFlick = engine.releaseWindow(
            windowId = "ballistic",
            vx = 500_000f,
            vy = 200_000f,
            vz = -300_000f,
            angularVelDeg = 50_000f,
        )
        assertEquals(FlickGesture.CLOSE, extremeFlick)
        assertTrue(engine.grabbedIds.isEmpty())

        val initialMaxSpeed = engine.bodies.maxOf { it.linearSpeed }
        val initialMaxAngular = engine.bodies.maxOf { it.angularSpeedDeg }
        val initialEnergy = engine.bodies.sumOf { body ->
            val linear = body.linearSpeed.toDouble()
            val angular = body.angularSpeedDeg.toDouble()
            linear * linear + angular * angular
        }
        assertTrue(initialMaxSpeed.isFinite())
        assertTrue(initialMaxAngular.isFinite())

        val speedCeiling = initialMaxSpeed * 4f + 100f
        val angularCeiling = initialMaxAngular * 2f + 100f
        repeat(1_000) { stepIndex ->
            val bodies = engine.step()
            assertEquals(4, bodies.size)
            for (body in bodies) {
                assertTrue("${body.windowId} x non-finite at $stepIndex", body.x.isFinite())
                assertTrue("${body.windowId} y non-finite at $stepIndex", body.y.isFinite())
                assertTrue("${body.windowId} z non-finite at $stepIndex", body.z.isFinite())
                assertTrue("${body.windowId} vx non-finite at $stepIndex", body.vx.isFinite())
                assertTrue("${body.windowId} vy non-finite at $stepIndex", body.vy.isFinite())
                assertTrue("${body.windowId} vz non-finite at $stepIndex", body.vz.isFinite())
                assertTrue("${body.windowId} yaw non-finite at $stepIndex", body.yawDeg.isFinite())
                assertTrue(
                    "${body.windowId} angular non-finite at $stepIndex",
                    body.angularVelDeg.isFinite(),
                )
                assertTrue(
                    "${body.windowId} z=${body.z} escaped near bound at $stepIndex",
                    body.z <= config.nearComfortZ + 1e-4f,
                )
                assertTrue(
                    "${body.windowId} z=${body.z} escaped far bound at $stepIndex",
                    body.z >= config.farComfortZ - 1e-4f,
                )
                assertTrue(
                    "${body.windowId} linear speed exploded at $stepIndex: ${body.linearSpeed}",
                    body.linearSpeed.isFinite() && body.linearSpeed <= speedCeiling,
                )
                assertTrue(
                    "${body.windowId} angular speed exploded at $stepIndex: ${body.angularSpeedDeg}",
                    body.angularSpeedDeg.isFinite() && body.angularSpeedDeg <= angularCeiling,
                )
                assertTrue(
                    "${body.windowId} yaw=${body.yawDeg} outside [-180,180) at $stepIndex",
                    body.yawDeg >= -180f && body.yawDeg < 180f,
                )
            }
        }

        val finalBodies = engine.bodies.associateBy { it.windowId }
        val sleeper = finalBodies.getValue("sleeper")
        assertTrue(sleeper.sleeping)
        assertEquals(-0.5f, sleeper.x, 0f)
        assertEquals(-0.2f, sleeper.y, 0f)
        assertEquals(-2.5f, sleeper.z, 0f)

        val finalEnergy = finalBodies.values.sumOf { body ->
            val linear = body.linearSpeed.toDouble()
            val angular = body.angularSpeedDeg.toDouble()
            linear * linear + angular * angular
        }
        assertTrue("final energy non-finite", finalEnergy.isFinite())
        assertTrue(
            "energy did not decay: initial=$initialEnergy final=$finalEnergy",
            finalEnergy < initialEnergy * 0.05 + 1.0,
        )
        assertTrue(
            "ballistic linear speed did not heavily decay: ${finalBodies.getValue("ballistic").linearSpeed}",
            finalBodies.getValue("ballistic").linearSpeed < initialMaxSpeed / 100f,
        )
        assertTrue(
            "orbiter angular speed did not heavily decay: ${finalBodies.getValue("orbiter").angularSpeedDeg}",
            finalBodies.getValue("orbiter").angularSpeedDeg < initialMaxAngular / 100f,
        )
    }

    // ── 2. SpatialNotificationCenter ─────────────────────────────────────────

    @Test
    fun notificationCenter_500BurstRespectsBoundedQueuesAndEvictionOrder() {
        val center = SpatialNotificationCenter(clock = { 10_000L })
        val priorities = NotificationPriority.entries

        observeStateFlow(
            flow = center.state,
            collectors = 2,
            validate = { snapshot ->
                assertTrue(snapshot.notifications.size <= SpatialNotificationCenter.MAX_INBOX_NOTIFICATIONS)
                assertTrue(snapshot.visibleToasts.size <= SpatialNotificationCenter.MAX_VISIBLE_TOASTS)
                assertTrue(snapshot.edgeGlows.isEmpty())
                assertTrue(snapshot.queuedSilently.isEmpty())
                assertTrue(snapshot.focusBatch.isEmpty())
                for (toast in snapshot.visibleToasts) {
                    assertFalse(toast.notification.dismissed)
                    assertTrue(toast.slotIndex in 0 until SpatialNotificationCenter.MAX_VISIBLE_TOASTS)
                    assertTrue(toast.inUpperPeripheralBand)
                }
            },
        ) {
            repeat(500) { index ->
                center.post(
                    SpatialNotification(
                        id = "n-$index",
                        packageName = "com.example.alert${index % 7}",
                        appName = "Alert ${index % 7}",
                        title = "Notification $index",
                        body = "Body $index",
                        priority = priorities[index % priorities.size],
                        timestampMs = 10_000L + index,
                    ),
                    nowMillis = 10_000L + index,
                )
            }
        }

        val state = center.current
        assertEquals(500L, state.revision)
        assertEquals(SpatialNotificationCenter.MAX_INBOX_NOTIFICATIONS, state.notifications.size)
        assertEquals(200, state.activeNotifications.size)
        assertEquals(200, state.unreadCount)
        assertEquals(
            "inbox retains newest notifications in newest-first order",
            (499 downTo 300).map { "n-$it" },
            state.notifications.map { it.id },
        )
        assertEquals(
            "all four priority tiers remain represented in the retained window",
            4,
            state.notifications.map { it.priority }.toSet().size,
        )
        assertEquals(SpatialNotificationCenter.MAX_VISIBLE_TOASTS, state.visibleToasts.size)
        assertEquals(listOf(0, 1, 2), state.visibleToasts.map { it.slotIndex })
        assertEquals(
            state.visibleToasts.size,
            state.visibleToasts.map { it.notification.id }.toSet().size,
        )
        assertTrue(state.whisperQueue.isNotEmpty())
        assertTrue(state.whisperQueue.zipWithNext().all { (a, b) -> a.priority.rank >= b.priority.rank })
    }

    @Test
    fun notificationCenter_cinemaAndFocusModesSuppressSurfacingDeterministically() {
        val priorities = NotificationPriority.entries
        val cinema = SpatialNotificationCenter(clock = { 5_000L }, mode = AuraMode.IMAX_CINEMA)
        val cinemaPosted = mutableListOf<SpatialNotification>()
        repeat(60) { index ->
            val priority = priorities[index % priorities.size]
            val notification = SpatialNotification(
                id = "cinema-$index",
                packageName = "com.example.app",
                appName = "App",
                title = "Alert $index",
                body = "Body $index",
                priority = priority,
                timestampMs = 5_000L + index,
            )
            cinemaPosted += notification
            cinema.post(notification, nowMillis = 5_000L + index)
        }
        val cinemaState = cinema.current
        assertEquals(60, cinemaState.notifications.size)
        assertTrue(cinemaState.visibleToasts.isEmpty())
        assertTrue(cinemaState.whisperQueue.isEmpty())
        assertEquals(45, cinemaState.queuedSilently.size)
        assertEquals(SpatialNotificationCenter.MAX_VISIBLE_EDGE_GLOWS, cinemaState.edgeGlows.size)
        assertTrue(cinemaState.queuedSilently.all { it.priority != NotificationPriority.CRITICAL })
        assertEquals(
            cinemaPosted
                .filter { it.priority != NotificationPriority.CRITICAL }
                .map { it.id }
                .toSet(),
            cinemaState.queuedSilently.map { it.id }.toSet(),
        )
        val postedById = cinemaPosted.associateBy { it.id }
        assertTrue(cinemaState.edgeGlows.all { glow ->
            postedById.getValue(glow.notificationId).priority == NotificationPriority.CRITICAL
        })
        assertEquals(3, cinemaState.edgeGlows.map { it.notificationId }.toSet().size)

        val focus = SpatialNotificationCenter(clock = { 6_000L }, mode = AuraMode.FOCUS_POD)
        repeat(12) { index ->
            focus.post(
                SpatialNotification(
                    id = "focus-$index",
                    packageName = "com.example.app",
                    appName = "App",
                    title = "Focus $index",
                    body = "Focus body $index",
                    priority = priorities[index % priorities.size],
                    timestampMs = 6_000L + index,
                ),
                nowMillis = 6_000L + index,
            )
        }
        val focusState = focus.current
        assertEquals(12, focusState.notifications.size)
        assertTrue(focusState.visibleToasts.isEmpty())
        assertTrue(focusState.whisperQueue.isEmpty())
        assertTrue(focusState.queuedSilently.isEmpty())
        assertTrue(focusState.edgeGlows.isEmpty())
        assertEquals(12, focusState.focusBatch.size)
        assertEquals(12, focusState.totalSuppressedCount)
    }

    @Test
    fun notificationCenter_clearAllResetsAllQueuesAndDismissesEveryNotification() {
        val center = SpatialNotificationCenter(clock = { 7_000L })
        val priorities = NotificationPriority.entries
        repeat(6) { index ->
            center.post(
                SpatialNotification(
                    id = "reset-$index",
                    packageName = "com.example.app",
                    appName = "App",
                    title = "Reset $index",
                    priority = priorities[index % priorities.size],
                    timestampMs = 7_000L + index,
                ),
                nowMillis = 7_000L + index,
            )
        }
        assertTrue(center.current.visibleToasts.isNotEmpty())
        assertTrue(center.current.whisperQueue.isNotEmpty())

        center.setMode(AuraMode.IMAX_CINEMA, nowMillis = 7_100L)
        center.post(
            SpatialNotification(
                id = "reset-cinema-critical",
                packageName = "com.example.app",
                appName = "App",
                title = "Critical",
                priority = NotificationPriority.CRITICAL,
                timestampMs = 7_101L,
            ),
            nowMillis = 7_101L,
        )
        center.post(
            SpatialNotification(
                id = "reset-cinema-normal",
                packageName = "com.example.app",
                appName = "App",
                title = "Normal",
                priority = NotificationPriority.NORMAL,
                timestampMs = 7_102L,
            ),
            nowMillis = 7_102L,
        )
        val beforeClear = center.current
        assertTrue(beforeClear.edgeGlows.isNotEmpty())
        assertTrue(beforeClear.queuedSilently.isNotEmpty())
        val revisionBefore = beforeClear.revision

        val cleared = center.clearAll(nowMillis = 8_000L)
        assertTrue(cleared.notifications.isNotEmpty())
        assertTrue(cleared.notifications.all { it.dismissed })
        assertTrue(cleared.activeNotifications.isEmpty())
        assertTrue(cleared.inbox.isEmpty())
        assertTrue(cleared.unreadNotifications.isEmpty())
        assertEquals(0, cleared.unreadCount)
        assertTrue(cleared.visibleToasts.isEmpty())
        assertTrue(cleared.queuedSilently.isEmpty())
        assertTrue(cleared.focusBatch.isEmpty())
        assertTrue(cleared.edgeGlows.isEmpty())
        assertTrue(cleared.whisperQueue.isEmpty())
        assertNull(cleared.activeWhisper)
        assertFalse(cleared.hasVisibleToasts)
        assertEquals(0, cleared.totalSuppressedCount)
        assertEquals(revisionBefore + 1, cleared.revision)
        assertEquals(8_000L, cleared.updatedAtMillis)

        val ticked = center.tick(nowMillis = 20_000L)
        assertTrue(ticked.activeNotifications.isEmpty())
        assertTrue(ticked.visibleToasts.isEmpty())
        assertTrue(ticked.whisperQueue.isEmpty())
        assertTrue(ticked.queuedSilently.isEmpty())
        assertTrue(ticked.edgeGlows.isEmpty())
        assertTrue(ticked.notifications.all { it.dismissed })
    }

    // ── 3. SpatialKanbanBoard ────────────────────────────────────────────────

    @Test
    fun kanbanBoard_50Mutations30StepUndoRedoAndJsonRoundTripPreserveSnapshotIntegrity() {
        var now = 10_000L
        var seq = 0
        val engine = SpatialKanbanEngine(
            clock = { now++ },
            cardIdGenerator = { "card-${++seq}" },
            blockOnWipExceeded = true,
        )
        val mutationResults = mutableListOf<Boolean>()
        fun mutate(ok: Boolean, label: String) {
            assertTrue("mutation #${mutationResults.size + 1} ($label) failed", ok)
            mutationResults += ok
        }

        var stateAfterTwenty: KanbanBoardState? = null

        observeStateFlow(
            flow = engine.state,
            collectors = 2,
            validate = { snapshot -> assertKanbanIntegrity(snapshot) },
        ) {
            // 1-15: add cards.
            val cardIds = (1..15).map { index ->
                val card = engine.addCard(
                    title = "Task $index",
                    columnId = SpatialKanbanEngine.BACKLOG_COLUMN_ID,
                    body = "Body $index",
                    priority = KanbanPriority.entries[(index - 1) % KanbanPriority.entries.size],
                    tags = listOf("Phase", "Topic-${index % 3}"),
                )
                mutate(card != null, "add card $index")
                card!!.id
            }
            assertEquals(15, cardIds.size)

            // 16-18: fill In Progress to its WIP limit of 3.
            listOf(0, 1, 2).forEach { index ->
                mutate(
                    engine.moveCard(cardIds[index], SpatialKanbanEngine.IN_PROGRESS_COLUMN_ID).moved,
                    "move card ${index + 1} to in-progress",
                )
            }

            // 19-20: first two Review moves, then capture the 20-mutation state.
            listOf(3, 4).forEach { index ->
                mutate(
                    engine.moveCard(cardIds[index], SpatialKanbanEngine.REVIEW_COLUMN_ID).moved,
                    "move card ${index + 1} to review",
                )
            }
            assertEquals(20, mutationResults.size)
            stateAfterTwenty = engine.state.value

            // 21-25: remaining Review + Done moves.
            listOf(5, 6, 7).forEach { index ->
                mutate(
                    engine.moveCard(cardIds[index], SpatialKanbanEngine.REVIEW_COLUMN_ID).moved,
                    "move card ${index + 1} to review",
                )
            }
            listOf(8, 9).forEach { index ->
                mutate(
                    engine.moveCard(cardIds[index], SpatialKanbanEngine.DONE_COLUMN_ID).moved,
                    "move card ${index + 1} to done",
                )
            }

            // 26-32: card updates + checklist mutations.
            mutate(
                engine.updateCard(
                    engine.state.value.cardById(cardIds[10])!!.copy(
                        body = "Updated body 11",
                        tags = listOf("#Urgent", "phase"),
                    ),
                ),
                "update card 11",
            )
            mutate(
                engine.updateCard(
                    engine.state.value.cardById(cardIds[11])!!.copy(title = "Task 12 updated"),
                ),
                "update card 12",
            )
            mutate(
                engine.updateCard(
                    engine.state.value.cardById(cardIds[12])!!.copy(priority = KanbanPriority.URGENT),
                ),
                "update card 13",
            )
            mutate(engine.addChecklistItem(cardIds[0], "Verify"), "add checklist c1")
            mutate(engine.toggleChecklistItem(cardIds[0], 0), "toggle checklist c1")
            mutate(engine.addChecklistItem(cardIds[1], "Ship"), "add checklist c2")
            mutate(engine.toggleChecklistItem(cardIds[1], 0), "toggle checklist c2")

            // 33-38: peel, move and return wall cards.
            mutate(engine.peelCardToWall(cardIds[13], 1f, 2f, 3f), "peel card 14")
            mutate(engine.moveCardOnWall(cardIds[13], 1.5f, 2.5f, 3.5f), "move wall card 14")
            mutate(
                engine.returnCardToBoard(cardIds[13], SpatialKanbanEngine.BACKLOG_COLUMN_ID).moved,
                "return card 14",
            )
            mutate(engine.peelCardToWall(cardIds[14], -1f, 0.5f, -2f), "peel card 15")
            mutate(engine.moveCardOnWall(cardIds[14], -1.5f, 0.75f, -2.5f), "move wall card 15")
            mutate(
                engine.returnCardToBoard(cardIds[14], SpatialKanbanEngine.BACKLOG_COLUMN_ID).moved,
                "return card 15",
            )

            // 39-42: column CRUD.
            val blocked = engine.addColumn("Blocked", wipLimit = 2)
            mutate(blocked != null, "add Blocked column")
            mutate(
                blocked != null && engine.updateColumn(blocked.id, title = "Blocked Lane", wipLimit = 4),
                "update Blocked column",
            )
            mutate(blocked != null && engine.removeColumn(blocked.id), "remove Blocked column")
            val archive = engine.addColumn("Archive", wipLimit = 1)
            mutate(archive != null, "add Archive column")

            // 43-50: final moves, updates, delete and late card mutation.
            mutate(
                engine.moveCard(cardIds[13], SpatialKanbanEngine.DONE_COLUMN_ID).moved,
                "move card 14 to done",
            )
            mutate(
                engine.moveCard(cardIds[14], SpatialKanbanEngine.DONE_COLUMN_ID).moved,
                "move card 15 to done",
            )
            mutate(
                engine.updateCard(
                    engine.state.value.cardById(cardIds[13])!!.copy(title = "Task 14 done"),
                ),
                "update card 14",
            )
            mutate(
                engine.updateCard(
                    engine.state.value.cardById(cardIds[14])!!.copy(title = "Task 15 done"),
                ),
                "update card 15",
            )
            mutate(engine.deleteCard(cardIds[9]), "delete card 10")
            val late = engine.addCard("Late arrival", SpatialKanbanEngine.BACKLOG_COLUMN_ID)
            mutate(late != null, "add late card")
            mutate(late != null && engine.addChecklistItem(late.id, "Verify late"), "add late checklist")
            mutate(late != null && engine.toggleChecklistItem(late.id, 0), "toggle late checklist")

            assertEquals(50, mutationResults.size)
            val snapshotBeforeUndo = engine.state.value
            assertEquals(SpatialKanbanEngine.MAX_HISTORY, snapshotBeforeUndo.undoDepth)
            assertTrue(snapshotBeforeUndo.canUndo)
            assertFalse(snapshotBeforeUndo.canRedo)
            assertKanbanIntegrity(snapshotBeforeUndo)
            val savedColumns = snapshotBeforeUndo.columns
            val savedCards = snapshotBeforeUndo.cards
            val savedClusters = snapshotBeforeUndo.lastClusters

            // Full 30-step undo cycle back to the state after mutation #20.
            repeat(SpatialKanbanEngine.MAX_HISTORY) { step ->
                assertTrue("undo ${step + 1} should succeed", engine.undo())
            }
            assertFalse("31st undo must fail", engine.undo())
            val undoneState = engine.state.value
            assertEquals(stateAfterTwenty!!.columns, undoneState.columns)
            assertEquals(stateAfterTwenty!!.cards, undoneState.cards)
            assertFalse(undoneState.canUndo)
            assertTrue(undoneState.canRedo)
            assertEquals(0, undoneState.undoDepth)
            assertEquals(SpatialKanbanEngine.MAX_HISTORY, undoneState.redoDepth)
            assertKanbanIntegrity(undoneState)

            // Full 30-step redo cycle restores the mutation #50 snapshot.
            repeat(SpatialKanbanEngine.MAX_HISTORY) { step ->
                assertTrue("redo ${step + 1} should succeed", engine.redo())
            }
            assertFalse("31st redo must fail", engine.redo())
            val redoneState = engine.state.value
            assertEquals(savedColumns, redoneState.columns)
            assertEquals(savedCards, redoneState.cards)
            assertEquals(savedClusters, redoneState.lastClusters)
            assertEquals("redo", redoneState.lastAction)
            assertTrue(redoneState.canUndo)
            assertFalse(redoneState.canRedo)
            assertEquals(SpatialKanbanEngine.MAX_HISTORY, redoneState.undoDepth)
            assertEquals(0, redoneState.redoDepth)
            assertKanbanIntegrity(redoneState)

            // JSON round-trip through constructor restore and explicit import.
            val exportedJson = engine.exportJson()
            val restored = SpatialKanbanEngine(initialJson = exportedJson)
            assertEquals(savedColumns, restored.state.value.columns)
            assertEquals(savedCards, restored.state.value.cards)
            assertEquals(savedClusters, restored.state.value.lastClusters)
            assertEquals(exportedJson, restored.exportJson())
            assertKanbanIntegrity(restored.state.value)

            val imported = SpatialKanbanEngine()
            assertTrue(imported.importJson(exportedJson))
            assertEquals(savedColumns, imported.state.value.columns)
            assertEquals(savedCards, imported.state.value.cards)
            assertEquals("importJson", imported.state.value.lastAction)
            assertFalse(imported.state.value.canUndo)
            assertFalse(imported.state.value.canRedo)
            assertKanbanIntegrity(imported.state.value)

            assertFalse(imported.importJson("{not-valid-json"))
            assertEquals(savedColumns, imported.state.value.columns)
            assertEquals(savedCards, imported.state.value.cards)
        }
    }

    // ── 4. SpatialQuickCaptureInbox ──────────────────────────────────────────

    @Test
    fun quickCaptureInbox_300MixedCapturesSearchObsidianExportAndBulkArchivePreserveIntegrity() {
        val baseMillis = 1_700_000_000_000L
        var seq = 0
        val inbox = SpatialQuickCaptureInbox(
            clock = { baseMillis },
            idGenerator = { "cap-${++seq}" },
        )
        val created = mutableListOf<CaptureItem>()

        observeStateFlow(
            flow = inbox.state,
            collectors = 2,
            validate = { snapshot ->
                assertTrue(snapshot.items.size <= 300)
                assertEquals(
                    snapshot.items.size,
                    snapshot.items.map { it.id }.toSet().size,
                )
            },
        ) {
            for (index in 0 until 300) {
                val raw = when (index % 4) {
                    0 -> if (index % 8 == 0) {
                        "Note $index plain note"
                    } else {
                        "Note $index about #topic${index % 7}"
                    }

                    1 -> "todo: Task $index #work"
                    2 -> "https://example.com/item/$index #link"
                    else -> "```kotlin\nval x = $index\n```\n#code"
                }
                val expectedKind = when (index % 4) {
                    0 -> CaptureKind.NOTE
                    1 -> CaptureKind.TASK
                    2 -> CaptureKind.LINK
                    else -> CaptureKind.CODE_SNIPPET
                }
                val item = inbox.captureQuickText(
                    raw = raw,
                    sourceApp = if (index % 2 == 0) "HUD" else "Voice",
                    spatialRoomId = "room-${index % 3}",
                    nowMillis = baseMillis + index,
                )
                assertNotNull("capture $index returned null", item)
                val captured = item!!
                assertEquals(expectedKind, captured.kind)
                assertEquals(1 + index, inbox.items.size)
                created += captured
            }
        }

        assertEquals(300, created.size)
        assertEquals(300, inbox.items.size)
        assertEquals(300, created.map { it.id }.toSet().size)
        assertEquals(75, created.count { it.kind == CaptureKind.NOTE })
        assertEquals(75, created.count { it.kind == CaptureKind.TASK })
        assertEquals(75, created.count { it.kind == CaptureKind.LINK })
        assertEquals(75, created.count { it.kind == CaptureKind.CODE_SNIPPET })
        assertEquals(
            "inbox prepends newest captures",
            created.reversed().map { it.id },
            inbox.items.map { it.id },
        )

        // Parser invariants on representative captures.
        assertEquals(emptyList<String>(), created[0].tags)
        assertEquals(listOf("work"), created[1].tags)
        assertEquals(listOf("link"), created[2].tags)
        assertEquals(listOf("code"), created[3].tags)
        assertEquals("example.com", created[2].title)
        assertTrue(created[3].body.contains("```kotlin"))

        // Search before triage/archive.
        val topic3Expected = created
            .filter { it.tags.contains("topic3") }
            .sortedByDescending { it.createdAtMs }
        val topic3Results = inbox.search(query = "topic3")
        assertTrue(topic3Results.isNotEmpty())
        assertEquals(topic3Expected.map { it.id }, topic3Results.map { it.id })
        assertTrue(topic3Results.all { it.kind == CaptureKind.NOTE && !it.archived })
        assertEquals(75, inbox.search(query = "task #work", kind = CaptureKind.TASK).size)
        assertEquals(75, inbox.search(query = "example.com", kind = CaptureKind.LINK).size)
        assertEquals(75, inbox.search(tag = "code").size)
        assertEquals(75, inbox.search(query = "todo", includeArchived = true).size)

        // Pinning changes search ordering without corrupting the item list.
        val oldestNote = created[0]
        assertTrue(inbox.pin(oldestNote.id))
        val noteResults = inbox.search(query = "note")
        assertEquals(oldestNote.id, noteResults.first().id)
        assertTrue(noteResults.first().pinned)
        assertTrue(inbox.unpin(oldestNote.id))
        assertEquals(300, inbox.items.size)

        // Complete a known subset of tasks, then bulk archive them.
        val tasks = created.filter { it.kind == CaptureKind.TASK }
        assertEquals(75, tasks.size)
        val tasksToComplete = tasks.filterIndexed { index, _ -> index % 2 == 0 }
        assertEquals(38, tasksToComplete.size)
        tasksToComplete.forEach { task -> assertTrue(inbox.completeTask(task.id)) }
        assertFalse(inbox.completeTask(oldestNote.id))
        assertEquals(37, inbox.state.value.openTaskCount)
        assertEquals(38, inbox.state.value.completedTaskCount)

        assertEquals(38, inbox.bulkArchiveCompletedTasks())
        assertEquals(0, inbox.bulkArchiveCompletedTasks())
        val archivedState = inbox.state.value
        assertEquals(300, archivedState.items.size)
        assertEquals(38, archivedState.archivedCount)
        assertEquals(262, archivedState.activeCount)
        assertEquals(37, archivedState.openTaskCount)
        assertEquals(0, archivedState.completedTaskCount)
        assertTrue(archivedState.archivedItems.all { it.kind == CaptureKind.TASK && it.completed })
        assertEquals(300, archivedState.items.map { it.id }.toSet().size)

        // Search respects archive visibility after bulk archive.
        val activeTasks = inbox.search(kind = CaptureKind.TASK)
        assertEquals(37, activeTasks.size)
        assertTrue(activeTasks.all { !it.archived && !it.completed })
        assertEquals(75, inbox.search(kind = CaptureKind.TASK, includeArchived = true).size)
        assertEquals(37, inbox.search(tag = "work").size)
        assertEquals(75, inbox.search(tag = "work", includeArchived = true).size)
        assertEquals(75, inbox.search(query = "example.com", kind = CaptureKind.LINK).size)

        // Obsidian Markdown export preserves frontmatter, tags, metadata and body.
        val plainNoteMd = inbox.exportObsidianMarkdown(created[0])
        assertTrue(plainNoteMd.startsWith("---\n"))
        assertTrue(plainNoteMd.contains("tags: []"))
        assertTrue(plainNoteMd.contains("created: 2023-11-14T22:13:20Z"))
        assertTrue(plainNoteMd.contains("source: HUD"))
        assertTrue(plainNoteMd.contains("room: room-0"))
        assertTrue(plainNoteMd.contains("# Note 0 plain note"))
        assertTrue(plainNoteMd.contains("Note 0 plain note"))
        assertEquals(plainNoteMd, inbox.exportObsidianMarkdown(created[0].id))
        assertNull(inbox.exportObsidianMarkdown("missing-id"))

        val archivedTaskMd = inbox.exportObsidianMarkdown(created[1])
        assertTrue(archivedTaskMd.contains("tags:\n  - work"))
        assertTrue(archivedTaskMd.contains("source: Voice"))
        assertTrue(archivedTaskMd.contains("room: room-1"))
        assertTrue(archivedTaskMd.contains("# Task 1"))
        assertTrue(archivedTaskMd.contains("todo: Task 1 #work"))

        val linkMd = inbox.exportObsidianMarkdown(created[2])
        assertTrue(linkMd.contains("tags:\n  - link"))
        assertTrue(linkMd.contains("# example.com"))
        assertTrue(linkMd.contains("https://example.com/item/2 #link"))

        val codeMd = inbox.exportObsidianMarkdown(created[3])
        assertTrue(codeMd.contains("tags:\n  - code"))
        assertTrue(codeMd.contains("# val x = 3"))
        assertTrue(codeMd.contains("```kotlin"))

        // Backup/restore round-trip retains all 300 items, flags and order.
        val backupJson = inbox.exportBackupJson(includeArchived = true)
        val restored = SpatialQuickCaptureInbox(
            clock = { baseMillis },
            idGenerator = { "restore-id" },
        )
        val restoreResult = restored.restoreBackupJson(backupJson)
        assertTrue(restoreResult is CaptureRestoreResult.Success)
        val restoredSuccess = restoreResult as CaptureRestoreResult.Success
        assertEquals(300, restoredSuccess.restored)
        assertEquals(300, restoredSuccess.totalItems)
        assertEquals(inbox.state.value.items, restored.state.value.items)
    }

    // ── 5. SmartHomeSpatialController ────────────────────────────────────────

    @Test
    fun smartHome_locksRequireExplicitConfirmationAndScenesNeverTouchLocks() {
        val transport = RecordingSmartHomeTransport()
        var clock = 1_000L
        var confirmSeq = 0
        val controller = SmartHomeSpatialController(
            initialEntities = listOf(
                spatialEntity(
                    entityId = "lock.front_door",
                    friendlyName = "Front Door",
                    domain = SmartEntityDomain.LOCK,
                    roomId = "entry",
                    state = "locked",
                    locked = true,
                ),
                spatialEntity(
                    entityId = "light.hall",
                    friendlyName = "Hall Light",
                    domain = SmartEntityDomain.LIGHT,
                    roomId = "entry",
                    state = "off",
                    brightnessPct = 0,
                ),
            ),
            transport = transport,
            clock = { clock++ },
            idGenerator = { "confirm-${++confirmSeq}" },
        )

        observeStateFlow(
            flow = controller.state,
            collectors = 2,
            validate = { snapshot ->
                assertEquals(
                    snapshot.entities.size,
                    snapshot.entities.map { it.entityId }.toSet().size,
                )
                assertEquals(
                    snapshot.pendingConfirmation != null,
                    snapshot.hasPendingConfirmation,
                )
            },
        ) {
            // Unconfirmed lock/unlock must only stage a pending confirmation.
            val staged = controller.setLock("lock.front_door", locked = false, confirmed = false)
            assertFalse(staged.success)
            assertTrue(staged.confirmationRequired)
            assertTrue(transport.calls.none { it.domain == "lock" })
            val pending = controller.state.value.pendingConfirmation
            assertNotNull(pending)
            val pendingAction = pending!!
            assertEquals(listOf("lock.front_door"), pendingAction.entityIds)
            assertFalse(pendingAction.locked)
            assertEquals(SmartHomeInputSource.API, pendingAction.source)
            assertTrue(controller.state.value.hasPendingConfirmation)
            assertTrue(
                "unexpected prompt: ${staged.message}",
                staged.message.contains("Confirm: Unlock Front Door?"),
            )
            val unchanged = controller.state.value.entityById("lock.front_door")!!
            assertEquals(true, unchanged.locked)
            assertEquals("locked", unchanged.state)

            // Wrong confirmation id is rejected and leaves state untouched.
            val wrongConfirmation = controller.confirmPendingAction(confirmationId = "wrong-id")
            assertFalse(wrongConfirmation.success)
            assertTrue(transport.calls.isEmpty())
            assertEquals(pendingAction.id, controller.state.value.pendingConfirmation?.id)

            // Cancel clears the pending action and still dispatches nothing.
            assertTrue(controller.cancelPendingAction(pendingAction.id))
            assertNull(controller.state.value.pendingConfirmation)
            val afterCancel = controller.confirmPendingAction(pendingAction.id)
            assertFalse(afterCancel.success)
            assertTrue(transport.calls.isEmpty())
            assertEquals("locked", controller.state.value.entityById("lock.front_door")!!.state)

            // Re-stage and explicitly confirm via gaze pinch.
            val stagedAgain = controller.unlockEntity("lock.front_door", confirmed = false)
            assertTrue(stagedAgain.confirmationRequired)
            val pendingAgain = stagedAgain.pendingConfirmation
            assertNotNull(pendingAgain)
            val pendingAgainAction = pendingAgain!!
            val confirmed = controller.confirmPendingAction(
                confirmationId = pendingAgainAction.id,
                channel = ConfirmationChannel.GAZE_PINCH,
            )
            assertTrue(confirmed.success)
            assertEquals(1, transport.calls.size)
            val call = transport.calls.single()
            assertEquals("lock", call.domain)
            assertEquals("unlock", call.service)
            assertEquals("lock.front_door", call.entityId)
            assertNull(controller.state.value.pendingConfirmation)
            val unlocked = controller.state.value.entityById("lock.front_door")!!
            assertEquals(false, unlocked.locked)
            assertEquals("unlocked", unlocked.state)
            assertEquals(1, controller.state.value.totalCalls)
            assertEquals(0, controller.state.value.failedCalls)
            assertTrue(confirmed.message.contains("confirmed via gaze pinch"))

            // Room scenes must never send lock service calls or mutate lock state.
            transport.calls.clear()
            controller.registerEntities(
                listOf(
                    spatialEntity(
                        entityId = "light.entry",
                        friendlyName = "Entry Light",
                        domain = SmartEntityDomain.LIGHT,
                        roomId = "entry",
                        state = "on",
                        brightnessPct = 80,
                    ),
                ),
            )
            val sceneResult = controller.activateScene(SmartHomeScene.SLEEP)
            assertTrue(sceneResult.success)
            assertTrue(transport.calls.none { it.domain == "lock" })
            assertEquals("unlocked", controller.state.value.entityById("lock.front_door")!!.state)
        }
    }

    @Test
    fun smartHome_voiceUnlockStagesThenRequiresSecondExplicitVoiceConfirmation() {
        val transport = RecordingSmartHomeTransport()
        val controller = SmartHomeSpatialController(
            initialEntities = listOf(
                spatialEntity(
                    entityId = "lock.front_door",
                    friendlyName = "Front Door",
                    domain = SmartEntityDomain.LOCK,
                    roomId = "entry",
                    state = "locked",
                    locked = true,
                ),
            ),
            transport = transport,
            clock = { 2_000L },
            idGenerator = { "voice-confirm-1" },
        )

        val intent = controller.resolveVoiceIntent("unlock front door")
        assertTrue("unexpected intent: $intent", intent is SmartHomeIntent.SetLockState)
        val lockIntent = intent as SmartHomeIntent.SetLockState
        assertEquals(listOf("lock.front_door"), lockIntent.entityIds)
        assertFalse(lockIntent.locked)

        val staged = controller.handleVoiceCommand("unlock front door", confirmed = false)
        assertFalse(staged.success)
        assertTrue(staged.confirmationRequired)
        assertTrue(transport.calls.isEmpty())
        assertNotNull(controller.state.value.pendingConfirmation)
        assertEquals("locked", controller.state.value.entityById("lock.front_door")!!.state)

        assertEquals(SmartHomeIntent.ConfirmPending, controller.resolveVoiceIntent("confirm"))
        val confirmed = controller.handleVoiceCommand("confirm")
        assertTrue(confirmed.success)
        assertEquals(1, transport.calls.size)
        assertEquals("unlock", transport.calls.single().service)
        assertEquals("lock.front_door", transport.calls.single().entityId)
        val unlocked = controller.state.value.entityById("lock.front_door")!!
        assertEquals(false, unlocked.locked)
        assertEquals("unlocked", unlocked.state)
        assertNull(controller.state.value.pendingConfirmation)
    }

    @Test
    fun homeAssistant_lanGuardRejectsPublicEndpointsAndCredentials() {
        val blocked = listOf(
            "http://8.8.8.8:8123",
            "http://1.1.1.1",
            "https://example.com",
            "http://203.0.113.10:8123",
            "http://172.32.0.1:8123",
            "http://192.169.0.5:8123",
            "http://169.254.169.254/latest/meta-data",
            "http://[2001:db8::1]:8123",
            "http://user:super-secret-pass@192.168.1.10:8123",
            "http://192.168.1.10:8123/?access_token=demo-token",
            "http://192.168.1.10:8123/#frag",
            "ftp://192.168.1.10:8123",
            "http://192.168.1.10:99999",
            "   ",
        )
        for (url in blocked) {
            val validation = HomeAssistantCodec.validateEndpoint(url)
            assertFalse("expected rejection for '$url' but got ${validation.reason}", validation.allowed)
            assertFalse(HomeAssistantCodec.isLanEndpoint(url))
            val thrown = runCatching { HomeAssistantCodec.requireLanEndpoint(url) }.exceptionOrNull()
            assertTrue(
                "expected LanEndpointDeniedException for '$url' but got $thrown",
                thrown is LanEndpointDeniedException,
            )
            val denied = thrown as LanEndpointDeniedException
            assertFalse(denied.validation.allowed)
            assertFalse(
                "denial message leaked embedded credentials",
                denied.message.orEmpty().contains("super-secret-pass"),
            )
        }

        val allowed = linkedMapOf(
            "http://192.168.1.20:8123" to "http://192.168.1.20:8123",
            "http://10.0.0.5:8123/" to "http://10.0.0.5:8123",
            "http://172.16.4.2:8123" to "http://172.16.4.2:8123",
            "http://127.0.0.1:8123" to "http://127.0.0.1:8123",
            "http://localhost:8123" to "http://localhost:8123",
            "HTTP://HomeAssistant.LOCAL:8123/" to "http://homeassistant.local:8123",
            "http://ha.lan:8123" to "http://ha.lan:8123",
            "http://ha.home.arpa:8123" to "http://ha.home.arpa:8123",
            "http://[::1]:8123" to "http://[::1]:8123",
            "http://[fd12:3456::1]:8123" to "http://[fd12:3456::1]:8123",
        )
        for ((url, expectedNormalized) in allowed) {
            val validation = HomeAssistantCodec.validateEndpoint(url)
            assertTrue("expected LAN allow for '$url': ${validation.reason}", validation.allowed)
            assertEquals(expectedNormalized, validation.normalizedBaseUrl)
            assertEquals(expectedNormalized, HomeAssistantCodec.requireLanEndpoint(url))
            assertTrue(HomeAssistantCodec.isLanEndpoint(url))
        }

        val publicConnection = HomeAssistantConnection(
            endpointUrl = "https://example.com",
            accessToken = "connection-demo-token",
        )
        assertFalse(publicConnection.validate().allowed)
        assertTrue(
            runCatching { publicConnection.statesUrl() }.exceptionOrNull() is LanEndpointDeniedException,
        )
        assertTrue(
            runCatching { publicConnection.webSocketUrl() }.exceptionOrNull() is LanEndpointDeniedException,
        )

        val lanConnection = HomeAssistantConnection(
            endpointUrl = "http://192.168.1.20:8123/",
            accessToken = "connection-demo-token",
        )
        assertEquals("http://192.168.1.20:8123/api/states", lanConnection.statesUrl())
        assertEquals(
            "http://192.168.1.20:8123/api/services/light/turn_on",
            lanConnection.serviceUrl("Light", "TURN_ON"),
        )
        assertEquals("ws://192.168.1.20:8123/api/websocket", lanConnection.webSocketUrl())
    }

    @Test
    fun homeAssistant_tokenRedactionNeverLeaksBearerCredentialsInLogsOrErrors() {
        val secret = "demo-access-token-42"
        assertEquals("", HomeAssistantCodec.redactToken(null))
        assertEquals("", HomeAssistantCodec.redactToken("   "))
        assertEquals(HomeAssistantCodec.REDACTED, HomeAssistantCodec.redactToken(secret))
        assertEquals(
            "Bearer ${HomeAssistantCodec.REDACTED}",
            HomeAssistantCodec.redactAuthorizationHeader("Bearer $secret"),
        )
        assertEquals("", HomeAssistantCodec.redactAuthorizationHeader(null))

        val rawLog = "Authorization: Bearer $secret\nGET http://192.168.1.20:8123/api/states?access_token=$secret"
        val redactedLog = HomeAssistantCodec.redactSensitive(rawLog, secret)
        assertFalse(redactedLog.contains(secret))
        assertTrue(redactedLog.contains("Bearer ${HomeAssistantCodec.REDACTED}"))
        assertTrue(redactedLog.contains("access_token=${HomeAssistantCodec.REDACTED}"))

        val genericRedacted = HomeAssistantCodec.redactSensitive(
            "upstream echoed Bearer another-token-value and access_token=query-token-value",
        )
        assertFalse(genericRedacted.contains("another-token-value"))
        assertFalse(genericRedacted.contains("query-token-value"))
        assertTrue(genericRedacted.contains("Bearer ${HomeAssistantCodec.REDACTED}"))
        assertTrue(genericRedacted.contains("access_token=${HomeAssistantCodec.REDACTED}"))

        val connection = HomeAssistantConnection(
            endpointUrl = "http://192.168.1.20:8123",
            accessToken = secret,
        )
        val connectionText = connection.toString()
        assertFalse("connection toString leaked token", connectionText.contains(secret))
        assertTrue(connectionText.contains("accessToken=${HomeAssistantCodec.REDACTED}"))
        assertTrue(connection.hasToken)

        // Transport failures surfacing credentials must be redacted in both
        // the returned result and the observable log message.
        val transport = RecordingSmartHomeTransport().apply {
            respond = {
                SmartHomeDelivery(
                    delivered = false,
                    error = "upstream rejected Bearer $secret",
                )
            }
        }
        val controller = SmartHomeSpatialController(
            initialEntities = listOf(
                spatialEntity(
                    entityId = "light.desk",
                    friendlyName = "Desk Light",
                    domain = SmartEntityDomain.LIGHT,
                    roomId = "office",
                    state = "off",
                    brightnessPct = 0,
                ),
            ),
            transport = transport,
            clock = { 9_000L },
        )
        val result = controller.setLightBrightness("light.desk", brightnessPct = 60)
        assertFalse(result.success)
        assertFalse("result message leaked token", result.message.contains(secret))
        assertTrue(result.message.contains(HomeAssistantCodec.REDACTED))
        assertFalse(
            "state lastMessage leaked token",
            controller.state.value.lastMessage.contains(secret),
        )
        assertTrue(controller.state.value.lastMessage.contains(HomeAssistantCodec.REDACTED))
        assertEquals(1, controller.state.value.totalCalls)
        assertEquals(1, controller.state.value.failedCalls)
        assertEquals(1, transport.calls.size)
    }

    // ── 6. SpatialApiWorkbench ───────────────────────────────────────────────

    @Test
    fun apiWorkbench_environmentInterpolationLeavesUnresolvedPlaceholdersAndGuardsSend() = runTest {
        val directive = EnvironmentInterpolator.interpolate(
            template = "{{known}}/{{missing}}/{{known}}/{{ other }}",
            variables = mapOf("known" to "ok"),
        )
        assertEquals("ok/{{missing}}/ok/{{ other }}", directive.text)
        assertEquals(listOf("missing", "other"), directive.unresolved)
        assertTrue(directive.hasUnresolved)

        val variables = mapOf(
            "baseUrl" to "https://api.example.test",
            "token" to "demo-token-value",
            "limit" to "25",
            "userId" to "42",
        )
        val spec = ApiRequestSpec(
            id = "req-interp",
            name = "Interpolated request",
            method = HttpVerb.POST,
            url = "{{ baseUrl }}/users/{{userId}}/{{missingUser}}",
            headers = linkedMapOf(
                "Authorization" to "Bearer {{token}}",
                "X-Trace" to "{{missingTrace}}",
                "X-Static" to "plain",
            ),
            queryParams = linkedMapOf(
                "limit" to "{{limit}}",
                "cursor" to "{{missingCursor}}",
            ),
            body = """{"id":"{{userId}}","org":"{{missingOrg}}"}""",
        )
        val resolved = RequestInterpolator.resolve(spec, variables)
        assertEquals("https://api.example.test/users/42/{{missingUser}}", resolved.spec.url)
        assertEquals("Bearer demo-token-value", resolved.spec.headers["Authorization"])
        assertEquals("{{missingTrace}}", resolved.spec.headers["X-Trace"])
        assertEquals("plain", resolved.spec.headers["X-Static"])
        assertEquals("25", resolved.spec.queryParams["limit"])
        assertEquals("{{missingCursor}}", resolved.spec.queryParams["cursor"])
        assertEquals("""{"id":"42","org":"{{missingOrg}}"}""", resolved.spec.body)
        assertEquals(
            listOf("missingUser", "missingTrace", "missingCursor", "missingOrg"),
            resolved.unresolvedVariables,
        )
        assertTrue(resolved.hasUnresolvedVariables)
        assertEquals(
            "https://api.example.test/users/42/{{missingUser}}?limit=25&cursor={{missingCursor}}",
            resolved.fullUrl,
        )

        val executor = RecordingApiExecutor()
        val workbench = SpatialApiWorkbench(
            executor = executor,
            clock = { 10_000L },
            idGenerator = { "req-gen-1" },
            historyIdGenerator = { "hist-gen-1" },
        )
        workbench.upsertEnvironment(
            ApiEnvironment(
                id = "env-staging",
                name = "Staging",
                variables = mapOf(
                    "baseUrl" to "https://staging.lan",
                    "token" to "env-demo-token",
                    "unused" to "env-value",
                ),
            ),
        )
        workbench.setVariables(
            mapOf("token" to "workbench-demo-token", "path" to "users"),
        )
        val savedCollection = workbench.saveCollection(
            ApiCollection(
                id = "col-1",
                name = "Users",
                variables = mapOf(
                    "baseUrl" to "https://collection.example.test",
                    "path" to "from-collection",
                    "collectionOnly" to "col",
                ),
            ),
        )
        val collectionSpec = ApiRequestSpec(
            id = "req-1",
            name = "Collection request",
            method = HttpVerb.GET,
            url = "{{baseUrl}}/{{path}}/{{missing}}",
            headers = linkedMapOf(
                "Authorization" to "Bearer {{token}}",
                "X-Collection" to "{{collectionOnly}}",
            ),
            queryParams = linkedMapOf("q" to "{{missingQuery}}"),
        )
        val mergedResolved = workbench.resolve(collectionSpec, savedCollection.id)
        assertEquals("https://staging.lan/users/{{missing}}", mergedResolved.spec.url)
        assertEquals("Bearer workbench-demo-token", mergedResolved.spec.headers["Authorization"])
        assertEquals("col", mergedResolved.spec.headers["X-Collection"])
        assertEquals("{{missingQuery}}", mergedResolved.spec.queryParams["q"])
        assertEquals(listOf("missing", "missingQuery"), mergedResolved.unresolvedVariables)

        val blocked = workbench.send(collectionSpec, collectionId = savedCollection.id)
        assertFalse(blocked.passed)
        assertNull(blocked.response)
        assertTrue(
            blocked.errorMessage.orEmpty().contains("Unresolved variables: missing, missingQuery"),
        )
        assertTrue(executor.requests.isEmpty())
        assertEquals(
            listOf("missing", "missingQuery"),
            workbench.state.value.lastUnresolvedVariables,
        )
        assertNotNull(workbench.state.value.lastError)
        assertFalse(workbench.state.value.lastError!!.contains("workbench-demo-token"))
        assertFalse(workbench.state.value.lastCurl.orEmpty().contains("workbench-demo-token"))

        val okSpec = collectionSpec.copy(
            url = "{{baseUrl}}/{{path}}",
            queryParams = emptyMap(),
        )
        val ok = workbench.send(okSpec, collectionId = savedCollection.id)
        assertTrue(ok.passed)
        assertEquals(1, executor.requests.size)
        assertEquals("https://staging.lan/users", executor.requests.single().url)
        assertEquals("Bearer workbench-demo-token", executor.requests.single().headers["Authorization"])
        assertTrue(workbench.state.value.lastCurl.orEmpty().contains(ApiRedactor.REDACTED))
        assertFalse(workbench.state.value.lastCurl.orEmpty().contains("workbench-demo-token"))
        val historyEntry = workbench.state.value.history.single()
        assertEquals(ApiRedactor.REDACTED, historyEntry.headers["Authorization"])
        assertEquals("col", historyEntry.headers["X-Collection"])
        assertFalse(historyEntry.curl.contains("workbench-demo-token"))
    }

    @Test
    fun curlExport_redactsSensitiveHeadersByDefaultAndWorkbenchPreview() {
        val spec = ApiRequestSpec(
            id = "curl-secure",
            name = "Secure request",
            method = HttpVerb.POST,
            url = "https://192.168.1.20:8123/api/services/light/turn_on",
            headers = linkedMapOf(
                "Authorization" to "Bearer demo-curl-token",
                "Proxy-Authorization" to "Basic demo-proxy-cred",
                "X-Api-Key" to "demo-api-key-value",
                "Cookie" to "session=demo-cookie-value",
                "Set-Cookie" to "sid=demo-set-cookie",
                "X-Trace-Id" to "trace-visible-123",
            ),
            body = """{"entity_id":"light.desk"}""",
        )
        val redactedCurl = CurlCodec.generate(spec)
        assertEquals(redactedCurl, CurlCodec.generate(spec, redactSensitiveHeaders = true))
        for (rawSecret in listOf(
            "demo-curl-token",
            "demo-proxy-cred",
            "demo-api-key-value",
            "demo-cookie-value",
            "demo-set-cookie",
        )) {
            assertFalse("cURL export leaked $rawSecret: $redactedCurl", redactedCurl.contains(rawSecret))
        }
        assertTrue(redactedCurl.contains("X-Trace-Id: trace-visible-123"))
        for (headerName in listOf(
            "Authorization",
            "Proxy-Authorization",
            "X-Api-Key",
            "Cookie",
            "Set-Cookie",
        )) {
            assertTrue(
                "$headerName was not redacted: $redactedCurl",
                redactedCurl.contains("$headerName: ${ApiRedactor.REDACTED}"),
            )
        }
        assertTrue(redactedCurl.contains("-X POST"))
        assertTrue(redactedCurl.contains("https://192.168.1.20:8123/api/services/light/turn_on"))

        val unredactedCurl = CurlCodec.generate(spec, redactSensitiveHeaders = false)
        assertTrue(unredactedCurl.contains("Bearer demo-curl-token"))
        assertTrue(unredactedCurl.contains("demo-api-key-value"))

        assertTrue(ApiRedactor.isSensitiveHeader("  AUTHORIZATION "))
        assertTrue(ApiRedactor.isSensitiveHeader("X-API-KEY"))
        assertFalse(ApiRedactor.isSensitiveHeader("X-Trace-Id"))
        val redactedSpec = ApiRedactor.redactRequest(spec)
        assertEquals(ApiRedactor.REDACTED, redactedSpec.headers["Authorization"])
        assertEquals(ApiRedactor.REDACTED, redactedSpec.headers["X-Api-Key"])
        assertEquals("trace-visible-123", redactedSpec.headers["X-Trace-Id"])

        val workbench = SpatialApiWorkbench()
        workbench.setVariables(
            mapOf("host" to "192.168.1.20", "token" to "demo-preview-token"),
        )
        val previewSpec = spec.copy(
            url = "http://{{host}}:8123/api/states",
            headers = linkedMapOf(
                "Authorization" to "Bearer {{token}}",
                "Accept" to "application/json",
            ),
        )
        val preview = workbench.previewCurl(previewSpec)
        assertFalse(preview.contains("demo-preview-token"))
        assertTrue(preview.contains("Authorization: ${ApiRedactor.REDACTED}"))
        assertTrue(preview.contains("http://192.168.1.20:8123/api/states"))
        assertTrue(preview.contains("Accept: application/json"))
        val rawPreview = workbench.previewCurl(previewSpec, redactSensitiveHeaders = false)
        assertTrue(rawPreview.contains("Bearer demo-preview-token"))
    }

    @Test
    fun apiWorkbench_concurrentStateFlowCollectorsSurviveRapidMutationWithoutExceptions() = runBlocking {
        var now = 1_000L
        var requestSeq = 0
        var historySeq = 0
        val executor = RecordingApiExecutor(
            response = { request ->
                ApiResponse(
                    statusCode = 200,
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"ok":true,"url":"${request.url}"}""",
                    timing = ResponseTiming(totalMs = 12L),
                )
            },
        )
        val workbench = SpatialApiWorkbench(
            executor = executor,
            clock = { now++ },
            idGenerator = { "req-auto-${++requestSeq}" },
            historyIdGenerator = { "hist-${++historySeq}" },
            historyLimit = 25,
        )
        val failures = AtomicReference<Throwable?>(null)
        val collectors = 4
        val started = CountDownLatch(collectors)
        val collectorScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val jobs = List(collectors) {
            collectorScope.launch {
                try {
                    workbench.state.collect { snapshot ->
                        started.countDown()
                        // Invariants that must hold for every published snapshot.
                        assertTrue(snapshot.environments.size <= 50)
                        assertTrue(snapshot.collections.size <= 50)
                        assertTrue(snapshot.history.size <= 25)
                        snapshot.activeEnvironmentId?.let { id ->
                            assertTrue(snapshot.environments.any { it.id == id })
                        }
                        snapshot.activeCollectionId?.let { id ->
                            assertTrue(snapshot.collections.any { it.id == id })
                        }
                        snapshot.lastCurl?.let { curl ->
                            assertFalse(curl.contains("demo-concurrent-token"))
                        }
                        snapshot.history.forEach { entry ->
                            assertFalse(entry.curl.contains("demo-concurrent-token"))
                            assertFalse(entry.headers["Authorization"] == "Bearer demo-concurrent-token")
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (t: Throwable) {
                    failures.compareAndSet(null, t)
                }
            }
        }
        try {
            assertTrue(
                "StateFlow collectors did not start",
                started.await(2, TimeUnit.SECONDS),
            )
            workbench.setVariables(
                mapOf(
                    "token" to "demo-concurrent-token",
                ),
            )
            val savedSpecs = mutableListOf<ApiRequestSpec>()
            for (index in 0 until 40) {
                when (index % 4) {
                    0 -> {
                        val environment = workbench.upsertEnvironment(
                            ApiEnvironment(
                                id = "env-$index",
                                name = "Env $index",
                                variables = mapOf(
                                    "baseUrl" to "https://svc-$index.example.test",
                                    "token" to "demo-concurrent-token",
                                ),
                            ),
                        )
                        workbench.selectEnvironment(environment.id)
                    }

                    1 -> {
                        val request = ApiRequestSpec(
                            id = "req-$index",
                            name = "Request $index",
                            method = if (index % 2 == 0) HttpVerb.POST else HttpVerb.GET,
                            url = "{{baseUrl}}/items/$index",
                            headers = mapOf(
                                "Authorization" to "Bearer {{token}}",
                                "X-Trace" to "trace-$index",
                            ),
                            queryParams = mapOf("page" to "$index"),
                            body = if (index % 2 == 0) """{"item":$index}""" else null,
                        )
                        val collection = workbench.saveCollection(
                            ApiCollection(
                                id = "col-$index",
                                name = "Collection $index",
                                variables = mapOf(
                                    "baseUrl" to "https://collection-$index.example.test",
                                ),
                                requests = listOf(request),
                            ),
                        )
                        workbench.selectCollection(collection.id)
                        savedSpecs += request
                    }

                    2 -> {
                        val active = workbench.state.value.activeCollection
                        val requestId = active?.requests?.firstOrNull()?.id
                        if (active != null && requestId != null) {
                            workbench.selectRequest(requestId)
                            workbench.setAssertions(
                                active.id,
                                requestId,
                                listOf(ApiAssertion.statusEquals(200)),
                            )
                        }
                    }

                    else -> {
                        val request = savedSpecs.lastOrNull()
                        if (request != null) {
                            val result = workbench.send(
                                request,
                                collectionId = workbench.state.value.activeCollectionId,
                            )
                            assertFalse(
                                result.errorMessage.orEmpty().contains("demo-concurrent-token"),
                            )
                            assertTrue(result.resolvedUrl.startsWith("https://svc-"))
                        }
                        workbench.clearHistory()
                    }
                }
            }
            // Leave one completed request in history for a final redaction check.
            val finalSpec = ApiRequestSpec(
                id = "req-final",
                name = "Final request",
                method = HttpVerb.GET,
                url = "{{baseUrl}}/health",
                headers = mapOf("Authorization" to "Bearer {{token}}"),
            )
            val finalResult = workbench.send(finalSpec, collectionId = workbench.state.value.activeCollectionId)
            assertTrue(finalResult.passed)
        } finally {
            jobs.forEach { it.cancelAndJoin() }
            collectorScope.cancel()
        }
        failures.get()?.let { error ->
            throw AssertionError("concurrent StateFlow collector failed: ${error.message}", error)
        }
        val finalState = workbench.state.value
        assertTrue(finalState.collections.isNotEmpty())
        assertTrue(finalState.environments.isNotEmpty())
        assertTrue(finalState.historyCount <= 25)
        assertEquals(1, finalState.historyCount)
        assertTrue(finalState.history.single().curl.contains(ApiRedactor.REDACTED))
        assertFalse(finalState.history.single().curl.contains("demo-concurrent-token"))
        assertFalse(finalState.lastCurl.orEmpty().contains("demo-concurrent-token"))
        assertTrue(finalState.lastCurl.orEmpty().contains(ApiRedactor.REDACTED))
    }
}
