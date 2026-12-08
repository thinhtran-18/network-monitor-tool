package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.ConnectionInfo;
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

/** Màn hình Connections hiển thị bảng kết nối mạng đang hoạt động kèm bộ lọc giao thức, trạng thái và tìm kiếm IP. */
public final class ConnectionsFrame extends MonitorFrame {
    private static final String SEARCH_PLACEHOLDER = "Tìm theo địa chỉ IP...";
    private final JTable table;
    private final ConnectionTableModel tableModel;
    private final TableRowSorter<ConnectionTableModel> sorter;
    private final JTextField search = UiTheme.textField(SEARCH_PLACEHOLDER);
    private String protocolFilter = "All";
    private String stateFilter = "Tất cả trạng thái";
    private int totalConnectionCount;
    private boolean connectionError;
    private String connectionErrorMessage;
    private final JLabel countLabel = UiTheme.label("", 0, 0, 170, 34, 12, UiTheme.MUTED, false);
    private JButton refreshButton;

    ConnectionsFrame(MonitorSession session) {
        super(session, "Connections", 1, 1440, 900);
        tableModel = new ConnectionTableModel();
        table = new JTable(tableModel);
        sorter = new TableRowSorter<>(tableModel);
        table.setRowSorter(sorter);
        addToolbar();
        styleTable();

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
     * Thay thế snapshot kết nối hiện tại. An toàn khi gọi từ luồng nền; toàn bộ cập nhật model và bộ đếm
     * đều được chuyển về Swing EDT.
     */
    public void setConnections(List<ConnectionInfo> connections) {
        setConnections(connections, false, null);
    }

    /**
     * Thay thế snapshot kết nối kèm trạng thái lỗi trên Swing EDT.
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
        if (SwingUtilities.isEventDispatchThread()) update.run();
        else SwingUtilities.invokeLater(update);
    }

    private void addToolbar() {
        SurfacePanel bar = new SurfacePanel(264, 88, 1152, 72);
        search.setBounds(18, 18, 320, 36);
        search.setForeground(UiTheme.MUTED);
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
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { applyFilters(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { applyFilters(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilters(); }
        });
        bar.add(search);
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
        JComboBox<String> states = new JComboBox<>(new String[]{"Tất cả trạng thái", "ESTABLISHED", "LISTEN", "TIME_WAIT", "CLOSE_WAIT"});
        states.setBounds(604, 18, 200, 36); states.setBackground(UiTheme.INPUT); states.setForeground(UiTheme.WHITE);
        states.setFont(new Font("Segoe UI", Font.PLAIN, 13)); states.setFocusable(false);
        states.addActionListener(e -> { stateFilter = (String) states.getSelectedItem(); applyFilters(); });
        bar.add(states);
        countLabel.setBounds(830, 18, 168, 36); bar.add(countLabel);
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

    /** Áp dụng bộ lọc giao thức, trạng thái và chuỗi tìm kiếm vào {@link TableRowSorter}. */
    private void applyFilters() {
        if (sorter == null) return;
        String text = search.getText().trim();
        if (SEARCH_PLACEHOLDER.equals(text)) text = "";
        final String query = text;
        sorter.setRowFilter(new RowFilter<>() {
            @Override public boolean include(Entry<? extends ConnectionTableModel, ? extends Integer> entry) {
                String protocol = entry.getStringValue(0);
                String state = entry.getStringValue(5);
                boolean matchesProtocol = protocolFilter.equals("All") || protocol.startsWith(protocolFilter);
                boolean matchesState = stateFilter.equals("Tất cả trạng thái") || stateFilter.equals(state);
                boolean matchesText = query.isEmpty();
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
        DefaultTableCellRenderer renderer = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object value, boolean selected,
                    boolean focus, int row, int column) {
                JLabel cell = (JLabel) super.getTableCellRendererComponent(t, value, selected, focus, row, column);
                cell.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 8));
                cell.setBackground(selected ? new Color(34, 53, 82) : (row % 2 == 0 ? UiTheme.CARD : new Color(22, 35, 56)));
                cell.setForeground(UiTheme.WHITE);
                if (column == 2 || column == 4 || column == 6) cell.setHorizontalAlignment(JLabel.RIGHT);
                else cell.setHorizontalAlignment(JLabel.LEFT);
                if (column == 0) { cell.setFont(new Font("Segoe UI", Font.BOLD, 12)); cell.setForeground(String.valueOf(value).startsWith("UDP") ? UiTheme.TEAL : UiTheme.UPLOAD); }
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

    public static void main(String[] args) { MonitorSession.launch(1); }
}
