package com.codementor.ui;

import com.codementor.course.BilibiliCourseSource;
import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;
import com.codementor.course.CourseData.ResumeChoiceView;
import com.codementor.course.CourseData.ResumeOptionView;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.LocalCourseSource;
import com.codementor.course.LocalSubtitleParser;
import com.codementor.course.ProjectCourseState;
import com.codementor.player.CoursePlayerService;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Handles course catalog, local/Bilibili import & refresh, subtitle import, rename/remove, manual
 * catalog entry, and legacy resume-point choice dialogs for {@link CourseToolWindowPanel}.
 */
final class CourseCatalogController {

    interface Host {
        @Nullable CourseView course();
        String courseId();
        @Nullable LessonView lesson();
        @Nullable ResumeChoiceView pendingChoice();
        void selectFreshCourse(String courseId);
        void rebuildCourses(String activeId);
        void later(Runnable action);
        void setStatus(String message);
        <T> void runIo(String message, Callable<T> task, Consumer<T> success);
        boolean showDialog(String title, String action, JComponent component, Supplier<ValidationInfo> validator);
    }

    private final Project project;
    private final CourseLibraryCore library;
    private final ProjectCourseState exercises;
    private final CoursePlayerService player;
    private final BilibiliCourseSource source;
    private final Host host;

    CourseCatalogController(Project project, CourseLibraryCore library, ProjectCourseState exercises,
                            CoursePlayerService player, BilibiliCourseSource source, Host host) {
        this.project = project;
        this.library = library;
        this.exercises = exercises;
        this.player = player;
        this.source = source;
        this.host = host;
    }

    void importBilibiliCourse() {
        String link = Messages.showInputDialog(project, "粘贴 B 站视频、分 P 或合集链接。", "添加或刷新课程", null);
        if (link == null || link.isBlank()) return;
        host.runIo("正在读取课程目录…", () -> source.load(link), imported -> {
            CourseView refreshed;
            try {
                refreshed = library.importCourse(imported);
            } catch (IllegalArgumentException | IllegalStateException error) {
                host.setStatus(error.getMessage());
                return;
            }
            host.selectFreshCourse(refreshed.id());
            host.setStatus("已保存 " + refreshed.lessons().size() + " 集课程目录，所有项目都能看到。");
        });
    }

    void importLocalCourse() {
        FileChooserDescriptor descriptor = new FileChooserDescriptor(true, true, false, false, false, true)
                .withTitle("选择本地视频或课程文件夹")
                .withDescription("可一次选中多个视频文件，或直接选择一个/多个课程文件夹（支持 mp4 / webm / mkv / mov / m4v / avi / flv）。")
                .withFileFilter(file -> file.isDirectory() || isSupportedLocalVideo(file));
        VirtualFile[] chosen = FileChooser.chooseFiles(descriptor, project, null);
        if (chosen.length == 0) return;
        List<Path> paths = new ArrayList<>(chosen.length);
        for (VirtualFile file : chosen) {
            try {
                paths.add(file.toNioPath());
            } catch (UnsupportedOperationException ignored) {
                // Skip non-local virtual files.
            }
        }
        if (paths.isEmpty()) {
            host.setStatus("所选条目不是本地文件或文件夹。");
            return;
        }
        host.runIo("正在扫描本地视频…", () -> LocalCourseSource.scan(paths, true), scan -> {
            LocalCourseImportDialog dialog = new LocalCourseImportDialog(project, paths, scan);
            if (!dialog.showAndGet()) return;
            LocalCourseImportDialog.Result confirmed = dialog.result();
            CourseView saved;
            try {
                saved = library.importCourse(LocalCourseSource.buildCourse(
                        confirmed.title(), confirmed.sourceRoot(), confirmed.recursive(), confirmed.selected()));
            } catch (IllegalArgumentException | IllegalStateException error) {
                host.setStatus(error.getMessage());
                return;
            }
            host.selectFreshCourse(saved.id());
            if (confirmed.importSubtitles()) {
                importDiscoveredSubtitles(saved.id(), confirmed.selected(),
                        "已保存 " + saved.lessons().size() + " 集本地课程");
            } else {
                host.setStatus("已保存 " + saved.lessons().size() + " 集本地课程，所有项目都能看到。");
            }
        });
    }

