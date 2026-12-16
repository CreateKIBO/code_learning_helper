package com.codementor.lang;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the {@code def} / {@code async def} around an offset in Python source by its indentation, without a Python
 * plugin or parser. Strings, brackets and backslash continuations are followed so a multi-line signature, a docstring
 * or a call spread over several lines does not end the function early; decorators directly above belong to it.
 */
public final class PythonFunctions {
    private static final String NAME = "[\\p{L}_][\\p{L}\\p{N}_]*";
    private static final Pattern DEF = Pattern.compile("(?:async[ \\t]+)?def[ \\t]+(" + NAME + ")");
    private static final Pattern CLASS = Pattern.compile("class[ \\t]+(" + NAME + ")");

    /**
     * Lines are 1-based and inclusive; {@code startOffset} is the start of the first line (a decorator when there
     * is one) and {@code endOffset} the end of the last line without its line break.
     */
    public record Function(String name, String qualifiedName, int startLine, int endLine, int startOffset,
                           int endOffset) {}

    private PythonFunctions() {}

    /** The innermost function containing {@code offset}, or {@code null} when it is outside every function. */
    public static @Nullable Function enclosing(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        Lines lines = Lines.scan(text);
        int line = lines.lineOf(Math.max(0, Math.min(offset, text.length())));
        Function best = null;
        for (Function function : functions(lines)) {
            int first = function.startLine() - 1;
            int last = function.endLine() - 1;
            if (line >= first && line <= last && (best == null || function.startLine() > best.startLine())) {
                best = function;
            }
        }
        return best;
    }

    /** Every function in {@code text}, in the order their blocks end. */
    public static List<Function> functions(String text) {
        if (text == null || text.isEmpty()) return List.of();
        return functions(Lines.scan(text));
    }

    private static List<Function> functions(Lines lines) {
        List<Function> found = new ArrayList<>();
        Deque<Block> open = new ArrayDeque<>();
        int lastContent = -1;
        int decoratorStart = -1;
        int decoratorIndent = -1;
        for (int i = 0; i < lines.count(); i++) {
            if (!lines.statementStart[i]) {
                if (lines.continuation[i]) lastContent = i;
                continue;
            }
            int indent = lines.indent[i];
            while (!open.isEmpty() && open.peek().indent >= indent) close(open.pop(), lastContent, lines, found);
            String statement = lines.text(i).substring(lines.indentChars[i]);
            if (statement.startsWith("@")) {
                if (decoratorStart < 0 || decoratorIndent != indent) {
                    decoratorStart = i;
                    decoratorIndent = indent;
                }
                lastContent = i;
                continue;
            }
            Matcher def = DEF.matcher(statement);
            Matcher type = CLASS.matcher(statement);
            boolean isDef = def.lookingAt();
            if (isDef || type.lookingAt()) {
                String name = isDef ? def.group(1) : type.group(1);
                String parent = open.isEmpty() ? "" : open.peek().qualifiedName + ".";
                int start = decoratorStart >= 0 && decoratorIndent == indent ? decoratorStart : i;
                open.push(new Block(name, parent + name, indent, start, isDef));
            }
            decoratorStart = -1;
            lastContent = i;
        }
        while (!open.isEmpty()) close(open.pop(), lastContent, lines, found);
        return found;
    }

    private static void close(Block block, int lastContent, Lines lines, List<Function> found) {
        if (!block.function) return;
        int last = Math.max(block.start, lastContent);
        found.add(new Function(block.name, block.qualifiedName, block.start + 1, last + 1,
                lines.starts[block.start], lines.end(last)));
    }

    private record Block(String name, String qualifiedName, int indent, int start, boolean function) {}

    /** Physical lines with the indentation and continuation state a statement scan needs. */
    private static final class Lines {
        final String text;
        final int[] starts;
        final int[] indent;
        final int[] indentChars;
        /** The line continues a statement (open bracket, triple-quoted string or backslash): its indent says nothing. */
        final boolean[] continuation;
        /** The line begins a statement: not a continuation, not blank and not only a comment. */
        final boolean[] statementStart;

