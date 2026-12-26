package com.codementor.course;

import com.codementor.course.handout.HandoutExcerpt;
import com.codementor.course.handout.HandoutKeys;
import com.codementor.course.handout.HandoutModels;
import com.codementor.course.handout.HandoutModels.Binding;
import com.codementor.course.handout.HandoutModels.DocEntry;
import com.codementor.course.handout.HandoutModels.Document;
import com.codementor.course.handout.HandoutModels.Index;
import com.codementor.course.handout.HandoutModels.Parsed;
import com.codementor.course.handout.HandoutRecall;
import com.codementor.course.handout.HandoutMemory;
import com.codementor.course.handout.HandoutMemory.Point;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * A course's handouts: sliced lecture material shared by every project, stored next to the course's lessons as
 * {@code <courseKey>/handouts-index.json} and {@code <courseKey>/handouts/<docKey>.json}. Removing the course
 * removes them with its directory.
 *
 * <p>Threading: every read and write runs on the course library's single storage thread, in the order the
 * changes were requested, with the same atomic file replacement. In-memory state is guarded by the library's
 * lock. Parsing is not done here; callers parse on a background thread and pass the result.
 */
public final class CourseHandouts {
    public static final int MAX_DOCS_PER_COURSE = 100;
    static final int MAX_CACHED_INDEXES = 8;
    static final int MAX_CACHED_DOCS = 24;
    static final long MAX_CACHED_CHARS = 2_000_000;
    static final long MAX_DOC_FILE_BYTES = 8L * 1024 * 1024;
    static final long MAX_INDEX_FILE_BYTES = 1024L * 1024;

    /** {@code REMOTE}: a link, whose page can only be compared by fetching it again. */
    public enum SourceStatus { UNCHANGED, CHANGED, MISSING, PASTED, REMOTE }

    public record DocView(String docKey, String title, String format, String sourcePath, long sourceModified,
                          long sourceSize, boolean wholeCourse, List<String> lessonIds, int sectionCount, int chars,
                          long importedAt, long refreshedAt, String sourceKind, String sourceUrl,
                          String contentHash, String pointsHash) {
        public boolean hasMemory() { return !pointsHash.isEmpty(); }

        static DocView of(DocEntry entry) {
            return new DocView(entry.docKey, entry.title, entry.format, entry.sourcePath, entry.sourceModified,
                    entry.sourceSize, entry.binding.isCourse(), List.copyOf(entry.binding.lessonIds), entry.sectionCount,
                    entry.chars, entry.importedAt, entry.refreshedAt, entry.sourceKind, entry.sourceUrl,
                    entry.contentHash, entry.pointsHash);
        }

        public boolean isPasted() { return HandoutModels.SOURCE_PASTE.equals(sourceKind); }

        public boolean isLink() { return HandoutModels.SOURCE_LINK.equals(sourceKind); }

        public boolean covers(String lessonId) { return wholeCourse || lessonIds.contains(lessonId); }

        public Binding binding() { return wholeCourse ? Binding.course() : Binding.lessons(lessonIds); }
    }

    public record IndexView(String courseId, List<DocView> docs) {
        public DocView doc(String docKey) {
            for (DocView doc : docs) if (doc.docKey().equals(docKey)) return doc;
            return null;
        }
    }

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final CourseLibraryCore core;
    // Guarded by core.lock().
    private final Map<String, Index> indexes = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, Document> documents = new LinkedHashMap<>(32, 0.75f, true);
    private long cachedChars;

    CourseHandouts(CourseLibraryCore core) {
        this.core = core;
    }

    // ------------------------------------------------------------------ reading

    /** The course's handout list if it has been read in this session, otherwise {@code null}. */
    public IndexView cachedIndex(String courseId) {
        synchronized (core.lock()) {
            Index index = indexes.get(courseId);
            return index == null ? null : view(courseId, index);
        }
    }

