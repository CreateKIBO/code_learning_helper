package com.codementor.learning;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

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
        forEach(text, result::add);
        return result;
    }

    /** Emits terms in reading order without retaining a list for a whole section. */
    public static void forEach(String text, Consumer<String> out) {
        if (text == null || text.isEmpty()) return;
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        int pos = 0;
        while (pos < normalized.length()) {
            int point = normalized.codePointAt(pos);
            int start = pos;
            pos += Character.charCount(point);
            if (isWord(point)) {
                while (pos < normalized.length() && isWord(normalized.charAt(pos))) pos++;
                emitWord(normalized.substring(start, pos), out);
            } else if (Character.isIdeographic(point)) {
                // Adjacent pairs overlap. Advance by code point so supplementary Han stay intact.
                int previous = start;
                while (pos < normalized.length() && Character.isIdeographic(normalized.codePointAt(pos))) {
                    int next = pos + Character.charCount(normalized.codePointAt(pos));
                    out.accept(normalized.substring(previous, next));
                    previous = pos;
                    pos = next;
                }
                if (previous == start) out.accept(normalized.substring(start, pos));
            }
        }
    }

    private static boolean isWord(int c) {
        return c < 128 && (Character.isLetterOrDigit(c) || c == '_');
    }

    private static void emitWord(String word, Consumer<String> out) {
        if (word.length() < 2) return;
        String lower = word.toLowerCase(Locale.ROOT);
        if (!STOP.contains(lower)) out.accept(lower);

        // As with String.split, trailing underscores alone do not produce a second part.
        int end = word.length();
        while (end > 0 && word.charAt(end - 1) == '_') end--;
        int start = 0;
        for (int i = 0; i < end; i++) {
            char c = word.charAt(i);
            boolean camel = i > 0 && Character.isUpperCase(c)
                    && (Character.isLowerCase(word.charAt(i - 1)) || Character.isDigit(word.charAt(i - 1)));
            if (c == '_' || camel) {
                emitPart(lower, start, i, out);
                start = c == '_' ? i + 1 : i;
            }
        }
        if (start > 0) emitPart(lower, start, end, out);
    }

    private static void emitPart(String lower, int start, int end, Consumer<String> out) {
        if (end - start < 2) return;
        String part = lower.substring(start, end);
        if (!STOP.contains(part)) out.accept(part);
    }
}
