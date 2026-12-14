package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.packet.CapturedPacket;
import com.nhom5.netmonitor.packet.PacketCaptureService;
import com.nhom5.netmonitor.packet.PacketStatsTracker;
import com.nhom5.netmonitor.ui.UiTheme.SurfacePanel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Màn hình Bắt gói tin &amp; Phân tích giao thức (Hướng cải tiến 3).
 * <p>
 * Gồm 4 vùng chức năng chính trên bố cục 1440x900:
 * <ul>
 *   <li>Thanh công cụ: chọn card Pcap4J (Npcap), nhập bộ lọc BPF, bắt gói Live / Mô phỏng / mở tệp {@code .pcap} và nạp cơ sở dữ liệu GeoLite2 ({@code .mmdb}).</li>
 *   <li>Hàng thẻ thống kê: tổng hợp số gói, dung lượng và tỷ lệ theo giao thức (TCP/UDP/HTTP/DNS/HTTPS/ICMP) và theo IP đích kèm quốc gia GeoIP.</li>
 *   <li>Bảng danh sách gói tin bắt được theo thời gian thực (mới nhất lên đầu).</li>
 *   <li>Khung chi tiết giải mã từng tầng giao thức và Hex Dump của gói tin đang chọn.</li>
 * </ul>
 */
public final class PacketInspectorFrame extends MonitorFrame {
    private final JComboBox<Object> ifaceCombo = new JComboBox<>();
    private final JTextField bpfField = UiTheme.textField("tcp or udp");
    private final JButton liveBtn = new JButton("Bắt Live (Pcap4J)");
    private final JButton simBtn = new JButton("Chạy mô phỏng");
    private final JButton stopBtn = new JButton("Dừng");
    private final JLabel statusLabel = UiTheme.label("Đang kiểm tra Npcap...", 0, 0, 680, 22, 12, UiTheme.MUTED, false);
    private final JLabel geoLabel = UiTheme.label("GeoIP: --", 0, 0, 420, 22, 12, UiTheme.TEAL, false);

    private final ProtoTableModel protoModel = new ProtoTableModel();
    private final JTable protoTable = new JTable(protoModel);
    private final DestIpTableModel destIpModel = new DestIpTableModel();
    private final JTable destIpTable = new JTable(destIpModel);
    private final PacketTableModel packetModel = new PacketTableModel();
    private final JTable packetTable = new JTable(packetModel);
    private final JTextArea detailArea = new JTextArea();

    /** Khởi tạo màn hình Packet Inspector, dựng các vùng giao diện và nạp danh sách card Pcap4J / GeoIP. */
    PacketInspectorFrame(MonitorSession session) {
        super(session, "Packet Inspector", 6, 1440, 900);
        addToolbar();
        addStatsCards();
        addPacketDetailArea();
        session.initPacketInspector();
    }

