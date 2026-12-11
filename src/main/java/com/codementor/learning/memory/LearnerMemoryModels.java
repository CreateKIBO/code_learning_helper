package com.codementor.learning.memory;

import java.util.ArrayList;
import java.util.List;

/**
 * Stored forms of the two learner-memory layers (Gson, public fields).
 *
 * <ul>
 *   <li>Shared abstract layer {@code <config>/codementor/learner-memory.json}: one entry per knowledge point
 *   across courses and projects. Only masked, code-free summaries; never code, evidence, method names or paths.</li>
 *   <li>Project code layer {@code <system>/codementor/project-memory/<projectHash>.json}: where in this project an
 *   entry showed up, with a masked snippet of at most 300 characters for the UI. Never sent with a request.</li>
 * </ul>
 */
public final class LearnerMemoryModels {
    public static final int SHARED_VERSION = 1;
    public static final int PROJECT_VERSION = 1;

    private LearnerMemoryModels() {}

    public enum Status { ACTIVE, NEEDS_PRACTICE, MASTERED }

    public enum Source { QUESTION, ASSESSMENT, REVIEW }

    /** NEGATIVE pushes towards practice, POSITIVE towards mastery, NOTE only adds a question or angle. */
    public enum Kind { NEGATIVE, POSITIVE, NOTE, USER_MASTERED }

    // ------------------------------------------------------------------ shared layer

    public static final class SharedFile {
        public int version = SHARED_VERSION;
        public List<Entry> entries = new ArrayList<>();
        /** Signals marked as false positives; a signal whose ID equals one or starts with it plus ':' is ignored. */
        public List<String> excludedSignals = new ArrayList<>();

        void normalize() {
            if (entries == null) entries = new ArrayList<>();
            if (excludedSignals == null) excludedSignals = new ArrayList<>();
            entries.removeIf(entry -> entry == null || entry.memoryId == null || entry.memoryId.isBlank()
                    || entry.knowledgeKey == null || entry.knowledgeKey.isBlank());
            excludedSignals.removeIf(item -> item == null || item.isBlank());
            for (Entry entry : entries) entry.normalize();
        }
    }

    public static final class Entry {
        public String memoryId = "";
        /** Course where it showed up most recently; empty when only seen in the code mentor. */
        public String courseId = "";
        public String knowledgePoint = "";
        public String knowledgeKey = "";
        /** Masked, code-free summary of what went wrong, at most 80 characters. */
        public String patternSummary = "";
        public List<String> sources = new ArrayList<>();
        public int occurrences;
        public int distinctSessions;
        public String status = Status.ACTIVE.name();
        /** Explanations already given, so the next one can take another angle. */
        public List<String> priorAngles = new ArrayList<>();
        public List<String> recentQuestions = new ArrayList<>();
        public int resolvedStreak;
        public long lastTriggeredAt;
        /** {@code ""}, {@code "USER"} or {@code "AUTO"}. */
        public String masteredBy = "";
        /** Signals folded out of {@link #contributions} when it grew past its limit. */
        public State base = new State();
        /** The latest signals, oldest first; replayed over {@link #base} so a false positive can be taken back. */
        public List<Contribution> contributions = new ArrayList<>();

        void normalize() {
            if (courseId == null) courseId = "";
            if (knowledgePoint == null) knowledgePoint = "";
            if (patternSummary == null) patternSummary = "";
            if (sources == null) sources = new ArrayList<>();
            if (priorAngles == null) priorAngles = new ArrayList<>();
            if (recentQuestions == null) recentQuestions = new ArrayList<>();
            if (masteredBy == null) masteredBy = "";
            if (status() == null) status = Status.ACTIVE.name();
            if (base == null) base = new State();
            base.normalize();
            if (contributions == null) contributions = new ArrayList<>();
            contributions.removeIf(item -> item == null || item.kind() == null || item.signalId == null);
            for (Contribution contribution : contributions) contribution.normalize();
        }

        public Status status() {
            try {
                return status == null ? null : Status.valueOf(status);
            } catch (IllegalArgumentException unknown) {
                return null;
            }
        }
    }

