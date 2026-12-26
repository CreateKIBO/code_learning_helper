package com.codementor.course;

import com.codementor.course.CourseData.Catalog;
import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.CourseChoice;
import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.CourseData.ResumeChoice;
import com.codementor.course.CourseData.ResumeChoiceView;
import com.codementor.course.CourseData.ResumeOptionView;
import com.codementor.course.CourseData.Tombstone;
import com.codementor.course.LessonContent.Kind;
import com.codementor.course.LessonContent.Snapshot;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Application-wide course library without IntelliJ dependencies.
 *
 * <p>Threading: public methods may be called from any thread. In-memory state is guarded by one lock;
 * all disk reads and writes run on {@code io}, a single-threaded FIFO executor, and every write is
 * enqueued while the lock is held so the queue order equals the order in which changes were accepted.
 * Listener callbacks are delivered through {@code notifier} (the EDT inside the IDE).
 *
 * <p>Per-lesson content, question memory, handouts, learning points and pre-1.6 workspace migration are
 * delegated to cohesive package-private stores sharing the same lock and storage executor.
 */
public final class CourseLibraryCore {
    public enum MigrationStatus { MIGRATED, ALREADY_DONE, FAILED }

    public record MigrationResult(MigrationStatus status, Set<String> courseIds, Set<String> skippedDeleted,
                                  Map<String, String> renamed, Throwable error) {}

    public interface Listener {
        default void catalogChanged() {}

        default void contentChanged(Snapshot snapshot) {}

        /** The question memory of {@code courseId} was read, rebuilt or gained a question. */
        default void memoryChanged(String courseId) {}

        /** The handouts of {@code courseId} were read, added, refreshed, rebound or removed. */
        default void handoutsChanged(String courseId) {}

        /** Learning points of a lesson of {@code courseId} were generated and stored. */
        default void handoutPointsChanged(String courseId) {}
    }

    /** A notes/material change accepted in memory; {@code durable} completes after the files are replaced. */
    public record Accepted(Snapshot snapshot, CompletableFuture<Snapshot> durable) {}

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    /** Keeps hot lessons in memory while bounding subtitle/note heap usage across large courses. */
    static final int MAX_CACHED_CONTENTS = 24;
    /** Courses whose question memory stays in memory; each holds at most {@link CourseQuestionMemory#MAX_ENTRIES}. */
    static final int MAX_CACHED_MEMORIES = 8;

    private final Object lock = new Object();
    private final CourseStore store;
    private final Executor io;
    private final Executor notifier;
    private final LongSupplier clock;
    private final Consumer<Throwable> errors;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> loaded = new CompletableFuture<>();
    private final CourseHandouts handouts;
    private final CourseHandoutPoints handoutPoints;
    private final LessonContentStore contentStore;
    private final CourseQuestionMemoryStore questionMemoryStore;
    private final LegacyCourseMigrator legacyMigrator;
    private final AtomicBoolean catalogNotifyScheduled = new AtomicBoolean();

    // Guarded by lock.
    private Catalog catalog = new Catalog();
    private long sequence;
    private long latestCatalogSequence;
    /** Set when the last catalogue write failed; {@link #flush} writes it again. */
    private boolean catalogUnsaved;
    private long removals;

    public CourseLibraryCore(Path root, Executor io, Executor notifier, LongSupplier clock, Consumer<Throwable> errors) {
        this(new CourseStore(root), io, notifier, clock, errors);
    }

    CourseLibraryCore(CourseStore store, Executor io, Executor notifier, LongSupplier clock, Consumer<Throwable> errors) {
        this.store = store;
        this.io = io;
        this.notifier = notifier;
        this.clock = clock;
        this.errors = errors;
        this.handouts = new CourseHandouts(this);
        this.handoutPoints = new CourseHandoutPoints(this);
        this.contentStore = new LessonContentStore(this, GSON);
        this.questionMemoryStore = new CourseQuestionMemoryStore(this, contentStore, GSON);
        this.legacyMigrator = new LegacyCourseMigrator(this, contentStore, questionMemoryStore, GSON);
    }

    /** Course handouts: imported, sliced lecture material shared like the rest of the course. */
    public CourseHandouts handouts() { return handouts; }

