package com.codementor.action;

import com.codementor.settings.CodeMentorSettings;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.EditorFactoryListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 记录每个打开的 Java 文档最后一次真实编辑的位置。
 *
 * <p>保存触发会消费这个位置，并据此定位被修改的方法；如果没有可靠位置则跳过，
 * 避免把已经移走的光标所在方法误当成本次修改目标。
 *
 * <p>性能约束：仅监听 Java 文件，且未开启保存触发时在按键回调中直接短路，
 * 避免给控制台、搜索框、非 Java 编辑器挂监听或在每次击键时分配 UserData。
 */
public final class LastEditTracker implements EditorFactoryListener, Disposable {

    private static final Key<Integer> EDITOR_COUNT =
            Key.create("CodeMentor.openEditorCount");
    private static final Key<LastEdit> LAST_EDIT =
            Key.create("CodeMentor.lastEdit");
    private final Set<Document> trackedDocuments = ConcurrentHashMap.newKeySet();

    private final DocumentListener documentListener = new DocumentListener() {
        @Override
        public void documentChanged(@NotNull DocumentEvent event) {
            if (!isSaveReviewActive()) return;
            Document document = event.getDocument();
            document.putUserData(
                    LAST_EDIT,
                    new LastEdit(event.getOffset(), document.getModificationStamp()));
        }
    };

    @Override
    public void editorCreated(@NotNull EditorFactoryEvent event) {
        Document document = event.getEditor().getDocument();
        int editorCount = editorCount(document);
        if (editorCount == 0) {
            if (!isJavaDocument(document)) return;
            document.addDocumentListener(documentListener, this);
            trackedDocuments.add(document);
        }
        document.putUserData(EDITOR_COUNT, editorCount + 1);
    }

    @Override
    public void editorReleased(@NotNull EditorFactoryEvent event) {
        Document document = event.getEditor().getDocument();
        int current = editorCount(document);
        if (current <= 0) return;
        int remaining = current - 1;
        if (remaining == 0) {
            document.removeDocumentListener(documentListener);
            document.putUserData(EDITOR_COUNT, null);
            document.putUserData(LAST_EDIT, null);
            trackedDocuments.remove(document);
        } else {
            document.putUserData(EDITOR_COUNT, remaining);
        }
    }

    private static boolean isJavaDocument(Document document) {
        if (ApplicationManager.getApplication() == null) return true;
        VirtualFile file = FileDocumentManager.getInstance().getFile(document);
        return file != null && "java".equalsIgnoreCase(file.getExtension());
    }

    private static boolean isSaveReviewActive() {
        if (ApplicationManager.getApplication() == null) return true;
        CodeMentorSettings settings = CodeMentorSettings.getInstance();
        return settings != null && settings.isReviewEnabled() && settings.isSaveReviewEnabled();
    }

    /**
     * 消费与指定文档版本匹配的最后编辑位置。
     *
     * @return offset；没有可靠记录时返回 -1。
     */
    public static int consumeLastEditOffset(Document document, long expectedStamp) {
        LastEdit edit = document.getUserData(LAST_EDIT);
        if (edit == null || edit.documentStamp != expectedStamp) {
            return -1;
        }
        document.putUserData(LAST_EDIT, null);
        return edit.offset;
    }

    private static int editorCount(Document document) {
        Integer count = document.getUserData(EDITOR_COUNT);
        return count == null ? 0 : count;
    }

    @Override
    public void dispose() {
        for (Document document : trackedDocuments) {
            document.removeDocumentListener(documentListener);
            document.putUserData(EDITOR_COUNT, null);
            document.putUserData(LAST_EDIT, null);
        }
        trackedDocuments.clear();
    }

    private record LastEdit(int offset, long documentStamp) {}
}
