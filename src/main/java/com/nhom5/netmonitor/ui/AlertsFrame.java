package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.alert.AlertConfig;
import com.nhom5.netmonitor.alert.AlertEvent;
import com.nhom5.netmonitor.ui.UiTheme.SurfacePanel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Màn hình Cảnh báo &amp; Phát hiện bất thường (Hướng cải tiến 2).
 * <p>
 * Gồm 3 vùng chức năng chính trên bố cục 1440x900:
 * <ul>
 *   <li>Thẻ cấu hình quy tắc cảnh báo băng thông, phát hiện quét port theo cửa sổ thời gian và kênh thông báo (SystemTray, Telegram Bot API).</li>
 *   <li>Thẻ quản lý danh sách IP đen (Blacklist) hỗ trợ IP đơn, tiền tố {@code *} và CIDR.</li>
 *   <li>Thẻ nhật ký cảnh báo thời gian thực cho phép đánh dấu đã đọc hoặc xóa nhật ký.</li>
 * </ul>
 */
public final class AlertsFrame extends MonitorFrame {
    private final JCheckBox bwEnabled = darkCheckBox("Cảnh báo băng thông", true);
    private final JTextField downThreshold = UiTheme.textField("25.0");
    private final JTextField upThreshold = UiTheme.textField("10.0");
    private final JTextField usageThreshold = UiTheme.textField("80.0");

    private final JCheckBox scanEnabled = darkCheckBox("Phát hiện quét port", true);
    private final JTextField scanPorts = UiTheme.textField("10");
    private final JTextField scanWindow = UiTheme.textField("30");
    private final JTextField cooldownField = UiTheme.textField("15");

    private final JCheckBox trayEnabled = darkCheckBox("Thông báo SystemTray", true);
    private final JCheckBox telegramEnabled = darkCheckBox("Gửi Telegram Bot", false);
    private final JTextField telegramToken = UiTheme.textField("");
    private final JTextField telegramChatId = UiTheme.textField("");
    private final JLabel notifyFeedback = UiTheme.label("", 0, 0, 520, 22, 12, UiTheme.MUTED, false);

    private final JCheckBox blacklistEnabled = darkCheckBox("Bật lọc danh sách IP đen", true);
    private final JTextField blacklistInput = UiTheme.textField("");
    private final DefaultListModel<String> blacklistModel = new DefaultListModel<>();
    private final JList<String> blacklistList = new JList<>(blacklistModel);

    private final AlertTableModel tableModel = new AlertTableModel();
    private final JTable alertTable = new JTable(tableModel);
    private final JLabel alertCountLabel = UiTheme.label("0 cảnh báo", 0, 0, 260, 24, 13, UiTheme.MUTED, false);

    /** Khởi tạo màn hình Cảnh báo &amp; Bảo mật và nạp cấu hình ban đầu từ {@link MonitorSession}. */
    AlertsFrame(MonitorSession session) {
        super(session, "Alerts & Security", 4, 1440, 900);
        addConfigPanel();
        addBlacklistPanel();
        addAlertsLogPanel();
        loadConfig(session.alertConfig());
    }

