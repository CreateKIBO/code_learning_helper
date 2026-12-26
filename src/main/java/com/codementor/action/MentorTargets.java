package com.codementor.action;

import com.codementor.lang.CodeSourceLanguage;
import com.codementor.lang.PythonSourceLanguage;
import com.codementor.lang.SourceLanguages;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.Nullable;

/** Whether the code-mentor actions can start from the given editor; shared by the actions and the sidebar. */
public final class MentorTargets {
    private MentorTargets() {}

    /** Null when a review, explanation or question can start; otherwise what the learner should do. */
    public static @Nullable String whyUnavailable(@Nullable Editor editor, @Nullable VirtualFile file) {
        if (editor == null || editor.isDisposed() || file == null) {
            return "请先在编辑器中打开一个可分析的源文件，并把光标放在要分析的函数里（或选中一段代码）。"
                    + supportedHint();
        }
        if (accepted(file.getName(), SourceLanguages.javaAvailable())) return null;
        if (isJavaFileName(file.getName()) && !SourceLanguages.javaAvailable()) {
            return "当前 IDE 没有 Java 支持，无法分析「" + file.getName() + "」。请切换到 Python、Go 或 C/C++ 文件。";
        }
        return "代码导师目前分析 " + supportedLanguages() + " 文件，当前编辑器是「" + file.getName()
                + "」。请切换到受支持的源文件。";
    }

    /** File-name check used by tests and by {@link #whyUnavailable}. */
    static boolean accepted(@Nullable String fileName, boolean javaAvailable) {
        if (fileName == null || fileName.isBlank()) return false;
        if (isJavaFileName(fileName)) return javaAvailable;
        if (PythonSourceLanguage.isPythonFileName(fileName)) return true;
        return CodeSourceLanguage.languageOf(fileName) != null;
    }

    private static boolean isJavaFileName(String fileName) {
        return fileName.regionMatches(true, fileName.length() - 5, ".java", 0, 5) && fileName.length() >= 5;
    }

    private static String supportedLanguages() {
        return SourceLanguages.javaAvailable() ? "Java、Python、Go 和 C/C++" : "Python、Go 和 C/C++";
    }

    private static String supportedHint() {
        return SourceLanguages.javaAvailable()
                ? "支持 Java、Python、Go 和 C/C++。"
                : "支持 Python、Go 和 C/C++。";
    }
}
