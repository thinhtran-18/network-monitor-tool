package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.ConnectionInfo;
import java.util.List;
import java.util.Objects;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;

/**
 * TableModel lưu danh sách bất biến làm cầu nối giữa dữ liệu kết nối của hệ điều hành
 * ({@link ConnectionInfo}) và bảng {@link javax.swing.JTable} trong Swing.
 */
public final class ConnectionTableModel extends AbstractTableModel {
    // Tiêu đề 7 cột tương ứng với thông tin mỗi kết nối TCP/UDP
    private static final String[] COLUMNS = {
        "PROTOCOL", "LOCAL IP", "LOCAL PORT", "REMOTE IP", "REMOTE PORT", "STATE", "PID"
    };

    // Snapshot bất biến hiện đang hiển thị trên bảng; chỉ được gán lại trên Swing EDT
    private List<ConnectionInfo> rows;

    /** Khởi tạo model rỗng khi chưa có dữ liệu quét kết nối. */
    public ConnectionTableModel() {
        this(List.of());
    }

    /** Khởi tạo model với danh sách kết nối ban đầu (sao chép bất biến để tránh bị sửa từ bên ngoài). */
    public ConnectionTableModel(List<ConnectionInfo> initialRows) {
        rows = List.copyOf(Objects.requireNonNull(initialRows, "initialRows"));
    }

    /**
     * Thay thế danh sách kết nối hiển thị một cách an toàn luồng (thread-safe).
     * Tạo bản sao bất biến ngay lập tức, sau đó chuyển việc gán {@code rows} và gọi
     * {@link #fireTableDataChanged()} sang Event Dispatch Thread (EDT) để tránh lỗi vẽ bảng Swing.
     */
    public void setRows(List<ConnectionInfo> newRows) {
        // Chụp bản sao bất biến ngay tại luồng gọi để tránh danh sách gốc bị sửa trong lúc chờ EDT thực thi.
        List<ConnectionInfo> snapshot = List.copyOf(Objects.requireNonNull(newRows, "newRows"));
        Runnable update = () -> {
            rows = snapshot;
            // Báo cho JTable và TableRowSorter vẽ lại toàn bộ dữ liệu mới trên EDT.
            fireTableDataChanged();
        };
        if (SwingUtilities.isEventDispatchThread()) update.run();
        else SwingUtilities.invokeLater(update);
    }

    /** Trả về đối tượng {@link ConnectionInfo} tại chỉ số dòng trong model. */
    public ConnectionInfo getConnectionAt(int rowIndex) {
        return rows.get(rowIndex);
    }

    @Override public int getRowCount() { return rows.size(); }

    @Override public int getColumnCount() { return COLUMNS.length; }

    @Override public String getColumnName(int column) { return COLUMNS[column]; }

    /**
     * Khai báo kiểu {@link Integer} cho các cột Port (2, 4) và PID (6) để {@code TableRowSorter}
     * sắp xếp đúng theo giá trị số (ví dụ: 80 < 443) thay vì sắp xếp theo thứ tự chữ cái.
     */
    @Override public Class<?> getColumnClass(int columnIndex) {
        return columnIndex == 2 || columnIndex == 4 || columnIndex == 6 ? Integer.class : String.class;
    }

    /** Lấy giá trị hiển thị cho từng ô; riêng trạng thái "N/A" (thường gặp ở UDP) được đổi thành "—". */
    @Override public Object getValueAt(int rowIndex, int columnIndex) {
        ConnectionInfo row = rows.get(rowIndex);
        return switch (columnIndex) {
            case 0 -> row.protocol();
            case 1 -> row.localAddress();
            case 2 -> row.localPort();
            case 3 -> row.remoteAddress();
            case 4 -> row.remotePort();
            case 5 -> "N/A".equalsIgnoreCase(row.state()) ? "—" : row.state();
            case 6 -> row.pid();
            default -> throw new IndexOutOfBoundsException("Unknown column: " + columnIndex);
        };
    }
}
