package com.bloodaura.workspace.smarthome

import com.bloodaura.core.protocol.AuraMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SmartHomeSpatialControllerTest {

    // ── Fixtures + helpers ───────────────────────────────────────────────────

    private class RecordingTransport(
        var delivered: Boolean = true,
        var error: String? = null,
        var throwOnSend: Exception? = null,
    ) : SmartHomeTransport {
        val calls = mutableListOf<HomeAssistantServiceCall>()

        override fun send(call: HomeAssistantServiceCall): SmartHomeDelivery {
            calls += call
            throwOnSend?.let { throw it }
            return SmartHomeDelivery(delivered = delivered, error = error)
        }
    }

    private fun body(call: HomeAssistantServiceCall): JsonObject =
        Json.parseToJsonElement(call.bodyJson).jsonObject

    private fun light(
        id: String,
        name: String,
        room: String,
        brightness: Int? = 80,
        state: String = "on",
    ) = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.LIGHT,
        roomId = room,
        state = state,
        brightnessPct = brightness,
        colorTempKelvin = 3000,
        rgbHex = "#FFFFFF",
    )

    private fun climate(
        id: String,
        name: String,
        room: String,
        target: Double = 22.0,
        current: Double = 22.5,
    ) = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.CLIMATE,
        roomId = room,
        state = "heat",
        targetTempC = target,
        currentTempC = current,
    )

    private fun cover(
        id: String,
        name: String,
        room: String,
        position: Int = 100,
    ) = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.COVER_BLINDS,
        roomId = room,
        state = if (position == 0) "closed" else "open",
        coverPositionPct = position,
    )

    private fun lock(
        id: String,
        name: String,
        room: String,
        locked: Boolean = false,
    ) = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.LOCK,
        roomId = room,
        state = if (locked) "locked" else "unlocked",
        locked = locked,
    )

    private fun smartSwitch(
        id: String,
        name: String,
        room: String,
        on: Boolean = false,
    ) = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.SWITCH,
        roomId = room,
        state = if (on) "on" else "off",
    )

    private fun media(id: String, name: String, room: String, state: String = "playing") = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.MEDIA_PLAYER,
        roomId = room,
        state = state,
    )

    private fun sceneEntity(id: String, name: String, room: String = "") = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.SCENE,
        roomId = room,
        state = "unknown",
    )

    private fun sensor(id: String, name: String, room: String, state: String = "21.5") = SpatialSmartEntity(
        entityId = id,
        friendlyName = name,
        domain = SmartEntityDomain.SENSOR,
        roomId = room,
        state = state,
    )

    private fun fullHome(): List<SpatialSmartEntity> = listOf(
        light("light.living_room_ceiling", "Living Room Ceiling", "living_room"),
        light("light.living_room_ambient_strip", "Living Room Ambient Strip", "living_room", 70),
        light("light.kitchen_hue_strip", "Kitchen Hue Strip", "kitchen", 60),
        light("light.bedroom_lamp", "Bedroom Lamp", "bedroom"),
        climate("climate.living_room", "Living Room Thermostat", "living_room"),
        climate("climate.bedroom", "Bedroom Thermostat", "bedroom"),
        cover("cover.living_room_blinds", "Living Room Blinds", "living_room", 100),
        cover("cover.bedroom_blinds", "Bedroom Blinds", "bedroom", 100),
        lock("lock.front_door", "Front Door", "entry", locked = false),
        lock("lock.back_door", "Back Door", "entry", locked = true),
        smartSwitch("switch.living_room_fan", "Living Room Fan", "living_room", on = false),
        sceneEntity("scene.movie_night", "Movie Night", "living_room"),
        media("media_player.living_room_tv", "Living Room TV", "living_room", state = "playing"),
        sensor("sensor.living_room_temperature", "Living Room Temperature", "living_room", "21.5"),
    )

    // ── Serialization + domain models ────────────────────────────────────────

    @Test
    fun smartEntityDomain_serializesWithEnumNames() {
        assertEquals("\"COVER_BLINDS\"", Json.encodeToString(SmartEntityDomain.COVER_BLINDS))
        assertEquals(
            SmartEntityDomain.COVER_BLINDS,
            Json.decodeFromString<SmartEntityDomain>("\"COVER_BLINDS\""),
        )
        assertEquals("\"MEDIA_PLAYER\"", Json.encodeToString(SmartEntityDomain.MEDIA_PLAYER))
    }

    @Test
    fun smartEntityDomain_mapsEntityIdPrefixes() {
        assertEquals(SmartEntityDomain.LIGHT, SmartEntityDomain.fromEntityId("light.kitchen"))
        assertEquals(SmartEntityDomain.CLIMATE, SmartEntityDomain.fromEntityId("climate.living_room"))
        assertEquals(SmartEntityDomain.COVER_BLINDS, SmartEntityDomain.fromEntityId("cover.blinds"))
        assertEquals(SmartEntityDomain.LOCK, SmartEntityDomain.fromEntityId("lock.front_door"))
        assertEquals(SmartEntityDomain.SWITCH, SmartEntityDomain.fromEntityId("switch.fan"))
        assertEquals(SmartEntityDomain.MEDIA_PLAYER, SmartEntityDomain.fromEntityId("media_player.tv"))
        assertEquals(SmartEntityDomain.SCENE, SmartEntityDomain.fromEntityId("scene.movie"))
        assertEquals(SmartEntityDomain.SENSOR, SmartEntityDomain.fromEntityId("sensor.temp"))
        assertEquals(SmartEntityDomain.SENSOR, SmartEntityDomain.fromEntityId("binary_sensor.motion"))
        assertNull(SmartEntityDomain.fromEntityId("vacuum.robot"))
        assertNull(SmartEntityDomain.fromEntityId("no_dot_here"))
    }

    @Test
    fun spatialSmartEntity_roundTripsJsonWithAllFields() {
        val entity = SpatialSmartEntity(
            entityId = "light.living_room_ambient",
            friendlyName = "Ambient Strip",
            domain = SmartEntityDomain.LIGHT,
            roomId = "living_room",
            state = "on",
            brightnessPct = 30,
            colorTempKelvin = 2700,
            rgbHex = "#DC143C",
            targetTempC = 21.5,
            currentTempC = 22.0,
            coverPositionPct = 42,
            locked = false,
            anchorX = 1.25f,
            anchorY = 1.4f,
            anchorZ = -2.5f,
            pinnedToRoom = true,
        )
        val encoded = Json.encodeToString(entity)
        val decoded = Json.decodeFromString<SpatialSmartEntity>(encoded)
        assertEquals(entity, decoded)
    }

    @Test
    fun spatialSmartEntity_wallAnchorPinsEntity() {
        val entity = light("light.lamp", "Lamp", "living_room")
        val pinned = entity.withWallAnchor(1f, 2f, -3f, "den")
        assertTrue(pinned.pinnedToRoom)
        assertEquals("den", pinned.roomId)
        assertEquals(1f, pinned.anchorX, 0.0001f)
        assertEquals(2f, pinned.anchorY, 0.0001f)
        assertEquals(-3f, pinned.anchorZ, 0.0001f)
        assertFalse(entity.pinnedToRoom)
    }

    // ── HomeAssistantCodec: state parsing ────────────────────────────────────

    @Test
    fun parseStates_parsesFullPayloadAcrossAllDomains() {
        val payload = """
            [
              {"entity_id":"light.living_room","state":"on","attributes":{
                "friendly_name":"Living Room Lamp","brightness":128,
                "color_temp_kelvin":2700,"rgb_color":[220,20,60],"room":"living_room"}},
              {"entity_id":"climate.living_room","state":"heat","attributes":{
                "friendly_name":"Thermostat","temperature":70,"current_temperature":68,
                "temperature_unit":"°F","area":"living_room"}},
              {"entity_id":"cover.bedroom","state":"open","attributes":{
                "friendly_name":"Bedroom Blinds","current_position":65}},
              {"entity_id":"lock.front_door","state":"locked","attributes":{
                "friendly_name":"Front Door"}},
              {"entity_id":"scene.movie","state":"unknown","attributes":{
                "friendly_name":"Movie Night"}},
              {"entity_id":"switch.fan","state":"off","attributes":{
                "friendly_name":"Fan"}},
              {"entity_id":"media_player.tv","state":"playing","attributes":{
                "friendly_name":"TV"}},
              {"entity_id":"sensor.temp","state":"21.5","attributes":{
                "unit_of_measurement":"°C"}},
              {"entity_id":"vacuum.robot","state":"docked","attributes":{}},
              {"state":"on","attributes":{}}
            ]
        """.trimIndent()
        val entities = HomeAssistantCodec.parseStates(payload)
        assertEquals(8, entities.size)

        val lamp = entities.first { it.entityId == "light.living_room" }
        assertEquals("Living Room Lamp", lamp.friendlyName)
        assertEquals(SmartEntityDomain.LIGHT, lamp.domain)
        assertEquals("living_room", lamp.roomId)
        assertEquals("on", lamp.state)
        assertEquals(50, lamp.brightnessPct)
        assertEquals(2700, lamp.colorTempKelvin)
        assertEquals("#DC143C", lamp.rgbHex)

        val thermostat = entities.first { it.entityId == "climate.living_room" }
        assertEquals(21.11, thermostat.targetTempC!!, 0.02)
        assertEquals(20.0, thermostat.currentTempC!!, 0.02)
        assertEquals("living_room", thermostat.roomId)

        val blinds = entities.first { it.entityId == "cover.bedroom" }
        assertEquals(65, blinds.coverPositionPct)
        assertEquals("Bedroom Blinds", blinds.friendlyName)

        val doorLock = entities.first { it.entityId == "lock.front_door" }
        assertTrue(doorLock.locked!!)
        assertEquals("locked", doorLock.state)

        assertTrue(entities.any { it.domain == SmartEntityDomain.SCENE })
        assertTrue(entities.any { it.domain == SmartEntityDomain.SWITCH })
        assertTrue(entities.any { it.domain == SmartEntityDomain.MEDIA_PLAYER })
        val temperature = entities.first { it.domain == SmartEntityDomain.SENSOR }
        assertEquals("21.5", temperature.state)
    }

    @Test
    fun parseStates_derivesLightDefaultsWhenAttributesMissing() {
        val payload = """
            [
              {"entity_id":"light.off_light","state":"off","attributes":{}},
              {"entity_id":"light.on_light","state":"on","attributes":{}}
            ]
        """.trimIndent()
        val entities = HomeAssistantCodec.parseStates(payload)
        assertEquals(0, entities.first { it.entityId == "light.off_light" }.brightnessPct)
        assertEquals(100, entities.first { it.entityId == "light.on_light" }.brightnessPct)
        assertEquals("light.on_light", entities.first { it.entityId == "light.on_light" }.friendlyName)
    }

    @Test
    fun parseStates_convertsMiredColorTempToKelvin() {
        val payload = """[{"entity_id":"light.warm","state":"on","attributes":{"color_temp":250}}]"""
        val entity = HomeAssistantCodec.parseStates(payload).single()
        assertEquals(4000, entity.colorTempKelvin)
    }

    @Test
    fun parseStates_parsesHexColorFallbackAttribute() {
        val payload = """[{"entity_id":"light.hue","state":"on","attributes":{"rgb_hex":"#0f0"}}]"""
        val entity = HomeAssistantCodec.parseStates(payload).single()
        assertEquals("#00FF00", entity.rgbHex)
    }

    @Test
    fun parseStates_clampsOutOfRangeCoverPosition() {
        val payload = """
            [
              {"entity_id":"cover.a","state":"open","attributes":{"current_position":150}},
              {"entity_id":"cover.b","state":"open","attributes":{"current_position":-10}}
            ]
        """.trimIndent()
        val entities = HomeAssistantCodec.parseStates(payload)
        assertEquals(100, entities.first { it.entityId == "cover.a" }.coverPositionPct)
        assertEquals(0, entities.first { it.entityId == "cover.b" }.coverPositionPct)
    }

    @Test
    fun parseStates_handlesEmptyArray() {
        assertTrue(HomeAssistantCodec.parseStates("[]").isEmpty())
    }

    @Test
    fun parseStates_rejectsMalformedOrNonArrayPayload() {
        var threw = false
        try {
            HomeAssistantCodec.parseStates("{\"entity_id\":\"light.x\"}")
        } catch (e: SmartHomeCodecException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            HomeAssistantCodec.parseStates("not-json")
        } catch (e: SmartHomeCodecException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            HomeAssistantCodec.parseStates("   ")
        } catch (e: SmartHomeCodecException) {
            threw = true
        }
        assertTrue(threw)
    }

    // ── HomeAssistantCodec: service calls ────────────────────────────────────

    @Test
    fun lightTurnOn_buildsCompleteServicePayload() {
        val call = HomeAssistantCodec.lightTurnOn(
            entityId = "light.lamp",
            brightnessPct = 50,
            colorTempKelvin = 2700,
            rgbHex = "#DC143C",
            transitionSeconds = 1.5,
        )
        assertEquals("light", call.domain)
        assertEquals("turn_on", call.service)
        assertEquals("/api/services/light/turn_on", call.path)
        val json = body(call)
        assertEquals("light.lamp", json["entity_id"]!!.jsonPrimitive.content)
        assertEquals(128, json["brightness"]!!.jsonPrimitive.int)
        assertEquals(2700, json["color_temp_kelvin"]!!.jsonPrimitive.int)
        assertEquals(listOf(220, 20, 60), json["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(1.5, json["transition"]!!.jsonPrimitive.double, 0.001)
    }

    @Test
    fun lightTurnOn_mapsBrightnessPercentToHaScale() {
        val thirty = body(HomeAssistantCodec.lightTurnOn("light.a", brightnessPct = 30))
        assertEquals(77, thirty["brightness"]!!.jsonPrimitive.int)
        val full = body(HomeAssistantCodec.lightTurnOn("light.a", brightnessPct = 100))
        assertEquals(255, full["brightness"]!!.jsonPrimitive.int)
        val clamped = body(HomeAssistantCodec.lightTurnOn("light.a", brightnessPct = 150))
        assertEquals(255, clamped["brightness"]!!.jsonPrimitive.int)
    }

    @Test
    fun lightTurnOn_rejectsInvalidRgbHex() {
        var threw = false
        try {
            HomeAssistantCodec.lightTurnOn("light.a", rgbHex = "not-a-color")
        } catch (e: SmartHomeCodecException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun lightTurnOff_buildsTurnOffCall() {
        val call = HomeAssistantCodec.lightTurnOff("light.lamp")
        assertEquals("light", call.domain)
        assertEquals("turn_off", call.service)
        assertEquals("{\"entity_id\":\"light.lamp\"}", call.bodyJson)
    }

    @Test
    fun climateSetTemperature_buildsPayloadAndClampsRange() {
        val call = HomeAssistantCodec.climateSetTemperature("climate.living", 21.5)
        assertEquals("climate", call.domain)
        assertEquals("set_temperature", call.service)
        assertEquals(21.5, body(call)["temperature"]!!.jsonPrimitive.double, 0.001)

        val hot = HomeAssistantCodec.climateSetTemperature("climate.living", 99.0)
        assertEquals(35.0, body(hot)["temperature"]!!.jsonPrimitive.double, 0.001)
        val cold = HomeAssistantCodec.climateSetTemperature("climate.living", -10.0)
        assertEquals(7.0, body(cold)["temperature"]!!.jsonPrimitive.double, 0.001)
    }

    @Test
    fun coverSetPosition_buildsPayloadAndClampsPosition() {
        val call = HomeAssistantCodec.coverSetPosition("cover.blinds", 40)
        assertEquals("cover", call.domain)
        assertEquals("set_cover_position", call.service)
        assertEquals(40, body(call)["position"]!!.jsonPrimitive.int)

        assertEquals(0, body(HomeAssistantCodec.coverSetPosition("cover.b", -5))["position"]!!.jsonPrimitive.int)
        assertEquals(100, body(HomeAssistantCodec.coverSetPosition("cover.b", 250))["position"]!!.jsonPrimitive.int)
    }

    @Test
    fun lockServices_buildLockAndUnlockCalls() {
        val lockCall = HomeAssistantCodec.lockLock("lock.front_door")
        assertEquals("lock", lockCall.domain)
        assertEquals("lock", lockCall.service)
        assertEquals("/api/services/lock/lock", lockCall.path)
        assertEquals("{\"entity_id\":\"lock.front_door\"}", lockCall.bodyJson)

        val unlockCall = HomeAssistantCodec.lockUnlock("lock.front_door")
        assertEquals("unlock", unlockCall.service)
        assertEquals("/api/services/lock/unlock", unlockCall.path)
    }

    @Test
    fun sceneTurnOn_buildsSceneCall() {
        val call = HomeAssistantCodec.sceneTurnOn("scene.movie_night")
        assertEquals("scene", call.domain)
        assertEquals("turn_on", call.service)
        assertEquals("scene.movie_night", body(call)["entity_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun switchAndMediaBuilders_useExpectedDomainsAndServices() {
        val on = HomeAssistantCodec.switchTurnOn("switch.fan")
        assertEquals("switch", on.domain)
        assertEquals("turn_on", on.service)
        val off = HomeAssistantCodec.switchTurnOff("switch.fan")
        assertEquals("turn_off", off.service)
        val media = HomeAssistantCodec.mediaPlayPause("media_player.tv")
        assertEquals("media_player", media.domain)
        assertEquals("media_play_pause", media.service)
    }

    @Test
    fun rgbHexHelpers_parseAndFormatColors() {
        assertEquals("#DC143C", HomeAssistantCodec.rgbToHex(220, 20, 60))
        assertEquals("#00FF00", HomeAssistantCodec.normalizeHex("#0f0"))
        assertEquals("#A1B2C3", HomeAssistantCodec.normalizeHex("a1b2c3"))
        assertNull(HomeAssistantCodec.normalizeHex("zzzzzz"))
        assertEquals(Triple(220, 20, 60), HomeAssistantCodec.rgbHexToRgb("#DC143C"))
        assertNull(HomeAssistantCodec.rgbHexToRgb("#12"))
    }

    @Test
    fun temperatureHelpers_convertFahrenheitAndCelsius() {
        assertEquals(0.0, HomeAssistantCodec.fahrenheitToCelsius(32.0), 0.0001)
        assertEquals(100.0, HomeAssistantCodec.fahrenheitToCelsius(212.0), 0.0001)
        assertEquals(32.0, HomeAssistantCodec.celsiusToFahrenheit(0.0), 0.0001)
    }

    // ── HomeAssistantCodec: LAN-only validation ──────────────────────────────

    @Test
    fun validateEndpoint_allowsPrivateLanAndLoopbackAddresses() {
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://192.168.1.50:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://10.0.0.12:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://172.16.4.2:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://172.31.255.254:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://127.0.0.1:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://localhost:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("https://homeassistant.local:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://homeassistant.lan:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://hass:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://[::1]:8123"))
        assertTrue(HomeAssistantCodec.isLanEndpoint("http://[fd00::1]:8123"))
    }

    @Test
    fun validateEndpoint_rejectsPublicAddresses() {
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://8.8.8.8:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://172.32.0.1:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://203.0.113.10:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("https://[2606:4700:4700::1111]:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://192.168.1.256:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://1.2.3:8123"))
    }

    @Test
    fun validateEndpoint_rejectsPublicHostnamesAndCloudMetadata() {
        assertFalse(HomeAssistantCodec.isLanEndpoint("https://example.com"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://homeassistant.example.com:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://169.254.169.254/latest/meta-data"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://metadata.google.internal"))
        // Decimal-encoded loopback must not slip through as a single-label host.
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://2130706433:8123"))
    }

    @Test
    fun validateEndpoint_rejectsUnsafeSchemesCredentialsAndQuery() {
        assertFalse(HomeAssistantCodec.isLanEndpoint("ftp://192.168.1.5"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("ws://192.168.1.5:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://user:pass@192.168.1.5:8123"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://192.168.1.5:8123?access_token=abc"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://192.168.1.5:8123#frag"))
        assertFalse(HomeAssistantCodec.isLanEndpoint("http://192.168.1.5:0"))
        assertFalse(HomeAssistantCodec.isLanEndpoint(""))
        assertFalse(HomeAssistantCodec.isLanEndpoint("not a url"))
    }

    @Test
    fun validateEndpoint_normalizesTrailingSlashAndRequiresLan() {
        val validation = HomeAssistantCodec.validateEndpoint("http://192.168.1.50:8123/")
        assertTrue(validation.allowed)
        assertEquals("http://192.168.1.50:8123", validation.normalizedBaseUrl)
        assertEquals(
            "http://192.168.1.50:8123",
            HomeAssistantCodec.requireLanEndpoint("http://192.168.1.50:8123/"),
        )
        var threw = false
        try {
            HomeAssistantCodec.requireLanEndpoint("https://example.com")
        } catch (e: LanEndpointDeniedException) {
            threw = true
            assertFalse(e.validation.allowed)
        }
        assertTrue(threw)
    }

    @Test
    fun connection_buildsLanUrlOnlyAndConvertsWebSocketScheme() {
        val http = HomeAssistantConnection("http://192.168.1.50:8123/")
        assertEquals("http://192.168.1.50:8123/api/states", http.statesUrl())
        assertEquals(
            "http://192.168.1.50:8123/api/services/light/turn_on",
            http.serviceUrl("light", "turn_on"),
        )
        assertEquals("ws://192.168.1.50:8123/api/websocket", http.webSocketUrl())

        val https = HomeAssistantConnection("https://homeassistant.local:8123")
        assertEquals("wss://homeassistant.local:8123/api/websocket", https.webSocketUrl())
    }

    @Test
    fun connection_redactsBearerTokenInToStringAndLogs() {
        val ephemeralToken = UUID.randomUUID().toString()
        val connection = HomeAssistantConnection(
            endpointUrl = "http://192.168.1.50:8123",
            accessToken = ephemeralToken,
        )
        assertTrue(connection.hasToken)
        val text = connection.toString()
        assertFalse(text.contains(ephemeralToken))
        assertTrue(text.contains(HomeAssistantCodec.REDACTED))
        assertEquals("Bearer $ephemeralToken", connection.authorizationHeader())
        assertEquals("Bearer [REDACTED]", HomeAssistantCodec.redactAuthorizationHeader(connection.authorizationHeader()))
        assertEquals("[REDACTED]", HomeAssistantCodec.redactToken(ephemeralToken))
        assertEquals("", HomeAssistantCodec.redactToken(""))

        val logLine = HomeAssistantCodec.redactSensitive(
            "Authorization: Bearer $ephemeralToken GET /api/states?access_token=$ephemeralToken",
            ephemeralToken,
        )
        assertFalse(logLine.contains(ephemeralToken))
        assertTrue(logLine.contains("Bearer [REDACTED]"))
        assertTrue(logLine.contains("access_token=[REDACTED]"))
    }

    @Test
    fun connection_rejectsNonLanUrlsWhenResolvingEndpoints() {
        val connection = HomeAssistantConnection("https://cloud.example.com", "")
        assertFalse(connection.validate().allowed)
        var threw = false
        try {
            connection.statesUrl()
        } catch (e: LanEndpointDeniedException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            connection.webSocketUrl()
        } catch (e: LanEndpointDeniedException) {
            threw = true
        }
        assertTrue(threw)
    }

    // ── Controller: entities + 6DoF wall pinning ─────────────────────────────

    @Test
    fun controller_exposesInitialEntitiesAndRooms() {
        val controller = SmartHomeSpatialController(fullHome())
        val state = controller.state.value
        assertEquals(14, state.entities.size)
        assertNotNull(state.entityById("light.living_room_ceiling"))
        assertNull(state.entityById("light.missing"))
        assertEquals(2, state.entitiesInRoom("living_room").count { it.domain == SmartEntityDomain.LIGHT })
        assertEquals(4, state.lights.size)
        assertEquals(0, state.pinnedCount)
        assertFalse(state.hasPendingConfirmation)
    }

    @Test
    fun loadFromHomeAssistant_parsesStatesAndPreservesWallAnchors() {
        val controller = SmartHomeSpatialController()
        controller.registerEntities(fullHome())
        val pinned = controller.pinEntityToWall(
            "light.living_room_ambient_strip", 1.1f, 1.6f, -2.2f, "living_room",
        )
        assertNotNull(pinned)

        val payload = """
            [
              {"entity_id":"light.living_room_ambient_strip","state":"on","attributes":{
                "friendly_name":"Ambient Strip","brightness":51,"room":"living_room"}},
              {"entity_id":"climate.living_room","state":"cool","attributes":{
                "friendly_name":"Thermostat","temperature":20.5}}
            ]
        """.trimIndent()
        val loaded = controller.loadFromHomeAssistant(payload)
        assertEquals(2, loaded.size)
        val loadedStrip = loaded.first { it.entityId == "light.living_room_ambient_strip" }
        assertTrue(loadedStrip.pinnedToRoom)
        assertEquals(1.1f, loadedStrip.anchorX, 0.0001f)
        assertEquals(1.6f, loadedStrip.anchorY, 0.0001f)
        assertEquals(-2.2f, loadedStrip.anchorZ, 0.0001f)
        assertEquals(20, loadedStrip.brightnessPct)
        assertEquals(2, controller.state.value.entities.size)
        assertEquals(20.5, controller.state.value.entityById("climate.living_room")!!.targetTempC!!, 0.001)
    }

    @Test
    fun pinEntityToWall_updates6DofAnchorAndUnpins() {
        val controller = SmartHomeSpatialController(fullHome())
        val pinned = controller.pinEntityToWall("light.living_room_ceiling", 1.2f, 1.5f, -2.0f)
        assertNotNull(pinned)
        assertTrue(pinned!!.pinnedToRoom)
        assertEquals(1.2f, pinned.anchorX, 0.0001f)
        assertEquals(1.5f, pinned.anchorY, 0.0001f)
        assertEquals(-2.0f, pinned.anchorZ, 0.0001f)
        assertEquals(1, controller.state.value.pinnedEntities().size)
        assertEquals(1, controller.state.value.pinnedEntitiesInRoom("living_room").size)

        assertNull(controller.pinEntityToWall("light.unknown", 0f, 0f, 0f))
        assertTrue(controller.unpinEntity("light.living_room_ceiling"))
        assertFalse(controller.state.value.entityById("light.living_room_ceiling")!!.pinnedToRoom)
        assertFalse(controller.unpinEntity("light.unknown"))
        assertEquals(0, controller.state.value.pinnedCount)
    }

    @Test
    fun pinEntityToWall_allowsRoomOverrideAndSanitizesNonFiniteAnchors() {
        val controller = SmartHomeSpatialController(fullHome())
        val pinned = controller.pinEntityToWall(
            "light.bedroom_lamp",
            Float.NaN,
            Float.POSITIVE_INFINITY,
            -1.25f,
            "studio_wall",
        )
        assertNotNull(pinned)
        assertEquals("studio_wall", pinned!!.roomId)
        assertEquals(0f, pinned.anchorX, 0.0001f)
        assertEquals(0f, pinned.anchorY, 0.0001f)
        assertEquals(-1.25f, pinned.anchorZ, 0.0001f)
        assertEquals(1, controller.state.value.pinnedEntitiesInRoom("studio_wall").size)
        assertEquals(1, controller.unpinRoom("studio_wall"))
        assertEquals(0, controller.state.value.pinnedCount)
        assertEquals(0, controller.unpinRoom("studio_wall"))
    }

    // ── Controller: direct wall controls ─────────────────────────────────────

    @Test
    fun setLightBrightness_dispatchesTurnOnAndUpdatesState() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.setLightBrightness("light.bedroom_lamp", 30)
        assertTrue(result.success)
        assertEquals(1, transport.calls.size)
        val call = transport.calls.single()
        assertEquals("light", call.domain)
        assertEquals("turn_on", call.service)
        assertEquals(77, body(call)["brightness"]!!.jsonPrimitive.int)
        val entity = controller.state.value.entityById("light.bedroom_lamp")!!
        assertEquals("on", entity.state)
        assertEquals(30, entity.brightnessPct)
        assertEquals(1, controller.state.value.totalCalls)
        assertEquals(0, controller.state.value.failedCalls)
    }

    @Test
    fun setLightBrightness_zeroTurnsOffAndClampsHighValues() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val off = controller.setLightBrightness("light.bedroom_lamp", 0)
        assertTrue(off.success)
        assertEquals("turn_off", transport.calls.single().service)
        assertEquals("off", controller.state.value.entityById("light.bedroom_lamp")!!.state)
        assertEquals(0, controller.state.value.entityById("light.bedroom_lamp")!!.brightnessPct)

        val max = controller.setLightBrightness("light.bedroom_lamp", 250)
        assertTrue(max.success)
        assertEquals(100, controller.state.value.entityById("light.bedroom_lamp")!!.brightnessPct)
        assertEquals(255, body(transport.calls.last())["brightness"]!!.jsonPrimitive.int)
    }

    @Test
    fun setLightBrightness_appliesColorAndRejectsInvalidInputs() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.setLightBrightness(
            "light.bedroom_lamp", 40, colorTempKelvin = null, rgbHex = "#4b0082",
        )
        assertTrue(result.success)
        val json = body(transport.calls.single())
        assertEquals(listOf(75, 0, 130), json["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })
        val entity = controller.state.value.entityById("light.bedroom_lamp")!!
        assertEquals("#4B0082", entity.rgbHex)
        assertNull(entity.colorTempKelvin)

        val badHex = controller.setLightBrightness("light.bedroom_lamp", 40, rgbHex = "bogus")
        assertFalse(badHex.success)
        assertEquals(1, transport.calls.size)

        val wrongDomain = controller.setLightBrightness("cover.living_room_blinds", 40)
        assertFalse(wrongDomain.success)
        val unknown = controller.setLightBrightness("light.missing", 40)
        assertFalse(unknown.success)
        assertEquals(1, transport.calls.size)
    }

    @Test
    fun setThermostat_clampsRangeAndUpdatesTarget() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.setThermostat("climate.living_room", 70.0)
        assertTrue(result.success)
        assertEquals(35.0, controller.state.value.entityById("climate.living_room")!!.targetTempC!!, 0.001)
        assertEquals(35.0, body(transport.calls.single())["temperature"]!!.jsonPrimitive.double, 0.001)

        val low = controller.setThermostat("climate.living_room", -5.0)
        assertTrue(low.success)
        assertEquals(7.0, controller.state.value.entityById("climate.living_room")!!.targetTempC!!, 0.001)

        val wrongDomain = controller.setThermostat("light.bedroom_lamp", 20.0)
        assertFalse(wrongDomain.success)
        val nan = controller.setThermostat("climate.living_room", Double.NaN)
        assertFalse(nan.success)
        assertEquals(2, transport.calls.size)
    }

    @Test
    fun setCoverPosition_clampsAndUpdatesPosition() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.setCoverPosition("cover.living_room_blinds", 130)
        assertTrue(result.success)
        assertEquals(100, controller.state.value.entityById("cover.living_room_blinds")!!.coverPositionPct)
        assertEquals("open", controller.state.value.entityById("cover.living_room_blinds")!!.state)
        assertEquals(100, body(transport.calls.single())["position"]!!.jsonPrimitive.int)

        val closed = controller.setCoverPosition("cover.living_room_blinds", -20)
        assertTrue(closed.success)
        assertEquals(0, controller.state.value.entityById("cover.living_room_blinds")!!.coverPositionPct)
        assertEquals("closed", controller.state.value.entityById("cover.living_room_blinds")!!.state)

        val wrongDomain = controller.setCoverPosition("light.bedroom_lamp", 20)
        assertFalse(wrongDomain.success)
    }

    @Test
    fun setSwitch_togglesAndRejectsWrongDomain() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val on = controller.setSwitch("switch.living_room_fan", true)
        assertTrue(on.success)
        assertEquals("switch", transport.calls.single().domain)
        assertEquals("turn_on", transport.calls.single().service)
        assertEquals("on", controller.state.value.entityById("switch.living_room_fan")!!.state)

        val off = controller.setSwitch("switch.living_room_fan", false)
        assertTrue(off.success)
        assertEquals("turn_off", transport.calls.last().service)

        assertFalse(controller.setSwitch("light.bedroom_lamp", true).success)
        assertFalse(controller.setSwitch("switch.missing", true).success)
    }

    // ── Controller: security confirmation for LOCK/UNLOCK ────────────────────

    @Test
    fun setLock_withoutConfirmation_stagesPendingAndEmitsNoCall() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.setLock("lock.front_door", locked = true)
        assertFalse(result.success)
        assertTrue(result.confirmationRequired)
        assertNotNull(result.pendingConfirmation)
        assertTrue(transport.calls.isEmpty())
        val pending = controller.state.value.pendingConfirmation!!
        assertEquals(listOf("lock.front_door"), pending.entityIds)
        assertTrue(pending.locked)
        assertEquals(SmartHomeInputSource.API, pending.source)
        assertTrue(pending.prompt.contains("Front Door"))
        val entity = controller.state.value.entityById("lock.front_door")!!
        assertFalse(entity.locked!!)
        assertEquals("unlocked", entity.state)
    }

    @Test
    fun confirmPendingAction_executesLockAndClearsPending() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val staged = controller.setLock("lock.front_door", locked = true)
        val pendingId = staged.pendingConfirmation!!.id
        val confirmed = controller.confirmPendingAction(pendingId, ConfirmationChannel.VOICE)
        assertTrue(confirmed.success)
        assertEquals(1, transport.calls.size)
        val call = transport.calls.single()
        assertEquals("lock", call.domain)
        assertEquals("lock", call.service)
        assertEquals("lock.front_door", call.entityId)
        assertNull(controller.state.value.pendingConfirmation)
        assertTrue(controller.state.value.entityById("lock.front_door")!!.locked!!)
        assertEquals("locked", controller.state.value.entityById("lock.front_door")!!.state)
        assertTrue(confirmed.message.contains("VOICE", ignoreCase = true) || confirmed.message.contains("voice"))
    }

    @Test
    fun confirmPendingAction_rejectsWrongIdAndNoPending() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        assertFalse(controller.confirmPendingAction().success)

        val staged = controller.setLock("lock.front_door", locked = true)
        val wrong = controller.confirmPendingAction("confirm-wrong-id")
        assertFalse(wrong.success)
        assertTrue(transport.calls.isEmpty())
        assertNotNull(controller.state.value.pendingConfirmation)
        assertEquals(staged.pendingConfirmation!!.id, controller.state.value.pendingConfirmation!!.id)
    }

    @Test
    fun cancelPendingAction_clearsWithoutDispatch() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        assertFalse(controller.cancelPendingAction())
        val staged = controller.setLock("lock.front_door", locked = true)
        assertFalse(controller.cancelPendingAction("wrong"))
        assertTrue(controller.cancelPendingAction(staged.pendingConfirmation!!.id))
        assertNull(controller.state.value.pendingConfirmation)
        assertTrue(transport.calls.isEmpty())
        assertFalse(controller.cancelPendingAction())
    }

    @Test
    fun unlockEntity_withConfirmationExecutesUnlockImmediately() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val locked = controller.unlockEntity("lock.back_door", confirmed = true)
        assertTrue(locked.success)
        assertEquals("unlock", transport.calls.single().service)
        assertFalse(controller.state.value.entityById("lock.back_door")!!.locked!!)
        assertEquals("unlocked", controller.state.value.entityById("lock.back_door")!!.state)
        assertNull(controller.state.value.pendingConfirmation)

        val wrongDomain = controller.setLock("light.bedroom_lamp", true, confirmed = true)
        assertFalse(wrongDomain.success)
    }

    // ── Controller: transport failures + redaction ───────────────────────────

    @Test
    fun transportFailure_marksFailedCallAndRedactsSecret() {
        val ephemeralSecret = UUID.randomUUID().toString()
        val transport = RecordingTransport(
            delivered = false,
            error = "401 Unauthorized Bearer $ephemeralSecret",
        )
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.setLightBrightness("light.bedroom_lamp", 25)
        assertFalse(result.success)
        assertEquals(1, result.failedCalls)
        assertEquals(1, controller.state.value.failedCalls)
        assertEquals(1, controller.state.value.totalCalls)
        assertFalse(result.message.contains(ephemeralSecret))
        assertTrue(result.message.contains("[REDACTED]"))
        assertEquals(1, controller.state.value.recentServiceCalls.size)
    }

    @Test
    fun transportException_isCaughtAndReported() {
        val transport = RecordingTransport(throwOnSend = IllegalStateException("socket closed"))
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.setLightBrightness("light.bedroom_lamp", 25)
        assertFalse(result.success)
        assertEquals(1, result.failedCalls)
        assertTrue(result.message.contains("socket closed"))
        assertEquals(1, controller.state.value.failedCalls)
        assertEquals(1, controller.state.value.recentServiceCalls.size)
    }

    @Test
    fun setTransport_swapsPluggableSink() {
        val first = RecordingTransport()
        val second = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), first)
        controller.setTransport(second)
        controller.setLightBrightness("light.bedroom_lamp", 50)
        assertTrue(first.calls.isEmpty())
        assertEquals(1, second.calls.size)
    }

    // ── Controller: Cinema / Gaming / Sleep / Focus scenes ───────────────────

    @Test
    fun activateScene_cinema_dimsLightsClosesBlindsAndColorsAmbientStrips() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.activateScene(SmartHomeScene.IMAX_CINEMA)

        assertTrue(result.success)
        assertEquals(SmartHomeScene.IMAX_CINEMA, result.scene)
        assertEquals(SmartHomeScene.IMAX_CINEMA, controller.state.value.activeScene)
        assertEquals(8, transport.calls.size)

        val ceilingCall = transport.calls.single { it.entityId == "light.living_room_ceiling" }
        val ceilingBody = body(ceilingCall)
        assertEquals("turn_on", ceilingCall.service)
        assertEquals(13, ceilingBody["brightness"]!!.jsonPrimitive.int)
        assertNull(ceilingBody["rgb_color"])

        val ambientCall = transport.calls.single { it.entityId == "light.living_room_ambient_strip" }
        val ambientBody = body(ambientCall)
        assertEquals(13, ambientBody["brightness"]!!.jsonPrimitive.int)
        assertEquals(listOf(220, 20, 60), ambientBody["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })

        val kitchenCall = transport.calls.single { it.entityId == "light.kitchen_hue_strip" }
        assertEquals(listOf(75, 0, 130), body(kitchenCall)["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })

        val coverCall = transport.calls.single { it.entityId == "cover.living_room_blinds" }
        assertEquals("cover", coverCall.domain)
        assertEquals("set_cover_position", coverCall.service)
        assertEquals(0, body(coverCall)["position"]!!.jsonPrimitive.int)

        val climateCall = transport.calls.single { it.entityId == "climate.living_room" }
        assertEquals("climate", climateCall.domain)
        assertEquals(21.0, body(climateCall)["temperature"]!!.jsonPrimitive.double, 0.001)

        val state = controller.state.value
        assertEquals(5, state.entityById("light.living_room_ceiling")!!.brightnessPct)
        assertEquals("#DC143C", state.entityById("light.living_room_ambient_strip")!!.rgbHex)
        assertEquals("#4B0082", state.entityById("light.kitchen_hue_strip")!!.rgbHex)
        assertEquals(0, state.entityById("cover.living_room_blinds")!!.coverPositionPct)
        assertEquals(21.0, state.entityById("climate.living_room")!!.targetTempC!!, 0.001)
        assertEquals(8, state.totalCalls)
        assertEquals(8, state.recentServiceCalls.size)
    }

    @Test
    fun activateScene_gaming_setsAccentLightingPartialBlindsAndCooling() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.activateScene(SmartHomeScene.HYPER_GAMING)
        assertTrue(result.success)
        assertEquals(SmartHomeScene.HYPER_GAMING, controller.state.value.activeScene)

        val ceiling = body(transport.calls.single { it.entityId == "light.living_room_ceiling" })
        assertEquals(89, ceiling["brightness"]!!.jsonPrimitive.int)
        assertNull(ceiling["rgb_color"])

        val ambient = body(transport.calls.single { it.entityId == "light.living_room_ambient_strip" })
        assertEquals(listOf(255, 59, 92), ambient["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })
        val kitchen = body(transport.calls.single { it.entityId == "light.kitchen_hue_strip" })
        assertEquals(listOf(34, 211, 238), kitchen["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })

        val coverCall = transport.calls.single { it.entityId == "cover.bedroom_blinds" }
        assertEquals(50, body(coverCall)["position"]!!.jsonPrimitive.int)
        val climateCall = transport.calls.single { it.entityId == "climate.bedroom" }
        assertEquals(20.0, body(climateCall)["temperature"]!!.jsonPrimitive.double, 0.001)
    }

    @Test
    fun activateScene_sleep_turnsOffLightsClosesBlindsAndDropsThermostat() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.activateScene(SmartHomeScene.SLEEP)
        assertTrue(result.success)
        assertEquals(SmartHomeScene.SLEEP, controller.state.value.activeScene)
        assertEquals(8, transport.calls.size)
        assertEquals(4, transport.calls.count { it.domain == "light" && it.service == "turn_off" })
        assertEquals(2, transport.calls.count { it.domain == "cover" && it.service == "set_cover_position" })
        assertEquals(2, transport.calls.count { it.domain == "climate" && it.service == "set_temperature" })
        assertTrue(transport.calls.filter { it.domain == "cover" }.all { body(it)["position"]!!.jsonPrimitive.int == 0 })
        assertTrue(transport.calls.filter { it.domain == "climate" }.all {
            body(it)["temperature"]!!.jsonPrimitive.double == 18.0
        })
        assertEquals("off", controller.state.value.entityById("light.living_room_ceiling")!!.state)
        assertEquals(0, controller.state.value.entityById("light.living_room_ceiling")!!.brightnessPct)
        assertEquals(18.0, controller.state.value.entityById("climate.living_room")!!.targetTempC!!, 0.001)
    }

    @Test
    fun activateScene_focus_setsBrightnessColorTempAndBlinds() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.activateScene(SmartHomeScene.FOCUS_POD)
        assertTrue(result.success)
        assertEquals(SmartHomeScene.FOCUS_POD, controller.state.value.activeScene)
        val lightCall = transport.calls.first { it.entityId == "light.bedroom_lamp" }
        val lightBody = body(lightCall)
        assertEquals("turn_on", lightCall.service)
        assertEquals(179, lightBody["brightness"]!!.jsonPrimitive.int)
        assertEquals(4000, lightBody["color_temp_kelvin"]!!.jsonPrimitive.int)
        assertNull(lightBody["rgb_color"])
        val coverCall = transport.calls.first { it.domain == "cover" }
        assertEquals(50, body(coverCall)["position"]!!.jsonPrimitive.int)
        val climateCall = transport.calls.first { it.domain == "climate" }
        assertEquals(21.5, body(climateCall)["temperature"]!!.jsonPrimitive.double, 0.001)
        assertEquals(4000, controller.state.value.entityById("light.bedroom_lamp")!!.colorTempKelvin)
        assertNull(controller.state.value.entityById("light.bedroom_lamp")!!.rgbHex)
    }

    @Test
    fun sceneAliases_andAuraModeMapping_areConsistent() {
        assertEquals(SmartHomeScene.IMAX_CINEMA, SmartHomeScene.CINEMA)
        assertEquals(SmartHomeScene.HYPER_GAMING, SmartHomeScene.GAMING)
        assertEquals(SmartHomeScene.FOCUS_POD, SmartHomeScene.FOCUS)
        assertEquals(SmartHomeScene.IMAX_CINEMA, SmartHomeScene.fromAuraMode(AuraMode.IMAX_CINEMA))
        assertEquals(SmartHomeScene.HYPER_GAMING, SmartHomeScene.fromAuraMode(AuraMode.HYPER_GAMING))
        assertEquals(SmartHomeScene.FOCUS_POD, SmartHomeScene.fromAuraMode(AuraMode.FOCUS_POD))
        assertNull(SmartHomeScene.fromAuraMode(AuraMode.COMMAND_CENTER))
        assertNull(SmartHomeScene.fromAuraMode(AuraMode.SPATIAL_PARTY))
    }

    @Test
    fun applyAuraMode_imaxCinemaAutomaticallyAppliesRoomScene() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.applyAuraMode(AuraMode.IMAX_CINEMA)
        assertNotNull(result)
        assertTrue(result!!.success)
        assertEquals(SmartHomeScene.IMAX_CINEMA, result.scene)
        assertEquals(SmartHomeScene.IMAX_CINEMA, controller.state.value.activeScene)
        assertTrue(transport.calls.any { it.entityId == "light.living_room_ceiling" })
        assertTrue(transport.calls.any { it.entityId == "cover.living_room_blinds" })

        assertNull(controller.onAuraModeChanged(AuraMode.COMMAND_CENTER))
        assertEquals(SmartHomeScene.IMAX_CINEMA, controller.state.value.activeScene)
        assertNotNull(controller.onAuraModeChanged(AuraMode.HYPER_GAMING))
        assertEquals(SmartHomeScene.HYPER_GAMING, controller.state.value.activeScene)
    }

    // ── Controller: voice + gaze-pinch resolution ────────────────────────────

    @Test
    fun resolveVoiceIntent_dimLivingRoomLightsTo30Percent() {
        val controller = SmartHomeSpatialController(fullHome())
        val intent = controller.resolveVoiceIntent("Dim living room lights to 30%")
        assertTrue(intent is SmartHomeIntent.SetLights)
        val lights = intent as SmartHomeIntent.SetLights
        assertEquals(30, lights.brightnessPct)
        assertEquals(
            setOf("light.living_room_ceiling", "light.living_room_ambient_strip"),
            lights.entityIds.toSet(),
        )
        assertNull(lights.rgbHex)
    }

    @Test
    fun handleVoiceCommand_dimLivingRoomLights_touchesOnlyThatRoom() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleVoiceCommand("Dim living room lights to 30%")
        assertTrue(result.success)
        assertEquals(2, transport.calls.size)
        assertEquals(
            setOf("light.living_room_ceiling", "light.living_room_ambient_strip"),
            transport.calls.map { it.entityId }.toSet(),
        )
        assertTrue(transport.calls.all { body(it)["brightness"]!!.jsonPrimitive.int == 77 })
        assertEquals(30, controller.state.value.entityById("light.living_room_ceiling")!!.brightnessPct)
        assertEquals(80, controller.state.value.entityById("light.bedroom_lamp")!!.brightnessPct)
        assertEquals(60, controller.state.value.entityById("light.kitchen_hue_strip")!!.brightnessPct)
    }

    @Test
    fun handleVoiceCommand_dimKitchenLights_targetsKitchenStrip() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleVoiceCommand("Dim kitchen lights to 15 percent")
        assertTrue(result.success)
        val call = transport.calls.single()
        assertEquals("light.kitchen_hue_strip", call.entityId)
        assertEquals(15, controller.state.value.entityById("light.kitchen_hue_strip")!!.brightnessPct)
    }

    @Test
    fun handleVoiceCommand_turnOffLivingRoomLights_sendsTurnOff() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleVoiceCommand("Turn off the living room lights")
        assertTrue(result.success)
        assertEquals(2, transport.calls.size)
        assertTrue(transport.calls.all { it.service == "turn_off" })
        assertEquals("off", controller.state.value.entityById("light.living_room_ceiling")!!.state)
    }

    @Test
    fun handleVoiceCommand_dimBedroomLampCrimson_setsRgbAndBrightness() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleVoiceCommand("Dim bedroom lamp to 40% crimson")
        assertTrue(result.success)
        val call = transport.calls.single()
        assertEquals("light.bedroom_lamp", call.entityId)
        val json = body(call)
        assertEquals(102, json["brightness"]!!.jsonPrimitive.int)
        assertEquals(listOf(220, 20, 60), json["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals("#DC143C", controller.state.value.entityById("light.bedroom_lamp")!!.rgbHex)
    }

    @Test
    fun handleVoiceCommand_unknownRoomLights_failsWithoutDispatch() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(
            listOf(light("light.living_room_ceiling", "Living Room Ceiling", "living_room")),
            transport,
        )
        val result = controller.handleVoiceCommand("Dim kitchen lights to 30%")
        assertFalse(result.success)
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun handleVoiceCommand_setThermostatTo70Fahrenheit_convertsToCelsius() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(
            listOf(climate("climate.living_room", "Living Room Thermostat", "living_room")),
            transport,
        )
        val result = controller.handleVoiceCommand("Set thermostat to 70°F")
        assertTrue(result.success)
        val call = transport.calls.single()
        assertEquals("climate", call.domain)
        assertEquals("set_temperature", call.service)
        assertEquals(21.11, body(call)["temperature"]!!.jsonPrimitive.double, 0.02)
        val entity = controller.state.value.entityById("climate.living_room")!!
        assertEquals(21.11, entity.targetTempC!!, 0.02)
        assertTrue(result.message.contains("°C"))
    }

    @Test
    fun handleVoiceCommand_setBedroomThermostatCelsius_targetsBedroomOnly() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleVoiceCommand("Set bedroom thermostat to 19.5°C")
        assertTrue(result.success)
        val call = transport.calls.single()
        assertEquals("climate.bedroom", call.entityId)
        assertEquals(19.5, body(call)["temperature"]!!.jsonPrimitive.double, 0.001)
        assertEquals(22.0, controller.state.value.entityById("climate.living_room")!!.targetTempC!!, 0.001)
    }

    @Test
    fun handleVoiceCommand_lockFrontDoor_requiresExplicitConfirmation() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleVoiceCommand("Lock front door")
        assertFalse(result.success)
        assertTrue(result.confirmationRequired)
        assertTrue(transport.calls.isEmpty())
        val pending = controller.state.value.pendingConfirmation
        assertNotNull(pending)
        assertEquals(listOf("lock.front_door"), pending!!.entityIds)
        assertTrue(pending.locked)
        assertEquals(SmartHomeInputSource.VOICE, pending.source)
        assertFalse(controller.state.value.entityById("lock.front_door")!!.locked!!)
    }

    @Test
    fun handleVoiceCommand_confirmExecutesStagedLock() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        controller.handleVoiceCommand("Lock front door")
        val result = controller.handleVoiceCommand("confirm")
        assertTrue(result.success)
        assertEquals(1, transport.calls.size)
        assertEquals("lock", transport.calls.single().domain)
        assertEquals("lock", transport.calls.single().service)
        assertEquals("lock.front_door", transport.calls.single().entityId)
        assertNull(controller.state.value.pendingConfirmation)
        assertTrue(controller.state.value.entityById("lock.front_door")!!.locked!!)
    }

    @Test
    fun handleVoiceCommand_cancelPendingSecurityAction() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        controller.handleVoiceCommand("Lock front door")
        val result = controller.handleVoiceCommand("cancel")
        assertTrue(result.success)
        assertTrue(transport.calls.isEmpty())
        assertNull(controller.state.value.pendingConfirmation)
        assertFalse(controller.state.value.entityById("lock.front_door")!!.locked!!)
    }

    @Test
    fun handleVoiceCommand_unlockBackDoor_requiresConfirmationThenUnlocks() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val staged = controller.handleVoiceCommand("Unlock back door")
        assertTrue(staged.confirmationRequired)
        assertTrue(transport.calls.isEmpty())
        assertFalse(staged.pendingConfirmation!!.locked)
        assertEquals(listOf("lock.back_door"), staged.pendingConfirmation!!.entityIds)

        val confirmed = controller.confirmPendingAction(channel = ConfirmationChannel.GAZE_PINCH)
        assertTrue(confirmed.success)
        assertEquals("unlock", transport.calls.single().service)
        assertFalse(controller.state.value.entityById("lock.back_door")!!.locked!!)
        assertEquals("unlocked", controller.state.value.entityById("lock.back_door")!!.state)
    }

    @Test
    fun handleVoiceCommand_confirmedTrueExecutesLockWithoutStaging() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleVoiceCommand("Lock front door", confirmed = true)
        assertTrue(result.success)
        assertEquals(1, transport.calls.size)
        assertEquals("lock", transport.calls.single().service)
        assertNull(controller.state.value.pendingConfirmation)
        assertTrue(controller.state.value.entityById("lock.front_door")!!.locked!!)
    }

    @Test
    fun handleVoiceCommand_blindsOpenCloseAndPosition() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)

        val close = controller.handleVoiceCommand("Close living room blinds")
        assertTrue(close.success)
        assertEquals("cover.living_room_blinds", transport.calls.single().entityId)
        assertEquals(0, body(transport.calls.single())["position"]!!.jsonPrimitive.int)

        val position = controller.handleVoiceCommand("Set bedroom blinds to 40%")
        assertTrue(position.success)
        assertEquals("cover.bedroom_blinds", transport.calls.last().entityId)
        assertEquals(40, body(transport.calls.last())["position"]!!.jsonPrimitive.int)

        val open = controller.handleVoiceCommand("Open living room blinds")
        assertTrue(open.success)
        assertEquals(100, body(transport.calls.last())["position"]!!.jsonPrimitive.int)
        assertEquals(100, controller.state.value.entityById("cover.living_room_blinds")!!.coverPositionPct)
    }

    @Test
    fun handleVoiceCommand_scenePhrasesActivateCinemaGamingAndSleep() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)

        val cinema = controller.handleVoiceCommand("Activate cinema mode")
        assertTrue(cinema.success)
        assertEquals(SmartHomeScene.IMAX_CINEMA, cinema.scene)
        assertEquals(SmartHomeScene.IMAX_CINEMA, controller.state.value.activeScene)

        val gaming = controller.handleVoiceCommand("gaming mode")
        assertTrue(gaming.success)
        assertEquals(SmartHomeScene.HYPER_GAMING, controller.state.value.activeScene)

        val sleep = controller.handleVoiceCommand("good night")
        assertTrue(sleep.success)
        assertEquals(SmartHomeScene.SLEEP, controller.state.value.activeScene)
    }

    @Test
    fun handleVoiceCommand_cinemaRoomLightsDoesNotTriggerScene() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(
            listOf(light("light.cinema_sconce", "Cinema Sconce", "cinema")),
            transport,
        )
        val result = controller.handleVoiceCommand("Dim cinema lights to 30%")
        assertTrue(result.success)
        assertNull(controller.state.value.activeScene)
        assertEquals("light", transport.calls.single().domain)
        assertEquals("turn_on", transport.calls.single().service)
    }

    @Test
    fun handleVoiceCommand_switchAndMediaAndUnrecognized() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)

        val fan = controller.handleVoiceCommand("Turn on living room fan")
        assertTrue(fan.success)
        assertEquals("switch", transport.calls.last().domain)
        assertEquals("turn_on", transport.calls.last().service)
        assertEquals("on", controller.state.value.entityById("switch.living_room_fan")!!.state)

        val fanOff = controller.handleVoiceCommand("Turn off living room fan")
        assertTrue(fanOff.success)
        assertEquals("turn_off", transport.calls.last().service)

        val unrecognized = controller.handleVoiceCommand("Make me a sandwich")
        assertFalse(unrecognized.success)
        assertTrue(transport.calls.size == 2)
    }

    // ── Controller: gaze-pinch ───────────────────────────────────────────────

    @Test
    fun gazePinch_lightTogglesOffThenBackOn() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)

        val off = controller.handleGazePinch("light.bedroom_lamp")
        assertTrue(off.success)
        assertEquals("turn_off", transport.calls.single().service)
        assertEquals("off", controller.state.value.entityById("light.bedroom_lamp")!!.state)
        assertEquals(0, controller.state.value.entityById("light.bedroom_lamp")!!.brightnessPct)

        val on = controller.handleGazePinch("light.bedroom_lamp")
        assertTrue(on.success)
        assertEquals("turn_on", transport.calls.last().service)
        assertEquals("on", controller.state.value.entityById("light.bedroom_lamp")!!.state)
        assertEquals(100, controller.state.value.entityById("light.bedroom_lamp")!!.brightnessPct)
    }

    @Test
    fun gazePinch_lightOffRestoresPreviousBrightness() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(
            listOf(light("light.lamp", "Lamp", "den", brightness = 40, state = "off")),
            transport,
        )
        val result = controller.handleGazePinch("light.lamp")
        assertTrue(result.success)
        assertEquals(40, controller.state.value.entityById("light.lamp")!!.brightnessPct)
        assertEquals(102, body(transport.calls.single())["brightness"]!!.jsonPrimitive.int)
    }

    @Test
    fun gazePinch_coverTogglesBetweenOpenAndClosed() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val first = controller.handleGazePinch("cover.living_room_blinds")
        assertTrue(first.success)
        assertEquals(0, controller.state.value.entityById("cover.living_room_blinds")!!.coverPositionPct)
        assertEquals("closed", controller.state.value.entityById("cover.living_room_blinds")!!.state)

        val second = controller.handleGazePinch("cover.living_room_blinds")
        assertTrue(second.success)
        assertEquals(100, controller.state.value.entityById("cover.living_room_blinds")!!.coverPositionPct)
        assertEquals("open", controller.state.value.entityById("cover.living_room_blinds")!!.state)
    }

    @Test
    fun gazePinch_switchAndMediaAndSceneToggle() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)

        val fan = controller.handleGazePinch("switch.living_room_fan")
        assertTrue(fan.success)
        assertEquals("turn_on", transport.calls.last().service)
        assertEquals("on", controller.state.value.entityById("switch.living_room_fan")!!.state)

        val tv = controller.handleGazePinch("media_player.living_room_tv")
        assertTrue(tv.success)
        assertEquals("media_play_pause", transport.calls.last().service)
        assertEquals("paused", controller.state.value.entityById("media_player.living_room_tv")!!.state)

        val movieScene = controller.handleGazePinch("scene.movie_night")
        assertTrue(movieScene.success)
        assertEquals("scene", transport.calls.last().domain)
        assertEquals("turn_on", transport.calls.last().service)
        assertEquals("scene.movie_night", transport.calls.last().entityId)
    }

    @Test
    fun gazePinch_lockRequiresConfirmationThenPinchConfirmExecutes() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val staged = controller.handleGazePinch("lock.front_door")
        assertFalse(staged.success)
        assertTrue(staged.confirmationRequired)
        assertTrue(transport.calls.isEmpty())
        val pending = controller.state.value.pendingConfirmation!!
        assertTrue(pending.locked)
        assertEquals(SmartHomeInputSource.GAZE_PINCH, pending.source)

        val confirmed = controller.confirmPendingAction(channel = ConfirmationChannel.GAZE_PINCH)
        assertTrue(confirmed.success)
        assertEquals("lock", transport.calls.single().service)
        assertTrue(controller.state.value.entityById("lock.front_door")!!.locked!!)
        assertTrue(confirmed.message.contains("gaze pinch"))
    }

    @Test
    fun gazePinch_lockWithConfirmedTrueLocksImmediately() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val result = controller.handleGazePinch("lock.back_door", confirmed = true)
        assertTrue(result.success)
        assertEquals(1, transport.calls.size)
        assertEquals("unlock", transport.calls.single().service)
        assertFalse(controller.state.value.entityById("lock.back_door")!!.locked!!)
        assertNull(controller.state.value.pendingConfirmation)
    }

    @Test
    fun gazePinch_unknownEntityAndUnsupportedDomainsFail() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        val unknown = controller.handleGazePinch("light.unknown")
        assertFalse(unknown.success)
        assertTrue(transport.calls.isEmpty())

        val climate = controller.handleGazePinch("climate.living_room")
        assertFalse(climate.success)
        val sensor = controller.handleGazePinch("sensor.living_room_temperature")
        assertFalse(sensor.success)
        assertTrue(transport.calls.isEmpty())
    }

    // ── StateFlow / integration ──────────────────────────────────────────────

    @Test
    fun stateFlow_exposesUpdatedSceneAndPendingState() = runTest {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        assertEquals(14, controller.state.first().entities.size)
        controller.activateScene(SmartHomeScene.SLEEP)
        val afterScene = controller.state.first()
        assertEquals(SmartHomeScene.SLEEP, afterScene.activeScene)
        assertNull(afterScene.pendingConfirmation)

        controller.handleVoiceCommand("Lock front door")
        val pendingState = controller.state.first()
        assertTrue(pendingState.hasPendingConfirmation)
        assertTrue(pendingState.pendingConfirmation!!.prompt.contains("Front Door"))

        controller.confirmPendingAction()
        val finalState = controller.state.first()
        assertNull(finalState.pendingConfirmation)
        assertTrue(finalState.entityById("lock.front_door")!!.locked!!)
        assertEquals(9, finalState.totalCalls)
    }

    @Test
    fun sceneActivation_clearsPendingConfirmationForSafety() {
        val transport = RecordingTransport()
        val controller = SmartHomeSpatialController(fullHome(), transport)
        controller.handleVoiceCommand("Lock front door")
        assertNotNull(controller.state.value.pendingConfirmation)
        controller.activateScene(SmartHomeScene.IMAX_CINEMA)
        assertNull(controller.state.value.pendingConfirmation)
        assertTrue(transport.calls.none { it.domain == "lock" })
    }
}
