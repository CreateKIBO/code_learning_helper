package com.codementor.course;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses local {@code .srt} and {@code .vtt} subtitle files into both CodeMentor's {@code [mm:ss]}
 * transcript format (for the subtitles tab and {@link CourseTutor}) and clean UTF-8 WebVTT (for
 * HTML5 {@code <track>} display in the local video player).
 */
public final class LocalSubtitleParser {
    private static final int MAX_SUBTITLE_BYTES = 8 * 1024 * 1024;
    private static final Pattern TIMING = Pattern.compile(
            "(?:(\\d{1,3}):)?([0-5]?\\d):([0-5]\\d)[.,](\\d{1,3})\\s*-->\\s*(?:(\\d{1,3}):)?([0-5]?\\d):([0-5]\\d)[.,](\\d{1,3})(?:\\s+.*)?");
    private static final Pattern INLINE_TAGS = Pattern.compile("<[^>]+>|\\{\\\\[^}]*}");

    public record Cue(int startMs, int endMs, String text) {
        public int startSeconds() { return Math.max(0, startMs / 1000); }
    }

    private LocalSubtitleParser() {}

    public static boolean isSubtitleFile(Path path) {
        if (path == null || path.getFileName() == null) return false;
        String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return lower.endsWith(".srt") || lower.endsWith(".vtt");
    }

    public static String readText(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("字幕文件不存在。");
        }
        long size = Files.size(file);
        if (size > MAX_SUBTITLE_BYTES) {
            throw new IOException("字幕文件过大（超过 8 MB）。");
        }
        byte[] bytes = Files.readAllBytes(file);
        return decode(bytes);
    }

    public static List<Cue> parse(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] blocks = normalized.split("\\n\\s*\\n");
        List<Cue> cues = new ArrayList<>();
        for (String block : blocks) {
            String trimmed = block.strip();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("WEBVTT") || trimmed.startsWith("NOTE")
                    || trimmed.startsWith("STYLE") || trimmed.startsWith("REGION")) {
                continue;
            }
            String[] lines = trimmed.split("\n");
            int timingIndex = -1;
            Matcher matched = null;
            for (int i = 0; i < Math.min(2, lines.length); i++) {
                Matcher candidate = TIMING.matcher(lines[i].strip());
                if (candidate.matches()) {
                    timingIndex = i;
                    matched = candidate;
                    break;
                }
            }
            if (matched == null || timingIndex + 1 >= lines.length) continue;
            int startMs = toMillis(matched.group(1), matched.group(2), matched.group(3), matched.group(4));
            int endMs = toMillis(matched.group(5), matched.group(6), matched.group(7), matched.group(8));
            if (endMs < startMs) endMs = startMs + 1000;
            StringBuilder text = new StringBuilder();
            for (int i = timingIndex + 1; i < lines.length; i++) {
                String clean = INLINE_TAGS.matcher(lines[i]).replaceAll("").replaceAll("\\s+", " ").strip();
                if (clean.isEmpty()) continue;
                if (!text.isEmpty()) text.append('\n');
                text.append(clean);
            }
            if (!text.isEmpty()) cues.add(new Cue(startMs, endMs, text.toString()));
        }
        return cues;
    }

    public static String toTranscript(Path file) throws IOException {
        String transcript = toTranscript(readText(file));
        if (transcript.isBlank()) throw new IOException("字幕文件中没有可识别的字幕内容。");
        return transcript;
    }

    public static String toTranscript(String raw) {
        List<Cue> cues = parse(raw);
        if (cues.isEmpty()) return "";
        StringBuilder result = new StringBuilder();
        for (Cue cue : cues) {
            String singleLine = cue.text().replace('\n', ' ').replaceAll("\\s+", " ").strip();
            if (singleLine.isEmpty()) continue;
            int seconds = cue.startSeconds();
            String line = String.format(Locale.ROOT, "[%02d:%02d] %s\n", seconds / 60, seconds % 60, singleLine);
            if (result.length() + line.length() > BilibiliCourseSource.MAX_MATERIAL_CHARS - 24) {
                result.append("（字幕过长，后续片段已省略）");
                break;
            }
            result.append(line);
        }
        return result.toString().strip();
    }

    public static String toWebVtt(Path file) throws IOException {
        return toWebVtt(readText(file));
    }

    public static String toWebVtt(String raw) {
        List<Cue> cues = parse(raw);
        StringBuilder out = new StringBuilder("WEBVTT\n\n");
        for (Cue cue : cues) {
            out.append(formatVttTime(cue.startMs())).append(" --> ").append(formatVttTime(cue.endMs())).append('\n')
                    .append(cue.text()).append("\n\n");
        }
        return out.toString();
    }

    private static String decode(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return utf8.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            Charset fallback = Charset.isSupported("GB18030") ? Charset.forName("GB18030") : StandardCharsets.UTF_8;
            return new String(bytes, fallback);
        }
    }

    private static int toMillis(String hours, String minutes, String seconds, String millis) {
        int h = hours == null ? 0 : Integer.parseInt(hours);
        int m = Integer.parseInt(minutes);
        int s = Integer.parseInt(seconds);
        int ms = switch (millis.length()) {
            case 1 -> Integer.parseInt(millis) * 100;
            case 2 -> Integer.parseInt(millis) * 10;
            default -> Integer.parseInt(millis.substring(0, 3));
        };
        return ((h * 3600) + (m * 60) + s) * 1000 + ms;
    }

    private static String formatVttTime(int ms) {
        int totalSeconds = Math.max(0, ms) / 1000;
        int millis = Math.max(0, ms) % 1000;
        int h = totalSeconds / 3600;
        int m = (totalSeconds / 60) % 60;
        int s = totalSeconds % 60;
        return String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", h, m, s, millis);
    }
}
