package com.codementor.player;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Undo/redo for one lesson's notes. Consecutive typing within a word is merged into one step.
 * The caller applies the returned edit with {@code replaceTextRange(start, length, text)}.
 */
final class NotesUndoHistory {
    static final int LIMIT = 300;
    static final int MAX_TOTAL_CHARS = 512_000;
    static final long MERGE_WINDOW_MS = 1_000;

    /** {@code removed} was replaced by {@code inserted} at {@code start}. */
    record Edit(int start, String removed, String inserted, long at) {
        int chars() {
            return removed.length() + inserted.length();
        }
    }

    /** Replace {@code length} characters at {@code start} with {@code text}, then put the caret at {@code caret}. */
    record Change(int start, int length, String text, int caret) {}

    private final Deque<Edit> undo = new ArrayDeque<>();
    private final Deque<Edit> redo = new ArrayDeque<>();
    private int totalChars;

    void record(int start, String removed, String inserted, long now) {
        if (removed.isEmpty() && inserted.isEmpty()) return;
        if (!redo.isEmpty()) {
            for (Edit discarded : redo) totalChars -= discarded.chars();
            redo.clear();
        }
        Edit last = undo.peek();
        if (last != null && removed.isEmpty() && last.removed().isEmpty() && mergeable(inserted)
                && mergeable(last.inserted()) && start == last.start() + last.inserted().length()
                && now - last.at() <= MERGE_WINDOW_MS) {
            undo.pop();
            Edit merged = new Edit(last.start(), "", last.inserted() + inserted, now);
            undo.push(merged);
            totalChars += inserted.length();
            trimOldest();
            return;
        }
        Edit edit = new Edit(start, removed, inserted, now);
        undo.push(edit);
        totalChars += edit.chars();
        trimOldest();
    }

    private void trimOldest() {
        while (undo.size() > LIMIT || (undo.size() > 1 && totalChars > MAX_TOTAL_CHARS)) {
            Edit evicted = undo.removeLast();
            totalChars -= evicted.chars();
        }
    }

    int totalChars() { return totalChars; }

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
        totalChars = 0;
    }
}
