package com.codementor.lang;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the top-level {@code func} declaration (function or method) around an offset in Go source, from the text
 * alone: no Go plugin or parser. A function literal inside a function belongs to the declaration around it.
 */
public final class GoFunctions {
    private static final Pattern RECEIVER_TYPE =
            Pattern.compile("([\\p{L}_][\\p{L}\\p{N}_]*)\\s*(?:\\[[^\\]]*\\])?\\s*$");

    private GoFunctions() {}

    /** The function or method containing {@code offset}, or {@code null} outside every {@code func} declaration. */
    public static @Nullable FunctionSpan enclosing(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        CodeText code = CodeText.of(text, CodeText.Dialect.GO);
        return CodeText.enclosing(code, functions(code), offset);
    }

    /** Every top-level {@code func} declaration with a body, in order. */
    public static List<FunctionSpan> functions(String text) {
        if (text == null || text.isEmpty()) return List.of();
        return functions(CodeText.of(text, CodeText.Dialect.GO));
    }

    private static List<FunctionSpan> functions(CodeText code) {
        char[] c = code.clean;
        List<FunctionSpan> found = new ArrayList<>();
        int depth = 0;
        int i = 0;
        while (i < c.length) {
            char ch = c[i];
            if (ch == '{') depth++;
            else if (ch == '}') depth = Math.max(0, depth - 1);
            else if (depth == 0 && isKeyword(c, i, "func")) {
                int next = declaration(code, i, found);
                if (next > i) {
                    i = next;
                    continue;
                }
            }
            i++;
        }
        return found;
    }

    /**
     * Reads {@code func [(receiver)] Name[[T any]](params) [results] { … }} starting at {@code func}; adds it and
     * returns the index after its closing brace, or returns {@code start} when this is not a declaration with a body
     * (a function literal, or a declaration implemented elsewhere).
     */
    private static int declaration(CodeText code, int start, List<FunctionSpan> found) {
        char[] c = code.clean;
        int j = skipSpaces(c, start + 4);
        String receiver = "";
        if (j < c.length && c[j] == '(') {
            int close = code.matching(j);
            receiver = code.text.substring(j + 1, close);
            j = skipSpaces(c, close + 1);
        }
        int nameStart = j;
        while (j < c.length && CodeText.isIdentifierChar(c[j])) j++;
        if (j == nameStart || Character.isDigit(c[nameStart])) return start;
        String name = code.text.substring(nameStart, j);
        j = skipSpaces(c, j);
        if (j < c.length && c[j] == '[') j = skipSpaces(c, code.matching(j) + 1);
        if (j >= c.length || c[j] != '(') return start;
        j = code.matching(j) + 1;
        // Results, up to the body's brace on the same line: struct{…} / interface{…} result types are skipped.
        while (j < c.length) {
            char ch = c[j];
            if (ch == '\n') return start;
            if (ch == '(' || ch == '[') {
                j = code.matching(j) + 1;
            } else if (ch == '{') {
                String before = wordBefore(c, j);
                if (before.equals("struct") || before.equals("interface")) {
                    j = code.matching(j) + 1;
                    continue;
                }
                int close = code.matching(j);
                String type = receiverType(receiver);
                found.add(code.span(name, type.isEmpty() ? name : type + "." + name, start, close));
                return close + 1;
            } else {
                j++;
            }
        }
        return start;
    }

    /** {@code r *Repo[T]} → {@code Repo}; empty without a receiver. */
    static String receiverType(String receiver) {
        String trimmed = receiver.strip();
        if (trimmed.isEmpty()) return "";
        Matcher matcher = RECEIVER_TYPE.matcher(trimmed);
        return matcher.find() ? matcher.group(1) : "";
    }

    static boolean isKeyword(char[] c, int i, String word) {
        if (i + word.length() > c.length) return false;
        for (int k = 0; k < word.length(); k++) if (c[i + k] != word.charAt(k)) return false;
        boolean before = i == 0 || !CodeText.isIdentifierChar(c[i - 1]);
        boolean after = i + word.length() >= c.length || !CodeText.isIdentifierChar(c[i + word.length()]);
        return before && after;
    }

    private static int skipSpaces(char[] c, int j) {
        while (j < c.length && (c[j] == ' ' || c[j] == '\t' || c[j] == '\r')) j++;
        return j;
    }

    private static String wordBefore(char[] c, int j) {
        int end = j;
        while (end > 0 && (c[end - 1] == ' ' || c[end - 1] == '\t')) end--;
        int begin = end;
        while (begin > 0 && CodeText.isIdentifierChar(c[begin - 1])) begin--;
        return new String(c, begin, end - begin);
    }
}
