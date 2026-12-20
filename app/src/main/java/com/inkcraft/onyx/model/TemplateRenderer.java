package com.inkcraft.onyx.model;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Draws crisp monochrome E-Ink page templates (Blank, Ruled, Grid, Dot Grid, Cornell).
 * Supports clipping to a dirty rect so partial erase redraws seamlessly restore template lines.
 */
public final class TemplateRenderer {

    private static final int LINE_COLOR = 0xFFB8B8B8;
    private static final int MARGIN_COLOR = 0xFF888888;
    private static final int DOT_COLOR = 0xFF8C8C8C;

    private TemplateRenderer() {
    }

    public static void drawTemplate(@NonNull Canvas canvas,
                                    int width,
                                    int height,
                                    @Nullable PageTemplate template,
                                    @Nullable RectF clipRect) {
        if (width <= 0 || height <= 0) {
            return;
        }
        int saveCount = canvas.save();
        if (clipRect != null) {
            canvas.clipRect(clipRect);
        }
        Paint bgPaint = new Paint();
        bgPaint.setColor(Color.WHITE);
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setAntiAlias(false);
        if (clipRect != null) {
            canvas.drawRect(clipRect, bgPaint);
        } else {
            canvas.drawRect(0f, 0f, width, height, bgPaint);
        }

        PageTemplate effective = template != null ? template : PageTemplate.BLANK;
        switch (effective) {
            case LINED:
                drawLined(canvas, width, height, Math.max(48f, height / 28f), false);
                break;
            case WIDE_LINED:
                drawLined(canvas, width, height, Math.max(64f, height / 20f), false);
                break;
            case GRID:
                drawGrid(canvas, width, height, Math.max(44f, width / 24f));
                break;
            case MEDIUM_GRID:
                drawGrid(canvas, width, height, Math.max(36f, width / 30f));
                break;
            case SMALL_GRID:
                drawGrid(canvas, width, height, Math.max(28f, width / 38f));
                break;
            case DOTTED:
                drawDotted(canvas, width, height, Math.max(44f, width / 24f));
                break;
            case CORNELL:
                drawCornell(canvas, width, height);
                break;
            case BLANK:
            default:
                break;
        }
        canvas.restoreToCount(saveCount);
    }

    public static void drawTemplate(@NonNull Canvas canvas,
                                    @NonNull Rect bounds,
                                    @Nullable PageTemplate template) {
        drawTemplate(canvas, bounds.width(), bounds.height(), template, null);
    }

    /**
     * Pure JVM-testable helper returning the exact [GridLayout] used on a page of size
     * [pageWidth] x [pageHeight] for grid templates (`GRID`, `MEDIUM_GRID`, `SMALL_GRID`),
     * or `null` for non-grid templates. Shared by both full-page rendering and scaled thumbnails
     * so Page Overview thumbnails match the live editor grid 1:1.
     */
    @Nullable
    public static GridLayout computeTemplateGridForPage(int pageWidth,
                                                        int pageHeight,
                                                        @Nullable PageTemplate template) {
        if (pageWidth <= 0 || pageHeight <= 0 || template == null) {
            return null;
        }
        switch (template) {
            case GRID:
                return computeGridLayout(pageWidth, pageHeight, Math.max(44f, pageWidth / 24f));
            case MEDIUM_GRID:
                return computeGridLayout(pageWidth, pageHeight, Math.max(36f, pageWidth / 30f));
            case SMALL_GRID:
                return computeGridLayout(pageWidth, pageHeight, Math.max(28f, pageWidth / 38f));
            default:
                return null;
        }
    }

