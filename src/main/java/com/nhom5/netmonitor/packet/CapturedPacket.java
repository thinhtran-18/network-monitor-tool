package com.nhom5.netmonitor.packet;

/**
 * Bản ghi bất biến mô tả một gói tin đã được bắt và phân tích chi tiết.
 *
 * @param sequence        số thứ tự gói tin trong phiên bắt
 * @param timestampMillis thời điểm bắt gói (epoch millis)
 * @param sourceIp        địa chỉ IP nguồn
 * @param sourcePort      cổng nguồn (0 nếu không có tầng giao vận TCP/UDP)
 * @param destIp          địa chỉ IP đích
 * @param destPort        cổng đích (0 nếu không có tầng giao vận TCP/UDP)
 * @param protocol        giao thức hiển thị mức cao nhất (HTTP, HTTPS, DNS, TCP, UDP, ICMP, OTHER)
 * @param transport       giao thức tầng giao vận (TCP, UDP, ICMP, OTHER)
 * @param lengthBytes     tổng kích thước gói tin (byte)
 * @param destCountry     quốc gia / vùng địa lý của IP đích (từ GeoLite2 hoặc tra cứu offline)
 * @param summary         tóm tắt ngắn gọn nội dung phân tích (cờ TCP, tên miền DNS, HTTP request/status...)
 * @param detailText      thông tin giải mã chi tiết nhiều dòng + hex dump dùng cho khung xem chi tiết gói tin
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
