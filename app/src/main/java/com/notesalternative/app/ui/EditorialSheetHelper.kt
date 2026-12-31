package com.notesalternative.app.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.notesalternative.app.R
import com.notesalternative.app.data.CustomTemplateStore
import com.notesalternative.app.data.NoteRepository
import com.notesalternative.app.data.NotebookThumbnailCache
import com.notesalternative.app.data.PdfPageRenderer
import com.notesalternative.app.databinding.ItemTemplateOptionBinding
import com.notesalternative.app.model.AppStorageSummary
import com.notesalternative.app.model.EinkSwitchMetrics
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfExportPageSelection
import com.notesalternative.app.model.PdfExportQuality
import com.notesalternative.app.model.PenSlot
import com.notesalternative.app.model.QuickTableGenerator
import com.notesalternative.app.model.StorageStatsFormatter
import com.notesalternative.app.model.ToolbarConfig
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.data.ShapeTexture
import com.notesalternative.app.pen.data.ShapeType
import com.notesalternative.app.pen.data.StrokeColor
import com.notesalternative.app.pen.util.PenInfoUtils
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import java.util.Collections
import kotlin.math.min

/**
 * Shared helpers & builders for rendering crisp monochrome Paper Editorial modal sheets,
 * action pickers, toggle sheets, input sheets, and confirmations on 300 PPI E-Ink.
 *
 * Guarantees bounded height (<= 88% of screen height) and generous width so NO dialog ever
 * clips vertically or horizontally at Standard (1.0x), Large (1.15x), or Extra Large (1.28x).
 */
object EditorialSheetHelper {

    data class SheetAction(
        val title: String,
        val subtitle: String? = null,
        val badge: String? = null,
        val destructive: Boolean = false,
        val selected: Boolean = false,
        val onClick: () -> Unit,
    )

    data class PdfExportAction(
        val title: String,
        val subtitle: String? = null,
        val badge: String? = null,
        val onClick: (quality: PdfExportQuality, selectedPageIndices: Set<Int>?) -> Unit,
    )

    class StorageManagerController(
        private val onBind: (AppStorageSummary) -> Unit,
        private val onBusy: (String) -> Unit,
    ) {
        fun bind(summary: AppStorageSummary) = onBind(summary)
        fun setBusy(statusMessage: String) = onBusy(statusMessage)
    }

    fun createSheetDialog(
        activity: Activity,
        contentView: View,
        maxWidthDp: Int = 620,
        widthFraction: Float = 0.90f,
        maxHeightFraction: Float = 0.88f,
        fixedHeightDp: Int = 0,
    ): AlertDialog {
        // Subclass AlertDialog so window size, centered gravity, transparent background, and
        // zero window animation are applied inside onStart() — synchronously BEFORE Dialog.show()
        // calls WindowManager.addView(). This eliminates the 1-frame wide/offset jump on E-Ink!
        return object : AlertDialog(activity) {
            override fun onStart() {
                super.onStart()
                window?.let { win ->
                    win.setBackgroundDrawableResource(android.R.color.transparent)
                    win.setWindowAnimations(0)
                    win.setGravity(Gravity.CENTER)
                    win.decorView.setPadding(0, 0, 0, 0)
                    val dm = activity.resources.displayMetrics
                    val maxW = (maxWidthDp * dm.density).toInt()
                    val desiredW = min((dm.widthPixels * widthFraction).toInt(), maxW)
                    val maxH = (dm.heightPixels * maxHeightFraction).toInt()

                    val desiredH = if (fixedHeightDp > 0) {
                        min((fixedHeightDp * dm.density).toInt(), maxH)
                    } else {
                        contentView.measure(
                            View.MeasureSpec.makeMeasureSpec(desiredW, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                        )
                        if (contentView.measuredHeight > maxH) {
                            maxH
                        } else {
                            WindowManager.LayoutParams.WRAP_CONTENT
                        }
                    }
                    win.setLayout(desiredW, desiredH)
                }
            }
        }.apply {
            setView(contentView, 0, 0, 0, 0)
        }
    }

    /**
     * Builds a cohesive monochrome Paper Editorial Action Sheet (replaces unstyled AlertDialog lists).
     */
    fun buildActionSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        actions: List<SheetAction>,
        closeText: String = "Close",
        footerPrimaryText: String? = null,
        onFooterPrimary: (() -> Unit)? = null,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Fixed sticky header
        val header = buildSheetHeader(activity, title, subtitle, closeText) {
            // dismissed below via tag
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        // Scrollable action list with custom pure-Canvas E-Ink scroll rail
        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val listCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padStart = (20 * dp).toInt()
            val padEnd = (12 * dp).toInt()
            val padV = (14 * dp).toInt()
            setPadding(padStart, padV, padEnd, padV)
        }

        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        header.second.setOnClickListener { dialogHolder[0]?.dismiss() }

        actions.forEachIndexed { index, action ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(
                    if (action.selected) R.drawable.bg_island_active else R.drawable.bg_editorial_tile,
                )
                val pH = (14 * dp).toInt()
                val pV = (12 * dp).toInt()
                setPadding(pH, pV, pH, pV)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) topMargin = (8 * dp).toInt()
                }
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleView = TextView(activity).apply {
                text = action.title
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (action.selected) white else black)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(titleView)