    public CompletableFuture<IndexView> index(String courseId) {
        IndexView cached = cachedIndex(courseId);
        if (cached != null) return CompletableFuture.completedFuture(cached);
        return onStorage(() -> {
            Index index = loadIndex(courseId);
            synchronized (core.lock()) {
                return view(courseId, index);
            }
        });
    }

    /**
     * Sections relevant to one request, masked and within {@link HandoutRecall#MAX_TOTAL_CHARS}; empty when the
     * course has no handouts. {@code code} is the attached Java code whose names count as exact matches.
     */
    public CompletableFuture<List<HandoutExcerpt>> recall(String courseId, String lessonId, String query, String code) {
        CompletableFuture<List<HandoutExcerpt>> request = new CompletableFuture<>();
        return onStorage(request, () -> {
            Index index = loadIndex(courseId);
            List<DocEntry> entries;
            synchronized (core.lock()) {
                entries = new ArrayList<>(index.docs);
            }
            var memory = new HandoutMemory.Search();
            var original = HandoutRecall.recall(entries.size(), position -> {
                DocEntry entry = entries.get(position);
                Document document = loadDocument(courseId, entry.docKey);
                if (document != null && entry.binding.covers(lessonId) && !entry.pointsHash.isEmpty()) {
                    memory.consider(document, query);
                }
                return document == null ? null
                        : new HandoutRecall.Source(entry.docKey, entry.title, entry.binding, document.sections);
            }, lessonId, query, code, request::isCancelled);
            return request.isCancelled() ? List.of() : memory.combine(original);
        });
    }

    /**
     * Streams documents one at a time on the storage thread to build learning-point input without pinning all
     * handouts of a large course in heap simultaneously.
     */
    CompletableFuture<com.codementor.course.handout.HandoutPoints.Input> selectPoints(
            String courseId, String lessonId, String notes, BooleanSupplier cancelled) {
        CompletableFuture<com.codementor.course.handout.HandoutPoints.Input> request = new CompletableFuture<>();
        return core.onStorage(request, () -> {
            if (cancelled.getAsBoolean()) throw new com.codementor.course.handout.HandoutException(
                    com.codementor.course.handout.HandoutPoints.CANCELLED);
            Index index = loadIndex(courseId);
            List<DocEntry> entries;
            String hash;
            String title;
            synchronized (core.lock()) {
                entries = new ArrayList<>(index.docs);
                hash = core.handoutHashLocked(courseId, lessonId);
                title = core.lessonTitleLocked(courseId, lessonId);
                if (title == null) throw new IllegalStateException("这一集已不在课程中。");
            }
            return com.codementor.course.handout.HandoutPoints.select(entries.size(), position -> {
                DocEntry entry = entries.get(position);
                Document document = loadDocument(courseId, entry.docKey);
                return document == null ? null
                        : new HandoutRecall.Source(entry.docKey, entry.title, entry.binding, document.sections);
            }, lessonId, title, notes, hash, () -> request.isCancelled() || cancelled.getAsBoolean());
        });
    }

    /** Every handout of the course with its sections, read on the storage thread (for learning points). */
    public CompletableFuture<List<HandoutRecall.Source>> sources(String courseId) {
        return core.onStorage(() -> {
            Index index = loadIndex(courseId);
            List<DocEntry> entries;
            synchronized (core.lock()) {
                entries = new ArrayList<>(index.docs);
            }
            List<HandoutRecall.Source> sources = new ArrayList<>();
            for (DocEntry entry : entries) {
                Document document = loadDocument(courseId, entry.docKey);
                if (document == null) continue;
                sources.add(new HandoutRecall.Source(entry.docKey, entry.title, entry.binding.copy(),
                        List.copyOf(document.sections)));
            }
            return List.copyOf(sources);
        });
    }

    /** Snapshot checked against the version selected in the sidebar. */
    public record StudyMaterial(List<HandoutModels.Section> sections, List<Point> points) {}

    public CompletableFuture<StudyMaterial> studyMaterial(String courseId, DocView expected) {
        return onStorage(() -> {
            Document doc = currentDocument(courseId, loadIndex(courseId), expected);
            return new StudyMaterial(List.copyOf(doc.sections), List.copyOf(doc.points));
        });
    }

