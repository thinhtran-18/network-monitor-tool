package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.core.ConnectionInfo;
import com.nhom5.netmonitor.monitor.bandwidth.BandwidthMonitor.InterfaceInfo;
import com.nhom5.netmonitor.ui.MonitorSession.BandwidthCardState;
import com.nhom5.netmonitor.ui.UiTheme.SurfacePanel;
import java.awt.Color;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JProgressBar;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import javax.swing.SwingWorker;

/**
 * Màn hình Statistics (tab thứ ba) hiển thị số liệu tổng hợp theo phiên đo, biểu đồ lưu lượng
 * có thể đổi cửa sổ 1 / 5 / 15 phút, xếp hạng top 5 IP/Port đầu bên kia và tính năng xuất CSV.
 */
public final class StatisticsFrame extends MonitorFrame {
    // 4 thẻ thống kê phía trên: tổng nhận, tổng gửi, tốc độ trung bình và tốc độ cao nhất
    private final JLabel[] values = new JLabel[4];
    private final JLabel[] details = new JLabel[4];
    // 5 dòng xếp hạng top IP hoặc Port đầu bên kia kèm thanh tiến trình tỷ lệ
    private final JLabel[] breakdown = new JLabel[5];
    private final JProgressBar[] bars = new JProgressBar[5];
    private final TrafficChart chart = new TrafficChart(18, 52, 1116, 212);
    private final JLabel cardInfoLabel = UiTheme.label("Card: Chưa chọn card", 656, 94, 390, 38, 13, UiTheme.WHITE, true);
    private final JLabel cardStateLabel = UiTheme.label("Chưa chọn card", 1054, 94, 172, 38, 12, UiTheme.MUTED, true);
    private InterfaceInfo viewedCard;
    private List<BandwidthSample> history = List.of();
    private List<ConnectionInfo> connections = List.of();
    // Cửa sổ thời gian đang chọn (mặc định 1 phút = 60.000 ms), áp dụng cho cả biểu đồ và xuất CSV
    private long duration = 60_000L;
    // false = gom nhóm theo địa chỉ IP đầu bên kia; true = gom nhóm theo cổng (Port) đầu bên kia
    private boolean groupByPort;

    /** Khởi tạo đầy đủ thanh chọn khoảng thời gian, 4 thẻ chỉ số, biểu đồ và bảng top kết nối. */
    StatisticsFrame(MonitorSession session) {
        super(session, "Statistics", 2, 1440, 900);
        addTimeControls();
        addMetricCards();
        SurfacePanel rates = new SurfacePanel(264, 280, 1152, 280);
        rates.add(UiTheme.label("Lưu lượng theo thời gian", 20, 18, 380, 26, 16, UiTheme.WHITE, true));
        rates.add(UiTheme.label("Download  /  Upload", 930, 18, 200, 24, 12, UiTheme.MUTED, false));
        rates.add(chart);
        addPageComponent(rates);
        addBreakdown();
    }

    /** Tạo nhóm nút chọn cửa sổ thời gian (1 / 5 / 15 phút), thông tin card đang xem và nút Xuất CSV. */
    private void addTimeControls() {
        addPageComponent(UiTheme.label("Khoảng thời gian", 264, 94, 104, 38, 12, UiTheme.MUTED, false));
        ButtonGroup group = new ButtonGroup();
        int x = 372;
        String[] labels = {"1 phút", "5 phút", "15 phút"};
        long[] durations = {60_000L, 5 * 60_000L, 15 * 60_000L};
        int buttonWidth = 88;
        for (int i = 0; i < labels.length; i++) {
            long selectedDuration = durations[i];
            JToggleButton button = new JToggleButton(labels[i], i == 0);
            button.setBounds(x, 94, buttonWidth, 38);
            UiTheme.styleButton(button, UiTheme.INPUT, UiTheme.WHITE);
            // Khi đổi khoảng thời gian, vẽ lại biểu đồ ngay bằng lịch sử hiện có
            button.addActionListener(e -> {
                duration = selectedDuration;
                chart.showSamples(history, duration);
            });
            group.add(button);
            addPageComponent(button);
            x += buttonWidth;
        }
        addPageComponent(cardInfoLabel);
        cardStateLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        addPageComponent(cardStateLabel);
        JButton export = new JButton("Xuất CSV");
        export.setBounds(1240, 94, 176, 38);
        export.setBackground(UiTheme.BLUE);
        export.setForeground(Color.WHITE);
        UiTheme.styleButton(export, UiTheme.BLUE, Color.WHITE);
        export.addActionListener(e -> exportHistory());
        addPageComponent(export);
    }

