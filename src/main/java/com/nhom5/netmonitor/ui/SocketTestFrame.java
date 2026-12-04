package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.network.SocketService;
import java.awt.Color;
import java.awt.Font;
import java.awt.BasicStroke;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JOptionPane;
import javax.swing.table.DefaultTableModel;

/** Original Socket Test controls backed by the session TCP service. */
public final class SocketTestFrame extends MonitorFrame {
    private final JLabel statusText = UiTheme.label("Chưa kết nối", 20, 46, 220, 30, 19, UiTheme.MUTED, true);
    private final JLabel sidebarStatus = UiTheme.label("●  Chưa kết nối", 20, 362, 320, 28, 11, UiTheme.MUTED, false);

    private final JLabel count = UiTheme.label("0 bản ghi", 250, 18, 100, 28, 12, UiTheme.MUTED, false);
    private JLabel transferValue;
    private JLabel transferFooter;
    private JLabel latencyValue;
    private JLabel latencyFooter;
    private JPanel emptyState;
    private JScrollPane logScroll;
    private String shortStatus = "Chưa kết nối";
    private long statusTimestamp;
    private long transferBytes;
    private long firstTransferAt;
    private final DefaultTableModel model = new DefaultTableModel(
            new String[]{"Thời gian", "Loại", "Nội dung", "Dung lượng", "Tốc độ card"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };

    SocketTestFrame(MonitorSession session) {
        super(session, "Socket Test", 3, 1440, 900);
        showStatus("TCP · Chờ kết nối", 0);
        addConfiguration();
        addSummaryCards();
        addLogPanel();
    }

    private void addConfiguration() {
        SurfacePanel config = new SurfacePanel(264, 88, 360, 400);
        config.add(UiTheme.label("Cấu hình kết nối", 20, 20, 300, 28, 17, UiTheme.WHITE, true));
        config.add(UiTheme.label("Chế độ", 20, 55, 120, 24, 12, UiTheme.MUTED, false));
        JPanel mode = new JPanel(null); mode.setBounds(20, 80, 320, 36); mode.setBackground(UiTheme.INPUT); mode.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        JRadioButton server = new JRadioButton("Server"), client = new JRadioButton("Client", true);
        for (JRadioButton radio : new JRadioButton[]{server, client}) {
            radio.setBounds(radio == server ? 0 : 160, 0, 160, 36); radio.setHorizontalAlignment(JLabel.CENTER);
            radio.setForeground(radio.isSelected() ? Color.WHITE : UiTheme.MUTED); radio.setBackground(radio.isSelected() ? UiTheme.BLUE : UiTheme.INPUT);
            radio.setFont(new Font("Segoe UI", Font.PLAIN, 13)); UiTheme.styleButton(radio, UiTheme.INPUT, Color.WHITE); radio.setForeground(radio.isSelected() ? Color.WHITE : UiTheme.MUTED); mode.add(radio);
        }
        ButtonGroup group = new ButtonGroup(); group.add(server); group.add(client);
        config.add(mode);
        config.add(UiTheme.label("Địa chỉ IP", 20, 126, 200, 22, 12, UiTheme.MUTED, false));
        JTextField ip = field("192.168.1.30"); ip.setBounds(20, 153, 320, 36); config.add(ip);
        config.add(UiTheme.label("Port", 20, 194, 200, 22, 12, UiTheme.MUTED, false));
        JTextField port = field("5000"); port.setBounds(20, 221, 320, 36); config.add(port);
        JButton connect = actionButton("Connect", 20, 285, 150, 36, UiTheme.BLUE, Color.WHITE);
        JButton disconnect = actionButton("Disconnect", 186, 285, 154, 36, UiTheme.CARD, new Color(151, 66, 76));
        server.addActionListener(e -> ip.setEnabled(false));
        client.addActionListener(e -> ip.setEnabled(true));
        connect.addActionListener(e -> {
            String host = ip.getText().strip();
            boolean listening = server.isSelected();
            int number;
            try {
                number = Integer.parseInt(port.getText().strip());
                if (number < 1 || number > 65535 || (!listening && host.isEmpty())) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException invalid) {
                JOptionPane.showMessageDialog(this, "Nhập địa chỉ máy chủ và port từ 1 đến 65535.");
                return;
            }
            session.runSocketAction(() -> {
                if (listening) session.socket.startServer(number);
                else session.socket.connect(host, number);
            });
        });
        disconnect.addActionListener(e -> session.runSocketAction(session.socket::stop));
        config.add(connect); config.add(disconnect);
        config.add(UiTheme.label("Trạng thái", 20, 338, 120, 30, 13, UiTheme.MUTED, false));
        sidebarStatus.setBounds(20, 362, 320, 28); config.add(sidebarStatus);
        addPageComponent(config);
    }

    private void addSummaryCards() {
        addPageComponent(summaryCard(640, "Trạng thái", "Chưa kết nối", "--", 0, 240));
        addPageComponent(summaryCard(900, "Tốc độ truyền", "--", "Trung bình -- MB/s", 1, 240));
        addPageComponent(summaryCard(1160, "Độ trễ", "--", "Cao nhất -- ms", 2, 240));
    }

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

    private void addLogPanel() {
        SurfacePanel log = new SurfacePanel(640, 216, 776, 680);
        log.add(UiTheme.label("Nhật ký truyền dữ liệu", 20, 18, 230, 28, 16, UiTheme.WHITE, true));
        log.add(count);
        JButton clear = actionButton("Xóa nhật ký", 592, 18, 164, 36, UiTheme.CARD, UiTheme.MUTED);
        log.add(clear);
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
        emptyState = createEmptyState();
        emptyState.setBounds(140, 295, 496, 120);
        log.add(emptyState);
        log.setComponentZOrder(emptyState, 0);
        clear.addActionListener(e -> {
            model.setRowCount(0);
            count.setText("0 bản ghi");
            emptyState.setVisible(true);
        });
        logScroll = scroll;
        addPageComponent(log);
    }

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

    void showSocketStatus(String status) {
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

    void refreshHeaderStatus() {
        showStatus("Đang giám sát", statusTimestamp);
    }

    void appendEvent(SocketService.Event event) {
        if (model.getRowCount() >= 500) model.removeRow(0);
        SocketService.Metrics sample = event.metrics();
        String rate = sample == null ? "--" : TrafficChart.rate(sample.recvBytesPerSec())
                + " ↓ / " + TrafficChart.rate(sample.sentBytesPerSec()) + " ↑";
        model.addRow(new Object[] {formatTime(System.currentTimeMillis()), event.type(), event.message(),
            event.bytes() > 0 ? event.bytes() + " B" : "--", rate});
        count.setText(model.getRowCount() + " bản ghi");
        emptyState.setVisible(false);
        if (event.bytes() > 0) {
            long now = System.currentTimeMillis();
            if (firstTransferAt == 0) firstTransferAt = now;
            transferBytes += event.bytes();
            double seconds = Math.max(1.0, (now - firstTransferAt) / 1000.0);
            double bytesPerSecond = transferBytes / seconds;
            transferValue.setText(TrafficChart.rate(bytesPerSecond));
            transferFooter.setText("Trung bình " + TrafficChart.rate(bytesPerSecond));
        }
        logScroll.revalidate();
        logScroll.repaint();
    }

    private static JTextField field(String text) {
        JTextField field = new JTextField(text); field.setBackground(UiTheme.INPUT); field.setForeground(UiTheme.WHITE);
        field.setCaretColor(UiTheme.WHITE); field.setFont(new Font("Consolas", Font.PLAIN, 13));
        field.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(UiTheme.EDGE), BorderFactory.createEmptyBorder(0, 12, 0, 8)));
        return field;
    }

    private static JButton actionButton(String text, int x, int y, int w, int h, Color bg, Color fg) {
        JButton b = new JButton(text);
        b.setBounds(x, y, w, h);
        b.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        UiTheme.styleButton(b, bg, fg);
        return b;
    }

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

    public static void main(String[] args) { MonitorSession.launch(3); }
}
