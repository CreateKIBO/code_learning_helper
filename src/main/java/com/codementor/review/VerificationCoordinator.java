package com.codementor.review;

import com.codementor.CodeMentorService;
import com.codementor.context.ContextTarget;
import com.codementor.context.MentorContextExtractor;
import com.codementor.course.ProjectCourseState;
import com.codementor.history.LearningHistoryService;
import com.codementor.learning.memory.LearnerMemoryBridge;
import com.codementor.learning.memory.LearnerMemoryService;
import com.codementor.learning.memory.LearnerSignal;
import com.codementor.model.ModelRequestConfig;
import com.codementor.model.PrivacyFilter;
import com.codementor.privacy.OutboundRequestGuard;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** Re-reads the original target and verifies one suggestion without mixing review generations. */
@Service(Service.Level.PROJECT)
public final class VerificationCoordinator implements Disposable {

    private static final Logger LOG = Logger.getInstance(VerificationCoordinator.class);

    private final Project project;
    private final Map<String, PendingVerification> pending = new HashMap<>();

    public VerificationCoordinator(Project project) {
        this.project = project;
    }

    public static VerificationCoordinator getInstance(Project project) {
        return project.getService(VerificationCoordinator.class);
    }

    /** Called from the EDT by a suggestion card. */
    public void verify(Suggestion suggestion) {
        ReviewSession session = ReviewSession.getInstance(project);
        ReviewContext originalContext = session.getContext();
        if (originalContext == null) return;
        if (originalContext.getMethodStart() < 0) {
            failImmediately(
                    session,
                    suggestion,
                    "选中代码暂不支持修改验证；请把光标放在完整方法内重新评审。");
            return;
        }

        final ModelRequestConfig config = ModelTaskGuards.captureConfig(
                message -> failImmediately(session, suggestion, message));
        if (config == null) return;
        if (!ModelTaskGuards.guardOutbound(
                project,
                config,
                originalContext,
                reason -> failImmediately(session, suggestion, reason))) {
            return;
        }

        Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor == null || editor.isDisposed()) {
            failImmediately(session, suggestion, "请先打开原来评审的源文件。");
            return;
        }
        PsiFile psiFile = PsiDocumentManager.getInstance(project)
                .getPsiFile(editor.getDocument());
        if (psiFile == null) {
            failImmediately(session, suggestion, "当前编辑器不是可分析的源文件。");
            return;
        }

        cancelPending(suggestion.getId(), "已开始新的修改验证。");
        String requestId = UUID.randomUUID().toString();
        String learningReviewId = session.getLearningReviewId();
        session.startVerification(suggestion.getId(), requestId);

        ContextTarget target = ReviewCoordinator.getInstance(project)
                .captureVerificationTarget(editor, originalContext);
        if (target == null) {
            failImmediately(
                    session,
                    suggestion,
                    "无法安全定位原来评审的方法；它可能已被删除，请重新评审。");
            return;
        }
        long initialStamp = target.document().getModificationStamp();
        PendingVerification verification = new PendingVerification(
                target.document(),
                session,
                suggestion.getId(),
                requestId,
                originalContext,
                learningReviewId);
        pending.put(suggestion.getId(), verification);

