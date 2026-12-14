package com.nhom5.netmonitor.ui;

import java.awt.AWTEvent;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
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

/**
 * Cửa sổ chính duy nhất ({@code JFrame}) của ứng dụng NetMonitor.
 * <p>
 * Thiết kế kiểu một cửa sổ duy nhất gồm thanh điều hướng {@link Sidebar}, thanh tiêu đề {@link Header}
 * và vùng nội dung dùng {@link CardLayout} để chuyển giữa 7 màn hình mà không bị nhấp nháy.
 * Cửa sổ tắt viền mặc định của hệ điều hành ({@code setUndecorated(true)}) để tự vẽ giao diện tối đồng bộ,
 * hỗ trợ kéo 4 cạnh/góc để thay đổi kích thước khi thu gọn và đi qua {@link MonitorSession#close()} khi thoát.
 */
final class MonitorWindow extends javax.swing.JFrame {
    /** Kích thước vùng nội dung chuẩn (1440 - 240 sidebar = 1200, 900 - 64 header = 836). */
    private static final int LOGICAL_WIDTH = 1200;
    private static final int LOGICAL_HEIGHT = 836;
    /** Độ dày vùng mép (pixel) nhận diện kéo giãn 4 cạnh & 4 góc của cửa sổ không viền. */
    private static final int RESIZE_MARGIN = 7;
    private static final int MIN_WIDTH = 960;
    private static final int MIN_HEIGHT = 600;

    private final MonitorSession session;
    /** Quản lý chuyển đổi giữa các màn hình con bên trong {@link #pageDeck}. */
    private final CardLayout cards = new CardLayout();
    private final PageDeck pageDeck = new PageDeck();
    private final Header header = new Header();
    private final Sidebar sidebar;
    private final JPanel shell;
    private final WindowResizer resizer = new WindowResizer();
    private boolean maximized = true;
    /** Lưu vị trí và kích thước cửa sổ ở chế độ thu gọn để khôi phục đúng tọa độ sau khi phóng to. */
    private Rectangle normalBounds;

