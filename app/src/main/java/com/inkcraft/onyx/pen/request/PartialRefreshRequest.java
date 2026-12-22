package com.inkcraft.onyx.pen.request;

import android.graphics.RectF;

import com.inkcraft.onyx.pen.PenManager;
import com.inkcraft.onyx.pen.data.InteractiveMode;
import com.onyx.android.sdk.api.device.epd.EpdController;
import com.onyx.android.sdk.api.device.epd.UpdateMode;
import com.onyx.android.sdk.rx.RxRequest;

public class PartialRefreshRequest extends RxRequest {
    private final RectF refreshRect;
    private final PenManager penManager;

    public PartialRefreshRequest(PenManager penManager, RectF refreshRect) {
        this.penManager = penManager;
        this.refreshRect = refreshRect;
    }

    @Override
    public void execute() throws Exception {
        if (refreshRect != null) {
            penManager.refreshPartial(refreshRect);
        }
    }
}
