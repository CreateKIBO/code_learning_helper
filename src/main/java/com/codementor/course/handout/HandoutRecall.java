package com.codementor.course.handout;

import com.codementor.learning.TextTokens;
import com.codementor.model.PrivacyFilter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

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
                                              BooleanSupplier cancelled) {
        return recall(sources.size(), sources::get, lessonId, query, code, cancelled);
    }

    /** Reads one document by stable position. A missing document is skipped. */
    @FunctionalInterface
    public interface SourceReader<E extends Exception> {
        Source read(int index) throws E;
    }

    /**
     * The storage thread keeps the catalogue stable for the duration of a search. Retain only scores
     * and positions between documents so a large course cannot pin every evicted document in memory.
     */
    public static <E extends Exception> List<HandoutExcerpt> recall(int size, SourceReader<E> reader,
            String lessonId, String query, String code, BooleanSupplier cancelled) throws E {
        if (size == 0 || cancelled.getAsBoolean()) return List.of();
        String fullQuery = (query == null ? "" : query) + "\n" + (code == null ? "" : code);
        Map<String, Term> terms = new HashMap<>();
        TextTokens.forEach(fullQuery, word -> terms.computeIfAbsent(word, key -> new Term()));
        Set<String> symbols = new HashSet<>(JavaSymbols.extract(fullQuery));
        if (terms.isEmpty() && symbols.isEmpty()) return List.of();

        List<Candidate> candidates = new ArrayList<>();
        long totalLength = 0;
        int sections = 0;
        for (int d = 0; d < size; d++) {
            if (cancelled.getAsBoolean()) return List.of();
            Source source = reader.read(d);
            if (source == null) continue;
            for (int i = 0; i < source.sections().size(); i++) {
                if (cancelled.getAsBoolean()) return List.of();
                HandoutModels.Section section = source.sections().get(i);
                Candidate candidate = new Candidate(new Position(d, i), section.order,
                        weight(source.binding(), section, lessonId));
                candidate.count(section, terms, symbols);
                // Even sections with no hits affect BM25 length normalization and document frequency.
                totalLength += candidate.length;
                sections++;
                if (candidate.matches()) candidates.add(candidate);
            }
        }
        if (candidates.isEmpty()) return List.of();
        double average = Math.max(1, (double) totalLength / sections);
        for (Term term : terms.values()) {
            term.idf = Math.log(1 + (sections - term.sections + 0.5) / (term.sections + 0.5));
        }
        List<Candidate> hits = new ArrayList<>(TOP_K + 1);
        for (Candidate candidate : candidates) {
            if (cancelled.getAsBoolean()) return List.of();
            candidate.score(terms, average);
            int rank = 0;
            while (rank < hits.size() && BEST_FIRST.compare(hits.get(rank), candidate) <= 0) rank++;
            if (rank < TOP_K) {
                hits.add(rank, candidate);
                if (hits.size() > TOP_K) hits.remove(TOP_K);
            }
        }
        return excerpts(hits, reader, isStepQuestion(query), cancelled);
    }

    private static <E extends Exception> List<HandoutExcerpt> excerpts(List<Candidate> hits,
            SourceReader<E> reader, boolean steps, BooleanSupplier cancelled) throws E {
        // Only the winning documents may need a second read, usually from the existing bounded cache.
        Map<Integer, Source> documents = new HashMap<>();
        Set<Position> direct = new LinkedHashSet<>();
        for (Candidate hit : hits) {
            if (cancelled.getAsBoolean()) return List.of();
            int index = hit.position.document();
            if (!documents.containsKey(index)) documents.put(index, reader.read(index));
            Source source = documents.get(index);
            if (source != null && hit.position.section() < source.sections().size()) direct.add(hit.position);
        }

        // Reserve the budget for direct hits first, then add neighbouring steps without duplicates.
        Set<Position> wanted = new LinkedHashSet<>(direct);
        for (Position hit : direct) {
            int count = documents.get(hit.document()).sections().size();
            int last = Math.min(count - 1, hit.section() + (steps ? 2 : 1));
            for (int i = Math.max(0, hit.section() - 1); i <= last; i++) wanted.add(new Position(hit.document(), i));
        }
        record Selection(int document, HandoutExcerpt excerpt) {}
        List<Selection> chosen = new ArrayList<>();
        int total = 0;
        for (Position position : wanted) {
            if (cancelled.getAsBoolean()) return List.of();
            Source source = documents.get(position.document());
            HandoutModels.Section section = source.sections().get(position.section());
            String text = excerptText(section);
            if (text.isBlank() || total + text.length() > MAX_TOTAL_CHARS) continue;
            total += text.length();
            var excerpt = new HandoutExcerpt(source.docKey(), section.id, source.docTitle(), section.locator,
                    section.heading, section.order, text, direct.contains(position));
            chosen.add(new Selection(position.document(), excerpt));
        }
        chosen.sort(Comparator.comparingInt(Selection::document).thenComparingInt(s -> s.excerpt().order()));
        return chosen.stream().map(Selection::excerpt).toList();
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
        // maskSourceCode also covers C/C++ #define secrets that a handout snippet may quote.
        return PrivacyFilter.maskSourceCode(text == null ? "" : text).replace(DATA_BOUNDARY, "CODEMENTOR_DATA_REMOVED");
    }

    /** Terms as {@link TextTokens#tokens}: English words, camel-case parts and Chinese character pairs. */
    static List<String> tokens(String text) {
        return TextTokens.tokens(text);
    }

    private record Position(int document, int section) {}

    private static final class Term {
        int sections;
        double idf;
    }

    private static final Comparator<Candidate> BEST_FIRST = Comparator
            .comparingDouble((Candidate item) -> item.score).reversed()
            .thenComparingInt(item -> item.position.document()).thenComparingInt(item -> item.order);

    private static final class Candidate {
        final Position position;
        final int order;
        final double weight;
        final Map<Term, Integer> frequencies = new HashMap<>();
        int length;
        int symbols;
        double score;

        Candidate(Position position, int order, double weight) {
            this.position = position;
            this.order = order;
            this.weight = weight;
        }

        void count(HandoutModels.Section section, Map<String, Term> terms, Set<String> querySymbols) {
            Consumer<String> count = token -> {
                length++;
                Term term = terms.get(token);
                if (term != null) frequencies.merge(term, 1, Integer::sum);
            };
            TextTokens.forEach(section.heading, count);
            TextTokens.forEach(section.text, count);
            for (HandoutModels.CodeBlock block : section.codeBlocks) TextTokens.forEach(block.code, count);
            for (Term term : frequencies.keySet()) term.sections++;
            for (String symbol : section.symbols) if (querySymbols.contains(symbol)) symbols++;
        }

        boolean matches() {
            return symbols > 0 || !frequencies.isEmpty();
        }

        void score(Map<String, Term> terms, double average) {
            double bm25 = 0;
            double normalization = K1 * (1 - B + B * length / average);
            for (Term term : terms.values()) {
                Integer tf = frequencies.get(term);
                if (tf != null) bm25 += term.idf * tf * (K1 + 1) / (tf + normalization);
            }
            score = (bm25 + SYMBOL_BONUS * symbols) * weight;
        }
    }
}
