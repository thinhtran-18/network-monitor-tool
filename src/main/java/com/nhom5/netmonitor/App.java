package com.nhom5.netmonitor;

import com.nhom5.netmonitor.ui.DashboardFrame;

/**
 * Điểm khởi chạy chính của ứng dụng giám sát mạng (Network Monitor Tool).
 *
 * <p>Lớp này đóng vai trò entry point khi chạy ứng dụng giao diện đồ họa (Swing),
 * chuyển tiếp lời gọi sang {@link DashboardFrame#main(String[])} để khởi tạo cửa sổ chính.
 */
public final class App {
    private App() {
    }

    /**
     * Hàm {@code main} khởi động toàn bộ ứng dụng desktop.
     *
     * @param args tham số dòng lệnh truyền vào (nếu có)
     */
    public static void main(String[] args) {
        // Ủy quyền cho DashboardFrame khởi tạo giao diện trên Event Dispatch Thread (EDT)
        DashboardFrame.main(args);
    }
}
