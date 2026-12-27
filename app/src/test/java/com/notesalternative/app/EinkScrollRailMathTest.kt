package com.notesalternative.app

import com.notesalternative.app.model.EinkScrollRailMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EinkScrollRailMathTest {

    @Test
    fun computeThumbGeometry_hidesWhenContentFitsInViewport() {
        assertNull(
            EinkScrollRailMath.computeThumbGeometry(
                trackTop = 10f,
                trackBottom = 410f,
                viewportHeight = 600,
                contentHeight = 600,
                scrollY = 0,
                minThumbHeight = 40f,
            ),
        )
        assertNull(
            EinkScrollRailMath.computeThumbGeometry(
                trackTop = 10f,
                trackBottom = 410f,
                viewportHeight = 600,
                contentHeight = 604,
                scrollY = 0,
                minThumbHeight = 40f,
            ),
        )
    }

    @Test
    fun computeThumbGeometry_tracksTopMiddleAndBottomAccurately() {
        // viewport = 500, content = 1000 -> 50% visible -> thumbH = 200 on a 400px track [10..410]
        val top = EinkScrollRailMath.computeThumbGeometry(10f, 410f, 500, 1000, 0, 40f)
        assertNotNull(top)
        assertEquals(10f, top!!.top, 0.01f)
        assertEquals(210f, top.bottom, 0.01f)
        assertEquals(0f, top.progress, 0.001f)

        val mid = EinkScrollRailMath.computeThumbGeometry(10f, 410f, 500, 1000, 250, 40f)
        assertNotNull(mid)
        assertEquals(110f, mid!!.top, 0.01f)
        assertEquals(310f, mid.bottom, 0.01f)
        assertEquals(0.5f, mid.progress, 0.001f)

        val bottom = EinkScrollRailMath.computeThumbGeometry(10f, 410f, 500, 1000, 500, 40f)
        assertNotNull(bottom)
        assertEquals(210f, bottom!!.top, 0.01f)
        assertEquals(410f, bottom.bottom, 0.01f)
        assertEquals(1f, bottom.progress, 0.001f)
    }

    @Test
    fun computeThumbGeometry_respectsMinThumbHeightOnLongLists() {
        val g = EinkScrollRailMath.computeThumbGeometry(
            trackTop = 0f,
            trackBottom = 300f,
            viewportHeight = 200,
            contentHeight = 10000,
            scrollY = 4900,
            minThumbHeight = 48f,
        )
        assertNotNull(g)
        assertEquals(48f, g!!.height, 0.01f)
        assertEquals(0.5f, g.progress, 0.001f)
    }

    @Test
    fun touchYToScrollY_mapsTrackEdgesAndCenterCleanly() {
        // track [10..410], thumbH = 100 -> travel = 300, maxScroll = 600
        assertEquals(0, EinkScrollRailMath.touchYToScrollY(0f, 10f, 410f, 100f, 400, 1000))
        assertEquals(0, EinkScrollRailMath.touchYToScrollY(60f, 10f, 410f, 100f, 400, 1000))
        assertEquals(300, EinkScrollRailMath.touchYToScrollY(210f, 10f, 410f, 100f, 400, 1000))
        assertEquals(600, EinkScrollRailMath.touchYToScrollY(360f, 10f, 410f, 100f, 400, 1000))
        assertEquals(600, EinkScrollRailMath.touchYToScrollY(999f, 10f, 410f, 100f, 400, 1000))
    }
}
