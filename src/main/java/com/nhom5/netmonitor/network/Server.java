package com.nhom5.netmonitor.network;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Công cụ server dòng lệnh (console) dùng chung {@link SocketService} với giao diện người dùng;
 * dừng chương trình bằng {@code Ctrl+C}.
 */
public final class Server {
    private Server() { }

    /** Khởi chạy nhanh server dòng lệnh với cấu hình mặc định (cổng 5000, không ghi CSV). */
    public static void startServer() {
        try {
            main(new String[0]);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            throw new IllegalStateException("Không khởi động được server", failure);
        }
    }

    /**
     * Điểm vào dòng lệnh cho server.
     *
     * <p>Tham số tùy chọn theo thứ tự: {@code [port] [newCsvPath]}.
     */
    public static void main(String[] args) throws Exception {
        if (args.length > 2) throw new IllegalArgumentException("Server [port] [newCsvPath]");
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 5000;
        // ready: đồng bộ chờ server bind cổng thành công (tối đa 10s);
        // stopped: giữ luồng main sống cho đến khi nhận Ctrl+C hoặc lỗi server nghiêm trọng.
        var ready = new CompletableFuture<Void>();
        var stopped = new CountDownLatch(1);
        var csvFailure = new AtomicReference<IOException>();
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
                 // Dùng chung Agent.appendSafe để tách lỗi ghi CSV khỏi callback của SocketService:
                 // lỗi đĩa không làm văng ngoại lệ cắt ngang luồng mạng, mà được lưu vào csvFailure để báo lúc thoát.
                 Agent.appendSafe(csv, event, csvFailure);
             })) {
            // Đăng ký shutdown hook để đóng SocketService và mở khóa main() gọn gàng khi nhấn Ctrl+C.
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
                    // JVM đang thực thi shutdown hook nên không cần gỡ nữa.
                }
            }
        }
        if (csvFailure.get() != null) {
            IOException failure = csvFailure.get();
            System.err.println("Không ghi được nhật ký CSV: " + failure.getMessage());
            throw new IOException("Không ghi được nhật ký CSV", failure);
        }
    }
}
