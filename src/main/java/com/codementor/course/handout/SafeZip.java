package com.codementor.course.handout;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Bounded reads from an Office Open XML package. Nothing is extracted to disk; only the named XML parts are
 * read into memory, and every read counts against limits that stop zip bombs before they expand.
 */
final class SafeZip implements Closeable {
    static final int MAX_ENTRIES = 4_000;
    static final long MAX_ENTRY_BYTES = 8L * 1024 * 1024;
    static final long MAX_TOTAL_BYTES = 20L * 1024 * 1024;
    /** Expansion ratio that is refused once an entry has produced more than {@link #RATIO_FLOOR} bytes. */
    static final long MAX_RATIO = 100;
    static final long RATIO_FLOOR = 1024L * 1024;

    private final ZipFile zip;
    private final Map<String, byte[]> parts = new HashMap<>();
    private long total;

    /** A remote package stays in memory. Count even discarded media while streaming past it. */
    static SafeZip fromBytes(byte[] bytes, BooleanSupplier cancelled) throws HandoutException {
        SafeZip result = new SafeZip(null);
        long expanded = 0;
        int count = 0;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer = new byte[8192];
            for (ZipEntry entry; (entry = in.getNextEntry()) != null;) {
                if (++count > MAX_ENTRIES) throw new HandoutException(HandoutException.ZIP_LIMIT);
                String name = entry.getName();
                if (!isSafeName(name)) throw new HandoutException(HandoutException.UNSAFE_ENTRY);
                boolean keep = name.endsWith(".xml") || name.endsWith(".rels");
                var part = new java.io.ByteArrayOutputStream();
                int size = 0;
                for (int n; (n = in.read(buffer)) >= 0;) {
                    if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
                    size += n;
                    expanded += n;
                    if (size > MAX_ENTRY_BYTES || expanded > MAX_TOTAL_BYTES) throw new HandoutException(HandoutException.ZIP_LIMIT);
                    if (keep) part.write(buffer, 0, n);
                }
                if (size > RATIO_FLOOR && entry.getCompressedSize() > 0 && size / entry.getCompressedSize() > MAX_RATIO) {
                    throw new HandoutException(HandoutException.ZIP_LIMIT);
                }
                if (keep && result.parts.put(name, part.toByteArray()) != null) throw new HandoutException(HandoutException.UNREADABLE);
            }
            return result;
        } catch (HandoutException refused) {
            throw refused;
        } catch (IOException | IllegalArgumentException damaged) {
            throw new HandoutException(HandoutException.UNREADABLE, damaged);
        }
    }

    private SafeZip(ZipFile zip) {
        this.zip = zip;
    }

    static SafeZip open(Path file) throws HandoutException {
        ZipFile zip;
        try {
            zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8);
        } catch (ZipException | IllegalArgumentException damaged) {
            throw new HandoutException(HandoutException.UNREADABLE, damaged);
        } catch (IOException unreadable) {
            throw new HandoutException(HandoutException.UNREADABLE, unreadable);
        }
        SafeZip safe = new SafeZip(zip);
        try {
            if (zip.size() > MAX_ENTRIES) throw new HandoutException(HandoutException.ZIP_LIMIT);
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                if (!isSafeName(entries.nextElement().getName())) throw new HandoutException(HandoutException.UNSAFE_ENTRY);
            }
            return safe;
        } catch (HandoutException refused) {
            safe.close();
            throw refused;
        } catch (RuntimeException damaged) {
            safe.close();
            throw new HandoutException(HandoutException.UNREADABLE, damaged);
        }
    }

    static boolean isSafeName(String name) {
        if (name == null || name.isEmpty() || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) return false;
        if (name.startsWith("/") || name.length() > 1 && name.charAt(1) == ':') return false;
        for (String part : name.split("/")) if (part.equals("..")) return false;
        return true;
    }

    boolean has(String name) {
        return zip == null ? parts.containsKey(name) : zip.getEntry(name) != null;
    }

    /** The part's bytes, or {@code null} when the package has no such part. */
    byte[] read(String name) throws HandoutException {
        if (zip == null) {
            byte[] bytes = parts.get(name);
            if (bytes != null && (total += bytes.length) > MAX_TOTAL_BYTES) throw new HandoutException(HandoutException.ZIP_LIMIT);
            return bytes;
        }
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) return null;
        if (entry.getSize() > MAX_ENTRY_BYTES) throw new HandoutException(HandoutException.ZIP_LIMIT);
        long compressed = entry.getCompressedSize();
        try (InputStream in = zip.getInputStream(entry)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
                    (int) Math.min(Math.max(entry.getSize(), 8_192), 1 << 20));
            byte[] buffer = new byte[16_384];
            long read = 0;
            for (int n; (n = in.read(buffer)) > 0; ) {
                read += n;
                total += n;
                if (read > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) throw new HandoutException(HandoutException.ZIP_LIMIT);
                if (read > RATIO_FLOOR && compressed > 0 && read / compressed > MAX_RATIO) {
                    throw new HandoutException(HandoutException.ZIP_LIMIT);
                }
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (HandoutException refused) {
            throw refused;
        } catch (IOException | RuntimeException damaged) {
            throw new HandoutException(HandoutException.UNREADABLE, damaged);
        }
    }

    long totalRead() { return total; }

    @Override
    public void close() {
        try {
            if (zip != null) zip.close();
            parts.clear();
        } catch (IOException ignored) {
            // Nothing was written; the handle is released either way.
        }
    }
}
