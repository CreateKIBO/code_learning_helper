package com.codementor.course.handout;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * {@code .docx}: {@code word/document.xml} in reading order. Headings come from paragraph styles or outline
 * levels; paragraphs in a code style or a monospaced font, and runs of lines that read as Java, become code
 * blocks with their spaces, tabs and line breaks kept. Text boxes follow the paragraph that anchors them.
 * Images, charts and SmartArt contribute no text.
 */
final class DocxParser {
    static final int MAX_TABLE_ROWS = 200;
    static final int MAX_DEPTH = 16;
    private static final Set<String> MONOSPACE = Set.of("consolas", "courier new", "courier", "menlo", "monaco",
            "source code pro", "jetbrains mono", "fira code", "lucida console", "dejavu sans mono", "cascadia code",
            "cascadia mono", "ubuntu mono", "roboto mono", "sfmono-regular", "sf mono", "noto sans mono");

    private final Map<String, Style> styles = new HashMap<>();
    private final List<HandoutSlicer.Draft> drafts = new ArrayList<>();
    private final List<String> warnings;
    private final List<String> headingPath = new ArrayList<>();
    private HandoutSlicer.Draft current;
    private final List<String> prose = new ArrayList<>();
    private final StringBuilder code = new StringBuilder();
    private int paragraphs;
    private int firstParagraph = 1;
    private int chars;
    private boolean truncatedTable;

    private record Style(String name, int outline, boolean code, boolean mono, String basedOn) {}

    private DocxParser(List<String> warnings) {
        this.warnings = warnings;
    }

    static List<HandoutSlicer.Draft> parse(SafeZip zip, List<String> warnings) throws HandoutException {
        byte[] body = zip.read("word/document.xml");
        if (body == null) throw new HandoutException(HandoutException.UNREADABLE);
        DocxParser parser = new DocxParser(warnings);
        byte[] styles = zip.read("word/styles.xml");
        if (styles != null) parser.readStyles(SafeXml.parse(styles));
        Document document = SafeXml.parse(body);
        Element bodyElement = SafeXml.path(document.getDocumentElement(), "body");
        if (bodyElement == null) throw new HandoutException(HandoutException.UNREADABLE);
        parser.start("", "");
        parser.block(bodyElement, 0);
        parser.finish();
        if (parser.truncatedTable) warnings.add("有表格超过 " + MAX_TABLE_ROWS + " 行，只保留了前 " + MAX_TABLE_ROWS + " 行。");
        return parser.drafts;
    }

    private void readStyles(Document document) {
        for (Element style : SafeXml.children(document.getDocumentElement())) {
            if (!"style".equals(SafeXml.name(style))) continue;
            String id = SafeXml.attr(style, "styleId");
            Element nameElement = SafeXml.child(style, "name");
            String name = nameElement == null ? "" : SafeXml.attr(nameElement, "val");
            Element outline = SafeXml.path(style, "pPr", "outlineLvl");
            int level = outline == null ? -1 : parseInt(SafeXml.attr(outline, "val"), -1);
            Element based = SafeXml.child(style, "basedOn");
            String lower = (id + " " + name).toLowerCase(Locale.ROOT).replace(" ", "");
            boolean codeStyle = lower.contains("code") || lower.contains("代码") || lower.contains("preformatted")
                    || lower.contains("plaintext") || lower.contains("source");
            Element fonts = SafeXml.path(style, "rPr", "rFonts");
            styles.put(id, new Style(name, level, codeStyle, fonts != null && isMono(fonts),
                    based == null ? "" : SafeXml.attr(based, "val")));
        }
    }

    private Style style(String id) {
        return styles.get(id);
    }

    /** Heading level 1–9 from the style name, the style's outline level (also inherited) or the paragraph's. */
    private int headingLevel(Element paragraph) {
        Element pPr = SafeXml.child(paragraph, "pPr");
        Element outline = pPr == null ? null : SafeXml.child(pPr, "outlineLvl");
        if (outline != null) {
            int level = parseInt(SafeXml.attr(outline, "val"), 9);
            if (level < 9) return level + 1;
        }
        Element pStyle = pPr == null ? null : SafeXml.child(pPr, "pStyle");
        String id = pStyle == null ? "" : SafeXml.attr(pStyle, "val");
        for (int hops = 0; hops < 5 && !id.isEmpty(); hops++) {
            Style style = style(id);
            String name = (style == null ? id : style.name()).toLowerCase(Locale.ROOT).replace(" ", "");
            if (name.equals("title") || name.equals("标题")) return 1;
            for (String prefix : new String[]{"heading", "标题"}) {
                if (name.startsWith(prefix) && name.length() == prefix.length() + 1 && Character.isDigit(name.charAt(prefix.length()))) {
                    return name.charAt(prefix.length()) - '0';
                }
            }
            if (style != null && style.outline() >= 0 && style.outline() < 9) return style.outline() + 1;
            id = style == null ? "" : style.basedOn();
        }
        return 0;
    }

