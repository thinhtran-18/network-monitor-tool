package com.nhom5.netmonitor.alert;

import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.core.ConnectionInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm thử đơn vị cho Hướng cải tiến 2: cảnh báo băng thông, quét port, danh sách IP đen và quản lý sự kiện. */
class AlertSystemTest {

    @Test
    void detectsBandwidthThresholdsAndRespectsCooldown() {
        AtomicLong now = new AtomicLong(100_000L);
        AlertConfig cfg = new AlertConfig(
                true, 10.0, 5.0, 80.0,
                false, 10, 30,
                false, Set.of(), 15,
                false, false, "", "");
        AnomalyDetector detector = new AnomalyDetector(cfg, now::get);

        // Dưới ngưỡng -> không cảnh báo
        BandwidthSample normal = new BandwidthSample("eth0", "Realtek GbE", now.get(),
                1000, 1000, 2_000_000, 1_000_000, 1_000_000_000L, OptionalDouble.of(2.4));
        assertTrue(detector.evaluateBandwidth(normal).isEmpty());

        // Vượt cả Download, Upload và % sử dụng -> phát đủ 3 cảnh báo
        BandwidthSample spike = new BandwidthSample("eth0", "Realtek GbE", now.get(),
                2000, 2000, 18_000_000, 7_000_000, 100_000_000L, OptionalDouble.of(92.0));
        List<AlertEvent> fired = detector.evaluateBandwidth(spike);
        assertEquals(3, fired.size());
        assertTrue(fired.stream().allMatch(e -> e.category() == AlertEvent.Category.BANDWIDTH_THRESHOLD));

        // Trong thời gian cooldown (5 giây < 15 giây) -> không phát lại
        now.addAndGet(5_000L);
        assertTrue(detector.evaluateBandwidth(spike).isEmpty());

        // Sau cooldown (tổng 16 giây >= 15 giây) -> phát lại được
        now.addAndGet(11_000L);
        assertEquals(3, detector.evaluateBandwidth(spike).size());
    }

    @Test
    void detectsOutboundAndInboundPortScansWithinWindow() {
        AtomicLong now = new AtomicLong(200_000L);
        AlertConfig cfg = new AlertConfig(
                false, 50, 20, 80,
                true, 6, 30,
                false, Set.of(), 10,
                false, false, "", "");
        AnomalyDetector detector = new AnomalyDetector(cfg, now::get);

        // Mô phỏng quét 6 cổng đích khác nhau trên cùng 1 IP trong 10 giây
        List<ConnectionInfo> batch1 = List.of(
                new ConnectionInfo("TCP", "192.168.1.25", 50001, "198.51.100.20", 21, "SYN_SENT", 1000),
                new ConnectionInfo("TCP", "192.168.1.25", 50002, "198.51.100.20", 22, "SYN_SENT", 1000),
                new ConnectionInfo("TCP", "192.168.1.25", 50003, "198.51.100.20", 23, "SYN_SENT", 1000));
        assertTrue(detector.evaluateConnections(batch1).isEmpty());

        now.addAndGet(4_000L);
        List<ConnectionInfo> batch2 = List.of(
                new ConnectionInfo("TCP", "192.168.1.25", 50004, "198.51.100.20", 80, "SYN_SENT", 1000),
                new ConnectionInfo("TCP", "192.168.1.25", 50005, "198.51.100.20", 443, "SYN_SENT", 1000),
                new ConnectionInfo("TCP", "192.168.1.25", 50006, "198.51.100.20", 3306, "SYN_SENT", 1000));
        List<AlertEvent> scanAlerts = detector.evaluateConnections(batch2);
        assertEquals(1, scanAlerts.size());
        assertEquals(AlertEvent.Category.PORT_SCAN, scanAlerts.get(0).category());
        assertEquals(AlertEvent.Severity.CRITICAL, scanAlerts.get(0).severity());
        assertEquals("198.51.100.20", scanAlerts.get(0).sourceIp());

        // Kiểm tra quét hướng vào (1 IP lạ chạm nhiều cổng dịch vụ cục bộ < 49152)
        now.addAndGet(12_000L);
        List<ConnectionInfo> inboundScan = new ArrayList<>();
        for (int p = 20; p < 27; p++) {
            inboundScan.add(new ConnectionInfo("TCP", "192.168.1.25", p, "203.0.113.55", 54321, "SYN_RECV", 0));
        }
        List<AlertEvent> inAlerts = detector.evaluateConnections(inboundScan);
        assertEquals(1, inAlerts.size());
        assertEquals(AlertEvent.Category.PORT_SCAN, inAlerts.get(0).category());
        assertEquals("203.0.113.55", inAlerts.get(0).sourceIp());
    }

    @Test
    void matchesExactWildcardAndCidrBlacklistIps() {
        AlertConfig cfg = AlertConfig.defaults().withBlacklistedIps(
                Set.of("203.0.113.99", "198.51.100.*", "10.20.0.0/16"));
        assertTrue(cfg.matchesBlacklist("203.0.113.99"));
        assertTrue(cfg.matchesBlacklist("198.51.100.42"));
        assertTrue(cfg.matchesBlacklist("10.20.5.7"));
        assertFalse(cfg.matchesBlacklist("10.21.5.7"));
        assertFalse(cfg.matchesBlacklist("8.8.8.8"));

        try (AlertManager manager = new AlertManager(
                new AnomalyDetector(cfg, () -> 500_000L),
                new AlertNotifier(false))) {
            List<AlertEvent> fired = manager.processConnections(List.of(
                    new ConnectionInfo("TCP", "192.168.1.25", 51000, "10.20.3.4", 443, "ESTABLISHED", 4321)));
            assertEquals(1, fired.size());
            assertEquals(AlertEvent.Category.BLACKLIST_IP, fired.get(0).category());
            assertEquals(1, manager.unreadCount());

            manager.acknowledgeAll();
            assertEquals(0, manager.unreadCount());
        }
    }

    @Test
    void ignoresEphemeralLoopbackConnectionsToPreventFalsePortScanAlerts() {
        AlertConfig cfg = new AlertConfig(
                false, 50, 20, 80,
                true, 10, 30,
                false, Set.of(), 10,
                false, false, "", "");
        AnomalyDetector detector = new AnomalyDetector(cfg, () -> 300_000L);

        // Mô phỏng 30 kết nối loopback nội bộ dùng cổng ephemeral >= 49152 (như IDE/trình duyệt trên Windows)
        List<ConnectionInfo> ephemeralLoopback = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            ephemeralLoopback.add(new ConnectionInfo(
                    "TCP", "127.0.0.1", 8080, "127.0.0.1", 50060 + i, "ESTABLISHED", 1234));
        }
        assertTrue(detector.evaluateConnections(ephemeralLoopback).isEmpty());
    }
}
