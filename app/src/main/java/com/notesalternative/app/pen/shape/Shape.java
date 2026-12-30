package com.notesalternative.app.pen.shape;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;

import com.notesalternative.app.pen.data.ShapeFactory;
import com.notesalternative.app.pen.data.ShapeTexture;
import com.notesalternative.app.pen.data.StrokeColor;
import com.notesalternative.app.pen.helper.RendererHelper;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.PenUtils;
import com.onyx.android.sdk.pen.data.TouchPointList;
import com.onyx.android.sdk.utils.ResManager;

import java.util.List;

public class Shape {
    // 1 inch = 25.4 mm (SI unit definition). Used in mmToPx() to convert
    // millimetre stroke widths to pixel-based rendering units.
    private static final float MM_OF_ONE_INCH = 25.4f;

    protected int shapeType;
    protected int texture;
    protected int strokeColor;
    protected float strokeWidth;
    protected boolean transparent;

    public TouchPointList touchPointList;

    protected RectF boundingRect;
    protected RectF originRect;

    public Shape() {
    }

    public Shape(TouchPointList touchPointList) {
        this.touchPointList = touchPointList;
    }

    public void setTransparent(boolean transparent) {
        this.transparent = transparent;
    }

    public boolean isTransparent() {
        return transparent;
    }

    public Shape setShapeType(int shapeType) {
        this.shapeType = shapeType;
        return this;
    }

    public Shape setTexture(int texture) {
        this.texture = texture;
        return this;
    }

    public Shape setStrokeColor(int strokeColor) {
        this.strokeColor = strokeColor;
        return this;
    }

    public Shape setStrokeWidth(float strokeWidth) {
        this.strokeWidth = strokeWidth;
        return this;
    }

    public Shape setTouchPointList(TouchPointList touchPointList) {
        this.touchPointList = touchPointList;
        return this;
    }

    public RectF getBoundingRect() {
        return boundingRect;
    }

    public int getShapeType() {
        return shapeType;
    }

    public int getTexture() {
        return texture;
    }

    public TouchPointList getTouchPointList() {
        return touchPointList;
    }

    public void setBoundingRect(RectF boundingRect) {
        this.boundingRect = boundingRect;
    }

    public RectF getOriginRect() {
        return originRect;
    }

    public void setOriginRect(RectF originRect) {
        this.originRect = originRect;
    }

    public int getStrokeColor() {
        return strokeColor;
    }

    public float getStrokeWidth() {
        return strokeWidth;
    }

    public void updateShapeRect() {
        List<TouchPoint> list = touchPointList.getPoints();
        for(TouchPoint touchPoint: list) {
            if (touchPoint == null) {
                continue;
            }
            if (originRect == null) {
                originRect = new RectF(touchPoint.x, touchPoint.y, touchPoint.x, touchPoint.y);
            } else {
                originRect.union(touchPoint.x, touchPoint.y);
            }
        }
        boundingRect = new RectF(originRect);
    }

    public void render(final RendererHelper.RenderContext renderContext) {
    }

    public boolean isDashed() {
        return ShapeTexture.isDashed(texture);
    }

