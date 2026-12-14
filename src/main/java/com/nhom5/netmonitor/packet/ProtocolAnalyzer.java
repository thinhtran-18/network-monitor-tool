package com.nhom5.netmonitor.packet;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.pcap4j.packet.IpV4Packet;
import org.pcap4j.packet.IpV6Packet;
import org.pcap4j.packet.Packet;
import org.pcap4j.packet.TcpPacket;
import org.pcap4j.packet.UdpPacket;

/**
 * Bộ giải mã và phân tích giao thức gói tin mạng nhiều tầng (Ethernet II / 802.1Q VLAN /
 * IPv4 / IPv6 / TCP / UDP / ICMP / HTTP / HTTPS / DNS).
 * <p>
 * Vai trò trong luồng bắt & phân tích: đứng giữa tầng thu thập ({@link PacketCaptureService})
 * và tầng lưu trữ/hiển thị ({@link PacketStatsTracker}, {@link CapturedPacket}); hỗ trợ cả
 * đối tượng {@link Packet} của Pcap4J (live Npcap) lẫn mảng byte khung Ethernet thô (đọc tệp
 * {@code .pcap} thuần Java hoặc chạy mô phỏng kiểm thử), đồng thời gọi {@link GeoIpLookup}
 * để gán quốc gia cho IP đích.
 */
public final class ProtocolAnalyzer {
    private static final String[] HTTP_PREFIXES = {
            "GET ", "POST ", "PUT ", "DELETE ", "HEAD ", "OPTIONS ", "PATCH ", "HTTP/1.", "HTTP/2"
    };

    private ProtocolAnalyzer() { }

    /**
     * Phân tích gói tin trực tiếp từ đối tượng {@link Packet} do Pcap4J bắt được qua Npcap.
     *
     * @param sequence        số thứ tự gói tin
     * @param timestampMillis thời điểm bắt gói (epoch millis)
     * @param packet          gói tin đã được Pcap4J bọc cấu trúc
     * @param geoIp           bộ tra cứu quốc gia theo IP (có thể {@code null})
     * @return bản ghi {@link CapturedPacket} đã giải mã, hoặc {@code null} nếu {@code packet == null}
     */
    public static CapturedPacket analyzePcap4j(long sequence, long timestampMillis, Packet packet, GeoIpLookup geoIp) {
        if (packet == null) return null;
        byte[] raw = packet.getRawData();
        int totalLen = raw == null ? 0 : raw.length;
        String srcIp = "unknown";
        String dstIp = "unknown";
        String transport = "OTHER";
        int srcPort = 0;
        int dstPort = 0;
        byte[] appPayload = new byte[0];
        String tcpFlags = "";

        IpV4Packet ipv4 = packet.get(IpV4Packet.class);
        IpV6Packet ipv6 = packet.get(IpV6Packet.class);
        if (ipv4 != null) {
            srcIp = ipv4.getHeader().getSrcAddr().getHostAddress();
            dstIp = ipv4.getHeader().getDstAddr().getHostAddress();
            int protoNum = ipv4.getHeader().getProtocol().value() & 0xFF;
            if (protoNum == 1) transport = "ICMP";
        } else if (ipv6 != null) {
            srcIp = ipv6.getHeader().getSrcAddr().getHostAddress();
            dstIp = ipv6.getHeader().getDstAddr().getHostAddress();
            int nextHdr = ipv6.getHeader().getNextHeader().value() & 0xFF;
            if (nextHdr == 58) transport = "ICMP";
        } else {
            // Khung không phải IPv4/IPv6 (ví dụ ARP, L2 thuần) -> chuyển sang bộ phân tích byte thô.
            return analyzeRawEthernet(sequence, timestampMillis, raw, geoIp);
        }

        TcpPacket tcp = packet.get(TcpPacket.class);
        UdpPacket udp = packet.get(UdpPacket.class);
        if (tcp != null) {
            transport = "TCP";
            TcpPacket.TcpHeader h = tcp.getHeader();
            srcPort = h.getSrcPort().valueAsInt();
            dstPort = h.getDstPort().valueAsInt();
            tcpFlags = formatTcpFlags(h.getSyn(), h.getAck(), h.getPsh(), h.getFin(), h.getRst());
            if (tcp.getPayload() != null) {
                appPayload = tcp.getPayload().getRawData();
            }
        } else if (udp != null) {
            transport = "UDP";
            srcPort = udp.getHeader().getSrcPort().valueAsInt();
            dstPort = udp.getHeader().getDstPort().valueAsInt();
            if (udp.getPayload() != null) {
                appPayload = udp.getPayload().getRawData();
            }
        }

        return buildCapturedPacket(sequence, timestampMillis, srcIp, srcPort, dstIp, dstPort,
                transport, totalLen, tcpFlags, appPayload, raw, geoIp);
    }

