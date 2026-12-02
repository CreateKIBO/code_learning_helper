package com.codementor.ui;

import com.codementor.project.ProjectKnowledgeFormatter;
import com.codementor.project.ProjectKnowledgeService;
import com.codementor.settings.CodeMentorProjectConsent.ProjectScanDecision;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.Dimension;

/** “读取整个项目”授权与项目画像管理的全部对话框。 */
public final class ProjectKnowledgeDialogs {

    private static final String TITLE = "CodeMentor 项目画像";

    private static final String CONSENT_MESSAGE =
            "是否允许 CodeMentor 在本机扫描当前项目的 Java 代码结构？\n\n"
                    + "• 只记录类名、注解、字段类型和方法签名，不保存方法体、注释和字符串；\n"
                    + "• 扫描只在本地完成，命中排除规则的文件（如 .env、密钥）和项目外文件不会读取；\n"
                    + "• 分析时仅附带一段精简后的结构摘要，可在「发送预览」里逐字核对；\n"
                    + "• 随时可在「更多… → 项目画像…」中查看、重扫或删除。\n\n"
                    + "不允许也能正常使用，分析时只会参考当前文件和方法。";

    private ProjectKnowledgeDialogs() {}

    /**
     * 还没问过时询问一次。选择“允许”或“不允许”后不再询问；直接关闭对话框视为暂未决定，
     * 本次 IDE 会话内不再主动打断，重启 IDE 后的首次手动请求再问，
     * 期间可随时从侧栏“项目画像…”开启。无界面和测试环境下不弹窗。
     */
    public static void askOnce(Project project) {
        if (project.isDisposed()) return;
        ProjectKnowledgeService service = ProjectKnowledgeService.getInstance(project);
        if (!service.shouldPromptForDecision()) return;
        if (ApplicationManager.getApplication().isUnitTestMode()
                || ApplicationManager.getApplication().isHeadlessEnvironment()) {
            return;
        }
        int choice = showConsent(project);
        if (choice != 0 && choice != 1) {
            service.promptDismissed();
        }
        applyConsentChoice(service, choice);
    }

    /** 侧栏“项目画像…”入口：按当前状态给出对应操作。 */
    public static void manage(Project project) {
        if (project.isDisposed()) return;
        ProjectKnowledgeService service = ProjectKnowledgeService.getInstance(project);
        if (service.decision() != ProjectScanDecision.GRANTED) {
            applyConsentChoice(service, showConsent(project));
            return;
        }
        int choice = Messages.showDialog(
                project,
                service.statusText() + "。\n\n"
                        + "项目画像仅保存在本机 IDE 目录，不会写入项目文件，也不会提交到版本库。",
                TITLE,
                new String[] {"查看画像", "重新扫描", "撤销并删除", "关闭"},
                3,
                Messages.getInformationIcon());
        if (choice == 0) {
            new OverviewDialog(
                    project, ProjectKnowledgeFormatter.overview(service.currentProfile())).show();
        } else if (choice == 1) {
            service.rescan();
        } else if (choice == 2) {
            service.deny();
            Messages.showInfoMessage(
                    project,
                    "已撤销授权并删除本机项目画像。之后分析只参考当前文件，需要时可在「更多… → 项目画像…」里重新开启。",
                    TITLE);
        }
    }

    private static int showConsent(Project project) {
        return Messages.showDialog(
                project,
                CONSENT_MESSAGE,
                "允许扫描整个项目的代码结构吗？",
                new String[] {"允许并扫描", "暂不允许"},
                0,
                Messages.getQuestionIcon());
    }

    private static void applyConsentChoice(ProjectKnowledgeService service, int choice) {
        if (choice == 0) {
            service.grant();
        } else if (choice == 1) {
            service.deny();
        }
    }

    /** 只读、可滚动的画像概览；内容来自本机，不触发任何网络请求。 */
    private static final class OverviewDialog extends DialogWrapper {

        private final String text;

        private OverviewDialog(Project project, String text) {
            super(project, true);
            this.text = text;
            setTitle("当前项目画像");
            setOKButtonText("关闭");
            init();
        }

        @Override
        protected @Nullable JComponent createCenterPanel() {
            JBTextArea area = new JBTextArea(text);
            area.setEditable(false);
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
            area.setBorder(JBUI.Borders.empty(8));
            area.setCaretPosition(0);
            JBScrollPane scroll = new JBScrollPane(area);
            scroll.setPreferredSize(new Dimension(640, 420));
            return scroll;
        }
    }
}
