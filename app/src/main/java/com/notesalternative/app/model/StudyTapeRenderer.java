package com.notesalternative.app.model;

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

    private StudyTapeRenderer() {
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
        for (StudyTape tape : tapes) {
            if (tape == null) continue;
            if (tape.getRevealed() && skipRevealed) continue;
            rect.set(tape.getX(), tape.getY(), tape.getX() + tape.getWidth(), tape.getY() + tape.getHeight());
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