    /**
     * Phân tích khung Ethernet II thô (hoặc gói IPv4 thô bắt đầu bằng 0x4x) hoàn toàn bằng Java thuần,
     * không phụ thuộc thư viện native Npcap.
     *
     * @param sequence        số thứ tự gói tin
     * @param timestampMillis thời điểm bắt gói (epoch millis)
     * @param frame           mảng byte khung dữ liệu thô
     * @param geoIp           bộ tra cứu quốc gia theo IP (có thể {@code null})
     * @return bản ghi {@link CapturedPacket}, hoặc {@code null} nếu khung rỗng/quá ngắn (&lt; 14 byte)
     */
    public static CapturedPacket analyzeRawEthernet(long sequence, long timestampMillis, byte[] frame, GeoIpLookup geoIp) {
        if (frame == null || frame.length < 14) {
            return null;
        }
        int offset;
        // Đọc EtherType tại byte 12..13 của khung Ethernet II chuẩn (header 14 byte).
        int etherType = u16(frame, 12);
        if (etherType == 0x0800 || etherType == 0x86DD || etherType == 0x0806) {
            // Ethernet II chuẩn 14 byte: 6B Dst MAC + 6B Src MAC + 2B EtherType.
            offset = 14;
        } else if (etherType == 0x8100 && frame.length >= 18) {
            // Khung có gắn thẻ IEEE 802.1Q VLAN (chèn thêm 4 byte Tag): EtherType thật nằm ở byte 16..17, payload L3 bắt đầu ở offset 18.
            etherType = u16(frame, 16);
            offset = 18;
        } else if ((frame[0] & 0xF0) == 0x40) {
            // Gói IPv4 thô không có Ethernet header (4 bit Version ở byte 0 == 4).
            etherType = 0x0800;
            offset = 0;
        } else {
            return simplePacket(sequence, timestampMillis, "L2", "L2", "Không rõ",
                    String.format(Locale.ROOT, "Khung Ethernet EtherType=0x%04X (%d byte)", etherType, frame.length),
                    "Khung tầng liên kết dữ liệu", frame);
        }

        if (etherType == 0x0806) {
            return simplePacket(sequence, timestampMillis, "ARP", "Broadcast", "LAN (Mạng nội bộ)",
                    "ARP Address Resolution (" + frame.length + " byte)", "Gói tin ARP tầng 2", frame);
        }

        if (etherType == 0x0800 && frame.length >= offset + 20) {
            return parseIpv4(sequence, timestampMillis, frame, offset, geoIp);
        }
        if (etherType == 0x86DD && frame.length >= offset + 40) {
            return parseIpv6(sequence, timestampMillis, frame, offset, geoIp);
        }
        return simplePacket(sequence, timestampMillis, "unknown", "unknown", "Không rõ",
                "Gói tin không xác định (" + frame.length + " byte)", "", frame);
    }

    /** Tạo nhanh {@link CapturedPacket} cho các khung không có tầng L4 (L2 thuần, ARP, gói không xác định). */
    private static CapturedPacket simplePacket(long seq, long ts, String srcIp, String dstIp,
                                               String country, String summary, String detailNote, byte[] frame) {
        String detail = buildDetail(srcIp, 0, dstIp, 0, "OTHER", "OTHER", frame.length, country, detailNote, frame);
        return new CapturedPacket(seq, ts, srcIp, 0, dstIp, 0,
                "OTHER", "OTHER", frame.length, country, summary, detail);
    }

    /** Giải mã phần đầu IPv4 tại {@code ipOffset}, tách IHL để xác định điểm bắt đầu tầng giao vận L4. */
    private static CapturedPacket parseIpv4(long seq, long ts, byte[] frame, int ipOffset, GeoIpLookup geoIp) {
        // 4 bit thấp của byte đầu tiên là IHL (Internet Header Length), tính theo đơn vị word 4 byte.
        int ihl = (frame[ipOffset] & 0x0F) * 4;
        if (ihl < 20 || frame.length < ipOffset + ihl) return null;
        int protoNum = frame[ipOffset + 9] & 0xFF;  // Protocol: 6=TCP, 17=UDP, 1=ICMP
        String srcIp = ipv4String(frame, ipOffset + 12);
        String dstIp = ipv4String(frame, ipOffset + 16);
        int l4Offset = ipOffset + ihl;
        return parseTransport(seq, ts, srcIp, dstIp, protoNum, frame, l4Offset, geoIp);
    }

