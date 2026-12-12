package com.codementor.ui;

import com.codementor.course.handout.HandoutSlicer;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Font;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** 「粘贴本集讲义」: a name and the pasted text or Markdown; the preview follows before anything is stored. */
final class HandoutPasteDialog extends DialogWrapper {
    private final JBTextField title = new JBTextField();
    private final JBTextArea text = new JBTextArea(18, 72);

    HandoutPasteDialog(Project project) {
        super(project, true);
        setTitle("粘贴讲义");
        setOKButtonText("预览");
        title.setText("粘贴的讲义 " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        title.getAccessibleContext().setAccessibleName("讲义名称");
        text.setFont(JBUI.Fonts.create(Font.MONOSPACED, JBUI.Fonts.label().getSize()));
        text.getEmptyText().setText("粘贴讲义文字或 Markdown；代码请保留原有的换行和缩进。");
        text.getAccessibleContext().setAccessibleName("粘贴的讲义内容");
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel root = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        JPanel titleRow = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        titleRow.add(new JBLabel("名称"), BorderLayout.WEST);
        titleRow.add(title, BorderLayout.CENTER);
        root.add(titleRow, BorderLayout.NORTH);
        root.add(new JBScrollPane(text), BorderLayout.CENTER);
        return root;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return text;
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        if (title.getText().isBlank()) return new ValidationInfo("请填写讲义名称。", title);
        if (text.getText().isBlank()) return new ValidationInfo("请粘贴讲义内容。", text);
        if (text.getText().length() > HandoutSlicer.MAX_DOCUMENT_CHARS) {
            return new ValidationInfo("讲义内容过长（超过 60 万字），请拆分后再导入。", text);
        }
        return null;
    }

    String title() {
        return title.getText().strip();
    }

    String text() {
        return text.getText();
    }
}