    /** Dựng thẻ trên cùng: cấu hình ngưỡng băng thông, quét port, SystemTray, Telegram Bot và các nút kiểm thử. */
    private void addConfigPanel() {
        SurfacePanel card = new SurfacePanel(264, 88, 1152, 174);
        card.add(UiTheme.label("Quy tắc cảnh báo & Kênh thông báo", 20, 12, 360, 24, 15, UiTheme.WHITE, true));

        // Cột trái: Ngưỡng băng thông & Quét port
        bwEnabled.setBounds(20, 44, 175, 28);
        card.add(bwEnabled);
        card.add(UiTheme.label("Down (MB/s):", 202, 46, 86, 24, 12, UiTheme.MUTED, false));
        downThreshold.setBounds(290, 44, 68, 28);
        card.add(downThreshold);
        card.add(UiTheme.label("Up (MB/s):", 368, 46, 70, 24, 12, UiTheme.MUTED, false));
        upThreshold.setBounds(440, 44, 68, 28);
        card.add(upThreshold);
        card.add(UiTheme.label("Tải (%):", 518, 46, 52, 24, 12, UiTheme.MUTED, false));
        usageThreshold.setBounds(572, 44, 62, 28);
        card.add(usageThreshold);

        scanEnabled.setBounds(20, 82, 175, 28);
        card.add(scanEnabled);
        card.add(UiTheme.label("Số port >=:", 202, 84, 80, 24, 12, UiTheme.MUTED, false));
        scanPorts.setBounds(290, 82, 68, 28);
        card.add(scanPorts);
        card.add(UiTheme.label("Cửa sổ (s):", 368, 84, 70, 24, 12, UiTheme.MUTED, false));
        scanWindow.setBounds(440, 82, 68, 28);
        card.add(scanWindow);
        card.add(UiTheme.label("Nghỉ (s):", 518, 84, 52, 24, 12, UiTheme.MUTED, false));
        cooldownField.setBounds(572, 82, 62, 28);
        card.add(cooldownField);

        trayEnabled.setBounds(20, 120, 220, 28);
        card.add(trayEnabled);
        JLabel trayHint = UiTheme.label(
                session.isSystemTraySupported() ? "SystemTray: Sẵn sàng" : "SystemTray: Không hỗ trợ trên môi trường này",
                248, 122, 340, 24, 12,
                session.isSystemTraySupported() ? UiTheme.GREEN : UiTheme.AMBER, false);
        card.add(trayHint);

        // Cột phải: Telegram Bot API & nút hành động
        telegramEnabled.setBounds(664, 44, 150, 28);
        card.add(telegramEnabled);
        card.add(UiTheme.label("Token:", 820, 46, 46, 24, 12, UiTheme.MUTED, false));
        telegramToken.setBounds(870, 44, 260, 28);
        telegramToken.setToolTipText("Bot Token cấp bởi @BotFather");
        card.add(telegramToken);

        card.add(UiTheme.label("Chat ID:", 668, 84, 58, 24, 12, UiTheme.MUTED, false));
        telegramChatId.setBounds(730, 82, 232, 28);
        telegramChatId.setToolTipText("ID cuộc trò chuyện hoặc nhóm nhận cảnh báo");
        card.add(telegramChatId);

        JButton testTelegramBtn = new JButton("Gửi thử Telegram");
        testTelegramBtn.setBounds(974, 82, 156, 28);
        testTelegramBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(testTelegramBtn, UiTheme.INPUT, UiTheme.WHITE);
        testTelegramBtn.addActionListener(e -> runTelegramTest());
        card.add(testTelegramBtn);

        JButton saveBtn = new JButton("Lưu cấu hình");
        saveBtn.setBounds(664, 122, 140, 34);
        saveBtn.setFont(new Font("Segoe UI", Font.BOLD, 13));
        UiTheme.styleButton(saveBtn, UiTheme.BLUE, Color.WHITE);
        saveBtn.addActionListener(e -> saveConfig());
        card.add(saveBtn);

        JButton simScanBtn = new JButton("Mô phỏng quét port");
        simScanBtn.setBounds(816, 122, 168, 34);
        simScanBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(simScanBtn, new Color(70, 35, 48), UiTheme.WHITE);
        simScanBtn.setToolTipText("Giả lập 1 IP mở kết nối tới nhiều port để kiểm chứng cảnh báo ngay");
        simScanBtn.addActionListener(e -> session.simulatePortScanAlert());
        card.add(simScanBtn);

        JButton simBwBtn = new JButton("Thử cảnh báo BW");
        simBwBtn.setBounds(994, 122, 136, 34);
        simBwBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(simBwBtn, UiTheme.INPUT, UiTheme.WHITE);
        simBwBtn.addActionListener(e -> session.simulateBandwidthAlert());
        card.add(simBwBtn);

        notifyFeedback.setBounds(20, 146, 620, 22);
        card.add(notifyFeedback);

        addPageComponent(card);
    }

