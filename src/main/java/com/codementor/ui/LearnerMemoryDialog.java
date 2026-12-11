package com.codementor.ui;

import com.codementor.learning.memory.LearnerMemoryService;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;

/**
 * 「更多… → 学习记忆…」: the one global 「附带学习记忆」 switch (the same one as in the course sidebar) and
 * clearing the learner memory. Course question memory and handouts are not touched here.
 */
final class LearnerMemoryDialog extends DialogWrapper {
    static final String TITLE = "学习记忆";
    static final String DESCRIPTION = "<html>学习记忆把你在跟课问答、练习检查和代码评审中反复出现的卡点归纳成知识点，"
            + "只保存在本机：<br>· 跨课程的卡点摘要不含源码、方法名或文件路径；"
            + "<br>· 各项目中的代码位置只保存在本机系统目录，只在对应项目里显示，从不发送。"
            + "<br>开启附带后，手动的代码评审和跟课提问会带上最多 5 条相关卡点摘要（发送预览里可以看到全部内容）；"
            + "保存时自动评审、修改验证和小练习生成不附带。<br>在课程侧栏「记忆 → 我的卡点」里查看和管理。</html>";

    private final Project project;
    private final JBCheckBox attach = new JBCheckBox("附带学习记忆",
            LearnerMemoryService.getInstance().isAttachEnabled());
    private final JButton clear = new JButton("清除学习者记忆");
    private final LearnerMemoryService.AttachListener listener = enabled -> ApplicationManager.getApplication()
            .invokeLater(() -> attach.setSelected(enabled), ModalityState.any());

    LearnerMemoryDialog(Project project) {
        super(project, true);
        this.project = project;
        setTitle(TITLE);
        attach.getAccessibleContext().setAccessibleName("附带学习记忆");
        attach.addActionListener(event -> LearnerMemoryService.getInstance().setAttachEnabled(attach.isSelected()));
        clear.addActionListener(event -> clearAll());
        LearnerMemoryService.getInstance().addAttachListener(listener);
        init();
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        JBLabel text = new JBLabel(DESCRIPTION);
        text.setPreferredSize(null);
        panel.add(text, BorderLayout.NORTH);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0));
        controls.add(attach);
        controls.add(clear);
        panel.add(controls, BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(460, 200));
        return panel;
    }

    @Override
    protected Action[] createActions() {
        return new Action[] {getOKAction()};
    }

    private void clearAll() {
        int answer = Messages.showYesNoDialog(project,
                "这会删除本机全部学习者记忆：跨课程的卡点，以及所有项目里记录的代码位置。不可撤销。\n"
                        + "课程提问记忆、讲义和其他学习记录不受影响。确认继续？",
                "清除学习者记忆", "清除", "取消", Messages.getWarningIcon());
        if (answer != Messages.YES) return;
        clear.setEnabled(false);
        LearnerMemoryService.getInstance().core().clearAll().whenComplete((ignored, error) ->
                ApplicationManager.getApplication().invokeLater(() -> {
                    clear.setEnabled(true);
                    if (error == null) Messages.showInfoMessage(project, "学习者记忆已清除。", "CodeMentor");
                    else Messages.showErrorDialog(project, String.valueOf(error.getMessage()), "CodeMentor");
                }, ModalityState.any()));
    }

    @Override
    protected void dispose() {
        LearnerMemoryService.getInstance().removeAttachListener(listener);
        super.dispose();
    }
}
