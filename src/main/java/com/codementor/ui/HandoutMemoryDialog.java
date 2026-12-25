package com.codementor.ui;

import com.codementor.course.handout.HandoutMemory;
import com.codementor.course.handout.HandoutModels.Section;
import com.codementor.model.ModelRequestConfig;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.util.List;

/** Plain text only, even for a response containing HTML. */
final class HandoutMemoryDialog extends DialogWrapper {
    static final int CLEAR = NEXT_USER_EXIT_CODE;
    private final String hint;
    private final String text;
    private final boolean existing;

    private HandoutMemoryDialog(Project project, String title, String hint, String text, String ok, boolean existing) {
        super(project, true);
        this.hint = hint;
        this.text = text;
        this.existing = existing;
        setTitle(title);
        setOKButtonText(ok);
        setCancelButtonText(existing ? "关闭" : "取消");
        init();
    }

    static HandoutMemoryDialog preview(Project project, String title, ModelRequestConfig config,
                                       HandoutMemory.Request request, boolean first) {
        String hint = request.sampled() ? "长讲义仅发送节选，已选 " + request.sent().size() + " / " + request.total() + " 节。"
                : "本次整理 " + request.total() + " 节。";
        String json = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
                .toJson(JsonParser.parseString(request.data()));
        String body = "模型地址  " + config.endpoint() + "\n模型  " + config.model() + "\n\n" + json;
        return new HandoutMemoryDialog(project, "讲义整理发送预览 · " + title,
                hint + "请检查下方脱敏内容。取消不会影响原讲义。", body, first ? "发送并记住此地址" : "本次发送", false);
    }

    static HandoutMemoryDialog points(Project project, String title, List<Section> sections,
                                      List<HandoutMemory.Point> points, boolean existing) {
        StringBuilder body = new StringBuilder();
        for (var point : points) {
            Section source = sections.get(point.section() - 1);
            body.append(point.concept()).append("\n").append(point.note()).append("\n")
                    .append("原文 · ").append(source.locator).append("  ").append(source.heading)
                    .append("\n「").append(point.quote()).append("」\n\n");
        }
        return new HandoutMemoryDialog(project, (existing ? "讲义记忆 · " : "确认讲义记忆 · ") + title,
                "AI 归纳可能有误。保存后随「附带相关讲义」按需引用，不会写入个人卡点。",
                body.toString(), existing ? "重新整理…" : "保存讲义记忆", existing);
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel body = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        body.add(new JBLabel(hint), BorderLayout.NORTH);
        JBTextArea area = new JBTextArea(text);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setCaretPosition(0);
        area.getAccessibleContext().setAccessibleName("讲义记忆内容");
        body.add(new JBScrollPane(area), BorderLayout.CENTER);
        body.setPreferredSize(JBUI.size(700, 460));
        return body;
    }

    @Override
    protected Action[] createLeftSideActions() {
        if (!existing) return super.createLeftSideActions();
        return new Action[]{new DialogWrapperAction("清除记忆…") {
            @Override protected void doAction(ActionEvent e) { close(CLEAR); }
        }};
    }
}
