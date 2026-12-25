package com.codementor.ui;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;
import com.codementor.course.CourseQuestionMemory;
import com.codementor.course.handout.HandoutModels.Binding;
import com.codementor.course.handout.HandoutModels.Parsed;
import com.codementor.course.handout.HandoutModels.Section;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.CheckBoxList;
import com.intellij.ui.JBColor;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBRadioButton;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Preview before a handout is stored: pages or chapters on the left, the extracted text with its code blocks
 * on the right, and where it belongs below. Nothing is written until the learner confirms.
 */
final class HandoutImportDialog extends DialogWrapper {
    static final int SKIP_EXIT_CODE = NEXT_USER_EXIT_CODE;

    private final Parsed parsed;
    private final JCheckBox organize = new JCheckBox("保存后用 AI 整理为讲义记忆（发送前预览）");

    boolean organizeAfterSaving() { return organize.isSelected(); }
    private final JBTextField title = new JBTextField();
    private final @Nullable BindingChooser binding;
    private final boolean skippable;
    private final @Nullable String changesText;

    /**
     * @param course   the course the handout goes to; {@code null} hides the binding (a refresh keeps it)
     * @param position 「第 2 / 5 份」 for a folder import, otherwise {@code null}
     * @param changes  what a refresh changes compared with the stored sections, otherwise {@code null}
     */
    HandoutImportDialog(Project project, Parsed parsed, @Nullable CourseView course, @Nullable String currentLessonId,
                        Binding initial, @Nullable String position, @Nullable String changes, boolean skippable,
                        String okText) {
        super(project, true);
        this.parsed = parsed;
        this.skippable = skippable;
        this.binding = course == null ? null : new BindingChooser(course, currentLessonId, initial);
        setTitle(position == null ? "导入讲义预览" : "导入讲义预览 · " + position);
        setOKButtonText(okText);
        setCancelButtonText(skippable ? "全部取消" : "取消");
        title.setText(parsed.title());
        title.getAccessibleContext().setAccessibleName("讲义名称");
        changesText = changes;
        init();
    }

    @Override
    protected Action[] createActions() {
        if (!skippable) return super.createActions();
        Action skip = new DialogWrapperAction("跳过这份") {
            @Override
            protected void doAction(ActionEvent event) {
                close(SKIP_EXIT_CODE);
            }
        };
        return new Action[]{getOKAction(), skip, getCancelAction()};
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel root = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        JPanel titleRow = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        titleRow.add(new JBLabel("名称"), BorderLayout.WEST);
        titleRow.add(title, BorderLayout.CENTER);
        header.add(titleRow);
        JBLabel summary = new JBLabel(summary(parsed));
        summary.setForeground(JBColor.GRAY);
        summary.setBorder(JBUI.Borders.emptyTop(4));
        header.add(summary);
        if (!parsed.sourceUrl().isBlank()) {
            JBLabel source = new JBLabel("来源：" + parsed.sourceUrl());
            source.setForeground(JBColor.GRAY);
            header.add(source);
        }
        if (changesText != null) header.add(new JBLabel(changesText));
        for (String warning : parsed.warnings()) {
            JBLabel label = new JBLabel(warning);
            label.setForeground(JBColor.namedColor("Label.errorForeground", JBColor.RED));
            header.add(label);
        }
        root.add(header, BorderLayout.NORTH);

        root.add(previewPanel(parsed.sections()), BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout());
        if (binding != null) footer.add(binding, BorderLayout.CENTER);
        organize.setToolTipText("可稍后从讲义列表整理。取消整理或模型服务不可用时，原讲义仍会保存。");
        footer.add(organize, BorderLayout.SOUTH);
        root.add(footer, BorderLayout.SOUTH);
        root.setPreferredSize(JBUI.size(780, 500));
        return root;
    }

    static JComponent previewPanel(List<Section> items) {
        JBList<Section> sections = new JBList<>(items);
        sections.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sections.setCellRenderer(SimpleListCellRenderer.create("", section ->
                section.locator + (section.heading.isBlank() ? "" : "  " + section.heading)
                        + (section.codeBlocks.isEmpty() ? "" : "  · 代码 " + section.codeBlocks.size())));
        sections.getAccessibleContext().setAccessibleName("识别出的页码或章节");
        JBTextArea preview = new JBTextArea();
        preview.setEditable(false);
        preview.setLineWrap(false);
        preview.setFont(JBUI.Fonts.create(Font.MONOSPACED, JBUI.Fonts.label().getSize()));
        preview.getAccessibleContext().setAccessibleName("抽取出的正文与代码");
        sections.addListSelectionListener(event -> {
            Section selected = sections.getSelectedValue();
            preview.setText(selected == null ? "" : selected.locator + "\n\n" + selected.rendered());
            preview.setCaretPosition(0);
        });
        if (!items.isEmpty()) sections.setSelectedIndex(0);
        JBSplitter splitter = new JBSplitter(false, 0.32f);
        splitter.setFirstComponent(new JBScrollPane(sections));
        splitter.setSecondComponent(new JBScrollPane(preview));
        splitter.setPreferredSize(JBUI.size(780, 500));
        return splitter;
    }

    static final class Viewer extends DialogWrapper {
        private final List<Section> items;

        Viewer(Project project, String title, List<Section> items) {
            super(project, true);
            this.items = items;
            setTitle("查看讲义 · " + title);
            setOKButtonText("关闭");
            init();
        }