    /** Giải mã phần đầu IPv6 cố định 40 byte tại {@code ipOffset} (Next Header +8/24 cho cặp địa chỉ 128-bit). */
    private static CapturedPacket parseIpv6(long seq, long ts, byte[] frame, int ipOffset, GeoIpLookup geoIp) {
        int nextHeader = frame[ipOffset + 6] & 0xFF; // Next Header: 6=TCP, 17=UDP, 58=ICMPv6
        String srcIp = ipv6String(frame, ipOffset + 8);
        String dstIp = ipv6String(frame, ipOffset + 24);
        int l4Offset = ipOffset + 40; // IPv6 base header luôn cố định 40 byte
        return parseTransport(seq, ts, srcIp, dstIp, nextHeader, frame, l4Offset, geoIp);
    }

    /** Giải mã tầng giao vận (TCP, UDP, ICMP) từ {@code l4Offset} và trích xuất payload ứng dụng. */
    private static CapturedPacket parseTransport(long seq, long ts, String srcIp, String dstIp, int protoNum,
                                                 byte[] frame, int l4Offset, GeoIpLookup geoIp) {
        String transport;
        int srcPort = 0;
        int dstPort = 0;
        String tcpFlags = "";
        byte[] payload = new byte[0];

        if (protoNum == 6 && frame.length >= l4Offset + 20) {
            // TCP: header tối thiểu 20 byte; Data Offset ở 4 bit cao của byte +12 (đơn vị word 4 byte).
            transport = "TCP";
            srcPort = u16(frame, l4Offset);
            dstPort = u16(frame, l4Offset + 2);
            int dataOffset = ((frame[l4Offset + 12] & 0xF0) >>> 4) * 4;
            int flagsByte = frame[l4Offset + 13] & 0xFF;
            // Giải mã 5 bit cờ phổ biến: FIN(0x01), SYN(0x02), RST(0x04), PSH(0x08), ACK(0x10).
            tcpFlags = formatTcpFlags(
                    (flagsByte & 0x02) != 0,
                    (flagsByte & 0x10) != 0,
                    (flagsByte & 0x08) != 0,
                    (flagsByte & 0x01) != 0,
                    (flagsByte & 0x04) != 0);
            payload = sliceTail(frame, l4Offset + Math.max(20, dataOffset));
        } else if (protoNum == 17 && frame.length >= l4Offset + 8) {
            // UDP: header cố định 8 byte (SrcPort, DstPort, Length, Checksum).
            transport = "UDP";
            srcPort = u16(frame, l4Offset);
            dstPort = u16(frame, l4Offset + 2);
            payload = sliceTail(frame, l4Offset + 8);
        } else if (protoNum == 1 || protoNum == 58) {
            // ICMP (protocol 1 trên IPv4) hoặc ICMPv6 (nextHeader 58 trên IPv6).
            transport = "ICMP";
        } else {
            transport = "OTHER";
        }

        return buildCapturedPacket(seq, ts, srcIp, srcPort, dstIp, dstPort,
                transport, frame.length, tcpFlags, payload, frame, geoIp);
    }

