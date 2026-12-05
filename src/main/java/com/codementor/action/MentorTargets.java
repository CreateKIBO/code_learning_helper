package com.codementor.action;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.Nullable;

/** Whether the code-mentor actions can start from the given editor; shared by the actions and the sidebar. */
public final class MentorTargets {
    private MentorTargets() {}

    /** Null when a review, explanation or question can start; otherwise what the learner should do. */
    public static @Nullable String whyUnavailable(@Nullable Editor editor, @Nullable VirtualFile file) {
        if (editor == null || editor.isDisposed() || file == null) {
            return "请先在编辑器中打开一个 Java 文件，并把光标放在要分析的方法里（或选中一段代码）。";
        }
        if (!"java".equalsIgnoreCase(file.getExtension())) {
            return "代码导师目前只分析 Java 文件，当前编辑器是「" + file.getName() + "」。请切换到一个 .java 文件。";
        }
        return null;
    }
}
