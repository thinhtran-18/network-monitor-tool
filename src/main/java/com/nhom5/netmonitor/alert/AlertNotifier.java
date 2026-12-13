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
 * Bộ gửi thông báo cảnh báo đa kênh:
 * <ul>
 *   <li><b>Windows SystemTray:</b> hiển thị thông báo popup góc màn hình thông qua {@link SystemTray}.</li>
 *   <li><b>Telegram Bot API:</b> gửi tin nhắn cảnh báo bất đồng bộ qua HTTP POST tới
 *       {@code https://api.telegram.org/bot<TOKEN>/sendMessage}.</li>
 * </ul>
 */
public final class AlertNotifier implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(AlertNotifier.class.getName());
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy")
            .withZone(ZoneId.systemDefault());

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

    public AlertNotifier() {
        this(true);
    }

    public AlertNotifier(boolean allowTray) {
        this.allowTray = allowTray;
    }

    /** Kiểm tra môi trường hiện tại có hỗ trợ Windows SystemTray hay không. */
    public boolean isSystemTraySupported() {
        return allowTray && !GraphicsEnvironment.isHeadless() && SystemTray.isSupported();
    }

    /** Gửi thông báo cảnh báo qua các kênh đang bật trong {@code config}. */
    public void notifyAlert(AlertEvent event, AlertConfig config) {
        if (closed || event == null || config == null) return;
        if (config.systemTrayEnabled() && isSystemTraySupported()) {
            showTrayNotification(event);
        }
        if (config.telegramEnabled()
                && !config.telegramBotToken().isBlank()
                && !config.telegramChatId().isBlank()) {
            String text = formatTelegramText(event);
            executor.execute(() -> sendTelegramSync(config.telegramBotToken(), config.telegramChatId(), text));
        }
    }

    /** Gửi tin nhắn kiểm thử cấu hình Telegram Bot API và trả về kết quả bất đồng bộ cho UI. */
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

    private synchronized void showTrayNotification(AlertEvent event) {
        try {
            if (trayIcon == null) {
                TrayIcon icon = new TrayIcon(createTrayImage(), "Network Monitor Tool");
                icon.setImageAutoSize(true);
                SystemTray.getSystemTray().add(icon);
                trayIcon = icon;
            }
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

    private static String formatTelegramText(AlertEvent event) {
        return "[NetMonitor - " + event.severity().label().toUpperCase() + "]\n"
                + "Loại: " + event.category().label() + "\n"
                + "Tiêu đề: " + event.title() + "\n"
                + "Chi tiết: " + event.message() + "\n"
                + "Thời gian: " + TIME_FMT.format(Instant.ofEpochMilli(event.timestampMillis()));
    }

    private static String trimBody(String body) {
        if (body == null) return "";
        return body.length() > 140 ? body.substring(0, 140) + "..." : body;
    }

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
