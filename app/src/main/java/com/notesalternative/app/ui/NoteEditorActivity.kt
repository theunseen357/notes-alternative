package com.notesalternative.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.NonNull
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.notesalternative.app.R
import com.notesalternative.app.data.AppUiPrefs
import com.notesalternative.app.data.CustomTemplateStore
import com.notesalternative.app.data.LassoClipboard
import com.notesalternative.app.data.NoteExporter
import com.notesalternative.app.data.NoteRepository
import com.notesalternative.app.data.NotebookHistoryStore
import com.notesalternative.app.data.NotebookThumbnailCache
import com.notesalternative.app.data.OpenNotebooksManager
import com.notesalternative.app.data.SnipClipboard
import com.notesalternative.app.data.StorageSettings
import com.notesalternative.app.databinding.ActivityNoteEditorBinding
import com.notesalternative.app.databinding.DialogEditorSettingsBinding
import com.notesalternative.app.databinding.DialogNewNotebookBinding
import com.notesalternative.app.databinding.DialogStorageSettingsBinding
import com.notesalternative.app.databinding.ItemSidebarEntryBinding
import com.notesalternative.app.databinding.ItemTopBarPenSlotBinding
import com.notesalternative.app.model.A4RailGeometry
import com.notesalternative.app.model.AutoShapeRecognizer
import com.notesalternative.app.model.ContinuousPageMapper
import com.notesalternative.app.model.EditorSettingsTab
import com.notesalternative.app.model.FolderRecord
import com.notesalternative.app.model.NotebookRecord
import com.notesalternative.app.model.NotebookScrollMode
import com.notesalternative.app.model.PageImage
import com.notesalternative.app.model.PageJumpHistory
import com.notesalternative.app.model.PagePreviewGeometry
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.QuickTableGenerator
import com.notesalternative.app.model.SettingsTabNavigation
import com.notesalternative.app.model.StorageSettingsTab
import com.notesalternative.app.model.PdfExportQuality
import com.notesalternative.app.model.PenSlot
import com.notesalternative.app.model.ScribbleToEraseDetector
import com.notesalternative.app.model.SideButtonAction
import com.notesalternative.app.model.SideButtonDoubleClickDetector
import com.notesalternative.app.model.SplitScreenGeometry
import com.notesalternative.app.model.StudyTape
import com.notesalternative.app.model.StudyTapeRenderer
import com.notesalternative.app.model.ToolbarConfig
import com.notesalternative.app.model.ViewportState
import com.notesalternative.app.pen.PenBundle
import com.notesalternative.app.pen.PenManager
import com.notesalternative.app.pen.action.CommonPenAction
import com.notesalternative.app.pen.action.RefreshScreenAction
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.data.ShapeType
import com.notesalternative.app.pen.erase.EraseLifecycleCallbacks
import com.notesalternative.app.pen.erase.input.DrawEraseInputHandler
import com.notesalternative.app.pen.erase.util.EraserTrackHelper
import com.notesalternative.app.pen.event.ActivityFocusChangedEvent
import com.notesalternative.app.pen.event.ApplyFastModeEvent
import com.notesalternative.app.pen.event.DemoFloatMenuStateChangeEvent
import com.notesalternative.app.pen.event.FloatButtonChangedEvent
import com.notesalternative.app.pen.event.FloatButtonMenuStateChangedEvent
import com.notesalternative.app.pen.event.NotificationPanelChangeEvent
import com.notesalternative.app.pen.event.PenEvent
import com.notesalternative.app.pen.event.PopupWindowChangeEvent
import com.notesalternative.app.pen.event.StatusBarChangeEvent
import com.notesalternative.app.pen.receiver.GlobalDeviceReceiver
import com.notesalternative.app.pen.request.AddShapeRequest
import com.notesalternative.app.pen.request.AttachNoteViewRequest
import com.notesalternative.app.pen.request.PauseRawDrawingRenderRequest
import com.notesalternative.app.pen.request.PauseRawInputRenderRequest
import com.notesalternative.app.pen.request.ResumeRawDrawingRequest
import com.notesalternative.app.pen.util.ShapeUtils
import com.notesalternative.app.pen.util.TouchUtils
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import com.onyx.android.sdk.pen.RawInputCallback
import com.onyx.android.sdk.pen.data.TouchPointList
import com.onyx.android.sdk.rx.RxCallback
import com.onyx.android.sdk.rx.RxFilter
import com.onyx.android.sdk.rx.RxManager
import com.onyx.android.sdk.utils.BroadcastHelper
import com.onyx.android.sdk.utils.EventBusUtils
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Unified Customizable Top-Bar Fullscreen Note Editor built directly on OnyxPenDemo's zero-latency raw drawing core.
 *
 * Features (v3.1.0):
 *  - Customizable Top Bar: add multiple pens of the SAME type (independent width/color/texture), reorder/remove, toggle buttons.
 *  - True Sticky Immersive Fullscreen + Zen Fullscreen toggle.
 *  - Partial Pen-Up / Erase / Undo-Redo / Auto-Shape E-Ink refresh (UpdateMode.HAND_WRITING_REPAINT_MODE).
 *  - Hold-to-Snap Auto-Shapes (Line, Square, Rectangle, Circle, Ellipse) with configurable hold duration in Settings.
 *  - Full Lasso Tool: freehand loop or tap to move, resize, recolor, duplicate, delete strokes & images, plus Crop Image.
 *  - Partial Screenshot / Snip from BOTH the current notebook page AND PDFs (300 PPI).
 *  - 2-finger double-tap Undo (3-finger double-tap Redo), 1x-4x Pinch-to-Zoom & Pan, edge-to-edge swipe page switch.
 *  - Smooth LAMY AL-star EMR side-button erase with zero mid-drag screen refreshes.
 */
class NoteEditorActivity : AppCompatActivity(), EraseLifecycleCallbacks {

    private lateinit var binding: ActivityNoteEditorBinding
    private lateinit var repository: NoteRepository
    private lateinit var gestureDetector: CanvasGestureDetector

    private val deviceReceiver = GlobalDeviceReceiver()
    private val surfaceChangedFilter = RxFilter<Boolean>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var rxManager: RxManager? = null
    private var drawEraseHandler: DrawEraseInputHandler? = null

    private var statusBarShowing = false
    private var notificationPanelShowing = false
    private var floatButtonActivated = false
    private var demoFloatMenuActivated = false
    private var activeDialogCount = 0
    private val dialogOverlayShowing: Boolean
        get() = activeDialogCount > 0
    private var launchingExternalActivity = false
    private var lassoMode = false
    private var lassoAutoEnteredFromShape = false
    private var awaitingAutoShapeLasso = false
    private var pendingAutoShapeLassoGen = 0
    private var suppressLassoActionBarEinkRefresh = false
    private var preferredLassoInputMode: LassoOverlayView.LassoInputMode = LassoOverlayView.LassoInputMode.FREEHAND
    private var activeLassoInputMode: LassoOverlayView.LassoInputMode = LassoOverlayView.LassoInputMode.FREEHAND
    private var studyTapeMode = false
    private var studyTapeDeleteMode = false
    private var viewportGestureActive = false
    private var hasFocus = true
    private var palmLockEnabled = false
    private var zenFullscreen = false
    private var sidebarOpen = false
    private var sidebarActiveFolder: FolderRecord? = null

    private var toolbarConfig: ToolbarConfig = ToolbarConfig.defaultConfig()
    private var activePenSlotId: String = toolbarConfig.penSlots.first().id
    private var previousPenSlotId: String? = null
    private val penSlotViews = LinkedHashMap<String, ItemTopBarPenSlotBinding>()

    private var lastCanUndo: Boolean? = null
    private var lastCanRedo: Boolean? = null
    private var gestureBaseViewport: ViewportState = ViewportState.IDENTITY
    private var latestGestureViewport: ViewportState = ViewportState.IDENTITY
    private var panPreviewBitmap: Bitmap? = null
    private var panPreviewGeneration: Int = 0
    private var panPreviewMounted: Boolean = false
    private var panSnapshotOriginY: Float = 0f
    private var lastAppliedPanScale: Float = 1f
    private var lastAppliedPanOx: Float = 0f
    private var lastAppliedPanOy: Float = 0f
    private var lastPreviewPostMs: Long = 0L
    private var lastPenSwitchUptimeMs: Long = 0L

    private class PanSnapshotHolder(val snapshot: PenManager.PanSnapshot?)

    private var notebook: NotebookRecord? = null
    private var pages: MutableList<PageRecord> = mutableListOf()
    private var currentPageIdx: Int = 0
    private var currentPageImages: MutableList<PageImage> = mutableListOf()
    private var currentPageTapes: MutableList<StudyTape> = mutableListOf()
    private var currentPageDirty: Boolean = false
    private var notebookModifiedThisSession: Boolean = false
    private var initialPageLoaded: Boolean = false
    private var pendingSurfaceRepost: Boolean = false
    private var surfaceRepostAttempts: Int = 0
    private var snipAskDestination: Boolean = false
    private var snipDropToTopPane: Boolean = false
    private var autoAppendInFlight: Boolean = false
    private val isContinuousNotebook: Boolean
        get() = notebook?.isContinuousScroll == true

    // Adjustable Top-Bottom Split Screen (Unified Dual-Pane 0ms Hardware Canvas)
    private var splitNotebook: NotebookRecord? = null
    private var splitPages: MutableList<PageRecord> = mutableListOf()
    private var splitPageIdx: Int = 0
    private var splitPageImages: MutableList<PageImage> = mutableListOf()
    private var splitPageTapes: MutableList<StudyTape> = mutableListOf()
    private var splitPageDirty: Boolean = false
    private var splitRenderGeneration: Int = 0
    private var splitPaneRatio: Float = SplitScreenGeometry.DEFAULT_RATIO
    private var isDraggingSplitDivider: Boolean = false
    private var splitDragStartDividerY: Int = 0
    private var splitDragLastPreviewUptimeMs: Long = 0L
    private var splitDragLastAppliedTranslationY: Float = 0f
    private var splitDragLastSnappedCenter: Boolean = false
    private var gestureTargetsTopPane: Boolean = false
    private var lastEditedTopPane: Boolean = false
    private var lastHoveredTopPane: Boolean? = null
    private val surfaceScreenLocation = IntArray(2)
    private var fullScreenCanvasHeightPx: Int = 0
    private var lastZoomPillLabel: String? = null
    private val pageJumpHistory = PageJumpHistory()
    private var lastJumpBackPillLabel: String? = null
    private var lastQuickTableSpec: QuickTableGenerator.TableSpec = QuickTableGenerator.TableSpec()
    private var liveShapeAdjustTopPane: Boolean = false
    private var liveShapeRoughBounds: RectF? = null

    private enum class PenProximityState { AWAY, NEAR, DOWN }

    private var penProximityState = PenProximityState.AWAY
    private var showPenProximityIndicator = true
    private var fullRefreshAfterMotion = false
    private var sideRailOnRight = false
    private var activeQrSession: QrShareSheetHelper.ActiveQrSession? = null
    private var activePopup: BasePopup? = null
    private var popupDismissGuardUntilMs: Long = 0L
    private var swallowingPopupOutsideGesture = false
    private var sideButtonDoubleClickAction: SideButtonAction = SideButtonAction.NONE
    private val sideButtonDetector = SideButtonDoubleClickDetector()

    private val autoSaveRunnable = Runnable { saveCurrentPageAsync(null) }
    private val splitAutoSaveRunnable = Runnable { saveSplitPageAsync(null) }
    private val hideShapeBadgeRunnable = Runnable {
        binding.txtShapeSnappedBadge.visibility = View.GONE
        refreshStatusClusterOnEink()
    }
    private val penAwayFallbackRunnable = Runnable {
        if (penProximityState != PenProximityState.DOWN) {
            sideButtonDetector.reset()
            updatePenProximity(PenProximityState.AWAY)
            if (::binding.isInitialized) {
                binding.lassoOverlay.onStylusActivity(
                    eventTimeMs = SystemClock.uptimeMillis(),
                    touchingGlass = false,
                    hovering = false,
                )
            }
        }
    }

