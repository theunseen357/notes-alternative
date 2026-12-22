package com.inkcraft.onyx.pen.action;

import com.inkcraft.onyx.pen.PenBundle;
import com.inkcraft.onyx.pen.PenManager;
import com.inkcraft.onyx.pen.event.PopupWindowChangeEvent;
import com.onyx.android.sdk.rx.RxBaseAction;
import com.onyx.android.sdk.utils.EventBusUtils;

import io.reactivex.Observable;

public class PopupChangeAction extends RxBaseAction<PopupChangeAction> {
    private final boolean show;

    public PopupChangeAction(boolean show) {
        this.show = show;
    }

    @Override
    protected Observable<PopupChangeAction> create() {
        return Observable.just(this)
                .observeOn(trampolineMainThread())
                .map(o -> {
                    EventBusUtils.safelyPostEvent(
                            getPenManager().getEventBus(),
                            new PopupWindowChangeEvent(show));
                    return this;
                });
    }

    public PenBundle getDataBundle() {
        return PenBundle.getInstance();
    }

    public PenManager getPenManager() {
        return getDataBundle().getPenManager();
    }

}