    /** One signal as remembered by an entry; every text is already sanitized. */
    public static final class Contribution {
        public String signalId = "";
        public String source = "";
        public String kind = "";
        /** Digest of the review or lesson session; repeats within one session count once. */
        public String sessionKey = "";
        public long at;
        public String courseId = "";
        public String label = "";
        public String pattern = "";
        public String angle = "";
        public String question = "";
        public boolean repeatedQuestion;
        public boolean unresolved;

        void normalize() {
            if (source == null) source = "";
            if (sessionKey == null) sessionKey = "";
            if (courseId == null) courseId = "";
            if (label == null) label = "";
            if (pattern == null) pattern = "";
            if (angle == null) angle = "";
            if (question == null) question = "";
        }

        public Kind kind() {
            try {
                return kind == null ? null : Kind.valueOf(kind);
            } catch (IllegalArgumentException unknown) {
                return null;
            }
        }
    }

    /** Replay state; also the stored base that older contributions were folded into. */
    public static final class State {
        public int occurrences;
        public List<String> sessionKeys = new ArrayList<>();
        /** Sessions since the entry was last (re)opened; two of them make it need practice. */
        public List<String> cycleSessionKeys = new ArrayList<>();
        public String status = "";
        public int resolvedStreak;
        public String masteredBy = "";
        public List<String> sources = new ArrayList<>();
        public String courseId = "";
        public String label = "";
        public String patternSummary = "";
        public List<String> priorAngles = new ArrayList<>();
        public List<String> recentQuestions = new ArrayList<>();
        public long lastTriggeredAt;

        void normalize() {
            if (sessionKeys == null) sessionKeys = new ArrayList<>();
            if (cycleSessionKeys == null) cycleSessionKeys = new ArrayList<>();
            if (status == null) status = "";
            if (masteredBy == null) masteredBy = "";
            if (sources == null) sources = new ArrayList<>();
            if (courseId == null) courseId = "";
            if (label == null) label = "";
            if (patternSummary == null) patternSummary = "";
            if (priorAngles == null) priorAngles = new ArrayList<>();
            if (recentQuestions == null) recentQuestions = new ArrayList<>();
        }

        State copy() {
            State copy = new State();
            copy.occurrences = occurrences;
            copy.sessionKeys = new ArrayList<>(sessionKeys);
            copy.cycleSessionKeys = new ArrayList<>(cycleSessionKeys);
            copy.status = status;
            copy.resolvedStreak = resolvedStreak;
            copy.masteredBy = masteredBy;
            copy.sources = new ArrayList<>(sources);
            copy.courseId = courseId;
            copy.label = label;
            copy.patternSummary = patternSummary;
            copy.priorAngles = new ArrayList<>(priorAngles);
            copy.recentQuestions = new ArrayList<>(recentQuestions);
            copy.lastTriggeredAt = lastTriggeredAt;
            return copy;
        }
    }

    // ------------------------------------------------------------------ project layer

    public static final class ProjectFile {
        public int version = PROJECT_VERSION;
        public List<Anchor> anchors = new ArrayList<>();

        void normalize() {
            if (anchors == null) anchors = new ArrayList<>();
            anchors.removeIf(anchor -> anchor == null || anchor.memoryId == null || anchor.memoryId.isBlank());
            for (Anchor anchor : anchors) anchor.normalize();
        }
    }

    /** Where in this project an entry showed up. Only ever read for the project it belongs to. */
    public static final class Anchor {
        public String memoryId = "";
        public String signalId = "";
        public String source = "";
        public String courseId = "";
        public String lessonId = "";
        /** Path relative to the project, for 「跳转方法」. */
        public String filePath = "";
        public String targetName = "";
        public String targetIdentity = "";
        public String issueSummary = "";
        /** {@code PrivacyFilter.mask()}ed code, at most 300 characters. */
        public String snippet = "";
        public long at;

        void normalize() {
            if (signalId == null) signalId = "";
            if (source == null) source = "";
            if (courseId == null) courseId = "";
            if (lessonId == null) lessonId = "";
            if (filePath == null) filePath = "";
            if (targetName == null) targetName = "";
            if (targetIdentity == null) targetIdentity = "";
            if (issueSummary == null) issueSummary = "";
            if (snippet == null) snippet = "";
        }
    }
}
