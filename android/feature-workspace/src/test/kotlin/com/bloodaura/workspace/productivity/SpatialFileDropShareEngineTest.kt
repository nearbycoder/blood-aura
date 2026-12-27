package com.bloodaura.workspace.productivity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialFileDropShareEngineTest {

    private fun sha256(text: String): String =
        FileDropChunkedSha256.sha256Hex(text.toByteArray())

    private fun request(
        relativePath: String = "Documents/report.pdf",
        peerAddress: String = "192.168.1.42",
        totalBytes: Long = 10L,
        id: String = "",
        sourcePlatform: FileDropPeerPlatform = FileDropPeerPlatform.MACOS,
        destinationPlatform: FileDropPeerPlatform = FileDropPeerPlatform.AURA_COMPUTE_PUCK,
        peerHostName: String = "MacBook.local",
        expectedSha256: String = "",
        expectedChunkHashes: List<String> = emptyList(),
        apkOptIn: Boolean = false,
        createdAtMs: Long = 0L,
    ): FileDropTransferRequest = FileDropTransferRequest(
        relativePath = relativePath,
        peerAddress = peerAddress,
        totalBytes = totalBytes,
        id = id,
        sourcePlatform = sourcePlatform,
        destinationPlatform = destinationPlatform,
        peerHostName = peerHostName,
        expectedSha256 = expectedSha256,
        expectedChunkHashes = expectedChunkHashes,
        apkOptIn = apkOptIn,
        createdAtMs = createdAtMs,
    )

    private fun acceptedId(result: FileDropEnqueueResult): String {
        assertTrue("Expected Accepted but was $result", result is FileDropEnqueueResult.Accepted)
        return (result as FileDropEnqueueResult.Accepted).transferId
    }

    private fun rejectedCode(result: FileDropEnqueueResult): FileDropRejectionCode {
        assertTrue("Expected Rejected but was $result", result is FileDropEnqueueResult.Rejected)
        return (result as FileDropEnqueueResult.Rejected).code
    }

    // ── Peer validation ─────────────────────────────────────────────────────

    @Test
    fun peer_acceptsRfc1918Ipv4Ranges() {
        listOf(
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.31.255.255",
            "192.168.0.1",
            "192.168.255.254",
        ).forEach { address ->
            assertTrue(
                "expected $address accepted",
                FileDropSecurityValidator.validatePeerAddress(address).allowed,
            )
        }
    }

    @Test
    fun peer_acceptsLoopbackAndLinkLocalWhenLoopbackAllowed() {
        listOf(
            "127.0.0.1",
            "127.1.2.3",
            "169.254.10.20",
            "localhost",
            "::1",
            "[::1]",
        ).forEach { address ->
            assertTrue(
                "expected $address accepted",
                FileDropSecurityValidator.validatePeerAddress(address, allowLoopback = true).allowed,
            )
        }
    }

    @Test
    fun peer_rejectsLoopbackWhenDisabledButKeepsLanAddresses() {
        val validator = { address: String ->
            FileDropSecurityValidator.validatePeerAddress(address, allowLoopback = false)
        }
        assertFalse(validator("127.0.0.1").allowed)
        assertFalse(validator("localhost").allowed)
        assertFalse(validator("::1").allowed)
        assertFalse(validator("::ffff:127.0.0.1").allowed)
        assertTrue(validator("192.168.1.20").allowed)
        assertTrue(validator("aura-puck.local").allowed)
    }

    @Test
    fun peer_acceptsValidLocalMdnsHostnamesCaseInsensitively() {
        listOf(
            "aura-puck.local",
            "AURA-PUCK.LOCAL",
            "my.device.local",
            "x1.local",
        ).forEach { host ->
            assertTrue(
                "expected $host accepted",
                FileDropSecurityValidator.validatePeerAddress(host).allowed,
            )
        }
    }

    @Test
    fun peer_rejectsMalformedLocalMdnsHostnames() {
        listOf(
            ".local",
            "aura..local",
            "aura_puck.local",
            "-aura.local",
            "aura-.local",
            "aura.local.",
            "aura .local",
            "local",
            "aura.localhost",
        ).forEach { host ->
            assertFalse(
                "expected $host rejected",
                FileDropSecurityValidator.validatePeerAddress(host).allowed,
            )
        }
    }

    @Test
    fun peer_rejectsPublicAndInvalidIpv4Addresses() {
        listOf(
            "8.8.8.8",
            "1.1.1.1",
            "11.0.0.1",
            "172.15.0.1",
            "172.32.0.1",
            "192.169.0.1",
            "100.64.0.1",
            "0.0.0.0",
            "255.255.255.255",
            "192.168.1",
            "192.168.1.1.1",
            "192.168.1.256",
            "192.168.01.1",
            "192.168.1.-1",
            "192.168.1.1:8080",
        ).forEach { address ->
            assertFalse(
                "expected $address rejected",
                FileDropSecurityValidator.validatePeerAddress(address).allowed,
            )
        }
    }

    @Test
    fun peer_rejectsArbitraryHostnamesAndWhitespaceOrControlCharacters() {
        listOf(
            "",
            "   ",
            "example.com",
            "evil.local.com",
            " 192.168.1.2",
            "192.168.1.2 ",
            "192.168.1.2\u0000",
            "192.168.1.2\n",
            "aura\t.local",
            "192.168.1.2 ",
        ).forEach { address ->
            assertFalse(
                "expected '$address' rejected",
                FileDropSecurityValidator.validatePeerAddress(address).allowed,
            )
        }
    }

    @Test
    fun peer_validatesIpv6UlaLinkLocalGlobalAndMapped() {
        assertTrue(FileDropSecurityValidator.validatePeerAddress("fd12:3456:789a::1").allowed)
        assertTrue(FileDropSecurityValidator.validatePeerAddress("fc00::1").allowed)
        assertTrue(FileDropSecurityValidator.validatePeerAddress("fe80::1").allowed)
        assertTrue(FileDropSecurityValidator.validatePeerAddress("febf::1").allowed)
        assertTrue(FileDropSecurityValidator.validatePeerAddress("::ffff:192.168.1.9").allowed)
        assertFalse(FileDropSecurityValidator.validatePeerAddress("::ffff:8.8.8.8").allowed)
        listOf(
            "2001:db8::1",
            "2606:4700:4700::1111",
            "ff02::1",
            "fe7f::1",
            "::",
            "fc::1",
            "1:2:3:4:5:6:7:8:9",
            "gggg::1",
        ).forEach { address ->
            assertFalse(
                "expected $address rejected",
                FileDropSecurityValidator.validatePeerAddress(address).allowed,
            )
        }
    }

    // ── Path-traversal validation ──────────────────────────────────────────

    @Test
    fun path_acceptsSimpleNestedAndNormalizesWindowsSeparators() {
        assertTrue(FileDropSecurityValidator.validateRelativePath("photo.png").allowed)
        assertTrue(
            FileDropSecurityValidator.validateRelativePath("Docs/2026/report.pdf").allowed,
        )
        assertTrue(
            FileDropSecurityValidator.validateRelativePath("""Camera\Aura\clip.mp4""").allowed,
        )
        assertEquals(
            "Camera/Aura/clip.mp4",
            FileDropSecurityValidator.sanitizeRelativePath("""Camera\Aura\clip.mp4"""),
        )
        assertTrue(FileDropSecurityValidator.validateRelativePath(".env").allowed)
        assertTrue(FileDropSecurityValidator.validateRelativePath("...weird.txt").allowed)
    }

    @Test
    fun path_rejectsTraversalSegments() {
        listOf(
            "..",
            "../secret.txt",
            "a/../b.txt",
            "a/../../b.txt",
            "..\\secret.txt",
            """a\..\b.txt""",
            "folder/..",
            "./file.txt",
            "a/./b.txt",
        ).forEach { path ->
            assertFalse(
                "expected '$path' rejected",
                FileDropSecurityValidator.validateRelativePath(path).allowed,
            )
            assertNull(FileDropSecurityValidator.sanitizeRelativePath(path))
        }
    }

    @Test
    fun path_rejectsAbsoluteDriveUncAndStreamPaths() {
        listOf(
            "/etc/passwd",
            "/",
            "\\Windows\\System32\\cmd.exe",
            "\\\\server\\share\\file.txt",
            "C:\\Windows\\System32\\file.txt",
            "C:/Users/file.txt",
            "C:file.txt",
            "d:relative.txt",
            "file.txt:stream",
            "folder/file.txt:Zone.Identifier",
        ).forEach { path ->
            assertFalse(
                "expected '$path' rejected",
                FileDropSecurityValidator.validateRelativePath(path).allowed,
            )
        }
    }

    @Test
    fun path_rejectsNulControlCharactersEmptySegmentsAndBlankPaths() {
        listOf(
            "",
            "   ",
            " file.txt",
            "file.txt ",
            "file\u0000.txt",
            "file.txt\u0001",
            "file\n.txt",
            "a//b.txt",
            "a\\\\b.txt",
            "dir/",
            "dir\\",
            "/leading.txt",
            " /leading.txt",
        ).forEach { path ->
            assertFalse(
                "expected '$path' rejected",
                FileDropSecurityValidator.validateRelativePath(path).allowed,
            )
        }
    }

    @Test
    fun path_rejectsOverlongPaths() {
        val longPath = "a".repeat(FileDropSecurityValidator.MAX_RELATIVE_PATH_LENGTH + 1)
        assertFalse(FileDropSecurityValidator.validateRelativePath(longPath).allowed)
    }

    // ── Dangerous extension blocklist ──────────────────────────────────────

    @Test
    fun extensions_blockDangerousExecutablesCaseInsensitively() {
        listOf(
            "payload.exe",
            "PAYLOAD.EXE",
            "script.sh",
            "run.bat",
            "setup.msi",
            "installer.ps1",
            "dropper.vbs",
            "app.scr",
            "payload.exe.",
            "payload.EXE ",
            "report.pdf.exe",
            "folder/tool.exe",
            "folder\\run.bat",
        ).forEach { path ->
            assertFalse(
                "expected '$path' blocked",
                FileDropSecurityValidator.validateExtension(path).allowed,
            )
        }
    }

    @Test
    fun extensions_blockApkUnlessExplicitlyOptedIn() {
        assertFalse(FileDropSecurityValidator.validateExtension("app.apk").allowed)
        assertFalse(FileDropSecurityValidator.validateExtension("APP.APK", false).allowed)
        assertTrue(FileDropSecurityValidator.validateExtension("app.apk", true).allowed)
    }

    @Test
    fun extensions_allowSafeAndOrdinaryFiles() {
        listOf(
            "photo.jpg",
            "report.pdf",
            "notes.txt",
            "archive.tar.gz",
            "Main.kt",
            "README",
            ".env",
            "data.json",
            "clip.mp4",
            "app.apk.txt",
        ).forEach { path ->
            assertTrue(
                "expected '$path' allowed",
                FileDropSecurityValidator.validateExtension(path).allowed,
            )
        }
    }

    // ── Size policy ────────────────────────────────────────────────────────

    @Test
    fun size_defaultMaxIs256MiBAndBoundaryIsInclusive() {
        assertEquals(256L * 1024L * 1024L, FileDropSharePolicy.DEFAULT_MAX_FILE_SIZE_BYTES)
        val max = FileDropSecurityValidator.validateFileSize(
            FileDropSharePolicy.DEFAULT_MAX_FILE_SIZE_BYTES,
            FileDropSharePolicy.DEFAULT_MAX_FILE_SIZE_BYTES,
        )
        assertTrue(max.allowed)
        val over = FileDropSecurityValidator.validateFileSize(
            FileDropSharePolicy.DEFAULT_MAX_FILE_SIZE_BYTES + 1L,
            FileDropSharePolicy.DEFAULT_MAX_FILE_SIZE_BYTES,
        )
        assertFalse(over.allowed)
    }

    @Test
    fun size_rejectsNegativeAndNonPositivePolicy() {
        assertFalse(FileDropSecurityValidator.validateFileSize(-1L, 100L).allowed)
        assertFalse(FileDropSecurityValidator.validateFileSize(0L, 0L).allowed)
        assertFalse(FileDropSecurityValidator.validateFileSize(0L, -5L).allowed)
        assertTrue(FileDropSecurityValidator.validateFileSize(0L, 100L).allowed)
    }

    // ── Chunked SHA-256 ────────────────────────────────────────────────────

    @Test
    fun sha256_matchesKnownTestVectors() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            FileDropChunkedSha256.sha256Hex("abc".toByteArray()),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            FileDropChunkedSha256.sha256Hex(ByteArray(0)),
        )
    }

    @Test
    fun chunkHashes_splitDataAtChunkBoundaries() {
        val data = "abcdefghij".toByteArray()
        val chunks = FileDropChunkedSha256.chunkHashes(data, chunkSizeBytes = 4)
        assertEquals(3, chunks.size)
        assertEquals(
            listOf(sha256("abcd"), sha256("efgh"), sha256("ij")),
            chunks,
        )
        assertEquals(0, FileDropChunkedSha256.chunkHashes(ByteArray(0), 4).size)
        assertEquals(3, FileDropChunkedSha256.chunkCount(10L, 4))
        assertEquals(2, FileDropChunkedSha256.chunkCount(8L, 4))
        assertEquals(0, FileDropChunkedSha256.chunkCount(0L, 4))
    }

    @Test
    fun verify_acceptsValidManifestAndFullDigest() {
        val data = "abcdefghij".toByteArray()
        val chunks = FileDropChunkedSha256.chunkHashes(data, 4)
        val result = FileDropChunkedSha256.verify(
            data,
            chunks,
            expectedSha256 = FileDropChunkedSha256.sha256Hex(data),
            chunkSizeBytes = 4,
        )
        assertTrue(result.valid)
        assertEquals(3, result.chunksVerified)
        assertEquals(3, result.totalChunks)
        assertEquals(FileDropChunkedSha256.sha256Hex(data), result.computedSha256)
        assertNull(result.failureReason)
    }

    @Test
    fun verify_detectsTamperedChunkAndStopsAtMismatch() {
        val data = "abcdefghij".toByteArray()
        val chunks = FileDropChunkedSha256.chunkHashes(data, 4).toMutableList()
        chunks[1] = "0".repeat(64)
        val result = FileDropChunkedSha256.verify(data, chunks, chunkSizeBytes = 4)
        assertFalse(result.valid)
        assertEquals(1, result.chunksVerified)
        assertEquals(3, result.totalChunks)
        assertTrue(result.failureReason!!.contains("Chunk 1"))
    }

    @Test
    fun verify_detectsFullFileDigestMismatch() {
        val data = "abcdefghij".toByteArray()
        val chunks = FileDropChunkedSha256.chunkHashes(data, 4)
        val result = FileDropChunkedSha256.verify(
            data,
            chunks,
            expectedSha256 = "f".repeat(64),
            chunkSizeBytes = 4,
        )
        assertFalse(result.valid)
        assertEquals(3, result.chunksVerified)
        assertTrue(result.failureReason!!.contains("Full-file"))
    }

    @Test
    fun verify_rejectsManifestCountMismatchAndInvalidChunkSize() {
        val data = "abcdefghij".toByteArray()
        val mismatch = FileDropChunkedSha256.verify(
            data,
            listOf(sha256("abcd")),
            chunkSizeBytes = 4,
        )
        assertFalse(mismatch.valid)
        assertEquals(0, mismatch.chunksVerified)
        assertTrue(mismatch.failureReason!!.contains("manifest count mismatch"))

        val badChunkSize = FileDropChunkedSha256.verify(
            data,
            emptyList(),
            chunkSizeBytes = 0,
        )
        assertFalse(badChunkSize.valid)
    }

    // ── Engine: enqueue validation ─────────────────────────────────────────

    @Test
    fun engine_enqueue_populatesStateAndNormalizesPath() {
        val engine = SpatialFileDropShareEngine()
        val payload = "pdfdata".toByteArray()
        val result = engine.enqueueTransfer(
            request(
                relativePath = """Documents\report.pdf""",
                totalBytes = payload.size.toLong(),
                sourcePlatform = FileDropPeerPlatform.LINUX,
                peerAddress = "192.168.1.42",
                peerHostName = "  Workstation.local  ",
                createdAtMs = 1234L,
            ),
            payload,
        )
        val id = acceptedId(result)
        assertEquals("drop-1", id)
        val state = engine.transfer(id)!!
        assertEquals("Documents/report.pdf", state.relativePath)
        assertEquals("report.pdf", state.fileName)
        assertEquals(FileDropPeerPlatform.LINUX, state.sourcePlatform)
        assertEquals(FileDropPeerPlatform.AURA_COMPUTE_PUCK, state.destinationPlatform)
        assertEquals("192.168.1.42", state.peerAddress)
        assertEquals("Workstation.local", state.peerHostName)
        assertEquals(payload.size.toLong(), state.totalBytes)
        assertEquals(FileDropChunkedSha256.DEFAULT_CHUNK_SIZE_BYTES, state.chunkSizeBytes)
        assertEquals(1, state.totalChunks)
        assertEquals(FileDropChunkedSha256.sha256Hex(payload), state.sha256)
        assertEquals(listOf(FileDropChunkedSha256.sha256Hex(payload)), state.expectedChunkHashes)
        assertEquals(FileDropTransferStatus.QUEUED, state.status)
        assertEquals(0L, state.transferredBytes)
        assertEquals(1234L, state.createdAtMs)
        assertEquals(1234L, state.updatedAtMs)
        assertEquals(0, state.progressPercent)
        assertFalse(state.isTerminal)
        assertEquals(listOf(state), engine.transfers.value)
    }

    @Test
    fun engine_enqueue_preservesExplicitIdAndAvoidsAutoIdCollisions() {
        val engine = SpatialFileDropShareEngine()
        val payload = "ok".toByteArray()
        val explicit = engine.enqueueTransfer(
            request(relativePath = "a.txt", totalBytes = 2, id = "drop-1"),
            payload,
        )
        assertEquals("drop-1", acceptedId(explicit))
        val auto = engine.enqueueTransfer(
            request(relativePath = "b.txt", totalBytes = 2),
            payload,
        )
        assertEquals("drop-2", acceptedId(auto))
        val duplicate = engine.enqueueTransfer(
            request(relativePath = "c.txt", totalBytes = 2, id = "drop-1"),
            payload,
        )
        assertEquals(FileDropRejectionCode.DUPLICATE_ID, rejectedCode(duplicate))
    }

    @Test
    fun engine_enqueue_rejectsNonLanPeers() {
        val engine = SpatialFileDropShareEngine()
        val payload = "data".toByteArray()
        assertEquals(
            FileDropRejectionCode.INVALID_PEER,
            rejectedCode(engine.enqueueTransfer(request(peerAddress = "8.8.8.8", totalBytes = 4), payload)),
        )
        assertEquals(
            FileDropRejectionCode.INVALID_PEER,
            rejectedCode(engine.enqueueTransfer(request(peerAddress = "example.com", totalBytes = 4), payload)),
        )
        assertTrue(engine.transfers.value.isEmpty())
    }

    @Test
    fun engine_enqueue_respectsLoopbackPolicy() {
        val strict = SpatialFileDropShareEngine(FileDropSharePolicy(allowLoopback = false))
        val payload = "data".toByteArray()
        val rejected = strict.enqueueTransfer(
            request(peerAddress = "127.0.0.1", totalBytes = 4),
            payload,
        )
        assertEquals(FileDropRejectionCode.INVALID_PEER, rejectedCode(rejected))

        val permissive = SpatialFileDropShareEngine()
        assertTrue(
            permissive.enqueueTransfer(
                request(peerAddress = "127.0.0.1", totalBytes = 4),
                payload,
            ).accepted,
        )
    }

    @Test
    fun engine_enqueue_rejectsPathTraversalAndAbsolutePaths() {
        val engine = SpatialFileDropShareEngine()
        val payload = "data".toByteArray()
        listOf(
            "../secret.txt",
            "a/../b.txt",
            "/etc/passwd",
            "C:\\Windows\\evil.txt",
            "bad\u0000.txt",
        ).forEach { path ->
            val result = engine.enqueueTransfer(
                request(relativePath = path, totalBytes = 4),
                payload,
            )
            assertEquals(
                "unexpected result for $path: $result",
                FileDropRejectionCode.INVALID_PATH,
                rejectedCode(result),
            )
        }
    }

    @Test
    fun engine_enqueue_blocksExecutablesAndRequiresApkOptIn() {
        val engine = SpatialFileDropShareEngine()
        val payload = "data".toByteArray()
        listOf("tool.exe", "install.sh", "run.bat", "setup.msi").forEach { path ->
            val result = engine.enqueueTransfer(
                request(relativePath = path, totalBytes = 4),
                payload,
            )
            assertEquals(
                FileDropRejectionCode.BLOCKED_EXTENSION,
                rejectedCode(result),
            )
        }
        val apkBlocked = engine.enqueueTransfer(
            request(relativePath = "app.apk", totalBytes = 4),
            payload,
        )
        assertEquals(FileDropRejectionCode.BLOCKED_EXTENSION, rejectedCode(apkBlocked))

        val requestOptIn = engine.enqueueTransfer(
            request(relativePath = "app.apk", totalBytes = 4, apkOptIn = true),
            payload,
        )
        assertTrue(requestOptIn.accepted)

        val policyOptIn = SpatialFileDropShareEngine(
            FileDropSharePolicy(allowApkOptIn = true),
        )
        assertTrue(
            policyOptIn.enqueueTransfer(
                request(relativePath = "app.apk", totalBytes = 4),
                payload,
            ).accepted,
        )
    }

    @Test
    fun engine_enqueue_enforcesDefaultAndConfigurableMaxFileSize() {
        val engine = SpatialFileDropShareEngine()
        val overDefault = engine.enqueueTransfer(
            request(
                totalBytes = FileDropSharePolicy.DEFAULT_MAX_FILE_SIZE_BYTES + 1L,
            ),
            ByteArray(0),
        )
        assertEquals(FileDropRejectionCode.FILE_TOO_LARGE, rejectedCode(overDefault))

        val negative = engine.enqueueTransfer(
            request(totalBytes = -1L),
            ByteArray(0),
        )
        assertEquals(FileDropRejectionCode.INVALID_SIZE, rejectedCode(negative))

        val smallCap = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 4L, chunkSizeBytes = 2),
        )
        assertTrue(
            smallCap.enqueueTransfer(request(totalBytes = 4), "abcd".toByteArray()).accepted,
        )
        val tooBig = smallCap.enqueueTransfer(
            request(relativePath = "big.txt", totalBytes = 5),
            "abcde".toByteArray(),
        )
        assertEquals(FileDropRejectionCode.FILE_TOO_LARGE, rejectedCode(tooBig))
    }

    @Test
    fun engine_enqueue_rejectsSizeMismatchAndInvalidHashManifests() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefgh".toByteArray()
        assertEquals(
            FileDropRejectionCode.SIZE_MISMATCH,
            rejectedCode(
                engine.enqueueTransfer(
                    request(totalBytes = 9),
                    payload,
                ),
            ),
        )
        assertEquals(
            FileDropRejectionCode.INVALID_HASH,
            rejectedCode(
                engine.enqueueTransfer(
                    request(totalBytes = 8, expectedSha256 = "not-a-digest"),
                    payload,
                ),
            ),
        )
        assertEquals(
            FileDropRejectionCode.INVALID_HASH,
            rejectedCode(
                engine.enqueueTransfer(
                    request(totalBytes = 8, expectedChunkHashes = listOf("0".repeat(64))),
                    payload,
                ),
            ),
        )
        assertEquals(
            FileDropRejectionCode.INVALID_HASH,
            rejectedCode(
                engine.enqueueTransfer(
                    request(totalBytes = 8, expectedChunkHashes = listOf("xyz", "abc")),
                    payload,
                ),
            ),
        )
        val uppercaseManifest = listOf(
            sha256("abcd").uppercase(),
            sha256("efgh").uppercase(),
        )
        assertTrue(
            engine.enqueueTransfer(
                request(
                    totalBytes = 8,
                    expectedSha256 = FileDropChunkedSha256.sha256Hex(payload).uppercase(),
                    expectedChunkHashes = uppercaseManifest,
                ),
                payload,
            ).accepted,
        )
    }

    @Test
    fun engine_enqueue_rejectsNonPositiveChunkPolicy() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(chunkSizeBytes = 0),
        )
        val result = engine.enqueueTransfer(
            request(totalBytes = 4),
            "data".toByteArray(),
        )
        assertEquals(FileDropRejectionCode.INVALID_POLICY, rejectedCode(result))
    }

    // ── Engine: transfer lifecycle ─────────────────────────────────────────

    @Test
    fun engine_transfer_completesChunkByChunkWithSpeedAndEta() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "HelloWorld".toByteArray()
        val id = acceptedId(
            engine.enqueueTransfer(request(totalBytes = 10, id = "t1"), payload),
        )
        assertTrue(engine.startTransfer(id, 0L))
        assertEquals(FileDropTransferStatus.TRANSFERRING, engine.transfer(id)!!.status)
        assertEquals(id, engine.activeTransfer!!.id)

        val first = engine.advanceTransfer(id, 1000L)!!
        assertEquals(FileDropTransferStatus.TRANSFERRING, first.status)
        assertEquals(4L, first.transferredBytes)
        assertEquals(1, first.verifiedChunks)
        assertEquals(4.0, first.bytesPerSecond, 0.0001)
        assertEquals(2L, first.etaSeconds!!)
        assertEquals(40, first.progressPercent)
        assertEquals(6L, first.remainingBytes)
        assertEquals(listOf(sha256("Hell")), first.receivedChunkHashes)

        val second = engine.advanceTransfer(id, 2000L)!!
        assertEquals(8L, second.transferredBytes)
        assertEquals(2, second.verifiedChunks)
        assertEquals(4.0, second.bytesPerSecond, 0.0001)
        assertEquals(1L, second.etaSeconds!!)
        assertEquals(80, second.progressPercent)

        val done = engine.advanceTransfer(id, 3000L)!!
        assertEquals(FileDropTransferStatus.COMPLETED, done.status)
        assertEquals(10L, done.transferredBytes)
        assertEquals(3, done.verifiedChunks)
        assertEquals(0L, done.etaSeconds!!)
        assertEquals(FileDropChunkedSha256.sha256Hex(payload), done.verifiedSha256)
        assertEquals(done.sha256, done.verifiedSha256)
        assertEquals(100, done.progressPercent)
        assertEquals(1.0f, done.progressFraction, 0.0001f)
        assertEquals(0L, done.remainingBytes)
        assertEquals(3000L, done.completedAtMs)
        assertTrue(done.isTerminal)
        assertNull(done.failureReason)
        assertNull(engine.activeTransfer)
        assertEquals(
            listOf(sha256("Hell"), sha256("oWor"), sha256("ld")),
            done.receivedChunkHashes,
        )

        // Terminal transfers ignore further advance / start / cancel calls.
        assertEquals(done, engine.advanceTransfer(id, 4000L))
        assertFalse(engine.startTransfer(id, 4000L))
        assertFalse(engine.cancelTransfer(id, 4000L))
        assertFalse(engine.pauseTransfer(id))
    }

    @Test
    fun engine_transfer_chunkVerificationFailureFailsWithoutAdvancingBytes() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefghij".toByteArray()
        val badManifest = listOf(
            sha256("abcd"),
            "0".repeat(64),
            sha256("ij"),
        )
        val id = acceptedId(
            engine.enqueueTransfer(
                request(totalBytes = 10, expectedChunkHashes = badManifest),
                payload,
            ),
        )
        assertTrue(engine.startTransfer(id, 0L))
        val afterFirst = engine.advanceTransfer(id, 1000L)!!
        assertEquals(FileDropTransferStatus.TRANSFERRING, afterFirst.status)
        assertEquals(4L, afterFirst.transferredBytes)

        val failed = engine.advanceTransfer(id, 2000L)!!
        assertEquals(FileDropTransferStatus.FAILED, failed.status)
        assertEquals(4L, failed.transferredBytes)
        assertEquals(1, failed.verifiedChunks)
        assertTrue(failed.failureReason!!.contains("Chunk 1"))
        assertNull(failed.etaSeconds)
        assertTrue(failed.isTerminal)
        assertEquals(failed, engine.advanceTransfer(id, 3000L))
        assertFalse(engine.cancelTransfer(id, 3000L))
        assertFalse(engine.resumeTransfer(id, 3000L))
    }

    @Test
    fun engine_transfer_fullDigestMismatchFailsAtVerification() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefghij".toByteArray()
        val id = acceptedId(
            engine.enqueueTransfer(
                request(totalBytes = 10, expectedSha256 = "0".repeat(64)),
                payload,
            ),
        )
        assertTrue(engine.startTransfer(id, 0L))
        engine.advanceTransfer(id, 1000L)
        engine.advanceTransfer(id, 2000L)
        val failed = engine.advanceTransfer(id, 3000L)!!
        assertEquals(FileDropTransferStatus.FAILED, failed.status)
        assertEquals(3, failed.verifiedChunks)
        assertEquals(10L, failed.transferredBytes)
        assertEquals(FileDropChunkedSha256.sha256Hex(payload), failed.verifiedSha256)
        assertTrue(failed.failureReason!!.contains("Full-file SHA-256"))
        assertNull(failed.etaSeconds)
        assertTrue(failed.isTerminal)
    }

    @Test
    fun engine_transfer_pauseResumePreservesProgressAndExcludesPausedTime() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefghijkl".toByteArray()
        val id = acceptedId(
            engine.enqueueTransfer(request(totalBytes = 12, id = "paused"), payload),
        )
        assertFalse(engine.pauseTransfer(id))
        assertFalse(engine.resumeTransfer(id, 0L))
        assertTrue(engine.startTransfer(id, 0L))
        engine.advanceTransfer(id, 1000L)

        assertTrue(engine.pauseTransfer(id))
        val paused = engine.transfer(id)!!
        assertEquals(FileDropTransferStatus.PAUSED, paused.status)
        assertTrue(paused.isPaused)
        assertFalse(paused.isTerminal)
        assertEquals(4L, paused.transferredBytes)
        assertFalse(engine.pauseTransfer(id))

        // Time spent paused must not reduce throughput or inflate ETA.
        val unchanged = engine.advanceTransfer(id, 5000L)!!
        assertEquals(paused, unchanged)
        assertEquals(4L, unchanged.transferredBytes)

        assertTrue(engine.resumeTransfer(id, 10_000L))
        val resumed = engine.advanceTransfer(id, 11_000L)!!
        assertEquals(FileDropTransferStatus.TRANSFERRING, resumed.status)
        assertEquals(8L, resumed.transferredBytes)
        assertEquals(2, resumed.verifiedChunks)
        assertEquals(4.0, resumed.bytesPerSecond, 0.0001)
        assertEquals(1L, resumed.etaSeconds!!)

        val done = engine.advanceTransfer(id, 12_000L)!!
        assertEquals(FileDropTransferStatus.COMPLETED, done.status)
        assertEquals(12L, done.transferredBytes)
        assertEquals(3, done.verifiedChunks)
    }

    @Test
    fun engine_transfer_cancelWorksFromQueuedAndActiveAndBlocksFurtherWork() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefgh".toByteArray()

        val queuedId = acceptedId(
            engine.enqueueTransfer(request(relativePath = "queued.txt", totalBytes = 8, id = "q"), payload),
        )
        assertTrue(engine.cancelTransfer(queuedId, 10L))
        assertEquals(FileDropTransferStatus.CANCELLED, engine.transfer(queuedId)!!.status)
        assertFalse(engine.startTransfer(queuedId, 20L))
        assertFalse(engine.cancelTransfer(queuedId, 20L))

        val activeId = acceptedId(
            engine.enqueueTransfer(request(relativePath = "active.txt", totalBytes = 8, id = "a"), payload),
        )
        assertTrue(engine.startTransfer(activeId, 0L))
        engine.advanceTransfer(activeId, 1000L)
        assertTrue(engine.cancelTransfer(activeId, 2000L))
        val cancelled = engine.transfer(activeId)!!
        assertEquals(FileDropTransferStatus.CANCELLED, cancelled.status)
        assertEquals(4L, cancelled.transferredBytes)
        assertNull(cancelled.etaSeconds)
        assertTrue(cancelled.isTerminal)
        assertEquals(cancelled, engine.advanceTransfer(activeId, 3000L))
        assertFalse(engine.resumeTransfer(activeId, 3000L))
    }

    @Test
    fun engine_transfer_zeroByteFileCompletesOnStart() {
        val engine = SpatialFileDropShareEngine()
        val id = acceptedId(
            engine.enqueueTransfer(
                request(relativePath = "empty.txt", totalBytes = 0),
                ByteArray(0),
            ),
        )
        val queued = engine.transfer(id)!!
        assertEquals(0, queued.totalChunks)
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            queued.sha256,
        )
        assertTrue(engine.startTransfer(id, 50L))
        val done = engine.transfer(id)!!
        assertEquals(FileDropTransferStatus.COMPLETED, done.status)
        assertEquals(100, done.progressPercent)
        assertEquals(0L, done.etaSeconds!!)
        assertEquals(50L, done.completedAtMs)
        assertEquals(50L, done.startedAtMs)
    }

    // ── Engine: queue semantics ────────────────────────────────────────────

    @Test
    fun engine_queue_startsOldestQueuedTransferAndSerializesActiveWork() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefgh".toByteArray()
        val firstId = acceptedId(
            engine.enqueueTransfer(request(relativePath = "first.txt", totalBytes = 8, id = "first"), payload),
        )
        val secondId = acceptedId(
            engine.enqueueTransfer(request(relativePath = "second.txt", totalBytes = 8, id = "second"), payload),
        )
        assertEquals(listOf(firstId, secondId), engine.transfers.value.map { it.id })

        val started = engine.startNextTransfer(0L)!!
        assertEquals(firstId, started.id)
        assertEquals(FileDropTransferStatus.QUEUED, engine.transfer(secondId)!!.status)
        assertFalse(engine.startTransfer(secondId, 0L))
        assertNull(engine.startNextTransfer(0L))

        engine.advanceTransfer(firstId, 1000L)
        engine.advanceTransfer(firstId, 2000L)
        assertEquals(FileDropTransferStatus.COMPLETED, engine.transfer(firstId)!!.status)

        val next = engine.startNextTransfer(2000L)!!
        assertEquals(secondId, next.id)
        assertNull(engine.startNextTransfer(2000L))
        engine.advanceTransfer(secondId, 3000L)
        val secondDone = engine.advanceTransfer(secondId, 4000L)!!
        assertEquals(FileDropTransferStatus.COMPLETED, secondDone.status)
        assertNull(engine.startNextTransfer(5000L))
    }

    @Test
    fun engine_queue_resumeFailsWhileAnotherTransferIsActive() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefgh".toByteArray()
        val firstId = acceptedId(
            engine.enqueueTransfer(request(relativePath = "first.txt", totalBytes = 8, id = "first"), payload),
        )
        val secondId = acceptedId(
            engine.enqueueTransfer(request(relativePath = "second.txt", totalBytes = 8, id = "second"), payload),
        )
        assertTrue(engine.startTransfer(firstId, 0L))
        assertTrue(engine.pauseTransfer(firstId))
        assertTrue(engine.startTransfer(secondId, 0L))
        assertFalse(engine.resumeTransfer(firstId, 1000L))
        assertTrue(engine.cancelTransfer(secondId, 1000L))
        assertTrue(engine.resumeTransfer(firstId, 1000L))
    }

    @Test
    fun engine_unknownTransferIdsAreHandledSafely() {
        val engine = SpatialFileDropShareEngine()
        assertNull(engine.transfer("missing"))
        assertNull(engine.advanceTransfer("missing", 0L))
        assertFalse(engine.startTransfer("missing", 0L))
        assertFalse(engine.pauseTransfer("missing"))
        assertFalse(engine.resumeTransfer("missing", 0L))
        assertFalse(engine.cancelTransfer("missing", 0L))
        assertNull(engine.activeTransfer)
        assertTrue(engine.transfers.value.isEmpty())
    }

    @Test
    fun engine_transfersFlowPublishesEveryMutation() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "abcdefgh".toByteArray()
        val id = acceptedId(
            engine.enqueueTransfer(request(relativePath = "flow.txt", totalBytes = 8, id = "flow"), payload),
        )
        assertEquals(FileDropTransferStatus.QUEUED, engine.transfers.value.single().status)
        assertTrue(engine.startTransfer(id, 0L))
        assertEquals(FileDropTransferStatus.TRANSFERRING, engine.transfers.value.single().status)
        assertTrue(engine.pauseTransfer(id))
        assertEquals(FileDropTransferStatus.PAUSED, engine.transfers.value.single().status)
        assertTrue(engine.resumeTransfer(id, 100L))
        engine.advanceTransfer(id, 1100L)
        assertEquals(4L, engine.transfers.value.single().transferredBytes)
        engine.advanceTransfer(id, 2100L)
        assertEquals(FileDropTransferStatus.COMPLETED, engine.transfers.value.single().status)
    }

    // ── Serialization ──────────────────────────────────────────────────────

    @Test
    fun transferState_serializesAndDeserializesRoundTrip() {
        val engine = SpatialFileDropShareEngine(
            FileDropSharePolicy(maxFileSizeBytes = 1024L, chunkSizeBytes = 4),
        )
        val payload = "HelloWorld".toByteArray()
        val id = acceptedId(
            engine.enqueueTransfer(
                request(
                    relativePath = "Videos/clip.mp4",
                    totalBytes = 10,
                    id = "serialized",
                    sourcePlatform = FileDropPeerPlatform.WINDOWS,
                    destinationPlatform = FileDropPeerPlatform.PHONE,
                    peerHostName = "Desktop.local",
                ),
                payload,
            ),
        )
        assertTrue(engine.startTransfer(id, 0L))
        engine.advanceTransfer(id, 1000L)
        engine.advanceTransfer(id, 2000L)
        engine.advanceTransfer(id, 3000L)
        val state = engine.transfer(id)!!
        assertEquals(FileDropTransferStatus.COMPLETED, state.status)

        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(state)
        assertTrue(encoded.contains("\"status\":\"COMPLETED\""))
        assertTrue(encoded.contains("\"relativePath\":\"Videos/clip.mp4\""))
        val decoded = json.decodeFromString<FileDropTransferState>(encoded)
        assertEquals(state, decoded)
    }

    @Test
    fun policy_serializesWithDocumentedDefaults() {
        val policy = FileDropSharePolicy()
        assertEquals(256L * 1024L * 1024L, policy.maxFileSizeBytes)
        assertEquals(FileDropChunkedSha256.DEFAULT_CHUNK_SIZE_BYTES, policy.chunkSizeBytes)
        assertFalse(policy.allowApkOptIn)
        assertTrue(policy.allowLoopback)

        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(policy)
        val decoded = json.decodeFromString<FileDropSharePolicy>(encoded)
        assertEquals(policy, decoded)
    }
}
