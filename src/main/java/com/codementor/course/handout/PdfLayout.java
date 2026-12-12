package com.codementor.course.handout;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Puts a page's shown strings back into lines: groups them by baseline, orders them left to right, restores
 * word gaps and, for monospaced code, the indentation from the x position.
 */
final class PdfLayout {
    private PdfLayout() {}

    /** One visual line of a page. {@code y} is the baseline in PDF points (y up). */
    record Line(String text, double x, double y, double fontSize, boolean monospace, double charWidth) {
        boolean isBlank() { return text.isBlank(); }
    }

    static List<Line> lines(PdfTextSource.Page page) {
        List<PdfTextSource.Run> runs = new ArrayList<>();
        for (PdfTextSource.Run run : page.runs()) if (!run.text().isEmpty()) runs.add(run);
        runs.sort(Comparator.comparingDouble((PdfTextSource.Run run) -> -run.y()).thenComparingDouble(PdfTextSource.Run::x));
        List<List<PdfTextSource.Run>> groups = new ArrayList<>();
        List<PdfTextSource.Run> current = null;
        double baseline = 0;
        double size = 0;
        for (PdfTextSource.Run run : runs) {
            double tolerance = 0.5 * Math.min(size <= 0 ? run.fontSize() : size, run.fontSize());
            if (current != null && Math.abs(run.y() - baseline) <= Math.max(tolerance, 0.5)) {
                current.add(run);
            } else {
                current = new ArrayList<>();
                current.add(run);
                groups.add(current);
                baseline = run.y();
                size = run.fontSize();
            }
        }
        List<Line> lines = new ArrayList<>();
        for (List<PdfTextSource.Run> group : groups) lines.add(join(group));
        return lines;
    }

    private static Line join(List<PdfTextSource.Run> group) {
        group.sort(Comparator.comparingDouble(PdfTextSource.Run::x));
        boolean monospace = true;
        double fontSize = 0;
        double charWidth = 0;
        boolean comment = false;
        for (PdfTextSource.Run run : group) {
            if (run.monospace() && run.text().contains("//")) comment = true;
            // Office often substitutes a proportional CJK font inside a monospace Java comment.
            if (!comment && !run.monospace() && run.text().chars().anyMatch(c -> c > 32 && c < 127)) monospace = false;
            fontSize = Math.max(fontSize, run.fontSize());
            if (run.monospace() && charWidth <= 0) charWidth = run.charWidth();
        }
        monospace &= charWidth > 0;
        if (charWidth <= 0) charWidth = group.get(0).charWidth() > 0 ? group.get(0).charWidth() : fontSize * 0.6;
        StringBuilder text = new StringBuilder();
        double end = group.get(0).x();
        for (PdfTextSource.Run run : group) {
            String piece = run.text();
            if (text.length() > 0) {
                double gap = run.x() - end;
                char last = text.charAt(text.length() - 1);
                boolean spaced = Character.isWhitespace(last) || Character.isWhitespace(piece.charAt(0));
                if (monospace && gap > charWidth * 0.5) {
                    int spaces = (int) Math.round(gap / charWidth);
                    if (spaced && Character.isWhitespace(last)) spaces--;
                    text.append(" ".repeat(Math.max(spaced ? 0 : 1, Math.min(spaces, 200))));
                } else if (!spaced && gap > 0.25 * run.fontSize()) {
                    text.append(' ');
                }
            }
            text.append(piece);
            end = Math.max(end, run.endX());
        }
        return new Line(text.toString().replace(' ', ' ').stripTrailing(), group.get(0).x(), group.get(0).y(),
                fontSize, monospace, charWidth);
    }

    /** {@code line} with leading spaces for its indentation relative to {@code left}. */
    static String indented(Line line, double left) {
        int indent = (int) Math.round((line.x() - left) / Math.max(line.charWidth(), 0.1));
        String text = line.text().stripLeading();
        int own = line.text().length() - text.length();
        return " ".repeat(Math.max(0, Math.min(indent, 120)) + own) + text;
    }
}
