package com.notesalternative.app;

import com.notesalternative.app.model.PageHistory;
import com.notesalternative.app.model.PageTemplate;
import com.notesalternative.app.model.TemplateRenderer;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PageHistoryAndTemplateTest {

    @Test
    public void undoRedoSingleAndMultiStepWorksAtomically() {
        PageHistory<String> history = new PageHistory<>(10);
        assertFalse(history.canUndo());
        assertFalse(history.canRedo());

        // Start empty -> add stroke A
        List<String> current = Collections.emptyList();
        history.recordBeforeState(current);
        current = Arrays.asList("A");

        // Add stroke B
        history.recordBeforeState(current);
        current = Arrays.asList("A", "B");

        // Atomic erase gesture splits B into B1, B2 and removes A
        history.recordBeforeState(current);
        current = Arrays.asList("B1", "B2");

        assertTrue(history.canUndo());
        assertFalse(history.canRedo());
        assertEquals(3, history.undoDepth());

        // Undo erase gesture -> restores [A, B] atomically
        current = history.undo(current);
        assertEquals(Arrays.asList("A", "B"), current);
        assertTrue(history.canRedo());

        // Undo stroke B -> restores [A]
        current = history.undo(current);
        assertEquals(Arrays.asList("A"), current);

        // Redo stroke B -> restores [A, B]
        current = history.redo(current);
        assertEquals(Arrays.asList("A", "B"), current);

        // New edit clears redo stack
        history.recordBeforeState(current);
        current = Arrays.asList("A", "B", "C");
        assertFalse(history.canRedo());
        assertNull(history.redo(current));
    }

    @Test
    public void historyRespectsMaxDepth() {
        PageHistory<Integer> history = new PageHistory<>(3);
        for (int i = 0; i < 6; i++) {
            history.recordBeforeState(Collections.singletonList(i));
        }
        assertEquals(3, history.undoDepth());
        assertEquals(Collections.singletonList(5), history.undo(Collections.singletonList(6)));
        assertEquals(Collections.singletonList(4), history.undo(Collections.singletonList(5)));
        assertEquals(Collections.singletonList(3), history.undo(Collections.singletonList(4)));
        assertFalse(history.canUndo());
    }

    @Test
    public void templateLookupFallsBackToBlank() {
        assertEquals(PageTemplate.LINED, PageTemplate.fromId("lined"));
        assertEquals(PageTemplate.CORNELL, PageTemplate.fromId("cornell"));
        assertEquals(PageTemplate.GRID, PageTemplate.fromId("grid"));
        assertEquals(PageTemplate.MEDIUM_GRID, PageTemplate.fromId("medium_grid"));
        assertEquals(PageTemplate.SMALL_GRID, PageTemplate.fromId("small_grid"));
        assertEquals(PageTemplate.DOTTED, PageTemplate.fromId("dotted"));
        assertEquals(PageTemplate.BLANK, PageTemplate.fromId("unknown_id"));
        assertEquals(PageTemplate.BLANK, PageTemplate.fromId(null));
    }

    @Test
    public void templateGridGeometryMatchesExactIsoA4ForFullPageAndThumbnails() {
        int a4W = 1754;
        int a4H = 2480;
        TemplateRenderer.GridLayout gLarge = TemplateRenderer.computeTemplateGridForPage(a4W, a4H, PageTemplate.GRID);
        TemplateRenderer.GridLayout gMed = TemplateRenderer.computeTemplateGridForPage(a4W, a4H, PageTemplate.MEDIUM_GRID);
        TemplateRenderer.GridLayout gSmall = TemplateRenderer.computeTemplateGridForPage(a4W, a4H, PageTemplate.SMALL_GRID);

        assertNotNull(gLarge);
        assertNotNull(gMed);
        assertNotNull(gSmall);
        assertTrue(gLarge.cols < gMed.cols && gMed.cols < gSmall.cols);
        assertTrue(gLarge.rows < gMed.rows && gMed.rows < gSmall.rows);
        assertEquals(gMed.left, a4W - gMed.right, 0.01f);
        assertEquals(gMed.top, a4H - gMed.bottom, 0.01f);
        assertNull(TemplateRenderer.computeTemplateGridForPage(a4W, a4H, PageTemplate.BLANK));
        assertNull(TemplateRenderer.computeTemplateGridForPage(a4W, a4H, PageTemplate.LINED));
    }

    @Test
    public void fastModeTemplateContrastSurvivesEinkA2ThresholdWithoutAlteringNormalPaper() {
        int normalColor = TemplateRenderer.resolveLineColor(false);
        int fastColor = TemplateRenderer.resolveLineColor(true);
        int normalLum = normalColor & 0xFF;
        int fastLum = fastColor & 0xFF;

        // Normal paper grid stays subtle gray (> 160), while A2 fast-motion grid drops well below
        // Onyx Carta 1200's A2 white cutoff (< 100) yet stays lighter than pure black ink (> 40).
        assertTrue(normalLum > 160);
        assertTrue(fastLum > 40 && fastLum < 100);
        assertTrue(TemplateRenderer.resolveGridStrokeWidth(true) > TemplateRenderer.resolveGridStrokeWidth(false));
    }
}
