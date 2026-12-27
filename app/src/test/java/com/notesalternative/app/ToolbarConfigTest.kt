package com.notesalternative.app

import com.notesalternative.app.model.ToolbarConfig
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.data.ShapeTexture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarConfigTest {

    @Test
    fun supportsMultiplePensOfSameTypeWithIndependentSettingsAndRoundTrips() {
        val base = ToolbarConfig.defaultConfig()
        assertEquals(4, base.penSlots.size)

        // Add a second Fountain pen with different width & color
        val (withExtra, secondFountain) = base.addPenSlot(
            shapeType = ShapeFactory.SHAPE_BRUSH_SCRIBBLE,
            widthMm = 1.2f,
            color = ToolbarConfig.COLOR_BLUE,
        )
        assertEquals(5, withExtra.penSlots.size)

        // Update only the second Fountain pen; first Fountain pen stays 0.5mm Black
        val updated = withExtra.updatePenSlot(
            slotId = secondFountain.id,
            shapeType = ShapeFactory.SHAPE_BRUSH_SCRIBBLE,
            widthMm = 1.5f,
            color = ToolbarConfig.COLOR_RED,
            texture = ToolbarConfig.DEFAULT_TEXTURE,
        ).copy(showPalmLock = false, showRefresh = false)

        val serialized = updated.serialize()
        val restored = ToolbarConfig.deserialize(serialized)

        assertEquals(5, restored.penSlots.size)
        val fountains = restored.penSlots.filter { it.shapeType == ShapeFactory.SHAPE_BRUSH_SCRIBBLE }
        assertEquals(2, fountains.size)
        assertEquals(0.5f, fountains[0].widthMm, 0.01f)
        assertEquals(ToolbarConfig.COLOR_BLACK, fountains[0].color)
        assertEquals(1.5f, fountains[1].widthMm, 0.01f)
        assertEquals(ToolbarConfig.COLOR_RED, fountains[1].color)
        assertFalse(restored.showPalmLock)
        assertFalse(restored.showRefresh)
        assertTrue(restored.showLasso)
    }

    @Test
    fun preservesAtLeastOnePenSlotWhenRemovingAndSupportsReordering() {
        var cfg = ToolbarConfig.defaultConfig()
        val firstId = cfg.penSlots[0].id
        val secondId = cfg.penSlots[1].id

        cfg = cfg.movePenSlot(secondId, -1)
        assertEquals(secondId, cfg.penSlots[0].id)
        assertEquals(firstId, cfg.penSlots[1].id)

        val dupResult = cfg.duplicatePenSlot(secondId)
        assertNotNull(dupResult)
        cfg = dupResult!!.first
        assertEquals(5, cfg.penSlots.size)

        // Remove all slots except 1 -> minimum 1 must always remain
        for (slot in cfg.penSlots.toList()) {
            cfg = cfg.removePenSlot(slot.id)
        }
        assertEquals(1, cfg.penSlots.size)
        assertEquals("0.35", ToolbarConfig.formatWidthBadge(0.35f))
        assertEquals("0.5", ToolbarConfig.formatWidthBadge(0.5f))
        assertEquals("1", ToolbarConfig.formatWidthBadge(1.0f))
    }

    @Test
    fun preservesDashedPenSlotAcrossSerializationAndSummary() {
        val dashedTex = ShapeTexture.withDashed(ToolbarConfig.DEFAULT_TEXTURE, true)
        val (cfg, slot) = ToolbarConfig.defaultConfig().addPenSlot(
            shapeType = ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
            widthMm = 0.5f,
            color = ToolbarConfig.COLOR_BLACK,
            texture = dashedTex,
        )
        assertTrue(ToolbarConfig.slotSummary(slot).contains("Dashed"))

        val restored = ToolbarConfig.deserialize(cfg.serialize())
        val restoredSlot = restored.findSlot(slot.id)
        assertTrue(ShapeTexture.isDashed(restoredSlot.texture))
        assertFalse(ShapeTexture.isDashed(restored.penSlots.first().texture))
    }

    @Test
    fun reordersPenSlotsViaDragAndDropIndicesSafely() {
        val base = ToolbarConfig.defaultConfig()
        val ids = base.penSlots.map { it.id }
        assertEquals(4, ids.size)

        // Drag slot 0 down to index 2
        val movedDown = base.reorderPenSlots(0, 2)
        assertEquals(listOf(ids[1], ids[2], ids[0], ids[3]), movedDown.penSlots.map { it.id })

        // Drag slot 3 up to index 1
        val movedUp = movedDown.reorderPenSlots(3, 1)
        assertEquals(listOf(ids[1], ids[3], ids[2], ids[0]), movedUp.penSlots.map { it.id })

        // Same index or out-of-bounds indices are safe no-ops
        assertEquals(movedUp, movedUp.reorderPenSlots(1, 1))
        assertEquals(movedUp, movedUp.reorderPenSlots(-1, 2))
        assertEquals(movedUp, movedUp.reorderPenSlots(0, 99))
    }
}
