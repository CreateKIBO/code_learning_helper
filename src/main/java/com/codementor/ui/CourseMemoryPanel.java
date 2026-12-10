package com.codementor.ui;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.CourseQuestionMemory;
import com.codementor.course.CourseQuestionMemory.EntryView;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The 「记忆」 tab: one course's question memory. Every question asked in the course's 「问答」, across all of
 * its lessons, with repeats merged and counted; repeated ones are marked as needing more practice.
 */
final class CourseMemoryPanel extends JPanel {
    private final CourseLibraryCore library;
    private final CollectionListModel<EntryView> model = new CollectionListModel<>();
    private final JBList<EntryView> list = new JBList<>(model) {
        @Override
        public boolean getScrollableTracksViewportWidth() {
            // Long questions are shortened in the row and shown whole in the tooltip, never scrolled sideways.
            return true;
        }

        @Override
        public String getToolTipText(MouseEvent event) {
            int index = locationToIndex(event.getPoint());
            if (index < 0 || !getCellBounds(index, index).contains(event.getPoint())) return null;
            return tooltip(model.getElementAt(index));
        }
    };
    private final JBLabel summary = new JBLabel(" ");
    private final JButton rebuild = new JButton("重新整理");
    private final CourseLibraryCore.Listener listener = new CourseLibraryCore.Listener() {
        @Override
        public void memoryChanged(String changed) {
            if (!disposed && changed.equals(courseId())) showMemory();
        }
    };

    private @Nullable CourseView course;
    private CourseQuestionMemory.View rendered;
    private CourseView renderedCourse;
    private String loadingCourseId = "";
    private String failedCourseId = "";
    private boolean disposed;

