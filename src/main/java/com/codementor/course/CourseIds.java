package com.codementor.course;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Course and lesson identities.
 *
 * <p>Course IDs come from Bilibili metadata ({@code BV…}, {@code season:…}) or from manual imports
 * ({@code manual:BV…:title}, the 1.4–1.5 format, or {@code manual:BV…:title#suffix}). They can contain
 * user text, so they are never used directly as file names: every directory name is a digest.
 */
public final class CourseIds {
    public static final Pattern VIDEO = Pattern.compile("BV[a-zA-Z0-9]{10}");
    public static final Pattern LOCAL_VIDEO = Pattern.compile("local:[a-f0-9]{12,32}");
    private static final Pattern STORAGE_KEY = Pattern.compile("[a-f0-9]{32}");

    private CourseIds() {}

    public static String lessonId(String video, int part) {
        return video + ":" + part;
    }

    public static String localCourseId(String seed) {
        return "local:" + digest("local-course\u0000" + seed);
    }

    public static String localVideoId(String seed) {
        return "local:" + digest("local-video\u0000" + seed).substring(0, 16);
    }

    public static boolean isLocalCourse(String courseId) {
        return courseId != null && courseId.startsWith("local:");
    }

    public static boolean isLocalVideo(String video) {
        return video != null && LOCAL_VIDEO.matcher(video).matches();
    }

    /** Directory name for a course. Stable for the lifetime of the ID and safe on every file system. */
    public static String courseKey(String courseId) {
        return "c" + digest("course\u0000" + courseId);
    }

    /** Directory name for one lesson inside its course directory. */
    public static String lessonKey(String lessonId) {
        return "l" + digest("lesson\u0000" + lessonId);
    }

    /** True for names this class generates; used to refuse unexpected paths before deleting a directory. */
    public static boolean isStorageKey(String name) {
        return name != null && name.length() == 33 && (name.charAt(0) == 'c' || name.charAt(0) == 'l')
                && STORAGE_KEY.matcher(name.substring(1)).matches();
    }

    public static boolean isManual(String courseId) {
        return courseId != null && courseId.startsWith("manual:");
    }

    public static String digest(String text) {
        return HexFormat.of().formatHex(sha256(text), 0, 16);
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * Fingerprint of the shared material plus the handouts that cover the lesson. Without handouts
     * ({@code handoutHash} empty) it is exactly {@link #materialHash(String, String)}, so existing reports stay valid.
     */
    public static String materialHash(String notes, String subtitles, String handoutHash) {
        return withHandouts(materialHash(notes, subtitles), handoutHash);
    }

    /** Combines a stored notes/subtitles fingerprint with the lesson's handout fingerprint. */
    public static String withHandouts(String materialHash, String handoutHash) {
        String base = materialHash == null ? "" : materialHash;
        if (handoutHash == null || handoutHash.isEmpty()) return base;
        return digest("material+handouts\u0000" + base + "\u0000" + handoutHash);
    }

    /** Fingerprint of the shared material that an assessment was based on. */
    public static String materialHash(String notes, String subtitles) {
        String n = notes == null ? "" : notes.strip();
        String s = subtitles == null ? "" : subtitles.strip();
        if (n.isEmpty() && s.isEmpty()) return "";
        return digest("material\u0000" + n + "\u0000" + s);
    }
}
