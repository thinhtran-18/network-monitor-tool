package com.nhom5.netmonitor.packet;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.pcap4j.core.BpfProgram;
import org.pcap4j.core.PcapHandle;
import org.pcap4j.core.PcapNetworkInterface;
import org.pcap4j.core.Pcaps;
import org.pcap4j.packet.Packet;

/**
 * Dịch vụ bắt gói tin và phân tích giao thức hỗ trợ 3 chế độ vận hành rõ ràng:
 * <ol>
 *   <li><b>Live Pcap4J (Npcap):</b> bắt gói tin trực tiếp từ card mạng qua Pcap4J + bộ lọc BPF.</li>
 *   <li><b>Đọc tệp .pcap ngoại tuyến:</b> đọc trực tiếp tệp capture chuẩn libpcap/Wireshark bằng Java thuần
 *       (chạy được trên mọi máy kể cả khi chưa cài Npcap).</li>
 *   <li><b>Chế độ mô phỏng kiểm thử:</b> sinh các gói tin Ethernet/IPv4/TCP/UDP/HTTP/DNS thật theo chuẩn khung nhị phân
 *       để kiểm tra bộ phân tích, bảng thống kê và tra cứu quốc gia khi máy thử chưa cài Npcap.</li>
 * </ol>
 */
public final class PacketCaptureService implements AutoCloseable {
    /** Thông tin giao diện mạng hỗ trợ bắt gói tin. */
    public record CaptureInterface(String name, String description) {
        @Override
        public String toString() {
            return (description == null || description.isBlank()) ? name : description + " [" + name + "]";
        }
    }

    private final GeoIpLookup geoIp;
    private final PacketStatsTracker stats;
    private final AtomicLong seq = new AtomicLong(1);
    private final List<Consumer<CapturedPacket>> packetListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> statusListeners = new CopyOnWriteArrayList<>();

    private volatile Thread worker;
    private volatile PcapHandle activeHandle;
    private volatile boolean capturing;
    private volatile String modeLabel = "Chưa bắt gói tin";

    public PacketCaptureService() {
        this(new GeoIpLookup(), new PacketStatsTracker(2000));
    }

    public PacketCaptureService(GeoIpLookup geoIp, PacketStatsTracker stats) {
        this.geoIp = geoIp;
        this.stats = stats;
    }

    public GeoIpLookup geoIp() {
        return geoIp;
    }

    public PacketStatsTracker stats() {
        return stats;
    }

    public boolean isCapturing() {
        return capturing;
    }

    public String modeLabel() {
        return modeLabel;
    }

    public void addPacketListener(Consumer<CapturedPacket> listener) {
        if (listener != null) packetListeners.add(listener);
    }

    public void addStatusListener(Consumer<String> listener) {
        if (listener != null) statusListeners.add(listener);
    }

    /** Kiểm tra hệ thống đã cài đặt Npcap/WinPcap/libpcap để chạy Pcap4J live hay chưa. */
    public static boolean isNpcapAvailable() {
        try {
            List<PcapNetworkInterface> devs = Pcaps.findAllDevs();
            return devs != null && !devs.isEmpty();
        } catch (Throwable unavailable) {
            return false;
        }
    }

    /** Liệt kê danh sách giao diện mạng khả dụng của Pcap4J (rỗng nếu chưa cài Npcap). */
    public static List<CaptureInterface> listPcapInterfaces() {
        try {
            List<PcapNetworkInterface> devs = Pcaps.findAllDevs();
            if (devs == null) return List.of();
            List<CaptureInterface> result = new ArrayList<>();
            for (PcapNetworkInterface dev : devs) {
                result.add(new CaptureInterface(dev.getName(), dev.getDescription()));
            }
            return result;
        } catch (Throwable unavailable) {
            return List.of();
        }
    }

