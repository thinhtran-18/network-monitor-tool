package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.monitor.bandwidth.BandwidthMonitor.InterfaceInfo;
import com.nhom5.netmonitor.ui.MonitorSession.BandwidthCardState;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;

import static com.nhom5.netmonitor.ui.UiTheme.*;

/** Màn hình Dashboard hiển thị tốc độ trực tiếp, tổng phiên, biểu đồ và danh sách card mạng. */
public final class DashboardFrame extends MonitorFrame {
    private final MetricCard down = new MetricCard("Download Speed", TEAL, "↓");
    private final MetricCard up = new MetricCard("Upload Speed", UPLOAD, "↑");
    private final TotalsCard totals = new TotalsCard();
    private final UsageCard usage = new UsageCard();
    private final TrafficChart chart = new TrafficChart(18, 60, 716, 572);
    private final NetworkCard network = new NetworkCard();
    private boolean loadingCards;

    DashboardFrame(MonitorSession session) {
        super(session, "Dashboard", 0, 1440, 900);
        addPageComponent(down);
        addPageComponent(up);
        addPageComponent(totals);
        addPageComponent(usage);
        SurfacePanel traffic = new SurfacePanel(264, 224, 752, 652);
        traffic.add(label("Lưu lượng mạng theo thời gian", 20, 20, 360, 28, 17, WHITE, true));
        traffic.add(label("Download  /  Upload · 60 giây", 486, 20, 246, 26, 12, MUTED, false));
        chart.enableHoverDetails();
        chart.enableAreaFill();
        traffic.add(chart);
        addPageComponent(traffic);
        addPageComponent(network);
        network.cards.addActionListener(e -> {
            if (!loadingCards) session.viewCard((InterfaceInfo) network.cards.getSelectedItem());
        });
        session.loadCards(this);
    }

    /** Đồng bộ danh sách card hiển thị và trạng thái checkbox theo dõi mà không kích hoạt sự kiện chọn lại. */
    void setCards(List<InterfaceInfo> cards, Set<String> trackedIds, InterfaceInfo viewed) {
        loadingCards = true;
        try {
            if (!cardsMatchModel(cards)) {
                network.cards.setModel(new DefaultComboBoxModel<>(cards.toArray(InterfaceInfo[]::new)));
            }
            if (!Objects.equals(network.cards.getSelectedItem(), viewed)) {
                network.cards.setSelectedItem(viewed);
            }
            network.setTrackedCards(cards, trackedIds, session, () -> loadingCards);
        } finally {
            loadingCards = false;
        }
    }

    private boolean cardsMatchModel(List<InterfaceInfo> cards) {
        var model = network.cards.getModel();
        if (model.getSize() != cards.size()) return false;
        for (int i = 0; i < cards.size(); i++) {
            if (!Objects.equals(model.getElementAt(i), cards.get(i))) return false;
        }
        return true;
    }

    /** Cập nhật các thẻ tốc độ, tổng byte đã truyền, % băng thông và thông số card đang xem. */
    void showSample(BandwidthSample sample, long received, long sent, double maxDown, double maxUp,
                    BandwidthCardState state, String errorMessage) {
        down.update(sample == null ? null : sample.recvBytesPerSec(), maxDown);
        up.update(sample == null ? null : sample.sentBytesPerSec(), maxUp);
        totals.received.setText(sample == null ? "--" : TrafficChart.volume(received));
        totals.sent.setText(sample == null ? "--" : TrafficChart.volume(sent));
        usage.update(sample);
        network.update(sample, state, errorMessage);
    }

    /** Đưa chuỗi mẫu 60 giây gần nhất vào biểu đồ thời gian thực. */
    void showHistory(List<BandwidthSample> history) { chart.showSamples(history, 60_000, true); }

    private static final class MetricCard extends SurfacePanel {
        private final JLabel value;
        private final JLabel peak;

