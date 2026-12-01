package com.codementor.course;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Large per-lesson material. Each part is stored in its own file:
 * {@code notes.md}, {@code subtitles.txt}, {@code conversation.json} and {@code versions.json}.
 */
public final class LessonContent {
    public enum Kind { NOTES, SUBTITLES }

    String notes = "";
    String subtitles = "";
    Versions versions = new Versions();
    List<Exchange> conversation = new ArrayList<>();
    enum Part { NOTES, SUBTITLES, CONVERSATION, VERSIONS }

    // Cleared only after all files for this revision reach disk.
    final EnumSet<Part> unsaved = EnumSet.noneOf(Part.class);
    long revision;

    /** {@code versions.json}: where the current notes came from and conflicting copies kept for the learner. */
    static final class Versions {
        public String notesOrigin = "";
        public List<Alternate> alternates = new ArrayList<>();

        void normalize() {
            if (notesOrigin == null) notesOrigin = "";
            if (alternates == null) alternates = new ArrayList<>();
            alternates.removeIf(item -> item == null || item.text == null || item.kind == null);
            alternates.forEach(item -> {
                if (item.origin == null) item.origin = "";
            });
        }
    }

    public static final class Alternate {
        public Kind kind = Kind.NOTES;
        public String origin = "";
        public String text = "";
        public long savedAt;

        public Alternate() {}

        Alternate(Kind kind, String origin, String text, long savedAt) {
            this.kind = kind;
            this.origin = origin;
            this.text = text;
            this.savedAt = savedAt;
        }
    }

    public static final class Exchange {
        public String id = "";
        public String question = "";
        public String answer = "";
        public String origin = "";
        public long at;

        public Exchange() {}

        public Exchange(String id, String question, String answer, String origin, long at) {
            this.id = id;
            this.question = question;
            this.answer = answer;
            this.origin = origin;
            this.at = at;
        }
    }

    static List<Exchange> normalizeConversation(List<Exchange> loaded) {
        List<Exchange> result = new ArrayList<>();
        if (loaded == null) return result;
        for (Exchange exchange : loaded) {
            if (exchange == null || exchange.id == null || exchange.question == null || exchange.answer == null) continue;
            if (exchange.origin == null) exchange.origin = "";
            result.add(exchange);
        }
        return result;
    }

    Snapshot snapshot(String courseId, String lessonId) {
        return new Snapshot(courseId, lessonId, notes, subtitles, versions.notesOrigin,
                versions.alternates.stream().map(item -> new AlternateView(item.kind, item.origin, item.text, item.savedAt)).toList(),
                conversation.stream().map(item -> new ExchangeView(item.id, item.question, item.answer, item.origin, item.at)).toList(),
                revision);
    }

    public record AlternateView(Kind kind, String origin, String text, long savedAt) {}

    public record ExchangeView(String id, String question, String answer, String origin, long at) {}

    /** Immutable copy of one lesson's shared material. */
    public record Snapshot(String courseId, String lessonId, String notes, String subtitles, String notesOrigin,
                           List<AlternateView> alternates, List<ExchangeView> conversation, long revision) {
        public boolean hasMaterial() {
            return !notes.isBlank() || !subtitles.isBlank();
        }

        public static Snapshot empty(String courseId, String lessonId) {
            return new Snapshot(courseId, lessonId, "", "", "", List.of(), List.of(), 0);
        }
    }
}