    private boolean codeStyled(Element paragraph) {
        Element pStyle = SafeXml.path(paragraph, "pPr", "pStyle");
        String id = pStyle == null ? "" : SafeXml.attr(pStyle, "val");
        for (int hops = 0; hops < 5 && !id.isEmpty(); hops++) {
            Style style = style(id);
            if (style == null) return false;
            if (style.code() || style.mono()) return true;
            id = style.basedOn();
        }
        return false;
    }

    // ------------------------------------------------------------------ body walk

    private void block(Element parent, int depth) throws HandoutException {
        if (depth > MAX_DEPTH) return;
        for (Element element : SafeXml.children(parent)) {
            switch (SafeXml.name(element)) {
                case "p" -> paragraph(element, depth);
                case "tbl" -> table(element, depth);
                case "sdt" -> block(SafeXml.child(element, "sdtContent"), depth + 1);
                case "customXml", "ins", "sdtContent" -> block(element, depth + 1);
                case "AlternateContent" -> block(alternate(element), depth + 1);
                default -> { }
            }
        }
    }

    /** {@code mc:AlternateContent}: the first choice only, so a text box is not read twice through the fallback. */
    static Element alternate(Element element) {
        Element choice = SafeXml.child(element, "Choice");
        return choice != null ? choice : SafeXml.child(element, "Fallback");
    }

    private void paragraph(Element paragraph, int depth) throws HandoutException {
        paragraphs++;
        StringBuilder text = new StringBuilder();
        List<Element> boxes = new ArrayList<>();
        boolean[] mono = {true, false};
        runs(paragraph, text, boxes, mono, depth);
        String line = text.toString();
        int level = headingLevel(paragraph);
        if (level > 0 && !line.isBlank() && line.strip().length() <= 200) {
            heading(level, line.strip());
        } else if (codeStyled(paragraph) || (mono[0] && mono[1])) {
            flushProse();
            if (code.length() > 0) code.append('\n');
            code.append(indent(paragraph, line)).append(line);
        } else {
            flushCode();
            Element numPr = SafeXml.path(paragraph, "pPr", "numPr");
            prose.add(numPr != null && !line.isBlank() ? "- " + line : line);
            chars += line.length();
        }
        for (Element box : boxes) block(box, depth + 1);
        // Cut long regions between paragraphs, never inside a code block.
        if (code.length() == 0 && chars >= PlainTextParser.CHUNK_CHARS
                && (line.isBlank() || chars >= 2 * PlainTextParser.CHUNK_CHARS)) {
            splitChunk();
        }
    }

    /** Collects run text; {@code mono[0]} stays true while every non-blank run is monospaced, {@code mono[1]} once one is. */
    private void runs(Element parent, StringBuilder text, List<Element> boxes, boolean[] mono, int depth) {
        if (depth > MAX_DEPTH) return;
        for (Element element : SafeXml.children(parent)) {
            switch (SafeXml.name(element)) {
                case "r" -> run(element, text, boxes, mono, depth);
                case "hyperlink", "smartTag", "ins", "fldSimple", "customXml", "sdtContent" -> runs(element, text, boxes, mono, depth + 1);
                case "sdt" -> runs(SafeXml.child(element, "sdtContent"), text, boxes, mono, depth + 1);
                default -> { }
            }
        }
    }

    private void run(Element run, StringBuilder text, List<Element> boxes, boolean[] mono, int depth) {
        Element fonts = SafeXml.path(run, "rPr", "rFonts");
        int before = text.length();
        for (Element part : SafeXml.children(run)) {
            switch (SafeXml.name(part)) {
                case "t" -> text.append(part.getTextContent());
                case "tab", "ptab" -> text.append('\t');
                case "br" -> {
                    String type = SafeXml.attr(part, "type");
                    if (type.isEmpty() || type.equals("textWrapping")) text.append('\n');
                }
                case "cr" -> text.append('\n');
                case "noBreakHyphen" -> text.append('-');
                case "drawing", "pict", "AlternateContent", "object" -> collectBoxes(part, boxes, depth + 1);
                default -> { }
            }
        }
        if (!text.substring(before).isBlank()) {
            boolean runMono = fonts != null && isMono(fonts);
            mono[0] &= runMono;
            mono[1] |= runMono;
        }
    }

    /** Text boxes ({@code w:txbxContent}) inside drawings; for alternate content only the first choice. */
    private static void collectBoxes(Element element, List<Element> boxes, int depth) {
        if (depth > MAX_DEPTH) return;
        if ("txbxContent".equals(SafeXml.name(element))) {
            boxes.add(element);
            return;
        }
        if ("AlternateContent".equals(SafeXml.name(element))) {
            Element chosen = alternate(element);
            if (chosen != null) collectBoxes(chosen, boxes, depth + 1);
            return;
        }
        for (Element child : SafeXml.children(element)) collectBoxes(child, boxes, depth + 1);
    }

