package com.nhom5.netmonitor.packet;

/**
 * Bản ghi bất biến mô tả một gói tin đã được bắt và giải mã qua các tầng mạng.
 * <p>
 * Vai trò trong luồng xử lý: là đối tượng dữ liệu chuẩn hóa được tạo bởi {@link ProtocolAnalyzer},
 * phát đi từ {@link PacketCaptureService} tới các listener, lưu trong bộ đệm vòng của
 * {@link PacketStatsTracker} và hiển thị trên bảng chi tiết gói tin của giao diện.
 *
 * @param sequence        số thứ tự gói tin trong phiên bắt
 * @param timestampMillis thời điểm bắt gói (epoch millis)
 * @param sourceIp        địa chỉ IP nguồn (hoặc nhãn tầng 2 như {@code "ARP"}, {@code "L2"})
 * @param sourcePort      cổng nguồn (0 nếu không thuộc tầng giao vận TCP/UDP)
 * @param destIp          địa chỉ IP đích (hoặc {@code "Broadcast"}, {@code "L2"})
 * @param destPort        cổng đích (0 nếu không thuộc tầng giao vận TCP/UDP)
 * @param protocol        giao thức mức cao nhất nhận diện được (HTTP, HTTPS, DNS, TCP, UDP, ICMP, OTHER)
 * @param transport       giao thức tầng giao vận (TCP, UDP, ICMP, OTHER)
 * @param lengthBytes     tổng kích thước gói tin thô (byte)
 * @param destCountry     quốc gia / vùng địa lý của IP đích (tra cứu từ {@link GeoIpLookup})
 * @param summary         tóm tắt ngắn gọn nội dung phân tích (cờ TCP, tên miền DNS, HTTP request/status...)
 * @param detailText      thông tin giải mã chi tiết nhiều dòng kèm hex/ASCII dump phục vụ khung xem chi tiết
 */
public record CapturedPacket(
        long sequence,
        long timestampMillis,
        String sourceIp,
        int sourcePort,
        String destIp,
        int destPort,
        String protocol,
        String transport,
        int lengthBytes,
        String destCountry,
        String summary,
        String detailText) {
}
