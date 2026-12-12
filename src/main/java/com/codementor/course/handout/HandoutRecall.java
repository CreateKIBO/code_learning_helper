package com.codementor.course.handout;

import com.codementor.learning.TextTokens;
import com.codementor.model.PrivacyFilter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Local handout recall for one tutor request: BM25 over English words and Chinese character pairs, plus exact
 * Java symbol matches, weighted by whether a section belongs to this lesson. The best sections come with their
 * neighbouring steps, masked, within {@link #MAX_TOTAL_CHARS}. No model is called.
 */
public final class HandoutRecall {
    public static final int TOP_K = 4;
    public static final int MAX_TOTAL_CHARS = 6_000;
    public static final int MAX_EXCERPT_CHARS = 2_500;
    static final double K1 = 1.2;
    static final double B = 0.75;
    static final double SYMBOL_BONUS = 2.0;
    static final double THIS_LESSON = 1.6;
    static final double WHOLE_COURSE = 1.0;
    static final double OTHER_LESSON = 0.5;
    /**
     * The data boundary of the code-mentor prompts ({@code PromptBuilder}); removed from handout text so a
     * handout can never pretend to close or open a data block.
     */
    public static final String DATA_BOUNDARY = "CODEMENTOR_DATA_7E2A1F6C";
    private static final String[] STEP_WORDS = {"怎么敲", "怎么写", "如何写", "如何敲", "怎么打", "步骤", "下一步",
            "从哪开始", "从哪里开始", "怎么做", "一步一步", "一步步", "how to"};

    private HandoutRecall() {}

    /** One stored document as recall sees it. */
    public record Source(String docKey, String docTitle, HandoutModels.Binding binding, List<HandoutModels.Section> sections) {}

    /** True for 「这段怎么敲」-style questions: the tutor then walks through the handout's steps in order. */
    public static boolean isStepQuestion(String question) {
        if (question == null) return false;
        String lower = question.toLowerCase(Locale.ROOT);
        for (String word : STEP_WORDS) if (lower.contains(word)) return true;
        return false;
    }

    public static List<HandoutExcerpt> recall(List<Source> sources, String lessonId, String query, String code) {
        return recall(sources, lessonId, query, code, () -> false);
    }

    public static List<HandoutExcerpt> recall(List<Source> sources, String lessonId, String query, String code,
                                               java.util.function.BooleanSupplier cancelled) {
        List<Item> items = new ArrayList<>();
        Map<String, List<Item>> byDoc = new LinkedHashMap<>();
        for (int d = 0; d < sources.size(); d++) {
            if (cancelled.getAsBoolean()) return List.of();
            Source source = sources.get(d);
            for (HandoutModels.Section section : source.sections()) {
                Item item = new Item(source, d, section, weight(source.binding(), section, lessonId));
                items.add(item);
                byDoc.computeIfAbsent(source.docKey(), key -> new ArrayList<>()).add(item);
            }
        }
        if (items.isEmpty()) return List.of();
        String fullQuery = (query == null ? "" : query) + "\n" + (code == null ? "" : code);
        Map<String, Integer> queryTerms = counts(tokens(fullQuery));
        Set<String> querySymbols = new HashSet<>(JavaSymbols.extract(fullQuery));
        if (queryTerms.isEmpty() && querySymbols.isEmpty()) return List.of();

        Map<String, Integer> df = new HashMap<>();
        long totalLength = 0;
        for (Item item : items) {
            if (cancelled.getAsBoolean()) return List.of();
            item.terms = counts(tokens(item.section.heading + "\n" + plain(item.section)));
            for (String term : item.terms.keySet()) df.merge(term, 1, Integer::sum);
            item.length = item.terms.values().stream().mapToInt(Integer::intValue).sum();
            totalLength += item.length;
        }
        double average = Math.max(1, (double) totalLength / items.size());
        int n = items.size();
        for (Item item : items) {
            if (cancelled.getAsBoolean()) return List.of();
            double bm25 = 0;
            for (Map.Entry<String, Integer> term : queryTerms.entrySet()) {
                Integer tf = item.terms.get(term.getKey());
                if (tf == null) continue;
                int docs = df.getOrDefault(term.getKey(), 0);
                double idf = Math.log(1 + (n - docs + 0.5) / (docs + 0.5));
                bm25 += idf * tf * (K1 + 1) / (tf + K1 * (1 - B + B * item.length / average));
            }
            int symbols = 0;
            for (String symbol : item.section.symbols) if (querySymbols.contains(symbol)) symbols++;
            item.score = (bm25 + SYMBOL_BONUS * symbols) * item.weight;
        }

        List<Item> ranked = new ArrayList<>(items);
        ranked.removeIf(item -> item.score <= 0);
        ranked.sort(Comparator.comparingDouble((Item item) -> item.score).reversed()
                .thenComparingInt(item -> item.docIndex).thenComparingInt(item -> item.section.order));
        List<Item> hits = ranked.subList(0, Math.min(TOP_K, ranked.size()));
        boolean steps = isStepQuestion(query);

        // Hits first, then their neighbouring steps, each added only while the budget allows.
        List<Item> wanted = new ArrayList<>(hits);
        for (Item hit : hits) {
            List<Item> doc = byDoc.get(hit.source.docKey());
            int at = doc.indexOf(hit);
            int before = 1;
            int after = steps ? 2 : 1;
            for (int i = Math.max(0, at - before); i <= Math.min(doc.size() - 1, at + after); i++) {
                if (!wanted.contains(doc.get(i))) wanted.add(doc.get(i));
            }
        }
        List<Item> chosen = new ArrayList<>();
        int total = 0;
        for (Item item : wanted) {
            String text = excerptText(item.section);
            if (text.isBlank() || total + text.length() > MAX_TOTAL_CHARS) continue;
            item.text = text;
            total += text.length();
            chosen.add(item);
        }
        chosen.sort(Comparator.comparingInt((Item item) -> item.docIndex).thenComparingInt(item -> item.section.order));
        List<HandoutExcerpt> excerpts = new ArrayList<>();
        for (Item item : chosen) {
            excerpts.add(new HandoutExcerpt(item.source.docKey(), item.section.id, item.source.docTitle(),
                    item.section.locator, item.section.heading, item.section.order, item.text, hits.contains(item)));
        }
        return excerpts;
    }

    static double weight(HandoutModels.Binding binding, HandoutModels.Section section, String lessonId) {
        if (!section.lessonIds.isEmpty()) return section.lessonIds.contains(lessonId) ? THIS_LESSON : OTHER_LESSON;
        if (binding.isCourse()) return WHOLE_COURSE;
        return binding.lessonIds.contains(lessonId) ? THIS_LESSON : OTHER_LESSON;
    }

    /** Rendered (code fenced), masked, without the data boundary, cut to {@link #MAX_EXCERPT_CHARS} at a line end. */
    public static String excerptText(HandoutModels.Section section) {
        String text = clean(section.rendered());
        if (text.length() <= MAX_EXCERPT_CHARS) return text;
        String suffix = "\n（本节后续已省略）";
        int limit = MAX_EXCERPT_CHARS - suffix.length();
        int cut = text.lastIndexOf('\n', limit);
        if (cut < limit / 2) cut = limit;
        if (Character.isHighSurrogate(text.charAt(cut - 1))) cut--;
        return text.substring(0, cut) + suffix;
    }

    /** Masked like every other learner material sent to a model, and never carrying the data boundary. */
    public static String clean(String text) {
        return PrivacyFilter.mask(text == null ? "" : text).replace(DATA_BOUNDARY, "CODEMENTOR_DATA_REMOVED");
    }

    private static String plain(HandoutModels.Section section) {
        StringBuilder all = new StringBuilder(section.text);
        for (HandoutModels.CodeBlock block : section.codeBlocks) all.append('\n').append(block.code);
        return all.toString();
    }

    /** Terms as {@link TextTokens#tokens}: English words, camel-case parts and Chinese character pairs. */
    static List<String> tokens(String text) {
        return TextTokens.tokens(text);
    }

    private static Map<String, Integer> counts(List<String> tokens) {
        Map<String, Integer> counts = new HashMap<>();
        for (String token : tokens) counts.merge(token, 1, Integer::sum);
        return counts;
    }

    private static final class Item {
        final Source source;
        final int docIndex;
        final HandoutModels.Section section;
        final double weight;
        Map<String, Integer> terms;
        int length;
        double score;
        String text;

        Item(Source source, int docIndex, HandoutModels.Section section, double weight) {
            this.source = source;
            this.docIndex = docIndex;
            this.section = section;
            this.weight = weight;
        }
    }
}
