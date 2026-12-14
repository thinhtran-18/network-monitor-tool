package com.nhom5.netmonitor.central;

import com.nhom5.netmonitor.alert.AlertEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Kho lưu trữ tập trung sử dụng SQLite (thông qua SQLite JDBC) để lưu trạng thái nhiều máy/Agent,
 * chuỗi lịch sử băng thông theo thời gian, nhật ký cảnh báo bất thường và danh sách IP đen bền vững.
 * <p>
 * <b>Luồng dữ liệu:</b>
 * <ol>
 *   <li>Luồng lấy mẫu OSHI cục bộ và các luồng nhận gói tin TCP Socket từ Agent gọi {@link #recordMetric}
 *       và {@link #recordAlert} để ghi nhận số liệu vào SQLite.</li>
 *   <li>{@link WebDashboardServer} và {@link ReportExporter} truy vấn trạng thái máy ({@link #listAgents}),
 *       lịch sử băng thông ({@link #getHistory}) và cảnh báo ({@link #listAlerts}) để hiển thị lên trình duyệt
 *       hoặc xuất báo cáo Excel/PDF.</li>
 * </ol>
 * <p>
 * <b>Đồng bộ đa luồng:</b> Toàn bộ phương thức công khai truy cập DB đều được gắn {@code synchronized} trên
 * cùng một {@link Connection} JDBC kết hợp chế độ WAL (Write-Ahead Logging) của SQLite để đọc/ghi an toàn
 * giữa luồng OSHI, Socket Server và HTTP Dashboard.
 */
public final class CentralDatabase implements AutoCloseable {
    /** Ngưỡng mặc định (15 giây) để coi một máy/Agent là ngoại tuyến nếu không gửi mẫu mới. */
    public static final long DEFAULT_OFFLINE_THRESHOLD_MILLIS = 15_000L;

    /** Giới hạn số dòng tối đa giữ lại trong bảng {@code metric_history} nhằm tránh phình tệp SQLite. */
    private static final int MAX_HISTORY_ROWS = 20_000;

    /** Chu kỳ số lần ghi để kích hoạt cắt tỉa lịch sử cũ (mỗi 500 mẫu mới dọn 1 lần để giảm chi phí I/O). */
    private static final int PRUNE_INTERVAL_WRITES = 500;

    // Câu lệnh SQL định nghĩa sẵn dùng lại cho các thao tác ghi tần suất cao
    private static final String UPSERT_AGENT_SQL = """
            INSERT INTO agents(agent_id, display_name, peer_address, interface_id,
                               last_recv_bps, last_sent_bps, last_usage_pct, last_seen_ms, sample_count)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)
            ON CONFLICT(agent_id) DO UPDATE SET
                display_name = excluded.display_name,
                peer_address = excluded.peer_address,
                interface_id = excluded.interface_id,
                last_recv_bps = excluded.last_recv_bps,
                last_sent_bps = excluded.last_sent_bps,
                last_usage_pct = excluded.last_usage_pct,
                last_seen_ms = excluded.last_seen_ms,
                sample_count = agents.sample_count + 1
            """;

    private static final String INSERT_HISTORY_SQL = """
            INSERT INTO metric_history(agent_id, interface_id, timestamp_ms, recv_bps, sent_bps, usage_pct)
            VALUES (?, ?, ?, ?, ?, ?)
            """;

    private static final String PRUNE_HISTORY_SQL = """
            DELETE FROM metric_history
            WHERE id NOT IN (
                SELECT id FROM metric_history ORDER BY id DESC LIMIT ?
            )
            """;

    private static final String INSERT_ALERT_SQL = """
            INSERT INTO alerts(timestamp_ms, severity, category, source_ip, title, message, acknowledged)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String UPSERT_BLACKLIST_SQL = """
            INSERT INTO blacklist_ips(ip, note, created_at)
            VALUES (?, ?, ?)
            ON CONFLICT(ip) DO UPDATE SET note = excluded.note
            """;

    private final String jdbcUrl;
    private final Connection connection;
    private int writeCounter;
    private boolean closed;

    /**
     * Mở (hoặc khởi tạo mới nếu chưa tồn tại) cơ sở dữ liệu SQLite lưu trên đĩa tại {@code dbPath}.
     *
     * @param dbPath đường dẫn tệp {@code .db}
     * @throws IOException  nếu không tạo được thư mục cha
     * @throws SQLException nếu kết nối JDBC hoặc khởi tạo bảng thất bại
     */
    public CentralDatabase(Path dbPath) throws IOException, SQLException {
        if (dbPath.getParent() != null) {
            Files.createDirectories(dbPath.getParent());
        }
        this.jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
        this.connection = DriverManager.getConnection(jdbcUrl);
        initSchema(true);
    }

    /**
     * Tạo cơ sở dữ liệu SQLite tạm trong RAM ({@code :memory:}), phục vụ kiểm thử đơn vị/tích hợp bằng JUnit.
     *
     * @return thực thể {@link CentralDatabase} chạy trên bộ nhớ
     * @throws SQLException nếu khởi tạo schema thất bại
     */
    public static CentralDatabase inMemory() throws SQLException {
        return new CentralDatabase("jdbc:sqlite::memory:");
    }

    private CentralDatabase(String jdbcUrl) throws SQLException {
        this.jdbcUrl = jdbcUrl;
        this.connection = DriverManager.getConnection(jdbcUrl);
        initSchema(false);
    }

    /** Trả về chuỗi kết nối JDBC đang sử dụng. */
    public String jdbcUrl() {
        return jdbcUrl;
    }

    /**
     * Khởi tạo cấu trúc các bảng và chỉ mục SQLite nếu chưa tồn tại.
     *
     * @param fileBacked {@code true} khi chạy bằng tệp trên đĩa để bật chế độ WAL
     */
    private void initSchema(boolean fileBacked) throws SQLException {
        try (Statement st = connection.createStatement()) {
            if (fileBacked) {
                // Bật WAL mode (Write-Ahead Logging) để đọc/ghi đồng thời mượt hơn và giảm khóa tệp DB;
                // synchronous=NORMAL cân bằng giữa tốc độ ghi mỗi giây và độ an toàn dữ liệu
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
            }
            st.execute("""
                    CREATE TABLE IF NOT EXISTS agents (
                        agent_id TEXT PRIMARY KEY,
                        display_name TEXT NOT NULL,
                        peer_address TEXT NOT NULL,
                        interface_id TEXT NOT NULL,
                        last_recv_bps REAL NOT NULL,
                        last_sent_bps REAL NOT NULL,
                        last_usage_pct REAL NOT NULL,
                        last_seen_ms INTEGER NOT NULL,
                        sample_count INTEGER NOT NULL DEFAULT 1
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS metric_history (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        agent_id TEXT NOT NULL,
                        interface_id TEXT NOT NULL,
                        timestamp_ms INTEGER NOT NULL,
                        recv_bps REAL NOT NULL,
                        sent_bps REAL NOT NULL,
                        usage_pct REAL NOT NULL
                    )
                    """);
            // Đánh chỉ mục kép (agent_id, timestamp_ms) giúp truy vấn lịch sử vẽ biểu đồ theo máy đạt tốc độ cao
            st.execute("CREATE INDEX IF NOT EXISTS idx_metric_agent_time ON metric_history(agent_id, timestamp_ms)");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS alerts (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        timestamp_ms INTEGER NOT NULL,
                        severity TEXT NOT NULL,
                        category TEXT NOT NULL,
                        source_ip TEXT NOT NULL,
                        title TEXT NOT NULL,
                        message TEXT NOT NULL,
                        acknowledged INTEGER NOT NULL DEFAULT 0
                    )
                    """);
            st.execute("CREATE INDEX IF NOT EXISTS idx_alerts_time ON alerts(timestamp_ms DESC)");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS blacklist_ips (
                        ip TEXT PRIMARY KEY,
                        note TEXT NOT NULL DEFAULT '',
                        created_at INTEGER NOT NULL
                    )
                    """);
        }
    }

    /**
     * Ghi nhận một mẫu băng thông mới từ máy cục bộ hoặc từ một Agent gửi qua TCP Socket.
     * Đồng thời cập nhật bảng trạng thái tức thời {@code agents} và nối thêm vào lịch sử {@code metric_history}.
     */
    public synchronized void recordMetric(String agentId, String displayName, String peerAddress,
                                          String interfaceId, long timestampMillis,
                                          double recvBytesPerSec, double sentBytesPerSec, double usagePercent)
            throws SQLException {
        if (closed) return;
        String safeAgent = normalize(agentId, "unknown");
        String safeName = normalize(displayName, safeAgent);
        String safePeer = normalize(peerAddress, "");
        String safeIf = normalize(interfaceId, "");

        // Upsert trạng thái Agent: nếu agent_id đã tồn tại thì dùng ON CONFLICT DO UPDATE để cập nhật số liệu mới và tăng sample_count
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_AGENT_SQL)) {
            ps.setString(1, safeAgent);
            ps.setString(2, safeName);
            ps.setString(3, safePeer);
            ps.setString(4, safeIf);
            ps.setDouble(5, recvBytesPerSec);
            ps.setDouble(6, sentBytesPerSec);
            ps.setDouble(7, usagePercent);
            ps.setLong(8, timestampMillis);
            ps.executeUpdate();
        }

        // Lưu thêm một điểm dữ liệu vào chuỗi lịch sử để vẽ biểu đồ và xuất báo cáo
        try (PreparedStatement ps = connection.prepareStatement(INSERT_HISTORY_SQL)) {
            ps.setString(1, safeAgent);
            ps.setString(2, safeIf);
            ps.setLong(3, timestampMillis);
            ps.setDouble(4, recvBytesPerSec);
            ps.setDouble(5, sentBytesPerSec);
            ps.setDouble(6, usagePercent);
            ps.executeUpdate();
        }

        // Cơ chế cắt tỉa định kỳ: sau mỗi PRUNE_INTERVAL_WRITES lần ghi thì xóa bớt dòng cũ vượt quá MAX_HISTORY_ROWS
        if (++writeCounter % PRUNE_INTERVAL_WRITES == 0) {
            pruneOldHistory();
        }
    }

    /** Giữ lại tối đa {@link #MAX_HISTORY_ROWS} bản ghi mới nhất trong bảng {@code metric_history}. */
    private void pruneOldHistory() throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(PRUNE_HISTORY_SQL)) {
            ps.setInt(1, MAX_HISTORY_ROWS);
            ps.executeUpdate();
        }
    }

    /**
     * Liệt kê toàn bộ máy/Agent đã từng gửi số liệu và xác định trạng thái trực tuyến dựa theo ngưỡng thời gian.
     *
     * @param nowMillis              mốc thời gian hiện tại (epoch millis)
     * @param offlineThresholdMillis khoảng trễ tối đa cho phép trước khi đánh dấu ngoại tuyến
     * @return danh sách trạng thái máy sắp xếp theo lần cập nhật gần nhất giảm dần
     */
    public synchronized List<AgentStatus> listAgents(long nowMillis, long offlineThresholdMillis) throws SQLException {
        if (closed) return List.of();
        List<AgentStatus> result = new ArrayList<>();
        String sql = """
                SELECT agent_id, display_name, peer_address, interface_id,
                       last_recv_bps, last_sent_bps, last_usage_pct, last_seen_ms, sample_count
                FROM agents
                ORDER BY last_seen_ms DESC, agent_id ASC
                """;
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                long lastSeen = rs.getLong("last_seen_ms");
                boolean online = (nowMillis - lastSeen) <= offlineThresholdMillis;
                result.add(new AgentStatus(
                        rs.getString("agent_id"),
                        rs.getString("display_name"),
                        rs.getString("peer_address"),
                        rs.getString("interface_id"),
                        rs.getDouble("last_recv_bps"),
                        rs.getDouble("last_sent_bps"),
                        rs.getDouble("last_usage_pct"),
                        lastSeen,
                        rs.getLong("sample_count"),
                        online));
            }
        }
        return result;
    }

    /**
     * Truy vấn lịch sử băng thông từ mốc {@code sinceMillis} trở về sau của một máy cụ thể
     * (hoặc toàn bộ máy nếu {@code agentId} null/rỗng), sắp xếp tăng dần theo thời gian.
     */
    public synchronized List<AgentStatus.MetricRecord> getHistory(String agentId, long sinceMillis, int limit)
            throws SQLException {
        if (closed) return List.of();
        int safeLimit = Math.max(1, Math.min(limit, 5000));
        boolean filterAgent = agentId != null && !agentId.isBlank();
        String whereClause = filterAgent ? "WHERE agent_id = ? AND timestamp_ms >= ?" : "WHERE timestamp_ms >= ?";
        // Lấy DESC + LIMIT để nhanh chóng rút đúng N mẫu mới nhất, sau đó đảo ngược lại khi trả về
        String sql = """
                SELECT id, agent_id, interface_id, timestamp_ms, recv_bps, sent_bps, usage_pct
                FROM metric_history
                """ + whereClause + """
                
                ORDER BY timestamp_ms DESC, id DESC
                LIMIT ?
                """;

        List<AgentStatus.MetricRecord> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            int idx = 1;
            if (filterAgent) ps.setString(idx++, agentId.trim());
            ps.setLong(idx++, sinceMillis);
            ps.setInt(idx, safeLimit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new AgentStatus.MetricRecord(
                            rs.getLong("id"),
                            rs.getString("agent_id"),
                            rs.getString("interface_id"),
                            rs.getLong("timestamp_ms"),
                            rs.getDouble("recv_bps"),
                            rs.getDouble("sent_bps"),
                            rs.getDouble("usage_pct")));
                }
            }
        }
        Collections.reverse(rows); // Đảo lại theo thứ tự thời gian tăng dần để vẽ biểu đồ từ trái sang phải
        return rows;
    }

    /** Lưu một cảnh báo mới vào bảng {@code alerts} và trả về bản sao đã gắn ID tự tăng từ SQLite. */
    public synchronized AlertEvent recordAlert(AlertEvent event) throws SQLException {
        if (closed || event == null) return event;
        try (PreparedStatement ps = connection.prepareStatement(INSERT_ALERT_SQL, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, event.timestampMillis());
            ps.setString(2, event.severity().name());
            ps.setString(3, event.category().name());
            ps.setString(4, event.sourceIp());
            ps.setString(5, event.title());
            ps.setString(6, event.message());
            ps.setInt(7, event.acknowledged() ? 1 : 0);
            ps.executeUpdate();
            // Đọc lại khóa chính AUTOINCREMENT vừa sinh để đồng bộ với UI/bộ nhớ
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return event.withId(keys.getLong(1));
                }
            }
        }
        return event;
    }

    /** Lấy danh sách tối đa {@code limit} cảnh báo mới nhất (giới hạn an toàn trong [1..1000]). */
    public synchronized List<AlertEvent> listAlerts(int limit) throws SQLException {
        if (closed) return List.of();
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        List<AlertEvent> result = new ArrayList<>();
        String sql = """
                SELECT id, timestamp_ms, severity, category, source_ip, title, message, acknowledged
                FROM alerts
                ORDER BY timestamp_ms DESC, id DESC
                LIMIT ?
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, safeLimit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new AlertEvent(
                            rs.getLong("id"),
                            rs.getLong("timestamp_ms"),
                            parseSeverity(rs.getString("severity")),
                            parseCategory(rs.getString("category")),
                            rs.getString("source_ip"),
                            rs.getString("title"),
                            rs.getString("message"),
                            rs.getInt("acknowledged") != 0));
                }
            }
        }
        return result;
    }

    /** Đánh dấu tất cả cảnh báo chưa đọc trong cơ sở dữ liệu thành đã xác nhận ({@code acknowledged = 1}). */
    public synchronized void acknowledgeAllAlerts() throws SQLException {
        executeSimpleUpdate("UPDATE alerts SET acknowledged = 1 WHERE acknowledged = 0");
    }

    /** Xóa toàn bộ lịch sử cảnh báo đã lưu trong bảng {@code alerts}. */
    public synchronized void clearAlerts() throws SQLException {
        executeSimpleUpdate("DELETE FROM alerts");
    }

    /** Lưu hoặc cập nhật ghi chú cho một IP/dải CIDR trong bảng danh sách đen {@code blacklist_ips}. */
    public synchronized void saveBlacklistIp(String ip, String note) throws SQLException {
        if (closed || ip == null || ip.isBlank()) return;
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_BLACKLIST_SQL)) {
            ps.setString(1, ip.trim());
            ps.setString(2, normalize(note, ""));
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    /** Xóa một IP khỏi danh sách đen bền vững {@code blacklist_ips}. */
    public synchronized void removeBlacklistIp(String ip) throws SQLException {
        if (closed || ip == null || ip.isBlank()) return;
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM blacklist_ips WHERE ip = ?")) {
            ps.setString(1, ip.trim());
            ps.executeUpdate();
        }
    }

    /** Đọc toàn bộ tập hợp IP đen đã lưu theo thứ tự thêm vào ban đầu. */
    public synchronized Set<String> loadBlacklistIps() throws SQLException {
        if (closed) return Set.of();
        Set<String> ips = new LinkedHashSet<>();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT ip FROM blacklist_ips ORDER BY created_at ASC")) {
            while (rs.next()) {
                ips.add(rs.getString("ip"));
            }
        }
        return Set.copyOf(ips);
    }

    private void executeSimpleUpdate(String sql) throws SQLException {
        if (closed) return;
        try (Statement st = connection.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private static String normalize(String raw, String fallback) {
        return raw == null || raw.isBlank() ? fallback : raw.trim();
    }

    private static AlertEvent.Severity parseSeverity(String raw) {
        try {
            return AlertEvent.Severity.valueOf(raw);
        } catch (Exception ignored) {
            return AlertEvent.Severity.WARNING;
        }
    }

    private static AlertEvent.Category parseCategory(String raw) {
        try {
            return AlertEvent.Category.valueOf(raw);
        } catch (Exception ignored) {
            return AlertEvent.Category.SYSTEM;
        }
    }

    /** Đóng kết nối SQLite JDBC và chặn các thao tác đọc/ghi tiếp theo. */
    @Override
    public synchronized void close() throws SQLException {
        if (closed) return;
        closed = true;
        connection.close();
    }
}