    public CompletableFuture<DocView> saveMemory(String courseId, DocView expected, List<Point> points) {
        List<Point> confirmed = List.copyOf(points);
        return onStorage(() -> {
            Index index = loadIndex(courseId);
            Document current = currentDocument(courseId, index, expected);
            if (!HandoutMemory.matches(confirmed, current.sections)) throw new IllegalArgumentException("无法核对原文，请重新整理。");
            DocEntry entry = copy(index.find(expected.docKey()));
            entry.pointsHash = confirmed.isEmpty() ? "" : CourseIds.digest(GSON.toJson(confirmed));
            Document updated = new Document();
            updated.docTitle = current.docTitle;
            updated.docKey = current.docKey;
            updated.version = current.version;
            updated.format = current.format;
            updated.contentHash = current.contentHash;
            updated.parserVersion = current.parserVersion;
            updated.sections = current.sections;
            updated.points = confirmed;
            return store(courseId, index, entry, updated, entry.docKey);
        });
    }

    private Document currentDocument(String courseId, Index index, DocView expected) throws IOException {
        DocEntry entry = index.find(expected.docKey());
        if (entry == null) throw new IllegalStateException("这份讲义已移除。");
        Document doc = loadDocument(courseId, entry.docKey);
        if (doc == null || !doc.contentHash.equals(expected.contentHash()) || !entry.contentHash.equals(expected.contentHash())
                || !entry.pointsHash.equals(expected.pointsHash())) {
            throw new IllegalStateException("讲义或记忆已变更，请重新打开。");
        }
        return doc;
    }


    /** The stored sections of one handout (for comparing a refresh with what is stored). */
    public CompletableFuture<List<HandoutModels.Section>> sections(String courseId, String docKey) {
        return onStorage(() -> {
            loadIndex(courseId);
            Document document = loadDocument(courseId, docKey);
            return document == null ? List.of() : List.copyOf(document.sections);
        });
    }

    /** Whether the original file changed since it was imported (by size and modification time). */
    public CompletableFuture<SourceStatus> checkSource(String courseId, String docKey) {
        return onStorage(() -> {
            Index index = loadIndex(courseId);
            DocEntry entry;
            synchronized (core.lock()) {
                entry = index.find(docKey);
            }
            if (entry == null) throw new IllegalStateException("这份讲义已移除。");
            if (entry.isPasted()) return SourceStatus.PASTED;
            if (entry.isLink()) return SourceStatus.REMOTE;
            Path source = Path.of(entry.sourcePath);
            if (!Files.isRegularFile(source)) return SourceStatus.MISSING;
            boolean same = Files.size(source) == entry.sourceSize
                    && Files.getLastModifiedTime(source).toMillis() == entry.sourceModified;
            return same && entry.parserVersion == HandoutModels.parserVersion(entry.format)
                    ? SourceStatus.UNCHANGED : SourceStatus.CHANGED;
        });
    }

    // ------------------------------------------------------------------ changes

    /** Stores a confirmed import. Fails when the course already has {@link #MAX_DOCS_PER_COURSE} handouts. */
    public CompletableFuture<DocView> add(String courseId, Parsed parsed, Binding binding) {
        return onStorage(() -> {
            Index index = loadIndex(courseId);
            String docKey;
            DocEntry entry = new DocEntry();
            synchronized (core.lock()) {
                requireCourse(courseId);
                if (index.docs.size() >= MAX_DOCS_PER_COURSE) {
                    throw new IllegalArgumentException("这门课已有 " + MAX_DOCS_PER_COURSE + " 份讲义，请先移除不用的再导入。");
                }
                do {
                    docKey = HandoutKeys.newDocKey(parsed.title() + "\u0000" + UUID.randomUUID());
                } while (index.find(docKey) != null);
                entry.docKey = docKey;
                entry.importedAt = core.now();
                entry.refreshedAt = entry.importedAt;
            }
            fill(entry, parsed, binding);
            return store(courseId, index, entry, document(docKey, parsed), null);
        });
    }

