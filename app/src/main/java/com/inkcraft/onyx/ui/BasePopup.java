package com.inkcraft.onyx.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.widget.PopupWindow;

import com.inkcraft.onyx.pen.action.PopupChangeAction;

/**
 * Base native PopupWindow for Pen & Eraser settings on Boox E-Ink.
 *
 * Uses `setFocusable(false)` + `setTouchable(true)` + `setOutsideTouchable(true)` so the popup
 * NEVER steals window focus from the immersive Activity — preventing Android SystemUI from
 * sliding up the bottom navigation bar and preventing redundant full-screen window refreshes
 * on open and dismiss.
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

    private void ensureNonFocusableImmersive() {
        setFocusable(false);
        setTouchable(true);
        setOutsideTouchable(true);
    }

    @Override
    public void showAsDropDown(View anchor, int xoff, int yoff, int gravity) {
        ensureNonFocusableImmersive();
        onPopupWindowChange(true);
        super.showAsDropDown(anchor, xoff, yoff, gravity);
    }

    @Override
    public void showAtLocation(View parent, int gravity, int x, int y) {
        ensureNonFocusableImmersive();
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