    /** Dựng thanh công cụ phía trên: chọn card Pcap4J, bộ lọc BPF, điều khiển bắt gói, đọc .pcap và nạp GeoLite2. */
    private void addToolbar() {
        SurfacePanel bar = new SurfacePanel(264, 88, 1152, 108);
        bar.add(UiTheme.label("Card Pcap4J:", 18, 16, 86, 28, 12, UiTheme.MUTED, false));
        ifaceCombo.setBounds(106, 14, 300, 32);
        ifaceCombo.setBackground(UiTheme.INPUT);
        ifaceCombo.setForeground(UiTheme.WHITE);
        ifaceCombo.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        bar.add(ifaceCombo);

        bar.add(UiTheme.label("BPF:", 416, 16, 32, 28, 12, UiTheme.MUTED, false));
        bpfField.setBounds(450, 14, 134, 32);
        bar.add(bpfField);

        liveBtn.setBounds(594, 14, 142, 32);
        liveBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        UiTheme.styleButton(liveBtn, UiTheme.BLUE, Color.WHITE);
        liveBtn.addActionListener(e -> {
            Object selected = ifaceCombo.getSelectedItem();
            if (selected instanceof PacketCaptureService.CaptureInterface ci) {
                session.startLivePacketCapture(ci.name(), bpfField.getText().trim());
            } else {
                // Khi máy chưa cài Npcap, ComboBox chỉ chứa chuỗi thông báo nên hướng dẫn người dùng phương án thay thế.
                JOptionPane.showMessageDialog(this,
                        "Máy chưa cài đặt Npcap nên không thể bắt Live Pcap4J.\n"
                                + "Bạn có thể cài Npcap (https://npcap.com), hoặc dùng 'Mở tệp .pcap' / 'Chạy mô phỏng'.",
                        "Chưa có Npcap", JOptionPane.INFORMATION_MESSAGE);
            }
        });
        bar.add(liveBtn);

        simBtn.setBounds(744, 14, 122, 32);
        simBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(simBtn, new Color(18, 72, 54), UiTheme.WHITE);
        simBtn.setToolTipText("Sinh gói tin TCP/UDP/HTTP/DNS thật theo chuẩn khung nhị phân để kiểm thử không cần Npcap");
        simBtn.addActionListener(e -> session.startSimulatedPacketCapture());
        bar.add(simBtn);

        stopBtn.setBounds(874, 14, 72, 32);
        stopBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(stopBtn, new Color(75, 36, 48), UiTheme.WHITE);
        stopBtn.setEnabled(false);
        stopBtn.addActionListener(e -> session.stopPacketCapture());
        bar.add(stopBtn);

        JButton openPcapBtn = new JButton("Mở .pcap");
        openPcapBtn.setBounds(954, 14, 92, 32);
        openPcapBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(openPcapBtn, UiTheme.INPUT, UiTheme.WHITE);
        openPcapBtn.addActionListener(e -> choosePcapFile());
        bar.add(openPcapBtn);

        JButton clearBtn = new JButton("Xóa");
        clearBtn.setBounds(1054, 14, 80, 32);
        clearBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(clearBtn, UiTheme.INPUT, UiTheme.RED);
        clearBtn.addActionListener(e -> {
            session.clearPackets();
            detailArea.setText("");
        });
        bar.add(clearBtn);

        // Hàng 2: Trạng thái & nạp GeoLite2 (.mmdb)
        statusLabel.setBounds(18, 60, 560, 26);
        bar.add(statusLabel);

        geoLabel.setBounds(594, 60, 380, 26);
        bar.add(geoLabel);

        JButton geoBtn = new JButton("Nạp GeoLite2 .mmdb");
        geoBtn.setBounds(982, 56, 152, 32);
        geoBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(geoBtn, UiTheme.INPUT, UiTheme.WHITE);
        geoBtn.addActionListener(e -> chooseGeoMmdb());
        bar.add(geoBtn);

        addPageComponent(bar);
    }

    /** Dựng 2 thẻ thống kê ở giữa: lưu lượng theo giao thức (trái) và theo IP đích + quốc gia GeoIP (phải). */
    private void addStatsCards() {
        SurfacePanel protoCard = new SurfacePanel(264, 212, 420, 206);
        protoCard.add(UiTheme.label("Thống kê theo giao thức (TCP / UDP / HTTP / DNS)", 16, 12, 390, 24, 14, UiTheme.WHITE, true));
        styleTable(protoTable, new int[]{95, 95, 110, 80});
        protoCard.add(darkScrollPane(protoTable, 14, 44, 392, 148, UiTheme.CARD));
        addPageComponent(protoCard);

        SurfacePanel ipCard = new SurfacePanel(700, 212, 716, 206);
        ipCard.add(UiTheme.label("Thống kê theo IP đích & Quốc gia (GeoLite2)", 16, 12, 420, 24, 14, UiTheme.WHITE, true));
        styleTable(destIpTable, new int[]{165, 220, 95, 130});
        ipCard.add(darkScrollPane(destIpTable, 14, 44, 688, 148, UiTheme.CARD));
        addPageComponent(ipCard);
    }

    /** Dựng vùng dưới cùng: bảng danh sách gói tin bắt được (trái) và khung giải mã chi tiết + Hex Dump (phải). */
    private void addPacketDetailArea() {
        SurfacePanel listCard = new SurfacePanel(264, 434, 720, 442);
        listCard.add(UiTheme.label("Danh sách gói tin (nhấn vào 1 dòng để xem chi tiết)", 16, 12, 440, 24, 14, UiTheme.WHITE, true));
        styleTable(packetTable, new int[]{44, 68, 128, 128, 62, 62, 220});
        packetTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        packetTable.getSelectionModel().addListSelectionListener(e -> {
            // Chỉ cập nhật khung chi tiết sau khi selection ổn định để tránh lặp lại khi bảng đang cập nhật hoặc người dùng kéo chuột.
            if (!e.getValueIsAdjusting()) {
                CapturedPacket pkt = packetModel.at(packetTable.getSelectedRow());
                if (pkt != null) {
                    detailArea.setText(pkt.detailText());
                    detailArea.setCaretPosition(0);
                }
            }
        });
        listCard.add(darkScrollPane(packetTable, 14, 44, 692, 384, UiTheme.CARD));
        addPageComponent(listCard);

        SurfacePanel detailCard = new SurfacePanel(1000, 434, 416, 442);
        detailCard.add(UiTheme.label("Chi tiết gói tin & Hex Dump", 16, 12, 380, 24, 14, UiTheme.WHITE, true));
        detailArea.setEditable(false);
        detailArea.setBackground(UiTheme.INPUT);
        detailArea.setForeground(UiTheme.WHITE);
        detailArea.setFont(new Font("Consolas", Font.PLAIN, 11));
        detailArea.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        detailArea.setText("Chọn một gói tin bên trái để xem thông tin giải mã chi tiết và Hex Dump.");
        detailCard.add(darkScrollPane(detailArea, 14, 44, 388, 384, null));
        addPageComponent(detailCard);
    }

