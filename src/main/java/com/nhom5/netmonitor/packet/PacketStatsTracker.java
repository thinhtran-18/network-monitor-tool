package com.nhom5.netmonitor.packet;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bộ thống kê lưu lượng gói tin trong bộ nhớ (thread-safe):
 * <ul>
 *   <li>Thống kê tổng số gói tin và tổng dung lượng byte theo từng giao thức (TCP, UDP, HTTP, DNS, HTTPS, ICMP, OTHER).</li>
 *   <li>Thống kê top IP đích kèm số gói, tổng byte và quốc gia từ GeoLite2.</li>
 *   <li>Giữ bộ đệm vòng tối đa {@code maxPackets} gói tin gần nhất để xem chi tiết từng gói trên giao diện.</li>
 * </ul>
 */
public final class PacketStatsTracker {
    /** Thống kê theo từng giao thức. */
    public record ProtocolStat(String protocol, long packets, long bytes) { }

    /** Thống kê theo từng địa chỉ IP đích. */
    public record DestIpStat(String destIp, String country, long packets, long bytes) { }

    private static final class Counter {
        long packets;
        long bytes;
        String extra;

        Counter(String extra) {
            this.extra = extra;
        }
    }

    private final int maxPackets;
    private final Deque<CapturedPacket> recentPackets;
    private final Map<String, Counter> byProtocol = new HashMap<>();
    private final Map<String, Counter> byDestIp = new HashMap<>();
    private long totalPackets;
    private long totalBytes;

    public PacketStatsTracker() {
        this(2000);
    }

    public PacketStatsTracker(int maxPackets) {
        if (maxPackets < 50) throw new IllegalArgumentException("maxPackets phải >= 50");
        this.maxPackets = maxPackets;
        this.recentPackets = new ArrayDeque<>(maxPackets);
    }

    /** Ghi nhận một gói tin mới vào thống kê và danh sách gói gần nhất. */
    public synchronized void record(CapturedPacket packet) {
        if (packet == null) return;
        totalPackets++;
        totalBytes += packet.lengthBytes();

        Counter protoCounter = byProtocol.computeIfAbsent(packet.protocol(), k -> new Counter(k));
        protoCounter.packets++;
        protoCounter.bytes += packet.lengthBytes();

        String dst = packet.destIp();
        if (dst != null && !dst.isBlank()) {
            Counter ipCounter = byDestIp.computeIfAbsent(dst, k -> new Counter(packet.destCountry()));
            ipCounter.packets++;
            ipCounter.bytes += packet.lengthBytes();
            if (packet.destCountry() != null && !packet.destCountry().isBlank()) {
                ipCounter.extra = packet.destCountry();
            }
        }

        if (recentPackets.size() >= maxPackets) {
            recentPackets.removeFirst();
        }
        recentPackets.addLast(packet);
    }

    public synchronized long totalPackets() {
        return totalPackets;
    }

    public synchronized long totalBytes() {
        return totalBytes;
    }

    /** Trả về danh sách gói tin gần nhất (mới nhất ở cuối). */
    public synchronized List<CapturedPacket> recentPackets() {
        return new ArrayList<>(recentPackets);
    }

    /** Thống kê lưu lượng theo giao thức, sắp xếp giảm dần theo tổng byte. */
    public synchronized List<ProtocolStat> protocolStats() {
        List<ProtocolStat> list = new ArrayList<>(byProtocol.size());
        for (Map.Entry<String, Counter> entry : byProtocol.entrySet()) {
            list.add(new ProtocolStat(entry.getKey(), entry.getValue().packets, entry.getValue().bytes));
        }
        list.sort(Comparator.comparingLong(ProtocolStat::bytes).reversed()
                .thenComparing(ProtocolStat::protocol));
        return list;
    }

    /** Thống kê lưu lượng theo IP đích (giới hạn top N), sắp xếp giảm dần theo tổng byte. */
    public synchronized List<DestIpStat> topDestIps(int limit) {
        List<DestIpStat> list = new ArrayList<>(byDestIp.size());
        for (Map.Entry<String, Counter> entry : byDestIp.entrySet()) {
            list.add(new DestIpStat(entry.getKey(), entry.getValue().extra,
                    entry.getValue().packets, entry.getValue().bytes));
        }
        list.sort(Comparator.comparingLong(DestIpStat::bytes).reversed()
                .thenComparing(DestIpStat::destIp));
        return list.size() > limit ? list.subList(0, limit) : list;
    }

    public synchronized void clear() {
        recentPackets.clear();
        byProtocol.clear();
        byDestIp.clear();
        totalPackets = 0;
        totalBytes = 0;
    }
}
