package com.nhom5.netmonitor.central;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nhom5.netmonitor.alert.AlertEvent;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm thử tích hợp cho Hướng cải tiến 1: SQLite đa máy, Web Dashboard HTTP và xuất Excel/PDF. */
class CentralHubTest {

    @Test
    void persistsMultiAgentMetricsAlertsAndBlacklistInSqlite(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("central-test.db");
        long now = System.currentTimeMillis();

        try (CentralDatabase db = new CentralDatabase(dbFile)) {
            // Ghi nhận 3 máy cùng lúc (2 máy đang online, 1 máy đã offline 60 giây trước)
            db.recordMetric("local", "PC-Leader", "127.0.0.1", "eth0", now - 2000, 1_500_000, 400_000, 15.2);
            db.recordMetric("local", "PC-Leader", "127.0.0.1", "eth0", now - 1000, 2_200_000, 500_000, 21.6);
            db.recordMetric("192.168.1.12", "Agent 192.168.1.12", "192.168.1.12", "wlan0", now - 1000, 800_000, 200_000, -1);
            db.recordMetric("192.168.1.99", "Agent Old", "192.168.1.99", "eth1", now - 60_000, 100_000, 50_000, -1);

            List<AgentStatus> agents = db.listAgents(now, 15_000L);
            assertEquals(3, agents.size());
            long onlineCount = agents.stream().filter(AgentStatus::online).count();
            assertEquals(2, onlineCount);

            List<AgentStatus.MetricRecord> localHistory = db.getHistory("local", now - 10_000L, 100);
            assertEquals(2, localHistory.size());
            assertTrue(localHistory.get(0).timestampMillis() <= localHistory.get(1).timestampMillis());

            // Kiểm tra lưu & xác nhận cảnh báo
            AlertEvent saved = db.recordAlert(new AlertEvent(0, now, AlertEvent.Severity.CRITICAL,
                    AlertEvent.Category.PORT_SCAN, "198.51.100.7", "Quét port", "12 cổng", false));
            assertTrue(saved.id() > 0);
            assertEquals(1, db.listAlerts(10).size());
            db.acknowledgeAllAlerts();
            assertTrue(db.listAlerts(10).get(0).acknowledged());

            // Kiểm tra danh sách IP đen bền vững
            db.saveBlacklistIp("203.0.113.5", "Test");
            assertEquals(Set.of("203.0.113.5"), db.loadBlacklistIps());
            db.removeBlacklistIp("203.0.113.5");
            assertTrue(db.loadBlacklistIps().isEmpty());
        }
    }

    @Test
    void exportsValidExcelAndPdfReports(@TempDir Path tempDir) throws Exception {
        long now = System.currentTimeMillis();
        List<AgentStatus> agents = List.of(
                new AgentStatus("local", "Máy Trạm 1", "127.0.0.1", "eth0", 2_500_000, 600_000, 24.8, now, 10, true));
        List<AgentStatus.MetricRecord> history = List.of(
                new AgentStatus.MetricRecord(1, "local", "eth0", now - 1000, 2_500_000, 600_000, 24.8));
        List<AlertEvent> alerts = List.of(
                new AlertEvent(1, now, AlertEvent.Severity.WARNING, AlertEvent.Category.BANDWIDTH_THRESHOLD,
                        "eth0", "Download cao", "Vượt ngưỡng 20 MB/s", false));

        // Xuất Excel và đọc ngược lại bằng Apache POI để kiểm chứng cấu trúc
        Path xlsxPath = tempDir.resolve("report.xlsx");
        ReportExporter.exportExcel(xlsxPath, agents, history, alerts);
        assertTrue(Files.size(xlsxPath) > 2000);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(Files.readAllBytes(xlsxPath)))) {
            assertEquals(3, wb.getNumberOfSheets());
            assertEquals("Máy Trạm 1", wb.getSheetAt(0).getRow(1).getCell(1).getStringCellValue());
            assertEquals("Download cao", wb.getSheetAt(2).getRow(1).getCell(4).getStringCellValue());
        }

        // Xuất PDF và kiểm chứng chữ ký đầu tệp %PDF-
        Path pdfPath = tempDir.resolve("report.pdf");
        ReportExporter.exportPdf(pdfPath, agents, history, alerts);
        byte[] pdfBytes = Files.readAllBytes(pdfPath);
        assertTrue(pdfBytes.length > 1000);
        assertEquals("%PDF-", new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII));
    }

    @Test
    void servesRealtimeWebDashboardJsonAndDownloads() throws Exception {
        long now = System.currentTimeMillis();
        try (CentralDatabase db = CentralDatabase.inMemory();
             WebDashboardServer web = new WebDashboardServer(db)) {
            db.recordMetric("agent-a", "Máy A", "192.168.1.10", "eth0", now, 3_000_000, 1_000_000, 32.0);
            db.recordMetric("agent-b", "Máy B", "192.168.1.11", "wlan0", now, 1_000_000, 500_000, 12.0);
            db.recordAlert(new AlertEvent(0, now, AlertEvent.Severity.CRITICAL,
                    AlertEvent.Category.BLACKLIST_IP, "10.0.0.99", "IP đen", "Phát hiện truy cập", false));

            int port = web.start(0);
            assertTrue(web.isRunning());
            HttpClient client = HttpClient.newHttpClient();

            // 1. Trang HTML Dashboard
            HttpResponse<String> htmlRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, htmlRes.statusCode());
            assertTrue(htmlRes.body().contains("NetMonitor"));

            // 2. API summary & agents
            HttpResponse<String> sumRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/summary")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, sumRes.statusCode());
            JsonObject sum = JsonParser.parseString(sumRes.body()).getAsJsonObject();
            assertEquals(2, sum.get("totalAgents").getAsInt());
            assertEquals(2, sum.get("onlineAgents").getAsInt());
            assertEquals(1, sum.get("unreadAlerts").getAsInt());

            HttpResponse<String> agRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/agents")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonArray agents = JsonParser.parseString(agRes.body()).getAsJsonArray();
            assertEquals(2, agents.size());

            // 3. Tải trực tiếp Excel & PDF từ Web Dashboard
            HttpResponse<byte[]> xlRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/export/excel")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, xlRes.statusCode());
            assertEquals('P', (char) xlRes.body()[0]);
            assertEquals('K', (char) xlRes.body()[1]);

            HttpResponse<byte[]> pdfRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/export/pdf")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, pdfRes.statusCode());
            assertEquals("%PDF-", new String(pdfRes.body(), 0, 5, StandardCharsets.US_ASCII));
        }
    }
}
