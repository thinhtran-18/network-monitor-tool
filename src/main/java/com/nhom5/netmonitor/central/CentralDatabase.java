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
 * Kho lưu trữ tập trung dùng SQLite (JDBC) cho nhiều máy/Agent, lịch sử băng thông,
 * nhật ký cảnh báo bất thường và danh sách IP đen.
 * <p>
 * Mọi thao tác đọc/ghi đều được đồng bộ hóa ({@code synchronized}) trên cùng một kết nối JDBC,
 * đảm bảo an toàn đa luồng giữa luồng lấy mẫu OSHI, luồng Socket Server và luồng HTTP Dashboard.
 */
public final class CentralDatabase implements AutoCloseable {
    public static final long DEFAULT_OFFLINE_THRESHOLD_MILLIS = 15_000L;
    private static final int MAX_HISTORY_ROWS = 20_000;

    private final String jdbcUrl;
    private final Connection connection;
    private int writeCounter;
    private boolean closed;

    /** Mở (hoặc tạo mới) cơ sở dữ liệu SQLite tại đường dẫn tệp {@code dbPath}. */
    public CentralDatabase(Path dbPath) throws IOException, SQLException {
        if (dbPath.getParent() != null) {
            Files.createDirectories(dbPath.getParent());
        }
        this.jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
        this.connection = DriverManager.getConnection(jdbcUrl);
        initSchema(true);
    }

    /** Tạo cơ sở dữ liệu SQLite trong bộ nhớ (phục vụ kiểm thử tự động JUnit). */
    public static CentralDatabase inMemory() throws SQLException {
        return new CentralDatabase("jdbc:sqlite::memory:");
    }

    private CentralDatabase(String jdbcUrl) throws SQLException {
        this.jdbcUrl = jdbcUrl;
        this.connection = DriverManager.getConnection(jdbcUrl);
        initSchema(false);
    }

    public String jdbcUrl() {
        return jdbcUrl;
    }

    private void initSchema(boolean fileBacked) throws SQLException {
        try (Statement st = connection.createStatement()) {
            if (fileBacked) {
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

    /** Ghi nhận một mẫu băng thông từ máy cục bộ hoặc từ một Agent kết nối qua Socket. */
    public synchronized void recordMetric(String agentId, String displayName, String peerAddress,
                                          String interfaceId, long timestampMillis,
                                          double recvBytesPerSec, double sentBytesPerSec, double usagePercent)
            throws SQLException {
        if (closed) return;
        String safeAgent = agentId == null || agentId.isBlank() ? "unknown" : agentId.trim();
        String safeName = displayName == null || displayName.isBlank() ? safeAgent : displayName.trim();
        String safePeer = peerAddress == null ? "" : peerAddress.trim();
        String safeIf = interfaceId == null ? "" : interfaceId.trim();

        String upsertAgent = """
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
        try (PreparedStatement ps = connection.prepareStatement(upsertAgent)) {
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

        String insertHistory = """
                INSERT INTO metric_history(agent_id, interface_id, timestamp_ms, recv_bps, sent_bps, usage_pct)
                VALUES (?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(insertHistory)) {
            ps.setString(1, safeAgent);
            ps.setString(2, safeIf);
            ps.setLong(3, timestampMillis);
            ps.setDouble(4, recvBytesPerSec);
            ps.setDouble(5, sentBytesPerSec);
            ps.setDouble(6, usagePercent);
            ps.executeUpdate();
        }

        if (++writeCounter % 500 == 0) {
            pruneOldHistory();
        }
    }

    private void pruneOldHistory() throws SQLException {
        String sql = """
                DELETE FROM metric_history
                WHERE id NOT IN (
                    SELECT id FROM metric_history ORDER BY id DESC LIMIT ?
                )
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, MAX_HISTORY_ROWS);
            ps.executeUpdate();
        }
    }

    /** Liệt kê toàn bộ các máy/Agent đã từng gửi số liệu, sắp xếp máy đang hoạt động lên đầu. */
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

    /** Truy vấn lịch sử băng thông của một máy (hoặc tất cả máy nếu {@code agentId} null/rỗng). */
    public synchronized List<AgentStatus.MetricRecord> getHistory(String agentId, long sinceMillis, int limit)
            throws SQLException {
        if (closed) return List.of();
        int safeLimit = Math.max(1, Math.min(limit, 5000));
        boolean filterAgent = agentId != null && !agentId.isBlank();
        String sql = filterAgent
                ? """
                  SELECT id, agent_id, interface_id, timestamp_ms, recv_bps, sent_bps, usage_pct
                  FROM metric_history
                  WHERE agent_id = ? AND timestamp_ms >= ?
                  ORDER BY timestamp_ms DESC, id DESC
                  LIMIT ?
                  """
                : """
                  SELECT id, agent_id, interface_id, timestamp_ms, recv_bps, sent_bps, usage_pct
                  FROM metric_history
                  WHERE timestamp_ms >= ?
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
        Collections.reverse(rows); // Trả về theo thứ tự thời gian tăng dần để vẽ biểu đồ.
        return rows;
    }

    /** Lưu một cảnh báo mới vào bảng {@code alerts} và trả về bản sao có mã ID tự tăng. */
    public synchronized AlertEvent recordAlert(AlertEvent event) throws SQLException {
        if (closed || event == null) return event;
        String sql = """
                INSERT INTO alerts(timestamp_ms, severity, category, source_ip, title, message, acknowledged)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, event.timestampMillis());
            ps.setString(2, event.severity().name());
            ps.setString(3, event.category().name());
            ps.setString(4, event.sourceIp());
            ps.setString(5, event.title());
            ps.setString(6, event.message());
            ps.setInt(7, event.acknowledged() ? 1 : 0);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return event.withId(keys.getLong(1));
                }
            }
        }
        return event;
    }

    /** Lấy danh sách cảnh báo mới nhất từ cơ sở dữ liệu. */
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

    /** Đánh dấu tất cả cảnh báo trong cơ sở dữ liệu là đã đọc. */
    public synchronized void acknowledgeAllAlerts() throws SQLException {
        if (closed) return;
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("UPDATE alerts SET acknowledged = 1 WHERE acknowledged = 0");
        }
    }

    /** Xóa toàn bộ lịch sử cảnh báo đã lưu. */
    public synchronized void clearAlerts() throws SQLException {
        if (closed) return;
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("DELETE FROM alerts");
        }
    }

    /** Lưu một IP hoặc dải CIDR vào danh sách đen bền vững. */
    public synchronized void saveBlacklistIp(String ip, String note) throws SQLException {
        if (closed || ip == null || ip.isBlank()) return;
        String sql = """
                INSERT INTO blacklist_ips(ip, note, created_at)
                VALUES (?, ?, ?)
                ON CONFLICT(ip) DO UPDATE SET note = excluded.note
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ip.trim());
            ps.setString(2, note == null ? "" : note.trim());
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    /** Xóa một IP khỏi danh sách đen bền vững. */
    public synchronized void removeBlacklistIp(String ip) throws SQLException {
        if (closed || ip == null || ip.isBlank()) return;
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM blacklist_ips WHERE ip = ?")) {
            ps.setString(1, ip.trim());
            ps.executeUpdate();
        }
    }

    /** Đọc toàn bộ danh sách IP đen đã lưu. */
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

    @Override
    public synchronized void close() throws SQLException {
        if (closed) return;
        closed = true;
        connection.close();
    }
}
