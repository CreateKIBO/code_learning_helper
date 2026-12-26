package com.codementor.learning.export;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;
import com.codementor.course.CourseHandoutPoints;
import com.codementor.course.CourseHandouts;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.handout.HandoutMemory;
import com.codementor.history.KnowledgeReminder;
import com.codementor.history.LearningSummary;
import com.codementor.learning.memory.LearnerMemoryCore;
import com.codementor.learning.memory.LearnerMemoryCore.AnchorView;
import com.codementor.learning.memory.LearnerMemoryCore.EntryView;
import com.codementor.learning.memory.LearnerMemoryCore.View;
import com.codementor.learning.memory.LearnerMemoryModels.Source;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Builds a privacy-filtered snapshot from the existing stores. Call only from a background thread that is
 * not the course-library or learner-memory executor: this waits on those stores' own threads.
 *
 * <p>Never copies {@code localPath}, {@code subtitlePath}, {@code sourceRoot}, handout {@code sourcePath} /
 * {@code sourceUrl}, {@code targetIdentity} or the raw project key. Project anchors are read only when the
 * learner opts in, and only for the requesting project.
 */
public final class StructuredExportCollector {
    private static final long WAIT_SECONDS = 30;

    private StructuredExportCollector() {}

    public static StructuredExportSnapshot collect(CourseLibraryCore library, LearnerMemoryCore memory,
                                                   LearningSummary summary, String projectKey,
                                                   StructuredExportOptions options, Instant exportedAt)
            throws Exception {
        StructuredExportOptions safe = options == null
                ? new StructuredExportOptions(null, null, "", false) : options;
        boolean anchors = safe.includeProjectAnchors();
        List<StructuredExportSnapshot.MemoryEntry> entries = memoryEntries(memory, projectKey, anchors);
        List<StructuredExportSnapshot.Course> courses = safe.includesCourses()
                ? courses(library, safe) : List.of();
        return new StructuredExportSnapshot(
                StructuredExportSnapshot.SCHEMA_VERSION,
                (exportedAt == null ? Instant.now() : exportedAt).toString(),
                safe.scope().name(),
                anchors,
                entries,
                courses,
                weakPoints(summary));
    }

