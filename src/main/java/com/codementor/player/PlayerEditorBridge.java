package com.codementor.player;

import com.codementor.context.ProjectFilePath;
import com.codementor.lang.SourceLanguage;
import com.codementor.lang.SourceLanguages;
import com.codementor.privacy.OutboundRequestGuard;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.IdeFocusManager;
import com.intellij.openapi.wm.IdeFrame;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.LightVirtualFile;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;

/**
 * Weakly tracks the most recently focused IDE project/editor so the floating player can pull selected
 * code snippets or open read-only note snapshots without pinning closed projects or editors in memory.
 */
final class PlayerEditorBridge {
    private static final int MAX_CODE_CHARS = 8_000;

    private WeakReference<Project> lastProject = new WeakReference<>(null);
    private WeakReference<Editor> lastEditor = new WeakReference<>(null);

    void rememberEditor(@Nullable Project project, @Nullable Editor editor) {
        if (project == null || project.isDisposed()) return;
        lastProject = new WeakReference<>(project);
        if (editor != null) lastEditor = new WeakReference<>(editor);
    }

    void rememberFrame(@Nullable IdeFrame frame) {
        Project project = frame == null ? null : frame.getProject();
        rememberProject(project);
    }

    void rememberProject(@Nullable Project project) {
        if (project == null || project.isDisposed()) return;
        lastProject = new WeakReference<>(project);
        Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor != null) lastEditor = new WeakReference<>(editor);
    }

    void clear() {
        lastProject = new WeakReference<>(null);
        lastEditor = new WeakReference<>(null);
    }

    void requestSelectedCode(@Nullable CoursePlayerHost host, String courseId, String lessonId) {
        if (host == null) return;
        Project project = lastProject.get();
        Editor editor = lastEditor.get();
        if (project == null || project.isDisposed() || editor == null || editor.isDisposed()
                || editor.getProject() != project) {
            host.notesMessage(courseId, lessonId, "找不到最近使用的 IDEA 编辑器。请先在项目里打开代码并选中。");
            return;
        }
        String code = editor.getSelectionModel().getSelectedText();
        if (code == null || code.isBlank()) {
            host.notesMessage(courseId, lessonId, "最近使用的编辑器中没有选中代码。");
            return;
        }
        if (code.length() > MAX_CODE_CHARS) {
            host.notesMessage(courseId, lessonId, "选中的代码超过 " + MAX_CODE_CHARS + " 字，请缩小选区。");
            return;
        }
        SelectionNote note = ReadAction.compute(() -> selectionNote(project, editor, code));
        if (note.error() != null) {
            host.notesMessage(courseId, lessonId, note.error());
        } else {
            host.insertIntoNotes(courseId, lessonId, note.markdown());
        }
    }

    void openNotesInIde(@Nullable CoursePlayerHost host, String courseId, String lessonId,
                        String lessonTitle, String text) {
        Project project = lastProject.get();
        if (project == null || project.isDisposed()) {
            IdeFrame frame = IdeFocusManager.getGlobalInstance().getLastFocusedFrame();
            project = frame == null ? null : frame.getProject();
        }
        if (project == null || project.isDisposed()) {
            if (host != null) host.notesMessage(courseId, lessonId, "没有打开的 IDEA 项目可显示笔记快照。");
            return;
        }
        String title = lessonTitle.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").strip();
        if (title.length() > 60) title = title.substring(0, 60);
        LightVirtualFile file = new LightVirtualFile("课程笔记快照 - " + title + ".md", text);
        file.setWritable(false);
        FileEditorManager.getInstance(project).openFile(file, true);
        if (host != null) {
            host.notesMessage(courseId, lessonId, "已在 IDEA 打开只读快照（" + project.getName() + "）；修改请继续在这里编辑。");
        }
    }

    private static SelectionNote selectionNote(Project project, Editor editor, String code) {
        PsiFile file = PsiDocumentManager.getInstance(project).getPsiFile(editor.getDocument());
        if (file == null) {
            return new SelectionNote("\n" + MarkdownFence.block("", code, ""), null);
        }
        var decision = OutboundRequestGuard.getInstance(project).evaluateFile(ProjectFilePath.resolve(project, file));
        if (!decision.allowed()) return new SelectionNote(null, decision.reason());

        String label = file.getName();
        // Java in IntelliJ IDEA, Python, Go, C and C++ anywhere; other files get a fence without a language, as before.
        SourceLanguage source = SourceLanguages.of(file);
        String function = source == null ? null
                : source.functionAt(file, editor.getDocument(), editor.getSelectionModel().getSelectionStart());
        if (function != null) label += " · " + function + "()";
        String language = source == null ? "" : source.fence();
        return new SelectionNote("\n" + MarkdownFence.block(label, code, language), null);
    }

    private record SelectionNote(String markdown, String error) {}
}
