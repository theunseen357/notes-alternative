package com.notesalternative.app.pen.erase.input;

import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.notesalternative.app.model.LamyEraserBounceGuard;
import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.PenManager;
import com.notesalternative.app.pen.erase.EraseController;
import com.notesalternative.app.pen.erase.EraseLifecycleCallbacks;
import com.notesalternative.app.pen.erase.bean.EraseContext;
import com.notesalternative.app.pen.erase.data.EraseTypes;
import com.notesalternative.app.pen.util.ShapeUtils;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.RawInputCallback;
import com.onyx.android.sdk.pen.data.TouchPointList;
import com.onyx.android.sdk.rx.ObservableHolder;

import java.util.ArrayList;
import java.util.List;

/**
 * Routes one raw-pen gesture to draw, erase, or hardware-speed Lasso dash selection.
 * Supports LIVE Hold-to-Snap Auto-Shapes while the pen tip is still resting on the screen!
 */
public class DrawEraseInputHandler extends RawInputCallback {

    private enum GestureMode {
        DRAW,
        ERASE,
        LASSO,
        SUPPRESSED
    }

    public interface ShapeCommitCallback {
        void onCommitShape(TouchPointList touchPointList, boolean heldForAutoShape);

        /**
         * Called LIVE while the stylus tip is still held motionless on screen for autoShapeHoldMs.
         * Return true if a geometric shape was recognized & interactive live adjustment started.
         */
        default boolean onTryLiveAutoShape(TouchPointList liveSnapshot) {
            return false;
        }

        /**
         * Called while the user continues dragging the stylus tip AFTER live auto-shape snapped,
         * allowing smooth real-time resizing / length & angle adjustment before lifting the pen.
         */
        default void onLiveAutoShapeMove(TouchPoint screenPoint) {
        }

        /**
         * Called when the stylus lifts after live interactive shape adjustment, committing the final shape.
         */
        default void onFinishLiveAutoShape() {
        }

        /**
         * Called when a hardware-accelerated dashed Lasso loop completes on pen-up.
         */
        default void onLassoLoopCompleted(TouchPointList touchPointList) {
        }
    }

    public interface EraseFinishedCallback {
        void onEraseFinished();
    }

    public interface PenContactListener {
        void onPenContactChanged(boolean touching);
    }

    private final PenBundle penBundle;
    private final PenManager penManager;
    private final EraseController eraseController;
    private final ShapeCommitCallback shapeCommitCallback;
    private final EraseFinishedCallback eraseFinishedCallback;
    private final LamyEraserBounceGuard lamyBounceGuard = new LamyEraserBounceGuard();
    @Nullable
    private volatile PenContactListener penContactListener;

    private final Handler liveHoldHandler = new Handler(Looper.getMainLooper());
    private final Object liveStrokeLock = new Object();
    private final List<TouchPoint> liveStrokePoints = new ArrayList<>();

    private volatile boolean lassoDashMode = false;
    private volatile boolean liveShapeSnappedThisStroke = false;
    private volatile int strokeGeneration = 0;

    private GestureMode currentGestureMode = GestureMode.DRAW;
    private ObservableHolder<TouchPoint> eraseObservable;
    private EraseContext eraseContext;
    private RectF pendingPenUpRefreshRect;
    private boolean drawingStrokeCommitted;
    /** True when system eraser button / pen tip erase starts while brush tool is selected. */
    private boolean shortcutEraseGesture;
    private boolean eraseParamsReady;
    private final List<TouchPoint> pendingEraseMoves = new ArrayList<>();

    // Hold-to-Snap Auto-Shape dwell tracking
    private float drawOriginX = 0f;
    private float drawOriginY = 0f;
    private float dwellAnchorX = 0f;
    private float dwellAnchorY = 0f;
    private long dwellStartUptimeMs = 0L;
    private boolean drawMovedEnoughForShape = false;

    @Nullable
    private Runnable pendingLiveHoldRunnable;

