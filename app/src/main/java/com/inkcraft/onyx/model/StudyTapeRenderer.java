package com.inkcraft.onyx.model;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * Monochrome E-Ink Study Tape renderer & geometry helper for active-recall exam drills:
 *  - Covered: opaque charcoal-gray fill with crisp diagonal white stripes + black border.
 *  - Revealed: transparent interior exposing formulas underneath + subtle dashed outline.
 */
public final class StudyTapeRenderer {

    private static final float MIN_TAPE_WIDTH_PX = 56f;
    private static final float MIN_TAPE_HEIGHT_PX = 44f;
    private static final float VERTICAL_PAD_PX = 10f;
    private static final float HORIZONTAL_PAD_PX = 8f;
    public static final float DIRTY_RECT_PAD_PX = 20f;

    private StudyTapeRenderer() {
    }

    /**
     * Pure JVM helper returning padded Page-Space bounds [left, top, right, bottom] for a single tape.
     */
    @Nullable
    public static float[] computeDirtyBoundsArray(@Nullable StudyTape tape) {
        if (tape == null) {
            return null;
        }
        return new float[]{
                tape.getX() - DIRTY_RECT_PAD_PX,
                tape.getY() - DIRTY_RECT_PAD_PX,
                tape.getX() + tape.getWidth() + DIRTY_RECT_PAD_PX,
                tape.getY() + tape.getHeight() + DIRTY_RECT_PAD_PX
        };
    }

    /**
     * Pure JVM helper returning the padded Page-Space union [left, top, right, bottom] across tapes.
     */
    @Nullable
    public static float[] computeUnionDirtyBoundsArray(@Nullable List<StudyTape> tapes) {
        if (tapes == null || tapes.isEmpty()) {
            return null;
        }
        float minL = Float.MAX_VALUE;
        float minT = Float.MAX_VALUE;
        float maxR = -Float.MAX_VALUE;
        float maxB = -Float.MAX_VALUE;
        boolean found = false;
        for (StudyTape t : tapes) {
            float[] b = computeDirtyBoundsArray(t);
            if (b == null) continue;
            if (!found) {
                minL = b[0];
                minT = b[1];
                maxR = b[2];
                maxB = b[3];
                found = true;
            } else {
                minL = Math.min(minL, b[0]);
                minT = Math.min(minT, b[1]);
                maxR = Math.max(maxR, b[2]);
                maxB = Math.max(maxB, b[3]);
            }
        }
        return found ? new float[]{minL, minT, maxR, maxB} : null;
    }

    /**
     * Returns the padded Page-Space bounding rectangle for a single Study Tape strip,
     * covering its border, rounded corners, and dashed revealed outline for partial E-Ink refresh.
     */
    @Nullable
    public static RectF computeDirtyPageRect(@Nullable StudyTape tape) {
        float[] b = computeDirtyBoundsArray(tape);
        return b != null ? new RectF(b[0], b[1], b[2], b[3]) : null;
    }

    /**
     * Returns the padded Page-Space union rectangle covering all given Study Tapes (or null if empty).
     */
    @Nullable
    public static RectF computeUnionDirtyPageRect(@Nullable List<StudyTape> tapes) {
        float[] b = computeUnionDirtyBoundsArray(tapes);
        return b != null ? new RectF(b[0], b[1], b[2], b[3]) : null;
    }

    @NonNull
    public static StudyTape createFromSwipeBounds(
            @NonNull String pageId,
            float minX,
            float minY,
            float maxX,
            float maxY) {
        float left = minX - HORIZONTAL_PAD_PX;
        float top = minY - VERTICAL_PAD_PX;
        float rawW = Math.max(0f, maxX - minX) + HORIZONTAL_PAD_PX * 2f;
        float rawH = Math.max(0f, maxY - minY) + VERTICAL_PAD_PX * 2f;
        float cx = left + rawW * 0.5f;
        float cy = top + rawH * 0.5f;
        float w = Math.max(MIN_TAPE_WIDTH_PX, rawW);
        float h = Math.max(MIN_TAPE_HEIGHT_PX, rawH);
        return new StudyTape(
                UUID.randomUUID().toString(),
                pageId,
                Math.max(0f, cx - w * 0.5f),
                Math.max(0f, cy - h * 0.5f),
                w,
                h,
                false,
                System.currentTimeMillis()
        );
    }

    public static void drawStudyTapes(
            @NonNull Canvas canvas,
            @Nullable List<StudyTape> tapes,
            boolean skipRevealed) {
        drawStudyTapesInRect(canvas, tapes, skipRevealed, null);
    }

    public static void drawStudyTapesInRect(
            @NonNull Canvas canvas,
            @Nullable List<StudyTape> tapes,
            boolean skipRevealed,
            @Nullable RectF pageDirtyClip) {
        if (tapes == null || tapes.isEmpty()) {
            return;
        }
        Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xFF4A4A4A);

        Paint hatchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        hatchPaint.setStyle(Paint.Style.STROKE);
        hatchPaint.setColor(0xFFD8D8D8);
        hatchPaint.setStrokeWidth(2.2f);

        Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setColor(Color.BLACK);
        borderPaint.setStrokeWidth(2.2f);

        Paint revealedOutlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        revealedOutlinePaint.setStyle(Paint.Style.STROKE);
        revealedOutlinePaint.setColor(0xFF7A7A7A);
        revealedOutlinePaint.setStrokeWidth(2.0f);
        revealedOutlinePaint.setPathEffect(new DashPathEffect(new float[]{10f, 7f}, 0f));

        RectF rect = new RectF();
        RectF testRect = new RectF();
        for (StudyTape tape : tapes) {
            if (tape == null) continue;
            if (tape.getRevealed() && skipRevealed) continue;
            rect.set(tape.getX(), tape.getY(), tape.getX() + tape.getWidth(), tape.getY() + tape.getHeight());
            if (pageDirtyClip != null) {
                testRect.set(rect);
                testRect.inset(-6f, -6f);
                if (!RectF.intersects(testRect, pageDirtyClip)) {
                    continue;
                }
            }
            if (tape.getRevealed()) {
                canvas.drawRoundRect(rect, 5f, 5f, revealedOutlinePaint);
            } else {
                int save = canvas.save();
                canvas.clipRect(rect);
                canvas.drawRect(rect, fillPaint);
                float span = rect.height();
                float step = 18f;
                for (float x = rect.left - span; x <= rect.right + span; x += step) {
                    canvas.drawLine(x, rect.bottom, x + span, rect.top, hatchPaint);
                }
                canvas.restoreToCount(save);
                canvas.drawRoundRect(rect, 4f, 4f, borderPaint);
            }
        }
    }
}
