package com.nhom5.netmonitor.ui;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.plaf.basic.BasicToggleButtonUI;
import javax.swing.table.JTableHeader;

/**
 * Bảng màu (Dark Theme), thành phần thẻ bo góc ({@link SurfacePanel}) và các hàm tiện ích
 * tạo/định kiểu thành phần Swing dùng chung cho toàn bộ NetMonitor.
 * <p>
 * Tập trung toàn bộ hằng số màu, thẻ nền và logic tạo nút/nhãn/bảng tại một chỗ giúp giao diện 7 màn hình đồng nhất
 * và dễ chỉnh sửa khi cần đổi phong cách.
 */
final class UiTheme {
    // --- Màu nền và đường viền bố cục ---
    static final Color BG = new Color(11, 18, 32);
    static final Color SIDEBAR = new Color(17, 29, 48);
    static final Color CARD = new Color(24, 38, 60);
    static final Color EDGE = new Color(37, 52, 75);
    static final Color INPUT = new Color(14, 26, 43);

    // --- Màu chữ ---
    static final Color WHITE = new Color(241, 245, 249);
    static final Color MUTED = new Color(148, 163, 184);

    // --- Màu nút bấm và thanh điều hướng theo trạng thái tương tác ---
    static final Color BLUE = new Color(37, 99, 235);
    static final Color BLUE_HOVER = new Color(59, 130, 246);
    static final Color BLUE_PRESSED = new Color(29, 78, 216);
    static final Color BUTTON_HOVER = new Color(38, 56, 82);
    static final Color BUTTON_PRESSED = new Color(48, 69, 99);
    static final Color NAV_HOVER = new Color(26, 42, 66);
    static final Color NAV_SELECTED = new Color(32, 49, 79);

    // --- Màu ngữ nghĩa cho biểu đồ và trạng thái kết nối ---
    static final Color TEAL = new Color(45, 212, 191);
    static final Color UPLOAD = new Color(96, 165, 250);
    static final Color GREEN = new Color(34, 197, 94);
    static final Color AMBER = new Color(245, 158, 11);
    static final Color RED = new Color(248, 113, 113);
    static final Color DISABLED = new Color(71, 85, 105);

    /** Lớp tiện ích thuần static, không cho phép khởi tạo đối tượng. */
    private UiTheme() { }

    /** Tạo nhãn có tọa độ tuyệt đối theo bố cục thiết kế 1440x900 với font Segoe UI. */
    static JLabel label(String text, int x, int y, int w, int h, int size, Color color, boolean bold) {
        JLabel label = new JLabel(text);
        label.setBounds(x, y, w, h);
        label.setForeground(color);
        label.setFont(new Font("Segoe UI", bold ? Font.BOLD : Font.PLAIN, size));
        return label;
    }

    /**
     * Tạo ô nhập liệu nền tối đồng bộ cho màn Connections và Socket Test.
     * Dùng font đơn cách (Consolas) để các giá trị IP, cổng (port) và từ khóa lọc thẳng hàng, dễ đọc.
     */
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

