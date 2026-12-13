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
 * Bộ phân tích gói tin mạng (Ethernet / IPv4 / IPv6 / TCP / UDP / ICMP / HTTP / HTTPS / DNS).
 * <p>
 * Hỗ trợ phân tích cả đối tượng {@link Packet} của Pcap4J (khi bắt live qua Npcap)
 * lẫn mảng byte khung Ethernet thô (khi đọc tệp {@code .pcap} thuần Java hoặc chạy kiểm thử không cần Npcap).
 */
public final class ProtocolAnalyzer {
    private static final String[] HTTP_PREFIXES = {
            "GET ", "POST ", "PUT ", "DELETE ", "HEAD ", "OPTIONS ", "PATCH ", "HTTP/1.", "HTTP/2"
    };

    private ProtocolAnalyzer() { }

    /** Phân tích gói tin trực tiếp từ đối tượng {@link Packet} do Pcap4J bắt được. */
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
            return analyzeRawEthernet(sequence, timestampMillis, raw, geoIp);
        }

        TcpPacket tcp = packet.get(TcpPacket.class);
        UdpPacket udp = packet.get(UdpPacket.class);
        if (tcp != null) {
            transport = "TCP";
            srcPort = tcp.getHeader().getSrcPort().valueAsInt();
            dstPort = tcp.getHeader().getDstPort().valueAsInt();
            tcpFlags = formatPcap4jTcpFlags(tcp.getHeader());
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
     * Phân tích khung Ethernet II thô (hoặc gói IPv4 thô bắt đầu bằng 0x45) hoàn toàn bằng Java thuần,
     * không phụ thuộc thư viện native Npcap.
     */
    public static CapturedPacket analyzeRawEthernet(long sequence, long timestampMillis, byte[] frame, GeoIpLookup geoIp) {
        if (frame == null || frame.length < 14) {
            return null;
        }
        int offset = 0;
        int etherType = ((frame[12] & 0xFF) << 8) | (frame[13] & 0xFF);
        if (etherType == 0x0800 || etherType == 0x86DD || etherType == 0x0806) {
            offset = 14;
        } else if (etherType == 0x8100 && frame.length >= 18) { // 802.1Q VLAN tag
            etherType = ((frame[16] & 0xFF) << 8) | (frame[17] & 0xFF);
            offset = 18;
        } else if ((frame[0] & 0xF0) == 0x40) {
            // Raw IPv4 packet không có Ethernet header.
            etherType = 0x0800;
            offset = 0;
        } else {
            return new CapturedPacket(sequence, timestampMillis, "L2", 0, "L2", 0,
                    "OTHER", "OTHER", frame.length, "Không rõ",
                    String.format(Locale.ROOT, "Khung Ethernet EtherType=0x%04X (%d byte)", etherType, frame.length),
                    buildDetail("L2", 0, "L2", 0, "OTHER", "OTHER", frame.length, "Không rõ",
                            "Khung tầng liên kết dữ liệu", frame));
        }

        if (etherType == 0x0806) {
            return new CapturedPacket(sequence, timestampMillis, "ARP", 0, "Broadcast", 0,
                    "OTHER", "OTHER", frame.length, "LAN (Mạng nội bộ)",
                    "ARP Address Resolution (" + frame.length + " byte)",
                    buildDetail("ARP", 0, "Broadcast", 0, "OTHER", "OTHER", frame.length,
                            "LAN (Mạng nội bộ)", "Gói tin ARP tầng 2", frame));
        }

        if (etherType == 0x0800 && frame.length >= offset + 20) {
            return parseIpv4(sequence, timestampMillis, frame, offset, geoIp);
        }
        if (etherType == 0x86DD && frame.length >= offset + 40) {
            return parseIpv6(sequence, timestampMillis, frame, offset, geoIp);
        }
        return new CapturedPacket(sequence, timestampMillis, "unknown", 0, "unknown", 0,
                "OTHER", "OTHER", frame.length, "Không rõ",
                "Gói tin không xác định (" + frame.length + " byte)",
                buildDetail("unknown", 0, "unknown", 0, "OTHER", "OTHER", frame.length, "Không rõ", "", frame));
    }

    private static CapturedPacket parseIpv4(long seq, long ts, byte[] frame, int ipOffset, GeoIpLookup geoIp) {
        int ihl = (frame[ipOffset] & 0x0F) * 4;
        if (ihl < 20 || frame.length < ipOffset + ihl) return null;
        int protoNum = frame[ipOffset + 9] & 0xFF;
        String srcIp = ipv4String(frame, ipOffset + 12);
        String dstIp = ipv4String(frame, ipOffset + 16);
        int l4Offset = ipOffset + ihl;
        return parseTransport(seq, ts, srcIp, dstIp, protoNum, frame, l4Offset, geoIp);
    }

    private static CapturedPacket parseIpv6(long seq, long ts, byte[] frame, int ipOffset, GeoIpLookup geoIp) {
        int nextHeader = frame[ipOffset + 6] & 0xFF;
        String srcIp = ipv6String(frame, ipOffset + 8);
        String dstIp = ipv6String(frame, ipOffset + 24);
        int l4Offset = ipOffset + 40;
        return parseTransport(seq, ts, srcIp, dstIp, nextHeader, frame, l4Offset, geoIp);
    }

    private static CapturedPacket parseTransport(long seq, long ts, String srcIp, String dstIp, int protoNum,
                                                 byte[] frame, int l4Offset, GeoIpLookup geoIp) {
        String transport;
        int srcPort = 0;
        int dstPort = 0;
        String tcpFlags = "";
        byte[] payload = new byte[0];

        if (protoNum == 6 && frame.length >= l4Offset + 20) { // TCP
            transport = "TCP";
            srcPort = u16(frame, l4Offset);
            dstPort = u16(frame, l4Offset + 2);
            int dataOffset = ((frame[l4Offset + 12] & 0xF0) >>> 4) * 4;
            int flagsByte = frame[l4Offset + 13] & 0xFF;
            tcpFlags = formatRawTcpFlags(flagsByte);
            int payloadOffset = l4Offset + Math.max(20, dataOffset);
            if (payloadOffset < frame.length) {
                payload = slice(frame, payloadOffset, frame.length - payloadOffset);
            }
        } else if (protoNum == 17 && frame.length >= l4Offset + 8) { // UDP
            transport = "UDP";
            srcPort = u16(frame, l4Offset);
            dstPort = u16(frame, l4Offset + 2);
            int payloadOffset = l4Offset + 8;
            if (payloadOffset < frame.length) {
                payload = slice(frame, payloadOffset, frame.length - payloadOffset);
            }
        } else if (protoNum == 1 || protoNum == 58) {
            transport = "ICMP";
        } else {
            transport = "OTHER";
        }

        return buildCapturedPacket(seq, ts, srcIp, srcPort, dstIp, dstPort,
                transport, frame.length, tcpFlags, payload, frame, geoIp);
    }

    private static CapturedPacket buildCapturedPacket(long seq, long ts, String srcIp, int srcPort,
                                                      String dstIp, int dstPort, String transport,
                                                      int lengthBytes, String tcpFlags,
                                                      byte[] appPayload, byte[] fullRaw, GeoIpLookup geoIp) {
        String protocol = transport;
        String summary;

        if (("UDP".equals(transport) || "TCP".equals(transport)) && (srcPort == 53 || dstPort == 53)) {
            protocol = "DNS";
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

    private static boolean isHttpTraffic(int srcPort, int dstPort, byte[] payload) {
        if (srcPort == 80 || dstPort == 80 || srcPort == 8080 || dstPort == 8080 || srcPort == 8000 || dstPort == 8000) {
            return true;
        }
        if (payload == null || payload.length < 4) return false;
        String head = new String(payload, 0, Math.min(payload.length, 16), StandardCharsets.ISO_8859_1);
        for (String prefix : HTTP_PREFIXES) {
            if (head.startsWith(prefix)) return true;
        }
        return false;
    }

    private static String extractHttpSummary(byte[] payload) {
        if (payload == null || payload.length == 0) return null;
        String text = new String(payload, 0, Math.min(payload.length, 512), StandardCharsets.ISO_8859_1);
        int crlf = text.indexOf("\r\n");
        String firstLine = (crlf > 0 ? text.substring(0, crlf) : text).trim();
        boolean validStart = false;
        for (String prefix : HTTP_PREFIXES) {
            if (firstLine.startsWith(prefix)) {
                validStart = true;
                break;
            }
        }
        if (!validStart) return null;
        String host = "";
        for (String line : text.split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("host:")) {
                host = " [" + line.substring(5).trim() + "]";
                break;
            }
        }
        return firstLine + host;
    }

    /** Giải mã tên miền truy vấn QNAME từ gói tin DNS wire-format (RFC 1035). */
    static String parseDnsSummary(byte[] payload, int startOffset) {
        if (payload == null || payload.length < startOffset + 12) return null;
        int flags = u16(payload, startOffset + 2);
        boolean isResponse = (flags & 0x8000) != 0;
        int qdCount = u16(payload, startOffset + 4);
        int anCount = u16(payload, startOffset + 6);
        if (qdCount == 0) {
            return isResponse ? "DNS Response (answers=" + anCount + ")" : "DNS Query";
        }
        StringBuilder name = new StringBuilder();
        int idx = startOffset + 12;
        int safety = 0;
        while (idx < payload.length && safety++ < 64) {
            int len = payload[idx++] & 0xFF;
            if (len == 0) break;
            if ((len & 0xC0) == 0xC0) break; // Con trỏ nén tên miền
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

    private static String formatPcap4jTcpFlags(TcpPacket.TcpHeader h) {
        List<String> flags = new ArrayList<>();
        if (h.getSyn()) flags.add("SYN");
        if (h.getAck()) flags.add("ACK");
        if (h.getPsh()) flags.add("PSH");
        if (h.getFin()) flags.add("FIN");
        if (h.getRst()) flags.add("RST");
        return flags.isEmpty() ? "" : "[" + String.join(",", flags) + "]";
    }

    private static String formatRawTcpFlags(int flagsByte) {
        List<String> flags = new ArrayList<>();
        if ((flagsByte & 0x02) != 0) flags.add("SYN");
        if ((flagsByte & 0x10) != 0) flags.add("ACK");
        if ((flagsByte & 0x08) != 0) flags.add("PSH");
        if ((flagsByte & 0x01) != 0) flags.add("FIN");
        if ((flagsByte & 0x04) != 0) flags.add("RST");
        return flags.isEmpty() ? "" : "[" + String.join(",", flags) + "]";
    }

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

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static byte[] slice(byte[] src, int offset, int len) {
        byte[] copy = new byte[len];
        System.arraycopy(src, offset, copy, 0, len);
        return copy;
    }
}