    /** Khởi tạo khung cửa sổ chính, ghép Sidebar, Header, vùng cuộn nội dung và căn theo màn hình hiện tại. */
    MonitorWindow(MonitorSession session) {
        super("NetMonitor");
        this.session = session;
        sidebar = new Sidebar(session);
        setUndecorated(true);
        // Chặn hành vi tự đóng mặc định để giải phóng luồng nền, socket và file CSV qua session.close().
        setDefaultCloseOperation(javax.swing.JFrame.DO_NOTHING_ON_CLOSE);
        setResizable(true);

        // Khu vực bên phải gồm Header cố định phía trên và vùng nội dung có thanh cuộn dọc ở giữa.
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

        // Bố cục tổng thể: Sidebar cố định bên trái, phần body chiếm toàn bộ không gian còn lại.
        shell = new JPanel(new BorderLayout());
        shell.setBackground(UiTheme.BG);
        shell.add(sidebar, BorderLayout.WEST);
        shell.add(body, BorderLayout.CENTER);
        setContentPane(shell);

        // Lắng nghe sự kiện chuột toàn cục trong cửa sổ để hỗ trợ đổi con trỏ và kéo giãn ở 4 cạnh / 4 góc.
        Toolkit.getDefaultToolkit().addAWTEventListener(
                resizer, AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK);

        // Lấy vùng làm việc tối đa của màn hình (đã tự trừ thanh Taskbar của Windows).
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
            // Khôi phục lại vị trí và kích thước cửa sổ thường đã lưu trước khi phóng to; hiện viền 1px để dễ kéo cạnh.
            setBounds(normalBounds);
            shell.setBorder(BorderFactory.createLineBorder(UiTheme.EDGE, 1));
            maximized = false;
        } else {
            // Lưu lại vị trí cửa sổ thường hiện tại để lần thu nhỏ kế tiếp giữ đúng vị trí người dùng kéo.
            normalBounds = getBounds();
            // Lấy lại vùng làm việc tối đa (tự trừ thanh Taskbar Windows) phòng trường hợp người dùng đổi màn hình/độ phân giải.
            Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            setBounds(screen);
            shell.setBorder(null);
            maximized = true;
        }
        setCursor(Cursor.getDefaultCursor());
        header.updateMaximizeButton(maximized);
        // Ép Swing tính lại bố cục và kích hoạt MonitorFrame.doLayout() theo chiều rộng cửa sổ mới.
        revalidate();
        pageDeck.revalidate();
        repaint();
    }

    /** Gỡ bỏ bộ lắng nghe chuột toàn cục khi đóng cửa sổ để tránh rò rỉ bộ nhớ. */
    @Override
    public void dispose() {
        Toolkit.getDefaultToolkit().removeAWTEventListener(resizer);
        super.dispose();
    }

    /** Đăng ký một màn hình con vào {@link CardLayout} theo chỉ số trang (0..3). */
    void addPage(int index, MonitorFrame page) {
        pageDeck.add(page, Integer.toString(index));
        pageDeck.revalidate();
    }

    /** Hiển thị màn hình con theo chỉ số, đồng bộ trạng thái nút Sidebar và tiêu đề trên Header. */
    void showPage(int index, MonitorFrame page) {
        cards.show(pageDeck, Integer.toString(index));
        sidebar.select(index);
        header.setPage(page.pageTitle());
        pageDeck.revalidate();
        pageDeck.repaint();
        if (!isVisible()) setVisible(true);
    }

    /** Cập nhật bộ đếm cảnh báo chưa đọc trên thanh điều hướng Sidebar. */
    void updateAlertBadge(int unreadCount) {
        sidebar.setAlertBadge(unreadCount);
    }

    /** Cập nhật nhãn trạng thái và mốc thời gian mới nhất lên thanh Header. */
    void showStatus(MonitorFrame page, String status, long timestamp) {
        if (pageDeck.getComponentCount() == 0) return;
        header.showStatus(status, timestamp);
    }

    /**
     * Khung chứa các trang con dùng {@link CardLayout} và cài đặt {@link Scrollable}.
     * <p>
     * Việc ép {@code getScrollableTracksViewportWidth() == true} giúp chiều rộng trang luôn khớp
     * với khung nhìn để kích hoạt cơ chế co giãn ngang trong {@link MonitorFrame#doLayout()} thay vì tạo thanh cuộn ngang.
     */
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
        /** Chỉ kéo giãn chiều cao theo viewport khi cửa sổ cao hơn chiều cao thiết kế; ngược lại bật cuộn dọc. */
        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport viewport
                    && viewport.getHeight() > getPreferredSize().height;
        }
    }

    /** Thanh điều hướng bên trái chứa logo thương hiệu, 4 nút chuyển màn hình và nhãn phiên bản. */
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

            // Khối logo + tên ứng dụng ở góc trên bên trái.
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

            // Danh sách 7 nút chuyển màn hình tương ứng với chỉ số trang 0..6 trong MonitorSession.
            JPanel navigation = new JPanel();
            navigation.setOpaque(false);
            navigation.setLayout(new BoxLayout(navigation, BoxLayout.Y_AXIS));
            navigation.setBorder(new EmptyBorder(0, 16, 0, 16));
            navigation.setAlignmentX(Component.LEFT_ALIGNMENT);

            String[] names = {
                    "Dashboard", "Connections", "Statistics", "Socket Test",
                    "Alerts", "Central Hub", "Packet Inspector"
            };
            SidebarIcon.Kind[] icons = {
                    SidebarIcon.Kind.DASHBOARD, SidebarIcon.Kind.CONNECTIONS,
                    SidebarIcon.Kind.STATISTICS, SidebarIcon.Kind.SOCKET,
                    SidebarIcon.Kind.ALERTS, SidebarIcon.Kind.CENTRAL,
                    SidebarIcon.Kind.PACKETS
            };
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

            JLabel version = new JLabel("v2.0.0 · Nâng cao");
            version.setForeground(UiTheme.MUTED);
            version.setFont(new Font("Segoe UI", Font.PLAIN, 12));
            version.setBorder(new EmptyBorder(0, 20, 20, 0));
            version.setAlignmentX(Component.LEFT_ALIGNMENT);
            add(version, BorderLayout.SOUTH);
        }

        /** Đánh dấu sáng nút tương ứng với trang đang mở và tắt sáng các nút còn lại. */
        void select(int index) {
            for (int i = 0; i < buttons.size(); i++) buttons.get(i).setActive(i == index);
        }

        /** Hiển thị số lượng cảnh báo chưa đọc ngay trên nút Alerts của Sidebar. */
        void setAlertBadge(int unreadCount) {
            if (buttons.size() > 4) {
                buttons.get(4).setText(unreadCount > 0 ? "Alerts (" + unreadCount + ")" : "Alerts");
            }
        }
    }

    /** Nút điều hướng tùy biến trên Sidebar, tự vẽ nền bo góc và vạch nhấn xanh khi đang được chọn. */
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

        /** Đổi trạng thái chọn của nút (đậm chữ, sáng biểu tượng và vẽ lại nền). */
        void setActive(boolean value) {
            active = value;
            setForeground(active ? UiTheme.WHITE : UiTheme.MUTED);
            setFont(new Font("Segoe UI", active ? Font.BOLD : Font.PLAIN, 15));
            setIcon(new SidebarIcon(iconKind, active ? UiTheme.WHITE : UiTheme.MUTED));
            repaint();
        }

        /** Tự vẽ nền bo góc theo trạng thái active / pressed / hover và thanh nhấn dọc bên trái khi active. */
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

    /** Biểu tượng logo ứng dụng 36x36 vẽ bằng Java2D (nền xanh bo góc với đường sóng xung nhịp mạng). */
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

            // Hỗ trợ kéo toàn bộ cửa sổ JFrame khi đang ở chế độ thu gọn và nhấp đúp thanh tiêu đề để phóng to/thu nhỏ.
            // Cần tự xử lý vì cửa sổ bật setUndecorated(true) nên không có thanh tiêu đề mặc định của Windows.
            MouseAdapter dragHandler = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) {
                    if (resizer.isResizing() || resizer.isOnEdge(event)) return;
                    if (!maximized && SwingUtilities.isLeftMouseButton(event)) {
                        // Tính độ lệch giữa con trỏ chuột trên màn hình và góc trên-trái của JFrame (không phụ thuộc vị trí Header).
                        Point mouseOnScreen = event.getLocationOnScreen();
                        Point frameLocation = MonitorWindow.this.getLocationOnScreen();
                        dragOffset = new Point(mouseOnScreen.x - frameLocation.x, mouseOnScreen.y - frameLocation.y);
                    }
                }

                @Override public void mouseReleased(MouseEvent event) {
                    if (dragOffset != null && !maximized) {
                        // Lưu lại vị trí mới sau khi kéo để lần phóng to/thu gọn sau giữ đúng tọa độ.
                        normalBounds = MonitorWindow.this.getBounds();
                    }
                    dragOffset = null;
                }

                @Override public void mouseDragged(MouseEvent event) {
                    if (resizer.isResizing()) return;
                    if (!maximized && dragOffset != null && SwingUtilities.isLeftMouseButton(event)) {
                        Point mouseOnScreen = event.getLocationOnScreen();
                        // Bắt buộc gọi MonitorWindow.this.setLocation(...) để di chuyển cả cửa sổ JFrame thay vì riêng thanh Header.
                        MonitorWindow.this.setLocation(mouseOnScreen.x - dragOffset.x, mouseOnScreen.y - dragOffset.y);
                    }
                }

                @Override public void mouseClicked(MouseEvent event) {
                    if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2) {
                        toggleMaximize();
                    }
                }
            };
            // Gắn dragHandler cho cả nền Header lẫn cụm tiêu đề bên trong để kéo được ở mọi vùng trống trên thanh tiêu đề.
            addMouseListener(dragHandler);
            addMouseMotionListener(dragHandler);
            titles.addMouseListener(dragHandler);
            titles.addMouseMotionListener(dragHandler);
        }

        /** Tạo nút điều khiển cửa sổ (thu nhỏ, phóng to/thu gọn, đóng) có hiệu ứng đổi màu khi hover/press. */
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

        /** Đổi biểu tượng và tooltip của nút phóng to/thu gọn tương ứng với trạng thái cửa sổ hiện tại. */
        void updateMaximizeButton(boolean isMaximized) {
            maximize.setIcon(new WindowControlIcon(
                    isMaximized ? WindowControlIcon.Kind.RESTORE : WindowControlIcon.Kind.MAXIMIZE,
                    UiTheme.WHITE));
            maximize.setToolTipText(isMaximized ? "Thu nhỏ kích thước" : "Phóng to cửa sổ");
        }

        /** Cập nhật tiêu đề trang đang hiển thị ở góc trên bên trái của Header. */
        void setPage(String pageTitle) { title.setText(pageTitle); }

        /**
         * Cập nhật badge trạng thái và đồng hồ "Cập nhật: HH:mm:ss".
         * Tự chọn màu theo nội dung: đỏ nếu có "lỗi", xanh lá nếu "đang giám sát", vàng cam cho trạng thái chờ.
         */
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

    /**
     * Bộ xử lý kéo 4 cạnh và 4 góc để thay đổi kích thước cửa sổ khi đang ở chế độ thu gọn ({@code !maximized}).
     * Do {@code JFrame} tắt viền hệ điều hành nên dùng {@link AWTEventListener} theo dõi chuột sát mép
     * {@value #RESIZE_MARGIN}px bất kể chuột đang đi qua thành phần con nào.
     */
    private final class WindowResizer implements AWTEventListener {
        private static final int LEFT = 1;
        private static final int RIGHT = 2;
        private static final int TOP = 4;
        private static final int BOTTOM = 8;

        private int activeEdges;
        private int lastHoverEdges;
        private Point startScreen;
        private Rectangle startBounds;

        boolean isResizing() {
            return activeEdges != 0;
        }

        boolean isOnEdge(MouseEvent e) {
            return !maximized && detectEdges(toWindowPoint(e)) != 0;
        }

        @Override
        public void eventDispatched(AWTEvent raw) {
            if (!(raw instanceof MouseEvent e) || !(e.getSource() instanceof Component src)) return;
            if (src != MonitorWindow.this && SwingUtilities.getWindowAncestor(src) != MonitorWindow.this) return;

            if (maximized) {
                activeEdges = 0;
                if (lastHoverEdges != 0) {
                    lastHoverEdges = 0;
                    setCursor(Cursor.getDefaultCursor());
                }
                return;
            }

            switch (e.getID()) {
                case MouseEvent.MOUSE_MOVED -> {
                    if (activeEdges != 0) return;
                    int edges = detectEdges(toWindowPoint(e));
                    // Chỉ đổi con trỏ khi vào/ra vùng mép để không ghi đè con trỏ HAND_CURSOR trên các nút bên trong.
                    if (edges != lastHoverEdges) {
                        lastHoverEdges = edges;
                        setCursor(Cursor.getPredefinedCursor(cursorFor(edges)));
                    }
                }
                case MouseEvent.MOUSE_EXITED -> {
                    if (activeEdges == 0 && src == MonitorWindow.this && lastHoverEdges != 0) {
                        lastHoverEdges = 0;
                        setCursor(Cursor.getDefaultCursor());
                    }
                }
                case MouseEvent.MOUSE_PRESSED -> {
                    if (!SwingUtilities.isLeftMouseButton(e)) return;
                    int edges = detectEdges(toWindowPoint(e));
                    if (edges == 0) return;
                    activeEdges = edges;
                    startScreen = e.getLocationOnScreen();
                    startBounds = getBounds();
                    e.consume();
                }
                case MouseEvent.MOUSE_DRAGGED -> {
                    if (activeEdges == 0) return;
                    resizeTo(e.getLocationOnScreen());
                    e.consume();
                }
                case MouseEvent.MOUSE_RELEASED -> {
                    if (activeEdges == 0) return;
                    activeEdges = 0;
                    normalBounds = getBounds();
                    int edges = detectEdges(toWindowPoint(e));
                    lastHoverEdges = edges;
                    setCursor(Cursor.getPredefinedCursor(cursorFor(edges)));
                    e.consume();
                }
                default -> { }
            }
        }

        private void resizeTo(Point nowScreen) {
            int dx = nowScreen.x - startScreen.x;
            int dy = nowScreen.y - startScreen.y;
            int x = startBounds.x;
            int y = startBounds.y;
            int w = startBounds.width;
            int h = startBounds.height;

            // Khi kéo cạnh trái hoặc trên, giới hạn kích thước tối thiểu đồng thời neo giữ cạnh đối diện cố định.
            if ((activeEdges & LEFT) != 0) {
                int clampedDx = Math.min(dx, w - MIN_WIDTH);
                x += clampedDx;
                w -= clampedDx;
            } else if ((activeEdges & RIGHT) != 0) {
                w = Math.max(MIN_WIDTH, w + dx);
            }

            if ((activeEdges & TOP) != 0) {
                int clampedDy = Math.min(dy, h - MIN_HEIGHT);
                y += clampedDy;
                h -= clampedDy;
            } else if ((activeEdges & BOTTOM) != 0) {
                h = Math.max(MIN_HEIGHT, h + dy);
            }

            setBounds(x, y, w, h);
            normalBounds = getBounds();
            revalidate();
            pageDeck.revalidate();
            repaint();
        }

        private Point toWindowPoint(MouseEvent e) {
            Component src = (Component) e.getSource();
            return src == MonitorWindow.this
                    ? e.getPoint()
                    : SwingUtilities.convertPoint(src, e.getPoint(), MonitorWindow.this);
        }

        private int detectEdges(Point p) {
            int edges = 0;
            if (p.x >= 0 && p.x < RESIZE_MARGIN) edges |= LEFT;
            else if (p.x <= getWidth() && p.x >= getWidth() - RESIZE_MARGIN) edges |= RIGHT;
            if (p.y >= 0 && p.y < RESIZE_MARGIN) edges |= TOP;
            else if (p.y <= getHeight() && p.y >= getHeight() - RESIZE_MARGIN) edges |= BOTTOM;
            return edges;
        }

        private static int cursorFor(int edges) {
            return switch (edges) {
                case LEFT -> Cursor.W_RESIZE_CURSOR;
                case RIGHT -> Cursor.E_RESIZE_CURSOR;
                case TOP -> Cursor.N_RESIZE_CURSOR;
                case BOTTOM -> Cursor.S_RESIZE_CURSOR;
                case TOP | LEFT -> Cursor.NW_RESIZE_CURSOR;
                case TOP | RIGHT -> Cursor.NE_RESIZE_CURSOR;
                case BOTTOM | LEFT -> Cursor.SW_RESIZE_CURSOR;
                case BOTTOM | RIGHT -> Cursor.SE_RESIZE_CURSOR;
                default -> Cursor.DEFAULT_CURSOR;
            };
        }
    }

    /** Biểu tượng điều khiển cửa sổ 12x12 (thu nhỏ, phóng to, khôi phục, đóng) vẽ trực tiếp bằng Java2D. */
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

    /**
     * Biểu tượng vector 24x24 vẽ trực tiếp bằng Java2D cho các nút điều hướng ở thanh bên.
     * <p>
     * Dùng vẽ vector thay vì ảnh PNG giúp biểu tượng luôn sắc nét trên mọi độ phân giải
     * và dễ dàng đổi màu linh hoạt theo trạng thái đang chọn / chưa chọn của nút.
     */
    private static final class SidebarIcon implements Icon {
        /** 7 loại biểu tượng tương ứng với 7 màn hình chức năng của ứng dụng. */
        enum Kind { DASHBOARD, CONNECTIONS, STATISTICS, SOCKET, ALERTS, CENTRAL, PACKETS }

        private final Kind kind;
        private final Color color;

        /** Khởi tạo biểu tượng theo loại màn hình và màu nét vẽ mong muốn. */
        SidebarIcon(Kind kind, Color color) {
            this.kind = kind;
            this.color = color;
        }

        @Override public int getIconWidth() { return 24; }
        @Override public int getIconHeight() { return 24; }

        /** Vẽ biểu tượng tại tọa độ (x, y) mà Swing truyền vào khi hiển thị nút. */
        @Override
        public void paintIcon(Component component, Graphics graphics, int x, int y) {
            // Tạo bản sao Graphics2D để mọi thay đổi về tọa độ, nét vẽ, màu sắc không ảnh hưởng thành phần khác.
            Graphics2D g = (Graphics2D) graphics.create();
            g.translate(x, y);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color);
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (kind) {
                case DASHBOARD -> drawDashboard(g);
                case CONNECTIONS -> drawConnections(g);
                case STATISTICS -> drawStatistics(g);
                case SOCKET -> drawSocket(g);
                case ALERTS -> drawAlerts(g);
                case CENTRAL -> drawCentral(g);
                case PACKETS -> drawPackets(g);
            }
            // Giải phóng bản sao ngữ cảnh đồ họa ngay sau khi vẽ xong.
            g.dispose();
        }

        /** Vẽ biểu tượng Dashboard gồm 4 ô vuông bo góc xếp thành lưới 2x2. */
        private static void drawDashboard(Graphics2D g) {
            g.drawRoundRect(3, 3, 7, 7, 2, 2);
            g.drawRoundRect(14, 3, 7, 7, 2, 2);
            g.drawRoundRect(3, 14, 7, 7, 2, 2);
            g.drawRoundRect(14, 14, 7, 7, 2, 2);
        }

        /** Vẽ biểu tượng Connections dạng 3 nút mạng nối với nhau thành hình tam giác. */
        private static void drawConnections(Graphics2D g) {
            g.drawLine(6, 17, 12, 7); g.drawLine(12, 7, 19, 17); g.drawLine(6, 17, 19, 17);
            g.drawOval(3, 14, 6, 6); g.drawOval(9, 3, 6, 6); g.drawOval(16, 14, 6, 6);
        }

        /** Vẽ biểu tượng Statistics dạng biểu đồ 3 cột tăng dần trên trục đáy. */
        private static void drawStatistics(Graphics2D g) {
            g.drawLine(3, 21, 21, 21);
            g.drawRoundRect(5, 13, 3, 8, 1, 1);
            g.drawRoundRect(11, 8, 3, 13, 1, 1);
            g.drawRoundRect(17, 4, 3, 17, 1, 1);
        }

        /** Vẽ biểu tượng Socket Test gồm 2 mũi tên ngược chiều tượng trưng cho truyền và nhận dữ liệu. */
        private static void drawSocket(Graphics2D g) {
            g.drawLine(4, 8, 19, 8); g.drawLine(15, 4, 19, 8); g.drawLine(15, 12, 19, 8);
            g.drawLine(20, 16, 5, 16); g.drawLine(9, 12, 5, 16); g.drawLine(9, 20, 5, 16);
        }

        /** Vẽ biểu tượng Alerts dạng tam giác cảnh báo có dấu chấm than ở giữa. */
        private static void drawAlerts(Graphics2D g) {
            g.drawPolygon(new int[]{12, 3, 21}, new int[]{4, 20, 20}, 3);
            g.drawLine(12, 10, 12, 14);
            g.drawLine(12, 17, 12, 17);
        }

        /** Vẽ biểu tượng Central Hub dạng các tầng máy chủ nối tập trung. */
        private static void drawCentral(Graphics2D g) {
            g.drawRoundRect(4, 3, 16, 6, 2, 2);
            g.drawRoundRect(4, 11, 16, 6, 2, 2);
            g.drawLine(12, 17, 12, 21);
            g.drawLine(6, 21, 18, 21);
        }

        /** Vẽ biểu tượng Packet Inspector dạng kính lúp phân tích gói tin. */
        private static void drawPackets(Graphics2D g) {
            g.drawOval(4, 4, 12, 12);
            g.drawLine(14, 14, 20, 20);
        }
    }
}