    /**
     * Suy luận giao thức tầng ứng dụng (DNS, HTTP, HTTPS) từ cổng và payload,
     * tra cứu quốc gia đích qua {@link GeoIpLookup} và đóng gói thành {@link CapturedPacket}.
     */
    private static CapturedPacket buildCapturedPacket(long seq, long ts, String srcIp, int srcPort,
                                                      String dstIp, int dstPort, String transport,
                                                      int lengthBytes, String tcpFlags,
                                                      byte[] appPayload, byte[] fullRaw, GeoIpLookup geoIp) {
        String protocol = transport;
        String summary;

        if (("UDP".equals(transport) || "TCP".equals(transport)) && (srcPort == 53 || dstPort == 53)) {
            protocol = "DNS";
            // DNS qua TCP chèn thêm 2 byte độ dài bản tin ở đầu payload trước header DNS 12 byte.
            int dnsOffset = "TCP".equals(transport) && appPayload.length > 2 ? 2 : 0;
            String dnsInfo = parseDnsSummary(appPayload, dnsOffset);
            summary = dnsInfo != null ? dnsInfo : "DNS (" + srcPort + " → " + dstPort + ")";
        } else if ("TCP".equals(transport) && isHttpTraffic(srcPort, dstPort, appPayload)) {
            protocol = "HTTP";
            String httpLine = extractHttpSummary(appPayload);
            summary = httpLine != null ? httpLine : "HTTP " + tcpFlags + " (" + srcPort + " → " + dstPort + ")";
        } else if ("TCP".equals(transport) && (srcPort == 443 || dstPort == 443)) {
            protocol = "HTTPS";
            summary = "TLS/HTTPS " + (tcpFlags.isEmpty() ? "" : tcpFlags + " ") + "(" + srcPort + " → " + dstPort + ")";
        } else if ("TCP".equals(transport)) {
            summary = "TCP " + (tcpFlags.isEmpty() ? "" : tcpFlags + " ")
                    + srcPort + " → " + dstPort + " (" + appPayload.length + "B payload)";
        } else if ("UDP".equals(transport)) {
            summary = "UDP " + srcPort + " → " + dstPort + " (" + appPayload.length + "B payload)";
        } else if ("ICMP".equals(transport)) {
            summary = "ICMP Echo/Control (" + lengthBytes + " byte)";
        } else {
            summary = transport + " (" + lengthBytes + " byte)";
        }

        String country = geoIp == null ? "Không rõ" : geoIp.lookupCountry(dstIp);
        String detail = buildDetail(srcIp, srcPort, dstIp, dstPort, protocol, transport,
                lengthBytes, country, summary, fullRaw);
        return new CapturedPacket(seq, ts, srcIp, srcPort, dstIp, dstPort,
                protocol, transport, lengthBytes, country, summary, detail);
    }

    /** Nhận diện lưu lượng HTTP qua cổng phổ biến (80, 8080, 8000) hoặc tiền tố phương thức/trạng thái HTTP. */
    private static boolean isHttpTraffic(int srcPort, int dstPort, byte[] payload) {
        if (srcPort == 80 || dstPort == 80 || srcPort == 8080 || dstPort == 8080 || srcPort == 8000 || dstPort == 8000) {
            return true;
        }
        if (payload == null || payload.length < 4) return false;
        String head = new String(payload, 0, Math.min(payload.length, 16), StandardCharsets.ISO_8859_1);
        return startsWithHttpPrefix(head);
    }

