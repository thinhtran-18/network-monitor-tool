package com.nhom5.netmonitor.ui;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JToggleButton;
import javax.swing.plaf.basic.BasicToggleButtonUI;

/** Shared colors and helpers for the NetMonitor Swing views. */
final class UiTheme {
    static final Color BG = new Color(11, 18, 32);
    static final Color SIDEBAR = new Color(17, 29, 48);
    static final Color CARD = new Color(24, 38, 60);
    static final Color EDGE = new Color(37, 52, 75);
    static final Color INPUT = new Color(14, 26, 43);
    static final Color WHITE = new Color(241, 245, 249);
    static final Color MUTED = new Color(148, 163, 184);
    static final Color BLUE = new Color(37, 99, 235);
    static final Color BLUE_HOVER = new Color(59, 130, 246);
    static final Color BLUE_PRESSED = new Color(29, 78, 216);
    static final Color BUTTON_HOVER = new Color(38, 56, 82);
    static final Color BUTTON_PRESSED = new Color(48, 69, 99);
    static final Color NAV_HOVER = new Color(26, 42, 66);
    static final Color NAV_SELECTED = new Color(32, 49, 79);
    static final Color TEAL = new Color(45, 212, 191);
    static final Color UPLOAD = new Color(96, 165, 250);
    static final Color GREEN = new Color(34, 197, 94);
    static final Color AMBER = new Color(245, 158, 11);
    static final Color RED = new Color(248, 113, 113);
    static final Color DISABLED = new Color(71, 85, 105);

    private UiTheme() { }

    static JLabel label(String text, int x, int y, int w, int h, int size, Color color, boolean bold) {
        JLabel label = new JLabel(text);
        label.setBounds(x, y, w, h);
        label.setForeground(color);
        label.setFont(new Font("Segoe UI", bold ? Font.BOLD : Font.PLAIN, size));
        return label;
    }

    static void styleButton(AbstractButton button, Color normal, Color foreground) {
        if (button instanceof JToggleButton) {
            button.setUI(new BasicToggleButtonUI());
        }
        button.setBackground(normal);
        button.setOpaque(true);
        button.setContentAreaFilled(true);
        button.setBorderPainted(true);
        button.setFocusPainted(false);
        button.setRolloverEnabled(true);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(0, 10, 0, 10)));
        button.getModel().addChangeListener(event -> updateButtonState(button, normal, foreground));
        updateButtonState(button, normal, foreground);
    }

    private static void updateButtonState(AbstractButton button, Color normal, Color foreground) {
        if (!button.isEnabled()) {
            button.setBackground(DISABLED);
            button.setForeground(MUTED);
            return;
        }

        boolean toggle = button instanceof JToggleButton;
        boolean selected = toggle && ((JToggleButton) button).isSelected();
        boolean pressed = button.getModel().isPressed() && button.getModel().isArmed();
        boolean hovered = button.getModel().isRollover();
        Color base = selected ? BLUE : normal;

        if (pressed) {
            button.setBackground(selected ? BLUE_PRESSED : BUTTON_PRESSED);
        } else if (hovered) {
            button.setBackground(selected ? BLUE_HOVER : BUTTON_HOVER);
        } else {
            button.setBackground(base);
        }

        // Unselected filter choices use the same muted ink as the Figma mockup.
        // Hover/selected states brighten the text so labels remain readable.
        button.setForeground(toggle && !selected && !hovered ? MUTED : foreground);
    }
}
