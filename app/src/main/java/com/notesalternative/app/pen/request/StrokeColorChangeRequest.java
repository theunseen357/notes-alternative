package com.notesalternative.app.pen.request;

import androidx.annotation.NonNull;

import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.PenManager;
import com.notesalternative.app.pen.data.ShapeFactory;
import com.notesalternative.app.pen.data.StrokeColor;

public class StrokeColorChangeRequest extends BaseRequest {
    private int color;

    public StrokeColorChangeRequest(@NonNull PenManager penManager) {
        super(penManager);
    }

    public StrokeColorChangeRequest setColor(int color) {
        this.color = color;
        return this;
    }

    @Override
    public void execute(PenManager penManager) throws Exception {
        boolean isMarker = PenBundle.getInstance().getCurrentShapeType() == ShapeFactory.SHAPE_MARKER_SCRIBBLE;
        getPenManager().setStrokeColor(StrokeColor.toEinkDisplayColor(color, isMarker));
    }
}
