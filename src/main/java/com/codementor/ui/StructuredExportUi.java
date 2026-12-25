package com.codementor.ui;

import com.codementor.learning.export.StructuredExportOptions;
import com.codementor.learning.export.StructuredExportService;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.fileChooser.FileSaverDialog;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFileWrapper;

import java.nio.file.Path;
import java.util.List;

/** Shared export flow for the course assistant, 「我的卡点」 and the code-mentor memory dialog. */
final class StructuredExportUi {
    private StructuredExportUi() {}

    static void start(Project project, String currentCourseId) {
        if (project == null || project.isDisposed()) return;
        StructuredExportDialog dialog = new StructuredExportDialog(project, currentCourseId);
        if (!dialog.showAndGet()) return;
        StructuredExportOptions options = dialog.options(currentCourseId);
        FileSaverDescriptor descriptor = descriptor(options.format());
        FileSaverDialog saver = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project);
        VirtualFileWrapper target = saver.save(defaultName(options.format()));
        if (target == null) return;
        Path path = target.getFile().toPath();
        StructuredExportService.export(project, path, options).whenComplete((written, error) ->
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (project.isDisposed()) return;
                    if (error == null) {
                        Messages.showInfoMessage(project, "学习资料已导出到：\n" + join(written), "CodeMentor");
                    } else {
                        Throwable cause = error.getCause() == null ? error : error.getCause();
                        Messages.showErrorDialog(project, String.valueOf(cause.getMessage()), "CodeMentor");
                    }
                }, ModalityState.any(), ignored -> project.isDisposed()));
    }

    private static FileSaverDescriptor descriptor(StructuredExportOptions.Format format) {
        return switch (format) {
            case JSON -> new FileSaverDescriptor("导出学习资料", "选择 JSON 文件的保存位置", "json");
            case MARKDOWN -> new FileSaverDescriptor("导出学习资料", "选择 Markdown 文件的保存位置", "md");
            case BOTH -> new FileSaverDescriptor("导出学习资料", "选择保存位置（将同时写出 JSON 与 Markdown）", "json");
        };
    }

    private static String defaultName(StructuredExportOptions.Format format) {
        return switch (format) {
            case JSON -> "CodeMentor-学习资料.json";
            case MARKDOWN -> "CodeMentor-学习资料.md";
            case BOTH -> "CodeMentor-学习资料.json";
        };
    }

    private static String join(List<Path> written) {
        if (written == null || written.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (Path path : written) {
            if (!out.isEmpty()) out.append('\n');
            out.append(path);
        }
        return out.toString();
    }
}
