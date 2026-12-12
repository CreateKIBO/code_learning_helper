package com.codementor.ui;

import com.codementor.course.LessonContent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Chat layout for the course Q&A: the learner's turns sit on the right in a rounded bubble, the tutor's
 * answers on the left as plain text after a small accent mark. Answer text is shown exactly as stored
 * (line breaks, lists and backticks included); it is not rendered as Markdown. Every text is selectable.
 *
 * <p>Presentation only: it renders {@link LessonContent.ExchangeView}s it is given and never stores
 * anything. EDT only.
 */
final class ChatTranscriptPanel extends JPanel implements Scrollable {
    static final float BUBBLE_MAX_FRACTION = 0.78f;
    static final int FADE_OUT_MS = 120;
    static final int FADE_IN_MS = 180;
    static final int RISE_PX = 4;
    private static final int FRAME_MS = 15;
    /** A little lighter than the panel in both themes; never pure white on dark. */
    static final Color USER_BUBBLE = new JBColor(new Color(0xFFFFFF), new Color(0x393D42));
    /** Light theme only: keeps a white bubble visible on a near-white panel. */
    static final Color USER_BUBBLE_EDGE = new JBColor(new Color(0xE1E5E9), new Color(0x393D42));

    private final boolean motion;
    private final List<Timer> fades = new ArrayList<>();
    private String renderedKey;
    /** What is on screen; compared without building strings, since refreshes come with every notes autosave. */
    private List<LessonContent.ExchangeView> rendered = List.of();
    private String renderedPlaceholder;
    private Row waiting;

    ChatTranscriptPanel() {
        this(MentorTraceIndicator.motionEnabled());
    }

