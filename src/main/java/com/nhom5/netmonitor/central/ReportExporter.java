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
 * Bộ xuất báo cáo tổng hợp định dạng Excel ({@code .xlsx} dùng thư viện Apache POI)
 * và PDF ({@code .pdf} dùng thư viện OpenPDF với font Unicode tiếng Việt) cho hệ thống giám sát tập trung.
 * <p>
 * <b>Luồng dữ liệu:</b> Nhận danh sách trạng thái máy ({@link AgentStatus}), lịch sử băng thông
 * ({@link AgentStatus.MetricRecord}) và nhật ký cảnh báo ({@link AlertEvent}) từ {@link CentralDatabase},
 * sau đó ghi trực tiếp ra tệp trên đĩa (khi xuất từ giao diện Desktop) hoặc ra mảng {@code byte[]}
 * để {@link WebDashboardServer} stream trực tiếp cho trình duyệt tải xuống.
 */
public final class ReportExporter {
    private static final double BYTES_PER_MB = 1_000_000.0;
    private static final int MAX_EXCEL_COL_WIDTH = 14_000;
    private static final int PDF_ALERT_LIMIT = 40;
    private static final int PDF_HISTORY_LIMIT = 30;
    private static final Color PDF_BRAND_COLOR = new Color(23, 55, 94);

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    /** Danh sách đường dẫn font hệ thống Windows hỗ trợ đầy đủ bảng mã tiếng Việt Unicode. */
    private static final String[] WINDOWS_UNICODE_FONTS = {
            "C:\\Windows\\Fonts\\arial.ttf",
            "C:\\Windows\\Fonts\\segoeui.ttf",
            "C:\\Windows\\Fonts\\tahoma.ttf",
            "C:\\Windows\\Fonts\\times.ttf"
    };

    private ReportExporter() { }

    /**
     * Xuất báo cáo Excel ({@code .xlsx}) ra tệp tại {@code target}, gồm 3 sheet:
     * Tổng quan các máy, Lịch sử băng thông và Cảnh báo bất thường.
     */
    public static void exportExcel(Path target, List<AgentStatus> agents,
                                   List<AgentStatus.MetricRecord> history,
                                   List<AlertEvent> alerts) throws IOException {
        ensureParentDirectory(target);
        try (OutputStream out = Files.newOutputStream(target)) {
            writeExcel(out, agents, history, alerts);
        }
    }

    /**
     * Tạo nội dung nhị phân của tệp Excel ({@code .xlsx}) trong bộ nhớ
     * để phục vụ tải xuống trực tiếp qua API HTTP của {@link WebDashboardServer}.
     */
    public static byte[] exportExcelToBytes(List<AgentStatus> agents,
                                            List<AgentStatus.MetricRecord> history,
                                            List<AlertEvent> alerts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeExcel(out, agents, history, alerts);
        return out.toByteArray();
    }

