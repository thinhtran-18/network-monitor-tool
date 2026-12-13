package com.nhom5.netmonitor.alert;

import java.util.Objects;

/**
 * Bản ghi bất biến mô tả một sự kiện cảnh báo hoặc phát hiện bất thường mạng.
 *
 * @param id              mã định danh tăng dần của cảnh báo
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

    /** Mức độ nghiêm trọng của cảnh báo. */
    public enum Severity {
        INFO("Thông tin"),
        WARNING("Cảnh báo"),
        CRITICAL("Nghiêm trọng");

        private final String label;

        Severity(String label) {
            this.label = label;
        }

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

        public String label() {
            return label;
        }
    }

    public AlertEvent {
        Objects.requireNonNull(severity, "severity không được null");
        Objects.requireNonNull(category, "category không được null");
        sourceIp = sourceIp == null ? "" : sourceIp;
        title = title == null ? "" : title;
        message = message == null ? "" : message;
    }

    /** Trả về bản sao đã được đánh dấu là đã đọc/xác nhận. */
    public AlertEvent withAcknowledged(boolean value) {
        return new AlertEvent(id, timestampMillis, severity, category, sourceIp, title, message, value);
    }

    /** Trả về bản sao với mã ID mới sau khi lưu vào cơ sở dữ liệu. */
    public AlertEvent withId(long newId) {
        return new AlertEvent(newId, timestampMillis, severity, category, sourceIp, title, message, acknowledged);
    }
}
