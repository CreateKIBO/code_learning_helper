package com.codementor.player;

import com.codementor.course.BilibiliCourseSource;
import com.codementor.course.LessonContent;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Notes for the lesson shown in the floating player. SWT thread only.
 *
 * <p>Edits are autosaved about 800 ms after typing stops. "已保存" appears only after the library reports
 * that the file was replaced for that exact edit revision. Late results for another lesson are ignored.
 */
final class SwtNotesPane {
    private static final long BURST_GAP_MS = 2_000;

    private final Display display;
    private final CoursePlayerHost.Callbacks callbacks;
    private final Consumer<Runnable> edt;
    private final Consumer<Boolean> pauseToggled;
    private final Composite root;
    private final Label status;
    private final Button pauseWhileNotes;
    private final CTabFolder tabs;
    private final StyledText notes;
    private final StyledText subtitles;
    private final CTabItem versionsTab;
    private final Combo versions;
    private final StyledText versionPreview;
    private final Map<String, NotesUndoHistory> histories = new HashMap<>();
    private final Runnable autosave = this::flushPending;
    private List<LessonContent.AlternateView> alternates = List.of();
    private Color link;

    private String courseId;
    private String lessonId;
    private String lessonTitle = "";
    private boolean loaded;
    private boolean applying;
    private boolean dirty;
    private long editRevision;
    private long lastEditAt;

    SwtNotesPane(Composite parent, CoursePlayerHost.Callbacks callbacks, Consumer<Runnable> edt,
                 Consumer<Boolean> pauseToggled, boolean pauseInitially) {
        this.display = parent.getDisplay();
        this.callbacks = callbacks;
        this.edt = edt;
        this.pauseToggled = pauseToggled;
        root = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 6;
        layout.marginHeight = 4;
        layout.verticalSpacing = 4;
        root.setLayout(layout);

        Composite actions = new Composite(root, SWT.NONE);
        GridLayout row = new GridLayout(4, false);
        row.marginWidth = 0;
        row.marginHeight = 0;
        actions.setLayout(row);
        actions.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        button(actions, "+ 时间点", "在光标处插入当前播放时间", () -> {
            if (ready() && !composing()) edt.accept(() -> callbacks.requestTimestamp(courseId, lessonId));
        });
        button(actions, "+ 选中代码", "插入最近使用的 IDEA 编辑器中的选区", () -> {
            if (ready() && !composing()) edt.accept(() -> callbacks.requestSelectedCode(courseId, lessonId));
        });
        button(actions, "在 IDEA 打开", "在编辑器中打开本集笔记的只读 Markdown 快照", () -> {
            if (!ready()) return;
            String id = courseId;
            String lesson = lessonId;
            String title = lessonTitle;
            String text = currentText();
            edt.accept(() -> callbacks.openNotesInIde(id, lesson, title, text));
        });
        pauseWhileNotes = new Button(actions, SWT.CHECK);
        pauseWhileNotes.setText("记笔记时暂停");
        pauseWhileNotes.setSelection(pauseInitially);
        pauseWhileNotes.addListener(SWT.Selection, event -> pauseToggled.accept(pauseWhileNotes.getSelection()));

        status = new Label(root, SWT.WRAP);
        status.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        tabs = new CTabFolder(root, SWT.BORDER | SWT.FLAT);
        tabs.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        notes = new StyledText(tabs, SWT.MULTI | SWT.V_SCROLL | SWT.WRAP);
        notes.setWordWrap(true);
        notes.setMargins(6, 6, 6, 6);
        notes.setTextLimit(BilibiliCourseSource.MAX_MATERIAL_CHARS);
        notes.setToolTipText("Ctrl+单击 [mm:ss] 跳到该时间；Ctrl+Z 撤销，Ctrl+Y 重做");
        CTabItem notesTab = new CTabItem(tabs, SWT.NONE);
        notesTab.setText("笔记");
        notesTab.setControl(notes);
        subtitles = new StyledText(tabs, SWT.MULTI | SWT.V_SCROLL | SWT.WRAP | SWT.READ_ONLY);
        subtitles.setWordWrap(true);
        subtitles.setMargins(6, 6, 6, 6);
        CTabItem subtitlesTab = new CTabItem(tabs, SWT.NONE);
        subtitlesTab.setText("字幕");
        subtitlesTab.setControl(subtitles);
        Composite versionPanel = new Composite(tabs, SWT.NONE);
        versionPanel.setLayout(new GridLayout(3, false));
        versions = new Combo(versionPanel, SWT.READ_ONLY | SWT.DROP_DOWN);
        versions.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        versions.addListener(SWT.Selection, event -> showVersion());
        button(versionPanel, "设为当前", "用这个版本替换当前内容，当前内容会作为其他版本保留", () -> versionAction(true));
        button(versionPanel, "忽略", "不再显示这个版本", () -> versionAction(false));
        versionPreview = new StyledText(versionPanel, SWT.MULTI | SWT.V_SCROLL | SWT.WRAP | SWT.READ_ONLY | SWT.BORDER);
        versionPreview.setWordWrap(true);
        versionPreview.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
        versionsTab = new CTabItem(tabs, SWT.NONE);
        versionsTab.setText("其他版本");
        versionsTab.setControl(versionPanel);
        tabs.setSelection(0);

        notes.addLineStyleListener(event -> {
            // Styling only: never touches the document, the caret or an active IME composition.
            List<StyleRange> ranges = new ArrayList<>();
            for (Timestamps.Match match : Timestamps.find(event.lineText)) {
                StyleRange range = new StyleRange(event.lineOffset + match.start(), match.end() - match.start(), link, null);
                range.underline = true;
                ranges.add(range);
            }
            event.styles = ranges.toArray(StyleRange[]::new);
        });
        notes.addExtendedModifyListener(event -> {
            if (applying || !ready()) return;
            String inserted = notes.getTextRange(event.start, event.length);
            history().record(event.start, event.replacedText, inserted, System.currentTimeMillis());
            edited();
        });
        notes.addVerifyKeyListener(event -> {
            if ((event.stateMask & SWT.MOD1) == 0 || composing()) return;
            int key = Character.toLowerCase(event.keyCode);
            boolean shift = (event.stateMask & SWT.SHIFT) != 0;
            if (key == 'z' && !shift) {
                apply(history().undo());
                event.doit = false;
            } else if (key == 'y' || key == 'z') {
                apply(history().redo());
                event.doit = false;
            }
        });
        notes.addListener(SWT.MouseDown, event -> {
            if (event.button != 1 || (event.stateMask & SWT.MOD1) == 0 || !ready()) return;
            int offset;
            try {
                offset = notes.getOffsetAtPoint(new Point(event.x, event.y));
            } catch (IllegalArgumentException outside) {
                return;
            }
            if (offset < 0) return;
            int seconds = Timestamps.at(notes.getText(), offset);
            if (seconds < 0) return;
            String id = courseId;
            String lesson = lessonId;
            edt.accept(() -> callbacks.seekNotesTimestamp(id, lesson, seconds));
        });
        setEnabled(false);
        setStatus("");
    }

