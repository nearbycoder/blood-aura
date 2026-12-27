package com.bloodaura.workspace.media

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaServerDiscoveryTest {

    // ── Kind + model basics ──────────────────────────────────────────────────

    @Test
    fun mediaServerKind_exposesDefaultPortsAndDetectsFromText() {
        assertEquals(32400, MediaServerKind.PLEX.defaultPort)
        assertEquals(8096, MediaServerKind.JELLYFIN.defaultPort)
        assertEquals(8096, MediaServerKind.EMBY.defaultPort)
        assertEquals(0, MediaServerKind.DLNA.defaultPort)
        assertEquals("Plex", MediaServerKind.PLEX.label)

        assertEquals(MediaServerKind.PLEX, MediaServerKind.fromText("PLEX Media Server"))
        assertEquals(MediaServerKind.JELLYFIN, MediaServerKind.fromText("Linux/5.10 UPnP/1.0 Jellyfin/10.8.13"))
        assertEquals(MediaServerKind.EMBY, MediaServerKind.fromText("Emby Server 4.8"))
        assertEquals(
            MediaServerKind.DLNA,
            MediaServerKind.fromText("urn:schemas-upnp-org:device:MediaServer:1"),
        )
        assertEquals(MediaServerKind.DLNA, MediaServerKind.fromText("Some UPnP renderer"))
        assertNull(MediaServerKind.fromText("   "))
        assertNull(MediaServerKind.fromText("unrelated device"))
    }

    @Test
    fun serialization_roundTripsKindServerAndShelf() {
        assertEquals("\"JELLYFIN\"", Json.encodeToString(MediaServerKind.JELLYFIN))
        assertEquals(
            MediaServerKind.EMBY,
            Json.decodeFromString<MediaServerKind>("\"EMBY\""),
        )

        val server = DiscoveredMediaServer(
            id = "plex:192.168.1.20:32400",
            name = "Living Room Plex",
            kind = MediaServerKind.PLEX,
            host = "192.168.1.20",
            port = 32400,
            scheme = "http",
            path = "/",
            location = "http://192.168.1.20:32400/",
            modelName = "Plex Media Server",
            manufacturer = "Plex",
            udn = "uuid:abc-123",
            discoveryProtocol = DiscoveryProtocol.GDM,
            lastSeenAtMillis = 1234L,
            metadata = mapOf("productVersion" to "1.40.1"),
        )
        val decodedServer = Json.decodeFromString<DiscoveredMediaServer>(Json.encodeToString(server))
        assertEquals(server, decodedServer)
        assertEquals("http://192.168.1.20:32400", decodedServer.baseUrl)

        val shelf = MediaShelf(
            id = "continue-watching",
            title = "Continue Watching",
            kind = MediaShelfKind.CONTINUE_WATCHING,
            items = listOf(
                MediaLibraryItem(
                    id = "movie-1",
                    title = "The Matrix",
                    mediaType = MediaItemType.MOVIE,
                    serverId = server.id,
                    serverKind = MediaServerKind.PLEX,
                    genres = listOf("Sci-Fi", "Action"),
                    year = 1999,
                    durationMillis = 136 * 60_000L,
                    playbackPositionMillis = 45 * 60_000L,
                    is4k = true,
                    is3d = false,
                    isHdr = true,
                    stereoLayout = Stereo3dLayout.NONE,
                    hdrFormat = "HDR10",
                    rating = 8.7,
                    lastPlayedAtMillis = 777L,
                ),
            ),
            serverId = server.id,
            serverKind = MediaServerKind.PLEX,
            updatedAtMillis = 777L,
        )
        val decodedShelf = Json.decodeFromString<MediaShelf>(Json.encodeToString(shelf))
        assertEquals(shelf, decodedShelf)
        assertEquals(1, decodedShelf.size)
    }

    @Test
    fun discoveredMediaServer_buildsBaseUrlsWithDefaultsIpv6AndPaths() {
        val http = server(host = "192.168.1.20", port = 32400)
        assertEquals("http://192.168.1.20:32400", http.baseUrl)
        assertEquals("192.168.1.20:32400", http.authority)
        assertTrue(http.isPlex)
        assertFalse(http.isSecure)

        val httpsPath = server(
            kind = MediaServerKind.JELLYFIN,
            host = "media.lan",
            port = 8920,
            scheme = "https",
            path = "/jellyfin/",
        )
        assertEquals("https://media.lan:8920/jellyfin", httpsPath.baseUrl)
        assertTrue(httpsPath.isJellyfin)
        assertTrue(httpsPath.isSecure)

        val defaultHttpPort = server(host = "media.lan", port = 80)
        assertEquals("http://media.lan", defaultHttpPort.baseUrl)
        assertEquals("media.lan", defaultHttpPort.authority)

        val defaultHttpsPort = server(host = "media.lan", port = 443, scheme = "HTTPS", path = "")
        assertEquals("https://media.lan", defaultHttpsPort.baseUrl)

        val ipv6 = server(host = "fe80::1", port = 8096, kind = MediaServerKind.EMBY)
        assertEquals("http://[fe80::1]:8096", ipv6.baseUrl)
        assertEquals("[fe80::1]:8096", ipv6.authority)
        assertTrue(ipv6.isEmby)

        val ipv6Bracketed = server(host = "[fe80::2]", port = 80)
        assertEquals("http://[fe80::2]", ipv6Bracketed.baseUrl)

        val dlna = server(kind = MediaServerKind.DLNA, host = "dlna.lan", port = 8200)
        assertTrue(dlna.isDlna)
    }

    // ── SSDP parser ──────────────────────────────────────────────────────────

    @Test
    fun ssdpParser_parsesSingleJellyfinResponseIntoServer() {
        val raw = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("CACHE-CONTROL: max-age=1800\r\n")
            append("EXT:\r\n")
            append("LOCATION: http://192.168.1.20:8096/description.xml\r\n")
            append("SERVER: Linux/5.10 UPnP/1.0 Jellyfin/10.8.13\r\n")
            append("ST: urn:schemas-upnp-org:device:MediaServer:1\r\n")
            append("USN: uuid:1234-5678::urn:schemas-upnp-org:device:MediaServer:1\r\n")
            append("\r\n")
        }

        val response = SsdpParser.parseSingle(raw)
        assertNotNull(response)
        response!!
        assertEquals("HTTP/1.1 200 OK", response.statusLine)
        assertEquals(6, response.headers.size)
        assertEquals(1800, response.maxAgeSeconds)
        assertEquals("http://192.168.1.20:8096/description.xml", response.location)
        assertEquals("Linux/5.10 UPnP/1.0 Jellyfin/10.8.13", response.server)
        assertEquals("uuid:1234-5678::urn:schemas-upnp-org:device:MediaServer:1", response.usn)
        assertEquals("urn:schemas-upnp-org:device:MediaServer:1", response.st)
        assertNull(response.nt)
        assertNull(response.header("missing-header"))
        assertNull(response.header("ext"))

        val server = SsdpParser.toMediaServer(response, nowMillis = 5000L)
        assertNotNull(server)
        server!!
        assertEquals("jellyfin:192.168.1.20:8096", server.id)
        assertEquals("Jellyfin Server", server.name)
        assertEquals(MediaServerKind.JELLYFIN, server.kind)
        assertEquals("192.168.1.20", server.host)
        assertEquals(8096, server.port)
        assertEquals("http", server.scheme)
        assertEquals("/description.xml", server.path)
        assertEquals("http://192.168.1.20:8096/description.xml", server.baseUrl)
        assertEquals("http://192.168.1.20:8096/description.xml", server.location)
        assertEquals("uuid:1234-5678", server.udn)
        assertEquals(DiscoveryProtocol.SSDP, server.discoveryProtocol)
        assertEquals(5000L, server.lastSeenAtMillis)
        assertEquals(6, server.metadata.size)
        assertEquals("10.8.13", server.metadata["server"]?.substringAfterLast('/'))
    }

    @Test
    fun ssdpParser_parsesMultipleResponsesAndDetectsPlexEmbyAndDlna() {
        val raw = listOf(
            """
            HTTP/1.1 200 OK
            CACHE-CONTROL: max-age=60
            LOCATION: http://10.0.0.5:32400/
            SERVER: PlexMediaServer/1.40.0 UPnP/1.0
            ST: urn:schemas-upnp-org:device:MediaServer:1
            USN: uuid:plex-1::urn:schemas-upnp-org:device:MediaServer:1
            FRIENDLY-NAME: Theater Plex
            """.trimIndent(),
            """
            HTTP/1.1 200 OK
            location: https://emby.lan:8920/emby/description.xml
            server: Linux/5.10 Emby/4.8.0
            st: urn:schemas-upnp-org:device:MediaServer:1
            usn: uuid:emby-1
            """.trimIndent(),
            """
            HTTP/1.1 200 OK
            LOCATION: http://dlna.lan/description.xml
            SERVER: Linux/4.19 UPnP/1.0
            ST: urn:schemas-upnp-org:device:MediaServer:1
            USN: uuid:dlna-1
            FRIENDLY-NAME: Family Room
            """.trimIndent(),
        ).joinToString("\n\n")

        val responses = SsdpParser.parse(raw)
        assertEquals(3, responses.size)
        assertEquals("http://10.0.0.5:32400/", responses[0].location)
        assertEquals("https://emby.lan:8920/emby/description.xml", responses[1].location)
        assertEquals("http://dlna.lan/description.xml", responses[2].location)
        assertEquals(60, responses[0].maxAgeSeconds)

        val servers = SsdpParser.parseServers(raw, nowMillis = 42L)
        assertEquals(3, servers.size)

        val plex = servers[0]
        assertEquals(MediaServerKind.PLEX, plex.kind)
        assertEquals("Theater Plex", plex.name)
        assertEquals("plex:10.0.0.5:32400", plex.id)
        assertEquals("http://10.0.0.5:32400", plex.baseUrl)
        assertEquals("uuid:plex-1", plex.udn)
        assertEquals(42L, plex.lastSeenAtMillis)

        val emby = servers[1]
        assertEquals(MediaServerKind.EMBY, emby.kind)
        assertEquals("Emby Server", emby.name)
        assertEquals("emby.lan", emby.host)
        assertEquals(8920, emby.port)
        assertEquals("https", emby.scheme)
        assertEquals("/emby/description.xml", emby.path)
        assertEquals("https://emby.lan:8920/emby/description.xml", emby.baseUrl)
        assertEquals("uuid:emby-1", emby.udn)

        val dlna = servers[2]
        assertEquals(MediaServerKind.DLNA, dlna.kind)
        assertEquals("Family Room", dlna.name)
        assertEquals("dlna.lan", dlna.host)
        assertEquals(80, dlna.port)
        assertEquals("http://dlna.lan/description.xml", dlna.baseUrl)
        assertEquals("/description.xml", dlna.path)
        assertEquals("uuid:dlna-1", dlna.udn)
        assertEquals(DiscoveryProtocol.SSDP, dlna.discoveryProtocol)
    }

    @Test
    fun ssdpParser_handlesFoldedHeadersHeaderOnlyBlocksAndModels() {
        val folded = """
            HTTP/1.1 200 OK
            SERVER: Linux/5.10 UPnP/1.0
             Jellyfin/10.8.13
            LOCATION: http://192.168.1.21:8096/desc.xml
            ST: urn:schemas-upnp-org:device:MediaServer:1
        """.trimIndent()
        val response = SsdpParser.parseSingle(folded)!!
        assertEquals("Linux/5.10 UPnP/1.0 Jellyfin/10.8.13", response.server)
        val foldedServer = SsdpParser.toMediaServer(response)!!
        assertEquals(MediaServerKind.JELLYFIN, foldedServer.kind)
        assertEquals(0L, foldedServer.lastSeenAtMillis)

        val headerOnly = "LOCATION: http://192.168.1.22:8096/desc.xml\nSERVER: Jellyfin/10.8\nMODEL-NAME: Jellyfin Model X\n"
        val headerOnlyResponse = SsdpParser.parseSingle(headerOnly)
        assertNotNull(headerOnlyResponse)
        assertEquals("HTTP/1.1 200 OK", headerOnlyResponse!!.statusLine)
        val modelServer = SsdpParser.toMediaServer(headerOnlyResponse)!!
        assertEquals("Jellyfin Model X", modelServer.name)
        assertEquals("Jellyfin Model X", modelServer.modelName)
        assertEquals(8096, modelServer.port)
    }

    @Test
    fun ssdpParser_skipsInvalidOrLocationlessResponses() {
        assertTrue(SsdpParser.parse("").isEmpty())
        assertTrue(SsdpParser.parse("   \n\n").isEmpty())
        assertTrue(SsdpParser.parseServers("HTTP/1.1 200 OK\nSERVER: Jellyfin/10.8\n\n").isEmpty())

        val inlineXml = """
            HTTP/1.1 200 OK
            LOCATION: http://192.168.1.30:8096/description.xml
            SERVER: Jellyfin/10.8

            <?xml version="1.0"?>
            <root><deviceType>MediaServer</deviceType></root>
        """.trimIndent()
        val parsed = SsdpParser.parse(inlineXml)
        assertEquals(1, parsed.size)
        assertEquals("Jellyfin/10.8", parsed[0].server)
        assertEquals(MediaServerKind.JELLYFIN, SsdpParser.toMediaServer(parsed[0])!!.kind)

        val badLocation = SsdpResponse(
            statusLine = "HTTP/1.1 200 OK",
            headers = mapOf("location" to "http://bad host with spaces/desc.xml", "server" to "Jellyfin/10.8"),
        )
        assertNull(SsdpParser.toMediaServer(badLocation))

        val ftpLocation = SsdpResponse(headers = mapOf("location" to "ftp://192.168.1.5/x"))
        assertNull(SsdpParser.toMediaServer(ftpLocation))

        val hostPortOnly = SsdpResponse(
            headers = mapOf("location" to "192.168.1.5:8096/description.xml", "server" to "Jellyfin/10.8"),
        )
        val endpointFallback = SsdpParser.toMediaServer(hostPortOnly)
        assertNotNull(endpointFallback)
        assertEquals("http://192.168.1.5:8096/description.xml", endpointFallback!!.baseUrl)

        val dlnaUnknownServer = SsdpResponse(
            headers = mapOf(
                "location" to "http://192.168.1.6/desc.xml",
                "st" to "urn:schemas-upnp-org:device:MediaServer:1",
            ),
        )
        val dlnaServer = SsdpParser.toMediaServer(dlnaUnknownServer)!!
        assertEquals(MediaServerKind.DLNA, dlnaServer.kind)
        assertEquals("DLNA Media Server", dlnaServer.name)
    }

    // ── Plex GDM parser ──────────────────────────────────────────────────────

    @Test
    fun gdmParser_parsesPlexXmlResponseWithEntitiesAndMetadata() {
        val raw = buildString {
            append("HTTP/1.0 200 OK\r\n")
            append("Content-Type: text/xml\r\n")
            append("Connection: close\r\n")
            append("\r\n")
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n")
            append("<MediaContainer friendlyName=\"Basement Plex &amp; Movies\" machineIdentifier=\"abc-123\" size=\"1\">\r\n")
            append("  <Device name=\"Basement Plex &amp; Movies\" product=\"Plex Media Server\" ")
            append("productVersion=\"1.40.1\" platform=\"Linux\" deviceClass=\"pc\" ")
            append("address=\"192.168.1.30\" port=\"32400\" />\r\n")
            append("</MediaContainer>")
        }

        val servers = GdmParser.parse(raw, nowMillis = 999L)
        assertEquals(1, servers.size)
        val server = servers[0]
        assertEquals("plex:192.168.1.30:32400", server.id)
        assertEquals("Basement Plex & Movies", server.name)
        assertEquals(MediaServerKind.PLEX, server.kind)
        assertEquals("192.168.1.30", server.host)
        assertEquals(32400, server.port)
        assertEquals("http", server.scheme)
        assertEquals("http://192.168.1.30:32400", server.baseUrl)
        assertEquals("Plex Media Server", server.modelName)
        assertEquals("Plex", server.manufacturer)
        assertEquals("uuid:abc-123", server.udn)
        assertEquals(DiscoveryProtocol.GDM, server.discoveryProtocol)
        assertEquals(999L, server.lastSeenAtMillis)
        assertEquals("1.40.1", server.metadata["productVersion"])
        assertEquals("Linux", server.metadata["platform"])
        assertEquals("abc-123", server.metadata["machineIdentifier"])
        assertNull(server.location)
    }

    @Test
    fun gdmParser_parsesXmlOnlyBodyWithMultipleDevicesAndFallbackHost() {
        val raw = """
            <MediaContainer friendlyName="Den Plex" machineIdentifier="m-1">
              <Device name='Living Room' product='Plex Media Server' deviceClass='server'/>
              <Device name="Office" product="Plex Media Server" address="10.0.0.9" port="32500" scheme="https"/>
            </MediaContainer>
        """.trimIndent()

        val servers = GdmParser.parse(raw, fallbackHost = "10.0.0.2", fallbackPort = 32400)
        assertEquals(2, servers.size)

        val first = servers[0]
        assertEquals("Living Room", first.name)
        assertEquals("10.0.0.2", first.host)
        assertEquals(32400, first.port)
        assertEquals("http", first.scheme)
        assertEquals("uuid:m-1", first.udn)
        assertEquals("Plex Media Server", first.modelName)

        val second = servers[1]
        assertEquals("Office", second.name)
        assertEquals("10.0.0.9", second.host)
        assertEquals(32500, second.port)
        assertEquals("https", second.scheme)
        assertEquals("https://10.0.0.9:32500", second.baseUrl)
        assertEquals("uuid:m-1", second.udn)
        assertEquals("Office", second.metadata["name"])
    }

    @Test
    fun gdmParser_supportsContainerOnlyResponsesAndLocationHostFallback() {
        val containerOnly = "HTTP/1.0 200 OK\nContent-Type: text/xml\n\n" +
            "<MediaContainer friendlyName=\"Attic Plex\" machineIdentifier=\"c-9\" " +
            "address=\"192.168.1.44\" port=\"32401\"/>"
        val servers = GdmParser.parse(containerOnly)
        assertEquals(1, servers.size)
        val server = servers[0]
        assertEquals("Attic Plex", server.name)
        assertEquals("192.168.1.44", server.host)
        assertEquals(32401, server.port)
        assertEquals("Plex Media Server", server.modelName)
        assertEquals("uuid:c-9", server.udn)
        assertEquals("Plex", server.manufacturer)

        val withLocationHeader = """
            HTTP/1.0 200 OK
            Content-Type: text/xml
            Location: http://plex.local:32400/desc

            <MediaContainer friendlyName="Header Plex" machineIdentifier="h-1">
              <Device product="Plex Media Server" machineIdentifier="uuid:explicit-id"/>
            </MediaContainer>
        """.trimIndent()
        val headerServers = GdmParser.parse(withLocationHeader)
        assertEquals(1, headerServers.size)
        val headerServer = headerServers[0]
        assertEquals("plex.local", headerServer.host)
        assertEquals(32400, headerServer.port)
        assertEquals("Header Plex", headerServer.name)
        assertEquals("uuid:explicit-id", headerServer.udn)
        assertEquals("http://plex.local:32400/desc", headerServer.location)
    }

    @Test
    fun gdmParser_rejectsBlankMissingHostAndInvalidPorts() {
        assertTrue(GdmParser.parse("").isEmpty())
        assertTrue(GdmParser.parse("   ").isEmpty())
        assertTrue(GdmParser.parse("HTTP/1.0 200 OK\nContent-Type: text/xml\n\n").isEmpty())
        assertTrue(GdmParser.parse("<MediaContainer size=\"0\"/>").isEmpty())
        assertTrue(GdmParser.parse(noHostGdm(), fallbackHost = null).isEmpty())

        val badPort = "<MediaContainer friendlyName=\"Bad Port\" machineIdentifier=\"p-1\">" +
            "<Device name=\"Bad Port\" product=\"Plex Media Server\" address=\"10.0.0.3\" port=\"99999\"/>" +
            "</MediaContainer>"
        val fallbackDefault = GdmParser.parse(badPort, fallbackPort = 0)
        assertEquals(1, fallbackDefault.size)
        assertEquals(32400, fallbackDefault[0].port)

        val explicitPort = GdmParser.parse(badPort, fallbackPort = 32450)
        assertEquals(32450, explicitPort[0].port)
    }

    // ── Auth header builders ─────────────────────────────────────────────────

    @Test
    fun authHeaders_plexUsesCallerTokenAndOmitsItWhenAbsent() {
        val token = "plex-lan-token-7"
        val headers = MediaServerAuthHeaders.build(
            kind = MediaServerKind.PLEX,
            token = token,
            clientId = "client-1",
            deviceName = "Living Room Headset",
        )
        assertEquals(token, headers["X-Plex-Token"])
        assertEquals("client-1", headers["X-Plex-Client-Identifier"])
        assertEquals("Blood Aura", headers["X-Plex-Product"])
        assertEquals(MediaServerAuthHeaders.CLIENT_VERSION, headers["X-Plex-Version"])
        assertEquals("Android", headers["X-Plex-Platform"])
        assertEquals("application/json", headers["Accept"])

        val noToken = MediaServerAuthHeaders.build(MediaServerKind.PLEX, token = null)
        assertFalse(noToken.containsKey("X-Plex-Token"))
        val blankToken = MediaServerAuthHeaders.build(MediaServerKind.PLEX, token = "   ")
        assertFalse(blankToken.containsKey("X-Plex-Token"))
        assertEquals(MediaServerAuthHeaders.DEFAULT_CLIENT_ID, blankToken["X-Plex-Client-Identifier"])

        val trimmed = MediaServerAuthHeaders.build(MediaServerKind.PLEX, token = "  trimmed-token  ")
        assertEquals("trimmed-token", trimmed["X-Plex-Token"])

        val viaServer = MediaServerAuthHeaders.forServer(server(kind = MediaServerKind.PLEX), token = token)
        assertEquals(token, viaServer["X-Plex-Token"])
    }

    @Test
    fun authHeaders_jellyfinAndEmbyUseMediaBrowserAuthorization() {
        val token = "jellyfin-token-9"
        val jellyfin = MediaServerAuthHeaders.build(
            kind = MediaServerKind.JELLYFIN,
            token = token,
            clientId = "client-2",
            deviceName = "Spatial Headset",
        )
        val auth = jellyfin["Authorization"]
        assertNotNull(auth)
        assertTrue(auth!!.startsWith("MediaBrowser Client=\"Blood Aura\""))
        assertTrue(auth.contains("Device=\"Spatial Headset\""))
        assertTrue(auth.contains("DeviceId=\"client-2\""))
        assertTrue(auth.contains("Version=\"${MediaServerAuthHeaders.CLIENT_VERSION}\""))
        assertTrue(auth.contains("Token=\"$token\""))
        assertEquals(auth, jellyfin["X-Emby-Authorization"])
        assertEquals(token, jellyfin["X-Emby-Token"])
        assertEquals("Blood Aura", jellyfin["X-Emby-Client"])

        val emby = MediaServerAuthHeaders.build(MediaServerKind.EMBY, token = token)
        val embyAuth = emby["Authorization"]!!
        assertTrue(embyAuth.contains("Token=\"$token\""))
        assertEquals(embyAuth, emby["X-Emby-Authorization"])
        assertEquals(token, emby["X-Emby-Token"])
        assertFalse(emby.containsKey("X-Emby-Client"))
        assertFalse(emby.containsKey("X-Plex-Token"))

        val jellyfinNoToken = MediaServerAuthHeaders.build(MediaServerKind.JELLYFIN, token = null)
        assertFalse(jellyfinNoToken.containsKey("X-Emby-Token"))
        assertFalse(jellyfinNoToken["Authorization"]!!.contains("Token="))
        assertFalse(jellyfinNoToken["X-Emby-Authorization"]!!.contains("Token="))
        assertEquals("Blood Aura", jellyfinNoToken["X-Emby-Client"])
    }

    @Test
    fun authHeaders_dlnaNeverSendsTokens() {
        val headers = MediaServerAuthHeaders.build(MediaServerKind.DLNA, token = "unused-token")
        assertFalse(headers.containsKey("Authorization"))
        assertFalse(headers.containsKey("X-Emby-Token"))
        assertFalse(headers.containsKey("X-Plex-Token"))
        assertTrue(headers["User-Agent"]!!.contains("DLNADOC/1.50"))
        assertTrue(headers["Accept"]!!.contains("text/xml"))
        assertEquals(2, headers.size)
    }

    @Test
    fun authHeaders_escapeQuotesAndRejectLineBreaks() {
        val token = "token-with-quote\"inside"
        val headers = MediaServerAuthHeaders.build(
            kind = MediaServerKind.JELLYFIN,
            token = token,
            clientId = "client\"id",
            deviceName = "Living \"Room\"\\East",
        )
        val auth = headers["Authorization"]!!
        assertTrue(auth.contains("Device=\"Living \\\"Room\\\"\\\\East\""))
        assertTrue(auth.contains("DeviceId=\"client\\\"id\""))
        assertTrue(auth.contains("Token=\"token-with-quote\\\"inside\""))

        assertThrows(IllegalArgumentException::class.java) {
            MediaServerAuthHeaders.build(MediaServerKind.PLEX, token = "token\r\nInjected: value")
        }
        assertThrows(IllegalArgumentException::class.java) {
            MediaServerAuthHeaders.build(MediaServerKind.EMBY, token = "token\nvalue")
        }

        val sanitized = MediaServerAuthHeaders.build(
            kind = MediaServerKind.PLEX,
            token = null,
            clientId = "line\nbreak",
            deviceName = "   ",
        )
        assertEquals("line break", sanitized["X-Plex-Client-Identifier"])
        assertEquals(MediaServerAuthHeaders.DEFAULT_CLIENT_ID, MediaServerAuthHeaders.build(MediaServerKind.PLEX).get("X-Plex-Client-Identifier"))
    }

    // ── Library item traits + shelf ──────────────────────────────────────────

    @Test
    fun mediaLibraryItem_computesProgressTraitsAndSubtitle() {
        val inProgress = MediaLibraryItem(
            id = "m1",
            title = "Movie",
            durationMillis = 100_000L,
            playbackPositionMillis = 25_000L,
        )
        assertEquals(0.25f, inProgress.playbackProgress, 0.0001f)
        assertEquals(75_000L, inProgress.remainingMillis)
        assertTrue(inProgress.isInProgress)
        assertNull(inProgress.displaySubtitle)

        val notStarted = inProgress.copy(playbackPositionMillis = 0L)
        assertFalse(notStarted.isInProgress)
        assertEquals(0f, notStarted.playbackProgress, 0.0001f)

        val finished = inProgress.copy(playbackPositionMillis = 100_000L)
        assertFalse(finished.isInProgress)
        assertEquals(1f, finished.playbackProgress, 0.0001f)
        assertEquals(0L, finished.remainingMillis)

        val overrun = inProgress.copy(playbackPositionMillis = 120_000L)
        assertEquals(1f, overrun.playbackProgress, 0.0001f)
        assertFalse(overrun.isInProgress)
        assertEquals(0L, overrun.remainingMillis)

        val noDuration = inProgress.copy(durationMillis = 0L, playbackPositionMillis = 500L)
        assertFalse(noDuration.isInProgress)
        assertEquals(0f, noDuration.playbackProgress, 0.0001f)

        val k4FromResolution = inProgress.copy(resolution = "2160p")
        assertTrue(k4FromResolution.has4k)
        assertTrue(inProgress.copy(resolution = "4K UHD").has4k)
        assertFalse(inProgress.copy(resolution = "1080p").has4k)
        assertTrue(inProgress.copy(is4k = true).has4k)

        assertTrue(inProgress.copy(is3d = true).has3d)
        assertTrue(inProgress.copy(stereoLayout = Stereo3dLayout.SBS).has3d)
        assertTrue(inProgress.copy(stereoLayout = Stereo3dLayout.OU).has3d)
        assertTrue(inProgress.copy(stereoLayout = Stereo3dLayout.MVC).has3d)
        assertFalse(inProgress.has3d)

        assertTrue(inProgress.copy(isHdr = true).hasHdr)
        assertTrue(inProgress.copy(hdrFormat = "Dolby Vision").hasHdr)
        assertTrue(inProgress.copy(resolution = "2160p HDR10").hasHdr)
        assertTrue(inProgress.copy(resolution = "1080p HLG").hasHdr)
        assertFalse(inProgress.copy(hdrFormat = "  ").hasHdr)
        assertFalse(inProgress.copy(resolution = "2160p").hasHdr)

        val episode = MediaLibraryItem(
            id = "e1",
            title = "Pilot",
            mediaType = MediaItemType.EPISODE,
            seriesName = "Breaking Bad",
            seasonNumber = 1,
            episodeNumber = 2,
        )
        assertEquals("Breaking Bad S1E02", episode.displaySubtitle)
        assertEquals("Breaking Bad S1E12", episode.copy(episodeNumber = 12).displaySubtitle)
        assertEquals("Breaking Bad", episode.copy(seasonNumber = null, episodeNumber = null).displaySubtitle)
    }

    @Test
    fun mediaShelf_reportsCountsDurationAndMembership() {
        val items = listOf(
            MediaLibraryItem(id = "a", title = "A", durationMillis = 1_000L),
            MediaLibraryItem(id = "b", title = "B", durationMillis = 2_500L),
            MediaLibraryItem(id = "c", title = "C", durationMillis = -5L),
        )
        val shelf = MediaShelf(id = "movies", title = "Movies", kind = MediaShelfKind.MOVIES, items = items)
        assertEquals(3, shelf.size)
        assertEquals(3_500L, shelf.totalDurationMillis)
        assertFalse(shelf.isEmpty)
        assertTrue(shelf.contains("b"))
        assertFalse(shelf.contains("missing"))
        assertTrue(MediaShelf(id = "empty", title = "Empty").isEmpty)
        assertEquals(0L, MediaShelf(id = "empty", title = "Empty").totalDurationMillis)
    }

    // ── Continue Watching merger ─────────────────────────────────────────────

    @Test
    fun continueWatchingMerger_filtersUnstartedFinishedAndOutOfRangeItems() {
        val valid = watchItem("Valid", id = "valid", position = 50, duration = 100, lastPlayed = 100L)
        val notStarted = watchItem("Not Started", id = "not-started", position = 0, duration = 100, lastPlayed = 200L)
        val finished = watchItem("Finished", id = "finished", position = 100, duration = 100, lastPlayed = 300L)
        val almostDone = watchItem("Almost Done", id = "almost", position = 99, duration = 100, lastPlayed = 400L)
        val barelyStarted = watchItem("Barely", id = "barely", position = 5, duration = 1000, lastPlayed = 500L)
        val noDuration = watchItem("No Duration", id = "no-duration", position = 10, duration = 0, lastPlayed = 600L)

        val shelf = ContinueWatchingMerger.mergeItems(
            listOf(valid, notStarted, finished, almostDone, barelyStarted, noDuration),
        )
        assertEquals(MediaShelfKind.CONTINUE_WATCHING, shelf.kind)
        assertEquals("continue-watching", shelf.id)
        assertEquals("Continue Watching", shelf.title)
        assertEquals(listOf("valid"), shelf.items.map { it.id })
        assertEquals(100L, shelf.updatedAtMillis)

        val customThresholds = ContinueWatchingMerger.mergeItems(
            listOf(
                watchItem("Low", id = "low", position = 8, duration = 100, lastPlayed = 10L),
                watchItem("Mid", id = "mid", position = 50, duration = 100, lastPlayed = 20L),
                watchItem("High", id = "high", position = 90, duration = 100, lastPlayed = 30L),
            ),
            minProgress = 0.1f,
            maxProgress = 0.85f,
        )
        assertEquals(listOf("mid"), customThresholds.items.map { it.id })
    }

    @Test
    fun continueWatchingMerger_dedupesAcrossServersByContentAndKeepsNewest() {
        val oldPlex = watchItem(
            title = "The Matrix",
            id = "plex-1",
            position = 80,
            duration = 100,
            lastPlayed = 100L,
            year = 1999,
            serverId = "plex-server",
            serverKind = MediaServerKind.PLEX,
        )
        val newerJellyfin = watchItem(
            title = "the matrix ",
            id = "jelly-1",
            position = 20,
            duration = 100,
            lastPlayed = 200L,
            year = 1999,
            serverId = "jellyfin-server",
            serverKind = MediaServerKind.JELLYFIN,
        )
        val merged = ContinueWatchingMerger.mergeItems(listOf(oldPlex, newerJellyfin))
        assertEquals(1, merged.size)
        assertEquals("jelly-1", merged.items[0].id)
        assertEquals("jellyfin-server", merged.serverId)
        assertEquals(MediaServerKind.JELLYFIN, merged.serverKind)
        assertEquals(200L, merged.updatedAtMillis)

        val tiePosition = ContinueWatchingMerger.mergeItems(
            listOf(
                oldPlex.copy(id = "z", playbackPositionMillis = 30_000L, lastPlayedAtMillis = 500L),
                newerJellyfin.copy(id = "a", playbackPositionMillis = 60_000L, lastPlayedAtMillis = 500L),
            ),
        )
        assertEquals(listOf("a"), tiePosition.items.map { it.id })

        val tieId = ContinueWatchingMerger.mergeItems(
            listOf(
                oldPlex.copy(id = "z", playbackPositionMillis = 50_000L, lastPlayedAtMillis = 500L),
                newerJellyfin.copy(id = "a", playbackPositionMillis = 50_000L, lastPlayedAtMillis = 500L),
            ),
        )
        assertEquals(listOf("a"), tieId.items.map { it.id })

        val noServer = ContinueWatchingMerger.mergeItems(listOf(oldPlex))
        assertEquals("plex-server", noServer.serverId)
        assertEquals(MediaServerKind.PLEX, noServer.serverKind)
    }

    @Test
    fun continueWatchingMerger_keepsDifferentEpisodesSeparateAndMergesSameEpisode() {
        val episodeOnePlex = watchItem(
            title = "Pilot",
            id = "plex-e1",
            position = 50,
            duration = 100,
            lastPlayed = 100L,
            seriesName = "Show",
            season = 1,
            episode = 1,
            serverId = "plex-server",
            serverKind = MediaServerKind.PLEX,
        )
        val episodeOneJellyfin = watchItem(
            title = "Pilot",
            id = "jelly-e1",
            position = 60,
            duration = 100,
            lastPlayed = 300L,
            seriesName = "Show",
            season = 1,
            episode = 1,
            serverId = "jellyfin-server",
            serverKind = MediaServerKind.JELLYFIN,
        )
        val episodeTwo = watchItem(
            title = "Cat's in the Bag",
            id = "plex-e2",
            position = 30,
            duration = 100,
            lastPlayed = 200L,
            seriesName = "Show",
            season = 1,
            episode = 2,
            serverId = "plex-server",
            serverKind = MediaServerKind.PLEX,
        )

        val merged = ContinueWatchingMerger.mergeItems(listOf(episodeOnePlex, episodeOneJellyfin, episodeTwo))
        assertEquals(listOf("jelly-e1", "plex-e2"), merged.items.map { it.id })
        assertNull(merged.serverId)
        assertNull(merged.serverKind)

        assertEquals("pilot|show|1|1", ContinueWatchingMerger.dedupeKey(episodeOnePlex))
        assertEquals(
            "the matrix|1999",
            ContinueWatchingMerger.dedupeKey(
                watchItem(" The   Matrix ", position = 0, duration = 0, lastPlayed = null, year = 1999),
            ),
        )
        assertEquals(
            "episode|",
            ContinueWatchingMerger.dedupeKey(
                watchItem("Episode", position = 0, duration = 0, lastPlayed = null),
            ),
        )
    }

    @Test
    fun continueWatchingMerger_sortsLimitsMergesShelvesAndHonorsNowMillis() {
        val alpha = watchItem("Alpha", id = "alpha", position = 50, duration = 100, lastPlayed = 300L)
        val beta = watchItem("Beta", id = "beta", position = 20, duration = 100, lastPlayed = 500L)
        val gamma = watchItem("Gamma", id = "gamma", position = 30, duration = 100, lastPlayed = null)
        val delta = watchItem("Delta", id = "delta", position = 40, duration = 100, lastPlayed = 500L)

        val full = ContinueWatchingMerger.mergeItems(listOf(alpha, beta, gamma, delta))
        assertEquals(listOf("beta", "delta", "alpha", "gamma"), full.items.map { it.id })
        assertEquals(500L, full.updatedAtMillis)

        val limited = ContinueWatchingMerger.mergeItems(listOf(alpha, beta, gamma, delta), maxItems = 2)
        assertEquals(listOf("beta", "delta"), limited.items.map { it.id })
        assertTrue(ContinueWatchingMerger.mergeItems(listOf(alpha), maxItems = 0).items.isEmpty())
        assertTrue(ContinueWatchingMerger.mergeItems(listOf(alpha), maxItems = -3).items.isEmpty())

        val newerAlpha = alpha.copy(playbackPositionMillis = 70_000L, lastPlayedAtMillis = 900L)
        val shelfOne = MediaShelf(
            id = "s1",
            title = "Plex Continue",
            kind = MediaShelfKind.CONTINUE_WATCHING,
            items = listOf(alpha, beta),
            updatedAtMillis = 10L,
        )
        val shelfTwo = MediaShelf(
            id = "s2",
            title = "Jellyfin Continue",
            kind = MediaShelfKind.CONTINUE_WATCHING,
            items = listOf(newerAlpha, gamma),
            updatedAtMillis = 20L,
        )
        val merged = ContinueWatchingMerger.merge(listOf(shelfOne, shelfTwo))
        assertEquals(listOf("alpha", "beta", "gamma"), merged.items.map { it.id })
        assertEquals(900L, merged.items[0].lastPlayedAtMillis)
        assertEquals(900L, merged.updatedAtMillis)

        val stamped = ContinueWatchingMerger.merge(
            shelves = listOf(shelfOne),
            nowMillis = 9_000L,
        )
        assertEquals(9_000L, stamped.updatedAtMillis)

        val empty = ContinueWatchingMerger.merge(emptyList())
        assertTrue(empty.isEmpty)
        assertNull(empty.serverId)
        assertNull(empty.serverKind)
        assertEquals(0L, empty.updatedAtMillis)
    }

    // ── Search and filters ───────────────────────────────────────────────────

    private val matrix = MediaLibraryItem(
        id = "matrix",
        title = "The Matrix",
        mediaType = MediaItemType.MOVIE,
        serverId = "plex-1",
        serverKind = MediaServerKind.PLEX,
        genres = listOf("Sci-Fi", "Action"),
        year = 1999,
        durationMillis = 136 * 60_000L,
        addedAtMillis = 300L,
        lastPlayedAtMillis = 700L,
        is4k = true,
        isHdr = true,
        hdrFormat = "HDR10",
        rating = 8.7,
        metadata = mapOf("director" to "Wachowskis"),
    )

    private val reloaded = MediaLibraryItem(
        id = "reloaded",
        title = "The Matrix Reloaded",
        mediaType = MediaItemType.MOVIE,
        serverId = "plex-1",
        serverKind = MediaServerKind.PLEX,
        genres = listOf("Sci-Fi", "Action"),
        year = 2003,
        durationMillis = 138 * 60_000L,
        addedAtMillis = 100L,
        resolution = "2160p",
        stereoLayout = Stereo3dLayout.SBS,
        hdrFormat = "HDR10",
        rating = 7.2,
    )

    private val dune = MediaLibraryItem(
        id = "dune",
        title = "Dune",
        mediaType = MediaItemType.MOVIE,
        serverId = "jellyfin-1",
        serverKind = MediaServerKind.JELLYFIN,
        genres = listOf("Sci-Fi", "Adventure"),
        year = 2021,
        durationMillis = 155 * 60_000L,
        addedAtMillis = 500L,
        lastPlayedAtMillis = 600L,
        resolution = "4K",
        is3d = true,
        hdrFormat = "Dolby Vision",
        rating = 8.0,
        metadata = mapOf("studio" to "Legendary"),
    )

    private val pilot = MediaLibraryItem(
        id = "pilot",
        title = "Pilot",
        mediaType = MediaItemType.EPISODE,
        serverId = "emby-1",
        serverKind = MediaServerKind.EMBY,
        genres = listOf("Drama", "Crime"),
        year = 2008,
        durationMillis = 58 * 60_000L,
        addedAtMillis = 400L,
        resolution = "1080p",
        rating = 9.5,
        seriesName = "Breaking Bad",
        seasonNumber = 1,
        episodeNumber = 1,
    )

    private val stereoFilm = MediaLibraryItem(
        id = "stereo-film",
        title = "Some 3D Film",
        mediaType = MediaItemType.MOVIE,
        serverId = "plex-1",
        serverKind = MediaServerKind.PLEX,
        genres = listOf("Action"),
        year = 2010,
        durationMillis = 90 * 60_000L,
        addedAtMillis = 200L,
        resolution = "1080p",
        stereoLayout = Stereo3dLayout.OU,
    )

    private val untitled = MediaLibraryItem(
        id = "untitled",
        title = "Untitled",
        mediaType = MediaItemType.OTHER,
        serverId = "plex-1",
        serverKind = MediaServerKind.PLEX,
        addedAtMillis = 50L,
    )

    private val library = listOf(matrix, reloaded, dune, pilot, stereoFilm, untitled)

    @Test
    fun mediaLibrarySearch_matchesTitleSeriesGenreYearAndMetadata() {
        val matrixResults = MediaLibrarySearch.search(library, "matrix")
        assertEquals(listOf("matrix", "reloaded"), matrixResults.map { it.id })

        assertEquals(listOf("reloaded"), MediaLibrarySearch.search(library, "  RELOADED  ").map { it.id })
        assertEquals(listOf("reloaded"), MediaLibrarySearch.search(library, "matrix 2003").map { it.id })
        assertEquals(listOf("dune"), MediaLibrarySearch.search(library, "dune").map { it.id })
        assertEquals(listOf("pilot"), MediaLibrarySearch.search(library, "breaking bad").map { it.id })
        assertEquals(listOf("matrix"), MediaLibrarySearch.search(library, "wachowskis").map { it.id })
        assertEquals(listOf("dune"), MediaLibrarySearch.search(library, "legendary").map { it.id })
        assertEquals(setOf("matrix", "reloaded", "dune"), MediaLibrarySearch.search(library, "sci-fi").map { it.id }.toSet())
        assertTrue(MediaLibrarySearch.search(library, "godzilla").isEmpty())
        assertTrue(MediaLibrarySearch.search(library, "matrix 2021").isEmpty())
    }

    @Test
    fun mediaLibrarySearch_filtersGenre4k3dHdrAndCombinations() {
        assertEquals(
            setOf("matrix", "reloaded", "dune"),
            MediaLibrarySearch.search(library, query = "", genre = "sci-fi").map { it.id }.toSet(),
        )
        assertEquals(
            setOf("matrix", "reloaded", "stereo-film"),
            MediaLibrarySearch.search(library, query = "", genre = "ACTION").map { it.id }.toSet(),
        )
        assertTrue(MediaLibrarySearch.search(library, query = "", genre = "Sci").isEmpty())

        assertEquals(
            setOf("matrix", "reloaded", "dune"),
            MediaLibrarySearch.search(library, query = "", only4k = true).map { it.id }.toSet(),
        )
        assertEquals(
            setOf("reloaded", "dune", "stereo-film"),
            MediaLibrarySearch.search(library, query = "", only3d = true).map { it.id }.toSet(),
        )
        assertEquals(
            setOf("matrix", "reloaded", "dune"),
            MediaLibrarySearch.search(library, query = "", onlyHdr = true).map { it.id }.toSet(),
        )
        assertEquals(
            setOf("reloaded", "dune"),
            MediaLibrarySearch.search(library, query = "", only4k = true, only3d = true).map { it.id }.toSet(),
        )
        assertEquals(
            listOf("dune"),
            MediaLibrarySearch.search(library, query = "dune", only3d = true, onlyHdr = true).map { it.id },
        )
        assertEquals(
            setOf("matrix", "reloaded", "dune"),
            MediaLibrarySearch.search(
                library,
                query = "",
                genre = "sci-fi",
                only4k = true,
                onlyHdr = true,
            ).map { it.id }.toSet(),
        )
    }

    @Test
    fun mediaLibrarySearch_filtersTypeServerYearRatingAndLimit() {
        assertEquals(
            setOf("matrix", "reloaded", "dune", "stereo-film"),
            MediaLibrarySearch.search(library, query = "", type = MediaItemType.MOVIE).map { it.id }.toSet(),
        )
        assertEquals(listOf("pilot"), MediaLibrarySearch.search(library, query = "", type = MediaItemType.EPISODE).map { it.id })
        assertTrue(MediaLibrarySearch.search(library, query = "", type = MediaItemType.SHOW).isEmpty())

        assertEquals(
            setOf("matrix", "reloaded", "stereo-film", "untitled"),
            MediaLibrarySearch.filter(library, MediaLibraryFilter(serverId = "plex-1")).map { it.id }.toSet(),
        )
        assertEquals(
            setOf("reloaded", "pilot", "stereo-film"),
            MediaLibrarySearch.filter(library, MediaLibraryFilter(minYear = 2000, maxYear = 2015)).map { it.id }.toSet(),
        )
        assertEquals(
            setOf("matrix", "pilot"),
            MediaLibrarySearch.filter(library, MediaLibraryFilter(minRating = 8.5)).map { it.id }.toSet(),
        )

        val limited = MediaLibrarySearch.filter(
            library,
            MediaLibraryFilter(sortBy = MediaSortOrder.TITLE, limit = 2),
        )
        assertEquals(listOf("dune", "pilot"), limited.map { it.id })
        assertTrue(MediaLibrarySearch.filter(library, MediaLibraryFilter(limit = 0)).isEmpty())
        assertTrue(MediaLibrarySearch.filter(library, MediaLibraryFilter(limit = -1)).isEmpty())
        assertEquals(6, MediaLibrarySearch.search(library, query = "").size)
    }

    @Test
    fun mediaLibrarySearch_supportsAllSortOrders() {
        fun ids(order: MediaSortOrder): List<String> =
            MediaLibrarySearch.filter(library, MediaLibraryFilter(sortBy = order)).map { it.id }

        assertEquals(
            listOf("dune", "pilot", "stereo-film", "matrix", "reloaded", "untitled"),
            ids(MediaSortOrder.TITLE),
        )
        assertEquals(
            listOf("dune", "stereo-film", "pilot", "reloaded", "matrix", "untitled"),
            ids(MediaSortOrder.YEAR_DESC),
        )
        assertEquals(
            listOf("pilot", "matrix", "dune", "reloaded", "stereo-film", "untitled"),
            ids(MediaSortOrder.RATING_DESC),
        )
        assertEquals(
            listOf("dune", "pilot", "matrix", "stereo-film", "reloaded", "untitled"),
            ids(MediaSortOrder.RECENTLY_ADDED),
        )
        assertEquals(
            listOf("matrix", "dune", "pilot", "stereo-film", "reloaded", "untitled"),
            ids(MediaSortOrder.LAST_PLAYED),
        )
        assertEquals(
            listOf("dune", "pilot", "stereo-film", "matrix", "reloaded", "untitled"),
            ids(MediaSortOrder.RELEVANCE),
        )
    }

    // ── Observable discovery store ───────────────────────────────────────────

    @Test
    fun discoveryStore_mergesByStableIdSortsAndTracksStateFlow() {
        val plex = server(
            id = "plex:192.168.1.20:32400",
            name = "Zeta Plex",
            kind = MediaServerKind.PLEX,
            host = "192.168.1.20",
            port = 32400,
            lastSeenAtMillis = 100L,
            metadata = mapOf("old" to "keep"),
        )
        val dlna = server(
            id = "dlna:192.168.1.40:8200",
            name = "Alpha DLNA",
            kind = MediaServerKind.DLNA,
            host = "192.168.1.40",
            port = 8200,
            lastSeenAtMillis = 100L,
        )
        val jellyfin = server(
            id = "jellyfin:192.168.1.30:8096",
            name = "Mid Jellyfin",
            kind = MediaServerKind.JELLYFIN,
            host = "192.168.1.30",
            port = 8096,
            lastSeenAtMillis = 100L,
        )

        val store = MediaServerDiscoveryStore()
        assertTrue(store.servers.value.isEmpty())
        val inserted = store.upsert(listOf(dlna, plex, jellyfin))
        assertEquals(listOf("plex:192.168.1.20:32400", "jellyfin:192.168.1.30:8096", "dlna:192.168.1.40:8200"), inserted.map { it.id })
        assertEquals(inserted, store.servers.value)

        val sparseUpdate = plex.copy(
            name = " ",
            modelName = null,
            location = null,
            lastSeenAtMillis = 250L,
            metadata = mapOf("new" to "added"),
        )
        val updated = store.upsert(listOf(sparseUpdate))
        val mergedPlex = updated.first { it.id == plex.id }
        assertEquals("Zeta Plex", mergedPlex.name)
        assertEquals(plex.host, mergedPlex.host)
        assertEquals(32400, mergedPlex.port)
        assertEquals(250L, mergedPlex.lastSeenAtMillis)
        assertEquals(mapOf("old" to "keep", "new" to "added"), mergedPlex.metadata)
        assertEquals(3, updated.size)

        val samePlexName = server(
            id = "plex:192.168.1.21:32400",
            name = "Alpha Plex",
            kind = MediaServerKind.PLEX,
            host = "192.168.1.21",
            port = 32400,
        )
        val sorted = store.upsert(listOf(samePlexName))
        assertEquals("plex:192.168.1.21:32400", sorted[0].id)
        assertEquals("plex:192.168.1.20:32400", sorted[1].id)

        assertTrue(store.remove(plex.id))
        assertFalse(store.remove(plex.id))
        assertEquals(3, store.servers.value.size)
        store.clear()
        assertTrue(store.servers.value.isEmpty())

        val seeded = MediaServerDiscoveryStore(listOf(dlna, plex))
        assertEquals(2, seeded.servers.value.size)
        assertEquals(MediaServerKind.PLEX, seeded.servers.value.first().kind)
    }
}

