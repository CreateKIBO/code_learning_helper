package com.codementor.player;

import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Display;

import java.util.ArrayList;
import java.util.List;

/**
 * Owns all native SWT {@link Color} handles allocated for {@link WindowsFloatingPlayer}, ensuring old
 * theme colors are disposed atomically on theme switch and player teardown. SWT thread only.
 */
final class SwtPlayerTheme {
    private final List<Color> allocated = new ArrayList<>();
    private CoursePlayerHost.Theme applied;
    private Color bg;
    private Color fg;
    private Color muted;
    private Color divider;
    private Color hoverBg;
    private Color activeBg;
    private Color activeBorder;
    private Color editorBg;
    private Color editorFg;
    private Color link;

    CoursePlayerHost.Theme applied() { return applied; }

    Color bg() { return bg; }

    Color fg() { return fg; }

    Color muted() { return muted; }

    Color divider() { return divider; }

    Color hoverBg() { return hoverBg; }

    Color activeBg() { return activeBg; }

    Color activeBorder() { return activeBorder; }

    Color editorBg() { return editorBg; }

    Color editorFg() { return editorFg; }

    Color link() { return link; }

    /** Allocates the new theme's colors and returns the previous colors so callers dispose them after re-theming widgets. */
    List<Color> rebuild(Display display, CoursePlayerHost.Theme theme) {
        List<Color> previous = allocated.isEmpty() ? List.of() : List.copyOf(allocated);
        allocated.clear();
        applied = theme;
        bg = color(display, theme.background());
        fg = color(display, theme.foreground());
        muted = color(display, theme.muted());
        divider = color(display, blend(theme.background(), theme.muted(), 0.30));
        hoverBg = color(display, blend(theme.background(), theme.foreground(), 0.12));
        activeBg = color(display, blend(theme.background(), theme.link(), 0.24));
        activeBorder = color(display, blend(theme.background(), theme.link(), 0.62));
        editorBg = color(display, theme.editorBackground());
        editorFg = color(display, theme.editorForeground());
        link = color(display, theme.link());
        return previous;
    }

    static void disposeColors(List<Color> colors) {
        for (Color color : colors) {
            if (!color.isDisposed()) color.dispose();
        }
    }

    void dispose() {
        disposeColors(allocated);
        allocated.clear();
        applied = null;
        bg = null;
        fg = null;
        muted = null;
        divider = null;
        hoverBg = null;
        activeBg = null;
        activeBorder = null;
        editorBg = null;
        editorFg = null;
        link = null;
    }

    private Color color(Display display, int rgb) {
        Color created = new Color(display, rgb >> 16 & 0xFF, rgb >> 8 & 0xFF, rgb & 0xFF);
        allocated.add(created);
        return created;
    }

    static boolean isDark(int rgb) {
        int r = rgb >> 16 & 0xFF;
        int g = rgb >> 8 & 0xFF;
        int b = rgb & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000 < 128;
    }

    static int blend(int baseRgb, int mixRgb, double ratio) {
        int r = (int) Math.round((baseRgb >> 16 & 0xFF) * (1 - ratio) + (mixRgb >> 16 & 0xFF) * ratio);
        int g = (int) Math.round((baseRgb >> 8 & 0xFF) * (1 - ratio) + (mixRgb >> 8 & 0xFF) * ratio);
        int b = (int) Math.round((baseRgb & 0xFF) * (1 - ratio) + (mixRgb & 0xFF) * ratio);
        return (Math.max(0, Math.min(255, r)) << 16)
                | (Math.max(0, Math.min(255, g)) << 8)
                | Math.max(0, Math.min(255, b));
    }
}
