package com.notesalternative.app.pen.util;

import android.graphics.RectF;

import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.data.ShapeFactory;
import com.notesalternative.app.pen.erase.shape.AreaEraseShape;
import com.notesalternative.app.pen.shape.BrushScribbleShape;
import com.notesalternative.app.pen.shape.CharcoalScribbleShape;
import com.notesalternative.app.pen.shape.MarkerScribbleShape;
import com.notesalternative.app.pen.shape.NewBrushScribbleShape;
import com.notesalternative.app.pen.shape.Shape;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.data.TouchPointList;

import java.util.List;

public class ShapeUtils {

    public static Shape createShape(PenBundle penBundle, int shapeType, TouchPointList pointList) {
        Shape shape = ShapeFactory.createShape(shapeType)
                .setShapeType(shapeType)
                .setTouchPointList(cloneTouchPointList(pointList))
                .setStrokeColor(penBundle.getCurrentStrokeColor())
                .setStrokeWidth(penBundle.getCurrentStrokeWidth())
                .setTexture(penBundle.getCurrentTexture());
        shape.updateShapeRect();
        return shape;
    }

    /**
     * Clone a stroke segment after erase-split. Must preserve concrete pen class / shapeType /
     * width / texture (including dashed line flag); otherwise fragments fall back to solid pencil.
     */
    public static Shape cloneShape(Shape source, TouchPointList pointList) {
        int shapeType = resolveShapeType(source);
        Shape shape = ShapeFactory.createShape(shapeType)
                .setShapeType(shapeType)
                .setTouchPointList(cloneTouchPointList(pointList))
                .setStrokeColor(source.getStrokeColor())
                .setStrokeWidth(source.getStrokeWidth())
                .setTexture(source.getTexture());
        shape.updateShapeRect();
        return shape;
    }

    /**
     * Prefer persisted {@link Shape#getShapeType()}; fall back to runtime class for strokes
     * created before shapeType was written on the instance (default field value is 0).
     */
    public static int resolveShapeType(Shape source) {
        if (source == null) {
            return ShapeFactory.SHAPE_PENCIL_SCRIBBLE;
        }
        int shapeType = source.getShapeType();
        if (shapeType != 0) {
            return shapeType;
        }
        // shapeType == 0 may mean pencil, or "never set" on a non-pencil subclass.
        if (source instanceof BrushScribbleShape) {
            return ShapeFactory.SHAPE_BRUSH_SCRIBBLE;
        }
        if (source instanceof MarkerScribbleShape) {
            return ShapeFactory.SHAPE_MARKER_SCRIBBLE;
        }
        if (source instanceof NewBrushScribbleShape) {
            return ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE;
        }
        if (source instanceof CharcoalScribbleShape) {
            return ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE;
        }
        return ShapeFactory.SHAPE_PENCIL_SCRIBBLE;
    }

    public static TouchPointList cloneTouchPointList(TouchPointList source) {
        TouchPointList cloned = new TouchPointList();
        if (source == null) {
            return cloned;
        }
        for (TouchPoint point : source.getPoints()) {
            if (point != null) {
                cloned.add(new TouchPoint(point));
            }
        }
        return cloned;
    }

    public static RectF getBoundingRect(final TouchPointList touchPointList) {
        RectF boundingRect = null;
        List<TouchPoint> list = touchPointList.getPoints();
        for (TouchPoint touchPoint : list) {
            if (boundingRect == null) {
                boundingRect = new RectF(touchPoint.x, touchPoint.y, touchPoint.x, touchPoint.y);
            } else {
                boundingRect.union(touchPoint.x, touchPoint.y);
            }
        }
        return boundingRect;
    }

    public static AreaEraseShape createAreaEraseShape(TouchPointList pointList) {
        return new AreaEraseShape(pointList);
    }
}