    /**
     * Crisp dashed polyline renderer shared by all pen types when {@link ShapeTexture#FLAG_DASHED}
     * is set, ensuring identical dash appearance across live canvas, partial refresh, and PDF export.
     */
    protected void renderDashedPolyline(final RendererHelper.RenderContext renderContext) {
        if (touchPointList == null) {
            return;
        }
        List<TouchPoint> points = touchPointList.getPoints();
        if (points == null || points.isEmpty()) {
            return;
        }
        Paint paint = renderContext.paint;
        Paint saved = new Paint(paint);
        applyStrokeStyle(renderContext);
        boolean isMarker = (shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE);
        if (isMarker) {
            if (!renderContext.isColorExport) {
                paint.setColor(StrokeColor.toEinkDisplayColor(strokeColor, true));
            }
            if (!isTransparent()) {
                paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DARKEN));
            }
        }
        float w = Math.max(2f, getRenderStrokeWidth());
        float dashOn = Math.max(14f, w * 4.0f);
        float dashOff = Math.max(10f, w * 2.8f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(w);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setPathEffect(new DashPathEffect(new float[]{dashOn, dashOff}, 0f));

        Canvas canvas = renderContext.canvas;
        if (points.size() == 1) {
            TouchPoint p = points.get(0);
            if (p != null) {
                canvas.drawPoint(p.x, p.y, paint);
            }
        } else {
            Path path = new Path();
            boolean started = false;
            for (TouchPoint p : points) {
                if (p == null) continue;
                if (!started) {
                    path.moveTo(p.x, p.y);
                    started = true;
                } else {
                    path.lineTo(p.x, p.y);
                }
            }
            if (started) {
                canvas.drawPath(path, paint);
            }
        }
        paint.set(saved);
    }

    public void applyStrokeStyle(RendererHelper.RenderContext renderContext) {
        Paint paint = renderContext.paint;
        paint.setStrokeWidth(getRenderStrokeWidth());
        paint.setColor(strokeColor);
        paint.setAntiAlias(true);
        paint.setDither(true);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeMiter(4.0f);
        paint.setPathEffect(null);
        if (isTransparent()) {
            paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        } else {
            paint.setXfermode(null);
        }
    }

    public float getRenderStrokeWidth() {
        float renderStrokeWidth = getBaseRenderStrokeWidth();
        return isTransparent() ? (renderStrokeWidth + PenUtils.ERASE_EXTRA_STROKE_WIDTH) : renderStrokeWidth;
    }

    protected float getBaseRenderStrokeWidth() {
        return mmToPx(getStrokeWidth());
    }

    protected float mmToPx(float mm) {
        return mm * ResManager.getAppContext().getResources().getDisplayMetrics().densityDpi
                / MM_OF_ONE_INCH;
    }

    public boolean hitTestPoints(TouchPointList pointList, float radius) {
        for (TouchPoint touchPoint : pointList.getPoints()) {
            if (hitTest(touchPoint.getX(), touchPoint.getY(), radius)) {
                return true;
            }
        }
        return false;
    }

    public boolean fastHitTest(float x, float y, float radius) {
        if (boundingRect == null) {
            return false;
        }
        RectF hitRect = new RectF(boundingRect);
        hitRect.inset(-radius, -radius);
        return hitRect.contains(x, y);
    }

    private float safeHalfStrokeWidth() {
        try {
            if (ResManager.getAppContext() != null) {
                return Math.max(0f, getRenderStrokeWidth() * 0.5f);
            }
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    public boolean hitTest(float x, float y, float radius) {
        if (touchPointList == null) {
            return false;
        }
        final List<TouchPoint> points = touchPointList.getPoints();
        if (points == null || points.isEmpty()) {
            return false;
        }
        final float limit = radius + safeHalfStrokeWidth();
        float[] point = new float[]{x, y};
        Matrix invertMatrix = new Matrix();
        invertMatrix.mapPoints(point);
        if (points.size() == 1) {
            TouchPoint single = points.get(0);
            if (single == null) {
                return false;
            }
            return hitTest(single.getX(), single.getY(), single.getX(), single.getY(),
                    point[0], point[1], limit);
        }
        boolean hit = false;
        for (int i = 0; i < points.size() - 1; ++i) {
            TouchPoint first = points.get(i);
            TouchPoint second = points.get(i + 1);
            if (first == null || second == null) {
                continue;
            }
            boolean isIntersect = hitTest(first.getX(),
                    first.getY(),
                    second.getX(),
                    second.getY(),
                    point[0], point[1], limit);
            if (isIntersect) {
                hit = true;
                break;
            }
        }
        return hit;
    }

    private boolean hitTest(final float x1, final float y1, final float x2,
                                  final float y2, final float x, final float y, float limit) {
        float value = distance(x1, y1, x2, y2, x, y);
        return value <= limit;
    }

    private float distance(float x1, float y1, float x2, float y2, float x, float y) {
        float A = x - x1;
        float B = y - y1;
        float C = x2 - x1;
        float D = y2 - y1;

        float dot = A * C + B * D;
        float lenSq = C * C + D * D;
        float param = -1.0f;
        if (lenSq!= 0) {
            param = dot / lenSq;
        }

        float xx, yy;

        if (param < 0) {
            xx = x1;
            yy = y1;
        } else if (param > 1) {
            xx = x2;
            yy = y2;
        } else {
            xx = x1 + param * C;
            yy = y1 + param * D;
        }

        float dx = x - xx;
        float dy = y - yy;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

}
