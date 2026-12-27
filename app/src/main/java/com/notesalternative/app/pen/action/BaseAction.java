package com.notesalternative.app.pen.action;

import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.PenManager;
import com.onyx.android.sdk.rx.RxBaseAction;

public abstract class BaseAction<T> extends RxBaseAction<T> {

    protected PenBundle getDataBundle() {
        return PenBundle.getInstance();
    }

    protected PenManager getPenManager() {
        return getDataBundle().getPenManager();
    }

}
