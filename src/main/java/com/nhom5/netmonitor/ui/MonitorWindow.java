package com.nhom5.netmonitor.ui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;

/** Cửa sổ chính duy nhất chứa thanh điều hướng và toàn bộ các màn hình con để tránh nhấp nháy khi chuyển trang. */
final class MonitorWindow extends javax.swing.JFrame {
    private static final int LOGICAL_WIDTH = 1200;
    private static final int LOGICAL_HEIGHT = 836;

    private final MonitorSession session;
    private final CardLayout cards = new CardLayout();
    private final PageDeck pageDeck = new PageDeck();
    private final Header header = new Header();
    private final Sidebar sidebar;
    private boolean maximized = true;
    private Rectangle normalBounds;

    MonitorWindow(MonitorSession session) {
        super("NetMonitor");
        this.session = session;
        sidebar = new Sidebar(session);
        setUndecorated(true);
        setDefaultCloseOperation(javax.swing.JFrame.DO_NOTHING_ON_CLOSE);
        setResizable(false);

        JPanel body = new JPanel(new BorderLayout());
        body.setBackground(UiTheme.BG);
        body.add(header, BorderLayout.NORTH);

        JScrollPane scroll = new JScrollPane(pageDeck,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(UiTheme.BG);
        scroll.getVerticalScrollBar().setUnitIncrement(28);
        scroll.getVerticalScrollBar().setBlockIncrement(120);
        body.add(scroll, BorderLayout.CENTER);

        JPanel shell = new JPanel(new BorderLayout());
        shell.setBackground(UiTheme.BG);
        shell.add(sidebar, BorderLayout.WEST);
        shell.add(body, BorderLayout.CENTER);
        setContentPane(shell);

        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int normalW = Math.min(1280, screen.width - 80);
        int normalH = Math.min(780, screen.height - 80);
        normalBounds = new Rectangle(
                screen.x + (screen.width - normalW) / 2,
                screen.y + (screen.height - normalH) / 2,
                normalW,
                normalH);
        setBounds(screen);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) { session.close(); }
        });
    }

    /** Chuyển đổi qua lại giữa chế độ toàn màn hình làm việc và kích thước cửa sổ thông thường. */
    void toggleMaximize() {
        if (maximized) {
            setBounds(normalBounds);
            maximized = false;
        } else {
            // Lưu lại vị trí cửa sổ thường hiện tại để lần thu nhỏ kế tiếp giữ đúng vị trí người dùng kéo.
            normalBounds = getBounds();
            Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            setBounds(screen);
            maximized = true;
        }
        header.updateMaximizeButton(maximized);
        revalidate();
        pageDeck.revalidate();
        repaint();
    }

    void addPage(int index, MonitorFrame page) {
        pageDeck.add(page, Integer.toString(index));
        pageDeck.revalidate();
    }

    void showPage(int index, MonitorFrame page) {
        cards.show(pageDeck, Integer.toString(index));
        sidebar.select(index);
        header.setPage(page.pageTitle());
        pageDeck.revalidate();
        pageDeck.repaint();
        if (!isVisible()) setVisible(true);
    }

    void showStatus(MonitorFrame page, String status, long timestamp) {
        if (pageDeck.getComponentCount() == 0) return;
        header.showStatus(status, timestamp);
    }

    private final class PageDeck extends JPanel implements Scrollable {
        PageDeck() {
            super(cards);
            setOpaque(true);
            setBackground(UiTheme.BG);
            setPreferredSize(new Dimension(LOGICAL_WIDTH, LOGICAL_HEIGHT));
        }

        @Override public Dimension getPreferredScrollableViewportSize() {
            return new Dimension(LOGICAL_WIDTH, LOGICAL_HEIGHT);
        }

        @Override public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 28;
        }

        @Override public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return Math.max(28, visibleRect.height - 28);
        }

        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport viewport
                    && viewport.getHeight() > getPreferredSize().height;
        }
    }

    private static final class Sidebar extends JPanel {
        private final List<NavButton> buttons = new ArrayList<>();

        Sidebar(MonitorSession session) {
            super(new BorderLayout());
            setBackground(UiTheme.SIDEBAR);
            setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, UiTheme.EDGE));
            setPreferredSize(new Dimension(MonitorFrame.SIDEBAR_WIDTH, 0));
            JPanel top = new JPanel();
            top.setOpaque(false);
            top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
            top.add(Box.createVerticalStrut(18));

            JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
            brand.setOpaque(false);
            brand.setBorder(new EmptyBorder(0, 20, 0, 8));
            brand.setAlignmentX(Component.LEFT_ALIGNMENT);
            brand.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
            brand.add(new LogoMark());
            JLabel title = new JLabel("NetMonitor");
            title.setForeground(UiTheme.WHITE);
            title.setFont(new Font("Segoe UI", Font.BOLD, 18));
            brand.add(title);
            top.add(brand);
            top.add(Box.createVerticalStrut(26));

            JPanel navigation = new JPanel();
            navigation.setOpaque(false);
            navigation.setLayout(new BoxLayout(navigation, BoxLayout.Y_AXIS));
            navigation.setBorder(new EmptyBorder(0, 16, 0, 16));
            navigation.setAlignmentX(Component.LEFT_ALIGNMENT);

            String[] names = {"Dashboard", "Connections", "Statistics", "Socket Test"};
            SidebarIcon.Kind[] icons = {SidebarIcon.Kind.DASHBOARD, SidebarIcon.Kind.CONNECTIONS,
                SidebarIcon.Kind.STATISTICS, SidebarIcon.Kind.SOCKET};
            for (int i = 0; i < names.length; i++) {
                final int index = i;
                NavButton button = new NavButton(names[i], icons[i]);
                button.setAlignmentX(Component.LEFT_ALIGNMENT);
                button.addActionListener(event -> session.show(index));
                buttons.add(button);
                navigation.add(button);
                if (i < names.length - 1) navigation.add(Box.createVerticalStrut(6));
            }
            top.add(navigation);
            add(top, BorderLayout.NORTH);

            JLabel version = new JLabel("v1.0.0");
            version.setForeground(UiTheme.MUTED);
            version.setFont(new Font("Segoe UI", Font.PLAIN, 12));
            version.setBorder(new EmptyBorder(0, 20, 20, 0));
            version.setAlignmentX(Component.LEFT_ALIGNMENT);
            add(version, BorderLayout.SOUTH);
        }

        void select(int index) {
            for (int i = 0; i < buttons.size(); i++) buttons.get(i).setActive(i == index);
        }
    }

    private static final class NavButton extends JButton {
        private final SidebarIcon.Kind iconKind;
        private boolean active;

        NavButton(String text, SidebarIcon.Kind iconKind) {
            super(text);
            this.iconKind = iconKind;
            setFont(new Font("Segoe UI", Font.PLAIN, 15));
            setHorizontalAlignment(SwingConstants.LEFT);
            setIconTextGap(16);
            setBorder(new EmptyBorder(0, 16, 0, 12));
            setFocusPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
            setForeground(UiTheme.MUTED);
            setIcon(new SidebarIcon(iconKind, UiTheme.MUTED));
            setMaximumSize(new Dimension(MonitorFrame.SIDEBAR_WIDTH - 32, 46));
            setPreferredSize(new Dimension(MonitorFrame.SIDEBAR_WIDTH - 32, 46));
            setToolTipText(text);
        }

        void setActive(boolean value) {
            active = value;
            setForeground(active ? UiTheme.WHITE : UiTheme.MUTED);
            setFont(new Font("Segoe UI", active ? Font.BOLD : Font.PLAIN, 15));
            setIcon(new SidebarIcon(iconKind, active ? UiTheme.WHITE : UiTheme.MUTED));
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color background = active ? UiTheme.NAV_SELECTED
                    : getModel().isPressed() ? UiTheme.BUTTON_PRESSED
                    : getModel().isRollover() ? UiTheme.NAV_HOVER : UiTheme.SIDEBAR;
            g.setColor(background);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 9, 9);
            if (active) {
                g.setColor(UiTheme.BLUE_HOVER);
                g.fillRoundRect(0, 7, 4, getHeight() - 14, 4, 4);
            }
            g.dispose();
            super.paintComponent(graphics);
        }
    }

    private static final class LogoMark extends JPanel {
        LogoMark() {
            setPreferredSize(new Dimension(36, 36));
            setOpaque(false);
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(UiTheme.BLUE);
            g.fillRoundRect(0, 0, 36, 36, 9, 9);
            g.setColor(Color.WHITE);
            g.setStroke(new java.awt.BasicStroke(2.2f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
            g.drawPolyline(new int[]{6, 12, 16, 21, 29}, new int[]{19, 19, 11, 25, 17}, 5);
            g.dispose();
        }
    }

    /** Thanh tiêu đề phía trên hiển thị tên trang, trạng thái và các nút điều khiển cửa sổ. */
    private final class Header extends JPanel {
        private final JLabel title = new JLabel("Dashboard");
        private final JLabel status = new JLabel("●  Đang khởi tạo");
        private final JLabel clock = new JLabel("Cập nhật: --");
        private final JPanel badge = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 5));
        private final JButton maximize;
        private Point dragOffset;

        Header() {
            super(new BorderLayout());
            setPreferredSize(new Dimension(0, MonitorFrame.HEADER_HEIGHT));
            setBackground(UiTheme.SIDEBAR);
            setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, UiTheme.EDGE));

            JPanel titles = new JPanel();
            titles.setOpaque(false);
            titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
            titles.setBorder(new EmptyBorder(5, 24, 5, 0));
            title.setForeground(UiTheme.WHITE);
            title.setFont(new Font("Segoe UI", Font.BOLD, 22));
            JLabel subtitle = new JLabel("Network Monitor Tool");
            subtitle.setForeground(UiTheme.MUTED);
            subtitle.setFont(new Font("Segoe UI", Font.PLAIN, 13));
            titles.add(title);
            titles.add(subtitle);
            add(titles, BorderLayout.CENTER);

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 14));
            actions.setOpaque(false);
            badge.setOpaque(true);
            badge.setBackground(new Color(18, 54, 52));
            status.setForeground(UiTheme.GREEN);
            status.setFont(new Font("Segoe UI", Font.BOLD, 12));
            badge.add(status);
            actions.add(badge);

            clock.setForeground(UiTheme.MUTED);
            clock.setFont(new Font("Consolas", Font.PLAIN, 12));
            actions.add(clock);

            JButton minimize = controlButton(WindowControlIcon.Kind.MINIMIZE, "Thu nhỏ cửa sổ",
                    UiTheme.BUTTON_HOVER, UiTheme.BUTTON_PRESSED);
            minimize.addActionListener(event -> setState(javax.swing.JFrame.ICONIFIED));
            actions.add(minimize);

            maximize = controlButton(WindowControlIcon.Kind.RESTORE, "Thu nhỏ kích thước",
                    UiTheme.BUTTON_HOVER, UiTheme.BUTTON_PRESSED);
            maximize.addActionListener(event -> toggleMaximize());
            actions.add(maximize);

            JButton close = controlButton(WindowControlIcon.Kind.CLOSE, "Thoát ứng dụng",
                    new Color(70, 35, 48), UiTheme.RED);
            close.addActionListener(event -> session.close());
            actions.add(close);
            add(actions, BorderLayout.EAST);

            // Hỗ trợ kéo cửa sổ khi không phóng to và nhấp đúp thanh tiêu đề để phóng to/thu nhỏ.
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) {
                    if (!maximized && SwingUtilities.isLeftMouseButton(event)) {
                        dragOffset = event.getPoint();
                    }
                }

                @Override public void mouseReleased(MouseEvent event) {
                    dragOffset = null;
                }

                @Override public void mouseClicked(MouseEvent event) {
                    if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2) {
                        toggleMaximize();
                    }
                }
            });
            addMouseMotionListener(new MouseMotionAdapter() {
                @Override public void mouseDragged(MouseEvent event) {
                    if (!maximized && dragOffset != null && SwingUtilities.isLeftMouseButton(event)) {
                        Point screenPoint = event.getLocationOnScreen();
                        setLocation(screenPoint.x - dragOffset.x, screenPoint.y - dragOffset.y);
                    }
                }
            });
        }

        private JButton controlButton(WindowControlIcon.Kind kind, String tooltip, Color hoverBg, Color pressBg) {
            JButton button = new JButton(new WindowControlIcon(kind, UiTheme.WHITE));
            button.setToolTipText(tooltip);
            button.setBackground(UiTheme.SIDEBAR);
            button.setOpaque(true);
            button.setContentAreaFilled(true);
            button.setBorderPainted(false);
            button.setFocusPainted(false);
            button.setRolloverEnabled(true);
            button.setPreferredSize(new Dimension(36, 32));
            button.setHorizontalAlignment(SwingConstants.CENTER);
            button.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
            button.addChangeListener(event -> {
                if (button.getModel().isPressed() && button.getModel().isArmed()) button.setBackground(pressBg);
                else if (button.getModel().isRollover()) button.setBackground(hoverBg);
                else button.setBackground(UiTheme.SIDEBAR);
            });
            return button;
        }

        void updateMaximizeButton(boolean isMaximized) {
            maximize.setIcon(new WindowControlIcon(
                    isMaximized ? WindowControlIcon.Kind.RESTORE : WindowControlIcon.Kind.MAXIMIZE,
                    UiTheme.WHITE));
            maximize.setToolTipText(isMaximized ? "Thu nhỏ kích thước" : "Phóng to cửa sổ");
        }

        void setPage(String pageTitle) { title.setText(pageTitle); }

        void showStatus(String value, long timestamp) {
            status.setText("●  " + value);
            status.setToolTipText(value);
            String lower = value.toLowerCase(java.util.Locale.ROOT);
            boolean error = lower.contains("lỗi");
            boolean monitoring = lower.contains("đang giám sát");
            status.setForeground(error ? UiTheme.RED : monitoring ? UiTheme.GREEN : UiTheme.AMBER);
            badge.setBackground(error ? new Color(70, 35, 48)
                    : monitoring ? new Color(18, 54, 52) : new Color(66, 51, 28));
            clock.setText(timestamp == 0 ? "Cập nhật: --"
                    : "Cập nhật: " + MonitorFrame.formatTime(timestamp));
        }
    }

    /** Biểu tượng điều khiển cửa sổ (thu nhỏ, phóng to, khôi phục, đóng) vẽ bằng Java2D. */
    private static final class WindowControlIcon implements Icon {
        enum Kind { MINIMIZE, MAXIMIZE, RESTORE, CLOSE }

        private final Kind kind;
        private final Color color;

        WindowControlIcon(Kind kind, Color color) {
            this.kind = kind;
            this.color = color;
        }

        @Override public int getIconWidth() { return 12; }
        @Override public int getIconHeight() { return 12; }

        @Override
        public void paintIcon(Component component, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.translate(x, y);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color);
            g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (kind) {
                case MINIMIZE -> g.drawLine(1, 6, 10, 6);
                case MAXIMIZE -> g.drawRect(1, 1, 9, 9);
                case RESTORE -> {
                    g.drawRect(1, 3, 7, 7);
                    g.drawLine(3, 3, 3, 1);
                    g.drawLine(3, 1, 10, 1);
                    g.drawLine(10, 1, 10, 8);
                    g.drawLine(10, 8, 8, 8);
                }
                case CLOSE -> {
                    g.drawLine(2, 2, 9, 9);
                    g.drawLine(9, 2, 2, 9);
                }
            }
            g.dispose();
        }
    }
}