    void refreshLocalCourse() {
        CourseView current = host.course();
        if (current == null || current.sourceRoot().isBlank()) return;
        String sourceRoot = current.sourceRoot();
        String currentTitle = current.title();
        boolean recursive = current.recursive();
        // The folder may live on a slow or disconnected drive: check it on the I/O thread, not the EDT.
        host.runIo("正在刷新本地课程文件夹…", () -> {
            Path root;
            try {
                root = Path.of(sourceRoot);
            } catch (java.nio.file.InvalidPathException invalid) {
                throw new IOException("原课程文件夹路径无效：" + sourceRoot);
            }
            if (!Files.isDirectory(root)) throw new IOException("原课程文件夹不存在或已移动：" + sourceRoot);
            return LocalCourseSource.scan(List.of(root), recursive);
        }, scan -> {
            CourseView refreshed;
            try {
                refreshed = library.importCourse(LocalCourseSource.buildCourse(
                        currentTitle, scan.sourceRoot(), recursive, scan.lessons()));
            } catch (IllegalArgumentException | IllegalStateException error) {
                host.setStatus(error.getMessage());
                return;
            }
            host.rebuildCourses(refreshed.id());
            importDiscoveredSubtitles(refreshed.id(), LocalCourseSource.subtitlesToImportOnRefresh(current, scan.lessons()),
                    "已刷新 " + refreshed.lessons().size() + " 集本地课程");
        });
    }

