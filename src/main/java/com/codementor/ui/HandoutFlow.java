package com.codementor.ui;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseHandouts;
import com.codementor.course.CourseHandouts.DocView;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.CourseQuestionMemory;
import com.codementor.course.handout.HandoutException;
import com.codementor.course.handout.HandoutImporter;
import com.codementor.course.handout.HandoutLinkException;
import com.codementor.course.handout.HandoutModels.Binding;
import com.codementor.course.handout.HandoutModels.Parsed;
import com.codementor.course.handout.HandoutModels.Section;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Import, refresh, rebind and removal of course handouts. Files are parsed in a cancellable background task,
 * each one previewed before anything is stored; storage runs on the course library's storage thread. One flow
 * at a time.
 */
final class HandoutFlow {
    private final Project project;
    private final CourseLibraryCore library;
    private final Consumer<String> status;
    private final BooleanSupplier disposed;
    final HandoutOrganizer organizer;
    private boolean busy;
    private volatile boolean closed;
    private volatile ProgressIndicator active;
    private CompletableFuture<List<Section>> reading;

    void dispose() {
        closed = true;
        organizer.dispose();
        ProgressIndicator indicator = active;
        if (indicator != null) indicator.cancel();
        if (reading != null) reading.cancel(false);
    }

    private boolean expired() {
        return closed || disposed.getAsBoolean() || project.isDisposed();
    }

    HandoutFlow(Project project, CourseLibraryCore library, Consumer<String> status, BooleanSupplier disposed) {
        this.project = project;
        this.library = library;
        this.status = status;
        this.organizer = new HandoutOrganizer(project, library.handouts(), status, this::expired);
        this.disposed = disposed;
    }

    boolean isBusy() {
        return busy;
    }

    // ------------------------------------------------------------------ import

    /**
     * Chooses files or folders and imports them one by one. With {@code lessonId} the handouts default to that
     * lesson (「导入本集讲义」), otherwise to the whole course.
     */
    void importFiles(CourseView course, @Nullable String lessonId) {
        if (busy) return;
        FileChooserDescriptor descriptor = new FileChooserDescriptor(true, lessonId == null, false, false, false, true)
                .withTitle(lessonId == null ? "选择课程讲义文件或文件夹" : "选择本集讲义")
                .withDescription("支持 .md、.txt、.docx、.pptx、.pdf。旧版 .doc / .ppt 请先另存为 .docx / .pptx。"
                        + "只读取文字，不会把原文件复制到 IDE 配置目录。")
                .withFileFilter(file -> file.isDirectory() || HandoutImporter.isCandidate(Path.of(file.getName())));
        VirtualFile[] chosen = FileChooser.chooseFiles(descriptor, project, null);
        if (chosen.length == 0) return;
        List<Path> paths = new ArrayList<>();
        for (VirtualFile file : chosen) {
            try {
                paths.add(file.toNioPath());
            } catch (UnsupportedOperationException ignored) {
                // Not a local file.
            }
        }
        if (paths.isEmpty()) {
            status.accept("所选条目不是本地文件或文件夹。");
            return;
        }
        Binding initial = lessonId == null ? Binding.course() : Binding.lessons(List.of(lessonId));
        busy = true;
        background("正在查找讲义文件…", indicator -> HandoutImporter.collect(paths, cancelled(indicator)), files -> {
            if (files.isEmpty()) {
                finish("所选位置没有 .md、.txt、.docx、.pptx 或 .pdf 讲义。");
                return;
            }
            new Batch(course, lessonId, initial, files).next();
        }, this::fail);
    }

    /** Previews and stores the files of one import, one at a time; each can be skipped. */
    private final class Batch {
        final CourseView course;
        final @Nullable String lessonId;
        Binding binding;
        final List<Path> files;
        int index;
        int imported;
        final List<String> messages = new ArrayList<>();

        Batch(CourseView course, @Nullable String lessonId, Binding binding, List<Path> files) {
            this.course = course;
            this.lessonId = lessonId;
            this.binding = binding;
            this.files = files;
        }

        void next() {
            if (index >= files.size()) {
                done();
                return;
            }
            Path file = files.get(index++);
            background("正在读取讲义 " + file.getFileName() + "…",
                    indicator -> HandoutImporter.read(file, cancelled(indicator)),
                    this::preview,
                    error -> {
                        messages.add(file.getFileName() + "：" + message(error));
                        next();
                    });
        }

