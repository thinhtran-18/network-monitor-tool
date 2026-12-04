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

/** Binds live samples to the chart area of the existing Swing cards. */
final class TrafficChart extends ChartPanel {
    private final TimeSeries download = new TimeSeries("Download");
    private final TimeSeries upload = new TimeSeries("Upload");
    private List<BandwidthSample> visibleSamples = List.of();
    private boolean hoverDetailsEnabled;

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
        XYSplineRenderer renderer = new XYSplineRenderer(8, XYSplineRenderer.FillType.NONE);
        renderer.setSeriesPaint(0, UiTheme.TEAL);
        renderer.setSeriesPaint(1, UiTheme.UPLOAD);
        renderer.setSeriesStroke(0, new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        renderer.setSeriesStroke(1, new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        plot.setRenderer(renderer);
        plot.setDomainCrosshairPaint(new Color(UiTheme.MUTED.getRed(), UiTheme.MUTED.getGreen(),
                UiTheme.MUTED.getBlue(), 125));
        plot.setDomainCrosshairStroke(new BasicStroke(1f));
        plot.setDomainCrosshairLockedOnData(false);
        plot.setDomainCrosshairVisible(false);
        setMouseZoomable(false);
        setToolTipText(""); // Registers this chart with Swing's tooltip manager.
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

    void showSamples(List<BandwidthSample> history, long duration) {
        showSamples(history, duration, false);
    }

    void showSamples(List<BandwidthSample> history, long duration, boolean expandUntilFull) {
        long end = history.isEmpty() ? System.currentTimeMillis() : history.get(history.size() - 1).timestampMillis();
        long start = end - duration;
        if (expandUntilFull && !history.isEmpty()) {
            start = Math.max(start, history.get(0).timestampMillis());
        }
        visibleSamples = List.copyOf(history);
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
        if (start >= end) start = end - Math.max(1_000L, duration);
        getChart().getXYPlot().getDomainAxis().setRange(start, end);
    }

    void enableHoverDetails() {
        hoverDetailsEnabled = true;
    }

    void enableAreaFill() {
        XYSplineRenderer renderer = (XYSplineRenderer) getChart().getXYPlot().getRenderer();
        renderer.setFillType(XYSplineRenderer.FillType.TO_ZERO);
        renderer.setSeriesFillPaint(0, new Color(UiTheme.TEAL.getRed(), UiTheme.TEAL.getGreen(),
                UiTheme.TEAL.getBlue(), 42));
        renderer.setSeriesFillPaint(1, new Color(UiTheme.UPLOAD.getRed(), UiTheme.UPLOAD.getGreen(),
                UiTheme.UPLOAD.getBlue(), 34));
    }

    @Override public JToolTip createToolTip() {
        JToolTip tip = super.createToolTip();
        tip.setBackground(UiTheme.INPUT);
        tip.setForeground(UiTheme.WHITE);
        tip.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UiTheme.EDGE),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        return tip;
    }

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

    private BandwidthSample sampleAt(MouseEvent event) {
        if (visibleSamples.isEmpty()) return null;
        Point2D point = translateScreenToJava2D(new Point(event.getX(), event.getY()));
        Rectangle2D dataArea = getChartRenderingInfo().getPlotInfo().getDataArea();
        if (dataArea == null || !dataArea.contains(point)) return null;
        XYPlot plot = getChart().getXYPlot();
        double targetTime = plot.getDomainAxis().java2DToValue(point.getX(), dataArea,
                plot.getDomainAxisEdge());
        int low = 0;
        int high = visibleSamples.size() - 1;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (visibleSamples.get(mid).timestampMillis() < targetTime) low = mid + 1;
            else high = mid;
        }
        if (low > 0 && Math.abs(visibleSamples.get(low - 1).timestampMillis() - targetTime)
                <= Math.abs(visibleSamples.get(low).timestampMillis() - targetTime)) low--;
        return visibleSamples.get(low);
    }

    static String rate(double bytesPerSecond) {
        return String.format(Locale.ROOT, "%.3f MB/s", bytesPerSecond / 1_000_000);
    }

    static String volume(long bytes) {
        return bytes >= 1_000_000_000
                ? String.format(Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0)
                : String.format(Locale.ROOT, "%.2f MB", bytes / 1_000_000.0);
    }
}
