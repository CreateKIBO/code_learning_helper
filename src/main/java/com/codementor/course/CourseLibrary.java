package com.codementor.course;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Project-local course catalogue and progress, edited on the EDT. */
@Service(Service.Level.PROJECT)
@State(name = "CodeMentorCourses", reloadable = false,
        storages = @Storage(value = StoragePathMacros.WORKSPACE_FILE, roamingType = RoamingType.DISABLED))
public final class CourseLibrary implements PersistentStateComponent<CourseLibrary.LibraryState> {
    private LibraryState state = new LibraryState();

    @Override
    public @NotNull LibraryState getState() {
        return state;
    }

    @Override
    public void loadState(@NotNull LibraryState state) {
        this.state = state;
    }

    public Course addOrRefresh(Course imported) {
        return addOrRefresh(state, imported);
    }

    static Course addOrRefresh(LibraryState state, Course imported) {
        for (int i = 0; i < state.courses.size(); i++) {
            Course existing = state.courses.get(i);
            if (!existing.id.equals(imported.id)) continue;
            Map<String, Lesson> byId = new LinkedHashMap<>();
            for (Lesson lesson : existing.lessons) byId.put(lesson.id(), lesson);
            List<Lesson> merged = new ArrayList<>();
            for (Lesson lesson : imported.lessons) {
                Lesson previous = byId.remove(lesson.id());
                if (previous == null) {
                    merged.add(lesson);
                } else {
                    previous.title = lesson.title;
                    if (lesson.cid > 0) previous.cid = lesson.cid;
                    merged.add(previous);
                }
            }
            // A removed or unavailable video can still have useful local learning records.
            merged.addAll(byId.values());
            imported.lessons = merged;
            imported.activeLesson = existing.activeLesson;
            if (existing.customTitle) {
                imported.title = existing.title;
                imported.customTitle = true;
            }
            state.courses.set(i, imported);
            return imported;
        }
        state.courses.add(imported);
        return imported;
    }

    /** Practice and conversation live in the originating workspace. */
    public Lesson projectRecord(String courseId, Lesson shared) {
        Course course = state.courses.stream().filter(c -> c.id.equals(courseId)).findFirst().orElse(null);
        if (course == null) {
            course = new Course();
            course.id = courseId;
            state.courses.add(course);
        }
        for (Lesson item : course.lessons) if (item.id().equals(shared.id())) return item;
        Lesson item = new Lesson(shared.video, 0, shared.part, "");
        course.lessons.add(item);
        return item;
    }

    public static class LibraryState {
        public String activeCourse = "";
        public List<Course> courses = new ArrayList<>();
    }

    public static class Course {
        public String id = "";
        public String title = "";
        public String activeLesson = "";
        public boolean customTitle;
        public List<Lesson> lessons = new ArrayList<>();

        @Override
        public String toString() { return title; }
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
        public String notesSource = "";
        public Map<String, String> otherNotes = new LinkedHashMap<>();
        public long materialRevision;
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

        public String id() { return video + ":" + part; }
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

