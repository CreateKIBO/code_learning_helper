package com.codementor.learning.memory;

import com.codementor.course.CourseQuestionMemory;
import com.codementor.course.CourseTutor;
import com.codementor.learning.memory.LearnerMemoryCore.EntryView;
import com.codementor.learning.memory.LearnerMemoryModels.Kind;
import com.codementor.learning.memory.LearnerMemoryModels.Source;
import com.codementor.learning.memory.LearnerMemorySelector.Injection;
import com.codementor.review.ReviewContext;
import com.codementor.review.Suggestion;
import com.codementor.review.VerificationStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns code-mentor events into learner-memory signals and picks the memory for a code-mentor request. Pure, so
 * the rules are unit tested without the IDE: what may reach the shared layer is decided here and in the store.
 */
public final class LearnerMemoryBridge {
    private LearnerMemoryBridge() {}

    /** {@code review:<reviewId>:<suggestionId>}: the base a false-positive mark covers. */
    public static String reviewSignalId(String reviewId, String suggestionId) {
        return "review:" + reviewId + ":" + suggestionId;
    }

    /** Memory for one manual code-mentor request; matched locally against the code and the learner's goal. */
    public static Injection selectForReview(List<EntryView> snapshot, ReviewContext context, String goal, String courseId) {
        if (context == null) return Injection.EMPTY;
        StringBuilder query = new StringBuilder();
        if (goal != null) query.append(goal).append('\n');
        query.append(String.join(" ", context.getTechnologyTags())).append('\n')
                .append(String.join(" ", context.getJavaWebContext().getConcerns())).append('\n')
                .append(String.join("\n", context.getDiagnostics())).append('\n')
                .append(context.getCode());
        return LearnerMemorySelector.select(snapshot, query.toString(), courseId, null, LearnerMemorySelector.MAX_CHARS);
    }

    /** Suggestions the mentor is sure enough about (HIGH or MEDIUM certainty) count as the learner's problems. */
    public static List<LearnerSignal> reviewSignals(ReviewContext context, List<Suggestion> suggestions, String reviewId,
                                                    String courseId) {
        List<LearnerSignal> signals = new ArrayList<>();
        if (context == null || suggestions == null || reviewId == null || reviewId.isBlank()) return signals;
        for (Suggestion suggestion : suggestions) {
            LearnerSignal signal = reviewSignal(context, suggestion, reviewId, courseId);
            if (signal != null) signals.add(signal);
        }
        return signals;
    }

    public static LearnerSignal reviewSignal(ReviewContext context, Suggestion suggestion, String reviewId, String courseId) {
        if (suggestion == null || suggestion.getCertainty() == Suggestion.Certainty.LOW) return null;
        if (suggestion.getKnowledgePoint() == null || suggestion.getKnowledgePoint().isBlank()) return null;
        List<String> forbidden = forbidden(context, suggestion);
        LearnerSignal.AnchorDraft anchor = new LearnerSignal.AnchorDraft(courseId, "", context.getFilePath(),
                context.getTargetName(), context.getTargetIdentity(), suggestion.getTitle(), suggestion.getEvidence());
        return LearnerSignal.negative(reviewSignalId(reviewId, suggestion.getId()), Source.REVIEW,
                "review:" + reviewId, suggestion.getKnowledgePoint(), suggestion.getTitle(), suggestion.getHint(), "",
                courseId, forbidden, anchor);
    }

    /**
     * RESOLVED moves towards mastery, UNRESOLVED towards practice; other outcomes say nothing. It extends the
     * suggestion's signal ID, so a false-positive mark on the suggestion takes it back too.
     */
    public static LearnerSignal verificationSignal(ReviewContext context, Suggestion suggestion, String reviewId,
                                                   VerificationStatus status, String requestId, String courseId) {
        if (suggestion == null || reviewId == null || reviewId.isBlank()) return null;
        if (suggestion.getKnowledgePoint() == null || suggestion.getKnowledgePoint().isBlank()) return null;
        String id = reviewSignalId(reviewId, suggestion.getId()) + ":verify:" + requestId;
        if (status == VerificationStatus.RESOLVED) {
            return LearnerSignal.positive(id, Source.REVIEW, "review:" + reviewId, suggestion.getKnowledgePoint(), courseId);
        }
        if (status != VerificationStatus.UNRESOLVED) return null;
        List<String> forbidden = forbidden(context, suggestion);
        return LearnerSignal.negative(id, Source.REVIEW, "review:" + reviewId, suggestion.getKnowledgePoint(),
                suggestion.getTitle(), "", "", courseId, forbidden, null).withUnresolved();
    }

