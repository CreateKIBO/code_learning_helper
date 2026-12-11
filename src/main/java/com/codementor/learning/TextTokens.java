package com.codementor.learning;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Local search terms shared by handout recall and learner-memory selection. Nothing here leaves the machine.
 */
public final class TextTokens {
    private static final Set<String> STOP = Set.of("the", "and", "is", "of", "to", "in", "it", "for", "an", "be", "on");

    private TextTokens() {}

    /**
     * Terms: lower-cased ASCII words (identifiers also split at camel case) and Chinese character pairs; a
     * lone Chinese character counts on its own.
     */
    public static List<String> tokens(String text) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isEmpty()) return result;
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder word = new StringBuilder();
        StringBuilder han = new StringBuilder();
        normalized.codePoints().forEach(point -> {
            if (point < 128 && (Character.isLetterOrDigit(point) || point == '_')) {
                flushHan(han, result);
                word.appendCodePoint(point);
            } else if (Character.isIdeographic(point)) {
                flushWord(word, result);
                han.appendCodePoint(point);
            } else {
                flushWord(word, result);
                flushHan(han, result);
            }
        });
        flushWord(word, result);
        flushHan(han, result);
        return result;
    }

    private static void flushWord(StringBuilder word, List<String> out) {
        if (word.length() == 0) return;
        String raw = word.toString();
        word.setLength(0);
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.length() >= 2 && !STOP.contains(lower)) out.add(lower);
        String[] parts = raw.split("(?<=[a-z0-9])(?=[A-Z])|_");
        if (parts.length > 1) {
            for (String part : parts) {
                String piece = part.toLowerCase(Locale.ROOT);
                if (piece.length() >= 2 && !STOP.contains(piece)) out.add(piece);
            }
        }
    }

    private static void flushHan(StringBuilder han, List<String> out) {
        if (han.length() == 0) return;
        int[] points = han.codePoints().toArray();
        han.setLength(0);
        if (points.length == 1) {
            out.add(new String(points, 0, 1));
            return;
        }
        for (int i = 0; i + 1 < points.length; i++) out.add(new String(points, i, 2));
    }

}
