package com.nhom5.netmonitor.ui;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.plaf.basic.BasicToggleButtonUI;

/** Bảng màu và các hàm tạo thành phần Swing dùng chung cho toàn bộ giao diện NetMonitor. */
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

    /** Tạo nhãn có tọa độ tuyệt đối theo bố cục thiết kế 1440x900. */
    static JLabel label(String text, int x, int y, int w, int h, int size, Color color, boolean bold) {
        JLabel label = new JLabel(text);
        label.setBounds(x, y, w, h);
        label.setForeground(color);
        label.setFont(new Font("Segoe UI", bold ? Font.BOLD : Font.PLAIN, size));
        return label;
    }

    /** Tạo ô nhập liệu nền tối đồng bộ cho màn Connections và Socket Test. */
    static JTextField textField(String text) {
        JTextField field = new JTextField(text);
        field.setBackground(INPUT);
        field.setForeground(WHITE);
        field.setCaretColor(WHITE);
        field.setFont(new Font("Consolas", Font.PLAIN, 13));
        field.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(0, 12, 0, 8)));
        return field;
    }

    /** Áp dụng trạng thái và màu hiển thị của card mạng lên nhãn trạng thái. */
    static void applyCardState(JLabel target, MonitorSession.BandwidthCardState state, String errorMessage) {
        String tooltip = (errorMessage != null && !errorMessage.isBlank()) ? errorMessage : null;
        switch (state) {
            case NO_CARD_SELECTED -> {
                target.setText("Chưa chọn card");
                target.setForeground(MUTED);
                target.setToolTipText(tooltip);
            }
            case WAITING_SAMPLE -> {
                target.setText("Chưa có mẫu");
                target.setForeground(AMBER);
                target.setToolTipText(null);
            }
            case MONITORING -> {
                target.setText("●  Đang nhận mẫu");
                target.setForeground(GREEN);
                target.setToolTipText(null);
            }
            case CARD_LOST -> {
                target.setText("Mất card mạng");
                target.setForeground(RED);
                target.setToolTipText(tooltip != null ? tooltip : "Mất card mạng");
            }
            case READ_ERROR -> {
                target.setText("Lỗi đọc card");
                target.setForeground(RED);
                target.setToolTipText(tooltip != null ? tooltip : "Lỗi đọc card mạng");
            }
        }
    }

    /** Gắn giao diện hover/pressed/selected thống nhất cho nút bấm và nút chuyển trạng thái. */
    static void styleButton(AbstractButton button, Color normal, Color foreground) {
        if (button instanceof JToggleButton) {
            // Dùng BasicToggleButtonUI để nền tùy chỉnh hiển thị đúng trên Windows LookAndFeel.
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

        // Mục lọc chưa chọn dùng chữ mờ; khi di chuột hoặc đang chọn sẽ làm sáng để dễ đọc.
        button.setForeground(toggle && !selected && !hovered ? MUTED : foreground);
    }
}
