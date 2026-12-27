package com.notesalternative.app

import com.notesalternative.app.model.SideButtonAction
import com.notesalternative.app.model.SideButtonDoubleClickDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SideButtonDoubleClickDetectorTest {

    @Test
    fun detectsCleanHoverDoubleClick() {
        val d = SideButtonDoubleClickDetector()
        assertFalse(d.onButtonStateObserved(true, 1000L))
        assertFalse(d.onButtonStateObserved(false, 1090L)) // Click 1 (90ms)
        assertFalse(d.onButtonStateObserved(true, 1210L))
        assertTrue(d.onButtonStateObserved(false, 1300L))  // Click 2 (90ms, gap 210ms) -> FIRE!
    }

    @Test
    fun ignoresSingleClickAndSlowSecondClick() {
        val d = SideButtonDoubleClickDetector()
        assertFalse(d.onButtonStateObserved(true, 1000L))
        assertFalse(d.onButtonStateObserved(false, 1080L))
        // Second click arrives 800ms later (> 520ms window) -> treated as new first click
        assertFalse(d.onButtonStateObserved(true, 1800L))
        assertFalse(d.onButtonStateObserved(false, 1880L))
    }

    @Test
    fun ignoresLongHoldForEraser() {
        val d = SideButtonDoubleClickDetector()
        assertFalse(d.onButtonStateObserved(true, 1000L))
        assertFalse(d.onButtonStateObserved(false, 1600L)) // 600ms hold -> ignored
        assertFalse(d.onButtonStateObserved(true, 1700L))
        assertFalse(d.onButtonStateObserved(false, 1780L)) // Only 1 short click -> no fire
    }

    @Test
    fun touchingGlassCancelsPendingClickDuringErase() {
        val d = SideButtonDoubleClickDetector()
        assertFalse(d.onButtonStateObserved(true, 1000L))
        assertFalse(d.onButtonStateObserved(false, 1080L)) // Click 1
        d.onPenTouchingGlass(true)                         // User touches glass to erase
        assertFalse(d.onButtonStateObserved(true, 1120L))
        assertFalse(d.onButtonStateObserved(false, 1200L))
        d.onPenTouchingGlass(false)
        assertFalse(d.onButtonStateObserved(true, 1250L))
        assertFalse(d.onButtonStateObserved(false, 1320L)) // Must be treated as fresh click 1
    }

    @Test
    fun cooldownPreventsTripleClickDoubleFire() {
        val d = SideButtonDoubleClickDetector()
        assertFalse(d.onButtonStateObserved(true, 1000L))
        assertFalse(d.onButtonStateObserved(false, 1070L))
        assertFalse(d.onButtonStateObserved(true, 1140L))
        assertTrue(d.onButtonStateObserved(false, 1210L))  // Fires once
        // Immediate 3rd click within cooldown does NOT re-trigger
        assertFalse(d.onButtonStateObserved(true, 1280L))
        assertFalse(d.onButtonStateObserved(false, 1350L))
    }

    @Test
    fun parsesActionIdsSafelyWithNoneFallback() {
        assertEquals(SideButtonAction.NONE, SideButtonAction.fromId(null))
        assertEquals(SideButtonAction.NONE, SideButtonAction.fromId("unknown"))
        assertEquals(SideButtonAction.NONE, SideButtonAction.fromId("none"))
        assertEquals(SideButtonAction.UNDO, SideButtonAction.fromId("undo"))
        assertEquals(SideButtonAction.SWITCH_PREV_PEN, SideButtonAction.fromId("switch_prev_pen"))
    }
}
