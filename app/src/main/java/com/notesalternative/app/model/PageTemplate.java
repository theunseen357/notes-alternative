package com.notesalternative.app.model;

import androidx.annotation.NonNull;

public enum PageTemplate {
    BLANK("blank", "Blank"),
    LINED("lined", "Ruled"),
    WIDE_LINED("wide_lined", "Wide Ruled"),
    GRID("grid", "Grid"),
    MEDIUM_GRID("medium_grid", "Medium Grid"),
    SMALL_GRID("small_grid", "Small Grid"),
    DOTTED("dotted", "Dot Grid"),
    CORNELL("cornell", "Cornell");

    private final String id;
    private final String label;

    PageTemplate(String id, String label) {
        this.id = id;
        this.label = label;
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    @NonNull
    public static PageTemplate fromId(String id) {
        if (id != null) {
            for (PageTemplate template : values()) {
                if (template.id.equals(id)) {
                    return template;
                }
            }
        }
        return BLANK;
    }
}
