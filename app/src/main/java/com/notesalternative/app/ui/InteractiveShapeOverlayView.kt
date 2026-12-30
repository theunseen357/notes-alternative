package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.notesalternative.app.model.AutoShapeRecognizer
import com.notesalternative.app.model.ViewportState
import kotlin.math.hypot
import kotlin.math.max

/**
 * Lightweight hardware-composited live preview layer for Hold-to-Snap interactive shape resizing:
 *  - Shows crisp geometric shape while user keeps holding & dragging the stylus tip.
 *  - For LINE shapes snapped Horizontal or Vertical, draws crisp short dashed extension guides
 *    at BOTH the start and end endpoints so H/V alignment is immediately unmistakable on E-Ink!
 */
class InteractiveShapeOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var activeState: AutoShapeRecognizer.InteractiveShapeState? = null
    private var activeGridSnap: AutoShapeRecognizer.GridSnapSpec? = null
    private var viewport: ViewportState = ViewportState.IDENTITY
    private var paneOriginY: Float = 0f
    private var lastInvalidateUptimeMs: Long = 0L

    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 4f
    }

    private val guideDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = 2.4f
        pathEffect = DashPathEffect(floatArrayOf(9f, 7f), 0f)
    }

    private val endTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
    }

    private val anchorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }

    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }

    private val ovalRect = RectF()
    private val triPath = Path()
    private val wavePath = Path()
    private val arcPath = Path()
    private val arrowHeadPath = Path()

    val isActive: Boolean
        get() = activeState != null

    fun beginLiveShape(
        initialState: AutoShapeRecognizer.InteractiveShapeState,
        currentViewport: ViewportState,
        paneTopY: Float,
        strokeColor: Int,
        strokeWidthPx: Float,
        dashed: Boolean = false,
        gridSnap: AutoShapeRecognizer.GridSnapSpec? = null,
    ) {
        activeState = initialState
        activeGridSnap = gridSnap
        viewport = currentViewport
        paneOriginY = paneTopY
        shapePaint.color = strokeColor
        arrowHeadPaint.color = strokeColor
        val w = max(2.5f, strokeWidthPx)
        shapePaint.strokeWidth = w
        if (dashed) {
            shapePaint.strokeCap = Paint.Cap.BUTT
            shapePaint.pathEffect = DashPathEffect(
                floatArrayOf(max(14f, w * 4.0f), max(10f, w * 2.8f)),
                0f,
            )
        } else {
            shapePaint.strokeCap = Paint.Cap.ROUND
            shapePaint.pathEffect = null
        }
        lastInvalidateUptimeMs = 0L
        visibility = VISIBLE
        invalidate()
    }

    fun updateLiveTip(pageX: Float, pageY: Float) {
        val current = activeState ?: return
        val next = AutoShapeRecognizer.updateInteractiveTip(current, pageX, pageY, activeGridSnap)
        val snapChanged = next.snapOrientation != current.snapOrientation ||
            next.isAspectSnapped != current.isAspectSnapped ||
            next.waveCycles != current.waveCycles ||
            (activeGridSnap != null && (next.endX != current.endX || next.endY != current.endY || next.rx != current.rx || next.ry != current.ry))
        activeState = next
        val now = SystemClock.uptimeMillis()
        if (snapChanged || now - lastInvalidateUptimeMs >= UPDATE_INTERVAL_MS) {
            lastInvalidateUptimeMs = now
            invalidate()
        }
    }

    fun peekActiveState(): AutoShapeRecognizer.InteractiveShapeState? = activeState

    fun finishAndHide(): AutoShapeRecognizer.InteractiveShapeState? {
        val finalState = activeState
        activeState = null
        activeGridSnap = null
        visibility = GONE
        invalidate()
        return finalState
    }

    fun cancelAndHide() {
        activeState = null
        activeGridSnap = null
        visibility = GONE
        invalidate()
    }

    private fun toScreenX(px: Float): Float = viewport.pageToScreenX(px)
    private fun toScreenY(py: Float): Float = paneOriginY + viewport.pageToScreenY(py)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = activeState ?: return
        when (s.kind) {
            AutoShapeRecognizer.RecognizedKind.LINE -> {
                val x1 = toScreenX(s.anchorX)
                val y1 = toScreenY(s.anchorY)
                val x2 = toScreenX(s.endX)
                val y2 = toScreenY(s.endY)
                canvas.drawLine(x1, y1, x2, y2, shapePaint)
                if (activeGridSnap != null) {
                    canvas.drawCircle(x1, y1, 4.5f, anchorDotPaint)
                    canvas.drawCircle(x2, y2, 4.5f, anchorDotPaint)
                }
                if (s.snapOrientation != AutoShapeRecognizer.SnapOrientation.NONE && hypot(x2 - x1, y2 - y1) >= 12f) {
                    drawSnapDashedGuides(canvas, x1, y1, x2, y2, s.snapOrientation)
                }
            }

            AutoShapeRecognizer.RecognizedKind.ARROW -> {
                val x1 = toScreenX(s.anchorX)
                val y1 = toScreenY(s.anchorY)
                val x2 = toScreenX(s.endX)
                val y2 = toScreenY(s.endY)
                val head = AutoShapeRecognizer.computeArrowHead(s.anchorX, s.anchorY, s.endX, s.endY)
                canvas.drawLine(x1, y1, toScreenX(head.baseCenter.x), toScreenY(head.baseCenter.y), shapePaint)
                drawFilledArrowHead(canvas, head)
                if (activeGridSnap != null) {
                    canvas.drawCircle(x1, y1, 4.5f, anchorDotPaint)
                    canvas.drawCircle(x2, y2, 4.5f, anchorDotPaint)
                }
                if (s.snapOrientation != AutoShapeRecognizer.SnapOrientation.NONE && hypot(x2 - x1, y2 - y1) >= 12f) {
                    drawSnapDashedGuides(canvas, x1, y1, x2, y2, s.snapOrientation)
                }
            }

            AutoShapeRecognizer.RecognizedKind.ARC -> {
                val p0x = toScreenX(s.anchorX)
                val p0y = toScreenY(s.anchorY)
                val p1x = toScreenX(s.endX)
                val p1y = toScreenY(s.endY)
                val pc = AutoShapeRecognizer.resolveArcControlPoint(s)
                arcPath.rewind()
                arcPath.moveTo(p0x, p0y)
                arcPath.quadTo(toScreenX(pc.x), toScreenY(pc.y), p1x, p1y)
                canvas.drawPath(arcPath, shapePaint)
                canvas.drawCircle(p0x, p0y, 4.5f, anchorDotPaint)
                canvas.drawCircle(p1x, p1y, 4.5f, anchorDotPaint)
                if (s.snapOrientation != AutoShapeRecognizer.SnapOrientation.NONE && hypot(p1x - p0x, p1y - p0y) >= 12f) {
                    canvas.drawLine(p0x, p0y, p1x, p1y, guideDashPaint)
                }
            }

            AutoShapeRecognizer.RecognizedKind.CURVED_ARROW -> {
                val p0 = AutoShapeRecognizer.Pt(s.anchorX, s.anchorY)
                val p1 = AutoShapeRecognizer.Pt(s.endX, s.endY)
                val pc = AutoShapeRecognizer.resolveArcControlPoint(s)
                val head = AutoShapeRecognizer.computeCurvedArrowHead(s)
                val headLen = hypot(head.tip.x - head.baseCenter.x, head.tip.y - head.baseCenter.y)
                val curvePts = AutoShapeRecognizer.sampleQuadBezier(p0, pc, p1)
                var stopIdx = curvePts.lastIndex
                while (stopIdx > 1 && hypot(curvePts[stopIdx].x - p1.x, curvePts[stopIdx].y - p1.y) < headLen * 0.96f) {
                    stopIdx--
                }
                if (stopIdx >= 1) {
                    arcPath.rewind()
                    arcPath.moveTo(toScreenX(curvePts[0].x), toScreenY(curvePts[0].y))
                    for (i in 1..stopIdx) {
                        arcPath.lineTo(toScreenX(curvePts[i].x), toScreenY(curvePts[i].y))
                    }
                    arcPath.lineTo(toScreenX(head.baseCenter.x), toScreenY(head.baseCenter.y))
                    canvas.drawPath(arcPath, shapePaint)
                }
                drawFilledArrowHead(canvas, head)
                canvas.drawCircle(toScreenX(s.anchorX), toScreenY(s.anchorY), 4.5f, anchorDotPaint)
                if (s.snapOrientation != AutoShapeRecognizer.SnapOrientation.NONE &&
                    hypot(toScreenX(s.endX) - toScreenX(s.anchorX), toScreenY(s.endY) - toScreenY(s.anchorY)) >= 12f
                ) {
                    canvas.drawLine(
                        toScreenX(s.anchorX),
                        toScreenY(s.anchorY),
                        toScreenX(s.endX),
                        toScreenY(s.endY),
                        guideDashPaint,
                    )
                }
            }

            AutoShapeRecognizer.RecognizedKind.COORDINATE_AXES -> {
                val ox = toScreenX(s.anchorX)
                val oy = toScreenY(s.anchorY)
                val negX = if (s.axesNegXLen > 0f) s.axesNegXLen else s.rx
                val negY = if (s.axesNegYLen > 0f) s.axesNegYLen else s.ry
                val (yHead, xHead) = AutoShapeRecognizer.computeCoordinateAxesHeads(s)
                canvas.drawLine(ox, toScreenY(s.anchorY + negY), toScreenX(yHead.baseCenter.x), toScreenY(yHead.baseCenter.y), shapePaint)
                canvas.drawLine(toScreenX(s.anchorX - negX), oy, toScreenX(xHead.baseCenter.x), toScreenY(xHead.baseCenter.y), shapePaint)
                drawFilledArrowHead(canvas, yHead)
                drawFilledArrowHead(canvas, xHead)
                canvas.drawCircle(ox, oy, 5.0f, anchorDotPaint)
            }

            AutoShapeRecognizer.RecognizedKind.TRIANGLE -> {
                val verts = AutoShapeRecognizer.resolveTriangleVertices(s)
                if (verts.size == 3) {
                    triPath.rewind()
                    triPath.moveTo(toScreenX(verts[0].x), toScreenY(verts[0].y))
                    triPath.lineTo(toScreenX(verts[1].x), toScreenY(verts[1].y))
                    triPath.lineTo(toScreenX(verts[2].x), toScreenY(verts[2].y))
                    triPath.close()
                    canvas.drawPath(triPath, shapePaint)
                }
                if (s.fixedCornerX.isFinite() && s.fixedCornerY.isFinite()) {
                    canvas.drawCircle(toScreenX(s.fixedCornerX), toScreenY(s.fixedCornerY), 5.5f, anchorDotPaint)
                }
            }

            AutoShapeRecognizer.RecognizedKind.RECTANGLE,
            AutoShapeRecognizer.RecognizedKind.SQUARE,
            -> {
                val l = toScreenX(s.anchorX - s.rx)
                val t = toScreenY(s.anchorY - s.ry)
                val r = toScreenX(s.anchorX + s.rx)
                val b = toScreenY(s.anchorY + s.ry)
                canvas.drawRect(l, t, r, b, shapePaint)
                if (s.fixedCornerX.isFinite() && s.fixedCornerY.isFinite()) {
                    canvas.drawCircle(toScreenX(s.fixedCornerX), toScreenY(s.fixedCornerY), 5.5f, anchorDotPaint)
                }
                if (s.isAspectSnapped && (r - l) >= 36f) {
                    // Subtle crisp dashed diagonal indicates 1:1 perfect square lock
                    canvas.drawLine(l, t, r, b, guideDashPaint)
                }
            }

            AutoShapeRecognizer.RecognizedKind.CIRCLE,
            AutoShapeRecognizer.RecognizedKind.ELLIPSE,
            -> {
                ovalRect.set(
                    toScreenX(s.anchorX - s.rx),
                    toScreenY(s.anchorY - s.ry),
                    toScreenX(s.anchorX + s.rx),
                    toScreenY(s.anchorY + s.ry),
                )
                canvas.drawOval(ovalRect, shapePaint)
                if (ovalRect.width() >= 24f && ovalRect.height() >= 24f) {
                    val cx = ovalRect.centerX()
                    val cy = ovalRect.centerY()
                    // Crisp horizontal & vertical dashed center axis guides + center dot
                    canvas.drawLine(ovalRect.left, cy, ovalRect.right, cy, guideDashPaint)
                    canvas.drawLine(cx, ovalRect.top, cx, ovalRect.bottom, guideDashPaint)
                    canvas.drawCircle(cx, cy, 5.0f, anchorDotPaint)
                }
            }

            AutoShapeRecognizer.RecognizedKind.SINE_WAVE -> {
                val baseStartX = toScreenX(s.anchorX)
                val baseEndX = toScreenX(s.endX)
                val baseY = toScreenY(s.anchorY)
                // Crisp horizontal dashed baseline axis (like an oscilloscope zero line)
                canvas.drawLine(baseStartX, baseY, baseEndX, baseY, guideDashPaint)

                val pts = AutoShapeRecognizer.sampleWave(s)
                if (pts.size >= 2) {
                    wavePath.rewind()
                    wavePath.moveTo(toScreenX(pts[0].x), toScreenY(pts[0].y))
                    for (i in 1 until pts.size) {
                        wavePath.lineTo(toScreenX(pts[i].x), toScreenY(pts[i].y))
                    }
                    canvas.drawPath(wavePath, shapePaint)
                }
                canvas.drawCircle(baseStartX, baseY, 4.5f, anchorDotPaint)
                canvas.drawCircle(baseEndX, toScreenY(s.endY), 4.5f, anchorDotPaint)
            }
        }
    }

    private fun drawFilledArrowHead(canvas: Canvas, head: AutoShapeRecognizer.ArrowHeadGeometry) {
        arrowHeadPath.rewind()
        arrowHeadPath.moveTo(toScreenX(head.tip.x), toScreenY(head.tip.y))
        arrowHeadPath.lineTo(toScreenX(head.leftWing.x), toScreenY(head.leftWing.y))
        arrowHeadPath.lineTo(toScreenX(head.rightWing.x), toScreenY(head.rightWing.y))
        arrowHeadPath.close()
        canvas.drawPath(arrowHeadPath, arrowHeadPaint)
    }

    /**
     * Draws short crisp dashed alignment extension lines sticking out from BOTH the start and end
     * of a horizontally or vertically snapped line, plus tiny perpendicular end-caps so the snap
     * state is immediately readable on monochrome E-Ink.
     */
    private fun drawSnapDashedGuides(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        orientation: AutoShapeRecognizer.SnapOrientation,
    ) {
        val extLen = SNAP_GUIDE_EXTENSION_PX
        val gap = SNAP_GUIDE_GAP_PX
        val tick = SNAP_TICK_HALF_PX
        if (orientation == AutoShapeRecognizer.SnapOrientation.HORIZONTAL) {
            val minX = minOf(x1, x2)
            val maxX = maxOf(x1, x2)
            val y = (y1 + y2) * 0.5f
            canvas.drawLine(minX - gap - extLen, y, minX - gap, y, guideDashPaint)
            canvas.drawLine(maxX + gap, y, maxX + gap + extLen, y, guideDashPaint)
            canvas.drawLine(minX, y - tick, minX, y + tick, endTickPaint)
            canvas.drawLine(maxX, y - tick, maxX, y + tick, endTickPaint)
        } else if (orientation == AutoShapeRecognizer.SnapOrientation.VERTICAL) {
            val minY = minOf(y1, y2)
            val maxY = maxOf(y1, y2)
            val x = (x1 + x2) * 0.5f
            canvas.drawLine(x, minY - gap - extLen, x, minY - gap, guideDashPaint)
            canvas.drawLine(x, maxY + gap, x, maxY + gap + extLen, guideDashPaint)
            canvas.drawLine(x - tick, minY, x + tick, minY, endTickPaint)
            canvas.drawLine(x - tick, maxY, x + tick, maxY, endTickPaint)
        }
    }

    companion object {
        private const val UPDATE_INTERVAL_MS = 20L
        private const val SNAP_GUIDE_EXTENSION_PX = 48f
        private const val SNAP_GUIDE_GAP_PX = 10f
        private const val SNAP_TICK_HALF_PX = 9f
    }
}