    /** A follow-up question is remembered with its entry; it does not change the entry's state. */
    public static LearnerSignal followUpSignal(ReviewContext context, Suggestion suggestion, String reviewId,
                                               String question, String requestId) {
        if (suggestion == null || reviewId == null || reviewId.isBlank()) return null;
        if (suggestion.getKnowledgePoint() == null || suggestion.getKnowledgePoint().isBlank()) return null;
        String id = reviewSignalId(reviewId, suggestion.getId()) + ":ask:" + requestId;
        return new LearnerSignal(id, Source.REVIEW, Kind.NOTE, "review:" + reviewId, suggestion.getKnowledgePoint(),
                "", "", question, "", false, false, forbidden(context, suggestion), null);
    }

    private static List<String> forbidden(ReviewContext context, Suggestion suggestion) {
        String code = (context == null ? "" : context.getCode()) + "\n" + suggestion.getEvidence() + "\n"
                + (suggestion.getExample() == null ? "" : suggestion.getExample());
        return context == null ? LearnerMemorySanitizer.forbiddenNames(code)
                : LearnerMemorySanitizer.forbiddenNames(code, context.getTargetName(), fileName(context.getFilePath()));
    }

    static String fileName(String path) {
        if (path == null) return "";
        String normalized = path.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    // ------------------------------------------------------------------ course tutor

    /**
     * Memory for one course question or assessment. Entries whose recent question is already in
     * {@code course_memory} are left out, and both together stay within the learner-memory budget.
     */
    public static Injection selectForCourse(List<EntryView> snapshot, String query, String courseId,
                                            List<CourseTutor.MemoryHint> hints) {
        List<CourseTutor.MemoryHint> known = hints == null ? List.of() : hints;
        int budget = LearnerMemorySelector.MAX_CHARS - CourseTutor.courseMemoryChars(known);
        return LearnerMemorySelector.select(snapshot, query, courseId,
                question -> known.stream().anyMatch(hint -> CourseQuestionMemory.sameQuestion(hint.question(), question)),
                budget);
    }

    /** The session a course signal belongs to: one lesson of one course on one day. */
    public static String courseSession(String courseId, String lessonId, java.time.LocalDate day) {
        return "course:" + courseId + ":" + lessonId + ":" + day;
    }

    /**
     * A course question. Asked for the second time or more (by the course question memory's own count) it is a
     * negative signal; otherwise it only adds the question and angle to an entry that already exists.
     */
    public static LearnerSignal questionSignal(String signalId, String sessionKey, String courseId, String lessonId,
                                               String question, CourseTutor.Reply reply, int timesAsked,
                                               ReviewContext context) {
        if (reply == null || reply.knowledgePoint() == null || reply.knowledgePoint().isBlank()) return null;
        String code = context == null ? "" : context.getCode();
        List<String> forbidden = context == null ? LearnerMemorySanitizer.forbiddenNames(code)
                : LearnerMemorySanitizer.forbiddenNames(code, context.getTargetName(), fileName(context.getFilePath()));
        boolean repeated = timesAsked >= CourseQuestionMemory.PRACTICE_THRESHOLD;
        LearnerSignal.AnchorDraft anchor = context == null ? null : new LearnerSignal.AnchorDraft(courseId, lessonId,
                context.getFilePath(), context.getTargetName(), context.getTargetIdentity(), question, code);
        LearnerSignal signal = new LearnerSignal(signalId, Source.QUESTION, repeated ? Kind.NEGATIVE : Kind.NOTE,
                sessionKey, reply.knowledgePoint(), "", reply.angle(), question, courseId, repeated, false, forbidden,
                repeated ? anchor : null);
        return signal;
    }

    /** Assessment goals: revise with its code found is negative, shown with its code found is positive. */
    public static List<LearnerSignal> assessmentSignals(String signalPrefix, String sessionKey, String courseId,
                                                        String lessonId, CourseTutor.Reply reply, ReviewContext context) {
        List<LearnerSignal> signals = new ArrayList<>();
        if (reply == null || reply.goals() == null) return signals;
        String code = context == null ? "" : context.getCode();
        int index = 0;
        for (CourseTutor.Goal goal : reply.goals()) {
            String id = signalPrefix + ":" + index++;
            if (!goal.grounded()) continue;
            if ("revise".equals(goal.status())) {
                List<String> forbidden = context == null
                        ? LearnerMemorySanitizer.forbiddenNames(code + "\n" + goal.codeQuote())
                        : LearnerMemorySanitizer.forbiddenNames(code + "\n" + goal.codeQuote(), context.getTargetName(),
                        fileName(context.getFilePath()));
                LearnerSignal.AnchorDraft anchor = context == null ? null : new LearnerSignal.AnchorDraft(courseId,
                        lessonId, context.getFilePath(), context.getTargetName(), context.getTargetIdentity(),
                        goal.name(), goal.codeQuote());
                signals.add(LearnerSignal.negative(id, Source.ASSESSMENT, sessionKey, goal.name(), goal.explanation(),
                        "", "", courseId, forbidden, anchor));
            } else if ("shown".equals(goal.status())) {
                signals.add(LearnerSignal.positive(id, Source.ASSESSMENT, sessionKey, goal.name(), courseId));
            }
        }
        return signals;
    }
}
