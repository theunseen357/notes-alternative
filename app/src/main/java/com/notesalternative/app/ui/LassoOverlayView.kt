package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.notesalternative.app.data.LassoClipboard
import com.notesalternative.app.model.AutoShapeRecognizer
import com.notesalternative.app.model.LassoTransformMath
import com.notesalternative.app.model.PageImage
import com.notesalternative.app.model.PalmRejectionGuard
import com.notesalternative.app.model.ViewportState
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.data.ShapeTexture
import com.notesalternative.app.pen.data.StrokeColor
import com.notesalternative.app.pen.shape.Shape
import com.notesalternative.app.pen.util.ShapeUtils
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import com.onyx.android.sdk.data.PenConstant
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.TouchHelper
import com.onyx.android.sdk.pen.data.TouchPointList
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * High-contrast monochrome E-Ink Lasso Overlay supporting BOTH handwritten strokes (Shapes) AND PageImages.
 *
 * Zero-latency architecture:
 *  - Freehand lasso loops are drawn directly on Onyx's hardware raw drawing overlay (STROKE_STYLE_DASH)
 *    at 0ms latency, then passed into [applyHardwareLassoLoop] on pen-up!
 *  - Once items are selected, this overlay handles Move, 4-corner proportional Resize, Duplicate,
 *    real Copy/Paste (via [LassoClipboard]), Recolor, Crop Image, and Delete.
 *  - Uses smooth high-quality A2 grayscale UpdateMode.ANIMATION_QUALITY while dragging/resizing
 *    (never harsh 1-bit ANIMATION_X), followed by spotless GU cleanup on lift.
 */
class LassoOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    data class SelectionSummary(
        val strokeCount: Int,
        val imageCount: Int,
        val singleSelectedImage: PageImage?,
        val isLockedSelection: Boolean = false,
    ) {
        val isEmpty: Boolean get() = strokeCount == 0 && imageCount == 0
    }

    data class SelectedStrokeStyleSummary(
        val strokeCount: Int,
        val color: Int,
        val widthMm: Float,
        val dashed: Boolean,
        val hasMixedColors: Boolean,
        val hasMixedWidths: Boolean,
        val isAllMarkers: Boolean,
    )

    enum class LassoInputMode {
        FREEHAND,
        RECTANGLE,
        PUSH_SPACE,
    }

    private enum class DragMode {
        NONE,
        MOVE,
        RESIZE_TL,
        RESIZE_TR,
        RESIZE_BL,
        RESIZE_BR,
        RESIZE_TOP,
        RESIZE_BOTTOM,
        RESIZE_LEFT,
        RESIZE_RIGHT,
        ROTATE,
        DRAW_BOX,
        PUSH_SPACE,
        DRAW_FREEHAND,
        BEND_CURVE,
        CURVE_END_START,
        CURVE_END_END,
        SEGMENT_END_START,
        SEGMENT_END_END,
        AXES_HANDLE,
    }

    private var inputMode: LassoInputMode = LassoInputMode.FREEHAND
    private var viewport = ViewportState.IDENTITY
    private var paneOriginY: Float = 0f
    private var pageDataLoaded: Boolean = false
    private val allShapes = mutableListOf<Shape>()
    private val allImages = mutableListOf<PageImage>()
    private val imgBitmapCache = HashMap<String, Bitmap>()

    // Indices into allShapes / IDs of allImages currently selected
    private val selectedShapeIndices = LinkedHashSet<Int>()
    private val selectedImageIds = LinkedHashSet<String>()

    // Live interactive transform delta applied to selection while dragging/resizing
    private var selectionPageBounds = RectF()
    private var selectedIsOval: Boolean = false
    private var selectedWaveGuide: AutoShapeRecognizer.WaveAxisGuide? = null
    private var selectedEditableCurve: AutoShapeRecognizer.EditableCurve? = null
    private var selectedEditableSegment: AutoShapeRecognizer.EditableStraightSegment? = null
    private var selectedEditableAxes: AutoShapeRecognizer.EditableCoordinateAxes? = null
    private var liveCurveP0X: Float = 0f
    private var liveCurveP0Y: Float = 0f
    private var liveCurvePcX: Float = 0f
    private var liveCurvePcY: Float = 0f
    private var liveCurveP1X: Float = 0f
    private var liveCurveP1Y: Float = 0f
    private var liveSegStartX: Float = 0f
    private var liveSegStartY: Float = 0f
    private var liveSegEndX: Float = 0f
    private var liveSegEndY: Float = 0f
    private var activeAxesHandle: AutoShapeRecognizer.AxesHandleKind? = null
    private var liveEditedAxes: AutoShapeRecognizer.EditableCoordinateAxes? = null
    private var curveBendMoved: Boolean = false
    private var curveBendLiftedSurface: Boolean = false
    private var liveVectorArrowResizeActive: Boolean = false
    private var liveVectorArrowResizeLiftedSurface: Boolean = false
    private val liveVectorArrowResizeItems = ArrayList<Pair<Shape, AutoShapeRecognizer.EditableArrowOrAxes>>(4)
    private val curvePreviewPath = Path()
    private val curveArrowHeadPath = Path()
    private val bendDiamondPath = Path()
    private val curveArrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private var dragMode = DragMode.NONE
    private var dragStartPageX = 0f
    private var dragStartPageY = 0f
    private var boxDragStartScreenX = 0f
    private var boxDragStartScreenY = 0f
    private var boxDragCurScreenX = 0f
    private var boxDragCurScreenY = 0f
    private var pushCutPageY = 0f
    private var pushNoItemsFeedback = false
    private var anchorPageX = 0f
    private var anchorPageY = 0f
    private var origBounds = RectF()

    // Single-pointer tracking + stylus-proximity palm rejection for finger Lasso
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var activeDragIsFinger = false
    private var fingerDragStartTimeMs = 0L
    private var ignoringCurrentGesture = false
    private val outsideTapExitGate = LassoTransformMath.OutsideTapExitGate()
    private val outsideTapFallbackRunnable = Runnable {
        if (outsideTapExitGate.pending && !stylusTouchingGlass && outsideTapExitGate.onUpOrCancel()) {
            ignoringCurrentGesture = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            activeDragIsFinger = false
            fingerDragStartTimeMs = 0L
            completeDeferredOutsideTapExit()
        }
    }
    private var stylusTouchingGlass = false
    private var stylusHovering = false
    private var lastStylusTouchMs = 0L
    private var lastStylusHoverMs = 0L

    // Finger freehand Lasso loop state (draws directly on Onyx hardware EPD layer at 0ms!)
    private var hardwareDrawHostView: View? = null
    private var epdFingerExecutor: ExecutorService? = null
    private var freehandUsedHardware = false
    private val freehandScreenPath = Path()
    private val freehandScreenPoints = ArrayList<TouchPoint>(128)
    private var freehandPointerId = MotionEvent.INVALID_POINTER_ID
    private var freehandStartTimeMs = 0L
    private var freehandIgnoringGesture = false
    private var lastFreehandScreenX = 0f
    private var lastFreehandScreenY = 0f

    private var liveTranslateX = 0f
    private var liveTranslateY = 0f
    private var liveScaleX = 1f
    private var liveScaleY = 1f
    private var liveRotationDeg = 0f
    private var rotateStartTouchAngleDeg = 0f
    private var livePivotX = 0f
    private var livePivotY = 0f

    var onSelectionChanged: ((SelectionSummary) -> Unit)? = null
    var onDragActiveChanged: ((Boolean) -> Unit)? = null
    var onMutationCommitted: ((updatedShapes: List<Shape>, updatedImages: List<PageImage>, shapesChanged: Boolean, deletedImages: List<PageImage>) -> Unit)? = null
    /** Called after a vertical Push Space gesture completes: (movedItemCount, deltaPageY). */
    var onPushSpaceCompleted: ((movedCount: Int, deltaPageY: Float) -> Unit)? = null
    /** Persists a newly rotated or flipped image bitmap into notebook storage and returns its file. */
    var saveTransformedBitmap: ((Bitmap) -> File?)? = null
    /** Called after deleting a selection so editor can re-arm hardware dash lasso. */
    var onDeselectedToDrawLoop: (() -> Unit)? = null
    /** Called when user taps outside an active selection (lasso or image) to exit back to normal drawing mode. */
    var onOutsideTapExitToNormal: (() -> Unit)? = null
    /** Called on finger ACTION_DOWN when starting a freehand finger Lasso loop so editor pauses hardware raw dash. */
    var onFingerFreehandLoopStarted: (() -> Unit)? = null
    /** Called on finger ACTION_UP with the screen-space TouchPointList of the drawn freehand Lasso loop. */
    var onFingerLassoLoopCompleted: ((TouchPointList) -> Unit)? = null
    /** Called if a finger freehand Lasso loop is cancelled/aborted by palm/stylus so editor can re-arm hardware dash. */
    var onFingerLassoLoopCancelled: (() -> Unit)? = null

    /** Called ONCE on drag start to render clean background without selected items onto SurfaceView. */
    var onLiftSelectionFromSurface: ((
        unselectedShapes: List<Shape>,
        unselectedImages: List<PageImage>,
        onLiftedMainThread: () -> Unit,
    ) -> Unit)? = null
    /** Called if user tapped selection & lifted without moving, to restore SurfaceView cleanly. */
    var onRestoreSurfaceAfterNoOpDrag: ((onRestoredMainThread: () -> Unit) -> Unit)? = null

    private var dragGhostView: ImageView? = null
    private var dragGhostBitmap: Bitmap? = null
    private var floatingDragging = false
    private var surfaceLiftedForDrag = false
    private var dragSessionGen = 0
    private var lastGhostUpdateUptimeMs = 0L
    private var lastGhostAppliedTx = 0f
    private var lastGhostAppliedTy = 0f
    private var lastGhostAppliedScaleX = 1f
    private var lastGhostAppliedScaleY = 1f
    private var lastGhostAppliedRot = 0f

    fun attachDragGhostView(ghost: ImageView) {
        dragGhostView = ghost
    }

    /**
     * Attaches the SurfaceView host used for Onyx's zero-latency hardware EPD handwriting layer
     * (`EpdController.moveTo / quadTo / penUp`) so finger freehand Lasso loops render at 0ms just
     * like EMR stylus strokes.
     */
    fun attachHardwareDrawHostView(host: View) {
        hardwareDrawHostView = host
    }

    private fun getOrCreateEpdFingerExecutor(): ExecutorService {
        val existing = epdFingerExecutor
        if (existing != null && !existing.isShutdown) return existing
        return Executors.newSingleThreadExecutor { r ->
            Thread(r, "LassoFingerEpd").apply { priority = Thread.MAX_PRIORITY }
        }.also { epdFingerExecutor = it }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        epdFingerExecutor?.shutdownNow()
        epdFingerExecutor = null
    }

    /**
     * Called on main thread once final Onyx ink (or no-op surface restore) finishes posting to SurfaceView,
     * hiding the floating layer with zero flicker.
     */
    fun finishFloatingDragCleanup() {
        if (!floatingDragging && dragGhostView?.visibility != VISIBLE && dragGhostBitmap == null) {
            return
        }
        floatingDragging = false
        surfaceLiftedForDrag = false
        hideAndRecycleGhost()
        invalidate()
    }

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 7f), 0f)
    }
    private val previewBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val previewStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3f
    }
    private val maskWhitePaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val rotateHandleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val rotateHandleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val rotateDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val ovalGuideDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = 2.4f
        pathEffect = DashPathEffect(floatArrayOf(9f, 7f), 0f)
    }
    private val boxSelectFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x16000000
        style = Paint.Style.FILL
    }
    private val freehandLassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3.5f
        pathEffect = DashPathEffect(floatArrayOf(14f, 9f), 0f)
    }
    private val pushCutLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(14f, 8f), 0f)
    }
    private val pushTargetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }
    private val pushGapShadePaint = Paint().apply {
        color = 0x18000000
        style = Paint.Style.FILL
    }
    private val modeBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val modeBadgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun setInputMode(mode: LassoInputMode) {
        inputMode = mode
        if (mode == LassoInputMode.RECTANGLE || mode == LassoInputMode.PUSH_SPACE) {
            visibility = VISIBLE
        } else if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) {
            visibility = GONE
        }
        invalidate()
    }

    fun getInputMode(): LassoInputMode = inputMode

    fun hasActiveSelection(): Boolean =
        selectedShapeIndices.isNotEmpty() || selectedImageIds.isNotEmpty()

    fun isPageDataLoaded(): Boolean = pageDataLoaded

    fun isDrawingFreehandFingerLoop(): Boolean = dragMode == DragMode.DRAW_FREEHAND

    /**
     * Clears any residual stylus touch cooldown when entering Lasso mode (e.g. right after tapping
     * the Side Rail Lasso button with the stylus) so deliberate finger selection works immediately.
     */
    fun clearStylusCooldownForFingerEntry() {
        lastStylusTouchMs = 0L
        stylusTouchingGlass = false
    }

    /**
     * Tracks EMR stylus hover & glass contact to protect finger Lasso against resting-palm input,
     * and retroactively aborts a palm-started finger loop/move if the stylus arrives right after.
     */
    fun onStylusActivity(eventTimeMs: Long, touchingGlass: Boolean, hovering: Boolean) {
        stylusTouchingGlass = touchingGlass
        stylusHovering = hovering
        if (touchingGlass && eventTimeMs > lastStylusTouchMs) {
            lastStylusTouchMs = eventTimeMs
        }
        if (hovering && eventTimeMs > lastStylusHoverMs) {
            lastStylusHoverMs = eventTimeMs
        }
        if (!touchingGlass && outsideTapExitGate.pending && !activeDragIsFinger) {
            post {
                if (!stylusTouchingGlass && outsideTapExitGate.onUpOrCancel()) {
                    ignoringCurrentGesture = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    activeDragIsFinger = false
                    fingerDragStartTimeMs = 0L
                    completeDeferredOutsideTapExit()
                }
            }
        }
        if (dragMode == DragMode.DRAW_FREEHAND &&
            (touchingGlass || hovering) &&
            PalmRejectionGuard.shouldAbortActiveGestureOnStylusArrival(eventTimeMs, freehandStartTimeMs)
        ) {
            freehandIgnoringGesture = true
            abortFreehandFingerLoop()
            return
        }
        if (touchingGlass &&
            activeDragIsFinger &&
            dragMode == DragMode.MOVE &&
            PalmRejectionGuard.shouldAbortActiveGestureOnStylusArrival(eventTimeMs, fingerDragStartTimeMs)
        ) {
            ignoringCurrentGesture = true
            finishActiveTouchGesture(0f, 0f, commit = false)
        }
    }

    fun loadPageData(
        shapes: List<Shape>,
        images: List<PageImage>,
        currentViewport: ViewportState,
        preselectImageId: String? = null,
        paneTopY: Float = 0f,
        preselectShapeIndex: Int = -1,
        preselectShapeIndices: Collection<Int> = emptyList(),
    ) {
        recycleCaches()
        viewport = currentViewport
        paneOriginY = paneTopY
        pageDataLoaded = true
        allShapes.clear()
        allShapes.addAll(shapes)
        allImages.clear()
        allImages.addAll(images)
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        removeCallbacks(outsideTapFallbackRunnable)
        outsideTapExitGate.reset()
        selectedEditableCurve = null
        selectedEditableSegment = null
        selectedEditableAxes = null
        activeAxesHandle = null
        liveEditedAxes = null
        curveBendMoved = false
        curveBendLiftedSurface = false
        liveVectorArrowResizeActive = false
        liveVectorArrowResizeLiftedSurface = false
        liveVectorArrowResizeItems.clear()
        resetLiveTransform()

        for (img in allImages) {
            val f = File(img.filePath)
            if (f.exists()) {
                BitmapFactory.decodeFile(f.absolutePath)?.let { imgBitmapCache[img.id] = it }
            }
        }
        val validBatchIndices = preselectShapeIndices.filter { it in allShapes.indices }
        if (preselectImageId != null && allImages.any { it.id == preselectImageId }) {
            selectedImageIds.add(preselectImageId)
            recomputeSelectionBounds()
            visibility = VISIBLE
        } else if (validBatchIndices.isNotEmpty()) {
            selectedShapeIndices.addAll(validBatchIndices)
            recomputeSelectionBounds()
            visibility = VISIBLE
        } else if (preselectShapeIndex in allShapes.indices) {
            selectedShapeIndices.add(preselectShapeIndex)
            recomputeSelectionBounds()
            visibility = VISIBLE
        } else if (inputMode == LassoInputMode.RECTANGLE || inputMode == LassoInputMode.PUSH_SPACE) {
            visibility = VISIBLE
        } else {
            visibility = GONE
        }
        notifySelection()
        invalidate()
    }

    /**
     * Evaluates a hardware-drawn dashed lasso loop (already converted to Page coordinates).
     * Returns the resulting SelectionSummary and shows this overlay iff something was selected.
     */
    fun applyHardwareLassoLoop(pagePoints: TouchPointList): SelectionSummary {
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        resetLiveTransform()

        val pts = pagePoints.points
        if (pts == null || pts.isEmpty()) {
            visibility = GONE
            selectionPageBounds.setEmpty()
            val summary = getSelectionSummary()
            notifySelection()
            return summary
        }

        val polyX = ArrayList<Float>(pts.size)
        val polyY = ArrayList<Float>(pts.size)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in pts) {
            if (p == null) continue
            polyX.add(p.x)
            polyY.add(p.y)
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        if (polyX.isEmpty()) {
            visibility = GONE
            selectionPageBounds.setEmpty()
            val summary = getSelectionSummary()
            notifySelection()
            return summary
        }

        val lassoW = maxX - minX
        val lassoH = maxY - minY
        val endX = polyX.last()
        val endY = polyY.last()

        // Case A: Quick tap -> prefer unlocked image or stroke first; fall back to locked image so user can unlock it!
        if (polyX.size < 4 || (lassoW < 28f && lassoH < 28f)) {
            val hitUnlockedImg = allImages.asReversed().firstOrNull { img ->
                !img.locked && endX in img.x..(img.x + img.width) && endY in img.y..(img.y + img.height)
            }
            if (hitUnlockedImg != null) {
                selectedImageIds.add(hitUnlockedImg.id)
            } else {
                val hitStrokeIdx = allShapes.indices.reversed().firstOrNull { idx ->
                    allShapes[idx].fastHitTest(endX, endY, 26f) &&
                        allShapes[idx].hitTest(endX, endY, 26f)
                }
                if (hitStrokeIdx != null) {
                    selectedShapeIndices.add(hitStrokeIdx)
                } else {
                    val hitLockedImg = allImages.asReversed().firstOrNull { img ->
                        img.locked && endX in img.x..(img.x + img.width) && endY in img.y..(img.y + img.height)
                    }
                    if (hitLockedImg != null) {
                        selectedImageIds.add(hitLockedImg.id)
                    }
                }
            }
        } else {
            // Case B: Freehand loop -> select EVERY stroke & image that is INSIDE the loop OR TOUCHED/CROSSED by it!
            val touchMargin = 16f
            val lassoBox = RectF(minX - touchMargin, minY - touchMargin, maxX + touchMargin, maxY + touchMargin)

            // Subsample lasso polyline for fast, accurate segment-intersection & touch checks
            val lassoStep = max(1, polyX.size / 90)
            val sampledLassoX = ArrayList<Float>()
            val sampledLassoY = ArrayList<Float>()
            var li = 0
            while (li < polyX.size) {
                sampledLassoX.add(polyX[li])
                sampledLassoY.add(polyY[li])
                li += lassoStep
            }
            if (sampledLassoX.isEmpty() ||
                sampledLassoX.last() != polyX.last() ||
                sampledLassoY.last() != polyY.last()
            ) {
                sampledLassoX.add(polyX.last())
                sampledLassoY.add(polyY.last())
            }

            for (idx in allShapes.indices) {
                val s = allShapes[idx]
                val br = s.boundingRect ?: continue
                if (!RectF.intersects(br, lassoBox)) continue
                val sPts = s.touchPointList?.points ?: continue
                if (sPts.isEmpty()) continue

                var hit = false
                val step = max(1, sPts.size / 48)
                var prevX = Float.NaN
                var prevY = Float.NaN
                var i = 0
                while (i < sPts.size && !hit) {
                    val p = sPts[i]
                    if (p != null) {
                        if (pointInPolygon(p.x, p.y, polyX, polyY) ||
                            pointNearPolyline(p.x, p.y, sampledLassoX, sampledLassoY, touchMargin)
                        ) {
                            hit = true
                        } else if (!prevX.isNaN() &&
                            segmentIntersectsPolyline(prevX, prevY, p.x, p.y, sampledLassoX, sampledLassoY)
                        ) {
                            hit = true
                        }
                        prevX = p.x
                        prevY = p.y
                    }
                    i += step
                }
                if (!hit) {
                    val lastPt = sPts.lastOrNull()
                    if (lastPt != null && (
                        pointInPolygon(lastPt.x, lastPt.y, polyX, polyY) ||
                            pointNearPolyline(lastPt.x, lastPt.y, sampledLassoX, sampledLassoY, touchMargin) ||
                            (!prevX.isNaN() && segmentIntersectsPolyline(prevX, prevY, lastPt.x, lastPt.y, sampledLassoX, sampledLassoY))
                        )
                    ) {
                        hit = true
                    }
                }
                if (hit) {
                    selectedShapeIndices.add(idx)
                }
            }

            for (img in allImages) {
                // Locked background images / snips are immune to freehand Lasso loops!
                if (img.locked) continue
                val imgRect = RectF(img.x, img.y, img.x + img.width, img.y + img.height)
                if (!RectF.intersects(imgRect, lassoBox)) continue
                val expandedImg = RectF(
                    imgRect.left - touchMargin,
                    imgRect.top - touchMargin,
                    imgRect.right + touchMargin,
                    imgRect.bottom + touchMargin,
                )
                val cornerOrCenterInside =
                    pointInPolygon(imgRect.centerX(), imgRect.centerY(), polyX, polyY) ||
                        pointInPolygon(imgRect.left, imgRect.top, polyX, polyY) ||
                        pointInPolygon(imgRect.right, imgRect.top, polyX, polyY) ||
                        pointInPolygon(imgRect.left, imgRect.bottom, polyX, polyY) ||
                        pointInPolygon(imgRect.right, imgRect.bottom, polyX, polyY)
                var lassoTouchesImg = cornerOrCenterInside
                if (!lassoTouchesImg) {
                    for (k in sampledLassoX.indices) {
                        val lx = sampledLassoX[k]
                        val ly = sampledLassoY[k]
                        if (expandedImg.contains(lx, ly)) {
                            lassoTouchesImg = true
                            break
                        }
                        if (k > 0 && segmentIntersectsRect(
                                sampledLassoX[k - 1],
                                sampledLassoY[k - 1],
                                lx,
                                ly,
                                expandedImg,
                            )
                        ) {
                            lassoTouchesImg = true
                            break
                        }
                    }
                }
                if (lassoTouchesImg) {
                    selectedImageIds.add(img.id)
                }
            }
        }

        recomputeSelectionBounds()
        val summary = getSelectionSummary()
        visibility = if (summary.isEmpty && inputMode == LassoInputMode.FREEHAND) GONE else VISIBLE
        notifySelection()
        invalidate()
        return summary
    }

    /**
     * Selects every non-transparent stroke and unlocked image that enters or touches [pageRect].
     */
    fun selectInsideRectangle(pageRect: RectF): SelectionSummary {
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        resetLiveTransform()

        val norm = RectF(
            min(pageRect.left, pageRect.right),
            min(pageRect.top, pageRect.bottom),
            max(pageRect.left, pageRect.right),
            max(pageRect.top, pageRect.bottom),
        )
        val margin = 10f
        val expanded = RectF(norm.left - margin, norm.top - margin, norm.right + margin, norm.bottom + margin)

        for (idx in allShapes.indices) {
            val s = allShapes[idx]
            if (s.isTransparent) continue
            val br = s.boundingRect ?: continue
            if (!RectF.intersects(br, expanded)) continue
            val pts = s.touchPointList?.points ?: continue
            if (pts.isEmpty()) continue
            var hit = false
            var prevX = Float.NaN
            var prevY = Float.NaN
            val step = max(1, pts.size / 64)
            var i = 0
            while (i < pts.size && !hit) {
                val p = pts[i]
                if (p != null) {
                    if (expanded.contains(p.x, p.y) ||
                        (!prevX.isNaN() && segmentIntersectsRect(prevX, prevY, p.x, p.y, expanded))
                    ) {
                        hit = true
                    }
                    prevX = p.x
                    prevY = p.y
                }
                i += step
            }
            if (!hit) {
                val last = pts.lastOrNull()
                if (last != null && (expanded.contains(last.x, last.y) ||
                        (!prevX.isNaN() && segmentIntersectsRect(prevX, prevY, last.x, last.y, expanded)))
                ) {
                    hit = true
                }
            }
            if (hit) selectedShapeIndices.add(idx)
        }

        for (img in allImages) {
            if (img.locked) continue
            val ir = RectF(img.x, img.y, img.x + img.width, img.y + img.height)
            if (RectF.intersects(ir, expanded)) {
                selectedImageIds.add(img.id)
            }
        }

        recomputeSelectionBounds()
        val summary = getSelectionSummary()
        visibility = if (summary.isEmpty && inputMode == LassoInputMode.FREEHAND) GONE else VISIBLE
        notifySelection()
        invalidate()
        return summary
    }

    /**
     * Selects all non-transparent strokes and unlocked images below horizontal cut line [cutPageY].
     */
    fun selectBelowY(cutPageY: Float): SelectionSummary {
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        resetLiveTransform()

        for (idx in allShapes.indices) {
            val s = allShapes[idx]
            if (s.isTransparent) continue
            val br = s.boundingRect ?: continue
            if (LassoTransformMath.isBelowPushSpaceCutLine(br.top, br.bottom, cutPageY)) {
                selectedShapeIndices.add(idx)
            }
        }
        for (img in allImages) {
            if (img.locked) continue
            if (LassoTransformMath.isBelowPushSpaceCutLine(img.y, img.y + img.height, cutPageY)) {
                selectedImageIds.add(img.id)
            }
        }

        recomputeSelectionBounds()
        val summary = getSelectionSummary()
        visibility = if (summary.isEmpty && inputMode == LassoInputMode.FREEHAND) GONE else VISIBLE
        notifySelection()
        invalidate()
        return summary
    }

    private fun selectSingleTapAt(pageX: Float, pageY: Float): SelectionSummary {
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        resetLiveTransform()
        val hitUnlockedImg = allImages.asReversed().firstOrNull { img ->
            !img.locked && pageX in img.x..(img.x + img.width) && pageY in img.y..(img.y + img.height)
        }
        if (hitUnlockedImg != null) {
            selectedImageIds.add(hitUnlockedImg.id)
        } else {
            val hitStrokeIdx = allShapes.indices.reversed().firstOrNull { idx ->
                !allShapes[idx].isTransparent &&
                    allShapes[idx].fastHitTest(pageX, pageY, 26f) &&
                    allShapes[idx].hitTest(pageX, pageY, 26f)
            }
            if (hitStrokeIdx != null) {
                selectedShapeIndices.add(hitStrokeIdx)
            } else {
                val hitLockedImg = allImages.asReversed().firstOrNull { img ->
                    img.locked && pageX in img.x..(img.x + img.width) && pageY in img.y..(img.y + img.height)
                }
                if (hitLockedImg != null) {
                    selectedImageIds.add(hitLockedImg.id)
                }
            }
        }
        recomputeSelectionBounds()
        val summary = getSelectionSummary()
        visibility = if (summary.isEmpty && inputMode == LassoInputMode.FREEHAND) GONE else VISIBLE
        notifySelection()
        invalidate()
        return summary
    }

    /**
     * Selects all ink strokes and/or unlocked pasted images on the currently loaded page in one tap,
     * immediately displaying the bounding box, handles, and floating Lasso action bar.
     */
    fun selectAllOnPage(
        includeStrokes: Boolean = true,
        includeImages: Boolean = true,
    ): SelectionSummary {
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        resetLiveTransform()

        if (includeStrokes) {
            for (idx in allShapes.indices) {
                if (!allShapes[idx].isTransparent) {
                    selectedShapeIndices.add(idx)
                }
            }
        }
        if (includeImages) {
            for (img in allImages) {
                if (!img.locked) {
                    selectedImageIds.add(img.id)
                }
            }
        }

        recomputeSelectionBounds()
        val summary = getSelectionSummary()
        visibility = if (summary.isEmpty && inputMode == LassoInputMode.FREEHAND) GONE else VISIBLE
        notifySelection()
        invalidate()
        return summary
    }

    fun exitLassoMode() {
        dragSessionGen++
        if (freehandUsedHardware) {
            val host = hardwareDrawHostView
            freehandUsedHardware = false
            getOrCreateEpdFingerExecutor().execute {
                runCatching {
                    EpdController.penUp()
                    if (host != null) EpdController.enablePost(host, 1)
                }
            }
        }
        if (floatingDragging || dragMode == DragMode.DRAW_BOX || dragMode == DragMode.DRAW_FREEHAND) {
            exitTransientA2Flashless()
        }
        floatingDragging = false
        surfaceLiftedForDrag = false
        dragMode = DragMode.NONE
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeDragIsFinger = false
        fingerDragStartTimeMs = 0L
        ignoringCurrentGesture = false
        removeCallbacks(outsideTapFallbackRunnable)
        outsideTapExitGate.reset()
        selectedEditableCurve = null
        selectedEditableSegment = null
        selectedEditableAxes = null
        activeAxesHandle = null
        liveEditedAxes = null
        curveBendMoved = false
        curveBendLiftedSurface = false
        liveVectorArrowResizeActive = false
        liveVectorArrowResizeLiftedSurface = false
        liveVectorArrowResizeItems.clear()
        freehandPointerId = MotionEvent.INVALID_POINTER_ID
        freehandStartTimeMs = 0L
        freehandIgnoringGesture = false
        freehandScreenPath.reset()
        freehandScreenPoints.clear()
        pageDataLoaded = false
        hideAndRecycleGhost()
        runCatching { EpdController.resetViewUpdateMode(this) }
        visibility = GONE
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        resetLiveTransform()
        recycleCaches()
        allShapes.clear()
        allImages.clear()
    }

    fun getSelectionSummary(): SelectionSummary {
        val selectedImgs = allImages.filter { it.id in selectedImageIds }
        val singleImg = if (selectedShapeIndices.isEmpty() && selectedImgs.size == 1) {
            selectedImgs.first()
        } else {
            null
        }
        val lockedOnly = selectedShapeIndices.isEmpty() && selectedImgs.isNotEmpty() && selectedImgs.all { it.locked }
        return SelectionSummary(
            strokeCount = selectedShapeIndices.size,
            imageCount = selectedImageIds.size,
            singleSelectedImage = singleImg,
            isLockedSelection = lockedOnly,
        )
    }

    /**
     * Toggles the locked state of all currently selected images.
     * - Locking commits the new state, deselects the image so ink on top can be lassoed freely,
     *   and returns `true`.
     * - Unlocking commits the new state, keeps the image selected with live move/resize handles,
     *   and returns `false`.
     */
    fun toggleLockSelectedImages(): Boolean? {
        if (selectedImageIds.isEmpty()) return null
        val selectedImgs = allImages.filter { it.id in selectedImageIds }
        if (selectedImgs.isEmpty()) return null
        val newLocked = !selectedImgs.all { it.locked }
        for (i in allImages.indices) {
            if (allImages[i].id in selectedImageIds) {
                allImages[i] = allImages[i].copy(locked = newLocked)
            }
        }
        if (newLocked) {
            selectedImageIds.clear()
            if (selectedShapeIndices.isEmpty()) {
                selectionPageBounds.setEmpty()
                visibility = GONE
            } else {
                recomputeSelectionBounds()
            }
        } else {
            recomputeSelectionBounds()
            visibility = VISIBLE
        }
        resetLiveTransform()
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), false, emptyList())
        notifySelection()
        invalidate()
        if (newLocked && selectedShapeIndices.isEmpty()) {
            onDeselectedToDrawLoop?.invoke()
        }
        return newLocked
    }

    fun deleteSelection() {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) return
        val shapesChanged = selectedShapeIndices.isNotEmpty()
        val deletedImgs = allImages.filter { it.id in selectedImageIds }

        val remainingShapes = allShapes.filterIndexed { idx, _ -> idx !in selectedShapeIndices }
        val remainingImages = allImages.filter { it.id !in selectedImageIds }

        allShapes.clear()
        allShapes.addAll(remainingShapes)
        allImages.clear()
        allImages.addAll(remainingImages)
        for (d in deletedImgs) {
            imgBitmapCache.remove(d.id)?.recycle()
        }
        selectedShapeIndices.clear()
        selectedImageIds.clear()
        selectionPageBounds.setEmpty()
        resetLiveTransform()
        visibility = GONE

        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), shapesChanged, deletedImgs)
        notifySelection()
        onDeselectedToDrawLoop?.invoke()
    }

    fun recolorSelectedStrokes(newColor: Int) {
        if (selectedShapeIndices.isEmpty()) return
        for (idx in selectedShapeIndices) {
            val orig = allShapes[idx]
            val cloned = ShapeUtils.cloneShape(orig, orig.touchPointList)
            cloned.strokeColor = newColor
            allShapes[idx] = cloned
        }
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), true, emptyList())
        invalidate()
    }

    /**
     * Copies current selection to [LassoClipboard] so user can Paste on this page or ANY other page/notebook.
     */
    fun copySelectionToClipboard(): Boolean {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) return false
        val selShapes = selectedShapeIndices.mapNotNull { allShapes.getOrNull(it) }
        val selImages = allImages.filter { it.id in selectedImageIds }
        LassoClipboard.copySelection(context, selShapes, selImages, selectionPageBounds)
        return LassoClipboard.hasContent()
    }

    /**
     * Cuts current selection: copies strokes & images to [LassoClipboard], then removes them
     * atomically from the current page (Undo-safe!).
     */
    fun cutSelectionToClipboard(): Boolean {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) return false
        if (!copySelectionToClipboard()) return false
        deleteSelection()
        return true
    }

    /**
     * Rotates all currently selected strokes and images clockwise around the selection center by [angleDeg].
     */
    fun rotateSelectionBy(angleDeg: Float) {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) return
        if (selectionPageBounds.isEmpty) recomputeSelectionBounds()
        val cx = selectionPageBounds.centerX()
        val cy = selectionPageBounds.centerY()
        var shapesChanged = false
        for (idx in selectedShapeIndices) {
            val orig = allShapes[idx]
            val rotatedPts = rotatePoints(orig.touchPointList, cx, cy, angleDeg)
            allShapes[idx] = ShapeUtils.cloneShape(orig, rotatedPts)
            shapesChanged = true
        }
        for (i in allImages.indices) {
            if (allImages[i].id !in selectedImageIds) continue
            rotateAndReplaceImage(i, cx, cy, angleDeg)
        }
        resetLiveTransform()
        recomputeSelectionBounds()
        visibility = VISIBLE
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), shapesChanged, emptyList())
        notifySelection()
        invalidate()
    }

    /**
     * Mirrors all currently selected strokes and images horizontally ([horizontal] = true) or
     * vertically ([horizontal] = false) around the selection center.
     */
    fun flipSelection(horizontal: Boolean) {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) return
        if (selectionPageBounds.isEmpty) recomputeSelectionBounds()
        val cx = selectionPageBounds.centerX()
        val cy = selectionPageBounds.centerY()
        var shapesChanged = false
        for (idx in selectedShapeIndices) {
            val orig = allShapes[idx]
            val flippedPts = flipPoints(orig.touchPointList, cx, cy, horizontal)
            allShapes[idx] = ShapeUtils.cloneShape(orig, flippedPts)
            shapesChanged = true
        }
        for (i in allImages.indices) {
            if (allImages[i].id !in selectedImageIds) continue
            flipAndReplaceImage(i, cx, cy, horizontal)
        }
        resetLiveTransform()
        recomputeSelectionBounds()
        visibility = VISIBLE
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), shapesChanged, emptyList())
        notifySelection()
        invalidate()
    }

    /**
     * Returns the current stroke style summary of the Lasso-selected strokes, or `null` if no
     * handwritten strokes are selected.
     */
    fun getSelectedStrokeStyleSummary(): SelectedStrokeStyleSummary? {
        if (selectedShapeIndices.isEmpty()) return null
        val selected = selectedShapeIndices.mapNotNull { allShapes.getOrNull(it) }
        if (selected.isEmpty()) return null
        val first = selected.first()
        val firstColor = first.strokeColor
        val firstWidth = first.strokeWidth
        val firstDashed = ShapeTexture.isDashed(first.texture)
        val mixedColors = selected.any { it.strokeColor != firstColor }
        val mixedWidths = selected.any { abs(it.strokeWidth - firstWidth) > 0.02f }
        val allMarkers = selected.all { ShapeUtils.resolveShapeType(it) == ShapeFactory.SHAPE_MARKER_SCRIBBLE }
        return SelectedStrokeStyleSummary(
            strokeCount = selected.size,
            color = firstColor,
            widthMm = firstWidth,
            dashed = firstDashed,
            hasMixedColors = mixedColors,
            hasMixedWidths = mixedWidths,
            isAllMarkers = allMarkers,
        )
    }

    /**
     * Recolors, changes line width, and/or toggles dashed style on all Lasso-selected strokes
     * atomically (cloning shapes so Undo restores the original styles cleanly) while keeping the
     * selection box active.
     */
    fun restyleSelectedStrokes(
        newColor: Int? = null,
        newWidthMm: Float? = null,
        newDashed: Boolean? = null,
    ): Boolean {
        if (selectedShapeIndices.isEmpty()) return false
        if (newColor == null && newWidthMm == null && newDashed == null) return false
        var changed = false
        for (idx in selectedShapeIndices) {
            val orig = allShapes.getOrNull(idx) ?: continue
            val cloned = ShapeUtils.cloneShape(orig, orig.touchPointList)
            if (newColor != null) {
                cloned.strokeColor = newColor
            }
            if (newWidthMm != null) {
                cloned.strokeWidth = newWidthMm.coerceIn(0.1f, 20.0f)
            }
            if (newDashed != null) {
                cloned.texture = ShapeTexture.withDashed(orig.texture, newDashed)
            }
            cloned.updateShapeRect()
            allShapes[idx] = cloned
            changed = true
        }
        if (!changed) return false
        resetLiveTransform()
        recomputeSelectionBounds()
        visibility = VISIBLE
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), true, emptyList())
        notifySelection()
        invalidate()
        return true
    }

    /**
     * Pastes items from [LassoClipboard] centered in the current viewport and selects them for immediate drag/resize.
     */
    fun pasteFromClipboard(
        pageId: String,
        canvasW: Int,
        canvasH: Int,
        copyImageFile: (File) -> File,
    ): Boolean {
        if (!LassoClipboard.hasContent()) return false
        val clipShapes = LassoClipboard.getShapesSnapshot()
        val clipImages = LassoClipboard.getImagesSnapshot()
        if (clipShapes.isEmpty() && clipImages.isEmpty()) return false

        val (origCx, origCy) = LassoClipboard.getOriginCenter()
        val targetCx = toPageX(canvasW * 0.5f)
        val targetCy = toPageY(paneOriginY + canvasH * 0.45f)
        val dx = targetCx - origCx
        val dy = targetCy - origCy

        val newSelectedShapes = LinkedHashSet<Int>()
        val newSelectedImgs = LinkedHashSet<String>()
        var shapesChanged = false

        for (src in clipShapes) {
            val shiftedPts = transformPoints(src.touchPointList, dx, dy, 1f, 1f, 0f, 0f)
            val pasted = ShapeUtils.cloneShape(src, shiftedPts)
            allShapes.add(pasted)
            newSelectedShapes.add(allShapes.lastIndex)
            shapesChanged = true
        }

        for (cImg in clipImages) {
            val srcFile = File(cImg.tempFilePath)
            if (!srcFile.exists()) continue
            val copiedFile = copyImageFile(srcFile)
            val pastedImg = PageImage(
                id = UUID.randomUUID().toString(),
                pageId = pageId,
                filePath = copiedFile.absolutePath,
                x = (targetCx + cImg.relX).coerceAtLeast(16f),
                y = (targetCy + cImg.relY).coerceAtLeast(16f),
                width = cImg.width,
                height = cImg.height,
                zOrder = allImages.size,
            )
            allImages.add(pastedImg)
            BitmapFactory.decodeFile(copiedFile.absolutePath)?.let { imgBitmapCache[pastedImg.id] = it }
            newSelectedImgs.add(pastedImg.id)
        }

        selectedShapeIndices.clear()
        selectedShapeIndices.addAll(newSelectedShapes)
        selectedImageIds.clear()
        selectedImageIds.addAll(newSelectedImgs)
        resetLiveTransform()
        recomputeSelectionBounds()
        visibility = VISIBLE

        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), shapesChanged, emptyList())
        notifySelection()
        invalidate()
        return true
    }

    /**
     * In-place Duplicate: clones selected strokes & images with a small offset on the current page.
     */
    fun duplicateSelection(copyImageFile: (File) -> File) {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) return
        val offset = 36f
        val newSelectedShapes = LinkedHashSet<Int>()
        val newSelectedImgs = LinkedHashSet<String>()
        var shapesChanged = false

        for (idx in selectedShapeIndices) {
            val orig = allShapes[idx]
            val shiftedPts = transformPoints(orig.touchPointList, offset, offset, 1f, 1f, 0f, 0f)
            val dup = ShapeUtils.cloneShape(orig, shiftedPts)
            allShapes.add(dup)
            newSelectedShapes.add(allShapes.lastIndex)
            shapesChanged = true
        }

        for (imgId in selectedImageIds.toList()) {
            val orig = allImages.firstOrNull { it.id == imgId } ?: continue
            val srcFile = File(orig.filePath)
            if (!srcFile.exists()) continue
            val copiedFile = copyImageFile(srcFile)
            val dupImg = orig.copy(
                id = UUID.randomUUID().toString(),
                filePath = copiedFile.absolutePath,
                x = orig.x + offset,
                y = orig.y + offset,
                zOrder = allImages.size,
            )
            allImages.add(dupImg)
            BitmapFactory.decodeFile(copiedFile.absolutePath)?.let { imgBitmapCache[dupImg.id] = it }
            newSelectedImgs.add(dupImg.id)
        }

        selectedShapeIndices.clear()
        selectedShapeIndices.addAll(newSelectedShapes)
        selectedImageIds.clear()
        selectedImageIds.addAll(newSelectedImgs)
        recomputeSelectionBounds()
        visibility = VISIBLE

        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), shapesChanged, emptyList())
        notifySelection()
        invalidate()
    }

    fun replaceImageAfterCrop(imageId: String, newFilePath: String, newBmpW: Int, newBmpH: Int) {
        val idx = allImages.indexOfFirst { it.id == imageId }
        if (idx < 0) return
        val old = allImages[idx]
        val aspect = if (newBmpW > 0 && newBmpH > 0) newBmpW.toFloat() / newBmpH.toFloat() else (old.width / old.height.coerceAtLeast(1f))
        val newW = old.width.coerceAtLeast(80f)
        val newH = (newW / aspect).coerceAtLeast(60f)
        val updated = old.copy(filePath = newFilePath, width = newW, height = newH)
        allImages[idx] = updated
        imgBitmapCache.remove(imageId)?.recycle()
        BitmapFactory.decodeFile(newFilePath)?.let { imgBitmapCache[imageId] = it }
        recomputeSelectionBounds()
        visibility = VISIBLE
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), false, emptyList())
        notifySelection()
        invalidate()
    }

    private fun recycleCaches() {
        hideAndRecycleGhost()
        for (b in imgBitmapCache.values) {
            if (!b.isRecycled) b.recycle()
        }
        imgBitmapCache.clear()
    }

    private fun hideAndRecycleGhost() {
        dragGhostView?.let { g ->
            g.visibility = GONE
            g.setImageBitmap(null)
            g.translationX = 0f
            g.translationY = 0f
            g.scaleX = 1f
            g.scaleY = 1f
            g.rotation = 0f
        }
        dragGhostBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        dragGhostBitmap = null
    }

    private fun toScreenX(px: Float): Float = viewport.pageToScreenX(px)
    private fun toScreenY(py: Float): Float = paneOriginY + viewport.pageToScreenY(py)
    private fun toPageX(sx: Float): Float = viewport.screenToPageX(sx)
    private fun toPageY(sy: Float): Float = viewport.screenToPageY(sy - paneOriginY)
    private fun toScreenRect(pageRect: RectF): RectF =
        viewport.pageRectToScreen(pageRect).apply { offset(0f, paneOriginY) }

    /**
     * Renders ONLY the selected strokes, selected images, selection frame, and 4 handles ONCE
     * into a compact cropped Bitmap (< 1.5ms) and mounts it on [dragGhostView] so every throttled
     * ACTION_MOVE updates ONLY translationX/Y or scaleX/Y directly on the UI RenderThread!
     */
    private fun startFloatingGhostLayer(): Boolean {
        val ghost = dragGhostView ?: return false
        if (selectionPageBounds.isEmpty) return false
        hideAndRecycleGhost()

        val selScreen = toScreenRect(selectionPageBounds)
        if (selScreen.width() < 2f && selScreen.height() < 2f) return false

        var maxStrokeScreenW = 0f
        for (idx in selectedShapeIndices) {
            val sw = (allShapes.getOrNull(idx)?.renderStrokeWidth ?: 0f) * viewport.scale
            if (sw > maxStrokeScreenW) maxStrokeScreenW = sw
        }
        val pad = max(GHOST_PAD_PX, maxStrokeScreenW * 0.75f + 16f)
        val ghostLeft = floor((selScreen.left - pad).toDouble()).toInt()
        val ghostTop = floor((selScreen.top - pad).toDouble()).toInt()
        val ghostW = ceil((selScreen.right + pad - ghostLeft).toDouble()).toInt().coerceAtLeast(16)
        val ghostH = ceil((selScreen.bottom + pad - ghostTop).toDouble()).toInt().coerceAtLeast(16)

        val maxDim = max(ghostW, ghostH).toFloat()
        val renderScale = if (maxDim > MAX_GHOST_BITMAP_DIM) MAX_GHOST_BITMAP_DIM / maxDim else 1f
        val bmpW = (ghostW * renderScale).toInt().coerceAtLeast(8)
        val bmpH = (ghostH * renderScale).toInt().coerceAtLeast(8)

        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.save()
        c.scale(renderScale, renderScale)
        c.translate(-ghostLeft.toFloat(), -ghostTop.toFloat())

        for (img in allImages) {
            if (img.id !in selectedImageIds) continue
            val imgBmp = imgBitmapCache[img.id] ?: continue
            if (imgBmp.isRecycled) continue
            val imgScreenRect = toScreenRect(
                RectF(img.x, img.y, img.x + img.width, img.y + img.height),
            )
            c.drawBitmap(imgBmp, null, imgScreenRect, imgPaint)
        }

        val strokePath = Path()
        for (idx in selectedShapeIndices) {
            val shape = allShapes.getOrNull(idx) ?: continue
            val pts = shape.touchPointList?.points ?: continue
            if (pts.size < 2) continue
            val isMarker = shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
            val strokeW = if (isMarker) {
                // Keep highlights distinctly visible in high-quality A2 grayscale refresh mode
                val baseColor = StrokeColor.toEinkDisplayColor(shape.strokeColor, true)
                val lum = (0.299f * Color.red(baseColor) + 0.587f * Color.green(baseColor) + 0.114f * Color.blue(baseColor)).toInt()
                val g = lum.coerceIn(60, 115)
                previewStrokePaint.color = Color.argb(215, g, g, g)
                max(4f, shape.renderStrokeWidth * viewport.scale)
            } else {
                previewStrokePaint.color = shape.strokeColor
                max(3f, shape.renderStrokeWidth * viewport.scale)
            }
            previewStrokePaint.strokeWidth = strokeW
            if (ShapeTexture.isDashed(shape.texture)) {
                previewStrokePaint.strokeCap = Paint.Cap.BUTT
                previewStrokePaint.pathEffect = DashPathEffect(
                    floatArrayOf(max(12f, strokeW * 4.0f), max(8f, strokeW * 2.8f)),
                    0f,
                )
            } else {
                previewStrokePaint.strokeCap = Paint.Cap.ROUND
                previewStrokePaint.pathEffect = null
            }
            strokePath.reset()
            var started = false
            for (p in pts) {
                if (p == null) continue
                val sx = toScreenX(p.x)
                val sy = toScreenY(p.y)
                if (!started) {
                    strokePath.moveTo(sx, sy)
                    started = true
                } else {
                    strokePath.lineTo(sx, sy)
                }
            }
            if (started) c.drawPath(strokePath, previewStrokePaint)
        }
        previewStrokePaint.pathEffect = null
        previewStrokePaint.strokeCap = Paint.Cap.ROUND

        val boxRect = RectF(selScreen).apply { inset(-6f, -6f) }
        c.drawRect(boxRect, previewBoxPaint)
        if (selectedIsOval && selScreen.width() >= 24f && selScreen.height() >= 24f) {
            drawOvalCenterGuides(c, selScreen)
        }
        selectedWaveGuide?.let { wg ->
            drawWaveAxisGuide(
                c,
                toScreenX(wg.start.x),
                toScreenY(wg.start.y),
                toScreenX(wg.end.x),
                toScreenY(wg.end.y),
                toScreenX(wg.center.x),
                toScreenY(wg.center.y),
            )
        }
        val isEdgeStretch = dragMode == DragMode.RESIZE_TOP ||
            dragMode == DragMode.RESIZE_BOTTOM ||
            dragMode == DragMode.RESIZE_LEFT ||
            dragMode == DragMode.RESIZE_RIGHT
        if (!isEdgeStretch) {
            val r = HANDLE_HALF
            drawHandle(c, boxRect.left, boxRect.top, r)
            drawHandle(c, boxRect.right, boxRect.top, r)
            drawHandle(c, boxRect.left, boxRect.bottom, r)
            drawHandle(c, boxRect.right, boxRect.bottom, r)
        }
        c.restore()

        dragGhostBitmap = bmp
        val lp = (ghost.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(ghostW, ghostH)
        lp.width = ghostW
        lp.height = ghostH
        lp.leftMargin = ghostLeft
        lp.topMargin = ghostTop
        ghost.layoutParams = lp
        ghost.setImageBitmap(bmp)
        ghost.translationX = 0f
        ghost.translationY = 0f
        ghost.scaleX = 1f
        ghost.scaleY = 1f
        ghost.rotation = 0f
        ghost.pivotX = toScreenX(anchorPageX) - ghostLeft
        ghost.pivotY = toScreenY(anchorPageY) - ghostTop
        ghost.visibility = VISIBLE
        lastGhostUpdateUptimeMs = 0L
        lastGhostAppliedTx = 0f
        lastGhostAppliedTy = 0f
        lastGhostAppliedScaleX = 1f
        lastGhostAppliedScaleY = 1f
        lastGhostAppliedRot = 0f
        return true
    }

    private fun resetLiveTransform() {
        liveTranslateX = 0f
        liveTranslateY = 0f
        liveScaleX = 1f
        liveScaleY = 1f
        liveRotationDeg = 0f
        livePivotX = 0f
        livePivotY = 0f
    }

    private fun hasActiveLiveTransform(): Boolean {
        return abs(liveTranslateX) > 0.5f || abs(liveTranslateY) > 0.5f ||
            abs(liveScaleX - 1f) > 0.005f || abs(liveScaleY - 1f) > 0.005f ||
            abs(liveRotationDeg) > 0.4f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (dragMode == DragMode.DRAW_FREEHAND) {
            if (freehandScreenPoints.size == 1) {
                val p = freehandScreenPoints[0]
                canvas.drawCircle(p.x, p.y, 4.5f, rotateDotPaint)
            } else if (freehandScreenPoints.size >= 2) {
                canvas.drawPath(freehandScreenPath, freehandLassoPaint)
            }
            return
        }

        if (dragMode == DragMode.DRAW_BOX) {
            val r = RectF(
                min(boxDragStartScreenX, boxDragCurScreenX),
                min(boxDragStartScreenY, boxDragCurScreenY),
                max(boxDragStartScreenX, boxDragCurScreenX),
                max(boxDragStartScreenY, boxDragCurScreenY),
            )
            if (r.width() >= 2f && r.height() >= 2f) {
                canvas.drawRect(r, boxSelectFillPaint)
                canvas.drawRect(r, boxPaint)
            }
            return
        }

        if (isDirectShapeEditDragMode(dragMode)) {
            drawLiveDirectShapeEdit(canvas)
            return
        }

        if (liveVectorArrowResizeActive) {
            drawLiveVectorArrowResize(canvas)
            return
        }

        if (dragMode == DragMode.PUSH_SPACE) {
            if (floatingDragging && !surfaceLiftedForDrag && hasActiveLiveTransform()) {
                val oldScreen = toScreenRect(selectionPageBounds)
                oldScreen.inset(-6f, -6f)
                canvas.drawRect(oldScreen, maskWhitePaint)
            }
            drawPushSpaceGuide(canvas)
            return
        }

        if (floatingDragging) {
            if (!surfaceLiftedForDrag && hasActiveLiveTransform()) {
                val oldScreen = toScreenRect(selectionPageBounds)
                oldScreen.inset(-6f, -6f)
                canvas.drawRect(oldScreen, maskWhitePaint)
            }
            return
        }
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) {
            if (inputMode == LassoInputMode.RECTANGLE || inputMode == LassoInputMode.PUSH_SPACE) {
                drawIdleModeHintPill(canvas)
            }
            return
        }

        // While actively dragging/resizing/rotating (fallback without ghost), mask old area cleanly white
        if (hasActiveLiveTransform()) {
            val oldScreen = toScreenRect(selectionPageBounds)
            oldScreen.inset(-6f, -6f)
            canvas.drawRect(oldScreen, maskWhitePaint)

            val rotSave = canvas.save()
            if (abs(liveRotationDeg) > 0.4f) {
                canvas.rotate(liveRotationDeg, toScreenX(livePivotX), toScreenY(livePivotY))
            }

            for (img in allImages) {
                if (img.id !in selectedImageIds) continue
                val bmp = imgBitmapCache[img.id] ?: continue
                if (bmp.isRecycled) continue
                val trPageRect = transformRect(RectF(img.x, img.y, img.x + img.width, img.y + img.height))
                val trScreenRect = toScreenRect(trPageRect)
                canvas.drawBitmap(bmp, null, trScreenRect, imgPaint)
            }

            for (idx in selectedShapeIndices) {
                val shape = allShapes.getOrNull(idx) ?: continue
                val pts = shape.touchPointList?.points ?: continue
                if (pts.size < 2) continue
                previewStrokePaint.color = StrokeColor.toEinkDisplayColor(
                    shape.strokeColor,
                    shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE,
                )
                val sw = max(2f, shape.renderStrokeWidth * viewport.scale)
                previewStrokePaint.strokeWidth = sw
                if (ShapeTexture.isDashed(shape.texture)) {
                    previewStrokePaint.strokeCap = Paint.Cap.BUTT
                    previewStrokePaint.pathEffect = DashPathEffect(
                        floatArrayOf(max(12f, sw * 4.0f), max(8f, sw * 2.8f)),
                        0f,
                    )
                } else {
                    previewStrokePaint.strokeCap = Paint.Cap.ROUND
                    previewStrokePaint.pathEffect = null
                }
                val path = Path()
                var started = false
                for (p in pts) {
                    if (p == null) continue
                    val sx = toScreenX(transformX(p.x))
                    val sy = toScreenY(transformY(p.y))
                    if (!started) {
                        path.moveTo(sx, sy)
                        started = true
                    } else {
                        path.lineTo(sx, sy)
                    }
                }
                if (started) canvas.drawPath(path, previewStrokePaint)
            }
            previewStrokePaint.pathEffect = null
            previewStrokePaint.strokeCap = Paint.Cap.ROUND
            canvas.restoreToCount(rotSave)
        }

        // Draw crisp monochrome selection bounding box + 4 corner resize handles + top/bottom rotation handle
        val displayPageRect = if (hasActiveLiveTransform()) transformRect(selectionPageBounds) else selectionPageBounds
        val screenBox = toScreenRect(displayPageRect)
        val innerOvalRect = RectF(screenBox)
        screenBox.inset(-6f, -6f)
        val boxSave = canvas.save()
        if (abs(liveRotationDeg) > 0.4f) {
            canvas.rotate(liveRotationDeg, toScreenX(livePivotX), toScreenY(livePivotY))
        }
        if (selectedIsOval && innerOvalRect.width() >= 24f && innerOvalRect.height() >= 24f) {
            drawOvalCenterGuides(canvas, innerOvalRect)
        }
        selectedWaveGuide?.let { wg ->
            val sx1 = toScreenX(if (hasActiveLiveTransform()) transformX(wg.start.x) else wg.start.x)
            val sy1 = toScreenY(if (hasActiveLiveTransform()) transformY(wg.start.y) else wg.start.y)
            val sx2 = toScreenX(if (hasActiveLiveTransform()) transformX(wg.end.x) else wg.end.x)
            val sy2 = toScreenY(if (hasActiveLiveTransform()) transformY(wg.end.y) else wg.end.y)
            val scx = toScreenX(if (hasActiveLiveTransform()) transformX(wg.center.x) else wg.center.x)
            val scy = toScreenY(if (hasActiveLiveTransform()) transformY(wg.center.y) else wg.center.y)
            drawWaveAxisGuide(canvas, sx1, sy1, sx2, sy2, scx, scy)
        }
        val lockedOnly = getSelectionSummary().isLockedSelection
        if (lockedOnly) {
            canvas.drawRect(screenBox, previewBoxPaint)
            val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 22f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                style = Paint.Style.FILL
            }
            val label = "LOCKED"
            val tw = badgeTextPaint.measureText(label)
            val badgeRect = RectF(screenBox.left, screenBox.top, screenBox.left + tw + 22f, screenBox.top + 34f)
            canvas.drawRect(badgeRect, badgeBgPaint)
            canvas.drawText(label, badgeRect.left + 11f, badgeRect.bottom - 9f, badgeTextPaint)
        } else {
            canvas.drawRect(screenBox, if (hasActiveLiveTransform()) previewBoxPaint else boxPaint)

            val showEdgeHandles = supportsEdgeStretchHandles()
            val showTopBottom = showEdgeHandles && screenBox.width() >= LassoTransformMath.MIN_EDGE_HANDLE_SPAN_PX
            val showLeftRight = showEdgeHandles && screenBox.height() >= LassoTransformMath.MIN_EDGE_HANDLE_SPAN_PX
            val curveNearTopEdge = selectedEditableCurve?.let { c ->
                val apexY = toScreenY(if (hasActiveLiveTransform()) transformY(c.apex.y) else c.apex.y)
                abs(apexY - screenBox.top) <= 28f
            } ?: (selectedEditableAxes != null)

            drawRotateHandle(canvas, screenBox, hasTopBottomEdgeHandles = showTopBottom || curveNearTopEdge)

            if (showTopBottom) {
                drawEdgeHandle(canvas, screenBox.centerX(), screenBox.top, horizontal = true)
                drawEdgeHandle(canvas, screenBox.centerX(), screenBox.bottom, horizontal = true)
            }
            if (showLeftRight) {
                drawEdgeHandle(canvas, screenBox.left, screenBox.centerY(), horizontal = false)
                drawEdgeHandle(canvas, screenBox.right, screenBox.centerY(), horizontal = false)
            }

            val r = HANDLE_HALF
            val activeDirectHandlePts = collectDirectHandleScreenPoints()

            fun isCornerClearOfDirectHandles(cx: Float, cy: Float): Boolean {
                if (activeDirectHandlePts.isEmpty()) return true
                val clearance = 28f
                for ((hx, hy) in activeDirectHandlePts) {
                    if (hypot(cx - hx, cy - hy) < clearance) return false
                }
                return true
            }

            if (isCornerClearOfDirectHandles(screenBox.left, screenBox.top)) {
                drawHandle(canvas, screenBox.left, screenBox.top, r)
            }
            if (isCornerClearOfDirectHandles(screenBox.right, screenBox.top)) {
                drawHandle(canvas, screenBox.right, screenBox.top, r)
            }
            if (isCornerClearOfDirectHandles(screenBox.left, screenBox.bottom)) {
                drawHandle(canvas, screenBox.left, screenBox.bottom, r)
            }
            if (isCornerClearOfDirectHandles(screenBox.right, screenBox.bottom)) {
                drawHandle(canvas, screenBox.right, screenBox.bottom, r)
            }

            selectedEditableCurve?.let { curve ->
                val p0x = toScreenX(if (hasActiveLiveTransform()) transformX(curve.p0.x) else curve.p0.x)
                val p0y = toScreenY(if (hasActiveLiveTransform()) transformY(curve.p0.y) else curve.p0.y)
                val p1x = toScreenX(if (hasActiveLiveTransform()) transformX(curve.p1.x) else curve.p1.x)
                val p1y = toScreenY(if (hasActiveLiveTransform()) transformY(curve.p1.y) else curve.p1.y)
                val ax = toScreenX(if (hasActiveLiveTransform()) transformX(curve.apex.x) else curve.apex.x)
                val ay = toScreenY(if (hasActiveLiveTransform()) transformY(curve.apex.y) else curve.apex.y)
                drawCurveEndpointHandle(canvas, p0x, p0y, active = false)
                drawCurveEndpointHandle(canvas, p1x, p1y, active = false)
                drawCurveBendHandle(canvas, ax, ay)
            }
            selectedEditableSegment?.let { seg ->
                val sx1 = toScreenX(if (hasActiveLiveTransform()) transformX(seg.start.x) else seg.start.x)
                val sy1 = toScreenY(if (hasActiveLiveTransform()) transformY(seg.start.y) else seg.start.y)
                val sx2 = toScreenX(if (hasActiveLiveTransform()) transformX(seg.end.x) else seg.end.x)
                val sy2 = toScreenY(if (hasActiveLiveTransform()) transformY(seg.end.y) else seg.end.y)
                drawCurveEndpointHandle(canvas, sx1, sy1, active = false)
                drawCurveEndpointHandle(canvas, sx2, sy2, active = false)
            }
            selectedEditableAxes?.let { axes ->
                fun txPt(p: AutoShapeRecognizer.Pt): Pair<Float, Float> {
                    val px = if (hasActiveLiveTransform()) transformX(p.x) else p.x
                    val py = if (hasActiveLiveTransform()) transformY(p.y) else p.y
                    return toScreenX(px) to toScreenY(py)
                }
                val (ox, oy) = txPt(axes.origin)
                val (ypx, ypy) = txPt(axes.yPosTip)
                val (xpx, xpy) = txPt(axes.xPosTip)
                drawCurveEndpointHandle(canvas, ypx, ypy, active = false)
                drawCurveEndpointHandle(canvas, xpx, xpy, active = false)
                if (hypot(axes.yNegEnd.x - axes.origin.x, axes.yNegEnd.y - axes.origin.y) > 12f) {
                    val (ynx, yny) = txPt(axes.yNegEnd)
                    drawCurveEndpointHandle(canvas, ynx, yny, active = false)
                }
                if (hypot(axes.xNegEnd.x - axes.origin.x, axes.xNegEnd.y - axes.origin.y) > 12f) {
                    val (xnx, xny) = txPt(axes.xNegEnd)
                    drawCurveEndpointHandle(canvas, xnx, xny, active = false)
                }
                drawCurveBendHandle(canvas, ox, oy)
            }
        }
        canvas.restoreToCount(boxSave)
    }

    private fun drawHandle(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        canvas.drawRect(cx - r, cy - r, cx + r, cy + r, handleFill)
        canvas.drawRect(cx - r, cy - r, cx + r, cy + r, handleStroke)
    }

    private fun drawEdgeHandle(canvas: Canvas, cx: Float, cy: Float, horizontal: Boolean) {
        val hw = if (horizontal) EDGE_HANDLE_LONG_HALF else EDGE_HANDLE_THICK_HALF
        val hh = if (horizontal) EDGE_HANDLE_THICK_HALF else EDGE_HANDLE_LONG_HALF
        val corner = EDGE_HANDLE_THICK_HALF
        val rect = RectF(cx - hw, cy - hh, cx + hw, cy + hh)
        canvas.drawRoundRect(rect, corner, corner, rotateHandleFill)
        canvas.drawRoundRect(rect, corner, corner, rotateHandleStroke)
    }

    private fun drawOvalCenterGuides(canvas: Canvas, ovalBounds: RectF) {
        val cx = ovalBounds.centerX()
        val cy = ovalBounds.centerY()
        canvas.drawLine(ovalBounds.left, cy, ovalBounds.right, cy, ovalGuideDashPaint)
        canvas.drawLine(cx, ovalBounds.top, cx, ovalBounds.bottom, ovalGuideDashPaint)
        canvas.drawCircle(cx, cy, 5.0f, rotateDotPaint)
    }

    private fun drawWaveAxisGuide(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        cx: Float,
        cy: Float,
    ) {
        if (hypot(x2 - x1, y2 - y1) < 24f) return
        canvas.drawLine(x1, y1, x2, y2, ovalGuideDashPaint)
        canvas.drawCircle(cx, cy, 5.0f, rotateDotPaint)
        canvas.drawCircle(x1, y1, 3.5f, rotateDotPaint)
        canvas.drawCircle(x2, y2, 3.5f, rotateDotPaint)
    }

    private fun isCurveEditDragMode(mode: DragMode): Boolean =
        mode == DragMode.BEND_CURVE || mode == DragMode.CURVE_END_START || mode == DragMode.CURVE_END_END

    private fun isSegmentEditDragMode(mode: DragMode): Boolean =
        mode == DragMode.SEGMENT_END_START || mode == DragMode.SEGMENT_END_END

    private fun isDirectShapeEditDragMode(mode: DragMode): Boolean =
        isCurveEditDragMode(mode) || isSegmentEditDragMode(mode) || mode == DragMode.AXES_HANDLE

    private fun collectDirectHandleScreenPoints(): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>(5)
        fun addPt(p: AutoShapeRecognizer.Pt) {
            val px = if (hasActiveLiveTransform()) transformX(p.x) else p.x
            val py = if (hasActiveLiveTransform()) transformY(p.y) else p.y
            out += (toScreenX(px) to toScreenY(py))
        }
        selectedEditableCurve?.let { c ->
            addPt(c.p0)
            addPt(c.p1)
            addPt(c.apex)
        }
        selectedEditableSegment?.let { s ->
            addPt(s.start)
            addPt(s.end)
        }
        selectedEditableAxes?.let { a ->
            addPt(a.origin)
            addPt(a.yPosTip)
            addPt(a.xPosTip)
            if (hypot(a.yNegEnd.x - a.origin.x, a.yNegEnd.y - a.origin.y) > 12f) addPt(a.yNegEnd)
            if (hypot(a.xNegEnd.x - a.origin.x, a.xNegEnd.y - a.origin.y) > 12f) addPt(a.xNegEnd)
        }
        return out
    }

    private fun drawLiveDirectShapeEdit(canvas: Canvas) {
        when {
            isCurveEditDragMode(dragMode) -> drawLiveCurveBend(canvas)
            isSegmentEditDragMode(dragMode) -> drawLiveSegmentEdit(canvas)
            dragMode == DragMode.AXES_HANDLE -> drawLiveAxesEdit(canvas)
        }
    }

    private fun drawLiveSegmentEdit(canvas: Canvas) {
        val seg = selectedEditableSegment ?: return
        val shape = selectedShapeIndices.firstOrNull()?.let { allShapes.getOrNull(it) } ?: return
        if (!curveBendLiftedSurface) {
            val oldScreen = toScreenRect(selectionPageBounds)
            oldScreen.inset(-8f, -8f)
            canvas.drawRect(oldScreen, maskWhitePaint)
        }
        val displayColor = StrokeColor.toEinkDisplayColor(
            shape.strokeColor,
            shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE,
        )
        val sw = max(2.5f, shape.renderStrokeWidth * viewport.scale)
        previewStrokePaint.color = displayColor
        previewStrokePaint.strokeWidth = sw
        curveArrowHeadPaint.color = displayColor
        if (ShapeTexture.isDashed(shape.texture)) {
            previewStrokePaint.strokeCap = Paint.Cap.BUTT
            previewStrokePaint.pathEffect = DashPathEffect(
                floatArrayOf(max(12f, sw * 4.0f), max(8f, sw * 2.8f)),
                0f,
            )
        } else {
            previewStrokePaint.strokeCap = Paint.Cap.ROUND
            previewStrokePaint.pathEffect = null
        }

        val x1 = toScreenX(liveSegStartX)
        val y1 = toScreenY(liveSegStartY)
        val x2 = toScreenX(liveSegEndX)
        val y2 = toScreenY(liveSegEndY)

        if (seg.hasArrowHead) {
            val head = AutoShapeRecognizer.computeArrowHead(liveSegStartX, liveSegStartY, liveSegEndX, liveSegEndY)
            canvas.drawLine(x1, y1, toScreenX(head.baseCenter.x), toScreenY(head.baseCenter.y), previewStrokePaint)
            curveArrowHeadPath.rewind()
            curveArrowHeadPath.moveTo(toScreenX(head.tip.x), toScreenY(head.tip.y))
            curveArrowHeadPath.lineTo(toScreenX(head.leftWing.x), toScreenY(head.leftWing.y))
            curveArrowHeadPath.lineTo(toScreenX(head.rightWing.x), toScreenY(head.rightWing.y))
            curveArrowHeadPath.close()
            canvas.drawPath(curveArrowHeadPath, curveArrowHeadPaint)
        } else {
            canvas.drawLine(x1, y1, x2, y2, previewStrokePaint)
        }
        previewStrokePaint.pathEffect = null
        previewStrokePaint.strokeCap = Paint.Cap.ROUND

        drawCurveEndpointHandle(canvas, x1, y1, active = dragMode == DragMode.SEGMENT_END_START)
        drawCurveEndpointHandle(canvas, x2, y2, active = dragMode == DragMode.SEGMENT_END_END)
    }

    private fun drawLiveAxesEdit(canvas: Canvas) {
        val axes = liveEditedAxes ?: selectedEditableAxes ?: return
        val shape = selectedShapeIndices.firstOrNull()?.let { allShapes.getOrNull(it) } ?: return
        if (!curveBendLiftedSurface) {
            val oldScreen = toScreenRect(selectionPageBounds)
            oldScreen.inset(-8f, -8f)
            canvas.drawRect(oldScreen, maskWhitePaint)
        }
        val displayColor = StrokeColor.toEinkDisplayColor(
            shape.strokeColor,
            shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE,
        )
        val sw = max(2.5f, shape.renderStrokeWidth * viewport.scale)
        previewStrokePaint.color = displayColor
        previewStrokePaint.strokeWidth = sw
        curveArrowHeadPaint.color = displayColor
        if (ShapeTexture.isDashed(shape.texture)) {
            previewStrokePaint.strokeCap = Paint.Cap.BUTT
            previewStrokePaint.pathEffect = DashPathEffect(
                floatArrayOf(max(12f, sw * 4.0f), max(8f, sw * 2.8f)),
                0f,
            )
        } else {
            previewStrokePaint.strokeCap = Paint.Cap.ROUND
            previewStrokePaint.pathEffect = null
        }

        val yPosLen = hypot(axes.yPosTip.x - axes.origin.x, axes.yPosTip.y - axes.origin.y).coerceAtLeast(24f)
        val xPosLen = hypot(axes.xPosTip.x - axes.origin.x, axes.xPosTip.y - axes.origin.y).coerceAtLeast(24f)
        val yHead = AutoShapeRecognizer.computeArrowHead(
            axes.yPosTip.x - axes.origin.x,
            axes.yPosTip.y - axes.origin.y,
            axes.yPosTip.x,
            axes.yPosTip.y,
            yPosLen,
        )
        val xHead = AutoShapeRecognizer.computeArrowHead(
            axes.xPosTip.x - axes.origin.x,
            axes.xPosTip.y - axes.origin.y,
            axes.xPosTip.x,
            axes.xPosTip.y,
            xPosLen,
        )
        canvas.drawLine(
            toScreenX(yHead.baseCenter.x),
            toScreenY(yHead.baseCenter.y),
            toScreenX(axes.yNegEnd.x),
            toScreenY(axes.yNegEnd.y),
            previewStrokePaint,
        )
        canvas.drawLine(
            toScreenX(axes.xNegEnd.x),
            toScreenY(axes.xNegEnd.y),
            toScreenX(xHead.baseCenter.x),
            toScreenY(xHead.baseCenter.y),
            previewStrokePaint,
        )
        fun fillHead(head: AutoShapeRecognizer.ArrowHeadGeometry) {
            curveArrowHeadPath.rewind()
            curveArrowHeadPath.moveTo(toScreenX(head.tip.x), toScreenY(head.tip.y))
            curveArrowHeadPath.lineTo(toScreenX(head.leftWing.x), toScreenY(head.leftWing.y))
            curveArrowHeadPath.lineTo(toScreenX(head.rightWing.x), toScreenY(head.rightWing.y))
            curveArrowHeadPath.close()
            canvas.drawPath(curveArrowHeadPath, curveArrowHeadPaint)
        }
        fillHead(yHead)
        fillHead(xHead)
        previewStrokePaint.pathEffect = null
        previewStrokePaint.strokeCap = Paint.Cap.ROUND

        drawCurveEndpointHandle(canvas, toScreenX(axes.yPosTip.x), toScreenY(axes.yPosTip.y), active = activeAxesHandle == AutoShapeRecognizer.AxesHandleKind.Y_POS)
        drawCurveEndpointHandle(canvas, toScreenX(axes.xPosTip.x), toScreenY(axes.xPosTip.y), active = activeAxesHandle == AutoShapeRecognizer.AxesHandleKind.X_POS)
        if (hypot(axes.yNegEnd.x - axes.origin.x, axes.yNegEnd.y - axes.origin.y) > 12f || activeAxesHandle == AutoShapeRecognizer.AxesHandleKind.Y_NEG) {
            drawCurveEndpointHandle(canvas, toScreenX(axes.yNegEnd.x), toScreenY(axes.yNegEnd.y), active = activeAxesHandle == AutoShapeRecognizer.AxesHandleKind.Y_NEG)
        }
        if (hypot(axes.xNegEnd.x - axes.origin.x, axes.xNegEnd.y - axes.origin.y) > 12f || activeAxesHandle == AutoShapeRecognizer.AxesHandleKind.X_NEG) {
            drawCurveEndpointHandle(canvas, toScreenX(axes.xNegEnd.x), toScreenY(axes.xNegEnd.y), active = activeAxesHandle == AutoShapeRecognizer.AxesHandleKind.X_NEG)
        }
        drawCurveBendHandle(canvas, toScreenX(axes.origin.x), toScreenY(axes.origin.y))
    }

    private fun drawCurveEndpointHandle(canvas: Canvas, cx: Float, cy: Float, active: Boolean) {
        if (active) {
            canvas.drawCircle(cx, cy, 12f, rotateDotPaint)
            canvas.drawCircle(cx, cy, 4.5f, rotateHandleFill)
        } else {
            canvas.drawCircle(cx, cy, 11f, rotateHandleFill)
            canvas.drawCircle(cx, cy, 11f, rotateHandleStroke)
            canvas.drawCircle(cx, cy, 4.0f, rotateDotPaint)
        }
    }

    private fun drawCurveBendHandle(canvas: Canvas, cx: Float, cy: Float) {
        val radius = 13f
        canvas.drawCircle(cx, cy, radius, rotateHandleFill)
        canvas.drawCircle(cx, cy, radius, rotateHandleStroke)
        val d = 5.5f
        bendDiamondPath.rewind()
        bendDiamondPath.moveTo(cx, cy - d)
        bendDiamondPath.lineTo(cx + d, cy)
        bendDiamondPath.lineTo(cx, cy + d)
        bendDiamondPath.lineTo(cx - d, cy)
        bendDiamondPath.close()
        canvas.drawPath(bendDiamondPath, rotateDotPaint)
    }

    private fun drawLiveCurveBend(canvas: Canvas) {
        val curve = selectedEditableCurve ?: return
        val shape = selectedShapeIndices.firstOrNull()?.let { allShapes.getOrNull(it) } ?: return
        if (!curveBendLiftedSurface) {
            val oldScreen = toScreenRect(selectionPageBounds)
            oldScreen.inset(-8f, -8f)
            canvas.drawRect(oldScreen, maskWhitePaint)
        }
        val p0 = AutoShapeRecognizer.Pt(liveCurveP0X, liveCurveP0Y)
        val p1 = AutoShapeRecognizer.Pt(liveCurveP1X, liveCurveP1Y)
        val pc = AutoShapeRecognizer.Pt(liveCurvePcX, liveCurvePcY)
        val apex = AutoShapeRecognizer.Pt(
            0.25f * p0.x + 0.50f * pc.x + 0.25f * p1.x,
            0.25f * p0.y + 0.50f * pc.y + 0.25f * p1.y,
        )

        val displayColor = StrokeColor.toEinkDisplayColor(
            shape.strokeColor,
            shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE,
        )
        val sw = max(2.5f, shape.renderStrokeWidth * viewport.scale)
        previewStrokePaint.color = displayColor
        previewStrokePaint.strokeWidth = sw
        curveArrowHeadPaint.color = displayColor
        if (ShapeTexture.isDashed(shape.texture)) {
            previewStrokePaint.strokeCap = Paint.Cap.BUTT
            previewStrokePaint.pathEffect = DashPathEffect(
                floatArrayOf(max(12f, sw * 4.0f), max(8f, sw * 2.8f)),
                0f,
            )
        } else {
            previewStrokePaint.strokeCap = Paint.Cap.ROUND
            previewStrokePaint.pathEffect = null
        }

        val p0x = toScreenX(p0.x)
        val p0y = toScreenY(p0.y)
        val p1x = toScreenX(p1.x)
        val p1y = toScreenY(p1.y)

        // Subtle dashed chord guide connecting endpoints while bending or adjusting endpoints
        canvas.drawLine(p0x, p0y, p1x, p1y, ovalGuideDashPaint)

        if (curve.hasArrowHead) {
            val head = AutoShapeRecognizer.computeCurvedArrowHead(p0, pc, p1)
            val headLen = hypot(head.tip.x - head.baseCenter.x, head.tip.y - head.baseCenter.y)
            val fullPts = AutoShapeRecognizer.sampleQuadBezier(p0, pc, p1)
            var stopIdx = fullPts.lastIndex
            while (stopIdx > 1 && hypot(fullPts[stopIdx].x - p1.x, fullPts[stopIdx].y - p1.y) < headLen * 0.96f) {
                stopIdx--
            }
            if (stopIdx >= 1) {
                curvePreviewPath.rewind()
                curvePreviewPath.moveTo(toScreenX(fullPts[0].x), toScreenY(fullPts[0].y))
                for (i in 1..stopIdx) {
                    curvePreviewPath.lineTo(toScreenX(fullPts[i].x), toScreenY(fullPts[i].y))
                }
                curvePreviewPath.lineTo(toScreenX(head.baseCenter.x), toScreenY(head.baseCenter.y))
                canvas.drawPath(curvePreviewPath, previewStrokePaint)
            }
            curveArrowHeadPath.rewind()
            curveArrowHeadPath.moveTo(toScreenX(head.tip.x), toScreenY(head.tip.y))
            curveArrowHeadPath.lineTo(toScreenX(head.leftWing.x), toScreenY(head.leftWing.y))
            curveArrowHeadPath.lineTo(toScreenX(head.rightWing.x), toScreenY(head.rightWing.y))
            curveArrowHeadPath.close()
            canvas.drawPath(curveArrowHeadPath, curveArrowHeadPaint)
        } else {
            curvePreviewPath.rewind()
            curvePreviewPath.moveTo(p0x, p0y)
            curvePreviewPath.quadTo(toScreenX(pc.x), toScreenY(pc.y), p1x, p1y)
            canvas.drawPath(curvePreviewPath, previewStrokePaint)
        }
        previewStrokePaint.pathEffect = null
        previewStrokePaint.strokeCap = Paint.Cap.ROUND

        drawCurveEndpointHandle(canvas, p0x, p0y, active = dragMode == DragMode.CURVE_END_START)
        drawCurveEndpointHandle(canvas, p1x, p1y, active = dragMode == DragMode.CURVE_END_END)
        drawCurveBendHandle(canvas, toScreenX(apex.x), toScreenY(apex.y))
    }

    private fun isResizeDragMode(mode: DragMode): Boolean = when (mode) {
        DragMode.RESIZE_TL, DragMode.RESIZE_TR, DragMode.RESIZE_BL, DragMode.RESIZE_BR,
        DragMode.RESIZE_TOP, DragMode.RESIZE_BOTTOM, DragMode.RESIZE_LEFT, DragMode.RESIZE_RIGHT,
        -> true
        else -> false
    }

    /**
     * When resizing or edge-stretching pure arrow/axes selections (no images, 1..6 strokes),
     * renders live vector shafts + constant-size filled arrowheads directly instead of scaling a
     * rasterized ghost bitmap so arrowheads never bloat, shrink, or distort even mid-drag.
     */
    private fun tryStartLiveVectorArrowResize(mode: DragMode): Boolean {
        if (!isResizeDragMode(mode)) return false
        if (selectedImageIds.isNotEmpty() || selectedShapeIndices.isEmpty() || selectedShapeIndices.size > 6) {
            return false
        }
        val detected = ArrayList<Pair<Shape, AutoShapeRecognizer.EditableArrowOrAxes>>(selectedShapeIndices.size)
        for (idx in selectedShapeIndices) {
            val shape = allShapes.getOrNull(idx) ?: return false
            val pts = shape.touchPointList?.points?.mapNotNull { p ->
                if (p != null) AutoShapeRecognizer.Pt(p.x, p.y) else null
            } ?: return false
            val geom = AutoShapeRecognizer.detectEditableArrowOrAxes(pts) ?: return false
            detected.add(shape to geom)
        }
        liveVectorArrowResizeItems.clear()
        liveVectorArrowResizeItems.addAll(detected)
        liveVectorArrowResizeActive = true
        liveVectorArrowResizeLiftedSurface = false
        lastGhostUpdateUptimeMs = 0L
        lastGhostAppliedScaleX = 1f
        lastGhostAppliedScaleY = 1f
        val liftCb = onLiftSelectionFromSurface
        if (liftCb != null) {
            val gen = ++dragSessionGen
            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
            val unselectedShapes = allShapes.filterIndexed { idx, _ -> idx !in selectedShapeIndices }
            val unselectedImgs = allImages.filter { it.id !in selectedImageIds }
            invalidate()
            liftCb.invoke(unselectedShapes, unselectedImgs) {
                if (gen == dragSessionGen && liveVectorArrowResizeActive) {
                    liveVectorArrowResizeLiftedSurface = true
                    invalidate()
                }
            }
        } else {
            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
            invalidate()
        }
        return true
    }

    private fun drawLiveVectorArrowResize(canvas: Canvas) {
        if (!liveVectorArrowResizeLiftedSurface) {
            val oldScreen = toScreenRect(selectionPageBounds)
            oldScreen.inset(-8f, -8f)
            canvas.drawRect(oldScreen, maskWhitePaint)
        }

        fun mapPt(p: AutoShapeRecognizer.Pt): AutoShapeRecognizer.Pt =
            AutoShapeRecognizer.Pt(transformX(p.x), transformY(p.y))

        fun drawFilledHead(head: AutoShapeRecognizer.ArrowHeadGeometry) {
            curveArrowHeadPath.rewind()
            curveArrowHeadPath.moveTo(toScreenX(head.tip.x), toScreenY(head.tip.y))
            curveArrowHeadPath.lineTo(toScreenX(head.leftWing.x), toScreenY(head.leftWing.y))
            curveArrowHeadPath.lineTo(toScreenX(head.rightWing.x), toScreenY(head.rightWing.y))
            curveArrowHeadPath.close()
            canvas.drawPath(curveArrowHeadPath, curveArrowHeadPaint)
        }

        for ((shape, geom) in liveVectorArrowResizeItems) {
            val displayColor = StrokeColor.toEinkDisplayColor(
                shape.strokeColor,
                shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE,
            )
            val sw = max(2.5f, shape.renderStrokeWidth * viewport.scale)
            previewStrokePaint.color = displayColor
            previewStrokePaint.strokeWidth = sw
            curveArrowHeadPaint.color = displayColor
            if (ShapeTexture.isDashed(shape.texture)) {
                previewStrokePaint.strokeCap = Paint.Cap.BUTT
                previewStrokePaint.pathEffect = DashPathEffect(
                    floatArrayOf(max(12f, sw * 4.0f), max(8f, sw * 2.8f)),
                    0f,
                )
            } else {
                previewStrokePaint.strokeCap = Paint.Cap.ROUND
                previewStrokePaint.pathEffect = null
            }

            when (geom) {
                is AutoShapeRecognizer.EditableArrowOrAxes.StraightArrow -> {
                    val tTail = mapPt(geom.tail)
                    val tTip = mapPt(geom.tip)
                    val head = AutoShapeRecognizer.computeArrowHead(tTail.x, tTail.y, tTip.x, tTip.y)
                    canvas.drawLine(
                        toScreenX(tTail.x),
                        toScreenY(tTail.y),
                        toScreenX(head.baseCenter.x),
                        toScreenY(head.baseCenter.y),
                        previewStrokePaint,
                    )
                    drawFilledHead(head)
                }

                is AutoShapeRecognizer.EditableArrowOrAxes.CurvedArrow -> {
                    val tP0 = mapPt(geom.p0)
                    val tPc = mapPt(geom.pc)
                    val tP1 = mapPt(geom.p1)
                    val head = AutoShapeRecognizer.computeCurvedArrowHead(tP0, tPc, tP1)
                    val headLen = hypot(head.tip.x - head.baseCenter.x, head.tip.y - head.baseCenter.y)
                    val fullPts = AutoShapeRecognizer.sampleQuadBezier(tP0, tPc, tP1)
                    var stopIdx = fullPts.lastIndex
                    while (stopIdx > 1 && hypot(fullPts[stopIdx].x - tP1.x, fullPts[stopIdx].y - tP1.y) < headLen * 0.96f) {
                        stopIdx--
                    }
                    if (stopIdx >= 1) {
                        curvePreviewPath.rewind()
                        curvePreviewPath.moveTo(toScreenX(fullPts[0].x), toScreenY(fullPts[0].y))
                        for (i in 1..stopIdx) {
                            curvePreviewPath.lineTo(toScreenX(fullPts[i].x), toScreenY(fullPts[i].y))
                        }
                        curvePreviewPath.lineTo(toScreenX(head.baseCenter.x), toScreenY(head.baseCenter.y))
                        canvas.drawPath(curvePreviewPath, previewStrokePaint)
                    }
                    drawFilledHead(head)
                }

                is AutoShapeRecognizer.EditableArrowOrAxes.CoordinateAxes -> {
                    val tOrig = mapPt(geom.origin)
                    val tYTip = mapPt(geom.yPosTip)
                    val tYNeg = mapPt(geom.yNegEnd)
                    val tXTip = mapPt(geom.xPosTip)
                    val tXNeg = mapPt(geom.xNegEnd)
                    val yPosLen = hypot(tYTip.x - tOrig.x, tYTip.y - tOrig.y).coerceAtLeast(24f)
                    val xPosLen = hypot(tXTip.x - tOrig.x, tXTip.y - tOrig.y).coerceAtLeast(24f)
                    val yHead = AutoShapeRecognizer.computeArrowHead(
                        tYTip.x - tOrig.x,
                        tYTip.y - tOrig.y,
                        tYTip.x,
                        tYTip.y,
                        yPosLen,
                    )
                    val xHead = AutoShapeRecognizer.computeArrowHead(
                        tXTip.x - tOrig.x,
                        tXTip.y - tOrig.y,
                        tXTip.x,
                        tXTip.y,
                        xPosLen,
                    )
                    canvas.drawLine(
                        toScreenX(yHead.baseCenter.x),
                        toScreenY(yHead.baseCenter.y),
                        toScreenX(tYNeg.x),
                        toScreenY(tYNeg.y),
                        previewStrokePaint,
                    )
                    canvas.drawLine(
                        toScreenX(tXNeg.x),
                        toScreenY(tXNeg.y),
                        toScreenX(xHead.baseCenter.x),
                        toScreenY(xHead.baseCenter.y),
                        previewStrokePaint,
                    )
                    drawFilledHead(yHead)
                    drawFilledHead(xHead)
                }
            }
        }
        previewStrokePaint.pathEffect = null
        previewStrokePaint.strokeCap = Paint.Cap.ROUND

        val displayPageRect = transformRect(selectionPageBounds)
        val screenBox = toScreenRect(displayPageRect)
        screenBox.inset(-6f, -6f)
        canvas.drawRect(screenBox, previewBoxPaint)
        val isEdgeStretch = dragMode == DragMode.RESIZE_TOP ||
            dragMode == DragMode.RESIZE_BOTTOM ||
            dragMode == DragMode.RESIZE_LEFT ||
            dragMode == DragMode.RESIZE_RIGHT
        if (!isEdgeStretch) {
            val r = HANDLE_HALF
            drawHandle(canvas, screenBox.left, screenBox.top, r)
            drawHandle(canvas, screenBox.right, screenBox.top, r)
            drawHandle(canvas, screenBox.left, screenBox.bottom, r)
            drawHandle(canvas, screenBox.right, screenBox.bottom, r)
        }
    }

    private fun computeRotateHandleCenter(screenBox: RectF): Pair<Float, Float> {
        val cx = screenBox.centerX()
        val cy = if (screenBox.top >= ROTATE_HANDLE_TOP_CLEARANCE_PX) {
            screenBox.top - ROTATE_HANDLE_OFFSET_PX
        } else {
            screenBox.bottom + ROTATE_HANDLE_OFFSET_PX
        }
        return cx to cy
    }

    private fun drawRotateHandle(
        canvas: Canvas,
        screenBox: RectF,
        hasTopBottomEdgeHandles: Boolean = false,
    ) {
        val (rx, ry) = computeRotateHandleCenter(screenBox)
        val pillOffset = if (hasTopBottomEdgeHandles) EDGE_HANDLE_THICK_HALF else 0f
        val stemStartY = if (ry < screenBox.top) {
            screenBox.top - pillOffset
        } else {
            screenBox.bottom + pillOffset
        }
        val stemEndY = if (ry < screenBox.top) {
            ry + ROTATE_HANDLE_RADIUS
        } else {
            ry - ROTATE_HANDLE_RADIUS
        }
        canvas.drawLine(rx, stemStartY, rx, stemEndY, rotateHandleStroke)
        canvas.drawCircle(rx, ry, ROTATE_HANDLE_RADIUS, rotateHandleFill)
        canvas.drawCircle(rx, ry, ROTATE_HANDLE_RADIUS, rotateHandleStroke)
        // Crisp inner rotation arc + indicator dot so the handle is unmistakable on E-Ink
        val arcR = ROTATE_HANDLE_RADIUS * 0.52f
        val arcRect = RectF(rx - arcR, ry - arcR, rx + arcR, ry + arcR)
        canvas.drawArc(arcRect, -60f, 250f, false, rotateHandleStroke)
        canvas.drawCircle(rx + arcR * 0.7f, ry - arcR * 0.6f, 2.8f, rotateDotPaint)
    }

    private fun drawIdleModeHintPill(canvas: Canvas) {
        if (width <= 0) return
        val dp = resources.displayMetrics.density
        val label = when (inputMode) {
            LassoInputMode.RECTANGLE -> "Box Select  •  Drag a rectangle"
            LassoInputMode.PUSH_SPACE -> "Push Space  •  Drag down or up"
            LassoInputMode.FREEHAND -> return
        }
        modeBadgeTextPaint.textSize = 12f * dp
        val tw = modeBadgeTextPaint.measureText(label)
        val pillW = tw + 26f * dp
        val pillH = 28f * dp
        val cx = width * 0.5f
        val top = paneOriginY + 12f * dp
        val rect = RectF(cx - pillW * 0.5f, top, cx + pillW * 0.5f, top + pillH)
        canvas.drawRoundRect(rect, pillH * 0.5f, pillH * 0.5f, modeBadgeBgPaint)
        val fm = modeBadgeTextPaint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, cx, baseline, modeBadgeTextPaint)
    }

    private fun drawPushSpaceGuide(canvas: Canvas) {
        if (width <= 0) return
        val dp = resources.displayMetrics.density
        val wf = width.toFloat()
        val cutSy = toScreenY(pushCutPageY).coerceIn(0f, height.toFloat())
        val targetSy = toScreenY(pushCutPageY + liveTranslateY).coerceIn(0f, height.toFloat())

        if (abs(targetSy - cutSy) >= 2f) {
            val topBand = min(cutSy, targetSy)
            val botBand = max(cutSy, targetSy)
            canvas.drawRect(0f, topBand, wf, botBand, pushGapShadePaint)
            canvas.drawLine(0f, cutSy, wf, cutSy, pushCutLinePaint)
            canvas.drawLine(0f, targetSy, wf, targetSy, pushTargetLinePaint)
        } else {
            canvas.drawLine(0f, cutSy, wf, cutSy, pushCutLinePaint)
        }

        val label = if (pushNoItemsFeedback) {
            "No ink or images below line"
        } else {
            val deltaText = LassoTransformMath.formatPushSpaceDeltaLabel(liveTranslateY)
            "↕  $deltaText"
        }
        modeBadgeTextPaint.textSize = 12.5f * dp
        val tw = modeBadgeTextPaint.measureText(label)
        val pillW = tw + 24f * dp
        val pillH = 28f * dp
        val cx = wf * 0.5f
        val midY = ((cutSy + targetSy) * 0.5f).coerceIn(pillH, (height - pillH).coerceAtLeast(pillH))
        val rect = RectF(cx - pillW * 0.5f, midY - pillH * 0.5f, cx + pillW * 0.5f, midY + pillH * 0.5f)
        canvas.drawRoundRect(rect, pillH * 0.5f, pillH * 0.5f, modeBadgeBgPaint)
        val fm = modeBadgeTextPaint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, cx, baseline, modeBadgeTextPaint)
    }

    /**
     * Handles capacitive finger touch events forwarded from `surfaceView` while in Freehand Lasso
     * mode with no active selection (where this overlay stays GONE so Onyx's hardware raw drawing
     * layer stays armed at 0ms for BOTH stylus and finger!).
     *
     * Draws directly onto Onyx's hardware EPD handwriting overlay via `EpdController.moveTo /
     * quadTo / penUp` on a dedicated high-priority thread (identical to Onyx SDK's AppTouchRender)
     * for instant pen-like zero-latency response, then delivers the screen-space [TouchPointList]
     * via [onFingerLassoLoopCompleted] on finger lift.
     */
    fun handleExternalFreehandFingerTouch(event: MotionEvent): Boolean {
        if (isStylusOrEraserEvent(event)) return false
        val action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (isFingerBlockedByPalmOrStylus(event)) {
                    freehandIgnoringGesture = true
                    return true
                }
                freehandIgnoringGesture = false
                freehandPointerId = event.getPointerId(0)
                freehandStartTimeMs = event.eventTime
                dragMode = DragMode.DRAW_FREEHAND
                freehandScreenPath.reset()
                freehandScreenPoints.clear()
                val sx = event.x
                val sy = event.y
                freehandScreenPoints.add(TouchPoint(sx, sy, 0.5f, 1f, event.eventTime))
                lastFreehandScreenX = sx
                lastFreehandScreenY = sy

                val host = hardwareDrawHostView
                if (host != null) {
                    freehandUsedHardware = true
                    getOrCreateEpdFingerExecutor().execute {
                        runCatching {
                            EpdController.enablePost(host, 0)
                            EpdController.setStrokeStyle(TouchHelper.STROKE_STYLE_DASH)
                            EpdController.setStrokeColor(Color.BLACK)
                            EpdController.setStrokeWidth(PenConstant.DASH_STROKE_WIDTH)
                            EpdController.moveTo(host, sx, sy, PenConstant.DASH_STROKE_WIDTH)
                        }
                    }
                } else {
                    freehandUsedHardware = false
                    freehandScreenPath.moveTo(sx, sy)
                    lastGhostUpdateUptimeMs = 0L
                    visibility = VISIBLE
                    onFingerFreehandLoopStarted?.invoke()
                    runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (freehandIgnoringGesture || dragMode != DragMode.DRAW_FREEHAND) return true
                if (containsPalmContact(event)) {
                    freehandIgnoringGesture = true
                    abortFreehandFingerLoop()
                    return true
                }
                val idx = event.findPointerIndex(freehandPointerId)
                if (idx < 0) return true
                val minStep = if (freehandUsedHardware) FREEHAND_HW_MIN_STEP_PX else FREEHAND_MIN_STEP_PX
                val batchCoords = if (freehandUsedHardware) ArrayList<Float>((event.historySize + 1) * 2) else null
                var added = false
                for (h in 0 until event.historySize) {
                    val hx = event.getHistoricalX(idx, h)
                    val hy = event.getHistoricalY(idx, h)
                    if (hypot(hx - lastFreehandScreenX, hy - lastFreehandScreenY) >= minStep) {
                        freehandScreenPoints.add(TouchPoint(hx, hy, 0.5f, 1f, event.getHistoricalEventTime(h)))
                        if (batchCoords != null) {
                            batchCoords.add(hx)
                            batchCoords.add(hy)
                        } else {
                            freehandScreenPath.lineTo(hx, hy)
                        }
                        lastFreehandScreenX = hx
                        lastFreehandScreenY = hy
                        added = true
                    }
                }
                val ex = event.getX(idx)
                val ey = event.getY(idx)
                if (hypot(ex - lastFreehandScreenX, ey - lastFreehandScreenY) >= minStep) {
                    freehandScreenPoints.add(TouchPoint(ex, ey, 0.5f, 1f, event.eventTime))
                    if (batchCoords != null) {
                        batchCoords.add(ex)
                        batchCoords.add(ey)
                    } else {
                        freehandScreenPath.lineTo(ex, ey)
                    }
                    lastFreehandScreenX = ex
                    lastFreehandScreenY = ey
                    added = true
                }
                if (added) {
                    if (freehandUsedHardware) {
                        val host = hardwareDrawHostView
                        if (host != null && !batchCoords.isNullOrEmpty()) {
                            getOrCreateEpdFingerExecutor().execute {
                                runCatching {
                                    var i = 0
                                    while (i + 1 < batchCoords.size) {
                                        EpdController.quadTo(host, batchCoords[i], batchCoords[i + 1], UpdateMode.DU)
                                        i += 2
                                    }
                                }
                            }
                        }
                    } else {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS) {
                            lastGhostUpdateUptimeMs = now
                            invalidate()
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (!freehandIgnoringGesture &&
                    dragMode == DragMode.DRAW_FREEHAND &&
                    event.getPointerId(event.actionIndex) == freehandPointerId
                ) {
                    val idx = event.actionIndex
                    freehandIgnoringGesture = true
                    finishFreehandFingerLoop(event.getX(idx), event.getY(idx), event.eventTime)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (freehandIgnoringGesture) {
                    freehandIgnoringGesture = false
                    return true
                }
                if (dragMode == DragMode.DRAW_FREEHAND) {
                    val idx = event.findPointerIndex(freehandPointerId).takeIf { it >= 0 } ?: 0
                    finishFreehandFingerLoop(event.getX(idx), event.getY(idx), event.eventTime)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                freehandIgnoringGesture = false
                if (dragMode == DragMode.DRAW_FREEHAND) {
                    abortFreehandFingerLoop()
                }
                return true
            }
        }
        return true
    }

    private fun finishFreehandFingerLoop(endX: Float, endY: Float, eventTime: Long) {
        if (hypot(endX - lastFreehandScreenX, endY - lastFreehandScreenY) >= 1f) {
            freehandScreenPoints.add(TouchPoint(endX, endY, 0.5f, 1f, eventTime))
        }
        val tpl = TouchPointList()
        for (pt in freehandScreenPoints) {
            tpl.add(pt)
        }
        val usedHw = freehandUsedHardware
        val host = hardwareDrawHostView
        freehandUsedHardware = false
        freehandScreenPath.reset()
        freehandScreenPoints.clear()
        dragMode = DragMode.NONE
        freehandPointerId = MotionEvent.INVALID_POINTER_ID
        freehandStartTimeMs = 0L

        if (usedHw && host != null) {
            getOrCreateEpdFingerExecutor().execute {
                runCatching {
                    EpdController.quadTo(host, endX, endY, UpdateMode.DU)
                    EpdController.penUp()
                    EpdController.enablePost(host, 1)
                }
                post {
                    onFingerLassoLoopCompleted?.invoke(tpl)
                }
            }
        } else {
            exitTransientA2Flashless()
            invalidate()
            onFingerLassoLoopCompleted?.invoke(tpl)
        }
    }

    private fun abortFreehandFingerLoop() {
        val usedHw = freehandUsedHardware
        val host = hardwareDrawHostView
        freehandUsedHardware = false
        freehandScreenPath.reset()
        freehandScreenPoints.clear()
        dragMode = DragMode.NONE
        freehandPointerId = MotionEvent.INVALID_POINTER_ID
        freehandStartTimeMs = 0L

        if (usedHw && host != null) {
            getOrCreateEpdFingerExecutor().execute {
                runCatching {
                    EpdController.penUp()
                    EpdController.enablePost(host, 1)
                }
                post {
                    onFingerLassoLoopCancelled?.invoke()
                }
            }
        } else {
            runCatching { EpdController.clearTransientUpdate(false) }
            if (!hasActiveSelection() && inputMode == LassoInputMode.FREEHAND) {
                visibility = GONE
            }
            invalidate()
            onFingerLassoLoopCancelled?.invoke()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (outsideTapExitGate.pending) {
                    removeCallbacks(outsideTapFallbackRunnable)
                    if (outsideTapExitGate.onUpOrCancel()) {
                        ignoringCurrentGesture = false
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        activeDragIsFinger = false
                        fingerDragStartTimeMs = 0L
                        completeDeferredOutsideTapExit()
                        return true
                    }
                }
                val isFinger = isFingerTouch(event, 0)
                if (isFinger && isFingerBlockedByPalmOrStylus(event)) {
                    ignoringCurrentGesture = true
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    activeDragIsFinger = false
                    return true
                }
                ignoringCurrentGesture = false
                activePointerId = event.getPointerId(0)
                activeDragIsFinger = isFinger
                fingerDragStartTimeMs = if (isFinger) event.eventTime else 0L

                val sx = event.x
                val sy = event.y
                val px = toPageX(sx)
                val py = toPageY(sy)
                dragStartPageX = px
                dragStartPageY = py
                resetLiveTransform()
                pushNoItemsFeedback = false

                // If in Box Select or Push Space mode with no current selection, start that gesture directly!
                if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) {
                    if (inputMode == LassoInputMode.RECTANGLE) {
                        dragMode = DragMode.DRAW_BOX
                        boxDragStartScreenX = sx
                        boxDragStartScreenY = sy
                        boxDragCurScreenX = sx
                        boxDragCurScreenY = sy
                        lastGhostUpdateUptimeMs = 0L
                        runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                        invalidate()
                        return true
                    }
                    if (inputMode == LassoInputMode.PUSH_SPACE) {
                        pushCutPageY = py
                        val belowSummary = selectBelowY(py)
                        dragMode = DragMode.PUSH_SPACE
                        if (belowSummary.isEmpty) {
                            pushNoItemsFeedback = true
                            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                            invalidate()
                            return true
                        }
                        onDragActiveChanged?.invoke(true)
                        origBounds.set(selectionPageBounds)
                        anchorPageX = origBounds.centerX()
                        anchorPageY = origBounds.centerY()
                        livePivotX = anchorPageX
                        livePivotY = anchorPageY
                        val liftCb = onLiftSelectionFromSurface
                        if (liftCb != null && startFloatingGhostLayer()) {
                            floatingDragging = true
                            surfaceLiftedForDrag = false
                            val gen = ++dragSessionGen
                            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                            val unselectedShapes = allShapes.filterIndexed { idx, _ -> idx !in selectedShapeIndices }
                            val unselectedImgs = allImages.filter { it.id !in selectedImageIds }
                            invalidate()
                            liftCb.invoke(unselectedShapes, unselectedImgs) {
                                if (gen == dragSessionGen && floatingDragging) {
                                    surfaceLiftedForDrag = true
                                    invalidate()
                                }
                            }
                        } else {
                            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                            invalidate()
                        }
                        return true
                    }
                }

                // Priority hit-test for direct Curve / Straight Line-Arrow / Coordinate Axes handles (stylus only)
                if (!isFinger && !getSelectionSummary().isLockedSelection &&
                    tryStartDirectShapeHandleDrag(sx, sy)
                ) {
                    return true
                }

                val hitZone = hitTestSelection(sx, sy, allowResizeAndRotate = !isFinger)
                if (hitZone == LassoTransformMath.SelectionHitZone.BLOCKED_HANDLE) {
                    // Finger touched rotation or outer resize handle: stay selected without resizing/rotating
                    dragMode = DragMode.NONE
                    ignoringCurrentGesture = true
                    return true
                }
                val hit = mapHitZoneToDragMode(hitZone)
                if (hit != DragMode.NONE) {
                    if (getSelectionSummary().isLockedSelection) {
                        // Locked image cannot be dragged/resized/rotated — keep selected so user can tap Unlock
                        dragMode = DragMode.NONE
                        return true
                    }
                    dragMode = hit
                    onDragActiveChanged?.invoke(true)
                    origBounds.set(selectionPageBounds)
                    when (hit) {
                        DragMode.RESIZE_TL -> { anchorPageX = origBounds.right; anchorPageY = origBounds.bottom }
                        DragMode.RESIZE_TR -> { anchorPageX = origBounds.left; anchorPageY = origBounds.bottom }
                        DragMode.RESIZE_BL -> { anchorPageX = origBounds.right; anchorPageY = origBounds.top }
                        DragMode.RESIZE_BR -> { anchorPageX = origBounds.left; anchorPageY = origBounds.top }
                        DragMode.RESIZE_TOP -> { anchorPageX = origBounds.centerX(); anchorPageY = origBounds.bottom }
                        DragMode.RESIZE_BOTTOM -> { anchorPageX = origBounds.centerX(); anchorPageY = origBounds.top }
                        DragMode.RESIZE_LEFT -> { anchorPageX = origBounds.right; anchorPageY = origBounds.centerY() }
                        DragMode.RESIZE_RIGHT -> { anchorPageX = origBounds.left; anchorPageY = origBounds.centerY() }
                        DragMode.ROTATE -> {
                            anchorPageX = origBounds.centerX()
                            anchorPageY = origBounds.centerY()
                            rotateStartTouchAngleDeg = Math.toDegrees(
                                atan2((py - anchorPageY).toDouble(), (px - anchorPageX).toDouble()),
                            ).toFloat()
                        }
                        else -> { anchorPageX = origBounds.centerX(); anchorPageY = origBounds.centerY() }
                    }
                    livePivotX = anchorPageX
                    livePivotY = anchorPageY
                    if (!tryStartLiveVectorArrowResize(hit)) {
                        val liftCb = onLiftSelectionFromSurface
                        if (liftCb != null && startFloatingGhostLayer()) {
                            floatingDragging = true
                            surfaceLiftedForDrag = false
                            val gen = ++dragSessionGen
                            // Smooth high-quality A2 grayscale mode (~25-30 FPS, 3x smoother than DU4
                            // while preserving gray markers and avoiding harsh 1-bit ANIMATION_X smears!)
                            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                            val unselectedShapes = allShapes.filterIndexed { idx, _ -> idx !in selectedShapeIndices }
                            val unselectedImgs = allImages.filter { it.id !in selectedImageIds }
                            invalidate()
                            liftCb.invoke(unselectedShapes, unselectedImgs) {
                                if (gen == dragSessionGen && floatingDragging) {
                                    surfaceLiftedForDrag = true
                                    invalidate()
                                }
                            }
                        } else {
                            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                            invalidate()
                        }
                    }
                } else {
                    // Tapped outside active selection (lasso or image):
                    // Clear visual selection immediately for 0ms feedback, but keep this overlay
                    // intercepting touch until ACTION_UP so raw E-Ink drawing is never re-enabled
                    // while the stylus tip is still touching the glass (prevents stray ink dots!).
                    dragMode = DragMode.NONE
                    ignoringCurrentGesture = true
                    outsideTapExitGate.armOnDown(activePointerId)
                    removeCallbacks(outsideTapFallbackRunnable)
                    postDelayed(outsideTapFallbackRunnable, 320L)
                    selectedShapeIndices.clear()
                    selectedImageIds.clear()
                    selectionPageBounds.setEmpty()
                    selectedIsOval = false
                    selectedWaveGuide = null
                    selectedEditableCurve = null
                    selectedEditableSegment = null
                    selectedEditableAxes = null
                    activeAxesHandle = null
                    liveEditedAxes = null
                    notifySelection()
                    invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (ignoringCurrentGesture) return true
                if (activeDragIsFinger && containsPalmContact(event)) {
                    ignoringCurrentGesture = true
                    finishActiveTouchGesture(0f, 0f, commit = false)
                    return true
                }
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val sx = event.getX(idx)
                val sy = event.getY(idx)
                val px = toPageX(sx)
                val py = toPageY(sy)

                when (dragMode) {
                    DragMode.MOVE -> {
                        liveTranslateX = px - dragStartPageX
                        liveTranslateY = py - dragStartPageY
                        if (floatingDragging) {
                            val targetTx = liveTranslateX * viewport.scale
                            val targetTy = liveTranslateY * viewport.scale
                            val now = SystemClock.uptimeMillis()
                            val deltaMoved = hypot(targetTx - lastGhostAppliedTx, targetTy - lastGhostAppliedTy)
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS && deltaMoved >= 2f) {
                                lastGhostUpdateUptimeMs = now
                                lastGhostAppliedTx = targetTx
                                lastGhostAppliedTy = targetTy
                                dragGhostView?.let { g ->
                                    g.translationX = targetTx
                                    g.translationY = targetTy
                                }
                                if (!surfaceLiftedForDrag) invalidate()
                            }
                        } else {
                            invalidate()
                        }
                    }

                    DragMode.RESIZE_TL, DragMode.RESIZE_TR, DragMode.RESIZE_BL, DragMode.RESIZE_BR -> {
                        val origW = origBounds.width().coerceAtLeast(30f)
                        val origH = origBounds.height().coerceAtLeast(30f)
                        val curW = abs(px - anchorPageX).coerceAtLeast(36f)
                        val curH = abs(py - anchorPageY).coerceAtLeast(36f)
                        val uniform = max(curW / origW, curH / origH).coerceIn(0.2f, 5.0f)
                        liveScaleX = uniform
                        liveScaleY = uniform
                        if (liveVectorArrowResizeActive) {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS &&
                                (abs(uniform - lastGhostAppliedScaleX) >= 0.01f ||
                                    abs(uniform - lastGhostAppliedScaleY) >= 0.01f)
                            ) {
                                lastGhostUpdateUptimeMs = now
                                lastGhostAppliedScaleX = uniform
                                lastGhostAppliedScaleY = uniform
                                invalidate()
                            }
                        } else if (floatingDragging) {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS &&
                                (abs(uniform - lastGhostAppliedScaleX) >= 0.01f ||
                                    abs(uniform - lastGhostAppliedScaleY) >= 0.01f)
                            ) {
                                lastGhostUpdateUptimeMs = now
                                lastGhostAppliedScaleX = uniform
                                lastGhostAppliedScaleY = uniform
                                dragGhostView?.let { g ->
                                    g.scaleX = uniform
                                    g.scaleY = uniform
                                }
                                if (!surfaceLiftedForDrag) invalidate()
                            }
                        } else {
                            invalidate()
                        }
                    }

                    DragMode.RESIZE_TOP, DragMode.RESIZE_BOTTOM, DragMode.RESIZE_LEFT, DragMode.RESIZE_RIGHT -> {
                        val zone = when (dragMode) {
                            DragMode.RESIZE_TOP -> LassoTransformMath.SelectionHitZone.RESIZE_TOP
                            DragMode.RESIZE_BOTTOM -> LassoTransformMath.SelectionHitZone.RESIZE_BOTTOM
                            DragMode.RESIZE_LEFT -> LassoTransformMath.SelectionHitZone.RESIZE_LEFT
                            else -> LassoTransformMath.SelectionHitZone.RESIZE_RIGHT
                        }
                        val (sxScale, syScale) = LassoTransformMath.computeEdgeStretchScale(
                            zone = zone,
                            pointerPageX = px,
                            pointerPageY = py,
                            origLeft = origBounds.left,
                            origTop = origBounds.top,
                            origRight = origBounds.right,
                            origBottom = origBounds.bottom,
                        )
                        liveScaleX = sxScale
                        liveScaleY = syScale
                        if (liveVectorArrowResizeActive) {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS &&
                                (abs(sxScale - lastGhostAppliedScaleX) >= 0.01f ||
                                    abs(syScale - lastGhostAppliedScaleY) >= 0.01f)
                            ) {
                                lastGhostUpdateUptimeMs = now
                                lastGhostAppliedScaleX = sxScale
                                lastGhostAppliedScaleY = syScale
                                invalidate()
                            }
                        } else if (floatingDragging) {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS &&
                                (abs(sxScale - lastGhostAppliedScaleX) >= 0.01f ||
                                    abs(syScale - lastGhostAppliedScaleY) >= 0.01f)
                            ) {
                                lastGhostUpdateUptimeMs = now
                                lastGhostAppliedScaleX = sxScale
                                lastGhostAppliedScaleY = syScale
                                dragGhostView?.let { g ->
                                    g.scaleX = sxScale
                                    g.scaleY = syScale
                                }
                                if (!surfaceLiftedForDrag) invalidate()
                            }
                        } else {
                            invalidate()
                        }
                    }

                    DragMode.ROTATE -> {
                        val curAngle = Math.toDegrees(
                            atan2((py - anchorPageY).toDouble(), (px - anchorPageX).toDouble()),
                        ).toFloat()
                        val snapped = LassoTransformMath.snapRotationAngle(
                            curAngle - rotateStartTouchAngleDeg,
                            ROTATE_SNAP_THRESHOLD_DEG,
                        )
                        liveRotationDeg = snapped
                        if (floatingDragging) {
                            val now = SystemClock.uptimeMillis()
                            val hitCardinal = snapped != lastGhostAppliedRot &&
                                (snapped == 0f || snapped == 90f || snapped == -90f || snapped == 180f)
                            if (hitCardinal ||
                                (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS &&
                                    abs(snapped - lastGhostAppliedRot) >= 1.2f)
                            ) {
                                lastGhostUpdateUptimeMs = now
                                lastGhostAppliedRot = snapped
                                dragGhostView?.let { g ->
                                    g.rotation = snapped
                                }
                                if (!surfaceLiftedForDrag) invalidate()
                            }
                        } else {
                            invalidate()
                        }
                    }

                    DragMode.DRAW_BOX -> {
                        boxDragCurScreenX = sx
                        boxDragCurScreenY = sy
                        val now = SystemClock.uptimeMillis()
                        if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS) {
                            lastGhostUpdateUptimeMs = now
                            invalidate()
                        }
                    }

                    DragMode.PUSH_SPACE -> {
                        if (pushNoItemsFeedback) return true
                        liveTranslateX = 0f
                        liveTranslateY = py - dragStartPageY
                        if (floatingDragging) {
                            val targetTy = liveTranslateY * viewport.scale
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS &&
                                abs(targetTy - lastGhostAppliedTy) >= 2f
                            ) {
                                lastGhostUpdateUptimeMs = now
                                lastGhostAppliedTy = targetTy
                                dragGhostView?.let { g ->
                                    g.translationX = 0f
                                    g.translationY = targetTy
                                }
                                invalidate()
                            }
                        } else {
                            invalidate()
                        }
                    }

                    DragMode.BEND_CURVE -> {
                        val curve = selectedEditableCurve
                        if (curve != null) {
                            val newPc = AutoShapeRecognizer.computeControlPointForApex(
                                curve.p0,
                                curve.p1,
                                AutoShapeRecognizer.Pt(px, py),
                            )
                            if (hypot(newPc.x - curve.pc.x, newPc.y - curve.pc.y) >= 3f) {
                                curveBendMoved = true
                            }
                            liveCurveP0X = curve.p0.x
                            liveCurveP0Y = curve.p0.y
                            liveCurvePcX = newPc.x
                            liveCurvePcY = newPc.y
                            liveCurveP1X = curve.p1.x
                            liveCurveP1Y = curve.p1.y
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS) {
                                lastGhostUpdateUptimeMs = now
                                invalidate()
                            }
                        }
                    }

                    DragMode.CURVE_END_START, DragMode.CURVE_END_END -> {
                        val curve = selectedEditableCurve
                        if (curve != null) {
                            val moveStart = dragMode == DragMode.CURVE_END_START
                            val (newP0, newPc, newP1) = AutoShapeRecognizer.moveCurveEndpoint(
                                p0 = curve.p0,
                                pc = curve.pc,
                                p1 = curve.p1,
                                moveStart = moveStart,
                                targetPt = AutoShapeRecognizer.Pt(px, py),
                            )
                            val origEnd = if (moveStart) curve.p0 else curve.p1
                            val movedEnd = if (moveStart) newP0 else newP1
                            if (hypot(movedEnd.x - origEnd.x, movedEnd.y - origEnd.y) >= 3f) {
                                curveBendMoved = true
                            }
                            liveCurveP0X = newP0.x
                            liveCurveP0Y = newP0.y
                            liveCurvePcX = newPc.x
                            liveCurvePcY = newPc.y
                            liveCurveP1X = newP1.x
                            liveCurveP1Y = newP1.y
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS) {
                                lastGhostUpdateUptimeMs = now
                                invalidate()
                            }
                        }
                    }

                    DragMode.SEGMENT_END_START, DragMode.SEGMENT_END_END -> {
                        val seg = selectedEditableSegment
                        if (seg != null) {
                            val moveStart = dragMode == DragMode.SEGMENT_END_START
                            val pinned = if (moveStart) seg.end else seg.start
                            val origMoved = if (moveStart) seg.start else seg.end
                            val snapped = AutoShapeRecognizer.snapStraightSegmentEndpoint(
                                pinned = pinned,
                                rawTarget = AutoShapeRecognizer.Pt(px, py),
                            )
                            if (hypot(snapped.x - origMoved.x, snapped.y - origMoved.y) >= 3f) {
                                curveBendMoved = true
                            }
                            if (moveStart) {
                                liveSegStartX = snapped.x
                                liveSegStartY = snapped.y
                                liveSegEndX = seg.end.x
                                liveSegEndY = seg.end.y
                            } else {
                                liveSegStartX = seg.start.x
                                liveSegStartY = seg.start.y
                                liveSegEndX = snapped.x
                                liveSegEndY = snapped.y
                            }
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS) {
                                lastGhostUpdateUptimeMs = now
                                invalidate()
                            }
                        }
                    }

                    DragMode.AXES_HANDLE -> {
                        val axes = selectedEditableAxes
                        val handle = activeAxesHandle
                        if (axes != null && handle != null) {
                            val updated = AutoShapeRecognizer.adjustCoordinateAxesHandle(
                                axes = axes,
                                handle = handle,
                                targetPt = AutoShapeRecognizer.Pt(px, py),
                            )
                            val changed = hypot(updated.origin.x - axes.origin.x, updated.origin.y - axes.origin.y) >= 3f ||
                                hypot(updated.yPosTip.x - axes.yPosTip.x, updated.yPosTip.y - axes.yPosTip.y) >= 3f ||
                                hypot(updated.yNegEnd.x - axes.yNegEnd.x, updated.yNegEnd.y - axes.yNegEnd.y) >= 3f ||
                                hypot(updated.xPosTip.x - axes.xPosTip.x, updated.xPosTip.y - axes.xPosTip.y) >= 3f ||
                                hypot(updated.xNegEnd.x - axes.xNegEnd.x, updated.xNegEnd.y - axes.xNegEnd.y) >= 3f
                            if (changed) curveBendMoved = true
                            liveEditedAxes = updated
                            val now = SystemClock.uptimeMillis()
                            if (now - lastGhostUpdateUptimeMs >= GHOST_MOVE_INTERVAL_MS) {
                                lastGhostUpdateUptimeMs = now
                                invalidate()
                            }
                        }
                    }

                    DragMode.DRAW_FREEHAND, DragMode.NONE -> Unit
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (outsideTapExitGate.onPointerUp(liftedId)) {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    activeDragIsFinger = false
                    fingerDragStartTimeMs = 0L
                    completeDeferredOutsideTapExit()
                    return true
                }
                if (!ignoringCurrentGesture && liftedId == activePointerId) {
                    val idx = event.actionIndex
                    ignoringCurrentGesture = true
                    finishActiveTouchGesture(event.getX(idx), event.getY(idx), commit = true)
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    activeDragIsFinger = false
                    fingerDragStartTimeMs = 0L
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val commit = action == MotionEvent.ACTION_UP
                if (ignoringCurrentGesture) {
                    ignoringCurrentGesture = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    activeDragIsFinger = false
                    fingerDragStartTimeMs = 0L
                    if (outsideTapExitGate.onUpOrCancel()) {
                        completeDeferredOutsideTapExit()
                    }
                    return true
                }
                val idx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                finishActiveTouchGesture(event.getX(idx), event.getY(idx), commit = commit)
                activePointerId = MotionEvent.INVALID_POINTER_ID
                activeDragIsFinger = false
                fingerDragStartTimeMs = 0L
            }
        }
        return true
    }

    private fun completeDeferredOutsideTapExit() {
        removeCallbacks(outsideTapFallbackRunnable)
        visibility = GONE
        if (onOutsideTapExitToNormal != null) {
            onOutsideTapExitToNormal?.invoke()
        } else {
            onDeselectedToDrawLoop?.invoke()
        }
    }

    private fun exitTransientA2Flashless() {
        runCatching { EpdController.clearTransientUpdate(true) }
    }

    private fun finishActiveTouchGesture(sx: Float, sy: Float, commit: Boolean) {
        val px = toPageX(sx)
        val py = toPageY(sy)
        val prevDragMode = dragMode
        if (prevDragMode == DragMode.DRAW_BOX) {
            dragMode = DragMode.NONE
            exitTransientA2Flashless()
            if (commit) {
                val bw = abs(sx - boxDragStartScreenX)
                val bh = abs(sy - boxDragStartScreenY)
                if (bw < 24f && bh < 24f) {
                    selectSingleTapAt(px, py)
                } else {
                    val pRect = RectF(
                        min(dragStartPageX, px),
                        min(dragStartPageY, py),
                        max(dragStartPageX, px),
                        max(dragStartPageY, py),
                    )
                    selectInsideRectangle(pRect)
                }
            } else {
                invalidate()
            }
            return
        }

        if (isDirectShapeEditDragMode(prevDragMode)) {
            dragMode = DragMode.NONE
            val didMove = commit && curveBendMoved
            val wasLifted = curveBendLiftedSurface
            val finalAxes = liveEditedAxes
            curveBendMoved = false
            curveBendLiftedSurface = false
            activeAxesHandle = null
            liveEditedAxes = null
            val committed = if (didMove) {
                when {
                    isCurveEditDragMode(prevDragMode) && selectedEditableCurve != null -> {
                        commitCurveEdit(
                            newP0 = AutoShapeRecognizer.Pt(liveCurveP0X, liveCurveP0Y),
                            newPc = AutoShapeRecognizer.Pt(liveCurvePcX, liveCurvePcY),
                            newP1 = AutoShapeRecognizer.Pt(liveCurveP1X, liveCurveP1Y),
                            hasArrowHead = selectedEditableCurve!!.hasArrowHead,
                        )
                        true
                    }
                    isSegmentEditDragMode(prevDragMode) && selectedEditableSegment != null -> {
                        commitStraightSegmentEdit(
                            newStart = AutoShapeRecognizer.Pt(liveSegStartX, liveSegStartY),
                            newEnd = AutoShapeRecognizer.Pt(liveSegEndX, liveSegEndY),
                            hasArrowHead = selectedEditableSegment!!.hasArrowHead,
                        )
                        true
                    }
                    prevDragMode == DragMode.AXES_HANDLE && finalAxes != null -> {
                        commitCoordinateAxesEdit(finalAxes)
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
            if (committed) {
                onDragActiveChanged?.invoke(false)
            } else {
                if (wasLifted) {
                    val restoreCb = onRestoreSurfaceAfterNoOpDrag
                    if (restoreCb != null) {
                        restoreCb.invoke {
                            invalidate()
                            onDragActiveChanged?.invoke(false)
                        }
                    } else {
                        exitTransientA2Flashless()
                        invalidate()
                        onDragActiveChanged?.invoke(false)
                    }
                } else {
                    exitTransientA2Flashless()
                    invalidate()
                    onDragActiveChanged?.invoke(false)
                }
            }
            return
        }

        if (prevDragMode == DragMode.PUSH_SPACE) {
            val wasFloating = floatingDragging
            val wasEmpty = pushNoItemsFeedback
            val dy = liveTranslateY
            val movedCount = selectedShapeIndices.size + selectedImageIds.size
            dragMode = DragMode.NONE
            pushNoItemsFeedback = false

            if (wasEmpty) {
                exitTransientA2Flashless()
                invalidate()
                if (commit) {
                    onPushSpaceCompleted?.invoke(0, 0f)
                }
                return
            }

            if (wasFloating) {
                dragGhostView?.let { g ->
                    g.translationX = 0f
                    g.translationY = dy * viewport.scale
                }
            } else {
                exitTransientA2Flashless()
            }

            if (commit && abs(dy) >= 8f) {
                commitLiveTransform()
                // Deselect after clean vertical space push so user sees the opened blank area cleanly
                selectedShapeIndices.clear()
                selectedImageIds.clear()
                selectionPageBounds.setEmpty()
                notifySelection()
                if (!wasFloating) invalidate()
                onDragActiveChanged?.invoke(false)
                onPushSpaceCompleted?.invoke(movedCount, dy)
            } else {
                // Quick tap without vertical drag (or cancelled gesture) -> restore cleanly
                resetLiveTransform()
                if (!commit) {
                    selectedShapeIndices.clear()
                    selectedImageIds.clear()
                    selectionPageBounds.setEmpty()
                    notifySelection()
                }
                if (wasFloating) {
                    val restoreCb = onRestoreSurfaceAfterNoOpDrag
                    if (restoreCb != null) {
                        restoreCb.invoke {
                            finishFloatingDragCleanup()
                            onDragActiveChanged?.invoke(false)
                        }
                    } else {
                        finishFloatingDragCleanup()
                        exitTransientA2Flashless()
                        onDragActiveChanged?.invoke(false)
                    }
                } else {
                    onDragActiveChanged?.invoke(false)
                    invalidate()
                }
            }
            return
        }

        val wasFloating = floatingDragging
        val wasVectorArrowResize = liveVectorArrowResizeActive
        val wasVectorArrowLifted = liveVectorArrowResizeLiftedSurface
        liveVectorArrowResizeActive = false
        liveVectorArrowResizeLiftedSurface = false
        liveVectorArrowResizeItems.clear()
        val activeDrag = prevDragMode != DragMode.NONE
        val moved = commit && activeDrag && hasActiveLiveTransform()
        dragMode = DragMode.NONE

        if (!commit) {
            resetLiveTransform()
        }

        if (wasFloating) {
            // Snap ghost to exact final coordinates/angle right before committing
            dragGhostView?.let { g ->
                g.translationX = liveTranslateX * viewport.scale
                g.translationY = liveTranslateY * viewport.scale
                g.scaleX = liveScaleX
                g.scaleY = liveScaleY
                g.rotation = liveRotationDeg
            }
        } else if (activeDrag && !wasVectorArrowResize) {
            exitTransientA2Flashless()
        }

        if (moved) {
            commitLiveTransform()
            if (!wasFloating) {
                invalidate()
            }
            onDragActiveChanged?.invoke(false)
        } else if (wasFloating) {
            val restoreCb = onRestoreSurfaceAfterNoOpDrag
            if (restoreCb != null) {
                restoreCb.invoke {
                    finishFloatingDragCleanup()
                    onDragActiveChanged?.invoke(false)
                }
            } else {
                finishFloatingDragCleanup()
                exitTransientA2Flashless()
                onDragActiveChanged?.invoke(false)
            }
        } else if (wasVectorArrowResize && wasVectorArrowLifted) {
            val restoreCb = onRestoreSurfaceAfterNoOpDrag
            if (restoreCb != null) {
                restoreCb.invoke {
                    invalidate()
                    onDragActiveChanged?.invoke(false)
                }
            } else {
                exitTransientA2Flashless()
                invalidate()
                onDragActiveChanged?.invoke(false)
            }
        } else {
            if (wasVectorArrowResize) {
                exitTransientA2Flashless()
            }
            if (activeDrag) onDragActiveChanged?.invoke(false)
            invalidate()
        }
    }

    private fun isStylusOrEraserEvent(event: MotionEvent): Boolean {
        for (i in 0 until event.pointerCount) {
            val tool = event.getToolType(i)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) {
                return true
            }
        }
        return false
    }

    private fun isFingerTouch(event: MotionEvent, pointerIndex: Int = 0): Boolean {
        if (pointerIndex !in 0 until event.pointerCount) return false
        val tool = event.getToolType(pointerIndex)
        return tool != MotionEvent.TOOL_TYPE_STYLUS && tool != MotionEvent.TOOL_TYPE_ERASER
    }

    private fun containsPalmContact(event: MotionEvent): Boolean {
        val flags = event.flags
        for (i in 0 until event.pointerCount) {
            if (PalmRejectionGuard.isPalmPointer(
                    toolType = event.getToolType(i),
                    eventFlags = flags,
                    touchMajorPx = event.getTouchMajor(i),
                    normalizedSize = event.getSize(i),
                )
            ) {
                return true
            }
        }
        return false
    }

    private fun isFingerBlockedByPalmOrStylus(event: MotionEvent): Boolean {
        if (containsPalmContact(event)) return true
        return PalmRejectionGuard.isFingerLassoBlockedByStylus(
            nowMs = event.eventTime,
            stylusTouching = stylusTouchingGlass,
            stylusHovering = stylusHovering,
            lastStylusTouchMs = lastStylusTouchMs,
            lastStylusHoverMs = lastStylusHoverMs,
        )
    }

    private fun supportsEdgeStretchHandles(): Boolean {
        return selectedShapeIndices.isNotEmpty() &&
            selectedImageIds.isEmpty() &&
            selectedEditableCurve == null &&
            selectedEditableSegment == null &&
            selectedEditableAxes == null
    }

    private fun tryStartDirectShapeHandleDrag(sx: Float, sy: Float): Boolean {
        var matchedMode = DragMode.NONE
        var matchedAxesHandle: AutoShapeRecognizer.AxesHandleKind? = null

        selectedEditableCurve?.let { c ->
            val dApex = hypot(sx - toScreenX(c.apex.x), sy - toScreenY(c.apex.y))
            val dP0 = hypot(sx - toScreenX(c.p0.x), sy - toScreenY(c.p0.y))
            val dP1 = hypot(sx - toScreenX(c.p1.x), sy - toScreenY(c.p1.y))
            var bestDist = HANDLE_HIT_RADIUS
            if (dApex <= bestDist) { bestDist = dApex; matchedMode = DragMode.BEND_CURVE }
            if (dP0 <= bestDist) { bestDist = dP0; matchedMode = DragMode.CURVE_END_START }
            if (dP1 <= bestDist) { matchedMode = DragMode.CURVE_END_END }
            if (matchedMode != DragMode.NONE) {
                liveCurveP0X = c.p0.x
                liveCurveP0Y = c.p0.y
                liveCurvePcX = c.pc.x
                liveCurvePcY = c.pc.y
                liveCurveP1X = c.p1.x
                liveCurveP1Y = c.p1.y
            }
        }

        if (matchedMode == DragMode.NONE) {
            selectedEditableSegment?.let { s ->
                val dStart = hypot(sx - toScreenX(s.start.x), sy - toScreenY(s.start.y))
                val dEnd = hypot(sx - toScreenX(s.end.x), sy - toScreenY(s.end.y))
                var bestDist = HANDLE_HIT_RADIUS
                if (dStart <= bestDist) { bestDist = dStart; matchedMode = DragMode.SEGMENT_END_START }
                if (dEnd <= bestDist) { matchedMode = DragMode.SEGMENT_END_END }
                if (matchedMode != DragMode.NONE) {
                    liveSegStartX = s.start.x
                    liveSegStartY = s.start.y
                    liveSegEndX = s.end.x
                    liveSegEndY = s.end.y
                }
            }
        }

        if (matchedMode == DragMode.NONE) {
            selectedEditableAxes?.let { a ->
                val candidates = ArrayList<Pair<AutoShapeRecognizer.AxesHandleKind, AutoShapeRecognizer.Pt>>(5)
                candidates += AutoShapeRecognizer.AxesHandleKind.ORIGIN to a.origin
                candidates += AutoShapeRecognizer.AxesHandleKind.Y_POS to a.yPosTip
                candidates += AutoShapeRecognizer.AxesHandleKind.X_POS to a.xPosTip
                if (hypot(a.yNegEnd.x - a.origin.x, a.yNegEnd.y - a.origin.y) > 12f) {
                    candidates += AutoShapeRecognizer.AxesHandleKind.Y_NEG to a.yNegEnd
                }
                if (hypot(a.xNegEnd.x - a.origin.x, a.xNegEnd.y - a.origin.y) > 12f) {
                    candidates += AutoShapeRecognizer.AxesHandleKind.X_NEG to a.xNegEnd
                }
                var bestDist = HANDLE_HIT_RADIUS
                for ((kind, pt) in candidates) {
                    val d = hypot(sx - toScreenX(pt.x), sy - toScreenY(pt.y))
                    if (d <= bestDist) {
                        bestDist = d
                        matchedAxesHandle = kind
                    }
                }
                if (matchedAxesHandle != null) {
                    matchedMode = DragMode.AXES_HANDLE
                    activeAxesHandle = matchedAxesHandle
                    liveEditedAxes = a
                }
            }
        }

        if (matchedMode == DragMode.NONE) return false

        dragMode = matchedMode
        curveBendMoved = false
        curveBendLiftedSurface = false
        lastGhostUpdateUptimeMs = 0L
        onDragActiveChanged?.invoke(true)
        val liftCb = onLiftSelectionFromSurface
        if (liftCb != null) {
            val gen = ++dragSessionGen
            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
            val unselectedShapes = allShapes.filterIndexed { idx, _ -> idx !in selectedShapeIndices }
            val unselectedImgs = allImages.filter { it.id !in selectedImageIds }
            invalidate()
            liftCb.invoke(unselectedShapes, unselectedImgs) {
                if (gen == dragSessionGen && isDirectShapeEditDragMode(dragMode)) {
                    curveBendLiftedSurface = true
                    invalidate()
                }
            }
        } else {
            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
            invalidate()
        }
        return true
    }

    private fun commitStraightSegmentEdit(
        newStart: AutoShapeRecognizer.Pt,
        newEnd: AutoShapeRecognizer.Pt,
        hasArrowHead: Boolean,
    ) {
        val idx = selectedShapeIndices.firstOrNull() ?: return
        val orig = allShapes.getOrNull(idx) ?: return
        val rawPts = orig.touchPointList?.points.orEmpty()
        val pressures = rawPts.mapNotNull { it?.pressure }.filter { it > 0f }.sorted()
        val medianPressure = if (pressures.isNotEmpty()) pressures[pressures.size / 2] else 0.5f
        val baseSize = rawPts.firstOrNull()?.size?.takeIf { it > 0f } ?: 1.0f
        val baseTs = rawPts.firstOrNull()?.timestamp ?: System.currentTimeMillis()

        val updatedPts = AutoShapeRecognizer.buildStraightSegmentTouchPoints(
            start = newStart,
            end = newEnd,
            hasArrowHead = hasArrowHead,
            medianPressure = medianPressure,
            baseSize = baseSize,
            baseTimestamp = baseTs,
        )
        allShapes[idx] = ShapeUtils.cloneShape(orig, updatedPts)
        recomputeSelectionBounds()
        selectedEditableSegment = AutoShapeRecognizer.EditableStraightSegment(
            start = newStart,
            end = newEnd,
            hasArrowHead = hasArrowHead,
        )
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), true, emptyList())
        notifySelection()
        invalidate()
    }

    private fun commitCoordinateAxesEdit(newAxes: AutoShapeRecognizer.EditableCoordinateAxes) {
        val idx = selectedShapeIndices.firstOrNull() ?: return
        val orig = allShapes.getOrNull(idx) ?: return
        val rawPts = orig.touchPointList?.points.orEmpty()
        val pressures = rawPts.mapNotNull { it?.pressure }.filter { it > 0f }.sorted()
        val medianPressure = if (pressures.isNotEmpty()) pressures[pressures.size / 2] else 0.5f
        val baseSize = rawPts.firstOrNull()?.size?.takeIf { it > 0f } ?: 1.0f
        val baseTs = rawPts.firstOrNull()?.timestamp ?: System.currentTimeMillis()

        val updatedPts = AutoShapeRecognizer.buildCoordinateAxesTouchPoints(
            axes = newAxes,
            medianPressure = medianPressure,
            baseSize = baseSize,
            baseTimestamp = baseTs,
        )
        allShapes[idx] = ShapeUtils.cloneShape(orig, updatedPts)
        recomputeSelectionBounds()
        selectedEditableAxes = newAxes
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), true, emptyList())
        notifySelection()
        invalidate()
    }

    private fun commitCurveEdit(
        newP0: AutoShapeRecognizer.Pt,
        newPc: AutoShapeRecognizer.Pt,
        newP1: AutoShapeRecognizer.Pt,
        hasArrowHead: Boolean,
    ) {
        val idx = selectedShapeIndices.firstOrNull() ?: return
        val orig = allShapes.getOrNull(idx) ?: return
        val rawPts = orig.touchPointList?.points.orEmpty()
        val pressures = rawPts.mapNotNull { it?.pressure }.filter { it > 0f }.sorted()
        val medianPressure = if (pressures.isNotEmpty()) pressures[pressures.size / 2] else 0.5f
        val baseSize = rawPts.firstOrNull()?.size?.takeIf { it > 0f } ?: 1.0f
        val baseTs = rawPts.firstOrNull()?.timestamp ?: System.currentTimeMillis()

        val updatedPts = AutoShapeRecognizer.buildCurvedTouchPoints(
            p0 = newP0,
            pc = newPc,
            p1 = newP1,
            hasArrowHead = hasArrowHead,
            medianPressure = medianPressure,
            baseSize = baseSize,
            baseTimestamp = baseTs,
        )
        allShapes[idx] = ShapeUtils.cloneShape(orig, updatedPts)
        recomputeSelectionBounds()
        // Keep all 3 curve handles (start, apex, end) active even if bent nearly flat
        selectedEditableCurve = AutoShapeRecognizer.EditableCurve(
            p0 = newP0,
            pc = newPc,
            p1 = newP1,
            hasArrowHead = hasArrowHead,
        )
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), true, emptyList())
        notifySelection()
        invalidate()
    }

    private fun hitTestSelection(
        sx: Float,
        sy: Float,
        allowResizeAndRotate: Boolean,
    ): LassoTransformMath.SelectionHitZone {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) {
            return LassoTransformMath.SelectionHitZone.NONE
        }
        val box = toScreenRect(selectionPageBounds)
        box.inset(-6f, -6f)
        val (rx, ry) = computeRotateHandleCenter(box)
        val zone = LassoTransformMath.hitTestSelectionBounds(
            sx = sx,
            sy = sy,
            boxLeft = box.left,
            boxTop = box.top,
            boxRight = box.right,
            boxBottom = box.bottom,
            rotateHandleX = rx,
            rotateHandleY = ry,
            handleHitRadius = HANDLE_HIT_RADIUS,
            allowResizeAndRotate = allowResizeAndRotate,
            fingerMoveEdgeSlop = FINGER_MOVE_EDGE_SLOP_PX,
            allowEdgeStretch = supportsEdgeStretchHandles(),
        )
        val directHandles = collectDirectHandleScreenPoints()
        if (directHandles.isNotEmpty() && (zone == LassoTransformMath.SelectionHitZone.RESIZE_TL ||
                zone == LassoTransformMath.SelectionHitZone.RESIZE_TR ||
                zone == LassoTransformMath.SelectionHitZone.RESIZE_BL ||
                zone == LassoTransformMath.SelectionHitZone.RESIZE_BR)
        ) {
            val (cx, cy) = when (zone) {
                LassoTransformMath.SelectionHitZone.RESIZE_TL -> box.left to box.top
                LassoTransformMath.SelectionHitZone.RESIZE_TR -> box.right to box.top
                LassoTransformMath.SelectionHitZone.RESIZE_BL -> box.left to box.bottom
                else -> box.right to box.bottom
            }
            val hiddenByDirectHandle = directHandles.any { (hx, hy) -> hypot(cx - hx, cy - hy) < 28f }
            if (hiddenByDirectHandle) {
                val inside = sx >= box.left - 18f && sx <= box.right + 18f &&
                    sy >= box.top - 18f && sy <= box.bottom + 18f
                return if (inside) LassoTransformMath.SelectionHitZone.MOVE else LassoTransformMath.SelectionHitZone.NONE
            }
        }
        return zone
    }

    private fun mapHitZoneToDragMode(zone: LassoTransformMath.SelectionHitZone): DragMode = when (zone) {
        LassoTransformMath.SelectionHitZone.MOVE -> DragMode.MOVE
        LassoTransformMath.SelectionHitZone.RESIZE_TL -> DragMode.RESIZE_TL
        LassoTransformMath.SelectionHitZone.RESIZE_TR -> DragMode.RESIZE_TR
        LassoTransformMath.SelectionHitZone.RESIZE_BL -> DragMode.RESIZE_BL
        LassoTransformMath.SelectionHitZone.RESIZE_BR -> DragMode.RESIZE_BR
        LassoTransformMath.SelectionHitZone.RESIZE_TOP -> DragMode.RESIZE_TOP
        LassoTransformMath.SelectionHitZone.RESIZE_BOTTOM -> DragMode.RESIZE_BOTTOM
        LassoTransformMath.SelectionHitZone.RESIZE_LEFT -> DragMode.RESIZE_LEFT
        LassoTransformMath.SelectionHitZone.RESIZE_RIGHT -> DragMode.RESIZE_RIGHT
        LassoTransformMath.SelectionHitZone.ROTATE -> DragMode.ROTATE
        LassoTransformMath.SelectionHitZone.BLOCKED_HANDLE,
        LassoTransformMath.SelectionHitZone.NONE,
        -> DragMode.NONE
    }

    private fun commitLiveTransform() {
        var shapesChanged = false
        val isRotate = abs(liveRotationDeg) > 0.4f
        if (isRotate) {
            val angle = liveRotationDeg
            val px = livePivotX
            val py = livePivotY
            for (idx in selectedShapeIndices) {
                val orig = allShapes[idx]
                val newPts = rotatePoints(orig.touchPointList, px, py, angle)
                allShapes[idx] = ShapeUtils.cloneShape(orig, newPts)
                shapesChanged = true
            }
            for (i in allImages.indices) {
                if (allImages[i].id !in selectedImageIds) continue
                rotateAndReplaceImage(i, px, py, angle)
            }
        } else {
            for (idx in selectedShapeIndices) {
                val orig = allShapes[idx]
                val newPts = transformPoints(
                    orig.touchPointList,
                    liveTranslateX,
                    liveTranslateY,
                    liveScaleX,
                    liveScaleY,
                    livePivotX,
                    livePivotY,
                )
                allShapes[idx] = ShapeUtils.cloneShape(orig, newPts)
                shapesChanged = true
            }
            for (i in allImages.indices) {
                val img = allImages[i]
                if (img.id !in selectedImageIds) continue
                val r = transformRect(RectF(img.x, img.y, img.x + img.width, img.y + img.height))
                allImages[i] = img.copy(
                    x = r.left,
                    y = r.top,
                    width = r.width().coerceAtLeast(48f),
                    height = r.height().coerceAtLeast(48f),
                )
            }
        }
        resetLiveTransform()
        recomputeSelectionBounds()
        onMutationCommitted?.invoke(allShapes.toList(), allImages.toList(), shapesChanged, emptyList())
        notifySelection()
    }

    private fun rotatePoints(src: TouchPointList, cx: Float, cy: Float, angleDeg: Float): TouchPointList {
        val out = TouchPointList()
        for (p in src.points) {
            if (p == null) continue
            val copy = TouchPoint(p)
            val (rx, ry) = LassoTransformMath.rotatePoint(p.x, p.y, cx, cy, angleDeg)
            copy.x = rx
            copy.y = ry
            out.add(copy)
        }
        return out
    }

    private fun flipPoints(src: TouchPointList, cx: Float, cy: Float, horizontal: Boolean): TouchPointList {
        val out = TouchPointList()
        for (p in src.points) {
            if (p == null) continue
            val copy = TouchPoint(p)
            val (fx, fy) = if (horizontal) {
                LassoTransformMath.flipPointHorizontal(p.x, p.y, cx)
            } else {
                LassoTransformMath.flipPointVertical(p.x, p.y, cy)
            }
            copy.x = fx
            copy.y = fy
            out.add(copy)
        }
        return out
    }

    private fun rotateAndReplaceImage(index: Int, groupPivotX: Float, groupPivotY: Float, angleDeg: Float) {
        val img = allImages[index]
        val src = loadImageBitmapForTransform(img) ?: return
        val matrix = Matrix().apply { postRotate(angleDeg) }
        val transformed = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        val savedFile = saveTransformedBitmap?.invoke(transformed)
        if (savedFile == null) {
            if (transformed !== src && !transformed.isRecycled) transformed.recycle()
            return
        }
        val bounds = LassoTransformMath.computeRotatedImageBounds(
            imgLeft = img.x,
            imgTop = img.y,
            imgWidth = img.width,
            imgHeight = img.height,
            groupPivotX = groupPivotX,
            groupPivotY = groupPivotY,
            angleDeg = angleDeg,
        )
        allImages[index] = img.copy(
            filePath = savedFile.absolutePath,
            x = bounds.left,
            y = bounds.top,
            width = bounds.width,
            height = bounds.height,
        )
        val prev = imgBitmapCache.put(img.id, transformed)
        if (prev != null && prev !== transformed && !prev.isRecycled) {
            prev.recycle()
        }
    }

    private fun flipAndReplaceImage(index: Int, groupCenterX: Float, groupCenterY: Float, horizontal: Boolean) {
        val img = allImages[index]
        val src = loadImageBitmapForTransform(img) ?: return
        val matrix = Matrix().apply {
            if (horizontal) postScale(-1f, 1f) else postScale(1f, -1f)
        }
        val transformed = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        val savedFile = saveTransformedBitmap?.invoke(transformed)
        if (savedFile == null) {
            if (transformed !== src && !transformed.isRecycled) transformed.recycle()
            return
        }
        val bounds = LassoTransformMath.computeFlippedImageBounds(
            imgLeft = img.x,
            imgTop = img.y,
            imgWidth = img.width,
            imgHeight = img.height,
            groupCenterX = groupCenterX,
            groupCenterY = groupCenterY,
            horizontal = horizontal,
        )
        allImages[index] = img.copy(
            filePath = savedFile.absolutePath,
            x = bounds.left,
            y = bounds.top,
            width = bounds.width,
            height = bounds.height,
        )
        val prev = imgBitmapCache.put(img.id, transformed)
        if (prev != null && prev !== transformed && !prev.isRecycled) {
            prev.recycle()
        }
    }

    private fun loadImageBitmapForTransform(img: PageImage): Bitmap? {
        val cached = imgBitmapCache[img.id]
        if (cached != null && !cached.isRecycled) return cached
        val decoded = BitmapFactory.decodeFile(img.filePath) ?: return null
        imgBitmapCache[img.id] = decoded
        return decoded
    }

    private fun recomputeSelectionBounds() {
        selectionPageBounds.setEmpty()
        var first = true
        for (idx in selectedShapeIndices) {
            val br = allShapes.getOrNull(idx)?.boundingRect ?: continue
            if (first) {
                selectionPageBounds.set(br)
                first = false
            } else {
                selectionPageBounds.union(br)
            }
        }
        for (img in allImages) {
            if (img.id !in selectedImageIds) continue
            val r = RectF(img.x, img.y, img.x + img.width, img.y + img.height)
            if (first) {
                selectionPageBounds.set(r)
                first = false
            } else {
                selectionPageBounds.union(r)
            }
        }
        if (!first) {
            // Ensure snapped horizontal/vertical lines still have a comfortable grab/resize/rotate box
            val minSpan = 40f
            if (selectionPageBounds.width() < minSpan) {
                val cx = selectionPageBounds.centerX()
                selectionPageBounds.left = cx - minSpan * 0.5f
                selectionPageBounds.right = cx + minSpan * 0.5f
            }
            if (selectionPageBounds.height() < minSpan) {
                val cy = selectionPageBounds.centerY()
                selectionPageBounds.top = cy - minSpan * 0.5f
                selectionPageBounds.bottom = cy + minSpan * 0.5f
            }
        }
        if (selectedImageIds.isEmpty() && selectedShapeIndices.size == 1) {
            val shape = allShapes.getOrNull(selectedShapeIndices.first())
            val pts = shape?.touchPointList?.points?.mapNotNull { p ->
                if (p != null) AutoShapeRecognizer.Pt(p.x, p.y) else null
            }
            selectedIsOval = pts != null && AutoShapeRecognizer.isClosedOvalPoints(pts)
            selectedWaveGuide = if (!selectedIsOval && pts != null) {
                AutoShapeRecognizer.detectWaveAxisGuide(pts)
            } else {
                null
            }
            selectedEditableAxes = if (!selectedIsOval && selectedWaveGuide == null && pts != null) {
                AutoShapeRecognizer.detectEditableCoordinateAxes(pts)
            } else {
                null
            }
            selectedEditableSegment = if (!selectedIsOval && selectedWaveGuide == null && selectedEditableAxes == null && pts != null) {
                AutoShapeRecognizer.detectEditableStraightSegment(pts)
            } else {
                null
            }
            selectedEditableCurve = if (!selectedIsOval && selectedWaveGuide == null && selectedEditableAxes == null && selectedEditableSegment == null && pts != null) {
                AutoShapeRecognizer.detectEditableCurve(pts)
            } else {
                null
            }
        } else {
            selectedIsOval = false
            selectedWaveGuide = null
            selectedEditableAxes = null
            selectedEditableSegment = null
            selectedEditableCurve = null
        }
    }

    /**
     * Returns the top Y page coordinate of the currently selected strokes (used to anchor
     * handwritten Outline headings on the page).
     */
    fun getSelectedStrokesAnchorY(): Float {
        var minY = Float.MAX_VALUE
        for (idx in selectedShapeIndices) {
            val br = allShapes.getOrNull(idx)?.boundingRect ?: continue
            if (br.top < minY) minY = br.top
        }
        return if (minY < Float.MAX_VALUE) minY.coerceAtLeast(0f) else selectionPageBounds.top.coerceAtLeast(0f)
    }

    /**
     * Renders a crisp, tightly cropped high-contrast preview Bitmap of the selected handwritten
     * strokes so they can be shown directly inside the Outline tab (even without typing text).
     */
    fun renderSelectedStrokesPreviewBitmap(maxW: Int = 460, maxH: Int = 108): Bitmap? {
        if (selectedShapeIndices.isEmpty()) return null
        val bounds = RectF()
        var first = true
        for (idx in selectedShapeIndices) {
            val pts = allShapes.getOrNull(idx)?.touchPointList?.points ?: continue
            for (p in pts) {
                if (p == null) continue
                if (first) {
                    bounds.set(p.x, p.y, p.x, p.y)
                    first = false
                } else {
                    bounds.union(p.x, p.y)
                }
            }
        }
        if (first) return null

        val padPage = 14f
        bounds.inset(-padPage, -padPage)
        val srcW = bounds.width().coerceAtLeast(24f)
        val srcH = bounds.height().coerceAtLeast(24f)
        val scale = min(maxW.toFloat() / srcW, maxH.toFloat() / srcH).coerceAtMost(1.0f)
        val outW = (srcW * scale).toInt().coerceIn(40, maxW)
        val outH = (srcH * scale).toInt().coerceIn(28, maxH)

        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val path = Path()

        fun drawPass(markersOnly: Boolean) {
            for (idx in selectedShapeIndices) {
                val shape = allShapes.getOrNull(idx) ?: continue
                val isMarker = shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
                if (isMarker != markersOnly) continue
                val pts = shape.touchPointList?.points ?: continue
                if (pts.isEmpty()) continue
                val sw = if (isMarker) {
                    max(4.5f, shape.renderStrokeWidth * scale)
                } else {
                    max(2.4f, shape.renderStrokeWidth * scale * 1.15f)
                }
                paint.color = StrokeColor.toEinkDisplayColor(shape.strokeColor, isMarker)
                paint.alpha = if (isMarker) 160 else 255
                paint.strokeWidth = sw
                if (ShapeTexture.isDashed(shape.texture)) {
                    paint.strokeCap = Paint.Cap.BUTT
                    paint.pathEffect = DashPathEffect(floatArrayOf(max(8f, sw * 3.5f), max(6f, sw * 2.5f)), 0f)
                } else {
                    paint.strokeCap = if (isMarker) Paint.Cap.SQUARE else Paint.Cap.ROUND
                    paint.pathEffect = null
                }
                if (pts.size == 1) {
                    val p = pts[0] ?: continue
                    dotPaint.color = paint.color
                    dotPaint.alpha = paint.alpha
                    c.drawCircle((p.x - bounds.left) * scale, (p.y - bounds.top) * scale, sw * 0.55f, dotPaint)
                    continue
                }
                path.rewind()
                var started = false
                for (p in pts) {
                    if (p == null) continue
                    val sx = (p.x - bounds.left) * scale
                    val sy = (p.y - bounds.top) * scale
                    if (!started) {
                        path.moveTo(sx, sy)
                        started = true
                    } else {
                        path.lineTo(sx, sy)
                    }
                }
                if (started) c.drawPath(path, paint)
            }
        }
        drawPass(markersOnly = true)
        drawPass(markersOnly = false)
        return bmp
    }

    private fun transformX(x: Float): Float = livePivotX + (x - livePivotX) * liveScaleX + liveTranslateX
    private fun transformY(y: Float): Float = livePivotY + (y - livePivotY) * liveScaleY + liveTranslateY

    private fun transformRect(r: RectF): RectF {
        val x1 = transformX(r.left)
        val y1 = transformY(r.top)
        val x2 = transformX(r.right)
        val y2 = transformY(r.bottom)
        return RectF(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
    }

    private fun transformPoints(
        src: TouchPointList,
        tx: Float,
        ty: Float,
        sx: Float,
        sy: Float,
        px: Float,
        py: Float,
    ): TouchPointList {
        if (abs(sx - 1f) > 0.005f || abs(sy - 1f) > 0.005f) {
            AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(src) { x, y ->
                (px + (x - px) * sx + tx) to (py + (y - py) * sy + ty)
            }?.let { return it }
        }
        val out = TouchPointList()
        for (p in src.points) {
            if (p == null) continue
            val copy = TouchPoint(p)
            copy.x = px + (p.x - px) * sx + tx
            copy.y = py + (p.y - py) * sy + ty
            out.add(copy)
        }
        return out
    }

    private fun pointInPolygon(x: Float, y: Float, polyX: List<Float>, polyY: List<Float>): Boolean {
        val n = polyX.size
        if (n < 3) return false
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = polyX[i]
            val yi = polyY[i]
            val xj = polyX[j]
            val yj = polyY[j]
            val intersect = ((yi > y) != (yj > y)) &&
                (x < (xj - xi) * (y - yi) / ((yj - yi).takeIf { abs(it) > 1e-6f } ?: 1e-6f) + xi)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    private fun pointNearPolyline(
        px: Float,
        py: Float,
        polyX: List<Float>,
        polyY: List<Float>,
        radius: Float,
    ): Boolean {
        val n = polyX.size
        if (n == 0) return false
        val rSq = radius * radius
        if (n == 1) {
            val dx = px - polyX[0]
            val dy = py - polyY[0]
            return dx * dx + dy * dy <= rSq
        }
        for (i in 0 until n - 1) {
            if (distSqPointToSegment(px, py, polyX[i], polyY[i], polyX[i + 1], polyY[i + 1]) <= rSq) {
                return true
            }
        }
        return false
    }

    private fun distSqPointToSegment(
        px: Float,
        py: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
    ): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f) {
            val ax = px - x1
            val ay = py - y1
            return ax * ax + ay * ay
        }
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
        val cx = x1 + t * dx
        val cy = y1 + t * dy
        val ex = px - cx
        val ey = py - cy
        return ex * ex + ey * ey
    }

    private fun segmentIntersectsPolyline(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        polyX: List<Float>,
        polyY: List<Float>,
    ): Boolean {
        val n = polyX.size
        if (n < 2) return false
        val sMinX = min(ax, bx)
        val sMaxX = max(ax, bx)
        val sMinY = min(ay, by)
        val sMaxY = max(ay, by)
        for (i in 0 until n - 1) {
            val cx = polyX[i]
            val cy = polyY[i]
            val dx = polyX[i + 1]
            val dy = polyY[i + 1]
            if (max(cx, dx) < sMinX || min(cx, dx) > sMaxX ||
                max(cy, dy) < sMinY || min(cy, dy) > sMaxY
            ) {
                continue
            }
            if (segmentsIntersect(ax, ay, bx, by, cx, cy, dx, dy)) return true
        }
        return false
    }

    private fun segmentsIntersect(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        cx: Float,
        cy: Float,
        dx: Float,
        dy: Float,
    ): Boolean {
        fun orient(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Float {
            return (qx - px) * (ry - py) - (qy - py) * (rx - px)
        }
        val o1 = orient(ax, ay, bx, by, cx, cy)
        val o2 = orient(ax, ay, bx, by, dx, dy)
        val o3 = orient(cx, cy, dx, dy, ax, ay)
        val o4 = orient(cx, cy, dx, dy, bx, by)
        return ((o1 > 0f && o2 < 0f) || (o1 < 0f && o2 > 0f)) &&
            ((o3 > 0f && o4 < 0f) || (o3 < 0f && o4 > 0f))
    }

    private fun segmentIntersectsRect(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        r: RectF,
    ): Boolean {
        if (r.contains(x1, y1) || r.contains(x2, y2)) return true
        if (max(x1, x2) < r.left || min(x1, x2) > r.right ||
            max(y1, y2) < r.top || min(y1, y2) > r.bottom
        ) {
            return false
        }
        return segmentsIntersect(x1, y1, x2, y2, r.left, r.top, r.right, r.top) ||
            segmentsIntersect(x1, y1, x2, y2, r.right, r.top, r.right, r.bottom) ||
            segmentsIntersect(x1, y1, x2, y2, r.right, r.bottom, r.left, r.bottom) ||
            segmentsIntersect(x1, y1, x2, y2, r.left, r.bottom, r.left, r.top)
    }

    fun getSelectionScreenBounds(): RectF? {
        if (selectedShapeIndices.isEmpty() && selectedImageIds.isEmpty()) return null
        if (selectionPageBounds.isEmpty) return null
        return toScreenRect(selectionPageBounds)
    }

    fun isRotateHandleOnBottom(selectionScreenTop: Float): Boolean {
        return (selectionScreenTop - 6f) < ROTATE_HANDLE_TOP_CLEARANCE_PX
    }

    private fun notifySelection() {
        onSelectionChanged?.invoke(getSelectionSummary())
    }

    companion object {
        private const val HANDLE_HIT_RADIUS = 56f
        private const val FINGER_MOVE_EDGE_SLOP_PX = 24f
        private const val FREEHAND_MIN_STEP_PX = 4f
        private const val FREEHAND_HW_MIN_STEP_PX = 2f
        private const val HANDLE_HALF = 11f
        private const val EDGE_HANDLE_LONG_HALF = 18f
        private const val EDGE_HANDLE_THICK_HALF = 7f
        private const val ROTATE_HANDLE_OFFSET_PX = 64f
        private const val ROTATE_HANDLE_RADIUS = 16f
        private const val ROTATE_HANDLE_TOP_CLEARANCE_PX = 124f
        private const val ROTATE_SNAP_THRESHOLD_DEG = 5f
        private const val GHOST_PAD_PX = 20f
        private const val MAX_GHOST_BITMAP_DIM = 2048f
        private const val GHOST_MOVE_INTERVAL_MS = 20L
    }
}
