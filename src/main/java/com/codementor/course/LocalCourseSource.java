package com.codementor.course;

import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.Lesson;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scans selected local video files or course directories, detects episode order with natural numeric
 * sorting, and discovers sibling {@code .srt} / {@code .vtt} subtitle files. Pure Java; no IDE APIs.
 */
public final class LocalCourseSource {
    public static final int MAX_LESSONS = 1_000;
    private static final int MAX_SCAN_DEPTH = 8;
    public static final Set<String> VIDEO_EXTENSIONS = Set.of("mp4", "webm", "m4v", "mov", "mkv", "avi", "flv");
    private static final List<String> SUBTITLE_SUFFIXES = List.of(
            ".vtt", ".srt", ".zh.vtt", ".zh.srt", ".zh-cn.vtt", ".zh-cn.srt", ".chs.vtt", ".chs.srt");
    private static final Pattern EPISODE_MARKER = Pattern.compile(
            "(?i)(?:^|[\\s\\-_(\\[【（])(?:p|ep|e)\\s*0*(\\d{1,5})(?![0-9a-z])"
                    + "|第\\s*0*(\\d{1,5})\\s*[集讲课节话回]"
                    + "|^\\s*0*(\\d{1,5})(?:[\\s.\\-_、)）\\]】]|$)");
    private static final Pattern CN_EPISODE = Pattern.compile("第([零一二三四五六七八九十百]{1,5})[集讲课节话回]");

    public record ScannedLesson(String videoId, int detectedEpisode, String chapter, String title,
                                Path videoPath, @Nullable Path subtitlePath) {
        public String lessonId() { return CourseIds.lessonId(videoId, 1); }

        public String fileName() {
            return videoPath.getFileName() == null ? videoPath.toString() : videoPath.getFileName().toString();
        }
    }

    public record ScanResult(String suggestedTitle, String sourceRoot, boolean recursive,
                             List<ScannedLesson> lessons, boolean truncated, boolean hasDirectory) {
        public ScanResult(String suggestedTitle, String sourceRoot, boolean recursive,
                          List<ScannedLesson> lessons, boolean truncated) {
            this(suggestedTitle, sourceRoot, recursive, lessons, truncated, !sourceRoot.isEmpty());
        }
    }

    private LocalCourseSource() {}

    public static boolean isVideoFile(Path path) {
        if (path == null || path.getFileName() == null) return false;
        String ext = extension(path.getFileName().toString());
        return !ext.isEmpty() && VIDEO_EXTENSIONS.contains(ext);
    }

    public static ScanResult scan(List<Path> selections, boolean recursive) throws IOException {
        if (selections == null || selections.isEmpty()) {
            throw new IllegalArgumentException("请选择至少一个视频文件或课程文件夹。");
        }
        List<Path> normalized = new ArrayList<>();
        for (Path raw : selections) {
            if (raw != null && Files.exists(raw)) normalized.add(raw.toAbsolutePath().normalize());
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("所选视频文件或文件夹不存在。");
        }

        Path singleRootDir = normalized.size() == 1 && Files.isDirectory(normalized.get(0)) ? normalized.get(0) : null;
        String sourceRoot = singleRootDir == null ? "" : singleRootDir.toString();

        Map<String, Path> uniqueVideos = new LinkedHashMap<>();
        boolean[] truncated = {false};
        boolean hasDirectory = false;
        for (Path item : normalized) {
            if (Files.isRegularFile(item)) {
                if (isVideoFile(item)) addUnique(uniqueVideos, item, truncated);
            } else if (Files.isDirectory(item)) {
                hasDirectory = true;
                collectDirectory(item, recursive, uniqueVideos, truncated);
            }
            if (truncated[0]) break;
        }
        if (uniqueVideos.isEmpty()) {
            throw new IOException("所选位置未找到支持的视频文件（mp4 / webm / mkv / mov / m4v / avi / flv）。");
        }

        Path baseDir = singleRootDir != null ? singleRootDir : commonParent(uniqueVideos.values());
        Map<Path, Map<String, Path>> siblingCache = new HashMap<>();
        List<ScannedLesson> scanned = new ArrayList<>(uniqueVideos.size());
        for (Path videoFile : uniqueVideos.values()) {
            String chapter = chapterLabel(baseDir, videoFile);
            String fileName = videoFile.getFileName().toString();
            String stem = stripExtension(fileName);
            int episode = detectEpisodeNumber(stem);
            String displayTitle = chapter.isEmpty() ? stem : chapter + " / " + stem;
            String idSeed = singleRootDir != null
                    ? normalizeKey(singleRootDir.relativize(videoFile).toString())
                    : normalizeKey(videoFile.toString());
            Path subtitle = findSiblingSubtitle(videoFile, siblingCache);
            scanned.add(new ScannedLesson(CourseIds.localVideoId(idSeed), episode, chapter, displayTitle, videoFile, subtitle));
        }

        scanned.sort(lessonComparator());
        String suggestedTitle = suggestCourseTitle(singleRootDir, baseDir, scanned);
        return new ScanResult(suggestedTitle, sourceRoot, recursive, List.copyOf(scanned), truncated[0], hasDirectory);
    }

