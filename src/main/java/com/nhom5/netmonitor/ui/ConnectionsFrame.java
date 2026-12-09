package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.ConnectionInfo;
import com.nhom5.netmonitor.ui.UiTheme.SurfacePanel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.RowFilter;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;

/**
 * Màn hình Connections (tab thứ hai) hiển thị bảng các kết nối TCP/UDP đang hoạt động trên máy,
 * hỗ trợ lọc theo giao thức, trạng thái, tìm kiếm theo IP/Port/PID và nút làm mới thủ công.
 */
public final class ConnectionsFrame extends MonitorFrame {
    // Chuỗi gợi ý hiển thị trong ô tìm kiếm khi người dùng chưa nhập gì
    private static final String SEARCH_PLACEHOLDER = "Tìm theo địa chỉ IP...";
    private final JTable table;
    private final ConnectionTableModel tableModel;
    // TableRowSorter vừa hỗ trợ sắp xếp cột vừa áp dụng RowFilter mà không làm mất dữ liệu gốc trong model
    private final TableRowSorter<ConnectionTableModel> sorter;
    private final JTextField search = UiTheme.textField(SEARCH_PLACEHOLDER);
    private String protocolFilter = "All";
    private String stateFilter = "Tất cả trạng thái";
    private int totalConnectionCount;
    private boolean connectionError;
    private String connectionErrorMessage;
    private final JLabel countLabel = UiTheme.label("", 0, 0, 170, 34, 12, UiTheme.MUTED, false);
    private JButton refreshButton;

    /** Khởi tạo bảng kết nối, bộ sắp xếp/lọc và thanh công cụ phía trên. */
    ConnectionsFrame(MonitorSession session) {
        super(session, "Connections", 1, 1440, 900);
        // Bảng hiển thị dữ liệu qua ConnectionTableModel; TableRowSorter chịu trách nhiệm sắp xếp cột và lọc dòng.
        tableModel = new ConnectionTableModel();
        table = new JTable(tableModel);
        sorter = new TableRowSorter<>(tableModel);
        table.setRowSorter(sorter);
        addToolbar();
        styleTable();

        // Đặt JTable trong JScrollPane để cuộn mượt khi hệ thống có hàng trăm kết nối
        SurfacePanel tableCard = new SurfacePanel(264, 176, 1152, 700);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBounds(1, 1, 1150, 698);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        scroll.getViewport().setBackground(UiTheme.CARD);
        scroll.setBackground(UiTheme.CARD);
        tableCard.add(scroll);
        addPageComponent(tableCard);
        applyFilters();
    }

    /**
     * Thay thế snapshot kết nối hiện tại (trạng thái không lỗi).
     * An toàn khi gọi từ luồng nền; toàn bộ cập nhật model và bộ đếm đều được chuyển về Swing EDT.
     */
    public void setConnections(List<ConnectionInfo> connections) {
        setConnections(connections, false, null);
    }

    /**
     * Thay thế snapshot kết nối kèm cờ lỗi và thông điệp lỗi trên Swing EDT.
     * Tạo bản sao bất biến {@code List.copyOf} trước khi đưa vào {@code invokeLater} để tránh tranh chấp dữ liệu.
     */
    public void setConnections(List<ConnectionInfo> rows, boolean error, String errorMessage) {
        List<ConnectionInfo> snapshot = rows == null ? List.of() : List.copyOf(rows);
        Runnable update = () -> {
            connectionError = error;
            connectionErrorMessage = errorMessage;
            totalConnectionCount = snapshot.size();
            tableModel.setRows(snapshot);
            applyFilters();
        };
        // Chuyển việc cập nhật model + bộ lọc về EDT nếu được gọi từ luồng quét nền.
        if (SwingUtilities.isEventDispatchThread()) update.run();
        else SwingUtilities.invokeLater(update);
    }

    /** Tạo thanh công cụ gồm ô tìm kiếm, nhóm nút lọc giao thức, chọn trạng thái, bộ đếm và nút làm mới. */
    private void addToolbar() {
        SurfacePanel bar = new SurfacePanel(264, 88, 1152, 72);
        search.setBounds(18, 18, 320, 36);
        search.setForeground(UiTheme.MUTED);
        // Xử lý chữ gợi ý (placeholder): xóa khi bấm vào ô và hiện lại nếu để trống khi rời khỏi ô
        search.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) {
                if (SEARCH_PLACEHOLDER.equals(search.getText())) {
                    search.setText("");
                    search.setForeground(UiTheme.WHITE);
                }
            }

