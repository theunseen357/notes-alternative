package com.notesalternative.app.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.notesalternative.app.model.PagePreviewGeometry

/**
 * Synchronous ISO A4 (`1 : 1.4139`) aspect-ratio [FrameLayout] for Library notebook cover cards.
 * Measures exact A4 height directly inside [onMeasure] so 100% of Page 1 displays cleanly without
 * cropping or post-layout E-Ink flicker across all grid densities and UI scale modes.
 */
class A4AspectFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthPx = MeasureSpec.getSize(widthMeasureSpec)
        if (widthPx > 0) {
            val heightPx = PagePreviewGeometry.computeA4HeightPx(widthPx)
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY),
            )
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}

/**
 * Matching ISO A4 (`1 : 1.4139`) aspect-ratio [LinearLayout] for Library folder cards so folders
 * align pixel-for-pixel in height with neighboring A4 notebook covers on every grid row.
 */
class A4AspectLinearLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthPx = MeasureSpec.getSize(widthMeasureSpec)
        if (widthPx > 0) {
            val heightPx = PagePreviewGeometry.computeA4HeightPx(widthPx)
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY),
            )
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}
