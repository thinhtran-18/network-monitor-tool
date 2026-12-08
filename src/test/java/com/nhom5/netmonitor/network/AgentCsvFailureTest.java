package com.nhom5.netmonitor.network;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static com.nhom5.netmonitor.network.SocketTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(25)
class AgentCsvFailureTest {
    private static final String LISTENING_PREFIX = "Server đang lắng nghe cổng ";

    @TempDir Path directory;

    @Test @DisplayName("Agent delivers measurement result even when CSV append fails")
    void deliversMeasurementResultWhenCsvAppendFails() throws Exception {
        SocketCsvLog closedCsv = new SocketCsvLog(directory.resolve("closed-agent.csv"));
        closedCsv.close();

        var results = new LinkedBlockingQueue<SocketService.TransferResult>();
        var csvFailure = new AtomicReference<IOException>();
        var connected = new CompletableFuture<Void>();
        long bytes = 262_144L;

        try (Probe server = new Probe();
             SocketService client = new SocketService(status -> {
                 if (status.startsWith("Đã kết nối")) connected.complete(null);
                 else if (status.startsWith("Lỗi")) connected.completeExceptionally(new IllegalStateException(status));
             }, event -> Agent.handleEvent(closedCsv, event, results, csvFailure))) {
            server.start(0);
            int port = boundPort(server);
            client.connect("127.0.0.1", port);
            connected.get(5, TimeUnit.SECONDS);

            assertTrue(client.measure(bytes));
            SocketService.TransferResult result = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(result, "TransferResult must be offered without timing out when CSV fails");
            assertEquals(bytes, result.payloadBytes());
            assertTrue(result.megabytesPerSecond() > 0);
            assertTrue(result.rttMillis() >= 0);
            assertNotNull(csvFailure.get(), "CSV append failure must still be captured");
        }
    }

    @Test @DisplayName("Server callback does not throw out of SocketService when CSV append fails")
    void serverCallbackRecordsCsvFailureWithoutThrowing() throws Exception {
        SocketCsvLog closedCsv = new SocketCsvLog(directory.resolve("closed-server.csv"));
        closedCsv.close();

        var serverReady = new CompletableFuture<Integer>();
        var serverCsvFailure = new AtomicReference<IOException>();
        var serverResults = new LinkedBlockingQueue<SocketService.TransferResult>();
        long bytes = 65_536L;

        try (SocketService server = new SocketService(status -> {
                 if (status.startsWith(LISTENING_PREFIX)) {
                     serverReady.complete(Integer.parseInt(status.substring(LISTENING_PREFIX.length())));
                 } else if (status.startsWith("Lỗi")) {
                     serverReady.completeExceptionally(new IllegalStateException(status));
                 }
             }, event -> {
                 if (event.result() != null) serverResults.offer(event.result());
                 Agent.appendSafe(closedCsv, event, serverCsvFailure);
             });
             Probe client = new Probe()) {
            server.startServer(0);
            int port = serverReady.get(5, TimeUnit.SECONDS);
            client.connect(port);

            assertTrue(client.service.measure(bytes));
            await(() -> client.resultCount() == 1, "client transfer result");
            SocketService.TransferResult serverResult = serverResults.poll(5, TimeUnit.SECONDS);
            assertNotNull(serverResult);
            assertEquals(bytes, serverResult.payloadBytes());
            assertNotNull(serverCsvFailure.get());
        }
    }

    private static int boundPort(Probe server) {
        String status = server.statuses.stream()
                .filter(s -> s.startsWith(LISTENING_PREFIX))
                .findFirst()
                .orElseThrow();
        return Integer.parseInt(status.substring(LISTENING_PREFIX.length()));
    }
}
