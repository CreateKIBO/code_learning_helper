package com.codementor.course.handout;

import com.codementor.course.handout.HandoutModels.Parsed;
import com.codementor.course.handout.HandoutModels.Section;
import com.codementor.course.handout.PdfFixtures.PageSpec;
import com.codementor.course.handout.PdfFixtures.Xref;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfParserTest {
    @TempDir Path dir;

    private static final String CODE = "BT /F2 10 Tf 12 TL 72 560 Td (public class Demo {) Tj T* "
            + "(    public static void main\\(String[] args\\) {) Tj T* (        System.out.println\\(\"hi\"\\);) Tj T* "
            + "(    }) Tj T* (}) Tj ET\n";

    private static String footer(int page) {
        return "BT /F1 9 Tf 290 20 Td (Page " + page + ") Tj ET\n";
    }

    private static String chinesePage() {
        return PdfFixtures.lines("F3", 18, 72, 780, List.of("第一章 集合框架"))
                + PdfFixtures.lines("F3", 11, 72, 740, List.of("ArrayList 底层是动态数组，扩容为原来的 1.5 倍。",
                "①  遍历时不要直接删除元素，否则会抛出并发修改异常。"))
                + CODE + footer(1);
    }

    private static String englishPage(int page) {
        return PdfFixtures.lines("F1", 11, 72, 740, List.of("Generics let a collection say what it holds.",
                "Wildcards relax that for methods that only read.")) + footer(page);
    }

    private static byte[] textDocument(Xref xref, boolean flate) {
        return PdfFixtures.document(List.of(PageSpec.text(chinesePage()), PageSpec.text(englishPage(2)),
                PageSpec.text(englishPage(3))), xref, flate, true, "");
    }

    @Test
    void rotatedTextAdvancesAlongTheTextAxisIncludingSpacingAndTjAdjustments() throws Exception {
        String content = "BT /F2 10 Tf 1 Tc 2 Tw 0 1 -1 0 50 100 Tm [(A ) -600 (B)] TJ (C) Tj ET";
        byte[] pdf = PdfFixtures.document(List.of(PageSpec.text(content)), Xref.STREAM, true, true, "");
        var page = new MiniPdfTextSource().read(pdf, () -> false).get(0);
        assertEquals(4, page.glyphs());
        assertEquals(0, page.unknownGlyphs());
        assertEquals("A  B", page.runs().get(0).text());
        var second = page.runs().get(1);
        assertEquals("C", second.text());
        assertEquals(50, second.x(), 1e-6);
        // Three 6-point glyphs, 3 character spaces, 2 points of word spacing and a 6-point TJ gap.
        assertEquals(129, second.y(), 1e-6);
    }

    private static Path write(Path dir, String name, byte[] bytes) throws Exception {
        return Files.write(dir.resolve(name), bytes);
    }

    private static String all(List<Section> sections) {
        StringBuilder text = new StringBuilder();
        for (Section section : sections) text.append(section.locator).append('\n').append(section.rendered()).append('\n');
        return text.toString();
    }

    // ------------------------------------------------------------------ text PDFs

    @Test
    void chineseType0WithToUnicodeIsReadPageByPageWithCodeIndentation() throws Exception {
        Parsed parsed = HandoutImporter.read(write(dir, "集合.pdf", textDocument(Xref.TABLE, true)));
        assertEquals("pdf", parsed.format());
        assertEquals("集合", parsed.title());
        assertEquals(List.of(), parsed.warnings());
        assertEquals("", parsed.sourceUrl());
        assertEquals(HandoutModels.SOURCE_FILE, parsed.sourceKind());
        Section first = parsed.sections().get(0);
        assertEquals("第 1 页", first.locator);
        assertEquals("第一章 集合框架", first.heading);
        assertTrue(first.text.contains("ArrayList 底层是动态数组，扩容为原来的 1.5 倍。"), first.text);
        assertTrue(first.text.contains("遍历时不要直接删除元素"), first.text);
        assertEquals(1, first.codeBlocks.size());
        assertEquals("java", first.codeBlocks.get(0).lang);
        assertEquals("public class Demo {\n    public static void main(String[] args) {\n        System.out.println(\"hi\");\n    }\n}",
                first.codeBlocks.get(0).code);
        assertTrue(first.symbols.contains("System.out.println"), first.symbols.toString());
        assertEquals(List.of("第 1 页", "第 2 页", "第 3 页"), parsed.sections().stream().map(s -> s.locator).toList());
        assertFalse(all(parsed.sections()).contains("Page "), "repeated footers are dropped");
    }

    @Test
    void xrefStreamsObjectStreamsAndRebuiltXrefsGiveTheSameText() throws Exception {
        String expected = all(HandoutImporter.read(write(dir, "a.pdf", textDocument(Xref.TABLE, false))).sections());
        for (Xref xref : List.of(Xref.STREAM, Xref.NONE)) {
            for (boolean flate : new boolean[]{false, true}) {
                String name = xref + "-" + flate + ".pdf";
                assertEquals(expected, all(HandoutImporter.read(write(dir, name, textDocument(xref, flate))).sections()), name);
            }
        }
        // A wrong startxref offset falls back to scanning the objects.
        byte[] bytes = textDocument(Xref.TABLE, true);
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        int at = text.lastIndexOf("startxref\n") + "startxref\n".length();
        String broken = text.substring(0, at) + "9" + text.substring(at);
        assertEquals(expected, all(HandoutImporter.read(write(dir, "offset.pdf", broken.getBytes(StandardCharsets.ISO_8859_1))).sections()));
    }

    @Test
    void mixedJavaCommentsAndArrayRangesSurviveBrokenCompressedXref() throws Exception {
        String content = "BT /F2 10 Tf 72 700 Td (public class Demo {) Tj 0 -12 Td "
                + "[-2400 (int count = 0; // )] TJ /F3 10 Tf <01000101010201030105> Tj "
                + "0 -12 Td /F2 10 Tf (}) Tj ET";
        byte[] bytes = PdfFixtures.document(List.of(PageSpec.text(content)), Xref.STREAM, true, true, "");
        String pdf = new String(bytes, StandardCharsets.ISO_8859_1);
        for (String input : List.of(pdf, pdf.substring(0, pdf.lastIndexOf("startxref")))) {
            var parsed = HandoutImporter.read(write(dir, "混排.pdf", input.getBytes(StandardCharsets.ISO_8859_1)));
            assertEquals("public class Demo {\n    int count = 0; // 中文𠀀fi" + Character.toString(0x20400) + "\n}",
                    parsed.sections().get(0).codeBlocks.get(0).code);
        }
    }

    @Test
    void packedPngSubFilterRoundsPixelWidthUpAndRejectsImpossibleRows() throws Exception {
        var params = java.util.Map.<String, Object>of("Predictor", 15d, "Colors", 3d,
                "BitsPerComponent", 4d, "Columns", 2d);
        var stream = new PdfObjects.Stream(java.util.Map.of("Filter", new PdfObjects.Name("FlateDecode"),
                "DecodeParms", params), PdfFixtures.deflate(new byte[]{1, 4, 5, 3, 2, 1, 2, 3}));
        byte[] decoded = PdfFilters.decode(stream, value -> value, new PdfFilters.Budget(128));
        assertTrue(Arrays.equals(new byte[]{4, 5, 7, 5, 7, 10}, decoded));
        assertThrows(PdfFilters.Unsupported.class, () -> PdfFilters.predict(new byte[4],
                java.util.Map.of("Predictor", 12d, "Columns", 2147483647d)));
    }

    @Test
    void repeatedRawStreamsAndAscii85ExpansionSpendTheBudget() throws Exception {
        var budget = new PdfFilters.Budget(7);
        var stream = new PdfObjects.Stream(java.util.Map.of(), new byte[4]);
        PdfFilters.decode(stream, value -> value, budget);
        assertThrows(HandoutException.class, () -> PdfFilters.decode(stream, value -> value, budget));
        assertThrows(HandoutException.class, () -> PdfFilters.ascii85(new byte[]{'z', 'z'}, new PdfFilters.Budget(7)));
    }

    @Test
    void invalidCidWidthRangeCannotWrapTheLoopCounter() {
        var pdf = new PdfFixtures();
        pdf.add("<</Type/Catalog/Pages 2 0 R>>");
        pdf.add("<</Type/Pages/Kids[3 0 R]/Count 1>>");
        pdf.add("<</Type/Page/Contents 4 0 R/Resources<</Font<</F 5 0 R>>>>>>");
        pdf.stream("", "BT /F 10 Tf <0001> Tj ET".getBytes(StandardCharsets.US_ASCII), true);
        pdf.add("<</Type/Font/Subtype/Type0/DescendantFonts[<</W[2147483647 2147483647 600]>>]>>");
        var error = assertThrows(HandoutException.class,
                () -> new MiniPdfTextSource().read(pdf.build(1, Xref.TABLE, ""), () -> false));
        assertEquals(HandoutException.PDF_LIMIT, error.getMessage());
    }

    @Test
    void wordGapsInTjArraysAndSeparateRunsBecomeSpaces() throws Exception {
        String content = "BT /F1 11 Tf 72 700 Td [(Hel) -20 (lo) -400 (World)] TJ ET\n"
                + "BT /F1 11 Tf 72 680 Td (left) Tj ET BT /F1 11 Tf 120 680 Td (right) Tj ET\n"
                + PdfFixtures.lines("F1", 11, 72, 640, List.of("A paragraph long enough to count as real text on this page."));
        byte[] pdf = PdfFixtures.document(List.of(PageSpec.text(content), PageSpec.text(englishPage(2))), Xref.TABLE, false, true, "");
        String text = all(HandoutImporter.read(write(dir, "gaps.pdf", pdf)).sections());
        assertTrue(text.contains("Hello World"), text);
        assertTrue(text.contains("left right"), text);
    }

    @Test
    void anotherTextSourceCanReplaceTheBuiltInOne() throws Exception {
        PdfTextSource fake = (pdf, cancelled) -> List.of(new PdfTextSource.Page(1, 595, 842, List.of(
                new PdfTextSource.Run("由其他 PDF 库提供的文字，用来确认接口可以替换内置的提取器。".repeat(3), 72, 400, 700, 11, "Song", false, 6)),
                60, 0, false, List.of()));
        List<HandoutSlicer.Draft> drafts = PdfParser.parse(fake, new byte[0], new ArrayList<>(), () -> false);
        assertEquals("第 1 页", drafts.get(0).locator);
    }

    // ------------------------------------------------------------------ scans and fonts

    @Test
    void aWholeScannedDocumentIsRefusedBeforeThePreview() throws Exception {
        byte[] pdf = PdfFixtures.document(List.of(PageSpec.image(""), PageSpec.image(""), PageSpec.image(footer(3))),
                Xref.TABLE, true, true, "");
        HandoutException error = assertThrows(HandoutException.class, () -> HandoutImporter.read(write(dir, "扫描.pdf", pdf)));
        assertEquals(HandoutException.SCANNED, error.getMessage());
        // No text at all and no image: still nothing to import, explained the same way.
        byte[] empty = PdfFixtures.document(List.of(PageSpec.text("")), Xref.TABLE, false, true, "");
        assertEquals(HandoutException.SCANNED, assertThrows(HandoutException.class,
                () -> HandoutImporter.read(write(dir, "空白.pdf", empty))).getMessage());
    }

    @Test
    void imageOnlyPagesAreNamedInAWarningAndLeftOut() throws Exception {
        byte[] pdf = PdfFixtures.document(List.of(PageSpec.text(chinesePage()), PageSpec.text(englishPage(2)),
                PageSpec.image(footer(3)), PageSpec.text(englishPage(4)), PageSpec.image("")), Xref.STREAM, true, true, "");
        Parsed parsed = HandoutImporter.read(write(dir, "部分扫描.pdf", pdf));
        assertEquals(List.of("第 3、5 页几乎没有文字（可能是图片或扫描页），这些页不会被引用。"), parsed.warnings());
        assertEquals(List.of("第 1 页", "第 2 页", "第 4 页"), parsed.sections().stream().map(s -> s.locator).toList());
    }

    @Test
    void unknownFontEncodingsWarnOrRefuse() throws Exception {
        // Type0 without ToUnicode: nothing can be mapped.
        byte[] unmapped = PdfFixtures.document(List.of(PageSpec.text(PdfFixtures.lines("F3", 11, 72, 740,
                List.of("没有映射表的中文字体，提取不出可读文字。", "第二行同样无法识别。", "第三行也是这样的情况。")))),
                Xref.TABLE, true, false, "");
        assertEquals(HandoutException.PDF_FONT, assertThrows(HandoutException.class,
                () -> HandoutImporter.read(write(dir, "字体.pdf", unmapped))).getMessage());

        // A little unmapped text among plenty of readable text: imported with a warning.
        String page = englishPage(1) + PdfFixtures.lines("F1", 11, 72, 600, List.of(
                "More readable prose so that the unknown glyphs stay a small share of the page text.",
                "And another line of readable prose for the same reason, long enough to matter."))
                + "BT /F1 11 Tf 72 500 Td <0102030405060708090A0B0C0D0E0F101112131415161718> Tj ET\n";
        byte[] partly = PdfFixtures.document(List.of(PageSpec.text(page)), Xref.TABLE, false, true, "");
        Parsed parsed = HandoutImporter.read(write(dir, "部分乱码.pdf", partly));
        assertEquals(List.of(PdfParser.GARBLED_WARNING), parsed.warnings());
    }

    // ------------------------------------------------------------------ broken, encrypted, oversized

    @Test
    void brokenAndNonPdfFilesAreExplained() throws Exception {
        assertEquals(HandoutException.PDF_BROKEN, assertThrows(HandoutException.class,
                () -> HandoutImporter.read(write(dir, "假.pdf", "这不是 PDF".getBytes(StandardCharsets.UTF_8)))).getMessage());
        byte[] whole = textDocument(Xref.TABLE, true);
        byte[] truncated = Arrays.copyOf(whole, 120);
        HandoutException error = assertThrows(HandoutException.class, () -> HandoutImporter.read(write(dir, "截断.pdf", truncated)));
        assertTrue(error.getMessage().equals(HandoutException.PDF_BROKEN) || error.getMessage().equals(HandoutException.SCANNED),
                error.getMessage());
        byte[] noCatalog = "%PDF-1.7\n1 0 obj\n<</Type/Pages/Kids[]/Count 0>>\nendobj\ntrailer\n<</Size 2>>\n%%EOF\n"
                .getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(HandoutException.PDF_BROKEN, assertThrows(HandoutException.class,
                () -> HandoutImporter.read(write(dir, "无目录.pdf", noCatalog))).getMessage());
    }

    @Test
    void everyEncryptedPdfIsRefusedWithoutTryingToDecrypt() throws Exception {
        String encrypt = "/Encrypt<</Filter/Standard/V 1/R 2/O(xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx)/U(xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx)/P -4>>";
        for (Xref xref : Xref.values()) {
            byte[] pdf = PdfFixtures.document(List.of(PageSpec.text(englishPage(1))), xref, false, true, encrypt);
            assertEquals(HandoutException.PDF_ENCRYPTED, assertThrows(HandoutException.class,
                    () -> HandoutImporter.read(write(dir, "加密-" + xref + ".pdf", pdf))).getMessage(), xref.toString());
        }
    }

    @Test
    void decompressionBombsAndDeepNestingStopTheParse() throws Exception {
        // 80 MB of zeros compresses to well under 100 KB, beyond the per-stream and total budgets.
        PdfFixtures pdf = new PdfFixtures();
        int catalog = pdf.add("<</Type/Catalog/Pages 2 0 R>>");
        int pages = pdf.add("placeholder");
        int contents = pdf.stream("", new byte[80 * 1024 * 1024], true);
        int page = pdf.add("<</Type/Page/Parent 2 0 R/Contents " + contents + " 0 R/MediaBox[0 0 595 842]>>");
        pdf.set(pages, "<</Type/Pages/Kids[" + page + " 0 R]/Count 1>>");
        byte[] bomb = pdf.build(catalog, Xref.TABLE, "");
        assertTrue(bomb.length < 1024 * 1024, "the fixture itself is small: " + bomb.length);
        assertEquals(HandoutException.PDF_LIMIT, assertThrows(HandoutException.class,
                () -> HandoutImporter.read(write(dir, "炸弹.pdf", bomb))).getMessage());

        PdfFilters.Budget budget = new PdfFilters.Budget(1024);
        assertThrows(HandoutException.class, () -> PdfFilters.inflate(PdfFixtures.deflate(new byte[4096]), budget));

        String deep = "[".repeat(PdfLexer.MAX_DEPTH + 10) + "]".repeat(PdfLexer.MAX_DEPTH + 10);
        HandoutException nested = assertThrows(HandoutException.class,
                () -> new PdfLexer(deep.getBytes(StandardCharsets.ISO_8859_1), false).next());
        assertEquals(HandoutException.PDF_LIMIT, nested.getMessage());
    }

    @Test
    void cancellationStopsDuringInflationAndFolderTraversal() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var budget = new PdfFilters.Budget(1_000_000, () -> calls.incrementAndGet() == 2);
        var error = assertThrows(HandoutException.class,
                () -> PdfFilters.inflate(PdfFixtures.deflate(new byte[200_000]), budget));
        assertEquals("已取消。", error.getMessage());
        calls.set(0);
        assertThrows(HandoutException.class,
                () -> HandoutImporter.collect(List.of(dir), () -> calls.incrementAndGet() == 2));
    }

    @Test
    void cancellationStopsBetweenPages() throws Exception {
        Path file = write(dir, "取消.pdf", textDocument(Xref.TABLE, true));
        HandoutException error = assertThrows(HandoutException.class, () -> HandoutImporter.read(file, () -> true));
        assertEquals("已取消。", error.getMessage());
    }

    @Test
    void foldersOfferPdfsAndTheFileStaysWhereItIs() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("讲义"));
        Path pdf = write(folder, "第1讲.pdf", textDocument(Xref.TABLE, true));
        assertTrue(HandoutImporter.isCandidate(pdf));
        assertEquals(List.of(pdf), HandoutImporter.collect(List.of(folder)));
        Parsed parsed = HandoutImporter.read(pdf);
        assertEquals(pdf.toAbsolutePath().normalize(), parsed.source());
        assertEquals(Files.size(pdf), parsed.size());
        assertEquals(HandoutImporter.digest(pdf), parsed.fileHash());
        assertEquals(1, HandoutModels.parserVersion("pdf"));
    }
}