            if (!action.subtitle.isNullOrBlank()) {
                val subView = TextView(activity).apply {
                    text = action.subtitle
                    textSize = 11.5f
                    setTextColor(if (action.selected) 0xFFDDDDDD.toInt() else muted)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = (2 * dp).toInt() }
                }
                textCol.addView(subView)
            }
            row.addView(textCol)

            if (!action.badge.isNullOrBlank()) {
                val badgeView = TextView(activity).apply {
                    text = action.badge
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (action.selected) black else white)
                    setBackgroundResource(
                        if (action.selected) R.drawable.bg_editorial_pill_btn else R.drawable.bg_island_active,
                    )
                    gravity = Gravity.CENTER
                    setPadding((9 * dp).toInt(), (4 * dp).toInt(), (9 * dp).toInt(), (4 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (8 * dp).toInt() }
                }
                row.addView(badgeView)
            } else if (action.destructive) {
                val tagView = TextView(activity).apply {
                    text = "DELETE"
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    setBackgroundResource(R.drawable.bg_seg_normal)
                    gravity = Gravity.CENTER
                    setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (8 * dp).toInt() }
                }
                row.addView(tagView)
            }

            row.setOnClickListener {
                dialogHolder[0]?.dismiss()
                action.onClick()
            }
            listCol.addView(row)
        }

        scroll.addView(listCol)
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        if (!footerPrimaryText.isNullOrBlank() && onFooterPrimary != null) {
            root.addView(buildDivider(activity))
            val footer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                val p = (16 * dp).toInt()
                setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), p)
            }
            val btn = TextView(activity).apply {
                text = footerPrimaryText
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(white)
                setBackgroundResource(R.drawable.bg_island_active)
                gravity = Gravity.CENTER
                setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
                setOnClickListener {
                    dialogHolder[0]?.dismiss()
                    onFooterPrimary()
                }
            }
            footer.addView(btn)
            root.addView(footer)
        }

        val dialog = createSheetDialog(activity, root, maxWidthDp = 520, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a Paper Editorial Multi-Toggle Sheet (with crisp ON/OFF pills per row).
     */
    fun buildMultiChoiceSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        items: List<Pair<String, Boolean>>,
        saveText: String = "Save",
        onSave: (BooleanArray) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val states = BooleanArray(items.size) { items[it].second }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, subtitle, "Cancel") {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val listCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
        }

        items.forEachIndexed { idx, (label, _) ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) topMargin = (8 * dp).toInt()
                }
            }
            val txt = TextView(activity).apply {
                text = label
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val pill = TextView(activity).apply {
                gravity = Gravity.CENTER
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams((62 * dp).toInt(), (32 * dp).toInt())
            }
            styleTogglePill(pill, states[idx])
            row.setOnClickListener {
                states[idx] = !states[idx]
                styleTogglePill(pill, states[idx])
                invalidateSheetOnEink(root)
            }
            row.addView(txt)
            row.addView(pill)
            listCol.addView(row)
        }

        scroll.addView(listCol)
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(buildDivider(activity))

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val btnSave = TextView(activity).apply {
            text = saveText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                dialogHolder[0]?.dismiss()
                onSave(states)
            }
        }
        footer.addView(btnSave)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 500, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a Paper Editorial Input Sheet (replaces unstyled EditText AlertDialogs).
     */
    fun buildInputSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        initialText: String = "",
        hint: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        confirmText: String = "Save",
        onConfirm: (String) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, subtitle, "Cancel") {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val edit = EditText(activity).apply {
            setText(initialText)
            setSelection(initialText.length)
            this.hint = hint
            this.inputType = inputType
            setSingleLine(true)
            textSize = 15f
            setTextColor(black)
            setHintTextColor(muted)
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        body.addView(edit)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (16 * dp).toInt() }
        }
        val btnConfirm = TextView(activity).apply {
            text = confirmText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                val value = edit.text?.toString().orEmpty()
                dialogHolder[0]?.dismiss()
                onConfirm(value)
            }
        }
        btnRow.addView(btnConfirm)
        body.addView(btnRow)
        root.addView(body)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 480, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    private class MaxHeightScrollView(
        context: android.content.Context,
        private val maxHeightPx: Int,
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val cappedSpec = when (mode) {
                MeasureSpec.UNSPECIFIED -> MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
                else -> MeasureSpec.makeMeasureSpec(min(size, maxHeightPx), mode)
            }
            super.onMeasure(widthMeasureSpec, cappedSpec)
        }
    }

    /**
     * Builds a Paper Editorial Confirmation Sheet (replaces unstyled confirmation AlertDialogs).
     * Uses a height-capped scrollable body with E-Ink scroll rail and a pinned bottom action bar
     * so long messages (e.g. GitHub release notes) never push Cancel/Confirm buttons off screen.
     */
    fun buildConfirmSheetDialog(
        activity: Activity,
        title: String,
        message: String,
        confirmText: String = "Confirm",
        cancelText: String = "Cancel",
        subtitle: String? = null,
        maxWidthDp: Int = 500,
        onConfirm: () -> Unit,
    ): AlertDialog {
        val dm = activity.resources.displayMetrics
        val dp = dm.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, subtitle, null) {}
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val maxScrollPx = (dm.heightPixels * 0.56f).toInt().coerceAtLeast((180 * dp).toInt())
        val scroll = MaxHeightScrollView(activity, maxScrollPx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt())
        }
        val msgView = TextView(activity).apply {
            text = message
            textSize = 14f
            setTextColor(black)
            setLineSpacing(4 * dp, 1f)
        }
        body.addView(msgView)
        scroll.addView(body)
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        root.addView(buildDivider(activity))

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val btnCancel = TextView(activity).apply {
            text = cancelText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = (10 * dp).toInt() }
            setOnClickListener { dialogHolder[0]?.dismiss() }
        }
        val btnOk = TextView(activity).apply {
            text = confirmText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                dialogHolder[0]?.dismiss()
                onConfirm()
            }
        }
        footer.addView(btnCancel)
        footer.addView(btnOk)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = maxWidthDp, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a monochrome Paper Editorial sheet for recoloring, resizing stroke width, and/or
     * toggling Solid vs. Dashed style on Lasso-selected strokes.
     * Only properties explicitly changed by the user are passed as non-null into [onApply].
     */
    fun buildLassoStyleSheetDialog(
        activity: Activity,
        strokeCount: Int,
        initialColor: Int,
        initialWidthMm: Float,
        initialDashed: Boolean,
        hasMixedColors: Boolean,
        hasMixedWidths: Boolean,
        isAllMarkers: Boolean,
        onApply: (newColor: Int?, newWidthMm: Float?, newDashed: Boolean?) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        var selectedColor: Int? = if (hasMixedColors) null else initialColor
        var colorDirty = false
        var currentWidthMm: Float = PenInfoUtils.roundToStep(initialWidthMm.coerceIn(0.15f, 10.0f))
        var widthDirty = false
        var selectedDashed: Boolean = initialDashed
        var dashedDirty = false

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val subText = if (strokeCount == 1) "1 stroke selected" else "$strokeCount strokes selected"
        val header = buildSheetHeader(activity, "Edit Stroke Style", subText, "Cancel") {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
        }

        // 1. Line Style: Solid | Dashed
        body.addView(TextView(activity).apply {
            text = "LINE STYLE"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
        })
        val styleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * dp).toInt() }
        }
        val segSolid = TextView(activity).apply {
            text = "Solid  ———"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
        val segDashed = TextView(activity).apply {
            text = "Dashed  - - -"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f)
        }
        fun syncDashUi() {
            styleSegment(segSolid, !selectedDashed)
            styleSegment(segDashed, selectedDashed)
        }
        segSolid.setOnClickListener {
            selectedDashed = false
            dashedDirty = true
            syncDashUi()
            invalidateSheetOnEink(root)
        }
        segDashed.setOnClickListener {
            selectedDashed = true
            dashedDirty = true
            syncDashUi()
            invalidateSheetOnEink(root)
        }
        syncDashUi()
        styleRow.addView(segSolid)
        styleRow.addView(segDashed)
        body.addView(styleRow)

        // 2. Stroke Width Stepper + Quick Presets
        val widthHeaderRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }
        widthHeaderRow.addView(TextView(activity).apply {
            text = "LINE WIDTH"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val widthValueBadge = TextView(activity).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        }
        widthHeaderRow.addView(widthValueBadge)
        body.addView(widthHeaderRow)

        val stepperRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * dp).toInt() }
        }
        val btnMinus = TextView(activity).apply {
            text = "− 0.05"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((74 * dp).toInt(), (34 * dp).toInt())
        }
        val txtWidthCenter = TextView(activity).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnPlus = TextView(activity).apply {
            text = "+ 0.05"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((74 * dp).toInt(), (34 * dp).toInt())
        }
        stepperRow.addView(btnMinus)
        stepperRow.addView(txtWidthCenter)
        stepperRow.addView(btnPlus)
        body.addView(stepperRow)

        val presets = if (isAllMarkers) {
            listOf(2.0f, 3.0f, 4.0f, 6.0f, 8.0f)
        } else {
            listOf(0.25f, 0.35f, 0.50f, 0.75f, 1.0f, 1.5f)
        }
        val presetRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * dp).toInt() }
        }
        val presetViews = mutableListOf<Pair<Float, TextView>>()
        presets.forEachIndexed { idx, mm ->
            val chip = TextView(activity).apply {
                text = PenSettingPopup.formatCompactWidth(mm)
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, (30 * dp).toInt(), 1f).apply {
                    if (idx < presets.lastIndex) marginEnd = (5 * dp).toInt()
                }
            }
            presetViews += mm to chip
            presetRow.addView(chip)
        }
        body.addView(presetRow)

        fun syncWidthUi() {
            val formatted = PenSettingPopup.formatWidthLabel(currentWidthMm)
            txtWidthCenter.text = if (!widthDirty && hasMixedWidths) "Mixed ($formatted)" else formatted
            widthValueBadge.text = if (widthDirty) "Will set $formatted" else "Unchanged"
            widthValueBadge.setTextColor(if (widthDirty) black else muted)
            for ((mm, chip) in presetViews) {
                val active = widthDirty && kotlin.math.abs(mm - currentWidthMm) < 0.02f
                styleSegment(chip, active)
            }
        }
        val maxW = if (isAllMarkers) 12.0f else 5.0f
        val step = if (isAllMarkers) 0.5f else 0.05f
        if (isAllMarkers) {
            btnMinus.text = "− 0.5"
            btnPlus.text = "+ 0.5"
        }
        btnMinus.setOnClickListener {
            currentWidthMm = PenInfoUtils.roundToStep((currentWidthMm - step).coerceAtLeast(0.15f))
            widthDirty = true
            syncWidthUi()
            invalidateSheetOnEink(root)
        }
        btnPlus.setOnClickListener {
            currentWidthMm = PenInfoUtils.roundToStep((currentWidthMm + step).coerceAtMost(maxW))
            widthDirty = true
            syncWidthUi()
            invalidateSheetOnEink(root)
        }
        for ((mm, chip) in presetViews) {
            chip.setOnClickListener {
                currentWidthMm = mm
                widthDirty = true
                syncWidthUi()
                invalidateSheetOnEink(root)
            }
        }
        syncWidthUi()

        // 3. 3x6 Color Palette Grid (exact Boox grays + vibrant colors)
        val colorHeaderRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }
        colorHeaderRow.addView(TextView(activity).apply {
            text = "STROKE COLOR"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val colorDetailBadge = TextView(activity).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
        }
        colorHeaderRow.addView(colorDetailBadge)
        body.addView(colorHeaderRow)

        val allColors = StrokeColor.values()
        val cols = 6
        val swatchViews = mutableListOf<Triple<StrokeColor, View, Pair<TextView, View>>>()
        val gridCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * dp).toInt() }
        }
        var rowLayout: LinearLayout? = null
        allColors.forEachIndexed { idx, sc ->
            if (idx % cols == 0) {
                rowLayout = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0) topMargin = (6 * dp).toInt()
                    }
                }
                gridCol.addView(rowLayout)
            }
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((2 * dp).toInt(), (3 * dp).toInt(), (2 * dp).toInt(), (3 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val circle = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt())
            }
            val label = TextView(activity).apply {
                text = activity.getString(sc.textResId)
                textSize = 9.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (2 * dp).toInt() }
            }
            val dot = View(activity).apply {
                setBackgroundResource(R.drawable.bg_island_active)
                layoutParams = LinearLayout.LayoutParams((5 * dp).toInt(), (5 * dp).toInt()).apply {
                    topMargin = (2 * dp).toInt()
                }
            }
            cell.addView(circle)
            cell.addView(label)
            cell.addView(dot)
            rowLayout?.addView(cell)
            swatchViews += Triple(sc, circle, label to dot)
        }
        body.addView(gridCol)

        fun syncColorUi() {
            val activeVal = selectedColor
            colorDetailBadge.text = if (activeVal != null) {
                val found = StrokeColor.find(activeVal)
                val prefix = if (colorDirty) "Will set " else ""
                "$prefix${activity.getString(found.textResId)}"
            } else {
                "Mixed (Unchanged)"
            }
            colorDetailBadge.setTextColor(if (colorDirty) black else muted)
            for ((sc, circle, labelDot) in swatchViews) {
                val isSel = activeVal != null && sc.value == activeVal
                val gd = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(sc.value)
                    setStroke(((if (isSel) 2.4f else 1.2f) * dp).toInt().coerceAtLeast(1), black)
                }
                circle.background = gd
                labelDot.first.setTextColor(if (isSel) black else muted)
                labelDot.first.setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                labelDot.second.visibility = if (isSel) View.VISIBLE else View.INVISIBLE
            }
        }
        swatchViews.forEach { (sc, circle, _) ->
            (circle.parent as? View)?.setOnClickListener {
                selectedColor = sc.value
                colorDirty = true
                syncColorUi()
                invalidateSheetOnEink(root)
            }
        }
        syncColorUi()

        scroll.addView(body)
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(buildDivider(activity))

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val btnApply = TextView(activity).apply {
            text = "Apply Style"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                dialogHolder[0]?.dismiss()
                if (colorDirty || widthDirty || dashedDirty) {
                    onApply(
                        if (colorDirty) selectedColor else null,
                        if (widthDirty) currentWidthMm else null,
                        if (dashedDirty) selectedDashed else null,
                    )
                }
            }
        }
        footer.addView(btnApply)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 500, widthFraction = 0.88f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a Paper Editorial modal sheet for saving Lasso-selected handwritten strokes as an
     * Outline heading. Displays the tightly-cropped handwritten preview bitmap and an optional
     * text label field (leaving it blank shows the handwritten snippet directly in Outline).
     */
    fun buildAddHeadingSheetDialog(
        activity: Activity,
        pageNumber: Int,
        previewBitmap: Bitmap?,
        onConfirm: (optionalTitle: String) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(
            activity = activity,
            title = "Add to Outline",
            subtitle = "Page $pageNumber  •  Handwritten section heading",
            closeText = "Cancel",
        ) {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (18 * dp).toInt())
        }

        if (previewBitmap != null && !previewBitmap.isRecycled) {
            body.addView(TextView(activity).apply {
                text = "SELECTED HANDWRITING PREVIEW"
                textSize = 10.5f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setTextColor(muted)
            })
            val previewFrame = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_editorial_thumb)
                setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (8 * dp).toInt() }
            }
            val previewImg = ImageView(activity).apply {
                adjustViewBounds = true
                maxHeight = (88 * dp).toInt()
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(previewBitmap)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            previewFrame.addView(previewImg)
            body.addView(previewFrame)
        }

        body.addView(TextView(activity).apply {
            text = "OPTIONAL TEXT LABEL"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (previewBitmap != null) topMargin = (14 * dp).toInt()
            }
        })

        val edit = EditText(activity).apply {
            hint = "Leave blank to show handwriting directly"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            textSize = 14.5f
            setTextColor(black)
            setHintTextColor(muted)
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        body.addView(edit)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (16 * dp).toInt() }
        }
        val btnConfirm = TextView(activity).apply {
            text = "Add to Outline"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                val label = edit.text?.toString().orEmpty()
                dialogHolder[0]?.dismiss()
                onConfirm(label)
            }
        }
        btnRow.addView(btnConfirm)
        body.addView(btnRow)
        root.addView(body)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 480, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Upgraded visual Add Pen creator sheet: pick brush type, Solid/Dashed line style,
     * fine stroke width (with quick chips), and ink color with a live summary preview banner,
     * plus a 1-tap shortcut into Drag-and-Drop Reorder Pens.
     */
    fun buildAddPenSheetDialog(
        activity: Activity,
        currentSlotCount: Int,
        maxSlots: Int,
        onOpenReorder: () -> Unit,
        onAddPen: (shapeType: Int, widthMm: Float, color: Int, texture: Int) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        var selectedType = ShapeType.FOUNTAIN_PEN
        var widthMm = ToolbarConfig.defaultWidthForType(selectedType.value)
        var selectedColor = ToolbarConfig.defaultColorForType(selectedType.value)
        var isDashed = false
        var userTouchedColor = false

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(
            activity = activity,
            title = "Add Pen to Side Rail",
            subtitle = "Configure brush, width & color ($currentSlotCount/$maxSlots slots)",
            closeText = "Cancel",
        ) {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
        }

        // Live configured pen summary card
        val previewCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val previewIcon = ImageView(activity).apply {
            layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt()).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        val previewDot = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams((14 * dp).toInt(), (14 * dp).toInt()).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        val previewLabel = TextView(activity).apply {
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewCard.addView(previewIcon)
        previewCard.addView(previewDot)
        previewCard.addView(previewLabel)
        body.addView(previewCard)

        // 1. Brush Type Icon Grid (5 types)
        body.addView(TextView(activity).apply {
            text = "PEN TYPE"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        })
        val typeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        val shortTypeNames = mapOf(
            ShapeType.FOUNTAIN_PEN to "Fountain",
            ShapeType.SOFT_PEN to "Brush",
            ShapeType.HARD_PEN to "Ballpoint",
            ShapeType.CHARCOAL_PEN to "Pencil",
            ShapeType.MARKER_PEN to "Marker",
        )
        val typeCells = mutableListOf<Triple<ShapeType, LinearLayout, Pair<ImageView, TextView>>>()
        ShapeType.values().forEachIndexed { idx, st ->
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < ShapeType.values().lastIndex) marginEnd = (5 * dp).toInt()
                }
            }
            val ic = ImageView(activity).apply {
                setImageResource(st.iconResId)
                layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
            }
            val lbl = TextView(activity).apply {
                text = shortTypeNames[st] ?: activity.getString(st.textResId)
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (4 * dp).toInt() }
            }
            cell.addView(ic)
            cell.addView(lbl)
            typeRow.addView(cell)
            typeCells += Triple(st, cell, ic to lbl)
        }
        body.addView(typeRow)

        // 2. Line Style (Solid | Dashed)
        body.addView(TextView(activity).apply {
            text = "LINE STYLE"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        })
        val styleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        val segSolid = TextView(activity).apply {
            text = "Solid  ———"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (34 * dp).toInt(), 1f).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
        val segDashed = TextView(activity).apply {
            text = "Dashed  - - -"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (34 * dp).toInt(), 1f)
        }
        styleRow.addView(segSolid)
        styleRow.addView(segDashed)
        body.addView(styleRow)

        // 3. Width Stepper + Quick Chips
        body.addView(TextView(activity).apply {
            text = "LINE WIDTH"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        })
        val stepperRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        val btnMinus = TextView(activity).apply {
            text = "− 0.05"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((72 * dp).toInt(), (32 * dp).toInt())
        }
        val txtWidth = TextView(activity).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnPlus = TextView(activity).apply {
            text = "+ 0.05"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((72 * dp).toInt(), (32 * dp).toInt())
        }
        stepperRow.addView(btnMinus)
        stepperRow.addView(txtWidth)
        stepperRow.addView(btnPlus)
        body.addView(stepperRow)

        val chipRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        body.addView(chipRow)

        // 4. Ink Color Swatches (3x6)
        val colorHeaderRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        }
        colorHeaderRow.addView(TextView(activity).apply {
            text = "INK COLOR"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val colorBadge = TextView(activity).apply {
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        }
        colorHeaderRow.addView(colorBadge)
        body.addView(colorHeaderRow)

        val allColors = StrokeColor.values()
        val cols = 6
        val swatchViews = mutableListOf<Triple<StrokeColor, View, Pair<TextView, View>>>()
        val gridCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        var cRow: LinearLayout? = null
        allColors.forEachIndexed { idx, sc ->
            if (idx % cols == 0) {
                cRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0) topMargin = (5 * dp).toInt()
                    }
                }
                gridCol.addView(cRow)
            }
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val circle = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt())
            }
            val lbl = TextView(activity).apply {
                text = activity.getString(sc.textResId)
                textSize = 9.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (2 * dp).toInt() }
            }
            val dot = View(activity).apply {
                setBackgroundResource(R.drawable.bg_island_active)
                layoutParams = LinearLayout.LayoutParams((5 * dp).toInt(), (5 * dp).toInt()).apply {
                    topMargin = (2 * dp).toInt()
                }
            }
            cell.addView(circle)
            cell.addView(lbl)
            cell.addView(dot)
            cRow?.addView(cell)
            swatchViews += Triple(sc, circle, lbl to dot)
        }
        body.addView(gridCol)

        fun isMarkerSelected(): Boolean = selectedType == ShapeType.MARKER_PEN

        fun syncAllUi(invalidateEink: Boolean) {
            val tex = ShapeTexture.withDashed(ToolbarConfig.DEFAULT_TEXTURE, isDashed)
            val tmpSlot = PenSlot("preview", selectedType.value, widthMm, selectedColor, tex)
            previewIcon.setImageResource(selectedType.iconResId)
            previewIcon.setColorFilter(black)
            previewDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(selectedColor)
                setStroke((1.3f * dp).toInt().coerceAtLeast(1), black)
            }
            previewLabel.text = ToolbarConfig.slotSummary(tmpSlot)

            for ((st, cell, icLbl) in typeCells) {
                val active = st == selectedType
                cell.setBackgroundResource(if (active) R.drawable.bg_island_active else R.drawable.bg_editorial_tile)
                icLbl.first.setColorFilter(if (active) white else black)
                icLbl.second.setTextColor(if (active) white else black)
            }

            styleSegment(segSolid, !isDashed)
            styleSegment(segDashed, isDashed)

            val marker = isMarkerSelected()
            btnMinus.text = if (marker) "− 0.5" else "− 0.05"
            btnPlus.text = if (marker) "+ 0.5" else "+ 0.05"
            txtWidth.text = PenSettingPopup.formatWidthLabel(widthMm)

            val presets = if (marker) listOf(2.0f, 3.0f, 4.0f, 6.0f, 8.0f) else listOf(0.25f, 0.35f, 0.50f, 0.75f, 1.0f, 1.5f)
            chipRow.removeAllViews()
            presets.forEachIndexed { idx, mm ->
                val chip = TextView(activity).apply {
                    text = PenSettingPopup.formatCompactWidth(mm)
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, (28 * dp).toInt(), 1f).apply {
                        if (idx < presets.lastIndex) marginEnd = (5 * dp).toInt()
                    }
                    setOnClickListener {
                        widthMm = mm
                        syncAllUi(invalidateEink = true)
                    }
                }
                styleSegment(chip, kotlin.math.abs(mm - widthMm) < 0.02f)
                chipRow.addView(chip)
            }

            val foundColor = StrokeColor.find(selectedColor)
            colorBadge.text = activity.getString(foundColor.textResId)
            for ((sc, circle, labelDot) in swatchViews) {
                val isSel = sc.value == selectedColor
                circle.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(sc.value)
                    setStroke(((if (isSel) 2.4f else 1.2f) * dp).toInt().coerceAtLeast(1), black)
                }
                labelDot.first.setTextColor(if (isSel) black else muted)
                labelDot.first.setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                labelDot.second.visibility = if (isSel) View.VISIBLE else View.INVISIBLE
            }

            if (invalidateEink) {
                invalidateSheetOnEink(root)
            }
        }

        typeCells.forEach { (st, cell, _) ->
            cell.setOnClickListener {
                val wasMarker = isMarkerSelected()
                selectedType = st
                val nowMarker = isMarkerSelected()
                if (wasMarker != nowMarker) {
                    widthMm = ToolbarConfig.defaultWidthForType(st.value)
                    if (!userTouchedColor) {
                        selectedColor = ToolbarConfig.defaultColorForType(st.value)
                    }
                } else {
                    widthMm = ToolbarConfig.defaultWidthForType(st.value)
                }
                syncAllUi(invalidateEink = true)
            }
        }
        segSolid.setOnClickListener {
            isDashed = false
            syncAllUi(invalidateEink = true)
        }
        segDashed.setOnClickListener {
            isDashed = true
            syncAllUi(invalidateEink = true)
        }
        btnMinus.setOnClickListener {
            val step = if (isMarkerSelected()) 0.5f else 0.05f
            val minW = if (isMarkerSelected()) 1.0f else 0.15f
            widthMm = PenInfoUtils.roundToStep((widthMm - step).coerceAtLeast(minW))
            syncAllUi(invalidateEink = true)
        }
        btnPlus.setOnClickListener {
            val step = if (isMarkerSelected()) 0.5f else 0.05f
            val maxW = if (isMarkerSelected()) 12.0f else 5.0f
            widthMm = PenInfoUtils.roundToStep((widthMm + step).coerceAtMost(maxW))
            syncAllUi(invalidateEink = true)
        }
        swatchViews.forEach { (sc, circle, _) ->
            (circle.parent as? View)?.setOnClickListener {
                selectedColor = sc.value
                userTouchedColor = true
                syncAllUi(invalidateEink = true)
            }
        }
        syncAllUi(invalidateEink = false)

        scroll.addView(body)
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(buildDivider(activity))

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
        }
        val btnReorder = TextView(activity).apply {
            text = "≡ Reorder Pens"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
            setOnClickListener {
                dialogHolder[0]?.dismiss()
                onOpenReorder()
            }
        }
        val spacer = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val btnAdd = TextView(activity).apply {
            text = "+ Add to Side Rail"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                val tex = ShapeTexture.withDashed(ToolbarConfig.DEFAULT_TEXTURE, isDashed)
                dialogHolder[0]?.dismiss()
                onAddPen(selectedType.value, widthMm, selectedColor, tex)
            }
        }
        footer.addView(btnReorder)
        footer.addView(spacer)
        footer.addView(btnAdd)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 520, widthFraction = 0.88f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Interactive Drag-and-Drop Pen Manager sheet backed by [RecyclerView] + [ItemTouchHelper].
     * Drag the left `≡` handle (instant, zero-delay) or long-press any pen row to reorder live,
     * or tap inline Edit / Dup / × controls to manage Side Rail pen slots without leaving the sheet.
     */
    fun buildManagePenSlotsSheetDialog(
        activity: Activity,
        initialSlots: List<PenSlot>,
        activeSlotId: String,
        maxSlots: Int,
        onOrderChanged: (List<PenSlot>) -> Unit,
        onEditSlot: (PenSlot) -> Unit,
        onDuplicateSlot: (PenSlot) -> PenSlot?,
        onRemoveSlot: (PenSlot) -> Boolean,
        onAddPen: () -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val slots = initialSlots.toMutableList()
        var currentActiveId = activeSlotId
        val dialogHolder = arrayOfNulls<AlertDialog>(1)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Custom header so subtitle count updates dynamically on inline Duplicate / Remove
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (12 * dp).toInt()
            }
        }
        val titleView = TextView(activity).apply {
            text = "Manage & Reorder Pens"
            textSize = 18.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        }
        val subtitleView = TextView(activity).apply {
            textSize = 12f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (2 * dp).toInt() }
        }
        titleCol.addView(titleView)
        titleCol.addView(subtitleView)
        val closeBtn = TextView(activity).apply {
            text = "Done"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
            setOnClickListener { dialogHolder[0]?.dismiss() }
        }
        headerRow.addView(titleCol)
        headerRow.addView(closeBtn)
        root.addView(headerRow)
        root.addView(buildDivider(activity))

        val recyclerView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            clipToPadding = false
        }

        val btnAddFooter = TextView(activity).apply {
            text = "+ Add Pen"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((18 * dp).toInt(), (9 * dp).toInt(), (18 * dp).toInt(), (9 * dp).toInt())
            setOnClickListener {
                dialogHolder[0]?.dismiss()
                onAddPen()
            }
        }

        fun syncHeaderAndFooter() {
            subtitleView.text = "Drag ≡ handle to reorder  •  ${slots.size} of $maxSlots slots"
            val canAdd = slots.size < maxSlots
            btnAddFooter.isEnabled = canAdd
            btnAddFooter.alpha = if (canAdd) 1f else 0.4f
        }
        syncHeaderAndFooter()

        var touchHelper: ItemTouchHelper? = null

        class PenSlotVH(
            val rowRoot: LinearLayout,
            val dragHandle: TextView,
            val penIcon: ImageView,
            val colorDot: View,
            val titleTxt: TextView,
            val subTxt: TextView,
            val btnEdit: TextView,
            val btnDup: TextView,
            val btnRemove: TextView,
        ) : RecyclerView.ViewHolder(rowRoot)

        val adapter = object : RecyclerView.Adapter<PenSlotVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PenSlotVH {
                val row = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_editorial_tile)
                    setPadding((8 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = (7 * dp).toInt()
                    }
                }
                val handle = TextView(parent.context).apply {
                    text = "≡"
                    textSize = 20f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(muted)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply {
                        marginEnd = (4 * dp).toInt()
                    }
                }
                val icon = ImageView(parent.context).apply {
                    layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                        marginEnd = (8 * dp).toInt()
                    }
                }
                val dot = View(parent.context).apply {
                    layoutParams = LinearLayout.LayoutParams((12 * dp).toInt(), (12 * dp).toInt()).apply {
                        marginEnd = (9 * dp).toInt()
                    }
                }
                val textCol = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = (6 * dp).toInt()
                    }
                }
                val tView = TextView(parent.context).apply {
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sView = TextView(parent.context).apply {
                    textSize = 11f
                    setTextColor(muted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = (1 * dp).toInt() }
                }
                textCol.addView(tView)
                textCol.addView(sView)

                fun makeMiniPill(label: String, marginEndDp: Int): TextView {
                    return TextView(parent.context).apply {
                        text = label
                        textSize = 11f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(black)
                        setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                        gravity = Gravity.CENTER
                        setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            (30 * dp).toInt(),
                        ).apply {
                            if (marginEndDp > 0) marginEnd = (5 * dp).toInt()
                        }
                    }
                }

                val bEdit = makeMiniPill("Edit", 5)
                val bDup = makeMiniPill("Dup", 5)
                val bRemove = makeMiniPill("×", 0)

                row.addView(handle)
                row.addView(icon)
                row.addView(dot)
                row.addView(textCol)
                row.addView(bEdit)
                row.addView(bDup)
                row.addView(bRemove)
                return PenSlotVH(row, handle, icon, dot, tView, sView, bEdit, bDup, bRemove)
            }

            override fun getItemCount(): Int = slots.size

            override fun onBindViewHolder(holder: PenSlotVH, position: Int) {
                val slot = slots[position]
                val isActive = slot.id == currentActiveId
                val meta = ShapeType.find(slot.shapeType)

                holder.rowRoot.setBackgroundResource(
                    if (isActive) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_tile,
                )
                holder.penIcon.setImageResource(meta.iconResId)
                holder.penIcon.setColorFilter(black)
                holder.colorDot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(slot.color)
                    setStroke((1.2f * dp).toInt().coerceAtLeast(1), black)
                }

                val dashedTag = if (ShapeTexture.isDashed(slot.texture)) "  •  Dashed" else ""
                holder.titleTxt.text = "${ToolbarConfig.shapeTypeName(slot.shapeType)}  ${ToolbarConfig.formatWidthBadge(slot.widthMm)}mm$dashedTag"
                holder.subTxt.text = buildString {
                    append(ToolbarConfig.colorName(slot.color))
                    if (isActive) append("  •  Active")
                }

                holder.dragHandle.setOnTouchListener { _, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        touchHelper?.startDrag(holder)
                    }
                    false
                }

                holder.btnEdit.setOnClickListener {
                    val idx = holder.adapterPosition
                    if (idx != RecyclerView.NO_POSITION && idx in slots.indices) {
                        val target = slots[idx]
                        dialogHolder[0]?.dismiss()
                        onEditSlot(target)
                    }
                }

                val canDup = slots.size < maxSlots
                holder.btnDup.isEnabled = canDup
                holder.btnDup.alpha = if (canDup) 1f else 0.35f
                holder.btnDup.setOnClickListener {
                    val idx = holder.adapterPosition
                    if (idx != RecyclerView.NO_POSITION && idx in slots.indices && slots.size < maxSlots) {
                        val dup = onDuplicateSlot(slots[idx])
                        if (dup != null) {
                            slots.add(idx + 1, dup)
                            notifyDataSetChanged()
                            syncHeaderAndFooter()
                            invalidateSheetOnEink(root)
                        }
                    }
                }

                val canRemove = slots.size > 1
                holder.btnRemove.isEnabled = canRemove
                holder.btnRemove.alpha = if (canRemove) 1f else 0.35f
                holder.btnRemove.setOnClickListener {
                    val idx = holder.adapterPosition
                    if (idx != RecyclerView.NO_POSITION && idx in slots.indices && slots.size > 1) {
                        val target = slots[idx]
                        if (onRemoveSlot(target)) {
                            slots.removeAt(idx)
                            if (target.id == currentActiveId) {
                                currentActiveId = slots.firstOrNull()?.id ?: ""
                            }
                            notifyDataSetChanged()
                            syncHeaderAndFooter()
                            invalidateSheetOnEink(root)
                        }
                    }
                }
            }
        }
        recyclerView.adapter = adapter

        var dragDirty = false
        val dragCallback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun isLongPressDragEnabled(): Boolean = true

            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.adapterPosition
                val to = target.adapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION || from == to) {
                    return false
                }
                if (from < to) {
                    for (i in from until to) Collections.swap(slots, i, i + 1)
                } else {
                    for (i in from downTo to + 1) Collections.swap(slots, i, i - 1)
                }
                adapter.notifyItemMoved(from, to)
                dragDirty = true
                invalidateSheetOnEink(rv)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder is PenSlotVH) {
                    viewHolder.rowRoot.setBackgroundResource(R.drawable.bg_editorial_card_selected)
                    viewHolder.rowRoot.alpha = 0.92f
                    invalidateSheetOnEink(recyclerView)
                }
            }

            override fun clearView(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(rv, viewHolder)
                if (viewHolder is PenSlotVH) {
                    viewHolder.rowRoot.alpha = 1f
                }
                if (dragDirty) {
                    dragDirty = false
                    onOrderChanged(slots.toList())
                    adapter.notifyDataSetChanged()
                    invalidateSheetOnEink(root)
                } else {
                    adapter.notifyDataSetChanged()
                }
            }
        }
        touchHelper = ItemTouchHelper(dragCallback).also { it.attachToRecyclerView(recyclerView) }

        root.addView(
            recyclerView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(buildDivider(activity))

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (14 * dp).toInt())
        }
        footer.addView(TextView(activity).apply {
            text = "Order updates Side Rail immediately"
            textSize = 11.5f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        footer.addView(btnAddFooter)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 560, widthFraction = 0.90f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a Paper Editorial Storage Manager & Database Maintenance sheet showing device free space,
     * app footprint breakdown (SQLite DB + WAL, Images, PDFs, Cache, Trash), 1-tap cleanup & VACUUM,
     * and every notebook sorted largest-first.
     */
    fun buildStorageManagerSheetDialog(
        activity: Activity,
        onClearCache: () -> Unit,
        onCompactDb: () -> Unit,
        onEmptyTrash: () -> Unit,
    ): Pair<AlertDialog, StorageManagerController> {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(
            activity = activity,
            title = "Storage Manager",
            subtitle = "App footprint, cache & SQLite compaction",
            closeText = "Close",
        ) {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt())
        }

        // Busy / status banner
        val statusBanner = TextView(activity).apply {
            text = "Analyzing storage..."
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        body.addView(statusBanner)

        // 1. Device Storage Overview Card
        val deviceCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
        }
        val devTopRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        devTopRow.addView(TextView(activity).apply {
            text = "DEVICE STORAGE"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val txtDeviceFree = TextView(activity).apply {
            text = "—"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        }
        devTopRow.addView(txtDeviceFree)
        deviceCard.addView(devTopRow)

        val barTrack = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            val trackBg = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 5f * dp
                setColor(white)
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), black)
            }
            background = trackBg
            setPadding((1.5f * dp).toInt(), (1.5f * dp).toInt(), (1.5f * dp).toInt(), (1.5f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (12 * dp).toInt(),
            ).apply { topMargin = (8 * dp).toInt() }
        }
        val barFill = View(activity).apply {
            val fillBg = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 3f * dp
                setColor(black)
            }
            background = fillBg
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f)
        }
        val barEmpty = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 100f)
        }
        barTrack.addView(barFill)
        barTrack.addView(barEmpty)
        deviceCard.addView(barTrack)

        val txtAppTotal = TextView(activity).apply {
            text = "Notes Alternative: —"
            textSize = 11.5f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (7 * dp).toInt() }
        }
        deviceCard.addView(txtAppTotal)
        body.addView(deviceCard)

        // 2. 2x2 App Footprint Breakdown Grid
        fun createStatTile(labelText: String): Triple<LinearLayout, TextView, TextView> {
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            }
            tile.addView(TextView(activity).apply {
                text = labelText
                textSize = 9.5f
                letterSpacing = 0.05f
                setTypeface(null, Typeface.BOLD)
                setTextColor(muted)
            })
            val valueTv = TextView(activity).apply {
                text = "—"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (3 * dp).toInt() }
            }
            val subTv = TextView(activity).apply {
                text = ""
                textSize = 10.5f
                setTextColor(muted)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (2 * dp).toInt() }
            }
            tile.addView(valueTv)
            tile.addView(subTv)
            return Triple(tile, valueTv, subTv)
        }

        val (tileDb, valDb, subDb) = createStatTile("DATABASE (INK)")
        val (tileImg, valImg, subImg) = createStatTile("IMAGES & SNIPS")
        val (tilePdf, valPdf, subPdf) = createStatTile("PDF FILES")
        val (tileCache, valCache, subCache) = createStatTile("CACHE & TRASH")

        val gridRow1 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }
        gridRow1.addView(
            tileDb,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (8 * dp).toInt() },
        )
        gridRow1.addView(
            tileImg,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        body.addView(gridRow1)

        val gridRow2 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * dp).toInt() }
        }
        gridRow2.addView(
            tilePdf,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (8 * dp).toInt() },
        )
        gridRow2.addView(
            tileCache,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        body.addView(gridRow2)

        // 3. Maintenance Actions Row
        val actionsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        }
        val btnClearCache = TextView(activity).apply {
            text = "Clear Cache"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((10 * dp).toInt(), (9 * dp).toInt(), (10 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (6 * dp).toInt()
            }
            setOnClickListener { onClearCache() }
        }
        val btnCompactDb = TextView(activity).apply {
            text = "Compact DB"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((10 * dp).toInt(), (9 * dp).toInt(), (10 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onCompactDb() }
        }
        val btnEmptyTrash = TextView(activity).apply {
            text = "Empty Trash"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((10 * dp).toInt(), (9 * dp).toInt(), (10 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (6 * dp).toInt()
            }
            setOnClickListener { onEmptyTrash() }
        }
        actionsRow.addView(btnClearCache)
        actionsRow.addView(btnCompactDb)
        actionsRow.addView(btnEmptyTrash)
        body.addView(actionsRow)

        body.addView(TextView(activity).apply {
            text = "Compact DB runs SQLite VACUUM and removes unreferenced media files."
            textSize = 10.5f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        })

        // 4. Notebooks by Size Header + List
        val nbHeaderRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (14 * dp).toInt()
                bottomMargin = (6 * dp).toInt()
            }
        }
        nbHeaderRow.addView(TextView(activity).apply {
            text = "NOTEBOOKS BY SIZE"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val txtNbCount = TextView(activity).apply {
            text = ""
            textSize = 11f
            setTextColor(muted)
        }
        nbHeaderRow.addView(txtNbCount)
        body.addView(nbHeaderRow)

        val notebooksListContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        body.addView(notebooksListContainer)

        scroll.addView(body)
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        fun setButtonsEnabled(enabled: Boolean) {
            btnClearCache.isEnabled = enabled
            btnCompactDb.isEnabled = enabled
            btnEmptyTrash.isEnabled = enabled
            btnClearCache.alpha = if (enabled) 1f else 0.45f
            btnCompactDb.alpha = if (enabled) 1f else 0.45f
            btnEmptyTrash.alpha = if (enabled) 1f else 0.45f
        }
        setButtonsEnabled(false)

        val controller = StorageManagerController(
            onBusy = { msg ->
                statusBanner.text = msg
                statusBanner.visibility = View.VISIBLE
                setButtonsEnabled(false)
                invalidateSheetOnEink(root)
            },
            onBind = { summary ->
                statusBanner.visibility = View.GONE
                setButtonsEnabled(true)

                val usedPct = StorageStatsFormatter.computeUsedPercent(
                    summary.deviceFreeBytes,
                    summary.deviceTotalBytes,
                )
                txtDeviceFree.text = if (summary.deviceTotalBytes > 0L) {
                    "${StorageStatsFormatter.formatBytes(summary.deviceFreeBytes)} free"
                } else {
                    "Unavailable"
                }
                (barFill.layoutParams as? LinearLayout.LayoutParams)?.weight = usedPct.toFloat()
                (barEmpty.layoutParams as? LinearLayout.LayoutParams)?.weight = (100 - usedPct).toFloat()
                barTrack.requestLayout()

                val devUsedStr = if (summary.deviceTotalBytes > 0L) {
                    "  •  Device $usedPct% full (${StorageStatsFormatter.formatBytes(summary.deviceTotalBytes)} total)"
                } else {
                    ""
                }
                txtAppTotal.text = "Notes Alternative: ${StorageStatsFormatter.formatBytes(summary.totalAppBytes)}$devUsedStr"

                valDb.text = StorageStatsFormatter.formatBytes(summary.totalDbBytes)
                subDb.text = if (summary.walAndShmBytes > 0L) {
                    "DB ${StorageStatsFormatter.formatBytes(summary.databaseBytes)} + WAL ${StorageStatsFormatter.formatBytes(summary.walAndShmBytes)}"
                } else {
                    "Clean SQLite database"
                }

                valImg.text = StorageStatsFormatter.formatBytes(summary.imagesBytes)
                subImg.text = if (summary.orphanImageCount > 0) {
                    "${summary.orphanImageCount} unlinked (${StorageStatsFormatter.formatBytes(summary.orphanImageBytes)})"
                } else {
                    "All media linked"
                }

                valPdf.text = StorageStatsFormatter.formatBytes(summary.pdfsBytes)
                subPdf.text = "Imported PDF copies"

                valCache.text = StorageStatsFormatter.formatBytes(summary.totalCacheBytes)
                subCache.text = if (summary.trashedItemCount > 0) {
                    "${summary.trashedItemCount} in Trash (${StorageStatsFormatter.formatBytes(summary.trashedNotebookBytes)})"
                } else {
                    "Thumbs ${StorageStatsFormatter.formatBytes(summary.thumbCacheBytes)}"
                }

                btnClearCache.isEnabled = summary.totalCacheBytes > 0L
                btnClearCache.alpha = if (summary.totalCacheBytes > 0L) 1f else 0.45f
                btnEmptyTrash.visibility = if (summary.trashedItemCount > 0) View.VISIBLE else View.GONE

                txtNbCount.text = "${summary.notebooks.size} ${if (summary.notebooks.size == 1) "notebook" else "notebooks"}"
                notebooksListContainer.removeAllViews()
                if (summary.notebooks.isEmpty()) {
                    notebooksListContainer.addView(TextView(activity).apply {
                        text = "No notebooks stored yet."
                        textSize = 12.5f
                        setTextColor(muted)
                        setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
                    })
                } else {
                    summary.notebooks.forEachIndexed { idx, item ->
                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundResource(R.drawable.bg_editorial_tile)
                            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                if (idx > 0) topMargin = (6 * dp).toInt()
                            }
                        }
                        val leftCol = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                marginEnd = (10 * dp).toInt()
                            }
                        }
                        leftCol.addView(TextView(activity).apply {
                            text = if (item.isTrashed) "${item.title} [Trash]" else item.title
                            textSize = 13f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(if (item.isTrashed) muted else black)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        val mediaBytes = item.imageBytes + item.pdfBytes
                        val detailParts = buildString {
                            append(item.folderPath)
                            append("  •  ")
                            append(item.pageCount)
                            append(if (item.pageCount == 1) " page" else " pages")
                            append("  •  Ink ")
                            append(StorageStatsFormatter.formatBytes(item.inkBytes))
                            if (mediaBytes > 0L) {
                                append(" + Media ")
                                append(StorageStatsFormatter.formatBytes(mediaBytes))
                            }
                        }
                        leftCol.addView(TextView(activity).apply {
                            text = detailParts
                            textSize = 10.5f
                            setTextColor(muted)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply { topMargin = (2 * dp).toInt() }
                        })
                        row.addView(leftCol)
                        row.addView(TextView(activity).apply {
                            text = StorageStatsFormatter.formatBytes(item.totalBytes)
                            textSize = 12.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(black)
                        })
                        notebooksListContainer.addView(row)
                    }
                }
                invalidateSheetOnEink(root)
            },
        )

        val dialog = createSheetDialog(activity, root, maxWidthDp = 560, widthFraction = 0.90f)
        dialogHolder[0] = dialog
        return dialog to controller
    }

    private fun buildSheetHeader(
        activity: Activity,
        title: String,
        subtitle: String?,
        closeText: String?,
        onClose: () -> Unit,
    ): Pair<LinearLayout, TextView> {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        val txtTitle = TextView(activity).apply {
            text = title
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(txtTitle)
        if (!subtitle.isNullOrBlank()) {
            val txtSub = TextView(activity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(muted)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (2 * dp).toInt() }
            }
            titleCol.addView(txtSub)
        }
        row.addView(titleCol)

        val btnClose = TextView(activity).apply {
            text = closeText ?: ""
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            visibility = if (closeText.isNullOrBlank()) View.GONE else View.VISIBLE
            setOnClickListener { onClose() }
        }
        row.addView(btnClose)
        return row to btnClose
    }

    private fun buildDivider(activity: Activity): View {
        val dp = activity.resources.displayMetrics.density
        return View(activity).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt().coerceAtLeast(1),
            )
        }
    }

    fun styleSegment(view: TextView, selected: Boolean) {
        val ctx = view.context
        view.setBackgroundResource(if (selected) R.drawable.bg_seg_selected else R.drawable.bg_seg_normal)
        view.setTextColor(ContextCompat.getColor(ctx, if (selected) R.color.white else R.color.black))
    }

    /**
     * Styles a segment inside a unified rounded segmented pill track (`bg_seg_track`):
     * crisp solid black pill for the active choice and clean borderless charcoal text for inactive choices.
     */
    fun styleTrackSegment(view: TextView, selected: Boolean) {
        view.setBackgroundResource(if (selected) R.drawable.bg_seg_track_selected else R.drawable.bg_seg_track_normal)
        view.setTextColor(if (selected) Color.WHITE else 0xFF2B2B2B.toInt())
        view.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    /**
     * Styles a left Split-Sidebar category tab (icon + label) with a solid black pill when active.
     */
    fun styleSidebarTab(row: View, icon: ImageView, label: TextView, selected: Boolean) {
        row.setBackgroundResource(if (selected) R.drawable.bg_sidebar_item_active else R.drawable.bg_sidebar_item_normal)
        val fg = if (selected) Color.WHITE else 0xFF2B2B2B.toInt()
        icon.imageTintList = ColorStateList.valueOf(fg)
        label.setTextColor(fg)
        label.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    /**
     * Styles a compact status pill ("Custom" vs "Default") on selected-folder location cards.
     */
    fun styleFolderModeBadge(view: TextView, isCustom: Boolean, label: String) {
        view.text = label
        if (isCustom) {
            view.setBackgroundResource(R.drawable.bg_seg_track_selected)
            view.setTextColor(Color.WHITE)
        } else {
            view.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            view.setTextColor(0xFF4A4A4A.toInt())
        }
    }

    /**
     * Pure-Canvas monochrome E-Ink pill switch (track + circular thumb) drawn with exact vector
     * proportions inside any container bounds without stretching or frame-by-frame animation.
     */
    private class EinkSwitchDrawable(
        private val density: Float,
        private val enabled: Boolean,
    ) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xFF111111.toInt()
        }
        private val trackRect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val g = EinkSwitchMetrics.compute(b.width(), b.height(), density, enabled)
            val ox = b.left.toFloat()
            val oy = b.top.toFloat()

            if (enabled) {
                fillPaint.color = 0xFF111111.toInt()
                trackRect.set(ox + g.trackLeft, oy + g.trackTop, ox + g.trackRight, oy + g.trackBottom)
                canvas.drawRoundRect(trackRect, g.cornerRadius, g.cornerRadius, fillPaint)

                fillPaint.color = Color.WHITE
                canvas.drawCircle(ox + g.thumbCenterX, oy + g.thumbCenterY, g.thumbRadius, fillPaint)
            } else {
                val halfStroke = g.strokeWidth * 0.5f
                trackRect.set(
                    ox + g.trackLeft + halfStroke,
                    oy + g.trackTop + halfStroke,
                    ox + g.trackRight - halfStroke,
                    oy + g.trackBottom - halfStroke,
                )
                fillPaint.color = Color.WHITE
                canvas.drawRoundRect(trackRect, g.cornerRadius, g.cornerRadius, fillPaint)

                strokePaint.strokeWidth = g.strokeWidth
                canvas.drawRoundRect(trackRect, g.cornerRadius, g.cornerRadius, strokePaint)

                fillPaint.color = 0xFF111111.toInt()
                canvas.drawCircle(ox + g.thumbCenterX, oy + g.thumbCenterY, g.thumbRadius, fillPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    fun styleTogglePill(view: TextView, enabled: Boolean) {
        view.text = ""
        view.contentDescription = if (enabled) "On" else "Off"
        view.background = EinkSwitchDrawable(view.resources.displayMetrics.density, enabled)
    }

    /**
     * Populates a horizontal container with miniature monochrome paper preview cards for every
     * built-in [PageTemplate], all user-imported Custom Templates (with long-press management),
     * and an optional `+ Import` card for adding custom PDF/Image templates right in place.
     */
    fun populateTemplatePicker(
        inflater: LayoutInflater,
        container: LinearLayout,
        initialSelection: PageTemplate,
        initialCustomTemplateId: String? = null,
        onCustomSelected: ((CustomTemplateStore.CustomTemplateRecord) -> Unit)? = null,
        onImportRequested: (() -> Unit)? = null,
        onCustomLongPress: ((CustomTemplateStore.CustomTemplateRecord) -> Unit)? = null,
        onSelected: (PageTemplate) -> Unit,
    ) {
        container.removeAllViews()
        val ctx = container.context
        val templates = PageTemplate.values()
        val customTemplates = CustomTemplateStore.listTemplates(ctx)
        var currentBuiltIn = initialSelection
        var currentCustomId: String? = initialCustomTemplateId?.takeIf { cid ->
            customTemplates.any { it.id == cid }
        }
        val builtInBindings = mutableListOf<Pair<PageTemplate, ItemTemplateOptionBinding>>()
        val customBindings = mutableListOf<Pair<CustomTemplateStore.CustomTemplateRecord, ItemTemplateOptionBinding>>()

        fun syncSelection() {
            val black = ContextCompat.getColor(ctx, R.color.black)
            val muted = ContextCompat.getColor(ctx, R.color.eink_muted)
            val padPx = (3 * ctx.resources.displayMetrics.density).toInt()
            for ((tpl, b) in builtInBindings) {
                val active = currentCustomId == null && tpl == currentBuiltIn
                b.tplCardFrame.setBackgroundResource(
                    if (active) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_thumb,
                )
                b.tplCardFrame.setPadding(padPx, padPx, padPx, padPx)
                b.tplLabel.setTextColor(if (active) black else muted)
                b.tplLabel.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }
            for ((rec, b) in customBindings) {
                val active = currentCustomId == rec.id
                b.tplCardFrame.setBackgroundResource(
                    if (active) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_thumb,
                )
                b.tplCardFrame.setPadding(padPx, padPx, padPx, padPx)
                b.tplLabel.setTextColor(if (active) black else muted)
                b.tplLabel.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        // 1. Built-in templates
        for (tpl in templates) {
            val itemBinding = ItemTemplateOptionBinding.inflate(inflater, container, false)
            itemBinding.tplPreview.template = tpl
            itemBinding.tplLabel.text = tpl.label
            itemBinding.root.setOnClickListener {
                currentBuiltIn = tpl
                currentCustomId = null
                syncSelection()
                onSelected(tpl)
            }
            builtInBindings += tpl to itemBinding
            container.addView(itemBinding.root)
        }

        // 2. User-imported Custom Templates (PDF & Image)
        if (onCustomSelected != null) {
            for (rec in customTemplates) {
                val itemBinding = ItemTemplateOptionBinding.inflate(inflater, container, false)
                itemBinding.tplPreview.customTemplateId = rec.id
                itemBinding.tplLabel.text = rec.name
                itemBinding.root.setOnClickListener {
                    currentCustomId = rec.id
                    syncSelection()
                    onCustomSelected(rec)
                }
                if (onCustomLongPress != null) {
                    itemBinding.root.setOnLongClickListener {
                        onCustomLongPress(rec)
                        true
                    }
                }
                customBindings += rec to itemBinding
                container.addView(itemBinding.root)
            }
        }

        // 3. Optional "+ Import" card at the end of the horizontal strip
        if (onImportRequested != null) {
            val dp = ctx.resources.displayMetrics.density
            val black = ContextCompat.getColor(ctx, R.color.black)
            val importCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    (64 * dp).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = (4 * dp).toInt()
                }
            }
            val cardFrame = FrameLayout(ctx).apply {
                setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                layoutParams = LinearLayout.LayoutParams((58 * dp).toInt(), (72 * dp).toInt())
            }
            val plusText = TextView(ctx).apply {
                text = "+"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            cardFrame.addView(plusText)
            val label = TextView(ctx).apply {
                text = "Import"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (3 * dp).toInt() }
            }
            importCol.addView(cardFrame)
            importCol.addView(label)
            importCol.setOnClickListener { onImportRequested() }
            container.addView(importCol)
        }

        syncSelection()
    }

    /**
     * Opens a Paper Editorial preview & confirmation dialog for importing a PDF or Image URI
     * as a reusable Custom User Template. If the picked file is a multi-page PDF, includes
     * `- Prev` / `Page X / N` / `Next +` controls with a live monochrome page preview!
     */
    fun showImportCustomTemplateDialog(
        activity: Activity,
        sourceUri: Uri,
        onShowDialog: (AlertDialog) -> Unit = { FullscreenHelper.showDialogImmersive(it) },
        onImported: (CustomTemplateStore.CustomTemplateRecord) -> Unit,
    ) {
        val appCtx = activity.applicationContext
        val mime = runCatching { appCtx.contentResolver.getType(sourceUri) }.getOrNull().orEmpty().lowercase()
        val displayName = queryUriDisplayName(activity, sourceUri)
        val isPdf = mime.contains("pdf") || displayName.endsWith(".pdf", ignoreCase = true)
        val cleanDefaultName = CustomTemplateStore.sanitizeTemplateName(
            displayName.substringBeforeLast('.').ifBlank { if (isPdf) "PDF Template" else "Image Template" },
        )

        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()

        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dlgHolder = arrayOfNulls<AlertDialog>(1)
        val (header, _) = buildSheetHeader(
            activity = activity,
            title = "Import Custom Template",
            subtitle = if (isPdf) "Vector PDF template — stays razor-sharp when zoomed & exported" else "High-resolution image paper template",
            closeText = "Cancel",
        ) { dlgHolder[0]?.dismiss() }
        root.addView(header)
        root.addView(buildDivider(activity))

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt(), (16 * dp).toInt())
        }

        // Live preview frame
        val previewFrame = FrameLayout(activity).apply {
            setBackgroundResource(R.drawable.bg_editorial_thumb)
            val pad = (4 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                (176 * dp).toInt(),
                (248 * dp).toInt(),
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        val previewImage = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(white)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        previewFrame.addView(previewImage)
        body.addView(previewFrame)

        // Optional PDF Page Picker Row (shown when PDF has > 1 page)
        var selectedPdfPage = 0
        var totalPdfPages = 1
        var tempPdfCopy: java.io.File? = null

        val pdfPageRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }
        val btnPrevPage = TextView(activity).apply {
            text = "◀ Prev"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
        }
        val txtPageIndicator = TextView(activity).apply {
            text = "Page 1 of 1"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnNextPage = TextView(activity).apply {
            text = "Next ▶"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
        }
        pdfPageRow.addView(btnPrevPage)
        pdfPageRow.addView(txtPageIndicator)
        pdfPageRow.addView(btnNextPage)
        body.addView(pdfPageRow)

        // Editable Template Name
        body.addView(TextView(activity).apply {
            text = "TEMPLATE NAME"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.06f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        })
        val edtName = EditText(activity).apply {
            setText(cleanDefaultName)
            setSelection(cleanDefaultName.length)
            hint = "e.g. Lab Report, Semi-Log Grid"
            textSize = 14f
            setTextColor(black)
            setHintTextColor(muted)
            setSingleLine(true)
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (4 * dp).toInt() }
        }
        body.addView(edtName)

        val btnSave = TextView(activity).apply {
            text = "Save Custom Template"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((16 * dp).toInt(), (11 * dp).toInt(), (16 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }
        body.addView(btnSave)
        root.addView(body)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 460)
        dlgHolder[0] = dialog

        fun renderPreviewAsync() {
            val pageToRender = selectedPdfPage
            worker.execute {
                val bmp: Bitmap? = if (isPdf) {
                    val f = tempPdfCopy
                    if (f != null && f.exists()) {
                        val b = Bitmap.createBitmap(360, 508, Bitmap.Config.RGB_565)
                        val c = android.graphics.Canvas(b)
                        c.drawColor(android.graphics.Color.WHITE)
                        if (PdfPageRenderer.drawPdfPageOnCanvas(c, f.absolutePath, pageToRender, 360, 508)) {
                            b
                        } else {
                            b.recycle()
                            null
                        }
                    } else {
                        null
                    }
                } else {
                    runCatching {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        appCtx.contentResolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                        var sample = 1
                        while (opts.outWidth / (sample * 2) >= 360 && opts.outHeight / (sample * 2) >= 508) sample *= 2
                        val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                        appCtx.contentResolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, decOpts) }
                    }.getOrNull()
                }
                mainHandler.post {
                    if (!dialog.isShowing) {
                        bmp?.recycle()
                        return@post
                    }
                    if (bmp != null) {
                        previewImage.setImageBitmap(bmp)
                    }
                    txtPageIndicator.text = "Page ${selectedPdfPage + 1} of $totalPdfPages"
                    btnPrevPage.alpha = if (selectedPdfPage > 0) 1f else 0.35f
                    btnNextPage.alpha = if (selectedPdfPage < totalPdfPages - 1) 1f else 0.35f
                    invalidateSheetOnEink(root)
                }
            }
        }

        btnPrevPage.setOnClickListener {
            if (selectedPdfPage > 0) {
                selectedPdfPage--
                renderPreviewAsync()
            }
        }
        btnNextPage.setOnClickListener {
            if (selectedPdfPage < totalPdfPages - 1) {
                selectedPdfPage++
                renderPreviewAsync()
            }
        }

        // Prepare initial preview (copy PDF once to temp for instant page previewing)
        worker.execute {
            if (isPdf) {
                val tmp = java.io.File(appCtx.cacheDir, "tpl_preview_${java.util.UUID.randomUUID()}.pdf")
                val copied = runCatching {
                    appCtx.contentResolver.openInputStream(sourceUri)?.use { ins ->
                        java.io.FileOutputStream(tmp).use { fos -> ins.copyTo(fos) }
                    }
                    tmp.exists() && tmp.length() > 0L
                }.getOrDefault(false)
                if (copied) {
                    tempPdfCopy = tmp
                    totalPdfPages = PdfPageRenderer.getPageCount(tmp.absolutePath).coerceAtLeast(1)
                    mainHandler.post {
                        if (dialog.isShowing) {
                            pdfPageRow.visibility = if (totalPdfPages > 1) View.VISIBLE else View.GONE
                            renderPreviewAsync()
                        }
                    }
                }
            } else {
                renderPreviewAsync()
            }
        }

        btnSave.setOnClickListener {
            val chosenName = edtName.text?.toString().orEmpty().trim().ifEmpty { cleanDefaultName }
            btnSave.isEnabled = false
            btnSave.text = "Saving template..."
            invalidateSheetOnEink(root)
            worker.execute {
                val result = runCatching {
                    if (isPdf) {
                        CustomTemplateStore.importFromPdfUri(appCtx, sourceUri, selectedPdfPage, chosenName)
                    } else {
                        CustomTemplateStore.importFromImageUri(appCtx, sourceUri, chosenName)
                    }
                }
                mainHandler.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    result.onSuccess { rec ->
                        runCatching { dialog.dismiss() }
                        Toast.makeText(activity, "Saved template \"${rec.name}\"", Toast.LENGTH_SHORT).show()
                        onImported(rec)
                    }.onFailure { err ->
                        btnSave.isEnabled = true
                        btnSave.text = "Save Custom Template"
                        Toast.makeText(activity, err.message ?: "Failed to import template", Toast.LENGTH_LONG).show()
                        invalidateSheetOnEink(root)
                    }
                }
            }
        }

        dialog.setOnDismissListener {
            tempPdfCopy?.let { f -> runCatching { f.delete() } }
            tempPdfCopy = null
            worker.shutdown()
        }

        onShowDialog(dialog)
    }

    /**
     * Paper Editorial Custom Template Manager sheet: inspect, rename, delete, or import new
     * PDF / Image page templates.
     */
    fun showManageCustomTemplatesDialog(
        activity: Activity,
        onImportNew: () -> Unit,
        onChanged: () -> Unit,
        onShowDialog: (AlertDialog) -> Unit = { FullscreenHelper.showDialogImmersive(it) },
    ) {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dlgHolder = arrayOfNulls<AlertDialog>(1)
        val (header, _) = buildSheetHeader(
            activity = activity,
            title = "Custom Page Templates",
            subtitle = "Import PDF forms, lab sheets, graph paper, or images",
            closeText = "Done",
        ) { dlgHolder[0]?.dismiss() }
        root.addView(header)
        root.addView(buildDivider(activity))

        val listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
        }
        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(listContainer)
        }
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        root.addView(buildDivider(activity))
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
        }
        val btnImport = TextView(activity).apply {
            text = "+ Import PDF or Image Template"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
        }
        footer.addView(btnImport)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 520)
        dlgHolder[0] = dialog

        fun rebuildRows() {
            listContainer.removeAllViews()
            val templates = CustomTemplateStore.listTemplates(activity)
            if (templates.isEmpty()) {
                listContainer.addView(TextView(activity).apply {
                    text = "No custom templates imported yet.\nTap \"+ Import PDF or Image Template\" below to add lab report headers, Bode/log paper, or custom forms."
                    textSize = 12.5f
                    setTextColor(muted)
                    gravity = Gravity.CENTER
                    setPadding((14 * dp).toInt(), (24 * dp).toInt(), (14 * dp).toInt(), (24 * dp).toInt())
                })
                invalidateSheetOnEink(root)
                return
            }

            for (rec in templates) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_editorial_tile)
                    setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = (7 * dp).toInt() }
                }
                val thumbFrame = FrameLayout(activity).apply {
                    setBackgroundResource(R.drawable.bg_editorial_thumb)
                    val p = (2 * dp).toInt()
                    setPadding(p, p, p, p)
                    layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (54 * dp).toInt()).apply {
                        marginEnd = (10 * dp).toInt()
                    }
                }
                thumbFrame.addView(TemplatePreviewView(activity).apply {
                    customTemplateId = rec.id
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                })
                row.addView(thumbFrame)

                val infoCol = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = (8 * dp).toInt()
                    }
                }
                infoCol.addView(TextView(activity).apply {
                    text = rec.name
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                val kindTag = if (rec.isPdf) "Vector PDF" else "Image PNG"
                val sizeStr = StorageStatsFormatter.formatBytes(CustomTemplateStore.getTemplateSizeBytes(activity, rec))
                infoCol.addView(TextView(activity).apply {
                    text = "$kindTag  •  $sizeStr"
                    textSize = 11f
                    setTextColor(muted)
                })
                row.addView(infoCol)

                val btnRename = TextView(activity).apply {
                    text = "Rename"
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    gravity = Gravity.CENTER
                    setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = (6 * dp).toInt() }
                }
                val btnDelete = TextView(activity).apply {
                    text = "Delete"
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    gravity = Gravity.CENTER
                    setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                }
                btnRename.setOnClickListener {
                    onShowDialog(
                        buildInputSheetDialog(
                            activity = activity,
                            title = "Rename Template",
                            subtitle = null,
                            initialText = rec.name,
                            hint = "Template name",
                            confirmText = "Save",
                        ) { newName ->
                            CustomTemplateStore.renameTemplate(activity, rec.id, newName)
                            rebuildRows()
                            onChanged()
                        },
                    )
                }
                btnDelete.setOnClickListener {
                    onShowDialog(
                        buildConfirmSheetDialog(
                            activity = activity,
                            title = "Delete \"${rec.name}\"?",
                            message = "Removes this template from your template picker. Existing pages that used it will fall back cleanly to Blank.",
                            confirmText = "Delete",
                        ) {
                            CustomTemplateStore.deleteTemplate(activity, rec.id)
                            NotebookThumbnailCache.invalidateAll(activity)
                            rebuildRows()
                            onChanged()
                        },
                    )
                }
                row.addView(btnRename)
                row.addView(btnDelete)
                listContainer.addView(row)
            }
            invalidateSheetOnEink(root)
        }

        btnImport.setOnClickListener {
            dialog.dismiss()
            onImportNew()
        }

        rebuildRows()
        onShowDialog(dialog)
    }

    /**
     * Quick Rename / Delete menu shown when long-pressing a user custom template card in any picker.
     */
    fun showCustomTemplateCardMenu(
        activity: Activity,
        record: CustomTemplateStore.CustomTemplateRecord,
        onChanged: () -> Unit,
        onShowDialog: (AlertDialog) -> Unit = { FullscreenHelper.showDialogImmersive(it) },
    ) {
        val kindTag = if (record.isPdf) "Vector PDF Template" else "Image Template"
        onShowDialog(
            buildActionSheetDialog(
                activity = activity,
                title = record.name,
                subtitle = kindTag,
                actions = listOf(
                    SheetAction(title = "Rename Template") {
                        onShowDialog(
                            buildInputSheetDialog(
                                activity = activity,
                                title = "Rename Template",
                                subtitle = null,
                                initialText = record.name,
                                hint = "Template name",
                                confirmText = "Save",
                            ) { newName ->
                                CustomTemplateStore.renameTemplate(activity, record.id, newName)
                                onChanged()
                            },
                        )
                    },
                    SheetAction(title = "Delete Template", destructive = true) {
                        onShowDialog(
                            buildConfirmSheetDialog(
                                activity = activity,
                                title = "Delete \"${record.name}\"?",
                                message = "Removes this template from your picker.",
                                confirmText = "Delete",
                            ) {
                                CustomTemplateStore.deleteTemplate(activity, record.id)
                                NotebookThumbnailCache.invalidateAll(activity)
                                onChanged()
                            },
                        )
                    },
                ),
                closeText = "Cancel",
            ),
        )
    }

    private fun queryUriDisplayName(activity: Activity, uri: Uri): String {
        runCatching {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val n = c.getString(idx)
                        if (!n.isNullOrBlank()) return n
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Template"
    }

    /**
     * Builds a Paper Editorial PDF Export Sheet featuring a live Sharpness / Resolution selector
     * (`Compact`, `Standard`, `Sharp`, `Ultra 300 PPI`) with quick `- Less` / `+ Sharper` buttons
     * and an instant estimated PDF file size readout (`Est. ~X.X MB`) above the export actions.
     */
    fun buildPdfExportSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String,
        pageStats: List<PdfExportQuality.PageComplexityStats>,
        initialQuality: PdfExportQuality,
        onQualityChanged: (PdfExportQuality) -> Unit,
        actions: List<PdfExportAction>,
        closeText: String = "Cancel",
        pages: List<PageRecord> = emptyList(),
        pdfPath: String? = null,
        repository: NoteRepository? = null,
        currentPageIndex: Int = -1,
        editorWidthPx: Int = 1754,
        editorHeightPx: Int = 2480,
        onOpenSubDialog: ((AlertDialog) -> Unit)? = null,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        var selectedQuality = initialQuality
        var selectedPageIndices: Set<Int>? = null // null = all pages

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, subtitle, closeText) {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padStart = (20 * dp).toInt()
            val padEnd = (12 * dp).toInt()
            val padV = (14 * dp).toInt()
            setPadding(padStart, padV, padEnd, padV)
        }

        // Visual Page Selection Card (when notebook has > 1 page)
        var pageSummaryView: TextView? = null
        var syncUiCallback: (() -> Unit)? = null
        if (pages.size > 1 && repository != null) {
            val pagesCard = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = (10 * dp).toInt() }
            }
            val leftCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (10 * dp).toInt()
                }
            }
            leftCol.addView(TextView(activity).apply {
                text = "PAGES TO EXPORT  •  INCLUDES PDF BOOKMARKS"
                textSize = 10f
                letterSpacing = 0.05f
                setTypeface(null, Typeface.BOLD)
                setTextColor(muted)
            })
            val summaryTv = TextView(activity).apply {
                text = PdfExportPageSelection.formatSelectionSummary(null, pages.size)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (2 * dp).toInt() }
            }
            pageSummaryView = summaryTv
            leftCol.addView(summaryTv)
            pagesCard.addView(leftCol)

            val btnPickPages = TextView(activity).apply {
                text = "Pick Pages..."
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(white)
                setBackgroundResource(R.drawable.bg_island_active)
                gravity = Gravity.CENTER
                setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
            }
            val openPicker = View.OnClickListener {
                val pickerDialog = buildPdfExportPagePickerDialog(
                    activity = activity,
                    pages = pages,
                    pageStats = pageStats,
                    quality = selectedQuality,
                    pdfPath = pdfPath,
                    repository = repository,
                    initialSelectedIndices = selectedPageIndices,
                    currentPageIndex = currentPageIndex,
                    editorWidthPx = editorWidthPx,
                    editorHeightPx = editorHeightPx,
                ) { chosen ->
                    selectedPageIndices = if (chosen.size >= pages.size) null else chosen
                    syncUiCallback?.invoke()
                }
                if (onOpenSubDialog != null) {
                    onOpenSubDialog(pickerDialog)
                } else {
                    FullscreenHelper.showDialogImmersive(pickerDialog)
                }
            }
            btnPickPages.setOnClickListener(openPicker)
            pagesCard.setOnClickListener(openPicker)
            pagesCard.addView(btnPickPages)
            body.addView(pagesCard)
        }

        // Sharpness & Live Estimated Size Card
        val qualityCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = (12 * dp).toInt()
            }
        }

        // Top row: label + live estimated size pill
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(activity).apply {
            text = "PDF SHARPNESS & EST. SIZE"
            textSize = 10.5f
            letterSpacing = 0.05f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sizeBadge = TextView(activity).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        }
        topRow.addView(sizeBadge)
        qualityCard.addView(topRow)

        // Preset buttons row (Compact / Standard / Sharp / Ultra)
        val presetsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }
        val presetViews = mutableListOf<Triple<PdfExportQuality, LinearLayout, Pair<TextView, TextView>>>()
        val allPresets = PdfExportQuality.values()
        allPresets.forEachIndexed { idx, preset ->
            val btn = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding((4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < allPresets.lastIndex) marginEnd = (6 * dp).toInt()
                }
            }
            val lbl = TextView(activity).apply {
                text = preset.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
            }
            val sub = TextView(activity).apply {
                text = preset.dpiLabel
                textSize = 10f
                gravity = Gravity.CENTER
                maxLines = 1
            }
            btn.addView(lbl)
            btn.addView(sub)
            presetsRow.addView(btn)
            presetViews += Triple(preset, btn, lbl to sub)
        }
        qualityCard.addView(presetsRow)

        // Stepper row: [- Less Sharp]  <resolution + description>  [+ Sharper]
        val stepperRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }
        val btnLessSharp = TextView(activity).apply {
            text = "− Less"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((11 * dp).toInt(), (6 * dp).toInt(), (11 * dp).toInt(), (6 * dp).toInt())
        }
        val detailLabel = TextView(activity).apply {
            textSize = 11f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * dp).toInt()
                marginEnd = (8 * dp).toInt()
            }
        }
        val btnMoreSharp = TextView(activity).apply {
            text = "+ Sharper"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((11 * dp).toInt(), (6 * dp).toInt(), (11 * dp).toInt(), (6 * dp).toInt())
        }
        stepperRow.addView(btnLessSharp)
        stepperRow.addView(detailLabel)
        stepperRow.addView(btnMoreSharp)
        qualityCard.addView(stepperRow)

        fun syncQualityUi() {
            val activeStats = if (selectedPageIndices.isNullOrEmpty()) {
                pageStats
            } else {
                pageStats.filterIndexed { i, _ -> i in selectedPageIndices!! }.ifEmpty { pageStats }
            }
            val estBytes = PdfExportQuality.estimatePdfBytes(activeStats, selectedQuality)
            val estText = PdfExportQuality.formatFileSize(estBytes)
            sizeBadge.text = "Est. ~$estText"
            pageSummaryView?.text = PdfExportPageSelection.formatSelectionSummary(
                selectedPageIndices,
                pages.size.coerceAtLeast(1),
            )

            detailLabel.text = selectedQuality.description

            for ((preset, container, labels) in presetViews) {
                val active = preset == selectedQuality
                container.setBackgroundResource(if (active) R.drawable.bg_seg_selected else R.drawable.bg_seg_normal)
                labels.first.setTextColor(if (active) white else black)
                labels.second.setTextColor(if (active) 0xFFDDDDDD.toInt() else muted)
            }

            val canStepDown = selectedQuality.ordinal > 0
            val canStepUp = selectedQuality.ordinal < allPresets.lastIndex
            btnLessSharp.alpha = if (canStepDown) 1.0f else 0.35f
            btnLessSharp.isEnabled = canStepDown
            btnMoreSharp.alpha = if (canStepUp) 1.0f else 0.35f
            btnMoreSharp.isEnabled = canStepUp
            invalidateSheetOnEink(root)
        }
        syncUiCallback = ::syncQualityUi

        fun selectQuality(next: PdfExportQuality) {
            if (next == selectedQuality) return
            selectedQuality = next
            onQualityChanged(next)
            syncQualityUi()
        }

        for ((preset, container, _) in presetViews) {
            container.setOnClickListener { selectQuality(preset) }
        }
        btnLessSharp.setOnClickListener { selectQuality(selectedQuality.stepLessSharp()) }
        btnMoreSharp.setOnClickListener { selectQuality(selectedQuality.stepSharper()) }

        body.addView(qualityCard)

        // Export action rows
        actions.forEachIndexed { index, action ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                val pH = (14 * dp).toInt()
                val pV = (12 * dp).toInt()
                setPadding(pH, pV, pH, pV)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) topMargin = (8 * dp).toInt()
                }
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(activity).apply {
                text = action.title
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            if (!action.subtitle.isNullOrBlank()) {
                textCol.addView(TextView(activity).apply {
                    text = action.subtitle
                    textSize = 11.5f
                    setTextColor(muted)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = (2 * dp).toInt() }
                })
            }
            row.addView(textCol)

            if (!action.badge.isNullOrBlank()) {
                row.addView(TextView(activity).apply {
                    text = action.badge
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (10 * dp).toInt() }
                })
            }

            row.setOnClickListener {
                dialogHolder[0]?.dismiss()
                action.onClick(selectedQuality, selectedPageIndices)
            }
            body.addView(row)
        }

        scroll.addView(body)
        root.addView(
            wrapScrollWithEinkRail(activity, scroll, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        syncQualityUi()
        val dialog = createSheetDialog(activity, root, maxWidthDp = 580)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Visual multi-select Page Preview Picker for PDF Export: displays a 3-column grid of crisp
     * live page thumbnails with quick filters (`All`, `Current`, `★ Bookmarked`, `Range...`, `Clear`)
     * and a live estimated exported PDF file size readout.
     */
    fun buildPdfExportPagePickerDialog(
        activity: Activity,
        pages: List<PageRecord>,
        pageStats: List<PdfExportQuality.PageComplexityStats>,
        quality: PdfExportQuality,
        pdfPath: String?,
        repository: NoteRepository,
        initialSelectedIndices: Set<Int>?,
        currentPageIndex: Int = -1,
        editorWidthPx: Int = 1754,
        editorHeightPx: Int = 2480,
        onApplySelection: (Set<Int>) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)

        val selected = LinkedHashSet<Int>().apply {
            if (initialSelectedIndices.isNullOrEmpty()) {
                for (i in pages.indices) add(i)
            } else {
                for (i in initialSelectedIndices) {
                    if (i in pages.indices) add(i)
                }
            }
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(
            activity = activity,
            title = "Select Pages to Export",
            subtitle = "Tap page previews to include or exclude",
            closeText = "Cancel",
        ) { dialogHolder[0]?.dismiss() }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        // Quick-select pill bar: All | Current | Bookmarked | Range... | Clear
        val quickBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        fun makeQuickPill(label: String): TextView {
            return TextView(activity).apply {
                text = label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                gravity = Gravity.CENTER
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = (6 * dp).toInt() }
            }
        }
        val btnAll = makeQuickPill("All (${pages.size})")
        val btnCurrent = if (currentPageIndex in pages.indices) makeQuickPill("Current (p.${currentPageIndex + 1})") else null
        val bookmarkedIndices = pages.indices.filter { pages[it].isBookmarked }
        val btnBookmarked = if (bookmarkedIndices.isNotEmpty()) makeQuickPill("★ Starred (${bookmarkedIndices.size})") else null
        val btnRange = makeQuickPill("Range...")
        val btnClear = makeQuickPill("Clear")

        quickBar.addView(btnAll)
        btnCurrent?.let { quickBar.addView(it) }
        btnBookmarked?.let { quickBar.addView(it) }
        quickBar.addView(btnRange)
        quickBar.addView(btnClear)
        val quickScroll = android.widget.HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(quickBar)
        }
        root.addView(quickScroll)
        root.addView(buildDivider(activity))

        // Sticky Footer references
        val footerCountTv = TextView(activity).apply {
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        val btnApply = TextView(activity).apply {
            text = "Apply Selection"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((16 * dp).toInt(), (9 * dp).toInt(), (16 * dp).toInt(), (9 * dp).toInt())
        }

        fun updateFooterAndHeader() {
            val activeStats = if (selected.isEmpty()) {
                emptyList()
            } else {
                pageStats.filterIndexed { i, _ -> i in selected }
            }
            val estStr = if (selected.isEmpty()) "0 KB" else PdfExportQuality.formatFileSize(
                PdfExportQuality.estimatePdfBytes(activeStats, quality),
            )
            footerCountTv.text = "${selected.size} of ${pages.size} selected  •  Est. ~$estStr"
            btnApply.isEnabled = selected.isNotEmpty()
            btnApply.alpha = if (selected.isNotEmpty()) 1.0f else 0.35f
            invalidateSheetOnEink(root)
        }

        // 3-Column Live Thumbnail Grid
        val recycler = RecyclerView(activity).apply {
            layoutManager = GridLayoutManager(activity, 3)
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }

        class ThumbVH(
            val card: LinearLayout,
            val thumb: ImageView,
            val checkBadge: TextView,
            val starBadge: TextView,
            val label: TextView,
        ) : RecyclerView.ViewHolder(card)

        val thumbAdapter = object : RecyclerView.Adapter<ThumbVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThumbVH {
                val card = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt())
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        val m = (5 * dp).toInt()
                        setMargins(m, m, m, m)
                    }
                }
                val thumbFrame = FrameLayout(parent.context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (182 * dp).toInt(),
                    )
                    setBackgroundResource(R.drawable.bg_editorial_thumb)
                }
                val img = ImageView(parent.context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                val checkBadge = TextView(parent.context).apply {
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    val sz = (24 * dp).toInt()
                    layoutParams = FrameLayout.LayoutParams(sz, sz, Gravity.TOP or Gravity.END).apply {
                        val m = (5 * dp).toInt()
                        setMargins(m, m, m, m)
                    }
                }
                val starBadge = TextView(parent.context).apply {
                    text = "★"
                    textSize = 11f
                    setTextColor(white)
                    setBackgroundResource(R.drawable.bg_island_active)
                    gravity = Gravity.CENTER
                    val sz = (20 * dp).toInt()
                    layoutParams = FrameLayout.LayoutParams(sz, sz, Gravity.TOP or Gravity.START).apply {
                        val m = (5 * dp).toInt()
                        setMargins(m, m, m, m)
                    }
                    visibility = View.GONE
                }
                thumbFrame.addView(img)
                thumbFrame.addView(checkBadge)
                thumbFrame.addView(starBadge)
                val lbl = TextView(parent.context).apply {
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = (5 * dp).toInt() }
                }
                card.addView(thumbFrame)
                card.addView(lbl)
                return ThumbVH(card, img, checkBadge, starBadge, lbl)
            }

            override fun getItemCount(): Int = pages.size

            override fun onBindViewHolder(holder: ThumbVH, position: Int) {
                val page = pages[position]
                val isChecked = position in selected
                holder.card.setBackgroundResource(
                    if (isChecked) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_tile,
                )
                holder.checkBadge.text = if (isChecked) "✓" else ""
                holder.checkBadge.setTextColor(if (isChecked) white else black)
                holder.checkBadge.setBackgroundResource(
                    if (isChecked) R.drawable.bg_island_active else R.drawable.bg_editorial_pill_btn,
                )
                holder.starBadge.visibility = if (page.isBookmarked) View.VISIBLE else View.GONE
                val titleSuffix = if (page.hasTitle) " • ${page.title}" else ""
                holder.label.text = "${position + 1}$titleSuffix"
                holder.thumb.alpha = if (isChecked) 1.0f else 0.50f

                val key = NotebookThumbnailCache.buildPageKey(page, editorWidthPx, editorHeightPx)
                holder.thumb.tag = key
                val cached = NotebookThumbnailCache.getCached(key)
                if (cached != null) {
                    holder.thumb.setImageBitmap(cached)
                } else {
                    holder.thumb.setImageDrawable(null)
                    NotebookThumbnailCache.loadPageThumbnailAsync(
                        context = activity,
                        repository = repository,
                        pdfPath = pdfPath,
                        page = page,
                        editorWidthPx = editorWidthPx,
                        editorHeightPx = editorHeightPx,
                        isStillNeeded = { holder.thumb.tag == key },
                    ) { readyKey, bmp ->
                        if (holder.thumb.tag == readyKey && bmp != null && !bmp.isRecycled) {
                            holder.thumb.setImageBitmap(bmp)
                            runCatching { EpdController.invalidate(holder.thumb, UpdateMode.DU) }
                        }
                    }
                }

                holder.card.setOnClickListener {
                    if (position in selected) selected.remove(position) else selected.add(position)
                    notifyItemChanged(position)
                    updateFooterAndHeader()
                }
            }
        }
        recycler.adapter = thumbAdapter
        root.addView(recycler)
        root.addView(buildDivider(activity))

        // Sticky Footer
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        }
        footer.addView(footerCountTv)
        footer.addView(btnApply)
        root.addView(footer)

        btnAll.setOnClickListener {
            selected.clear()
            for (i in pages.indices) selected.add(i)
            thumbAdapter.notifyDataSetChanged()
            updateFooterAndHeader()
        }
        btnCurrent?.setOnClickListener {
            selected.clear()
            selected.add(currentPageIndex)
            thumbAdapter.notifyDataSetChanged()
            updateFooterAndHeader()
        }
        btnBookmarked?.setOnClickListener {
            selected.clear()
            selected.addAll(bookmarkedIndices)
            thumbAdapter.notifyDataSetChanged()
            updateFooterAndHeader()
        }
        btnClear.setOnClickListener {
            selected.clear()
            thumbAdapter.notifyDataSetChanged()
            updateFooterAndHeader()
        }
        btnRange.setOnClickListener {
            val rangeDialog = buildInputSheetDialog(
                activity = activity,
                title = "Select Page Range",
                subtitle = "Enter 1-based page numbers or ranges (1..${pages.size})",
                initialText = "",
                hint = "e.g., 1-5, 8, 10-12",
                confirmText = "Select",
            ) { raw ->
                val parsed = PdfExportPageSelection.parsePageRangeInput(raw, pages.size)
                if (parsed.isNotEmpty()) {
                    selected.clear()
                    selected.addAll(parsed)
                    thumbAdapter.notifyDataSetChanged()
                    updateFooterAndHeader()
                }
            }
            FullscreenHelper.showDialogImmersive(rangeDialog)
        }
        btnApply.setOnClickListener {
            if (selected.isNotEmpty()) {
                val sorted = selected.sorted().toCollection(LinkedHashSet())
                dialogHolder[0]?.dismiss()
                onApplySelection(sorted)
            }
        }

        updateFooterAndHeader()
        val dialog = createSheetDialog(activity, root, maxWidthDp = 640, widthFraction = 0.92f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Thread-safe, E-Ink-friendly Paper Editorial Progress Sheet with a crisp monochrome
     * progress bar, bold page counter + percentage readout, and a clean Cancel button.
     */
    class ProgressSheetController internal constructor(
        val dialog: AlertDialog,
        private val rootView: View,
        private val fillView: View,
        private val emptyView: View,
        private val pageLabel: TextView,
        private val percentLabel: TextView,
        private val statusLabel: TextView,
        private val cancelBtn: TextView,
        private val cancelledFlag: java.util.concurrent.atomic.AtomicBoolean,
        private val itemUnit: String = "Page",
    ) {
        private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        @Volatile
        private var lastUiUpdateMs: Long = 0L

        val isCancelled: Boolean
            get() = cancelledFlag.get()

        fun updateProgress(done: Int, total: Int, statusText: String? = null, force: Boolean = false) {
            val safeTotal = total.coerceAtLeast(1)
            val clampedDone = done.coerceIn(0, safeTotal)
            val now = System.currentTimeMillis()
            if (!force && clampedDone > 1 && clampedDone < safeTotal && now - lastUiUpdateMs < 220L) {
                return
            }
            lastUiUpdateMs = now
            val pct = (clampedDone * 100 / safeTotal).coerceIn(0, 100)
            val fillWeight = (clampedDone.toFloat() / safeTotal.toFloat()).coerceIn(0.01f, 1f)
            val emptyWeight = (1f - fillWeight).coerceAtLeast(0f)

            mainHandler.post {
                if (!dialog.isShowing) return@post
                (fillView.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.weight = fillWeight
                    fillView.layoutParams = lp
                }
                (emptyView.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.weight = emptyWeight
                    emptyView.layoutParams = lp
                }
                pageLabel.text = "$itemUnit $clampedDone / $safeTotal"
                percentLabel.text = "$pct%"
                if (!statusText.isNullOrBlank()) {
                    statusLabel.text = statusText
                }
                invalidateSheetOnEink(rootView)
            }
        }

        fun setStatusText(text: String) {
            mainHandler.post {
                if (!dialog.isShowing) return@post
                statusLabel.text = text
                invalidateSheetOnEink(rootView)
            }
        }

        fun dismissSafely() {
            mainHandler.post {
                if (dialog.isShowing) {
                    runCatching { dialog.dismiss() }
                }
            }
        }
    }

    fun buildExportProgressSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String,
        totalPages: Int,
        initialStatus: String = "Rendering & streaming compressed PDF...",
        itemUnit: String = "Page",
        cancelLabel: String = "Cancel Export",
    ): ProgressSheetController {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)
        val cancelledFlag = java.util.concurrent.atomic.AtomicBoolean(false)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
            setPadding((22 * dp).toInt(), (20 * dp).toInt(), (22 * dp).toInt(), (18 * dp).toInt())
        }

        root.addView(TextView(activity).apply {
            text = title
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })

        root.addView(TextView(activity).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(muted)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (3 * dp).toInt() }
        })

        // High-contrast monochrome progress bar track
        val track = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_editorial_card_selected)
            val pad = (2.5f * dp).toInt().coerceAtLeast(2)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (20 * dp).toInt(),
            ).apply { topMargin = (18 * dp).toInt() }
        }
        val fillView = View(activity).apply {
            setBackgroundColor(black)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.01f)
        }
        val emptyView = View(activity).apply {
            setBackgroundColor(white)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.99f)
        }
        track.addView(fillView)
        track.addView(emptyView)
        root.addView(track)

        // Bold Page X / Y + Percentage readout
        val statsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        }
        val safeTotal = totalPages.coerceAtLeast(1)
        val pageLabel = TextView(activity).apply {
            text = "$itemUnit 0 / $safeTotal"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val percentLabel = TextView(activity).apply {
            text = "0%"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        }
        statsRow.addView(pageLabel)
        statsRow.addView(percentLabel)
        root.addView(statsRow)

        val statusLabel = TextView(activity).apply {
            text = initialStatus
            textSize = 12f
            setTextColor(muted)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        root.addView(statusLabel)

        val btnCancel = TextView(activity).apply {
            text = cancelLabel
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (16 * dp).toInt() }
        }
        btnCancel.setOnClickListener {
            cancelledFlag.set(true)
            btnCancel.text = "Cancelling..."
            btnCancel.isEnabled = false
            btnCancel.alpha = 0.5f
            statusLabel.text = "Stopping after current page..."
            invalidateSheetOnEink(root)
        }
        root.addView(btnCancel)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 440, widthFraction = 0.84f).apply {
            setCancelable(false)
            setCanceledOnTouchOutside(false)
        }

        return ProgressSheetController(
            dialog = dialog,
            rootView = root,
            fillView = fillView,
            emptyView = emptyView,
            pageLabel = pageLabel,
            percentLabel = percentLabel,
            statusLabel = statusLabel,
            cancelBtn = btnCancel,
            cancelledFlag = cancelledFlag,
            itemUnit = itemUnit,
        )
    }

    /**
     * Wraps [scrollView] beside a crisp pure-Canvas [EinkScrollRailView] (white track with crisp
     * dark outline + solid black thumb inset cleanly inside) and disables Android's tinted OEM
     * vertical scrollbar so it can never render black-on-black on Boox E-Ink displays.
     */
    fun wrapScrollWithEinkRail(
        activity: Activity,
        scrollView: ScrollView,
        rootToInvalidate: View? = null,
    ): LinearLayout {
        val dp = activity.resources.displayMetrics.density
        scrollView.isVerticalScrollBarEnabled = false
        val rail = EinkScrollRailView(activity).apply {
            visibility = View.GONE
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                scrollView,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                rail,
                LinearLayout.LayoutParams((18 * dp).toInt(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginEnd = (6 * dp).toInt()
                },
            )
        }
        rail.attachTo(scrollView, rootToInvalidate)
        scrollView.setOnScrollChangeListener { _, _, _, _, _ ->
            rail.syncFromScrollView(invalidateEink = true)
        }
        scrollView.viewTreeObserver.addOnGlobalLayoutListener {
            rail.syncFromScrollView(invalidateEink = false)
        }
        scrollView.post { rail.syncFromScrollView(invalidateEink = false) }
        return row
    }

    /**
     * Attaches our high-contrast pure-Canvas [EinkScrollRailView] and tappable bottom scroll hint
     * bar to [scrollView]. Disables Android's OEM-tinted vertical scrollbar so both the vertical
     * white-track/black-thumb rail and the sticky bottom scroll bar stay crisp and readable on E-Ink.
     */
    fun attachEinkScrollIndicator(
        scrollView: ScrollView,
        scrollRail: EinkScrollRailView? = null,
        indicatorContainer: View,
        indicatorLabel: TextView,
        rootToInvalidate: View? = null,
    ): () -> Unit {
        scrollView.isVerticalScrollBarEnabled = false
        scrollRail?.attachTo(scrollView, rootToInvalidate)

        fun updateIndicator(invalidateEink: Boolean) {
            scrollRail?.syncFromScrollView(invalidateEink = invalidateEink)
            val child = scrollView.getChildAt(0)
            if (child == null || scrollView.height <= 0) {
                indicatorContainer.visibility = View.GONE
                return
            }
            val scrollRange = (child.height - scrollView.height).coerceAtLeast(0)
            val canDown = scrollView.canScrollVertically(1)
            val canUp = scrollView.canScrollVertically(-1)
            if (scrollRange <= 4 && !canDown && !canUp) {
                if (indicatorContainer.visibility != View.GONE) {
                    indicatorContainer.visibility = View.GONE
                }
                return
            }
            indicatorContainer.visibility = View.VISIBLE
            val pct = if (scrollRange > 0) {
                ((scrollView.scrollY * 100f) / scrollRange).toInt().coerceIn(0, 100)
            } else {
                0
            }
            val nextText = when {
                canDown && !canUp -> "\u2193  Scroll down for more"
                canDown && canUp -> "\u2193  More below  \u2022  $pct%"
                else -> "\u2191  Back to top  \u2022  100%"
            }
            if (indicatorLabel.text?.toString() != nextText) {
                indicatorLabel.text = nextText
                if (invalidateEink) {
                    invalidateSheetOnEink(indicatorContainer)
                }
            }
        }

        indicatorContainer.setOnClickListener {
            val canDown = scrollView.canScrollVertically(1)
            if (canDown) {
                val jump = (scrollView.height * 0.72f).toInt().coerceAtLeast(120)
                scrollView.scrollBy(0, jump)
            } else {
                scrollView.scrollTo(0, 0)
            }
            updateIndicator(invalidateEink = false)
            invalidateSheetOnEink(rootToInvalidate ?: scrollView)
        }

        scrollView.setOnScrollChangeListener { _, _, _, _, _ ->
            updateIndicator(invalidateEink = true)
        }
        scrollView.viewTreeObserver.addOnGlobalLayoutListener {
            updateIndicator(invalidateEink = false)
        }
        scrollView.post { updateIndicator(invalidateEink = false) }
        return {
            scrollView.post { updateIndicator(invalidateEink = false) }
        }
    }

    fun invalidateSheetOnEink(root: View) {
        root.invalidate()
        runCatching { EpdController.invalidate(root, UpdateMode.DU) }
    }

    /**
     * Paper Editorial Boox E-Ink Center ("App Optimization") setup guide.
     * Shown once on first launch and accessible anytime from Library & Editor Settings.
     */
    fun buildBooxOptimizationGuideDialog(
        activity: Activity,
        isFirstLaunch: Boolean,
        onDismissed: (() -> Unit)? = null,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Sticky Header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((18 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        titleCol.addView(
            TextView(activity).apply {
                text = "Boox Optimization Guide"
                setTextColor(black)
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
            },
        )
        titleCol.addView(
            TextView(activity).apply {
                text = if (isFirstLaunch) {
                    "Recommended one-time Boox E-Ink Center settings"
                } else {
                    "Recommended Boox App Optimization settings"
                }
                setTextColor(muted)
                textSize = 11.5f
                setPadding(0, (2 * dp).toInt(), 0, 0)
            },
        )
        header.addView(titleCol)

        val closeBtn = TextView(activity).apply {
            text = "Close"
            setTextColor(black)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
        }
        header.addView(closeBtn)
        root.addView(header)

        root.addView(
            View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (1 * dp).toInt().coerceAtLeast(1),
                )
                setBackgroundColor(0xFFD8D8D8.toInt())
            },
        )

        // Scrollable Body + High-Contrast E-Ink Scroll Rail
        val scrollRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val scrollView = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt())
        }

        // How to open box
        val howToBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        howToBox.addView(
            TextView(activity).apply {
                text = "HOW TO OPEN ON BOOX"
                setTextColor(muted)
                textSize = 9.5f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
            },
        )
        howToBox.addView(
            TextView(activity).apply {
                text = com.notesalternative.app.model.BooxOptimizationGuide.HOW_TO_OPEN_STEPS
                setTextColor(black)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, (3 * dp).toInt(), 0, 0)
            },
        )
        howToBox.addView(
            TextView(activity).apply {
                text = com.notesalternative.app.model.BooxOptimizationGuide.REFRESH_MODE_TIP
                setTextColor(muted)
                textSize = 11.5f
                setPadding(0, (4 * dp).toInt(), 0, 0)
            },
        )
        body.addView(howToBox)

        // Highlighted Background Unlimited callout (so it's immediately visible without scrolling)
        val bgCallout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * dp
                setColor(white)
                setStroke((2 * dp).toInt().coerceAtLeast(2), black)
            }
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (8 * dp).toInt()
            }
        }
        bgCallout.addView(
            TextView(activity).apply {
                text = com.notesalternative.app.model.BooxOptimizationGuide.BACKGROUND_CALLOUT_TITLE
                setTextColor(black)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
            },
        )
        bgCallout.addView(
            TextView(activity).apply {
                text = com.notesalternative.app.model.BooxOptimizationGuide.BACKGROUND_CALLOUT_BODY
                setTextColor(muted)
                textSize = 11.5f
                setPadding(0, (3 * dp).toInt(), 0, 0)
            },
        )
        body.addView(bgCallout)

        // All 4 Boox Customize Tabs
        for (section in com.notesalternative.app.model.BooxOptimizationGuide.sections) {
            body.addView(
                TextView(activity).apply {
                    text = "${section.tabName.uppercase()} TAB"
                    setTextColor(black)
                    textSize = 10.5f
                    letterSpacing = 0.08f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, (12 * dp).toInt(), 0, (5 * dp).toInt())
                },
            )
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
            }
            section.items.forEachIndexed { idx, item ->
                if (idx > 0) {
                    card.addView(
                        View(activity).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                (1 * dp).toInt().coerceAtLeast(1),
                            )
                            setBackgroundColor(0xFFE4E4E4.toInt())
                        },
                    )
                }
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (7 * dp).toInt(), 0, (7 * dp).toInt())
                }
                val textCol = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = (8 * dp).toInt()
                    }
                }
                textCol.addView(
                    TextView(activity).apply {
                        text = item.label
                        setTextColor(black)
                        textSize = 12.5f
                        setTypeface(null, if (item.critical) Typeface.BOLD else Typeface.NORMAL)
                    },
                )
                if (!item.note.isNullOrBlank()) {
                    textCol.addView(
                        TextView(activity).apply {
                            text = item.note
                            setTextColor(muted)
                            textSize = 10.5f
                            setPadding(0, (2 * dp).toInt(), 0, 0)
                        },
                    )
                }
                row.addView(textCol)

                val badge = TextView(activity).apply {
                    text = item.recommendedValue
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                    if (item.critical) {
                        setBackgroundResource(R.drawable.bg_seg_selected)
                        setTextColor(white)
                    } else {
                        setBackgroundResource(R.drawable.bg_seg_normal)
                        setTextColor(black)
                    }
                }
                row.addView(badge)
                card.addView(row)
            }
            body.addView(card)
        }

        scrollView.addView(body)
        scrollRow.addView(scrollView)

        val scrollRail = EinkScrollRailView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                (18 * dp).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT,
            ).apply {
                marginEnd = (6 * dp).toInt()
            }
            visibility = View.GONE
        }
        scrollRow.addView(scrollRail)
        root.addView(scrollRow)

        // Sticky E-Ink scroll hint bar
        val scrollHintContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_scroll_footer)
            visibility = View.GONE
        }
        scrollHintContainer.addView(
            View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (1 * dp).toInt().coerceAtLeast(1),
                )
                setBackgroundColor(0xFFD4D4D4.toInt())
            },
        )
        val scrollHintLabel = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (30 * dp).toInt(),
            )
            gravity = Gravity.CENTER
            text = "\u2193  Scroll down for more"
            setTextColor(black)
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
        }
        scrollHintContainer.addView(scrollHintLabel)
        root.addView(scrollHintContainer)

        // Sticky Footer CTA
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (14 * dp).toInt())
        }
        val gotItBtn = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (38 * dp).toInt(),
            )
            gravity = Gravity.CENTER
            text = if (isFirstLaunch) "Got It \u2014 Don't Show Again" else "Done"
            setBackgroundResource(R.drawable.bg_island_active)
            setTextColor(white)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        }
        footer.addView(gotItBtn)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 620)
        attachEinkScrollIndicator(
            scrollView = scrollView,
            scrollRail = scrollRail,
            indicatorContainer = scrollHintContainer,
            indicatorLabel = scrollHintLabel,
            rootToInvalidate = root,
        )
        var callbackFired = false
        fun finishDismiss() {
            if (!callbackFired) {
                callbackFired = true
                onDismissed?.invoke()
            }
        }
        dialog.setOnDismissListener { finishDismiss() }
        closeBtn.setOnClickListener {
            finishDismiss()
            dialog.dismiss()
        }
        gotItBtn.setOnClickListener {
            finishDismiss()
            dialog.dismiss()
        }
        return dialog
    }

    /**
     * Builds a crisp monochrome Quick Table configuration sheet with live vector preview,
     * quick presets (including Truth Table & K-Map), Rows/Columns steppers, Header Rule toggle,
     * and Snap-to-Grid toggle for 300 PPI E-Ink.
     */
    fun buildQuickTableSheetDialog(
        activity: Activity,
        initialSpec: QuickTableGenerator.TableSpec,
        gridAvailable: Boolean,
        gridLabel: String? = null,
        onInsert: (QuickTableGenerator.TableSpec) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        var rows = initialSpec.rows.coerceIn(QuickTableGenerator.MIN_ROWS, QuickTableGenerator.MAX_ROWS)
        var cols = initialSpec.cols.coerceIn(QuickTableGenerator.MIN_COLS, QuickTableGenerator.MAX_COLS)
        var headerRow = initialSpec.headerRow
        var snapToGrid = initialSpec.snapToGrid && gridAvailable

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(
            activity = activity,
            title = "Insert Quick Table",
            subtitle = "Crisp vector grid — inserted preselected in Lasso to move or resize",
            closeText = "Cancel",
            onClose = { dialogHolder[0]?.dismiss() },
        )
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (20 * dp).toInt()
            val padV = (14 * dp).toInt()
            setPadding(padH, padV, padH, padV)
        }

        // 1. Live Monochrome Table Preview Canvas
        val previewCanvas = object : View(activity) {
            private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * dp
            }
            private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                style = Paint.Style.STROKE
                strokeWidth = 1.2f * dp
            }
            private val headerFillPaint = Paint().apply {
                color = 0xFFEAEAEA.toInt()
                style = Paint.Style.FILL
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val padX = 22f * dp
                val padY = 14f * dp
                val availW = (width - padX * 2f).coerceAtLeast(40f)
                val availH = (height - padY * 2f).coerceAtLeast(40f)

                val targetAspect = (cols.toFloat() * 1.45f) / rows.toFloat().coerceAtLeast(1f)
                var boxW = availW
                var boxH = boxW / targetAspect
                if (boxH > availH) {
                    boxH = availH
                    boxW = (boxH * targetAspect).coerceAtMost(availW)
                }
                val left = (width - boxW) * 0.5f
                val top = (height - boxH) * 0.5f
                val right = left + boxW
                val bottom = top + boxH
                val cellW = boxW / cols.toFloat()
                val cellH = boxH / rows.toFloat()

                if (headerRow && rows >= 2) {
                    canvas.drawRect(left, top, right, top + cellH, headerFillPaint)
                }

                // Inner vertical lines
                for (c in 1 until cols) {
                    val x = left + c * cellW
                    canvas.drawLine(x, top, x, bottom, linePaint)
                }
                // Inner horizontal lines
                for (r in 1 until rows) {
                    val y = top + r * cellH
                    canvas.drawLine(left, y, right, y, linePaint)
                }
                // Header double-rule accent
                if (headerRow && rows >= 2) {
                    val accentY = top + cellH + (3f * dp).coerceAtMost(cellH * 0.22f)
                    canvas.drawLine(left, accentY, right, accentY, linePaint)
                }
                // Crisp outer border
                canvas.drawRect(left, top, right, bottom, framePaint)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (118 * dp).toInt(),
            )
            setBackgroundResource(R.drawable.bg_editorial_tile)
        }
        body.addView(previewCanvas)

        // 2. Quick Preset Pills Row
        val presetLabel = TextView(activity).apply {
            text = "PRESETS"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * dp).toInt() }
        }
        body.addView(presetLabel)

        val presetsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        val presetViews = mutableListOf<Pair<QuickTableGenerator.TablePreset, TextView>>()

        // Forward declaration holder for UI refresh
        lateinit var syncAll: () -> Unit

        QuickTableGenerator.PRESETS.forEachIndexed { idx, preset ->
            val pill = TextView(activity).apply {
                text = preset.label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding((8 * dp).toInt(), (7 * dp).toInt(), (8 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply {
                    if (idx > 0) marginStart = (6 * dp).toInt()
                }
                setOnClickListener {
                    rows = preset.rows
                    cols = preset.cols
                    headerRow = preset.headerRow
                    syncAll()
                }
            }
            presetViews += preset to pill
            presetsRow.addView(pill)
        }
        body.addView(presetsRow)

        // 3. Rows & Columns Steppers Side-by-Side
        val steppersRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }

        fun buildStepperCard(
            label: String,
            marginStartPx: Int,
            onMinus: () -> Unit,
            onPlus: () -> Unit,
        ): Triple<LinearLayout, TextView, Pair<TextView, TextView>> {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                val p = (12 * dp).toInt()
                setPadding(p, (10 * dp).toInt(), p, (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { this.marginStart = marginStartPx }
            }
            val titleTv = TextView(activity).apply {
                text = label
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.06f
                setTextColor(muted)
                gravity = Gravity.CENTER
            }
            card.addView(titleTv)

            val ctrlRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (8 * dp).toInt() }
            }
            val btnMinus = TextView(activity).apply {
                text = "\u2212"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (36 * dp).toInt())
                setOnClickListener { onMinus() }
            }
            val valueTv = TextView(activity).apply {
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnPlus = TextView(activity).apply {
                text = "+"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (36 * dp).toInt())
                setOnClickListener { onPlus() }
            }
            ctrlRow.addView(btnMinus)
            ctrlRow.addView(valueTv)
            ctrlRow.addView(btnPlus)
            card.addView(ctrlRow)
            return Triple(card, valueTv, btnMinus to btnPlus)
        }

        val (rowsCard, rowsValueTv, rowsBtns) = buildStepperCard(
            label = "ROWS",
            marginStartPx = 0,
            onMinus = {
                if (rows > QuickTableGenerator.MIN_ROWS) {
                    rows--
                    syncAll()
                }
            },
            onPlus = {
                if (rows < QuickTableGenerator.MAX_ROWS) {
                    rows++
                    syncAll()
                }
            },
        )
        val (colsCard, colsValueTv, colsBtns) = buildStepperCard(
            label = "COLUMNS",
            marginStartPx = (10 * dp).toInt(),
            onMinus = {
                if (cols > QuickTableGenerator.MIN_COLS) {
                    cols--
                    syncAll()
                }
            },
            onPlus = {
                if (cols < QuickTableGenerator.MAX_COLS) {
                    cols++
                    syncAll()
                }
            },
        )
        steppersRow.addView(rowsCard)
        steppersRow.addView(colsCard)
        body.addView(steppersRow)

        // 4. Options Row (Header Double-Rule + Snap to Paper Grid)
        val optionsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }

        val btnHeaderToggle = TextView(activity).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                headerRow = !headerRow
                syncAll()
            }
        }
        val btnGridSnapToggle = TextView(activity).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (10 * dp).toInt()
            }
            setOnClickListener {
                if (gridAvailable) {
                    snapToGrid = !snapToGrid
                    syncAll()
                }
            }
        }
        optionsRow.addView(btnHeaderToggle)
        optionsRow.addView(btnGridSnapToggle)
        body.addView(optionsRow)

        // 5. Primary CTA
        val insertBtn = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (44 * dp).toInt(),
            ).apply { topMargin = (14 * dp).toInt() }
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_island_active)
            setTextColor(white)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setOnClickListener {
                val chosen = QuickTableGenerator.TableSpec(
                    rows = rows,
                    cols = cols,
                    headerRow = headerRow,
                    snapToGrid = snapToGrid && gridAvailable,
                ).normalized()
                dialogHolder[0]?.dismiss()
                onInsert(chosen)
            }
        }
        body.addView(insertBtn)
        root.addView(body)

        syncAll = {
            rowsValueTv.text = rows.toString()
            colsValueTv.text = cols.toString()
            rowsBtns.first.alpha = if (rows > QuickTableGenerator.MIN_ROWS) 1f else 0.35f
            rowsBtns.second.alpha = if (rows < QuickTableGenerator.MAX_ROWS) 1f else 0.35f
            colsBtns.first.alpha = if (cols > QuickTableGenerator.MIN_COLS) 1f else 0.35f
            colsBtns.second.alpha = if (cols < QuickTableGenerator.MAX_COLS) 1f else 0.35f

            for ((preset, pill) in presetViews) {
                val active = preset.rows == rows && preset.cols == cols && preset.headerRow == headerRow
                pill.setBackgroundResource(if (active) R.drawable.bg_island_active else R.drawable.bg_editorial_pill_btn)
                pill.setTextColor(if (active) white else black)
            }

            val headerEffective = headerRow && rows >= 2
            btnHeaderToggle.text = if (rows < 2) {
                "Header Rule: N/A"
            } else if (headerEffective) {
                "Header Rule: ON"
            } else {
                "Header Rule: OFF"
            }
            btnHeaderToggle.alpha = if (rows >= 2) 1f else 0.45f
            btnHeaderToggle.setBackgroundResource(
                if (headerEffective) R.drawable.bg_island_active else R.drawable.bg_editorial_pill_btn,
            )
            btnHeaderToggle.setTextColor(if (headerEffective) white else black)

            if (gridAvailable) {
                val tag = gridLabel?.takeIf { it.isNotBlank() } ?: "Grid"
                btnGridSnapToggle.text = if (snapToGrid) "Snap to $tag: ON" else "Snap to $tag: OFF"
                btnGridSnapToggle.alpha = 1f
                btnGridSnapToggle.setBackgroundResource(
                    if (snapToGrid) R.drawable.bg_island_active else R.drawable.bg_editorial_pill_btn,
                )
                btnGridSnapToggle.setTextColor(if (snapToGrid) white else black)
            } else {
                btnGridSnapToggle.text = "Snap to Grid: Blank"
                btnGridSnapToggle.alpha = 0.45f
                btnGridSnapToggle.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                btnGridSnapToggle.setTextColor(muted)
            }

            insertBtn.text = "Insert Table ($rows \u00D7 $cols)"
            previewCanvas.invalidate()
            invalidateSheetOnEink(root)
        }

        syncAll()
        val dialog = createSheetDialog(activity, root, maxWidthDp = 540)
        dialogHolder[0] = dialog
        return dialog
    }
}
