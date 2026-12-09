package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.BandwidthSample;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.JToolTip;
import org.jfree.chart.ChartFactory;
import org.jfree.chart.ChartPanel;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.plot.XYPlot;
import org.jfree.chart.renderer.xy.XYSplineRenderer;
import org.jfree.data.time.Millisecond;
import org.jfree.data.time.TimeSeries;
import org.jfree.data.time.TimeSeriesCollection;

/**
 * Biểu đồ đường thời gian thực xây dựng trên JFreeChart ({@link ChartPanel}),
 * hiển thị hai chuỗi Download/Upload bằng đường cong mượt {@link XYSplineRenderer}
 * kèm đường gióng dọc và tooltip chi tiết khi rê chuột.
 */
final class TrafficChart extends ChartPanel {
    private final TimeSeries download = new TimeSeries("Download");
    private final TimeSeries upload = new TimeSeries("Upload");
    // Bản sao các mẫu hiện có (đã sắp xếp tăng dần theo thời gian) phục vụ tìm nhị phân khi rê chuột
    private List<BandwidthSample> visibleSamples = List.of();
    private boolean hoverDetailsEnabled;

    /** Khởi tạo biểu đồ JFreeChart giao diện tối, cấu hình đường spline mượt và gắn sự kiện rê chuột. */
    TrafficChart(int x, int y, int width, int height) {
        super(ChartFactory.createTimeSeriesChart(null, null, "MB/s",
                new TimeSeriesCollection(), false, true, false));
        setBounds(x, y, width, height);
        JFreeChart chart = getChart();
        chart.setBackgroundPaint(UiTheme.CARD);
        XYPlot plot = chart.getXYPlot();
        TimeSeriesCollection data = new TimeSeriesCollection(download);
        data.addSeries(upload);
        plot.setDataset(data);
        plot.setBackgroundPaint(UiTheme.CARD);
        plot.setOutlineVisible(false);
        plot.setDomainGridlinePaint(UiTheme.EDGE);
        plot.setRangeGridlinePaint(UiTheme.EDGE);
        plot.getDomainAxis().setTickLabelPaint(UiTheme.MUTED);
        plot.getRangeAxis().setTickLabelPaint(UiTheme.MUTED);
        plot.getRangeAxis().setLabelPaint(UiTheme.MUTED);

        // Dùng XYSplineRenderer với độ chính xác 8 điểm nội suy để đường biểu đồ cong mượt hơn đường gấp khúc
        XYSplineRenderer renderer = new XYSplineRenderer(8, XYSplineRenderer.FillType.NONE);
        renderer.setSeriesPaint(0, UiTheme.TEAL);
        renderer.setSeriesPaint(1, UiTheme.UPLOAD);
        renderer.setSeriesStroke(0, new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        renderer.setSeriesStroke(1, new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        plot.setRenderer(renderer);

        // Cấu hình đường gióng dọc (domain crosshair) bám theo mẫu gần con trỏ chuột nhất
        plot.setDomainCrosshairPaint(new Color(UiTheme.MUTED.getRed(), UiTheme.MUTED.getGreen(),
                UiTheme.MUTED.getBlue(), 125));
        plot.setDomainCrosshairStroke(new BasicStroke(1f));
        plot.setDomainCrosshairLockedOnData(false);
        plot.setDomainCrosshairVisible(false);
        setMouseZoomable(false); // Tắt kéo chuột phóng to để tránh làm lệch khung thời gian cố định
        setToolTipText(""); // Đăng ký biểu đồ với TooltipManager của Swing để hiện chi tiết khi rê chuột.
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent event) { updateHover(event); }
        });
        addMouseListener(new MouseAdapter() {
            @Override public void mouseExited(MouseEvent event) {
                if (hoverDetailsEnabled) {
                    getChart().getXYPlot().setDomainCrosshairVisible(false);
                    setToolTipText(null);
                    setToolTipText("");
                }
            }
        });
    }

    /** Cập nhật chuỗi dữ liệu hiển thị trong khoảng thời gian cố định {@code duration} (ms). */
    void showSamples(List<BandwidthSample> history, long duration) {
        showSamples(history, duration, false);
    }

    /**
     * Cập nhật dữ liệu biểu đồ theo cửa sổ {@code duration} (ms).
     * Nếu {@code expandUntilFull} bật, trục X sẽ bắt đầu từ mẫu đầu tiên khi lịch sử chưa đủ cửa sổ
     * để biểu đồ giãn đầy màn hình ngay từ những giây đầu; đồng thời tắt thông báo tạm thời
     * ({@code setNotify(false)}) để chỉ vẽ lại 1 lần sau khi nạp xong toàn bộ mẫu.
     */
    void showSamples(List<BandwidthSample> history, long duration, boolean expandUntilFull) {
        long end = history.isEmpty() ? System.currentTimeMillis() : history.get(history.size() - 1).timestampMillis();
        long start = end - duration;
        if (expandUntilFull && !history.isEmpty()) {
            start = Math.max(start, history.get(0).timestampMillis());
        }
        visibleSamples = List.copyOf(history);
        // Tắt notify trong lúc nạp hàng loạt điểm để tránh JFreeChart vẽ lại sau mỗi điểm
        download.setNotify(false);
        upload.setNotify(false);
        download.clear();
        upload.clear();
        for (BandwidthSample sample : history) {
            if (sample.timestampMillis() < start) continue;
            Millisecond time = new Millisecond(new Date(sample.timestampMillis()));
            download.addOrUpdate(time, sample.recvBytesPerSec() / 1_000_000.0);
            upload.addOrUpdate(time, sample.sentBytesPerSec() / 1_000_000.0);
        }
        download.setNotify(true);
        upload.setNotify(true);
        // Đảm bảo miền trục X luôn hợp lệ (start < end) kể cả khi chỉ có 0 hoặc 1 mẫu
        if (start >= end) start = end - Math.max(1_000L, duration);
        getChart().getXYPlot().getDomainAxis().setRange(start, end);
    }

    /** Bật đường gióng dọc và tooltip xem tốc độ tại từng điểm thời gian. */
    void enableHoverDetails() {
        hoverDetailsEnabled = true;
    }

    /** Chuyển {@link XYSplineRenderer} sang chế độ tô vùng mờ dưới đường Download/Upload (dùng cho Dashboard). */
    void enableAreaFill() {
        XYSplineRenderer renderer = (XYSplineRenderer) getChart().getXYPlot().getRenderer();
        // FillType.TO_ZERO tô kín vùng từ đường cong spline xuống trục 0 với độ trong suốt (alpha = 42 / 34).
        renderer.setFillType(XYSplineRenderer.FillType.TO_ZERO);
        renderer.setSeriesFillPaint(0, new Color(UiTheme.TEAL.getRed(), UiTheme.TEAL.getGreen(),
                UiTheme.TEAL.getBlue(), 42));
        renderer.setSeriesFillPaint(1, new Color(UiTheme.UPLOAD.getRed(), UiTheme.UPLOAD.getGreen(),
                UiTheme.UPLOAD.getBlue(), 34));
    }

    /** Tùy biến hộp {@link JToolTip} theo giao diện tối đồng bộ với ứng dụng. */
    @Override public JToolTip createToolTip() {
        JToolTip tip = super.createToolTip();
        tip.setBackground(UiTheme.INPUT);
        tip.setForeground(UiTheme.WHITE);
        tip.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UiTheme.EDGE),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        return tip;
    }

    /** Tạo nội dung tooltip HTML hiển thị mốc giờ {@code HH:mm:ss} và tốc độ Download/Upload tại mẫu gần con trỏ nhất. */
    @Override public String getToolTipText(MouseEvent event) {
        if (!hoverDetailsEnabled || visibleSamples.isEmpty()) return null;
        BandwidthSample sample = sampleAt(event);
        if (sample == null) return null;
        DateTimeFormatter clock = DateTimeFormatter.ofPattern("HH:mm:ss")
                .withZone(ZoneId.systemDefault());
        return "<html><div style='font-family:Consolas;color:#94A3B8'>"
                + clock.format(Instant.ofEpochMilli(sample.timestampMillis()))
                + "<br><br><span style='color:#2DD4BF'>━</span> Download&nbsp; <b style='color:#F1F5F9'>"
                + rate(sample.recvBytesPerSec())
                + "</b><br><span style='color:#60A5FA'>━</span> Upload&nbsp;&nbsp;&nbsp;&nbsp; <b style='color:#F1F5F9'>"
                + rate(sample.sentBytesPerSec()) + "</b></div></html>";
    }

    /** Di chuyển đường gióng dọc đến mẫu gần vị trí chuột và cập nhật tooltip; ẩn đi nếu chuột ra ngoài vùng dữ liệu. */
    private void updateHover(MouseEvent event) {
        if (!hoverDetailsEnabled) return;
        BandwidthSample sample = sampleAt(event);
        if (sample == null) {
            getChart().getXYPlot().setDomainCrosshairVisible(false);
            setToolTipText(null);
            setToolTipText("");
            return;
        }
        getChart().getXYPlot().setDomainCrosshairValue(sample.timestampMillis());
        getChart().getXYPlot().setDomainCrosshairVisible(true);
        setToolTipText(getToolTipText(event));
    }

    /**
     * Quy đổi tọa độ pixel của chuột sang mốc thời gian trên trục X, rồi dùng tìm kiếm nhị phân
     * ({@code O(log n)}) trên {@code visibleSamples} để tìm mẫu có thời điểm gần con trỏ nhất.
     */
    private BandwidthSample sampleAt(MouseEvent event) {
        if (visibleSamples.isEmpty()) return null;
        // Chuyển tọa độ màn hình sang hệ tọa độ Java2D của JFreeChart và kiểm tra chuột có nằm trong vùng vẽ hay không
        Point2D point = translateScreenToJava2D(new Point(event.getX(), event.getY()));
        Rectangle2D dataArea = getChartRenderingInfo().getPlotInfo().getDataArea();
        if (dataArea == null || !dataArea.contains(point)) return null;
        XYPlot plot = getChart().getXYPlot();
        double targetTime = plot.getDomainAxis().java2DToValue(point.getX(), dataArea,
                plot.getDomainAxisEdge());
        // Tìm vị trí đầu tiên có timestamp >= targetTime bằng tìm kiếm nhị phân (O(log n)).
        int low = 0;
        int high = visibleSamples.size() - 1;
        while (low < high) {
            // Dịch bit >>> 1 tương đương (low + high) / 2 nhưng an toàn không tràn số nguyên.
            int mid = (low + high) >>> 1;
            if (visibleSamples.get(mid).timestampMillis() < targetTime) low = mid + 1;
            else high = mid;
        }
        // Vì low là phần tử đầu tiên >= targetTime, cần so sánh thêm với phần tử liền trước (low - 1) để chọn mẫu gần chuột nhất.
        if (low > 0 && Math.abs(visibleSamples.get(low - 1).timestampMillis() - targetTime)
                <= Math.abs(visibleSamples.get(low).timestampMillis() - targetTime)) low--;
        return visibleSamples.get(low);
    }

    /** Định dạng tốc độ băng thông (byte/giây) sang đơn vị thập phân {@code MB/s} (3 chữ số sau dấu phẩy). */
    static String rate(double bytesPerSecond) {
        return String.format(Locale.ROOT, "%.3f MB/s", bytesPerSecond / 1_000_000);
    }

    /** Định dạng dung lượng tích lũy theo đơn vị phù hợp (B, KB, MB, GB) để lưu lượng nhỏ không bị làm tròn thành 0.00 MB. */
    static String volume(long bytes) {
        if (bytes < 1_000L) {
            return bytes + " B";
        }
        if (bytes < 1_000_000L) {
            return String.format(Locale.ROOT, "%.2f KB", bytes / 1_000.0);
        }
        if (bytes < 1_000_000_000L) {
            return String.format(Locale.ROOT, "%.2f MB", bytes / 1_000_000.0);
        }
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0);
    }
}
