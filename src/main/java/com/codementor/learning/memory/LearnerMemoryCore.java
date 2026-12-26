package com.codementor.learning.memory;

import com.codementor.learning.memory.LearnerMemoryModels.Anchor;
import com.codementor.learning.memory.LearnerMemoryModels.Contribution;
import com.codementor.learning.memory.LearnerMemoryModels.Entry;
import com.codementor.learning.memory.LearnerMemoryModels.Kind;
import com.codementor.learning.memory.LearnerMemoryModels.ProjectFile;
import com.codementor.learning.memory.LearnerMemoryModels.SharedFile;
import com.codementor.learning.memory.LearnerMemoryModels.Source;
import com.codementor.learning.memory.LearnerMemoryModels.Status;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * The two learner-memory layers on disk. Every read and write runs on one single-thread executor in the order it
 * was requested, with atomic file replacement; an unreadable file is moved aside, never overwritten. State is only
 * touched on that thread; {@link #snapshot()} hands out an immutable copy for selection on any thread.
 *
 * <p>Project files are only ever addressed by the hash of the requesting project's key. Nothing here lists or
 * reads another project's file; the directory is only enumerated (names and times, never contents) to keep at
 * most {@link #MAX_PROJECT_FILES} files, and deleted as a whole by {@link #clearAll()}.
 */
public final class LearnerMemoryCore {
    public static final int MAX_ANCHORS = 80;
    public static final int MAX_PROJECT_FILES = 80;
    static final long MAX_SHARED_BYTES = 4L * 1024 * 1024;
    static final long MAX_PROJECT_BYTES = 1024L * 1024;
    private static final Pattern PROJECT_FILE = Pattern.compile("[a-f0-9]{32}\\.json");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    public interface Listener {
        void changed();
    }

    public record EntryView(String memoryId, String courseId, String knowledgePoint, String patternSummary,
                            List<Source> sources, int occurrences, int distinctSessions, Status status,
                            List<String> priorAngles, List<String> recentQuestions, int resolvedStreak,
                            long lastTriggeredAt) {
        static EntryView of(Entry entry) {
            List<Source> sources = new ArrayList<>();
            for (String source : entry.sources) {
                try {
                    sources.add(Source.valueOf(source));
                } catch (IllegalArgumentException ignored) {
                    // Unknown source written by a newer version.
                }
            }
            Status status = entry.status();
            return new EntryView(entry.memoryId, entry.courseId, entry.knowledgePoint, entry.patternSummary,
                    List.copyOf(sources), entry.occurrences, entry.distinctSessions,
                    status == null ? Status.ACTIVE : status, List.copyOf(entry.priorAngles),
                    List.copyOf(entry.recentQuestions), entry.resolvedStreak, entry.lastTriggeredAt);
        }

        public boolean mastered() { return status == Status.MASTERED; }
    }

    public record AnchorView(String memoryId, Source source, String courseId, String lessonId, String filePath,
                             String targetName, String targetIdentity, String issueSummary, String snippet, long at) {}

    /** Entries for display plus the anchors of the one project that asked. */
    public record View(List<EntryView> entries, Map<String, List<AnchorView>> anchors) {}

    private final Path sharedFile;
    private final Path projectDir;
    private final Executor io;
    private final Executor notifier;
    private final LongSupplier clock;
    private final Consumer<Throwable> errors;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> loaded = new CompletableFuture<>();
    // Storage thread only.
    private SharedFile shared;
    private final Map<String, ProjectFile> projects = new LinkedHashMap<>(8, 0.75f, true);
    private volatile List<EntryView> snapshot = List.of();

    public LearnerMemoryCore(Path sharedFile, Path projectDir, Executor io, Executor notifier, LongSupplier clock,
                             Consumer<Throwable> errors) {
        this.sharedFile = sharedFile;
        this.projectDir = projectDir;
        this.io = io;
        this.notifier = notifier;
        this.clock = clock;
        this.errors = errors;
    }

    public void addListener(Listener listener) { listeners.add(listener); }

    public void removeListener(Listener listener) { listeners.remove(listener); }

    /** Completes once the shared layer has been read; requests wait for it so selection never sees a half state. */
    public CompletableFuture<Void> ready() {
        if (!loaded.isDone()) io.execute(this::ensureLoaded);
        return loaded;
    }

    /** Immutable copy of the shared layer; empty until {@link #ready()} completes. */
    public List<EntryView> snapshot() {
        return snapshot;
    }

    // ------------------------------------------------------------------ changes

    /** Records one signal; {@code projectKey} is the requesting project (its anchor goes to that file only). */
    public CompletableFuture<Void> record(LearnerSignal signal, String projectKey) {
        return run(() -> {
            if (recordLocked(signal, projectKey)) publish();
        });
    }

    /**
     * Records a batch of signals with at most one shared-file write, one project-file write, and one UI
     * notification, avoiding write amplification when one review or assessment produces multiple signals.
     */
    public CompletableFuture<Void> recordAll(List<LearnerSignal> signals, String projectKey) {
        if (signals == null || signals.isEmpty()) return CompletableFuture.completedFuture(null);
        List<LearnerSignal> batch = List.copyOf(signals);
        return run(() -> {
            boolean sharedChanged = false;
            ProjectFile modifiedProject = null;
            for (LearnerSignal signal : batch) {
                Entry applied = applySignalLocked(signal);
                if (applied == null) continue;
                sharedChanged = true;
                ProjectFile updated = stageAnchorLocked(applied.memoryId, signal, projectKey, modifiedProject);
                if (updated != null) modifiedProject = updated;
            }
            if (!sharedChanged) return;
            writeShared();
            if (modifiedProject != null && projectKey != null) {
                cacheProject(projectKey, modifiedProject);
                writeProject(projectKey, modifiedProject);
            }
            publish();
        });
    }

    /** A suggestion marked as a false positive: its signals (and their anchors) are taken back. */
    public CompletableFuture<Void> exclude(String baseSignalId, String projectKey) {
        return run(() -> {
            LearnerMemoryLogic.exclude(shared, baseSignalId);
            // Written even when nothing was recorded yet: a late signal of this suggestion must stay out.
            writeShared();
            ProjectFile project = projectKey == null ? null : project(projectKey);
            if (project != null && project.anchors.removeIf(a -> LearnerMemoryLogic.matches(a.signalId, baseSignalId))) {
                writeProject(projectKey, project);
            }
            publish();
        });
    }

    /**
     * The false-positive mark was taken back: its kept signals count again. {@code again} is the suggestion's own
     * signal, recorded if it never was (for example it arrived after the mark) and used to put back its anchor.
     */
    public CompletableFuture<Void> restore(String baseSignalId, LearnerSignal again, String projectKey) {
        return run(() -> {
            boolean changed = !LearnerMemoryLogic.restore(shared, baseSignalId).isEmpty();
            if (again != null && !recordLocked(again, projectKey)) {
                String key = keyOf(again);
                Entry entry = key.isBlank() ? null : LearnerMemoryLogic.find(shared, LearnerMemoryLogic.memoryId(key));
                if (entry != null && !LearnerMemoryLogic.dormant(entry)) writeAnchor(entry.memoryId, again, projectKey);
            }
            writeShared();
            if (changed || again != null) publish();
        });
    }

    /**
     * A passed self-test: a positive signal for each open entry that this project's anchors tie to that lesson
     * (the self-test has no knowledge point of its own). Only {@code projectKey}'s file is read.
     */
    public CompletableFuture<Void> recordLessonPositive(String projectKey, String courseId, String lessonId,
                                                        String signalPrefix, String sessionKey) {
        return run(() -> {
            ProjectFile project = projectKey == null ? null : project(projectKey);
            if (project == null || courseId == null || lessonId == null || lessonId.isBlank()) return;
            Set<String> ids = new java.util.LinkedHashSet<>();
            for (Anchor anchor : project.anchors) {
                if (courseId.equals(anchor.courseId) && lessonId.equals(anchor.lessonId)) ids.add(anchor.memoryId);
            }
            boolean changed = false;
            for (String id : ids) {
                Entry entry = LearnerMemoryLogic.find(shared, id);
                if (entry == null || LearnerMemoryLogic.dormant(entry) || entry.status() == Status.MASTERED) continue;
                Contribution contribution = new Contribution();
                contribution.signalId = signalPrefix + ":" + id;
                contribution.source = Source.ASSESSMENT.name();
                contribution.kind = Kind.POSITIVE.name();
                contribution.sessionKey = LearnerMemoryLogic.sessionKey(sessionKey);
                contribution.at = clock.getAsLong();
                contribution.courseId = courseId;
                changed |= LearnerMemoryLogic.apply(shared, contribution, entry.knowledgeKey) != null;
            }
            if (changed) {
                writeShared();
                publish();
            }
        });
    }

    /** 「我已掌握」. */
    public CompletableFuture<Void> master(String memoryId) {
        return run(() -> {
            if (LearnerMemoryLogic.master(shared, memoryId, "user:" + UUID.randomUUID(), clock.getAsLong()) != null) {
                writeShared();
                publish();
            }
        });
    }

    /** Deletes an entry; this project's anchors of it go too, other projects' are pruned when they next load. */
    public CompletableFuture<Void> delete(String memoryId, String projectKey) {
        return run(() -> {
            boolean removed = shared.entries.removeIf(entry -> entry.memoryId.equals(memoryId));
            if (removed) writeShared();
            ProjectFile project = projectKey == null ? null : project(projectKey);
            if (project != null && project.anchors.removeIf(a -> a.memoryId.equals(memoryId))) {
                writeProject(projectKey, project);
            }
            if (removed) publish();
        });
    }

    /** Deletes both layers: the shared file and the whole project-memory directory. */
    public CompletableFuture<Void> clearAll() {
        return run(() -> {
            shared = new SharedFile();
            projects.clear();
            // Stop serving cleared summaries even if some files cannot be deleted.
            publish();
            Files.deleteIfExists(sharedFile);
            Files.deleteIfExists(temp(sharedFile));
            Path parent = sharedFile.getParent();
            if (parent != null && Files.isDirectory(parent)) {
                String prefix = sharedFile.getFileName() + ".unreadable-";
                try (DirectoryStream<Path> files = Files.newDirectoryStream(parent)) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        if (name.startsWith(prefix) && name.substring(prefix.length()).matches("[0-9]+")
                                && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file);
                    }
                }
            }
            if (Files.isDirectory(projectDir, LinkOption.NOFOLLOW_LINKS)) {
                try (DirectoryStream<Path> files = Files.newDirectoryStream(projectDir)) {
                    for (Path file : files) {
                        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file);
                    }
                }
                Files.deleteIfExists(projectDir);
            }
        });
    }

    /** Everything for the 「我的卡点」 list: all entries, and only {@code projectKey}'s anchors. */
    public CompletableFuture<View> view(String projectKey) {
        return supply(() -> {
            Map<String, List<AnchorView>> anchors = new LinkedHashMap<>();
            ProjectFile project = projectKey == null ? null : project(projectKey);
            if (project != null) {
                for (Anchor anchor : project.anchors) {
                    anchors.computeIfAbsent(anchor.memoryId, key -> new ArrayList<>()).add(view(anchor));
                }
                anchors.values().forEach(list -> list.sort(Comparator.comparingLong(AnchorView::at).reversed()));
            }
            return new View(snapshot, Map.copyOf(anchors));
        });
    }

    /** Completes after every change requested before it. */
    public CompletableFuture<Void> flush() {
        return run(() -> {});
    }

    // ------------------------------------------------------------------ storage thread

    private boolean recordLocked(LearnerSignal signal, String projectKey) throws IOException {
        Entry entry = applySignalLocked(signal);
        if (entry == null) return false;
        writeShared();
        writeAnchor(entry.memoryId, signal, projectKey);
        return true;
    }

    private Entry applySignalLocked(LearnerSignal signal) {
        if (signal == null || signal.kind() == null || signal.source() == null) return null;
        String label = LearnerMemorySanitizer.label(signal.knowledgePoint(), labelForbidden(signal));
        String key = LearnerMemoryLogic.knowledgeKey(label);
        if (key.isBlank()) return null;
        if (LearnerMemoryLogic.isExcluded(shared, signal.signalId())) return null;
        Contribution contribution = new Contribution();
        contribution.signalId = signal.signalId() == null ? "" : signal.signalId();
        contribution.source = signal.source().name();
        contribution.kind = signal.kind().name();
        contribution.sessionKey = LearnerMemoryLogic.sessionKey(signal.sessionKey());
        contribution.at = clock.getAsLong();
        contribution.courseId = signal.courseId() == null ? "" : signal.courseId();
        contribution.label = label;
        contribution.pattern = LearnerMemorySanitizer.pattern(signal.pattern(), signal.forbidden());
        contribution.angle = LearnerMemorySanitizer.angle(signal.angle(), signal.forbidden());
        contribution.question = LearnerMemorySanitizer.question(signal.question(), signal.forbidden());
        contribution.repeatedQuestion = signal.repeatedQuestion();
        contribution.unresolved = signal.unresolved();
        return LearnerMemoryLogic.apply(shared, contribution, key);
    }

    private ProjectFile stageAnchorLocked(String memoryId, LearnerSignal signal, String projectKey,
                                          ProjectFile staged) throws IOException {
        if (signal.anchor() == null || projectKey == null || signal.kind() != Kind.NEGATIVE) return null;
        ProjectFile project = staged != null ? staged : project(projectKey);
        if (project == null) project = new ProjectFile();
        Anchor anchor = anchor(memoryId, signal);
        project.anchors.removeIf(a -> a.signalId.equals(anchor.signalId));
        project.anchors.add(anchor);
        project.anchors.sort(Comparator.comparingLong(a -> a.at));
        while (project.anchors.size() > MAX_ANCHORS) project.anchors.remove(0);
        return project;
    }

    private String keyOf(LearnerSignal signal) {
        return LearnerMemoryLogic.knowledgeKey(LearnerMemorySanitizer.label(signal.knowledgePoint(), labelForbidden(signal)));
    }

    /** The signal's anchor, into the requesting project's own file only. */
    private void writeAnchor(String memoryId, LearnerSignal signal, String projectKey) throws IOException {
        ProjectFile project = stageAnchorLocked(memoryId, signal, projectKey, null);
        if (project == null) return;
        cacheProject(projectKey, project);
        writeProject(projectKey, project);
    }

    private void cacheProject(String projectKey, ProjectFile project) {
        projects.put(projectKey, project);
        while (projects.size() > 4) projects.remove(projects.keySet().iterator().next());
    }

    /** Labels name concepts: only the method and file names are removed from them, not every identifier. */
    private static List<String> labelForbidden(LearnerSignal signal) {
        List<String> names = new ArrayList<>();
        if (signal.anchor() != null) {
            if (signal.anchor().targetName() != null) names.add(signal.anchor().targetName());
            String file = signal.anchor().filePath();
            if (file != null && !file.isBlank()) {
                String name = Path.of(file.replace('\\', '/')).getFileName().toString();
                names.add(name);
                int dot = name.lastIndexOf('.');
                if (dot > 0) names.add(name.substring(0, dot));
            }
        }
        return names;
    }

    private Anchor anchor(String memoryId, LearnerSignal signal) {
        LearnerSignal.AnchorDraft draft = signal.anchor();
        Anchor anchor = new Anchor();
        anchor.memoryId = memoryId;
        anchor.signalId = signal.signalId() == null ? "" : signal.signalId();
        anchor.source = signal.source().name();
        anchor.courseId = value(draft.courseId());
        anchor.lessonId = value(draft.lessonId());
        anchor.filePath = value(draft.filePath());
        anchor.targetName = value(draft.targetName());
        anchor.targetIdentity = value(draft.targetIdentity());
        anchor.issueSummary = LearnerMemorySanitizer.issue(draft.issueSummary());
        anchor.snippet = LearnerMemorySanitizer.snippet(draft.snippet());
        anchor.at = clock.getAsLong();
        return anchor;
    }

    private static String value(String text) {
        return text == null ? "" : text;
    }

    private void ensureLoaded() {
        if (shared != null) return;
        try {
            shared = readShared();
            snapshot = views(shared);
        } catch (Throwable error) {
            shared = new SharedFile();
            errors.accept(error);
        } finally {
            loaded.complete(null);
        }
    }

    private SharedFile readShared() throws IOException {
        if (!Files.isRegularFile(sharedFile)) return new SharedFile();
        if (Files.size(sharedFile) > MAX_SHARED_BYTES) {
            errors.accept(new IOException("Learner memory was too large and was moved to " + quarantine(sharedFile).getFileName()));
            return new SharedFile();
        }
        try {
            SharedFile file = GSON.fromJson(Files.readString(sharedFile, StandardCharsets.UTF_8), SharedFile.class);
            if (file == null) return new SharedFile();
            file.normalize();
            for (Entry entry : file.entries) LearnerMemoryLogic.replay(entry, file.excludedSignals);
            return file;
        } catch (JsonParseException | IllegalStateException | java.nio.charset.CharacterCodingException unreadable) {
            errors.accept(new IOException("Learner memory was unreadable and was moved to "
                    + quarantine(sharedFile).getFileName(), unreadable));
            return new SharedFile();
        }
    }

    /** This project's file, with anchors of entries that no longer exist pruned. {@code null} when there is none. */
    private ProjectFile project(String projectKey) throws IOException {
        ProjectFile cached = projects.get(projectKey);
        if (cached != null) return cached;
        Path file = projectFile(projectKey);
        ProjectFile read = null;
        if (Files.isRegularFile(file)) {
            if (Files.size(file) > MAX_PROJECT_BYTES) {
                errors.accept(new IOException("Project memory was too large and was moved to " + quarantine(file).getFileName()));
            } else {
                try {
                    read = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), ProjectFile.class);
                    if (read != null) read.normalize();
                } catch (JsonParseException | IllegalStateException | java.nio.charset.CharacterCodingException unreadable) {
                    errors.accept(new IOException("Project memory was unreadable and was moved to "
                            + quarantine(file).getFileName(), unreadable));
                    read = null;
                }
            }
        }
        if (read == null) return null;
        Set<String> alive = new HashSet<>();
        for (Entry entry : shared.entries) alive.add(entry.memoryId);
        if (read.anchors.removeIf(anchor -> !alive.contains(anchor.memoryId))) writeProject(projectKey, read);
        cacheProject(projectKey, read);
        return read;
    }

    private void writeShared() throws IOException {
        write(sharedFile, GSON.toJson(shared));
    }

    private void writeProject(String projectKey, ProjectFile project) throws IOException {
        Path file = projectFile(projectKey);
        if (project.anchors.isEmpty()) {
            Files.deleteIfExists(file);
            return;
        }
        write(file, GSON.toJson(project));
        keepNewestProjectFiles(file);
    }

    /** At most {@link #MAX_PROJECT_FILES} project files: the least recently written go. Contents are never read. */
    private void keepNewestProjectFiles(Path current) throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(projectDir)) {
            for (Path file : stream) {
                if (PROJECT_FILE.matcher(file.getFileName().toString()).matches()
                        && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) files.add(file);
            }
        }
        if (files.size() <= MAX_PROJECT_FILES) return;
        files.sort(Comparator.comparingLong(LearnerMemoryCore::modified));
        int excess = files.size() - MAX_PROJECT_FILES;
        for (Path file : files) {
            if (excess <= 0) break;
            if (file.equals(current)) continue;
            Files.deleteIfExists(file);
            excess--;
        }
    }

    private static long modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException gone) {
            return 0;
        }
    }

    /** Same naming as the project profile store: first 16 bytes of SHA-256 of the project key, in hex. */
    public Path projectFile(String projectKey) {
        return projectDir.resolve(projectHash(projectKey) + ".json");
    }

    public static String projectHash(String projectKey) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((projectKey == null ? "" : projectKey).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (int i = 0; i < 16; i++) hex.append(String.format("%02x", hash[i]));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = temp(file);
        Files.writeString(temp, text, StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailure) {
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) {
                failure.addSuppressed(atomicFailure);
                Files.deleteIfExists(temp);
                throw failure;
            }
        }
    }

    private static Path temp(Path file) {
        return file.resolveSibling(file.getFileName() + ".tmp");
    }

    private Path quarantine(Path file) throws IOException {
        Path target = file.resolveSibling(file.getFileName() + ".unreadable-" + clock.getAsLong());
        Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    private static List<EntryView> views(SharedFile file) {
        List<EntryView> views = new ArrayList<>();
        for (Entry entry : file.entries) {
            if (!LearnerMemoryLogic.dormant(entry)) views.add(EntryView.of(entry));
        }
        return List.copyOf(views);
    }

    private static AnchorView view(Anchor anchor) {
        Source source;
        try {
            source = Source.valueOf(anchor.source);
        } catch (IllegalArgumentException unknown) {
            source = Source.REVIEW;
        }
        return new AnchorView(anchor.memoryId, source, anchor.courseId, anchor.lessonId, anchor.filePath,
                anchor.targetName, anchor.targetIdentity, anchor.issueSummary, anchor.snippet, anchor.at);
    }

    private void publish() {
        snapshot = views(shared);
        notifier.execute(() -> listeners.forEach(Listener::changed));
    }

    private interface Work {
        void run() throws Exception;
    }

    private interface Supply<T> {
        T get() throws Exception;
    }

    private CompletableFuture<Void> run(Work work) {
        return supply(() -> {
            work.run();
            return null;
        });
    }

    private <T> CompletableFuture<T> supply(Supply<T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        io.execute(() -> {
            if (future.isCancelled()) return;
            ensureLoaded();
            try {
                future.complete(work.get());
            } catch (Throwable error) {
                errors.accept(error);
                future.completeExceptionally(error);
            }
        });
        return future;
    }
}
