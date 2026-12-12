package com.codementor.course.handout;

import com.codementor.course.handout.PdfObjects.Keyword;
import com.codementor.course.handout.PdfObjects.Str;
import com.codementor.course.handout.PdfObjects.Stream;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * How one font's codes turn into text and advance widths. Simple fonts use their encoding (WinAnsi with
 * {@code /Differences}) or ToUnicode; composite (Type0) fonts need ToUnicode or a Unicode / GBK CMap. Codes that
 * cannot be mapped are counted as unknown, never guessed.
 */
final class PdfFont {
    static final int MAX_CMAP_ENTRIES = 65_536;
    private static final Pattern MONO_NAME = Pattern.compile("(?i).*(mono|courier|consol|menlo|code|fixed|typewriter|inconsolata|fira ?code|jetbrains).*");
    private static final char[] WIN_ANSI_HIGH = {
            '€', 0, '‚', 'ƒ', '„', '…', '†', '‡', 'ˆ', '‰', 'Š', '‹', 'Œ', 0, 'Ž', 0,
            0, '‘', '’', '“', '”', '•', '–', '—', '˜', '™', 'š', '›', 'œ', 0, 'ž', 'Ÿ'};
    private static final Map<String, String> GLYPHS = new HashMap<>();

    static {
        String[] pairs = {
                "space", " ", "exclam", "!", "quotedbl", "\"", "numbersign", "#", "dollar", "$", "percent", "%",
                "ampersand", "&", "quotesingle", "'", "quoteright", "’", "quoteleft", "‘", "parenleft", "(",
                "parenright", ")", "asterisk", "*", "plus", "+", "comma", ",", "hyphen", "-", "minus", "-",
                "period", ".", "slash", "/", "zero", "0", "one", "1", "two", "2", "three", "3", "four", "4",
                "five", "5", "six", "6", "seven", "7", "eight", "8", "nine", "9", "colon", ":", "semicolon", ";",
                "less", "<", "equal", "=", "greater", ">", "question", "?", "at", "@", "bracketleft", "[",
                "backslash", "\\", "bracketright", "]", "asciicircum", "^", "underscore", "_", "grave", "`",
                "braceleft", "{", "bar", "|", "braceright", "}", "asciitilde", "~", "bullet", "•", "endash", "–",
                "emdash", "—", "quotedblleft", "“", "quotedblright", "”", "ellipsis", "…", "nbspace", " ",
                "fi", "fi", "fl", "fl", "ff", "ff", "ffi", "ffi", "ffl", "ffl", "copyright", "©", "registered", "®",
                "degree", "°", "multiply", "×", "divide", "÷", "section", "§", "periodcentered", "·"};
        for (int i = 0; i < pairs.length; i += 2) GLYPHS.put(pairs[i], pairs[i + 1]);
        for (char c = 'a'; c <= 'z'; c++) GLYPHS.put(String.valueOf(c), String.valueOf(c));
        for (char c = 'A'; c <= 'Z'; c++) GLYPHS.put(String.valueOf(c), String.valueOf(c));
    }

    /** One decoded code: its text (empty when unknown), its width in glyph units and whether it is a space. */
    record Glyph(String text, double width, boolean unknown, boolean wordSpace) {}

    final String baseName;
    final boolean monospace;
    private final boolean composite;
    private final int[] codeLengths;
    private final Map<Integer, String> toUnicode;
    private record UnicodeRange(int end, String start) {}
    private final NavigableMap<Integer, UnicodeRange> unicodeRanges;
    private final String[] simpleEncoding;
    private final Charset cmapCharset;
    private final boolean cmapUtf16;
    private final Map<Integer, Double> widths;
    private final double defaultWidth;
    /** Width of one character in glyph units, for monospaced code. */
    final double typicalWidth;

    private PdfFont(String baseName, boolean monospace, boolean composite, int[] codeLengths,
                    Map<Integer, String> toUnicode, NavigableMap<Integer, UnicodeRange> unicodeRanges,
                    String[] simpleEncoding, Charset cmapCharset, boolean cmapUtf16, Map<Integer, Double> widths,
                    double defaultWidth, double typicalWidth) {
        this.baseName = baseName;
        this.monospace = monospace;
        this.composite = composite;
        this.codeLengths = codeLengths;
        this.toUnicode = toUnicode;
        this.unicodeRanges = unicodeRanges;
        this.simpleEncoding = simpleEncoding;
        this.cmapCharset = cmapCharset;
        this.cmapUtf16 = cmapUtf16;
        this.widths = widths;
        this.defaultWidth = defaultWidth;
        this.typicalWidth = typicalWidth;
    }

    /** A font that knows nothing: every code is unknown. Used when a font dictionary is missing. */
    static PdfFont unknown() {
        return new PdfFont("", false, false, new int[]{1}, Map.of(), java.util.Collections.emptyNavigableMap(), null, null, false,
                Map.of(), 500, 500);
    }

