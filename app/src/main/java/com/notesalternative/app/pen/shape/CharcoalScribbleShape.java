package com.notesalternative.app.pen.shape;

import android.graphics.Matrix;

import com.notesalternative.app.pen.data.ShapeFactory;
import com.notesalternative.app.pen.data.ShapeTexture;
import com.notesalternative.app.pen.helper.RendererHelper;
import com.notesalternative.app.pen.util.RendererUtils;
import com.onyx.android.sdk.data.PenConstant;
import com.onyx.android.sdk.data.note.PenAttrs;
import com.onyx.android.sdk.data.note.PenTexture;
import com.onyx.android.sdk.data.note.ShapeCreateArgs;
import com.onyx.android.sdk.data.note.TiltConfig;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.device.Device;
import com.onyx.android.sdk.pen.NeoCharcoalPenV2Wrapper;
import com.onyx.android.sdk.pen.NeoCharcoalPenWrapper;
import com.onyx.android.sdk.pen.PenRenderArgs;

import java.util.List;

public class CharcoalScribbleShape extends Shape {

    @Override
    public void render(RendererHelper.RenderContext renderContext) {
        if (isDashed()) {
            renderDashedPolyline(renderContext);
            return;
        }
        List<TouchPoint> points = touchPointList.getPoints();
        applyStrokeStyle(renderContext);

        float renderStrokeWidth = getRenderStrokeWidth();
        int baseTexture = ShapeTexture.baseTexture(texture);
        ShapeCreateArgs createArgs = createShapeCreateArgs(baseTexture);

        PenRenderArgs renderArgs = new PenRenderArgs()
                .setCreateArgs(createArgs)
                .setCanvas(renderContext.canvas)
                .setPenType(ShapeFactory.getCharcoalPenType(baseTexture))
                .setColor(strokeColor)
                .setErase(isTransparent())
                .setTiltEnabled(isTiltEnabled(createArgs))
                .setPaint(renderContext.paint)
                .setScreenMatrix(RendererUtils.getPointMatrix(renderContext))
                .setStrokeWidth(renderStrokeWidth)
                .setPoints(points);

        // Mirror Kepler's CharcoalRender: select V1 vs V2 wrapper by texture.
        // (NeoCharcoalPenWrapper internally creates NeoCharcoalPen for V1;
        //  NeoCharcoalPenV2Wrapper creates NeoCharcoalPenV2 for V2.)
        if (baseTexture == PenTexture.CHARCOAL_SHAPE_V2) {
            if (renderStrokeWidth <= PenConstant.CHARCOAL_SHAPE_DRAW_NORMAL_SCALE_WIDTH_THRESHOLD) {
                NeoCharcoalPenV2Wrapper.drawNormalStroke(renderArgs);
            } else {
                // TouchPoints are already in offscreen-bitmap local coordinates (0..canvasW), not screen coords
                renderArgs.setRenderMatrix(new Matrix());
                NeoCharcoalPenV2Wrapper.drawBigStroke(renderArgs);
            }
        } else {
            if (renderStrokeWidth <= PenConstant.CHARCOAL_SHAPE_DRAW_NORMAL_SCALE_WIDTH_THRESHOLD) {
                NeoCharcoalPenWrapper.drawNormalStroke(renderArgs);
            } else {
                renderArgs.setRenderMatrix(new Matrix());
                NeoCharcoalPenWrapper.drawBigStroke(renderArgs);
            }
        }
    }

    private ShapeCreateArgs createShapeCreateArgs(int baseTexture) {
        return new ShapeCreateArgs()
                .setPenAttrs(new PenAttrs().setTexture(baseTexture))
                .setTiltConfig(loadTiltConfig(baseTexture));
    }

    private TiltConfig loadTiltConfig(int baseTexture) {
        int strokeStyle = ShapeFactory.getStrokeStyle(ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE, baseTexture);
        float[] parameters = Device.currentDevice().getStrokeParameters(strokeStyle);
        if (parameters == null || parameters.length < 2) {
            return null;
        }
        return new TiltConfig()
                .setTiltEnabled(parameters[0] != 0)
                .setTiltScale(parameters[1]);
    }

    private boolean isTiltEnabled(ShapeCreateArgs createArgs) {
        return createArgs.getTiltConfig() != null
                && createArgs.getTiltConfig().isTiltEnabled();
    }
}
