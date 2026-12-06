package com.nhom5.netmonitor.monitor.bandwidth;

import com.nhom5.netmonitor.core.BandwidthSample;
import java.util.List;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm thử đơn vị cho module băng thông (BandwidthCalculator, BandwidthHistory, MultiCardTracker). */
class BandwidthModuleTest {

    private static BandwidthSample sample(String id, long ts, long totalRecv, long totalSent,
                                          double recvRate, double sentRate) {
        return new BandwidthSample(
                id,
                "Adapter " + id,
                ts,
                totalRecv,
                totalSent,
                recvRate,
                sentRate,
                1_000_000_000L,
                BandwidthCalculator.usagePercent(recvRate, sentRate, 1_000_000_000L));
    }

    @Test
    void calculatorHandlesValidAndInvalidIntervals() {
        assertEquals(1000.0, BandwidthCalculator.bytesPerSecond(100, 1100, 1000), 1e-6);
        assertEquals(2000.0, BandwidthCalculator.bytesPerSecond(0, 1000, 500), 1e-6);
        assertEquals(-1.0, BandwidthCalculator.bytesPerSecond(1000, 500, 1000));
        assertEquals(-1.0, BandwidthCalculator.bytesPerSecond(100, 200, 0));
        assertEquals(-1.0, BandwidthCalculator.bytesPerSecond(100, 200, -10));
    }

    @Test
    void calculatorUsagePercentClampsAndHandlesZeroSpeed() {
        assertEquals(OptionalDouble.empty(), BandwidthCalculator.usagePercent(1000, 1000, 0));
        assertEquals(OptionalDouble.empty(), BandwidthCalculator.usagePercent(1000, 1000, -1));
        OptionalDouble half = BandwidthCalculator.usagePercent(50_000_000, 12_500_000, 1_000_000_000L);
        assertTrue(half.isPresent());
        assertEquals(50.0, half.getAsDouble(), 1e-6);

        OptionalDouble capped = BandwidthCalculator.usagePercent(500_000_000, 500_000_000, 1_000_000_000L);
        assertTrue(capped.isPresent());
        assertEquals(100.0, capped.getAsDouble(), 1e-6);
    }

    @Test
    void historyComputesSessionStatsAndSurvivesCounterReset() {
        BandwidthHistory history = new BandwidthHistory(10);
        history.add(sample("eth0", 1000, 10_000, 5_000, 100.0, 50.0));
        history.add(sample("eth0", 2000, 10_500, 5_200, 500.0, 200.0));
        // Mô phỏng counter bị reset về nhỏ hơn mẫu trước
        history.add(sample("eth0", 3000, 100, 50, 300.0, 100.0));
        history.add(sample("eth0", 4000, 400, 150, 300.0, 100.0));

        BandwidthHistory.Stats stats = history.sessionStats();
        assertEquals(4, stats.sampleCount());
        // Delta dương: (10500-10000) + 0 + (400-100) = 800
        assertEquals(800, stats.totalBytesRecv());
        // Delta dương: (5200-5000) + 0 + (150-50) = 300
        assertEquals(300, stats.totalBytesSent());
        assertEquals(300.0, stats.avgRecvBytesPerSec(), 1e-6);
        assertEquals(112.5, stats.avgSentBytesPerSec(), 1e-6);
        assertEquals(500.0, stats.maxRecvBytesPerSec(), 1e-6);
        assertEquals(200.0, stats.maxSentBytesPerSec(), 1e-6);
        assertEquals(100.0, stats.minRecvBytesPerSec(), 1e-6);
        assertEquals(50.0, stats.minSentBytesPerSec(), 1e-6);
        assertEquals(3000, stats.durationMillis());
    }

    @Test
    void historyRespectsRingBufferLimitAndWindowFilter() {
        BandwidthHistory history = new BandwidthHistory(10);
        for (int i = 0; i < 15; i++) {
            history.add(sample("eth0", i * 1000L, i * 100L, i * 50L, 100.0, 50.0));
        }
        assertEquals(10, history.size());
        assertEquals(15, history.sessionStats().sampleCount());
        assertEquals(14_000L, history.latest().timestampMillis());

        List<BandwidthSample> last3s = history.snapshot(3000L);
        assertEquals(4, last3s.size()); // timestamps 11000, 12000, 13000, 14000
        assertEquals(300L, history.windowStats(3000L).totalBytesRecv());

        history.clear();
        assertEquals(0, history.size());
        assertNull(history.latest());
        assertEquals(0, history.sessionStats().sampleCount());
    }

    @Test
    void multiCardTrackerSeparatesHistoriesPerInterface() {
        MultiCardTracker tracker = new MultiCardTracker(10);
        tracker.accept(sample("eth0", 1000, 1000, 500, 100.0, 50.0));
        tracker.accept(sample("wlan0", 1000, 2000, 800, 400.0, 200.0));
        tracker.accept(sample("eth0", 2000, 1500, 700, 500.0, 200.0));

        assertEquals(2, tracker.cardCount());
        assertEquals(2, tracker.getHistory("eth0").size());
        assertEquals(1, tracker.getHistory("wlan0").size());
        assertEquals(500L, tracker.getHistory("eth0").sessionStats().totalBytesRecv());
        assertEquals(400.0, tracker.getHistory("wlan0").sessionStats().maxRecvBytesPerSec(), 1e-6);

        tracker.clear("eth0");
        assertEquals(0, tracker.getHistory("eth0").size());
        assertEquals(1, tracker.getHistory("wlan0").size());

        tracker.clearAll();
        assertEquals(0, tracker.cardCount());
    }
}