    public DrawEraseInputHandler(@NonNull PenBundle penBundle,
                                 @NonNull PenManager penManager,
                                 @NonNull EraseLifecycleCallbacks lifecycleCallbacks,
                                 @NonNull ShapeCommitCallback shapeCommitCallback,
                                 @Nullable EraseFinishedCallback eraseFinishedCallback) {
        this.penBundle = penBundle;
        this.penManager = penManager;
        this.eraseController = new EraseController(penBundle, penManager, lifecycleCallbacks);
        this.shapeCommitCallback = shapeCommitCallback;
        this.eraseFinishedCallback = eraseFinishedCallback;
    }

    public void setLassoDashMode(boolean enabled) {
        this.lassoDashMode = enabled;
        cancelLiveHoldTimer();
    }

    public void setPenContactListener(@Nullable PenContactListener listener) {
        this.penContactListener = listener;
    }

    public void onStylusSideButtonObserved(boolean pressed, long nowMs) {
        lamyBounceGuard.onSideButtonObserved(pressed, nowMs);
    }

    private void notifyPenContact(boolean touching) {
        PenContactListener listener = penContactListener;
        if (listener != null) {
            listener.onPenContactChanged(touching);
        }
    }

    @Override
    public void onBeginRawDrawing(boolean shortcutDrawing, TouchPoint touchPoint) {
        notifyPenContact(true);
        if (lassoDashMode) {
            beginLassoGesture();
            return;
        }
        if (touchPoint != null) {
            penManager.selectActiveInputPaneByScreenY(touchPoint.y);
        }
        if (penBundle.isEraseTool()) {
            beginEraseGesture(touchPoint);
            return;
        }
        LamyEraserBounceGuard.RawDrawStartAction action =
                lamyBounceGuard.classifyRawDrawStart(SystemClock.uptimeMillis());
        if (action == LamyEraserBounceGuard.RawDrawStartAction.ROUTE_TO_ERASE) {
            beginEraseGesture(touchPoint);
            return;
        }
        if (action == LamyEraserBounceGuard.RawDrawStartAction.SUPPRESS_BOUNCE) {
            beginSuppressedBounceGesture();
            return;
        }
        beginDrawGesture(touchPoint);
    }

    @Override
    public void onEndRawDrawing(boolean outLimitRegion, TouchPoint touchPoint) {
        notifyPenContact(false);
        cancelLiveHoldTimer();
        if (currentGestureMode == GestureMode.ERASE) {
            endEraseGesture();
        }
    }

    @Override
    public void onRawDrawingTouchPointMoveReceived(TouchPoint touchPoint) {
        if (currentGestureMode == GestureMode.LASSO || currentGestureMode == GestureMode.SUPPRESSED) {
            return;
        }
        if (currentGestureMode == GestureMode.ERASE) {
            onEraseMove(touchPoint);
            return;
        }
        if (touchPoint == null) {
            return;
        }
        if (liveShapeSnappedThisStroke) {
            shapeCommitCallback.onLiveAutoShapeMove(touchPoint);
            return;
        }
        synchronized (liveStrokeLock) {
            liveStrokePoints.add(new TouchPoint(touchPoint));
        }
        if (penBundle.isEnableAutoShape() && penBundle.getAutoShapeHoldMs() > 0) {
            float dxOrigin = touchPoint.x - drawOriginX;
            float dyOrigin = touchPoint.y - drawOriginY;
            boolean justMovedEnough = false;
            if (!drawMovedEnoughForShape && (dxOrigin * dxOrigin + dyOrigin * dyOrigin) >= 1600f) {
                drawMovedEnoughForShape = true;
                justMovedEnough = true;
            }
            float dxDwell = touchPoint.x - dwellAnchorX;
            float dyDwell = touchPoint.y - dwellAnchorY;
            if (dxDwell * dxDwell + dyDwell * dyDwell > 484f) { // > 22px moved -> reset hold timer
                dwellAnchorX = touchPoint.x;
                dwellAnchorY = touchPoint.y;
                dwellStartUptimeMs = SystemClock.uptimeMillis();
                if (drawMovedEnoughForShape) {
                    scheduleLiveHoldCheck();
                }
            } else if (justMovedEnough) {
                dwellAnchorX = touchPoint.x;
                dwellAnchorY = touchPoint.y;
                dwellStartUptimeMs = SystemClock.uptimeMillis();
                scheduleLiveHoldCheck();
            }
        }
    }