    ChatTranscriptPanel(boolean motion) {
        super(new TranscriptLayout());
        this.motion = motion;
        setOpaque(true);
        setBackground(JBColor.PanelBackground);
        setBorder(JBUI.Borders.empty(10, 10, 12, 10));
        getAccessibleContext().setAccessibleName("课程问答记录");
        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { revalidate(); }
        });
    }

    // ------------------------------------------------------------------ content

    /** A single grey hint instead of messages (no lesson or still loading). */
    void showPlaceholder(String text) {
        showPlaceholder(null, text);
    }

    /**
     * A grey hint for lesson {@code key} with no questions yet; the first answer in that lesson then
     * fades in like any later one.
     */
    void showPlaceholder(String key, String text) {
        if (Objects.equals(renderedPlaceholder, text) && Objects.equals(renderedKey, key) && rendered.isEmpty()) return;
        removeMessages();
        renderedKey = key;
        rendered = List.of();
        renderedPlaceholder = text;
        add(new PlaceholderRow(text), messageInsertIndex());
        revalidate();
        repaint();
    }

    /**
     * Shows the conversation of one lesson. {@code key} identifies the lesson: switching lessons rebuilds
     * without motion, while turns appended to the same lesson fade in and rise into place.
     */
    void showExchanges(String key, List<LessonContent.ExchangeView> exchanges) {
        boolean sameLesson = key != null && Objects.equals(key, renderedKey);
        boolean showingMessages = sameLesson && renderedPlaceholder == null;
        // Unchanged: no allocation, no relayout (this runs on every notes autosave of the lesson).
        if (showingMessages && exchanges.equals(rendered)) return;
        // New turns appended to the same lesson (the usual case): add only those rows.
        if (showingMessages && exchanges.size() > rendered.size()
                && exchanges.subList(0, rendered.size()).equals(rendered)) {
            int index = messageInsertIndex();
            for (LessonContent.ExchangeView turn : exchanges.subList(rendered.size(), exchanges.size())) {
                index = addTurn(turn, index, true);
            }
            rendered = List.copyOf(exchanges);
            revalidate();
            repaint();
            scrollToEnd();
            return;
        }
        Set<String> known = new HashSet<>();
        if (sameLesson) for (LessonContent.ExchangeView turn : rendered) known.add(turn.id());
        removeMessages();
        renderedKey = key;
        rendered = List.copyOf(exchanges);
        renderedPlaceholder = null;
        int index = 0;
        for (LessonContent.ExchangeView turn : exchanges) {
            index = addTurn(turn, index, sameLesson && !known.contains(turn.id()));
        }
        revalidate();
        repaint();
        scrollToEnd();
    }

    private int addTurn(LessonContent.ExchangeView turn, int index, boolean fresh) {
        Row user = new MessageRow(true, turn.question());
        Row tutor = new MessageRow(false, turn.answer());
        add(user, index++);
        add(tutor, index++);
        if (fresh) {
            fadeIn(user);
            fadeIn(tutor);
        }
        return index;
    }

    /** Shows 「导师划线」 with {@code label} at the end, where the tutor's next reply will appear. */
    void showWaiting(String label) {
        if (waiting != null) {
            remove(waiting);
            stopIndicator(waiting);
        }
        waiting = new WaitingRow(label, new MentorTraceIndicator(motion));
        add(waiting);
        revalidate();
        repaint();
        scrollToEnd();
    }

    /** Fades the waiting row out in about {@value #FADE_OUT_MS} ms; no-op when nothing is waiting. */
    void hideWaiting() {
        Row leaving = waiting;
        if (leaving == null) return;
        waiting = null;
        if (!motion || !leaving.isShowing()) {
            removeRow(leaving);
            return;
        }
        animate(leaving, FADE_OUT_MS, fraction -> {
            leaving.alpha = 1f - fraction;
            leaving.repaint();
        }, () -> removeRow(leaving));
    }

    boolean isWaiting() { return waiting != null; }

    /** Stops every timer (indicator and fades) and drops the rows; call from the owner's dispose. */
    void dispose() {
        for (Timer fade : List.copyOf(fades)) fade.stop();
        fades.clear();
        for (Component child : getComponents()) {
            if (child instanceof Row row) stopIndicator(row);
        }
        waiting = null;
        removeAll();
        renderedKey = null;
        rendered = List.of();
        renderedPlaceholder = null;
    }

    /** Selectable text of every message, top to bottom (used by tests and accessibility). */
    List<String> messageTexts() {
        List<String> result = new ArrayList<>();
        for (Component child : getComponents()) {
            if (child instanceof MessageRow row) result.add((row.user ? "user:" : "tutor:") + row.text.getText());
        }
        return result;
    }

    private void removeMessages() {
        for (Component child : getComponents()) {
            if (child != waiting) remove(child);
        }
    }

    private int messageInsertIndex() {
        return waiting == null ? getComponentCount() : getComponentCount() - 1;
    }

    private void removeRow(Row row) {
        stopIndicator(row);
        if (row.getParent() == this) {
            remove(row);
            revalidate();
            repaint();
        }
    }

    private static void stopIndicator(Row row) {
        if (row instanceof WaitingRow waitingRow) waitingRow.indicator.stop();
    }

    private void fadeIn(Row row) {
        if (!motion) return;
        row.alpha = 0f;
        row.rise = JBUI.scale(RISE_PX);
        animate(row, FADE_IN_MS, fraction -> {
            row.alpha = fraction;
            row.rise = Math.round(JBUI.scale(RISE_PX) * (1f - fraction));
            row.repaint();
        }, () -> {
            row.alpha = 1f;
            row.rise = 0;
            row.repaint();
        });
    }

    private interface Step {
        void apply(float fraction);
    }

    private void animate(Row row, int durationMs, Step step, Runnable done) {
        long start = System.currentTimeMillis();
        Timer timer = new Timer(FRAME_MS, null);
        timer.addActionListener(event -> {
            float fraction = Math.min(1f, (System.currentTimeMillis() - start) / (float) durationMs);
            // Nothing to animate once the row is gone or hidden (tab switched away): finish at once.
            if (!row.isShowing()) fraction = 1f;
            step.apply(fraction);
            if (fraction >= 1f) {
                timer.stop();
                fades.remove(timer);
                done.run();
            }
        });
        fades.add(timer);
        timer.start();
    }

    /** After the pending layout; through the IDE queue (raw Swing queues lose modality/locks since 2025.1). */
    private void scrollToEnd() {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (getComponentCount() == 0 || !isDisplayable()) return;
            Component last = getComponent(getComponentCount() - 1);
            Rectangle bounds = last.getBounds();
            scrollRectToVisible(new Rectangle(0, bounds.y, 1, bounds.height + getInsets().bottom));
        }, ModalityState.any(), ignored -> !isDisplayable());
    }

    // ------------------------------------------------------------------ Scrollable

    @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }

    @Override public boolean getScrollableTracksViewportWidth() { return true; }

    @Override public boolean getScrollableTracksViewportHeight() {
        // Fill the viewport when there is little content, so the background is uniform.
        Container parent = getParent();
        return parent != null && getPreferredSize().height < parent.getHeight();
    }

    @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
        return JBUI.scale(20);
    }

    @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
        return Math.max(JBUI.scale(20),
                (orientation == SwingConstants.VERTICAL ? visible.height : visible.width) - JBUI.scale(20));
    }

    // ------------------------------------------------------------------ rows

    /** One line of the transcript; paints with its own opacity and upward offset while animating. */
    abstract static class Row extends JPanel {
        float alpha = 1f;
        int rise;
        private int cachedWidth = -1;
        private int cachedHeight;
        private Font cachedFont;

        Row() {
            super(null);
            setOpaque(false);
        }

        /**
         * Height this row needs at {@code width}. Measuring wrapped text is costly and layout asks several
         * times per pass (and on every resize step), so the result is kept per width and font.
         */
        final int heightFor(int width) {
            Font font = getFont();
            if (width != cachedWidth || font != cachedFont) {
                cachedHeight = computeHeight(width);
                cachedWidth = width;
                cachedFont = font;
            }
            return cachedHeight;
        }

        abstract int computeHeight(int width);

        @Override
        public void updateUI() {
            super.updateUI();
            cachedWidth = -1;
        }

        @Override
        public void paint(Graphics graphics) {
            if (alpha >= 1f && rise == 0) {
                super.paint(graphics);
                return;
            }
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setComposite(AlphaComposite.SrcOver.derive(Math.max(0f, Math.min(1f, alpha))));
                g.translate(0, rise);
                super.paint(g);
            } finally {
                g.dispose();
            }
        }
    }

    static JBTextArea messageText(String value) {
        JBTextArea text = new JBTextArea(value == null ? "" : value);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setOpaque(false);
        text.setBorder(JBUI.Borders.empty());
        text.setFont(JBUI.Fonts.label());
        return text;
    }

    /** Height of wrapped {@code text} at {@code width}. */
    static int textHeight(JBTextArea text, int width) {
        text.setSize(Math.max(1, width), Short.MAX_VALUE);
        return text.getPreferredSize().height;
    }

    /** Width of the longest hard line, so short questions get a snug bubble. */
    static int naturalWidth(JBTextArea text) {
        FontMetrics metrics = text.getFontMetrics(text.getFont());
        int widest = 0;
        for (String line : text.getText().split("\n", -1)) widest = Math.max(widest, metrics.stringWidth(line));
        return widest + JBUI.scale(2);
    }

    /** Learner turns: right-aligned rounded bubble. Tutor turns: left-aligned text after a small mark. */
    static final class MessageRow extends Row {
        final boolean user;
        final JBTextArea text;
        private final JComponent mark;

        MessageRow(boolean user, String value) {
            this.user = user;
            text = messageText(value);
            text.getAccessibleContext().setAccessibleName(user ? "我的问题" : "导师回答");
            add(text);
            if (user) {
                mark = null;
            } else {
                mark = new TutorMark();
                add(mark);
            }
        }

        private int padX() { return JBUI.scale(12); }

        private int padY() { return JBUI.scale(8); }

        private int markWidth() { return JBUI.scale(14); }

        private int textWidth(int width) {
            if (!user) return Math.max(1, width - markWidth());
            int max = Math.max(JBUI.scale(60), Math.round(width * BUBBLE_MAX_FRACTION)) - padX() * 2;
            return Math.max(1, Math.min(max, naturalWidth(text)));
        }

        @Override
        int computeHeight(int width) {
            int body = textHeight(text, textWidth(width));
            return user ? body + padY() * 2 : body + JBUI.scale(2);
        }

        @Override
        public void doLayout() {
            int width = getWidth();
            int inner = textWidth(width);
            int body = heightFor(width) - (user ? padY() * 2 : JBUI.scale(2));
            if (user) {
                int bubble = inner + padX() * 2;
                text.setBounds(width - bubble + padX(), padY(), inner, body);
            } else {
                mark.setBounds(0, JBUI.scale(3), markWidth(), body);
                text.setBounds(markWidth(), JBUI.scale(1), inner, body);
            }
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (!user) return;
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Rectangle body = text.getBounds();
                int x = body.x - padX();
                int w = body.width + padX() * 2;
                int arc = JBUI.scale(14);
                g.setColor(USER_BUBBLE);
                g.fillRoundRect(x, 0, w, getHeight(), arc, arc);
                g.setColor(USER_BUBBLE_EDGE);
                g.drawRoundRect(x, 0, w - 1, getHeight() - 1, arc, arc);
            } finally {
                g.dispose();
            }
        }
    }

    /** The tutor's small role mark: a short accent stroke, the same motif as 「导师划线」. */
    static final class TutorMark extends JComponent {
        TutorMark() {
            setToolTipText("导师");
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(MentorUi.ACCENT);
                int w = Math.max(2, JBUI.scale(2));
                int h = Math.min(getHeight(), JBUI.scale(14));
                g.fillRoundRect(JBUI.scale(2), 0, w, h, w, w);
            } finally {
                g.dispose();
            }
        }
    }

    /** 「导师划线」 plus the waiting text, aligned with where the tutor's answer will start. */
    static final class WaitingRow extends Row {
        final MentorTraceIndicator indicator;
        private final JBLabel label;

        WaitingRow(String text, MentorTraceIndicator indicator) {
            this.indicator = indicator;
            label = new JBLabel(text);
            label.setForeground(JBColor.GRAY);
            label.setFont(JBUI.Fonts.smallFont());
            add(indicator);
            add(label);
            getAccessibleContext().setAccessibleName(text);
        }

        @Override
        int computeHeight(int width) {
            return Math.max(indicator.getPreferredSize().height, label.getPreferredSize().height) + JBUI.scale(4);
        }

        @Override
        public void doLayout() {
            Dimension mark = indicator.getPreferredSize();
            Dimension text = label.getPreferredSize();
            int height = getHeight();
            indicator.setBounds(0, (height - mark.height) / 2, mark.width, mark.height);
            int x = mark.width + JBUI.scale(8);
            label.setBounds(x, (height - text.height) / 2, Math.max(0, getWidth() - x), text.height);
        }
    }

    static final class PlaceholderRow extends Row {
        private final JBTextArea text;

        PlaceholderRow(String value) {
            text = messageText(value);
            text.setForeground(JBColor.GRAY);
            add(text);
        }

        @Override
        int computeHeight(int width) { return textHeight(text, width); }

        @Override
        public void doLayout() { text.setBounds(0, 0, getWidth(), heightFor(getWidth())); }
    }

    /** Stacks rows top to bottom at the full content width; each row decides its own height. */
    private static final class TranscriptLayout implements LayoutManager {
        @Override public void addLayoutComponent(String name, Component component) {}

        @Override public void removeLayoutComponent(Component component) {}

        private static int contentWidth(Container parent) {
            Insets insets = parent.getInsets();
            int width = parent.getWidth();
            if (width <= 0 && parent.getParent() != null) width = parent.getParent().getWidth();
            return Math.max(JBUI.scale(80), width - insets.left - insets.right);
        }

        private static int gapBefore(Component previous, Component current) {
            if (previous == null) return 0;
            boolean newTurn = current instanceof MessageRow row && row.user;
            return JBUI.scale(newTurn ? 18 : 10);
        }

        @Override
        public Dimension preferredLayoutSize(Container parent) {
            Insets insets = parent.getInsets();
            int width = contentWidth(parent);
            int height = insets.top + insets.bottom;
            Component previous = null;
            for (Component child : parent.getComponents()) {
                if (!(child instanceof Row row)) continue;
                height += gapBefore(previous, child) + row.heightFor(width);
                previous = child;
            }
            return new Dimension(width + insets.left + insets.right, height);
        }

        @Override
        public Dimension minimumLayoutSize(Container parent) {
            return new Dimension(JBUI.scale(80), preferredLayoutSize(parent).height);
        }

        @Override
        public void layoutContainer(Container parent) {
            Insets insets = parent.getInsets();
            int width = contentWidth(parent);
            int y = insets.top;
            Component previous = null;
            for (Component child : parent.getComponents()) {
                if (!(child instanceof Row row)) continue;
                y += gapBefore(previous, child);
                int height = row.heightFor(width);
                row.setBounds(insets.left, y, width, height);
                row.doLayout();
                y += height;
                previous = child;
            }
        }
    }
}