        MetricCard(String title, Color accent, String icon) {
            super(264 + (title.startsWith("Upload") ? 292 : 0), 88, 276, 120);
            add(label(title, 20, 20, 210, 22, 14, MUTED, false));
            value = label("--", 20, 49, 235, 42, 26, accent, true);
            peak = label("Cao nhất: --", 20, 88, 235, 20, 13, MUTED, false);
            add(value);
            add(peak);
            JPanel badge = new JPanel(null);
            badge.setBounds(230, 20, 26, 26);
            badge.setBackground(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 30));
            badge.add(label(icon, 5, 0, 20, 25, 18, accent, true));
            add(badge);
        }

        void update(Double rate, double max) {
            value.setText(rate == null ? "--" : TrafficChart.rate(rate));
            peak.setText(rate == null ? "Cao nhất: --" : "Cao nhất: " + TrafficChart.rate(max));
        }
    }

    private static final class TotalsCard extends SurfacePanel {
        private final JLabel received = label("--", 150, 52, 110, 23, 15, WHITE, true);
        private final JLabel sent = label("--", 150, 82, 110, 23, 15, WHITE, true);

        TotalsCard() {
            super(848, 88, 276, 120);
            add(label("Tổng dữ liệu trong phiên", 20, 20, 220, 22, 14, MUTED, false));
            add(label("●  Đã nhận", 20, 52, 115, 23, 14, MUTED, false));
            add(received);
            add(label("●  Đã gửi", 20, 82, 115, 23, 14, MUTED, false));
            add(sent);
            add(label("●", 20, 51, 16, 20, 12, TEAL, true));
            add(label("●", 20, 81, 16, 20, 12, UPLOAD, true));
        }
    }

    private static final class UsageCard extends SurfacePanel {
        private final JLabel value = label("--", 20, 51, 120, 40, 28, WHITE, true);
        private final JLabel link = label("", 138, 59, 124, 25, 12, MUTED, false);
        private double percent;

        UsageCard() {
            super(1140, 88, 276, 120);
            add(label("Băng thông sử dụng", 20, 20, 235, 22, 14, MUTED, false));
            add(value);
            add(link);
        }

        void update(BandwidthSample sample) {
            percent = sample == null ? 0 : sample.usagePercent().orElse(0);
            value.setText(sample != null && sample.usagePercent().isPresent()
                    ? String.format(Locale.ROOT, "%.1f%%", percent) : "--");
            link.setText(sample != null && sample.linkSpeedBitsPerSec() > 0
                    ? String.format(Locale.ROOT, "của %.0f Mbps", sample.linkSpeedBitsPerSec() / 1_000_000.0)
                    : "");
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            g.setColor(EDGE);
            g.fillRoundRect(20, 94, 236, 8, 8, 8);
            g.setColor(BLUE);
            g.fillRoundRect(20, 94, (int) (236 * percent / 100), 8, 8, 8);
        }
    }

    private static final class NetworkCard extends SurfacePanel {
        private final JComboBox<InterfaceInfo> cards = new JComboBox<>();
        private final JLabel[] values = new JLabel[7];
        private final TrackedListPanel trackedList = new TrackedListPanel();
        private final Map<String, JCheckBox> checkboxes = new LinkedHashMap<>();
        private List<InterfaceInfo> lastAvailable;

        NetworkCard() {
            super(1032, 224, 384, 652);
            add(label("Card đang xem chi tiết", 20, 16, 344, 24, 16, WHITE, true));
            cards.setBounds(20, 46, 344, 36);
            cards.setBackground(INPUT);
            cards.setForeground(WHITE);
            cards.setFont(new Font("Segoe UI", Font.PLAIN, 13));
            cards.setFocusable(false);
            add(cards);
            String[] captions = {"Trạng thái", "Địa chỉ IPv4", "Địa chỉ MAC", "Tốc độ liên kết",
                "Gói tin đã gửi", "Gói tin đã nhận", "Lỗi gửi / nhận"};
            for (int i = 0; i < captions.length; i++) {
                int y = 92 + i * 32;
                add(label(captions[i], 20, y, 132, 30, 13, MUTED, false));
                values[i] = label("--", 156, y, 208, 30, 13, i == 0 ? MUTED : WHITE, true);
                add(values[i]);
            }
            add(label("Các card đang theo dõi", 20, 326, 344, 24, 15, WHITE, true));
            JScrollPane trackedScroll = new JScrollPane(trackedList,
                    JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                    JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            trackedScroll.setBounds(20, 356, 344, 276);
            trackedScroll.setBorder(BorderFactory.createLineBorder(EDGE));
            trackedScroll.setBackground(INPUT);
            trackedScroll.getViewport().setBackground(INPUT);
            trackedScroll.getVerticalScrollBar().setUnitIncrement(20);
            add(trackedScroll);
        }

        /** Chỉ dựng lại danh sách checkbox khi danh sách card thay đổi; chuyển card chỉ cập nhật trạng thái chọn để giữ nguyên vị trí cuộn. */
        void setTrackedCards(List<InterfaceInfo> available, Set<String> trackedIds,
                             MonitorSession session, BooleanSupplier isLoading) {
            if (!Objects.equals(lastAvailable, available)) {
                lastAvailable = List.copyOf(available);
                trackedList.removeAll();
                checkboxes.clear();
                if (available.isEmpty()) {
                    JLabel empty = new JLabel("Chưa có card mạng");
                    empty.setFont(new Font("Segoe UI", Font.PLAIN, 12));
                    empty.setForeground(MUTED);
                    empty.setBorder(BorderFactory.createEmptyBorder(4, 2, 4, 2));
                    empty.setAlignmentX(Component.LEFT_ALIGNMENT);
                    trackedList.add(empty);
                } else {
                    for (InterfaceInfo card : available) {
                        JCheckBox box = new JCheckBox(card.toString(), trackedIds.contains(card.id()));
                        box.setToolTipText(card.toString());
                        box.setFont(new Font("Segoe UI", Font.PLAIN, 12));
                        box.setForeground(WHITE);
                        box.setBackground(INPUT);
                        box.setOpaque(false);
                        box.setFocusPainted(false);
                        box.setAlignmentX(Component.LEFT_ALIGNMENT);
                        box.setBorder(BorderFactory.createEmptyBorder(4, 2, 4, 2));
                        box.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                        box.setMaximumSize(new Dimension(Integer.MAX_VALUE, box.getPreferredSize().height));
                        box.addActionListener(e -> {
                            if (!isLoading.getAsBoolean()) {
                                session.setCardTracked(card, box.isSelected());
                            }
                        });
                        checkboxes.put(card.id(), box);
                        trackedList.add(box);
                    }
                }
                trackedList.revalidate();
                trackedList.repaint();
                return;
            }
            for (Map.Entry<String, JCheckBox> entry : checkboxes.entrySet()) {
                entry.getValue().setSelected(trackedIds.contains(entry.getKey()));
            }
        }

        void update(BandwidthSample sample, BandwidthCardState state, String errorMessage) {
            var stats = sample == null ? null : sample.adapterStats();
            applyCardState(values[0], state, errorMessage);
            values[1].setText(stats == null || stats.ipv4().isBlank() ? "--" : stats.ipv4());
            values[1].setToolTipText(values[1].getText());
            values[2].setText(stats == null || stats.mac().isBlank() ? "--" : stats.mac());
            values[3].setText(sample == null || sample.linkSpeedBitsPerSec() <= 0 ? "--"
                    : String.format(Locale.ROOT, "%.0f Mbps", sample.linkSpeedBitsPerSec() / 1_000_000.0));
            values[4].setText(stats == null ? "--" : Long.toString(stats.packetsSent()));
            values[5].setText(stats == null ? "--" : Long.toString(stats.packetsReceived()));
            values[6].setText(stats == null ? "--" : stats.sendErrors() + " / " + stats.receiveErrors());
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            g.setColor(EDGE);
            for (int i = 0; i < 7; i++) {
                int lineY = 123 + i * 32;
                g.drawLine(20, lineY, getWidth() - 20, lineY);
            }
        }
    }

    private static final class TrackedListPanel extends JPanel implements Scrollable {
        TrackedListPanel() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBackground(INPUT);
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 20; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(20, r.height - 20); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    public static void main(String[] args) { MonitorSession.launch(0); }
}