    private static List<StructuredExportSnapshot.MemoryEntry> memoryEntries(LearnerMemoryCore memory,
                                                                            String projectKey, boolean anchors)
            throws Exception {
        if (memory == null) return List.of();
        memory.ready().get(WAIT_SECONDS, TimeUnit.SECONDS);
        List<EntryView> views;
        Map<String, List<AnchorView>> byId = Map.of();
        if (anchors) {
            View view = memory.view(projectKey).get(WAIT_SECONDS, TimeUnit.SECONDS);
            views = view.entries();
            byId = view.anchors();
        } else {
            views = memory.snapshot();
        }
        List<StructuredExportSnapshot.MemoryEntry> out = new ArrayList<>();
        int limit = Math.min(views.size(), StructuredExportSanitizer.MAX_MEMORY_ENTRIES);
        for (int i = 0; i < limit; i++) {
            EntryView entry = views.get(i);
            List<StructuredExportSnapshot.Anchor> exportedAnchors = anchors
                    ? anchorsOf(byId.getOrDefault(entry.memoryId(), List.of())) : List.of();
            List<String> sources = new ArrayList<>();
            for (Source source : entry.sources()) sources.add(source.name());
            out.add(new StructuredExportSnapshot.MemoryEntry(
                    StructuredExportSanitizer.text(entry.memoryId(), 80),
                    StructuredExportSanitizer.text(entry.knowledgePoint(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                    StructuredExportSanitizer.text(entry.patternSummary(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                    entry.status() == null ? "ACTIVE" : entry.status().name(),
                    List.copyOf(sources),
                    entry.occurrences(),
                    entry.distinctSessions(),
                    entry.resolvedStreak(),
                    StructuredExportSanitizer.texts(entry.priorAngles(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                    StructuredExportSanitizer.texts(entry.recentQuestions(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                    entry.lastTriggeredAt() <= 0 ? "" : Instant.ofEpochMilli(entry.lastTriggeredAt()).toString(),
                    StructuredExportSanitizer.text(entry.courseId(), 120),
                    exportedAnchors));
        }
        return List.copyOf(out);
    }

    private static List<StructuredExportSnapshot.Anchor> anchorsOf(List<AnchorView> anchors) {
        List<StructuredExportSnapshot.Anchor> out = new ArrayList<>();
        for (AnchorView anchor : anchors) {
            if (out.size() >= StructuredExportSanitizer.MAX_ANCHORS_PER_ENTRY) break;
            String path = StructuredExportSanitizer.relativePath(anchor.filePath());
            if (path.isBlank()) continue;
            out.add(new StructuredExportSnapshot.Anchor(
                    path,
                    StructuredExportSanitizer.text(anchor.targetName(), 120),
                    StructuredExportSanitizer.text(anchor.issueSummary(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                    StructuredExportSanitizer.snippet(anchor.snippet())));
        }
        return List.copyOf(out);
    }

    private static List<StructuredExportSnapshot.Course> courses(CourseLibraryCore library,
                                                                 StructuredExportOptions options) throws Exception {
        if (library == null) return List.of();
        library.whenLoaded().get(WAIT_SECONDS, TimeUnit.SECONDS);
        List<CourseView> views = library.courses();
        List<StructuredExportSnapshot.Course> out = new ArrayList<>();
        for (CourseView course : views) {
            if (out.size() >= StructuredExportSanitizer.MAX_COURSES) break;
            if (options.scope() == StructuredExportOptions.Scope.CURRENT_COURSE
                    && !course.id().equals(options.currentCourseId())) {
                continue;
            }
            out.add(courseOf(library, course));
        }
        return List.copyOf(out);
    }

    private static StructuredExportSnapshot.Course courseOf(CourseLibraryCore library, CourseView course)
            throws Exception {
        int limit = Math.min(course.lessons().size(), StructuredExportSanitizer.MAX_LESSONS);
        List<String> lessonIds = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) lessonIds.add(course.lessons().get(i).id());
        Map<String, String> notesByLesson = Map.of();
        try {
            Map<String, String> loaded = library.readNotesOnly(course.id(), lessonIds)
                    .get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (loaded != null) notesByLesson = loaded;
        } catch (Exception ignored) {
            notesByLesson = Map.of();
        }
        Map<String, CourseHandoutPoints.View> pointsByLesson = Map.of();
        try {
            Map<String, CourseHandoutPoints.View> loaded = library.handoutPoints()
                    .viewsForCourse(course.id(), lessonIds)
                    .get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (loaded != null) pointsByLesson = loaded;
        } catch (Exception ignored) {
            pointsByLesson = Map.of();
        }
        List<StructuredExportSnapshot.Lesson> lessons = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            LessonView lesson = course.lessons().get(i);
            lessons.add(lessonOf(lesson, notesByLesson.get(lesson.id()), pointsByLesson.get(lesson.id())));
        }
        return new StructuredExportSnapshot.Course(
                StructuredExportSanitizer.text(course.id(), 160),
                StructuredExportSanitizer.text(course.title(), 200),
                List.copyOf(lessons),
                handoutMemory(library, course.id()));
    }

    private static StructuredExportSnapshot.Lesson lessonOf(LessonView lesson, String rawNotes,
                                                            CourseHandoutPoints.View pointsView) {
        String notes = rawNotes == null ? "" : StructuredExportSanitizer.notes(rawNotes);
        List<StructuredExportSnapshot.HandoutPoint> points = new ArrayList<>();
        if (pointsView != null) {
            for (CourseHandoutPoints.PointView point : pointsView.points()) {
                points.add(new StructuredExportSnapshot.HandoutPoint(
                        StructuredExportSanitizer.text(point.text(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                        StructuredExportSanitizer.text(point.source(), 200),
                        StructuredExportSanitizer.text(point.sourceQuote(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                        StructuredExportSanitizer.snippet(point.codeQuote())));
            }
        }
        return new StructuredExportSnapshot.Lesson(
                StructuredExportSanitizer.text(lesson.id(), 160),
                StructuredExportSanitizer.text(lesson.title(), 200),
                lesson.watched(),
                Math.max(0, lesson.seconds()),
                notes,
                List.copyOf(points));
    }

    private static List<StructuredExportSnapshot.HandoutMemoryPoint> handoutMemory(CourseLibraryCore library,
                                                                                  String courseId) {
        List<StructuredExportSnapshot.HandoutMemoryPoint> out = new ArrayList<>();
        try {
            CourseHandouts.IndexView index = library.handouts().index(courseId).get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (index == null) return List.of();
            for (CourseHandouts.DocView doc : index.docs()) {
                if (!doc.hasMemory()) continue;
                try {
                    CourseHandouts.StudyMaterial material = library.handouts().studyMaterial(courseId, doc)
                            .get(WAIT_SECONDS, TimeUnit.SECONDS);
                    if (material == null) continue;
                    for (HandoutMemory.Point point : material.points()) {
                        out.add(new StructuredExportSnapshot.HandoutMemoryPoint(
                                StructuredExportSanitizer.text(doc.title(), 200),
                                point.section(),
                                StructuredExportSanitizer.text(point.concept(), 120),
                                StructuredExportSanitizer.text(point.note(), StructuredExportSanitizer.MAX_TEXT_CHARS),
                                StructuredExportSanitizer.text(point.quote(), 200)));
                    }
                } catch (Exception ignored) {
                    // One unreadable or concurrently refreshed handout must not drop the rest of the course.
                }
            }
        } catch (Exception ignored) {
            return List.of();
        }
        return List.copyOf(out);
    }

    private static StructuredExportSnapshot.WeakPoints weakPoints(LearningSummary summary) {
        if (summary == null) {
            return new StructuredExportSnapshot.WeakPoints(0, 0, 0, 0, 0, 0, 0, List.of());
        }
        List<StructuredExportSnapshot.WeakPoint> items = new ArrayList<>();
        for (KnowledgeReminder reminder : summary.getWeakKnowledgePoints()) {
            items.add(new StructuredExportSnapshot.WeakPoint(
                    StructuredExportSanitizer.text(reminder.getKnowledgePoint(), 200),
                    reminder.getOccurrences()));
        }
        return new StructuredExportSnapshot.WeakPoints(
                summary.getReviewedSuggestions(),
                summary.getExplanationViews(),
                summary.getCompletedVerifications(),
                summary.getResolvedVerifications(),
                summary.getHelpfulFeedback(),
                summary.getNotHelpfulFeedback(),
                summary.getFalsePositiveFeedback(),
                List.copyOf(items));
    }
}
