package com.codementor.course;

import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.CourseLibraryCore.Accepted;
import com.codementor.course.LessonContent.Alternate;
import com.codementor.course.LessonContent.Exchange;
import com.codementor.course.LessonContent.Kind;
import com.codementor.course.LessonContent.Part;
import com.codementor.course.LessonContent.Snapshot;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Bounded per-lesson content cache (notes, subtitles, conversation, alternates) and storage-thread I/O.
 * Guarded by {@link CourseLibraryCore#lock()} and serialized on {@link CourseLibraryCore#io()}.
 */
final class LessonContentStore {
    private final CourseLibraryCore core;
    private final Gson gson;
    private final Map<String, LessonContent> contents = new LinkedHashMap<>(32, 0.75f, true);
    private final Map<String, CompletableFuture<Snapshot>> loading = new HashMap<>();

    LessonContentStore(CourseLibraryCore core, Gson gson) {
        this.core = core;
        this.gson = gson;
    }

    static String key(String courseId, String lessonId) {
        return courseId + "\u0000" + lessonId;
    }

    int cachedCount() {
        synchronized (core.lock()) {
            return contents.size();
        }
    }

    Snapshot cachedContent(String courseId, String lessonId) {
        synchronized (core.lock()) {
            LessonContent content = contents.get(key(courseId, lessonId));
            return content == null ? null : content.snapshot(courseId, lessonId);
        }
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    LessonContent getLocked(String courseId, String lessonId) {
        return contents.get(key(courseId, lessonId));
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    boolean containsLocked(String key) {
        return contents.containsKey(key);
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    void putIfAbsentLocked(String key, LessonContent content) {
        contents.putIfAbsent(key, content);
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    LessonContent computeIfAbsentLocked(String key) {
        return contents.computeIfAbsent(key, ignored -> new LessonContent());
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    void forgetCourseLocked(String courseId) {
        String prefix = courseId + "\u0000";
        contents.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** Must hold {@link CourseLibraryCore#lock()}: evicts LRU clean entries above {@link CourseLibraryCore#MAX_CACHED_CONTENTS}. */
    void evictCleanLocked() {
        if (contents.size() <= CourseLibraryCore.MAX_CACHED_CONTENTS) return;
        var it = contents.entrySet().iterator();
        while (contents.size() > CourseLibraryCore.MAX_CACHED_CONTENTS && it.hasNext()) {
            if (it.next().getValue().unsaved.isEmpty()) {
                it.remove();
            }
        }
    }

    /** Loads a lesson's material on the storage thread; completes immediately when it is cached. */
    CompletableFuture<Snapshot> content(String courseId, String lessonId) {
        String key = key(courseId, lessonId);
        synchronized (core.lock()) {
            LessonContent cached = contents.get(key);
            if (cached != null) return CompletableFuture.completedFuture(cached.snapshot(courseId, lessonId));
            CompletableFuture<Snapshot> pending = loading.get(key);
            if (pending != null) return pending;
            CompletableFuture<Snapshot> future = new CompletableFuture<>();
            loading.put(key, future);
            long removalMark = core.removalsLocked();
            core.io().execute(() -> {
                try {
                    LessonContent read = readContent(courseId, lessonId);
                    Snapshot snapshot;
                    synchronized (core.lock()) {
                        loading.remove(key);
                        LessonContent current = contents.get(key);
                        if (current == null) {
                            current = read;
                            // A course removed while this read waited must not be resurrected by the cache.
                            if (core.removalsLocked() == removalMark && core.hasCourseLocked(courseId)) {
                                contents.put(key, read);
                                evictCleanLocked();
                            }
                        }
                        snapshot = current.snapshot(courseId, lessonId);
                    }
                    future.complete(snapshot);
                } catch (Throwable error) {
                    synchronized (core.lock()) {
                        loading.remove(key);
                    }
                    future.completeExceptionally(error);
                }
            });
            return future;
        }
    }

    /**
     * Reads only notes for export without loading subtitles/conversations or evicting the active 24-lesson LRU.
     */
    CompletableFuture<Map<String, String>> readNotesOnly(String courseId, List<String> lessonIds) {
        List<String> requested = lessonIds == null ? List.of() : List.copyOf(lessonIds);
        return core.onStorage(() -> {
            Map<String, String> out = new LinkedHashMap<>();
            List<String> missing = new ArrayList<>();
            synchronized (core.lock()) {
                if (!core.hasCourseLocked(courseId)) return Map.of();
                for (String lessonId : requested) {
                    LessonContent cached = contents.get(key(courseId, lessonId));
                    if (cached != null) {
                        out.put(lessonId, cached.notes == null ? "" : cached.notes);
                    } else {
                        missing.add(lessonId);
                    }
                }
            }
            for (String lessonId : missing) {
                String notes = core.store().read(core.store().lessonFile(courseId, lessonId, CourseStore.NOTES));
                out.put(lessonId, notes == null ? "" : notes);
            }
            return Map.copyOf(out);
        });
    }

    LessonContent readContent(String courseId, String lessonId) throws IOException {
        LessonContent content = new LessonContent();
        String notes = core.store().read(core.store().lessonFile(courseId, lessonId, CourseStore.NOTES));
        String subtitles = core.store().read(core.store().lessonFile(courseId, lessonId, CourseStore.SUBTITLES));
        content.notes = notes == null ? "" : notes;
        content.subtitles = subtitles == null ? "" : subtitles;
        Path conversationFile = core.store().lessonFile(courseId, lessonId, CourseStore.CONVERSATION);
        String conversation = core.store().read(conversationFile);
        if (conversation != null) {
            try {
                content.conversation = LessonContent.normalizeConversation(
                        gson.fromJson(conversation, new TypeToken<List<Exchange>>() {}.getType()));
            } catch (JsonParseException | IllegalStateException unreadable) {
                core.errors().accept(new IOException("Conversation file was unreadable and was moved to "
                        + core.store().quarantine(conversationFile).getFileName(), unreadable));
            }
        }
        Path versionsFile = core.store().lessonFile(courseId, lessonId, CourseStore.VERSIONS);
        String versions = core.store().read(versionsFile);
        if (versions != null) {
            try {
                LessonContent.Versions parsed = gson.fromJson(versions, LessonContent.Versions.class);
                if (parsed != null) {
                    parsed.normalize();
                    content.versions = parsed;
                }
            } catch (JsonParseException | IllegalStateException unreadable) {
                core.errors().accept(new IOException("Versions file was unreadable and was moved to "
                        + core.store().quarantine(versionsFile).getFileName(), unreadable));
            }
        }
        return content;
    }

    CompletableFuture<Accepted> updateNotes(String courseId, String lessonId, String text) {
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

    CompletableFuture<Accepted> updateSubtitles(String courseId, String lessonId, String text) {
        return mutateContent(courseId, lessonId, content -> {
            if (content.subtitles.equals(text)) return EnumSet.noneOf(Part.class);
            content.subtitles = text;
            return EnumSet.of(Part.SUBTITLES);
        });
    }

    CompletableFuture<Accepted> appendExchange(String courseId, String lessonId, String question,
                                               String answer, String origin,
                                               CourseQuestionMemoryStore memoryStore) {
        return memoryStore.questionMemory(courseId).handle((view, error) -> null).thenCompose(ignored ->
                mutateContent(courseId, lessonId, content -> {
                    long at = core.now();
                    content.conversation.add(new Exchange(UUID.randomUUID().toString(), question, answer, origin, at));
                    memoryStore.recordQuestionLocked(courseId, lessonId, question, at);
                    return EnumSet.of(Part.CONVERSATION);
                }));
    }

    CompletableFuture<Accepted> adoptAlternate(String courseId, String lessonId, Kind kind, String origin, String text) {
        return mutateContent(courseId, lessonId, content -> {
            Alternate chosen = findAlternate(content, kind, origin, text);
            if (chosen == null) return EnumSet.noneOf(Part.class);
            content.versions.alternates.remove(chosen);
            long now = core.now();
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

    CompletableFuture<Accepted> dismissAlternate(String courseId, String lessonId, Kind kind, String origin, String text) {
        return mutateContent(courseId, lessonId, content -> {
            Alternate chosen = findAlternate(content, kind, origin, text);
            if (chosen == null) return EnumSet.noneOf(Part.class);
            content.versions.alternates.remove(chosen);
            return EnumSet.of(Part.VERSIONS);
        });
    }

    record PendingWrite(LessonContent content, long revision, Map<Path, String> files, long seq) {}

    /** Must hold {@link CourseLibraryCore#lock()}. Collects dirty cached contents for shutdown/flush retry. */
    List<PendingWrite> collectUnsavedLocked() {
        List<PendingWrite> pending = new ArrayList<>();
        for (var entry : contents.entrySet()) {
            LessonContent content = entry.getValue();
            if (content.unsaved.isEmpty()) continue;
            String[] ids = entry.getKey().split("\u0000", 2);
            if (ids.length != 2 || !core.hasCourseLocked(ids[0])) continue;
            pending.add(new PendingWrite(content, content.revision,
                    contentFiles(ids[0], ids[1], content, content.unsaved), core.nextSequenceLocked()));
        }
        return pending;
    }

    /** Storage thread only. */
    void writePending(List<PendingWrite> pending) {
        for (PendingWrite item : pending) {
            try {
                for (var file : item.files().entrySet()) core.store().write(file.getKey(), file.getValue(), item.seq());
                synchronized (core.lock()) {
                    if (item.content().revision == item.revision()) item.content().unsaved.clear();
                }
            } catch (Throwable error) {
                core.errors().accept(error);
            }
        }
    }

    Map<Path, String> contentFiles(String courseId, String lessonId, LessonContent content, Set<Part> parts) {
        Map<Path, String> files = new LinkedHashMap<>();
        for (Part part : parts) {
            switch (part) {
                case NOTES -> files.put(core.store().lessonFile(courseId, lessonId, CourseStore.NOTES), content.notes);
                case SUBTITLES -> files.put(core.store().lessonFile(courseId, lessonId, CourseStore.SUBTITLES), content.subtitles);
                case CONVERSATION -> files.put(core.store().lessonFile(courseId, lessonId, CourseStore.CONVERSATION),
                        gson.toJson(content.conversation));
                case VERSIONS -> files.put(core.store().lessonFile(courseId, lessonId, CourseStore.VERSIONS),
                        gson.toJson(content.versions));
            }
        }
        return files;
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
                                                      Function<LessonContent, Set<Part>> change) {
        return content(courseId, lessonId).thenApply(ignored -> {
            synchronized (core.lock()) {
                Course course = core.findCourseLocked(courseId);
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
                        core.markCatalogDirtyLocked();
                    }
                }
                core.fireContent(snapshot);
                return new Accepted(snapshot, durable);
            }
        });
    }

    /** Must hold {@link CourseLibraryCore#lock()}. */
    private CompletableFuture<Void> writeContent(String courseId, String lessonId, LessonContent content) {
        Map<Path, String> files = contentFiles(courseId, lessonId, content, content.unsaved);
        long revision = content.revision;
        long seq = core.nextSequenceLocked();
        CompletableFuture<Void> done = new CompletableFuture<>();
        core.io().execute(() -> {
            try {
                for (var file : files.entrySet()) core.store().write(file.getKey(), file.getValue(), seq);
                synchronized (core.lock()) {
                    if (content.revision == revision) {
                        content.unsaved.clear();
                        evictCleanLocked();
                    }
                }
                done.complete(null);
            } catch (Throwable error) {
                core.errors().accept(error);
                done.completeExceptionally(error);
            }
        });
        return done;
    }
}
