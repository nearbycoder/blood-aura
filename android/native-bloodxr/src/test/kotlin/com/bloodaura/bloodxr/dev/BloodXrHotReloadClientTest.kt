package com.bloodaura.bloodxr.dev

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrHotReloadClientTest {

    private fun wasmBytes(payload: ByteArray = byteArrayOf(0x01, 0x02, 0x03, 0x04)): ByteArray =
        WasmBinary.MAGIC + byteArrayOf(0x01, 0x00, 0x00, 0x00) + payload

    private fun splitChunks(bytes: ByteArray, chunkSize: Int): List<ByteArray> {
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + chunkSize, bytes.size)
            chunks += bytes.copyOfRange(offset, end)
            offset = end
        }
        return chunks
    }

    private fun binaryReady(
        buildSeq: Long,
        bytes: ByteArray,
        chunkCount: Int,
        worldId: String = "aura-hub",
        sha256Hex: String = HotReloadCrypto.sha256Hex(bytes),
    ): HotReloadMessage.BinaryReady = HotReloadMessage.BinaryReady(
        worldId = worldId,
        buildSeq = buildSeq,
        sha256Hex = sha256Hex,
        byteSize = bytes.size,
        chunkCount = chunkCount,
    )

    private class FakeClock(start: Long = 1_000L) {
        var current: Long = start

        fun now(): Long = current

        fun advance(deltaMs: Long) {
            current += deltaMs
        }
    }

    private class FakeWorldLoader(
        var outcome: (String, Long, ByteArray) -> WorldBootOutcome = { _, _, _ ->
            WorldBootOutcome.Booted(handle = 1L)
        },
        var onBoot: (String, Long, ByteArray) -> Unit = { _, _, _ -> },
    ) : BloodXrWorldLoader {
        val booted = mutableListOf<Triple<String, Long, ByteArray>>()
        val destroyed = mutableListOf<Long>()
        var destroyError: RuntimeException? = null

        override fun boot(worldId: String, buildSeq: Long, wasm: ByteArray): WorldBootOutcome {
            booted += Triple(worldId, buildSeq, wasm)
            onBoot(worldId, buildSeq, wasm)
            return outcome(worldId, buildSeq, wasm)
        }

        override fun destroy(handle: Long) {
            destroyError?.let { throw it }
            destroyed += handle
        }
    }

    private fun captureMessages(): Pair<HotReloadFrameSink, MutableList<HotReloadMessage>> {
        val messages = mutableListOf<HotReloadMessage>()
        val sink = HotReloadFrameSink { frame -> messages += HotReloadWire.decode(frame) }
        return sink to messages
    }

    private fun newClient(
        clock: FakeClock = FakeClock(),
        loader: BloodXrWorldLoader = FakeWorldLoader(),
        sink: HotReloadFrameSink = HotReloadFrameSink { },
        config: HotReloadClientConfig = HotReloadClientConfig(worldId = "aura-hub"),
        reassembler: WasmChunkReassembler? = null,
    ): BloodXrHotReloadClient {
        return if (reassembler == null) {
            BloodXrHotReloadClient(
                config = config,
                worldLoader = loader,
                clockMs = clock::now,
                sink = sink,
            )
        } else {
            BloodXrHotReloadClient(
                config = config,
                worldLoader = loader,
                clockMs = clock::now,
                sink = sink,
                reassembler = reassembler,
                swapper = AtomicWorldSwapper(config.maxBinaryBytes, clock::now),
                backoff = ExponentialBackoff(config.reconnect),
            )
        }
    }

    private fun connectedClient(
        worldId: String = "aura-hub",
        clock: FakeClock = FakeClock(),
        loader: BloodXrWorldLoader = FakeWorldLoader(),
        sink: HotReloadFrameSink = HotReloadFrameSink { },
    ): BloodXrHotReloadClient {
        val client = newClient(
            clock = clock,
            loader = loader,
            sink = sink,
            config = HotReloadClientConfig(worldId = worldId),
        )
        assertTrue(client.connect("ws://192.168.1.42:8765"))
        assertTrue(client.onTransportConnected())
        return client
    }

    private fun feedBuild(
        client: BloodXrHotReloadClient,
        worldId: String,
        buildSeq: Long,
        bytes: ByteArray,
        chunkSize: Int = 4,
        reversed: Boolean = false,
        sha256Hex: String = HotReloadCrypto.sha256Hex(bytes),
    ): HotReloadErrorReport? {
        var report = client.handleMessage(HotReloadMessage.BuildStarted(worldId, buildSeq))
        if (report != null) return report
        val chunks = splitChunks(bytes, chunkSize)
        report = client.handleMessage(
            binaryReady(buildSeq, bytes, chunks.size, worldId, sha256Hex),
        )
        if (report != null) return report
        val order = if (reversed) chunks.indices.reversed() else chunks.indices
        for (index in order) {
            val chunkReport = client.handleMessage(
                HotReloadMessage.BinaryChunk(buildSeq, index, chunks[index]),
            )
            if (chunkReport != null) report = chunkReport
        }
        return report
    }

    // ---------------------------------------------------------------- wire codec

    @Test
    fun wire_helloRoundTrip() {
        val message = HotReloadMessage.Hello("blood-hunt", abiVersion = 1, protocolVersion = 1)
        val decoded = HotReloadWire.decode(HotReloadWire.encode(message))
        assertEquals(message, decoded)
    }

    @Test
    fun wire_buildStartedRoundTrip() {
        val message = HotReloadMessage.BuildStarted("veinshot", 42L)
        val decoded = HotReloadWire.decode(HotReloadWire.encode(message))
        assertEquals(message, decoded)
    }

    @Test
    fun wire_binaryReadyRoundTrip() {
        val message = HotReloadMessage.BinaryReady(
            worldId = "aura-hub",
            buildSeq = 9L,
            sha256Hex = HotReloadCrypto.sha256Hex(byteArrayOf(1, 2, 3)),
            byteSize = 4096,
            chunkCount = 8,
        )
        val decoded = HotReloadWire.decode(HotReloadWire.encode(message))
        assertEquals(message, decoded)
    }

    @Test
    fun wire_binaryChunkRoundTrip() {
        val payload = ByteArray(257) { index -> (index % 251).toByte() }
        val message = HotReloadMessage.BinaryChunk(buildSeq = 7L, chunkIndex = 3, payload = payload)
        val decoded = HotReloadWire.decode(HotReloadWire.encode(message)) as HotReloadMessage.BinaryChunk
        assertEquals(7L, decoded.buildSeq)
        assertEquals(3, decoded.chunkIndex)
        assertArrayEquals(payload, decoded.payload)
    }

    @Test
    fun wire_buildErrorRoundTrip() {
        val message = HotReloadMessage.BuildError(
            worldId = "mechanic-vr",
            compilerOutput = "error[E0425]: cannot find value `torque`\n  --> world.blood:42:9\n  \"quoted\" ✓",
        )
        val decoded = HotReloadWire.decode(HotReloadWire.encode(message))
        assertEquals(message, decoded)
    }

    @Test
    fun wire_ackRoundTrip() {
        val message = HotReloadMessage.Ack(buildSeq = 12L, reloadMs = 87)
        val decoded = HotReloadWire.decode(HotReloadWire.encode(message))
        assertEquals(message, decoded)
    }

    @Test
    fun wire_pingAndPongRoundTrip() {
        assertEquals(HotReloadMessage.Ping, HotReloadWire.decode(HotReloadWire.encode(HotReloadMessage.Ping)))
        assertEquals(HotReloadMessage.Pong, HotReloadWire.decode(HotReloadWire.encode(HotReloadMessage.Pong)))
    }

    @Test
    fun wire_frameHeaderLayout() {
        val frame = HotReloadWire.encode(HotReloadMessage.Ping)
        assertEquals('B'.code.toByte(), frame[0])
        assertEquals('X'.code.toByte(), frame[1])
        assertEquals('R'.code.toByte(), frame[2])
        assertEquals('H'.code.toByte(), frame[3])
        assertEquals(HotReloadWire.TYPE_PING.toByte(), frame[4])
        assertEquals(HotReloadWire.HEADER_BYTES, frame.size)
        val pong = HotReloadWire.encode(HotReloadMessage.Pong)
        assertEquals(HotReloadWire.TYPE_PONG.toByte(), pong[4])
        assertEquals(0, pong[5].toInt())
        assertEquals(0, pong[8].toInt())
    }

    @Test
    fun wire_decodeRejectsBadMagic() {
        val frame = HotReloadWire.encode(HotReloadMessage.Ping)
        frame[0] = 0
        val error = assertThrows(HotReloadProtocolException::class.java) {
            HotReloadWire.decode(frame)
        }
        assertTrue(error.message!!.contains("magic"))
    }

    @Test
    fun wire_decodeRejectsTruncatedHeader() {
        assertThrows(HotReloadProtocolException::class.java) {
            HotReloadWire.decode(byteArrayOf(0x42, 0x58, 0x52))
        }
    }

    @Test
    fun wire_decodeRejectsUnknownType() {
        val frame = HotReloadWire.encode(HotReloadMessage.Ping)
        frame[4] = 99
        val error = assertThrows(HotReloadProtocolException::class.java) {
            HotReloadWire.decode(frame)
        }
        assertTrue(error.message!!.contains("Unknown"))
    }

    @Test
    fun wire_decodeRejectsLengthMismatch() {
        val frame = HotReloadWire.encode(HotReloadMessage.Ping) + byteArrayOf(0x00)
        val error = assertThrows(HotReloadProtocolException::class.java) {
            HotReloadWire.decode(frame)
        }
        assertTrue(error.message!!.contains("declares"))
    }

    @Test
    fun wire_decodeRejectsOversizedDeclaredPayload() {
        val frame = byteArrayOf(
            0x42, 0x58, 0x52, 0x48,
            HotReloadWire.TYPE_PING.toByte(),
            0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        )
        assertThrows(HotReloadProtocolException::class.java) {
            HotReloadWire.decode(frame)
        }
    }

    @Test
    fun wire_decodeRejectsTruncatedPayload() {
        val frame = byteArrayOf(
            0x42, 0x58, 0x52, 0x48,
            HotReloadWire.TYPE_HELLO.toByte(),
            0x00, 0x00, 0x00, 0x03,
            0x00, 0x00, 0x00,
        )
        val error = assertThrows(HotReloadProtocolException::class.java) {
            HotReloadWire.decode(frame)
        }
        assertTrue(error.message!!.contains("truncated"))
    }

    @Test
    fun wire_decodeRejectsTrailingBytes() {
        val encoded = HotReloadWire.encode(HotReloadMessage.Hello("w"))
        val bodyLength = encoded.size - HotReloadWire.HEADER_BYTES + 1
        val frame = ByteArray(HotReloadWire.HEADER_BYTES + bodyLength)
        encoded.copyInto(frame, 0, 0, HotReloadWire.HEADER_BYTES)
        encoded.copyInto(frame, HotReloadWire.HEADER_BYTES, HotReloadWire.HEADER_BYTES, encoded.size)
        frame[HotReloadWire.HEADER_BYTES + bodyLength - 1] = 0x7F
        frame[8] = bodyLength.toByte()
        frame[7] = (bodyLength ushr 8).toByte()
        frame[6] = (bodyLength ushr 16).toByte()
        frame[5] = (bodyLength ushr 24).toByte()
        val error = assertThrows(HotReloadProtocolException::class.java) {
            HotReloadWire.decode(frame)
        }
        assertTrue(error.message!!.contains("trailing"))
    }

    @Test
    fun wire_binaryChunkEqualityIsContentBased() {
        val first = HotReloadMessage.BinaryChunk(1L, 2, byteArrayOf(1, 2, 3))
        val second = HotReloadMessage.BinaryChunk(1L, 2, byteArrayOf(1, 2, 3))
        val different = HotReloadMessage.BinaryChunk(1L, 2, byteArrayOf(1, 2, 4))
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertFalse(first == different)
    }

    @Test
    fun wire_largeChunkRoundTrip() {
        val payload = ByteArray(128 * 1024) { index -> (index * 31 % 251).toByte() }
        val message = HotReloadMessage.BinaryChunk(5L, 0, payload)
        val decoded = HotReloadWire.decode(HotReloadWire.encode(message)) as HotReloadMessage.BinaryChunk
        assertArrayEquals(payload, decoded.payload)
    }

    // ---------------------------------------------------------------- LAN guard

    @Test
    fun lanGuard_allowsRfc1918PrivateAddresses() {
        for (host in listOf(
            "192.168.0.1",
            "192.168.255.254",
            "10.0.0.1",
            "10.255.255.255",
            "172.16.0.1",
            "172.31.255.255",
        )) {
            assertTrue("expected LAN host $host", LanEndpointGuard.isLanHost(host))
            val result = LanEndpointGuard.validate("ws://$host:8765")
            assertTrue(result is LanEndpointResult.Allowed)
        }
    }

    @Test
    fun lanGuard_allowsLoopbackAndLocalhost() {
        assertTrue(LanEndpointGuard.isLanHost("127.0.0.1"))
        assertTrue(LanEndpointGuard.isLanHost("localhost"))
        assertTrue(LanEndpointGuard.isLanHost("LOCALHOST"))
        val local = LanEndpointGuard.parseOrNull("localhost:8765")
        assertEquals(LanEndpoint("localhost", 8765, null), local)
        val loopback = LanEndpointGuard.parseOrNull("ws://127.0.0.1:9001")
        assertEquals(LanEndpoint("127.0.0.1", 9001, "ws"), loopback)
    }

    @Test
    fun lanGuard_rejectsPublicAndBoundaryAddresses() {
        for (host in listOf(
            "8.8.8.8",
            "1.1.1.1",
            "172.15.255.255",
            "172.32.0.1",
            "192.169.1.1",
            "127.0.0.2",
            "0.0.0.0",
            "224.0.0.1",
            "169.254.1.1",
        )) {
            assertFalse("expected public/non-allowed host $host", LanEndpointGuard.isLanHost(host))
            val result = LanEndpointGuard.validate("ws://$host:8765")
            assertTrue("$host should be rejected", result is LanEndpointResult.Rejected)
            assertEquals(HotReloadErrorCodes.HOST_NOT_LAN, (result as LanEndpointResult.Rejected).code)
        }
    }

    @Test
    fun lanGuard_rejectsHostnamesAndLookalikes() {
        for (endpoint in listOf(
            "example.com:8765",
            "192.168.1.4.evil.com:8765",
            "localhost.evil.com:8765",
            "10.0.0.1.nip.io:8765",
        )) {
            val result = LanEndpointGuard.validate(endpoint)
            assertTrue("$endpoint should be rejected", result is LanEndpointResult.Rejected)
            assertEquals(HotReloadErrorCodes.HOST_NOT_LAN, (result as LanEndpointResult.Rejected).code)
        }
    }

    @Test
    fun lanGuard_rejectsCredentialsAndIpv6() {
        val credentials = LanEndpointGuard.validate("ws://user@192.168.1.4:8765")
        assertEquals(HotReloadErrorCodes.CREDENTIALS_NOT_ALLOWED, (credentials as LanEndpointResult.Rejected).code)
        val ipv6 = LanEndpointGuard.validate("ws://[::1]:8765")
        assertEquals(HotReloadErrorCodes.IPV6_NOT_ALLOWED, (ipv6 as LanEndpointResult.Rejected).code)
        val rawIpv6 = LanEndpointGuard.validate("fe80::1:8765")
        assertEquals(HotReloadErrorCodes.IPV6_NOT_ALLOWED, (rawIpv6 as LanEndpointResult.Rejected).code)
    }

    @Test
    fun lanGuard_rejectsBadSchemesPortsAndOctets() {
        val scheme = LanEndpointGuard.validate("ftp://192.168.1.4:8765")
        assertEquals(HotReloadErrorCodes.UNSUPPORTED_SCHEME, (scheme as LanEndpointResult.Rejected).code)
        for (endpoint in listOf("192.168.1.4:0", "192.168.1.4:65536", "192.168.1.4:abc", "192.168.1.4:")) {
            val result = LanEndpointGuard.validate(endpoint)
            assertEquals(
                "$endpoint should have invalid port",
                HotReloadErrorCodes.INVALID_PORT,
                (result as LanEndpointResult.Rejected).code,
            )
        }
        val leadingZero = LanEndpointGuard.validate("http://192.168.01.4:8765")
        assertTrue(leadingZero is LanEndpointResult.Rejected)
        val empty = LanEndpointGuard.validate("   ")
        assertEquals(HotReloadErrorCodes.INVALID_ENDPOINT, (empty as LanEndpointResult.Rejected).code)
        val onlyHost = LanEndpointGuard.validate("ws://")
        assertEquals(HotReloadErrorCodes.INVALID_ENDPOINT, (onlyHost as LanEndpointResult.Rejected).code)
    }

    @Test
    fun lanGuard_parsesWssPathAndDefaultPort() {
        val parsed = LanEndpointGuard.parseOrNull("wss://192.168.1.5/live/reload?world=aura-hub")
        assertEquals(LanEndpoint("192.168.1.5", 8765, "wss"), parsed)
        assertEquals("wss://192.168.1.5:8765", parsed!!.toUri())
        assertEquals("192.168.1.5:8765", parsed.authority)
        assertEquals(LanEndpoint("192.168.1.9", 9000, null), LanEndpointGuard.parseOrNull("192.168.1.9:9000"))
        assertNull(LanEndpointGuard.parseOrNull("8.8.4.4:9000"))
    }

    // ---------------------------------------------------------------- wasm + sha

    @Test
    fun wasmMagic_validatesHeaderAndShortInput() {
        assertTrue(WasmBinary.hasValidMagic(wasmBytes()))
        assertTrue(WasmBinary.hasValidMagic(WasmBinary.MAGIC.copyOf(4)))
        assertFalse(WasmBinary.hasValidMagic(byteArrayOf(0, 0x61, 0x73)))
        assertFalse(WasmBinary.hasValidMagic(byteArrayOf(0x7F, 0x45, 0x4C, 0x46)))
        assertFalse(WasmBinary.hasValidMagic(ByteArray(0)))
    }

    @Test
    fun sha256_isDeterministicLowercaseAndValidated() {
        val digest = HotReloadCrypto.sha256Hex("abc".toByteArray())
        assertEquals(64, digest.length)
        assertTrue(digest.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(digest, HotReloadCrypto.sha256Hex("abc".toByteArray()))
        assertFalse(digest == HotReloadCrypto.sha256Hex("abd".toByteArray()))
        assertTrue(HotReloadCrypto.isValidSha256Hex(digest))
        assertTrue(HotReloadCrypto.isValidSha256Hex(digest.uppercase()))
        assertFalse(HotReloadCrypto.isValidSha256Hex(digest.dropLast(1)))
        assertFalse(HotReloadCrypto.isValidSha256Hex("z".repeat(64)))
    }

    // ---------------------------------------------------------------- reassembler

    @Test
    fun reassembler_reassemblesInOrderAndInvokesCallbackOnce() {
        val bytes = wasmBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val chunks = splitChunks(bytes, 3)
        val verified = mutableListOf<ReassembledWasm>()
        val reassembler = WasmChunkReassembler()
        reassembler.onVerified = { verified += it }

        val ready = reassembler.begin(binaryReady(3L, bytes, chunks.size))
        assertTrue(ready is ReassemblyResult.Ready)
        assertEquals(3L, reassembler.activeBuildSeq)
        for (index in chunks.indices) {
            val result = reassembler.accept(HotReloadMessage.BinaryChunk(3L, index, chunks[index]))
            if (index < chunks.lastIndex) {
                assertTrue(result is ReassemblyResult.Progress)
            } else {
                val complete = result as ReassemblyResult.Complete
                assertEquals(3L, complete.wasm.buildSeq)
                assertArrayEquals(bytes, complete.wasm.bytes)
                assertEquals(HotReloadCrypto.sha256Hex(bytes), complete.wasm.sha256Hex)
                assertEquals("aura-hub", complete.wasm.worldId)
            }
        }
        assertEquals(1, verified.size)
        assertArrayEquals(bytes, verified.single().bytes)
        assertNull(reassembler.activeBuildSeq)
        assertFalse(reassembler.isActive)
    }

    @Test
    fun reassembler_reassemblesOutOfOrderChunks() {
        val bytes = wasmBytes(byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1))
        val chunks = splitChunks(bytes, 3)
        val reassembler = WasmChunkReassembler()
        reassembler.begin(binaryReady(11L, bytes, chunks.size))
        var completed: ReassembledWasm? = null
        for (index in listOf(2, 0, 4, 1, 5, 3)) {
            val result = reassembler.accept(HotReloadMessage.BinaryChunk(11L, index, chunks[index]))
            if (result is ReassemblyResult.Complete) completed = result.wasm
        }
        assertNotNull(completed)
        assertArrayEquals(bytes, completed!!.bytes)
    }

    @Test
    fun reassembler_toleratesIdenticalDuplicateChunks() {
        val bytes = wasmBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val chunks = splitChunks(bytes, 4)
        val reassembler = WasmChunkReassembler()
        reassembler.begin(binaryReady(2L, bytes, chunks.size))
        val first = reassembler.accept(HotReloadMessage.BinaryChunk(2L, 0, chunks[0]))
        assertEquals(1, (first as ReassemblyResult.Progress).chunksReceived)
        val duplicate = reassembler.accept(HotReloadMessage.BinaryChunk(2L, 0, chunks[0]))
        val dup = duplicate as ReassemblyResult.Duplicate
        assertEquals(0, dup.chunkIndex)
        assertEquals(1, dup.chunksReceived)
        assertEquals(chunks[0].size, dup.bytesReceived)
        var complete: ReassemblyResult.Complete? = null
        for (index in 1 until chunks.size) {
            val result = reassembler.accept(HotReloadMessage.BinaryChunk(2L, index, chunks[index]))
            if (result is ReassemblyResult.Complete) complete = result
        }
        assertNotNull(complete)
        assertArrayEquals(bytes, complete!!.wasm.bytes)
    }

    @Test
    fun reassembler_rejectsConflictingDuplicateAndAborts() {
        val bytes = wasmBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val chunks = splitChunks(bytes, 4)
        val reassembler = WasmChunkReassembler()
        reassembler.begin(binaryReady(2L, bytes, chunks.size))
        reassembler.accept(HotReloadMessage.BinaryChunk(2L, 0, chunks[0]))
        val conflicting = reassembler.accept(
            HotReloadMessage.BinaryChunk(2L, 0, chunks[0].copyOf().also { it[0] = (it[0] + 1).toByte() }),
        )
        val rejected = conflicting as ReassemblyResult.Rejected
        assertEquals(ReassemblyErrorCode.CONFLICTING_DUPLICATE, rejected.code)
        assertNull(reassembler.activeBuildSeq)
        val afterAbort = reassembler.accept(HotReloadMessage.BinaryChunk(2L, 1, chunks[1]))
        assertEquals(
            ReassemblyErrorCode.UNKNOWN_BUILD,
            (afterAbort as ReassemblyResult.Rejected).code,
        )
    }

    @Test
    fun reassembler_rejectsShaMismatchWithoutCallback() {
        val bytes = wasmBytes(byteArrayOf(1, 2, 3, 4))
        val chunks = splitChunks(bytes, 4)
        var callbacks = 0
        val reassembler = WasmChunkReassembler()
        reassembler.onVerified = { callbacks++ }
        val wrongSha = HotReloadCrypto.sha256Hex(byteArrayOf(9, 9, 9))
        reassembler.begin(binaryReady(4L, bytes, chunks.size, sha256Hex = wrongSha))
        var last: ReassemblyResult? = null
        for (index in chunks.indices) {
            last = reassembler.accept(HotReloadMessage.BinaryChunk(4L, index, chunks[index]))
        }
        assertEquals(ReassemblyErrorCode.SHA256_MISMATCH, (last as ReassemblyResult.Rejected).code)
        assertEquals(0, callbacks)
        assertNull(reassembler.activeBuildSeq)
    }

    @Test
    fun reassembler_rejectsInvalidWasmMagicWithoutCallback() {
        val bytes = byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 1, 2, 3, 4, 5, 6)
        val chunks = splitChunks(bytes, 4)
        var callbacks = 0
        val reassembler = WasmChunkReassembler()
        reassembler.onVerified = { callbacks++ }
        reassembler.begin(binaryReady(5L, bytes, chunks.size))
        var last: ReassemblyResult? = null
        for (index in chunks.indices) {
            last = reassembler.accept(HotReloadMessage.BinaryChunk(5L, index, chunks[index]))
        }
        assertEquals(ReassemblyErrorCode.INVALID_WASM_MAGIC, (last as ReassemblyResult.Rejected).code)
        assertEquals(0, callbacks)
    }

    @Test
    fun reassembler_rejectsDeclaredSizeOver16MbGuard() {
        val reassembler = WasmChunkReassembler()
        assertEquals(16 * 1024 * 1024, HotReloadProtocol.MAX_WASM_BYTES)
        val ready = HotReloadMessage.BinaryReady(
            worldId = "aura-hub",
            buildSeq = 1L,
            sha256Hex = "a".repeat(64),
            byteSize = HotReloadProtocol.MAX_WASM_BYTES + 1,
            chunkCount = 1,
        )
        val result = reassembler.begin(ready) as ReassemblyResult.Rejected
        assertEquals(ReassemblyErrorCode.SIZE_LIMIT_EXCEEDED, result.code)
        assertNull(reassembler.activeBuildSeq)
    }

    @Test
    fun reassembler_rejectsAccumulatedChunkOverflowGuard() {
        val reassembler = WasmChunkReassembler(maxBinaryBytes = 16)
        val ready = HotReloadMessage.BinaryReady(
            worldId = "aura-hub",
            buildSeq = 1L,
            sha256Hex = "b".repeat(64),
            byteSize = 16,
            chunkCount = 1,
        )
        assertTrue(reassembler.begin(ready) is ReassemblyResult.Ready)
        val result = reassembler.accept(
            HotReloadMessage.BinaryChunk(1L, 0, ByteArray(17) { 1 }),
        ) as ReassemblyResult.Rejected
        assertEquals(ReassemblyErrorCode.SIZE_LIMIT_EXCEEDED, result.code)
        assertNull(reassembler.activeBuildSeq)
    }

    @Test
    fun reassembler_rejectsSizeMismatchWhenChunksAreShort() {
        val bytes = wasmBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val chunks = splitChunks(bytes, 4)
        val reassembler = WasmChunkReassembler()
        val ready = HotReloadMessage.BinaryReady(
            worldId = "aura-hub",
            buildSeq = 1L,
            sha256Hex = HotReloadCrypto.sha256Hex(bytes),
            byteSize = bytes.size + 2,
            chunkCount = chunks.size,
        )
        reassembler.begin(ready)
        var last: ReassemblyResult? = null
        for (index in chunks.indices) {
            last = reassembler.accept(HotReloadMessage.BinaryChunk(1L, index, chunks[index]))
        }
        assertEquals(ReassemblyErrorCode.SIZE_MISMATCH, (last as ReassemblyResult.Rejected).code)
    }

    @Test
    fun reassembler_rejectsChunksExceedingDeclaredByteSize() {
        val reassembler = WasmChunkReassembler()
        val ready = HotReloadMessage.BinaryReady(
            worldId = "aura-hub",
            buildSeq = 1L,
            sha256Hex = "c".repeat(64),
            byteSize = 10,
            chunkCount = 2,
        )
        reassembler.begin(ready)
        assertTrue(
            reassembler.accept(HotReloadMessage.BinaryChunk(1L, 0, ByteArray(8) { 1 })) is ReassemblyResult.Progress,
        )
        val result = reassembler.accept(
            HotReloadMessage.BinaryChunk(1L, 1, ByteArray(5) { 2 }),
        ) as ReassemblyResult.Rejected
        assertEquals(ReassemblyErrorCode.SIZE_MISMATCH, result.code)
    }

    @Test
    fun reassembler_rejectsUnknownBuildAndWrongBuildSeq() {
        val reassembler = WasmChunkReassembler()
        val none = reassembler.accept(HotReloadMessage.BinaryChunk(1L, 0, byteArrayOf(1)))
        assertEquals(ReassemblyErrorCode.UNKNOWN_BUILD, (none as ReassemblyResult.Rejected).code)

        val bytes = wasmBytes()
        reassembler.begin(binaryReady(2L, bytes, 1))
        val wrong = reassembler.accept(HotReloadMessage.BinaryChunk(3L, 0, bytes))
        assertEquals(ReassemblyErrorCode.UNKNOWN_BUILD, (wrong as ReassemblyResult.Rejected).code)
        assertEquals(2L, reassembler.activeBuildSeq)
    }

    @Test
    fun reassembler_rejectsInvalidChunkIndexAndEmptyChunk() {
        val bytes = wasmBytes()
        val reassembler = WasmChunkReassembler()
        reassembler.begin(binaryReady(1L, bytes, 2))
        val negative = reassembler.accept(HotReloadMessage.BinaryChunk(1L, -1, byteArrayOf(1)))
        assertEquals(ReassemblyErrorCode.INVALID_CHUNK_INDEX, (negative as ReassemblyResult.Rejected).code)
        assertNull(reassembler.activeBuildSeq)

        reassembler.begin(binaryReady(2L, bytes, 2))
        val tooHigh = reassembler.accept(HotReloadMessage.BinaryChunk(2L, 2, byteArrayOf(1)))
        assertEquals(ReassemblyErrorCode.INVALID_CHUNK_INDEX, (tooHigh as ReassemblyResult.Rejected).code)

        reassembler.begin(binaryReady(3L, bytes, 2))
        val empty = reassembler.accept(HotReloadMessage.BinaryChunk(3L, 0, ByteArray(0)))
        assertEquals(ReassemblyErrorCode.EMPTY_CHUNK, (empty as ReassemblyResult.Rejected).code)
    }

    @Test
    fun reassembler_rejectsInvalidMetadata() {
        val reassembler = WasmChunkReassembler()
        val validSha = "a".repeat(64)
        val cases = listOf(
            HotReloadMessage.BinaryReady("aura-hub", 1L, validSha, byteSize = 0, chunkCount = 1) to ReassemblyErrorCode.INVALID_METADATA,
            HotReloadMessage.BinaryReady("aura-hub", 1L, validSha, byteSize = 8, chunkCount = 0) to ReassemblyErrorCode.INVALID_METADATA,
            HotReloadMessage.BinaryReady("aura-hub", 1L, validSha, byteSize = 4, chunkCount = 5) to ReassemblyErrorCode.INVALID_METADATA,
            HotReloadMessage.BinaryReady("aura-hub", 1L, "xyz", byteSize = 8, chunkCount = 1) to ReassemblyErrorCode.INVALID_METADATA,
            HotReloadMessage.BinaryReady("   ", 1L, validSha, byteSize = 8, chunkCount = 1) to ReassemblyErrorCode.INVALID_METADATA,
            HotReloadMessage.BinaryReady("aura-hub", -1L, validSha, byteSize = 8, chunkCount = 1) to ReassemblyErrorCode.INVALID_BUILD_SEQ,
        )
        for ((ready, expected) in cases) {
            val result = reassembler.begin(ready) as ReassemblyResult.Rejected
            assertEquals(expected, result.code)
            assertNull(reassembler.activeBuildSeq)
        }
    }

    @Test
    fun reassembler_newBeginSupersedesAndCancelResetWork() {
        val first = wasmBytes(byteArrayOf(1, 2, 3, 4))
        val second = wasmBytes(byteArrayOf(5, 6, 7, 8))
        val reassembler = WasmChunkReassembler()
        reassembler.begin(binaryReady(1L, first, 1))
        assertEquals(1L, reassembler.activeBuildSeq)
        reassembler.begin(binaryReady(2L, second, 1))
        assertEquals(2L, reassembler.activeBuildSeq)
        assertFalse(reassembler.cancel(1L))
        assertTrue(reassembler.cancel(2L))
        assertNull(reassembler.activeBuildSeq)
        assertFalse(reassembler.cancel())
        reassembler.begin(binaryReady(3L, first, 1))
        reassembler.reset()
        assertNull(reassembler.activeBuildSeq)
    }

    @Test
    fun reassembler_acceptsUppercaseShaAndReportsProgress() {
        val bytes = wasmBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val chunks = splitChunks(bytes, 4)
        val sha = HotReloadCrypto.sha256Hex(bytes).uppercase()
        val verified = mutableListOf<ReassembledWasm>()
        val reassembler = WasmChunkReassembler()
        reassembler.onVerified = { verified += it }
        reassembler.begin(binaryReady(8L, bytes, chunks.size, sha256Hex = sha))
        val progress = reassembler.accept(HotReloadMessage.BinaryChunk(8L, 0, chunks[0])) as ReassemblyResult.Progress
        assertEquals(1, progress.chunksReceived)
        assertEquals(chunks[0].size, progress.bytesReceived)
        assertEquals(chunks.size, progress.chunkCount)
        var complete: ReassemblyResult.Complete? = null
        for (index in 1 until chunks.size) {
            val result = reassembler.accept(HotReloadMessage.BinaryChunk(8L, index, chunks[index]))
            if (result is ReassemblyResult.Complete) complete = result
        }
        assertNotNull(complete)
        assertEquals(sha.lowercase(), complete!!.wasm.sha256Hex)
        assertEquals(1, verified.size)
    }

    // ---------------------------------------------------------------- ABI + swapper

    @Test
    fun abiValidator_acceptsV1AndRejectsZeroHandleAndWrongVersion() {
        assertEquals(
            AbiValidation.Valid,
            AbiV1Validator.validate(WorldBootOutcome.Booted(handle = 1L, abiVersion = 1)),
        )
        val zero = AbiV1Validator.validate(WorldBootOutcome.Booted(handle = 0L, abiVersion = 1))
        assertEquals(HotReloadErrorCodes.BOOT_RETURNED_NULL_HANDLE, (zero as AbiValidation.Invalid).code)
        val wrong = AbiV1Validator.validate(WorldBootOutcome.Booted(handle = 5L, abiVersion = 2))
        assertEquals(HotReloadErrorCodes.ABI_VERSION_MISMATCH, (wrong as AbiValidation.Invalid).code)
    }

    @Test
    fun swapper_activatesNewWorldAndDestroysPrevious() {
        val clock = FakeClock(2_000L)
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ ->
                clock.advance(15)
                WorldBootOutcome.Booted(handle = if (seq == 1L) 11L else 22L)
            },
        )
        val swapper = AtomicWorldSwapper(clockMs = clock::now)
        val firstBytes = wasmBytes(byteArrayOf(1, 2))
        val first = swapper.swap("aura-hub", 1L, firstBytes, HotReloadCrypto.sha256Hex(firstBytes), loader)
        val firstSwapped = first as HotReloadSwapResult.Swapped
        assertEquals(11L, firstSwapped.world.handle)
        assertNull(firstSwapped.previousBuildSeq)
        assertEquals(15, firstSwapped.reloadMs)
        assertEquals(11L, swapper.activeWorld?.handle)
        assertTrue(loader.destroyed.isEmpty())

        val secondBytes = wasmBytes(byteArrayOf(3, 4, 5))
        val second = swapper.swap("aura-hub", 2L, secondBytes, HotReloadCrypto.sha256Hex(secondBytes), loader)
        val secondSwapped = second as HotReloadSwapResult.Swapped
        assertEquals(22L, secondSwapped.world.handle)
        assertEquals(1L, secondSwapped.previousBuildSeq)
        assertEquals(2L, swapper.activeWorld?.buildSeq)
        assertEquals(secondBytes.size, swapper.activeWorld?.byteSize)
        assertEquals(HotReloadCrypto.sha256Hex(secondBytes), swapper.activeWorld?.sha256Hex)
        assertEquals(1, swapper.activeWorld?.abiVersion)
        assertEquals(listOf(11L), loader.destroyed)
    }

    @Test
    fun swapper_bootFailureRollsBackAndPreservesPrevious() {
        val clock = FakeClock()
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ ->
                if (seq == 1L) WorldBootOutcome.Booted(handle = 11L)
                else WorldBootOutcome.Failed("bxr_boot trapped in bxr_frame")
            },
        )
        val swapper = AtomicWorldSwapper(clockMs = clock::now)
        val first = wasmBytes(byteArrayOf(1))
        assertTrue(
            swapper.swap("aura-hub", 1L, first, HotReloadCrypto.sha256Hex(first), loader) is HotReloadSwapResult.Swapped,
        )
        val second = wasmBytes(byteArrayOf(2))
        val result = swapper.swap("aura-hub", 2L, second, HotReloadCrypto.sha256Hex(second), loader)
        val rolledBack = result as HotReloadSwapResult.RolledBack
        assertEquals(HotReloadErrorCodes.BOOT_FAILED, rolledBack.report.code)
        assertEquals(HotReloadErrorStage.BOOT, rolledBack.report.stage)
        assertTrue(rolledBack.report.message.contains("bxr_frame"))
        assertTrue(rolledBack.report.rollbackPerformed)
        assertEquals(1L, rolledBack.report.preservedBuildSeq)
        assertEquals(2L, rolledBack.report.failedBuildSeq)
        assertEquals(11L, rolledBack.preservedWorld?.handle)
        assertEquals(1L, swapper.activeWorld?.buildSeq)
        assertEquals(11L, swapper.activeWorld?.handle)
        assertTrue(loader.destroyed.isEmpty())
    }

    @Test
    fun swapper_abiMismatchRollsBackAndDestroysRejectedHandle() {
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ ->
                if (seq == 1L) WorldBootOutcome.Booted(handle = 11L)
                else WorldBootOutcome.Booted(handle = 22L, abiVersion = 2)
            },
        )
        val swapper = AtomicWorldSwapper()
        val first = wasmBytes(byteArrayOf(1))
        swapper.swap("aura-hub", 1L, first, HotReloadCrypto.sha256Hex(first), loader)
        val second = wasmBytes(byteArrayOf(2))
        val rolledBack = swapper.swap(
            "aura-hub",
            2L,
            second,
            HotReloadCrypto.sha256Hex(second),
            loader,
        ) as HotReloadSwapResult.RolledBack
        assertEquals(HotReloadErrorCodes.ABI_VERSION_MISMATCH, rolledBack.report.code)
        assertEquals(HotReloadErrorStage.VALIDATION, rolledBack.report.stage)
        assertTrue(rolledBack.report.message.contains("v2"))
        assertEquals(listOf(22L), loader.destroyed)
        assertEquals(11L, swapper.activeWorld?.handle)
        assertEquals(1L, swapper.activeWorld?.buildSeq)
    }

    @Test
    fun swapper_zeroHandleRollsBack() {
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ ->
                if (seq == 1L) WorldBootOutcome.Booted(handle = 11L)
                else WorldBootOutcome.Booted(handle = 0L)
            },
        )
        val swapper = AtomicWorldSwapper()
        val first = wasmBytes(byteArrayOf(1))
        swapper.swap("aura-hub", 1L, first, HotReloadCrypto.sha256Hex(first), loader)
        val second = wasmBytes(byteArrayOf(2))
        val rolledBack = swapper.swap(
            "aura-hub",
            2L,
            second,
            HotReloadCrypto.sha256Hex(second),
            loader,
        ) as HotReloadSwapResult.RolledBack
        assertEquals(HotReloadErrorCodes.BOOT_RETURNED_NULL_HANDLE, rolledBack.report.code)
        assertTrue(rolledBack.report.rollbackPerformed)
        assertEquals(11L, swapper.activeWorld?.handle)
        assertTrue(loader.destroyed.isEmpty())
    }

    @Test
    fun swapper_loaderExceptionRollsBack() {
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ ->
                if (seq == 1L) WorldBootOutcome.Booted(handle = 11L)
                else throw IllegalStateException("segfault inside bxr_boot")
            },
        )
        val swapper = AtomicWorldSwapper()
        val first = wasmBytes(byteArrayOf(1))
        swapper.swap("aura-hub", 1L, first, HotReloadCrypto.sha256Hex(first), loader)
        val second = wasmBytes(byteArrayOf(2))
        val rolledBack = swapper.swap(
            "aura-hub",
            2L,
            second,
            HotReloadCrypto.sha256Hex(second),
            loader,
        ) as HotReloadSwapResult.RolledBack
        assertEquals(HotReloadErrorCodes.BOOT_FAILED, rolledBack.report.code)
        assertTrue(rolledBack.report.message.contains("segfault inside bxr_boot"))
        assertEquals(11L, swapper.activeWorld?.handle)
    }

    @Test
    fun swapper_rejectsInvalidMagicAndOversizedBeforeBoot() {
        val loader = FakeWorldLoader()
        val swapper = AtomicWorldSwapper(maxBinaryBytes = 16)
        val badMagic = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val magicResult = swapper.swap(
            "aura-hub",
            1L,
            badMagic,
            HotReloadCrypto.sha256Hex(badMagic),
            loader,
        ) as HotReloadSwapResult.RolledBack
        assertEquals(HotReloadErrorCodes.INVALID_WASM_MAGIC, magicResult.report.code)
        val oversized = wasmBytes(ByteArray(20) { 1 })
        val sizeResult = swapper.swap(
            "aura-hub",
            2L,
            oversized,
            HotReloadCrypto.sha256Hex(oversized),
            loader,
        ) as HotReloadSwapResult.RolledBack
        assertEquals(HotReloadErrorCodes.BINARY_TOO_LARGE, sizeResult.report.code)
        assertTrue(loader.booted.isEmpty())
        assertNull(swapper.activeWorld)
    }

    @Test
    fun swapper_firstBootFailureHasNoPreservedWorld() {
        val loader = FakeWorldLoader(outcome = { _, _, _ -> WorldBootOutcome.Failed("no boot") })
        val swapper = AtomicWorldSwapper()
        val bytes = wasmBytes()
        val rolledBack = swapper.swap(
            "aura-hub",
            1L,
            bytes,
            HotReloadCrypto.sha256Hex(bytes),
            loader,
        ) as HotReloadSwapResult.RolledBack
        assertFalse(rolledBack.report.rollbackPerformed)
        assertNull(rolledBack.report.preservedBuildSeq)
        assertNull(rolledBack.preservedWorld)
        assertNull(swapper.activeWorld)
    }

    @Test
    fun swapper_destroyFailureDoesNotUndoSuccessfulSwap() {
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ -> WorldBootOutcome.Booted(handle = if (seq == 1L) 11L else 22L) },
        )
        loader.destroyError = IllegalStateException("destroy failed")
        val swapper = AtomicWorldSwapper()
        val first = wasmBytes(byteArrayOf(1))
        swapper.swap("aura-hub", 1L, first, HotReloadCrypto.sha256Hex(first), loader)
        val second = wasmBytes(byteArrayOf(2))
        val result = swapper.swap("aura-hub", 2L, second, HotReloadCrypto.sha256Hex(second), loader)
        assertTrue(result is HotReloadSwapResult.Swapped)
        assertEquals(22L, swapper.activeWorld?.handle)
        assertEquals(2L, swapper.activeWorld?.buildSeq)
    }

    @Test
    fun swapper_rejectsBlankWorldId() {
        val loader = FakeWorldLoader()
        val swapper = AtomicWorldSwapper()
        val bytes = wasmBytes()
        val rolledBack = swapper.swap(
            "  ",
            1L,
            bytes,
            HotReloadCrypto.sha256Hex(bytes),
            loader,
        ) as HotReloadSwapResult.RolledBack
        assertEquals(HotReloadErrorCodes.INVALID_WORLD_ID, rolledBack.report.code)
        assertTrue(loader.booted.isEmpty())
    }

    // ---------------------------------------------------------------- backoff + config

    @Test
    fun backoff_policyProduces500To8000CappedSequence() {
        val policy = ReconnectBackoffPolicy()
        assertEquals(500L, policy.delayForAttempt(0))
        assertEquals(1000L, policy.delayForAttempt(1))
        assertEquals(2000L, policy.delayForAttempt(2))
        assertEquals(4000L, policy.delayForAttempt(3))
        assertEquals(8000L, policy.delayForAttempt(4))
        assertEquals(8000L, policy.delayForAttempt(5))
        assertEquals(8000L, policy.delayForAttempt(100))
    }

    @Test
    fun backoff_controllerTracksAttemptsAndResets() {
        val backoff = ExponentialBackoff()
        assertEquals(0, backoff.attempt)
        assertEquals(500L, backoff.nextDelay())
        assertEquals(1, backoff.attempt)
        assertEquals(1000L, backoff.nextDelay())
        assertEquals(2000L, backoff.nextDelay())
        assertEquals(3, backoff.attempt)
        assertEquals(4000L, backoff.nextDelayMs)
        backoff.reset()
        assertEquals(0, backoff.attempt)
        assertEquals(500L, backoff.nextDelayMs)
    }

    @Test
    fun backoff_rejectsInvalidPolicyAndNegativeAttempt() {
        assertThrows(IllegalArgumentException::class.java) {
            ReconnectBackoffPolicy(initialDelayMs = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReconnectBackoffPolicy(initialDelayMs = 1000, maxDelayMs = 500)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReconnectBackoffPolicy(multiplier = 0.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReconnectBackoffPolicy(multiplier = Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReconnectBackoffPolicy(multiplier = Double.POSITIVE_INFINITY)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReconnectBackoffPolicy().delayForAttempt(-1)
        }
        assertEquals(500L, ReconnectBackoffPolicy(multiplier = 1.0).delayForAttempt(50))
    }

    @Test
    fun config_rejectsInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) { HotReloadClientConfig(worldId = " ") }
        assertThrows(IllegalArgumentException::class.java) { HotReloadClientConfig(abiVersion = 0) }
        assertThrows(IllegalArgumentException::class.java) { HotReloadClientConfig(protocolVersion = 0) }
        assertThrows(IllegalArgumentException::class.java) { HotReloadClientConfig(maxBinaryBytes = 0) }
        assertThrows(IllegalArgumentException::class.java) { WasmChunkReassembler(maxBinaryBytes = 0) }
    }

    @Test
    fun protocolConstantsMatchSpec() {
        assertEquals(1, HotReloadProtocol.PROTOCOL_VERSION)
        assertEquals(1, HotReloadProtocol.ABI_VERSION)
        assertEquals(16 * 1024 * 1024, HotReloadProtocol.MAX_WASM_BYTES)
        assertEquals(8765, HotReloadProtocol.DEFAULT_PORT)
        assertEquals(200, HotReloadProtocol.RELOAD_TARGET_MS)
        assertEquals(1, HotReloadClientConfig().worldId.let { _ -> 1 })
    }

    // ---------------------------------------------------------------- client state machine

    @Test
    fun client_startsDisconnectedAndRejectsRetryWithoutEndpoint() {
        val client = newClient()
        assertEquals(HotReloadPhase.DISCONNECTED, client.state.value.phase)
        assertEquals(HotReloadState.Disconnected, client.state.value)
        assertNull(client.lastError.value)
        assertNull(client.lastEndpoint)
        assertNull(client.activeWorld)
        assertFalse(client.retry())
        assertFalse(client.onTransportConnected())
    }

    @Test
    fun client_connectRejectsPublicEndpointAndReportsError() {
        val client = newClient()
        val reports = mutableListOf<HotReloadErrorReport>()
        client.onErrorReport = { reports += it }
        assertFalse(client.connect("ws://8.8.8.8:8765"))
        val state = client.state.value as HotReloadState.Error
        assertEquals(HotReloadErrorStage.ENDPOINT, state.report.stage)
        assertEquals(HotReloadErrorCodes.HOST_NOT_LAN, state.report.code)
        assertFalse(state.retryScheduled)
        assertNull(state.retryDelayMs)
        assertFalse(client.retry())
        assertNull(client.lastEndpoint)
        assertEquals(1, reports.size)
        assertSame(state.report, reports.single())
        assertSame(state.report, client.lastError.value)

        assertFalse(client.connect("ws://example.com:8765"))
        assertEquals(
            HotReloadErrorCodes.HOST_NOT_LAN,
            (client.state.value as HotReloadState.Error).report.code,
        )
    }

    @Test
    fun client_connectAcceptsLanAndEntersConnecting() {
        val clock = FakeClock(5_000L)
        val client = newClient(clock = clock)
        assertTrue(client.connect("ws://192.168.1.20:9000", nowMs = 5_000L))
        val state = client.state.value as HotReloadState.Connecting
        assertEquals(HotReloadPhase.CONNECTING, state.phase)
        assertEquals(LanEndpoint("192.168.1.20", 9000, "ws"), state.endpoint)
        assertEquals(0, state.attempt)
        assertEquals(5_000L, state.requestedAtMs)
        assertEquals(state.endpoint, client.lastEndpoint)
    }

    @Test
    fun client_helloEmittedOnTransportConnectedAndBackoffReset() {
        val clock = FakeClock(2_000L)
        val (sink, messages) = captureMessages()
        val client = newClient(clock = clock, sink = sink)
        assertTrue(client.connect("192.168.1.30:8765", nowMs = 2_000L))
        assertTrue(client.onTransportConnected(nowMs = 2_050L))
        val connected = client.state.value as HotReloadState.Connected
        assertEquals("aura-hub", connected.worldId)
        assertEquals(1, connected.abiVersion)
        assertEquals(1, connected.protocolVersion)
        assertEquals(2_050L, connected.connectedAtMs)
        assertEquals(1, messages.size)
        val hello = messages.single() as HotReloadMessage.Hello
        assertEquals("aura-hub", hello.worldId)
        assertEquals(1, hello.abiVersion)
        assertEquals(1, hello.protocolVersion)
    }

    @Test
    fun client_transportConnectedOnlyAllowedFromConnecting() {
        val client = newClient()
        assertFalse(client.onTransportConnected())
        assertTrue(client.connect("ws://10.0.0.5:8765"))
        assertTrue(client.onTransportConnected())
        assertFalse(client.onTransportConnected())
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
    }

    @Test
    fun client_fullHappyPathSwapsAcksAndObservesSwappingState() {
        val clock = FakeClock(1_000L)
        var observedPhase: HotReloadPhase? = null
        lateinit var client: BloodXrHotReloadClient
        val loader = FakeWorldLoader(
            outcome = { _, _, _ ->
                observedPhase = client.state.value.phase
                clock.advance(40)
                WorldBootOutcome.Booted(handle = 77L)
            },
        )
        val (sink, messages) = captureMessages()
        client = newClient(
            clock = clock,
            loader = loader,
            sink = sink,
            config = HotReloadClientConfig(worldId = "blood-hunt"),
        )
        assertTrue(client.connect("ws://192.168.1.42:8765"))
        assertTrue(client.onTransportConnected())
        val hello = messages.single() as HotReloadMessage.Hello
        assertEquals("blood-hunt", hello.worldId)

        val bytes = wasmBytes(byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55))
        val chunks = splitChunks(bytes, 3)
        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("blood-hunt", 7L)))
        clock.advance(10)
        assertNull(
            client.handleMessage(
                binaryReady(7L, bytes, chunks.size, worldId = "blood-hunt"),
            ),
        )
        assertEquals(HotReloadPhase.RECEIVING, client.state.value.phase)
        for (index in chunks.indices.reversed()) {
            assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(7L, index, chunks[index])))
        }
        assertEquals(HotReloadPhase.SWAPPING, observedPhase)
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
        val ack = messages.last() as HotReloadMessage.Ack
        assertEquals(7L, ack.buildSeq)
        assertEquals(50, ack.reloadMs)
        assertEquals(77L, client.activeWorld?.handle)
        assertEquals(7L, client.activeWorld?.buildSeq)
        assertEquals("blood-hunt", client.activeWorld?.worldId)
        assertEquals(HotReloadCrypto.sha256Hex(bytes), client.activeWorld?.sha256Hex)
        assertEquals(1, loader.booted.size)
        assertNull(client.lastError.value)
    }

    @Test
    fun client_bootFailureRollsBackAndReturnsStructuredReport() {
        val clock = FakeClock()
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ ->
                if (seq == 1L) WorldBootOutcome.Booted(handle = 11L)
                else WorldBootOutcome.Failed("bxr_boot trapped in bxr_frame")
            },
        )
        val (sink, messages) = captureMessages()
        val client = newClient(clock = clock, loader = loader, sink = sink)
        val reports = mutableListOf<HotReloadErrorReport>()
        client.onErrorReport = { reports += it }
        assertTrue(client.connect("ws://192.168.1.42:8765"))
        assertTrue(client.onTransportConnected())
        val firstBytes = wasmBytes(byteArrayOf(1, 2, 3, 4))
        assertNull(feedBuild(client, "aura-hub", 1L, firstBytes))
        assertEquals(11L, client.activeWorld?.handle)

        val secondBytes = wasmBytes(byteArrayOf(5, 6, 7, 8))
        val report = feedBuild(client, "aura-hub", 2L, secondBytes)
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.BOOT, report!!.stage)
        assertEquals(HotReloadErrorCodes.BOOT_FAILED, report.code)
        assertTrue(report.message.contains("trapped"))
        assertTrue(report.rollbackPerformed)
        assertEquals(1L, report.preservedBuildSeq)
        assertEquals(2L, report.failedBuildSeq)
        assertEquals(11L, client.activeWorld?.handle)
        assertEquals(1L, client.activeWorld?.buildSeq)
        assertEquals(2, loader.booted.size)
        assertTrue(loader.destroyed.isEmpty())
        val state = client.state.value as HotReloadState.Error
        assertFalse(state.retryScheduled)
        assertSame(report, state.report)
        assertSame(report, client.lastError.value)
        assertEquals(listOf(report), reports)
        assertTrue(messages.none { it is HotReloadMessage.Ack && it.buildSeq == 2L })
    }

    @Test
    fun client_abiMismatchRollsBackAndKeepsPreviousWorld() {
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ ->
                if (seq == 1L) WorldBootOutcome.Booted(handle = 11L)
                else WorldBootOutcome.Booted(handle = 22L, abiVersion = 2)
            },
        )
        val client = connectedClient(loader = loader)
        val first = wasmBytes(byteArrayOf(1))
        assertNull(feedBuild(client, "aura-hub", 1L, first))
        val second = wasmBytes(byteArrayOf(2))
        val report = feedBuild(client, "aura-hub", 2L, second)
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.VALIDATION, report!!.stage)
        assertEquals(HotReloadErrorCodes.ABI_VERSION_MISMATCH, report.code)
        assertEquals(listOf(22L), loader.destroyed)
        assertEquals(11L, client.activeWorld?.handle)
        assertEquals(1L, client.activeWorld?.buildSeq)
        assertEquals(HotReloadPhase.ERROR, client.state.value.phase)
    }

    @Test
    fun client_compileErrorPreservesActiveWorldAndRecoversOnNextBuild() {
        val clock = FakeClock()
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ -> WorldBootOutcome.Booted(handle = 100L + seq) },
        )
        val client = connectedClient(clock = clock, loader = loader)
        val first = wasmBytes(byteArrayOf(1, 2))
        assertNull(feedBuild(client, "aura-hub", 1L, first))
        assertEquals(101L, client.activeWorld?.handle)

        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 2L)))
        val second = wasmBytes(byteArrayOf(3, 4, 5, 6, 7, 8))
        val chunks = splitChunks(second, 4)
        assertNull(client.handleMessage(binaryReady(2L, second, chunks.size)))
        assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(2L, 0, chunks[0])))
        assertEquals(HotReloadPhase.RECEIVING, client.state.value.phase)

        val compileOutput = "error[E0425]: cannot find value `bloodMoon`\n --> aura.blood:12:5"
        val report = client.handleMessage(HotReloadMessage.BuildError("aura-hub", compileOutput))
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.COMPILE, report!!.stage)
        assertEquals(HotReloadErrorCodes.COMPILE_ERROR, report.code)
        assertEquals(compileOutput, report.compilerOutput)
        assertTrue(report.rollbackPerformed)
        assertEquals(1L, report.preservedBuildSeq)
        assertEquals(2L, report.failedBuildSeq)
        assertEquals(101L, client.activeWorld?.handle)
        assertEquals(1L, client.activeWorld?.buildSeq)
        assertEquals(HotReloadPhase.ERROR, client.state.value.phase)

        // A new BuildStarted recovers from the compile-error state and swaps cleanly.
        val third = wasmBytes(byteArrayOf(9, 10, 11))
        assertNull(feedBuild(client, "aura-hub", 3L, third))
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
        assertEquals(103L, client.activeWorld?.handle)
        assertEquals(3L, client.activeWorld?.buildSeq)
        assertNull(client.lastError.value)
    }

    @Test
    fun client_reassemblyShaMismatchKeepsActiveWorldAndReportsReassembly() {
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ -> WorldBootOutcome.Booted(handle = 10L + seq) },
        )
        val client = connectedClient(loader = loader)
        val first = wasmBytes(byteArrayOf(1, 2))
        assertNull(feedBuild(client, "aura-hub", 1L, first))
        assertEquals(11L, client.activeWorld?.handle)

        val second = wasmBytes(byteArrayOf(3, 4, 5, 6, 7, 8))
        val chunks = splitChunks(second, 4)
        val wrongSha = HotReloadCrypto.sha256Hex(byteArrayOf(1, 1, 1))
        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 2L)))
        assertNull(client.handleMessage(binaryReady(2L, second, chunks.size, sha256Hex = wrongSha)))
        var report: HotReloadErrorReport? = null
        for (index in chunks.indices) {
            report = client.handleMessage(HotReloadMessage.BinaryChunk(2L, index, chunks[index]))
        }
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.REASSEMBLY, report!!.stage)
        assertEquals(ReassemblyErrorCode.SHA256_MISMATCH.name, report.code)
        assertTrue(report.rollbackPerformed)
        assertEquals(1L, report.preservedBuildSeq)
        assertEquals(2L, report.failedBuildSeq)
        assertEquals(1, loader.booted.size)
        assertEquals(11L, client.activeWorld?.handle)
        assertEquals(1L, client.activeWorld?.buildSeq)
    }

    @Test
    fun client_invalidWasmMagicRejectedByReassemblerKeepsActiveWorld() {
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ -> WorldBootOutcome.Booted(handle = 10L + seq) },
        )
        val client = connectedClient(loader = loader)
        val first = wasmBytes(byteArrayOf(1, 2))
        assertNull(feedBuild(client, "aura-hub", 1L, first))

        val badBinary = byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 1, 2, 3, 4, 5, 6)
        val report = feedBuild(client, "aura-hub", 2L, badBinary)
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.REASSEMBLY, report!!.stage)
        assertEquals(ReassemblyErrorCode.INVALID_WASM_MAGIC.name, report.code)
        assertEquals(1, loader.booted.size)
        assertEquals(1L, client.activeWorld?.buildSeq)
        assertEquals(HotReloadPhase.ERROR, client.state.value.phase)
    }

    @Test
    fun client_oversizedBinaryRejectedByConfiguredGuard() {
        val config = HotReloadClientConfig(worldId = "aura-hub", maxBinaryBytes = 64)
        val loader = FakeWorldLoader()
        val client = newClient(loader = loader, config = config)
        assertTrue(client.connect("ws://192.168.1.42:8765"))
        assertTrue(client.onTransportConnected())
        val big = wasmBytes(ByteArray(100) { 1 })
        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 1L)))
        val report = client.handleMessage(
            binaryReady(1L, big, 4),
        )
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.REASSEMBLY, report!!.stage)
        assertEquals(ReassemblyErrorCode.SIZE_LIMIT_EXCEEDED.name, report.code)
        assertTrue(loader.booted.isEmpty())
    }

    @Test
    fun client_chunkBeforeReadyReportsNotReceiving() {
        val client = connectedClient()
        val report = client.handleMessage(HotReloadMessage.BinaryChunk(1L, 0, byteArrayOf(1, 2, 3)))
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.PROTOCOL, report!!.stage)
        assertEquals(HotReloadErrorCodes.NOT_RECEIVING, report.code)
        assertEquals(HotReloadPhase.ERROR, client.state.value.phase)
    }

    @Test
    fun client_buildMessageBeforeConnectReportsNotConnected() {
        val client = newClient()
        val report = client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 1L))
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.PROTOCOL, report!!.stage)
        assertEquals(HotReloadErrorCodes.NOT_CONNECTED, report.code)
        assertEquals(HotReloadPhase.ERROR, client.state.value.phase)
    }

    @Test
    fun client_outOfOrderChunksUpdateReceivingProgressAndDuplicatesIgnore() {
        val loader = FakeWorldLoader(outcome = { _, _, _ -> WorldBootOutcome.Booted(handle = 3L) })
        val client = connectedClient(loader = loader)
        val bytes = wasmBytes(ByteArray(10) { index -> (index + 1).toByte() })
        val chunks = splitChunks(bytes, 6)
        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 1L)))
        assertNull(client.handleMessage(binaryReady(1L, bytes, chunks.size)))
        assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(1L, 0, chunks[0])))
        var receiving = client.state.value as HotReloadState.Receiving
        assertEquals(1, receiving.chunksReceived)
        assertEquals(chunks[0].size, receiving.bytesReceived)
        assertEquals(chunks.size, receiving.chunkCount)

        assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(1L, 0, chunks[0])))
        receiving = client.state.value as HotReloadState.Receiving
        assertEquals(1, receiving.chunksReceived)
        assertEquals(chunks[0].size, receiving.bytesReceived)

        assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(1L, 2, chunks[2])))
        receiving = client.state.value as HotReloadState.Receiving
        assertEquals(2, receiving.chunksReceived)
        assertEquals(chunks[0].size + chunks[2].size, receiving.bytesReceived)

        assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(1L, 1, chunks[1])))
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
        assertEquals(3L, client.activeWorld?.handle)
    }

    @Test
    fun client_pingRepliesPongAndPongRecordsTimestamp() {
        val clock = FakeClock(3_000L)
        val (sink, messages) = captureMessages()
        val client = connectedClient(clock = clock, sink = sink)
        assertEquals(1, messages.size)
        clock.advance(25)
        assertNull(client.handleMessage(HotReloadMessage.Ping, nowMs = clock.now()))
        assertEquals(HotReloadMessage.Pong, messages.last())
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
        assertNull(client.lastPongAtMs)
        assertNull(client.handleMessage(HotReloadMessage.Pong, nowMs = clock.now()))
        assertEquals(3_025L, client.lastPongAtMs)
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
    }

    @Test
    fun client_incomingHelloValidatesVersionsAndWorld() {
        val client = connectedClient()
        assertNull(client.handleMessage(HotReloadMessage.Hello("aura-hub", 1, 1)))
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)

        val wrongWorld = client.handleMessage(HotReloadMessage.Hello("other-world", 1, 1))
        assertEquals(HotReloadErrorCodes.WORLD_ID_MISMATCH, wrongWorld!!.code)

        val abiClient = connectedClient()
        val badAbi = abiClient.handleMessage(HotReloadMessage.Hello("aura-hub", 2, 1))
        assertEquals(HotReloadErrorStage.PROTOCOL, badAbi!!.stage)
        assertEquals(HotReloadErrorCodes.ABI_VERSION_MISMATCH, badAbi.code)

        val protocolClient = connectedClient()
        val badProtocol = protocolClient.handleMessage(HotReloadMessage.Hello("aura-hub", 1, 2))
        assertEquals(HotReloadErrorCodes.PROTOCOL_VERSION_MISMATCH, badProtocol!!.code)
    }

    @Test
    fun client_worldIdMismatchRejectedForBuildAndBinary() {
        val client = connectedClient()
        val build = client.handleMessage(HotReloadMessage.BuildStarted("veinshot", 1L))
        assertNotNull(build)
        assertEquals(HotReloadErrorCodes.WORLD_ID_MISMATCH, build!!.code)

        val binaryClient = connectedClient()
        val bytes = wasmBytes()
        val binary = binaryClient.handleMessage(binaryReady(1L, bytes, 1, worldId = "veinshot"))
        assertNotNull(binary)
        assertEquals(HotReloadErrorCodes.WORLD_ID_MISMATCH, binary!!.code)
        assertEquals(HotReloadPhase.ERROR, binaryClient.state.value.phase)
    }

    @Test
    fun client_staleAndNegativeBuildSeqRejected() {
        val client = connectedClient()
        val negative = client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", -1L))
        assertNotNull(negative)
        assertEquals(HotReloadErrorCodes.INVALID_BUILD_SEQ, negative!!.code)

        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 5L)))
        val stale = client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 4L))
        assertNotNull(stale)
        assertEquals(HotReloadErrorCodes.STALE_BUILD_SEQ, stale!!.code)

        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 5L)))
        val bytes = wasmBytes()
        val staleReady = client.handleMessage(binaryReady(4L, bytes, 1))
        assertNotNull(staleReady)
        assertEquals(HotReloadErrorCodes.STALE_BUILD_SEQ, staleReady!!.code)
    }

    @Test
    fun client_malformedFrameProducesProtocolDecodeError() {
        val client = connectedClient()
        val report = client.onFrameReceived(byteArrayOf(0, 0, 0, 0, 1, 0, 0, 0, 0))
        assertNotNull(report)
        assertEquals(HotReloadErrorStage.PROTOCOL, report!!.stage)
        assertEquals(HotReloadErrorCodes.PROTOCOL_DECODE_ERROR, report.code)
        val state = client.state.value as HotReloadState.Error
        assertSame(report, state.report)
    }

    @Test
    fun client_validFrameDecodesAndHandlesPing() {
        val (sink, messages) = captureMessages()
        val client = connectedClient(sink = sink)
        assertNull(client.onFrameReceived(HotReloadWire.encode(HotReloadMessage.Ping)))
        assertEquals(HotReloadMessage.Pong, messages.last())
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
    }

    @Test
    fun client_connectionFailureBackoffRetriesAndCapsAtEightSeconds() {
        val client = newClient()
        val reports = mutableListOf<HotReloadErrorReport>()
        client.onErrorReport = { reports += it }
        assertTrue(client.connect("ws://192.168.1.42:8765"))
        assertEquals(500L, client.onConnectionFailed("timeout"))
        var state = client.state.value as HotReloadState.Error
        assertEquals(HotReloadErrorStage.CONNECTION, state.report.stage)
        assertEquals(HotReloadErrorCodes.CONNECTION_FAILED, state.report.code)
        assertTrue(state.retryScheduled)
        assertEquals(500L, state.retryDelayMs)
        assertEquals(1, state.attempt)
        assertEquals(1, reports.size)

        assertEquals(1000L, client.onConnectionFailed("timeout again"))
        assertEquals(2, client.reconnectAttempt)
        for (expected in listOf(2000L, 4000L, 8000L, 8000L)) {
            assertTrue(client.retry())
            val connecting = client.state.value as HotReloadState.Connecting
            assertEquals(client.reconnectAttempt, connecting.attempt)
            assertEquals(expected, client.onConnectionFailed("still offline"))
        }
        assertEquals(6, client.reconnectAttempt)
        val capped = client.state.value as HotReloadState.Error
        assertEquals(8000L, capped.retryDelayMs)

        assertTrue(client.retry())
        assertTrue(client.onTransportConnected())
        assertEquals(0, client.reconnectAttempt)
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
        assertEquals(500L, client.onConnectionLost("wifi blip"))
        val lost = client.state.value as HotReloadState.Error
        assertTrue(lost.retryScheduled)
        assertEquals(500L, lost.retryDelayMs)
    }

    @Test
    fun client_retryOnlyWorksFromError() {
        val client = connectedClient()
        assertFalse(client.retry())
        assertEquals(HotReloadPhase.CONNECTED, client.state.value.phase)
    }

    @Test
    fun client_disconnectResetsStateAndCancelsReassemblyWithoutDestroyingWorld() {
        val clock = FakeClock()
        val loader = FakeWorldLoader(
            outcome = { _, seq, _ -> WorldBootOutcome.Booted(handle = 50L + seq) },
        )
        val reassembler = WasmChunkReassembler()
        val client = newClient(clock = clock, loader = loader, reassembler = reassembler)
        assertTrue(client.connect("ws://192.168.1.42:8765"))
        assertTrue(client.onTransportConnected())
        val first = wasmBytes(byteArrayOf(1, 2))
        assertNull(feedBuild(client, "aura-hub", 1L, first))
        assertEquals(51L, client.activeWorld?.handle)

        val second = wasmBytes(byteArrayOf(3, 4, 5, 6, 7, 8))
        val chunks = splitChunks(second, 4)
        assertNull(client.handleMessage(HotReloadMessage.BuildStarted("aura-hub", 2L)))
        assertNull(client.handleMessage(binaryReady(2L, second, chunks.size)))
        assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(2L, 0, chunks[0])))
        assertEquals(2L, reassembler.activeBuildSeq)

        client.disconnect()
        assertEquals(HotReloadState.Disconnected, client.state.value)
        assertNull(reassembler.activeBuildSeq)
        assertNull(client.lastEndpoint)
        assertEquals(0, client.reconnectAttempt)
        assertEquals(51L, client.activeWorld?.handle)
        assertTrue(loader.destroyed.isEmpty())

        client.close()
        assertEquals(HotReloadPhase.DISCONNECTED, client.state.value.phase)
    }

    @Test
    fun client_errorReportCliJsonEscapesAndWrapsBuildError() {
        val report = HotReloadErrorReport(
            worldId = "blood\"hunt",
            buildSeq = 9L,
            stage = HotReloadErrorStage.BOOT,
            code = HotReloadErrorCodes.BOOT_FAILED,
            message = "line1\nline2\t\\end",
            compilerOutput = "error: \"quoted\"",
            rollbackPerformed = true,
            preservedBuildSeq = 8L,
            failedBuildSeq = 9L,
            reloadMs = 34L,
            timestampMs = 500L,
        )
        val json = report.toCliJson()
        assertTrue(json.contains("\"worldId\":\"blood\\\"hunt\""))
        assertTrue(json.contains("\"stage\":\"BOOT\""))
        assertTrue(json.contains("\"code\":\"BOOT_FAILED\""))
        assertTrue(json.contains("\"message\":\"line1\\nline2\\t\\\\end\""))
        assertTrue(json.contains("\"compilerOutput\":\"error: \\\"quoted\\\"\""))
        assertTrue(json.contains("\"buildSeq\":9"))
        assertTrue(json.contains("\"rollbackPerformed\":true"))
        assertTrue(json.contains("\"preservedBuildSeq\":8"))
        assertTrue(json.contains("\"failedBuildSeq\":9"))
        assertTrue(json.contains("\"reloadMs\":34"))
        assertTrue(json.contains("\"timestampMs\":500"))
        val wire = report.toBuildErrorMessage()
        assertEquals("blood\"hunt", wire.worldId)
        assertEquals(json, wire.compilerOutput)
        assertEquals(wire, HotReloadWire.decode(HotReloadWire.encode(wire)))
    }

    @Test
    fun client_ackReloadMsUsesBinaryReadyStartWhenBuildStartedWasSkipped() {
        val clock = FakeClock(4_000L)
        val loader = FakeWorldLoader(
            outcome = { _, _, _ ->
                clock.advance(20)
                WorldBootOutcome.Booted(handle = 8L)
            },
        )
        val (sink, messages) = captureMessages()
        val client = connectedClient(clock = clock, loader = loader, sink = sink)
        val bytes = wasmBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val chunks = splitChunks(bytes, 5)
        clock.advance(10)
        assertNull(client.handleMessage(binaryReady(1L, bytes, chunks.size)))
        clock.advance(5)
        for (index in chunks.indices) {
            assertNull(client.handleMessage(HotReloadMessage.BinaryChunk(1L, index, chunks[index])))
        }
        val ack = messages.last() as HotReloadMessage.Ack
        assertEquals(1L, ack.buildSeq)
        assertEquals(25, ack.reloadMs)
        assertEquals(8L, client.activeWorld?.handle)
    }
}
