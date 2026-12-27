package com.notesalternative.app.model;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Atomic, bounded snapshot Undo/Redo stack for shapes on a page.
 * Generic so it is 100% unit-testable on the JVM without Android dependencies.
 */
public final class PageHistory<T> {
    private static final int DEFAULT_MAX_DEPTH = 60;

    /**
     * Immutable point-in-time snapshot of Undo and Redo stacks (oldest -> newest / top-of-stack last).
     */
    public static final class Snapshot<T> {
        public final List<List<T>> undoStates;
        public final List<List<T>> redoStates;

        public Snapshot(List<List<T>> undoStates, List<List<T>> redoStates) {
            this.undoStates = undoStates != null ? undoStates : new ArrayList<>();
            this.redoStates = redoStates != null ? redoStates : new ArrayList<>();
        }

        public boolean isEmpty() {
            return undoStates.isEmpty() && redoStates.isEmpty();
        }
    }

    private final int maxDepth;
    private final Deque<List<T>> undoStack = new ArrayDeque<>();
    private final Deque<List<T>> redoStack = new ArrayDeque<>();

    public PageHistory() {
        this(DEFAULT_MAX_DEPTH);
    }

    public PageHistory(int maxDepth) {
        this.maxDepth = Math.max(1, maxDepth);
    }

    public synchronized void clear() {
        undoStack.clear();
        redoStack.clear();
    }

    /**
     * Record the state right BEFORE an atomic mutation (stroke add, erase gesture, clear page).
     */
    public synchronized void recordBeforeState(List<T> previousState) {
        undoStack.addLast(new ArrayList<>(previousState));
        while (undoStack.size() > maxDepth) {
            undoStack.removeFirst();
        }
        redoStack.clear();
    }

    public synchronized boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redoStack.isEmpty();
    }

    public synchronized int undoDepth() {
        return undoStack.size();
    }

    public synchronized int redoDepth() {
        return redoStack.size();
    }

    /**
     * Pops the previous state from undoStack, pushes currentState onto redoStack,
     * and returns the state to restore (or null if nothing to undo).
     */
    public synchronized List<T> undo(List<T> currentState) {
        if (undoStack.isEmpty()) {
            return null;
        }
        redoStack.addLast(new ArrayList<>(currentState));
        return new ArrayList<>(undoStack.removeLast());
    }

    /**
     * Pops the next state from redoStack, pushes currentState onto undoStack,
     * and returns the state to restore (or null if nothing to redo).
     */
    public synchronized List<T> redo(List<T> currentState) {
        if (redoStack.isEmpty()) {
            return null;
        }
        undoStack.addLast(new ArrayList<>(currentState));
        return new ArrayList<>(redoStack.removeLast());
    }

    public synchronized Snapshot<T> exportSnapshot() {
        List<List<T>> undoCopy = new ArrayList<>(undoStack.size());
        for (List<T> st : undoStack) {
            undoCopy.add(new ArrayList<>(st));
        }
        List<List<T>> redoCopy = new ArrayList<>(redoStack.size());
        for (List<T> st : redoStack) {
            redoCopy.add(new ArrayList<>(st));
        }
        return new Snapshot<>(undoCopy, redoCopy);
    }

    public synchronized void restoreSnapshot(Snapshot<T> snapshot) {
        undoStack.clear();
        redoStack.clear();
        if (snapshot == null) {
            return;
        }
        if (snapshot.undoStates != null) {
            int start = Math.max(0, snapshot.undoStates.size() - maxDepth);
            for (int i = start; i < snapshot.undoStates.size(); i++) {
                List<T> st = snapshot.undoStates.get(i);
                if (st != null) {
                    undoStack.addLast(new ArrayList<>(st));
                }
            }
        }
        if (snapshot.redoStates != null) {
            int start = Math.max(0, snapshot.redoStates.size() - maxDepth);
            for (int i = start; i < snapshot.redoStates.size(); i++) {
                List<T> st = snapshot.redoStates.get(i);
                if (st != null) {
                    redoStack.addLast(new ArrayList<>(st));
                }
            }
        }
    }
}