    public CourseHandoutPoints handoutPoints() { return handoutPoints; }

    // ------------------------------------------------------------------ package-private hooks for collaborating stores

    Object lock() { return lock; }

    CourseStore store() { return store; }

    Executor io() { return io; }

    Consumer<Throwable> errors() { return errors; }

    long now() { return clock.getAsLong(); }

    /** Must hold the lock. */
    long nextSequenceLocked() { return ++sequence; }

    /** Must hold the lock. */
    long advanceCatalogSequenceLocked() {
        long seq = ++sequence;
        latestCatalogSequence = seq;
        return seq;
    }

    /** Must hold the lock. */
    Catalog catalogLocked() { return catalog; }

    /** Must hold the lock. */
    boolean hasCourseLocked(String courseId) { return find(courseId) != null; }

    /** Must hold the lock. */
    Course findCourseLocked(String courseId) { return find(courseId); }

    /** Must hold the lock. */
    Course findCourseWithAliasLocked(String courseId) { return findWithAlias(courseId); }

    /** Must hold the lock. */
    boolean isTombstonedLocked(String courseId) {
        for (Tombstone tombstone : catalog.tombstones) if (tombstone.courseId.equals(courseId)) return true;
        return false;
    }

    /** Must hold the lock. */
    long removalsLocked() { return removals; }

    /** Must hold the lock. Lesson IDs of the course in order, empty when it is gone. */
    List<String> lessonIdsLocked(String courseId) {
        Course course = find(courseId);
        if (course == null) return List.of();
        List<String> ids = new ArrayList<>(course.lessons.size());
        for (Lesson lesson : course.lessons) ids.add(lesson.id());
        return ids;
    }

    /** Must hold the lock. Direct lookup of one lesson's handout fingerprint without rebuilding CourseView. */
    String handoutHashLocked(String courseId, String lessonId) {
        Course course = find(courseId);
        Lesson lesson = course == null ? null : course.lesson(lessonId);
        return lesson == null || lesson.handoutHash == null ? "" : lesson.handoutHash;
    }

    /** Must hold the lock. Direct lookup of one lesson's title without rebuilding CourseView. */
    String lessonTitleLocked(String courseId, String lessonId) {
        Course course = find(courseId);
        Lesson lesson = course == null ? null : course.lesson(lessonId);
        return lesson == null ? null : lesson.title;
    }

    @FunctionalInterface
    interface StorageTask<T> {
        T run() throws Exception;
    }

    <T> CompletableFuture<T> onStorage(StorageTask<T> task) {
        return onStorage(new CompletableFuture<>(), task);
    }

