package com.inkcraft.onyx.pen;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.SurfaceView;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.inkcraft.onyx.data.PdfPageRenderer;
import com.inkcraft.onyx.model.ContinuousPageMapper;
import com.inkcraft.onyx.model.EinkPartialRefreshMode;
import com.inkcraft.onyx.model.PageHistory;
import com.inkcraft.onyx.model.PageImage;
import com.inkcraft.onyx.model.PageTemplate;
import com.inkcraft.onyx.model.ShapeLayerOrder;
import com.inkcraft.onyx.model.StudyTape;
import com.inkcraft.onyx.model.StudyTapeRenderer;
import com.inkcraft.onyx.model.TemplateRenderer;
import com.inkcraft.onyx.model.ViewportState;
import com.inkcraft.onyx.pen.data.InteractiveMode;
import com.inkcraft.onyx.pen.data.ShapeFactory;
import com.inkcraft.onyx.pen.data.ShapeTexture;
import com.inkcraft.onyx.pen.data.StrokeColor;
import com.inkcraft.onyx.pen.erase.data.EraseTypes;
import com.inkcraft.onyx.pen.erase.util.EraserTrackHelper;
import com.inkcraft.onyx.pen.helper.RendererHelper;
import com.inkcraft.onyx.pen.shape.Shape;
import com.inkcraft.onyx.pen.util.PenInfoUtils;
import com.onyx.android.sdk.api.device.epd.EpdController;
import com.onyx.android.sdk.api.device.epd.UpdateMode;
import com.onyx.android.sdk.data.PenConstant;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.device.Device;
import com.onyx.android.sdk.pen.RawInputCallback;
import com.onyx.android.sdk.pen.TouchHelper;
import com.onyx.android.sdk.pen.data.TouchPointList;
import com.onyx.android.sdk.pen.style.StrokeStyle;
import com.onyx.android.sdk.rx.RxScheduler;
import com.onyx.android.sdk.utils.BitmapUtils;
import com.onyx.android.sdk.utils.CanvasUtils;
import com.onyx.android.sdk.utils.Debug;
import com.onyx.android.sdk.utils.ResManager;
import com.onyx.android.sdk.utils.ViewUtils;

import org.greenrobot.eventbus.EventBus;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.reactivex.Observable;
import io.reactivex.Scheduler;

public class PenManager {
    private static final float PARTIAL_REFRESH_MAX_AREA_RATIO = 0.90f;
    private static final Float ERASE_PEN_OPACITY = 0.5F;
    private static final Float ERASE_PEN_BLACK_OPACITY = 0.1F;

    private EventBus eventBus;
    private RxScheduler rxScheduler;
    private RendererHelper rendererHelper;

    private SurfaceView surfaceView;
    private TouchHelper touchHelper;
    private boolean hostSurfaceAttached;
    private boolean rawSessionNeedsRestart;
    private final Rect lastAttachedGlobalRect = new Rect();
    private volatile int logicalPageHeightPx = 0;

    private InteractiveMode currentMode = InteractiveMode.SCRIBBLE;

    private List<Shape> drawShape = new ArrayList<>();
    private final PageHistory<Shape> pageHistory = new PageHistory<>();
    private volatile PageTemplate pageTemplate = PageTemplate.BLANK;
    private volatile String currentPdfPath = null;
    private volatile int currentPdfPageIndex = -1;
    private final List<PageImage> pageImages = new ArrayList<>();
    private final List<StudyTape> pageTapes = new ArrayList<>();
    private final Map<String, Bitmap> imageBitmapCache = new HashMap<>();
    private volatile ViewportState viewportState = ViewportState.Companion.getIDENTITY();
    private volatile PageStateListener pageStateListener;

    // Continuous A4 Infinite Vertical Scroll mode (bottom/main notebook)
    public static final class ContinuousPageMeta {
        @NonNull
        public final String pageId;
        public final int pageIndex;
        @NonNull
        public PageTemplate template;
        @Nullable
        public final String pdfPath;
        public final int pdfPageIndex;

        public ContinuousPageMeta(
                @NonNull String pageId,
                int pageIndex,
                @NonNull PageTemplate template,
                @Nullable String pdfPath,
                int pdfPageIndex) {
            this.pageId = pageId;
            this.pageIndex = pageIndex;
            this.template = template;
            this.pdfPath = pdfPath;
            this.pdfPageIndex = pdfPageIndex;
        }
    }

    private volatile boolean continuousModeEnabled = false;
    private volatile int continuousA4HeightPx = 0;
    private final List<ContinuousPageMeta> continuousPages = new ArrayList<>();
    private final Paint pageBreakLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pageBreakPillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pageBreakPillBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pageBreakTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // Unified Single-SurfaceView Dual-Pane 50/50 Split Screen state (0ms hardware ink in BOTH halves!)
    private static final int SPLIT_DIVIDER_HALF_PX = 2;
    private volatile boolean splitModeEnabled = false;
    private volatile int splitTopBarHeightPx = 0;
    private volatile boolean activeInputOnTopPane = false;
    private List<Shape> splitDrawShape = new ArrayList<>();
    private final PageHistory<Shape> splitPageHistory = new PageHistory<>();
    private volatile PageTemplate splitPageTemplate = PageTemplate.BLANK;
    private volatile String splitPdfPath = null;
    private volatile int splitPdfPageIndex = -1;
    private final List<PageImage> splitPageImages = new ArrayList<>();
    private final List<StudyTape> splitPageTapes = new ArrayList<>();
    private volatile ViewportState splitViewportState = ViewportState.Companion.getIDENTITY();
    private volatile PageStateListener splitPageStateListener;
    private final Paint splitDividerPaint = new Paint();

    // Hardware-blit dirty-rect Lasso drag preview cache (30fps monochrome E-Ink smoothness)
    private static final float LASSO_FLOAT_PAD_PX = 16f;
    private static final float LASSO_HANDLE_HALF_PX = 11f;
    private Bitmap lassoDragBaseBitmap;
    private Bitmap lassoDragFloatBitmap;
    private final RectF lassoOrigSelScreenRect = new RectF();
    private final RectF lassoLastBlittedScreenRect = new RectF();
    private final Paint lassoDragBoxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoDragHandleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoDragHandleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoDragImgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final Object floatingOverlayLock = new Object();
    @Nullable
    private Bitmap floatingOverlayBitmap = null;
    private final Rect floatingOverlayRect = new Rect();
    @Nullable
    private Runnable pendingRegionDeghostRunnable = null;

    private volatile boolean hardwareHandwritingPrimed = false;
    @Nullable
    private volatile HandwritingPrimeListener handwritingPrimeListener = null;
    @Nullable
    private volatile UpdateMode appliedSurfaceUpdateMode = null;

    public interface HandwritingPrimeListener {
        void onHandwritingPrimedChanged(boolean primed);
    }

    public interface PageStateListener {
        void onPageStateChanged(boolean canUndo, boolean canRedo, int shapeCount, boolean mutated);
    }

