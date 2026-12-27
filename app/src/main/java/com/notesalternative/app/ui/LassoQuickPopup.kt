package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.notesalternative.app.R

/**
 * Compact E-Ink DU popover displayed beside the Side Rail when tapping the already-active Lasso
 * button, offering:
 *  - Mode switcher: Freehand Loop | Box Rectangle | Push Space (vertical insert/collapse space)
 *  - One-tap Select All on Page, Select Ink Only, Select Images Only
 *  - Quick Paste Clipboard (when clipboard has content)
 *  - Exit Lasso
 */
class LassoQuickPopup(
    context: Context,
    private val activeMode: LassoOverlayView.LassoInputMode,
    private val strokeCount: Int,
    private val unlockedImageCount: Int,
    private val hasClipboard: Boolean,
    private val onModeSelected: (LassoOverlayView.LassoInputMode) -> Unit,
    private val onSelectAll: () -> Unit,
    private val onSelectInkOnly: () -> Unit,
    private val onSelectImagesOnly: () -> Unit,
    private val onPasteClipboard: () -> Unit,
    private val onExitLasso: () -> Unit,
) : BasePopup(context) {

    init {
        val dp = context.resources.displayMetrics.density
        val black = ContextCompat.getColor(context, R.color.black)
        val white = ContextCompat.getColor(context, R.color.white)
        val muted = ContextCompat.getColor(context, R.color.eink_muted)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * dp).toInt()
            setPadding(pad, (10 * dp).toInt(), pad, pad)
        }

        // Compact header + live page item count
        val header = TextView(context).apply {
            text = "LASSO MODE"
            textSize = 10f
            letterSpacing = 0.08f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
        }
        val countParts = mutableListOf<String>()
        if (strokeCount > 0) countParts += "$strokeCount ${if (strokeCount == 1) "stroke" else "strokes"}"
        if (unlockedImageCount > 0) countParts += "$unlockedImageCount ${if (unlockedImageCount == 1) "image" else "images"}"
        val summaryView = TextView(context).apply {
            text = if (countParts.isEmpty()) "Page is empty" else countParts.joinToString("  •  ")
            textSize = 10.5f
            setTextColor(muted)
            setPadding(0, (1 * dp).toInt(), 0, (7 * dp).toInt())
        }
        root.addView(header)
        root.addView(summaryView)

        // 3-way segmented selector: Freehand | Box | Push Space
        val segRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = (8 * dp).toInt()
            }
        }
        fun addModeSeg(label: String, mode: LassoOverlayView.LassoInputMode, marginEndDp: Int) {
            val selected = activeMode == mode
            val tv = TextView(context).apply {
                text = label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt())
                setBackgroundResource(if (selected) R.drawable.bg_seg_selected else R.drawable.bg_seg_normal)
                setTextColor(if (selected) white else black)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply {
                    marginEnd = (marginEndDp * dp).toInt()
                }
                setOnClickListener {
                    dismiss()
                    onModeSelected(mode)
                }
            }
            segRow.addView(tv)
        }
        addModeSeg("Freehand", LassoOverlayView.LassoInputMode.FREEHAND, 5)
        addModeSeg("Box", LassoOverlayView.LassoInputMode.RECTANGLE, 5)
        addModeSeg("Space", LassoOverlayView.LassoInputMode.PUSH_SPACE, 0)
        root.addView(segRow)

        fun addButton(
            label: String,
            subtitle: String? = null,
            primary: Boolean = false,
            enabled: Boolean = true,
            onClick: () -> Unit,
        ) {
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((11 * dp).toInt(), (8 * dp).toInt(), (11 * dp).toInt(), (8 * dp).toInt())
                setBackgroundResource(
                    when {
                        primary && enabled -> R.drawable.bg_island_active
                        else -> R.drawable.bg_editorial_tile
                    },
                )
                alpha = if (enabled) 1f else 0.45f
                isEnabled = enabled
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = (6 * dp).toInt()
                }
                if (enabled) {
                    setOnClickListener {
                        dismiss()
                        onClick()
                    }
                }
            }
            val titleTv = TextView(context).apply {
                text = label
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    when {
                        !enabled -> muted
                        primary -> white
                        else -> black
                    },
                )
            }
            container.addView(titleTv)
            if (!subtitle.isNullOrBlank()) {
                val subTv = TextView(context).apply {
                    text = subtitle
                    textSize = 10f
                    setTextColor(if (primary && enabled) 0xFFE0E0E0.toInt() else muted)
                    setPadding(0, (1 * dp).toInt(), 0, 0)
                }
                container.addView(subTv)
            }
            root.addView(container)
        }

        val hasAnything = strokeCount > 0 || unlockedImageCount > 0
        addButton("Select All on Page", primary = true, enabled = hasAnything) {
            onSelectAll()
        }
        addButton(
            label = "Insert / Push Space",
            subtitle = "Drag vertically to shift content below",
            enabled = hasAnything,
        ) {
            onModeSelected(LassoOverlayView.LassoInputMode.PUSH_SPACE)
        }
        if (strokeCount > 0 && unlockedImageCount > 0) {
            addButton("Select Ink Only") {
                onSelectInkOnly()
            }
            addButton("Select Images Only") {
                onSelectImagesOnly()
            }
        }
        if (hasClipboard) {
            addButton("Paste Clipboard") {
                onPasteClipboard()
            }
        }

        val divider = View(context).apply {
            setBackgroundColor(0xFFD8D8D8.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt().coerceAtLeast(1),
            ).apply {
                topMargin = (2 * dp).toInt()
                bottomMargin = (6 * dp).toInt()
            }
        }
        root.addView(divider)

        val exitBtn = TextView(context).apply {
            text = "Exit Lasso"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            setPadding((10 * dp).toInt(), (7 * dp).toInt(), (10 * dp).toInt(), (7 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener {
                dismiss()
                onExitLasso()
            }
        }
        root.addView(exitBtn)

        contentView = root
        width = (232 * dp).toInt()
        height = WindowManager.LayoutParams.WRAP_CONTENT
        isFocusable = false
        isOutsideTouchable = true
        val bg = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke((1.5f * dp).toInt().coerceAtLeast(2), Color.BLACK)
            cornerRadius = 10f * dp
        }
        setBackgroundDrawable(bg)
    }
}
