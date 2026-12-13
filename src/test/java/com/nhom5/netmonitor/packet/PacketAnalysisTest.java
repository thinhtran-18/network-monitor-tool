package com.nhom5.netmonitor.packet;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm thử đơn vị cho Hướng cải tiến 3: phân tích giao thức TCP/UDP/HTTP/DNS, thống kê IP đích, GeoIP và đọc .pcap. */
class PacketAnalysisTest {

    @Test
    void parsesHttpDnsTcpUdpFramesAndResolvesCountries() {
        try (GeoIpLookup geo = new GeoIpLookup()) {
            assertEquals("Localhost (Loopback)", geo.lookupCountry("127.0.0.1"));
            assertEquals("LAN (Mạng nội bộ)", geo.lookupCountry("192.168.1.10"));
            assertTrue(geo.lookupCountry("8.8.8.8").contains("US"));
            assertTrue(geo.lookupCountry("113.160.10.25").contains("VN"));

            byte[] httpFrame = PacketCaptureService.buildSampleHttpFrame(
                    "192.168.1.25", 51234, "113.160.10.25", 80, "vnpt.vn");
            CapturedPacket http = ProtocolAnalyzer.analyzeRawEthernet(1, 1000L, httpFrame, geo);
            assertNotNull(http);
            assertEquals("HTTP", http.protocol());
            assertEquals("TCP", http.transport());
            assertTrue(http.summary().contains("GET /index.html"));
            assertTrue(http.summary().contains("vnpt.vn"));
            assertTrue(http.destCountry().contains("VN"));
            assertTrue(http.detailText().contains("Hex / ASCII Dump"));

            byte[] dnsFrame = PacketCaptureService.buildSampleDnsFrame(
                    "192.168.1.25", 53000, "8.8.8.8", "github.com");
            CapturedPacket dns = ProtocolAnalyzer.analyzeRawEthernet(2, 2000L, dnsFrame, geo);
            assertNotNull(dns);
            assertEquals("DNS", dns.protocol());
            assertEquals("UDP", dns.transport());
            assertTrue(dns.summary().contains("DNS Query: github.com"));
            assertTrue(dns.destCountry().contains("US"));

            byte[] tcpFrame = PacketCaptureService.buildSampleTcpFrame(
                    "192.168.1.25", 54000, "140.82.112.4", 443, 512);
            CapturedPacket https = ProtocolAnalyzer.analyzeRawEthernet(3, 3000L, tcpFrame, geo);
            assertNotNull(https);
            assertEquals("HTTPS", https.protocol());
            assertEquals("TCP", https.transport());
            assertEquals(443, https.destPort());
        }
    }

    @Test
    void importsStandardPcapFileAndAggregatesProtocolAndDestIpStats(@TempDir Path tempDir) throws Exception {
        Path pcap = tempDir.resolve("sample.pcap");
        byte[] f1 = PacketCaptureService.buildSampleHttpFrame("192.168.1.25", 50001, "113.160.10.25", 80, "vnpt.vn");
        byte[] f2 = PacketCaptureService.buildSampleDnsFrame("192.168.1.25", 50002, "8.8.8.8", "google.com");
        byte[] f3 = PacketCaptureService.buildSampleUdpFrame("192.168.1.25", 50003, "1.1.1.1", 12345, 400);
        byte[] f4 = PacketCaptureService.buildSampleTcpFrame("192.168.1.25", 50004, "192.168.1.10", 5000, 600);
        Files.write(pcap, buildMinimalLibpcap(List.of(f1, f2, f3, f4)));

        try (PacketCaptureService service = new PacketCaptureService()) {
            int imported = service.importPcapFile(pcap);
            assertEquals(4, imported);
            assertEquals(4, service.stats().totalPackets());
            assertEquals(f1.length + f2.length + f3.length + f4.length, service.stats().totalBytes());

            List<PacketStatsTracker.ProtocolStat> protos = service.stats().protocolStats();
            assertEquals(4, protos.size());
            assertTrue(protos.stream().anyMatch(p -> "HTTP".equals(p.protocol())));
            assertTrue(protos.stream().anyMatch(p -> "DNS".equals(p.protocol())));
            assertTrue(protos.stream().anyMatch(p -> "UDP".equals(p.protocol())));
            assertTrue(protos.stream().anyMatch(p -> "TCP".equals(p.protocol())));

            List<PacketStatsTracker.DestIpStat> topIps = service.stats().topDestIps(10);
            assertEquals(4, topIps.size());
            // Gói TCP 600B payload lớn nhất phải đứng đầu bảng xếp hạng theo byte
            assertEquals("192.168.1.10", topIps.get(0).destIp());
        }
    }

    private static byte[] buildMinimalLibpcap(List<byte[]> frames) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Libpcap global header (little-endian magic 0xA1B2C3D4 -> bytes D4 C3 B2 A1)
        ByteBuffer gh = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        gh.putInt(0xA1B2C3D4);
        gh.putShort((short) 2);
        gh.putShort((short) 4);
        gh.putInt(0);
        gh.putInt(0);
        gh.putInt(65535);
        gh.putInt(1); // LINKTYPE_ETHERNET
        out.writeBytes(gh.array());

        int sec = 1_700_000_000;
        for (byte[] frame : frames) {
            ByteBuffer ph = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            ph.putInt(sec++);
            ph.putInt(0);
            ph.putInt(frame.length);
            ph.putInt(frame.length);
            out.writeBytes(ph.array());
            out.writeBytes(frame);
        }
        return out.toByteArray();
    }
}
