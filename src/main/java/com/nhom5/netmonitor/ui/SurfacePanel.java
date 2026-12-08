package com.nhom5.netmonitor.ui;

import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.JPanel;

/**
 * Thẻ nền tối bo góc (card) dùng chung để gom nhóm nội dung trên các màn hình NetMonitor.
 * <p>
 * Panel đặt {@code setOpaque(false)} để 4 góc ngoài đường bo tròn trong suốt,
 * giúp hiện đúng màu nền phía sau mà không bị viền vuông thừa.
 */
class SurfacePanel extends JPanel {
    /** Tạo thẻ bo góc dùng bố cục tọa độ tuyệt đối ({@code null} layout) tại vị trí chỉ định. */
    SurfacePanel(int x, int y, int width, int height) {
        setLayout(null);
        setBounds(x, y, width, height);
        setOpaque(false);
    }

    /** Vẽ nền thẻ bo tròn 10px kèm viền mảnh, sau đó để Swing vẽ tiếp các thành phần con bên trên. */
    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        // Trừ 1px ở chiều rộng và chiều cao để nét viền phải/dưới nằm trọn trong khung, không bị cắt.
        g.setColor(UiTheme.CARD);
        g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
        g.setColor(UiTheme.EDGE);
        g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
        g.dispose();
        super.paintComponent(graphics);
    }
}
