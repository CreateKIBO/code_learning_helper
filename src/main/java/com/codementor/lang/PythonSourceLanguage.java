package com.codementor.lang;

import com.codementor.context.ContextTarget;
import com.codementor.context.ProjectFilePath;
import com.codementor.course.ConfigFileContext;
import com.codementor.course.CourseIds;
import com.codementor.course.CoursePracticeTarget;
import com.codementor.course.CoursePracticeTarget.Capture;
import com.codementor.model.PrivacyFilter;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewMode;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Python for follow-along questions: the selection, or without one the {@code def} / {@code async def} around the
 * caret ({@link PythonFunctions}), or outside every function the lines around the caret. Works from the file text
 * alone, so no Python plugin is needed; it cannot be bound or checked as practice.
 */
public final class PythonSourceLanguage implements SourceLanguage {
    static final PythonSourceLanguage INSTANCE = new PythonSourceLanguage();

    /** What is attached: the lines, and the function they are when no selection was made. */
    public record Attached(ConfigFileContext.Excerpt excerpt, @Nullable String function) {}

    private PythonSourceLanguage() {}

    @Override
    public String kind() {
        return SourceLanguages.PYTHON;
    }

    @Override
    public String fence() {
        return "python";
    }

    @Override
    public boolean accepts(PsiFile file) {
        VirtualFile virtualFile = file.getVirtualFile();
        if (virtualFile == null || virtualFile.getFileType().isBinary()) return false;
        return isPythonFileName(virtualFile.getName()) || "Python".equals(virtualFile.getFileType().getName());
    }

    public static boolean isPythonFileName(@Nullable String fileName) {
        if (fileName == null) return false;
        String name = fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".py") || name.endsWith(".pyw");
    }

    @Override
    public @Nullable Capture capture(Project project, ContextTarget target, PsiFile file) {
        Document document = target.document();
        Attached attached = attach(document.getText(), target.selectionStart(), target.selectionEnd(),
                target.caretOffset(), target.hasSelection());
        if (attached == null) return null;
        CoursePracticeTarget.checkAllowed(project, file);
        ProjectFilePath.Result path = ProjectFilePath.resolve(project, file);
        ReviewContext context = context(path.relativePath(), path.insideProject(), attached,
                document.getModificationStamp());
        return new Capture(file.getVirtualFile(), document, context, kind());
    }

    @Override
    public @Nullable String functionAt(PsiFile file, Document document, int offset) {
        PythonFunctions.Function function = PythonFunctions.enclosing(document.getText(), offset);
        return function == null ? null : function.qualifiedName();
    }

    /**
     * A non-blank selection (its first {@link ConfigFileContext#MAX_SELECTION_CHARS} characters); otherwise the
     * function around the caret, cut at a line end to the same size; otherwise the lines around the caret as for a
     * configuration file. {@code null} when the file is blank.
     */
    public static @Nullable Attached attach(String text, int selectionStart, int selectionEnd, int caret,
                                            boolean hasSelection) {
        if (text == null || text.isBlank()) return null;
        if (hasSelection) {
            ConfigFileContext.Excerpt selected = ConfigFileContext.excerpt(text, selectionStart, selectionEnd, caret, true);
            if (selected != null && selected.selection()) return new Attached(selected, null);
        }
        PythonFunctions.Function function = PythonFunctions.enclosing(text, caret);
        if (function != null) {
            int from = function.startOffset();
            int to = function.endOffset();
            boolean truncated = to - from > ConfigFileContext.MAX_SELECTION_CHARS;
            int endLine = function.endLine();
            if (truncated) {
                int cut = from + ConfigFileContext.MAX_SELECTION_CHARS;
                int lineEnd = text.lastIndexOf('\n', cut - 1);
                to = lineEnd > from ? lineEnd : cut;
                endLine = function.startLine() + (int) text.substring(from, to).chars().filter(c -> c == '\n').count();
            }
            String body = text.substring(from, to);
            if (!body.isBlank()) {
                return new Attached(new ConfigFileContext.Excerpt(body, function.startLine(), endLine, false, truncated),
                        function.qualifiedName());
            }
        }
        ConfigFileContext.Excerpt nearby = ConfigFileContext.excerpt(text, caret, caret, caret, false);
        return nearby == null ? null : new Attached(nearby, null);
    }

    /**
     * The context sent as {@code code_context}: the file path, the range and the masked code. There is no Java
     * method, so nothing here can be bound as practice.
     */
    public static ReviewContext context(String relativePath, boolean insideProject, Attached attached,
                                        long documentStamp) {
        ConfigFileContext.Excerpt excerpt = attached.excerpt();
        String code = PrivacyFilter.mask(excerpt.text());
        String fileName = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        String lines = excerpt.startLine() == excerpt.endLine()
                ? "第 " + excerpt.startLine() + " 行"
                : "第 " + excerpt.startLine() + "–" + excerpt.endLine() + " 行";
        String range;
        if (excerpt.selection()) range = "选中的" + lines;
        else if (attached.function() != null) range = "函数 " + attached.function() + "()（" + lines + "）";
        else range = "光标附近的" + lines;
        String note = !excerpt.truncated() ? ""
                : excerpt.selection() || attached.function() != null ? "（过长，只保留前一部分）" : "（行过长，只保留光标附近）";
        String header = "文件：" + relativePath + "（" + SourceLanguages.PYTHON + "）\n范围：" + range + note;
        return new ReviewContext(relativePath, fileName + " " + range, code,
                header + "\n" + code, excerpt.truncated(),
                documentStamp, CourseIds.digest(code),
                -1, -1, null, "", ReviewMode.REVIEW, List.of(), List.of(), insideProject);
    }
}
