package com.nhom5.netmonitor.alert;

import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.core.ConnectionInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Bộ quản lý cảnh báo trung tâm đóng vai trò điều phối toàn bộ luồng xử lý cảnh báo.
 *
 * <p><b>Vai trò &amp; luồng dữ liệu:</b>
 * <ol>
 *   <li>Nhận dữ liệu đo đạc ({@link BandwidthSample}, {@link ConnectionInfo}) từ các luồng thu thập.</li>
 *   <li>Ủy quyền cho {@link AnomalyDetector} phân tích quy tắc và lọc cooldown.</li>
 *   <li>Các {@link AlertEvent} phát sinh được {@link #dispatch(List)} đưa vào bộ đệm lịch sử RAM
 *       (tối đa {@value #MAX_MEMORY_ALERTS} bản ghi, mới nhất ở đầu), gửi ra đa kênh qua
 *       {@link AlertNotifier} và thông báo tới toàn bộ UI/DB listener đã đăng ký.</li>
 * </ol>
 */
public final class AlertManager implements AutoCloseable {
    private static final int MAX_MEMORY_ALERTS = 500;

    private final AnomalyDetector detector;
    private final AlertNotifier notifier;
    // Lưu cảnh báo theo thứ tự mới nhất ở đầu (head) để truy xuất danh sách hiển thị O(n).
    private final Deque<AlertEvent> history = new ArrayDeque<>(MAX_MEMORY_ALERTS);
    // Dùng CopyOnWriteArrayList để duyệt an toàn khi có listener đăng ký/hủy từ luồng khác.
    private final List<Consumer<AlertEvent>> listeners = new CopyOnWriteArrayList<>();

    /** Khởi tạo {@code AlertManager} với bộ phát hiện và bộ gửi thông báo mặc định. */
    public AlertManager() {
        this(new AnomalyDetector(), new AlertNotifier());
    }

    /**
     * Khởi tạo {@code AlertManager} với các thành phần tùy chỉnh (tiện cho kiểm thử đơn vị).
     *
     * @param detector bộ máy phát hiện bất thường
     * @param notifier bộ gửi thông báo SystemTray / Telegram
     */
    public AlertManager(AnomalyDetector detector, AlertNotifier notifier) {
        this.detector = detector;
        this.notifier = notifier;
    }

    /** Trả về cấu hình cảnh báo đang áp dụng. */
    public AlertConfig config() {
        return detector.config();
    }

    /**
     * Cập nhật cấu hình quy tắc và kênh thông báo mới.
     *
     * @param newConfig cấu hình mới (nếu {@code null} sẽ dùng mặc định)
     */
    public void updateConfig(AlertConfig newConfig) {
        detector.updateConfig(newConfig);
    }

    /**
     * Đăng ký listener nhận sự kiện ngay khi có cảnh báo mới phát sinh.
     *
     * @param listener hàm xử lý sự kiện cảnh báo
     */
    public void addListener(Consumer<AlertEvent> listener) {
        if (listener != null) listeners.add(listener);
    }

    /**
     * Hủy đăng ký listener đã thêm trước đó.
     *
     * @param listener hàm xử lý cần gỡ bỏ
     */
    public void removeListener(Consumer<AlertEvent> listener) {
        listeners.remove(listener);
    }

    /**
     * Thêm một quy tắc IP/wildcard/CIDR vào danh sách đen và áp dụng ngay.
     *
     * @param ip chuỗi địa chỉ IP hoặc dải mạng cần chặn
     * @return cấu hình mới sau khi cập nhật
     */
    public synchronized AlertConfig addBlacklistIp(String ip) {
        return updateBlacklist(ip, true);
    }

    /**
     * Xóa một quy tắc IP/wildcard/CIDR khỏi danh sách đen và áp dụng ngay.
     *
     * @param ip chuỗi địa chỉ IP hoặc dải mạng cần gỡ bỏ
     * @return cấu hình mới sau khi cập nhật
     */
    public synchronized AlertConfig removeBlacklistIp(String ip) {
        return updateBlacklist(ip, false);
    }

    /** Helper dùng chung cho thao tác thêm/xóa một mục trong tập {@code blacklistedIps}. */
    private AlertConfig updateBlacklist(String ip, boolean add) {
        if (ip == null || ip.isBlank()) return config();
        Set<String> updated = new LinkedHashSet<>(config().blacklistedIps());
        String trimmed = ip.trim();
        if (add) {
            updated.add(trimmed);
        } else {
            updated.remove(trimmed);
        }
        AlertConfig next = config().withBlacklistedIps(updated);
        detector.updateConfig(next);
        return next;
    }

    /**
     * Đánh giá một mẫu băng thông và điều phối các cảnh báo phát sinh (nếu có).
     *
     * @param sample mẫu đo băng thông của một card mạng
     * @return danh sách cảnh báo đã phát sinh trong lần kiểm tra này
     */
    public List<AlertEvent> processBandwidth(BandwidthSample sample) {
        List<AlertEvent> fired = detector.evaluateBandwidth(sample);
        dispatch(fired);
        return fired;
    }

    /**
     * Đánh giá ảnh chụp danh sách kết nối mạng và điều phối các cảnh báo phát sinh (nếu có).
     *
     * @param connections danh sách kết nối TCP/UDP hiện hành
     * @return danh sách cảnh báo quét port / IP đen đã phát sinh
     */
    public List<AlertEvent> processConnections(List<ConnectionInfo> connections) {
        List<AlertEvent> fired = detector.evaluateConnections(connections);
        dispatch(fired);
        return fired;
    }

    /**
     * Nạp các cảnh báo cũ từ cơ sở dữ liệu vào bộ nhớ khi khởi động ứng dụng.
     * Chỉ khôi phục danh sách hiển thị, không gửi lại thông báo SystemTray/Telegram.
     *
     * @param stored danh sách cảnh báo đã sắp xếp mới nhất trước
     */
    public synchronized void preloadHistory(List<AlertEvent> stored) {
        if (stored == null) return;
        history.clear();
        for (AlertEvent event : stored) {
            if (history.size() >= MAX_MEMORY_ALERTS) {
                history.removeLast();
            }
            history.addLast(event);
        }
    }

    /**
     * Phát một cảnh báo thủ công (phục vụ nút kiểm thử, mô phỏng quét port hoặc kiểm tra SystemTray/Telegram).
     *
     * @param severity mức độ nghiêm trọng
     * @param category nhóm cảnh báo
     * @param sourceIp IP nguồn hoặc tên thành phần liên quan
     * @param title    tiêu đề ngắn của cảnh báo
     * @param message  nội dung chi tiết
     * @return sự kiện {@link AlertEvent} vừa được tạo và điều phối
     */
    public AlertEvent triggerManualAlert(AlertEvent.Severity severity, AlertEvent.Category category,
                                         String sourceIp, String title, String message) {
        AlertEvent event = new AlertEvent(
                System.nanoTime(),
                System.currentTimeMillis(),
                severity,
                category,
                sourceIp,
                title,
                message,
                false);
        dispatch(List.of(event));
        return event;
    }

    /**
     * Gửi tin nhắn kiểm thử cấu hình Telegram Bot API bất đồng bộ.
     *
     * @param botToken token của bot Telegram
     * @param chatId   chat ID đích
     * @return {@link CompletableFuture} chứa thông điệp kết quả thành công hoặc lỗi
     */
    public CompletableFuture<String> testTelegram(String botToken, String chatId) {
        return notifier.sendTestTelegram(botToken, chatId);
    }

    /** Kiểm tra hệ điều hành/môi trường hiện tại có hỗ trợ Windows SystemTray hay không. */
    public boolean isSystemTraySupported() {
        return notifier.isSystemTraySupported();
    }

    /**
     * Trả về bản sao danh sách cảnh báo trong bộ nhớ theo thứ tự mới nhất lên đầu.
     *
     * @return danh sách cảnh báo hiện lưu trong RAM
     */
    public synchronized List<AlertEvent> listAlerts() {
        return new ArrayList<>(history);
    }

    /**
     * Đếm số lượng cảnh báo chưa được người dùng xác nhận trong lịch sử RAM.
     *
     * @return số cảnh báo chưa đọc
     */
    public synchronized int unreadCount() {
        int count = 0;
        for (AlertEvent e : history) {
            if (!e.acknowledged()) count++;
        }
        return count;
    }

    /** Đánh dấu toàn bộ cảnh báo hiện có trong bộ nhớ là đã đọc. */
    public synchronized void acknowledgeAll() {
        List<AlertEvent> updated = new ArrayList<>(history.size());
        for (AlertEvent e : history) {
            updated.add(e.withAcknowledged(true));
        }
        history.clear();
        history.addAll(updated);
    }

    /** Xóa lịch sử cảnh báo trong RAM và đặt lại trạng thái cửa sổ trượt/cooldown của detector. */
    public synchronized void clearHistory() {
        history.clear();
        detector.reset();
    }

    /**
     * Đẩy từng cảnh báo mới vào hàng đợi lịch sử, gửi thông báo đa kênh và báo cho các listener.
     */
    private void dispatch(List<AlertEvent> events) {
        if (events.isEmpty()) return;
        AlertConfig cfg = config();
        for (AlertEvent event : events) {
            // Chỉ giữ khóa đồng bộ khi thao tác trên deque history để tránh giữ lock lúc gọi notifier/UI listener.
            synchronized (this) {
                if (history.size() >= MAX_MEMORY_ALERTS) {
                    history.removeLast();
                }
                history.addFirst(event);
            }
            notifier.notifyAlert(event, cfg);
            for (Consumer<AlertEvent> listener : listeners) {
                try {
                    listener.accept(event);
                } catch (RuntimeException ignored) {
                    // Cô lập ngoại lệ từ từng listener để không làm gián đoạn các listener còn lại.
                }
            }
        }
    }

    /** Giải phóng tài nguyên thông báo (TrayIcon và luồng nền gửi Telegram). */
    @Override
    public void close() {
        notifier.close();
    }
}
