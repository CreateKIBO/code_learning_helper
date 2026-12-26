package com.codementor.course;

import com.codementor.course.CourseData.Catalog;
import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.CourseData.Migration;
import com.codementor.course.CourseData.ResumeChoice;
import com.codementor.course.CourseData.ResumeOption;
import com.codementor.course.CourseLibraryCore.MigrationResult;
import com.codementor.course.CourseLibraryCore.MigrationStatus;
import com.codementor.course.LegacyCourseLibrary.SnapshotCourse;
import com.codementor.course.LegacyCourseLibrary.SnapshotExchange;
import com.codementor.course.LegacyCourseLibrary.SnapshotLesson;
import com.codementor.course.LessonContent.Alternate;
import com.codementor.course.LessonContent.Exchange;
import com.codementor.course.LessonContent.Kind;
import com.codementor.course.LessonContent.Part;
import com.google.gson.Gson;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Cold pre-1.6 workspace migration logic extracted from {@link CourseLibraryCore}.
 * Runs sequentially on the storage thread with idempotent merges and atomic catalogue commits.
 */
final class LegacyCourseMigrator {
    private final CourseLibraryCore core;
    private final LessonContentStore contentStore;
    private final CourseQuestionMemoryStore memoryStore;
    private final Gson gson;

    LegacyCourseMigrator(CourseLibraryCore core, LessonContentStore contentStore,
                         CourseQuestionMemoryStore memoryStore, Gson gson) {
        this.core = core;
        this.contentStore = contentStore;
        this.memoryStore = memoryStore;
        this.gson = gson;
    }

    CompletableFuture<MigrationResult> migrate(String projectKey, String projectName,
                                               LegacyCourseLibrary.Snapshot legacy) {
        CompletableFuture<MigrationResult> result = new CompletableFuture<>();
        core.whenLoaded().whenComplete((ignored, loadError) -> {
            if (loadError != null) {
                result.complete(new MigrationResult(MigrationStatus.FAILED, Set.of(), Set.of(), Map.of(), loadError));
                return;
            }
            core.io().execute(() -> result.complete(runMigration(projectKey, projectName, legacy)));
        });
        return result;
    }

