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
 * Dịch vụ điều phối trung tâm trong luồng bắt gói tin và phân tích giao thức.
 * <p>
 * Vai trò: thu nhận khung gói tin từ 3 nguồn (Pcap4J live qua Npcap, đọc tệp {@code .pcap}
 * ngoại tuyến thuần Java, và chế độ mô phỏng kiểm thử), chuyển qua {@link ProtocolAnalyzer}
 * để giải mã thành {@link CapturedPacket}, ghi nhận vào {@link PacketStatsTracker} và phát
 * sự kiện theo thời gian thực cho giao diện người dùng.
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

    /** Khởi tạo dịch vụ với bộ tra cứu {@link GeoIpLookup} mặc định và bộ đệm 2000 gói. */
    public PacketCaptureService() {
        this(new GeoIpLookup(), new PacketStatsTracker(2000));
    }

    /**
     * Khởi tạo dịch vụ bắt gói với bộ tra cứu GeoIP và bộ thống kê được truyền vào.
     *
     * @param geoIp bộ tra cứu quốc gia theo IP
     * @param stats bộ thống kê lưu lượng và bộ đệm gói gần nhất
     */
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

    /** Đăng ký listener nhận từng {@link CapturedPacket} ngay khi vừa phân tích xong. */
    public void addPacketListener(Consumer<CapturedPacket> listener) {
        if (listener != null) packetListeners.add(listener);
    }

    /** Đăng ký listener nhận thông báo trạng thái quá trình bắt/nạp gói tin. */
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

    /** Liệt kê danh sách giao diện mạng khả dụng của Pcap4J (trả về rỗng nếu chưa cài Npcap). */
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

    /**
     * Khởi chạy bắt gói tin trực tiếp trên card mạng bằng Pcap4J (yêu cầu Npcap trên Windows).
     *
     * @param interfaceName tên định danh giao diện mạng từ {@link #listPcapInterfaces()}
     * @param bpfFilter     biểu thức lọc BPF tùy chọn (ví dụ {@code "tcp port 80"}, có thể rỗng)
     */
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

    /** Vòng lặp luồng nền mở {@link PcapHandle} ở chế độ promiscuous, áp dụng bộ lọc BPF và đọc từng gói. */
    private void runPcap4jLoop(String interfaceName, String bpfFilter) {
        PcapHandle handle = null;
        try {
            PcapNetworkInterface nif = Pcaps.getDevByName(interfaceName);
            if (nif == null) {
                throw new IOException("Không tìm thấy giao diện Pcap4J: " + interfaceName);
            }
            // Snaplen 65536 byte để bắt trọn khung gói; timeout 500ms giúp kiểm tra định kỳ cờ dừng.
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
     * hỗ trợ cả little-endian lẫn big-endian (microsecond và nanosecond) mà không cần Npcap.
     *
     * @param pcapPath đường dẫn tới tệp {@code .pcap} chuẩn libpcap
     * @return số lượng gói tin đã giải mã và ghi nhận thành công
     * @throws IOException nếu tệp không tồn tại, bị cắt cụt hoặc sai định dạng libpcap
     */
    public int importPcapFile(Path pcapPath) throws IOException {
        if (pcapPath == null || !Files.isRegularFile(pcapPath)) {
            throw new IOException("Không tìm thấy tệp .pcap: " + pcapPath);
        }
        int count = 0;
        modeLabel = "Tệp .pcap: " + pcapPath.getFileName();
        try (InputStream rawIn = Files.newInputStream(pcapPath);
             DataInputStream in = new DataInputStream(rawIn)) {
            // Đọc Global Header chuẩn libpcap (24 byte đầu tệp).
            byte[] globalHeader = in.readNBytes(24);
            if (globalHeader.length < 24) {
                throw new IOException("Tệp .pcap không hợp lệ (header < 24 byte).");
            }
            // Đọc 4 byte đầu theo big-endian để nhận diện thứ tự byte (endianness) và độ phân giải thời gian.
            int magicBe = ByteBuffer.wrap(globalHeader, 0, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            ByteOrder order;
            boolean nanoTimestamps = false;
            if (magicBe == 0xA1B2C3D4) {
                // Big-endian, timestamp độ phân giải microsecond.
                order = ByteOrder.BIG_ENDIAN;
            } else if (magicBe == 0xD4C3B2A1) {
                // Little-endian (magic 0xA1B2C3D4 đảo byte), microsecond (phổ biến trên x86/Windows).
                order = ByteOrder.LITTLE_ENDIAN;
            } else if (magicBe == 0xA1B23C4D) {
                // Big-endian, timestamp độ phân giải nanosecond.
                order = ByteOrder.BIG_ENDIAN;
                nanoTimestamps = true;
            } else if (magicBe == 0x4D3CB2A1) {
                // Little-endian (magic 0xA1B23C4D đảo byte), nanosecond.
                order = ByteOrder.LITTLE_ENDIAN;
                nanoTimestamps = true;
            } else {
                throw new IOException("Định dạng không phải libpcap chuẩn (chỉ hỗ trợ tệp .pcap chuẩn, không phải .pcapng).");
            }

            // Lặp đọc từng bản ghi gói tin: 16 byte Packet Header theo đúng ByteOrder đã nhận diện.
            byte[] pktHeader = new byte[16];
            while (in.readNBytes(pktHeader, 0, 16) == 16) {
                ByteBuffer bb = ByteBuffer.wrap(pktHeader).order(order);
                long tsSec = Integer.toUnsignedLong(bb.getInt());
                long tsSub = Integer.toUnsignedLong(bb.getInt());
                int inclLen = bb.getInt(); // số byte thực tế được lưu trong tệp
                bb.getInt();               // origLen: độ dài gốc trên dây mạng (bỏ qua)
                if (inclLen <= 0 || inclLen > 262_144) break;
                byte[] frame = in.readNBytes(inclLen);
                if (frame.length < inclLen) break;
                // Quy đổi (giây + micro/nanosecond) về epoch milliseconds.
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

    /** Vòng lặp sinh ngẫu nhiên các khung gói tin mẫu và đưa qua {@link ProtocolAnalyzer}. */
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

    /** Dừng phiên bắt gói tin hiện tại, ngắt handle Pcap4J (nếu có) và chờ luồng nền kết thúc gọn gàng. */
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

    /** Xóa toàn bộ dữ liệu thống kê và đặt lại bộ đếm số thứ tự gói tin về 1. */
    public void clear() {
        stats.clear();
        seq.set(1);
    }

    /** Dừng bắt gói và giải phóng tài nguyên cơ sở dữ liệu GeoIP. */
    @Override
    public void close() {
        stop();
        geoIp.close();
    }

    /** Ghi nhận gói tin vào thống kê và thông báo tới tất cả listener đã đăng ký. */
    private void emit(CapturedPacket packet) {
        if (packet == null) return;
        stats.record(packet);
        dispatch(packetListeners, packet);
    }

    private void notifyStatus(String text) {
        dispatch(statusListeners, text);
    }

    /** Phát giá trị tới danh sách listener và cô lập ngoại lệ của từng listener. */
    private static <T> void dispatch(List<Consumer<T>> listeners, T value) {
        for (Consumer<T> listener : listeners) {
            try {
                listener.accept(value);
            } catch (RuntimeException ignored) {
            }
        }
    }

    // --- Các hàm dựng khung Ethernet/IPv4 nhị phân chuẩn phục vụ chế độ kiểm thử và unit test ---

    /** Tạo khung Ethernet/IPv4/TCP mang yêu cầu HTTP GET mẫu tới {@code host}. */
    public static byte[] buildSampleHttpFrame(String srcIp, int srcPort, String dstIp, int dstPort, String host) {
        byte[] payload = ("GET /index.html HTTP/1.1\r\nHost: " + host + "\r\nUser-Agent: NetMonitor/1.0\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1);
        return buildEthernetIpv4Tcp(srcIp, srcPort, dstIp, dstPort, 0x18, payload); // 0x18 = cờ PSH + ACK
    }

    /** Tạo khung Ethernet/IPv4/TCP với payload giả lập dài {@code payloadLen} byte. */
    public static byte[] buildSampleTcpFrame(String srcIp, int srcPort, String dstIp, int dstPort, int payloadLen) {
        byte[] payload = new byte[payloadLen];
        for (int i = 0; i < payloadLen; i++) payload[i] = (byte) (0x41 + (i % 26));
        return buildEthernetIpv4Tcp(srcIp, srcPort, dstIp, dstPort, 0x18, payload);
    }

    /** Tạo khung Ethernet/IPv4/UDP chứa truy vấn DNS chuẩn (RFC 1035, bản ghi A) cho tên miền chỉ định. */
    public static byte[] buildSampleDnsFrame(String srcIp, int srcPort, String dstIp, String domain) {
        java.io.ByteArrayOutputStream dns = new java.io.ByteArrayOutputStream();
        // Header DNS 12 byte: ID=0x1234, Flags=0x0100 (Standard Query), QDCOUNT=1, các count khác=0.
        dns.write(0x12); dns.write(0x34);
        dns.write(0x01); dns.write(0x00);
        dns.write(0x00); dns.write(0x01);
        dns.write(0x00); dns.write(0x00);
        dns.write(0x00); dns.write(0x00);
        dns.write(0x00); dns.write(0x00);
        // Mã hóa QNAME theo từng nhãn: [độ dài 1 byte][chuỗi ASCII], kết thúc bằng byte 0x00.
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

    /** Tạo khung Ethernet/IPv4/UDP với payload rỗng dài {@code payloadLen} byte. */
    public static byte[] buildSampleUdpFrame(String srcIp, int srcPort, String dstIp, int dstPort, int payloadLen) {
        byte[] payload = new byte[payloadLen];
        return buildEthernetIpv4Udp(srcIp, srcPort, dstIp, dstPort, payload);
    }

    private static byte[] buildEthernetIpv4Tcp(String srcIp, int srcPort, String dstIp, int dstPort,
                                                int tcpFlags, byte[] payload) {
        byte[] frame = initEthernetIpv4Frame(20, payload.length, 6, srcIp, dstIp, srcPort, dstPort);
        int tcp = 34;
        frame[tcp + 12] = (byte) 0x50; // Data Offset = 5 word (20 byte header TCP)
        frame[tcp + 13] = (byte) tcpFlags;
        System.arraycopy(payload, 0, frame, tcp + 20, payload.length);
        return frame;
    }

    private static byte[] buildEthernetIpv4Udp(String srcIp, int srcPort, String dstIp, int dstPort, byte[] payload) {
        byte[] frame = initEthernetIpv4Frame(8, payload.length, 17, srcIp, dstIp, srcPort, dstPort);
        int udp = 34;
        writeU16(frame, udp + 4, 8 + payload.length); // trường UDP Length
        System.arraycopy(payload, 0, frame, udp + 8, payload.length);
        return frame;
    }

    /**
     * Khởi tạo bộ khung chung gồm 14B Ethernet II (EtherType 0x0800 IPv4), 20B IPv4 header
     * và 4 byte đầu (srcPort, dstPort) tại offset 34 của tầng giao vận TCP/UDP.
     */
    private static byte[] initEthernetIpv4Frame(int l4HeaderLen, int payloadLen, int proto,
                                                String srcIp, String dstIp, int srcPort, int dstPort) {
        int ipTotalLen = 20 + l4HeaderLen + payloadLen;
        byte[] frame = new byte[14 + ipTotalLen];
        writeU16(frame, 12, 0x0800); // EtherType = IPv4
        writeIpv4Header(frame, 14, ipTotalLen, proto, srcIp, dstIp);
        writeU16(frame, 34, srcPort);
        writeU16(frame, 36, dstPort);
        return frame;
    }

    /** Ghi IPv4 header chuẩn 20 byte (IHL=5, TTL=64) vào mảng khung tại {@code offset}. */
    private static void writeIpv4Header(byte[] frame, int offset, int ipTotalLen, int proto,
                                        String srcIp, String dstIp) {
        frame[offset] = 0x45; // Version=4, IHL=5 (20 byte)
        writeU16(frame, offset + 2, ipTotalLen);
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

    /** Ghi giá trị số nguyên 16-bit không dấu (big-endian) vào mảng byte tại {@code offset}. */
    private static void writeU16(byte[] buf, int offset, int value) {
        buf[offset] = (byte) (value >>> 8);
        buf[offset + 1] = (byte) value;
    }
}
