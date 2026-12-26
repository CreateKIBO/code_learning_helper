package com.codementor.ui;

import com.codementor.course.CourseLibraryCore;
import com.codementor.course.LessonContent;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.undo.CannotRedoException;
import javax.swing.undo.CannotUndoException;
import javax.swing.undo.UndoManager;
import java.awt.BorderLayout;
import java.awt.Point;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Self-contained notes tab for {@link CourseToolWindowPanel}: editor, undo/redo history,
 * 800 ms autosave timer, caret-preserving sync from the floating player, and alternate-versions menu.
 */
final class CourseNotesPane {

    interface Host {
        String courseId();
        String lessonId();
        @Nullable LessonContent.Snapshot content();
        void later(Runnable action);
        void setStatus(String message);
        boolean showDialog(String title, String action, JComponent component);
    }

    private final CourseLibraryCore library;
    private final Host host;
    private final JBTextArea editor = new JBTextArea();
    private final JBScrollPane scroll = new JBScrollPane(editor);
    private final JBLabel status = new JBLabel(" ");
    private final JButton versionsButton;
    private final UndoManager undo = new UndoManager();
    private final Timer autosave = new Timer(800, event -> saveNotes());
    private final JPanel root;

    private boolean applying;
    private boolean dirty;
    private long revision;

    CourseNotesPane(CourseLibraryCore library, Host host) {
        this.library = library;
        this.host = host;
        this.versionsButton = CourseToolWindowPanel.button("其他版本", this::showVersions);
        this.root = buildPanel();
    }

    JPanel component() {
        return root;
    }

    void setEditable(boolean editable) {
        editor.setEditable(editable);
    }

    void showNotes(String text, boolean editable) {
        applying = true;
        try {
            autosave.stop();
            editor.setText(text);
            editor.setCaretPosition(0);
            undo.discardAllEdits();
            dirty = false;
            status.setText(editable ? " " : "选择课节后可记笔记。");
        } finally {
            applying = false;
        }
        editor.setEditable(editable);
    }

    void updateVersionsCount(int count) {
        versionsButton.setVisible(count > 0);
        if (count > 0) versionsButton.setText("其他版本 (" + count + ")");
    }

    /**
     * Another editor (usually the floating player's notes pane, autosaving while the learner types there)
     * changed the shared notes. Keep the caret and scroll position here instead of jumping to the top on
     * every autosave. Undo history is dropped because its offsets refer to the replaced text.
     */
    void syncFromElsewhere(String text) {
        if (dirty || editor.getText().equals(text)) return;
        int caret = editor.getCaretPosition();
        Point view = scroll.getViewport().getViewPosition();
        applying = true;
        try {
            autosave.stop();
            editor.setText(text);
            editor.setCaretPosition(Math.min(caret, editor.getDocument().getLength()));
            undo.discardAllEdits();
            dirty = false;
            status.setText("已同步浮动播放器中的修改");
        } finally {
            applying = false;
        }
        scroll.getViewport().setViewPosition(view);
    }

    void flush() {
        if (dirty) saveNotes();
    }

    void dispose() {
        flush();
        autosave.stop();
        undo.discardAllEdits();
        applying = true;
        try {
            editor.setText("");
        } finally {
            applying = false;
        }
    }

