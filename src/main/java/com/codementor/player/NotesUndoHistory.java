package com.codementor.player;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Undo/redo for one lesson's notes. Consecutive typing within a word is merged into one step.
 * The caller applies the returned edit with {@code replaceTextRange(start, length, text)}.
 */
final class NotesUndoHistory {
    static final int LIMIT = 300;
    static final long MERGE_WINDOW_MS = 1_000;

    /** {@code removed} was replaced by {@code inserted} at {@code start}. */
    record Edit(int start, String removed, String inserted, long at) {}

    /** Replace {@code length} characters at {@code start} with {@code text}, then put the caret at {@code caret}. */
    record Change(int start, int length, String text, int caret) {}

    private final Deque<Edit> undo = new ArrayDeque<>();
    private final Deque<Edit> redo = new ArrayDeque<>();

    void record(int start, String removed, String inserted, long now) {
        if (removed.isEmpty() && inserted.isEmpty()) return;
        redo.clear();
        Edit last = undo.peek();
        if (last != null && removed.isEmpty() && last.removed().isEmpty() && mergeable(inserted)
                && mergeable(last.inserted()) && start == last.start() + last.inserted().length()
                && now - last.at() <= MERGE_WINDOW_MS) {
            undo.pop();
            undo.push(new Edit(last.start(), "", last.inserted() + inserted, now));
            return;
        }
        undo.push(new Edit(start, removed, inserted, now));
        while (undo.size() > LIMIT) undo.removeLast();
    }

    private static boolean mergeable(String text) {
        if (text.isEmpty() || text.length() > 8) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') return false;
        }
        return true;
    }

    Change undo() {
        Edit edit = undo.poll();
        if (edit == null) return null;
        redo.push(edit);
        return new Change(edit.start(), edit.inserted().length(), edit.removed(), edit.start() + edit.removed().length());
    }

    Change redo() {
        Edit edit = redo.poll();
        if (edit == null) return null;
        undo.push(edit);
        return new Change(edit.start(), edit.removed().length(), edit.inserted(), edit.start() + edit.inserted().length());
    }

    boolean canUndo() { return !undo.isEmpty(); }

    boolean canRedo() { return !redo.isEmpty(); }

    void clear() {
        undo.clear();
        redo.clear();
    }
}
