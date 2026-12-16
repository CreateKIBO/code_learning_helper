package com.codementor.ui;

import com.codementor.course.CourseHandoutPoints;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;

/**
 * 「本集学习重点」 above the handout list: the current lesson's 3–5 points with where each comes from, and the
 * button that makes them. Showing never calls a model; only the button does, through the tutor panel's
 * authorisation and preview. Outdated points stay visible, greyed, under a notice.
 */
final class HandoutPointsPanel extends JPanel {
    static final String TITLE = "本集学习重点";
    static final String GENERATE = "生成本集学习重点";
    static final String REGENERATE = "重新生成本集学习重点";
    static final String STALE = "讲义已变化，学习重点待更新。";
    static final String NONE = "还没有本集学习重点。生成会调用一次模型。";
    static final String NO_HANDOUTS = "本集还没有讲义。";
    static final String NO_LESSON = "选择课节后，可以生成本集学习重点。";

    private final JBLabel heading = new JBLabel(TITLE);
    private final JBLabel notice = new JBLabel(" ");
    private final JPanel list = new JPanel();
    private final JButton generate = new JButton(GENERATE);
    private @Nullable CourseHandoutPoints.State state;
    private boolean busy;
    // What is on screen, so the sidebar's frequent refreshes (playback progress, catalogue changes) rebuild nothing.
    private @Nullable CourseHandoutPoints.View shownView;
    private @Nullable String shownTitle;
    private @Nullable String shownMessage;
    private boolean shownCanGenerate;

    HandoutPointsPanel(Runnable onGenerate) {
        super(new BorderLayout(0, JBUI.scale(2)));
        setBorder(BorderFactory.createCompoundBorder(JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(4, 2)));
        JPanel top = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        top.add(heading, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        generate.getAccessibleContext().setAccessibleName(GENERATE);
        generate.setToolTipText("把本集讲义的相关片段发送给模型（先预览），生成 3~5 条学习重点并缓存");
        generate.addActionListener(event -> {
            if (!busy && generate.isEnabled()) onGenerate.run();
        });
        buttons.add(generate);
        top.add(buttons, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.getAccessibleContext().setAccessibleName(TITLE);
        notice.setFont(JBUI.Fonts.smallFont());
        notice.setForeground(JBColor.GRAY);
        add(list, BorderLayout.CENTER);
        add(notice, BorderLayout.SOUTH);
        showNothing(NO_LESSON, false);
    }

    /** No course or lesson, or the lesson's points are still being read. */
    void showNothing(String message, boolean canGenerate) {
        if (shownView == null && message.equals(shownMessage) && canGenerate == shownCanGenerate) return;
        shownView = null;
        shownTitle = null;
        shownMessage = message;
        shownCanGenerate = canGenerate;
        state = null;
        list.removeAll();
        notice.setText(message);
        generate.setText(GENERATE);
        generate.setEnabled(canGenerate && !busy);
        revalidate();
        repaint();
    }

    void show(CourseHandoutPoints.View view, @Nullable String lessonTitle) {
        if (view.equals(shownView) && java.util.Objects.equals(lessonTitle, shownTitle)) return;
        shownView = view;
        shownTitle = lessonTitle;
        shownMessage = null;
        state = view.state();
        heading.setText(lessonTitle == null || lessonTitle.isBlank() ? TITLE : TITLE + " · " + lessonTitle);
        list.removeAll();
        switch (view.state()) {
            case NO_HANDOUTS -> notice.setText(NO_HANDOUTS);
            case NONE -> notice.setText(NONE);
            case READY -> notice.setText(sentLabel(view));
            case STALE -> notice.setText(STALE);
        }
        boolean showPoints = view.state() == CourseHandoutPoints.State.READY || view.state() == CourseHandoutPoints.State.STALE;
        if (showPoints) {
            boolean stale = view.state() == CourseHandoutPoints.State.STALE;
            int number = 1;
            for (CourseHandoutPoints.PointView point : view.points()) list.add(row(number++, point, stale));
        }
        generate.setText(showPoints ? REGENERATE : GENERATE);
        generate.setEnabled(view.state() != CourseHandoutPoints.State.NO_HANDOUTS && !busy);
        revalidate();
        repaint();
    }

    private static String sentLabel(CourseHandoutPoints.View view) {
        if (view.sectionsTotal() > view.sectionsSent()) {
            return "依据本集讲义 " + view.sectionsTotal() + " 节中的 " + view.sectionsSent() + " 节生成。";
        }
        return "依据本集讲义 " + view.sectionsSent() + " 节生成。";
    }

    private static JBLabel row(int number, CourseHandoutPoints.PointView point, boolean stale) {
        StringBuilder html = new StringBuilder("<html>").append(number).append(". ")
                .append(StringUtil.escapeXmlEntities(point.text()))
                .append(" <span style='color:gray'>—").append(StringUtil.escapeXmlEntities(point.source())).append("</span>");
        if (!point.codeQuote().isBlank()) {
            html.append("<br><code>").append(StringUtil.escapeXmlEntities(point.codeQuote()).replace("\n", "<br>")).append("</code>");
        }
        html.append("</html>");
        JBLabel label = new JBLabel(html.toString());
        label.setBorder(JBUI.Borders.empty(1, 0));
        label.setToolTipText("<html>讲义原文：" + StringUtil.escapeXmlEntities(point.sourceQuote()) + "</html>");
        if (stale) {
            Color gray = JBColor.GRAY;
            label.setForeground(gray);
            label.setEnabled(false);
        }
        return label;
    }

    void setBusy(boolean busy) {
        this.busy = busy;
        generate.setEnabled(!busy && state != null && state != CourseHandoutPoints.State.NO_HANDOUTS);
    }

    // ------------------------------------------------------------------ for tests

    @Nullable CourseHandoutPoints.State stateForTests() {
        return state;
    }

    String noticeForTests() {
        return notice.getText();
    }

    JButton generateButtonForTests() {
        return generate;
    }

    int pointCountForTests() {
        return list.getComponentCount();
    }
}