    /** Dựng thẻ bên trái: bật/tắt lọc và thêm/xóa địa chỉ IP, tiền tố hoặc dải CIDR trong danh sách đen. */
    private void addBlacklistPanel() {
        SurfacePanel card = new SurfacePanel(264, 278, 340, 598);
        card.add(UiTheme.label("Danh sách IP đen (Blacklist)", 18, 16, 280, 26, 15, UiTheme.WHITE, true));

        blacklistEnabled.setBounds(18, 48, 240, 28);
        blacklistEnabled.addActionListener(e -> saveConfig());
        card.add(blacklistEnabled);

        card.add(UiTheme.label("Nhập IP / tiền tố (*) / CIDR (vd: 192.168.1.99):", 18, 82, 304, 20, 12, UiTheme.MUTED, false));
        blacklistInput.setBounds(18, 106, 212, 34);
        card.add(blacklistInput);

        JButton addBtn = new JButton("Thêm");
        addBtn.setBounds(238, 106, 84, 34);
        addBtn.setFont(new Font("Segoe UI", Font.BOLD, 13));
        UiTheme.styleButton(addBtn, UiTheme.BLUE, Color.WHITE);
        addBtn.addActionListener(e -> {
            String ip = blacklistInput.getText().trim();
            if (ip.isEmpty()) {
                notifyFeedback.setText("Vui lòng nhập địa chỉ IP hoặc CIDR cần chặn.");
                notifyFeedback.setForeground(UiTheme.AMBER);
                return;
            }
            session.addBlacklistIp(ip);
            blacklistInput.setText("");
            notifyFeedback.setText("Đã thêm '" + ip + "' vào danh sách IP đen.");
            notifyFeedback.setForeground(UiTheme.GREEN);
        });
        card.add(addBtn);

        blacklistList.setBackground(UiTheme.INPUT);
        blacklistList.setForeground(UiTheme.WHITE);
        blacklistList.setSelectionBackground(UiTheme.NAV_SELECTED);
        blacklistList.setSelectionForeground(UiTheme.WHITE);
        blacklistList.setFont(new Font("Consolas", Font.PLAIN, 13));
        blacklistList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane scroll = new JScrollPane(blacklistList);
        scroll.setBounds(18, 154, 304, 380);
        scroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        scroll.getViewport().setBackground(UiTheme.INPUT);
        card.add(scroll);

        JButton removeBtn = new JButton("Xóa IP đang chọn");
        removeBtn.setBounds(18, 546, 304, 34);
        removeBtn.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        UiTheme.styleButton(removeBtn, UiTheme.INPUT, UiTheme.RED);
        removeBtn.addActionListener(e -> {
            String selected = blacklistList.getSelectedValue();
            if (selected != null) {
                session.removeBlacklistIp(selected);
                notifyFeedback.setText("Đã xóa '" + selected + "' khỏi danh sách IP đen.");
                notifyFeedback.setForeground(UiTheme.MUTED);
            }
        });
        card.add(removeBtn);

        addPageComponent(card);
    }

    /** Dựng thẻ bên phải: hiển thị bảng nhật ký cảnh báo thời gian thực và các nút thao tác nhật ký. */
    private void addAlertsLogPanel() {
        SurfacePanel card = new SurfacePanel(620, 278, 796, 598);
        card.add(UiTheme.label("Nhật ký cảnh báo & bất thường", 18, 16, 300, 26, 15, UiTheme.WHITE, true));
        alertCountLabel.setBounds(320, 18, 180, 24);
        card.add(alertCountLabel);

        JButton ackBtn = new JButton("Đánh dấu đã đọc");
        ackBtn.setBounds(516, 14, 146, 32);
        ackBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(ackBtn, UiTheme.INPUT, UiTheme.WHITE);
        ackBtn.addActionListener(e -> session.acknowledgeAllAlerts());
        card.add(ackBtn);

        JButton clearBtn = new JButton("Xóa nhật ký");
        clearBtn.setBounds(670, 14, 108, 32);
        clearBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(clearBtn, UiTheme.INPUT, UiTheme.RED);
        clearBtn.addActionListener(e -> session.clearAllAlerts());
        card.add(clearBtn);

        styleTable();
        JScrollPane scroll = new JScrollPane(alertTable);
        scroll.setBounds(16, 58, 764, 524);
        scroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        scroll.getViewport().setBackground(UiTheme.CARD);
        card.add(scroll);

        addPageComponent(card);
    }

