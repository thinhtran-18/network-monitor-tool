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
 * Bộ máy phát hiện bất thường theo quy tắc ngưỡng và cửa sổ thời gian trượt (sliding window):
 * <ul>
 *   <li>Cảnh báo vượt ngưỡng băng thông Download / Upload (MB/s) hoặc % băng thông sử dụng.</li>
 *   <li>Phát hiện dấu hiệu quét port (Port Scan): một địa chỉ IP mở kết nối tới nhiều port khác nhau
 *       trong khoảng thời gian ngắn (hỗ trợ phát hiện cả hướng vào và hướng ra như khi chạy {@code nmap}).</li>
 *   <li>Phát hiện kết nối tới/từ các địa chỉ nằm trong danh sách IP đen (Blacklist).</li>
 * </ul>
 */
public final class AnomalyDetector {
    private final AtomicLong idSequence = new AtomicLong(1);
    private final LongSupplier clock;
    private volatile AlertConfig config;

    // Cửa sổ trượt theo IP: remoteIp -> (port -> timestampMillis lần thấy gần nhất).
    private final Map<String, Map<Integer, Long>> inboundPortsByPeer = new HashMap<>();
    private final Map<String, Map<Integer, Long>> outboundPortsByPeer = new HashMap<>();
    // Lưu thời điểm phát cảnh báo gần nhất cho từng khóa quy tắc để chống spam (cooldown).
    private final Map<String, Long> lastAlertByKey = new HashMap<>();

    public AnomalyDetector() {
        this(AlertConfig.defaults(), System::currentTimeMillis);
    }

    public AnomalyDetector(AlertConfig config, LongSupplier clock) {
        this.config = config == null ? AlertConfig.defaults() : config;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public AlertConfig config() {
        return config;
    }

    public synchronized void updateConfig(AlertConfig newConfig) {
        this.config = newConfig == null ? AlertConfig.defaults() : newConfig;
    }

    /** Đặt lại bộ nhớ cửa sổ quét port và lịch sử cooldown. */
    public synchronized void reset() {
        inboundPortsByPeer.clear();
        outboundPortsByPeer.clear();
        lastAlertByKey.clear();
    }

    /**
     * Đánh giá một mẫu băng thông mới theo các ngưỡng Download, Upload và % sử dụng.
     *
     * @return danh sách cảnh báo mới phát sinh (rỗng nếu bình thường hoặc đang trong thời gian cooldown)
     */
    public synchronized List<AlertEvent> evaluateBandwidth(BandwidthSample sample) {
        if (sample == null) return List.of();
        AlertConfig cfg = this.config;
        if (!cfg.bandwidthEnabled()) return List.of();

        long now = clock.getAsLong();
        List<AlertEvent> alerts = new ArrayList<>();
        double downMBps = sample.recvBytesPerSec() / 1_000_000.0;
        double upMBps = sample.sentBytesPerSec() / 1_000_000.0;

        if (cfg.maxDownloadMBps() > 0 && downMBps >= cfg.maxDownloadMBps()) {
            String key = "BW_DOWN:" + sample.interfaceId();
            if (canFire(key, now, cfg.cooldownSeconds())) {
                alerts.add(new AlertEvent(
                        idSequence.getAndIncrement(),
                        now,
                        downMBps >= cfg.maxDownloadMBps() * 1.5
                                ? AlertEvent.Severity.CRITICAL : AlertEvent.Severity.WARNING,
                        AlertEvent.Category.BANDWIDTH_THRESHOLD,
                        sample.displayName(),
                        "Download vượt ngưỡng (" + formatRate(downMBps) + ")",
                        String.format(Locale.ROOT,
                                "Card %s đạt Download %.2f MB/s (ngưỡng cho phép: %.2f MB/s).",
                                sample.displayName(), downMBps, cfg.maxDownloadMBps()),
                        false));
            }
        }

        if (cfg.maxUploadMBps() > 0 && upMBps >= cfg.maxUploadMBps()) {
            String key = "BW_UP:" + sample.interfaceId();
            if (canFire(key, now, cfg.cooldownSeconds())) {
                alerts.add(new AlertEvent(
                        idSequence.getAndIncrement(),
                        now,
                        upMBps >= cfg.maxUploadMBps() * 1.5
                                ? AlertEvent.Severity.CRITICAL : AlertEvent.Severity.WARNING,
                        AlertEvent.Category.BANDWIDTH_THRESHOLD,
                        sample.displayName(),
                        "Upload vượt ngưỡng (" + formatRate(upMBps) + ")",
                        String.format(Locale.ROOT,
                                "Card %s đạt Upload %.2f MB/s (ngưỡng cho phép: %.2f MB/s).",
                                sample.displayName(), upMBps, cfg.maxUploadMBps()),
                        false));
            }
        }

        if (cfg.maxUsagePercent() > 0 && sample.usagePercent().isPresent()) {
            double pct = sample.usagePercent().getAsDouble();
            if (pct >= cfg.maxUsagePercent()) {
                String key = "BW_PCT:" + sample.interfaceId();
                if (canFire(key, now, cfg.cooldownSeconds())) {
                    alerts.add(new AlertEvent(
                            idSequence.getAndIncrement(),
                            now,
                            pct >= 95.0 ? AlertEvent.Severity.CRITICAL : AlertEvent.Severity.WARNING,
                            AlertEvent.Category.BANDWIDTH_THRESHOLD,
                            sample.displayName(),
                            String.format(Locale.ROOT, "Băng thông sử dụng đạt %.1f%%", pct),
                            String.format(Locale.ROOT,
                                    "Card %s đang sử dụng %.1f%% băng thông liên kết (ngưỡng: %.1f%%).",
                                    sample.displayName(), pct, cfg.maxUsagePercent()),
                            false));
                }
            }
        }
        return alerts;
    }

    /**
     * Đánh giá ảnh chụp danh sách kết nối TCP/UDP:
     * 1) Kiểm tra danh sách IP đen (Blacklist).
     * 2) Cập nhật cửa sổ trượt và phát hiện hành vi quét nhiều port từ/đến cùng một IP.
     */
    public synchronized List<AlertEvent> evaluateConnections(List<ConnectionInfo> connections) {
        if (connections == null || connections.isEmpty()) return List.of();
        AlertConfig cfg = this.config;
        long now = clock.getAsLong();
        long windowMillis = cfg.portScanWindowSeconds() * 1000L;
        List<AlertEvent> alerts = new ArrayList<>();

        // 1. Kiểm tra danh sách IP đen.
        if (cfg.blacklistEnabled() && !cfg.blacklistedIps().isEmpty()) {
            Set<String> matchedIps = new LinkedHashSet<>();
            for (ConnectionInfo conn : connections) {
                checkBlacklist(conn.remoteAddress(), conn, cfg, now, matchedIps, alerts);
                checkBlacklist(conn.localAddress(), conn, cfg, now, matchedIps, alerts);
            }
        }

        // 2. Phát hiện quét port theo cửa sổ thời gian trượt.
        if (cfg.portScanEnabled()) {
            pruneOldEntries(inboundPortsByPeer, now - windowMillis);
            pruneOldEntries(outboundPortsByPeer, now - windowMillis);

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

                // Tránh cảnh báo giả cho các port ephemeral thông thường của kết nối hợp lệ
                // bằng cách ưu tiên kiểm tra khi một IP đích chạm nhiều cổng dịch vụ/cổng khác nhau.
                if (outCount >= minPorts && canFire("PORTSCAN_OUT:" + peerIp, now, cfg.cooldownSeconds())) {
                    String samplePorts = samplePortList(outPorts.keySet());
                    alerts.add(new AlertEvent(
                            idSequence.getAndIncrement(),
                            now,
                            AlertEvent.Severity.CRITICAL,
                            AlertEvent.Category.PORT_SCAN,
                            peerIp,
                            "Nghi ngờ quét port tới " + peerIp + " (" + outCount + " port)",
                            String.format(Locale.ROOT,
                                    "Phát hiện kết nối tới %d cổng khác nhau trên IP %s trong %d giây gần nhất (ví dụ cổng: %s).",
                                    outCount, peerIp, cfg.portScanWindowSeconds(), samplePorts),
                            false));
                } else if (inCount >= minPorts && isLikelyInboundScan(inPorts.keySet())
                        && canFire("PORTSCAN_IN:" + peerIp, now, cfg.cooldownSeconds())) {
                    String samplePorts = samplePortList(inPorts.keySet());
                    alerts.add(new AlertEvent(
                            idSequence.getAndIncrement(),
                            now,
                            AlertEvent.Severity.CRITICAL,
                            AlertEvent.Category.PORT_SCAN,
                            peerIp,
                            "Phát hiện IP " + peerIp + " quét " + inCount + " port cục bộ",
                            String.format(Locale.ROOT,
                                    "IP %s đã mở kết nối đến %d cổng cục bộ khác nhau trong %d giây (ví dụ cổng: %s).",
                                    peerIp, inCount, cfg.portScanWindowSeconds(), samplePorts),
                            false));
                }
            }
        }

        return alerts;
    }

