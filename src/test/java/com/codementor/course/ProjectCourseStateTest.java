package com.codementor.course;

import com.intellij.util.xmlb.XmlSerializer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two projects share course material but keep their own exercise bindings and reports. */
class ProjectCourseStateTest {
    private static final String COURSE = "season:88";
    private static final String LESSON = "BV12J41137hu:32";

    @Test
    void projectsBindDifferentMethodsAndKeepSeparateReports() {
        ProjectCourseState a = new ProjectCourseState();
        ProjectCourseState b = new ProjectCourseState();
        a.bind(COURSE, LESSON, "src/a/Servlet.java", "a.Servlet#doGet()", "doGet", 10);
        b.bind(COURSE, LESSON, "src/b/Controller.java", "b.Controller#list()", "list", 11);
        a.storeAssessment(COURSE, LESSON, "A 的报告", "fp-a", "hash-1", "A 自测", 12);

        assertEquals("src/a/Servlet.java", a.exercise(COURSE, LESSON).practicePath());
        assertEquals("src/b/Controller.java", b.exercise(COURSE, LESSON).practicePath());
        assertEquals("A 的报告", a.exercise(COURSE, LESSON).assessment());
        assertEquals("", b.exercise(COURSE, LESSON).assessment());
        assertEquals(1, a.assessedCount(COURSE));
        assertEquals(0, b.assessedCount(COURSE));

        // Rebinding to another method clears the report that belonged to the old one.
        a.bind(COURSE, LESSON, "src/a/Servlet.java", "a.Servlet#doPost()", "doPost", 13);
        assertEquals("", a.exercise(COURSE, LESSON).assessment());
    }

    @Test
    void sharedMaterialChangesInvalidateReportsAlsoInProjectsReopenedLater() {
        ProjectCourseState b = new ProjectCourseState();
        b.bind(COURSE, LESSON, "src/B.java", "B#run()", "run", 1);
        b.storeAssessment(COURSE, LESSON, "报告", "fp", "hash-1", "自测", 2);
        ProjectCourseState reopened = new ProjectCourseState();
        reopened.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(b.getState()), ProjectCourseState.Data.class));
        assertFalse(reopened.invalidateIfMaterialChanged(COURSE, LESSON, "hash-1"));
        assertTrue(reopened.invalidateIfMaterialChanged(COURSE, LESSON, "hash-2"));
        var exercise = reopened.exercise(COURSE, LESSON);
        assertEquals("", exercise.assessment());
        assertEquals("", exercise.selfTest());
        assertEquals("src/B.java", exercise.practicePath(), "the binding itself stays");
    }

    @Test
    void removalDropsExerciseHistoryNowOrOnNextOpenAndReimportStartsClean() {
        ProjectCourseState open = new ProjectCourseState();
        ProjectCourseState closed = new ProjectCourseState();
        open.setActiveCourseId(COURSE);
        open.bind(COURSE, LESSON, "src/A.java", "A#a()", "a", 100);
        closed.bind(COURSE, LESSON, "src/B.java", "B#b()", "b", 120);
        closed.setActiveCourseId(COURSE);

        assertEquals(1, open.removeCourse(COURSE));
        assertEquals("", open.activeCourseId());
        // The closed project prunes when it opens and sees the tombstone.
        assertEquals(1, closed.prune(Map.of(COURSE, 200L)));
        assertEquals("", closed.activeCourseId());
        assertFalse(closed.exercise(COURSE, LESSON).bound());

        // Records written after a re-import survive the old tombstone.
        closed.bind(COURSE, LESSON, "src/B.java", "B#b()", "b", 300);
        assertEquals(0, closed.prune(Map.of(COURSE, 200L)));
        assertTrue(closed.exercise(COURSE, LESSON).bound());
    }

    @Test
    void legacyExerciseDataStaysLocalAndRetriesNeverOverwriteNewerWork() {
        var legacy = new LegacyCourseLibrary.Snapshot("old-id", List.of(new LegacyCourseLibrary.SnapshotCourse("old-id", "Java",
                LESSON, List.of(new LegacyCourseLibrary.SnapshotLesson("BV12J41137hu", 1, 32, "P32", 0, false, "字幕", "笔记",
                        List.of(), new LegacyCourseLibrary.SnapshotExercise("src/A.java", "A#a()", "a", "旧报告", "fp", "自测", ""))))));
        ProjectCourseState state = new ProjectCourseState();
        assertEquals(1, state.importLegacy(legacy, Map.of("old-id", COURSE), Set.of(), 5));
        assertEquals(COURSE, state.activeCourseId());
        assertEquals("旧报告", state.exercise(COURSE, LESSON).assessment());
        assertFalse(state.invalidateIfMaterialChanged(COURSE, LESSON, CourseIds.materialHash("笔记", "字幕")));

        state.storeAssessment(COURSE, LESSON, "新报告", "fp2", "h", "", 6);
        assertEquals(0, state.importLegacy(legacy, Map.of("old-id", COURSE), Set.of(), 7));
        assertEquals("新报告", state.exercise(COURSE, LESSON).assessment());

        ProjectCourseState deleted = new ProjectCourseState();
        assertEquals(0, deleted.importLegacy(legacy, Map.of(), Set.of("old-id"), 5));
        assertEquals("", deleted.activeCourseId());
    }

    @Test
    void legacyWorkspaceXmlStillDeserialises() {
        var state = new LegacyCourseLibrary.LibraryState();
        var course = new LegacyCourseLibrary.Course();
        course.id = "manual:BV12J41137hu:Java";
        course.title = "Java";
        course.activeLesson = LESSON;
        var lesson = new LegacyCourseLibrary.Lesson("BV12J41137hu", 0, 32, "P32");
        lesson.notes = "笔记";
        lesson.conversation.add(new LegacyCourseLibrary.Exchange("q", "a"));
        course.lessons.add(lesson);
        state.courses.add(course);
        state.activeCourse = course.id;
        var copy = XmlSerializer.deserialize(XmlSerializer.serialize(state), LegacyCourseLibrary.LibraryState.class);
        var snapshot = LegacyCourseLibrary.snapshot(copy);
        assertEquals("manual:BV12J41137hu:Java", snapshot.courses().get(0).id());
        assertEquals("笔记", snapshot.courses().get(0).lessons().get(0).notes());
        assertEquals(1, snapshot.courses().get(0).lessons().get(0).conversation().size());
    }
}
