package com.nhom5.netmonitor.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.Icon;

/**
 * Biểu tượng vector 24x24 vẽ trực tiếp bằng Java2D cho các nút điều hướng ở thanh bên.
 * <p>
 * Dùng vẽ vector thay vì ảnh PNG giúp biểu tượng luôn sắc nét trên mọi độ phân giải
 * và dễ dàng đổi màu linh hoạt theo trạng thái đang chọn / chưa chọn của nút.
 */
final class SidebarIcon implements Icon {
    /** 4 loại biểu tượng tương ứng với 4 màn hình chức năng của ứng dụng. */
    enum Kind { DASHBOARD, CONNECTIONS, STATISTICS, SOCKET }

    private final Kind kind;
    private final Color color;

    /** Khởi tạo biểu tượng theo loại màn hình và màu nét vẽ mong muốn. */
    SidebarIcon(Kind kind, Color color) {
        this.kind = kind;
        this.color = color;
    }

    @Override public int getIconWidth() { return 24; }
    @Override public int getIconHeight() { return 24; }

    /** Vẽ biểu tượng tại tọa độ (x, y) mà Swing truyền vào khi hiển thị nút. */
    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
        // Tạo bản sao Graphics2D để mọi thay đổi về tọa độ, nét vẽ, màu sắc không ảnh hưởng thành phần khác.
        Graphics2D g = (Graphics2D) graphics.create();
        g.translate(x, y);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(color);
        g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (kind) {
            case DASHBOARD -> drawDashboard(g);
            case CONNECTIONS -> drawConnections(g);
            case STATISTICS -> drawStatistics(g);
            case SOCKET -> drawSocket(g);
        }
        // Giải phóng bản sao ngữ cảnh đồ họa ngay sau khi vẽ xong.
        g.dispose();
    }

    /** Vẽ biểu tượng Dashboard gồm 4 ô vuông bo góc xếp thành lưới 2x2. */
    private static void drawDashboard(Graphics2D g) {
        g.drawRoundRect(3, 3, 7, 7, 2, 2);
        g.drawRoundRect(14, 3, 7, 7, 2, 2);
        g.drawRoundRect(3, 14, 7, 7, 2, 2);
        g.drawRoundRect(14, 14, 7, 7, 2, 2);
    }

    /** Vẽ biểu tượng Connections dạng 3 nút mạng nối với nhau thành hình tam giác. */
    private static void drawConnections(Graphics2D g) {
        g.drawLine(6, 17, 12, 7); g.drawLine(12, 7, 19, 17); g.drawLine(6, 17, 19, 17);
        g.drawOval(3, 14, 6, 6); g.drawOval(9, 3, 6, 6); g.drawOval(16, 14, 6, 6);
    }

    /** Vẽ biểu tượng Statistics dạng biểu đồ 3 cột tăng dần trên trục đáy. */
    private static void drawStatistics(Graphics2D g) {
        g.drawLine(3, 21, 21, 21);
        g.drawRoundRect(5, 13, 3, 8, 1, 1);
        g.drawRoundRect(11, 8, 3, 13, 1, 1);
        g.drawRoundRect(17, 4, 3, 17, 1, 1);
    }

    /** Vẽ biểu tượng Socket Test gồm 2 mũi tên ngược chiều tượng trưng cho truyền và nhận dữ liệu. */
    private static void drawSocket(Graphics2D g) {
        g.drawLine(4, 8, 19, 8); g.drawLine(15, 4, 19, 8); g.drawLine(15, 12, 19, 8);
        g.drawLine(20, 16, 5, 16); g.drawLine(9, 12, 5, 16); g.drawLine(9, 20, 5, 16);
    }
}
