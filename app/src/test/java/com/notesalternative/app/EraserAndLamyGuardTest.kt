package com.notesalternative.app

import com.notesalternative.app.model.LamyEraserBounceGuard
import com.notesalternative.app.pen.erase.bean.EraseBean
import com.notesalternative.app.pen.erase.util.ShapeSplitter
import com.notesalternative.app.pen.shape.NormalPencilShape
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EraserAndLamyGuardTest {

    @Test
    fun singlePointDotShapeIsHitTestedAndErasedCleanly() {
        val dotList = TouchPointList()
        dotList.add(TouchPoint(320f, 440f, 0.5f, 1.0f, 1000L))
        val dotShape = NormalPencilShape()
        dotShape.setTouchPointList(dotList)
        dotShape.setStrokeWidth(0.5f)

        // Direct hit and near-radius hit must both return true (never an un-erasable dot!)
        assertTrue(dotShape.hitTest(320f, 440f, 24f))
        assertTrue(dotShape.hitTest(338f, 445f, 24f))
        assertFalse(dotShape.hitTest(420f, 440f, 24f))

        // Stroke eraser hitTestPoints must hit the 1-point dot
        val eraseTrack = TouchPointList()
        eraseTrack.add(TouchPoint(300f, 440f, 0.5f, 1f, 2000L))
        eraseTrack.add(TouchPoint(325f, 442f, 0.5f, 1f, 2010L))
        assertTrue(dotShape.hitTestPoints(eraseTrack, 24f))

        // Partial eraser ShapeSplitter must erase the 1-point dot completely
        val bean = EraseBean()
            .setErasePoints(listOf(TouchPoint(325f, 442f, 0.5f, 1f, 2010L)))
            .setEraseRadius(24f)
        val split = ShapeSplitter.split(dotShape, bean)
        assertTrue(split.isShapeErased)
        assertTrue(split.splitShapes.isEmpty())
    }

    @Test
    fun lamyBounceGuardHandlesPartialPressSlipAndNormalWriting() {
        val guard = LamyEraserBounceGuard()

        // 1. Normal writing without button -> ALLOWED
        assertEquals(LamyEraserBounceGuard.RawDrawStartAction.ALLOW_DRAW, guard.classifyRawDrawStart(1000L))
        guard.onDrawStarted(1000L)
        assertFalse(guard.shouldDiscardDrawOnCommit(1400L, maxSpanPx = 120f))

        // 2. Partial press where side button is already depressed -> routed straight to ERASE
        guard.onSideButtonObserved(pressed = true, nowMs = 2000L)
        assertEquals(LamyEraserBounceGuard.RawDrawStartAction.ROUTE_TO_ERASE, guard.classifyRawDrawStart(2010L))

        // 3. Thumb slips off LAMY button mid-erase (< 200ms after shortcut erase ended) -> SUPPRESSED
        guard.onSideButtonObserved(pressed = false, nowMs = 2400L)
        guard.onShortcutEraseEnded(nowMs = 2400L)
        assertEquals(LamyEraserBounceGuard.RawDrawStartAction.SUPPRESS_BOUNCE, guard.classifyRawDrawStart(2520L))

        // 4. After > 200ms pause, normal writing works immediately at 0ms latency
        assertEquals(LamyEraserBounceGuard.RawDrawStartAction.ALLOW_DRAW, guard.classifyRawDrawStart(2650L))

        // 5. User touches glass first and presses LAMY button 40ms later -> tiny pre-button dot/stub discarded
        guard.onDrawStarted(3000L)
        guard.onSideButtonObserved(pressed = true, nowMs = 3040L)
        assertTrue(guard.shouldDiscardDrawOnCommit(3060L, maxSpanPx = 6f))
    }
}
