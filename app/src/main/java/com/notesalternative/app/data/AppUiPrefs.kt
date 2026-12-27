package com.notesalternative.app.data

import android.content.Context
import android.content.res.Configuration
import com.notesalternative.app.model.LibrarySortOrder
import com.notesalternative.app.model.LibraryViewMode
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfExportQuality
import com.notesalternative.app.pen.data.StrokeColor
import kotlin.math.roundToInt

/**
 * Global UI preferences shared across Library, Editor, and Page Overview:
 *  - Configurable UI Scale (Compact 1.0x, Large 1.15x [default], Extra Large 1.28x)
 *    applied via Activity Configuration densityDpi without altering physical Application DPI
 *    used by PenManager/Shape mm-to-px calculations.
 *  - Default Paper Template for new notebooks.
 *  - Library Sort Order & View Mode (Large Grid / Compact Grid / List).
 */
object AppUiPrefs {

    private const val PREFS_NAME = "inkcraft_ui_prefs"
    private const val KEY_UI_SCALE = "ui_scale_mode"
    private const val KEY_DEFAULT_TEMPLATE = "default_notebook_template"
    private const val KEY_LIBRARY_SORT = "library_sort_order"
    private const val KEY_LIBRARY_VIEW_MODE = "library_view_mode"
    private const val KEY_PDF_EXPORT_QUALITY = "pdf_export_quality"
    private const val KEY_HIGHLIGHTER_DARKNESS = "highlighter_eink_darkness"
    private const val KEY_MEASURED_CANVAS_W = "measured_canvas_width_px"
    private const val KEY_MEASURED_CANVAS_H = "measured_canvas_height_px"
    private const val KEY_BOOX_GUIDE_SEEN = "boox_optimization_guide_seen"
    private const val KEY_MULTI_FINGER_UNDO = "multi_finger_tap_undo_enabled"
    private const val KEY_SPLIT_SCREEN_RATIO = "split_screen_divider_ratio"

    enum class HighlighterDarkness(val id: String, val label: String, val level: Int) {
        LIGHT("light", "Light", StrokeColor.DARKNESS_LIGHT),
        MEDIUM("medium", "Medium", StrokeColor.DARKNESS_MEDIUM),
        DARK("dark", "Dark", StrokeColor.DARKNESS_DARK),
        EXTRA_DARK("extra_dark", "Extra Dark", StrokeColor.DARKNESS_EXTRA_DARK),
        ;

        companion object {
            fun fromId(raw: String?): HighlighterDarkness {
                return values().firstOrNull { it.id == raw } ?: DARK
            }
        }
    }

    enum class UiScale(val id: String, val label: String, val factor: Float) {
        COMPACT("compact", "Standard", 1.0f),
        LARGE("large", "Large", 1.15f),
        XLARGE("xlarge", "Extra Large", 1.28f),
        ;

        companion object {
            fun fromId(raw: String?): UiScale {
                return values().firstOrNull { it.id == raw } ?: LARGE
            }
        }
    }