    // Activity Result Launchers
    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            importAndPlaceImageUri(uri)
        }
    }

    private val pickPdfForSnipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            ioExecutor.execute {
                try {
                    val tempPdf = File(cacheDir, "snip_temp.pdf")
                    contentResolver.openInputStream(uri)?.use { input ->
                        tempPdf.outputStream().use { output -> input.copyTo(output) }
                    }
                    mainHandler.post {
                        snipAskDestination = false
                        launchPdfSnipActivity(tempPdf.absolutePath, 0, "Snip & Insert")
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        Toast.makeText(this, "Could not open PDF", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private val pdfSnipLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val path = result.data!!.getStringExtra(PdfSnipActivity.RESULT_SNIP_PATH)
            val w = result.data!!.getIntExtra(PdfSnipActivity.RESULT_SNIP_WIDTH, 600)
            val h = result.data!!.getIntExtra(PdfSnipActivity.RESULT_SNIP_HEIGHT, 400)
            val targetImageId = result.data!!.getStringExtra(PdfSnipActivity.RESULT_TARGET_IMAGE_ID)
            if (!path.isNullOrBlank()) {
                if (!targetImageId.isNullOrBlank()) {
                    // Returned from Lasso -> Crop Image
                    if (lassoMode) {
                        binding.lassoOverlay.replaceImageAfterCrop(targetImageId, path, w, h)
                    } else {
                        applyCroppedImageOutsideLasso(targetImageId, path, w, h)
                    }
                } else {
                    handleSnipResult(File(path), w, h)
                }
            } else {
                snipDropToTopPane = false
            }
        } else {
            snipDropToTopPane = false
        }
    }

    private var pendingExportQuality: PdfExportQuality = PdfExportQuality.STANDARD
    private var pendingExportSelectedPages: Set<Int>? = null
    private var onCustomTemplateImportedCallback: ((CustomTemplateStore.CustomTemplateRecord) -> Unit)? = null

    private val importCustomTemplateLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        launchingExternalActivity = false
        val cb = onCustomTemplateImportedCallback
        onCustomTemplateImportedCallback = null
        if (uri != null) {
            EditorialSheetHelper.showImportCustomTemplateDialog(
                activity = this,
                sourceUri = uri,
                onShowDialog = { showCustomDialogPausingRawDrawing(it) },
            ) { record ->
                cb?.invoke(record)
            }
        }
    }

    private fun launchImportCustomTemplate(onImported: (CustomTemplateStore.CustomTemplateRecord) -> Unit) {
        onCustomTemplateImportedCallback = onImported
        launchingExternalActivity = true
        penManager.setRawDrawingRenderEnabled(false)
        importCustomTemplateLauncher.launch(arrayOf("application/pdf", "image/*"))
    }

    private val savePdfDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri: Uri? ->
        val selPages = pendingExportSelectedPages
        pendingExportSelectedPages = null
        if (uri != null) {
            exportNotebookToPdf(
                destinationUri = uri,
                quality = pendingExportQuality,
                selectedPageIndices = selPages,
            )
        }
    }

    private val pickNotebookFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            StorageSettings.setNotebookFolderUri(this, uri)
            val label = StorageSettings.getNotebookFolderLabel(this)
            Toast.makeText(this, "Syncing notebooks to $label...", Toast.LENGTH_SHORT).show()
            ioExecutor.execute {
                val count = repository.syncAllNotebooksToCustomFolder()
                mainHandler.post {
                    Toast.makeText(this, "Saved $count notebook(s) to $label", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val pickPdfExportFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            StorageSettings.setPdfExportFolderUri(this, uri)
            Toast.makeText(
                this,
                "Default PDF export folder: ${StorageSettings.getPdfExportFolderLabel(this)}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val pageOverviewLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        launchingExternalActivity = false
        val nb = notebook ?: return@registerForActivityResult
        val data = result.data
        val selectedIdx = data?.getIntExtra(PageOverviewActivity.RESULT_SELECTED_PAGE_INDEX, currentPageIdx)
            ?: currentPageIdx
        val modified = data?.getBooleanExtra(PageOverviewActivity.RESULT_PAGES_MODIFIED, false) ?: false
        val targetAnchorY = data?.getFloatExtra(PageOverviewActivity.RESULT_TARGET_ANCHOR_Y, -1f) ?: -1f

        val refreshed = repository.listPages(nb.id)
        if (refreshed.isNotEmpty()) {
            pages = refreshed.toMutableList()
        }
        val prevPageIdx = currentPageIdx
        val prevAnchor = captureCurrentJumpAnchor()
        val targetIdx = selectedIdx.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        val pageChanged = modified || targetIdx != prevPageIdx
        if (modified) {
            pageJumpHistory.clear()
        } else if (targetIdx != prevPageIdx) {
            pageJumpHistory.recordJump(prevAnchor, targetIdx, explicitNonSequentialJump = true)
        }
        currentPageIdx = targetIdx
        currentPageDirty = false
        OpenNotebooksManager.openOrUpdate(nb, currentPageIdx, pages.size)

        // Keep top split pane synchronized if viewing 2 pages of the same notebook
        if (splitNotebook?.id == nb.id && pages.isNotEmpty()) {
            val prevTopPageId = splitPages.getOrNull(splitPageIdx)?.id
            splitPages = pages.toMutableList()
            val mappedIdx = prevTopPageId?.let { id -> splitPages.indexOfFirst { it.id == id } } ?: -1
            splitPageIdx = if (mappedIdx >= 0) mappedIdx else splitPageIdx.coerceIn(0, splitPages.lastIndex)
            syncTopSplitHeaderOnly()
            if (modified) {
                loadSplitTopPageIntoCanvas()
            }
        }

        syncPageHeaderUi()
        syncJumpBackPill()
        syncOpenTabsBadge()
        if (pageChanged && pages.isNotEmpty()) {
            val postScroll = if (isContinuousNotebook && targetAnchorY >= 0f) {
                { scrollContinuousToHeadingAnchor(currentPageIdx, targetAnchorY) }
            } else {
                null
            }
            loadPageIntoCanvas(pages[currentPageIdx], postScroll)
        } else if (isContinuousNotebook && targetAnchorY >= 0f && pages.isNotEmpty()) {
            scrollContinuousToHeadingAnchor(currentPageIdx, targetAnchorY)
        }
    }

    private fun scrollContinuousToHeadingAnchor(pageIdx: Int, localAnchorY: Float) {
        if (!isContinuousNotebook || pages.isEmpty()) return
        val a4H = penManager.continuousA4PageHeight.takeIf { it > 0 }
            ?: surfaceView.height.takeIf { it > 0 }
            ?: 2480
        val totalH = pages.size * a4H
        val paneH = penManager.getPaneRect(false).height().takeIf { it > 0 } ?: a4H
        val maxScroll = (totalH - paneH).coerceAtLeast(0).toFloat()
        val desiredScroll = (pageIdx * a4H + (localAnchorY - 120f).coerceAtLeast(0f)).coerceIn(0f, maxScroll)
        val targetVp = ViewportState(1f, 0f, -desiredScroll)
        penManager.createObservable()
            .map { pm ->
                pm.commitViewportAndRender(false, targetVp)
                pm
            }
            .subscribe({
                mainHandler.post {
                    syncZoomPill(penManager.viewportState)
                    runPostMotionDeghostCleanup {
                        if (studyTapeMode) armStudyTapeDash() else resumeAfterToolSwitch()
                    }
                }
            }, { it.printStackTrace() })
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppUiPrefs.wrapContextForUiScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNoteEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        FullscreenHelper.applyFullscreen(this)

        loadUserPrefs()
        splitPaneRatio = AppUiPrefs.getSplitScreenRatio(this)
        applySideRailLayout(reattachSurface = false)

        repository = NoteRepository.getInstance(this)
        val notebookId = intent.getStringExtra(EXTRA_NOTEBOOK_ID)
        val loadedNb = (if (notebookId != null) repository.getNotebook(notebookId) else null)
            ?: repository.ensureStarterNotebook()
        notebook = loadedNb
        pages = repository.listPages(loadedNb.id).toMutableList()
        if (pages.isEmpty()) {
            pages += repository.addPage(loadedNb.id, loadedNb.defaultTemplate, loadedNb.defaultCustomTemplateId)
        }
        val requestedPageIdx = if (intent.hasExtra(EXTRA_PAGE_INDEX)) {
            intent.getIntExtra(EXTRA_PAGE_INDEX, 0)
        } else {
            OpenNotebooksManager.getSavedPageIndex(loadedNb.id)
        }
        currentPageIdx = requestedPageIdx.coerceIn(0, pages.lastIndex)
        OpenNotebooksManager.openOrUpdate(loadedNb, currentPageIdx, pages.size)

        // Exact OnyxPenDemo setup
        EpdController.enablePost(binding.root, 1)
        deviceReceiver.enable(this, true)
        setNeedReceiveFloatButtonTouchStatus(true)
        EventBusUtils.ensureRegister(penManager.eventBus, this)

        penManager.setPageStateListener { canUndo, canRedo, _, mutated ->
            mainHandler.post {
                if (mutated) {
                    lastEditedTopPane = false
                    currentPageDirty = true
                    notebookModifiedThisSession = true
                    scheduleAutoSave()
                }
                if (!lastEditedTopPane || !penManager.isSplitModeEnabled) {
                    updateUndoRedoButtonsIfChanged(canUndo, canRedo)
                }
            }
        }
        penManager.setSplitPageStateListener { canUndo, canRedo, _, mutated ->
            mainHandler.post {
                if (mutated) {
                    lastEditedTopPane = true
                    splitPageDirty = true
                    scheduleSplitAutoSave()
                }
                if (lastEditedTopPane && penManager.isSplitModeEnabled) {
                    updateUndoRedoButtonsIfChanged(canUndo, canRedo)
                }
            }
        }

        initGestureDetector()
        initSurfaceView()
        initListeners()
        rebuildPenSlotsUi()
        BasePopup.applyDuModeRecursively(binding.sideRail)
        updateUndoRedoButtonsIfChanged(false, false)
        syncAllUiState()
    }

    private fun loadUserPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        penBundle.isEnablePenUpRefresh = prefs.getBoolean(KEY_PEN_UP_REFRESH, true)
        penBundle.penUpRefreshTimeMs = prefs.getInt(KEY_PEN_UP_DELAY_MS, 450)
        penBundle.isEnableAutoShape = prefs.getBoolean(KEY_AUTO_SHAPE_ENABLED, true)
        penBundle.autoShapeHoldMs = prefs.getInt(KEY_AUTO_SHAPE_HOLD_MS, 550)
        penBundle.isEnableSnapToGrid = prefs.getBoolean(KEY_SNAP_TO_GRID, true)
        penBundle.isEnableScribbleToErase = prefs.getBoolean(KEY_SCRIBBLE_TO_ERASE, true)
        showPenProximityIndicator = prefs.getBoolean(KEY_SHOW_PEN_PROXIMITY, true)
        fullRefreshAfterMotion = prefs.getBoolean(KEY_FULL_REFRESH_AFTER_MOTION, false)
        sideRailOnRight = prefs.getBoolean(KEY_SIDE_RAIL_ON_RIGHT, false)
        sideButtonDoubleClickAction = SideButtonAction.fromId(
            prefs.getString(KEY_SIDE_BUTTON_DOUBLE_CLICK, SideButtonAction.NONE.id),
        )

        toolbarConfig = ToolbarConfig.deserialize(prefs.getString(KEY_TOOLBAR_CONFIG, null))
        val activeSlot = toolbarConfig.findSlot(prefs.getString(KEY_ACTIVE_PEN_SLOT, null))
        activePenSlotId = activeSlot.id
        applyPenSlotToBundle(activeSlot)
    }

    private fun saveUserPrefs() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PEN_UP_REFRESH, penBundle.isEnablePenUpRefresh)
            .putInt(KEY_PEN_UP_DELAY_MS, penBundle.penUpRefreshTimeMs)
            .putBoolean(KEY_AUTO_SHAPE_ENABLED, penBundle.isEnableAutoShape)
            .putInt(KEY_AUTO_SHAPE_HOLD_MS, penBundle.autoShapeHoldMs)
            .putBoolean(KEY_SNAP_TO_GRID, penBundle.isEnableSnapToGrid)
            .putBoolean(KEY_SCRIBBLE_TO_ERASE, penBundle.isEnableScribbleToErase)
            .putBoolean(KEY_SHOW_PEN_PROXIMITY, showPenProximityIndicator)
            .putBoolean(KEY_FULL_REFRESH_AFTER_MOTION, fullRefreshAfterMotion)
            .putBoolean(KEY_SIDE_RAIL_ON_RIGHT, sideRailOnRight)
            .putString(KEY_SIDE_BUTTON_DOUBLE_CLICK, sideButtonDoubleClickAction.id)
            .putString(KEY_TOOLBAR_CONFIG, toolbarConfig.serialize())
            .putString(KEY_ACTIVE_PEN_SLOT, activePenSlotId)
            .apply()
    }

    private fun applyPenSlotToBundle(slot: PenSlot) {
        penBundle.currentShapeType = slot.shapeType
        penBundle.currentStrokeWidth = slot.widthMm
        penBundle.currentStrokeColor = slot.color
        penBundle.currentTexture = slot.texture
        penBundle.savePenLineWidth(slot.shapeType, slot.widthMm)
    }

    private fun setNeedReceiveFloatButtonTouchStatus(enable: Boolean) {
        val intent = Intent(ONYX_ACTION_REQUIRE_FLOAT_BUTTON_STATUS)
        intent.putExtra(ARGS_STATUS, enable)
        BroadcastHelper.sendBroadcast(this, intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            FullscreenHelper.applyFullscreen(this)
        }
        EventBusUtils.safelyPostEvent(penBundle.eventBus, ActivityFocusChangedEvent(hasFocus))
    }

    override fun onResume() {
        super.onResume()
        launchingExternalActivity = false
        FullscreenHelper.applyFullscreen(this)
        hasFocus = hasWindowFocus()
        requestAttachNoteView()
        if (palmLockEnabled) {
            binding.surfaceView.post {
                if (palmLockEnabled) {
                    TouchUtils.disableFingerTouchOnView(this, binding.surfaceView)
                }
            }
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(autoSaveRunnable)
        mainHandler.removeCallbacks(splitAutoSaveRunnable)
        mainHandler.removeCallbacks(hideShapeBadgeRunnable)
        mainHandler.removeCallbacks(penAwayFallbackRunnable)
        mainHandler.removeCallbacks(repostLoadedPageRunnable)
        pendingSurfaceRepost = false
        viewportGestureActive = false
        panPreviewGeneration++
        hideAndRecyclePanPreview()
        binding.interactiveShapeOverlay.cancelAndHide()
        activePopup?.takeIf { it.isShowing }?.dismiss()
        activePopup = null
        activeQrSession?.close()
        activeQrSession = null
        runCatching { EpdController.clearTransientUpdate(false) }
        flushSaveBlockingIfDirty()
        flushSplitSaveBlockingIfDirty()
        notebook?.let { nb ->
            OpenNotebooksManager.openOrUpdate(nb, currentPageIdx, pages.size)
            repository.flushPendingCustomFolderSync(nb.id)
        }
        splitNotebook?.let { snb ->
            if (snb.id != notebook?.id) {
                OpenNotebooksManager.openOrUpdate(snb, splitPageIdx, splitPages.size)
                repository.flushPendingCustomFolderSync(snb.id)
                com.notesalternative.app.data.GoogleDriveSyncManager.enqueueQuietWifiSyncForNotebook(
                    applicationContext,
                    repository,
                    snb.id,
                )
            }
        }
        triggerAutoExportPdfIfNeeded()
        TouchUtils.enableFingerTouch(this)
        val host = surfaceView
        runOnPenThread { it.releaseRawSessionIfHost(host) }
        super.onPause()
    }

    private fun triggerAutoExportPdfIfNeeded() {
        val nb = notebook ?: return
        if (!notebookModifiedThisSession) return
        notebookModifiedThisSession = false
        val appCtx = applicationContext
        val w = penManager.canvasWidth
        val h = penManager.getLogicalPageHeight(penManager.canvasHeight)
        if (StorageSettings.isAutoExportPdfEnabled(this)) {
            ioExecutor.execute {
                runCatching {
                    NoteExporter.exportNotebookPdfToOrganizedFolder(
                        context = appCtx,
                        repository = repository,
                        notebookId = nb.id,
                        notebookTitle = nb.title,
                        fallbackWidthPx = w,
                        fallbackHeightPx = h,
                    )
                }
            }
        }
        // Quiet Wi-Fi auto-sync to Google Drive (queues for next Wi-Fi if offline) + 3-slot rolling local safety backup
        com.notesalternative.app.data.GoogleDriveSyncManager.enqueueQuietWifiSyncForNotebook(
            context = appCtx,
            repository = repository,
            notebookId = nb.id,
        )
        com.notesalternative.app.data.LibraryBackupManager.enqueueRotatingAutoBackupIfDue(
            context = appCtx,
            repository = repository,
        )
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoSaveRunnable)
        mainHandler.removeCallbacks(splitAutoSaveRunnable)
        mainHandler.removeCallbacks(hideShapeBadgeRunnable)
        mainHandler.removeCallbacks(penAwayFallbackRunnable)
        mainHandler.removeCallbacks(repostLoadedPageRunnable)
        pendingSurfaceRepost = false
        viewportGestureActive = false
        panPreviewGeneration++
        hideAndRecyclePanPreview()
        binding.interactiveShapeOverlay.cancelAndHide()
        activePopup?.takeIf { it.isShowing }?.dismiss()
        activePopup = null
        activeQrSession?.close()
        activeQrSession = null
        runCatching { EpdController.clearTransientUpdate(false) }
        flushSaveBlockingIfDirty()
        flushSplitSaveBlockingIfDirty()
        TouchUtils.enableFingerTouch(this)
        penManager.destroyIfHost(surfaceView)
        penBundle.resetToolToBrushOnSessionEnd()
        surfaceChangedFilter.dispose()
        deviceReceiver.enable(this, false)
        setNeedReceiveFloatButtonTouchStatus(false)
        EventBusUtils.ensureUnregister(penManager.eventBus, this)
        ioExecutor.shutdown()
        super.onDestroy()
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (isStylusEvent(ev)) {
            drawEraseHandler?.onStylusSideButtonObserved(
                isStylusSideButtonPressed(ev),
                SystemClock.uptimeMillis(),
            )
            when (ev.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER,
                MotionEvent.ACTION_HOVER_MOVE,
                MotionEvent.ACTION_BUTTON_PRESS,
                MotionEvent.ACTION_BUTTON_RELEASE,
                -> {
                    mainHandler.removeCallbacks(penAwayFallbackRunnable)
                    updatePenProximity(PenProximityState.NEAR)
                    if (::gestureDetector.isInitialized) {
                        gestureDetector.onStylusActivity(ev.eventTime, touchingGlass = false)
                    }
                    if (::binding.isInitialized) {
                        binding.lassoOverlay.onStylusActivity(
                            eventTimeMs = ev.eventTime,
                            touchingGlass = false,
                            hovering = true,
                        )
                    }
                    mainHandler.postDelayed(penAwayFallbackRunnable, 260L)

                    if (penManager.isSplitModeEnabled && !lassoMode && !penBundle.isErasing) {
                        surfaceView.getLocationOnScreen(surfaceScreenLocation)
                        val localY = ev.rawY - surfaceScreenLocation[1]
                        val overTop = penManager.isScreenYInTopPane(localY)
                        if (overTop != lastHoveredTopPane) {
                            lastHoveredTopPane = overTop
                            val topScale = penManager.getViewportState(true).scale
                            val bottomScale = penManager.getViewportState(false).scale
                            if (kotlin.math.abs(topScale - bottomScale) > 0.01f) {
                                runOnPenThread { pm ->
                                    pm.isActiveInputOnTopPane = overTop
                                    pm.setStrokeWidth(penBundle.currentStrokeWidth)
                                }
                            }
                        }
                    }

                    if (sideButtonDoubleClickAction != SideButtonAction.NONE &&
                        !dialogOverlayShowing &&
                        !launchingExternalActivity
                    ) {
                        val pressed = isStylusSideButtonPressed(ev)
                        if (sideButtonDetector.onButtonStateObserved(pressed, ev.eventTime)) {
                            executeSideButtonDoubleClickAction()
                        }
                    }
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    if (::binding.isInitialized) {
                        binding.lassoOverlay.onStylusActivity(
                            eventTimeMs = ev.eventTime,
                            touchingGlass = false,
                            hovering = false,
                        )
                    }
                    mainHandler.removeCallbacks(penAwayFallbackRunnable)
                    mainHandler.postDelayed(penAwayFallbackRunnable, 100L)
                }
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val popup = activePopup
        if (popup != null && popup.isShowing) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swallowingPopupOutsideGesture = true
                    popup.dismiss()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    swallowingPopupOutsideGesture = false
                    return true
                }
                else -> return true
            }
        }
        if (swallowingPopupOutsideGesture) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                swallowingPopupOutsideGesture = false
            }
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN &&
            SystemClock.uptimeMillis() < popupDismissGuardUntilMs
        ) {
            swallowingPopupOutsideGesture = true
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && awaitingAutoShapeLasso && !lassoMode) {
            // User already tapped or started writing during the post-shape cleanup window:
            // cancel the delayed Auto-Shape Lasso preselection so it never hijacks them into Lasso!
            pendingAutoShapeLassoGen++
            awaitingAutoShapeLasso = false
            if (binding.interactiveShapeOverlay.isActive) {
                binding.interactiveShapeOverlay.cancelAndHide()
                runCatching { EpdController.clearTransientUpdate(false) }
            }
            resumeAfterToolSwitch()
        }
        if (isStylusEvent(ev)) {
            drawEraseHandler?.onStylusSideButtonObserved(
                isStylusSideButtonPressed(ev),
                SystemClock.uptimeMillis(),
            )
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_MOVE,
                -> {
                    sideButtonDetector.onPenTouchingGlass(true)
                    mainHandler.removeCallbacks(penAwayFallbackRunnable)
                    updatePenProximity(PenProximityState.DOWN)
                    if (::gestureDetector.isInitialized) {
                        gestureDetector.onStylusActivity(ev.eventTime, touchingGlass = true)
                    }
                    if (::binding.isInitialized) {
                        binding.lassoOverlay.onStylusActivity(
                            eventTimeMs = ev.eventTime,
                            touchingGlass = true,
                            hovering = true,
                        )
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    sideButtonDetector.onPenTouchingGlass(false)
                    mainHandler.removeCallbacks(penAwayFallbackRunnable)
                    updatePenProximity(PenProximityState.NEAR)
                    if (::gestureDetector.isInitialized) {
                        gestureDetector.onStylusActivity(ev.eventTime, touchingGlass = false)
                    }
                    if (::binding.isInitialized) {
                        binding.lassoOverlay.onStylusActivity(
                            eventTimeMs = ev.eventTime,
                            touchingGlass = false,
                            hovering = true,
                        )
                    }
                    mainHandler.postDelayed(penAwayFallbackRunnable, 160L)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isStylusSideButtonPressed(ev: MotionEvent): Boolean {
        val buttonMask = MotionEvent.BUTTON_STYLUS_PRIMARY or
            MotionEvent.BUTTON_STYLUS_SECONDARY or
            MotionEvent.BUTTON_SECONDARY or
            MotionEvent.BUTTON_TERTIARY
        if ((ev.buttonState and buttonMask) != 0) return true
        for (i in 0 until ev.pointerCount) {
            if (ev.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER) return true
        }
        return false
    }

    private fun executeSideButtonDoubleClickAction() {
        when (sideButtonDoubleClickAction) {
            SideButtonAction.NONE -> Unit
            SideButtonAction.UNDO -> {
                if (lassoMode) exitLassoMode()
                performUndo()
                showQuickTopBarBadge("Undo ↺")
            }
            SideButtonAction.REDO -> {
                if (lassoMode) exitLassoMode()
                performRedo()
                showQuickTopBarBadge("Redo ↻")
            }
            SideButtonAction.TOGGLE_LASSO -> {
                if (lassoMode) {
                    exitLassoMode()
                    showQuickTopBarBadge("Pen")
                } else {
                    enterLassoMode(null)
                    showQuickTopBarBadge("Lasso")
                }
            }
            SideButtonAction.TOGGLE_ERASER -> {
                if (penBundle.isErasing && !lassoMode) {
                    val slot = toolbarConfig.findSlot(activePenSlotId)
                    val anchor = penSlotViews[slot.id]?.root ?: binding.sideRail
                    selectPenSlot(slot, anchor)
                    showQuickTopBarBadge("Pen")
                } else {
                    selectEraserTool()
                    showQuickTopBarBadge("Eraser")
                }
            }
            SideButtonAction.SWITCH_PREV_PEN -> {
                val slots = toolbarConfig.penSlots
                val target = previousPenSlotId
                    ?.takeIf { it != activePenSlotId }
                    ?.let { prevId -> slots.firstOrNull { it.id == prevId } }
                    ?: slots.firstOrNull { it.id != activePenSlotId }
                if (target != null) {
                    val anchor = penSlotViews[target.id]?.root ?: binding.sideRail
                    selectPenSlot(target, anchor)
                    showQuickTopBarBadge(getString(ShapeType.find(target.shapeType).textResId))
                }
            }
            SideButtonAction.FULL_REFRESH -> {
                performFullRefresh()
                showQuickTopBarBadge("Refresh")
            }
        }
    }

    private fun isStylusEvent(ev: MotionEvent): Boolean {
        val count = ev.pointerCount
        if (count <= 0) return false
        for (i in 0 until count) {
            val t = ev.getToolType(i)
            if (t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER) {
                return true
            }
        }
        return false
    }

    private fun updatePenProximity(next: PenProximityState) {
        if (penProximityState == next) return
        penProximityState = next
        syncPenProximityUi()
    }

    private fun syncPenProximityUi() {
        if (!showPenProximityIndicator) {
            if (binding.txtPenProximity.visibility != View.GONE) {
                binding.txtPenProximity.visibility = View.GONE
            }
            return
        }
        if (binding.txtPenProximity.visibility != View.VISIBLE) {
            binding.txtPenProximity.visibility = View.VISIBLE
        }
        val mapped = when (penProximityState) {
            PenProximityState.AWAY -> PenProximityIndicatorView.State.AWAY
            PenProximityState.NEAR -> PenProximityIndicatorView.State.NEAR
            PenProximityState.DOWN -> PenProximityIndicatorView.State.DOWN
        }
        // Updates via pure invalidate() on fixed 76x28dp rect: ZERO requestLayout, ZERO Top Bar shift, ZERO screen refresh!
        binding.txtPenProximity.setState(mapped)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val popup = activePopup
        when {
            popup != null && popup.isShowing -> popup.dismiss()
            sidebarOpen -> closeNotebooksSidebar(resumeDrawing = true)
            lassoMode -> exitLassoMode()
            studyTapeMode -> exitStudyTapeMode()
            zenFullscreen -> setZenFullscreen(false)
            else -> super.onBackPressed()
        }
    }

    private fun initGestureDetector() {
        gestureDetector = CanvasGestureDetector(object : CanvasGestureDetector.Callbacks {
            override fun getViewport(anchorY: Float): ViewportState {
                val topPane = penManager.isScreenYInTopPane(anchorY)
                return penManager.getViewportState(topPane)
            }

            override fun getPaneBounds(anchorY: Float): Triple<Float, Float, Float> {
                val topPane = penManager.isScreenYInTopPane(anchorY)
                val r = penManager.getPaneRect(topPane)
                val w = if (r.width() > 0) r.width().toFloat() else surfaceView.width.toFloat()
                val h = if (r.height() > 0) r.height().toFloat() else surfaceView.height.toFloat()
                return Triple(w, h, r.top.toFloat())
            }

            override fun getContentHeight(anchorY: Float): Float {
                val topPane = penManager.isScreenYInTopPane(anchorY)
                return penManager.getTotalContentHeight(topPane).toFloat()
            }

            override fun onTwoFingerDoubleTap(anchorY: Float) {
                if (!lassoMode && !dialogOverlayShowing && AppUiPrefs.isMultiFingerUndoEnabled(this@NoteEditorActivity)) {
                    performUndo(penManager.isScreenYInTopPane(anchorY))
                }
            }

            override fun onThreeFingerDoubleTap(anchorY: Float) {
                if (!lassoMode && !dialogOverlayShowing && AppUiPrefs.isMultiFingerUndoEnabled(this@NoteEditorActivity)) {
                    performRedo(penManager.isScreenYInTopPane(anchorY))
                }
            }

            override fun onSingleFingerTap(x: Float, y: Float) {
                if (!lassoMode && !dialogOverlayShowing) {
                    handleSingleFingerTapForStudyTape(x, y)
                }
            }

            override fun onViewportGestureStart(anchorY: Float, baseViewport: ViewportState) {
                if (lassoMode || dialogOverlayShowing) return
                viewportGestureActive = true
                val topPane = penManager.isScreenYInTopPane(anchorY)
                gestureTargetsTopPane = topPane
                gestureBaseViewport = baseViewport
                latestGestureViewport = baseViewport
                lastPreviewPostMs = 0L
                panPreviewMounted = false
                val gen = ++panPreviewGeneration
                // High-quality A2 grayscale animation mode (~25-30 FPS, crisp & clean — NEVER harsh ANIMATION_X!)
                runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                penManager.createObservable()
                    .map { pm ->
                        pm.setRawDrawingEnabled(false)
                        PanSnapshotHolder(pm.createFullPagePanSnapshot(topPane))
                    }
                    .subscribe({ holder ->
                        val snap = holder.snapshot
                        mainHandler.post {
                            if (!viewportGestureActive || gen != panPreviewGeneration) {
                                snap?.bitmap?.let { if (!it.isRecycled) it.recycle() }
                                return@post
                            }
                            if (snap == null) return@post
                            hideAndRecyclePanPreview()
                            panPreviewBitmap = snap.bitmap
                            panSnapshotOriginY = snap.snapshotOriginY

                            val clipLp = (binding.viewportPanClip.layoutParams as? FrameLayout.LayoutParams)
                                ?: FrameLayout.LayoutParams(snap.paneRect.width(), snap.paneRect.height())
                            clipLp.leftMargin = snap.paneRect.left
                            clipLp.topMargin = snap.paneRect.top
                            clipLp.width = snap.paneRect.width()
                            clipLp.height = snap.paneRect.height()
                            binding.viewportPanClip.layoutParams = clipLp

                            val imgLp = (binding.viewportPanPreview.layoutParams as? FrameLayout.LayoutParams)
                                ?: FrameLayout.LayoutParams(snap.fullPageWidth, snap.fullPageHeight)
                            imgLp.width = snap.fullPageWidth
                            imgLp.height = snap.fullPageHeight
                            binding.viewportPanPreview.layoutParams = imgLp

                            binding.viewportPanPreview.setImageBitmap(snap.bitmap)
                            applyPanPreviewTransform(latestGestureViewport)
                            binding.viewportPanClip.visibility = View.VISIBLE
                            panPreviewMounted = true
                            lastPreviewPostMs = SystemClock.uptimeMillis()
                        }
                    }, { it.printStackTrace() })
            }

            override fun onViewportGestureUpdate(newViewport: ViewportState) {
                if (!viewportGestureActive) return
                latestGestureViewport = newViewport
                if (!panPreviewMounted) return
                val now = SystemClock.uptimeMillis()
                if (now - lastPreviewPostMs < PAN_PREVIEW_INTERVAL_MS) return
                val dScale = kotlin.math.abs(newViewport.scale - lastAppliedPanScale)
                val dMove = kotlin.math.hypot(
                    (newViewport.offsetX - lastAppliedPanOx).toDouble(),
                    (newViewport.offsetY - lastAppliedPanOy).toDouble(),
                )
                if (dScale < 0.004f && dMove < 2.0) return
                lastPreviewPostMs = now
                applyPanPreviewTransform(newViewport)
            }

            override fun onViewportGestureEnd(finalViewport: ViewportState) {
                if (!viewportGestureActive) return
                viewportGestureActive = false
                panPreviewGeneration++
                val topPane = gestureTargetsTopPane
                val didZoomOrIsZoomed =
                    kotlin.math.abs(finalViewport.scale - gestureBaseViewport.scale) > 0.005f ||
                        finalViewport.isScaled ||
                        gestureBaseViewport.isScaled
                val didPan =
                    kotlin.math.hypot(
                        (finalViewport.offsetX - gestureBaseViewport.offsetX).toDouble(),
                        (finalViewport.offsetY - gestureBaseViewport.offsetY).toDouble(),
                    ) > 8.0
                val needsFullGc = didZoomOrIsZoomed || (splitNotebook != null && didPan)
                val useFullGc = needsFullGc || fullRefreshAfterMotion
                if (panPreviewMounted) {
                    applyPanPreviewTransform(finalViewport)
                }
                penManager.createObservable()
                    .map { pm ->
                        // Always update SurfaceView silently underneath viewportPanClip and keep
                        // hardware PEN_DRAWING paused until AFTER post-motion Regal/GC deghosting!
                        pm.commitViewportAndRender(topPane, finalViewport, true, false)
                        pm
                    }
                    .subscribe({
                        mainHandler.post {
                            // Drop floating GPU preview AFTER razor-sharp zoomed vector SurfaceView is ready,
                            // then run ONE crisp GC16 full refresh after zoom or Split Screen pan (or Regal for 1x scroll).
                            hideAndRecyclePanPreview()
                            val committedVp = penManager.getViewportState(topPane)
                            syncZoomPill(committedVp)
                            if (!topPane && isContinuousNotebook) {
                                updateContinuousScrollProgressAfterViewport(committedVp)
                            }
                            runPostMotionDeghostCleanup(
                                forceFullGc = needsFullGc,
                                surfaceAlreadyUpdated = useFullGc,
                            ) {
                                if (studyTapeMode) {
                                    armStudyTapeDash()
                                } else {
                                    resumeAfterToolSwitch()
                                }
                            }
                        }
                    }, {
                        it.printStackTrace()
                        mainHandler.post {
                            hideAndRecyclePanPreview()
                            runCatching { EpdController.clearTransientUpdate(true) }
                            resumeAfterToolSwitch()
                        }
                    })
            }

            override fun onViewportGestureCancelled(baseViewport: ViewportState) {
                if (!viewportGestureActive) return
                viewportGestureActive = false
                panPreviewGeneration++
                hideAndRecyclePanPreview()
                runCatching { EpdController.clearTransientUpdate(false) }
                syncZoomPill(baseViewport)
                if (studyTapeMode) {
                    armStudyTapeDash()
                } else {
                    resumeAfterToolSwitch()
                }
            }

            override fun onSwipeNextPage(anchorY: Float) {
                if (lassoMode || dialogOverlayShowing) return
                val onTop = penManager.isScreenYInTopPane(anchorY)
                if (!onTop && isContinuousNotebook) return
                if (onTop) {
                    navigateSplitPage(+1, autoAddIfLast = true)
                } else if (currentPageIdx < pages.lastIndex) {
                    switchToPage(currentPageIdx + 1)
                } else {
                    addNewPageAndSwitch(showToast = true)
                }
            }

            override fun onSwipePrevPage(anchorY: Float) {
                if (lassoMode || dialogOverlayShowing) return
                val onTop = penManager.isScreenYInTopPane(anchorY)
                if (!onTop && isContinuousNotebook) return
                if (onTop) {
                    navigateSplitPage(-1, autoAddIfLast = false)
                } else if (currentPageIdx > 0) {
                    switchToPage(currentPageIdx - 1)
                }
            }
        })
    }

    private fun applyPanPreviewTransform(vp: ViewportState) {
        val preview = binding.viewportPanPreview
        preview.pivotX = 0f
        preview.pivotY = 0f
        preview.scaleX = vp.scale
        preview.scaleY = vp.scale
        preview.translationX = vp.offsetX
        preview.translationY = vp.offsetY + panSnapshotOriginY * vp.scale
        lastAppliedPanScale = vp.scale
        lastAppliedPanOx = vp.offsetX
        lastAppliedPanOy = vp.offsetY

        if (vp.scale > 1.08f || (gestureBaseViewport.scale > 1.08f && !vp.isScaled)) {
            val paneRect = penManager.getPaneRect(gestureTargetsTopPane)
            val viewW = paneRect.width().takeIf { it > 0 }?.toFloat() ?: surfaceView.width.toFloat()
            val viewH = paneRect.height().takeIf { it > 0 }?.toFloat() ?: surfaceView.height.toFloat()
            val contentH = penManager.getTotalContentHeight(gestureTargetsTopPane).toFloat().coerceAtLeast(viewH)
            binding.viewportMiniMap.updateViewport(vp, viewW, viewH, contentH)
        } else {
            binding.viewportMiniMap.hide()
        }
    }

    private fun hideAndRecyclePanPreview() {
        panPreviewMounted = false
        panSnapshotOriginY = 0f
        binding.viewportMiniMap.hide()
        binding.viewportPanClip.visibility = View.GONE
        binding.viewportPanPreview.setImageBitmap(null)
        binding.viewportPanPreview.scaleX = 1f
        binding.viewportPanPreview.scaleY = 1f
        binding.viewportPanPreview.translationX = 0f
        binding.viewportPanPreview.translationY = 0f
        panPreviewBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        panPreviewBitmap = null
    }

    /**
     * Eliminates residual A2 animation ghosting AFTER the floating GPU preview has been hidden
     * and the razor-sharp 300 PPI SurfaceView buffer is exposed:
     *  1. Waits 1 frame so SurfaceFlinger drops the overlay layer first.
     *  2. Exits transient A2 mode WITH Onyx's hardware post-A2 recovery (clearTransientUpdate(true)).
     *  3. Drives Carta 1200's flashless UpdateMode.REGAL (or UpdateMode.GC if user selected Full Refresh)
     *     on both SurfaceView and View layers so zero ghosting trails remain on white grid paper.
     */
    private fun runPostMotionDeghostCleanup(
        forceFullGc: Boolean = false,
        surfaceAlreadyUpdated: Boolean = false,
        onFinished: (() -> Unit)? = null,
    ) {
        binding.surfaceViewRoot.post {
            val useFullGc = forceFullGc || fullRefreshAfterMotion
            if (useFullGc) {
                // Exit transient A2 mode without firing a redundant Regal pass, silently ensure the
                // SurfaceView buffer is current, then trigger ONE single crisp GC16 full refresh.
                runCatching { EpdController.clearTransientUpdate(false) }
                if (surfaceAlreadyUpdated) {
                    runCatching { EpdController.repaintEveryThing(UpdateMode.GC) }
                    mainHandler.postDelayed({ onFinished?.invoke() }, 180L)
                } else {
                    penManager.createObservable()
                        .map { pm ->
                            pm.renderToScreenSuppressingIntermediatePost()
                            pm
                        }
                        .subscribe({
                            mainHandler.post {
                                runCatching { EpdController.repaintEveryThing(UpdateMode.GC) }
                                mainHandler.postDelayed({ onFinished?.invoke() }, 180L)
                            }
                        }, {
                            it.printStackTrace()
                            mainHandler.post {
                                runCatching { EpdController.repaintEveryThing(UpdateMode.GC) }
                                mainHandler.postDelayed({ onFinished?.invoke() }, 180L)
                            }
                        })
                }
            } else {
                runCatching { EpdController.clearTransientUpdate(true) }
                penManager.createObservable()
                    .map { pm ->
                        pm.setRawDrawingRenderEnabled(false)
                        pm.renderToScreenWithMode(UpdateMode.REGAL)
                        pm
                    }
                    .subscribe({
                        mainHandler.post {
                            runCatching { EpdController.invalidate(binding.surfaceViewRoot, UpdateMode.REGAL) }
                            if (onFinished != null) {
                                // Let Carta 1200 finish the Regal deghost frame before re-arming PEN_DRAWING
                                mainHandler.postDelayed({ onFinished() }, 95L)
                            }
                        }
                    }, {
                        it.printStackTrace()
                        mainHandler.post {
                            runCatching { EpdController.invalidate(binding.surfaceViewRoot, UpdateMode.REGAL) }
                            onFinished?.invoke()
                        }
                    })
            }
        }
    }

    private fun initSurfaceView() {
        subscribeSurfaceChanged()
        val surfaceCallback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (pendingSurfaceRepost || !initialPageLoaded) {
                    surfaceChangedFilter.onNext(true)
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceChangedFilter.onNext(true)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                val host = surfaceView
                runOnPenThread { it.releaseRawSessionIfHost(host) }
            }
        }
        val holder = surfaceView.holder
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(surfaceCallback)
    }

    private fun initListeners() {
        surfaceView.setOnTouchListener { _, event ->
            if (lassoMode) {
                val canForwardFreehandFinger = !dialogOverlayShowing &&
                    (binding.lassoOverlay.isDrawingFreehandFingerLoop() ||
                        (activeLassoInputMode == LassoOverlayView.LassoInputMode.FREEHAND &&
                            !binding.lassoOverlay.hasActiveSelection()))
                if (canForwardFreehandFinger) {
                    binding.lassoOverlay.handleExternalFreehandFingerTouch(event)
                } else {
                    true
                }
            } else {
                gestureDetector.onTouchEvent(event)
            }
        }

        binding.btnBack.setOnClickListener { finish() }
        installTiltedStylusBackButtonGuard()
        binding.txtVerticalNotebookTitle.setOnClickListener { showRenameCurrentNotebookDialog() }
        binding.btnNotebooksSidebar.setOnClickListener {
            if (sidebarOpen) {
                closeNotebooksSidebar(resumeDrawing = true)
            } else {
                openNotebooksSidebar()
            }
        }
        binding.btnSidebarClose.setOnClickListener { closeNotebooksSidebar(resumeDrawing = true) }
        binding.sidebarScrim.setOnClickListener { closeNotebooksSidebar(resumeDrawing = true) }
        binding.btnSidebarSplitSwap.setOnClickListener {
            closeNotebooksSidebar(resumeDrawing = false)
            swapSplitTopAndBottom()
        }
        binding.btnSidebarSplitExit.setOnClickListener {
            closeNotebooksSidebar(resumeDrawing = false)
            closeSplitScreen()
        }
        binding.sidebarQuickSameSplitCard.setOnClickListener {
            val nbId = notebook?.id ?: return@setOnClickListener
            openNotebookInSplitTop(nbId)
        }
        binding.btnSidebarFolderUp.setOnClickListener {
            val cur = sidebarActiveFolder
            sidebarActiveFolder = cur?.parentId?.let { pId -> repository.getFolder(pId) }
            populateNotebooksSidebar()
        }
        binding.btnSidebarNewNote.setOnClickListener { showCreateNotebookFromSidebarDialog() }
        binding.txtSplitTitle.setOnClickListener { openNotebooksSidebar() }
        binding.btnSplitPrev.setOnClickListener { navigateSplitPage(-1, autoAddIfLast = false) }
        binding.btnSplitNext.setOnClickListener { navigateSplitPage(+1, autoAddIfLast = false) }
        binding.txtSplitPage.setOnClickListener { showSplitGoToPageDialog() }
        binding.btnSplitSnip.setOnClickListener { snipFromSplitTopPane() }
        binding.btnSplitSwap.setOnClickListener { swapSplitTopAndBottom() }
        binding.btnSplitClose.setOnClickListener { closeSplitScreen() }

        binding.txtSplitBottomTitle.setOnClickListener { openNotebooksSidebar() }
        binding.btnSplitBottomPrev.setOnClickListener { navigateBottomSplitPage(-1, autoAddIfLast = false) }
        binding.btnSplitBottomNext.setOnClickListener { navigateBottomSplitPage(+1, autoAddIfLast = false) }
        binding.txtSplitBottomPage.setOnClickListener { showBottomSplitGoToPageDialog() }
        binding.btnSplitBottomSnip.setOnClickListener { snipFromSplitBottomPane() }
        binding.btnSplitBottomSwap.setOnClickListener { swapSplitTopAndBottom() }
        binding.btnSplitBottomClose.setOnClickListener { closeBottomSplitNotebook() }
        setupSplitDividerDragCallbacks()
        binding.btnUndo.setOnClickListener {
            if (lassoMode) exitLassoMode()
            performUndo()
        }
        binding.btnRedo.setOnClickListener {
            if (lassoMode) exitLassoMode()
            performRedo()
        }

        binding.btnCustomizeToolbar.setOnClickListener { showCustomizeTopBarDialog() }
        binding.toolEraser.setOnClickListener { view ->
            val wasInStudyTape = studyTapeMode
            val wasInLasso = lassoMode
            val wasErasing = penBundle.isErasing
            val elapsed = SystemClock.uptimeMillis() - lastPenSwitchUptimeMs
            when (
                ToolbarConfig.resolveEraserTap(
                    wasInLasso = wasInLasso,
                    wasInStudyTape = wasInStudyTape,
                    wasErasing = wasErasing,
                    elapsedSinceSwitchMs = elapsed,
                )
            ) {
                ToolbarConfig.Companion.ToolTapDecision.OPEN_SETTINGS -> showEraseSettingPopup(view)
                ToolbarConfig.Companion.ToolTapDecision.IGNORE_DEBOUNCE -> Unit
                ToolbarConfig.Companion.ToolTapDecision.SWITCH_TOOL -> {
                    lastPenSwitchUptimeMs = SystemClock.uptimeMillis()
                    penBundle.isErasing = true
                    penBundle.currentEraseType = penBundle.lastEraseType
                    when {
                        wasInStudyTape -> exitStudyTapeMode()
                        wasInLasso -> exitLassoMode()
                        else -> selectEraserTool()
                    }
                }
            }
        }
        binding.toolLasso.setOnClickListener { view ->
            if (studyTapeMode) exitStudyTapeMode()
            if (lassoMode) {
                showLassoQuickPopup(view)
            } else {
                enterLassoMode(null)
            }
        }
        binding.toolStudyTape.setOnClickListener {
            if (lassoMode) exitLassoMode()
            if (studyTapeMode) {
                exitStudyTapeMode()
            } else {
                enterStudyTapeMode()
            }
        }
        binding.btnTapeHideAll.setOnClickListener { setAllStudyTapesRevealed(false) }
        binding.btnTapeRevealAll.setOnClickListener { setAllStudyTapesRevealed(true) }
        binding.btnTapeDeleteMode.setOnClickListener {
            studyTapeDeleteMode = !studyTapeDeleteMode
            syncStudyTapeBarUi()
        }
        binding.btnTapeClearPage.setOnClickListener { clearAllStudyTapesOnCurrentPage() }
        binding.btnTapeDone.setOnClickListener { exitStudyTapeMode() }

        binding.btnInsertImage.setOnClickListener { showInsertImageMenu() }
        binding.btnPdfSnip.setOnClickListener { handlePdfSnipButton() }
        binding.btnJumpBack.setOnClickListener { performJumpBack() }
        binding.btnJumpBack.setOnLongClickListener {
            pageJumpHistory.dismiss()
            syncJumpBackPill()
            true
        }
        binding.btnZoomReset.setOnClickListener { resetViewportTo100() }
        binding.btnPageIndicatorContainer.setOnClickListener {
            if (lassoMode) exitLassoMode()
            launchFullScreenPageOverview()
        }
        binding.btnPageIndicatorContainer.setOnLongClickListener {
            if (lassoMode) exitLassoMode()
            showCurrentPageOutlineQuickSheet()
            true
        }
        binding.btnInsertPage.setOnClickListener {
            if (lassoMode) exitLassoMode()
            showInsertPageDialog()
        }
        binding.btnPalmLock.setOnClickListener { togglePalmLock() }
        binding.btnRefresh.setOnClickListener { performFullRefresh() }
        binding.btnExport.setOnClickListener {
            if (lassoMode) exitLassoMode()
            showExportDialog()
        }
        binding.btnSettings.setOnClickListener { showBooxSettingsDialog() }
        binding.btnExitZen.setOnClickListener { setZenFullscreen(false) }

        // Unified Lasso Action Bar listeners
        binding.btnLassoCrop.setOnClickListener { launchCropForSelectedImage() }
        binding.btnLassoLock.setOnClickListener {
            val newLocked = binding.lassoOverlay.toggleLockSelectedImages() ?: return@setOnClickListener
            val msg = if (newLocked) {
                "Image locked in background (tap in Lasso to unlock)"
            } else {
                "Image unlocked"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        binding.btnLassoStyle.setOnClickListener { showLassoStrokeStyleDialog() }
        binding.btnLassoHeading.setOnClickListener { showAddLassoHeadingDialog() }
        binding.btnLassoRotate90.setOnClickListener {
            binding.lassoOverlay.rotateSelectionBy(90f)
            refreshLassoActionBarOnEink()
        }
        binding.btnLassoFlipH.setOnClickListener {
            binding.lassoOverlay.flipSelection(horizontal = true)
            refreshLassoActionBarOnEink()
        }
        binding.btnLassoFlipV.setOnClickListener {
            binding.lassoOverlay.flipSelection(horizontal = false)
            refreshLassoActionBarOnEink()
        }
        binding.btnLassoCut.setOnClickListener {
            if (binding.lassoOverlay.cutSelectionToClipboard()) {
                Toast.makeText(
                    this,
                    "Cut ${LassoClipboard.summary()} — tap Paste on any page or notebook",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        binding.btnLassoDuplicate.setOnClickListener {
            binding.lassoOverlay.duplicateSelection { srcFile ->
                repository.copyImageToStorage(srcFile)
            }
            refreshLassoActionBarOnEink()
        }
        binding.btnLassoCopy.setOnClickListener {
            if (binding.lassoOverlay.copySelectionToClipboard()) {
                binding.btnLassoPaste.visibility = View.VISIBLE
                refreshLassoActionBarOnEink()
                Toast.makeText(
                    this,
                    "Copied ${LassoClipboard.summary()} — tap Paste on any page or notebook",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        binding.btnLassoPaste.setOnClickListener {
            pasteLassoClipboard()
        }
        binding.btnLassoDelete.setOnClickListener {
            binding.lassoOverlay.deleteSelection()
        }
        binding.btnLassoDone.setOnClickListener { exitLassoMode() }

        binding.lassoOverlay.saveTransformedBitmap = { bmp ->
            runCatching { repository.saveBitmapToImageStorage(bmp) }.getOrNull()
        }

        binding.lassoOverlay.onSelectionChanged = { summary ->
            updateLassoActionBar(summary)
        }
        binding.lassoOverlay.onDragActiveChanged = { dragging ->
            if (lassoMode) {
                if (dragging) {
                    if (binding.lassoActionBar.visibility == View.VISIBLE) {
                        binding.lassoActionBar.visibility = View.INVISIBLE
                    }
                } else {
                    val summary = binding.lassoOverlay.getSelectionSummary()
                    updateLassoActionBar(summary)
                }
            }
        }
        binding.lassoOverlay.onDeselectedToDrawLoop = {
            if (lassoMode) {
                if (lassoAutoEnteredFromShape) {
                    // User was in normal Pen mode when Auto-Shape preselected the shape;
                    // deleting or deselecting it should return straight to Pen mode, not stay in Lasso!
                    exitLassoMode()
                } else if (activeLassoInputMode == LassoOverlayView.LassoInputMode.FREEHAND) {
                    armHardwareLassoDash()
                } else {
                    disarmHardwareLassoDashAndPauseRaw()
                    binding.lassoOverlay.setInputMode(activeLassoInputMode)
                }
            }
        }
        binding.lassoOverlay.onOutsideTapExitToNormal = {
            if (lassoMode) {
                exitLassoMode()
            }
        }
        binding.lassoOverlay.onFingerFreehandLoopStarted = {
            if (lassoMode) {
                disarmHardwareLassoDashAndPauseRaw()
            }
        }
        binding.lassoOverlay.onFingerLassoLoopCompleted = { touchPointList ->
            onHardwareLassoLoopCompleted(touchPointList)
        }
        binding.lassoOverlay.onFingerLassoLoopCancelled = {
            if (lassoMode &&
                activeLassoInputMode == LassoOverlayView.LassoInputMode.FREEHAND &&
                !binding.lassoOverlay.hasActiveSelection()
            ) {
                penManager.createObservable()
                    .map { pm ->
                        pm.clearHardwareRawOverlay()
                        pm.renderToScreen()
                        pm
                    }
                    .subscribe({
                        mainHandler.post {
                            if (lassoMode &&
                                activeLassoInputMode == LassoOverlayView.LassoInputMode.FREEHAND &&
                                !binding.lassoOverlay.hasActiveSelection() &&
                                !binding.lassoOverlay.isDrawingFreehandFingerLoop()
                            ) {
                                armHardwareLassoDash()
                            }
                        }
                    }, { it.printStackTrace() })
            }
        }
        binding.lassoOverlay.onPushSpaceCompleted = { movedCount, deltaPageY ->
            if (movedCount <= 0) {
                Toast.makeText(this, "No strokes or images below that line", Toast.LENGTH_SHORT).show()
            } else {
                val label = com.notesalternative.app.model.LassoTransformMath.formatPushSpaceDeltaLabel(deltaPageY)
                val verb = if (deltaPageY >= 0f) "Inserted" else "Closed"
                Toast.makeText(this, "$verb space ($label)", Toast.LENGTH_SHORT).show()
            }
        }
        binding.lassoOverlay.attachDragGhostView(binding.lassoDragGhost)
        binding.lassoOverlay.attachHardwareDrawHostView(surfaceView)
        binding.lassoOverlay.onLiftSelectionFromSurface = { unselShapes, unselImgs, onLifted ->
            penManager.createObservable()
                .map { pm ->
                    pm.liftSelectedOffSurface(unselShapes, unselImgs)
                    pm
                }
                .subscribe({
                    mainHandler.post { onLifted() }
                }, {
                    it.printStackTrace()
                    mainHandler.post { onLifted() }
                })
        }
        binding.lassoOverlay.onRestoreSurfaceAfterNoOpDrag = { onRestored ->
            penManager.createObservable()
                .map { pm ->
                    pm.renderToScreen()
                    pm
                }
                .subscribe({
                    mainHandler.post {
                        onRestored()
                        runPostMotionDeghostCleanup()
                    }
                }, {
                    it.printStackTrace()
                    mainHandler.post {
                        onRestored()
                        runCatching { EpdController.clearTransientUpdate(true) }
                    }
                })
        }
        binding.lassoOverlay.onMutationCommitted = { updatedShapes, updatedImages, shapesChanged, deletedImages ->
            val onTop = penManager.isActiveInputOnTopPane
            val targetNb = if (onTop) splitNotebook else notebook
            if (onTop) {
                splitPageImages = updatedImages.toMutableList()
            } else {
                notebookModifiedThisSession = true
                currentPageImages = updatedImages.toMutableList()
            }
            if (targetNb != null) {
                val isCont = !onTop && isContinuousNotebook
                val a4H = penManager.continuousA4PageHeight
                val pagesSnap = pages.toList()
                ioExecutor.execute {
                    for (del in deletedImages) {
                        repository.deletePageImage(targetNb.id, del)
                    }
                    for (img in updatedImages) {
                        val toPersist = if (isCont && pagesSnap.isNotEmpty()) {
                            val pIdx = ContinuousPageMapper.pageIndexForVirtualY(img.y + img.height * 0.5f, a4H, pagesSnap.size)
                            val targetPageId = pagesSnap[pIdx].id
                            img.copy(
                                pageId = targetPageId,
                                y = ContinuousPageMapper.virtualToLocalY(img.y, pIdx, a4H),
                            )
                        } else {
                            img
                        }
                        repository.upsertPageImage(targetNb.id, toPersist)
                    }
                }
            }
            penManager.createObservable()
                .map { pm ->
                    pm.applyLassoMutationAndRender(updatedShapes, updatedImages, shapesChanged)
                    pm
                }
                .subscribe({
                    mainHandler.post {
                        binding.lassoOverlay.finishFloatingDragCleanup()
                        runPostMotionDeghostCleanup(surfaceAlreadyUpdated = true)
                    }
                }, {
                    it.printStackTrace()
                    mainHandler.post {
                        binding.lassoOverlay.finishFloatingDragCleanup()
                        runCatching { EpdController.clearTransientUpdate(true) }
                    }
                })
        }
    }

    // ---- Customizable Top Bar & Dynamic Multi-Pen Slots ----

    private fun rebuildPenSlotsUi() {
        binding.penSlotsContainer.removeAllViews()
        penSlotViews.clear()

        if (toolbarConfig.penSlots.none { it.id == activePenSlotId }) {
            val fallback = toolbarConfig.penSlots.first()
            activePenSlotId = fallback.id
            applyPenSlotToBundle(fallback)
        }

        for (slot in toolbarConfig.penSlots) {
            val itemBinding = ItemTopBarPenSlotBinding.inflate(layoutInflater, binding.penSlotsContainer, false)
            val shapeMeta = ShapeType.find(slot.shapeType)
            itemBinding.slotIcon.setImageResource(shapeMeta.iconResId)
            val widthBadge = ToolbarConfig.formatWidthBadge(slot.widthMm)
            itemBinding.slotWidth.text = if (com.notesalternative.app.pen.data.ShapeTexture.isDashed(slot.texture)) {
                "$widthBadge┄"
            } else {
                widthBadge
            }
            itemBinding.slotRoot.contentDescription = ToolbarConfig.slotSummary(slot)
            itemBinding.slotRoot.setOnClickListener { selectPenSlot(slot, it) }
            itemBinding.slotRoot.setOnLongClickListener {
                showPenSlotContextMenu(slot, it)
                true
            }
            binding.penSlotsContainer.addView(itemBinding.root)
            penSlotViews[slot.id] = itemBinding
        }

        val undoVis = if (toolbarConfig.showUndoRedo) View.VISIBLE else View.GONE
        binding.btnUndo.visibility = undoVis
        binding.btnRedo.visibility = undoVis
        binding.dividerUndo.visibility = undoVis
        binding.toolLasso.visibility = if (toolbarConfig.showLasso) View.VISIBLE else View.GONE
        binding.btnInsertImage.visibility = if (toolbarConfig.showImage) View.VISIBLE else View.GONE
        binding.btnPdfSnip.visibility = if (toolbarConfig.showSnip) View.VISIBLE else View.GONE
        binding.btnPalmLock.visibility = if (toolbarConfig.showPalmLock) View.VISIBLE else View.GONE
        binding.btnRefresh.visibility = if (toolbarConfig.showRefresh) View.VISIBLE else View.GONE

        BasePopup.applyDuModeRecursively(binding.penSlotsContainer)
        syncToolButtons()
    }

    private fun selectPenSlot(slot: PenSlot, anchor: View) {
        val wasInStudyTape = studyTapeMode
        val wasInLasso = lassoMode
        val wasErasing = penBundle.isErasing
        val elapsed = SystemClock.uptimeMillis() - lastPenSwitchUptimeMs

        when (
            ToolbarConfig.resolvePenSlotTap(
                tappedSlotId = slot.id,
                activePenSlotId = activePenSlotId,
                wasInLasso = wasInLasso,
                wasInStudyTape = wasInStudyTape,
                wasErasing = wasErasing,
                elapsedSinceSwitchMs = elapsed,
            )
        ) {
            ToolbarConfig.Companion.ToolTapDecision.OPEN_SETTINGS -> {
                showPenSettingPopup(anchor)
                return
            }
            ToolbarConfig.Companion.ToolTapDecision.IGNORE_DEBOUNCE -> return
            ToolbarConfig.Companion.ToolTapDecision.SWITCH_TOOL -> Unit
        }

        lastPenSwitchUptimeMs = SystemClock.uptimeMillis()
        if (activePenSlotId != slot.id) {
            previousPenSlotId = activePenSlotId
        }
        activePenSlotId = slot.id
        penBundle.isErasing = false
        applyPenSlotToBundle(slot)
        saveUserPrefs()

        if (wasInStudyTape) {
            exitStudyTapeMode()
            return
        }
        if (wasInLasso) {
            exitLassoMode()
            return
        }

        if (wasErasing) {
            syncToolButtons(invalidateEink = false)
            applyToolSwitch()
            refreshSideRailOnEink(binding.sideRail)
        } else {
            // Mutate Side Rail slot highlights ONLY AFTER SurfaceFlinger transitions to toPause
            // so View.invalidate() never races the 25ms VSync clock ahead of DU partial refresh!
            penManager.createObservable()
                .map { pm ->
                    pm.setRawDrawingRenderEnabled(false)
                    pm
                }
                .subscribe({
                    mainHandler.post {
                        syncToolButtons(invalidateEink = false)
                        refreshSideRailOnEink(binding.penSlotsContainer)
                        mainHandler.postDelayed({
                            if (!lassoMode && !penBundle.isErasing && isWindowClearForRawInput() &&
                                activePopup?.isShowing != true
                            ) {
                                runOnPenThread { pm -> pm.applyErasePenParams() }
                            }
                        }, 55L)
                    }
                }, { it.printStackTrace() })
        }
    }

    private fun showPenSlotContextMenu(slot: PenSlot, anchor: View) {
        val idx = toolbarConfig.penSlots.indexOfFirst { it.id == slot.id }
        val actions = mutableListOf(
            EditorialSheetHelper.SheetAction(
                title = "Edit Pen Style & Width",
                subtitle = "Change brush type, tip width, and color",
            ) {
                activePenSlotId = slot.id
                penBundle.isErasing = false
                applyPenSlotToBundle(slot)
                saveUserPrefs()
                syncToolButtons()
                runOnPenThread { it.applyErasePenParams() }
                mainHandler.postDelayed({ showPenSettingPopup(anchor) }, 120L)
            },
            EditorialSheetHelper.SheetAction(
                title = "Duplicate This Pen Slot",
                subtitle = "Create a second independent preset of this pen",
            ) {
                val res = toolbarConfig.duplicatePenSlot(slot.id)
                if (res != null) {
                    toolbarConfig = res.first
                    activePenSlotId = res.second.id
                    penBundle.isErasing = false
                    applyPenSlotToBundle(res.second)
                    saveUserPrefs()
                    rebuildPenSlotsUi()
                    runOnPenThread { it.applyErasePenParams() }
                    Toast.makeText(this, "Added duplicate pen slot", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Maximum ${ToolbarConfig.MAX_PEN_SLOTS} pen slots reached", Toast.LENGTH_SHORT).show()
                }
            },
        )
        if (idx > 0) {
            actions += EditorialSheetHelper.SheetAction(title = "Move Up") {
                toolbarConfig = toolbarConfig.movePenSlot(slot.id, -1)
                saveUserPrefs()
                rebuildPenSlotsUi()
            }
        }
        if (idx >= 0 && idx < toolbarConfig.penSlots.lastIndex) {
            actions += EditorialSheetHelper.SheetAction(title = "Move Down") {
                toolbarConfig = toolbarConfig.movePenSlot(slot.id, 1)
                saveUserPrefs()
                rebuildPenSlotsUi()
            }
        }
        if (toolbarConfig.penSlots.size > 1) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Remove from Side Rail",
                destructive = true,
            ) {
                toolbarConfig = toolbarConfig.removePenSlot(slot.id)
                val active = toolbarConfig.findSlot(activePenSlotId)
                activePenSlotId = active.id
                applyPenSlotToBundle(active)
                saveUserPrefs()
                rebuildPenSlotsUi()
                runOnPenThread { it.applyErasePenParams() }
            }
        }
        actions += EditorialSheetHelper.SheetAction(
            title = "Customize Side Rail...",
            subtitle = "Add pens, reorder, or toggle utility buttons",
        ) { showCustomizeTopBarDialog() }

        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = ToolbarConfig.slotSummary(slot),
                subtitle = "Pen Slot Options",
                actions = actions,
                closeText = "Close",
            ),
        )
    }

    private fun showCustomizeTopBarDialog() {
        val actions = listOf(
            EditorialSheetHelper.SheetAction(
                title = "+ Add Pen Slot",
                subtitle = "Add another pen (supports multiple presets of the same type)",
                badge = "${toolbarConfig.penSlots.size}/${ToolbarConfig.MAX_PEN_SLOTS}",
            ) { showAddPenSlotDialog() },
            EditorialSheetHelper.SheetAction(
                title = "Manage & Reorder Pens",
                subtitle = "Drag & drop to reorder, edit, duplicate, or remove pen slots",
            ) { showManagePenSlotsDialog() },
            EditorialSheetHelper.SheetAction(
                title = "Show / Hide Utility Buttons",
                subtitle = "Toggle Undo/Redo, Lasso, Image, Snip, Palm Lock, Refresh",
            ) { showToggleToolbarButtonsDialog() },
            EditorialSheetHelper.SheetAction(
                title = "Reset Side Rail to Default",
                subtitle = "Restore default pen set and utility buttons",
                destructive = true,
            ) {
                toolbarConfig = ToolbarConfig.defaultConfig()
                val first = toolbarConfig.penSlots.first()
                activePenSlotId = first.id
                penBundle.isErasing = false
                applyPenSlotToBundle(first)
                saveUserPrefs()
                rebuildPenSlotsUi()
                runOnPenThread { it.applyErasePenParams() }
                Toast.makeText(this, "Side Rail reset to default", Toast.LENGTH_SHORT).show()
            },
        )
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = "Customize Side Rail",
                subtitle = "Tailor your pens and tools on the vertical rail",
                actions = actions,
                closeText = "Done",
            ),
        )
    }

    private fun showAddPenSlotDialog() {
        if (toolbarConfig.penSlots.size >= ToolbarConfig.MAX_PEN_SLOTS) {
            Toast.makeText(this, "Maximum ${ToolbarConfig.MAX_PEN_SLOTS} pen slots reached", Toast.LENGTH_SHORT).show()
            return
        }
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildAddPenSheetDialog(
                activity = this,
                currentSlotCount = toolbarConfig.penSlots.size,
                maxSlots = ToolbarConfig.MAX_PEN_SLOTS,
                onOpenReorder = { showManagePenSlotsDialog() },
            ) { shapeType, widthMm, color, texture ->
                val (updated, created) = toolbarConfig.addPenSlot(
                    shapeType = shapeType,
                    widthMm = widthMm,
                    color = color,
                    texture = texture,
                )
                toolbarConfig = updated
                lastPenSwitchUptimeMs = SystemClock.uptimeMillis()
                activePenSlotId = created.id
                penBundle.isErasing = false
                applyPenSlotToBundle(created)
                saveUserPrefs()
                rebuildPenSlotsUi()
                runOnPenThread { it.applyErasePenParams() }
                Toast.makeText(this, "Added ${ToolbarConfig.slotSummary(created)}", Toast.LENGTH_SHORT).show()
            },
        )
    }

    private fun showManagePenSlotsDialog() {
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildManagePenSlotsSheetDialog(
                activity = this,
                initialSlots = toolbarConfig.penSlots,
                activeSlotId = activePenSlotId,
                maxSlots = ToolbarConfig.MAX_PEN_SLOTS,
                onOrderChanged = { reordered ->
                    toolbarConfig = toolbarConfig.copy(penSlots = reordered)
                    saveUserPrefs()
                    rebuildPenSlotsUi()
                },
                onEditSlot = { slot ->
                    activePenSlotId = slot.id
                    penBundle.isErasing = false
                    applyPenSlotToBundle(slot)
                    saveUserPrefs()
                    syncToolButtons()
                    runOnPenThread { it.applyErasePenParams() }
                    val anchor = penSlotViews[slot.id]?.root ?: binding.btnCustomizeToolbar
                    mainHandler.postDelayed({ showPenSettingPopup(anchor) }, 120L)
                },
                onDuplicateSlot = { slot ->
                    val res = toolbarConfig.duplicatePenSlot(slot.id)
                    if (res != null) {
                        toolbarConfig = res.first
                        saveUserPrefs()
                        rebuildPenSlotsUi()
                        res.second
                    } else {
                        null
                    }
                },
                onRemoveSlot = { slot ->
                    if (toolbarConfig.penSlots.size > 1) {
                        toolbarConfig = toolbarConfig.removePenSlot(slot.id)
                        val active = toolbarConfig.findSlot(activePenSlotId)
                        activePenSlotId = active.id
                        applyPenSlotToBundle(active)
                        saveUserPrefs()
                        rebuildPenSlotsUi()
                        runOnPenThread { it.applyErasePenParams() }
                        true
                    } else {
                        false
                    }
                },
                onAddPen = { showAddPenSlotDialog() },
            ),
        )
    }

    private fun showToggleToolbarButtonsDialog() {
        val items = listOf(
            "Undo / Redo" to toolbarConfig.showUndoRedo,
            "Lasso Tool" to toolbarConfig.showLasso,
            "Insert Image" to toolbarConfig.showImage,
            "Partial Screenshot / Snip" to toolbarConfig.showSnip,
            "Palm Lock" to toolbarConfig.showPalmLock,
            "Full Refresh" to toolbarConfig.showRefresh,
        )
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildMultiChoiceSheetDialog(
                activity = this,
                title = "Side Rail Utility Buttons",
                subtitle = "Toggle which buttons stay visible on your rail",
                items = items,
                saveText = "Save",
            ) { checked ->
                toolbarConfig = toolbarConfig.copy(
                    showUndoRedo = checked[0],
                    showLasso = checked[1],
                    showImage = checked[2],
                    showSnip = checked[3],
                    showPalmLock = checked[4],
                    showRefresh = checked[5],
                )
                saveUserPrefs()
                rebuildPenSlotsUi()
            },
        )
    }

    private fun computePhysicalDisplaySizePx(): Pair<Int, Int> {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = applicationContext.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    /**
     * Option 4: Exact ISO 216 A4 Page (1754x2480 on Go 10.3) + fixed physical-width vertical Side Rail.
     * Width is derived from physical display pixels so UI Scale and Zen Fullscreen NEVER resize or shift the page!
     */
    private fun applySideRailLayout(reattachSurface: Boolean) {
        val (physW, physH) = computePhysicalDisplaySizePx()
        val metrics = A4RailGeometry.computeMetrics(physW, physH)
        val railLp = (binding.sideRail.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(metrics.railWidthPx, LinearLayout.LayoutParams.MATCH_PARENT)
        if (railLp.width != metrics.railWidthPx) {
            railLp.width = metrics.railWidthPx
            binding.sideRail.layoutParams = railLp
        }

        val targetIndex = if (sideRailOnRight) 1 else 0
        if (binding.editorRoot.indexOfChild(binding.sideRail) != targetIndex) {
            binding.editorRoot.removeView(binding.sideRail)
            binding.editorRoot.addView(binding.sideRail, targetIndex)
        }

        binding.sideRailDividerLeft.visibility = if (sideRailOnRight) View.VISIBLE else View.GONE
        binding.sideRailDividerRight.visibility = if (sideRailOnRight) View.GONE else View.VISIBLE
        updateSideRailGestureExclusion()

        (binding.topStatusCluster.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val targetGravity = Gravity.TOP or if (sideRailOnRight) Gravity.START else Gravity.END
            if (lp.gravity != targetGravity) {
                lp.gravity = targetGravity
                binding.topStatusCluster.layoutParams = lp
            }
        }
        (binding.btnExitZen.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val targetGravity = Gravity.TOP or if (sideRailOnRight) Gravity.END else Gravity.START
            if (lp.gravity != targetGravity) {
                lp.gravity = targetGravity
                binding.btnExitZen.layoutParams = lp
            }
        }

        if (reattachSurface) {
            binding.surfaceView.post {
                syncFloatingOverlayPositions()
                requestAttachNoteView()
                refreshTopBarOnEink()
            }
        }
    }

    private fun updateSideRailGestureExclusion() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return
        val rail = binding.sideRail
        val w = rail.width
        val h = rail.height
        if (w <= 0 || h <= 0) return
        val dp = resources.displayMetrics.density
        // Exclude top 180dp of Side Rail from Android left/right edge-back system gestures so
        // tilted EMR stylus taps on Back / Page Counter / Undo / Redo are never swallowed.
        val exclH = (180f * dp).toInt().coerceAtMost(h)
        runCatching {
            rail.systemGestureExclusionRects = listOf(Rect(0, 0, w, exclH))
        }
    }

    /**
     * Makes the top-corner Back button on the Side Rail rock-solid for tilted EMR styluses
     * (e.g. LAMY AL-star EMR on Boox Go 10.3), compensating for bezel coil-parallax and lift-off
     * drift AND forwarding edge-divider hits right beside Back (`y <= btnBack.bottom + 4dp`).
     */
    private fun installTiltedStylusBackButtonGuard() {
        val dp = resources.displayMetrics.density
        val guard = TiltedStylusTapGuard(
            stylusOutsetPx = 34f * dp,
            stylusMaxTravelPx = 48f * dp,
            fingerOutsetPx = 18f * dp,
            fingerMaxTravelPx = 28f * dp,
        )
        val backLoc = IntArray(2)
        val railLoc = IntArray(2)

        fun handleBackTouch(ev: MotionEvent, allowStartAnywhereOnView: Boolean): Boolean {
            val back = binding.btnBack
            back.getLocationOnScreen(backLoc)
            val bLeft = backLoc[0].toFloat()
            val bTop = backLoc[1].toFloat()
            val bRight = bLeft + back.width.toFloat()
            val bBottom = bTop + back.height.toFloat()

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!allowStartAnywhereOnView) {
                        binding.sideRail.getLocationOnScreen(railLoc)
                        val maxTopCornerY = (bBottom + 4f * dp).coerceAtLeast(railLoc[1] + 44f * dp)
                        if (ev.rawY > maxTopCornerY) return false
                    }
                    guard.onDown(
                        rawX = ev.rawX,
                        rawY = ev.rawY,
                        timeMs = ev.eventTime,
                        stylus = isStylusEvent(ev),
                        targetLeft = bLeft,
                        targetTop = bTop,
                        targetRight = bRight,
                        targetBottom = bBottom,
                    )
                    back.alpha = 0.45f
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!guard.isArmed) return false
                    val stillArmed = guard.onMove(ev.rawX, ev.rawY)
                    if (!stillArmed) {
                        back.alpha = 1f
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!guard.isArmed) return false
                    back.alpha = 1f
                    if (guard.onUp(ev.rawX, ev.rawY, ev.eventTime)) {
                        back.performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (!guard.isArmed) return false
                    back.alpha = 1f
                    guard.onCancel()
                    return true
                }
                else -> return guard.isArmed
            }
        }

        binding.btnBack.setOnTouchListener { _, ev ->
            handleBackTouch(ev, allowStartAnywhereOnView = true)
        }
        binding.sideRail.setOnTouchListener { _, ev ->
            handleBackTouch(ev, allowStartAnywhereOnView = false)
        }
        binding.sideRail.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateSideRailGestureExclusion()
        }
        binding.sideRail.post { updateSideRailGestureExclusion() }
    }

    private fun showRenameCurrentNotebookDialog() {
        val nb = notebook ?: return
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildInputSheetDialog(
                activity = this,
                title = "Rename Notebook",
                initialText = nb.title,
                hint = "Notebook title",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                confirmText = "Save",
            ) { raw ->
                val newTitle = raw.trim()
                if (newTitle.isNotEmpty() && newTitle != nb.title) {
                    repository.renameNotebook(nb.id, newTitle)
                    notebook = nb.copy(title = newTitle)
                    syncPageHeaderUi()
                }
            },
        )
    }

    private fun getTopDockBottomPx(): Int {
        // Side Rail sits alongside the A4 page (never overlaps the top of the sheet).
        return 0
    }

    private fun syncFloatingOverlayPositions() {
        val dp = resources.displayMetrics.density
        val splitVisible = binding.splitTopPane.visibility == View.VISIBLE
        (binding.splitTopPane.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != 0) {
                lp.topMargin = 0
                binding.splitTopPane.layoutParams = lp
            }
        }
        if (splitVisible && binding.splitBottomPane.visibility == View.VISIBLE && !isDraggingSplitDivider) {
            positionSplitBottomBarForRatio(splitPaneRatio)
        }
        val splitStripH = if (splitVisible) {
            getSplitTopBarHeightPx()
        } else {
            0
        }
        val actionBarTop = splitStripH + (8 * dp).toInt()
        if (binding.lassoActionBar.visibility == View.VISIBLE) {
            positionLassoActionBarNearSelection()
        } else {
            (binding.lassoActionBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                if (lp.topMargin != actionBarTop) {
                    lp.topMargin = actionBarTop
                    binding.lassoActionBar.layoutParams = lp
                }
            }
        }
        (binding.studyTapeBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != actionBarTop) {
                lp.topMargin = actionBarTop
                binding.studyTapeBar.layoutParams = lp
            }
        }
        (binding.topStatusCluster.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != actionBarTop) {
                lp.topMargin = actionBarTop
                binding.topStatusCluster.layoutParams = lp
            }
        }
    }

    private fun collectOverlayExcludeViews(): List<View> {
        val list = mutableListOf<View>()
        if (binding.splitTopPane.visibility == View.VISIBLE) {
            list += binding.splitTopPane
        }
        if (binding.splitBottomPane.visibility == View.VISIBLE) {
            list += binding.splitBottomPane
        }
        if (binding.studyTapeBar.visibility == View.VISIBLE) {
            list += binding.studyTapeBar
        }
        if (binding.btnJumpBack.visibility == View.VISIBLE) {
            list += binding.btnJumpBack
        }
        if (binding.btnZoomReset.visibility == View.VISIBLE) {
            list += binding.btnZoomReset
        }
        if (zenFullscreen && binding.btnExitZen.visibility == View.VISIBLE) {
            list += binding.btnExitZen
        }
        return list
    }

    private fun resetViewportTo100() {
        penManager.createObservable()
            .map { pm ->
                if (pm.isSplitModeEnabled) {
                    pm.commitViewportAndRender(true, ViewportState.IDENTITY, true)
                    pm.commitViewportAndRender(false, ViewportState.IDENTITY, true)
                } else {
                    pm.commitViewportAndRender(false, ViewportState.IDENTITY, true)
                }
                pm
            }
            .subscribe({
                mainHandler.post {
                    syncZoomPill(ViewportState.IDENTITY)
                    runPostMotionDeghostCleanup(
                        forceFullGc = true,
                        surfaceAlreadyUpdated = true,
                    ) {
                        if (studyTapeMode) {
                            armStudyTapeDash()
                        } else if (!lassoMode) {
                            resumeAfterToolSwitch()
                        }
                    }
                }
            }, { it.printStackTrace() })
    }

    private fun setZenFullscreen(enabled: Boolean) {
        if (zenFullscreen == enabled) return
        zenFullscreen = enabled
        // Keep Side Rail INVISIBLE (not GONE) so the exact ISO A4 SurfaceView (1754x2480) NEVER resizes or shifts!
        binding.sideRail.visibility = if (enabled) View.INVISIBLE else View.VISIBLE
        binding.btnExitZen.visibility = if (enabled) View.VISIBLE else View.GONE
        syncFloatingOverlayPositions()
        FullscreenHelper.applyFullscreen(this)
        binding.surfaceViewRoot.post {
            val excludes = collectOverlayExcludeViews()
            runOnPenThread { pm ->
                pm.setExcludeRectViews(excludes)
                pm.renderToScreen()
            }
            if (splitNotebook != null) {
                loadSplitTopPageIntoCanvas()
            }
            runCatching { EpdController.invalidate(binding.editorFrameRoot, UpdateMode.DU) }
        }
    }

    private fun selectEraserTool() {
        if (lassoMode) exitLassoMode()
        penBundle.isErasing = true
        penBundle.currentEraseType = penBundle.lastEraseType
        syncToolButtons()
        applyToolSwitch()
    }

    private fun showPopupBesideSideRail(popup: BasePopup, anchor: View) {
        val (screenW, screenH) = computePhysicalDisplaySizePx()
        val gapPx = (10 * resources.displayMetrics.density).toInt()
        val edgePadPx = (14 * resources.displayMetrics.density).toInt()

        val desiredW = popup.width.takeIf { it > 0 }
            ?: resources.getDimensionPixelSize(R.dimen.pen_popup_size)
        val content = popup.contentView
        content.measure(
            View.MeasureSpec.makeMeasureSpec(desiredW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH - edgePadPx * 2, View.MeasureSpec.AT_MOST),
        )
        val popW = content.measuredWidth.takeIf { it > 0 } ?: desiredW
        val popH = content.measuredHeight.takeIf { it > 0 } ?: (420 * resources.displayMetrics.density).toInt()

        val railLoc = IntArray(2)
        binding.sideRail.getLocationInWindow(railLoc)
        val anchorLoc = IntArray(2)
        anchor.getLocationInWindow(anchorLoc)

        val rawX = if (sideRailOnRight) {
            railLoc[0] - popW - gapPx
        } else {
            railLoc[0] + binding.sideRail.width + gapPx
        }
        val x = rawX.coerceIn(edgePadPx, (screenW - popW - edgePadPx).coerceAtLeast(edgePadPx))
        val anchorCenterY = anchorLoc[1] + anchor.height / 2
        val y = (anchorCenterY - popH / 2).coerceIn(edgePadPx, (screenH - popH - edgePadPx).coerceAtLeast(edgePadPx))
        activePopup?.takeIf { it.isShowing }?.dismiss()
        activePopup = popup
        popup.showAtLocation(binding.editorFrameRoot, Gravity.TOP or Gravity.START, x, y)
    }

    private fun showPenSettingPopup(anchor: View) {
        val canDelete = toolbarConfig.penSlots.size > 1
        val popup = PenSettingPopup(this)
            .setOnChanged {
                toolbarConfig = toolbarConfig.updatePenSlot(
                    slotId = activePenSlotId,
                    shapeType = penBundle.currentShapeType,
                    widthMm = penBundle.currentStrokeWidth,
                    color = penBundle.currentStrokeColor,
                    texture = penBundle.currentTexture,
                )
                saveUserPrefs()
                rebuildPenSlotsUi()
            }
            .setOnDeletePen(canDelete) {
                deleteActivePenSlot()
            }
        showPopupBesideSideRail(popup, anchor)
    }

    private fun deleteActivePenSlot() {
        val updated = toolbarConfig.removePenSlot(activePenSlotId)
        if (updated.penSlots.size == toolbarConfig.penSlots.size) return
        toolbarConfig = updated
        val nextActive = toolbarConfig.penSlots.first()
        activePenSlotId = nextActive.id
        penBundle.isErasing = false
        applyPenSlotToBundle(nextActive)
        saveUserPrefs()
        rebuildPenSlotsUi()
        applyToolSwitch()
        Toast.makeText(this, "Pen removed from Side Rail", Toast.LENGTH_SHORT).show()
    }

    private fun showEraseSettingPopup(anchor: View) {
        val popup = EraseSettingPopup(this)
            .setPenBundle(penBundle)
            .setOnChanged {
                syncToolButtons()
                if (penBundle.isEraseTool) {
                    applyToolSwitch()
                } else {
                    refreshScreen()
                }
            }
        showPopupBesideSideRail(popup, anchor)
    }

    private fun showLassoQuickPopup(anchor: View) {
        val targetTop = penManager.isSplitModeEnabled && lastEditedTopPane
        val activeImages = if (targetTop) splitPageImages else currentPageImages
        val unlockedImageCount = activeImages.count { !it.locked }
        penManager.createObservable()
            .map { pm ->
                pm.isActiveInputOnTopPane = targetTop
                pm.snapshotActiveShapesForLasso().count { !it.isTransparent }
            }
            .subscribe({ strokeCount ->
                mainHandler.post {
                    if (isFinishing || isDestroyed || !lassoMode) return@post
                    val popup = LassoQuickPopup(
                        context = this,
                        activeMode = activeLassoInputMode,
                        strokeCount = strokeCount,
                        unlockedImageCount = unlockedImageCount,
                        hasClipboard = LassoClipboard.hasContent(),
                        onModeSelected = { chosen -> switchActiveLassoInputMode(chosen) },
                        onSelectAll = { selectAllInActiveLasso(includeStrokes = true, includeImages = true) },
                        onSelectInkOnly = { selectAllInActiveLasso(includeStrokes = true, includeImages = false) },
                        onSelectImagesOnly = { selectAllInActiveLasso(includeStrokes = false, includeImages = true) },
                        onPasteClipboard = { pasteLassoClipboard() },
                        onExitLasso = { exitLassoMode() },
                    )
                    showPopupBesideSideRail(popup, anchor)
                }
            }, { it.printStackTrace() })
    }

    private fun switchActiveLassoInputMode(mode: LassoOverlayView.LassoInputMode) {
        if (!lassoMode) return
        activeLassoInputMode = mode
        if (mode == LassoOverlayView.LassoInputMode.FREEHAND ||
            mode == LassoOverlayView.LassoInputMode.RECTANGLE
        ) {
            preferredLassoInputMode = mode
        }
        val targetTop = penManager.isSplitModeEnabled && lastEditedTopPane
        penManager.isActiveInputOnTopPane = targetTop
        penManager.createObservable()
            .map { pm ->
                pm.isActiveInputOnTopPane = targetTop
                pm.snapshotActiveShapesForLasso()
            }
            .subscribe({ shapes ->
                mainHandler.post {
                    if (!lassoMode || isFinishing || isDestroyed) return@post
                    val activeImages = if (targetTop) splitPageImages else currentPageImages
                    binding.lassoOverlay.setInputMode(mode)
                    binding.lassoOverlay.loadPageData(
                        shapes = shapes,
                        images = activeImages,
                        currentViewport = penManager.getViewportState(targetTop),
                        preselectImageId = null,
                        paneTopY = penManager.getPaneTopY(targetTop).toFloat(),
                    )
                    if (mode == LassoOverlayView.LassoInputMode.FREEHAND) {
                        armHardwareLassoDash()
                    } else {
                        disarmHardwareLassoDashAndPauseRaw()
                        binding.lassoOverlay.visibility = View.VISIBLE
                        binding.lassoOverlay.invalidate()
                        refreshLassoActionBarOnEink()
                    }
                }
            }, { it.printStackTrace() })
    }

    private fun selectAllInActiveLasso(includeStrokes: Boolean, includeImages: Boolean) {
        if (!lassoMode) return
        val targetTop = penManager.isSplitModeEnabled && lastEditedTopPane
        penManager.isActiveInputOnTopPane = targetTop
        penManager.createObservable()
            .map { pm ->
                pm.isActiveInputOnTopPane = targetTop
                pm.snapshotActiveShapesForLasso()
            }
            .subscribe({ shapes ->
                mainHandler.post {
                    if (!lassoMode || isFinishing || isDestroyed) return@post
                    val activeImages = if (targetTop) splitPageImages else currentPageImages
                    binding.lassoOverlay.loadPageData(
                        shapes = shapes,
                        images = activeImages,
                        currentViewport = penManager.getViewportState(targetTop),
                        preselectImageId = null,
                        paneTopY = penManager.getPaneTopY(targetTop).toFloat(),
                    )
                    val summary = binding.lassoOverlay.selectAllOnPage(
                        includeStrokes = includeStrokes,
                        includeImages = includeImages,
                    )
                    if (summary.isEmpty) {
                        Toast.makeText(this, "Nothing to select on this page", Toast.LENGTH_SHORT).show()
                        armHardwareLassoDash()
                    } else {
                        disarmHardwareLassoDashAndPauseRaw()
                        binding.lassoOverlay.invalidate()
                        refreshLassoActionBarOnEink()
                    }
                }
            }, { it.printStackTrace() })
    }

    // ---- Unified Hardware-Speed Lasso Mode (Strokes + Images: Move, Resize, Crop, Recolor, Duplicate, Copy/Paste, Delete) ----

    private fun enterLassoMode(preselectImageId: String?, forceTopPane: Boolean? = null) {
        if (studyTapeMode) exitStudyTapeMode()
        pendingAutoShapeLassoGen++
        awaitingAutoShapeLasso = false
        lassoAutoEnteredFromShape = false
        lassoMode = true
        activeLassoInputMode = preferredLassoInputMode
        binding.lassoOverlay.clearStylusCooldownForFingerEntry()
        binding.lassoOverlay.setInputMode(activeLassoInputMode)
        val targetTop = forceTopPane ?: (penManager.isSplitModeEnabled && lastEditedTopPane && preselectImageId == null)
        penManager.isActiveInputOnTopPane = targetTop
        // Position floating Lasso bar cleanly below topBar + splitTopPane
        syncFloatingOverlayPositions()
        syncToolButtons()
        penManager.createObservable()
            .map { pm -> pm.snapshotActiveShapesForLasso() }
            .subscribe({ shapes ->
                mainHandler.post {
                    if (!lassoMode) return@post
                    val activeImages = if (targetTop) splitPageImages else currentPageImages
                    binding.lassoOverlay.loadPageData(
                        shapes = shapes,
                        images = activeImages,
                        currentViewport = penManager.getViewportState(targetTop),
                        preselectImageId = preselectImageId,
                        paneTopY = penManager.getPaneTopY(targetTop).toFloat(),
                    )
                    if (preselectImageId != null || activeLassoInputMode != LassoOverlayView.LassoInputMode.FREEHAND) {
                        disarmHardwareLassoDashAndPauseRaw()
                        binding.lassoOverlay.invalidate()
                    } else {
                        binding.surfaceViewRoot.post {
                            if (lassoMode && binding.lassoOverlay.visibility != View.VISIBLE) {
                                armHardwareLassoDash()
                            }
                        }
                    }
                    refreshLassoActionBarOnEink()
                }
            }, { it.printStackTrace() })
    }

    /**
     * Enters Lasso mode with [targetShape] preselected synchronously using an already-committed
     * [shapesSnapshot] so zero extra worker hops or intermediate screen refreshes occur between
     * lifting a Hold-to-Snap shape and displaying its Lasso selection box + action bar.
     */
    private fun enterLassoModeWithPreselectedShapeAtomic(
        targetShape: com.notesalternative.app.pen.shape.Shape,
        shapesSnapshot: List<com.notesalternative.app.pen.shape.Shape>,
        targetTopPane: Boolean,
        expectedGen: Int,
        hideLiveShapeOverlay: Boolean,
    ) {
        awaitingAutoShapeLasso = false
        if (expectedGen != pendingAutoShapeLassoGen || studyTapeMode || isFinishing || isDestroyed) {
            if (hideLiveShapeOverlay) {
                binding.interactiveShapeOverlay.cancelAndHide()
                runCatching { EpdController.clearTransientUpdate(false) }
            }
            runOnPenThread { pm -> pm.renderToScreenWithMode(UpdateMode.REGAL) }
            if (!lassoMode) resumeAfterToolSwitch()
            return
        }
        val targetIdx = shapesSnapshot.indexOfLast { it === targetShape }
            .takeIf { it >= 0 }
            ?: shapesSnapshot.lastIndex
        if (targetIdx !in shapesSnapshot.indices) {
            if (hideLiveShapeOverlay) {
                binding.interactiveShapeOverlay.cancelAndHide()
                runCatching { EpdController.clearTransientUpdate(false) }
            }
            runOnPenThread { pm -> pm.renderToScreenWithMode(UpdateMode.REGAL) }
            exitLassoMode()
            return
        }

        // Exit transient A2 silently (refresh = false -> ZERO flash!) before staging the final
        // Lasso selection box, action bar, and crisp Regal SurfaceView frame all on the same VSync.
        if (hideLiveShapeOverlay) {
            runCatching { EpdController.clearTransientUpdate(false) }
        }
        lassoMode = true
        lassoAutoEnteredFromShape = true
        activeLassoInputMode = LassoOverlayView.LassoInputMode.FREEHAND
        drawEraseHandler?.setLassoDashMode(false)
        binding.lassoOverlay.setInputMode(LassoOverlayView.LassoInputMode.FREEHAND)
        penManager.isActiveInputOnTopPane = targetTopPane
        syncFloatingOverlayPositions()
        syncToolButtons(invalidateEink = false)

        val activeImages = if (targetTopPane) splitPageImages else currentPageImages
        suppressLassoActionBarEinkRefresh = true
        try {
            binding.lassoOverlay.loadPageData(
                shapes = shapesSnapshot,
                images = activeImages,
                currentViewport = penManager.getViewportState(targetTopPane),
                preselectImageId = null,
                paneTopY = penManager.getPaneTopY(targetTopPane).toFloat(),
                preselectShapeIndex = targetIdx,
            )
        } finally {
            suppressLassoActionBarEinkRefresh = false
        }
        if (hideLiveShapeOverlay) {
            binding.interactiveShapeOverlay.cancelAndHide()
        }

        // Blit the already-rendered crisp 300 PPI offscreen bitmap to SurfaceView using flashless
        // Carta 1200 REGAL in lockstep with the newly visible Lasso overlay + action bar.
        runOnPenThread { pm ->
            pm.renderToScreenWithMode(UpdateMode.REGAL)
        }
        runCatching { EpdController.invalidate(binding.surfaceViewRoot, UpdateMode.REGAL) }
        refreshSideRailOnEink(binding.sideRail)
    }

    private fun armHardwareLassoDash() {
        if (!lassoMode) return
        binding.lassoOverlay.visibility = View.GONE
        drawEraseHandler?.setLassoDashMode(true)
        val excludes = computeLassoExcludeRects()
        runOnPenThread { pm ->
            pm.applyLassoDashParams(excludes)
        }
        refreshLassoActionBarOnEink()
    }

    private fun disarmHardwareLassoDashAndPauseRaw() {
        drawEraseHandler?.setLassoDashMode(false)
        pauseRawDrawing()
    }

    private fun computeLassoExcludeRects(): List<Rect> {
        val list = mutableListOf<Rect>()
        val halo = (8 * resources.displayMetrics.density).toInt()
        val rootW = binding.surfaceViewRoot.width.takeIf { it > 0 } ?: surfaceView.width
        val rootH = binding.surfaceViewRoot.height.takeIf { it > 0 } ?: surfaceView.height
        val dockBottom = getTopDockBottomPx()
        if (dockBottom > 0 && rootW > 0) {
            list += Rect(0, 0, rootW, dockBottom)
        }
        if (binding.splitTopPane.visibility == View.VISIBLE) {
            val splitBar = binding.splitTopPane
            val h = splitBar.height.takeIf { it > 0 } ?: getSplitTopBarHeightPx()
            list += Rect(0, dockBottom, rootW.coerceAtLeast(splitBar.right), dockBottom + h)
        }
        if (binding.splitBottomPane.visibility == View.VISIBLE) {
            val botBar = binding.splitBottomPane
            val h = botBar.height.takeIf { it > 0 } ?: getSplitBottomBarHeightPx()
            val topY = if (botBar.height > 0) botBar.top else penManager.splitDividerY
            list += Rect(0, (topY - halo).coerceAtLeast(0), rootW.coerceAtLeast(botBar.right), (topY + h + halo).coerceAtMost(rootH.coerceAtLeast(topY + h)))
        }
        if (binding.lassoActionBar.visibility == View.VISIBLE) {
            val bar = binding.lassoActionBar
            if (bar.width > 0 && bar.height > 0) {
                val left = (bar.left - halo).coerceAtLeast(0)
                val top = (bar.top - halo).coerceAtLeast(0)
                val right = (bar.right + halo).coerceAtMost(rootW.coerceAtLeast(bar.right))
                val bottom = (bar.bottom + halo).coerceAtMost(rootH.coerceAtLeast(bar.bottom))
                list += Rect(left, top, right, bottom)
            } else if (rootW > 0) {
                val h = (64 * resources.displayMetrics.density).toInt()
                list += Rect(0, dockBottom, rootW, dockBottom + h)
            }
        }
        if (binding.studyTapeBar.visibility == View.VISIBLE) {
            val bar = binding.studyTapeBar
            if (bar.width > 0 && bar.height > 0) {
                val left = (bar.left - halo).coerceAtLeast(0)
                val top = (bar.top - halo).coerceAtLeast(0)
                val right = (bar.right + halo).coerceAtMost(rootW.coerceAtLeast(bar.right))
                val bottom = (bar.bottom + halo).coerceAtMost(rootH.coerceAtLeast(bar.bottom))
                list += Rect(left, top, right, bottom)
            } else if (rootW > 0) {
                val h = (64 * resources.displayMetrics.density).toInt()
                list += Rect(0, dockBottom, rootW, dockBottom + h)
            }
        }
        return list
    }

    private fun onHardwareLassoLoopCompleted(touchPointList: TouchPointList) {
        if (studyTapeMode) {
            handleStudyTapeStroke(touchPointList)
            return
        }
        if (!lassoMode) return
        val firstY = touchPointList.points?.firstOrNull()?.y ?: Float.MAX_VALUE
        val loopOnTop = penManager.isScreenYInTopPane(firstY)
        val needReload = (penManager.isSplitModeEnabled && loopOnTop != penManager.isActiveInputOnTopPane) ||
            !binding.lassoOverlay.isPageDataLoaded()
        if (needReload) {
            penManager.isActiveInputOnTopPane = loopOnTop
            lastEditedTopPane = loopOnTop
            val pagePoints = penManager.screenToPanePagePoints(touchPointList, loopOnTop)
            penManager.createObservable()
                .map { pm ->
                    pm.isActiveInputOnTopPane = loopOnTop
                    pm.clearHardwareRawOverlay()
                    pm.renderToScreen()
                    pm.snapshotActiveShapesForLasso()
                }
                .subscribe({ shapes ->
                    mainHandler.post {
                        if (!lassoMode || isFinishing || isDestroyed) return@post
                        binding.lassoOverlay.loadPageData(
                            shapes = shapes,
                            images = if (loopOnTop) splitPageImages else currentPageImages,
                            currentViewport = penManager.getViewportState(loopOnTop),
                            preselectImageId = null,
                            paneTopY = penManager.getPaneTopY(loopOnTop).toFloat(),
                        )
                        val summary = binding.lassoOverlay.applyHardwareLassoLoop(pagePoints)
                        if (!summary.isEmpty) {
                            disarmHardwareLassoDashAndPauseRaw()
                            binding.lassoOverlay.invalidate()
                            refreshLassoActionBarOnEink()
                        } else {
                            armHardwareLassoDash()
                        }
                    }
                }, { it.printStackTrace() })
            return
        }
        val pagePoints = penManager.screenToPagePoints(touchPointList)
        penManager.createObservable()
            .map { pm ->
                pm.clearHardwareRawOverlay()
                pm.renderToScreen()
                pm
            }
            .subscribe({
                mainHandler.post {
                    if (!lassoMode || isFinishing || isDestroyed) return@post
                    val summary = binding.lassoOverlay.applyHardwareLassoLoop(pagePoints)
                    if (!summary.isEmpty) {
                        disarmHardwareLassoDashAndPauseRaw()
                        binding.lassoOverlay.invalidate()
                        refreshLassoActionBarOnEink()
                    } else {
                        armHardwareLassoDash()
                    }
                }
            }, { it.printStackTrace() })
    }

    private fun pasteLassoClipboard() {
        val onTop = penManager.isActiveInputOnTopPane
        val page = if (onTop) splitPages.getOrNull(splitPageIdx) else pages.getOrNull(currentPageIdx)
        if (page == null) return
        if (!LassoClipboard.hasContent()) {
            Toast.makeText(this, "Clipboard is empty — Copy a selection first", Toast.LENGTH_SHORT).show()
            return
        }
        disarmHardwareLassoDashAndPauseRaw()
        val paneRect = penManager.getPaneRect(onTop)
        val w = paneRect.width().takeIf { it > 0 } ?: surfaceView.width.coerceAtLeast(800)
        val h = paneRect.height().takeIf { it > 0 } ?: surfaceView.height.coerceAtLeast(1000)
        val pasted = binding.lassoOverlay.pasteFromClipboard(
            pageId = page.id,
            canvasW = w,
            canvasH = h,
            copyImageFile = { src -> repository.copyImageToStorage(src) },
        )
        if (pasted) {
            refreshLassoActionBarOnEink()
        }
    }

    private fun exitLassoMode() {
        pendingAutoShapeLassoGen++
        awaitingAutoShapeLasso = false
        lassoAutoEnteredFromShape = false
        if (!lassoMode) return
        lassoMode = false
        activeLassoInputMode = preferredLassoInputMode
        binding.lassoOverlay.setInputMode(preferredLassoInputMode)
        drawEraseHandler?.setLassoDashMode(false)
        binding.lassoOverlay.exitLassoMode()
        binding.lassoActionBar.visibility = View.GONE
        syncToolButtons()
        val excludeViews = collectOverlayExcludeViews()
        penManager.createObservable()
            .map { pm ->
                pm.clearHardwareRawOverlay()
                pm.setExcludeRectViews(excludeViews)
                pm.applyCurrentPenState()
                pm.renderToScreen()
                pm
            }
            .subscribe({
                mainHandler.post {
                    refreshTopBarOnEink()
                    resumeAfterToolSwitch()
                }
            }, { it.printStackTrace() })
    }

    private fun updateLassoActionBar(summary: LassoOverlayView.SelectionSummary) {
        val hasClip = LassoClipboard.hasContent()
        binding.btnLassoPaste.visibility = if (hasClip) View.VISIBLE else View.GONE

        if (summary.isEmpty) {
            binding.btnLassoCrop.visibility = View.GONE
            binding.btnLassoLock.visibility = View.GONE
            binding.btnLassoStyle.visibility = View.GONE
            binding.btnLassoHeading.visibility = View.GONE
            binding.btnLassoRotate90.visibility = View.GONE
            binding.btnLassoFlipH.visibility = View.GONE
            binding.btnLassoFlipV.visibility = View.GONE
            binding.btnLassoCut.visibility = View.GONE
            binding.btnLassoDuplicate.visibility = View.GONE
            binding.btnLassoCopy.visibility = View.GONE
            binding.btnLassoDelete.visibility = View.GONE
            // When nothing is selected: show ONLY Paste (if clipboard has content); otherwise hide the bar completely!
            binding.lassoActionBar.visibility = if (hasClip) View.VISIBLE else View.GONE
            if (hasClip) {
                positionLassoActionBarNearSelection()
                refreshLassoActionBarOnEink()
            } else {
                runCatching { EpdController.invalidate(binding.surfaceViewRoot, UpdateMode.DU) }
            }
            return
        }
        binding.lassoActionBar.visibility = View.VISIBLE
        if (summary.isLockedSelection) {
            binding.btnLassoPaste.visibility = View.GONE
            binding.btnLassoCrop.visibility = View.GONE
            binding.btnLassoStyle.visibility = View.GONE
            binding.btnLassoHeading.visibility = View.GONE
            binding.btnLassoRotate90.visibility = View.GONE
            binding.btnLassoFlipH.visibility = View.GONE
            binding.btnLassoFlipV.visibility = View.GONE
            binding.btnLassoCut.visibility = View.GONE
            binding.btnLassoDuplicate.visibility = View.GONE
            binding.btnLassoCopy.visibility = View.GONE
            binding.btnLassoDelete.visibility = View.GONE
            binding.btnLassoLock.visibility = View.VISIBLE
            binding.btnLassoLock.text = "Unlock"
            positionLassoActionBarNearSelection()
            refreshLassoActionBarOnEink()
            return
        }
        binding.btnLassoCrop.visibility = if (summary.singleSelectedImage != null) View.VISIBLE else View.GONE
        binding.btnLassoLock.visibility = if (summary.imageCount > 0) View.VISIBLE else View.GONE
        binding.btnLassoLock.text = "Lock"
        binding.btnLassoStyle.visibility = if (summary.strokeCount > 0) View.VISIBLE else View.GONE
        binding.btnLassoHeading.visibility = if (summary.strokeCount > 0) View.VISIBLE else View.GONE
        binding.btnLassoRotate90.visibility = View.VISIBLE
        binding.btnLassoFlipH.visibility = View.VISIBLE
        binding.btnLassoFlipV.visibility = View.VISIBLE
        binding.btnLassoCut.visibility = View.VISIBLE
        binding.btnLassoDuplicate.visibility = View.VISIBLE
        binding.btnLassoCopy.visibility = View.VISIBLE
        binding.btnLassoDelete.visibility = View.VISIBLE
        positionLassoActionBarNearSelection()
        refreshLassoActionBarOnEink()
    }

    /**
     * Positions the floating Lasso action island right above the selected bounding box (clearing
     * the rotation handle). Automatically flips below the selection if near the top edge, and
     * shifts horizontally left/right so it never clips outside the canvas edges.
     */
    private fun positionLassoActionBarNearSelection() {
        val bar = binding.lassoActionBar
        val dp = resources.displayMetrics.density
        val containerW = binding.surfaceViewRoot.width.takeIf { it > 0 }
            ?: surfaceView.width.takeIf { it > 0 }
            ?: return
        val containerH = binding.surfaceViewRoot.height.takeIf { it > 0 }
            ?: surfaceView.height.takeIf { it > 0 }
            ?: return

        val splitStripH = if (binding.splitTopPane.visibility == View.VISIBLE) {
            binding.splitTopPane.height.takeIf { it > 0 } ?: (38 * dp).toInt()
        } else {
            0
        }
        val edgeMarginPx = (10 * dp).toInt()
        var minTopPx = splitStripH + (8 * dp).toInt()
        if (binding.splitBottomPane.visibility == View.VISIBLE && !penManager.isActiveInputOnTopPane) {
            val botBarBottom = binding.splitBottomPane.bottom.takeIf { it > 0 }
                ?: (penManager.splitDividerY + getSplitBottomBarHeightPx())
            minTopPx = maxOf(minTopPx, botBarBottom + (6 * dp).toInt())
        }
        val maxBarW = (containerW - edgeMarginPx * 2).coerceAtLeast((120 * dp).toInt())
        val barHSpec = (48 * dp).toInt()

        bar.measure(
            View.MeasureSpec.makeMeasureSpec(maxBarW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(barHSpec, View.MeasureSpec.EXACTLY),
        )
        val measuredW = bar.measuredWidth.coerceIn(1, maxBarW)
        val measuredH = bar.measuredHeight.takeIf { it > 0 } ?: barHSpec

        val selRect = binding.lassoOverlay.getSelectionScreenBounds()
        val (leftPx, topPx) = if (selRect != null) {
            val rotateOnBottom = binding.lassoOverlay.isRotateHandleOnBottom(selRect.top)
            val aboveClearance = if (rotateOnBottom) (26 + (8 * dp).toInt()) else (92 + (8 * dp).toInt())
            val belowClearance = if (rotateOnBottom) (92 + (8 * dp).toInt()) else (26 + (8 * dp).toInt())
            val pos = com.notesalternative.app.model.LassoTransformMath.computeFloatingBarPosition(
                selectionLeft = selRect.left,
                selectionTop = selRect.top,
                selectionRight = selRect.right,
                selectionBottom = selRect.bottom,
                barWidth = measuredW,
                barHeight = measuredH,
                containerWidth = containerW,
                containerHeight = containerH,
                minTopPx = minTopPx,
                edgeMarginPx = edgeMarginPx,
                aboveClearancePx = aboveClearance,
                belowClearancePx = belowClearance,
            )
            pos.leftPx to pos.topPx
        } else {
            val centeredLeft = ((containerW - measuredW) / 2).coerceAtLeast(edgeMarginPx)
            centeredLeft to minTopPx
        }

        (bar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val desiredW = if (measuredW >= maxBarW) maxBarW else FrameLayout.LayoutParams.WRAP_CONTENT
            if (lp.leftMargin != leftPx || lp.topMargin != topPx || lp.width != desiredW) {
                lp.leftMargin = leftPx
                lp.topMargin = topPx
                lp.width = desiredW
                bar.layoutParams = lp
                if (!suppressLassoActionBarEinkRefresh) {
                    binding.surfaceViewRoot.invalidate()
                    runCatching { EpdController.invalidate(binding.surfaceViewRoot, UpdateMode.DU) }
                }
            }
        }
    }

    private fun refreshLassoActionBarOnEink() {
        if (suppressLassoActionBarEinkRefresh) return
        if (binding.lassoActionBar.visibility == View.VISIBLE) {
            binding.lassoActionBar.invalidate()
            runCatching { EpdController.invalidate(binding.lassoActionBar, UpdateMode.DU) }
        }
    }

    private fun showLassoStrokeStyleDialog() {
        val styleSummary = binding.lassoOverlay.getSelectedStrokeStyleSummary() ?: return
        val dialog = EditorialSheetHelper.buildLassoStyleSheetDialog(
            activity = this,
            strokeCount = styleSummary.strokeCount,
            initialColor = styleSummary.color,
            initialWidthMm = styleSummary.widthMm,
            initialDashed = styleSummary.dashed,
            hasMixedColors = styleSummary.hasMixedColors,
            hasMixedWidths = styleSummary.hasMixedWidths,
            isAllMarkers = styleSummary.isAllMarkers,
        ) { newColor, newWidthMm, newDashed ->
            if (binding.lassoOverlay.restyleSelectedStrokes(newColor, newWidthMm, newDashed)) {
                refreshLassoActionBarOnEink()
            }
        }
        showCustomDialogPausingRawDrawing(dialog)
    }

    private fun showAddLassoHeadingDialog() {
        val summary = binding.lassoOverlay.getSelectionSummary()
        if (summary.strokeCount <= 0) return
        val onTop = penManager.isActiveInputOnTopPane
        val targetNb = (if (onTop) splitNotebook else notebook) ?: return
        val targetPages = if (onTop) splitPages else pages
        if (targetPages.isEmpty()) return

        val rawAnchorY = binding.lassoOverlay.getSelectedStrokesAnchorY()
        val isCont = !onTop && isContinuousNotebook
        val a4H = penManager.continuousA4PageHeight
        val resolvedPageIdx = when {
            onTop -> splitPageIdx
            isCont -> ContinuousPageMapper.pageIndexForVirtualY(rawAnchorY, a4H, targetPages.size)
            else -> currentPageIdx
        }.coerceIn(0, targetPages.lastIndex)
        val targetPage = targetPages[resolvedPageIdx]
        val localAnchorY = if (isCont) {
            ContinuousPageMapper.virtualToLocalY(rawAnchorY, resolvedPageIdx, a4H).coerceAtLeast(0f)
        } else {
            rawAnchorY.coerceAtLeast(0f)
        }

        val previewBmp = binding.lassoOverlay.renderSelectedStrokesPreviewBitmap()
        val dialog = EditorialSheetHelper.buildAddHeadingSheetDialog(
            activity = this,
            pageNumber = resolvedPageIdx + 1,
            previewBitmap = previewBmp,
        ) { optionalLabel ->
            ioExecutor.execute {
                repository.addPageHeading(
                    notebookId = targetNb.id,
                    pageId = targetPage.id,
                    rawTitle = optionalLabel,
                    anchorY = localAnchorY,
                    previewBitmap = previewBmp,
                )
                mainHandler.post {
                    Toast.makeText(
                        this,
                        "Added heading to Outline (Page ${resolvedPageIdx + 1})",
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (lassoMode) {
                        exitLassoMode()
                    }
                }
            }
        }
        showCustomDialogPausingRawDrawing(dialog)
    }

    // ---- Study Tape Active-Recall Masking Strips ----

    private fun enterStudyTapeMode() {
        studyTapeMode = true
        studyTapeDeleteMode = false
        binding.studyTapeBar.visibility = View.VISIBLE
        syncFloatingOverlayPositions()
        syncToolButtons()
        syncStudyTapeBarUi()
        binding.surfaceViewRoot.post {
            if (studyTapeMode) {
                armStudyTapeDash()
            }
        }
    }

    private fun exitStudyTapeMode() {
        if (!studyTapeMode) return
        studyTapeMode = false
        studyTapeDeleteMode = false
        drawEraseHandler?.setLassoDashMode(false)
        binding.studyTapeBar.visibility = View.GONE
        syncToolButtons()
        val excludeViews = collectOverlayExcludeViews()
        penManager.createObservable()
            .map { pm ->
                pm.clearHardwareRawOverlay()
                pm.setExcludeRectViews(excludeViews)
                pm.applyCurrentPenState()
                pm.renderToScreen()
                pm
            }
            .subscribe({
                mainHandler.post {
                    refreshTopBarOnEink()
                    if (!lassoMode) resumeAfterToolSwitch()
                }
            }, { it.printStackTrace() })
    }

    private fun armStudyTapeDash() {
        if (!studyTapeMode) return
        drawEraseHandler?.setLassoDashMode(true)
        val excludes = computeLassoExcludeRects()
        runOnPenThread { pm ->
            pm.applyLassoDashParams(excludes)
        }
        syncStudyTapeBarUi()
    }

    private fun syncStudyTapeBarUi() {
        if (binding.studyTapeBar.visibility != View.VISIBLE) return
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        binding.btnTapeDeleteMode.setBackgroundResource(
            if (studyTapeDeleteMode) R.drawable.bg_island_active else R.drawable.bg_editorial_pill_btn,
        )
        binding.btnTapeDeleteMode.setTextColor(if (studyTapeDeleteMode) white else black)
        binding.studyTapeBar.invalidate()
        runCatching { EpdController.invalidate(binding.studyTapeBar, UpdateMode.DU) }
    }

    private fun handleStudyTapeStroke(touchPointList: TouchPointList) {
        val firstY = touchPointList.points?.firstOrNull()?.y ?: Float.MAX_VALUE
        val onTop = penManager.isScreenYInTopPane(firstY)
        val pagePoints = penManager.screenToPanePagePoints(touchPointList, onTop)
        val bounds = ShapeUtils.getBoundingRect(pagePoints)
        val targetNb = if (onTop) splitNotebook else notebook
        if (bounds == null || targetNb == null) {
            runOnPenThread { pm ->
                pm.clearHardwareRawOverlay()
                pm.renderToScreen()
            }
            armStudyTapeDash()
            return
        }

        // Resolve target PageRecord (supporting both Paged A4 and Continuous A4 Infinite Scroll!)
        val a4H = penManager.continuousA4PageHeight
        val isCont = !onTop && isContinuousNotebook
        val pageIdx = if (onTop) {
            splitPageIdx
        } else if (isCont) {
            ContinuousPageMapper.pageIndexForVirtualY(bounds.centerY(), a4H, pages.size)
        } else {
            currentPageIdx
        }
        val targetPage = (if (onTop) splitPages else pages).getOrNull(pageIdx)
        if (targetPage == null) {
            armStudyTapeDash()
            return
        }

        // If user is in "Tap to Delete" mode and taps/swipes an existing tape -> delete it!
        val activeList = if (onTop) splitPageTapes else currentPageTapes
        if (studyTapeDeleteMode && bounds.width() < 48f && bounds.height() < 48f) {
            val hit = activeList.reversed().firstOrNull { it.containsPagePoint(bounds.centerX(), bounds.centerY(), 20f) }
            if (hit != null) {
                activeList.removeAll { it.id == hit.id }
                ioExecutor.execute { repository.deletePageTape(targetNb.id, hit.id) }
                val snap = activeList.toList()
                val hitRect = RectF(hit.x, hit.y, hit.x + hit.width, hit.y + hit.height)
                penManager.createObservable()
                    .map { pm ->
                        pm.clearHardwareRawOverlay()
                        pm.updatePageTapesAndRefreshPartial(onTop, snap, hitRect)
                        pm
                    }
                    .subscribe({
                        mainHandler.post { armStudyTapeDash() }
                    }, { it.printStackTrace() })
                return
            }
        }

        val virtualTape = StudyTapeRenderer.createFromSwipeBounds(
            targetPage.id,
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
        )
        val localTape = if (isCont) {
            virtualTape.copy(y = ContinuousPageMapper.virtualToLocalY(virtualTape.y, pageIdx, a4H).coerceAtLeast(0f))
        } else {
            virtualTape
        }
        activeList += virtualTape
        ioExecutor.execute { repository.upsertPageTape(targetNb.id, localTape) }
        val snap = activeList.toList()
        val newTapeRect = RectF(virtualTape.x, virtualTape.y, virtualTape.x + virtualTape.width, virtualTape.y + virtualTape.height)
        newTapeRect.union(bounds)
        penManager.createObservable()
            .map { pm ->
                pm.clearHardwareRawOverlay()
                pm.updatePageTapesAndRefreshPartial(onTop, snap, newTapeRect)
                pm
            }
            .subscribe({
                mainHandler.post {
                    armStudyTapeDash()
                }
            }, { it.printStackTrace() })
    }

    private fun handleSingleFingerTapForStudyTape(screenX: Float, screenY: Float) {
        val onTop = penManager.isScreenYInTopPane(screenY)
        val activeList = if (onTop) splitPageTapes else currentPageTapes
        if (activeList.isEmpty()) return
        val targetNb = (if (onTop) splitNotebook else notebook) ?: return
        val pagePt = penManager.screenToPanePagePoint(
            com.onyx.android.sdk.data.note.TouchPoint(screenX, screenY, 0.5f, 1f, System.currentTimeMillis()),
            onTop,
        ) ?: return
        val hitIdx = activeList.indexOfLast { it.containsPagePoint(pagePt.x, pagePt.y, 18f) }
        if (hitIdx < 0) return

        val hit = activeList[hitIdx]
        val dirtyTapeRect = RectF(hit.x, hit.y, hit.x + hit.width, hit.y + hit.height)
        val isCont = !onTop && isContinuousNotebook
        val a4H = penManager.continuousA4PageHeight
        if (studyTapeMode && studyTapeDeleteMode) {
            activeList.removeAt(hitIdx)
            ioExecutor.execute { repository.deletePageTape(targetNb.id, hit.id) }
        } else {
            val toggled = hit.copy(revealed = !hit.revealed)
            activeList[hitIdx] = toggled
            val localToSave = if (isCont) {
                val pIdx = pages.indexOfFirst { it.id == toggled.pageId }.coerceAtLeast(0)
                toggled.copy(y = ContinuousPageMapper.virtualToLocalY(toggled.y, pIdx, a4H).coerceAtLeast(0f))
            } else {
                toggled
            }
            ioExecutor.execute { repository.upsertPageTape(targetNb.id, localToSave) }
        }
        val snap = activeList.toList()
        penManager.createObservable()
            .map { pm ->
                pm.updatePageTapesAndRefreshPartial(onTop, snap, dirtyTapeRect)
                pm
            }
            .subscribe({
                mainHandler.post {
                    if (studyTapeMode) {
                        armStudyTapeDash()
                    } else {
                        resumeAfterToolSwitch()
                    }
                }
            }, { it.printStackTrace() })
    }

    private fun setAllStudyTapesRevealed(revealed: Boolean) {
        val onTop = penManager.isSplitModeEnabled && lastEditedTopPane
        val targetNb = (if (onTop) splitNotebook else notebook) ?: return
        val activeList = if (onTop) splitPageTapes else currentPageTapes
        if (activeList.isEmpty()) return
        val updated = activeList.map { it.copy(revealed = revealed) }
        activeList.clear()
        activeList.addAll(updated)
        val affectedPageIds = updated.map { it.pageId }.distinct()
        ioExecutor.execute {
            for (pid in affectedPageIds) {
                repository.setAllPageTapesRevealed(targetNb.id, pid, revealed)
            }
        }
        val snap = activeList.toList()
        penManager.createObservable()
            .map { pm ->
                pm.updatePageTapesAndRender(onTop, snap)
                pm
            }
            .subscribe({
                mainHandler.post {
                    runCatching { EpdController.invalidate(surfaceView, UpdateMode.DU) }
                    if (studyTapeMode) armStudyTapeDash()
                }
            }, { it.printStackTrace() })
    }

    private fun clearAllStudyTapesOnCurrentPage() {
        val onTop = penManager.isSplitModeEnabled && lastEditedTopPane
        val targetNb = (if (onTop) splitNotebook else notebook) ?: return
        val targetPage = (if (onTop) splitPages.getOrNull(splitPageIdx) else pages.getOrNull(currentPageIdx)) ?: return
        val activeList = if (onTop) splitPageTapes else currentPageTapes
        if (activeList.isEmpty()) return
        activeList.removeAll { it.pageId == targetPage.id }
        ioExecutor.execute { repository.deleteAllPageTapes(targetNb.id, targetPage.id) }
        val snap = activeList.toList()
        penManager.createObservable()
            .map { pm ->
                pm.updatePageTapesAndRender(onTop, snap)
                pm
            }
            .subscribe({
                mainHandler.post {
                    runCatching { EpdController.invalidate(surfaceView, UpdateMode.DU) }
                    if (studyTapeMode) armStudyTapeDash()
                }
            }, { it.printStackTrace() })
    }

    private fun launchCropForSelectedImage() {
        val img = binding.lassoOverlay.getSelectionSummary().singleSelectedImage ?: return
        val file = File(img.filePath)
        if (!file.exists()) {
            Toast.makeText(this, "Image file not found", Toast.LENGTH_SHORT).show()
            return
        }
        launchingExternalActivity = true
        disarmHardwareLassoDashAndPauseRaw()
        val intent = Intent(this, PdfSnipActivity::class.java)
            .putExtra(PdfSnipActivity.EXTRA_IMAGE_PATH, file.absolutePath)
            .putExtra(PdfSnipActivity.EXTRA_TARGET_IMAGE_ID, img.id)
            .putExtra(PdfSnipActivity.EXTRA_CONFIRM_LABEL, "Crop Image")
            .putExtra(PdfSnipActivity.EXTRA_HINT_TEXT, "Drag box to crop image")
            .putExtra(PdfSnipActivity.EXTRA_SAVE_TO_CLIPBOARD, false)
        pdfSnipLauncher.launch(intent)
    }

    private fun applyCroppedImageOutsideLasso(imageId: String, newPath: String, newW: Int, newH: Int) {
        val nb = notebook ?: return
        val idx = currentPageImages.indexOfFirst { it.id == imageId }
        if (idx < 0) return
        val old = currentPageImages[idx]
        val aspect = if (newW > 0 && newH > 0) newW.toFloat() / newH.toFloat() else (old.width / old.height.coerceAtLeast(1f))
        val updated = old.copy(filePath = newPath, height = (old.width / aspect).coerceAtLeast(60f))
        currentPageImages[idx] = updated
        ioExecutor.execute { repository.upsertPageImage(nb.id, updated) }
        val snapshot = currentPageImages.toList()
        runOnPenThread { pm -> pm.updatePageImagesAndRender(snapshot) }
    }

    // ---- Image Insertion & Partial Screenshot / Snip (Notebook Page OR PDF) ----

    private fun showInsertImageMenu() {
        val actions = mutableListOf(
            EditorialSheetHelper.SheetAction(
                title = "Insert Quick Table",
                subtitle = "Vector grid (Rows \u00D7 Cols) — movable, resizable & grid-snapped",
                badge = "TABLE",
            ) { showQuickTableDialog() },
            EditorialSheetHelper.SheetAction(
                title = "Insert Image from Device",
                subtitle = "Pick a photo, screenshot, or diagram from storage",
            ) { pickImageLauncher.launch(arrayOf("image/*")) },
        )
        val hasClip = SnipClipboard.getValidSnipFile() != null
        if (hasClip) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Paste Last Snip",
                subtitle = "Drop your most recent partial screenshot onto this page",
                badge = "SNIP",
            ) {
                val clip = SnipClipboard.getValidSnipFile()
                if (clip != null) {
                    ioExecutor.execute {
                        val copied = repository.copyImageToStorage(clip)
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(copied.absolutePath, opts)
                        mainHandler.post {
                            insertImageOntoCurrentPage(copied, opts.outWidth, opts.outHeight)
                        }
                    }
                }
            }
        }
        if (currentPageImages.isNotEmpty()) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Move / Resize / Crop Images",
                subtitle = "Select and edit images already placed on this page",
            ) { enterLassoMode(currentPageImages.lastOrNull()?.id) }
        }

        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = "Insert",
                subtitle = "Tables, images, and diagrams",
                actions = actions,
                closeText = "Cancel",
            ),
        )
    }

    private fun showQuickTableDialog() {
        val targetTopPane = splitNotebook != null && lastEditedTopPane
        val activePage = if (targetTopPane) {
            splitPages.getOrNull(splitPageIdx)
        } else {
            pages.getOrNull(currentPageIdx)
        }
        val gridSpec = buildActiveGridSnapSpec(targetTopPane, ignoreGridTogglePref = true)
        val gridLabel = when (activePage?.template) {
            PageTemplate.GRID, PageTemplate.MEDIUM_GRID, PageTemplate.SMALL_GRID -> "Grid"
            PageTemplate.DOTTED -> "Dots"
            PageTemplate.LINED, PageTemplate.CORNELL -> "Lines"
            else -> "Grid"
        }
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildQuickTableSheetDialog(
                activity = this,
                initialSpec = lastQuickTableSpec,
                gridAvailable = gridSpec != null,
                gridLabel = gridLabel,
                onInsert = { chosenSpec ->
                    lastQuickTableSpec = chosenSpec
                    insertQuickTable(chosenSpec, targetTopPane)
                },
            ),
        )
    }

    private fun insertQuickTable(spec: QuickTableGenerator.TableSpec, targetTopPane: Boolean) {
        if (studyTapeMode) exitStudyTapeMode()
        if (lassoMode) exitLassoMode()
        val vp = penManager.getViewportState(targetTopPane)
        val paneRect = penManager.getPaneRect(targetTopPane)
        val paneW = paneRect.width().takeIf { it > 0 }
            ?: penManager.canvasWidth.takeIf { it > 0 }
            ?: surfaceView.width.coerceAtLeast(800)
        val paneH = paneRect.height().takeIf { it > 0 }
            ?: penManager.getLogicalPageHeight(penManager.canvasHeight).takeIf { it > 0 }
            ?: surfaceView.height.coerceAtLeast(1000)

        val visibleLeft = vp.screenToPageX(0f)
        val visibleTop = vp.screenToPageY(0f)
        val visibleWidth = (vp.screenToPageX(paneW.toFloat()) - visibleLeft).coerceAtLeast(320f)
        val visibleHeight = (vp.screenToPageY(paneH.toFloat()) - visibleTop).coerceAtLeast(240f)
        val gridSpec = if (spec.snapToGrid) {
            buildActiveGridSnapSpec(targetTopPane, ignoreGridTogglePref = true)
        } else {
            null
        }
        val geometry = QuickTableGenerator.generateTable(
            rawSpec = spec,
            visibleLeft = visibleLeft,
            visibleTop = visibleTop,
            visibleWidth = visibleWidth,
            visibleHeight = visibleHeight,
            gridSnap = gridSpec,
        )

        val useFallbackPen = penBundle.isErasing ||
            penBundle.currentShapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
        val shapeType = if (useFallbackPen) ShapeFactory.SHAPE_PENCIL_SCRIBBLE else penBundle.currentShapeType
        val strokeColor = if (useFallbackPen) ToolbarConfig.COLOR_BLACK else penBundle.currentStrokeColor
        val strokeWidth = if (useFallbackPen) 0.55f else penBundle.currentStrokeWidth.coerceIn(0.35f, 1.5f)
        val texture = if (useFallbackPen) 0 else penBundle.currentTexture
        val baseTs = System.currentTimeMillis()

        val tableShapes = geometry.strokes.mapIndexed { sIdx, strokePts ->
            val tpl = com.onyx.android.sdk.pen.data.TouchPointList()
            val strokeBaseTs = baseTs + sIdx * 20L
            strokePts.forEachIndexed { pIdx, pt ->
                tpl.add(com.onyx.android.sdk.data.note.TouchPoint(pt.x, pt.y, 0.55f, 1.0f, strokeBaseTs + pIdx * 4L))
            }
            ShapeFactory.createShape(shapeType)
                .setShapeType(shapeType)
                .setTouchPointList(tpl)
                .setStrokeColor(strokeColor)
                .setStrokeWidth(strokeWidth)
                .setTexture(texture)
                .also { it.updateShapeRect() }
        }
        if (tableShapes.isEmpty()) return

        val tableGen = ++pendingAutoShapeLassoGen
        awaitingAutoShapeLasso = true
        penManager.createObservable()
            .map { pm ->
                pm.isActiveInputOnTopPane = targetTopPane
                pm.commitShapesBatchForLasso(tableShapes)
            }
            .subscribe({ shapesSnapshot ->
                mainHandler.post {
                    awaitingAutoShapeLasso = false
                    if (tableGen != pendingAutoShapeLassoGen || isFinishing || isDestroyed) {
                        resumeAfterToolSwitch()
                        return@post
                    }
                    if (targetTopPane) {
                        splitPageDirty = true
                        scheduleSplitAutoSave()
                    } else {
                        currentPageDirty = true
                        notebookModifiedThisSession = true
                        scheduleAutoSave()
                    }
                    val tableSet = java.util.Collections.newSetFromMap(
                        java.util.IdentityHashMap<com.notesalternative.app.pen.shape.Shape, Boolean>(),
                    )
                    tableSet.addAll(tableShapes)
                    val preselectIndices = shapesSnapshot.indices.filter { shapesSnapshot[it] in tableSet }
                        .ifEmpty {
                            val start = (shapesSnapshot.size - tableShapes.size).coerceAtLeast(0)
                            (start until shapesSnapshot.size).toList()
                        }

                    lassoMode = true
                    lassoAutoEnteredFromShape = true
                    activeLassoInputMode = LassoOverlayView.LassoInputMode.FREEHAND
                    drawEraseHandler?.setLassoDashMode(false)
                    binding.lassoOverlay.setInputMode(LassoOverlayView.LassoInputMode.FREEHAND)
                    penManager.isActiveInputOnTopPane = targetTopPane
                    syncFloatingOverlayPositions()
                    syncToolButtons(invalidateEink = false)

                    val activeImages = if (targetTopPane) splitPageImages else currentPageImages
                    suppressLassoActionBarEinkRefresh = true
                    try {
                        binding.lassoOverlay.loadPageData(
                            shapes = shapesSnapshot,
                            images = activeImages,
                            currentViewport = penManager.getViewportState(targetTopPane),
                            preselectImageId = null,
                            paneTopY = penManager.getPaneTopY(targetTopPane).toFloat(),
                            preselectShapeIndices = preselectIndices,
                        )
                    } finally {
                        suppressLassoActionBarEinkRefresh = false
                    }
                    runOnPenThread { pm ->
                        pm.renderToScreenWithMode(UpdateMode.REGAL)
                    }
                    runCatching { EpdController.invalidate(binding.surfaceViewRoot, UpdateMode.REGAL) }
                    refreshSideRailOnEink(binding.sideRail)
                    showQuickTopBarBadge("Table ${spec.rows}\u00D7${spec.cols} \u2713")
                }
            }, {
                it.printStackTrace()
                mainHandler.post {
                    awaitingAutoShapeLasso = false
                    resumeAfterToolSwitch()
                }
            })
    }

    private fun importAndPlaceImageUri(uri: Uri) {
        ioExecutor.execute {
            try {
                val savedFile = repository.importImageFromUri(uri)
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(savedFile.absolutePath, opts)
                mainHandler.post {
                    insertImageOntoCurrentPage(savedFile, opts.outWidth, opts.outHeight)
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    Toast.makeText(this, "Failed to import image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun insertImageOntoCurrentPage(file: File, bmpW: Int, bmpH: Int) {
        val nb = notebook ?: return
        val page = pages.getOrNull(currentPageIdx) ?: return
        val canvasW = penManager.canvasWidth.takeIf { it > 0 } ?: surfaceView.width.coerceAtLeast(800)
        val canvasH = penManager.canvasHeight.takeIf { it > 0 } ?: surfaceView.height.coerceAtLeast(1000)

        val aspect = if (bmpW > 0 && bmpH > 0) bmpW.toFloat() / bmpH.toFloat() else 1.4f
        val targetW = (canvasW * 0.72f).coerceAtLeast(180f)
        val targetH = (targetW / aspect).coerceAtMost(canvasH * 0.55f)
        val finalW = targetH * aspect

        val vp = penManager.viewportState
        val centerPageX = vp.screenToPageX(canvasW * 0.5f)
        val topPageY = vp.screenToPageY(canvasH * 0.14f)

        val image = PageImage(
            id = UUID.randomUUID().toString(),
            pageId = page.id,
            filePath = file.absolutePath,
            x = (centerPageX - finalW / 2f).coerceAtLeast(16f),
            y = topPageY.coerceAtLeast(16f),
            width = finalW,
            height = targetH,
            zOrder = currentPageImages.size,
        )
        currentPageImages += image
        notebookModifiedThisSession = true
        val snapshot = currentPageImages.toList()
        val imageToSave = if (isContinuousNotebook && pages.isNotEmpty()) {
            val a4H = penManager.continuousA4PageHeight
            val pIdx = ContinuousPageMapper.pageIndexForVirtualY(image.y + image.height * 0.5f, a4H, pages.size)
            image.copy(
                pageId = pages[pIdx].id,
                y = ContinuousPageMapper.virtualToLocalY(image.y, pIdx, a4H),
            )
        } else {
            image
        }
        ioExecutor.execute { repository.upsertPageImage(nb.id, imageToSave) }
        penManager.createObservable()
            .map { pm ->
                pm.updatePageImagesAndRender(snapshot)
                pm
            }
            .subscribe({
                mainHandler.post { enterLassoMode(image.id) }
            }, { it.printStackTrace() })
    }

    private fun handlePdfSnipButton() {
        if (lassoMode) exitLassoMode()
        val nb = notebook
        val page = pages.getOrNull(currentPageIdx)
        val isOnPdfPage = nb != null && !nb.pdfPath.isNullOrBlank() && page != null && page.isPdfPage

        val pdfNotebooks = repository.listPdfNotebooks()
        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()

        actions += EditorialSheetHelper.SheetAction(
            title = "Snip Current Notebook Page",
            subtitle = "Capture any diagram, equation, or region from this page",
            badge = "PAGE",
        ) { launchNotebookPageSnip() }

        if (isOnPdfPage && nb != null && page != null) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Snip Current PDF Page",
                subtitle = "300 PPI high-resolution crop straight from PDF",
                badge = "300 PPI",
            ) {
                snipAskDestination = true
                launchPdfSnipActivity(nb.pdfPath!!, page.pdfPageIndex, "Snip Region")
            }
        }

        for (p in pdfNotebooks) {
            if (isOnPdfPage && p.id == nb?.id) continue
            val pdfPath = p.pdfPath ?: continue
            actions += EditorialSheetHelper.SheetAction(
                title = "Snip from PDF: ${p.title}",
                subtitle = "${p.pageCount} page(s)  •  inserts directly onto this page",
            ) {
                snipAskDestination = false
                launchPdfSnipActivity(pdfPath, 0, "Snip & Insert")
            }
        }

        actions += EditorialSheetHelper.SheetAction(
            title = "Open PDF File from Device...",
            subtitle = "Pick any external PDF to crop a figure or problem",
        ) { pickPdfForSnipLauncher.launch(arrayOf("application/pdf")) }

        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = "Partial Screenshot / Snip",
                subtitle = "Choose a source to crop a diagram or question",
                actions = actions,
                closeText = "Cancel",
            ),
        )
    }

    private fun launchNotebookPageSnip() {
        launchingExternalActivity = true
        pauseRawDrawing()
        val tempFile = File(cacheDir, "notebook_page_snip_${System.currentTimeMillis()}.png")
        Toast.makeText(this, "Capturing page...", Toast.LENGTH_SHORT).show()
        penManager.createObservable()
            .map { pm ->
                pm.clearHardwareRawOverlay()
                pm.capturePageBitmapToFile(tempFile)
            }
            .subscribe({ ok ->
                mainHandler.post {
                    if (ok && tempFile.exists()) {
                        snipAskDestination = true
                        val intent = Intent(this, PdfSnipActivity::class.java)
                            .putExtra(PdfSnipActivity.EXTRA_IMAGE_PATH, tempFile.absolutePath)
                            .putExtra(PdfSnipActivity.EXTRA_CONFIRM_LABEL, "Snip Region")
                            .putExtra(PdfSnipActivity.EXTRA_HINT_TEXT, "Drag box on page to take partial screenshot")
                            .putExtra(PdfSnipActivity.EXTRA_SAVE_TO_CLIPBOARD, true)
                        pdfSnipLauncher.launch(intent)
                    } else {
                        launchingExternalActivity = false
                        resumeAfterToolSwitch()
                        Toast.makeText(this, "Could not capture notebook page", Toast.LENGTH_SHORT).show()
                    }
                }
            }, {
                it.printStackTrace()
                mainHandler.post {
                    launchingExternalActivity = false
                    resumeAfterToolSwitch()
                    Toast.makeText(this, "Could not capture notebook page", Toast.LENGTH_SHORT).show()
                }
            })
    }

    private fun launchPdfSnipActivity(pdfPath: String, pdfPageIdx: Int, confirmLabel: String) {
        launchingExternalActivity = true
        pauseRawDrawing()
        val intent = Intent(this, PdfSnipActivity::class.java)
            .putExtra(PdfSnipActivity.EXTRA_PDF_PATH, pdfPath)
            .putExtra(PdfSnipActivity.EXTRA_PDF_PAGE_INDEX, pdfPageIdx)
            .putExtra(PdfSnipActivity.EXTRA_CONFIRM_LABEL, confirmLabel)
        pdfSnipLauncher.launch(intent)
    }

    private fun insertImageOntoSplitTopPage(file: File, bmpW: Int, bmpH: Int) {
        val topNb = splitNotebook ?: run {
            insertImageOntoCurrentPage(file, bmpW, bmpH)
            return
        }
        val page = splitPages.getOrNull(splitPageIdx) ?: run {
            insertImageOntoCurrentPage(file, bmpW, bmpH)
            return
        }
        val paneRect = penManager.getPaneRect(true)
        val canvasW = paneRect.width().takeIf { it > 0 } ?: penManager.canvasWidth.takeIf { it > 0 } ?: surfaceView.width.coerceAtLeast(800)
        val canvasH = paneRect.height().takeIf { it > 0 } ?: (surfaceView.height / 2).coerceAtLeast(600)

        val aspect = if (bmpW > 0 && bmpH > 0) bmpW.toFloat() / bmpH.toFloat() else 1.4f
        val targetW = (canvasW * 0.72f).coerceAtLeast(180f)
        val targetH = (targetW / aspect).coerceAtMost(canvasH * 0.65f)
        val finalW = targetH * aspect

        val vp = penManager.getViewportState(true)
        val centerPageX = vp.screenToPageX(canvasW * 0.5f)
        val topPageY = vp.screenToPageY(canvasH * 0.14f)

        val image = PageImage(
            id = UUID.randomUUID().toString(),
            pageId = page.id,
            filePath = file.absolutePath,
            x = (centerPageX - finalW / 2f).coerceAtLeast(16f),
            y = topPageY.coerceAtLeast(16f),
            width = finalW,
            height = targetH,
            zOrder = splitPageImages.size,
        )
        splitPageImages += image
        val snapshot = splitPageImages.toList()
        ioExecutor.execute { repository.upsertPageImage(topNb.id, image) }
        penManager.createObservable()
            .map { pm ->
                pm.updatePageImagesAndRender(true, snapshot)
                pm
            }
            .subscribe({
                mainHandler.post { enterLassoMode(image.id, forceTopPane = true) }
            }, { it.printStackTrace() })
    }

    private fun handleSnipResult(file: File, w: Int, h: Int) {
        if (snipDropToTopPane) {
            snipDropToTopPane = false
            insertImageOntoSplitTopPage(file, w, h)
            return
        }
        if (!snipAskDestination) {
            insertImageOntoCurrentPage(file, w, h)
            return
        }

        val actions = listOf(
            EditorialSheetHelper.SheetAction(
                title = "Insert on Current Page",
                subtitle = "Places the snip right here for moving and resizing",
            ) { insertImageOntoCurrentPage(file, w, h) },
            EditorialSheetHelper.SheetAction(
                title = "Insert on New Page Here",
                subtitle = "Creates a fresh lined page and drops the snip at the top",
            ) {
                val nb = notebook ?: return@SheetAction
                saveCurrentPageAsync {
                    ioExecutor.execute {
                        val newPage = repository.addPage(nb.id, PageTemplate.LINED)
                        mainHandler.post {
                            pages += newPage
                            currentPageIdx = pages.lastIndex
                            syncPageHeaderUi()
                            loadPageIntoCanvas(newPage) {
                                insertImageOntoCurrentPage(file, w, h)
                            }
                        }
                    }
                }
            },
            EditorialSheetHelper.SheetAction(
                title = "Send to Another Notebook...",
                subtitle = "Paste into an existing notebook or create a new one",
            ) { showSendSnipToNotebookDialog(file, w, h) },
            EditorialSheetHelper.SheetAction(
                title = "Copy to Snip Clipboard Only",
                subtitle = "Paste later from the Image menu in any notebook",
            ) { Toast.makeText(this, "Snip copied — paste from Image menu in any note", Toast.LENGTH_LONG).show() },
        )
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = "Snip Ready",
                subtitle = "Where would you like to place this capture?",
                actions = actions,
                closeText = "Close",
            ),
        )
    }

    private fun showSendSnipToNotebookDialog(file: File, w: Int, h: Int) {
        val allNotes = repository.listNotebooks(null).filter { it.id != notebook?.id }

        fun sendTo(targetNb: NotebookRecord?) {
            ioExecutor.execute {
                val resolved = targetNb
                    ?: repository.createNotebook("${notebook?.title ?: "Note"} Snips", notebook?.folderId, PageTemplate.LINED)
                val targetPages = repository.listPages(resolved.id)
                val targetPage = targetPages.lastOrNull() ?: repository.addPage(resolved.id, resolved.defaultTemplate)
                val copied = repository.copyImageToStorage(file)
                val aspect = if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 1.5f
                val canvasW = penManager.canvasWidth.takeIf { it > 0 } ?: 1754
                val targetW = canvasW * 0.78f
                val targetH = (targetW / aspect).coerceAtMost(1100f)
                val img = PageImage(
                    id = UUID.randomUUID().toString(),
                    pageId = targetPage.id,
                    filePath = copied.absolutePath,
                    x = (canvasW - targetH * aspect) / 2f,
                    y = 60f,
                    width = targetH * aspect,
                    height = targetH,
                    zOrder = repository.listPageImages(targetPage.id).size,
                )
                repository.upsertPageImage(resolved.id, img)
                mainHandler.post {
                    Toast.makeText(this, "Snip added to \"${resolved.title}\"", Toast.LENGTH_SHORT).show()
                    val openIntent = Intent(this, NoteEditorActivity::class.java)
                        .putExtra(EXTRA_NOTEBOOK_ID, resolved.id)
                        .putExtra(EXTRA_PAGE_INDEX, (targetPages.size - 1).coerceAtLeast(0))
                    startActivity(openIntent)
                }
            }
        }

        val actions = mutableListOf(
            EditorialSheetHelper.SheetAction(
                title = "+ New Lined Notebook for This Snip",
                subtitle = "Creates \"${notebook?.title ?: "Note"} Snips\"",
                badge = "NEW",
            ) { sendTo(null) },
        )
        allNotes.forEach { target ->
            actions += EditorialSheetHelper.SheetAction(
                title = target.title,
                subtitle = "${target.pageCount} page(s)  •  appends to last page",
            ) { sendTo(target) }
        }

        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = "Paste Snip Into Notebook",
                subtitle = "Select destination notebook",
                actions = actions,
                closeText = "Cancel",
            ),
        )
    }

    // ---- Surface & Page Loading ----

    private fun subscribeSurfaceChanged() {
        surfaceChangedFilter.dispose()
        surfaceChangedFilter.subscribeThrottleLast(250) {
            renderToSurfaceView()
        }
    }

    private fun requestAttachNoteView() {
        if (surfaceView.width > 0 && surfaceView.height > 0) {
            surfaceChangedFilter.onNext(true)
        }
    }

    private val repostLoadedPageRunnable: Runnable = Runnable {
        if (isFinishing || isDestroyed || !pendingSurfaceRepost) return@Runnable
        if (surfaceRepostAttempts >= MAX_SURFACE_REPOST_ATTEMPTS) {
            pendingSurfaceRepost = false
            return@Runnable
        }
        surfaceRepostAttempts++
        if (surfaceView.width > 0 && surfaceView.height > 0 && surfaceView.holder.surface?.isValid == true) {
            applyCurrentPenStateToScreen()
        } else {
            mainHandler.postDelayed(repostLoadedPageRunnable, SURFACE_REPOST_RETRY_MS)
        }
    }

    private fun scheduleSurfaceRepostRetry() {
        if (isFinishing || isDestroyed) return
        pendingSurfaceRepost = true
        if (surfaceRepostAttempts >= MAX_SURFACE_REPOST_ATTEMPTS) return
        mainHandler.removeCallbacks(repostLoadedPageRunnable)
        mainHandler.postDelayed(repostLoadedPageRunnable, SURFACE_REPOST_RETRY_MS)
    }

    private fun renderToSurfaceView() {
        if (isFinishing || isDestroyed) return
        Log.d(TAG, "renderToSurfaceView")
        val isSplit = binding.splitTopPane.visibility == View.VISIBLE
        if (!isSplit && surfaceView.height > 0) {
            fullScreenCanvasHeightPx = maxOf(fullScreenCanvasHeightPx, surfaceView.height)
            if (surfaceView.width > 0 && surfaceView.height >= surfaceView.width) {
                AppUiPrefs.setLastMeasuredCanvasSizePx(this, surfaceView.width, surfaceView.height)
            }
        }
        val logicalH = computeLogicalPageHeightPx()
        val activePage = pages.getOrNull(currentPageIdx)
        val nb = notebook
        val host = surfaceView
        if (host.width <= 0 || host.height <= 0) {
            return
        }
        val overlayExcludeView = if (zenFullscreen && binding.btnExitZen.visibility == View.VISIBLE) {
            binding.btnExitZen
        } else {
            null
        }
        val callback = getRawInputCallback()
        val excludeViews = collectOverlayExcludeViews()

        // Execute host attachment on PenManager's single serial worker thread (NOT a separate RxManager thread)
        // so attachHostView, bitmap creation, PDF rendering, and renderToScreen can NEVER race!
        penManager.createObservable()
            .map { pm ->
                pm.setLogicalPageHeightPx(logicalH)
                if (activePage != null) {
                    pm.pageTemplate = activePage.template
                    pm.setPdfBackground(nb?.pdfPath, activePage.pdfPageIndex)
                }
                pm.setRawDrawingEnabled(false)
                pm.attachHostView(host, overlayExcludeView, true, callback)
                pm.setViewPoint(host)
                if (excludeViews.isNotEmpty()) {
                    pm.setExcludeRectViews(excludeViews)
                }
                pm
            }
            .subscribe({
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (!initialPageLoaded && activePage != null) {
                        initialPageLoaded = true
                        loadPageIntoCanvas(activePage, null)
                    } else if (lassoMode) {
                        if (binding.lassoOverlay.visibility == View.VISIBLE) {
                            runOnPenThread { pm ->
                                pm.setRawDrawingRenderEnabled(false)
                                pm.setRawInputReaderEnable(false)
                                pm.renderToScreen()
                            }
                        } else {
                            armHardwareLassoDash()
                        }
                    } else {
                        applyCurrentPenStateToScreen()
                    }
                    if (palmLockEnabled) {
                        TouchUtils.disableFingerTouchOnView(this@NoteEditorActivity, surfaceView)
                    }
                }
            }, { it.printStackTrace() })
    }

    private fun loadPageIntoCanvas(page: PageRecord, onLoadedMainThread: (() -> Unit)?) {
        if (isContinuousNotebook) {
            val targetIdx = pages.indexOfFirst { it.id == page.id }.coerceAtLeast(0)
            loadContinuousNotebookIntoCanvas(targetIdx, onLoadedMainThread)
            return
        }
        val pdfPath = notebook?.pdfPath
        val nbId = notebook?.id ?: page.notebookId
        penManager.setLogicalPageHeightPx(computeLogicalPageHeightPx())
        ioExecutor.execute {
            val shapes = repository.loadPageShapes(page.id)
            val images = repository.listPageImages(page.id)
            val tapes = repository.listPageTapes(page.id)
            val restoredHistory = NotebookHistoryStore.loadHistory(applicationContext, nbId, page.id, shapes)
            penManager.createObservable()
                .map { pm ->
                    val posted = pm.loadPageContent(shapes, page.template, page.customTemplateId, pdfPath, page.pdfPageIndex, images, tapes)
                    pm.restoreHistorySnapshot(false, restoredHistory)
                    // Keep raw-drawing render PAUSED until resumeAfterToolSwitch() finishes its EPD settle delay,
                    // preventing Boox's hardware overlay from freezing over a freshly posted PDF frame!
                    pm.prepareCurrentPenStatePaused()
                    posted
                }
                .subscribe({ posted ->
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        currentPageImages = images.toMutableList()
                        currentPageTapes = tapes.toMutableList()
                        currentPageDirty = false
                        syncPageHeaderUi()
                        syncZoomPill(ViewportState.IDENTITY)
                        if (posted) {
                            pendingSurfaceRepost = false
                            surfaceRepostAttempts = 0
                            mainHandler.removeCallbacks(repostLoadedPageRunnable)
                            if (studyTapeMode) {
                                armStudyTapeDash()
                            } else if (!lassoMode) {
                                resumeAfterToolSwitch()
                            }
                        } else {
                            scheduleSurfaceRepostRetry()
                        }
                        onLoadedMainThread?.invoke()
                    }
                }, { it.printStackTrace() })
        }
    }

    private fun shiftShapeY(shape: com.notesalternative.app.pen.shape.Shape, deltaY: Float): com.notesalternative.app.pen.shape.Shape {
        if (kotlin.math.abs(deltaY) < 0.01f) return shape
        val src = shape.touchPointList ?: return shape
        val out = TouchPointList()
        for (p in src.points) {
            if (p == null) continue
            val copy = com.onyx.android.sdk.data.note.TouchPoint(p)
            copy.y = p.y + deltaY
            out.add(copy)
        }
        return ShapeUtils.cloneShape(shape, out)
    }

    private fun loadContinuousNotebookIntoCanvas(scrollToPageIdx: Int, onLoadedMainThread: (() -> Unit)?) {
        val nb = notebook ?: return
        autoAppendInFlight = false
        val initialSnapshot = pages.toList()
        if (initialSnapshot.isEmpty()) return
        val a4H = surfaceView.height.takeIf { it > 0 }
            ?: fullScreenCanvasHeightPx.takeIf { it > 0 }
            ?: 2480
        val pdfPath = nb.pdfPath
        ioExecutor.execute {
            val pagesSnapshot = initialSnapshot.toMutableList()
            var appendedPage: PageRecord? = null
            // Ensure non-PDF Continuous A4 notebooks always have >= 2 pages so users can
            // scroll smoothly down past Page 1 immediately without hitting minOy = 0.
            if (!nb.isPdfNotebook && pagesSnapshot.size == 1) {
                val lastP = pagesSnapshot.last()
                val extra = repository.addPage(nb.id, lastP.template, lastP.customTemplateId)
                pagesSnapshot += extra
                appendedPage = extra
            }
            val metas = ArrayList<PenManager.ContinuousPageMeta>(pagesSnapshot.size)
            val allVirtualShapes = ArrayList<com.notesalternative.app.pen.shape.Shape>()
            val allVirtualImages = ArrayList<PageImage>()
            val allVirtualTapes = ArrayList<StudyTape>()

            pagesSnapshot.forEachIndexed { idx, p ->
                val offsetY = idx * a4H.toFloat()
                metas += PenManager.ContinuousPageMeta(p.id, idx, p.template, p.customTemplateId, pdfPath, p.pdfPageIndex)
                for (s in repository.loadPageShapes(p.id)) {
                    allVirtualShapes += shiftShapeY(s, offsetY)
                }
                for (img in repository.listPageImages(p.id)) {
                    allVirtualImages += img.copy(y = img.y + offsetY)
                }
                for (t in repository.listPageTapes(p.id)) {
                    allVirtualTapes += t.copy(y = t.y + offsetY)
                }
            }

            val clampedIdx = scrollToPageIdx.coerceIn(0, pagesSnapshot.lastIndex)
            val initialVp = ViewportState(1f, 0f, -(clampedIdx * a4H).toFloat())
            val restoredHistory = NotebookHistoryStore.loadHistory(
                context = applicationContext,
                notebookId = nb.id,
                pageKey = NotebookHistoryStore.CONTINUOUS_PAGE_KEY,
                currentShapes = allVirtualShapes,
            )
            penManager.createObservable()
                .map { pm ->
                    val posted = pm.loadContinuousNotebookContent(
                        metas,
                        a4H,
                        allVirtualShapes,
                        allVirtualImages,
                        allVirtualTapes,
                        initialVp,
                    )
                    pm.restoreHistorySnapshot(false, restoredHistory)
                    pm.prepareCurrentPenStatePaused()
                    posted
                }
                .subscribe({ posted ->
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        if (appendedPage != null && pages.none { it.id == appendedPage.id }) {
                            pages += appendedPage
                        }
                        currentPageIdx = clampedIdx
                        currentPageImages = allVirtualImages.toMutableList()
                        currentPageTapes = allVirtualTapes.toMutableList()
                        currentPageDirty = false
                        syncPageHeaderUi()
                        syncZoomPill(penManager.viewportState)
                        if (posted) {
                            pendingSurfaceRepost = false
                            surfaceRepostAttempts = 0
                            mainHandler.removeCallbacks(repostLoadedPageRunnable)
                            if (studyTapeMode) {
                                armStudyTapeDash()
                            } else if (!lassoMode) {
                                resumeAfterToolSwitch()
                            }
                        } else {
                            scheduleSurfaceRepostRetry()
                        }
                        onLoadedMainThread?.invoke()
                    }
                }, { it.printStackTrace() })
        }
    }

    private fun updateContinuousScrollProgressAfterViewport(vp: ViewportState) {
        val nb = notebook ?: return
        if (!nb.isContinuousScroll || pages.isEmpty()) return
        val a4H = penManager.continuousA4PageHeight
        val paneRect = penManager.getPaneRect(false)
        val paneH = paneRect.height().takeIf { it > 0 } ?: surfaceView.height.coerceAtLeast(800)
        val centerPage = ContinuousPageMapper.pageIndexForVirtualY(
            vp.screenToPageY(paneH * 0.5f),
            a4H,
            pages.size,
        )
        if (centerPage != currentPageIdx) {
            currentPageIdx = centerPage
            OpenNotebooksManager.openOrUpdate(nb, currentPageIdx, pages.size)
            syncPageHeaderUi()
            syncJumpBackPill()
        }
        if (!nb.isPdfNotebook &&
            ContinuousPageMapper.shouldAutoAppendNextPage(vp.screenToPageY(paneH.toFloat()), a4H, pages.size)
        ) {
            autoAppendContinuousA4Page()
        }
    }

    private fun autoAppendContinuousA4Page() {
        val nb = notebook ?: return
        if (!nb.isContinuousScroll || nb.isPdfNotebook || autoAppendInFlight) return
        autoAppendInFlight = true
        val template = pages.lastOrNull()?.template ?: nb.defaultTemplate
        val customTplId = pages.lastOrNull()?.customTemplateId ?: nb.defaultCustomTemplateId
        ioExecutor.execute {
            val created = repository.addPage(nb.id, template, customTplId)
            mainHandler.post {
                if (notebook?.id != nb.id || !isContinuousNotebook) {
                    autoAppendInFlight = false
                    return@post
                }
                val newIdx = pages.size
                pages += created
                val meta = PenManager.ContinuousPageMeta(created.id, newIdx, created.template, created.customTemplateId, nb.pdfPath, created.pdfPageIndex)
                syncPageHeaderUi()
                penManager.createObservable()
                    .map { pm ->
                        pm.appendContinuousPageMeta(meta)
                        pm
                    }
                    .subscribe({
                        mainHandler.post {
                            autoAppendInFlight = false
                            if (studyTapeMode) {
                                armStudyTapeDash()
                            } else if (!lassoMode && !viewportGestureActive && isWindowClearForRawInput()) {
                                resumeAfterToolSwitch()
                            }
                        }
                    }, {
                        it.printStackTrace()
                        mainHandler.post {
                            autoAppendInFlight = false
                            if (!lassoMode && !studyTapeMode && !viewportGestureActive && isWindowClearForRawInput()) {
                                resumeAfterToolSwitch()
                            }
                        }
                    })
            }
        }
    }

    private fun captureCurrentJumpAnchor(): PageJumpHistory.JumpAnchor {
        val scrollY = if (isContinuousNotebook) {
            penManager.viewportState.offsetY
        } else {
            0f
        }
        return PageJumpHistory.JumpAnchor(
            pageIndex = currentPageIdx,
            scrollOffsetY = scrollY,
            isContinuous = isContinuousNotebook,
        )
    }

    private fun performJumpBack() {
        val currentAnchor = captureCurrentJumpAnchor()
        val target = pageJumpHistory.consumeJumpBack(currentAnchor, allowToggleBounce = true) ?: return
        val clampedIdx = target.pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        if (clampedIdx == currentPageIdx && !isContinuousNotebook) {
            syncJumpBackPill()
            return
        }
        val targetScrollY = if (isContinuousNotebook && target.isContinuous) target.scrollOffsetY else null
        switchToPage(
            targetIdx = clampedIdx,
            explicitJump = false,
            recordJump = false,
            targetContinuousOffsetY = targetScrollY,
        )
    }

    private fun switchToPage(
        targetIdx: Int,
        explicitJump: Boolean = false,
        recordJump: Boolean = true,
        targetContinuousOffsetY: Float? = null,
    ) {
        if (targetIdx !in pages.indices) return
        if (targetIdx == currentPageIdx && targetContinuousOffsetY == null) return
        if (lassoMode) exitLassoMode()
        if (recordJump) {
            pageJumpHistory.recordJump(
                from = captureCurrentJumpAnchor(),
                toPageIndex = targetIdx,
                explicitNonSequentialJump = explicitJump,
            )
        }
        if (isContinuousNotebook) {
            val a4H = penManager.continuousA4PageHeight
            currentPageIdx = targetIdx
            syncPageHeaderUi()
            syncJumpBackPill()
            val desiredOffsetY = if (targetContinuousOffsetY != null) {
                val totalH = pages.size * a4H
                val paneH = penManager.getPaneRect(false).height().takeIf { it > 0 } ?: a4H
                val minOffY = -(totalH - paneH).coerceAtLeast(0).toFloat()
                targetContinuousOffsetY.coerceIn(minOffY, 0f)
            } else {
                -(targetIdx * a4H).toFloat()
            }
            val targetVp = ViewportState(1f, 0f, desiredOffsetY)
            penManager.createObservable()
                .map { pm ->
                    pm.commitViewportAndRender(false, targetVp)
                    pm
                }
                .subscribe({
                    mainHandler.post {
                        syncZoomPill(penManager.viewportState)
                        runPostMotionDeghostCleanup {
                            if (studyTapeMode) armStudyTapeDash() else resumeAfterToolSwitch()
                        }
                    }
                }, { it.printStackTrace() })
            return
        }
        saveCurrentPageAsync {
            currentPageIdx = targetIdx
            val target = pages[currentPageIdx]
            syncPageHeaderUi()
            syncJumpBackPill()
            loadPageIntoCanvas(target, null)
        }
    }

    private fun addNewPageAndSwitch(showToast: Boolean = false) {
        val nb = notebook ?: return
        if (lassoMode) exitLassoMode()
        val template = if (nb.isPdfNotebook) {
            PageTemplate.LINED
        } else {
            pages.getOrNull(currentPageIdx)?.template ?: nb.defaultTemplate
        }
        val customTplId = if (nb.isPdfNotebook) {
            null
        } else {
            pages.getOrNull(currentPageIdx)?.customTemplateId ?: nb.defaultCustomTemplateId
        }
        saveCurrentPageAsync {
            ioExecutor.execute {
                val created = repository.addPage(nb.id, template, customTplId)
                mainHandler.post {
                    pages += created
                    currentPageIdx = pages.lastIndex
                    if (splitNotebook?.id == nb.id && splitPages.none { it.id == created.id }) {
                        splitPages += created
                        syncTopSplitHeaderOnly()
                    }
                    if (showToast) {
                        Toast.makeText(this, "Added page ${pages.size}", Toast.LENGTH_SHORT).show()
                    }
                    syncPageHeaderUi()
                    syncJumpBackPill()
                    if (isContinuousNotebook) {
                        val meta = PenManager.ContinuousPageMeta(created.id, currentPageIdx, created.template, created.customTemplateId, nb.pdfPath, created.pdfPageIndex)
                        val a4H = penManager.continuousA4PageHeight
                        val targetVp = ViewportState(1f, 0f, -(currentPageIdx * a4H).toFloat())
                        penManager.createObservable()
                            .map { pm ->
                                pm.appendContinuousPageMeta(meta)
                                pm.commitViewportAndRender(false, targetVp)
                                pm
                            }
                            .subscribe({
                                mainHandler.post {
                                    syncZoomPill(penManager.viewportState)
                                    resumeAfterToolSwitch()
                                }
                            }, { it.printStackTrace() })
                    } else {
                        loadPageIntoCanvas(created, null)
                    }
                }
            }
        }
    }

    private fun showInsertPageDialog() {
        val nb = notebook ?: return
        val defaultTpl = if (nb.isPdfNotebook) {
            AppUiPrefs.getDefaultTemplate(this)
        } else {
            pages.getOrNull(currentPageIdx)?.template ?: nb.defaultTemplate
        }
        val curNum = currentPageIdx + 1
        val actions = listOf(
            EditorialSheetHelper.SheetAction(
                title = "Insert Page After Current",
                subtitle = "Adds a ${defaultTpl.label} page as Page ${curNum + 1}",
                badge = "AFTER",
            ) { insertNewPageRelative(insertBefore = false, template = defaultTpl) },
            EditorialSheetHelper.SheetAction(
                title = "Insert Page Before Current",
                subtitle = "Adds a ${defaultTpl.label} page right at Page $curNum",
                badge = "BEFORE",
            ) { insertNewPageRelative(insertBefore = true, template = defaultTpl) },
            EditorialSheetHelper.SheetAction(
                title = "Insert After with Custom Template...",
                subtitle = "Pick Blank, Ruled, Grid, Dot Grid, or Cornell",
            ) { showChooseTemplateAndInsertDialog(insertBefore = false, defaultTpl = defaultTpl) },
            EditorialSheetHelper.SheetAction(
                title = "Insert Before with Custom Template...",
                subtitle = "Pick Blank, Ruled, Grid, Dot Grid, or Cornell",
            ) { showChooseTemplateAndInsertDialog(insertBefore = true, defaultTpl = defaultTpl) },
        )
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = "Insert Page",
                subtitle = "Current page: $curNum of ${pages.size.coerceAtLeast(1)}  •  ${defaultTpl.label}",
                actions = actions,
                closeText = "Cancel",
            ),
        )
    }

    private fun showChooseTemplateAndInsertDialog(insertBefore: Boolean, defaultTpl: PageTemplate) {
        val curCustomId = pages.getOrNull(currentPageIdx)?.customTemplateId
        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()
        for (tpl in PageTemplate.values()) {
            val isCur = curCustomId == null && tpl == defaultTpl
            actions += EditorialSheetHelper.SheetAction(
                title = tpl.label,
                selected = isCur,
                badge = if (isCur) "CURRENT" else null,
            ) {
                insertNewPageRelative(insertBefore = insertBefore, template = tpl, customTemplateId = null)
            }
        }
        for (rec in CustomTemplateStore.listTemplates(this)) {
            val isCur = curCustomId == rec.id
            actions += EditorialSheetHelper.SheetAction(
                title = rec.name,
                subtitle = if (rec.isPdf) "Custom Vector PDF Template" else "Custom Image Template",
                selected = isCur,
                badge = if (isCur) "CURRENT" else if (rec.isPdf) "PDF" else "IMG",
            ) {
                insertNewPageRelative(insertBefore = insertBefore, template = PageTemplate.BLANK, customTemplateId = rec.id)
            }
        }
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = if (insertBefore) "Insert Page Before" else "Insert Page After",
                subtitle = "Choose paper template for the new page",
                actions = actions,
                closeText = "Cancel",
            ),
        )
    }

    private fun insertNewPageRelative(
        insertBefore: Boolean,
        template: PageTemplate,
        customTemplateId: String? = null,
    ) {
        val nb = notebook ?: return
        if (lassoMode) exitLassoMode()
        val targetIdx = if (insertBefore) {
            currentPageIdx.coerceAtLeast(0)
        } else {
            (currentPageIdx + 1).coerceIn(0, pages.size)
        }
        saveCurrentPageAsync {
            ioExecutor.execute {
                repository.insertPageAt(nb.id, targetIdx, template, customTemplateId)
                val refreshed = repository.listPages(nb.id).toMutableList()
                NotebookThumbnailCache.invalidateNotebook(this, nb.id)
                mainHandler.post {
                    if (refreshed.isEmpty()) return@post
                    pages = refreshed
                    currentPageIdx = targetIdx.coerceIn(0, pages.lastIndex)
                    pageJumpHistory.onPageInsertedAt(targetIdx, pages.size)
                    if (splitNotebook?.id == nb.id) {
                        splitPages = refreshed.toMutableList()
                        splitPageIdx = SplitScreenGeometry.adjustSplitIndexAfterInsert(
                            splitPageIdx = splitPageIdx,
                            insertedAtIdx = targetIdx,
                            newPageCount = splitPages.size,
                        )
                        syncTopSplitHeaderOnly()
                    }
                    syncPageHeaderUi()
                    syncJumpBackPill()
                    loadPageIntoCanvas(pages[currentPageIdx], null)
                    Toast.makeText(
                        this,
                        "Inserted page ${currentPageIdx + 1} / ${pages.size}",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun scheduleAutoSave() {
        mainHandler.removeCallbacks(autoSaveRunnable)
        mainHandler.postDelayed(autoSaveRunnable, AUTO_SAVE_DELAY_MS)
    }

    private fun partitionVirtualShapesByPage(
        virtualShapes: List<com.notesalternative.app.pen.shape.Shape>,
        pageCount: Int,
        a4H: Int,
    ): List<MutableList<com.notesalternative.app.pen.shape.Shape>> {
        val buckets = List(pageCount) { mutableListOf<com.notesalternative.app.pen.shape.Shape>() }
        for (s in virtualShapes) {
            val br = s.boundingRect
            val centerY = br?.centerY() ?: s.touchPointList?.points?.firstOrNull()?.y ?: 0f
            val pIdx = ContinuousPageMapper.pageIndexForVirtualY(centerY, a4H, pageCount)
            val local = shiftShapeY(s, -(pIdx * a4H).toFloat())
            buckets[pIdx] += local
        }
        return buckets
    }

    private fun saveCurrentPageAsync(onSavedMainThread: (() -> Unit)?) {
        val nb = notebook
        val pageIdx = currentPageIdx
        val page = pages.getOrNull(pageIdx)
        if (nb == null || page == null || !currentPageDirty) {
            onSavedMainThread?.invoke()
            return
        }
        val nbId = nb.id
        if (nb.isContinuousScroll) {
            val pagesSnapshot = pages.toList()
            val a4H = penManager.continuousA4PageHeight
            penManager.createObservable()
                .map { pm ->
                    Triple(pm.snapshotShapesAndHistory(false), pm.canvasWidth, a4H)
                }
                .subscribe({ (snap, w, pageH) ->
                    val allVirtualShapes = snap.shapes
                    val historySnapshot = snap.history
                    currentPageDirty = false
                    val now = System.currentTimeMillis()
                    val (saveW, _) = PagePreviewGeometry.resolveSaveDimensions(
                        canvasWidthPx = w,
                        canvasHeightPx = pageH,
                        logicalPageHeightPx = pageH,
                        existingPageWidthPx = pagesSnapshot.firstOrNull()?.widthPx ?: 0,
                        existingPageHeightPx = pageH,
                    )
                    val buckets = partitionVirtualShapesByPage(allVirtualShapes, pagesSnapshot.size, pageH)
                    ioExecutor.execute {
                        pagesSnapshot.forEachIndexed { idx, p ->
                            repository.savePageShapes(nbId, p.id, buckets[idx], saveW, pageH)
                        }
                        NotebookHistoryStore.saveHistory(
                            context = applicationContext,
                            notebookId = nbId,
                            pageKey = NotebookHistoryStore.CONTINUOUS_PAGE_KEY,
                            currentShapes = allVirtualShapes,
                            snapshot = historySnapshot,
                        )
                        NotebookThumbnailCache.invalidateNotebook(this, nbId)
                        mainHandler.post {
                            pages.indices.forEach { i ->
                                pages[i] = pages[i].copy(updatedAt = now, widthPx = saveW, heightPx = pageH)
                            }
                            if (splitNotebook?.id == nbId && !splitPageDirty) {
                                loadSplitTopPageIntoCanvas()
                            }
                            onSavedMainThread?.invoke()
                        }
                    }
                }, {
                    it.printStackTrace()
                    onSavedMainThread?.let { cb -> mainHandler.post(cb) }
                })
            return
        }
        val pageId = page.id
        penManager.createObservable()
            .map { pm ->
                Triple(pm.snapshotShapesAndHistory(false), pm.canvasWidth, pm.canvasHeight)
            }
            .subscribe({ (snap, w, h) ->
                val shapes = snap.shapes
                val historySnapshot = snap.history
                currentPageDirty = false
                val now = System.currentTimeMillis()
                val (saveW, saveH) = PagePreviewGeometry.resolveSaveDimensions(
                    canvasWidthPx = w,
                    canvasHeightPx = h,
                    logicalPageHeightPx = penManager.logicalPageHeightPx,
                    existingPageWidthPx = page.widthPx,
                    existingPageHeightPx = page.heightPx,
                )
                if (pageIdx in pages.indices && pages[pageIdx].id == pageId) {
                    pages[pageIdx] = pages[pageIdx].copy(updatedAt = now, widthPx = saveW, heightPx = saveH)
                }
                ioExecutor.execute {
                    repository.savePageShapes(nbId, pageId, shapes, saveW, saveH)
                    NotebookHistoryStore.saveHistory(
                        context = applicationContext,
                        notebookId = nbId,
                        pageKey = pageId,
                        currentShapes = shapes,
                        snapshot = historySnapshot,
                    )
                    NotebookThumbnailCache.invalidateNotebook(this, nbId)
                    com.notesalternative.app.data.HandwritingOcrEngine.enqueueBackgroundPageIndex(
                        repository = repository,
                        notebookId = nbId,
                        pageId = pageId,
                        editorWidthPx = saveW,
                        editorHeightPx = saveH,
                    )
                    mainHandler.post {
                        if (splitNotebook?.id == nbId &&
                            splitPages.getOrNull(splitPageIdx)?.id == pageId &&
                            !splitPageDirty
                        ) {
                            loadSplitTopPageIntoCanvas()
                        }
                        onSavedMainThread?.invoke()
                    }
                }
            }, {
                it.printStackTrace()
                if (onSavedMainThread != null) {
                    mainHandler.post(onSavedMainThread)
                }
            })
    }

    private fun flushSaveBlockingIfDirty() {
        if (!currentPageDirty) return
        val nb = notebook ?: return
        if (nb.isContinuousScroll) {
            try {
                val pagesSnapshot = pages.toList()
                if (pagesSnapshot.isEmpty()) return
                val a4H = penManager.continuousA4PageHeight
                val (saveW, _) = PagePreviewGeometry.resolveSaveDimensions(
                    canvasWidthPx = penManager.canvasWidth,
                    canvasHeightPx = a4H,
                    logicalPageHeightPx = a4H,
                    existingPageWidthPx = pagesSnapshot.first().widthPx,
                    existingPageHeightPx = a4H,
                )
                val snap = penManager.snapshotShapesAndHistory(false)
                val buckets = partitionVirtualShapesByPage(snap.shapes, pagesSnapshot.size, a4H)
                currentPageDirty = false
                pagesSnapshot.forEachIndexed { idx, p ->
                    repository.savePageShapes(nb.id, p.id, buckets[idx], saveW, a4H)
                }
                NotebookHistoryStore.saveHistory(
                    context = applicationContext,
                    notebookId = nb.id,
                    pageKey = NotebookHistoryStore.CONTINUOUS_PAGE_KEY,
                    currentShapes = snap.shapes,
                    snapshot = snap.history,
                )
                NotebookThumbnailCache.invalidateNotebook(this, nb.id)
            } catch (t: Throwable) {
                t.printStackTrace()
            }
            return
        }
        val page = pages.getOrNull(currentPageIdx) ?: return
        try {
            val snap = penManager.snapshotShapesAndHistory(false)
            val (saveW, saveH) = PagePreviewGeometry.resolveSaveDimensions(
                canvasWidthPx = penManager.canvasWidth,
                canvasHeightPx = penManager.canvasHeight,
                logicalPageHeightPx = penManager.logicalPageHeightPx,
                existingPageWidthPx = page.widthPx,
                existingPageHeightPx = page.heightPx,
            )
            currentPageDirty = false
            repository.savePageShapes(nb.id, page.id, snap.shapes, saveW, saveH)
            NotebookHistoryStore.saveHistory(
                context = applicationContext,
                notebookId = nb.id,
                pageKey = page.id,
                currentShapes = snap.shapes,
                snapshot = snap.history,
            )
            NotebookThumbnailCache.invalidateNotebook(this, nb.id)
            com.notesalternative.app.data.HandwritingOcrEngine.enqueueBackgroundPageIndex(
                repository = repository,
                notebookId = nb.id,
                pageId = page.id,
                editorWidthPx = saveW,
                editorHeightPx = saveH,
            )
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    private fun performUndo(topPane: Boolean = lastEditedTopPane && penManager.isSplitModeEnabled) {
        penManager.createObservable()
            .map { pm -> pm.undoAndRender(topPane) }
            .subscribe({ changed ->
                if (changed) {
                    mainHandler.post { resumeAfterToolSwitch() }
                }
            }, { it.printStackTrace() })
    }

    private fun performRedo(topPane: Boolean = lastEditedTopPane && penManager.isSplitModeEnabled) {
        penManager.createObservable()
            .map { pm -> pm.redoAndRender(topPane) }
            .subscribe({ changed ->
                if (changed) {
                    mainHandler.post { resumeAfterToolSwitch() }
                }
            }, { it.printStackTrace() })
    }

    private fun togglePalmLock() {
        palmLockEnabled = !palmLockEnabled
        if (palmLockEnabled) {
            TouchUtils.disableFingerTouchOnView(this, surfaceView)
            Toast.makeText(this, "Palm lock ON (canvas stylus-only)", Toast.LENGTH_SHORT).show()
        } else {
            TouchUtils.enableFingerTouch(this)
            Toast.makeText(this, "Palm lock OFF (finger gestures enabled)", Toast.LENGTH_SHORT).show()
        }
        syncPalmButton()
    }

    private fun performFullRefresh() {
        runCatching { EpdController.clearTransientUpdate(false) }
        penManager.createObservable()
            .map { pm ->
                pm.setRawDrawingRenderEnabled(false)
                pm.redrawAllShapesToBitmap()
                // Silently update the SurfaceView buffer without firing a trailing Regal post,
                // then trigger ONE single crisp GC16 full-screen refresh matching Boox Notes.
                pm.renderToScreenSuppressingIntermediatePost()
                pm
            }
            .subscribe({
                mainHandler.post {
                    runCatching { EpdController.repaintEveryThing(UpdateMode.GC) }
                    mainHandler.postDelayed({
                        if (!lassoMode) {
                            resumeAfterToolSwitch()
                        } else if (binding.lassoOverlay.visibility != View.VISIBLE) {
                            armHardwareLassoDash()
                        }
                    }, 180L)
                }
            }, { it.printStackTrace() })
    }

    private fun showCustomDialogPausingRawDrawing(
        dialog: AlertDialog,
        onDismissExtra: (() -> Unit)? = null,
    ) {
        activeDialogCount++
        pauseRawDrawing()
        dialog.setOnDismissListener {
            onDismissExtra?.invoke()
            activeDialogCount = (activeDialogCount - 1).coerceAtLeast(0)
            FullscreenHelper.applyFullscreen(this)
            if (activeDialogCount == 0 && !lassoMode && !launchingExternalActivity) {
                resumeRawDrawing(true, true, PenEvent.POPUP_RESUME_PEN_TIME_MS)
            }
        }
        FullscreenHelper.showDialogImmersive(dialog)
    }

    // ---- Paper Editorial Settings Sheet ----

    private fun showBooxSettingsDialog() {
        val activePage = pages.getOrNull(currentPageIdx)
        val nb = notebook
        val sheetBinding = DialogEditorSettingsBinding.inflate(layoutInflater)
        sheetBinding.root.clipToOutline = true
        val dialog = EditorialSheetHelper.createSheetDialog(
            activity = this,
            contentView = sheetBinding.root,
            maxWidthDp = 660,
            widthFraction = 0.92f,
            fixedHeightDp = 540,
        )

        val refreshEditorScroll = EditorialSheetHelper.attachEinkScrollIndicator(
            scrollView = sheetBinding.editorSettingsScroll,
            scrollRail = sheetBinding.editorSettingsScrollRail,
            indicatorContainer = sheetBinding.editorSettingsScrollHintContainer,
            indicatorLabel = sheetBinding.txtEditorSettingsScrollHint,
            rootToInvalidate = sheetBinding.root,
        )

        fun selectEditorTab(tab: EditorSettingsTab, invalidateEink: Boolean = true) {
            SettingsTabNavigation.lastEditorTab = tab
            sheetBinding.panelEdPage.visibility = if (tab == EditorSettingsTab.PAGE) View.VISIBLE else View.GONE
            sheetBinding.panelEdWriting.visibility = if (tab == EditorSettingsTab.WRITING) View.VISIBLE else View.GONE
            sheetBinding.panelEdDisplay.visibility = if (tab == EditorSettingsTab.DISPLAY) View.VISIBLE else View.GONE
            sheetBinding.panelEdTools.visibility = if (tab == EditorSettingsTab.TOOLS) View.VISIBLE else View.GONE

            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabEdPage,
                sheetBinding.iconTabEdPage,
                sheetBinding.labelTabEdPage,
                tab == EditorSettingsTab.PAGE,
            )
            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabEdWriting,
                sheetBinding.iconTabEdWriting,
                sheetBinding.labelTabEdWriting,
                tab == EditorSettingsTab.WRITING,
            )
            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabEdDisplay,
                sheetBinding.iconTabEdDisplay,
                sheetBinding.labelTabEdDisplay,
                tab == EditorSettingsTab.DISPLAY,
            )
            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabEdTools,
                sheetBinding.iconTabEdTools,
                sheetBinding.labelTabEdTools,
                tab == EditorSettingsTab.TOOLS,
            )

            sheetBinding.editorSettingsScroll.scrollTo(0, 0)
            refreshEditorScroll()
            if (invalidateEink) {
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }
        }

        sheetBinding.tabEdPage.setOnClickListener { selectEditorTab(EditorSettingsTab.PAGE) }
        sheetBinding.tabEdWriting.setOnClickListener { selectEditorTab(EditorSettingsTab.WRITING) }
        sheetBinding.tabEdDisplay.setOnClickListener { selectEditorTab(EditorSettingsTab.DISPLAY) }
        sheetBinding.tabEdTools.setOnClickListener { selectEditorTab(EditorSettingsTab.TOOLS) }

        sheetBinding.txtSettingsTitle.text = nb?.title ?: "Notebook Settings"
        val pageMeta = if (activePage?.isPdfPage == true) {
            "Page ${currentPageIdx + 1} of ${pages.size.coerceAtLeast(1)}  •  PDF p.${activePage.pdfPageIndex + 1}"
        } else {
            val tplLabel = CustomTemplateStore.getDisplayLabel(this, activePage?.template, activePage?.customTemplateId)
            "Page ${currentPageIdx + 1} of ${pages.size.coerceAtLeast(1)}  •  $tplLabel"
        }
        sheetBinding.txtSettingsSubtitle.text = pageMeta

        fun syncCurrentPageOutlineCard() {
            val curPage = pages.getOrNull(currentPageIdx)
            val title = curPage?.title.orEmpty()
            val starred = curPage?.isBookmarked == true
            sheetBinding.txtCurrentPageTitle.text = if (title.isNotBlank()) title else "Untitled page"
            sheetBinding.btnTogglePageBookmark.text = if (starred) "★ Starred" else "☆ Star"
            EditorialSheetHelper.styleSegment(sheetBinding.btnTogglePageBookmark, starred)
        }
        syncCurrentPageOutlineCard()

        sheetBinding.btnTogglePageBookmark.setOnClickListener {
            toggleCurrentPageBookmark()
            syncCurrentPageOutlineCard()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.btnEditPageTitle.setOnClickListener {
            dialog.dismiss()
            showEditCurrentPageTitleDialog()
        }
        sheetBinding.btnSearchNotebookText.setOnClickListener {
            dialog.dismiss()
            launchFullScreenPageOverview(PageOverviewActivity.TAB_SEARCH)
        }

        fun syncRefreshSegments() {
            val enabled = penBundle.isEnablePenUpRefresh
            val ms = penBundle.penUpRefreshTimeMs
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segRefreshOff, !enabled)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segRefresh300, enabled && ms <= 350)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segRefresh450, enabled && ms in 351..550)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segRefresh700, enabled && ms > 550)
        }

        fun applyPenUpRefresh(enabled: Boolean, ms: Int) {
            penBundle.isEnablePenUpRefresh = enabled
            if (enabled) penBundle.penUpRefreshTimeMs = ms
            saveUserPrefs()
            runOnPenThread { pm ->
                pm.setPenUpRefreshEnabled(penBundle.isEnablePenUpRefresh)
                pm.setPenUpRefreshTimeMs(penBundle.penUpRefreshTimeMs)
            }
            syncRefreshSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        sheetBinding.segRefreshOff.setOnClickListener { applyPenUpRefresh(false, penBundle.penUpRefreshTimeMs) }
        sheetBinding.segRefresh300.setOnClickListener { applyPenUpRefresh(true, 300) }
        sheetBinding.segRefresh450.setOnClickListener { applyPenUpRefresh(true, 450) }
        sheetBinding.segRefresh700.setOnClickListener { applyPenUpRefresh(true, 700) }
        syncRefreshSegments()

        fun syncDeghostSegments() {
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segDeghostRegal, !fullRefreshAfterMotion)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segDeghostGc, fullRefreshAfterMotion)
        }

        fun applyDeghostMode(useFullGc: Boolean) {
            fullRefreshAfterMotion = useFullGc
            saveUserPrefs()
            syncDeghostSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        sheetBinding.segDeghostRegal.setOnClickListener { applyDeghostMode(false) }
        sheetBinding.segDeghostGc.setOnClickListener { applyDeghostMode(true) }
        syncDeghostSegments()

        // Highlighter E-Ink Darkness Selector (Light / Medium / Dark / Extra Dark)
        fun syncHighlighterDarknessSegments() {
            val mode = AppUiPrefs.getHighlighterDarkness(this)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segHlLight, mode == AppUiPrefs.HighlighterDarkness.LIGHT)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segHlMedium, mode == AppUiPrefs.HighlighterDarkness.MEDIUM)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segHlDark, mode == AppUiPrefs.HighlighterDarkness.DARK)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segHlExtra, mode == AppUiPrefs.HighlighterDarkness.EXTRA_DARK)
        }

        fun applyHighlighterDarkness(next: AppUiPrefs.HighlighterDarkness) {
            if (AppUiPrefs.getHighlighterDarkness(this) == next) return
            AppUiPrefs.setHighlighterDarkness(this, next)
            NotebookThumbnailCache.invalidateAll(this)
            syncHighlighterDarknessSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            runOnPenThread { pm ->
                pm.refreshHighlighterDisplayAndRedraw()
            }
        }

        sheetBinding.segHlLight.setOnClickListener { applyHighlighterDarkness(AppUiPrefs.HighlighterDarkness.LIGHT) }
        sheetBinding.segHlMedium.setOnClickListener { applyHighlighterDarkness(AppUiPrefs.HighlighterDarkness.MEDIUM) }
        sheetBinding.segHlDark.setOnClickListener { applyHighlighterDarkness(AppUiPrefs.HighlighterDarkness.DARK) }
        sheetBinding.segHlExtra.setOnClickListener { applyHighlighterDarkness(AppUiPrefs.HighlighterDarkness.EXTRA_DARK) }
        syncHighlighterDarknessSegments()

        fun syncAutoShapeSegments() {
            val enabled = penBundle.isEnableAutoShape
            val ms = penBundle.autoShapeHoldMs
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segShapeOff, !enabled)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segShape350, enabled && ms <= 420)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segShape550, enabled && ms in 421..670)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segShape800, enabled && ms in 671..950)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segShape1100, enabled && ms > 950)
        }

        fun applyAutoShape(enabled: Boolean, ms: Int) {
            penBundle.isEnableAutoShape = enabled
            if (enabled) penBundle.autoShapeHoldMs = ms
            saveUserPrefs()
            syncAutoShapeSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        sheetBinding.segShapeOff.setOnClickListener { applyAutoShape(false, penBundle.autoShapeHoldMs) }
        sheetBinding.segShape350.setOnClickListener { applyAutoShape(true, 350) }
        sheetBinding.segShape550.setOnClickListener { applyAutoShape(true, 550) }
        sheetBinding.segShape800.setOnClickListener { applyAutoShape(true, 800) }
        sheetBinding.segShape1100.setOnClickListener { applyAutoShape(true, 1100) }
        syncAutoShapeSegments()

        // Stylus Side-Button Double-Click (Hover) Action Picker
        fun syncSideButtonSegments() {
            val a = sideButtonDoubleClickAction
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segBtnNone, a == SideButtonAction.NONE)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segBtnUndo, a == SideButtonAction.UNDO)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segBtnRedo, a == SideButtonAction.REDO)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segBtnLasso, a == SideButtonAction.TOGGLE_LASSO)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segBtnEraser, a == SideButtonAction.TOGGLE_ERASER)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segBtnLastPen, a == SideButtonAction.SWITCH_PREV_PEN)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segBtnRefresh, a == SideButtonAction.FULL_REFRESH)
        }

        fun applySideButtonAction(action: SideButtonAction) {
            sideButtonDoubleClickAction = action
            sideButtonDetector.reset()
            saveUserPrefs()
            syncSideButtonSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        sheetBinding.segBtnNone.setOnClickListener { applySideButtonAction(SideButtonAction.NONE) }
        sheetBinding.segBtnUndo.setOnClickListener { applySideButtonAction(SideButtonAction.UNDO) }
        sheetBinding.segBtnRedo.setOnClickListener { applySideButtonAction(SideButtonAction.REDO) }
        sheetBinding.segBtnLasso.setOnClickListener { applySideButtonAction(SideButtonAction.TOGGLE_LASSO) }
        sheetBinding.segBtnEraser.setOnClickListener { applySideButtonAction(SideButtonAction.TOGGLE_ERASER) }
        sheetBinding.segBtnLastPen.setOnClickListener { applySideButtonAction(SideButtonAction.SWITCH_PREV_PEN) }
        sheetBinding.segBtnRefresh.setOnClickListener { applySideButtonAction(SideButtonAction.FULL_REFRESH) }
        syncSideButtonSegments()

        // Page Flow Picker (Paged A4 vs Continuous Infinite Vertical Scroll A4)
        fun syncEditorFlowSegments() {
            val cont = notebook?.isContinuousScroll == true
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segEditorFlowPaged, !cont)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segEditorFlowContinuous, cont)
        }

        fun applyEditorScrollMode(nextMode: NotebookScrollMode) {
            val currentNb = notebook ?: return
            if (currentNb.scrollMode == nextMode) return
            saveCurrentPageAsync {
                repository.updateNotebookScrollMode(currentNb.id, nextMode)
                notebook = currentNb.copy(scrollMode = nextMode)
                syncEditorFlowSegments()
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                val targetPage = pages.getOrNull(currentPageIdx) ?: return@saveCurrentPageAsync
                loadPageIntoCanvas(targetPage, null)
            }
        }

        sheetBinding.segEditorFlowPaged.setOnClickListener { applyEditorScrollMode(NotebookScrollMode.PAGED) }
        sheetBinding.segEditorFlowContinuous.setOnClickListener { applyEditorScrollMode(NotebookScrollMode.CONTINUOUS) }
        syncEditorFlowSegments()

        // Visual Page Template Picker (hidden on PDF background pages)
        if (activePage != null && !activePage.isPdfPage && nb != null) {
            sheetBinding.sectionPageTemplate.visibility = View.VISIBLE
            var applyTemplateToAllPages = false
            var selectedTemplate = activePage.template
            var selectedCustomTemplateId = activePage.customTemplateId

            fun currentTemplateLabel(): String =
                CustomTemplateStore.getDisplayLabel(this, selectedTemplate, selectedCustomTemplateId)

            fun syncTemplateScopeUi() {
                EditorialSheetHelper.styleTrackSegment(sheetBinding.segTemplateScopePage, !applyTemplateToAllPages)
                EditorialSheetHelper.styleTrackSegment(sheetBinding.segTemplateScopeAll, applyTemplateToAllPages)
                val nonPdfCount = pages.count { !it.isPdfPage }.coerceAtLeast(1)
                val lbl = currentTemplateLabel()
                sheetBinding.btnApplyTemplateAllPages.text = if (nonPdfCount > 1) {
                    "Apply \"$lbl\" to All $nonPdfCount Pages"
                } else {
                    "Set \"$lbl\" as Notebook Default"
                }
            }

            fun applyTemplateToEntireNotebook(chosen: PageTemplate, chosenCustomId: String?) {
                val currentNb = notebook ?: nb
                val idx = currentPageIdx
                val now = System.currentTimeMillis()
                var changedCount = 0
                for (i in pages.indices) {
                    if (!pages[i].isPdfPage) {
                        pages[i] = pages[i].copy(template = chosen, customTemplateId = chosenCustomId, updatedAt = now)
                        changedCount++
                    }
                }
                notebook = currentNb.copy(
                    defaultTemplate = chosen,
                    defaultCustomTemplateId = chosenCustomId,
                    updatedAt = now,
                )
                selectedTemplate = chosen
                selectedCustomTemplateId = chosenCustomId
                val lbl = currentTemplateLabel()
                sheetBinding.txtSettingsSubtitle.text =
                    "Page ${idx + 1} of ${pages.size.coerceAtLeast(1)}  •  $lbl (All Pages)"
                syncTemplateScopeUi()
                ioExecutor.execute {
                    repository.updateAllPagesTemplate(currentNb.id, chosen, chosenCustomId)
                    NotebookThumbnailCache.invalidateNotebook(this, currentNb.id)
                }
                penManager.createObservable()
                    .map { pm ->
                        if (isContinuousNotebook) {
                            pm.updateAllContinuousPageTemplates(chosen, chosenCustomId)
                        } else {
                            pm.applyTemplateAndRender(chosen, chosenCustomId)
                        }
                        pm
                    }
                    .subscribe({}, { it.printStackTrace() })
                val msg = if (changedCount > 1) {
                    "Applied \"$lbl\" to all $changedCount pages"
                } else {
                    "Applied \"$lbl\" to notebook"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }

            fun applyTemplateChoice(chosen: PageTemplate, chosenCustomId: String?) {
                selectedTemplate = chosen
                selectedCustomTemplateId = chosenCustomId
                if (applyTemplateToAllPages) {
                    applyTemplateToEntireNotebook(chosen, chosenCustomId)
                    return
                }
                val idx = currentPageIdx
                val page = pages.getOrNull(idx) ?: return
                val now = System.currentTimeMillis()
                pages[idx] = page.copy(template = chosen, customTemplateId = chosenCustomId, updatedAt = now)
                sheetBinding.txtSettingsSubtitle.text =
                    "Page ${idx + 1} of ${pages.size.coerceAtLeast(1)}  •  ${currentTemplateLabel()}"
                syncTemplateScopeUi()
                ioExecutor.execute {
                    repository.updatePageTemplate(nb.id, page.id, chosen, chosenCustomId)
                    NotebookThumbnailCache.invalidateNotebook(this, nb.id)
                }
                penManager.createObservable()
                    .map { pm ->
                        if (isContinuousNotebook) {
                            pm.updateContinuousPageTemplate(idx, chosen, chosenCustomId)
                        } else {
                            pm.applyTemplateAndRender(chosen, chosenCustomId)
                        }
                        pm
                    }
                    .subscribe({}, { it.printStackTrace() })
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }

            sheetBinding.segTemplateScopePage.setOnClickListener {
                applyTemplateToAllPages = false
                syncTemplateScopeUi()
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }
            sheetBinding.segTemplateScopeAll.setOnClickListener {
                applyTemplateToAllPages = true
                syncTemplateScopeUi()
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }
            sheetBinding.btnApplyTemplateAllPages.setOnClickListener {
                applyTemplateToEntireNotebook(selectedTemplate, selectedCustomTemplateId)
            }
            syncTemplateScopeUi()

            fun rebuildEditorTemplates() {
                EditorialSheetHelper.populateTemplatePicker(
                    inflater = layoutInflater,
                    container = sheetBinding.templateCardsContainer,
                    initialSelection = selectedTemplate,
                    initialCustomTemplateId = selectedCustomTemplateId,
                    onCustomSelected = { rec ->
                        applyTemplateChoice(PageTemplate.BLANK, rec.id)
                    },
                    onImportRequested = {
                        launchImportCustomTemplate { rec ->
                            applyTemplateChoice(PageTemplate.BLANK, rec.id)
                            rebuildEditorTemplates()
                        }
                    },
                    onCustomLongPress = { rec ->
                        EditorialSheetHelper.showCustomTemplateCardMenu(
                            activity = this,
                            record = rec,
                            onChanged = {
                                if (selectedCustomTemplateId == rec.id && CustomTemplateStore.getTemplate(this, rec.id) == null) {
                                    applyTemplateChoice(PageTemplate.BLANK, null)
                                }
                                rebuildEditorTemplates()
                            },
                            onShowDialog = { showCustomDialogPausingRawDrawing(it) },
                        )
                    },
                ) { chosen ->
                    applyTemplateChoice(chosen, null)
                }
            }
            rebuildEditorTemplates()
        } else {
            sheetBinding.sectionPageTemplate.visibility = View.GONE
        }

        // Snap to Grid Toggle (Auto-Shapes magnetically align to template grid lines/dots)
        EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleSnapToGrid, penBundle.isEnableSnapToGrid)
        val toggleSnapToGrid = View.OnClickListener {
            penBundle.isEnableSnapToGrid = !penBundle.isEnableSnapToGrid
            saveUserPrefs()
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleSnapToGrid, penBundle.isEnableSnapToGrid)
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.btnToggleSnapToGrid.setOnClickListener(toggleSnapToGrid)
        sheetBinding.rowSnapToGrid.setOnClickListener(toggleSnapToGrid)

        // Scribble-to-Erase Toggle
        EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleScribbleErase, penBundle.isEnableScribbleToErase)
        val toggleScribbleErase = View.OnClickListener {
            penBundle.isEnableScribbleToErase = !penBundle.isEnableScribbleToErase
            saveUserPrefs()
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleScribbleErase, penBundle.isEnableScribbleToErase)
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.btnToggleScribbleErase.setOnClickListener(toggleScribbleErase)
        sheetBinding.rowScribbleErase.setOnClickListener(toggleScribbleErase)

        // Pen Proximity Indicator Toggle
        EditorialSheetHelper.styleTogglePill(sheetBinding.btnTogglePenProximity, showPenProximityIndicator)
        val togglePenProximity = View.OnClickListener {
            showPenProximityIndicator = !showPenProximityIndicator
            saveUserPrefs()
            syncPenProximityUi()
            refreshStatusClusterOnEink()
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnTogglePenProximity, showPenProximityIndicator)
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.btnTogglePenProximity.setOnClickListener(togglePenProximity)
        sheetBinding.rowPenProximity.setOnClickListener(togglePenProximity)

        // 2/3-Finger Double-Tap Undo & Redo Toggle
        EditorialSheetHelper.styleTogglePill(
            sheetBinding.btnToggleFingerUndo,
            AppUiPrefs.isMultiFingerUndoEnabled(this),
        )
        val toggleFingerUndo = View.OnClickListener {
            val next = !AppUiPrefs.isMultiFingerUndoEnabled(this)
            AppUiPrefs.setMultiFingerUndoEnabled(this, next)
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleFingerUndo, next)
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.btnToggleFingerUndo.setOnClickListener(toggleFingerUndo)
        sheetBinding.rowFingerUndo.setOnClickListener(toggleFingerUndo)

        // Side Rail Position (Left / Right)
        fun syncSideRailSegments() {
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segRailLeft, !sideRailOnRight)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segRailRight, sideRailOnRight)
        }
        fun applyRailSide(onRight: Boolean) {
            if (sideRailOnRight == onRight) return
            sideRailOnRight = onRight
            saveUserPrefs()
            syncSideRailSegments()
            applySideRailLayout(reattachSurface = true)
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.segRailLeft.setOnClickListener { applyRailSide(false) }
        sheetBinding.segRailRight.setOnClickListener { applyRailSide(true) }
        syncSideRailSegments()

        // UI Scale Segmented Picker
        val currentUiScale = AppUiPrefs.getUiScale(this)
        EditorialSheetHelper.styleTrackSegment(sheetBinding.segEditorUiStandard, currentUiScale == AppUiPrefs.UiScale.COMPACT)
        EditorialSheetHelper.styleTrackSegment(sheetBinding.segEditorUiLarge, currentUiScale == AppUiPrefs.UiScale.LARGE)
        EditorialSheetHelper.styleTrackSegment(sheetBinding.segEditorUiXlarge, currentUiScale == AppUiPrefs.UiScale.XLARGE)
        fun applyEditorUiScale(next: AppUiPrefs.UiScale) {
            if (AppUiPrefs.getUiScale(this) == next) return
            AppUiPrefs.setUiScale(this, next)
            dialog.dismiss()
            saveCurrentPageAsync { recreate() }
        }
        sheetBinding.segEditorUiStandard.setOnClickListener { applyEditorUiScale(AppUiPrefs.UiScale.COMPACT) }
        sheetBinding.segEditorUiLarge.setOnClickListener { applyEditorUiScale(AppUiPrefs.UiScale.LARGE) }
        sheetBinding.segEditorUiXlarge.setOnClickListener { applyEditorUiScale(AppUiPrefs.UiScale.XLARGE) }

        // Action Tiles
        sheetBinding.btnSettingsDone.setOnClickListener { dialog.dismiss() }
        sheetBinding.tileCustomizeToolbar.setOnClickListener {
            showCustomizeTopBarDialog()
            dialog.dismiss()
        }
        sheetBinding.tileStorageSettings.setOnClickListener {
            showStorageSettingsDialog()
            dialog.dismiss()
        }
        sheetBinding.tilePenSettings.setOnClickListener {
            dialog.dismiss()
            binding.btnSettings.post { showPenSettingPopup(binding.btnSettings) }
        }
        sheetBinding.tileLasso.setOnClickListener {
            dialog.dismiss()
            enterLassoMode(null)
        }
        sheetBinding.tileZenMode.setOnClickListener {
            dialog.dismiss()
            setZenFullscreen(true)
        }
        sheetBinding.tileClearPage.setOnClickListener {
            showClearPageDialog()
            dialog.dismiss()
        }
        sheetBinding.tileBooxGuide.setOnClickListener {
            dialog.dismiss()
            showBooxOptimizationGuideDialog()
        }

        selectEditorTab(SettingsTabNavigation.resolveInitialEditorTab(), invalidateEink = false)
        showCustomDialogPausingRawDrawing(dialog)
    }

    private fun showBooxOptimizationGuideDialog() {
        val guideDialog = EditorialSheetHelper.buildBooxOptimizationGuideDialog(
            activity = this,
            isFirstLaunch = false,
        )
        showCustomDialogPausingRawDrawing(guideDialog)
    }

    // ---- Paper Editorial Storage & Export Locations Sheet ----

    private fun showStorageSettingsDialog() {
        val sheetBinding = DialogStorageSettingsBinding.inflate(layoutInflater)
        sheetBinding.root.clipToOutline = true
        val dialog = EditorialSheetHelper.createSheetDialog(
            activity = this,
            contentView = sheetBinding.root,
            maxWidthDp = 640,
            widthFraction = 0.92f,
            fixedHeightDp = 490,
        )

        sheetBinding.txtStorageSubtitle.text = "Notebook & PDF export folders"
        sheetBinding.tabStGeneral.visibility = View.GONE
        sheetBinding.tabStCloud.visibility = View.GONE
        sheetBinding.btnSyncNow.text = "Sync Notebook"
        sheetBinding.btnRestoreNow.visibility = View.GONE
        sheetBinding.sectionLibraryPrefs.visibility = View.GONE
        sheetBinding.sectionAppUpdates.visibility = View.GONE
        sheetBinding.sectionLibraryBackup.visibility = View.GONE
        sheetBinding.rowGoogleDriveSync.visibility = View.GONE
        sheetBinding.rowBackupFolder.visibility = View.GONE
        sheetBinding.dividerBackupFolder.visibility = View.GONE

        val refreshStorageScroll = EditorialSheetHelper.attachEinkScrollIndicator(
            scrollView = sheetBinding.storageSettingsScroll,
            scrollRail = sheetBinding.storageSettingsScrollRail,
            indicatorContainer = sheetBinding.storageSettingsScrollHintContainer,
            indicatorLabel = sheetBinding.txtStorageSettingsScrollHint,
            rootToInvalidate = sheetBinding.root,
        )

        fun selectStorageTab(tab: StorageSettingsTab, invalidateEink: Boolean = true) {
            val resolved = SettingsTabNavigation.resolveInitialStorageTab(tab, editorCompactMode = true)
            SettingsTabNavigation.lastEditorStorageTab = resolved
            sheetBinding.panelStGeneral.visibility = View.GONE
            sheetBinding.panelStCloud.visibility = View.GONE
            sheetBinding.panelStFolders.visibility = if (resolved == StorageSettingsTab.FOLDERS) View.VISIBLE else View.GONE
            sheetBinding.panelStBackup.visibility = if (resolved == StorageSettingsTab.SYSTEM) View.VISIBLE else View.GONE

            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabStFolders,
                sheetBinding.iconTabStFolders,
                sheetBinding.labelTabStFolders,
                resolved == StorageSettingsTab.FOLDERS,
            )
            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabStBackup,
                sheetBinding.iconTabStBackup,
                sheetBinding.labelTabStBackup,
                resolved == StorageSettingsTab.SYSTEM,
            )
            sheetBinding.storageSettingsScroll.scrollTo(0, 0)
            refreshStorageScroll()
            if (invalidateEink) {
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }
        }

        sheetBinding.tabStFolders.setOnClickListener { selectStorageTab(StorageSettingsTab.FOLDERS) }
        sheetBinding.tabStBackup.setOnClickListener { selectStorageTab(StorageSettingsTab.SYSTEM) }

        fun syncSheetState() {
            val hasCustomNb = StorageSettings.getNotebookFolderUri(this) != null
            val hasCustomPdf = StorageSettings.getPdfExportFolderUri(this) != null
            val autoPdf = StorageSettings.isAutoExportPdfEnabled(this)

            val nbFolder = StorageSettings.getNotebookFolderDisplay(this)
            val pdfFolder = StorageSettings.getPdfExportFolderDisplay(this)
            sheetBinding.txtNotebookFolderName.text = nbFolder.folderName
            sheetBinding.txtNotebookFolderPath.text = nbFolder.fullPath
            EditorialSheetHelper.styleFolderModeBadge(
                sheetBinding.badgeNotebookFolderMode,
                nbFolder.isCustom,
                nbFolder.badgeText,
            )
            sheetBinding.txtPdfFolderName.text = pdfFolder.folderName
            sheetBinding.txtPdfFolderPath.text = pdfFolder.fullPath
            EditorialSheetHelper.styleFolderModeBadge(
                sheetBinding.badgePdfFolderMode,
                pdfFolder.isCustom,
                pdfFolder.badgeText,
            )
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleAutoPdf, autoPdf)
            sheetBinding.storageSyncActionsRow.visibility = if (hasCustomNb) View.VISIBLE else View.GONE
            sheetBinding.btnResetStorage.visibility = if (hasCustomNb || hasCustomPdf) View.VISIBLE else View.GONE
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        sheetBinding.btnStorageDone.setOnClickListener { dialog.dismiss() }
        val openBooxGuide = View.OnClickListener {
            dialog.dismiss()
            showBooxOptimizationGuideDialog()
        }
        sheetBinding.btnOpenBooxGuide.setOnClickListener(openBooxGuide)
        sheetBinding.rowBooxOptimizationGuide.setOnClickListener(openBooxGuide)
        val changeNotebookFolder = View.OnClickListener {
            dialog.dismiss()
            pickNotebookFolderLauncher.launch(StorageSettings.getNotebookFolderUri(this))
        }
        sheetBinding.btnChangeNotebookFolder.setOnClickListener(changeNotebookFolder)
        sheetBinding.boxNotebookFolderPath.setOnClickListener(changeNotebookFolder)
        val changePdfFolder = View.OnClickListener {
            dialog.dismiss()
            pickPdfExportFolderLauncher.launch(StorageSettings.getPdfExportFolderUri(this))
        }
        sheetBinding.btnChangePdfFolder.setOnClickListener(changePdfFolder)
        sheetBinding.boxPdfFolderPath.setOnClickListener(changePdfFolder)
        val toggleAutoPdf = View.OnClickListener {
            val next = !StorageSettings.isAutoExportPdfEnabled(this)
            val hasCustomPdf = StorageSettings.getPdfExportFolderUri(this) != null
            StorageSettings.setAutoExportPdfEnabled(this, next)
            if (next && !hasCustomPdf) {
                dialog.dismiss()
                Toast.makeText(this, "Pick a Default PDF Export Folder first", Toast.LENGTH_LONG).show()
                pickPdfExportFolderLauncher.launch(null)
            } else {
                syncSheetState()
            }
        }
        sheetBinding.btnToggleAutoPdf.setOnClickListener(toggleAutoPdf)
        sheetBinding.rowAutoPdf.setOnClickListener(toggleAutoPdf)
        val openStorageManager = View.OnClickListener {
            dialog.dismiss()
            saveCurrentPageAsync {
                showStorageManagerDialog()
            }
        }
        sheetBinding.btnOpenStorageManager.setOnClickListener(openStorageManager)
        sheetBinding.rowStorageManager.setOnClickListener(openStorageManager)
        sheetBinding.btnSyncNow.setOnClickListener {
            val nb = notebook ?: return@setOnClickListener
            val nbLabel = StorageSettings.getNotebookFolderLabel(this)
            dialog.dismiss()
            saveCurrentPageAsync {
                ioExecutor.execute {
                    val ok = repository.syncNotebookToCustomFolder(nb.id)
                    mainHandler.post {
                        Toast.makeText(
                            this,
                            if (ok) "Synced \"${nb.title}\" to $nbLabel" else "Sync failed",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
        sheetBinding.btnResetStorage.setOnClickListener {
            StorageSettings.setNotebookFolderUri(this, null)
            StorageSettings.setPdfExportFolderUri(this, null)
            StorageSettings.setAutoExportPdfEnabled(this, false)
            Toast.makeText(this, "Storage locations reset to App Default", Toast.LENGTH_SHORT).show()
            syncSheetState()
        }

        syncSheetState()
        selectStorageTab(SettingsTabNavigation.lastEditorStorageTab, invalidateEink = false)
        showCustomDialogPausingRawDrawing(dialog)
    }

    private fun showStorageManagerDialog() {
        var controllerRef: EditorialSheetHelper.StorageManagerController? = null

        fun refreshStorageStats() {
            ioExecutor.execute {
                val summary = repository.analyzeStorageUsage(applicationContext)
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        controllerRef?.bind(summary)
                    }
                }
            }
        }

        val (dialog, controller) = EditorialSheetHelper.buildStorageManagerSheetDialog(
            activity = this,
            onClearCache = {
                controllerRef?.setBusy("Clearing thumbnail & temp cache...")
                ioExecutor.execute {
                    val freed = repository.clearAppCaches(applicationContext)
                    val summary = repository.analyzeStorageUsage(applicationContext)
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            controllerRef?.bind(summary)
                            Toast.makeText(
                                this,
                                "Cleared ${com.notesalternative.app.model.StorageStatsFormatter.formatBytes(freed)} of cache",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            },
            onCompactDb = {
                controllerRef?.setBusy("Compacting SQLite database (VACUUM)...")
                ioExecutor.execute {
                    val res = repository.compactDatabaseAndCleanOrphans()
                    val summary = repository.analyzeStorageUsage(applicationContext)
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            controllerRef?.bind(summary)
                            val reclaimedStr = com.notesalternative.app.model.StorageStatsFormatter.formatBytes(res.totalReclaimedBytes)
                            val orphanMsg = if (res.orphanFilesRemoved > 0) {
                                " (${res.orphanFilesRemoved} unused files cleaned)"
                            } else {
                                ""
                            }
                            Toast.makeText(
                                this,
                                "Database compacted — reclaimed $reclaimedStr$orphanMsg",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }
            },
            onEmptyTrash = {
                showCustomDialogPausingRawDrawing(
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Empty Trash",
                        message = "Permanently delete all trashed folders and notebooks? This cannot be undone.",
                        confirmText = "Empty Trash",
                    ) {
                        controllerRef?.setBusy("Emptying Trash & compacting...")
                        ioExecutor.execute {
                            val removed = repository.emptyTrash()
                            val compact = repository.compactDatabaseAndCleanOrphans()
                            val summary = repository.analyzeStorageUsage(applicationContext)
                            mainHandler.post {
                                if (!isFinishing && !isDestroyed) {
                                    controllerRef?.bind(summary)
                                    val reclaimed = com.notesalternative.app.model.StorageStatsFormatter.formatBytes(compact.totalReclaimedBytes)
                                    Toast.makeText(
                                        this,
                                        "Deleted $removed trashed items (reclaimed $reclaimed)",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        }
                    },
                )
            },
        )
        controllerRef = controller
        showCustomDialogPausingRawDrawing(dialog)
        refreshStorageStats()
    }

    private fun showClearPageDialog() {
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildConfirmSheetDialog(
                activity = this,
                title = "Clear Page Ink",
                message = "Clear all handwritten strokes on this page? You can still Undo right afterward.",
                confirmText = "Clear Ink",
            ) {
                penManager.createObservable()
                    .map { it.clearPageAndRender() }
                    .subscribe({}, { it.printStackTrace() })
            },
        )
    }

    // ---- Full-Screen Boox-Style Page Overview (Thumbnails, Drag-Reorder, Multi-Select Delete) ----

    private fun showCurrentPageOutlineQuickSheet() {
        val nb = notebook ?: return
        val page = pages.getOrNull(currentPageIdx) ?: return
        val sameSplitActive = splitNotebook?.id == nb.id
        val actions = mutableListOf(
            EditorialSheetHelper.SheetAction(
                title = if (sameSplitActive) "Exit Split Screen" else "Split This Notebook (2 Pages)",
                subtitle = if (sameSplitActive) {
                    "Return to single-page view of \"${nb.title}\""
                } else if (pages.size <= 1 && !nb.isPdfNotebook) {
                    "Adds Page 2 & views both pages top & bottom"
                } else {
                    val comp = SplitScreenGeometry.pickComplementaryPageIndex(currentPageIdx, pages.size) + 1
                    "View Page $comp on top alongside Page ${currentPageIdx + 1}"
                },
                badge = if (sameSplitActive) "EXIT" else "SPLIT",
            ) {
                if (sameSplitActive) {
                    closeSplitScreen()
                } else {
                    openNotebookInSplitTop(nb.id)
                }
            },
            EditorialSheetHelper.SheetAction(
                title = if (page.isBookmarked) "Remove Bookmark (★)" else "Bookmark This Page (★)",
                subtitle = if (page.isBookmarked) "Unstar page ${currentPageIdx + 1}" else "Pin page ${currentPageIdx + 1} to the Bookmarks tab",
            ) {
                toggleCurrentPageBookmark()
            },
            EditorialSheetHelper.SheetAction(
                title = if (page.hasTitle) "Edit Page Title" else "Set Page Title",
                subtitle = if (page.hasTitle) "Current: ${page.title}" else "Add a heading for quick jump in Outline",
            ) {
                showEditCurrentPageTitleDialog()
            },
            EditorialSheetHelper.SheetAction(
                title = "Open Outline & Bookmarks",
                subtitle = "Jump between PDF chapters, titled pages, and bookmarks",
            ) {
                launchFullScreenPageOverview(PageOverviewActivity.TAB_OUTLINE)
            },
            EditorialSheetHelper.SheetAction(
                title = "Search PDF & Notebook Text",
                subtitle = "Find Hebrew or English keywords across all pages",
            ) {
                launchFullScreenPageOverview(PageOverviewActivity.TAB_SEARCH)
            },
        )
        if (pages.size > 1) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Go to Page...",
                subtitle = "Jump directly to any page (1 \u2013 ${pages.size})",
            ) {
                showMainGoToPageDialog()
            }
        }
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = "Page ${currentPageIdx + 1} Options",
                subtitle = if (page.hasTitle) page.title else "Split screen, bookmarks & quick navigation",
                actions = actions,
                closeText = "Close",
            ),
        )
    }

    private fun showMainGoToPageDialog() {
        val total = pages.size
        if (total <= 1) return
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildInputSheetDialog(
                activity = this,
                title = "Go to Page",
                subtitle = "Enter page number (1 \u2013 $total)",
                initialText = "${currentPageIdx + 1}",
                hint = "Page number (1 - $total)",
                inputType = InputType.TYPE_CLASS_NUMBER,
                confirmText = "Go",
            ) { raw ->
                val target = raw.trim().toIntOrNull()
                if (target != null && target in 1..total && target - 1 != currentPageIdx) {
                    switchToPage(target - 1, explicitJump = true)
                }
            },
        )
    }

    private fun toggleCurrentPageBookmark() {
        val nb = notebook ?: return
        val idx = currentPageIdx
        val page = pages.getOrNull(idx) ?: return
        val nextStar = !page.isBookmarked
        pages[idx] = page.copy(isBookmarked = nextStar)
        syncPageHeaderUi()
        ioExecutor.execute {
            repository.setPageBookmarked(nb.id, page.id, nextStar)
        }
        Toast.makeText(
            this,
            if (nextStar) "Bookmarked page ${idx + 1} ★" else "Removed bookmark",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun showEditCurrentPageTitleDialog() {
        val nb = notebook ?: return
        val idx = currentPageIdx
        val page = pages.getOrNull(idx) ?: return
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildInputSheetDialog(
                activity = this,
                title = if (page.hasTitle) "Edit Page ${idx + 1} Title" else "Set Page ${idx + 1} Title",
                subtitle = "Shown in the Outline tab for fast navigation (leave blank to clear)",
                initialText = page.title,
                hint = "e.g., Lecture 7 - Stokes Theorem",
                confirmText = "Save Title",
            ) { raw ->
                val clean = com.notesalternative.app.model.PageOutlineHelper.sanitizePageTitle(raw)
                pages[idx] = page.copy(title = clean)
                ioExecutor.execute {
                    repository.updatePageTitle(nb.id, page.id, clean)
                }
                Toast.makeText(
                    this,
                    if (clean.isNotBlank()) "Page title saved: $clean" else "Page title cleared",
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }

    private fun launchFullScreenPageOverview(initialTab: String? = null) {
        val nb = notebook ?: return
        saveCurrentPageAsync {
            launchingExternalActivity = true
            pauseRawDrawing()
            val editorW = penManager.canvasWidth.takeIf { it > 0 } ?: surfaceView.width
            val editorH = if (isContinuousNotebook) {
                penManager.continuousA4PageHeight
            } else {
                penManager.getLogicalPageHeight(penManager.canvasHeight).takeIf { it > 0 } ?: surfaceView.height
            }
            val intent = Intent(this, PageOverviewActivity::class.java)
                .putExtra(PageOverviewActivity.EXTRA_NOTEBOOK_ID, nb.id)
                .putExtra(PageOverviewActivity.EXTRA_CURRENT_PAGE_INDEX, currentPageIdx)
                .putExtra(PageOverviewActivity.EXTRA_EDITOR_WIDTH_PX, editorW)
                .putExtra(PageOverviewActivity.EXTRA_EDITOR_HEIGHT_PX, editorH)
            if (initialTab != null) {
                intent.putExtra(PageOverviewActivity.EXTRA_INITIAL_TAB, initialTab)
            }
            pageOverviewLauncher.launch(intent)
        }
    }

    // ---- Parallel Open Notebooks & Library Folders Sidebar ----

    private fun openNotebooksSidebar() {
        if (sidebarOpen) return
        if (lassoMode) exitLassoMode()
        sidebarOpen = true
        activeDialogCount++
        pauseRawDrawing()
        notebook?.let { nb ->
            OpenNotebooksManager.openOrUpdate(nb, currentPageIdx, pages.size)
        }
        populateNotebooksSidebar()
        binding.sidebarDrawerOverlay.visibility = View.VISIBLE
        binding.sidebarDrawerOverlay.invalidate()
        runCatching { EpdController.invalidate(binding.sidebarDrawerOverlay, UpdateMode.DU) }
    }

    private fun closeNotebooksSidebar(resumeDrawing: Boolean) {
        if (!sidebarOpen) return
        sidebarOpen = false
        binding.sidebarDrawerOverlay.visibility = View.GONE
        activeDialogCount = (activeDialogCount - 1).coerceAtLeast(0)
        runCatching { EpdController.invalidate(binding.editorFrameRoot, UpdateMode.DU) }
        if (resumeDrawing && activeDialogCount == 0 && !lassoMode && !launchingExternalActivity) {
            resumeRawDrawing(true, true, PenEvent.POPUP_RESUME_PEN_TIME_MS)
        }
    }

    private fun populateNotebooksSidebar() {
        val currentNbId = notebook?.id
        val allNotebooks = repository.listNotebooks(null)
        val allFolders = repository.listFolders()
        OpenNotebooksManager.pruneMissing(allNotebooks.map { it.id }.toSet())

        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        val padStartPx = (12 * resources.displayMetrics.density).toInt()
        val padEndPx = (8 * resources.displayMetrics.density).toInt()

        // 0. Active Split Screen Summary Card (shows both open panes + Swap / Exit Split)
        val activeSplitNb = splitNotebook
        val isSplitActive = activeSplitNb != null
        val isSameNotebookSplit = isSplitActive && activeSplitNb?.id == currentNbId
        if (activeSplitNb != null) {
            binding.sidebarSplitStatusCard.visibility = View.VISIBLE
            binding.sidebarSplitDivider.visibility = View.VISIBLE
            binding.txtSidebarSplitHeader.text = if (isSameNotebookSplit) {
                "SPLIT SCREEN  \u2022  SAME NOTEBOOK"
            } else {
                "SPLIT SCREEN"
            }
            binding.txtSidebarSplitTopTitle.text = activeSplitNb.title
            binding.txtSidebarSplitTopPage.text = "p.${splitPageIdx + 1}/${splitPages.size.coerceAtLeast(1)}"
            binding.txtSidebarSplitBottomTitle.text = notebook?.title ?: "Untitled"
            binding.txtSidebarSplitBottomPage.text = "p.${currentPageIdx + 1}/${pages.size.coerceAtLeast(1)}"
        } else {
            binding.sidebarSplitStatusCard.visibility = View.GONE
            binding.sidebarSplitDivider.visibility = View.GONE
        }

        // 0b. 1-Tap Quick Action: Split Current Notebook into 2 Pages (hidden if already split on same notebook)
        val activeNb = notebook
        if (activeNb != null && !isSameNotebookSplit) {
            binding.sidebarQuickSameSplitCard.visibility = View.VISIBLE
            binding.txtQuickSameSplitTitle.text = "Split This Notebook (2 Pages)"
            binding.txtQuickSameSplitSubtitle.text = when {
                pages.size <= 1 && !activeNb.isPdfNotebook ->
                    "Adds Page 2 & opens Page 2 (Top) + Page 1 (Bottom)"
                pages.size <= 1 ->
                    "View two regions of \"${activeNb.title}\" top & bottom"
                else -> {
                    val comp = SplitScreenGeometry.pickComplementaryPageIndex(currentPageIdx, pages.size) + 1
                    "Open Page $comp (Top) alongside Page ${currentPageIdx + 1} (Bottom)"
                }
            }
        } else {
            binding.sidebarQuickSameSplitCard.visibility = View.GONE
        }

        fun applySplitBadge(badgeView: TextView, isTop: Boolean, isBottom: Boolean, onDarkCard: Boolean, showOpenTag: Boolean) {
            when {
                isSplitActive && isTop && isBottom -> {
                    badgeView.visibility = View.VISIBLE
                    badgeView.text = "TOP + BOT"
                    badgeView.setBackgroundResource(if (onDarkCard) R.drawable.bg_editorial_pill_btn else R.drawable.bg_island_active)
                    badgeView.setTextColor(if (onDarkCard) black else white)
                }
                isSplitActive && isTop -> {
                    badgeView.visibility = View.VISIBLE
                    badgeView.text = "TOP"
                    badgeView.setBackgroundResource(if (onDarkCard) R.drawable.bg_editorial_pill_btn else R.drawable.bg_island_active)
                    badgeView.setTextColor(if (onDarkCard) black else white)
                }
                isSplitActive && isBottom -> {
                    badgeView.visibility = View.VISIBLE
                    badgeView.text = "BOT"
                    badgeView.setBackgroundResource(if (onDarkCard) R.drawable.bg_editorial_pill_btn else R.drawable.bg_island_active)
                    badgeView.setTextColor(if (onDarkCard) black else white)
                }
                showOpenTag -> {
                    badgeView.visibility = View.VISIBLE
                    badgeView.text = "OPEN"
                    badgeView.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    badgeView.setTextColor(black)
                }
                else -> {
                    badgeView.visibility = View.GONE
                }
            }
        }

        // 1. Open Tabs (Parallel Notebooks)
        val openTabs = OpenNotebooksManager.listOpenTabs()
        binding.txtSidebarOpenHeader.text = "OPEN IN PARALLEL (${openTabs.size})"
        binding.sidebarOpenTabsContainer.removeAllViews()

        for (tab in openTabs) {
            val item = ItemSidebarEntryBinding.inflate(layoutInflater, binding.sidebarOpenTabsContainer, false)
            val isCurrent = tab.notebookId == currentNbId
            val isTopSplit = tab.notebookId == activeSplitNb?.id
            item.sidebarItemRoot.setBackgroundResource(
                when {
                    isCurrent -> R.drawable.bg_island_active
                    isTopSplit -> R.drawable.bg_editorial_card_selected
                    else -> R.drawable.bg_editorial_tile
                },
            )
            item.sidebarItemRoot.setPadding(padStartPx, 0, padEndPx, 0)
            item.sidebarItemIcon.setImageResource(if (tab.isPdf) R.drawable.ic_pdf else R.drawable.ic_note)
            item.sidebarItemIcon.setColorFilter(if (isCurrent) white else black)
            item.sidebarItemTitle.text = tab.title
            item.sidebarItemTitle.setTextColor(if (isCurrent) white else black)
            item.sidebarItemSubtitle.text = "Page ${tab.currentPageIndex + 1} / ${tab.pageCount}"
            item.sidebarItemSubtitle.setTextColor(if (isCurrent) 0xFFDDDDDD.toInt() else muted)
            applySplitBadge(
                badgeView = item.sidebarItemBadge,
                isTop = isTopSplit,
                isBottom = isCurrent,
                onDarkCard = isCurrent,
                showOpenTag = false,
            )

            item.sidebarItemRoot.setOnClickListener {
                if (isCurrent) {
                    closeNotebooksSidebar(resumeDrawing = true)
                } else {
                    switchOpenNotebookInPlace(tab.notebookId)
                }
            }

            // Allow 50/50 split on BOTH other notebooks AND 2 different pages of the SAME active notebook!
            item.sidebarItemSplit.visibility = View.VISIBLE
            item.sidebarItemSplit.setColorFilter(if (isCurrent) white else black)
            item.sidebarItemSplit.setOnClickListener {
                openNotebookInSplitTop(tab.notebookId)
            }

            if (openTabs.size > 1) {
                item.sidebarItemAction.visibility = View.VISIBLE
                item.sidebarItemAction.setImageResource(R.drawable.ic_close)
                item.sidebarItemAction.setColorFilter(if (isCurrent) white else black)
                item.sidebarItemAction.setOnClickListener {
                    if (isTopSplit) closeSplitScreen()
                    val nextId = OpenNotebooksManager.closeTab(tab.notebookId)
                    syncOpenTabsBadge()
                    if (isCurrent && nextId != null) {
                        switchOpenNotebookInPlace(nextId)
                    } else {
                        populateNotebooksSidebar()
                    }
                }
            } else {
                item.sidebarItemAction.visibility = View.GONE
            }
            binding.sidebarOpenTabsContainer.addView(item.root)
        }

        // 2. Library & Folders Browser (supports arbitrary-depth nested subfolders)
        val foldersById = allFolders.associateBy { it.id }
        val folder = sidebarActiveFolder?.let { active -> foldersById[active.id] }
        sidebarActiveFolder = folder
        binding.btnSidebarFolderUp.visibility = if (folder != null) View.VISIBLE else View.GONE
        binding.txtSidebarLibraryHeader.text = if (folder != null) {
            (com.notesalternative.app.model.FolderTreeHelper.buildPathString(folder.id, foldersById, " / ") ?: folder.name).uppercase()
        } else {
            "LIBRARY & FOLDERS"
        }

        binding.sidebarLibraryContainer.removeAllViews()

        val childFolders = allFolders.filter { it.parentId == folder?.id }
        for (f in childFolders) {
            val item = ItemSidebarEntryBinding.inflate(layoutInflater, binding.sidebarLibraryContainer, false)
            item.sidebarItemIcon.setImageResource(R.drawable.ic_folder)
            item.sidebarItemIcon.setColorFilter(black)
            item.sidebarItemTitle.text = f.name
            item.sidebarItemSubtitle.text = "Folder  •  ${f.formatContentsSummary()}"
            item.sidebarItemAction.visibility = View.VISIBLE
            item.sidebarItemAction.setImageResource(R.drawable.ic_chevron_right)
            item.sidebarItemAction.setColorFilter(muted)
            item.sidebarItemRoot.setOnClickListener {
                sidebarActiveFolder = f
                populateNotebooksSidebar()
            }
            binding.sidebarLibraryContainer.addView(item.root)
        }

        val visibleNotebooks = if (folder == null) {
            allNotebooks.filter { it.folderId == null }
        } else {
            repository.listNotebooks(folder.id)
        }

        val openIds = openTabs.map { it.notebookId }.toSet()
        for (nb in visibleNotebooks) {
            val item = ItemSidebarEntryBinding.inflate(layoutInflater, binding.sidebarLibraryContainer, false)
            val alreadyOpen = nb.id in openIds
            val isBottomActive = nb.id == currentNbId
            val isTopSplit = nb.id == activeSplitNb?.id
            val isActiveSplitMember = isSplitActive && (isBottomActive || isTopSplit)
            item.sidebarItemRoot.setBackgroundResource(
                if (isActiveSplitMember) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_tile,
            )
            item.sidebarItemRoot.setPadding(padStartPx, 0, padEndPx, 0)
            item.sidebarItemIcon.setImageResource(if (nb.isPdfNotebook) R.drawable.ic_pdf else R.drawable.ic_note)
            item.sidebarItemIcon.setColorFilter(black)
            item.sidebarItemTitle.text = nb.title
            val kind = if (nb.isPdfNotebook) "PDF" else CustomTemplateStore.getDisplayLabel(this, nb.defaultTemplate, nb.defaultCustomTemplateId)
            item.sidebarItemSubtitle.text = "$kind  •  ${nb.pageCount}p"
            applySplitBadge(
                badgeView = item.sidebarItemBadge,
                isTop = isTopSplit,
                isBottom = isBottomActive,
                onDarkCard = false,
                showOpenTag = alreadyOpen && !isActiveSplitMember,
            )
            item.sidebarItemAction.visibility = View.GONE
            item.sidebarItemSplit.visibility = View.VISIBLE
            item.sidebarItemSplit.setColorFilter(black)
            item.sidebarItemSplit.setOnClickListener {
                openNotebookInSplitTop(nb.id)
            }
            item.sidebarItemRoot.setOnClickListener {
                if (isBottomActive) {
                    closeNotebooksSidebar(resumeDrawing = true)
                } else {
                    switchOpenNotebookInPlace(nb.id)
                }
            }
            binding.sidebarLibraryContainer.addView(item.root)
        }

        syncOpenTabsBadge()
        runCatching { EpdController.invalidate(binding.sidebarPanel, UpdateMode.DU) }
    }

    private fun switchOpenNotebookInPlace(targetNotebookId: String) {
        if (targetNotebookId == notebook?.id) {
            closeNotebooksSidebar(resumeDrawing = true)
            return
        }
        if (targetNotebookId == splitNotebook?.id) {
            closeNotebooksSidebar(resumeDrawing = false)
            swapSplitTopAndBottom()
            return
        }
        val prevNb = notebook
        if (prevNb != null) {
            OpenNotebooksManager.openOrUpdate(prevNb, currentPageIdx, pages.size)
        }
        closeNotebooksSidebar(resumeDrawing = false)
        saveCurrentPageAsync {
            triggerAutoExportPdfIfNeeded()
            val targetNb = repository.getNotebook(targetNotebookId) ?: return@saveCurrentPageAsync
            val targetPages = repository.listPages(targetNb.id).toMutableList()
            if (targetPages.isEmpty()) {
                targetPages += repository.addPage(targetNb.id, targetNb.defaultTemplate, targetNb.defaultCustomTemplateId)
            }
            val restoredIdx = OpenNotebooksManager.getSavedPageIndex(targetNb.id)
                .coerceIn(0, targetPages.lastIndex)

            notebook = targetNb
            pages = targetPages
            currentPageIdx = restoredIdx
            currentPageDirty = false
            notebookModifiedThisSession = false
            pageJumpHistory.clear()
            OpenNotebooksManager.openOrUpdate(targetNb, currentPageIdx, pages.size)
            syncPageHeaderUi()
            syncJumpBackPill()
            syncOpenTabsBadge()
            loadPageIntoCanvas(pages[currentPageIdx], null)
            Toast.makeText(this, "Switched to \"${targetNb.title}\"", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showCreateNotebookFromSidebarDialog() {
        var chosenTemplate = AppUiPrefs.getDefaultTemplate(this)
        var chosenCustomTemplateId = AppUiPrefs.getDefaultCustomTemplateId(this)
        var chosenScrollMode = NotebookScrollMode.PAGED
        val sheetBinding = DialogNewNotebookBinding.inflate(layoutInflater)
        val dialog = EditorialSheetHelper.createSheetDialog(this, sheetBinding.root, maxWidthDp = 520)

        fun syncSidebarFlowSegments() {
            EditorialSheetHelper.styleSegment(sheetBinding.segFlowPaged, chosenScrollMode == NotebookScrollMode.PAGED)
            EditorialSheetHelper.styleSegment(sheetBinding.segFlowContinuous, chosenScrollMode == NotebookScrollMode.CONTINUOUS)
        }
        sheetBinding.segFlowPaged.setOnClickListener {
            chosenScrollMode = NotebookScrollMode.PAGED
            syncSidebarFlowSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.segFlowContinuous.setOnClickListener {
            chosenScrollMode = NotebookScrollMode.CONTINUOUS
            syncSidebarFlowSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        syncSidebarFlowSegments()

        fun rebuildSidebarTemplates() {
            EditorialSheetHelper.populateTemplatePicker(
                inflater = layoutInflater,
                container = sheetBinding.templateCardsContainer,
                initialSelection = chosenTemplate,
                initialCustomTemplateId = chosenCustomTemplateId,
                onCustomSelected = { rec ->
                    chosenCustomTemplateId = rec.id
                    EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                },
                onImportRequested = {
                    launchImportCustomTemplate { rec ->
                        chosenCustomTemplateId = rec.id
                        rebuildSidebarTemplates()
                        EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                    }
                },
            ) { tpl ->
                chosenTemplate = tpl
                chosenCustomTemplateId = null
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }
        }
        rebuildSidebarTemplates()

        sheetBinding.btnCancelNewNb.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnCreateNewNb.setOnClickListener {
            val title = sheetBinding.editNotebookTitle.text.toString().trim().ifEmpty { "Untitled Notebook" }
            val created = repository.createNotebook(
                title = title,
                folderId = sidebarActiveFolder?.id,
                template = chosenTemplate,
                scrollMode = chosenScrollMode,
                customTemplateId = chosenCustomTemplateId,
            )
            dialog.dismiss()
            switchOpenNotebookInPlace(created.id)
        }
        showCustomDialogPausingRawDrawing(dialog)
    }

    private fun syncOpenTabsBadge() {
        val count = OpenNotebooksManager.openCount()
        if (count > 1) {
            binding.txtOpenTabsBadge.text = count.toString()
            binding.txtOpenTabsBadge.visibility = View.VISIBLE
        } else {
            binding.txtOpenTabsBadge.visibility = View.GONE
        }
    }

    // ---- 50/50 Top-Bottom Split Screen Dual-Pane 0ms Writing Engine ----

    private fun computeLogicalPageHeightPx(): Int {
        val isSplit = binding.splitTopPane.visibility == View.VISIBLE
        if (!isSplit) return 0
        val activePageH = pages.getOrNull(currentPageIdx)?.heightPx ?: 0
        val portraitFallbackH = (resources.displayMetrics.widthPixels * 4) / 3
        return maxOf(fullScreenCanvasHeightPx, surfaceView.height, activePageH, portraitFallbackH)
    }

    private fun scheduleSplitAutoSave() {
        mainHandler.removeCallbacks(splitAutoSaveRunnable)
        mainHandler.postDelayed(splitAutoSaveRunnable, AUTO_SAVE_DELAY_MS)
    }

    private fun saveSplitPageAsync(onSavedMainThread: (() -> Unit)?) {
        val snb = splitNotebook
        val pageIdx = splitPageIdx
        val page = splitPages.getOrNull(pageIdx)
        if (snb == null || page == null || !splitPageDirty) {
            onSavedMainThread?.invoke()
            return
        }
        val pageId = page.id
        val nbId = snb.id
        penManager.createObservable()
            .map { pm ->
                Triple(pm.snapshotShapesAndHistory(true), pm.canvasWidth, pm.canvasHeight)
            }
            .subscribe({ (snap, w, h) ->
                val shapes = snap.shapes
                val historySnapshot = snap.history
                splitPageDirty = false
                val now = System.currentTimeMillis()
                val (saveW, saveH) = PagePreviewGeometry.resolveSaveDimensions(
                    canvasWidthPx = w,
                    canvasHeightPx = h,
                    logicalPageHeightPx = penManager.logicalPageHeightPx,
                    existingPageWidthPx = page.widthPx,
                    existingPageHeightPx = page.heightPx,
                )
                if (pageIdx in splitPages.indices && splitPages[pageIdx].id == pageId) {
                    splitPages[pageIdx] = splitPages[pageIdx].copy(updatedAt = now, widthPx = saveW, heightPx = saveH)
                }
                ioExecutor.execute {
                    repository.savePageShapes(nbId, pageId, shapes, saveW, saveH)
                    NotebookHistoryStore.saveHistory(
                        context = applicationContext,
                        notebookId = nbId,
                        pageKey = pageId,
                        currentShapes = shapes,
                        snapshot = historySnapshot,
                    )
                    NotebookThumbnailCache.invalidateNotebook(this, nbId)
                    com.notesalternative.app.data.HandwritingOcrEngine.enqueueBackgroundPageIndex(
                        repository = repository,
                        notebookId = nbId,
                        pageId = pageId,
                        editorWidthPx = saveW,
                        editorHeightPx = saveH,
                    )
                    mainHandler.post {
                        if (notebook?.id == nbId && !currentPageDirty) {
                            if (isContinuousNotebook) {
                                loadPageIntoCanvas(pages[currentPageIdx], null)
                            } else if (pages.getOrNull(currentPageIdx)?.id == pageId) {
                                loadPageIntoCanvas(pages[currentPageIdx], null)
                            }
                        }
                        onSavedMainThread?.invoke()
                    }
                }
            }, {
                it.printStackTrace()
                if (onSavedMainThread != null) {
                    mainHandler.post(onSavedMainThread)
                }
            })
    }

    private fun flushSplitSaveBlockingIfDirty() {
        if (!splitPageDirty) return
        val snb = splitNotebook ?: return
        val page = splitPages.getOrNull(splitPageIdx) ?: return
        try {
            val snap = penManager.snapshotShapesAndHistory(true)
            val (saveW, saveH) = PagePreviewGeometry.resolveSaveDimensions(
                canvasWidthPx = penManager.canvasWidth,
                canvasHeightPx = penManager.canvasHeight,
                logicalPageHeightPx = penManager.logicalPageHeightPx,
                existingPageWidthPx = page.widthPx,
                existingPageHeightPx = page.heightPx,
            )
            splitPageDirty = false
            repository.savePageShapes(snb.id, page.id, snap.shapes, saveW, saveH)
            NotebookHistoryStore.saveHistory(
                context = applicationContext,
                notebookId = snb.id,
                pageKey = page.id,
                currentShapes = snap.shapes,
                snapshot = snap.history,
            )
            NotebookThumbnailCache.invalidateNotebook(this, snb.id)
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    private fun getSplitTopBarHeightPx(): Int {
        return binding.splitTopPane.height.takeIf { it > 0 }
            ?: (37 * resources.displayMetrics.density).toInt()
    }

    private fun getSplitBottomBarHeightPx(): Int {
        return binding.splitBottomPane.height.takeIf { it > 0 }
            ?: (38.5f * resources.displayMetrics.density).toInt()
    }

    private fun getSplitCanvasHeightPx(): Int {
        return binding.surfaceViewRoot.height.takeIf { it > 0 }
            ?: surfaceView.height.takeIf { it > 0 }
            ?: penManager.canvasHeight.takeIf { it > 0 }
            ?: resources.displayMetrics.heightPixels
    }

    private fun positionSplitBottomBarForRatio(ratio: Float = splitPaneRatio): Int {
        val canvasH = getSplitCanvasHeightPx()
        val topBarH = getSplitTopBarHeightPx()
        val botBarH = getSplitBottomBarHeightPx()
        val dividerY = SplitScreenGeometry.computeDividerY(
            canvasHeightPx = canvasH,
            topBarHeightPx = topBarH,
            bottomBarHeightPx = botBarH,
            ratio = ratio,
        )
        (binding.splitBottomPane.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != dividerY) {
                lp.topMargin = dividerY
                binding.splitBottomPane.layoutParams = lp
            }
        }
        if (binding.splitBottomPane.translationY != 0f) {
            binding.splitBottomPane.translationY = 0f
        }
        return dividerY
    }

    private fun syncTopSplitHeaderOnly() {
        val topNb = splitNotebook ?: return
        val sameNotebookSplit = topNb.id == notebook?.id
        val total = splitPages.size.coerceAtLeast(1)
        val cur = (splitPageIdx + 1).coerceIn(1, total)
        binding.txtSplitTitle.text = SplitScreenGeometry.formatPaneTitle(topNb.title, sameNotebookSplit, isTopPane = true)
        binding.txtSplitPage.text = "$cur / $total"
        binding.btnSplitPrev.alpha = if (splitPageIdx > 0) 1f else 0.35f
        binding.btnSplitNext.alpha = if (splitPageIdx < total - 1) 1f else 0.35f
        if (binding.splitTopPane.visibility == View.VISIBLE) {
            runCatching { EpdController.invalidate(binding.splitTopPane, UpdateMode.DU) }
        }
    }

    private fun syncBottomSplitHeaderUi() {
        val nb = notebook ?: return
        val sameNotebookSplit = splitNotebook?.id == nb.id
        val total = pages.size.coerceAtLeast(1)
        val cur = (currentPageIdx + 1).coerceIn(1, total)
        binding.txtSplitBottomTitle.text = SplitScreenGeometry.formatPaneTitle(nb.title, sameNotebookSplit, isTopPane = false)
        binding.txtSplitBottomPage.text = if (isContinuousNotebook) "$cur / $total∞" else "$cur / $total"
        binding.btnSplitBottomPrev.alpha = if (currentPageIdx > 0) 1f else 0.35f
        binding.btnSplitBottomNext.alpha = if (currentPageIdx < total - 1) 1f else 0.85f
        if (binding.splitBottomPane.visibility == View.VISIBLE) {
            runCatching { EpdController.invalidate(binding.splitBottomPane, UpdateMode.DU) }
        }
    }

    private fun positionSplitRatioBadgeAtDividerY(dividerY: Int, ratio: Float) {
        val dp = resources.displayMetrics.density
        val badge = binding.txtSplitRatioBadge
        badge.text = SplitScreenGeometry.formatRatioLabel(ratio)
        val badgeH = badge.height.takeIf { it > 0 } ?: (28 * dp).toInt()
        val minTop = getSplitTopBarHeightPx() + (6 * dp).toInt()
        val desiredTop = (dividerY - badgeH - (8 * dp).toInt()).coerceAtLeast(minTop)
        (badge.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                badge.layoutParams = lp
            }
        }
        if (badge.visibility != View.VISIBLE) {
            badge.visibility = View.VISIBLE
        }
    }

    private fun setupSplitDividerDragCallbacks() {
        val bar = binding.splitBottomPane
        bar.onStylusContactDown = {
            penManager.suspendRawDrawingImmediate()
        }
        bar.onStylusTapUpWithoutDrag = {
            mainHandler.post {
                if (!isDraggingSplitDivider && !lassoMode && !dialogOverlayShowing && !launchingExternalActivity && activeDialogCount == 0) {
                    resumeAfterToolSwitch()
                }
            }
        }
        bar.onDragStart = { _ ->
            if (lassoMode) exitLassoMode()
            isDraggingSplitDivider = true
            penManager.suspendRawDrawingImmediate()
            splitDragStartDividerY = (bar.layoutParams as? FrameLayout.LayoutParams)?.topMargin
                ?: positionSplitBottomBarForRatio(splitPaneRatio)
            splitDragLastPreviewUptimeMs = 0L
            splitDragLastAppliedTranslationY = 0f
            splitDragLastSnappedCenter = kotlin.math.abs(splitPaneRatio - SplitScreenGeometry.DEFAULT_RATIO) < 0.002f
            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
            positionSplitRatioBadgeAtDividerY(splitDragStartDividerY, splitPaneRatio)
        }
        bar.onDragMove = { deltaRawY ->
            if (isDraggingSplitDivider) {
                val canvasH = getSplitCanvasHeightPx()
                val topBarH = getSplitTopBarHeightPx()
                val botBarH = getSplitBottomBarHeightPx()
                val targetRatio = SplitScreenGeometry.computeRatioFromDividerY(
                    dividerY = (splitDragStartDividerY + deltaRawY).roundToInt(),
                    canvasHeightPx = canvasH,
                    topBarHeightPx = topBarH,
                    bottomBarHeightPx = botBarH,
                    snapCenter = true,
                )
                val targetY = SplitScreenGeometry.computeDividerY(canvasH, topBarH, botBarH, targetRatio)
                val targetTransY = (targetY - splitDragStartDividerY).toFloat()
                val snappedCenter = kotlin.math.abs(targetRatio - SplitScreenGeometry.DEFAULT_RATIO) < 0.002f
                val now = SystemClock.uptimeMillis()
                val crossedCenterSnap = snappedCenter && !splitDragLastSnappedCenter
                if (crossedCenterSnap ||
                    (now - splitDragLastPreviewUptimeMs >= 20L &&
                        kotlin.math.abs(targetTransY - splitDragLastAppliedTranslationY) >= 2f)
                ) {
                    splitDragLastPreviewUptimeMs = now
                    splitDragLastAppliedTranslationY = targetTransY
                    splitDragLastSnappedCenter = snappedCenter
                    bar.translationY = targetTransY
                    positionSplitRatioBadgeAtDividerY(targetY, targetRatio)
                }
            }
        }
        bar.onDragEnd = { deltaRawY, commit ->
            isDraggingSplitDivider = false
            binding.txtSplitRatioBadge.visibility = View.GONE
            if (commit) {
                val canvasH = getSplitCanvasHeightPx()
                val topBarH = getSplitTopBarHeightPx()
                val botBarH = getSplitBottomBarHeightPx()
                val finalRatio = SplitScreenGeometry.computeRatioFromDividerY(
                    dividerY = (splitDragStartDividerY + deltaRawY).roundToInt(),
                    canvasHeightPx = canvasH,
                    topBarHeightPx = topBarH,
                    bottomBarHeightPx = botBarH,
                    snapCenter = true,
                )
                applyCommittedSplitRatio(finalRatio)
            } else {
                bar.translationY = 0f
                runCatching { EpdController.clearTransientUpdate(true) }
                if (!lassoMode && activeDialogCount == 0) {
                    resumeAfterToolSwitch()
                }
            }
        }
        bar.onDoubleTapReset = {
            if (kotlin.math.abs(splitPaneRatio - SplitScreenGeometry.DEFAULT_RATIO) > 0.005f) {
                applyCommittedSplitRatio(SplitScreenGeometry.DEFAULT_RATIO)
                Toast.makeText(this, "Split reset to 50% / 50%", Toast.LENGTH_SHORT).show()
            } else if (!lassoMode && activeDialogCount == 0) {
                resumeAfterToolSwitch()
            }
        }
    }

    private fun applyCommittedSplitRatio(nextRatio: Float) {
        if (splitNotebook == null || binding.splitBottomPane.visibility != View.VISIBLE) return
        splitPaneRatio = SplitScreenGeometry.clampRatio(nextRatio)
        AppUiPrefs.setSplitScreenRatio(this, splitPaneRatio)
        binding.txtSplitRatioBadge.visibility = View.GONE
        positionSplitBottomBarForRatio(splitPaneRatio)

        binding.splitBottomPane.post {
            if (splitNotebook == null || isFinishing || isDestroyed) return@post
            val topBarH = getTopDockBottomPx() + getSplitTopBarHeightPx()
            val botBarH = getSplitBottomBarHeightPx()
            val excludeViews = collectOverlayExcludeViews()
            penManager.createObservable()
                .map { pm ->
                    pm.updateSplitLayoutAndRender(splitPaneRatio, topBarH, botBarH, excludeViews, true)
                    pm
                }
                .subscribe({
                    mainHandler.post {
                        runCatching { EpdController.clearTransientUpdate(false) }
                        runCatching { EpdController.repaintEveryThing(UpdateMode.GC) }
                        syncZoomPill(penManager.getViewportState(lastEditedTopPane))
                        mainHandler.postDelayed({
                            if (!isDraggingSplitDivider && !lassoMode && activeDialogCount == 0 && !isFinishing && !isDestroyed) {
                                resumeAfterToolSwitch()
                            }
                        }, 180L)
                    }
                }, {
                    it.printStackTrace()
                    mainHandler.post {
                        runCatching { EpdController.clearTransientUpdate(true) }
                        if (!lassoMode && activeDialogCount == 0) {
                            resumeAfterToolSwitch()
                        }
                    }
                })
        }
    }

    private fun openNotebookInSplitTop(targetNotebookId: String) {
        val sameAsBottom = targetNotebookId == notebook?.id
        val topNb = repository.getNotebook(targetNotebookId) ?: return
        val topPages = repository.listPages(topNb.id).toMutableList()
        if (topPages.isEmpty()) return

        if (surfaceView.height > 0) {
            fullScreenCanvasHeightPx = maxOf(fullScreenCanvasHeightPx, surfaceView.height)
        }

        closeNotebooksSidebar(resumeDrawing = false)
        val proceed: () -> Unit = {
            saveSplitPageAsync {
                val refreshedPages = repository.listPages(topNb.id).toMutableList().ifEmpty { topPages }
                // Splitting a 1-page standard notebook automatically creates Page 2 so both panes show distinct pages
                if (sameAsBottom && refreshedPages.size == 1 && !topNb.isPdfNotebook) {
                    val tpl = refreshedPages.first().template
                    val customTplId = refreshedPages.first().customTemplateId
                    val created = repository.addPage(topNb.id, tpl, customTplId)
                    refreshedPages += created
                    if (pages.none { it.id == created.id }) {
                        pages += created
                        if (isContinuousNotebook) {
                            val meta = PenManager.ContinuousPageMeta(
                                created.id,
                                pages.lastIndex,
                                created.template,
                                created.customTemplateId,
                                topNb.pdfPath,
                                created.pdfPageIndex,
                            )
                            runOnPenThread { pm -> pm.appendContinuousPageMeta(meta) }
                        }
                        syncPageHeaderUi()
                    }
                }
                splitNotebook = topNb
                splitPages = refreshedPages
                splitPageIdx = if (sameAsBottom) {
                    SplitScreenGeometry.pickComplementaryPageIndex(currentPageIdx, refreshedPages.size)
                } else {
                    OpenNotebooksManager.getSavedPageIndex(topNb.id).coerceIn(0, refreshedPages.lastIndex)
                }
                splitPageDirty = false
                lastHoveredTopPane = null
                if (!sameAsBottom) {
                    OpenNotebooksManager.openOrUpdate(topNb, splitPageIdx, refreshedPages.size)
                }
                syncOpenTabsBadge()

                binding.splitTopPane.visibility = View.VISIBLE
                binding.splitBottomPane.visibility = View.VISIBLE
                syncTopSplitHeaderOnly()
                syncBottomSplitHeaderUi()
                positionSplitBottomBarForRatio(splitPaneRatio)
                penManager.setLogicalPageHeightPx(computeLogicalPageHeightPx())
                binding.splitBottomPane.post {
                    positionSplitBottomBarForRatio(splitPaneRatio)
                    binding.splitBottomPane.post {
                        loadSplitTopPageIntoCanvas()
                    }
                }
                if (sameAsBottom) {
                    Toast.makeText(
                        this,
                        "Split: p.${splitPageIdx + 1} (Top) & p.${currentPageIdx + 1} (Bottom)",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
        if (sameAsBottom) {
            saveCurrentPageAsync(proceed)
        } else {
            proceed()
        }
    }

    private fun loadSplitTopPageIntoCanvas() {
        val topNb = splitNotebook ?: return
        val page = splitPages.getOrNull(splitPageIdx) ?: return
        val total = splitPages.size.coerceAtLeast(1)
        val cur = (splitPageIdx + 1).coerceIn(1, total)
        val sameNotebookSplit = topNb.id == notebook?.id

        binding.txtSplitTitle.text = SplitScreenGeometry.formatPaneTitle(topNb.title, sameNotebookSplit, isTopPane = true)
        binding.txtSplitPage.text = "$cur / $total"
        binding.btnSplitPrev.alpha = if (splitPageIdx > 0) 1f else 0.35f
        binding.btnSplitNext.alpha = if (splitPageIdx < total - 1) 1f else 0.35f
        if (!sameNotebookSplit) {
            OpenNotebooksManager.openOrUpdate(topNb, splitPageIdx, total)
        }
        runCatching { EpdController.invalidate(binding.splitTopPane, UpdateMode.DU) }
        syncBottomSplitHeaderUi()

        syncFloatingOverlayPositions()
        val gen = ++splitRenderGeneration
        val topBarH = getTopDockBottomPx() + getSplitTopBarHeightPx()
        val botBarH = getSplitBottomBarHeightPx()
        val excludeViews = collectOverlayExcludeViews()
        val pdfPath = topNb.pdfPath

        ioExecutor.execute {
            try {
                val shapes = repository.loadPageShapes(page.id)
                val images = repository.listPageImages(page.id)
                val tapes = repository.listPageTapes(page.id)
                val restoredHistory = NotebookHistoryStore.loadHistory(applicationContext, topNb.id, page.id, shapes)
                penManager.createObservable()
                    .map { pm ->
                        if (gen == splitRenderGeneration && splitNotebook != null) {
                            pm.openSplitPaneContent(
                                shapes,
                                page.template,
                                page.customTemplateId,
                                pdfPath,
                                page.pdfPageIndex,
                                images,
                                topBarH,
                                botBarH,
                                splitPaneRatio,
                                excludeViews,
                            )
                            pm.restoreHistorySnapshot(true, restoredHistory)
                            pm.updatePageTapesAndRender(true, tapes)
                        }
                        pm
                    }
                    .subscribe({
                        mainHandler.post {
                            if (gen != splitRenderGeneration || splitNotebook == null || isFinishing || isDestroyed) {
                                return@post
                            }
                            splitPageImages = images.toMutableList()
                            splitPageTapes = tapes.toMutableList()
                            splitPageDirty = false
                            if (!lassoMode && activeDialogCount == 0) {
                                resumeAfterToolSwitch()
                            }
                        }
                    }, { it.printStackTrace() })
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        }
    }

    private fun navigateSplitPage(delta: Int, autoAddIfLast: Boolean) {
        val topNb = splitNotebook ?: return
        if (splitPages.isEmpty()) return
        val target = splitPageIdx + delta
        if (target < 0) return
        if (target >= splitPages.size) {
            if (!autoAddIfLast) return
            val tpl = if (topNb.isPdfNotebook) {
                AppUiPrefs.getDefaultTemplate(this)
            } else {
                splitPages.getOrNull(splitPageIdx)?.template ?: topNb.defaultTemplate
            }
            val customTplId = if (topNb.isPdfNotebook) {
                AppUiPrefs.getDefaultCustomTemplateId(this)
            } else {
                splitPages.getOrNull(splitPageIdx)?.customTemplateId ?: topNb.defaultCustomTemplateId
            }
            saveSplitPageAsync {
                ioExecutor.execute {
                    val created = repository.addPage(topNb.id, tpl, customTplId)
                    mainHandler.post {
                        splitPages += created
                        splitPageIdx = splitPages.lastIndex
                        if (topNb.id == notebook?.id && pages.none { it.id == created.id }) {
                            pages += created
                            syncPageHeaderUi()
                        }
                        Toast.makeText(this, "Top pane: added page ${splitPages.size}", Toast.LENGTH_SHORT).show()
                        loadSplitTopPageIntoCanvas()
                    }
                }
            }
            return
        }
        if (target == splitPageIdx) return
        saveSplitPageAsync {
            splitPageIdx = target
            loadSplitTopPageIntoCanvas()
        }
    }

    private fun showSplitGoToPageDialog() {
        val total = splitPages.size
        if (total <= 1) return
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildInputSheetDialog(
                activity = this,
                title = "Top Pane — Go to Page",
                subtitle = "Enter page number (1 – $total)",
                initialText = "${splitPageIdx + 1}",
                hint = "Page number (1 - $total)",
                inputType = InputType.TYPE_CLASS_NUMBER,
                confirmText = "Go",
            ) { raw ->
                val target = raw.trim().toIntOrNull()
                if (target != null && target in 1..total && target - 1 != splitPageIdx) {
                    saveSplitPageAsync {
                        splitPageIdx = target - 1
                        loadSplitTopPageIntoCanvas()
                    }
                }
            },
        )
    }

    private fun navigateBottomSplitPage(delta: Int, autoAddIfLast: Boolean) {
        if (pages.isEmpty()) return
        val target = currentPageIdx + delta
        if (target < 0) return
        if (target >= pages.size) {
            if (autoAddIfLast) {
                addNewPageAndSwitch(showToast = true)
            }
            return
        }
        switchToPage(target)
    }

    private fun showBottomSplitGoToPageDialog() {
        val total = pages.size
        if (total <= 1) return
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildInputSheetDialog(
                activity = this,
                title = "Bottom Pane — Go to Page",
                subtitle = "Enter page number (1 – $total)",
                initialText = "${currentPageIdx + 1}",
                hint = "Page number (1 - $total)",
                inputType = InputType.TYPE_CLASS_NUMBER,
                confirmText = "Go",
            ) { raw ->
                val target = raw.trim().toIntOrNull()
                if (target != null && target in 1..total && target - 1 != currentPageIdx) {
                    switchToPage(target - 1, explicitJump = true)
                }
            },
        )
    }

    private fun snipFromSplitBottomPane() {
        val botNb = notebook ?: return
        val botPage = pages.getOrNull(currentPageIdx) ?: return
        if (splitNotebook == null) return
        if (lassoMode) exitLassoMode()
        snipAskDestination = false
        snipDropToTopPane = true
        saveCurrentPageAsync {
            if (!botNb.pdfPath.isNullOrBlank() && botPage.pdfPageIndex >= 0) {
                launchingExternalActivity = true
                pauseRawDrawing()
                val intent = Intent(this, PdfSnipActivity::class.java)
                    .putExtra(PdfSnipActivity.EXTRA_PDF_PATH, botNb.pdfPath)
                    .putExtra(PdfSnipActivity.EXTRA_PDF_PAGE_INDEX, botPage.pdfPageIndex)
                    .putExtra(PdfSnipActivity.EXTRA_HINT_TEXT, "Snip from ${botNb.title} → top note")
                pdfSnipLauncher.launch(intent)
            } else {
                launchingExternalActivity = true
                pauseRawDrawing()
                ioExecutor.execute {
                    try {
                        val shapes = repository.loadPageShapes(botPage.id)
                        val images = repository.listPageImages(botPage.id)
                        val file = NoteExporter.exportPagePng(
                            context = this,
                            notebookTitle = "${botNb.title}_split_bot_snip",
                            pageIndex = currentPageIdx,
                            template = botPage.template,
                            pdfPath = botNb.pdfPath,
                            pdfPageIndex = botPage.pdfPageIndex,
                            images = images,
                            shapes = shapes,
                            widthPx = if (botPage.widthPx > 0) botPage.widthPx else (penManager.canvasWidth.takeIf { it > 0 } ?: PagePreviewGeometry.DEFAULT_A4_WIDTH_PX),
                            heightPx = if (botPage.heightPx > 0) botPage.heightPx else (penManager.getLogicalPageHeight(penManager.canvasHeight).takeIf { it > 0 } ?: PagePreviewGeometry.DEFAULT_A4_HEIGHT_PX),
                        )
                        mainHandler.post {
                            val intent = Intent(this, PdfSnipActivity::class.java)
                                .putExtra(PdfSnipActivity.EXTRA_IMAGE_PATH, file.absolutePath)
                                .putExtra(PdfSnipActivity.EXTRA_HINT_TEXT, "Snip ${botNb.title} p.${currentPageIdx + 1} → top note")
                            pdfSnipLauncher.launch(intent)
                        }
                    } catch (t: Throwable) {
                        t.printStackTrace()
                        mainHandler.post {
                            snipDropToTopPane = false
                            launchingExternalActivity = false
                            resumeRawDrawing(true, true, PenEvent.POPUP_RESUME_PEN_TIME_MS)
                        }
                    }
                }
            }
        }
    }

    private fun closeBottomSplitNotebook() {
        val topNb = splitNotebook
        if (topNb == null) {
            closeSplitScreen()
            return
        }
        if (lassoMode) exitLassoMode()
        val targetPageIdx = splitPageIdx
        val sameNotebookSplit = topNb.id == notebook?.id
        saveCurrentPageAsync {
            saveSplitPageAsync {
                if (!sameNotebookSplit) {
                    triggerAutoExportPdfIfNeeded()
                }
                val refreshedTop = repository.getNotebook(topNb.id) ?: topNb
                val refreshedTopPages = repository.listPages(refreshedTop.id).ifEmpty { splitPages }.toMutableList()
                splitRenderGeneration++
                splitNotebook = null
                splitPages = mutableListOf()
                splitPageIdx = 0
                splitPageImages = mutableListOf()
                splitPageTapes = mutableListOf()
                splitPageDirty = false
                lastEditedTopPane = false
                lastHoveredTopPane = null
                binding.splitTopPane.visibility = View.GONE
                binding.splitBottomPane.visibility = View.GONE
                binding.txtSplitRatioBadge.visibility = View.GONE
                syncFloatingOverlayPositions()
                penManager.setLogicalPageHeightPx(0)

                notebook = refreshedTop
                pages = refreshedTopPages
                currentPageIdx = targetPageIdx.coerceIn(0, pages.lastIndex)
                currentPageDirty = false
                if (!sameNotebookSplit) {
                    notebookModifiedThisSession = false
                    pageJumpHistory.clear()
                }

                syncPageHeaderUi()
                syncJumpBackPill()
                syncOpenTabsBadge()
                val excludeViews = collectOverlayExcludeViews()
                penManager.createObservable()
                    .map { pm ->
                        pm.closeSplitPane(excludeViews)
                        pm
                    }
                    .subscribe({
                        mainHandler.post {
                            loadPageIntoCanvas(pages[currentPageIdx], null)
                        }
                    }, { it.printStackTrace() })
            }
        }
    }

    private fun snipFromSplitTopPane() {
        val topNb = splitNotebook ?: return
        val topPage = splitPages.getOrNull(splitPageIdx) ?: return
        if (lassoMode) exitLassoMode()
        snipAskDestination = false // Always drop snipped diagram straight into bottom active notebook!
        snipDropToTopPane = false
        saveSplitPageAsync {
            if (!topNb.pdfPath.isNullOrBlank() && topPage.pdfPageIndex >= 0) {
                launchingExternalActivity = true
                pauseRawDrawing()
                val intent = Intent(this, PdfSnipActivity::class.java)
                    .putExtra(PdfSnipActivity.EXTRA_PDF_PATH, topNb.pdfPath)
                    .putExtra(PdfSnipActivity.EXTRA_PDF_PAGE_INDEX, topPage.pdfPageIndex)
                    .putExtra(PdfSnipActivity.EXTRA_HINT_TEXT, "Snip from ${topNb.title} → bottom note")
                pdfSnipLauncher.launch(intent)
            } else {
                launchingExternalActivity = true
                pauseRawDrawing()
                ioExecutor.execute {
                    try {
                        val shapes = repository.loadPageShapes(topPage.id)
                        val images = repository.listPageImages(topPage.id)
                        val file = NoteExporter.exportPagePng(
                            context = this,
                            notebookTitle = "${topNb.title}_split_snip",
                            pageIndex = splitPageIdx,
                            template = topPage.template,
                            pdfPath = topNb.pdfPath,
                            pdfPageIndex = topPage.pdfPageIndex,
                            images = images,
                            shapes = shapes,
                            widthPx = if (topPage.widthPx > 0) topPage.widthPx else (penManager.canvasWidth.takeIf { it > 0 } ?: PagePreviewGeometry.DEFAULT_A4_WIDTH_PX),
                            heightPx = if (topPage.heightPx > 0) topPage.heightPx else (penManager.getLogicalPageHeight(penManager.canvasHeight).takeIf { it > 0 } ?: PagePreviewGeometry.DEFAULT_A4_HEIGHT_PX),
                        )
                        mainHandler.post {
                            val intent = Intent(this, PdfSnipActivity::class.java)
                                .putExtra(PdfSnipActivity.EXTRA_IMAGE_PATH, file.absolutePath)
                                .putExtra(PdfSnipActivity.EXTRA_HINT_TEXT, "Snip ${topNb.title} p.${splitPageIdx + 1} → bottom note")
                            pdfSnipLauncher.launch(intent)
                        }
                    } catch (t: Throwable) {
                        t.printStackTrace()
                        mainHandler.post {
                            launchingExternalActivity = false
                            resumeRawDrawing(true, true, PenEvent.POPUP_RESUME_PEN_TIME_MS)
                        }
                    }
                }
            }
        }
    }

    private fun swapSplitTopAndBottom() {
        val bottomNb = notebook ?: return
        val topNb = splitNotebook ?: return
        if (lassoMode) exitLassoMode()

        val prevBottomIdx = currentPageIdx
        val prevTopIdx = splitPageIdx
        val sameNotebookSplit = topNb.id == bottomNb.id
        OpenNotebooksManager.openOrUpdate(bottomNb, prevBottomIdx, pages.size)
        if (!sameNotebookSplit) {
            OpenNotebooksManager.openOrUpdate(topNb, prevTopIdx, splitPages.size)
        }

        saveCurrentPageAsync {
            saveSplitPageAsync {
                if (!sameNotebookSplit) {
                    triggerAutoExportPdfIfNeeded()
                }
                val refreshedTop = repository.getNotebook(topNb.id) ?: topNb
                val refreshedTopPages = repository.listPages(refreshedTop.id).ifEmpty { splitPages }.toMutableList()
                val refreshedBottom = if (sameNotebookSplit) {
                    refreshedTop
                } else {
                    repository.getNotebook(bottomNb.id) ?: bottomNb
                }
                val refreshedBottomPages = if (sameNotebookSplit) {
                    refreshedTopPages.toMutableList()
                } else {
                    repository.listPages(refreshedBottom.id).ifEmpty { pages }.toMutableList()
                }

                // Swap Top <-> Bottom
                splitNotebook = refreshedBottom
                splitPages = refreshedBottomPages
                splitPageIdx = prevBottomIdx.coerceIn(0, refreshedBottomPages.lastIndex)
                splitPageDirty = false

                notebook = refreshedTop
                pages = refreshedTopPages
                currentPageIdx = prevTopIdx.coerceIn(0, pages.lastIndex)
                currentPageDirty = false
                if (!sameNotebookSplit) {
                    notebookModifiedThisSession = false
                    pageJumpHistory.clear()
                }
                lastEditedTopPane = false

                syncPageHeaderUi()
                syncJumpBackPill()
                syncOpenTabsBadge()
                loadPageIntoCanvas(pages[currentPageIdx]) {
                    loadSplitTopPageIntoCanvas()
                }
                Toast.makeText(
                    this,
                    if (sameNotebookSplit) "Swapped top & bottom pages" else "Swapped top & bottom notebooks",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun closeSplitScreen() {
        if (splitNotebook == null && binding.splitTopPane.visibility != View.VISIBLE) return
        saveSplitPageAsync {
            splitRenderGeneration++
            splitNotebook = null
            splitPages = mutableListOf()
            splitPageIdx = 0
            splitPageImages = mutableListOf()
            splitPageDirty = false
            lastEditedTopPane = false
            lastHoveredTopPane = null
            binding.splitTopPane.visibility = View.GONE
            binding.splitBottomPane.visibility = View.GONE
            binding.txtSplitRatioBadge.visibility = View.GONE
            syncFloatingOverlayPositions()
            penManager.setLogicalPageHeightPx(0)
            val excludeViews = collectOverlayExcludeViews()
            penManager.createObservable()
                .map { pm ->
                    pm.closeSplitPane(excludeViews)
                    pm
                }
                .subscribe({
                    mainHandler.post {
                        syncZoomPill(penManager.viewportState)
                        if (!lassoMode && activeDialogCount == 0) {
                            resumeAfterToolSwitch()
                        }
                    }
                }, { it.printStackTrace() })
        }
    }

    private fun showExportDialog() {
        val nb = notebook ?: return
        val defaultTree = StorageSettings.getPdfExportFolderUri(this)
        val folderLabel = StorageSettings.getPdfExportFolderLabel(this)
        val nbSubfolder = repository.getFolderPathString(nb.folderId, " / ")
        val targetPathPreview = if (nbSubfolder != null) {
            "$folderLabel / $nbSubfolder / ${nb.title}.pdf"
        } else {
            "$folderLabel / ${nb.title}.pdf"
        }
        val pageStats = repository.getNotebookExportComplexity(nb.id)
        val initialQuality = AppUiPrefs.getPdfExportQuality(this)
        val actions = mutableListOf<EditorialSheetHelper.PdfExportAction>()

        actions += EditorialSheetHelper.PdfExportAction(
            title = "Share PDF via QR Code",
            subtitle = "Saves to $targetPathPreview & shares over Wi-Fi",
            badge = "QR",
        ) { q, selPages -> exportNotebookPdfViaQr(q, selPages) }

        actions += EditorialSheetHelper.PdfExportAction(
            title = "Save PDF Locally (By Folder)",
            subtitle = targetPathPreview,
            badge = "LOCAL",
        ) { q, selPages -> exportNotebookToDefaultFolder(q, selPages) }

        actions += EditorialSheetHelper.PdfExportAction(
            title = "Save PDF to Custom Location...",
            subtitle = "Pick a one-off folder or filename manually",
        ) { q, selPages ->
            pendingExportQuality = q
            pendingExportSelectedPages = selPages
            savePdfDocumentLauncher.launch("${nb.title}.pdf")
        }
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Export & Share PDF",
            subtitle = "Quick Share, email, messaging, or Drive",
        ) { q, selPages -> exportNotebookToPdf(destinationUri = null, quality = q, selectedPageIndices = selPages) }
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Export Current Page as PNG",
            subtitle = "High-resolution single-page image",
        ) { _, _ -> exportCurrentPagePng() }
        actions += EditorialSheetHelper.PdfExportAction(
            title = if (defaultTree != null) "Change Default PDF Export Folder" else "Choose Custom PDF Export Folder",
            subtitle = "Current: $folderLabel",
        ) { _, _ -> pickPdfExportFolderLauncher.launch(defaultTree) }

        val editorW = penManager.canvasWidth.takeIf { it > 0 } ?: 1754
        val editorH = if (isContinuousNotebook) {
            penManager.continuousA4PageHeight
        } else {
            penManager.getLogicalPageHeight(penManager.canvasHeight).takeIf { it > 0 } ?: 2480
        }
        showCustomDialogPausingRawDrawing(
            EditorialSheetHelper.buildPdfExportSheetDialog(
                activity = this,
                title = "Export",
                subtitle = "${nb.title}  •  ${pages.size} page(s)",
                pageStats = pageStats,
                initialQuality = initialQuality,
                onQualityChanged = { q -> AppUiPrefs.setPdfExportQuality(this, q) },
                actions = actions,
                closeText = "Cancel",
                pages = pages.toList(),
                pdfPath = nb.pdfPath,
                repository = repository,
                currentPageIndex = currentPageIdx,
                editorWidthPx = editorW,
                editorHeightPx = editorH,
                onOpenSubDialog = { sub -> showCustomDialogPausingRawDrawing(sub) },
            ),
        )
    }

    private fun exportNotebookPdfViaQr(
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
        selectedPageIndices: Set<Int>? = null,
    ) {
        val nb = notebook ?: return
        val totalPages = (selectedPageIndices?.size ?: pages.size).coerceAtLeast(1)
        val folderLabel = StorageSettings.getPdfExportFolderLabel(this)
        saveCurrentPageAsync {
            val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
                activity = this,
                title = "Preparing PDF for QR",
                subtitle = "${nb.title}  •  ${quality.label} (${quality.dpiLabel})",
                totalPages = totalPages,
                initialStatus = "Exporting & saving to $folderLabel...",
            )
            showCustomDialogPausingRawDrawing(progress.dialog)
            ioExecutor.execute {
                try {
                    val result = NoteExporter.exportNotebookPdfForQr(
                        context = this,
                        repository = repository,
                        notebookId = nb.id,
                        notebookTitle = nb.title,
                        fallbackWidthPx = penManager.canvasWidth,
                        fallbackHeightPx = penManager.getLogicalPageHeight(penManager.canvasHeight),
                        quality = quality,
                        selectedPageIndices = selectedPageIndices,
                        isCancelled = { progress.isCancelled },
                        onProgress = { done, total ->
                            progress.updateProgress(done, total)
                        },
                    )
                    val file = result.serveFile
                    mainHandler.post {
                        progress.dismissSafely()
                        if (isFinishing || isDestroyed || file == null) return@post
                        activeQrSession?.close()
                        val session = QrShareSheetHelper.buildQrPdfShareSession(
                            activity = this,
                            pdfFile = file,
                            notebookTitle = nb.title,
                            savedLocationNote = result.fullSavedDisplayPath,
                            deleteTempFileOnDismiss = true,
                        ) { shareExportedFile(file, "application/pdf") }
                        activeQrSession = session
                        showCustomDialogPausingRawDrawing(session.dialog) {
                            runCatching { session.server?.close() }
                            if (activeQrSession === session) {
                                activeQrSession = null
                            }
                        }
                    }
                } catch (_: NoteExporter.ExportCancelledException) {
                    mainHandler.post {
                        progress.dismissSafely()
                        Toast.makeText(this, "PDF export cancelled", Toast.LENGTH_SHORT).show()
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        progress.dismissSafely()
                        Toast.makeText(this, "PDF export failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun exportNotebookToDefaultFolder(
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
        selectedPageIndices: Set<Int>? = null,
    ) {
        val nb = notebook ?: return
        val label = StorageSettings.getPdfExportFolderLabel(this)
        val totalPages = (selectedPageIndices?.size ?: pages.size).coerceAtLeast(1)
        saveCurrentPageAsync {
            val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
                activity = this,
                title = "Exporting PDF",
                subtitle = "${nb.title}  •  ${quality.label} (${quality.dpiLabel})",
                totalPages = totalPages,
                initialStatus = "Saving to $label...",
            )
            showCustomDialogPausingRawDrawing(progress.dialog)
            ioExecutor.execute {
                try {
                    val result = NoteExporter.exportNotebookPdfToOrganizedFolder(
                        context = this,
                        repository = repository,
                        notebookId = nb.id,
                        notebookTitle = nb.title,
                        fallbackWidthPx = penManager.canvasWidth,
                        fallbackHeightPx = penManager.getLogicalPageHeight(penManager.canvasHeight),
                        quality = quality,
                        selectedPageIndices = selectedPageIndices,
                        isCancelled = { progress.isCancelled },
                        onProgress = { done, total ->
                            progress.updateProgress(done, total)
                        },
                    )
                    mainHandler.post {
                        progress.dismissSafely()
                        Toast.makeText(
                            this,
                            "Saved ${result.savedRelativePath} (${quality.label}) in ${result.folderDisplayLabel}",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                } catch (_: NoteExporter.ExportCancelledException) {
                    mainHandler.post {
                        progress.dismissSafely()
                        Toast.makeText(this, "PDF export cancelled", Toast.LENGTH_SHORT).show()
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        progress.dismissSafely()
                        Toast.makeText(this, "PDF export failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun exportNotebookToPdf(
        destinationUri: Uri?,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
        selectedPageIndices: Set<Int>? = null,
    ) {
        val nb = notebook ?: return
        val totalPages = (selectedPageIndices?.size ?: pages.size).coerceAtLeast(1)
        saveCurrentPageAsync {
            val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
                activity = this,
                title = if (destinationUri != null) "Saving PDF" else "Exporting PDF",
                subtitle = "${nb.title}  •  ${quality.label} (${quality.dpiLabel})",
                totalPages = totalPages,
                initialStatus = "Rendering & streaming compressed PDF...",
            )
            showCustomDialogPausingRawDrawing(progress.dialog)
            ioExecutor.execute {
                try {
                    val file = NoteExporter.exportNotebookPdf(
                        context = this,
                        repository = repository,
                        notebookId = nb.id,
                        notebookTitle = nb.title,
                        fallbackWidthPx = penManager.canvasWidth,
                        fallbackHeightPx = penManager.getLogicalPageHeight(penManager.canvasHeight),
                        destinationUri = destinationUri,
                        quality = quality,
                        selectedPageIndices = selectedPageIndices,
                        isCancelled = { progress.isCancelled },
                        onProgress = { done, total ->
                            progress.updateProgress(done, total)
                        },
                    )
                    mainHandler.post {
                        progress.dismissSafely()
                        if (destinationUri != null) {
                            Toast.makeText(this, "PDF saved (${quality.label})", Toast.LENGTH_LONG).show()
                        } else if (file != null) {
                            shareExportedFile(file, "application/pdf")
                        }
                    }
                } catch (_: NoteExporter.ExportCancelledException) {
                    mainHandler.post {
                        progress.dismissSafely()
                        Toast.makeText(this, "PDF export cancelled", Toast.LENGTH_SHORT).show()
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        progress.dismissSafely()
                        Toast.makeText(this, "PDF export failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun exportCurrentPagePng() {
        val nb = notebook ?: return
        val page = pages.getOrNull(currentPageIdx) ?: return
        saveCurrentPageAsync {
            Toast.makeText(this, "Exporting PNG...", Toast.LENGTH_SHORT).show()
            ioExecutor.execute {
                try {
                    val shapes = repository.loadPageShapes(page.id)
                    val images = repository.listPageImages(page.id)
                    val file = NoteExporter.exportPagePng(
                        context = this,
                        notebookTitle = nb.title,
                        pageIndex = currentPageIdx,
                        template = page.template,
                        pdfPath = nb.pdfPath,
                        pdfPageIndex = page.pdfPageIndex,
                        images = images,
                        shapes = shapes,
                        widthPx = penManager.canvasWidth,
                        heightPx = penManager.getLogicalPageHeight(penManager.canvasHeight),
                    )
                    mainHandler.post { shareExportedFile(file, "image/png") }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        Toast.makeText(this, "PNG export failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun shareExportedFile(file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share ${file.name}"))
    }

    private fun syncAllUiState() {
        syncPageHeaderUi()
        syncOpenTabsBadge()
        syncToolButtons()
        syncPalmButton()
        syncZoomPill(penManager.viewportState)
        syncPenProximityUi()
    }

    private fun syncPageHeaderUi() {
        val total = pages.size.coerceAtLeast(1)
        val current = (currentPageIdx + 1).coerceIn(1, total)
        val star = if (pages.getOrNull(currentPageIdx)?.isBookmarked == true) "★" else ""
        binding.txtPageIndicator.text = if (isContinuousNotebook) "$current/$total∞$star" else "$current/$total$star"
        notebook?.let { nb ->
            binding.txtVerticalNotebookTitle.title = nb.title
            OpenNotebooksManager.openOrUpdate(nb, currentPageIdx, total)
        }
        if (binding.splitBottomPane.visibility == View.VISIBLE) {
            syncBottomSplitHeaderUi()
        }
        refreshSideRailOnEink(binding.btnPageIndicatorContainer)
    }

    private fun syncJumpBackPill() {
        pageJumpHistory.onPageCountChanged(pages.size)
        val nextLabel = pageJumpHistory.formatPillLabel(currentPageIdx)
        if (nextLabel == lastJumpBackPillLabel) return
        lastJumpBackPillLabel = nextLabel
        if (nextLabel != null) {
            binding.btnJumpBack.visibility = View.VISIBLE
            binding.btnJumpBack.text = nextLabel
        } else {
            binding.btnJumpBack.visibility = View.GONE
        }
        if (!viewportGestureActive && !lassoMode) {
            binding.surfaceViewRoot.post {
                val excludes = collectOverlayExcludeViews()
                runOnPenThread { pm -> pm.setExcludeRectViews(excludes) }
            }
        }
        refreshStatusClusterOnEink()
    }

    private fun syncZoomPill(vp: ViewportState) {
        val nextLabel = when {
            vp.scale > 1.02f -> "${(vp.scale * 100f).roundToInt()}%"
            vp.offsetY < -8f -> "Top"
            else -> null
        }
        if (nextLabel == lastZoomPillLabel) return
        lastZoomPillLabel = nextLabel
        if (nextLabel != null) {
            binding.btnZoomReset.visibility = View.VISIBLE
            binding.btnZoomReset.text = nextLabel
        } else {
            binding.btnZoomReset.visibility = View.GONE
        }
        if (!viewportGestureActive && !lassoMode) {
            binding.surfaceViewRoot.post {
                val excludes = collectOverlayExcludeViews()
                runOnPenThread { pm -> pm.setExcludeRectViews(excludes) }
            }
        }
        refreshStatusClusterOnEink()
    }

    private fun syncPalmButton() {
        binding.btnPalmLock.setBackgroundResource(
            if (palmLockEnabled) R.drawable.bg_island_active else android.R.color.transparent,
        )
        binding.iconPalmLock.setImageResource(
            if (palmLockEnabled) R.drawable.ic_palm_on else R.drawable.ic_palm_off,
        )
        binding.iconPalmLock.setColorFilter(
            ContextCompat.getColor(this, if (palmLockEnabled) R.color.white else R.color.black),
        )
        refreshSideRailOnEink(binding.btnPalmLock)
    }

    private fun updateUndoRedoButtonsIfChanged(canUndo: Boolean, canRedo: Boolean) {
        if (lastCanUndo == canUndo && lastCanRedo == canRedo) return
        lastCanUndo = canUndo
        lastCanRedo = canRedo
        val black = ContextCompat.getColor(this, R.color.black)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        binding.btnUndo.isEnabled = canUndo
        binding.btnUndo.setColorFilter(if (canUndo) black else muted)
        binding.btnRedo.isEnabled = canRedo
        binding.btnRedo.setColorFilter(if (canRedo) black else muted)
        refreshSideRailOnEink(binding.btnUndo)
        refreshSideRailOnEink(binding.btnRedo)
    }

    private fun syncToolButtons(invalidateEink: Boolean = true) {
        val erasing = penBundle.isErasing
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val padV = (3 * resources.displayMetrics.density).toInt()

        for (slot in toolbarConfig.penSlots) {
            val viewBinding = penSlotViews[slot.id] ?: continue
            val selected = !lassoMode && !erasing && activePenSlotId == slot.id
            viewBinding.slotRoot.setBackgroundResource(
                if (selected) R.drawable.bg_island_active else android.R.color.transparent,
            )
            // Preserve vertical padding after setBackgroundResource so vertical rail slot height never jumps
            viewBinding.slotRoot.setPadding(0, padV, 0, padV)
            viewBinding.slotIcon.setColorFilter(if (selected) white else black)
            viewBinding.slotWidth.setTextColor(if (selected) white else black)
            val barColor = when (slot.color) {
                ToolbarConfig.COLOR_BLACK -> if (selected) white else black
                android.graphics.Color.WHITE -> if (selected) 0xFFCCCCCC.toInt() else 0xFF999999.toInt()
                else -> slot.color
            }
            viewBinding.slotColorBar.setBackgroundColor(barColor)
        }

        styleTopTool(binding.toolEraser, binding.iconEraser, !lassoMode && !studyTapeMode && erasing)
        styleTopTool(binding.toolLasso, binding.iconLasso, lassoMode)
        styleTopTool(binding.toolStudyTape, binding.iconStudyTape, studyTapeMode)
        if (invalidateEink) {
            refreshSideRailOnEink(binding.sideRail)
        }
    }

    /**
     * Refreshes ONLY a targeted Side Rail view (left edge) without touching the far-right
     * topStatusCluster, preventing ViewRootImpl from merging dirty rects into a 100% full-screen update.
     */
    private fun refreshSideRailOnEink(target: View = binding.sideRail) {
        if (target.visibility != View.VISIBLE || target.width <= 0 || target.height <= 0) return
        runCatching { EpdController.invalidate(target, UpdateMode.DU) }
    }

    private fun refreshStatusClusterOnEink() {
        val cluster = binding.topStatusCluster
        if (cluster.visibility != View.VISIBLE || cluster.width <= 0 || cluster.height <= 0) return
        runCatching { EpdController.invalidate(cluster, UpdateMode.DU) }
    }

    private fun refreshTopBarOnEink() {
        refreshSideRailOnEink(binding.sideRail)
    }

    private fun showQuickTopBarBadge(label: String) {
        mainHandler.removeCallbacks(hideShapeBadgeRunnable)
        binding.txtShapeSnappedBadge.text = label
        binding.txtShapeSnappedBadge.visibility = View.VISIBLE
        refreshStatusClusterOnEink()
        mainHandler.postDelayed(hideShapeBadgeRunnable, 1000L)
    }

    private fun styleTopTool(container: FrameLayout, icon: ImageView, selected: Boolean) {
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        container.setBackgroundResource(
            if (selected) R.drawable.bg_island_active else android.R.color.transparent,
        )
        icon.setColorFilter(if (selected) white else black)
    }

    // ---- Official OnyxPenDemo Raw Drawing, Partial Refresh, Live Auto-Shape & Hardware Lasso Plumbing ----

    private fun getRawInputCallback(): RawInputCallback {
        if (drawEraseHandler == null) {
            drawEraseHandler = DrawEraseInputHandler(
                penBundle,
                penManager,
                this,
                object : DrawEraseInputHandler.ShapeCommitCallback {
                    override fun onCommitShape(touchPointList: TouchPointList, heldForAutoShape: Boolean) {
                        if (floatButtonActivated || demoFloatMenuActivated || dialogOverlayShowing || lassoMode || studyTapeMode || viewportGestureActive) {
                            return
                        }
                        addShape(touchPointList, heldForAutoShape)
                    }

                    override fun onTryLiveAutoShape(liveSnapshot: TouchPointList): Boolean {
                        if (floatButtonActivated || demoFloatMenuActivated || dialogOverlayShowing || lassoMode || studyTapeMode || viewportGestureActive) {
                            return false
                        }
                        return trySnapShapeLiveWhileHolding(liveSnapshot)
                    }

                    override fun onLiveAutoShapeMove(screenPoint: com.onyx.android.sdk.data.note.TouchPoint) {
                        val pagePt = penManager.screenToPanePagePoint(screenPoint, liveShapeAdjustTopPane) ?: return
                        mainHandler.post {
                            if (binding.interactiveShapeOverlay.isActive) {
                                binding.interactiveShapeOverlay.updateLiveTip(pagePt.x, pagePt.y)
                            }
                        }
                    }

                    override fun onFinishLiveAutoShape() {
                        finishLiveAutoShapeAdjustment()
                    }

                    override fun onLassoLoopCompleted(touchPointList: TouchPointList) {
                        onHardwareLassoLoopCompleted(touchPointList)
                    }
                },
                null,
            ).also { handler ->
                handler.setPenContactListener { touching ->
                    mainHandler.post {
                        sideButtonDetector.onPenTouchingGlass(touching)
                        mainHandler.removeCallbacks(penAwayFallbackRunnable)
                        if (touching) {
                            updatePenProximity(PenProximityState.DOWN)
                        } else {
                            updatePenProximity(PenProximityState.NEAR)
                            mainHandler.postDelayed(penAwayFallbackRunnable, 160L)
                        }
                    }
                }
            }
        }
        return drawEraseHandler!!
    }

    private fun buildActiveGridSnapSpec(
        topPane: Boolean,
        ignoreGridTogglePref: Boolean = false,
    ): AutoShapeRecognizer.GridSnapSpec? {
        if (!ignoreGridTogglePref && !penBundle.isEnableSnapToGrid) return null
        val activePage = if (topPane) {
            splitPages.getOrNull(splitPageIdx)
        } else {
            pages.getOrNull(currentPageIdx)
        }
        if (activePage == null || activePage.isPdfPage) return null
        val pageW = penManager.canvasWidth.takeIf { it > 0 } ?: surfaceView.width
        val pageH = if (!topPane && isContinuousNotebook) {
            penManager.continuousA4PageHeight
        } else {
            penManager.getLogicalPageHeight(penManager.canvasHeight).takeIf { it > 0 } ?: surfaceView.height
        }
        val repeatH = if (!topPane && isContinuousNotebook) pageH.toFloat() else 0f
        return AutoShapeRecognizer.buildGridSnapSpec(pageW, pageH, activePage.template, repeatH)
    }

    private fun trySnapShapeLiveWhileHolding(liveSnapshot: TouchPointList): Boolean {
        if (!penBundle.isEnableAutoShape) return false
        val topPane = penManager.isActiveInputOnTopPane
        val pagePoints = penManager.screenToPanePagePoints(liveSnapshot, topPane)
        val gridSpec = buildActiveGridSnapSpec(topPane)
        val spec = AutoShapeRecognizer.recognizeInteractive(pagePoints, gridSpec) ?: return false
        liveShapeAdjustTopPane = topPane
        liveShapeRoughBounds = ShapeUtils.getBoundingRect(pagePoints)
        val vp = penManager.getViewportState(topPane)
        val paneTopY = penManager.getPaneTopY(topPane).toFloat()
        val isMarker = penBundle.currentShapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
        val displayColor = com.notesalternative.app.pen.data.StrokeColor.toEinkDisplayColor(
            penBundle.currentStrokeColor,
            isMarker,
        )
        val physicalDpi = applicationContext.resources.displayMetrics.densityDpi.toFloat()
        val strokePx = (penBundle.currentStrokeWidth * physicalDpi / 25.4f) * vp.scale
        runOnPenThread { pm ->
            pm.clearRawOverlayForLiveShape()
        }
        mainHandler.post {
            runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
            binding.interactiveShapeOverlay.beginLiveShape(
                initialState = spec,
                currentViewport = vp,
                paneTopY = paneTopY,
                strokeColor = displayColor,
                strokeWidthPx = strokePx,
                dashed = com.notesalternative.app.pen.data.ShapeTexture.isDashed(penBundle.currentTexture),
                gridSnap = gridSpec,
            )
        }
        return true
    }

    private fun finishLiveAutoShapeAdjustment() {
        mainHandler.post {
            val finalSpec = binding.interactiveShapeOverlay.peekActiveState()
            if (finalSpec == null) {
                binding.interactiveShapeOverlay.cancelAndHide()
                runCatching { EpdController.clearTransientUpdate(false) }
                runOnPenThread { pm ->
                    pm.renderToScreenWithMode(UpdateMode.REGAL)
                    pm.setRawDrawingRenderEnabled(true)
                }
                return@post
            }
            val finalPoints = AutoShapeRecognizer.buildTouchPoints(finalSpec)
            val finalShape = ShapeUtils.createShape(penBundle, penBundle.currentShapeType, finalPoints)
            liveShapeRoughBounds = null
            val targetTopPane = liveShapeAdjustTopPane
            val shapeGen = ++pendingAutoShapeLassoGen

            if (studyTapeMode) {
                awaitingAutoShapeLasso = false
                penManager.createObservable()
                    .map { pm ->
                        pm.isActiveInputOnTopPane = targetTopPane
                        pm.commitSnappedShapeForLasso(finalShape)
                    }
                    .subscribe({
                        mainHandler.post {
                            runCatching { EpdController.clearTransientUpdate(false) }
                            binding.interactiveShapeOverlay.cancelAndHide()
                            runOnPenThread { pm -> pm.renderToScreenWithMode(UpdateMode.REGAL) }
                            runCatching { EpdController.invalidate(binding.surfaceViewRoot, UpdateMode.REGAL) }
                            armStudyTapeDash()
                        }
                    }, {
                        it.printStackTrace()
                        mainHandler.post {
                            binding.interactiveShapeOverlay.cancelAndHide()
                            runCatching { EpdController.clearTransientUpdate(false) }
                            resumeAfterToolSwitch()
                        }
                    })
                return@post
            }

            awaitingAutoShapeLasso = true
            penManager.createObservable()
                .map { pm ->
                    pm.isActiveInputOnTopPane = targetTopPane
                    pm.commitSnappedShapeForLasso(finalShape)
                }
                .subscribe({ shapesSnapshot ->
                    mainHandler.post {
                        enterLassoModeWithPreselectedShapeAtomic(
                            targetShape = finalShape,
                            shapesSnapshot = shapesSnapshot,
                            targetTopPane = targetTopPane,
                            expectedGen = shapeGen,
                            hideLiveShapeOverlay = true,
                        )
                    }
                }, {
                    it.printStackTrace()
                    mainHandler.post {
                        awaitingAutoShapeLasso = false
                        binding.interactiveShapeOverlay.cancelAndHide()
                        runCatching { EpdController.clearTransientUpdate(false) }
                        resumeAfterToolSwitch()
                    }
                })
        }
    }

    private fun addShape(touchPointList: TouchPointList, heldForAutoShape: Boolean) {
        val pagePoints = penManager.screenToPagePoints(touchPointList)
        val currentShapeType = penBundle.currentShapeType
        if (heldForAutoShape && penBundle.isEnableAutoShape) {
            val targetTopPane = penManager.isActiveInputOnTopPane
            val gridSpec = buildActiveGridSnapSpec(targetTopPane)
            val recognized = AutoShapeRecognizer.recognizeTouchPoints(pagePoints, gridSpec)
            if (recognized != null) {
                val snappedShape = ShapeUtils.createShape(penBundle, currentShapeType, recognized.second)
                val shapeGen = ++pendingAutoShapeLassoGen
                awaitingAutoShapeLasso = !studyTapeMode
                penManager.createObservable()
                    .map { pm ->
                        pm.isActiveInputOnTopPane = targetTopPane
                        pm.commitSnappedShapeForLasso(snappedShape)
                    }
                    .subscribe({ shapesSnapshot ->
                        mainHandler.post {
                            enterLassoModeWithPreselectedShapeAtomic(
                                targetShape = snappedShape,
                                shapesSnapshot = shapesSnapshot,
                                targetTopPane = targetTopPane,
                                expectedGen = shapeGen,
                                hideLiveShapeOverlay = false,
                            )
                        }
                    }, {
                        it.printStackTrace()
                        mainHandler.post {
                            awaitingAutoShapeLasso = false
                            resumeAfterToolSwitch()
                        }
                    })
                return
            }
        }
        val shape = ShapeUtils.createShape(penBundle, currentShapeType, pagePoints)
        if (!heldForAutoShape &&
            penBundle.isEnableScribbleToErase &&
            currentShapeType != ShapeFactory.SHAPE_MARKER_SCRIBBLE &&
            ScribbleToEraseDetector.isScribbleGesture(pagePoints)
        ) {
            penManager.createObservable()
                .map { pm -> pm.tryScribbleEraseOrCommitShape(pagePoints, shape) }
                .subscribe({ }, { it.printStackTrace() })
            return
        }
        val request = AddShapeRequest(penManager)
            .setShape(shape)
            .setPauseRawDraw(false)
            .setRenderToScreen(false)
        CommonPenAction(request).execute()
    }

    private fun applyCurrentPenStateToScreen() {
        hasFocus = hasWindowFocus()
        penManager.createObservable()
            .map { pm ->
                pm.setRawDrawingRenderEnabled(false)
                val posted = if (pm.ensureCanvasBitmapReady()) {
                    pm.renderToScreenVerified()
                } else {
                    false
                }
                pm.prepareCurrentPenStatePaused()
                posted
            }
            .subscribe({ posted ->
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    syncZoomPill(penManager.viewportState)
                    if (posted) {
                        pendingSurfaceRepost = false
                        surfaceRepostAttempts = 0
                        mainHandler.removeCallbacks(repostLoadedPageRunnable)
                        if (!lassoMode && isWindowClearForRawInput()) {
                            resumeAfterToolSwitch()
                        }
                    } else {
                        scheduleSurfaceRepostRetry()
                    }
                }
            }, { it.printStackTrace() })
    }

    private fun applyToolSwitch() {
        penManager.createObservable()
            .map { pm ->
                pm.applyToolSwitchWithRefresh()
                pm
            }
            .subscribe({ resumeAfterToolSwitch() }, { it.printStackTrace() })
    }

    private fun resumeAfterToolSwitch() {
        val resumeRender = !penBundle.isEraseTool ||
            EraserTrackHelper.useSfTrack(penBundle, penBundle.currentEraseType)
        resumeRawDrawingAllowEraseRender(resumeRender, true, PenEvent.DELAY_ENABLE_RAW_DRAWING_MILLS)
    }

    private fun pauseRawDrawing() {
        CommonPenAction(PauseRawDrawingRenderRequest(penManager)).execute()
        CommonPenAction(PauseRawInputRenderRequest(penManager)).execute()
    }

    private fun pauseRawDrawingRender() {
        CommonPenAction(PauseRawDrawingRenderRequest(penManager)).execute()
    }

    private fun isWindowClearForRawInput(): Boolean {
        return hasFocus &&
            !statusBarShowing &&
            !notificationPanelShowing &&
            !floatButtonActivated &&
            !demoFloatMenuActivated &&
            !dialogOverlayShowing &&
            activePopup?.isShowing != true &&
            !lassoMode &&
            !viewportGestureActive
    }

    private fun resumeRawDrawing(resumeRender: Boolean, resumeInput: Boolean, delayResumePenTime: Int) {
        val allowEraseRender = penBundle.isEraseTool &&
            EraserTrackHelper.useSfTrack(penBundle, penBundle.currentEraseType)
        val clear = isWindowClearForRawInput()
        val render = resumeRender && (!penBundle.isErasing || allowEraseRender) && clear
        val input = resumeInput && clear
        if (!render && !input) return
        resumeRawDrawingImpl(render, input, delayResumePenTime)
    }

    private fun resumeRawDrawingAllowEraseRender(
        resumeRender: Boolean,
        resumeInput: Boolean,
        delayResumePenTime: Int,
    ) {
        val clear = isWindowClearForRawInput()
        val render = resumeRender && clear
        val input = resumeInput && clear
        if (!render && !input) return
        resumeRawDrawingImpl(render, input, delayResumePenTime)
    }

    private fun resumeRawDrawingImpl(resumeRender: Boolean, resumeInput: Boolean, delayMs: Int) {
        val request = ResumeRawDrawingRequest(penManager)
            .setResumeRawDrawingRender(resumeRender)
            .setResumeRawInputReader(resumeInput)
            .setDelayResumePenTimeMs(delayMs)
        CommonPenAction(request).execute()
    }

    override fun resumePenAfterErase() {
        hasFocus = hasWindowFocus()
        if (lassoMode) return
        runOnPenThread { pm ->
            pm.applyCurrentPenState()
        }
    }

    override fun refreshScreen() {
        RefreshScreenAction().execute()
    }

    private fun runOnPenThread(action: (PenManager) -> Unit) {
        penManager.createObservable()
            .map { pm ->
                action(pm)
                pm
            }
            .subscribe({}, { it.printStackTrace() })
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onNotificationPanelChangeEvent(event: NotificationPanelChangeEvent) {
        notificationPanelShowing = event.show
        refreshScreen()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onStatusBarChangeEvent(event: StatusBarChangeEvent) {
        statusBarShowing = event.show
        refreshScreen()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onActivityFocusChangedEvent(event: ActivityFocusChangedEvent) {
        hasFocus = event.hasFocus
        if (!initialPageLoaded) {
            if (hasFocus) {
                requestAttachNoteView()
            }
            return
        }
        if (hasFocus && penManager.needsRawSessionRestart()) {
            requestAttachNoteView()
            return
        }
        if (!lassoMode) {
            refreshScreen()
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFloatButtonChangedEvent(event: FloatButtonChangedEvent) {
        floatButtonActivated = event.active
        refreshScreen()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFloatButtonMenuStateChangedEvent(event: FloatButtonMenuStateChangedEvent) {
        floatButtonActivated = event.active
        refreshScreen()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onDemoFloatMenuStateChangeEvent(event: DemoFloatMenuStateChangeEvent) {
        demoFloatMenuActivated = event.active
        refreshScreen()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onApplyFastModeEvent(event: ApplyFastModeEvent) {
        if (event.enable) {
            EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY)
        } else {
            EpdController.clearTransientUpdate(true)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPenEvent(event: PenEvent) {
        if (!event.isResumeDrawingRender && !event.isResumeRawInputReader) {
            pauseRawDrawingRender()
            return
        }
        resumeRawDrawing(event.isResumeDrawingRender, event.isResumeRawInputReader, event.delayResumePenTimeMs)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPopupWindowChangeEvent(event: PopupWindowChangeEvent) {
        if (event.show) {
            // Keep the notebook canvas in crisp Regal (never switch global display to FAST/A2!);
            // popup content itself uses view-scoped DU mode via BasePopup.applyDuModeRecursively().
            penManager.createObservable()
                .map { pm ->
                    pm.setRawDrawingRenderEnabled(false)
                    pm.setRawInputReaderEnable(false)
                    pm.renderToScreenWithMode(UpdateMode.HAND_WRITING_REPAINT_MODE)
                    pm
                }
                .subscribe({}, { it.printStackTrace() })
        } else {
            activePopup = null
            popupDismissGuardUntilMs = SystemClock.uptimeMillis() + 180L
            // SurfaceFlinger already cleans the uncovered region once on PopupWindow dispose;
            // avoid firing a redundant second full-canvas renderToScreen() on close.
            if (!lassoMode) {
                resumeRawDrawing(true, true, 160)
            } else if (activeLassoInputMode == LassoOverlayView.LassoInputMode.FREEHAND &&
                binding.lassoOverlay.visibility != View.VISIBLE
            ) {
                mainHandler.postDelayed({
                    if (!isFinishing && !isDestroyed && lassoMode && activePopup == null &&
                        activeLassoInputMode == LassoOverlayView.LassoInputMode.FREEHAND &&
                        binding.lassoOverlay.visibility != View.VISIBLE
                    ) {
                        armHardwareLassoDash()
                    }
                }, 160L)
            }
        }
    }

    private val surfaceView: SurfaceView
        get() = binding.surfaceView

    private val penBundle: PenBundle
        get() = PenBundle.getInstance()

    private val penManager: PenManager
        get() = penBundle.penManager

    private fun getRxManager(): RxManager {
        if (rxManager == null) {
            rxManager = RxManager.Builder.sharedSingleThreadManager()
        }
        return rxManager!!
    }

    companion object {
        private const val TAG = "NoteEditorActivity"
        private const val ONYX_ACTION_REQUIRE_FLOAT_BUTTON_STATUS = "onyx.action.REQUIRE_FLOAT_BUTTON_STATUS"
        private const val ARGS_STATUS = "args_status"
        private const val AUTO_SAVE_DELAY_MS = 900L
        private const val PAN_PREVIEW_INTERVAL_MS = 20L
        private const val SURFACE_REPOST_RETRY_MS = 120L
        private const val MAX_SURFACE_REPOST_ATTEMPTS = 6
        private const val PREFS_NAME = "inkcraft_onyx_prefs"
        private const val KEY_PEN_UP_REFRESH = "pen_up_refresh"
        private const val KEY_PEN_UP_DELAY_MS = "pen_up_delay_ms"
        private const val KEY_AUTO_SHAPE_ENABLED = "auto_shape_enabled"
        private const val KEY_AUTO_SHAPE_HOLD_MS = "auto_shape_hold_ms"
        private const val KEY_SNAP_TO_GRID = "snap_to_grid_enabled"
        private const val KEY_SCRIBBLE_TO_ERASE = "scribble_to_erase_enabled"
        private const val KEY_SHOW_PEN_PROXIMITY = "show_pen_proximity_indicator"
        private const val KEY_FULL_REFRESH_AFTER_MOTION = "full_refresh_after_motion"
        private const val KEY_SIDE_RAIL_ON_RIGHT = "side_rail_on_right"
        private const val KEY_SIDE_BUTTON_DOUBLE_CLICK = "side_button_double_click_action"
        private const val KEY_TOOLBAR_CONFIG = "toolbar_config"
        private const val KEY_ACTIVE_PEN_SLOT = "active_pen_slot"
        const val EXTRA_NOTEBOOK_ID = "extra_notebook_id"
        const val EXTRA_PAGE_INDEX = "extra_page_index"
    }
}
