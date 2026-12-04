package com.nhom5.netmonitor.network;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Console server sharing SocketService with the UI; terminate using Ctrl+C. */
public final class Server {
    private Server() { }

    public static void startServer() {
        try {
            main(new String[0]);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            throw new IllegalStateException("Không khởi động được server", failure);
        }
    }

    /** Arguments: port [newCsvPath]. */
    public static void main(String[] args) throws Exception {
        if (args.length > 2) throw new IllegalArgumentException("Server [port] [newCsvPath]");
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 5000;
        var ready = new CompletableFuture<Void>();
        var stopped = new CountDownLatch(1);
        try (SocketCsvLog csv = args.length > 1 ? new SocketCsvLog(Path.of(args[1])) : null;
             SocketService service = new SocketService(status -> {
                 System.out.println(status);
                 if (status.startsWith("Server đang")) ready.complete(null);
                 else if (status.startsWith("Lỗi")) {
                     ready.completeExceptionally(new IllegalStateException(status));
                     stopped.countDown();
                 }
             }, event -> {
                 System.out.println(event.type() + " · " + event.message());
                 Agent.append(csv, event);
             })) {
            Thread shutdown = new Thread(() -> {
                service.close();
                stopped.countDown();
            }, "socket-console-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
            try {
                service.startServer(port);
                ready.get(10, TimeUnit.SECONDS);
                stopped.await();
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdown);
                } catch (IllegalStateException shuttingDown) {
                    // JVM is already executing the hook.
                }
            }
        }
    }
}
