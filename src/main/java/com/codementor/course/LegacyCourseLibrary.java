package com.codementor.course;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Read side of the 1.4–1.5 project-local course records ({@code CodeMentorCourses} in workspace.xml).
 *
 * <p>Nothing new is written here. The state is kept intact until the shared library has durably
 * accepted it, then cleared by {@link MigrateCourseLibraryActivity}.
 */
@Service(Service.Level.PROJECT)
@State(name = "CodeMentorCourses", reloadable = false,
        storages = @Storage(value = StoragePathMacros.WORKSPACE_FILE, roamingType = RoamingType.DISABLED))
public final class LegacyCourseLibrary implements PersistentStateComponent<LegacyCourseLibrary.LibraryState> {
    private LibraryState state = new LibraryState();

    @Override
    public synchronized @NotNull LibraryState getState() {
        return state;
    }

    @Override
    public synchronized void loadState(@NotNull LibraryState state) {
        this.state = state;
    }

    public synchronized boolean isEmpty() {
        return state.courses == null || state.courses.isEmpty();
    }

    /** Deep, immutable copy for the background migration. */
    public synchronized Snapshot snapshot() {
        return snapshot(state);
    }

    public synchronized void clear() {
        state = new LibraryState();
    }

    static Snapshot snapshot(LibraryState state) {
        List<SnapshotCourse> courses = new ArrayList<>();
        if (state.courses != null) {
            for (Course course : state.courses) {
                if (course == null || course.id == null || course.id.isBlank()) continue;
                List<SnapshotLesson> lessons = new ArrayList<>();
                for (Lesson lesson : course.lessons == null ? List.<Lesson>of() : course.lessons) {
                    if (lesson == null || lesson.video == null) continue;
                    List<SnapshotExchange> turns = new ArrayList<>();
                    for (Exchange exchange : lesson.conversation == null ? List.<Exchange>of() : lesson.conversation) {
                        if (exchange != null) turns.add(new SnapshotExchange(text(exchange.question), text(exchange.answer)));
                    }
                    lessons.add(new SnapshotLesson(lesson.video, lesson.cid, Math.max(1, lesson.part), text(lesson.title),
                            Math.max(0, lesson.seconds), lesson.watched, text(lesson.subtitles), text(lesson.notes),
                            List.copyOf(turns), new SnapshotExercise(text(lesson.practicePath), text(lesson.practiceTarget),
                            text(lesson.practiceName), text(lesson.assessment), text(lesson.assessmentFingerprint),
                            text(lesson.selfTest), text(lesson.selfTestResult))));
                }
                courses.add(new SnapshotCourse(course.id, text(course.title), text(course.activeLesson), List.copyOf(lessons)));
            }
        }
        return new Snapshot(text(state.activeCourse), List.copyOf(courses));
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    public record Snapshot(String activeCourse, List<SnapshotCourse> courses) {}

    public record SnapshotCourse(String id, String title, String activeLesson, List<SnapshotLesson> lessons) {}

    public record SnapshotLesson(String video, long cid, int part, String title, int seconds, boolean watched,
                                 String subtitles, String notes, List<SnapshotExchange> conversation,
                                 SnapshotExercise exercise) {
        public String id() { return CourseIds.lessonId(video, part); }
    }

    public record SnapshotExchange(String question, String answer) {}

    public record SnapshotExercise(String practicePath, String practiceTarget, String practiceName, String assessment,
                                   String assessmentFingerprint, String selfTest, String selfTestResult) {
        public boolean isEmpty() {
            return practicePath.isBlank() && assessment.isBlank() && selfTest.isBlank() && selfTestResult.isBlank();
        }
    }

    // ---- 1.4–1.5 XML shape; field names must not change ----

    public static class LibraryState {
        public String activeCourse = "";
        public List<Course> courses = new ArrayList<>();
    }

    public static class Course {
        public String id = "";
        public String title = "";
        public String activeLesson = "";
        public List<Lesson> lessons = new ArrayList<>();
    }

    public static class Lesson {
        public String video = "";
        public long cid;
        public int part = 1;
        public String title = "";
        public int seconds;
        public boolean watched;
        public String subtitles = "";
        public String notes = "";
        public String practicePath = "";
        public String practiceTarget = "";
        public String practiceName = "";
        public String assessment = "";
        public String assessmentFingerprint = "";
        public String selfTest = "";
        public String selfTestResult = "";
        public List<Exchange> conversation = new ArrayList<>();

        public Lesson() {}

        public Lesson(String video, long cid, int part, String title) {
            this.video = video;
            this.cid = cid;
            this.part = part;
            this.title = title;
        }

        public String id() { return CourseIds.lessonId(video, part); }
    }

    public static class Exchange {
        public String question = "";
        public String answer = "";

        public Exchange() {}

        public Exchange(String question, String answer) {
            this.question = question;
            this.answer = answer;
        }
    }
}
