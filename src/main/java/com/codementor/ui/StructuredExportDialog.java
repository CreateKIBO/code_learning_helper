package com.codementor.ui;

import com.codementor.learning.export.StructuredExportOptions;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

/** Lightweight options for a local-only structured export. */
final class StructuredExportDialog extends DialogWrapper {
    private final ComboBox<String> format = new ComboBox<>(new String[] {"JSON + Markdown", "JSON", "Markdown"});
    private final ComboBox<String> scope = new ComboBox<>(new String[] {"全部课程", "当前课程", "仅学习记忆"});
    private final JBCheckBox anchors = new JBCheckBox("附带当前项目代码位置（仅相对路径与脱敏片段）", false);
    private final boolean hasCurrentCourse;

    StructuredExportDialog(Project project, String currentCourseId) {
        super(project, true);
        this.hasCurrentCourse = currentCourseId != null && !currentCourseId.isBlank();
        setTitle("导出学习资料");
        if (!hasCurrentCourse) {
            scope.removeItem("当前课程");
        }
        anchors.setToolTipText("默认关闭。只导出当前项目的相对路径和已脱敏片段，不读取其他项目。");
        init();
    }

    StructuredExportOptions options(String currentCourseId) {
        StructuredExportOptions.Format chosenFormat = switch (format.getSelectedIndex()) {
            case 1 -> StructuredExportOptions.Format.JSON;
            case 2 -> StructuredExportOptions.Format.MARKDOWN;
            default -> StructuredExportOptions.Format.BOTH;
        };
        String scopeLabel = String.valueOf(scope.getSelectedItem());
        StructuredExportOptions.Scope chosenScope = switch (scopeLabel) {
            case "当前课程" -> StructuredExportOptions.Scope.CURRENT_COURSE;
            case "仅学习记忆" -> StructuredExportOptions.Scope.MEMORY_ONLY;
            default -> StructuredExportOptions.Scope.ALL_COURSES;
        };
        return new StructuredExportOptions(chosenFormat, chosenScope,
                currentCourseId == null ? "" : currentCourseId, anchors.isSelected());
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(JBUI.scale(4), JBUI.scale(4), JBUI.scale(4), JBUI.scale(4));
        c.anchor = GridBagConstraints.WEST;
        c.gridx = 0;
        c.gridy = 0;
        panel.add(new JBLabel("导出格式"), c);
        c.gridx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        panel.add(format, c);
        c.gridx = 0;
        c.gridy = 1;
        c.weightx = 0;
        c.fill = GridBagConstraints.NONE;
        panel.add(new JBLabel("导出范围"), c);
        c.gridx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        panel.add(scope, c);
        c.gridx = 0;
        c.gridy = 2;
        c.gridwidth = 2;
        panel.add(anchors, c);
        c.gridy = 3;
        JBLabel note = new JBLabel("<html>纯本机导出，不联网。不会写入 API Key、模型地址、Cookie 或本机绝对路径。<br>"
                + "原有「导出复习清单」不受影响。</html>");
        panel.add(note, c);
        panel.setPreferredSize(JBUI.size(460, 180));
        return panel;
    }
}
