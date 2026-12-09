package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.network.SocketService;
import com.nhom5.netmonitor.ui.UiTheme.SurfacePanel;
import java.awt.Color;
import java.awt.Font;
import java.awt.BasicStroke;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JOptionPane;
import javax.swing.table.DefaultTableModel;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Màn hình Socket Test (tab thứ tư) dùng để kiểm thử kết nối TCP theo mô hình Server/Client,
 * đo tốc độ truyền khối dữ liệu (1 / 8 / 32 / 64 MB) kèm độ trễ RTT, xem nhật ký và ghi/xuất CSV.
 */
public final class SocketTestFrame extends MonitorFrame {
    // Nhãn trạng thái hiển thị trên thẻ tóm tắt phía trên và ở khung cấu hình bên trái
    private final JLabel statusText = UiTheme.label("Chưa kết nối", 20, 46, 220, 30, 19, UiTheme.MUTED, true);
    private final JLabel sidebarStatus = UiTheme.label("●  Chưa kết nối", 20, 362, 320, 28, 11, UiTheme.MUTED, false);

    private final JLabel count = UiTheme.label("0 / 500 bản ghi", 260, 18, 170, 28, 12, UiTheme.MUTED, false);
    private JLabel transferValue;
    private JLabel transferFooter;
    private JLabel latencyValue;
    private JLabel latencyFooter;
    private JPanel emptyState;
    private JScrollPane logScroll;
    private String shortStatus = "Chưa kết nối";
    private long statusTimestamp;
    // Các biến tích lũy tổng byte, tổng thời gian (ns) và RTT lớn nhất qua nhiều lần đo trong cùng 1 phiên kết nối
    private long transferBytes;
    private long transferNanos;
    private double maxRtt;
    private final JLabel csvStatus = UiTheme.label("Chưa ghi CSV", 20, 104, 320, 24, 11, UiTheme.MUTED, false);
    private JButton startCsv;
    private JButton stopCsv;
    private JButton measureButton;
    private JLabel measureHint;
    // Bảng nhật ký chỉ đọc (không cho sửa ô trực tiếp), giữ tối đa 500 dòng gần nhất trên UI
    private final DefaultTableModel model = new DefaultTableModel(
            new String[]{"Thời gian", "Loại", "Nội dung", "Dung lượng", "Tốc độ / RTT"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };

    /** Khởi tạo 5 khu vực của màn hình Socket Test: cấu hình, thẻ tóm tắt, nhật ký, đo khối và ghi CSV. */
    SocketTestFrame(MonitorSession session) {
        super(session, "Socket Test", 3, 1440, 900);
        showStatus("TCP · Chờ kết nối", 0);
        addConfiguration();
        addSummaryCards();
        addLogPanel();
        addMeasurementControls();
        addCsvControls();
    }

    /** Tạo khung cấu hình chế độ Server/Client, nhập IP/Port, kiểm tra hợp lệ và nút Connect/Disconnect. */
    private void addConfiguration() {
        SurfacePanel config = new SurfacePanel(264, 88, 360, 400);
        config.add(UiTheme.label("Cấu hình kết nối", 20, 20, 300, 28, 17, UiTheme.WHITE, true));
        config.add(UiTheme.label("Chế độ", 20, 55, 120, 24, 12, UiTheme.MUTED, false));
        JPanel mode = new JPanel(null); mode.setBounds(20, 80, 320, 36); mode.setBackground(UiTheme.INPUT); mode.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        JRadioButton server = new JRadioButton("Server"), client = new JRadioButton("Client", true);
        server.setToolTipText("Khởi động TCP Server và chờ nhiều Client kết nối");
        client.setToolTipText("Kết nối tới IP và Port của Server đang chạy");
        for (JRadioButton radio : new JRadioButton[]{server, client}) {
            radio.setBounds(radio == server ? 0 : 160, 0, 160, 36);
            radio.setHorizontalAlignment(JLabel.CENTER);
            radio.setFont(new Font("Segoe UI", Font.PLAIN, 13));
            UiTheme.styleButton(radio, UiTheme.INPUT, Color.WHITE);
            mode.add(radio);
        }
        ButtonGroup group = new ButtonGroup(); group.add(server); group.add(client);
        config.add(mode);
        config.add(UiTheme.label("Địa chỉ IP", 20, 126, 200, 22, 12, UiTheme.MUTED, false));
        JTextField ip = UiTheme.textField("127.0.0.1"); ip.setBounds(20, 153, 320, 36); config.add(ip);
        ip.setToolTipText("IP máy chạy Server; dùng 127.0.0.1 khi thử trên cùng máy");
        config.add(UiTheme.label("Port", 20, 194, 200, 22, 12, UiTheme.MUTED, false));
        JTextField port = UiTheme.textField("5000"); port.setBounds(20, 221, 320, 36); config.add(port);
        port.setToolTipText("Client và Server phải sử dụng cùng cổng TCP (1–65535)");
        JButton connect = actionButton("Connect", 20, 285, 150, 36, UiTheme.BLUE, Color.WHITE);
        JButton disconnect = actionButton("Disconnect", 186, 285, 154, 36, UiTheme.CARD, new Color(151, 66, 76));
        // Ở chế độ Server, socket lắng nghe trên máy hiện tại nên khóa ô nhập IP đích
        server.addActionListener(e -> ip.setEnabled(false));
        client.addActionListener(e -> ip.setEnabled(true));
        connect.addActionListener(e -> {
            String host = ip.getText().strip();
            boolean listening = server.isSelected();
            int number;
            // Kiểm tra Port phải là số nguyên trong khoảng [1..65535] và Client bắt buộc phải nhập IP/host
            try {
                number = Integer.parseInt(port.getText().strip());
                if (number < 1 || number > 65535 || (!listening && host.isEmpty())) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException invalid) {
                JOptionPane.showMessageDialog(this, "Nhập địa chỉ máy chủ và port từ 1 đến 65535.");
                return;
            }
            resetMeasurements();
            // Thực thi thao tác mạng trên luồng nền của MonitorSession để tránh treo giao diện Swing
            session.runSocketAction(() -> {
                if (listening) session.socket.startServer(number);
                else session.socket.connect(host, number);
            });
        });
        disconnect.addActionListener(e -> {
            resetMeasurements();
            session.runSocketAction(session.socket::stop);
        });
        config.add(connect); config.add(disconnect);
        config.add(UiTheme.label("Trạng thái", 20, 338, 120, 30, 13, UiTheme.MUTED, false));
        sidebarStatus.setBounds(20, 362, 320, 28); config.add(sidebarStatus);
        addPageComponent(config);
    }

    /** Tạo khung chọn kích thước khối dữ liệu (1 / 8 / 32 / 64 MB) và nút bắt đầu đo tốc độ + RTT. */
    private void addMeasurementControls() {
        SurfacePanel panel = new SurfacePanel(264, 504, 360, 174);
        panel.add(UiTheme.label("Đo truyền khối và RTT", 20, 16, 320, 26, 16, UiTheme.WHITE, true));
        JComboBox<String> size = new JComboBox<>(new String[]{"1 MB", "8 MB", "32 MB", "64 MB"});
        size.setSelectedIndex(1); // Mặc định chọn 8 MB cho bài đo cân bằng giữa tốc độ và độ ổn định
        size.setBounds(20, 52, 320, 32);
        size.setBackground(UiTheme.INPUT);
        size.setForeground(UiTheme.WHITE);
        size.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        size.setToolTipText("Kích thước dữ liệu thật; 1 MB = 1.000.000 byte");
        panel.add(size);
        measureButton = actionButton("Đo tốc độ + RTT", 20, 94, 320, 34, UiTheme.BLUE, Color.WHITE);
        measureButton.setToolTipText("Client gửi PING rồi truyền khối tới Server; Disconnect để hủy");
        measureButton.addActionListener(e -> {
            // Quy đổi lựa chọn ComboBox sang số byte thập phân (1 MB = 1_000_000 byte)
            long bytes = new long[]{1_000_000, 8_000_000, 32_000_000, 64_000_000}[size.getSelectedIndex()];
            showMeasurementBusy(true);
            session.measureSocket(bytes);
        });
        panel.add(measureButton);
        measureHint = UiTheme.label("Chạy ở Client đã kết nối · Disconnect để hủy", 20, 137, 320, 24,
                11, UiTheme.MUTED, false);
        panel.add(measureHint);
        addPageComponent(panel);
    }

    /** Khóa/mở nút đo và đổi dòng gợi ý khi đang có một phiên truyền khối chạy nền. */
    void showMeasurementBusy(boolean busy) {
        measureButton.setEnabled(!busy);
        measureHint.setText(busy ? "Đang đo đường truyền… Disconnect để hủy"
                : "Chạy ở Client đã kết nối · Disconnect để hủy");
    }

    /** Tạo khung điều khiển ghi nhật ký CSV trực tiếp (lưu mọi sự kiện mới, không bị giới hạn 500 dòng của bảng). */
    private void addCsvControls() {
        SurfacePanel panel = new SurfacePanel(264, 694, 360, 202);
        panel.add(UiTheme.label("Ghi nhật ký CSV", 20, 16, 320, 26, 16, UiTheme.WHITE, true));
        startCsv = actionButton("Bắt đầu ghi", 20, 56, 150, 34, UiTheme.BLUE, Color.WHITE);
        stopCsv = actionButton("Dừng ghi", 186, 56, 154, 34, UiTheme.CARD, UiTheme.MUTED);
        stopCsv.setEnabled(false);
        startCsv.setToolTipText("Ghi mọi sự kiện mới vào tệp CSV, kể cả khi bảng vượt 500 dòng");
        startCsv.addActionListener(e -> {
            // Chế độ ghi trực tiếp bắt buộc chọn tệp mới (allowOverwrite = false) để tránh mất nhật ký cũ
            Path path = chooseCsv("Chọn tệp CSV mới", "socket-live.csv", false);
            if (path == null) return;
            startCsv.setEnabled(false);
            csvStatus.setText("Đang mở tệp CSV…");
            session.startSocketCsv(path);
        });
        stopCsv.addActionListener(e -> {
            stopCsv.setEnabled(false);
            session.stopSocketCsv();
        });
        panel.add(startCsv);
        panel.add(stopCsv);
        panel.add(csvStatus);
        panel.add(UiTheme.label("Ghi liên tục không giới hạn 500 dòng của bảng.", 20, 141, 320, 22,
                11, UiTheme.MUTED, false));
        panel.add(UiTheme.label("Xuất CSV: lưu tối đa 500 bản ghi đang hiển thị.", 20, 165, 320, 22,
                11, UiTheme.MUTED, false));
        addPageComponent(panel);
    }

    /**
     * Mở hộp thoại chọn đường dẫn tệp CSV, tự động thêm đuôi {@code .csv} nếu thiếu
     * và kiểm tra quy tắc ghi đè tùy theo chế độ ({@code allowOverwrite}).
     */
    private Path chooseCsv(String title, String filename, boolean allowOverwrite) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new FileNameExtensionFilter("CSV (*.csv)", "csv"));
        chooser.setSelectedFile(new java.io.File(filename));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return null;
        Path path = chooser.getSelectedFile().toPath().toAbsolutePath();
        if (!path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
            path = path.resolveSibling(path.getFileName() + ".csv");
        }
        if (Files.exists(path)) {
            if (!allowOverwrite) {
                JOptionPane.showMessageDialog(this, "Hãy chọn tên tệp mới để bắt đầu ghi CSV.");
                return null;
            }
            if (JOptionPane.showConfirmDialog(this, "Ghi đè tệp " + path.getFileName() + "?",
                    "Xuất CSV", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return null;
        }
        return path;
    }

    /** Cập nhật trạng thái nút Bắt đầu/Dừng ghi và dòng trạng thái tệp CSV đang ghi. */
    void showCsvState(boolean recording, String message) {
        startCsv.setEnabled(!recording);
        stopCsv.setEnabled(recording);
        csvStatus.setText(message);
        csvStatus.setToolTipText(message);
    }

    /** Hiển thị hộp thoại thông báo phản hồi từ luồng xử lý socket. */
    void showSocketMessage(String message) {
        JOptionPane.showMessageDialog(this, message);
    }

    /** Tạo 3 thẻ tóm tắt phía trên bảng nhật ký: Trạng thái, Tốc độ truyền và Độ trễ (RTT). */
    private void addSummaryCards() {
        addPageComponent(summaryCard(640, "Trạng thái", "Chưa kết nối", "--", 0, 240));
        addPageComponent(summaryCard(900, "Tốc độ truyền", "--", "Trung bình -- MB/s", 1, 240));
        addPageComponent(summaryCard(1160, "Độ trễ", "--", "Cao nhất -- ms", 2, 240));
    }

    /** Dựng từng thẻ tóm tắt theo loại {@code type}: 0 = trạng thái, 1 = tốc độ truyền, 2 = độ trễ RTT. */
    private SurfacePanel summaryCard(int x, String title, String value, String footer, int type, int width) {
        SurfacePanel card = new SurfacePanel(x, 88, width, 112);
        card.add(UiTheme.label(title, 20, 18, 210, 20, 12, UiTheme.MUTED, false));
        if (type == 0) {
            card.add(statusText);
            card.add(UiTheme.label(footer, 20, 78, 220, 22, 12, UiTheme.MUTED, false));
        } else if (type == 1) {
            transferValue = UiTheme.label(value, 20, 48, 210, 30, 23, UiTheme.MUTED, true);
            transferFooter = UiTheme.label(footer, 20, 78, 220, 22, 12, UiTheme.MUTED, false);
            card.add(transferValue);
            card.add(transferFooter);
        } else {
            latencyValue = UiTheme.label(value, 20, 48, 210, 30, 23, UiTheme.MUTED, true);
            latencyFooter = UiTheme.label(footer, 20, 78, 220, 22, 12, UiTheme.MUTED, false);
            card.add(latencyValue);
            card.add(latencyFooter);
        }
        return card;
    }

    /** Tạo khu vực bảng nhật ký truyền dữ liệu kèm nút Xuất CSV, Xóa nhật ký và màn hình trống ban đầu. */
    private void addLogPanel() {
        SurfacePanel log = new SurfacePanel(640, 216, 776, 680);
        log.add(UiTheme.label("Nhật ký truyền dữ liệu", 20, 18, 230, 28, 16, UiTheme.WHITE, true));
        log.add(count);
        JButton clear = actionButton("Xóa nhật ký", 592, 18, 164, 36, UiTheme.CARD, UiTheme.MUTED);
        log.add(clear);
        JButton export = actionButton("Xuất CSV", 444, 18, 136, 36, UiTheme.CARD, UiTheme.MUTED);
        export.setToolTipText("Xuất tối đa 500 bản ghi đang hiển thị; dùng Ghi CSV để giữ toàn bộ phiên");
        export.addActionListener(e -> {
            Path path = chooseCsv("Xuất bảng nhật ký", "socket-export.csv", true);
            if (path != null) session.exportSocketCsv(path);
        });
        log.add(export);
        JTable table = new JTable(model);
        table.setRowHeight(36); table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS); table.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        table.setBackground(UiTheme.CARD); table.setForeground(UiTheme.WHITE); table.setGridColor(UiTheme.EDGE);
        table.getTableHeader().setPreferredSize(new java.awt.Dimension(1, 40));
        table.getTableHeader().setBackground(UiTheme.SIDEBAR); table.getTableHeader().setForeground(UiTheme.MUTED);
        table.getTableHeader().setFont(new Font("Segoe UI", Font.PLAIN, 12)); table.getTableHeader().setReorderingAllowed(false);
        JScrollPane scroll = new JScrollPane(table); scroll.setBounds(1, 64, 774, 614); scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        scroll.getViewport().setBackground(UiTheme.CARD); scroll.setBackground(UiTheme.CARD); log.add(scroll);
        table.getColumnModel().getColumn(0).setPreferredWidth(65);
        table.getColumnModel().getColumn(1).setPreferredWidth(85);
        table.getColumnModel().getColumn(2).setPreferredWidth(340);
        table.getColumnModel().getColumn(3).setPreferredWidth(80);
        table.getColumnModel().getColumn(4).setPreferredWidth(210);

        // Đặt lớp phủ emptyState lên trên cùng (z-order = 0) khi bảng chưa có bản ghi nào
        emptyState = createEmptyState();
        emptyState.setBounds(140, 295, 496, 120);
        log.add(emptyState);
        log.setComponentZOrder(emptyState, 0);
        clear.addActionListener(e -> {
            model.setRowCount(0);
            session.clearSocketEvents();
            count.setText("0 / 500 bản ghi");
            emptyState.setVisible(true);
        });
        logScroll = scroll;
        addPageComponent(log);
    }