    static PdfFont load(PdfDocument document, Map<String, Object> dict) throws HandoutException {
        if (dict == null) return unknown();
        String subtype = PdfObjects.name(dict.get("Subtype"));
        String baseName = String.valueOf(PdfObjects.name(document.resolve(dict.get("BaseFont"))));
        boolean composite = "Type0".equals(subtype);
        Map<String, Object> descendant = null;
        if (composite) {
            List<Object> descendants = PdfObjects.array(document.resolve(dict.get("DescendantFonts")));
            if (descendants != null && !descendants.isEmpty()) descendant = PdfObjects.dict(document.resolve(descendants.get(0)));
        }
        Map<String, Object> descriptor = PdfObjects.dict(document.resolve(
                (descendant != null ? descendant : dict).get("FontDescriptor")));
        boolean fixedFlag = descriptor != null && (((int) PdfObjects.number(document.resolve(descriptor.get("Flags")), 0)) & 1) == 1;

        // ToUnicode first: it is the most reliable mapping.
        Map<Integer, String> toUnicode = new HashMap<>();
        NavigableMap<Integer, UnicodeRange> ranges = new TreeMap<>();
        List<Integer> lengths = new ArrayList<>();
        Object cmap = document.resolve(dict.get("ToUnicode"));
        if (cmap instanceof Stream stream) {
            byte[] bytes = document.decode(stream);
            if (bytes != null) readCMap(bytes, toUnicode, ranges, lengths);
        }

        Charset charset = null;
        boolean utf16 = false;
        String[] encoding = null;
        Object encodingValue = document.resolve(dict.get("Encoding"));
        if (composite) {
            String name = PdfObjects.name(encodingValue);
            if (name != null) {
                if (name.startsWith("Uni") && (name.contains("UCS2") || name.contains("UTF16"))) utf16 = true;
                else if (name.matches("GB(K|pc|K2K)?-EUC-[HV]|GBK-EUC-[HV]|GBK2K-[HV]")) charset = gbk();
            }
        } else {
            encoding = simpleEncoding(document, encodingValue);
        }

        Map<Integer, Double> widths = new HashMap<>();
        double defaultWidth;
        if (composite) {
            defaultWidth = descendant == null ? 1000 : PdfObjects.number(document.resolve(descendant.get("DW")), 1000);
            List<Object> w = descendant == null ? null : PdfObjects.array(document.resolve(descendant.get("W")));
            if (w != null) readCidWidths(document, w, widths);
        } else {
            double missing = descriptor == null ? 0 : PdfObjects.number(document.resolve(descriptor.get("MissingWidth")), 0);
            int first = (int) PdfObjects.number(document.resolve(dict.get("FirstChar")), 0);
            List<Object> w = PdfObjects.array(document.resolve(dict.get("Widths")));
            if (w != null) {
                for (int i = 0; i < w.size() && i < 256; i++) widths.put(first + i, PdfObjects.number(document.resolve(w.get(i)), missing));
            }
            defaultWidth = missing > 0 ? missing : standardWidth(baseName);
        }
        document.reserveFontEntries(widths.size() + ranges.size() + toUnicode.size());
        double typical = typicalWidth(widths, defaultWidth);
        boolean equalWidths = !composite && widths.size() >= 10 && widths.values().stream()
                .filter(width -> width > 0).distinct().count() == 1;
        boolean monospace = fixedFlag || MONO_NAME.matcher(baseName).matches() || equalWidths;
        int[] codeLengths;
        if (!lengths.isEmpty()) {
            codeLengths = lengths.stream().mapToInt(Integer::intValue).distinct().sorted().toArray();
        } else {
            codeLengths = composite ? new int[]{2} : new int[]{1};
        }
        if (charset != null) codeLengths = new int[]{1, 2};
        return new PdfFont(baseName, monospace, composite, codeLengths, toUnicode, ranges, encoding,
                charset, utf16, widths, defaultWidth, typical);
    }