private fun noHostGdm(): String =
    "<MediaContainer friendlyName=\"No Host\">" +
        "<Device name=\"No Host\" product=\"Plex Media Server\"/>" +
        "</MediaContainer>"

private fun server(
    id: String = "plex:192.168.1.20:32400",
    name: String = "Test Server",
    kind: MediaServerKind = MediaServerKind.PLEX,
    host: String = "192.168.1.20",
    port: Int = 32400,
    scheme: String = "http",
    path: String = "",
    location: String? = null,
    modelName: String? = null,
    manufacturer: String? = null,
    udn: String? = null,
    discoveryProtocol: DiscoveryProtocol = DiscoveryProtocol.SSDP,
    lastSeenAtMillis: Long = 0L,
    metadata: Map<String, String> = emptyMap(),
): DiscoveredMediaServer = DiscoveredMediaServer(
    id = id,
    name = name,
    kind = kind,
    host = host,
    port = port,
    scheme = scheme,
    path = path,
    location = location,
    modelName = modelName,
    manufacturer = manufacturer,
    udn = udn,
    discoveryProtocol = discoveryProtocol,
    lastSeenAtMillis = lastSeenAtMillis,
    metadata = metadata,
)

private fun watchItem(
    title: String,
    id: String = title.lowercase(),
    position: Long,
    duration: Long,
    lastPlayed: Long?,
    year: Int? = null,
    serverId: String = "plex-server",
    serverKind: MediaServerKind? = MediaServerKind.PLEX,
    seriesName: String? = null,
    season: Int? = null,
    episode: Int? = null,
): MediaLibraryItem = MediaLibraryItem(
    id = id,
    title = title,
    mediaType = if (seriesName != null) MediaItemType.EPISODE else MediaItemType.MOVIE,
    serverId = serverId,
    serverKind = serverKind,
    year = year,
    durationMillis = duration * 1000L,
    playbackPositionMillis = position * 1000L,
    lastPlayedAtMillis = lastPlayed,
    seriesName = seriesName,
    seasonNumber = season,
    episodeNumber = episode,
)
