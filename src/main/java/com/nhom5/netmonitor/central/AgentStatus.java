package com.nhom5.netmonitor.central;

/**
 * Trạng thái tổng hợp của một máy (Local Host hoặc Agent kết nối qua TCP) được lưu trong cơ sở dữ liệu tập trung.
 *
 * @param agentId          mã định danh duy nhất của máy/agent (ví dụ {@code local} hoặc địa chỉ IP của Agent)
 * @param displayName      tên hiển thị dễ đọc (tên máy hoặc IP)
 * @param peerAddress      địa chỉ IP/nguồn kết nối gần nhất
 * @param interfaceId      tên card mạng đang báo cáo
 * @param recvBytesPerSec  tốc độ nhận gần nhất (byte/giây)
 * @param sentBytesPerSec  tốc độ gửi gần nhất (byte/giây)
 * @param usagePercent     phần trăm băng thông sử dụng (-1 nếu không xác định)
 * @param lastSeenMillis   mốc thời gian nhận mẫu cuối cùng (epoch millis)
 * @param sampleCount      tổng số mẫu đã ghi nhận trong cơ sở dữ liệu
 * @param online           {@code true} nếu máy vẫn gửi mẫu trong khoảng thời gian heartbeat gần nhất
 */
public record AgentStatus(
        String agentId,
        String displayName,
        String peerAddress,
        String interfaceId,
        double recvBytesPerSec,
        double sentBytesPerSec,
        double usagePercent,
        long lastSeenMillis,
        long sampleCount,
        boolean online) {

    /** Một dòng lịch sử băng thông được đọc ra từ bảng {@code metric_history} của SQLite. */
    public record MetricRecord(
            long id,
            String agentId,
            String interfaceId,
            long timestampMillis,
            double recvBytesPerSec,
            double sentBytesPerSec,
            double usagePercent) {
    }
}
