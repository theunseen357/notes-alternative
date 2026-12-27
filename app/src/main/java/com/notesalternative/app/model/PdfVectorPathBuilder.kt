package com.notesalternative.app.model

import com.notesalternative.app.pen.data.ShapeFactory
import java.nio.charset.StandardCharsets
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin ISO 32000-1 PDF vector content-stream builder.
 *
 * Converts Notes Alternative templates, all 5 pen styles (Pencil, Fountain, NeoBrush,
 * Highlighter/Marker with true RGB `/BM /Multiply`, Charcoal, and Dashed mode), placed images,
 * and Study Tapes into razor-sharp, compact vector PDF commands (`m`, `l`, `c`, `h`, `S`, `f`,
 * `re`, `cm`, `Do`) that remain crisp at arbitrary zoom (100%–10,000%+) at a fraction of the
 * size of rasterized JPEG pages.
 *
 * Zero Android framework dependencies — 100% unit-testable on the JVM.
 */
object PdfVectorPathBuilder {

    const val GS_NORMAL = "GsNorm"
    const val GS_HIGHLIGHTER_LIGHT = "GsHlLt"
    const val GS_HIGHLIGHTER_DARK = "GsHlDk"
    const val GS_CHARCOAL = "GsChar"

    data class VectorPoint(
        val x: Float,
        val y: Float,
        val pressure: Float = 0.5f,
    )

    data class VectorStroke(
        val shapeType: Int,
        val argbColor: Int,
        val strokeWidthPx: Float,
        val isDashed: Boolean,
        val points: List<VectorPoint>,
    )

    data class VectorImagePlacement(
        val resourceName: String,
        val xPx: Float,
        val yPx: Float,
        val widthPx: Float,
        val heightPx: Float,
    )

    data class VectorTape(
        val xPx: Float,
        val yPx: Float,
        val widthPx: Float,
        val heightPx: Float,
        val revealed: Boolean,
    )

    /**
     * Exact affine transform normalizing an arbitrary source PDF page (`cropBox` + `/Rotate`)
     * into `[0..visWidthPt, 0..visHeightPt]` (Form XObject `/Matrix`) and then placing it centered
     * (aspect-fit) inside the exported PDF page (`[0..outWidthPt, 0..outHeightPt]`), matching
     * `PdfPageRenderer.renderPageFit` to floating-point precision.
     */
    data class PdfBackgroundTransform(
        val formMatrix: FloatArray,
        val visWidthPt: Float,
        val visHeightPt: Float,
        val fitScale: Float,
        val dxPt: Float,
        val dyPt: Float,
    )

    data class BuiltContentStream(
        val bytes: ByteArray,
        val usedExtGStates: Set<String>,
    )

    internal data class Pt2(val x: Float, val y: Float)

    internal data class WeightedPt(val x: Float, val y: Float, val r: Float)

    /**
     * Computes the exact Form XObject `/Matrix` normalizing [llx, lly, urx, ury] with clockwise
     * PDF `/Rotate` ([rotationDeg]) into `[0..visW, 0..visH]`, plus the aspect-fit centering
     * placement inside `[outWidthPt x outHeightPt]`.
     */
    fun computePdfBackgroundTransform(
        llx: Float,
        lly: Float,
        urx: Float,
        ury: Float,
        rotationDeg: Int,
        outWidthPt: Float,
        outHeightPt: Float,
    ): PdfBackgroundTransform {
        val rawW = abs(urx - llx).coerceAtLeast(1f)
        val rawH = abs(ury - lly).coerceAtLeast(1f)
        val minX = min(llx, urx)
        val maxX = max(llx, urx)
        val minY = min(lly, ury)
        val maxY = max(lly, ury)

        val normRot = ((rotationDeg % 360) + 360) % 360
        val formMatrix: FloatArray
        val visW: Float
        val visH: Float
        when (normRot) {
            90 -> {
                // 90 deg clockwise: x' = y - minY, y' = maxX - x
                formMatrix = floatArrayOf(0f, -1f, 1f, 0f, -minY, maxX)
                visW = rawH
                visH = rawW
            }
            180 -> {
                // 180 deg: x' = maxX - x, y' = maxY - y
                formMatrix = floatArrayOf(-1f, 0f, 0f, -1f, maxX, maxY)
                visW = rawW
                visH = rawH
            }
            270 -> {
                // 270 deg clockwise (90 deg CCW): x' = maxY - y, y' = x - minX
                formMatrix = floatArrayOf(0f, 1f, -1f, 0f, maxY, -minX)
                visW = rawH
                visH = rawW
            }
            else -> {
                // 0 deg: x' = x - minX, y' = y - minY
                formMatrix = floatArrayOf(1f, 0f, 0f, 1f, -minX, -minY)
                visW = rawW
                visH = rawH
            }
        }

        val scale = min(outWidthPt / visW, outHeightPt / visH)
        val drawW = visW * scale
        val drawH = visH * scale
        val dx = (outWidthPt - drawW) * 0.5f
        val dy = (outHeightPt - drawH) * 0.5f

        return PdfBackgroundTransform(
            formMatrix = formMatrix,
            visWidthPt = visW,
            visHeightPt = visH,
            fitScale = scale,
            dxPt = dx,
            dyPt = dy,
        )
    }

