package com.codementor.ui;

import com.codementor.CodeMentorService;
import com.codementor.course.CourseHandouts;
import com.codementor.course.CourseHandouts.DocView;
import com.codementor.course.CourseHandouts.StudyMaterial;
import com.codementor.course.handout.HandoutMemory;
import com.codementor.course.handout.HandoutMemory.Point;
import com.codementor.course.handout.HandoutMemory.Request;
import com.codementor.model.ModelRequestConfig;
import com.codementor.privacy.OutboundRequestGuard;
import com.codementor.review.CancellableRequest;
import com.codementor.review.ModelTaskGuards;
import com.codementor.settings.CodeMentorProjectConsent;
import com.codementor.settings.CodeMentorSettings;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Only entered after saving the original. Closing a dialog or cancelling generation never removes a handout. */
final class HandoutOrganizer {
    private final Project project;
    private final CourseHandouts handouts;
    private final Consumer<String> status;
    private final BooleanSupplier expired;
    private Runnable change = () -> {};
    private CompletableFuture<?> work;
    private CancellableRequest pending;
    private volatile Job current;
    private record Job(String course, DocView doc, Consumer<String> done) {}

    HandoutOrganizer(Project project, CourseHandouts handouts, Consumer<String> status, BooleanSupplier expired) {
        this.project = project;
        this.handouts = handouts;
        this.status = status;
        this.expired = expired;
    }

    void onChange(Runnable change) { this.change = change; }
    boolean running() { return pending != null; }

    void open(String course, DocView doc, boolean generate, Consumer<String> done) {
        if (expired.getAsBoolean()) return;
        Job job = new Job(course, doc, done);
        current = job;
        status.accept("正在读取讲义…");
        var read = handouts.studyMaterial(course, doc);
        work = read;
        read.whenComplete((material, error) -> later(job, () -> {
            if (error != null) finish(job, HandoutFlow.message(error));
            else if (!generate && !material.points().isEmpty()) showExisting(job, material);
            else prepare(job, material);
        }));
    }

    private void showExisting(Job job, StudyMaterial material) {
        var dialog = HandoutMemoryDialog.points(project, job.doc().title(), material.sections(), material.points(), true);
        dialog.show();
        if (!live(job)) return;
        if (dialog.isOK()) prepare(job, material);
        else if (dialog.getExitCode() == HandoutMemoryDialog.CLEAR && Messages.showOkCancelDialog(project,
                "仅清除这份讲义的 AI 整理结果，原文和已有问答会保留。", "清除讲义记忆", "清除", "取消",
                Messages.getWarningIcon()) == Messages.OK) save(job, List.of());
        else finish(job, "已查看讲义记忆。");
    }

    private void prepare(Job job, StudyMaterial material) {
        if (!CodeMentorSettings.getInstance().isReviewEnabled()) {
            finish(job, "请先在设置中启用代码导师。讲义原文已保留。");
            return;
        }
        ModelRequestConfig config = ModelTaskGuards.captureConfig(message -> finish(job, message));
        if (config == null) return;
        status.accept("正在准备已脱敏的讲义预览…");
        var prepare = CompletableFuture.supplyAsync(() -> HandoutMemory.prepare(material.sections()),
                AppExecutorUtil.getAppExecutorService());
        work = prepare;
        prepare.whenComplete((request, error) -> later(job, () -> {
            if (error != null) finish(job, "没有可整理的讲义内容。");
            else send(job, material, config, request);
        }));
    }

    private void send(Job job, StudyMaterial material, ModelRequestConfig config, Request request) {
        var consent = CodeMentorProjectConsent.getInstance(project);
        boolean first = !consent.hasConsentFor(config);
        if (!HandoutMemoryDialog.preview(project, job.doc().title(), config, request, first).showAndGet()) {
            finish(job, "已取消整理，没有发送讲义。");
            return;
        }
        if (!live(job)) return;
        if (first) consent.grant(config);
        var guard = OutboundRequestGuard.getInstance(project);
        var decision = guard.evaluate(config, null);
        if (!decision.allowed()) {
            finish(job, decision.reason());
            return;
        }
        status.accept("AI 正在整理讲义，可在讲义资料中取消。");
        try {
            pending = CodeMentorService.getInstance().getCourseModelClient().organizeHandout(
                    config, request, UUID.randomUUID().toString(), () -> live(job) && guard.evaluate(config, null).allowed(),
                    points -> later(job, () -> {
                        pending = null;
                        change.run();
                        if (!guard.evaluate(config, null).allowed()) {
                            finish(job, "模型设置或授权已改变，未保存讲义记忆。");
                            return;
                        }
                        if (HandoutMemoryDialog.points(project, job.doc().title(), material.sections(), points, false).showAndGet()) {
                            save(job, points);
                        } else finish(job, "未保存本次整理结果。");
                    }), message -> later(job, () -> finish(job, message)));
            change.run();
        } catch (RuntimeException unavailable) {
            finish(job, "模型服务暂时不可用。讲义原文已保留。");
        }
    }

    private void save(Job job, List<Point> points) {
        if (!live(job)) return;
        var write = handouts.saveMemory(job.course(), job.doc(), points);
        work = write;
        write.whenComplete((saved, error) -> later(job, () -> finish(job, error != null ? HandoutFlow.message(error)
                : points.isEmpty() ? "已清除讲义记忆。" : "已保存 " + points.size() + " 条讲义记忆。")));
    }

    private boolean live(Job job) { return current == job && !expired.getAsBoolean(); }

    private void later(Job job, Runnable action) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (live(job)) action.run();
        }, ModalityState.any(), ignored -> !live(job));
    }

    private void finish(Job job, String message) {
        if (!live(job)) return;
        current = null;
        work = null;
        pending = null;
        change.run();
        job.done().accept(message);
    }

    void cancel() {
        if (pending == null) return;
        pending.cancel();
        finish(current, "已取消整理，讲义原文和已有记忆不变。");
    }

    void dispose() {
        current = null;
        if (work != null) work.cancel(false);
        if (pending != null) pending.cancel();
        work = null;
        pending = null;
        change = () -> {};
    }
}
