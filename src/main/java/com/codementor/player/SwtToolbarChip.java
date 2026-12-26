package com.codementor.player;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;

/**
 * Theme-aware rounded toolbar button for the Windows SWT floating player. Replaces native Win32
 * ToolBar items, which draw an unreadable light halftone checkerboard on checked buttons under dark themes.
 */
final class SwtToolbarChip extends Canvas {
    private static final int PAD_X = 9;
    private static final int PAD_Y = 4;

    private String text;
    private final boolean toggle;
    private final Runnable onClick;
    private boolean selected;
    private boolean hovered;
    private boolean pressed;
    private String measuredText;
    private Font measuredFont;
    private Point measuredExtent;
    private Color bg;
    private Color fg;
    private Color muted;
    private Color hoverBg;
    private Color activeBg;
    private Color activeBorder;

    SwtToolbarChip(Composite parent, String text, boolean toggle, String tooltip, Runnable onClick) {
        super(parent, SWT.DOUBLE_BUFFERED);
        this.text = text;
        this.toggle = toggle;
        this.onClick = onClick;
        setToolTipText(tooltip);
        addListener(SWT.Paint, event -> paint(event.gc));
        addListener(SWT.MouseEnter, event -> {
            hovered = true;
            updateCursor();
            redraw();
        });
        addListener(SWT.MouseExit, event -> {
            hovered = false;
            pressed = false;
            redraw();
        });
        addListener(SWT.MouseDown, event -> {
            if (event.button == 1 && isEnabled()) {
                pressed = true;
                redraw();
            }
        });
        addListener(SWT.MouseUp, event -> {
            if (event.button == 1 && pressed) {
                pressed = false;
                boolean inside = getClientArea().contains(event.x, event.y);
                if (inside && isEnabled()) activate();
                else redraw();
            }
        });
        addListener(SWT.KeyDown, event -> {
            if (isEnabled() && (event.character == ' ' || event.keyCode == SWT.CR || event.keyCode == SWT.KEYPAD_CR)) {
                activate();
            }
        });
    }

    void applyTheme(SwtPlayerTheme palette) {
        applyTheme(palette.bg(), palette.fg(), palette.muted(), palette.hoverBg(), palette.activeBg(), palette.activeBorder());
    }

    void applyTheme(Color background, Color foreground, Color mutedColor,
                    Color hoverBackground, Color activeBackground, Color activeBorderColor) {
        this.bg = background;
        this.fg = foreground;
        this.muted = mutedColor;
        this.hoverBg = hoverBackground;
        this.activeBg = activeBackground;
        this.activeBorder = activeBorderColor;
        setBackground(background);
        setForeground(foreground);
        redraw();
    }

    String getText() { return text; }

    void setText(String value) {
        if (value == null || value.equals(text)) return;
        text = value;
        if (!getParent().isDisposed()) getParent().layout(true);
        redraw();
    }

    boolean getSelection() { return selected; }

    void setSelection(boolean value) {
        if (selected == value) return;
        selected = value;
        redraw();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) {
            hovered = false;
            pressed = false;
        }
        updateCursor();
        redraw();
    }

    @Override
    public Point computeSize(int wHint, int hHint, boolean changed) {
        Font font = getFont();
        if (changed || measuredExtent == null || !text.equals(measuredText) || font != measuredFont) {
            GC gc = new GC(this);
            try {
                measuredExtent = gc.textExtent(text);
                measuredText = text;
                measuredFont = font;
            } finally {
                gc.dispose();
            }
        }
        int width = wHint == SWT.DEFAULT ? measuredExtent.x + PAD_X * 2 : wHint;
        int height = hHint == SWT.DEFAULT ? measuredExtent.y + PAD_Y * 2 : hHint;
        return new Point(width, height);
    }

    private void activate() {
        if (toggle) selected = !selected;
        redraw();
        onClick.run();
    }

    private void updateCursor() {
        setCursor(isEnabled() ? getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
    }

    private void paint(GC gc) {
        gc.setAntialias(SWT.ON);
        gc.setTextAntialias(SWT.ON);
        Rectangle area = getClientArea();
        if (bg != null) {
            gc.setBackground(bg);
            gc.fillRectangle(area);
        }
        if (isEnabled() && area.width > 2 && area.height > 2) {
            if (selected && activeBg != null) {
                gc.setBackground(activeBg);
                gc.fillRoundRectangle(0, 0, area.width - 1, area.height - 1, 6, 6);
                if (activeBorder != null) {
                    gc.setForeground(activeBorder);
                    gc.drawRoundRectangle(0, 0, area.width - 1, area.height - 1, 6, 6);
                }
            } else if ((hovered || pressed) && hoverBg != null) {
                gc.setBackground(hoverBg);
                gc.fillRoundRectangle(0, 0, area.width - 1, area.height - 1, 6, 6);
            }
        }
        Color textColor = isEnabled() ? fg : muted;
        if (textColor != null) gc.setForeground(textColor);
        Point extent = gc.textExtent(text);
        int x = Math.max(0, (area.width - extent.x) / 2);
        int y = Math.max(0, (area.height - extent.y) / 2);
        gc.drawText(text, x, y, true);
    }
}
