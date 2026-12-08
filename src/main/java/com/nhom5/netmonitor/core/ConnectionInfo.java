package com.nhom5.netmonitor.core;

/**
 * Bản ghi bất biến mô tả ảnh chụp nhanh (snapshot) của một kết nối/socket TCP hoặc UDP trên hệ thống.
 *
 * @param protocol      giao thức truyền tải (ví dụ: "TCP4", "TCP6", "UDP4", "UDP6")
 * @param localAddress  địa chỉ IP phía máy cục bộ (hoặc "*" nếu bind mọi địa chỉ)
 * @param localPort     cổng phía máy cục bộ
 * @param remoteAddress địa chỉ IP phía máy đích (hoặc "*" nếu socket chưa kết nối/đang lắng nghe)
 * @param remotePort    cổng phía máy đích (0 nếu chưa kết nối)
 * @param state         trạng thái kết nối TCP (ví dụ: ESTABLISHED, LISTEN) hoặc "N/A" với UDP
 * @param pid           mã tiến trình (Process ID) đang sở hữu kết nối này
 */
public record ConnectionInfo(String protocol, String localAddress, int localPort,
                             String remoteAddress, int remotePort, String state, int pid) {
}
