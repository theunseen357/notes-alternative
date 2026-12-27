package com.notesalternative.app

import com.notesalternative.app.data.BooxNoteImporter
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.pen.data.ShapeFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BooxNoteImporterTest {

    @Test
    fun parsesSyntheticSingleNoteBooxArchiveWithPointsAndShapes() {
        val noteId = "7a960ca753b0420ea2d5b88d57f7bf62"
        val pageId = "ba338e220eda49268c7126a02970a160"
        val pointsId = "e858c829-d2f3-4994-b9fb-95bcc8003fa3"
        val strokeId = "92c1ab73-4ec1-4f70-907a-dc11dcb0806d"

        val noteInfoPb = encodeNoteTree(
            noteId = noteId,
            name = "Physics Lecture 1",
            activePagesJson = """{"pageNameList":["$pageId"]}""",
            canvasW = 1860f,
            canvasH = 2480f,
        )
        val shapeContainerPb = encodeShapeContainer(
            strokeUuid = strokeId,
            colorArgb = 0xFF000000L,
            strokeWidth = 0.8f,
            penType = 5L, // Fountain pen in Boox Firmware
            pointsUuid = pointsId,
        )
        val shapeZipBytes = zipSingleEntry("shapes.pb", shapeContainerPb)
        val pointsBinBytes = encodePointsFile(
            pageId = pageId,
            pointsId = pointsId,
            strokeId = strokeId,
            points = listOf(
                Triple(100.5f, 200.25f, 2048),
                Triple(150.0f, 240.5f, 3072),
                Triple(210.75f, 290.0f, 4095),
            ),
        )

        val archiveBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                putEntry(zos, "$noteId/shape/$pageId#group1#1000.zip", shapeZipBytes)
                putEntry(zos, "$noteId/point/$pageId/$pageId#$pointsId#points", pointsBinBytes)
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(archiveBytes, "Fallback")
        assertEquals(1, parsed.size)
        val nb = parsed[0]
        assertEquals("Physics Lecture 1", nb.title)
        assertEquals(1860, nb.canvasWidth)
        assertEquals(2480, nb.canvasHeight)
        assertEquals(1, nb.pages.size)

        val page = nb.pages[0]
        assertEquals(1, page.shapes.size)
        val shape = page.shapes[0]
        assertEquals(ShapeFactory.SHAPE_BRUSH_SCRIBBLE, shape.shapeType)
        assertEquals(0.8f, shape.strokeWidth, 0.001f)
        assertEquals(3, shape.touchPointList.size())
        assertEquals(100.5f, shape.touchPointList.get(0).x, 0.001f)
        assertEquals(200.25f, shape.touchPointList.get(0).y, 0.001f)
        assertTrue(shape.touchPointList.get(2).pressure > 0.95f)
    }

    @Test
    fun parsesMultiNoteBackupSkippingFolderEntriesAndPreservingFolderName() {
        val folderId = "11111111111111111111111111111111"
        val noteId = "22222222222222222222222222222222"
        val pageId = "33333333333333333333333333333333"

        val folderMeta = ByteArrayOutputStream().apply {
            writeProtoString(this, 1, folderId)
            writeProtoString(this, 6, "Electrical Engineering")
        }.toByteArray()
        val noteMeta = ByteArrayOutputStream().apply {
            writeProtoString(this, 1, noteId)
            writeProtoString(this, 2, folderId)
            writeProtoString(this, 6, "Circuits 1")
            writeProtoString(this, 20, """{"pageNameList":["$pageId"]}""")
            writeProtoFloat(this, 22, 1860f)
            writeProtoFloat(this, 23, 2480f)
        }.toByteArray()
        val noteTree = ByteArrayOutputStream().apply {
            writeProtoBytes(this, 1, folderMeta)
            writeProtoBytes(this, 1, noteMeta)
        }.toByteArray()

        val archiveBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "note_tree", noteTree)
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(archiveBytes, "Backup")
        assertEquals(1, parsed.size)
        assertEquals("Circuits 1", parsed[0].title)
        assertEquals("Electrical Engineering", parsed[0].folderName)
    }

    @Test
    fun scalesBooxGo103CanvasUniformlyIntoExactIsoA4WithoutClipping() {
        val noteId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val pageId = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val pointsId = "cccccccc-cccc-cccc-cccc-cccccccccccc"
        val strokeId = "dddddddd-dddd-dddd-dddd-dddddddddddd"

        val noteInfoPb = encodeNoteTree(
            noteId = noteId,
            name = "Signals Notes",
            activePagesJson = """{"pageNameList":["$pageId"]}""",
            canvasW = 1860f,
            canvasH = 2480f,
        )
        val shapeContainerPb = encodeShapeContainer(
            strokeUuid = strokeId,
            colorArgb = 0xFF000000L,
            strokeWidth = 0.8f,
            penType = 0L,
            pointsUuid = pointsId,
        )
        val shapeZipBytes = zipSingleEntry("shapes.pb", shapeContainerPb)
        val pointsBinBytes = encodePointsFile(
            pageId = pageId,
            pointsId = pointsId,
            strokeId = strokeId,
            points = listOf(
                Triple(0f, 0f, 2048),
                Triple(1840f, 1240f, 3072),
                Triple(1860f, 2480f, 4095),
            ),
        )

        val archiveBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                putEntry(zos, "$noteId/shape/$pageId#group1#1000.zip", shapeZipBytes)
                putEntry(zos, "$noteId/point/$pageId/$pageId#$pointsId#points", pointsBinBytes)
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(
            zipBytes = archiveBytes,
            fallbackTitle = "Fallback",
            targetWidthPx = 1754,
            targetHeightPx = 2480,
        )
        assertEquals(1, parsed.size)
        val nb = parsed[0]
        assertEquals(1754, nb.canvasWidth)
        assertEquals(2480, nb.canvasHeight)
        val page = nb.pages[0]
        assertEquals(1754, page.width)
        assertEquals(2480, page.height)

        val expectedScale = 1754f / 1860f
        val expectedOffsetY = (2480f - 2480f * expectedScale) * 0.5f

        val shape = page.shapes[0]
        assertEquals(0.8f * expectedScale, shape.strokeWidth, 0.001f)
        val p0 = shape.touchPointList.get(0)
        val p1 = shape.touchPointList.get(1)
        val p2 = shape.touchPointList.get(2)

        assertEquals(0f, p0.x, 0.01f)
        assertEquals(expectedOffsetY, p0.y, 0.01f)

        // Stroke near right edge (x = 1840 in Boox) must fit strictly inside 1754px A4 width and remain centered vertically
        assertEquals(1840f * expectedScale, p1.x, 0.01f)
        assertTrue(p1.x <= 1754f)
        assertEquals(1240f, p1.y, 0.01f)

        // Bottom-right corner of Boox page maps cleanly inside A4 bounds with symmetric vertical margins
        assertEquals(1754f, p2.x, 0.01f)
        assertEquals(2480f - expectedOffsetY, p2.y, 0.01f)
    }

    @Test
    fun parsesBooxGo103ImagesMatricesUniversalShapesDpiWidthsTemplatesAndDeletedFilter() {
        val noteId = "1234567890abcdef1234567890abcdef"
        val pageId = "fedcba0987654321fedcba0987654321"
        val pointsId = "11111111-2222-3333-4444-555555555555"

        val sMoved = "aaaa0000-0000-0000-0000-000000000001"
        val sYellow = "aaaa0000-0000-0000-0000-000000000002"
        val sDeleted = "aaaa0000-0000-0000-0000-000000000003"
        val sOrphan = "aaaa0000-0000-0000-0000-000000000004"
        val sImage = "aaaa0000-0000-0000-0000-000000000005"
        val sOval = "aaaa0000-0000-0000-0000-000000000006"
        val sArrow = "aaaa0000-0000-0000-0000-000000000007"
        val sRect = "aaaa0000-0000-0000-0000-000000000008"

        // note_info with toolbar-cropped f23=2354 but full 1860x2480 in f12.pageInfoMap
        val noteMeta = ByteArrayOutputStream().apply {
            writeProtoString(this, 1, noteId)
            writeProtoString(this, 6, "Go103 Rich Test")
            writeProtoString(
                this,
                12,
                """{"defaultPageRect":{"left":0,"top":0,"right":1860,"bottom":2480},"pageInfoMap":{"$pageId":{"width":1860,"height":2480}}}""",
            )
            writeProtoString(this, 20, """{"pageNameList":["$pageId"]}""")
            writeProtoFloat(this, 22, 1860f)
            writeProtoFloat(this, 23, 2354f)
        }.toByteArray()
        val noteInfoPb = ByteArrayOutputStream().apply {
            writeProtoBytes(this, 1, noteMeta)
        }.toByteArray()

        val dpiExtra = """{"dpi":320.0,"maxPressure":4095.0}"""
        val shapeContainer = ByteArrayOutputStream().apply {
            // 1. Lasso-moved Ballpoint stroke (tx=+900, ty=+10)
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = sMoved,
                    colorArgb = 0xFF808080L,
                    width = 4.133858f,
                    penType = 2L,
                    pointsUuid = pointsId,
                    extraJson = dpiExtra,
                    matrixJson = """{"values":[1.0,0.0,900.0,0.0,1.0,10.0,0.0,0.0,1.0]}""",
                ),
            )
            // 2. Fat yellow highlighter (80px @ 320dpi)
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = sYellow,
                    colorArgb = 0xFFF0FF00L,
                    width = 80.0f,
                    penType = 15L,
                    pointsUuid = pointsId,
                    extraJson = dpiExtra,
                ),
            )
            // 3. Deleted stroke (f15 status = 1) — must be excluded!
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = sDeleted,
                    colorArgb = 0xFF000000L,
                    width = 4.0f,
                    penType = 2L,
                    pointsUuid = pointsId,
                    extraJson = dpiExtra,
                    status = 1L,
                ),
            )
            // 4. Embedded PNG image (penType = 19)
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = sImage,
                    colorArgb = 0xFF000000L,
                    width = 1.0f,
                    penType = 19L,
                    pointsUuid = pointsId,
                    boundingRectJson = """{"left":170.0,"top":1700.0,"right":670.0,"bottom":2340.0}""",
                    resourceJson = """{"relativePath":"/slide.png"}""",
                ),
            )
            // 5. Oval geometric shape (penType = 40)
            val ovalFc = """{"features":[{"geometry":{"coordinates":[[0.0,0.0],[200.0,200.0]],"type":"MultiPoint"},"properties":{"strokeAttr":{"color":-16777216,"enableColor":true,"width":3.0},"subType":"Oval"}}],"universalShapeType":"oval"}"""
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = sOval,
                    colorArgb = 0xFF000000L,
                    width = 3.0f,
                    penType = 40L,
                    pointsUuid = pointsId,
                    extraJson = dpiExtra,
                    matrixJson = """{"values":[1.5,0.0,900.0,0.0,1.5,1600.0,0.0,0.0,1.0]}""",
                    shapeDataJson = """{"featureCollection":"${ovalFc.replace("\"", "\\\"")}"}""",
                ),
            )
            // 6. Arrow geometric shape (DirectionLine)
            val arrowFc = """{"features":[{"geometry":{"coordinates":[[1000.0,1500.0],[1400.0,1550.0]],"type":"DirectionLine"},"properties":{"strokeAttr":{"color":-16777216,"enableColor":true,"width":4.0}}}],"universalShapeType":"direction_line"}"""
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = sArrow,
                    colorArgb = 0xFF000000L,
                    width = 4.0f,
                    penType = 40L,
                    pointsUuid = pointsId,
                    extraJson = dpiExtra,
                    shapeDataJson = """{"featureCollection":"${arrowFc.replace("\"", "\\\"")}"}""",
                ),
            )
            // 7. Rectangle (4 stitched polygon segments -> 1 closed shape)
            val rectFc = """{"features":[{"geometry":{"coordinates":[[[0.0,0.0],[200.0,0.0]],[[200.0,0.0],[200.0,200.0]],[[200.0,200.0],[0.0,200.0]],[[0.0,200.0],[0.0,0.0]]],"type":"Polygon"},"properties":{"strokeAttr":{"color":-16777216,"enableColor":true,"width":2.0}}}],"universalShapeType":"rectangle"}"""
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = sRect,
                    colorArgb = 0xFF000000L,
                    width = 2.0f,
                    penType = 40L,
                    pointsUuid = pointsId,
                    extraJson = dpiExtra,
                    matrixJson = """{"values":[2.0,0.0,100.0,0.0,1.0,50.0,0.0,0.0,1.0]}""",
                    shapeDataJson = """{"featureCollection":"${rectFc.replace("\"", "\\\"")}"}""",
                ),
            )
        }.toByteArray()

        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val multiPoints = encodeMultiStrokePointsFile(
            pageId = pageId,
            pointsId = pointsId,
            strokes = listOf(
                sMoved to listOf(Triple(200f, 1000f, 2048), Triple(300f, 1100f, 2048)),
                sYellow to listOf(Triple(250f, 560f, 2048), Triple(1250f, 570f, 2048)),
                sDeleted to listOf(Triple(150f, 150f, 2048), Triple(250f, 150f, 2048)),
                sOrphan to listOf(Triple(160f, 160f, 2048), Triple(260f, 160f, 2048)),
                sImage to listOf(Triple(600f, 800f, 2048), Triple(1100f, 1500f, 2048)),
            ),
        )
        val templateJson = """{"properties":{"resourceAttr":{"resName":"new_scribble_back_ground_grid_5_5"}}}"""

        val archive = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                putEntry(zos, "$noteId/template/json/$pageId.template_json", templateJson.toByteArray(StandardCharsets.UTF_8))
                putEntry(zos, "$noteId/resource/data/slide.png", fakePng)
                putEntry(zos, "$noteId/shape/$pageId#group1#1000.zip", zipSingleEntry("shapes.pb", shapeContainer))
                putEntry(zos, "$noteId/point/$pageId/$pageId#$pointsId#points", multiPoints)
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(archive, "Fallback", targetWidthPx = 1754, targetHeightPx = 2480)
        assertEquals(1, parsed.size)
        val nb = parsed[0]
        assertEquals(PageTemplate.MEDIUM_GRID, nb.defaultTemplate)
        val page = nb.pages[0]
        assertEquals(PageTemplate.MEDIUM_GRID, page.template)
        assertEquals(1754, page.width)
        assertEquals(2480, page.height)

        // Exact image extracted and scaled cleanly to A4 (1754/1860)
        val scale = 1754f / 1860f
        val dy = (2480f - 2480f * scale) * 0.5f
        assertEquals(1, page.images.size)
        val img = page.images[0]
        assertArrayEquals(fakePng, img.bytes)
        assertEquals("png", img.fileExtension)
        assertEquals(170f * scale, img.x, 0.05f)
        assertEquals(1700f * scale + dy, img.y, 0.05f)
        assertEquals(500f * scale, img.width, 0.05f)
        assertEquals(640f * scale, img.height, 0.05f)

        // Expected active shapes:
        // 1 moved stroke + 1 yellow highlighter + 1 oval + 2 arrow strokes (shaft + head) + 1 stitched rect = 6
        // (deleted f15=1, orphan point, and image type=19 are all excluded!)
        assertEquals(6, page.shapes.size)

        // Check moved Ballpoint stroke: type=PENCIL, color=#FF808080, shifted by (+900, +10), width ~ 4.133858 * 25.4 / 320 * scale
        val moved = page.shapes[0]
        assertEquals(ShapeFactory.SHAPE_PENCIL_SCRIBBLE, moved.shapeType)
        assertEquals(0xFF808080.toInt(), moved.strokeColor)
        assertEquals((4.133858f * 25.4f / 320f) * scale, moved.strokeWidth, 0.005f)
        assertEquals((200f + 900f) * scale, moved.touchPointList.get(0).x, 0.05f)
        assertEquals((1000f + 10f) * scale + dy, moved.touchPointList.get(0).y, 0.05f)

        // Check yellow highlighter: type=MARKER, color=#FFF0FF00, width ~ 80 * 25.4 / 320 * scale (~5.99mm)
        val yellow = page.shapes[1]
        assertEquals(ShapeFactory.SHAPE_MARKER_SCRIBBLE, yellow.shapeType)
        assertEquals(0xFFF0FF00.toInt(), yellow.strokeColor)
        assertEquals((80f * 25.4f / 320f) * scale, yellow.strokeWidth, 0.01f)

        // Check oval has 73 smooth closed points centered at (900 + 150, 1600 + 150) * scale
        val oval = page.shapes[2]
        assertEquals(73, oval.touchPointList.size())
    }

    @Test
    fun parsesRealBooxGo103SampleNoteArchiveWhenConfigured() {
        val samplePath = System.getenv("BOOX_SAMPLE_NOTE_PATH")?.trim().orEmpty()
        if (samplePath.isEmpty()) return
        val sample = File(samplePath)
        if (!sample.exists()) return

        val parsed = BooxNoteImporter.parseFromFile(sample, targetWidthPx = 1754, targetHeightPx = 2480)
        assertEquals(1, parsed.size)
        val nb = parsed[0]
        assertEquals("test", nb.title)
        assertEquals(PageTemplate.MEDIUM_GRID, nb.defaultTemplate)
        assertEquals(1, nb.pages.size)

        val page = nb.pages[0]
        assertEquals(1754, page.width)
        assertEquals(2480, page.height)
        assertEquals(1, page.images.size)
        assertEquals(79777, page.images[0].bytes.size)
        assertEquals("png", page.images[0].fileExtension)

        // Verify all 2 yellow highlighters preserved with exact #FFF0FF00 color and distinct widths (~6mm fat, ~1.5mm thin)
        val markers = page.shapes.filter { it.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE }
        assertEquals(2, markers.size)
        assertTrue(markers.all { it.strokeColor == 0xFFF0FF00.toInt() })
        assertTrue(markers[0].strokeWidth > 5.0f && markers[0].strokeWidth < 7.0f)
        assertTrue(markers[1].strokeWidth > 1.2f && markers[1].strokeWidth < 2.0f)

        // Verify gray colors (#FF808080 and #FFC0C0C0) preserved accurately
        assertTrue(page.shapes.any { it.strokeColor == 0xFF808080.toInt() })
        assertTrue(page.shapes.any { it.strokeColor == 0xFFC0C0C0.toInt() })

        // Verify the Lasso-moved scribble (>500 points) landed inside the RIGHT box (x > 950), not the left box
        val movedScribble = page.shapes.firstOrNull { it.touchPointList.size() > 500 }
        assertTrue("Expected Lasso-moved scribble stroke", movedScribble != null)
        val movedMinX = movedScribble!!.touchPointList.points.minOf { it.x }
        assertTrue("Moved scribble should sit in right box (minX=$movedMinX)", movedMinX > 950f)

        // Verify zero deleted strokes leaked into the interior of the top-left "delete inside" rectangle
        for (shape in page.shapes) {
            for (pt in shape.touchPointList.points) {
                val insideDeletedBox = pt.x in 210f..525f && pt.y in 155f..275f
                assertTrue("Leaked deleted point at (${pt.x}, ${pt.y})", !insideDeletedBox)
                assertTrue("x out of bounds: ${pt.x}", pt.x >= -1f && pt.x <= 1755f)
                assertTrue("y out of bounds: ${pt.y}", pt.y >= -1f && pt.y <= 2481f)
            }
        }
    }

    @Test
    fun skipsHeavyStashHistoryEntriesDuringStreamingImport() {
        assertTrue(!BooxNoteImporter.isRelevantArchiveEntry("abc/stash/archivedShape/1234/page#1.zip"))
        assertTrue(!BooxNoteImporter.isRelevantArchiveEntry("stash/shape/foo.zip"))
        assertTrue(!BooxNoteImporter.isRelevantArchiveEntry("abc/virtual/page/pb/123"))
        assertTrue(!BooxNoteImporter.isRelevantArchiveEntry("abc/extra/pb/extra"))
        assertTrue(!BooxNoteImporter.isRelevantArchiveEntry("abc/note/templateRes/grid.svg"))
        assertTrue(BooxNoteImporter.isRelevantArchiveEntry("note_tree"))
        assertTrue(BooxNoteImporter.isRelevantArchiveEntry("abc/note/pb/note_info"))
        assertTrue(BooxNoteImporter.isRelevantArchiveEntry("abc/shape/p1#g1#100.zip"))
        assertTrue(BooxNoteImporter.isRelevantArchiveEntry("abc/point/p1/p1#pts#points"))
        assertTrue(BooxNoteImporter.isRelevantArchiveEntry("abc/resource/data/img.png"))
        assertTrue(BooxNoteImporter.isRelevantArchiveEntry("abc/template/json/p1.template_json"))
        assertTrue(BooxNoteImporter.isRelevantArchiveEntry("abc/pageModel/pb/123"))
    }

    @Test
    fun streamsLargeMultiPageZipFileOnePageAtATimeViaSink() {
        val noteId = "55555555555555555555555555555555"
        val totalPages = 25
        val pageIds = (0 until totalPages).map { idx ->
            String.format("%032x", idx + 1)
        }
        val activePagesJson = """{"pageNameList":[${pageIds.joinToString(",") { "\"$it\"" }}]}"""
        val noteInfoPb = encodeNoteTree(
            noteId = noteId,
            name = "Large Signals Notebook",
            activePagesJson = activePagesJson,
            canvasW = 1860f,
            canvasH = 2480f,
        )

        val tmpZip = File.createTempFile("boox_stream_test_", ".note")
        try {
            tmpZip.outputStream().use { fos ->
                ZipOutputStream(fos).use { zos ->
                    putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                    // Include heavy stash/ junk entry that ZipFileArchiveSource must skip entirely
                    putEntry(zos, "$noteId/stash/archivedShape/junk/deleted.zip", ByteArray(4096) { 7 })
                    for ((idx, pageId) in pageIds.withIndex()) {
                        val pointsId = String.format("00000000-0000-0000-0000-%012x", idx + 100)
                        val strokeId = String.format("11111111-1111-1111-1111-%012x", idx + 100)
                        val shapePb = encodeShapeContainer(
                            strokeUuid = strokeId,
                            colorArgb = 0xFF000000L,
                            strokeWidth = 0.6f,
                            penType = 2L,
                            pointsUuid = pointsId,
                        )
                        val ptsBin = encodePointsFile(
                            pageId = pageId,
                            pointsId = pointsId,
                            strokeId = strokeId,
                            points = listOf(
                                Triple(100f + idx * 10f, 200f + idx * 5f, 2048),
                                Triple(400f + idx * 10f, 500f + idx * 5f, 3072),
                            ),
                        )
                        putEntry(zos, "$noteId/shape/$pageId#group1#1000.zip", zipSingleEntry("shapes.pb", shapePb))
                        putEntry(zos, "$noteId/point/$pageId/$pageId#$pointsId#points", ptsBin)
                    }
                }
            }

            val receivedPageIndices = mutableListOf<Int>()
            val receivedFirstPointX = mutableListOf<Float>()
            var startedCount = 0
            var completedCount = 0
            var observedHeader: BooxNoteImporter.BooxNotebookHeader? = null

            BooxNoteImporter.streamFromFile(
                file = tmpZip,
                fallbackTitle = "Fallback",
                targetWidthPx = 1754,
                targetHeightPx = 2480,
                sink = object : BooxNoteImporter.BooxImportSink {
                    override fun onNotebookStart(header: BooxNoteImporter.BooxNotebookHeader) {
                        startedCount++
                        observedHeader = header
                    }

                    override fun onPageParsed(
                        pageIndex: Int,
                        totalPages: Int,
                        page: BooxNoteImporter.ParsedBooxPage,
                    ) {
                        assertEquals(25, totalPages)
                        assertEquals(1754, page.width)
                        assertEquals(2480, page.height)
                        assertEquals(1, page.shapes.size)
                        receivedPageIndices += pageIndex
                        receivedFirstPointX += page.shapes[0].touchPointList.get(0).x
                    }

                    override fun onNotebookComplete(header: BooxNoteImporter.BooxNotebookHeader) {
                        completedCount++
                    }
                },
            )

            assertEquals(1, startedCount)
            assertEquals(1, completedCount)
            assertEquals("Large Signals Notebook", observedHeader?.title)
            assertEquals(totalPages, observedHeader?.totalPages)
            assertEquals((0 until totalPages).toList(), receivedPageIndices)

            // Verify streamed output matches parseFromFile() identically on every single page
            val direct = BooxNoteImporter.parseFromFile(tmpZip, targetWidthPx = 1754, targetHeightPx = 2480)
            assertEquals(1, direct.size)
            assertEquals(totalPages, direct[0].pages.size)
            val expectedScale = 1754f / 1860f
            for (idx in 0 until totalPages) {
                val expectedX = (100f + idx * 10f) * expectedScale
                assertEquals(expectedX, receivedFirstPointX[idx], 0.05f)
                assertEquals(
                    direct[0].pages[idx].shapes[0].touchPointList.get(0).x,
                    receivedFirstPointX[idx],
                    0.001f,
                )
            }
        } finally {
            tmpZip.delete()
        }
    }

    @Test
    fun skipsAncestorFolderEntriesInsideSingleNoteInfoWithoutDuplicatingPages() {
        val noteId = "c2c97c091cdd401dbf356d4e5408cb41"
        val folderCourse = "5d630451-0767-4611-bb87-0083db2a76f3"
        val folderSemester = "f038d7ea-1689-487a-91f5-f1c0474a9832"
        val folderYear = "0d98e565-f3c3-41ca-9895-f7872da0753f"
        val folderRoot = "983c31b7-9625-4fa5-b989-a991029c81cf"
        val pageIds = listOf(
            "10000000000000000000000000000001",
            "10000000000000000000000000000002",
            "10000000000000000000000000000003",
        )

        // Exact Boox 4.0 / 4.3 single-note `note_info`: 1 real notebook (f8=1) + 4 ancestor folders (f4 parent chain, empty pageNameList)
        val noteMeta = ByteArrayOutputStream().apply {
            writeProtoString(this, 1, noteId)
            writeProtoVarint(this, 2, 1742143111590L)
            writeProtoString(this, 4, folderCourse)
            writeProtoString(this, 6, "Calculus 2 Lectures")
            writeProtoVarint(this, 8, 1L)
            writeProtoString(this, 20, """{"pageNameList":[${pageIds.joinToString(",") { "\"$it\"" }}]}""")
        }.toByteArray()

        fun encodeFolderMeta(id: String, parentId: String, name: String): ByteArray {
            return ByteArrayOutputStream().apply {
                writeProtoString(this, 1, id)
                writeProtoVarint(this, 2, 1742133899202L)
                if (parentId.isNotEmpty()) writeProtoString(this, 4, parentId)
                writeProtoString(this, 6, name)
                writeProtoString(this, 20, """{"pageNameList":[]}""")
            }.toByteArray()
        }

        val noteInfoPb = ByteArrayOutputStream().apply {
            writeProtoBytes(this, 1, noteMeta)
            writeProtoBytes(this, 1, encodeFolderMeta(folderCourse, folderSemester, "Calculus 2"))
            writeProtoBytes(this, 1, encodeFolderMeta(folderSemester, folderYear, "Semester B"))
            writeProtoBytes(this, 1, encodeFolderMeta(folderYear, folderRoot, "Year 1"))
            writeProtoBytes(this, 1, encodeFolderMeta(folderRoot, "", "School"))
        }.toByteArray()

        val tmpZip = File.createTempFile("boox_single_with_folders_", ".note")
        try {
            tmpZip.outputStream().use { fos ->
                ZipOutputStream(fos).use { zos ->
                    putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                    for ((idx, pid) in pageIds.withIndex()) {
                        val ptsId = String.format("00000000-0000-0000-0000-%012x", idx + 1)
                        val strokeId = String.format("22222222-2222-2222-2222-%012x", idx + 1)
                        val shapePb = encodeShapeContainer(strokeId, 0xFF000000L, 4.0f, 2L, ptsId)
                        val ptsBin = encodePointsFile(pid, ptsId, strokeId, listOf(Triple(100f, 200f, 2048), Triple(300f, 400f, 2048)))
                        putEntry(zos, "$noteId/shape/$pid#g1#1000.zip", zipSingleEntry("shapes.pb", shapePb))
                        putEntry(zos, "$noteId/point/$pid/$pid#$ptsId#points", ptsBin)
                    }
                }
            }

            val parsed = BooxNoteImporter.parseFromFile(tmpZip, targetWidthPx = 1754, targetHeightPx = 2480)
            assertEquals(1, parsed.size)
            assertEquals("Calculus 2 Lectures", parsed[0].title)
            assertEquals("Calculus 2", parsed[0].folderName)
            assertEquals(
                listOf("School", "Year 1", "Semester B", "Calculus 2"),
                parsed[0].folderPath,
            )
            assertEquals(3, parsed[0].pages.size)
            assertTrue(parsed[0].pages.all { it.shapes.size == 1 })
        } finally {
            tmpZip.delete()
        }
    }

    @Test
    fun handlesBoox40PixelWidthsWithoutDpiAndMaps5mmGridToMediumGrid() {
        assertEquals(PageTemplate.MEDIUM_GRID, BooxNoteImporter.mapTemplateHint("com.onyx.android.note:drawable/new_scribble_back_ground_grid_5_5"))
        assertEquals(PageTemplate.MEDIUM_GRID, BooxNoteImporter.mapTemplateHint("Small Grid 1"))
        assertEquals(PageTemplate.SMALL_GRID, BooxNoteImporter.mapTemplateHint("grid_4_4"))
        assertEquals(PageTemplate.GRID, BooxNoteImporter.mapTemplateHint("grid_8_8"))

        val noteId = "77777777777777777777777777777777"
        val pageId = "88888888888888888888888888888888"
        val pointsId = "99999999-9999-9999-9999-999999999999"
        val lineUuid = "aaaa0000-0000-0000-0000-000000000099"

        // Boox 4.0 extraJson omits `dpi` while storing physical pixel widths at 320 DPI
        val boox40Extra = """{"displayScale":0.9435484,"maxPressure":4095.0,"source":0}"""
        val lineFc = """{"features":[{"geometry":{"coordinates":[[0.0,0.0],[100.0,0.0]],"type":"LineString"},"properties":{"strokeAttr":{"color":-16777216,"enableColor":true,"width":0.91}}}]}"""
        val shapeContainer = ByteArrayOutputStream().apply {
            writeProtoBytes(
                this,
                1,
                encodeRichShape(
                    uuid = lineUuid,
                    colorArgb = 0xFF000000L,
                    width = 0.91f,
                    penType = 40L,
                    pointsUuid = pointsId,
                    extraJson = boox40Extra,
                    matrixJson = """{"values":[4.5,0.0,100.0,0.0,4.5,200.0,0.0,0.0,1.0]}""",
                    shapeDataJson = """{"featureCollection":"${lineFc.replace("\"", "\\\"")}"}""",
                ),
            )
        }.toByteArray()

        val noteInfoPb = encodeNoteTree(
            noteId = noteId,
            name = "Boox 4.0 Width Check",
            activePagesJson = """{"pageNameList":["$pageId"]}""",
            canvasW = 1860f,
            canvasH = 2480f,
        )
        val archive = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                putEntry(zos, "$noteId/shape/$pageId#g1#1000.zip", zipSingleEntry("shapes.pb", shapeContainer))
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(archive, "Fallback", targetWidthPx = 1754, targetHeightPx = 2480)
        assertEquals(1, parsed.size)
        val line = parsed[0].pages[0].shapes[0]
        val expectedMm = (0.91f * 4.5f) * (25.4f / 320f) * (1754f / 1860f)
        assertEquals(expectedMm, line.strokeWidth, 0.01f)
    }

    @Test
    fun streamsRealBoox40LargeArchiveWhenConfigured() {
        val samplePath = System.getenv("BOOX_LARGE_NOTE_PATH")?.trim().orEmpty()
        if (samplePath.isEmpty()) return
        val sample = File(samplePath)
        if (!sample.exists()) return

        var notebookCount = 0
        var pagesParsed = 0
        var totalShapes = 0
        var maxStrokeWidthMm = 0f
        var headerSeen: BooxNoteImporter.BooxNotebookHeader? = null

        val t0 = System.currentTimeMillis()
        BooxNoteImporter.streamFromFile(
            file = sample,
            fallbackTitle = sample.nameWithoutExtension,
            targetWidthPx = 1754,
            targetHeightPx = 2480,
            sink = object : BooxNoteImporter.BooxImportSink {
                override fun onNotebookStart(header: BooxNoteImporter.BooxNotebookHeader) {
                    notebookCount++
                    headerSeen = header
                }

                override fun onPageParsed(
                    pageIndex: Int,
                    totalPages: Int,
                    page: BooxNoteImporter.ParsedBooxPage,
                ) {
                    pagesParsed++
                    totalShapes += page.shapes.size
                    assertEquals(1754, page.width)
                    assertEquals(2480, page.height)
                    for (s in page.shapes) {
                        if (s.strokeWidth > maxStrokeWidthMm) maxStrokeWidthMm = s.strokeWidth
                    }
                }

                override fun onNotebookComplete(header: BooxNoteImporter.BooxNotebookHeader) = Unit
            },
        )
        val elapsedMs = System.currentTimeMillis() - t0
        println("BOOX_40_LARGE_STREAM: notebooks=$notebookCount pages=$pagesParsed shapes=$totalShapes maxW=$maxStrokeWidthMm path=${headerSeen?.folderPath} tpl=${headerSeen?.defaultTemplate} ms=$elapsedMs")

        assertEquals(1, notebookCount)
        assertEquals(128, pagesParsed)
        assertEquals(4, headerSeen?.folderPath?.size)
        assertEquals("School", headerSeen?.folderPath?.firstOrNull())
        assertEquals(PageTemplate.MEDIUM_GRID, headerSeen?.defaultTemplate)
        assertTrue("Expected >70k active shapes, got $totalShapes", totalShapes > 70_000)
        assertTrue("Unexpected giant stroke width: $maxStrokeWidthMm", maxStrokeWidthMm < 10f)
    }

    private fun putEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
    }

    private fun zipSingleEntry(name: String, data: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos -> putEntry(zos, name, data) }
        return baos.toByteArray()
    }

    private fun encodePointsFile(
        pageId: String,
        pointsId: String,
        strokeId: String,
        points: List<Triple<Float, Float, Int>>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(76).order(ByteOrder.BIG_ENDIAN)
        header.putInt(1) // version
        header.put(padded36(pageId))
        header.put(padded36(pointsId))
        out.write(header.array())

        val strokeStartAddr = out.size() // 76
        for ((idx, pt) in points.withIndex()) {
            val rec = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            rec.putInt(idx * 10)
            rec.putFloat(pt.first)
            rec.putFloat(pt.second)
            rec.put(5.toByte())
            rec.put((-3).toByte())
            rec.putShort(pt.third.toShort())
            out.write(rec.array())
        }

        val tableStart = out.size()
        val entry = ByteBuffer.allocate(44).order(ByteOrder.BIG_ENDIAN)
        entry.put(padded36(strokeId))
        entry.putInt(strokeStartAddr)
        entry.putInt((points.size shl 4) or 1)
        out.write(entry.array())

        val footer = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
        footer.putInt(tableStart)
        out.write(footer.array())
        return out.toByteArray()
    }

    private fun padded36(s: String): ByteArray {
        val raw = s.toByteArray(StandardCharsets.UTF_8)
        val arr = ByteArray(36) { ' '.code.toByte() }
        System.arraycopy(raw, 0, arr, 0, minOf(raw.size, 36))
        return arr
    }

    private fun encodeNoteTree(
        noteId: String,
        name: String,
        activePagesJson: String,
        canvasW: Float,
        canvasH: Float,
    ): ByteArray {
        val meta = ByteArrayOutputStream()
        writeProtoString(meta, 1, noteId)
        writeProtoString(meta, 6, name)
        writeProtoString(meta, 20, activePagesJson)
        writeProtoFloat(meta, 22, canvasW)
        writeProtoFloat(meta, 23, canvasH)

        val tree = ByteArrayOutputStream()
        writeProtoBytes(tree, 1, meta.toByteArray())
        return tree.toByteArray()
    }

    private fun encodeShapeContainer(
        strokeUuid: String,
        colorArgb: Long,
        strokeWidth: Float,
        penType: Long,
        pointsUuid: String,
    ): ByteArray {
        val s = ByteArrayOutputStream()
        writeProtoString(s, 1, strokeUuid)
        writeProtoVarint(s, 4, colorArgb)
        writeProtoFloat(s, 5, strokeWidth)
        writeProtoVarint(s, 12, penType)
        writeProtoString(s, 16, pointsUuid)

        val c = ByteArrayOutputStream()
        writeProtoBytes(c, 1, s.toByteArray())
        return c.toByteArray()
    }

    private fun encodeMultiStrokePointsFile(
        pageId: String,
        pointsId: String,
        strokes: List<Pair<String, List<Triple<Float, Float, Int>>>>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(76).order(ByteOrder.BIG_ENDIAN)
        header.putInt(1)
        header.put(padded36(pageId))
        header.put(padded36(pointsId))
        out.write(header.array())

        val tableEntries = mutableListOf<Triple<String, Int, Int>>()
        for ((strokeId, pts) in strokes) {
            val startAddr = out.size()
            for ((idx, pt) in pts.withIndex()) {
                val rec = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                rec.putInt(idx * 10)
                rec.putFloat(pt.first)
                rec.putFloat(pt.second)
                rec.put(0.toByte())
                rec.put(0.toByte())
                rec.putShort(pt.third.toShort())
                out.write(rec.array())
            }
            tableEntries += Triple(strokeId, startAddr, pts.size)
        }

        val tableStart = out.size()
        for ((strokeId, startAddr, cnt) in tableEntries) {
            val entry = ByteBuffer.allocate(44).order(ByteOrder.BIG_ENDIAN)
            entry.put(padded36(strokeId))
            entry.putInt(startAddr)
            entry.putInt((cnt shl 4) or 4)
            out.write(entry.array())
        }

        val footer = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
        footer.putInt(tableStart)
        out.write(footer.array())
        return out.toByteArray()
    }

    private fun encodeRichShape(
        uuid: String,
        colorArgb: Long,
        width: Float,
        penType: Long,
        pointsUuid: String,
        boundingRectJson: String? = null,
        matrixJson: String? = null,
        extraJson: String? = null,
        resourceJson: String? = null,
        status: Long = 0L,
        shapeDataJson: String? = null,
    ): ByteArray {
        val s = ByteArrayOutputStream()
        writeProtoString(s, 1, uuid)
        writeProtoVarint(s, 4, colorArgb)
        writeProtoFloat(s, 5, width)
        if (boundingRectJson != null) writeProtoString(s, 7, boundingRectJson)
        if (matrixJson != null) writeProtoString(s, 8, matrixJson)
        if (extraJson != null) writeProtoString(s, 11, extraJson)
        writeProtoVarint(s, 12, penType)
        if (resourceJson != null) writeProtoString(s, 14, resourceJson)
        if (status != 0L) writeProtoVarint(s, 15, status)
        writeProtoString(s, 16, pointsUuid)
        if (shapeDataJson != null) writeProtoString(s, 20, shapeDataJson)
        return s.toByteArray()
    }

    private fun writeProtoString(out: ByteArrayOutputStream, field: Int, value: String) {
        writeProtoBytes(out, field, value.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeProtoBytes(out: ByteArrayOutputStream, field: Int, bytes: ByteArray) {
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, bytes.size.toLong())
        out.write(bytes)
    }

    private fun writeProtoVarint(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeVarint(out, ((field shl 3) or 0).toLong())
        writeVarint(out, value)
    }

    private fun writeProtoFloat(out: ByteArrayOutputStream, field: Int, value: Float) {
        writeVarint(out, ((field shl 3) or 5).toLong())
        val bits = java.lang.Float.floatToRawIntBits(value)
        out.write(bits and 0xFF)
        out.write((bits ushr 8) and 0xFF)
        out.write((bits ushr 16) and 0xFF)
        out.write((bits ushr 24) and 0xFF)
    }

    private fun writeVarint(out: ByteArrayOutputStream, v: Long) {
        var x = v
        while ((x and 0x7FL.inv()) != 0L) {
            out.write(((x.toInt() and 0x7F) or 0x80))
            x = x ushr 7
        }
        out.write(x.toInt() and 0x7F)
    }
}
