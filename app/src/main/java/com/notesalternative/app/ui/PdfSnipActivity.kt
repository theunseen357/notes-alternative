package com.notesalternative.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.notesalternative.app.R
import com.notesalternative.app.data.AppUiPrefs
import com.notesalternative.app.data.NoteRepository
import com.notesalternative.app.data.PdfPageRenderer
import com.notesalternative.app.data.SnipClipboard
import com.notesalternative.app.databinding.ActivityPdfSnipBinding
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fullscreen high-resolution Snip & Crop tool supporting:
 *  1) PDF Snip mode (EXTRA_PDF_PATH): browse PDF pages & crop at 300 PPI directly from PdfRenderer.
 *  2) Notebook Page Snip / Image Crop mode (EXTRA_IMAGE_PATH): crop any region from a rendered
 *     notebook page (ink + images + template) OR crop an existing PageImage selected with Lasso!
 */
class PdfSnipActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPdfSnipBinding
    private lateinit var repository: NoteRepository

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var pdfPath: String? = null
    private var sourceImagePath: String? = null
    private var pageCount: Int = 1
    private var currentPage: Int = 0
    private var isCropping: Boolean = false
    private var loadedImageBitmap: Bitmap? = null

    private val isImageCropMode: Boolean
        get() = !sourceImagePath.isNullOrBlank()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppUiPrefs.wrapContextForUiScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPdfSnipBinding.inflate(layoutInflater)
        setContentView(binding.root)
        FullscreenHelper.applyFullscreen(this)
        runCatching { EpdController.clearTransientUpdate(false) }

        repository = NoteRepository.getInstance(this)
        pdfPath = intent.getStringExtra(EXTRA_PDF_PATH)
        sourceImagePath = intent.getStringExtra(EXTRA_IMAGE_PATH)
        currentPage = intent.getIntExtra(EXTRA_PDF_PAGE_INDEX, 0).coerceAtLeast(0)

        intent.getStringExtra(EXTRA_CONFIRM_LABEL)?.takeIf { it.isNotBlank() }?.let {
            binding.btnSnipConfirm.text = it
        }
        intent.getStringExtra(EXTRA_HINT_TEXT)?.takeIf { it.isNotBlank() }?.let {
            binding.txtSnipHint.text = it
        }

        if (isImageCropMode) {
            val file = File(sourceImagePath!!)
            if (!file.exists()) {
                Toast.makeText(this, "Source image not found", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            binding.btnSnipPrev.visibility = View.GONE
            binding.txtSnipPage.visibility = View.GONE
            binding.btnSnipNext.visibility = View.GONE
        } else {
            val p = pdfPath
            if (p.isNullOrBlank() || !File(p).exists()) {
                Toast.makeText(this, "PDF file not found", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            pageCount = PdfPageRenderer.getPageCount(p).coerceAtLeast(1)
            currentPage = currentPage.coerceIn(0, pageCount - 1)
        }

        binding.btnSnipCancel.setOnClickListener { finish() }
        binding.btnSnipPrev.setOnClickListener {
            if (currentPage > 0) {
                currentPage--
                renderCurrentSource()
            }
        }
        binding.btnSnipNext.setOnClickListener {
            if (currentPage < pageCount - 1) {
                currentPage++
                renderCurrentSource()
            }
        }
        binding.btnSnipConfirm.setOnClickListener { performCropAndReturn() }
        binding.cropOverlay.onCropChanged = { hasBox ->
            binding.btnSnipConfirm.alpha = if (hasBox) 1f else 0.4f
            binding.btnSnipConfirm.isEnabled = hasBox
        }

        binding.snipStage.post { renderCurrentSource() }
    }

    override fun onResume() {
        super.onResume()
        FullscreenHelper.applyFullscreen(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) FullscreenHelper.applyFullscreen(this)
    }

    override fun onDestroy() {
        loadedImageBitmap?.let { if (!it.isRecycled) it.recycle() }
        loadedImageBitmap = null
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun renderCurrentSource() {
        val w = binding.snipStage.width
        val h = binding.snipStage.height
        if (w <= 0 || h <= 0) return

        if (isImageCropMode) {
            val path = sourceImagePath ?: return
            ioExecutor.execute {
                val bmp = BitmapFactory.decodeFile(path)
                mainHandler.post {
                    if (isFinishing || isDestroyed || bmp == null) return@post
                    loadedImageBitmap?.let { if (!it.isRecycled) it.recycle() }
                    loadedImageBitmap = bmp
                    binding.imgPdfPage.setImageBitmap(bmp)
                    val scale = min(w.toFloat() / bmp.width.toFloat(), h.toFloat() / bmp.height.toFloat())
                    val drawW = bmp.width * scale
                    val drawH = bmp.height * scale
                    val dx = (w - drawW) / 2f
                    val dy = (h - drawH) / 2f
                    binding.cropOverlay.setPdfContentBounds(RectF(dx, dy, dx + drawW, dy + drawH))
                    runCatching {
                        EpdController.clearTransientUpdate(false)
                        EpdController.invalidate(binding.root, UpdateMode.GC)
                    }
                }
            }
            return
        }

        val p = pdfPath ?: return
        binding.txtSnipPage.text = "${currentPage + 1} / $pageCount"
        val black = ContextCompat.getColor(this, R.color.black)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        binding.btnSnipPrev.isEnabled = currentPage > 0
        binding.btnSnipPrev.setColorFilter(if (currentPage > 0) black else muted)
        binding.btnSnipNext.isEnabled = currentPage < pageCount - 1
        binding.btnSnipNext.setColorFilter(if (currentPage < pageCount - 1) black else muted)

        val pageIdx = currentPage
        ioExecutor.execute {
            val bmp = PdfPageRenderer.renderPageFit(p, pageIdx, w, h)
            val bounds = PdfPageRenderer.computePageFitRect(p, pageIdx, w, h)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (bmp != null && !bmp.isRecycled) {
                    binding.imgPdfPage.setImageBitmap(bmp)
                    binding.cropOverlay.setPdfContentBounds(bounds)
                    runCatching { EpdController.invalidate(binding.root, UpdateMode.GU) }
                }
            }
        }
    }

    private fun performCropAndReturn() {
        if (isCropping) return
        val norm = binding.cropOverlay.getNormalizedCropRect()
        if (norm == null) {
            Toast.makeText(this, "Drag a box over the area to crop", Toast.LENGTH_SHORT).show()
            return
        }
        isCropping = true
        binding.btnSnipConfirm.isEnabled = false
        binding.btnSnipConfirm.text = "Cropping..."

        val destFile = File(repository.imageStorageDir, "snip_${UUID.randomUUID()}.png")
        val saveToClipboard = intent.getBooleanExtra(EXTRA_SAVE_TO_CLIPBOARD, true)

        if (isImageCropMode) {
            val srcPath = sourceImagePath ?: return
            ioExecutor.execute {
                val dims = cropBitmapFile(srcPath, norm, destFile)
                mainHandler.post { finishWithCropResult(destFile, dims, saveToClipboard) }
            }
        } else {
            val p = pdfPath ?: return
            val pageIdx = currentPage
            ioExecutor.execute {
                val dims = PdfPageRenderer.renderSnipToFile(
                    pdfPath = p,
                    pageIndex = pageIdx,
                    normLeft = norm.left,
                    normTop = norm.top,
                    normRight = norm.right,
                    normBottom = norm.bottom,
                    destFile = destFile,
                )
                mainHandler.post { finishWithCropResult(destFile, dims, saveToClipboard) }
            }
        }
    }

    private fun cropBitmapFile(srcPath: String, norm: RectF, destFile: File): Pair<Int, Int>? {
        val full = BitmapFactory.decodeFile(srcPath) ?: return null
        try {
            val x = (norm.left * full.width).roundToInt().coerceIn(0, full.width - 1)
            val y = (norm.top * full.height).roundToInt().coerceIn(0, full.height - 1)
            val cw = ((norm.right - norm.left) * full.width).roundToInt().coerceIn(1, full.width - x)
            val ch = ((norm.bottom - norm.top) * full.height).roundToInt().coerceIn(1, full.height - y)
            val cropped = Bitmap.createBitmap(full, x, y, cw, ch)
            try {
                FileOutputStream(destFile).use { fos ->
                    cropped.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                return cw to ch
            } finally {
                if (cropped !== full) cropped.recycle()
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            return null
        } finally {
            full.recycle()
        }
    }

    private fun finishWithCropResult(destFile: File, dims: Pair<Int, Int>?, saveToClipboard: Boolean) {
        if (dims != null) {
            if (saveToClipboard) {
                SnipClipboard.setSnip(destFile.absolutePath)
            }
            val data = Intent()
                .putExtra(RESULT_SNIP_PATH, destFile.absolutePath)
                .putExtra(RESULT_SNIP_WIDTH, dims.first)
                .putExtra(RESULT_SNIP_HEIGHT, dims.second)
                .putExtra(RESULT_TARGET_IMAGE_ID, intent.getStringExtra(EXTRA_TARGET_IMAGE_ID))
            setResult(Activity.RESULT_OK, data)
            finish()
        } else {
            isCropping = false
            binding.btnSnipConfirm.isEnabled = true
            binding.btnSnipConfirm.text = intent.getStringExtra(EXTRA_CONFIRM_LABEL) ?: "Snip & Insert"
            Toast.makeText(this, "Failed to crop region", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_PDF_PATH = "extra_pdf_path"
        const val EXTRA_PDF_PAGE_INDEX = "extra_pdf_page_index"
        const val EXTRA_IMAGE_PATH = "extra_image_path"
        const val EXTRA_TARGET_IMAGE_ID = "extra_target_image_id"
        const val EXTRA_CONFIRM_LABEL = "extra_confirm_label"
        const val EXTRA_HINT_TEXT = "extra_hint_text"
        const val EXTRA_SAVE_TO_CLIPBOARD = "extra_save_to_clipboard"

        const val RESULT_SNIP_PATH = "result_snip_path"
        const val RESULT_SNIP_WIDTH = "result_snip_width"
        const val RESULT_SNIP_HEIGHT = "result_snip_height"
        const val RESULT_TARGET_IMAGE_ID = "result_target_image_id"
    }
}