    /**
     * Builds the complete PDF vector content stream for a single page.
     *
     * Rendering z-order matches the live editor & bitmap renderer identically:
     *   1. White paper base + either preserved vector PDF background (`/BgPdf Do`) OR vector template
     *   2. Placed images & PDF snips underneath ink
     *   3. Vector strokes (expected pre-ordered via `ShapeLayerOrder.orderedForRender` — markers first)
     *   4. Covered (non-revealed) Study Tapes on top
     */
    fun buildPageContentStream(
        pageWidthPx: Int,
        pageHeightPx: Int,
        pageWidthPt: Float,
        pageHeightPt: Float,
        template: PageTemplate?,
        backgroundFormName: String? = null,
        backgroundTransform: PdfBackgroundTransform? = null,
        images: List<VectorImagePlacement> = emptyList(),
        strokes: List<VectorStroke> = emptyList(),
        tapes: List<VectorTape> = emptyList(),
        simplificationPt: Float = 0.16f,
    ): BuiltContentStream {
        val safeW = pageWidthPx.coerceAtLeast(1)
        val safeH = pageHeightPx.coerceAtLeast(1)
        val sx = pageWidthPt / safeW.toFloat()
        val sy = pageHeightPt / safeH.toFloat()
        val avgScale = (sx + sy) * 0.5f

        val sb = StringBuilder(4096)
        val usedGs = LinkedHashSet<String>()

        // 1. Solid white paper base (prevents transparent/gray backgrounds in dark-mode PDF viewers)
        sb.append("1 1 1 rg 0 0 ")
        appendNum(sb, pageWidthPt)
        sb.append(' ')
        appendNum(sb, pageHeightPt)
        sb.append(" re f\n")

        // 1b. Background: either preserved vector PDF page Form XObject OR crisp vector template
        if (backgroundFormName != null && backgroundTransform != null) {
            sb.append("q ")
            appendPrecise(sb, backgroundTransform.fitScale)
            sb.append(" 0 0 ")
            appendPrecise(sb, backgroundTransform.fitScale)
            sb.append(' ')
            appendNum(sb, backgroundTransform.dxPt)
            sb.append(' ')
            appendNum(sb, backgroundTransform.dyPt)
            sb.append(" cm /")
            sb.append(backgroundFormName)
            sb.append(" Do Q\n")
        } else if (template != null && template != PageTemplate.BLANK) {
            appendTemplate(sb, safeW, safeH, pageHeightPt, sx, sy, avgScale, template)
        }

        // 2. Placed images & PDF snips underneath ink
        for (img in images) {
            if (img.widthPx <= 0f || img.heightPx <= 0f) continue
            val xPt = img.xPx * sx
            val wPt = img.widthPx * sx
            val hPt = img.heightPx * sy
            val yBottomPt = pageHeightPt - (img.yPx + img.heightPx) * sy
            sb.append("q ")
            appendNum(sb, wPt)
            sb.append(" 0 0 ")
            appendNum(sb, hPt)
            sb.append(' ')
            appendNum(sb, xPt)
            sb.append(' ')
            appendNum(sb, yBottomPt)
            sb.append(" cm /")
            sb.append(img.resourceName)
            sb.append(" Do Q\n")
        }

        // 3. Vector ink strokes
        if (strokes.isNotEmpty()) {
            appendStrokes(sb, usedGs, pageHeightPt, sx, sy, avgScale, strokes, simplificationPt)
        }

        // 4. Covered Study Tapes on top
        if (tapes.isNotEmpty()) {
            appendStudyTapes(sb, pageHeightPt, sx, sy, avgScale, tapes)
        }

        return BuiltContentStream(
            bytes = sb.toString().toByteArray(StandardCharsets.US_ASCII),
            usedExtGStates = usedGs,
        )
    }

