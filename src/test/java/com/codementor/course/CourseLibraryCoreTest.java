package com.codementor.course;

import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.LegacyCourseLibrary.Snapshot;
import com.codementor.course.LegacyCourseLibrary.SnapshotCourse;
import com.codementor.course.LegacyCourseLibrary.SnapshotExchange;
import com.codementor.course.LegacyCourseLibrary.SnapshotExercise;
import com.codementor.course.LegacyCourseLibrary.SnapshotLesson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseLibraryCoreTest {
    static final String VIDEO = "BV12J41137hu";
    static final String OTHER = "BV17F411T7Ao";

    @TempDir Path root;
    private final List<ExecutorService> executors = new ArrayList<>();
    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000);

    @AfterEach
    void stop() throws InterruptedException {
        // Let queued writes finish before @TempDir is deleted; interrupting them races the cleanup.
        executors.forEach(ExecutorService::shutdown);
        for (ExecutorService executor : executors) assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
    }

    CourseLibraryCore open() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        executors.add(io);
        CourseLibraryCore core = new CourseLibraryCore(root, io, Runnable::run, clock::incrementAndGet, errors::add);
        core.load().get(5, TimeUnit.SECONDS);
        return core;
    }

    /** A replace that fails while {@code locked} is positive, like a file held open by a Windows scanner. */
    private static CourseStore.Mover lockedFor(java.util.concurrent.atomic.AtomicInteger locked) {
        return (source, target) -> {
            if (locked.getAndDecrement() > 0) {
                throw new java.nio.file.AccessDeniedException(target.toString(), null, "being used by another process");
            }
            Files.move(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        };
    }

    @Test
    void briefFileLocksAreRetriedAndPersistentOnesLeaveNoTempFile() throws Exception {
        var locked = new java.util.concurrent.atomic.AtomicInteger(CourseStore.REPLACE_ATTEMPTS - 1);
        List<Long> sleeps = new ArrayList<>();
        CourseStore store = new CourseStore(root, lockedFor(locked), sleeps::add);
        Path file = root.resolve("x.txt");
        assertTrue(store.write(file, "saved", 1));
        assertEquals("saved", Files.readString(file));
        assertEquals(List.of(25L, 50L, 100L, 200L), sleeps, "short backoff between attempts");

        locked.set(Integer.MAX_VALUE);
        assertThrows(java.nio.file.AccessDeniedException.class, () -> store.write(file, "lost", 2));
        assertEquals("saved", Files.readString(file), "the previous version is untouched");
        try (Stream<Path> files = Files.list(root)) {
            assertEquals(List.of("x.txt"), files.map(path -> path.getFileName().toString()).toList(), "no temp file left");
        }
        Path missing = root.resolve("missing-dir");
        CourseStore plain = new CourseStore(missing, (source, target) -> {
            throw new java.nio.file.NoSuchFileException(target.toString());
        }, millis -> { throw new AssertionError("a missing file is not retried"); });
        assertThrows(java.nio.file.NoSuchFileException.class, () -> plain.write(missing.resolve("y.txt"), "y", 1));
    }

    @Test
    void flushRewritesNotesAndCatalogueWhoseWriteFailed() throws Exception {
        var locked = new java.util.concurrent.atomic.AtomicInteger(0);
        ExecutorService io = Executors.newSingleThreadExecutor();
        executors.add(io);
        CourseLibraryCore core = new CourseLibraryCore(new CourseStore(root, lockedFor(locked), millis -> {}),
                io, Runnable::run, clock::incrementAndGet, errors::add);
        core.load().get(5, TimeUnit.SECONDS);
        core.importCourse(parts(VIDEO, "Java", 1));
        String lesson = VIDEO + ":1";
        core.content(VIDEO, lesson).get(5, TimeUnit.SECONDS);
        core.flush().get(5, TimeUnit.SECONDS);

        // Every write hits a locked file until the lock is released.
        locked.set(Integer.MAX_VALUE);
        var accepted = core.updateNotes(VIDEO, lesson, "锁住时写的笔记").get(5, TimeUnit.SECONDS);
        assertThrows(ExecutionException.class, () -> accepted.durable().get(5, TimeUnit.SECONDS));
        core.recordResume(VIDEO, lesson, 300);
        core.flush().get(5, TimeUnit.SECONDS);
        assertFalse(errors.isEmpty());
        assertFalse(Files.readString(root.resolve("catalog.json")).contains("\"seconds\": 300"), "catalogue still old");
        Path notes = root.resolve(CourseIds.courseKey(VIDEO)).resolve(CourseIds.lessonKey(lesson)).resolve("notes.md");
        assertFalse(Files.exists(notes), "nothing reached disk while locked");

        // The lock is gone by the time the IDE shuts down and flushes.
        locked.set(0);
        core.flush().get(5, TimeUnit.SECONDS);
        assertEquals("锁住时写的笔记", Files.readString(notes));
        CourseLibraryCore reopened = open();
        assertEquals(300, reopened.course(VIDEO).lesson(lesson).seconds(), "the catalogue was written again");
        assertEquals("锁住时写的笔记", reopened.content(VIDEO, lesson).get(5, TimeUnit.SECONDS).notes());

        // Nothing is rewritten once everything is saved.
        locked.set(Integer.MAX_VALUE);
        int before = errors.size();
        core.flush().get(5, TimeUnit.SECONDS);
        assertEquals(before, errors.size());
    }

    static Course course(String id, String title, String... lessonVideos) {
        Course course = new Course(id, title);
        int part = 1;
        for (String video : lessonVideos) course.lessons.add(new Lesson(video, 0, part++, "第" + (part - 1) + "课"));
        return course;
    }

    static Course parts(String video, String title, int count) {
        Course course = new Course(video, title);
        for (int part = 1; part <= count; part++) course.lessons.add(new Lesson(video, part * 10L, part, "P" + part));
        return course;
    }

    @Test
    void renamingKeepsIdentityAndRecordsWhileSameTitledCoursesStayDistinct() throws Exception {
        CourseLibraryCore core = open();
        var first = core.importCourse(BilibiliCourseSource.manualCourse("Java", "https://www.bilibili.com/video/" + VIDEO
                + "\nhttps://www.bilibili.com/video/" + OTHER, 0));
        var unrelated = core.importCourse(BilibiliCourseSource.manualCourse("Java", "https://www.bilibili.com/video/" + OTHER
                + "\nhttps://www.bilibili.com/video/" + VIDEO, 0));
        assertNotEquals(first.id(), unrelated.id());
        assertEquals("manual:" + VIDEO + ":Java", first.id(), "1.4–1.5 manual IDs stay valid");

        String lesson = first.lessons().get(0).id();
        core.updateNotes(first.id(), lesson, "数组从 0 开始").get().durable().get(5, TimeUnit.SECONDS);
        core.recordResume(first.id(), lesson, 1_120);
        core.rename(first.id(), "JavaWeb 入门");

        var renamed = core.course(first.id());
        assertEquals("JavaWeb 入门", renamed.title());
        assertEquals(1_120, renamed.lesson(lesson).seconds());
        assertEquals("数组从 0 开始", core.content(first.id(), lesson).get().notes());

        // A new manual import with the renamed course's former title is a different course.
        var reused = core.importCourse(BilibiliCourseSource.manualCourse("Java", "https://www.bilibili.com/video/" + VIDEO
                + "\nhttps://www.bilibili.com/video/" + OTHER, 0));
        assertNotEquals(first.id(), reused.id());
        assertEquals("JavaWeb 入门", core.course(first.id()).title());

        // Refreshing keeps the custom title and local progress.
        core.importCourse(parts(VIDEO, "官方标题", 2));
        core.recordResume(VIDEO, VIDEO + ":2", 30);
        core.rename(VIDEO, "我的标题");
        Course refreshed = parts(VIDEO, "官方标题（更新）", 3);
        var after = core.importCourse(refreshed);
        assertEquals("我的标题", after.title());
        assertEquals(3, after.lessons().size());
        assertEquals(30, after.lesson(VIDEO + ":2").seconds());
    }

    @Test
    void contentLivesInSeparateDigestNamedFilesOutsideTheCatalogue() throws Exception {
        CourseLibraryCore core = open();
        Course hostile = course("manual:" + VIDEO + ":../../etc/passwd\\CON", "../../etc", VIDEO);
        var view = core.importCourse(hostile);
        String lesson = view.lessons().get(0).id();
        core.updateNotes(view.id(), lesson, "SECRET-NOTES").get().durable().get(5, TimeUnit.SECONDS);
        core.updateSubtitles(view.id(), lesson, "[00:05] SECRET-SUBTITLE").get().durable().get(5, TimeUnit.SECONDS);
        core.appendExchange(view.id(), lesson, "SECRET-QUESTION", "answer", "项目 A").get().durable().get(5, TimeUnit.SECONDS);
        core.flush().get(5, TimeUnit.SECONDS);

        String catalog = Files.readString(root.resolve("catalog.json"));
        assertFalse(catalog.contains("SECRET"), "large content must not be in the catalogue");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.toList()) {
                assertTrue(file.normalize().startsWith(root), file.toString());
                if (!file.equals(root)) {
                    String name = file.getFileName().toString();
                    assertTrue(name.matches("catalog\\.json|notes\\.md|subtitles\\.txt|conversation\\.json|versions\\.json"
                            + "|question-memory\\.json|handouts-index\\.json|handouts")
                            || CourseIds.isStorageKey(name)
                            // Handout slices: h + 32 hex digits, checked on their own.
                            || com.codementor.course.handout.HandoutKeys.isDocFileName(name), name);
                }
            }
        }
        Path lessonDir = root.resolve(CourseIds.courseKey(view.id())).resolve(CourseIds.lessonKey(lesson));
        assertEquals("SECRET-NOTES", Files.readString(lessonDir.resolve("notes.md")));
        assertTrue(Files.readString(lessonDir.resolve("subtitles.txt")).contains("SECRET-SUBTITLE"));
        assertTrue(Files.readString(lessonDir.resolve("conversation.json")).contains("SECRET-QUESTION"));

        CourseLibraryCore reopened = open();
        var content = reopened.content(view.id(), lesson).get(5, TimeUnit.SECONDS);
        assertEquals("SECRET-NOTES", content.notes());
        assertEquals(1, content.conversation().size());
        assertEquals("../../etc", reopened.course(view.id()).title());
    }

    @Test
    void laterEditsWinAndOlderWritesAreSkipped() throws Exception {
        CourseLibraryCore core = open();
        core.importCourse(parts(VIDEO, "Java", 1));
        String lesson = VIDEO + ":1";
        List<CourseLibraryCore.Accepted> accepted = new ArrayList<>();
        for (int i = 0; i < 50; i++) accepted.add(core.updateNotes(VIDEO, lesson, "edit " + i).get());
        accepted.get(49).durable().get(5, TimeUnit.SECONDS);
        assertEquals("edit 49", Files.readString(root.resolve(CourseIds.courseKey(VIDEO)).resolve(CourseIds.lessonKey(lesson))
                .resolve("notes.md")));
        assertTrue(accepted.get(49).snapshot().revision() > accepted.get(10).snapshot().revision());

        CourseStore store = new CourseStore(root.resolve("direct"));
        Path file = root.resolve("direct").resolve("x.txt");
        assertTrue(store.write(file, "new", 7));
        assertFalse(store.write(file, "stale", 3), "a delayed older save must not replace a newer one");
        assertEquals("new", Files.readString(file));
        try (Stream<Path> leftovers = Files.list(file.getParent())) {
            assertEquals(List.of("x.txt"), leftovers.map(path -> path.getFileName().toString()).toList());
        }
    }

    @Test
    void notesRespectTheMaterialLimitAndUpdateTheMaterialFingerprint() throws Exception {
        CourseLibraryCore core = open();
        core.importCourse(parts(VIDEO, "Java", 1));
        String lesson = VIDEO + ":1";
        var tooLong = core.updateNotes(VIDEO, lesson, "x".repeat(BilibiliCourseSource.MAX_MATERIAL_CHARS + 1));
        assertThrows(Exception.class, tooLong::get);
        assertEquals("", core.course(VIDEO).lesson(lesson).materialHash());
        core.updateNotes(VIDEO, lesson, "循环").get().durable().get(5, TimeUnit.SECONDS);
        String first = core.course(VIDEO).lesson(lesson).materialHash();
        assertFalse(first.isEmpty());
        core.updateNotes(VIDEO, lesson, "循环 ").get();
        assertEquals(first, core.course(VIDEO).lesson(lesson).materialHash(), "whitespace-only edits are not a material change");
        core.updateSubtitles(VIDEO, lesson, "[00:01] 新字幕").get();
        assertNotEquals(first, core.course(VIDEO).lesson(lesson).materialHash());
    }

    static Snapshot legacy(String activeLesson, SnapshotLesson... lessons) {
        return new Snapshot(VIDEO, List.of(new SnapshotCourse(VIDEO, "JavaWeb", activeLesson, List.of(lessons))));
    }

    static SnapshotLesson lesson(int part, int seconds, boolean watched, String notes, String subtitles,
                                 List<SnapshotExchange> turns, String practice) {
        return new SnapshotLesson(VIDEO, part * 10L, part, "P" + part, seconds, watched, subtitles, notes, turns,
                new SnapshotExercise(practice, practice.isEmpty() ? "" : "Demo#run()", practice.isEmpty() ? "" : "run",
                        "", "", "", ""));
    }

    static List<SnapshotExchange> turns(String prefix, int count) {
        List<SnapshotExchange> result = new ArrayList<>();
        for (int i = 0; i < count; i++) result.add(new SnapshotExchange(prefix + " 问 " + i, prefix + " 答 " + i));
        return result;
    }

    @Test
    void migrationMergesProjectsKeepsConflictsAndIsIdempotent() throws Exception {
        CourseLibraryCore core = open();
        Snapshot a = legacy(VIDEO + ":32",
                lesson(32, 1_120, true, "A 的笔记", "[00:01] 字幕", turns("A", 25), "src/A.java"),
                lesson(1, 50, false, "", "", List.of(), ""));
        Snapshot b = legacy(VIDEO + ":32",
                lesson(32, 1_120, false, "B 的笔记", "[00:01] 字幕", turns("A", 3), "src/B.java"),
                lesson(1, 90, true, "", "", turns("B", 2), ""));

        var first = core.migrateLegacy("hash-a", "A", a).get(5, TimeUnit.SECONDS);
        assertEquals(CourseLibraryCore.MigrationStatus.MIGRATED, first.status());
        var second = core.migrateLegacy("hash-b", "B", b).get(5, TimeUnit.SECONDS);
        assertEquals(CourseLibraryCore.MigrationStatus.MIGRATED, second.status());
        assertEquals(CourseLibraryCore.MigrationStatus.ALREADY_DONE,
                core.migrateLegacy("hash-a", "A", a).get(5, TimeUnit.SECONDS).status());
        // Same data under another key (e.g. a copied workspace) adds nothing new.
        core.migrateLegacy("hash-copy", "A copy", a).get(5, TimeUnit.SECONDS);

        var view = core.course(VIDEO);
        assertTrue(view.lesson(VIDEO + ":32").watched());
        assertTrue(view.lesson(VIDEO + ":1").watched(), "watched flags are unioned");
        assertEquals(90, view.lesson(VIDEO + ":1").seconds());
        assertEquals(VIDEO + ":32", view.resumeLessonId());

        var content = core.content(VIDEO, VIDEO + ":32").get();
        assertEquals("A 的笔记", content.notes());
        assertEquals("项目 A", content.notesOrigin());
        assertEquals(1, content.alternates().size());
        assertEquals("B 的笔记", content.alternates().get(0).text());
        assertEquals("项目 B", content.alternates().get(0).origin());
        assertEquals(25, content.conversation().size(), "no old 20-turn limit and no duplicates from overlap or retries");
        assertEquals(2, core.content(VIDEO, VIDEO + ":1").get().conversation().size());

        // Conflicting versions remain accessible and can be adopted.
        var alternate = content.alternates().get(0);
        core.adoptAlternate(VIDEO, VIDEO + ":32", alternate.kind(), alternate.origin(), alternate.text()).get()
                .durable().get(5, TimeUnit.SECONDS);
        var adopted = core.content(VIDEO, VIDEO + ":32").get();
        assertEquals("B 的笔记", adopted.notes());
        assertEquals("A 的笔记", adopted.alternates().get(0).text());

        CourseLibraryCore reopened = open();
        assertTrue(reopened.isMigrated("hash-a") && reopened.isMigrated("hash-b"));
        assertEquals("B 的笔记", reopened.content(VIDEO, VIDEO + ":32").get().notes());
    }

    @Test
    void ambiguousLegacyResumePointsAskOnceAndThePlayerPositionIsNewer() throws Exception {
        CourseLibraryCore core = open();
        core.migrateLegacy("a", "A", legacy(VIDEO + ":32", lesson(32, 1_120, true, "", "", List.of(), ""),
                lesson(30, 0, false, "", "", List.of(), ""))).get();
        core.migrateLegacy("b", "B", legacy(VIDEO + ":30", lesson(32, 400, true, "", "", List.of(), ""),
                lesson(30, 310, false, "", "", List.of(), ""))).get();
        var choices = core.resumeChoices();
        assertEquals(1, choices.size());
        var options = choices.get(0).options();
        assertEquals(2, options.size());
        assertEquals("P32", options.get(0).lessonTitle());
        assertEquals(1_120, options.get(0).seconds());
        assertEquals("项目 A", options.get(0).origin());
        assertEquals("P30", options.get(1).lessonTitle());
        assertEquals(310, options.get(1).seconds());
        assertEquals(1_120, core.course(VIDEO).lesson(VIDEO + ":32").seconds(), "the resume lesson is not silently overwritten");

        core.resolveResumeChoice(VIDEO, VIDEO + ":30", 310);
        core.flush().get();
        CourseLibraryCore reopened = open();
        assertTrue(reopened.resumeChoices().isEmpty());
        assertEquals(VIDEO + ":30", reopened.course(VIDEO).resumeLessonId());
        assertEquals(310, reopened.course(VIDEO).lesson(VIDEO + ":30").seconds());

        // After real playback, an old workspace cannot create a new question.
        reopened.recordResume(VIDEO, VIDEO + ":30", 600);
        reopened.migrateLegacy("c", "C", legacy(VIDEO + ":1", lesson(1, 50, false, "", "", List.of(), ""))).get();
        assertTrue(reopened.resumeChoices().isEmpty());
        assertEquals(VIDEO + ":30", reopened.course(VIDEO).resumeLessonId());
    }

    @Test
    void removedCoursesAreNotResurrectedByOldWorkspaces() throws Exception {
        CourseLibraryCore core = open();
        core.migrateLegacy("a", "A", legacy(VIDEO + ":1", lesson(1, 30, true, "笔记", "", turns("A", 1), "src/A.java"))).get();
        assertTrue(core.remove(VIDEO));
        core.flush().get();
        assertFalse(Files.exists(root.resolve(CourseIds.courseKey(VIDEO))));
        long deletedAt = core.deletedAt(VIDEO);
        assertTrue(deletedAt > 0);

        // Another never-migrated workspace with the same course, and project A reopened from a backup.
        var other = core.migrateLegacy("c", "C", legacy(VIDEO + ":1", lesson(1, 99, true, "旧", "", List.of(), ""))).get();
        assertEquals(CourseLibraryCore.MigrationStatus.MIGRATED, other.status());
        assertEquals(java.util.Set.of(VIDEO), other.skippedDeleted());
        assertEquals(CourseLibraryCore.MigrationStatus.ALREADY_DONE,
                core.migrateLegacy("a", "A", legacy(VIDEO + ":1", lesson(1, 30, true, "笔记", "", List.of(), ""))).get().status());
        assertNull(core.course(VIDEO));
        assertNull(open().course(VIDEO));

        // Re-importing starts clean.
        clock.addAndGet(10);
        var again = core.importCourse(parts(VIDEO, "Java", 1));
        assertEquals(0, again.lessons().get(0).seconds());
        assertFalse(again.lessons().get(0).watched());
        assertEquals("", core.content(VIDEO, VIDEO + ":1").get().notes());
    }

    @Test
    void identicalNotesRetryWritesTheFailedRevision() throws Exception {
        CourseLibraryCore core = open();
        String lessonId = VIDEO + ":1";
        core.importCourse(parts(VIDEO, "Java", 1));
        core.content(VIDEO, lessonId).get();
        Path notes = new CourseStore(root).lessonFile(VIDEO, lessonId, CourseStore.NOTES);
        Path blocker = Files.createDirectories(notes.resolve("blocker"));

        var failed = core.updateNotes(VIDEO, lessonId, "数组练习").get();
        assertThrows(ExecutionException.class, () -> failed.durable().get(5, TimeUnit.SECONDS));
        Files.delete(blocker);
        Files.delete(notes);
        var retry = core.updateNotes(VIDEO, lessonId, "数组练习").get();
        retry.durable().get(5, TimeUnit.SECONDS);
        assertEquals(failed.snapshot().revision(), retry.snapshot().revision());
        assertEquals("数组练习", open().content(VIDEO, lessonId).get().notes());
    }

    @Test
    void reopeningAnOldProjectInTheSameIdeRetriesAllUnwrittenMaterial() throws Exception {
        CourseLibraryCore core = open();
        String lessonId = VIDEO + ":1";
        core.importCourse(parts(VIDEO, "Java", 1));
        core.content(VIDEO, lessonId).get();
        // The first file (notes) succeeds; block the following subtitles file.
        Path subtitles = new CourseStore(root).lessonFile(VIDEO, lessonId, CourseStore.SUBTITLES);
        Path blocker = Files.createDirectories(subtitles.resolve("blocker"));
        var data = legacy(lessonId, lesson(1, 30, true, "笔记", "字幕", turns("A", 3), ""));
        assertEquals(CourseLibraryCore.MigrationStatus.FAILED, core.migrateLegacy("a", "A", data).get().status());
        assertFalse(core.isMigrated("a"));

        Files.delete(blocker);
        Files.delete(subtitles);
        assertEquals(CourseLibraryCore.MigrationStatus.MIGRATED, core.migrateLegacy("a", "A", data).get().status());
        var restarted = open();
        assertTrue(restarted.isMigrated("a"));
        var saved = restarted.content(VIDEO, lessonId).get();
        assertEquals("笔记", saved.notes());
        assertEquals("字幕", saved.subtitles());
        assertEquals(3, saved.conversation().size());
    }

    @Test
    void failedMigrationKeepsNoJournalAndRetriesWithoutDuplicates() throws Exception {
        CourseLibraryCore core = open();
        core.flush().get();
        // Make the catalogue replacement fail after content was written.
        Path catalog = root.resolve("catalog.json");
        Files.deleteIfExists(catalog);
        Files.createDirectories(catalog.resolve("blocker"));
        Snapshot data = legacy(VIDEO + ":1", lesson(1, 30, true, "笔记", "", turns("A", 3), ""));
        var failed = core.migrateLegacy("a", "A", data).get(5, TimeUnit.SECONDS);
        assertEquals(CourseLibraryCore.MigrationStatus.FAILED, failed.status());
        assertFalse(core.isMigrated("a"));
        assertFalse(errors.isEmpty());

        Files.delete(catalog.resolve("blocker"));
        Files.delete(catalog);
        CourseLibraryCore restarted = open();
        assertFalse(restarted.isMigrated("a"));
        var retried = restarted.migrateLegacy("a", "A", data).get(5, TimeUnit.SECONDS);
        assertEquals(CourseLibraryCore.MigrationStatus.MIGRATED, retried.status());
        assertEquals(3, restarted.content(VIDEO, VIDEO + ":1").get().conversation().size());
        assertTrue(open().isMigrated("a"));
    }

    @Test
    void concurrentMigrationsFromSeveralProjectsAreSerialised() throws Exception {
        CourseLibraryCore core = open();
        List<java.util.concurrent.CompletableFuture<CourseLibraryCore.MigrationResult>> runs = new ArrayList<>();
        ExecutorService callers = Executors.newFixedThreadPool(4);
        executors.add(callers);
        for (int i = 0; i < 8; i++) {
            int n = i;
            runs.add(java.util.concurrent.CompletableFuture.supplyAsync(() -> core.migrateLegacy("p" + n, "P" + n,
                    legacy(VIDEO + ":1", lesson(1, n, n % 2 == 0, "", "", turns("P" + n, 2), ""))).join(), callers));
        }
        for (var run : runs) assertEquals(CourseLibraryCore.MigrationStatus.MIGRATED, run.get(10, TimeUnit.SECONDS).status());
        CourseLibraryCore reopened = open();
        for (int i = 0; i < 8; i++) assertTrue(reopened.isMigrated("p" + i));
        assertEquals(16, reopened.content(VIDEO, VIDEO + ":1").get().conversation().size());
        assertTrue(reopened.course(VIDEO).lesson(VIDEO + ":1").watched());
    }

    @Test
    void unreadableCatalogueIsKeptAsideInsteadOfOverwritten() throws Exception {
        Files.createDirectories(root);
        Files.writeString(root.resolve("catalog.json"), "{not json", StandardCharsets.UTF_8);
        CourseLibraryCore core = open();
        assertTrue(core.courses().isEmpty());
        try (Stream<Path> files = Files.list(root)) {
            assertTrue(files.anyMatch(path -> path.getFileName().toString().startsWith("catalog.json.unreadable-")));
        }
        assertFalse(errors.isEmpty());
    }

    @Test
    void lateWritesForARemovedLessonAreRejected() throws Exception {
        CourseLibraryCore core = open();
        core.importCourse(parts(VIDEO, "Java", 1));
        core.content(VIDEO, VIDEO + ":1").get();
        core.remove(VIDEO);
        var late = core.appendExchange(VIDEO, VIDEO + ":1", "q", "a", "项目 A");
        assertThrows(Exception.class, late::get);
        assertNotNull(core.tombstones().get(VIDEO));
    }

    @Test
    void lessonContentCacheIsBoundedAndReloadsEvictedLessonsFromDisk() throws Exception {
        CourseLibraryCore core = open();
        int total = CourseLibraryCore.MAX_CACHED_CONTENTS + 10;
        core.importCourse(parts(VIDEO, "大课程", total));
        for (int i = 1; i <= total; i++) {
            core.updateNotes(VIDEO, VIDEO + ":" + i, "note-" + i).get(5, TimeUnit.SECONDS)
                    .durable().get(5, TimeUnit.SECONDS);
        }
        assertTrue(core.cachedContentCount() <= CourseLibraryCore.MAX_CACHED_CONTENTS,
                "clean cache entries should stay bounded: " + core.cachedContentCount());
        // An evicted early lesson reloads transparently from disk without losing data.
        assertEquals("note-1", core.content(VIDEO, VIDEO + ":1").get(5, TimeUnit.SECONDS).notes());
        assertTrue(core.cachedContentCount() <= CourseLibraryCore.MAX_CACHED_CONTENTS);
    }

    @Test
    void readNotesOnlyReadsDiskNotesWithoutThrashingActiveLessonCache() throws Exception {
        CourseLibraryCore core = open();
        int total = CourseLibraryCore.MAX_CACHED_CONTENTS + 6;
        core.importCourse(parts(VIDEO, "导出测试课", total));
        List<String> lessonIds = new ArrayList<>();
        for (int i = 1; i <= total; i++) {
            String lessonId = VIDEO + ":" + i;
            lessonIds.add(lessonId);
            core.updateNotes(VIDEO, lessonId, "导出笔记-" + i).get(5, TimeUnit.SECONDS)
                    .durable().get(5, TimeUnit.SECONDS);
        }
        CourseLibraryCore reopened = open();
        assertEquals(0, reopened.cachedContentCount());
        reopened.content(VIDEO, VIDEO + ":1").get(5, TimeUnit.SECONDS);
        assertEquals(1, reopened.cachedContentCount());

        var notes = reopened.readNotesOnly(VIDEO, lessonIds).get(5, TimeUnit.SECONDS);
        assertEquals(total, notes.size());
        assertEquals("导出笔记-1", notes.get(VIDEO + ":1"));
        assertEquals("导出笔记-" + total, notes.get(VIDEO + ":" + total));
        assertEquals(1, reopened.cachedContentCount(), "export read must not inflate or evict the active LRU cache");
    }
}