    /** Tạo 4 thẻ chỉ số tổng hợp theo phiên (tổng nhận, tổng gửi, tốc độ trung bình, tốc độ cao nhất). */
    private void addMetricCards() {
        String[] titles = {
            "Tổng đã nhận (theo phiên)",
            "Tổng đã gửi (theo phiên)",
            "Tốc độ trung bình (theo phiên)",
            "Tốc độ cao nhất (theo phiên)"
        };
        for (int i = 0; i < titles.length; i++) {
            SurfacePanel card = new SurfacePanel(264 + 292 * i, 152, 276, 112);
            card.add(UiTheme.label(titles[i], 20, 14, 236, 22, 13, UiTheme.MUTED, false));
            values[i] = UiTheme.label("--", 20, 42, 240, 32, i < 2 ? 23 : 15, UiTheme.TEAL, true);
            details[i] = UiTheme.label(i < 2 ? "Chưa chọn card" : "", 20, 77, 240, 22, 13, UiTheme.MUTED, false);
            card.add(values[i]);
            card.add(details[i]);
            addPageComponent(card);
        }
    }

    /** Tạo khung bảng xếp hạng 5 địa chỉ IP hoặc Port đầu bên kia có nhiều kết nối nhất. */
    private void addBreakdown() {
        SurfacePanel card = new SurfacePanel(264, 576, 1152, 300);
        card.add(UiTheme.label("Số kết nối theo đầu bên kia", 20, 18, 580, 28, 16, UiTheme.WHITE, true));
        ButtonGroup group = new ButtonGroup();
        for (int i = 0; i < 2; i++) {
            boolean byPort = i == 1;
            JToggleButton button = new JToggleButton(byPort ? "Theo Port" : "Theo IP", !byPort);
            button.setBounds(920 + i * 100, 18, 100, 34);
            UiTheme.styleButton(button, UiTheme.INPUT, UiTheme.WHITE);
            button.addActionListener(e -> {
                groupByPort = byPort;
                updateBreakdown();
            });
            group.add(button);
            card.add(button);
        }
        for (int i = 0; i < breakdown.length; i++) {
            int y = 66 + 36 * i;
            breakdown[i] = UiTheme.label("", 28, y, 390, 32, 14, UiTheme.WHITE, false);
            bars[i] = new JProgressBar(0, 100);
            bars[i].setBounds(428, y + 7, 682, 18);
            bars[i].setBackground(UiTheme.INPUT);
            bars[i].setForeground(UiTheme.BLUE);
            bars[i].setBorderPainted(false);
            bars[i].setVisible(false);
            card.add(breakdown[i]);
            card.add(bars[i]);
        }
        addPageComponent(card);
        updateBreakdown();
    }

