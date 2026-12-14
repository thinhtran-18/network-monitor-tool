package com.nhom5.netmonitor.packet;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bộ thống kê lưu lượng gói tin trong bộ nhớ (đảm bảo thread-safe bằng {@code synchronized}).
 * <p>
 * Vai trò trong luồng bắt & phân tích: nhận từng {@link CapturedPacket} từ
 * {@link PacketCaptureService}, tổng hợp số gói và dung lượng byte theo giao thức,
 * xếp hạng Top IP đích kèm quốc gia GeoIP, và duy trì cửa sổ trượt các gói tin gần nhất
 * để hiển thị trên giao diện kiểm tra gói tin.
 */
public final class PacketStatsTracker {
    /** Bản ghi thống kê tổng hợp theo từng giao thức (ví dụ: HTTP, HTTPS, DNS, TCP, UDP). */
    public record ProtocolStat(String protocol, long packets, long bytes) { }

    /** Bản ghi thống kê tổng hợp theo từng địa chỉ IP đích kèm nhãn quốc gia GeoIP. */
    public record DestIpStat(String destIp, String country, long packets, long bytes) { }

    /** Bộ đếm nội bộ lưu số gói, tổng byte và thông tin phụ (nhãn quốc gia đối với IP đích). */
    private static final class Counter {
        long packets;
        long bytes;
        String extra;

        Counter(String extra) {
            this.extra = extra;
        }

        /** Cộng dồn 1 gói tin vào bộ đếm và cập nhật nhãn phụ nếu có giá trị mới hợp lệ. */
        void add(int lengthBytes, String nextExtra) {
            packets++;
            bytes += lengthBytes;
            if (nextExtra != null && !nextExtra.isBlank()) {
                extra = nextExtra;
            }
        }
    }

    private final int maxPackets;
    private final Deque<CapturedPacket> recentPackets;
    private final Map<String, Counter> byProtocol = new HashMap<>();
    private final Map<String, Counter> byDestIp = new HashMap<>();
    private long totalPackets;
    private long totalBytes;

    /** Khởi tạo bộ thống kê với kích thước bộ đệm mặc định là 2000 gói gần nhất. */
    public PacketStatsTracker() {
        this(2000);
    }

    /**
     * Khởi tạo bộ thống kê với sức chứa tối đa cho danh sách gói tin gần nhất.
     *
     * @param maxPackets số gói tối đa giữ lại trong bộ đệm vòng (phải {@code >= 50})
     */
    public PacketStatsTracker(int maxPackets) {
        if (maxPackets < 50) throw new IllegalArgumentException("maxPackets phải >= 50");
        this.maxPackets = maxPackets;
        this.recentPackets = new ArrayDeque<>(maxPackets);
    }

    /**
     * Ghi nhận một gói tin đã giải mã vào tổng lưu lượng, bảng giao thức, bảng IP đích
     * và bộ đệm vòng các gói gần nhất.
     *
     * @param packet gói tin vừa phân tích (bỏ qua nếu {@code null})
     */
    public synchronized void record(CapturedPacket packet) {
        if (packet == null) return;
        int len = packet.lengthBytes();
        totalPackets++;
        totalBytes += len;

        // Gom thống kê theo giao thức mức cao nhất của gói tin.
        byProtocol.computeIfAbsent(packet.protocol(), Counter::new).add(len, null);

        // Gom thống kê theo địa chỉ IP đích và lưu lại nhãn quốc gia mới nhất (nếu có).
        String dst = packet.destIp();
        if (dst != null && !dst.isBlank()) {
            byDestIp.computeIfAbsent(dst, k -> new Counter(packet.destCountry()))
                    .add(len, packet.destCountry());
        }

        // Duy trì bộ đệm vòng (FIFO): loại gói cũ nhất khi đạt ngưỡng maxPackets.
        if (recentPackets.size() >= maxPackets) {
            recentPackets.removeFirst();
        }
        recentPackets.addLast(packet);
    }

    /** Tổng số gói tin đã ghi nhận từ đầu phiên (hoặc sau lần {@link #clear()} gần nhất). */
    public synchronized long totalPackets() {
        return totalPackets;
    }

    /** Tổng dung lượng (byte) của tất cả gói tin đã ghi nhận. */
    public synchronized long totalBytes() {
        return totalBytes;
    }

    /** Trả về bản sao danh sách các gói tin gần nhất (gói mới nhất nằm ở cuối danh sách). */
    public synchronized List<CapturedPacket> recentPackets() {
        return new ArrayList<>(recentPackets);
    }

    /**
     * Tổng hợp thống kê lưu lượng theo từng giao thức, sắp xếp giảm dần theo tổng byte
     * (nếu bằng nhau thì sắp xếp theo tên giao thức).
     */
    public synchronized List<ProtocolStat> protocolStats() {
        List<ProtocolStat> list = new ArrayList<>(byProtocol.size());
        for (Map.Entry<String, Counter> entry : byProtocol.entrySet()) {
            Counter c = entry.getValue();
            list.add(new ProtocolStat(entry.getKey(), c.packets, c.bytes));
        }
        list.sort(Comparator.comparingLong(ProtocolStat::bytes).reversed()
                .thenComparing(ProtocolStat::protocol));
        return list;
    }

    /**
     * Tổng hợp top {@code limit} địa chỉ IP đích tiêu thụ nhiều lưu lượng nhất,
     * sắp xếp giảm dần theo tổng byte (nếu bằng nhau thì theo chuỗi IP).
     *
     * @param limit số lượng IP tối đa cần lấy
     * @return danh sách thống kê IP đích kèm quốc gia GeoIP
     */
    public synchronized List<DestIpStat> topDestIps(int limit) {
        if (limit <= 0) return List.of();
        List<DestIpStat> list = new ArrayList<>(byDestIp.size());
        for (Map.Entry<String, Counter> entry : byDestIp.entrySet()) {
            Counter c = entry.getValue();
            list.add(new DestIpStat(entry.getKey(), c.extra, c.packets, c.bytes));
        }
        list.sort(Comparator.comparingLong(DestIpStat::bytes).reversed()
                .thenComparing(DestIpStat::destIp));
        return list.size() > limit ? list.subList(0, limit) : list;
    }

    /** Đặt lại toàn bộ bộ đếm và xóa danh sách gói tin gần nhất. */
    public synchronized void clear() {
        recentPackets.clear();
        byProtocol.clear();
        byDestIp.clear();
        totalPackets = 0;
        totalBytes = 0;
    }
}