    public static Course buildCourse(String title, String sourceRoot, boolean recursive,
                                     List<ScannedLesson> selected) {
        String cleanTitle = title == null ? "" : title.strip();
        if (cleanTitle.isEmpty() || cleanTitle.length() > 150) {
            throw new IllegalArgumentException("请输入 1 至 150 字的课程名称。");
        }
        if (selected == null || selected.isEmpty()) {
            throw new IllegalArgumentException("请至少勾选 1 个视频文件。");
        }
        String cleanRoot = sourceRoot == null ? "" : sourceRoot.strip();
        String courseId;
        if (!cleanRoot.isEmpty()) {
            courseId = CourseIds.localCourseId("dir:" + normalizeKey(cleanRoot));
        } else {
            courseId = CourseIds.localCourseId("files:" + normalizeKey(selected.get(0).videoPath().toString())
                    + ":" + cleanTitle.toLowerCase(Locale.ROOT));
        }
        Course course = new Course(courseId, cleanTitle);
        course.sourceRoot = cleanRoot;
        course.recursive = recursive;
        Map<String, Lesson> deduplicated = new LinkedHashMap<>();
        for (ScannedLesson item : selected) {
            String subPath = item.subtitlePath() == null ? "" : item.subtitlePath().toAbsolutePath().normalize().toString();
            Lesson lesson = Lesson.local(item.videoId(), 1, item.title(),
                    item.videoPath().toAbsolutePath().normalize().toString(), subPath);
            deduplicated.putIfAbsent(lesson.id(), lesson);
            if (deduplicated.size() >= MAX_LESSONS) break;
        }
        course.lessons.addAll(deduplicated.values());
        return course;
    }

    /**
     * Sibling subtitles to import after a folder refresh: only for lessons that are new or had no subtitle
     * file yet. A subtitle the learner chose for an existing lesson is never replaced by a rescan.
     */
    public static List<ScannedLesson> subtitlesToImportOnRefresh(@Nullable CourseData.CourseView before,
                                                                 List<ScannedLesson> scanned) {
        List<ScannedLesson> result = new ArrayList<>();
        for (ScannedLesson item : scanned) {
            if (item.subtitlePath() == null) continue;
            CourseData.LessonView existing = before == null ? null : before.lesson(item.lessonId());
            if (existing == null || existing.subtitlePath() == null || existing.subtitlePath().isBlank()) {
                result.add(item);
            }
        }
        return result;
    }

    public static @Nullable Path findSiblingSubtitle(Path videoPath) {
        return findSiblingSubtitle(videoPath, new HashMap<>());
    }

