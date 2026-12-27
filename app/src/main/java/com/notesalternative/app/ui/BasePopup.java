package com.notesalternative.app.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupWindow;

import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.event.PopupWindowChangeEvent;
import com.onyx.android.sdk.api.device.epd.EpdController;
import com.onyx.android.sdk.api.device.epd.UpdateMode;
import com.onyx.android.sdk.utils.EventBusUtils;

public class BasePopup extends PopupWindow {
    protected final Context context;

    public BasePopup(Context context) {
        super(context);
        this.context = context;
    }

    @Override
    public void showAsDropDown(View anchor, int xoff, int yoff, int gravity) {
        applyDuModeToContentTree();
        onPopupWindowChange(true);
        super.showAsDropDown(anchor, xoff, yoff, gravity);
        applyImmersiveToPopupRoot();
    }

    @Override
    public void showAtLocation(View parent, int gravity, int x, int y) {
        applyDuModeToContentTree();
        onPopupWindowChange(true);
        super.showAtLocation(parent, gravity, x, y);
        applyImmersiveToPopupRoot();
    }

    @Override
    public void dismiss() {
        boolean wasShowing = isShowing();
        super.dismiss();
        if (wasShowing) {
            onPopupWindowChange(false);
        }
    }

    private void applyDuModeToContentTree() {
        applyDuModeRecursively(getContentView());
    }

    private void applyImmersiveToPopupRoot() {
        View content = getContentView();
        if (content != null) {
            View root = content.getRootView();
            FullscreenHelper.applyImmersiveToPopupRoot(root);
            applyDuModeRecursively(root);
        }
    }

    public static void applyDuModeRecursively(View view) {
        if (view == null) {
            return;
        }
        try {
            EpdController.setViewDefaultUpdateMode(view, UpdateMode.DU);
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyDuModeRecursively(vg.getChildAt(i));
            }
        }
    }

    private void onPopupWindowChange(boolean show) {
        EventBusUtils.safelyPostEvent(
                PenBundle.getInstance().getPenManager().getEventBus(),
                new PopupWindowChangeEvent(show));
    }
}