    /**
     * Cập nhật toàn bộ số liệu thống kê, biểu đồ và bảng top kết nối từ {@link MonitorSession}.
     * Chỉ vẽ lại biểu đồ khi card hoặc danh sách mẫu thay đổi, và chỉ tính lại top IP/Port khi danh sách kết nối đổi.
     */
    void showData(InterfaceInfo card, BandwidthCardState state, String errorMessage,
                  List<BandwidthSample> history, List<ConnectionInfo> connections,
                  long received, long sent, double avgDown, double avgUp, double maxDown, double maxUp) {
        boolean cardChanged = !Objects.equals(this.viewedCard, card);
        this.viewedCard = card;
        if (card == null) {
            cardInfoLabel.setText("Card: Chưa chọn card");
            cardInfoLabel.setToolTipText(null);
        } else {
            cardInfoLabel.setText("Card: " + card.displayName());
            cardInfoLabel.setToolTipText(card.toString());
        }
        UiTheme.applyCardState(cardStateLabel, state, errorMessage);

        boolean ready = !history.isEmpty();
        if (cardChanged || !this.history.equals(history)) chart.showSamples(history, duration);
        this.history = history;
        // So sánh tham chiếu vì MonitorSession tạo danh sách mới mỗi lần quét kết nối
        if (this.connections != connections) {
            this.connections = connections;
            updateBreakdown();
        }
        String cardSubtitle = card == null ? "Chưa chọn card" : card.displayName();
        String cardTooltip = card == null ? null : card.toString();
        values[0].setText(ready ? TrafficChart.volume(received) : "--");
        details[0].setText(cardSubtitle);
        details[0].setToolTipText(cardTooltip);
        values[1].setText(ready ? TrafficChart.volume(sent) : "--");
        details[1].setText(cardSubtitle);
        details[1].setToolTipText(cardTooltip);
        values[2].setText(ready ? "Nhận " + TrafficChart.rate(avgDown) : "--");
        details[2].setText(ready ? "Gửi " + TrafficChart.rate(avgUp) : "");
        values[3].setText(ready ? "Nhận " + TrafficChart.rate(maxDown) : "--");
        details[3].setText(ready ? "Gửi " + TrafficChart.rate(maxUp) : "");
    }

