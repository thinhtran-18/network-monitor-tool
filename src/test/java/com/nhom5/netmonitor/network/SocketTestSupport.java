package com.nhom5.netmonitor.network;

import com.nhom5.netmonitor.core.BandwidthSample;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.fail;

final class SocketTestSupport {
    static final String VALID_METRICS = "{\"type\":\"METRICS\",\"version\":1,\"timestamp\":1700000000000,"
            + "\"interfaceId\":\"loopback-test\",\"recvBytesPerSec\":1250.5,\"sentBytesPerSec\":2500.25}";

    static int unusedPort() throws IOException {
        try (ServerSocket reservation = new ServerSocket(0)) {
            return reservation.getLocalPort();
        }
    }

    static BandwidthSample sample(String id) {
        return new BandwidthSample(id, "Test adapter", System.currentTimeMillis(), 2048, 4096,
                1250.5, 2500.25, 1_000_000_000L, OptionalDouble.empty());
    }

    static void await(BooleanSupplier condition, String description) throws InterruptedException {
        await(condition, Duration.ofSeconds(8), description);
    }

    static void await(BooleanSupplier condition, Duration timeout, String description)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                fail("Timed out waiting for " + description);
            }
            Thread.sleep(5);
        }
    }

    static void writeLine(Socket socket, String json) throws IOException {
        socket.getOutputStream().write((json + "\n").getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
    }

    static final class Probe implements AutoCloseable {
        final List<String> statuses = new CopyOnWriteArrayList<>();
        final List<SocketService.Event> events = new CopyOnWriteArrayList<>();
        final SocketService service = new SocketService(statuses::add, events::add);

        void start(int port) throws InterruptedException {
            int firstNewStatus = statuses.size();
            service.startServer(port);
            await(() -> statuses.stream().skip(firstNewStatus)
                    .anyMatch(s -> s.startsWith("Server đang lắng nghe")),
                    "server ready: " + statuses);
        }

        void connect(int port) throws InterruptedException {
            service.connect("127.0.0.1", port);
            await(service::isConnected, "client connection: " + statuses);
        }

        long metricCount() {
            return events.stream().filter(e -> e.metrics() != null).count();
        }

        long resultCount() {
            return events.stream().filter(e -> e.result() != null).count();
        }

        SocketService.TransferResult lastResult() {
            return events.stream().filter(e -> e.result() != null)
                    .reduce((first, second) -> second).orElseThrow().result();
        }

        boolean hasError() {
            return events.stream().anyMatch(e -> e.type().contains("Lỗi")
                    || e.type().equals("Bản tin lỗi"));
        }

        @Override public void close() {
            service.close();
        }
    }

    private SocketTestSupport() { }
}