        private Lines(String text, int[] starts) {
            this.text = text;
            this.starts = starts;
            int count = starts.length;
            indent = new int[count];
            indentChars = new int[count];
            continuation = new boolean[count];
            statementStart = new boolean[count];
        }

        int count() {
            return starts.length;
        }

        String text(int line) {
            return text.substring(starts[line], end(line));
        }

        /** End of {@code line} without its line break ({@code \n}, {@code \r\n} or {@code \r}). */
        int end(int line) {
            int end = line + 1 < starts.length ? starts[line + 1] : text.length();
            if (end > starts[line] && text.charAt(end - 1) == '\n') end--;
            if (end > starts[line] && text.charAt(end - 1) == '\r') end--;
            return end;
        }

        /** 0-based line of {@code offset}. */
        int lineOf(int offset) {
            int low = 0;
            int high = starts.length - 1;
            while (low < high) {
                int mid = (low + high + 1) >>> 1;
                if (starts[mid] <= offset) low = mid;
                else high = mid - 1;
            }
            return low;
        }

        static Lines scan(String text) {
            List<Integer> found = new ArrayList<>();
            found.add(0);
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '\n' || (c == '\r' && (i + 1 >= text.length() || text.charAt(i + 1) != '\n'))) found.add(i + 1);
            }
            if (found.size() > 1 && found.get(found.size() - 1) == text.length()) found.remove(found.size() - 1);
            int[] starts = new int[found.size()];
            for (int i = 0; i < starts.length; i++) starts[i] = found.get(i);
            Lines lines = new Lines(text, starts);
            String triple = null;
            int depth = 0;
            boolean backslash = false;
            for (int line = 0; line < starts.length; line++) {
                String content = lines.text(line);
                lines.continuation[line] = triple != null || depth > 0 || backslash;
                backslash = false;
                int column = 0;
                int chars = 0;
                while (chars < content.length()) {
                    char c = content.charAt(chars);
                    if (c == ' ') column++;
                    else if (c == '\t') column = (column / 8 + 1) * 8;
                    else if (c == '\f') column = 0;
                    else break;
                    chars++;
                }
                lines.indent[line] = column;
                lines.indentChars[line] = chars;
                boolean blank = chars == content.length() || content.charAt(chars) == '#';
                lines.statementStart[line] = !lines.continuation[line] && !blank;
                int j = 0;
                while (j < content.length()) {
                    if (triple != null) {
                        int close = closing(content, j, triple);
                        if (close < 0) {
                            j = content.length();
                            break;
                        }
                        j = close;
                        triple = null;
                        continue;
                    }
                    char c = content.charAt(j);
                    if (c == '#') break;
                    if (c == '"' || c == '\'') {
                        String three = String.valueOf(c).repeat(3);
                        if (content.startsWith(three, j)) {
                            triple = three;
                            j += 3;
                            continue;
                        }
                        int close = closing(content, j + 1, String.valueOf(c));
                        if (close < 0) {
                            // Unterminated on this line: only a trailing backslash carries it on.
                            backslash = content.endsWith("\\");
                            j = content.length();
                            break;
                        }
                        j = close;
                        continue;
                    }
                    if (c == '(' || c == '[' || c == '{') depth++;
                    else if (c == ')' || c == ']' || c == '}') depth = Math.max(0, depth - 1);
                    else if (c == '\\' && j == content.length() - 1) backslash = true;
                    j++;
                }
            }
            return lines;
        }

        /** The index just after {@code quote} closing a string from {@code from}, skipping escapes; -1 if none. */
        private static int closing(String content, int from, String quote) {
            int j = from;
            while (j < content.length()) {
                char c = content.charAt(j);
                if (c == '\\') {
                    j += 2;
                    continue;
                }
                if (content.startsWith(quote, j)) return j + quote.length();
                j++;
            }
            return -1;
        }
    }
}
