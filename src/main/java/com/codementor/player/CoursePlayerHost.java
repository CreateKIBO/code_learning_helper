package com.codementor.player;

import com.codementor.course.LessonContent;

import java.net.URI;

/**
 * One way of showing the course video. Methods are called on the EDT and must not block: a host posts
 * work to its own UI thread and reports back through {@link Callbacks}, again on the EDT.
 */
interface CoursePlayerHost {
    enum Command { TOGGLE_PLAY, PAUSE, SEEK_BACK, SEEK_FORWARD }

    /** Theme colours from the IDE as 0xRRGGBB. */
    record Theme(int background, int foreground, int editorBackground, int editorForeground, int link, int muted) {}

    record OpenRequest(long generation, String courseId, String lessonId, String courseTitle, String lessonTitle,
                       String video, int part, long cid, int seconds, URI watchUrl, URI embedUrl,
                       boolean hasPrevious, boolean hasNext, boolean seekInPlace,
                       PlayerPreferences.Snapshot preferences, Theme theme, boolean local) {
        OpenRequest(long generation, String courseId, String lessonId, String courseTitle, String lessonTitle,
                    String video, int part, long cid, int seconds, URI watchUrl, URI embedUrl,
                    boolean hasPrevious, boolean hasNext, boolean seekInPlace,
                    PlayerPreferences.Snapshot preferences, Theme theme) {
            this(generation, courseId, lessonId, courseTitle, lessonTitle, video, part, cid, seconds, watchUrl, embedUrl,
                    hasPrevious, hasNext, seekInPlace, preferences, theme, false);
        }
    }

    interface Callbacks {
        void sample(long generation, String kind, double seconds, String video, int part);

        /** A sample that also carries the media length in seconds ({@code -1} when the page does not know it). */
        default void sample(long generation, String kind, double seconds, double duration, String video, int part) {
            sample(generation, kind, seconds, video, part);
        }

        void cleanState(long generation, String state);

        /** The local player page could not play its file: {@code missing}, {@code unreadable} or {@code unsupported}. */
        void mediaProblem(long generation, String kind);

        void navigate(int delta);

        void openInBrowser();

        default void openLocalFolder() {}

        void preferencesChanged(PlayerPreferences.Snapshot preferences);

        /** The host's window is gone. Ignored when {@code source} is no longer the active host. */
        void closed(CoursePlayerHost source);

        void failed(CoursePlayerHost source, Throwable error);

        /**
         * Accepts notes text into the shared library. Unlike the other callbacks this may be called on any
         * thread: the notes pane calls it directly from the SWT thread so text typed just before the IDE
         * exits is saved without waiting for an EDT that is already busy shutting down.
         */
        void notesEdited(String courseId, String lessonId, String text, long editRevision);

        void notesFlushed(long token);

        void requestTimestamp(String courseId, String lessonId);

        void requestSelectedCode(String courseId, String lessonId);

        void openNotesInIde(String courseId, String lessonId, String lessonTitle, String text);

        void seekNotesTimestamp(String courseId, String lessonId, int seconds);

        void pauseForNotes();

        void adoptVersion(String courseId, String lessonId, LessonContent.AlternateView version);

        void dismissVersion(String courseId, String lessonId, LessonContent.AlternateView version);
    }

    String name();

    boolean supportsMediaControl();

    boolean supportsNotes();

    void open(OpenRequest request);

    void command(Command command);

    void seekTo(int seconds);

    void toggleVisible();

    void toggleNotes();

    void ideActivation(boolean active);

    /** Material for the notes pane; ignored unless it matches the lesson being shown. */
    void showLessonContent(LessonContent.Snapshot snapshot);

    void notesSaved(String courseId, String lessonId, long editRevision, String failure);

    void insertIntoNotes(String courseId, String lessonId, String text);

    void notesMessage(String courseId, String lessonId, String message);

    /** Sends any unsaved notes text through {@link Callbacks#notesEdited}, then {@link Callbacks#notesFlushed}. */
    void flushNotes(long token);

    /** Flushes notes and releases native resources. {@link Callbacks#closed} follows. */
    void close();
}
