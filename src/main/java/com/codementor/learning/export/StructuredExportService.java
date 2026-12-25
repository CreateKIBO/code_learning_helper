package com.codementor.learning.export;

import com.codementor.course.SharedCourseLibrary;
import com.codementor.history.LearningHistoryService;
import com.codementor.history.LearningSummary;
import com.codementor.learning.memory.LearnerMemoryService;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * IDE entry for structured export. Collection and disk writes run on a background executor, never the EDT.
 * The existing review-checklist export is left unchanged.
 */
public final class StructuredExportService {
    private StructuredExportService() {}

    public static CompletableFuture<List<Path>> export(Project project, Path target, StructuredExportOptions options) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                LearningSummary summary;
                try {
                    summary = LearningHistoryService.getInstance().loadSummary().get(30, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    summary = null;
                }
                String projectKey = project == null ? "" : LearnerMemoryService.projectKey(project);
                StructuredExportSnapshot snapshot = StructuredExportCollector.collect(
                        SharedCourseLibrary.getInstance(),
                        LearnerMemoryService.getInstance().core(),
                        summary,
                        projectKey,
                        options,
                        Instant.now());
                return StructuredMemoryExport.write(target, options.format(), snapshot);
            } catch (Exception error) {
                throw new IllegalStateException("导出学习资料失败：" + error.getMessage(), error);
            }
        }, AppExecutorUtil.getAppExecutorService());
    }
}
