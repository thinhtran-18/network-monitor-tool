package com.nhom5.netmonitor.central;

/**
 * Mô hình dữ liệu bất biến (DTO) biểu diễn trạng thái tổng hợp của một máy được giám sát
 * (Local Host hoặc Agent kết nối qua TCP Socket) trong hệ thống giám sát tập trung.
 * <p>
 * <b>Luồng dữ liệu:</b> Dữ liệu được {@link CentralDatabase} đọc từ bảng {@code agents} (SQLite JDBC),
 * sau đó truyền qua {@link WebDashboardServer} để tuần tự hóa thành JSON (qua Gson) phục vụ Web Dashboard,
 * hoặc truyền sang {@link ReportExporter} để xuất báo cáo Excel (Apache POI) và PDF (OpenPDF).
 *
 * @param agentId         mã định danh duy nhất của máy/agent (ví dụ {@code local} hoặc địa chỉ IP của Agent)
 * @param displayName     tên hiển thị dễ đọc (tên máy hoặc địa chỉ IP)
 * @param peerAddress     địa chỉ IP/nguồn kết nối gần nhất tới Server
 * @param interfaceId     tên card mạng đang báo cáo số liệu
 * @param recvBytesPerSec tốc độ nhận (Download) gần nhất tính theo byte/giây
 * @param sentBytesPerSec tốc độ gửi (Upload) gần nhất tính theo byte/giây
 * @param usagePercent    phần trăm băng thông sử dụng ({@code -1} nếu không xác định được băng thông tối đa)
 * @param lastSeenMillis  mốc thời gian nhận mẫu cuối cùng (epoch milliseconds)
 * @param sampleCount     tổng số mẫu băng thông đã ghi nhận cho máy này trong SQLite
 * @param online          {@code true} nếu thời gian từ {@code lastSeenMillis} đến hiện tại không vượt ngưỡng mất kết nối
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

    /**
     * Bản ghi lịch sử băng thông theo thời gian của một máy, ánh xạ trực tiếp từ một dòng trong bảng
     * {@code metric_history} của cơ sở dữ liệu SQLite.
     *
     * @param id              khóa chính tự tăng trong bảng {@code metric_history}
     * @param agentId         mã định danh của máy/agent phát sinh mẫu
     * @param interfaceId     tên card mạng tại thời điểm đo
     * @param timestampMillis mốc thời gian ghi nhận mẫu (epoch milliseconds)
     * @param recvBytesPerSec tốc độ Download tại thời điểm đo (byte/giây)
     * @param sentBytesPerSec tốc độ Upload tại thời điểm đo (byte/giây)
     * @param usagePercent    phần trăm băng thông sử dụng ({@code -1} nếu không xác định)
     */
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