    fun getUiScale(context: Context): UiScale {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_UI_SCALE, UiScale.LARGE.id)
        return UiScale.fromId(raw)
    }

    fun setUiScale(context: Context, scale: UiScale) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UI_SCALE, scale.id)
            .apply()
    }

    fun getDefaultTemplate(context: Context): PageTemplate {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEFAULT_TEMPLATE, PageTemplate.LINED.id)
        return PageTemplate.fromId(raw)
    }

    fun getDefaultCustomTemplateId(context: Context): String? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEFAULT_TEMPLATE, PageTemplate.LINED.id)
        return CustomTemplateStore.parseCustomTemplateId(raw)
    }

    fun setDefaultTemplate(context: Context, template: PageTemplate, customTemplateId: String? = null) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEFAULT_TEMPLATE, CustomTemplateStore.toTemplateRef(template, customTemplateId))
            .apply()
    }

    fun getLibrarySortOrder(context: Context): LibrarySortOrder {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LIBRARY_SORT, LibrarySortOrder.MODIFIED_DESC.id)
        return LibrarySortOrder.fromId(raw)
    }

    fun setLibrarySortOrder(context: Context, order: LibrarySortOrder) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIBRARY_SORT, order.id)
            .apply()
    }

    fun getLibraryViewMode(context: Context): LibraryViewMode {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LIBRARY_VIEW_MODE, LibraryViewMode.LARGE_GRID.id)
        return LibraryViewMode.fromId(raw)
    }

    fun setLibraryViewMode(context: Context, mode: LibraryViewMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIBRARY_VIEW_MODE, mode.id)
            .apply()
    }

    fun getPdfExportQuality(context: Context): PdfExportQuality {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PDF_EXPORT_QUALITY, PdfExportQuality.STANDARD.id)
        return PdfExportQuality.fromId(raw)
    }

    fun setPdfExportQuality(context: Context, quality: PdfExportQuality) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PDF_EXPORT_QUALITY, quality.id)
            .apply()
    }

    fun getHighlighterDarkness(context: Context): HighlighterDarkness {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HIGHLIGHTER_DARKNESS, HighlighterDarkness.DARK.id)
        return HighlighterDarkness.fromId(raw)
    }

    fun getHighlighterDarknessLevel(context: Context): Int {
        return getHighlighterDarkness(context).level
    }

    fun setHighlighterDarkness(context: Context, mode: HighlighterDarkness) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HIGHLIGHTER_DARKNESS, mode.id)
            .apply()
        StrokeColor.setHighlighterDarknessLevel(mode.level)
    }

    fun getLastMeasuredCanvasSizePx(context: Context): Pair<Int, Int> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val w = prefs.getInt(KEY_MEASURED_CANVAS_W, 0)
        val h = prefs.getInt(KEY_MEASURED_CANVAS_H, 0)
        return if (w > 0 && h > 0) w to h else 0 to 0
    }

    fun setLastMeasuredCanvasSizePx(context: Context, widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_MEASURED_CANVAS_W, 0) == widthPx &&
            prefs.getInt(KEY_MEASURED_CANVAS_H, 0) == heightPx
        ) {
            return
        }
        prefs.edit()
            .putInt(KEY_MEASURED_CANVAS_W, widthPx)
            .putInt(KEY_MEASURED_CANVAS_H, heightPx)
            .apply()
    }

    fun hasSeenBooxOptimizationGuide(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BOOX_GUIDE_SEEN, false)
    }

    fun setSeenBooxOptimizationGuide(context: Context, seen: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BOOX_GUIDE_SEEN, seen)
            .apply()
    }

    fun isMultiFingerUndoEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MULTI_FINGER_UNDO, true)
    }

    fun setMultiFingerUndoEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MULTI_FINGER_UNDO, enabled)
            .apply()
    }

    fun getSplitScreenRatio(context: Context): Float {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_SPLIT_SCREEN_RATIO, com.notesalternative.app.model.SplitScreenGeometry.DEFAULT_RATIO)
        return com.notesalternative.app.model.SplitScreenGeometry.clampRatio(raw)
    }

    fun setSplitScreenRatio(context: Context, ratio: Float) {
        val clamped = com.notesalternative.app.model.SplitScreenGeometry.clampRatio(ratio)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_SPLIT_SCREEN_RATIO, clamped)
            .apply()
    }

    /**
     * Wraps an Activity's base context with the user's chosen UI scale factor.
     */
    fun wrapContextForUiScale(base: Context): Context {
        val scale = getUiScale(base)
        if (scale.factor <= 1.01f) return base
        val res = base.resources ?: return base
        val config = Configuration(res.configuration)
        val baseDpi = config.densityDpi.takeIf { it > 0 } ?: res.displayMetrics.densityDpi
        config.densityDpi = (baseDpi * scale.factor).roundToInt().coerceIn(160, 640)
        return base.createConfigurationContext(config)
    }
}