    /** Tạo {@link JScrollPane} viền tối đồng nhất cho các bảng và vùng hiển thị văn bản. */
    private static JScrollPane darkScrollPane(Component view, int x, int y, int w, int h, Color viewportBg) {
        JScrollPane scroll = new JScrollPane(view);
        scroll.setBounds(x, y, w, h);
        scroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        if (viewportBg != null) {
            scroll.getViewport().setBackground(viewportBg);
        }
        return scroll;
    }

    /**
     * Áp dụng giao diện Dark Theme dùng chung qua {@link UiTheme#styleDarkTable}
     * và gắn renderer riêng để tô màu nổi bật theo tên giao thức (HTTP/DNS/HTTPS/TCP/UDP).
     */
    private void styleTable(JTable table, int[] widths) {
        UiTheme.styleDarkTable(
                table,
                26,
                new Font("Consolas", Font.PLAIN, 11),
                new Font("Segoe UI", Font.BOLD, 11),
                widths);

        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected,
                                                           boolean focus, int row, int col) {
                Component c = super.getTableCellRendererComponent(t, value, selected, focus, row, col);
                c.setBackground(selected ? UiTheme.NAV_SELECTED
                        : (row % 2 == 0 ? UiTheme.CARD : new Color(20, 32, 52)));
                String s = value == null ? "" : value.toString();
                if ("HTTP".equals(s) || "DNS".equals(s)) c.setForeground(UiTheme.TEAL);
                else if ("HTTPS".equals(s) || "TCP".equals(s)) c.setForeground(UiTheme.UPLOAD);
                else if ("UDP".equals(s)) c.setForeground(UiTheme.AMBER);
                else c.setForeground(UiTheme.WHITE);
                setHorizontalAlignment(SwingConstants.LEFT);
                setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 5));
                return c;
            }
        });
    }

    /**
     * Nạp danh sách card mạng Pcap4J và trạng thái GeoLite2 vào giao diện trên EDT.
     * Nếu không phát hiện Npcap hoặc card hỗ trợ, hiển thị mục thông báo fallback trong ComboBox.
     */
    void setInterfaces(List<PacketCaptureService.CaptureInterface> interfaces, String geoStatus) {
        ifaceCombo.removeAllItems();
        if (interfaces == null || interfaces.isEmpty()) {
            ifaceCombo.addItem("Chưa cài Npcap (chỉ dùng .pcap / Mô phỏng)");
        } else {
            for (PacketCaptureService.CaptureInterface ci : interfaces) {
                ifaceCombo.addItem(ci);
            }
        }
        geoLabel.setText("GeoIP: " + geoStatus);
    }

    /** Cập nhật trạng thái bật/tắt nút điều khiển bắt gói, nhãn trạng thái và nhãn GeoIP trên EDT. */
    void showCaptureState(boolean capturing, String statusText, String geoStatus) {
        stopBtn.setEnabled(capturing);
        liveBtn.setEnabled(!capturing);
        simBtn.setEnabled(!capturing);
        statusLabel.setText(statusText);
        statusLabel.setForeground(statusText.contains("Lỗi") ? UiTheme.RED
                : capturing ? UiTheme.GREEN : UiTheme.MUTED);
        if (geoStatus != null) geoLabel.setText("GeoIP: " + geoStatus);
        showStatus(capturing ? "Đang giám sát gói tin" : "Sẵn sàng", System.currentTimeMillis());
    }

    /**
     * Đổ snapshot thống kê giao thức, IP đích và danh sách gói tin mới nhất lên các bảng trên EDT,
     * đồng thời giữ lại vị trí dòng đang chọn để người dùng không bị mất dấu khi bảng tự làm mới.
     */
    void showPacketSnapshot(long totalPackets, long totalBytes,
                            List<PacketStatsTracker.ProtocolStat> protos,
                            List<PacketStatsTracker.DestIpStat> destIps,
                            List<CapturedPacket> packets) {
        protoModel.setRows(protos, totalBytes);
        destIpModel.setRows(destIps);
        // Lưu chỉ số dòng đang chọn trước khi fireTableDataChanged() xóa selection trên JTable.
        int previousRow = packetTable.getSelectedRow();
        packetModel.setRows(packets);
        if (previousRow >= 0 && previousRow < packetModel.getRowCount()) {
            packetTable.setRowSelectionInterval(previousRow, previousRow);
        }
        statusLabel.setText(session.packetStatusSummary(totalPackets, totalBytes));
    }

    /** Mở hộp thoại chọn tệp {@code .pcap} để phân tích ngoại tuyến. */
    private void choosePcapFile() {
        chooseFileAndRun("PCAP Capture (*.pcap)", "pcap", "Đọc tệp .pcap", session::importPcapFile);
    }

    /** Mở hộp thoại chọn cơ sở dữ liệu MaxMind GeoLite2 ({@code .mmdb}) để phân giải quốc gia theo IP đích. */
    private void chooseGeoMmdb() {
        chooseFileAndRun("MaxMind GeoLite2 (*.mmdb)", "mmdb", "GeoLite2 Database", session::loadGeoLiteDatabase);
    }

    /**
     * Dùng chung hộp thoại {@link JFileChooser} lọc theo phần mở rộng, thực thi tác vụ xử lý tệp
     * và hiển thị kết quả trả về trên EDT.
     */
    private void chooseFileAndRun(String filterDesc, String ext, String dialogTitle,
                                  BiConsumer<Path, Consumer<String>> action) {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter(filterDesc, ext));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        action.accept(chooser.getSelectedFile().toPath(), msg ->
                JOptionPane.showMessageDialog(this, msg, dialogTitle,
                        msg.startsWith("Lỗi") ? JOptionPane.ERROR_MESSAGE : JOptionPane.INFORMATION_MESSAGE));
    }

    /** Mô hình bảng thống kê lưu lượng theo giao thức kèm tỷ lệ phần trăm dung lượng. */
    private static final class ProtoTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Giao thức", "Số gói", "Dung lượng", "Tỷ lệ"};
        private List<PacketStatsTracker.ProtocolStat> rows = List.of();
        private long totalBytes;

        void setRows(List<PacketStatsTracker.ProtocolStat> next, long totalBytes) {
            this.rows = next == null ? List.of() : new ArrayList<>(next);
            // Chặn mẫu số tối thiểu bằng 1 để tránh chia cho 0 khi chưa có gói tin nào.
            this.totalBytes = Math.max(1, totalBytes);
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int col) { return COLS[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            PacketStatsTracker.ProtocolStat s = rows.get(row);
            return switch (col) {
                case 0 -> s.protocol();
                case 1 -> s.packets();
                // Định dạng dung lượng byte sang B / KB / MB / GB dễ đọc.
                case 2 -> TrafficChart.volume(s.bytes());
                case 3 -> String.format("%.1f%%", s.bytes() * 100.0 / totalBytes);
                default -> "";
            };
        }
    }

    private static final class DestIpTableModel extends AbstractTableModel {
        private static final String[] COLS = {"IP đích", "Quốc gia (GeoIP)", "Số gói", "Dung lượng"};
        private List<PacketStatsTracker.DestIpStat> rows = List.of();

        void setRows(List<PacketStatsTracker.DestIpStat> next) {
            this.rows = next == null ? List.of() : new ArrayList<>(next);
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int col) { return COLS[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            PacketStatsTracker.DestIpStat s = rows.get(row);
            return switch (col) {
                case 0 -> s.destIp();
                case 1 -> s.country();
                case 2 -> s.packets();
                case 3 -> TrafficChart.volume(s.bytes());
                default -> "";
            };
        }
    }

    private static final class PacketTableModel extends AbstractTableModel {
        private static final String[] COLS = {"#", "Thời gian", "Nguồn", "Đích", "Giao thức", "Bytes", "Tóm tắt"};
        private List<CapturedPacket> rows = List.of();

        void setRows(List<CapturedPacket> next) {
            if (next == null) {
                this.rows = List.of();
            } else {
                // Hiển thị gói mới nhất lên đầu để tiện quan sát.
                List<CapturedPacket> rev = new ArrayList<>();
                int start = Math.max(0, next.size() - 300);
                for (int i = next.size() - 1; i >= start; i--) {
                    rev.add(next.get(i));
                }
                this.rows = rev;
            }
            fireTableDataChanged();
        }

        CapturedPacket at(int row) {
            return (row >= 0 && row < rows.size()) ? rows.get(row) : null;
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int col) { return COLS[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            CapturedPacket p = rows.get(row);
            return switch (col) {
                case 0 -> p.sequence();
                case 1 -> MonitorFrame.formatTime(p.timestampMillis());
                case 2 -> p.sourceIp() + (p.sourcePort() > 0 ? ":" + p.sourcePort() : "");
                case 3 -> p.destIp() + (p.destPort() > 0 ? ":" + p.destPort() : "");
                case 4 -> p.protocol();
                case 5 -> p.lengthBytes();
                case 6 -> p.summary();
                default -> "";
            };
        }
    }
}
