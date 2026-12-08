package com.nhom5.netmonitor.monitor.bandwidth;

import com.nhom5.netmonitor.core.BandwidthListener;
import com.nhom5.netmonitor.core.BandwidthSample;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import oshi.hardware.NetworkIF;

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

    @Test
    void bandwidthMonitorValidatesConstructorArguments() {
        assertThrows(NullPointerException.class, () -> new BandwidthMonitor(null, 100));
        assertThrows(IllegalArgumentException.class, () -> new BandwidthMonitor(List::of, 99));
    }

    @Test
    void bandwidthMonitorReportsReadAndMissingErrorsThenRecoversWithoutSpike() throws InterruptedException {
        AtomicBoolean present = new AtomicBoolean(true);
        AtomicBoolean updateOk = new AtomicBoolean(true);
        AtomicLong bytesRecv = new AtomicLong(1_000_000L);
        AtomicLong bytesSent = new AtomicLong(500_000L);

        NetworkIF fakeIf = fakeNetworkIf("eth0", "Fake Ethernet", 1_000_000_000L,
                updateOk, bytesRecv, bytesSent);

        BandwidthMonitor monitor = new BandwidthMonitor(
                () -> present.get() ? List.of(fakeIf) : List.of(),
                100);
        monitor.selectInterfaces(Set.of("eth0"));

        List<BandwidthSample> samples = new ArrayList<>();
        List<String> errorIds = new ArrayList<>();
        List<Throwable> errors = new ArrayList<>();
        monitor.addListener(new BandwidthListener() {
            @Override
            public void onBandwidthSample(BandwidthSample sample) {
                samples.add(sample);
            }

            @Override
            public void onBandwidthError(String interfaceId, Throwable error) {
                errorIds.add(interfaceId);
                errors.add(error);
            }
        });

        Map<String, BandwidthMonitor.Baseline> baselines = new HashMap<>();

        // Sample 1: establishes baseline
        monitor.sampleOnceForTest(baselines);
        assertTrue(samples.isEmpty());
        assertTrue(errors.isEmpty());

        // Sample 2: normal delta
        Thread.sleep(20);
        bytesRecv.addAndGet(2_000L);
        bytesSent.addAndGet(1_000L);
        monitor.sampleOnceForTest(baselines);
        assertEquals(1, samples.size());
        assertTrue(samples.get(0).recvBytesPerSec() > 0);
        assertTrue(samples.get(0).sentBytesPerSec() > 0);

        // Sample 3: updateAttributes() fails -> error emitted and baseline cleared
        updateOk.set(false);
        monitor.sampleOnceForTest(baselines);
        assertEquals(1, errors.size());
        assertEquals("eth0", errorIds.get(0));
        assertTrue(errors.get(0).getMessage().contains("Không đọc được"));

        // Sample 4: card disappears -> error emitted and baseline remains cleared
        present.set(false);
        monitor.sampleOnceForTest(baselines);
        assertEquals(2, errors.size());
        assertEquals("eth0", errorIds.get(1));
        assertTrue(errors.get(1).getMessage().contains("ngắt") || errors.get(1).getMessage().contains("không tồn tại"));

        // Sample 5: card returns with jumped counters -> establishes fresh baseline without emitting spike
        present.set(true);
        updateOk.set(true);
        bytesRecv.set(50_000_000L);
        bytesSent.set(20_000_000L);
        monitor.sampleOnceForTest(baselines);
        assertEquals(1, samples.size());

        // Sample 6: next delta after recovery uses fresh baseline (no 49MB spike)
        Thread.sleep(20);
        bytesRecv.addAndGet(2_000L);
        bytesSent.addAndGet(1_000L);
        monitor.sampleOnceForTest(baselines);
        assertEquals(2, samples.size());
        BandwidthSample recovered = samples.get(1);
        assertTrue(recovered.recvBytesPerSec() > 0 && recovered.recvBytesPerSec() < 5_000_000.0,
                "Expected no abnormal spike after recovery, got " + recovered.recvBytesPerSec());
        assertTrue(recovered.sentBytesPerSec() > 0 && recovered.sentBytesPerSec() < 5_000_000.0,
                "Expected no abnormal spike after recovery, got " + recovered.sentBytesPerSec());
    }

    @Test
    void bandwidthMonitorStartAndStopLifecycleWithShortInterval() throws InterruptedException {
        AtomicBoolean present = new AtomicBoolean(true);
        AtomicBoolean updateOk = new AtomicBoolean(true);
        AtomicLong bytesRecv = new AtomicLong(10_000L);
        AtomicLong bytesSent = new AtomicLong(5_000L);

        NetworkIF fakeIf = fakeNetworkIf("eth0", "Fake Ethernet", 1_000_000_000L,
                updateOk, bytesRecv, bytesSent);
        BandwidthMonitor monitor = new BandwidthMonitor(
                () -> {
                    bytesRecv.addAndGet(1_000L);
                    bytesSent.addAndGet(500L);
                    return present.get() ? List.of(fakeIf) : List.of();
                },
                100);
        monitor.selectInterfaces(Set.of("eth0"));

        CountDownLatch sampleLatch = new CountDownLatch(1);
        CountDownLatch errorLatch = new CountDownLatch(1);
        monitor.addListener(new BandwidthListener() {
            @Override
            public void onBandwidthSample(BandwidthSample sample) {
                sampleLatch.countDown();
            }

            @Override
            public void onBandwidthError(String interfaceId, Throwable error) {
                if ("eth0".equals(interfaceId)) {
                    errorLatch.countDown();
                }
            }
        });

        monitor.start();
        try {
            assertTrue(sampleLatch.await(3, TimeUnit.SECONDS), "Expected bandwidth sample from background loop");
            present.set(false);
            assertTrue(errorLatch.await(3, TimeUnit.SECONDS), "Expected bandwidth error when card disappears");
        } finally {
            monitor.stop();
        }
    }

    private static NetworkIF fakeNetworkIf(String name, String displayName, long speed,
                                           AtomicBoolean updateOk, AtomicLong bytesRecv, AtomicLong bytesSent) {
        return (NetworkIF) Proxy.newProxyInstance(
                NetworkIF.class.getClassLoader(),
                new Class<?>[]{NetworkIF.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getDisplayName" -> displayName;
                    case "getSpeed" -> speed;
                    case "updateAttributes" -> updateOk.get();
                    case "getBytesRecv" -> bytesRecv.get();
                    case "getBytesSent" -> bytesSent.get();
                    case "getIPv4addr" -> new String[]{"192.168.1.10"};
                    case "getMacaddr" -> "00:11:22:33:44:55";
                    case "getPacketsSent" -> 10L;
                    case "getPacketsRecv" -> 20L;
                    case "getOutErrors" -> 0L;
                    case "getInErrors" -> 0L;
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) yield false;
                        if (rt == int.class) yield 0;
                        if (rt == long.class) yield 0L;
                        if (rt == double.class) yield 0.0;
                        if (rt == String.class) yield "";
                        if (rt == String[].class) yield new String[0];
                        yield null;
                    }
                });
    }
}
