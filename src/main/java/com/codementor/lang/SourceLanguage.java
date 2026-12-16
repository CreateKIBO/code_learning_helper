package com.codementor.lang;

import com.codementor.context.ContextTarget;
import com.codementor.course.CoursePracticeTarget.Capture;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.Nullable;

/**
 * Source code a follow-along question can carry from the editor: recognise the file, then take the selection or
 * the function around the caret. Java ({@link JavaSourceLanguage}), Python ({@link PythonSourceLanguage}) and Go, C and
 * C++ ({@link CodeSourceLanguage}) implement it and are registered in {@link SourceLanguages}.
 *
 * <p>Implementations are called inside a read action. Practice binding and assessment are not part of this
 * interface: they stay Java-only ({@link JavaSourceLanguage}).
 */
public interface SourceLanguage {
    /**
     * The {@code fileKind} of the captures: empty for Java, whose context is sent as {@code java_context} exactly as
     * before, otherwise a label such as {@link SourceLanguages#PYTHON} or {@link SourceLanguages#CPP}.
     */
    String kind();

    /** The Markdown fence language for code put into notes, e.g. {@code java} or {@code python}. */
    String fence();

    boolean accepts(PsiFile file);

    /**
     * The selection, or without one the function around the caret, of a file this language {@link #accepts}.
     * {@code null} attaches nothing. Throws {@link IllegalArgumentException} with a message for the learner when
     * the file is excluded from sending.
     */
    @Nullable Capture capture(Project project, ContextTarget target, PsiFile file);

    /** The name of the function or method at {@code offset}, or {@code null}. */
    @Nullable String functionAt(PsiFile file, Document document, int offset);
}
