package com.bloodaura.workspace.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalNetworkMediaClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ── Share configuration ──────────────────────────────────────────────────

    @Test
    fun smbConfig_buildsEncodedUrisAndDefaultPort() {
        val share = NetworkShareConfig(
            id = "nas",
            displayName = "NAS Movies",
            protocol = NetworkShareProtocol.SMB,
            host = "192.168.1.10",
            shareName = "Media",
            basePath = "Movies",
            username = "aura",
            password = "super-secret",
        )

        assertEquals(445, share.effectivePort)
        assertTrue(share.isValid())
        assertEquals("smb://192.168.1.10/Media/Movies", share.uriFor())
        assertEquals(
            "smb://192.168.1.10/Media/Movies/Inception%20%282010%29/movie.mkv",
            share.uriFor("Inception (2010)/movie.mkv"),
        )
        assertNull(share.webDavBaseUrl())
        assertNull(share.localRootPath())
        assertFalse(share.toString().contains("super-secret"))
    }

    @Test
    fun smbConfig_includesNonDefaultPortAndIpv6Brackets() {
        val share = NetworkShareConfig(
            id = "nas",
            protocol = NetworkShareProtocol.SMB,
            host = "fe80::1",
            port = 1445,
            shareName = "Video",
        )
        assertEquals(1445, share.effectivePort)
        assertEquals("smb://[fe80::1]:1445/Video", share.uriFor())
    }

    @Test
    fun webDavConfig_usesHttpsByDefaultAndEncodesRelativePaths() {
        val secure = NetworkShareConfig(
            id = "dav",
            protocol = NetworkShareProtocol.WEBDAV,
            host = "nas.local",
            basePath = "dav",
        )
        assertEquals(443, secure.effectivePort)
        assertTrue(secure.isValid())
        assertEquals("https://nas.local/dav", secure.webDavBaseUrl())
        assertEquals("https://nas.local/dav/My%20Movie.mkv", secure.uriFor("My Movie.mkv"))
        assertEquals("https://nas.local/dav/My%20Movie.mkv", secure.webDavUrl("My Movie.mkv"))

        val plain = NetworkShareConfig(
            id = "dav-plain",
            protocol = NetworkShareProtocol.WEBDAV,
            host = "nas.local",
            port = 8080,
            basePath = "/dav/",
            encrypted = false,
        )
        assertEquals(8080, plain.effectivePort)
        assertEquals("http://nas.local:8080/dav", plain.webDavBaseUrl())
    }

    @Test
    fun webDavConfig_supportsExplicitBaseUrlWithOrWithoutScheme() {
        val explicit = NetworkShareConfig(
            id = "cloud",
            protocol = NetworkShareProtocol.WEBDAV,
            baseUrl = "https://cloud.example.com:9443/remote.php/dav/files/aura",
        )
        assertEquals("https://cloud.example.com:9443/remote.php/dav/files/aura", explicit.webDavBaseUrl())
        assertEquals(
            "https://cloud.example.com:9443/remote.php/dav/files/aura/Shows/Episode%201.mkv",
            explicit.uriFor("Shows/Episode 1.mkv"),
        )

        val schemeLess = NetworkShareConfig(
            id = "local-dav",
            protocol = NetworkShareProtocol.WEBDAV,
            baseUrl = "nas.local/dav",
            encrypted = false,
        )
        assertEquals("http://nas.local/dav", schemeLess.webDavBaseUrl())
    }

    @Test
    fun localStorageConfig_resolvesUsbMountPaths() {
        val share = NetworkShareConfig(
            id = "usb",
            protocol = NetworkShareProtocol.LOCAL_STORAGE,
            basePath = "/storage/emulated/0/Movies/",
        )
        assertNull(share.effectivePort)
        assertEquals("/storage/emulated/0/Movies", share.localRootPath())
        assertEquals("/storage/emulated/0/Movies", share.uriFor())
        assertEquals("/storage/emulated/0/Movies/Season 1/e01.mkv", share.uriFor("/Season 1/e01.mkv"))
        assertEquals("/storage/emulated/0/Movies/a/b.mkv", share.uriFor("a\\b.mkv"))
        assertNull(share.webDavBaseUrl())
    }

    @Test
    fun shareConfig_validationReportsProtocolSpecificProblems() {
        val badSmb = NetworkShareConfig(id = "", protocol = NetworkShareProtocol.SMB, port = 0)
        val problems = badSmb.validate()
        assertTrue(problems.any { it.contains("Share id") })
        assertTrue(problems.any { it.contains("port", ignoreCase = true) })
        assertTrue(problems.any { it.contains("host") })
        assertTrue(problems.any { it.contains("shareName") })
        assertFalse(badSmb.isValid())

        val badDav = NetworkShareConfig(id = "dav", protocol = NetworkShareProtocol.WEBDAV, baseUrl = "ftp://bad")
        assertTrue(badDav.validate().any { it.contains("http") })

        val badLocal = NetworkShareConfig(id = "usb", protocol = NetworkShareProtocol.LOCAL_STORAGE)
        assertTrue(badLocal.validate().any { it.contains("basePath") })

        val validLocal = NetworkShareConfig(id = "usb", protocol = NetworkShareProtocol.LOCAL_STORAGE, basePath = "/mnt/usb")
        assertTrue(validLocal.validate().isEmpty())
    }

    // ── WebDAV PROPFIND parser ───────────────────────────────────────────────

    private val samplePropfind = """
        <?xml version="1.0" encoding="utf-8"?>
        <d:multistatus xmlns:d="DAV:">
          <d:response>
            <d:href>/dav/</d:href>
            <d:propstat>
              <d:prop>
                <d:displayname>Media</d:displayname>
                <d:resourcetype><d:collection/></d:resourcetype>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
          </d:response>
          <d:response>
            <d:href>/dav/My%20Movie%20%282024%29.mkv</d:href>
            <d:propstat>
              <d:prop><d:getcontentlength>123</d:getcontentlength></d:prop>
              <d:status>HTTP/1.1 404 Not Found</d:status>
            </d:propstat>
            <d:propstat>
              <d:prop>
                <d:displayname>My Movie (2024).mkv</d:displayname>
                <d:resourcetype/>
                <d:getcontentlength>2147483648</d:getcontentlength>
                <d:getcontenttype>video/x-matroska</d:getcontenttype>
                <d:getlastmodified>Mon, 01 Jan 2024 12:00:00 GMT</d:getlastmodified>
                <d:getetag>"abc123"</d:getetag>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
          </d:response>
          <d:response>
            <d:href>/dav/My%20Movie%20%282024%29.en.srt</d:href>
            <d:propstat>
              <d:prop>
                <d:resourcetype/>
                <d:getcontentlength>4096</d:getcontentlength>
                <d:getcontenttype>application/x-subrip</d:getcontenttype>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
          </d:response>
          <d:response>
            <d:href>/dav/Season%201/</d:href>
            <d:propstat>
              <d:prop>
                <d:resourcetype><d:collection/></d:resourcetype>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
          </d:response>
        </d:multistatus>
    """.trimIndent()

    @Test
    fun propfindParser_parsesCollectionsFilesMetadataAndResolvedHrefs() {
        val entries = WebDavPropfindParser.parse(samplePropfind, "https://nas.local:8443/dav/")
        assertEquals(4, entries.size)

        val root = entries[0]
        assertTrue(root.isCollection)
        assertEquals("Media", root.name)
        assertEquals("https://nas.local:8443/dav/", root.href)
        assertNull(root.contentLength)
        assertEquals("https://nas.local:8443", root.parentHref)

        val movie = entries[1]
        assertFalse(movie.isCollection)
        assertEquals("My Movie (2024).mkv", movie.name)
        assertEquals("mkv", movie.extension)
        assertEquals(2_147_483_648L, movie.contentLength)
        assertEquals("video/x-matroska", movie.contentType)
        assertEquals(1_704_110_400_000L, movie.lastModifiedEpochMillis)
        assertEquals("\"abc123\"", movie.etag)
        assertEquals("https://nas.local:8443/dav/My%20Movie%20%282024%29.mkv", movie.href)
        assertEquals("https://nas.local:8443/dav", movie.parentHref)

        val subtitle = entries[2]
        assertEquals("My Movie (2024).en.srt", subtitle.name)
        assertEquals(4096L, subtitle.contentLength)
        assertEquals("srt", subtitle.extension)

        val season = entries[3]
        assertTrue(season.isCollection)
        assertEquals("Season 1", season.name)
        assertNull(season.contentLength)
    }

    @Test
    fun propfindParser_parseChildrenExcludesRequestedCollectionSelfEntry() {
        val entries = WebDavPropfindParser.parseChildren(samplePropfind, "https://nas.local:8443/dav/")
        assertEquals(3, entries.size)
        assertTrue(entries.none { it.href == "https://nas.local:8443/dav/" })
        assertEquals(
            listOf("My Movie (2024).mkv", "My Movie (2024).en.srt", "Season 1"),
            entries.map { it.name },
        )
    }

    @Test
    fun propfindParser_handlesDefaultNamespaceAndRelativeHrefs() {
        val xml = """
            <multistatus xmlns="DAV:">
              <response>
                <href>Episode%201.mkv</href>
                <propstat>
                  <prop>
                    <resourcetype/>
                    <getcontentlength>42</getcontentlength>
                  </prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
            </multistatus>
        """.trimIndent()
        val entries = WebDavPropfindParser.parse(xml, "https://dav.example/shows/")
        assertEquals(1, entries.size)
        assertEquals("Episode 1.mkv", entries[0].name)
        assertEquals(42L, entries[0].contentLength)
        assertEquals("https://dav.example/shows/Episode%201.mkv", entries[0].href)
    }

    @Test
    fun propfindParser_handlesInvalidStatusPropstatAndMissingHrefs() {
        val xml = """
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/bad.txt</d:href>
                <d:propstat><d:prop><d:getcontentlength>oops</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:propstat><d:prop><d:displayname>No href</d:displayname></d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val entries = WebDavPropfindParser.parse(xml)
        assertEquals(1, entries.size)
        assertEquals("bad.txt", entries[0].name)
        assertNull(entries[0].contentLength)
        assertNull(entries[0].lastModifiedEpochMillis)
    }

    @Test
    fun propfindParser_malformedOrBlankXmlReturnsEmptyList() {
        assertTrue(WebDavPropfindParser.parse("").isEmpty())
        assertTrue(WebDavPropfindParser.parse("   ").isEmpty())
        assertTrue(WebDavPropfindParser.parse("<d:multistatus").isEmpty())
        assertTrue(WebDavPropfindParser.parse("not xml at all").isEmpty())
        assertTrue(WebDavPropfindParser.parse("<multistatus/>").isEmpty())
    }

    @Test
    fun webDavEntry_convertsToMediaFile() {
        val entry = WebDavEntry(
            href = "https://nas/dav/Movie.mkv",
            name = "Movie.mkv",
            isCollection = false,
            contentLength = 1024L,
            lastModifiedEpochMillis = 5L,
        )
        val file = entry.toMediaFile()
        assertEquals("Movie.mkv", file.name)
        assertEquals("https://nas/dav/Movie.mkv", file.path)
        assertEquals(1024L, file.sizeBytes)
        assertEquals(5L, file.lastModifiedEpochMillis)
        assertFalse(file.isDirectory)
        assertTrue(file.isVideo)
    }

    // ── Media inventory + subtitle sidecar matcher ───────────────────────────

    @Test
    fun mediaFile_classifiesExtensionsAndBaseName() {
        val video = MediaFile("Movie.2024.MKV")
        assertEquals("mkv", video.extension)
        assertEquals("Movie.2024", video.baseName)
        assertEquals(MediaFileKind.VIDEO, video.kind)
        assertTrue(video.isVideo)

        assertTrue(MediaFile("track.flac").isAudio)
        assertTrue(MediaFile("subs.vtt").isSubtitle)
        assertEquals(MediaFileKind.OTHER, MediaFile("poster.jpg").kind)
        assertEquals(MediaFileKind.DIRECTORY, MediaFile("Folder.MKV", isDirectory = true).kind)
    }

    @Test
    fun sidecarMatcher_pairsExactAndLanguageVariantSubtitles() {
        val files = listOf(
            MediaFile("Movie.mkv", sizeBytes = 8_000_000_000L),
            MediaFile("movie.srt"),
            MediaFile("Movie.en.vtt"),
            MediaFile("Movie.en.forced.srt"),
            MediaFile("Movie.eng.sdh.ass"),
            MediaFile("Movie.hi.srt"),
            MediaFile("Movie.en.hi.srt"),
            MediaFile("Movie.forced.srt"),
            MediaFile("Movie 2.srt"),
            MediaFile("Movie.mka"),
            MediaFile("Song.mp3"),
            MediaFile("poster.jpg"),
            MediaFile("Folder.mkv", isDirectory = true),
        )
        val library = MediaSidecarMatcher.index(files)
        assertEquals(1, library.bundles.size)

        val bundle = library.bundles.single()
        assertEquals("Movie.mkv", bundle.video.name)
        assertTrue(bundle.hasSubtitles)
        assertEquals(7, bundle.subtitles.size)

        val byName = bundle.subtitles.associateBy { it.file.name }
        val exact = byName.getValue("movie.srt")
        assertEquals(SubtitleFormat.SRT, exact.format)
        assertEquals(SubtitleMatchType.EXACT, exact.matchType)
        assertNull(exact.languageTag)

        val englishVtt = byName.getValue("Movie.en.vtt")
        assertEquals(SubtitleFormat.VTT, englishVtt.format)
        assertEquals("en", englishVtt.languageTag)
        assertEquals(SubtitleMatchType.LANGUAGE_VARIANT, englishVtt.matchType)
        assertFalse(englishVtt.isForced)

        val forcedEn = byName.getValue("Movie.en.forced.srt")
        assertEquals("en", forcedEn.languageTag)
        assertTrue(forcedEn.isForced)
        assertEquals(SubtitleMatchType.LANGUAGE_VARIANT, forcedEn.matchType)

        val sdh = byName.getValue("Movie.eng.sdh.ass")
        assertEquals("en", sdh.languageTag)
        assertTrue(sdh.isHearingImpaired)
        assertEquals(SubtitleFormat.ASS, sdh.format)

        val hindi = byName.getValue("Movie.hi.srt")
        assertEquals("hi", hindi.languageTag)
        assertFalse(hindi.isHearingImpaired)
        assertEquals(SubtitleMatchType.LANGUAGE_VARIANT, hindi.matchType)

        val englishHi = byName.getValue("Movie.en.hi.srt")
        assertEquals("en", englishHi.languageTag)
        assertTrue(englishHi.isHearingImpaired)

        val forcedOnly = byName.getValue("Movie.forced.srt")
        assertTrue(forcedOnly.isForced)
        assertNull(forcedOnly.languageTag)
        assertEquals(SubtitleMatchType.FLAG_VARIANT, forcedOnly.matchType)

        assertTrue(bundle.externalAudioTracks.any { it.name == "Movie.mka" })
        assertEquals(listOf("Song.mp3"), library.audioFiles.map { it.name })
        assertEquals(listOf("Movie 2.srt"), library.unmatchedSubtitles.map { it.name })
        assertEquals(listOf("poster.jpg"), library.otherFiles.map { it.name })
        assertEquals(1, library.totalVideoCount)
        assertEquals(8, library.totalSubtitleCount)
    }

    @Test
    fun sidecarMatcher_prefersLongestVideoStemAndDoesNotCrossMatchSequels() {
        val files = listOf(
            MediaFile("Show.mkv"),
            MediaFile("Show.S01E01.mkv"),
            MediaFile("Show.S01E01.en.srt"),
            MediaFile("Show.srt"),
            MediaFile("Show.S01E02.srt"),
        )
        val bundles = MediaSidecarMatcher.match(files).associateBy { it.video.name }
        assertEquals(2, bundles.size)

        val show = bundles.getValue("Show.mkv")
        assertEquals(listOf("Show.srt"), show.subtitles.map { it.file.name })

        val episode = bundles.getValue("Show.S01E01.mkv")
        assertEquals(listOf("Show.S01E01.en.srt"), episode.subtitles.map { it.file.name })
        assertEquals("en", episode.subtitles.single().languageTag)

        val library = MediaSidecarMatcher.index(files)
        assertEquals(listOf("Show.S01E02.srt"), library.unmatchedSubtitles.map { it.name })
    }

    @Test
    fun sidecarMatcher_rejectsUnknownSuffixTokensAndPairingNonBoundaryNames() {
        val files = listOf(
            MediaFile("Movie.mkv"),
            MediaFile("Movie.2024.en.srt"),
            MediaFile("MovieX.srt"),
            MediaFile("Movie2.srt"),
            MediaFile("Movieextra.en.srt"),
        )
        val bundle = MediaSidecarMatcher.match(files).single()
        assertTrue(bundle.subtitles.isEmpty())
    }

    @Test
    fun sidecarMatcher_preferredSubtitlePrioritizesDefaultExactEnglishThenName() {
        val files = listOf(
            MediaFile("Movie.mp4"),
            MediaFile("Movie.srt"),
            MediaFile("Movie.en.srt"),
            MediaFile("Movie.en.default.vtt"),
            MediaFile("Movie.de.srt"),
        )
        val bundle = MediaSidecarMatcher.match(files).single()
        assertEquals(4, bundle.subtitles.size)
        assertEquals("Movie.en.default.vtt", bundle.preferredSubtitle?.file?.name)

        val english = bundle.subtitlesForLanguage("EN")
        assertEquals(2, english.size)
        assertTrue(english.all { it.languageTag == "en" })
        assertTrue(bundle.subtitlesForLanguage("ja").isEmpty())
    }

    @Test
    fun sidecarMatcher_pairsSameStemDuplicateContainersAndAudioVariants() {
        val files = listOf(
            MediaFile("Concert.mkv"),
            MediaFile("Concert.mp4"),
            MediaFile("Concert.en.srt"),
            MediaFile("Concert.flac"),
            MediaFile("Concert.commentary.mka"),
        )
        val bundles = MediaSidecarMatcher.match(files).associateBy { it.video.name }
        assertEquals(2, bundles.size)
        bundles.values.forEach { bundle ->
            assertEquals(listOf("Concert.en.srt"), bundle.subtitles.map { it.file.name })
            assertEquals(
                listOf("Concert.commentary.mka", "Concert.flac"),
                bundle.externalAudioTracks.map { it.name },
            )
        }
        val library = MediaSidecarMatcher.index(files)
        assertTrue(library.audioFiles.isEmpty())
    }

    @Test
    fun subtitlesFor_returnsOnlySubtitlesForRequestedVideo() {
        val video = MediaFile("Film.mkv")
        val files = listOf(
            video,
            MediaFile("Film.srt"),
            MediaFile("Film.fr.vtt"),
            MediaFile("Other.srt"),
        )
        val subtitles = MediaSidecarMatcher.subtitlesFor(video, files)
        assertEquals(listOf("Film.fr.vtt", "Film.srt"), subtitles.map { it.file.name })
        assertTrue(MediaSidecarMatcher.subtitlesFor(MediaFile("note.txt"), files).isEmpty())
        assertTrue(MediaSidecarMatcher.match(emptyList()).isEmpty())
        assertTrue(MediaSidecarMatcher.match(listOf(MediaFile("only.srt"))).isEmpty())
    }

    // ── Snapdragon Reality Elite codec capability scorer ─────────────────────

    @Test
    fun codecCapabilities_exposeSnapdragonRealityEliteDecodeEnvelope() {
        val av1 = SnapdragonRealityEliteCodecScorer.videoCapability(VideoCodec.AV1)
        assertNotNull(av1)
        assertEquals(7680, av1?.maxWidth)
        assertEquals(4320, av1?.maxHeight)
        assertEquals(10, av1?.maxBitDepth)
        assertTrue(av1?.hardwareDecode == true)

        val hevc = SnapdragonRealityEliteCodecScorer.videoCapability(VideoCodec.HEVC)
        assertTrue(hevc?.supportedColorProfiles?.contains(ColorProfile.DOLBY_VISION) == true)
        val h264 = SnapdragonRealityEliteCodecScorer.videoCapability(VideoCodec.H264)
        assertEquals(8, h264?.maxBitDepth)
        assertNull(SnapdragonRealityEliteCodecScorer.videoCapability(VideoCodec.UNKNOWN))

        val eac3 = SnapdragonRealityEliteCodecScorer.audioCapability(AudioCodec.EAC3)
        assertTrue(eac3?.supportsObjectAudio == true)
        assertTrue(SnapdragonRealityEliteCodecScorer.audioCapability(AudioCodec.OPUS)?.hardwareDecode == true)
        assertTrue(SnapdragonRealityEliteCodecScorer.audioCapability(AudioCodec.AC3)?.hardwareDecode == true)
        assertEquals(false, SnapdragonRealityEliteCodecScorer.audioCapability(AudioCodec.DOLBY_TRUEHD)?.hardwareDecode)
    }

    @Test
    fun scoreVideo_awardsHardwarePathToAv1HevcVp9AndH264WithinLimits() {
        val av1 = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.AV1, width = 1920, height = 1080, frameRate = 30.0, bitDepth = 10),
        )
        assertEquals(PlaybackSupport.HARDWARE, av1.support)
        assertTrue(av1.hardwareAccelerated)
        assertEquals(100, av1.score)
        assertTrue(av1.notes.any { it.contains("10-bit") })

        val av1UhdHdr = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(
                codec = VideoCodec.AV1,
                width = 3840,
                height = 2160,
                frameRate = 60.0,
                bitDepth = 10,
                colorProfile = ColorProfile.HDR10,
            ),
        )
        assertEquals(PlaybackSupport.HARDWARE, av1UhdHdr.support)
        assertEquals(96, av1UhdHdr.score)

        val hevc = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(
                codec = VideoCodec.HEVC,
                profile = "Main10",
                width = 3840,
                height = 2160,
                frameRate = 60.0,
                bitDepth = 10,
                colorProfile = ColorProfile.HDR10,
            ),
        )
        assertEquals(PlaybackSupport.HARDWARE, hevc.support)
        assertTrue(hevc.hardwareAccelerated)
        assertEquals(91, hevc.score)

        val dolbyVision = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(
                codec = VideoCodec.HEVC,
                profile = "Main10",
                width = 3840,
                height = 2160,
                frameRate = 60.0,
                bitDepth = 10,
                colorProfile = ColorProfile.DOLBY_VISION,
            ),
        )
        assertEquals(PlaybackSupport.HARDWARE, dolbyVision.support)
        assertEquals(89, dolbyVision.score)
        assertTrue(dolbyVision.notes.any { it.contains("Dolby Vision") })

        val vp9 = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(
                codec = VideoCodec.VP9,
                profile = "Profile 2",
                width = 3840,
                height = 2160,
                frameRate = 60.0,
                bitDepth = 10,
                colorProfile = ColorProfile.HDR10,
            ),
        )
        assertEquals(PlaybackSupport.HARDWARE, vp9.support)
        assertEquals(84, vp9.score)

        val h264 = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(
                codec = VideoCodec.H264,
                profile = "High",
                width = 1920,
                height = 1080,
                frameRate = 60.0,
                bitDepth = 8,
            ),
        )
        assertEquals(PlaybackSupport.HARDWARE, h264.support)
        assertTrue(h264.hardwareAccelerated)
        assertEquals(76, h264.score)

        val vertical = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.HEVC, width = 2160, height = 3840, frameRate = 60.0, bitDepth = 10),
        )
        assertEquals(PlaybackSupport.HARDWARE, vertical.support)
    }

    @Test
    fun scoreVideo_fallsBackToSoftwareWhenHardwareLimitsAreExceeded() {
        val h264TenBit = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.H264, profile = "High", width = 3840, height = 2160, frameRate = 60.0, bitDepth = 10),
        )
        assertEquals(PlaybackSupport.SOFTWARE_FALLBACK, h264TenBit.support)
        assertFalse(h264TenBit.hardwareAccelerated)
        assertEquals(27, h264TenBit.score)
        assertTrue(h264TenBit.notes.any { it.contains("10-bit") })

        val av1HighFps = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.AV1, width = 7680, height = 4320, frameRate = 120.0, bitDepth = 10),
        )
        assertEquals(PlaybackSupport.SOFTWARE_FALLBACK, av1HighFps.support)
        assertFalse(av1HighFps.hardwareAccelerated)
        assertEquals(35, av1HighFps.score)

        val h264HighBitrate = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.H264, width = 1920, height = 1080, frameRate = 30.0, bitDepth = 8, bitrateKbps = 80_000),
        )
        assertEquals(PlaybackSupport.SOFTWARE_FALLBACK, h264HighBitrate.support)

        val unsupportedProfile = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.HEVC, profile = "Main 4:4:4", width = 1920, height = 1080, bitDepth = 10),
        )
        assertEquals(PlaybackSupport.SOFTWARE_FALLBACK, unsupportedProfile.support)
    }

    @Test
    fun scoreVideo_returnsUnsupportedForUnknownInvalidAndFarOutOfSpecStreams() {
        val unknown = SnapdragonRealityEliteCodecScorer.scoreVideo(VideoStreamInfo(codec = VideoCodec.UNKNOWN))
        assertEquals(PlaybackSupport.UNSUPPORTED, unknown.support)
        assertFalse(unknown.hardwareAccelerated)
        assertEquals(0, unknown.score)

        val invalid = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.AV1, width = 0, height = 1080, frameRate = 30.0),
        )
        assertEquals(PlaybackSupport.UNSUPPORTED, invalid.support)
        assertEquals(0, invalid.score)

        val sixteenK = SnapdragonRealityEliteCodecScorer.scoreVideo(
            VideoStreamInfo(codec = VideoCodec.AV1, width = 15360, height = 8640, frameRate = 60.0, bitDepth = 10),
        )
        assertEquals(PlaybackSupport.UNSUPPORTED, sixteenK.support)
        assertEquals(0, sixteenK.score)
    }

    @Test
    fun scoreAudio_ratesOpusAc3DolbyAndFallbacks() {
        val opus = SnapdragonRealityEliteCodecScorer.scoreAudio(AudioStreamInfo(codec = AudioCodec.OPUS))
        assertEquals(PlaybackSupport.HARDWARE, opus.support)
        assertTrue(opus.hardwareAccelerated)
        assertEquals(98, opus.score)

        val opus8 = SnapdragonRealityEliteCodecScorer.scoreAudio(AudioStreamInfo(codec = AudioCodec.OPUS, channels = 8))
        assertEquals(96, opus8.score)
        assertTrue(opus8.notes.any { it.contains("8-channel") })

        val eac3Atmos = SnapdragonRealityEliteCodecScorer.scoreAudio(
            AudioStreamInfo(codec = AudioCodec.EAC3, channels = 6, objectAudio = true),
        )
        assertEquals(PlaybackSupport.HARDWARE, eac3Atmos.support)
        assertEquals(93, eac3Atmos.score)
        assertTrue(eac3Atmos.notes.any { it.contains("Atmos") })

        val ac3 = SnapdragonRealityEliteCodecScorer.scoreAudio(AudioStreamInfo(codec = AudioCodec.AC3, channels = 6))
        assertEquals(PlaybackSupport.HARDWARE, ac3.support)
        assertEquals(90, ac3.score)

        val ac3TooManyChannels = SnapdragonRealityEliteCodecScorer.scoreAudio(AudioStreamInfo(codec = AudioCodec.AC3, channels = 8))
        assertEquals(PlaybackSupport.SOFTWARE_FALLBACK, ac3TooManyChannels.support)
        assertEquals(41, ac3TooManyChannels.score)

        val trueHd = SnapdragonRealityEliteCodecScorer.scoreAudio(
            AudioStreamInfo(codec = AudioCodec.DOLBY_TRUEHD, channels = 8, objectAudio = true),
        )
        assertEquals(PlaybackSupport.HARDWARE_LIMITED, trueHd.support)
        assertFalse(trueHd.hardwareAccelerated)
        assertEquals(66, trueHd.score)

        val opusHighSampleRate = SnapdragonRealityEliteCodecScorer.scoreAudio(
            AudioStreamInfo(codec = AudioCodec.OPUS, sampleRateHz = 96_000),
        )
        assertEquals(PlaybackSupport.SOFTWARE_FALLBACK, opusHighSampleRate.support)
        assertEquals(44, opusHighSampleRate.score)

        val unknown = SnapdragonRealityEliteCodecScorer.scoreAudio(AudioStreamInfo(codec = AudioCodec.UNKNOWN))
        assertEquals(PlaybackSupport.UNSUPPORTED, unknown.support)
        assertEquals(0, unknown.score)

        val invalid = SnapdragonRealityEliteCodecScorer.scoreAudio(AudioStreamInfo(codec = AudioCodec.AAC, channels = 0))
        assertEquals(PlaybackSupport.UNSUPPORTED, invalid.support)
    }

    @Test
    fun scoreProbe_combinesVideoAndBestAudioIntoReport() {
        val probe = MediaProbe(
            video = VideoStreamInfo(
                codec = VideoCodec.AV1,
                width = 3840,
                height = 2160,
                frameRate = 60.0,
                bitDepth = 10,
                colorProfile = ColorProfile.HDR10,
            ),
            audioTracks = listOf(
                AudioStreamInfo(codec = AudioCodec.DOLBY_TRUEHD, channels = 8, objectAudio = true),
                AudioStreamInfo(codec = AudioCodec.EAC3, channels = 6, objectAudio = true),
                AudioStreamInfo(codec = AudioCodec.AAC, channels = 2),
            ),
            durationMs = 7_200_000L,
        )
        val report = SnapdragonRealityEliteCodecScorer.score(probe)
        assertEquals(PlaybackSupport.HARDWARE, report.support)
        assertTrue(report.hardwareDecode)
        assertEquals(96, report.videoScore?.score)
        assertEquals(3, report.audioScores.size)
        assertEquals("AAC", report.audioScore?.codecLabel)
        assertEquals(95, report.audioScore?.score)
        assertEquals(96, report.overallScore)
        assertEquals(120, report.recommendedRefreshHz)
        assertTrue(report.notes.any { it.contains("HDR10") })
        assertTrue(
            report.audioScores.first { it.codecLabel.contains("E-AC-3") }.notes.any { it.contains("Atmos") },
        )
    }

    @Test
    fun scoreProbe_marksLimitedAudioAndSoftwareVideoTransparently() {
        val limited = SnapdragonRealityEliteCodecScorer.score(
            MediaProbe(
                video = VideoStreamInfo(codec = VideoCodec.HEVC, width = 1920, height = 1080, frameRate = 24.0, bitDepth = 10),
                audioTracks = listOf(AudioStreamInfo(codec = AudioCodec.DOLBY_TRUEHD, channels = 8, objectAudio = true)),
            ),
        )
        assertEquals(PlaybackSupport.HARDWARE_LIMITED, limited.support)
        assertFalse(limited.hardwareDecode)
        assertEquals(88, limited.overallScore)
        assertEquals(72, limited.recommendedRefreshHz)

        val software = SnapdragonRealityEliteCodecScorer.score(
            MediaProbe(
                video = VideoStreamInfo(codec = VideoCodec.H264, width = 3840, height = 2160, frameRate = 30.0, bitDepth = 10),
                audioTracks = listOf(AudioStreamInfo(codec = AudioCodec.OPUS)),
            ),
        )
        assertEquals(PlaybackSupport.SOFTWARE_FALLBACK, software.support)
        assertFalse(software.hardwareDecode)
        assertEquals(90, software.recommendedRefreshHz)

        val audioOnly = SnapdragonRealityEliteCodecScorer.score(
            MediaProbe(video = null, audioTracks = listOf(AudioStreamInfo(codec = AudioCodec.OPUS))),
        )
        assertEquals(PlaybackSupport.HARDWARE, audioOnly.support)
        assertTrue(audioOnly.hardwareDecode)
        assertNull(audioOnly.videoScore)
        assertEquals(98, audioOnly.overallScore)
        assertEquals(72, audioOnly.recommendedRefreshHz)

        val unsupportedVideo = SnapdragonRealityEliteCodecScorer.score(
            MediaProbe(
                video = VideoStreamInfo(codec = VideoCodec.UNKNOWN),
                audioTracks = listOf(AudioStreamInfo(codec = AudioCodec.OPUS)),
            ),
        )
        assertEquals(PlaybackSupport.UNSUPPORTED, unsupportedVideo.support)
        assertEquals(0, unsupportedVideo.overallScore)
        assertFalse(unsupportedVideo.hardwareDecode)

        val empty = SnapdragonRealityEliteCodecScorer.score(MediaProbe())
        assertEquals(PlaybackSupport.UNSUPPORTED, empty.support)
        assertEquals(0, empty.overallScore)
        assertNull(empty.videoScore)
        assertNull(empty.audioScore)
        assertTrue(empty.notes.any { it.contains("No decodable") })
    }

    @Test
    fun scorer_picksBestVideoStreamAndRefreshCadence() {
        val av1Uhd = VideoStreamInfo(codec = VideoCodec.AV1, width = 3840, height = 2160, frameRate = 60.0, bitDepth = 10)
        val hevcUhd = VideoStreamInfo(codec = VideoCodec.HEVC, width = 3840, height = 2160, frameRate = 60.0, bitDepth = 10, colorProfile = ColorProfile.HDR10)
        val h264Software = VideoStreamInfo(codec = VideoCodec.H264, width = 3840, height = 2160, frameRate = 60.0, bitDepth = 10)
        assertEquals(av1Uhd, SnapdragonRealityEliteCodecScorer.bestVideoStream(listOf(hevcUhd, h264Software, av1Uhd)))
        assertNull(SnapdragonRealityEliteCodecScorer.bestVideoStream(emptyList()))

        assertEquals(72, SnapdragonRealityEliteCodecScorer.recommendedRefreshHzFor(23.976))
        assertEquals(72, SnapdragonRealityEliteCodecScorer.recommendedRefreshHzFor(null))
        assertEquals(90, SnapdragonRealityEliteCodecScorer.recommendedRefreshHzFor(30.0))
        assertEquals(120, SnapdragonRealityEliteCodecScorer.recommendedRefreshHzFor(60.0))
        assertEquals(120, SnapdragonRealityEliteCodecScorer.recommendedRefreshHzFor(120.0))
    }

    // ── HTTP byte-range prefetch planner ─────────────────────────────────────

    @Test
    fun byteRange_formatsHeadersAndValidatesBounds() {
        val range = HttpByteRange(100L, 199L)
        assertEquals(100L, range.length)
        assertEquals("bytes=100-199", range.headerValue())
        assertEquals("bytes 100-199/1000", range.contentRangeHeader(1000L))

        assertThrows(IllegalArgumentException::class.java) { HttpByteRange(-1L, 10L) }
        assertThrows(IllegalArgumentException::class.java) { HttpByteRange(10L, 9L) }
    }

    @Test
    fun prefetchPlanner_plansSequentialReadAheadChunksFromResumeTime() {
        val config = PrefetchConfig(chunkSizeBytes = 1_000_000, readAheadChunks = 3, maxPrefetchBytes = 10_000_000L)
        val plan = HttpByteRangePrefetchPlanner.planAtTime(
            fileSizeBytes = 12_000_000L,
            positionMs = 100_000L,
            durationMs = 200_000L,
            config = config,
        )
        assertEquals(6_000_000L, plan.startOffsetBytes)
        assertEquals(
            listOf(
                HttpByteRange(6_000_000L, 6_999_999L),
                HttpByteRange(7_000_000L, 7_999_999L),
                HttpByteRange(8_000_000L, 8_999_999L),
            ),
            plan.ranges,
        )
        assertEquals(3_000_000L, plan.totalBytesToFetch)
        assertFalse(plan.isEmpty)
        assertEquals("bytes=6000000-6999999", plan.rangeHeaders().first()["Range"])
    }

    @Test
    fun prefetchPlanner_respectsMaxPrefetchBytesAndRequestedChunkCount() {
        val cappedByMax = HttpByteRangePrefetchPlanner.planFromOffset(
            startOffsetBytes = 0L,
            fileSizeBytes = 10_000_000L,
            config = PrefetchConfig(chunkSizeBytes = 1_000_000, readAheadChunks = 10, maxPrefetchBytes = 2_500_000L),
        )
        assertEquals(
            listOf(
                HttpByteRange(0L, 999_999L),
                HttpByteRange(1_000_000L, 1_999_999L),
                HttpByteRange(2_000_000L, 2_499_999L),
            ),
            cappedByMax.ranges,
        )
        assertEquals(2_500_000L, cappedByMax.totalBytesToFetch)

        val partialChunk = HttpByteRangePrefetchPlanner.planFromOffset(
            startOffsetBytes = 0L,
            fileSizeBytes = 5_000L,
            config = PrefetchConfig(chunkSizeBytes = 300, readAheadChunks = 5, maxPrefetchBytes = 700L),
        )
        assertEquals(
            listOf(
                HttpByteRange(0L, 299L),
                HttpByteRange(300L, 599L),
                HttpByteRange(600L, 699L),
            ),
            partialChunk.ranges,
        )
        assertEquals(700L, partialChunk.totalBytesToFetch)
    }

    @Test
    fun prefetchPlanner_clampsNearEofAndHandlesEmptyInvalidSizes() {
        val config = PrefetchConfig(chunkSizeBytes = 1_000_000, readAheadChunks = 4, maxPrefetchBytes = 4_000_000L)
        val nearEnd = HttpByteRangePrefetchPlanner.planFromOffset(9_000_000L, 10_000_000L, config)
        assertEquals(listOf(HttpByteRange(9_000_000L, 9_999_999L)), nearEnd.ranges)
        assertEquals(1_000_000L, nearEnd.totalBytesToFetch)

        val smallFile = HttpByteRangePrefetchPlanner.planFromOffset(
            startOffsetBytes = 0L,
            fileSizeBytes = 150L,
            config = PrefetchConfig(chunkSizeBytes = 100, readAheadChunks = 4, maxPrefetchBytes = 1_000L),
        )
        assertEquals(listOf(HttpByteRange(0L, 99L), HttpByteRange(100L, 149L)), smallFile.ranges)

        val atEnd = HttpByteRangePrefetchPlanner.planFromOffset(10_000_000L, 10_000_000L, config)
        assertTrue(atEnd.isEmpty)
        assertEquals(10_000_000L, atEnd.startOffsetBytes)
        assertEquals(0L, atEnd.totalBytesToFetch)
        assertTrue(atEnd.rangeHeaders().isEmpty())

        val pastEnd = HttpByteRangePrefetchPlanner.planAtTime(10_000_000L, 250_000L, 200_000L, config)
        assertTrue(pastEnd.isEmpty)

        val zeroSize = HttpByteRangePrefetchPlanner.planAtTime(0L, 5_000L, 10_000L, config)
        assertTrue(zeroSize.isEmpty)
        assertEquals(0L, zeroSize.startOffsetBytes)

        val negativeStart = HttpByteRangePrefetchPlanner.planFromOffset(-50L, 120L, config)
        assertEquals(HttpByteRange(0L, 119L), negativeStart.ranges.single())
        assertEquals(0L, negativeStart.startOffsetBytes)

        assertThrows(IllegalArgumentException::class.java) {
            PrefetchConfig(chunkSizeBytes = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PrefetchConfig(readAheadChunks = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PrefetchConfig(maxPrefetchBytes = 0L)
        }
    }

    @Test
    fun prefetchPlanner_convertsBetweenTimeAndByteOffsetsSafely() {
        assertEquals(0L, HttpByteRangePrefetchPlanner.timeToByteOffset(0L, 200_000L, 10_000_000L))
        assertEquals(5_000_000L, HttpByteRangePrefetchPlanner.timeToByteOffset(100_000L, 200_000L, 10_000_000L))
        assertEquals(10_000_000L, HttpByteRangePrefetchPlanner.timeToByteOffset(300_000L, 200_000L, 10_000_000L))
        assertEquals(0L, HttpByteRangePrefetchPlanner.timeToByteOffset(-10L, 200_000L, 10_000_000L))
        assertEquals(0L, HttpByteRangePrefetchPlanner.timeToByteOffset(100_000L, 0L, 10_000_000L))
        assertEquals(0L, HttpByteRangePrefetchPlanner.timeToByteOffset(100_000L, 200_000L, 0L))

        assertEquals(100_000L, HttpByteRangePrefetchPlanner.byteOffsetToTimeMs(5_000_000L, 10_000_000L, 200_000L))
        assertEquals(200_000L, HttpByteRangePrefetchPlanner.byteOffsetToTimeMs(20_000_000L, 10_000_000L, 200_000L))
        assertEquals(0L, HttpByteRangePrefetchPlanner.byteOffsetToTimeMs(-5L, 10_000_000L, 200_000L))
        assertEquals(0L, HttpByteRangePrefetchPlanner.byteOffsetToTimeMs(5_000_000L, 0L, 200_000L))
    }

    @Test
    fun prefetchPlanner_parsesContentRangeAndMergesRanges() {
        val partial = HttpByteRangePrefetchPlanner.parseContentRange("bytes 0-1023/4096")
        assertNotNull(partial)
        assertEquals(0L, partial?.startInclusive)
        assertEquals(1023L, partial?.endInclusive)
        assertEquals(4096L, partial?.totalSize)
        assertEquals(1024L, partial?.length)
        assertTrue(partial?.isPartial == true)

        val complete = HttpByteRangePrefetchPlanner.parseContentRange("BYTES 1024-4095/4096")
        assertEquals(false, complete?.isPartial)

        val unknownTotal = HttpByteRangePrefetchPlanner.parseContentRange("bytes 0-99/*")
        assertNull(unknownTotal?.totalSize)
        assertEquals(100L, unknownTotal?.length)
        assertEquals(false, unknownTotal?.isPartial)

        assertNull(HttpByteRangePrefetchPlanner.parseContentRange(null))
        assertNull(HttpByteRangePrefetchPlanner.parseContentRange(" "))
        assertNull(HttpByteRangePrefetchPlanner.parseContentRange("bytes */4096"))
        assertNull(HttpByteRangePrefetchPlanner.parseContentRange("bytes 10-5/100"))
        assertNull(HttpByteRangePrefetchPlanner.parseContentRange("bytes 0-100/100"))
        assertNull(HttpByteRangePrefetchPlanner.parseContentRange("items 0-10/100"))

        assertTrue(HttpByteRangePrefetchPlanner.mergeRanges(emptyList()).isEmpty())
        assertEquals(
            listOf(HttpByteRange(0L, 199L), HttpByteRange(250L, 299L)),
            HttpByteRangePrefetchPlanner.mergeRanges(
                listOf(
                    HttpByteRange(100L, 199L),
                    HttpByteRange(0L, 99L),
                    HttpByteRange(250L, 299L),
                ),
            ),
        )
        assertEquals(
            listOf(HttpByteRange(0L, 199L), HttpByteRange(301L, 400L)),
            HttpByteRangePrefetchPlanner.mergeRanges(
                listOf(HttpByteRange(0L, 99L), HttpByteRange(100L, 199L), HttpByteRange(301L, 400L)),
                gapToleranceBytes = 100L,
            ),
        )
        assertEquals(
            listOf(HttpByteRange(0L, 199L)),
            HttpByteRangePrefetchPlanner.mergeRanges(
                listOf(HttpByteRange(0L, 99L), HttpByteRange(100L, 199L)),
                gapToleranceBytes = 0L,
            ),
        )
    }

    // ── Persistent JSON resume-position store ────────────────────────────────

    @Test
    fun resumeStore_savesTrimsClampsAndReadsPositions() {
        var now = 1_234L
        val store = ResumePositionStore(clock = { now })
        val saved = store.savePosition(
            mediaKey = "  smb://nas/Media/Movie.mkv  ",
            positionMs = 61_000L,
            durationMs = 3_600_000L,
        )
        assertNotNull(saved)
        assertEquals("smb://nas/Media/Movie.mkv", saved?.mediaKey)
        assertEquals(61_000L, saved?.positionMs)
        assertEquals(3_600_000L, saved?.durationMs)
        assertFalse(saved?.completed == true)
        assertEquals(1_234L, saved?.updatedAtMillis)
        assertEquals(61_000L / 3_600_000f, saved?.progress ?: 0f, 0.0001f)
        assertEquals(3_539_000L, saved?.remainingMs)
        assertTrue(saved?.isInProgress == true)

        assertEquals(saved, store.positionFor("smb://nas/Media/Movie.mkv"))
        assertEquals(61_000L, store.resumePositionMs(" smb://nas/Media/Movie.mkv "))
        assertEquals(0L, store.resumePositionMs("unknown"))

        now = 5_000L
        val clamped = store.savePosition("smb://nas/Media/Movie.mkv", 99_000_000L, 3_600_000L)
        assertEquals(3_600_000L, clamped?.positionMs)
        assertTrue(clamped?.completed == true)
        assertEquals(0L, store.resumePositionMs("smb://nas/Media/Movie.mkv"))

        val notCompletedByDefaultShortClip = ResumePositionStore(clock = { now })
            .savePosition("short.mp4", 1_000L, 10_000L)
        assertEquals(false, notCompletedByDefaultShortClip?.completed)
        assertEquals(1_000L, notCompletedByDefaultShortClip?.positionMs)

        val negative = ResumePositionStore(clock = { now }).savePosition("neg.mp4", -500L, -10L)
        assertEquals(0L, negative?.positionMs)
        assertEquals(0L, negative?.durationMs)
        assertEquals(0f, negative?.progress)
        assertFalse(negative?.completed == true)

        assertNull(store.savePosition("   ", 100L, 1_000L))
        assertNull(store.positionFor(""))
        assertEquals(0L, store.resumePositionMs("  "))
    }

    @Test
    fun resumeStore_autoCompletesNearEndAndHonoursExplicitFlags() {
        val store = ResumePositionStore()
        val duration = 3_600_000L

        val nearEnd = store.savePosition("a.mkv", duration - 10_000L, duration)
        assertTrue("remaining <= 15s must complete", nearEnd?.completed == true)
        assertEquals(0L, store.resumePositionMs("a.mkv"))

        store.savePosition("b.mkv", 3_528_000L, duration)
        assertTrue("98% progress must complete", store.positionFor("b.mkv")?.completed == true)

        val exactly100 = store.savePosition("c.mkv", duration, duration)
        assertTrue(exactly100?.completed == true)

        val explicitInProgress = store.savePosition("d.mkv", duration - 5_000L, duration, completed = false)
        assertEquals(false, explicitInProgress?.completed)
        assertEquals(duration - 5_000L, store.resumePositionMs("d.mkv"))

        val explicitCompleted = store.savePosition("e.mkv", 1_000L, duration, completed = true)
        assertEquals(true, explicitCompleted?.completed)
        assertEquals(0L, store.resumePositionMs("e.mkv"))

        val mid = store.savePosition("f.mkv", duration / 2, duration)
        assertEquals(false, mid?.completed)
        val marked = store.markCompleted("f.mkv", updatedAtMillis = 777L)
        assertEquals(true, marked?.completed)
        assertEquals(duration, marked?.positionMs)
        assertEquals(777L, marked?.updatedAtMillis)
        assertEquals(0L, store.resumePositionMs("f.mkv"))

        assertNull(store.markCompleted("missing.mkv"))
    }

    @Test
    fun resumeStore_removeClearAndListingOrder() {
        var now = 10L
        val store = ResumePositionStore(clock = { now })
        store.savePosition("one.mkv", 1_000L, 100_000L)
        now = 20L
        store.savePosition("two.mkv", 20_000L, 100_000L)
        now = 30L
        store.savePosition("three.mkv", 30_000L, 100_000L)
        now = 40L
        store.savePosition("done.mkv", 100_000L, 100_000L)

        assertEquals(listOf("done.mkv", "three.mkv", "two.mkv", "one.mkv"), store.allPositions().map { it.mediaKey })
        assertEquals(listOf("three.mkv", "two.mkv", "one.mkv"), store.inProgress().map { it.mediaKey })

        assertTrue(store.remove("two.mkv"))
        assertFalse(store.remove("two.mkv"))
        assertFalse(store.remove("  "))
        assertNull(store.positionFor("two.mkv"))

        store.markInProgress("done.mkv", 40_000L, 100_000L, updatedAtMillis = 50L)
        val revived = store.positionFor("done.mkv")
        assertEquals(false, revived?.completed)
        assertEquals(40_000L, revived?.positionMs)
        assertEquals(50L, store.allPositions().first().updatedAtMillis)

        store.clear()
        assertTrue(store.allPositions().isEmpty())
        assertTrue(store.inProgress().isEmpty())
    }

    @Test
    fun resumeStore_persistsJsonAcrossStoreInstancesAndSurvivesCorruption() {
        val file = File(tempFolder.root, "nested/resume_positions.json")
        var now = 100L
        val first = ResumePositionStore(storage = FileResumePositionStorage(file), clock = { now })
        first.savePosition("smb://nas/Show/e01.mkv", 120_000L, 2_400_000L, updatedAtMillis = 1_000L)
        now = 200L
        first.savePosition("https://dav/Show/e02.mkv", 240_000L, 2_400_000L, updatedAtMillis = 2_000L)
        assertTrue(file.exists())

        val rawJson = file.readText()
        assertTrue(rawJson.contains("\"schemaVersion\""))
        assertTrue(rawJson.contains("smb://nas/Show/e01.mkv"))
        assertTrue(rawJson.contains("\"positionMs\":240000"))
        assertFalse(File(tempFolder.root, "nested/resume_positions.json.tmp").exists())

        val reloaded = ResumePositionStore(storage = FileResumePositionStorage(file))
        assertEquals(2, reloaded.allPositions().size)
        assertEquals(120_000L, reloaded.resumePositionMs("smb://nas/Show/e01.mkv"))
        assertEquals(240_000L, reloaded.resumePositionMs("https://dav/Show/e02.mkv"))
        assertEquals(2_000L, reloaded.positionFor("https://dav/Show/e02.mkv")?.updatedAtMillis)

        reloaded.reload()
        assertEquals(2, reloaded.allPositions().size)

        file.writeText("{ not valid json")
        val corrupted = ResumePositionStore(storage = FileResumePositionStorage(file))
        assertNull(corrupted.positionFor("smb://nas/Show/e01.mkv"))
        assertTrue(corrupted.allPositions().isEmpty())
        corrupted.savePosition("fresh.mkv", 5_000L, 60_000L, updatedAtMillis = 3_000L)
        val recovered = ResumePositionStore(storage = FileResumePositionStorage(file))
        assertEquals(listOf("fresh.mkv"), recovered.allPositions().map { it.mediaKey })
        assertEquals(5_000L, recovered.resumePositionMs("fresh.mkv"))
    }

    @Test
    fun resumeStore_exportImportValidatesArchivesAndUsesInMemoryStorage() {
        val memory = InMemoryResumePositionStorage()
        val store = ResumePositionStore(storage = memory, clock = { 42L })
        store.savePosition("a.mkv", 10_000L, 100_000L)
        store.savePosition("b.mkv", 50_000L, 100_000L)
        val exported = store.exportJson()
        assertTrue(exported.contains("a.mkv"))
        assertTrue(exported.contains("b.mkv"))
        assertEquals(exported, memory.read())

        val restored = ResumePositionStore(storage = InMemoryResumePositionStorage(exported))
        assertEquals(2, restored.allPositions().size)
        assertEquals(10_000L, restored.resumePositionMs("a.mkv"))

        val target = ResumePositionStore(storage = InMemoryResumePositionStorage(), clock = { 99L })
        target.savePosition("old.mkv", 1_000L, 10_000L)
        assertTrue(target.importJson(exported))
        assertNull(target.positionFor("old.mkv"))
        assertEquals(50_000L, target.resumePositionMs("b.mkv"))

        val beforeInvalid = target.exportJson()
        assertFalse(target.importJson("not json"))
        assertFalse(target.importJson(""))
        assertFalse(target.importJson("{\"schemaVersion\":1,\"entries\":\"oops\"}"))
        assertEquals(beforeInvalid, target.exportJson())
    }

    @Test
    fun resumeStore_toleratesUnknownJsonFieldsAndStorageWriteFailure() {
        val lenientJson = """
            {
              "schemaVersion": 1,
              "futureField": true,
              "entries": [
                {
                  "mediaKey": "  usb://Movie.mkv  ",
                  "positionMs": 5000,
                  "durationMs": 10000,
                  "completed": false,
                  "updatedAtMillis": 100,
                  "anotherFutureField": "ignored"
                }
              ]
            }
        """.trimIndent()
        val store = ResumePositionStore(storage = InMemoryResumePositionStorage(lenientJson))
        assertEquals(5_000L, store.resumePositionMs("usb://Movie.mkv"))
        assertEquals(1, store.allPositions().size)

        val failingStorage = object : ResumePositionStorage {
            override fun read(): String? = null

            override fun write(json: String) {
                throw IllegalStateException("disk full")
            }
        }
        val resilient = ResumePositionStore(storage = failingStorage, clock = { 7L })
        val saved = resilient.savePosition("episode.mkv", 2_000L, 10_000L)
        assertEquals(2_000L, saved?.positionMs)
        assertEquals(2_000L, resilient.resumePositionMs("episode.mkv"))
        assertTrue(resilient.remove("episode.mkv"))
    }

    @Test
    fun resumeStore_customCompletionThresholdsAreConfigurable() {
        val store = ResumePositionStore(
            completionRemainingMs = 60_000L,
            completionProgress = 0.90f,
        )
        store.savePosition("long.mkv", 1_000_000L, 1_050_000L)
        assertTrue(store.positionFor("long.mkv")?.completed == true)
        store.savePosition("ratio.mkv", 900L, 1_000L)
        assertTrue(store.positionFor("ratio.mkv")?.completed == true)
        store.savePosition("mid.mkv", 800L, 1_000L)
        assertFalse(store.positionFor("mid.mkv")?.completed == true)

        assertThrows(IllegalArgumentException::class.java) {
            ResumePositionStore(completionRemainingMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ResumePositionStore(completionProgress = 1.5f)
        }
    }

    // ── Client facade ────────────────────────────────────────────────────────

    @Test
    fun client_buildsPropfindRequestWithDepthBodyAndBasicAuth() {
        val client = LocalNetworkMediaClient()
        val share = NetworkShareConfig(
            id = "dav",
            protocol = NetworkShareProtocol.WEBDAV,
            host = "nas.local",
            basePath = "dav",
            username = "aura",
            password = "secret",
        )
        val request = client.propfindRequest(share, relativePath = "Movies", depth = 1)
        assertEquals("PROPFIND", request.method)
        assertEquals("https://nas.local/dav/Movies", request.url)
        assertEquals("1", request.headers["Depth"])
        assertTrue(request.headers["Content-Type"]?.startsWith("application/xml") == true)
        assertEquals("Basic YXVyYTpzZWNyZXQ=", request.headers["Authorization"])
        assertTrue(request.body?.contains("<d:propfind") == true)
        assertTrue(request.body?.contains("getcontentlength") == true)

        val anonymous = client.propfindRequest(share.copy(username = "", password = ""), depth = 0)
        assertNull(anonymous.headers["Authorization"])
        assertEquals("0", anonymous.headers["Depth"])

        assertThrows(IllegalArgumentException::class.java) { client.propfindRequest(share, depth = 2) }
        val smb = NetworkShareConfig(id = "smb", protocol = NetworkShareProtocol.SMB, host = "nas", shareName = "Media")
        assertThrows(IllegalArgumentException::class.java) { client.propfindRequest(smb) }
    }

    @Test
    fun client_buildsRangedGetRequestWithIdentityEncodingAndIfRange() {
        val client = LocalNetworkMediaClient()
        val range = HttpByteRange(1_000L, 2_999L)
        val request = client.rangeRequest("https://nas.local/dav/Movie.mkv", range)
        assertEquals("GET", request.method)
        assertEquals("https://nas.local/dav/Movie.mkv", request.url)
        assertEquals("bytes=1000-2999", request.headers["Range"])
        assertEquals("identity", request.headers["Accept-Encoding"])
        assertEquals("*/*", request.headers["Accept"])
        assertNull(request.headers["If-Range"])
        assertNull(request.body)

        val conditional = client.rangeRequest("https://nas.local/dav/Movie.mkv", range, ifRangeEtag = "\"etag-1\"")
        assertEquals("\"etag-1\"", conditional.headers["If-Range"])

        assertThrows(IllegalArgumentException::class.java) {
            client.rangeRequest("  ", range)
        }
    }

    @Test
    fun client_parsesListingIndexesMediaAndBuildsPlaybackPlanWithResume() {
        val prefetch = PrefetchConfig(chunkSizeBytes = 1_000_000, readAheadChunks = 2, maxPrefetchBytes = 3_000_000L)
        val store = ResumePositionStore(clock = { 50L })
        val client = LocalNetworkMediaClient(resumeStore = store, prefetchConfig = prefetch)
        val share = NetworkShareConfig(
            id = "dav",
            protocol = NetworkShareProtocol.WEBDAV,
            host = "nas.local",
            basePath = "dav",
        )

        val entries = client.parseWebDavListing(share, samplePropfind)
        assertEquals(3, entries.size)
        val files = client.mediaFilesFrom(entries)
        val library = client.index(files)
        assertEquals(1, library.bundles.size)
        val bundle = library.bundles.single()
        assertEquals("My Movie (2024).mkv", bundle.video.name)
        assertEquals(listOf("My Movie (2024).en.srt"), bundle.subtitles.map { it.file.name })
        assertEquals("en", bundle.subtitles.single().languageTag)
        assertEquals(2_147_483_648L, bundle.video.sizeBytes)
        assertEquals("https://nas.local/dav/My%20Movie%20%282024%29.mkv", bundle.video.path)

        val probe = MediaProbe(
            video = VideoStreamInfo(
                codec = VideoCodec.HEVC,
                profile = "Main10",
                width = 3840,
                height = 2160,
                frameRate = 24.0,
                bitDepth = 10,
                colorProfile = ColorProfile.HDR10,
            ),
            audioTracks = listOf(AudioStreamInfo(codec = AudioCodec.EAC3, channels = 6, objectAudio = true)),
            durationMs = 200_000L,
        )
        val media = MediaFile("My Movie (2024).mkv", path = bundle.video.path, sizeBytes = 12_000_000L)
        store.savePosition(media.path, 100_000L, 200_000L)

        val plan = client.buildPlaybackPlan(share, media, probe, positionMs = 0L, etag = "\"v1\"")
        assertEquals(media.path, plan.mediaKey)
        assertEquals(media.path, plan.streamUrl)
        assertEquals(100_000L, plan.resumePositionMs)
        assertEquals(6_000_000L, plan.prefetchPlan.startOffsetBytes)
        assertEquals(
            listOf(HttpByteRange(6_000_000L, 6_999_999L), HttpByteRange(7_000_000L, 7_999_999L)),
            plan.prefetchPlan.ranges,
        )
        assertEquals(2, plan.rangeRequests.size)
        assertEquals("bytes=6000000-6999999", plan.rangeRequests.first().headers["Range"])
        assertEquals("\"v1\"", plan.rangeRequests.first().headers["If-Range"])
        assertEquals(PlaybackSupport.HARDWARE, plan.codecReport.support)
        assertTrue(plan.codecReport.hardwareDecode)
        assertEquals(72, plan.codecReport.recommendedRefreshHz)

        val explicitPosition = client.buildPlaybackPlan(share, media, probe, positionMs = 195_000L)
        assertEquals(195_000L, explicitPosition.resumePositionMs)
        assertEquals(11_700_000L, explicitPosition.prefetchPlan.startOffsetBytes)
        assertEquals(
            listOf(HttpByteRange(11_700_000L, 11_999_999L)),
            explicitPosition.prefetchPlan.ranges,
        )

        val remembered = client.rememberPosition("smb://nas/Media/Other.mkv", 12_000L, 60_000L)
        assertEquals(12_000L, remembered?.positionMs)
        assertEquals(12_000L, client.resumePositionMs("smb://nas/Media/Other.mkv"))
    }

    @Test
    fun client_resolvesSiblingVfsPathsAndLocalUsbStreamUrls() {
        val client = LocalNetworkMediaClient()
        val smb = NetworkShareConfig(
            id = "smb",
            protocol = NetworkShareProtocol.SMB,
            host = "nas.local",
            shareName = "Media",
            basePath = "Movies",
        )
        val smbPlan = client.buildPlaybackPlan(
            share = smb,
            media = MediaFile("movie.mkv", path = "movie.mkv", sizeBytes = 4_000_000L),
            probe = MediaProbe(video = VideoStreamInfo(codec = VideoCodec.AV1), audioTracks = emptyList(), durationMs = 4_000L),
            positionMs = 2_000L,
        )
        assertEquals("smb://nas.local/Media/Movies/movie.mkv", smbPlan.streamUrl)
        assertEquals(2_000_000L, smbPlan.prefetchPlan.startOffsetBytes)

        val usb = NetworkShareConfig(
            id = "usb",
            protocol = NetworkShareProtocol.LOCAL_STORAGE,
            basePath = "/storage/usb/Movies",
        )
        val usbPlan = client.buildPlaybackPlan(
            share = usb,
            media = MediaFile("clip.mp4", path = "clip.mp4", sizeBytes = 2_000_000L),
            probe = MediaProbe(video = VideoStreamInfo(codec = VideoCodec.H264), durationMs = 10_000L),
            positionMs = 0L,
        )
        assertEquals("/storage/usb/Movies/clip.mp4", usbPlan.streamUrl)
        assertEquals(0L, usbPlan.prefetchPlan.startOffsetBytes)
        assertEquals(PlaybackSupport.HARDWARE, usbPlan.codecReport.support)
    }
}
