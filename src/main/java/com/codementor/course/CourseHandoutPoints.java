package com.codementor.course;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;
import com.codementor.course.handout.HandoutException;
import com.codementor.course.handout.HandoutPoints;
import com.codementor.course.handout.HandoutPointsModels;
import com.codementor.course.handout.HandoutPointsModels.LessonPoints;
import com.codementor.course.handout.HandoutPointsModels.StoredPoint;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * 「本集学习重点」 of a course: 3–5 points per lesson, made only when the learner asks, cached in
 * {@code <courseKey>/handout-points.json} (deleted with the course directory). A lesson whose handouts changed
 * since keeps its old points, marked as outdated; nothing here ever calls a model. Learning points are handout
 * material and never touch the learner's memory.
 *
 * <p>Threading: file reads and writes run on the course library's single storage thread with its atomic
 * replacement; selection runs on the executor the caller passes. Cached state is guarded by the library lock.
 */
public final class CourseHandoutPoints {
    public static final String FILE = "handout-points.json";
    static final int MAX_LESSONS = 500;
    static final int MAX_FILE_BYTES = 1024 * 1024;
    static final int MAX_CACHED_COURSES = 8;

    public enum State {
        /** No handout covers the lesson. */
        NO_HANDOUTS,
        /** Handouts, but no points yet. */
        NONE,
        READY,
        /** Points made from handouts that have changed since (or with older instructions). */
        STALE
    }

    public record PointView(String text, String source, String sourceQuote, String codeQuote) {}

    public record View(String courseId, String lessonId, State state, List<PointView> points, int sectionsSent,
                       int sectionsTotal, long generatedAt) {
        static View empty(String courseId, String lessonId, State state) {
            return new View(courseId, lessonId, state, List.of(), 0, 0, 0);
        }
    }

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final CourseLibraryCore core;
    // Guarded by core.lock().
    private final Map<String, HandoutPointsModels.File> files = new LinkedHashMap<>(16, 0.75f, true);

    CourseHandoutPoints(CourseLibraryCore core) {
        this.core = core;
    }

    // ------------------------------------------------------------------ reading

    /** The lesson's points and whether they are current; reads the file once per session. */
    public CompletableFuture<View> view(String courseId, String lessonId) {
        return onStorage(() -> {
            HandoutPointsModels.File file = load(courseId);
            synchronized (core.lock()) {
                return viewLocked(courseId, lessonId, file);
            }
        });
    }

    /** The lesson's state from what is cached, or {@code null} when the file has not been read yet. */
    public View cachedView(String courseId, String lessonId) {
        synchronized (core.lock()) {
            HandoutPointsModels.File file = files.get(courseId);
            return file == null ? null : viewLocked(courseId, lessonId, file);
        }
    }

    private View viewLocked(String courseId, String lessonId, HandoutPointsModels.File file) {
        String current = currentHash(courseId, lessonId);
        if (current.isEmpty()) return View.empty(courseId, lessonId, State.NO_HANDOUTS);
        LessonPoints lesson = file.lessons.get(lessonId);
        if (lesson == null || lesson.points.isEmpty()) return View.empty(courseId, lessonId, State.NONE);
        boolean fresh = lesson.lessonHash.equals(current) && lesson.promptVersion == HandoutPoints.PROMPT_VERSION;
        List<PointView> points = new ArrayList<>();
        for (StoredPoint point : lesson.points) {
            points.add(new PointView(point.text, point.source, point.sourceQuote, point.codeQuote));
        }
        return new View(courseId, lessonId, fresh ? State.READY : State.STALE, List.copyOf(points), lesson.sectionsSent,
                lesson.sectionsTotal, lesson.generatedAt);
    }

    private String currentHash(String courseId, String lessonId) {
        CourseView course = core.course(courseId);
        LessonView lesson = course == null ? null : course.lesson(lessonId);
        return lesson == null || lesson.handoutHash() == null ? "" : lesson.handoutHash();
    }

    // ------------------------------------------------------------------ preparing a request

    /**
     * Reads the course's handouts on the storage thread, then picks the lesson's sections on {@code executor}.
     * {@code notes} are only used here, to pick whole-course sections; they are never part of the input.
     */
    public CompletableFuture<HandoutPoints.Input> prepare(String courseId, String lessonId, String notes,
                                                           Executor executor, BooleanSupplier cancelled) {
        return core.handouts().sources(courseId).thenApplyAsync(sources -> {
            String hash;
            String title;
            synchronized (core.lock()) {
                hash = currentHash(courseId, lessonId);
                CourseView course = core.course(courseId);
                LessonView lesson = course == null ? null : course.lesson(lessonId);
                if (lesson == null) throw new IllegalStateException("这一集已不在课程中。");
                title = lesson.title();
            }
            try {
                return HandoutPoints.select(sources, lessonId, title, notes, hash, cancelled);
            } catch (HandoutException stopped) {
                throw new java.util.concurrent.CompletionException(stopped);
            }
        }, executor);
    }

    // ------------------------------------------------------------------ storing

