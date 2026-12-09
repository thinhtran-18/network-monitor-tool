package com.nhom5.netmonitor.core;

import java.util.Locale;

/**
 * Bộ lọc tùy chọn theo địa chỉ IP và cổng (port) cho danh sách kết nối mạng.
 *
 * <p>Một kết nối được giữ lại nếu khớp điều kiện IP (ở đầu local hoặc remote)
 * và khớp điều kiện cổng (nếu người dùng có chỉ định).
 *
 * @param ip   chuỗi IP cần tìm (tìm khớp một phần, không phân biệt hoa thường; rỗng nếu bỏ qua)
 * @param port số cổng cần lọc trong khoảng 0..65535, hoặc {@code null} nếu không lọc theo cổng
 */
public record ConnectionFilter(String ip, Integer port) {

    /**
     * Compact constructor: chuẩn hóa chuỗi IP và kiểm tra tính hợp lệ của cổng.
     */
    public ConnectionFilter {
        // Chuẩn hóa về chữ thường và bỏ khoảng trắng thừa để so khớp nhất quán
        ip = ip == null ? "" : ip.trim().toLowerCase(Locale.ROOT);
        if (port != null && (port < 0 || port > 65535)) {
            throw new IllegalArgumentException("Port must be between 0 and 65535");
        }
    }

    /**
     * Tạo bộ lọc mặc định chấp nhận mọi kết nối (không lọc IP và cổng).
     *
     * @return bộ lọc rỗng khớp tất cả kết nối
     */
    public static ConnectionFilter all() {
        return new ConnectionFilter("", null);
    }

    /**
     * Kiểm tra một bản ghi kết nối có thỏa mãn bộ lọc hiện tại hay không.
     *
     * @param row thông tin một kết nối cần kiểm tra
     * @return {@code true} nếu khớp cả IP và cổng
     */
    public boolean matches(ConnectionInfo row) {
        // So khớp chuỗi con (partial match) trên cả địa chỉ local và remote; rỗng nghĩa là không lọc IP
        boolean ipMatches = ip.isEmpty()
                || row.localAddress().toLowerCase(Locale.ROOT).contains(ip)
                || row.remoteAddress().toLowerCase(Locale.ROOT).contains(ip);
        // So khớp chính xác số cổng ở đầu local hoặc remote; null nghĩa là không lọc cổng
        boolean portMatches = port == null
                || row.localPort() == port || row.remotePort() == port;
        return ipMatches && portMatches;
    }
}
