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
    private static final long MAX_FILE = 16L * 1024 * 1024;

    private final Path root;
    private final Map<Path, Long> written = new HashMap<>();

    CourseStore(Path root) {
        this.root = root;
    }

    Path root() { return root; }

    Path catalog() { return root.resolve(CATALOG); }

    Path courseDir(String courseId) {
        return root.resolve(CourseIds.courseKey(courseId));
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
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        written.put(file, sequence);
        return true;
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