    /**
     * Phân biệt quét port vào các cổng lắng nghe/dịch vụ (< 49152) với trường hợp trình duyệt mở nhiều
     * kết nối HTTP/HTTPS dùng cổng tạm (ephemeral port >= 49152) tới cùng 1 máy chủ CDN.
     */
    private static boolean isLikelyInboundScan(Set<Integer> localPorts) {
        int servicePorts = 0;
        for (int port : localPorts) {
            if (port < 49152) {
                servicePorts++;
            }
        }
        return servicePorts >= Math.max(3, localPorts.size() / 2);
    }

    private void checkBlacklist(String ip, ConnectionInfo conn, AlertConfig cfg, long now,
                                Set<String> seenInPass, List<AlertEvent> alerts) {
        if (!isConcreteIp(ip) || !seenInPass.add(ip)) return;
        if (!cfg.matchesBlacklist(ip)) return;
        String key = "BLACKLIST:" + ip;
        if (canFire(key, now, cfg.cooldownSeconds())) {
            alerts.add(new AlertEvent(
                    idSequence.getAndIncrement(),
                    now,
                    AlertEvent.Severity.CRITICAL,
                    AlertEvent.Category.BLACKLIST_IP,
                    ip,
                    "Phát hiện kết nối tới IP đen: " + ip,
                    String.format(Locale.ROOT,
                            "Kết nối %s %s:%d → %s:%d (trạng thái %s, PID %d) trùng khớp danh sách IP đen.",
                            conn.protocol(), conn.localAddress(), conn.localPort(),
                            conn.remoteAddress(), conn.remotePort(), conn.state(), conn.pid()),
                    false));
        }
    }

    private boolean canFire(String key, long now, int cooldownSeconds) {
        Long previous = lastAlertByKey.get(key);
        if (previous != null && (now - previous) < cooldownSeconds * 1000L) {
            return false;
        }
        lastAlertByKey.put(key, now);
        return true;
    }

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

    private static boolean isConcreteIp(String ip) {
        if (ip == null || ip.isBlank()) return false;
        String trimmed = ip.trim();
        return !"*".equals(trimmed)
                && !"0.0.0.0".equals(trimmed)
                && !"::".equals(trimmed)
                && !"0:0:0:0:0:0:0:0".equals(trimmed);
    }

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
