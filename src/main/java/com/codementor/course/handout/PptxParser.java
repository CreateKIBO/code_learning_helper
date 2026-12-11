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
 * {@code .pptx}: slides in the order of {@code presentation.xml}, one section per slide located as
 * 「第 N 页」, or 「第 N 页（含备注）」 when its notes page has text. The title comes first, then the other
 * shapes in document order, including grouped shapes and tables. Every paragraph and line break stays a line
 * of its own, so code on a slide never runs together. Pictures, charts and SmartArt contribute no text.
 */
final class PptxParser {
    static final int MAX_SLIDES = 500;
    static final int MAX_DEPTH = 16;
    static final int MAX_TABLE_ROWS = 200;
    private static final Set<String> SKIPPED_PLACEHOLDERS = Set.of("sldNum", "dt", "ftr", "hdr", "sldImg");
    private static final Set<String> TITLES = Set.of("title", "ctrTitle");
    private static final java.util.regex.Pattern VERTICAL_TAB = java.util.regex.Pattern.compile("_x000[bB]_");
    private static final Set<String> MONOSPACE = Set.of("consolas", "courier new", "courier", "menlo", "monaco",
            "source code pro", "jetbrains mono", "fira code", "lucida console", "dejavu sans mono", "cascadia code",
            "cascadia mono", "ubuntu mono", "roboto mono", "sf mono", "noto sans mono");
    /** About one character of a 14–18 pt monospaced font, in EMU, for paragraph margins. */
    private static final int EMU_PER_CHAR = 114_300;

    private final SafeZip zip;
    private final List<String> warnings;
    private boolean truncatedTable;

    private PptxParser(SafeZip zip, List<String> warnings) {
        this.zip = zip;
        this.warnings = warnings;
    }

    static List<HandoutSlicer.Draft> parse(SafeZip zip, List<String> warnings) throws HandoutException {
        return new PptxParser(zip, warnings).slides();
    }

