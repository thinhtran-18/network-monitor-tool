package com.nhom5.netmonitor.alert;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Bản ghi cấu hình bất biến cho toàn bộ hệ thống cảnh báo mạng.
 *
 * <p><b>Vai trò &amp; luồng dữ liệu:</b>
 * <ul>
 *   <li>Được khởi tạo từ giá trị mặc định ({@link #defaults()}) hoặc nạp từ cơ sở dữ liệu/UI cài đặt.</li>
 *   <li>Được lưu giữ trong {@link AnomalyDetector} và cập nhật thông qua {@link AlertManager#updateConfig}.</li>
 *   <li>{@link AnomalyDetector} đọc các ngưỡng và danh sách IP đen từ đây để phát hiện bất thường;
 *       {@link AlertNotifier} đọc cờ bật/tắt kênh và thông tin Telegram để gửi thông báo.</li>
 * </ul>
 *
 * @param bandwidthEnabled      bật/tắt cảnh báo vượt ngưỡng băng thông
 * @param maxDownloadMBps       ngưỡng tốc độ tải xuống tối đa (MB/s), {@code 0} để tắt riêng ngưỡng này
 * @param maxUploadMBps         ngưỡng tốc độ tải lên tối đa (MB/s), {@code 0} để tắt riêng ngưỡng này
 * @param maxUsagePercent       ngưỡng phần trăm băng thông liên kết tối đa (0..100)
 * @param portScanEnabled       bật/tắt phát hiện quét port (Port Scan)
 * @param portScanMinPorts      số lượng port khác nhau tối thiểu trong cửa sổ trượt để kết luận quét port
 * @param portScanWindowSeconds độ dài cửa sổ thời gian trượt tính bằng giây
 * @param blacklistEnabled      bật/tắt kiểm tra danh sách IP đen
 * @param blacklistedIps        tập quy tắc IP đen (hỗ trợ IP chính xác, wildcard {@code *} và CIDR IPv4)
 * @param cooldownSeconds       thời gian nghỉ tối thiểu giữa 2 lần phát cùng một khóa cảnh báo (chống spam)
 * @param systemTrayEnabled     bật/tắt thông báo popup góc màn hình qua Windows SystemTray
 * @param telegramEnabled       bật/tắt gửi cảnh báo qua Telegram Bot API
 * @param telegramBotToken      token xác thực của Telegram Bot
 * @param telegramChatId        ID cuộc trò chuyện/nhóm nhận tin nhắn Telegram
 */
public record AlertConfig(
        boolean bandwidthEnabled,
        double maxDownloadMBps,
        double maxUploadMBps,
        double maxUsagePercent,
        boolean portScanEnabled,
        int portScanMinPorts,
        int portScanWindowSeconds,
        boolean blacklistEnabled,
        Set<String> blacklistedIps,
        int cooldownSeconds,
        boolean systemTrayEnabled,
        boolean telegramEnabled,
        String telegramBotToken,
        String telegramChatId) {

    /**
     * Compact constructor kiểm tra tính hợp lệ của các ngưỡng và chuẩn hóa dữ liệu đầu vào.
     */
    public AlertConfig {
        if (maxDownloadMBps < 0) throw new IllegalArgumentException("Ngưỡng Download phải >= 0");
        if (maxUploadMBps < 0) throw new IllegalArgumentException("Ngưỡng Upload phải >= 0");
        if (maxUsagePercent < 0 || maxUsagePercent > 100) {
            throw new IllegalArgumentException("Ngưỡng % băng thông phải từ 0 đến 100");
        }
        if (portScanMinPorts < 2) throw new IllegalArgumentException("Số port tối thiểu phải >= 2");
        if (portScanWindowSeconds < 5) throw new IllegalArgumentException("Cửa sổ thời gian phải >= 5 giây");
        if (cooldownSeconds < 0) throw new IllegalArgumentException("Cooldown phải >= 0");

        // Loại bỏ phần tử rỗng/null, cắt khoảng trắng và đóng băng thành Set bất biến giữ nguyên thứ tự.
        Set<String> cleaned = new LinkedHashSet<>();
        if (blacklistedIps != null) {
            for (String ip : blacklistedIps) {
                if (ip != null && !ip.isBlank()) {
                    cleaned.add(ip.trim());
                }
            }
        }
        blacklistedIps = Set.copyOf(cleaned);
        telegramBotToken = telegramBotToken == null ? "" : telegramBotToken.trim();
        telegramChatId = telegramChatId == null ? "" : telegramChatId.trim();
    }

    /**
     * Tạo cấu hình mặc định hợp lý cho môi trường giám sát mạng thông thường.
     *
     * @return bản ghi {@link AlertConfig} với các ngưỡng mặc định
     */
    public static AlertConfig defaults() {
        return new AlertConfig(
                true,
                25.0,   // Download > 25 MB/s
                10.0,   // Upload > 10 MB/s
                80.0,   // Sử dụng > 80% băng thông danh định
                true,
                10,     // >= 10 port khác nhau từ/đến cùng 1 IP
                30,     // trong cửa sổ 30 giây
                true,
                Set.of(),
                15,     // nghỉ 15 giây giữa 2 cảnh báo trùng lặp
                true,
                false,
                "",
                "");
    }

    /**
     * Tạo bản sao cấu hình hiện tại với danh sách IP đen được thay thế.
     *
     * @param ips tập quy tắc IP đen mới
     * @return bản ghi {@link AlertConfig} mới (giữ nguyên các tham số khác)
     */
    public AlertConfig withBlacklistedIps(Set<String> ips) {
        return new AlertConfig(bandwidthEnabled, maxDownloadMBps, maxUploadMBps, maxUsagePercent,
                portScanEnabled, portScanMinPorts, portScanWindowSeconds,
                blacklistEnabled, ips, cooldownSeconds,
                systemTrayEnabled, telegramEnabled, telegramBotToken, telegramChatId);
    }

    /**
     * Kiểm tra địa chỉ {@code ip} có khớp với bất kỳ quy tắc nào trong danh sách IP đen hay không.
     *
     * @param ip địa chỉ IP cần kiểm tra
     * @return {@code true} nếu tính năng IP đen đang bật và {@code ip} trùng ít nhất một quy tắc
     */
    public boolean matchesBlacklist(String ip) {
        if (!blacklistEnabled || ip == null || ip.isBlank() || blacklistedIps.isEmpty()) {
            return false;
        }
        String candidate = ip.trim();
        for (String rule : blacklistedIps) {
            if (matchesRule(candidate, rule)) {
                return true;
            }
        }
        return false;
    }

    /**
     * So khớp một địa chỉ IP với một quy tắc đơn lẻ theo 3 định dạng:
     * khớp chính xác ({@code 1.2.3.4}), wildcard hậu tố ({@code 192.168.1.*}) hoặc CIDR IPv4 ({@code 10.0.0.0/24}).
     *
     * @param ip   địa chỉ IP đã chuẩn hóa (trim)
     * @param rule chuỗi quy tắc trong blacklist
     * @return {@code true} nếu khớp
     */
    static boolean matchesRule(String ip, String rule) {
        // 1. Khớp chính xác (không phân biệt hoa thường cho trường hợp địa chỉ IPv6 hex).
        if (rule.equalsIgnoreCase(ip)) return true;

        // 2. Khớp tiền tố với ký tự đại diện '*' ở cuối (ví dụ: 198.51.100.*).
        if (rule.endsWith("*")) {
            String prefix = rule.substring(0, rule.length() - 1);
            return !prefix.isEmpty() && ip.startsWith(prefix);
        }

        // 3. Khớp dải mạng CIDR IPv4 (ví dụ: 10.20.0.0/16).
        if (rule.contains("/")) {
            return matchesIpv4Cidr(ip, rule);
        }
        return false;
    }

    /**
     * Kiểm tra {@code ip} có nằm trong dải mạng {@code cidr} (IPv4) bằng phép toán mặt nạ bit (bitmask).
     */
    private static boolean matchesIpv4Cidr(String ip, String cidr) {
        String[] parts = cidr.split("/", 2);
        if (parts.length != 2) return false;
        try {
            int prefixLen = Integer.parseInt(parts[1]);
            if (prefixLen < 0 || prefixLen > 32) return false;

            InetAddress targetAddr = InetAddress.getByName(ip);
            InetAddress netAddr = InetAddress.getByName(parts[0]);
            if (!(targetAddr instanceof Inet4Address) || !(netAddr instanceof Inet4Address)) {
                return false;
            }

            int targetInt = toInt(targetAddr.getAddress());
            int netInt = toInt(netAddr.getAddress());
            // Trong Java, dịch bit int sang trái 32 vị trí tương đương dịch 0 (giữ nguyên 0xFFFFFFFF),
            // nên cần xử lý riêng prefixLen == 0 để mặt nạ bằng 0 (khớp mọi IPv4).
            int mask = prefixLen == 0 ? 0 : (0xFFFFFFFF << (32 - prefixLen));
            return (targetInt & mask) == (netInt & mask);
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Chuyển mảng 4 byte địa chỉ IPv4 (big-endian) thành số nguyên 32-bit để tính bitmask. */
    private static int toInt(byte[] b) {
        return ((b[0] & 0xFF) << 24)
                | ((b[1] & 0xFF) << 16)
                | ((b[2] & 0xFF) << 8)
                | (b[3] & 0xFF);
    }
}
