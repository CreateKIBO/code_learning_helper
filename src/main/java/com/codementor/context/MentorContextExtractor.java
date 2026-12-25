package com.codementor.context;

import com.codementor.lang.SourceLanguages;
import com.codementor.review.ReviewContext;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.Nullable;

/**
 * Routes mentor extraction by file language. Java stays on {@link PsiContextExtractor} and is reached only when
 * the Java plugin is present. Python, Go, C and C++ use {@link TextContextExtractor}. This class does not import
 * optional Java PSI types.
 */
public final class MentorContextExtractor {
    private MentorContextExtractor() {}

    public static @Nullable ReviewContext extract(Project project, ContextTarget target, PsiFile psiFile) {
        if (project == null || target == null || psiFile == null) return null;
        if (isJavaFile(psiFile)) {
            if (!SourceLanguages.javaAvailable()) return null;
            return PsiContextExtractor.extract(project, target, psiFile);
        }
        return TextContextExtractor.extract(project, target, psiFile);
    }

    /** File-name check only, so a missing Java plugin never needs {@code PsiJavaFile}. */
    public static boolean isJavaFile(PsiFile psiFile) {
        if (psiFile == null) return false;
        VirtualFile virtualFile = psiFile.getVirtualFile();
        String name = virtualFile != null ? virtualFile.getName() : psiFile.getName();
        return name != null && name.regionMatches(true, name.length() - 5, ".java", 0, 5) && name.length() >= 5;
    }
}