    /**
     * Draws an exact 1:1 scaled projection of [template] from real page space
     * ([pageWidth] x [pageHeight], e.g. 1754x2480 ISO A4) into thumbnail pixel space
     * ([thumbWidth] x [thumbHeight]), using crisp hairline widths so every grid square, ruled line,
     * dot, and Cornell divider aligns identically with the handwriting on the real page.
     */
    public static void drawScaledThumbnailTemplate(@NonNull Canvas canvas,
                                                   int thumbWidth,
                                                   int thumbHeight,
                                                   int pageWidth,
                                                   int pageHeight,
                                                   @Nullable PageTemplate template) {
        if (thumbWidth <= 0 || thumbHeight <= 0) {
            return;
        }
        int safePageW = pageWidth > 0 ? pageWidth : 1754;
        int safePageH = pageHeight > 0 ? pageHeight : 2480;
        float sx = (float) thumbWidth / (float) safePageW;
        float sy = (float) thumbHeight / (float) safePageH;

        canvas.drawColor(Color.WHITE);
        PageTemplate effective = template != null ? template : PageTemplate.BLANK;

        // Crisp 1px non-antialiased hairline in light gray keeps 92%+ of every cell pure #FFFFFF white
        // (eliminating the gray haze caused by 2-3px antialiased lines averaging during ImageView downscaling).
        Paint linePaint = new Paint();
        linePaint.setAntiAlias(false);
        linePaint.setColor(0xFFD0D0D0);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(0f);

        Paint dividerPaint = createLinePaint(MARGIN_COLOR, Math.max(1.1f, thumbWidth / 320f));

        switch (effective) {
            case LINED:
                drawScaledLined(canvas, safePageW, safePageH, Math.max(48f, safePageH / 28f), sx, sy, linePaint);
                break;
            case WIDE_LINED:
                drawScaledLined(canvas, safePageW, safePageH, Math.max(64f, safePageH / 20f), sx, sy, linePaint);
                break;
            case GRID:
            case MEDIUM_GRID:
            case SMALL_GRID: {
                GridLayout g = computeTemplateGridForPage(safePageW, safePageH, effective);
                if (g != null) {
                    float left = Math.round(g.left * sx);
                    float right = Math.round(g.right * sx);
                    float top = Math.round(g.top * sy);
                    float bottom = Math.round(g.bottom * sy);
                    for (int c = 0; c <= g.cols; c++) {
                        float x = Math.round((g.left + c * g.step) * sx);
                        canvas.drawLine(x, top, x, bottom, linePaint);
                    }
                    for (int r = 0; r <= g.rows; r++) {
                        float y = Math.round((g.top + r * g.step) * sy);
                        canvas.drawLine(left, y, right, y, linePaint);
                    }
                }
                break;
            }
            case DOTTED: {
                float step = Math.max(44f, safePageW / 24f);
                Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                dotPaint.setColor(DOT_COLOR);
                dotPaint.setStyle(Paint.Style.FILL);
                float radius = Math.max(0.8f, step * sx * 0.08f);
                float marginX = step * 0.7f;
                float marginY = step * 0.7f;
                for (float y = marginY; y <= safePageH - marginY; y += step) {
                    for (float x = marginX; x <= safePageW - marginX; x += step) {
                        canvas.drawCircle(x * sx, y * sy, radius, dotPaint);
                    }
                }
                break;
            }
            case CORNELL: {
                float headerY = safePageH * 0.10f;
                float summaryY = safePageH * 0.82f;
                float cueX = safePageW * 0.28f;
                float spacing = Math.max(48f, (summaryY - headerY) / 22f);
                for (float y = headerY + spacing; y < summaryY - spacing * 0.3f; y += spacing) {
                    canvas.drawLine((cueX + 12f) * sx, y * sy, (safePageW * 0.96f) * sx, y * sy, linePaint);
                }
                for (float y = summaryY + spacing; y < safePageH - spacing * 0.4f; y += spacing) {
                    canvas.drawLine((safePageW * 0.04f) * sx, y * sy, (safePageW * 0.96f) * sx, y * sy, linePaint);
                }
                canvas.drawLine((safePageW * 0.04f) * sx, headerY * sy, (safePageW * 0.96f) * sx, headerY * sy, dividerPaint);
                canvas.drawLine((safePageW * 0.04f) * sx, summaryY * sy, (safePageW * 0.96f) * sx, summaryY * sy, dividerPaint);
                canvas.drawLine(cueX * sx, headerY * sy, cueX * sx, summaryY * sy, dividerPaint);
                break;
            }
            case BLANK:
            default:
                break;
        }
    }

    private static void drawScaledLined(Canvas canvas,
                                        int pageWidth,
                                        int pageHeight,
                                        float spacing,
                                        float sx,
                                        float sy,
                                        Paint linePaint) {
        float topMargin = spacing * 1.8f;
        float marginX = pageWidth * 0.04f;
        float left = Math.round(marginX * sx);
        float right = Math.round((pageWidth - marginX) * sx);
        for (float y = topMargin; y < pageHeight - spacing * 0.5f; y += spacing) {
            float ty = Math.round(y * sy);
            canvas.drawLine(left, ty, right, ty, linePaint);
        }
    }

