package com.codementor.history;

import com.codementor.review.FeedbackType;
import com.codementor.review.ReviewContext;
import com.codementor.review.Suggestion;
import com.codementor.review.VerificationResult;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/** 应用级学习记录入口；用单线程保持追加事件顺序。 */
@Service(Service.Level.APP)
public final class LearningHistoryService implements Disposable {

    private static final Logger LOG = Logger.getInstance(LearningHistoryService.class);

    /**
     * 提醒是统计性提示数据；没有新事件时，45 秒内复用上一次全量聚合结果，
     * 避免每次评审成功都重新读取并反序列化整份历史（最大约 2×4MB）。
     */
    private static final long REMINDER_CACHE_TTL_NANOS = TimeUnit.SECONDS.toNanos(45);

    private final ExecutorService executor;
    private final LearningEventStore store;
    // Cache access shares the store's single-threaded queue, including cache hits.
    private List<KnowledgeReminder> cachedReminders;
    private int cachedRemindersMinOccurrences = -1;
    private int cachedRemindersLimit = -1;
    private long cachedRemindersAtNanos;
    private LearningSummary cachedSummary;
    private long cachedSummaryAtNanos;

    public LearningHistoryService() {
        this(
                new LearningEventStore(Path.of(
                        PathManager.getSystemPath(), "codementor", "learning-events.jsonl")),
                AppExecutorUtil.createBoundedApplicationPoolExecutor(
                        "CodeMentor Learning History", 1));
    }

    LearningHistoryService(LearningEventStore store, ExecutorService executor) {
        this.store = Objects.requireNonNull(store, "store");
        this.executor = Objects.requireNonNull(executor, "executor");
    }

    public static LearningHistoryService getInstance() {
        return ApplicationManager.getApplication().getService(LearningHistoryService.class);
    }

    public void recordReview(Project project,
                             ReviewContext context,
                             List<Suggestion> suggestions,
                             String reviewId) {
        for (Suggestion suggestion : suggestions) {
            append(new LearningEvent(
                    reviewId,
                    LearningEvent.Type.REVIEWED,
                    project.getName(),
                    context.getFilePath(),
                    context.getTargetName(),
                    suggestion.getId(),
                    suggestion.getKnowledgePoint(),
                    suggestion.getTitle(),
                    "",
                    suggestion.getCertainty().name()));
        }
    }

    public void recordExplanationViewed(Project project,
                                        ReviewContext context,
                                        Suggestion suggestion,
                                        String reviewId) {
        append(eventFor(
                LearningEvent.Type.EXPLANATION_VIEWED,
                project, context, suggestion, reviewId, ""));
    }

    public void recordFeedback(Project project, ReviewContext context,
                               Suggestion suggestion, FeedbackType feedback,
                               String reviewId) {
        append(eventFor(
                LearningEvent.Type.FEEDBACK,
                project, context, suggestion, reviewId, feedback.name()));
    }

    public void recordVerification(Project project, ReviewContext context,
                                   Suggestion suggestion, VerificationResult result,
                                   String reviewId) {
        append(eventFor(
                LearningEvent.Type.VERIFICATION_COMPLETED,
                project, context, suggestion, reviewId, result.getStatus().name()));
    }

    public CompletableFuture<Path> exportMarkdown(Path target) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                store.exportMarkdown(target);
                return target;
            } catch (IOException e) {
                throw new IllegalStateException("导出学习记录失败：" + e.getMessage(), e);
            }
        }, executor);
    }

    public CompletableFuture<List<KnowledgeReminder>> findReminders(
            int minimumOccurrences, int limit) {
        return CompletableFuture.supplyAsync(() -> {
            if (cachedReminders != null
                    && cachedRemindersMinOccurrences == minimumOccurrences
                    && cachedRemindersLimit == limit
                    && System.nanoTime() - cachedRemindersAtNanos < REMINDER_CACHE_TTL_NANOS) {
                return cachedReminders;
            }
            try {
                List<KnowledgeReminder> reminders =
                        store.findRepeatedKnowledgePoints(minimumOccurrences, limit);
                cachedReminders = reminders;
                cachedRemindersMinOccurrences = minimumOccurrences;
                cachedRemindersLimit = limit;
                cachedRemindersAtNanos = System.nanoTime();
                return reminders;
            } catch (IOException e) {
                LOG.warn("读取复习提醒失败", e);
                return List.of();
            }
        }, executor);
    }

    public CompletableFuture<LearningSummary> loadSummary() {
        return CompletableFuture.supplyAsync(() -> {
            if (cachedSummary != null
                    && System.nanoTime() - cachedSummaryAtNanos < REMINDER_CACHE_TTL_NANOS) {
                return cachedSummary;
            }
            try {
                LearningSummary summary = store.summarize();
                cachedSummary = summary;
                cachedSummaryAtNanos = System.nanoTime();
                return summary;
            } catch (IOException e) {
                throw new IllegalStateException("读取学习统计失败：" + e.getMessage(), e);
            }
        }, executor);
    }

    /** 按单线程队列顺序清除当前历史和轮转文件。 */
    public CompletableFuture<Void> clearHistory() {
        return CompletableFuture.runAsync(() -> {
            try {
                store.clear();
                // 历史已清空，缓存的提醒与摘要必须立即失效，不能等 TTL 自然过期。
                cachedReminders = null;
                cachedSummary = null;
            } catch (IOException e) {
                throw new IllegalStateException("清除学习记录失败：" + e.getMessage(), e);
            }
        }, executor);
    }

    private LearningEvent eventFor(LearningEvent.Type type,
                                   Project project,
                                   ReviewContext context,
                                   Suggestion suggestion,
                                   String reviewId,
                                   String outcome) {
        return new LearningEvent(
                reviewId,
                type,
                project.getName(),
                context.getFilePath(),
                context.getTargetName(),
                suggestion.getId(),
                suggestion.getKnowledgePoint(),
                suggestion.getTitle(),
                "",
                outcome);
    }

    private void append(LearningEvent event) {
        executor.execute(() -> {
            cachedReminders = null;
            cachedSummary = null;
            try {
                store.append(event);
            } catch (IOException e) {
                LOG.warn("学习记录写入失败", e);
            }
        });
    }

    @Override
    public void dispose() {
        // 优雅关闭：让排队中的学习事件写完，而不是中断丢弃（P0-B）。
        // 学习事件写盘很快（单条 JSONL），给 2 秒足够。
        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                LOG.warn("学习记录队列在 2 秒内未排空，剩余事件可能丢失");
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }
}