    /**
     * Cấu hình bảng dữ liệu ({@link JTable}) theo phong cách Dark Theme thống nhất trên toàn ứng dụng:
     * màu nền, lưới ngang, chiều cao dòng, font chữ ô/tiêu đề, màu vùng chọn và độ rộng ưu tiên từng cột.
     * <p>
     * Hàm chỉ thiết lập khung bảng chung; từng màn hình tự gắn {@code DefaultTableCellRenderer} riêng
     * nếu cần tô màu theo trạng thái nghiệp vụ của từng cột.
     *
     * @param table      bảng cần định kiểu
     * @param rowHeight  chiều cao mỗi dòng (px)
     * @param cellFont   font chữ cho các ô dữ liệu
     * @param headerFont font chữ cho thanh tiêu đề cột
     * @param widths     mảng độ rộng ưu tiên (px) tương ứng các cột; bỏ qua nếu {@code null}
     */
    static void styleDarkTable(JTable table, int rowHeight, Font cellFont, Font headerFont, int[] widths) {
        table.setBackground(CARD);
        table.setForeground(WHITE);
        table.setGridColor(EDGE);
        table.setRowHeight(rowHeight);
        table.setFont(cellFont);
        table.setSelectionBackground(NAV_SELECTED);
        table.setSelectionForeground(WHITE);
        // Ẩn đường kẻ dọc để giao diện bảng thoáng, chỉ giữ đường phân cách ngang mảnh.
        table.setShowVerticalLines(false);

        JTableHeader header = table.getTableHeader();
        header.setBackground(SIDEBAR);
        header.setForeground(MUTED);
        header.setFont(headerFont);
        // Khóa kéo-thả đổi vị trí cột để không làm lệch chỉ số cột trong TableModel và Renderer.
        header.setReorderingAllowed(false);

        if (widths != null) {
            for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) {
                table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            }
        }
    }

    /**
     * Áp dụng nội dung, màu sắc và tooltip tương ứng với trạng thái hoạt động của card mạng lên nhãn hiển thị.
     * Khi có lỗi, tooltip sẽ chứa thông điệp lỗi chi tiết để người dùng rê chuột xem thêm.
     */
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

    /**
     * Gắn phong cách nền tối và hiệu ứng hover/pressed/selected/disabled thống nhất cho nút bấm ({@code JButton})
     * và nút chuyển trạng thái ({@code JToggleButton}).
     * <p>
     * Lắng nghe {@code ButtonModel.addChangeListener} để tự động đổi màu nền/chữ mỗi khi trạng thái nút thay đổi.
     */
    static void styleButton(AbstractButton button, Color normal, Color foreground) {
        if (button instanceof JToggleButton) {
            // Dùng BasicToggleButtonUI để nền tùy chỉnh hiển thị đúng trên Windows LookAndFeel (vốn hay ghi đè màu nền).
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
        // Áp dụng màu ngay lập tức cho trạng thái ban đầu trước khi có sự kiện chuột đầu tiên.
        updateButtonState(button, normal, foreground);
    }

    /**
     * Cập nhật màu nền và màu chữ của nút theo thứ tự ưu tiên:
     * vô hiệu hóa (disabled) → đang nhấn giữ (pressed & armed) → đang rê chuột (hover) → trạng thái mặc định/đang chọn.
     */
    private static void updateButtonState(AbstractButton button, Color normal, Color foreground) {
        if (!button.isEnabled()) {
            button.setBackground(DISABLED);
            button.setForeground(MUTED);
            return;
        }

        boolean toggle = button instanceof JToggleButton;
        boolean selected = toggle && ((JToggleButton) button).isSelected();
        // Kiểm tra cả isPressed() và isArmed() để chỉ đổi màu nhấn khi con trỏ vẫn nằm trong phạm vi nút.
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

    /**
     * Thẻ nền tối bo góc (card) dùng chung để gom nhóm nội dung trên các màn hình NetMonitor.
     * <p>
     * Panel đặt {@code setOpaque(false)} để 4 góc ngoài đường bo tròn trong suốt,
     * giúp hiện đúng màu nền phía sau mà không bị viền vuông thừa.
     */
    static class SurfacePanel extends JPanel {
        /** Tạo thẻ bo góc dùng bố cục tọa độ tuyệt đối ({@code null} layout) tại vị trí chỉ định. */
        SurfacePanel(int x, int y, int width, int height) {
            setLayout(null);
            setBounds(x, y, width, height);
            setOpaque(false);
        }

        /** Vẽ nền thẻ bo tròn 10px kèm viền mảnh, sau đó để Swing vẽ tiếp các thành phần con bên trên. */
        @Override protected void paintComponent(Graphics graphics) {
            // Tạo bản sao Graphics2D để bật khử răng cưa mà không ảnh hưởng ngữ cảnh vẽ của component khác.
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // Trừ 1px ở chiều rộng và chiều cao để nét viền phải/dưới nằm trọn trong khung, không bị cắt.
            g.setColor(CARD);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
            g.setColor(EDGE);
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
            g.dispose();
            super.paintComponent(graphics);
        }
    }
}