    @Override
    public void onRawDrawingTouchPointListReceived(TouchPointList touchPointList) {
        cancelLiveHoldTimer();
        if (currentGestureMode == GestureMode.LASSO) {
            currentGestureMode = GestureMode.DRAW;
            shapeCommitCallback.onLassoLoopCompleted(touchPointList);
            return;
        }
        if (currentGestureMode == GestureMode.SUPPRESSED) {
            currentGestureMode = GestureMode.DRAW;
            drawingStrokeCommitted = true;
            pendingPenUpRefreshRect = null;
            synchronized (liveStrokeLock) {
                liveStrokePoints.clear();
            }
            discardStrayHardwareInkOverlay();
            return;
        }
        if (currentGestureMode == GestureMode.ERASE) {
            finishEraseGesture(touchPointList);
            return;
        }
        if (liveShapeSnappedThisStroke) {
            // Finalize interactive hold-and-resize shape cleanly on pen-up!
            liveShapeSnappedThisStroke = false;
            drawingStrokeCommitted = true;
            pendingPenUpRefreshRect = null;
            synchronized (liveStrokeLock) {
                liveStrokePoints.clear();
            }
            shapeCommitCallback.onFinishLiveAutoShape();
            return;
        }
        RectF rawBounds = ShapeUtils.getBoundingRect(touchPointList);
        float maxSpan = rawBounds != null ? Math.max(rawBounds.width(), rawBounds.height()) : 0f;
        if (lamyBounceGuard.shouldDiscardDrawOnCommit(SystemClock.uptimeMillis(), maxSpan)) {
            drawingStrokeCommitted = true;
            pendingPenUpRefreshRect = null;
            synchronized (liveStrokeLock) {
                liveStrokePoints.clear();
            }
            discardStrayHardwareInkOverlay();
            return;
        }
        boolean heldForShape = checkHeldForAutoShape(touchPointList);
        synchronized (liveStrokeLock) {
            liveStrokePoints.clear();
        }
        shapeCommitCallback.onCommitShape(touchPointList, heldForShape);
        drawingStrokeCommitted = true;
        flushPendingPenUpRefresh();
    }

    @Override
    public void onBeginRawErasing(boolean shortcutErasing, TouchPoint point) {
        notifyPenContact(true);
        cancelLiveHoldTimer();
        if (lassoDashMode) {
            beginLassoGesture();
            return;
        }
        if (point != null) {
            penManager.selectActiveInputPaneByScreenY(point.y);
        }
        beginEraseGesture(point);
    }

    @Override
    public void onEndRawErasing(boolean outLimitRegion, TouchPoint point) {
        notifyPenContact(false);
        if (currentGestureMode == GestureMode.LASSO) {
            return;
        }
        endEraseGesture();
    }

    @Override
    public void onRawErasingTouchPointMoveReceived(TouchPoint point) {
        if (currentGestureMode == GestureMode.LASSO) {
            return;
        }
        onEraseMove(point);
    }

    @Override
    public void onRawErasingTouchPointListReceived(TouchPointList pointList) {
        if (currentGestureMode == GestureMode.LASSO) {
            currentGestureMode = GestureMode.DRAW;
            shapeCommitCallback.onLassoLoopCompleted(pointList);
            return;
        }
        finishEraseGesture(pointList);
    }

    @Override
    public void onPenUpRefresh(RectF refreshRect) {
        if (!penBundle.isEnablePenUpRefresh() || lassoDashMode) {
            return;
        }
        if (currentGestureMode != GestureMode.DRAW
                || shortcutEraseGesture
                || eraseContext != null
                || liveShapeSnappedThisStroke) {
            return;
        }
        if (drawingStrokeCommitted) {
            performPenUpRefresh(refreshRect);
        } else {
            pendingPenUpRefreshRect = new RectF(refreshRect);
        }
    }

    private void beginLassoGesture() {
        cancelLiveHoldTimer();
        strokeGeneration++;
        currentGestureMode = GestureMode.LASSO;
        shortcutEraseGesture = false;
        drawingStrokeCommitted = false;
        liveShapeSnappedThisStroke = false;
        pendingPenUpRefreshRect = null;
        synchronized (liveStrokeLock) {
            liveStrokePoints.clear();
        }
    }

