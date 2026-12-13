package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.monitor.bandwidth.BandwidthHistory;
import com.nhom5.netmonitor.monitor.bandwidth.BandwidthMonitor.InterfaceInfo;
import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.OptionalDouble;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm thử định dạng dung lượng và bảo toàn lịch sử phiên khi chuyển đổi giữa các card mạng. */
class MonitorSessionSwitchTest {

    private static BandwidthSample sample(String id, long timestamp, long totalRecv, long totalSent,
                                          double recvRate, double sentRate) {
        return new BandwidthSample(
                id,
                "Adapter " + id,
                timestamp,
                totalRecv,
                totalSent,
                recvRate,
                sentRate,
                1_000_000_000L,
                OptionalDouble.of(1.0));
    }

    @Test
    void volumeFormatsBytesKilobytesMegabytesAndGigabytes() {
        assertEquals("0 B", TrafficChart.volume(0L));
        assertEquals("512 B", TrafficChart.volume(512L));
        assertEquals("7.45 KB", TrafficChart.volume(7_450L));
        assertEquals("1.50 MB", TrafficChart.volume(1_500_000L));
        assertEquals("2.00 GB", TrafficChart.volume(2_000_000_000L));
    }

    @Test
    void switchingCardsPreservesSessionTotalsAndUntrackingResetsHistory() {
        MonitorSession session = MonitorSession.createForTest();
        try {
            InterfaceInfo cardA = new InterfaceInfo("eth0", "Intel Ethernet", 1_000_000_000L);
            InterfaceInfo cardB = new InterfaceInfo("wlan0", "Intel Wi-Fi", 600_000_000L);
            session.setAvailableCardsForTest(List.of(cardA, cardB));

            session.setCardTracked(cardA, true);
            session.setCardTracked(cardB, true);
            session.viewCard(cardA);

            session.acceptSampleForTest(sample("eth0", 1_000L, 10_000L, 2_000L, 0.0, 0.0));
            session.acceptSampleForTest(sample("eth0", 2_000L, 17_450L, 3_500L, 7_450.0, 1_500.0));
            session.acceptSampleForTest(sample("wlan0", 1_000L, 50_000L, 8_000L, 0.0, 0.0));
            session.acceptSampleForTest(sample("wlan0", 2_000L, 52_500L, 9_000L, 2_500.0, 1_000.0));

            // Chuyển sang B rồi quay lại A: tổng byte và các thống kê của cả hai card phải được giữ nguyên.
            session.viewCard(cardB);
            assertEquals(cardB, session.viewedCard());
            session.viewCard(cardA);
            assertEquals(cardA, session.viewedCard());

            BandwidthHistory historyA = session.historyFor("eth0");
            BandwidthHistory historyB = session.historyFor("wlan0");
            assertNotNull(historyA);
            assertNotNull(historyB);
            assertEquals(7_450L, historyA.sessionStats().totalBytesRecv());
            assertEquals(1_500L, historyA.sessionStats().totalBytesSent());
            assertEquals(2, historyA.sessionStats().sampleCount());
            assertEquals(2_500L, historyB.sessionStats().totalBytesRecv());
            assertEquals(1_000L, historyB.sessionStats().totalBytesSent());
            assertEquals(2, historyB.sessionStats().sampleCount());

            // Bỏ theo dõi A rồi theo dõi lại A: lịch sử của A phải bị xóa về 0, còn B vẫn giữ nguyên.
            session.setCardTracked(cardA, false);
            session.setCardTracked(cardA, true);
            BandwidthHistory resetA = session.historyFor("eth0");
            assertNotNull(resetA);
            assertEquals(0L, resetA.sessionStats().totalBytesRecv());
            assertEquals(0L, resetA.sessionStats().totalBytesSent());
            assertEquals(0L, resetA.sessionStats().sampleCount());
            assertEquals(2_500L, session.historyFor("wlan0").sessionStats().totalBytesRecv());
        } finally {
            session.close();
        }
    }

    @Test
    void opensAndSwitchesAllSevenScreensWithoutErrors() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "Cần môi trường đồ họa để kiểm thử Swing");
        MonitorSession session = MonitorSession.createForTest();
        try {
            SwingUtilities.invokeAndWait(() -> {
                for (int page = 0; page < 7; page++) {
                    session.show(page);
                }
                session.simulatePortScanAlert();
                session.simulateBandwidthAlert();
                session.show(4);
            });
        } finally {
            SwingUtilities.invokeAndWait(session::close);
        }
    }
}