    private static @Nullable Path findSiblingSubtitle(Path videoPath, Map<Path, Map<String, Path>> dirCache) {
        Path parent = videoPath.getParent();
        if (parent == null || videoPath.getFileName() == null) return null;
        Map<String, Path> entries = dirCache.computeIfAbsent(parent, LocalCourseSource::listSubtitleEntries);
        if (entries.isEmpty()) return null;
        String stemLower = stripExtension(videoPath.getFileName().toString()).toLowerCase(Locale.ROOT);
        for (String suffix : SUBTITLE_SUFFIXES) {
            Path found = entries.get(stemLower + suffix);
            if (found != null) return found;
        }
        return null;
    }

    private static Map<String, Path> listSubtitleEntries(Path dir) {
        Map<String, Path> map = new HashMap<>();
        try (var stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                if (LocalSubtitleParser.isSubtitleFile(file)) {
                    map.put(file.getFileName().toString().toLowerCase(Locale.ROOT), file.toAbsolutePath().normalize());
                }
            });
        } catch (IOException ignored) {
            // Unreadable sibling directory simply yields no auto-detected subtitles.
        }
        return map;
    }

    private static void collectDirectory(Path dir, boolean recursive, Map<String, Path> out, boolean[] truncated)
            throws IOException {
        int maxDepth = recursive ? MAX_SCAN_DEPTH : 1;
        Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), maxDepth, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path current, BasicFileAttributes attrs) {
                if (!current.equals(dir) && isIgnoredDir(current)) return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && isVideoFile(file)) {
                    addUnique(out, file.toAbsolutePath().normalize(), truncated);
                    if (truncated[0]) return FileVisitResult.TERMINATE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void addUnique(Map<String, Path> out, Path file, boolean[] truncated) {
        if (out.size() >= MAX_LESSONS) {
            truncated[0] = true;
            return;
        }
        out.putIfAbsent(normalizeKey(file.toString()), file);
    }

    private static boolean isIgnoredDir(Path dir) {
        Path name = dir.getFileName();
        if (name == null) return false;
        String text = name.toString();
        return text.startsWith(".") || "__MACOSX".equalsIgnoreCase(text);
    }

    private static Comparator<ScannedLesson> lessonComparator() {
        return (a, b) -> {
            int chapterCmp = comparePathSegments(a.chapter(), b.chapter());
            if (chapterCmp != 0) return chapterCmp;
            if (a.detectedEpisode() > 0 && b.detectedEpisode() > 0 && a.detectedEpisode() != b.detectedEpisode()) {
                return Integer.compare(a.detectedEpisode(), b.detectedEpisode());
            }
            return compareNatural(a.fileName(), b.fileName());
        };
    }

    static int comparePathSegments(String a, String b) {
        if (a.equals(b)) return 0;
        if (a.isEmpty()) return -1;
        if (b.isEmpty()) return 1;
        String[] left = a.split(" / ");
        String[] right = b.split(" / ");
        int min = Math.min(left.length, right.length);
        for (int i = 0; i < min; i++) {
            int cmp = compareNatural(left[i], right[i]);
            if (cmp != 0) return cmp;
        }
        return Integer.compare(left.length, right.length);
    }

    /** Natural alphanumeric comparator: treats embedded digit runs by numeric value (P2 < P10, Day2 < Day10). */
    public static int compareNatural(String a, String b) {
        int ia = 0, ib = 0;
        int la = a.length(), lb = b.length();
        while (ia < la && ib < lb) {
            char ca = a.charAt(ia);
            char cb = b.charAt(ib);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int startA = ia, startB = ib;
                while (ia < la && Character.isDigit(a.charAt(ia))) ia++;
                while (ib < lb && Character.isDigit(b.charAt(ib))) ib++;
                int numCmp = compareDigitRun(a, startA, ia, b, startB, ib);
                if (numCmp != 0) return numCmp;
            } else {
                int charCmp = Character.compare(Character.toLowerCase(ca), Character.toLowerCase(cb));
                if (charCmp != 0) return charCmp;
                ia++;
                ib++;
            }
        }
        return Integer.compare(la - ia, lb - ib);
    }

    private static int compareDigitRun(String a, int startA, int endA, String b, int startB, int endB) {
        int za = startA;
        while (za < endA - 1 && a.charAt(za) == '0') za++;
        int zb = startB;
        while (zb < endB - 1 && b.charAt(zb) == '0') zb++;
        int lenA = endA - za;
        int lenB = endB - zb;
        if (lenA != lenB) return Integer.compare(lenA, lenB);
        for (int i = 0; i < lenA; i++) {
            int cmp = Character.compare(a.charAt(za + i), b.charAt(zb + i));
            if (cmp != 0) return cmp;
        }
        return Integer.compare(endA - startA, endB - startB);
    }

    /** Extracts a positive episode number from common course naming patterns, or -1 if none matched. */
    public static int detectEpisodeNumber(String stem) {
        if (stem == null || stem.isBlank()) return -1;
        Matcher matcher = EPISODE_MARKER.matcher(stem);
        if (matcher.find()) {
            for (int g = 1; g <= 3; g++) {
                String group = matcher.group(g);
                if (group != null) {
                    try {
                        int value = Integer.parseInt(group);
                        if (value > 0) return value;
                    } catch (NumberFormatException ignored) {
                        return -1;
                    }
                }
            }
        }
        Matcher cn = CN_EPISODE.matcher(stem);
        if (cn.find()) {
            int parsed = parseChineseNumber(cn.group(1));
            if (parsed > 0) return parsed;
        }
        return -1;
    }

    private static int parseChineseNumber(String text) {
        int total = 0;
        int current = 0;
        for (char c : text.toCharArray()) {
            switch (c) {
                case '零' -> current = 0;
                case '一' -> current = 1;
                case '二' -> current = 2;
                case '三' -> current = 3;
                case '四' -> current = 4;
                case '五' -> current = 5;
                case '六' -> current = 6;
                case '七' -> current = 7;
                case '八' -> current = 8;
                case '九' -> current = 9;
                case '十' -> {
                    total += (current == 0 ? 1 : current) * 10;
                    current = 0;
                }
                case '百' -> {
                    total += (current == 0 ? 1 : current) * 100;
                    current = 0;
                }
                default -> { return -1; }
            }
        }
        return total + current;
    }

    private static String chapterLabel(@Nullable Path baseDir, Path videoFile) {
        if (baseDir == null) return "";
        Path parent = videoFile.getParent();
        if (parent == null || parent.equals(baseDir) || !parent.startsWith(baseDir)) return "";
        Path relative = baseDir.relativize(parent);
        List<String> parts = new ArrayList<>();
        for (Path segment : relative) {
            String name = segment.toString().strip();
            if (!name.isEmpty()) parts.add(name);
        }
        return String.join(" / ", parts);
    }

    private static @Nullable Path commonParent(Iterable<Path> files) {
        Path common = null;
        for (Path file : files) {
            Path parent = file.getParent();
            if (parent == null) return null;
            if (common == null) {
                common = parent;
            } else {
                while (common != null && !parent.startsWith(common)) {
                    common = common.getParent();
                }
                if (common == null) return null;
            }
        }
        return common;
    }

    private static String suggestCourseTitle(@Nullable Path singleRootDir, @Nullable Path baseDir,
                                             List<ScannedLesson> lessons) {
        if (singleRootDir != null && singleRootDir.getFileName() != null) {
            return singleRootDir.getFileName().toString();
        }
        if (baseDir != null && baseDir.getFileName() != null) {
            return baseDir.getFileName().toString();
        }
        return lessons.isEmpty() ? "本地课程" : lessons.get(0).title();
    }

    static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 && dot + 1 < fileName.length()
                ? fileName.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static String normalizeKey(String path) {
        return path.replace('\\', '/').toLowerCase(Locale.ROOT);
    }
}
