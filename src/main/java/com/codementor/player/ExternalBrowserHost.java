package com.codementor.player;

import com.codementor.course.LessonContent;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;

/** Last resort: open the lesson in the system browser. Progress is then saved with manual timestamp entry. */
final class ExternalBrowserHost implements CoursePlayerHost {
    private final Callbacks callbacks;

    ExternalBrowserHost(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    @Override public String name() { return "系统浏览器"; }

    @Override public boolean supportsMediaControl() { return false; }

    @Override public boolean supportsNotes() { return false; }

    @Override
    public void open(OpenRequest request) {
        if (request.local()) {
            callbacks.openInBrowser();
        } else if (request.seconds() >= 0) {
            BrowserUtil.browse(request.watchUrl());
        }
        // Nothing stays open inside the IDE.
        ApplicationManager.getApplication().invokeLater(() -> callbacks.closed(this), ModalityState.any());
    }

    @Override public void command(Command command) {}

    @Override public void seekTo(int seconds) {}

    @Override public void toggleVisible() {}

    @Override public void toggleNotes() {}

    @Override public void ideActivation(boolean active) {}

    @Override public void showLessonContent(LessonContent.Snapshot snapshot) {}

    @Override public void notesSaved(String courseId, String lessonId, long editRevision, String failure) {}

    @Override public void insertIntoNotes(String courseId, String lessonId, String text) {}

    @Override public void notesMessage(String courseId, String lessonId, String message) {}

    @Override public void flushNotes(long token) { callbacks.notesFlushed(token); }

    @Override public void close() {}
}