    private JPanel buildPanel() {
        editor.setLineWrap(true);
        editor.setWrapStyleWord(true);
        editor.setBorder(JBUI.Borders.empty(7));
        editor.getEmptyText().setText("在这里记笔记、贴代码片段（自动保存，Ctrl+S 立即保存）");
        editor.getAccessibleContext().setAccessibleName("本集笔记");
        editor.getDocument().addUndoableEditListener(event -> {
            if (!applying) undo.addEdit(event.getEdit());
        });
        editor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { onEdited(); }

            @Override public void removeUpdate(DocumentEvent e) { onEdited(); }

            @Override public void changedUpdate(DocumentEvent e) {}
        });
        editor.registerKeyboardAction(event -> flush(),
                KeyStroke.getKeyStroke(KeyEvent.VK_S, KeyEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        editor.registerKeyboardAction(event -> {
            try {
                if (undo.canUndo()) undo.undo();
            } catch (CannotUndoException ignored) {
                // nothing to undo
            }
        }, KeyStroke.getKeyStroke(KeyEvent.VK_Z, KeyEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        editor.registerKeyboardAction(event -> {
            try {
                if (undo.canRedo()) undo.redo();
            } catch (CannotRedoException ignored) {
                // nothing to redo
            }
        }, KeyStroke.getKeyStroke(KeyEvent.VK_Y, KeyEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        autosave.setRepeats(false);
        status.setForeground(JBColor.GRAY);
        status.setFont(JBUI.Fonts.smallFont());
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.add(scroll, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout(4, 0));
        footer.setBorder(JBUI.Borders.empty(0, 2));
        footer.add(status, BorderLayout.CENTER);
        footer.add(versionsButton, BorderLayout.EAST);
        versionsButton.setVisible(false);
        panel.add(footer, BorderLayout.SOUTH);
        return panel;
    }

    private void onEdited() {
        if (applying) return;
        dirty = true;
        revision++;
        status.setText("未保存");
        autosave.restart();
    }

    private void saveNotes() {
        autosave.stop();
        String lessonKey = host.lessonId();
        if (!dirty || lessonKey.isEmpty()) return;
        String id = host.courseId();
        String text = editor.getText();
        long savedRevision = revision;
        dirty = false;
        status.setText("保存中…");
        library.updateNotes(id, lessonKey, text).whenComplete((accepted, error) -> {
            if (error != null) {
                host.later(() -> onSaved(id, lessonKey, savedRevision, error));
                return;
            }
            accepted.durable().whenComplete((saved, writeError) ->
                    host.later(() -> onSaved(id, lessonKey, savedRevision, writeError)));
        });
    }

    private void onSaved(String id, String lessonKey, long savedRevision, @Nullable Throwable error) {
        if (!id.equals(host.courseId()) || !lessonKey.equals(host.lessonId())) return;
        if (error != null) {
            Throwable cause = error.getCause() != null ? error.getCause() : error;
            dirty = true;
            status.setText(cause instanceof IllegalArgumentException ? cause.getMessage() : "保存失败，请稍后重试。");
        } else if (savedRevision == revision && !dirty) {
            status.setText("已保存");
        }
    }

    /** Conflicting notes or subtitles kept by migration: view, make current, or dismiss. */
    private void showVersions() {
        LessonContent.Snapshot snapshot = host.content();
        if (snapshot == null || snapshot.alternates().isEmpty()) return;
        String id = host.courseId();
        String lessonKey = host.lessonId();
        JPopupMenu menu = new JPopupMenu();
        for (LessonContent.AlternateView version : snapshot.alternates()) {
            String kind = version.kind() == LessonContent.Kind.NOTES ? "笔记" : "字幕";
            JMenu item = new JMenu(kind + " · " + (version.origin().isBlank() ? "未知来源" : version.origin()));
            item.add("查看").addActionListener(event -> {
                JBTextArea text = CourseToolWindowPanel.readOnlyText();
                text.setText(version.text());
                JBScrollPane viewScroll = new JBScrollPane(text);
                viewScroll.setPreferredSize(JBUI.size(560, 360));
                host.showDialog(kind + "版本：" + version.origin(), "关闭", viewScroll);
            });
            item.add("设为当前（当前内容保留为其他版本）").addActionListener(event -> {
                flush();
                library.adoptAlternate(id, lessonKey, version.kind(), version.origin(), version.text())
                        .whenComplete((accepted, error) -> host.later(() -> {
                            if (error != null) host.setStatus("未能切换版本，请重试。");
                            else if (id.equals(host.courseId()) && lessonKey.equals(host.lessonId())) {
                                showNotes(accepted.snapshot().notes(), true);
                            }
                        }));
            });
            item.add("忽略这个版本").addActionListener(event ->
                    library.dismissAlternate(id, lessonKey, version.kind(), version.origin(), version.text()));
            menu.add(item);
        }
        menu.show(versionsButton, 0, versionsButton.getHeight());
    }
}
