package com.codementor.learning.memory;

import com.codementor.learning.KnowledgePointNormalizer;
import com.codementor.learning.memory.LearnerMemoryModels.Contribution;
import com.codementor.learning.memory.LearnerMemoryModels.Entry;
import com.codementor.learning.memory.LearnerMemoryModels.Kind;
import com.codementor.learning.memory.LearnerMemoryModels.SharedFile;
import com.codementor.learning.memory.LearnerMemoryModels.State;
import com.codementor.learning.memory.LearnerMemoryModels.Status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure rules of the shared layer, without locking or I/O.
 *
 * <p>An entry's state is the replay of its signals over its folded base: negatives in two different sessions
 * (or a repeated course question, or UNRESOLVED on an existing entry) make it need practice; two positives in a
 * row, or 「我已掌握」, master it; a negative from a new session reopens a mastered entry. Because state is always
 * replayed, marking a false positive leaves the entry exactly as if the signal had never been recorded, and
 * taking the mark back restores it: excluded contributions are kept but skipped. An entry left with nothing
 * but excluded signals is dormant: hidden everywhere and evicted first.
 */
public final class LearnerMemoryLogic {
    public static final int MAX_ENTRIES = 300;
    public static final int MAX_CONTRIBUTIONS = 20;
    public static final int MAX_EXCLUDED = 500;
    public static final int MAX_ANGLES = 3;
    public static final int MAX_QUESTIONS = 3;
    static final int MAX_SESSION_KEYS = 50;
    /** Different sessions with a negative signal before an entry needs practice. */
    public static final int PRACTICE_SESSIONS = 2;
    /** Positive signals in a row before an entry counts as mastered. */
    public static final int MASTERY_STREAK = 2;

    private LearnerMemoryLogic() {}

    public static String memoryId(String knowledgeKey) {
        return "m" + digest("learner\u0000" + knowledgeKey).substring(0, 16);
    }

    public static String sessionKey(String raw) {
        return raw == null || raw.isBlank() ? "" : digest("session\u0000" + raw).substring(0, 16);
    }

    public static boolean isExcluded(SharedFile file, String signalId) {
        if (signalId == null || signalId.isBlank()) return false;
        for (String base : file.excludedSignals) {
            if (matches(signalId, base)) return true;
        }
        return false;
    }

    static boolean matches(String signalId, String base) {
        return signalId.equals(base) || signalId.startsWith(base + ":");
    }

    /**
     * Applies a sanitized signal. Returns the entry it changed, or {@code null} when nothing changed (excluded,
     * already recorded, no knowledge point, or a positive/note for a point never seen as a problem).
     */
    static Entry apply(SharedFile file, Contribution contribution, String knowledgeKey) {
        if (knowledgeKey.isBlank() || isExcluded(file, contribution.signalId)) return null;
        String id = memoryId(knowledgeKey);
        Entry entry = find(file, id);
        Kind kind = contribution.kind();
        if (entry != null && dormant(entry) && kind != Kind.NEGATIVE) return null;
        if (entry == null) {
            if (kind != Kind.NEGATIVE) return null;
            entry = new Entry();
            entry.memoryId = id;
            entry.knowledgeKey = knowledgeKey;
            file.entries.add(entry);
        }
        for (Contribution existing : entry.contributions) {
            // The same review shown again from the cache, or the same answer stored twice, counts once.
            if (existing.signalId.equals(contribution.signalId)) return null;
        }
        entry.contributions.add(contribution);
        while (entry.contributions.size() > MAX_CONTRIBUTIONS) {
            step(entry.base, entry.contributions.remove(0));
        }
        if (!replay(entry, file.excludedSignals)) {
            file.entries.remove(entry);
            return null;
        }
        evict(file);
        return entry;
    }

    /** Only excluded signals left: kept so taking the mark back restores it, but never shown or sent. */
    public static boolean dormant(Entry entry) {
        return entry.occurrences <= 0;
    }

    /** 「我已掌握」: mastered at once, recorded like any other signal so later negatives can reopen it. */
    static Entry master(SharedFile file, String memoryId, String signalId, long at) {
        Entry entry = find(file, memoryId);
        if (entry == null || dormant(entry)) return null;
        Contribution contribution = new Contribution();
        contribution.signalId = signalId;
        contribution.kind = Kind.USER_MASTERED.name();
        contribution.at = at;
        entry.contributions.add(contribution);
        while (entry.contributions.size() > MAX_CONTRIBUTIONS) step(entry.base, entry.contributions.remove(0));
        replay(entry, file.excludedSignals);
        return entry;
    }

    /**
     * Marks {@code base} (and every signal extending it) as a false positive: its contributions stop counting.
     * Returns the IDs of the entries that changed.
     */
    static Set<String> exclude(SharedFile file, String base) {
        if (base == null || base.isBlank()) return new LinkedHashSet<>();
        if (!file.excludedSignals.contains(base)) file.excludedSignals.add(base);
        while (file.excludedSignals.size() > MAX_EXCLUDED) file.excludedSignals.remove(0);
        return replayMatching(file, base);
    }

    /** Takes a false-positive mark back: the kept contributions count again. Returns the entries that changed. */
    static Set<String> restore(SharedFile file, String base) {
        if (base == null || !file.excludedSignals.remove(base)) return new LinkedHashSet<>();
        return replayMatching(file, base);
    }