        @Override
        protected JComponent createCenterPanel() {
            return previewPanel(items);
        }

        @Override
        protected Action[] createActions() {
            return new Action[]{getOKAction()};
        }
    }

    static String summary(Parsed parsed) {
        String format = switch (parsed.format()) {
            case "pptx" -> "PPTX 演示文稿";
            case "docx" -> "DOCX 文档";
            case "md" -> "Markdown";
            case "txt" -> "文本";
            case "pdf" -> "PDF 文档";
            case "feishu" -> "飞书公开文档";
            case "html" -> "公开网页";
            default -> "粘贴的文字";
        };
        return format + " · 识别出 " + parsed.sections().size() + " 节 · " + parsed.codeBlocks() + " 个代码块 · 约 "
                + parsed.chars() + " 字。请确认代码的换行和缩进没有乱再导入。";
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        if (title.getText().isBlank()) return new ValidationInfo("请填写讲义名称。", title);
        if (binding != null) return binding.check();
        return null;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return title;
    }

    /** The previewed handout with the name as edited. */
    Parsed result() {
        String name = title.getText().strip();
        if (name.length() > 150) name = name.substring(0, 150);
        return parsed.withTitle(name);
    }

    Binding binding() {
        return binding == null ? Binding.course() : binding.binding();
    }

    // ------------------------------------------------------------------ where the handout belongs

    /** 本集 / 全课通用 / 指定课节, shared by the import preview and 「改归属」. */
    static final class BindingChooser extends JPanel {
        private final JBRadioButton thisLesson;
        private final JBRadioButton wholeCourse = new JBRadioButton("全课通用");
        private final JBRadioButton chosen = new JBRadioButton("指定课节");
        private final CheckBoxList<String> lessons = new CheckBoxList<>();
        private final @Nullable String currentLessonId;

        BindingChooser(CourseView course, @Nullable String currentLessonId, Binding initial) {
            super(new BorderLayout(0, JBUI.scale(4)));
            this.currentLessonId = currentLessonId;
            setBorder(BorderFactory.createCompoundBorder(
                    JBUI.Borders.customLineTop(JBColor.border()), JBUI.Borders.emptyTop(6)));
            String current = currentLessonId == null ? null : CourseQuestionMemory.lessonLabel(course, currentLessonId);
            thisLesson = new JBRadioButton(current == null ? "本集" : "本集：" + current);
            thisLesson.setVisible(current != null);
            ButtonGroup group = new ButtonGroup();
            group.add(thisLesson);
            group.add(wholeCourse);
            group.add(chosen);
            JPanel radios = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0));
            radios.add(new JBLabel("归属"));
            radios.add(thisLesson);
            radios.add(wholeCourse);
            radios.add(chosen);
            add(radios, BorderLayout.NORTH);
            Map<String, Boolean> selected = new HashMap<>();
            for (String id : initial.lessonIds) selected.put(id, true);
            for (LessonView lesson : course.lessons()) {
                String label = CourseQuestionMemory.lessonLabel(course, lesson.id());
                lessons.addItem(lesson.id(), label == null ? lesson.id() : label, selected.containsKey(lesson.id()));
            }
            lessons.getAccessibleContext().setAccessibleName("讲义适用的课节");
            JBScrollPane scroll = new JBScrollPane(lessons);
            scroll.setPreferredSize(JBUI.size(400, 110));
            add(scroll, BorderLayout.CENTER);
            boolean onlyCurrent = !initial.isCourse() && current != null && initial.lessonIds.size() == 1
                    && initial.lessonIds.get(0).equals(currentLessonId);
            if (initial.isCourse()) wholeCourse.setSelected(true);
            else if (onlyCurrent) thisLesson.setSelected(true);
            else chosen.setSelected(true);
            Runnable sync = () -> scroll.setVisible(chosen.isSelected());
            thisLesson.addActionListener(event -> sync.run());
            wholeCourse.addActionListener(event -> sync.run());
            chosen.addActionListener(event -> {
                sync.run();
                revalidate();
            });
            sync.run();
        }

        List<String> checked() {
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < lessons.getItemsCount(); i++) {
                String id = lessons.getItemAt(i);
                if (id != null && lessons.isItemSelected(i)) ids.add(id);
            }
            return ids;
        }

        @Nullable ValidationInfo check() {
            if (chosen.isSelected() && checked().isEmpty()) return new ValidationInfo("请至少勾选一个课节。", lessons);
            return null;
        }

        Binding binding() {
            if (thisLesson.isSelected() && currentLessonId != null) return Binding.lessons(List.of(currentLessonId));
            if (chosen.isSelected()) return Binding.lessons(checked());
            return Binding.course();
        }
    }

    /** 「改归属」 for a stored handout. */
    static final class RebindDialog extends DialogWrapper {
        private final BindingChooser chooser;

        RebindDialog(Project project, CourseView course, @Nullable String currentLessonId, String title, Binding initial) {
            super(project, true);
            chooser = new BindingChooser(course, currentLessonId, initial);
            setTitle("讲义归属 · " + title);
            setOKButtonText("保存");
            init();
        }

        @Override
        protected JComponent createCenterPanel() {
            chooser.setPreferredSize(JBUI.size(460, 200));
            return chooser;
        }

        @Override
        protected @Nullable ValidationInfo doValidate() {
            return chooser.check();
        }

        Binding binding() {
            return chooser.binding();
        }
    }
}
