package com.codementor.course.handout;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns the parts a parser read (prose lines and code blocks, grouped by page or heading) into stored
 * sections. Long sections continue in the next one; code is only ever split between lines, never inside one,
 * and its indentation is kept exactly.
 */
public final class HandoutSlicer {
    public static final int MAX_SECTION_TEXT = 4_000;
    public static final int MAX_CODE_BLOCK = 12_000;
    public static final int MAX_SECTIONS = 3_000;
    public static final int MAX_DOCUMENT_CHARS = 600_000;

    private HandoutSlicer() {}

    static String marker(int index) {
        return "[[code:" + index + "]]";
    }

    /** One page or heading's content as read, before slicing. */
    static final class Draft {
        final String locator;
        final String heading;
        final List<Object> parts = new ArrayList<>();

        Draft(String locator, String heading) {
            this.locator = locator;
            this.heading = heading == null ? "" : heading.strip();
        }

        void text(String line) {
            if (line == null) return;
            String clean = line.replace("\r", "").stripTrailing();
            if (clean.isEmpty() && (parts.isEmpty() || "".equals(parts.get(parts.size() - 1)))) return;
            parts.add(clean);
        }

        void code(String lang, String code) {
            if (code == null || code.isBlank()) return;
            String clean = code.replace("\r\n", "\n").replace('\r', '\n');
            while (clean.endsWith("\n")) clean = clean.substring(0, clean.length() - 1);
            parts.add(new HandoutModels.CodeBlock(0, lang == null ? "" : lang, clean));
        }

        /** Prose lines that read as Java (two or more in a row) become one code block. */
        void textOrCode(List<String> lines) {
            int i = 0;
            while (i < lines.size()) {
                int end = codeRunEnd(lines, i);
                if (end - i >= 2) {
                    code("java", String.join("\n", lines.subList(i, end)));
                    i = end;
                } else {
                    text(lines.get(i));
                    i++;
                }
            }
        }

        boolean isEmpty() {
            for (Object part : parts) {
                if (part instanceof HandoutModels.CodeBlock) return false;
                if (!((String) part).isBlank()) return false;
            }
            return true;
        }
    }

    /** End (exclusive) of the code run starting at {@code start}; {@code start} itself when there is none. */
    static int codeRunEnd(List<String> lines, int start) {
        if (!JavaSymbols.looksLikeCode(lines.get(start))) return start;
        int end = start + 1;
        int lastCode = end;
        while (end < lines.size()) {
            String line = lines.get(end);
            boolean indented = !line.isEmpty() && Character.isWhitespace(line.charAt(0)) && !line.isBlank();
            if (JavaSymbols.looksLikeCode(line) || indented) {
                end++;
                lastCode = end;
            } else if (line.isBlank() && end + 1 < lines.size() && JavaSymbols.looksLikeCode(lines.get(end + 1))) {
                end++;
            } else {
                break;
            }
        }
        return lastCode;
    }

    static List<HandoutModels.Section> slice(String docSeed, List<Draft> drafts) throws HandoutException {
        List<HandoutModels.Section> sections = new ArrayList<>();
        int total = 0;
        for (Draft draft : drafts) {
            if (draft.isEmpty()) continue;
            List<Object> parts = splitOversized(draft.parts);
            Builder current = new Builder(draft, 0);
            int continued = 0;
            for (Object part : parts) {
                int size = part instanceof HandoutModels.CodeBlock block ? block.code.length() : ((String) part).length() + 1;
                if (!current.isEmpty() && current.size + size > MAX_SECTION_TEXT + MAX_CODE_BLOCK / 2) {
                    sections.add(current.build(docSeed, sections.size()));
                    current = new Builder(draft, ++continued);
                } else if (!current.isEmpty() && part instanceof String && current.textSize + size > MAX_SECTION_TEXT) {
                    sections.add(current.build(docSeed, sections.size()));
                    current = new Builder(draft, ++continued);
                }
                current.add(part, size);
            }
            if (!current.isEmpty()) sections.add(current.build(docSeed, sections.size()));
            if (sections.size() > MAX_SECTIONS) {
                throw new HandoutException("讲义分节过多（超过 " + MAX_SECTIONS + " 节），请拆分后再导入。");
            }
        }
        for (HandoutModels.Section section : sections) total += section.chars();
        if (total > MAX_DOCUMENT_CHARS) throw new HandoutException(HandoutException.TOO_LONG);
        if (sections.isEmpty()) throw new HandoutException(HandoutException.EMPTY);
        return sections;
    }