    public PenManager(EventBus eventBus) {
        this.eventBus = eventBus;
        lassoDragBoxPaint.setColor(Color.BLACK);
        lassoDragBoxPaint.setStyle(Paint.Style.STROKE);
        lassoDragBoxPaint.setStrokeWidth(3f);
        lassoDragHandleFill.setColor(Color.BLACK);
        lassoDragHandleFill.setStyle(Paint.Style.FILL);
        lassoDragHandleStroke.setColor(Color.WHITE);
        lassoDragHandleStroke.setStyle(Paint.Style.STROKE);
        lassoDragHandleStroke.setStrokeWidth(2.5f);
        splitDividerPaint.setColor(Color.BLACK);
        splitDividerPaint.setStyle(Paint.Style.FILL);
        pageBreakLinePaint.setColor(0xFF444444);
        pageBreakLinePaint.setStyle(Paint.Style.STROKE);
        pageBreakLinePaint.setStrokeWidth(2.4f);
        pageBreakLinePaint.setPathEffect(new android.graphics.DashPathEffect(new float[]{14f, 10f}, 0f));
        pageBreakPillBgPaint.setColor(Color.WHITE);
        pageBreakPillBgPaint.setStyle(Paint.Style.FILL);
        pageBreakPillBorderPaint.setColor(0xFF555555);
        pageBreakPillBorderPaint.setStyle(Paint.Style.STROKE);
        pageBreakPillBorderPaint.setStrokeWidth(1.8f);
        pageBreakTextPaint.setColor(Color.BLACK);
        pageBreakTextPaint.setTextSize(26f);
        pageBreakTextPaint.setFakeBoldText(true);
        pageBreakTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setPageStateListener(PageStateListener listener) {
        this.pageStateListener = listener;
    }

    public void setHandwritingPrimeListener(@Nullable HandwritingPrimeListener listener) {
        this.handwritingPrimeListener = listener;
        if (listener != null) {
            listener.onHandwritingPrimedChanged(hardwareHandwritingPrimed);
        }
    }

    public boolean isHardwareHandwritingPrimed() {
        return hardwareHandwritingPrimed;
    }

    public void markHardwareHandwritingPrimed() {
        setHardwareHandwritingPrimed(true);
    }

    public void setHardwareHandwritingPrimed(boolean primed) {
        if (this.hardwareHandwritingPrimed == primed) {
            return;
        }
        this.hardwareHandwritingPrimed = primed;
        HandwritingPrimeListener listener = this.handwritingPrimeListener;
        if (listener != null) {
            listener.onHandwritingPrimedChanged(primed);
        }
    }

    private void applySurfaceUpdateMode(@Nullable UpdateMode mode) {
        SurfaceView sv = getSurfaceView();
        if (sv == null) {
            appliedSurfaceUpdateMode = null;
            return;
        }
        if (mode == null) {
            if (appliedSurfaceUpdateMode != null) {
                appliedSurfaceUpdateMode = null;
                try {
                    EpdController.resetViewUpdateMode(sv);
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (appliedSurfaceUpdateMode != mode) {
            appliedSurfaceUpdateMode = mode;
            try {
                EpdController.setViewDefaultUpdateMode(sv, mode);
            } catch (Throwable ignored) {
            }
        }
    }

    public void setSplitPageStateListener(PageStateListener listener) {
        this.splitPageStateListener = listener;
    }

    public boolean isSplitModeEnabled() {
        return splitModeEnabled;
    }

    public int getSplitDividerY() {
        int h = getCanvasHeight();
        if (!splitModeEnabled || h <= 0) {
            return 0;
        }
        int topStart = Math.max(0, splitTopBarHeightPx);
        return topStart + (h - topStart) / 2;
    }

    public boolean isScreenYInTopPane(float screenY) {
        return splitModeEnabled && screenY < getSplitDividerY();
    }

    public Rect getPaneRect(boolean topPane) {
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        if (w <= 0 || h <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        if (!splitModeEnabled) {
            return new Rect(0, 0, w, h);
        }
        int topStart = Math.max(0, splitTopBarHeightPx);
        int midY = getSplitDividerY();
        if (topPane) {
            return new Rect(0, topStart, w, Math.max(topStart, midY - SPLIT_DIVIDER_HALF_PX));
        }
        return new Rect(0, Math.min(h, midY + SPLIT_DIVIDER_HALF_PX), w, h);
    }

    public int getPaneTopY(boolean topPane) {
        return getPaneRect(topPane).top;
    }

    public int getActivePaneTopY() {
        return getPaneTopY(isActiveInputOnTopPane());
    }

    public boolean isActiveInputOnTopPane() {
        return splitModeEnabled && activeInputOnTopPane;
    }

    public void setActiveInputOnTopPane(boolean topPane) {
        this.activeInputOnTopPane = splitModeEnabled && topPane;
    }

    public void selectActiveInputPaneByScreenY(float screenY) {
        if (!splitModeEnabled) {
            this.activeInputOnTopPane = false;
            return;
        }
        this.activeInputOnTopPane = (screenY < getSplitDividerY());
    }

    public PageTemplate getPageTemplate() {
        return pageTemplate;
    }

    public void setPageTemplate(PageTemplate template) {
        this.pageTemplate = template != null ? template : PageTemplate.BLANK;
    }

    public void setPdfBackground(@Nullable String pdfPath, int pdfPageIndex) {
        this.currentPdfPath = pdfPath;
        this.currentPdfPageIndex = pdfPageIndex;
    }

    public void setLogicalPageHeightPx(int heightPx) {
        this.logicalPageHeightPx = Math.max(0, heightPx);
    }

    public int getLogicalPageHeightPx() {
        return logicalPageHeightPx;
    }

    public int getLogicalPageHeight(int fallbackHeight) {
        return Math.max(fallbackHeight, logicalPageHeightPx);
    }

    public boolean isContinuousModeEnabled() {
        return continuousModeEnabled;
    }

    public int getContinuousA4PageHeight() {
        if (continuousA4HeightPx > 0) {
            return continuousA4HeightPx;
        }
        int h = getCanvasHeight();
        return h > 0 ? h : 2480;
    }

    public int getContinuousPageCount() {
        synchronized (continuousPages) {
            return continuousPages.size();
        }
    }

    /**
     * Total scrollable content height in page-space pixels for the requested pane.
     * In Continuous A4 Scroll mode, spans ALL A4 pages stacked vertically.
     */
    public int getTotalContentHeight(boolean topPane) {
        if (!topPane && continuousModeEnabled) {
            int count = getContinuousPageCount();
            if (count > 0) {
                return count * getContinuousA4PageHeight();
            }
        }
        return getLogicalPageHeight(getCanvasHeight());
    }

    public ViewportState getViewportState() {
        return viewportState;
    }

    public ViewportState getViewportState(boolean topPane) {
        return (splitModeEnabled && topPane) ? splitViewportState : viewportState;
    }

    public ViewportState getActiveViewportState() {
        return getViewportState(isActiveInputOnTopPane());
    }

    public float getViewportScale() {
        return getActiveViewportState().getScale();
    }

    public TouchPoint screenToPagePoint(TouchPoint src) {
        return screenToPanePagePoint(src, isActiveInputOnTopPane());
    }

    public TouchPoint screenToPanePagePoint(TouchPoint src, boolean topPane) {
        if (src == null) {
            return null;
        }
        ViewportState vp = getViewportState(topPane);
        int paneTop = getPaneTopY(topPane);
        TouchPoint copy = new TouchPoint(src);
        if (vp.isZoomed() || paneTop != 0) {
            copy.x = vp.screenToPageX(src.x);
            copy.y = vp.screenToPageY(src.y - paneTop);
        }
        return copy;
    }

    public TouchPointList screenToPagePoints(TouchPointList src) {
        return screenToPanePagePoints(src, isActiveInputOnTopPane());
    }

    public TouchPointList screenToPanePagePoints(TouchPointList src, boolean topPane) {
        TouchPointList out = new TouchPointList();
        if (src == null) {
            return out;
        }
        ViewportState vp = getViewportState(topPane);
        int paneTop = getPaneTopY(topPane);
        boolean transform = vp.isZoomed() || paneTop != 0;
        for (TouchPoint p : src.getPoints()) {
            if (p == null) {
                continue;
            }
            TouchPoint copy = new TouchPoint(p);
            if (transform) {
                copy.x = vp.screenToPageX(p.x);
                copy.y = vp.screenToPageY(p.y - paneTop);
            }
            out.add(copy);
        }
        return out;
    }

    public RectF pageRectToScreen(@Nullable RectF pageRect) {
        return panePageRectToScreen(pageRect, isActiveInputOnTopPane());
    }

    public RectF panePageRectToScreen(@Nullable RectF pageRect, boolean topPane) {
        if (pageRect == null) {
            return null;
        }
        ViewportState vp = getViewportState(topPane);
        int paneTop = getPaneTopY(topPane);
        RectF out = vp.isZoomed() ? vp.pageRectToScreen(pageRect) : new RectF(pageRect);
        if (paneTop != 0) {
            out.offset(0f, paneTop);
        }
        return out;
    }

    public List<PageImage> getPageImagesSnapshot() {
        synchronized (pageImages) {
            return new ArrayList<>(pageImages);
        }
    }

    public List<PageImage> getSplitPageImagesSnapshot() {
        synchronized (splitPageImages) {
            return new ArrayList<>(splitPageImages);
        }
    }

    public List<StudyTape> getPageTapesSnapshot(boolean topPane) {
        List<StudyTape> src = (splitModeEnabled && topPane) ? splitPageTapes : pageTapes;
        synchronized (src) {
            return new ArrayList<>(src);
        }
    }

    @WorkerThread
    public void updatePageTapesAndRender(boolean topPane, @Nullable List<StudyTape> tapes) {
        updatePageTapesPartial(topPane, tapes, null);
    }

    /**
     * Updates Study Tape state and performs a localized partial E-Ink refresh ONLY over
     * [dirtyPageRect] (using HAND_WRITING_REPAINT_MODE while keeping hardware raw drawing armed),
     * eliminating full-screen flashes when revealing, hiding, adding, or deleting a Study Tape!
     */
    @WorkerThread
    public void updatePageTapesPartial(
            boolean topPane,
            @Nullable List<StudyTape> tapes,
            @Nullable RectF dirtyPageRect) {
        boolean targetTop = splitModeEnabled && topPane;
        List<StudyTape> dst = targetTop ? splitPageTapes : pageTapes;
        synchronized (dst) {
            dst.clear();
            if (tapes != null) {
                dst.addAll(tapes);
            }
        }
        getRenderContext().eraseArgs = null;
        Bitmap bitmap = getRenderContext().bitmap;
        RectF screenDirty = (dirtyPageRect != null) ? panePageRectToScreen(dirtyPageRect, targetTop) : null;
        if (dirtyPageRect != null && screenDirty != null && bitmap != null
                && !shouldUseFullRefresh(screenDirty, bitmap.getWidth(), bitmap.getHeight())) {
            RectF refreshScreenRect = redrawDirtyRegionToBitmap(targetTop, dirtyPageRect);
            try {
                if (refreshScreenRect != null) {
                    refreshPartial(refreshScreenRect);
                    return;
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        boolean wasRaw = isRawDrawingRenderEnabled();
        setRawDrawingRenderEnabled(false);
        redrawAllShapesToBitmap();
        renderToScreen();
        if (wasRaw) {
            setRawDrawingRenderEnabled(true);
        }
    }

    public List<PageImage> getPaneImagesSnapshot(boolean topPane) {
        return (splitModeEnabled && topPane) ? getSplitPageImagesSnapshot() : getPageImagesSnapshot();
    }

    /**
     * Commits a Hold-to-Snap geometric shape, clears the rough raw overlay ink ONLY in the shape's
     * dirty rectangle via refreshPartial(), and optionally keeps raw drawing live.
     */
    @WorkerThread
    public void commitSnappedShapeAndRefresh(@NonNull Shape snappedShape, @Nullable RectF roughPageBounds) {
        commitSnappedShapeAndRefresh(snappedShape, roughPageBounds, true);
    }

    @WorkerThread
    public void commitSnappedShapeAndRefresh(
            @NonNull Shape snappedShape,
            @Nullable RectF roughPageBounds,
            boolean resumeRawRenderAfter) {
        List<Shape> targetList = getDrawShape();
        List<Shape> before = new ArrayList<>(targetList);
        targetList.add(snappedShape);
        RectF dirty = null;
        if (roughPageBounds != null && !roughPageBounds.isEmpty()) {
            dirty = new RectF(roughPageBounds);
        }
        if (snappedShape.getBoundingRect() != null) {
            if (dirty == null) {
                dirty = new RectF(snappedShape.getBoundingRect());
            } else {
                dirty.union(snappedShape.getBoundingRect());
            }
        }
        float pad = Math.max(24f, snappedShape.getRenderStrokeWidth() + 14f);
        if (dirty != null) {
            dirty.inset(-pad, -pad);
        }
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        if (!resumeRawRenderAfter) {
            // Caller (e.g. Live Auto-Shape de-ghosting cleanup) will render a crisp Regal/GC frame
            // and re-enable raw drawing ONLY AFTER SurfaceFlinger finishes compositing.
            redrawAllShapesToBitmap();
            renderToScreen();
        } else if (dirty != null && getRenderContext().bitmap != null) {
            RectF screenRefresh = redrawDirtyRegionToBitmap(dirty);
            try {
                if (screenRefresh != null) {
                    refreshPartial(screenRefresh);
                } else {
                    redrawAllShapesToBitmap();
                    renderToScreen();
                }
            } catch (Exception e) {
                e.printStackTrace();
                redrawAllShapesToBitmap();
                renderToScreen();
            }
        } else {
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        if (resumeRawRenderAfter) {
            setRawDrawingRenderEnabled(true);
        }
        recordHistoryBeforeMutation(before);
    }

    /**
     * Atomically evaluates a detected Scribble-to-Erase gesture against existing strokes on the page.
     *  - If the scribble intersects >= 1 existing strokes: erases them, clears the raw scribble ink
     *    via partial E-Ink refresh, records Undo history, and returns true.
     *  - If the scribble touched NO existing strokes (empty paper): commits [fallbackShape] as normal ink
     *    and returns false (preventing false positives when doodling or shading on blank space).
     */
    @WorkerThread
    public boolean tryScribbleEraseOrCommitShape(
            @NonNull TouchPointList scribblePagePoints,
            @NonNull Shape fallbackShape) {
        List<TouchPoint> raw = scribblePagePoints.getPoints();
        if (raw == null || raw.isEmpty()) {
            commitShapeDirectly(fallbackShape);
            return false;
        }
        RectF scribbleBox = null;
        TouchPointList sampled = new TouchPointList();
        int step = Math.max(1, raw.size() / 64);
        for (int i = 0; i < raw.size(); i += step) {
            TouchPoint p = raw.get(i);
            if (p == null) continue;
            sampled.add(p);
            if (scribbleBox == null) {
                scribbleBox = new RectF(p.x, p.y, p.x, p.y);
            } else {
                scribbleBox.union(p.x, p.y);
            }
        }
        TouchPoint lastPt = raw.get(raw.size() - 1);
        if (lastPt != null && sampled.size() > 0 && sampled.get(sampled.size() - 1) != lastPt) {
            sampled.add(lastPt);
            if (scribbleBox == null) {
                scribbleBox = new RectF(lastPt.x, lastPt.y, lastPt.x, lastPt.y);
            } else {
                scribbleBox.union(lastPt.x, lastPt.y);
            }
        }
        List<Shape> targetList = getDrawShape();
        if (scribbleBox == null || targetList.isEmpty()) {
            commitShapeDirectly(fallbackShape);
            return false;
        }

        float hitRadius = Math.max(20f, fallbackShape.getRenderStrokeWidth() * 1.4f);
        RectF expandedBox = new RectF(scribbleBox);
        expandedBox.inset(-hitRadius, -hitRadius);

        List<Shape> erased = new ArrayList<>();
        for (Shape existing : targetList) {
            if (existing == null || existing.getBoundingRect() == null) continue;
            RectF sr = new RectF(existing.getBoundingRect());
            float pad = Math.max(8f, existing.getRenderStrokeWidth() * 0.5f + hitRadius);
            sr.inset(-pad, -pad);
            if (!RectF.intersects(sr, expandedBox)) continue;
            if (existing.hitTestPoints(sampled, hitRadius)) {
                erased.add(existing);
            }
        }

        if (erased.isEmpty()) {
            commitShapeDirectly(fallbackShape);
            return false;
        }

        List<Shape> before = new ArrayList<>(targetList);
        targetList.removeAll(erased);

        RectF dirty = new RectF(scribbleBox);
        for (Shape s : erased) {
            if (s.getBoundingRect() != null) {
                dirty = unionShapeRect(dirty, s);
            }
        }
        float dirtyPad = Math.max(24f, fallbackShape.getRenderStrokeWidth() + 14f);
        dirty.inset(-dirtyPad, -dirtyPad);

        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        if (getRenderContext().bitmap != null) {
            RectF screenRefresh = redrawDirtyRegionToBitmap(dirty);
            try {
                if (screenRefresh != null) {
                    refreshPartial(screenRefresh);
                } else {
                    redrawAllShapesToBitmap();
                    renderToScreen();
                }
            } catch (Exception e) {
                e.printStackTrace();
                redrawAllShapesToBitmap();
                renderToScreen();
            }
        }
        setRawDrawingRenderEnabled(true);
        forceRawDrawingEnabled();
        recordHistoryBeforeMutation(before);
        return true;
    }

    @WorkerThread
    private void commitShapeDirectly(@NonNull Shape shape) {
        List<Shape> targetList = getDrawShape();
        List<Shape> before = new ArrayList<>(targetList);
        activeRenderMode(InteractiveMode.SCRIBBLE);
        targetList.add(shape);
        List<Shape> single = new ArrayList<>(1);
        single.add(shape);
        renderShapesWithViewport(single);
        recordHistoryBeforeMutation(before);
    }

    /**
     * Arms zero-latency Onyx hardware raw drawing with STROKE_STYLE_DASH for instant Lasso loops!
     */
    @WorkerThread
    public void applyLassoDashParams(@Nullable List<Rect> excludeRects) {
        if (getTouchHelper() == null || getSurfaceView() == null) {
            return;
        }
        if (!getTouchHelper().isRawDrawingCreated()) {
            getTouchHelper().restartRawDrawing();
        }
        Rect limitRect = ViewUtils.localVisibleRect(getSurfaceView());
        List<Rect> excludes = excludeRects != null ? new ArrayList<>(excludeRects) : new ArrayList<>();
        ensureNonEmptyExcludeRects(excludes, getSurfaceView());
        PenBundle.getInstance().setExcludeRectList(excludes);
        getTouchHelper().setLimitRect(limitRect, excludes);
        setBrushRawDrawingEnabled(true);
        setRawDrawingEnabled(true);
        setStrokeStyle(TouchHelper.STROKE_STYLE_DASH);
        setStrokeWidthPx(PenConstant.DASH_STROKE_WIDTH);
        setStrokeColor(Color.BLACK);
        setRawDrawingRenderEnabled(true);
        setRawInputReaderEnable(true);
        forceRawDrawingEnabled();
    }

    @WorkerThread
    public void clearHardwareRawOverlay() {
        setRawDrawingRenderEnabled(false);
    }

    @WorkerThread
    public void restoreNormalExcludeRect(@Nullable View floatMenuLayout) {
        List<View> views = new ArrayList<>();
        if (floatMenuLayout != null) {
            views.add(floatMenuLayout);
        }
        setExcludeRectViews(views);
    }

    @WorkerThread
    public void setExcludeRectViews(@Nullable List<View> overlayViews) {
        if (getTouchHelper() == null || getSurfaceView() == null) {
            return;
        }
        SurfaceView sv = getSurfaceView();
        Rect limitRect = new Rect(0, 0, sv.getWidth(), sv.getHeight());
        int[] svLoc = new int[2];
        int[] vLoc = new int[2];
        sv.getLocationInWindow(svLoc);
        List<Rect> excludeRectList = new ArrayList<>();
        if (overlayViews != null) {
            for (View v : overlayViews) {
                if (v != null && v.getVisibility() == View.VISIBLE && v.getWidth() > 0 && v.getHeight() > 0) {
                    v.getLocationInWindow(vLoc);
                    int l = Math.max(0, vLoc[0] - svLoc[0]);
                    int t = Math.max(0, vLoc[1] - svLoc[1]);
                    int r = Math.min(sv.getWidth(), l + v.getWidth());
                    int b = Math.min(sv.getHeight(), t + v.getHeight());
                    if (r > l && b > t) {
                        excludeRectList.add(new Rect(l, t, r, b));
                    }
                }
            }
        }
        ensureNonEmptyExcludeRects(excludeRectList, sv);
        PenBundle.getInstance().setExcludeRectList(excludeRectList);
        getTouchHelper().setLimitRect(limitRect, excludeRectList);
    }

    /**
     * Onyx `RawInputReader.setExcludeRect(List)` skips native updates when the list is empty,
     * leaving previous exclude rects active! Providing a 1x1 bottom-right sentinel pixel forces
     * Onyx to unconditionally overwrite/clear any prior exclude region (e.g. a dismissed popover).
     */
    private static void ensureNonEmptyExcludeRects(@NonNull List<Rect> excludeRectList, @Nullable SurfaceView sv) {
        if (!excludeRectList.isEmpty() || sv == null) {
            return;
        }
        int w = sv.getWidth();
        int h = sv.getHeight();
        if (w > 2 && h > 2) {
            excludeRectList.add(new Rect(w - 1, h - 1, w, h));
        }
    }

    /**
     * Renders the clean page WITHOUT the selected items ONCE directly to SurfaceView when a Lasso
     * drag/resize starts, boosting template grid contrast so grid lines stay razor-visible while
     * Onyx A2 / UpdateMode.ANIMATION_QUALITY is active (without modifying the normal Regal bitmap).
     */
    @WorkerThread
    public void liftSelectedOffSurface(
            @NonNull List<Shape> unselectedShapes,
            @NonNull List<PageImage> unselectedImages) {
        renderFastModeSurface(unselectedShapes, unselectedImages);
    }

    /**
     * Renders a temporary one-shot SurfaceView frame using high-contrast A2-proof template lines
     * behind all images and strokes, leaving the permanent Regal renderContext.bitmap untouched.
     */
    @WorkerThread
    private void renderFastModeSurface(
            @NonNull List<Shape> activePaneShapes,
            @NonNull List<PageImage> activePaneImages) {
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        SurfaceView sv = getSurfaceView();
        if (w <= 0 || h <= 0 || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        setRawDrawingRenderEnabled(false);
        Bitmap baseBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        baseBmp.setDensity(Bitmap.DENSITY_NONE);
        try {
            Canvas baseCanvas = new Canvas(baseBmp);
            boolean activeTop = isActiveInputOnTopPane();
            if (splitModeEnabled) {
                // Draw the OTHER pane intact first
                boolean otherTop = !activeTop;
                drawPaneBackgroundAndImages(baseCanvas, otherTop, w, h, null, getPaneImagesSnapshot(otherTop), true);
                List<Shape> otherShapes = otherTop ? splitDrawShape : drawShape;
                if (!otherShapes.isEmpty()) {
                    renderShapesIntoPaneCanvas(baseBmp, baseCanvas, otherTop, otherShapes);
                }
                drawPaneStudyTapes(baseCanvas, otherTop, w, h);
                // Draw the ACTIVE pane with requested shapes/images + bold A2-safe template
                drawPaneBackgroundAndImages(baseCanvas, activeTop, w, h, null, activePaneImages, true);
                if (!activePaneShapes.isEmpty()) {
                    renderShapesIntoPaneCanvas(baseBmp, baseCanvas, activeTop, activePaneShapes);
                }
                drawPaneStudyTapes(baseCanvas, activeTop, w, h);
                drawSplitDividerLine(baseCanvas, w);
            } else {
                drawPaneBackgroundAndImages(baseCanvas, false, w, h, null, activePaneImages, true);
                if (!activePaneShapes.isEmpty()) {
                    renderShapesIntoPaneCanvas(baseBmp, baseCanvas, false, activePaneShapes);
                }
                drawPaneStudyTapes(baseCanvas, false, w, h);
            }
            Canvas svCanvas = CanvasUtils.lockHardwareCanvas(sv.getHolder(), null);
            if (svCanvas != null) {
                try {
                    Rect full = new Rect(0, 0, baseBmp.getWidth(), baseBmp.getHeight());
                    svCanvas.drawBitmap(baseBmp, full, full, null);
                } finally {
                    EpdController.enablePost(sv, 1);
                    CanvasUtils.unlockCanvasAndPost(sv, svCanvas);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            BitmapUtils.recycle(baseBmp);
        }
    }

    /**
     * Pre-renders unselected background + tightly cropped floating selection once on ACTION_DOWN,
     * then switches ONLY SurfaceView to UpdateMode.ANIMATION_MONO for silky-smooth ~30fps dirty-rect blitting.
     */
    @WorkerThread
    public void beginLassoDragPreview(
            @NonNull List<Shape> unselectedShapes,
            @NonNull List<PageImage> unselectedImages,
            @NonNull List<Shape> selectedShapes,
            @NonNull List<PageImage> selectedImages,
            @NonNull RectF selectionPageBounds) {
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        SurfaceView sv = getSurfaceView();
        if (w <= 0 || h <= 0 || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        recycleLassoDragBitmaps();

        ViewportState vp = viewportState;

        // 1. Pre-render clean background WITH selected strokes/images lifted off it
        Bitmap baseBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        baseBmp.setDensity(Bitmap.DENSITY_NONE);
        Canvas baseCanvas = new Canvas(baseBmp);
        drawBackgroundAndSpecificImages(baseCanvas, w, h, unselectedImages);
        if (!unselectedShapes.isEmpty()) {
            renderShapesIntoCanvas(baseBmp, baseCanvas, unselectedShapes, vp);
        }
        lassoDragBaseBitmap = baseBmp;

        // 2. Pre-render ONLY the selected items into a tightly cropped transparent bitmap using real Onyx renderers
        RectF selScreen = pageRectToScreen(selectionPageBounds);
        if (selScreen == null || selScreen.isEmpty()) {
            selScreen = new RectF(0f, 0f, 100f, 100f);
        }
        lassoOrigSelScreenRect.set(selScreen);
        RectF padded = new RectF(selScreen);
        padded.inset(-LASSO_FLOAT_PAD_PX, -LASSO_FLOAT_PAD_PX);

        float paddedW = Math.max(4f, padded.width());
        float paddedH = Math.max(4f, padded.height());
        int fw = Math.max(4, Math.min(w, (int) Math.ceil(paddedW)));
        int fh = Math.max(4, Math.min(h, (int) Math.ceil(paddedH)));

        Bitmap floatBmp = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888);
        Canvas floatCanvas = new Canvas(floatBmp);
        int save = floatCanvas.save();
        floatCanvas.scale(fw / paddedW, fh / paddedH);
        floatCanvas.translate(-padded.left, -padded.top);
        if (vp.isZoomed()) {
            floatCanvas.translate(vp.getOffsetX(), vp.getOffsetY());
            floatCanvas.scale(vp.getScale(), vp.getScale());
        }
        if (!selectedImages.isEmpty()) {
            for (PageImage img : selectedImages) {
                Bitmap imgBmp = getOrLoadImageBitmap(img.getFilePath());
                if (imgBmp != null && !imgBmp.isRecycled()) {
                    RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                    floatCanvas.drawBitmap(imgBmp, null, dst, lassoDragImgPaint);
                }
            }
        }
        if (!selectedShapes.isEmpty()) {
            RendererHelper helper = new RendererHelper();
            RendererHelper.RenderContext ctx = helper.getRenderContext();
            ctx.bitmap = floatBmp;
            ctx.canvas = floatCanvas;
            ctx.viewPoint = new Point(0, 0);
            for (Shape s : selectedShapes) {
                if (s != null) {
                    s.setTransparent(false);
                    s.render(ctx);
                }
            }
        }
        floatCanvas.restoreToCount(save);
        lassoDragFloatBitmap = floatBmp;
        lassoLastBlittedScreenRect.set(padded);

        applySurfaceUpdateMode(UpdateMode.ANIMATION_MONO);
        blitLassoDragFrame(selScreen);
    }

    /**
     * Blits ONLY the dirty union rectangle of the moved/resized selection directly to SurfaceView (~0.4ms/frame).
     */
    @WorkerThread
    public void updateLassoDragPreview(@NonNull RectF currentSelectionPageBounds) {
        RectF dstSelScreen = pageRectToScreen(currentSelectionPageBounds);
        if (dstSelScreen == null) {
            return;
        }
        blitLassoDragFrame(dstSelScreen);
    }

    @WorkerThread
    public void endLassoDragPreview() {
        applySurfaceUpdateMode(null);
        recycleLassoDragBitmaps();
    }

    private void blitLassoDragFrame(@NonNull RectF dstSelScreen) {
        SurfaceView sv = getSurfaceView();
        if (lassoDragBaseBitmap == null || lassoDragBaseBitmap.isRecycled()
                || lassoDragFloatBitmap == null || lassoDragFloatBitmap.isRecycled()
                || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        int w = lassoDragBaseBitmap.getWidth();
        int h = lassoDragBaseBitmap.getHeight();

        float sx = dstSelScreen.width() / Math.max(1f, lassoOrigSelScreenRect.width());
        float sy = dstSelScreen.height() / Math.max(1f, lassoOrigSelScreenRect.height());
        RectF paddedDst = new RectF(
                dstSelScreen.left - LASSO_FLOAT_PAD_PX * sx,
                dstSelScreen.top - LASSO_FLOAT_PAD_PX * sy,
                dstSelScreen.right + LASSO_FLOAT_PAD_PX * sx,
                dstSelScreen.bottom + LASSO_FLOAT_PAD_PX * sy
        );
        RectF boxDst = new RectF(dstSelScreen);
        boxDst.inset(-6f, -6f);

        RectF currentUnion = new RectF(paddedDst);
        currentUnion.union(boxDst);

        RectF dirtyF = new RectF(lassoLastBlittedScreenRect);
        dirtyF.union(currentUnion);
        dirtyF.inset(-22f, -22f);
        Rect dirty = new Rect(
                Math.max(0, (int) Math.floor(dirtyF.left)),
                Math.max(0, (int) Math.floor(dirtyF.top)),
                Math.min(w, (int) Math.ceil(dirtyF.right)),
                Math.min(h, (int) Math.ceil(dirtyF.bottom))
        );
        if (dirty.isEmpty()) {
            return;
        }

        Canvas canvas = CanvasUtils.lockHardwareCanvas(sv.getHolder(), dirty);
        if (canvas == null) {
            return;
        }
        try {
            CanvasUtils.clipRect(canvas, dirty);
            canvas.drawBitmap(lassoDragBaseBitmap, 0f, 0f, null);
            canvas.drawBitmap(lassoDragFloatBitmap, null, paddedDst, lassoDragImgPaint);
            canvas.drawRect(boxDst, lassoDragBoxPaint);
            drawLassoHandle(canvas, boxDst.left, boxDst.top);
            drawLassoHandle(canvas, boxDst.right, boxDst.top);
            drawLassoHandle(canvas, boxDst.left, boxDst.bottom);
            drawLassoHandle(canvas, boxDst.right, boxDst.bottom);
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            sv.getHolder().unlockCanvasAndPost(canvas);
        }
        lassoLastBlittedScreenRect.set(currentUnion);
    }

    private void drawLassoHandle(Canvas canvas, float cx, float cy) {
        float r = LASSO_HANDLE_HALF_PX;
        canvas.drawRect(cx - r, cy - r, cx + r, cy + r, lassoDragHandleFill);
        canvas.drawRect(cx - r, cy - r, cx + r, cy + r, lassoDragHandleStroke);
    }

    private void drawBackgroundAndSpecificImages(Canvas canvas, int width, int height, List<PageImage> imgs) {
        int save = canvas.save();
        Paint white = new Paint();
        white.setColor(Color.WHITE);
        white.setStyle(Paint.Style.FILL);
        canvas.drawRect(0f, 0f, width, height, white);

        ViewportState vp = viewportState;
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }

        int pageH = getLogicalPageHeight(height);
        boolean drewPdf = false;
        String pdfPath = currentPdfPath;
        int pdfIdx = currentPdfPageIndex;
        if (pdfPath != null && !pdfPath.isEmpty() && pdfIdx >= 0) {
            drewPdf = PdfPageRenderer.INSTANCE.drawPdfPageOnCanvas(canvas, pdfPath, pdfIdx, width, pageH);
        }
        if (!drewPdf) {
            TemplateRenderer.drawTemplate(canvas, width, pageH, pageTemplate, null);
        }

        if (imgs != null && !imgs.isEmpty()) {
            for (PageImage img : imgs) {
                Bitmap bmp = getOrLoadImageBitmap(img.getFilePath());
                if (bmp != null && !bmp.isRecycled()) {
                    RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                    canvas.drawBitmap(bmp, null, dst, lassoDragImgPaint);
                }
            }
        }
        canvas.restoreToCount(save);
    }

    private void renderShapesIntoCanvas(Bitmap targetBmp, Canvas canvas, List<Shape> shapes, ViewportState vp) {
        int save = canvas.save();
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }
        RendererHelper helper = new RendererHelper();
        RendererHelper.RenderContext ctx = helper.getRenderContext();
        ctx.bitmap = targetBmp;
        ctx.canvas = canvas;
        ctx.viewPoint = new Point(0, 0);
        for (Shape s : shapes) {
            if (s != null) {
                s.setTransparent(false);
                s.render(ctx);
            }
        }
        canvas.restoreToCount(save);
    }

    private void recycleLassoDragBitmaps() {
        BitmapUtils.recycle(lassoDragBaseBitmap);
        lassoDragBaseBitmap = null;
        BitmapUtils.recycle(lassoDragFloatBitmap);
        lassoDragFloatBitmap = null;
    }

    /**
     * Atomically applies a Lasso transformation/deletion/duplication across shapes and images.
     */
    @WorkerThread
    public void applyLassoMutationAndRender(
            @NonNull List<Shape> updatedShapes,
            @NonNull List<PageImage> updatedImages,
            boolean shapesChanged) {
        boolean topPane = isActiveInputOnTopPane();
        List<Shape> targetShapes = topPane ? splitDrawShape : drawShape;
        List<PageImage> targetImages = topPane ? splitPageImages : pageImages;
        List<Shape> before = shapesChanged ? new ArrayList<>(targetShapes) : null;
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        if (shapesChanged) {
            targetShapes.clear();
            for (Shape s : updatedShapes) {
                if (s != null) {
                    s.setTransparent(false);
                    targetShapes.add(s);
                }
            }
        }
        synchronized (targetImages) {
            targetImages.clear();
            targetImages.addAll(updatedImages);
        }
        clearImageBitmapCache();
        redrawAllShapesToBitmap();
        renderToScreen();
        if (shapesChanged) {
            recordHistoryBeforeMutation(before);
        }
    }

    /**
     * Captures the current full page bitmap (at 1x full page space, including template/PDF + images + ink)
     * to a PNG file for Notebook Page Snipping.
     */
    @WorkerThread
    public boolean capturePageBitmapToFile(@NonNull File destFile) {
        int w = getCanvasWidth();
        int h = getLogicalPageHeight(getCanvasHeight());
        if (w <= 0 || h <= 0) {
            return false;
        }
        Bitmap snapshot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Canvas c = new Canvas(snapshot);
            ViewportState prevVp = viewportState;
            boolean prevSplit = splitModeEnabled;
            viewportState = ViewportState.Companion.getIDENTITY();
            splitModeEnabled = false;
            try {
                drawPageBackgroundAndImages(c, w, h, null);
                if (!drawShape.isEmpty()) {
                    RendererHelper helper = new RendererHelper();
                    RendererHelper.RenderContext ctx = helper.getRenderContext();
                    ctx.bitmap = snapshot;
                    ctx.canvas = c;
                    ctx.viewPoint = new Point(0, 0);
                    for (Shape s : ShapeLayerOrder.orderedForRender(drawShape)) {
                        if (s != null) {
                            s.setTransparent(false);
                            s.render(ctx);
                        }
                    }
                }
            } finally {
                viewportState = prevVp;
                splitModeEnabled = prevSplit;
            }
            try (FileOutputStream fos = new FileOutputStream(destFile)) {
                snapshot.compress(Bitmap.CompressFormat.PNG, 100, fos);
            }
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        } finally {
            snapshot.recycle();
        }
    }

    @WorkerThread
    public void updatePageImagesAndRender(@Nullable List<PageImage> images) {
        synchronized (pageImages) {
            pageImages.clear();
            if (images != null) {
                pageImages.addAll(images);
            }
        }
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        redrawAllShapesToBitmap();
        renderToScreen();
    }

    /**
     * Immutable full-page snapshot used by the hardware-composited GPU ImageView during 2-finger
     * Zoom & Pan so moving around while zoomed shows the ENTIRE page cleanly with ZERO white voids
     * and ZERO SurfaceView lock backlog!
     */
    public static final class PanSnapshot {
        @NonNull
        public final Bitmap bitmap;
        @NonNull
        public final Rect paneRect;
        public final int fullPageWidth;
        public final int fullPageHeight;
        public final float snapshotOriginY;

        public PanSnapshot(
                @NonNull Bitmap bitmap,
                @NonNull Rect paneRect,
                int fullPageWidth,
                int fullPageHeight,
                float snapshotOriginY) {
            this.bitmap = bitmap;
            this.paneRect = paneRect;
            this.fullPageWidth = fullPageWidth;
            this.fullPageHeight = fullPageHeight;
            this.snapshotOriginY = snapshotOriginY;
        }
    }

    /**
     * Builds a compact snapshot of the target pane ONCE when a 2-finger Zoom/Pan gesture starts:
     *  - Paged mode: full logical page (~1080x1440) -> zero white voids when panning at up to 4x!
     *  - Continuous A4 Scroll mode: 3-page sliding window centered on current A4 page -> fluid
     *    cross-page vertical scrolling with zero white voids and bounded memory even for 100+ pages!
     */
    @WorkerThread
    @Nullable
    public PanSnapshot createFullPagePanSnapshot(boolean topPane) {
        int fullW = getCanvasWidth();
        int fullH = getCanvasHeight();
        if (fullW <= 0 || fullH <= 0) {
            return null;
        }
        boolean targetTop = splitModeEnabled && topPane;
        Rect paneRect = splitModeEnabled ? getPaneRect(targetTop) : new Rect(0, 0, fullW, fullH);
        if (paneRect.width() <= 0 || paneRect.height() <= 0) {
            return null;
        }

        // Continuous A4 Infinite Scroll sliding 3-page window snapshot
        if (!targetTop && continuousModeEnabled) {
            List<ContinuousPageMeta> metas;
            synchronized (continuousPages) {
                metas = new ArrayList<>(continuousPages);
            }
            if (!metas.isEmpty()) {
                int a4H = getContinuousA4PageHeight();
                float visCenterY = viewportState.screenToPageY(paneRect.height() * 0.5f);
                int centerPage = ContinuousPageMapper.pageIndexForVirtualY(visCenterY, a4H, metas.size());
                int[] win = ContinuousPageMapper.computeSlidingSnapshotWindow(centerPage, metas.size(), 1);
                int winStart = win[0];
                int winEnd = win[1];
                int winPages = Math.max(1, winEnd - winStart + 1);
                int windowHeightPx = winPages * a4H;
                float originY = winStart * (float) a4H;
                float endY = originY + windowHeightPx;

                float maxDim = Math.max(fullW, windowHeightPx);
                float snapScale = maxDim > 1920f ? (1920f / maxDim) : 1f;
                int bmpW = Math.max(16, Math.round(fullW * snapScale));
                int bmpH = Math.max(16, Math.round(windowHeightPx * snapScale));

                Bitmap snap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
                snap.setDensity(Bitmap.DENSITY_NONE);
                Canvas c = new Canvas(snap);
                c.drawColor(Color.WHITE);
                int save = c.save();
                c.scale(bmpW / (float) fullW, bmpH / (float) windowHeightPx);
                c.translate(0f, -originY);

                for (int p = winStart; p <= winEnd; p++) {
                    drawSingleContinuousA4PageOnly(c, metas.get(p), p, fullW, a4H, true);
                }
                for (int p = Math.max(0, winStart - 1); p <= winEnd; p++) {
                    drawContinuousPageBreakDivider(c, p, metas.size(), fullW, a4H);
                }
                List<PageImage> imgs = getPageImagesSnapshot();
                if (!imgs.isEmpty()) {
                    Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
                    for (PageImage img : imgs) {
                        if (img.getY() + img.getHeight() < originY || img.getY() > endY) continue;
                        Bitmap imgBmp = getOrLoadImageBitmap(img.getFilePath());
                        if (imgBmp != null && !imgBmp.isRecycled()) {
                            RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                            c.drawBitmap(imgBmp, null, dst, imgPaint);
                        }
                    }
                }
                if (!drawShape.isEmpty()) {
                    RendererHelper helper = new RendererHelper();
                    RendererHelper.RenderContext ctx = helper.getRenderContext();
                    ctx.bitmap = snap;
                    ctx.canvas = c;
                    ctx.viewPoint = new Point(0, 0);
                    for (Shape s : ShapeLayerOrder.orderedForRender(drawShape)) {
                        if (s == null) continue;
                        RectF br = s.getBoundingRect();
                        if (br != null && (br.bottom < originY || br.top > endY)) continue;
                        s.setTransparent(false);
                        s.render(ctx);
                    }
                }
                StudyTapeRenderer.drawStudyTapes(c, getPageTapesSnapshot(false), false);
                c.restoreToCount(save);
                return new PanSnapshot(snap, paneRect, fullW, windowHeightPx, originY);
            }
        }

        int pageH = getLogicalPageHeight(fullH);
        float maxDim = Math.max(fullW, pageH);
        float snapScale = maxDim > 1440f ? (1440f / maxDim) : 1f;
        int bmpW = Math.max(16, Math.round(fullW * snapScale));
        int bmpH = Math.max(16, Math.round(pageH * snapScale));

        Bitmap snap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
        snap.setDensity(Bitmap.DENSITY_NONE);
        Canvas c = new Canvas(snap);

        String pdfPath = targetTop ? splitPdfPath : currentPdfPath;
        int pdfIdx = targetTop ? splitPdfPageIndex : currentPdfPageIndex;
        PageTemplate tpl = targetTop ? splitPageTemplate : pageTemplate;
        boolean hasPdfBackground = pdfPath != null && !pdfPath.isEmpty() && pdfIdx >= 0;
        boolean needsBoldTemplate = !hasPdfBackground && tpl != null && tpl != PageTemplate.BLANK;

        Bitmap existing = getRenderContext().bitmap;
        boolean hasFloatingOverlay;
        synchronized (floatingOverlayLock) {
            hasFloatingOverlay = floatingOverlayBitmap != null && !floatingOverlayBitmap.isRecycled();
        }
        if (!needsBoldTemplate
                && !hasFloatingOverlay
                && !splitModeEnabled
                && !viewportState.isZoomed()
                && existing != null
                && !existing.isRecycled()
                && existing.getWidth() == fullW
                && existing.getHeight() == pageH) {
            Paint filterPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(existing, new Rect(0, 0, fullW, pageH), new Rect(0, 0, bmpW, bmpH), filterPaint);
            return new PanSnapshot(snap, paneRect, fullW, pageH, 0f);
        }

        c.drawColor(Color.WHITE);
        int save = c.save();
        c.scale(bmpW / (float) fullW, bmpH / (float) pageH);

        boolean drewPdf = false;
        if (hasPdfBackground) {
            drewPdf = PdfPageRenderer.INSTANCE.drawPdfPageOnCanvas(c, pdfPath, pdfIdx, fullW, pageH);
        }
        if (!drewPdf) {
            TemplateRenderer.drawTemplate(c, fullW, pageH, tpl, null, true);
        }

        List<PageImage> imgs = targetTop ? getSplitPageImagesSnapshot() : getPageImagesSnapshot();
        if (!imgs.isEmpty()) {
            Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
            for (PageImage img : imgs) {
                Bitmap imgBmp = getOrLoadImageBitmap(img.getFilePath());
                if (imgBmp != null && !imgBmp.isRecycled()) {
                    RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                    c.drawBitmap(imgBmp, null, dst, imgPaint);
                }
            }
        }

        List<Shape> shapes = targetTop ? splitDrawShape : drawShape;
        if (!shapes.isEmpty()) {
            RendererHelper helper = new RendererHelper();
            RendererHelper.RenderContext ctx = helper.getRenderContext();
            ctx.bitmap = snap;
            ctx.canvas = c;
            ctx.viewPoint = new Point(0, 0);
            for (Shape s : ShapeLayerOrder.orderedForRender(shapes)) {
                if (s != null) {
                    s.setTransparent(false);
                    s.render(ctx);
                }
            }
        }
        StudyTapeRenderer.drawStudyTapes(c, getPageTapesSnapshot(targetTop), false);
        c.restoreToCount(save);
        return new PanSnapshot(snap, paneRect, fullW, pageH, 0f);
    }

    /**
     * Legacy fallback viewport preview blitted directly to SurfaceView.
     */
    @WorkerThread
    public void previewViewportOnScreen(@NonNull ViewportState base, @NonNull ViewportState current) {
        previewViewportOnScreen(false, base, current);
    }

    @WorkerThread
    public void previewViewportOnScreen(boolean topPane, @NonNull ViewportState base, @NonNull ViewportState current) {
        Bitmap bitmap = getRenderContext().bitmap;
        SurfaceView sv = getSurfaceView();
        if (bitmap == null || bitmap.isRecycled() || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        Canvas canvas = CanvasUtils.lockHardwareCanvas(sv.getHolder(), null);
        if (canvas == null) {
            return;
        }
        try {
            boolean useSplit = splitModeEnabled;
            Rect paneRect = getPaneRect(topPane);
            int paneTop = paneRect.top;
            if (useSplit) {
                // Keep the OTHER half 100% intact on screen while transforming only the active half
                canvas.drawBitmap(bitmap, 0f, 0f, null);
                int save = canvas.save();
                canvas.clipRect(paneRect);
                canvas.drawColor(Color.WHITE);
                float relScale = current.getScale() / Math.max(0.01f, base.getScale());
                float relDx = current.getOffsetX() - base.getOffsetX() * relScale;
                float relDy = paneTop * (1f - relScale) + current.getOffsetY() - base.getOffsetY() * relScale;
                Matrix m = new Matrix();
                m.postScale(relScale, relScale);
                m.postTranslate(relDx, relDy);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                canvas.drawBitmap(bitmap, m, p);
                canvas.restoreToCount(save);
                drawSplitDividerLine(canvas, bitmap.getWidth());
            } else {
                canvas.drawColor(Color.WHITE);
                float relScale = current.getScale() / Math.max(0.01f, base.getScale());
                float relDx = current.getOffsetX() - base.getOffsetX() * relScale;
                float relDy = current.getOffsetY() - base.getOffsetY() * relScale;
                Matrix m = new Matrix();
                m.postScale(relScale, relScale);
                m.postTranslate(relDx, relDy);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                canvas.drawBitmap(bitmap, m, p);
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            EpdController.enablePost(sv, 1);
            CanvasUtils.unlockCanvasAndPost(sv, canvas);
        }
    }

    /**
     * Commits final zoom/pan viewport for either Top or Bottom pane, re-renders crisp
     * PDF/template + images + vector strokes, posts to screen, and updates hardware stroke width.
     */
    @WorkerThread
    public void commitViewportAndRender(@NonNull ViewportState nextViewport) {
        commitViewportAndRender(false, nextViewport);
    }

    @WorkerThread
    public void commitViewportAndRender(boolean topPane, @NonNull ViewportState nextViewport) {
        int fullW = getCanvasWidth();
        int fullH = getCanvasHeight();
        Rect paneRect = getPaneRect(topPane);
        int viewW = paneRect.width() > 0 ? paneRect.width() : fullW;
        int viewH = paneRect.height() > 0 ? paneRect.height() : fullH;
        ViewportState clamped = nextViewport.clamped(viewW, viewH, getTotalContentHeight(topPane));
        if (splitModeEnabled && topPane) {
            this.splitViewportState = clamped;
        } else {
            this.viewportState = clamped;
        }
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        redrawAllShapesToBitmap();
        renderToScreen();
        applyErasePenParams();
    }

    public boolean canUndo() {
        return canUndo(isActiveInputOnTopPane());
    }

    public boolean canUndo(boolean topPane) {
        return (splitModeEnabled && topPane) ? splitPageHistory.canUndo() : pageHistory.canUndo();
    }

    public boolean canRedo() {
        return canRedo(isActiveInputOnTopPane());
    }

    public boolean canRedo(boolean topPane) {
        return (splitModeEnabled && topPane) ? splitPageHistory.canRedo() : pageHistory.canRedo();
    }

    @WorkerThread
    public void recordHistoryBeforeMutation(List<Shape> beforeSnapshot) {
        boolean topPane = isActiveInputOnTopPane();
        if (topPane) {
            if (beforeSnapshot != null) {
                splitPageHistory.recordBeforeState(beforeSnapshot);
            }
            notifySplitPageState(true);
        } else {
            if (beforeSnapshot != null) {
                pageHistory.recordBeforeState(beforeSnapshot);
            }
            notifyPageState(true);
        }
    }

    private void notifyPageState(boolean mutated) {
        PageStateListener listener = pageStateListener;
        if (listener != null) {
            listener.onPageStateChanged(
                    pageHistory.canUndo(),
                    pageHistory.canRedo(),
                    drawShape.size(),
                    mutated);
        }
    }

    private void notifySplitPageState(boolean mutated) {
        PageStateListener listener = splitPageStateListener;
        if (listener != null) {
            listener.onPageStateChanged(
                    splitPageHistory.canUndo(),
                    splitPageHistory.canRedo(),
                    splitDrawShape.size(),
                    mutated);
        }
    }

    @WorkerThread
    public boolean undoAndRender() {
        return undoAndRender(isActiveInputOnTopPane());
    }

    @WorkerThread
    public boolean undoAndRender(boolean topPane) {
        boolean targetTop = splitModeEnabled && topPane;
        activeInputOnTopPane = targetTop;
        List<Shape> list = targetTop ? splitDrawShape : drawShape;
        PageHistory<Shape> hist = targetTop ? splitPageHistory : pageHistory;
        List<Shape> restored = hist.undo(list);
        if (restored == null) {
            return false;
        }
        applyRestoredShapes(targetTop, restored, true);
        return true;
    }

    @WorkerThread
    public boolean redoAndRender() {
        return redoAndRender(isActiveInputOnTopPane());
    }

    @WorkerThread
    public boolean redoAndRender(boolean topPane) {
        boolean targetTop = splitModeEnabled && topPane;
        activeInputOnTopPane = targetTop;
        List<Shape> list = targetTop ? splitDrawShape : drawShape;
        PageHistory<Shape> hist = targetTop ? splitPageHistory : pageHistory;
        List<Shape> restored = hist.redo(list);
        if (restored == null) {
            return false;
        }
        applyRestoredShapes(targetTop, restored, true);
        return true;
    }

    /**
     * Opens or switches the Top Half notebook page inside the unified zero-latency SurfaceView
     * (NO SurfaceView resize, NO TouchHelper restart — 0ms ink works immediately in BOTH halves!).
     */
    @WorkerThread
    public void openSplitPaneContent(
            @Nullable List<Shape> shapes,
            @Nullable PageTemplate template,
            @Nullable String pdfPath,
            int pdfPageIndex,
            @Nullable List<PageImage> images,
            int topBarHeightPx,
            @Nullable List<View> excludeViews) {
        this.splitModeEnabled = true;
        this.splitTopBarHeightPx = Math.max(0, topBarHeightPx);
        this.splitPageTemplate = template != null ? template : PageTemplate.BLANK;
        this.splitPdfPath = pdfPath;
        this.splitPdfPageIndex = pdfPageIndex;
        this.splitViewportState = ViewportState.Companion.getIDENTITY();
        synchronized (splitPageImages) {
            splitPageImages.clear();
            if (images != null) {
                splitPageImages.addAll(images);
            }
        }
        synchronized (splitPageTapes) {
            splitPageTapes.clear();
        }
        splitPageHistory.clear();
        splitDrawShape.clear();
        if (shapes != null) {
            for (Shape s : shapes) {
                if (s != null) {
                    s.setTransparent(false);
                    splitDrawShape.add(s);
                }
            }
        }
        Rect bottomRect = getPaneRect(false);
        if (bottomRect.width() > 0 && bottomRect.height() > 0) {
            this.viewportState = viewportState.clamped(
                    bottomRect.width(),
                    bottomRect.height(),
                    getLogicalPageHeight(getCanvasHeight()));
        }
        getRenderContext().eraseArgs = null;
        if (getRenderContext().bitmap != null) {
            setRawDrawingRenderEnabled(false);
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        setExcludeRectViews(excludeViews);
        notifySplitPageState(false);
    }

    /**
     * Exits 50/50 Split Screen cleanly back to 100% fullscreen without resizing SurfaceView!
     */
    @WorkerThread
    public void closeSplitPane(@Nullable List<View> excludeViews) {
        this.splitModeEnabled = false;
        this.splitTopBarHeightPx = 0;
        this.activeInputOnTopPane = false;
        this.splitDrawShape.clear();
        this.splitPageHistory.clear();
        this.splitPdfPath = null;
        this.splitPdfPageIndex = -1;
        this.splitViewportState = ViewportState.Companion.getIDENTITY();
        synchronized (splitPageImages) {
            splitPageImages.clear();
        }
        synchronized (splitPageTapes) {
            splitPageTapes.clear();
        }
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        if (w > 0 && h > 0) {
            this.viewportState = viewportState.clamped(w, h, getTotalContentHeight(false));
        }
        getRenderContext().eraseArgs = null;
        if (getRenderContext().bitmap != null) {
            setRawDrawingRenderEnabled(false);
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        setExcludeRectViews(excludeViews);
        notifyPageState(false);
    }

    @WorkerThread
    public boolean clearPageAndRender() {
        if (drawShape.isEmpty()) {
            return false;
        }
        List<Shape> before = new ArrayList<>(drawShape);
        pageHistory.recordBeforeState(before);
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        drawShape.clear();
        redrawAllShapesToBitmap();
        renderToScreen();
        notifyPageState(true);
        return true;
    }

    @WorkerThread
    public void applyTemplateAndRender(PageTemplate template) {
        this.pageTemplate = template != null ? template : PageTemplate.BLANK;
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        redrawAllShapesToBitmap();
        renderToScreen();
    }

    @WorkerThread
    public void refreshHighlighterDisplayAndRedraw() {
        boolean wasRenderEnabled = isRawDrawingRenderEnabled();
        PenBundle pb = PenBundle.getInstance();
        boolean isMarker = pb.getCurrentShapeType() == ShapeFactory.SHAPE_MARKER_SCRIBBLE;
        setStrokeColor(StrokeColor.toEinkDisplayColor(pb.getCurrentStrokeColor(), isMarker));
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        redrawAllShapesToBitmap();
        renderToScreen();
        if (wasRenderEnabled) {
            setRawDrawingRenderEnabled(true);
        }
    }

    @WorkerThread
    public void loadPageContent(List<Shape> shapes, PageTemplate template) {
        loadPageContent(shapes, template, null, -1, null);
    }

    @WorkerThread
    public void loadPageContent(
            List<Shape> shapes,
            PageTemplate template,
            @Nullable String pdfPath,
            int pdfPageIndex,
            @Nullable List<PageImage> images) {
        loadPageContent(shapes, template, pdfPath, pdfPageIndex, images, null);
    }

    @WorkerThread
    public void loadPageContent(
            List<Shape> shapes,
            PageTemplate template,
            @Nullable String pdfPath,
            int pdfPageIndex,
            @Nullable List<PageImage> images,
            @Nullable List<StudyTape> tapes) {
        this.continuousModeEnabled = false;
        this.continuousA4HeightPx = 0;
        synchronized (continuousPages) {
            continuousPages.clear();
        }
        this.pageTemplate = template != null ? template : PageTemplate.BLANK;
        this.currentPdfPath = pdfPath;
        this.currentPdfPageIndex = pdfPageIndex;
        this.viewportState = ViewportState.Companion.getIDENTITY();
        clearImageBitmapCache();
        synchronized (pageImages) {
            pageImages.clear();
            if (images != null) {
                pageImages.addAll(images);
            }
        }
        synchronized (pageTapes) {
            pageTapes.clear();
            if (tapes != null) {
                pageTapes.addAll(tapes);
            }
        }
        pageHistory.clear();
        drawShape.clear();
        if (shapes != null) {
            for (Shape s : shapes) {
                if (s != null) {
                    s.setTransparent(false);
                    drawShape.add(s);
                }
            }
        }
        getRenderContext().eraseArgs = null;
        if (getRenderContext().bitmap != null) {
            setRawDrawingRenderEnabled(false);
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        notifyPageState(false);
    }

    /**
     * Loads a Continuous A4 Infinite Vertical Scroll notebook into unified virtual coordinates so
     * 0ms writing, LAMY erasing, Auto-Shape, Lasso, Study Tape, and Undo/Redo all work seamlessly
     * across A4 page boundaries while persisting back into individual A4 SQLite pages!
     */
    @WorkerThread
    public void loadContinuousNotebookContent(
            @NonNull List<ContinuousPageMeta> metas,
            int a4HeightPx,
            @Nullable List<Shape> virtualShapes,
            @Nullable List<PageImage> virtualImages,
            @Nullable List<StudyTape> virtualTapes,
            @Nullable ViewportState initialViewport) {
        this.continuousModeEnabled = true;
        this.continuousA4HeightPx = Math.max(400, a4HeightPx);
        synchronized (continuousPages) {
            continuousPages.clear();
            continuousPages.addAll(metas);
        }
        this.pageTemplate = metas.isEmpty() ? PageTemplate.BLANK : metas.get(0).template;
        this.currentPdfPath = metas.isEmpty() ? null : metas.get(0).pdfPath;
        this.currentPdfPageIndex = metas.isEmpty() ? -1 : metas.get(0).pdfPageIndex;
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        Rect paneRect = splitModeEnabled ? getPaneRect(false) : new Rect(0, 0, w, h);
        ViewportState vp = initialViewport != null ? initialViewport : ViewportState.Companion.getIDENTITY();
        if (paneRect.width() > 0 && paneRect.height() > 0) {
            this.viewportState = vp.clamped(paneRect.width(), paneRect.height(), getTotalContentHeight(false));
        } else {
            this.viewportState = vp;
        }
        clearImageBitmapCache();
        synchronized (pageImages) {
            pageImages.clear();
            if (virtualImages != null) {
                pageImages.addAll(virtualImages);
            }
        }
        synchronized (pageTapes) {
            pageTapes.clear();
            if (virtualTapes != null) {
                pageTapes.addAll(virtualTapes);
            }
        }
        pageHistory.clear();
        drawShape.clear();
        if (virtualShapes != null) {
            for (Shape s : virtualShapes) {
                if (s != null) {
                    s.setTransparent(false);
                    drawShape.add(s);
                }
            }
        }
        getRenderContext().eraseArgs = null;
        if (getRenderContext().bitmap != null) {
            setRawDrawingRenderEnabled(false);
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        notifyPageState(false);
    }

    @WorkerThread
    public void appendContinuousPageMeta(@NonNull ContinuousPageMeta meta) {
        boolean wasRenderEnabled = isRawDrawingRenderEnabled();
        synchronized (continuousPages) {
            continuousPages.add(meta);
        }
        if (getRenderContext().bitmap != null) {
            setRawDrawingRenderEnabled(false);
            redrawAllShapesToBitmap();
            renderToScreen();
            if (wasRenderEnabled) {
                setRawDrawingRenderEnabled(true);
            }
        }
    }

    @WorkerThread
    public void updateContinuousPageTemplate(int pageIndex, @NonNull PageTemplate template) {
        boolean wasRenderEnabled = isRawDrawingRenderEnabled();
        synchronized (continuousPages) {
            if (pageIndex >= 0 && pageIndex < continuousPages.size()) {
                continuousPages.get(pageIndex).template = template;
            }
        }
        setRawDrawingRenderEnabled(false);
        redrawAllShapesToBitmap();
        renderToScreen();
        if (wasRenderEnabled) {
            setRawDrawingRenderEnabled(true);
        }
    }

    @WorkerThread
    public void updateAllContinuousPageTemplates(@NonNull PageTemplate template) {
        boolean wasRenderEnabled = isRawDrawingRenderEnabled();
        synchronized (continuousPages) {
            for (ContinuousPageMeta meta : continuousPages) {
                if (meta.pdfPageIndex < 0) {
                    meta.template = template;
                }
            }
        }
        setRawDrawingRenderEnabled(false);
        redrawAllShapesToBitmap();
        renderToScreen();
        if (wasRenderEnabled) {
            setRawDrawingRenderEnabled(true);
        }
    }

    private void clearImageBitmapCache() {
        for (Bitmap b : imageBitmapCache.values()) {
            if (b != null && !b.isRecycled()) {
                b.recycle();
            }
        }
        imageBitmapCache.clear();
    }

    private Bitmap getOrLoadImageBitmap(String filePath) {
        if (filePath == null || filePath.isEmpty()) {
            return null;
        }
        Bitmap cached = imageBitmapCache.get(filePath);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        File f = new File(filePath);
        if (!f.exists()) {
            return null;
        }
        Bitmap decoded = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (decoded != null) {
            imageBitmapCache.put(filePath, decoded);
        }
        return decoded;
    }

    @WorkerThread
    public void drawPageBackgroundAndImages(@NonNull Canvas canvas, int width, int height, @Nullable RectF screenClipRect) {
        drawPaneBackgroundAndImages(canvas, false, width, height, screenClipRect, getPageImagesSnapshot());
    }

    private void drawPaneBackgroundAndImages(
            @NonNull Canvas canvas,
            boolean topPane,
            int fullW,
            int fullH,
            @Nullable RectF screenClipRect,
            @Nullable List<PageImage> imgs) {
        drawPaneBackgroundAndImages(canvas, topPane, fullW, fullH, screenClipRect, imgs, false);
    }

    private void drawPaneBackgroundAndImages(
            @NonNull Canvas canvas,
            boolean topPane,
            int fullW,
            int fullH,
            @Nullable RectF screenClipRect,
            @Nullable List<PageImage> imgs,
            boolean fastModeHighContrast) {
        Rect paneRect = splitModeEnabled ? getPaneRect(topPane) : new Rect(0, 0, fullW, fullH);
        int clipSave = canvas.save();
        canvas.clipRect(paneRect);
        if (screenClipRect != null) {
            canvas.clipRect(screenClipRect);
        }
        Paint white = new Paint();
        white.setColor(Color.WHITE);
        white.setStyle(Paint.Style.FILL);
        if (screenClipRect != null) {
            canvas.drawRect(screenClipRect, white);
        } else {
            canvas.drawRect(paneRect, white);
        }

        ViewportState vp = getViewportState(topPane);
        if (paneRect.top != 0) {
            canvas.translate(0f, paneRect.top);
        }
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }

        if (!topPane && continuousModeEnabled) {
            List<ContinuousPageMeta> metas;
            synchronized (continuousPages) {
                metas = new ArrayList<>(continuousPages);
            }
            if (!metas.isEmpty()) {
                int a4H = getContinuousA4PageHeight();
                float visTop = vp.screenToPageY(0f);
                float visBottom = vp.screenToPageY(paneRect.height());
                int startIdx = Math.max(0, ContinuousPageMapper.pageIndexForVirtualY(visTop, a4H, metas.size()));
                int endIdx = Math.min(metas.size() - 1, ContinuousPageMapper.pageIndexForVirtualY(visBottom, a4H, metas.size()));
                for (int p = startIdx; p <= endIdx; p++) {
                    drawSingleContinuousA4PageOnly(canvas, metas.get(p), p, fullW, a4H, fastModeHighContrast);
                }
                for (int p = Math.max(0, startIdx - 1); p <= endIdx; p++) {
                    drawContinuousPageBreakDivider(canvas, p, metas.size(), fullW, a4H);
                }
                if (imgs != null && !imgs.isEmpty()) {
                    Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
                    for (PageImage img : imgs) {
                        if (img.getY() + img.getHeight() < visTop || img.getY() > visBottom) continue;
                        Bitmap bmp = getOrLoadImageBitmap(img.getFilePath());
                        if (bmp != null && !bmp.isRecycled()) {
                            RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                            canvas.drawBitmap(bmp, null, dst, imgPaint);
                        }
                    }
                }
                canvas.restoreToCount(clipSave);
                return;
            }
        }

        int pageH = getLogicalPageHeight(fullH);
        boolean drewPdf = false;
        String pdfPath = (splitModeEnabled && topPane) ? splitPdfPath : currentPdfPath;
        int pdfIdx = (splitModeEnabled && topPane) ? splitPdfPageIndex : currentPdfPageIndex;
        PageTemplate tpl = (splitModeEnabled && topPane) ? splitPageTemplate : pageTemplate;
        if (pdfPath != null && !pdfPath.isEmpty() && pdfIdx >= 0) {
            drewPdf = PdfPageRenderer.INSTANCE.drawPdfPageOnCanvas(canvas, pdfPath, pdfIdx, fullW, pageH);
        }
        if (!drewPdf) {
            TemplateRenderer.drawTemplate(canvas, fullW, pageH, tpl, null, fastModeHighContrast);
        }

        if (imgs != null && !imgs.isEmpty()) {
            Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
            for (PageImage img : imgs) {
                Bitmap bmp = getOrLoadImageBitmap(img.getFilePath());
                if (bmp != null && !bmp.isRecycled()) {
                    RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                    canvas.drawBitmap(bmp, null, dst, imgPaint);
                }
            }
        }
        canvas.restoreToCount(clipSave);
    }

    private void drawSingleContinuousA4PageOnly(
            @NonNull Canvas canvas,
            @NonNull ContinuousPageMeta meta,
            int pageIdx,
            int fullW,
            int a4H,
            boolean fastModeHighContrast) {
        float originY = pageIdx * (float) a4H;
        int save = canvas.save();
        canvas.translate(0f, originY);
        canvas.clipRect(0f, 0f, fullW, a4H);
        boolean drewPdf = false;
        if (meta.pdfPath != null && !meta.pdfPath.isEmpty() && meta.pdfPageIndex >= 0) {
            drewPdf = PdfPageRenderer.INSTANCE.drawPdfPageOnCanvas(canvas, meta.pdfPath, meta.pdfPageIndex, fullW, a4H);
        }
        if (!drewPdf) {
            TemplateRenderer.drawTemplate(canvas, fullW, a4H, meta.template, null, fastModeHighContrast);
        }
        canvas.restoreToCount(save);
    }

    /**
     * Drawn in a second pass AFTER all visible A4 page backgrounds have been painted,
     * so Page (N+1)'s opaque white paper never clips the bottom half of the "Page N" divider pill.
     */
    private void drawContinuousPageBreakDivider(
            @NonNull Canvas canvas,
            int pageIdx,
            int totalPages,
            int fullW,
            int a4H) {
        if (pageIdx < 0 || pageIdx >= totalPages - 1) {
            return;
        }
        float seamY = (pageIdx + 1) * (float) a4H;
        canvas.drawLine(0f, seamY, fullW, seamY, pageBreakLinePaint);
        String label = "Page " + (pageIdx + 2);
        float pillW = Math.max(130f, pageBreakTextPaint.measureText(label) + 40f);
        float pillH = 42f;
        float right = fullW - 28f;
        RectF pill = new RectF(right - pillW, seamY - pillH * 0.5f, right, seamY + pillH * 0.5f);
        canvas.drawRoundRect(pill, 18f, 18f, pageBreakPillBgPaint);
        canvas.drawRoundRect(pill, 18f, 18f, pageBreakPillBorderPaint);
        Paint.FontMetrics fm = pageBreakTextPaint.getFontMetrics();
        float textY = pill.centerY() - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(label, pill.centerX(), textY, pageBreakTextPaint);
    }

    private void drawPaneStudyTapes(@NonNull Canvas canvas, boolean topPane, int fullW, int fullH) {
        List<StudyTape> tapes = getPageTapesSnapshot(topPane);
        if (tapes.isEmpty()) {
            return;
        }
        Rect paneRect = splitModeEnabled ? getPaneRect(topPane) : new Rect(0, 0, fullW, fullH);
        ViewportState vp = getViewportState(topPane);
        int save = canvas.save();
        canvas.clipRect(paneRect);
        if (paneRect.top != 0) {
            canvas.translate(0f, paneRect.top);
        }
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }
        StudyTapeRenderer.drawStudyTapes(canvas, tapes, false);
        canvas.restoreToCount(save);
    }

    private void renderShapesIntoPaneCanvas(
            @NonNull Bitmap targetBmp,
            @NonNull Canvas canvas,
            boolean topPane,
            @NonNull List<Shape> shapes) {
        if (shapes.isEmpty()) {
            return;
        }
        Rect paneRect = splitModeEnabled ? getPaneRect(topPane) : new Rect(0, 0, targetBmp.getWidth(), targetBmp.getHeight());
        ViewportState vp = getViewportState(topPane);
        int save = canvas.save();
        canvas.clipRect(paneRect);
        if (paneRect.top != 0) {
            canvas.translate(0f, paneRect.top);
        }
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }
        RendererHelper helper = new RendererHelper();
        RendererHelper.RenderContext ctx = helper.getRenderContext();
        ctx.bitmap = targetBmp;
        ctx.canvas = canvas;
        ctx.viewPoint = new Point(0, 0);
        boolean cullContinuous = !topPane && continuousModeEnabled;
        float visTop = cullContinuous ? vp.screenToPageY(0f) - 80f : -Float.MAX_VALUE;
        float visBottom = cullContinuous ? vp.screenToPageY(paneRect.height()) + 80f : Float.MAX_VALUE;
        for (Shape s : ShapeLayerOrder.orderedForRender(shapes)) {
            if (s == null) continue;
            if (cullContinuous) {
                RectF br = s.getBoundingRect();
                if (br != null && (br.bottom < visTop || br.top > visBottom)) continue;
            }
            s.setTransparent(false);
            s.render(ctx);
        }
        canvas.restoreToCount(save);
    }

    private void drawSplitDividerLine(@NonNull Canvas canvas, int width) {
        if (!splitModeEnabled) {
            return;
        }
        int midY = getSplitDividerY();
        canvas.drawRect(0f, midY - SPLIT_DIVIDER_HALF_PX, width, midY + SPLIT_DIVIDER_HALF_PX, splitDividerPaint);
    }

    @WorkerThread
    public void renderShapesWithViewport(@NonNull List<Shape> shapes) {
        renderShapesInPaneWithViewport(isActiveInputOnTopPane(), shapes);
    }

    @WorkerThread
    private void renderShapesInPaneWithViewport(boolean topPane, @NonNull List<Shape> shapes) {
        Bitmap bitmap = getRenderContext().bitmap;
        if (shapes.isEmpty() || bitmap == null) {
            return;
        }
        Canvas c = getCanvas();
        Rect paneRect = splitModeEnabled ? getPaneRect(topPane) : new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
        ViewportState vp = getViewportState(topPane);
        int save = c.save();
        c.clipRect(paneRect);
        if (paneRect.top != 0) {
            c.translate(0f, paneRect.top);
        }
        if (vp.isZoomed()) {
            c.translate(vp.getOffsetX(), vp.getOffsetY());
            c.scale(vp.getScale(), vp.getScale());
        }
        if (!topPane && continuousModeEnabled && shapes.size() > 12) {
            float visTop = vp.screenToPageY(0f) - 80f;
            float visBottom = vp.screenToPageY(paneRect.height()) + 80f;
            List<Shape> visible = new ArrayList<>(shapes.size());
            for (Shape s : shapes) {
                if (s == null) continue;
                RectF br = s.getBoundingRect();
                if (br != null && (br.bottom < visTop || br.top > visBottom)) continue;
                visible.add(s);
            }
            if (!visible.isEmpty()) {
                renderToBitmap(visible);
            }
        } else {
            renderToBitmap(shapes);
        }
        c.restoreToCount(save);
    }

    @WorkerThread
    public List<Shape> snapshotShapesForSave() {
        return new ArrayList<>(drawShape);
    }

    @WorkerThread
    public List<Shape> snapshotSplitShapesForSave() {
        return new ArrayList<>(splitDrawShape);
    }

    @WorkerThread
    public List<Shape> snapshotActiveShapesForLasso() {
        return isActiveInputOnTopPane() ? new ArrayList<>(splitDrawShape) : new ArrayList<>(drawShape);
    }

    public int getCanvasWidth() {
        if (getRenderContext().bitmap != null) {
            return getRenderContext().bitmap.getWidth();
        }
        return surfaceView != null ? surfaceView.getWidth() : 0;
    }

    public int getCanvasHeight() {
        if (getRenderContext().bitmap != null) {
            return getRenderContext().bitmap.getHeight();
        }
        return surfaceView != null ? surfaceView.getHeight() : 0;
    }

    private void applyRestoredShapes(boolean topPane, List<Shape> restored, boolean mutated) {
        List<Shape> targetList = topPane ? splitDrawShape : drawShape;
        RectF dirty = computeDiffDirtyRect(targetList, restored);
        getRenderContext().eraseArgs = null;
        targetList.clear();
        for (Shape s : restored) {
            if (s != null) {
                s.setTransparent(false);
                targetList.add(s);
            }
        }
        Bitmap bitmap = getRenderContext().bitmap;
        RectF screenDirty = panePageRectToScreen(dirty, topPane);
        if (dirty != null && screenDirty != null && bitmap != null
                && !shouldUseFullRefresh(screenDirty, bitmap.getWidth(), bitmap.getHeight())) {
            // Keep hardware raw drawing armed (skip setRawDrawingRenderEnabled(false) / PEN_PAUSE)
            // so partial Undo/Redo refreshes ONLY the single undone stroke's rect, never the full screen!
            RectF refreshScreenRect = redrawDirtyRegionToBitmap(topPane, dirty);
            try {
                if (refreshScreenRect != null) {
                    refreshPartial(refreshScreenRect);
                }
            } catch (Exception e) {
                e.printStackTrace();
                boolean wasRaw = isRawDrawingRenderEnabled();
                setRawDrawingRenderEnabled(false);
                redrawAllShapesToBitmap();
                renderToScreen();
                if (wasRaw) {
                    setRawDrawingRenderEnabled(true);
                }
            }
        } else {
            boolean wasRaw = isRawDrawingRenderEnabled();
            setRawDrawingRenderEnabled(false);
            redrawAllShapesToBitmap();
            renderToScreen();
            if (wasRaw) {
                setRawDrawingRenderEnabled(true);
            }
        }
        if (topPane) {
            notifySplitPageState(mutated);
        } else {
            notifyPageState(mutated);
        }
    }

    /**
     * Redraws a Page-Space dirty rect (background + images + intersecting shapes) into bitmap
     * strictly clipped to the active pane, returning the Screen-Space refresh rect.
     */
    @WorkerThread
    @Nullable
    public RectF redrawDirtyRegionToBitmap(@NonNull RectF pageDirty) {
        return redrawDirtyRegionToBitmap(isActiveInputOnTopPane(), pageDirty);
    }

    @WorkerThread
    @Nullable
    public RectF redrawDirtyRegionToBitmap(boolean topPane, @NonNull RectF pageDirty) {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null) {
            return null;
        }
        Rect paneRect = splitModeEnabled ? getPaneRect(topPane) : new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
        RectF screenFill = panePageRectToScreen(pageDirty, topPane);
        if (screenFill == null
                || !screenFill.intersect(paneRect.left, paneRect.top, paneRect.right, paneRect.bottom)
                || screenFill.isEmpty()) {
            return null;
        }
        drawPaneBackgroundAndImages(getCanvas(), topPane, bitmap.getWidth(), bitmap.getHeight(), screenFill, getPaneImagesSnapshot(topPane));
        List<Shape> sourceShapes = (splitModeEnabled && topPane) ? splitDrawShape : drawShape;
        List<Shape> intersecting = new ArrayList<>();
        for (Shape s : sourceShapes) {
            if (s == null || s.getBoundingRect() == null) {
                continue;
            }
            RectF sr = new RectF(s.getBoundingRect());
            float pad = s.getRenderStrokeWidth() / 2f + 6f;
            sr.inset(-pad, -pad);
            if (RectF.intersects(sr, pageDirty)) {
                intersecting.add(s);
            }
        }
        if (!intersecting.isEmpty()) {
            Canvas c = getCanvas();
            int save = c.save();
            c.clipRect(screenFill);
            ViewportState vp = getViewportState(topPane);
            if (paneRect.top != 0) {
                c.translate(0f, paneRect.top);
            }
            if (vp.isZoomed()) {
                c.translate(vp.getOffsetX(), vp.getOffsetY());
                c.scale(vp.getScale(), vp.getScale());
            }
            activeRenderMode(InteractiveMode.SCRIBBLE);
            renderToBitmap(intersecting);
            c.restoreToCount(save);
        }
        List<StudyTape> paneTapes = getPageTapesSnapshot(topPane);
        if (!paneTapes.isEmpty()) {
            Canvas c = getCanvas();
            int save = c.save();
            c.clipRect(screenFill);
            ViewportState vp = getViewportState(topPane);
            if (paneRect.top != 0) {
                c.translate(0f, paneRect.top);
            }
            if (vp.isZoomed()) {
                c.translate(vp.getOffsetX(), vp.getOffsetY());
                c.scale(vp.getScale(), vp.getScale());
            }
            StudyTapeRenderer.drawStudyTapesInRect(c, paneTapes, false, pageDirty);
            c.restoreToCount(save);
        }
        drawFloatingOverlayIfPresent(getCanvas(), screenFill);
        return screenFill;
    }

    private void drawFloatingOverlayIfPresent(@NonNull Canvas canvas, @Nullable RectF screenClipRect) {
        synchronized (floatingOverlayLock) {
            if (floatingOverlayBitmap == null
                    || floatingOverlayBitmap.isRecycled()
                    || floatingOverlayRect.isEmpty()) {
                return;
            }
            if (screenClipRect != null && !RectF.intersects(screenClipRect, new RectF(floatingOverlayRect))) {
                return;
            }
            int save = canvas.save();
            if (screenClipRect != null) {
                canvas.clipRect(screenClipRect);
            }
            canvas.drawBitmap(floatingOverlayBitmap, null, floatingOverlayRect, null);
            canvas.restoreToCount(save);
        }
    }

    @WorkerThread
    private void redrawScreenRectToBitmap(@NonNull Rect screenRect) {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null || screenRect.isEmpty()) {
            return;
        }
        Rect clamped = new Rect(screenRect);
        if (!clamped.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight()) || clamped.isEmpty()) {
            return;
        }
        if (splitModeEnabled) {
            for (int i = 0; i < 2; i++) {
                boolean top = (i == 0);
                Rect pane = getPaneRect(top);
                Rect inter = new Rect(clamped);
                if (!inter.intersect(pane) || inter.isEmpty()) {
                    continue;
                }
                ViewportState vp = getViewportState(top);
                RectF pageRect = new RectF(
                        vp.screenToPageX(inter.left),
                        vp.screenToPageY(inter.top - pane.top),
                        vp.screenToPageX(inter.right),
                        vp.screenToPageY(inter.bottom - pane.top));
                redrawDirtyRegionToBitmap(top, pageRect);
            }
            Canvas c = getCanvas();
            int save = c.save();
            c.clipRect(clamped);
            drawSplitDividerLine(c, bitmap.getWidth());
            c.restoreToCount(save);
            drawFloatingOverlayIfPresent(c, new RectF(clamped));
        } else {
            ViewportState vp = getViewportState(false);
            RectF pageRect = new RectF(
                    vp.screenToPageX(clamped.left),
                    vp.screenToPageY(clamped.top),
                    vp.screenToPageX(clamped.right),
                    vp.screenToPageY(clamped.bottom));
            redrawDirtyRegionToBitmap(false, pageRect);
        }
    }

    /**
     * Composites a compact floating action bar (e.g. Study Tape bar) or in-canvas popover (Pen /
     * Eraser Settings) onto the SurfaceView using ONLY a localized HAND_WRITING_REPAINT_MODE
     * partial refresh over its screen rect — keeping Onyx PEN_DRAWING(2) active with ZERO
     * full-screen refresh!
     */
    @WorkerThread
    public void showOrUpdateFloatingOverlayPartial(@NonNull Bitmap overlayBmp, @NonNull Rect screenRect) {
        showOrUpdateFloatingOverlayPartial(overlayBmp, screenRect, false);
    }

    @WorkerThread
    public void showOrUpdateFloatingOverlayPartial(
            @NonNull Bitmap overlayBmp,
            @NonNull Rect screenRect,
            boolean deghostRegion) {
        Rect dirty = new Rect(screenRect);
        Bitmap oldBmp;
        synchronized (floatingOverlayLock) {
            oldBmp = floatingOverlayBitmap;
            if (!floatingOverlayRect.isEmpty()) {
                dirty.union(floatingOverlayRect);
            }
            floatingOverlayBitmap = overlayBmp;
            floatingOverlayRect.set(screenRect);
        }
        if (oldBmp != null && oldBmp != overlayBmp && !oldBmp.isRecycled()) {
            oldBmp.recycle();
        }
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null || dirty.isEmpty()) {
            return;
        }
        dirty.inset(-6, -6);
        if (!dirty.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight()) || dirty.isEmpty()) {
            return;
        }
        cancelPendingLocalizedDeghost();
        redrawScreenRectToBitmap(dirty);
        try {
            refreshPartialStrict(new RectF(dirty));
        } catch (Exception e) {
            e.printStackTrace();
        }
        if (deghostRegion) {
            scheduleLocalizedRegalDeghost(dirty);
        }
    }

    /**
     * Removes the floating action bar / inline popover and restores ONLY the page pixels underneath
     * it via localized partial refresh — ZERO `leaveScribbleMode`, ZERO full-screen refresh!
     */
    @WorkerThread
    public void clearFloatingOverlayPartial() {
        clearFloatingOverlayPartial(false);
    }

    @WorkerThread
    public void clearFloatingOverlayPartial(boolean deghostRegion) {
        Rect oldRect = new Rect();
        Bitmap oldBmp;
        synchronized (floatingOverlayLock) {
            oldBmp = floatingOverlayBitmap;
            oldRect.set(floatingOverlayRect);
            floatingOverlayBitmap = null;
            floatingOverlayRect.setEmpty();
        }
        if (oldBmp != null && !oldBmp.isRecycled()) {
            oldBmp.recycle();
        }
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null || oldRect.isEmpty()) {
            return;
        }
        oldRect.inset(-6, -6);
        if (!oldRect.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight()) || oldRect.isEmpty()) {
            return;
        }
        cancelPendingLocalizedDeghost();
        redrawScreenRectToBitmap(oldRect);
        try {
            refreshPartialStrict(new RectF(oldRect));
        } catch (Exception e) {
            e.printStackTrace();
        }
        if (deghostRegion) {
            scheduleLocalizedRegalDeghost(oldRect);
        }
    }

    private void cancelPendingLocalizedDeghost() {
        SurfaceView sv = getSurfaceView();
        Runnable prev;
        synchronized (floatingOverlayLock) {
            prev = pendingRegionDeghostRunnable;
            pendingRegionDeghostRunnable = null;
        }
        if (sv != null && prev != null) {
            sv.removeCallbacks(prev);
        }
    }

    /**
     * Schedules a single flashless Carta 1200 Regal regional refresh strictly over [dirtyRect] on
     * the UI thread right after RenderThread latches the final SurfaceView frame — ZERO blank white
     * frame, ZERO sleep lag, ZERO full-screen refresh!
     */
    private void scheduleLocalizedRegalDeghost(@NonNull Rect dirtyRect) {
        SurfaceView sv = getSurfaceView();
        if (sv == null || !isHostSurfaceValid(sv) || dirtyRect.isEmpty()) {
            return;
        }
        final Rect region = new Rect(dirtyRect);
        Runnable task = () -> {
            synchronized (floatingOverlayLock) {
                pendingRegionDeghostRunnable = null;
            }
            if (!sv.isAttachedToWindow() || !isHostSurfaceValid(sv)) {
                return;
            }
            try {
                EpdController.refreshScreenRegion(
                        sv,
                        region.left,
                        region.top,
                        region.right,
                        region.bottom,
                        EinkPartialRefreshMode.resolvePopoverDeghostMode());
            } catch (Throwable ignored) {
            }
        };
        synchronized (floatingOverlayLock) {
            pendingRegionDeghostRunnable = task;
        }
        sv.postDelayed(task, EinkPartialRefreshMode.POPOVER_REGAL_CLEANUP_DELAY_MS);
    }

    /**
     * Blits the entire freshly redrawn offscreen bitmap onto SurfaceView WITHOUT calling
     * `setRawDrawingRenderEnabled(false)` / `leaveScribbleMode()` / `NormalRenderer.enablePost(1)`
     * so manual Full Refresh keeps Onyx's active handwriting session intact!
     */
    @WorkerThread
    public void blitFullCanvasKeepingHandwritingState() {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null) {
            return;
        }
        try {
            refreshPartialStrict(new RectF(0f, 0f, bitmap.getWidth(), bitmap.getHeight()));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private RectF computeDiffDirtyRect(List<Shape> oldList, List<Shape> newList) {
        RectF dirty = null;
        for (Shape s : oldList) {
            if (s != null && !newList.contains(s) && s.getBoundingRect() != null) {
                dirty = unionShapeRect(dirty, s);
            }
        }
        for (Shape s : newList) {
            if (s != null && !oldList.contains(s) && s.getBoundingRect() != null) {
                dirty = unionShapeRect(dirty, s);
            }
        }
        if (dirty != null) {
            dirty.inset(-16f, -16f);
        }
        return dirty;
    }

    private RectF unionShapeRect(RectF target, Shape shape) {
        RectF sr = new RectF(shape.getBoundingRect());
        float pad = Math.max(8f, shape.getRenderStrokeWidth() / 2f + 6f);
        sr.inset(-pad, -pad);
        if (target == null) {
            return sr;
        }
        target.union(sr);
        return target;
    }

    public void destroy() {
        getRenderContext().eraseArgs = null;
        getRenderContext().recycleBitmap();
        if (touchHelper != null) {
            touchHelper.closeRawDrawing();
            touchHelper = null;
        }
        drawShape.clear();
        pageHistory.clear();
        synchronized (pageImages) {
            pageImages.clear();
        }
        splitModeEnabled = false;
        splitTopBarHeightPx = 0;
        activeInputOnTopPane = false;
        splitDrawShape.clear();
        splitPageHistory.clear();
        synchronized (splitPageImages) {
            splitPageImages.clear();
        }
        splitViewportState = ViewportState.Companion.getIDENTITY();
        splitPdfPath = null;
        splitPdfPageIndex = -1;
        splitPageStateListener = null;
        clearImageBitmapCache();
        recycleLassoDragBitmaps();
        cancelPendingLocalizedDeghost();
        synchronized (floatingOverlayLock) {
            if (floatingOverlayBitmap != null && !floatingOverlayBitmap.isRecycled()) {
                floatingOverlayBitmap.recycle();
            }
            floatingOverlayBitmap = null;
            floatingOverlayRect.setEmpty();
        }
        viewportState = ViewportState.Companion.getIDENTITY();
        currentPdfPath = null;
        currentPdfPageIndex = -1;
        pageStateListener = null;
        handwritingPrimeListener = null;
        hardwareHandwritingPrimed = false;
        appliedSurfaceUpdateMode = null;
        surfaceView = null;
        hostSurfaceAttached = false;
        rawSessionNeedsRestart = false;
        lastAttachedGlobalRect.setEmpty();
        logicalPageHeightPx = 0;
        currentMode = InteractiveMode.SCRIBBLE;
    }

    @WorkerThread
    public void releaseRawSession() {
        setHardwareHandwritingPrimed(false);
        appliedSurfaceUpdateMode = null;
        rawSessionNeedsRestart = true;
        hostSurfaceAttached = false;
        lastAttachedGlobalRect.setEmpty();
        if (touchHelper != null) {
            try {
                touchHelper.closeRawDrawing();
            } catch (Throwable ignored) {
            }
            touchHelper = null;
        }
    }

    public boolean needsRawSessionRestart() {
        return rawSessionNeedsRestart;
    }

    public void attachHostView(@NonNull SurfaceView view, View floatMenuLayout, boolean hostViewFocused, RawInputCallback callback) {
        if (view.getWidth() == 0 || view.getHeight() == 0) {
            throw new IllegalStateException("can not start when view width or height is 0");
        }
        Rect currentGlobalRect = ViewUtils.globalVisibleRect(view);
        boolean sameGlobalRect = !currentGlobalRect.isEmpty() && currentGlobalRect.equals(lastAttachedGlobalRect);
        Bitmap existingBitmap = getRenderContext().bitmap;
        boolean sameSize = existingBitmap != null
                && existingBitmap.getWidth() == view.getWidth()
                && existingBitmap.getHeight() == view.getHeight();
        boolean preserveBitmap = surfaceView != null
                && surfaceView == view
                && BitmapUtils.isValid(existingBitmap)
                && sameSize
                && sameGlobalRect
                && !rawSessionNeedsRestart
                && touchHelper != null;
        if (hostSurfaceAttached && preserveBitmap && isHostSurfaceValid(view)) {
            Debug.i(getClass(), "not attach for note view not changed");
            return;
        }
        surfaceView = view;
        appliedSurfaceUpdateMode = null;
        setHardwareHandwritingPrimed(false);
        if (!preserveBitmap) {
            viewportState = viewportState.clamped(
                    view.getWidth(),
                    view.getHeight(),
                    getLogicalPageHeight(view.getHeight()));
            getRenderContext().recycleBitmap();
            getRenderContext().bitmap = createBitmap();
            bindCanvasToBitmap();
        }
        if (touchHelper != null) {
            try {
                touchHelper.closeRawDrawing();
            } catch (Throwable ignored) {
            }
            touchHelper = null;
        }
        touchHelper = TouchHelper.create(view, callback);
        touchHelper.setPostInputEvent(true);

        Rect limitRect = new Rect(0, 0, view.getWidth(), view.getHeight());
        List<Rect> excludeRectList = new ArrayList<>();
        if (floatMenuLayout != null && floatMenuLayout.getVisibility() == View.VISIBLE) {
            Rect funcMenuExcludeRect = ViewUtils.relativelyParentRect(floatMenuLayout);
            if (funcMenuExcludeRect != null && !funcMenuExcludeRect.isEmpty()) {
                excludeRectList.add(funcMenuExcludeRect);
            }
        }
        PenBundle.getInstance().setExcludeRectList(excludeRectList);
        touchHelper.setLimitRect(limitRect, excludeRectList);

        touchHelper.openRawDrawing();
        // Re-apply limit rect right after openRawDrawing() so native reader & EPD limit match the moved/resized SurfaceView
        touchHelper.setLimitRect(limitRect, excludeRectList);
        touchHelper.setPenUpRefreshEnabled(PenBundle.getInstance().isEnablePenUpRefresh());
        touchHelper.setPenUpRefreshTimeMs(PenBundle.getInstance().getPenUpRefreshTimeMs());
        lastAttachedGlobalRect.set(currentGlobalRect);
        hostSurfaceAttached = true;
        rawSessionNeedsRestart = false;
        if (hostViewFocused) {
            touchHelper.forceSetRawDrawingEnabled(false);
        }
        if (!preserveBitmap) {
            restoreDrawShapesToBitmap();
        }
    }

    @WorkerThread
    public void syncCurrentLimitAndExcludeRects() {
        TouchHelper th = getTouchHelper();
        SurfaceView sv = getSurfaceView();
        if (th == null || sv == null || sv.getWidth() <= 0 || sv.getHeight() <= 0) {
            return;
        }
        Rect limitRect = new Rect(0, 0, sv.getWidth(), sv.getHeight());
        List<Rect> excludes = PenBundle.getInstance().getExcludeRectList();
        List<Rect> resolved = excludes != null ? new ArrayList<>(excludes) : new ArrayList<>();
        ensureNonEmptyExcludeRects(resolved, sv);
        th.setLimitRect(limitRect, resolved);
    }

    private static boolean isHostSurfaceValid(SurfaceView view) {
        if (view == null) {
            return false;
        }
        try {
            return view.getHolder().getSurface().isValid();
        } catch (Exception e) {
            return false;
        }
    }

    public void setViewPoint(View renderView) {
        Rect rect = ViewUtils.globalVisibleRect(renderView);
        getRenderContext().viewPoint = new Point(rect.left, rect.top);
    }

    public void setSurfaceView(SurfaceView surfaceView) {
        this.surfaceView = surfaceView;
    }

    public TouchHelper getTouchHelper() {
        return touchHelper;
    }

    public SurfaceView getSurfaceView() {
        return surfaceView;
    }

    public Rect getViewRect() {
        Rect rect = new Rect();
        if (surfaceView == null) {
            return rect;
        }
        getSurfaceView().getLocalVisibleRect(rect);
        return rect;
    }

    public Bitmap createBitmap() {
        SurfaceView sv = getSurfaceView();
        if (sv == null) {
            return null;
        }
        int w = sv.getWidth();
        int h = sv.getHeight();
        if (w <= 0 || h <= 0) {
            Rect limitRect = new Rect();
            sv.getLocalVisibleRect(limitRect);
            w = limitRect.width();
            h = limitRect.height();
        }
        if (w <= 0 || h <= 0) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bitmap.setDensity(Bitmap.DENSITY_NONE);
        Canvas c = new Canvas(bitmap);
        c.setDensity(Bitmap.DENSITY_NONE);
        drawPageBackgroundAndImages(c, bitmap.getWidth(), bitmap.getHeight(), null);
        return bitmap;
    }

    public Canvas getCanvas() {
        Canvas canvas = getRenderContext().canvas;
        if (canvas == null) {
            bindCanvasToBitmap();
            return getRenderContext().canvas;
        }
        return canvas;
    }

    private void bindCanvasToBitmap() {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null) {
            getRenderContext().canvas = null;
            return;
        }
        getRenderContext().canvas = new Canvas(bitmap);
    }

    @WorkerThread
    public void restoreDrawShapesToBitmap() {
        if (getRenderContext().bitmap == null) {
            return;
        }
        redrawAllShapesToBitmap();
    }

    public EventBus getEventBus() {
        return eventBus;
    }

    public RendererHelper getRendererHelper() {
        if (rendererHelper == null) {
            rendererHelper = new RendererHelper();
        }
        return rendererHelper;
    }

    public Observable<PenManager> createObservable() {
        return Observable.just(this)
                .observeOn(getObserveOn());
    }

    public Scheduler getObserveOn() {
        return getRxScheduler().getObserveOn();
    }

    private RxScheduler getRxScheduler() {
        if (rxScheduler == null) {
            rxScheduler = RxScheduler.sharedSingleThreadManager();
        }
        return rxScheduler;
    }

    public List<Shape> getDrawShape() {
        return isActiveInputOnTopPane() ? splitDrawShape : drawShape;
    }

    @WorkerThread
    public Rect getLimitNoteRect() {
        return getViewRect();
    }

    @WorkerThread
    public void setDrawLimitRect(List<Rect> limitRectList) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setLimitRect(limitRectList);
    }

    @WorkerThread
    public void setDrawExcludeRect(List<Rect> excludeRectList) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setExcludeRect(excludeRectList);
    }

    @WorkerThread
    public void setStrokeWidth(float penWidth) {
        if (getTouchHelper() == null) {
            return;
        }
        // Convert mm to px and scale by active pane's viewport zoom so live Onyx ink matches zoomed vector ink
        float penWidthPx = mmToPx(penWidth) * getActiveViewportState().getScale();
        getTouchHelper().setStrokeWidth(penWidthPx);
    }

    private static final float MM_OF_ONE_INCH = 25.4f;

    private float mmToPx(float mm) {
        return mm * ResManager.getAppContext().getResources().getDisplayMetrics().densityDpi / MM_OF_ONE_INCH;
    }

    @WorkerThread
    public void setStrokeStyle(int style) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setStrokeStyle(style);
    }

    @WorkerThread
    public void setStrokeColor(int color) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setStrokeColor(color);
    }

    @WorkerThread
    public void setPenUpRefreshEnabled(boolean enabled) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setPenUpRefreshEnabled(enabled);
    }

    @WorkerThread
    public void setPenUpRefreshTimeMs(int time) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setPenUpRefreshTimeMs(time);
    }

