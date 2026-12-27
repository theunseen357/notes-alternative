package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.notesalternative.app.data.CustomTemplateStore
import com.notesalternative.app.data.NotebookThumbnailCache
import com.notesalternative.app.model.PageTemplate

/**
 * Lightweight monochrome View that renders a crisp miniature paper template preview
 * (built-in templates OR imported Custom User Templates) inside Paper Editorial sheets.
 */
class TemplatePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var template: PageTemplate = PageTemplate.BLANK
        set(value) {
            if (field != value || customTemplateId != null) {
                field = value
                customTemplateId = null
                invalidate()
            }
        }

    var customTemplateId: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cid = customTemplateId
        if (!cid.isNullOrBlank() && CustomTemplateStore.drawMiniPreview(context, canvas, width, height, cid)) {
            return
        }
        NotebookThumbnailCache.drawMiniTemplate(canvas, width, height, template)
    }
}
