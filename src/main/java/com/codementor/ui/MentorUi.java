package com.codementor.ui;

import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.Border;
import java.awt.Font;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;

/** Shared native surfaces, smooth nested scrolling and readable text for the coach and suggestion cards. */
final class MentorUi {

    /**
     * The IDE label font {@code delta} points larger (negative: smaller). Unlike {@code deriveFont(16f)} it
     * follows IDE zoom, custom UI font sizes and Linux HiDPI scaling, so headings keep their proportion.
     */
    static Font labelFont(float delta, boolean bold) {
        JBFont font = JBUI.Fonts.label();
        if (delta > 0) font = font.biggerOn(delta);
        else if (delta < 0) font = font.lessOn(-delta);
        return bold ? font.asBold() : font;
    }

    static final Color ACCENT = new JBColor(new Color(0x176B60), new Color(0x71C7B5));
    static final Color SURFACE = new JBColor(new Color(0xF2F7F5), new Color(0x293732));
    static final Color CARD_BG = new JBColor(new Color(0xFFFFFF), new Color(0x2B2D30));
    static final Color CODE_BG = new JBColor(new Color(0xF6F8FA), new Color(0x232528));
    static final Color MUTED_SURFACE = new JBColor(new Color(0xF5F7F9), new Color(0x313438));
    static final Color SEVERITY_HIGH = new JBColor(new Color(0xC62828), new Color(0xE87A7A));
    static final Color SEVERITY_MEDIUM = new JBColor(new Color(0xC97A10), new Color(0xF0B254));
    static final Color SEVERITY_LOW = new JBColor(new Color(0x4E6E7C), new Color(0x88A8B8));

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
                JBUI.Borders.customLine(ACCENT, 0, 3, 0, 0), JBUI.Borders.empty(10, 12)));
    }

    static Border cardBorder(Color accentColor) {
        Color border = JBColor.border();
        Border outer = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLine(border, 1, 0, 1, 1),
                JBUI.Borders.customLine(accentColor, 0, 3, 0, 0));
        return BorderFactory.createCompoundBorder(outer, JBUI.Borders.empty(12, 14));
    }

    /**
     * Wraps a short code block in a scroll pane that forwards vertical wheel events to the enclosing
     * tool-window scroll pane whenever the code block does not overflow vertically or hits its scroll boundary.
     */
    static JBScrollPane codeScrollPane(JBTextArea area) {
        area.setBackground(CODE_BG);
        JBScrollPane scroll = new JBScrollPane(
                area,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        scroll.setBorder(BorderFactory.createLineBorder(JBColor.border()));
        scroll.getViewport().setBackground(CODE_BG);
        scroll.setWheelScrollingEnabled(false);
        scroll.addMouseWheelListener(event -> {
            if (!scroll.isShowing()) return;
            JScrollBar vbar = scroll.getVerticalScrollBar();
            boolean canScrollVertically = vbar != null && vbar.isVisible()
                    && vbar.getMaximum() - vbar.getMinimum() > vbar.getVisibleAmount();
            boolean atTop = canScrollVertically && vbar.getValue() <= vbar.getMinimum();
            boolean atBottom = canScrollVertically
                    && vbar.getValue() + vbar.getVisibleAmount() >= vbar.getMaximum();
            int rotation = event.getWheelRotation();
            if (!event.isShiftDown() && (!canScrollVertically
                    || (rotation < 0 && atTop) || (rotation > 0 && atBottom))) {
                JScrollPane parent = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, scroll);
                if (parent != null) {
                    parent.dispatchEvent(SwingUtilities.convertMouseEvent(scroll, event, parent));
                    return;
                }
            }
            if (event.isShiftDown()) {
                JScrollBar hbar = scroll.getHorizontalScrollBar();
                if (hbar != null && hbar.isVisible()) {
                    hbar.setValue(hbar.getValue() + rotation * hbar.getUnitIncrement(rotation) * 3);
                }
            } else if (canScrollVertically) {
                vbar.setValue(vbar.getValue() + rotation * vbar.getUnitIncrement(rotation) * 3);
            }
        });
        return scroll;
    }

    static JButton copyButton(String textToCopy, String tooltip) {
        JButton button = new JButton("复制");
        button.setToolTipText(tooltip);
        button.setFont(JBUI.Fonts.smallFont());
        button.putClientProperty("JButton.buttonType", "borderless");
        button.addActionListener(event -> {
            copyText(textToCopy == null ? "" : textToCopy);
            button.setText("已复制");
            Timer reset = new Timer(1400, e -> {
                if (button.isDisplayable()) button.setText("复制");
            });
            reset.setRepeats(false);
            reset.start();
        });
        return button;
    }

    private static void copyText(String content) {
        StringSelection selection = new StringSelection(content);
        try {
            CopyPasteManager.getInstance().setContents(selection);
        } catch (RuntimeException fallback) {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, null);
            } catch (RuntimeException ignored) {
                // Headless or restricted clipboard environment.
            }
        }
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
