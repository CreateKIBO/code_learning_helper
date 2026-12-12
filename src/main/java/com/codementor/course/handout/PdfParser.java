package com.codementor.course.handout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * A PDF handout: text pages become drafts located by physical page ({@code 第 N 页}), monospaced lines become
 * code with their indentation. Whole-document scans are refused, image-only pages are named in a warning, and
 * fonts whose text cannot be recovered are warned about or refused. Never OCRs, never guesses text.
 */
final class PdfParser {
    static final int SCANNED_AVERAGE = 30;
    static final int SCANNED_TOTAL = 200;
    static final int IMAGE_PAGE_CHARS = 20;
    static final double UNKNOWN_WARN = 0.05;
    static final double UNKNOWN_REJECT = 0.30;
    static final int MIN_GLYPHS_FOR_RATIO = 40;
    static final String GARBLED_WARNING = "部分文字可能识别不正确，请对照原文确认。";

    private PdfParser() {}

    static List<HandoutSlicer.Draft> parse(byte[] pdf, List<String> warnings, BooleanSupplier cancelled)
            throws HandoutException {
        return parse(new MiniPdfTextSource(), pdf, warnings, cancelled);
    }

    static List<HandoutSlicer.Draft> parse(PdfTextSource source, byte[] pdf, List<String> warnings,
                                           BooleanSupplier cancelled) throws HandoutException {
        List<PdfTextSource.Page> pages = source.read(pdf, cancelled);
        if (pages.isEmpty()) throw new HandoutException(HandoutException.PDF_BROKEN);
        int glyphs = 0;
        int unknown = 0;
        int chars = 0;
        boolean anyImage = false;
        List<List<PdfLayout.Line>> lines = new ArrayList<>();
        int[] pageChars = new int[pages.size()];
        for (int i = 0; i < pages.size(); i++) {
            PdfTextSource.Page page = pages.get(i);
            if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
            glyphs += page.glyphs();
            unknown += page.unknownGlyphs();
            anyImage |= page.hasImage();
            List<PdfLayout.Line> pageLines = PdfLayout.lines(page);
            lines.add(pageLines);
            for (PdfLayout.Line line : pageLines) pageChars[i] += visible(line.text());
            chars += pageChars[i];
            for (String warning : page.warnings()) if (!warnings.contains(warning)) warnings.add(warning);
        }
        if (glyphs >= MIN_GLYPHS_FOR_RATIO && unknown > glyphs * UNKNOWN_REJECT) {
            throw new HandoutException(HandoutException.PDF_FONT);
        }
        double average = (double) chars / pages.size();
        if (average < SCANNED_AVERAGE && (anyImage || chars < SCANNED_TOTAL)) {
            throw new HandoutException(HandoutException.SCANNED);
        }
        if (glyphs >= MIN_GLYPHS_FOR_RATIO && unknown > glyphs * UNKNOWN_WARN) warnings.add(GARBLED_WARNING);
        List<Integer> imagePages = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            if (pageChars[i] < IMAGE_PAGE_CHARS && pages.get(i).hasImage()) imagePages.add(pages.get(i).number());
        }
        if (!imagePages.isEmpty()) warnings.add(imagePageWarning(imagePages));

        Set<String> repeated = repeatedMargins(pages, lines);
        List<HandoutSlicer.Draft> drafts = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
            PdfTextSource.Page page = pages.get(i);
            if (pageChars[i] < IMAGE_PAGE_CHARS && page.hasImage()) continue;
            List<PdfLayout.Line> kept = new ArrayList<>();
            for (PdfLayout.Line line : lines.get(i)) {
                if (line.isBlank()) continue;
                if (inMargin(page, line) && repeated.contains(normalize(line.text()))) continue;
                kept.add(line);
            }
            if (kept.isEmpty()) continue;
            drafts.add(draft(page, kept));
        }
        return drafts;
    }

    static String imagePageWarning(List<Integer> pages) {
        List<String> shown = new ArrayList<>();
        for (int i = 0; i < pages.size() && i < 20; i++) shown.add(String.valueOf(pages.get(i)));
        String list = String.join("、", shown) + (pages.size() > 20 ? " 等" : "");
        return "第 " + list + " 页几乎没有文字（可能是图片或扫描页），这些页不会被引用。";
    }

    private static int visible(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) if (!Character.isWhitespace(text.charAt(i))) count++;
        return count;
    }

    private static boolean inMargin(PdfTextSource.Page page, PdfLayout.Line line) {
        double height = page.height() <= 0 ? 792 : page.height();
        return line.y() > height * 0.95 || line.y() < height * 0.05;
    }

    /** Page numbers and running titles: the same text in the top or bottom 5% of more than 60% of pages. */
    private static Set<String> repeatedMargins(List<PdfTextSource.Page> pages, List<List<PdfLayout.Line>> lines) {
        if (pages.size() < 3) return Set.of();
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < pages.size(); i++) {
            Set<String> seen = new HashSet<>();
            for (PdfLayout.Line line : lines.get(i)) {
                if (!line.isBlank() && inMargin(pages.get(i), line)) seen.add(normalize(line.text()));
            }
            for (String text : seen) counts.merge(text, 1, Integer::sum);
        }
        Set<String> repeated = new HashSet<>();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > pages.size() * 0.6) repeated.add(entry.getKey());
        }
        return repeated;
    }

    private static String normalize(String text) {
        return text.strip().replaceAll("\\d+", "#").replaceAll("\\s+", " ");
    }

    private static HandoutSlicer.Draft draft(PdfTextSource.Page page, List<PdfLayout.Line> lines) {
        String heading = heading(lines);
        HandoutSlicer.Draft draft = new HandoutSlicer.Draft("第 " + page.number() + " 页", heading);
        double left = Double.MAX_VALUE;
        for (PdfLayout.Line line : lines) if (line.monospace()) left = Math.min(left, line.x());
        List<String> prose = new ArrayList<>();
        List<String> code = new ArrayList<>();
        PdfLayout.Line previous = null;
        for (PdfLayout.Line line : lines) {
            boolean gap = previous != null && previous.y() - line.y() > Math.max(previous.fontSize(), line.fontSize()) * 1.8;
            if (line.monospace()) {
                if (!prose.isEmpty()) {
                    draft.textOrCode(prose);
                    prose.clear();
                }
                if (gap && !code.isEmpty()) code.add("");
                code.add(PdfLayout.indented(line, left));
            } else {
                if (!code.isEmpty()) {
                    flushCode(draft, code);
                }
                if (gap && !prose.isEmpty()) prose.add("");
                prose.add(line.text().strip());
            }
            previous = line;
        }
        if (!prose.isEmpty()) draft.textOrCode(prose);
        if (!code.isEmpty()) flushCode(draft, code);
        return draft;
    }

    private static void flushCode(HandoutSlicer.Draft draft, List<String> code) {
        boolean java = code.stream().anyMatch(JavaSymbols::looksLikeCode);
        draft.code(java ? "java" : "", String.join("\n", code));
        code.clear();
    }

    /** The first line when it is set clearly larger than the page's body text. */
    private static String heading(List<PdfLayout.Line> lines) {
        List<Double> sizes = new ArrayList<>();
        for (PdfLayout.Line line : lines) sizes.add(line.fontSize());
        sizes.sort(Double::compare);
        double median = sizes.get(sizes.size() / 2);
        PdfLayout.Line first = lines.get(0);
        if (lines.size() > 1 && !first.monospace() && first.fontSize() >= median * 1.25 && first.text().strip().length() <= 80) {
            return first.text().strip();
        }
        return "";
    }
}
