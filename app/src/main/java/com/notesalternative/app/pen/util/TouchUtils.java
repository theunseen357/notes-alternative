package com.notesalternative.app.pen.util;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;

import com.onyx.android.sdk.api.device.epd.EpdController;

/**
 * Finger-touch (CTP) palm-rejection helper adapted from OnyxPenDemo's TouchUtils.
 * Restricts touch disable strictly to the canvas rect so toolbar buttons remain finger-tappable.
 */
public final class TouchUtils {

    private TouchUtils() {
    }

    public static void disableFingerTouchOnView(Context context, View targetView) {
        if (context == null || targetView == null) {
            return;
        }
        try {
            Rect rect = new Rect();
            if (targetView.getGlobalVisibleRect(rect) && !rect.isEmpty()) {
                EpdController.setAppCTPDisableRegion(context, new Rect[]{rect});
            }
        } catch (Throwable ignored) {
        }
    }

    public static void enableFingerTouch(Context context) {
        if (context == null) {
            return;
        }
        try {
            EpdController.appResetCTPDisableRegion(context);
        } catch (Throwable ignored) {
        }
    }
}
