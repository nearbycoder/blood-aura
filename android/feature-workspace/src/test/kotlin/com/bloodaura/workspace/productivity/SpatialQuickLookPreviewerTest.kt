package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class SpatialQuickLookPreviewerTest {

    private var now = 1_700_000_000_000L
    private var nextId = 0

    private fun previewer(maxHistory: Int = SpatialQuickLookPreviewer.DEFAULT_MAX_HISTORY): SpatialQuickLookPreviewer {
        nextId = 0
        return SpatialQuickLookPreviewer(
            clock = { now },
            idGenerator = {
                nextId += 1
                "ql-$nextId"
            },
            maxHistory = maxHistory,
        )
    }

    private fun codeRequest(
        id: String = "",
        title: String = "",
        content: String = "fun main() = println(\"hi\")",
        sourceUri: String? = "file:///src/Main.kt",
    ): PreviewRequest = PreviewRequest(
        id = id,
        kind = PreviewKind.CODE,
        title = title,
        content = content,
        sourceUri = sourceUri,
    )

    private fun imageRequest(
        id: String = "",
        width: Int = 1200,
        height: Int = 800,
        content: String = "",
        sourceUri: String? = "file:///pictures/shot.png",
        mimeType: String? = null,
    ): PreviewRequest = PreviewRequest(
        id = id,
        kind = PreviewKind.IMAGE,
        title = "",
        content = content,
        sourceUri = sourceUri,
        mimeType = mimeType,
        pixelWidth = width,
        pixelHeight = height,
    )

    // ── Panel layout / ergonomics ────────────────────────────────────────

    @Test
    fun panelLayout_landscapeImage_preservesAspectRatioWithinComfortBounds() {
        val layout = SpatialQuickLookPreviewer.computePanelLayout(16f / 9f, 1.5f)
        assertEquals(16f / 9f, layout.widthMeters / layout.heightMeters, 0.001f)
        assertEquals(1.5f, layout.distanceMeters, 0.0001f)
        assertEquals(16f / 9f, layout.aspectRatio, 0.0001f)
        // Wide images are width-limited by the comfortable horizontal FOV.
        assertEquals(SpatialQuickLookPreviewer.COMFORT_MAX_HORIZONTAL_FOV_DEGREES, layout.horizontalFovDegrees, 0.05f)
        assertTrue(layout.verticalFovDegrees < SpatialQuickLookPreviewer.COMFORT_MAX_VERTICAL_FOV_DEGREES)
        assertTrue(layout.withinComfortBounds)
        assertTrue(layout.horizontalFovDegrees < SpatialQuickLookPreviewer.DEVICE_FOV_DEGREES)
    }

    @Test
    fun panelLayout_portraitImage_preservesAspectRatioAndIsHeightLimited() {
        val aspect = 9f / 16f
        val layout = SpatialQuickLookPreviewer.computePanelLayout(aspect, 1.5f)
        assertEquals(aspect, layout.widthMeters / layout.heightMeters, 0.001f)
        assertEquals(SpatialQuickLookPreviewer.COMFORT_MAX_VERTICAL_FOV_DEGREES, layout.verticalFovDegrees, 0.05f)
        assertTrue(layout.horizontalFovDegrees < SpatialQuickLookPreviewer.COMFORT_MAX_HORIZONTAL_FOV_DEGREES)
        assertTrue(layout.withinComfortBounds)
    }

    @Test
    fun panelLayout_allCommonAspectsStayInsideComfortAndDeviceFov() {
        val aspects = listOf(0.4f, 0.5625f, 1f, 4f / 3f, 3f / 2f, 16f / 9f, 2.39f, 32f / 9f)
        for (aspect in aspects) {
            for (distance in listOf(0.8f, 1.5f, 3.0f)) {
                val layout = SpatialQuickLookPreviewer.computePanelLayout(aspect, distance)
                assertTrue("aspect $aspect at $distance", layout.withinComfortBounds)
                assertTrue(layout.horizontalFovDegrees <= SpatialQuickLookPreviewer.DEVICE_FOV_DEGREES)
                assertTrue(layout.verticalFovDegrees <= SpatialQuickLookPreviewer.DEVICE_FOV_DEGREES)
                assertEquals(aspect, layout.widthMeters / layout.heightMeters, 0.002f)
                assertEquals(distance, layout.distanceMeters, 0.0001f)
            }
        }
    }

    @Test
    fun panelLayout_scalesWithDistanceAndClampsDistance() {
        val near = SpatialQuickLookPreviewer.computePanelLayout(16f / 9f, 1.0f)
        val far = SpatialQuickLookPreviewer.computePanelLayout(16f / 9f, 2.0f)
        assertTrue(far.widthMeters > near.widthMeters)
        assertTrue(far.heightMeters > near.heightMeters)

        val tooClose = SpatialQuickLookPreviewer.computePanelLayout(16f / 9f, 0.1f)
        assertEquals(SpatialQuickLookPreviewer.MIN_DISTANCE_METERS, tooClose.distanceMeters, 0.0001f)

        val tooFar = SpatialQuickLookPreviewer.computePanelLayout(16f / 9f, 99f)
        assertEquals(SpatialQuickLookPreviewer.MAX_DISTANCE_METERS, tooFar.distanceMeters, 0.0001f)

        val nanDistance = SpatialQuickLookPreviewer.computePanelLayout(16f / 9f, Float.NaN)
        assertEquals(SpatialQuickLookPreviewer.DEFAULT_DISTANCE_METERS, nanDistance.distanceMeters, 0.0001f)
        assertTrue(nanDistance.withinComfortBounds)
    }

    @Test
    fun panelLayout_invalidAspectRatioFallsBackToDefault16By9() {
        for (bad in listOf(0f, -2f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val layout = SpatialQuickLookPreviewer.computePanelLayout(bad, 1.5f)
            assertEquals(SpatialQuickLookPreviewer.DEFAULT_ASPECT_RATIO, layout.aspectRatio, 0.0001f)
            assertEquals(16f / 9f, layout.widthMeters / layout.heightMeters, 0.001f)
            assertTrue(layout.withinComfortBounds)
        }
    }

    // ── JSON parsing / pretty printing ───────────────────────────────────

    @Test
    fun jsonPrettyPrint_validNestedDocument_formatsAndCountsNodes() {
        val raw = """{"name":"aura","items":[1,2,3],"nested":{"enabled":true,"note":null}}"""
        val result = SpatialQuickLookPreviewer.prettyPrintJson(raw)
        assertTrue(result.valid)
        assertNull(result.error)
        assertTrue(result.pretty.contains("\n"))
        assertTrue(result.pretty.contains("  \"name\": \"aura\""))
        assertTrue(result.pretty.contains("\"items\""))
        // Keys: name, items, nested, enabled, note = 5; arrays: 1; leaves: aura,1,2,3,true,null = 6
        assertEquals(5, result.keyCount)
        assertEquals(1, result.arrayCount)
        assertEquals(6, result.valueCount)
    }

    @Test
    fun jsonPrettyPrint_invalidJsonReturnsErrorWithoutThrowing() {
        val result = SpatialQuickLookPreviewer.prettyPrintJson("{not valid json")
        assertFalse(result.valid)
        assertNotNull(result.error)
        assertEquals("{not valid json", result.pretty)
        assertEquals(0, result.keyCount)
        assertEquals(0, result.arrayCount)
        assertEquals(0, result.valueCount)
    }

    @Test
    fun jsonPrettyPrint_blankInputIsInvalid() {
        val result = SpatialQuickLookPreviewer.prettyPrintJson("   \n  ")
        assertFalse(result.valid)
        assertNotNull(result.error)
        assertEquals("", result.pretty)
    }

    @Test
    fun jsonPrettyPrint_rootArrayIsSupported() {
        val result = SpatialQuickLookPreviewer.prettyPrintJson("[{\"a\":1},{\"b\":[2,3]}]")
        assertTrue(result.valid)
        assertTrue(result.pretty.trimStart().startsWith("["))
        assertEquals(2, result.keyCount)
        assertEquals(2, result.arrayCount)
    }

    // ── CSV parsing ──────────────────────────────────────────────────────

    @Test
    fun csvParse_basicCommaTable() {
        val table = SpatialQuickLookPreviewer.parseCsv("name,age,city\nAda,36,London\nGrace,85,New York\n")
        assertEquals(',', table.delimiter)
        assertEquals(listOf("name", "age", "city"), table.columns)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Ada", "36", "London"), table.rows[0])
        assertEquals(listOf("Grace", "85", "New York"), table.rows[1])
        assertFalse(table.truncated)
        assertFalse(table.malformed)
    }

    @Test
    fun csvParse_quotedFieldsWithEscapedQuotesCommasAndNewlines() {
        val raw = "name,note\n\"Ada\",\"likes \"\"quoted\"\", commas\"\n\"multi\nline\",ok\n"
        val table = SpatialQuickLookPreviewer.parseCsv(raw)
        assertEquals(listOf("name", "note"), table.columns)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Ada", "likes \"quoted\", commas"), table.rows[0])
        assertEquals(listOf("multi\nline", "ok"), table.rows[1])
        assertFalse(table.malformed)
    }

    @Test
    fun csvParse_detectsSemicolonAndTabDelimiters() {
        val semi = SpatialQuickLookPreviewer.parseCsv("a;b;c\n1;2;3\n")
        assertEquals(';', semi.delimiter)
        assertEquals(listOf("a", "b", "c"), semi.columns)
        assertEquals(listOf("1", "2", "3"), semi.rows[0])

        val tsv = SpatialQuickLookPreviewer.parseCsv("a\tb\tc\n1\t2\t3\n")
        assertEquals('\t', tsv.delimiter)
        assertEquals(listOf("a", "b", "c"), tsv.columns)
        assertEquals(listOf("1", "2", "3"), tsv.rows[0])

        val explicit = SpatialQuickLookPreviewer.parseCsv("a|b\n1|2", delimiter = '|')
        assertEquals('|', explicit.delimiter)
        assertEquals(listOf("a", "b"), explicit.columns)
        assertEquals(listOf("1", "2"), explicit.rows[0])
    }

    @Test
    fun csvParse_handlesCrlfAndBomAndSkipsBlankLines() {
        val raw = "\uFEFFa,b\r\n1,2\r\n\r\n3,4\r\n"
        val table = SpatialQuickLookPreviewer.parseCsv(raw)
        assertEquals(listOf("a", "b"), table.columns)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("1", "2"), table.rows[0])
        assertEquals(listOf("3", "4"), table.rows[1])
    }

    @Test
    fun csvParse_unterminatedQuoteMarksMalformedButReturnsPartialData() {
        val table = SpatialQuickLookPreviewer.parseCsv("a,b\n\"unterminated,value")
        assertTrue(table.malformed)
        assertEquals(listOf("a", "b"), table.columns)
        assertEquals(1, table.rows.size)
        assertEquals("unterminated,value", table.rows[0][0])
        assertEquals("", table.rows[0][1])
    }

    @Test
    fun csvParse_raggedRowsArePaddedAndExtraColumnsSynthesised() {
        val table = SpatialQuickLookPreviewer.parseCsv("a,b\n1\n1,2,3\n")
        assertEquals(listOf("a", "b", "Column 3"), table.columns)
        assertEquals(listOf("1", "", ""), table.rows[0])
        assertEquals(listOf("1", "2", "3"), table.rows[1])
    }

    @Test
    fun csvParse_blankHeaderNamesFallbackToColumnLabels() {
        val table = SpatialQuickLookPreviewer.parseCsv(",b,\n1,2,3\n")
        assertEquals(listOf("Column 1", "b", "Column 3"), table.columns)
    }

    @Test
    fun csvParse_preservesTrailingDelimiterAsEmptyField() {
        val table = SpatialQuickLookPreviewer.parseCsv("a,b\n1,")
        assertEquals(listOf("a", "b"), table.columns)
        assertEquals(listOf("1", ""), table.rows[0])
        val onlyTrailing = SpatialQuickLookPreviewer.parseCsv("a,b,\n")
        assertEquals(listOf("a", "b", "Column 3"), onlyTrailing.columns)
    }

    @Test
    fun csvParse_emptyInputReturnsEmptyTable() {
        val table = SpatialQuickLookPreviewer.parseCsv("")
        assertTrue(table.columns.isEmpty())
        assertTrue(table.rows.isEmpty())
        assertFalse(table.truncated)
        assertFalse(table.malformed)
        val ws = SpatialQuickLookPreviewer.parseCsv("\n\n\n")
        assertTrue(ws.columns.isEmpty())
        assertTrue(ws.rows.isEmpty())
    }

    @Test
    fun csvParse_capsRowsAndFlagsTruncation() {
        val raw = "id,val\n" + (1..300).joinToString("\n") { "row$it,val$it" }
        val table = SpatialQuickLookPreviewer.parseCsv(raw)
        assertTrue(table.truncated)
        assertEquals(SpatialQuickLookPreviewer.MAX_CSV_ROWS, table.rows.size)
        assertEquals("row1", table.rows.first()[0])
        assertEquals("row${SpatialQuickLookPreviewer.MAX_CSV_ROWS}", table.rows.last()[0])

        val limited = SpatialQuickLookPreviewer.parseCsv(raw, maxRows = 2)
        assertTrue(limited.truncated)
        assertEquals(2, limited.rows.size)
    }

    @Test
    fun csvParse_capsColumnsAndCellLength() {
        val header = (1..80).joinToString(",") { "c$it" }
        val row = (1..80).joinToString(",") { "v$it" }
        val wide = SpatialQuickLookPreviewer.parseCsv("$header\n$row\n")
        assertTrue(wide.truncated)
        assertEquals(SpatialQuickLookPreviewer.MAX_CSV_COLUMNS, wide.columns.size)
        assertEquals(SpatialQuickLookPreviewer.MAX_CSV_COLUMNS, wide.rows[0].size)

        val longCell = "x".repeat(SpatialQuickLookPreviewer.MAX_CSV_CELL_LENGTH + 500)
        val tall = SpatialQuickLookPreviewer.parseCsv("a\n$longCell\n")
        assertTrue(tall.truncated)
        assertEquals(SpatialQuickLookPreviewer.MAX_CSV_CELL_LENGTH, tall.rows[0][0].length)
    }

    // ── Markdown summarisation ───────────────────────────────────────────

    @Test
    fun markdownSummary_extractsHeadingsAndIgnoresFencedCodeBlocks() {
        val md = """
            # Title
            Intro [link](https://example.com)

            ## Section
            ```kotlin
            # not heading
            ```
            ### Details ###
        """.trimIndent()
        val summary = SpatialQuickLookPreviewer.summarizeMarkdown(md)
        assertEquals(3, summary.headings.size)
        assertEquals(MarkdownHeading(1, "Title", 1), summary.headings[0])
        assertEquals(MarkdownHeading(2, "Section", 4), summary.headings[1])
        assertEquals(MarkdownHeading(3, "Details", 8), summary.headings[2])
        assertEquals(1, summary.codeBlockCount)
        assertEquals(1, summary.linkCount)
        assertTrue(summary.wordCount > 5)
        assertEquals(8, summary.lineCount)
    }

    @Test
    fun markdownSummary_emptyDocumentReturnsZeros() {
        val summary = SpatialQuickLookPreviewer.summarizeMarkdown("")
        assertTrue(summary.headings.isEmpty())
        assertEquals(0, summary.wordCount)
        assertEquals(0, summary.lineCount)
        assertEquals(0, summary.codeBlockCount)
        assertEquals(0, summary.linkCount)
    }

    // ── Image metadata ───────────────────────────────────────────────────

    @Test
    fun imagePreview_usesExplicitPixelDimensions() {
        val p = previewer()
        val entry = p.open(imageRequest(width = 1200, height = 800))
        val body = entry.body as PreviewBody.Image
        assertEquals(1200, body.widthPx)
        assertEquals(800, body.heightPx)
        assertEquals(1.5f, body.aspectRatio, 0.0001f)
        assertTrue(body.dimensionsDetected)
        assertEquals("PNG", body.format)
        assertEquals(1.5f, entry.layout.aspectRatio, 0.0001f)
        assertEquals(1.5f, entry.layout.widthMeters / entry.layout.heightMeters, 0.001f)
        assertTrue(entry.layout.withinComfortBounds)
    }

    @Test
    fun imagePreview_detectsPngDimensionsFromDataUri() {
        val png = pngBytes(width = 640, height = 480)
        val dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)
        val p = previewer()
        val entry = p.open(
            PreviewRequest(
                kind = PreviewKind.IMAGE,
                title = "pasted.png",
                content = dataUri,
                mimeType = "image/png",
            ),
        )
        val body = entry.body as PreviewBody.Image
        assertTrue(body.dimensionsDetected)
        assertEquals(640, body.widthPx)
        assertEquals(480, body.heightPx)
        assertEquals("PNG", body.format)
        assertEquals(4f / 3f, body.aspectRatio, 0.001f)
        assertEquals("pasted.png", entry.title)
    }

    @Test
    fun imagePreview_detectsGifAndJpegHeaders() {
        val gifUri = "data:image/gif;base64," + Base64.getEncoder().encodeToString(gifBytes(320, 240))
        val gifEntry = previewer().open(
            PreviewRequest(kind = PreviewKind.IMAGE, title = "anim.gif", content = gifUri, mimeType = "image/gif"),
        )
        val gif = gifEntry.body as PreviewBody.Image
        assertTrue(gif.dimensionsDetected)
        assertEquals(320, gif.widthPx)
        assertEquals(240, gif.heightPx)
        assertEquals("GIF", gif.format)

        val jpegUri = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpegBytes(1024, 768))
        val jpegEntry = previewer().open(
            PreviewRequest(kind = PreviewKind.IMAGE, title = "photo.jpg", content = jpegUri, mimeType = "image/jpeg"),
        )
        val jpeg = jpegEntry.body as PreviewBody.Image
        assertTrue(jpeg.dimensionsDetected)
        assertEquals(1024, jpeg.widthPx)
        assertEquals(768, jpeg.heightPx)
        assertEquals("JPEG", jpeg.format)
    }

    @Test
    fun imagePreview_missingOrInvalidDimensionsFallsBackSafely() {
        val noDims = previewer().open(
            PreviewRequest(kind = PreviewKind.IMAGE, title = "unknown.webp", sourceUri = "file:///x/unknown.webp"),
        )
        val body = noDims.body as PreviewBody.Image
        assertFalse(body.dimensionsDetected)
        assertEquals(0, body.widthPx)
        assertEquals(0, body.heightPx)
        assertEquals(SpatialQuickLookPreviewer.DEFAULT_ASPECT_RATIO, body.aspectRatio, 0.0001f)
        assertEquals("WebP", body.format)
        assertTrue(noDims.layout.withinComfortBounds)

        val badBase64 = previewer().open(
            PreviewRequest(
                kind = PreviewKind.IMAGE,
                title = "broken.png",
                content = "data:image/png;base64,!!!not-base64!!!",
                mimeType = "image/png",
            ),
        )
        assertFalse((badBase64.body as PreviewBody.Image).dimensionsDetected)
    }

    // ── 3D model metadata ────────────────────────────────────────────────

    @Test
    fun model3d_gltfJsonExtractsMetadata() {
        val gltf = """
            {
              "asset": {"version": "2.0", "generator": "BloodAuraTest"},
              "scene": 0,
              "scenes": [{}],
              "nodes": [{}, {}],
              "meshes": [{"primitives": [{"attributes": {"POSITION": 0}}, {"attributes": {"POSITION": 1}}]}],
              "materials": [{}],
              "textures": [{}, {}],
              "images": [{}],
              "animations": [{}],
              "accessors": [
                {"type": "VEC3", "count": 24},
                {"type": "VEC3", "count": 36},
                {"type": "SCALAR", "count": 99}
              ],
              "extensionsUsed": ["KHR_materials_unlit", "KHR_draco_mesh_compression"],
              "buffers": [{}]
            }
        """.trimIndent()
        val info = SpatialQuickLookPreviewer.parseModel3D(
            fileName = "scene.gltf",
            mimeType = "model/gltf+json",
            content = gltf,
            declaredSizeBytes = 2048L,
        )
        assertEquals(ModelFormat.GLTF, info.format)
        assertTrue(info.valid)
        assertNull(info.error)
        assertEquals(2048L, info.fileSizeBytes)
        assertEquals("2.0", info.metadata["gltfVersion"])
        assertEquals("BloodAuraTest", info.metadata["generator"])
        assertEquals("0", info.metadata["defaultScene"])
        assertEquals("1", info.metadata["sceneCount"])
        assertEquals("2", info.metadata["nodeCount"])
        assertEquals("1", info.metadata["meshCount"])
        assertEquals("2", info.metadata["primitiveCount"])
        assertEquals("1", info.metadata["materialCount"])
        assertEquals("2", info.metadata["textureCount"])
        assertEquals("1", info.metadata["imageCount"])
        assertEquals("1", info.metadata["animationCount"])
        assertEquals("1", info.metadata["bufferCount"])
        assertEquals("3", info.metadata["accessorCount"])
        assertEquals("36", info.metadata["vertexCount"])
        assertEquals("KHR_materials_unlit,KHR_draco_mesh_compression", info.metadata["extensionsUsed"])
        assertEquals("scene.gltf", info.metadata["fileName"])
    }

    @Test
    fun model3d_glbContainerParsesHeaderAndJsonChunk() {
        val gltfJson = """{"asset":{"version":"2.0"},"scenes":[{}],"nodes":[{},{}],"meshes":[{"primitives":[{}]}]}"""
        val glb = buildGlb(gltfJson, ByteArray(16) { 7 })
        val base64 = Base64.getEncoder().encodeToString(glb)
        val info = SpatialQuickLookPreviewer.parseModel3D(
            fileName = "robot.glb",
            mimeType = "model/gltf-binary",
            content = base64,
        )
        assertEquals(ModelFormat.GLB, info.format)
        assertTrue(info.valid)
        assertNull(info.error)
        assertEquals(glb.size.toLong(), info.fileSizeBytes)
        assertEquals("GLB", info.metadata["container"])
        assertEquals("2", info.metadata["glbVersion"])
        assertEquals(glb.size.toString(), info.metadata["glbDeclaredLength"])
        assertEquals("2.0", info.metadata["gltfVersion"])
        assertEquals("1", info.metadata["sceneCount"])
        assertEquals("2", info.metadata["nodeCount"])
        assertEquals("1", info.metadata["primitiveCount"])
        assertEquals("16", info.metadata["binChunkBytes"])
        assertEquals("robot.glb", info.metadata["fileName"])
    }

    @Test
    fun model3d_glbDataUriIsSupported() {
        val gltfJson = """{"asset":{"version":"2.0"},"nodes":[{}]}"""
        val glb = buildGlb(gltfJson)
        val dataUri = "data:model/gltf-binary;base64," + Base64.getEncoder().encodeToString(glb)
        val info = SpatialQuickLookPreviewer.parseModel3D(
            fileName = null,
            mimeType = "model/gltf-binary",
            content = dataUri,
        )
        assertTrue(info.valid)
        assertEquals(ModelFormat.GLB, info.format)
        assertEquals("1", info.metadata["nodeCount"])
        assertEquals(glb.size.toLong(), info.fileSizeBytes)
    }

    @Test
    fun model3d_glbDeclaredLengthMismatchReportsErrorButKeepsMetadata() {
        val gltfJson = """{"asset":{"version":"2.0"},"nodes":[{},{}]}"""
        val glb = buildGlb(gltfJson)
        val truncatedView = glb.copyOf()
        ByteBuffer.wrap(truncatedView, 8, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(glb.size + 999)
        val info = SpatialQuickLookPreviewer.parseModel3D(
            fileName = "broken.glb",
            mimeType = "model/gltf-binary",
            content = Base64.getEncoder().encodeToString(truncatedView),
        )
        assertFalse(info.valid)
        assertNotNull(info.error)
        assertTrue(info.error!!.contains("exceeds"))
        assertEquals("2", info.metadata["nodeCount"])
    }

    @Test
    fun model3d_invalidPayloadsFailSafely() {
        val badMagic = ByteArray(20) { 1 }
        val badMagicInfo = SpatialQuickLookPreviewer.parseModel3D(
            fileName = "bad.glb",
            mimeType = "model/gltf-binary",
            content = Base64.getEncoder().encodeToString(badMagic),
        )
        assertFalse(badMagicInfo.valid)
        assertNotNull(badMagicInfo.error)

        val invalidJson = SpatialQuickLookPreviewer.parseModel3D(
            fileName = "bad.gltf",
            mimeType = "model/gltf+json",
            content = "{not json",
        )
        assertFalse(invalidJson.valid)
        assertEquals(ModelFormat.GLTF, invalidJson.format)
        assertNotNull(invalidJson.error)

        val unsupported = SpatialQuickLookPreviewer.parseModel3D(
            fileName = "bad.glb",
            mimeType = "model/gltf-binary",
            content = "plain text not base64!",
        )
        assertFalse(unsupported.valid)
        assertNotNull(unsupported.error)
    }

    @Test
    fun model3d_emptyContentStillDescribesFormatAndSize() {
        val info = SpatialQuickLookPreviewer.parseModel3D(
            fileName = "susanne.glb",
            mimeType = null,
            content = "",
            declaredSizeBytes = 4096L,
        )
        assertEquals(ModelFormat.GLB, info.format)
        assertTrue(info.valid)
        assertNull(info.error)
        assertEquals(4096L, info.fileSizeBytes)
        assertEquals("4096", info.metadata["fileSizeBytes"])
        assertEquals("glb", info.metadata["format"])
    }

    @Test
    fun model3d_openThroughPreviewerExposesBodyAndPanel() {
        val gltf = """{"asset":{"version":"2.0"},"meshes":[{"primitives":[{}]}]}"""
        val entry = previewer().open(
            PreviewRequest(
                kind = PreviewKind.MODEL_3D,
                title = "Ship.gltf",
                content = gltf,
                mimeType = "model/gltf+json",
            ),
        )
        val body = entry.body as PreviewBody.Model3D
        assertTrue(body.info.valid)
        assertEquals("1", body.info.metadata["meshCount"])
        assertEquals(ModelFormat.GLTF, body.info.format)
        assertTrue(entry.layout.withinComfortBounds)
        assertEquals(4f / 3f, entry.layout.aspectRatio, 0.0001f)
    }

    // ── Kind detection ───────────────────────────────────────────────────

    @Test
    fun detectKind_usesExtensionsAndMimeTypes() {
        assertEquals(PreviewKind.IMAGE, SpatialQuickLookPreviewer.detectKind("Photo.PNG"))
        assertEquals(PreviewKind.MARKDOWN, SpatialQuickLookPreviewer.detectKind("file:///notes/todo.md?raw=1"))
        assertEquals(PreviewKind.JSON, SpatialQuickLookPreviewer.detectKind("data.json"))
        assertEquals(PreviewKind.CSV, SpatialQuickLookPreviewer.detectKind("sheet.tsv"))
        assertEquals(PreviewKind.CODE, SpatialQuickLookPreviewer.detectKind("Main.kt"))
        assertEquals(PreviewKind.MODEL_3D, SpatialQuickLookPreviewer.detectKind("model.glb"))
        assertEquals(PreviewKind.MODEL_3D, SpatialQuickLookPreviewer.detectKind("scene.gltf"))
        assertEquals(PreviewKind.JSON, SpatialQuickLookPreviewer.detectKind(null, "application/json; charset=utf-8"))
        assertEquals(PreviewKind.CSV, SpatialQuickLookPreviewer.detectKind(null, "text/csv"))
        assertEquals(PreviewKind.IMAGE, SpatialQuickLookPreviewer.detectKind(null, "image/png"))
        assertEquals(PreviewKind.MODEL_3D, SpatialQuickLookPreviewer.detectKind(null, "model/gltf-binary"))
        assertEquals(PreviewKind.CODE, SpatialQuickLookPreviewer.detectKind(null, "text/plain"))
        assertNull(SpatialQuickLookPreviewer.detectKind("archive.zip"))
        assertNull(SpatialQuickLookPreviewer.detectKind(null, null))
    }

    // ── Controller: open / history / dismiss ─────────────────────────────

    @Test
    fun open_populatesStateAndGeneratesIdAndTitle() {
        val p = previewer()
        assertFalse(p.state.value.isVisible)
        val entry = p.open(codeRequest())
        assertEquals("ql-1", entry.id)
        assertEquals(now, entry.createdAtMs)
        assertEquals(PreviewKind.CODE, entry.kind)
        assertEquals("Main.kt", entry.title)
        assertEquals("Main.kt", entry.sourceUri?.substringAfterLast('/'))
        assertEquals(PreviewKind.CODE, p.current?.kind)
        assertTrue(p.state.value.isVisible)
        assertEquals(1, p.state.value.historySize)
        assertEquals(1f, p.state.value.zoom, 0f)
        assertFalse(p.state.value.canGoBack)
        assertFalse(p.state.value.canGoForward)
    }

    @Test
    fun open_titleFallsBackToDisplayNameWhenNoUri() {
        val entry = previewer().open(
            PreviewRequest(kind = PreviewKind.MARKDOWN, title = "  ", content = "# Hi"),
        )
        assertEquals("Markdown", entry.title)
    }

    @Test
    fun codePreview_detectsLanguageAndLines() {
        val entry = previewer().open(
            PreviewRequest(
                kind = PreviewKind.CODE,
                title = "script",
                content = "line1\r\nline2\r\nline3",
                sourceUri = "file:///tmp/script.py",
            ),
        )
        val body = entry.body as PreviewBody.Code
        assertEquals("Python", body.language)
        assertEquals(listOf("line1", "line2", "line3"), body.lines)
        assertEquals(3, body.totalLineCount)
        assertFalse(body.truncated)

        val override = previewer().open(
            PreviewRequest(
                kind = PreviewKind.CODE,
                title = "x",
                content = "echo hi",
                language = "Bash",
            ),
        )
        assertEquals("Bash", (override.body as PreviewBody.Code).language)
    }

    @Test
    fun codePreview_truncatesExtremelyLongFiles() {
        val content = (1..(SpatialQuickLookPreviewer.MAX_CODE_LINES + 25))
            .joinToString("\n") { "line $it" }
        val entry = previewer().open(
            PreviewRequest(kind = PreviewKind.CODE, title = "big.kt", content = content, sourceUri = "file:///big.kt"),
        )
        val body = entry.body as PreviewBody.Code
        assertTrue(body.truncated)
        assertEquals(SpatialQuickLookPreviewer.MAX_CODE_LINES, body.lines.size)
        assertEquals(SpatialQuickLookPreviewer.MAX_CODE_LINES + 25, body.totalLineCount)
    }

    @Test
    fun history_backForward_navigateAndResetViewTransform() {
        val p = previewer()
        p.open(codeRequest(id = "a", title = "A", content = "a"))
        p.open(codeRequest(id = "b", title = "B", content = "b"))
        p.open(codeRequest(id = "c", title = "C", content = "c"))
        assertEquals("c", p.current?.id)
        assertEquals(3, p.state.value.historySize)

        p.setZoom(2.5f)
        p.panBy(0.1f, 0.1f)
        assertTrue(p.state.value.zoom > 1f)
        assertTrue(p.state.value.panX != 0f || p.state.value.panY != 0f)

        assertEquals("b", p.back()?.id)
        assertEquals(1f, p.state.value.zoom, 0f)
        assertEquals(0f, p.state.value.panX, 0f)
        assertEquals(0f, p.state.value.panY, 0f)
        assertTrue(p.state.value.canGoBack)
        assertTrue(p.state.value.canGoForward)

        assertEquals("a", p.back()?.id)
        assertFalse(p.state.value.canGoBack)
        assertNull(p.back())
        assertEquals("a", p.current?.id)

        assertEquals("b", p.forward()?.id)
        assertEquals("c", p.forward()?.id)
        assertFalse(p.state.value.canGoForward)
        assertNull(p.forward())
        assertEquals("c", p.current?.id)
    }

    @Test
    fun openAfterBack_truncatesForwardHistory() {
        val p = previewer()
        p.open(codeRequest(id = "a", title = "A"))
        p.open(codeRequest(id = "b", title = "B"))
        p.open(codeRequest(id = "c", title = "C"))
        p.back()
        assertEquals("b", p.current?.id)
        p.open(codeRequest(id = "d", title = "D"))
        val state = p.state.value
        assertEquals(listOf("a", "b", "d"), state.entries.map { it.id })
        assertEquals("d", state.current?.id)
        assertFalse(state.canGoForward)
        assertEquals("b", p.back()?.id)
    }

    @Test
    fun openSameCurrentId_refreshesInPlaceWithoutDuplicatingHistory() {
        val p = previewer()
        p.open(codeRequest(id = "a", title = "Old", content = "old"))
        p.setZoom(3f)
        p.panBy(0.2f, 0.2f)
        now += 5000L
        val refreshed = p.open(codeRequest(id = " a ", title = "New", content = "new"))
        assertEquals("a", refreshed.id)
        assertEquals("New", refreshed.title)
        assertEquals(now, refreshed.createdAtMs)
        assertEquals(1, p.state.value.historySize)
        assertEquals(1f, p.state.value.zoom, 0f)
        assertEquals(0f, p.state.value.panX, 0f)
        assertEquals(listOf("new"), (p.current?.body as PreviewBody.Code).lines)
    }

    @Test
    fun maxHistory_dropsOldestEntries() {
        val p = previewer(maxHistory = 3)
        p.open(codeRequest(id = "a"))
        p.open(codeRequest(id = "b"))
        p.open(codeRequest(id = "c"))
        p.open(codeRequest(id = "d"))
        assertEquals(3, p.state.value.historySize)
        assertEquals(listOf("b", "c", "d"), p.state.value.entries.map { it.id })
        assertEquals("d", p.current?.id)
        assertEquals("c", p.back()?.id)
        assertEquals("b", p.back()?.id)
        assertNull(p.back())
    }

    @Test
    fun dismiss_removesCurrentAndShowsPreviousThenHides() {
        val p = previewer()
        p.open(codeRequest(id = "a"))
        p.open(codeRequest(id = "b"))
        p.setZoom(2f)
        assertEquals("a", p.dismiss()?.id)
        assertEquals(1, p.state.value.historySize)
        assertEquals(1f, p.state.value.zoom, 0f)
        assertTrue(p.state.value.isVisible)
        assertNull(p.dismiss())
        assertNull(p.current)
        assertFalse(p.state.value.isVisible)
        assertTrue(p.state.value.entries.isEmpty())
        assertNull(p.dismiss())
    }

    @Test
    fun dismiss_middleEntryKeepsNextNearestPreview() {
        val p = previewer()
        p.open(codeRequest(id = "a"))
        p.open(codeRequest(id = "b"))
        p.open(codeRequest(id = "c"))
        p.back() // current is b
        assertEquals("c", p.dismiss()?.id)
        assertEquals(listOf("a", "c"), p.state.value.entries.map { it.id })
        assertEquals("a", p.back()?.id)
    }

    @Test
    fun closeAll_clearsHistoryAndHidesOverlay() {
        val p = previewer()
        p.open(codeRequest(id = "a"))
        p.open(codeRequest(id = "b"))
        p.closeAll()
        val state = p.state.value
        assertFalse(state.isVisible)
        assertTrue(state.entries.isEmpty())
        assertEquals(-1, state.index)
        assertNull(p.current)
        assertNull(p.back())
        assertNull(p.forward())
    }

    @Test
    fun currentIdIsUsedVerbatimWhenProvided() {
        val p = previewer()
        val entry = p.open(codeRequest(id = "custom-id"))
        assertEquals("custom-id", entry.id)
        assertEquals("custom-id", p.current?.id)
        val auto = p.open(codeRequest(id = "   "))
        assertEquals("ql-1", auto.id)
        assertEquals(2, p.state.value.historySize)
    }

    // ── Controller: zoom / pan ───────────────────────────────────────────

    @Test
    fun zoom_clampedBetweenHalfAndFourX() {
        val p = previewer()
        p.open(imageRequest(width = 1600, height = 900))
        assertEquals(4f, p.setZoom(99f), 0f)
        assertEquals(4f, p.state.value.zoom, 0f)
        assertEquals(0.5f, p.setZoom(0.01f), 0f)
        assertEquals(0.5f, p.state.value.zoom, 0f)
        assertEquals(1.5f, p.zoomBy(1f), 0f)
        assertEquals(0.5f, p.zoomBy(-100f), 0f)
        assertEquals(4f, p.zoomBy(100f), 0f)

        assertEquals(2f, p.setZoom(2f), 0f)
        assertEquals(2f, p.setZoom(Float.NaN), 0f) // NaN keeps current zoom
        assertEquals(2f, p.zoomBy(Float.POSITIVE_INFINITY), 0f) // non-finite delta ignored
        assertEquals(2f, p.state.value.zoom, 0f)
    }

    @Test
    fun pan_isZeroAtOneXAndClampedToZoomedOverflow() {
        val p = previewer()
        p.open(imageRequest(width = 1600, height = 900))
        val layout = p.current!!.layout
        p.panBy(0.5f, 0.5f)
        assertEquals(0f, p.state.value.panX, 0f)
        assertEquals(0f, p.state.value.panY, 0f)
        assertEquals(0f, p.state.value.maxPanXMeters, 0f)

        p.setZoom(2f)
        val maxX = layout.widthMeters * 0.5f
        val maxY = layout.heightMeters * 0.5f
        assertEquals(maxX, p.state.value.maxPanXMeters, 0.0001f)
        assertEquals(maxY, p.state.value.maxPanYMeters, 0.0001f)

        p.panBy(100f, 100f)
        assertEquals(maxX, p.state.value.panX, 0.0001f)
        assertEquals(maxY, p.state.value.panY, 0.0001f)
        assertEquals(maxX, p.state.value.maxPanXMeters, 0.0001f)

        p.panBy(-1000f, -1000f)
        assertEquals(-maxX, p.state.value.panX, 0.0001f)
        assertEquals(-maxY, p.state.value.panY, 0.0001f)

        p.setPan(0.1f, 0.05f)
        assertEquals(0.1f, p.state.value.panX, 0.0001f)
        assertEquals(0.05f, p.state.value.panY, 0.0001f)

        p.setPan(Float.NaN, Float.NaN)
        assertEquals(0f, p.state.value.panX, 0f)
        assertEquals(0f, p.state.value.panY, 0f)
    }

    @Test
    fun zoomingOutOrBelowOneClampsAndResetsPan() {
        val p = previewer()
        p.open(imageRequest(width = 1600, height = 900))
        val layout = p.current!!.layout
        p.setZoom(4f)
        p.panBy(100f, 100f)
        assertEquals(layout.widthMeters * 1.5f, p.state.value.panX, 0.0001f)

        p.setZoom(2f)
        assertEquals(layout.widthMeters * 0.5f, p.state.value.panX, 0.0001f)
        assertEquals(layout.heightMeters * 0.5f, p.state.value.panY, 0.0001f)
        assertEquals(layout.widthMeters * 2f, p.state.value.zoomedWidthMeters, 0.0001f)
        assertEquals(layout.heightMeters * 2f, p.state.value.zoomedHeightMeters, 0.0001f)

        p.setZoom(0.5f)
        assertEquals(0f, p.state.value.panX, 0f)
        assertEquals(0f, p.state.value.panY, 0f)
    }

    @Test
    fun resetView_resetsZoomAndPan() {
        val p = previewer()
        p.open(imageRequest(width = 1600, height = 900))
        p.setZoom(3f)
        p.panBy(0.2f, 0.1f)
        p.resetView()
        assertEquals(1f, p.state.value.zoom, 0f)
        assertEquals(0f, p.state.value.panX, 0f)
        assertEquals(0f, p.state.value.panY, 0f)
    }

    @Test
    fun zoomAndPanWithoutCurrentEntryAreSafeNoOps() {
        val p = previewer()
        p.panBy(1f, 1f)
        p.setPan(1f, 1f)
        p.resetView()
        assertNull(p.current)
        assertEquals(0f, p.state.value.panX, 0f)
        assertEquals(0f, p.state.value.panY, 0f)
    }

    @Test
    fun panByNonFiniteDeltaIsIgnored() {
        val p = previewer()
        p.open(imageRequest(width = 1600, height = 900))
        p.setZoom(2f)
        p.setPan(0.1f, 0.1f)
        p.panBy(Float.NaN, Float.NaN)
        assertEquals(0.1f, p.state.value.panX, 0.0001f)
        assertEquals(0.1f, p.state.value.panY, 0.0001f)
    }

    // ── Controller: distance, reflow & content integration ───────────────

    @Test
    fun requestDistanceIsClampedAndStored() {
        val tooClose = previewer().open(
            PreviewRequest(kind = PreviewKind.CODE, title = "a", content = "x", distanceMeters = 0.1f),
        )
        assertEquals(SpatialQuickLookPreviewer.MIN_DISTANCE_METERS, tooClose.distanceMeters, 0.0001f)
        assertEquals(SpatialQuickLookPreviewer.MIN_DISTANCE_METERS, tooClose.layout.distanceMeters, 0.0001f)

        val tooFar = previewer().open(
            PreviewRequest(kind = PreviewKind.CODE, title = "b", content = "x", distanceMeters = 50f),
        )
        assertEquals(SpatialQuickLookPreviewer.MAX_DISTANCE_METERS, tooFar.distanceMeters, 0.0001f)

        val defaulted = previewer().open(codeRequest())
        assertEquals(SpatialQuickLookPreviewer.DEFAULT_DISTANCE_METERS, defaulted.distanceMeters, 0.0001f)
    }

    @Test
    fun reposition_recomputesLayoutAndReclampsPan() {
        val p = previewer()
        p.open(imageRequest(width = 1600, height = 900))
        p.setZoom(2f)
        p.panBy(100f, 100f)
        p.reposition(3.0f)
        val entry = p.current!!
        assertEquals(3.0f, entry.distanceMeters, 0.0001f)
        assertEquals(16f / 9f, entry.layout.aspectRatio, 0.001f)
        assertEquals(16f / 9f, entry.layout.widthMeters / entry.layout.heightMeters, 0.001f)
        assertTrue(entry.layout.withinComfortBounds)

        p.reposition(0.1f)
        val near = p.current!!
        assertEquals(SpatialQuickLookPreviewer.MIN_DISTANCE_METERS, near.distanceMeters, 0.0001f)
        assertEquals(near.layout.widthMeters * 0.5f, p.state.value.panX, 0.0001f)
        assertEquals(near.layout.heightMeters * 0.5f, p.state.value.panY, 0.0001f)

        val empty = previewer()
        assertNull(empty.reposition(2f))
    }

    @Test
    fun previewerOpensJsonCsvAndMarkdownBodiesEndToEnd() {
        val p = previewer()
        val jsonEntry = p.open(
            PreviewRequest(kind = PreviewKind.JSON, title = "config.json", content = """{"debug":true}"""),
        )
        val json = jsonEntry.body as PreviewBody.Json
        assertTrue(json.valid)
        assertTrue(json.pretty.contains("\"debug\": true"))
        assertEquals(1, json.keyCount)
        assertEquals(1, json.valueCount)
        assertTrue(jsonEntry.layout.withinComfortBounds)

        val csvEntry = p.open(
            PreviewRequest(kind = PreviewKind.CSV, title = "data.csv", content = "a,b\n1,2\n"),
        )
        val csv = csvEntry.body as PreviewBody.Csv
        assertEquals(listOf("a", "b"), csv.table.columns)
        assertEquals(listOf("1", "2"), csv.table.rows[0])

        val mdEntry = p.open(
            PreviewRequest(kind = PreviewKind.MARKDOWN, title = "note.md", content = "# Hello\nWorld"),
        )
        val md = mdEntry.body as PreviewBody.Markdown
        assertEquals(1, md.summary.headings.size)
        assertEquals("Hello", md.summary.headings[0].text)
        assertEquals("# Hello\nWorld", md.raw)
    }

    // ── Fixture builders ─────────────────────────────────────────────────

    private fun pngBytes(width: Int, height: Int): ByteArray {
        val bytes = ByteArray(33)
        byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A,
        ).copyInto(bytes, 0)
        bytes[12] = 'I'.code.toByte()
        bytes[13] = 'H'.code.toByte()
        bytes[14] = 'D'.code.toByte()
        bytes[15] = 'R'.code.toByte()
        ByteBuffer.wrap(bytes, 16, 8).order(ByteOrder.BIG_ENDIAN).putInt(width).putInt(height)
        return bytes
    }

    private fun gifBytes(width: Int, height: Int): ByteArray {
        val bytes = ByteArray(16)
        "GIF89a".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
        bytes[6] = (width and 0xFF).toByte()
        bytes[7] = ((width shr 8) and 0xFF).toByte()
        bytes[8] = (height and 0xFF).toByte()
        bytes[9] = ((height shr 8) and 0xFF).toByte()
        return bytes
    }

    private fun jpegBytes(width: Int, height: Int): ByteArray {
        val bytes = ByteArray(32)
        // SOI
        bytes[0] = 0xFF.toByte()
        bytes[1] = 0xD8.toByte()
        // APP0 marker, length 0x10 (14 bytes of payload)
        bytes[2] = 0xFF.toByte()
        bytes[3] = 0xE0.toByte()
        bytes[4] = 0x00
        bytes[5] = 0x10
        // SOF0 at offset 20
        bytes[20] = 0xFF.toByte()
        bytes[21] = 0xC0.toByte()
        bytes[22] = 0x00
        bytes[23] = 0x11
        bytes[24] = 0x08
        bytes[25] = ((height shr 8) and 0xFF).toByte()
        bytes[26] = (height and 0xFF).toByte()
        bytes[27] = ((width shr 8) and 0xFF).toByte()
        bytes[28] = (width and 0xFF).toByte()
        bytes[29] = 0x03
        return bytes
    }

    private fun buildGlb(json: String, bin: ByteArray = ByteArray(0)): ByteArray {
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        val paddedJsonLength = ((jsonBytes.size + 3) / 4) * 4
        val jsonChunk = ByteArray(paddedJsonLength) { index ->
            if (index < jsonBytes.size) jsonBytes[index] else ' '.code.toByte()
        }
        val paddedBinLength = ((bin.size + 3) / 4) * 4
        val hasBin = bin.isNotEmpty()
        val totalLength = 12 + 8 + jsonChunk.size + if (hasBin) 8 + paddedBinLength else 0
        val buffer = ByteBuffer.allocate(totalLength).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0x46546C67) // "glTF"
        buffer.putInt(2)
        buffer.putInt(totalLength)
        buffer.putInt(jsonChunk.size)
        buffer.putInt(0x4E4F534A) // "JSON"
        buffer.put(jsonChunk)
        if (hasBin) {
            buffer.putInt(paddedBinLength)
            buffer.putInt(0x004E4942) // "BIN\0"
            val paddedBin = ByteArray(paddedBinLength)
            bin.copyInto(paddedBin)
            buffer.put(paddedBin)
        }
        return buffer.array()
    }
}