    private fun appendTemplate(
        sb: StringBuilder,
        widthPx: Int,
        heightPx: Int,
        pageHeightPt: Float,
        sx: Float,
        sy: Float,
        avgScale: Float,
        template: PageTemplate,
    ) {
        sb.append("q\n")
        when (template) {
            PageTemplate.LINED -> {
                appendLinedTemplate(sb, widthPx, heightPx, max(48f, heightPx / 28f), pageHeightPt, sx, sy, avgScale)
            }
            PageTemplate.WIDE_LINED -> {
                appendLinedTemplate(sb, widthPx, heightPx, max(64f, heightPx / 20f), pageHeightPt, sx, sy, avgScale)
            }
            PageTemplate.GRID,
            PageTemplate.MEDIUM_GRID,
            PageTemplate.SMALL_GRID -> {
                val g = TemplateRenderer.computeTemplateGridForPage(widthPx, heightPx, template)
                if (g != null) {
                    appendRgbStroke(sb, TemplateRenderer.NORMAL_LINE_COLOR)
                    appendLineWidth(sb, max(0.35f, TemplateRenderer.resolveGridStrokeWidth(false) * avgScale))
                    sb.append("0 J\n")
                    val leftPt = g.left * sx
                    val rightPt = g.right * sx
                    val topPt = pageHeightPt - g.top * sy
                    val bottomPt = pageHeightPt - g.bottom * sy
                    for (c in 0..g.cols) {
                        val xPt = (g.left + c * g.step) * sx
                        appendMoveTo(sb, xPt, bottomPt)
                        appendLineTo(sb, xPt, topPt)
                    }
                    for (r in 0..g.rows) {
                        val yPt = pageHeightPt - (g.top + r * g.step) * sy
                        appendMoveTo(sb, leftPt, yPt)
                        appendLineTo(sb, rightPt, yPt)
                    }
                    sb.append("S\n")
                }
            }
            PageTemplate.DOTTED -> {
                val step = max(44f, widthPx / 24f)
                val radiusPt = max(0.55f, max(1.8f, step * 0.04f) * avgScale)
                val marginX = step * 0.7f
                val marginY = step * 0.7f
                appendRgbStroke(sb, 0xFF8C8C8C.toInt())
                appendLineWidth(sb, radiusPt * 2f)
                sb.append("1 J\n")
                var y = marginY
                while (y <= heightPx - marginY) {
                    val yPt = pageHeightPt - y * sy
                    var x = marginX
                    while (x <= widthPx - marginX) {
                        val xPt = x * sx
                        appendMoveTo(sb, xPt, yPt)
                        appendLineTo(sb, xPt + 0.02f, yPt)
                        x += step
                    }
                    y += step
                }
                sb.append("S\n")
            }
            PageTemplate.CORNELL -> {
                val headerY = heightPx * 0.10f
                val summaryY = heightPx * 0.82f
                val cueX = widthPx * 0.28f
                val spacing = max(48f, (summaryY - headerY) / 22f)

                appendRgbStroke(sb, TemplateRenderer.NORMAL_LINE_COLOR)
                appendLineWidth(sb, max(0.4f, 1.4f * avgScale))
                var y = headerY + spacing
                while (y < summaryY - spacing * 0.3f) {
                    val yPt = pageHeightPt - y * sy
                    appendMoveTo(sb, (cueX + 12f) * sx, yPt)
                    appendLineTo(sb, (widthPx * 0.96f) * sx, yPt)
                    y += spacing
                }
                y = summaryY + spacing
                while (y < heightPx - spacing * 0.4f) {
                    val yPt = pageHeightPt - y * sy
                    appendMoveTo(sb, (widthPx * 0.04f) * sx, yPt)
                    appendLineTo(sb, (widthPx * 0.96f) * sx, yPt)
                    y += spacing
                }
                sb.append("S\n")

                appendRgbStroke(sb, 0xFF888888.toInt())
                appendLineWidth(sb, max(0.75f, 2.5f * avgScale))
                val headerYPt = pageHeightPt - headerY * sy
                val summaryYPt = pageHeightPt - summaryY * sy
                val leftPt = (widthPx * 0.04f) * sx
                val rightPt = (widthPx * 0.96f) * sx
                val cueXPt = cueX * sx
                appendMoveTo(sb, leftPt, headerYPt)
                appendLineTo(sb, rightPt, headerYPt)
                appendMoveTo(sb, leftPt, summaryYPt)
                appendLineTo(sb, rightPt, summaryYPt)
                appendMoveTo(sb, cueXPt, headerYPt)
                appendLineTo(sb, cueXPt, summaryYPt)
                sb.append("S\n")
            }
            PageTemplate.BLANK -> Unit
        }
        sb.append("Q\n")
    }

    private fun appendLinedTemplate(
        sb: StringBuilder,
        widthPx: Int,
        heightPx: Int,
        spacing: Float,
        pageHeightPt: Float,
        sx: Float,
        sy: Float,
        avgScale: Float,
    ) {
        appendRgbStroke(sb, TemplateRenderer.NORMAL_LINE_COLOR)
        appendLineWidth(sb, max(0.4f, 1.5f * avgScale))
        val topMargin = spacing * 1.8f
        val marginX = widthPx * 0.04f
        val leftPt = marginX * sx
        val rightPt = (widthPx - marginX) * sx
        var y = topMargin
        while (y < heightPx - spacing * 0.5f) {
            val yPt = pageHeightPt - y * sy
            appendMoveTo(sb, leftPt, yPt)
            appendLineTo(sb, rightPt, yPt)
            y += spacing
        }
        sb.append("S\n")
    }

