package com.codementor.player;

import java.util.List;

/**
 * Window arithmetic for the floating player, in the same logical units SWT reports for the shell.
 * Presets describe the video viewport; toolbar, window trim and the notes pane are added separately.
 */
public final class PlayerGeometry {
    public static final List<Size> PRESETS = List.of(new Size(480, 270), new Size(640, 360), new Size(960, 540));
    public static final int MIN_VIDEO_WIDTH = 320;
    public static final int MIN_HEIGHT = 200;

    public record Size(int width, int height) {}

    public record Rect(int x, int y, int width, int height) {
        public int right() { return x + width; }

        public int bottom() { return y + height; }

        long overlap(Rect other) {
            long w = Math.max(0, Math.min(right(), other.right()) - Math.max(x, other.x));
            long h = Math.max(0, Math.min(bottom(), other.bottom()) - Math.max(y, other.y));
            return w * h;
        }
    }

    /** Decorations around the video: native trim, toolbar row and the sash between video and notes. */
    public record Chrome(int trimWidth, int trimHeight, int toolbarHeight, int sashWidth) {}

    private PlayerGeometry() {}

    public static Rect forViewport(Rect current, Size viewport, Chrome chrome, boolean notesOpen, int notesWidth, Rect workArea) {
        int width = viewport.width() + chrome.trimWidth() + (notesOpen ? notesWidth + chrome.sashWidth() : 0);
        int height = viewport.height() + chrome.trimHeight() + chrome.toolbarHeight();
        return clamp(new Rect(current.x(), current.y(), width, height), workArea);
    }

    /**
     * Opening notes keeps the video width when the monitor allows it: grow to the right, then shift left,
     * and shrink only when the work area is narrower than video plus notes.
     */
    public static Rect openNotes(Rect shell, int notesWidth, Chrome chrome, Rect workArea) {
        int desired = shell.width() + notesWidth + chrome.sashWidth();
        if (desired > workArea.width()) return new Rect(workArea.x(), shell.y(), workArea.width(), shell.height());
        int x = shell.x();
        if (x + desired > workArea.right()) x = workArea.right() - desired;
        if (x < workArea.x()) x = workArea.x();
        return new Rect(x, shell.y(), desired, shell.height());
    }

    /**
     * Closing notes returns to the bounds before they opened when the window was not moved meanwhile;
     * otherwise it keeps the position and restores the earlier video width.
     */
    public static Rect closeNotes(Rect shell, Rect afterOpen, Rect beforeOpen, int priorVideoWidth, Chrome chrome, Rect workArea) {
        if (beforeOpen != null && shell.equals(afterOpen)) return clamp(beforeOpen, workArea);
        int width = Math.max(MIN_VIDEO_WIDTH, priorVideoWidth) + chrome.trimWidth();
        return clamp(new Rect(shell.x(), shell.y(), width, shell.height()), workArea);
    }

    /** Puts saved bounds on the monitor they overlap most, or on the primary one if that monitor is gone. */
    public static Rect restore(Rect saved, List<Rect> workAreas, Rect primary) {
        Rect best = null;
        long bestOverlap = 0;
        for (Rect area : workAreas) {
            long overlap = saved.overlap(area);
            if (overlap > bestOverlap) {
                best = area;
                bestOverlap = overlap;
            }
        }
        if (best == null) {
            Rect area = primary;
            int width = Math.min(saved.width(), area.width());
            int height = Math.min(saved.height(), area.height());
            return clamp(new Rect(area.x() + (area.width() - width) / 2, area.y() + (area.height() - height) / 2,
                    width, height), area);
        }
        return clamp(saved, best);
    }

    public static Rect clamp(Rect rect, Rect area) {
        int width = Math.max(Math.min(rect.width(), area.width()), Math.min(MIN_VIDEO_WIDTH, area.width()));
        int height = Math.max(Math.min(rect.height(), area.height()), Math.min(MIN_HEIGHT, area.height()));
        int x = Math.max(area.x(), Math.min(rect.x(), area.right() - width));
        int y = Math.max(area.y(), Math.min(rect.y(), area.bottom() - height));
        return new Rect(x, y, width, height);
    }

    /** Default bounds: the middle preset near the top right of the work area. */
    public static Rect initial(Rect workArea, Chrome chrome) {
        Size size = PRESETS.get(1);
        int width = size.width() + chrome.trimWidth();
        int height = size.height() + chrome.trimHeight() + chrome.toolbarHeight();
        return clamp(new Rect(workArea.right() - width - 40, workArea.y() + 80, width, height), workArea);
    }
}
