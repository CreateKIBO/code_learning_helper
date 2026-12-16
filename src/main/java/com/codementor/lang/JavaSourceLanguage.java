package com.codementor.lang;

import com.codementor.context.ContextTarget;
import com.codementor.context.PsiContextExtractor;
import com.codementor.course.CoursePracticeTarget;
import com.codementor.course.CoursePracticeTarget.Capture;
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
import org.jetbrains.annotations.Nullable;

/**
 * Java captures and practice methods, unchanged from before the language split. This is the only course-side class
 * that uses Java PSI; it is reached through {@link SourceLanguages} only when {@link SourceLanguages#javaAvailable()}.
 */
public final class JavaSourceLanguage implements SourceLanguage {
    static final JavaSourceLanguage INSTANCE = new JavaSourceLanguage();

    private JavaSourceLanguage() {}

    @Override
    public String kind() {
        return "";
    }

    @Override
    public String fence() {
        return "java";
    }

    @Override
    public boolean accepts(PsiFile file) {
        return file instanceof PsiJavaFile;
    }

    /** The selection, or the method around the caret; {@code null} when neither is found. */
    @Override
    public @Nullable Capture capture(Project project, ContextTarget target, PsiFile file) {
        CoursePracticeTarget.checkAllowed(project, file);
        ReviewContext context = PsiContextExtractor.extract(project, target, file);
        return context == null ? null : new Capture(file.getVirtualFile(), target.document(), context);
    }

    /** The method around the caret (ignoring the selection), for practice binding. */
    public Capture method(Project project, ContextTarget target, @Nullable PsiFile file) {
        if (!accepts(file)) throw new IllegalArgumentException("请先在编辑器中打开 Java 文件。");
        CoursePracticeTarget.checkAllowed(project, file);
        ContextTarget caret = new ContextTarget(target.document(), 0, 0, target.caretOffset(), target.caretOffset());
        ReviewContext context = PsiContextExtractor.extract(project, caret, file);
        if (context == null) throw new IllegalArgumentException("请把光标放在要绑定的 Java 方法中。");
        return new Capture(file.getVirtualFile(), target.document(), context);
    }

    /** The bound method found again by its file and signature. */
    public Capture resolve(Project project, String relativePath, String methodIdentity) {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        VirtualFile virtualFile = root == null ? null : root.findFileByRelativePath(relativePath);
        PsiFile file = virtualFile == null ? null : PsiManager.getInstance(project).findFile(virtualFile);
        if (!(file instanceof PsiJavaFile)) throw CoursePracticeTarget.missingTarget();
        CoursePracticeTarget.checkAllowed(project, file);
        Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        if (document == null) throw CoursePracticeTarget.missingTarget();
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
        throw CoursePracticeTarget.missingTarget();
    }

    @Override
    public @Nullable String functionAt(PsiFile file, Document document, int offset) {
        PsiMethod method = PsiTreeUtil.getParentOfType(file.findElementAt(offset), PsiMethod.class, false);
        return method == null ? null : method.getName();
    }
}