        AtomicBoolean extractionFailed = new AtomicBoolean(false);
        Future<?> collection = ReadAction.<ReviewContext>nonBlocking(
                        () -> {
                            try {
                                return MentorContextExtractor.extract(project, target, psiFile);
                            } catch (ProcessCanceledException e) {
                                throw e;
                            } catch (RuntimeException | Error e) {
                                // finishOnUiThread 只在成功时回调；异常必须就地转成失败分支，
                                // 否则会话停在 VERIFYING、验证按钮被禁用且无法恢复。
                                if (extractionFailed.compareAndSet(false, true)) {
                                    LOG.error("修改验证上下文采集失败", e);
                                    ApplicationManager.getApplication().invokeLater(() ->
                                            verification.cancel("读取代码上下文失败，请重试。"));
                                }
                                return null;
                            }
                        })
                .withDocumentsCommitted(project)
                .coalesceBy(this, suggestion.getId())
                .expireWith(project)
                .finishOnUiThread(
                        ModalityState.defaultModalityState(),
                        currentContext -> onContextCollected(
                                verification,
                                currentContext,
                                suggestion,
                                config,
                                initialStamp,
                                extractionFailed.get()))
                .submit(AppExecutorUtil.getAppExecutorService());
        verification.setCollection(collection);
    }

    private void onContextCollected(
            PendingVerification verification,
            ReviewContext currentContext,
            Suggestion suggestion,
            ModelRequestConfig config,
            long initialStamp,
            boolean extractionFailed) {
        if (!isPending(verification) || !verification.isSameReview()) return;
        verification.clearCollection();
        if (extractionFailed) {
            // 采集异常的恢复由 verify 里的失败分支负责，统一给出可重试提示。
            verification.cancel("读取代码上下文失败，请重试。");
            return;
        }
        if (verification.document.getModificationStamp() != initialStamp) {
            verification.cancel("采集期间代码再次变化，请停止输入后重试。");
            return;
        }
        ReviewContext originalContext = verification.originalContext;
        if (!ReviewCoordinator.getInstance(project).matchesVerificationTarget(
                originalContext, currentContext)) {
            verification.cancel("请把光标放回原来评审的方法，再点击验证。");
            return;
        }
        if (!hasVerificationInputChanged(originalContext, currentContext)) {
            verification.cancel("代码尚未变化，请先根据提示完成修改。");
            return;
        }
        OutboundRequestGuard.Decision outbound =
                OutboundRequestGuard.getInstance(project).evaluate(config, currentContext);
        if (!outbound.allowed()) {
            verification.cancel(outbound.reason());
            return;
        }

        verification.attach();
        VerificationRequest request =
                new VerificationRequest(originalContext, currentContext, suggestion);
        CancellableRequest handle = CodeMentorService.getInstance().getReviewService().verify(
                config,
                request,
                verification.requestId,
                new ReviewService.VerificationCallback() {
                    @Override
                    public void onSuccess(VerificationResult result) {
                        ApplicationManager.getApplication().invokeLater(() -> {
                            if (!finishPending(verification) || !verification.isSameReview()) {
                                return;
                            }
                            if (verification.session.completeVerification(
                                    suggestion.getId(), verification.requestId, result)) {
                                LearningHistoryService.getInstance().recordVerification(
                                        project,
                                        originalContext,
                                        suggestion,
                                        result,
                                        verification.learningReviewId);
                                recordLearnerSignal(originalContext, suggestion, result,
                                        verification.learningReviewId, verification.requestId);
                            }
                        });
                    }

                    @Override
                    public void onFailure(String errorMessage) {
                        ApplicationManager.getApplication().invokeLater(() -> {
                            if (!finishPending(verification) || !verification.isSameReview()) {
                                return;
                            }
                            verification.session.failVerification(
                                    suggestion.getId(), verification.requestId, errorMessage);
                        });
                    }
                });
        verification.setRequest(handle);
    }

    static boolean isSameTarget(
            ReviewContext originalContext, ReviewContext currentContext) {
        return originalContext != null
                && currentContext != null
                && originalContext.getMethodStart() >= 0
                && currentContext.getMethodStart() >= 0
                && originalContext.getFilePath().equals(currentContext.getFilePath())
                && !originalContext.getTargetIdentity().isBlank()
                && originalContext.getTargetIdentity().equals(
                        currentContext.getTargetIdentity());
    }

    static boolean hasVerificationInputChanged(
            ReviewContext originalContext, ReviewContext currentContext) {
        if (originalContext == null || currentContext == null) return false;
        boolean sourceCode = !originalContext.isJava() || !currentContext.isJava();
        String original = sourceCode
                ? PrivacyFilter.maskSourceCode(originalContext.getModelContext())
                : PrivacyFilter.mask(originalContext.getModelContext());
        String current = sourceCode
                ? PrivacyFilter.maskSourceCode(currentContext.getModelContext())
                : PrivacyFilter.mask(currentContext.getModelContext());
        return !original.equals(current);
    }

    private static void failImmediately(
            ReviewSession session, Suggestion suggestion, String message) {
        String requestId = UUID.randomUUID().toString();
        session.startVerification(suggestion.getId(), requestId);
        session.failVerification(suggestion.getId(), requestId, message);
    }

    private boolean isPending(PendingVerification verification) {
        return pending.get(verification.suggestionId) == verification;
    }

    private void cancelPending(String suggestionId, String message) {
        PendingVerification existing = pending.remove(suggestionId);
        if (existing != null) existing.cancel(message);
    }

    private boolean finishPending(PendingVerification expected) {
        if (!pending.remove(expected.suggestionId, expected)) return false;
        expected.close();
        return true;
    }

    public void cancelAll(String message) {
        for (PendingVerification verification : new ArrayList<>(pending.values())) {
            verification.cancel(message);
        }
        pending.clear();
    }

    @Override
    public void dispose() {
        cancelAll("项目已关闭。");
    }

    private final class PendingVerification implements DocumentListener {
        private final Document document;
        private final ReviewSession session;
        private final String suggestionId;
        private final String requestId;
        private final ReviewContext originalContext;
        private final String learningReviewId;

        private Future<?> collection;
        private CancellableRequest request;
        private boolean attached;
        private boolean closed;

        private PendingVerification(
                Document document,
                ReviewSession session,
                String suggestionId,
                String requestId,
                ReviewContext originalContext,
                String learningReviewId) {
            this.document = document;
            this.session = session;
            this.suggestionId = suggestionId;
            this.requestId = requestId;
            this.originalContext = originalContext;
            this.learningReviewId = learningReviewId;
        }

        private boolean isSameReview() {
            return session.getContext() == originalContext
                    && learningReviewId.equals(session.getLearningReviewId());
        }

        private void setCollection(Future<?> future) {
            collection = future;
            if (closed) future.cancel(true);
        }

        private void clearCollection() {
            collection = null;
        }

        private void attach() {
            document.addDocumentListener(this);
            attached = true;
        }

        private void setRequest(CancellableRequest request) {
            this.request = request;
            if (closed) request.cancel();
        }

        @Override
        public void beforeDocumentChange(@NotNull DocumentEvent event) {
            cancel("验证期间当前文件再次变化，请停止输入后重试。", true);
        }

        private void cancel(String message) {
            cancel(message, false);
        }

        private void cancel(String message, boolean deferUi) {
            if (closed) return;
            pending.remove(suggestionId, this);
            close();
            if (deferUi) {
                // 延迟到文档 WriteAction 之后更新会话与 Swing，避免在击键中同步重绘侧栏。
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (!project.isDisposed() && isSameReview()) {
                        session.failVerification(suggestionId, requestId, message);
                    }
                }, ModalityState.any());
            } else {
                session.failVerification(suggestionId, requestId, message);
            }
        }

        private void close() {
            if (closed) return;
            closed = true;
            if (collection != null) {
                collection.cancel(true);
                collection = null;
            }
            if (request != null) {
                request.cancel();
                request = null;
            }
            if (attached) {
                document.removeDocumentListener(this);
                attached = false;
            }
        }
    }

    /** RESOLVED 记为掌握信号、UNRESOLVED 记为仍需练习；验证请求本身不附带学习记忆。 */
    private void recordLearnerSignal(ReviewContext originalContext, Suggestion suggestion,
                                     VerificationResult result, String learningReviewId, String requestId) {
        if (verificationSession().getFeedback(suggestion.getId()) == FeedbackType.FALSE_POSITIVE) return;
        LearnerSignal signal = LearnerMemoryBridge.verificationSignal(originalContext, suggestion, learningReviewId,
                result.getStatus(), requestId, ProjectCourseState.getInstance(project).activeCourseId());
        if (signal != null) {
            LearnerMemoryService.getInstance().core().record(signal, LearnerMemoryService.projectKey(project));
        }
    }

    private ReviewSession verificationSession() {
        return ReviewSession.getInstance(project);
    }
}