    private void beginSuppressedBounceGesture() {
        cancelLiveHoldTimer();
        strokeGeneration++;
        currentGestureMode = GestureMode.SUPPRESSED;
        shortcutEraseGesture = false;
        drawingStrokeCommitted = false;
        liveShapeSnappedThisStroke = false;
        pendingPenUpRefreshRect = null;
        synchronized (liveStrokeLock) {
            liveStrokePoints.clear();
        }
    }

    private void discardStrayHardwareInkOverlay() {
        penManager.createObservable()
                .map(pm -> {
                    pm.clearHardwareRawOverlay();
                    pm.renderToScreen();
                    return pm;
                })
                .subscribe(pm -> {
                }, Throwable::printStackTrace);
    }

    private void beginDrawGesture(TouchPoint startPoint) {
        cancelLiveHoldTimer();
        strokeGeneration++;
        currentGestureMode = GestureMode.DRAW;
        shortcutEraseGesture = false;
        drawingStrokeCommitted = false;
        liveShapeSnappedThisStroke = false;
        pendingPenUpRefreshRect = null;
        lamyBounceGuard.onDrawStarted(SystemClock.uptimeMillis());
        synchronized (liveStrokeLock) {
            liveStrokePoints.clear();
            if (startPoint != null) {
                liveStrokePoints.add(new TouchPoint(startPoint));
            }
        }
        if (startPoint != null) {
            drawOriginX = startPoint.x;
            drawOriginY = startPoint.y;
            dwellAnchorX = startPoint.x;
            dwellAnchorY = startPoint.y;
        }
        dwellStartUptimeMs = SystemClock.uptimeMillis();
        drawMovedEnoughForShape = false;
    }

    private void scheduleLiveHoldCheck() {
        cancelLiveHoldTimer();
        final int holdMs = penBundle.getAutoShapeHoldMs();
        if (!penBundle.isEnableAutoShape() || holdMs <= 0) {
            return;
        }
        final int gen = strokeGeneration;
        Runnable task = () -> {
            if (gen != strokeGeneration
                    || currentGestureMode != GestureMode.DRAW
                    || lassoDashMode
                    || liveShapeSnappedThisStroke
                    || drawingStrokeCommitted) {
                return;
            }
            TouchPointList snapshot = new TouchPointList();
            synchronized (liveStrokeLock) {
                if (liveStrokePoints.size() < 6) {
                    return;
                }
                for (TouchPoint p : liveStrokePoints) {
                    snapshot.add(new TouchPoint(p));
                }
            }
            if (shapeCommitCallback.onTryLiveAutoShape(snapshot)) {
                liveShapeSnappedThisStroke = true;
            }
        };
        pendingLiveHoldRunnable = task;
        liveHoldHandler.postDelayed(task, holdMs);
    }

    private void cancelLiveHoldTimer() {
        Runnable existing = pendingLiveHoldRunnable;
        if (existing != null) {
            liveHoldHandler.removeCallbacks(existing);
            pendingLiveHoldRunnable = null;
        }
    }

    private boolean checkHeldForAutoShape(TouchPointList list) {
        if (!penBundle.isEnableAutoShape() || list == null) {
            return false;
        }
        if (!drawMovedEnoughForShape && !listSpansEnoughForShape(list)) {
            return false;
        }
        int holdThreshold = penBundle.getAutoShapeHoldMs();
        if (holdThreshold <= 0) {
            return false;
        }
        long wallDwell = SystemClock.uptimeMillis() - dwellStartUptimeMs;
        long tailDwell = 0L;
        List<TouchPoint> pts = list.getPoints();
        if (pts != null && pts.size() >= 6) {
            TouchPoint last = pts.get(pts.size() - 1);
            if (last != null) {
                long earliestInDwell = last.timestamp;
                for (int i = pts.size() - 2; i >= 0; i--) {
                    TouchPoint p = pts.get(i);
                    if (p == null) continue;
                    float dx = p.x - last.x;
                    float dy = p.y - last.y;
                    if (dx * dx + dy * dy <= 484f) {
                        earliestInDwell = p.timestamp;
                    } else {
                        break;
                    }
                }
                tailDwell = Math.max(0L, last.timestamp - earliestInDwell);
            }
        }
        return Math.max(wallDwell, tailDwell) >= holdThreshold;
    }

