package com.nhom5.netmonitor.core;

/**
 * Interface lắng nghe sự kiện cập nhật băng thông từ {@code BandwidthMonitor}.
 *
 * <p>Lưu ý: các phương thức của listener được gọi trên thread nền đang lấy mẫu,
 * không phải Event Dispatch Thread (EDT) của Swing. Nếu cập nhật UI, lớp triển khai
 * cần tự chuyển sang EDT bằng {@code SwingUtilities.invokeLater(...)}.
 */
@FunctionalInterface
public interface BandwidthListener {

    /**
     * Được gọi mỗi khi có mẫu băng thông mới cho một card mạng đang theo dõi.
     *
     * @param sample dữ liệu băng thông vừa đo được
     */
    void onBandwidthSample(BandwidthSample sample);

    /**
     * Được gọi khi xảy ra lỗi trong quá trình lấy mẫu (ví dụ: không đọc được card hoặc card bị ngắt).
     * Mặc định bỏ qua để các listener đơn giản không bắt buộc phải cài đặt.
     *
     * @param interfaceId mã card gặp lỗi, hoặc {@code null} nếu lỗi xảy ra ở vòng lặp chung
     * @param error       ngoại lệ mô tả nguyên nhân lỗi
     */
    default void onBandwidthError(String interfaceId, Throwable error) {
    }
}

