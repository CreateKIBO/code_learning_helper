package com.codementor.course;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Project-local course state: the last selected course and exercise records keyed by (course, lesson).
 * Practice bindings point into this project's files, so they are never shared with other projects.
 */
@Service(Service.Level.PROJECT)
@State(name = "CodeMentorCourseExercises",
        storages = @Storage(value = StoragePathMacros.WORKSPACE_FILE, roamingType = RoamingType.DISABLED))
public final class ProjectCourseState implements PersistentStateComponent<ProjectCourseState.Data> {
    private Data state = new Data();

    public static ProjectCourseState getInstance(Project project) {
        return project.getService(ProjectCourseState.class);
    }

    @Override
    public synchronized @NotNull Data getState() {
        return state;
    }

    @Override
    public synchronized void loadState(@NotNull Data loaded) {
        if (loaded.exercises == null) loaded.exercises = new ArrayList<>();
        if (loaded.activeCourseId == null) loaded.activeCourseId = "";
        loaded.exercises.removeIf(item -> item == null || item.courseId == null || item.lessonId == null);
        state = loaded;
    }

    public synchronized String activeCourseId() {
        return state.activeCourseId;
    }

    public synchronized void setActiveCourseId(String courseId) {
        state.activeCourseId = courseId == null ? "" : courseId;
    }

    public synchronized ExerciseView exercise(String courseId, String lessonId) {
        Exercise item = find(courseId, lessonId);
        return item == null ? ExerciseView.empty(courseId, lessonId) : item.view();
    }

    public synchronized long assessedCount(String courseId) {
        return state.exercises.stream().filter(item -> item.courseId.equals(courseId) && !item.assessment.isBlank()).count();
    }

    /** Binds a method. A different target clears the report that was based on the old one. */
    public synchronized void bind(String courseId, String lessonId, String path, String target, String name, long now) {
        Exercise item = findOrCreate(courseId, lessonId);
        if (!item.practicePath.equals(path) || !item.practiceTarget.equals(target)) clearReport(item);
        item.practicePath = path;
        item.practiceTarget = target;
        item.practiceName = name;
        item.updatedAt = now;
    }

    public synchronized void storeAssessment(String courseId, String lessonId, String assessment, String fingerprint,
                                             String materialHash, String selfTest, long now) {
        Exercise item = findOrCreate(courseId, lessonId);
        item.assessment = assessment;
        item.assessmentFingerprint = fingerprint;
        item.materialHash = materialHash;
        item.selfTest = selfTest;
        item.selfTestResult = "";
        item.updatedAt = now;
    }

    public synchronized void storeSelfTestResult(String courseId, String lessonId, String result, long now) {
        Exercise item = find(courseId, lessonId);
        if (item == null) return;
        item.selfTestResult = result;
        item.updatedAt = now;
    }

    /**
     * Drops a report whose shared course material changed since it was produced, also when the change
     * was made from another project while this one was closed.
     */
    public synchronized boolean invalidateIfMaterialChanged(String courseId, String lessonId, String currentHash) {
        Exercise item = find(courseId, lessonId);
        if (item == null || item.assessment.isBlank() && item.selfTest.isBlank()) return false;
        if (item.materialHash.equals(currentHash == null ? "" : currentHash)) return false;
        clearReport(item);
        return true;
    }

    public synchronized int removeCourse(String courseId) {
        int before = state.exercises.size();
        state.exercises.removeIf(item -> item.courseId.equals(courseId));
        if (state.activeCourseId.equals(courseId)) state.activeCourseId = "";
        return before - state.exercises.size();
    }

    /** Removes records of courses deleted after the record was last written (also while this project was closed). */
    public synchronized int prune(Map<String, Long> tombstones) {
        int before = state.exercises.size();
        state.exercises.removeIf(item -> {
            Long deletedAt = tombstones.get(item.courseId);
            return deletedAt != null && item.updatedAt <= deletedAt;
        });
        Long active = tombstones.get(state.activeCourseId);
        if (active != null) state.activeCourseId = "";
        return before - state.exercises.size();
    }

    /** Keeps 1.4–1.5 exercise data local. Existing records win, so retries never overwrite newer work. */
    public synchronized int importLegacy(LegacyCourseLibrary.Snapshot legacy, Map<String, String> canonicalIds,
                                         Set<String> deleted, long now) {
        int imported = 0;
        for (var course : legacy.courses()) {
            String courseId = canonicalIds.get(course.id());
            if (courseId == null || deleted.contains(course.id())) continue;
            for (var lesson : course.lessons()) {
                var old = lesson.exercise();
                if (old.isEmpty() || find(courseId, lesson.id()) != null) continue;
                Exercise item = findOrCreate(courseId, lesson.id());
                item.practicePath = old.practicePath();
                item.practiceTarget = old.practiceTarget();
                item.practiceName = old.practiceName();
                item.assessment = old.assessment();
                item.assessmentFingerprint = old.assessmentFingerprint();
                item.selfTest = old.selfTest();
                item.selfTestResult = old.selfTestResult();
                // The report was based on this project's own copy of the material.
                item.materialHash = CourseIds.materialHash(lesson.notes(), lesson.subtitles());
                item.updatedAt = now;
                imported++;
            }
        }
        if (state.activeCourseId.isBlank()) {
            String active = canonicalIds.get(legacy.activeCourse());
            if (active != null && !deleted.contains(legacy.activeCourse())) state.activeCourseId = active;
        }
        return imported;
    }

    private static void clearReport(Exercise item) {
        item.assessment = "";
        item.assessmentFingerprint = "";
        item.materialHash = "";
        item.selfTest = "";
        item.selfTestResult = "";
    }

    private Exercise find(String courseId, String lessonId) {
        for (Exercise item : state.exercises) {
            if (item.courseId.equals(courseId) && item.lessonId.equals(lessonId)) return item;
        }
        return null;
    }

    private Exercise findOrCreate(String courseId, String lessonId) {
        Exercise item = find(courseId, lessonId);
        if (item != null) return item;
        item = new Exercise();
        item.courseId = courseId;
        item.lessonId = lessonId;
        state.exercises.add(item);
        return item;
    }

    public static class Data {
        public String activeCourseId = "";
        public List<Exercise> exercises = new ArrayList<>();
    }

    public static class Exercise {
        public String courseId = "";
        public String lessonId = "";
        public String practicePath = "";
        public String practiceTarget = "";
        public String practiceName = "";
        public String assessment = "";
        public String assessmentFingerprint = "";
        public String materialHash = "";
        public String selfTest = "";
        public String selfTestResult = "";
        public long updatedAt;

        ExerciseView view() {
            return new ExerciseView(courseId, lessonId, practicePath, practiceTarget, practiceName, assessment,
                    assessmentFingerprint, selfTest, selfTestResult);
        }
    }

    public record ExerciseView(String courseId, String lessonId, String practicePath, String practiceTarget,
                               String practiceName, String assessment, String assessmentFingerprint,
                               String selfTest, String selfTestResult) {
        static ExerciseView empty(String courseId, String lessonId) {
            return new ExerciseView(courseId, lessonId, "", "", "", "", "", "", "");
        }

        public boolean bound() { return !practicePath.isBlank(); }
    }
}