    private static Charset gbk() {
        try {
            return Charset.forName("GBK");
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static double standardWidth(String baseName) {
        String name = baseName.toLowerCase(Locale.ROOT);
        if (name.contains("courier")) return 600;
        return 500;
    }

    private static double typicalWidth(Map<Integer, Double> widths, double fallback) {
        Map<Double, Integer> counts = new HashMap<>();
        for (Map.Entry<Integer, Double> entry : widths.entrySet()) {
            if (entry.getValue() > 0 && entry.getKey() >= 0x21 && entry.getKey() <= 0x7E) counts.merge(entry.getValue(), 1, Integer::sum);
        }
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
                .orElse(fallback > 0 ? fallback : 600);
    }

    private static void readCidWidths(PdfDocument document, List<Object> w, Map<Integer, Double> widths) throws HandoutException {
        int i = 0;
        int remaining = MAX_CMAP_ENTRIES;
        while (i < w.size()) {
            int first = (int) PdfObjects.number(document.resolve(w.get(i)), -1);
            if (first < 0 || first >= MAX_CMAP_ENTRIES) throw new HandoutException(HandoutException.PDF_LIMIT);
            if (i + 1 >= w.size()) break;
            Object second = document.resolve(w.get(i + 1));
            List<Object> list = PdfObjects.array(second);
            if (list != null) {
                if (list.size() > remaining || first + list.size() > MAX_CMAP_ENTRIES) {
                    throw new HandoutException(HandoutException.PDF_LIMIT);
                }
                remaining -= list.size();
                for (int k = 0; k < list.size(); k++) {
                    widths.put(first + k, PdfObjects.number(document.resolve(list.get(k)), 0));
                }
                i += 2;
            } else {
                if (i + 2 >= w.size()) break;
                int last = (int) PdfObjects.number(second, -1);
                double width = PdfObjects.number(document.resolve(w.get(i + 2)), 0);
                if (last < first || last >= MAX_CMAP_ENTRIES || last - first >= remaining) {
                    throw new HandoutException(HandoutException.PDF_LIMIT);
                }
                remaining -= last - first + 1;
                for (int code = first; code <= last; code++) widths.put(code, width);
                i += 3;
            }
        }
    }

    /** 256 glyph texts for a simple font: WinAnsi (also for Standard/MacRoman) with {@code /Differences}. */
    private static String[] simpleEncoding(PdfDocument document, Object value) {
        String[] table = new String[256];
        for (int code = 0x20; code < 0x7F; code++) table[code] = String.valueOf((char) code);
        for (int code = 0x80; code < 0xA0; code++) {
            char c = WIN_ANSI_HIGH[code - 0x80];
            if (c != 0) table[code] = String.valueOf(c);
        }
        for (int code = 0xA0; code < 0x100; code++) table[code] = String.valueOf((char) code);
        table[0xA0] = " ";
        table[0xAD] = "-";
        Map<String, Object> dict = PdfObjects.dict(value);
        List<Object> differences = dict == null ? null : PdfObjects.array(document.resolve(dict.get("Differences")));
        if (differences != null) {
            int code = 0;
            for (Object item : differences) {
                Object resolved = document.resolve(item);
                if (resolved instanceof Double number) {
                    code = number.intValue();
                } else if (resolved instanceof PdfObjects.Name name) {
                    if (code >= 0 && code < 256) table[code] = glyph(name.value());
                    code++;
                }
            }
        }
        return table;
    }

    /** Text of a glyph name, or {@code null} when unknown. */
    static String glyph(String name) {
        String known = GLYPHS.get(name);
        if (known != null) return known;
        String base = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
        known = GLYPHS.get(base);
        if (known != null) return known;
        try {
            if (base.startsWith("uni") && base.length() >= 7) return new String(Character.toChars(Integer.parseInt(base.substring(3, 7), 16)));
            if (base.startsWith("u") && base.length() >= 5 && base.length() <= 7) return new String(Character.toChars(Integer.parseInt(base.substring(1), 16)));
        } catch (IllegalArgumentException notHex) {
            return null;
        }
        return null;
    }

    /** Reads bfchar / bfrange / codespacerange of a ToUnicode CMap. */
    private static void readCMap(byte[] bytes, Map<Integer, String> chars, NavigableMap<Integer, UnicodeRange> ranges,
                         List<Integer> lengths) throws HandoutException {
        PdfLexer lexer = new PdfLexer(bytes, true);
        List<Object> operands = new ArrayList<>();
        int entries = 0;
        while (true) {
            Object token = lexer.next();
            if (token == null) break;
            if (!(token instanceof Keyword keyword)) {
                if (operands.size() >= 3 * MAX_CMAP_ENTRIES) throw new HandoutException(HandoutException.PDF_LIMIT);
                operands.add(token);
                continue;
            }
            switch (keyword.value()) {
                case "endcodespacerange" -> {
                    for (int i = 0; i + 1 < operands.size(); i += 2) {
                        if (operands.get(i) instanceof Str low) lengths.add(Math.max(1, Math.min(4, low.bytes().length)));
                    }
                }
                case "endbfchar" -> {
                    for (int i = 0; i + 1 < operands.size(); i += 2) {
                        if (operands.get(i) instanceof Str source && operands.get(i + 1) instanceof Str target) {
                            if (++entries > MAX_CMAP_ENTRIES) throw new HandoutException(HandoutException.PDF_LIMIT);
                            chars.put(code(source.bytes()), utf16(target.bytes()));
                        }
                    }
                }
                case "endbfrange" -> {
                    int i = 0;
                    while (i + 2 < operands.size()) {
                        if (!(operands.get(i) instanceof Str low) || !(operands.get(i + 1) instanceof Str high)) {
                            i++;
                            continue;
                        }
                        int from = code(low.bytes());
                        int to = code(high.bytes());
                        Object target = operands.get(i + 2);
                        if (++entries > MAX_CMAP_ENTRIES || to < from || (long) to - from >= MAX_CMAP_ENTRIES) {
                            throw new HandoutException(HandoutException.PDF_LIMIT);
                        }
                        if (target instanceof Str start) {
                            ranges.put(from, new UnicodeRange(to, utf16(start.bytes())));
                        } else if (PdfObjects.array(target) != null) {
                            List<Object> list = PdfObjects.array(target);
                            int count = Math.min(list.size(), to - from + 1);
                            entries += count - 1;
                            if (entries > MAX_CMAP_ENTRIES) throw new HandoutException(HandoutException.PDF_LIMIT);
                            for (int k = 0; k < count; k++) {
                                if (list.get(k) instanceof Str each) chars.put(from + k, utf16(each.bytes()));
                            }
                        }
                        i += 3;
                    }
                }
                default -> { }
            }
            operands.clear();
        }
    }

    private static int code(byte[] bytes) {
        int value = 0;
        for (int i = 0; i < bytes.length && i < 4; i++) value = (value << 8) | (bytes[i] & 0xFF);
        return value;
    }

    private static String utf16(byte[] bytes) throws HandoutException {
        if (bytes.length > 512) throw new HandoutException(HandoutException.PDF_LIMIT);
        if (bytes.length == 1) return String.valueOf((char) (bytes[0] & 0xFF));
        return new String(bytes, StandardCharsets.UTF_16BE);
    }

    private String mapped(int code) {
        String text = toUnicode.get(code);
        if (text != null) return text;
        var entry = unicodeRanges.floorEntry(code);
        if (entry == null || code > entry.getValue().end()) return null;
        String start = entry.getValue().start();
        if (start.isEmpty()) return null;
        int last = start.codePointBefore(start.length());
        int next = last + (code - entry.getKey());
        if (!Character.isValidCodePoint(next) || (next >= 0xD800 && next <= 0xDFFF)) return null;
        return start.substring(0, start.length() - Character.charCount(last)) + Character.toString(next);
    }

    private boolean hasToUnicode() {
        return !toUnicode.isEmpty() || !unicodeRanges.isEmpty();
    }

    /** Splits a shown string into glyphs. */
    List<Glyph> decode(byte[] bytes) throws HandoutException {
        if (bytes.length > 262_144) throw new HandoutException(HandoutException.PDF_LIMIT);
        int chars = 0;
        List<Glyph> glyphs = new ArrayList<>();
        int pos = 0;
        while (pos < bytes.length) {
            int length = codeLength(bytes, pos);
            int code = 0;
            for (int i = 0; i < length; i++) code = (code << 8) | (bytes[pos + i] & 0xFF);
            String text = hasToUnicode() ? mapped(code) : null;
            if (text == null) {
                if (!composite) {
                    text = simpleEncoding == null ? null : simpleEncoding[code & 0xFF];
                } else if (cmapUtf16 && length == 2) {
                    text = String.valueOf((char) code);
                } else if (cmapCharset != null) {
                    text = new String(bytes, pos, length, cmapCharset);
                    if (text.indexOf('�') >= 0) text = null;
                }
            }
            if (text != null) text = text.replace("\u0000", "");
            double width = widths.getOrDefault(code, defaultWidth);
            boolean space = length == 1 && code == 32;
            boolean unknown = text == null;
            chars += unknown ? 0 : text.length();
            if (chars > HandoutSlicer.MAX_DOCUMENT_CHARS) throw new HandoutException(HandoutException.PDF_LIMIT);
            glyphs.add(new Glyph(unknown ? "" : text, width, unknown, space));
            pos += length;
        }
        return glyphs;
    }

    private int codeLength(byte[] bytes, int pos) {
        if (cmapCharset != null) {
            int lead = bytes[pos] & 0xFF;
            return lead >= 0x81 && pos + 1 < bytes.length ? 2 : 1;
        }
        if (codeLengths.length == 1) return Math.min(codeLengths[0], bytes.length - pos);
        // Several code lengths: prefer the shortest that maps.
        for (int length : codeLengths) {
            if (pos + length > bytes.length) break;
            int code = 0;
            for (int i = 0; i < length; i++) code = (code << 8) | (bytes[pos + i] & 0xFF);
            if (mapped(code) != null) return length;
        }
        return Math.min(codeLengths[codeLengths.length - 1], bytes.length - pos);
    }
}
