package com.nhom5.netmonitor.network;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Trình ghi nhật ký sự kiện Socket ra tệp CSV chuẩn UTF-8 (RFC 4180).
 *
 * <p>Hỗ trợ hai chế độ: ghi luồng từng sự kiện cho phiên đo mới (không ghi đè tệp cũ) và xuất
 * nhanh bản chụp (snapshot) từ giao diện người dùng qua {@link #export(Path, List)}.
 */
public final class SocketCsvLog implements AutoCloseable {
    /** Dòng tiêu đề 12 cột chuẩn cho mọi tệp nhật ký Socket CSV. */
    public static final String HEADER = "timestamp_utc,type,message,wire_or_payload_bytes,interface_id,recv_bytes_per_sec,sent_bytes_per_sec,transfer_id,payload_bytes,duration_nanos,megabytes_per_second,rtt_ms";

    private final BufferedWriter writer;
    private boolean closed;

    /**
     * Mở một tệp nhật ký CSV mới tại {@code path} (thư mục cha phải tồn tại).
     *
     * <p>Từ chối ghi đè nếu tệp đã tồn tại để bảo vệ dữ liệu thí nghiệm trước đó.
     *
     * @param path đường dẫn tệp CSV đích
     * @throws IOException nếu tệp đã tồn tại hoặc không thể khởi tạo luồng ghi
     */
    public SocketCsvLog(Path path) throws IOException {
        this(path, false);
    }

    private SocketCsvLog(Path path, boolean overwrite) throws IOException {
        // Khi ghi phiên đo mới (overwrite = false), dùng CREATE_NEW (thao tác nguyên tử ở mức OS):
        // nếu tệp đã tồn tại sẽ ném FileAlreadyExistsException ngay, tránh vô tình ghi đè log cũ.
        // Chỉ chế độ export() snapshot từ UI mới truyền overwrite = true sau khi người dùng xác nhận.
        writer = overwrite
                ? Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)
                : Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        try {
            writer.write(HEADER);
            writer.write("\r\n");
            // Đẩy dòng tiêu đề xuống đĩa ngay để tệp luôn có cấu trúc CSV hợp lệ dù chưa có sự kiện nào.
            writer.flush();
        } catch (IOException failure) {
            writer.close();
            throw failure;
        }
    }

    /**
     * Ghi một {@link SocketService.Event} thành một dòng CSV và đẩy bộ đệm (flush) ngay lập tức.
     *
     * <p>Việc flush từng sự kiện đảm bảo dữ liệu đo đã ghi vẫn còn nguyên vẹn ngay cả khi tiến trình
     * bị ngắt giữa chừng.
     *
     * @param event sự kiện mạng cần lưu vết
     * @throws IOException nếu nhật ký đã đóng hoặc gặp lỗi ghi tệp
     */
    public synchronized void append(SocketService.Event event) throws IOException {
        if (closed) throw new IOException("Nhật ký CSV đã đóng");
        SocketService.Metrics metrics = event.metrics();
        SocketService.TransferResult result = event.result();
        String[] cells = {
                Instant.ofEpochMilli(event.timestampMillis()).toString(),
                event.type(),
                event.message(),
                Long.toString(event.bytes()),
                metrics == null ? "" : metrics.interfaceId(),
                metrics == null ? "" : number(metrics.recvBytesPerSec()),
                metrics == null ? "" : number(metrics.sentBytesPerSec()),
                result == null ? "" : result.transferId(),
                result == null ? "" : Long.toString(result.payloadBytes()),
                result == null ? "" : Long.toString(result.durationNanos()),
                result == null ? "" : number(result.megabytesPerSecond()),
                // Phía server không đo RTT (đặt là -1), nên xuất ô trống thay vì giá trị âm.
                result == null || result.rttMillis() < 0 ? "" : number(result.rttMillis())
        };
        for (int i = 0; i < cells.length; i++) {
            if (i != 0) writer.write(',');
            writer.write(escape(cells[i]));
        }
        writer.write("\r\n");
        // Flush sau mỗi dòng vì BufferedWriter mặc định gom dữ liệu trong RAM; đẩy ngay xuống đĩa
        // giúp bảo toàn toàn bộ các mẫu đã đo nếu tiến trình bị Ctrl+C hoặc dừng đột ngột.
        writer.flush();
    }

    /**
     * Xuất toàn bộ danh sách sự kiện hiện có ra tệp CSV tại {@code path} (cho phép ghi đè khi người
     * dùng đã xác nhận đích xuất snapshot).
     *
     * @param path đường dẫn tệp CSV đích
     * @param snapshot danh sách sự kiện cần xuất
     * @throws IOException nếu không thể ghi tệp
     */
    public static void export(Path path, List<SocketService.Event> snapshot) throws IOException {
        try (SocketCsvLog csv = new SocketCsvLog(path, true)) {
            for (SocketService.Event event : snapshot) {
                csv.append(event);
            }
        }
    }

    /** Định dạng số thực theo {@link Locale#ROOT} để dấu thập phân luôn là {@code '.'}. */
    private static String number(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    /**
     * Thoát ký tự CSV theo chuẩn RFC 4180 và chống lỗi tiêm công thức (CSV Formula Injection).
     */
    private static String escape(String value) {
        if (value == null) return "\"\"";
        // Chống CSV Formula Injection: nếu mở tệp bằng Excel/LibreOffice Calc, ô bắt đầu bằng
        // =, +, -, @ (kể cả sau khoảng trắng đầu dòng như " =cmd|...") có thể bị hiểu là công thức.
        // Thêm tiền tố dấu nháy đơn (') ép bảng tính coi ô là văn bản thuần; sau đó bọc dấu ngoặc kép
        // và nhân đôi mọi dấu '"' bên trong theo đúng chuẩn RFC 4180.
        String stripped = value.stripLeading();
        if (!stripped.isEmpty() && "=+-@".indexOf(stripped.charAt(0)) >= 0) {
            value = "'" + value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /** Đóng luồng ghi CSV một cách an toàn (idempotent). */
    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            writer.close();
        }
    }
}
