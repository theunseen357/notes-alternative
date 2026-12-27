package com.notesalternative.app.pen.event;

public class ActivityFocusChangedEvent {
    public boolean hasFocus;

    public ActivityFocusChangedEvent(boolean hasFocus) {
        this.hasFocus = hasFocus;
    }
}