    Composite control() { return root; }

    private String currentText() {
        return notes.getText();
    }

    void applyTheme(Color background, Color foreground, Color editorBackground, Color editorForeground, Color linkColor) {
        link = linkColor;
        for (var control : new org.eclipse.swt.widgets.Control[]{root, status, pauseWhileNotes, tabs}) {
            control.setBackground(background);
            control.setForeground(foreground);
        }
        for (StyledText text : new StyledText[]{notes, subtitles, versionPreview}) {
            text.setBackground(editorBackground);
            text.setForeground(editorForeground);
        }
        notes.redraw();
    }

    void setPauseWhileNotes(boolean value) {
        if (!pauseWhileNotes.isDisposed()) pauseWhileNotes.setSelection(value);
    }

    /** Switches the pane to another lesson after handing over unsaved text for the previous one. */
    void showLesson(String nextCourse, String nextLesson, String title) {
        if (nextLesson == null || nextLesson.isEmpty()) return;
        if (nextCourse.equals(courseId) && nextLesson.equals(lessonId)) {
            lessonTitle = title;
            return;
        }
        flushPending();
        courseId = nextCourse;
        lessonId = nextLesson;
        lessonTitle = title;
        loaded = false;
        dirty = false;
        replaceText(notes, "");
        replaceText(subtitles, "");
        updateVersions(List.of());
        setEnabled(false);
        setStatus("正在读取本集笔记…");
    }

    void applyContent(LessonContent.Snapshot snapshot) {
        if (!snapshot.courseId().equals(courseId) || !snapshot.lessonId().equals(lessonId)) return;
        if (!subtitles.getText().equals(snapshot.subtitles())) replaceText(subtitles, snapshot.subtitles());
        updateVersions(snapshot.alternates());
        if (!loaded) {
            loaded = true;
            replaceText(notes, snapshot.notes());
            histories.computeIfAbsent(key(), k -> new NotesUndoHistory());
            setEnabled(true);
            setStatus(snapshot.notes().isEmpty() ? "开始记录本集笔记；输入后会自动保存。" : "");
            return;
        }
        // Another editor changed the shared notes. Local unsaved typing wins and is saved next.
        if (dirty || composing() || notes.getText().equals(snapshot.notes())) return;
        int caret = notes.getCaretOffset();
        int top = notes.getTopIndex();
        replaceText(notes, snapshot.notes());
        notes.setCaretOffset(Math.min(caret, notes.getCharCount()));
        notes.setTopIndex(top);
        history().clear();
        setStatus("已同步其他窗口中的修改。");
    }

