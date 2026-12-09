package com.nhom5.netmonitor.network;

import com.nhom5.netmonitor.monitor.bandwidth.BandwidthMonitor;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Công cụ client dòng lệnh (console) dùng chung giao thức và phép đo với tab Socket Test.
 *
 * <p>Kết nối tới {@link Server}, gửi mẫu băng thông các card mạng theo thời gian thực và lặp lại
 * các phép đo truyền khối dữ liệu (RTT + MB/s), tùy chọn ghi nhật ký ra tệp CSV.
 */
public final class Agent {
    private Agent() { }

    /**
     * Điểm vào dòng lệnh cho client.
     *
     * <p>Tham số tùy chọn theo thứ tự: {@code [host] [port] [payloadBytes] [repetitions] [newCsvPath]}.
     */
    public static void main(String[] args) throws Exception {
        if (args.length > 5) {
            throw new IllegalArgumentException("Agent [host] [port] [payloadBytes] [repetitions] [newCsvPath]");
        }
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 5000;
        long bytes = args.length > 2 ? Long.parseLong(args[2]) : 8_000_000;
        int repetitions = args.length > 3 ? Integer.parseInt(args[3]) : 10;
        if (bytes < 1 || bytes > SocketService.MAX_TRANSFER_BYTES || repetitions < 1 || repetitions > 86400) {
            throw new IllegalArgumentException("Khối 1..67108864 byte; số lần 1..86400");
        }

        var ready = new CompletableFuture<Void>();
        var results = new LinkedBlockingQueue<SocketService.TransferResult>();
        var csvFailure = new AtomicReference<IOException>();
        try (SocketCsvLog csv = args.length > 4 ? new SocketCsvLog(Path.of(args[4])) : null;
             SocketService service = new SocketService(status -> {
                 System.out.println(status);
                 if (status.startsWith("Đã kết nối")) ready.complete(null);
                 else if (status.startsWith("Lỗi")) ready.completeExceptionally(new IllegalStateException(status));
             }, event -> handleEvent(csv, event, results, csvFailure))) {
            service.connect(host, port);
            ready.get(10, TimeUnit.SECONDS);

            BandwidthMonitor monitor = new BandwidthMonitor();
            monitor.selectInterfaces(monitor.listInterfaces().stream()
                    .map(BandwidthMonitor.InterfaceInfo::id).collect(Collectors.toSet()));
            monitor.addListener(service::send);
            monitor.start();
            try {
                for (int i = 0; i < repetitions; i++) {
                    // BandwidthMonitor chạy song song mỗi giây và gọi service.send(METRICS), tạm đặt channel.busy = true.
                    // Khi đó service.measure(bytes) trả về false để tránh ghi đan xen lên cùng TCP stream;
                    // vòng lặp này chờ tối đa 5 giây (ngủ 20ms mỗi lượt) cho đến khi gói METRICS ghi xong và nhả kênh.
                    long availableUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (!service.measure(bytes)) {
                        if (!service.isConnected() || System.nanoTime() >= availableUntil) {
                            throw new IllegalStateException("Không thể bắt đầu phép đo: mất kết nối hoặc đang bận");
                        }
                        Thread.sleep(20);
                    }
                    SocketService.TransferResult result = results.poll(40, TimeUnit.SECONDS);
                    if (result == null) {
                        throw new IllegalStateException("Không nhận được kết quả đo trong 40 giây");
                    }
                    System.out.printf(Locale.ROOT, "%d/%d: %d byte, %.3f MB/s, RTT %.3f ms%n",
                            i + 1, repetitions, result.payloadBytes(), result.megabytesPerSecond(), result.rttMillis());
                    if (i + 1 < repetitions) Thread.sleep(1000);
                }
            } finally {
                monitor.stop();
            }
        }
        if (csvFailure.get() != null) {
            IOException failure = csvFailure.get();
            System.err.println("Không ghi được nhật ký CSV: " + failure.getMessage());
            throw new IOException("Không ghi được nhật ký CSV", failure);
        }
    }

    /**
     * Xử lý sự kiện từ {@link SocketService}: đưa kết quả đo vào hàng đợi {@code results} TRƯỚC rồi mới ghi CSV.
     *
     * <p>Thứ tự này (bản vá N1) đảm bảo luồng chính đang chờ {@code results.poll(40, SECONDS)} luôn nhận
     * được kết quả ngay khi phép đo mạng xong, không bị mất kết quả hay timeout giả nếu thao tác ghi CSV
     * phía sau gặp lỗi đĩa hoặc tệp đã đóng.
     */
    static void handleEvent(SocketCsvLog csv, SocketService.Event event,
                            BlockingQueue<SocketService.TransferResult> results,
                            AtomicReference<IOException> csvFailure) {
        System.out.println(event.type() + " · " + event.message());
        // Phải offer kết quả vào hàng đợi trước khi gọi appendSafe (N1 fix) để lỗi CSV không làm treo luồng đo.
        if (event.result() != null && results != null) {
            results.offer(event.result());
        }
        appendSafe(csv, event, csvFailure);
    }

    /**
     * Ghi sự kiện vào {@link SocketCsvLog} mà không ném ngoại lệ ra khỏi callback của {@link SocketService}.
     *
     * <p>Lỗi I/O đầu tiên được ghi nhận bằng {@code compareAndSet(null, failure)} để không spam cảnh báo
     * liên tục nhưng vẫn báo lỗi cho tiến trình chính sau khi phiên kết thúc.
     */
    static void appendSafe(SocketCsvLog csv, SocketService.Event event,
                           AtomicReference<IOException> csvFailure) {
        if (csv == null) return;
        try {
            csv.append(event);
        } catch (IOException failure) {
            if (csvFailure == null || csvFailure.compareAndSet(null, failure)) {
                System.err.println("Cảnh báo: Không ghi được nhật ký CSV: " + failure.getMessage());
            }
        }
    }
}
