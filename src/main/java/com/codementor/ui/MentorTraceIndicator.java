package com.codementor.ui;

import com.intellij.ide.ui.UISettings;
import com.intellij.ui.JBColor;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.accessibility.ScreenReader;

import javax.accessibility.AccessibleContext;
import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.event.HierarchyEvent;

/**
 * 「导师划线」: CodeMentor's waiting indicator. Three short grey strokes stand for lines of code; a thin
 * accent caret sweeps across them from left to right and underlines what it has passed, pauses at the
 * right end, then starts again. One cycle takes about 1.4 s, with linear motion only.
 *
 * <p>Driven by a {@link Timer} that runs only while the component is showing; it stops when the
 * component is hidden, its tab is switched away, it is removed or {@link #stop()} is called. With
 * animations off it paints a still frame: grey strokes and the caret resting in the middle.
 */
final class MentorTraceIndicator extends JComponent {
    static final int CYCLE_MS = 1_400;
    /** Left-to-right sweep; the rest of the cycle the caret rests at the right end. */
    static final int SWEEP_MS = 1_100;
    private static final int FRAME_MS = 30;
    /** Relative lengths of the three "code lines". */
    private static final float[] LINES = {1.0f, 0.62f, 0.84f};
    private static final Color LINE = new JBColor(new Color(0xC2C7CC), new Color(0x5C6066));

    private final Timer timer = new Timer(FRAME_MS, event -> repaint());
    private final boolean animated;
    private long startedAt = System.currentTimeMillis();

    MentorTraceIndicator() {
        this(motionEnabled());
    }

    MentorTraceIndicator(boolean animated) {
        this.animated = animated;
        setOpaque(false);
        timer.setRepeats(true);
        getAccessibleContext().setAccessibleName("导师划线");
        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) syncTimer();
        });
    }

    @Override
    public AccessibleContext getAccessibleContext() {
        if (accessibleContext == null) accessibleContext = new AccessibleJComponent() {};
        return accessibleContext;
    }

    /** IDE "Animate windows" off, a screen reader, or no display: show the still frame. */
    static boolean motionEnabled() {
        if (GraphicsEnvironment.isHeadless()) return false;
        try {
            if (ScreenReader.isActive()) return false;
            return UISettings.getInstance().getAnimateWindows();
        } catch (RuntimeException | LinkageError unavailable) {
            return true;
        }
    }

    boolean isAnimated() { return animated; }

    boolean isRunning() { return timer.isRunning(); }

    /** Stops the timer for good, e.g. when the owning panel is disposed. */
    void stop() {
        timer.stop();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        startedAt = System.currentTimeMillis();
        syncTimer();
    }

    @Override
    public void removeNotify() {
        timer.stop();
        super.removeNotify();
    }

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        syncTimer();
    }

    private void syncTimer() {
        if (animated && isShowing()) {
            if (!timer.isRunning()) timer.start();
        } else {
            timer.stop();
        }
    }

    @Override
    public Dimension getPreferredSize() {
        return isPreferredSizeSet() ? super.getPreferredSize() : new Dimension(JBUI.scale(26), JBUI.scale(16));
    }

    @Override
    public Dimension getMinimumSize() { return getPreferredSize(); }

    @Override
    public Dimension getMaximumSize() { return getPreferredSize(); }

    /** Caret position as a fraction 0..1 of the stroke width at {@code elapsed} ms into the cycle. */
    static float progressAt(long elapsed) {
        long t = Math.floorMod(elapsed, CYCLE_MS);
        return t >= SWEEP_MS ? 1f : t / (float) SWEEP_MS;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int width = getWidth();
            int height = getHeight();
            float stroke = Math.max(1f, JBUIScale.scale(1.5f));
            int left = JBUI.scale(2);
            int full = Math.max(1, width - left - JBUI.scale(2));
            int gap = Math.max(JBUI.scale(4), height / 4);
            int top = (height - gap * 2) / 2;
            float progress = animated ? progressAt(System.currentTimeMillis() - startedAt) : 0.5f;
            int caretX = left + Math.round(full * progress);

            g.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int i = 0; i < LINES.length; i++) {
                int y = top + i * gap;
                int end = left + Math.round(full * LINES[i]);
                g.setColor(LINE);
                g.drawLine(left, y, end, y);
                // The part the caret has passed is underlined in the accent colour.
                int underlineEnd = Math.min(end, caretX);
                if (underlineEnd > left) {
                    g.setColor(MentorUi.ACCENT);
                    int underline = y + Math.max(2, Math.round(stroke * 1.4f));
                    g.drawLine(left, underline, underlineEnd, underline);
                }
            }
            g.setColor(MentorUi.ACCENT);
            g.setStroke(new BasicStroke(Math.max(1f, JBUIScale.scale(1.6f)), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int caretTop = Math.max(1, top - JBUI.scale(3));
            int caretBottom = Math.min(height - 1, top + gap * (LINES.length - 1) + JBUI.scale(4));
            g.drawLine(caretX, caretTop, caretX, caretBottom);
        } finally {
            g.dispose();
        }
    }
}
