package com.codementor.course;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * File operations for {@code <config>/codementor/courses}. Every method runs on the library's single
 * storage thread, so this class has no locking of its own.
 *
 * <p>Writes carry a sequence number assigned when the change was accepted. A write whose sequence is
 * older than the last one completed for the same file is skipped, so a delayed save can never replace a
 * newer edit.
 */
final class CourseStore {
    static final String CATALOG = "catalog.json";
    static final String NOTES = "notes.md";
    static final String SUBTITLES = "subtitles.txt";
    static final String CONVERSATION = "conversation.json";
    static final String VERSIONS = "versions.json";
    static final String HANDOUTS_INDEX = "handouts-index.json";
    static final String HANDOUTS_DIR = "handouts";
    static final String HANDOUT_POINTS = CourseHandoutPoints.FILE;
    private static final long MAX_FILE = 16L * 1024 * 1024;

    /** Attempts for the final replace; Windows virus scanners and indexers briefly lock just-written files. */
    static final int REPLACE_ATTEMPTS = 5;

    /** Replaces {@code target} with {@code source}. */
    interface Mover {
        void move(Path source, Path target) throws IOException;
    }

    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final Path root;
    private final Map<Path, Long> written = new HashMap<>();
    private final Mover mover;
    private final Sleeper sleeper;

    CourseStore(Path root) {
        this(root, CourseStore::atomicReplace, Thread::sleep);
    }

    CourseStore(Path root, Mover mover, Sleeper sleeper) {
        this.root = root;
        this.mover = mover;
        this.sleeper = sleeper;
    }

    private static void atomicReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    Path root() { return root; }

    Path catalog() { return root.resolve(CATALOG); }

    Path courseDir(String courseId) {
        return root.resolve(CourseIds.courseKey(courseId));
    }

    /** A course-level file (the question memory) next to the course's lesson directories. */
    Path courseFile(String courseId, String name) {
        return courseDir(courseId).resolve(name);
    }

    /** {@code <courseKey>/handouts-index.json}: the course's handout documents and their bindings. */
    Path handoutsIndex(String courseId) {
        return courseFile(courseId, HANDOUTS_INDEX);
    }

    /** {@code <courseKey>/handout-points.json}: generated learning points, one level below the course directory. */
    Path handoutPointsFile(String courseId) {
        return courseFile(courseId, HANDOUT_POINTS);
    }

    /**
     * {@code <courseKey>/handouts/<docKey>.json}, two levels below the course directory, within the depth that
     * {@link #deleteCourse} removes. Only {@code h} + 32 hex digits is accepted as a document key.
     */
    Path handoutFile(String courseId, String docKey) {
        if (!com.codementor.course.handout.HandoutKeys.isDocKey(docKey)) {
            throw new IllegalArgumentException("Unexpected handout key");
        }
        return courseDir(courseId).resolve(HANDOUTS_DIR).resolve(docKey + ".json");
    }

    /** Deletes a derived file so it is rebuilt from its sources; a later write with any sequence may recreate it. */
    void delete(Path file) throws IOException {
        Files.deleteIfExists(file);
        written.remove(file);
    }

    Path lessonFile(String courseId, String lessonId, String name) {
        return courseDir(courseId).resolve(CourseIds.lessonKey(lessonId)).resolve(name);
    }

    /** Returns {@code null} when the file does not exist. */
    String read(Path file) throws IOException {
        try {
            if (Files.size(file) > MAX_FILE) throw new IOException("Course file is too large: " + file.getFileName());
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    /** Atomically replaces {@code file} unless a newer sequence was already written. */
    boolean write(Path file, String text, long sequence) throws IOException {
        Long previous = written.get(file);
        if (previous != null && previous > sequence) return false;
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling("." + file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            replaceWithRetry(temp, file);
        } finally {
            Files.deleteIfExists(temp);
        }
        written.put(file, sequence);
        return true;
    }

    /**
     * On Windows a replace fails with {@code AccessDeniedException} (or another {@code FileSystemException})
     * while a scanner, indexer or sync client holds the target open. Those locks last milliseconds, so retry
     * with a short backoff on this background thread before reporting the write as failed.
     */
    private void replaceWithRetry(Path temp, Path file) throws IOException {
        long delay = 25;
        for (int attempt = 1; ; attempt++) {
            try {
                mover.move(temp, file);
                return;
            } catch (java.nio.file.NoSuchFileException missing) {
                throw missing;
            } catch (java.nio.file.FileSystemException locked) {
                if (attempt >= REPLACE_ATTEMPTS) throw locked;
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw locked;
                }
                delay *= 2;
            }
        }
    }

    /** Moves an unreadable file aside instead of overwriting the only copy of the learner's data. */
    Path quarantine(Path file) throws IOException {
        Path target = file.resolveSibling(file.getFileName() + ".unreadable-" + System.currentTimeMillis());
        Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    /** Deletes one course directory. Only digest-named directories directly below the root are touched. */
    void deleteCourse(String courseId) throws IOException {
        Path dir = courseDir(courseId);
        if (!dir.getParent().equals(root) || !CourseIds.isStorageKey(dir.getFileName().toString())) {
            throw new IOException("Refusing to delete an unexpected course path");
        }
        written.keySet().removeIf(path -> path.startsWith(dir));
        deleteTree(dir, 0);
    }

    private static void deleteTree(Path dir, int depth) throws IOException {
        if (!Files.isDirectory(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(dir);
            return;
        }
        if (depth > 3) throw new IOException("Unexpected nesting in the course directory");
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dir)) {
            for (Path child : children) deleteTree(child, depth + 1);
        }
        Files.deleteIfExists(dir);
    }
}
