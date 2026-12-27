package com.notesalternative.app

import com.notesalternative.app.model.AutoShapeRecognizer
import com.notesalternative.app.model.ContinuousPageMapper
import com.notesalternative.app.model.NotebookScrollMode
import com.notesalternative.app.model.StudyTapeRenderer
import com.notesalternative.app.model.TemplateRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesAlternativeV09FeaturesTest {

    @Test
    fun gridLayoutIsCenteredWithCompleteClosedSquaresAndZeroRightOrBottomClipping() {
        val w = 1860
        val h = 2480
        val steps = floatArrayOf(w / 24f, w / 30f, w / 38f)
        for (step in steps) {
            val g = TemplateRenderer.computeGridLayout(w, h, step)
            assertTrue(g.cols >= 20)
            assertTrue(g.rows >= 28)
            // Exact integer-cell width & height -> no dangling half-squares!
            assertEquals(g.cols * g.step, g.right - g.left, 0.01f)
            assertEquals(g.rows * g.step, g.bottom - g.top, 0.01f)
            // Symmetrical margins inside bounds
            assertEquals(g.left, w - g.right, 0.05f)
            assertEquals(g.top, h - g.bottom, 0.05f)
            assertTrue(g.left > 0f && g.right < w)
            assertTrue(g.top > 0f && g.bottom < h)
        }
    }

    @Test
    fun interactiveAutoShapeSnapsLineHorizontalVerticalAndResizesShapes() {
        val baseLine = AutoShapeRecognizer.InteractiveShapeState(
            kind = AutoShapeRecognizer.RecognizedKind.LINE,
            anchorX = 100f,
            anchorY = 200f,
            endX = 300f,
            endY = 200f,
            rx = 0f,
            ry = 0f,
            baseRx = 0f,
            baseRy = 0f,
            initialTipDist = 200f,
            snapOrientation = AutoShapeRecognizer.SnapOrientation.HORIZONTAL,
            medianPressure = 0.5f,
            baseSize = 1f,
            baseTimestamp = 1000L,
        )

        // Slight tilt (~2.3 deg) snaps HORIZONTAL cleanly
        val snappedH = AutoShapeRecognizer.updateInteractiveTip(baseLine, 400f, 212f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.HORIZONTAL, snappedH.snapOrientation)
        assertEquals(200f, snappedH.endY, 0.001f)
        assertEquals(400f, snappedH.endX, 0.001f)

        // Near vertical (~88 deg) snaps VERTICAL cleanly
        val snappedV = AutoShapeRecognizer.updateInteractiveTip(baseLine, 108f, 520f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.VERTICAL, snappedV.snapOrientation)
        assertEquals(100f, snappedV.endX, 0.001f)
        assertEquals(520f, snappedV.endY, 0.001f)

        // Diagonal 45 deg stays free
        val diag = AutoShapeRecognizer.updateInteractiveTip(baseLine, 300f, 400f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.NONE, diag.snapOrientation)
        assertEquals(300f, diag.endX, 0.001f)
        assertEquals(400f, diag.endY, 0.001f)

        // Rectangle anchors opposite corner (400, 440) and lets user freely reshape width & height
        val baseBox = AutoShapeRecognizer.InteractiveShapeState(
            kind = AutoShapeRecognizer.RecognizedKind.RECTANGLE,
            anchorX = 500f,
            anchorY = 500f,
            endX = 600f,
            endY = 560f,
            rx = 100f,
            ry = 60f,
            baseRx = 100f,
            baseRy = 60f,
            initialTipDist = 116f,
            snapOrientation = AutoShapeRecognizer.SnapOrientation.NONE,
            medianPressure = 0.5f,
            baseSize = 1f,
            baseTimestamp = 1000L,
            fixedCornerX = 400f,
            fixedCornerY = 440f,
            grabOffsetX = 0f,
            grabOffsetY = 0f,
        )
        // Drag right only: width doubles (200 -> 400), height stays unchanged (120)
        val widened = AutoShapeRecognizer.updateInteractiveTip(baseBox, 800f, 560f)
        assertEquals(AutoShapeRecognizer.RecognizedKind.RECTANGLE, widened.kind)
        assertFalse(widened.isAspectSnapped)
        assertEquals(200f, widened.rx, 0.1f)
        assertEquals(60f, widened.ry, 0.1f)
        assertEquals(400f, widened.anchorX - widened.rx, 0.1f) // fixed left edge stays pinned!
        assertEquals(440f, widened.anchorY - widened.ry, 0.1f) // fixed top edge stays pinned!

        // Drag down to turn wide rectangle into tall narrow rectangle (width=100, height=300)
        val tall = AutoShapeRecognizer.updateInteractiveTip(baseBox, 500f, 740f)
        assertEquals(AutoShapeRecognizer.RecognizedKind.RECTANGLE, tall.kind)
        assertEquals(50f, tall.rx, 0.1f)
        assertEquals(150f, tall.ry, 0.1f)

        // Drag near 1:1 ratio (200x204 -> 2% diff <= 4.5%) softly snaps to perfect Square
        val squared = AutoShapeRecognizer.updateInteractiveTip(baseBox, 600f, 644f)
        assertEquals(AutoShapeRecognizer.RecognizedKind.SQUARE, squared.kind)
        assertTrue(squared.isAspectSnapped)
        assertEquals(squared.rx, squared.ry, 0.01f)

        // Drag across the opposite corner flips cleanly to the left/top without collapsing
        val flipped = AutoShapeRecognizer.updateInteractiveTip(baseBox, 200f, 340f)
        assertEquals(100f, flipped.rx, 0.1f)
        assertEquals(50f, flipped.ry, 0.1f)
        assertEquals(400f, flipped.anchorX + flipped.rx, 0.1f)

        // Circle keeps uniform radius scaling around center
        val baseCircle = AutoShapeRecognizer.InteractiveShapeState(
            kind = AutoShapeRecognizer.RecognizedKind.CIRCLE,
            anchorX = 500f,
            anchorY = 500f,
            endX = 600f,
            endY = 500f,
            rx = 100f,
            ry = 100f,
            baseRx = 100f,
            baseRy = 100f,
            initialTipDist = 100f,
            snapOrientation = AutoShapeRecognizer.SnapOrientation.NONE,
            medianPressure = 0.5f,
            baseSize = 1f,
            baseTimestamp = 1000L,
        )
        val biggerCircle = AutoShapeRecognizer.updateInteractiveTip(baseCircle, 700f, 500f)
        assertEquals(200f, biggerCircle.rx, 0.1f)
        assertEquals(200f, biggerCircle.ry, 0.1f)
    }

    @Test
    fun studyTapeExpandsThinHorizontalSwipeAndHitTestsCleanly() {
        val tape = StudyTapeRenderer.createFromSwipeBounds("page_1", 120f, 300f, 420f, 306f)
        assertFalse(tape.revealed)
        assertTrue(tape.height >= 44f)
        assertTrue(tape.width >= 300f)
        assertTrue(tape.containsPagePoint(250f, 303f))
        assertFalse(tape.containsPagePoint(250f, 420f))
    }

    @Test
    fun continuousA4PageMapperRoutesAndAutoAppendsCleanly() {
        assertEquals(NotebookScrollMode.PAGED, NotebookScrollMode.fromId("unknown"))
        assertEquals(NotebookScrollMode.CONTINUOUS, NotebookScrollMode.fromId("continuous"))

        val a4H = 2480
        assertEquals(0, ContinuousPageMapper.pageIndexForVirtualY(1200f, a4H, 4))
        assertEquals(1, ContinuousPageMapper.pageIndexForVirtualY(2500f, a4H, 4))
        assertEquals(3, ContinuousPageMapper.pageIndexForVirtualY(99999f, a4H, 4))

        val virtualY = ContinuousPageMapper.localToVirtualY(410f, 2, a4H)
        assertEquals(5370f, virtualY, 0.01f)
        assertEquals(410f, ContinuousPageMapper.virtualToLocalY(virtualY, 2, a4H), 0.01f)

        assertFalse(ContinuousPageMapper.shouldAutoAppendNextPage(2480f * 2.4f, a4H, 3))
        assertTrue(ContinuousPageMapper.shouldAutoAppendNextPage(2480f * 2.75f, a4H, 3))

        val winMid = ContinuousPageMapper.computeSlidingSnapshotWindow(5, 20, 1)
        assertEquals(4, winMid[0])
        assertEquals(6, winMid[1])

        val winStart = ContinuousPageMapper.computeSlidingSnapshotWindow(0, 20, 1)
        assertEquals(0, winStart[0])
        assertEquals(1, winStart[1])
    }

    @Test
    fun returningFromStudyTapeLassoOrEraserSwitchesToolBeforeOpeningSettingsPopup() {
        val dec = com.notesalternative.app.model.ToolbarConfig.Companion.ToolTapDecision.SWITCH_TOOL
        val open = com.notesalternative.app.model.ToolbarConfig.Companion.ToolTapDecision.OPEN_SETTINGS
        val debounce = com.notesalternative.app.model.ToolbarConfig.Companion.ToolTapDecision.IGNORE_DEBOUNCE

        // Returning from Study Tape to the previously active pen MUST switch first, NEVER open PenSettingPopup
        assertEquals(
            dec,
            com.notesalternative.app.model.ToolbarConfig.resolvePenSlotTap(
                tappedSlotId = "slot_fountain",
                activePenSlotId = "slot_fountain",
                wasInLasso = false,
                wasInStudyTape = true,
                wasErasing = false,
                elapsedSinceSwitchMs = 5_000L,
            ),
        )
        // Returning from Lasso to the previously active pen MUST switch first
        assertEquals(
            dec,
            com.notesalternative.app.model.ToolbarConfig.resolvePenSlotTap(
                tappedSlotId = "slot_fountain",
                activePenSlotId = "slot_fountain",
                wasInLasso = true,
                wasInStudyTape = false,
                wasErasing = false,
                elapsedSinceSwitchMs = 5_000L,
            ),
        )
        // Returning from Eraser to the previously active pen MUST switch first
        assertEquals(
            dec,
            com.notesalternative.app.model.ToolbarConfig.resolvePenSlotTap(
                tappedSlotId = "slot_fountain",
                activePenSlotId = "slot_fountain",
                wasInLasso = false,
                wasInStudyTape = false,
                wasErasing = true,
                elapsedSinceSwitchMs = 5_000L,
            ),
        )
        // Switching to a different pen slot always switches first
        assertEquals(
            dec,
            com.notesalternative.app.model.ToolbarConfig.resolvePenSlotTap(
                tappedSlotId = "slot_marker",
                activePenSlotId = "slot_fountain",
                wasInLasso = false,
                wasInStudyTape = false,
                wasErasing = false,
                elapsedSinceSwitchMs = 5_000L,
            ),
        )
        // Tapping the ALREADY active pen after debounce opens PenSettingPopup
        assertEquals(
            open,
            com.notesalternative.app.model.ToolbarConfig.resolvePenSlotTap(
                tappedSlotId = "slot_fountain",
                activePenSlotId = "slot_fountain",
                wasInLasso = false,
                wasInStudyTape = false,
                wasErasing = false,
                elapsedSinceSwitchMs = 500L,
            ),
        )
        // Tapping the already active pen too quickly after switch is debounced
        assertEquals(
            debounce,
            com.notesalternative.app.model.ToolbarConfig.resolvePenSlotTap(
                tappedSlotId = "slot_fountain",
                activePenSlotId = "slot_fountain",
                wasInLasso = false,
                wasInStudyTape = false,
                wasErasing = false,
                elapsedSinceSwitchMs = 120L,
            ),
        )
        // Returning from Study Tape or Lasso to Eraser (even when isErasing was previously true) MUST switch first
        assertEquals(
            dec,
            com.notesalternative.app.model.ToolbarConfig.resolveEraserTap(
                wasInLasso = false,
                wasInStudyTape = true,
                wasErasing = true,
                elapsedSinceSwitchMs = 5_000L,
            ),
        )
        assertEquals(
            dec,
            com.notesalternative.app.model.ToolbarConfig.resolveEraserTap(
                wasInLasso = true,
                wasInStudyTape = false,
                wasErasing = true,
                elapsedSinceSwitchMs = 5_000L,
            ),
        )
        // Tapping Eraser a second time while already erasing opens EraseSettingPopup
        assertEquals(
            open,
            com.notesalternative.app.model.ToolbarConfig.resolveEraserTap(
                wasInLasso = false,
                wasInStudyTape = false,
                wasErasing = true,
                elapsedSinceSwitchMs = 500L,
            ),
        )
    }

    @Test
    fun booxOptimizationGuideCoversAllFourTabsAndBackgroundUnlimited() {
        val sections = com.notesalternative.app.model.BooxOptimizationGuide.sections
        assertEquals(listOf("Refresh", "Color", "Display", "Others"), sections.map { it.tabName })
        val allItems = sections.flatMap { it.items }
        assertTrue(allItems.any { it.label == "Main Refresh Mode (E-Ink Center)" && it.recommendedValue == "HD (Normal)" && it.critical })
        assertTrue(allItems.any { it.label == "Stay active in the background" && it.recommendedValue == "Unlimited" && it.critical })
        assertTrue(allItems.any { it.label == "Switch to Speed Mode when dragging" && it.recommendedValue == "OFF" })
        assertTrue(allItems.any { it.label == "Full Refresh after Drag Page" && it.recommendedValue == "OFF" })
        assertTrue(allItems.any { it.label == "Full Refresh by Tap" && it.recommendedValue == "0 / Off" })
        assertTrue(allItems.any { it.label == "Animation Filter Time" && it.recommendedValue == "0 ms" })
        assertTrue(allItems.any { it.label == "Cover Color" && it.recommendedValue == "0" })
        assertTrue(allItems.any { it.label == "Background Color" && it.recommendedValue == "0" })
    }
}
