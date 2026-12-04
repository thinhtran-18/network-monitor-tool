package com.nhom5.netmonitor.network;

import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static com.nhom5.netmonitor.network.SocketTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in: mvn -Dtest=SocketSoakTest -Dsocket.soak.seconds=600 test. */
@EnabledIfSystemProperty(named = "socket.soak.seconds", matches = "[1-9][0-9]*")
class SocketSoakTest {
    @Test @DisplayName("TC-15: Four clients sustain real socket traffic for the requested duration")
    void sustainedMultiClientTraffic() throws Exception {
        int seconds = Integer.parseInt(System.getProperty("socket.soak.seconds"));
        assertTrue(seconds <= 86_400, "Keep one soak run within24 hours");
        Path output = Path.of(System.getProperty("socket.soak.output", "target/socket-test"));
        Files.createDirectories(output);
        int port = unusedPort();
        int clientCount = 4;
        long payloadBytes = 262_144;
        List<LoggedEndpoint> clients = new ArrayList<>();
        Instant startedAt = Instant.now();
        long started = System.nanoTime();
        long completedTransfers = 0;
        long serverTransfers = 0;
        long serverMetrics = 0;
        long elapsedNanos = 0;
        long rounds = 0;
        Throwable failure = null;
        try (LoggedEndpoint server = new LoggedEndpoint(output.resolve("soak-server.csv"))) {
            server.service.startServer(port);
            await(() -> server.statuses.stream().anyMatch(s -> s.startsWith("Server đang lắng nghe")),
                    "soak server ready");
            for (int i = 0; i < clientCount; i++) {
                LoggedEndpoint client = new LoggedEndpoint(output.resolve("soak-client-" + (i + 1) + ".csv"));
                clients.add(client);
                client.service.connect("127.0.0.1", port);
                await(client.service::isConnected, "soak client " + (i + 1));
            }
            // Duration starts once all clients are connected, so setup does not count as soak time.
            startedAt = Instant.now();
            started = System.nanoTime();
            long deadline = started + Duration.ofSeconds(seconds).toNanos();
            long nextRound = started;
            while (System.nanoTime() < deadline) {
                rounds++;
                long expected = rounds;
                for (LoggedEndpoint client : clients) {
                    assertTrue(client.service.isConnected(), "Soak client unexpectedly disconnected");
                    assertTrue(client.service.measure(payloadBytes), "Soak measurement rejected");
                }
                await(() -> clients.stream().allMatch(c -> c.resultCount() == expected)
                        && server.resultCount() == expected * clientCount,
                        Duration.ofSeconds(20), "soak round " + rounds);
                for (int i = 0; i < clients.size(); i++) {
                    LoggedEndpoint client = clients.get(i);
                    await(() -> !client.service.isMeasuring(), "soak measurement writer idle");
                    client.service.send(sample("loopback-client-" + (i + 1)));
                }
                await(() -> server.metricCount() >= expected * clientCount,
                        Duration.ofSeconds(8), "soak metrics round " + rounds);
                for (LoggedEndpoint endpoint : clients) endpoint.check();
                server.check();
                nextRound += Duration.ofSeconds(1).toNanos();
                long pause = Math.min(nextRound, deadline) - System.nanoTime();
                if (pause > 0) {
                    Thread.sleep(pause / 1_000_000, (int) (pause % 1_000_000));
                }
            }
            elapsedNanos = System.nanoTime() - started;
            completedTransfers = clients.stream().mapToLong(LoggedEndpoint::resultCount).sum();
            serverTransfers = server.resultCount();
            serverMetrics = server.metricCount();
            assertTrue(elapsedNanos >= Duration.ofSeconds(seconds).toNanos());
            assertEquals(rounds * clientCount, completedTransfers);
            assertEquals(completedTransfers, serverTransfers);
            assertTrue(serverMetrics >= completedTransfers);
            assertTrue(rounds > 0);
            for (LoggedEndpoint client : clients) {
                for (var event : client.events) {
                    if (event.result() != null) {
                        var result = event.result();
                        assertEquals(payloadBytes, result.payloadBytes());
                        assertTrue(result.durationNanos() > 0);
                        assertTrue(Double.isFinite(result.megabytesPerSecond()) && result.megabytesPerSecond() > 0);
                        assertTrue(Double.isFinite(result.rttMillis()) && result.rttMillis() >= 0);
                    }
                }
            }
        } catch (Throwable thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            for (LoggedEndpoint client : clients) client.close();
            if (elapsedNanos == 0) elapsedNanos = System.nanoTime() - started;
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("test_id", "TC-15");
            summary.put("status", failure == null ? "PASS" : "FAIL");
            summary.put("environment", "single-machine TCP loopback; four independent SocketService clients");
            summary.put("started_at_utc", startedAt.toString());
            summary.put("finished_at_utc", Instant.now().toString());
            summary.put("requested_seconds", seconds);
            summary.put("elapsed_seconds", elapsedNanos / 1_000_000_000.0);
            summary.put("client_count", clientCount);
            summary.put("payload_bytes_per_transfer", payloadBytes);
            summary.put("rounds", rounds);
            summary.put("client_completed_transfers", completedTransfers);
            summary.put("server_completed_transfers", serverTransfers);
            summary.put("server_metrics_records", serverMetrics);
            summary.put("acknowledged_payload_bytes", completedTransfers * payloadBytes);
            summary.put("java_version", System.getProperty("java.version"));
            summary.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
            if (failure != null) summary.put("failure", failure.toString());
            Files.writeString(output.resolve("soak-summary.json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(summary) + "\n");
        }
    }

    private static final class LoggedEndpoint implements AutoCloseable {
        final List<String> statuses = new CopyOnWriteArrayList<>();
        final List<SocketService.Event> events = new CopyOnWriteArrayList<>();
        final AtomicReference<IOException> logFailure = new AtomicReference<>();
        final SocketCsvLog log;
        final SocketService service;

        LoggedEndpoint(Path path) throws IOException {
            log = new SocketCsvLog(path);
            service = new SocketService(statuses::add, event -> {
                events.add(event);
                try {
                    log.append(event);
                } catch (IOException ex) {
                    logFailure.compareAndSet(null, ex);
                }
            });
        }

        long resultCount() {
            return events.stream().filter(e -> e.result() != null).count();
        }

        long metricCount() {
            return events.stream().filter(e -> e.metrics() != null).count();
        }

        void check() {
            assertNull(logFailure.get(), "CSV write failed");
            assertFalse(events.stream().anyMatch(e -> e.type().contains("Lỗi")
                    || e.type().equals("Bản tin lỗi")), "Network error during soak");
            assertFalse(statuses.stream().anyMatch(s -> s.startsWith("Lỗi")
                    || s.startsWith("Mất")), "Error status during soak");
        }

        @Override public void close() throws IOException {
            service.close();
            log.close();
        }
    }
}