    /** Trích xuất dòng yêu cầu/trạng thái đầu tiên và header {@code Host:} (nếu có) từ payload HTTP. */
    private static String extractHttpSummary(byte[] payload) {
        if (payload == null || payload.length == 0) return null;
        String text = new String(payload, 0, Math.min(payload.length, 512), StandardCharsets.ISO_8859_1);
        int crlf = text.indexOf("\r\n");
        String firstLine = (crlf > 0 ? text.substring(0, crlf) : text).trim();
        if (!startsWithHttpPrefix(firstLine)) return null;
        String host = "";
        for (String line : text.split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("host:")) {
                host = " [" + line.substring(5).trim() + "]";
                break;
            }
        }
        return firstLine + host;
    }

    private static boolean startsWithHttpPrefix(String text) {
        for (String prefix : HTTP_PREFIXES) {
            if (text.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * Giải mã tên miền truy vấn QNAME từ gói tin DNS wire-format (RFC 1035).
     *
     * @param payload     mảng byte payload tầng giao vận
     * @param startOffset vị trí bắt đầu header DNS (0 với UDP, 2 với TCP)
     * @return chuỗi tóm tắt truy vấn/phản hồi DNS hoặc {@code null} nếu payload không đủ header 12 byte
     */
    static String parseDnsSummary(byte[] payload, int startOffset) {
        if (payload == null || payload.length < startOffset + 12) return null;
        int flags = u16(payload, startOffset + 2);
        boolean isResponse = (flags & 0x8000) != 0; // Bit QR (0x8000): 0 = Query, 1 = Response
        int qdCount = u16(payload, startOffset + 4);
        int anCount = u16(payload, startOffset + 6);
        if (qdCount == 0) {
            return isResponse ? "DNS Response (answers=" + anCount + ")" : "DNS Query";
        }
        // Đọc QNAME ngay sau header 12 byte: chuỗi nhãn nối nhau dạng [len][ASCII...], dừng khi len==0 hoặc gặp con trỏ nén 0xC0.
        StringBuilder name = new StringBuilder();
        int idx = startOffset + 12;
        int safety = 0;
        while (idx < payload.length && safety++ < 64) {
            int len = payload[idx++] & 0xFF;
            if (len == 0) break;
            if ((len & 0xC0) == 0xC0) break; // Con trỏ nén tên miền RFC 1035 (2 bit đầu = 11)
            if (idx + len > payload.length) break;
            if (name.length() > 0) name.append('.');
            name.append(new String(payload, idx, len, StandardCharsets.US_ASCII));
            idx += len;
        }
        String domain = name.length() == 0 ? "<unknown>" : name.toString();
        return isResponse
                ? "DNS Response: " + domain + " (answers=" + anCount + ")"
                : "DNS Query: " + domain;
    }

    /** Định dạng tổ hợp cờ TCP phổ biến dạng {@code [SYN,ACK,...]} hoặc chuỗi rỗng nếu không có cờ nào bật. */
    private static String formatTcpFlags(boolean syn, boolean ack, boolean psh, boolean fin, boolean rst) {
        List<String> flags = new ArrayList<>(5);
        if (syn) flags.add("SYN");
        if (ack) flags.add("ACK");
        if (psh) flags.add("PSH");
        if (fin) flags.add("FIN");
        if (rst) flags.add("RST");
        return flags.isEmpty() ? "" : "[" + String.join(",", flags) + "]";
    }

    /** Tạo văn bản chi tiết nhiều dòng gồm thông tin L3/L4/GeoIP và hex/ASCII dump tối đa 256 byte. */
    private static String buildDetail(String srcIp, int srcPort, String dstIp, int dstPort,
                                      String protocol, String transport, int lengthBytes,
                                      String country, String summary, byte[] raw) {
        StringBuilder sb = new StringBuilder();
        sb.append("Giao thức: ").append(protocol).append(" (Tầng giao vận: ").append(transport).append(")\n");
        sb.append("Nguồn:     ").append(srcIp).append(srcPort > 0 ? ":" + srcPort : "").append('\n');
        sb.append("Đích:      ").append(dstIp).append(dstPort > 0 ? ":" + dstPort : "")
                .append("  [").append(country).append("]\n");
        sb.append("Kích thước: ").append(lengthBytes).append(" byte\n");
        sb.append("Tóm tắt:   ").append(summary).append("\n\n");
        if (raw != null && raw.length > 0) {
            sb.append("--- Hex / ASCII Dump (tối đa 256 byte đầu) ---\n");
            sb.append(hexDump(raw, 256));
        }
        return sb.toString();
    }

    /**
     * Kết xuất mảng byte thành bảng hex + ký tự ASCII (16 byte mỗi dòng, tối đa {@code maxBytes}).
     */
    static String hexDump(byte[] data, int maxBytes) {
        int len = Math.min(data.length, maxBytes);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i += 16) {
            sb.append(String.format(Locale.ROOT, "%04X  ", i));
            StringBuilder ascii = new StringBuilder();
            for (int j = 0; j < 16; j++) {
                if (i + j < len) {
                    int b = data[i + j] & 0xFF;
                    sb.append(String.format(Locale.ROOT, "%02X ", b));
                    ascii.append((b >= 32 && b < 127) ? (char) b : '.');
                } else {
                    sb.append("   ");
                }
                if (j == 7) sb.append(' ');
            }
            sb.append(" |").append(ascii).append("|\n");
        }
        return sb.toString();
    }

    private static String ipv4String(byte[] data, int offset) {
        return (data[offset] & 0xFF) + "." + (data[offset + 1] & 0xFF) + "."
                + (data[offset + 2] & 0xFF) + "." + (data[offset + 3] & 0xFF);
    }

    private static String ipv6String(byte[] data, int offset) {
        try {
            return InetAddress.getByAddress(slice(data, offset, 16)).getHostAddress();
        } catch (Exception ex) {
            return "::";
        }
    }

    /** Đọc số nguyên 16-bit không dấu (big-endian) từ {@code data[offset..offset+1]}. */
    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static byte[] sliceTail(byte[] src, int offset) {
        return offset < src.length ? slice(src, offset, src.length - offset) : new byte[0];
    }

    private static byte[] slice(byte[] src, int offset, int len) {
        byte[] copy = new byte[len];
        System.arraycopy(src, offset, copy, 0, len);
        return copy;
    }
}
