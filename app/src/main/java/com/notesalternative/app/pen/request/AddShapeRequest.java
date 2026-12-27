package com.notesalternative.app.pen.request;

import android.graphics.RectF;

import androidx.annotation.NonNull;

import com.notesalternative.app.model.ShapeLayerOrder;
import com.notesalternative.app.pen.PenManager;
import com.notesalternative.app.pen.data.InteractiveMode;
import com.notesalternative.app.pen.shape.Shape;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class AddShapeRequest extends BaseRequest {
    private List<Shape> shapes = new ArrayList<>();

    public AddShapeRequest(@NonNull @NotNull PenManager penManager) {
        super(penManager);
    }

    public AddShapeRequest setShape(Shape shape) {
        shapes.add(shape);
        return this;
    }

    public AddShapeRequest setShapes(List<Shape> shapes){
        this.shapes.addAll(shapes);
        return this;
    }

    @Override
    public void execute(PenManager penManager) throws Exception {
        if (shapes.isEmpty()) {
            return;
        }
        List<Shape> before = new ArrayList<>(penManager.getDrawShape());
        penManager.activeRenderMode(InteractiveMode.SCRIBBLE);
        penManager.getDrawShape().addAll(shapes);
        RectF markerDirty = null;
        for (Shape s : shapes) {
            if (ShapeLayerOrder.isHighlighter(s) && s.getBoundingRect() != null) {
                RectF sr = new RectF(s.getBoundingRect());
                float pad = ShapeLayerOrder.strokeDirtyPaddingPx(s.getRenderStrokeWidth(), true);
                sr.inset(-pad, -pad);
                if (markerDirty == null) {
                    markerDirty = sr;
                } else {
                    markerDirty.union(sr);
                }
            }
        }
        if (markerDirty != null) {
            // Re-composite just the highlighted strip (with full nib-width padding) so regular ink
            // ALWAYS stays sharp ON TOP of highlighter without ever clipping wide marker edges!
            penManager.redrawDirtyRegionToBitmap(markerDirty);
        } else {
            penManager.renderShapesWithViewport(shapes);
        }
        penManager.recordHistoryBeforeMutation(before);
    }
}