    /** Khởi chạy bắt gói tin thực tế bằng Pcap4J (yêu cầu Npcap trên Windows). */
    public synchronized void startLiveCapture(String interfaceName, String bpfFilter) {
        stop();
        capturing = true;
        modeLabel = "Live Pcap4J (Npcap)";
        notifyStatus("Đang mở card " + interfaceName + " bằng Pcap4J...");
        Thread t = new Thread(() -> runPcap4jLoop(interfaceName, bpfFilter), "pcap4j-capture");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    private void runPcap4jLoop(String interfaceName, String bpfFilter) {
        PcapHandle handle = null;
        try {
            PcapNetworkInterface nif = Pcaps.getDevByName(interfaceName);
            if (nif == null) {
                throw new IOException("Không tìm thấy giao diện Pcap4J: " + interfaceName);
            }
            handle = nif.openLive(65536, PcapNetworkInterface.PromiscuousMode.PROMISCUOUS, 500);
            activeHandle = handle;
            if (bpfFilter != null && !bpfFilter.isBlank()) {
                handle.setFilter(bpfFilter.trim(), BpfProgram.BpfCompileMode.OPTIMIZE);
            }
            notifyStatus("Đang bắt gói tin trực tiếp (Pcap4J · " + nif.getDescription() + ")");
            while (capturing && !Thread.currentThread().isInterrupted()) {
                try {
                    Packet packet = handle.getNextPacketEx();
                    if (packet != null) {
                        long ts = handle.getTimestamp() != null
                                ? handle.getTimestamp().getTime()
                                : System.currentTimeMillis();
                        CapturedPacket parsed = ProtocolAnalyzer.analyzePcap4j(
                                seq.getAndIncrement(), ts, packet, geoIp);
                        emit(parsed);
                    }
                } catch (java.util.concurrent.TimeoutException ignored) {
                    // Không có gói tin mới trong 500ms -> tiếp tục vòng lặp kiểm tra cờ dừng.
                } catch (EOFException eof) {
                    break;
                }
            }
        } catch (Throwable error) {
            notifyStatus("Lỗi Pcap4J: " + error.getMessage() + " (Hãy kiểm tra đã cài Npcap chưa)");
        } finally {
            activeHandle = null;
            capturing = false;
            if (handle != null && handle.isOpen()) {
                try {
                    handle.close();
                } catch (Exception ignored) {
                }
            }
            if (modeLabel.startsWith("Live")) {
                notifyStatus("Đã dừng bắt gói tin Pcap4J");
            }
        }
    }

    /**
     * Đọc và phân tích tệp {@code .pcap} chuẩn libpcap (Wireshark) bằng bộ đọc thuần Java,
     * hoạt động ổn định kể cả trên máy chưa cài đặt Npcap.
     *
     * @return số gói tin đã phân tích thành công
     */
    public int importPcapFile(Path pcapPath) throws IOException {
        if (pcapPath == null || !Files.isRegularFile(pcapPath)) {
            throw new IOException("Không tìm thấy tệp .pcap: " + pcapPath);
        }
        int count = 0;
        modeLabel = "Tệp .pcap: " + pcapPath.getFileName();
        try (InputStream rawIn = Files.newInputStream(pcapPath);
             DataInputStream in = new DataInputStream(rawIn)) {
            byte[] globalHeader = in.readNBytes(24);
            if (globalHeader.length < 24) {
                throw new IOException("Tệp .pcap không hợp lệ (header < 24 byte).");
            }
            ByteOrder order;
            boolean nanoTimestamps = false;
            int magicBe = ByteBuffer.wrap(globalHeader, 0, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            if (magicBe == 0xA1B2C3D4) {
                order = ByteOrder.BIG_ENDIAN;
            } else if (magicBe == 0xD4C3B2A1) {
                order = ByteOrder.LITTLE_ENDIAN;
            } else if (magicBe == 0xA1B23C4D) {
                order = ByteOrder.BIG_ENDIAN;
                nanoTimestamps = true;
            } else if (magicBe == 0x4D3CB2A1) {
                order = ByteOrder.LITTLE_ENDIAN;
                nanoTimestamps = true;
            } else {
                throw new IOException("Định dạng không phải libpcap chuẩn (chỉ hỗ trợ tệp .pcap chuẩn, không phải .pcapng).");
            }

            byte[] pktHeader = new byte[16];
            while (true) {
                int read = in.readNBytes(pktHeader, 0, 16);
                if (read == 0) break;
                if (read < 16) break;
                ByteBuffer bb = ByteBuffer.wrap(pktHeader).order(order);
                long tsSec = Integer.toUnsignedLong(bb.getInt());
                long tsSub = Integer.toUnsignedLong(bb.getInt());
                int inclLen = bb.getInt();
                bb.getInt(); // origLen
                if (inclLen <= 0 || inclLen > 262_144) break;
                byte[] frame = in.readNBytes(inclLen);
                if (frame.length < inclLen) break;
                long tsMillis = tsSec * 1000L + (nanoTimestamps ? tsSub / 1_000_000L : tsSub / 1000L);
                CapturedPacket parsed = ProtocolAnalyzer.analyzeRawEthernet(
                        seq.getAndIncrement(), tsMillis, frame, geoIp);
                if (parsed != null) {
                    emit(parsed);
                    count++;
                }
            }
        }
        notifyStatus("Đã nạp " + count + " gói tin từ " + pcapPath.getFileName());
        return count;
    }

    /**
     * Khởi chạy chế độ mô phỏng gói tin chuẩn khung nhị phân Ethernet/IPv4 (TCP/UDP/HTTP/DNS/HTTPS)
     * để kiểm thử giao diện, thống kê và GeoIP trên máy chưa cài Npcap.
     */
    public synchronized void startSimulationCapture() {
        stop();
        capturing = true;
        modeLabel = "Mô phỏng kiểm thử (chưa cài Npcap)";
        notifyStatus("Đang chạy chế độ mô phỏng kiểm thử TCP/UDP/HTTP/DNS (chưa cài Npcap)");
        Thread t = new Thread(this::runSimulationLoop, "packet-sim");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    private void runSimulationLoop() {
        Random rnd = new Random();
        String[][] targets = {
                {"8.8.8.8", "53", "DNS", "google.com"},
                {"1.1.1.1", "53", "DNS", "github.com"},
                {"142.250.199.78", "443", "HTTPS", ""},
                {"140.82.112.4", "443", "HTTPS", ""},
                {"113.160.10.25", "80", "HTTP", "vnpt.vn"},
                {"42.112.18.90", "80", "HTTP", "fpt.vn"},
                {"192.168.1.10", "5000", "TCP", ""},
                {"27.64.20.15", "8080", "HTTP", "viettel.vn"},
                {"157.240.20.35", "443", "UDP", ""}
        };
        try {
            while (capturing && !Thread.currentThread().isInterrupted()) {
                String[] target = targets[rnd.nextInt(targets.length)];
                int srcPort = 49152 + rnd.nextInt(15000);
                int dstPort = Integer.parseInt(target[1]);
                byte[] rawFrame = switch (target[2]) {
                    case "DNS" -> buildSampleDnsFrame("192.168.1.25", srcPort, target[0], target[3]);
                    case "HTTP" -> buildSampleHttpFrame("192.168.1.25", srcPort, target[0], dstPort, target[3]);
                    case "UDP" -> buildSampleUdpFrame("192.168.1.25", srcPort, target[0], dstPort, 200 + rnd.nextInt(900));
                    default -> buildSampleTcpFrame("192.168.1.25", srcPort, target[0], dstPort, 120 + rnd.nextInt(1200));
                };
                CapturedPacket parsed = ProtocolAnalyzer.analyzeRawEthernet(
                        seq.getAndIncrement(), System.currentTimeMillis(), rawFrame, geoIp);
                emit(parsed);
                Thread.sleep(350 + rnd.nextInt(400));
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            capturing = false;
            notifyStatus("Đã dừng chế độ mô phỏng gói tin");
        }
    }

    /** Dừng phiên bắt gói tin hiện tại và chờ luồng nền kết thúc gọn gàng. */
    public synchronized void stop() {
        capturing = false;
        PcapHandle h = activeHandle;
        if (h != null) {
            try {
                h.breakLoop();
            } catch (Exception ignored) {
            }
            try {
                h.close();
            } catch (Exception ignored) {
            }
            activeHandle = null;
        }
        Thread t = worker;
        worker = null;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
            try {
                t.join(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void clear() {
        stats.clear();
        seq.set(1);
    }

    @Override
    public void close() {
        stop();
        geoIp.close();
    }

    private void emit(CapturedPacket packet) {
        if (packet == null) return;
        stats.record(packet);
        for (Consumer<CapturedPacket> listener : packetListeners) {
            try {
                listener.accept(packet);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void notifyStatus(String text) {
        for (Consumer<String> listener : statusListeners) {
            try {
                listener.accept(text);
            } catch (RuntimeException ignored) {
            }
        }
    }

    // --- Các hàm dựng khung Ethernet/IPv4 nhị phân chuẩn phục vụ chế độ kiểm thử và unit test ---

    public static byte[] buildSampleHttpFrame(String srcIp, int srcPort, String dstIp, int dstPort, String host) {
        byte[] payload = ("GET /index.html HTTP/1.1\r\nHost: " + host + "\r\nUser-Agent: NetMonitor/1.0\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1);
        return buildEthernetIpv4Tcp(srcIp, srcPort, dstIp, dstPort, 0x18, payload); // PSH + ACK
    }

    public static byte[] buildSampleTcpFrame(String srcIp, int srcPort, String dstIp, int dstPort, int payloadLen) {
        byte[] payload = new byte[payloadLen];
        for (int i = 0; i < payloadLen; i++) payload[i] = (byte) (0x41 + (i % 26));
        return buildEthernetIpv4Tcp(srcIp, srcPort, dstIp, dstPort, 0x18, payload);
    }

    public static byte[] buildSampleDnsFrame(String srcIp, int srcPort, String dstIp, String domain) {
        java.io.ByteArrayOutputStream dns = new java.io.ByteArrayOutputStream();
        // Header DNS 12 byte: ID=0x1234, Flags=0x0100 (standard query), QDCOUNT=1
        dns.write(0x12); dns.write(0x34);
        dns.write(0x01); dns.write(0x00);
        dns.write(0x00); dns.write(0x01);
        dns.write(0x00); dns.write(0x00);
        dns.write(0x00); dns.write(0x00);
        dns.write(0x00); dns.write(0x00);
        for (String label : domain.split("\\.")) {
            byte[] b = label.getBytes(StandardCharsets.US_ASCII);
            dns.write(b.length);
            dns.write(b, 0, b.length);
        }
        dns.write(0x00); // kết thúc QNAME
        dns.write(0x00); dns.write(0x01); // QTYPE=A
        dns.write(0x00); dns.write(0x01); // QCLASS=IN
        return buildEthernetIpv4Udp(srcIp, srcPort, dstIp, 53, dns.toByteArray());
    }

    public static byte[] buildSampleUdpFrame(String srcIp, int srcPort, String dstIp, int dstPort, int payloadLen) {
        byte[] payload = new byte[payloadLen];
        return buildEthernetIpv4Udp(srcIp, srcPort, dstIp, dstPort, payload);
    }

    private static byte[] buildEthernetIpv4Tcp(String srcIp, int srcPort, String dstIp, int dstPort,
                                                int tcpFlags, byte[] payload) {
        int totalLen = 14 + 20 + 20 + payload.length;
        byte[] frame = new byte[totalLen];
        frame[12] = 0x08; frame[13] = 0x00; // IPv4
        writeIpv4Header(frame, 14, 20 + 20 + payload.length, 6, srcIp, dstIp);
        int tcp = 34;
        frame[tcp] = (byte) (srcPort >>> 8); frame[tcp + 1] = (byte) srcPort;
        frame[tcp + 2] = (byte) (dstPort >>> 8); frame[tcp + 3] = (byte) dstPort;
        frame[tcp + 12] = (byte) 0x50; // data offset = 5 (20 bytes)
        frame[tcp + 13] = (byte) tcpFlags;
        System.arraycopy(payload, 0, frame, tcp + 20, payload.length);
        return frame;
    }

    private static byte[] buildEthernetIpv4Udp(String srcIp, int srcPort, String dstIp, int dstPort, byte[] payload) {
        int totalLen = 14 + 20 + 8 + payload.length;
        byte[] frame = new byte[totalLen];
        frame[12] = 0x08; frame[13] = 0x00; // IPv4
        writeIpv4Header(frame, 14, 20 + 8 + payload.length, 17, srcIp, dstIp);
        int udp = 34;
        int udpLen = 8 + payload.length;
        frame[udp] = (byte) (srcPort >>> 8); frame[udp + 1] = (byte) srcPort;
        frame[udp + 2] = (byte) (dstPort >>> 8); frame[udp + 3] = (byte) dstPort;
        frame[udp + 4] = (byte) (udpLen >>> 8); frame[udp + 5] = (byte) udpLen;
        System.arraycopy(payload, 0, frame, udp + 8, payload.length);
        return frame;
    }

    private static void writeIpv4Header(byte[] frame, int offset, int ipTotalLen, int proto,
                                        String srcIp, String dstIp) {
        frame[offset] = 0x45; // IPv4, IHL=5 (20 bytes)
        frame[offset + 2] = (byte) (ipTotalLen >>> 8);
        frame[offset + 3] = (byte) ipTotalLen;
        frame[offset + 8] = 64; // TTL
        frame[offset + 9] = (byte) proto;
        try {
            byte[] src = InetAddress.getByName(srcIp).getAddress();
            byte[] dst = InetAddress.getByName(dstIp).getAddress();
            System.arraycopy(src, 0, frame, offset + 12, 4);
            System.arraycopy(dst, 0, frame, offset + 16, 4);
        } catch (Exception ignored) {
        }
    }
}
