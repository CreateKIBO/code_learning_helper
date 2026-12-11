package com.codementor.course.handout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Minimal .docx / .pptx packages written with {@link ZipOutputStream}, only the parts the parsers read. */
final class OfficeFixtures {
    static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    static final String P = "http://schemas.openxmlformats.org/presentationml/2006/main";
    static final String A = "http://schemas.openxmlformats.org/drawingml/2006/main";
    static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    static final String RELS = "http://schemas.openxmlformats.org/package/2006/relationships";
    static final String SLIDE_REL = R + "/slide";
    static final String NOTES_REL = R + "/notesSlide";

    private OfficeFixtures() {}

    static Path zip(Path file, Map<String, String> parts) throws IOException {
        Files.write(file, zipBytes(parts));
        return file;
    }

    static byte[] zipBytes(Map<String, String> parts) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> part : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));
                zip.write(part.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    // ------------------------------------------------------------------ docx

    static String styles() {
        return """
                <w:styles xmlns:w="%s">
                  <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/>
                    <w:pPr><w:outlineLvl w:val="0"/></w:pPr></w:style>
                  <w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/>
                    <w:pPr><w:outlineLvl w:val="1"/></w:pPr></w:style>
                  <w:style w:type="paragraph" w:styleId="Code"><w:name w:val="Code"/></w:style>
                </w:styles>
                """.formatted(W);
    }

    static String document(String body) {
        return "<w:document xmlns:w=\"" + W + "\"><w:body>" + body + "</w:body></w:document>";
    }

    static String heading(int level, String text) {
        return "<w:p><w:pPr><w:pStyle w:val=\"Heading" + level + "\"/></w:pPr><w:r><w:t>" + text + "</w:t></w:r></w:p>";
    }

    static String paragraph(String text) {
        return "<w:p><w:r><w:t xml:space=\"preserve\">" + text + "</w:t></w:r></w:p>";
    }

    /** A paragraph in the 「Code」 style, indented by {@code twips} (120 twips ≈ one space). */
    static String code(String text, int twips) {
        String ind = twips > 0 ? "<w:ind w:left=\"" + twips + "\"/>" : "";
        return "<w:p><w:pPr><w:pStyle w:val=\"Code\"/>" + ind + "</w:pPr><w:r><w:t xml:space=\"preserve\">"
                + text + "</w:t></w:r></w:p>";
    }

    static Map<String, String> docx(String body) {
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
        parts.put("word/document.xml", document(body));
        parts.put("word/styles.xml", styles());
        return parts;
    }

    // ------------------------------------------------------------------ pptx

    static String presentation(String... relationshipIds) {
        StringBuilder ids = new StringBuilder();
        int id = 256;
        for (String rel : relationshipIds) ids.append("<p:sldId id=\"").append(id++).append("\" r:id=\"").append(rel).append("\"/>");
        return "<p:presentation xmlns:p=\"" + P + "\" xmlns:r=\"" + R + "\"><p:sldIdLst>" + ids + "</p:sldIdLst></p:presentation>";
    }

    static String rels(String... idTypeTarget) {
        StringBuilder rels = new StringBuilder("<Relationships xmlns=\"" + RELS + "\">");
        for (int i = 0; i < idTypeTarget.length; i += 3) {
            rels.append("<Relationship Id=\"").append(idTypeTarget[i]).append("\" Type=\"").append(idTypeTarget[i + 1])
                    .append("\" Target=\"").append(idTypeTarget[i + 2]).append("\"/>");
        }
        return rels.append("</Relationships>").toString();
    }

    static String slide(String shapes) {
        return "<p:sld xmlns:p=\"" + P + "\" xmlns:a=\"" + A + "\" xmlns:r=\"" + R + "\"><p:cSld><p:spTree>"
                + "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>"
                + shapes + "</p:spTree></p:cSld></p:sld>";
    }

    static String notes(String shapes) {
        return "<p:notes xmlns:p=\"" + P + "\" xmlns:a=\"" + A + "\"><p:cSld><p:spTree>" + shapes
                + "</p:spTree></p:cSld></p:notes>";
    }

    /** A shape; {@code placeholder} null for a plain text box. Paragraphs are raw {@code a:p} XML. */
    static String shape(String placeholder, String... paragraphs) {
        String ph = placeholder == null ? "" : placeholder.isEmpty() ? "<p:ph idx=\"1\"/>" : "<p:ph type=\"" + placeholder + "\"/>";
        return "<p:sp><p:nvSpPr><p:cNvPr id=\"2\" name=\"s\"/><p:cNvSpPr/><p:nvPr>" + ph + "</p:nvPr></p:nvSpPr>"
                + "<p:spPr/><p:txBody><a:bodyPr/>" + String.join("", paragraphs) + "</p:txBody></p:sp>";
    }

    static String p(String text) {
        return "<a:p><a:r><a:t xml:space=\"preserve\">" + text + "</a:t></a:r></a:p>";
    }

    static String p(int level, String font, String text) {
        String pPr = level > 0 ? "<a:pPr lvl=\"" + level + "\"/>" : "";
        String rPr = font == null ? "" : "<a:rPr><a:latin typeface=\"" + font + "\"/></a:rPr>";
        return "<a:p>" + pPr + "<a:r>" + rPr + "<a:t xml:space=\"preserve\">" + text + "</a:t></a:r></a:p>";
    }

    static String group(String... shapes) {
        return "<p:grpSp><p:nvGrpSpPr><p:cNvPr id=\"9\" name=\"g\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>"
                + String.join("", shapes) + "</p:grpSp>";
    }

    static String table(String[][] rows) {
        StringBuilder xml = new StringBuilder("<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id=\"5\" name=\"t\"/>"
                + "<p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr><p:xfrm/><a:graphic><a:graphicData><a:tbl>");
        for (String[] row : rows) {
            xml.append("<a:tr>");
            for (String cell : row) xml.append("<a:tc><a:txBody><a:bodyPr/>").append(p(cell)).append("</a:txBody></a:tc>");
            xml.append("</a:tr>");
        }
        return xml.append("</a:tbl></a:graphicData></a:graphic></p:graphicFrame>").toString();
    }
}