    private static void drawLined(Canvas canvas, int width, int height, float spacing, boolean withMargin) {
        Paint linePaint = createLinePaint(LINE_COLOR, 1.5f);
        float topMargin = spacing * 1.8f;
        float marginX = width * 0.04f;
        for (float y = topMargin; y < height - spacing * 0.5f; y += spacing) {
            canvas.drawLine(marginX, y, width - marginX, y, linePaint);
        }
        if (withMargin) {
            Paint marginPaint = createLinePaint(MARGIN_COLOR, 2.0f);
            float cueX = width * 0.14f;
            canvas.drawLine(cueX, 0f, cueX, height, marginPaint);
        }
    }

    /**
     * Exact integer-cell grid geometry centered symmetrically inside [width] x [height],
     * preventing floating-point drift and cut-off partial squares on right/bottom edges.
     */
    public static final class GridLayout {
        public final int cols;
        public final int rows;
        public final float step;
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;

        public GridLayout(int cols, int rows, float step, float left, float top, float right, float bottom) {
            this.cols = cols;
            this.rows = rows;
            this.step = step;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }

    @NonNull
    public static GridLayout computeGridLayout(int width, int height, float step) {
        float safeStep = Math.max(8f, step);
        float minMargin = safeStep * 0.45f;
        int cols = Math.max(1, (int) Math.floor((width - minMargin * 2f) / safeStep));
        int rows = Math.max(1, (int) Math.floor((height - minMargin * 2f) / safeStep));
        float gridW = cols * safeStep;
        float gridH = rows * safeStep;
        float left = (width - gridW) * 0.5f;
        float top = (height - gridH) * 0.5f;
        return new GridLayout(cols, rows, safeStep, left, top, left + gridW, top + gridH);
    }

    private static void drawGrid(Canvas canvas, int width, int height, float step) {
        Paint linePaint = createLinePaint(LINE_COLOR, 1.25f);
        GridLayout g = computeGridLayout(width, height, step);
        for (int c = 0; c <= g.cols; c++) {
            float x = g.left + c * g.step;
            canvas.drawLine(x, g.top, x, g.bottom, linePaint);
        }
        for (int r = 0; r <= g.rows; r++) {
            float y = g.top + r * g.step;
            canvas.drawLine(g.left, y, g.right, y, linePaint);
        }
    }

    private static void drawDotted(Canvas canvas, int width, int height, float step) {
        Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotPaint.setColor(DOT_COLOR);
        dotPaint.setStyle(Paint.Style.FILL);
        float radius = Math.max(1.8f, step * 0.04f);
        float marginX = step * 0.7f;
        float marginY = step * 0.7f;
        for (float y = marginY; y <= height - marginY; y += step) {
            for (float x = marginX; x <= width - marginX; x += step) {
                canvas.drawCircle(x, y, radius, dotPaint);
            }
        }
    }

    private static void drawCornell(Canvas canvas, int width, int height) {
        float headerY = height * 0.10f;
        float summaryY = height * 0.82f;
        float cueX = width * 0.28f;
        float spacing = Math.max(48f, (summaryY - headerY) / 22f);

        Paint linePaint = createLinePaint(LINE_COLOR, 1.4f);
        for (float y = headerY + spacing; y < summaryY - spacing * 0.3f; y += spacing) {
            canvas.drawLine(cueX + 12f, y, width * 0.96f, y, linePaint);
        }
        for (float y = summaryY + spacing; y < height - spacing * 0.4f; y += spacing) {
            canvas.drawLine(width * 0.04f, y, width * 0.96f, y, linePaint);
        }

        Paint dividerPaint = createLinePaint(MARGIN_COLOR, 2.5f);
        canvas.drawLine(width * 0.04f, headerY, width * 0.96f, headerY, dividerPaint);
        canvas.drawLine(width * 0.04f, summaryY, width * 0.96f, summaryY, dividerPaint);
        canvas.drawLine(cueX, headerY, cueX, summaryY, dividerPaint);
    }

    private static Paint createLinePaint(int color, float strokeWidth) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(strokeWidth);
        return paint;
    }
}