    /** Prose longer than a section is cut at line or character boundaries; long code at line boundaries. */
    private static List<Object> splitOversized(List<Object> parts) {
        List<Object> result = new ArrayList<>();
        for (Object part : parts) {
            if (part instanceof HandoutModels.CodeBlock block) {
                if (block.code.length() <= MAX_CODE_BLOCK) {
                    result.add(block);
                    continue;
                }
                StringBuilder piece = new StringBuilder();
                for (String line : block.code.split("\n", -1)) {
                    if (piece.length() > 0 && piece.length() + line.length() + 1 > MAX_CODE_BLOCK) {
                        result.add(new HandoutModels.CodeBlock(0, block.lang, piece.toString()));
                        piece.setLength(0);
                    }
                    if (piece.length() > 0) piece.append('\n');
                    // A single line longer than a block stays whole: splitting it would change the code.
                    piece.append(line);
                }
                if (piece.length() > 0) result.add(new HandoutModels.CodeBlock(0, block.lang, piece.toString()));
            } else {
                String text = (String) part;
                while (text.length() > MAX_SECTION_TEXT) {
                    int cut = text.lastIndexOf('\n', MAX_SECTION_TEXT);
                    if (cut < MAX_SECTION_TEXT / 2) cut = MAX_SECTION_TEXT;
                    if (Character.isHighSurrogate(text.charAt(cut - 1))) cut--;
                    result.add(text.substring(0, cut));
                    text = text.substring(cut).replaceFirst("^\n", "");
                }
                result.add(text);
            }
        }
        return result;
    }

    private static final class Builder {
        final Draft draft;
        final int continued;
        final StringBuilder text = new StringBuilder();
        final List<HandoutModels.CodeBlock> codes = new ArrayList<>();
        int size;
        int textSize;

        Builder(Draft draft, int continued) {
            this.draft = draft;
            this.continued = continued;
        }

        boolean isEmpty() {
            return codes.isEmpty() && text.toString().isBlank();
        }

        void add(Object part, int partSize) {
            if (text.length() > 0) text.append('\n');
            if (part instanceof HandoutModels.CodeBlock block) {
                int index = codes.size();
                codes.add(new HandoutModels.CodeBlock(index, block.lang, block.code));
                text.append(marker(index));
            } else {
                text.append((String) part);
                textSize += partSize;
            }
            size += partSize;
        }

        private static final java.util.regex.Pattern INLINE_CODE =
                java.util.regex.Pattern.compile("`([^`\\n]{1,120})`");

        HandoutModels.Section build(String docSeed, int order) {
            HandoutModels.Section section = new HandoutModels.Section();
            section.locator = continued == 0 ? draft.locator : draft.locator + "（续 " + (continued + 1) + "）";
            section.heading = draft.heading;
            section.order = order;
            section.text = text.toString().strip();
            section.codeBlocks = new ArrayList<>(codes);
            section.id = HandoutKeys.sectionId(docSeed, section.locator, order);
            StringBuilder symbolSource = new StringBuilder();
            for (HandoutModels.CodeBlock block : codes) symbolSource.append(block.code).append('\n');
            if (section.text.indexOf('`') >= 0) {
                java.util.regex.Matcher inline = INLINE_CODE.matcher(section.text);
                while (inline.find()) symbolSource.append(inline.group(1)).append('\n');
            }
            section.symbols = new ArrayList<>(JavaSymbols.extract(symbolSource.toString()));
            return section;
        }
    }
}
