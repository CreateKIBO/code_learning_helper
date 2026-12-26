package com.codementor.ui;

import com.codementor.history.KnowledgeReminder;
import com.codementor.practice.ExerciseCoordinator;
import com.codementor.review.FeedbackType;
import com.codementor.review.GuideStep;
import com.codementor.review.ReviewCoordinator;
import com.codementor.review.ReviewMode;
import com.codementor.review.ReviewSession;
import com.codementor.review.Suggestion;
import com.codementor.review.VerificationStatus;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.project.Project;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.List;
import java.util.function.Consumer;

import static com.codementor.ui.SummaryHtmlFormatter.escape;

/**
 * Pure Swing state view builders (IDLE / REQUESTING / SUCCESS / EXPIRED / FAILED) extracted from
 * {@link MentorToolWindowPanel}. Free of optional Java PSI imports.
 */
final class MentorResultViewBuilder {

    private static final Color COLOR_EXPIRY_BG = new JBColor(new Color(0xFF, 0xF3, 0xE0), new Color(0x4E, 0x3A, 0x1A));
    private static final Color COLOR_EXPIRY_BORDER = new JBColor(new Color(0xFF, 0xB7, 0x4D), new Color(0x8A, 0x5A, 0x10));
    private static final Color COLOR_EXPIRY_TITLE = new JBColor(new Color(0xE6, 0x51, 0x00), new Color(0xFF, 0xB7, 0x4D));

    interface Actions {
        void triggerAction(String actionId);
        void triggerCurrentMode();
        void openProjectKnowledge();
        void openSettings();
        void setPendingOnly(boolean pendingOnly);
    }

    private final Project project;
    private final ReviewSession session;
    private final boolean javaMentorExtras;
    private final Actions actions;

    MentorResultViewBuilder(Project project, ReviewSession session, boolean javaMentorExtras, Actions actions) {
        this.project = project;
        this.session = session;
        this.javaMentorExtras = javaMentorExtras;
        this.actions = actions;
    }

