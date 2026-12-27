package com.notesalternative.app.pen.data;

import com.notesalternative.app.R;
import com.onyx.android.sdk.data.note.PenTexture;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

public enum ShapeTexture {

    CHARCOAL_V1(ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE, PenTexture.CHARCOAL_SHAPE_V1, R.string.texture_1),
    CHARCOAL_V2(ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE, PenTexture.CHARCOAL_SHAPE_V2, R.string.texture_2);

    /**
     * Bit flag encoded into {@code shape.texture} to mark dashed strokes without breaking
     * existing INK2/INK3 binary blobs, {@link PenTexture} values (0..2), or ToolbarConfig.
     */
    public static final int FLAG_DASHED = 1 << 12;

    private int shapeType;
    private int texture;
    private int textureTextResId;

    ShapeTexture(int shapeType, int texture, int textureTextResId) {
        this.shapeType = shapeType;
        this.texture = texture;
        this.textureTextResId = textureTextResId;
    }

    public static boolean isDashed(int texture) {
        return (texture & FLAG_DASHED) != 0;
    }

    public static int baseTexture(int texture) {
        return texture & ~FLAG_DASHED;
    }

    public static int withDashed(int texture, boolean dashed) {
        return dashed ? (texture | FLAG_DASHED) : (texture & ~FLAG_DASHED);
    }

    public int getShapeType() {
        return shapeType;
    }

    public int getTexture() {
        return texture;
    }

    public int getTextureTextResId() {
        return textureTextResId;
    }

    public static List<ShapeTexture> getShapeTextures(int shapeType) {
        ShapeTexture[] textures = ShapeTexture.values();
        return Arrays.stream(textures)
                .filter(o -> o.getShapeType() == shapeType)
                .collect(Collectors.toList());
    }

    public static ShapeTexture find(int texture) {
        int base = baseTexture(texture);
        ShapeTexture[] values = ShapeTexture.values();
        for (ShapeTexture shapeTexture : values) {
            if (base == shapeTexture.texture) {
                return shapeTexture;
            }
        }
        return CHARCOAL_V1;
    }
}
