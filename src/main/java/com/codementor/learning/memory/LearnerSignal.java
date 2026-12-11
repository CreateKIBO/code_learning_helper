package com.codementor.learning.memory;

import com.codementor.learning.memory.LearnerMemoryModels.Kind;
import com.codementor.learning.memory.LearnerMemoryModels.Source;

import java.util.List;

/**
 * One learning signal, as raw as the caller has it. The store sanitizes every text before anything reaches the
 * shared layer; {@code forbidden} lists names from the learner's code (identifiers, method, file) that must
 * never appear there.
 *
 * @param signalId  stable ID, e.g. {@code review:<reviewId>:<suggestionId>}; a verification of the same
 *                  suggestion extends it with {@code :verify:<requestId>} so a false positive covers both
 * @param sessionKey the review or lesson session; repeats within one session count once
 * @param anchor     where in the requesting project it happened, or {@code null}; goes to that project's file only
 */
public record LearnerSignal(String signalId, Source source, Kind kind, String sessionKey, String knowledgePoint,
                            String pattern, String angle, String question, String courseId,
                            boolean repeatedQuestion, boolean unresolved, List<String> forbidden,
                            AnchorDraft anchor) {

    public LearnerSignal {
        forbidden = forbidden == null ? List.of() : List.copyOf(forbidden);
    }

    /** Project-layer details of a signal; the snippet is masked and cut by the store. */
    public record AnchorDraft(String courseId, String lessonId, String filePath, String targetName,
                              String targetIdentity, String issueSummary, String snippet) {}

    public static LearnerSignal negative(String signalId, Source source, String sessionKey, String knowledgePoint,
                                         String pattern, String angle, String question, String courseId,
                                         List<String> forbidden, AnchorDraft anchor) {
        return new LearnerSignal(signalId, source, Kind.NEGATIVE, sessionKey, knowledgePoint, pattern, angle, question,
                courseId, false, false, forbidden, anchor);
    }

    public static LearnerSignal positive(String signalId, Source source, String sessionKey, String knowledgePoint,
                                         String courseId) {
        return new LearnerSignal(signalId, source, Kind.POSITIVE, sessionKey, knowledgePoint, "", "", "", courseId,
                false, false, List.of(), null);
    }

    public LearnerSignal withRepeatedQuestion() {
        return new LearnerSignal(signalId, source, kind, sessionKey, knowledgePoint, pattern, angle, question, courseId,
                true, unresolved, forbidden, anchor);
    }

    public LearnerSignal withUnresolved() {
        return new LearnerSignal(signalId, source, kind, sessionKey, knowledgePoint, pattern, angle, question, courseId,
                repeatedQuestion, true, forbidden, anchor);
    }
}
