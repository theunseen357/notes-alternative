package com.notesalternative.app.model

import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.data.ShapeTexture
import java.util.Locale
import java.util.UUID

/**
 * Customizable Top Bar configuration:
 *  - Supports adding MULTIPLE pen slots of the SAME pen type with independent width, color & texture
 *    (e.g. Fountain 0.4mm Black + Fountain 1.2mm Blue + Marker 4mm Gray + Marker 6mm Red).
 *  - Supports removing, duplicating, and reordering pen slots (minimum 1 pen slot preserved).
 *  - Supports toggling optional Top Bar utility buttons.
 *  - Pure Kotlin serialization with zero Android framework dependencies for reliable JVM unit tests.
 */
data class PenSlot(
    val id: String,
    val shapeType: Int,
    val widthMm: Float,
    val color: Int = ToolbarConfig.COLOR_BLACK,
    val texture: Int = ToolbarConfig.DEFAULT_TEXTURE,
)

data class ToolbarConfig(
    val penSlots: List<PenSlot>,
    val showUndoRedo: Boolean = true,
    val showLasso: Boolean = true,
    val showImage: Boolean = true,
    val showSnip: Boolean = true,
    val showPalmLock: Boolean = true,
    val showRefresh: Boolean = true,
) {

    fun findSlot(slotId: String?): PenSlot {
        if (slotId != null) {
            penSlots.firstOrNull { it.id == slotId }?.let { return it }
        }
        return penSlots.firstOrNull() ?: defaultPenSlots().first()
    }

    fun addPenSlot(
        shapeType: Int,
        widthMm: Float = defaultWidthForType(shapeType),
        color: Int = defaultColorForType(shapeType),
        texture: Int = DEFAULT_TEXTURE,
    ): Pair<ToolbarConfig, PenSlot> {
        val created = PenSlot(
            id = "pen_${UUID.randomUUID().toString().substring(0, 8)}",
            shapeType = shapeType,
            widthMm = widthMm,
            color = color,
            texture = texture,
        )
        if (penSlots.size >= MAX_PEN_SLOTS) {
            return this to penSlots.last()
        }
        return copy(penSlots = penSlots + created) to created
    }

    fun duplicatePenSlot(slotId: String): Pair<ToolbarConfig, PenSlot>? {
        if (penSlots.size >= MAX_PEN_SLOTS) return null
        val idx = penSlots.indexOfFirst { it.id == slotId }
        if (idx < 0) return null
        val src = penSlots[idx]
        val dup = src.copy(id = "pen_${UUID.randomUUID().toString().substring(0, 8)}")
        val next = penSlots.toMutableList()
        next.add(idx + 1, dup)
        return copy(penSlots = next) to dup
    }

    fun removePenSlot(slotId: String): ToolbarConfig {
        if (penSlots.size <= 1) return this
        val remaining = penSlots.filterNot { it.id == slotId }
        if (remaining.isEmpty()) return this
        return copy(penSlots = remaining)
    }

    fun movePenSlot(slotId: String, delta: Int): ToolbarConfig {
        val idx = penSlots.indexOfFirst { it.id == slotId }
        if (idx < 0) return this
        val targetIdx = (idx + delta).coerceIn(0, penSlots.lastIndex)
        if (targetIdx == idx) return this
        val next = penSlots.toMutableList()
        val item = next.removeAt(idx)
        next.add(targetIdx, item)
        return copy(penSlots = next)
    }

    fun reorderPenSlots(fromIndex: Int, toIndex: Int): ToolbarConfig {
        if (fromIndex !in penSlots.indices || toIndex !in penSlots.indices || fromIndex == toIndex) {
            return this
        }
        val next = penSlots.toMutableList()
        val item = next.removeAt(fromIndex)
        next.add(toIndex, item)
        return copy(penSlots = next)
    }

    fun updatePenSlot(
        slotId: String,
        shapeType: Int,
        widthMm: Float,
        color: Int,
        texture: Int,
    ): ToolbarConfig {
        val next = penSlots.map { slot ->
            if (slot.id == slotId) {
                slot.copy(
                    shapeType = shapeType,
                    widthMm = widthMm,
                    color = color,
                    texture = texture,
                )
            } else {
                slot
            }
        }
        return copy(penSlots = next)
    }

    fun serialize(): String {
        val sb = StringBuilder()
        val flags = listOf(
            if (showUndoRedo) "1" else "0",
            if (showLasso) "1" else "0",
            if (showImage) "1" else "0",
            if (showSnip) "1" else "0",
            if (showPalmLock) "1" else "0",
            if (showRefresh) "1" else "0",
        ).joinToString(",")
        sb.append("v1|flags=").append(flags).append('\n')
        for (slot in penSlots) {
            val safeId = slot.id.replace("|", "_").replace("\n", "")
            sb.append("slot|")
                .append(safeId).append('|')
                .append(slot.shapeType).append('|')
                .append(String.format(Locale.US, "%.2f", slot.widthMm)).append('|')
                .append(Integer.toHexString(slot.color)).append('|')
                .append(slot.texture).append('\n')
        }
        return sb.toString()
    }

    companion object {
        const val MAX_PEN_SLOTS = 10
        const val DEFAULT_TEXTURE = 1 // Matches PenTexture.CHARCOAL_SHAPE_V1
        const val SETTINGS_REOPEN_DEBOUNCE_MS = 350L

        enum class ToolTapDecision {
            SWITCH_TOOL,
            OPEN_SETTINGS,
            IGNORE_DEBOUNCE,
        }

        /**
         * Determines whether tapping a pen slot on the Side Rail should switch to that pen
         * (including returning from Study Tape, Lasso, or Eraser!) or open its Pen Settings popup.
         */
        fun resolvePenSlotTap(
            tappedSlotId: String,
            activePenSlotId: String,
            wasInLasso: Boolean,
            wasInStudyTape: Boolean,
            wasErasing: Boolean,
            elapsedSinceSwitchMs: Long,
        ): ToolTapDecision {
            val alreadyActivePen = !wasInLasso && !wasInStudyTape && !wasErasing && activePenSlotId == tappedSlotId
            if (!alreadyActivePen) return ToolTapDecision.SWITCH_TOOL
            return if (elapsedSinceSwitchMs >= SETTINGS_REOPEN_DEBOUNCE_MS) {
                ToolTapDecision.OPEN_SETTINGS
            } else {
                ToolTapDecision.IGNORE_DEBOUNCE
            }
        }

        /**
         * Determines whether tapping the Eraser button on the Side Rail should switch to Eraser
         * (including returning from Study Tape or Lasso!) or open its Eraser Settings popup.
         */
        fun resolveEraserTap(
            wasInLasso: Boolean,
            wasInStudyTape: Boolean,
            wasErasing: Boolean,
            elapsedSinceSwitchMs: Long,
        ): ToolTapDecision {
            val alreadyActiveEraser = !wasInLasso && !wasInStudyTape && wasErasing
            if (!alreadyActiveEraser) return ToolTapDecision.SWITCH_TOOL
            return if (elapsedSinceSwitchMs >= SETTINGS_REOPEN_DEBOUNCE_MS) {
                ToolTapDecision.OPEN_SETTINGS
            } else {
                ToolTapDecision.IGNORE_DEBOUNCE
            }
        }

        const val COLOR_BLACK = 0xFF000000.toInt()
        const val COLOR_DARK_GRAY = 0xFF404040.toInt()
        const val COLOR_BLUE = 0xFF000084.toInt()
        const val COLOR_RED = 0xFFFF6163.toInt()
        const val COLOR_GREEN = 0xFF00B036.toInt()

        fun defaultPenSlots(): List<PenSlot> = listOf(
            PenSlot("slot_fountain", ShapeFactory.SHAPE_BRUSH_SCRIBBLE, 0.5f, COLOR_BLACK, DEFAULT_TEXTURE),
            PenSlot("slot_ballpoint", ShapeFactory.SHAPE_PENCIL_SCRIBBLE, 0.5f, COLOR_BLACK, DEFAULT_TEXTURE),
            PenSlot("slot_marker", ShapeFactory.SHAPE_MARKER_SCRIBBLE, 4.0f, COLOR_DARK_GRAY, DEFAULT_TEXTURE),
            PenSlot("slot_pencil", ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE, 0.6f, COLOR_BLACK, DEFAULT_TEXTURE),
        )

        fun defaultConfig(): ToolbarConfig = ToolbarConfig(penSlots = defaultPenSlots())

        fun defaultWidthForType(shapeType: Int): Float = when (shapeType) {
            ShapeFactory.SHAPE_MARKER_SCRIBBLE -> 4.0f
            ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE -> 0.8f
            ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE -> 0.6f
            else -> 0.5f
        }

        fun defaultColorForType(shapeType: Int): Int = when (shapeType) {
            ShapeFactory.SHAPE_MARKER_SCRIBBLE -> COLOR_DARK_GRAY
            else -> COLOR_BLACK
        }

        fun shapeTypeName(shapeType: Int): String = when (shapeType) {
            ShapeFactory.SHAPE_BRUSH_SCRIBBLE -> "Fountain Pen"
            ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE -> "Brush Pen"
            ShapeFactory.SHAPE_PENCIL_SCRIBBLE -> "Ballpoint Pen"
            ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE -> "Pencil"
            ShapeFactory.SHAPE_MARKER_SCRIBBLE -> "Marker"
            else -> "Pen"
        }

        fun colorName(color: Int): String = when (color) {
            COLOR_BLACK -> "Black"
            0xFF2A2A2A.toInt() -> "Charcoal"
            0xFF4F4F4F.toInt(), COLOR_DARK_GRAY -> "Dark Gray"
            0xFF7A7A7A.toInt() -> "Gray"
            0xFFA6A6A6.toInt() -> "Silver"
            0xFFD0D0D0.toInt() -> "Light Gray"
            0xFFFFFFFF.toInt() -> "White"
            COLOR_BLUE -> "Navy"
            0xFFD93025.toInt(), COLOR_RED -> "Red"
            0xFF008A2E.toInt(), COLOR_GREEN -> "Green"
            0xFFD97706.toInt() -> "Orange"
            0xFF6D28D9.toInt() -> "Purple"
            else -> String.format(Locale.US, "#%06X", color and 0xFFFFFF)
        }

        fun formatWidthBadge(widthMm: Float): String {
            val rounded = kotlin.math.round(widthMm * 20f) / 20f
            val hundredths = kotlin.math.round(rounded * 100f).toInt()
            return when {
                hundredths % 100 == 0 -> (hundredths / 100).toString()
                hundredths % 10 == 0 -> String.format(Locale.US, "%.1f", rounded)
                else -> String.format(Locale.US, "%.2f", rounded)
            }
        }

        fun slotSummary(slot: PenSlot): String {
            val dashedSuffix = if (ShapeTexture.isDashed(slot.texture)) " • Dashed" else ""
            return "${shapeTypeName(slot.shapeType)} • ${formatWidthBadge(slot.widthMm)}mm • ${colorName(slot.color)}$dashedSuffix"
        }

        fun deserialize(raw: String?): ToolbarConfig {
            if (raw.isNullOrBlank()) return defaultConfig()
            var showUndoRedo = true
            var showLasso = true
            var showImage = true
            var showSnip = true
            var showPalmLock = true
            var showRefresh = true
            val slots = mutableListOf<PenSlot>()

            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith("v1|flags=")) {
                    val parts = trimmed.removePrefix("v1|flags=").split(",")
                    if (parts.size >= 6) {
                        showUndoRedo = parts[0] == "1"
                        showLasso = parts[1] == "1"
                        showImage = parts[2] == "1"
                        showSnip = parts[3] == "1"
                        showPalmLock = parts[4] == "1"
                        showRefresh = parts[5] == "1"
                    }
                } else if (trimmed.startsWith("slot|")) {
                    val parts = trimmed.split("|")
                    if (parts.size >= 6) {
                        val id = parts[1].ifBlank { "pen_${slots.size}" }
                        val shapeType = parts[2].toIntOrNull() ?: ShapeFactory.SHAPE_BRUSH_SCRIBBLE
                        val widthMm = parts[3].toFloatOrNull()?.coerceIn(0.1f, 20f) ?: defaultWidthForType(shapeType)
                        val color = parts[4].toLongOrNull(16)?.toInt() ?: COLOR_BLACK
                        val texture = parts[5].toIntOrNull() ?: DEFAULT_TEXTURE
                        slots += PenSlot(id, shapeType, widthMm, color, texture)
                    }
                }
            }

            val finalSlots = if (slots.isEmpty()) defaultPenSlots() else slots.take(MAX_PEN_SLOTS)
            return ToolbarConfig(
                penSlots = finalSlots,
                showUndoRedo = showUndoRedo,
                showLasso = showLasso,
                showImage = showImage,
                showSnip = showSnip,
                showPalmLock = showPalmLock,
                showRefresh = showRefresh,
            )
        }
    }
}
