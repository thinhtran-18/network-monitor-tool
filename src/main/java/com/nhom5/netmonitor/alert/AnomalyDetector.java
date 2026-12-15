package com.nhom5.netmonitor.alert;

import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.core.ConnectionInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * Bộ máy phát hiện bất thường mạng theo quy tắc ngưỡng, cửa sổ thời gian trượt (sliding window)
 * và cơ chế giảm nhiễu cooldown.
 *
 * <p><b>Vai trò &amp; luồng dữ liệu:</b>
 * <ul>
 *   <li>Nhận {@link BandwidthSample} từ {@link AlertManager#processBandwidth} để kiểm tra ngưỡng
 *       Download, Upload (MB/s) và % băng thông sử dụng.</li>
 *   <li>Nhận ảnh chụp {@link ConnectionInfo} từ {@link AlertManager#processConnections} để đối chiếu
 *       danh sách IP đen (Blacklist) và cập nhật cửa sổ trượt phát hiện quét port cả hướng ra lẫn hướng vào.</li>
 *   <li>Mọi cảnh báo đều đi qua bộ lọc cooldown theo khóa quy tắc ({@code BW_DOWN:}, {@code BW_UP:},
 *       {@code BW_PCT:}, {@code PORTSCAN_OUT:}, {@code PORTSCAN_IN:}, {@code BLACKLIST:}) trước khi
 *       tạo {@link AlertEvent} trả về cho {@link AlertManager}.</li>
 * </ul>
 */
public final class AnomalyDetector {
    private final AtomicLong idSequence = new AtomicLong(1);
    private final LongSupplier clock;
    private volatile AlertConfig config;

    // Cửa sổ trượt theo IP: remoteIp -> (port -> timestampMillis lần thấy gần nhất).
    // Tách 2 map để phân biệt máy nội bộ quét ra nhiều remotePort (outbound) với IP lạ quét vào nhiều localPort (inbound).
    private final Map<String, Map<Integer, Long>> inboundPortsByPeer = new HashMap<>();
    private final Map<String, Map<Integer, Long>> outboundPortsByPeer = new HashMap<>();
    // Lưu thời điểm phát cảnh báo gần nhất cho từng khóa quy tắc để chống spam (cooldown).
    private final Map<String, Long> lastAlertByKey = new HashMap<>();

    /** Khởi tạo bộ phát hiện với cấu hình mặc định và đồng hồ hệ thống. */
    public AnomalyDetector() {
        this(AlertConfig.defaults(), System::currentTimeMillis);
    }

    /**
     * Khởi tạo bộ phát hiện với cấu hình và nguồn thời gian tùy chỉnh (tiện giả lập thời gian trong unit test).
     *
     * @param config cấu hình quy tắc ban đầu
     * @param clock  hàm cung cấp mốc thời gian hiện tại (epoch millis)
     */
    public AnomalyDetector(AlertConfig config, LongSupplier clock) {
        this.config = config == null ? AlertConfig.defaults() : config;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    /** Trả về cấu hình quy tắc hiện hành. */
    public AlertConfig config() {
        return config;
    }

    /**
     * Cập nhật cấu hình quy tắc mới (nếu {@code null} sẽ quay về cấu hình mặc định).
     *
     * @param newConfig cấu hình mới
     */
    public synchronized void updateConfig(AlertConfig newConfig) {
        this.config = newConfig == null ? AlertConfig.defaults() : newConfig;
    }

    /** Đặt lại toàn bộ bộ nhớ cửa sổ trượt quét port và lịch sử cooldown. */
    public synchronized void reset() {
        inboundPortsByPeer.clear();
        outboundPortsByPeer.clear();
        lastAlertByKey.clear();
    }

    /**
     * Đánh giá một mẫu băng thông mới theo các ngưỡng Download, Upload và % băng thông sử dụng.
     *
     * @param sample mẫu đo băng thông của một card mạng
     * @return danh sách cảnh báo mới phát sinh (rỗng nếu bình thường hoặc đang trong thời gian cooldown)
     */
    public synchronized List<AlertEvent> evaluateBandwidth(BandwidthSample sample) {
        if (sample == null) return List.of();
        AlertConfig cfg = this.config;
        if (!cfg.bandwidthEnabled()) return List.of();

        long now = clock.getAsLong();
        List<AlertEvent> alerts = new ArrayList<>();
        // Quy đổi từ byte/s sang MB/s hệ thập phân (1 MB/s = 1_000_000 B/s) khớp với cấu hình ngưỡng.
        double downMBps = sample.recvBytesPerSec() / 1_000_000.0;
        double upMBps = sample.sentBytesPerSec() / 1_000_000.0;

        if (cfg.maxDownloadMBps() > 0 && downMBps >= cfg.maxDownloadMBps()) {
            addBandwidthAlert(
                    alerts,
                    "BW_DOWN:" + sample.interfaceId(),
                    now,
                    cfg.cooldownSeconds(),
                    downMBps >= cfg.maxDownloadMBps() * 1.5,
                    sample.displayName(),
                    "Download vượt ngưỡng (" + formatRate(downMBps) + ")",
                    String.format(Locale.ROOT,
                            "Card %s đạt Download %.2f MB/s (ngưỡng cho phép: %.2f MB/s).",
                            sample.displayName(), downMBps, cfg.maxDownloadMBps()));
        }

        if (cfg.maxUploadMBps() > 0 && upMBps >= cfg.maxUploadMBps()) {
            addBandwidthAlert(
                    alerts,
                    "BW_UP:" + sample.interfaceId(),
                    now,
                    cfg.cooldownSeconds(),
                    upMBps >= cfg.maxUploadMBps() * 1.5,
                    sample.displayName(),
                    "Upload vượt ngưỡng (" + formatRate(upMBps) + ")",
                    String.format(Locale.ROOT,
                            "Card %s đạt Upload %.2f MB/s (ngưỡng cho phép: %.2f MB/s).",
                            sample.displayName(), upMBps, cfg.maxUploadMBps()));
        }

        if (cfg.maxUsagePercent() > 0 && sample.usagePercent().isPresent()) {
            double pct = sample.usagePercent().getAsDouble();
            if (pct >= cfg.maxUsagePercent()) {
                addBandwidthAlert(
                        alerts,
                        "BW_PCT:" + sample.interfaceId(),
                        now,
                        cfg.cooldownSeconds(),
                        pct >= 95.0,
                        sample.displayName(),
                        String.format(Locale.ROOT, "Băng thông sử dụng đạt %.1f%%", pct),
                        String.format(Locale.ROOT,
                                "Card %s đang sử dụng %.1f%% băng thông liên kết (ngưỡng: %.1f%%).",
                                sample.displayName(), pct, cfg.maxUsagePercent()));
            }
        }
        return alerts;
    }

    /**
     * Kiểm tra cooldown và thêm một cảnh báo vượt ngưỡng băng thông vào danh sách kết quả.
     * Mức {@code CRITICAL} được kích hoạt khi vượt gấp 1.5 lần ngưỡng tốc độ hoặc đạt >= 95% liên kết.
     */
    private void addBandwidthAlert(List<AlertEvent> alerts, String cooldownKey, long now, int cooldownSeconds,
                                   boolean critical, String sourceName, String title, String message) {
        if (!canFire(cooldownKey, now, cooldownSeconds)) return;
        alerts.add(createEvent(
                now,
                critical ? AlertEvent.Severity.CRITICAL : AlertEvent.Severity.WARNING,
                AlertEvent.Category.BANDWIDTH_THRESHOLD,
                sourceName,
                title,
                message));
    }

    /**
     * Đánh giá ảnh chụp danh sách kết nối TCP/UDP:
     * <ol>
     *   <li>Kiểm tra danh sách IP đen (Blacklist) trên cả địa chỉ nguồn và đích.</li>
     *   <li>Cập nhật cửa sổ trượt và phát hiện hành vi quét nhiều port từ/đến cùng một IP.</li>
     * </ol>
     *
     * @param connections danh sách kết nối mạng thu thập được ở chu kỳ hiện tại
     * @return danh sách cảnh báo phát sinh (rỗng nếu không có bất thường mới)
     */
    public synchronized List<AlertEvent> evaluateConnections(List<ConnectionInfo> connections) {
        if (connections == null || connections.isEmpty()) return List.of();
        AlertConfig cfg = this.config;
        long now = clock.getAsLong();
        long windowMillis = cfg.portScanWindowSeconds() * 1000L;
        List<AlertEvent> alerts = new ArrayList<>();

        // 1. Kiểm tra danh sách IP đen (khử trùng lặp trong cùng một lượt quét bằng matchedIps).
        if (cfg.blacklistEnabled() && !cfg.blacklistedIps().isEmpty()) {
            Set<String> matchedIps = new LinkedHashSet<>();
            for (ConnectionInfo conn : connections) {
                checkBlacklist(conn.remoteAddress(), conn, cfg, now, matchedIps, alerts);
                checkBlacklist(conn.localAddress(), conn, cfg, now, matchedIps, alerts);
            }
        }

        // 2. Phát hiện quét port theo cửa sổ thời gian trượt.
        if (cfg.portScanEnabled()) {
            // Loại bỏ các port đã nằm ngoài cửa sổ thời gian trước khi ghi nhận mẫu mới.
            pruneOldEntries(inboundPortsByPeer, now - windowMillis);
            pruneOldEntries(outboundPortsByPeer, now - windowMillis);

            // Chỉ đánh giá lại các peer xuất hiện trong ảnh chụp hiện tại để tránh lặp vô ích.
            Set<String> touchedPeers = new LinkedHashSet<>();
            for (ConnectionInfo conn : connections) {
                String remote = conn.remoteAddress();
                if (!isConcreteIp(remote)) continue;
                if (conn.remotePort() > 0) {
                    outboundPortsByPeer
                            .computeIfAbsent(remote, k -> new HashMap<>())
                            .put(conn.remotePort(), now);
                    touchedPeers.add(remote);
                }
                if (conn.localPort() > 0) {
                    inboundPortsByPeer
                            .computeIfAbsent(remote, k -> new HashMap<>())
                            .put(conn.localPort(), now);
                    touchedPeers.add(remote);
                }
            }

            int minPorts = cfg.portScanMinPorts();
            for (String peerIp : touchedPeers) {
                Map<Integer, Long> outPorts = outboundPortsByPeer.get(peerIp);
                Map<Integer, Long> inPorts = inboundPortsByPeer.get(peerIp);
                int outCount = outPorts == null ? 0 : outPorts.size();
                int inCount = inPorts == null ? 0 : inPorts.size();

                // Ưu tiên kiểm tra hướng ra trước (máy cục bộ mở kết nối tới nhiều cổng dịch vụ trên cùng IP đích).
                // Cả hướng ra và hướng vào đều lọc bỏ nhiễu cổng tạm thời (ephemeral >= 49152), tránh báo giả
                // khi các ứng dụng nội bộ mở nhiều kết nối loopback trên 127.0.0.1 hoặc trình duyệt mở nhiều tab.
                if (outCount >= minPorts && isLikelyPortScan(outPorts.keySet())
                        && canFire("PORTSCAN_OUT:" + peerIp, now, cfg.cooldownSeconds())) {
                    String samplePorts = samplePortList(outPorts.keySet());
                    alerts.add(createEvent(
                            now,
                            AlertEvent.Severity.CRITICAL,
                            AlertEvent.Category.PORT_SCAN,
                            peerIp,
                            "Nghi ngờ quét port tới " + peerIp + " (" + outCount + " port)",
                            String.format(Locale.ROOT,
                                    "Phát hiện kết nối tới %d cổng khác nhau trên IP %s trong %d giây gần nhất (ví dụ cổng: %s).",
                                    outCount, peerIp, cfg.portScanWindowSeconds(), samplePorts)));
                } else if (inCount >= minPorts && isLikelyPortScan(inPorts.keySet())
                        && canFire("PORTSCAN_IN:" + peerIp, now, cfg.cooldownSeconds())) {
                    String samplePorts = samplePortList(inPorts.keySet());
                    alerts.add(createEvent(
                            now,
                            AlertEvent.Severity.CRITICAL,
                            AlertEvent.Category.PORT_SCAN,
                            peerIp,
                            "Phát hiện IP " + peerIp + " quét " + inCount + " port cục bộ",
                            String.format(Locale.ROOT,
                                    "IP %s đã mở kết nối đến %d cổng cục bộ khác nhau trong %d giây (ví dụ cổng: %s).",
                                    peerIp, inCount, cfg.portScanWindowSeconds(), samplePorts)));
                }
            }
        }

        return alerts;
    }

    /**
     * Phân biệt quét port thật với hành vi hợp lệ của trình duyệt và các dịch vụ nội bộ.
     *
     * <p>Các ứng dụng nội bộ trên {@code 127.0.0.1} hoặc trình duyệt mở nhiều tab sẽ sinh rất nhiều
     * cổng tạm thời (ephemeral port &gt;= 49152 theo chuẩn IANA). Ngược lại, quét port thật (ví dụ {@code nmap})
     * sẽ chạm ít nhất một nửa số cổng là cổng dịch vụ/đã đăng ký (&lt; 49152) và tối thiểu 3 cổng như vậy.
     */
    private static boolean isLikelyPortScan(Set<Integer> ports) {
        int servicePorts = 0;
        for (int port : ports) {
            if (port < 49152) {
                servicePorts++;
            }
        }
        return servicePorts >= Math.max(3, ports.size() / 2);
    }

    /** Kiểm tra một địa chỉ IP đơn lẻ có nằm trong blacklist và đủ điều kiện hết cooldown hay không. */
    private void checkBlacklist(String ip, ConnectionInfo conn, AlertConfig cfg, long now,
                                Set<String> seenInPass, List<AlertEvent> alerts) {
        if (!isConcreteIp(ip) || !seenInPass.add(ip)) return;
        if (!cfg.matchesBlacklist(ip)) return;
        String key = "BLACKLIST:" + ip;
        if (canFire(key, now, cfg.cooldownSeconds())) {
            alerts.add(createEvent(
                    now,
                    AlertEvent.Severity.CRITICAL,
                    AlertEvent.Category.BLACKLIST_IP,
                    ip,
                    "Phát hiện kết nối tới IP đen: " + ip,
                    String.format(Locale.ROOT,
                            "Kết nối %s %s:%d → %s:%d (trạng thái %s, PID %d) trùng khớp danh sách IP đen.",
                            conn.protocol(), conn.localAddress(), conn.localPort(),
                            conn.remoteAddress(), conn.remotePort(), conn.state(), conn.pid())));
        }
    }

    /** Tạo một {@link AlertEvent} mới với ID tăng tuần tự và trạng thái chưa đọc. */
    private AlertEvent createEvent(long now, AlertEvent.Severity severity, AlertEvent.Category category,
                                   String sourceIp, String title, String message) {
        return new AlertEvent(
                idSequence.getAndIncrement(),
                now,
                severity,
                category,
                sourceIp,
                title,
                message,
                false);
    }

    /**
     * Kiểm tra khóa quy tắc {@code key} đã hết thời gian nghỉ (cooldown) chưa;
     * nếu hợp lệ thì cập nhật ngay mốc phát cảnh báo gần nhất để chặn trùng lặp ở các chu kỳ sau.
     */
    private boolean canFire(String key, long now, int cooldownSeconds) {
        Long previous = lastAlertByKey.get(key);
        if (previous != null && (now - previous) < cooldownSeconds * 1000L) {
            return false;
        }
        lastAlertByKey.put(key, now);
        return true;
    }

    /**
     * Dọn các cổng có thời điểm ghi nhận cũ hơn {@code cutoffMillis} khỏi cửa sổ trượt
     * và xóa luôn IP khỏi map nếu không còn cổng nào hoạt động để tránh phình bộ nhớ.
     */
    private static void pruneOldEntries(Map<String, Map<Integer, Long>> map, long cutoffMillis) {
        Iterator<Map.Entry<String, Map<Integer, Long>>> outer = map.entrySet().iterator();
        while (outer.hasNext()) {
            Map<Integer, Long> ports = outer.next().getValue();
            ports.entrySet().removeIf(entry -> entry.getValue() < cutoffMillis);
            if (ports.isEmpty()) {
                outer.remove();
            }
        }
    }

    /** Bỏ qua các địa chỉ giữ chỗ/chưa xác định thường xuất hiện ở socket {@code LISTEN} ({@code *}, {@code 0.0.0.0}, {@code ::}). */
    private static boolean isConcreteIp(String ip) {
        if (ip == null || ip.isBlank()) return false;
        String trimmed = ip.trim();
        return !"*".equals(trimmed)
                && !"0.0.0.0".equals(trimmed)
                && !"::".equals(trimmed)
                && !"0:0:0:0:0:0:0:0".equals(trimmed);
    }

    /** Trích tối đa 8 cổng nhỏ nhất làm ví dụ hiển thị trong mô tả cảnh báo quét port. */
    private static String samplePortList(Set<Integer> ports) {
        String joined = ports.stream()
                .sorted()
                .limit(8)
                .map(String::valueOf)
                .collect(Collectors.joining(", "));
        return ports.size() > 8 ? joined + ", ..." : joined;
    }

    private static String formatRate(double mbps) {
        return String.format(Locale.ROOT, "%.2f MB/s", mbps);
    }
}