    /**
     * Áp dụng giao diện Dark Theme dùng chung qua {@link UiTheme#styleDarkTable}
     * và gắn renderer riêng để tô màu mức độ cảnh báo (CRITICAL/WARNING/INFO) và làm mờ dòng đã đọc.
     */
    private void styleTable() {
        UiTheme.styleDarkTable(
                alertTable,
                32,
                new Font("Segoe UI", Font.PLAIN, 12),
                new Font("Segoe UI", Font.BOLD, 12),
                new int[]{82, 96, 140, 125, 320});

        alertTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected,
                                                           boolean focus, int row, int col) {
                Component c = super.getTableCellRendererComponent(t, value, selected, focus, row, col);
                // Tô nền xen kẽ giữa các dòng chẵn/lẻ khi không được chọn để dễ dò theo hàng ngang.
                c.setBackground(selected ? UiTheme.NAV_SELECTED
                        : (row % 2 == 0 ? UiTheme.CARD : new Color(20, 32, 52)));
                AlertEvent ev = tableModel.at(row);
                if (col == 1 && ev != null) {
                    // Cột mức độ dùng màu nhấn mạnh và chữ đậm theo mức độ nghiêm trọng.
                    c.setForeground(switch (ev.severity()) {
                        case CRITICAL -> UiTheme.RED;
                        case WARNING -> UiTheme.AMBER;
                        case INFO -> UiTheme.TEAL;
                    });
                    setFont(getFont().deriveFont(Font.BOLD));
                } else {
                    // Cảnh báo chưa đọc hiển thị chữ trắng sáng; đã đọc chuyển sang chữ mờ.
                    c.setForeground(ev != null && !ev.acknowledged() ? UiTheme.WHITE : UiTheme.MUTED);
                }
                setHorizontalAlignment(col == 0 || col == 1 ? SwingConstants.CENTER : SwingConstants.LEFT);
                setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
                return c;
            }
        });
    }

    /** Nạp các giá trị từ {@link AlertConfig} lên các ô nhập liệu và danh sách IP đen trên giao diện. */
    void loadConfig(AlertConfig cfg) {
        if (cfg == null) return;
        bwEnabled.setSelected(cfg.bandwidthEnabled());
        // Định dạng số thực theo Locale.ROOT (dấu chấm thập phân) để parse ổn định ở mọi cấu hình vùng Windows.
        downThreshold.setText(String.format(Locale.ROOT, "%.1f", cfg.maxDownloadMBps()));
        upThreshold.setText(String.format(Locale.ROOT, "%.1f", cfg.maxUploadMBps()));
        usageThreshold.setText(String.format(Locale.ROOT, "%.1f", cfg.maxUsagePercent()));
        scanEnabled.setSelected(cfg.portScanEnabled());
        scanPorts.setText(Integer.toString(cfg.portScanMinPorts()));
        scanWindow.setText(Integer.toString(cfg.portScanWindowSeconds()));
        cooldownField.setText(Integer.toString(cfg.cooldownSeconds()));
        trayEnabled.setSelected(cfg.systemTrayEnabled());
        telegramEnabled.setSelected(cfg.telegramEnabled());
        telegramToken.setText(cfg.telegramBotToken());
        telegramChatId.setText(cfg.telegramChatId());
        blacklistEnabled.setSelected(cfg.blacklistEnabled());

        blacklistModel.clear();
        for (String ip : cfg.blacklistedIps()) {
            blacklistModel.addElement(ip);
        }
    }

    /**
     * Cập nhật bảng nhật ký cảnh báo, số lượng cảnh báo chưa đọc và thanh trạng thái ở cuối màn hình.
     * Được {@link MonitorSession} gọi trên Event Dispatch Thread (EDT) để đảm bảo an toàn luồng Swing.
     */
    void showAlerts(List<AlertEvent> alerts, int unread) {
        tableModel.setRows(alerts);
        alertCountLabel.setText(alerts.size() + " cảnh báo (" + unread + " chưa đọc)");
        alertCountLabel.setForeground(unread > 0 ? UiTheme.AMBER : UiTheme.MUTED);
        long latestTs = alerts.isEmpty() ? 0 : alerts.get(0).timestampMillis();
        showStatus(unread > 0 ? "Có " + unread + " cảnh báo mới" : "Đang giám sát", latestTs);
    }

    /**
     * Đọc, kiểm tra tính hợp lệ của các ngưỡng số do người dùng nhập và lưu {@link AlertConfig} mới vào phiên làm việc.
     * Bắt lỗi định dạng số hoặc giá trị ngoài miền hợp lệ để báo hộp thoại nhắc người dùng sửa lại.
     */
    private void saveConfig() {
        try {
            double down = Double.parseDouble(downThreshold.getText().trim());
            double up = Double.parseDouble(upThreshold.getText().trim());
            double pct = Double.parseDouble(usageThreshold.getText().trim());
            int ports = Integer.parseInt(scanPorts.getText().trim());
            int window = Integer.parseInt(scanWindow.getText().trim());
            int cd = Integer.parseInt(cooldownField.getText().trim());
            AlertConfig current = session.alertConfig();
            AlertConfig next = new AlertConfig(
                    bwEnabled.isSelected(), down, up, pct,
                    scanEnabled.isSelected(), ports, window,
                    blacklistEnabled.isSelected(), current.blacklistedIps(), cd,
                    trayEnabled.isSelected(),
                    telegramEnabled.isSelected(), telegramToken.getText().trim(), telegramChatId.getText().trim());
            session.updateAlertConfig(next);
            notifyFeedback.setText("Đã lưu cấu hình cảnh báo thành công.");
            notifyFeedback.setForeground(UiTheme.GREEN);
        } catch (IllegalArgumentException ex) {
            // NumberFormatException cũng kế thừa IllegalArgumentException nên xử lý chung cho cả lỗi nhập chữ và lỗi ngưỡng âm.
            JOptionPane.showMessageDialog(this, "Giá trị cấu hình không hợp lệ: " + ex.getMessage(),
                    "Lỗi cấu hình", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** Gửi tin nhắn kiểm tra cấu hình Telegram Bot API bất đồng bộ và hiển thị kết quả phản hồi trên EDT. */
    private void runTelegramTest() {
        notifyFeedback.setText("Đang gửi tin nhắn thử tới Telegram Bot API...");
        notifyFeedback.setForeground(UiTheme.AMBER);
        session.testTelegram(telegramToken.getText().trim(), telegramChatId.getText().trim(), result -> {
            // Callback được MonitorSession điều phối về EDT nên cập nhật JLabel trực tiếp an toàn.
            notifyFeedback.setText(result);
            notifyFeedback.setForeground(result.contains("thành công") ? UiTheme.GREEN : UiTheme.RED);
        });
    }

    /** Tạo checkbox nền trong suốt phù hợp với thẻ Dark Theme. */
    private static JCheckBox darkCheckBox(String text, boolean selected) {
        JCheckBox cb = new JCheckBox(text, selected);
        cb.setOpaque(false);
        cb.setForeground(UiTheme.WHITE);
        cb.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        cb.setFocusPainted(false);
        return cb;
    }

    /** Mô hình dữ liệu cho bảng nhật ký cảnh báo thời gian thực. */
    private static final class AlertTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Thời gian", "Mức độ", "Loại", "IP / Nguồn", "Nội dung"};
        private List<AlertEvent> rows = List.of();

        void setRows(List<AlertEvent> next) {
            // Sao chép danh sách để tách khỏi luồng ghi ở backend trước khi thông báo JTable vẽ lại.
            this.rows = next == null ? List.of() : new ArrayList<>(next);
            fireTableDataChanged();
        }

        AlertEvent at(int row) {
            return (row >= 0 && row < rows.size()) ? rows.get(row) : null;
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int col) { return COLS[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            AlertEvent e = rows.get(row);
            return switch (col) {
                case 0 -> MonitorFrame.formatTime(e.timestampMillis());
                case 1 -> e.severity().label();
                case 2 -> e.category().label();
                case 3 -> e.sourceIp();
                case 4 -> e.title() + " — " + e.message();
                default -> "";
            };
        }
    }
}