    private fun appendStrokes(
        sb: StringBuilder,
        usedGs: MutableSet<String>,
        pageHeightPt: Float,
        sx: Float,
        sy: Float,
        avgScale: Float,
        strokes: List<VectorStroke>,
        simplificationPt: Float,
    ) {
        sb.append("q\n1 J 1 j\n")

        var currentGs: String? = null
        var currentStrokeRgb = Int.MIN_VALUE
        var currentFillRgb = Int.MIN_VALUE
        var currentWidthPt = -1f
        var currentDashed = false

        fun ensureGs(gsName: String) {
            if (currentGs != gsName) {
                usedGs += gsName
                sb.append('/').append(gsName).append(" gs\n")
                currentGs = gsName
            }
        }

        fun ensureStrokeColor(argb: Int) {
            val rgb = argb and 0x00FFFFFF
            if (currentStrokeRgb != rgb) {
                appendRgbStroke(sb, argb)
                currentStrokeRgb = rgb
            }
        }

        fun ensureFillColor(argb: Int) {
            val rgb = argb and 0x00FFFFFF
            if (currentFillRgb != rgb) {
                appendRgbFill(sb, argb)
                currentFillRgb = rgb
            }
        }

        fun ensureSolidMode() {
            if (currentDashed) {
                sb.append("[] 0 d 1 J\n")
                currentDashed = false
            }
        }

        for (stroke in strokes) {
            val rawPts = stroke.points
            if (rawPts.isEmpty()) continue

            val baseWidthPx = max(1.2f, stroke.strokeWidthPx)
            val widthPt = max(0.25f, baseWidthPx * avgScale)

            // 1. Select Graphics State (Marker uses /BM /Multiply so PDF text & lines shine cleanly through!)
            val targetGs = when (stroke.shapeType) {
                ShapeFactory.SHAPE_MARKER_SCRIBBLE -> {
                    val r = (stroke.argbColor shr 16) and 0xFF
                    val g = (stroke.argbColor shr 8) and 0xFF
                    val b = stroke.argbColor and 0xFF
                    val lum = 0.299f * r + 0.587f * g + 0.114f * b
                    if (lum >= 140f) GS_HIGHLIGHTER_LIGHT else GS_HIGHLIGHTER_DARK
                }
                ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE -> GS_CHARCOAL
                else -> GS_NORMAL
            }
            // Only emit GsNorm if we already switched away from default normal state
            if (targetGs != GS_NORMAL || currentGs != null) {
                ensureGs(targetGs)
            }

            // 2. Dashed strokes (any pen type with dashed flag)
            if (stroke.isDashed) {
                val pts = mapAndDeduplicate2D(rawPts, pageHeightPt, sx, sy)
                if (pts.isEmpty()) continue
                val simplified = simplifyPolyline(pts, simplificationPt)
                val dashOnPt = max(14f, baseWidthPx * 4.0f) * avgScale
                val dashOffPt = max(10f, baseWidthPx * 2.8f) * avgScale
                ensureStrokeColor(stroke.argbColor)
                if (abs(currentWidthPt - widthPt) > 0.01f) {
                    appendLineWidth(sb, widthPt)
                    currentWidthPt = widthPt
                }
                sb.append("0 J [")
                appendNum(sb, dashOnPt)
                sb.append(' ')
                appendNum(sb, dashOffPt)
                sb.append("] 0 d\n")
                currentDashed = true

                if (simplified.size == 1) {
                    val p = simplified[0]
                    appendMoveTo(sb, p.x, p.y)
                    appendLineTo(sb, p.x + 0.05f, p.y)
                } else {
                    appendMoveTo(sb, simplified[0].x, simplified[0].y)
                    for (i in 1 until simplified.size) {
                        appendLineTo(sb, simplified[i].x, simplified[i].y)
                    }
                }
                sb.append("S\n")
                continue
            }

            // 3. Variable-width pressure-sensitive pens (Fountain / NeoBrush / Charcoal)
            val isVariableWidthPen =
                stroke.shapeType == ShapeFactory.SHAPE_BRUSH_SCRIBBLE ||
                    stroke.shapeType == ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE ||
                    stroke.shapeType == ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE

            if (isVariableWidthPen && rawPts.size >= 3) {
                val weighted = computePressureWeightedPoints(rawPts, stroke.shapeType, widthPt, pageHeightPt, sx, sy)
                if (weighted.size >= 2) {
                    var minR = Float.MAX_VALUE
                    var maxR = 0f
                    var sumR = 0f
                    for (wp in weighted) {
                        if (wp.r < minR) minR = wp.r
                        if (wp.r > maxR) maxR = wp.r
                        sumR += wp.r
                    }
                    val avgR = sumR / weighted.size
                    // Only emit filled ribbon contour if real pressure variation exists;
                    // uniform strokes (e.g. snapped auto-shapes) use compact stroked curves!
                    if (avgR > 0.1f && (maxR - minR) >= avgR * 0.10f) {
                        val simplified = simplifyWeightedPolyline(weighted, simplificationPt)
                        if (simplified.size >= 2) {
                            ensureFillColor(stroke.argbColor)
                            appendVariableWidthRibbon(sb, simplified)
                            continue
                        }
                    }
                }
            }

            // 4. Uniform-width smooth vector curve (Normal Pencil, Marker, and uniform strokes)
            val pts = mapAndDeduplicate2D(rawPts, pageHeightPt, sx, sy)
            if (pts.isEmpty()) continue
            val eps = if (stroke.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE) {
                max(0.25f, simplificationPt * 1.5f)
            } else {
                simplificationPt
            }
            val simplified = simplifyPolyline(pts, eps)
            ensureSolidMode()
            ensureStrokeColor(stroke.argbColor)
            if (abs(currentWidthPt - widthPt) > 0.01f) {
                appendLineWidth(sb, widthPt)
                currentWidthPt = widthPt
            }
            appendSmoothVectorPolyline(sb, simplified)
        }

        sb.append("Q\n")
    }

