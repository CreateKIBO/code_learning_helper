package com.codementor.review;

import com.codementor.learning.memory.LearnerMemoryBridge;
import com.codementor.learning.memory.LearnerMemoryService;
import com.codementor.learning.memory.LearnerSignal;
import com.codementor.CodeMentorService;
import com.codementor.model.ModelRequestConfig;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Manages per-suggestion follow-ups and prevents replies from crossing review generations. */
@Service(Service.Level.PROJECT)
public final class FollowUpCoordinator implements Disposable {

    /** 追问输入上限；提示文案与此处共用同一常量。 */
    public static final int MAX_QUESTION_CHARS = 2_000;

    private final Project project;
    private final Map<String, PendingFollowUp> pending = new HashMap<>();

    public FollowUpCoordinator(Project project) {
        this.project = project;
    }

    public static FollowUpCoordinator getInstance(Project project) {
        return project.getService(FollowUpCoordinator.class);
    }

    public void ask(Suggestion suggestion, String question) {
        String normalizedQuestion = question == null ? "" : question.trim();
        if (normalizedQuestion.isEmpty()) return;

        ReviewSession session = ReviewSession.getInstance(project);
        ReviewContext context = session.getContext();
        if (context == null) return;
        if (normalizedQuestion.length() > MAX_QUESTION_CHARS) {
            failImmediately(
                    session, suggestion, normalizedQuestion,
                    "追问最多 " + MAX_QUESTION_CHARS + " 个字符，请缩短后重试。");
            return;
        }

        final ModelRequestConfig config = ModelTaskGuards.captureConfig(
                message -> failImmediately(session, suggestion, normalizedQuestion, message));
        if (config == null) return;
        if (!ModelTaskGuards.guardOutbound(
                project,
                config,
                context,
                reason -> failImmediately(
                        session, suggestion, normalizedQuestion, reason))) {
            return;
        }

        PendingFollowUp previous = pending.remove(suggestion.getId());
        if (previous != null) previous.cancel();

        String requestId = UUID.randomUUID().toString();
        PendingFollowUp followUp = new PendingFollowUp(
                context, session.getLearningReviewId());
        pending.put(suggestion.getId(), followUp);
        session.startFollowUp(suggestion.getId(), requestId, normalizedQuestion);

        CancellableRequest handle = CodeMentorService.getInstance()
                .getReviewService()
                .followUp(
                        config,
                        new FollowUpRequest(context, suggestion, normalizedQuestion),
                        requestId,
                        new ReviewService.FollowUpCallback() {
                            @Override
                            public void onSuccess(String answer) {
                                ApplicationManager.getApplication().invokeLater(() -> {
                                    if (!finish(suggestion.getId(), followUp)) return;
                                    session.completeFollowUp(
                                            suggestion.getId(), requestId, answer);
                                    recordFollowUp(followUp, suggestion, normalizedQuestion, requestId);
                                });
                            }

                            @Override
                            public void onFailure(String errorMessage) {
                                ApplicationManager.getApplication().invokeLater(() -> {
                                    if (!finish(suggestion.getId(), followUp)) return;
                                    session.failFollowUp(
                                            suggestion.getId(), requestId, errorMessage);
                                });
                            }
                        });
        followUp.setRequest(handle);
    }

    /** 追问只作为该知识点的「以前的提问」记下，不改变掌握状态。 */
    private void recordFollowUp(PendingFollowUp followUp, Suggestion suggestion, String question, String requestId) {
        if (followUp.context.getReviewMode() != ReviewMode.REVIEW) return;
        if (ReviewSession.getInstance(project).getFeedback(suggestion.getId()) == FeedbackType.FALSE_POSITIVE) return;
        LearnerSignal signal = LearnerMemoryBridge.followUpSignal(
                followUp.context, suggestion, followUp.learningReviewId, question, requestId);
        if (signal != null) {
            LearnerMemoryService.getInstance().core().record(signal, LearnerMemoryService.projectKey(project));
        }
    }

    private static void failImmediately(
            ReviewSession session, Suggestion suggestion, String question, String message) {
        String requestId = UUID.randomUUID().toString();
        session.startFollowUp(suggestion.getId(), requestId, question);
        session.failFollowUp(suggestion.getId(), requestId, message);
    }

    private boolean finish(String suggestionId, PendingFollowUp expected) {
        if (!pending.remove(suggestionId, expected)) return false;
        if (expected.isSameReview()) return true;
        expected.cancel();
        return false;
    }

    public void cancel(String suggestionId) {
        PendingFollowUp followUp = pending.remove(suggestionId);
        if (followUp == null) return;
        followUp.cancel();
        if (!project.isDisposed() && followUp.isSameReview()) {
            ReviewSession.getInstance(project).cancelFollowUp(suggestionId);
        }
    }

    public void cancelAll() {
        for (PendingFollowUp followUp : pending.values()) followUp.cancel();
        pending.clear();
    }

    @Override
    public void dispose() {
        cancelAll();
    }

    private final class PendingFollowUp {
        private final ReviewContext context;
        private final String learningReviewId;
        private CancellableRequest request;
        private boolean cancelled;

        private PendingFollowUp(
                ReviewContext context, String learningReviewId) {
            this.context = context;
            this.learningReviewId = learningReviewId;
        }

        private boolean isSameReview() {
            ReviewSession session = ReviewSession.getInstance(project);
            return session.getContext() == context
                    && learningReviewId.equals(session.getLearningReviewId());
        }

        private void setRequest(CancellableRequest request) {
            this.request = request;
            if (cancelled) request.cancel();
        }

        private void cancel() {
            if (cancelled) return;
            cancelled = true;
            if (request != null) request.cancel();
        }
    }
}