    /** Xây dựng workbook Apache POI gồm 3 sheet dữ liệu, áp dụng style tiêu đề và tự căn chỉnh độ rộng cột. */
    private static void writeExcel(OutputStream out, List<AgentStatus> agents,
                                   List<AgentStatus.MetricRecord> history,
                                   List<AlertEvent> alerts) throws IOException {
        List<AgentStatus> safeAgents = safe(agents);
        List<AgentStatus.MetricRecord> safeHistory = safe(history);
        List<AlertEvent> safeAlerts = safe(alerts);

        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            CellStyle headerStyle = createHeaderStyle(wb);
            CellStyle numberStyle = createNumberStyle(wb);

            // Sheet 1: Tổng quan trạng thái tức thời của tất cả máy/Agent
            Sheet s1 = wb.createSheet("Tong quan cac may");
            String[] h1 = {"Mã máy (Agent ID)", "Tên hiển thị", "Địa chỉ kết nối", "Card mạng",
                    "Download (MB/s)", "Upload (MB/s)", "% Băng thông", "Số mẫu", "Trạng thái", "Cập nhật cuối"};
            createHeaderRow(s1, h1, headerStyle);
            int r = 1;
            for (AgentStatus a : safeAgents) {
                Row row = s1.createRow(r++);
                row.createCell(0).setCellValue(a.agentId());
                row.createCell(1).setCellValue(a.displayName());
                row.createCell(2).setCellValue(a.peerAddress());
                row.createCell(3).setCellValue(a.interfaceId());
                setNumber(row.createCell(4), toMBps(a.recvBytesPerSec()), numberStyle);
                setNumber(row.createCell(5), toMBps(a.sentBytesPerSec()), numberStyle);
                row.createCell(6).setCellValue(formatUsagePercent(a.usagePercent()));
                row.createCell(7).setCellValue(a.sampleCount());
                row.createCell(8).setCellValue(a.online() ? "Trực tuyến" : "Ngoại tuyến");
                row.createCell(9).setCellValue(formatTime(a.lastSeenMillis()));
            }
            autoSize(s1, h1.length);

            // Sheet 2: Chuỗi mẫu lịch sử băng thông thu thập được theo thời gian
            Sheet s2 = wb.createSheet("Lich su bang thong");
            String[] h2 = {"Thời gian", "Mã máy", "Card mạng", "Download (MB/s)", "Upload (MB/s)", "% Băng thông"};
            createHeaderRow(s2, h2, headerStyle);
            r = 1;
            for (AgentStatus.MetricRecord m : safeHistory) {
                Row row = s2.createRow(r++);
                row.createCell(0).setCellValue(formatTime(m.timestampMillis()));
                row.createCell(1).setCellValue(m.agentId());
                row.createCell(2).setCellValue(m.interfaceId());
                setNumber(row.createCell(3), toMBps(m.recvBytesPerSec()), numberStyle);
                setNumber(row.createCell(4), toMBps(m.sentBytesPerSec()), numberStyle);
                row.createCell(5).setCellValue(formatUsagePercent(m.usagePercent()));
            }
            autoSize(s2, h2.length);

            // Sheet 3: Nhật ký cảnh báo và phát hiện bất thường mạng
            Sheet s3 = wb.createSheet("Canh bao bat thuong");
            String[] h3 = {"Thời gian", "Mức độ", "Phân loại", "IP / Nguồn", "Tiêu đề", "Chi tiết"};
            createHeaderRow(s3, h3, headerStyle);
            r = 1;
            for (AlertEvent e : safeAlerts) {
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

    /**
     * Xuất báo cáo PDF ({@code .pdf}) khổ A4 ngang ra tệp tại {@code target},
     * trình bày 3 bảng: Trạng thái máy, Nhật ký cảnh báo và Mẫu lịch sử gần nhất.
     */
    public static void exportPdf(Path target, List<AgentStatus> agents,
                                 List<AgentStatus.MetricRecord> history,
                                 List<AlertEvent> alerts) throws IOException {
        ensureParentDirectory(target);
        try (OutputStream out = Files.newOutputStream(target)) {
            writePdf(out, agents, history, alerts);
        }
    }

    /**
     * Tạo nội dung nhị phân của tệp PDF ({@code .pdf}) trong bộ nhớ
     * để phục vụ tải xuống trực tiếp từ Web Dashboard.
     */
    public static byte[] exportPdfToBytes(List<AgentStatus> agents,
                                          List<AgentStatus.MetricRecord> history,
                                          List<AlertEvent> alerts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writePdf(out, agents, history, alerts);
        return out.toByteArray();
    }

    /** Khởi tạo tài liệu OpenPDF, nhúng font Unicode tiếng Việt và vẽ 3 bảng thống kê tổng hợp. */
    private static void writePdf(OutputStream out, List<AgentStatus> agents,
                                 List<AgentStatus.MetricRecord> history,
                                 List<AlertEvent> alerts) throws IOException {
        List<AgentStatus> safeAgents = safe(agents);
        List<AgentStatus.MetricRecord> safeHistory = safe(history);
        List<AlertEvent> safeAlerts = safe(alerts);

        BaseFont baseFont = loadUnicodeFont();
        Font titleFont = new Font(baseFont, 16, Font.BOLD, PDF_BRAND_COLOR);
        Font subFont = new Font(baseFont, 10, Font.NORMAL, Color.DARK_GRAY);
        Font h2Font = new Font(baseFont, 12, Font.BOLD, PDF_BRAND_COLOR);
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

            long onlineCount = safeAgents.stream().filter(AgentStatus::online).count();
            Paragraph meta = new Paragraph(String.format(Locale.ROOT,
                    "Thời điểm xuất: %s  |  Tổng số máy: %d (Trực tuyến: %d)  |  Mẫu lịch sử: %d  |  Cảnh báo: %d",
                    TIME_FMT.format(Instant.now()), safeAgents.size(), onlineCount,
                    safeHistory.size(), safeAlerts.size()), subFont);
            meta.setAlignment(Element.ALIGN_CENTER);
            meta.setSpacingAfter(14);
            doc.add(meta);

            // Phần 1: Bảng trạng thái các máy đang giám sát
            addSectionTitle(doc, "1. Trạng thái các máy đang giám sát", h2Font);
            PdfPTable tAgents = createStyledTable(
                    new float[]{1.4f, 1.5f, 1.6f, 1.4f, 1.0f, 1.0f, 0.9f, 1.1f},
                    new String[]{"Agent ID", "Tên máy", "Địa chỉ", "Card mạng",
                            "Down (MB/s)", "Up (MB/s)", "Trạng thái", "Cập nhật"},
                    thFont, 14f);
            if (safeAgents.isEmpty()) {
                addEmptyRow(tAgents, 8, "Chưa có dữ liệu máy nào được ghi nhận.", tdFont);
            } else {
                for (AgentStatus a : safeAgents) {
                    addPdfRow(tAgents, new String[]{
                            a.agentId(),
                            a.displayName(),
                            a.peerAddress(),
                            a.interfaceId(),
                            formatMBps(a.recvBytesPerSec()),
                            formatMBps(a.sentBytesPerSec()),
                            a.online() ? "Trực tuyến" : "Ngoại tuyến",
                            formatTime(a.lastSeenMillis())
                    }, tdFont);
                }
            }
            doc.add(tAgents);

            // Phần 2: Bảng cảnh báo bất thường (giới hạn 40 cảnh báo gần nhất để trang PDF gọn)
            addSectionTitle(doc, "2. Nhật ký cảnh báo và phát hiện bất thường gần đây", h2Font);
            PdfPTable tAlerts = createStyledTable(
                    new float[]{1.3f, 0.9f, 1.4f, 1.3f, 2.0f, 3.1f},
                    new String[]{"Thời gian", "Mức độ", "Phân loại", "IP / Nguồn", "Tiêu đề", "Chi tiết"},
                    thFont, 14f);
            List<AlertEvent> recentAlerts = safeAlerts.stream().limit(PDF_ALERT_LIMIT).toList();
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

            // Phần 3: Tóm tắt lịch sử gần nhất (lấy ngược tối đa 30 mẫu cuối để giữ PDF gọn nhẹ)
            addSectionTitle(doc, "3. Mẫu lịch sử băng thông gần nhất (tối đa 30 bản ghi cuối)", h2Font);
            PdfPTable tHist = createStyledTable(
                    new float[]{1.6f, 1.6f, 1.8f, 1.2f, 1.2f, 1.0f},
                    new String[]{"Thời gian", "Mã máy", "Card mạng", "Download (MB/s)", "Upload (MB/s)", "% Băng thông"},
                    thFont, 0f);
            int startIdx = Math.max(0, safeHistory.size() - PDF_HISTORY_LIMIT);
            if (safeHistory.isEmpty()) {
                addEmptyRow(tHist, 6, "Chưa có mẫu lịch sử băng thông.", tdFont);
            } else {
                for (int i = safeHistory.size() - 1; i >= startIdx; i--) {
                    AgentStatus.MetricRecord m = safeHistory.get(i);
                    addPdfRow(tHist, new String[]{
                            formatTime(m.timestampMillis()),
                            m.agentId(),
                            m.interfaceId(),
                            formatMBps(m.recvBytesPerSec()),
                            formatMBps(m.sentBytesPerSec()),
                            formatUsagePercent(m.usagePercent())
                    }, tdFont);
                }
            }
            doc.add(tHist);

            doc.close();
        } catch (DocumentException ex) {
            throw new IOException("Lỗi tạo tệp PDF: " + ex.getMessage(), ex);
        }
    }

    /**
     * Dò tìm và nhúng trực tiếp font TrueType của Windows ({@code IDENTITY_H}, {@code EMBEDDED})
     * để OpenPDF hiển thị chính xác chữ tiếng Việt có dấu; fallback về Helvetica nếu chạy ở môi trường thiếu font.
     */
    private static BaseFont loadUnicodeFont() throws IOException {
        for (String fontPath : WINDOWS_UNICODE_FONTS) {
            if (Files.exists(Path.of(fontPath))) {
                try {
                    return BaseFont.createFont(fontPath, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
                } catch (DocumentException | IOException ignored) {
                    // Thử font kế tiếp trong danh sách nếu tệp font bị lỗi hoặc không đọc được
                }
            }
        }
        try {
            return BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
        } catch (DocumentException ex) {
            throw new IOException("Không thể nạp font PDF", ex);
        }
    }

    private static void ensureParentDirectory(Path target) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
    }

    private static CellStyle createHeaderStyle(XSSFWorkbook wb) {
        CellStyle style = wb.createCellStyle();
        style.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setBorderBottom(BorderStyle.THIN);
        XSSFFont font = wb.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        style.setFont(font);
        return style;
    }

    private static CellStyle createNumberStyle(XSSFWorkbook wb) {
        CellStyle style = wb.createCellStyle();
        style.setDataFormat(wb.createDataFormat().getFormat("0.000"));
        return style;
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

    /** Tự động căn độ rộng từng cột Excel và cộng thêm khoảng đệm (giới hạn trần 14.000 đơn vị POI). */
    private static void autoSize(Sheet sheet, int cols) {
        for (int i = 0; i < cols; i++) {
            sheet.autoSizeColumn(i);
            int width = sheet.getColumnWidth(i);
            sheet.setColumnWidth(i, Math.min(MAX_EXCEL_COL_WIDTH, width + 512));
        }
    }

    private static void addSectionTitle(Document doc, String text, Font font) throws DocumentException {
        Paragraph sec = new Paragraph(text, font);
        sec.setSpacingAfter(6);
        doc.add(sec);
    }

    private static PdfPTable createStyledTable(float[] widths, String[] headers, Font thFont, float spacingAfter) {
        PdfPTable table = new PdfPTable(widths);
        table.setWidthPercentage(100);
        if (spacingAfter > 0f) {
            table.setSpacingAfter(spacingAfter);
        }
        for (String h : headers) {
            PdfPCell cell = new PdfPCell(new Phrase(h, thFont));
            cell.setBackgroundColor(PDF_BRAND_COLOR);
            cell.setPadding(6);
            cell.setHorizontalAlignment(Element.ALIGN_LEFT);
            table.addCell(cell);
        }
        table.setHeaderRows(1); // Lặp lại dòng tiêu đề nếu bảng tràn sang trang PDF mới
        return table;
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

    private static double toMBps(double bytesPerSec) {
        return bytesPerSec / BYTES_PER_MB;
    }

    private static String formatMBps(double bytesPerSec) {
        return String.format(Locale.ROOT, "%.3f", toMBps(bytesPerSec));
    }

    private static String formatUsagePercent(double usagePercent) {
        return usagePercent < 0 ? "N/A" : String.format(Locale.ROOT, "%.2f%%", usagePercent);
    }

    private static String formatTime(long epochMillis) {
        return epochMillis <= 0 ? "--" : TIME_FMT.format(Instant.ofEpochMilli(epochMillis));
    }

    private static <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
