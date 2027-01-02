package com.notesalternative.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.notesalternative.app.BuildConfig
import com.notesalternative.app.R
import com.notesalternative.app.data.AppUiPrefs
import com.notesalternative.app.data.AppUpdateManager
import com.notesalternative.app.data.BooxNoteImporter
import com.notesalternative.app.data.CustomTemplateStore
import com.notesalternative.app.data.GoogleDriveSyncManager
import com.notesalternative.app.data.LibraryBackupManager
import com.notesalternative.app.data.NoteExporter
import com.notesalternative.app.data.NoteRepository
import com.notesalternative.app.data.NotebookThumbnailCache
import com.notesalternative.app.data.StorageSettings
import com.notesalternative.app.model.PdfTitleCleaner
import com.notesalternative.app.model.SettingsTabNavigation
import com.notesalternative.app.model.StorageSettingsTab
import com.notesalternative.app.net.GoogleDriveAuthManager
import com.notesalternative.app.databinding.ActivityLibraryBinding
import com.notesalternative.app.databinding.DialogNewNotebookBinding
import com.notesalternative.app.databinding.DialogStorageSettingsBinding
import com.notesalternative.app.databinding.ItemFolderCardBinding
import com.notesalternative.app.databinding.ItemFolderCardCompactBinding
import com.notesalternative.app.databinding.ItemFolderRowBinding
import com.notesalternative.app.databinding.ItemNotebookCardBinding
import com.notesalternative.app.databinding.ItemNotebookCardCompactBinding
import com.notesalternative.app.databinding.ItemNotebookRowBinding
import com.notesalternative.app.model.A4RailGeometry
import com.notesalternative.app.model.BrowserChoiceSorter
import com.notesalternative.app.model.BulkNotebookPlanner
import com.notesalternative.app.model.FolderRecord
import com.notesalternative.app.model.FolderTreeHelper
import com.notesalternative.app.model.LibrarySortOrder
import com.notesalternative.app.model.LibrarySorter
import com.notesalternative.app.model.LibraryViewMode
import com.notesalternative.app.model.NotebookRecord
import com.notesalternative.app.model.NotebookScrollMode
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfExportQuality
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class LibraryActivity : AppCompatActivity() {

    private enum class LibraryFilter {
        ALL,
        NOTEBOOKS,
        PDFS,
        FOLDERS,
    }

    private enum class BooxImportPlacement {
        PRESERVE_BOOX_FOLDERS_FROM_ROOT,
        CURRENT_FOLDER,
    }

    private sealed class GridEntry {
        data class FolderEntry(val folder: FolderRecord) : GridEntry()
        data class NotebookEntry(val notebook: NotebookRecord) : GridEntry()
    }

    private lateinit var binding: ActivityLibraryBinding
    private lateinit var repository: NoteRepository

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var allFolders: List<FolderRecord> = emptyList()
    private var entries: List<GridEntry> = emptyList()
    private var syncedNotebookIds: Set<String> = emptySet()
    private var activeFolder: FolderRecord? = null
    private var activeFilter: LibraryFilter = LibraryFilter.ALL
    private var searchQuery: String = ""
    private var currentSortOrder: LibrarySortOrder = LibrarySortOrder.MODIFIED_DESC
    private var currentViewMode: LibraryViewMode = LibraryViewMode.LARGE_GRID
    private var activeQrSession: QrShareSheetHelper.ActiveQrSession? = null
    private var isBulkSelectMode: Boolean = false
    private val selectedFolderIds = LinkedHashSet<String>()
    private val selectedNotebookIds = LinkedHashSet<String>()

    private val gridAdapter = LibraryGridAdapter()
    private val dateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.US)
    private val backupDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val pdfPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val name = PdfTitleCleaner.cleanImportedPdfTitle(queryDisplayName(uri))
            importPdfUri(uri, name)
        }
    }

    private val booxNotePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            importMultipleBooxUris(uris)
        }
    }

    private val storagePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            scanDeviceBooxFolder()
        } else {
            Toast.makeText(
                this,
                "Storage permission needed to scan /sdcard/note — or pick a .note file directly",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val pickNotebookFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            StorageSettings.setNotebookFolderUri(this, uri)
            onNotebookFolderSelected()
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

    private val pickBackupFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            StorageSettings.setBackupFolderUri(this, uri)
            Toast.makeText(
                this,
                "Default backup folder: ${StorageSettings.getBackupFolderLabel(this)}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val exportZipBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri != null) {
            exportFullZipBackup(uri)
        }
    }

    private val restoreZipBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            confirmAndRestoreZipBackup(uri)
        }
    }

    private var onCustomTemplateImportedCallback: ((CustomTemplateStore.CustomTemplateRecord) -> Unit)? = null

    private val importCustomTemplateLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val cb = onCustomTemplateImportedCallback
        onCustomTemplateImportedCallback = null
        if (uri != null) {
            EditorialSheetHelper.showImportCustomTemplateDialog(
                activity = this,
                sourceUri = uri,
            ) { record ->
                cb?.invoke(record)
            }
        }
    }

    private fun launchImportCustomTemplate(onImported: (CustomTemplateStore.CustomTemplateRecord) -> Unit) {
        onCustomTemplateImportedCallback = onImported
        importCustomTemplateLauncher.launch(arrayOf("application/pdf", "image/*"))
    }

    private var pendingExportNotebook: NotebookRecord? = null
    private var pendingExportQuality: PdfExportQuality = PdfExportQuality.STANDARD
    private var availableUpdate: AppUpdateManager.ReleaseInfo? = null
    private var pendingDownloadedApk: File? = null
    private var appliedUiScale: AppUiPrefs.UiScale = AppUiPrefs.UiScale.LARGE
    private val updateExecutor = Executors.newSingleThreadExecutor()
    private var activeDriveDialogRefresh: (() -> Unit)? = null
    private var lastAutoDriveSyncMs: Long = 0L
    private val autoDriveSyncInFlight = AtomicBoolean(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppUiPrefs.wrapContextForUiScale(newBase))
    }

    private var pendingExportSelectedPages: Set<Int>? = null

    private val savePdfDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri: Uri? ->
        val nb = pendingExportNotebook
        val q = pendingExportQuality
        val selPages = pendingExportSelectedPages
        pendingExportNotebook = null
        pendingExportSelectedPages = null
        if (uri != null && nb != null) {
            exportNotebookPdfToCustomUri(nb, uri, q, selPages)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedUiScale = AppUiPrefs.getUiScale(this)
        currentSortOrder = AppUiPrefs.getLibrarySortOrder(this)
        currentViewMode = AppUiPrefs.getLibraryViewMode(this)

        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        FullscreenHelper.applySystemBarsVisible(this)

        repository = NoteRepository.getInstance(this)
        repository.purgeExpiredTrash()
        repository.ensureStarterNotebook()

        applyGridLayoutManager()
        binding.libraryGrid.adapter = gridAdapter

        binding.btnFolderBack.setOnClickListener { navigateUpOneFolder() }
        binding.txtCrumbRoot.setOnClickListener { openFolder(null) }
        binding.btnImportMenu.setOnClickListener { showImportOptionsDialog() }
        binding.btnNewFolder.setOnClickListener { showCreateFolderDialog() }
        binding.btnNewNotebook.setOnClickListener { showCreateNotebookDialog() }
        binding.btnDriveSyncNow.setOnClickListener {
            if (GoogleDriveAuthManager.isConnected(this)) {
                runGoogleDriveSyncNow(forceFull = false) { syncDriveQuickButton() }
            } else {
                showGoogleDriveSyncDialog()
            }
        }
        binding.btnDriveSyncNow.setOnLongClickListener {
            showGoogleDriveSyncDialog()
            true
        }
        binding.btnLibrarySettings.setOnClickListener { showStorageSettingsDialog() }
        syncDriveQuickButton()
        binding.btnEmptyCreate.setOnClickListener { showCreateNotebookDialog() }
        binding.btnSortOrder.setOnClickListener { showSortOrderDialog() }
        binding.btnViewMode.setOnClickListener { showViewModeDialog() }
        binding.btnBulkSelect.setOnClickListener { setBulkSelectMode(!isBulkSelectMode) }
        binding.btnOpenTrash.setOnClickListener { showTrashSheet() }

        binding.btnBulkSelectAll.setOnClickListener { toggleSelectAllVisibleItems() }
        binding.btnBulkDone.setOnClickListener { setBulkSelectMode(false) }
        binding.btnBulkMove.setOnClickListener { withBulkSelection { folders, notebooks -> showBulkMoveDialog(folders, notebooks) } }
        binding.btnBulkMerge.setOnClickListener { withBulkSelectionForMerge { showBulkMergeDialog(it) } }
        binding.btnBulkExportPdf.setOnClickListener { withBulkSelection { folders, notebooks -> showBulkExportPdfForSelection(folders, notebooks) } }
        binding.btnBulkMore.setOnClickListener { withBulkSelection { folders, notebooks -> showBulkMoreSheet(folders, notebooks) } }
        binding.btnBulkDelete.setOnClickListener { withBulkSelection { folders, notebooks -> showBulkDeleteDialog(folders, notebooks) } }

        binding.btnUpdateNow.setOnClickListener {
            availableUpdate?.let { showUpdateAvailableDialog(it) }
        }
        binding.btnDismissUpdate.setOnClickListener {
            binding.updateBanner.visibility = View.GONE
        }

        binding.tabAll.setOnClickListener { selectFilter(LibraryFilter.ALL) }
        binding.tabNotebooks.setOnClickListener { selectFilter(LibraryFilter.NOTEBOOKS) }
        binding.tabPdfs.setOnClickListener { selectFilter(LibraryFilter.PDFS) }
        binding.tabFolders.setOnClickListener { selectFilter(LibraryFilter.FOLDERS) }

        binding.editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                binding.btnClearSearch.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                reloadData()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnClearSearch.setOnClickListener { binding.editSearch.setText("") }

        syncFilterTabsUi()
        syncOrderAndViewControlsUi()
        autoCheckGitHubUpdates()
        val hadIncomingExternalIntent =
            intent?.action == Intent.ACTION_VIEW || intent?.action == Intent.ACTION_SEND
        handleIncomingExternalIntent(intent)
        if (!hadIncomingExternalIntent && !AppUiPrefs.hasSeenBooxOptimizationGuide(this)) {
            binding.root.post {
                if (!isFinishing && !isDestroyed && !AppUiPrefs.hasSeenBooxOptimizationGuide(this)) {
                    showBooxOptimizationGuideDialog(isFirstLaunch = true)
                }
            }
        }
    }

    private fun showBooxOptimizationGuideDialog(isFirstLaunch: Boolean) {
        val guideDialog = EditorialSheetHelper.buildBooxOptimizationGuideDialog(
            activity = this,
            isFirstLaunch = isFirstLaunch,
            onDismissed = {
                if (isFirstLaunch) {
                    AppUiPrefs.setSeenBooxOptimizationGuide(this, true)
                }
            },
        )
        FullscreenHelper.showDialogImmersive(guideDialog)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingExternalIntent(intent)
    }

    private fun handleIncomingExternalIntent(incoming: Intent?) {
        if (incoming == null) return
        val action = incoming.action ?: return
        if (action == Intent.ACTION_VIEW && GoogleDriveAuthManager.isOAuthRedirectUri(incoming.data)) {
            val redirectUri = incoming.data ?: return
            incoming.action = null
            incoming.data = null
            handleGoogleDriveOAuthCallback(redirectUri)
            return
        }
        val uri: Uri? = when (action) {
            Intent.ACTION_VIEW -> incoming.data
            Intent.ACTION_SEND -> {
                val streamUri = if (Build.VERSION.SDK_INT >= 33) {
                    incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    incoming.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                streamUri ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            }
            else -> null
        }
        if (uri == null) return
        // Consume once so recreating the Activity (e.g. UI scale change) does not re-open the sheet
        incoming.action = null
        val displayName = queryDisplayName(uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "PDF Document"
        val cleanTitle = PdfTitleCleaner.cleanImportedPdfTitle(displayName)
        binding.root.post {
            if (!isFinishing && !isDestroyed) {
                showIncomingPdfSaveSheet(uri, cleanTitle)
            }
        }
    }

    /**
     * Paper Editorial Save Sheet shown when opening a PDF from Moodle, browser, or file manager:
     * lets the user edit the notebook title, pick Paged vs Infinite Scroll A4, and select (or create)
     * any folder in Notes Alternative before importing and opening it.
     */
    private fun showIncomingPdfSaveSheet(pdfUri: Uri, defaultTitle: String) {
        val dp = resources.displayMetrics.density
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)

        var selectedFolderId: String? = activeFolder?.id
        var selectedScrollMode: NotebookScrollMode = NotebookScrollMode.PAGED
        var currentFolders: List<FolderRecord> = repository.listFolders()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Sticky Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        titleCol.addView(TextView(this).apply {
            text = "Import PDF"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        titleCol.addView(TextView(this).apply {
            text = "Choose where to save inside Notes Alternative"
            textSize = 12f
            setTextColor(muted)
        })
        header.addView(titleCol)

        val btnCancel = TextView(this).apply {
            text = "Cancel"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        }
        header.addView(btnCancel)
        root.addView(header)

        root.addView(View(this).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        // Scrollable Body
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }

        // 1. Title input
        body.addView(TextView(this).apply {
            text = "NOTEBOOK TITLE"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
        })
        val editTitle = EditText(this).apply {
            setText(defaultTitle)
            setSelection(defaultTitle.length)
            hint = "PDF Title"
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
        body.addView(editTitle)

        // 2. Page Flow Picker (Paged A4 vs Infinite Scroll A4)
        body.addView(TextView(this).apply {
            text = "PAGE FLOW"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        })
        val flowRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        val segPaged = TextView(this).apply {
            text = "Paged A4"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
        val segContinuous = TextView(this).apply {
            text = "Infinite Scroll A4"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f)
        }
        fun syncFlowUi() {
            EditorialSheetHelper.styleSegment(segPaged, selectedScrollMode == NotebookScrollMode.PAGED)
            EditorialSheetHelper.styleSegment(segContinuous, selectedScrollMode == NotebookScrollMode.CONTINUOUS)
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }
        segPaged.setOnClickListener { selectedScrollMode = NotebookScrollMode.PAGED; syncFlowUi() }
        segContinuous.setOnClickListener { selectedScrollMode = NotebookScrollMode.CONTINUOUS; syncFlowUi() }
        flowRow.addView(segPaged)
        flowRow.addView(segContinuous)
        body.addView(flowRow)

        // 3. Folder Picker (+ inline "+ New Folder")
        body.addView(TextView(this).apply {
            text = "SAVE TO FOLDER"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        })
        val folderListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        body.addView(folderListContainer)

        fun rebuildFolderRows() {
            folderListContainer.removeAllViews()
            fun addFolderRow(label: String, sub: String?, folderId: String?, isNewAction: Boolean = false) {
                val isSelected = !isNewAction && selectedFolderId == folderId
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(
                        if (isSelected) R.drawable.bg_island_active else R.drawable.bg_editorial_tile,
                    )
                    setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (folderListContainer.childCount > 0) topMargin = (7 * dp).toInt()
                    }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = label
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isSelected) white else black)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!sub.isNullOrBlank()) {
                    col.addView(TextView(this).apply {
                        text = sub
                        textSize = 11f
                        setTextColor(if (isSelected) 0xFFDDDDDD.toInt() else muted)
                    })
                }
                row.addView(col)
                if (isSelected) {
                    row.addView(TextView(this).apply {
                        text = "SELECTED"
                        textSize = 10f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(black)
                        setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                        setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
                    })
                }
                row.setOnClickListener {
                    if (isNewAction) {
                        EditorialSheetHelper.buildInputSheetDialog(
                            activity = this,
                            title = "New Folder",
                            subtitle = "Create a folder and save this PDF inside it",
                            hint = "Folder name (e.g. Signals & Systems)",
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                            confirmText = "Create",
                        ) { raw ->
                            val clean = raw.trim()
                            if (clean.isNotEmpty()) {
                                val created = repository.createFolder(clean)
                                currentFolders = repository.listFolders()
                                selectedFolderId = created.id
                                rebuildFolderRows()
                            }
                        }.show()
                    } else {
                        selectedFolderId = folderId
                        rebuildFolderRows()
                    }
                }
                folderListContainer.addView(row)
            }

            addFolderRow("Library (Root)", "Top-level main screen", null)
            for (entry in FolderTreeHelper.flattenTreeForPicker(currentFolders)) {
                addFolderRow(
                    FolderTreeHelper.formatIndentedLabel(entry),
                    "${entry.fullPath}  •  ${entry.folder.formatContentsSummary()}",
                    entry.folder.id,
                )
            }
            addFolderRow("+ Create New Folder...", "Add a new subject or course folder", null, isNewAction = true)
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }

        scroll.addView(body)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        root.addView(View(this).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        // Sticky Footer CTA
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val btnImport = TextView(this).apply {
            text = "Save & Open PDF"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (11 * dp).toInt(), (22 * dp).toInt(), (11 * dp).toInt())
        }
        footer.addView(btnImport)
        root.addView(footer)

        val dialog = EditorialSheetHelper.createSheetDialog(this, root, maxWidthDp = 540, widthFraction = 0.88f)
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnImport.setOnClickListener {
            val chosenTitle = editTitle.text?.toString()?.trim().orEmpty().ifEmpty { defaultTitle }
            dialog.dismiss()
            importPdfUri(pdfUri, chosenTitle, selectedFolderId, selectedScrollMode)
        }

        syncFlowUi()
        rebuildFolderRows()
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        if (appliedUiScale != AppUiPrefs.getUiScale(this)) {
            recreate()
            return
        }
        FullscreenHelper.applySystemBarsVisible(this)
        reloadData()
        syncDriveQuickButton()
        maybeTriggerWifiAutoDriveSync()
        val pendingApk = pendingDownloadedApk
        if (pendingApk != null && pendingApk.exists() && packageManager.canRequestPackageInstalls()) {
            pendingDownloadedApk = null
            AppUpdateManager.launchApkInstaller(this, pendingApk)
        }
    }

    override fun onStop() {
        super.onStop()
        activeQrSession?.close()
        activeQrSession = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) FullscreenHelper.applySystemBarsVisible(this)
    }

    override fun onDestroy() {
        GoogleDriveAuthManager.stopActiveLoopback()
        activeDriveDialogRefresh = null
        activeQrSession?.close()
        activeQrSession = null
        ioExecutor.shutdown()
        updateExecutor.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            isBulkSelectMode -> setBulkSelectMode(false)
            activeFolder != null -> navigateUpOneFolder()
            else -> super.onBackPressed()
        }
    }

    private fun applyGridLayoutManager() {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val spanCount = LibrarySorter.computeSpanCount(widthDp, currentViewMode)
        val existing = binding.libraryGrid.layoutManager as? GridLayoutManager
        if (existing == null || existing.spanCount != spanCount) {
            binding.libraryGrid.layoutManager = GridLayoutManager(this, spanCount)
        }
    }

    private fun syncOrderAndViewControlsUi() {
        binding.btnSortOrder.text = "Order: ${currentSortOrder.shortLabel} ▾"
        binding.btnViewMode.text = "View: ${currentViewMode.shortLabel} ▾"
        val trashed = repository.countTrashedItems()
        binding.btnOpenTrash.text = if (trashed > 0) "Trash ($trashed)" else "Trash"
        binding.btnOpenTrash.setBackgroundResource(
            if (trashed > 0) R.drawable.bg_editorial_pill_btn else R.drawable.bg_seg_normal,
        )
    }

    private fun syncDriveQuickButton() {
        val connected = GoogleDriveAuthManager.isConnected(this)
        if (!connected) {
            binding.btnDriveSyncNow.visibility = View.GONE
        } else {
            val pending = GoogleDriveSyncManager.getPendingSyncCount(this)
            binding.btnDriveSyncNow.visibility = View.VISIBLE
            binding.txtDriveSyncNowLabel.text = if (pending > 0) "Sync ($pending)" else "Sync"
        }
        refreshSyncedNotebookBadges(notifyIfChanged = true)
    }

    private fun refreshSyncedNotebookBadges(
        notebooksOverride: List<NotebookRecord>? = null,
        notifyIfChanged: Boolean = false,
    ) {
        val notebooks = notebooksOverride ?: entries.mapNotNull { (it as? GridEntry.NotebookEntry)?.notebook }
        val next = GoogleDriveSyncManager.getSyncedNotebookIds(this, notebooks) { folderId ->
            repository.getCleanFolderPathString(folderId)
        }
        if (next != syncedNotebookIds) {
            syncedNotebookIds = next
            if (notifyIfChanged) {
                gridAdapter.notifyDataSetChanged()
            }
        }
    }

    private fun showSortOrderDialog() {
        val actions = LibrarySortOrder.values().map { order ->
            EditorialSheetHelper.SheetAction(
                title = order.label,
                selected = order == currentSortOrder,
                badge = if (order == currentSortOrder) "ACTIVE" else null,
            ) {
                if (currentSortOrder != order) {
                    currentSortOrder = order
                    AppUiPrefs.setLibrarySortOrder(this, order)
                    syncOrderAndViewControlsUi()
                    reloadData()
                    runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
                }
            }
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Order Library",
            subtitle = "Choose how folders and notebooks are sorted",
            actions = actions,
            closeText = "Close",
        ).show()
    }

    private fun showViewModeDialog() {
        val actions = listOf(
            EditorialSheetHelper.SheetAction(
                title = LibraryViewMode.LARGE_GRID.label,
                subtitle = "Large notebook cover previews (3–4 per row)",
                selected = currentViewMode == LibraryViewMode.LARGE_GRID,
                badge = if (currentViewMode == LibraryViewMode.LARGE_GRID) "ACTIVE" else null,
            ) { applyViewMode(LibraryViewMode.LARGE_GRID) },
            EditorialSheetHelper.SheetAction(
                title = LibraryViewMode.COMPACT_GRID.label,
                subtitle = "Smaller cards to see more notebooks at once (4–6 per row)",
                selected = currentViewMode == LibraryViewMode.COMPACT_GRID,
                badge = if (currentViewMode == LibraryViewMode.COMPACT_GRID) "ACTIVE" else null,
            ) { applyViewMode(LibraryViewMode.COMPACT_GRID) },
            EditorialSheetHelper.SheetAction(
                title = LibraryViewMode.LIST.label,
                subtitle = "Clean horizontal rows with thumbnail, template & timestamp",
                selected = currentViewMode == LibraryViewMode.LIST,
                badge = if (currentViewMode == LibraryViewMode.LIST) "ACTIVE" else null,
            ) { applyViewMode(LibraryViewMode.LIST) },
        )
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Library Layout",
            subtitle = "Choose how notebooks and folders are displayed",
            actions = actions,
            closeText = "Close",
        ).show()
    }

    private fun applyViewMode(mode: LibraryViewMode) {
        if (currentViewMode == mode) return
        currentViewMode = mode
        AppUiPrefs.setLibraryViewMode(this, mode)
        applyGridLayoutManager()
        syncOrderAndViewControlsUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun selectFilter(filter: LibraryFilter) {
        if (activeFilter == filter) return
        activeFilter = filter
        syncFilterTabsUi()
        reloadData()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun syncFilterTabsUi() {
        val black = ContextCompat.getColor(this, R.color.black)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)

        fun styleTab(label: TextView, line: View, selected: Boolean) {
            label.setTextColor(if (selected) black else muted)
            label.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            line.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        }

        styleTab(binding.tabAllLabel, binding.tabAllLine, activeFilter == LibraryFilter.ALL)
        styleTab(binding.tabNotebooksLabel, binding.tabNotebooksLine, activeFilter == LibraryFilter.NOTEBOOKS)
        styleTab(binding.tabPdfsLabel, binding.tabPdfsLine, activeFilter == LibraryFilter.PDFS)
        styleTab(binding.tabFoldersLabel, binding.tabFoldersLine, activeFilter == LibraryFilter.FOLDERS)
    }

    private fun setStatusBanner(msg: String?) {
        if (msg.isNullOrBlank()) {
            if (binding.txtStatusBanner.visibility != View.GONE) {
                binding.txtStatusBanner.visibility = View.GONE
                runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
            }
        } else {
            val wasHidden = binding.txtStatusBanner.visibility != View.VISIBLE
            binding.txtStatusBanner.text = msg
            binding.txtStatusBanner.visibility = View.VISIBLE
            val target = if (wasHidden) binding.root else binding.txtStatusBanner
            runCatching { EpdController.invalidate(target, UpdateMode.DU) }
        }
    }

    private fun openFolder(folder: FolderRecord?) {
        if (isBulkSelectMode) {
            isBulkSelectMode = false
            selectedFolderIds.clear()
            selectedNotebookIds.clear()
        }
        activeFolder = folder
        reloadData()
    }

    private fun navigateUpOneFolder() {
        val current = activeFolder ?: return
        val parent = current.parentId?.let { pId -> allFolders.firstOrNull { it.id == pId } }
        openFolder(parent)
    }

    private fun renderBreadcrumbTrail(folder: FolderRecord, foldersById: Map<String, FolderRecord>) {
        val container = binding.breadcrumbContainer
        container.removeAllViews()
        val black = ContextCompat.getColor(this, R.color.black)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        val chain = FolderTreeHelper.buildFolderChain(folder.id, foldersById)

        fun addSegment(label: String, isLast: Boolean, onClick: (() -> Unit)?) {
            container.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isLast) black else muted)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (onClick != null) setOnClickListener { onClick() }
            })
        }

        fun addSep() {
            container.addView(TextView(this).apply {
                text = "  /  "
                textSize = 14f
                setTextColor(muted)
            })
        }

        addSegment("Library", isLast = false) { openFolder(null) }
        val visibleChain = if (chain.size > 3) {
            addSep()
            addSegment("…", isLast = false) { openFolder(chain[chain.size - 3]) }
            chain.takeLast(2)
        } else {
            chain
        }
        for ((idx, f) in visibleChain.withIndex()) {
            addSep()
            val isLast = idx == visibleChain.lastIndex
            addSegment(f.name, isLast = isLast, onClick = if (isLast) null else { { openFolder(f) } })
        }
    }

    private fun reloadData() {
        allFolders = LibrarySorter.sortFolders(repository.listFolders(), currentSortOrder)
        val foldersById = allFolders.associateBy { it.id }
        activeFolder = activeFolder?.let { cur -> foldersById[cur.id] }

        val folder = activeFolder
        val inFolder = folder != null
        binding.btnFolderBack.visibility = if (inFolder) View.VISIBLE else View.GONE
        binding.editorialTabsContainer.visibility = if (inFolder) View.GONE else View.VISIBLE
        binding.breadcrumbContainer.visibility = if (inFolder) View.VISIBLE else View.GONE
        binding.txtHeaderTitle.text = folder?.name ?: getString(R.string.app_name)
        if (folder != null) {
            renderBreadcrumbTrail(folder, foldersById)
        }

        val q = searchQuery.lowercase(Locale.US)
        val newEntries = mutableListOf<GridEntry>()

        val rawNotebooks = if (folder == null) {
            repository.listNotebooks(null)
        } else {
            repository.listNotebooks(folder.id)
        }
        val allNotebooks = LibrarySorter.sortNotebooks(rawNotebooks, currentSortOrder)
        refreshSyncedNotebookBadges(notebooksOverride = allNotebooks, notifyIfChanged = false)

        val deviceLabel = run {
            val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            if (model.contains("Go10", true) || model.contains("Go 10", true)) "Boox Go 10.3" else model
        }
        if (folder == null) {
            val nbCount = allNotebooks.size
            val nbWord = if (nbCount == 1) "1 notebook" else "$nbCount notebooks"
            val flCount = allFolders.size
            val flWord = if (flCount == 1) "1 folder" else "$flCount folders"
            binding.txtHeaderSubtitle.text = "$deviceLabel  •  $nbWord  •  $flWord"
        } else {
            val childFoldersCount = allFolders.count { it.parentId == folder.id }
            val parts = mutableListOf<String>()
            if (childFoldersCount > 0) {
                parts += if (childFoldersCount == 1) "1 subfolder" else "$childFoldersCount subfolders"
            }
            parts += if (allNotebooks.size == 1) "1 notebook" else "${allNotebooks.size} notebooks"
            binding.txtHeaderSubtitle.text = "Folder  •  ${parts.joinToString("  •  ")}"
        }

        if (folder == null) {
            val includeFolders = activeFilter == LibraryFilter.ALL || activeFilter == LibraryFilter.FOLDERS
            if (includeFolders) {
                val candidateFolders = if (q.isNotEmpty()) allFolders else allFolders.filter { it.parentId == null }
                for (f in candidateFolders) {
                    if (q.isEmpty() || f.name.lowercase(Locale.US).contains(q)) {
                        newEntries += GridEntry.FolderEntry(f)
                    }
                }
            }

            if (activeFilter != LibraryFilter.FOLDERS) {
                for (nb in allNotebooks) {
                    val matchesTab = when (activeFilter) {
                        LibraryFilter.ALL -> q.isNotEmpty() || nb.folderId == null
                        LibraryFilter.NOTEBOOKS -> !nb.isPdfNotebook
                        LibraryFilter.PDFS -> nb.isPdfNotebook
                        LibraryFilter.FOLDERS -> false
                    }
                    if (matchesTab && (q.isEmpty() || nb.title.lowercase(Locale.US).contains(q))) {
                        newEntries += GridEntry.NotebookEntry(nb)
                    }
                }
            }
        } else {
            // Inside any folder: show child subfolders first, then notebooks in this folder
            val childFolders = allFolders.filter { it.parentId == folder.id }
            for (sub in childFolders) {
                if (q.isEmpty() || sub.name.lowercase(Locale.US).contains(q)) {
                    newEntries += GridEntry.FolderEntry(sub)
                }
            }
            for (nb in allNotebooks) {
                if (q.isEmpty() || nb.title.lowercase(Locale.US).contains(q)) {
                    newEntries += GridEntry.NotebookEntry(nb)
                }
            }
        }

        entries = newEntries
        if (isBulkSelectMode) {
            val visibleFolderIds = entries.mapNotNull { (it as? GridEntry.FolderEntry)?.folder?.id }.toSet()
            val visibleNbIds = entries.mapNotNull { (it as? GridEntry.NotebookEntry)?.notebook?.id }.toSet()
            selectedFolderIds.retainAll(visibleFolderIds)
            selectedNotebookIds.retainAll(visibleNbIds)
        }
        gridAdapter.notifyDataSetChanged()
        syncOrderAndViewControlsUi()
        syncBulkSelectionUi()
        binding.txtLibraryCount.text = if (entries.size == 1) "1 item" else "${entries.size} items"

        val empty = entries.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.emptyHint.text = when {
            q.isNotEmpty() -> "No matching items"
            activeFilter == LibraryFilter.PDFS && folder == null -> "No PDF notebooks yet"
            activeFilter == LibraryFilter.FOLDERS && folder == null -> "No folders yet"
            else -> "No notebooks here yet"
        }
        binding.emptySubhint.text = when {
            q.isNotEmpty() -> "Try a different search term."
            activeFilter == LibraryFilter.PDFS && folder == null -> "Tap Import to open a PDF and write directly on it."
            activeFilter == LibraryFilter.FOLDERS && folder == null -> "Tap Folder to organize your notes."
            else -> "Create a fresh notebook or import a PDF to begin."
        }
        binding.btnEmptyCreate.visibility =
            if (q.isNotEmpty() || (folder == null && activeFilter == LibraryFilter.FOLDERS)) View.GONE else View.VISIBLE
    }

    private fun openNotebook(notebook: NotebookRecord) {
        val intent = Intent(this, NoteEditorActivity::class.java)
            .putExtra(NoteEditorActivity.EXTRA_NOTEBOOK_ID, notebook.id)
        startActivity(intent)
    }

    // ---- 30-Day Trash / Recently Deleted Sheet ----

    private fun showTrashSheet() {
        repository.purgeExpiredTrash()
        val trashedFolders = repository.listTrashedFolders()
        val trashedNotebooks = repository.listTrashedNotebooks()
        val total = trashedFolders.size + trashedNotebooks.size

        if (total == 0) {
            EditorialSheetHelper.buildConfirmSheetDialog(
                activity = this,
                title = "Trash is Empty",
                message = "Deleted notebooks and folders are kept safely in Trash for ${NoteRepository.TRASH_RETENTION_DAYS} days before automatic permanent removal.",
                confirmText = "OK",
                cancelText = "Close",
            ) {}.show()
            return
        }

        val now = System.currentTimeMillis()
        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()

        for (f in trashedFolders) {
            val daysLeft = computeDaysLeftInTrash(f.deletedAt, now)
            actions += EditorialSheetHelper.SheetAction(
                title = "Folder: ${f.name}",
                subtitle = "${f.notebookCount} note(s)  •  ${daysLeft}d left — tap to restore or delete",
                badge = "FOLDER",
            ) { showTrashedFolderActions(f) }
        }
        for (nb in trashedNotebooks) {
            val daysLeft = computeDaysLeftInTrash(nb.deletedAt, now)
            val kind = if (nb.isPdfNotebook) "PDF" else CustomTemplateStore.getDisplayLabel(this, nb.defaultTemplate, nb.defaultCustomTemplateId)
            actions += EditorialSheetHelper.SheetAction(
                title = nb.title,
                subtitle = "$kind  •  ${nb.pageCount}p  •  ${daysLeft}d left",
                badge = "RESTORE",
            ) { showTrashedNotebookActions(nb) }
        }

        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Trash ($total)",
            subtitle = "Items are automatically removed after ${NoteRepository.TRASH_RETENTION_DAYS} days",
            actions = actions,
            closeText = "Close",
            footerPrimaryText = "Empty Trash",
            onFooterPrimary = {
                EditorialSheetHelper.buildConfirmSheetDialog(
                    activity = this,
                    title = "Empty Trash",
                    message = "Permanently delete all $total item(s) in Trash? This cannot be undone.",
                    confirmText = "Empty Trash",
                ) {
                    val count = repository.emptyTrash()
                    reloadData()
                    Toast.makeText(this, "Permanently removed $count item(s)", Toast.LENGTH_SHORT).show()
                }.show()
            },
        ).show()
    }

    private fun showTrashedNotebookActions(nb: NotebookRecord) {
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = nb.title,
            subtitle = "Deleted notebook (${nb.pageCount} pages)",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Restore to Library",
                    subtitle = "Brings back all pages, strokes, and images",
                    badge = "RESTORE",
                ) {
                    repository.restoreNotebook(nb.id)
                    reloadData()
                    Toast.makeText(this, "Restored \"${nb.title}\"", Toast.LENGTH_SHORT).show()
                },
                EditorialSheetHelper.SheetAction(
                    title = "Delete Forever",
                    subtitle = "Permanently removes notebook and frees storage",
                    destructive = true,
                ) {
                    repository.permanentlyDeleteNotebook(nb.id)
                    NotebookThumbnailCache.invalidateNotebook(this, nb.id)
                    reloadData()
                    Toast.makeText(this, "Permanently deleted \"${nb.title}\"", Toast.LENGTH_SHORT).show()
                },
            ),
            closeText = "Back",
        ).show()
    }

    private fun showTrashedFolderActions(folder: FolderRecord) {
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Folder: ${folder.name}",
            subtitle = "Includes ${folder.notebookCount} notebook(s)",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Restore Folder & Notes",
                    subtitle = "Restores this folder and all notebooks inside it",
                    badge = "RESTORE",
                ) {
                    repository.restoreFolder(folder.id)
                    reloadData()
                    Toast.makeText(this, "Restored folder \"${folder.name}\"", Toast.LENGTH_SHORT).show()
                },
                EditorialSheetHelper.SheetAction(
                    title = "Delete Forever",
                    subtitle = "Permanently deletes this folder and its trashed notes",
                    destructive = true,
                ) {
                    repository.permanentlyDeleteFolder(folder.id)
                    reloadData()
                    Toast.makeText(this, "Permanently deleted \"${folder.name}\"", Toast.LENGTH_SHORT).show()
                },
            ),
            closeText = "Back",
        ).show()
    }

    private fun computeDaysLeftInTrash(deletedAt: Long, nowMs: Long): Int {
        val elapsed = (nowMs - deletedAt).coerceAtLeast(0L)
        val remainingMs = (NoteRepository.TRASH_RETENTION_MS - elapsed).coerceAtLeast(0L)
        return ((remainingMs + 86_399_999L) / 86_400_000L).toInt().coerceIn(1, NoteRepository.TRASH_RETENTION_DAYS)
    }

    // ---- Combined Import Menu (PDF + Boox Notes) ----

    private fun showImportOptionsDialog() {
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Import",
            subtitle = "Open external PDFs or migrate existing Boox notes",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Import PDF Document",
                    subtitle = "Open any PDF file and annotate directly on every page",
                ) { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                EditorialSheetHelper.SheetAction(
                    title = "Import Boox Notes (.note)",
                    subtitle = "Scan device /note backups or pick a .note archive",
                ) { showImportBooxNotesDialog() },
            ),
            closeText = "Cancel",
        ).show()
    }

    // ---- PDF Import ----

    private fun importPdfUri(
        uri: Uri,
        title: String,
        targetFolderId: String? = activeFolder?.id,
        scrollMode: NotebookScrollMode = NotebookScrollMode.PAGED,
    ) {
        setStatusBanner("Importing PDF \"$title\"...")
        ioExecutor.execute {
            try {
                val nb = repository.importPdfNotebook(uri, null, title, targetFolderId, scrollMode)
                mainHandler.post {
                    setStatusBanner(null)
                    // LibraryActivity.onResume() reloads covers when returning from the editor,
                    // avoiding thumbnail PdfRenderer lock contention during initial PDF open.
                    openNotebook(nb)
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "PDF import failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ---- Boox Notes Import (.note archives & /sdcard/note scanner) ----

    private fun showImportBooxNotesDialog() {
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Import Existing Boox Notes",
            subtitle = "Bring editable strokes from Boox Notes into Notes Alternative",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Scan Device Boox Folder",
                    subtitle = "Searches /note & /note/backup/local automatically",
                ) { requestScanDeviceBooxFolder() },
                EditorialSheetHelper.SheetAction(
                    title = "Pick Boox .note or PDF File(s)",
                    subtitle = "Select one Local Backup .note or multiple exported files at once",
                ) { booxNotePickerLauncher.launch(arrayOf("*/*")) },
                EditorialSheetHelper.SheetAction(
                    title = "How to Export from Boox Notes App",
                    subtitle = "Step-by-step instructions",
                ) {
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Importing from Boox Notes",
                        message = "Android isolates Boox Notes' private database, so to import your existing Boox notebooks as editable notes:\n\n" +
                            "1. In Boox Notes, open Menu → Backup & Restore → Local Backup (creates a .note archive in /note/backup/local/ containing ALL your notes).\n" +
                            "2. Or open any notebook in Boox Notes → Share/Export → Export as .note (or PDF).\n" +
                            "3. Return here and tap \"Scan Device Boox Folder\" or \"Pick Boox .note File\".",
                        confirmText = "Got it",
                        cancelText = "Close",
                    ) {}.show()
                },
            ),
            closeText = "Cancel",
        ).show()
    }

    private fun requestScanDeviceBooxFolder() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED
        ) {
            scanDeviceBooxFolder()
        } else {
            storagePermLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun scanDeviceBooxFolder() {
        setStatusBanner("Scanning device for Boox .note backups & exports...")
        ioExecutor.execute {
            val found = BooxNoteImporter.scanDeviceBooxFiles()
            mainHandler.post {
                setStatusBanner(null)
                if (found.isEmpty()) {
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "No Boox .note Files Found",
                        message = "No .note files or Boox PDFs were found in /note or /note/backup/local.\n\n" +
                            "Tip: Open Boox Notes → Options → Backup & Restore → Local Backup, then scan again or pick the file manually.",
                        confirmText = "Pick File Manually",
                        cancelText = "Close",
                    ) {
                        booxNotePickerLauncher.launch(arrayOf("*/*"))
                    }.show()
                } else {
                    val actions = found.map { item ->
                        EditorialSheetHelper.SheetAction(
                            title = item.displayLabel,
                            badge = if (item.isNoteArchive) ".NOTE" else "PDF",
                        ) {
                            if (item.isNoteArchive) {
                                promptBooxImportPlacement(item.file.name) { placement ->
                                    importBooxNoteFile(item.file, placement)
                                }
                            } else {
                                importPdfFile(item.file)
                            }
                        }
                    }
                    EditorialSheetHelper.buildActionSheetDialog(
                        activity = this,
                        title = "Found ${found.size} Boox File(s)",
                        subtitle = "Tap any file to import into your library",
                        actions = actions,
                        closeText = "Cancel",
                    ).show()
                }
            }
        }
    }

    private fun importPdfFile(file: File) {
        setStatusBanner("Importing \"${file.name}\"...")
        ioExecutor.execute {
            try {
                val cleanName = PdfTitleCleaner.cleanImportedPdfTitle(file.name)
                val nb = repository.importPdfNotebook(null, file, cleanName, activeFolder?.id)
                mainHandler.post {
                    setStatusBanner(null)
                    openNotebook(nb)
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Import failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun computeTargetA4CanvasSizePx(): Pair<Int, Int> {
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = applicationContext.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
        val portraitW = minOf(rawW, rawH)
        val portraitH = maxOf(rawW, rawH)
        val metrics = A4RailGeometry.computeMetrics(portraitW, portraitH)
        return metrics.pageWidthPx to metrics.pageHeightPx
    }

    private fun promptBooxImportPlacement(
        sourceDescription: String,
        onChosen: (BooxImportPlacement) -> Unit,
    ) {
        val currentFolder = activeFolder
        val currentLabel = if (currentFolder != null) {
            repository.getFolderPathString(currentFolder.id, " / ") ?: currentFolder.name
        } else {
            "Library (Root)"
        }
        val currentSubtitle = if (currentFolder != null) {
            "Places imported note(s) directly inside \"$currentLabel\""
        } else {
            "Places imported note(s) directly on the Library home screen without creating Boox folders"
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Where to Import Boox Note(s)?",
            subtitle = sourceDescription,
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Preserve Original Boox Folders (From Root)",
                    subtitle = "Recreates the full Boox nested folder tree starting from Library home screen",
                    badge = "TREE",
                ) { onChosen(BooxImportPlacement.PRESERVE_BOOX_FOLDERS_FROM_ROOT) },
                EditorialSheetHelper.SheetAction(
                    title = "Save in Current Folder",
                    subtitle = currentSubtitle,
                    badge = "HERE",
                ) { onChosen(BooxImportPlacement.CURRENT_FOLDER) },
            ),
            closeText = "Cancel",
        ).show()
    }

    private inner class StreamingBooxSink(
        private val placement: BooxImportPlacement,
        private val createdOut: MutableList<NotebookRecord>,
        private val fileProgressPrefix: String = "",
    ) : BooxNoteImporter.BooxImportSink {
        private var activeNotebookId: String? = null
        private var activeFolderId: String? = null
        private var pagesWritten: Int = 0
        private var lastUiUpdateMs: Long = 0L

        override fun onNotebookStart(header: BooxNoteImporter.BooxNotebookHeader) {
            val folderId = resolveImportedBooxFolderId(header.folderPath, placement)
            activeFolderId = folderId
            pagesWritten = 0
            activeNotebookId = repository.beginStreamingBooxNotebook(
                title = header.title,
                folderId = folderId,
                defaultTemplate = header.defaultTemplate,
            )
            lastUiUpdateMs = 0L
            val prefix = if (fileProgressPrefix.isNotEmpty()) "$fileProgressPrefix  •  " else ""
            mainHandler.post {
                setStatusBanner("${prefix}Importing \"${header.title}\" (${header.totalPages} pages)...")
            }
        }

        override fun onPageParsed(pageIndex: Int, totalPages: Int, page: BooxNoteImporter.ParsedBooxPage) {
            val nbId = activeNotebookId ?: return
            repository.appendStreamingBooxPage(nbId, pageIndex, page)
            pagesWritten++
            val now = System.currentTimeMillis()
            if (pageIndex == 0 || pageIndex == totalPages - 1 || now - lastUiUpdateMs >= 200L) {
                lastUiUpdateMs = now
                val pct = ((pageIndex + 1) * 100 / totalPages.coerceAtLeast(1)).coerceIn(0, 100)
                val prefix = if (fileProgressPrefix.isNotEmpty()) "$fileProgressPrefix  •  " else ""
                mainHandler.post {
                    setStatusBanner("${prefix}Importing page ${pageIndex + 1} / $totalPages  ($pct%)...")
                }
            }
        }

        override fun onNotebookComplete(header: BooxNoteImporter.BooxNotebookHeader) {
            val nbId = activeNotebookId ?: return
            createdOut += repository.finishStreamingBooxNotebook(
                notebookId = nbId,
                folderId = activeFolderId,
                title = header.title,
                defaultTemplate = header.defaultTemplate,
                pageCount = pagesWritten,
            )
            activeNotebookId = null
        }

        fun abortIfIncomplete() {
            activeNotebookId?.let { repository.abortStreamingBooxNotebook(it) }
            activeNotebookId = null
        }
    }

    private fun importBooxNoteFile(file: File, placement: BooxImportPlacement) {
        val (targetW, targetH) = computeTargetA4CanvasSizePx()
        setStatusBanner("Opening Boox archive \"${file.name}\"...")
        ioExecutor.execute {
            val created = mutableListOf<NotebookRecord>()
            val sink = StreamingBooxSink(placement = placement, createdOut = created)
            try {
                BooxNoteImporter.streamFromFile(
                    file = file,
                    fallbackTitle = file.nameWithoutExtension,
                    targetWidthPx = targetW,
                    targetHeightPx = targetH,
                    sink = sink,
                )
                finishBooxImportOnMain(created, file.name)
            } catch (t: Throwable) {
                sink.abortIfIncomplete()
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Could not parse .note file: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun importMultipleBooxUris(uris: List<Uri>) {
        if (uris.size == 1) {
            val uri = uris.first()
            val name = queryDisplayName(uri) ?: "Boox Note"
            if (name.lowercase(Locale.US).endsWith(".pdf")) {
                importPdfUri(uri, PdfTitleCleaner.cleanImportedPdfTitle(name))
            } else {
                val cleanTitle = name.removeSuffix(".note").removeSuffix(".zip")
                promptBooxImportPlacement(name) { placement ->
                    importBooxNoteUri(uri, cleanTitle, placement)
                }
            }
            return
        }
        val hasAnyNoteArchive = uris.any { uri ->
            val n = queryDisplayName(uri)?.lowercase(Locale.US).orEmpty()
            !n.endsWith(".pdf")
        }
        if (hasAnyNoteArchive) {
            promptBooxImportPlacement("${uris.size} selected Boox file(s)") { placement ->
                executeImportMultipleBooxUris(uris, placement)
            }
        } else {
            executeImportMultipleBooxUris(uris, BooxImportPlacement.CURRENT_FOLDER)
        }
    }

    private fun executeImportMultipleBooxUris(
        uris: List<Uri>,
        placement: BooxImportPlacement,
    ) {
        val (targetW, targetH) = computeTargetA4CanvasSizePx()
        setStatusBanner("Importing ${uris.size} Boox file(s)...")
        ioExecutor.execute {
            var importedCount = 0
            var failedCount = 0
            val defaultBatchFolderId = activeFolder?.id
            for ((index, uri) in uris.withIndex()) {
                val name = queryDisplayName(uri) ?: "Boox Note ${index + 1}"
                val stepPrefix = "File ${index + 1}/${uris.size}"
                mainHandler.post {
                    setStatusBanner("$stepPrefix  •  Preparing \"$name\"...")
                }
                var activeSink: StreamingBooxSink? = null
                try {
                    if (name.lowercase(Locale.US).endsWith(".pdf")) {
                        repository.importPdfNotebook(uri, null, PdfTitleCleaner.cleanImportedPdfTitle(name), defaultBatchFolderId)
                        importedCount++
                    } else {
                        val batchCreated = mutableListOf<NotebookRecord>()
                        val sink = StreamingBooxSink(
                            placement = placement,
                            createdOut = batchCreated,
                            fileProgressPrefix = stepPrefix,
                        )
                        activeSink = sink
                        BooxNoteImporter.streamFromUri(
                            context = this,
                            uri = uri,
                            fallbackName = name.removeSuffix(".note").removeSuffix(".zip"),
                            targetWidthPx = targetW,
                            targetHeightPx = targetH,
                            sink = sink,
                        )
                        importedCount += batchCreated.size
                    }
                } catch (t: Throwable) {
                    activeSink?.abortIfIncomplete()
                    t.printStackTrace()
                    failedCount++
                }
            }
            mainHandler.post {
                setStatusBanner(null)
                reloadData()
                val msg = if (failedCount > 0) {
                    "Imported $importedCount notebook(s) ($failedCount skipped)"
                } else {
                    "Imported $importedCount Boox notebook(s)!"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun resolveImportedBooxFolderId(
        folderPath: List<String>,
        placement: BooxImportPlacement,
    ): String? {
        return when (placement) {
            BooxImportPlacement.CURRENT_FOLDER -> activeFolder?.id
            BooxImportPlacement.PRESERVE_BOOX_FOLDERS_FROM_ROOT -> {
                val cleanSegments = folderPath.map { it.trim() }.filter { it.isNotEmpty() }
                if (cleanSegments.isNotEmpty()) {
                    repository.findOrCreateFolderPath(cleanSegments, startParentId = null)?.id
                } else {
                    null
                }
            }
        }
    }

    private fun importBooxNoteUri(
        uri: Uri,
        fallbackName: String,
        placement: BooxImportPlacement,
    ) {
        val (targetW, targetH) = computeTargetA4CanvasSizePx()
        setStatusBanner("Preparing Boox archive \"$fallbackName\"...")
        ioExecutor.execute {
            val created = mutableListOf<NotebookRecord>()
            val sink = StreamingBooxSink(placement = placement, createdOut = created)
            try {
                BooxNoteImporter.streamFromUri(
                    context = this,
                    uri = uri,
                    fallbackName = fallbackName,
                    targetWidthPx = targetW,
                    targetHeightPx = targetH,
                    sink = sink,
                )
                finishBooxImportOnMain(created, fallbackName)
            } catch (t: Throwable) {
                sink.abortIfIncomplete()
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Could not parse .note file: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun finishBooxImportOnMain(
        createdList: List<NotebookRecord>,
        sourceLabel: String,
    ) {
        if (createdList.isEmpty()) {
            mainHandler.post {
                setStatusBanner(null)
                Toast.makeText(
                    this,
                    "No Boox notebooks found inside $sourceLabel. Try exporting as .note or PDF from Boox Notes.",
                    Toast.LENGTH_LONG,
                ).show()
            }
            return
        }
        mainHandler.post {
            setStatusBanner(null)
            if (createdList.size != 1) {
                reloadData()
            }
            val summary = if (createdList.size == 1) {
                val nb = createdList.first()
                val folderPathLabel = repository.getFolderPathString(nb.folderId, " / ")
                if (!folderPathLabel.isNullOrBlank()) {
                    "Imported \"${nb.title}\" (${nb.pageCount} pages) into \"$folderPathLabel\"!"
                } else {
                    "Imported \"${nb.title}\" (${nb.pageCount} pages)!"
                }
            } else {
                "Imported ${createdList.size} Boox notebooks!"
            }
            Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
            if (createdList.size == 1) {
                openNotebook(createdList.first())
            }
        }
    }

    // ---- Folders & Notebooks CRUD + Paper Editorial Sheets ----

    private fun showCreateFolderDialog(parentFolder: FolderRecord? = activeFolder) {
        val parentPath = parentFolder?.let { repository.getFolderPathString(it.id, " / ") ?: it.name }
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = if (parentFolder != null) "New Subfolder" else "New Folder",
            subtitle = if (parentPath != null) "Inside: $parentPath" else "Organize notebooks by course, subject, or project",
            hint = "Folder name",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
            confirmText = "Create",
        ) { raw ->
            val name = raw.trim()
            if (name.isNotEmpty()) {
                repository.createFolder(name, parentFolder?.id)
                reloadData()
            }
        }.show()
    }

    private fun showFolderMenu(folder: FolderRecord) {
        val contentsSummary = folder.formatContentsSummary()
        val fullPath = repository.getFolderPathString(folder.id, " / ") ?: folder.name
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = folder.name,
            subtitle = "$fullPath  •  $contentsSummary",
            actions = listOf(
                EditorialSheetHelper.SheetAction(title = "Open Folder") { openFolder(folder) },
                EditorialSheetHelper.SheetAction(
                    title = "New Subfolder",
                    subtitle = "Create a folder inside \"${folder.name}\"",
                ) { showCreateFolderDialog(folder) },
                EditorialSheetHelper.SheetAction(title = "Rename Folder") { showRenameFolderDialog(folder) },
                EditorialSheetHelper.SheetAction(
                    title = "Move Folder",
                    subtitle = "Place inside another folder or Library root",
                ) { showMoveFolderDialog(folder) },
                EditorialSheetHelper.SheetAction(
                    title = "Move to Trash",
                    subtitle = "Kept in Trash for ${NoteRepository.TRASH_RETENTION_DAYS} days",
                    destructive = true,
                ) {
                    val extra = if (folder.subfolderCount > 0) " (including nested subfolders)" else ""
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Move Folder to Trash",
                        message = "Move \"${folder.name}\" and all contents inside it$extra to Trash? You can restore them anytime within ${NoteRepository.TRASH_RETENTION_DAYS} days.",
                        confirmText = "Move to Trash",
                    ) {
                        val subtree = FolderTreeHelper.collectSubtreeFolderIds(folder.id, allFolders)
                        repository.deleteFolder(folder.id)
                        if (activeFolder?.id in subtree) {
                            activeFolder = folder.parentId?.let { pId -> allFolders.firstOrNull { it.id == pId } }
                        }
                        reloadData()
                        Toast.makeText(this, "Moved \"${folder.name}\" to Trash", Toast.LENGTH_SHORT).show()
                    }.show()
                },
            ),
            closeText = "Close",
        ).show()
    }

    private fun showMoveFolderDialog(folder: FolderRecord) {
        val excluded = FolderTreeHelper.collectSubtreeFolderIds(folder.id, allFolders)
        val flattened = FolderTreeHelper.flattenTreeForPicker(allFolders, excludedIds = excluded)
        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()
        actions += EditorialSheetHelper.SheetAction(
            title = "Library (Root)",
            subtitle = "Top-level main screen",
            selected = folder.parentId == null,
            badge = if (folder.parentId == null) "CURRENT" else null,
        ) {
            repository.moveFolderToParent(folder.id, null)
            reloadData()
            Toast.makeText(this, "Moved \"${folder.name}\" to Library root", Toast.LENGTH_SHORT).show()
        }
        for (entry in flattened) {
            val isCurrent = folder.parentId == entry.folder.id
            actions += EditorialSheetHelper.SheetAction(
                title = FolderTreeHelper.formatIndentedLabel(entry),
                subtitle = entry.fullPath,
                selected = isCurrent,
                badge = if (isCurrent) "CURRENT" else null,
            ) {
                repository.moveFolderToParent(folder.id, entry.folder.id)
                reloadData()
                Toast.makeText(this, "Moved \"${folder.name}\" into \"${entry.fullPath}\"", Toast.LENGTH_SHORT).show()
            }
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Move Folder \"${folder.name}\"",
            subtitle = "Choose new parent folder",
            actions = actions,
            closeText = "Cancel",
        ).show()
    }

    private fun showRenameFolderDialog(folder: FolderRecord) {
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "Rename Folder",
            initialText = folder.name,
            hint = "Folder name",
            confirmText = "Save",
        ) { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                repository.renameFolder(folder.id, trimmed)
                reloadData()
            }
        }.show()
    }

    private fun showCreateNotebookDialog() {
        var chosenTemplate = AppUiPrefs.getDefaultTemplate(this)
        var chosenCustomTemplateId = AppUiPrefs.getDefaultCustomTemplateId(this)
        var chosenScrollMode = NotebookScrollMode.PAGED
        val sheetBinding = DialogNewNotebookBinding.inflate(layoutInflater)
        val dialog = EditorialSheetHelper.createSheetDialog(this, sheetBinding.root, maxWidthDp = 560)

        fun syncFlowSegments() {
            EditorialSheetHelper.styleSegment(
                sheetBinding.segFlowPaged,
                chosenScrollMode == NotebookScrollMode.PAGED,
            )
            EditorialSheetHelper.styleSegment(
                sheetBinding.segFlowContinuous,
                chosenScrollMode == NotebookScrollMode.CONTINUOUS,
            )
        }
        sheetBinding.segFlowPaged.setOnClickListener {
            chosenScrollMode = NotebookScrollMode.PAGED
            syncFlowSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.segFlowContinuous.setOnClickListener {
            chosenScrollMode = NotebookScrollMode.CONTINUOUS
            syncFlowSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        syncFlowSegments()

        fun rebuildNewNbTemplates() {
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
                        rebuildNewNbTemplates()
                        EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                    }
                },
                onCustomLongPress = { rec ->
                    EditorialSheetHelper.showCustomTemplateCardMenu(this, rec, onChanged = {
                        if (chosenCustomTemplateId == rec.id && CustomTemplateStore.getTemplate(this, rec.id) == null) {
                            chosenCustomTemplateId = null
                        }
                        rebuildNewNbTemplates()
                        EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                    })
                },
            ) { tpl ->
                chosenTemplate = tpl
                chosenCustomTemplateId = null
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }
        }
        rebuildNewNbTemplates()

        sheetBinding.btnCancelNewNb.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnCreateNewNb.setOnClickListener {
            val title = sheetBinding.editNotebookTitle.text.toString().trim().ifEmpty { "Untitled Notebook" }
            val created = repository.createNotebook(
                title = title,
                folderId = activeFolder?.id,
                template = chosenTemplate,
                scrollMode = chosenScrollMode,
                customTemplateId = chosenCustomTemplateId,
            )
            dialog.dismiss()
            reloadData()
            openNotebook(created)
        }
        dialog.show()
    }

    private fun showNotebookMenu(notebook: NotebookRecord) {
        val kind = if (notebook.isPdfNotebook) "PDF" else CustomTemplateStore.getDisplayLabel(this, notebook.defaultTemplate, notebook.defaultCustomTemplateId)
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = notebook.title,
            subtitle = "$kind  •  ${notebook.pageCount} page(s)  •  ${notebook.scrollMode.label}",
            actions = listOf(
                EditorialSheetHelper.SheetAction(title = "Open Notebook") { openNotebook(notebook) },
                EditorialSheetHelper.SheetAction(
                    title = "Share PDF via QR Code",
                    subtitle = "100% private local Wi-Fi download to phone or laptop",
                    badge = "QR",
                ) { exportNotebookPdfViaQr(notebook) },
                EditorialSheetHelper.SheetAction(
                    title = "Export / Save PDF",
                    subtitle = "Save to device, default folder, or Quick Share",
                ) { exportNotebookPdfFromLibrary(notebook) },
                EditorialSheetHelper.SheetAction(title = "Rename Notebook") { showRenameNotebookDialog(notebook) },
                EditorialSheetHelper.SheetAction(title = "Move to Folder") { showMoveNotebookDialog(notebook) },
                EditorialSheetHelper.SheetAction(
                    title = "Move to Trash",
                    subtitle = "Recoverable for ${NoteRepository.TRASH_RETENTION_DAYS} days",
                    destructive = true,
                ) {
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Move Notebook to Trash",
                        message = "Move \"${notebook.title}\" to Trash? You can restore it anytime within ${NoteRepository.TRASH_RETENTION_DAYS} days.",
                        confirmText = "Move to Trash",
                    ) {
                        repository.deleteNotebook(notebook.id)
                        NotebookThumbnailCache.invalidateNotebook(this, notebook.id)
                        reloadData()
                        Toast.makeText(this, "Moved \"${notebook.title}\" to Trash", Toast.LENGTH_SHORT).show()
                    }.show()
                },
            ),
            closeText = "Close",
        ).show()
    }

    // ---- Paper Editorial Storage, Display, Full Backup (.zip) & Updates Sheet ----

    private fun showStorageSettingsDialog() {
        val sheetBinding = DialogStorageSettingsBinding.inflate(layoutInflater)
        sheetBinding.root.clipToOutline = true
        val dialog = EditorialSheetHelper.createSheetDialog(
            activity = this,
            contentView = sheetBinding.root,
            maxWidthDp = 660,
            widthFraction = 0.92f,
            fixedHeightDp = 520,
        )

        val refreshStorageScroll = EditorialSheetHelper.attachEinkScrollIndicator(
            scrollView = sheetBinding.storageSettingsScroll,
            scrollRail = sheetBinding.storageSettingsScrollRail,
            indicatorContainer = sheetBinding.storageSettingsScrollHintContainer,
            indicatorLabel = sheetBinding.txtStorageSettingsScrollHint,
            rootToInvalidate = sheetBinding.root,
        )

        fun selectStorageTab(tab: StorageSettingsTab, invalidateEink: Boolean = true) {
            val resolved = SettingsTabNavigation.resolveInitialStorageTab(tab, editorCompactMode = false)
            SettingsTabNavigation.lastLibraryStorageTab = resolved
            sheetBinding.panelStGeneral.visibility = if (resolved == StorageSettingsTab.GENERAL) View.VISIBLE else View.GONE
            sheetBinding.panelStFolders.visibility = if (resolved == StorageSettingsTab.FOLDERS) View.VISIBLE else View.GONE
            sheetBinding.panelStCloud.visibility = if (resolved == StorageSettingsTab.CLOUD) View.VISIBLE else View.GONE
            sheetBinding.panelStBackup.visibility = if (resolved == StorageSettingsTab.SYSTEM) View.VISIBLE else View.GONE

            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabStGeneral,
                sheetBinding.iconTabStGeneral,
                sheetBinding.labelTabStGeneral,
                resolved == StorageSettingsTab.GENERAL,
            )
            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabStFolders,
                sheetBinding.iconTabStFolders,
                sheetBinding.labelTabStFolders,
                resolved == StorageSettingsTab.FOLDERS,
            )
            EditorialSheetHelper.styleSidebarTab(
                sheetBinding.tabStCloud,
                sheetBinding.iconTabStCloud,
                sheetBinding.labelTabStCloud,
                resolved == StorageSettingsTab.CLOUD,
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

        sheetBinding.tabStGeneral.setOnClickListener { selectStorageTab(StorageSettingsTab.GENERAL) }
        sheetBinding.tabStFolders.setOnClickListener { selectStorageTab(StorageSettingsTab.FOLDERS) }
        sheetBinding.tabStCloud.setOnClickListener { selectStorageTab(StorageSettingsTab.CLOUD) }
        sheetBinding.tabStBackup.setOnClickListener { selectStorageTab(StorageSettingsTab.SYSTEM) }

        fun syncSheetState() {
            val hasCustomNb = StorageSettings.getNotebookFolderUri(this) != null
            val hasCustomPdf = StorageSettings.getPdfExportFolderUri(this) != null
            val hasCustomBackup = StorageSettings.getBackupFolderUri(this) != null
            val autoPdf = StorageSettings.isAutoExportPdfEnabled(this)
            val uploadZipToDrive = StorageSettings.isUploadZipBackupToDriveEnabled(this)

            val nbFolder = StorageSettings.getNotebookFolderDisplay(this)
            val pdfFolder = StorageSettings.getPdfExportFolderDisplay(this)
            val backupFolder = StorageSettings.getBackupFolderDisplay(this)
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
            sheetBinding.txtBackupFolderName.text = backupFolder.folderName
            sheetBinding.txtBackupFolderPath.text = backupFolder.fullPath
            EditorialSheetHelper.styleFolderModeBadge(
                sheetBinding.badgeBackupFolderMode,
                backupFolder.isCustom,
                backupFolder.badgeText,
            )
            sheetBinding.txtBackupFolderSummary.text = "Saves to: ${backupFolder.fullPath}"
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleAutoPdf, autoPdf)
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleUploadZipToDrive, uploadZipToDrive)
            sheetBinding.storageSyncActionsRow.visibility = if (hasCustomNb) View.VISIBLE else View.GONE
            sheetBinding.btnResetStorage.visibility = if (hasCustomNb || hasCustomPdf || hasCustomBackup) View.VISIBLE else View.GONE
            sheetBinding.sectionLibraryPrefs.visibility = View.VISIBLE
            sheetBinding.sectionLibraryBackup.visibility = View.VISIBLE
            val scale = AppUiPrefs.getUiScale(this)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segUiStandard, scale == AppUiPrefs.UiScale.COMPACT)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segUiLarge, scale == AppUiPrefs.UiScale.LARGE)
            EditorialSheetHelper.styleTrackSegment(sheetBinding.segUiXlarge, scale == AppUiPrefs.UiScale.XLARGE)
            sheetBinding.sectionAppUpdates.visibility = View.VISIBLE
            sheetBinding.txtAppVersionLabel.text = "APP UPDATES  •  v${BuildConfig.VERSION_NAME}"
            sheetBinding.txtGithubRepoLabel.text = AppUpdateManager.getConfiguredRepo(this)
            val autoSnapCount = LibraryBackupManager.listRotatingAutoBackups(this).size
            sheetBinding.btnAutoBackupSnapshots.text =
                "Auto Safety Snapshots ($autoSnapCount/${LibraryBackupManager.MAX_ROTATING_AUTO_BACKUP_SLOTS})"
            val driveSnap = GoogleDriveAuthManager.getSettingsSnapshot(this)
            val pendingSyncCount = GoogleDriveSyncManager.getPendingSyncCount(this)
            sheetBinding.txtUploadZipDriveSubtitle.text = if (driveSnap.isConnected) {
                "Uploads exported .zip to ${driveSnap.rootFolderName}/Backups/"
            } else {
                "Connect Google Drive in Cloud tab to upload on export"
            }
            sheetBinding.txtGdriveStatus.text = when {
                driveSnap.isConnected -> {
                    val who = driveSnap.connectedEmail ?: "Connected"
                    val pendingTag = if (pendingSyncCount > 0) " • $pendingSyncCount pending" else ""
                    if (!driveSnap.lastSyncSummary.isNullOrBlank()) {
                        "$who • ${driveSnap.lastSyncSummary}$pendingTag"
                    } else {
                        "Connected ($who)$pendingTag"
                    }
                }
                driveSnap.clientId.isNotBlank() -> "Client ID saved • Tap Connect to sign in"
                else -> "Mirror folder tree (.notesalt + Vector PDF)"
            }
            sheetBinding.btnOpenGdriveSync.text = when {
                driveSnap.isConnected -> "Manage"
                driveSnap.clientId.isNotBlank() -> "Connect"
                else -> "Set Up"
            }
            sheetBinding.btnOpenGdriveSync.setBackgroundResource(
                if (driveSnap.isConnected) R.drawable.bg_editorial_pill_btn else R.drawable.bg_island_active,
            )
            sheetBinding.btnOpenGdriveSync.setTextColor(
                ContextCompat.getColor(this, if (driveSnap.isConnected) R.color.black else R.color.white),
            )
            sheetBinding.cloudQuickActionsRow.visibility = if (driveSnap.isConnected) View.VISIBLE else View.GONE
            sheetBinding.btnCloudSyncNow.text = if (pendingSyncCount > 0) {
                "Sync to Drive Now ($pendingSyncCount)"
            } else {
                "Sync to Drive Now"
            }
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        fun rebuildDefaultTemplatePicker() {
            EditorialSheetHelper.populateTemplatePicker(
                inflater = layoutInflater,
                container = sheetBinding.defaultTemplateCardsContainer,
                initialSelection = AppUiPrefs.getDefaultTemplate(this),
                initialCustomTemplateId = AppUiPrefs.getDefaultCustomTemplateId(this),
                onCustomSelected = { rec ->
                    AppUiPrefs.setDefaultTemplate(this, PageTemplate.BLANK, rec.id)
                    Toast.makeText(this, "Default notebook template: ${rec.name}", Toast.LENGTH_SHORT).show()
                    EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                },
                onImportRequested = {
                    launchImportCustomTemplate { rec ->
                        AppUiPrefs.setDefaultTemplate(this, PageTemplate.BLANK, rec.id)
                        rebuildDefaultTemplatePicker()
                        EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                    }
                },
                onCustomLongPress = { rec ->
                    EditorialSheetHelper.showCustomTemplateCardMenu(this, rec, onChanged = {
                        rebuildDefaultTemplatePicker()
                        reloadData()
                        EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                    })
                },
            ) { chosen ->
                AppUiPrefs.setDefaultTemplate(this, chosen, null)
                Toast.makeText(this, "Default notebook template: ${chosen.label}", Toast.LENGTH_SHORT).show()
                EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
            }
        }
        rebuildDefaultTemplatePicker()

        sheetBinding.btnManageCustomTemplates.setOnClickListener {
            EditorialSheetHelper.showManageCustomTemplatesDialog(
                activity = this,
                onImportNew = {
                    launchImportCustomTemplate {
                        rebuildDefaultTemplatePicker()
                        EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                    }
                },
                onChanged = {
                    rebuildDefaultTemplatePicker()
                    reloadData()
                    EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
                },
            )
        }

        fun applyUiScale(next: AppUiPrefs.UiScale) {
            if (AppUiPrefs.getUiScale(this) == next) return
            AppUiPrefs.setUiScale(this, next)
            dialog.dismiss()
            recreate()
        }

        sheetBinding.segUiStandard.setOnClickListener { applyUiScale(AppUiPrefs.UiScale.COMPACT) }
        sheetBinding.segUiLarge.setOnClickListener { applyUiScale(AppUiPrefs.UiScale.LARGE) }
        sheetBinding.segUiXlarge.setOnClickListener { applyUiScale(AppUiPrefs.UiScale.XLARGE) }

        sheetBinding.btnStorageDone.setOnClickListener { dialog.dismiss() }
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
        val changeBackupFolder = View.OnClickListener {
            dialog.dismiss()
            pickBackupFolderLauncher.launch(StorageSettings.getBackupFolderUri(this))
        }
        sheetBinding.btnChangeBackupFolder.setOnClickListener(changeBackupFolder)
        sheetBinding.boxBackupFolderPath.setOnClickListener(changeBackupFolder)
        val toggleUploadZipToDrive = View.OnClickListener {
            val next = !StorageSettings.isUploadZipBackupToDriveEnabled(this)
            StorageSettings.setUploadZipBackupToDriveEnabled(this, next)
            syncSheetState()
        }
        sheetBinding.btnToggleUploadZipToDrive.setOnClickListener(toggleUploadZipToDrive)
        sheetBinding.rowUploadZipToDrive.setOnClickListener(toggleUploadZipToDrive)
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
            showStorageManagerDialog()
        }
        sheetBinding.btnOpenStorageManager.setOnClickListener(openStorageManager)
        sheetBinding.rowStorageManager.setOnClickListener(openStorageManager)
        val openGoogleDrive = View.OnClickListener {
            dialog.dismiss()
            showGoogleDriveSyncDialog()
        }
        sheetBinding.btnOpenGdriveSync.setOnClickListener(openGoogleDrive)
        sheetBinding.rowGoogleDriveSync.setOnClickListener(openGoogleDrive)
        sheetBinding.btnCloudOpenSettings.setOnClickListener(openGoogleDrive)
        sheetBinding.btnCloudSyncNow.setOnClickListener {
            runGoogleDriveSyncNow(forceFull = false) {
                syncSheetState()
                syncDriveQuickButton()
            }
        }
        sheetBinding.btnSyncNow.setOnClickListener {
            dialog.dismiss()
            syncAllNotebooksNow()
        }
        sheetBinding.btnRestoreNow.setOnClickListener {
            dialog.dismiss()
            restoreNotebooksFromFolderNow()
        }
        sheetBinding.btnResetStorage.setOnClickListener {
            StorageSettings.setNotebookFolderUri(this, null)
            StorageSettings.setPdfExportFolderUri(this, null)
            StorageSettings.setBackupFolderUri(this, null)
            StorageSettings.setAutoExportPdfEnabled(this, false)
            Toast.makeText(this, "Storage locations reset to App Default", Toast.LENGTH_SHORT).show()
            syncSheetState()
        }
        sheetBinding.btnEditGithubRepo.setOnClickListener {
            openGitHubRepositoryInBrowser()
        }
        sheetBinding.btnEditGithubRepo.setOnLongClickListener {
            showEditGitHubRepoDialog {
                syncSheetState()
            }
            true
        }
        val openBooxGuide = View.OnClickListener {
            dialog.dismiss()
            showBooxOptimizationGuideDialog(isFirstLaunch = false)
        }
        sheetBinding.btnOpenBooxGuide.setOnClickListener(openBooxGuide)
        sheetBinding.rowBooxOptimizationGuide.setOnClickListener(openBooxGuide)
        sheetBinding.btnCheckUpdates.setOnClickListener {
            dialog.dismiss()
            manualCheckGitHubUpdates()
        }
        sheetBinding.btnExportZipBackup.setOnClickListener {
            dialog.dismiss()
            val stamp = backupDateFormat.format(Date())
            exportFullZipBackupToDefaultAndDrive("NotesAlternative-Backup-$stamp.zip")
        }
        sheetBinding.btnRestoreZipBackup.setOnClickListener {
            dialog.dismiss()
            restoreZipBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }
        sheetBinding.btnAutoBackupSnapshots.setOnClickListener {
            dialog.dismiss()
            showAutoBackupSnapshotsDialog()
        }

        syncSheetState()
        selectStorageTab(SettingsTabNavigation.lastLibraryStorageTab, invalidateEink = false)
        FullscreenHelper.showDialogImmersive(dialog)
    }

    // ---- Google Drive Folder-Tree Cloud Sync Sheet ----

    private fun handleGoogleDriveOAuthCallback(redirectUri: Uri) {
        setStatusBanner("Completing Google Drive sign-in...")
        ioExecutor.execute {
            val result = runCatching {
                GoogleDriveAuthManager.completeSignInFromUri(applicationContext, redirectUri)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                setStatusBanner(null)
                result.onSuccess { email ->
                    Toast.makeText(this, "Connected to Google Drive ($email)", Toast.LENGTH_LONG).show()
                    syncDriveQuickButton()
                    val refresh = activeDriveDialogRefresh
                    if (refresh != null) {
                        refresh()
                    } else {
                        showGoogleDriveSyncDialog()
                    }
                }.onFailure { err ->
                    err.printStackTrace()
                    val errText = err.message ?: "Google Drive sign-in failed"
                    FullscreenHelper.showDialogImmersive(
                        EditorialSheetHelper.buildConfirmSheetDialog(
                            activity = this,
                            title = "Google Drive Sign-In Error",
                            message = errText,
                            confirmText = "OK",
                            cancelText = "Close",
                        ) { },
                    )
                }
            }
        }
    }

    private fun showGoogleDriveSyncDialog() {
        val dp = resources.displayMetrics.density
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.US)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Sticky Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((18 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt(), (12 * dp).toInt())
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        titleCol.addView(TextView(this).apply {
            text = "Google Drive Cloud Sync"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        titleCol.addView(TextView(this).apply {
            text = "Mirrors your exact folder tree (.notesalt + Vector PDF)"
            textSize = 11.5f
            setTextColor(muted)
        })
        val btnDone = TextView(this).apply {
            text = "Done"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((16 * dp).toInt(), (7 * dp).toInt(), (16 * dp).toInt(), (7 * dp).toInt())
        }
        header.addView(titleCol)
        header.addView(btnDone)
        root.addView(header)
        root.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#FFD4D4D4"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        // Scrollable Body
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt())
        }

        // 1. Connection & Tree Status Tile
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        val txtStatusBadge = TextView(this).apply {
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.06f
            setTextColor(muted)
        }
        val txtAccountLine = TextView(this).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (2 * dp).toInt() }
        }
        val txtFolderPreview = TextView(this).apply {
            textSize = 11f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (4 * dp).toInt() }
        }
        val txtLastSyncLine = TextView(this).apply {
            textSize = 11f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (3 * dp).toInt() }
        }
        val authBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }
        val btnSignInOrDisconnect = TextView(this).apply {
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                marginEnd = (8 * dp).toInt()
            }
        }
        val btnConfigureClient = TextView(this).apply {
            text = "Client ID"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f)
        }
        authBtnRow.addView(btnSignInOrDisconnect)
        authBtnRow.addView(btnConfigureClient)

        statusCard.addView(txtStatusBadge)
        statusCard.addView(txtAccountLine)
        statusCard.addView(txtFolderPreview)
        statusCard.addView(txtLastSyncLine)
        statusCard.addView(authBtnRow)
        body.addView(statusCard)

        // 2. Sync Options
        fun makeToggleRow(title: String, subtitle: String): Pair<LinearLayout, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (7 * dp).toInt() }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (8 * dp).toInt()
                }
            }
            col.addView(TextView(this).apply {
                text = title
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
            })
            col.addView(TextView(this).apply {
                text = subtitle
                textSize = 10.5f
                setTextColor(muted)
            })
            val pill = TextView(this).apply {
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams((52 * dp).toInt(), (28 * dp).toInt())
            }
            row.addView(col)
            row.addView(pill)
            return row to pill
        }

        val (rowNotesalt, pillNotesalt) = makeToggleRow(
            "Sync Editable Backups (.notesalt)",
            "Lossless strokes, PDFs, images, outlines & locks",
        )
        val (rowPdf, pillPdf) = makeToggleRow(
            "Also Upload Vector PDFs (.pdf)",
            "Searchable, crisp PDFs readable in Drive on phone/PC",
        )
        val (rowAutoWifi, pillAutoWifi) = makeToggleRow(
            "Auto-Sync on Wi-Fi",
            "Silently backs up changed notebooks when on Wi-Fi",
        )
        body.addView(rowNotesalt)
        body.addView(rowPdf)
        body.addView(rowAutoWifi)

        // 3. Backup & Restore Action Buttons (when connected)
        val syncActionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }
        val mainSyncRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val btnSyncNow = TextView(this).apply {
            text = "Sync All to Drive"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * dp).toInt()
            }
        }
        val btnRestoreDrive = TextView(this).apply {
            text = "Restore from Drive"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        mainSyncRow.addView(btnSyncNow)
        mainSyncRow.addView(btnRestoreDrive)

        val btnForceFullSync = TextView(this).apply {
            text = "Force Full Re-Upload (All Notebooks)"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            setBackgroundResource(R.drawable.bg_seg_normal)
            gravity = Gravity.CENTER
            setPadding((10 * dp).toInt(), (7 * dp).toInt(), (10 * dp).toInt(), (7 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        syncActionsContainer.addView(mainSyncRow)
        syncActionsContainer.addView(btnForceFullSync)
        body.addView(syncActionsContainer)

        // 4. Built-in 3-Minute Setup Guide (auto-expanded when no Client ID yet)
        var guideExpanded = GoogleDriveAuthManager.getClientId(this).isBlank()
        val guideCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * dp).toInt() }
        }
        val guideHeader = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        }
        val guideContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (7 * dp).toInt() }
        }
        fun openExternalUrl(url: String) {
            openUrlWithBrowserChooser(url, title = "Choose Browser")
        }

        val urlCloudConsole = "https://console.cloud.google.com/projectcreate"
        val urlDriveApi = "https://console.cloud.google.com/apis/library/drive.googleapis.com"
        val urlAuthOverview = "https://console.cloud.google.com/auth/overview"
        val urlAuthAudience = "https://console.cloud.google.com/auth/audience"
        val urlAuthClients = "https://console.cloud.google.com/auth/clients"

        val guideSpannable = SpannableStringBuilder()
        fun appendGuideLink(label: String, url: String) {
            val start = guideSpannable.length
            guideSpannable.append(label)
            val end = guideSpannable.length
            guideSpannable.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        openExternalUrl(url)
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.color = black
                        ds.isUnderlineText = true
                        ds.isFakeBoldText = true
                    }
                },
                start,
                end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        guideSpannable.append("1. Open ")
        appendGuideLink("console.cloud.google.com", urlCloudConsole)
        guideSpannable.append(" and create a free project.\n2. Open ")
        appendGuideLink("Google Drive API Library", urlDriveApi)
        guideSpannable.append(" and click Enable.\n3. Open ")
        appendGuideLink("Google Auth Platform", urlAuthOverview)
        guideSpannable.append(" > Get started > App info > Audience: External > Create.\n   Then open ")
        appendGuideLink("Audience", urlAuthAudience)
        guideSpannable.append(" > Test users > + Add users > add your Gmail & Save.\n4. Open ")
        appendGuideLink("OAuth Clients", urlAuthClients)
        guideSpannable.append(
            " > + Create client:\n" +
                "   • Android (Recommended, no secret): Package & SHA-1 below, open Advanced settings > check \"Enable custom URI scheme\".\n" +
                "   • Desktop app (Loopback): paste both Client ID & Client Secret.\n" +
                "5. Tap \"Set Up OAuth Client ID\" above, paste it, then tap \"Connect Google Drive\".\n" +
                "   (On Google's \"Google hasn't verified this app\" screen, tap Continue — this is normal for a personal project.)\n\n" +
                "Privacy: uses drive.file scope only (cannot read your other Drive files).",
        )

        guideContent.addView(TextView(this).apply {
            text = guideSpannable
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            textSize = 11f
            setTextColor(black)
            setLineSpacing(2.5f * dp, 1f)
        })

        // Direct 1-tap E-Ink link pills for each required Google Cloud / Auth Platform setup page
        fun makeLinkPill(label: String, url: String, marginEndDp: Int): TextView =
            TextView(this).apply {
                text = label
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                gravity = Gravity.CENTER
                setPadding((6 * dp).toInt(), (7 * dp).toInt(), (6 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (marginEndDp * dp).toInt()
                }
                setOnClickListener { openExternalUrl(url) }
            }

        val linkRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (9 * dp).toInt() }
        }
        linkRow1.addView(makeLinkPill("1. Cloud Console \u2197", urlCloudConsole, 6))
        linkRow1.addView(makeLinkPill("2. Enable Drive API \u2197", urlDriveApi, 0))
        guideContent.addView(linkRow1)

        val linkRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        linkRow2.addView(makeLinkPill("3a. Auth Setup \u2197", urlAuthOverview, 6))
        linkRow2.addView(makeLinkPill("3b. Test Users \u2197", urlAuthAudience, 6))
        linkRow2.addView(makeLinkPill("4. OAuth Clients \u2197", urlAuthClients, 0))
        guideContent.addView(linkRow2)
        guideContent.addView(TextView(this).apply {
            text = "Package: ${GoogleDriveAuthManager.APP_PACKAGE}\n" +
                "SHA-1: ${GoogleDriveAuthManager.APP_SIGNING_SHA1}\n" +
                "Redirect URI: ${GoogleDriveAuthManager.ANDROID_REDIRECT_URI}"
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (7 * dp).toInt() }
        })
        val copyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * dp).toInt() }
        }
        fun makeCopyPill(label: String, value: String, marginEndDp: Int): TextView =
            TextView(this).apply {
                text = label
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                gravity = Gravity.CENTER
                setPadding((8 * dp).toInt(), (7 * dp).toInt(), (8 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (marginEndDp * dp).toInt()
                }
                setOnClickListener { copyToClipboard(label, value) }
            }
        copyRow.addView(makeCopyPill("Copy Package", GoogleDriveAuthManager.APP_PACKAGE, 6))
        copyRow.addView(makeCopyPill("Copy SHA-1", GoogleDriveAuthManager.APP_SIGNING_SHA1, 6))
        copyRow.addView(makeCopyPill("Copy URI", GoogleDriveAuthManager.ANDROID_REDIRECT_URI, 0))
        guideContent.addView(copyRow)
        guideCard.addView(guideHeader)
        guideCard.addView(guideContent)
        body.addView(guideCard)

        val scrollView = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(body)
        }
        root.addView(
            EditorialSheetHelper.wrapScrollWithEinkRail(this, scrollView, root),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        val dialog = EditorialSheetHelper.createSheetDialog(this, root, maxWidthDp = 560)
        btnDone.setOnClickListener { dialog.dismiss() }

        fun refreshDriveUi() {
            val snap = GoogleDriveAuthManager.getSettingsSnapshot(this)
            txtStatusBadge.text = if (snap.isConnected) "CONNECTED • DRIVE.FILE SCOPE" else "GOOGLE DRIVE OAUTH"
            txtAccountLine.text = when {
                snap.isConnected -> snap.connectedEmail ?: "Google Drive Connected"
                snap.clientId.isNotBlank() -> "Ready to connect (Client ID saved)"
                else -> "OAuth Client ID not configured yet"
            }
            txtFolderPreview.text = "Tree: ${snap.rootFolderName}/Notebooks/<Folders>/ & /PDFs/<Folders>/"
            val pendingCount = GoogleDriveSyncManager.getPendingSyncCount(this)
            val pendingSuffix = if (pendingCount > 0) " • $pendingCount waiting for Wi-Fi" else ""
            txtLastSyncLine.text = if (snap.lastSyncAtMs > 0L) {
                val whenStr = dateFmt.format(Date(snap.lastSyncAtMs))
                "Last sync: $whenStr • ${snap.lastSyncSummary.orEmpty()}$pendingSuffix"
            } else {
                "No cloud sync run yet$pendingSuffix"
            }
            val authLp = btnSignInOrDisconnect.layoutParams as? LinearLayout.LayoutParams
            when {
                snap.isConnected -> {
                    btnSignInOrDisconnect.text = "Disconnect"
                    btnSignInOrDisconnect.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    btnSignInOrDisconnect.setTextColor(black)
                    authLp?.marginEnd = (8 * dp).toInt()
                    btnConfigureClient.text = "Edit Client ID"
                    btnConfigureClient.visibility = View.VISIBLE
                    syncActionsContainer.visibility = View.VISIBLE
                }
                snap.clientId.isBlank() -> {
                    btnSignInOrDisconnect.text = "Set Up OAuth Client ID"
                    btnSignInOrDisconnect.setBackgroundResource(R.drawable.bg_island_active)
                    btnSignInOrDisconnect.setTextColor(white)
                    authLp?.marginEnd = 0
                    btnConfigureClient.visibility = View.GONE
                    syncActionsContainer.visibility = View.GONE
                }
                else -> {
                    btnSignInOrDisconnect.text = "Connect Google Drive"
                    btnSignInOrDisconnect.setBackgroundResource(R.drawable.bg_island_active)
                    btnSignInOrDisconnect.setTextColor(white)
                    authLp?.marginEnd = (8 * dp).toInt()
                    btnConfigureClient.text = "Edit Client ID"
                    btnConfigureClient.visibility = View.VISIBLE
                    syncActionsContainer.visibility = View.GONE
                }
            }
            if (authLp != null) btnSignInOrDisconnect.layoutParams = authLp
            EditorialSheetHelper.styleTogglePill(pillNotesalt, snap.syncNotesaltEnabled)
            EditorialSheetHelper.styleTogglePill(pillPdf, snap.syncPdfEnabled)
            EditorialSheetHelper.styleTogglePill(pillAutoWifi, snap.autoSyncWifiEnabled)
            guideHeader.text = if (guideExpanded) {
                "▾  Setup Guide: Free Google OAuth Client ID (3 min)"
            } else {
                "▸  Setup Guide: Free Google OAuth Client ID (3 min)"
            }
            guideContent.visibility = if (guideExpanded) View.VISIBLE else View.GONE
            syncDriveQuickButton()
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }

        guideHeader.setOnClickListener {
            guideExpanded = !guideExpanded
            refreshDriveUi()
        }

        btnConfigureClient.setOnClickListener {
            showGoogleDriveCredentialsDialog {
                guideExpanded = false
                refreshDriveUi()
            }
        }

        btnSignInOrDisconnect.setOnClickListener {
            val snap = GoogleDriveAuthManager.getSettingsSnapshot(this)
            if (snap.isConnected) {
                FullscreenHelper.showDialogImmersive(
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Disconnect Google Drive?",
                        message = "Your local notebooks and files already uploaded to Google Drive will stay safe.",
                        confirmText = "Disconnect",
                        onConfirm = {
                            GoogleDriveAuthManager.disconnect(this)
                            GoogleDriveSyncManager.clearSyncCache(this)
                            Toast.makeText(this, "Disconnected from Google Drive", Toast.LENGTH_SHORT).show()
                            refreshDriveUi()
                        },
                    ),
                )
            } else if (snap.clientId.isBlank()) {
                showGoogleDriveCredentialsDialog {
                    guideExpanded = false
                    refreshDriveUi()
                }
            } else {
                runCatching {
                    val authUrl = if (snap.hasClientSecret) {
                        GoogleDriveAuthManager.beginLoopbackSignIn(applicationContext) { result ->
                            mainHandler.post {
                                if (isFinishing || isDestroyed) return@post
                                result.onSuccess { email ->
                                    Toast.makeText(this, "Connected to Google Drive ($email)", Toast.LENGTH_LONG).show()
                                    refreshDriveUi()
                                }.onFailure { err ->
                                    Toast.makeText(
                                        this,
                                        err.message ?: "Google sign-in failed",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        }
                    } else {
                        GoogleDriveAuthManager.beginAndroidSchemeSignIn(applicationContext)
                    }
                    openUrlWithBrowserChooser(authUrl, title = "Choose Browser for Google Sign-In")
                }.onFailure { err ->
                    Toast.makeText(this, err.message ?: "Could not open browser for Google sign-in", Toast.LENGTH_LONG).show()
                }
            }
        }

        val toggleNotesalt = View.OnClickListener {
            val snap = GoogleDriveAuthManager.getSettingsSnapshot(this)
            val next = !snap.syncNotesaltEnabled
            if (!next && !snap.syncPdfEnabled) {
                Toast.makeText(this, "Keep at least .notesalt or PDF sync enabled", Toast.LENGTH_SHORT).show()
            } else {
                GoogleDriveAuthManager.setSyncOptions(this, syncNotesalt = next)
                refreshDriveUi()
            }
        }
        pillNotesalt.setOnClickListener(toggleNotesalt)
        rowNotesalt.setOnClickListener(toggleNotesalt)

        val togglePdf = View.OnClickListener {
            val snap = GoogleDriveAuthManager.getSettingsSnapshot(this)
            val next = !snap.syncPdfEnabled
            if (!next && !snap.syncNotesaltEnabled) {
                Toast.makeText(this, "Keep at least .notesalt or PDF sync enabled", Toast.LENGTH_SHORT).show()
            } else {
                GoogleDriveAuthManager.setSyncOptions(this, syncPdf = next)
                refreshDriveUi()
            }
        }
        pillPdf.setOnClickListener(togglePdf)
        rowPdf.setOnClickListener(togglePdf)

        val toggleAutoWifi = View.OnClickListener {
            val snap = GoogleDriveAuthManager.getSettingsSnapshot(this)
            GoogleDriveAuthManager.setSyncOptions(this, autoSyncWifi = !snap.autoSyncWifiEnabled)
            refreshDriveUi()
        }
        pillAutoWifi.setOnClickListener(toggleAutoWifi)
        rowAutoWifi.setOnClickListener(toggleAutoWifi)

        btnSyncNow.setOnClickListener {
            runGoogleDriveSyncNow(forceFull = false) { refreshDriveUi() }
        }
        btnForceFullSync.setOnClickListener {
            runGoogleDriveSyncNow(forceFull = true) { refreshDriveUi() }
        }
        btnRestoreDrive.setOnClickListener {
            FullscreenHelper.showDialogImmersive(
                EditorialSheetHelper.buildConfirmSheetDialog(
                    activity = this,
                    title = "Restore from Google Drive?",
                    message = "Downloads missing or newer .notesalt backups from Google Drive and recreates their exact nested folders. Existing up-to-date local notebooks are preserved.",
                    confirmText = "Restore Now",
                    onConfirm = {
                        runGoogleDriveRestoreNow { refreshDriveUi() }
                    },
                ),
            )
        }

        activeDriveDialogRefresh = { refreshDriveUi() }
        dialog.setOnDismissListener {
            activeDriveDialogRefresh = null
        }

        refreshDriveUi()
        FullscreenHelper.showDialogImmersive(dialog)
    }

    private fun showGoogleDriveCredentialsDialog(onSaved: () -> Unit) {
        val dp = resources.displayMetrics.density
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        val snap = GoogleDriveAuthManager.getSettingsSnapshot(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        root.addView(TextView(this).apply {
            text = "Google OAuth Credentials"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        root.addView(TextView(this).apply {
            text = "Android Client ID needs no secret. Desktop Client ID needs Client Secret for localhost loopback."
            textSize = 11.5f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (3 * dp).toInt() }
        })

        fun makeField(label: String, initial: String, hintText: String): EditText {
            root.addView(TextView(this).apply {
                text = label
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.05f
                setTextColor(muted)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (11 * dp).toInt() }
            })
            val input = EditText(this).apply {
                setText(initial)
                hint = hintText
                textSize = 13f
                setTextColor(black)
                setHintTextColor(muted)
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((10 * dp).toInt(), (9 * dp).toInt(), (10 * dp).toInt(), (9 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (4 * dp).toInt() }
            }
            root.addView(input)
            return input
        }

        val edtClientId = makeField(
            "OAUTH CLIENT ID",
            snap.clientId,
            "1234567890-xxxx.apps.googleusercontent.com",
        )
        val edtClientSecret = makeField(
            "CLIENT SECRET (OPTIONAL — DESKTOP CLIENT ONLY)",
            GoogleDriveAuthManager.getClientSecret(this),
            "Leave blank for Android OAuth Client ID",
        )
        val edtRootFolder = makeField(
            "GOOGLE DRIVE ROOT FOLDER",
            snap.rootFolderName,
            "Notes Alternative",
        )

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }
        val btnCancel = TextView(this).apply {
            text = "Cancel"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * dp).toInt()
            }
        }
        val btnSave = TextView(this).apply {
            text = "Save Credentials"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnRow.addView(btnCancel)
        btnRow.addView(btnSave)
        root.addView(btnRow)

        val dlg = EditorialSheetHelper.createSheetDialog(this, root, maxWidthDp = 500)
        btnCancel.setOnClickListener { dlg.dismiss() }
        btnSave.setOnClickListener {
            val cid = edtClientId.text?.toString().orEmpty().trim()
            val sec = edtClientSecret.text?.toString().orEmpty().trim()
            val rootName = edtRootFolder.text?.toString().orEmpty().trim().ifEmpty { "Notes Alternative" }
            GoogleDriveAuthManager.saveClientCredentials(this, cid, sec)
            GoogleDriveAuthManager.setSyncOptions(this, rootFolderName = rootName)
            Toast.makeText(this, "Google Drive credentials saved", Toast.LENGTH_SHORT).show()
            dlg.dismiss()
            onSaved()
        }
        FullscreenHelper.showDialogImmersive(dlg)
    }

    private fun runGoogleDriveSyncNow(forceFull: Boolean, onDone: () -> Unit) {
        val totalCount = repository.listNotebooks(null).size.coerceAtLeast(1)
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = if (forceFull) "Full Upload to Google Drive" else "Syncing to Google Drive",
            subtitle = "Mirroring folder tree & changed notebooks",
            totalPages = totalCount,
            initialStatus = "Connecting to Google Drive...",
            itemUnit = "Notebook",
            cancelLabel = "Cancel Sync",
        )
        FullscreenHelper.showDialogImmersive(progress.dialog)
        ioExecutor.execute {
            try {
                val report = GoogleDriveSyncManager.syncAllNotebooks(
                    context = applicationContext,
                    repository = repository,
                    forceFullSync = forceFull,
                    isCancelled = { progress.isCancelled },
                    onProgress = { done, total, status ->
                        progress.updateProgress(done, total, status, force = done == total)
                    },
                )
                mainHandler.post {
                    progress.dismissSafely()
                    if (isFinishing || isDestroyed) return@post
                    val msg = buildString {
                        append("Drive sync: ${report.uploadedCount} uploaded")
                        if (report.skippedUnchangedCount > 0) append(", ${report.skippedUnchangedCount} up to date")
                        if (report.failedCount > 0) append(", ${report.failedCount} failed")
                        if (!report.lastError.isNullOrBlank() && report.failedCount > 0) {
                            append(" (${report.lastError})")
                        }
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    syncDriveQuickButton()
                    onDone()
                }
            } catch (_: NoteExporter.ExportCancelledException) {
                mainHandler.post {
                    progress.dismissSafely()
                    Toast.makeText(this, "Google Drive sync cancelled", Toast.LENGTH_SHORT).show()
                    onDone()
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    progress.dismissSafely()
                    Toast.makeText(this, t.message ?: "Google Drive sync failed", Toast.LENGTH_LONG).show()
                    onDone()
                }
            }
        }
    }

    private fun runGoogleDriveRestoreNow(onDone: () -> Unit) {
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = "Restoring from Google Drive",
            subtitle = "Scanning remote folder tree & .notesalt archives",
            totalPages = 1,
            initialStatus = "Scanning Google Drive folders...",
            itemUnit = "File",
            cancelLabel = "Cancel Restore",
        )
        FullscreenHelper.showDialogImmersive(progress.dialog)
        ioExecutor.execute {
            try {
                val report = GoogleDriveSyncManager.restoreFromDrive(
                    context = applicationContext,
                    repository = repository,
                    isCancelled = { progress.isCancelled },
                    onProgress = { done, total, status ->
                        progress.updateProgress(done, total, status, force = done == total)
                    },
                )
                mainHandler.post {
                    progress.dismissSafely()
                    if (isFinishing || isDestroyed) return@post
                    val msg = if (report.restoredCount == 0 && report.skippedUpToDateCount == 0 && !report.lastError.isNullOrBlank()) {
                        report.lastError
                    } else {
                        buildString {
                            append("Restored ${report.restoredCount} notebook(s)")
                            if (report.skippedUpToDateCount > 0) append(", ${report.skippedUpToDateCount} already up to date")
                            if (report.failedCount > 0) append(", ${report.failedCount} failed")
                        }
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    reloadData()
                    onDone()
                }
            } catch (_: NoteExporter.ExportCancelledException) {
                mainHandler.post {
                    progress.dismissSafely()
                    Toast.makeText(this, "Restore cancelled", Toast.LENGTH_SHORT).show()
                    onDone()
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    progress.dismissSafely()
                    Toast.makeText(this, t.message ?: "Restore failed", Toast.LENGTH_LONG).show()
                    onDone()
                }
            }
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "Copied: $text", Toast.LENGTH_SHORT).show()
    }

    private fun isConnectedToWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun maybeTriggerWifiAutoDriveSync() {
        val snap = GoogleDriveAuthManager.getSettingsSnapshot(this)
        if (!snap.isConnected || !snap.autoSyncWifiEnabled) return
        if (!isConnectedToWifi()) return
        val hasPending = GoogleDriveSyncManager.getPendingSyncCount(this) > 0
        val now = System.currentTimeMillis()
        if (!hasPending && now - lastAutoDriveSyncMs < 10 * 60 * 1000L) return
        if (!autoDriveSyncInFlight.compareAndSet(false, true)) return
        lastAutoDriveSyncMs = now
        ioExecutor.execute {
            try {
                GoogleDriveSyncManager.syncAllNotebooks(
                    context = applicationContext,
                    repository = repository,
                    forceFullSync = false,
                )
            } catch (_: Throwable) {
                // Silent background sync — user can always inspect/retry manually in Sync sheet
            } finally {
                autoDriveSyncInFlight.set(false)
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) syncDriveQuickButton()
                }
            }
        }
    }

    private fun showAutoBackupSnapshotsDialog() {
        val snapshots = LibraryBackupManager.listRotatingAutoBackups(this)
        if (snapshots.isEmpty()) {
            EditorialSheetHelper.buildConfirmSheetDialog(
                activity = this,
                title = "Auto Safety Snapshots (0/${LibraryBackupManager.MAX_ROTATING_AUTO_BACKUP_SLOTS})",
                message = "Automatic rolling local backups are created quietly in the background whenever you edit notes (keeping the 3 most recent recovery snapshots).\n\nCreate your first snapshot now?",
                confirmText = "Create Snapshot",
            ) {
                setStatusBanner("Creating automatic safety snapshot...")
                ioExecutor.execute {
                    try {
                        LibraryBackupManager.createRotatingAutoBackupSync(applicationContext, repository)
                        mainHandler.post {
                            setStatusBanner(null)
                            Toast.makeText(this, "Safety snapshot created (1/3)", Toast.LENGTH_SHORT).show()
                        }
                    } catch (t: Throwable) {
                        t.printStackTrace()
                        mainHandler.post {
                            setStatusBanner(null)
                            Toast.makeText(this, "Snapshot failed: ${t.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }.also { FullscreenHelper.showDialogImmersive(it) }
            return
        }

        val fmt = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())
        val actions = snapshots.mapIndexed { idx, f ->
            val mb = String.format(Locale.US, "%.1f MB", f.length() / (1024.0 * 1024.0))
            EditorialSheetHelper.SheetAction(
                title = fmt.format(Date(f.lastModified())),
                subtitle = "${f.name} • $mb",
                badge = if (idx == 0) "LATEST" else "SLOT ${idx + 1}",
                onClick = { confirmAndRestoreLocalBackupFile(f) },
            )
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Auto Safety Snapshots (${snapshots.size}/${LibraryBackupManager.MAX_ROTATING_AUTO_BACKUP_SLOTS})",
            subtitle = "Rolling local recovery archives • tap any snapshot to restore",
            actions = actions,
            footerPrimaryText = "Create New Snapshot",
            onFooterPrimary = {
                setStatusBanner("Creating automatic safety snapshot...")
                ioExecutor.execute {
                    try {
                        LibraryBackupManager.createRotatingAutoBackupSync(applicationContext, repository)
                        mainHandler.post {
                            setStatusBanner(null)
                            val count = LibraryBackupManager.listRotatingAutoBackups(this).size
                            Toast.makeText(
                                this,
                                "Safety snapshot saved ($count/${LibraryBackupManager.MAX_ROTATING_AUTO_BACKUP_SLOTS})",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    } catch (t: Throwable) {
                        t.printStackTrace()
                        mainHandler.post {
                            setStatusBanner(null)
                            Toast.makeText(this, "Snapshot failed: ${t.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
        ).also { FullscreenHelper.showDialogImmersive(it) }
    }

    private fun confirmAndRestoreLocalBackupFile(sourceFile: File) {
        val label = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(Date(sourceFile.lastModified()))
        EditorialSheetHelper.buildConfirmSheetDialog(
            activity = this,
            title = "Restore Safety Snapshot",
            message = "Restore full library from automatic snapshot ($label)?\n\nThis replaces your current library with all notebooks, folders, images, PDFs, settings, and custom templates stored in this snapshot.",
            confirmText = "Restore Snapshot",
        ) {
            setStatusBanner("Validating & restoring snapshot ($label)...")
            ioExecutor.execute {
                try {
                    val stats = LibraryBackupManager.restoreFullBackupFromFile(this, repository, sourceFile)
                    mainHandler.post {
                        setStatusBanner(null)
                        activeFolder = null
                        com.notesalternative.app.pen.data.StrokeColor.setHighlighterDarknessLevel(
                            AppUiPrefs.getHighlighterDarkness(this).level,
                        )
                        Toast.makeText(
                            this,
                            "Restored ${stats.notebookCount} notes & ${stats.folderCount} folders",
                            Toast.LENGTH_LONG,
                        ).show()
                        reloadData()
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        setStatusBanner(null)
                        Toast.makeText(this, "Restore failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.also { FullscreenHelper.showDialogImmersive(it) }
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
                                reloadData()
                                val reclaimed = com.notesalternative.app.model.StorageStatsFormatter.formatBytes(compact.totalReclaimedBytes)
                                Toast.makeText(
                                    this,
                                    "Deleted $removed trashed items (reclaimed $reclaimed)",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                }.show()
            },
        )
        controllerRef = controller
        dialog.show()
        refreshStorageStats()
    }

    // ---- Full Library ZIP Backup & Restore ----

    private fun exportFullZipBackupToDefaultAndDrive(fileName: String) {
        val folderDisplay = StorageSettings.getBackupFolderDisplay(this)
        setStatusBanner("Creating $fileName...")
        ioExecutor.execute {
            val tempZip = File(cacheDir, "tmp_export_${System.currentTimeMillis()}.zip")
            try {
                // 1. Build verified archive to temp file once (includes notes, PDFs, images, settings & custom templates)
                val stats = LibraryBackupManager.exportFullBackupToFile(repository, tempZip, context = this)

                // 2. Save locally to configured Backup Folder (custom SAF folder or default Documents/Notes Alternative/Backups)
                mainHandler.post { setStatusBanner("Saving $fileName to ${folderDisplay.folderName}...") }
                val customTree = StorageSettings.getBackupFolderUri(this)
                val copyWriter: (java.io.OutputStream) -> Unit = { out ->
                    tempZip.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
                }
                if (customTree != null) {
                    StorageSettings.writeFileInTree(this, customTree, fileName, "application/zip", copyWriter)
                } else {
                    StorageSettings.writeZipBackupToDefaultPublicFolder(this, fileName, copyWriter)
                }

                // 3. If Google Drive is connected & toggle enabled, stream the .zip to <Root>/Backups/
                val driveSnap = GoogleDriveAuthManager.getSettingsSnapshot(this)
                val wantDriveUpload = StorageSettings.isUploadZipBackupToDriveEnabled(this) && driveSnap.isConnected
                var driveUploadedPath: String? = null
                var driveError: String? = null
                if (wantDriveUpload) {
                    mainHandler.post { setStatusBanner("Uploading $fileName to Google Drive...") }
                    try {
                        driveUploadedPath = GoogleDriveSyncManager.uploadZipBackupFile(
                            context = applicationContext,
                            zipFile = tempZip,
                            fileName = fileName,
                        ) { sent, total ->
                            val pct = if (total > 0L) ((sent * 100L) / total).toInt().coerceIn(0, 100) else 0
                            mainHandler.post {
                                setStatusBanner("Uploading $fileName to Google Drive ($pct%)...")
                            }
                        }
                    } catch (err: Throwable) {
                        err.printStackTrace()
                        driveError = err.message ?: "Upload failed"
                    }
                }

                mainHandler.post {
                    setStatusBanner(null)
                    val summary = "${stats.notebookCount} notes, ${stats.folderCount} folders"
                    val msg = when {
                        driveUploadedPath != null ->
                            "Backup saved to ${folderDisplay.folderName} & uploaded to Google Drive ($summary)"
                        driveError != null ->
                            "Backup saved to ${folderDisplay.folderName} ($summary) • Drive upload failed: $driveError"
                        else ->
                            "Backup saved to ${folderDisplay.folderName} ($summary)"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Backup failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                runCatching { tempZip.delete() }
            }
        }
    }

    private fun exportFullZipBackup(destUri: Uri) {
        setStatusBanner("Creating full library .zip backup...")
        ioExecutor.execute {
            try {
                val stats = LibraryBackupManager.exportFullBackupToUri(this, repository, destUri)
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(
                        this,
                        "Backup saved (${stats.notebookCount} notes, ${stats.folderCount} folders, ${stats.mediaFileCount} media files)",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Backup failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun confirmAndRestoreZipBackup(sourceUri: Uri) {
        val fileName = queryDisplayName(sourceUri) ?: "selected backup"
        EditorialSheetHelper.buildConfirmSheetDialog(
            activity = this,
            title = "Restore Full Backup",
            message = "Restore library from \"$fileName\"?\n\nThis replaces your current library with all notebooks, folders, images, PDFs, app settings (including Side Rail pens), and custom templates stored inside the backup archive.",
            confirmText = "Restore Backup",
        ) {
            setStatusBanner("Validating & restoring \"$fileName\"...")
            ioExecutor.execute {
                try {
                    val stats = LibraryBackupManager.restoreFullBackupFromUri(this, repository, sourceUri)
                    mainHandler.post {
                        setStatusBanner(null)
                        activeFolder = null
                        com.notesalternative.app.pen.data.StrokeColor.setHighlighterDarknessLevel(
                            AppUiPrefs.getHighlighterDarkness(this).level,
                        )
                        val extras = buildList {
                            if (stats.settingsRestored) add("settings")
                            if (stats.customTemplateCount > 0) add("${stats.customTemplateCount} template(s)")
                        }
                        val extraText = if (extras.isNotEmpty()) " + ${extras.joinToString(" & ")}" else ""
                        Toast.makeText(
                            this,
                            "Restored ${stats.notebookCount} notebook(s), ${stats.folderCount} folder(s)$extraText!",
                            Toast.LENGTH_LONG,
                        ).show()
                        if (stats.settingsRestored) {
                            recreate()
                        } else {
                            reloadData()
                        }
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        setStatusBanner(null)
                        Toast.makeText(this, "Restore failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.show()
    }

    // ---- GitHub Releases In-App Self-Updater ----

    private fun autoCheckGitHubUpdates() {
        if (!AppUpdateManager.shouldAutoCheckNow(this)) return
        updateExecutor.execute {
            val result = AppUpdateManager.checkLatestRelease(this)
            if (result is AppUpdateManager.CheckResult.UpdateAvailable) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    availableUpdate = result.release
                    binding.txtUpdateBanner.text =
                        "Notes Alternative v${result.release.versionName} is available on GitHub (installed: v${BuildConfig.VERSION_NAME})"
                    binding.updateBanner.visibility = View.VISIBLE
                    runCatching { EpdController.invalidate(binding.updateBanner, UpdateMode.DU) }
                }
            }
        }
    }

    private fun manualCheckGitHubUpdates() {
        val repo = AppUpdateManager.getConfiguredRepo(this)
        setStatusBanner("Checking GitHub ($repo) for updates...")
        updateExecutor.execute {
            val result = AppUpdateManager.checkLatestRelease(this)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                setStatusBanner(null)
                when (result) {
                    is AppUpdateManager.CheckResult.UpdateAvailable -> {
                        availableUpdate = result.release
                        binding.txtUpdateBanner.text =
                            "Notes Alternative v${result.release.versionName} is available on GitHub"
                        binding.updateBanner.visibility = View.VISIBLE
                        showUpdateAvailableDialog(result.release)
                    }
                    is AppUpdateManager.CheckResult.UpToDate -> {
                        Toast.makeText(
                            this,
                            "Notes Alternative v${result.currentVersion} is up to date",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    is AppUpdateManager.CheckResult.Error -> {
                        Toast.makeText(this, "Update check: ${result.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(release: AppUpdateManager.ReleaseInfo) {
        val sizeMb = if (release.apkSizeBytes > 0L) {
            String.format(Locale.US, " (%.1f MB)", release.apkSizeBytes / (1024f * 1024f))
        } else {
            ""
        }
        val notes = release.releaseNotes.ifBlank { "New signed APK release ready to install." }
        EditorialSheetHelper.buildConfirmSheetDialog(
            activity = this,
            title = "Update Available: v${release.versionName}",
            subtitle = "Installed: v${BuildConfig.VERSION_NAME}  \u2192  Latest: v${release.versionName}$sizeMb",
            message = notes,
            confirmText = "Download & Install",
            cancelText = "Later",
            maxWidthDp = 520,
        ) {
            downloadAndInstallUpdate(release)
        }.show()
    }

    private fun downloadAndInstallUpdate(release: AppUpdateManager.ReleaseInfo) {
        setStatusBanner("Downloading Notes Alternative v${release.versionName}...")
        updateExecutor.execute {
            try {
                val apkFile = AppUpdateManager.downloadReleaseApk(this, release) { pct ->
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            setStatusBanner("Downloading Notes Alternative v${release.versionName}... $pct%")
                        }
                    }
                }
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    setStatusBanner(null)
                    val launched = AppUpdateManager.launchApkInstaller(this, apkFile)
                    if (!launched) {
                        pendingDownloadedApk = apkFile
                        Toast.makeText(
                            this,
                            "Enable 'Allow from this source' for Notes Alternative to install updates directly",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    setStatusBanner(null)
                    Toast.makeText(this, "Download failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openGitHubRepositoryInBrowser() {
        val repo = AppUpdateManager.getConfiguredRepo(this)
        val url = "https://github.com/$repo"
        openUrlWithBrowserChooser(url, title = "Open GitHub With")
    }

    /**
     * Opens an external web URL via a crisp monochrome browser picker sheet so users on BOOX
     * tablets can choose Chrome, Firefox, EinkBro, etc. instead of being forced into NeoBrowser.
     */
    private fun openUrlWithBrowserChooser(url: String, title: String = "Choose Browser") {
        val uri = Uri.parse(url)

        fun queryActivities(intent: Intent, flags: Int): List<android.content.pm.ResolveInfo> =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.queryIntentActivities(
                        intent,
                        PackageManager.ResolveInfoFlags.of(flags.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.queryIntentActivities(intent, flags)
                }
            }.getOrDefault(emptyList())

        val httpsProbe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val httpProbe = Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val appBrowserProbe = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_BROWSER)
        }

        val enabledFlags = PackageManager.MATCH_ALL or PackageManager.MATCH_DEFAULT_ONLY
        val includeFrozenFlags = PackageManager.MATCH_ALL or
            PackageManager.MATCH_DISABLED_COMPONENTS or
            PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS

        val enabledResolved = queryActivities(httpsProbe, enabledFlags) +
            queryActivities(httpProbe, enabledFlags) +
            queryActivities(appBrowserProbe, PackageManager.MATCH_ALL)
        val allIncludingFrozen = queryActivities(httpsProbe, includeFrozenFlags) +
            queryActivities(appBrowserProbe, includeFrozenFlags)

        val candidates = mutableListOf<BrowserChoiceSorter.BrowserCandidate>()
        fun addResolveInfos(infos: List<android.content.pm.ResolveInfo>, forceCheckFrozen: Boolean) {
            for (info in infos) {
                val ai = info.activityInfo ?: continue
                if (!ai.exported) continue
                val appEnabled = ai.applicationInfo?.enabled != false
                val actEnabled = ai.isEnabled
                val frozen = forceCheckFrozen && (!appEnabled || !actEnabled)
                val label = runCatching {
                    ai.applicationInfo?.let { packageManager.getApplicationLabel(it)?.toString()?.trim() }
                        ?.takeIf { it.isNotEmpty() }
                        ?: info.loadLabel(packageManager)?.toString()?.trim()
                }.getOrNull()?.takeIf { it.isNotEmpty() } ?: ai.packageName
                candidates += BrowserChoiceSorter.BrowserCandidate(
                    label = label,
                    packageName = ai.packageName,
                    activityName = ai.name,
                    isFrozen = frozen,
                )
            }
        }
        addResolveInfos(enabledResolved, forceCheckFrozen = false)
        addResolveInfos(allIncludingFrozen, forceCheckFrozen = true)

        val browsers = BrowserChoiceSorter.deduplicateAndSort(candidates, ownPackageName = packageName)

        if (browsers.isEmpty()) {
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), title))
            }.onFailure {
                Toast.makeText(this, "No browser found to open $url", Toast.LENGTH_LONG).show()
            }
            return
        }

        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()
        for (browser in browsers) {
            val subtitle = if (browser.isFrozen) {
                "Frozen by BOOX \u2022 tap to unfreeze or enable"
            } else {
                browser.packageName
            }
            val badge = when {
                browser.isFrozen -> "FROZEN"
                BrowserChoiceSorter.isPreferredBrowser(browser) -> "OPEN"
                else -> null
            }
            actions += EditorialSheetHelper.SheetAction(
                title = browser.label,
                subtitle = subtitle,
                badge = badge,
            ) {
                val byPackage = Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    setPackage(browser.packageName)
                }
                val launchedByPkg = runCatching { startActivity(byPackage) }.isSuccess
                if (!launchedByPkg) {
                    val explicit = Intent(Intent.ACTION_VIEW, uri).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                        component = ComponentName(browser.packageName, browser.activityName)
                    }
                    val launchedExplicit = runCatching { startActivity(explicit) }.isSuccess
                    if (!launchedExplicit) {
                        if (browser.isFrozen) {
                            Toast.makeText(
                                this,
                                "${browser.label} is frozen by BOOX — unfreeze it in BOOX Apps or enable it here",
                                Toast.LENGTH_LONG,
                            ).show()
                            runCatching {
                                startActivity(
                                    Intent(
                                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", browser.packageName, null),
                                    ),
                                )
                            }
                        } else {
                            Toast.makeText(this, "Could not launch ${browser.label}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        actions += EditorialSheetHelper.SheetAction(
            title = "System App Chooser...",
            subtitle = "Use Android's system dialog to pick another app",
        ) {
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), title))
            }.onFailure {
                Toast.makeText(this, "Could not open chooser", Toast.LENGTH_SHORT).show()
            }
        }
        actions += EditorialSheetHelper.SheetAction(
            title = "Copy Link",
            subtitle = "Copy URL to clipboard",
            badge = "COPY",
        ) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Link", url))
            Toast.makeText(this, "Copied link", Toast.LENGTH_SHORT).show()
        }

        FullscreenHelper.showDialogImmersive(
            EditorialSheetHelper.buildActionSheetDialog(
                activity = this,
                title = title,
                subtitle = BrowserChoiceSorter.formatUrlPreview(url),
                actions = actions,
                closeText = "Cancel",
            ),
        )
    }

    private fun showEditGitHubRepoDialog(onUpdated: () -> Unit) {
        val current = AppUpdateManager.getConfiguredRepo(this)
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "GitHub Update Repository",
            subtitle = "Format: owner/repo",
            initialText = current,
            hint = "theunseen357/notes-alternative",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            confirmText = "Save",
        ) { raw ->
            val saved = AppUpdateManager.setConfiguredRepo(this, raw)
            Toast.makeText(this, "Update repo set to $saved", Toast.LENGTH_SHORT).show()
            onUpdated()
        }.show()
    }

    private fun onNotebookFolderSelected() {
        val label = StorageSettings.getNotebookFolderLabel(this)
        setStatusBanner("Checking selected notebook folder...")
        ioExecutor.execute {
            val existingCount = repository.countArchivesInCustomFolder()
            mainHandler.post {
                setStatusBanner(null)
                if (existingCount > 0) {
                    EditorialSheetHelper.buildActionSheetDialog(
                        activity = this,
                        title = "Existing Backups Found",
                        subtitle = "Found $existingCount Notes Alternative notebook file(s) in $label",
                        actions = listOf(
                            EditorialSheetHelper.SheetAction(
                                title = "Restore & Sync All",
                                subtitle = "Import notebooks from folder and sync current library",
                                badge = "RECOMMENDED",
                            ) {
                                setStatusBanner("Restoring & syncing notebooks...")
                                ioExecutor.execute {
                                    val restored = repository.restoreNotebooksFromCustomFolder()
                                    val synced = repository.syncAllNotebooksToCustomFolder()
                                    mainHandler.post {
                                        setStatusBanner(null)
                                        reloadData()
                                        Toast.makeText(
                                            this,
                                            "Restored $restored & synced $synced notebook(s) in $label",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    }
                                }
                            },
                            EditorialSheetHelper.SheetAction(
                                title = "Sync Current Library Only",
                                subtitle = "Push existing notebooks to folder without importing",
                            ) { syncAllNotebooksNow() },
                        ),
                        closeText = "Cancel",
                    ).show()
                } else {
                    syncAllNotebooksNow()
                }
            }
        }
    }

    private fun syncAllNotebooksNow() {
        val label = StorageSettings.getNotebookFolderLabel(this)
        setStatusBanner("Syncing all notebooks to $label...")
        ioExecutor.execute {
            val count = repository.syncAllNotebooksToCustomFolder()
            mainHandler.post {
                setStatusBanner(null)
                Toast.makeText(this, "Saved $count notebook(s) to $label", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restoreNotebooksFromFolderNow() {
        val label = StorageSettings.getNotebookFolderLabel(this)
        setStatusBanner("Restoring notebooks from $label...")
        ioExecutor.execute {
            val restored = repository.restoreNotebooksFromCustomFolder()
            mainHandler.post {
                setStatusBanner(null)
                reloadData()
                Toast.makeText(
                    this,
                    if (restored > 0) "Restored $restored notebook(s)!" else "All notebooks are already up to date",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun exportNotebookPdfFromLibrary(notebook: NotebookRecord) {
        val defaultTree = StorageSettings.getPdfExportFolderUri(this)
        val folderLabel = StorageSettings.getPdfExportFolderLabel(this)
        val nbSubfolder = repository.getFolderPathString(notebook.folderId, " / ")
        val targetPathPreview = if (nbSubfolder != null) {
            "$folderLabel / $nbSubfolder / ${notebook.title}.pdf"
        } else {
            "$folderLabel / ${notebook.title}.pdf"
        }
        val nbPages = repository.listPages(notebook.id)
        val pageStats = repository.getNotebookExportComplexity(notebook.id)
        val initialQuality = AppUiPrefs.getPdfExportQuality(this)
        val actions = mutableListOf<EditorialSheetHelper.PdfExportAction>()
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Share PDF via QR Code",
            subtitle = "Saves to $targetPathPreview & shares over Wi-Fi",
            badge = "QR",
        ) { q, selPages -> exportNotebookPdfViaQr(notebook, q, selPages) }
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Save PDF Locally (By Folder)",
            subtitle = targetPathPreview,
            badge = "LOCAL",
        ) { q, selPages -> exportNotebookPdfToDefaultFolder(notebook, q, selPages) }
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Save PDF to Custom Location...",
            subtitle = "Choose any folder or filename manually",
        ) { q, selPages ->
            pendingExportNotebook = notebook
            pendingExportQuality = q
            pendingExportSelectedPages = selPages
            savePdfDocumentLauncher.launch("${notebook.title}.pdf")
        }
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Export & Share PDF",
            subtitle = "Quick Share, email, messaging, or Drive",
        ) { q, selPages -> exportNotebookPdfAndShare(notebook, q, selPages) }
        actions += EditorialSheetHelper.PdfExportAction(
            title = if (defaultTree != null) "Change Default PDF Folder" else "Choose Custom PDF Folder",
            subtitle = "Current: $folderLabel",
        ) { _, _ -> pickPdfExportFolderLauncher.launch(defaultTree) }

        EditorialSheetHelper.buildPdfExportSheetDialog(
            activity = this,
            title = "Export \"${notebook.title}\"",
            subtitle = "${nbPages.size.coerceAtLeast(notebook.pageCount)} page(s)",
            pageStats = pageStats,
            initialQuality = initialQuality,
            onQualityChanged = { q -> AppUiPrefs.setPdfExportQuality(this, q) },
            actions = actions,
            closeText = "Cancel",
            pages = nbPages,
            pdfPath = notebook.pdfPath,
            repository = repository,
            currentPageIndex = -1,
        ).show()
    }

    private fun exportNotebookPdfViaQr(
        notebook: NotebookRecord,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
        selectedPageIndices: Set<Int>? = null,
    ) {
        val folderLabel = StorageSettings.getPdfExportFolderLabel(this)
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = "Preparing PDF for QR",
            subtitle = "${notebook.title}  •  ${quality.label} (${quality.dpiLabel})",
            totalPages = (selectedPageIndices?.size ?: notebook.pageCount).coerceAtLeast(1),
            initialStatus = "Exporting & saving to $folderLabel...",
        )
        progress.dialog.show()
        ioExecutor.execute {
            try {
                val result = NoteExporter.exportNotebookPdfForQr(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    isCancelled = { progress.isCancelled },
                    onProgress = { done, total -> progress.updateProgress(done, total) },
                )
                val file = result.serveFile
                mainHandler.post {
                    progress.dismissSafely()
                    if (isFinishing || isDestroyed || file == null) return@post
                    activeQrSession?.close()
                    val session = QrShareSheetHelper.buildQrPdfShareSession(
                        activity = this,
                        pdfFile = file,
                        notebookTitle = notebook.title,
                        savedLocationNote = result.fullSavedDisplayPath,
                        deleteTempFileOnDismiss = true,
                    ) { sharePdfFileSystemChooser(file) }
                    activeQrSession = session
                    session.dialog.show()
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

    private fun exportNotebookPdfToDefaultFolder(
        notebook: NotebookRecord,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
        selectedPageIndices: Set<Int>? = null,
    ) {
        val label = StorageSettings.getPdfExportFolderLabel(this)
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = "Exporting PDF",
            subtitle = "${notebook.title}  •  ${quality.label} (${quality.dpiLabel})",
            totalPages = (selectedPageIndices?.size ?: notebook.pageCount).coerceAtLeast(1),
            initialStatus = "Saving to $label...",
        )
        progress.dialog.show()
        ioExecutor.execute {
            try {
                val result = NoteExporter.exportNotebookPdfToOrganizedFolder(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    isCancelled = { progress.isCancelled },
                    onProgress = { done, total -> progress.updateProgress(done, total) },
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

    private fun exportNotebookPdfToCustomUri(
        notebook: NotebookRecord,
        destUri: Uri,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
        selectedPageIndices: Set<Int>? = null,
    ) {
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = "Saving PDF",
            subtitle = "${notebook.title}  •  ${quality.label} (${quality.dpiLabel})",
            totalPages = (selectedPageIndices?.size ?: notebook.pageCount).coerceAtLeast(1),
            initialStatus = "Rendering & streaming compressed PDF...",
        )
        progress.dialog.show()
        ioExecutor.execute {
            try {
                NoteExporter.exportNotebookPdf(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    destinationUri = destUri,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    isCancelled = { progress.isCancelled },
                    onProgress = { done, total -> progress.updateProgress(done, total) },
                )
                mainHandler.post {
                    progress.dismissSafely()
                    Toast.makeText(this, "PDF saved (${quality.label})", Toast.LENGTH_LONG).show()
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

    private fun exportNotebookPdfAndShare(
        notebook: NotebookRecord,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
        selectedPageIndices: Set<Int>? = null,
    ) {
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = "Exporting PDF",
            subtitle = "${notebook.title}  •  ${quality.label} (${quality.dpiLabel})",
            totalPages = (selectedPageIndices?.size ?: notebook.pageCount).coerceAtLeast(1),
            initialStatus = "Rendering & streaming compressed PDF...",
        )
        progress.dialog.show()
        ioExecutor.execute {
            try {
                val file = NoteExporter.exportNotebookPdf(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    isCancelled = { progress.isCancelled },
                    onProgress = { done, total -> progress.updateProgress(done, total) },
                )
                mainHandler.post {
                    progress.dismissSafely()
                    if (file != null) sharePdfFileSystemChooser(file)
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

    private fun sharePdfFileSystemChooser(file: File) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share ${file.name}"))
    }

    private fun shareMultiplePdfFilesSystemChooser(files: List<File>) {
        if (files.isEmpty()) return
        if (files.size == 1) {
            sharePdfFileSystemChooser(files.first())
            return
        }
        val uris = ArrayList<Uri>(files.size)
        for (f in files) {
            uris += FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
        }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "${files.size} Notes Alternative PDFs")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share ${files.size} PDFs"))
    }

    // ---- Bulk Folder & Notebook Management (Select, Move, Merge, Export PDF, Duplicate, Template, Flow, Delete) ----

    private fun visibleFolders(): List<FolderRecord> {
        return entries.mapNotNull { (it as? GridEntry.FolderEntry)?.folder }
    }

    private fun visibleNotebooks(): List<NotebookRecord> {
        return entries.mapNotNull { (it as? GridEntry.NotebookEntry)?.notebook }
    }

    private fun resolveSelectedFoldersOrdered(): List<FolderRecord> {
        val byId = allFolders.associateBy { it.id }
        val out = mutableListOf<FolderRecord>()
        for (id in selectedFolderIds) {
            val f = byId[id] ?: repository.getFolder(id)
            if (f != null) out += f
        }
        return out
    }

    private fun resolveSelectedNotebooksOrdered(): List<NotebookRecord> {
        val byId = visibleNotebooks().associateBy { it.id }
        val out = mutableListOf<NotebookRecord>()
        for (id in selectedNotebookIds) {
            val nb = byId[id] ?: repository.getNotebook(id)
            if (nb != null) out += nb
        }
        return out
    }

    private fun resolveEffectiveNotebooksForBulk(
        folders: List<FolderRecord>,
        notebooks: List<NotebookRecord>,
    ): List<NotebookRecord> {
        val out = mutableListOf<NotebookRecord>()
        val seen = HashSet<String>()
        for (nb in notebooks) {
            if (seen.add(nb.id)) out += nb
        }
        for (f in folders) {
            for (nb in repository.listNotebooksInFolderSubtree(f.id)) {
                if (seen.add(nb.id)) out += nb
            }
        }
        return out
    }

    private fun formatBulkItemsLabel(folderCount: Int, notebookCount: Int): String {
        val parts = mutableListOf<String>()
        if (folderCount > 0) parts += if (folderCount == 1) "1 Folder" else "$folderCount Folders"
        if (notebookCount > 0) parts += if (notebookCount == 1) "1 Notebook" else "$notebookCount Notebooks"
        return parts.joinToString(" & ").ifEmpty { "0 Items" }
    }

    private fun enterBulkSelectWith(notebookId: String) {
        if (!isBulkSelectMode) {
            isBulkSelectMode = true
            selectedFolderIds.clear()
            selectedNotebookIds.clear()
        }
        selectedNotebookIds.add(notebookId)
        syncBulkSelectionUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun enterBulkSelectWithFolder(folderId: String) {
        if (!isBulkSelectMode) {
            isBulkSelectMode = true
            selectedFolderIds.clear()
            selectedNotebookIds.clear()
        }
        selectedFolderIds.add(folderId)
        syncBulkSelectionUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun setBulkSelectMode(enabled: Boolean) {
        if (enabled && visibleFolders().isEmpty() && visibleNotebooks().isEmpty()) {
            Toast.makeText(this, "No folders or notebooks visible to select here", Toast.LENGTH_SHORT).show()
            return
        }
        if (isBulkSelectMode == enabled) return
        isBulkSelectMode = enabled
        if (!enabled) {
            selectedFolderIds.clear()
            selectedNotebookIds.clear()
        }
        syncBulkSelectionUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun toggleFolderSelection(folderId: String) {
        BulkNotebookPlanner.toggleSelection(selectedFolderIds, folderId)
        syncBulkSelectionUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun toggleNotebookSelection(notebookId: String) {
        BulkNotebookPlanner.toggleSelection(selectedNotebookIds, notebookId)
        syncBulkSelectionUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun toggleSelectAllVisibleItems() {
        val visibleFIds = visibleFolders().map { it.id }
        val visibleNbIds = visibleNotebooks().map { it.id }
        BulkNotebookPlanner.toggleSelectAllVisibleMixed(
            selectedFolders = selectedFolderIds,
            visibleFolderIds = visibleFIds,
            selectedNotebooks = selectedNotebookIds,
            visibleNotebookIds = visibleNbIds,
        )
        syncBulkSelectionUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun syncBulkSelectionUi() {
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)

        if (isBulkSelectMode) {
            binding.btnBulkSelect.text = "Selecting"
            binding.btnBulkSelect.setBackgroundResource(R.drawable.bg_island_active)
            binding.btnBulkSelect.setTextColor(white)
            binding.bulkActionBar.visibility = View.VISIBLE
        } else {
            binding.btnBulkSelect.text = "Select"
            binding.btnBulkSelect.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            binding.btnBulkSelect.setTextColor(black)
            binding.bulkActionBar.visibility = View.GONE
            return
        }

        val visibleFIds = visibleFolders().map { it.id }
        val visibleNbIds = visibleNotebooks().map { it.id }
        val selectedFolders = resolveSelectedFoldersOrdered()
        val selectedNbs = resolveSelectedNotebooksOrdered()
        val totalSelected = selectedFolders.size + selectedNbs.size
        val totalPages = selectedNbs.sumOf { it.pageCount }

        binding.txtBulkCount.text = BulkNotebookPlanner.formatMixedSelectionHeader(
            folderCount = selectedFolders.size,
            notebookCount = selectedNbs.size,
            totalPages = totalPages,
        )
        val allSelected = BulkNotebookPlanner.isAllVisibleMixedSelected(
            selectedFolders = selectedFolderIds,
            visibleFolderIds = visibleFIds,
            selectedNotebooks = selectedNotebookIds,
            visibleNotebookIds = visibleNbIds,
        )
        binding.btnBulkSelectAll.text = if (allSelected) "Deselect All" else "Select All"

        fun styleActionBtn(btn: TextView, enabled: Boolean, isPrimaryAlert: Boolean = false) {
            btn.isEnabled = enabled
            btn.alpha = if (enabled) 1f else 0.35f
            if (isPrimaryAlert) {
                btn.setBackgroundResource(if (enabled) R.drawable.bg_island_active else R.drawable.bg_seg_normal)
                btn.setTextColor(if (enabled) white else muted)
            } else {
                btn.setBackgroundResource(if (enabled) R.drawable.bg_editorial_pill_btn else R.drawable.bg_seg_normal)
                btn.setTextColor(if (enabled) black else muted)
            }
        }

        styleActionBtn(binding.btnBulkMove, totalSelected >= 1)
        styleActionBtn(binding.btnBulkMerge, selectedNbs.size >= 2 || selectedFolders.isNotEmpty())
        styleActionBtn(binding.btnBulkExportPdf, totalSelected >= 1)
        styleActionBtn(binding.btnBulkMore, totalSelected >= 1)
        styleActionBtn(binding.btnBulkDelete, totalSelected >= 1, isPrimaryAlert = true)
    }

    private fun withBulkSelection(action: (List<FolderRecord>, List<NotebookRecord>) -> Unit) {
        val folders = resolveSelectedFoldersOrdered()
        val notebooks = resolveSelectedNotebooksOrdered()
        if (folders.isEmpty() && notebooks.isEmpty()) {
            Toast.makeText(this, "Select at least 1 folder or notebook", Toast.LENGTH_SHORT).show()
            return
        }
        action(folders, notebooks)
    }

    private fun withBulkSelectionForMerge(action: (List<NotebookRecord>) -> Unit) {
        val folders = resolveSelectedFoldersOrdered()
        val notebooks = resolveSelectedNotebooksOrdered()
        val effective = resolveEffectiveNotebooksForBulk(folders, notebooks)
        if (effective.size < 2) {
            val msg = if (folders.isNotEmpty()) {
                "Selected folder(s) contain fewer than 2 notebooks to merge"
            } else {
                "Select at least 2 notebooks to merge"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        action(effective)
    }

    private fun showBulkExportPdfForSelection(
        folders: List<FolderRecord>,
        notebooks: List<NotebookRecord>,
    ) {
        val effective = resolveEffectiveNotebooksForBulk(folders, notebooks)
        if (effective.isEmpty()) {
            Toast.makeText(this, "Selected folder(s) contain no notebooks to export", Toast.LENGTH_SHORT).show()
            return
        }
        showBulkExportPdfDialog(effective)
    }

    private fun showBulkMoveDialog(
        selectedFolders: List<FolderRecord>,
        selectedNotebooks: List<NotebookRecord>,
    ) {
        val folderIds = selectedFolders.map { it.id }
        val nbIds = selectedNotebooks.map { it.id }
        val label = formatBulkItemsLabel(folderIds.size, nbIds.size)
        val excludedTargetIds = BulkNotebookPlanner.collectExcludedMoveTargets(folderIds.toSet(), allFolders)

        fun executeMove(targetFolderId: String?, targetDisplayLabel: String) {
            if (folderIds.isNotEmpty()) {
                repository.moveFoldersToParent(folderIds, targetFolderId)
            }
            if (nbIds.isNotEmpty()) {
                repository.moveNotebooksToFolder(nbIds, targetFolderId)
            }
            setBulkSelectMode(false)
            reloadData()
            Toast.makeText(this, "Moved $label to $targetDisplayLabel", Toast.LENGTH_SHORT).show()
        }

        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()
        actions += EditorialSheetHelper.SheetAction(
            title = "Library (Root)",
            subtitle = "Top-level main screen",
        ) {
            executeMove(null, "Library")
        }
        for (entry in FolderTreeHelper.flattenTreeForPicker(allFolders, excludedTargetIds)) {
            val f = entry.folder
            actions += EditorialSheetHelper.SheetAction(
                title = FolderTreeHelper.formatIndentedLabel(entry),
                subtitle = "${entry.fullPath}  •  ${f.formatContentsSummary()}",
            ) {
                executeMove(f.id, "\"${entry.fullPath}\"")
            }
        }
        val newFolderParentId = activeFolder?.id?.takeIf { it !in excludedTargetIds }
        val newFolderParentLabel = newFolderParentId?.let { repository.getFolderPathString(it, " / ") } ?: "Library"
        actions += EditorialSheetHelper.SheetAction(
            title = "+ Create New Folder...",
            subtitle = "Create inside $newFolderParentLabel and move $label into it",
            badge = "NEW",
        ) {
            EditorialSheetHelper.buildInputSheetDialog(
                activity = this,
                title = "New Folder",
                subtitle = "Create inside $newFolderParentLabel & move $label into it",
                hint = "Folder name",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                confirmText = "Create & Move",
            ) { raw ->
                val clean = raw.trim()
                if (clean.isNotEmpty()) {
                    val created = repository.createFolder(clean, newFolderParentId)
                    executeMove(created.id, "\"${created.name}\"")
                }
            }.show()
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Move $label",
            subtitle = if (folderIds.isNotEmpty()) {
                "Choose destination folder (subfolders of selected folders are hidden)"
            } else {
                "Choose destination folder"
            },
            actions = actions,
            closeText = "Cancel",
        ).show()
    }

    private fun showBulkDeleteDialog(
        selectedFolders: List<FolderRecord>,
        selectedNotebooks: List<NotebookRecord>,
    ) {
        val folderIds = selectedFolders.map { it.id }
        val nbIds = selectedNotebooks.map { it.id }
        val label = formatBulkItemsLabel(folderIds.size, nbIds.size)
        val lines = mutableListOf<String>()
        for (f in selectedFolders.take(4)) {
            lines += "• Folder: ${f.name} (${f.formatContentsSummary()})"
        }
        if (selectedFolders.size > 4) {
            lines += "• ...and ${selectedFolders.size - 4} more folder(s)"
        }
        for (nb in selectedNotebooks.take(4)) {
            lines += "• ${nb.title} (${nb.pageCount}p)"
        }
        if (selectedNotebooks.size > 4) {
            lines += "• ...and ${selectedNotebooks.size - 4} more notebook(s)"
        }
        val extraNote = if (selectedFolders.isNotEmpty()) {
            "All nested subfolders and notebooks inside selected folders will also move to Trash. "
        } else {
            val totalPages = selectedNotebooks.sumOf { it.pageCount }
            "Total: $totalPages page(s). "
        }
        EditorialSheetHelper.buildConfirmSheetDialog(
            activity = this,
            title = "Move $label to Trash?",
            message = "${lines.joinToString("\n")}\n\n${extraNote}Deleted items stay recoverable in Trash for ${NoteRepository.TRASH_RETENTION_DAYS} days.",
            confirmText = "Move to Trash",
            cancelText = "Cancel",
        ) {
            if (folderIds.isNotEmpty()) {
                repository.deleteFolders(folderIds)
            }
            if (nbIds.isNotEmpty()) {
                repository.deleteNotebooks(nbIds)
            }
            setBulkSelectMode(false)
            reloadData()
            Toast.makeText(this, "Moved $label to Trash", Toast.LENGTH_SHORT).show()
        }.show()
    }

    private fun showBulkMergeDialog(selected: List<NotebookRecord>) {
        val dp = resources.displayMetrics.density
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)

        val orderedList = ArrayList(selected)
        var currentFolders = repository.listFolders()
        var targetFolderId: String? = activeFolder?.id ?: selected.first().folderId
        var moveOriginalsToTrash = false
        val defaultTitle = BulkNotebookPlanner.suggestMergedTitle(selected.map { it.title })
        val totalPages = selected.sumOf { it.pageCount }
        val pdfCount = selected.count { it.isPdfNotebook }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Merge ${orderedList.size} Notebooks"
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        titleCol.addView(TextView(this).apply {
            text = if (pdfCount > 0) {
                "Combined total: $totalPages pages (includes $pdfCount PDF notebook(s) — ink stays editable)"
            } else {
                "Combined total: $totalPages pages • Adjust order with ↑ / ↓"
            }
            textSize = 12f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (2 * dp).toInt() }
        })
        val btnCancel = TextView(this).apply {
            text = "Cancel"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
        }
        header.addView(titleCol)
        header.addView(btnCancel)
        root.addView(header)

        root.addView(View(this).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        // Scrollable Body
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }

        // 1. Merged Title
        body.addView(TextView(this).apply {
            text = "MERGED NOTEBOOK TITLE"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
        })
        val editTitle = EditText(this).apply {
            setText(defaultTitle)
            setSelection(defaultTitle.length)
            hint = "Merged notebook title"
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
        body.addView(editTitle)

        // 2. Interactive Merge Order List
        body.addView(TextView(this).apply {
            text = "MERGE ORDER (TOP TO BOTTOM)"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        })
        val orderContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        body.addView(orderContainer)

        fun rebuildOrderRows() {
            orderContainer.removeAllViews()
            for ((idx, nb) in orderedList.withIndex()) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_editorial_tile)
                    setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0) topMargin = (6 * dp).toInt()
                    }
                }
                val numPill = TextView(this).apply {
                    text = "${idx + 1}"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(white)
                    setBackgroundResource(R.drawable.bg_island_active)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()).apply {
                        marginEnd = (10 * dp).toInt()
                    }
                }
                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = (8 * dp).toInt()
                    }
                }
                infoCol.addView(TextView(this).apply {
                    text = nb.title
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                val kind = if (nb.isPdfNotebook) "PDF" else CustomTemplateStore.getDisplayLabel(this, nb.defaultTemplate, nb.defaultCustomTemplateId)
                infoCol.addView(TextView(this).apply {
                    text = "${nb.pageCount} page(s)  •  $kind"
                    textSize = 11f
                    setTextColor(muted)
                })
                val btnUp = TextView(this).apply {
                    text = "↑"
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    gravity = Gravity.CENTER
                    isEnabled = idx > 0
                    alpha = if (idx > 0) 1f else 0.3f
                    layoutParams = LinearLayout.LayoutParams((34 * dp).toInt(), (30 * dp).toInt()).apply {
                        marginEnd = (6 * dp).toInt()
                    }
                    setOnClickListener {
                        if (idx > 0) {
                            val item = orderedList.removeAt(idx)
                            orderedList.add(idx - 1, item)
                            rebuildOrderRows()
                        }
                    }
                }
                val btnDown = TextView(this).apply {
                    text = "↓"
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    gravity = Gravity.CENTER
                    isEnabled = idx < orderedList.lastIndex
                    alpha = if (idx < orderedList.lastIndex) 1f else 0.3f
                    layoutParams = LinearLayout.LayoutParams((34 * dp).toInt(), (30 * dp).toInt())
                    setOnClickListener {
                        if (idx < orderedList.lastIndex) {
                            val item = orderedList.removeAt(idx)
                            orderedList.add(idx + 1, item)
                            rebuildOrderRows()
                        }
                    }
                }
                row.addView(numPill)
                row.addView(infoCol)
                row.addView(btnUp)
                row.addView(btnDown)
                orderContainer.addView(row)
            }
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }

        // 3. Move Originals to Trash Toggle
        val trashRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }
        val trashCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        trashCol.addView(TextView(this).apply {
            text = "Move Originals to Trash"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        trashCol.addView(TextView(this).apply {
            text = "Keep OFF to preserve original notebooks; Trash recovers for 30 days"
            textSize = 11f
            setTextColor(muted)
        })
        val btnTrashToggle = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((64 * dp).toInt(), (32 * dp).toInt())
        }
        fun syncTrashToggle() {
            EditorialSheetHelper.styleTogglePill(btnTrashToggle, moveOriginalsToTrash)
        }
        btnTrashToggle.setOnClickListener {
            moveOriginalsToTrash = !moveOriginalsToTrash
            syncTrashToggle()
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }
        trashRow.addView(trashCol)
        trashRow.addView(btnTrashToggle)
        body.addView(trashRow)

        // 4. Destination Folder Picker
        body.addView(TextView(this).apply {
            text = "DESTINATION FOLDER"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        })
        val folderContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        body.addView(folderContainer)

        fun rebuildFolderRows() {
            folderContainer.removeAllViews()
            fun addRow(label: String, sub: String?, fId: String?, isCreate: Boolean = false) {
                val isSel = !isCreate && targetFolderId == fId
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(if (isSel) R.drawable.bg_island_active else R.drawable.bg_editorial_tile)
                    setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (folderContainer.childCount > 0) topMargin = (6 * dp).toInt()
                    }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = label
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isSel) white else black)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!sub.isNullOrBlank()) {
                    col.addView(TextView(this).apply {
                        text = sub
                        textSize = 11f
                        setTextColor(if (isSel) 0xFFDDDDDD.toInt() else muted)
                    })
                }
                row.addView(col)
                row.setOnClickListener {
                    if (isCreate) {
                        EditorialSheetHelper.buildInputSheetDialog(
                            activity = this,
                            title = "New Folder",
                            hint = "Folder name",
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                            confirmText = "Create",
                        ) { raw ->
                            val clean = raw.trim()
                            if (clean.isNotEmpty()) {
                                val created = repository.createFolder(clean)
                                currentFolders = repository.listFolders()
                                targetFolderId = created.id
                                rebuildFolderRows()
                            }
                        }.show()
                    } else {
                        targetFolderId = fId
                        rebuildFolderRows()
                    }
                }
                folderContainer.addView(row)
            }
            addRow("Library (Root)", "Top-level main screen", null)
            for (entry in FolderTreeHelper.flattenTreeForPicker(currentFolders)) {
                addRow(
                    FolderTreeHelper.formatIndentedLabel(entry),
                    "${entry.fullPath}  •  ${entry.folder.formatContentsSummary()}",
                    entry.folder.id,
                )
            }
            addRow("+ Create New Folder...", "Save merged notebook in a new folder", null, isCreate = true)
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }

        scroll.addView(body)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        root.addView(View(this).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        // Sticky Footer
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val btnConfirmMerge = TextView(this).apply {
            text = "Merge ${orderedList.size} Notebooks"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (11 * dp).toInt(), (22 * dp).toInt(), (11 * dp).toInt())
        }
        footer.addView(btnConfirmMerge)
        root.addView(footer)

        val dialog = EditorialSheetHelper.createSheetDialog(this, root, maxWidthDp = 560, widthFraction = 0.90f)
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnConfirmMerge.setOnClickListener {
            val chosenTitle = editTitle.text?.toString()?.trim().orEmpty().ifEmpty { defaultTitle }
            val orderedIds = orderedList.map { it.id }
            val chosenFolder = targetFolderId
            val trashOrig = moveOriginalsToTrash
            dialog.dismiss()
            executeBulkMerge(orderedIds, chosenTitle, chosenFolder, trashOrig)
        }

        syncTrashToggle()
        rebuildOrderRows()
        rebuildFolderRows()
        dialog.show()
    }

    private fun executeBulkMerge(
        orderedIds: List<String>,
        mergedTitle: String,
        targetFolderId: String?,
        moveOriginalsToTrash: Boolean,
    ) {
        setStatusBanner("Merging ${orderedIds.size} notebooks into \"$mergedTitle\"...")
        ioExecutor.execute {
            try {
                var lastUiMs = 0L
                val merged = repository.mergeNotebooks(
                    orderedSourceIds = orderedIds,
                    mergedTitle = mergedTitle,
                    targetFolderId = targetFolderId,
                    moveOriginalsToTrash = moveOriginalsToTrash,
                ) { donePages, totalPages ->
                    val now = System.currentTimeMillis()
                    if (donePages == 1 || donePages == totalPages || now - lastUiMs >= 200L) {
                        lastUiMs = now
                        val pct = (donePages * 100 / totalPages.coerceAtLeast(1)).coerceIn(0, 100)
                        mainHandler.post {
                            setStatusBanner("Merging page $donePages / $totalPages  ($pct%)...")
                        }
                    }
                }
                mainHandler.post {
                    setStatusBanner(null)
                    setBulkSelectMode(false)
                    reloadData()
                    Toast.makeText(
                        this,
                        "Merged into \"${merged.title}\" (${merged.pageCount} pages)!",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Merge failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showBulkExportPdfDialog(selected: List<NotebookRecord>) {
        val count = selected.size
        val defaultTreeUri = StorageSettings.getPdfExportFolderUri(this)
        val defaultLabel = StorageSettings.getPdfExportFolderLabel(this)
        val initialQuality = AppUiPrefs.getPdfExportQuality(this)

        ioExecutor.execute {
            val combinedStats = selected.flatMap { repository.getNotebookExportComplexity(it.id) }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                val actions = mutableListOf<EditorialSheetHelper.PdfExportAction>()
                actions += EditorialSheetHelper.PdfExportAction(
                    title = "Save All $count PDF(s) Locally (By Folder)",
                    subtitle = "$defaultLabel  •  Organized by notebook folders",
                    badge = "LOCAL",
                ) { q, _ ->
                    executeBulkExportPdfsToFolder(selected, defaultLabel, q)
                }
                actions += EditorialSheetHelper.PdfExportAction(
                    title = "Share All $count PDF(s)...",
                    subtitle = "Export and send all PDFs together via Drive, Email, or system share",
                ) { q, _ ->
                    executeBulkExportPdfsAndShare(selected, q)
                }
                actions += EditorialSheetHelper.PdfExportAction(
                    title = if (defaultTreeUri != null) "Change Default PDF Export Folder..." else "Choose Custom PDF Export Folder...",
                    subtitle = "Current: $defaultLabel",
                ) { _, _ ->
                    pickPdfExportFolderLauncher.launch(defaultTreeUri)
                }
                EditorialSheetHelper.buildPdfExportSheetDialog(
                    activity = this,
                    title = "Batch Export $count PDF(s)",
                    subtitle = "${combinedStats.size} total page(s)  •  Combined size estimate",
                    pageStats = combinedStats,
                    initialQuality = initialQuality,
                    onQualityChanged = { q -> AppUiPrefs.setPdfExportQuality(this, q) },
                    actions = actions,
                    closeText = "Cancel",
                ).show()
            }
        }
    }

    private fun executeBulkExportPdfsToFolder(
        selected: List<NotebookRecord>,
        folderLabel: String,
        quality: PdfExportQuality,
    ) {
        val total = selected.size
        val grandTotalPages = selected.sumOf { it.pageCount.coerceAtLeast(1) }.coerceAtLeast(1)
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = "Batch Export ($total PDFs)",
            subtitle = "${quality.label} (${quality.dpiLabel})  •  Saving to $folderLabel",
            totalPages = grandTotalPages,
            initialStatus = "Starting PDF 1 / $total...",
        )
        progress.dialog.show()
        ioExecutor.execute {
            var exported = 0
            var failed = 0
            var cancelled = false
            var pagesOffset = 0
            for ((idx, nb) in selected.withIndex()) {
                if (progress.isCancelled) {
                    cancelled = true
                    break
                }
                val labelStatus = "PDF ${idx + 1} / $total  •  \"${nb.title}\""
                progress.updateProgress(pagesOffset, grandTotalPages, labelStatus, force = true)
                val nbPages = nb.pageCount.coerceAtLeast(1)
                try {
                    NoteExporter.exportNotebookPdfToOrganizedFolder(
                        context = this,
                        repository = repository,
                        notebookId = nb.id,
                        notebookTitle = nb.title,
                        fallbackWidthPx = 1754,
                        fallbackHeightPx = 2480,
                        quality = quality,
                        isCancelled = { progress.isCancelled },
                        onProgress = { done, _ ->
                            progress.updateProgress(pagesOffset + done, grandTotalPages, labelStatus)
                        },
                    )
                    exported++
                    pagesOffset += nbPages
                } catch (_: NoteExporter.ExportCancelledException) {
                    cancelled = true
                    break
                } catch (t: Throwable) {
                    t.printStackTrace()
                    failed++
                    pagesOffset += nbPages
                }
            }
            mainHandler.post {
                progress.dismissSafely()
                setBulkSelectMode(false)
                val msg = when {
                    cancelled -> "Export cancelled ($exported of $total saved)"
                    failed > 0 -> "Saved $exported PDF(s) in $folderLabel ($failed failed)"
                    else -> "Saved all $exported PDF(s) (${quality.label}) in $folderLabel!"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun executeBulkExportPdfsAndShare(
        selected: List<NotebookRecord>,
        quality: PdfExportQuality,
    ) {
        val total = selected.size
        val grandTotalPages = selected.sumOf { it.pageCount.coerceAtLeast(1) }.coerceAtLeast(1)
        val progress = EditorialSheetHelper.buildExportProgressSheetDialog(
            activity = this,
            title = "Batch Export ($total PDFs)",
            subtitle = "${quality.label} (${quality.dpiLabel})  •  Preparing files to share",
            totalPages = grandTotalPages,
            initialStatus = "Starting PDF 1 / $total...",
        )
        progress.dialog.show()
        ioExecutor.execute {
            val exportedFiles = mutableListOf<File>()
            var cancelled = false
            var pagesOffset = 0
            for ((idx, nb) in selected.withIndex()) {
                if (progress.isCancelled) {
                    cancelled = true
                    break
                }
                val labelStatus = "PDF ${idx + 1} / $total  •  \"${nb.title}\""
                progress.updateProgress(pagesOffset, grandTotalPages, labelStatus, force = true)
                val nbPages = nb.pageCount.coerceAtLeast(1)
                try {
                    NoteExporter.exportNotebookPdf(
                        context = this,
                        repository = repository,
                        notebookId = nb.id,
                        notebookTitle = nb.title,
                        fallbackWidthPx = 1754,
                        fallbackHeightPx = 2480,
                        quality = quality,
                        isCancelled = { progress.isCancelled },
                        onProgress = { done, _ ->
                            progress.updateProgress(pagesOffset + done, grandTotalPages, labelStatus)
                        },
                    )?.let { exportedFiles += it }
                    pagesOffset += nbPages
                } catch (_: NoteExporter.ExportCancelledException) {
                    cancelled = true
                    break
                } catch (t: Throwable) {
                    t.printStackTrace()
                    pagesOffset += nbPages
                }
            }
            mainHandler.post {
                progress.dismissSafely()
                setBulkSelectMode(false)
                when {
                    cancelled -> Toast.makeText(this, "PDF export cancelled", Toast.LENGTH_SHORT).show()
                    exportedFiles.isEmpty() -> Toast.makeText(this, "Could not export selected PDFs", Toast.LENGTH_LONG).show()
                    else -> shareMultiplePdfFilesSystemChooser(exportedFiles)
                }
            }
        }
    }

    private fun showBulkMoreSheet(
        selectedFolders: List<FolderRecord>,
        selectedNotebooks: List<NotebookRecord>,
    ) {
        val effective = resolveEffectiveNotebooksForBulk(selectedFolders, selectedNotebooks)
        val count = effective.size
        val ids = effective.map { it.id }
        val nonPdfCount = effective.count { !it.isPdfNotebook }
        val hasCustomSyncFolder = StorageSettings.getNotebookFolderUri(this) != null
        val label = formatBulkItemsLabel(selectedFolders.size, selectedNotebooks.size)

        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()

        if (selectedFolders.size == 1 && selectedNotebooks.isEmpty()) {
            val f = selectedFolders.first()
            actions += EditorialSheetHelper.SheetAction(
                title = "Rename Folder",
                subtitle = f.name,
            ) {
                setBulkSelectMode(false)
                showRenameFolderDialog(f)
            }
            actions += EditorialSheetHelper.SheetAction(
                title = "New Subfolder Inside",
                subtitle = "Create a subfolder inside \"${f.name}\"",
            ) {
                setBulkSelectMode(false)
                showCreateFolderDialog(parentFolder = f)
            }
        }

        if (selectedNotebooks.isNotEmpty()) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Duplicate Selected Notebook(s)",
                subtitle = "Create independent copies of ${selectedNotebooks.size} selected notebook(s)",
            ) { executeBulkDuplicate(selectedNotebooks) }
        }

        if (nonPdfCount > 0) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Change Template (All Pages)",
                subtitle = "Apply Grid, Ruled, Blank, or Cornell across all pages of $nonPdfCount notebook(s)",
            ) { showBulkTemplatePickerDialog(effective) }
        }

        if (count > 0) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Change Page Flow",
                subtitle = "Switch all $count notebook(s) between Paged A4 and Infinite Scroll A4",
            ) {
                EditorialSheetHelper.buildActionSheetDialog(
                    activity = this,
                    title = "Page Flow for $count Notebook(s)",
                    subtitle = "Choose reading & writing flow",
                    actions = listOf(
                        EditorialSheetHelper.SheetAction(
                            title = "Paged A4",
                            subtitle = "Classic page-by-page swipe navigation",
                        ) {
                            repository.updateScrollModeForNotebooks(ids, NotebookScrollMode.PAGED)
                            setBulkSelectMode(false)
                            reloadData()
                            Toast.makeText(this, "Switched $count notebook(s) to Paged A4", Toast.LENGTH_SHORT).show()
                        },
                        EditorialSheetHelper.SheetAction(
                            title = "Infinite Scroll A4",
                            subtitle = "Continuous vertical A4 scroll across all pages",
                        ) {
                            repository.updateScrollModeForNotebooks(ids, NotebookScrollMode.CONTINUOUS)
                            setBulkSelectMode(false)
                            reloadData()
                            Toast.makeText(this, "Switched $count notebook(s) to Infinite Scroll A4", Toast.LENGTH_SHORT).show()
                        },
                    ),
                    closeText = "Cancel",
                ).show()
            }
        }

        if (hasCustomSyncFolder && count > 0) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Sync to Backup Folder Now",
                subtitle = "Export updated .notesalt files for $count notebook(s) to ${StorageSettings.getNotebookFolderLabel(this)}",
            ) {
                setStatusBanner("Syncing $count notebook(s) to backup folder...")
                ioExecutor.execute {
                    var synced = 0
                    for ((idx, nb) in effective.withIndex()) {
                        mainHandler.post {
                            setStatusBanner("Syncing ${idx + 1} / $count  •  \"${nb.title}\"...")
                        }
                        if (runCatching { repository.syncNotebookToCustomFolder(nb.id) }.getOrDefault(false)) {
                            synced++
                        }
                    }
                    mainHandler.post {
                        setStatusBanner(null)
                        setBulkSelectMode(false)
                        Toast.makeText(this, "Synced $synced notebook(s) to backup folder!", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        if (actions.isEmpty()) {
            Toast.makeText(this, "Selected folder(s) contain no notebooks for batch edits — use Move or Delete", Toast.LENGTH_SHORT).show()
            return
        }

        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "More Bulk Actions ($label)",
            subtitle = if (selectedFolders.isNotEmpty() && count > 0) {
                "Includes $count notebook(s) across selected folders"
            } else {
                "Apply batch operations to selected items"
            },
            actions = actions,
            closeText = "Close",
        ).show()
    }

    private fun executeBulkDuplicate(selected: List<NotebookRecord>) {
        val total = selected.size
        setStatusBanner("Duplicating 1 / $total...")
        ioExecutor.execute {
            var created = 0
            for ((idx, nb) in selected.withIndex()) {
                mainHandler.post {
                    setStatusBanner("Duplicating ${idx + 1} / $total  •  \"${nb.title}\"...")
                }
                if (runCatching { repository.duplicateNotebook(nb.id) }.getOrNull() != null) {
                    created++
                }
            }
            mainHandler.post {
                setStatusBanner(null)
                setBulkSelectMode(false)
                reloadData()
                Toast.makeText(this, "Duplicated $created notebook(s)!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showBulkTemplatePickerDialog(selected: List<NotebookRecord>) {
        val dp = resources.displayMetrics.density
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        val ids = selected.map { it.id }
        var chosenTemplate = selected.firstOrNull { !it.isPdfNotebook }?.defaultTemplate ?: PageTemplate.MEDIUM_GRID

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        root.addView(TextView(this).apply {
            text = "Change Template (${selected.size} Notebook(s))"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        root.addView(TextView(this).apply {
            text = "Applies the chosen paper template to every non-PDF page across all selected notebooks"
            textSize = 12f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (4 * dp).toInt() }
        })

        val hScroll = android.widget.HorizontalScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        }
        val cardsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hScroll.addView(cardsRow)
        root.addView(hScroll)

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (18 * dp).toInt() }
        }
        val btnCancel = TextView(this).apply {
            text = "Cancel"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = (10 * dp).toInt() }
        }
        val btnApply = TextView(this).apply {
            text = "Apply \"${chosenTemplate.label}\""
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
        }
        footer.addView(btnCancel)
        footer.addView(btnApply)
        root.addView(footer)

        var chosenCustomTemplateId: String? = null
        var chosenDisplayLabel = chosenTemplate.label

        fun rebuildBulkTemplates() {
            EditorialSheetHelper.populateTemplatePicker(
                inflater = layoutInflater,
                container = cardsRow,
                initialSelection = chosenTemplate,
                initialCustomTemplateId = chosenCustomTemplateId,
                onCustomSelected = { rec ->
                    chosenCustomTemplateId = rec.id
                    chosenDisplayLabel = rec.name
                    btnApply.text = "Apply \"${rec.name}\""
                    EditorialSheetHelper.invalidateSheetOnEink(root)
                },
                onImportRequested = {
                    launchImportCustomTemplate { rec ->
                        chosenCustomTemplateId = rec.id
                        chosenDisplayLabel = rec.name
                        btnApply.text = "Apply \"${rec.name}\""
                        rebuildBulkTemplates()
                        EditorialSheetHelper.invalidateSheetOnEink(root)
                    }
                },
            ) { tpl ->
                chosenTemplate = tpl
                chosenCustomTemplateId = null
                chosenDisplayLabel = tpl.label
                btnApply.text = "Apply \"${tpl.label}\""
                EditorialSheetHelper.invalidateSheetOnEink(root)
            }
        }
        rebuildBulkTemplates()

        val dialog = EditorialSheetHelper.createSheetDialog(this, root, maxWidthDp = 540, widthFraction = 0.88f)
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnApply.setOnClickListener {
            dialog.dismiss()
            val applyCustomId = chosenCustomTemplateId
            val applyLabel = chosenDisplayLabel
            ioExecutor.execute {
                val updatedPages = repository.updateTemplateForNotebooks(ids, chosenTemplate, applyCustomId)
                for (id in ids) {
                    NotebookThumbnailCache.invalidateNotebook(this, id)
                }
                mainHandler.post {
                    setBulkSelectMode(false)
                    reloadData()
                    Toast.makeText(
                        this,
                        "Applied \"$applyLabel\" to $updatedPages page(s)!",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
        dialog.show()
    }

    private fun showRenameNotebookDialog(notebook: NotebookRecord) {
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "Rename Notebook",
            initialText = notebook.title,
            hint = "Notebook title",
            confirmText = "Save",
        ) { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                repository.renameNotebook(notebook.id, trimmed)
                reloadData()
            }
        }.show()
    }

    private fun showMoveNotebookDialog(notebook: NotebookRecord) {
        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()
        actions += EditorialSheetHelper.SheetAction(
            title = "Library (Root)",
            selected = notebook.folderId == null,
            badge = if (notebook.folderId == null) "CURRENT" else null,
        ) {
            repository.moveNotebookToFolder(notebook.id, null)
            reloadData()
        }
        for (entry in FolderTreeHelper.flattenTreeForPicker(allFolders)) {
            val f = entry.folder
            val isCurrent = notebook.folderId == f.id
            actions += EditorialSheetHelper.SheetAction(
                title = FolderTreeHelper.formatIndentedLabel(entry),
                subtitle = "${entry.fullPath}  •  ${f.formatContentsSummary()}",
                selected = isCurrent,
                badge = if (isCurrent) "CURRENT" else null,
            ) {
                repository.moveNotebookToFolder(notebook.id, f.id)
                reloadData()
            }
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Move to Folder",
            subtitle = notebook.title,
            actions = actions,
            closeText = "Cancel",
        ).show()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private inner class LibraryGridAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int {
            val isFolder = entries[position] is GridEntry.FolderEntry
            return when (currentViewMode) {
                LibraryViewMode.LARGE_GRID -> if (isFolder) TYPE_FOLDER_LARGE else TYPE_NOTEBOOK_LARGE
                LibraryViewMode.COMPACT_GRID -> if (isFolder) TYPE_FOLDER_COMPACT else TYPE_NOTEBOOK_COMPACT
                LibraryViewMode.LIST -> if (isFolder) TYPE_FOLDER_ROW else TYPE_NOTEBOOK_ROW
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                TYPE_FOLDER_LARGE -> {
                    val b = ItemFolderCardBinding.inflate(inflater, parent, false)
                    FolderVH(b.root, b.folderBodyFrame, b.folderSelectBadge, b.folderCountPill, b.folderTitle, b.folderSubtitle, b.folderMenuBtn)
                }
                TYPE_FOLDER_COMPACT -> {
                    val b = ItemFolderCardCompactBinding.inflate(inflater, parent, false)
                    FolderVH(b.root, b.folderBodyFrame, b.folderSelectBadge, b.folderCountPill, b.folderTitle, b.folderSubtitle, b.folderMenuBtn)
                }
                TYPE_FOLDER_ROW -> {
                    val b = ItemFolderRowBinding.inflate(inflater, parent, false)
                    FolderVH(b.root, b.folderBodyFrame, b.folderSelectBadge, b.folderCountPill, b.folderTitle, b.folderSubtitle, b.folderMenuBtn)
                }
                TYPE_NOTEBOOK_COMPACT -> {
                    val b = ItemNotebookCardCompactBinding.inflate(inflater, parent, false)
                    NotebookVH(b.root, b.notebookCoverFrame, b.notebookThumb, b.notebookPdfBadge, b.notebookSelectBadge, b.notebookPageBadge, b.notebookTitle, b.notebookMeta, b.notebookSyncIcon, b.notebookMenuBtn)
                }
                TYPE_NOTEBOOK_ROW -> {
                    val b = ItemNotebookRowBinding.inflate(inflater, parent, false)
                    NotebookVH(b.root, b.notebookCoverFrame, b.notebookThumb, b.notebookPdfBadge, b.notebookSelectBadge, b.notebookPageBadge, b.notebookTitle, b.notebookMeta, b.notebookSyncIcon, b.notebookMenuBtn)
                }
                else -> {
                    val b = ItemNotebookCardBinding.inflate(inflater, parent, false)
                    NotebookVH(b.root, b.notebookCoverFrame, b.notebookThumb, b.notebookPdfBadge, b.notebookSelectBadge, b.notebookPageBadge, b.notebookTitle, b.notebookMeta, b.notebookSyncIcon, b.notebookMenuBtn)
                }
            }
        }

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val entry = entries[position]) {
                is GridEntry.FolderEntry -> {
                    val h = holder as FolderVH
                    val f = entry.folder
                    val summary = f.formatContentsSummary()
                    h.countPill.text = summary
                    h.title.text = f.name
                    h.subtitle.text = if (currentViewMode == LibraryViewMode.LIST) "Folder" else "Folder  •  $summary"
                    h.itemView.alpha = 1f

                    val black = ContextCompat.getColor(this@LibraryActivity, R.color.black)
                    val white = ContextCompat.getColor(this@LibraryActivity, R.color.white)
                    if (isBulkSelectMode) {
                        val isSelected = selectedFolderIds.contains(f.id)
                        h.selectBadge.visibility = View.VISIBLE
                        h.menuBtn.visibility = View.GONE
                        if (isSelected) {
                            h.selectBadge.text = "\u2713"
                            h.selectBadge.setBackgroundResource(R.drawable.bg_island_active)
                            h.selectBadge.setTextColor(white)
                        } else {
                            h.selectBadge.text = ""
                            h.selectBadge.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                            h.selectBadge.setTextColor(black)
                        }
                        if (currentViewMode == LibraryViewMode.LIST) {
                            h.itemView.setBackgroundResource(
                                if (isSelected) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_tile,
                            )
                            h.bodyFrame.setBackgroundResource(R.drawable.bg_editorial_folder_body)
                        } else {
                            h.bodyFrame.setBackgroundResource(
                                if (isSelected) R.drawable.bg_editorial_folder_body_selected else R.drawable.bg_editorial_folder_body,
                            )
                        }
                        h.itemView.setOnClickListener { toggleFolderSelection(f.id) }
                        h.itemView.setOnLongClickListener(null)
                    } else {
                        h.selectBadge.visibility = View.GONE
                        h.menuBtn.visibility = View.VISIBLE
                        if (currentViewMode == LibraryViewMode.LIST) {
                            h.itemView.setBackgroundResource(R.drawable.bg_editorial_tile)
                        }
                        h.bodyFrame.setBackgroundResource(R.drawable.bg_editorial_folder_body)
                        h.itemView.setOnClickListener { openFolder(f) }
                        h.itemView.setOnLongClickListener {
                            enterBulkSelectWithFolder(f.id)
                            true
                        }
                    }
                    h.menuBtn.setOnClickListener {
                        if (!isBulkSelectMode) showFolderMenu(f)
                    }
                }
                is GridEntry.NotebookEntry -> {
                    val h = holder as NotebookVH
                    val nb = entry.notebook

                    h.title.text = nb.title
                    h.pdfBadge.visibility = if (nb.isPdfNotebook) View.VISIBLE else View.GONE
                    h.pageBadge.text = if (nb.isContinuousScroll) "${nb.pageCount}p ∞" else "${nb.pageCount}p"
                    val kind = if (nb.isPdfNotebook) "PDF" else CustomTemplateStore.getDisplayLabel(this@LibraryActivity, nb.defaultTemplate, nb.defaultCustomTemplateId)
                    h.meta.text = "$kind  •  ${dateFormat.format(Date(nb.updatedAt))}"

                    h.coverFrame.clipToOutline = true
                    val cacheKey = NotebookThumbnailCache.buildNotebookKey(nb)
                    h.thumb.tag = cacheKey
                    val cached = NotebookThumbnailCache.getCached(cacheKey)
                    if (cached != null) {
                        h.thumb.setImageBitmap(cached)
                    } else {
                        h.thumb.setImageDrawable(null)
                        h.thumb.setBackgroundColor(Color.WHITE)
                        NotebookThumbnailCache.loadNotebookCoverAsync(
                            context = this@LibraryActivity,
                            repository = repository,
                            notebook = nb,
                            isStillNeeded = { h.thumb.tag == cacheKey },
                        ) { loadedKey, bmp ->
                            if (h.thumb.tag == loadedKey && bmp != null && !bmp.isRecycled) {
                                h.thumb.setImageBitmap(bmp)
                            }
                        }
                    }

                    val black = ContextCompat.getColor(this@LibraryActivity, R.color.black)
                    val white = ContextCompat.getColor(this@LibraryActivity, R.color.white)
                    if (isBulkSelectMode) {
                        val orderNum = BulkNotebookPlanner.selectionOrderNumber(selectedNotebookIds, nb.id)
                        val isSelected = orderNum > 0
                        h.selectBadge.visibility = View.VISIBLE
                        h.syncIcon.visibility = View.GONE
                        h.menuBtn.visibility = View.GONE
                        if (isSelected) {
                            h.selectBadge.text = orderNum.toString()
                            h.selectBadge.setBackgroundResource(R.drawable.bg_island_active)
                            h.selectBadge.setTextColor(white)
                        } else {
                            h.selectBadge.text = ""
                            h.selectBadge.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                            h.selectBadge.setTextColor(black)
                        }
                        if (currentViewMode == LibraryViewMode.LIST) {
                            h.itemView.setBackgroundResource(
                                if (isSelected) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_tile,
                            )
                            h.coverFrame.setBackgroundResource(R.drawable.bg_editorial_thumb)
                        } else {
                            h.coverFrame.setBackgroundResource(
                                if (isSelected) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_thumb,
                            )
                        }
                        h.itemView.setOnClickListener { toggleNotebookSelection(nb.id) }
                        h.itemView.setOnLongClickListener(null)
                    } else {
                        h.selectBadge.visibility = View.GONE
                        h.syncIcon.visibility = if (nb.id in syncedNotebookIds) View.VISIBLE else View.GONE
                        h.menuBtn.visibility = View.VISIBLE
                        if (currentViewMode == LibraryViewMode.LIST) {
                            h.itemView.setBackgroundResource(R.drawable.bg_editorial_tile)
                        }
                        h.coverFrame.setBackgroundResource(R.drawable.bg_editorial_thumb)
                        h.itemView.setOnClickListener { openNotebook(nb) }
                        h.itemView.setOnLongClickListener {
                            enterBulkSelectWith(nb.id)
                            true
                        }
                    }
                    h.menuBtn.setOnClickListener {
                        if (!isBulkSelectMode) showNotebookMenu(nb)
                    }
                }
            }
        }

        inner class FolderVH(
            root: View,
            val bodyFrame: FrameLayout,
            val selectBadge: TextView,
            val countPill: TextView,
            val title: TextView,
            val subtitle: TextView,
            val menuBtn: ImageButton,
        ) : RecyclerView.ViewHolder(root)

        inner class NotebookVH(
            root: View,
            val coverFrame: FrameLayout,
            val thumb: ImageView,
            val pdfBadge: TextView,
            val selectBadge: TextView,
            val pageBadge: TextView,
            val title: TextView,
            val meta: TextView,
            val syncIcon: ImageView,
            val menuBtn: ImageButton,
        ) : RecyclerView.ViewHolder(root)
    }

    companion object {
        private const val TYPE_FOLDER_LARGE = 0
        private const val TYPE_NOTEBOOK_LARGE = 1
        private const val TYPE_FOLDER_COMPACT = 2
        private const val TYPE_NOTEBOOK_COMPACT = 3
        private const val TYPE_FOLDER_ROW = 4
        private const val TYPE_NOTEBOOK_ROW = 5
    }
}
