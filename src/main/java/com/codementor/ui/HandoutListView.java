package com.codementor.ui;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;
import com.codementor.course.CourseHandoutPoints;
import com.codementor.course.CourseHandouts.DocView;
import com.codementor.course.CourseHandouts.IndexView;
import com.codementor.course.CourseLibraryCore;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 「讲义资料」 in the 「记忆」 tab: the course's imported handouts, where each one belongs, and refresh,
 * rebind and removal. Reads go through the course library's storage thread.
 */
final class HandoutListView extends JPanel {
    private final CourseLibraryCore library;
    private final HandoutFlow flow;
    private final Supplier<String> currentLessonId;
    private final CollectionListModel<DocView> model = new CollectionListModel<>();
    private final JBList<DocView> list = new JBList<>(model) {
        @Override
        public String getToolTipText(MouseEvent event) {
            int index = locationToIndex(event.getPoint());
            if (index < 0 || !getCellBounds(index, index).contains(event.getPoint())) return null;
            return tooltip(model.getElementAt(index));
        }
    };
    private final JBLabel summary = new JBLabel(" ");
    private final JButton importButton = new JButton("导入…");
    private final JButton memory = new JButton("AI 整理…");
    private final JButton view = new JButton("查看");
    private final JButton refresh = new JButton("刷新");
    private final JButton rebind = new JButton("改归属");
    private final JButton remove = new JButton("移除");
    private final HandoutPointsPanel points;
    private final CourseLibraryCore.Listener listener = new CourseLibraryCore.Listener() {
        @Override
        public void handoutsChanged(String courseId) {
            if (!disposed && courseId.equals(courseId())) later(() -> {
                load(false);
                loadPoints();
            });
        }

        @Override
        public void handoutPointsChanged(String courseId) {
            if (!disposed && courseId.equals(courseId())) later(() -> loadPoints());
        }
    };
    private String pointsKey = "";

    private @Nullable CourseView course;
    private CompletableFuture<IndexView> loading;
    private boolean disposed;

    HandoutListView(CourseLibraryCore library, HandoutFlow flow, Supplier<String> currentLessonId) {
        this(library, flow, currentLessonId, () -> {});
    }

