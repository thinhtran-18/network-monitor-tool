package com.nhom5.netmonitor.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Rectangle;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.IdentityHashMap;
import java.util.Map;
import javax.swing.JPanel;

/**
 * Lớp cha cho 4 màn hình nội dung (Dashboard, Connections, Statistics, Socket Test)
 * đặt bên trong cửa sổ chính dùng chung {@link MonitorWindow}.
 * <p>
 * Mỗi màn hình con thiết kế các thành phần theo tọa độ chuẩn 1440x900 (đã tính cả sidebar và header).
 * Lớp này tự động dịch tọa độ sang vùng nội dung và co giãn theo chiều ngang khi cửa sổ nhỏ hơn 1440px.
 */
abstract class MonitorFrame extends JPanel {
    /** Chiều rộng cố định của thanh điều hướng bên trái (pixel). */
    static final int SIDEBAR_WIDTH = 240;
    /** Chiều cao cố định của thanh tiêu đề phía trên (pixel). */
    static final int HEADER_HEIGHT = 64;

    protected final MonitorSession session;
    private final String pageTitle;
    private final int pageIndex;
    /** Kích thước vùng nội dung chuẩn sau khi trừ sidebar và header (mặc định 1200x836). */
    private final int logicalWidth;
    private final int logicalHeight;
    /**
     * Lưu vị trí và font gốc của từng Component con trước khi co giãn.
     * Dùng {@code IdentityHashMap} để so sánh theo tham chiếu đối tượng, tránh xung đột khi component ghi đè {@code equals}.
     */
    private final Map<Component, OriginalState> original = new IdentityHashMap<>();
    private boolean responsiveReady;

    /** Khởi tạo khung trang nội dung với kích thước thiết kế gốc (thường là 1440x900). */
    MonitorFrame(MonitorSession session, String pageTitle, int pageIndex, int frameWidth, int frameHeight) {
        this.session = session;
        this.pageTitle = pageTitle;
        this.pageIndex = pageIndex;
        this.logicalWidth = Math.max(1, frameWidth - SIDEBAR_WIDTH);
        this.logicalHeight = Math.max(1, frameHeight - HEADER_HEIGHT);
        setLayout(null);
        setOpaque(true);
        setBackground(UiTheme.BG);
        setPreferredSize(new Dimension(logicalWidth, logicalHeight));
        setMinimumSize(new Dimension(0, logicalHeight));
    }

    /**
     * Thêm thành phần vào trang sau khi quy đổi tọa độ thiết kế 1440x900 sang hệ tọa độ vùng nội dung
     * (dịch trái {@value #SIDEBAR_WIDTH}px và dịch lên {@value #HEADER_HEIGHT}px).
     */
    protected final void addPageComponent(Component component) {
        Rectangle bounds = component.getBounds();
        bounds.translate(-SIDEBAR_WIDTH, -HEADER_HEIGHT);
        component.setBounds(bounds);
        add(component);
    }

    /** Trả về tiêu đề hiển thị trên thanh Header khi trang này đang được mở. */
    final String pageTitle() { return pageTitle; }
    /** Trả về chỉ số trang (0..3) tương ứng với thứ tự trên thanh Sidebar. */
    final int pageIndex() { return pageIndex; }
    /** Trả về chiều rộng thiết kế chuẩn của vùng nội dung. */
    final int logicalWidth() { return logicalWidth; }

    /**
     * Chụp lại toàn bộ tọa độ và cỡ chữ gốc của cây thành phần con trước khi bật chế độ co giãn responsive.
     * Gọi một lần sau khi màn hình con đã tạo xong tất cả component.
     */
    final void prepareResponsiveLayout() {
        original.clear();
        capture(this);
        responsiveReady = true;
        revalidate();
    }

    /** Duyệt đệ quy cây component để ghi nhận kích thước và font ban đầu vào bản đồ {@link #original}. */
    private void capture(Container parent) {
        for (Component child : parent.getComponents()) {
            original.put(child, new OriginalState(child.getBounds(), child.getFont()));
            if (child instanceof Container container) capture(container);
        }
    }

    /**
     * Được Swing tự động gọi mỗi khi kích thước panel thay đổi (VD: phóng to/thu nhỏ cửa sổ).
     * Tính tỷ lệ co ngang {@code scale <= 1.0} dựa trên chiều rộng thực tế so với {@link #logicalWidth},
     * rồi áp dụng lên toàn bộ thành phần con để không bị tràn hoặc cắt nội dung trên màn hình nhỏ.
     */
    @Override
    public void doLayout() {
        if (!responsiveReady || getWidth() <= 0) return;
        // Chỉ thu nhỏ khi cửa sổ hẹp hơn chiều rộng thiết kế chuẩn (scale <= 1.0), không phóng to quá 100%.
        double scale = Math.min(1.0, getWidth() / (double) logicalWidth);
        if (scale <= 0) return;
        applyScale(this, scale);
    }

    /**
     * Co giãn tọa độ X, chiều rộng và cỡ chữ theo tỷ lệ {@code scale} dựa trên trạng thái gốc
     * (không tính chồng lên kích thước đã co trước đó nên không bị lệch do làm tròn).
     * Chiều cao và tọa độ Y được giữ nguyên để thanh cuộn dọc hoạt động ổn định.
     */
    private void applyScale(Container parent, double scale) {
        for (Component child : parent.getComponents()) {
            OriginalState state = original.get(child);
            if (state == null) continue;
            // Chỉ tự chỉnh bounds cho các container dùng null-layout; container có LayoutManager sẽ tự sắp xếp.
            if (parent.getLayout() == null) {
                Rectangle bounds = state.bounds();
                child.setBounds((int) Math.round(bounds.x * scale), bounds.y,
                        Math.max(1, (int) Math.round(bounds.width * scale)), bounds.height);
            }
            Font font = state.font();
            if (font != null) {
                // Giữ cỡ chữ tối thiểu 9pt để chữ vẫn đọc được khi cửa sổ bị thu rất nhỏ.
                child.setFont(font.deriveFont(Math.max(9f, font.getSize2D() * (float) scale)));
            }
            if (child instanceof Container container) applyScale(container, scale);
        }
    }

    /** Chuyển tiếp thông tin trạng thái và mốc thời gian cập nhật lên thanh Header thông qua session. */
    final void showStatus(String status, long timestamp) {
        session.showStatus(this, status, timestamp);
    }

    /** Định dạng mốc thời gian epoch millis thành chuỗi HH:mm:ss theo múi giờ hệ thống. */
    static String formatTime(long timestamp) {
        return DateTimeFormatter.ofPattern("HH:mm:ss")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(timestamp));
    }

    /** Bản ghi lưu bất biến kích thước và font gốc của một thành phần giao diện. */
    private record OriginalState(Rectangle bounds, Font font) { }
}