    private fun appendStudyTapes(
        sb: StringBuilder,
        pageHeightPt: Float,
        sx: Float,
        sy: Float,
        avgScale: Float,
        tapes: List<VectorTape>,
    ) {
        val visibleTapes = tapes.filter { !it.revealed && it.widthPx > 0f && it.heightPx > 0f }
        if (visibleTapes.isEmpty()) return

        val hatchStepPx = 18f
        val lineW = max(0.55f, 2.2f * avgScale)

        for (tape in visibleTapes) {
            val xPt = tape.xPx * sx
            val wPt = tape.widthPx * sx
            val hPt = tape.heightPx * sy
            val yBottomPt = pageHeightPt - (tape.yPx + tape.heightPx) * sy
            val yTopPt = yBottomPt + hPt

            // Clipped charcoal fill + crisp diagonal white hatch lines
            sb.append("q\n")
            appendNum(sb, xPt)
            sb.append(' ')
            appendNum(sb, yBottomPt)
            sb.append(' ')
            appendNum(sb, wPt)
            sb.append(' ')
            appendNum(sb, hPt)
            sb.append(" re W n\n")

            appendRgbFill(sb, 0xFF4A4A4A.toInt())
            appendNum(sb, xPt)
            sb.append(' ')
            appendNum(sb, yBottomPt)
            sb.append(' ')
            appendNum(sb, wPt)
            sb.append(' ')
            appendNum(sb, hPt)
            sb.append(" re f\n")

            appendRgbStroke(sb, 0xFFD8D8D8.toInt())
            appendLineWidth(sb, lineW)
            val spanPx = tape.heightPx
            var hx = tape.xPx - spanPx
            val endHx = tape.xPx + tape.widthPx + spanPx
            while (hx <= endHx) {
                appendMoveTo(sb, hx * sx, yBottomPt)
                appendLineTo(sb, (hx + spanPx) * sx, yTopPt)
                hx += hatchStepPx
            }
            sb.append("S\nQ\n")

            // Crisp black border
            sb.append("q 0 0 0 RG ")
            appendLineWidth(sb, lineW)
            appendNum(sb, xPt)
            sb.append(' ')
            appendNum(sb, yBottomPt)
            sb.append(' ')
            appendNum(sb, wPt)
            sb.append(' ')
            appendNum(sb, hPt)
            sb.append(" re S Q\n")
        }
    }

    /**
     * Emits a smooth curve using exact quadratic-to-cubic Bézier elevation (`c`) for cursive
     * handwriting, while preserving razor-sharp corners (`l`) for snapped shapes (lines,
     * rectangles, arrows, triangles) and sudden direction reversals (> 45°).
     */
    private fun appendSmoothVectorPolyline(sb: StringBuilder, pts: List<Pt2>) {
        val n = pts.size
        if (n == 0) return
        if (n == 1) {
            appendMoveTo(sb, pts[0].x, pts[0].y)
            appendLineTo(sb, pts[0].x + 0.02f, pts[0].y)
            sb.append("S\n")
            return
        }
        if (n == 2) {
            appendMoveTo(sb, pts[0].x, pts[0].y)
            appendLineTo(sb, pts[1].x, pts[1].y)
            sb.append("S\n")
            return
        }

        // Preserve crisp polygon corners for short geometric shapes (triangles, rectangles, arrows)
        if (n <= 6 && hasSharpCorners(pts)) {
            appendMoveTo(sb, pts[0].x, pts[0].y)
            for (i in 1 until n) {
                appendLineTo(sb, pts[i].x, pts[i].y)
            }
            sb.append("S\n")
            return
        }

        appendMoveTo(sb, pts[0].x, pts[0].y)
        var curX = pts[0].x
        var curY = pts[0].y
        for (i in 1 until n - 1) {
            val prev = pts[i - 1]
            val p = pts[i]
            val next = pts[i + 1]

            // Check corner sharpness: preserve crisp vertex if direction turns > ~50 deg
            val v1x = p.x - prev.x
            val v1y = p.y - prev.y
            val v2x = next.x - p.x
            val v2y = next.y - p.y
            val len1 = hypot(v1x.toDouble(), v1y.toDouble()).toFloat()
            val len2 = hypot(v2x.toDouble(), v2y.toDouble()).toFloat()
            val dotCos = if (len1 > 1e-4f && len2 > 1e-4f) {
                (v1x * v2x + v1y * v2y) / (len1 * len2)
            } else {
                1f
            }

            if (dotCos < 0.64f) {
                appendLineTo(sb, p.x, p.y)
                curX = p.x
                curY = p.y
            } else {
                val midX = (p.x + next.x) * 0.5f
                val midY = (p.y + next.y) * 0.5f
                // Exact degree elevation of quadratic Bezier (cur -> ctrl=p -> mid) to cubic Bezier
                val c1x = curX + (2f / 3f) * (p.x - curX)
                val c1y = curY + (2f / 3f) * (p.y - curY)
                val c2x = midX + (2f / 3f) * (p.x - midX)
                val c2y = midY + (2f / 3f) * (p.y - midY)
                appendCurveTo(sb, c1x, c1y, c2x, c2y, midX, midY)
                curX = midX
                curY = midY
            }
        }
        val last = pts[n - 1]
        appendLineTo(sb, last.x, last.y)
        sb.append("S\n")
    }

