package com.notesalternative.app.pen.request;

import java.util.ArrayList;
import java.util.List;
import android.graphics.Rect;

import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.PenManager;
import com.onyx.android.sdk.rx.RxRequest;
import com.onyx.android.sdk.utils.ThreadUtils;

public class ResumeRawDrawingRequest extends RxRequest {

    private final PenManager penManager;
    private volatile boolean resumeRawDrawingRender;
    private volatile boolean resumeRawInputReader;
    private volatile int delayResumePenTimeMs;

    public ResumeRawDrawingRequest(PenManager penManager) {
        this.penManager = penManager;
    }

    public ResumeRawDrawingRequest setResumeRawDrawingRender(boolean resumeRawDrawingRender) {
        this.resumeRawDrawingRender = resumeRawDrawingRender;
        return this;
    }

    public ResumeRawDrawingRequest setResumeRawInputReader(boolean resumeRawInputReader) {
        this.resumeRawInputReader = resumeRawInputReader;
        return this;
    }

    public ResumeRawDrawingRequest setDelayResumePenTimeMs(int delayResumePenTimeMs) {
        this.delayResumePenTimeMs = delayResumePenTimeMs;
        return this;
    }

    @Override
    public void execute() throws Exception {
        if (penManager.getTouchHelper() == null) {
            return;
        }
        if (!resumeRawDrawingRender && !resumeRawInputReader) {
            penManager.setRawDrawingRenderEnabled(false);
            return;
        }
        ThreadUtils.mySleep(delayResumePenTimeMs);
        penManager.syncCurrentLimitAndExcludeRects();
        penManager.applyErasePenParams();
        penManager.setPenUpRefreshEnabled(getPenBundle().isEnablePenUpRefresh());
        penManager.setPenUpRefreshTimeMs(getPenBundle().getPenUpRefreshTimeMs());
        if (resumeRawInputReader) {
            penManager.setRawInputReaderEnable(true);
        }
        if (resumeRawDrawingRender) {
            penManager.setRawDrawingRenderEnabled(true);
        } else {
            penManager.setRawDrawingRenderEnabled(false);
        }
    }

    private PenBundle getPenBundle() {
        return PenBundle.getInstance();
    }

}
