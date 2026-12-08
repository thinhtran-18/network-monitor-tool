package com.nhom5.netmonitor.monitor.bandwidth;

import java.util.OptionalDouble;

/**
 * Lớp tiện ích chứa các công thức tính toán băng thông thuần túy.
 *
 * <p>Tách riêng khỏi OSHI để dễ kiểm thử đơn vị (unit test) và tái sử dụng ở nhiều nơi.
 */
public final class BandwidthCalculator {
    private BandwidthCalculator() {
    }

    /**
     * Tính tốc độ truyền dữ liệu (byte/giây) dựa trên chênh lệch bộ đếm giữa hai mốc thời gian.
     *
     * @param previousBytes tổng số byte tại mốc trước
     * @param currentBytes  tổng số byte tại mốc hiện tại
     * @param elapsedMillis khoảng thời gian trôi qua giữa hai mốc (mili-giây)
     * @return tốc độ >= 0 (byte/giây), hoặc {@code -1} nếu mẫu không hợp lệ
     *         (thời gian không tăng hoặc counter bị giảm do reset)
     */
    public static double bytesPerSecond(long previousBytes, long currentBytes, long elapsedMillis) {
        // Loại bỏ mẫu lỗi khi thời gian <= 0 hoặc counter bị quay về nhỏ hơn (counter reset)
        if (elapsedMillis <= 0 || currentBytes < previousBytes) {
            return -1;
        }
        // Quy đổi chênh lệch byte trên ms sang byte/giây
        return (currentBytes - previousBytes) * 1000.0 / elapsedMillis;
    }

    /**
     * Tính phần trăm băng thông đã sử dụng so với tốc độ danh định của card mạng.
     *
     * <p>Công thức: {@code 8 * (recv + sent) / speedBitsPerSec * 100} (nhân 8 để đổi byte sang bit),
     * sau đó kẹp giá trị kết quả vào đoạn {@code [0, 100]}.
     *
     * @param recvBytesPerSec tốc độ nhận (byte/giây)
     * @param sentBytesPerSec tốc độ gửi (byte/giây)
     * @param speedBitsPerSec tốc độ danh định của card (bit/giây)
     * @return {@link OptionalDouble} chứa % sử dụng nếu {@code speedBitsPerSec > 0}, ngược lại trả về rỗng
     */
    public static OptionalDouble usagePercent(double recvBytesPerSec, double sentBytesPerSec, long speedBitsPerSec) {
        if (speedBitsPerSec <= 0) {
            return OptionalDouble.empty();
        }
        // Đổi tổng byte/giây (nhận + gửi) sang bit/giây rồi chia cho băng thông danh định
        double pct = 8.0 * (recvBytesPerSec + sentBytesPerSec) / speedBitsPerSec * 100.0;
        // Giới hạn kết quả trong khoảng [0.0, 100.0] để tránh vượt 100% do sai số đo
        return OptionalDouble.of(Math.max(0.0, Math.min(100.0, pct)));
    }
}