        void preview(Parsed parsed) {
            String position = files.size() > 1 ? "第 " + index + " / " + files.size() + " 份" : null;
            HandoutImportDialog dialog = new HandoutImportDialog(project, parsed, course, lessonId, binding, position,
                    null, files.size() > 1, "确认导入");
            dialog.show();
            int exit = dialog.getExitCode();
            if (exit == HandoutImportDialog.SKIP_EXIT_CODE) {
                next();
                return;
            }
            if (exit != DialogWrapper.OK_EXIT_CODE) {
                done();
                return;
            }
            // Later files of the same batch start with the binding chosen here.
            binding = dialog.binding();
            store(library.handouts().add(course.id(), dialog.result(), binding), view -> {
                imported++;
                if (dialog.organizeAfterSaving()) {
                    organizer.open(course.id(), view, true, result -> {
                        messages.add(view.title() + "：" + result);
                        next();
                    });
                } else next();
            }, error -> {
                messages.add(parsed.title() + "：" + message(error));
                done();
            });
        }

        void done() {
            StringBuilder message = new StringBuilder(imported == 0 ? "没有导入讲义。" : "已导入 " + imported + " 份讲义，跟课导师会按问题引用相关章节。");
            if (!messages.isEmpty()) message.append(" ").append(String.join("；", messages));
            finish(message.toString());
        }
    }

    /** 「粘贴本集讲义」: text or Markdown, previewed like a file. Pasted handouts cannot be refreshed. */
    void paste(CourseView course, @Nullable String lessonId) {
        if (busy) return;
        HandoutPasteDialog input = new HandoutPasteDialog(project);
        if (!input.showAndGet()) return;
        String title = input.title();
        String text = input.text();
        busy = true;
        background("正在整理粘贴的讲义…", indicator -> HandoutImporter.paste(title, text), parsed -> {
            Binding initial = lessonId == null ? Binding.course() : Binding.lessons(List.of(lessonId));
            HandoutImportDialog dialog = new HandoutImportDialog(project, parsed, course, lessonId, initial, null, null,
                    false, "确认导入");
            if (!dialog.showAndGet()) {
                finish("没有导入讲义。");
                return;
            }
            store(library.handouts().add(course.id(), dialog.result(), dialog.binding()),
                    view -> afterSave(course, view, dialog, "已导入"), this::fail);
        }, this::fail);
    }

    void memory(CourseView course, DocView doc) {
        if (busy || expired()) return;
        busy = true;
        organizer.open(course.id(), doc, false, this::finish);
    }

    private void afterSave(CourseView course, DocView view, HandoutImportDialog dialog, String verb) {
        String saved = verb + "讲义《" + view.title() + "》。";
        if (!dialog.organizeAfterSaving()) finish(saved);
        else organizer.open(course.id(), view, true, result -> finish(saved + result));
    }

    void importLink(CourseView course, @Nullable String lessonId) {
        if (busy) return;
        HandoutLinkDialog input = new HandoutLinkDialog(project);
        if (!input.showAndGet()) return;
        URI link = input.link();
        if (link == null) return;
        busy = true;
        background("正在读取公开讲义…", indicator -> HandoutImporter.readPublicLink(link, cancelled(indicator)),
                parsed -> {
                    Binding initial = lessonId == null ? Binding.course() : Binding.lessons(List.of(lessonId));
                    HandoutImportDialog dialog = new HandoutImportDialog(project, parsed, course, lessonId, initial,
                            null, null, false, "确认导入");
                    if (!dialog.showAndGet()) {
                        finish("没有导入讲义。");
                        return;
                    }
                    store(library.handouts().add(course.id(), dialog.result(), dialog.binding()),
                            view -> afterSave(course, view, dialog, "已导入"), this::fail);
                },
                error -> linkFailed(course, lessonId, error, null));
    }

