package com.notesalternative.app

import com.notesalternative.app.pen.data.StrokeColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokeColorTest {

    @Test
    fun yellowMarkerDarkensMonotonicallyAcrossAllFourDarknessLevels() {
        val yellow = StrokeColor.YELLOW.value
        assertEquals(0xFFFFEB3B.toInt(), yellow)

        fun grayOf(level: Int): Int {
            val c = StrokeColor.toEinkDisplayColor(yellow, true, level)
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            assertEquals(r, g)
            assertEquals(g, b)
            return r
        }

        val light = grayOf(StrokeColor.DARKNESS_LIGHT)
        val medium = grayOf(StrokeColor.DARKNESS_MEDIUM)
        val dark = grayOf(StrokeColor.DARKNESS_DARK)
        val extraDark = grayOf(StrokeColor.DARKNESS_EXTRA_DARK)

        assertTrue("Expected Light > Medium > Dark > ExtraDark, got $light,$medium,$dark,$extraDark", light > medium)
        assertTrue("Expected Medium > Dark, got $medium vs $dark", medium > dark)
        assertTrue("Expected Dark > ExtraDark, got $dark vs $extraDark", dark > extraDark)
        assertTrue("Expected default Dark yellow marker clearly readable in 105..125, got $dark", dark in 105..125)
        assertTrue("Expected Extra Dark yellow marker bold in 75..98, got $extraDark", extraDark in 75..98)

        // Default active level is Dark and non-marker normal pens keep exact RGB
        StrokeColor.setHighlighterDarknessLevel(StrokeColor.DARKNESS_DARK)
        assertEquals(dark, StrokeColor.toEinkDisplayColor(yellow, true) and 0xFF)
        assertEquals(yellow, StrokeColor.toEinkDisplayColor(yellow, false))
    }

    @Test
    fun whiteAndGrayscaleMarkersKeepExplicitShadeAcrossDarknessLevels() {
        for (level in StrokeColor.DARKNESS_LIGHT..StrokeColor.DARKNESS_EXTRA_DARK) {
            assertEquals(StrokeColor.WHITE.value, StrokeColor.toEinkDisplayColor(StrokeColor.WHITE.value, true, level))
            assertEquals(StrokeColor.BLACK.value, StrokeColor.toEinkDisplayColor(StrokeColor.BLACK.value, true, level))
            assertEquals(StrokeColor.DARK_GRAY.value, StrokeColor.toEinkDisplayColor(StrokeColor.DARK_GRAY.value, true, level))
            assertEquals(StrokeColor.MEDIUM_GRAY.value, StrokeColor.toEinkDisplayColor(StrokeColor.MEDIUM_GRAY.value, true, level))
            assertEquals(StrokeColor.LIGHT_GRAY.value, StrokeColor.toEinkDisplayColor(StrokeColor.LIGHT_GRAY.value, true, level))
        }
    }

    @Test
    fun paletteContainsEighteenColorsIncludingExactBooxTestNoteGrays() {
        assertEquals(18, StrokeColor.values().size)
        assertEquals(0xFF404040.toInt(), StrokeColor.DARK_GRAY.value)
        assertEquals(0xFF606060.toInt(), StrokeColor.CHARCOAL.value)
        assertEquals(0xFF808080.toInt(), StrokeColor.MEDIUM_GRAY.value)
        assertEquals(0xFFA0A0A0.toInt(), StrokeColor.SILVER_GRAY.value)
        assertEquals(0xFFC0C0C0.toInt(), StrokeColor.LIGHT_GRAY.value)
        assertEquals(StrokeColor.MEDIUM_GRAY, StrokeColor.find(0xFF808080.toInt()))
        assertEquals(StrokeColor.LIGHT_GRAY, StrokeColor.find(0xFFC0C0C0.toInt()))
        assertEquals("#FFFFEB3B", StrokeColor.formatHex(StrokeColor.YELLOW.value))
    }
}
