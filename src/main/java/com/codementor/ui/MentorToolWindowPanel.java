package com.codementor.ui;

import com.codementor.learning.memory.LearnerMemoryService;
import com.codementor.history.LearningHistoryService;
import com.codementor.history.KnowledgeReminder;
import com.codementor.practice.Exercise;
import com.codementor.lang.SourceLanguages;
import com.codementor.practice.ExerciseCoordinator;
import com.codementor.practice.ExerciseResult;
import com.codementor.model.ModelRequestConfig;
import com.codementor.review.GuideStep;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewSession;
import com.codementor.review.ReviewCoordinator;
import com.codementor.review.ReviewMode;
import com.codementor.review.ReviewStatus;
import com.codementor.review.Suggestion;
import com.codementor.review.FeedbackType;
import com.codementor.review.VerificationStatus;
import com.codementor.settings.CodeMentorProjectConsent;
import com.codementor.settings.CodeMentorConfigurable;
import com.codementor.settings.CodeMentorSettings;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.ui.Messages;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.AsyncProcessIcon;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import static com.codementor.ui.SummaryHtmlFormatter.escape;

import javax.accessibility.AccessibleContext;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * 教练侧栏 Tool Window —— 评审结果展示区（方案第 5.2 节）。
 *
 * <p>架构约束（方案第 7 节）：UI 不自存状态，全部从 {@link ReviewSession} 读取。
 * 本类订阅会话变化，状态一变就 {@link #render()} 重新绘制。
 *
 * <p>按状态分别渲染：
 * <ul>
 *   <li>IDLE：学习工作台和当前方法操作</li>
 *   <li>REQUESTING：评审中提示</li>
 *   <li>SUCCESS：总结 + 逐段讲解/整体思路（如有）+ 建议卡片列表 + 顶部「重新评审」按钮</li>
 *   <li>EXPIRED：橙色醒目横幅 + 「重新评审」按钮</li>
 *   <li>FAILED：红色错误信息 + 「重新评审」按钮</li>
 * </ul>
 */
public class MentorToolWindowPanel extends SimpleToolWindowPanel implements Disposable {

    /** 重新评审按钮触发的 Action ID（与 plugin.xml 一致）。 */
    private static final String REVIEW_ACTION_ID = "CodeMentor.ReviewCurrent";
    private static final String EXPLAIN_ACTION_ID = "CodeMentor.ExplainCurrent";
    private static final String NEXT_STEP_ACTION_ID = "CodeMentor.NextStep";
    private static final String ASK_ACTION_ID = "CodeMentor.AskMentor";

    // ---- 配色常量（亮色/暗色双值，跟随 IDE 主题）----
    /** 成功状态文字色（绿）。 */
    private static final Color COLOR_SUCCESS = new JBColor(new Color(0x2E, 0x7D, 0x32), new Color(0x66, 0xBB, 0x6A));
    /** 过期横幅背景（浅橙）。 */
    private static final Color COLOR_EXPIRY_BG = new JBColor(new Color(0xFF, 0xF3, 0xE0), new Color(0x4E, 0x3A, 0x1A));
    /** 过期横幅边框（橙）。 */
    private static final Color COLOR_EXPIRY_BORDER = new JBColor(new Color(0xFF, 0xB7, 0x4D), new Color(0x8A, 0x5A, 0x10));
    /** 过期横幅标题（深橙）。 */
    private static final Color COLOR_EXPIRY_TITLE = new JBColor(new Color(0xE6, 0x51, 0x00), new Color(0xFF, 0xB7, 0x4D));

    private final Project project;
    /** 构造时缓存会话引用；dispose 阶段项目服务容器可能已销毁，不能再做服务查找。 */
    private final ReviewSession session;
    private final JBTextArea headerLabel = MentorUi.text("");
    private final JBTextArea contextLabel = MentorUi.text("");
    private final JBLabel statusLabel = new JBLabel();
    /** 项目画像状态：让用户随时知道导师是“只看当前文件”还是“记得整个项目”。 */
    private final JBLabel knowledgeLabel = new JBLabel();
    /** 仅在有 Java 插件时创建；非 Java IDE 保持 null，避免加载项目画像扫描器。 */
    private final MentorKnowledgeSession knowledgeSession;
    private final boolean javaMentorExtras;
    private final AsyncProcessIcon activityIndicator =
            new AsyncProcessIcon("CodeMentor background activity");
    private final JButton reReviewButton = new JButton("重新评审");
    private final JButton exerciseButton = new JButton("生成小练习");
    private final JButton switchModeButton = new JButton("解释代码");
    private final JButton askButton = new JButton("问导师…");
    private final JButton moreButton = new JButton("更多…");
    private final JMenuItem previewItem = new JMenuItem("查看发送预览");
    private final JMenuItem summaryItem = new JMenuItem("查看学习统计");
    private final JMenuItem exportItem = new JMenuItem("导出复习清单…");
    private final JMenuItem exportMaterialsItem = new JMenuItem("导出学习资料…");
    private final JMenuItem privacyItem = new JMenuItem("隐私与数据…");
    private final JMenuItem knowledgeItem = new JMenuItem("项目画像…");
    private final JMenuItem learnerMemoryItem = new JMenuItem("学习记忆…");
    private final JMenuItem settingsItem = new JMenuItem("打开 CodeMentor 设置…");
    private final JPanel cardsPanel = new MentorUi.Content();
    private final JPanel contentPanel = new JPanel(new BorderLayout());
    private JBScrollPane scrollPane;
    private String renderedReviewId = "";
    private boolean pendingOnly;
    /** 会话监听器，存成字段以便 dispose 时能退订同一个实例。 */
    private final ReviewSession.Listener sessionListener = this::onSessionChanged;
    private CompletableFuture<?> exportFuture;
    private CompletableFuture<?> summaryFuture;
    private CompletableFuture<?> clearHistoryFuture;
    private volatile boolean disposed;

    public MentorToolWindowPanel(@NotNull Project project) {
        // SimpleToolWindowPanel(boolean vertical)：true = 纵向布局（侧栏常用）
        super(true);
        this.project = project;
        this.session = ReviewSession.getInstance(project);
        this.javaMentorExtras = SourceLanguages.javaAvailable();
        this.knowledgeSession = javaMentorExtras
                ? JavaMentorSupport.open(project, this::onKnowledgeChanged)
                : null;
        setupUi();

        // 订阅会话变化（回调约定在 EDT，安全更新 UI）
        session.addListener(sessionListener);
        render();
    }

    /**
     * 面板销毁时退订会话，避免项目服务继续持有已经关闭的面板。
     * 由 MentorToolWindowFactory 通过 Content.setDisposer 挂到内容生命周期上。
     */
    @Override
    public void dispose() {
        disposed = true;
        cancel(exportFuture);
        cancel(summaryFuture);
        cancel(clearHistoryFuture);
        // 项目关闭时服务容器可能先于本面板销毁；直接用缓存引用退订，不做服务查找。
        session.removeListener(sessionListener);
        if (knowledgeSession != null) knowledgeSession.dispose();
        cardsPanel.removeAll();
        if (!activityIndicator.isDisposed()) activityIndicator.dispose();
    }

    private void setupUi() {
        headerLabel.setFont(MentorUi.labelFont(3, true));
        headerLabel.getAccessibleContext().setAccessibleName("当前学习目标");
        contextLabel.setForeground(JBColor.GRAY);

        statusLabel.setForeground(JBColor.GRAY);

        // 重新评审按钮：复用已注册的 ReviewAction，不重复造逻辑
        reReviewButton.setToolTipText("重新评审当前方法（快捷键 Alt+M）");
        reReviewButton.addActionListener(e -> triggerCurrentModeAction());
        switchModeButton.addActionListener(e -> triggerAction(currentMode(session) == ReviewMode.EXPLAIN
                ? REVIEW_ACTION_ID : EXPLAIN_ACTION_ID));
        exportItem.setToolTipText("把本机学习记录导出成 Markdown 复习清单");
        exportItem.addActionListener(e -> exportLearningHistory());
        exportMaterialsItem.setToolTipText("把学习记忆、课程笔记和薄弱点导出为 JSON 或 Markdown，仅保存在本机");
        exportMaterialsItem.addActionListener(e -> StructuredExportUi.start(project, ""));
        exerciseButton.setToolTipText("优先针对常错知识点出题，没有历史薄弱点时练当前建议");
        exerciseButton.addActionListener(e ->
                ExerciseCoordinator.getInstance(project).generate());
        previewItem.setToolTipText("查看本次发给模型的内容（已脱敏）");
        previewItem.addActionListener(e -> showSendPreview());
        summaryItem.setToolTipText("查看本机学习统计与薄弱知识点");
        summaryItem.addActionListener(e -> showLearningSummary());
        privacyItem.setToolTipText("撤销发送授权或清空本机学习记录");
        privacyItem.addActionListener(e -> showPrivacyAndData());
        knowledgeItem.setToolTipText("管理项目扫描授权，查看、刷新或删除项目画像");
        knowledgeItem.addActionListener(e -> openProjectKnowledge());
        learnerMemoryItem.setToolTipText("查看我的卡点、切换「附带学习记忆」或清除学习者记忆");
        learnerMemoryItem.addActionListener(e -> new LearnerMemoryDialog(project).show());
        knowledgeLabel.setForeground(JBColor.GRAY);
        knowledgeLabel.setFont(MentorUi.labelFont(-2, false));
        // 状态行本身就是入口：点一下即可开启、查看或撤销，不必先去“更多…”里找。
        knowledgeLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        knowledgeLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (disposed || project.isDisposed()) return;
                openProjectKnowledge();
            }
        });
        settingsItem.addActionListener(e -> openSettings());
        moreButton.setToolTipText(javaMentorExtras
                ? "提问、项目画像、发送预览、统计、导出、隐私和设置"
                : "提问、发送预览、统计、导出、隐私和设置");
        moreButton.addActionListener(e -> showMoreMenu());

        // 头部依次显示目标、状态和分层动作，适配窄侧栏。
        JPanel headerLine = new JPanel(new BorderLayout(8, 2));
        headerLine.setBorder(JBUI.Borders.empty(14, 14, 6, 14));
        JPanel identity = new JPanel(new BorderLayout(0, 5));
        identity.add(headerLabel, BorderLayout.NORTH);
        identity.add(contextLabel, BorderLayout.CENTER);
        identity.setBorder(JBUI.Borders.emptyBottom(8));
        headerLine.add(identity, BorderLayout.NORTH);
        JPanel statusLine = new JPanel(new BorderLayout(8, 0));
        statusLine.setOpaque(false);
        statusLine.add(statusLabel, BorderLayout.CENTER);
        activityIndicator.setPaintPassiveIcon(false);
        activityIndicator.suspend();
        updateActivityDescription("CodeMentor 当前没有后台任务");
        statusLine.add(activityIndicator, BorderLayout.EAST);
        headerLine.add(statusLine, BorderLayout.CENTER);
        if (javaMentorExtras) headerLine.add(knowledgeLabel, BorderLayout.SOUTH);

        JPanel topPanel = new JPanel(new BorderLayout());
        topPanel.setBorder(JBUI.Borders.customLineBottom(JBColor.border()));
        topPanel.add(headerLine, BorderLayout.CENTER);
        JPanel topActions = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(4)));
        topActions.setBorder(JBUI.Borders.empty(0, 10, 8, 10));
        topActions.add(reReviewButton);
        topActions.add(switchModeButton);
        askButton.setToolTipText("针对当前选区或函数提问");
        askButton.addActionListener(event -> triggerAction(ASK_ACTION_ID));
        topActions.add(askButton);
        if (javaMentorExtras) topActions.add(exerciseButton);
        topActions.add(moreButton);
        topPanel.add(topActions, BorderLayout.SOUTH);
        // 按钮初始不显示，等评审成功/过期/失败时才出现
        reReviewButton.setVisible(false);

        contentPanel.add(topPanel, BorderLayout.NORTH);

        scrollPane = new JBScrollPane(cardsPanel,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setBorder(JBUI.Borders.empty());
        contentPanel.add(scrollPane, BorderLayout.CENTER);

        setContent(contentPanel);
    }

    /** 会话变化回调（约定在 EDT；防御性判断，防止未来调用方换线程后在错误线程更新 UI）。 */
    private void onSessionChanged(ReviewSession session) {
        if (disposed || project.isDisposed()) return;
        if (SwingUtilities.isEventDispatchThread()) {
            render();
        } else {
            uiLater(this::render);
        }
    }

    /** 项目画像授权或内容变化；可能来自后台线程，只刷新状态行，不重建卡片。 */
    private void onKnowledgeChanged() {
        uiLater(this::refreshKnowledgeLabel);
    }

    private void refreshKnowledgeLabel() {
        if (disposed || project.isDisposed() || knowledgeSession == null) return;
        knowledgeLabel.setText(knowledgeSession.statusText());
        knowledgeLabel.setToolTipText("点击管理读取授权和已记住的项目画像（也可在“更多… → 项目画像…”打开）");
    }

    private void openProjectKnowledge() {
        if (knowledgeSession != null) knowledgeSession.openManager();
    }

    private String idleContextLabel() {
        return javaMentorExtras ? "Java / JavaWeb 代码学习助手" : "Python / Go / C / C++ 代码学习助手";
    }

    private static String contextRole(ReviewContext context, String javaRole) {
        if (context != null && !context.isJava()) return context.getSourceLanguage();
        return javaRole;
    }

    /** 根据当前会话状态重绘整个面板。 */
    private void render() {
        if (disposed || project.isDisposed()) return;
        ReviewStatus status = session.getStatus();
        String currentReviewId = session.getLearningReviewId();
        boolean preserveScroll = !currentReviewId.isBlank()
                && currentReviewId.equals(renderedReviewId);
        if (!currentReviewId.equals(renderedReviewId)) pendingOnly = false;
        int previousScroll = scrollPane == null
                ? 0
                : scrollPane.getVerticalScrollBar().getValue();

        // 头部：评审目标
        String target = session.getContext() != null ? session.getContext().getTargetName() : "—";
        String role = session.getContext() != null
                ? session.getContext().getJavaWebContext().getRole().getLabel()
                : "—";
        ReviewMode mode = currentMode(session);
        String tags = session.getContext() == null
                || session.getContext().getTechnologyTags().isEmpty()
                ? "—"
                : String.join("、", session.getContext().getTechnologyTags());
        headerLabel.setText(session.getContext() == null ? "CodeMentor" : target);
        contextLabel.setText(session.getContext() == null ? idleContextLabel()
                : mode.getLabel() + " · " + contextRole(session.getContext(), role)
                        + ("—".equals(tags) ? "" : " · " + tags));
        headerLabel.setToolTipText(session.getContext() == null ? "选中代码或把光标放进方法里即可开始"
                : session.getContext().getFilePath());

        // 状态行
        statusLabel.setText(
                "<html><b>状态：</b>" + statusText(status, mode) + "</html>");
        statusLabel.setForeground(statusColor(status));
        refreshKnowledgeLabel();
        refreshActivityIndicator(session);

        // 重新评审按钮：成功 / 过期 / 失败时可见。
        boolean showButton = status == ReviewStatus.SUCCESS
                || status == ReviewStatus.EXPIRED
                || status == ReviewStatus.FAILED;
        reReviewButton.setVisible(showButton);
        switchModeButton.setVisible(showButton);
        askButton.setVisible(showButton);
        switchModeButton.setText(mode == ReviewMode.EXPLAIN ? "评审代码" : "解释代码");
        reReviewButton.setText(
                switch (mode) {
                    case EXPLAIN -> "重新解释";
                    case NEXT_STEP -> "继续编码指导";
                    case REVIEW -> "重新评审";
                });
        reReviewButton.setToolTipText(
                "基于当前编辑器代码重新发起：" + mode.getLabel());
        exerciseButton.setEnabled(javaMentorExtras
                && session.getExerciseResult().getStatus()
                        != ExerciseResult.Status.GENERATING
                && (session.getContext() == null || session.getContext().isJava()));
        previewItem.setEnabled(session.getContext() != null);

        // 卡片区：按状态分别渲染
        cardsPanel.removeAll();
        JComponent reviewContent;
        String position = BorderLayout.NORTH;
        if (status == ReviewStatus.SUCCESS && session.getSuggestions() != null) {
            reviewContent = buildSuccessList(session.getSuggestions());
        } else if (status == ReviewStatus.EXPIRED) {
            JPanel expiredContent = MentorUi.stack();
            expiredContent.add(buildExpiryBanner());
            if (session.getSuggestions() != null) {
                expiredContent.add(buildSuccessList(session.getSuggestions()));
            }
            reviewContent = expiredContent;
        } else if (status == ReviewStatus.FAILED) {
            reviewContent = buildFailureHint(session.getErrorMessage());
        } else if (status == ReviewStatus.REQUESTING) {
            reviewContent = buildRequestingHint();
        } else {
            reviewContent = buildEmptyState();
            position = BorderLayout.CENTER;
        }
        ExerciseResult exerciseResult = session.getExerciseResult();
        if (!javaMentorExtras || exerciseResult.getStatus() == ExerciseResult.Status.IDLE) {
            cardsPanel.add(reviewContent, position);
        } else {
            JPanel stack = MentorUi.stack();
            stack.add(buildExercisePanel(exerciseResult));
            stack.add(Box.createVerticalStrut(8));
            stack.add(reviewContent);
            cardsPanel.add(stack, BorderLayout.NORTH);
        }

        cardsPanel.revalidate();
        cardsPanel.repaint();
        renderedReviewId = currentReviewId;
        if (scrollPane != null) {
            int targetScroll = preserveScroll ? previousScroll : 0;
            uiLater(() -> {
                JScrollBar bar = scrollPane.getVerticalScrollBar();
                bar.setValue(Math.min(targetScroll, bar.getMaximum()));
            });
        }
    }

    // ---------------- 各状态的渲染组件 ----------------

    /** A compact learning path; every action remains reachable in a narrow sidebar. */
    private JComponent buildEmptyState() {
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
        ask.addActionListener(event -> triggerAction(ASK_ACTION_ID));
        JButton nextStep = new JButton("下一步怎么写");
        nextStep.addActionListener(event -> triggerAction(NEXT_STEP_ACTION_ID));
        path.add(buildStartStep("01  读懂代码", "理清执行流程和这样写的原因。", "解释当前代码", "Alt+Shift+M",
                () -> triggerAction(EXPLAIN_ACTION_ID), ask));
        path.add(buildStartStep("02  改进写法", "挑出当下最值得改的地方，一步步优化。", "评审当前代码", "Alt+M",
                () -> triggerAction(REVIEW_ACTION_ID), nextStep));
        if (javaMentorExtras) {
            path.add(buildStartStep("03  验证巩固", "改完代码直接校验，再用小练习复习常错点。", "生成小练习", "针对常错知识点",
                    () -> ExerciseCoordinator.getInstance(project).generate()));
        } else {
            path.add(buildStartStep("03  验证巩固", "改完代码后，把光标放回原来的函数再验证。", "解释当前代码", "Alt+Shift+M",
                    () -> triggerAction(EXPLAIN_ACTION_ID)));
        }
        JButton settings = new JButton("配置模型…");
        settings.addActionListener(event -> openSettings());
        JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(4)));
        if (javaMentorExtras) {
            JButton knowledge = new JButton("项目画像…");
            knowledge.setToolTipText("管理是否扫描项目类结构，让讲解更贴合当前项目");
            knowledge.addActionListener(event -> openProjectKnowledge());
            actions.add(knowledge);
        }
        actions.add(settings);
        path.add(actions);
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.add(path, BorderLayout.NORTH);
        return wrapper;
    }

    private JComponent buildStartStep(String title, String detail, String action, String hint, Runnable onClick, JButton... additionalActions) {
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
        JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(4)));
        JButton button = new JButton(action);
        button.addActionListener(event -> onClick.run());
        actions.add(button);
        for (JButton additional : additionalActions) actions.add(additional);
        step.add(actions, BorderLayout.SOUTH);
        return step;
    }

    /** Requesting state with local progress context and explicit cancellation. */
    private JComponent buildRequestingHint() {
        ReviewMode mode = currentMode(session);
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
        JBTextArea detail = MentorUi.text(
                "正在等模型回复，内容多时可能需要几十秒，随时可以取消。");
        detail.setForeground(JBColor.GRAY);
        JButton cancel = new JButton("取消本次请求");
        cancel.setToolTipText("取消当前等待（已发到服务端的数据无法撤回）");
        cancel.addActionListener(event -> ReviewCoordinator.getInstance(project).cancelAll());
        panel.add(title, BorderLayout.NORTH);
        panel.add(detail, BorderLayout.CENTER);
        JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 0, 0));
        actions.add(cancel);
        panel.add(actions, BorderLayout.SOUTH);
        return panel;
    }

    /** 成功：建议列表。 */
    private JComponent buildSuccessList(List<Suggestion> suggestions) {
        JPanel list = MentorUi.stack();
        list.setBorder(JBUI.Borders.empty(8, 10, 12, 10));
        boolean explainMode = currentMode(session) == ReviewMode.EXPLAIN;
        boolean nextStepMode = currentMode(session) == ReviewMode.NEXT_STEP;
        list.add(buildSummaryBanner(session.getSummary(), suggestions.isEmpty(), currentMode(session)));
        list.add(Box.createVerticalStrut(8));
        if (!session.getSteps().isEmpty()) {
            list.add(buildStepsPanel(session.getSteps(), nextStepMode));
            list.add(Box.createVerticalStrut(8));
        }

        if (suggestions.isEmpty()) {
            JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 0));
            actions.setOpaque(false);
            JButton explain = new JButton("改为解释这段代码");
            explain.setVisible(!explainMode);
            explain.addActionListener(event -> triggerAction(EXPLAIN_ACTION_ID));
            actions.add(explain);
            if (javaMentorExtras && (session.getContext() == null || session.getContext().isJava())) {
                JButton exercise = new JButton("练习一个薄弱知识点");
                exercise.addActionListener(event ->
                        ExerciseCoordinator.getInstance(project).generate());
                actions.add(exercise);
            }
            list.add(actions);
            return list;
        }

        List<KnowledgeReminder> reminders = session.getKnowledgeReminders();
        if (!reminders.isEmpty()) {
            list.add(buildReminderBanner(reminders));
            list.add(Box.createVerticalStrut(8));
        }
        if (!nextStepMode) list.add(buildSessionProgress(suggestions, explainMode));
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

    private JComponent buildSessionProgress(List<Suggestion> suggestions, boolean explainMode) {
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
            filter.addActionListener(event -> {
                pendingOnly = filter.isSelected();
                render();
            });
            progress.add(filter, BorderLayout.SOUTH);
        }
        return progress;
    }

    private JComponent buildSummaryBanner(
            String summary, boolean noSuggestions, ReviewMode mode) {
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

    private JComponent buildReminderBanner(List<KnowledgeReminder> reminders) {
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

    private JComponent buildExercisePanel(ExerciseResult result) {
        JPanel panel = new JPanel(new BorderLayout(8, 4));
        panel.setOpaque(true);
        panel.setBackground(MentorUi.CARD_BG);
        panel.setBorder(MentorUi.cardBorder(MentorUi.ACCENT));
        if (result.getStatus() == ExerciseResult.Status.GENERATING) {
            panel.add(new JBLabel("正在选择合适的知识点并生成小练习…"),
                    BorderLayout.NORTH);
            JButton cancel = new JButton("取消生成");
            cancel.addActionListener(event ->
                    ExerciseCoordinator.getInstance(project).cancelCurrent());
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
            retry.addActionListener(event ->
                    ExerciseCoordinator.getInstance(project).generate());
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
            content.add(readOnlySection(
                    "限制",
                    bulletText(exercise.getConstraints()),
                    false));
        }
        if (!exercise.getStarterCode().isBlank()) {
            content.add(readOnlySection("起始代码", exercise.getStarterCode(), true));
        }

        ReviewSession session = ReviewSession.getInstance(project);
        int revealedHints = Math.min(
                session.getRevealedExerciseHints(), exercise.getHints().size());
        if (revealedHints > 0) {
            content.add(readOnlySection(
                    "已查看提示",
                    bulletText(exercise.getHints().subList(0, revealedHints)),
                    false));
        }
        if (!exercise.getAcceptanceCriteria().isEmpty()) {
            content.add(readOnlySection(
                    "完成标准",
                    bulletText(exercise.getAcceptanceCriteria()),
                    false));
        }
        panel.add(content, BorderLayout.NORTH);

        if (revealedHints < exercise.getHints().size()) {
            JButton nextHint = new JButton(
                    "查看下一条提示（" + (revealedHints + 1)
                            + "/" + exercise.getHints().size() + "）");
            nextHint.setToolTipText("先独立尝试，需要时再逐条查看提示");
            nextHint.addActionListener(event -> session.revealNextExerciseHint());
            JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 0, 6));
            actions.setOpaque(false);
            actions.add(nextHint);
            panel.add(actions, BorderLayout.SOUTH);
        }
        return wrapExercisePanel(panel);
    }

    private static JComponent readOnlySection(
            String title, String value, boolean monospace) {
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

    /** 已过期橙色横幅：提醒当前学习结果已不再对应最新代码。 */
    private JComponent buildExpiryBanner() {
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
    private JComponent buildFailureHint(String message) {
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
        JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 8));
        JButton retry = new JButton("重试当前操作");
        retry.addActionListener(event -> triggerCurrentModeAction());
        JButton settings = new JButton("打开设置…");
        settings.addActionListener(event -> openSettings());
        actions.add(retry);
        actions.add(settings);
        box.add(actions, BorderLayout.SOUTH);
        return box;
    }

    /**
     * 编程式触发已注册的 ReviewAction，复用其完整逻辑。
     *
     * <p>不使用 ActionManager.tryToExecute（它要求 InputEvent，适合鼠标触发场景），
     * 而是实时取当前活跃编辑器和 PsiFile，构造一个完整 DataContext，
     * 再调用 action.actionPerformed——和用户按 Alt+M 走完全一样的代码路径。
     *
     * <p>dataId 必须用 CommonDataKeys 各键的 getName()，不能猜字符串常量。
     */
    private void triggerCurrentModeAction() {
        ReviewMode mode = currentMode(ReviewSession.getInstance(project));
        triggerAction(switch (mode) {
            case EXPLAIN -> EXPLAIN_ACTION_ID;
            case NEXT_STEP -> NEXT_STEP_ACTION_ID;
            case REVIEW -> REVIEW_ACTION_ID;
        });
    }

    private void triggerAction(String actionId) {
        AnAction action = ActionManager.getInstance().getAction(actionId);
        if (action == null) {
            Messages.showErrorDialog(project, "找不到对应的 CodeMentor 操作。", "CodeMentor");
            return;
        }

        FileEditorManager fileEditorManager = FileEditorManager.getInstance(project);
        PsiDocumentManager psiDocumentManager = PsiDocumentManager.getInstance(project);
        // Calling actionPerformed directly skips the action's update(); apply the same check here so a
        // click with no Java editor explains itself instead of doing nothing.
        var selected = fileEditorManager.getSelectedTextEditor();
        String unavailable = com.codementor.action.MentorTargets.whyUnavailable(selected,
                selected == null ? null
                        : com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getFile(selected.getDocument()));
        if (unavailable != null) {
            Messages.showInfoMessage(project, unavailable, "CodeMentor");
            return;
        }

        DataContext dataContext = dataId -> {
            if (dataId.equals(CommonDataKeys.PROJECT.getName())) {
                return project;
            }
            if (dataId.equals(CommonDataKeys.EDITOR.getName())) {
                return fileEditorManager.getSelectedTextEditor();
            }
            if (dataId.equals(CommonDataKeys.PSI_FILE.getName())) {
                var editor = fileEditorManager.getSelectedTextEditor();
                return editor != null ? psiDocumentManager.getPsiFile(editor.getDocument()) : null;
            }
            return null;
        };

        AnActionEvent event = AnActionEvent.createFromDataContext("CodeMentor.Toolbar", null, dataContext);
        action.actionPerformed(event);
    }

    private void showMoreMenu() {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem nextStep = new JMenuItem("下一步怎么写…");
        nextStep.addActionListener(event -> triggerAction(NEXT_STEP_ACTION_ID));
        menu.add(nextStep);
        JMenuItem review = new JMenuItem("评审当前代码");
        review.addActionListener(event -> triggerAction(REVIEW_ACTION_ID));
        menu.add(review);
        JMenuItem explain = new JMenuItem("解释当前代码");
        explain.addActionListener(event -> triggerAction(EXPLAIN_ACTION_ID));
        menu.add(explain);
        JMenuItem ask = new JMenuItem("带着问题问导师…");
        ask.addActionListener(event -> triggerAction(ASK_ACTION_ID));
        menu.add(ask);
        menu.addSeparator();
        if (javaMentorExtras) menu.add(knowledgeItem);
        menu.add(learnerMemoryItem);
        menu.add(previewItem);
        menu.add(summaryItem);
        menu.add(exportItem);
        menu.add(exportMaterialsItem);
        menu.addSeparator();
        menu.add(privacyItem);
        menu.add(settingsItem);
        menu.show(moreButton, 0, moreButton.getHeight());
    }

    private void openSettings() {
        ShowSettingsUtil.getInstance().showSettingsDialog(
                project, CodeMentorConfigurable.class);
    }

    private void exportLearningHistory() {
        FileSaverDescriptor descriptor = new FileSaverDescriptor(
                "导出 CodeMentor 复习清单",
                "选择 Markdown 文件的保存位置",
                "md");
        VirtualFileWrapper target = FileChooserFactory.getInstance()
                .createSaveFileDialog(descriptor, project)
                .save("CodeMentor-复习清单.md");
        if (target == null) {
            return;
        }
        exportItem.setEnabled(false);
        Path path = target.getFile().toPath();
        exportFuture = LearningHistoryService.getInstance().exportMarkdown(path)
                .whenComplete((savedPath, error) -> dialogLater(() -> {
                    if (disposed || project.isDisposed()) return;
                    exportItem.setEnabled(true);
                    refreshActivityIndicator();
                    if (error == null) {
                        Messages.showInfoMessage(
                                project,
                                "复习清单已导出到：\n" + savedPath,
                                "CodeMentor");
                    } else {
                        Messages.showErrorDialog(
                                project,
                                error.getCause() != null
                                        ? error.getCause().getMessage()
                                        : error.getMessage(),
                                "CodeMentor");
                    }
                }));
        refreshActivityIndicator();
    }

    private void showSendPreview() {
        ReviewSession session = ReviewSession.getInstance(project);
        if (session.getContext() == null) return;
        try {
            ModelRequestConfig config =
                    ModelRequestConfig.capture(CodeMentorSettings.getInstance());
            SendPreviewDialog.showInfo(project, config, session.getContext());
        } catch (IllegalArgumentException error) {
            Messages.showErrorDialog(project, error.getMessage(), "CodeMentor 配置无效");
        }
    }

    private void showLearningSummary() {
        summaryItem.setEnabled(false);
        summaryFuture = LearningHistoryService.getInstance().loadSummary()
                .whenComplete((summary, error) -> dialogLater(() -> {
                    if (disposed || project.isDisposed()) return;
                    summaryItem.setEnabled(true);
                    refreshActivityIndicator();
                    if (error != null) {
                        Messages.showErrorDialog(
                                project,
                                error.getCause() == null
                                        ? error.getMessage()
                                        : error.getCause().getMessage(),
                                "CodeMentor 学习统计");
                        return;
                    }
                    Messages.showInfoMessage(
                            project,
                            SummaryHtmlFormatter.html(summary),
                            "CodeMentor 学习统计");
                }));
        refreshActivityIndicator();
    }

    private void showPrivacyAndData() {
        int choice = Messages.showDialog(
                project,
                "发送授权按项目和接口地址分别保存。开启「附带学习记忆」后，相关卡点摘要可随请求发送。\n"
                        + "项目画像的扫描授权和缓存请在「更多… → 项目画像…」里管理。\n"
                        + "「清除全部本地学习记录」包括学习历史和学习者记忆（跨课程卡点与各项目的代码位置），"
                        + "不包括课程提问记忆和讲义。只清除卡点和代码位置，请用「更多… → 学习记忆…」。",
                "CodeMentor 隐私与数据",
                new String[] {"撤销本项目发送授权", "清除全部本地学习记录", "取消"},
                2,
                Messages.getQuestionIcon());
        if (choice == 0) {
            CodeMentorProjectConsent.getInstance(project).revoke();
            ReviewCoordinator.getInstance(project).cancelAll();
            Messages.showInfoMessage(
                    project,
                    "已撤销本项目的发送授权。下次手动分析前会重新确认。",
                    "CodeMentor");
            return;
        }
        if (choice != 1) return;
        int confirmation = Messages.showYesNoDialog(
                project,
                "这会删除本机所有项目的学习历史和学习者记忆（"
                        + "跨课程卡点和所有项目的代码位置），删掉后无法恢复。\n"
                        + "课程提问记忆和讲义不受影响。确认继续？",
                "清除 CodeMentor 学习记录",
                "清除",
                "取消",
                Messages.getWarningIcon());
        if (confirmation != Messages.YES) return;

        // Prevent in-flight callbacks or cached review identities from recreating
        // orphan learning events after the durable history has been deleted.
        for (Project openProject : ProjectManager.getInstance().getOpenProjects()) {
            if (!openProject.isDisposed()) {
                ReviewCoordinator.getInstance(openProject).clearLearningState();
            }
        }
        privacyItem.setEnabled(false);
        clearHistoryFuture = CompletableFuture.allOf(
                        LearningHistoryService.getInstance().clearHistory(),
                        LearnerMemoryService.getInstance().core().clearAll())
                .whenComplete((unused, error) -> dialogLater(() -> {
                    if (disposed || project.isDisposed()) return;
                    privacyItem.setEnabled(true);
                    refreshActivityIndicator();
                    if (error == null) {
                        Messages.showInfoMessage(
                                project, "本地学习记录已清除。", "CodeMentor");
                    } else {
                        Throwable cause = error.getCause() == null ? error : error.getCause();
                        Messages.showErrorDialog(
                                project, cause.getMessage(), "CodeMentor");
                    }
                }));
        refreshActivityIndicator();
    }

    // ---------- 小工具 ----------

    /**
     * UI refresh through the IDE queue rather than the raw Swing queue: since 2025.1 raw Swing runnables
     * no longer get the write-intent lock or modality handling. Skipped once the panel or project is
     * gone. Runs under any modality so the sidebar stays current behind dialogs.
     */
    private void uiLater(Runnable action) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.any(),
                ignored -> disposed || project.isDisposed());
    }

    /** Like {@link #uiLater} but waits until no modal dialog is open, because the action shows one. */
    private void dialogLater(Runnable action) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.NON_MODAL,
                ignored -> disposed || project.isDisposed());
    }

    private static String statusText(ReviewStatus s, ReviewMode mode) {
        switch (s) {
            case IDLE: return "空闲";
            case REQUESTING:
                return mode == ReviewMode.NEXT_STEP ? "编码指导中…"
                        : mode == ReviewMode.EXPLAIN ? "导师解释中…" : "导师评审中…";
            case SUCCESS:
                return mode == ReviewMode.NEXT_STEP ? "编码指导完成"
                        : mode == ReviewMode.EXPLAIN ? "解释完成" : "评审完成";
            case FAILED: return "失败";
            case EXPIRED: return "已过期（代码已修改）";
            default: return s.toString();
        }
    }

    private static ReviewMode currentMode(ReviewSession session) {
        return session.getContext() == null
                ? ReviewMode.REVIEW
                : session.getContext().getReviewMode();
    }

    private static Color statusColor(ReviewStatus s) {
        switch (s) {
            case REQUESTING: return JBColor.BLUE;
            case SUCCESS: return COLOR_SUCCESS;
            case FAILED: return JBColor.RED;
            case EXPIRED: return JBColor.ORANGE;
            default: return JBColor.GRAY;
        }
    }

    private void refreshActivityIndicator() {
        if (disposed || project.isDisposed()) return;
        refreshActivityIndicator(session);
    }

    private void refreshActivityIndicator(ReviewSession session) {
        if (activityIndicator.isDisposed()) return;
        boolean busy = session.hasPendingOperation()
                || isRunning(exportFuture)
                || isRunning(summaryFuture)
                || isRunning(clearHistoryFuture);
        // Always update the requested state. AnimatedIcon#isRunning() reflects the
        // animator's current visibility-dependent state, not the requested state;
        // a hidden Tool Window may therefore report false even after resume().
        if (busy) {
            activityIndicator.resume();
        } else {
            activityIndicator.suspend();
        }
        String description = busy
                ? "CodeMentor 正在处理导师请求或本地学习数据"
                : "CodeMentor 当前没有后台任务";
        updateActivityDescription(description);
        activityIndicator.repaint();
    }

    /**
     * 更新加载提示。部分无头测试和 UI delegate 尚未安装的生命周期阶段不会创建
     * AccessibleContext，因此辅助信息必须是可选增强，不能阻断面板初始化。
     */
    private void updateActivityDescription(String description) {
        activityIndicator.setToolTipText(description);
        AccessibleContext accessibleContext = activityIndicator.getAccessibleContext();
        if (accessibleContext != null) {
            accessibleContext.setAccessibleName("CodeMentor 加载状态");
            accessibleContext.setAccessibleDescription(description);
        }
    }

    private static void cancel(CompletableFuture<?> future) {
        // CompletableFuture 的 mayInterruptIfRunning 参数被忽略；IO 是否继续由 disposed 标志兜底。
        if (future != null) future.cancel(false);
    }

    private static boolean isRunning(CompletableFuture<?> future) {
        return future != null && !future.isDone();
    }
}
