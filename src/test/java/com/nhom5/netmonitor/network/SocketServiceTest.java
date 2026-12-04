package com.nhom5.netmonitor.network;

import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.nhom5.netmonitor.network.SocketTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(25)
class SocketServiceTest {
    @Test @DisplayName("TC-01: Service client and server share the METRICS schema")
    void sendsMetricsToRealServer() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe(); Probe client = new Probe()) {
            server.start(port);
            client.connect(port);
            client.service.send(sample("adapter-01"));
            await(() -> server.metricCount() == 1, "one metric record");
            var metrics = server.events.stream().filter(e -> e.metrics() != null)
                    .findFirst().orElseThrow().metrics();
            assertEquals("METRICS", metrics.type());
            assertEquals(1, metrics.version());
            assertEquals("adapter-01", metrics.interfaceId());
            assertEquals(1250.5, metrics.recvBytesPerSec());
            assertEquals(2500.25, metrics.sentBytesPerSec());
            assertTrue(metrics.timestamp() > 0);
            assertFalse(server.hasError());
        }
    }

    @Test @DisplayName("TC-02: Split/coalesced JSON and CRLF remain framed correctly")
    void handlesTcpFragmentationAndCoalescing() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe()) {
            server.start(port);
            try (Socket raw = new Socket("127.0.0.1", port)) {
                byte[] first = VALID_METRICS.getBytes(StandardCharsets.UTF_8);
                raw.getOutputStream().write(first, 0, 37);
                raw.getOutputStream().flush();
                raw.getOutputStream().write(first, 37, first.length - 37);
                raw.getOutputStream().write(("\r\n" + VALID_METRICS + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                raw.getOutputStream().flush();
                await(() -> server.metricCount() == 2, "two framed metrics");
                assertFalse(server.hasError());
            }
        }
    }

    @ParameterizedTest(name = "TC-03 invalid JSON: {index}")
    @ValueSource(strings = {
        "null", "[]", "{broken-json}",
        "{\"type\":\"METRICS\",\"version\":2,\"timestamp\":1,\"interfaceId\":\"x\",\"recvBytesPerSec\":0,\"sentBytesPerSec\":0}",
        "{\"type\":\"METRICS\",\"version\":1,\"timestamp\":1,\"interfaceId\":\"x\",\"recvBytesPerSec\":-1,\"sentBytesPerSec\":0}",
        "{\"type\":\"METRICS\",\"version\":1,\"timestamp\":1,\"interfaceId\":\"x\",\"recvBytesPerSec\":0}",
        "{\"type\":\"METRICS\",\"version\":1,\"timestamp\":1.5,\"interfaceId\":\"x\",\"recvBytesPerSec\":0,\"sentBytesPerSec\":0}",
        "{\"type\":\"METRICS\",\"version\":1,\"timestamp\":1,\"interfaceId\":\"\",\"recvBytesPerSec\":0,\"sentBytesPerSec\":0}",
        "{\"type\":\"METRICS\",\"version\":1,\"timestamp\":1,\"interfaceId\":\"x\",\"recvBytesPerSec\":1e309,\"sentBytesPerSec\":0}",
        "{\"type\":\"OTHER\",\"version\":1}"
    })
    void rejectsInvalidRecordAndReadsNextValidRecord(String invalid) throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe()) {
            server.start(port);
            try (Socket raw = new Socket("127.0.0.1", port)) {
                writeLine(raw, invalid);
                writeLine(raw, VALID_METRICS);
                await(() -> server.hasError() && server.metricCount() == 1,
                        "invalid record rejected and following record accepted");
                assertEquals(1, server.metricCount());
            }
        }
    }

    @Test @DisplayName("TC-04: Oversized line is rejected and its client is disconnected")
    void limitsRecordLength() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe()) {
            server.start(port);
            try (Socket raw = new Socket("127.0.0.1", port)) {
                raw.setSoTimeout(5000);
                writeLine(raw, "a".repeat(8193));
                await(server::hasError, "oversized-record error");
                assertEquals(-1, raw.getInputStream().read());
                assertEquals(0, server.metricCount());
            }
        }
    }

    @Test @DisplayName("TC-05: PING response echoes the request ID")
    void pingEchoesMatchingId() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe()) {
            server.start(port);
            try (Socket raw = new Socket("127.0.0.1", port)) {
                raw.setSoTimeout(5000);
                writeLine(raw, "{\"type\":\"PING\",\"version\":1,\"id\":\"roundtrip-01\"}");
                var reader = new BufferedReader(new InputStreamReader(raw.getInputStream(), StandardCharsets.UTF_8));
                var pong = JsonParser.parseString(reader.readLine()).getAsJsonObject();
                assertEquals("PONG", pong.get("type").getAsString());
                assertEquals(1, pong.get("version").getAsInt());
                assertEquals("roundtrip-01", pong.get("id").getAsString());
            }
        }
    }

    @Test @DisplayName("TC-06: Bulk result measures acknowledged bytes and actual elapsed time")
    void measuresBulkTransferAndRtt() throws Exception {
        int port = unusedPort();
        long bytes = 2_000_000;
        try (Probe server = new Probe(); Probe client = new Probe()) {
            server.start(port);
            client.connect(port);
            assertTrue(client.service.measure(bytes));
            await(() -> client.resultCount() == 1 && server.resultCount() == 1,
                    "both transfer results");
            var result = client.lastResult();
            assertEquals(bytes, result.payloadBytes());
            assertEquals(bytes, server.lastResult().payloadBytes());
            assertEquals(result.transferId(), server.lastResult().transferId());
            assertTrue(result.durationNanos() > 0);
            assertTrue(Double.isFinite(result.megabytesPerSecond()));
            assertTrue(result.megabytesPerSecond() > 0);
            double expected = bytes * 1000.0 / result.durationNanos();
            assertEquals(expected, result.megabytesPerSecond(), expected * 1e-9);
            assertTrue(Double.isFinite(result.rttMillis()));
            assertTrue(result.rttMillis() >= 0);
            assertEquals(-1, server.lastResult().rttMillis());
            await(() -> !client.service.isMeasuring(), "measurement idle");
            client.service.send(sample("after-transfer"));
            await(() -> server.metricCount() == 1, "valid framing after raw bytes");
            assertFalse(server.hasError());
        }
    }

    @Test @DisplayName("TC-07: Four simultaneous clients complete separate measurements")
    void acceptsConcurrentClients() throws Exception {
        int port = unusedPort();
        List<Probe> clients = new ArrayList<>();
        try (Probe server = new Probe()) {
            server.start(port);
            for (int i = 0; i < 4; i++) {
                Probe client = new Probe();
                clients.add(client);
                client.connect(port);
            }
            for (int i = 0; i < clients.size(); i++) {
                assertTrue(clients.get(i).service.measure(262_144L + i));
            }
            await(() -> clients.stream().allMatch(c -> c.resultCount() == 1)
                    && server.resultCount() == 4, "four simultaneous client results");
            assertEquals(4, server.events.stream().filter(e -> e.result() != null)
                    .map(e -> e.result().transferId()).distinct().count());
            assertFalse(server.hasError());
        } finally {
            clients.forEach(Probe::close);
        }
    }

    @Test @DisplayName("TC-08: Occupied port and refused connection report errors")
    void reportsBindAndConnectErrors() throws Exception {
        try (ServerSocket occupied = new ServerSocket(0); Probe server = new Probe()) {
            server.service.startServer(occupied.getLocalPort());
            await(() -> server.statuses.stream().anyMatch(s -> s.startsWith("Lỗi server")),
                    "bind failure status");
        }
        int port = unusedPort();
        try (Probe client = new Probe()) {
            client.service.connect("127.0.0.1", port);
            await(() -> client.statuses.stream().anyMatch(s -> s.startsWith("Lỗi kết nối")),
                    "connection refusal status");
            assertFalse(client.service.isConnected());
            assertFalse(client.service.measure(1024));
        }
    }

    @Test @DisplayName("TC-09: Truncated transfer fails without publishing a completed result")
    void rejectsTruncatedTransfer() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe()) {
            server.start(port);
            try (Socket raw = new Socket("127.0.0.1", port)) {
                writeLine(raw, "{\"type\":\"TRANSFER\",\"version\":1,\"id\":\"short\",\"payloadBytes\":1000}");
                raw.getOutputStream().write(new byte[30]);
                raw.shutdownOutput();
                await(server::hasError, "truncated payload error");
                assertEquals(0, server.resultCount());
            }
        }
    }

    @ParameterizedTest(name = "TC-10 invalid transfer size: {0}")
    @ValueSource(longs = {0, -1, 67_108_865})
    void rejectsInvalidTransferLengths(long bytes) throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe(); Probe client = new Probe()) {
            assertThrows(IllegalArgumentException.class, () -> client.service.measure(bytes));
            server.start(port);
            try (Socket raw = new Socket("127.0.0.1", port)) {
                raw.setSoTimeout(5000);
                writeLine(raw, "{\"type\":\"TRANSFER\",\"version\":1,\"id\":\"bad-size\",\"payloadBytes\":" + bytes + "}");
                await(server::hasError, "invalid transfer size error");
                assertEquals(-1, raw.getInputStream().read());
                assertEquals(0, server.resultCount());
            }
        }
    }

    @Test @DisplayName("TC-18: Escaped TRANSFER type with bad size closes instead of desynchronizing")
    void rejectsInvalidEscapedTransferHeader() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe()) {
            server.start(port);
            try (Socket raw = new Socket("127.0.0.1", port)) {
                raw.setSoTimeout(5000);
                writeLine(raw, "{\"type\":\"" + "\\" + "u0054RANSFER\",\"version\":1,\"id\":\"bad\",\"payloadBytes\":0}");
                await(server::hasError, "escaped TRANSFER invalid size");
                assertEquals(-1, raw.getInputStream().read());
                assertEquals(0, server.resultCount());
            }
        }
    }

    @Test @DisplayName("TC-11: Stop cancels a blocked measurement and reconnect restores sending")
    void cancelsBlockedMeasurementAndReconnects() throws Exception {
        try (ServerSocket silentServer = new ServerSocket(0); Probe client = new Probe()) {
            silentServer.setSoTimeout(5000);
            client.connect(silentServer.getLocalPort());
            try (Socket peer = silentServer.accept()) {
                assertTrue(client.service.measure(1024));
                assertTrue(client.service.isMeasuring());
                assertFalse(client.service.measure(1024));
                assertTimeoutPreemptively(Duration.ofSeconds(2), client.service::stop);
                assertFalse(client.service.isConnected());
                assertFalse(client.service.isMeasuring());
                assertEquals(0, client.resultCount());
            }
            int port = unusedPort();
            try (Probe realServer = new Probe()) {
                realServer.start(port);
                client.connect(port);
                assertTrue(client.service.measure(8192));
                await(() -> client.resultCount() == 1, "measurement after cancellation");
                client.service.send(sample("reconnected"));
                await(() -> realServer.metricCount() == 1, "metrics after reconnect");
            }
        }
    }

    @Test @DisplayName("TC-12: Rapid server stop/restart leaves the current listener usable")
    void restartsServerWithoutStaleCallbacks() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe(); Probe client = new Probe()) {
            for (int i = 0; i < 12; i++) {
                server.service.startServer(port);
                server.service.stop();
            }
            server.start(port);
            client.connect(port);
            client.service.send(sample("current-run"));
            await(() -> server.metricCount() == 1, "current generation metrics");
            assertTrue(server.statuses.get(server.statuses.size() - 1).startsWith("Server đang lắng nghe"));
        }
    }

    @ParameterizedTest(name = "TC-16 mismatch ACK: {0}")
    @ValueSource(booleans = {true, false})
    void rejectsMismatchedAcknowledgement(boolean wrongId) throws Exception {
        try (ServerSocket scripted = new ServerSocket(0); Probe client = new Probe()) {
            scripted.setSoTimeout(5000);
            client.connect(scripted.getLocalPort());
            try (Socket peer = scripted.accept()) {
                peer.setSoTimeout(5000);
                assertTrue(client.service.measure(4096));
                var ping = JsonParser.parseString(readRawLine(peer.getInputStream())).getAsJsonObject();
                String id = ping.get("id").getAsString();
                writeLine(peer, "{\"type\":\"PONG\",\"version\":1,\"id\":\"" + id + "\"}");
                var transfer = JsonParser.parseString(readRawLine(peer.getInputStream())).getAsJsonObject();
                assertEquals("TRANSFER", transfer.get("type").getAsString());
                assertEquals(4096, peer.getInputStream().readNBytes(4096).length);
                writeLine(peer, "{\"type\":\"ACK\",\"version\":1,\"id\":\""
                        + (wrongId ? "unrelated-request" : id)
                        + "\",\"payloadBytes\":" + (wrongId ? 4096 : 4095) + ",\"durationNanos\":1000}");
                await(() -> client.hasError() && !client.service.isConnected(), "mismatched ACK rejected");
                assertEquals(0, client.resultCount());
            }
        }
    }

    @Test @DisplayName("TC-17: Incomplete header times out while an idle peer stays connected")
    void timesOutPartialHeaderButKeepsHealthyIdleConnection() throws Exception {
        int port = unusedPort();
        try (Probe server = new Probe(); Probe idle = new Probe()) {
            server.start(port);
            idle.connect(port);
            try (Socket partial = new Socket("127.0.0.1", port)) {
                partial.getOutputStream().write('{');
                partial.getOutputStream().flush();
                await(server::hasError, Duration.ofSeconds(14), "partial header timeout");
                partial.setSoTimeout(2000);
                assertEquals(-1, partial.getInputStream().read());
                assertTrue(idle.service.isConnected(), "Healthy idle connection must survive header timeout window");
                idle.service.send(sample("still-alive"));
                await(() -> server.metricCount() == 1, "metric after idle interval");
            }
        }
    }

    private static String readRawLine(InputStream input) throws Exception {
        StringBuilder line = new StringBuilder();
        for (int next; (next = input.read()) != -1;) {
            if (next == '\n') return line.toString();
            assertTrue(line.length() < 8192, "Unexpected oversized response");
            line.append((char) next);
        }
        fail("Peer closed before a complete response line");
        return "";
    }
}
