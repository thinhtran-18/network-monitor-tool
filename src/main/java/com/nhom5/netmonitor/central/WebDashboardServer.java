package com.nhom5.netmonitor.central;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.nhom5.netmonitor.alert.AlertEvent;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Máy chủ Web Dashboard thời gian thực tích hợp dựa trên {@link HttpServer} ({@code com.sun.net.httpserver}).
 * <p>
 * <b>Công nghệ sử dụng:</b> {@code HttpServer} chuẩn của JDK xử lý đa luồng, {@link Gson} tuần tự hóa JSON,
 * {@link CentralDatabase} (SQLite JDBC) làm nguồn dữ liệu và {@link ReportExporter} (Apache POI / OpenPDF)
 * để xuất báo cáo trực tuyến.
 * <p>
 * <b>Luồng dữ liệu &amp; định tuyến:</b> Trình duyệt trên máy chủ hoặc điện thoại trong mạng LAN truy cập
 * trang HTML tĩnh tại {@code /}; mã JavaScript định kỳ 2 giây gọi {@code /api/summary}, {@code /api/agents},
 * {@code /api/alerts}, {@code /api/history} để cập nhật KPI, biểu đồ Canvas và tải tệp Excel/PDF qua
 * {@code /api/export/excel}, {@code /api/export/pdf}.
 */
public final class WebDashboardServer implements AutoCloseable {
    private static final Gson GSON = new GsonBuilder().create();
    private static final String JSON_CONTENT_TYPE = "application/json; charset=UTF-8";
    private static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final CentralDatabase database;
    private final long offlineThresholdMillis;
    private HttpServer server;
    private ExecutorService executor;
    private int boundPort = -1;

    @FunctionalInterface
    private interface SqlEndpointHandler {
        void handle(HttpExchange exchange) throws IOException, SQLException;
    }

    /** Khởi tạo Web Dashboard với ngưỡng ngoại tuyến mặc định ({@link CentralDatabase#DEFAULT_OFFLINE_THRESHOLD_MILLIS}). */
    public WebDashboardServer(CentralDatabase database) {
        this(database, CentralDatabase.DEFAULT_OFFLINE_THRESHOLD_MILLIS);
    }

    /** Khởi tạo Web Dashboard gắn với {@link CentralDatabase} và ngưỡng ngoại tuyến tùy chỉnh. */
    public WebDashboardServer(CentralDatabase database, long offlineThresholdMillis) {
        this.database = Objects.requireNonNull(database, "database không được null");
        this.offlineThresholdMillis = offlineThresholdMillis;
    }

