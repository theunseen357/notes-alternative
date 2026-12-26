package com.inkcraft.onyx;

import android.app.Application;
import android.content.Context;
import android.os.Build;

import com.inkcraft.onyx.data.AppUiPrefs;
import com.inkcraft.onyx.data.CustomTemplateStore;
import com.inkcraft.onyx.data.NotebookThumbnailCache;
import com.inkcraft.onyx.data.PdfPageRenderer;
import com.inkcraft.onyx.pen.data.StrokeColor;
import com.inkcraft.onyx.ui.FullscreenHelper;
import com.onyx.android.sdk.rx.RxBaseAction;
import com.onyx.android.sdk.utils.ResManager;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

/**
 * Initializes HiddenApiBypass early in attachBaseContext (required for targetSdk 31+ with Onyx SDK),
 * initializes Onyx ResManager/RxBaseAction, registers the app-wide bottom-gesture guard, and
 * releases cached bitmaps when backgrounded to minimize RAM & battery footprint on E-Ink tablets.
 */
public class InkCraftApplication extends Application {

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        checkHiddenApiBypass();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        checkHiddenApiBypass();
        ResManager.init(this);
        RxBaseAction.init(this);
        try {
            PDFBoxResourceLoader.init(getApplicationContext());
        } catch (Throwable ignored) {
        }
        StrokeColor.setHighlighterDarknessLevel(AppUiPrefs.INSTANCE.getHighlighterDarknessLevel(this));
        FullscreenHelper.registerAppLifecycleGuard(this);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            NotebookThumbnailCache.INSTANCE.clearMemoryCache();
            PdfPageRenderer.INSTANCE.clearMemoryCache();
            CustomTemplateStore.INSTANCE.clearMemoryCache();
        }
    }

    private void checkHiddenApiBypass() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.addHiddenApiExemptions("");
            } catch (Throwable ignored) {
            }
        }
    }
}
