package com.codementor.learning.export;

import com.codementor.model.PrivacyFilter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Privacy and size bounds applied before anything is written. */
public final class StructuredExportSanitizer {
    public static final int MAX_NOTE_CHARS = 20_000;
    public static final int MAX_SNIPPET_CHARS = 300;
    public static final int MAX_TEXT_CHARS = 2_000;
    public static final int MAX_EXPORT_CHARS = 4_000_000;
    public static final int MAX_COURSES = 200;
    public static final int MAX_LESSONS = 500;
    public static final int MAX_MEMORY_ENTRIES = 500;
    public static final int MAX_ANCHORS_PER_ENTRY = 20;

    private StructuredExportSanitizer() {}

    public static String text(String value, int limit) {
        if (value == null || value.isBlank()) return "";
        String masked = PrivacyFilter.mask(value);
        if (masked.length() <= limit) return masked;
        return masked.substring(0, limit);
    }

    public static String notes(String value) {
        return text(value, MAX_NOTE_CHARS);
    }

    public static String snippet(String value) {
        return text(value, MAX_SNIPPET_CHARS);
    }

    /** Project-relative path only. Absolute paths, parent traversal and empty values are dropped. */
    public static String relativePath(String filePath) {
        if (filePath == null || filePath.isBlank()) return "";
        String path = filePath.replace('\\', '/').strip();
        if (path.startsWith("/") || path.startsWith("~") || path.contains("://")) return "";
        if (path.length() >= 2 && Character.isLetter(path.charAt(0)) && path.charAt(1) == ':') return "";
        try {
            Path parsed = Path.of(path);
            if (parsed.isAbsolute()) return "";
            for (Path part : parsed) {
                if ("..".equals(part.toString())) return "";
            }
        } catch (RuntimeException invalid) {
            return "";
        }
        return path;
    }

    public static boolean looksLikeSecretField(String name) {
        if (name == null) return false;
        String key = name.toLowerCase(Locale.ROOT);
        return key.contains("apikey") || key.contains("api_key") || key.contains("cookie")
                || key.contains("password") || key.equals("localpath") || key.equals("subtitlepath")
                || key.equals("sourceroot") || key.equals("sourcepath") || key.equals("projectkey");
    }

    public static List<String> texts(List<String> values, int limitEach) {
        if (values == null || values.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (String value : values) {
            String cleaned = text(value, limitEach);
            if (!cleaned.isBlank()) out.add(cleaned);
        }
        return List.copyOf(out);
    }
}