    private fun hasSharpCorners(pts: List<Pt2>): Boolean {
        for (i in 1 until pts.size - 1) {
            val v1x = pts[i].x - pts[i - 1].x
            val v1y = pts[i].y - pts[i - 1].y
            val v2x = pts[i + 1].x - pts[i].x
            val v2y = pts[i + 1].y - pts[i].y
            val len1 = hypot(v1x.toDouble(), v1y.toDouble()).toFloat()
            val len2 = hypot(v2x.toDouble(), v2y.toDouble()).toFloat()
            if (len1 > 2f && len2 > 2f) {
                val cosAngle = (v1x * v2x + v1y * v2y) / (len1 * len2)
                if (cosAngle < 0.65f) return true
            }
        }
        return false
    }

    /**
     * Emits a filled left/right ribbon polygon with smooth semicircular start & end caps for
     * pressure-sensitive Fountain / NeoBrush / Charcoal strokes.
     */
    private fun appendVariableWidthRibbon(sb: StringBuilder, pts: List<WeightedPt>) {
        val n = pts.size
        if (n < 2) return

        val nx = FloatArray(n)
        val ny = FloatArray(n)
        val tx = FloatArray(n)
        val ty = FloatArray(n)

        for (i in 0 until n) {
            var dx = 0f
            var dy = 0f
            if (i > 0) {
                val sx = pts[i].x - pts[i - 1].x
                val sy = pts[i].y - pts[i - 1].y
                val len = hypot(sx.toDouble(), sy.toDouble()).toFloat()
                if (len > 1e-4f) {
                    dx += sx / len
                    dy += sy / len
                }
            }
            if (i < n - 1) {
                val sx = pts[i + 1].x - pts[i].x
                val sy = pts[i + 1].y - pts[i].y
                val len = hypot(sx.toDouble(), sy.toDouble()).toFloat()
                if (len > 1e-4f) {
                    dx += sx / len
                    dy += sy / len
                }
            }
            val tLen = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (tLen > 1e-4f) {
                tx[i] = dx / tLen
                ty[i] = dy / tLen
            } else if (i > 0) {
                tx[i] = tx[i - 1]
                ty[i] = ty[i - 1]
            } else {
                tx[i] = 1f
                ty[i] = 0f
            }
            nx[i] = -ty[i]
            ny[i] = tx[i]
        }

        // Left side forward (0 .. n-1)
        appendMoveTo(sb, pts[0].x + nx[0] * pts[0].r, pts[0].y + ny[0] * pts[0].r)
        for (i in 1 until n) {
            appendLineTo(sb, pts[i].x + nx[i] * pts[i].r, pts[i].y + ny[i] * pts[i].r)
        }

        // Semicircular end cap around pts[n-1]
        val end = pts[n - 1]
        val endAngle = atan2(ny[n - 1].toDouble(), nx[n - 1].toDouble())
        val capSteps = 5
        for (s in 1 until capSteps) {
            val a = endAngle - (PI * s / capSteps)
            appendLineTo(sb, end.x + (cos(a) * end.r).toFloat(), end.y + (sin(a) * end.r).toFloat())
        }

        // Right side backward (n-1 .. 0)
        for (i in n - 1 downTo 0) {
            appendLineTo(sb, pts[i].x - nx[i] * pts[i].r, pts[i].y - ny[i] * pts[i].r)
        }

        // Semicircular start cap around pts[0]
        val start = pts[0]
        val startAngle = atan2((-ny[0]).toDouble(), (-nx[0]).toDouble())
        for (s in 1 until capSteps) {
            val a = startAngle - (PI * s / capSteps)
            appendLineTo(sb, start.x + (cos(a) * start.r).toFloat(), start.y + (sin(a) * start.r).toFloat())
        }

        sb.append("h f\n")
    }

    private fun computePressureWeightedPoints(
        raw: List<VectorPoint>,
        shapeType: Int,
        baseWidthPt: Float,
        pageHeightPt: Float,
        sx: Float,
        sy: Float,
    ): List<WeightedPt> {
        var maxRawP = 0f
        for (p in raw) {
            if (p.pressure > maxRawP) maxRawP = p.pressure
        }
        val divisor = if (maxRawP > 1.05f) 4096f else 1f
        val (minFactor, maxFactor) = when (shapeType) {
            ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE -> 0.24f to 1.12f
            ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE -> 0.40f to 1.04f
            else -> 0.28f to 1.04f // Fountain pen
        }
        val halfBase = baseWidthPt * 0.5f

        val out = ArrayList<WeightedPt>(raw.size)
        for (p in raw) {
            val px = p.x * sx
            val py = pageHeightPt - p.y * sy
            val normP = (p.pressure / divisor).coerceIn(0.05f, 1.0f)
            val r = max(0.14f, halfBase * (minFactor + (maxFactor - minFactor) * normP))
            if (out.isEmpty()) {
                out += WeightedPt(px, py, r)
            } else {
                val prev = out[out.lastIndex]
                val dx = px - prev.x
                val dy = py - prev.y
                if (dx * dx + dy * dy >= 0.01f) {
                    out += WeightedPt(px, py, r)
                }
            }
        }
        // 3-tap smoothing of radii to eliminate micro pressure jitter
        if (out.size >= 3) {
            val smoothed = FloatArray(out.size)
            smoothed[0] = out[0].r
            smoothed[out.lastIndex] = out[out.lastIndex].r
            for (i in 1 until out.lastIndex) {
                smoothed[i] = out[i - 1].r * 0.25f + out[i].r * 0.50f + out[i + 1].r * 0.25f
            }
            for (i in out.indices) {
                out[i] = out[i].copy(r = smoothed[i])
            }
        }
        return out
    }

