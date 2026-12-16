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
import java.util.Set;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

/**
 * Go, C and C++ for follow-along questions, the same way as Python: the selection, or without one the function
 * around the caret ({@link GoFunctions}, {@link CFunctions}), or outside every function the lines around the caret.
 * Files are recognised by their extension and read as text, so neither GoLand's Go plugin nor CLion's C/C++ support
 * is needed; nothing here can be bound or checked as practice.
 */
public final class CodeSourceLanguage implements SourceLanguage {
    private static final Set<String> C_EXTENSIONS = Set.of("c");
    private static final Set<String> CPP_EXTENSIONS = Set.of(
            "cpp", "cc", "cxx", "c++", "cp", "hpp", "hh", "hxx", "h++", "ipp", "tpp", "inl", "ixx", "cppm");
    /** Words that only C++ has; a {@code .h} header with one of them is attached as C++, otherwise as C. */
    private static final Pattern CPP_HEADER = Pattern.compile(
            "\\b(?:class|namespace|template|typename|virtual|nullptr|constexpr)\\b|\\b(?:public|private|protected)\\s*:|::");

    static final CodeSourceLanguage GO = new CodeSourceLanguage(SourceLanguages.GO, "go", GoFunctions::enclosing);
    static final CodeSourceLanguage C = new CodeSourceLanguage(SourceLanguages.C, "c", CFunctions::enclosing);
    static final CodeSourceLanguage CPP = new CodeSourceLanguage(SourceLanguages.CPP, "cpp", CFunctions::enclosing);

    /** What is attached: the lines, and the function they are when no selection was made. */
    public record Attached(ConfigFileContext.Excerpt excerpt, @Nullable String function) {}

    private final String kind;
    private final String fence;
    private final BiFunction<String, Integer, FunctionSpan> functions;

    private CodeSourceLanguage(String kind, String fence, BiFunction<String, Integer, FunctionSpan> functions) {
        this.kind = kind;
        this.fence = fence;
        this.functions = functions;
    }

    @Override
    public String kind() {
        return kind;
    }

    @Override
    public String fence() {
        return fence;
    }

    @Override
    public boolean accepts(PsiFile file) {
        VirtualFile virtualFile = file.getVirtualFile();
        if (virtualFile == null || virtualFile.getFileType().isBinary()) return false;
        String name = virtualFile.getName();
        if (this == GO) return isGoFileName(name);
        if (!isHeader(name)) return this == C ? isCFileName(name) : isCppFileName(name);
        boolean cpp = CPP_HEADER.matcher(file.getText()).find();
        return this == CPP ? cpp : !cpp;
    }

    public static boolean isGoFileName(@Nullable String fileName) {
        return SourceLanguages.GO.equals(languageOf(fileName));
    }

    public static boolean isCFileName(@Nullable String fileName) {
        return SourceLanguages.C.equals(languageOf(fileName));
    }

    public static boolean isCppFileName(@Nullable String fileName) {
        return SourceLanguages.CPP.equals(languageOf(fileName));
    }

    /**
     * The language a file name stands for: {@code Go}, {@code C} or {@code C++}; {@code .h} headers are
     * {@code C/C++} until their text decides ({@link #headerLanguage}); {@code null} for anything else.
     */
    public static @Nullable String languageOf(@Nullable String fileName) {
        if (fileName == null) return null;
        int dot = fileName.lastIndexOf('.');
        if (dot < 0) return null;
        String extension = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (extension.equals("go")) return SourceLanguages.GO;
        if (extension.equals("h")) return "C/C++";
        // .C (upper case) is C++ by convention; .c is C.
        if (fileName.endsWith(".C") || CPP_EXTENSIONS.contains(extension)) return SourceLanguages.CPP;
        if (C_EXTENSIONS.contains(extension)) return SourceLanguages.C;
        return null;
    }

    /** {@code C++} when a header uses a word only C++ has, otherwise {@code C}. */
    public static String headerLanguage(String text) {
        return text != null && CPP_HEADER.matcher(text).find() ? SourceLanguages.CPP : SourceLanguages.C;
    }

    private static boolean isHeader(String fileName) {
        return "C/C++".equals(languageOf(fileName));
    }

    @Override
    public @Nullable Capture capture(Project project, ContextTarget target, PsiFile file) {
        Document document = target.document();
        Attached attached = attach(document.getText(), target.selectionStart(), target.selectionEnd(),
                target.caretOffset(), target.hasSelection(), functions);
        if (attached == null) return null;
        CoursePracticeTarget.checkAllowed(project, file);
        ProjectFilePath.Result path = ProjectFilePath.resolve(project, file);
        ReviewContext context = context(path.relativePath(), path.insideProject(), kind, attached,
                document.getModificationStamp());
        return new Capture(file.getVirtualFile(), document, context, kind);
    }

    @Override
    public @Nullable String functionAt(PsiFile file, Document document, int offset) {
        FunctionSpan function = functions.apply(document.getText(), offset);
        return function == null ? null : function.qualifiedName();
    }

    /** {@link #attach(String, int, int, int, boolean, BiFunction)} for Go. */
    public static @Nullable Attached attachGo(String text, int selectionStart, int selectionEnd, int caret,
                                              boolean hasSelection) {
        return attach(text, selectionStart, selectionEnd, caret, hasSelection, GoFunctions::enclosing);
    }

    /** {@link #attach(String, int, int, int, boolean, BiFunction)} for C and C++. */
    public static @Nullable Attached attachC(String text, int selectionStart, int selectionEnd, int caret,
                                             boolean hasSelection) {
        return attach(text, selectionStart, selectionEnd, caret, hasSelection, CFunctions::enclosing);
    }

    /**
     * A non-blank selection (its first {@link ConfigFileContext#MAX_SELECTION_CHARS} characters); otherwise the
     * function around the caret, cut at a line end to the same size; otherwise the lines around the caret as for a
     * configuration file. {@code null} when the file is blank. Same rules as Python.
     */
    static @Nullable Attached attach(String text, int selectionStart, int selectionEnd, int caret,
                                     boolean hasSelection, BiFunction<String, Integer, FunctionSpan> functions) {
        if (text == null || text.isBlank()) return null;
        if (hasSelection) {
            ConfigFileContext.Excerpt selected = ConfigFileContext.excerpt(text, selectionStart, selectionEnd, caret, true);
            if (selected != null && selected.selection()) return new Attached(selected, null);
        }
        FunctionSpan function = functions.apply(text, caret);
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

    /** The context sent as {@code code_context}: the file path with its language, the range and the masked code. */
    public static ReviewContext context(String relativePath, boolean insideProject, String language, Attached attached,
                                        long documentStamp) {
        ConfigFileContext.Excerpt excerpt = attached.excerpt();
        // maskSourceCode = the generic mask (which knows Go's :=) plus C's #define PASSWORD "…".
        String code = PrivacyFilter.maskSourceCode(excerpt.text());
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
        String header = "文件：" + relativePath + "（" + language + "）\n范围：" + range + note;
        return new ReviewContext(relativePath, fileName + " " + range, code,
                header + "\n" + code, excerpt.truncated(),
                documentStamp, CourseIds.digest(code),
                -1, -1, null, "", ReviewMode.REVIEW, List.of(), List.of(), insideProject);
    }
}
