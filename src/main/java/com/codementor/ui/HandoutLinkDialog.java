package com.codementor.ui;

import com.codementor.course.handout.HandoutLink;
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
 * One public link (or the share text around it). Only pages that anyone with the link may
 * read are tried; nothing is signed in and the preview follows before anything is stored.
 */
final class HandoutLinkDialog extends DialogWrapper {
    static final String EXPLANATION = "匿名访问公开网址，最多 5 MB。不登录、不读取 Cookie。读取和预览时不调用模型。";
    static final String FALLBACK_HINT = "支持静态网页、飞书单篇文档、Markdown、TXT、PDF、DOCX 和 PPTX。<br>请使用有权保存的公开永久链接。需要登录或脚本时，可粘贴正文或导入文件。";

    private final JBTextField link = new JBTextField(56);
    private URI canonical;

    HandoutLinkDialog(Project project) {
        super(project, true);
        setTitle("从公开链接导入讲义");
        setOKButtonText("读取并预览");
        link.getEmptyText().setText("https://example.org/java/collections");
        link.getAccessibleContext().setAccessibleName("讲义公开链接");
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel root = new JPanel();
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.add(new JBLabel("公开 HTTPS 链接（可以直接粘贴分享文字）"));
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
            canonical = HandoutLink.parse(link.getText());
            return null;
        } catch (HandoutLinkException invalid) {
            canonical = null;
            return new ValidationInfo(invalid.getMessage(), link);
        }
    }

    /** The canonical address (HTTPS, safe identifiers only); valid after OK. */
    URI link() {
        return canonical;
    }
}