    <T> CompletableFuture<T> onStorage(CompletableFuture<T> future, StorageTask<T> task) {
        io.execute(() -> {
            if (future.isCancelled()) return;
            try {
                future.complete(task.run());
            } catch (IllegalArgumentException | IllegalStateException refused) {
                future.completeExceptionally(refused);
            } catch (Throwable error) {
                errors.accept(error);
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    /** Must hold the lock. Marks the catalogue modified and schedules coalesced persistence + listener delivery. */
    void markCatalogDirtyLocked() {
        writeCatalog();
        fireCatalog();
    }

    /**
     * Must hold the lock. Stores each lesson's handout fingerprint ({@code ""} for lessons absent from
     * {@code hashes}); one catalogue write when anything changed, so exercise reports see the new material.
     */
    void setHandoutHashesLocked(String courseId, Map<String, String> hashes) {
        Course course = find(courseId);
        if (course == null) return;
        boolean changed = false;
        for (Lesson lesson : course.lessons) {
            String hash = hashes.getOrDefault(lesson.id(), "");
            if (!hash.equals(lesson.handoutHash)) {
                lesson.handoutHash = hash;
                changed = true;
            }
        }
        if (changed) markCatalogDirtyLocked();
    }

    void fireCatalog() {
        if (!catalogNotifyScheduled.compareAndSet(false, true)) return;
        notifier.execute(() -> {
            catalogNotifyScheduled.set(false);
            listeners.forEach(Listener::catalogChanged);
        });
    }

    void fireContent(Snapshot snapshot) {
        notifier.execute(() -> listeners.forEach(listener -> listener.contentChanged(snapshot)));
    }

    void fireMemory(String courseId) {
        notifier.execute(() -> listeners.forEach(listener -> listener.memoryChanged(courseId)));
    }

    void fireHandouts(String courseId) {
        notifier.execute(() -> listeners.forEach(listener -> listener.handoutsChanged(courseId)));
    }

    void firePoints(String courseId) {
        notifier.execute(() -> listeners.forEach(listener -> listener.handoutPointsChanged(courseId)));
    }

    public Path root() { return store.root(); }

    // ------------------------------------------------------------------ loading and listeners

    public CompletableFuture<Void> load() {
        io.execute(() -> {
            try {
                Catalog read = readCatalog();
                synchronized (lock) {
                    catalog = read;
                }
                loaded.complete(null);
                fireCatalog();
            } catch (Throwable error) {
                loaded.completeExceptionally(error);
                errors.accept(error);
            }
        });
        return loaded;
    }

    public CompletableFuture<Void> whenLoaded() { return loaded; }

    public boolean isLoaded() { return loaded.isDone() && !loaded.isCompletedExceptionally(); }

    private Catalog readCatalog() throws IOException {
        Path file = store.catalog();
        String text = store.read(file);
        if (text == null) return new Catalog();
        try {
            Catalog parsed = GSON.fromJson(text, Catalog.class);
            if (parsed == null) throw new JsonParseException("empty");
            parsed.normalize();
            return parsed;
        } catch (JsonParseException | IllegalStateException error) {
            // Never overwrite the only copy: keep it next to a fresh catalogue for manual recovery.
            Path kept = store.quarantine(file);
            errors.accept(new IOException("Course catalogue was unreadable and was moved to " + kept.getFileName(), error));
            return new Catalog();
        }
    }

    public void addListener(Listener listener) { listeners.add(listener); }

    public void removeListener(Listener listener) { listeners.remove(listener); }

    /**
     * Completes after every write accepted before this call has finished. Writes that failed earlier (for
     * example a file briefly locked on Windows) are attempted once more first, so the shutdown flush does
     * not leave accepted notes, conversations or progress only in memory.
     */
    public CompletableFuture<Void> flush() {
        CompletableFuture<Void> done = new CompletableFuture<>();
        io.execute(() -> {
            try {
                rewriteUnsaved();
            } catch (Throwable error) {
                errors.accept(error);
            }
            done.complete(null);
        });
        return done;
    }

    /** Storage thread only. Rewrites content still marked unsaved and a catalogue whose last write failed. */
    private void rewriteUnsaved() {
        List<LessonContentStore.PendingWrite> pending;
        Catalog catalogSnapshot = null;
        long catalogSeq = 0;
        List<String> memoryPending;
        synchronized (lock) {
            pending = contentStore.collectUnsavedLocked();
            if (catalogUnsaved) {
                catalogSnapshot = catalog.copyForWrite();
                catalogSeq = advanceCatalogSequenceLocked();
            }
            memoryPending = questionMemoryStore.collectUnsavedLocked();
        }
        for (String courseId : memoryPending) questionMemoryStore.writeMemoryNow(courseId);
        contentStore.writePending(pending);
        if (catalogSnapshot != null) {
            String catalogJson = GSON.toJson(catalogSnapshot);
            try {
                store.write(store.catalog(), catalogJson, catalogSeq);
                synchronized (lock) {
                    if (catalogSeq == latestCatalogSequence) catalogUnsaved = false;
                }
            } catch (Throwable error) {
                errors.accept(error);
            }
        }
    }

    // ------------------------------------------------------------------ catalogue reads

    public List<CourseChoice> courseChoices() {
        synchronized (lock) {
            return catalog.courses.stream().map(course -> new CourseChoice(course.id, course.title)).toList();
        }
    }

    public List<CourseView> courses() {
        synchronized (lock) {
            return catalog.courses.stream().map(CourseView::of).toList();
        }
    }

    public CourseView course(String courseId) {
        synchronized (lock) {
            Course course = find(courseId);
            return course == null ? null : CourseView.of(course);
        }
    }

    /** Resolves a current ID or an alias recorded by migration. */
    public String canonicalId(String courseId) {
        synchronized (lock) {
            Course course = findWithAlias(courseId);
            return course == null ? null : course.id;
        }
    }

    public long deletedAt(String courseId) {
        synchronized (lock) {
            for (Tombstone tombstone : catalog.tombstones) {
                if (tombstone.courseId.equals(courseId)) return tombstone.deletedAt;
            }
            return 0;
        }
    }

    public Map<String, Long> tombstones() {
        synchronized (lock) {
            Map<String, Long> result = new HashMap<>();
            for (Tombstone tombstone : catalog.tombstones) result.put(tombstone.courseId, tombstone.deletedAt);
            return result;
        }
    }

    public boolean isMigrated(String projectKey) {
        synchronized (lock) {
            return catalog.migrations.stream().anyMatch(item -> item.projectKey.equals(projectKey));
        }
    }

    public List<ResumeChoiceView> resumeChoices() {
        synchronized (lock) {
            List<ResumeChoiceView> result = new ArrayList<>();
            for (ResumeChoice choice : catalog.resumeChoices) {
                Course course = find(choice.courseId);
                if (course == null || choice.options.size() < 2) continue;
                result.add(new ResumeChoiceView(course.id, course.title, choice.options.stream()
                        .map(option -> new ResumeOptionView(option.lessonId, option.lessonTitle, option.seconds, option.origin))
                        .toList()));
            }
            return result;
        }
    }

    private Course find(String courseId) {
        for (Course course : catalog.courses) if (course.id.equals(courseId)) return course;
        return null;
    }

    private Course findWithAlias(String courseId) {
        Course course = find(courseId);
        if (course != null) return course;
        for (Course item : catalog.courses) if (item.aliases.contains(courseId)) return item;
        return null;
    }

    // ------------------------------------------------------------------ catalogue mutations

    /**
     * Adds a course or refreshes one with the same identity, keeping local progress and lessons that the
     * source no longer lists. A manual course whose ID is taken by a renamed course gets a new ID, so two
     * unrelated courses never merge because one of them happens to share the other's former title.
     */
    public CourseView importCourse(Course imported) {
        if (imported.id == null || imported.id.isBlank() || imported.lessons.isEmpty()) {
            throw new IllegalArgumentException("课程目录为空。");
        }
        synchronized (lock) {
            requireLoaded();
            imported.normalize();
            Course existing = findWithAlias(imported.id);
            if (existing != null && CourseIds.isManual(imported.id) && existing.customTitle
                    && !existing.title.equals(imported.title)) {
                imported.id = imported.id + "#" + UUID.randomUUID().toString().substring(0, 8);
                existing = null;
            }
            Course result;
            if (existing == null) {
                result = imported;
                if (result.resumeLesson.isBlank() || result.lesson(result.resumeLesson) == null) result.resumeLesson = "";
                result.resumeFromLegacy = false;
                catalog.courses.add(result);
            } else {
                refresh(existing, imported);
                result = existing;
            }
            markCatalogDirtyLocked();
            return CourseView.of(result);
        }
    }

    private static void refresh(Course existing, Course imported) {
        Map<String, Lesson> byId = new LinkedHashMap<>();
        for (Lesson lesson : existing.lessons) byId.put(lesson.id(), lesson);
        List<Lesson> merged = new ArrayList<>();
        for (Lesson lesson : imported.lessons) {
            Lesson previous = byId.remove(lesson.id());
            if (previous == null) {
                merged.add(lesson);
            } else {
                if (!lesson.title.isBlank()) previous.title = lesson.title;
                if (lesson.cid > 0) previous.cid = lesson.cid;
                if (!lesson.localPath.isBlank()) previous.localPath = lesson.localPath;
                // A subtitle the learner picked explicitly wins over the sibling file a rescan finds.
                if (previous.subtitlePath.isBlank() && !lesson.subtitlePath.isBlank()) {
                    previous.subtitlePath = lesson.subtitlePath;
                }
                merged.add(previous);
            }
        }
        // A removed or unavailable video can still have useful local learning records.
        merged.addAll(byId.values());
        existing.lessons = merged;
        if (!imported.sourceRoot.isBlank()) {
            existing.sourceRoot = imported.sourceRoot;
            existing.recursive = imported.recursive;
        }
        if (!existing.customTitle && !imported.title.isBlank()) existing.title = imported.title;
        if (existing.resumeLesson.isBlank() && !imported.resumeLesson.isBlank()) existing.resumeLesson = imported.resumeLesson;
    }

    public void rename(String courseId, String title) {
        String clean = title == null ? "" : title.strip();
        if (clean.isEmpty() || clean.length() > 150) throw new IllegalArgumentException("请输入 1 至 150 字的课程名称。");
        mutateCatalog(courseId, course -> {
            course.title = clean;
            course.customTitle = true;
            return true;
        });
    }

    /**
     * Removes the course with its progress, notes, subtitles and conversations. A tombstone keeps older
     * workspaces from bringing it back during migration and lets projects drop their exercise records.
     */
    public boolean remove(String courseId) {
        synchronized (lock) {
            requireLoaded();
            Course course = find(courseId);
            if (course == null) return false;
            catalog.courses.remove(course);
            catalog.resumeChoices.removeIf(choice -> choice.courseId.equals(courseId));
            long now = clock.getAsLong();
            for (String id : idsOf(course)) {
                catalog.tombstones.removeIf(item -> item.courseId.equals(id));
                catalog.tombstones.add(new Tombstone(id, now));
            }
            contentStore.forgetCourseLocked(courseId);
            questionMemoryStore.forgetCourseLocked(courseId);
            handouts.forgetLocked(courseId);
            handoutPoints.forgetLocked(courseId);
            removals++;
            writeCatalog();
            io.execute(() -> {
                try {
                    store.deleteCourse(courseId);
                } catch (IOException error) {
                    errors.accept(error);
                }
            });
            fireCatalog();
            return true;
        }
    }

    private static Set<String> idsOf(Course course) {
        Set<String> ids = new LinkedHashSet<>();
        ids.add(course.id);
        ids.addAll(course.aliases);
        return ids;
    }

    public void setWatched(String courseId, String lessonId, boolean watched) {
        mutateCatalog(courseId, course -> {
            Lesson lesson = course.lesson(lessonId);
            if (lesson == null || lesson.watched == watched) return false;
            lesson.watched = watched;
            return true;
        });
    }

    public int markEarlierWatched(String courseId, String lessonId) {
        int[] count = {0};
        mutateCatalog(courseId, course -> {
            for (Lesson lesson : course.lessons) {
                if (lesson.id().equals(lessonId)) break;
                if (!lesson.watched) {
                    lesson.watched = true;
                    count[0]++;
                }
            }
            return count[0] > 0;
        });
        return count[0];
    }

    public void setCid(String courseId, String lessonId, long cid) {
        if (cid <= 0) return;
        mutateCatalog(courseId, course -> {
            Lesson lesson = course.lesson(lessonId);
            if (lesson == null || lesson.cid == cid) return false;
            lesson.cid = cid;
            return true;
        });
    }

    public void setSubtitlePath(String courseId, String lessonId, String subtitlePath) {
        String clean = subtitlePath == null ? "" : subtitlePath.strip();
        mutateCatalog(courseId, course -> {
            Lesson lesson = course.lesson(lessonId);
            if (lesson == null || clean.equals(lesson.subtitlePath)) return false;
            lesson.subtitlePath = clean;
            return true;
        });
    }

    /** Records the learner's own resume point (manual entry or playback). Newer than any legacy record. */
    public void recordResume(String courseId, String lessonId, int seconds) {
        if (seconds < 0) return;
        mutateCatalog(courseId, course -> {
            Lesson lesson = course.lesson(lessonId);
            if (lesson == null) return false;
            boolean changed = lesson.seconds != seconds || !course.resumeLesson.equals(lessonId) || course.resumeFromLegacy;
            lesson.seconds = seconds;
            course.resumeLesson = lessonId;
            course.resumeFromLegacy = false;
            course.resumeOrigin = "";
            // Playing on resolves a pending legacy choice in favour of the newer position.
            changed |= catalog.resumeChoices.removeIf(choice -> choice.courseId.equals(courseId));
            return changed;
        });
    }

    public void resolveResumeChoice(String courseId, String lessonId, int seconds) {
        mutateCatalog(courseId, course -> {
            Lesson lesson = course.lesson(lessonId);
            if (lesson != null) {
                lesson.seconds = Math.max(0, seconds);
                course.resumeLesson = lessonId;
            }
            course.resumeFromLegacy = false;
            catalog.resumeChoices.removeIf(choice -> choice.courseId.equals(courseId));
            return true;
        });
    }

    private void mutateCatalog(String courseId, Predicate<Course> change) {
        synchronized (lock) {
            requireLoaded();
            Course course = find(courseId);
            if (course == null) throw new IllegalStateException("课程已被移除。");
            if (!change.test(course)) return;
            markCatalogDirtyLocked();
        }
    }

    private void requireLoaded() {
        if (!isLoaded()) throw new IllegalStateException("课程库仍在加载。");
    }

    /** Must hold the lock: marks the latest catalogue revision and schedules one coalesced disk write. */
    private void writeCatalog() {
        long seq = advanceCatalogSequenceLocked();
        io.execute(() -> flushCatalogIfLatest(seq));
    }

    private void flushCatalogIfLatest(long seq) {
        Catalog snapshot;
        long writeSeq;
        synchronized (lock) {
            if (seq < latestCatalogSequence) return;
            snapshot = catalog.copyForWrite();
            writeSeq = latestCatalogSequence;
        }
        String json = GSON.toJson(snapshot);
        try {
            store.write(store.catalog(), json, writeSeq);
            synchronized (lock) {
                if (writeSeq == latestCatalogSequence) catalogUnsaved = false;
            }
        } catch (Throwable error) {
            synchronized (lock) {
                catalogUnsaved = true;
            }
            errors.accept(error);
        }
    }

    int cachedContentCount() {
        return contentStore.cachedCount();
    }

    // ------------------------------------------------------------------ delegated lesson content

    public Snapshot cachedContent(String courseId, String lessonId) {
        return contentStore.cachedContent(courseId, lessonId);
    }

    public CompletableFuture<Snapshot> content(String courseId, String lessonId) {
        return contentStore.content(courseId, lessonId);
    }

    /** Reads only notes for export without loading subtitles/conversations or evicting the active 24-lesson LRU. */
    public CompletableFuture<Map<String, String>> readNotesOnly(String courseId, List<String> lessonIds) {
        return contentStore.readNotesOnly(courseId, lessonIds);
    }

    public CompletableFuture<Accepted> updateNotes(String courseId, String lessonId, String text) {
        return contentStore.updateNotes(courseId, lessonId, text);
    }

    public CompletableFuture<Accepted> updateSubtitles(String courseId, String lessonId, String text) {
        return contentStore.updateSubtitles(courseId, lessonId, text);
    }

    public CompletableFuture<Accepted> appendExchange(String courseId, String lessonId, String question,
                                                       String answer, String origin) {
        return contentStore.appendExchange(courseId, lessonId, question, answer, origin, questionMemoryStore);
    }

    public CompletableFuture<Accepted> adoptAlternate(String courseId, String lessonId, Kind kind, String origin, String text) {
        return contentStore.adoptAlternate(courseId, lessonId, kind, origin, text);
    }

    public CompletableFuture<Accepted> dismissAlternate(String courseId, String lessonId, Kind kind, String origin, String text) {
        return contentStore.dismissAlternate(courseId, lessonId, kind, origin, text);
    }

    // ------------------------------------------------------------------ delegated course question memory

    public CourseQuestionMemory.View cachedQuestionMemory(String courseId) {
        return questionMemoryStore.cachedQuestionMemory(courseId);
    }

    public CompletableFuture<CourseQuestionMemory.View> questionMemory(String courseId) {
        return questionMemoryStore.questionMemory(courseId);
    }

    public CompletableFuture<CourseQuestionMemory.View> rebuildQuestionMemory(String courseId) {
        return questionMemoryStore.rebuildQuestionMemory(courseId);
    }

    // ------------------------------------------------------------------ delegated legacy migration

    public CompletableFuture<MigrationResult> migrateLegacy(String projectKey, String projectName,
                                                            LegacyCourseLibrary.Snapshot legacy) {
        return legacyMigrator.migrate(projectKey, projectName, legacy);
    }
}
