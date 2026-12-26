package com.codementor.ui;

import com.codementor.learning.memory.LearnerMemoryService;
import com.codementor.history.LearningHistoryService;
import com.codementor.lang.SourceLanguages;
import com.codementor.practice.ExerciseCoordinator;
import com.codementor.practice.ExerciseResult;
import com.codementor.model.ModelRequestConfig;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewSession;
import com.codementor.review.ReviewCoordinator;
import com.codementor.review.ReviewMode;
import com.codementor.review.ReviewStatus;
import com.codementor.settings.CodeMentorProjectConsent;
import com.codementor.settings.CodeMentorConfigurable;
import com.codementor.settings.CodeMentorSettings;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ApplicationManager;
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

import javax.accessibility.AccessibleContext;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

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

    private final Project project;
    /** 构造时缓存会话引用；dispose 阶段项目服务容器可能已销毁，不能再做服务查找。 */
    private final ReviewSession session;
    private final MentorResultViewBuilder viewBuilder;
    private String lastHeaderText;
    private String lastContextText;
    private String lastStatusHtml;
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
        this.viewBuilder = new MentorResultViewBuilder(project, session, javaMentorExtras,
                new MentorResultViewBuilder.Actions() {
                    @Override public void triggerAction(String actionId) { MentorToolWindowPanel.this.triggerAction(actionId); }
                    @Override public void triggerCurrentMode() { MentorToolWindowPanel.this.triggerCurrentModeAction(); }
                    @Override public void openProjectKnowledge() { MentorToolWindowPanel.this.openProjectKnowledge(); }
                    @Override public void openSettings() { MentorToolWindowPanel.this.openSettings(); }
                    @Override public void setPendingOnly(boolean value) {
                        pendingOnly = value;
                        render();
                    }
                });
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
        String headerText = session.getContext() == null ? "CodeMentor" : target;
        if (!headerText.equals(lastHeaderText)) {
            headerLabel.setText(headerText);
            lastHeaderText = headerText;
        }
        String ctxText = session.getContext() == null ? idleContextLabel()
                : mode.getLabel() + " · " + contextRole(session.getContext(), role)
                        + ("—".equals(tags) ? "" : " · " + tags);
        if (!ctxText.equals(lastContextText)) {
            contextLabel.setText(ctxText);
            lastContextText = ctxText;
        }
        headerLabel.setToolTipText(session.getContext() == null ? "选中代码或把光标放进方法里即可开始"
                : session.getContext().getFilePath());

        // 状态行（文本未变化时不重复 setText，避免 Swing BasicHTML 每次重建 View）
        String statusHtml = "<html><b>状态：</b>" + statusText(status, mode) + "</html>";
        if (!statusHtml.equals(lastStatusHtml)) {
            statusLabel.setText(statusHtml);
            lastStatusHtml = statusHtml;
        }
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
        String switchLabel = mode == ReviewMode.EXPLAIN ? "评审代码" : "解释代码";
        if (!switchLabel.equals(switchModeButton.getText())) switchModeButton.setText(switchLabel);
        String reReviewLabel = switch (mode) {
            case EXPLAIN -> "重新解释";
            case NEXT_STEP -> "继续编码指导";
            case REVIEW -> "重新评审";
        };
        if (!reReviewLabel.equals(reReviewButton.getText())) reReviewButton.setText(reReviewLabel);
        reReviewButton.setToolTipText("基于当前编辑器代码重新发起：" + mode.getLabel());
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
            reviewContent = viewBuilder.buildSuccessList(session.getSuggestions(), mode, pendingOnly, EXPLAIN_ACTION_ID);
        } else if (status == ReviewStatus.EXPIRED) {
            JPanel expiredContent = MentorUi.stack();
            expiredContent.add(viewBuilder.buildExpiryBanner());
            if (session.getSuggestions() != null) {
                expiredContent.add(viewBuilder.buildSuccessList(session.getSuggestions(), mode, pendingOnly, EXPLAIN_ACTION_ID));
            }
            reviewContent = expiredContent;
        } else if (status == ReviewStatus.FAILED) {
            reviewContent = viewBuilder.buildFailureHint(session.getErrorMessage());
        } else if (status == ReviewStatus.REQUESTING) {
            reviewContent = viewBuilder.buildRequestingHint(mode);
        } else {
            reviewContent = viewBuilder.buildEmptyState(REVIEW_ACTION_ID, EXPLAIN_ACTION_ID, NEXT_STEP_ACTION_ID, ASK_ACTION_ID);
            position = BorderLayout.CENTER;
        }
        ExerciseResult exerciseResult = session.getExerciseResult();
        if (!javaMentorExtras || exerciseResult.getStatus() == ExerciseResult.Status.IDLE) {
            cardsPanel.add(reviewContent, position);
        } else {
            JPanel stack = MentorUi.stack();
            stack.add(MentorExerciseCardBuilder.build(project, session, exerciseResult));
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
        ReviewMode mode = currentMode(session);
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
