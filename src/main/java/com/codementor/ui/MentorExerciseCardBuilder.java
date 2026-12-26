package com.codementor.ui;

import com.codementor.practice.Exercise;
import com.codementor.practice.ExerciseCoordinator;
import com.codementor.practice.ExerciseResult;
import com.codementor.review.ReviewSession;
import com.intellij.openapi.project.Project;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.List;
import java.util.stream.Collectors;

import static com.codementor.ui.SummaryHtmlFormatter.escape;

/** Pure Swing builder for the weak-point exercise card rendered inside {@link MentorToolWindowPanel}. */
final class MentorExerciseCardBuilder {

    private MentorExerciseCardBuilder() {}

    static JComponent build(Project project, ReviewSession session, ExerciseResult result) {
        JPanel panel = new JPanel(new BorderLayout(8, 4));
        panel.setOpaque(true);
        panel.setBackground(MentorUi.CARD_BG);
        panel.setBorder(MentorUi.cardBorder(MentorUi.ACCENT));
        if (result.getStatus() == ExerciseResult.Status.GENERATING) {
            panel.add(new JBLabel("正在选择合适的知识点并生成小练习…"), BorderLayout.NORTH);
            JButton cancel = new JButton("取消生成");
            cancel.addActionListener(event -> ExerciseCoordinator.getInstance(project).cancelCurrent());
            JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 0, 4));
            actions.add(cancel);
            panel.add(actions, BorderLayout.SOUTH);
            return wrapExercisePanel(panel);
        }
        if (result.getStatus() == ExerciseResult.Status.FAILED) {
            JBLabel failure = new JBLabel("<html><b>小练习生成失败：</b>"
                    + escape(result.getErrorMessage()) + "</html>");
            failure.setForeground(JBColor.RED);
            panel.add(failure, BorderLayout.NORTH);
            JButton retry = new JButton("重试小练习");
            retry.addActionListener(event -> ExerciseCoordinator.getInstance(project).generate());
            JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 0, 4));
            actions.add(retry);
            panel.add(actions, BorderLayout.SOUTH);
            return wrapExercisePanel(panel);
        }

        Exercise exercise = result.getExercise();
        if (exercise == null) {
            return wrapExercisePanel(panel);
        }
        JPanel content = MentorUi.stack();
        JBLabel title = new JBLabel("小练习 · " + exercise.getTitle());
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        content.add(title);
        content.add(readOnlySection("知识点", exercise.getKnowledgePoint(), false));
        content.add(readOnlySection("任务", exercise.getTask(), false));
        if (!exercise.getConstraints().isEmpty()) {
            content.add(readOnlySection("限制", bulletText(exercise.getConstraints()), false));
        }
        if (!exercise.getStarterCode().isBlank()) {
            content.add(readOnlySection("起始代码", exercise.getStarterCode(), true));
        }

        int revealedHints = Math.min(session.getRevealedExerciseHints(), exercise.getHints().size());
        if (revealedHints > 0) {
            content.add(readOnlySection(
                    "已查看提示",
                    bulletText(exercise.getHints().subList(0, revealedHints)),
                    false));
        }
        if (!exercise.getAcceptanceCriteria().isEmpty()) {
            content.add(readOnlySection("完成标准", bulletText(exercise.getAcceptanceCriteria()), false));
        }
        panel.add(content, BorderLayout.NORTH);

        if (revealedHints < exercise.getHints().size()) {
            JButton nextHint = new JButton(
                    "查看下一条提示（" + (revealedHints + 1) + "/" + exercise.getHints().size() + "）");
            nextHint.setToolTipText("先独立尝试，需要时再逐条查看提示");
            nextHint.addActionListener(event -> session.revealNextExerciseHint());
            JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 0, 6));
            actions.setOpaque(false);
            actions.add(nextHint);
            panel.add(actions, BorderLayout.SOUTH);
        }
        return wrapExercisePanel(panel);
    }

    private static JComponent readOnlySection(String title, String value, boolean monospace) {
        JPanel section = new JPanel(new BorderLayout(0, 3));
        section.setOpaque(false);
        section.setBorder(JBUI.Borders.emptyTop(6));
        JBLabel label = new JBLabel(title + "：");
        label.setFont(JBUI.Fonts.smallFont().asBold());
        label.setForeground(JBColor.GRAY);
        if (monospace) {
            JPanel header = new JPanel(new BorderLayout(6, 0));
            header.setOpaque(false);
            header.add(label, BorderLayout.WEST);
            header.add(MentorUi.copyButton(value, "复制代码到剪贴板"), BorderLayout.EAST);
            section.add(header, BorderLayout.NORTH);
        } else {
            section.add(label, BorderLayout.NORTH);
        }

        JBTextArea text = new JBTextArea(value == null ? "" : value);
        text.setEditable(false);
        text.setLineWrap(!monospace);
        text.setWrapStyleWord(!monospace);

        if (monospace) {
            text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, text.getFont().getSize()));
            text.setRows(Math.max(1, Math.min(8, text.getLineCount())));
            text.setColumns(32);
            text.setBorder(JBUI.Borders.empty(6, 8));
            section.add(MentorUi.codeScrollPane(text), BorderLayout.CENTER);
        } else {
            text.setOpaque(false);
            text.setBorder(JBUI.Borders.empty());
            section.add(text, BorderLayout.CENTER);
        }
        return section;
    }

    private static String bulletText(List<String> items) {
        return items.stream()
                .map(item -> "• " + item)
                .collect(Collectors.joining("\n"));
    }

    private static JComponent wrapExercisePanel(JComponent panel) {
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setBorder(JBUI.Borders.empty(8, 10, 0, 10));
        wrapper.add(panel, BorderLayout.NORTH);
        return wrapper;
    }
}
