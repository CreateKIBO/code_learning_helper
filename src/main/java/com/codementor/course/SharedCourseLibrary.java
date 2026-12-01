package com.codementor.course;

import com.codementor.course.CourseLibrary.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.*;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Local to one IDE installation. All catalogue mutations and notifications run on the EDT. */
@Service(Service.Level.APP)
@State(name = "CodeMentorSharedCourses", storages = @Storage(value = "codementor-courses.xml", roamingType = RoamingType.DISABLED))
public final class SharedCourseLibrary implements PersistentStateComponent<SharedCourseLibrary.Data> {
    public static class Data extends LibraryState {
        public Set<String> migratedProjects = new HashSet<>();
        public List<PositionChoice> positions = new ArrayList<>();
    }

    public static class PositionChoice {
        public String courseId = "";
        public String lessonId = "";
        public String source = "";
        public int seconds;
        public boolean resume;
    }

    private Data state = new Data();
    private final List<Runnable> listeners = new ArrayList<>();
    public static SharedCourseLibrary getInstance() {
        return ApplicationManager.getApplication().getService(SharedCourseLibrary.class);
    }
    @Override public @NotNull Data getState() { return state; }
    @Override public void loadState(@NotNull Data data) { state = data; }

    public void addListener(Runnable listener) { listeners.add(listener); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }
    public void changed() { List.copyOf(listeners).forEach(Runnable::run); }

    public Course addOrRefresh(Course course) {
        return CourseLibrary.addOrRefresh(state, course);
    }

    public void migrate(Project project) {
        var legacy = project.getService(CourseLibrary.class).getState();
        if (migrate(project.getLocationHash(), project.getName(), legacy)) changed();
    }

    public boolean migrate(String projectId, String projectName, LibraryState legacy) {
        if (state.migratedProjects.contains(projectId)) return false;
        String source = projectName + " (" + projectId + ")";
        for (Course old : legacy.courses) {
            Course course = state.courses.stream().filter(c -> c.id.equals(old.id)).findFirst().orElse(null);
            if (course == null) {
                course = new Course();
                course.id = old.id;
                course.title = old.title;
                state.courses.add(course);
            }
            Map<String, Lesson> lessons = new LinkedHashMap<>();
            for (Lesson l : course.lessons) lessons.put(l.id(), l);
            for (Lesson previous : old.lessons) {
                Lesson shared = lessons.get(previous.id());
                if (shared == null) {
                    shared = new Lesson(previous.video, previous.cid, previous.part, previous.title);
                    course.lessons.add(shared);
                    lessons.put(shared.id(), shared);
                }
                if (shared.cid == 0) shared.cid = previous.cid;
                shared.watched |= previous.watched;
                if (shared.subtitles.isBlank()) shared.subtitles = previous.subtitles;
                if (shared.notes.isBlank()) {
                    shared.notes = previous.notes;
                    shared.notesSource = source;
                } else if (!previous.notes.isBlank() && !shared.notes.equals(previous.notes)
                        && !shared.otherNotes.containsValue(previous.notes)) {
                    shared.otherNotes.put(source, previous.notes);
                }
                boolean resume = previous.id().equals(old.activeLesson);
                boolean differentLesson = resume && !course.activeLesson.isEmpty()
                        && !course.activeLesson.equals(previous.id());
                boolean differentTime = shared.seconds > 0 && previous.seconds > 0 && shared.seconds != previous.seconds;
                if (differentLesson || differentTime) {
                    PositionChoice choice = new PositionChoice();
                    choice.courseId = course.id;
                    choice.lessonId = previous.id();
                    choice.seconds = previous.seconds;
                    choice.source = source;
                    choice.resume = resume;
                    state.positions.add(choice);
                }
                if (shared.seconds == 0) shared.seconds = previous.seconds;
            }
            if (course.activeLesson.isEmpty()) course.activeLesson = old.activeLesson;
        }
        if (state.activeCourse.isEmpty()) state.activeCourse = legacy.activeCourse;
        state.migratedProjects.add(projectId);
        return !legacy.courses.isEmpty();
    }
}