    /**
     * Gom nhóm và xếp hạng 5 địa chỉ IP hoặc Port đầu bên kia có nhiều kết nối nhất.
     * Bỏ qua các kết nối chưa có cổng đích ({@code remotePort <= 0} như socket đang LISTEN),
     * sau đó chuẩn hóa độ dài thanh {@link JProgressBar} theo phần tử đứng đầu (100%).
     */
    private void updateBreakdown() {
        // Chỉ đếm các kết nối đã có cổng đích hợp lệ (loại socket đang LISTEN có remotePort == 0).
        Map<String, Long> counts = connections.stream()
                .filter(row -> row.remotePort() > 0)
                .collect(Collectors.groupingBy(row -> groupByPort
                        ? Integer.toString(row.remotePort()) : row.remoteAddress(), Collectors.counting()));
        // Sắp xếp giảm dần theo số kết nối; nếu bằng nhau thì sắp theo tên IP/Port tăng dần để thứ tự ổn định.
        var top = counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue()
                .reversed().thenComparing(Map.Entry.comparingByKey())).limit(breakdown.length).toList();
        // Lấy giá trị lớn nhất làm mốc 100% để co tỷ lệ các thanh JProgressBar còn lại.
        long largest = top.isEmpty() ? 1 : top.get(0).getValue();
        for (int i = 0; i < breakdown.length; i++) {
            bars[i].setVisible(i < top.size());
            if (i < top.size()) bars[i].setValue((int) (100.0 * top.get(i).getValue() / largest));
            breakdown[i].setText(i < top.size()
                    ? top.get(i).getKey() + "     " + top.get(i).getValue() + " kết nối"
                    : i == 0 ? "Chưa có kết nối với đầu bên kia" : "");
        }
    }

    /**
     * Lọc các mẫu băng thông của card đang xem trong cửa sổ thời gian (1 / 5 / 15 phút)
     * và ghi ra tệp CSV UTF-8 ở luồng nền bằng {@link SwingWorker} để không làm đơ giao diện.
     */
    private void exportHistory() {
        // Chụp lại trạng thái hiện tại trên EDT trước khi mở hộp thoại chọn tệp và chạy luồng nền
        InterfaceInfo exportCard = this.viewedCard;
        List<BandwidthSample> currentHistory = this.history;
        long activeDuration = this.duration;
        if (exportCard == null || currentHistory.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Chưa có mẫu băng thông trong khoảng đã chọn để xuất.");
            return;
        }
        // Xác định mốc [start, end] dựa trên mẫu mới nhất và cửa sổ thời gian đang chọn
        long end = currentHistory.get(currentHistory.size() - 1).timestampMillis();
        long start = end - activeDuration;
        String cardId = exportCard.id();
        List<BandwidthSample> filtered = currentHistory.stream()
                .filter(sample -> Objects.equals(cardId, sample.interfaceId()))
                .filter(sample -> sample.timestampMillis() >= start && sample.timestampMillis() <= end)
                .toList();
        if (filtered.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Chưa có mẫu băng thông trong khoảng đã chọn để xuất.");
            return;
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File("netmonitor-stats-" + sanitizeFileNamePart(cardId) + ".csv"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        var target = chooser.getSelectedFile().toPath();
        if (Files.exists(target) && JOptionPane.showConfirmDialog(this, "Ghi đè tệp đã có?",
                "Xuất CSV", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;

        String defaultCardName = exportCard.displayName();
        // Ghi tệp trong SwingWorker: doInBackground() chạy trên luồng nền để không đơ UI, done() tự quay lại EDT báo kết quả.
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws IOException {
                try (var writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
                    writer.write("card_id,card_name,timestamp_ms,recv_bytes_per_second,sent_bytes_per_second\n");
                    String escapedId = csvEscape(cardId);
                    for (BandwidthSample sample : filtered) {
                        String rawName = (sample.displayName() != null && !sample.displayName().isBlank())
                                ? sample.displayName() : defaultCardName;
                        writer.write(escapedId + "," + csvEscape(rawName) + ","
                                + sample.timestampMillis() + ","
                                + sample.recvBytesPerSec() + ","
                                + sample.sentBytesPerSec() + "\n");
                    }
                }
                return null;
            }

            /** Chạy lại trên EDT sau khi ghi xong để hiển thị thông báo thành công hoặc chi tiết lỗi. */
            @Override protected void done() {
                try {
                    // Gọi get() để nhận lại ngoại lệ IOException (nếu có) phát sinh trong doInBackground().
                    get();
                    JOptionPane.showMessageDialog(StatisticsFrame.this, "Đã lưu " + target);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    JOptionPane.showMessageDialog(StatisticsFrame.this,
                            "Xuất CSV bị gián đoạn.",
                            "Lỗi xuất CSV", JOptionPane.ERROR_MESSAGE);
                } catch (Exception e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    String detail = cause.getMessage() != null && !cause.getMessage().isBlank()
                            ? cause.getMessage()
                            : cause.getClass().getSimpleName();
                    JOptionPane.showMessageDialog(StatisticsFrame.this,
                            "Không thể xuất CSV: " + detail,
                            "Lỗi xuất CSV", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    /** Thay thế các ký tự không hợp lệ trong tên tệp (dấu cách, gạch chéo, hai chấm...) bằng dấu gạch dưới. */
    private static String sanitizeFileNamePart(String raw) {
        if (raw == null || raw.isBlank()) return "card";
        String sanitized = raw.replaceAll("[^a-zA-Z0-9._-]", "_");
        return sanitized.isBlank() ? "card" : sanitized;
    }

    /**
     * Escape giá trị chuỗi theo chuẩn RFC 4180 cho định dạng CSV:
     * nếu chuỗi chứa dấu phẩy, ngoặc kép hoặc xuống dòng thì bao bằng ngoặc kép và nhân đôi dấu {@code "} bên trong.
     */
    private static String csvEscape(String value) {
        if (value == null) return "";
        boolean needsQuotes = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (!needsQuotes) return value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /** Điểm khởi chạy độc lập mở trực tiếp màn hình Statistics (tab 2). */
    public static void main(String[] args) { MonitorSession.launch(2); }
}
