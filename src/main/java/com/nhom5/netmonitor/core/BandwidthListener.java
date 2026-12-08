package com.nhom5.netmonitor.core;

/** Nhận sự kiện cập nhật băng thông. Được gọi trên thread nền, không phải EDT. */
@FunctionalInterface
public interface BandwidthListener {

    /** Có mẫu băng thông mới cho một card. */
    void onBandwidthSample(BandwidthSample sample);

    /** Có lỗi khi lấy mẫu (mặc định bỏ qua). */
    default void onBandwidthError(String interfaceId, Throwable error) {
    }

    /** Card vừa đọc được trở lại sau trạng thái lỗi hoặc mất kết nối. */
    default void onBandwidthAvailable(String interfaceId) {
    }

    /** Card được chọn không còn xuất hiện trong hệ thống. */
    default void onBandwidthUnavailable(String interfaceId) {
    }
}