    private fun mapAndDeduplicate2D(
        raw: List<VectorPoint>,
        pageHeightPt: Float,
        sx: Float,
        sy: Float,
    ): List<Pt2> {
        val out = ArrayList<Pt2>(raw.size)
        for (p in raw) {
            val px = p.x * sx
            val py = pageHeightPt - p.y * sy
            if (out.isEmpty()) {
                out += Pt2(px, py)
            } else {
                val prev = out[out.lastIndex]
                val dx = px - prev.x
                val dy = py - prev.y
                if (dx * dx + dy * dy >= 0.0064f) { // >= 0.08 pt apart
                    out += Pt2(px, py)
                }
            }
        }
        return out
    }

    /**
     * Iterative Ramer-Douglas-Peucker simplification (safe on arbitrarily long strokes).
     */
    internal fun simplifyPolyline(pts: List<Pt2>, epsilonPt: Float): List<Pt2> {
        val n = pts.size
        if (n <= 2 || epsilonPt <= 0f) return pts
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val epsSq = epsilonPt * epsilonPt

        val stackStart = IntArray(64)
        val stackEnd = IntArray(64)
        var sp = 0
        stackStart[sp] = 0
        stackEnd[sp] = n - 1
        sp++

        var sArr = stackStart
        var eArr = stackEnd

        while (sp > 0) {
            sp--
            val start = sArr[sp]
            val end = eArr[sp]
            if (end - start <= 1) continue

            val a = pts[start]
            val b = pts[end]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val abLenSq = abx * abx + aby * aby

            var maxDistSq = -1f
            var splitIdx = start
            for (i in start + 1 until end) {
                val p = pts[i]
                val distSq = if (abLenSq < 1e-8f) {
                    val dx = p.x - a.x
                    val dy = p.y - a.y
                    dx * dx + dy * dy
                } else {
                    val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / abLenSq).coerceIn(0f, 1f)
                    val projX = a.x + t * abx
                    val projY = a.y + t * aby
                    val dx = p.x - projX
                    val dy = p.y - projY
                    dx * dx + dy * dy
                }
                if (distSq > maxDistSq) {
                    maxDistSq = distSq
                    splitIdx = i
                }
            }
            if (maxDistSq > epsSq) {
                keep[splitIdx] = true
                if (sp + 2 >= sArr.size) {
                    sArr = sArr.copyOf(sArr.size * 2)
                    eArr = eArr.copyOf(eArr.size * 2)
                }
                sArr[sp] = start
                eArr[sp] = splitIdx
                sp++
                sArr[sp] = splitIdx
                eArr[sp] = end
                sp++
            }
        }

