package com.codementor.action;

import com.codementor.CodeMentorService;
import com.codementor.settings.CodeMentorSettings;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.EditorFactoryListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 记录每个打开的 Java 文档最后一次真实编辑的位置。
 *
 * <p>保存触发会消费这个位置，并据此定位被修改的方法；如果没有可靠位置则跳过，
 * 避免把已经移走的光标所在方法误当成本次修改目标。
 *
 * <p>性能与内存约束：仅监听 Java 文件，且未开启保存触发时在按键回调中直接短路；
 * 每个文档使用独立子 {@link Disposable} 挂载在应用级服务上，编辑器关闭时立即
 * {@link Disposer#dispose(Disposable)}，避免已关闭的 {@link Document} 长期滞留在 Disposer 树中。
 */
public final class LastEditTracker implements EditorFactoryListener, Disposable {

    private static final Key<LastEdit> LAST_EDIT =
            Key.create("CodeMentor.lastEdit");
    private final Map<Document, TrackedDocument> trackedDocuments = new HashMap<>();
    private final Disposable parentOverride;

    public LastEditTracker() {
        this(null);
    }

    LastEditTracker(Disposable parentOverride) {
        this.parentOverride = parentOverride;
    }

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
        synchronized (trackedDocuments) {
            TrackedDocument existing = trackedDocuments.get(document);
            if (existing != null) {
                existing.editorCount++;
                return;
            }
            if (!isJavaDocument(document)) return;
            Disposable registration = Disposer.newDisposable("CodeMentor.LastEditTracker");
            Disposable parent = parentDisposable();
            if (parent != null) {
                Disposer.register(parent, registration);
            }
            document.addDocumentListener(documentListener, registration);
            trackedDocuments.put(document, new TrackedDocument(registration));
        }
    }

    @Override
    public void editorReleased(@NotNull EditorFactoryEvent event) {
        Document document = event.getEditor().getDocument();
        Disposable toDispose = null;
        synchronized (trackedDocuments) {
            TrackedDocument existing = trackedDocuments.get(document);
            if (existing == null) return;
            existing.editorCount--;
            if (existing.editorCount <= 0) {
                trackedDocuments.remove(document);
                toDispose = existing.registration;
                document.putUserData(LAST_EDIT, null);
            }
        }
        if (toDispose != null) {
            Disposer.dispose(toDispose);
        }
    }

    private Disposable parentDisposable() {
        if (parentOverride != null) return parentOverride;
        if (ApplicationManager.getApplication() == null) return null;
        return CodeMentorService.getInstance();
    }

    int trackedCountForTests() {
        synchronized (trackedDocuments) {
            return trackedDocuments.size();
        }
    }

    Disposable registrationForTests(Document document) {
        synchronized (trackedDocuments) {
            TrackedDocument tracked = trackedDocuments.get(document);
            return tracked == null ? null : tracked.registration;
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

    @Override
    public void dispose() {
        List<Map.Entry<Document, TrackedDocument>> entries;
        synchronized (trackedDocuments) {
            entries = new ArrayList<>(trackedDocuments.entrySet());
            trackedDocuments.clear();
        }
        for (Map.Entry<Document, TrackedDocument> entry : entries) {
            Disposer.dispose(entry.getValue().registration);
            entry.getKey().putUserData(LAST_EDIT, null);
        }
    }

    private static final class TrackedDocument {
        final Disposable registration;
        int editorCount = 1;

        TrackedDocument(Disposable registration) {
            this.registration = registration;
        }
    }

    private record LastEdit(int offset, long documentStamp) {}
}
