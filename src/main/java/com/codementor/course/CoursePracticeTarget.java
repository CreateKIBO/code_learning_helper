package com.codementor.course;

import com.codementor.context.ContextTarget;
import com.codementor.context.ProjectFilePath;
import com.codementor.lang.SourceLanguage;
import com.codementor.lang.SourceLanguages;
import com.codementor.privacy.OutboundRequestGuard;
import com.codementor.review.ReviewContext;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;

/**
 * Resolves persisted practice bindings against the current project and method signature, and captures what a
 * course question carries from the editor: source code ({@link SourceLanguages}: a Java selection or method in
 * IntelliJ IDEA, a Python, Go, C or C++ selection or function in any IDE), or a piece of a configuration file.
 *
 * <p>Only platform classes are used here, so this loads in PyCharm; Java PSI stays in
 * {@link com.codementor.lang.JavaSourceLanguage}, reached only when the Java plugin is present.
 */
public final class CoursePracticeTarget {
    /**
     * {@code fileKind} is empty for Java, names the language for Python, Go, C and C++ ({@link SourceLanguages}),
     * and the configuration file kind ({@link ConfigFileContext.Kind}) otherwise; only Java captures can be bound or
     * assessed as practice.
     */
    public record Capture(VirtualFile file, Document document, ReviewContext context, String fileKind) {
        public Capture(VirtualFile file, Document document, ReviewContext context) {
            this(file, document, context, "");
        }

        public boolean changed() {
            return document.getModificationStamp() != context.getDocumentStamp();
        }

        public boolean isJava() {
            return fileKind == null || fileKind.isEmpty();
        }

        /** Java or another source language (Python, Go, C, C++); {@code false} for a configuration file piece. */
        public boolean isCode() {
            return isJava() || SourceLanguages.isSourceKind(fileKind);
        }
    }

    private CoursePracticeTarget() {}

    /**
     * {@code methodOnly} binds practice: the Java method around the caret, ignoring the selection. Otherwise the
     * question's attachment: the selection or function of a source file, or a configuration file piece.
     */
    public static Capture fromEditor(Project project, ContextTarget target, boolean methodOnly) {
        PsiFile file = PsiDocumentManager.getInstance(project).getPsiFile(target.document());
        if (methodOnly) return SourceLanguages.java().method(project, target, file);
        SourceLanguage language = SourceLanguages.of(file);
        if (language != null) return language.capture(project, target, file);
        return fromConfigFile(project, target, file);
    }

    /**
     * A selection in, or the lines around the caret of, a text configuration file (XML, YAML, properties, Gradle,
     * TOML, JSON). Other files, binary files and blank text attach nothing, as before. The file is checked against
     * the exclusion rules exactly like a Java file.
     */
    private static Capture fromConfigFile(Project project, ContextTarget target, PsiFile file) {
        VirtualFile virtualFile = file == null ? null : file.getVirtualFile();
        if (virtualFile == null || virtualFile.getFileType().isBinary()) return null;
        ConfigFileContext.Kind kind = ConfigFileContext.kindOf(virtualFile.getName());
        if (kind == null) return null;
        Document document = target.document();
        ConfigFileContext.Excerpt excerpt = ConfigFileContext.excerpt(document.getText(), target.selectionStart(),
                target.selectionEnd(), target.caretOffset(), target.hasSelection());
        if (excerpt == null) return null;
        checkAllowed(project, file);
        ProjectFilePath.Result path = ProjectFilePath.resolve(project, file);
        ReviewContext context = ConfigFileContext.context(path.relativePath(), path.insideProject(), kind, excerpt,
                document.getModificationStamp());
        return new Capture(virtualFile, document, context, kind.label());
    }

    /** The bound Java method, found again by its file and signature. */
    public static Capture resolve(Project project, String relativePath, String methodIdentity) {
        return SourceLanguages.java().resolve(project, relativePath, methodIdentity);
    }

    /** Throws with the learner-facing reason when the exclusion rules keep {@code file} from being sent. */
    public static void checkAllowed(Project project, PsiFile file) {
        var decision = OutboundRequestGuard.getInstance(project).evaluateFile(ProjectFilePath.resolve(project, file));
        if (!decision.allowed()) throw new IllegalArgumentException(decision.reason());
    }

    public static IllegalArgumentException missingTarget() {
        return new IllegalArgumentException("找不到已绑定的方法。请把光标放到新位置，再绑定一次。");
    }
}