    /**
     * Stores checked points for the lesson, under the handout fingerprint they were made from (so a change made
     * meanwhile shows them as outdated at once). Lessons no longer in the course are dropped.
     */
    public CompletableFuture<View> save(String courseId, HandoutPoints.Input input, List<HandoutPoints.Point> points) {
        if (points.size() < HandoutPoints.MIN_POINTS || points.size() > HandoutPoints.MAX_POINTS) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(HandoutPoints.UNVERIFIED));
        }
        return onStorage(() -> {
            HandoutPointsModels.File current = load(courseId);
            HandoutPointsModels.File next;
            String json;
            long seq;
            synchronized (core.lock()) {
                requireCourse(courseId);
                Set<String> lessons = new HashSet<>(core.lessonIdsLocked(courseId));
                if (!lessons.contains(input.lessonId())) throw new IllegalStateException("这一集已不在课程中，学习重点没有保存。");
                next = copy(current);
                next.lessons.keySet().retainAll(lessons);
                LessonPoints lesson = new LessonPoints();
                lesson.lessonHash = input.lessonHash();
                lesson.inputHash = input.inputHash();
                lesson.promptVersion = HandoutPoints.PROMPT_VERSION;
                lesson.sectionsSent = input.sections().size();
                lesson.sectionsTotal = input.totalSections();
                lesson.generatedAt = core.now();
                for (HandoutPoints.Point point : points) lesson.points.add(StoredPoint.of(point));
                next.lessons.remove(input.lessonId());
                next.lessons.put(input.lessonId(), lesson);
                json = bounded(next);
                seq = core.nextSequenceLocked();
            }
            core.store().write(core.store().handoutPointsFile(courseId), json, seq);
            View view;
            synchronized (core.lock()) {
                if (core.hasCourseLocked(courseId)) {
                    files.put(courseId, next);
                    evictLocked();
                }
                view = viewLocked(courseId, input.lessonId(), next);
            }
            core.firePoints(courseId);
            return view;
        });
    }

    /** Oldest lessons go first until the file is within its limits. */
    private static String bounded(HandoutPointsModels.File file) {
        while (file.lessons.size() > MAX_LESSONS) dropOldest(file);
        String json = GSON.toJson(file);
        while (json.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES && file.lessons.size() > 1) {
            dropOldest(file);
            json = GSON.toJson(file);
        }
        return json;
    }

    private static void dropOldest(HandoutPointsModels.File file) {
        file.lessons.entrySet().stream().min(Comparator.comparingLong(entry -> entry.getValue().generatedAt))
                .map(Map.Entry::getKey).ifPresent(file.lessons::remove);
    }

    /** Must hold the lock. The course was removed; the file is deleted with its directory by the library. */
    void forgetLocked(String courseId) {
        files.remove(courseId);
    }

    // ------------------------------------------------------------------ storage thread

    private interface StorageTask<T> {
        T run() throws Exception;
    }

    private <T> CompletableFuture<T> onStorage(StorageTask<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        core.io().execute(() -> {
            try {
                future.complete(task.run());
            } catch (IllegalArgumentException | IllegalStateException refused) {
                future.completeExceptionally(refused);
            } catch (Throwable error) {
                core.errors().accept(error);
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    /** Storage thread only. An unreadable file is moved aside, never overwritten. */
    private HandoutPointsModels.File load(String courseId) throws IOException {
        long removalMark;
        synchronized (core.lock()) {
            HandoutPointsModels.File cached = files.get(courseId);
            if (cached != null) return cached;
            requireCourse(courseId);
            removalMark = core.removalsLocked();
        }
        Path path = core.store().handoutPointsFile(courseId);
        HandoutPointsModels.File read = new HandoutPointsModels.File();
        String text = core.store().read(path);
        if (text != null) {
            try {
                HandoutPointsModels.File parsed = GSON.fromJson(text, HandoutPointsModels.File.class);
                if (parsed != null) {
                    parsed.normalize();
                    read = parsed;
                }
            } catch (JsonParseException | IllegalStateException unreadable) {
                core.errors().accept(new IOException("Learning points were unreadable and were moved to "
                        + core.store().quarantine(path).getFileName(), unreadable));
            }
        }
        synchronized (core.lock()) {
            HandoutPointsModels.File cached = files.get(courseId);
            if (cached != null) return cached;
            if (core.removalsLocked() == removalMark && core.hasCourseLocked(courseId)) {
                files.put(courseId, read);
                evictLocked();
            }
            return read;
        }
    }

    private void evictLocked() {
        while (files.size() > MAX_CACHED_COURSES) {
            String eldest = files.keySet().iterator().next();
            files.remove(eldest);
        }
    }

    private void requireCourse(String courseId) {
        if (!core.hasCourseLocked(courseId)) throw new IllegalStateException("这门课已移除。");
    }

    private static HandoutPointsModels.File copy(HandoutPointsModels.File file) {
        HandoutPointsModels.File copy = GSON.fromJson(GSON.toJson(file), HandoutPointsModels.File.class);
        copy.normalize();
        return copy;
    }
}
