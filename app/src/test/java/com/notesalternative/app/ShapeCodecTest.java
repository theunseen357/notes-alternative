package com.notesalternative.app;

import com.notesalternative.app.data.ShapeCodec;
import com.notesalternative.app.pen.data.ShapeFactory;
import com.notesalternative.app.pen.data.ShapeTexture;
import com.notesalternative.app.pen.shape.Shape;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.data.TouchPointList;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ShapeCodecTest {

    @Test
    public void emptyShapesRoundTripSafely() {
        byte[] encoded = ShapeCodec.encodeShapes(Collections.emptyList());
        assertEquals(0, encoded.length);
        assertTrue(ShapeCodec.decodeShapes(encoded).isEmpty());
        assertTrue(ShapeCodec.decodeShapes(null).isEmpty());
        assertTrue(ShapeCodec.decodeShapes(new byte[]{1, 2, 3}).isEmpty());
    }

    @Test
    public void preservesAllPenTypesAndTouchPointAttributes() {
        List<Shape> original = new ArrayList<>();
        int[] types = new int[]{
                ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
                ShapeFactory.SHAPE_BRUSH_SCRIBBLE,
                ShapeFactory.SHAPE_MARKER_SCRIBBLE,
                ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE,
                ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE
        };
        for (int idx = 0; idx < types.length; idx++) {
            TouchPointList pts = new TouchPointList();
            TouchPoint p1 = new TouchPoint(10.5f + idx, 20.25f, 0.75f, 2.0f, 1000L + idx);
            p1.tiltX = 12;
            p1.tiltY = -8;
            TouchPoint p2 = new TouchPoint(55.0f + idx, 88.5f, 0.90f, 2.5f, 1015L + idx);
            p2.tiltX = 15;
            p2.tiltY = -4;
            pts.add(p1);
            pts.add(p2);

            Shape shape = ShapeFactory.createShape(types[idx])
                    .setShapeType(types[idx])
                    .setTexture(idx)
                    .setStrokeColor(0xFF000000 + idx * 17)
                    .setStrokeWidth(0.5f + idx * 0.25f)
                    .setTouchPointList(pts);
            original.add(shape);
        }

        byte[] encoded = ShapeCodec.encodeShapes(original);
        assertTrue(encoded.length > 0);

        List<Shape> decoded = ShapeCodec.decodeShapes(encoded);
        assertEquals(original.size(), decoded.size());

        for (int i = 0; i < original.size(); i++) {
            Shape exp = original.get(i);
            Shape act = decoded.get(i);
            assertEquals(exp.getShapeType(), act.getShapeType());
            assertEquals(exp.getTexture(), act.getTexture());
            assertEquals(exp.getStrokeColor(), act.getStrokeColor());
            assertEquals(exp.getStrokeWidth(), act.getStrokeWidth(), 0.0001f);
            assertEquals(2, act.getTouchPointList().size());

            TouchPoint ep0 = exp.getTouchPointList().get(0);
            TouchPoint ap0 = act.getTouchPointList().get(0);
            assertEquals(ep0.x, ap0.x, 0.0001f);
            assertEquals(ep0.y, ap0.y, 0.0001f);
            assertEquals(ep0.pressure, ap0.pressure, 0.0001f);
            assertEquals(ep0.size, ap0.size, 0.0001f);
            assertEquals(ep0.tiltX, ap0.tiltX);
            assertEquals(ep0.tiltY, ap0.tiltY);
            assertEquals(ep0.timestamp, ap0.timestamp);
        }
    }

    @Test
    public void compressesDensePageWithGzipAndDecodesLegacyInk2BackwardsCompatibly() {
        List<Shape> densePage = new ArrayList<>();
        for (int s = 0; s < 60; s++) {
            TouchPointList pts = new TouchPointList();
            for (int p = 0; p < 40; p++) {
                TouchPoint tp = new TouchPoint(100f + p * 3.5f, 80f + s * 28f, 0.5f, 1.0f, 1000L + p * 8L);
                tp.tiltX = 4;
                tp.tiltY = -2;
                pts.add(tp);
            }
            densePage.add(ShapeFactory.createShape(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                    .setShapeType(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                    .setStrokeColor(0xFF000000)
                    .setStrokeWidth(0.35f)
                    .setTouchPointList(pts));
        }

        byte[] rawLegacy = ShapeCodec.encodeShapesRaw(densePage);
        byte[] compressed = ShapeCodec.encodeShapes(densePage);
        assertTrue("Expected GZIP compression >50% (raw=" + rawLegacy.length + ", gz=" + compressed.length + ")",
                compressed.length < rawLegacy.length / 2);

        List<Shape> decodedLegacy = ShapeCodec.decodeShapes(rawLegacy);
        List<Shape> decodedGzip = ShapeCodec.decodeShapes(compressed);
        assertEquals(60, decodedLegacy.size());
        assertEquals(60, decodedGzip.size());
        assertEquals(40, decodedGzip.get(59).getTouchPointList().size());
        assertEquals(100f + 39 * 3.5f, decodedGzip.get(59).getTouchPointList().get(39).x, 0.001f);
        assertEquals(80f + 59 * 28f, decodedGzip.get(59).getTouchPointList().get(39).y, 0.001f);
    }

    @Test
    public void compactThumbnailDecoderScalesAndDecimatesBothInk3AndInk2Cleanly() {
        List<Shape> shapes = new ArrayList<>();
        // Dense 100-point stroke spanning 100px horizontally (1px steps -> ~0.31px in 540px thumbnail)
        TouchPointList pts = new TouchPointList();
        for (int i = 0; i < 100; i++) {
            pts.add(new TouchPoint(100f + i * 1.0f, 200f, 0.6f, 1.2f, 1000L + i * 4L));
        }
        shapes.add(ShapeFactory.createShape(ShapeFactory.SHAPE_MARKER_SCRIBBLE)
                .setShapeType(ShapeFactory.SHAPE_MARKER_SCRIBBLE)
                .setStrokeColor(0xFFFFEB3B)
                .setStrokeWidth(6.0f)
                .setTouchPointList(pts));

        byte[] gz = ShapeCodec.encodeShapes(shapes);
        byte[] raw = ShapeCodec.encodeShapesRaw(shapes);
        float sx = 540f / 1754f;
        float sy = 764f / 2480f;

        List<ShapeCodec.CompactStroke> compactGz = ShapeCodec.decodeCompactStrokes(gz, sx, sy, 2.25f);
        List<ShapeCodec.CompactStroke> compactRaw = ShapeCodec.decodeCompactStrokes(raw, sx, sy, 2.25f);
        assertEquals(1, compactGz.size());
        assertEquals(1, compactRaw.size());

        ShapeCodec.CompactStroke s = compactGz.get(0);
        assertEquals(ShapeFactory.SHAPE_MARKER_SCRIBBLE, s.shapeType);
        assertEquals(0xFFFFEB3B, s.strokeColor);
        assertEquals(6.0f, s.strokeWidth, 0.001f);
        // Decimation drops redundant sub-pixel points while preserving exact start & end endpoints
        assertTrue("Expected decimated points < 35, got " + s.pointCount, s.pointCount < 35);
        assertTrue(s.pointCount >= 10);
        assertEquals(100f * sx, s.xy[0], 0.01f);
        assertEquals(200f * sy, s.xy[1], 0.01f);
        assertEquals(199f * sx, s.xy[(s.pointCount - 1) * 2], 0.01f);
        assertEquals(200f * sy, s.xy[(s.pointCount - 1) * 2 + 1], 0.01f);
        assertEquals(s.pointCount, compactRaw.get(0).pointCount);
    }

    @Test
    public void preservesDashedFlagAcrossShapeTextureAndCodecRoundTrip() {
        int baseV2 = ShapeTexture.CHARCOAL_V2.getTexture();
        int dashedV2 = ShapeTexture.withDashed(baseV2, true);
        assertTrue(ShapeTexture.isDashed(dashedV2));
        assertEquals(baseV2, ShapeTexture.baseTexture(dashedV2));
        assertEquals(ShapeTexture.CHARCOAL_V2, ShapeTexture.find(dashedV2));
        assertEquals(baseV2, ShapeTexture.withDashed(dashedV2, false));

        List<Shape> shapes = new ArrayList<>();
        TouchPointList solidPts = new TouchPointList();
        solidPts.add(new TouchPoint(10f, 20f, 0.5f, 1.0f, 1000L));
        solidPts.add(new TouchPoint(110f, 20f, 0.5f, 1.0f, 1010L));
        shapes.add(ShapeFactory.createShape(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                .setShapeType(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                .setTexture(ShapeTexture.CHARCOAL_V1.getTexture())
                .setStrokeColor(0xFF000000)
                .setStrokeWidth(0.5f)
                .setTouchPointList(solidPts));

        TouchPointList dashedPts = new TouchPointList();
        dashedPts.add(new TouchPoint(10f, 80f, 0.5f, 1.0f, 2000L));
        dashedPts.add(new TouchPoint(210f, 80f, 0.5f, 1.0f, 2010L));
        shapes.add(ShapeFactory.createShape(ShapeFactory.SHAPE_BRUSH_SCRIBBLE)
                .setShapeType(ShapeFactory.SHAPE_BRUSH_SCRIBBLE)
                .setTexture(dashedV2)
                .setStrokeColor(0xFF000084)
                .setStrokeWidth(0.75f)
                .setTouchPointList(dashedPts));

        byte[] encoded = ShapeCodec.encodeShapes(shapes);
        List<Shape> decoded = ShapeCodec.decodeShapes(encoded);
        assertEquals(2, decoded.size());
        assertTrue(!decoded.get(0).isDashed());
        assertTrue(decoded.get(1).isDashed());
        assertEquals(dashedV2, decoded.get(1).getTexture());

        List<ShapeCodec.CompactStroke> compact = ShapeCodec.decodeCompactStrokes(encoded, 0.3f, 0.3f, 0.5f);
        assertEquals(2, compact.size());
        assertTrue(!compact.get(0).dashed);
        assertTrue(compact.get(1).dashed);
    }
}
