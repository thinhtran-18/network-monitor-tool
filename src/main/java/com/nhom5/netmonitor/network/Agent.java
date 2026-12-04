package com.nhom5.netmonitor.network;

import com.nhom5.netmonitor.monitor.bandwidth.BandwidthMonitor;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Console client using exactly the same protocol and measurements as Socket Test. */
public final class Agent {
    private Agent() { }

    /** Arguments: host port payloadBytes repetitions [newCsvPath]. */
    public static void main(String[] args) throws Exception {
        if (args.length > 5) throw new IllegalArgumentException(
                "Agent [host] [port] [payloadBytes] [repetitions] [newCsvPath]");
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 5000;
        long bytes = args.length > 2 ? Long.parseLong(args[2]) : 8_000_000;
        int repetitions = args.length > 3 ? Integer.parseInt(args[3]) : 10;
        if (bytes < 1 || bytes > SocketService.MAX_TRANSFER_BYTES || repetitions < 1 || repetitions > 86400) {
            throw new IllegalArgumentException("Khối 1..67108864 byte; số lần 1..86400");
        }
        var ready = new CompletableFuture<Void>();
        var results = new LinkedBlockingQueue<SocketService.TransferResult>();
        try (SocketCsvLog csv = args.length > 4 ? new SocketCsvLog(Path.of(args[4])) : null;
             SocketService service = new SocketService(status -> {
                 System.out.println(status);
                 if (status.startsWith("Đã kết nối")) ready.complete(null);
                 else if (status.startsWith("Lỗi")) ready.completeExceptionally(new IllegalStateException(status));
             }, event -> {
                 System.out.println(event.type() + " · " + event.message());
                 append(csv, event);
                 if (event.result() != null) results.offer(event.result());
             })) {
            service.connect(host, port);
            ready.get(10, TimeUnit.SECONDS);
            BandwidthMonitor monitor = new BandwidthMonitor();
            monitor.selectInterfaces(monitor.listInterfaces().stream()
                    .map(BandwidthMonitor.InterfaceInfo::id).collect(Collectors.toSet()));
            monitor.addListener(service::send);
            monitor.start();
            try {
                for (int i = 0; i < repetitions; i++) {
                    long availableUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (!service.measure(bytes)) {
                        if (!service.isConnected() || System.nanoTime() >= availableUntil) {
                            throw new IllegalStateException("Không thể bắt đầu phép đo: mất kết nối hoặc đang bận");
                        }
                        // A short METRICS write may hold the shared stream between measurements.
                        Thread.sleep(20);
                    }
                    SocketService.TransferResult result = results.poll(40, TimeUnit.SECONDS);
                    if (result == null) throw new IllegalStateException("Không nhận được kết quả đo trong 40 giây");
                    System.out.printf(Locale.ROOT, "%d/%d: %d byte, %.3f MB/s, RTT %.3f ms%n",
                            i + 1, repetitions, result.payloadBytes(), result.megabytesPerSecond(), result.rttMillis());
                    if (i + 1 < repetitions) Thread.sleep(1000);
                }
            } finally {
                monitor.stop();
            }
        }
    }

    static void append(SocketCsvLog csv, SocketService.Event event) {
        if (csv == null) return;
        try {
            csv.append(event);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException("Không ghi được nhật ký CSV", failure);
        }
    }
}
