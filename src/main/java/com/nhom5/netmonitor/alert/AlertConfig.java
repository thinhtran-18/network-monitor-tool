package com.nhom5.netmonitor.alert;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Cấu hình quy tắc cảnh báo dựa trên ngưỡng, cửa sổ thời gian, danh sách IP đen
 * và các kênh thông báo (SystemTray, Telegram Bot API).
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

    public AlertConfig {
        if (maxDownloadMBps < 0) throw new IllegalArgumentException("Ngưỡng Download phải >= 0");
        if (maxUploadMBps < 0) throw new IllegalArgumentException("Ngưỡng Upload phải >= 0");
        if (maxUsagePercent < 0 || maxUsagePercent > 100) {
            throw new IllegalArgumentException("Ngưỡng % băng thông phải từ 0 đến 100");
        }
        if (portScanMinPorts < 2) throw new IllegalArgumentException("Số port tối thiểu phải >= 2");
        if (portScanWindowSeconds < 5) throw new IllegalArgumentException("Cửa sổ thời gian phải >= 5 giây");
        if (cooldownSeconds < 0) throw new IllegalArgumentException("Cooldown phải >= 0");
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

    /** Cấu hình mặc định hợp lý cho môi trường giám sát thông thường. */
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

    /** Tạo bản sao với danh sách IP đen mới. */
    public AlertConfig withBlacklistedIps(Set<String> ips) {
        return new AlertConfig(bandwidthEnabled, maxDownloadMBps, maxUploadMBps, maxUsagePercent,
                portScanEnabled, portScanMinPorts, portScanWindowSeconds,
                blacklistEnabled, ips, cooldownSeconds,
                systemTrayEnabled, telegramEnabled, telegramBotToken, telegramChatId);
    }

    /**
     * Kiểm tra địa chỉ {@code ip} có khớp với bất kỳ mục nào trong danh sách IP đen không.
     * Hỗ trợ 3 định dạng: khớp chính xác ({@code 1.2.3.4}), tiền tố ({@code 192.168.1.*}),
     * và dải CIDR IPv4 ({@code 10.0.0.0/24}).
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

    static boolean matchesRule(String ip, String rule) {
        if (rule.equalsIgnoreCase(ip)) return true;
        if (rule.endsWith("*")) {
            String prefix = rule.substring(0, rule.length() - 1);
            return !prefix.isEmpty() && ip.startsWith(prefix);
        }
        if (rule.contains("/")) {
            return matchesIpv4Cidr(ip, rule);
        }
        return false;
    }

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
            int mask = prefixLen == 0 ? 0 : (0xFFFFFFFF << (32 - prefixLen));
            return (targetInt & mask) == (netInt & mask);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static int toInt(byte[] b) {
        return ((b[0] & 0xFF) << 24)
                | ((b[1] & 0xFF) << 16)
                | ((b[2] & 0xFF) << 8)
                | (b[3] & 0xFF);
    }
}