    /** Replaces a handout's sections with a re-read of its file, keeping its key and binding. */
    public CompletableFuture<DocView> replace(String courseId, String docKey, Parsed parsed) {
        return onStorage(() -> {
            Index index = loadIndex(courseId);
            DocEntry entry = new DocEntry();
            synchronized (core.lock()) {
                requireCourse(courseId);
                DocEntry previous = index.find(docKey);
                if (previous == null) throw new IllegalStateException("这份讲义已移除。");
                entry.docKey = docKey;
                entry.importedAt = previous.importedAt;
                entry.refreshedAt = core.now();
                fill(entry, parsed, previous.binding.copy());
            }
            Document refreshed = document(docKey, parsed);
            DocEntry previous = index.find(docKey);
            if (previous.contentHash.equals(entry.contentHash) && !previous.pointsHash.isEmpty()) {
                Document original = currentDocument(courseId, index, DocView.of(previous));
                refreshed.points = original.points;
                entry.pointsHash = previous.pointsHash;
            }
            return store(courseId, index, entry, refreshed, docKey);
        });
    }

    public CompletableFuture<DocView> rebind(String courseId, String docKey, Binding binding) {
        return onStorage(() -> {
            Index index = loadIndex(courseId);
            DocEntry entry;
            synchronized (core.lock()) {
                requireCourse(courseId);
                DocEntry previous = index.find(docKey);
                if (previous == null) throw new IllegalStateException("这份讲义已移除。");
                entry = copy(previous);
                entry.binding = binding.copy();
            }
            return store(courseId, index, entry, null, docKey);
        });
    }

    public CompletableFuture<Void> remove(String courseId, String docKey) {
        return onStorage(() -> {
            Index index = loadIndex(courseId);
            Index next;
            String json;
            long seq;
            synchronized (core.lock()) {
                requireCourse(courseId);
                if (index.find(docKey) == null) return null;
                next = copy(index);
                next.docs.removeIf(doc -> doc.docKey.equals(docKey));
                json = PRETTY.toJson(next);
                seq = core.nextSequenceLocked();
            }
            core.store().write(core.store().handoutsIndex(courseId), json, seq);
            core.store().delete(core.store().handoutFile(courseId, docKey));
            synchronized (core.lock()) {
                if (core.hasCourseLocked(courseId)) {
                    indexes.put(courseId, next);
                    dropDocumentLocked(courseId, docKey);
                    applyHashesLocked(courseId, next);
                }
            }
            core.fireHandouts(courseId);
            return null;
        });
    }

