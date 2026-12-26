package com.codementor.course;

import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.LessonContent.Exchange;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Bounded per-course question-memory cache (at most {@link CourseLibraryCore#MAX_CACHED_MEMORIES} courses)
 * and storage-thread rebuild/persistence. Guarded by {@link CourseLibraryCore#lock()}.
 */
final class CourseQuestionMemoryStore {
    private final CourseLibraryCore core;
    private final LessonContentStore contentStore;
    private final Gson gson;
    private final Map<String, CourseQuestionMemory.Data> memories = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, CompletableFuture<CourseQuestionMemory.View>> memoryLoading = new HashMap<>();
    private final Set<String> memoryUnsaved = new HashSet<>();
    private long questionsAsked;

    CourseQuestionMemoryStore(CourseLibraryCore core, LessonContentStore contentStore, Gson gson) {
        this.core = core;
        this.contentStore = contentStore;
        this.gson = gson;
    }

    CourseQuestionMemory.View cachedQuestionMemory(String courseId) {
        synchronized (core.lock()) {
            CourseQuestionMemory.Data data = memories.get(courseId);
            return data == null ? null : CourseQuestionMemory.view(courseId, data);
        }
    }

    CompletableFuture<CourseQuestionMemory.View> questionMemory(String courseId) {
        synchronized (core.lock()) {
            CourseQuestionMemory.Data cached = memories.get(courseId);
            if (cached != null) return CompletableFuture.completedFuture(CourseQuestionMemory.view(courseId, cached));
            CompletableFuture<CourseQuestionMemory.View> pending = memoryLoading.get(courseId);
            if (pending != null) return pending;
            if (!core.hasCourseLocked(courseId)) {
                return CompletableFuture.failedFuture(new IllegalStateException("这门课程已从课程库移除。"));
            }
            CompletableFuture<CourseQuestionMemory.View> future = new CompletableFuture<>();
            memoryLoading.put(courseId, future);
            core.io().execute(() -> loadMemory(courseId, false, future));
            return future;
        }
    }

    CompletableFuture<CourseQuestionMemory.View> rebuildQuestionMemory(String courseId) {
        synchronized (core.lock()) {
            if (!core.hasCourseLocked(courseId)) {
                return CompletableFuture.failedFuture(new IllegalStateException("这门课程已从课程库移除。"));
            }
        }
        CompletableFuture<CourseQuestionMemory.View> future = new CompletableFuture<>();
        core.io().execute(() -> loadMemory(courseId, true, future));
        return future;
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    void forgetCourseLocked(String courseId) {
        memories.remove(courseId);
        memoryUnsaved.remove(courseId);
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    List<String> collectUnsavedLocked() {
        memoryUnsaved.removeIf(courseId -> !core.hasCourseLocked(courseId) || !memories.containsKey(courseId));
        return List.copyOf(memoryUnsaved);
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    void recordQuestionLocked(String courseId, String lessonId, String question, long at) {
        questionsAsked++;
        CourseQuestionMemory.Data data = memories.get(courseId);
        if (data == null) {
            // Not readable right now: the file no longer matches the conversations, so rebuild it next time.
            core.io().execute(() -> deleteMemoryFile(courseId));
            return;
        }
        CourseQuestionMemory.record(data, lessonId, question, at);
        memoryUnsaved.add(courseId);
        core.io().execute(() -> writeMemoryNow(courseId));
        core.fireMemory(courseId);
    }

    /** Storage thread only. */
    void writeMemoryNow(String courseId) {
        String json;
        long seq;
        synchronized (core.lock()) {
            CourseQuestionMemory.Data data = memories.get(courseId);
            if (data == null || !core.hasCourseLocked(courseId) || !memoryUnsaved.contains(courseId)) return;
            json = gson.toJson(data);
            seq = core.nextSequenceLocked();
            memoryUnsaved.remove(courseId);
        }
        try {
            core.store().write(core.store().courseFile(courseId, CourseQuestionMemory.FILE), json, seq);
        } catch (Throwable error) {
            synchronized (core.lock()) {
                if (memories.containsKey(courseId) && core.hasCourseLocked(courseId)) memoryUnsaved.add(courseId);
            }
            core.errors().accept(error);
        }
    }

    /** Storage thread only. Drops the course's memory so the next read rebuilds it from the conversations. */
    void forgetAndDelete(String courseId) {
        synchronized (core.lock()) {
            memories.remove(courseId);
            memoryUnsaved.remove(courseId);
        }
        deleteMemoryFile(courseId);
        core.fireMemory(courseId);
    }

    private void loadMemory(String courseId, boolean rebuild, CompletableFuture<CourseQuestionMemory.View> future) {
        try {
            CourseQuestionMemory.Data data = rebuild ? null : readMemory(courseId);
            boolean built = data == null;
            for (int attempt = 0; ; attempt++) {
                long mark;
                synchronized (core.lock()) {
                    mark = questionsAsked;
                }
                if (built) data = buildMemory(courseId);
                CourseQuestionMemory.View view = null;
                synchronized (core.lock()) {
                    if (built && data != null && mark != questionsAsked && attempt < 2) continue;
                    memoryLoading.remove(courseId, future);
                    if (data != null && core.hasCourseLocked(courseId)) {
                        memories.put(courseId, data);
                        while (memories.size() > CourseLibraryCore.MAX_CACHED_MEMORIES) {
                            String eldest = memories.keySet().iterator().next();
                            memories.remove(eldest);
                            if (memoryUnsaved.remove(eldest)) core.io().execute(() -> deleteMemoryFile(eldest));
                        }
                        if (built) memoryUnsaved.add(courseId);
                        view = CourseQuestionMemory.view(courseId, data);
                    }
                }
                if (view == null) {
                    future.completeExceptionally(new IllegalStateException("这门课程已从课程库移除。"));
                    return;
                }
                if (built) writeMemoryNow(courseId);
                future.complete(view);
                core.fireMemory(courseId);
                return;
            }
        } catch (Throwable error) {
            synchronized (core.lock()) {
                memoryLoading.remove(courseId, future);
            }
            core.errors().accept(error);
            future.completeExceptionally(error);
        }
    }

    private CourseQuestionMemory.Data readMemory(String courseId) throws IOException {
        String text = core.store().read(core.store().courseFile(courseId, CourseQuestionMemory.FILE));
        if (text == null) return null;
        try {
            CourseQuestionMemory.Data data = gson.fromJson(text, CourseQuestionMemory.Data.class);
            if (data == null || data.version != CourseQuestionMemory.VERSION) return null;
            data.normalize();
            return data;
        } catch (JsonParseException | IllegalStateException unreadable) {
            core.errors().accept(new IOException("Question memory was unreadable and is rebuilt", unreadable));
            return null;
        }
    }

    private CourseQuestionMemory.Data buildMemory(String courseId) throws IOException {
        record Asked(String lessonId, String question, long at) {}
        List<String> lessonIds = new ArrayList<>();
        Map<String, List<Exchange>> held = new HashMap<>();
        synchronized (core.lock()) {
            Course course = core.findCourseLocked(courseId);
            if (course == null) return null;
            for (Lesson lesson : course.lessons) {
                lessonIds.add(lesson.id());
                LessonContent content = contentStore.getLocked(courseId, lesson.id());
                if (content != null) held.put(lesson.id(), List.copyOf(content.conversation));
            }
        }
        List<Asked> asked = new ArrayList<>();
        for (String lessonId : lessonIds) {
            List<Exchange> conversation = held.get(lessonId);
            if (conversation == null) conversation = readConversation(courseId, lessonId);
            for (Exchange exchange : conversation) asked.add(new Asked(lessonId, exchange.question, exchange.at));
        }
        asked.sort(Comparator.comparingLong(Asked::at));
        CourseQuestionMemory.Data data = new CourseQuestionMemory.Data();
        for (Asked item : asked) CourseQuestionMemory.record(data, item.lessonId(), item.question(), item.at());
        return data;
    }

    private List<Exchange> readConversation(String courseId, String lessonId) throws IOException {
        String text = core.store().read(core.store().lessonFile(courseId, lessonId, CourseStore.CONVERSATION));
        if (text == null) return List.of();
        try {
            return LessonContent.normalizeConversation(gson.fromJson(text, new TypeToken<List<Exchange>>() {}.getType()));
        } catch (JsonParseException | IllegalStateException unreadable) {
            return List.of();
        }
    }

    private void deleteMemoryFile(String courseId) {
        try {
            core.store().delete(core.store().courseFile(courseId, CourseQuestionMemory.FILE));
        } catch (IOException error) {
            core.errors().accept(error);
        }
    }
}
