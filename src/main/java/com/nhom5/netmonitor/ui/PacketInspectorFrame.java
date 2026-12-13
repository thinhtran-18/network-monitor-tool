package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.packet.CapturedPacket;
import com.nhom5.netmonitor.packet.PacketCaptureService;
import com.nhom5.netmonitor.packet.PacketStatsTracker;
import com.nhom5.netmonitor.ui.UiTheme.SurfacePanel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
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
 * Màn hình Bắt gói tin & Phân tích giao thức (Hướng cải tiến 3):
 * bắt gói tin bằng Pcap4J (Npcap), đọc tệp {@code .pcap} hoặc chế độ mô phỏng kiểm thử,
 * thống kê lưu lượng theo giao thức (TCP/UDP/HTTP/DNS/HTTPS/ICMP) và theo IP đích kèm quốc gia GeoLite2,
 * đồng thời xem chi tiết giải mã và Hex Dump của từng gói tin.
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

    PacketInspectorFrame(MonitorSession session) {
        super(session, "Packet Inspector", 6, 1440, 900);
        addToolbar();
        addStatsCards();
        addPacketDetailArea();
        session.initPacketInspector();
    }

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

    private void addStatsCards() {
        SurfacePanel protoCard = new SurfacePanel(264, 212, 420, 206);
        protoCard.add(UiTheme.label("Thống kê theo giao thức (TCP / UDP / HTTP / DNS)", 16, 12, 390, 24, 14, UiTheme.WHITE, true));
        styleTable(protoTable, new int[]{95, 95, 110, 80});
        JScrollPane pScroll = new JScrollPane(protoTable);
        pScroll.setBounds(14, 44, 392, 148);
        pScroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        pScroll.getViewport().setBackground(UiTheme.CARD);
        protoCard.add(pScroll);
        addPageComponent(protoCard);

        SurfacePanel ipCard = new SurfacePanel(700, 212, 716, 206);
        ipCard.add(UiTheme.label("Thống kê theo IP đích & Quốc gia (GeoLite2)", 16, 12, 420, 24, 14, UiTheme.WHITE, true));
        styleTable(destIpTable, new int[]{165, 220, 95, 130});
        JScrollPane iScroll = new JScrollPane(destIpTable);
        iScroll.setBounds(14, 44, 688, 148);
        iScroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        iScroll.getViewport().setBackground(UiTheme.CARD);
        ipCard.add(iScroll);
        addPageComponent(ipCard);
    }

    private void addPacketDetailArea() {
        SurfacePanel listCard = new SurfacePanel(264, 434, 720, 442);
        listCard.add(UiTheme.label("Danh sách gói tin (nhấn vào 1 dòng để xem chi tiết)", 16, 12, 440, 24, 14, UiTheme.WHITE, true));
        styleTable(packetTable, new int[]{44, 68, 128, 128, 62, 62, 220});
        packetTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        packetTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                CapturedPacket pkt = packetModel.at(packetTable.getSelectedRow());
                if (pkt != null) {
                    detailArea.setText(pkt.detailText());
                    detailArea.setCaretPosition(0);
                }
            }
        });
        JScrollPane pktScroll = new JScrollPane(packetTable);
        pktScroll.setBounds(14, 44, 692, 384);
        pktScroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        pktScroll.getViewport().setBackground(UiTheme.CARD);
        listCard.add(pktScroll);
        addPageComponent(listCard);

        SurfacePanel detailCard = new SurfacePanel(1000, 434, 416, 442);
        detailCard.add(UiTheme.label("Chi tiết gói tin & Hex Dump", 16, 12, 380, 24, 14, UiTheme.WHITE, true));
        detailArea.setEditable(false);
        detailArea.setBackground(UiTheme.INPUT);
        detailArea.setForeground(UiTheme.WHITE);
        detailArea.setFont(new Font("Consolas", Font.PLAIN, 11));
        detailArea.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        detailArea.setText("Chọn một gói tin bên trái để xem thông tin giải mã chi tiết và Hex Dump.");
        JScrollPane dScroll = new JScrollPane(detailArea);
        dScroll.setBounds(14, 44, 388, 384);
        dScroll.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE));
        detailCard.add(dScroll);
        addPageComponent(detailCard);
    }

    private void styleTable(JTable table, int[] widths) {
        table.setBackground(UiTheme.CARD);
        table.setForeground(UiTheme.WHITE);
        table.setGridColor(UiTheme.EDGE);
        table.setRowHeight(26);
        table.setFont(new Font("Consolas", Font.PLAIN, 11));
        table.setSelectionBackground(UiTheme.NAV_SELECTED);
        table.setSelectionForeground(UiTheme.WHITE);
        table.setShowVerticalLines(false);
        table.getTableHeader().setBackground(UiTheme.SIDEBAR);
        table.getTableHeader().setForeground(UiTheme.MUTED);
        table.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 11));
        table.getTableHeader().setReorderingAllowed(false);
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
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

    void showPacketSnapshot(long totalPackets, long totalBytes,
                            List<PacketStatsTracker.ProtocolStat> protos,
                            List<PacketStatsTracker.DestIpStat> destIps,
                            List<CapturedPacket> packets) {
        protoModel.setRows(protos, totalBytes);
        destIpModel.setRows(destIps);
        int previousRow = packetTable.getSelectedRow();
        packetModel.setRows(packets);
        if (previousRow >= 0 && previousRow < packetModel.getRowCount()) {
            packetTable.setRowSelectionInterval(previousRow, previousRow);
        }
        statusLabel.setText(session.packetStatusSummary(totalPackets, totalBytes));
    }

    private void choosePcapFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("PCAP Capture (*.pcap)", "pcap"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        session.importPcapFile(chooser.getSelectedFile().toPath(), msg ->
                JOptionPane.showMessageDialog(this, msg, "Đọc tệp .pcap",
                        msg.startsWith("Lỗi") ? JOptionPane.ERROR_MESSAGE : JOptionPane.INFORMATION_MESSAGE));
    }

    private void chooseGeoMmdb() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("MaxMind GeoLite2 (*.mmdb)", "mmdb"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        session.loadGeoLiteDatabase(chooser.getSelectedFile().toPath(), msg ->
                JOptionPane.showMessageDialog(this, msg, "GeoLite2 Database",
                        msg.startsWith("Lỗi") ? JOptionPane.ERROR_MESSAGE : JOptionPane.INFORMATION_MESSAGE));
    }

    private static final class ProtoTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Giao thức", "Số gói", "Dung lượng", "Tỷ lệ"};
        private List<PacketStatsTracker.ProtocolStat> rows = List.of();
        private long totalBytes;

        void setRows(List<PacketStatsTracker.ProtocolStat> next, long totalBytes) {
            this.rows = next == null ? List.of() : new ArrayList<>(next);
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