    private MigrationResult runMigration(String projectKey, String projectName, LegacyCourseLibrary.Snapshot legacy) {
        Set<String> migrated = new LinkedHashSet<>();
        Set<String> skipped = new LinkedHashSet<>();
        Map<String, String> renamed = new LinkedHashMap<>();
        String origin = "项目 " + projectName;
        try {
            if (core.isMigrated(projectKey)) {
                synchronized (core.lock()) {
                    for (SnapshotCourse old : legacy.courses()) {
                        Course course = core.findCourseWithAliasLocked(old.id());
                        if (course != null) renamed.put(old.id(), course.id);
                    }
                }
                return new MigrationResult(MigrationStatus.ALREADY_DONE, Set.of(), Set.of(), renamed, null);
            }
            // 1. Make sure the current content of every touched lesson is in memory (reads happen here, on io).
            Map<String, LessonContent> reads = new HashMap<>();
            for (SnapshotCourse old : legacy.courses()) {
                String target;
                synchronized (core.lock()) {
                    if (core.isTombstonedLocked(old.id())) continue;
                    Course existing = core.findCourseWithAliasLocked(old.id());
                    target = existing == null ? old.id() : existing.id;
                }
                for (SnapshotLesson lesson : old.lessons()) {
                    String key = LessonContentStore.key(target, lesson.id());
                    boolean cached;
                    synchronized (core.lock()) {
                        cached = contentStore.containsLocked(key);
                    }
                    if (!cached) reads.put(key, contentStore.readContent(target, lesson.id()));
                }
            }
            // 2. Merge in memory and snapshot the files to write.
            Map<Path, String> files = new LinkedHashMap<>();
            Map<LessonContent, Long> revisions = new HashMap<>();
            long seq;
            synchronized (core.lock()) {
                for (var entry : reads.entrySet()) contentStore.putIfAbsentLocked(entry.getKey(), entry.getValue());
                for (SnapshotCourse old : legacy.courses()) {
                    if (core.isTombstonedLocked(old.id())) {
                        skipped.add(old.id());
                        continue;
                    }
                    Course course = mergeLegacyCourse(old, origin, files, revisions);
                    migrated.add(course.id);
                    renamed.put(old.id(), course.id);
                }
                seq = core.nextSequenceLocked();
            }
            // 3. Durable content first.
            for (var file : files.entrySet()) core.store().write(file.getKey(), file.getValue(), seq);
            // 4. Then the catalogue together with the journal entry (serialized unlocked).
            Catalog snapshot;
            long catalogSeq;
            Migration entry = new Migration();
            entry.projectKey = projectKey;
            entry.projectName = projectName;
            entry.completedAt = core.now();
            synchronized (core.lock()) {
                revisions.forEach((content, revision) -> {
                    if (content.revision == revision) content.unsaved.clear();
                });
                core.catalogLocked().migrations.add(entry);
                snapshot = core.catalogLocked().copyForWrite();
                catalogSeq = core.advanceCatalogSequenceLocked();
            }
            String json = gson.toJson(snapshot);
            try {
                core.store().write(core.store().catalog(), json, catalogSeq);
            } catch (IOException error) {
                synchronized (core.lock()) {
                    core.catalogLocked().migrations.remove(entry);
                }
                throw error;
            }
            core.fireCatalog();
            // Merged legacy questions are not in these courses' memory yet; rebuild it when next read.
            for (String courseId : migrated) memoryStore.forgetAndDelete(courseId);
            synchronized (core.lock()) {
                for (String courseId : migrated) {
                    Course course = core.findCourseLocked(courseId);
                    if (course == null) continue;
                    for (Lesson lesson : course.lessons) {
                        LessonContent content = contentStore.getLocked(courseId, lesson.id());
                        if (content != null) core.fireContent(content.snapshot(courseId, lesson.id()));
                    }
                }
                contentStore.evictCleanLocked();
            }
            return new MigrationResult(MigrationStatus.MIGRATED, migrated, skipped, renamed, null);
        } catch (Throwable error) {
            core.errors().accept(error);
            return new MigrationResult(MigrationStatus.FAILED, migrated, skipped, renamed, error);
        }
    }

