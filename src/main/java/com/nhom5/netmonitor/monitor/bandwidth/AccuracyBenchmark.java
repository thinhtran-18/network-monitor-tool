package com.nhom5.netmonitor.monitor.bandwidth;

import com.nhom5.netmonitor.core.BandwidthSample;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Công cụ kiểm thử đối chiếu độ chính xác phép đo băng thông với Task Manager / Resource Monitor.
 *
 * <p>Chạy {@link BandwidthMonitor} liên tục trong khoảng thời gian cho trước, ghi kết quả
 * ra file CSV và in ra console để người dùng so sánh trực tiếp với Task Manager.
 *
 * <p>Dữ liệu xuất ra gồm: thời gian, mã card, tốc độ nhận/gửi (B/s), % sử dụng,
 * tổng byte nhận/gửi và phần thống kê tổng hợp cuối phiên.
 *
 * <p>Sản phẩm tuần 4 — Nguyễn Quang Huy.
 *
 * <p>Cách dùng: {@code AccuracyBenchmark [seconds] [card-name] [output-csv]}
 */
public final class AccuracyBenchmark {
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private AccuracyBenchmark() {
    }

    /**
     * Điểm chạy công cụ benchmark đối chiếu.
     *
     * @param args {@code [0]} số giây đo (mặc định 30), {@code [1]} từ khóa tên card,
     *             {@code [2]} đường dẫn file CSV xuất ra (mặc định {@code accuracy_benchmark.csv})
     */
    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 30;
        String cardFilter = args.length > 1 ? args[1] : null;
        String csvFile = args.length > 2 ? args[2] : "accuracy_benchmark.csv";

        BandwidthMonitor monitor = new BandwidthMonitor(1000);
        BandwidthHistory history = new BandwidthHistory(seconds + 10);

        // Chọn card phù hợp: ưu tiên card vật lý đang hoạt động thay vì card ảo/filter
        BandwidthMonitor.InterfaceInfo chosen = selectCard(monitor.listInterfaces(), cardFilter);
        if (chosen == null) {
            System.err.println("Khong tim thay card mang.");
            System.exit(1);
        }

        System.out.println("== Doi chieu do chinh xac ==");
        System.out.println("Card: " + chosen.displayName() + " [" + chosen.id() + "]");
        System.out.println("Toc do danh dinh: " + formatSpeed(chosen.speedBitsPerSec()));
        System.out.println("Thoi gian: " + seconds + " giay");
        System.out.println("Mo Task Manager > Performance > Ethernet/WiFi de so sanh.");
        System.out.println("File CSV: " + csvFile);
        System.out.println("------------------------------------------------------------");
        System.out.printf("%-12s %12s %12s %8s%n", "Thoi gian", "Recv (B/s)", "Sent (B/s)", "Usage%");
        System.out.println("------------------------------------------------------------");

        // Ghi nhận mỗi mẫu vào BandwidthHistory đồng thời in ngay ra console theo từng giây
        monitor.addListener(sample -> {
            history.add(sample);
            String time = formatTime(sample.timestampMillis());
            String usage = sample.usagePercent().isPresent()
                    ? String.format(Locale.ROOT, "%7.2f%%", sample.usagePercent().getAsDouble())
                    : "    n/a";
            System.out.printf("%-12s %,12.0f %,12.0f %s%n", time,
                    sample.recvBytesPerSec(), sample.sentBytesPerSec(), usage);
        });

        monitor.selectInterfaces(Set.of(chosen.id()));
        monitor.start();
        Thread.sleep(seconds * 1000L);
        monitor.stop();

        // Xuất toàn bộ mẫu và thống kê ra file CSV
        List<BandwidthSample> allSamples = history.snapshot();
        BandwidthHistory.Stats stats = history.sessionStats();
        writeCsv(Path.of(csvFile), allSamples, stats, chosen);

