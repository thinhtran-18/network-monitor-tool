package com.nhom5.netmonitor.monitor.connection;

import com.nhom5.netmonitor.core.ConnectionFilter;
import com.nhom5.netmonitor.core.ConnectionInfo;
import oshi.SystemInfo;
import oshi.software.os.InternetProtocolStats;
import oshi.software.os.OperatingSystem;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Đọc ảnh chụp danh sách kết nối TCP/UDP từ hệ điều hành (thông qua OSHI)
 * và hỗ trợ quét định kỳ trên một daemon thread nền.
 *
 * <p>Lớp cài đặt {@link AutoCloseable} để có thể đóng gọn executor khi dừng theo dõi
 * hoặc khi thoát ứng dụng.
 */
public final class ConnectionMonitor implements AutoCloseable {

    // Sắp xếp kết nối theo thứ tự cố định giúp bảng UI ổn định, dễ theo dõi giữa các lần làm mới
    private static final Comparator<ConnectionInfo> CONNECTION_ORDER =
            Comparator.comparing(ConnectionInfo::protocol)
                    .thenComparing(ConnectionInfo::localAddress)
                    .thenComparingInt(ConnectionInfo::localPort)
                    .thenComparing(ConnectionInfo::remoteAddress)
                    .thenComparingInt(ConnectionInfo::remotePort);

    private final OperatingSystem operatingSystem;
    private ScheduledExecutorService executor;

    /** Khởi tạo monitor sử dụng đối tượng {@link OperatingSystem} thật từ OSHI. */
    public ConnectionMonitor() {
        this(new SystemInfo().getOperatingSystem());
    }

    /** Constructor nội bộ (package-private) cho phép truyền {@link OperatingSystem} giả lập khi test. */
    ConnectionMonitor(OperatingSystem operatingSystem) {
        this.operatingSystem = Objects.requireNonNull(operatingSystem);
    }

    /**
     * Quét một lần toàn bộ các kết nối TCP/UDP hiện có trên hệ thống và lọc theo {@code filter}.
     *
     * @param filter bộ lọc theo địa chỉ IP và cổng
     * @return danh sách bất biến các kết nối thỏa mãn điều kiện, đã sắp xếp cố định
     */
    public List<ConnectionInfo> scan(ConnectionFilter filter) {
        Objects.requireNonNull(filter, "filter");
        // Gọi OSHI getInternetProtocolStats() để đọc bảng kết nối TCP/UDP từ nhân hệ điều hành (tương tự netstat -ano)
        InternetProtocolStats stats = operatingSystem.getInternetProtocolStats();
        List<ConnectionInfo> rows = new ArrayList<>();
        for (InternetProtocolStats.IPConnection connection : stats.getConnections()) {
            // Chuẩn hóa loại giao thức từ OSHI ("tcp4", "tcp6", "udp4", "udp6") sang chữ hoa
            String protocol = connection.getType().toUpperCase(Locale.ROOT);
            // TCP có vòng đời trạng thái (ESTABLISHED, LISTEN, TIME_WAIT...), còn UDP là giao thức
            // không kết nối (connectionless) nên không có state -> quy ước hiển thị "N/A"
            String state = protocol.startsWith("UDP")
                    ? "N/A" : connection.getState() == null ? "UNKNOWN" : connection.getState().name();
            ConnectionInfo row = new ConnectionInfo(protocol,
                    address(connection.getLocalAddress()), connection.getLocalPort(),
                    address(connection.getForeignAddress()), connection.getForeignPort(),
                    state, connection.getowningProcessId());
            if (filter.matches(row)) rows.add(row);
        }
        rows.sort(CONNECTION_ORDER);
        // Trả về danh sách bất biến (immutable snapshot) để an toàn khi truyền sang luồng UI
        return List.copyOf(rows);
    }

    /**
     * Bắt đầu quét kết nối định kỳ trên thread nền (bản rút gọn không truyền {@code errorListener}).
     * Lưu ý: {@code listener} được gọi trên thread nền, không phải EDT.
     */
    public synchronized void start(long intervalMillis, ConnectionFilter filter,
                                   Consumer<List<ConnectionInfo>> listener) {
        start(intervalMillis, filter, listener, null);
    }

    /**
     * Bắt đầu quét kết nối định kỳ trên một daemon thread nền với callback xử lý lỗi tùy chọn.
     * Lưu ý: cả {@code listener} và {@code errorListener} đều chạy trên thread nền.
     *
     * @param intervalMillis thời gian nghỉ giữa hai lần quét (tối thiểu 250 ms)
     * @param filter         bộ lọc kết nối áp dụng cho mỗi lần quét
     * @param listener       hàm nhận danh sách kết nối sau mỗi lần quét thành công
     * @param errorListener  hàm nhận ngoại lệ nếu quá trình quét gặp lỗi (có thể {@code null})
     */
    public synchronized void start(long intervalMillis, ConnectionFilter filter,
                                   Consumer<List<ConnectionInfo>> listener,
                                   Consumer<RuntimeException> errorListener) {
        if (intervalMillis < 250) throw new IllegalArgumentException("Interval must be at least 250 ms");
        Objects.requireNonNull(filter, "filter");
        Objects.requireNonNull(listener, "listener");
        if (executor != null && !executor.isShutdown()) throw new IllegalStateException("Monitor already started");

        // Tạo single-thread daemon executor để không giữ JVM sống nếu người dùng đóng ứng dụng
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "connection-monitor");
            thread.setDaemon(true);
            return thread;
        });

        // Dùng scheduleWithFixedDelay thay vì scheduleAtFixedRate:
        // nếu lần quét OS mất nhiều thời gian (máy có nhiều socket), scheduleAtFixedRate sẽ dồn lịch chạy
        // liên tiếp không nghỉ gây quá tải CPU; còn scheduleWithFixedDelay luôn chờ lần quét trước xong hẳn
        // rồi mới nghỉ đủ intervalMillis trước khi quét lượt tiếp theo.
        executor.scheduleWithFixedDelay(() -> {
            try {
                listener.accept(scan(filter));
            } catch (RuntimeException exception) {
                // Bắt RuntimeException để ScheduledExecutorService không tự hủy lịch chạy định kỳ khi gặp lỗi tạm thời
                if (errorListener != null) {
                    errorListener.accept(exception);
                } else {
                    System.err.println("Connection scan failed: " + exception.getMessage());
                }
            }
        }, 0, intervalMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * Dừng vòng lặp quét nền ngay lập tức; an toàn khi gọi nhiều lần (idempotent).
     */
    @Override
    public synchronized void close() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    /**
     * Chuyển mảng byte địa chỉ IP (4 byte IPv4 hoặc 16 byte IPv6) từ OSHI thành chuỗi IP dễ đọc.
     */
    private static String address(byte[] bytes) {
        // Mảng byte rỗng/null từ OSHI biểu thị socket lắng nghe mọi địa chỉ (wildcard) hoặc chưa kết nối
        if (bytes == null || bytes.length == 0) return "*";
        try {
            // InetAddress.getByAddress chuyển trực tiếp mảng byte thô (4 byte IPv4 hoặc 16 byte IPv6)
            // sang chuỗi IP dạng số bằng getHostAddress(), KHÔNG thực hiện truy vấn DNS ngược (tránh treo/chậm)
            return InetAddress.getByAddress(bytes).getHostAddress();
        } catch (UnknownHostException exception) {
            return "UNKNOWN";
        }
    }
}
