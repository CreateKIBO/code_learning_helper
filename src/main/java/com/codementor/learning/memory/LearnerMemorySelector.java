package com.codementor.learning.memory;

import com.codementor.learning.KnowledgePointNormalizer;
import com.codementor.learning.TextTokens;
import com.codementor.learning.memory.LearnerMemoryCore.EntryView;
import com.codementor.learning.memory.LearnerMemoryModels.Source;
import com.codementor.learning.memory.LearnerMemoryModels.Status;
import com.codementor.model.PrivacyFilter;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Picks the few learner-memory entries related to one request and formats them once, for both the code mentor's
 * LEARNER_MEMORY block and the course tutor's {@code learner_memory} field. Pure and local: only the shared,
 * code-free layer is used; project anchors are never part of a request.
 */
public final class LearnerMemorySelector {
    public static final int MAX_CHARS = 1_500;
    public static final int MAX_ITEMS = 5;
    static final String DATA_BOUNDARY = LearnerMemorySanitizer.DATA_BOUNDARY;

    private LearnerMemorySelector() {}

    public record Item(String memoryId, String knowledgePoint, String status, List<String> sources, String pattern,
                       List<String> priorAngles, String recentQuestion) {
        /** The item as text; its length is what the budget counts. */
        String text() {
            StringBuilder text = new StringBuilder("- 知识点：").append(knowledgePoint)
                    .append("（").append(status).append("；来源：").append(String.join("、", sources)).append("）");
            if (!pattern.isBlank()) text.append("\n  以前卡在：").append(pattern);
            if (!priorAngles.isEmpty()) text.append("\n  讲过的角度：").append(String.join("；", priorAngles));
            if (!recentQuestion.isBlank()) text.append("\n  以前的提问：").append(recentQuestion);
            return text.toString();
        }

        JsonObject json() {
            JsonObject item = new JsonObject();
            item.addProperty("knowledge_point", knowledgePoint);
            item.addProperty("status", status);
            JsonArray from = new JsonArray();
            sources.forEach(from::add);
            item.add("sources", from);
            if (!pattern.isBlank()) item.addProperty("pattern", pattern);
            JsonArray angles = new JsonArray();
            priorAngles.forEach(angles::add);
            item.add("prior_angles", angles);
            if (!recentQuestion.isBlank()) item.addProperty("recent_question", recentQuestion);
            return item;
        }
    }

    /** What one request carries; {@link #EMPTY} when nothing is related (nothing is injected then). */
    public record Injection(List<Item> items, String text, String digest) {
        public static final Injection EMPTY = new Injection(List.of(), "", "");

        public boolean isEmpty() { return items.isEmpty(); }

        public JsonArray json() {
            JsonArray array = new JsonArray();
            for (Item item : items) array.add(item.json());
            return array;
        }
    }

    /**
     * @param query              the question, code and context words of this request (local only)
     * @param courseId           the current course, whose entries count a little more; may be empty
     * @param duplicateQuestion  true for a question the request already carries in {@code course_memory}
     * @param budget             characters left for learner memory, at most {@link #MAX_CHARS}
     */
    public static Injection select(List<EntryView> entries, String query, String courseId,
                                   Predicate<String> duplicateQuestion, int budget) {
        if (entries == null || entries.isEmpty() || query == null || query.isBlank()) return Injection.EMPTY;
        int limit = Math.min(MAX_CHARS, budget);
        if (limit <= 0) return Injection.EMPTY;
        Set<String> queryTokens = new HashSet<>();
        TextTokens.forEach(query, queryTokens::add);
        String queryKey = KnowledgePointNormalizer.key(query);
        List<Scored> scored = new ArrayList<>();
        for (EntryView entry : entries) {
            if (entry.status() == Status.MASTERED) continue;
            if (duplicateQuestion != null && entry.recentQuestions().stream().anyMatch(duplicateQuestion)) continue;
            String key = KnowledgePointNormalizer.key(entry.knowledgePoint());
            boolean named = key.length() >= 2 && queryKey.contains(key);
            Set<String> own = new HashSet<>();
            TextTokens.forEach(entry.knowledgePoint(), own::add);
            TextTokens.forEach(entry.patternSummary(), own::add);
            for (String question : entry.recentQuestions()) TextTokens.forEach(question, own::add);
            int overlap = 0;
            for (String token : own) if (queryTokens.contains(token)) overlap++;
            if (!named && overlap < 2) continue;
            double score = (named ? 3 : 0) + overlap / Math.sqrt(Math.max(1, own.size()));
            if (entry.status() == Status.NEEDS_PRACTICE) score *= 1.3;
            if (courseId != null && !courseId.isBlank() && courseId.equals(entry.courseId())) score *= 1.5;
            scored.add(new Scored(entry, score));
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(Comparator.comparingLong((Scored s) -> s.entry().lastTriggeredAt()).reversed()));
        List<Item> items = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (Scored candidate : scored) {
            if (items.size() >= MAX_ITEMS) break;
            Item item = item(candidate.entry());
            String line = item.text();
            int added = (text.length() == 0 ? 0 : 1) + line.length();
            if (text.length() + added > limit) continue;
            if (text.length() > 0) text.append('\n');
            text.append(line);
            items.add(item);
        }
        if (items.isEmpty()) return Injection.EMPTY;
        String formatted = text.toString();
        return new Injection(List.copyOf(items), formatted, digest(formatted));
    }

    private record Scored(EntryView entry, double score) {}

    static Item item(EntryView entry) {
        List<String> sources = new ArrayList<>();
        for (Source source : entry.sources()) sources.add(sourceLabel(source));
        List<String> angles = new ArrayList<>();
        for (String angle : entry.priorAngles()) angles.add(clean(angle));
        String question = entry.recentQuestions().isEmpty() ? ""
                : clean(entry.recentQuestions().get(entry.recentQuestions().size() - 1));
        return new Item(entry.memoryId(), clean(entry.knowledgePoint()), statusLabel(entry.status()),
                List.copyOf(sources), clean(entry.patternSummary()), List.copyOf(angles), question);
    }

    public static String statusLabel(Status status) {
        return switch (status) {
            case NEEDS_PRACTICE -> "高频需练习";
            case ACTIVE -> "进行中";
            case MASTERED -> "已掌握";
        };
    }

    public static String sourceLabel(Source source) {
        return switch (source) {
            case QUESTION -> "问答";
            case ASSESSMENT -> "练习";
            case REVIEW -> "评审";
        };
    }

    /** Masked again like any outgoing learner data, and never carrying the data boundary. */
    static String clean(String text) {
        String masked = PrivacyFilter.mask(text == null ? "" : text);
        return masked == null ? "" : masked.replace(DATA_BOUNDARY, "CODEMENTOR_DATA_REMOVED");
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("learner-memory\u0000" + text).getBytes(StandardCharsets.UTF_8)), 0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
