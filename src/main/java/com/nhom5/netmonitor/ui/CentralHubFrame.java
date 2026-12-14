package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.central.AgentStatus;
import com.nhom5.netmonitor.central.WebDashboardServer;
import com.nhom5.netmonitor.ui.UiTheme.SurfacePanel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Font;
import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Màn hình Giám sát nhiều máy &amp; Dashboard tập trung (Hướng cải tiến 1).
 * <p>
 * Gồm 4 vùng chức năng chính trên bố cục 1440x900:
 * <ul>
 *   <li>Thanh điều khiển: bật/tắt Web Dashboard ({@code http://<ip-lan>:8080}), mở trình duyệt, làm mới SQLite và xuất báo cáo Excel (.xlsx) / PDF (.pdf).</li>
 *   <li>Hàng thẻ KPI: tổng số máy trực tuyến, tổng Download/Upload cộng dồn và trạng thái cơ sở dữ liệu SQLite.</li>
 *   <li>Bảng danh sách máy / Agent lưu trong SQLite (bên trái).</li>
 *   <li>Bảng lịch sử lưu lượng chi tiết của máy đang được chọn (bên phải).</li>
 * </ul>
 */
public final class CentralHubFrame extends MonitorFrame {
    private final JTextField webPortField = UiTheme.textField("8080");
    private final JButton toggleWebBtn = new JButton("Bật Web Dashboard");
    private final JButton openBrowserBtn = new JButton("Mở trình duyệt");
    private final JLabel urlLabel = UiTheme.label("Web Dashboard đang tắt — nhấn 'Bật Web Dashboard' để xem trên trình duyệt/điện thoại",
            0, 0, 820, 22, 12, UiTheme.MUTED, false);

    private final JLabel kpiAgents = UiTheme.label("0 / 0", 0, 0, 240, 32, 22, UiTheme.GREEN, true);
    private final JLabel kpiDown = UiTheme.label("0.000 MB/s", 0, 0, 240, 32, 22, UiTheme.TEAL, true);
    private final JLabel kpiUp = UiTheme.label("0.000 MB/s", 0, 0, 240, 32, 22, UiTheme.UPLOAD, true);
    private final JLabel kpiDb = UiTheme.label("SQLite: Sẵn sàng", 0, 0, 240, 32, 15, UiTheme.WHITE, true);
    private final JLabel kpiDbDetail = UiTheme.label("data/netmonitor.db", 0, 0, 240, 20, 12, UiTheme.MUTED, false);

    private final AgentsTableModel agentsModel = new AgentsTableModel();
    private final JTable agentsTable = new JTable(agentsModel);
    private final HistoryTableModel historyModel = new HistoryTableModel();
    private final JTable historyTable = new JTable(historyModel);
    private final JLabel selectedHostLabel = UiTheme.label("Lịch sử máy: (chọn một máy ở bảng bên trái)",
            0, 0, 380, 24, 13, UiTheme.TEAL, true);
    private String selectedAgentId;

    /** Khởi tạo màn hình Central Hub với thanh điều khiển, hàng KPI, bảng Agent và bảng lịch sử máy. */
    CentralHubFrame(MonitorSession session) {
        super(session, "Central Hub", 5, 1440, 900);
        addControlBar();
        addKpiRow();
        addAgentsTableCard();
        addHistoryCard();
    }

    /** Dựng thanh điều khiển trên cùng: cấu hình cổng Web Dashboard, mở trình duyệt, xuất Excel/PDF và làm mới DB. */
    private void addControlBar() {
        SurfacePanel bar = new SurfacePanel(264, 88, 1152, 108);
        bar.add(UiTheme.label("Web Dashboard tập trung & Xuất báo cáo", 18, 12, 360, 24, 15, UiTheme.WHITE, true));

        bar.add(UiTheme.label("Cổng Web:", 18, 46, 68, 28, 12, UiTheme.MUTED, false));
        webPortField.setBounds(90, 44, 78, 32);
        bar.add(webPortField);

        toggleWebBtn.setBounds(178, 44, 168, 32);
        toggleWebBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        UiTheme.styleButton(toggleWebBtn, UiTheme.BLUE, Color.WHITE);
        toggleWebBtn.addActionListener(e -> toggleWebServer());
        bar.add(toggleWebBtn);

        openBrowserBtn.setBounds(356, 44, 134, 32);
        openBrowserBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(openBrowserBtn, UiTheme.INPUT, UiTheme.WHITE);
        openBrowserBtn.setEnabled(false);
        openBrowserBtn.addActionListener(e -> openInBrowser());
        bar.add(openBrowserBtn);

        JButton excelBtn = new JButton("Xuất Excel (.xlsx)");
        excelBtn.setBounds(650, 44, 154, 32);
        excelBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        UiTheme.styleButton(excelBtn, new Color(18, 72, 54), UiTheme.WHITE);
        excelBtn.addActionListener(e -> chooseAndExport(true));
        bar.add(excelBtn);

        JButton pdfBtn = new JButton("Xuất PDF (.pdf)");
        pdfBtn.setBounds(816, 44, 146, 32);
        pdfBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        UiTheme.styleButton(pdfBtn, new Color(75, 36, 48), UiTheme.WHITE);
        pdfBtn.addActionListener(e -> chooseAndExport(false));
        bar.add(pdfBtn);

        JButton refreshBtn = new JButton("Làm mới DB");
        refreshBtn.setBounds(974, 44, 158, 32);
        refreshBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(refreshBtn, UiTheme.INPUT, UiTheme.WHITE);
        refreshBtn.addActionListener(e -> session.refreshCentralHub());
        bar.add(refreshBtn);

        urlLabel.setBounds(18, 80, 1110, 22);
        bar.add(urlLabel);
        addPageComponent(bar);
    }

    /** Dựng hàng 4 thẻ KPI tổng hợp: số máy online, tổng Download, tổng Upload và trạng thái SQLite. */
    private void addKpiRow() {
        String[] titles = {"Máy trực tuyến / Tổng", "Tổng Download (Online)", "Tổng Upload (Online)", "Cơ sở dữ liệu tập trung"};
        JLabel[] vals = {kpiAgents, kpiDown, kpiUp, kpiDb};
        String[] subs = {"Local + các Agent qua TCP", "Cộng dồn các máy hoạt động", "Cộng dồn các máy hoạt động", ""};
        for (int i = 0; i < 4; i++) {
            SurfacePanel card = new SurfacePanel(264 + 292 * i, 212, 276, 98);
            card.add(UiTheme.label(titles[i], 18, 12, 240, 20, 12, UiTheme.MUTED, false));
            vals[i].setBounds(18, 36, 240, 32);
            card.add(vals[i]);
            JLabel sub = i == 3 ? kpiDbDetail : UiTheme.label(subs[i], 18, 70, 240, 20, 12, UiTheme.MUTED, false);
            sub.setBounds(18, 70, 240, 20);
            card.add(sub);
            addPageComponent(card);
        }
    }

    /** Dựng thẻ bảng danh sách các máy/Agent trong SQLite và đồng bộ lựa chọn với bảng lịch sử bên phải. */
    private void addAgentsTableCard() {
        SurfacePanel card = new SurfacePanel(264, 326, 720, 550);
        card.add(UiTheme.label("Danh sách các máy / Agent trong SQLite", 18, 14, 380, 26, 15, UiTheme.WHITE, true));
        card.add(UiTheme.label("Mở Server ở Socket Test để nhận thêm Agent từ máy khác", 390, 18, 320, 20, 11, UiTheme.MUTED, false));

        styleTable(agentsTable, new int[]{110, 130, 110, 90, 90, 90, 80});
        agentsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        agentsTable.getSelectionModel().addListSelectionListener(e -> {
            // Chỉ tải lịch sử khi thao tác chọn dòng đã kết thúc (tránh bắn nhiều truy vấn lúc kéo chuột).
            if (!e.getValueIsAdjusting()) {
                selectAgent(agentsModel.at(agentsTable.getSelectedRow()));
            }
        });
        card.add(darkTableScroll(agentsTable, 16, 52, 688, 482));
        addPageComponent(card);
    }

    /** Dựng thẻ bảng lịch sử lưu lượng của máy đang được chọn. */
    private void addHistoryCard() {
        SurfacePanel card = new SurfacePanel(1000, 326, 416, 550);
        selectedHostLabel.setBounds(18, 14, 380, 26);
        card.add(selectedHostLabel);

        styleTable(historyTable, new int[]{86, 100, 96, 96});
        card.add(darkTableScroll(historyTable, 16, 52, 384, 482));
        addPageComponent(card);
    }

    /** Tạo {@link JScrollPane} nền tối bo viền {@link UiTheme#EDGE} bọc quanh bảng dữ liệu. */
    private static JScrollPane darkTableScroll(JTable table, int x, int y, int w, int h) {
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBounds(x, y, w, h);
        scroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        scroll.getViewport().setBackground(UiTheme.CARD);
        return scroll;
    }

    /**
     * Áp dụng giao diện Dark Theme dùng chung qua {@link UiTheme#styleDarkTable}
     * và gắn renderer tô màu chữ theo trạng thái kết nối của Agent ("Trực tuyến" / "Ngoại tuyến").
     */
    private void styleTable(JTable table, int[] widths) {
        UiTheme.styleDarkTable(
                table,
                30,
                new Font("Segoe UI", Font.PLAIN, 12),
                new Font("Segoe UI", Font.BOLD, 12),
                widths);

        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected,
                                                           boolean focus, int row, int col) {
                Component c = super.getTableCellRendererComponent(t, value, selected, focus, row, col);
                c.setBackground(selected ? UiTheme.NAV_SELECTED
                        : (row % 2 == 0 ? UiTheme.CARD : new Color(20, 32, 52)));
                String s = value == null ? "" : value.toString();
                if ("Trực tuyến".equals(s)) {
                    c.setForeground(UiTheme.GREEN);
                    setFont(getFont().deriveFont(Font.BOLD));
                } else if ("Ngoại tuyến".equals(s)) {
                    c.setForeground(UiTheme.RED);
                } else {
                    c.setForeground(UiTheme.WHITE);
                }
                setHorizontalAlignment(SwingConstants.LEFT);
                setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
                return c;
            }
        });
    }

    /** Cập nhật lựa chọn máy đang xem và yêu cầu {@link MonitorSession} nạp lịch sử tương ứng. */
    private void selectAgent(AgentStatus agent) {
        if (agent == null) return;
        selectedAgentId = agent.agentId();
        selectedHostLabel.setText("Lịch sử máy: " + agent.displayName());
        session.loadCentralHistory(selectedAgentId);
    }

    /**
     * Cập nhật bảng Agent, tính lại các thẻ KPI tổng hợp và tự động chọn máy đầu tiên nếu chưa chọn máy nào.
     * Được gọi trên EDT từ {@link MonitorSession}.
     */
    void showAgents(List<AgentStatus> agents, String dbStatus, String dbPathText) {
        agentsModel.setRows(agents);
        long online = agents.stream().filter(AgentStatus::online).count();
        double down = agents.stream().filter(AgentStatus::online).mapToDouble(AgentStatus::recvBytesPerSec).sum();
        double up = agents.stream().filter(AgentStatus::online).mapToDouble(AgentStatus::sentBytesPerSec).sum();
        kpiAgents.setText(online + " / " + agents.size());
        // Quy đổi tốc độ từ bytes/giây sang đơn vị hiển thị phù hợp (B/s, KB/s, MB/s).
        kpiDown.setText(TrafficChart.rate(down));
        kpiUp.setText(TrafficChart.rate(up));
        kpiDb.setText(dbStatus);
        kpiDbDetail.setText(dbPathText);

        if (selectedAgentId == null && !agents.isEmpty()) {
            // Tự động chọn dòng đầu tiên để bảng lịch sử bên phải có dữ liệu ngay khi mở màn hình.
            selectAgent(agents.get(0));
        }
        showStatus("Đang giám sát (" + online + " máy)", System.currentTimeMillis());
    }

    /** Cập nhật bảng lịch sử lưu lượng của máy đang được chọn trên EDT. */
    void showHistory(List<AgentStatus.MetricRecord> records) {
        historyModel.setRows(records);
    }

    /** Cập nhật trạng thái nút bật/tắt, khóa ô nhập cổng khi đang chạy và hiển thị danh sách URL truy cập LAN. */
    void showWebState(boolean running, int port, String message) {
        toggleWebBtn.setText(running ? "Dừng Web Dashboard" : "Bật Web Dashboard");
        UiTheme.styleButton(toggleWebBtn, running ? new Color(75, 36, 48) : UiTheme.BLUE, Color.WHITE);
        webPortField.setEnabled(!running);
        openBrowserBtn.setEnabled(running);
        if (running) {
            List<String> urls = WebDashboardServer.listAccessibleUrls(port);
            urlLabel.setText("Đang chạy: " + String.join("   |   ", urls));
            urlLabel.setForeground(UiTheme.GREEN);
        } else {
            urlLabel.setText(message != null ? message : "Web Dashboard đã dừng.");
            urlLabel.setForeground(message != null && message.contains("Lỗi") ? UiTheme.RED : UiTheme.MUTED);
        }
    }

    /**
     * Bật hoặc dừng Web Dashboard HTTP server; kiểm tra cổng người dùng nhập nằm trong khoảng 1..65535 trước khi khởi chạy.
     */
    private void toggleWebServer() {
        if (session.isWebDashboardRunning()) {
            session.stopWebDashboard();
            return;
        }
        try {
            int port = Integer.parseInt(webPortField.getText().trim());
            if (port < 1 || port > 65535) throw new NumberFormatException();
            session.startWebDashboard(port);
        } catch (NumberFormatException ex) {
            // Báo lỗi rõ ràng khi người dùng nhập chữ hoặc cổng ngoài dải TCP hợp lệ.
            JOptionPane.showMessageDialog(this, "Cổng Web phải là số nguyên từ 1 đến 65535.",
                    "Cổng không hợp lệ", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** Mở giao diện Web Dashboard trên trình duyệt mặc định của hệ điều hành nếu hỗ trợ {@link Desktop}. */
    private void openInBrowser() {
        int port = session.webDashboardPort();
        if (port <= 0) return;
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI.create("http://localhost:" + port));
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Không thể mở trình duyệt tự động. Hãy mở: http://localhost:" + port);
        }
    }

    /**
     * Mở hộp thoại chọn nơi lưu tệp, tự động gắn phần mở rộng {@code .xlsx} hoặc {@code .pdf} nếu thiếu
     * và gọi {@link MonitorSession#exportCentralReport} để xuất báo cáo bất đồng bộ.
     */
    private void chooseAndExport(boolean excel) {
        JFileChooser chooser = new JFileChooser();
        String ext = excel ? "xlsx" : "pdf";
        chooser.setFileFilter(new FileNameExtensionFilter(
                excel ? "Excel Workbook (*.xlsx)" : "PDF Document (*.pdf)", ext));
        chooser.setSelectedFile(new File("netmonitor-report." + ext));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        Path path = file.getName().toLowerCase(Locale.ROOT).endsWith("." + ext)
                ? file.toPath()
                : Path.of(file.getAbsolutePath() + "." + ext);
        session.exportCentralReport(path, excel, msg ->
                // Callback hoàn tất được điều phối về EDT trước khi bật JOptionPane.
                JOptionPane.showMessageDialog(this, msg, "Xuất báo cáo",
                        msg.startsWith("Lỗi") ? JOptionPane.ERROR_MESSAGE : JOptionPane.INFORMATION_MESSAGE));
    }

    private static final class AgentsTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Mã máy", "Tên hiển thị", "Card", "Download", "Upload", "Trạng thái", "Cập nhật"};
        private List<AgentStatus> rows = List.of();

        void setRows(List<AgentStatus> next) {
            this.rows = next == null ? List.of() : new ArrayList<>(next);
            fireTableDataChanged();
        }

        AgentStatus at(int row) {
            return (row >= 0 && row < rows.size()) ? rows.get(row) : null;
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int col) { return COLS[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            AgentStatus a = rows.get(row);
            return switch (col) {
                case 0 -> a.agentId();
                case 1 -> a.displayName();
                case 2 -> a.interfaceId();
                case 3 -> TrafficChart.rate(a.recvBytesPerSec());
                case 4 -> TrafficChart.rate(a.sentBytesPerSec());
                case 5 -> a.online() ? "Trực tuyến" : "Ngoại tuyến";
                case 6 -> MonitorFrame.formatTime(a.lastSeenMillis());
                default -> "";
            };
        }
    }

    private static final class HistoryTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Thời gian", "Card", "Download", "Upload"};
        private List<AgentStatus.MetricRecord> rows = List.of();

        void setRows(List<AgentStatus.MetricRecord> next) {
            if (next == null) {
                this.rows = List.of();
            } else {
                // Đảo ngược để mẫu mới nhất nằm trên cùng cho dễ theo dõi.
                List<AgentStatus.MetricRecord> rev = new ArrayList<>();
                int start = Math.max(0, next.size() - 60);
                for (int i = next.size() - 1; i >= start; i--) {
                    rev.add(next.get(i));
                }
                this.rows = rev;
            }
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int col) { return COLS[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            AgentStatus.MetricRecord m = rows.get(row);
            return switch (col) {
                case 0 -> MonitorFrame.formatTime(m.timestampMillis());
                case 1 -> m.interfaceId();
                case 2 -> TrafficChart.rate(m.recvBytesPerSec());
                case 3 -> TrafficChart.rate(m.sentBytesPerSec());
                default -> "";
            };
        }
    }
}