        // In bảng thống kê tổng hợp cuối phiên ra console
        System.out.println("------------------------------------------------------------");
        System.out.println("== Thong ke phien ==");
        System.out.printf("So mau:          %d%n", stats.sampleCount());
        System.out.printf("Thoi gian:       %.1f giay%n", stats.durationMillis() / 1000.0);
        System.out.printf("Tong nhan:       %s%n", formatBytes(stats.totalBytesRecv()));
        System.out.printf("Tong gui:        %s%n", formatBytes(stats.totalBytesSent()));
        System.out.printf("TB nhan:         %s/s%n", formatBytes((long) stats.avgRecvBytesPerSec()));
        System.out.printf("TB gui:          %s/s%n", formatBytes((long) stats.avgSentBytesPerSec()));
        System.out.printf("Cao nhat nhan:   %s/s%n", formatBytes((long) stats.maxRecvBytesPerSec()));
        System.out.printf("Cao nhat gui:    %s/s%n", formatBytes((long) stats.maxSentBytesPerSec()));
        System.out.printf("Thap nhat nhan:  %s/s%n", formatBytes((long) stats.minRecvBytesPerSec()));
        System.out.printf("Thap nhat gui:   %s/s%n", formatBytes((long) stats.minSentBytesPerSec()));
        System.out.println("------------------------------------------------------------");
        System.out.println("Hay ghi so lieu Task Manager vao bang doi chieu trong docs/GHI_CHU_OSHI_TUAN_1.md");
    }

    /**
     * Chọn card mạng tốt nhất từ danh sách theo thứ tự ưu tiên:
     * khớp bộ lọc tên và là card vật lý đang bật -> khớp bộ lọc tên -> card vật lý có tốc độ > 0 -> card đầu tiên.
     */
    private static BandwidthMonitor.InterfaceInfo selectCard(
            List<BandwidthMonitor.InterfaceInfo> cards, String cardFilter) {
        BandwidthMonitor.InterfaceInfo chosen = null;
        BandwidthMonitor.InterfaceInfo fallbackMatch = null;
        for (var card : cards) {
            boolean isPhysical = isPhysicalActiveAdapter(card);
            if (cardFilter != null) {
                if (!card.displayName().contains(cardFilter)) {
                    continue;
                }
                // Ưu tiên 1: khớp từ khóa tên card VÀ là card vật lý đang bật -> trả về ngay
                if (isPhysical) {
                    return card;
                }
                // Ưu tiên 2: khớp từ khóa nhưng là card ảo/filter -> giữ làm phương án dự phòng
                if (fallbackMatch == null) {
                    fallbackMatch = card;
                }
            } else if (chosen == null && card.speedBitsPerSec() > 0 && isPhysical) {
                // Ưu tiên 3 (khi không truyền filter): chọn card vật lý đầu tiên đang bật và có tốc độ danh định > 0
                chosen = card;
            }
        }
        if (chosen != null) return chosen;
        if (fallbackMatch != null) return fallbackMatch;
        // Ưu tiên 4 (phương án cuối): trả về card đầu tiên nếu không có card nào thỏa các tiêu chí trên
        return cards.isEmpty() ? null : cards.get(0);
    }

    /**
     * Ghi danh sách mẫu đo và phần tóm tắt thống kê phiên ra file CSV mã hóa UTF-8.
     */
    private static void writeCsv(Path path, List<BandwidthSample> samples,
                                 BandwidthHistory.Stats stats, BandwidthMonitor.InterfaceInfo card)
            throws IOException {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            // Dòng chú thích mở đầu (tiền tố '#') ghi thông tin card và tốc độ danh định để dễ đối chiếu
            w.println("# AccuracyBenchmark — Card: " + card.displayName()
                    + " | Speed: " + formatSpeed(card.speedBitsPerSec()));
            // Dòng tiêu đề 8 cột chuẩn CSV
            w.println("timestamp_ms,time,interface,recv_bytes_per_sec,sent_bytes_per_sec,"
                    + "total_recv,total_sent,usage_percent");
            for (BandwidthSample s : samples) {
                // Bắt buộc dùng Locale.ROOT để số thập phân luôn dùng dấu chấm ('.'), tránh lỗi tách cột CSV
                // trên máy cài Locale Việt Nam/Châu Âu (vốn dùng dấu phẩy ',')
                w.printf(Locale.ROOT, "%d,%s,%s,%.2f,%.2f,%d,%d,%s%n",
                        s.timestampMillis(), formatTime(s.timestampMillis()), s.interfaceId(),
                        s.recvBytesPerSec(), s.sentBytesPerSec(),
                        s.totalBytesRecv(), s.totalBytesSent(),
                        // Để trống cột usage_percent nếu tốc độ danh định = 0 (không tính được %)
                        s.usagePercent().isPresent()
                                ? String.format(Locale.ROOT, "%.4f", s.usagePercent().getAsDouble())
                                : "");
            }
            // Phần chân file (tiền tố '#') tóm tắt thống kê toàn phiên để đối chiếu trực tiếp với Task Manager
            w.println();
            w.println("# Session stats");
            w.printf("# Samples: %d, Duration: %.1f s%n", stats.sampleCount(), stats.durationMillis() / 1000.0);
            w.printf("# Total recv: %d bytes, Total sent: %d bytes%n", stats.totalBytesRecv(), stats.totalBytesSent());
            w.printf(Locale.ROOT, "# Avg recv: %.2f B/s, Avg sent: %.2f B/s%n",
                    stats.avgRecvBytesPerSec(), stats.avgSentBytesPerSec());
            w.printf(Locale.ROOT, "# Max recv: %.2f B/s, Max sent: %.2f B/s%n",
                    stats.maxRecvBytesPerSec(), stats.maxSentBytesPerSec());
        }
    }

    /**
     * Kiểm tra một card có phải card mạng vật lý đang bật hay không
     * (loại trừ card ảo, filter, miniport, QoS và loopback).
     */
    private static boolean isPhysicalActiveAdapter(BandwidthMonitor.InterfaceInfo card) {
        String lower = card.displayName().toLowerCase(Locale.ROOT);
        // Trên Windows, OSHI trả về nhiều lớp lọc/adapter ảo (WFP Filter, QoS Packet Scheduler,
        // WAN Miniport, Virtual Adapter...) không tương ứng với card vật lý trong Task Manager -> loại bỏ theo tên
        if (lower.contains("virtual") || lower.contains("filter")
                || lower.contains("miniport") || lower.contains("qos") || lower.contains("scheduler")) {
            return false;
        }
        try {
            // Đối chiếu lại qua java.net.NetworkInterface để chắc chắn card đang hoạt động (isUp)
            // và không phải giao diện nội bộ loopback (127.0.0.1 / ::1)
            NetworkInterface ni = NetworkInterface.getByName(card.id());
            return ni != null && ni.isUp() && !ni.isLoopback();
        } catch (SocketException e) {
            return false;
        }
    }

    /** Định dạng mốc thời gian epoch millis sang chuỗi {@code HH:mm:ss.SSS} theo múi giờ hệ thống. */
    private static String formatTime(long timestampMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(timestampMillis), ZoneId.systemDefault())
                .format(FMT);
    }

    /** Định dạng dung lượng byte sang đơn vị dễ đọc (B, KB, MB, GB). */
    private static String formatBytes(long bytes) {
        if (bytes >= 1_000_000_000) return String.format(Locale.ROOT, "%.2f GB", bytes / 1e9);
        if (bytes >= 1_000_000) return String.format(Locale.ROOT, "%.2f MB", bytes / 1e6);
        if (bytes >= 1_000) return String.format(Locale.ROOT, "%.2f KB", bytes / 1e3);
        return bytes + " B";
    }

    /** Định dạng tốc độ bit/giây sang đơn vị dễ đọc (bps, Mbps, Gbps). */
    private static String formatSpeed(long bitsPerSec) {
        if (bitsPerSec >= 1_000_000_000) return String.format(Locale.ROOT, "%.0f Gbps", bitsPerSec / 1e9);
        if (bitsPerSec >= 1_000_000) return String.format(Locale.ROOT, "%.0f Mbps", bitsPerSec / 1e6);
        return bitsPerSec + " bps";
    }
}