    CourseMemoryPanel(CourseLibraryCore library) {
        super(new BorderLayout(0, JBUI.scale(4)));
        this.library = library;
        JPanel top = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        top.setBorder(BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(4, 2)));
        summary.setFont(JBUI.Fonts.smallFont());
        summary.setForeground(JBColor.GRAY);
        top.add(summary, BorderLayout.CENTER);
        rebuild.setToolTipText("按这门课所有课节的问答重新归纳");
        rebuild.addActionListener(event -> rebuild());
        top.add(rebuild, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new EntryRenderer());
        list.getAccessibleContext().setAccessibleName("这门课的提问记忆");
        JBScrollPane scroll = new JBScrollPane(list);
        scroll.setBorder(JBUI.Borders.empty());
        add(scroll, BorderLayout.CENTER);
        library.addListener(listener);
        showMemory();
    }

    /** Called on every panel refresh; does nothing unless the course or its memory changed. */
    void showCourse(@Nullable CourseView view) {
        // A failed read is retried when the course changes or through 「重新整理」, not on every autosave refresh.
        if (disposed || Objects.equals(view, course)) return;
        boolean sameCourse = view != null && course != null && view.id().equals(course.id());
        course = view;
        if (sameCourse && (rendered != null || loadingCourseId.equals(view.id()) || failedCourseId.equals(view.id()))) {
            // Same course, new progress or names: the memory itself arrives through the listener.
            if (rendered != null && !sameLessonNames(view, renderedCourse)) {
                renderedCourse = view;
                list.repaint();
            }
            return;
        }
        showMemory();
    }

    private String courseId() {
        return course == null ? "" : course.id();
    }

    private void showMemory() {
        if (course == null) {
            render(null, "添加课程后，这里会整理这门课所有课节里问过的问题。");
            return;
        }
        CourseQuestionMemory.View memory = library.cachedQuestionMemory(course.id());
        if (memory != null) {
            render(memory, null);
            return;
        }
        if (loadingCourseId.equals(course.id())) return;
        render(null, "正在整理这门课的提问…");
        load(library.questionMemory(course.id()), course.id());
    }

    private void rebuild() {
        if (course == null || !loadingCourseId.isEmpty()) return;
        failedCourseId = "";
        load(library.rebuildQuestionMemory(course.id()), course.id());
    }

    private void load(java.util.concurrent.CompletableFuture<CourseQuestionMemory.View> future, String id) {
        loadingCourseId = id;
        rebuild.setEnabled(false);
        future.whenComplete((memory, error) -> ApplicationManager.getApplication().invokeLater(() -> {
            if (loadingCourseId.equals(id)) loadingCourseId = "";
            rebuild.setEnabled(course != null && loadingCourseId.isEmpty());
            if (!id.equals(courseId())) {
                showMemory();
            } else if (error != null) {
                failedCourseId = id;
                render(null, "这门课的提问记忆暂时读不出来，可以点「重新整理」再试。");
            } else {
                failedCourseId = "";
                render(memory, null);
            }
        }, ModalityState.any(), ignored -> disposed));
    }

    private void render(@Nullable CourseQuestionMemory.View memory, @Nullable String empty) {
        rebuild.setEnabled(course != null && loadingCourseId.isEmpty());
        // Playback progress changes the course view every few seconds; only lesson names matter here.
        boolean unchanged = memory != null && memory.equals(rendered) && sameLessonNames(course, renderedCourse);
        rendered = memory;
        renderedCourse = course;
        if (unchanged) return;
        model.replaceAll(memory == null ? List.of() : memory.entries());
        if (memory == null) {
            summary.setText(" ");
            list.getEmptyText().setText(empty == null ? "" : empty);
            return;
        }
        list.getEmptyText().setText("这门课还没有提问。在「问答」里问过的问题会整理到这里。");
        summary.setText(memory.entries().isEmpty() ? "同一门课里重复问到的问题会合并计数。"
                : memory.entries().size() + " 个问题 · 共问过 " + memory.askedCount() + " 次 · "
                + memory.practiceCount() + " 个需要多练习");
    }

    private static boolean sameLessonNames(@Nullable CourseView a, @Nullable CourseView b) {
        if (a == null || b == null) return a == b;
        if (a.lessons().size() != b.lessons().size()) return false;
        for (int i = 0; i < a.lessons().size(); i++) {
            if (!a.lessons().get(i).id().equals(b.lessons().get(i).id())
                    || !Objects.equals(a.lessons().get(i).title(), b.lessons().get(i).title())) return false;
        }
        return true;
    }

    private List<String> lessonLabels(EntryView entry, int limit) {
        List<String> labels = new ArrayList<>();
        List<String> ids = entry.lessonIds();
        for (int i = ids.size() - 1; i >= 0 && labels.size() < limit; i--) {
            String label = CourseQuestionMemory.lessonLabel(renderedCourse, ids.get(i));
            if (label != null) labels.add(label);
        }
        return labels;
    }

    private String tooltip(EntryView entry) {
        StringBuilder html = new StringBuilder("<html><body style='width:320px'>")
                .append(StringUtil.escapeXmlEntities(entry.question()))
                .append("<br><br>问过 ").append(entry.count()).append(" 次");
        if (entry.needsPractice()) html.append(" · 需要多练习");
        List<String> lessons = lessonLabels(entry, CourseQuestionMemory.MAX_ENTRIES);
        if (!lessons.isEmpty()) {
            html.append("<br>涉及：").append(StringUtil.escapeXmlEntities(String.join("、", lessons)));
        }
        return html.append("</body></html>").toString();
    }

    void dispose() {
        disposed = true;
        library.removeListener(listener);
        model.removeAll();
        rendered = null;
        renderedCourse = null;
        course = null;
    }

    /** Question on the first line; 「需要多练习」, the count and the lessons on the second. */
    private final class EntryRenderer implements ListCellRenderer<EntryView> {
        private final JPanel row = new JPanel(new BorderLayout(JBUI.scale(6), JBUI.scale(2)));
        private final JBLabel question = new JBLabel();
        private final JBLabel badge = new JBLabel("需要多练习");
        private final JBLabel meta = new JBLabel();

        EntryRenderer() {
            row.setBorder(BorderFactory.createCompoundBorder(
                    JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(6, 4)));
            badge.setFont(JBUI.Fonts.smallFont());
            badge.setForeground(MentorUi.ACCENT);
            meta.setFont(JBUI.Fonts.smallFont());
            // Learner text is shown as typed, never interpreted as Swing HTML.
            question.putClientProperty("html.disable", Boolean.TRUE);
            meta.putClientProperty("html.disable", Boolean.TRUE);
            JPanel second = new JPanel(new BorderLayout(JBUI.scale(6), 0));
            second.setOpaque(false);
            second.add(badge, BorderLayout.WEST);
            second.add(meta, BorderLayout.CENTER);
            row.add(question, BorderLayout.NORTH);
            row.add(second, BorderLayout.SOUTH);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends EntryView> owner, EntryView entry, int index,
                                                      boolean selected, boolean focused) {
            row.setBackground(UIUtil.getListBackground(selected, focused));
            question.setForeground(UIUtil.getListForeground(selected, focused));
            meta.setForeground(selected ? UIUtil.getListForeground(true, focused) : JBColor.GRAY);
            question.setText(entry.question().replaceAll("\\s+", " "));
            badge.setVisible(entry.needsPractice());
            List<String> lessons = lessonLabels(entry, 3);
            int more = entry.lessonIds().size() - lessons.size();
            meta.setText("问过 " + entry.count() + " 次"
                    + (lessons.isEmpty() ? "" : " · " + String.join("、", lessons) + (more > 0 ? " 等" : "")));
            row.getAccessibleContext().setAccessibleName(question.getText() + "，" + meta.getText()
                    + (entry.needsPractice() ? "，需要多练习" : ""));
            return row;
        }
    }
}
