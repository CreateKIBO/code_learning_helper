package com.codementor.course.handout;

import com.codementor.course.handout.PdfObjects.Keyword;
import com.codementor.course.handout.PdfObjects.Name;
import com.codementor.course.handout.PdfObjects.Null;
import com.codementor.course.handout.PdfObjects.Ref;
import com.codementor.course.handout.PdfObjects.Str;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads PDF objects from bytes: numbers, names, strings, arrays, dictionaries, references and (in content
 * streams) operators. Nesting is limited, so a crafted file cannot exhaust the stack.
 */
final class PdfLexer {
    static final int MAX_DEPTH = 64;
    private int nestedTokens;
    private static final Object END_ARRAY = new Object();
    private static final Object END_DICT = new Object();

    private final byte[] data;
    private final int end;
    private int pos;
    /** Content-stream mode: {@code R} is an operator, not a reference. */
    private final boolean content;

    PdfLexer(byte[] data, int start, int end, boolean content) {
        this.data = data;
        this.pos = start;
        this.end = Math.min(end, data.length);
        this.content = content;
    }

    PdfLexer(byte[] data, boolean content) {
        this(data, 0, data.length, content);
    }

    int position() { return pos; }

    void seek(int position) { pos = position; }

    boolean atEnd() {
        skipSpace();
        return pos >= end;
    }

    static boolean isSpace(int b) {
        return b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32;
    }

    static boolean isDelimiter(int b) {
        return b == '(' || b == ')' || b == '<' || b == '>' || b == '[' || b == ']' || b == '{' || b == '}'
                || b == '/' || b == '%';
    }

    void skipSpace() {
        while (pos < end) {
            int b = data[pos] & 0xFF;
            if (isSpace(b)) {
                pos++;
            } else if (b == '%') {
                while (pos < end && data[pos] != '\n' && data[pos] != '\r') pos++;
            } else {
                return;
            }
        }
    }

    /** The next object, or {@code null} at the end. */
    Object next() throws HandoutException {
        return next(0);
    }

    private Object next(int depth) throws HandoutException {
        if (depth > MAX_DEPTH || (depth > 0 && ++nestedTokens > 500_000)) {
            throw new HandoutException(HandoutException.PDF_LIMIT);
        }
        skipSpace();
        while (pos < end && (data[pos] == '{' || data[pos] == '}' || data[pos] == ')')) {
            pos++;
            skipSpace();
        }
        if (pos >= end) return null;
        int b = data[pos] & 0xFF;
        switch (b) {
            case '/' -> {
                return name();
            }
            case '(' -> {
                return literal();
            }
            case '[' -> {
                pos++;
                List<Object> list = new ArrayList<>();
                while (true) {
                    Object item = next(depth + 1);
                    if (item == null || item == END_ARRAY) return list;
                    if (item == END_DICT) continue;
                    list.add(item);
                }
            }
            case ']' -> {
                pos++;
                return END_ARRAY;
            }
            case '<' -> {
                if (pos + 1 < end && data[pos + 1] == '<') {
                    pos += 2;
                    Map<String, Object> dict = new LinkedHashMap<>();
                    while (true) {
                        Object key = next(depth + 1);
                        if (key == null || key == END_DICT) return dict;
                        if (!(key instanceof Name name)) continue;
                        Object value = next(depth + 1);
                        if (value == null || value == END_DICT) {
                            dict.put(name.value(), Null.INSTANCE);
                            return dict;
                        }
                        if (value == END_ARRAY) continue;
                        dict.put(name.value(), value);
                    }
                }
                return hex();
            }
            case '>' -> {
                pos += pos + 1 < end && data[pos + 1] == '>' ? 2 : 1;
                return END_DICT;
            }
            default -> {
                if (b == '+' || b == '-' || b == '.' || (b >= '0' && b <= '9')) return number();
                return keyword();
            }
        }
    }

    private Object number() {
        int start = pos;
        pos++;
        while (pos < end) {
            int b = data[pos] & 0xFF;
            if ((b >= '0' && b <= '9') || b == '.' || b == '-' || b == '+') pos++;
            else break;
        }
        double value = parseNumber(start, pos);
        if (!content && isInteger(start, pos)) {
            // "12 0 R" is a reference.
            int mark = pos;
            skipSpace();
            int genStart = pos;
            while (pos < end && data[pos] >= '0' && data[pos] <= '9') pos++;
            if (pos > genStart && pos - genStart < 7) {
                int genEnd = pos;
                skipSpace();
                if (pos < end && data[pos] == 'R' && (pos + 1 >= end || isSpace(data[pos + 1] & 0xFF)
                        || isDelimiter(data[pos + 1] & 0xFF))) {
                    pos++;
                    return new Ref((int) Math.min(Integer.MAX_VALUE, value), (int) parseNumber(genStart, genEnd));
                }
            }
            pos = mark;
        }
        return value;
    }