    /** Must hold the lock. The course was removed; its directory, with these files, is deleted by the library. */
    void forgetLocked(String courseId) {
        indexes.remove(courseId);
        String prefix = courseId + "\u0000";
        var it = documents.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            if (entry.getKey().startsWith(prefix)) {
                cachedChars -= entry.getValue().chars();
                it.remove();
            }
        }
    }

    // ------------------------------------------------------------------ storage thread

    private <T> CompletableFuture<T> onStorage(CourseLibraryCore.StorageTask<T> task) {
        return core.onStorage(task);
    }

    private <T> CompletableFuture<T> onStorage(CompletableFuture<T> future, CourseLibraryCore.StorageTask<T> task) {
        return core.onStorage(future, task);
    }

    /**
     * Storage thread only. Writes the document (when given) and then the index, and only after both are on disk
     * updates the cache and the lessons' material fingerprints.
     */
    private DocView store(String courseId, Index index, DocEntry entry, Document document, String replacing)
            throws IOException {
        Index next;
        long seq;
        synchronized (core.lock()) {
            requireCourse(courseId);
            next = copy(index);
            if (replacing != null) next.docs.removeIf(doc -> doc.docKey.equals(replacing));
            next.docs.add(replacing == null ? next.docs.size() : position(index, replacing), entry);
            seq = core.nextSequenceLocked();
        }
        // Serialize unshared local objects outside core.lock() so EDT reads never stall behind multi-MB JSON.
        String indexJson = PRETTY.toJson(next);
        String documentJson = document == null ? null : GSON.toJson(document);
        if (documentJson != null && documentJson.getBytes(StandardCharsets.UTF_8).length > MAX_DOC_FILE_BYTES) {
            throw new IllegalArgumentException("讲义内容过长（超过 60 万字），请拆分后再导入。");
        }
        if (indexJson.length() > MAX_INDEX_FILE_BYTES) throw new IllegalArgumentException("讲义列表过大，请先移除不用的讲义。");
        if (documentJson != null) core.store().write(core.store().handoutFile(courseId, entry.docKey), documentJson, seq);
        core.store().write(core.store().handoutsIndex(courseId), indexJson, seq);
        DocView view;
        synchronized (core.lock()) {
            // A course removed meanwhile is deleted after this task; nothing of it may stay cached.
            if (core.hasCourseLocked(courseId)) {
                indexes.put(courseId, next);
                evictIndexesLocked();
                if (document != null) {
                    dropDocumentLocked(courseId, entry.docKey);
                    putDocumentLocked(courseId, document);
                }
                applyHashesLocked(courseId, next);
            }
            view = DocView.of(entry);
        }
        core.fireHandouts(courseId);
        return view;
    }

    private static int position(Index index, String docKey) {
        for (int i = 0; i < index.docs.size(); i++) if (index.docs.get(i).docKey.equals(docKey)) return i;
        return index.docs.size();
    }

    /** Storage thread only. Reads the index once per session; an unreadable one is kept aside, not overwritten. */
    private Index loadIndex(String courseId) throws IOException {
        long removalMark;
        synchronized (core.lock()) {
            Index cached = indexes.get(courseId);
            if (cached != null) return cached;
            requireCourse(courseId);
            removalMark = core.removalsLocked();
        }
        Path file = core.store().handoutsIndex(courseId);
        Index read = new Index();
        String text = core.store().read(file);
        if (text != null) {
            try {
                Index parsed = GSON.fromJson(text, Index.class);
                if (parsed != null) {
                    parsed.normalize();
                    read = parsed;
                }
            } catch (JsonParseException | IllegalStateException unreadable) {
                core.errors().accept(new IOException("Handout index was unreadable and was moved to "
                        + core.store().quarantine(file).getFileName(), unreadable));
            }
        }
        synchronized (core.lock()) {
            Index cached = indexes.get(courseId);
            if (cached != null) return cached;
            if (core.removalsLocked() == removalMark && core.hasCourseLocked(courseId)) {
                indexes.put(courseId, read);
                evictIndexesLocked();
                // Heals fingerprints after an older plugin version rewrote the catalogue without them.
                applyHashesLocked(courseId, read);
            }
            return read;
        }
    }

    /** Storage thread only. {@code null} when the file is missing or unreadable (reported, not fatal). */
    private Document loadDocument(String courseId, String docKey) throws IOException {
        String key = courseId + "\u0000" + docKey;
        synchronized (core.lock()) {
            Document cached = documents.get(key);
            if (cached != null) return cached;
        }
        String text = core.store().read(core.store().handoutFile(courseId, docKey));
        if (text == null) return null;
        Document document;
        try {
            document = GSON.fromJson(text, Document.class);
            if (document == null) return null;
            document.normalize();
        } catch (JsonParseException | IllegalStateException unreadable) {
            core.errors().accept(new IOException("Handout document was unreadable", unreadable));
            return null;
        }
        synchronized (core.lock()) {
            if (core.hasCourseLocked(courseId) && indexes.containsKey(courseId)) putDocumentLocked(courseId, document);
        }
        return document;
    }

    // ------------------------------------------------------------------ cache and fingerprints

    private void putDocumentLocked(String courseId, Document document) {
        String key = courseId + "\u0000" + document.docKey;
        Document previous = documents.put(key, document);
        if (previous != null) cachedChars -= previous.chars();
        cachedChars += document.chars();
        var it = documents.entrySet().iterator();
        while ((documents.size() > MAX_CACHED_DOCS || cachedChars > MAX_CACHED_CHARS) && it.hasNext()) {
            var eldest = it.next();
            if (eldest.getKey().equals(key)) continue;
            cachedChars -= eldest.getValue().chars();
            it.remove();
        }
    }

    private void dropDocumentLocked(String courseId, String docKey) {
        Document removed = documents.remove(courseId + "\u0000" + docKey);
        if (removed != null) cachedChars -= removed.chars();
    }

    private void evictIndexesLocked() {
        var it = indexes.keySet().iterator();
        while (indexes.size() > MAX_CACHED_INDEXES && it.hasNext()) {
            String courseId = it.next();
            it.remove();
            String prefix = courseId + "\u0000";
            documents.entrySet().removeIf(entry -> {
                if (!entry.getKey().startsWith(prefix)) return false;
                cachedChars -= entry.getValue().chars();
                return true;
            });
        }
    }

    private void applyHashesLocked(String courseId, Index index) {
        Map<String, String> hashes = new HashMap<>();
        for (String lessonId : core.lessonIdsLocked(courseId)) {
            String hash = HandoutKeys.lessonHash(index, lessonId);
            if (!hash.isEmpty()) hashes.put(lessonId, hash);
        }
        core.setHandoutHashesLocked(courseId, hashes);
    }

    private void requireCourse(String courseId) {
        if (!core.hasCourseLocked(courseId)) throw new IllegalStateException("这门课程已从课程库移除。");
    }

    // ------------------------------------------------------------------ copies

    private static IndexView view(String courseId, Index index) {
        List<DocView> docs = new ArrayList<>();
        for (DocEntry entry : index.docs) docs.add(DocView.of(entry));
        return new IndexView(courseId, List.copyOf(docs));
    }

    private static void fill(DocEntry entry, Parsed parsed, Binding binding) {
        entry.title = parsed.title();
        entry.format = parsed.format();
        entry.sourceKind = parsed.sourceKind();
        entry.sourcePath = parsed.source() == null ? "" : parsed.source().toString();
        entry.sourceUrl = parsed.sourceUrl();
        entry.sourceModified = parsed.modified();
        entry.sourceSize = parsed.size();
        entry.fileHash = parsed.fileHash();
        entry.contentHash = parsed.contentHash();
        entry.parserVersion = HandoutModels.parserVersion(parsed.format());
        entry.binding = binding.copy();
        entry.sectionCount = parsed.sections().size();
        entry.chars = parsed.chars();
    }

    private static Document document(String docKey, Parsed parsed) {
        Document document = new Document();
        document.docKey = docKey;
        document.docTitle = parsed.title();
        document.format = parsed.format();
        document.contentHash = parsed.contentHash();
        document.parserVersion = HandoutModels.parserVersion(parsed.format());
        document.sections = new ArrayList<>(parsed.sections());
        return document;
    }

    private static Index copy(Index index) {
        Index copy = new Index();
        for (DocEntry entry : index.docs) copy.docs.add(copy(entry));
        return copy;
    }

    private static DocEntry copy(DocEntry entry) {
        DocEntry copy = new DocEntry();
        copy.docKey = entry.docKey;
        copy.title = entry.title;
        copy.format = entry.format;
        copy.sourceKind = entry.sourceKind;
        copy.sourcePath = entry.sourcePath;
        copy.sourceUrl = entry.sourceUrl;
        copy.sourceModified = entry.sourceModified;
        copy.sourceSize = entry.sourceSize;
        copy.fileHash = entry.fileHash;
        copy.contentHash = entry.contentHash;
        copy.parserVersion = entry.parserVersion;
        copy.binding = entry.binding.copy();
        copy.sectionCount = entry.sectionCount;
        copy.chars = entry.chars;
        copy.importedAt = entry.importedAt;
        copy.refreshedAt = entry.refreshedAt;
        copy.pointsHash = entry.pointsHash;
        return copy;
    }
}
