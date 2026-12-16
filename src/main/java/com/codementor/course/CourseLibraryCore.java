package com.codementor.course;

import com.codementor.course.CourseData.Catalog;
import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.CourseChoice;
import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.CourseData.Migration;
import com.codementor.course.CourseData.ResumeChoice;
import com.codementor.course.CourseData.ResumeChoiceView;
import com.codementor.course.CourseData.ResumeOption;
import com.codementor.course.CourseData.ResumeOptionView;
import com.codementor.course.CourseData.Tombstone;
import com.codementor.course.LegacyCourseLibrary.SnapshotCourse;
import com.codementor.course.LegacyCourseLibrary.SnapshotExchange;
import com.codementor.course.LegacyCourseLibrary.SnapshotLesson;
import com.codementor.course.LessonContent.Alternate;
import com.codementor.course.LessonContent.Exchange;
import com.codementor.course.LessonContent.Kind;
import com.codementor.course.LessonContent.Part;
import com.codementor.course.LessonContent.Snapshot;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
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

/**
 * Application-wide course library without IntelliJ dependencies.
 *
 * <p>Threading: public methods may be called from any thread. In-memory state is guarded by one lock;
 * all disk reads and writes run on {@code io}, a single-threaded FIFO executor, and every write is
 * enqueued while the lock is held so the queue order equals the order in which changes were accepted.
 * Listener callbacks are delivered through {@code notifier} (the EDT inside the IDE).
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
    private final Map<String, LessonContent> contents = new LinkedHashMap<>(32, 0.75f, true);
    private final Map<String, CompletableFuture<Snapshot>> loading = new HashMap<>();
    private final AtomicBoolean catalogNotifyScheduled = new AtomicBoolean();
    /** Question memory per course ID. Guarded by lock. */
    private final Map<String, CourseQuestionMemory.Data> memories = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, CompletableFuture<CourseQuestionMemory.View>> memoryLoading = new HashMap<>();
    /** Courses whose memory file is behind the memory held here (a write failed); {@link #flush} retries. */
    private final Set<String> memoryUnsaved = new HashSet<>();

    // Guarded by lock.
    private Catalog catalog = new Catalog();
    private long sequence;
    private long latestCatalogSequence;
    /** Set when the last catalogue write failed; {@link #flush} writes it again. */
    private boolean catalogUnsaved;
    private long removals;
    /** Questions appended in this session; a rebuild that raced one reads the conversations again. */
    private long questionsAsked;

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
    }

    /** Course handouts: imported, sliced lecture material shared like the rest of the course. */
    public CourseHandouts handouts() { return handouts; }

    public CourseHandoutPoints handoutPoints() { return handoutPoints; }

    // ------------------------------------------------------------------ hooks for CourseHandouts (same storage thread and lock)

    Object lock() { return lock; }

    CourseStore store() { return store; }

    Executor io() { return io; }

    Consumer<Throwable> errors() { return errors; }

    long now() { return clock.getAsLong(); }

    /** Must hold the lock. */
    long nextSequenceLocked() { return ++sequence; }

    /** Must hold the lock. */
    boolean hasCourseLocked(String courseId) { return find(courseId) != null; }

    /** Must hold the lock. */
    long removalsLocked() { return removals; }

    /** Must hold the lock. Lesson IDs of the course in order, empty when it is gone. */
    List<String> lessonIdsLocked(String courseId) {
        Course course = find(courseId);
        if (course == null) return List.of();
        List<String> ids = new ArrayList<>();
        for (Lesson lesson : course.lessons) ids.add(lesson.id());
        return ids;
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
        if (changed) {
            writeCatalog();
            fireCatalog();
        }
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

    private void fireCatalog() {
        if (!catalogNotifyScheduled.compareAndSet(false, true)) return;
        notifier.execute(() -> {
            catalogNotifyScheduled.set(false);
            listeners.forEach(Listener::catalogChanged);
        });
    }

    private void fireContent(Snapshot snapshot) {
        notifier.execute(() -> listeners.forEach(listener -> listener.contentChanged(snapshot)));
    }

    /** Completes after every write accepted before this call has finished. */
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
        record Pending(LessonContent content, long revision, Map<Path, String> files, long seq) {}
        List<Pending> pending = new ArrayList<>();
        String catalogJson = null;
        long catalogSeq = 0;
        List<String> memoryPending;
        synchronized (lock) {
            for (var entry : contents.entrySet()) {
                LessonContent content = entry.getValue();
                if (content.unsaved.isEmpty()) continue;
                String[] ids = entry.getKey().split("\u0000", 2);
                if (ids.length != 2 || find(ids[0]) == null) continue;
                pending.add(new Pending(content, content.revision,
                        contentFiles(ids[0], ids[1], content, content.unsaved), ++sequence));
            }
            if (catalogUnsaved) {
                catalogJson = GSON.toJson(catalog);
                catalogSeq = ++sequence;
                latestCatalogSequence = catalogSeq;
            }
            memoryUnsaved.removeIf(courseId -> find(courseId) == null || !memories.containsKey(courseId));
            memoryPending = List.copyOf(memoryUnsaved);
        }
        for (String courseId : memoryPending) writeMemoryNow(courseId);
        for (Pending item : pending) {
            try {
                for (var file : item.files().entrySet()) store.write(file.getKey(), file.getValue(), item.seq());
                synchronized (lock) {
                    if (item.content().revision == item.revision()) item.content().unsaved.clear();
                }
            } catch (Throwable error) {
                errors.accept(error);
            }
        }
        if (catalogJson != null) {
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
            writeCatalog();
            fireCatalog();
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
            String prefix = courseId + "\u0000";
            contents.keySet().removeIf(key -> key.startsWith(prefix));
            // The memory file sits in the course directory and is deleted with it below.
            memories.remove(courseId);
            memoryUnsaved.remove(courseId);
            // Handout slices and their index also live in the course directory.
            handouts.forgetLocked(courseId);
            // So do the learning points (handout-points.json).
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

    private static List<String> idsOf(Course course) {
        List<String> ids = new ArrayList<>();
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
                if (!lesson.watched) lesson.watched = true;
                count[0]++;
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

    private void mutateCatalog(String courseId, java.util.function.Predicate<Course> change) {
        synchronized (lock) {
            requireLoaded();
            Course course = find(courseId);
            if (course == null) throw new IllegalStateException("课程已被移除。");
            if (!change.test(course)) return;
            writeCatalog();
            fireCatalog();
        }
    }

    private void requireLoaded() {
        if (!isLoaded()) throw new IllegalStateException("课程库仍在加载。");
    }

    /** Must hold the lock: marks the latest catalogue revision and schedules one coalesced disk write. */
    private void writeCatalog() {
        long seq = ++sequence;
        latestCatalogSequence = seq;
        io.execute(() -> flushCatalogIfLatest(seq));
    }

    private void flushCatalogIfLatest(long seq) {
        String json;
        long writeSeq;
        synchronized (lock) {
            if (seq < latestCatalogSequence) return;
            json = GSON.toJson(catalog);
            writeSeq = latestCatalogSequence;
        }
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

    /** Must hold the lock: evicts least-recently-used clean entries once above {@link #MAX_CACHED_CONTENTS}. */
    private void evictCleanContentsLocked() {
        if (contents.size() <= MAX_CACHED_CONTENTS) return;
        var it = contents.entrySet().iterator();
        while (contents.size() > MAX_CACHED_CONTENTS && it.hasNext()) {
            if (it.next().getValue().unsaved.isEmpty()) {
                it.remove();
            }
        }
    }

    int cachedContentCount() {
        synchronized (lock) {
            return contents.size();
        }
    }

    // ------------------------------------------------------------------ lesson content

    private static String key(String courseId, String lessonId) {
        return courseId + "\u0000" + lessonId;
    }

    public Snapshot cachedContent(String courseId, String lessonId) {
        synchronized (lock) {
            LessonContent content = contents.get(key(courseId, lessonId));
            return content == null ? null : content.snapshot(courseId, lessonId);
        }
    }

    /** Loads a lesson's material on the storage thread; completes immediately when it is cached. */
    public CompletableFuture<Snapshot> content(String courseId, String lessonId) {
        String key = key(courseId, lessonId);
        synchronized (lock) {
            LessonContent cached = contents.get(key);
            if (cached != null) return CompletableFuture.completedFuture(cached.snapshot(courseId, lessonId));
            CompletableFuture<Snapshot> pending = loading.get(key);
            if (pending != null) return pending;
            CompletableFuture<Snapshot> future = new CompletableFuture<>();
            loading.put(key, future);
            long removalMark = removals;
            io.execute(() -> {
                try {
                    LessonContent read = readContent(courseId, lessonId);
                    Snapshot snapshot;
                    synchronized (lock) {
                        loading.remove(key);
                        LessonContent current = contents.get(key);
                        if (current == null) {
                            current = read;
                            // A course removed while this read waited must not be resurrected by the cache.
                            if (removals == removalMark && find(courseId) != null) {
                                contents.put(key, read);
                                evictCleanContentsLocked();
                            }
                        }
                        snapshot = current.snapshot(courseId, lessonId);
                    }
                    future.complete(snapshot);
                } catch (Throwable error) {
                    synchronized (lock) {
                        loading.remove(key);
                    }
                    future.completeExceptionally(error);
                }
            });
            return future;
        }
    }

    private LessonContent readContent(String courseId, String lessonId) throws IOException {
        LessonContent content = new LessonContent();
        String notes = store.read(store.lessonFile(courseId, lessonId, CourseStore.NOTES));
        String subtitles = store.read(store.lessonFile(courseId, lessonId, CourseStore.SUBTITLES));
        content.notes = notes == null ? "" : notes;
        content.subtitles = subtitles == null ? "" : subtitles;
        Path conversationFile = store.lessonFile(courseId, lessonId, CourseStore.CONVERSATION);
        String conversation = store.read(conversationFile);
        if (conversation != null) {
            try {
                content.conversation = LessonContent.normalizeConversation(
                        GSON.fromJson(conversation, new TypeToken<List<Exchange>>() {}.getType()));
            } catch (JsonParseException | IllegalStateException unreadable) {
                errors.accept(new IOException("Conversation file was unreadable and was moved to "
                        + store.quarantine(conversationFile).getFileName(), unreadable));
            }
        }
        Path versionsFile = store.lessonFile(courseId, lessonId, CourseStore.VERSIONS);
        String versions = store.read(versionsFile);
        if (versions != null) {
            try {
                LessonContent.Versions parsed = GSON.fromJson(versions, LessonContent.Versions.class);
                if (parsed != null) {
                    parsed.normalize();
                    content.versions = parsed;
                }
            } catch (JsonParseException | IllegalStateException unreadable) {
                errors.accept(new IOException("Versions file was unreadable and was moved to "
                        + store.quarantine(versionsFile).getFileName(), unreadable));
            }
        }
        return content;
    }

    public CompletableFuture<Accepted> updateNotes(String courseId, String lessonId, String text) {
        if (text.length() > BilibiliCourseSource.MAX_MATERIAL_CHARS) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "笔记最多可保存 " + BilibiliCourseSource.MAX_MATERIAL_CHARS + " 字。"));
        }
        return mutateContent(courseId, lessonId, content -> {
            if (content.notes.equals(text)) return EnumSet.noneOf(Part.class);
            content.notes = text;
            return EnumSet.of(Part.NOTES);
        });
    }

    public CompletableFuture<Accepted> updateSubtitles(String courseId, String lessonId, String text) {
        return mutateContent(courseId, lessonId, content -> {
            if (content.subtitles.equals(text)) return EnumSet.noneOf(Part.class);
            content.subtitles = text;
            return EnumSet.of(Part.SUBTITLES);
        });
    }

    /**
     * Adds a question and its answer to the lesson's conversation and the same question to the course's
     * question memory. The memory is read first, so the question is counted exactly once.
     */
    public CompletableFuture<Accepted> appendExchange(String courseId, String lessonId, String question,
                                                       String answer, String origin) {
        return questionMemory(courseId).handle((view, error) -> null).thenCompose(ignored ->
                mutateContent(courseId, lessonId, content -> {
                    long at = clock.getAsLong();
                    content.conversation.add(new Exchange(UUID.randomUUID().toString(), question, answer, origin, at));
                    recordQuestionLocked(courseId, lessonId, question, at);
                    return EnumSet.of(Part.CONVERSATION);
                }));
    }

    /** Makes a preserved version current; the replaced text is kept as a version in its place. */
    public CompletableFuture<Accepted> adoptAlternate(String courseId, String lessonId, Kind kind, String origin, String text) {
        return mutateContent(courseId, lessonId, content -> {
            Alternate chosen = findAlternate(content, kind, origin, text);
            if (chosen == null) return EnumSet.noneOf(Part.class);
            content.versions.alternates.remove(chosen);
            long now = clock.getAsLong();
            if (kind == Kind.NOTES) {
                if (!content.notes.isBlank()) {
                    content.versions.alternates.add(new Alternate(Kind.NOTES, labelled(content.versions.notesOrigin), content.notes, now));
                }
                content.notes = chosen.text;
                content.versions.notesOrigin = chosen.origin;
                return EnumSet.of(Part.NOTES, Part.VERSIONS);
            }
            if (!content.subtitles.isBlank()) {
                content.versions.alternates.add(new Alternate(Kind.SUBTITLES, "替换前的字幕", content.subtitles, now));
            }
            content.subtitles = chosen.text;
            return EnumSet.of(Part.SUBTITLES, Part.VERSIONS);
        });
    }

    public CompletableFuture<Accepted> dismissAlternate(String courseId, String lessonId, Kind kind, String origin, String text) {
        return mutateContent(courseId, lessonId, content -> {
            Alternate chosen = findAlternate(content, kind, origin, text);
            if (chosen == null) return EnumSet.noneOf(Part.class);
            content.versions.alternates.remove(chosen);
            return EnumSet.of(Part.VERSIONS);
        });
    }

    private static String labelled(String origin) {
        return origin == null || origin.isBlank() ? "之前的当前版本" : origin;
    }

    private static Alternate findAlternate(LessonContent content, Kind kind, String origin, String text) {
        for (Alternate item : content.versions.alternates) {
            if (item.kind == kind && item.origin.equals(origin) && item.text.equals(text)) return item;
        }
        return null;
    }

    private CompletableFuture<Accepted> mutateContent(String courseId, String lessonId,
                                                      java.util.function.Function<LessonContent, Set<Part>> change) {
        return content(courseId, lessonId).thenApply(ignored -> {
            synchronized (lock) {
                Course course = find(courseId);
                Lesson lesson = course == null ? null : course.lesson(lessonId);
                LessonContent content = contents.get(key(courseId, lessonId));
                if (lesson == null || content == null) throw new IllegalStateException("这一集已从课程库移除。");
                Set<Part> parts = change.apply(content);
                if (!parts.isEmpty()) {
                    content.revision++;
                    content.unsaved.addAll(parts);
                }
                Snapshot snapshot = content.snapshot(courseId, lessonId);
                CompletableFuture<Snapshot> durable = content.unsaved.isEmpty()
                        ? CompletableFuture.completedFuture(snapshot)
                        : writeContent(courseId, lessonId, content).thenApply(done -> snapshot);
                if (parts.isEmpty()) return new Accepted(snapshot, durable);
                if (parts.contains(Part.NOTES) || parts.contains(Part.SUBTITLES)) {
                    String hash = CourseIds.materialHash(content.notes, content.subtitles);
                    if (!hash.equals(lesson.materialHash)) {
                        lesson.materialHash = hash;
                        writeCatalog();
                        fireCatalog();
                    }
                }
                fireContent(snapshot);
                return new Accepted(snapshot, durable);
            }
        });
    }

    /** Must hold the lock. */
    private CompletableFuture<Void> writeContent(String courseId, String lessonId, LessonContent content) {
        Map<Path, String> files = contentFiles(courseId, lessonId, content, content.unsaved);
        long revision = content.revision;
        long seq = ++sequence;
        CompletableFuture<Void> done = new CompletableFuture<>();
        io.execute(() -> {
            try {
                for (var file : files.entrySet()) store.write(file.getKey(), file.getValue(), seq);
                synchronized (lock) {
                    if (content.revision == revision) {
                        content.unsaved.clear();
                        evictCleanContentsLocked();
                    }
                }
                done.complete(null);
            } catch (Throwable error) {
                errors.accept(error);
                done.completeExceptionally(error);
            }
        });
        return done;
    }

    private Map<Path, String> contentFiles(String courseId, String lessonId, LessonContent content, Set<Part> parts) {
        Map<Path, String> files = new LinkedHashMap<>();
        for (Part part : parts) {
            switch (part) {
                case NOTES -> files.put(store.lessonFile(courseId, lessonId, CourseStore.NOTES), content.notes);
                case SUBTITLES -> files.put(store.lessonFile(courseId, lessonId, CourseStore.SUBTITLES), content.subtitles);
                case CONVERSATION -> files.put(store.lessonFile(courseId, lessonId, CourseStore.CONVERSATION),
                        GSON.toJson(content.conversation));
                case VERSIONS -> files.put(store.lessonFile(courseId, lessonId, CourseStore.VERSIONS),
                        GSON.toJson(content.versions));
            }
        }
        return files;
    }

    // ------------------------------------------------------------------ course question memory

    /** The course's question memory if it has been read in this session, otherwise {@code null}. */
    public CourseQuestionMemory.View cachedQuestionMemory(String courseId) {
        synchronized (lock) {
            CourseQuestionMemory.Data data = memories.get(courseId);
            return data == null ? null : CourseQuestionMemory.view(courseId, data);
        }
    }

    /**
     * Reads the course's question memory on the storage thread, building it from the lessons' conversations
     * when the file is missing or unreadable. Completes immediately when it is cached.
     */
    public CompletableFuture<CourseQuestionMemory.View> questionMemory(String courseId) {
        synchronized (lock) {
            CourseQuestionMemory.Data cached = memories.get(courseId);
            if (cached != null) return CompletableFuture.completedFuture(CourseQuestionMemory.view(courseId, cached));
            CompletableFuture<CourseQuestionMemory.View> pending = memoryLoading.get(courseId);
            if (pending != null) return pending;
            if (find(courseId) == null) return CompletableFuture.failedFuture(new IllegalStateException("这门课程已从课程库移除。"));
            CompletableFuture<CourseQuestionMemory.View> future = new CompletableFuture<>();
            memoryLoading.put(courseId, future);
            io.execute(() -> loadMemory(courseId, false, future));
            return future;
        }
    }

    /** Builds the course's question memory again from all of its lessons' conversations. */
    public CompletableFuture<CourseQuestionMemory.View> rebuildQuestionMemory(String courseId) {
        synchronized (lock) {
            if (find(courseId) == null) return CompletableFuture.failedFuture(new IllegalStateException("这门课程已从课程库移除。"));
        }
        CompletableFuture<CourseQuestionMemory.View> future = new CompletableFuture<>();
        io.execute(() -> loadMemory(courseId, true, future));
        return future;
    }

    /** Storage thread only. */
    private void loadMemory(String courseId, boolean rebuild, CompletableFuture<CourseQuestionMemory.View> future) {
        try {
            CourseQuestionMemory.Data data = rebuild ? null : readMemory(courseId);
            boolean built = data == null;
            for (int attempt = 0; ; attempt++) {
                long mark;
                synchronized (lock) {
                    mark = questionsAsked;
                }
                if (built) data = buildMemory(courseId);
                CourseQuestionMemory.View view = null;
                synchronized (lock) {
                    // A question asked while the conversations were being read may be missing: read them again.
                    if (built && data != null && mark != questionsAsked && attempt < 2) continue;
                    memoryLoading.remove(courseId, future);
                    if (data != null && find(courseId) != null) {
                        memories.put(courseId, data);
                        while (memories.size() > MAX_CACHED_MEMORIES) {
                            String eldest = memories.keySet().iterator().next();
                            memories.remove(eldest);
                            // Its file is behind; let the next read rebuild it instead of trusting it.
                            if (memoryUnsaved.remove(eldest)) io.execute(() -> deleteMemoryFile(eldest));
                        }
                        if (built) memoryUnsaved.add(courseId);
                        view = CourseQuestionMemory.view(courseId, data);
                    }
                }
                // Completed outside the lock: dependent stages (a pending question) take it themselves.
                if (view == null) {
                    future.completeExceptionally(new IllegalStateException("这门课程已从课程库移除。"));
                    return;
                }
                if (built) writeMemoryNow(courseId);
                future.complete(view);
                notifier.execute(() -> listeners.forEach(listener -> listener.memoryChanged(courseId)));
                return;
            }
        } catch (Throwable error) {
            synchronized (lock) {
                memoryLoading.remove(courseId, future);
            }
            errors.accept(error);
            future.completeExceptionally(error);
        }
    }

    /** Storage thread only. {@code null} when there is no usable file, so the memory is built instead. */
    private CourseQuestionMemory.Data readMemory(String courseId) throws IOException {
        String text = store.read(store.courseFile(courseId, CourseQuestionMemory.FILE));
        if (text == null) return null;
        try {
            CourseQuestionMemory.Data data = GSON.fromJson(text, CourseQuestionMemory.Data.class);
            if (data == null || data.version != CourseQuestionMemory.VERSION) return null;
            data.normalize();
            return data;
        } catch (JsonParseException | IllegalStateException unreadable) {
            // Derived from the conversations, which are intact; rebuilding replaces the damaged copy.
            errors.accept(new IOException("Question memory was unreadable and is rebuilt", unreadable));
            return null;
        }
    }

    /**
     * Storage thread only. Every question in the course's conversations, oldest first; lessons held in memory
     * are taken from there (their latest questions may not be on disk yet). {@code null} if the course is gone.
     */
    private CourseQuestionMemory.Data buildMemory(String courseId) throws IOException {
        record Asked(String lessonId, String question, long at) {}
        List<String> lessonIds = new ArrayList<>();
        Map<String, List<Exchange>> held = new HashMap<>();
        synchronized (lock) {
            Course course = find(courseId);
            if (course == null) return null;
            for (Lesson lesson : course.lessons) {
                lessonIds.add(lesson.id());
                LessonContent content = contents.get(key(courseId, lesson.id()));
                if (content != null) held.put(lesson.id(), List.copyOf(content.conversation));
            }
        }
        List<Asked> asked = new ArrayList<>();
        for (String lessonId : lessonIds) {
            List<Exchange> conversation = held.get(lessonId);
            if (conversation == null) conversation = readConversation(courseId, lessonId);
            for (Exchange exchange : conversation) asked.add(new Asked(lessonId, exchange.question, exchange.at));
        }
        asked.sort(java.util.Comparator.comparingLong(Asked::at));
        CourseQuestionMemory.Data data = new CourseQuestionMemory.Data();
        for (Asked item : asked) CourseQuestionMemory.record(data, item.lessonId(), item.question(), item.at());
        return data;
    }

    /** Storage thread only. An unreadable file is left for {@link #content} to report and set aside. */
    private List<Exchange> readConversation(String courseId, String lessonId) throws IOException {
        String text = store.read(store.lessonFile(courseId, lessonId, CourseStore.CONVERSATION));
        if (text == null) return List.of();
        try {
            return LessonContent.normalizeConversation(GSON.fromJson(text, new TypeToken<List<Exchange>>() {}.getType()));
        } catch (JsonParseException | IllegalStateException unreadable) {
            return List.of();
        }
    }

    /** Must hold the lock. Counts the question in the course's memory and saves the memory after it. */
    private void recordQuestionLocked(String courseId, String lessonId, String question, long at) {
        questionsAsked++;
        CourseQuestionMemory.Data data = memories.get(courseId);
        if (data == null) {
            // Not readable right now: the file no longer matches the conversations, so rebuild it next time.
            io.execute(() -> deleteMemoryFile(courseId));
            return;
        }
        CourseQuestionMemory.record(data, lessonId, question, at);
        memoryUnsaved.add(courseId);
        io.execute(() -> writeMemoryNow(courseId));
        notifier.execute(() -> listeners.forEach(listener -> listener.memoryChanged(courseId)));
    }

    /** Storage thread only. Writes the memory held for the course; a removed course is never written again. */
    private void writeMemoryNow(String courseId) {
        String json;
        long seq;
        synchronized (lock) {
            CourseQuestionMemory.Data data = memories.get(courseId);
            if (data == null || find(courseId) == null || !memoryUnsaved.contains(courseId)) return;
            json = GSON.toJson(data);
            seq = ++sequence;
            memoryUnsaved.remove(courseId);
        }
        try {
            store.write(store.courseFile(courseId, CourseQuestionMemory.FILE), json, seq);
        } catch (Throwable error) {
            synchronized (lock) {
                if (memories.containsKey(courseId) && find(courseId) != null) memoryUnsaved.add(courseId);
            }
            errors.accept(error);
        }
    }

    /** Storage thread only. Drops the course's memory so the next read rebuilds it from the conversations. */
    private void forgetMemory(String courseId) {
        synchronized (lock) {
            memories.remove(courseId);
            memoryUnsaved.remove(courseId);
        }
        deleteMemoryFile(courseId);
        notifier.execute(() -> listeners.forEach(listener -> listener.memoryChanged(courseId)));
    }

    /** Storage thread only. */
    private void deleteMemoryFile(String courseId) {
        try {
            store.delete(store.courseFile(courseId, CourseQuestionMemory.FILE));
        } catch (IOException error) {
            errors.accept(error);
        }
    }

    // ------------------------------------------------------------------ legacy migration

    /**
     * Merges one pre-1.6 workspace into the shared library. Runs entirely on the storage thread so that
     * concurrent project openings are serialised. The journal entry is written in the same atomic catalogue
     * replacement as the merged catalogue, after every content file it depends on has been replaced, so a
     * crash at any point leaves the project either unmigrated (and retried with idempotent merges) or
     * completely migrated.
     */
    public CompletableFuture<MigrationResult> migrateLegacy(String projectKey, String projectName,
                                                            LegacyCourseLibrary.Snapshot legacy) {
        CompletableFuture<MigrationResult> result = new CompletableFuture<>();
        loaded.whenComplete((ignored, loadError) -> {
            if (loadError != null) {
                result.complete(new MigrationResult(MigrationStatus.FAILED, Set.of(), Set.of(), Map.of(), loadError));
                return;
            }
            io.execute(() -> result.complete(runMigration(projectKey, projectName, legacy)));
        });
        return result;
    }

    private MigrationResult runMigration(String projectKey, String projectName, LegacyCourseLibrary.Snapshot legacy) {
        Set<String> migrated = new LinkedHashSet<>();
        Set<String> skipped = new LinkedHashSet<>();
        Map<String, String> renamed = new LinkedHashMap<>();
        String origin = "项目 " + projectName;
        try {
            if (isMigrated(projectKey)) {
                synchronized (lock) {
                    for (SnapshotCourse old : legacy.courses()) {
                        Course course = findWithAlias(old.id());
                        if (course != null) renamed.put(old.id(), course.id);
                    }
                }
                return new MigrationResult(MigrationStatus.ALREADY_DONE, Set.of(), Set.of(), renamed, null);
            }
            // 1. Make sure the current content of every touched lesson is in memory (reads happen here, on io).
            Map<String, LessonContent> reads = new HashMap<>();
            for (SnapshotCourse old : legacy.courses()) {
                String target;
                synchronized (lock) {
                    if (isTombstoned(old.id())) continue;
                    Course existing = findWithAlias(old.id());
                    target = existing == null ? old.id() : existing.id;
                }
                for (SnapshotLesson lesson : old.lessons()) {
                    String key = key(target, lesson.id());
                    boolean cached;
                    synchronized (lock) {
                        cached = contents.containsKey(key);
                    }
                    if (!cached) reads.put(key, readContent(target, lesson.id()));
                }
            }
            // 2. Merge in memory and snapshot the files to write.
            Map<Path, String> files = new LinkedHashMap<>();
            Map<LessonContent, Long> revisions = new HashMap<>();
            long seq;
            synchronized (lock) {
                for (var entry : reads.entrySet()) contents.putIfAbsent(entry.getKey(), entry.getValue());
                for (SnapshotCourse old : legacy.courses()) {
                    if (isTombstoned(old.id())) {
                        skipped.add(old.id());
                        continue;
                    }
                    Course course = mergeLegacyCourse(old, origin, files, revisions);
                    migrated.add(course.id);
                    renamed.put(old.id(), course.id);
                }
                seq = ++sequence;
            }
            // 3. Durable content first.
            for (var file : files.entrySet()) store.write(file.getKey(), file.getValue(), seq);
            // 4. Then the catalogue together with the journal entry.
            String json;
            long catalogSeq;
            Migration entry = new Migration();
            entry.projectKey = projectKey;
            entry.projectName = projectName;
            entry.completedAt = clock.getAsLong();
            synchronized (lock) {
                revisions.forEach((content, revision) -> {
                    if (content.revision == revision) content.unsaved.clear();
                });
                catalog.migrations.add(entry);
                json = GSON.toJson(catalog);
                catalogSeq = ++sequence;
                latestCatalogSequence = catalogSeq;
            }
            try {
                store.write(store.catalog(), json, catalogSeq);
            } catch (IOException error) {
                synchronized (lock) {
                    catalog.migrations.remove(entry);
                }
                throw error;
            }
            fireCatalog();
            // Merged legacy questions are not in these courses' memory yet; rebuild it when next read.
            for (String courseId : migrated) forgetMemory(courseId);
            synchronized (lock) {
                for (String courseId : migrated) {
                    Course course = find(courseId);
                    if (course == null) continue;
                    for (Lesson lesson : course.lessons) {
                        LessonContent content = contents.get(key(courseId, lesson.id()));
                        if (content != null) fireContent(content.snapshot(courseId, lesson.id()));
                    }
                }
                evictCleanContentsLocked();
            }
            return new MigrationResult(MigrationStatus.MIGRATED, migrated, skipped, renamed, null);
        } catch (Throwable error) {
            errors.accept(error);
            return new MigrationResult(MigrationStatus.FAILED, migrated, skipped, renamed, error);
        }
    }

    private boolean isTombstoned(String courseId) {
        for (Tombstone tombstone : catalog.tombstones) if (tombstone.courseId.equals(courseId)) return true;
        return false;
    }

    /** Must hold the lock. Idempotent: merging the same legacy course twice changes nothing the second time. */
    private Course mergeLegacyCourse(SnapshotCourse old, String origin, Map<Path, String> files,
                                     Map<LessonContent, Long> revisions) {
        Course course = findWithAlias(old.id());
        boolean created = course == null;
        if (created) {
            course = new Course(old.id(), old.title().isBlank() ? old.id() : old.title());
            catalog.courses.add(course);
        }
        long now = clock.getAsLong();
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
                // Without timestamps, the furthest position is the least surprising for other lessons.
                // The current resume lesson is settled by mergeResume, never silently overwritten.
                shared.seconds = Math.max(shared.seconds, previous.seconds());
            }

            String key = key(course.id, shared.id());
            LessonContent content = contents.computeIfAbsent(key, k -> new LessonContent());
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
                files.putAll(contentFiles(course.id, shared.id(), content, content.unsaved));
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

    /** Must hold the lock. */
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
        // Positions saved after the upgrade are newer than any workspace record.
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
