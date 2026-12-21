package com.inkcraft.onyx.ui;

import android.content.Context;
import android.view.View;
import android.widget.PopupWindow;

import com.inkcraft.onyx.pen.action.PopupChangeAction;

public class BasePopup extends PopupWindow {
    protected final Context context;

    public BasePopup(Context context) {
        super(context);
        this.context = context;
    }

    @Override
    public void showAsDropDown(View anchor, int xoff, int yoff, int gravity) {
        onPopupWindowChange(true);
        super.showAsDropDown(anchor, xoff, yoff, gravity);
    }

    @Override
    public void showAtLocation(View parent, int gravity, int x, int y) {
        onPopupWindowChange(true);
        super.showAtLocation(parent, gravity, x, y);
    }

    @Override
    public void dismiss() {
        super.dismiss();
        onPopupWindowChange(false);
    }

    private void onPopupWindowChange(boolean show) {
        new PopupChangeAction(show).execute();
    }
}