    private static Set<String> replayMatching(SharedFile file, String base) {
        Set<String> changed = new LinkedHashSet<>();
        for (Entry entry : file.entries) {
            if (entry.contributions.stream().anyMatch(item -> matches(item.signalId, base))) {
                replay(entry, file.excludedSignals);
                changed.add(entry.memoryId);
            }
        }
        return changed;
    }

    static Entry find(SharedFile file, String memoryId) {
        for (Entry entry : file.entries) if (entry.memoryId.equals(memoryId)) return entry;
        return null;
    }

    public static String knowledgeKey(String label) {
        return KnowledgePointNormalizer.key(label);
    }

    // ------------------------------------------------------------------ replay

    /** Recomputes the entry from its base and its contributions that are not excluded; false when it is dormant. */
    static boolean replay(Entry entry, List<String> excluded) {
        State state = entry.base.copy();
        for (Contribution contribution : entry.contributions) {
            if (excluded != null && excluded.stream().anyMatch(base -> matches(contribution.signalId, base))) continue;
            step(state, contribution);
        }
        entry.occurrences = state.occurrences;
        entry.distinctSessions = state.sessionKeys.size();
        entry.status = state.status.isEmpty() ? Status.ACTIVE.name() : state.status;
        entry.resolvedStreak = state.resolvedStreak;
        entry.masteredBy = state.masteredBy;
        entry.sources = new ArrayList<>(state.sources);
        entry.courseId = state.courseId;
        entry.knowledgePoint = state.label;
        entry.patternSummary = state.patternSummary;
        entry.priorAngles = new ArrayList<>(state.priorAngles);
        entry.recentQuestions = new ArrayList<>(state.recentQuestions);
        entry.lastTriggeredAt = state.lastTriggeredAt;
        return state.occurrences > 0;
    }

    static void step(State state, Contribution c) {
        Kind kind = c.kind();
        if (kind == null) return;
        switch (kind) {
            case NEGATIVE -> negative(state, c);
            case POSITIVE -> {
                if (state.occurrences == 0 || Status.MASTERED.name().equals(state.status)) return;
                state.resolvedStreak++;
                if (state.resolvedStreak >= MASTERY_STREAK) {
                    state.status = Status.MASTERED.name();
                    state.masteredBy = "AUTO";
                }
                state.lastTriggeredAt = Math.max(state.lastTriggeredAt, c.at);
            }
            case NOTE -> {
                if (state.occurrences == 0) return;
                text(state, c);
            }
            case USER_MASTERED -> {
                if (state.occurrences == 0) return;
                state.status = Status.MASTERED.name();
                state.masteredBy = "USER";
            }
        }
    }

    private static void negative(State state, Contribution c) {
        boolean seen = !c.sessionKey.isEmpty() && state.sessionKeys.contains(c.sessionKey);
        int before = state.occurrences;
        if (Status.MASTERED.name().equals(state.status)) {
            if (seen) {
                // The same session again (a repeat of what was already there) does not reopen it.
                state.occurrences++;
                text(state, c);
                return;
            }
            state.status = Status.ACTIVE.name();
            state.masteredBy = "";
            state.resolvedStreak = 0;
            state.cycleSessionKeys.clear();
        }
        state.occurrences++;
        state.resolvedStreak = 0;
        addBounded(state.sessionKeys, c.sessionKey);
        addBounded(state.cycleSessionKeys, c.sessionKey);
        if (!c.source.isEmpty() && !state.sources.contains(c.source)) state.sources.add(c.source);
        text(state, c);
        boolean practice = state.cycleSessionKeys.size() >= PRACTICE_SESSIONS || c.repeatedQuestion
                || (c.unresolved && before > 0);
        if (practice) state.status = Status.NEEDS_PRACTICE.name();
        else if (!Status.NEEDS_PRACTICE.name().equals(state.status)) state.status = Status.ACTIVE.name();
    }

    private static void text(State state, Contribution c) {
        if (!c.label.isBlank()) state.label = c.label;
        if (!c.pattern.isBlank()) state.patternSummary = c.pattern;
        if (!c.courseId.isBlank()) state.courseId = c.courseId;
        recent(state.priorAngles, c.angle, MAX_ANGLES);
        recent(state.recentQuestions, c.question, MAX_QUESTIONS);
        state.lastTriggeredAt = Math.max(state.lastTriggeredAt, c.at);
    }

    private static void recent(List<String> list, String value, int max) {
        if (value == null || value.isBlank()) return;
        list.remove(value);
        list.add(value);
        while (list.size() > max) list.remove(0);
    }

    private static void addBounded(List<String> keys, String key) {
        if (key == null || key.isEmpty() || keys.contains(key)) return;
        keys.add(key);
        while (keys.size() > MAX_SESSION_KEYS) keys.remove(0);
    }

    /** Over the limit: dormant entries first, then mastered ones, then those triggered longest ago. */
    static void evict(SharedFile file) {
        while (file.entries.size() > MAX_ENTRIES) {
            Entry victim = file.entries.stream()
                    .min(Comparator.comparing((Entry e) -> !dormant(e))
                            .thenComparing(e -> e.status() != Status.MASTERED)
                            .thenComparingLong(e -> e.lastTriggeredAt))
                    .orElseThrow();
            file.entries.remove(victim);
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
