package com.nhom5.netmonitor.monitor.bandwidth;

import java.net.NetworkInterface;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import oshi.SystemInfo;
import oshi.hardware.NetworkIF;

/**
 * Chương trình demo chạy trên console (giai đoạn tuần 1/2, chạy độc lập không cần UI):
 * liệt kê danh sách card mạng hiện có, sau đó in tốc độ và tổng byte gửi/nhận mỗi giây.
 *
 * <p>Cách chạy: {@code BandwidthConsoleDemo [seconds] [tên-card ...]}. Nếu không truyền
 * tên card, chương trình sẽ theo dõi toàn bộ card và chỉ in ra các card đang có lưu lượng.
 */
public final class BandwidthConsoleDemo {
    private BandwidthConsoleDemo() {
    }

    /**
     * Điểm chạy demo console.
     *
     * @param args {@code args[0]} là số giây chạy thử (mặc định 10),
     *             các tham số sau (nếu có) là danh sách mã card cần theo dõi
     */
    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 10;

        // 1. Liệt kê card mạng từ thư viện OSHI
        System.out.println("== OSHI NetworkIF ==");
        for (NetworkIF nif : new SystemInfo().getHardware().getNetworkIFs()) {
            System.out.printf("%s | %s | speed=%d bit/s | recv=%d | sent=%d%n",
                    nif.getName(), nif.getDisplayName(), nif.getSpeed(), nif.getBytesRecv(), nif.getBytesSent());
        }

        // 2. Đối chiếu với danh sách NetworkInterface chuẩn của Java
        System.out.println("== java.net.NetworkInterface (đối chiếu) ==");
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            System.out.printf("%s | %s | up=%b | loopback=%b%n",
                    ni.getName(), ni.getDisplayName(), ni.isUp(), ni.isLoopback());
        }

        // 3. Khởi tạo BandwidthMonitor với chu kỳ 1 giây và chọn danh sách card cần theo dõi
        BandwidthMonitor monitor = new BandwidthMonitor(1000);
        Set<String> ids = new HashSet<>();
        if (args.length > 1) {
            ids.addAll(List.of(args).subList(1, args.length));
        } else {
            monitor.listInterfaces().forEach(i -> ids.add(i.id()));
        }
        monitor.selectInterfaces(ids);

        // 4. Đăng ký listener: chỉ in các card có lưu lượng > 0 để log gọn hơn
        monitor.addListener(s -> {
            if (s.recvBytesPerSec() > 0 || s.sentBytesPerSec() > 0) {
                System.out.printf("%s | recv=%d B (%.0f B/s) | sent=%d B (%.0f B/s) | usage=%s%n",
                        s.displayName(), s.totalBytesRecv(), s.recvBytesPerSec(),
                        s.totalBytesSent(), s.sentBytesPerSec(),
                        s.usagePercent().isPresent() ? String.format("%.2f%%", s.usagePercent().getAsDouble()) : "n/a");
            }
        });

        // 5. Chạy lấy mẫu trong khoảng thời gian đã chọn rồi dừng monitor
        System.out.println("== Lấy mẫu " + seconds + " giây ==");
        monitor.start();
        Thread.sleep(seconds * 1000L);
        monitor.stop();
        System.out.println("Đã dừng.");
    }
}