    @WorkerThread
    public void setRawDrawingEnabled(final boolean enable) {
        if (!enable) {
            setHardwareHandwritingPrimed(false);
        }
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setRawDrawingEnabled(enable);
        android.util.Log.e("zzzzwb", "setRawDrawingEnabled:  enable = " + enable);
    }

    @WorkerThread
    public void setRawDrawingRenderEnabled(final boolean enable) {
        if (!enable) {
            setHardwareHandwritingPrimed(false);
        }
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setRawDrawingRenderEnabled(enable);
        android.util.Log.e("zzzzwb", "setRawDrawingRenderEnabled:  enable = " + enable);
    }

    @WorkerThread
    public void setEraserRawDrawingEnabled(boolean enabled, int eraserStrokeStyle) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setEraserRawDrawingEnabled(enabled, eraserStrokeStyle);
    }

    @WorkerThread
    public void setErasePathDrawing(boolean drawing, int eraseType) {
        setEraserRawDrawingEnabled(drawing, EraserTrackHelper.eraserStrokeStyle(eraseType));
    }

    @WorkerThread
    public void prepareAppTrackEraseBegin() {
        if (!isRawDrawingRenderEnabled()) {
            return;
        }
        activeRenderMode(InteractiveMode.SCRIBBLE);
        getRenderContext().eraseArgs = null;
        renderToScreen();
    }

    @WorkerThread
    public void applyAreaErasePreviewParams() {
        PenBundle penBundle = PenBundle.getInstance();
        if (EraserTrackHelper.useSfTrack(penBundle, EraseTypes.ERASER_AREA)) {
            applySfAreaTouchHelperParams();
            warmDashDeviceParameters(penBundle);
            applyCapEraseStrokeConfig(penBundle);
            forceRawDrawingEnabled();
        } else {
            applyLegacyEraseTouchHelperParams();
            warmDashDeviceParameters(penBundle);
            setRawInputReaderEnable(true);
        }
    }

    @WorkerThread
    public void applyStrokeMoveErasePreviewParams() {
        PenBundle penBundle = PenBundle.getInstance();
        applyEraseTouchHelperParams(penBundle);
        warmDashDeviceParameters(penBundle);
        applyCapEraseStrokeConfig(penBundle);
        if (EraserTrackHelper.shouldForceRawDrawing(penBundle, penBundle.getCurrentEraseType())) {
            forceRawDrawingEnabled();
        }
    }

    @WorkerThread
    public void applyErasePenParams() {
        activeRenderMode(InteractiveMode.SCRIBBLE);
        PenBundle penBundle = PenBundle.getInstance();
        if (!penBundle.isEraseTool()) {
            applyBrushTouchHelperParams(penBundle);
            warmDashDeviceParameters(penBundle);
            applyCapEraseStrokeConfig(penBundle);
            return;
        }
        applyEraseTouchHelperParams(penBundle);
        warmDashDeviceParameters(penBundle);
        applyEraseResumeAttrs(penBundle);
        if (EraserTrackHelper.shouldForceRawDrawing(penBundle, penBundle.getCurrentEraseType())) {
            forceRawDrawingEnabled();
        }
    }

    @WorkerThread
    public void applyCurrentPenState() {
        if (getTouchHelper() == null) {
            return;
        }
        if (!getTouchHelper().isRawDrawingCreated()) {
            getTouchHelper().restartRawDrawing();
        }
        syncCurrentLimitAndExcludeRects();
        PenBundle penBundle = PenBundle.getInstance();
        setPenUpRefreshEnabled(penBundle.isEnablePenUpRefresh());
        setPenUpRefreshTimeMs(penBundle.getPenUpRefreshTimeMs());
        setRawDrawingEnabled(true);
        applyErasePenParams();
        setRawInputReaderEnable(true);
        if (!penBundle.isEraseTool()
                || EraserTrackHelper.shouldForceRawDrawing(penBundle, penBundle.getCurrentEraseType())) {
            forceRawDrawingEnabled();
        }
    }

    /**
     * Restores full Onyx hardware raw drawing state (`PEN_DRAWING = 2`) and primes SurfaceFlinger's
     * hardware handwriting session via an invisible sub-pixel corner stroke cycle so Side Rail and
     * partial updates stay flashless immediately without requiring a physical stylus stroke first.
     */
    @WorkerThread
    public void applyCurrentPenStateAndLockScribble() {
        applyCurrentPenState();
        primeHardwareHandwritingSession(true);
    }

    /**
     * Sends an invisible 0.5px background-colored hardware stroke cycle directly to Onyx
     * SurfaceFlinger's handwriting compositor (`startStroke`/`finishStroke` + `moveTo`/`quadTo`/`penUp`),
     * optionally restoring the active brush/eraser parameters right afterward.
     */
    @WorkerThread
    public void primeHardwareHandwritingSession(boolean restoreActiveToolParams) {
        SurfaceView sv = getSurfaceView();
        TouchHelper th = getTouchHelper();
        if (sv == null || th == null || !isHostSurfaceValid(sv) || !isRawDrawingRenderEnabled()) {
            return;
        }
        int svW = sv.getWidth();
        int svH = sv.getHeight();
        if (svW <= 8 || svH <= 8) {
            return;
        }
        float viewX = svW - 2f;
        float viewY = svH - 2f;
        int bgColor = Color.WHITE;
        Bitmap bmp = getRenderContext().bitmap;
        if (bmp != null && !bmp.isRecycled()) {
            int px = Math.max(0, Math.min(bmp.getWidth() - 1, Math.round(viewX)));
            int py = Math.max(0, Math.min(bmp.getHeight() - 1, Math.round(viewY)));
            bgColor = bmp.getPixel(px, py) | 0xFF000000;
        }
        try {
            EpdController.setStrokeStyle(TouchHelper.STROKE_STYLE_PENCIL);
            EpdController.setStrokeColor(bgColor);
            EpdController.setStrokeWidth(0.5f);

            float[] epdPt = new float[]{viewX, viewY};
            try {
                EpdController.mapToEpd(sv, new float[]{viewX, viewY}, epdPt);
            } catch (Throwable ignored) {
            }
            float nowMs = (float) (android.os.SystemClock.uptimeMillis() & 0xFFFFFL);
            float tinyPressure = 1f;
            try {
                float maxP = EpdController.getMaxTouchPressure();
                if (maxP > 0f) {
                    tinyPressure = Math.max(1f, maxP * 0.01f);
                }
            } catch (Throwable ignored) {
            }
            try {
                EpdController.startStroke(0.5f, epdPt[0], epdPt[1], tinyPressure, 1f, nowMs);
                EpdController.finishStroke(0.5f, epdPt[0], epdPt[1], 0f, 1f, nowMs + 1f);
            } catch (Throwable ignored) {
            }
            try {
                EpdController.moveTo(sv, viewX, viewY, 0.5f);
                EpdController.quadTo(sv, viewX, viewY, UpdateMode.DU);
                EpdController.penUp();
            } catch (Throwable ignored) {
            }
            setHardwareHandwritingPrimed(true);
        } catch (Throwable ignored) {
        } finally {
            if (restoreActiveToolParams) {
                try {
                    applyErasePenParams();
                    setRawInputReaderEnable(true);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @WorkerThread
    public void enterHardwareScribbleLock() {
        primeHardwareHandwritingSession(true);
    }

    /**
     * Lightweight tool switch (Pen <-> Pen or Pen <-> Eraser): updates ONLY TouchHelper pen/eraser
     * parameters without re-rendering or blitting the full SurfaceView bitmap (zero canvas refresh!).
     */
    @WorkerThread
    public void applyToolSwitchLight() {
        if (getTouchHelper() == null) {
            return;
        }
        getRenderContext().eraseArgs = null;
        activeRenderMode(InteractiveMode.SCRIBBLE);
        applyErasePenParams();
        setRawInputReaderEnable(true);
    }

    /**
     * Tool brush/erase switch: keep shape bitmap, apply current pen attrs, then blit to screen.
     */
    @WorkerThread
    public void applyToolSwitchWithRefresh() {
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        activeRenderMode(InteractiveMode.SCRIBBLE);
        redrawAllShapesToBitmap();
        applyErasePenParams();
        renderToScreen();
    }

    @WorkerThread
    public void redrawAllShapesToBitmap() {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null) {
            return;
        }
        activeRenderMode(InteractiveMode.SCRIBBLE);
        Canvas c = getCanvas();
        if (splitModeEnabled) {
            drawPaneBackgroundAndImages(c, true, bitmap.getWidth(), bitmap.getHeight(), null, getSplitPageImagesSnapshot());
            if (!splitDrawShape.isEmpty()) {
                renderShapesInPaneWithViewport(true, new ArrayList<>(splitDrawShape));
            }
            drawPaneStudyTapes(c, true, bitmap.getWidth(), bitmap.getHeight());
            drawPaneBackgroundAndImages(c, false, bitmap.getWidth(), bitmap.getHeight(), null, getPageImagesSnapshot());
            if (!drawShape.isEmpty()) {
                renderShapesInPaneWithViewport(false, new ArrayList<>(drawShape));
            }
            drawPaneStudyTapes(c, false, bitmap.getWidth(), bitmap.getHeight());
            drawSplitDividerLine(c, bitmap.getWidth());
        } else {
            drawPaneBackgroundAndImages(c, false, bitmap.getWidth(), bitmap.getHeight(), null, getPageImagesSnapshot());
            if (!drawShape.isEmpty()) {
                renderShapesInPaneWithViewport(false, new ArrayList<>(drawShape));
            }
            drawPaneStudyTapes(c, false, bitmap.getWidth(), bitmap.getHeight());
        }
        drawFloatingOverlayIfPresent(c, null);
    }

    @WorkerThread
    public void refreshPartial(@NonNull RectF refreshRect) throws Exception {
        refreshPartialImpl(refreshRect, true);
    }

    @WorkerThread
    public void refreshPartialStrict(@NonNull RectF refreshRect) throws Exception {
        refreshPartialImpl(refreshRect, false);
    }

    @WorkerThread
    private void refreshPartialImpl(@NonNull RectF refreshRect, boolean allowFullFallback) throws Exception {
        RendererHelper.RenderContext context = getRenderContext();
        Bitmap bitmap = context.bitmap;
        if (bitmap == null) {
            return;
        }
        RectF padded = new RectF(refreshRect);
        float pad = Math.max(18f, mmToPx(PenBundle.getInstance().getCurrentStrokeWidth()) + 12f);
        padded.inset(-pad, -pad);
        if (!padded.intersect(0f, 0f, bitmap.getWidth(), bitmap.getHeight()) || padded.isEmpty()) {
            return;
        }
        if (allowFullFallback && shouldUseFullRefresh(padded, bitmap.getWidth(), bitmap.getHeight())) {
            context.clipRect = null;
            activeRenderMode(InteractiveMode.SCRIBBLE);
            renderToScreen();
            return;
        }
        try {
            UpdateMode partialMode = EinkPartialRefreshMode.resolveUpdateMode(hardwareHandwritingPrimed);
            applySurfaceUpdateMode(partialMode);
            context.clipRect = padded;
            activeRenderMode(InteractiveMode.SCRIBBLE_PARTIAL_REFRESH);
            getRendererHelper().renderToScreen(getCurrentMode(), getSurfaceView(), getRenderContext());
        } finally {
            context.clipRect = null;
            // Do NOT call resetViewUpdateMode(sv) here: lockHardwareCanvas posts asynchronously via
            // GPU RenderThread, so resetting immediately races SurfaceFlinger back to Regal/GC!
            activeRenderMode(InteractiveMode.SCRIBBLE);
        }
    }

    private static boolean shouldUseFullRefresh(RectF refreshRect, int bitmapW, int bitmapH) {
        if (bitmapW <= 0 || bitmapH <= 0) {
            return true;
        }
        RectF clipped = new RectF(refreshRect);
        clipped.intersect(0, 0, bitmapW, bitmapH);
        if (clipped.isEmpty()) {
            return true;
        }
        float bitmapArea = bitmapW * (float) bitmapH;
        return (clipped.width() * clipped.height()) / bitmapArea >= PARTIAL_REFRESH_MAX_AREA_RATIO;
    }

    private void applySfAreaTouchHelperParams() {
        setBrushRawDrawingEnabled(true);
        setRawDrawingEnabled(true);
        setStrokeStyle(TouchHelper.STROKE_STYLE_DASH);
        setStrokeWidthPx(PenConstant.DASH_STROKE_WIDTH);
        setStrokeColor(Color.BLACK);
        setRawDrawingRenderEnabled(true);
    }

    private void applyEraseTouchHelperParams(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        if (!EraserTrackHelper.useSfTrack(penBundle, eraseType)) {
            applyLegacyEraseTouchHelperParams();
            return;
        }
        if (eraseType == EraseTypes.ERASER_AREA) {
            applySfAreaTouchHelperParams();
        } else {
            applySfMoveStrokeTouchHelperParams(penBundle);
        }
    }

    private void applySfMoveStrokeTouchHelperParams(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        float eraseWidth = penBundle.getEraseWidth(eraseType);
        setBrushRawDrawingEnabled(true);
        setRawDrawingEnabled(true);
        setStrokeStyle(StrokeStyle.SOFT_ERASER);
        setStrokeWidthPx(eraseWidth);
        setStrokeColor(Color.BLACK);
        setRawDrawingRenderEnabled(true);
        setRawInputReaderEnable(true);
        setEraserRawDrawingEnabled(true, StrokeStyle.SOFT_ERASER);
    }

    private void applyLegacyEraseTouchHelperParams() {
        setEraserRawDrawingEnabled(false, StrokeStyle.SOFT_ERASER);
        setBrushRawDrawingEnabled(false);
        setRawDrawingRenderEnabled(false);
        setRawInputReaderEnable(true);
    }

    private void applyBrushTouchHelperParams(PenBundle penBundle) {
        setBrushRawDrawingEnabled(true);
        int shapeType = penBundle.getCurrentShapeType();
        int texture = penBundle.getCurrentTexture();
        int strokeStyle = ShapeFactory.getStrokeStyle(shapeType, texture);
        setStrokeStyle(strokeStyle);
        setStrokeWidth(penBundle.getCurrentStrokeWidth());
        boolean isMarker = (shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE);
        setStrokeColor(StrokeColor.toEinkDisplayColor(penBundle.getCurrentStrokeColor(), isMarker));
        if (ShapeTexture.isDashed(texture)) {
            float dashWidthPx = Math.max(2f, mmToPx(penBundle.getCurrentStrokeWidth()) * getActiveViewportState().getScale());
            Device.currentDevice().setStrokeParameters(TouchHelper.STROKE_STYLE_DASH, new float[]{dashWidthPx});
        } else {
            applyStrokeParameters(shapeType, strokeStyle);
        }
        setRawDrawingRenderEnabled(true);
        setRawInputReaderEnable(true);
    }

    public void applyStrokeParameters(int shapeType, int strokeStyle) {
        float[] merged = PenInfoUtils.mergeStrokeParameters(
                shapeType, Device.currentDevice().getStrokeParameters(strokeStyle));
        if (merged == null) {
            return;
        }
        Device.currentDevice().setStrokeParameters(strokeStyle, merged);
    }

    private void applyCapEraseStrokeConfig(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        // While brush is selected, SF track still arms side-button Soft Eraser.
        setEraserRawDrawingEnabled(
                EraserTrackHelper.useSfTrack(penBundle, eraseType),
                EraserTrackHelper.eraserStrokeStyle(eraseType));
    }

    private void applyEraseResumeAttrs(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        boolean sfTrack = EraserTrackHelper.useSfTrack(penBundle, eraseType);
        setErasePathDrawing(sfTrack, eraseType);
        if (!sfTrack) {
            setBrushRawDrawingEnabled(false);
        }
    }

    @WorkerThread
    public void setBrushRawDrawingEnabled(boolean enabled) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setBrushRawDrawingEnabled(enabled);
    }

    private void warmDashDeviceParameters(PenBundle penBundle) {
        // Preserve custom dashed-pen width when active tool is a dashed brush; otherwise warm standard area/lasso dash width.
        if (penBundle.isEraseTool() || !ShapeTexture.isDashed(penBundle.getCurrentTexture())) {
            Device.currentDevice().setStrokeParameters(
                    TouchHelper.STROKE_STYLE_DASH, new float[]{PenConstant.DASH_STROKE_WIDTH});
        }
        int eraseType = penBundle.getCurrentEraseType();
        float eraseWidth = penBundle.getEraseWidth(
                EraseTypes.isMoveOrStrokeErase(eraseType) ? eraseType : EraseTypes.ERASER_MOVE);
        Device.currentDevice().setStrokeParameters(StrokeStyle.SOFT_ERASER,
                new float[]{eraseWidth, ERASE_PEN_OPACITY, ERASE_PEN_BLACK_OPACITY});
    }

    private void setStrokeWidthPx(float strokeWidthPx) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setStrokeWidth(strokeWidthPx);
    }

    @WorkerThread
    public void forceRawDrawingEnabled() {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().forceSetRawDrawingEnabled(true);
    }

    @WorkerThread
    public void setRawInputReaderEnable(boolean enable) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setRawInputReaderEnable(enable);
        android.util.Log.e("zzzzwb", "setRawInputReaderEnable:  enable = " + enable);
    }

    @WorkerThread
    public boolean isRawDrawingInputEnabled() {
        return getTouchHelper() != null && getTouchHelper().isRawDrawingInputEnabled();
    }

    @WorkerThread
    public boolean isRawDrawingRenderEnabled() {
        return getTouchHelper() != null && getTouchHelper().isRawDrawingRenderEnabled();
    }

    @WorkerThread
    public void activeRenderMode(InteractiveMode mode) {
        if (currentMode.equals(mode)) {
            return;
        }
        getRendererHelper().getRenderer(currentMode).onDeactivate(surfaceView);
        this.currentMode = mode;
        getRendererHelper().getRenderer(currentMode).onActive(surfaceView);
    }

    @WorkerThread
    public InteractiveMode getCurrentMode() {
        return currentMode;
    }

    @WorkerThread
    public RendererHelper.RenderContext getRenderContext() {
        return getRendererHelper().getRenderContext();
    }

    /**
     * Wipes the rough freehand Onyx hardware ink off the glass while keeping the raw pen input
     * reader ACTIVE, and posts a transient high-contrast A2-safe template SurfaceView frame so
     * grid squares stay razor-visible while resizing/adjusting the shape in UpdateMode.ANIMATION_QUALITY.
     */
    @WorkerThread
    public void clearRawOverlayForLiveShape() {
        boolean activeTop = isActiveInputOnTopPane();
        List<Shape> activeShapes = (splitModeEnabled && activeTop) ? splitDrawShape : drawShape;
        renderFastModeSurface(activeShapes, getPaneImagesSnapshot(activeTop));
    }

    @WorkerThread
    public void renderToScreen() {
        if (getCurrentMode() != InteractiveMode.SCRIBBLE_PARTIAL_REFRESH) {
            // Reset any sticky DU / HAND_WRITING_REPAINT_MODE before full-page NormalRenderer blits
            // so page loads, zoom commits, and manual full refreshes render at full Regal quality.
            applySurfaceUpdateMode(null);
        }
        getRendererHelper().renderToScreen(getCurrentMode(), getSurfaceView(), getRenderContext());
    }

    /**
     * Posts the already-rendered offscreen bitmap to SurfaceView using an explicit E-Ink waveform
     * (e.g. flashless UpdateMode.REGAL or full UpdateMode.GC to scrub A2 ghosting).
     */
    @WorkerThread
    public void renderToScreenWithMode(@NonNull UpdateMode mode) {
        applySurfaceUpdateMode(mode);
        getRendererHelper().renderToScreen(getCurrentMode(), getSurfaceView(), getRenderContext());
    }

    @WorkerThread
    public void renderToBitmap() {
        getRendererHelper().renderToBitmap(getCurrentMode(), getSurfaceView(), getRenderContext());
    }

    @WorkerThread
    public void renderToBitmap(List<Shape> shapes) {
        getRendererHelper().renderToBitmap(getCurrentMode(), ShapeLayerOrder.orderedForRender(shapes));
    }

}
