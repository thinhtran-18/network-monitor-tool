package com.nhom5.netmonitor.alert;

import java.util.Objects;

/**
 * Bản ghi bất biến mô tả một sự kiện cảnh báo hoặc phát hiện bất thường mạng.
 *
 * <p><b>Vai trò &amp; luồng dữ liệu:</b>
 * <ul>
 *   <li>Được tạo ra bởi {@link AnomalyDetector} khi phát hiện vượt ngưỡng/bất thường,
 *       hoặc bởi {@link AlertManager#triggerManualAlert} khi kiểm thử thủ công.</li>
 *   <li>Đi qua {@link AlertManager} để lưu vào hàng đợi lịch sử trong RAM, phát thông báo ra
 *       {@link AlertNotifier} (SystemTray / Telegram) và chuyển tới các listener giao diện/CSDL.</li>
 *   <li>Tính bất biến giúp truyền an toàn giữa luồng thu thập dữ liệu, luồng gửi HTTP và JavaFX UI.</li>
 * </ul>
 *
 * @param id              mã định danh của cảnh báo (tăng dần trong bộ nhớ hoặc ID từ CSDL)
 * @param timestampMillis thời điểm phát sinh (epoch milliseconds)
 * @param severity        mức độ nghiêm trọng (INFO / WARNING / CRITICAL)
 * @param category        nhóm cảnh báo (vượt ngưỡng băng thông, quét port, IP đen, hệ thống)
 * @param sourceIp        địa chỉ IP liên quan hoặc tên card mạng (rỗng nếu không áp dụng)
 * @param title           tiêu đề ngắn hiển thị trên UI / SystemTray / Telegram
 * @param message         nội dung chi tiết kèm số liệu đo được
 * @param acknowledged    trạng thái người dùng đã xác nhận/đọc hay chưa
 */
public record AlertEvent(
        long id,
        long timestampMillis,
        Severity severity,
        Category category,
        String sourceIp,
        String title,
        String message,
        boolean acknowledged) {

    /** Mức độ nghiêm trọng của cảnh báo dùng cho phân cấp hiển thị và chọn icon SystemTray. */
    public enum Severity {
        INFO("Thông tin"),
        WARNING("Cảnh báo"),
        CRITICAL("Nghiêm trọng");

        private final String label;

        Severity(String label) {
            this.label = label;
        }

        /** Trả về tên hiển thị tiếng Việt của mức độ nghiêm trọng. */
        public String label() {
            return label;
        }
    }

    /** Phân loại nguyên nhân phát sinh cảnh báo. */
    public enum Category {
        BANDWIDTH_THRESHOLD("Vượt ngưỡng băng thông"),
        PORT_SCAN("Phát hiện quét port"),
        BLACKLIST_IP("Truy cập IP đen"),
        SYSTEM("Hệ thống");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        /** Trả về tên hiển thị tiếng Việt của nhóm cảnh báo. */
        public String label() {
            return label;
        }
    }

    /** Compact constructor bảo đảm các trường enum không null và chuỗi null được chuẩn hóa thành rỗng. */
    public AlertEvent {
        Objects.requireNonNull(severity, "severity không được null");
        Objects.requireNonNull(category, "category không được null");
        // Chuẩn hóa chuỗi null thành "" để tránh NullPointerException khi định dạng tin nhắn hoặc hiển thị bảng UI.
        sourceIp = sourceIp == null ? "" : sourceIp;
        title = title == null ? "" : title;
        message = message == null ? "" : message;
    }

    /**
     * Trả về bản sao sự kiện với trạng thái đã đọc/xác nhận mới.
     *
     * @param value {@code true} nếu đã xác nhận, {@code false} nếu chưa đọc
     * @return bản ghi {@link AlertEvent} mới
     */
    public AlertEvent withAcknowledged(boolean value) {
        return new AlertEvent(id, timestampMillis, severity, category, sourceIp, title, message, value);
    }

    /**
     * Trả về bản sao sự kiện với mã ID mới (thường dùng sau khi chèn vào cơ sở dữ liệu).
     *
     * @param newId mã định danh mới
     * @return bản ghi {@link AlertEvent} mới
     */
    public AlertEvent withId(long newId) {
        return new AlertEvent(newId, timestampMillis, severity, category, sourceIp, title, message, acknowledged);
    }
}
