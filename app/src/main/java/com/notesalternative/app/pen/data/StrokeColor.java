package com.notesalternative.app.pen.data;

import com.notesalternative.app.R;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 18-color Boox-inspired ink & highlighter palette (3 rows x 6 columns):
 *  - Row 1: Complete 6-step monochrome grayscale gradient matching Boox Notes & test.note
 *    (Black #000000, Dark #404040, Charcoal #606060, Gray #808080, Silver #A0A0A0, Light #C0C0C0).
 *  - Row 2: White + Primary & Bold Accents (White, Red, Green, Blue, Orange, Yellow).
 *  - Row 3: Highlighters & Secondary Accents (Cyan, Pink, Forest, Purple, Sky, Coral).
 *
 * Includes configurable E-Ink visibility mapping for Markers/Highlighters: bright chromatic colors
 * like Yellow (#FFFFEB3B) render as a crisp, clearly readable monochrome gray on Carta 1200 E-Ink
 * displays (adjustable between Light, Medium, Dark [default], and Extra Dark), while ALWAYS
 * exporting in full vibrant true color to PDF and PNG!
 */
public enum StrokeColor {

    // Row 1 (6-step Monochrome Grayscale Gradient — includes exact Boox #404040, #808080, #C0C0C0)
    BLACK(0xFF000000, R.string.black),
    DARK_GRAY(0xFF404040, R.string.dark_gray_color),
    CHARCOAL(0xFF606060, R.string.charcoal),
    MEDIUM_GRAY(0xFF808080, R.string.medium_gray),
    SILVER_GRAY(0xFFA0A0A0, R.string.silver_gray),
    LIGHT_GRAY(0xFFC0C0C0, R.string.light_gray),

    // Row 2 (White + Primary & Bold Accents)
    WHITE(0xFFFFFFFF, R.string.white_ink),
    RED(0xFFE53935, R.string.red),
    GREEN(0xFF2E7D32, R.string.green),
    BLUE(0xFF0D47A1, R.string.blue),
    ORANGE(0xFFFF9800, R.string.orange),
    YELLOW(0xFFFFEB3B, R.string.yellow),

    // Row 3 (Highlighters & Secondary Accents)
    CYAN(0xFF00E5FF, R.string.cyan),
    MAGENTA(0xFFE040FB, R.string.magenta),
    FOREST(0xFF1B5E20, R.string.forest),
    PURPLE(0xFF7B1FA2, R.string.purple),
    SKY(0xFF03A9F4, R.string.sky),
    CORAL(0xFFFF5722, R.string.coral);

    public static final int DARKNESS_LIGHT = 0;
    public static final int DARKNESS_MEDIUM = 1;
    public static final int DARKNESS_DARK = 2;
    public static final int DARKNESS_EXTRA_DARK = 3;

    private static volatile int highlighterDarknessLevel = DARKNESS_DARK;

    public static final List<StrokeColor> LIST = Arrays.asList(values());

    private final int value;
    private final int textResId;

    StrokeColor(int value, int textResId) {
        this.value = value;
        this.textResId = textResId;
    }

    public int getValue() {
        return value;
    }

    public int getTextResId() {
        return textResId;
    }

    public static String formatHex(int color) {
        return String.format(Locale.US, "#%08X", color);
    }

    public static int getHighlighterDarknessLevel() {
        return highlighterDarknessLevel;
    }

    public static void setHighlighterDarknessLevel(int level) {
        if (level < DARKNESS_LIGHT) {
            highlighterDarknessLevel = DARKNESS_LIGHT;
        } else if (level > DARKNESS_EXTRA_DARK) {
            highlighterDarknessLevel = DARKNESS_EXTRA_DARK;
        } else {
            highlighterDarknessLevel = level;
        }
    }

    /**
     * Maps bright chromatic highlighter colors (such as Yellow, Cyan, Sky, Orange) to a clearly
     * visible gray shade on monochrome Carta 1200 E-Ink displays using the active user darkness
     * preference, while preserving true RGB colors for full-color PDF / PNG export.
     */
    public static int toEinkDisplayColor(int trueColor, boolean isMarker) {
        return toEinkDisplayColor(trueColor, isMarker, highlighterDarknessLevel);
    }

    /**
     * Pure deterministic overload accepting an explicit [darknessLevel] (`0=Light` .. `3=Extra Dark`).
     */
    public static int toEinkDisplayColor(int trueColor, boolean isMarker, int darknessLevel) {
        if (!isMarker) {
            return trueColor;
        }
        int r = (trueColor >> 16) & 0xFF;
        int g = (trueColor >> 8) & 0xFF;
        int b = trueColor & 0xFF;
        int maxC = Math.max(r, Math.max(g, b));
        int minC = Math.min(r, Math.min(g, b));
        int sat = maxC - minC;

        // Pure grayscale / white markers keep their explicit chosen shade
        if (sat < 24) {
            return trueColor;
        }

        float lumThreshold;
        float minGray;
        float maxGray;
        switch (darknessLevel) {
            case DARKNESS_LIGHT:
                lumThreshold = 166f;
                minGray = 160f;
                maxGray = 180f;
                break;
            case DARKNESS_MEDIUM:
                lumThreshold = 136f;
                minGray = 130f;
                maxGray = 152f;
                break;
            case DARKNESS_EXTRA_DARK:
                lumThreshold = 78f;
                minGray = 74f;
                maxGray = 96f;
                break;
            case DARKNESS_DARK:
            default:
                lumThreshold = 106f;
                minGray = 102f;
                maxGray = 124f;
                break;
        }

        // Perceptual luminance (0..255). Yellow (#FFFFEB3B) is ~224 (near-invisible on mono E-Ink).
        float lum = 0.299f * r + 0.587f * g + 0.114f * b;
        if (lum > lumThreshold) {
            float denom = Math.max(1f, 255f - lumThreshold);
            float t = Math.min(1f, (lum - lumThreshold) / denom);
            int gray = Math.round(minGray + t * (maxGray - minGray)) & 0xFF;
            return (trueColor & 0xFF000000) | (gray << 16) | (gray << 8) | gray;
        }
        return trueColor;
    }

    public static StrokeColor find(int value) {
        for (StrokeColor strokeColor : values()) {
            if (strokeColor.value == value) {
                return strokeColor;
            }
        }
        int r = (value >> 16) & 0xFF;
        int g = (value >> 8) & 0xFF;
        int b = value & 0xFF;
        StrokeColor best = BLACK;
        int bestDist = Integer.MAX_VALUE;
        for (StrokeColor c : values()) {
            int dr = r - ((c.value >> 16) & 0xFF);
            int dg = g - ((c.value >> 8) & 0xFF);
            int db = b - (c.value & 0xFF);
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                best = c;
            }
        }
        return best;
    }
}