    void saved(String course, String lesson, long revision, String failure) {
        if (!course.equals(courseId) || !lesson.equals(lessonId)) return;
        if (failure != null) {
            dirty = true;
            setStatus("保存失败：" + failure);
        } else if (revision == editRevision && !dirty) {
            setStatus("已保存");
        }
    }

    void insert(String course, String lesson, String text) {
        if (!course.equals(courseId) || !lesson.equals(lessonId) || !ready()) return;
        if (composing()) {
            setStatus("请先完成输入法输入。");
            return;
        }
        if (notes.getCharCount() + text.length() > BilibiliCourseSource.MAX_MATERIAL_CHARS) {
            setStatus("笔记最多 " + BilibiliCourseSource.MAX_MATERIAL_CHARS + " 字，未插入。");
            return;
        }
        int caret = notes.getCaretOffset();
        notes.insert(text);
        notes.setCaretOffset(caret + text.length());
        notes.setFocus();
    }

    void message(String course, String lesson, String text) {
        if (course.equals(courseId) && lesson.equals(lessonId)) setStatus(text);
    }

    /** Hands unsaved text to the EDT immediately (lesson switch, close, or a tutor request). */
    void flushPending() {
        display.timerExec(-1, autosave);
        if (!dirty || courseId == null || lessonId == null || notes.isDisposed()) return;
        dirty = false;
        String course = courseId;
        String lesson = lessonId;
        String text = notes.getText();
        long revision = editRevision;
        setStatus("保存中…");
        edt.accept(() -> callbacks.notesEdited(course, lesson, text, revision));
    }

    void focusNotes() {
        if (!notes.isDisposed()) notes.setFocus();
    }

    private void edited() {
        long now = System.currentTimeMillis();
        dirty = true;
        editRevision++;
        setStatus("未保存");
        if (now - lastEditAt > BURST_GAP_MS) edt.accept(callbacks::pauseForNotes);
        lastEditAt = now;
        display.timerExec(800, autosave);
    }

    private void apply(NotesUndoHistory.Change change) {
        if (change == null) return;
        // Not recorded as a new edit, so redo stays available; still autosaved like typing.
        applying = true;
        try {
            notes.replaceTextRange(change.start(), change.length(), change.text());
        } finally {
            applying = false;
        }
        notes.setCaretOffset(Math.min(change.caret(), notes.getCharCount()));
        notes.showSelection();
        edited();
    }

    private NotesUndoHistory history() {
        return histories.computeIfAbsent(key(), k -> new NotesUndoHistory());
    }

    private String key() {
        return courseId + "\u0000" + lessonId;
    }

    private void replaceText(StyledText target, String text) {
        applying = true;
        try {
            target.setText(text);
        } finally {
            applying = false;
        }
    }

    private boolean ready() {
        return loaded && courseId != null && lessonId != null && !notes.isDisposed();
    }

    private boolean composing() {
        var ime = notes.getIME();
        return ime != null && ime.getCompositionOffset() >= 0;
    }

    private void setEnabled(boolean enabled) {
        notes.setEditable(enabled);
        notes.setEnabled(enabled);
    }

    private void setStatus(String text) {
        if (status.isDisposed()) return;
        status.setText(text == null ? "" : text);
        root.layout(true);
    }

    private void updateVersions(List<LessonContent.AlternateView> items) {
        alternates = items;
        versions.removeAll();
        for (LessonContent.AlternateView item : items) {
            String kind = item.kind() == LessonContent.Kind.NOTES ? "笔记" : "字幕";
            versions.add(kind + " · " + (item.origin().isBlank() ? "未知来源" : item.origin()));
        }
        versionsTab.setText(items.isEmpty() ? "其他版本" : "其他版本 (" + items.size() + ")");
        if (!items.isEmpty()) {
            versions.select(0);
        }
        showVersion();
    }

    private void showVersion() {
        int index = versions.getSelectionIndex();
        versionPreview.setText(index >= 0 && index < alternates.size() ? alternates.get(index).text() : "没有其他版本。");
    }

    private void versionAction(boolean adopt) {
        int index = versions.getSelectionIndex();
        if (index < 0 || index >= alternates.size() || !ready()) return;
        if (adopt && dirty) flushPending();
        LessonContent.AlternateView chosen = alternates.get(index);
        String course = courseId;
        String lesson = lessonId;
        if (adopt) loaded = false; // reload the adopted text instead of keeping the editor copy
        edt.accept(() -> {
            if (adopt) callbacks.adoptVersion(course, lesson, chosen);
            else callbacks.dismissVersion(course, lesson, chosen);
        });
    }

    private static Button button(Composite parent, String text, String tooltip, Runnable action) {
        Button button = new Button(parent, SWT.PUSH | SWT.FLAT);
        button.setText(text);
        button.setToolTipText(tooltip);
        button.addListener(SWT.Selection, event -> action.run());
        return button;
    }
}