            @Override public void focusLost(FocusEvent event) {
                if (search.getText().isBlank()) {
                    search.setText(SEARCH_PLACEHOLDER);
                    search.setForeground(UiTheme.MUTED);
                }
            }
        });
        // Lọc bảng ngay lập tức mỗi khi người dùng gõ hoặc xóa ký tự trong ô tìm kiếm
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { applyFilters(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { applyFilters(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilters(); }
        });
        bar.add(search);

        // Nhóm nút chọn giao thức (Tất cả / TCP / UDP) dùng ButtonGroup để chỉ chọn 1 nút tại một thời điểm
        String[] protocols = {"All", "TCP", "UDP"};
        ButtonGroup protocolGroup = new ButtonGroup();
        int x = 354;
        for (String value : protocols) {
            JToggleButton button = new JToggleButton(value.equals("All") ? "Tất cả" : value,
                    value.equals(protocolFilter));
            button.setBounds(x, 18, value.equals("All") ? 82 : 72, 36);
            button.setFont(new Font("Segoe UI", Font.PLAIN, 12));
            UiTheme.styleButton(button, UiTheme.INPUT, UiTheme.WHITE);
            button.addActionListener(e -> { protocolFilter = value; applyFilters(); });
            protocolGroup.add(button);
            bar.add(button);
            x += value.equals("All") ? 82 : 72;
        }

        // Hộp chọn lọc theo trạng thái TCP (ESTABLISHED, LISTEN, TIME_WAIT, CLOSE_WAIT...)
        JComboBox<String> states = new JComboBox<>(new String[]{"Tất cả trạng thái", "ESTABLISHED", "LISTEN", "TIME_WAIT", "CLOSE_WAIT"});
        states.setBounds(604, 18, 200, 36); states.setBackground(UiTheme.INPUT); states.setForeground(UiTheme.WHITE);
        states.setFont(new Font("Segoe UI", Font.PLAIN, 13)); states.setFocusable(false);
        states.addActionListener(e -> { stateFilter = (String) states.getSelectedItem(); applyFilters(); });
        bar.add(states);

        countLabel.setBounds(830, 18, 168, 36); bar.add(countLabel);

        // Nút làm mới thủ công: tạm khóa nút khi luồng nền đang quét và mở lại qua callback finishManualRefresh
        refreshButton = new JButton("↻  Làm mới");
        refreshButton.setBounds(1012, 18, 122, 36);
        refreshButton.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        UiTheme.styleButton(refreshButton, UiTheme.INPUT, UiTheme.WHITE);
        refreshButton.addActionListener(e -> {
            refreshButton.setEnabled(false);
            refreshButton.setText("Đang quét...");
            showStatus("Đang làm mới...", 0);
            session.refreshConnections(this::finishManualRefresh);
        });
        bar.add(refreshButton);
        addPageComponent(bar);
    }

    /** Khôi phục nút làm mới trên EDT sau khi luồng nền hoàn tất quét kết nối (kể cả khi gặp lỗi). */
    void finishManualRefresh() {
        Runnable restore = () -> {
            if (refreshButton != null) {
                refreshButton.setText("↻  Làm mới");
                refreshButton.setEnabled(true);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) restore.run();
        else SwingUtilities.invokeLater(restore);
    }

    /**
     * Áp dụng đồng thời 3 điều kiện lọc (giao thức, trạng thái và từ khóa tìm kiếm) lên {@link TableRowSorter},
     * đồng thời cập nhật nhãn đếm số kết nối đang hiển thị hoặc thông báo lỗi đọc kết nối.
     */
    private void applyFilters() {
        if (sorter == null) return;
        String text = search.getText().trim();
        if (SEARCH_PLACEHOLDER.equals(text)) text = "";
        final String query = text;
        // RowFilter được TableRowSorter gọi cho từng dòng trong model; trả về true nếu dòng thỏa cả 3 tiêu chí.
        sorter.setRowFilter(new RowFilter<>() {
            @Override public boolean include(Entry<? extends ConnectionTableModel, ? extends Integer> entry) {
                String protocol = entry.getStringValue(0);
                String state = entry.getStringValue(5);
                // Dùng startsWith để "TCP" khớp cả TCPv4/TCPv6 và "UDP" khớp cả UDPv4/UDPv6
                boolean matchesProtocol = protocolFilter.equals("All") || protocol.startsWith(protocolFilter);
                boolean matchesState = stateFilter.equals("Tất cả trạng thái") || stateFilter.equals(state);
                boolean matchesText = query.isEmpty();
                // Tìm chuỗi con không phân biệt hoa thường trên các cột 1..6 (IP, Port, State, PID)
                for (int i = 1; !matchesText && i < 7; i++) matchesText = entry.getStringValue(i).toLowerCase().contains(query.toLowerCase());
                return matchesProtocol && matchesState && matchesText;
            }
        });
        if (connectionError) {
            countLabel.setText("Lỗi đọc kết nối");
            countLabel.setForeground(UiTheme.RED);
            countLabel.setToolTipText(connectionErrorMessage != null && !connectionErrorMessage.isBlank()
                    ? connectionErrorMessage : "Lỗi đọc kết nối");
        } else {
            countLabel.setForeground(UiTheme.MUTED);
            countLabel.setToolTipText(null);
            countLabel.setText(totalConnectionCount == 0
                    ? "0 kết nối"
                    : table.getRowCount() + " / " + totalConnectionCount + " kết nối");
        }
    }

    /** Cấu hình giao diện tối cho JTable, màu nền xen kẽ từng dòng, căn lề số và tô màu theo giao thức/trạng thái. */
    private void styleTable() {
        table.setRowHeight(40);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        table.setFont(new Font("Consolas", Font.PLAIN, 13));
        table.setForeground(UiTheme.WHITE);
        table.setBackground(UiTheme.CARD);
        table.setGridColor(UiTheme.EDGE);
        table.setShowHorizontalLines(true); table.setShowVerticalLines(false);
        table.setSelectionBackground(new Color(34, 53, 82)); table.setSelectionForeground(UiTheme.WHITE);
        table.setFillsViewportHeight(true); table.setIntercellSpacing(new java.awt.Dimension(0, 1));
        table.getTableHeader().setPreferredSize(new java.awt.Dimension(1, 44));
        table.getTableHeader().setBackground(UiTheme.SIDEBAR); table.getTableHeader().setForeground(UiTheme.MUTED);
        table.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 11));
        table.getTableHeader().setReorderingAllowed(false);

        // Renderer tùy chỉnh tô màu theo loại cột và trạng thái kết nối giúp người dùng quét nhanh bằng mắt
        DefaultTableCellRenderer renderer = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object value, boolean selected,
                    boolean focus, int row, int column) {
                JLabel cell = (JLabel) super.getTableCellRendererComponent(t, value, selected, focus, row, column);
                cell.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 8));
                // Tô màu nền xen kẽ chẵn/lẻ (zebra striping) nếu dòng chưa được chọn
                cell.setBackground(selected ? new Color(34, 53, 82) : (row % 2 == 0 ? UiTheme.CARD : new Color(22, 35, 56)));
                cell.setForeground(UiTheme.WHITE);
                // Căn phải các cột số (Local Port, Remote Port, PID) để dễ so sánh
                if (column == 2 || column == 4 || column == 6) cell.setHorizontalAlignment(JLabel.RIGHT);
                else cell.setHorizontalAlignment(JLabel.LEFT);
                // Cột 0 (PROTOCOL): UDP màu xanh ngọc, TCP màu xanh dương
                if (column == 0) { cell.setFont(new Font("Segoe UI", Font.BOLD, 12)); cell.setForeground(String.valueOf(value).startsWith("UDP") ? UiTheme.TEAL : UiTheme.UPLOAD); }
                // Cột 5 (STATE): ESTABLISHED xanh lá, LISTEN xanh dương, trạng thái chờ/đóng màu vàng cam
                if (column == 5) {
                    cell.setFont(new Font("Consolas", Font.BOLD, 11));
                    String state = String.valueOf(value);
                    cell.setForeground(switch (state) {
                        case "ESTABLISHED" -> UiTheme.GREEN;
                        case "LISTEN" -> UiTheme.UPLOAD;
                        case "TIME_WAIT", "CLOSE_WAIT", "SYN_SENT", "SYN_RECEIVED", "FIN_WAIT_1", "FIN_WAIT_2" -> UiTheme.AMBER;
                        default -> UiTheme.MUTED;
                    });
                }
                return cell;
            }
        };
        for (int i = 0; i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setCellRenderer(renderer);
        int[] widths = {105, 220, 130, 220, 130, 210, 100};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
    }

    /** Điểm khởi chạy độc lập mở trực tiếp màn hình Connections (tab 1). */
    public static void main(String[] args) { MonitorSession.launch(1); }
}