    private List<HandoutSlicer.Draft> slides() throws HandoutException {
        String presentationPart = "ppt/presentation.xml";
        byte[] presentation = zip.read(presentationPart);
        if (presentation == null) throw new HandoutException(HandoutException.UNREADABLE);
        Map<String, String> rels = relationships(presentationPart);
        Element list = SafeXml.path(SafeXml.parse(presentation).getDocumentElement(), "sldIdLst");
        List<String> parts = new ArrayList<>();
        for (Element slideId : SafeXml.children(list)) {
            String target = rels.get(SafeXml.attr(slideId, "id", true));
            if (target != null) parts.add(target);
        }
        if (parts.size() > MAX_SLIDES) {
            warnings.add("共 " + parts.size() + " 页，只导入了前 " + MAX_SLIDES + " 页。");
            parts = parts.subList(0, MAX_SLIDES);
        }
        List<HandoutSlicer.Draft> drafts = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) drafts.add(slide(i + 1, parts.get(i)));
        if (truncatedTable) warnings.add("有表格超过 " + MAX_TABLE_ROWS + " 行，只保留了前 " + MAX_TABLE_ROWS + " 行。");
        return drafts;
    }

    private HandoutSlicer.Draft slide(int number, String part) throws HandoutException {
        byte[] xml = zip.read(part);
        List<Shape> shapes = new ArrayList<>();
        if (xml != null) shapes(SafeXml.path(SafeXml.parse(xml).getDocumentElement(), "cSld", "spTree"), shapes, 0);
        List<Shape> notes = new ArrayList<>();
        String notesPart = null;
        for (Map.Entry<String, String> rel : relationshipTypes(part).entrySet()) {
            if (rel.getValue().endsWith("/notesSlide")) notesPart = rel.getKey();
        }
        if (notesPart != null) {
            byte[] notesXml = zip.read(notesPart);
            if (notesXml != null) {
                List<Shape> all = new ArrayList<>();
                shapes(SafeXml.path(SafeXml.parse(notesXml).getDocumentElement(), "cSld", "spTree"), all, 0);
                for (Shape shape : all) if ("body".equals(shape.placeholder)) notes.add(shape);
            }
        }
        boolean hasNotes = notes.stream().anyMatch(shape -> !shape.isBlank());
        String title = "";
        for (Shape shape : shapes) {
            if (TITLES.contains(shape.placeholder) && !shape.isBlank()) {
                title = shape.plain().replace('\n', ' ').strip();
                break;
            }
        }
        HandoutSlicer.Draft draft = new HandoutSlicer.Draft("第 " + number + " 页" + (hasNotes ? "（含备注）" : ""), title);
        // The title first, then every other shape in document order.
        for (Shape shape : shapes) if (TITLES.contains(shape.placeholder)) shape.addTo(draft);
        for (Shape shape : shapes) if (!TITLES.contains(shape.placeholder)) shape.addTo(draft);
        if (hasNotes) {
            draft.text("");
            draft.text("【备注】");
            for (Shape shape : notes) shape.addTo(draft);
        }
        return draft;
    }

    // ------------------------------------------------------------------ shapes

    private static final class Shape {
        String placeholder = "";
        final List<String> lines = new ArrayList<>();
        boolean allMono = true;
        boolean anyText;
        boolean table;

        boolean isBlank() {
            return lines.stream().allMatch(String::isBlank);
        }

        String plain() {
            return String.join("\n", lines);
        }

        void addTo(HandoutSlicer.Draft draft) {
            if (isBlank()) return;
            if (!table && anyText && allMono && !TITLES.contains(placeholder)) {
                draft.code("java", String.join("\n", lines));
            } else if (table) {
                for (String line : lines) draft.text(line);
            } else {
                draft.textOrCode(lines);
            }
        }
    }

    private void shapes(Element tree, List<Shape> out, int depth) {
        if (tree == null || depth > MAX_DEPTH) return;
        for (Element element : SafeXml.children(tree)) {
            switch (SafeXml.name(element)) {
                case "sp" -> {
                    Shape shape = textShape(element);
                    if (shape != null) out.add(shape);
                }
                case "grpSp" -> shapes(element, out, depth + 1);
                case "graphicFrame" -> {
                    Element table = SafeXml.path(element, "graphic", "graphicData", "tbl");
                    if (table != null) out.add(table(table));
                }
                case "AlternateContent" -> shapes(DocxParser.alternate(element), out, depth + 1);
                default -> { }
            }
        }
    }

    private static Shape textShape(Element sp) {
        Shape shape = new Shape();
        Element ph = SafeXml.path(sp, "nvSpPr", "nvPr", "ph");
        if (ph != null) {
            String type = SafeXml.attr(ph, "type");
            // A placeholder without a type is a body placeholder.
            shape.placeholder = type.isEmpty() ? "body" : type;
            if (SKIPPED_PLACEHOLDERS.contains(shape.placeholder)) return null;
        }
        Element body = SafeXml.child(sp, "txBody");
        if (body == null) return null;
        for (Element paragraph : SafeXml.children(body)) {
            if (!"p".equals(SafeXml.name(paragraph))) continue;
            paragraph(paragraph, shape);
        }
        return shape;
    }

    /** One paragraph; line breaks ({@code a:br}, vertical tab) start new lines, the level becomes indentation. */
    private static void paragraph(Element paragraph, Shape shape) {
        StringBuilder text = new StringBuilder();
        Element pPr = SafeXml.child(paragraph, "pPr");
        for (Element part : SafeXml.children(paragraph)) {
            switch (SafeXml.name(part)) {
                case "r", "fld" -> {
                    String value = textOf(part);
                    if (!value.isBlank()) {
                        Element latin = SafeXml.path(part, "rPr", "latin");
                        boolean mono = latin != null
                                && MONOSPACE.contains(SafeXml.attr(latin, "typeface").toLowerCase(Locale.ROOT));
                        shape.allMono &= mono;
                        shape.anyText = true;
                    }
                    text.append(value);
                }
                case "br" -> text.append('\n');
                default -> { }
            }
        }
        String indent = indent(pPr, text);
        // A soft line break inside a run is written as the escaped vertical tab _x000B_ (OOXML ST_Xstring).
        String lines = VERTICAL_TAB.matcher(text).replaceAll("\n").replace('\u000B', '\n');
        for (String line : lines.split("\n", -1)) {
            shape.lines.add(line.isEmpty() || Character.isWhitespace(line.charAt(0)) ? line : indent + line);
        }
    }

    private static String textOf(Element run) {
        Element t = SafeXml.child(run, "t");
        return t == null ? "" : t.getTextContent();
    }

    /** Approximate indentation for lines without their own leading whitespace: 4 spaces per level, or the margin. */
    private static String indent(Element pPr, CharSequence text) {
        if (pPr == null || text.length() == 0) return "";
        int level = parseInt(SafeXml.attr(pPr, "lvl"));
        if (level > 0) return " ".repeat(Math.min(level, 8) * 4);
        int margin = parseInt(SafeXml.attr(pPr, "marL")) + Math.min(0, parseInt(SafeXml.attr(pPr, "indent")));
        return margin > 0 ? " ".repeat(Math.min(margin / EMU_PER_CHAR, 40)) : "";
    }

    private Shape table(Element table) {
        Shape shape = new Shape();
        shape.table = true;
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
                Shape inner = new Shape();
                Element body = SafeXml.child(cell, "txBody");
                if (body != null) {
                    for (Element paragraph : SafeXml.children(body)) {
                        if ("p".equals(SafeXml.name(paragraph))) paragraph(paragraph, inner);
                    }
                }
                List<String> parts = new ArrayList<>();
                for (String line : inner.lines) if (!line.isBlank()) parts.add(line.strip());
                cells.add(String.join(" / ", parts));
            }
            shape.lines.add("| " + String.join(" | ", cells) + " |");
        }
        return shape;
    }

    // ------------------------------------------------------------------ relationships

    /** Relationship ID → package part, for internal targets of {@code part}. */
    private Map<String, String> relationships(String part) throws HandoutException {
        Map<String, String> result = new HashMap<>();
        for (Element rel : relationshipElements(part)) {
            String target = resolve(part, SafeXml.attr(rel, "Target"));
            if (target != null) result.put(SafeXml.attr(rel, "Id"), target);
        }
        return result;
    }

    /** Package part → relationship type, for internal targets of {@code part}. */
    private Map<String, String> relationshipTypes(String part) throws HandoutException {
        Map<String, String> result = new HashMap<>();
        for (Element rel : relationshipElements(part)) {
            String target = resolve(part, SafeXml.attr(rel, "Target"));
            if (target != null) result.put(target, SafeXml.attr(rel, "Type"));
        }
        return result;
    }

    private List<Element> relationshipElements(String part) throws HandoutException {
        int slash = part.lastIndexOf('/');
        String relsPart = part.substring(0, slash + 1) + "_rels/" + part.substring(slash + 1) + ".rels";
        byte[] xml = zip.read(relsPart);
        if (xml == null) return List.of();
        Document document = SafeXml.parse(xml);
        List<Element> result = new ArrayList<>();
        for (Element rel : SafeXml.children(document.getDocumentElement())) {
            if ("Relationship".equals(SafeXml.name(rel)) && !"External".equals(SafeXml.attr(rel, "TargetMode"))) result.add(rel);
        }
        return result;
    }

    /** A relationship target as a part name inside the package, or {@code null} if it would leave the package. */
    static String resolve(String sourcePart, String target) {
        if (target == null || target.isBlank()) return null;
        String base = target.startsWith("/") ? "" : sourcePart.substring(0, sourcePart.lastIndexOf('/') + 1);
        String joined = base + (target.startsWith("/") ? target.substring(1) : target);
        List<String> parts = new ArrayList<>();
        for (String segment : joined.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (segment.equals("..")) {
                if (parts.isEmpty()) return null;
                parts.remove(parts.size() - 1);
            } else {
                parts.add(segment);
            }
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    private static int parseInt(String value) {
        try {
            return value.isBlank() ? 0 : Integer.parseInt(value.strip());
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }
}
