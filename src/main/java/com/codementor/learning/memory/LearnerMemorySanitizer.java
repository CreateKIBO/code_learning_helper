package com.codementor.learning.memory;

import com.codementor.course.handout.JavaSymbols;
import com.codementor.model.PrivacyFilter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns learner text into the code-free summaries the shared layer may keep: secrets masked, code blocks, inline
 * code, string literals, code lines and code-shaped tokens removed, names from the learner's code removed, cut to
 * length. The result can be empty; callers then store nothing.
 */
public final class LearnerMemorySanitizer {
    public static final int MAX_LABEL = 40;
    public static final int MAX_PATTERN = 80;
    public static final int MAX_ANGLE = 60;
    public static final int MAX_QUESTION = 120;
    public static final int MAX_SNIPPET = 300;
    public static final int MAX_ISSUE = 120;
    /** Data boundary of the prompts; never kept in memory text. */
    static final String DATA_BOUNDARY = "CODEMENTOR_DATA_7E2A1F6C";

    private static final Pattern FENCE = Pattern.compile("(```|~~~)[\\s\\S]*?(\\1|$)");
    private static final Pattern INLINE = Pattern.compile("`[^`\\n]*`?");
    private static final Pattern STRING = Pattern.compile("\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])'");
    /** Tokens that are code: calls, member access, indexing, operators, generics, camelCase or snake_case names. */
    private static final Pattern CODE_TOKEN = Pattern.compile(
            "[A-Za-z_$][\\w$]*(?:\\s*\\([^)\\n]*\\)|\\s*\\[[^\\]\\n]*\\]|(?:\\.[A-Za-z_$][\\w$]*(?:\\([^)\\n]*\\))?)+)"
                    + "|\\b[a-z]+[A-Z][\\w$]*\\b|\\b[A-Za-z]+_[\\w$]+\\b|[A-Za-z_$][\\w$]*<[^>\\n]*>"
                    + "|[^\\s\\u4e00-\\u9fff]*(?:==|!=|<=|>=|&&|\\|\\||\\+\\+|--|\\+=|-=|->|::|[;{}=])[^\\s\\u4e00-\\u9fff]*");
    private static final Pattern PATH = Pattern.compile("(?:[A-Za-z]:)?[\\w.\\-]*[/\\\\][\\w./\\\\\\-]+");
    private static final Pattern SPACES = Pattern.compile("[ \\t\\u3000]+");

    /** Names every Java learner writes; removing them from summaries would only make them unreadable. */
    private static final Set<String> COMMON_NAMES = Set.of("String", "Integer", "Long", "Double", "Boolean", "Object",
            "List", "ArrayList", "LinkedList", "Map", "HashMap", "Set", "HashSet", "Arrays", "Collections", "System",
            "Math", "Optional", "Stream", "Exception", "RuntimeException", "NullPointerException", "Scanner",
            "StringBuilder", "Iterator", "Override", "length", "size", "get", "set", "add", "put", "equals",
            "hashCode", "toString", "println", "print", "out", "main", "args", "null", "true", "false", "this",
            "Thread", "Runnable", "int", "char", "byte", "short", "float", "double", "boolean", "void");

    private LearnerMemorySanitizer() {}

    /**
     * Names from the learner's code that must not reach the shared layer: identifiers of {@code code} except the
     * few every learner writes, plus the given method or file names.
     */
    public static List<String> forbiddenNames(String code, String... names) {
        List<String> forbidden = new ArrayList<>();
        for (String symbol : JavaSymbols.extract(code == null ? "" : code)) {
            for (String part : symbol.split("\\.")) {
                if (part.length() >= 2 && !COMMON_NAMES.contains(part) && !forbidden.contains(part)) forbidden.add(part);
            }
        }
        for (String name : names) {
            if (name == null || name.isBlank()) continue;
            for (String part : name.split("[.#/\\\\()\\s,]+")) {
                if (part.length() >= 2 && !COMMON_NAMES.contains(part) && !forbidden.contains(part)) forbidden.add(part);
            }
        }
        return forbidden;
    }

    public static String label(String text, List<String> forbidden) {
        return clean(text, forbidden, MAX_LABEL);
    }

    public static String pattern(String text, List<String> forbidden) {
        return clean(text, forbidden, MAX_PATTERN);
    }

    public static String angle(String text, List<String> forbidden) {
        return clean(firstSentence(text), forbidden, MAX_ANGLE);
    }

    public static String question(String text, List<String> forbidden) {
        return clean(text, forbidden, MAX_QUESTION);
    }

    /** Masked code for the project layer only; line breaks kept, never more than {@link #MAX_SNIPPET} characters. */
    public static String snippet(String code) {
        String masked = PrivacyFilter.mask(code == null ? "" : code);
        if (masked == null) return "";
        masked = masked.replace(DATA_BOUNDARY, "CODEMENTOR_DATA_REMOVED").strip();
        return cut(masked, MAX_SNIPPET);
    }

    /** Masked, single-line, for the project layer only. */
    public static String issue(String text) {
        String masked = PrivacyFilter.mask(text == null ? "" : text);
        if (masked == null) return "";
        return cut(SPACES.matcher(masked.replace('\n', ' ')).replaceAll(" ").strip()
                .replace(DATA_BOUNDARY, "CODEMENTOR_DATA_REMOVED"), MAX_ISSUE);
    }

    /** The shared-layer cleaning. */
    static String clean(String text, List<String> forbidden, int max) {
        if (text == null || text.isBlank()) return "";
        // No NFKC here: it would turn Chinese punctuation into code punctuation.
        String value = PrivacyFilter.mask(text);
        if (value == null) return "";
        value = value.replace(DATA_BOUNDARY, " ");
        value = FENCE.matcher(value).replaceAll(" ");
        List<String> lines = new ArrayList<>();
        for (String line : value.split("\\R")) {
            if (line.isBlank() || JavaSymbols.looksLikeCode(line)) continue;
            lines.add(line.strip());
        }
        value = String.join(" ", lines);
        value = INLINE.matcher(value).replaceAll(" ");
        value = STRING.matcher(value).replaceAll(" ");
        value = PATH.matcher(value).replaceAll(" ");
        value = CODE_TOKEN.matcher(value).replaceAll(" ");
        if (forbidden != null && !forbidden.isEmpty()) {
            List<String> names = new ArrayList<>(forbidden);
            names.sort(Comparator.comparingInt(String::length).reversed());
            for (String name : names) {
                if (name == null || name.length() < 2) continue;
                value = Pattern.compile("(?<![\\w$])" + Pattern.quote(name) + "(?![\\w$])").matcher(value)
                        .replaceAll(Matcher.quoteReplacement(" "));
            }
        }
        value = value.replace("***", " ");
        value = SPACES.matcher(value).replaceAll(" ").strip();
        value = value.replaceAll("\\s+([，。；：、,.;:！？!?）)])", "$1").replaceAll("([（(])\\s+", "$1");
        value = value.replaceAll("^[，。；：、,.;:\\s]+|[，；：、,;:\\s]+$", "");
        // Nothing but punctuation or a stray letter is not a summary.
        if (value.codePoints().noneMatch(point -> Character.isIdeographic(point) || Character.isLetter(point))) return "";
        return cut(value, max);
    }

    private static String firstSentence(String text) {
        if (text == null) return "";
        String value = text.strip();
        int end = -1;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '\n') {
                end = i;
                break;
            }
        }
        return end > 0 ? value.substring(0, end) : value;
    }

    static String cut(String value, int max) {
        if (value.length() <= max) return value;
        int end = max - 1;
        if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + "…";
    }
}
