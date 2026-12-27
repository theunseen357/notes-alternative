package com.notesalternative.app.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.notesalternative.app.R
import com.notesalternative.app.net.LocalQrPdfServer
import com.notesalternative.app.net.QrCodeBitmapGenerator
import java.io.Closeable
import java.io.File

/**
 * Displays a crisp monochrome Paper Editorial QR Share Sheet backed by an ephemeral
 * local Wi-Fi HTTP server that exists ONLY while the dialog is open.
 */
object QrShareSheetHelper {

    data class ActiveQrSession(
        val dialog: AlertDialog,
        val server: LocalQrPdfServer?,
    ) : Closeable {
        override fun close() {
            runCatching { server?.close() }
            if (dialog.isShowing) {
                runCatching { dialog.dismiss() }
            }
        }
    }

    fun buildQrPdfShareSession(
        activity: Activity,
        pdfFile: File,
        notebookTitle: String,
        savedLocationNote: String? = null,
        deleteTempFileOnDismiss: Boolean = false,
        onFallbackSystemShare: () -> Unit,
    ): ActiveQrSession {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)
        val mainHandler = Handler(Looper.getMainLooper())

        val safePdfName = LocalQrPdfServer.sanitizePdfName(notebookTitle)
        var statusViewRef: TextView? = null
        var qrBitmap: Bitmap? = null

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Sticky Header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        titleCol.addView(TextView(activity).apply {
            text = "Share PDF via QR"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        titleCol.addView(TextView(activity).apply {
            val sizeText = com.notesalternative.app.model.PdfExportQuality.formatFileSize(pdfFile.length())
            text = "$safePdfName  •  $sizeText"
            textSize = 12f
            setTextColor(muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        })
        header.addView(titleCol)

        val btnClose = TextView(activity).apply {
            text = "Close"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((18 * dp).toInt(), (9 * dp).toInt(), (18 * dp).toInt(), (9 * dp).toInt())
        }
        header.addView(btnClose)
        root.addView(header)

        root.addView(View(activity).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt().coerceAtLeast(1),
            )
        })

        // Scrollable Body
        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt())
        }

        val server = LocalQrPdfServer(pdfFile, safePdfName) { count ->
            mainHandler.post {
                statusViewRef?.let { tv ->
                    tv.text = if (count == 1) "Downloaded ✓ (1)" else "Downloaded ✓ ($count)"
                    tv.setBackgroundResource(R.drawable.bg_island_active)
                    tv.setTextColor(white)
                    EditorialSheetHelper.invalidateSheetOnEink(root)
                }
            }
        }

        val urlResult = runCatching { server.start() }
        val startedUrl = urlResult.getOrNull()

        if (startedUrl != null) {
            val qrSizePx = (240 * dp).toInt().coerceIn(320, 620)
            qrBitmap = runCatching { QrCodeBitmapGenerator.generate(startedUrl, qrSizePx) }.getOrNull()

            val qrFrame = LinearLayout(activity).apply {
                setBackgroundResource(R.drawable.bg_editorial_card_selected)
                val pad = (10 * dp).toInt()
                setPadding(pad, pad, pad, pad)
                gravity = Gravity.CENTER
            }
            val qrImage = ImageView(activity).apply {
                layoutParams = LinearLayout.LayoutParams((220 * dp).toInt(), (220 * dp).toInt())
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(qrBitmap)
                contentDescription = "QR code to download PDF"
            }
            qrFrame.addView(qrImage)
            body.addView(qrFrame)

            val statusPill = TextView(activity).apply {
                text = "Local Server Active  •  Waiting for scan..."
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                setBackgroundResource(R.drawable.bg_editorial_tile)
                gravity = Gravity.CENTER
                setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (14 * dp).toInt() }
            }
            statusViewRef = statusPill
            body.addView(statusPill)

            body.addView(TextView(activity).apply {
                text = startedUrl
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(muted)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (10 * dp).toInt() }
            })

            body.addView(TextView(activity).apply {
                text = "100% private local Wi-Fi transfer — zero cloud upload.\nConnect your phone to the same Wi-Fi (or use Phone Hotspot if campus Wi-Fi blocks local devices). Server stops automatically when closed."
                textSize = 11.5f
                setTextColor(muted)
                gravity = Gravity.CENTER
                setLineSpacing(3 * dp, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (10 * dp).toInt() }
            })
        } else {
            runCatching { server.close() }
            body.addView(TextView(activity).apply {
                text = "No Active Wi-Fi or Hotspot"
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                gravity = Gravity.CENTER
            })
            body.addView(TextView(activity).apply {
                text = "Connect your Boox to Wi-Fi or your phone's Hotspot to share this PDF via a private local QR code, or use Android System Share / Quick Share below."
                textSize = 13f
                setTextColor(muted)
                gravity = Gravity.CENTER
                setLineSpacing(4 * dp, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (10 * dp).toInt() }
            })
        }

        if (!savedLocationNote.isNullOrBlank()) {
            body.addView(TextView(activity).apply {
                text = "Saved locally: $savedLocationNote"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                setBackgroundResource(R.drawable.bg_editorial_tile)
                gravity = Gravity.CENTER
                setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (12 * dp).toInt() }
            })
        }

        val btnFallback = TextView(activity).apply {
            text = "Share via Quick Share / Apps"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }
        body.addView(btnFallback)

        scroll.addView(body)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        var keepTempForSystemShare = false
        val dialog = EditorialSheetHelper.createSheetDialog(activity, root, maxWidthDp = 460, widthFraction = 0.86f)
        btnClose.setOnClickListener { dialog.dismiss() }
        btnFallback.setOnClickListener {
            keepTempForSystemShare = true
            dialog.dismiss()
            onFallbackSystemShare()
        }
        val activeServer = if (startedUrl != null) server else null
        dialog.setOnDismissListener {
            runCatching { activeServer?.close() }
            qrBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            qrBitmap = null
            if (deleteTempFileOnDismiss && !keepTempForSystemShare) {
                runCatching { pdfFile.delete() }
            }
        }
        return ActiveQrSession(dialog, activeServer)
    }
}
