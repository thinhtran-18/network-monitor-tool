package com.nhom5.netmonitor.central;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.nhom5.netmonitor.alert.AlertEvent;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Bộ xuất báo cáo tổng hợp định dạng Excel ({@code .xlsx} bằng Apache POI)
 * và PDF ({@code .pdf} bằng OpenPDF hỗ trợ font Unicode tiếng Việt) cho toàn bộ hệ thống giám sát tập trung.
 */
public final class ReportExporter {
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private static final String[] WINDOWS_UNICODE_FONTS = {
            "C:\\Windows\\Fonts\\arial.ttf",
            "C:\\Windows\\Fonts\\segoeui.ttf",
            "C:\\Windows\\Fonts\\tahoma.ttf",
            "C:\\Windows\\Fonts\\times.ttf"
    };

    private ReportExporter() { }

    /** Xuất báo cáo Excel (.xlsx) gồm 3 sheet: Tổng quan máy, Lịch sử băng thông và Cảnh báo bất thường. */
    public static void exportExcel(Path target, List<AgentStatus> agents,
                                   List<AgentStatus.MetricRecord> history,
                                   List<AlertEvent> alerts) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        try (OutputStream out = Files.newOutputStream(target)) {
            writeExcel(out, agents, history, alerts);
        }
    }

    /** Tạo nội dung nhị phân của tệp Excel (.xlsx) để phục vụ tải xuống trực tiếp từ Web Dashboard. */
    public static byte[] exportExcelToBytes(List<AgentStatus> agents,
                                            List<AgentStatus.MetricRecord> history,
                                            List<AlertEvent> alerts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeExcel(out, agents, history, alerts);
        return out.toByteArray();
    }

    private static void writeExcel(OutputStream out, List<AgentStatus> agents,
                                   List<AgentStatus.MetricRecord> history,
                                   List<AlertEvent> alerts) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            CellStyle headerStyle = wb.createCellStyle();
            headerStyle.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setBorderBottom(BorderStyle.THIN);
            XSSFFont headerFont = wb.createFont();
            headerFont.setBold(true);
            headerFont.setColor(IndexedColors.WHITE.getIndex());
            headerStyle.setFont(headerFont);

            CellStyle numberStyle = wb.createCellStyle();
            numberStyle.setDataFormat(wb.createDataFormat().getFormat("0.000"));

            // Sheet 1: Tổng quan các máy đang giám sát
            Sheet s1 = wb.createSheet("Tong quan cac may");
            String[] h1 = {"Mã máy (Agent ID)", "Tên hiển thị", "Địa chỉ kết nối", "Card mạng",
                    "Download (MB/s)", "Upload (MB/s)", "% Băng thông", "Số mẫu", "Trạng thái", "Cập nhật cuối"};
            createHeaderRow(s1, h1, headerStyle);
            int r = 1;
            for (AgentStatus a : safe(agents)) {
                Row row = s1.createRow(r++);
                row.createCell(0).setCellValue(a.agentId());
                row.createCell(1).setCellValue(a.displayName());
                row.createCell(2).setCellValue(a.peerAddress());
                row.createCell(3).setCellValue(a.interfaceId());
                setNumber(row.createCell(4), a.recvBytesPerSec() / 1_000_000.0, numberStyle);
                setNumber(row.createCell(5), a.sentBytesPerSec() / 1_000_000.0, numberStyle);
                row.createCell(6).setCellValue(a.usagePercent() < 0
                        ? "N/A" : String.format(Locale.ROOT, "%.2f%%", a.usagePercent()));
                row.createCell(7).setCellValue(a.sampleCount());
                row.createCell(8).setCellValue(a.online() ? "Trực tuyến" : "Ngoại tuyến");
                row.createCell(9).setCellValue(formatTime(a.lastSeenMillis()));
            }
            autoSize(s1, h1.length);

            // Sheet 2: Lịch sử băng thông
            Sheet s2 = wb.createSheet("Lich su bang thong");
            String[] h2 = {"Thời gian", "Mã máy", "Card mạng", "Download (MB/s)", "Upload (MB/s)", "% Băng thông"};
            createHeaderRow(s2, h2, headerStyle);
            r = 1;
            for (AgentStatus.MetricRecord m : safe(history)) {
                Row row = s2.createRow(r++);
                row.createCell(0).setCellValue(formatTime(m.timestampMillis()));
                row.createCell(1).setCellValue(m.agentId());
                row.createCell(2).setCellValue(m.interfaceId());
                setNumber(row.createCell(3), m.recvBytesPerSec() / 1_000_000.0, numberStyle);
                setNumber(row.createCell(4), m.sentBytesPerSec() / 1_000_000.0, numberStyle);
                row.createCell(5).setCellValue(m.usagePercent() < 0
                        ? "N/A" : String.format(Locale.ROOT, "%.2f%%", m.usagePercent()));
            }
            autoSize(s2, h2.length);

            // Sheet 3: Cảnh báo bất thường
            Sheet s3 = wb.createSheet("Canh bao bat thuong");
            String[] h3 = {"Thời gian", "Mức độ", "Phân loại", "IP / Nguồn", "Tiêu đề", "Chi tiết"};
            createHeaderRow(s3, h3, headerStyle);
            r = 1;
            for (AlertEvent e : safe(alerts)) {
                Row row = s3.createRow(r++);
                row.createCell(0).setCellValue(formatTime(e.timestampMillis()));
                row.createCell(1).setCellValue(e.severity().label());
                row.createCell(2).setCellValue(e.category().label());
                row.createCell(3).setCellValue(e.sourceIp());
                row.createCell(4).setCellValue(e.title());
                row.createCell(5).setCellValue(e.message());
            }
            autoSize(s3, h3.length);

            wb.write(out);
        }
    }

    /** Xuất báo cáo PDF (.pdf) chuyên nghiệp có bảng trạng thái máy và danh sách cảnh báo. */
    public static void exportPdf(Path target, List<AgentStatus> agents,
                                 List<AgentStatus.MetricRecord> history,
                                 List<AlertEvent> alerts) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        try (OutputStream out = Files.newOutputStream(target)) {
            writePdf(out, agents, history, alerts);
        }
    }

    /** Tạo nội dung nhị phân của tệp PDF (.pdf) để phục vụ tải xuống trực tiếp từ Web Dashboard. */
    public static byte[] exportPdfToBytes(List<AgentStatus> agents,
                                          List<AgentStatus.MetricRecord> history,
                                          List<AlertEvent> alerts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writePdf(out, agents, history, alerts);
        return out.toByteArray();
    }

    private static void writePdf(OutputStream out, List<AgentStatus> agents,
                                 List<AgentStatus.MetricRecord> history,
                                 List<AlertEvent> alerts) throws IOException {
        BaseFont baseFont = loadUnicodeFont();
        Font titleFont = new Font(baseFont, 16, Font.BOLD, new Color(23, 55, 94));
        Font subFont = new Font(baseFont, 10, Font.NORMAL, Color.DARK_GRAY);
        Font h2Font = new Font(baseFont, 12, Font.BOLD, new Color(23, 55, 94));
        Font thFont = new Font(baseFont, 9, Font.BOLD, Color.WHITE);
        Font tdFont = new Font(baseFont, 9, Font.NORMAL, Color.BLACK);

        Document doc = new Document(PageSize.A4.rotate(), 32, 32, 32, 32);
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();

            Paragraph title = new Paragraph("BÁO CÁO GIÁM SÁT MẠNG TẬP TRUNG — NETWORK MONITOR TOOL", titleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            title.setSpacingAfter(4);
            doc.add(title);

            long onlineCount = safe(agents).stream().filter(AgentStatus::online).count();
            Paragraph meta = new Paragraph(String.format(Locale.ROOT,
                    "Thời điểm xuất: %s  |  Tổng số máy: %d (Trực tuyến: %d)  |  Mẫu lịch sử: %d  |  Cảnh báo: %d",
                    TIME_FMT.format(Instant.now()), safe(agents).size(), onlineCount,
                    safe(history).size(), safe(alerts).size()), subFont);
            meta.setAlignment(Element.ALIGN_CENTER);
            meta.setSpacingAfter(14);
            doc.add(meta);

            // Phần 1: Bảng trạng thái các máy
            Paragraph sec1 = new Paragraph("1. Trạng thái các máy đang giám sát", h2Font);
            sec1.setSpacingAfter(6);
            doc.add(sec1);

            PdfPTable tAgents = new PdfPTable(new float[]{1.4f, 1.5f, 1.6f, 1.4f, 1.0f, 1.0f, 0.9f, 1.1f});
            tAgents.setWidthPercentage(100);
            tAgents.setSpacingAfter(14);
            addPdfHeaders(tAgents, new String[]{"Agent ID", "Tên máy", "Địa chỉ", "Card mạng",
                    "Down (MB/s)", "Up (MB/s)", "Trạng thái", "Cập nhật"}, thFont);
            if (safe(agents).isEmpty()) {
                addEmptyRow(tAgents, 8, "Chưa có dữ liệu máy nào được ghi nhận.", tdFont);
            } else {
                for (AgentStatus a : agents) {
                    addPdfRow(tAgents, new String[]{
                            a.agentId(),
                            a.displayName(),
                            a.peerAddress(),
                            a.interfaceId(),
                            String.format(Locale.ROOT, "%.3f", a.recvBytesPerSec() / 1_000_000.0),
                            String.format(Locale.ROOT, "%.3f", a.sentBytesPerSec() / 1_000_000.0),
                            a.online() ? "Trực tuyến" : "Ngoại tuyến",
                            formatTime(a.lastSeenMillis())
                    }, tdFont);
                }
            }
            doc.add(tAgents);

            // Phần 2: Bảng cảnh báo bất thường gần đây
            Paragraph sec2 = new Paragraph("2. Nhật ký cảnh báo và phát hiện bất thường gần đây", h2Font);
            sec2.setSpacingAfter(6);
            doc.add(sec2);

            PdfPTable tAlerts = new PdfPTable(new float[]{1.3f, 0.9f, 1.4f, 1.3f, 2.0f, 3.1f});
            tAlerts.setWidthPercentage(100);
            tAlerts.setSpacingAfter(14);
            addPdfHeaders(tAlerts, new String[]{"Thời gian", "Mức độ", "Phân loại", "IP / Nguồn", "Tiêu đề", "Chi tiết"}, thFont);
            List<AlertEvent> recentAlerts = safe(alerts).stream().limit(40).toList();
            if (recentAlerts.isEmpty()) {
                addEmptyRow(tAlerts, 6, "Không có cảnh báo bất thường nào được ghi nhận.", tdFont);
            } else {
                for (AlertEvent e : recentAlerts) {
                    addPdfRow(tAlerts, new String[]{
                            formatTime(e.timestampMillis()),
                            e.severity().label(),
                            e.category().label(),
                            e.sourceIp(),
                            e.title(),
                            e.message()
                    }, tdFont);
                }
            }
            doc.add(tAlerts);

            // Phần 3: Tóm tắt lịch sử gần nhất (tối đa 30 mẫu mới nhất để giữ PDF gọn đẹp)
            Paragraph sec3 = new Paragraph("3. Mẫu lịch sử băng thông gần nhất (tối đa 30 bản ghi cuối)", h2Font);
            sec3.setSpacingAfter(6);
            doc.add(sec3);

            PdfPTable tHist = new PdfPTable(new float[]{1.6f, 1.6f, 1.8f, 1.2f, 1.2f, 1.0f});
            tHist.setWidthPercentage(100);
            addPdfHeaders(tHist, new String[]{"Thời gian", "Mã máy", "Card mạng", "Download (MB/s)", "Upload (MB/s)", "% Băng thông"}, thFont);
            List<AgentStatus.MetricRecord> allHistory = safe(history);
            int startIdx = Math.max(0, allHistory.size() - 30);
            if (allHistory.isEmpty()) {
                addEmptyRow(tHist, 6, "Chưa có mẫu lịch sử băng thông.", tdFont);
            } else {
                for (int i = allHistory.size() - 1; i >= startIdx; i--) {
                    AgentStatus.MetricRecord m = allHistory.get(i);
                    addPdfRow(tHist, new String[]{
                            formatTime(m.timestampMillis()),
                            m.agentId(),
                            m.interfaceId(),
                            String.format(Locale.ROOT, "%.3f", m.recvBytesPerSec() / 1_000_000.0),
                            String.format(Locale.ROOT, "%.3f", m.sentBytesPerSec() / 1_000_000.0),
                            m.usagePercent() < 0 ? "N/A" : String.format(Locale.ROOT, "%.2f%%", m.usagePercent())
                    }, tdFont);
                }
            }
            doc.add(tHist);

            doc.close();
        } catch (DocumentException ex) {
            throw new IOException("Lỗi tạo tệp PDF: " + ex.getMessage(), ex);
        }
    }

    private static BaseFont loadUnicodeFont() throws IOException {
        for (String fontPath : WINDOWS_UNICODE_FONTS) {
            if (Files.exists(Path.of(fontPath))) {
                try {
                    return BaseFont.createFont(fontPath, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
                } catch (DocumentException | IOException ignored) {
                }
            }
        }
        try {
            return BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
        } catch (DocumentException ex) {
            throw new IOException("Không thể nạp font PDF", ex);
        }
    }

    private static void createHeaderRow(Sheet sheet, String[] headers, CellStyle style) {
        Row row = sheet.createRow(0);
        for (int i = 0; i < headers.length; i++) {
            Cell c = row.createCell(i);
            c.setCellValue(headers[i]);
            c.setCellStyle(style);
        }
    }

    private static void setNumber(Cell cell, double value, CellStyle style) {
        cell.setCellValue(value);
        cell.setCellStyle(style);
    }

    private static void autoSize(Sheet sheet, int cols) {
        for (int i = 0; i < cols; i++) {
            sheet.autoSizeColumn(i);
            int width = sheet.getColumnWidth(i);
            sheet.setColumnWidth(i, Math.min(14_000, width + 512));
        }
    }

    private static void addPdfHeaders(PdfPTable table, String[] headers, Font font) {
        Color bg = new Color(23, 55, 94);
        for (String h : headers) {
            PdfPCell cell = new PdfPCell(new Phrase(h, font));
            cell.setBackgroundColor(bg);
            cell.setPadding(6);
            cell.setHorizontalAlignment(Element.ALIGN_LEFT);
            table.addCell(cell);
        }
        table.setHeaderRows(1);
    }

    private static void addPdfRow(PdfPTable table, String[] values, Font font) {
        for (String v : values) {
            PdfPCell cell = new PdfPCell(new Phrase(v == null ? "" : v, font));
            cell.setPadding(5);
            table.addCell(cell);
        }
    }

    private static void addEmptyRow(PdfPTable table, int colSpan, String message, Font font) {
        PdfPCell cell = new PdfPCell(new Phrase(message, font));
        cell.setColspan(colSpan);
        cell.setPadding(8);
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        table.addCell(cell);
    }

    private static String formatTime(long epochMillis) {
        return epochMillis <= 0 ? "--" : TIME_FMT.format(Instant.ofEpochMilli(epochMillis));
    }

    private static <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
