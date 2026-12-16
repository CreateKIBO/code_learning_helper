package com.codementor.course;

import com.codementor.model.PrivacyFilter;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewMode;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * 跟课提问附带的项目配置文件片段：XML、YAML、properties、Gradle、TOML、JSON 这类文本配置。有选区时附带选区，
 * 没有选区时附带光标附近的几十行；两者都有长度上限。只做文本截取，不解析文件结构；脱敏、排除规则和发送预览
 * 都沿用 Java 代码的那一套。Java 文件不走这里。
 */
public final class ConfigFileContext {
    public static final int MAX_SELECTION_CHARS = 6_000;
    public static final int NEARBY_LINES_EACH_SIDE = 15;
    public static final int MAX_NEARBY_CHARS = 2_500;

    private ConfigFileContext() {}

    /** The text configuration files attached to a question; anything else (and Java) returns {@code null}. */
    public enum Kind {
        XML("XML"),
        YAML("YAML"),
        PROPERTIES("properties"),
        GRADLE("Gradle 构建脚本"),
        TOML("TOML"),
        JSON("JSON");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public static @Nullable Kind kindOf(@Nullable String fileName) {
        if (fileName == null) return null;
        String name = fileName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".gradle") || name.endsWith(".gradle.kts")) return Kind.GRADLE;
        if (name.endsWith(".xml")) return Kind.XML;
        if (name.endsWith(".yml") || name.endsWith(".yaml")) return Kind.YAML;
        if (name.endsWith(".properties")) return Kind.PROPERTIES;
        if (name.endsWith(".toml")) return Kind.TOML;
        if (name.endsWith(".json")) return Kind.JSON;
        return null;
    }

    /** The attached text, its 1-based lines, whether it is the learner's selection, and whether it was shortened. */
    public record Excerpt(String text, int startLine, int endLine, boolean selection, boolean truncated) {}

    /**
     * The selection (its first {@link #MAX_SELECTION_CHARS} characters, ending on a whole line when possible), or
     * without one the lines around the caret within {@link #MAX_NEARBY_CHARS}. {@code null} when there is nothing
     * but whitespace.
     */
    public static @Nullable Excerpt excerpt(String text, int selectionStart, int selectionEnd, int caret,
                                            boolean hasSelection) {
        if (text == null || text.isBlank()) return null;
        int length = text.length();
        if (hasSelection) {
            int start = clamp(selectionStart, length);
            int end = clamp(selectionEnd, length);
            if (end > start && !text.substring(start, end).isBlank()) {
                boolean truncated = end - start > MAX_SELECTION_CHARS;
                if (truncated) {
                    int cut = start + MAX_SELECTION_CHARS;
                    int lineEnd = text.lastIndexOf('\n', cut - 1);
                    end = lineEnd > start ? lineEnd : cut;
                }
                String selected = text.substring(start, end);
                return new Excerpt(selected, lineOf(text, start), lineOf(text, Math.max(start, end - 1)), true, truncated);
            }
        }
        int offset = clamp(caret, length);
        int caretLine = lineOf(text, offset) - 1;
        int[] starts = lineStarts(text);
        int first = Math.max(0, caretLine - NEARBY_LINES_EACH_SIDE);
        int last = Math.min(starts.length - 1, caretLine + NEARBY_LINES_EACH_SIDE);
        boolean truncated = false;
        while (first < last && end(text, starts, last) - starts[first] > MAX_NEARBY_CHARS) {
            if (caretLine - first >= last - caretLine) first++;
            else last--;
        }
        int from = starts[first];
        int to = end(text, starts, last);
        if (to - from > MAX_NEARBY_CHARS) {
            // One very long line (minified JSON, a long XML line): a window around the caret.
            from = Math.max(from, Math.min(offset - MAX_NEARBY_CHARS / 2, to - MAX_NEARBY_CHARS));
            to = Math.min(to, from + MAX_NEARBY_CHARS);
            truncated = true;
        }
        String nearby = text.substring(from, to);
        if (nearby.isBlank()) return null;
        return new Excerpt(nearby, first + 1, last + 1, false, truncated);
    }

    /**
     * The context sent instead of Java's: the file path, its kind and the attached lines. {@code targetName} and the
     * code are the excerpt itself; there is no method, so nothing here can be bound as practice.
     */
    public static ReviewContext context(String relativePath, boolean insideProject, Kind kind, Excerpt excerpt,
                                        long documentStamp) {
        // Configuration files keep secrets in XML elements and name/key attributes, YAML block scalars and Gradle
        // space-separated arguments, which the usual masking (applied again when the request is built) does not recognise.
        String text = PrivacyFilter.maskConfig(excerpt.text());
        String fileName = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        String range = (excerpt.selection() ? "选中的" : "光标附近的") + lines(excerpt);
        String header = "文件：" + relativePath + "（" + kind.label() + " 配置）\n范围：" + range
                + (excerpt.truncated() ? (excerpt.selection() ? "（选区过长，只保留前一部分）" : "（行过长，只保留光标附近）") : "");
        return new ReviewContext(relativePath, fileName + " " + range, text,
                header + "\n" + text, excerpt.truncated(),
                documentStamp, CourseIds.digest(text),
                -1, -1, null, "", ReviewMode.REVIEW, List.of(), List.of(), insideProject);
    }

    private static String lines(Excerpt excerpt) {
        return excerpt.startLine() == excerpt.endLine()
                ? "第 " + excerpt.startLine() + " 行"
                : "第 " + excerpt.startLine() + "–" + excerpt.endLine() + " 行";
    }

    private static int clamp(int offset, int length) {
        return Math.max(0, Math.min(offset, length));
    }

    /** 1-based line of {@code offset}. */
    private static int lineOf(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < text.length(); i++) if (text.charAt(i) == '\n') line++;
        return line;
    }

    private static int[] lineStarts(String text) {
        int count = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') count++;
        int[] starts = new int[count];
        int line = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') starts[line++] = i + 1;
        return starts;
    }

    /** End offset of line {@code index}, without its line break. */
    private static int end(String text, int[] starts, int index) {
        return index + 1 < starts.length ? starts[index + 1] - 1 : text.length();
    }
}
