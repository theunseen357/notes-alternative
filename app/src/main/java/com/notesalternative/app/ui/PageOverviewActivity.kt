package com.notesalternative.app.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.notesalternative.app.R
import com.notesalternative.app.data.AppUiPrefs
import com.notesalternative.app.data.CustomTemplateStore
import com.notesalternative.app.data.HandwritingOcrEngine
import com.notesalternative.app.data.NoteRepository
import com.notesalternative.app.data.NotebookThumbnailCache
import com.notesalternative.app.data.PdfTextSearchEngine
import com.notesalternative.app.databinding.ActivityPageOverviewBinding
import com.notesalternative.app.databinding.ItemPageOverviewCardBinding
import com.notesalternative.app.model.NotebookRecord
import com.notesalternative.app.model.PageHeadingRecord
import com.notesalternative.app.model.PageOutlineHelper
import com.notesalternative.app.model.PagePreviewGeometry
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full-screen Boox-style Page Thumbnails Overview with:
 *  - Live handwriting / PDF page previews
 *  - Long-press Drag-and-Drop page reordering
 *  - 2 / 3 / 4 column grid density switcher
 *  - Multi-select batch Delete / Duplicate
 *  - Per-page overflow menu (Insert Before / After, Duplicate, Move To Position, Delete)
 *  - Quick "Go to note page (X/Y)" jump dialog
 */
class PageOverviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPageOverviewBinding
    private lateinit var repository: NoteRepository

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var notebook: NotebookRecord? = null
    private var pages: MutableList<PageRecord> = mutableListOf()
    private var currentPageId: String? = null
    private var pagesModified: Boolean = false

    private var spanCount: Int = 4
    private var editorWidthPx: Int = 0
    private var editorHeightPx: Int = 0
    private var multiSelectMode: Boolean = false
    private val selectedPageIds = LinkedHashSet<String>()

    private enum class OverviewTab {
        THUMBNAILS,
        OUTLINE,
        BOOKMARKS,
        SEARCH,
    }

    private sealed class OutlineRow {
        data class Heading(val entry: PageOutlineHelper.OutlineEntry) : OutlineRow()
        data class Bookmark(val page: PageRecord) : OutlineRow()
    }

    private var activeTab: OverviewTab = OverviewTab.THUMBNAILS
    private var pdfOutlineRaw: List<PageOutlineHelper.PdfOutlineRawItem> = emptyList()
    private var headings: MutableList<PageHeadingRecord> = mutableListOf()
    private var outlineRows: List<OutlineRow> = emptyList()
    private var lastSearchQuery: String = ""
    private var searchResults: List<PdfTextSearchEngine.SearchHit> = emptyList()
    private var mergedSearchHits: List<PdfTextSearchEngine.SearchHit> = emptyList()
    private var searchInFlight: Boolean = false
    private val searchGeneration = AtomicInteger(0)
    private var handwritingModelStatus: HandwritingOcrEngine.ModelStatus? = null
    private var handwritingDownloadInFlight: Boolean = false
    private var handwritingDownloadMessage: String = ""
    private var lastHandwritingOcrError: String? = null
    private var lastHandwritingIndexedLines: Int = 0

    private val adapter = PageOverviewAdapter()
    private val outlineListAdapter = OutlineListAdapter()
    private val searchGridAdapter = SearchGridAdapter()
    private var dragDirty = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppUiPrefs.wrapContextForUiScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPageOverviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        FullscreenHelper.applyFullscreen(this)

        repository = NoteRepository.getInstance(this)
        val notebookId = intent.getStringExtra(EXTRA_NOTEBOOK_ID)
        val initialIdx = intent.getIntExtra(EXTRA_CURRENT_PAGE_INDEX, 0)
        val intentEditorW = intent.getIntExtra(EXTRA_EDITOR_WIDTH_PX, 0)
        val intentEditorH = intent.getIntExtra(EXTRA_EDITOR_HEIGHT_PX, 0)
        if (intentEditorW > 0 && intentEditorH > 0) {
            editorWidthPx = intentEditorW
            editorHeightPx = intentEditorH
        } else {
            val (measuredW, measuredH) = AppUiPrefs.getLastMeasuredCanvasSizePx(this)
            editorWidthPx = measuredW
            editorHeightPx = measuredH
        }

        val nb = notebookId?.let { repository.getNotebook(it) }
        if (nb == null) {
            finish()
            return
        }
        notebook = nb
        pages = repository.listPages(nb.id).toMutableList()
        headings = repository.listNotebookHeadings(nb.id).toMutableList()
        currentPageId = pages.getOrNull(initialIdx.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))?.id

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        spanCount = prefs.getInt(KEY_GRID_SPAN, 4).coerceIn(2, 4)

        binding.txtOverviewTitle.text = nb.title
        binding.overviewGrid.layoutManager = GridLayoutManager(this, spanCount)
        binding.overviewGrid.adapter = adapter
        attachDragAndDropHelper()

        binding.overviewOutlineList.layoutManager = LinearLayoutManager(this)
        binding.overviewOutlineList.adapter = outlineListAdapter

        binding.overviewSearchGrid.layoutManager = GridLayoutManager(this, 2)
        binding.overviewSearchGrid.adapter = searchGridAdapter

        binding.tabOverviewThumbnails.setOnClickListener { switchTab(OverviewTab.THUMBNAILS) }
        binding.tabOverviewOutline.setOnClickListener { switchTab(OverviewTab.OUTLINE) }
        binding.tabOverviewBookmarks.setOnClickListener { switchTab(OverviewTab.BOOKMARKS) }
        binding.tabOverviewSearch.setOnClickListener { switchTab(OverviewTab.SEARCH) }
        binding.btnOverviewRunSearch.setOnClickListener { triggerNotebookSearch() }
        binding.btnHandwritingOcrAction.setOnClickListener { handleHandwritingOcrActionTap() }
        binding.btnOverviewClearSearch.setOnClickListener {
            binding.inputOverviewSearch.setText("")
            lastSearchQuery = ""
            searchResults = emptyList()
            mergedSearchHits = emptyList()
            searchInFlight = false
            searchGeneration.incrementAndGet()
            binding.btnOverviewClearSearch.visibility = View.GONE
            syncTabsAndContent(invalidateEink = true)
        }
        binding.inputOverviewSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                triggerNotebookSearch()
                true
            } else {
                false
            }
        }
        binding.btnNameCurrentPage.setOnClickListener {
            showEditPageTitleDialog(currentPageIndex())
        }

        binding.btnOverviewBack.setOnClickListener { finishWithCurrentResult() }
        binding.btnOverviewAdd.setOnClickListener { addNewPageAtEnd() }
        binding.btnOverviewMultiselect.setOnClickListener {
            if (activeTab != OverviewTab.THUMBNAILS) {
                switchTab(OverviewTab.THUMBNAILS)
            }
            toggleMultiSelectMode(!multiSelectMode)
        }
        binding.txtGotoPage.setOnClickListener { showGoToPageDialog() }

        binding.btnGrid2.setOnClickListener { setGridSpan(2) }
        binding.btnGrid3.setOnClickListener { setGridSpan(3) }
        binding.btnGrid4.setOnClickListener { setGridSpan(4) }

        binding.btnSelectAll.setOnClickListener {
            if (selectedPageIds.size == pages.size) {
                selectedPageIds.clear()
            } else {
                selectedPageIds.clear()
                selectedPageIds.addAll(pages.map { it.id })
            }
            syncMultiSelectUi()
            adapter.notifyDataSetChanged()
            refreshScreenOnEink()
        }
        binding.btnBatchDuplicate.setOnClickListener { batchDuplicateSelected() }
        binding.btnBatchDelete.setOnClickListener { batchDeleteSelected() }
        binding.btnMultiselectDone.setOnClickListener { toggleMultiSelectMode(false) }

        activeTab = when (intent.getStringExtra(EXTRA_INITIAL_TAB)) {
            TAB_OUTLINE -> OverviewTab.OUTLINE
            TAB_BOOKMARKS -> OverviewTab.BOOKMARKS
            TAB_SEARCH -> OverviewTab.SEARCH
            else -> OverviewTab.THUMBNAILS
        }

        syncGridButtonsUi()
        syncHeaderCounter()
        syncTabsAndContent(invalidateEink = false)
        refreshHandwritingModelStatusAsync()

        val scrollIdx = currentPageIndex()
        if (scrollIdx in pages.indices) {
            binding.overviewGrid.scrollToPosition(scrollIdx)
        }

        if (nb.isPdfNotebook && !nb.pdfPath.isNullOrBlank()) {
            val pdfFile = File(nb.pdfPath)
            ioExecutor.execute {
                val parsed = PageOutlineHelper.parsePdfOutline(pdfFile)
                if (parsed.isNotEmpty()) {
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            pdfOutlineRaw = parsed
                            syncTabsAndContent(invalidateEink = true)
                        }
                    }
                }
            }
        }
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
        ioExecutor.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (multiSelectMode) {
            toggleMultiSelectMode(false)
        } else {
            finishWithCurrentResult()
        }
    }

    private fun currentPageIndex(): Int {
        val id = currentPageId ?: return 0
        return pages.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: 0
    }

    private fun finishWithSelectedPage(index: Int, anchorY: Float = -1f) {
        val data = Intent()
            .putExtra(RESULT_SELECTED_PAGE_INDEX, index.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
            .putExtra(RESULT_PAGES_MODIFIED, pagesModified)
        if (anchorY >= 0f) {
            data.putExtra(RESULT_TARGET_ANCHOR_Y, anchorY)
        }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    private fun finishWithCurrentResult() {
        finishWithSelectedPage(currentPageIndex())
    }

    private fun setGridSpan(newSpan: Int) {
        if (spanCount == newSpan) return
        spanCount = newSpan.coerceIn(2, 4)
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_GRID_SPAN, spanCount)
            .apply()
        (binding.overviewGrid.layoutManager as? GridLayoutManager)?.spanCount = spanCount
        syncGridButtonsUi()
        adapter.notifyDataSetChanged()
        refreshScreenOnEink()
    }

    private fun syncGridButtonsUi() {
        styleGridButton(binding.btnGrid2, binding.iconGrid2, spanCount == 2)
        styleGridButton(binding.btnGrid3, binding.iconGrid3, spanCount == 3)
        styleGridButton(binding.btnGrid4, binding.iconGrid4, spanCount == 4)
    }

    private fun styleGridButton(container: FrameLayout, icon: ImageView, selected: Boolean) {
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)
        container.setBackgroundResource(if (selected) R.drawable.bg_island_active else android.R.color.transparent)
        icon.setColorFilter(if (selected) white else muted)
    }

    private fun syncHeaderCounter() {
        val total = pages.size.coerceAtLeast(1)
        val cur = (currentPageIndex() + 1).coerceIn(1, total)
        binding.txtGotoPage.text = "Go to note page ($cur/$total)"
        syncTabCountLabels()
    }

    private fun syncTabCountLabels() {
        val outlineCount = PageOutlineHelper.buildOutlineEntries(pages, pdfOutlineRaw, headings).size
        val bookmarkCount = PageOutlineHelper.buildBookmarkedPages(pages).size
        binding.tabOverviewThumbnails.text = "Thumbnails (${pages.size})"
        binding.tabOverviewOutline.text = if (outlineCount > 0) "Outline ($outlineCount)" else "Outline"
        binding.tabOverviewBookmarks.text = if (bookmarkCount > 0) "★ Bookmarks ($bookmarkCount)" else "★ Bookmarks"
    }

    private fun switchTab(next: OverviewTab) {
        if (activeTab == next) return
        if (next != OverviewTab.THUMBNAILS && multiSelectMode) {
            toggleMultiSelectMode(false)
        }
        activeTab = next
        syncTabsAndContent(invalidateEink = true)
    }

    private fun syncTabsAndContent(invalidateEink: Boolean) {
        val outlineEntries = PageOutlineHelper.buildOutlineEntries(pages, pdfOutlineRaw, headings)
        val bookmarkedPages = PageOutlineHelper.buildBookmarkedPages(pages)

        binding.tabOverviewThumbnails.text = "Thumbnails (${pages.size})"
        binding.tabOverviewOutline.text = if (outlineEntries.isNotEmpty()) {
            "Outline (${outlineEntries.size})"
        } else {
            "Outline"
        }
        binding.tabOverviewBookmarks.text = if (bookmarkedPages.isNotEmpty()) {
            "★ Bookmarks (${bookmarkedPages.size})"
        } else {
            "★ Bookmarks"
        }

        EditorialSheetHelper.styleSegment(binding.tabOverviewThumbnails, activeTab == OverviewTab.THUMBNAILS)
        EditorialSheetHelper.styleSegment(binding.tabOverviewOutline, activeTab == OverviewTab.OUTLINE)
        EditorialSheetHelper.styleSegment(binding.tabOverviewBookmarks, activeTab == OverviewTab.BOOKMARKS)
        EditorialSheetHelper.styleSegment(binding.tabOverviewSearch, activeTab == OverviewTab.SEARCH)

        when (activeTab) {
            OverviewTab.THUMBNAILS -> {
                binding.outlineSubBar.visibility = View.GONE
                binding.searchSubBar.visibility = View.GONE
                binding.normalSubBar.visibility = if (multiSelectMode) View.GONE else View.VISIBLE
                binding.multiselectSubBar.visibility = if (multiSelectMode) View.VISIBLE else View.GONE
                binding.overviewGrid.visibility = View.VISIBLE
                binding.overviewOutlineList.visibility = View.GONE
                binding.overviewSearchGrid.visibility = View.GONE
                binding.overviewEmptyState.visibility = View.GONE
            }
            OverviewTab.OUTLINE -> {
                binding.normalSubBar.visibility = View.GONE
                binding.multiselectSubBar.visibility = View.GONE
                binding.searchSubBar.visibility = View.GONE
                binding.outlineSubBar.visibility = View.VISIBLE
                binding.btnNameCurrentPage.visibility = View.VISIBLE
                binding.overviewGrid.visibility = View.GONE
                binding.overviewSearchGrid.visibility = View.GONE
                outlineRows = outlineEntries.map { OutlineRow.Heading(it) }
                outlineListAdapter.notifyDataSetChanged()
                if (outlineRows.isEmpty()) {
                    binding.txtOutlineSummary.text = "Name pages, Lasso handwritten headings, or open a PDF TOC"
                    binding.overviewOutlineList.visibility = View.GONE
                    binding.overviewEmptyState.visibility = View.VISIBLE
                    binding.txtOverviewEmptyTitle.text = "No Outline Entries Yet"
                    binding.txtOverviewEmptySub.text =
                        "Tap '+ Name Page' above, or circle handwritten titles with Lasso and tap 'Outline' to build your Table of Contents."
                } else {
                    val pdfCount = outlineEntries.count { it.source == PageOutlineHelper.OutlineSource.PDF_OUTLINE }
                    val inkCount = outlineEntries.count { it.source == PageOutlineHelper.OutlineSource.HANDWRITTEN_HEADING }
                    val titleCount = outlineEntries.size - pdfCount - inkCount
                    val parts = mutableListOf<String>()
                    if (titleCount > 0) parts += "$titleCount ${if (titleCount == 1) "page title" else "page titles"}"
                    if (inkCount > 0) parts += "$inkCount ink ${if (inkCount == 1) "heading" else "headings"}"
                    if (pdfCount > 0) parts += "$pdfCount PDF ${if (pdfCount == 1) "chapter" else "chapters"}"
                    binding.txtOutlineSummary.text = "${parts.joinToString("  •  ")}  •  Hold to edit"
                    binding.overviewOutlineList.visibility = View.VISIBLE
                    binding.overviewEmptyState.visibility = View.GONE
                }
            }
            OverviewTab.BOOKMARKS -> {
                binding.normalSubBar.visibility = View.GONE
                binding.multiselectSubBar.visibility = View.GONE
                binding.searchSubBar.visibility = View.GONE
                binding.outlineSubBar.visibility = View.VISIBLE
                binding.btnNameCurrentPage.visibility = View.GONE
                binding.overviewGrid.visibility = View.GONE
                binding.overviewSearchGrid.visibility = View.GONE
                outlineRows = bookmarkedPages.map { OutlineRow.Bookmark(it) }
                outlineListAdapter.notifyDataSetChanged()
                if (outlineRows.isEmpty()) {
                    binding.txtOutlineSummary.text = "Star important pages for quick revision"
                    binding.overviewOutlineList.visibility = View.GONE
                    binding.overviewEmptyState.visibility = View.VISIBLE
                    binding.txtOverviewEmptyTitle.text = "No Bookmarked Pages"
                    binding.txtOverviewEmptySub.text =
                        "Tap ☆ on any page thumbnail or long-press the page counter in the editor to bookmark key pages."
                } else {
                    binding.txtOutlineSummary.text =
                        "${bookmarkedPages.size} starred ${if (bookmarkedPages.size == 1) "page" else "pages"}  •  Tap to jump"
                    binding.overviewOutlineList.visibility = View.VISIBLE
                    binding.overviewEmptyState.visibility = View.GONE
                }
            }
            OverviewTab.SEARCH -> {
                binding.normalSubBar.visibility = View.GONE
                binding.multiselectSubBar.visibility = View.GONE
                binding.outlineSubBar.visibility = View.GONE
                binding.searchSubBar.visibility = View.VISIBLE
                binding.overviewGrid.visibility = View.GONE
                binding.overviewOutlineList.visibility = View.GONE
                binding.btnOverviewClearSearch.visibility =
                    if (lastSearchQuery.isNotBlank() || !binding.inputOverviewSearch.text.isNullOrBlank()) View.VISIBLE else View.GONE
                syncHandwritingOcrBarUi()
                mergedSearchHits = PdfTextSearchEngine.mergeHitsByPage(searchResults)
                searchGridAdapter.notifyDataSetChanged()
                val hwReady = handwritingModelStatus?.anyDownloaded == true
                when {
                    searchInFlight -> {
                        binding.txtOverviewSearchStatus.text = "Searching \"$lastSearchQuery\" across ${pages.size} page(s)..."
                        binding.overviewSearchGrid.visibility = View.GONE
                        binding.overviewEmptyState.visibility = View.VISIBLE
                        binding.txtOverviewEmptyTitle.text = "Searching..."
                        binding.txtOverviewEmptySub.text = if (hwReady) {
                            "Scanning handwriting, PDF text, page titles, and headings."
                        } else {
                            "Scanning PDF text, page titles, and headings."
                        }
                    }
                    lastSearchQuery.isBlank() -> {
                        val hasPdf = notebook?.isPdfNotebook == true
                        binding.txtOverviewSearchStatus.text = when {
                            hwReady && hasPdf -> "Offline handwriting (${handwritingModelStatus?.shortLabel()}) + full-text PDF search"
                            hwReady -> "Offline handwriting search ready (${handwritingModelStatus?.shortLabel()})"
                            hasPdf -> "PDF search active  •  Download HE + EN below to also search handwriting"
                            else -> "Download offline HE + EN pack below (~40 MB) to search handwritten notes"
                        }
                        binding.overviewSearchGrid.visibility = View.GONE
                        binding.overviewEmptyState.visibility = View.VISIBLE
                        binding.txtOverviewEmptyTitle.text = if (hasPdf) "Search Handwriting & PDF" else "Search Handwriting"
                        binding.txtOverviewEmptySub.text = if (hwReady) {
                            "Type any Hebrew or English word above and tap Find — matching pages highlight the exact location."
                        } else {
                            "Tap 'Download HE + EN' above once to enable 100% offline handwriting search across all pages."
                        }
                    }
                    mergedSearchHits.isEmpty() -> {
                        binding.txtOverviewSearchStatus.text = "No matches for \"$lastSearchQuery\""
                        binding.overviewSearchGrid.visibility = View.GONE
                        binding.overviewEmptyState.visibility = View.VISIBLE
                        binding.txtOverviewEmptyTitle.text = "No Matches Found"
                        val ocrErr = lastHandwritingOcrError
                        binding.txtOverviewEmptySub.text = when {
                            !ocrErr.isNullOrBlank() ->
                                "Handwriting OCR reported: $ocrErr"
                            hwReady ->
                                "Try a shorter keyword or tap 'Models' -> 'View Recognized Text' to inspect what OCR reads on your page."
                            else ->
                                "Tap 'Download HE + EN' above to search inside your handwritten notes offline."
                        }
                    }
                    else -> {
                        val totalHits = mergedSearchHits.sumOf { it.matchCount }
                        val distinctPages = mergedSearchHits.size
                        binding.txtOverviewSearchStatus.text =
                            "$totalHits ${if (totalHits == 1) "match" else "matches"} across $distinctPages ${if (distinctPages == 1) "page" else "pages"}  •  Tap to jump"
                        binding.overviewSearchGrid.visibility = View.VISIBLE
                        binding.overviewEmptyState.visibility = View.GONE
                    }
                }
            }
        }
        if (invalidateEink) {
            refreshScreenOnEink()
        }
    }

    private fun triggerNotebookSearch() {
        val raw = binding.inputOverviewSearch.text?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) {
            lastSearchQuery = ""
            searchResults = emptyList()
            searchInFlight = false
            syncTabsAndContent(invalidateEink = true)
            return
        }
        runCatching {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(binding.inputOverviewSearch.windowToken, 0)
        }
        lastSearchQuery = raw
        searchInFlight = true
        searchResults = emptyList()
        val gen = searchGeneration.incrementAndGet()
        syncTabsAndContent(invalidateEink = true)

        val nbId = notebook?.id.orEmpty()
        val pagesSnap = pages.toList()
        val headingsSnap = headings.toList()
        val pdfFile = notebook?.pdfPath?.takeIf { it.isNotBlank() }?.let { File(it) }
        ioExecutor.execute {
            try {
                runCatching { PDFBoxResourceLoader.init(applicationContext) }
                val pdfAndMetaHits = runCatching {
                    PdfTextSearchEngine.searchNotebook(
                        pages = pagesSnap,
                        headings = headingsSnap,
                        pdfFile = pdfFile,
                        query = raw,
                        isCancelled = { searchGeneration.get() != gen },
                    )
                }.getOrDefault(emptyList())
                if (searchGeneration.get() != gen) return@execute

                val hwStatus = HandwritingOcrEngine.queryModelStatus()
                val hwReport = if (hwStatus.anyDownloaded && nbId.isNotBlank()) {
                    try {
                        HandwritingOcrEngine.searchNotebookHandwritingDetailed(
                            repository = repository,
                            notebookId = nbId,
                            pages = pagesSnap,
                            query = raw,
                            editorWidthPx = editorWidthPx,
                            editorHeightPx = editorHeightPx,
                            onProgress = { done, total ->
                                mainHandler.post {
                                    if (!isFinishing && !isDestroyed && searchGeneration.get() == gen && searchInFlight) {
                                        binding.txtOverviewSearchStatus.text =
                                            "Indexing handwriting ($done/$total)..."
                                    }
                                }
                            },
                            isCancelled = { searchGeneration.get() != gen },
                        )
                    } catch (t: Throwable) {
                        HandwritingOcrEngine.HandwritingSearchReport(
                            hits = emptyList(),
                            pagesScanned = 0,
                            totalLinesIndexed = 0,
                            lastError = "${t.javaClass.simpleName}: ${t.message ?: "OCR error"}",
                        )
                    }
                } else {
                    HandwritingOcrEngine.HandwritingSearchReport(emptyList(), pagesScanned = 0, totalLinesIndexed = 0)
                }
                val combined = ArrayList<PdfTextSearchEngine.SearchHit>(pdfAndMetaHits.size + hwReport.hits.size)
                combined += pdfAndMetaHits
                combined += hwReport.hits

                mainHandler.post {
                    if (isFinishing || isDestroyed || searchGeneration.get() != gen) return@post
                    handwritingModelStatus = hwStatus
                    lastHandwritingOcrError = hwReport.lastError
                    lastHandwritingIndexedLines = hwReport.totalLinesIndexed
                    searchInFlight = false
                    searchResults = combined
                    syncTabsAndContent(invalidateEink = true)
                    if (!hwReport.lastError.isNullOrBlank()) {
                        Toast.makeText(
                            this,
                            "Handwriting OCR: ${hwReport.lastError}",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    if (isFinishing || isDestroyed || searchGeneration.get() != gen) return@post
                    searchInFlight = false
                    syncTabsAndContent(invalidateEink = true)
                    Toast.makeText(
                        this,
                        "Search error: ${t.message ?: "Unknown error"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun refreshHandwritingModelStatusAsync() {
        ioExecutor.execute {
            val status = HandwritingOcrEngine.queryModelStatus()
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                handwritingModelStatus = status
                if (activeTab == OverviewTab.SEARCH) {
                    syncTabsAndContent(invalidateEink = true)
                }
            }
        }
    }

    private fun syncHandwritingOcrBarUi() {
        val status = handwritingModelStatus
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        when {
            handwritingDownloadInFlight -> {
                binding.txtHandwritingOcrStatus.text = handwritingDownloadMessage.ifBlank {
                    "Downloading offline handwriting models..."
                }
                binding.btnHandwritingOcrAction.text = "Downloading..."
                binding.btnHandwritingOcrAction.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                binding.btnHandwritingOcrAction.setTextColor(black)
                binding.btnHandwritingOcrAction.isEnabled = false
            }
            status == null -> {
                binding.txtHandwritingOcrStatus.text = "Handwriting OCR: Checking offline models..."
                binding.btnHandwritingOcrAction.text = "Models"
                binding.btnHandwritingOcrAction.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                binding.btnHandwritingOcrAction.setTextColor(black)
                binding.btnHandwritingOcrAction.isEnabled = false
            }
            !status.anyDownloaded -> {
                binding.txtHandwritingOcrStatus.text =
                    "Handwriting OCR: Download once (~40 MB) for 100% offline HE + EN search"
                binding.btnHandwritingOcrAction.text = "Download HE + EN"
                binding.btnHandwritingOcrAction.setBackgroundResource(R.drawable.bg_island_active)
                binding.btnHandwritingOcrAction.setTextColor(white)
                binding.btnHandwritingOcrAction.isEnabled = true
            }
            else -> {
                val err = lastHandwritingOcrError
                binding.txtHandwritingOcrStatus.text = when {
                    !err.isNullOrBlank() ->
                        "OCR error: $err"
                    lastHandwritingIndexedLines > 0 ->
                        "Handwriting OCR: Offline (${status.shortLabel()})  •  $lastHandwritingIndexedLines lines indexed"
                    else ->
                        "Handwriting OCR: Offline ready (${status.shortLabel()})"
                }
                binding.btnHandwritingOcrAction.text = "Models"
                binding.btnHandwritingOcrAction.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                binding.btnHandwritingOcrAction.setTextColor(black)
                binding.btnHandwritingOcrAction.isEnabled = true
            }
        }
    }

    private fun handleHandwritingOcrActionTap() {
        if (handwritingDownloadInFlight) return
        val status = handwritingModelStatus ?: return
        if (!status.anyDownloaded) {
            startDownloadHandwritingModels(listOf(HandwritingOcrEngine.LANG_HE, HandwritingOcrEngine.LANG_EN))
            return
        }
        val items = mutableListOf<EditorialSheetHelper.SheetAction>()
        val curIdx = currentPageIndex()
        if (curIdx in pages.indices) {
            items += EditorialSheetHelper.SheetAction(
                title = "View Recognized Text (Page ${curIdx + 1})",
                subtitle = "Inspect & copy what offline OCR reads on the current page",
                onClick = { showRecognizedTextForCurrentPage(pages[curIdx], status.installedTags()) },
            )
        }
        if (!status.hebrewDownloaded) {
            items += EditorialSheetHelper.SheetAction(
                title = "Download Hebrew Model (~20 MB)",
                subtitle = "100% offline Hebrew handwriting search",
                onClick = { startDownloadHandwritingModels(listOf(HandwritingOcrEngine.LANG_HE)) },
            )
        }
        if (!status.englishDownloaded) {
            items += EditorialSheetHelper.SheetAction(
                title = "Download English Model (~20 MB)",
                subtitle = "100% offline English handwriting search",
                onClick = { startDownloadHandwritingModels(listOf(HandwritingOcrEngine.LANG_EN)) },
            )
        }
        items += EditorialSheetHelper.SheetAction(
            title = "Re-index This Notebook's Handwriting",
            subtitle = "Clears cached OCR for this notebook and re-scans on next search",
            onClick = {
                val nbId = notebook?.id ?: return@SheetAction
                ioExecutor.execute {
                    repository.clearNotebookOcrCache(nbId)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        lastHandwritingOcrError = null
                        lastHandwritingIndexedLines = 0
                        Toast.makeText(this, "Handwriting index cleared — searching fresh...", Toast.LENGTH_SHORT).show()
                        if (lastSearchQuery.isNotBlank()) {
                            triggerNotebookSearch()
                        } else {
                            syncHandwritingOcrBarUi()
                            refreshScreenOnEink()
                        }
                    }
                }
            },
        )
        items += EditorialSheetHelper.SheetAction(
            title = "Remove Offline Handwriting Models",
            subtitle = "Frees ~20–40 MB on device (re-downloadable anytime)",
            destructive = true,
            onClick = {
                ioExecutor.execute {
                    val updated = HandwritingOcrEngine.deleteLanguageModels(HandwritingOcrEngine.SUPPORTED_LANGUAGES)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        handwritingModelStatus = updated
                        lastHandwritingOcrError = null
                        lastHandwritingIndexedLines = 0
                        syncTabsAndContent(invalidateEink = true)
                        Toast.makeText(this, "Offline handwriting models removed", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Offline Handwriting OCR (${status.shortLabel()})",
            actions = items,
        ).show()
    }

    private fun showRecognizedTextForCurrentPage(page: PageRecord, languageTags: List<String>) {
        Toast.makeText(this, "Reading handwriting on Page ${page.pageIndex + 1}...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val inspection = try {
                HandwritingOcrEngine.inspectPageHandwritingOcr(
                    repository = repository,
                    page = page,
                    languageTags = languageTags,
                    editorWidthPx = editorWidthPx,
                    editorHeightPx = editorHeightPx,
                )
            } catch (t: Throwable) {
                HandwritingOcrEngine.PageOcrInspection(
                    pageIndex = page.pageIndex,
                    pageWidthPx = page.widthPx.toFloat(),
                    pageHeightPx = page.heightPx.toFloat(),
                    rawStrokeCount = 0,
                    textChunkCount = 0,
                    linesByLanguage = emptyMap(),
                    errorsByLanguage = mapOf("OCR" to "${t.javaClass.simpleName}: ${t.message ?: "Error"}"),
                )
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                presentPageOcrInspectionDialog(inspection)
            }
        }
    }

    private fun presentPageOcrInspectionDialog(inspection: HandwritingOcrEngine.PageOcrInspection) {
        val dp = resources.displayMetrics.density
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)

        val sb = StringBuilder()
        val copyLines = ArrayList<String>()
        sb.append("Canvas: ${inspection.pageWidthPx.toInt()}x${inspection.pageHeightPx.toInt()} px")
            .append("  •  Strokes: ${inspection.rawStrokeCount}")
            .append("  •  Detected words: ${inspection.textChunkCount}\n")

        if (inspection.rawStrokeCount == 0) {
            sb.append("\nNo handwritten strokes are saved on this page.")
        } else {
            val allLangs = (inspection.linesByLanguage.keys + inspection.errorsByLanguage.keys).distinct()
            for (lang in allLangs) {
                val label = when (lang) {
                    HandwritingOcrEngine.LANG_HE -> "Hebrew (he)"
                    HandwritingOcrEngine.LANG_EN -> "English (en-US)"
                    else -> lang
                }
                sb.append("\n[$label]\n")
                val err = inspection.errorsByLanguage[lang]
                if (!err.isNullOrBlank()) {
                    sb.append("Error: $err\n")
                }
                val lines = inspection.linesByLanguage[lang].orEmpty()
                if (lines.isEmpty()) {
                    if (err.isNullOrBlank()) {
                        sb.append("(No text recognized)\n")
                    }
                } else {
                    val wordEntries = lines.filter { !it.isPhraseBackup }
                    val phraseEntries = lines.filter { it.isPhraseBackup }
                    val seenTop = HashSet<String>()
                    wordEntries.forEachIndexed { idx, line ->
                        val top = line.candidates.firstOrNull().orEmpty()
                        val alts = line.candidates.drop(1).take(3)
                        sb.append("${idx + 1}. $top")
                        if (alts.isNotEmpty()) {
                            sb.append("  [alt: ${alts.joinToString(" | ")}]")
                        }
                        sb.append("\n")
                        if (top.isNotEmpty()) {
                            seenTop += top
                            copyLines += top
                        }
                    }
                    for (line in phraseEntries) {
                        val top = line.candidates.firstOrNull().orEmpty()
                        if (top.isNotEmpty() && top !in seenTop) {
                            val alts = line.candidates.drop(1).take(2)
                            sb.append("  [line] $top")
                            if (alts.isNotEmpty()) {
                                sb.append("  [alt: ${alts.joinToString(" | ")}]")
                            }
                            sb.append("\n")
                        }
                    }
                }
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Recognized Text  •  Page ${inspection.pageIndex + 1}"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        titleCol.addView(TextView(this).apply {
            text = "100% offline ML Kit Digital Ink readout"
            textSize = 12f
            setTextColor(muted)
        })
        header.addView(titleCol)
        header.addView(TextView(this).apply {
            text = "Close"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
            setOnClickListener { dialogHolder[0]?.dismiss() }
        })
        root.addView(header)

        root.addView(View(this).apply {
            setBackgroundColor(0xFFCCCCCC.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val bodyText = TextView(this).apply {
            text = sb.toString().trim()
            textSize = 13.5f
            setTextColor(black)
            setLineSpacing(4 * dp, 1f)
            setTextIsSelectable(true)
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        scroll.addView(bodyText)
        root.addView(scroll)

        if (copyLines.isNotEmpty()) {
            root.addView(View(this).apply {
                setBackgroundColor(0xFFCCCCCC.toInt())
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
            })
            val footer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
            }
            footer.addView(TextView(this).apply {
                text = "Copy Text"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(white)
                setBackgroundResource(R.drawable.bg_island_active)
                setPadding((18 * dp).toInt(), (9 * dp).toInt(), (18 * dp).toInt(), (9 * dp).toInt())
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Recognized Handwriting", copyLines.joinToString("\n")))
                    Toast.makeText(this@PageOverviewActivity, "Recognized text copied", Toast.LENGTH_SHORT).show()
                }
            })
            root.addView(footer)
        }

        val dialog = EditorialSheetHelper.createSheetDialog(this, root, maxWidthDp = 560, widthFraction = 0.88f)
        dialogHolder[0] = dialog
        dialog.show()
    }

    private fun startDownloadHandwritingModels(tags: List<String>) {
        if (handwritingDownloadInFlight) return
        handwritingDownloadInFlight = true
        handwritingDownloadMessage = "Connecting to download offline handwriting pack..."
        syncHandwritingOcrBarUi()
        refreshScreenOnEink()

        ioExecutor.execute {
            val res = HandwritingOcrEngine.downloadLanguageModels(tags) { stepMsg ->
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        handwritingDownloadMessage = stepMsg
                        syncHandwritingOcrBarUi()
                    }
                }
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                handwritingDownloadInFlight = false
                handwritingDownloadMessage = ""
                res.onSuccess { updated ->
                    handwritingModelStatus = updated
                    Toast.makeText(
                        this,
                        "Offline handwriting search ready (${updated.shortLabel()})",
                        Toast.LENGTH_LONG,
                    ).show()
                    syncTabsAndContent(invalidateEink = true)
                    val curInput = binding.inputOverviewSearch.text?.toString()?.trim().orEmpty()
                    if (curInput.isNotEmpty()) {
                        triggerNotebookSearch()
                    }
                }.onFailure { err ->
                    syncTabsAndContent(invalidateEink = true)
                    Toast.makeText(
                        this,
                        "Download failed (check Wi-Fi): ${err.message ?: "Unknown error"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun togglePageBookmark(position: Int) {
        val nb = notebook ?: return
        val page = pages.getOrNull(position) ?: return
        val nextStar = !page.isBookmarked
        pages[position] = page.copy(isBookmarked = nextStar)
        adapter.notifyItemChanged(position)
        syncTabsAndContent(invalidateEink = true)
        ioExecutor.execute {
            repository.setPageBookmarked(nb.id, page.id, nextStar)
        }
    }

    private fun showEditPageTitleDialog(position: Int) {
        val nb = notebook ?: return
        val page = pages.getOrNull(position) ?: return
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = if (page.hasTitle) "Edit Page ${position + 1} Title" else "Set Page ${position + 1} Title",
            subtitle = "Appears in the Outline tab for instant jumping (leave empty to clear)",
            initialText = page.title,
            hint = "e.g., Lecture 7 - Stokes Theorem",
            confirmText = "Save Title",
        ) { raw ->
            val cleaned = PageOutlineHelper.sanitizePageTitle(raw)
            pages[position] = page.copy(title = cleaned)
            adapter.notifyItemChanged(position)
            syncTabsAndContent(invalidateEink = true)
            ioExecutor.execute {
                repository.updatePageTitle(nb.id, page.id, cleaned)
            }
        }.show()
    }

    private fun showHandwrittenHeadingMenu(entry: PageOutlineHelper.OutlineEntry) {
        val nb = notebook ?: return
        val headingId = entry.headingId ?: return
        val actions = listOf(
            EditorialSheetHelper.SheetAction(
                title = "Jump to Page ${entry.pageIndex + 1}",
                subtitle = "Open this heading directly in the editor",
            ) { finishWithSelectedPage(entry.pageIndex, entry.anchorY) },
            EditorialSheetHelper.SheetAction(
                title = if (entry.title.isNotBlank()) "Edit Heading Label" else "Add Text Label",
                subtitle = "Optional text shown above your handwritten snippet",
            ) {
                EditorialSheetHelper.buildInputSheetDialog(
                    activity = this,
                    title = "Heading Label",
                    subtitle = "Leave blank to show only your handwritten preview",
                    initialText = entry.title,
                    hint = "e.g., Theorem 2.1",
                    confirmText = "Save",
                ) { raw ->
                    val cleaned = PageOutlineHelper.sanitizePageTitle(raw)
                    val idx = headings.indexOfFirst { it.id == headingId }
                    if (idx >= 0) {
                        headings[idx] = headings[idx].copy(title = cleaned)
                    }
                    syncTabsAndContent(invalidateEink = true)
                    ioExecutor.execute {
                        repository.updatePageHeadingTitle(nb.id, headingId, cleaned)
                    }
                }.show()
            },
            EditorialSheetHelper.SheetAction(
                title = "Remove from Outline",
                subtitle = "Deletes the outline entry (keeps your handwriting on the page)",
                destructive = true,
            ) {
                headings.removeAll { it.id == headingId }
                syncTabsAndContent(invalidateEink = true)
                ioExecutor.execute {
                    repository.deletePageHeading(nb.id, headingId)
                }
            },
        )
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = entry.title.ifBlank { "Handwritten Heading" },
            subtitle = "Page ${entry.pageIndex + 1}  •  Lasso Outline Entry",
            actions = actions,
            closeText = "Close",
        ).show()
    }

    private fun toggleMultiSelectMode(enable: Boolean) {
        multiSelectMode = enable
        selectedPageIds.clear()
        val white = ContextCompat.getColor(this, R.color.white)
        val black = ContextCompat.getColor(this, R.color.black)
        binding.btnOverviewMultiselect.setBackgroundResource(
            if (enable) R.drawable.bg_island_active else R.drawable.bg_editorial_pill_btn,
        )
        binding.iconOverviewMultiselect.setColorFilter(if (enable) white else black)
        binding.normalSubBar.visibility = if (enable) View.GONE else View.VISIBLE
        binding.multiselectSubBar.visibility = if (enable) View.VISIBLE else View.GONE
        syncMultiSelectUi()
        adapter.notifyDataSetChanged()
        refreshScreenOnEink()
    }

    private fun syncMultiSelectUi() {
        val count = selectedPageIds.size
        binding.txtSelectedCount.text = "$count selected"
        binding.btnSelectAll.text = if (count == pages.size && pages.isNotEmpty()) "Clear All" else "Select All"
        val hasSel = count > 0
        binding.btnBatchDuplicate.isEnabled = hasSel
        binding.btnBatchDuplicate.alpha = if (hasSel) 1f else 0.4f
        val canDelete = hasSel && pages.size > 1
        binding.btnBatchDelete.isEnabled = canDelete
        binding.btnBatchDelete.alpha = if (canDelete) 1f else 0.4f
    }

    private fun attachDragAndDropHelper() {
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.START or ItemTouchHelper.END,
            0,
        ) {
            override fun isLongPressDragEnabled(): Boolean = !multiSelectMode

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.adapterPosition
                val to = target.adapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION || from == to) {
                    return false
                }
                if (from < to) {
                    for (i in from until to) {
                        Collections.swap(pages, i, i + 1)
                    }
                } else {
                    for (i in from downTo to + 1) {
                        Collections.swap(pages, i, i - 1)
                    }
                }
                adapter.notifyItemMoved(from, to)
                dragDirty = true
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                if (dragDirty) {
                    dragDirty = false
                    persistReorderedPages()
                }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(binding.overviewGrid)
    }

    private fun persistReorderedPages() {
        val nb = notebook ?: return
        val orderedIds = pages.map { it.id }
        pages = pages.mapIndexed { idx, p -> p.copy(pageIndex = idx) }.toMutableList()
        pagesModified = true
        syncHeaderCounter()
        adapter.notifyDataSetChanged()
        refreshScreenOnEink()
        ioExecutor.execute {
            repository.reorderPages(nb.id, orderedIds)
            NotebookThumbnailCache.invalidateNotebook(this, nb.id)
        }
    }

    private fun showGoToPageDialog() {
        val total = pages.size
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "Go to Page",
            subtitle = "Enter a page number between 1 and $total",
            initialText = "${currentPageIndex() + 1}",
            hint = "Page number (1 - $total)",
            inputType = InputType.TYPE_CLASS_NUMBER,
            confirmText = "Go",
        ) { raw ->
            val target = raw.trim().toIntOrNull()
            if (target != null && target in 1..total) {
                finishWithSelectedPage(target - 1)
            } else {
                Toast.makeText(this, "Enter a page between 1 and $total", Toast.LENGTH_SHORT).show()
            }
        }.show()
    }

    private fun addNewPageAtEnd() {
        val nb = notebook ?: return
        val template = if (nb.isPdfNotebook) {
            PageTemplate.LINED
        } else {
            pages.lastOrNull()?.template ?: nb.defaultTemplate
        }
        val customTplId = if (nb.isPdfNotebook) {
            null
        } else {
            pages.lastOrNull()?.customTemplateId ?: nb.defaultCustomTemplateId
        }
        ioExecutor.execute {
            val created = repository.addPage(nb.id, template, customTplId)
            NotebookThumbnailCache.invalidateNotebook(this, nb.id)
            mainHandler.post {
                pages += created
                currentPageId = created.id
                pagesModified = true
                syncHeaderCounter()
                adapter.notifyDataSetChanged()
                binding.overviewGrid.scrollToPosition(pages.lastIndex)
                refreshScreenOnEink()
            }
        }
    }

    private fun showPageItemMenu(position: Int) {
        val page = pages.getOrNull(position) ?: return
        val actions = mutableListOf(
            EditorialSheetHelper.SheetAction(title = "Open Page ${position + 1}") { finishWithSelectedPage(position) },
            EditorialSheetHelper.SheetAction(
                title = if (page.isBookmarked) "Remove Bookmark (★)" else "Bookmark Page (★)",
                subtitle = if (page.isBookmarked) "Unstar this page from Bookmarks" else "Pin to the Bookmarks tab for quick jump",
            ) { togglePageBookmark(position) },
            EditorialSheetHelper.SheetAction(
                title = if (page.hasTitle) "Edit Page Title" else "Set Page Title",
                subtitle = if (page.hasTitle) "Current: ${page.title}" else "Add a section heading to the Outline tab",
            ) { showEditPageTitleDialog(position) },
            EditorialSheetHelper.SheetAction(title = "Insert Page Before", subtitle = "Creates a fresh page before page ${position + 1}") { insertPageAtIndex(position) },
            EditorialSheetHelper.SheetAction(title = "Insert Page After", subtitle = "Creates a fresh page after page ${position + 1}") { insertPageAtIndex(position + 1) },
            EditorialSheetHelper.SheetAction(title = "Duplicate Page", subtitle = "Clones ink and images into a copy right after") { duplicateSinglePage(page, position) },
            EditorialSheetHelper.SheetAction(title = "Move Page to Position...", subtitle = "Reorder this page anywhere in the notebook") { showMovePageToIndexDialog(position) },
        )
        if (pages.size > 1) {
            actions += EditorialSheetHelper.SheetAction(
                title = "Delete Page",
                destructive = true,
            ) { confirmDeletePages(setOf(page.id)) }
        }

        val tplLabel = if (page.isPdfPage) "PDF Page" else CustomTemplateStore.getDisplayLabel(this, page.template, page.customTemplateId)
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Page ${position + 1}",
            subtitle = "$tplLabel  •  ${pages.size} pages total",
            actions = actions,
            closeText = "Close",
        ).show()
    }

    private fun insertPageAtIndex(insertIndex: Int) {
        val nb = notebook ?: return
        val template = if (nb.isPdfNotebook) PageTemplate.LINED else nb.defaultTemplate
        val customTplId = if (nb.isPdfNotebook) null else nb.defaultCustomTemplateId
        ioExecutor.execute {
            repository.insertPageAt(nb.id, insertIndex, template, customTplId)
            val refreshed = repository.listPages(nb.id)
            NotebookThumbnailCache.invalidateNotebook(this, nb.id)
            mainHandler.post {
                pages = refreshed.toMutableList()
                pagesModified = true
                syncHeaderCounter()
                adapter.notifyDataSetChanged()
                binding.overviewGrid.scrollToPosition(insertIndex.coerceIn(0, pages.lastIndex))
                refreshScreenOnEink()
            }
        }
    }

    private fun duplicateSinglePage(page: PageRecord, position: Int) {
        val nb = notebook ?: return
        ioExecutor.execute {
            val dup = repository.duplicatePage(nb.id, page.id)
            if (dup != null) {
                val all = repository.listPages(nb.id).toMutableList()
                val dupIdx = all.indexOfFirst { it.id == dup.id }
                val targetIdx = (position + 1).coerceAtMost(all.lastIndex)
                if (dupIdx >= 0 && dupIdx != targetIdx) {
                    val item = all.removeAt(dupIdx)
                    all.add(targetIdx, item)
                    repository.reorderPages(nb.id, all.map { it.id })
                }
                val refreshed = repository.listPages(nb.id)
                val refreshedHeadings = repository.listNotebookHeadings(nb.id)
                NotebookThumbnailCache.invalidateNotebook(this, nb.id)
                mainHandler.post {
                    pages = refreshed.toMutableList()
                    headings = refreshedHeadings.toMutableList()
                    pagesModified = true
                    syncHeaderCounter()
                    adapter.notifyDataSetChanged()
                    refreshScreenOnEink()
                }
            }
        }
    }

    private fun showMovePageToIndexDialog(fromIndex: Int) {
        val total = pages.size
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "Move Page ${fromIndex + 1}",
            subtitle = "Enter new position (1 – $total)",
            initialText = "${fromIndex + 1}",
            hint = "New position (1 - $total)",
            inputType = InputType.TYPE_CLASS_NUMBER,
            confirmText = "Move",
        ) { raw ->
            val destNum = raw.trim().toIntOrNull()
            if (destNum != null && destNum in 1..total) {
                val toIndex = destNum - 1
                if (toIndex != fromIndex) {
                    val moved = pages.removeAt(fromIndex)
                    pages.add(toIndex, moved)
                    persistReorderedPages()
                    binding.overviewGrid.scrollToPosition(toIndex)
                }
            } else {
                Toast.makeText(this, "Enter a position between 1 and $total", Toast.LENGTH_SHORT).show()
            }
        }.show()
    }

    private fun batchDuplicateSelected() {
        val nb = notebook ?: return
        val ids = selectedPageIds.toList()
        if (ids.isEmpty()) return
        ioExecutor.execute {
            for (id in ids) {
                repository.duplicatePage(nb.id, id)
            }
            val refreshed = repository.listPages(nb.id)
            val refreshedHeadings = repository.listNotebookHeadings(nb.id)
            NotebookThumbnailCache.invalidateNotebook(this, nb.id)
            mainHandler.post {
                pages = refreshed.toMutableList()
                headings = refreshedHeadings.toMutableList()
                pagesModified = true
                toggleMultiSelectMode(false)
                syncHeaderCounter()
                Toast.makeText(this, "Duplicated ${ids.size} page(s)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun batchDeleteSelected() {
        val ids = selectedPageIds.toSet()
        if (ids.isEmpty() || pages.size <= 1) return
        confirmDeletePages(ids)
    }

    private fun confirmDeletePages(ids: Set<String>) {
        val nb = notebook ?: return
        val maxDeletable = (pages.size - 1).coerceAtLeast(0)
        val actualCount = ids.size.coerceAtMost(maxDeletable)
        if (actualCount <= 0) {
            Toast.makeText(this, "Cannot delete the only page in a notebook", Toast.LENGTH_SHORT).show()
            return
        }
        val msg = if (actualCount == 1) {
            "Permanently delete this page?"
        } else {
            "Permanently delete $actualCount selected pages?"
        }
        EditorialSheetHelper.buildConfirmSheetDialog(
            activity = this,
            title = "Delete Pages",
            message = msg,
            confirmText = "Delete",
        ) {
            ioExecutor.execute {
                val deleted = repository.deletePages(nb.id, ids)
                val refreshed = repository.listPages(nb.id)
                val refreshedHeadings = repository.listNotebookHeadings(nb.id)
                NotebookThumbnailCache.invalidateNotebook(this, nb.id)
                mainHandler.post {
                    pages = refreshed.toMutableList()
                    headings = refreshedHeadings.toMutableList()
                    if (pages.none { it.id == currentPageId }) {
                        currentPageId = pages.firstOrNull()?.id
                    }
                    if (deleted > 0) pagesModified = true
                    if (multiSelectMode) toggleMultiSelectMode(false)
                    syncHeaderCounter()
                    adapter.notifyDataSetChanged()
                    refreshScreenOnEink()
                    Toast.makeText(this, "Deleted $deleted page(s)", Toast.LENGTH_SHORT).show()
                }
            }
        }.show()
    }

    private fun refreshScreenOnEink() {
        binding.root.invalidate()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private inner class PageOverviewAdapter : RecyclerView.Adapter<PageOverviewAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemPageOverviewCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun getItemCount(): Int = pages.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val nb = notebook ?: return
            val page = pages[position]
            val b = holder.binding

            // Maintain exact live editor page ratio (e.g. 1754x2480 ISO A4 -> 1 : 1.414) across 2/3/4 columns
            val dm = resources.displayMetrics
            val horizontalPadPx = (28 * dm.density).toInt()
            val cardMarginsPx = (14 * dm.density).toInt() * spanCount
            val cardW = ((dm.widthPixels - horizontalPadPx - cardMarginsPx) / spanCount).coerceAtLeast(100)
            val pageAspect = if (editorWidthPx > 0 && editorHeightPx > 0) {
                (editorHeightPx.toFloat() / editorWidthPx.toFloat()).coerceIn(0.65f, 1.85f)
            } else {
                1.414f
            }
            val maxThumbH = (dm.heightPixels * 0.62f).toInt().coerceAtLeast((480 * dm.density).toInt())
            val thumbH = (cardW * pageAspect).toInt().coerceIn((130 * dm.density).toInt(), maxThumbH)
            val lp = b.overviewThumbFrame.layoutParams
            if (lp.height != thumbH) {
                lp.height = thumbH
                b.overviewThumbFrame.layoutParams = lp
            }

            val isCurrent = page.id == currentPageId
            val isSelected = page.id in selectedPageIds
            val highlighted = if (multiSelectMode) isSelected else isCurrent
            val padPx = (2 * dm.density).toInt()

            b.overviewThumbFrame.setBackgroundResource(
                if (highlighted) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_thumb,
            )
            b.overviewThumbFrame.setPadding(padPx, padPx, padPx, padPx)
            b.overviewThumbFrame.clipToOutline = true

            b.overviewPdfBadge.visibility = if (page.isPdfPage) View.VISIBLE else View.GONE
            if (multiSelectMode) {
                b.overviewSelectBadge.visibility = View.VISIBLE
                if (isSelected) {
                    b.overviewSelectBadge.setBackgroundResource(R.drawable.bg_island_active)
                    b.overviewSelectBadge.text = "✓"
                } else {
                    b.overviewSelectBadge.setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                    b.overviewSelectBadge.text = ""
                }
            } else {
                b.overviewSelectBadge.visibility = View.GONE
            }

            b.overviewPageNumber.text = if (isCurrent && !multiSelectMode) {
                "${position + 1} •"
            } else {
                "${position + 1}"
            }

            b.overviewBookmarkBtn.visibility = if (multiSelectMode) View.INVISIBLE else View.VISIBLE
            b.overviewBookmarkBtn.text = if (page.isBookmarked) "★" else "☆"
            b.overviewBookmarkBtn.setTextColor(
                ContextCompat.getColor(
                    this@PageOverviewActivity,
                    if (page.isBookmarked) R.color.black else R.color.eink_muted,
                ),
            )
            b.overviewBookmarkBtn.setOnClickListener {
                val idx = holder.adapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    togglePageBookmark(idx)
                }
            }

            if (page.hasTitle) {
                b.overviewPageTitle.text = page.title
                b.overviewPageTitle.visibility = View.VISIBLE
            } else {
                b.overviewPageTitle.visibility = View.GONE
            }

            val cacheKey = NotebookThumbnailCache.buildPageKey(page, editorWidthPx, editorHeightPx)
            b.overviewThumbImage.tag = cacheKey
            val cached = NotebookThumbnailCache.getCached(cacheKey)
            if (cached != null) {
                b.overviewThumbImage.setImageBitmap(cached)
            } else {
                b.overviewThumbImage.setImageDrawable(null)
                b.overviewThumbImage.setBackgroundColor(Color.WHITE)
                NotebookThumbnailCache.loadPageThumbnailAsync(
                    context = this@PageOverviewActivity,
                    repository = repository,
                    pdfPath = nb.pdfPath,
                    page = page,
                    editorWidthPx = editorWidthPx,
                    editorHeightPx = editorHeightPx,
                    isStillNeeded = { b.overviewThumbImage.tag == cacheKey },
                ) { loadedKey, bmp ->
                    if (b.overviewThumbImage.tag == loadedKey && bmp != null && !bmp.isRecycled) {
                        b.overviewThumbImage.setImageBitmap(bmp)
                    }
                }
            }

            // Quietly pre-warm the next row in background so scrolling down feels instantaneous
            val prefetchStart = position + spanCount
            val prefetchEnd = (prefetchStart + spanCount - 1).coerceAtMost(pages.lastIndex)
            if (prefetchStart <= prefetchEnd) {
                for (pfIdx in prefetchStart..prefetchEnd) {
                    NotebookThumbnailCache.prefetchPageThumbnail(
                        context = this@PageOverviewActivity,
                        repository = repository,
                        pdfPath = nb.pdfPath,
                        page = pages[pfIdx],
                        editorWidthPx = editorWidthPx,
                        editorHeightPx = editorHeightPx,
                    )
                }
            }

            b.root.setOnClickListener {
                val idx = holder.adapterPosition
                if (idx == RecyclerView.NO_POSITION) return@setOnClickListener
                val p = pages[idx]
                if (multiSelectMode) {
                    if (p.id in selectedPageIds) {
                        selectedPageIds.remove(p.id)
                    } else {
                        selectedPageIds.add(p.id)
                    }
                    syncMultiSelectUi()
                    notifyItemChanged(idx)
                } else {
                    finishWithSelectedPage(idx)
                }
            }

            b.overviewPageMenu.visibility = if (multiSelectMode) View.INVISIBLE else View.VISIBLE
            b.overviewPageMenu.setOnClickListener {
                val idx = holder.adapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    showPageItemMenu(idx)
                }
            }
        }

        inner class VH(val binding: ItemPageOverviewCardBinding) : RecyclerView.ViewHolder(binding.root)
    }

    private inner class OutlineListAdapter : RecyclerView.Adapter<OutlineListAdapter.VH>() {

        private val previewBitmapCache = HashMap<String, Bitmap>()

        private fun loadHeadingPreview(path: String?): Bitmap? {
            if (path.isNullOrBlank()) return null
            previewBitmapCache[path]?.let { cached ->
                if (!cached.isRecycled) return cached
            }
            val f = File(path)
            if (!f.exists()) return null
            val decoded = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() ?: return null
            previewBitmapCache[path] = decoded
            return decoded
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val black = ContextCompat.getColor(this@PageOverviewActivity, R.color.black)
            val muted = ContextCompat.getColor(this@PageOverviewActivity, R.color.eink_muted)

            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = (8 * dp).toInt()
                }
            }

            val badgeView = TextView(parent.context).apply {
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = (10 * dp).toInt() }
            }

            val textCol = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (10 * dp).toInt()
                }
            }
            val titleView = TextView(parent.context).apply {
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val previewImg = ImageView(parent.context).apply {
                adjustViewBounds = true
                maxHeight = (46 * dp).toInt()
                scaleType = ImageView.ScaleType.FIT_START
                setBackgroundResource(R.drawable.bg_editorial_thumb)
                val padH = (6 * dp).toInt()
                val padV = (3 * dp).toInt()
                setPadding(padH, padV, padH, padV)
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = (3 * dp).toInt()
                    bottomMargin = (2 * dp).toInt()
                }
            }
            val subtitleView = TextView(parent.context).apply {
                textSize = 11.5f
                setTextColor(muted)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (2 * dp).toInt() }
            }
            textCol.addView(titleView)
            textCol.addView(previewImg)
            textCol.addView(subtitleView)

            val pagePill = TextView(parent.context).apply {
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                gravity = Gravity.CENTER
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
            }

            row.addView(badgeView)
            row.addView(textCol)
            row.addView(pagePill)
            return VH(row, badgeView, titleView, previewImg, subtitleView, pagePill)
        }

        override fun getItemCount(): Int = outlineRows.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val dp = resources.displayMetrics.density
            val black = ContextCompat.getColor(this@PageOverviewActivity, R.color.black)
            val white = ContextCompat.getColor(this@PageOverviewActivity, R.color.white)
            val rowLp = holder.root.layoutParams as RecyclerView.LayoutParams

            when (val item = outlineRows[position]) {
                is OutlineRow.Heading -> {
                    val e = item.entry
                    val indentPx = (e.level * 18 * dp).toInt()
                    rowLp.marginStart = indentPx
                    holder.root.layoutParams = rowLp

                    val isPdf = e.source == PageOutlineHelper.OutlineSource.PDF_OUTLINE
                    val isInk = e.source == PageOutlineHelper.OutlineSource.HANDWRITTEN_HEADING
                    holder.badge.text = when {
                        isPdf -> "PDF"
                        isInk && e.isBookmarked -> "★ Ink"
                        isInk -> "Ink"
                        e.isBookmarked -> "★ Note"
                        else -> "Title"
                    }
                    holder.badge.setBackgroundResource(
                        if (isPdf) R.drawable.bg_island_active else R.drawable.bg_editorial_pill_btn,
                    )
                    holder.badge.setTextColor(if (isPdf) white else black)
                    holder.badge.setOnClickListener(null)
                    holder.badge.isClickable = false

                    val previewBmp = if (isInk) loadHeadingPreview(e.previewPath) else null
                    if (previewBmp != null) {
                        holder.previewImg.setImageBitmap(previewBmp)
                        holder.previewImg.visibility = View.VISIBLE
                        if (e.title.isNotBlank()) {
                            holder.title.text = e.title
                            holder.title.visibility = View.VISIBLE
                        } else {
                            holder.title.visibility = View.GONE
                        }
                    } else {
                        holder.previewImg.setImageDrawable(null)
                        holder.previewImg.visibility = View.GONE
                        holder.title.visibility = View.VISIBLE
                        holder.title.text = e.title.ifBlank { "Handwritten Heading" }
                    }

                    val isCur = e.pageIndex == currentPageIndex()
                    holder.subtitle.text = if (isCur) "Current page  •  Page ${e.pageIndex + 1}" else "Page ${e.pageIndex + 1}"
                    holder.pagePill.text = "p. ${e.pageIndex + 1}"

                    holder.root.setOnClickListener {
                        finishWithSelectedPage(e.pageIndex, if (isInk) e.anchorY else -1f)
                    }
                    holder.root.setOnLongClickListener {
                        when {
                            isInk -> {
                                showHandwrittenHeadingMenu(e)
                                true
                            }
                            !isPdf && e.pageIndex in pages.indices -> {
                                showEditPageTitleDialog(e.pageIndex)
                                true
                            }
                            else -> false
                        }
                    }
                }
                is OutlineRow.Bookmark -> {
                    val p = item.page
                    rowLp.marginStart = 0
                    holder.root.layoutParams = rowLp

                    holder.previewImg.setImageDrawable(null)
                    holder.previewImg.visibility = View.GONE
                    holder.title.visibility = View.VISIBLE

                    holder.badge.text = "★"
                    holder.badge.setBackgroundResource(R.drawable.bg_island_active)
                    holder.badge.setTextColor(white)
                    holder.badge.isClickable = true
                    holder.badge.setOnClickListener {
                        val idx = pages.indexOfFirst { it.id == p.id }
                        if (idx >= 0) togglePageBookmark(idx)
                    }

                    holder.title.text = if (p.hasTitle) p.title else "Page ${p.pageIndex + 1}"
                    val meta = if (p.isPdfPage) "PDF p.${p.pdfPageIndex + 1}" else p.template.label
                    val isCur = p.id == currentPageId
                    holder.subtitle.text = if (isCur) "Current page  •  $meta" else meta
                    holder.pagePill.text = "p. ${p.pageIndex + 1}"

                    holder.root.setOnClickListener {
                        val idx = pages.indexOfFirst { it.id == p.id }.takeIf { it >= 0 } ?: p.pageIndex
                        finishWithSelectedPage(idx)
                    }
                    holder.root.setOnLongClickListener {
                        val idx = pages.indexOfFirst { it.id == p.id }
                        if (idx >= 0) {
                            showEditPageTitleDialog(idx)
                            true
                        } else {
                            false
                        }
                    }
                }
            }
        }

        inner class VH(
            val root: LinearLayout,
            val badge: TextView,
            val title: TextView,
            val previewImg: ImageView,
            val subtitle: TextView,
            val pagePill: TextView,
        ) : RecyclerView.ViewHolder(root)
    }

    /**
     * 2-column large visual PDF preview grid for Search results:
     * displays each matching page as a crisp full-scale preview with monochrome highlight boxes
     * overlaid on the exact matching words, labeled cleanly with ONLY the page number underneath.
     */
    private inner class SearchGridAdapter : RecyclerView.Adapter<SearchGridAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val black = ContextCompat.getColor(this@PageOverviewActivity, R.color.black)

            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val m = (8 * dp).toInt()
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(m, m, m, (12 * dp).toInt())
                }
            }

            val thumbFrame = FrameLayout(parent.context).apply {
                setBackgroundResource(R.drawable.bg_editorial_thumb)
                val p = (2 * dp).toInt()
                setPadding(p, p, p, p)
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (320 * dp).toInt(),
                )
            }
            val thumbImg = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setBackgroundColor(Color.WHITE)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            val overlay = SearchMatchHighlightOverlayView(parent.context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            thumbFrame.addView(thumbImg)
            thumbFrame.addView(overlay)

            val pageLabel = TextView(parent.context).apply {
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                gravity = Gravity.CENTER
                setPadding(0, (6 * dp).toInt(), 0, (2 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }

            card.addView(thumbFrame)
            card.addView(pageLabel)
            return VH(card, thumbFrame, thumbImg, overlay, pageLabel)
        }

        override fun getItemCount(): Int = mergedSearchHits.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val nb = notebook ?: return
            val hit = mergedSearchHits[position]
            val targetPage = pages.firstOrNull { it.id == hit.pageId }
                ?: pages.getOrNull(hit.pageIndex)
                ?: return

            val dm = resources.displayMetrics
            val cols = 2
            val horizontalPadPx = (28 * dm.density).toInt()
            val cardMarginsPx = (16 * dm.density).toInt() * cols
            val colW = ((dm.widthPixels - horizontalPadPx - cardMarginsPx) / cols).coerceAtLeast(180)
            val (effPageW, effPageH) = PagePreviewGeometry.resolveEffectivePageDimensions(
                pageWidthPx = targetPage.widthPx,
                pageHeightPx = targetPage.heightPx,
                editorOverrideW = editorWidthPx,
                editorOverrideH = editorHeightPx,
            )
            val pageAspect = (effPageH.toFloat() / effPageW.toFloat()).coerceIn(0.65f, 1.85f)
            val maxThumbH = (dm.heightPixels * 0.66f).toInt().coerceAtLeast((500 * dm.density).toInt())
            val rawH = (colW * pageAspect).toInt().coerceAtLeast((200 * dm.density).toInt())
            val thumbH = rawH.coerceAtMost(maxThumbH)
            val thumbW = (thumbH / pageAspect).toInt().coerceIn(140, colW)

            val lp = holder.thumbFrame.layoutParams
            if (lp.width != thumbW || lp.height != thumbH) {
                lp.width = thumbW
                lp.height = thumbH
                holder.thumbFrame.layoutParams = lp
            }

            val isCur = targetPage.id == currentPageId
            val padPx = (2 * dm.density).toInt()
            holder.thumbFrame.setBackgroundResource(
                if (isCur) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_thumb,
            )
            holder.thumbFrame.setPadding(padPx, padPx, padPx, padPx)

            holder.overlay.setMatchBoxes(hit.matchBoxes)
            holder.pageLabel.text = "Page ${hit.pageIndex + 1}"

            val cacheKey = NotebookThumbnailCache.buildSearchPreviewKey(targetPage, editorWidthPx, editorHeightPx)
            holder.thumbImg.tag = cacheKey
            val cached = NotebookThumbnailCache.getCached(cacheKey)
            if (cached != null) {
                holder.thumbImg.setImageBitmap(cached)
            } else {
                holder.thumbImg.setImageDrawable(null)
                NotebookThumbnailCache.loadSearchPreviewAsync(
                    context = this@PageOverviewActivity,
                    repository = repository,
                    pdfPath = nb.pdfPath,
                    page = targetPage,
                    editorWidthPx = editorWidthPx,
                    editorHeightPx = editorHeightPx,
                    isStillNeeded = { holder.thumbImg.tag == cacheKey },
                ) { loadedKey, bmp ->
                    if (holder.thumbImg.tag == loadedKey && bmp != null && !bmp.isRecycled) {
                        holder.thumbImg.setImageBitmap(bmp)
                    }
                }
            }

            // Quietly pre-warm the next row of crisp search previews for fast scrolling
            val pfStart = position + cols
            val pfEnd = (pfStart + cols - 1).coerceAtMost(mergedSearchHits.lastIndex)
            for (pfIdx in pfStart..pfEnd) {
                val pfHit = mergedSearchHits[pfIdx]
                val pfPage = pages.firstOrNull { it.id == pfHit.pageId } ?: pages.getOrNull(pfHit.pageIndex) ?: continue
                NotebookThumbnailCache.prefetchSearchPreview(
                    context = this@PageOverviewActivity,
                    repository = repository,
                    pdfPath = nb.pdfPath,
                    page = pfPage,
                    editorWidthPx = editorWidthPx,
                    editorHeightPx = editorHeightPx,
                )
            }

            holder.root.setOnClickListener {
                finishWithSelectedPage(hit.pageIndex, hit.anchorY)
            }
        }

        inner class VH(
            val root: LinearLayout,
            val thumbFrame: FrameLayout,
            val thumbImg: ImageView,
            val overlay: SearchMatchHighlightOverlayView,
            val pageLabel: TextView,
        ) : RecyclerView.ViewHolder(root)
    }

    /**
     * Crisp monochrome E-Ink overlay rendered on top of large Search Result page previews,
     * highlighting the exact coordinates where the search query appears on that page.
     */
    private class SearchMatchHighlightOverlayView(context: Context) : View(context) {
        private var boxes: List<PdfTextSearchEngine.MatchBox> = emptyList()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x26000000
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = (1.5f * resources.displayMetrics.density).coerceAtLeast(1.8f)
        }
        private val drawRect = RectF()

        fun setMatchBoxes(newBoxes: List<PdfTextSearchEngine.MatchBox>) {
            boxes = newBoxes
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (boxes.isEmpty() || width <= 0 || height <= 0) return
            val dp = resources.displayMetrics.density
            val pad = 2.0f * dp
            val minW = 14f * dp
            val minH = 9f * dp
            val radius = 2.0f * dp
            val wf = width.toFloat()
            val hf = height.toFloat()

            for (box in boxes) {
                val p = PdfTextSearchEngine.projectBoxToCanvas(box, wf, hf)
                var l = p[0] - pad
                var t = p[1] - pad
                var r = p[2] + pad
                var b = p[3] + pad
                if (r - l < minW) {
                    val cx = (l + r) * 0.5f
                    l = cx - minW * 0.5f
                    r = cx + minW * 0.5f
                }
                if (b - t < minH) {
                    val cy = (t + b) * 0.5f
                    t = cy - minH * 0.5f
                    b = cy + minH * 0.5f
                }
                drawRect.set(
                    l.coerceIn(1f, wf - 2f),
                    t.coerceIn(1f, hf - 2f),
                    r.coerceIn(2f, wf - 1f),
                    b.coerceIn(2f, hf - 1f),
                )
                canvas.drawRoundRect(drawRect, radius, radius, fillPaint)
                canvas.drawRoundRect(drawRect, radius, radius, strokePaint)
            }
        }
    }

    companion object {
        const val EXTRA_NOTEBOOK_ID = "extra_notebook_id"
        const val EXTRA_CURRENT_PAGE_INDEX = "extra_current_page_index"
        const val EXTRA_EDITOR_WIDTH_PX = "extra_editor_width_px"
        const val EXTRA_EDITOR_HEIGHT_PX = "extra_editor_height_px"
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        const val TAB_THUMBNAILS = "thumbnails"
        const val TAB_OUTLINE = "outline"
        const val TAB_BOOKMARKS = "bookmarks"
        const val TAB_SEARCH = "search"
        const val RESULT_SELECTED_PAGE_INDEX = "result_selected_page_index"
        const val RESULT_PAGES_MODIFIED = "result_pages_modified"
        const val RESULT_TARGET_ANCHOR_Y = "result_target_anchor_y"

        private const val PREFS_NAME = "inkcraft_page_overview_prefs"
        private const val KEY_GRID_SPAN = "grid_span_count"
    }
}
