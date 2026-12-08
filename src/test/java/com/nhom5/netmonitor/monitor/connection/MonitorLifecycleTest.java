package com.nhom5.netmonitor.monitor.connection;

import com.nhom5.netmonitor.core.ConnectionFilter;
import com.nhom5.netmonitor.core.ConnectionInfo;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import oshi.software.os.InternetProtocolStats;
import oshi.software.os.OperatingSystem;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm thử vòng đời và xử lý lỗi của ConnectionMonitor. */
class MonitorLifecycleTest {

    @Test
    void connectionMonitorInvokesErrorListenerWhenScanThrowsAndRecoversThenClosesCleanly() throws InterruptedException {
        AtomicBoolean shouldFail = new AtomicBoolean(true);
        InternetProtocolStats stats = (InternetProtocolStats) Proxy.newProxyInstance(
                InternetProtocolStats.class.getClassLoader(),
                new Class<?>[]{InternetProtocolStats.class},
                (proxy, method, args) -> {
                    if ("getConnections".equals(method.getName())) {
                        if (shouldFail.get()) {
                            throw new IllegalStateException("scan failed");
                        }
                        return List.of();
                    }
                    return null;
                });
        OperatingSystem os = (OperatingSystem) Proxy.newProxyInstance(
                OperatingSystem.class.getClassLoader(),
                new Class<?>[]{OperatingSystem.class},
                (proxy, method, args) -> {
                    if ("getInternetProtocolStats".equals(method.getName())) {
                        return stats;
                    }
                    return null;
                });

        ConnectionMonitor monitor = new ConnectionMonitor(os);
        List<RuntimeException> errors = new CopyOnWriteArrayList<>();
        List<List<ConnectionInfo>> snapshots = new CopyOnWriteArrayList<>();
        CountDownLatch errorLatch = new CountDownLatch(1);
        CountDownLatch recoveryLatch = new CountDownLatch(1);

        monitor.start(
                250,
                new ConnectionFilter("", null),
                rows -> {
                    snapshots.add(rows);
                    recoveryLatch.countDown();
                },
                err -> {
                    errors.add(err);
                    errorLatch.countDown();
                });

        try {
            assertTrue(errorLatch.await(3, TimeUnit.SECONDS), "Expected errorListener to be invoked");
            assertEquals("scan failed", errors.get(0).getMessage());

            shouldFail.set(false);
            assertTrue(recoveryLatch.await(3, TimeUnit.SECONDS), "Expected scheduled scan to recover after error");
            assertTrue(snapshots.get(0).isEmpty());
        } finally {
            monitor.close();
            monitor.close();
        }
    }

    @Test
    void connectionMonitorThreeArgStartDelegatesAndClosesCleanly() throws InterruptedException {
        InternetProtocolStats stats = (InternetProtocolStats) Proxy.newProxyInstance(
                InternetProtocolStats.class.getClassLoader(),
                new Class<?>[]{InternetProtocolStats.class},
                (proxy, method, args) -> "getConnections".equals(method.getName()) ? List.of() : null);
        OperatingSystem os = (OperatingSystem) Proxy.newProxyInstance(
                OperatingSystem.class.getClassLoader(),
                new Class<?>[]{OperatingSystem.class},
                (proxy, method, args) -> "getInternetProtocolStats".equals(method.getName()) ? stats : null);

        ConnectionMonitor monitor = new ConnectionMonitor(os);
        CountDownLatch latch = new CountDownLatch(1);
        monitor.start(250, new ConnectionFilter("", null), rows -> latch.countDown());
        try {
            assertTrue(latch.await(3, TimeUnit.SECONDS), "Expected 3-arg start to emit connection snapshot");
        } finally {
            monitor.close();
        }
    }
}
