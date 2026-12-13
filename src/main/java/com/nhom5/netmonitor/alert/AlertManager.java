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
 * Bộ quản lý cảnh báo trung tâm: kết nối {@link AnomalyDetector}, {@link AlertNotifier},
 * kho lưu trữ lịch sử cảnh báo (tối đa 500 bản ghi trong RAM + callback lưu SQLite) và listener UI.
 */
public final class AlertManager implements AutoCloseable {
    private static final int MAX_MEMORY_ALERTS = 500;

    private final AnomalyDetector detector;
    private final AlertNotifier notifier;
    private final Deque<AlertEvent> history = new ArrayDeque<>(MAX_MEMORY_ALERTS);
    private final List<Consumer<AlertEvent>> listeners = new CopyOnWriteArrayList<>();

    public AlertManager() {
        this(new AnomalyDetector(), new AlertNotifier());
    }

    public AlertManager(AnomalyDetector detector, AlertNotifier notifier) {
        this.detector = detector;
        this.notifier = notifier;
    }

    public AlertConfig config() {
        return detector.config();
    }

    public void updateConfig(AlertConfig newConfig) {
        detector.updateConfig(newConfig);
    }

    public void addListener(Consumer<AlertEvent> listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeListener(Consumer<AlertEvent> listener) {
        listeners.remove(listener);
    }

    /** Thêm một IP/CIDR vào danh sách đen và trả về cấu hình mới. */
    public synchronized AlertConfig addBlacklistIp(String ip) {
        if (ip == null || ip.isBlank()) return config();
        Set<String> updated = new LinkedHashSet<>(config().blacklistedIps());
        updated.add(ip.trim());
        AlertConfig next = config().withBlacklistedIps(updated);
        detector.updateConfig(next);
        return next;
    }

    /** Xóa một IP/CIDR khỏi danh sách đen và trả về cấu hình mới. */
    public synchronized AlertConfig removeBlacklistIp(String ip) {
        if (ip == null || ip.isBlank()) return config();
        Set<String> updated = new LinkedHashSet<>(config().blacklistedIps());
        updated.remove(ip.trim());
        AlertConfig next = config().withBlacklistedIps(updated);
        detector.updateConfig(next);
        return next;
    }

    /** Kiểm tra mẫu băng thông và phát cảnh báo nếu vượt ngưỡng. */
    public List<AlertEvent> processBandwidth(BandwidthSample sample) {
        List<AlertEvent> fired = detector.evaluateBandwidth(sample);
        dispatch(fired);
        return fired;
    }

    /** Kiểm tra danh sách kết nối và phát cảnh báo quét port / IP đen nếu có. */
    public List<AlertEvent> processConnections(List<ConnectionInfo> connections) {
        List<AlertEvent> fired = detector.evaluateConnections(connections);
        dispatch(fired);
        return fired;
    }

    /** Nạp các cảnh báo cũ từ cơ sở dữ liệu khi khởi động ứng dụng (không gửi lại thông báo). */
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
     * Phát một cảnh báo thủ công (phục vụ nút kiểm thử / mô phỏng quét port hoặc kiểm tra SystemTray/Telegram).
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

    public CompletableFuture<String> testTelegram(String botToken, String chatId) {
        return notifier.sendTestTelegram(botToken, chatId);
    }

    public boolean isSystemTraySupported() {
        return notifier.isSystemTraySupported();
    }

    /** Trả về danh sách cảnh báo mới nhất lên đầu. */
    public synchronized List<AlertEvent> listAlerts() {
        return new ArrayList<>(history);
    }

    /** Đếm số cảnh báo chưa được người dùng xác nhận. */
    public synchronized int unreadCount() {
        int count = 0;
        for (AlertEvent e : history) {
            if (!e.acknowledged()) count++;
        }
        return count;
    }

    /** Đánh dấu tất cả cảnh báo là đã đọc. */
    public synchronized void acknowledgeAll() {
        List<AlertEvent> updated = new ArrayList<>(history.size());
        for (AlertEvent e : history) {
            updated.add(e.withAcknowledged(true));
        }
        history.clear();
        history.addAll(updated);
    }

    /** Xóa bộ đệm lịch sử cảnh báo trong bộ nhớ. */
    public synchronized void clearHistory() {
        history.clear();
        detector.reset();
    }

    private void dispatch(List<AlertEvent> events) {
        if (events.isEmpty()) return;
        AlertConfig cfg = config();
        for (AlertEvent event : events) {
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
                }
            }
        }
    }

    @Override
    public void close() {
        notifier.close();
    }
}