    private void table(Element table, int depth) {
        flushCode();
        int rows = 0;
        for (Element row : SafeXml.children(table)) {
            if (!"tr".equals(SafeXml.name(row))) continue;
            if (++rows > MAX_TABLE_ROWS) {
                truncatedTable = true;
                break;
            }
            List<String> cells = new ArrayList<>();
            for (Element cell : SafeXml.children(row)) {
                if (!"tc".equals(SafeXml.name(cell))) continue;
                List<String> lines = new ArrayList<>();
                for (Element paragraph : SafeXml.children(cell)) {
                    if (!"p".equals(SafeXml.name(paragraph))) continue;
                    StringBuilder text = new StringBuilder();
                    runs(paragraph, text, new ArrayList<>(), new boolean[]{true, false}, depth + 1);
                    if (!text.toString().isBlank()) lines.add(text.toString().strip());
                }
                cells.add(String.join(" / ", lines));
            }
            String line = "| " + String.join(" | ", cells) + " |";
            prose.add(line);
            chars += line.length();
        }
    }

    /**
     * Visual indentation of a code paragraph without leading whitespace, approximated as spaces: hundredths of
     * a character ({@code leftChars}) when given, otherwise twips at about 120 per character.
     */
    private static String indent(Element paragraph, String line) {
        if (!line.isEmpty() && Character.isWhitespace(line.charAt(0))) return "";
        Element ind = SafeXml.path(paragraph, "pPr", "ind");
        if (ind == null) return "";
        int spaces;
        String chars = SafeXml.attr(ind, "leftChars");
        if (chars.isEmpty()) chars = SafeXml.attr(ind, "startChars");
        if (!chars.isEmpty()) {
            spaces = parseInt(chars, 0) / 100;
        } else {
            String left = SafeXml.attr(ind, "left");
            if (left.isEmpty()) left = SafeXml.attr(ind, "start");
            spaces = parseInt(left, 0) / 120;
        }
        return " ".repeat(Math.max(0, Math.min(spaces, 40)));
    }

    private static boolean isMono(Element fonts) {
        for (String key : new String[]{"ascii", "hAnsi", "cs"}) {
            String font = SafeXml.attr(fonts, key).toLowerCase(Locale.ROOT);
            if (!font.isEmpty()) return MONOSPACE.contains(font);
        }
        return false;
    }

    // ------------------------------------------------------------------ sections

    private void heading(int level, String text) {
        finishDraft();
        while (headingPath.size() >= level) headingPath.remove(headingPath.size() - 1);
        while (headingPath.size() < level - 1) headingPath.add("");
        headingPath.add(text);
        List<String> shown = new ArrayList<>();
        for (String part : headingPath) if (!part.isEmpty()) shown.add(part);
        start("§ " + String.join(" › ", shown), text);
    }

    private String locatorBase = "";
    private String headingText = "";
    private int chunk;

    private void start(String locator, String heading) {
        locatorBase = locator;
        headingText = heading;
        chunk = 0;
        firstParagraph = paragraphs + 1;
        current = new HandoutSlicer.Draft(locator, heading);
        chars = 0;
    }

    /** A long region continues in a new section at a blank paragraph, located by its paragraph range. */
    private void splitChunk() {
        flushProse();
        flushCode();
        if (current.isEmpty()) return;
        chunk++;
        String range = "第 " + firstParagraph + "–" + paragraphs + " 段";
        drafts.add(relocated(current, locatorBase.isEmpty() ? range : locatorBase + "（" + range + "）"));
        current = new HandoutSlicer.Draft(locatorBase, headingText);
        firstParagraph = paragraphs + 1;
        chars = 0;
    }

    private void finishDraft() {
        flushProse();
        flushCode();
        if (current != null && !current.isEmpty()) {
            String range = "第 " + firstParagraph + "–" + Math.max(firstParagraph, paragraphs) + " 段";
            String locator = locatorBase.isEmpty() ? range : chunk > 0 ? locatorBase + "（" + range + "）" : locatorBase;
            drafts.add(relocated(current, locator));
        }
    }

    private void finish() {
        finishDraft();
    }

    private static HandoutSlicer.Draft relocated(HandoutSlicer.Draft draft, String locator) {
        HandoutSlicer.Draft copy = new HandoutSlicer.Draft(locator, draft.heading);
        copy.parts.addAll(draft.parts);
        return copy;
    }

    private void flushProse() {
        if (prose.isEmpty()) return;
        current.textOrCode(new ArrayList<>(prose));
        prose.clear();
    }

    private void flushCode() {
        if (code.length() == 0) return;
        current.code("java", code.toString());
        code.setLength(0);
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }
}