    /**
     * A link could not be read: says why and offers the ways that work without signing in. On a refresh,
     * {@code keptTitle} names the handout whose stored sections stay as they were.
     */
    private void linkFailed(CourseView course, @Nullable String lessonId, Throwable error, @Nullable String keptTitle) {
        busy = false;
        if (reading != null) reading.cancel(false);
        reading = null;
        String reason = message(error);
        String kept = keptTitle == null ? "" : "\n\n《" + keptTitle + "》已导入的内容保持不变。";
        if (!(error instanceof HandoutLinkException link) || !link.suggestsFallback()) {
            finish(reason + (keptTitle == null ? "" : " 已导入的内容保持不变。"));
            return;
        }
        status.accept(reason);
        int choice = Messages.showDialog(project, reason + kept, "无法读取讲义链接",
                new String[]{"改为粘贴文字…", "导入导出的文件…", "关闭"}, 0, Messages.getInformationIcon());
        if (choice == 0) paste(course, lessonId);
        else if (choice == 1) importFiles(course, lessonId);
    }

    // ------------------------------------------------------------------ manage

    void view(CourseView course, DocView doc, BooleanSupplier stillSelected) {
        if (busy) return;
        busy = true;
        status.accept("正在读取讲义…");
        reading = library.handouts().sections(course.id(), doc.docKey());
        store(reading, sections -> {
            if (!stillSelected.getAsBoolean()) {
                finish("已取消查看讲义。");
            } else if (sections.isEmpty()) {
                finish("没有可查看的切片，请刷新或重新导入讲义。");
            } else {
                finish("已读取讲义《" + doc.title() + "》。");
                new HandoutImportDialog.Viewer(project, doc.title(), sections).show();
            }
        }, this::fail);
    }

    /** Reads the original file again, shows what changed and replaces the stored sections on confirmation. */
    void refresh(CourseView course, DocView doc) {
        if (busy) return;
        if (doc.isPasted()) {
            status.accept("粘贴的讲义没有原文件，无法刷新；可以移除后重新粘贴。");
            return;
        }
        if (doc.isLink()) {
            refreshLink(course, doc);
            return;
        }
        busy = true;
        reading = library.handouts().sections(course.id(), doc.docKey());
        background("正在重新读取《" + doc.title() + "》…", indicator -> {
            Path source = Path.of(doc.sourcePath());
            if (!java.nio.file.Files.isRegularFile(source)) {
                throw new HandoutException("原文件已不在 " + source + "，可以改回原位置，或移除后重新导入。");
            }
            return HandoutImporter.read(source, cancelled(indicator));
        }, parsed -> confirmRefresh(course, doc, reading, parsed), this::fail);
    }

    /** Fetches the link again; on failure the stored sections are left exactly as they were. */
    private void refreshLink(CourseView course, DocView doc) {
        URI link;
        try {
            link = URI.create(doc.sourceUrl());
        } catch (IllegalArgumentException broken) {
            status.accept("这份讲义记录的链接无效，可以移除后重新导入。");
            return;
        }
        busy = true;
        reading = library.handouts().sections(course.id(), doc.docKey());
        background("正在重新读取《" + doc.title() + "》…",
                indicator -> HandoutImporter.readPublicLink(link, cancelled(indicator)),
                parsed -> confirmRefresh(course, doc, reading, parsed),
                error -> linkFailed(course, null, error, doc.title()));
    }

    private void confirmRefresh(CourseView course, DocView doc, CompletableFuture<List<Section>> stored, Parsed parsed) {
        var comparison = stored.handleAsync((sections, error) -> changes(sections, parsed),
                AppExecutorUtil.getAppExecutorService());
        comparison.whenComplete((changes, error) -> onEdt(() -> {
            if (error != null) {
                fail(error);
                return;
            }
            Parsed renamed = parsed.withTitle(doc.title());
            HandoutImportDialog dialog = new HandoutImportDialog(project, renamed, null, null, doc.binding(), null,
                    changes + (doc.hasMemory() ? " 正文变化后，旧的讲义记忆会被清除。" : ""), false, "更新讲义");
            if (!dialog.showAndGet()) {
                finish("讲义没有更新。");
                return;
            }
            store(library.handouts().replace(course.id(), doc.docKey(), dialog.result()),
                    view -> afterSave(course, view, dialog, "已更新"), this::fail);
        }));
    }

    static String changes(@Nullable List<Section> before, Parsed after) {
        if (before == null) return "与已导入的版本对比失败，确认后会替换为这次读取的内容。";
        if (contentEquals(before, after.sections())) return "内容与已导入的版本相同。";
        return "原有 " + before.size() + " 节，重新读取后 " + after.sections().size() + " 节。确认后替换已导入的内容。";
    }

