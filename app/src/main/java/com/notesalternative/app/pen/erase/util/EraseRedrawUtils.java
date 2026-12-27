package com.notesalternative.app.pen.erase.util;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import com.notesalternative.app.model.ShapeLayerOrder;
import com.notesalternative.app.model.TemplateRenderer;
import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.PenManager;
import com.notesalternative.app.pen.data.InteractiveMode;
import com.notesalternative.app.pen.erase.bean.EraseContext;
import com.notesalternative.app.pen.erase.data.EraseTypes;
import com.notesalternative.app.pen.shape.Shape;
import com.notesalternative.app.pen.util.ShapeUtils;
import com.onyx.android.sdk.pen.data.TouchPointList;
import com.onyx.android.sdk.utils.RectUtils;

import java.util.ArrayList;
import java.util.List;

public final class EraseRedrawUtils {

    private static final float DIRTY_RECT_EXTRA_PADDING_PX = 8f;

    private EraseRedrawUtils() {
    }

    public static void finishEraseAndRefresh(PenManager penManager,
                                             EraseContext eraseContext,
                                             TouchPointList wholeTrack,
                                             float eraseWidth,
                                             int eraseType) throws Exception {
        penManager.activeRenderMode(InteractiveMode.SCRIBBLE);
        penManager.getRenderContext().eraseArgs = null;
        penManager.setErasePathDrawing(false, eraseType);

        boolean sfTrack = EraserTrackHelper.useSfTrack(PenBundle.getInstance(), eraseType);
        boolean erasedAnyShape = eraseContext != null && !eraseContext.getSplitShapes().isEmpty();
        RectF refreshRect = null;
        if (erasedAnyShape || (sfTrack && hasEraseWork(eraseContext, wholeTrack))) {
            refreshRect = finishEraseRedraw(penManager, eraseContext, wholeTrack, eraseWidth);
        }
        if (refreshRect == null && eraseType == EraseTypes.ERASER_AREA && sfTrack) {
            RectF pageDirty = buildEraseDirtyRect(eraseContext, wholeTrack, eraseWidth);
            refreshRect = clipRectToBitmap(penManager, penManager.pageRectToScreen(pageDirty));
        }

        if (sfTrack || refreshRect != null) {
            penManager.setRawDrawingRenderEnabled(false);
        }
        if (refreshRect != null) {
            penManager.refreshPartial(refreshRect);
        } else if (sfTrack && hasEraseWork(eraseContext, wholeTrack)) {
            penManager.renderToScreen();
        }
    }

    public static RectF finishEraseRedraw(PenManager penManager,
                                          EraseContext eraseContext,
                                          TouchPointList wholeTrack,
                                          float eraseWidth) {
        if (penManager == null || penManager.getRenderContext().bitmap == null) {
            return null;
        }
        RectF dirty = buildEraseDirtyRect(eraseContext, wholeTrack, eraseWidth);
        if (dirty == null) {
            return null;
        }
        if (eraseContext != null) {
            for (Shape removed : eraseContext.getSplitShapes()) {
                unionShapeBounds(dirty, removed);
            }
        }
        RectF screenRefresh = penManager.redrawDirtyRegionToBitmap(dirty);
        return clipRectToBitmap(penManager, screenRefresh);
    }

    public static RectF buildEraseDirtyRect(EraseContext eraseContext,
                                            TouchPointList wholeTrack,
                                            float eraseWidth) {
        RectF dirty = eraseContext != null ? eraseContext.getEraseRect() : null;
        if (dirty != null) {
            dirty = new RectF(dirty);
        }
        if (wholeTrack != null && !wholeTrack.isEmpty()) {
            RectF trackRect = ShapeUtils.getBoundingRect(wholeTrack);
            if (trackRect != null) {
                if (dirty == null) {
                    dirty = new RectF(trackRect);
                } else {
                    dirty.union(trackRect);
                }
            }
        }
        if (dirty == null || dirty.isEmpty()) {
            return null;
        }
        float pad = Math.max(eraseWidth / 2f, 1f) + DIRTY_RECT_EXTRA_PADDING_PX;
        RectUtils.expand(dirty, pad);
        return dirty;
    }

    private static List<Shape> collectShapesIntersectingDirty(List<Shape> drawShapes, RectF dirty) {
        List<Shape> result = new ArrayList<>();
        if (drawShapes == null || dirty == null) {
            return result;
        }
        for (Shape shape : drawShapes) {
            if (intersectsDirty(shape, dirty)) {
                result.add(shape);
            }
        }
        return result;
    }

    private static boolean intersectsDirty(Shape shape, RectF dirty) {
        if (shape.getBoundingRect() == null) {
            return false;
        }
        RectF shapeRect = new RectF(shape.getBoundingRect());
        float pad = ShapeLayerOrder.strokeDirtyPaddingPx(
                shape.getRenderStrokeWidth(),
                ShapeLayerOrder.isHighlighter(shape));
        RectUtils.expand(shapeRect, pad);
        return RectUtils.intersects(shapeRect, dirty);
    }

    private static void unionShapeBounds(RectF dirty, Shape shape) {
        if (dirty == null || shape == null || shape.getBoundingRect() == null) {
            return;
        }
        RectF shapeRect = new RectF(shape.getBoundingRect());
        float pad = ShapeLayerOrder.strokeDirtyPaddingPx(
                shape.getRenderStrokeWidth(),
                ShapeLayerOrder.isHighlighter(shape));
        RectUtils.expand(shapeRect, pad);
        dirty.union(shapeRect);
    }

    private static RectF clipRectToBitmap(PenManager penManager, RectF rect) {
        if (penManager == null || rect == null || penManager.getRenderContext().bitmap == null) {
            return null;
        }
        RectF clipped = new RectF(rect);
        int bitmapW = penManager.getRenderContext().bitmap.getWidth();
        int bitmapH = penManager.getRenderContext().bitmap.getHeight();
        clipped.intersect(0, 0, bitmapW, bitmapH);
        return clipped.isEmpty() ? null : clipped;
    }

    public static boolean hasEraseWork(EraseContext eraseContext, TouchPointList wholeTrack) {
        if (eraseContext == null) {
            return wholeTrack != null && !wholeTrack.isEmpty();
        }
        if (eraseContext.getEraseRect() != null) {
            return true;
        }
        if (!eraseContext.getSplitShapes().isEmpty()) {
            return true;
        }
        return wholeTrack != null && !wholeTrack.isEmpty();
    }
}
