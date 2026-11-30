package com.codementor.ui;

import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Rectangle;


/** Shared native surfaces and readable text for the coach and suggestion cards. */
final class MentorUi {
    static final Color ACCENT = new JBColor(new Color(0x176B60), new Color(0x71C7B5));
    static final Color SURFACE = new JBColor(new Color(0xF2F7F5), new Color(0x293732));

    private MentorUi() {}

    static JPanel stack() {
        JPanel panel = new JPanel() {
            @Override
            protected void addImpl(Component component, Object constraints, int index) {
                if (component instanceof JComponent child) child.setAlignmentX(LEFT_ALIGNMENT);
                super.addImpl(component, constraints, index);
            }
        };
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        return panel;
    }

    static JBTextArea text(String value) {
        JBTextArea text = new JBTextArea(value == null ? "" : value);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setOpaque(false);
        text.setBorder(JBUI.Borders.empty());
        text.setFont(JBUI.Fonts.label());
        text.setMinimumSize(new Dimension(0, text.getPreferredSize().height));
        return text;
    }

    static void accentSurface(JComponent component) {
        component.setOpaque(true);
        component.setBackground(SURFACE);
        component.setBorder(BorderFactory.createCompoundBorder(
                JBUI.Borders.customLine(ACCENT, 0, 3, 0, 0), JBUI.Borders.empty(12)));
    }

    /** The viewport owns width; long code blocks keep their own horizontal scrollbars. */
    static final class Content extends JPanel implements Scrollable {
        Content() {
            super(new BorderLayout());
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return JBUI.scale(20);
        }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(JBUI.scale(20),
                    (orientation == SwingConstants.VERTICAL ? visible.height : visible.width) - JBUI.scale(20));
        }
    }
}