        val out = ArrayList<Pt2>(n / 2 + 2)
        for (i in 0 until n) {
            if (keep[i]) out += pts[i]
        }
        return out
    }

    internal fun simplifyWeightedPolyline(pts: List<WeightedPt>, epsilonPt: Float): List<WeightedPt> {
        val n = pts.size
        if (n <= 2 || epsilonPt <= 0f) return pts
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val epsSq = epsilonPt * epsilonPt
        val radiusWeight = 2.5f

        var sArr = IntArray(64)
        var eArr = IntArray(64)
        var sp = 0
        sArr[sp] = 0
        eArr[sp] = n - 1
        sp++

        while (sp > 0) {
            sp--
            val start = sArr[sp]
            val end = eArr[sp]
            if (end - start <= 1) continue

            val a = pts[start]
            val b = pts[end]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val abLenSq = abx * abx + aby * aby

            var maxDistSq = -1f
            var splitIdx = start
            for (i in start + 1 until end) {
                val p = pts[i]
                val t = if (abLenSq < 1e-8f) {
                    0.5f
                } else {
                    (((p.x - a.x) * abx + (p.y - a.y) * aby) / abLenSq).coerceIn(0f, 1f)
                }
                val dx = p.x - (a.x + t * abx)
                val dy = p.y - (a.y + t * aby)
                val dr = (p.r - (a.r + t * (b.r - a.r))) * radiusWeight
                val distSq = dx * dx + dy * dy + dr * dr
                if (distSq > maxDistSq) {
                    maxDistSq = distSq
                    splitIdx = i
                }
            }
            if (maxDistSq > epsSq) {
                keep[splitIdx] = true
                if (sp + 2 >= sArr.size) {
                    sArr = sArr.copyOf(sArr.size * 2)
                    eArr = eArr.copyOf(eArr.size * 2)
                }
                sArr[sp] = start
                eArr[sp] = splitIdx
                sp++
                sArr[sp] = splitIdx
                eArr[sp] = end
                sp++
            }
        }

        val out = ArrayList<WeightedPt>(n / 2 + 2)
        for (i in 0 until n) {
            if (keep[i]) out += pts[i]
        }
        return out
    }

    private fun appendRgbStroke(sb: StringBuilder, argb: Int) {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        appendColorComponent(sb, r)
        sb.append(' ')
        appendColorComponent(sb, g)
        sb.append(' ')
        appendColorComponent(sb, b)
        sb.append(" RG\n")
    }

    private fun appendRgbFill(sb: StringBuilder, argb: Int) {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        appendColorComponent(sb, r)
        sb.append(' ')
        appendColorComponent(sb, g)
        sb.append(' ')
        appendColorComponent(sb, b)
        sb.append(" rg\n")
    }

    private fun appendLineWidth(sb: StringBuilder, widthPt: Float) {
        appendTwoDec(sb, widthPt)
        sb.append(" w\n")
    }

    private fun appendMoveTo(sb: StringBuilder, x: Float, y: Float) {
        appendNum(sb, x)
        sb.append(' ')
        appendNum(sb, y)
        sb.append(" m\n")
    }

    private fun appendLineTo(sb: StringBuilder, x: Float, y: Float) {
        appendNum(sb, x)
        sb.append(' ')
        appendNum(sb, y)
        sb.append(" l\n")
    }

    private fun appendCurveTo(
        sb: StringBuilder,
        c1x: Float,
        c1y: Float,
        c2x: Float,
        c2y: Float,
        x: Float,
        y: Float,
    ) {
        appendNum(sb, c1x)
        sb.append(' ')
        appendNum(sb, c1y)
        sb.append(' ')
        appendNum(sb, c2x)
        sb.append(' ')
        appendNum(sb, c2y)
        sb.append(' ')
        appendNum(sb, x)
        sb.append(' ')
        appendNum(sb, y)
        sb.append(" c\n")
    }

    /** Fast 1-decimal coordinate formatter (0.1 pt = 0.035 mm precision, zero String.format allocation). */
    internal fun appendNum(sb: StringBuilder, value: Float) {
        val safe = if (value.isFinite()) value else 0f
        val scaled = (safe * 10f).roundToInt()
        if (scaled == 0) {
            sb.append('0')
            return
        }
        val neg = scaled < 0
        val absScaled = abs(scaled)
        if (neg) sb.append('-')
        val intPart = absScaled / 10
        val fracPart = absScaled % 10
        sb.append(intPart)
        if (fracPart != 0) {
            sb.append('.').append(fracPart)
        }
    }

    private fun appendTwoDec(sb: StringBuilder, value: Float) {
        val safe = if (value.isFinite()) value else 0f
        val scaled = (safe * 100f).roundToInt()
        if (scaled == 0) {
            sb.append('0')
            return
        }
        val neg = scaled < 0
        val absScaled = abs(scaled)
        if (neg) sb.append('-')
        val intPart = absScaled / 100
        val fracPart = absScaled % 100
        sb.append(intPart)
        if (fracPart != 0) {
            sb.append('.')
            val tens = fracPart / 10
            val ones = fracPart % 10
            sb.append(tens)
            if (ones != 0) sb.append(ones)
        }
    }

    private fun appendColorComponent(sb: StringBuilder, value: Float) {
        val scaled = (value.coerceIn(0f, 1f) * 1000f).roundToInt()
        if (scaled == 0) {
            sb.append('0')
            return
        }
        if (scaled == 1000) {
            sb.append('1')
            return
        }
        sb.append("0.")
        val d1 = scaled / 100
        val d2 = (scaled / 10) % 10
        val d3 = scaled % 10
        sb.append(d1)
        if (d2 != 0 || d3 != 0) {
            sb.append(d2)
            if (d3 != 0) sb.append(d3)
        }
    }

    private fun appendPrecise(sb: StringBuilder, value: Float) {
        val safe = if (value.isFinite()) value else 0f
        val scaled = (safe * 10000f).roundToInt()
        if (scaled == 0) {
            sb.append('0')
            return
        }
        val neg = scaled < 0
        val absScaled = abs(scaled)
        if (neg) sb.append('-')
        val intPart = absScaled / 10000
        var frac = absScaled % 10000
        sb.append(intPart)
        if (frac != 0) {
            sb.append('.')
            val digits = CharArray(4)
            digits[0] = ('0'.code + (frac / 1000)).toChar()
            digits[1] = ('0'.code + ((frac / 100) % 10)).toChar()
            digits[2] = ('0'.code + ((frac / 10) % 10)).toChar()
            digits[3] = ('0'.code + (frac % 10)).toChar()
            var end = 4
            while (end > 1 && digits[end - 1] == '0') end--
            sb.append(digits, 0, end)
        }
    }
}