    Future<?> importDiscoveredSubtitles(String targetCourseId,
                                        List<LocalCourseSource.ScannedLesson> lessonsToScan,
                                        String baseMessage) {
        List<LocalCourseSource.ScannedLesson> withSubs = lessonsToScan.stream()
                .filter(item -> item.subtitlePath() != null).toList();
        if (withSubs.isEmpty()) {
            host.setStatus(baseMessage + "，所有项目都能看到。");
            return CompletableFuture.completedFuture(null);
        }
        host.setStatus(baseMessage + "，正在导入 " + withSubs.size() + " 个字幕…");
        return AppExecutorUtil.getAppExecutorService().submit(() -> {
            List<String> imported = new ArrayList<>();
            for (LocalCourseSource.ScannedLesson item : withSubs) {
                try {
                    String transcript = LocalSubtitleParser.toTranscript(item.subtitlePath());
                    library.updateSubtitles(targetCourseId, item.lessonId(), transcript)
                            .thenCompose(CourseLibraryCore.Accepted::durable)
                            .get(30, TimeUnit.SECONDS);
                    imported.add(item.lessonId());
                } catch (IOException | RuntimeException | ExecutionException | TimeoutException ignored) {
                    // Skip unreadable or unsaved individual subtitle files without blocking course import.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            int count = imported.size();
            host.later(() -> {
                for (String lessonKey : imported) player.reloadLocalIfPlaying(targetCourseId, lessonKey);
                host.setStatus(baseMessage + (count > 0 ? "，自动导入 " + count + " 个字幕。" : "，所有项目都能看到。"));
            });
        });
    }

    void renameCourse() {
        CourseView current = host.course();
        if (current == null) return;
        String id = host.courseId();
        String title = Messages.showInputDialog(project, "新的课程名称（只改名称，学习记录保持不变）。", "重命名课程", null,
                current.title(), null);
        if (title == null) return;
        try {
            library.rename(id, title);
            host.setStatus("已重命名课程。");
        } catch (IllegalArgumentException | IllegalStateException error) {
            host.setStatus(error.getMessage());
        }
    }

    void removeCourse() {
        CourseView current = host.course();
        if (current == null) return;
        String id = host.courseId();
        if (Messages.showYesNoDialog(project, CourseToolWindowPanel.removalWarning(current.title()),
                "移除课程", "移除", "取消", Messages.getWarningIcon()) != Messages.YES) {
            return;
        }
        exercises.removeCourse(id);
        library.remove(id);
        host.setStatus("已移除课程及其学习记录。");
    }

    void chooseResume() {
        ResumeChoiceView choice = host.pendingChoice();
        if (choice == null) return;
        String[] labels = new String[choice.options().size()];
        CourseView view = library.course(choice.courseId());
        for (int i = 0; i < labels.length; i++) {
            ResumeOptionView option = choice.options().get(i);
            int index = view == null ? -1 : view.indexOf(option.lessonId());
            labels[i] = (index >= 0 ? "第 " + (index + 1) + " 集 " : "") + option.lessonTitle() + " · "
                    + CourseToolWindowPanel.formatPosition(option.seconds())
                    + (option.origin().isBlank() ? "" : "（" + option.origin() + "）");
        }
        JPanel body = new JPanel(new GridLayout(0, 1, 4, 4));
        body.add(new JBLabel("旧版本按项目分别保存了进度，请选一个作为当前进度，之后所有项目都会从这里继续。"));
        ButtonGroup group = new ButtonGroup();
        JRadioButton[] buttons = new JRadioButton[labels.length];
        for (int i = 0; i < labels.length; i++) {
            buttons[i] = new JRadioButton(labels[i], i == 0);
            buttons[i].putClientProperty("html.disable", true);
            group.add(buttons[i]);
            body.add(buttons[i]);
        }
        if (!host.showDialog("选择续学位置：" + choice.courseTitle(), "保存", body, () -> null)) return;
        int selected = 0;
        for (int i = 0; i < buttons.length; i++) if (buttons[i].isSelected()) selected = i;
        ResumeOptionView option = choice.options().get(selected);
        library.resolveResumeChoice(choice.courseId(), option.lessonId(), option.seconds());
        host.setStatus("已保存续学位置。");
    }

    void manualCourse() {
        JBTextField title = new JBTextField();
        JBTextField partCount = new JBTextField();
        JBTextArea links = new JBTextArea(8, 36);
        title.getAccessibleContext().setAccessibleName("课程名称");
        partCount.getAccessibleContext().setAccessibleName("分 P 总数");
        links.getAccessibleContext().setAccessibleName("课节视频链接");
        JPanel fields = new JPanel(new GridLayout(0, 1, 4, 4));
        fields.add(new JBLabel("课程名称"));
        fields.add(title);
        fields.add(new JBLabel("分 P 总数（单个多 P 视频可填）"));
        fields.add(partCount);
        fields.add(new JBLabel("B 站 BV 视频链接，每行一条"));
        JPanel body = new JPanel(new BorderLayout(0, 6));
        body.add(fields, BorderLayout.NORTH);
        body.add(new JBScrollPane(links), BorderLayout.CENTER);
        if (!host.showDialog("手动导入目录", "保存课程", body, () -> {
            CourseToolWindowPanel.ManualCourseProblem problem =
                    CourseToolWindowPanel.manualCourseProblem(title.getText(), partCount.getText(), links.getText());
            if (problem == null) return null;
            JComponent field = switch (problem.field()) {
                case TITLE -> title;
                case PART_COUNT -> partCount;
                case LINKS -> links;
            };
            return new ValidationInfo(problem.message(), field);
        })) return;
        try {
            int count = partCount.getText().isBlank() ? 0 : Integer.parseInt(partCount.getText().strip());
            CourseView saved = library.importCourse(BilibiliCourseSource.manualCourse(title.getText(), links.getText(), count));
            host.selectFreshCourse(saved.id());
            host.setStatus("已保存 " + saved.lessons().size() + " 集课程目录。");
        } catch (NumberFormatException error) {
            host.setStatus("请填写有效的分 P 总数。");
        } catch (IllegalArgumentException | IllegalStateException error) {
            host.setStatus(error.getMessage());
        }
    }

    void loadSubtitles() {
        LessonView target = host.lesson();
        if (target == null) return;
        String id = host.courseId();
        if (target.isLocal()) {
            importLocalSubtitleFile(id, target);
            return;
        }
        host.runIo("正在尝试读取本集字幕…", () -> source.subtitles(target.video(), target.part(), target.cid()), imported ->
                library.updateSubtitles(id, target.id(), imported).whenComplete((accepted, error) -> host.later(() ->
                        host.setStatus(error == null ? "已保存本集字幕，所有项目共享。" : "字幕未能保存，请重试。"))));
    }

    private void importLocalSubtitleFile(String id, LessonView target) {
        FileChooserDescriptor descriptor = new FileChooserDescriptor(true, false, false, false, false, false)
                .withTitle("选择本集字幕文件")
                .withDescription("支持 .srt 和 .vtt 字幕文件（自动兼容 UTF-8 与 GBK/GB18030 中文编码）。")
                .withFileFilter(file -> {
                    try {
                        return LocalSubtitleParser.isSubtitleFile(file.toNioPath());
                    } catch (UnsupportedOperationException ignored) {
                        return false;
                    }
                });
        VirtualFile startDir = null;
        if (!target.localPath().isBlank()) {
            Path parent = Path.of(target.localPath()).getParent();
            if (parent != null) startDir = LocalFileSystem.getInstance().findFileByNioFile(parent);
        }
        VirtualFile chosen = FileChooser.chooseFile(descriptor, project, startDir);
        if (chosen == null) return;
        Path subtitlePath;
        try {
            subtitlePath = chosen.toNioPath().toAbsolutePath().normalize();
        } catch (UnsupportedOperationException invalid) {
            host.setStatus("所选字幕不是本地文件。");
            return;
        }
        // Native choosers (Windows/macOS, IDEA 2024.3+) ignore withFileFilter, so check the choice itself.
        if (!LocalSubtitleParser.isSubtitleFile(subtitlePath)) {
            host.setStatus("请选择 .srt 或 .vtt 字幕文件。");
            return;
        }
        host.runIo("正在解析本地字幕…", () -> LocalSubtitleParser.toTranscript(subtitlePath), imported ->
                library.updateSubtitles(id, target.id(), imported).whenComplete((accepted, error) -> host.later(() -> {
                    if (error != null) {
                        host.setStatus("字幕未能保存，请重试。");
                        return;
                    }
                    try {
                        library.setSubtitlePath(id, target.id(), subtitlePath.toString());
                    } catch (IllegalStateException ignored) {
                        // Course was removed concurrently.
                    }
                    player.reloadLocalIfPlaying(id, target.id());
                    host.setStatus("已导入本集本地字幕，所有项目共享。");
                })));
    }

    private static boolean isSupportedLocalVideo(VirtualFile file) {
        try {
            return LocalCourseSource.isVideoFile(file.toNioPath());
        } catch (UnsupportedOperationException ignored) {
            return false;
        }
    }
}