    private boolean isInteger(int start, int stop) {
        if (stop - start > 10) return false;
        for (int i = start; i < stop; i++) if (data[i] < '0' || data[i] > '9') return false;
        return true;
    }

    private double parseNumber(int start, int stop) {
        String text = new String(data, start, stop - start, StandardCharsets.ISO_8859_1);
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException odd) {
            // "--5" or "5-3" in sloppy writers: keep what can be read.
            String clean = text.replaceAll("(?<=.)[-+]", "").replaceAll("^[-+]{2,}", "-");
            try {
                return Double.parseDouble(clean);
            } catch (NumberFormatException unreadable) {
                return 0;
            }
        }
    }

    private Name name() {
        pos++;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (pos < end) {
            int b = data[pos] & 0xFF;
            if (isSpace(b) || isDelimiter(b)) break;
            if (b == '#' && pos + 2 < end) {
                int hi = Character.digit(data[pos + 1], 16);
                int lo = Character.digit(data[pos + 2], 16);
                if (hi >= 0 && lo >= 0) {
                    out.write(hi * 16 + lo);
                    pos += 3;
                    continue;
                }
            }
            out.write(b);
            pos++;
        }
        return new Name(out.toString(StandardCharsets.ISO_8859_1));
    }

    private Str literal() {
        pos++;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int nesting = 1;
        while (pos < end) {
            int b = data[pos++] & 0xFF;
            if (b == '\\' && pos < end) {
                int c = data[pos++] & 0xFF;
                switch (c) {
                    case 'n' -> out.write('\n');
                    case 'r' -> out.write('\r');
                    case 't' -> out.write('\t');
                    case 'b' -> out.write('\b');
                    case 'f' -> out.write('\f');
                    case '\r' -> {
                        if (pos < end && data[pos] == '\n') pos++;
                    }
                    case '\n' -> { }
                    default -> {
                        if (c >= '0' && c <= '7') {
                            int value = c - '0';
                            for (int i = 0; i < 2 && pos < end && data[pos] >= '0' && data[pos] <= '7'; i++) {
                                value = value * 8 + (data[pos++] - '0');
                            }
                            out.write(value & 0xFF);
                        } else {
                            out.write(c);
                        }
                    }
                }
            } else if (b == '(') {
                nesting++;
                out.write(b);
            } else if (b == ')') {
                if (--nesting == 0) break;
                out.write(b);
            } else {
                out.write(b);
            }
        }
        return new Str(out.toByteArray());
    }

    private Str hex() {
        pos++;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int high = -1;
        while (pos < end) {
            int b = data[pos++] & 0xFF;
            if (b == '>') break;
            int digit = Character.digit(b, 16);
            if (digit < 0) continue;
            if (high < 0) {
                high = digit;
            } else {
                out.write(high * 16 + digit);
                high = -1;
            }
        }
        if (high >= 0) out.write(high * 16);
        return new Str(out.toByteArray());
    }

    private Object keyword() {
        int start = pos;
        while (pos < end) {
            int b = data[pos] & 0xFF;
            if (isSpace(b) || isDelimiter(b)) break;
            pos++;
        }
        if (pos == start) {
            pos++;
            return new Keyword(String.valueOf((char) (data[start] & 0xFF)));
        }
        String word = new String(data, start, pos - start, StandardCharsets.ISO_8859_1);
        return switch (word) {
            case "true" -> Boolean.TRUE;
            case "false" -> Boolean.FALSE;
            case "null" -> Null.INSTANCE;
            default -> new Keyword(word);
        };
    }

    /** After an inline image's {@code ID}: skips its data up to {@code EI}. */
    void skipInlineImage() {
        if (pos < end && isSpace(data[pos] & 0xFF)) pos++;
        while (pos + 1 < end) {
            if (data[pos] == 'E' && data[pos + 1] == 'I' && (pos == 0 || isSpace(data[pos - 1] & 0xFF))
                    && (pos + 2 >= end || isSpace(data[pos + 2] & 0xFF))) {
                pos += 2;
                return;
            }
            pos++;
        }
        pos = end;
    }

    /** Index of {@code token} at or after {@code from}, or -1. */
    static int indexOf(byte[] data, byte[] token, int from, int to) {
        outer:
        for (int i = Math.max(0, from); i <= Math.min(to, data.length) - token.length; i++) {
            for (int j = 0; j < token.length; j++) if (data[i + j] != token[j]) continue outer;
            return i;
        }
        return -1;
    }

    static int lastIndexOf(byte[] data, byte[] token, int from) {
        outer:
        for (int i = Math.min(from, data.length - token.length); i >= 0; i--) {
            for (int j = 0; j < token.length; j++) if (data[i + j] != token[j]) continue outer;
            return i;
        }
        return -1;
    }
}
