package com.nhom5.netmonitor.core;

import java.util.OptionalDouble;

/**
 * Bản ghi bất biến (immutable record) biểu diễn một mẫu đo băng thông của một card mạng
 * tại một thời điểm cụ thể.
 *
 * @param interfaceId         mã định danh card trong hệ điều hành (ví dụ: "eth3", "wlan0")
 * @param displayName         tên hiển thị thân thiện của card mạng
 * @param timestampMillis     thời điểm lấy mẫu tính theo epoch milliseconds
 * @param totalBytesRecv      tổng số byte đã nhận tích lũy từ lúc card hoạt động
 * @param totalBytesSent      tổng số byte đã gửi tích lũy từ lúc card hoạt động
 * @param recvBytesPerSec     tốc độ nhận tức thời (byte/giây)
 * @param sentBytesPerSec     tốc độ gửi tức thời (byte/giây)
 * @param linkSpeedBitsPerSec tốc độ danh định của liên kết (bit/giây); bằng 0 nếu không xác định được
 * @param usagePercent        phần trăm băng thông sử dụng (nhận + gửi so với tốc độ danh định); rỗng nếu không tính được
 * @param adapterStats        thông tin địa chỉ và bộ đếm gói tin/lỗi của card (có thể {@code null})
 */
public record BandwidthSample(
        String interfaceId,
        String displayName,
        long timestampMillis,
        long totalBytesRecv,
        long totalBytesSent,
        double recvBytesPerSec,
        double sentBytesPerSec,
        long linkSpeedBitsPerSec,
        OptionalDouble usagePercent,
        AdapterStats adapterStats) {

    /**
     * Thông tin chi tiết bổ sung của card mạng đi kèm với mỗi mẫu đo.
     *
     * @param ipv4            chuỗi các địa chỉ IPv4 của card
     * @param mac             địa chỉ vật lý (MAC)
     * @param packetsSent     tổng số gói tin đã gửi
     * @param packetsReceived tổng số gói tin đã nhận
     * @param sendErrors      số lỗi phát sinh khi gửi gói
     * @param receiveErrors   số lỗi phát sinh khi nhận gói
     */
    public record AdapterStats(String ipv4, String mac, long packetsSent, long packetsReceived,
                               long sendErrors, long receiveErrors) { }

    /**
     * Constructor rút gọn khi không cần đính kèm {@link AdapterStats} (mặc định là {@code null}).
     */
    public BandwidthSample(String interfaceId, String displayName, long timestampMillis,
                           long totalBytesRecv, long totalBytesSent, double recvBytesPerSec,
                           double sentBytesPerSec, long linkSpeedBitsPerSec, OptionalDouble usagePercent) {
        this(interfaceId, displayName, timestampMillis, totalBytesRecv, totalBytesSent, recvBytesPerSec,
                sentBytesPerSec, linkSpeedBitsPerSec, usagePercent, null);
    }
}