    private static boolean contentEquals(List<Section> a, List<Section> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).rendered().equals(b.get(i).rendered()) || !a.get(i).locator.equals(b.get(i).locator)) return false;
        }
        return true;
    }

    void rebind(CourseView course, @Nullable String lessonId, DocView doc) {
        if (busy) return;
        HandoutImportDialog.RebindDialog dialog = new HandoutImportDialog.RebindDialog(project, course, lessonId,
                doc.title(), doc.binding());
        if (!dialog.showAndGet()) return;
        busy = true;
        store(library.handouts().rebind(course.id(), doc.docKey(), dialog.binding()),
                view -> finish("已更新《" + view.title() + "》的归属：" + bindingLabel(course, view) + "。"), this::fail);
    }

    void remove(CourseView course, DocView doc) {
        if (busy) return;
        int answer = Messages.showOkCancelDialog(project,
                "移除后，跟课导师不再引用《" + doc.title() + "》。原文件不受影响，可以以后重新导入。\n"
                        + "相关课节的旧练习报告需要重新检查。", "移除讲义", "移除", "取消", Messages.getWarningIcon());
        if (answer != Messages.OK) return;
        busy = true;
        store(library.handouts().remove(course.id(), doc.docKey()),
                ignored -> finish("已移除讲义《" + doc.title() + "》。"), this::fail);
    }

    static String bindingLabel(@Nullable CourseView course, DocView doc) {
        if (doc.wholeCourse()) return "全课通用";
        List<String> labels = new ArrayList<>();
        for (String id : doc.lessonIds()) {
            String label = CourseQuestionMemory.lessonLabel(course, id);
            if (label != null) labels.add(label);
        }
        if (labels.isEmpty()) return "未关联现有课节";
        if (labels.size() > 3) return String.join("、", labels.subList(0, 3)) + " 等 " + labels.size() + " 集";
        return String.join("、", labels);
    }

    // ------------------------------------------------------------------ threading

    private interface Work<T> {
        T run(ProgressIndicator indicator) throws Exception;
    }

    /** Cancelling the progress ends the whole import through {@code onCancel}, not as a per-file problem. */
    private BooleanSupplier cancelled(ProgressIndicator indicator) {
        return () -> indicator.isCanceled() || expired();
    }

    private <T> void background(String title, Work<T> work, Consumer<T> success, Consumer<Throwable> failure) {
        ProgressManager.getInstance().run(new Task.Backgroundable(project, title, true) {
            private T result;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                try {
                    active = indicator;
                    if (expired()) indicator.cancel();
                    indicator.checkCanceled();
                    result = work.run(indicator);
                    indicator.checkCanceled();
                } catch (RuntimeException | Error unexpected) {
                    throw unexpected;
                } catch (Exception error) {
                    indicator.checkCanceled();
                    throw new CompletionException(error);
                } finally {
                    active = null;
                }
            }

            @Override
            public void onSuccess() {
                if (!expired()) success.accept(result);
                else busy = false;
            }

            @Override
            public void onCancel() {
                finish("已取消导入讲义。");
            }

            @Override
            public void onThrowable(@NotNull Throwable error) {
                if (!expired()) failure.accept(error instanceof CompletionException && error.getCause() != null
                        ? error.getCause() : error);
                else busy = false;
            }
        });
    }

    private <T> void store(CompletableFuture<T> future, Consumer<T> success, Consumer<Throwable> failure) {
        future.whenComplete((value, error) -> onEdt(() -> {
            if (error != null) failure.accept(error instanceof CompletionException && error.getCause() != null
                    ? error.getCause() : error);
            else success.accept(value);
        }));
    }

    private void onEdt(Runnable action) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (expired()) {
                busy = false;
                return;
            }
            action.run();
        }, ModalityState.NON_MODAL, ignored -> expired());
    }

    private void fail(Throwable error) {
        finish(message(error));
    }

    private void finish(String message) {
        busy = false;
        if (reading != null) reading.cancel(false);
        reading = null;
        if (!expired()) status.accept(message);
    }

    static String message(Throwable error) {
        if (error instanceof HandoutException || error instanceof IllegalArgumentException
                || error instanceof IllegalStateException) {
            return error.getMessage();
        }
        return "讲义处理失败，请查看 IDE 日志。";
    }
}