    /** A compact learning path; every action remains reachable in a narrow sidebar. */
    JComponent buildEmptyState(String reviewActionId, String explainActionId, String nextStepActionId, String askActionId) {
        JPanel path = MentorUi.stack();
        path.setBorder(JBUI.Borders.empty(10, 14, 20, 14));
        JPanel introduction = new JPanel(new BorderLayout(0, 8));
        MentorUi.accentSurface(introduction);
        JBTextArea title = MentorUi.text("选中代码，或把光标放进方法里");
        title.setFont(MentorUi.labelFont(4, true));
        introduction.add(title, BorderLayout.NORTH);
        introduction.add(MentorUi.text("先看懂再动手改，改完可以直接检查有没有解决。"), BorderLayout.CENTER);
        path.add(introduction);
        path.add(Box.createVerticalStrut(JBUI.scale(14)));

        JButton ask = new JButton("带着问题问导师…");
        ask.setToolTipText("针对选中的代码或当前方法提一个具体问题");
        ask.addActionListener(event -> actions.triggerAction(askActionId));
        JButton nextStep = new JButton("下一步怎么写");
        nextStep.addActionListener(event -> actions.triggerAction(nextStepActionId));
        path.add(buildStartStep("01  读懂代码", "理清执行流程和这样写的原因。", "解释当前代码", "Alt+Shift+M",
                () -> actions.triggerAction(explainActionId), ask));
        path.add(buildStartStep("02  改进写法", "挑出当下最值得改的地方，一步步优化。", "评审当前代码", "Alt+M",
                () -> actions.triggerAction(reviewActionId), nextStep));
        if (javaMentorExtras) {
            path.add(buildStartStep("03  验证巩固", "改完代码直接校验，再用小练习复习常错点。", "生成小练习", "针对常错知识点",
                    () -> ExerciseCoordinator.getInstance(project).generate()));
        } else {
            path.add(buildStartStep("03  验证巩固", "改完代码后，把光标放回原来的函数再验证。", "解释当前代码", "Alt+Shift+M",
                    () -> actions.triggerAction(explainActionId)));
        }
        JButton settings = new JButton("配置模型…");
        settings.addActionListener(event -> actions.openSettings());
        JPanel actionRow = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(4)));
        if (javaMentorExtras) {
            JButton knowledge = new JButton("项目画像…");
            knowledge.setToolTipText("管理是否扫描项目类结构，让讲解更贴合当前项目");
            knowledge.addActionListener(event -> actions.openProjectKnowledge());
            actionRow.add(knowledge);
        }
        actionRow.add(settings);
        path.add(actionRow);
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.add(path, BorderLayout.NORTH);
        return wrapper;
    }

    private static JComponent buildStartStep(String title, String detail, String action, String hint,
                                             Runnable onClick, JButton... additionalActions) {
        JPanel step = new JPanel(new BorderLayout(0, JBUI.scale(5)));
        step.setBorder(JBUI.Borders.empty(0, 0, 14, 0));
        JPanel headerRow = new JPanel(new BorderLayout(JBUI.scale(8), 0));
        headerRow.setOpaque(false);
        JBLabel heading = new JBLabel(title);
        heading.setForeground(MentorUi.ACCENT);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        headerRow.add(heading, BorderLayout.WEST);
        JBLabel shortcut = new JBLabel(hint);
        shortcut.setForeground(JBColor.GRAY);
        shortcut.setFont(JBUI.Fonts.smallFont());
        shortcut.setBorder(JBUI.Borders.emptyRight(2));
        headerRow.add(shortcut, BorderLayout.EAST);
        step.add(headerRow, BorderLayout.NORTH);
        step.add(MentorUi.text(detail), BorderLayout.CENTER);
        JPanel actionsPanel = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(4)));
        JButton button = new JButton(action);
        button.addActionListener(event -> onClick.run());
        actionsPanel.add(button);
        for (JButton additional : additionalActions) actionsPanel.add(additional);
        step.add(actionsPanel, BorderLayout.SOUTH);
        return step;
    }

    /** Requesting state with local progress context and explicit cancellation. */
    JComponent buildRequestingHint(ReviewMode mode) {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(new EmptyBorder(18, 14, 18, 14));
        JBLabel titleText = new JBLabel(
                mode == ReviewMode.NEXT_STEP ? "导师正在规划下一步…"
                        : mode == ReviewMode.EXPLAIN ? "导师正在组织解释…" : "导师正在分析代码…");
        titleText.setFont(titleText.getFont().deriveFont(Font.BOLD));
        titleText.setForeground(JBColor.BLUE);
        // 「导师划线」 instead of an info icon; it stops by itself when this hint is replaced or hidden.
        JPanel title = new JPanel(new BorderLayout(JBUI.scale(8), 0));
        title.setOpaque(false);
        title.add(new MentorTraceIndicator(), BorderLayout.WEST);
        title.add(titleText, BorderLayout.CENTER);
        JBTextArea detail = MentorUi.text("正在等模型回复，内容多时可能需要几十秒，随时可以取消。");
        detail.setForeground(JBColor.GRAY);
        JButton cancel = new JButton("取消本次请求");
        cancel.setToolTipText("取消当前等待（已发到服务端的数据无法撤回）");
        cancel.addActionListener(event -> ReviewCoordinator.getInstance(project).cancelAll());
        panel.add(title, BorderLayout.NORTH);
        panel.add(detail, BorderLayout.CENTER);
        JPanel cancelRow = new JPanel(new WrapLayout(FlowLayout.LEFT, 0, 0));
        cancelRow.add(cancel);
        panel.add(cancelRow, BorderLayout.SOUTH);
        return panel;
    }

    /** 成功：建议列表。 */
    JComponent buildSuccessList(List<Suggestion> suggestions, ReviewMode mode, boolean pendingOnly, String explainActionId) {
        JPanel list = MentorUi.stack();
        list.setBorder(JBUI.Borders.empty(8, 10, 12, 10));
        boolean explainMode = mode == ReviewMode.EXPLAIN;
        boolean nextStepMode = mode == ReviewMode.NEXT_STEP;
        list.add(buildSummaryBanner(session.getSummary(), suggestions.isEmpty(), mode));
        list.add(Box.createVerticalStrut(8));
        if (!session.getSteps().isEmpty()) {
            list.add(buildStepsPanel(session.getSteps(), nextStepMode));
            list.add(Box.createVerticalStrut(8));
        }

        if (suggestions.isEmpty()) {
            JPanel emptyActions = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 0));
            emptyActions.setOpaque(false);
            JButton explain = new JButton("改为解释这段代码");
            explain.setVisible(!explainMode);
            explain.addActionListener(event -> actions.triggerAction(explainActionId));
            emptyActions.add(explain);
            if (javaMentorExtras && (session.getContext() == null || session.getContext().isJava())) {
                JButton exercise = new JButton("练习一个薄弱知识点");
                exercise.addActionListener(event -> ExerciseCoordinator.getInstance(project).generate());
                emptyActions.add(exercise);
            }
            list.add(emptyActions);
            return list;
        }

        List<KnowledgeReminder> reminders = session.getKnowledgeReminders();
        if (!reminders.isEmpty()) {
            list.add(buildReminderBanner(reminders));
            list.add(Box.createVerticalStrut(8));
        }
        if (!nextStepMode) list.add(buildSessionProgress(suggestions, explainMode, pendingOnly));
        int visible = 0;
        for (Suggestion s : suggestions) {
            if (pendingOnly && !explainMode && !nextStepMode && !isPending(s)) continue;
            list.add(new SuggestionCardPanel(project, s));
            list.add(Box.createVerticalStrut(JBUI.scale(12)));
            visible++;
        }
        if (visible == 0) {
            list.add(MentorUi.text("当前没有待处理建议。取消筛选可回看已解决、误报和设计取舍。"));
        }
        return list;
    }

    private boolean isPending(Suggestion suggestion) {
        return suggestion.getCertainty() != Suggestion.Certainty.LOW
                && session.getFeedback(suggestion.getId()) != FeedbackType.FALSE_POSITIVE
                && session.getVerificationResult(suggestion.getId()).getStatus() != VerificationStatus.RESOLVED;
    }

    private JComponent buildSessionProgress(List<Suggestion> suggestions, boolean explainMode, boolean pendingOnly) {
        JPanel progress = new JPanel(new BorderLayout(0, JBUI.scale(5)));
        progress.setBorder(JBUI.Borders.empty(2, 2, 10, 2));
        long viewed = 0;
        long resolved = 0;
        long pending = 0;
        for (Suggestion s : suggestions) {
            if (session.hasViewedExplanation(s.getId())) viewed++;
            if (session.getVerificationResult(s.getId()).getStatus() == VerificationStatus.RESOLVED) resolved++;
            if (isPending(s)) pending++;
        }
        JBTextArea summary = MentorUi.text("本次学习 · " + suggestions.size() + (explainMode ? " 个要点" : " 条建议")
                + "\n已读讲解 " + viewed + "/" + suggestions.size()
                + (explainMode ? "" : "  ·  已解决 " + resolved + "  ·  待处理 " + pending));
        summary.getAccessibleContext().setAccessibleName("本次学习进度");
        progress.add(summary, BorderLayout.NORTH);
        if (!explainMode) {
            JCheckBox filter = new JCheckBox("只看待处理", pendingOnly);
            filter.setToolTipText("隐藏已验证解决、标记误报及低置信度的设计取舍；不会删除建议");
            filter.addActionListener(event -> actions.setPendingOnly(filter.isSelected()));
            progress.add(filter, BorderLayout.SOUTH);
        }
        return progress;
    }

    private JComponent buildSummaryBanner(String summary, boolean noSuggestions, ReviewMode mode) {
        JPanel panel = new JPanel(new BorderLayout(8, 5));
        MentorUi.accentSurface(panel);
        String title = mode == ReviewMode.NEXT_STEP ? "当前基础与下一步"
                : noSuggestions && mode == ReviewMode.REVIEW ? "未发现需要优先处理的问题"
                : mode == ReviewMode.EXPLAIN ? "整体理解" : "本次学习重点";
        JBLabel heading = new JBLabel(
                title,
                noSuggestions ? AllIcons.General.InspectionsOK : AllIcons.General.Information,
                SwingConstants.LEFT);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        panel.add(heading, BorderLayout.NORTH);

        JBTextArea text = MentorUi.text(summary == null || summary.isBlank()
                ? (noSuggestions
                        ? "这段代码目前没发现明显问题。"
                        : "分析已完成，可以按下面逐条看。")
                : summary);
        panel.add(text, BorderLayout.CENTER);

        boolean usedProjectKnowledge = session.getContext() != null
                && session.getContext().hasProjectKnowledge();
        JBTextArea limitation = MentorUi.text(usedProjectKnowledge
                ? "仅根据当前代码和项目结构分析，未实际编译运行。"
                : "仅根据当前代码分析，未实际编译运行。");
        limitation.setForeground(JBColor.GRAY);
        limitation.setFont(MentorUi.labelFont(-2, false));
        panel.add(limitation, BorderLayout.SOUTH);
        return panel;
    }

    /**
     * 结果级讲解：解释模式是“逐段讲解”（每步带代码原文，可定位到编辑器），
     * 下一步指导模式是“整体思路”（只有步骤和理由）。
     */
    private JComponent buildStepsPanel(List<GuideStep> steps, boolean roadmap) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(true);
        panel.setBackground(MentorUi.CARD_BG);
        panel.setBorder(MentorUi.cardBorder(MentorUi.ACCENT));

        JBLabel heading = new JBLabel(
                roadmap ? "整体思路（现在只做第 1 步）" : "逐段讲解",
                AllIcons.General.Information,
                SwingConstants.LEFT);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        JPanel headingRow = new JPanel(new BorderLayout());
        headingRow.setOpaque(false);
        headingRow.add(heading, BorderLayout.WEST);
        panel.add(headingRow);

        for (int index = 0; index < steps.size(); index++) {
            GuideStep step = steps.get(index);
            JPanel item = new JPanel();
            item.setLayout(new BoxLayout(item, BoxLayout.Y_AXIS));
            item.setOpaque(false);
            item.setBorder(index == 0
                    ? JBUI.Borders.emptyTop(8)
                    : BorderFactory.createCompoundBorder(
                            JBUI.Borders.emptyTop(8),
                            BorderFactory.createCompoundBorder(
                                    JBUI.Borders.customLineTop(JBColor.border()),
                                    JBUI.Borders.emptyTop(8))));

            JBLabel number = new JBLabel("第 " + (index + 1) + " 步");
            number.setForeground(MentorUi.ACCENT);
            number.setFont(JBUI.Fonts.smallFont().asBold());
            JPanel numberRow = new JPanel(new BorderLayout(6, 0));
            numberRow.setOpaque(false);
            numberRow.add(number, BorderLayout.WEST);
            if (step.hasCode()) {
                JButton locate = new JButton("定位");
                locate.setToolTipText("把编辑器光标移到这段代码上");
                locate.addActionListener(event -> EditorLocator.reveal(project, step.code()));
                JPanel locateRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
                locateRow.setOpaque(false);
                locateRow.add(locate);
                numberRow.add(locateRow, BorderLayout.EAST);
            }
            item.add(numberRow);
            if (step.hasCode()) {
                item.add(stepCode(step.code()));
            }
            item.add(stepText(roadmap ? "" : "做了什么：", step.what()));
            if (!step.why().isBlank()) {
                item.add(stepText(roadmap ? "为什么按这个顺序：" : "为什么这样写：", step.why()));
            }
            panel.add(item);
        }
        return panel;
    }

    private static JComponent stepCode(String code) {
        JBTextArea area = new JBTextArea(code);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(false);
        area.setFocusable(false);
        area.setBackground(MentorUi.CODE_BG);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, area.getFont().getSize()));
        area.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border()),
                JBUI.Borders.empty(5, 7)));
        area.getAccessibleContext().setAccessibleName("被讲解的代码片段");
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.setBorder(JBUI.Borders.emptyTop(4));
        wrapper.add(area, BorderLayout.CENTER);
        return wrapper;
    }

    private static JComponent stepText(String label, String value) {
        JBTextArea text = new JBTextArea(label + value);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setOpaque(false);
        text.setFocusable(false);
        text.setBorder(JBUI.Borders.emptyTop(3));
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.add(text, BorderLayout.CENTER);
        return wrapper;
    }

    private static JComponent buildReminderBanner(List<KnowledgeReminder> reminders) {
        StringBuilder text = new StringBuilder("<html><b>复习提醒：</b>");
        for (int i = 0; i < reminders.size(); i++) {
            KnowledgeReminder reminder = reminders.get(i);
            if (i > 0) text.append("；");
            text.append(escape(reminder.getKnowledgePoint()))
                    .append("已出现 ")
                    .append(reminder.getOccurrences())
                    .append(" 次");
        }
        text.append("</html>");
        JBLabel label = new JBLabel(text.toString(), AllIcons.General.Information, SwingConstants.LEFT);
        label.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border()),
                JBUI.Borders.empty(8)));
        return label;
    }

    /** 已过期橙色横幅：提醒当前学习结果已不再对应最新代码。 */
    JComponent buildExpiryBanner() {
        JPanel banner = new JPanel(new BorderLayout(8, 4));
        banner.setBackground(COLOR_EXPIRY_BG);
        banner.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(COLOR_EXPIRY_BORDER, 1),
                JBUI.Borders.empty(10, 12)));

        JBLabel title = new JBLabel(
                "代码已修改，当前结果可能过期",
                AllIcons.General.Warning,
                SwingConstants.LEFT);
        title.setFont(MentorUi.labelFont(0, true));
        title.setForeground(COLOR_EXPIRY_TITLE);

        JBLabel desc = new JBLabel(
                "<html>代码已经改过，下面的内容可能对不上当前行。"
                        + "<br>点上方按钮重新分析即可。</html>");
        desc.setForeground(JBColor.GRAY);
        desc.setFont(MentorUi.labelFont(-2, false));

        banner.add(title, BorderLayout.NORTH);
        banner.add(desc, BorderLayout.CENTER);

        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setBorder(JBUI.Borders.empty(8, 10));
        wrap.add(banner, BorderLayout.NORTH);
        return wrap;
    }

    /** 失败：红色错误信息。 */
    JComponent buildFailureHint(String message) {
        JPanel box = new JPanel(new BorderLayout(8, 4));
        box.setBorder(JBUI.Borders.empty(12, 12));

        JBLabel title = new JBLabel(
                "请求失败",
                AllIcons.General.Error,
                SwingConstants.LEFT);
        title.setFont(MentorUi.labelFont(0, true));
        title.setForeground(JBColor.RED);

        JBLabel msg = new JBLabel("<html>" + escape(message != null ? message : "未知错误") + "</html>");
        msg.setForeground(JBColor.GRAY);

        JBTextArea hint = MentorUi.text("可以直接重试；如果一直失败，打开设置检查 API Key 和模型地址。");
        hint.setForeground(JBColor.GRAY);
        hint.setFont(MentorUi.labelFont(-2, false));

        JPanel text = new JPanel(new BorderLayout(0, 2));
        text.setOpaque(false);
        text.add(title, BorderLayout.NORTH);
        text.add(msg, BorderLayout.CENTER);
        text.add(hint, BorderLayout.SOUTH);
        box.add(text, BorderLayout.NORTH);
        JPanel failActions = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 8));
        JButton retry = new JButton("重试当前操作");
        retry.addActionListener(event -> actions.triggerCurrentMode());
        JButton settings = new JButton("打开设置…");
        settings.addActionListener(event -> actions.openSettings());
        failActions.add(retry);
        failActions.add(settings);
        box.add(failActions, BorderLayout.SOUTH);
        return box;
    }
}