    /** {@code generatePoints} runs 「生成本集学习重点」 for the current lesson (authorisation and preview included). */
    HandoutListView(CourseLibraryCore library, HandoutFlow flow, Supplier<String> currentLessonId, Runnable generatePoints) {
        super(new BorderLayout(0, JBUI.scale(4)));
        this.library = library;
        this.flow = flow;
        this.currentLessonId = currentLessonId;
        this.points = new HandoutPointsPanel(generatePoints);
        JPanel top = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        top.setBorder(BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(4, 2)));
        summary.setFont(JBUI.Fonts.smallFont());
        summary.setForeground(JBColor.GRAY);
        top.add(summary, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(2)));
        importButton.setToolTipText("导入课程讲义：文件或文件夹（.md / .txt / .docx / .pptx / .pdf），粘贴文字 / Markdown 或公开链接");
        refresh.setToolTipText("重新读取原文件或链接，预览后替换");
        rebind.setToolTipText("改为本集、全课通用或指定课节");
        buttons.add(importButton);
        buttons.add(view);
        buttons.add(memory);
        buttons.add(refresh);
        buttons.add(rebind);
        buttons.add(remove);
        top.add(buttons, BorderLayout.SOUTH);
        JPanel north = new JPanel();
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        north.add(top);
        north.add(points);
        add(north, BorderLayout.NORTH);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(SimpleListCellRenderer.create("", doc -> "《" + doc.title() + "》 · "
                + HandoutFlow.bindingLabel(course, doc) + " · " + doc.sectionCount() + " 节"
                + (doc.hasMemory() ? " · 有讲义记忆" : "")));
        list.getAccessibleContext().setAccessibleName("这门课的讲义资料");
        list.addListSelectionListener(event -> updateButtons());
        JBScrollPane scroll = new JBScrollPane(list);
        scroll.setBorder(JBUI.Borders.empty());
        add(scroll, BorderLayout.CENTER);

        importButton.addActionListener(event -> showImportMenu());
        memory.addActionListener(event -> {
            if (flow.organizer.running()) flow.organizer.cancel();
            else withSelected(doc -> flow.memory(course, doc));
        });
        flow.organizer.onChange(this::updateButtons);
        view.addActionListener(event -> viewSelected());
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() != 2 || !javax.swing.SwingUtilities.isLeftMouseButton(event)) return;
                int index = list.locationToIndex(event.getPoint());
                if (index < 0 || !list.getCellBounds(index, index).contains(event.getPoint())) return;
                list.setSelectedIndex(index);
                viewSelected();
            }
        });
        refresh.addActionListener(event -> withSelected(doc -> flow.refresh(course, doc)));
        rebind.addActionListener(event -> withSelected(doc -> flow.rebind(course, lessonInCourse(), doc)));
        remove.addActionListener(event -> withSelected(doc -> flow.remove(course, doc)));
        library.addListener(listener);
        render(null);
    }

    private void viewSelected() {
        String id = courseId();
        withSelected(doc -> flow.view(course, doc, () -> id.equals(courseId()) && doc.equals(list.getSelectedValue())));
    }

    JPopupMenu importMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.getAccessibleContext().setAccessibleName("导入讲义方式");
        JMenuItem files = menu.add("文件或文件夹…");
        files.addActionListener(event -> {
            if (course != null && !flow.isBusy()) flow.importFiles(course, null);
        });
        JMenuItem paste = menu.add("粘贴文字 / Markdown…");
        paste.addActionListener(event -> {
            if (course != null && !flow.isBusy()) flow.paste(course, null);
        });
        JMenuItem link = menu.add("公开链接…");
        link.setToolTipText("从公开网页、在线文件或飞书文档读取讲义");
        link.addActionListener(event -> {
            if (course != null && !flow.isBusy()) flow.importLink(course, null);
        });
        return menu;
    }

    private void showImportMenu() {
        if (course == null || flow.isBusy()) return;
        importMenu().show(importButton, 0, importButton.getHeight());
    }

    void showCourse(@Nullable CourseView view) {
        if (disposed) return;
        boolean sameCourse = view != null && course != null && view.id().equals(course.id());
        boolean namesChanged = !sameLessonNames(view, course);
        course = view;
        loadPoints();
        if (sameCourse) {
            // Lesson names may have changed; playback seconds ticks must not trigger pointless list repaints.
            if (namesChanged) list.repaint();
            updateButtons();
            return;
        }
        if (loading != null) loading.cancel(false);
        loading = null;
        load(true);
    }

    private static boolean sameLessonNames(@Nullable CourseView a, @Nullable CourseView b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (!a.id().equals(b.id()) || a.lessons().size() != b.lessons().size()) return false;
        for (int i = 0; i < a.lessons().size(); i++) {
            LessonView la = a.lessons().get(i);
            LessonView lb = b.lessons().get(i);
            if (!la.id().equals(lb.id()) || !la.title().equals(lb.title())) return false;
        }
        return true;
    }

    /** Shows the current lesson's learning points; reading them never calls a model. */
    private void loadPoints() {
        String lessonId = lessonInCourse();
        if (course == null || lessonId == null) {
            pointsKey = "";
            points.showNothing(HandoutPointsPanel.NO_LESSON, false);
            return;
        }
        String id = course.id();
        LessonView lesson = course.lesson(lessonId);
        String title = lesson == null ? null : lesson.title();
        String key = id + "\u0000" + lessonId;
        CourseHandoutPoints.View cached = library.handoutPoints().cachedView(id, lessonId);
        if (cached != null) {
            pointsKey = key;
            points.show(cached, title);
            return;
        }
        if (!key.equals(pointsKey)) points.showNothing("正在读取本集学习重点…", false);
        pointsKey = key;
        library.handoutPoints().view(id, lessonId).whenComplete((view, error) -> later(() -> {
            if (!key.equals(pointsKey)) return;
            if (error != null) points.showNothing("本集学习重点暂时读不出来，请查看 IDE 日志。", false);
            else points.show(view, title);
        }));
    }

    /** While another step of the tutor panel runs, generating is not offered. */
    void setPointsBusy(boolean busy) {
        points.setBusy(busy);
    }

    HandoutPointsPanel pointsPanelForTests() {
        return points;
    }

    private void load(boolean courseChanged) {
        if (course == null) {
            render(null);
            return;
        }
        String id = course.id();
        IndexView cached = library.handouts().cachedIndex(id);
        if (cached != null) {
            render(cached);
            return;
        }
        if (courseChanged) {
            model.removeAll();
            summary.setText(" ");
            updateButtons();
            list.getEmptyText().setText("正在读取这门课的讲义…");
        }
        if (loading != null) return;
        var request = library.handouts().index(id);
        loading = request;
        request.whenComplete((index, error) -> later(() -> {
            if (loading != request || !id.equals(courseId())) return;
            loading = null;
            if (error != null) {
                model.removeAll();
                summary.setText(" ");
                list.getEmptyText().setText("这门课的讲义暂时读不出来，请查看 IDE 日志。");
            } else {
                render(index);
            }
        }));
    }

    private void render(@Nullable IndexView index) {
        DocView selected = list.getSelectedValue();
        List<DocView> docs = index == null ? List.of() : index.docs();
        if (!docs.equals(model.getItems())) model.replaceAll(docs);
        if (selected != null) {
            for (int i = 0; i < docs.size(); i++) {
                if (docs.get(i).docKey().equals(selected.docKey())) list.setSelectedIndex(i);
            }
        }
        if (course == null) {
            summary.setText(" ");
            list.getEmptyText().setText("添加课程后，可以在这里导入这门课的讲义。");
        } else if (docs.isEmpty()) {
            summary.setText("跟课导师会按问题引用相关讲义章节，并标注页码。");
            list.getEmptyText().setText("这门课还没有讲义。点「导入…」，或在课节「更多 ▾」里导入本集讲义。");
        } else {
            int sections = docs.stream().mapToInt(DocView::sectionCount).sum();
            summary.setText(docs.size() + " 份讲义 · 共 " + sections + " 节 · 只保存切片文字，不复制原文件");
        }
        updateButtons();
    }

    private void updateButtons() {
        DocView doc = list.getSelectedValue();
        importButton.setEnabled(course != null);
        boolean running = flow.organizer.running();
        memory.setEnabled(running || doc != null);
        memory.setText(running ? "取消整理" : doc != null && doc.hasMemory() ? "讲义记忆…" : "AI 整理…");
        memory.setToolTipText(running ? "取消正在进行的模型请求" : "整理知识点或查看、更新、清除已保存的讲义记忆");
        view.setEnabled(doc != null);
        refresh.setEnabled(doc != null && !doc.isPasted());
        rebind.setEnabled(doc != null);
        remove.setEnabled(doc != null);
    }

    private void withSelected(java.util.function.Consumer<DocView> action) {
        DocView doc = list.getSelectedValue();
        if (doc != null && course != null && !flow.isBusy()) action.accept(doc);
    }

    private @Nullable String lessonInCourse() {
        String id = currentLessonId.get();
        return course != null && id != null && course.indexOf(id) >= 0 ? id : null;
    }

    private String courseId() {
        return course == null ? "" : course.id();
    }

    private String tooltip(DocView doc) {
        StringBuilder html = new StringBuilder("<html><body style='width:340px'>")
                .append(StringUtil.escapeXmlEntities("《" + doc.title() + "》"))
                .append("<br>归属：").append(StringUtil.escapeXmlEntities(HandoutFlow.bindingLabel(course, doc)))
                .append("<br>").append(doc.sectionCount()).append(" 节 · 约 ").append(doc.chars()).append(" 字");
        if (doc.isPasted()) html.append("<br>来源：粘贴的文字");
        else if (doc.isLink()) html.append("<br>来源：公开链接 ").append(StringUtil.escapeXmlEntities(doc.sourceUrl()));
        else html.append("<br>原文件：").append(StringUtil.escapeXmlEntities(doc.sourcePath()));
        return html.append("</body></html>").toString();
    }

    private void later(Runnable action) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.any(), ignored -> disposed);
    }

    void dispose() {
        disposed = true;
        flow.organizer.onChange(() -> {});
        library.removeListener(listener);
        if (loading != null) loading.cancel(false);
        model.removeAll();
        course = null;
    }
}