    /**
     * Khởi động HTTP Server và đăng ký toàn bộ các route Web Dashboard &amp; REST API trên cổng {@code port}.
     *
     * @param port cổng lắng nghe (truyền {@code 0} để hệ điều hành tự cấp cổng trống)
     * @return số cổng thực tế máy chủ đang lắng nghe
     */
    public synchronized int start(int port) throws IOException {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Cổng Web phải từ 0 đến 65535");
        }
        stop();
        HttpServer http = HttpServer.create(new InetSocketAddress(port), 0);
        // Dùng pool 4 daemon thread để phục vụ đồng thời các trình duyệt trong LAN mà không giữ tiến trình JVM khi thoát
        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "web-dashboard");
            t.setDaemon(true);
            return t;
        });
        http.setExecutor(pool);

        // Định tuyến trang giao diện chính và các API JSON / tải báo cáo của HttpServer
        http.createContext("/", this::handleRoot);
        http.createContext("/api/summary", ex -> runSqlEndpoint(ex, this::handleSummary));
        http.createContext("/api/agents", ex -> runSqlEndpoint(ex, this::handleAgents));
        http.createContext("/api/history", ex -> runSqlEndpoint(ex, this::handleHistory));
        http.createContext("/api/alerts", ex -> runSqlEndpoint(ex, this::handleAlerts));
        http.createContext("/api/export/excel", ex -> runSqlEndpoint(ex, this::handleExportExcel));
        http.createContext("/api/export/pdf", ex -> runSqlEndpoint(ex, this::handleExportPdf));

        http.start();
        this.server = http;
        this.executor = pool;
        this.boundPort = http.getAddress().getPort();
        return boundPort;
    }

    /** Kiểm tra máy chủ HTTP Dashboard có đang chạy hay không. */
    public synchronized boolean isRunning() {
        return server != null;
    }

    /** Trả về cổng HTTP đang mở (hoặc {@code -1} nếu máy chủ chưa khởi động). */
    public synchronized int port() {
        return boundPort;
    }

    /** Dừng máy chủ HTTP và giải phóng thread pool phục vụ kết nối. */
    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        boundPort = -1;
    }

    @Override
    public void close() {
        stop();
    }

    /** Liệt kê danh sách URL IPv4 có thể truy cập từ trình duyệt cục bộ hoặc điện thoại cùng mạng LAN. */
    public static List<String> listAccessibleUrls(int port) {
        List<String> urls = new ArrayList<>();
        urls.add("http://localhost:" + port);
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address ipv4 && !ipv4.isLoopbackAddress()) {
                        urls.add("http://" + ipv4.getHostAddress() + ":" + port);
                    }
                }
            }
        } catch (Exception ignored) {
            // Bỏ qua card mạng không truy vấn được IP để tránh làm gián đoạn khởi động UI
        }
        return urls;
    }

    /** Phục vụ trang HTML Dashboard tại đường dẫn gốc {@code /} (chỉ chấp nhận phương thức GET). */
    private void handleRoot(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "text/plain; charset=UTF-8", "Method Not Allowed");
            return;
        }
        sendText(ex, 200, "text/html; charset=UTF-8", DASHBOARD_HTML);
    }

    /** Bọc xử lý ngoại lệ SQLite chung cho các endpoint API, trả về HTTP 500 JSON khi truy vấn lỗi. */
    private void runSqlEndpoint(HttpExchange ex, SqlEndpointHandler handler) throws IOException {
        try {
            handler.handle(ex);
        } catch (SQLException err) {
            sendText(ex, 500, JSON_CONTENT_TYPE, errorJson(err.getMessage()));
        }
    }

    /** Trả về JSON tổng hợp các chỉ số KPI toàn hệ thống ({@code /api/summary}). */
    private void handleSummary(HttpExchange ex) throws IOException, SQLException {
        long now = System.currentTimeMillis();
        List<AgentStatus> agents = database.listAgents(now, offlineThresholdMillis);
        List<AlertEvent> alerts = database.listAlerts(100);
        long online = agents.stream().filter(AgentStatus::online).count();
        double totalDown = agents.stream().filter(AgentStatus::online)
                .mapToDouble(AgentStatus::recvBytesPerSec).sum();
        double totalUp = agents.stream().filter(AgentStatus::online)
                .mapToDouble(AgentStatus::sentBytesPerSec).sum();
        long unreadAlerts = alerts.stream().filter(a -> !a.acknowledged()).count();

        JsonObject obj = new JsonObject();
        obj.addProperty("timestamp", now);
        obj.addProperty("totalAgents", agents.size());
        obj.addProperty("onlineAgents", online);
        obj.addProperty("totalDownBytesPerSec", totalDown);
        obj.addProperty("totalUpBytesPerSec", totalUp);
        obj.addProperty("totalAlerts", alerts.size());
        obj.addProperty("unreadAlerts", unreadAlerts);
        sendJson(ex, obj);
    }

    /** Trả về danh sách JSON trạng thái các máy/Agent ({@code /api/agents}). */
    private void handleAgents(HttpExchange ex) throws IOException, SQLException {
        List<AgentStatus> agents = database.listAgents(System.currentTimeMillis(), offlineThresholdMillis);
        sendJson(ex, agents);
    }

    /** Trả về JSON lịch sử băng thông của máy được chọn theo tham số {@code agentId} và {@code minutes} ({@code /api/history}). */
    private void handleHistory(HttpExchange ex) throws IOException, SQLException {
        String query = ex.getRequestURI().getRawQuery();
        String agentId = queryParam(query, "agentId");
        int minutes = parseInt(queryParam(query, "minutes"), 15, 1, 1440);
        long since = System.currentTimeMillis() - minutes * 60_000L;
        List<AgentStatus.MetricRecord> history = database.getHistory(agentId, since, 600);
        sendJson(ex, history);
    }

    /** Trả về JSON danh sách tối đa 100 cảnh báo bất thường mới nhất ({@code /api/alerts}). */
    private void handleAlerts(HttpExchange ex) throws IOException, SQLException {
        sendJson(ex, database.listAlerts(100));
    }

    /** Xuất báo cáo Excel 1 giờ gần nhất trong RAM và stream trực tiếp về trình duyệt ({@code /api/export/excel}). */
    private void handleExportExcel(HttpExchange ex) throws IOException, SQLException {
        long now = System.currentTimeMillis();
        List<AgentStatus> agents = database.listAgents(now, offlineThresholdMillis);
        List<AgentStatus.MetricRecord> history = database.getHistory(null, now - 60 * 60_000L, 2000);
        List<AlertEvent> alerts = database.listAlerts(200);
        byte[] data = ReportExporter.exportExcelToBytes(agents, history, alerts);
        sendAttachment(ex, XLSX_CONTENT_TYPE, "netmonitor-report.xlsx", data);
    }

    /** Xuất báo cáo PDF 1 giờ gần nhất trong RAM và stream trực tiếp về trình duyệt ({@code /api/export/pdf}). */
    private void handleExportPdf(HttpExchange ex) throws IOException, SQLException {
        long now = System.currentTimeMillis();
        List<AgentStatus> agents = database.listAgents(now, offlineThresholdMillis);
        List<AgentStatus.MetricRecord> history = database.getHistory(null, now - 60 * 60_000L, 500);
        List<AlertEvent> alerts = database.listAlerts(100);
        byte[] data = ReportExporter.exportPdfToBytes(agents, history, alerts);
        sendAttachment(ex, "application/pdf", "netmonitor-report.pdf", data);
    }

    /** Tuần tự hóa đối tượng Java sang chuỗi JSON bằng Gson và gửi phản hồi HTTP 200. */
    private static void sendJson(HttpExchange ex, Object payload) throws IOException {
        sendText(ex, 200, JSON_CONTENT_TYPE, GSON.toJson(payload));
    }

    /** Thiết lập header tải xuống ({@code Content-Disposition: attachment}) và stream mảng byte tệp Excel/PDF. */
    private static void sendAttachment(HttpExchange ex, String contentType, String filename, byte[] data)
            throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        sendBytes(ex, 200, data);
    }

    private static void sendText(HttpExchange ex, int status, String contentType, String body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        sendBytes(ex, status, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(HttpExchange ex, int status, byte[] data) throws IOException {
        ex.sendResponseHeaders(status, data.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(data);
        }
    }

    private static String errorJson(String msg) {
        JsonObject obj = new JsonObject();
        obj.addProperty("error", msg == null ? "Internal error" : msg);
        return GSON.toJson(obj);
    }

    /** Tách và giải mã URL cho một tham số truy vấn từ chuỗi {@code rawQuery}. */
    private static String queryParam(String query, String key) {
        if (query == null || query.isBlank()) return null;
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && key.equals(kv[0])) {
                return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    /** Chuyển chuỗi số nguyên và ép giá trị vào đoạn hợp lệ {@code [min, max]}, trả về {@code fallback} nếu lỗi. */
    private static int parseInt(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            int val = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, val));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /** Trang Web Dashboard tập trung chạy hoàn toàn offline trong mạng LAN (không phụ thuộc CDN ngoài). */
    private static final String DASHBOARD_HTML = """
            <!DOCTYPE html>
            <html lang="vi">
            <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <title>NetMonitor — Dashboard Tập Trung</title>
            <style>
              :root {
                --bg:#0b1220; --panel:#111d30; --card:#18263c; --edge:#25344b;
                --text:#f1f5f9; --muted:#94a3b8; --blue:#2563eb; --teal:#2dd4bf;
                --up:#60a5fa; --green:#22c55e; --amber:#f59e0b; --red:#f87171;
              }
              * { box-sizing:border-box; margin:0; padding:0; }
              body { font-family:'Segoe UI',system-ui,sans-serif; background:var(--bg); color:var(--text); padding:18px; }
              header { display:flex; flex-wrap:wrap; justify-content:space-between; align-items:center; gap:12px;
                       background:var(--panel); border:1px solid var(--edge); border-radius:12px; padding:16px 20px; margin-bottom:16px; }
              .brand h1 { font-size:20px; font-weight:700; }
              .brand p { font-size:13px; color:var(--muted); margin-top:2px; }
              .actions { display:flex; flex-wrap:wrap; gap:10px; align-items:center; }
              .btn { display:inline-block; padding:9px 14px; border-radius:8px; font-size:13px; font-weight:600;
                     text-decoration:none; color:#fff; background:var(--blue); border:1px solid #3b82f6; cursor:pointer; }
              .btn.sec { background:var(--card); border-color:var(--edge); }
              .btn:hover { filter:brightness(1.12); }
              .badge { padding:5px 10px; border-radius:999px; font-size:12px; font-weight:600; background:#123634; color:var(--green); }
              .grid-kpi { display:grid; grid-template-columns:repeat(auto-fit,minmax(190px,1fr)); gap:12px; margin-bottom:16px; }
              .card { background:var(--card); border:1px solid var(--edge); border-radius:12px; padding:16px; }
              .kpi-label { font-size:12px; color:var(--muted); }
              .kpi-val { font-size:24px; font-weight:700; margin-top:6px; }
              .layout { display:grid; grid-template-columns:1.2fr 1fr; gap:16px; }
              @media (max-width:920px) { .layout { grid-template-columns:1fr; } }
              h2 { font-size:15px; margin-bottom:12px; display:flex; justify-content:space-between; align-items:center; }
              table { width:100%; border-collapse:collapse; font-size:13px; }
              th, td { text-align:left; padding:9px 8px; border-bottom:1px solid var(--edge); }
              th { color:var(--muted); font-weight:600; font-size:12px; }
              tr.clickable { cursor:pointer; }
              tr.clickable:hover, tr.selected { background:#20314f; }
              .pill { display:inline-block; padding:2px 8px; border-radius:999px; font-size:11px; font-weight:600; }
              .on { background:#123634; color:var(--green); }
              .off { background:#3a222b; color:var(--red); }
              .sev-CRITICAL { background:#462330; color:var(--red); }
              .sev-WARNING { background:#42331c; color:var(--amber); }
              .sev-INFO { background:#1c324a; color:var(--up); }
              canvas { width:100%; height:230px; display:block; background:#0e1a2b; border-radius:8px; border:1px solid var(--edge); }
              .alerts-list { max-height:310px; overflow-y:auto; display:flex; flex-direction:column; gap:8px; }
              .alert-item { background:#0e1a2b; border:1px solid var(--edge); border-radius:8px; padding:10px 12px; }
              .alert-top { display:flex; justify-content:space-between; gap:8px; align-items:center; margin-bottom:4px; }
              .muted { color:var(--muted); font-size:12px; }
            </style>
            </head>
            <body>
              <header>
                <div class="brand">
                  <h1>NetMonitor — Dashboard Tập Trung Đa Máy</h1>
                  <p>Giám sát thời gian thực nhiều Agent qua TCP Socket & SQLite · Nhóm 5</p>
                </div>
                <div class="actions">
                  <span class="badge" id="syncBadge">● Đang đồng bộ...</span>
                  <a class="btn" href="/api/export/excel">Xuất Excel (.xlsx)</a>
                  <a class="btn sec" href="/api/export/pdf">Xuất PDF (.pdf)</a>
                </div>
              </header>

              <section class="grid-kpi">
                <div class="card"><div class="kpi-label">Máy đang trực tuyến</div><div class="kpi-val" style="color:var(--green)" id="kpiOnline">0 / 0</div></div>
                <div class="card"><div class="kpi-label">Tổng Download (tất cả máy)</div><div class="kpi-val" style="color:var(--teal)" id="kpiDown">0.000 MB/s</div></div>
                <div class="card"><div class="kpi-label">Tổng Upload (tất cả máy)</div><div class="kpi-val" style="color:var(--up)" id="kpiUp">0.000 MB/s</div></div>
                <div class="card"><div class="kpi-label">Cảnh báo chưa đọc</div><div class="kpi-val" style="color:var(--amber)" id="kpiAlerts">0</div></div>
              </section>

              <section class="layout">
                <div style="display:flex; flex-direction:column; gap:16px;">
                  <div class="card">
                    <h2><span>Danh sách máy / Agent</span><span class="muted">Nhấn vào máy để xem biểu đồ</span></h2>
                    <div style="overflow-x:auto;">
                      <table>
                        <thead><tr><th>Máy</th><th>Card</th><th>Download</th><th>Upload</th><th>Trạng thái</th></tr></thead>
                        <tbody id="agentBody"><tr><td colspan="5" class="muted">Đang tải...</td></tr></tbody>
                      </table>
                    </div>
                  </div>
                  <div class="card">
                    <h2><span>Biểu đồ lưu lượng: <span id="chartHost" style="color:var(--teal)">--</span></span><span class="muted">Download (xanh ngọc) / Upload (xanh dương)</span></h2>
                    <canvas id="trafficCanvas" width="700" height="230"></canvas>
                  </div>
                </div>

                <div class="card">
                  <h2><span>Cảnh báo bất thường mới nhất</span><span class="muted" id="alertCount">0 mục</span></h2>
                  <div class="alerts-list" id="alertsList"><div class="muted">Chưa có cảnh báo nào.</div></div>
                </div>
              </section>

              <script>
                let selectedAgent = null;
                const fmtRate = bps => (bps / 1e6).toFixed(3) + ' MB/s';
                const fmtTime = ms => ms ? new Date(ms).toLocaleTimeString('vi-VN') : '--';
                const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));

                async function refresh() {
                  try {
                    const [sumRes, agRes, alRes] = await Promise.all([
                      fetch('/api/summary'), fetch('/api/agents'), fetch('/api/alerts')
                    ]);
                    const sum = await sumRes.json();
                    const agents = await agRes.json();
                    const alerts = await alRes.json();

                    document.getElementById('syncBadge').textContent = '● Cập nhật ' + fmtTime(sum.timestamp);
                    document.getElementById('kpiOnline').textContent = sum.onlineAgents + ' / ' + sum.totalAgents;
                    document.getElementById('kpiDown').textContent = fmtRate(sum.totalDownBytesPerSec);
                    document.getElementById('kpiUp').textContent = fmtRate(sum.totalUpBytesPerSec);
                    document.getElementById('kpiAlerts').textContent = sum.unreadAlerts;

                    if (!selectedAgent && agents.length > 0) selectedAgent = agents[0].agentId;
                    const tbody = document.getElementById('agentBody');
                    if (agents.length === 0) {
                      tbody.innerHTML = '<tr><td colspan="5" class="muted">Chưa có máy nào gửi số liệu.</td></tr>';
                    } else {
                      tbody.innerHTML = agents.map(a => `
                        <tr class="clickable ${a.agentId === selectedAgent ? 'selected' : ''}" onclick="pickAgent('${esc(a.agentId)}')">
                          <td><strong>${esc(a.displayName)}</strong><div class="muted">${esc(a.peerAddress || a.agentId)}</div></td>
                          <td>${esc(a.interfaceId)}</td>
                          <td style="color:var(--teal);font-weight:600">${fmtRate(a.recvBytesPerSec)}</td>
                          <td style="color:var(--up);font-weight:600">${fmtRate(a.sentBytesPerSec)}</td>
                          <td><span class="pill ${a.online ? 'on' : 'off'}">${a.online ? 'Trực tuyến' : 'Ngoại tuyến'}</span></td>
                        </tr>`).join('');
                    }

                    document.getElementById('alertCount').textContent = alerts.length + ' mục';
                    const alBox = document.getElementById('alertsList');
                    if (alerts.length === 0) {
                      alBox.innerHTML = '<div class="muted">Chưa có cảnh báo bất thường nào.</div>';
                    } else {
                      alBox.innerHTML = alerts.slice(0, 30).map(al => `
                        <div class="alert-item">
                          <div class="alert-top">
                            <span class="pill sev-${esc(al.severity)}">${esc(al.severity)}</span>
                            <span class="muted">${fmtTime(al.timestampMillis)}</span>
                          </div>
                          <div style="font-weight:600;font-size:13px">${esc(al.title)}</div>
                          <div class="muted" style="margin-top:3px">${esc(al.message)}</div>
                        </div>`).join('');
                    }

                    if (selectedAgent) {
                      document.getElementById('chartHost').textContent = selectedAgent;
                      const hRes = await fetch('/api/history?minutes=10&agentId=' + encodeURIComponent(selectedAgent));
                      const hist = await hRes.json();
                      drawChart(hist);
                    }
                  } catch (e) {
                    document.getElementById('syncBadge').textContent = '● Mất kết nối máy chủ';
                  }
                }

                function pickAgent(id) { selectedAgent = id; refresh(); }

                function drawChart(points) {
                  const canvas = document.getElementById('trafficCanvas');
                  const ctx = canvas.getContext('2d');
                  const w = canvas.width, h = canvas.height;
                  ctx.clearRect(0, 0, w, h);
                  const padL = 54, padR = 16, padT = 16, padB = 26;
                  const plotW = w - padL - padR, plotH = h - padT - padB;
                  let maxVal = 0.1;
                  points.forEach(p => {
                    maxVal = Math.max(maxVal, p.recvBytesPerSec / 1e6, p.sentBytesPerSec / 1e6);
                  });
                  maxVal *= 1.15;

                  ctx.strokeStyle = '#25344b'; ctx.lineWidth = 1;
                  ctx.fillStyle = '#94a3b8'; ctx.font = '11px Consolas, monospace';
                  for (let i = 0; i <= 4; i++) {
                    const y = padT + (plotH * i / 4);
                    ctx.beginPath(); ctx.moveTo(padL, y); ctx.lineTo(w - padR, y); ctx.stroke();
                    const v = (maxVal * (4 - i) / 4).toFixed(2);
                    ctx.fillText(v + ' MB', 4, y + 4);
                  }
                  if (points.length < 2) {
                    ctx.fillText('Đang chờ thêm mẫu lịch sử...', padL + 20, padT + plotH / 2);
                    return;
                  }
                  const plotLine = (selector, color) => {
                    ctx.beginPath(); ctx.strokeStyle = color; ctx.lineWidth = 2.2;
                    points.forEach((p, idx) => {
                      const x = padL + (plotW * idx / (points.length - 1));
                      const y = padT + plotH - (selector(p) / maxVal) * plotH;
                      if (idx === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
                    });
                    ctx.stroke();
                  };
                  plotLine(p => p.recvBytesPerSec / 1e6, '#2dd4bf');
                  plotLine(p => p.sentBytesPerSec / 1e6, '#60a5fa');
                }

                refresh();
                setInterval(refresh, 2000);
              </script>
            </body>
            </html>
            """;
}
