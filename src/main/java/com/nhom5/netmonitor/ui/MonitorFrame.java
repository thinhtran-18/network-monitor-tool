package com.nhom5.netmonitor.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Rectangle;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.IdentityHashMap;
import java.util.Map;
import javax.swing.JPanel;

/** Responsive content card hosted inside the shared application window. */
abstract class MonitorFrame extends JPanel {
    static final int SIDEBAR_WIDTH = 240;
    static final int HEADER_HEIGHT = 64;

    protected final MonitorSession session;
    private final String pageTitle;
    private final int pageIndex;
    private final int logicalWidth;
    private final int logicalHeight;
    private final Map<Component, OriginalState> original = new IdentityHashMap<>();
    private boolean responsiveReady;

    MonitorFrame(MonitorSession session, String pageTitle, int pageIndex, int frameWidth, int frameHeight) {
        this.session = session;
        this.pageTitle = pageTitle;
        this.pageIndex = pageIndex;
        this.logicalWidth = Math.max(1, frameWidth - SIDEBAR_WIDTH);
        this.logicalHeight = Math.max(1, frameHeight - HEADER_HEIGHT);
        setLayout(null);
        setOpaque(true);
        setBackground(UiTheme.BG);
        setPreferredSize(new Dimension(logicalWidth, logicalHeight));
        setMinimumSize(new Dimension(0, logicalHeight));
    }

    protected final void addPageComponent(Component component) {
        Rectangle bounds = component.getBounds();
        bounds.translate(-SIDEBAR_WIDTH, -HEADER_HEIGHT);
        component.setBounds(bounds);
        add(component);
    }

    final String pageTitle() { return pageTitle; }
    final int pageIndex() { return pageIndex; }
    final int logicalWidth() { return logicalWidth; }

    final void prepareResponsiveLayout() {
        original.clear();
        capture(this);
        responsiveReady = true;
        revalidate();
    }

    private void capture(Container parent) {
        for (Component child : parent.getComponents()) {
            original.put(child, new OriginalState(child.getBounds(), child.getFont()));
            if (child instanceof Container container) capture(container);
        }
    }

    @Override
    public void doLayout() {
        if (!responsiveReady || getWidth() <= 0) return;
        double scale = Math.min(1.0, getWidth() / (double) logicalWidth);
        if (scale <= 0) return;
        applyScale(this, scale);
    }

    private void applyScale(Container parent, double scale) {
        for (Component child : parent.getComponents()) {
            OriginalState state = original.get(child);
            if (state == null) continue;
            if (parent.getLayout() == null) {
                Rectangle bounds = state.bounds();
                child.setBounds((int) Math.round(bounds.x * scale), bounds.y,
                        Math.max(1, (int) Math.round(bounds.width * scale)), bounds.height);
            }
            Font font = state.font();
            if (font != null) {
                child.setFont(font.deriveFont(Math.max(9f, font.getSize2D() * (float) scale)));
            }
            if (child instanceof Container container) applyScale(container, scale);
        }
    }

    final void showStatus(String status, long timestamp) {
        session.showStatus(this, status, timestamp);
    }

    static String formatTime(long timestamp) {
        return DateTimeFormatter.ofPattern("HH:mm:ss")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(timestamp));
    }

    private record OriginalState(Rectangle bounds, Font font) { }
}