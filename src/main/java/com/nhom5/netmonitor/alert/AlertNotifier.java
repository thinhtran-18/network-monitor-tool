package com.nhom5.netmonitor.alert;

import com.google.gson.JsonObject;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Bộ gửi thông báo cảnh báo đa kênh cho hệ thống giám sát mạng.
 *
 * <p><b>Vai trò &amp; luồng dữ liệu:</b>
 * <ul>
 *   <li>Nhận {@link AlertEvent} và {@link AlertConfig} từ {@link AlertManager#dispatch}.</li>
 *   <li><b>Windows SystemTray:</b> gắn một {@link TrayIcon} vào khay hệ thống (nếu môi trường hỗ trợ)
 *       và hiển thị thông báo nổi tương ứng với mức độ {@link AlertEvent.Severity}.</li>
 *   <li><b>Telegram Bot API:</b> định dạng nội dung cảnh báo và đẩy tác vụ HTTP POST JSON vào
 *       {@link ExecutorService} nền đơn luồng tới {@code https://api.telegram.org/bot<TOKEN>/sendMessage}
 *       để không làm nghẽn luồng thu thập hoặc giao diện.</li>
 * </ul>
 */
public final class AlertNotifier implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(AlertNotifier.class.getName());
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy")
            .withZone(ZoneId.systemDefault());

    // Dùng đơn luồng daemon để tuần tự hóa các request HTTP tới Telegram và không cản JVM thoát khi tắt app.
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "alert-notifier");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final boolean allowTray;
    private TrayIcon trayIcon;
    private volatile boolean closed;

    /** Khởi tạo {@code AlertNotifier} với quyền sử dụng SystemTray được bật mặc định. */
    public AlertNotifier() {
        this(true);
    }

    /**
     * Khởi tạo {@code AlertNotifier} với tùy chọn cho phép dùng SystemTray hay không
     * (truyền {@code false} trong unit test để tránh hiện popup thật lên desktop).
     *
     * @param allowTray {@code true} để cho phép hiển thị SystemTray khi hệ điều hành hỗ trợ
     */
    public AlertNotifier(boolean allowTray) {
        this.allowTray = allowTray;
    }

    /**
     * Kiểm tra môi trường hiện tại có hỗ trợ Windows SystemTray hay không.
     *
     * @return {@code true} nếu được phép dùng tray, không ở chế độ headless và OS hỗ trợ {@link SystemTray}
     */
    public boolean isSystemTraySupported() {
        return allowTray && !GraphicsEnvironment.isHeadless() && SystemTray.isSupported();
    }

    /**
     * Gửi thông báo cảnh báo qua các kênh đang được bật trong {@code config}.
     *
     * @param event  sự kiện cảnh báo cần gửi
     * @param config cấu hình kênh thông báo hiện tại
     */
    public void notifyAlert(AlertEvent event, AlertConfig config) {
        if (closed || event == null || config == null) return;
        if (config.systemTrayEnabled() && isSystemTraySupported()) {
            showTrayNotification(event);
        }
        if (config.telegramEnabled()
                && !config.telegramBotToken().isBlank()
                && !config.telegramChatId().isBlank()) {
            String text = formatTelegramText(event);
            // Đẩy sang luồng nền để không chặn luồng xử lý cảnh báo khi mạng chậm hoặc mất kết nối.
            executor.execute(() -> sendTelegramSync(config.telegramBotToken(), config.telegramChatId(), text));
        }
    }

    /**
     * Gửi tin nhắn kiểm thử cấu hình Telegram Bot API và trả về kết quả bất đồng bộ cho giao diện.
     *
     * @param botToken token của Telegram Bot
     * @param chatId   ID người nhận/nhóm nhận tin nhắn
     * @return {@link CompletableFuture} chứa thông báo kết quả gửi thành công hay lỗi
     */
    public CompletableFuture<String> sendTestTelegram(String botToken, String chatId) {
        if (closed) {
            return CompletableFuture.completedFuture("Bộ thông báo đã đóng.");
        }
        if (botToken == null || botToken.isBlank() || chatId == null || chatId.isBlank()) {
            return CompletableFuture.completedFuture("Vui lòng nhập đầy đủ Bot Token và Chat ID.");
        }
        String text = "[NetMonitor] Kiểm tra kết nối Telegram Bot thành công lúc "
                + TIME_FMT.format(Instant.now());
        return CompletableFuture.supplyAsync(
                () -> sendTelegramSync(botToken.trim(), chatId.trim(), text),
                executor);
    }

    /**
     * Khởi tạo lười (lazy-init) biểu tượng khay hệ thống trên Windows và hiển thị bong bóng thông báo.
     */
    private synchronized void showTrayNotification(AlertEvent event) {
        try {
            if (trayIcon == null) {
                TrayIcon icon = new TrayIcon(createTrayImage(), "Network Monitor Tool");
                icon.setImageAutoSize(true);
                SystemTray.getSystemTray().add(icon);
                trayIcon = icon;
            }
            // Ánh xạ mức độ cảnh báo sang kiểu biểu tượng thông báo chuẩn của Windows SystemTray.
            TrayIcon.MessageType type = switch (event.severity()) {
                case CRITICAL -> TrayIcon.MessageType.ERROR;
                case WARNING -> TrayIcon.MessageType.WARNING;
                case INFO -> TrayIcon.MessageType.INFO;
            };
            trayIcon.displayMessage("NetMonitor — " + event.title(), event.message(), type);
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Không thể hiển thị thông báo SystemTray", ex);
        }
    }

    /**
     * Thực hiện HTTP POST đồng bộ tới Telegram Bot API {@code /sendMessage} với thân JSON UTF-8.
     */
    private String sendTelegramSync(String token, String chatId, String text) {
        try {
            String url = "https://api.telegram.org/bot" + token + "/sendMessage";
            JsonObject payload = new JsonObject();
            payload.addProperty("chat_id", chatId);
            payload.addProperty("text", text);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return "Đã gửi Telegram thành công (HTTP " + response.statusCode() + ").";
            }
            return "Telegram trả về lỗi HTTP " + response.statusCode() + ": " + trimBody(response.body());
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Lỗi gửi cảnh báo Telegram", ex);
            return "Không gửi được Telegram: " + ex.getMessage();
        }
    }

    /** Định dạng nội dung cảnh báo thành văn bản dễ đọc khi gửi qua Telegram. */
    private static String formatTelegramText(AlertEvent event) {
        return "[NetMonitor - " + event.severity().label().toUpperCase() + "]\n"
                + "Loại: " + event.category().label() + "\n"
                + "Tiêu đề: " + event.title() + "\n"
                + "Chi tiết: " + event.message() + "\n"
                + "Thời gian: " + TIME_FMT.format(Instant.ofEpochMilli(event.timestampMillis()));
    }

    /** Cắt gọn nội dung phản hồi lỗi từ API để tránh tràn thông báo trên UI. */
    private static String trimBody(String body) {
        if (body == null) return "";
        return body.length() > 140 ? body.substring(0, 140) + "..." : body;
    }

    /** Vẽ trực tiếp icon 16x16 bằng Java2D để SystemTray hoạt động độc lập, không cần tệp ảnh ngoài. */
    private static BufferedImage createTrayImage() {
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(37, 99, 235));
        g.fillRoundRect(0, 0, 16, 16, 4, 4);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(1.5f));
        g.drawPolyline(new int[]{2, 5, 7, 10, 14}, new int[]{9, 9, 4, 12, 8}, 5);
        g.dispose();
        return image;
    }

    /** Gỡ biểu tượng khỏi SystemTray và dừng luồng nền gửi Telegram khi đóng ứng dụng. */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        if (trayIcon != null && isSystemTraySupported()) {
            try {
                SystemTray.getSystemTray().remove(trayIcon);
            } catch (Exception ignored) {
            }
            trayIcon = null;
        }
        executor.shutdownNow();
    }
}
