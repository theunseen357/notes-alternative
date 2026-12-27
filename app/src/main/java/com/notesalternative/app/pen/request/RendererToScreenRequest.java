package com.notesalternative.app.pen.request;

import androidx.annotation.NonNull;

import com.notesalternative.app.pen.PenManager;

public class RendererToScreenRequest extends BaseRequest {

    public RendererToScreenRequest(@NonNull PenManager noteManager) {
        super(noteManager);
    }

    @Override
    public void execute(PenManager penManager) throws Exception {
    }

}
