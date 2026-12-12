package com.codementor.ui;

import com.codementor.course.handout.FeishuLink;
import com.codementor.course.handout.HandoutLinkException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.net.URI;

/**
 * 「从飞书公开链接导入讲义」: one link (or the share text around it). Only pages that anyone with the link may
 * read are tried; nothing is signed in and the preview follows before anything is stored.
 */
final class HandoutLinkDialog extends DialogWrapper {
    static final String EXPLANATION = "只读取「互联网上获得链接的人可阅读」的页面；不登录、不保存账号或 Cookie；导入时不调用模型。";
    static final String FALLBACK_HINT = "多数飞书文档需要登录或要用浏览器脚本才能显示。读取不到时，请在飞书中「导出为 Word（.docx）」或 PDF 后导入，或复制正文后粘贴。";

    private final JBTextField link = new JBTextField(56);
    private URI canonical;

    HandoutLinkDialog(Project project) {
        super(project, true);
        setTitle("从飞书公开链接导入讲义");
        setOKButtonText("读取并预览");
        link.getEmptyText().setText("https://xxx.feishu.cn/docx/…");
        link.getAccessibleContext().setAccessibleName("飞书公开链接");
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel root = new JPanel();
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.add(new JBLabel("飞书文档链接（可以直接粘贴分享文字）"));
        root.add(link);
        JBLabel explanation = new JBLabel(EXPLANATION);
        explanation.setBorder(JBUI.Borders.emptyTop(6));
        root.add(explanation);
        JBLabel hint = new JBLabel("<html>" + FALLBACK_HINT + "</html>");
        hint.setForeground(JBColor.GRAY);
        root.add(hint);
        return root;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return link;
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        try {
            canonical = FeishuLink.parse(link.getText());
            return null;
        } catch (HandoutLinkException invalid) {
            canonical = null;
            return new ValidationInfo(invalid.getMessage(), link);
        }
    }

    /** The canonical address (https, no query or fragment); valid after OK. */
    URI link() {
        return canonical;
    }
}
