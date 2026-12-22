package com.inkcraft.onyx.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.widget.PopupWindow;

import com.inkcraft.onyx.pen.action.PopupChangeAction;
import com.onyx.android.sdk.api.device.epd.EpdController;
import com.onyx.android.sdk.api.device.epd.UpdateMode;

/**
 * Base native PopupWindow for Pen & Eraser settings on Boox E-Ink.
 *
 * Keeps the immersive Activity focused (`setFocusable(false)`) so Android SystemUI never slides up
 * the bottom navigation bar, disables Onyx's `useGCForNewSurface(false)` new-surface full-screen
 * GC flush, and binds `HAND_WRITING_REPAINT_MODE` on the popup root so the popup renders cleanly
 * while `PEN_DRAWING(2)` stays continuously armed (ZERO full-screen flash on open or close!).
 */
public class BasePopup extends PopupWindow {
    protected final Context context;
    private long lastOutsideTouchDownTime = -1L;

    public BasePopup(Context context) {
        super(context);
        this.context = context;
        setFocusable(false);
        setTouchable(true);
        setOutsideTouchable(true);
        setTouchInterceptor((v, event) -> {
            if (event != null && event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                lastOutsideTouchDownTime = event.getDownTime();
                dismiss();
                return true;
            }
            return false;
        });
    }

    public long getLastOutsideTouchDownTime() {
        return lastOutsideTouchDownTime;
    }

    private void prepareFlashlessPopupWindow() {
        setFocusable(false);
        setTouchable(true);
        setOutsideTouchable(true);
        try {
            EpdController.useGCForNewSurface(false);
        } catch (Throwable ignored) {
        }
        View content = getContentView();
        if (content != null) {
            try {
                EpdController.setViewDefaultUpdateMode(content, UpdateMode.HAND_WRITING_REPAINT_MODE);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void showAsDropDown(View anchor, int xoff, int yoff, int gravity) {
        prepareFlashlessPopupWindow();
        onPopupWindowChange(true);
        super.showAsDropDown(anchor, xoff, yoff, gravity);
    }

    @Override
    public void showAtLocation(View parent, int gravity, int x, int y) {
        prepareFlashlessPopupWindow();
        onPopupWindowChange(true);
        super.showAtLocation(parent, gravity, x, y);
    }

    @Override
    public void dismiss() {
        boolean wasShowing = isShowing();
        super.dismiss();
        if (wasShowing) {
            onPopupWindowChange(false);
        }
    }

    private void onPopupWindowChange(boolean show) {
        new PopupChangeAction(show).execute();
    }
}
