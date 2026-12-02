package com.codementor.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import javax.swing.JComponent;

/** FlowLayout whose preferred height includes wrapped rows inside a narrow tool window. */
final class WrapLayout extends FlowLayout {
    private int previousWidth = -1;
    private int previousPreferredHeight = -1;

    WrapLayout(int align, int horizontalGap, int verticalGap) {
        super(align, horizontalGap, verticalGap);
    }

    @Override
    public void layoutContainer(Container target) {
        super.layoutContainer(target);
        int width = target.getWidth();
        if (width != previousWidth) {
            previousWidth = width;
            int nextHeight = preferredLayoutSize(target).height;
            // Only cascade revalidation when wrapping actually changes the row height.
            if (nextHeight != previousPreferredHeight) {
                previousPreferredHeight = nextHeight;
                if (target instanceof JComponent component) component.revalidate();
            }
        }
    }

    @Override
    public Dimension preferredLayoutSize(Container target) {
        synchronized (target.getTreeLock()) {
            int width = target.getWidth();
            Container ancestor = target;
            while (width <= 0 && ancestor.getParent() != null) {
                ancestor = ancestor.getParent();
                width = ancestor.getWidth();
            }
            Insets insets = target.getInsets();
            int horizontalPadding = insets.left + insets.right + getHgap() * 2;
            int available = width > 0 ? Math.max(1, width - horizontalPadding) : Integer.MAX_VALUE;
            int rowWidth = 0;
            int rowHeight = 0;
            int contentWidth = 0;
            int contentHeight = 0;
            for (Component component : target.getComponents()) {
                if (!component.isVisible()) continue;
                Dimension size = component.getPreferredSize();
                int gap = rowWidth == 0 ? 0 : getHgap();
                if (rowWidth > 0 && rowWidth + gap + size.width > available) {
                    contentWidth = Math.max(contentWidth, rowWidth);
                    contentHeight += rowHeight + getVgap();
                    rowWidth = 0;
                    rowHeight = 0;
                    gap = 0;
                }
                rowWidth += gap + size.width;
                rowHeight = Math.max(rowHeight, size.height);
            }
            return new Dimension(Math.max(contentWidth, rowWidth) + horizontalPadding,
                    contentHeight + rowHeight + insets.top + insets.bottom + getVgap() * 2);
        }
    }

    @Override
    public Dimension minimumLayoutSize(Container target) {
        Dimension preferred = preferredLayoutSize(target);
        return new Dimension(0, preferred.height);
    }
}
