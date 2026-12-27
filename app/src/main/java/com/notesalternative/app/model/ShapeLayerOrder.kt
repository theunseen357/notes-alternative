package com.notesalternative.app.model

import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.shape.Shape

/**
 * Enforces Highlighter-Behind-Ink layer ordering (like GoodNotes / Notability):
 * Marker/Highlighter strokes always render FIRST underneath crisp black/colored pen strokes,
 * so highlighting over equations or text never dims or washes out the ink on E-Ink or PDF export.
 */
object ShapeLayerOrder {

    @JvmStatic
    fun isHighlighter(shapeType: Int): Boolean {
        return shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
    }

    @JvmStatic
    fun isHighlighter(shape: Shape?): Boolean {
        return shape != null && isHighlighter(shape.shapeType)
    }

    /**
     * Returns [shapes] partitioned stably into [highlighters..., regularPens...].
     * Fast-paths with zero allocations when all shapes are already in a single layer.
     */
    @JvmStatic
    fun orderedForRender(shapes: List<Shape>): List<Shape> {
        if (shapes.size <= 1) return shapes
        var hasMarker = false
        var hasRegular = false
        for (s in shapes) {
            if (isHighlighter(s)) {
                hasMarker = true
            } else {
                hasRegular = true
            }
            if (hasMarker && hasRegular) break
        }
        if (!hasMarker || !hasRegular) return shapes

        val out = ArrayList<Shape>(shapes.size)
        for (s in shapes) {
            if (isHighlighter(s)) out.add(s)
        }
        for (s in shapes) {
            if (!isHighlighter(s)) out.add(s)
        }
        return out
    }

    /** Pure shape-type ordering helper for fast JVM unit tests. */
    @JvmStatic
    fun orderShapeTypes(types: List<Int>): List<Int> {
        if (types.size <= 1) return types
        val markers = ArrayList<Int>(types.size)
        val regular = ArrayList<Int>(types.size)
        for (t in types) {
            if (isHighlighter(t)) markers.add(t) else regular.add(t)
        }
        markers.addAll(regular)
        return markers
    }

    /**
     * Computes generous Page-space padding around a stroke's centerline bounding rect so wide nibs
     * (such as an 8 mm Marker = ~94.5 px wide at 300 PPI, chisel/square caps, tilted ends, and
     * anti-aliasing) are never clipped during dirty-region compositing, erase, undo, or partial refresh.
     */
    @JvmStatic
    fun strokeDirtyPaddingPx(renderStrokeWidthPx: Float, isHighlighter: Boolean = false): Float {
        val safeW = if (renderStrokeWidthPx.isFinite() && renderStrokeWidthPx > 0f) renderStrokeWidthPx else 0f
        val factor = if (isHighlighter) 0.90f else 0.70f
        val basePad = if (isHighlighter) 28f else 16f
        return maxOf(basePad, safeW * factor + 16f)
    }
}
