package com.codementor.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.Dimension;
import java.awt.FlowLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WrapLayoutTest {
    @Test
    void preferredHeightContainsEveryWrappedButtonAndShrinksOnResize() {
        JPanel panel = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 4));
        for (int i = 0; i < 4; i++) {
            JButton button = new JButton("Action " + i);
            button.setPreferredSize(new Dimension(100, 28));
            panel.add(button);
        }
        panel.setSize(230, 200);
        int narrowHeight = panel.getPreferredSize().height;
        panel.setSize(230, narrowHeight);
        panel.doLayout();
        for (var button : panel.getComponents()) {
            assertTrue(button.getY() + button.getHeight() <= narrowHeight);
            assertTrue(button.getX() + button.getWidth() <= panel.getWidth());
        }
        panel.setSize(460, 200);
        assertTrue(panel.getPreferredSize().height < narrowHeight);
        panel.getComponent(0).setVisible(false);
        panel.setSize(230, 200);
        assertEquals(narrowHeight, panel.getPreferredSize().height);
        panel.getComponent(1).setVisible(false);
        assertTrue(panel.getPreferredSize().height < narrowHeight);
    }
}
