package com.codementor.course.handout;

import com.codementor.course.handout.HandoutModels.Parsed;
import com.codementor.course.handout.HandoutModels.Section;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.codementor.course.handout.OfficeFixtures.NOTES_REL;
import static com.codementor.course.handout.OfficeFixtures.SLIDE_REL;
import static com.codementor.course.handout.OfficeFixtures.code;
import static com.codementor.course.handout.OfficeFixtures.group;
import static com.codementor.course.handout.OfficeFixtures.heading;
import static com.codementor.course.handout.OfficeFixtures.notes;
import static com.codementor.course.handout.OfficeFixtures.p;
import static com.codementor.course.handout.OfficeFixtures.paragraph;
import static com.codementor.course.handout.OfficeFixtures.presentation;
import static com.codementor.course.handout.OfficeFixtures.rels;
import static com.codementor.course.handout.OfficeFixtures.shape;
import static com.codementor.course.handout.OfficeFixtures.slide;
import static com.codementor.course.handout.OfficeFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HandoutParsersTest {
    @TempDir Path dir;

    private static final String LOOP = """
            for (int i = 0; i < scores.length; i++) {
                if (scores[i] > max) {
                    max = scores[i];
                }
            }""";

    // ------------------------------------------------------------------ text decoding and plain formats

    @Test
    void decodesUtf8GbkAndBomLikeSubtitles() {
        Charset gbk = Charset.forName("GBK");
        assertEquals("数组下标从 0 开始", TextDecoding.decode("数组下标从 0 开始".getBytes(gbk)));
        assertEquals("数组下标", TextDecoding.decode("数组下标".getBytes(StandardCharsets.UTF_8)));
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a', 'b'};
        assertEquals("ab", TextDecoding.decode(bom));
        assertEquals(0.0, TextDecoding.replacementRatio("正常文字"));
    }

    @Test
    void markdownKeepsHeadingsAndFencedCodeExactly() throws Exception {
        Path file = Files.writeString(dir.resolve("第3章 数组.md"), """
                # 第3章 数组

                数组的下标从 0 开始。

                ## 3.2 找最大值

                先把 `max` 设为第一个元素，再遍历：

                ```java
                %s
                ```

                最后输出 max。
                """.formatted(LOOP));
        Parsed parsed = HandoutImporter.read(file);
        assertEquals("第3章 数组", parsed.title());
        assertEquals("md", parsed.format());
        Section max = parsed.sections().stream().filter(s -> s.heading.contains("3.2")).findFirst().orElseThrow();
        assertTrue(max.locator.startsWith("§ "), max.locator);
        assertTrue(max.locator.contains("3.2 找最大值"), max.locator);
        assertEquals(1, max.codeBlocks.size());
        assertEquals(LOOP, max.codeBlocks.get(0).code.stripTrailing(), "code lines and indentation unchanged");
        assertEquals("java", max.codeBlocks.get(0).lang);
        assertTrue(max.rendered().contains("```java\n" + LOOP), max.rendered());
        assertTrue(max.symbols.contains("scores"), max.symbols.toString());
        assertFalse(parsed.fileHash().isBlank());
    }

    @Test
    void gbkTextFileIsReadAndLocatedByLines() throws Exception {
        Path file = dir.resolve("讲义.txt");
        Files.write(file, ("第一章 变量\n变量先声明再使用。\nint a = 1;\nint b = a + 1;\n").getBytes(Charset.forName("GBK")));
        Parsed parsed = HandoutImporter.read(file);
        assertEquals("txt", parsed.format());
        assertTrue(parsed.warnings().isEmpty(), parsed.warnings().toString());
        String all = parsed.sections().stream().map(Section::rendered).reduce("", String::concat);
        assertTrue(all.contains("变量先声明再使用。"), all);
        assertTrue(all.contains("int a = 1;\nint b = a + 1;"), "two code lines stay two lines: " + all);
        assertTrue(parsed.sections().get(0).locator.matches("第 \\d+–\\d+ 行"), parsed.sections().get(0).locator);
    }

    @Test
    void pastedMarkdownIsDetectedAndCannotBeRefreshed() throws Exception {
        Parsed parsed = HandoutImporter.paste(" 循环讲义 ", "## 循环\n\n```java\nwhile (i < 3) {\n    i++;\n}\n```\n");
        assertEquals("循环讲义", parsed.title());
        assertEquals("paste", parsed.format());
        assertNull(parsed.source());
        assertEquals("while (i < 3) {\n    i++;\n}", parsed.sections().get(0).codeBlocks.get(0).code.stripTrailing());
        assertThrows(HandoutException.class, () -> HandoutImporter.paste("空", "   "));
    }

    // ------------------------------------------------------------------ unsupported and unsafe input

    @Test
    void oldOfficeFilesAndEncryptedPackagesExplainThemselves() throws Exception {
        Path doc = Files.writeString(dir.resolve("旧讲义.doc"), "x");
        assertEquals(HandoutException.OLD_FORMAT, assertThrows(HandoutException.class, () -> HandoutImporter.read(doc)).getMessage());
        Path ppt = Files.writeString(dir.resolve("旧讲义.PPT"), "x");
        assertEquals(HandoutException.OLD_FORMAT, assertThrows(HandoutException.class, () -> HandoutImporter.read(ppt)).getMessage());
        // An OLE header with a new extension: renamed old file or a password-protected package.
        Path ole = dir.resolve("加密.docx");
        Files.write(ole, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1});
        assertEquals(HandoutException.UNREADABLE, assertThrows(HandoutException.class, () -> HandoutImporter.read(ole)).getMessage());
        Path rtf = Files.writeString(dir.resolve("讲义.rtf"), "x");
        assertEquals(HandoutException.UNSUPPORTED, assertThrows(HandoutException.class, () -> HandoutImporter.read(rtf)).getMessage());
    }

    @Test
    void xmlWithDoctypeOrExternalEntitiesIsRefused() throws Exception {
        Path secret = Files.writeString(dir.resolve("secret.txt"), "TOP-SECRET");
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]>"
                + "<w:document xmlns:w=\"" + OfficeFixtures.W + "\"><w:body><w:p><w:r><w:t>&x;</w:t></w:r></w:p></w:body></w:document>";
        HandoutException direct = assertThrows(HandoutException.class, () -> SafeXml.parse(xxe.getBytes(StandardCharsets.UTF_8)));
        assertEquals(HandoutException.XML_DECLARATION, direct.getMessage());

        Map<String, String> parts = OfficeFixtures.docx("");
        parts.put("word/document.xml", xxe);
        Path file = OfficeFixtures.zip(dir.resolve("xxe.docx"), parts);
        HandoutException error = assertThrows(HandoutException.class, () -> HandoutImporter.read(file));
        assertEquals(HandoutException.XML_DECLARATION, error.getMessage());
        assertFalse(String.valueOf(error.getCause()).contains("TOP-SECRET"));
    }

    @Test
    void zipEntryNamesAreChecked() throws Exception {
        assertTrue(SafeZip.isSafeName("word/document.xml"));
        for (String bad : List.of("../evil.xml", "word/../../evil.xml", "/abs.xml", "C:/x.xml", "word\\document.xml", "a\u0000b")) {
            assertFalse(SafeZip.isSafeName(bad), bad);
        }
        Map<String, String> parts = OfficeFixtures.docx(paragraph("正文"));
        parts.put("../outside.xml", "<x/>");
        Path file = OfficeFixtures.zip(dir.resolve("slip.docx"), parts);
        assertEquals(HandoutException.UNSAFE_ENTRY, assertThrows(HandoutException.class, () -> HandoutImporter.read(file)).getMessage());
    }

    @Test
    void zipBombsStopAtTheLimits() throws Exception {
        // 9 MiB of one repeated byte: far beyond the compression ratio and the per-entry limit.
        Path file = dir.resolve("bomb.docx");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("word/styles.xml"));
            zip.write(OfficeFixtures.styles().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            byte[] block = new byte[1024 * 1024];
            java.util.Arrays.fill(block, (byte) ' ');
            zip.write("<w:document xmlns:w=\"".getBytes(StandardCharsets.UTF_8));
            zip.write(OfficeFixtures.W.getBytes(StandardCharsets.UTF_8));
            zip.write("\">".getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 9; i++) zip.write(block);
            zip.write("</w:document>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertEquals(HandoutException.ZIP_LIMIT, assertThrows(HandoutException.class, () -> HandoutImporter.read(file)).getMessage());

        Map<String, String> many = new LinkedHashMap<>(OfficeFixtures.docx(paragraph("正文")));
        for (int i = 0; i <= SafeZip.MAX_ENTRIES; i++) many.put("custom/item" + i + ".xml", "<x/>");
        Path crowded = OfficeFixtures.zip(dir.resolve("crowded.docx"), many);
        assertEquals(HandoutException.ZIP_LIMIT, assertThrows(HandoutException.class, () -> HandoutImporter.read(crowded)).getMessage());
    }

    @Test
    void relationshipTargetsCannotLeaveThePackage() {
        assertEquals("ppt/slides/slide1.xml", PptxParser.resolve("ppt/presentation.xml", "slides/slide1.xml"));
        assertEquals("ppt/notesSlides/notesSlide1.xml", PptxParser.resolve("ppt/slides/slide1.xml", "../notesSlides/notesSlide1.xml"));
        assertEquals("ppt/slides/slide2.xml", PptxParser.resolve("ppt/slides/slide1.xml", "/ppt/slides/slide2.xml"));
        assertNull(PptxParser.resolve("ppt/presentation.xml", "../../../etc/passwd"));
    }

    // ------------------------------------------------------------------ docx

    @Test
    void docxKeepsHeadingsCodeLinesIndentationAndTables() throws Exception {
        String body = heading(1, "第3章 数组")
                + paragraph("数组的下标从 0 开始。")
                + heading(2, "3.2 找最大值")
                + paragraph("先把 max 设为第一个元素：")
                + code("for (int i = 0; i &lt; scores.length; i++) {", 0)
                + code("if (scores[i] &gt; max) {", 480)
                + code("max = scores[i];", 960)
                + code("}", 480)
                + code("}", 0)
                + "<w:p><w:r><w:t>第一行</w:t><w:br/><w:t>第二行</w:t><w:tab/><w:t>制表后</w:t></w:r></w:p>"
                + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>写法</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>含义</w:t></w:r></w:p></w:tc></w:tr>"
                + "<w:tr><w:tc><w:p><w:r><w:t>i++</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>加一</w:t></w:r></w:p></w:tc></w:tr></w:tbl>";
        Path file = OfficeFixtures.zip(dir.resolve("数组.docx"), OfficeFixtures.docx(body));
        Parsed parsed = HandoutImporter.read(file);
        assertEquals("docx", parsed.format());
        Section max = parsed.sections().stream().filter(s -> s.heading.contains("3.2")).findFirst().orElseThrow();
        assertTrue(max.locator.startsWith("§ ") && max.locator.contains("第3章 数组") && max.locator.contains("3.2 找最大值"),
                max.locator);
        assertEquals(1, max.codeBlocks.size(), max.rendered());
        String expected = """
                for (int i = 0; i < scores.length; i++) {
                    if (scores[i] > max) {
                        max = scores[i];
                    }
                }""";
        assertEquals(expected, max.codeBlocks.get(0).code.stripTrailing(), "one line per paragraph, indentation approximated");
        String rendered = max.rendered();
        assertTrue(rendered.contains("第一行\n第二行\t制表后"), rendered);
        assertTrue(rendered.contains("| 写法 | 含义 |") && rendered.contains("| i++ | 加一 |"), rendered);
    }

    @Test
    void docxWithoutTextIsNotImported() throws Exception {
        Path file = OfficeFixtures.zip(dir.resolve("图片.docx"), OfficeFixtures.docx("<w:p/>"));
        assertEquals(HandoutException.EMPTY, assertThrows(HandoutException.class, () -> HandoutImporter.read(file)).getMessage());
    }

    // ------------------------------------------------------------------ pptx

    @Test
    void pptxFollowsPresentationOrderTitleFirstWithGroupsTablesAndNotes() throws Exception {
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
        // The second slide file is shown first.
        parts.put("ppt/presentation.xml", presentation("rId3", "rId2"));
        parts.put("ppt/_rels/presentation.xml.rels", rels("rId2", SLIDE_REL, "slides/slide1.xml", "rId3", SLIDE_REL, "slides/slide2.xml"));
        parts.put("ppt/slides/slide2.xml", slide(
                shape("", p("先看循环怎么写"))
                        + shape("title", p("for 循环"))
                        + group(shape(null,
                                p(0, "Consolas", "for (int i = 0; i &lt; n; i++) {"),
                                p(1, "Consolas", "System.out.println(i);"),
                                p(0, "Consolas", "}")))
                        + table(new String[][]{{"部分", "作用"}, {"i++", "步进"}})
                        + shape(null, "<a:p><a:r><a:t>第一行</a:t></a:r><a:br/><a:r><a:t>第二行_x000B_第三行</a:t></a:r></a:p>")
                        + shape("sldNum", p("1"))));
        parts.put("ppt/slides/_rels/slide2.xml.rels", rels("rId1", NOTES_REL, "../notesSlides/notesSlide1.xml"));
        parts.put("ppt/notesSlides/notesSlide1.xml", notes(shape("sldImg", p("")) + shape("body", p("讲到这里停一下，让学生自己敲。"))));
        parts.put("ppt/slides/slide1.xml", slide(shape("title", p("while 循环"))
                + shape(null, p("int i = 0;"), p("while (i &lt; 3) {"), p(1, null, "i++;"), p("}"))));
        Path file = OfficeFixtures.zip(dir.resolve("循环.pptx"), parts);

        Parsed parsed = HandoutImporter.read(file);
        assertEquals("pptx", parsed.format());
        List<Section> sections = parsed.sections();
        assertEquals(2, sections.size(), sections.toString());
        Section first = sections.get(0);
        assertEquals("第 1 页（含备注）", first.locator);
        assertEquals("for 循环", first.heading);
        String text = first.rendered();
        assertTrue(text.indexOf("for 循环") < text.indexOf("先看循环怎么写"), "title first: " + text);
        assertTrue(text.indexOf("先看循环怎么写") < text.indexOf("System.out.println"), "then document order: " + text);
        assertTrue(text.contains("```java\nfor (int i = 0; i < n; i++) {\n    System.out.println(i);\n}\n```"),
                "grouped code keeps its lines and level indentation: " + text);
        assertTrue(text.contains("| 部分 | 作用 |") && text.contains("| i++ | 步进 |"), text);
        assertTrue(text.contains("第一行\n第二行\n第三行"), "a:br and vertical tab break lines: " + text);
        assertTrue(text.contains("【备注】") && text.contains("讲到这里停一下"), text);
        assertFalse(text.contains("\n1\n"), "slide number placeholder skipped: " + text);

        Section second = sections.get(1);
        assertEquals("第 2 页", second.locator);
        assertEquals("while 循环", second.heading);
        assertTrue(second.rendered().contains("int i = 0;\nwhile (i < 3) {\n    i++;\n}"), second.rendered());
        assertEquals(first.order + 1, second.order, "orders follow the slides");
    }

    // ------------------------------------------------------------------ slicing

    @Test
    void oversizedSectionsAreSplitWithoutBreakingCodeLines() throws Exception {
        StringBuilder prose = new StringBuilder();
        while (prose.length() < HandoutSlicer.MAX_SECTION_TEXT * 2) prose.append("数组的每个元素都有下标，下标从零开始。\n");
        StringBuilder code = new StringBuilder();
        for (int i = 0; code.length() < HandoutSlicer.MAX_CODE_BLOCK + 500; i++) code.append("    int v").append(i).append(" = ").append(i).append(";\n");
        HandoutSlicer.Draft draft = new HandoutSlicer.Draft("第 1 页", "长页");
        for (String line : prose.toString().split("\n")) draft.text(line);
        draft.code("java", code.toString());
        List<Section> sections = HandoutSlicer.slice("seed", List.of(draft));
        assertTrue(sections.size() >= 3, "split: " + sections.size());
        assertTrue(sections.stream().anyMatch(s -> s.locator.startsWith("第 1 页（续")), sections.get(1).locator);
        List<String> codeLines = new ArrayList<>();
        for (Section section : sections) {
            assertTrue(section.text.length() <= HandoutSlicer.MAX_SECTION_TEXT, "text " + section.text.length());
            for (HandoutModels.CodeBlock block : section.codeBlocks) {
                assertTrue(block.code.length() <= HandoutSlicer.MAX_CODE_BLOCK);
                codeLines.addAll(block.code.lines().toList());
            }
        }
        assertEquals(code.toString().lines().toList(), codeLines, "every code line kept whole and in order");
        for (int i = 0; i < sections.size(); i++) assertEquals(i, sections.get(i).order);
    }

    @Test
    void sectionIdsAreStableAcrossRereads() throws Exception {
        Path file = Files.writeString(dir.resolve("a.md"), "# 一\n内容一\n# 二\n内容二\n");
        Parsed once = HandoutImporter.read(file);
        Parsed twice = HandoutImporter.read(file);
        assertEquals(once.sections().stream().map(s -> s.id).toList(), twice.sections().stream().map(s -> s.id).toList());
        assertEquals(once.contentHash(), twice.contentHash());
    }

    @Test
    void folderImportFindsHandoutsAndSkipsHiddenFiles() throws IOException {
        Path folder = Files.createDirectories(dir.resolve("课程资料/第1章"));
        Files.writeString(folder.resolve("讲义.md"), "x");
        Files.writeString(folder.resolve("讲义.pptx"), "x");
        Files.writeString(folder.resolve("视频.mp4"), "x");
        Files.writeString(folder.resolve("~$讲义.docx"), "x");
        Files.createDirectories(dir.resolve("课程资料/.git")).resolve("notes.md").toFile().createNewFile();
        List<Path> files = HandoutImporter.collect(List.of(dir.resolve("课程资料")));
        assertEquals(List.of("讲义.md", "讲义.pptx"), files.stream().map(f -> f.getFileName().toString()).toList());
    }
}
