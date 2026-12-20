package com.inkcraft.onyx.ui

import android.app.Activity
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.inkcraft.onyx.R
import com.inkcraft.onyx.databinding.ItemTemplateOptionBinding
import com.inkcraft.onyx.model.PageTemplate
import com.inkcraft.onyx.model.PdfExportQuality
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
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
        val onClick: (PdfExportQuality) -> Unit,
    )

    fun createSheetDialog(
        activity: Activity,
        contentView: View,
        maxWidthDp: Int = 620,
        widthFraction: Float = 0.90f,
        maxHeightFraction: Float = 0.88f,
    ): AlertDialog {
        val dialog = AlertDialog.Builder(activity)
            .setView(contentView)
            .create()
        dialog.setOnShowListener {
            dialog.window?.let { win ->
                win.setBackgroundDrawableResource(android.R.color.transparent)
                val dm = activity.resources.displayMetrics
                val maxW = (maxWidthDp * dm.density).toInt()
                val desiredW = min((dm.widthPixels * widthFraction).toInt(), maxW)
                val maxH = (dm.heightPixels * maxHeightFraction).toInt()

                contentView.measure(
                    View.MeasureSpec.makeMeasureSpec(desiredW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                val desiredH = if (contentView.measuredHeight > maxH) {
                    maxH
                } else {
                    WindowManager.LayoutParams.WRAP_CONTENT
                }
                win.setLayout(desiredW, desiredH)
                runCatching { EpdController.invalidate(win.decorView, UpdateMode.DU) }
            }
        }
        return dialog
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

    /**
     * Builds a Paper Editorial Confirmation Sheet (replaces unstyled confirmation AlertDialogs).
     */
    fun buildConfirmSheetDialog(
        activity: Activity,
        title: String,
        message: String,
        confirmText: String = "Confirm",
        cancelText: String = "Cancel",
        onConfirm: () -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, null, null) {}
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (18 * dp).toInt())
        }
        val msgView = TextView(activity).apply {
            text = message
            textSize = 14f
            setTextColor(black)
            setLineSpacing(4 * dp, 1f)
        }
        body.addView(msgView)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (18 * dp).toInt() }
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
        btnRow.addView(btnCancel)
        btnRow.addView(btnOk)
        body.addView(btnRow)
        root.addView(body)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 460, widthFraction = 0.84f)
        dialogHolder[0] = dialog
        return dialog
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

    fun styleTogglePill(view: TextView, enabled: Boolean) {
        val ctx = view.context
        view.text = if (enabled) "ON" else "OFF"
        view.setBackgroundResource(if (enabled) R.drawable.bg_seg_selected else R.drawable.bg_seg_normal)
        view.setTextColor(ContextCompat.getColor(ctx, if (enabled) R.color.white else R.color.black))
    }

    /**
     * Populates a horizontal container with miniature monochrome paper preview cards for every [PageTemplate].
     */
    fun populateTemplatePicker(
        inflater: LayoutInflater,
        container: LinearLayout,
        initialSelection: PageTemplate,
        onSelected: (PageTemplate) -> Unit,
    ) {
        container.removeAllViews()
        val templates = PageTemplate.values()
        var current = initialSelection
        val bindings = mutableListOf<Pair<PageTemplate, ItemTemplateOptionBinding>>()

        fun syncSelection() {
            val ctx = container.context
            val black = ContextCompat.getColor(ctx, R.color.black)
            val muted = ContextCompat.getColor(ctx, R.color.eink_muted)
            val padPx = (3 * ctx.resources.displayMetrics.density).toInt()
            for ((tpl, b) in bindings) {
                val active = tpl == current
                b.tplCardFrame.setBackgroundResource(
                    if (active) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_thumb,
                )
                b.tplCardFrame.setPadding(padPx, padPx, padPx, padPx)
                b.tplLabel.setTextColor(if (active) black else muted)
                b.tplLabel.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        for (tpl in templates) {
            val itemBinding = ItemTemplateOptionBinding.inflate(inflater, container, false)
            itemBinding.tplPreview.template = tpl
            itemBinding.tplLabel.text = tpl.label
            itemBinding.root.setOnClickListener {
                current = tpl
                syncSelection()
                onSelected(tpl)
            }
            bindings += tpl to itemBinding
            container.addView(itemBinding.root)
        }
        syncSelection()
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
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        var selectedQuality = initialQuality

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
            val estBytes = PdfExportQuality.estimatePdfBytes(pageStats, selectedQuality)
            val estText = PdfExportQuality.formatFileSize(estBytes)
            sizeBadge.text = "Est. ~$estText"

            val (rw, rh) = PdfExportQuality.computeRenderDimensions(1754, 2480, selectedQuality)
            detailLabel.text = "${selectedQuality.description}  •  ${rw}×${rh} px"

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
                action.onClick(selectedQuality)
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
                pageLabel.text = "Page $clampedDone / $safeTotal"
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
            text = "Page 0 / $safeTotal"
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
            text = "Cancel Export"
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
    ) {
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
    }

    fun invalidateSheetOnEink(root: View) {
        root.invalidate()
        runCatching { EpdController.invalidate(root, UpdateMode.DU) }
    }
}
