package com.notesalternative.app.model

import android.graphics.RectF

/**
 * Pure viewport transform math for 1x–4x zoom and pan.
 * Page Space (0..pageW, 0..pageH) <-> Screen Space (0..viewW, 0..viewH):
 *   screen = page * scale + offset
 *   page   = (screen - offset) / scale
 */
data class ViewportState(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val isScaled: Boolean
        get() = scale > 1.005f

    val isZoomed: Boolean
        get() = scale > 1.005f || offsetX != 0f || offsetY != 0f

    fun screenToPageX(sx: Float): Float = (sx - offsetX) / scale
    fun screenToPageY(sy: Float): Float = (sy - offsetY) / scale

    fun pageToScreenX(px: Float): Float = px * scale + offsetX
    fun pageToScreenY(py: Float): Float = py * scale + offsetY

    fun pageRectToScreen(pageRect: RectF): RectF {
        return RectF(
            pageToScreenX(pageRect.left),
            pageToScreenY(pageRect.top),
            pageToScreenX(pageRect.right),
            pageToScreenY(pageRect.bottom),
        )
    }

    @JvmOverloads
    fun clamped(viewW: Float, viewH: Float, contentH: Float = viewH): ViewportState {
        val s = scale.coerceIn(MIN_SCALE, MAX_SCALE)
        if (viewW <= 0f || viewH <= 0f) {
            return IDENTITY
        }
        val effectiveContentH = maxOf(viewH, contentH)
        val clampedScale = if (s <= 1.005f) 1f else s
        val minOx = (viewW - viewW * clampedScale).coerceAtMost(0f)
        val minOy = (viewH - effectiveContentH * clampedScale).coerceAtMost(0f)
        val ox = if (minOx >= -0.5f) 0f else offsetX.coerceIn(minOx, 0f)
        val oy = if (minOy >= -0.5f) 0f else offsetY.coerceIn(minOy, 0f)
        if (clampedScale == 1f && ox == 0f && oy == 0f) {
            return IDENTITY
        }
        return ViewportState(
            scale = clampedScale,
            offsetX = ox,
            offsetY = oy,
        )
    }

    @JvmOverloads
    fun zoomAndPan(
        scaleFactor: Float,
        focusX: Float,
        focusY: Float,
        panDx: Float,
        panDy: Float,
        viewW: Float,
        viewH: Float,
        contentH: Float = viewH,
    ): ViewportState {
        val newScale = (scale * scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        val pageFocusX = screenToPageX(focusX)
        val pageFocusY = screenToPageY(focusY)
        val rawOx = focusX - pageFocusX * newScale + panDx
        val rawOy = focusY - pageFocusY * newScale + panDy
        return ViewportState(newScale, rawOx, rawOy).clamped(viewW, viewH, contentH)
    }

    data class MiniMapRect(
        val leftFrac: Float,
        val topFrac: Float,
        val rightFrac: Float,
        val bottomFrac: Float,
    )

    /**
     * Computes the normalized `[0..1]` visible viewport rectangle inside the page/scroll document
     * for the temporary corner Mini-Map shown while panning/zooming at >108% zoom.
     */
    @JvmOverloads
    fun computeMiniMapRect(viewW: Float, viewH: Float, contentH: Float = viewH): MiniMapRect {
        if (viewW <= 0f || viewH <= 0f) {
            return MiniMapRect(0f, 0f, 1f, 1f)
        }
        val effectiveContentH = maxOf(viewH, contentH)
        val visLeft = screenToPageX(0f).coerceIn(0f, viewW)
        val visRight = screenToPageX(viewW).coerceIn(visLeft, viewW)
        val visTop = screenToPageY(0f).coerceIn(0f, effectiveContentH)
        val visBottom = screenToPageY(viewH).coerceIn(visTop, effectiveContentH)
        val lf = (visLeft / viewW).coerceIn(0f, 1f)
        val rf = (visRight / viewW).coerceIn(lf, 1f)
        val tf = (visTop / effectiveContentH).coerceIn(0f, 1f)
        val bf = (visBottom / effectiveContentH).coerceIn(tf, 1f)
        return MiniMapRect(lf, tf, rf, bf)
    }

    /**
     * Applies a gentle magnetic detent to exact 100% (`scale == 1.0f`) when the user pinches
     * back close to 1x (`scale <= threshold`), eliminating lingering 103%–107% micro-zoom while
     * preserving the vertical scroll position in Continuous Scroll notebooks (`contentH > viewH`).
     */
    @JvmOverloads
    fun snapToRestDetent(
        viewW: Float,
        viewH: Float,
        contentH: Float = viewH,
        threshold: Float = REST_ZOOM_DETENT_MAX,
    ): ViewportState {
        if (scale > threshold) return this
        if (viewW <= 0f || viewH <= 0f) return IDENTITY
        val effectiveContentH = maxOf(viewH, contentH)
        if (effectiveContentH <= viewH + 1f) {
            return IDENTITY
        }
        // Continuous Scroll: snap scale cleanly to 1.0x and center X, preserving vertical scroll offset!
        val centerPageY = screenToPageY(viewH * 0.5f)
        val newOy = (viewH * 0.5f - centerPageY).coerceIn(viewH - effectiveContentH, 0f)
        return ViewportState(scale = 1f, offsetX = 0f, offsetY = newOy)
            .clamped(viewW, viewH, effectiveContentH)
    }

    companion object {
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 4.0f
        const val LIVE_ZOOM_DETENT_MAX = 1.045f
        const val REST_ZOOM_DETENT_MAX = 1.07f
        val IDENTITY = ViewportState(1f, 0f, 0f)
    }
}