    /** Tạo lớp phủ hiển thị biểu tượng hộp thư trống và hướng dẫn khi chưa có sự kiện socket nào. */
    private JPanel createEmptyState() {
        JPanel state = new JPanel(new java.awt.GridBagLayout());
        state.setOpaque(false);
        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new javax.swing.BoxLayout(content, javax.swing.BoxLayout.Y_AXIS));
        JLabel icon = new JLabel(new InboxIcon());
        icon.setAlignmentX(CENTER_ALIGNMENT);
        JLabel message = UiTheme.label("Chưa có dữ liệu truyền. Nhấn Connect để bắt đầu.",
                0, 0, 430, 24, 12, UiTheme.MUTED, false);
        message.setHorizontalAlignment(JLabel.CENTER);
        message.setAlignmentX(CENTER_ALIGNMENT);
        content.add(icon);
        content.add(javax.swing.Box.createVerticalStrut(12));
        content.add(message);
        state.add(content);
        return state;
    }

    /**
     * Cập nhật trạng thái kết nối TCP trên thẻ tóm tắt, khung bên trái và thanh tiêu đề.
     * Tự động đặt lại số liệu đo cũ khi bắt đầu phiên kết nối mới, ngắt kết nối hoặc gặp lỗi.
     */
    void showSocketStatus(String status) {
        if (status.startsWith("Đang kết nối") || status.startsWith("Đang khởi động")
                || status.startsWith("Đã ngắt") || status.startsWith("Lỗi") || status.startsWith("Mất")) {
            resetMeasurements();
        }
        String shortStatus = status.startsWith("Server") ? "Đang lắng nghe"
                : status.startsWith("Đã kết nối") ? "Đã kết nối"
                : status.startsWith("Lỗi") || status.startsWith("Mất") ? "Lỗi kết nối"
                : status.startsWith("Đang") ? status : "Chưa kết nối";
        this.shortStatus = shortStatus;
        statusTimestamp = System.currentTimeMillis();
        statusText.setText(shortStatus);
        statusText.setForeground(shortStatus.startsWith("Lỗi") ? UiTheme.RED
                : shortStatus.equals("Đã kết nối") || shortStatus.equals("Đang lắng nghe")
                        ? UiTheme.GREEN : UiTheme.MUTED);
        sidebarStatus.setText(status);
        sidebarStatus.setToolTipText(status);
        refreshHeaderStatus();
    }

    /** Đồng bộ trạng thái TCP ngắn gọn lên thanh trạng thái chung ở góc trên màn hình. */
    void refreshHeaderStatus() {
        showStatus("TCP · " + shortStatus, statusTimestamp);
    }

    /**
     * Thêm một sự kiện vào bảng nhật ký (giữ tối đa 500 dòng theo kiểu hàng đợi FIFO)
     * và cập nhật thẻ tốc độ truyền trung bình / độ trễ RTT nếu sự kiện chứa kết quả đo khối.
     */
    void appendEvent(SocketService.Event event) {
        if (event.type().startsWith("Lỗi")) showMeasurementBusy(false);
        if (model.getRowCount() >= 500) model.removeRow(0);
        SocketService.Metrics sample = event.metrics();
        String rate = sample == null ? "--" : TrafficChart.rate(sample.recvBytesPerSec())
                + " ↓ / " + TrafficChart.rate(sample.sentBytesPerSec()) + " ↑";
        SocketService.TransferResult result = event.result();
        if (result != null) {
            rate = String.format(Locale.ROOT, "%.2f MB/s", result.megabytesPerSecond());
            if (result.rttMillis() >= 0) rate += String.format(Locale.ROOT, " · RTT %.3f ms", result.rttMillis());
        }
        model.addRow(new Object[] {formatTime(event.timestampMillis()), event.type(), event.message(),
            event.bytes() > 0 ? event.bytes() + " B" : "--", rate});
        count.setText(model.getRowCount() + " / 500 bản ghi");
        emptyState.setVisible(false);
        if (result != null) {
            showMeasurementBusy(false);
            // Cộng dồn tổng byte và tổng thời gian (nanosecond) của mọi lần đo trong phiên để tính tốc độ trung bình chuẩn theo thời gian.
            transferBytes += result.payloadBytes();
            transferNanos += result.durationNanos();
            transferValue.setText(String.format(Locale.ROOT, "%.2f MB/s", result.megabytesPerSecond()));
            transferValue.setForeground(UiTheme.GREEN);
            // Đổi (byte / nanosecond) sang MB/s thập phân (1 MB = 10^6 byte, 1 s = 10^9 ns):
            // (bytes / 10^6) / (nanos / 10^9) = bytes * 1000.0 / nanos
            double average = transferNanos > 0 ? transferBytes * 1000.0 / transferNanos : 0;
            transferFooter.setText(String.format(Locale.ROOT, "Trung bình %.2f MB/s", average));
            if (result.rttMillis() >= 0) {
                maxRtt = Math.max(maxRtt, result.rttMillis());
                latencyValue.setText(String.format(Locale.ROOT, "%.3f ms", result.rttMillis()));
                latencyValue.setForeground(UiTheme.GREEN);
                latencyFooter.setText(String.format(Locale.ROOT, "Cao nhất %.3f ms", maxRtt));
            } else {
                // Phía Server chỉ nhận khối dữ liệu nên không đo RTT (PING/PONG do Client khởi xướng)
                latencyValue.setText("--");
                latencyFooter.setText("RTT hiển thị ở Client");
            }
        }
        logScroll.revalidate();
        logScroll.repaint();
    }

    /** Đặt lại các bộ đếm tích lũy và nhãn tốc độ/độ trễ về trạng thái ban đầu khi đổi phiên kết nối. */
    private void resetMeasurements() {
        if (measureButton != null) showMeasurementBusy(false);
        transferBytes = 0;
        transferNanos = 0;
        maxRtt = 0;
        if (transferValue == null) return;
        transferValue.setText("--");
        transferValue.setForeground(UiTheme.MUTED);
        transferFooter.setText("Trung bình -- MB/s");
        latencyValue.setText("--");
        latencyValue.setForeground(UiTheme.MUTED);
        latencyFooter.setText("Cao nhất -- ms");
    }

    /** Hàm tiện ích tạo nút hành động theo tọa độ cố định và bảng màu giao diện chung. */
    private static JButton actionButton(String text, int x, int y, int w, int h, Color bg, Color fg) {
        JButton b = new JButton(text);
        b.setBounds(x, y, w, h);
        b.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        UiTheme.styleButton(b, bg, fg);
        return b;
    }

    /** Biểu tượng vector khay trống (48x48) tự vẽ bằng Java 2D cho trạng thái chưa có nhật ký. */
    private static final class InboxIcon implements Icon {
        @Override public int getIconWidth() { return 48; }
        @Override public int getIconHeight() { return 48; }

        @Override public void paintIcon(java.awt.Component component, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.translate(x, y);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(UiTheme.EDGE);
            g.drawRoundRect(1, 1, 45, 45, 9, 9);
            g.setColor(UiTheme.MUTED);
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D tray = new Path2D.Double();
            tray.moveTo(12, 25); tray.lineTo(17, 25); tray.lineTo(20, 20);
            tray.lineTo(28, 20); tray.lineTo(31, 25); tray.lineTo(36, 25);
            tray.lineTo(36, 33); tray.lineTo(12, 33); tray.closePath();
            g.draw(tray);
            g.dispose();
        }
    }

    /** Điểm khởi chạy độc lập mở trực tiếp màn hình Socket Test (tab 3). */
    public static void main(String[] args) { MonitorSession.launch(3); }
}
