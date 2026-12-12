package com.codementor.ui;

import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.JBUI;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.border.EmptyBorder;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;

/** A rounded, outlined frame around the question box; the outline turns accent while it has focus. */
final class RoundedInputPanel extends JPanel {
    private final JComponent editor;
    private boolean focused;

    RoundedInputPanel(JComponent editor) {
        super(new BorderLayout());
        this.editor = editor;
        setOpaque(false);
        int pad = JBUI.scale(6);
        setBorder(new EmptyBorder(pad, pad, pad, pad));
        editor.setOpaque(false);
        JBScrollPane scroll = new JBScrollPane(editor);
        scroll.setBorder(JBUI.Borders.empty());
        scroll.setViewportBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        add(scroll, BorderLayout.CENTER);
        editor.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { setFocused(true); }

            @Override public void focusLost(FocusEvent event) { setFocused(false); }
        });
    }

    private void setFocused(boolean value) {
        if (focused == value) return;
        focused = value;
        repaint();
    }

    boolean isOutlineFocused() { return focused; }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int arc = JBUI.scale(12);
            float stroke = focused ? Math.max(1f, JBUIScale.scale(1.5f)) : Math.max(1f, JBUIScale.scale(1f));
            int inset = (int) Math.ceil(stroke / 2);
            int w = getWidth() - inset * 2 - 1;
            int h = getHeight() - inset * 2 - 1;
            g.setColor(editor.getBackground() != null && editor.isOpaque()
                    ? editor.getBackground() : JBColor.namedColor("TextField.background", JBColor.background()));
            g.fillRoundRect(inset, inset, w, h, arc, arc);
            g.setColor(focused ? MentorUi.ACCENT : JBColor.border());
            g.setStroke(new BasicStroke(stroke));
            g.drawRoundRect(inset, inset, w, h, arc, arc);
        } finally {
            g.dispose();
        }
    }
}