    private boolean listSpansEnoughForShape(TouchPointList list) {
        List<TouchPoint> pts = list.getPoints();
        if (pts == null || pts.size() < 6) {
            return false;
        }
        RectF bounds = ShapeUtils.getBoundingRect(list);
        return bounds != null && (bounds.width() >= 40f || bounds.height() >= 40f);
    }

    private void beginEraseGesture(TouchPoint point) {
        TouchPoint pagePoint = penManager.screenToPagePoint(point);
        currentGestureMode = GestureMode.ERASE;
        pendingPenUpRefreshRect = null;
        boolean temporaryErase = !penBundle.isEraseTool();
        shortcutEraseGesture = temporaryErase;
        removeEraseObserver();
        eraseParamsReady = false;
        pendingEraseMoves.clear();
        if (penBundle.getCurrentEraseType() == EraseTypes.ERASER_AREA) {
            eraseContext = eraseController.begin(pagePoint, temporaryErase, null);
            eraseParamsReady = true;
            return;
        }
        eraseContext = eraseController.begin(
                pagePoint, temporaryErase, () -> onEraseParamsReady(pagePoint));
    }

    private void endEraseGesture() {
        if (shortcutEraseGesture) {
            lamyBounceGuard.onShortcutEraseEnded(SystemClock.uptimeMillis());
        }
        shortcutEraseGesture = false;
    }

    private void onEraseMove(TouchPoint point) {
        TouchPoint pagePoint = penManager.screenToPagePoint(point);
        if (eraseContext != null) {
            eraseContext.addErasePoint(pagePoint);
        }
        if (penBundle.getCurrentEraseType() == EraseTypes.ERASER_AREA) {
            return;
        }
        if (!eraseParamsReady) {
            pendingEraseMoves.add(new TouchPoint(pagePoint));
            return;
        }
        dispatchEraseMove(pagePoint);
    }

    private void finishEraseGesture(TouchPointList pointList) {
        TouchPointList pagePointList = penManager.screenToPagePoints(pointList);
        if (eraseContext != null) {
            eraseContext.addErasePoints(pagePointList);
            eraseContext.setFinishing(true);
        }
        removeEraseObserver();
        EraseContext finishingContext = eraseContext;
        eraseController.finish(finishingContext, () -> {
            eraseContext = null;
            eraseParamsReady = false;
            pendingEraseMoves.clear();
            shortcutEraseGesture = false;
            currentGestureMode = GestureMode.DRAW;
            if (eraseFinishedCallback != null) {
                eraseFinishedCallback.onEraseFinished();
            }
        });
    }

    private void onEraseParamsReady(TouchPoint downPoint) {
        EraseContext context = eraseContext;
        if (context == null || context.isFinishing()) {
            return;
        }
        eraseParamsReady = true;
        if (penBundle.getCurrentEraseType() != EraseTypes.ERASER_AREA) {
            eraseObservable = eraseController.openMoveEraseBuffer(context);
            TouchPointList firstPoints = new TouchPointList();
            firstPoints.add(new TouchPoint(downPoint));
            eraseController.onErasing(firstPoints, context);
            for (TouchPoint pending : pendingEraseMoves) {
                dispatchEraseMove(pending);
            }
            pendingEraseMoves.clear();
        }
    }

    private void dispatchEraseMove(TouchPoint point) {
        if (eraseObservable != null) {
            eraseObservable.onNext(point);
        }
    }

    private void flushPendingPenUpRefresh() {
        if (pendingPenUpRefreshRect != null) {
            performPenUpRefresh(pendingPenUpRefreshRect);
            pendingPenUpRefreshRect = null;
        }
    }

    private void performPenUpRefresh(RectF refreshRect) {
        penManager.createObservable()
                .map(pm -> {
                    pm.refreshPartial(refreshRect);
                    return pm;
                })
                .subscribe(pm -> {
                }, Throwable::printStackTrace);
    }

    private void removeEraseObserver() {
        if (eraseObservable != null) {
            eraseObservable.dispose();
        }
        eraseObservable = null;
    }
}
