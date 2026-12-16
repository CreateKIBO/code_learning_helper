package com.codementor.course;

import com.codementor.context.ContextTarget;
import com.codementor.context.ProjectFilePath;
import com.codementor.context.PsiContextExtractor;
import com.codementor.privacy.OutboundRequestGuard;
import com.codementor.review.ReviewContext;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.util.PsiTreeUtil;

/**
 * Resolves persisted practice bindings against the current project and method signature, and captures what a
 * course question carries from the editor: a Java selection or method, or a piece of a configuration file.
 */
public final class CoursePracticeTarget {
    /**
     * {@code fileKind} is empty for Java and names the configuration file kind ({@link ConfigFileContext.Kind})
     * otherwise; only Java captures can be bound or assessed as practice.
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
    }

    private CoursePracticeTarget() {}

    public static Capture fromEditor(Project project, ContextTarget target, boolean methodOnly) {
        PsiFile file = PsiDocumentManager.getInstance(project).getPsiFile(target.document());
        if (!(file instanceof PsiJavaFile)) {
            if (methodOnly) throw new IllegalArgumentException("请先在编辑器中打开 Java 文件。");
            return fromConfigFile(project, target, file);
        }
        checkFile(project, file);
        ContextTarget selected = methodOnly
                ? new ContextTarget(target.document(), 0, 0, target.caretOffset(), target.caretOffset())
                : target;
        ReviewContext context = PsiContextExtractor.extract(project, selected, file);
        if (context == null) {
            if (methodOnly) throw new IllegalArgumentException("请把光标放在要绑定的 Java 方法中。");
            return null;
        }
        return new Capture(file.getVirtualFile(), target.document(), context);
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
        checkFile(project, file);
        ProjectFilePath.Result path = ProjectFilePath.resolve(project, file);
        ReviewContext context = ConfigFileContext.context(path.relativePath(), path.insideProject(), kind, excerpt,
                document.getModificationStamp());
        return new Capture(virtualFile, document, context, kind.label());
    }

    public static Capture resolve(Project project, String relativePath, String methodIdentity) {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        VirtualFile virtualFile = root == null ? null : root.findFileByRelativePath(relativePath);
        PsiFile file = virtualFile == null ? null : PsiManager.getInstance(project).findFile(virtualFile);
        if (!(file instanceof PsiJavaFile)) throw missingTarget();
        checkFile(project, file);
        Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        if (document == null) throw missingTarget();
        for (PsiMethod method : PsiTreeUtil.findChildrenOfType(file, PsiMethod.class)) {
            if (methodIdentity.equals(PsiContextExtractor.methodIdentity(method.getContainingClass(), method))) {
                int offset = method.getTextOffset();
                var target = new ContextTarget(document, 0, 0, offset, offset);
                ReviewContext context = PsiContextExtractor.extract(project, target, file);
                if (context != null && methodIdentity.equals(context.getTargetIdentity())) {
                    return new Capture(virtualFile, document, context);
                }
            }
        }
        throw missingTarget();
    }

    private static void checkFile(Project project, PsiFile file) {
        var decision = OutboundRequestGuard.getInstance(project).evaluateFile(ProjectFilePath.resolve(project, file));
        if (!decision.allowed()) throw new IllegalArgumentException(decision.reason());
    }

    private static IllegalArgumentException missingTarget() {
        return new IllegalArgumentException("找不到已绑定的方法。请把光标放到新位置，再绑定一次。");
    }
}