    /** Must hold {@link CourseLibraryCore#lock()}. Idempotent. */
    private Course mergeLegacyCourse(SnapshotCourse old, String origin, Map<Path, String> files,
                                     Map<LessonContent, Long> revisions) {
        Course course = core.findCourseWithAliasLocked(old.id());
        if (course == null) {
            course = new Course(old.id(), old.title().isBlank() ? old.id() : old.title());
            core.catalogLocked().courses.add(course);
        }
        long now = core.now();
        for (SnapshotLesson previous : old.lessons()) {
            Lesson shared = course.lesson(previous.id());
            if (shared == null) {
                shared = new Lesson(previous.video(), previous.cid(), previous.part(), previous.title());
                course.lessons.add(shared);
            }
            if (shared.cid == 0) shared.cid = previous.cid();
            if (shared.title.isBlank()) shared.title = previous.title();
            shared.watched |= previous.watched();
            if (!shared.id().equals(course.resumeLesson)) {
                shared.seconds = Math.max(shared.seconds, previous.seconds());
            }

            String key = LessonContentStore.key(course.id, shared.id());
            LessonContent content = contentStore.computeIfAbsentLocked(key);
            Set<Part> parts = EnumSet.noneOf(Part.class);
            String notes = previous.notes().strip();
            if (!notes.isEmpty()) {
                if (content.notes.isBlank()) {
                    content.notes = previous.notes();
                    content.versions.notesOrigin = origin;
                    parts.add(Part.NOTES);
                    parts.add(Part.VERSIONS);
                } else if (!content.notes.strip().equals(notes) && !hasAlternate(content, Kind.NOTES, notes)) {
                    content.versions.alternates.add(new Alternate(Kind.NOTES, origin, previous.notes(), now));
                    parts.add(Part.VERSIONS);
                }
            }
            String subtitles = previous.subtitles().strip();
            if (!subtitles.isEmpty()) {
                if (content.subtitles.isBlank()) {
                    content.subtitles = previous.subtitles();
                    parts.add(Part.SUBTITLES);
                } else if (!content.subtitles.strip().equals(subtitles) && !hasAlternate(content, Kind.SUBTITLES, subtitles)) {
                    content.versions.alternates.add(new Alternate(Kind.SUBTITLES, origin, previous.subtitles(), now));
                    parts.add(Part.VERSIONS);
                }
            }
            Set<String> known = new HashSet<>();
            for (Exchange exchange : content.conversation) known.add(exchange.id);
            Map<String, Integer> occurrences = new HashMap<>();
            for (SnapshotExchange turn : previous.conversation()) {
                String identity = turn.question() + "\u0000" + turn.answer();
                int n = occurrences.merge(identity, 1, Integer::sum);
                String id = "legacy-" + CourseIds.digest(identity + "\u0000" + n);
                if (known.add(id)) {
                    content.conversation.add(new Exchange(id, turn.question(), turn.answer(), origin, 0));
                    parts.add(Part.CONVERSATION);
                }
            }
            if (!parts.isEmpty()) {
                content.revision++;
                content.unsaved.addAll(parts);
            }
            if (!content.unsaved.isEmpty()) {
                files.putAll(contentStore.contentFiles(course.id, shared.id(), content, content.unsaved));
                revisions.put(content, content.revision);
            }
            shared.materialHash = CourseIds.materialHash(content.notes, content.subtitles);
        }
        mergeResume(course, old, origin);
        return course;
    }

    private static boolean hasAlternate(LessonContent content, Kind kind, String stripped) {
        for (Alternate item : content.versions.alternates) {
            if (item.kind == kind && item.text.strip().equals(stripped)) return true;
        }
        return false;
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    private void mergeResume(Course course, SnapshotCourse old, String origin) {
        SnapshotLesson legacyResume = old.lessons().stream()
                .filter(lesson -> lesson.id().equals(old.activeLesson())).findFirst().orElse(null);
        if (legacyResume == null) return;
        if (course.resumeLesson.isBlank()) {
            course.resumeLesson = legacyResume.id();
            course.resumeFromLegacy = true;
            course.resumeOrigin = origin;
            Lesson lesson = course.lesson(legacyResume.id());
            if (lesson != null) lesson.seconds = legacyResume.seconds();
            return;
        }
        if (!course.resumeFromLegacy) return;
        Lesson current = course.lesson(course.resumeLesson);
        int currentSeconds = current == null ? 0 : current.seconds;
        boolean sameLesson = course.resumeLesson.equals(legacyResume.id());
        if (sameLesson && (currentSeconds == legacyResume.seconds() || legacyResume.seconds() == 0)) return;
        if (sameLesson && current != null && currentSeconds == 0) {
            current.seconds = legacyResume.seconds();
            course.resumeOrigin = origin;
            return;
        }
        Catalog catalog = core.catalogLocked();
        ResumeChoice choice = catalog.resumeChoices.stream().filter(item -> item.courseId.equals(course.id))
                .findFirst().orElse(null);
        if (choice == null) {
            choice = new ResumeChoice();
            choice.courseId = course.id;
            choice.options.add(new ResumeOption(course.resumeLesson, current == null ? course.resumeLesson : current.title,
                    currentSeconds, course.resumeOrigin));
            catalog.resumeChoices.add(choice);
        }
        Lesson legacyLesson = course.lesson(legacyResume.id());
        ResumeOption option = new ResumeOption(legacyResume.id(),
                legacyLesson == null ? legacyResume.title() : legacyLesson.title, legacyResume.seconds(), origin);
        if (choice.options.stream().noneMatch(existing -> existing.same(option))) choice.options.add(option);
    }
}
