package com.codementor.lang;

import java.util.ArrayList;
import java.util.List;

/**
 * Source text of a brace language (Go, C, C++) with comments, the contents of string and character literals and (for
 * C/C++) preprocessor lines replaced by spaces. Offsets and line breaks are kept, so braces, parentheses and keywords
 * can be scanned without being fooled by {@code "}"} or {@code // {}.
 */
final class CodeText {
    enum Dialect { GO, C_FAMILY }

    final String text;
    final char[] clean;
    private final int[] lineStarts;

    private CodeText(String text, char[] clean) {
        this.text = text;
        this.clean = clean;
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || (c == '\r' && (i + 1 >= text.length() || text.charAt(i + 1) != '\n'))) starts.add(i + 1);
        }
        if (starts.size() > 1 && starts.get(starts.size() - 1) == text.length()) starts.remove(starts.size() - 1);
        lineStarts = new int[starts.size()];
        for (int i = 0; i < lineStarts.length; i++) lineStarts[i] = starts.get(i);
    }

    static CodeText of(String text, Dialect dialect) {
        char[] clean = text.toCharArray();
        int n = clean.length;
        int i = 0;
        boolean lineStart = true;
        while (i < n) {
            char c = clean[i];
            if (c == '\n') {
                lineStart = true;
                i++;
                continue;
            }
            if (dialect == Dialect.C_FAMILY && lineStart && c == '#') {
                i = blankPreprocessor(clean, i);
                continue;
            }
            if (c != ' ' && c != '\t' && c != '\r' && c != '\f') lineStart = false;
            if (c == '/' && i + 1 < n && clean[i + 1] == '/') {
                while (i < n && clean[i] != '\n') blank(clean, i++);
            } else if (c == '/' && i + 1 < n && clean[i + 1] == '*') {
                int end = indexOf(clean, "*/", i + 2);
                int stop = end < 0 ? n : end + 2;
                while (i < stop) blank(clean, i++);
            } else if (c == '"' && dialect == Dialect.C_FAMILY && isRawStringStart(clean, i)) {
                i = blankRawString(clean, i);
            } else if (c == '"') {
                i = blankQuoted(clean, i, '"');
            } else if (c == '\'' && !(dialect == Dialect.C_FAMILY && i > 0 && Character.isDigit(clean[i - 1]))) {
                // A C++14 digit separator (1'000) is not a character literal.
                i = blankQuoted(clean, i, '\'');
            } else if (c == '`' && dialect == Dialect.GO) {
                int end = i + 1;
                while (end < n && clean[end] != '`') end++;
                for (int k = i + 1; k < Math.min(end, n); k++) blank(clean, k);
                i = Math.min(end + 1, n);
            } else {
                i++;
            }
        }
        return new CodeText(text, clean);
    }

    /** Blanks a {@code #} directive and its backslash-continued lines; returns the index of the line break after it. */
    private static int blankPreprocessor(char[] clean, int i) {
        int n = clean.length;
        while (i < n && clean[i] != '\n') {
            if (clean[i] == '\\' && continuesLine(clean, i)) {
                blank(clean, i++);
                while (i < n && clean[i] != '\n') blank(clean, i++);
                if (i < n) i++;
                continue;
            }
            // A block comment opened on the directive line may run on; blank it all.
            if (clean[i] == '/' && i + 1 < n && clean[i + 1] == '*') {
                int end = indexOf(clean, "*/", i + 2);
                int stop = end < 0 ? n : end + 2;
                while (i < stop) blank(clean, i++);
                continue;
            }
            blank(clean, i++);
        }
        return i;
    }

    private static boolean continuesLine(char[] clean, int backslash) {
        int j = backslash + 1;
        while (j < clean.length && (clean[j] == ' ' || clean[j] == '\t' || clean[j] == '\r')) j++;
        return j < clean.length && clean[j] == '\n';
    }

    /** Keeps the quotes, blanks what is between; an unterminated literal ends at the line end. */
    private static int blankQuoted(char[] clean, int open, char quote) {
        int n = clean.length;
        int i = open + 1;
        while (i < n && clean[i] != quote && clean[i] != '\n') {
            if (clean[i] == '\\' && i + 1 < n && clean[i + 1] != '\n') blank(clean, i++);
            blank(clean, i++);
        }
        return i < n && clean[i] == quote ? i + 1 : i;
    }

    /** {@code R"delim( … )delim"}, also with the {@code u8}, {@code u}, {@code U} and {@code L} prefixes. */
    private static boolean isRawStringStart(char[] clean, int quote) {
        if (quote == 0 || clean[quote - 1] != 'R') return false;
        int prefix = quote - 1;
        while (prefix > 0 && "u8UL".indexOf(clean[prefix - 1]) >= 0 && quote - prefix < 4) prefix--;
        return prefix == 0 || !isIdentifierChar(clean[prefix - 1]);
    }

    private static int blankRawString(char[] clean, int quote) {
        int n = clean.length;
        int paren = quote + 1;
        while (paren < n && paren - quote <= 17 && clean[paren] != '(' && clean[paren] != '\n') paren++;
        if (paren >= n || clean[paren] != '(') return blankQuoted(clean, quote, '"');
        String terminator = ")" + new String(clean, quote + 1, paren - quote - 1) + "\"";
        int end = indexOf(clean, terminator, paren + 1);
        int stop = end < 0 ? n : end + terminator.length() - 1;
        for (int k = quote + 1; k < stop; k++) blank(clean, k);
        return Math.min(stop + 1, n);
    }

    private static void blank(char[] clean, int i) {
        if (clean[i] != '\n' && clean[i] != '\r') clean[i] = ' ';
    }

    private static int indexOf(char[] chars, String needle, int from) {
        outer:
        for (int i = Math.max(0, from); i + needle.length() <= chars.length; i++) {
            for (int k = 0; k < needle.length(); k++) {
                if (chars[i + k] != needle.charAt(k)) continue outer;
            }
            return i;
        }
        return -1;
    }

    static boolean isIdentifierChar(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    int length() {
        return clean.length;
    }

    /** The index of the bracket closing the one at {@code open} (same kind only), or the last index if unbalanced. */
    int matching(int open) {
        char o = clean[open];
        char c = o == '(' ? ')' : o == '[' ? ']' : o == '{' ? '}' : '>';
        int depth = 0;
        for (int i = open; i < clean.length; i++) {
            if (clean[i] == o) depth++;
            else if (clean[i] == c && --depth == 0) return i;
        }
        return clean.length - 1;
    }

    /** 0-based line of {@code offset}. */
    int lineOf(int offset) {
        int low = 0;
        int high = lineStarts.length - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (lineStarts[mid] <= offset) low = mid;
            else high = mid - 1;
        }
        return low;
    }

    int lineStart(int line) {
        return lineStarts[line];
    }

    /** End of {@code line} without its line break. */
    int lineEnd(int line) {
        int end = line + 1 < lineStarts.length ? lineStarts[line + 1] : text.length();
        if (end > lineStarts[line] && text.charAt(end - 1) == '\n') end--;
        if (end > lineStarts[line] && text.charAt(end - 1) == '\r') end--;
        return end;
    }

    /** The function from the line holding {@code start} to the line holding {@code close}. */
    FunctionSpan span(String name, String qualifiedName, int start, int close) {
        int first = lineOf(start);
        int last = lineOf(Math.max(start, close));
        return new FunctionSpan(name, qualifiedName, first + 1, last + 1, lineStart(first), lineEnd(last));
    }

    /** The innermost (latest starting) function holding {@code offset}, or {@code null}. */
    static FunctionSpan enclosing(CodeText code, List<FunctionSpan> functions, int offset) {
        int line = code.lineOf(Math.max(0, Math.min(offset, code.text.length()))) + 1;
        FunctionSpan best = null;
        for (FunctionSpan function : functions) {
            if (line >= function.startLine() && line <= function.endLine()
                    && (best == null || function.startLine() >= best.startLine())) {
                best = function;
            }
        }
        return best;
    }
}
