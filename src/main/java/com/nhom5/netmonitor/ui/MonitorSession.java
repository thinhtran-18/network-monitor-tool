package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.alert.AlertConfig;
import com.nhom5.netmonitor.alert.AlertEvent;
import com.nhom5.netmonitor.alert.AlertManager;
import com.nhom5.netmonitor.alert.AlertNotifier;
import com.nhom5.netmonitor.alert.AnomalyDetector;
import com.nhom5.netmonitor.central.AgentStatus;
import com.nhom5.netmonitor.central.CentralDatabase;
import com.nhom5.netmonitor.central.ReportExporter;
import com.nhom5.netmonitor.central.WebDashboardServer;
import com.nhom5.netmonitor.core.BandwidthListener;
import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.core.ConnectionFilter;
import com.nhom5.netmonitor.core.ConnectionInfo;
import com.nhom5.netmonitor.monitor.bandwidth.BandwidthHistory;
import com.nhom5.netmonitor.monitor.bandwidth.BandwidthMonitor;
import com.nhom5.netmonitor.monitor.bandwidth.BandwidthMonitor.InterfaceInfo;
import com.nhom5.netmonitor.monitor.bandwidth.MultiCardTracker;
import com.nhom5.netmonitor.monitor.connection.ConnectionMonitor;
import com.nhom5.netmonitor.network.SocketService;
import com.nhom5.netmonitor.network.SocketCsvLog;
import com.nhom5.netmonitor.packet.PacketCaptureService;
import com.nhom5.netmonitor.packet.PacketStatsTracker;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Bộ điều phối trung tâm (Session Controller) dùng chung cho cả 4 màn hình giao diện:
 * Dashboard, Connections, Statistics và Socket Test.
 * <p>
 * Nhiệm vụ chính:
 * <ul>
 *   <li>Khởi tạo và quản lý vòng đời các dịch vụ nền: {@link BandwidthMonitor}, {@link ConnectionMonitor}, {@link SocketService}.</li>
 *   <li>Tách biệt danh sách card đang theo dõi nền ({@link #trackedCards}) với card đang xem chi tiết ({@link #viewedCard}).</li>
 *   <li>Đảm bảo an toàn đa luồng: mọi thao tác I/O chạy trên luồng nền, mọi cập nhật giao diện Swing đi qua {@link #onEdt(Runnable)}.</li>
 * </ul>
 */
final class MonitorSession {
    /** Các trạng thái hoạt động có thể có của card mạng đang được theo dõi băng thông. */
    enum BandwidthCardState {
        /** Người dùng chưa chọn card nào hoặc máy không có card khả dụng. */
        NO_CARD_SELECTED,
        /** Đã chọn card và đang chờ mẫu đo băng thông đầu tiên trả về. */
        WAITING_SAMPLE,
        /** Đang nhận mẫu băng thông bình thường. */
        MONITORING,
        /** Card mạng bị rút/ngắt kết nối hoặc không còn tồn tại trong hệ thống. */
        CARD_LOST,
        /** Xảy ra lỗi hệ thống khi đọc bộ đếm băng thông từ card. */
        READ_ERROR
    }

    /** Cửa sổ lịch sử băng thông giữ lại để vẽ biểu đồ và thống kê (15 phút = 900 giây). */
    static final long HISTORY_MILLIS = 15 * 60 * 1000L;
    /** Lưu tối đa 7 màn hình con theo chỉ số 0..6 (khởi tạo lười khi người dùng mở lần đầu). */
    private final MonitorFrame[] pages = new MonitorFrame[7];
    /**
     * Luồng nền đơn (daemon) thực thi các tác vụ có thể chặn (khởi tạo OSHI, quét kết nối, thao tác socket)
     * để giao diện Swing không bị đơ.
     */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "monitor-session");
        thread.setDaemon(true);
        return thread;
    });
    private final MonitorWindow window;
    /**
     * Luồng nền riêng (non-daemon) chuyên ghi/đóng tệp CSV tuần tự.
     * Cố ý đặt non-daemon để JVM không tắt đột ngột trước khi dữ liệu CSV kịp ghi xong xuống đĩa;
     * do đó {@link #close()} bắt buộc phải gọi {@code csvWorker.shutdown()} để giải phóng luồng này.
     */
    private final ExecutorService csvWorker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "socket-csv");
        return thread;
    });
    /** Khóa đồng bộ điều phối việc gửi tác vụ vào {@link #csvWorker} cùng cờ {@link #csvRequested} và {@link #csvGeneration}. */
    private final Object csvDispatchLock = new Object();
    private volatile boolean csvRequested;
    /** Số thế hệ phiên ghi CSV; tăng mỗi khi bắt đầu/dừng ghi để bỏ qua các lỗi trễ của phiên cũ. */
    private long csvGeneration;
    private SocketCsvLog csvLog; // Chỉ được truy cập trên luồng csvWorker.
    private Path csvPath;
    /** Bộ đệm vòng lưu tối đa 500 sự kiện socket gần nhất để hiển thị và xuất CSV (chỉ truy cập trên EDT). */
    private final ArrayDeque<SocketService.Event> socketEvents = new ArrayDeque<>(); // EDT only.
    final SocketService socket = new SocketService(
            status -> onEdt(() -> {
                if (socketPage() != null) socketPage().showSocketStatus(status);
            }),
            this::acceptSocketEvent);
    private ConnectionMonitor connections;
    private BandwidthMonitor bandwidth;
    private MonitorFrame current;
    /** Cờ báo hiệu phiên đã đóng, dùng để chặn mọi callback đến muộn sau khi người dùng thoát ứng dụng. */
    private volatile boolean closed;
    private List<ConnectionInfo> rows = List.of();
    private boolean connectionError;
    private String connectionErrorMessage;
    private long connectionsAt;
    /** Bộ lưu lịch sử băng thông riêng biệt cho nhiều card (tối đa 900 mẫu/card ≈ 15 phút). */
    private final MultiCardTracker bandwidthTracker = new MultiCardTracker(900);
    /**
     * Tập ID các card đang được theo dõi nền (giữ thứ tự thêm bằng {@code LinkedHashSet}).
     * Tách riêng khỏi {@link #viewedCard} để người dùng chuyển qua lại giữa các card mà không mất lịch sử tích lũy.
     */
    private final Set<String> trackedCards = new LinkedHashSet<>();
    /** ID của card đang được hiển thị chi tiết trên Dashboard và Statistics. */
    private String viewedCard;
    private final Map<String, BandwidthCardState> cardStates = new HashMap<>();
    private final Map<String, String> cardErrors = new HashMap<>();
    private String globalBandwidthError;

    private List<InterfaceInfo> availableCards = List.of();

    // --- Các thành phần cho 3 hướng cải tiến ---
    private final AlertManager alertManager;
    private final PacketCaptureService packetCapture = new PacketCaptureService();
    private volatile CentralDatabase centralDb;
    private volatile WebDashboardServer webServer;
    private String centralDbStatus = "Đang khởi tạo";
    private String centralDbPathText = "data/netmonitor.db";
    private final String localHostDisplay = resolveLocalHostDisplay();
    private long lastCentralRefreshAt;
    private long lastPacketRefreshAt;

    private MonitorSession() {
        this(true);
    }

    private MonitorSession(boolean createWindow) {
        this.alertManager = new AlertManager(new AnomalyDetector(), new AlertNotifier(createWindow));
        this.window = createWindow ? new MonitorWindow(this) : null;
        this.alertManager.addListener(this::onAlertTriggered);
        this.packetCapture.addPacketListener(pkt -> {
            long now = System.currentTimeMillis();
            if (now - lastPacketRefreshAt >= 250) {
                lastPacketRefreshAt = now;
                onEdt(this::refreshPacketView);
            }
        });
        this.packetCapture.addStatusListener(text -> onEdt(() -> {
            if (packetPage() != null) {
                packetPage().showCaptureState(packetCapture.isCapturing(), text, packetCapture.geoIp().statusText());
            }
        }));
    }

    /** Tạo phiên không mở cửa sổ để phục vụ unit test logic chuyển card và lưu lịch sử. */
    static MonitorSession createForTest() {
        return new MonitorSession(false);
    }

    /** Điểm khởi chạy giao diện: tạo phiên trên Swing EDT, mở trang mặc định rồi khởi động các monitor ở luồng nền. */
    static void launch(int page) {
        SwingUtilities.invokeLater(() -> {
            MonitorSession session = new MonitorSession();
            session.show(page);
            session.worker.execute(session::start);
        });
    }

    /**
     * Chuyển sang màn hình có chỉ số {@code page} (0: Dashboard, 1: Connections, 2: Statistics, 3: Socket Test).
     * Các trang được khởi tạo lười (lazy initialization) ở lần mở đầu tiên để rút ngắn thời gian khởi động.
     */
    void show(int page) {
        if (closed || page < 0 || page >= pages.length) return;
        MonitorFrame next = pages[page];
        if (next == null) {
            next = switch (page) {
                case 0 -> new DashboardFrame(this);
                case 1 -> new ConnectionsFrame(this);
                case 2 -> new StatisticsFrame(this);
                case 3 -> new SocketTestFrame(this);
                case 4 -> new AlertsFrame(this);
                case 5 -> new CentralHubFrame(this);
                case 6 -> new PacketInspectorFrame(this);
                default -> throw new IllegalArgumentException("Unknown page");
            };
            next.prepareResponsiveLayout();
            pages[page] = next;
            if (window != null) window.addPage(page, next);
        }
        current = next;
        if (window != null) window.showPage(page, next);
        refresh();
    }

    /** Cập nhật thanh trạng thái trên Header nếu {@code page} đúng là màn hình đang mở. */
    void showStatus(MonitorFrame page, String status, long timestamp) {
        if (!closed && current == page && window != null) window.showStatus(page, status, timestamp);
    }

    /**
     * Khởi động {@link ConnectionMonitor} và {@link BandwidthMonitor} trên luồng nền {@link #worker}.
     * Mọi kết quả/lỗi trả về từ các bộ giám sát đều được đẩy về EDT qua {@link #onEdt(Runnable)} trước khi đụng vào UI.
     */
    private void start() {
        initCentralDatabase();
        try {
            connections = new ConnectionMonitor();
            connections.start(
                    2000,
                    new ConnectionFilter("", null),
                    data -> {
                        alertManager.processConnections(data);
                        onEdt(() -> {
                            rows = data;
                            connectionsAt = System.currentTimeMillis();
                            connectionError = false;
                            connectionErrorMessage = null;
                            if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
                        });
                    },
                    err -> onEdt(() -> {
                        connectionError = true;
                        connectionErrorMessage = err == null ? "Lỗi đọc kết nối" : err.getMessage();
                        if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
                    }));
        } catch (RuntimeException e) {
            onEdt(() -> {
                connectionError = true;
                connectionErrorMessage = e.getMessage();
                if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
            });
        }
        try {
            bandwidth = new BandwidthMonitor();
            bandwidth.addListener(new BandwidthListener() {
                @Override
                public void onBandwidthSample(BandwidthSample sample) {
                    onEdt(() -> accept(sample));
                }

                @Override
                public void onBandwidthError(String interfaceId, Throwable error) {
                    onEdt(() -> handleBandwidthError(interfaceId, error));
                }
            });
            // Đưa các card mạng vật lý đang hoạt động lên đầu danh sách nhưng vẫn giữ nguyên thứ tự tương đối còn lại.
            List<InterfaceInfo> sortedCards = new ArrayList<>(bandwidth.listInterfaces());
            sortedCards.sort((a, b) -> Boolean.compare(
                    b.speedBitsPerSec() > 0 && isActiveAdapter(b),
                    a.speedBitsPerSec() > 0 && isActiveAdapter(a)));
            List<InterfaceInfo> cards = List.copyOf(sortedCards);
            // Tự động chọn card vật lý đang hoạt động đầu tiên làm card mặc định (nếu không có thì lấy card đầu danh sách).
            InterfaceInfo preferred = cards.stream()
                    .filter(card -> card.speedBitsPerSec() > 0)
                    .filter(MonitorSession::isActiveAdapter)
                    .findFirst().orElse(cards.isEmpty() ? null : cards.get(0));
            onEdt(() -> {
                availableCards = cards;
                if (preferred != null && viewedCard == null && trackedCards.isEmpty()) {
                    trackedCards.add(preferred.id());
                    viewedCard = preferred.id();
                    cardStates.put(preferred.id(), BandwidthCardState.WAITING_SAMPLE);
                    updateSelectedInterfaces();
                }
                if (pages[0] instanceof DashboardFrame dashboard) {
                    loadCards(dashboard);
                }
                refresh();
            });
            bandwidth.start();
        } catch (RuntimeException e) {
            onEdt(() -> {
                globalBandwidthError = e.getMessage() != null ? e.getMessage() : "Lỗi đọc card mạng";
                if (pages[0] instanceof DashboardFrame dashboard) {
                    loadCards(dashboard);
                }
                refresh();
            });
        }
    }

    /** Loại trừ các bộ lọc ảo (QoS, Scheduler, Filter, Virtual, Miniport) khi ưu tiên card vật lý. */
    private static boolean isActiveAdapter(InterfaceInfo card) {
        String name = card.displayName().toLowerCase(Locale.ROOT);
        if (name.contains("filter") || name.contains("virtual") || name.contains("miniport")
                || name.contains("qos") || name.contains("scheduler")) {
            return false;
        }
        try {
            NetworkInterface network = NetworkInterface.getByName(card.id());
            return network != null && network.isUp() && !network.isLoopback();
        } catch (SocketException unavailable) {
            return false;
        }
    }

    /** Nạp danh sách card test trực tiếp không cần OSHI. */
    void setAvailableCardsForTest(List<InterfaceInfo> cards) {
        availableCards = cards == null ? List.of() : List.copyOf(cards);
    }

    /** Đưa mẫu băng thông vào tracker đồng bộ để phục vụ unit test không cần EDT/OSHI. */
    void acceptSampleForTest(BandwidthSample sample) {
        accept(sample);
    }

    /** Truy cập lịch sử tích lũy của một card trong MultiCardTracker. */
    BandwidthHistory historyFor(String cardId) {
        return bandwidthTracker.getHistory(cardId);
    }

    /** Nạp lại danh sách card khả dụng, tập card đang theo dõi và card đang xem cho màn Dashboard. */
    void loadCards(DashboardFrame dashboard) {
        dashboard.setCards(availableCards, trackedCardIds(), viewedCard());
    }

    /** Trả về danh sách bất biến tất cả card mạng phát hiện được trên máy. */
    List<InterfaceInfo> availableCards() {
        return availableCards;
    }

    /** Trả về bản sao bất biến tập ID các card đang được theo dõi nền. */
    Set<String> trackedCardIds() {
        return Set.copyOf(trackedCards);
    }

    /** Tìm đối tượng {@link InterfaceInfo} tương ứng với card đang xem chi tiết ({@code null} nếu chưa chọn). */
    InterfaceInfo viewedCard() {
        if (viewedCard == null) return null;
        return availableCards.stream()
                .filter(card -> Objects.equals(viewedCard, card.id()))
                .findFirst()
                .orElse(null);
    }

    /** Xác định trạng thái hiển thị của card đang xem (ưu tiên báo lỗi cục bộ của card hoặc lỗi toàn cục nếu có). */
    BandwidthCardState viewedCardState() {
        if (globalBandwidthError != null) {
            if (viewedCard != null) {
                BandwidthCardState state = cardStates.get(viewedCard);
                if (state == BandwidthCardState.CARD_LOST || state == BandwidthCardState.READ_ERROR) {
                    return state;
                }
            }
            return BandwidthCardState.READ_ERROR;
        }
        if (viewedCard == null) {
            return BandwidthCardState.NO_CARD_SELECTED;
        }
        return cardStates.getOrDefault(viewedCard, BandwidthCardState.WAITING_SAMPLE);
    }

    /** Trả về thông điệp lỗi chi tiết của card đang xem (nếu không có thì lấy lỗi băng thông toàn cục). */
    String viewedCardError() {
        if (viewedCard != null) {
            String cardError = cardErrors.get(viewedCard);
            if (cardError != null) {
                return cardError;
            }
        }
        return globalBandwidthError;
    }

    boolean isConnectionError() {
        return connectionError;
    }

    String connectionErrorMessage() {
        return connectionErrorMessage;
    }

    /** Bật hoặc tắt theo dõi một card; chỉ xóa lịch sử tích lũy khi người dùng chủ động bỏ theo dõi. */
    void setCardTracked(InterfaceInfo card, boolean tracked) {
        if (card == null) return;
        String cardId = card.id();
        if (tracked) {
            trackedCards.add(cardId);
            BandwidthHistory cardHistory = bandwidthTracker.getHistory(cardId);
            if (cardHistory == null || cardHistory.latest() == null) {
                cardStates.put(cardId, BandwidthCardState.WAITING_SAMPLE);
            } else {
                cardStates.putIfAbsent(cardId, BandwidthCardState.MONITORING);
            }
            if (viewedCard == null) {
                viewedCard = cardId;
            }
        } else {
            trackedCards.remove(cardId);
            bandwidthTracker.clear(cardId);
            cardStates.remove(cardId);
            cardErrors.remove(cardId);
            // Nếu vừa bỏ theo dõi đúng card đang xem, tự động chuyển sang card đầu tiên còn lại trong tập theo dõi.
            if (Objects.equals(viewedCard, cardId)) {
                viewedCard = trackedCards.isEmpty() ? null : trackedCards.iterator().next();
            }
        }
        updateSelectedInterfaces();
        if (pages[0] instanceof DashboardFrame dashboard) {
            loadCards(dashboard);
        }
        refresh();
    }

    /** Bí danh của {@link #viewCard(InterfaceInfo)} để tương thích với các lệnh chọn card từ UI. */
    void select(InterfaceInfo card) {
        viewCard(card);
    }

    /**
     * Chuyển card đang xem chi tiết mà vẫn giữ nguyên lịch sử và trạng thái theo dõi của các card khác.
     * Nếu card mới chọn chưa nằm trong {@link #trackedCards}, tự động bật theo dõi cho card đó.
     */
    void viewCard(InterfaceInfo card) {
        if (card == null) {
            viewedCard = null;
            if (pages[0] instanceof DashboardFrame dashboard) {
                loadCards(dashboard);
            }
            refresh();
            return;
        }
        String cardId = card.id();
        if (!trackedCards.contains(cardId)) {
            trackedCards.add(cardId);
            BandwidthHistory existing = bandwidthTracker.getHistory(cardId);
            cardStates.put(cardId, (existing == null || existing.latest() == null)
                    ? BandwidthCardState.WAITING_SAMPLE : BandwidthCardState.MONITORING);
            updateSelectedInterfaces();
        }
        viewedCard = cardId;
        if (pages[0] instanceof DashboardFrame dashboard) {
            loadCards(dashboard);
        }
        refresh();
    }

    /** Đẩy bản sao danh sách card đang theo dõi xuống {@link BandwidthMonitor} trên luồng nền. */
    private void updateSelectedInterfaces() {
        if (closed || bandwidth == null) return;
        Set<String> snapshot = Set.copyOf(trackedCards);
        worker.execute(() -> {
            if (!closed && bandwidth != null) {
                bandwidth.selectInterfaces(snapshot);
            }
        });
    }

    /**
     * Tiếp nhận mẫu đo băng thông mới trên EDT: ghi vào {@link MultiCardTracker},
     * cập nhật trạng thái card thành {@code MONITORING}, và nếu đúng là card đang xem thì gửi qua socket và vẽ lại UI.
     */
    private void accept(BandwidthSample sample) {
        String id = sample.interfaceId();
        if (!trackedCards.contains(id)) return;
        bandwidthTracker.accept(sample);
        cardStates.put(id, BandwidthCardState.MONITORING);
        cardErrors.remove(id);
        globalBandwidthError = null;
        if (Objects.equals(id, viewedCard)) {
            socket.send(sample);
            alertManager.processBandwidth(sample);
            recordCentralMetricAsync("local", localHostDisplay, "127.0.0.1", sample.interfaceId(),
                    sample.timestampMillis(), sample.recvBytesPerSec(), sample.sentBytesPerSec(),
                    sample.usagePercent().orElse(-1.0));
            if (current instanceof DashboardFrame || current instanceof StatisticsFrame) refresh();
            if (current instanceof CentralHubFrame) {
                long now = System.currentTimeMillis();
                if (now - lastCentralRefreshAt >= 2000) {
                    lastCentralRefreshAt = now;
                    refreshCentralHub();
                }
            }
        }
    }

    /** Xử lý lỗi đọc băng thông (lỗi toàn cục nếu {@code interfaceId == null}, hoặc phân loại mất card / lỗi đọc cho từng card). */
    private void handleBandwidthError(String interfaceId, Throwable error) {
        String message = (error == null || error.getMessage() == null || error.getMessage().isBlank())
                ? "Lỗi đọc card mạng"
                : error.getMessage();
        if (interfaceId == null) {
            globalBandwidthError = message;
            refresh();
            return;
        }
        if (!trackedCards.contains(interfaceId)) return;
        String lower = message.toLowerCase(Locale.ROOT);
        BandwidthCardState errorState = (lower.contains("ngắt") || lower.contains("không tồn tại"))
                ? BandwidthCardState.CARD_LOST
                : BandwidthCardState.READ_ERROR;
        cardStates.put(interfaceId, errorState);
        cardErrors.put(interfaceId, message);
        if (Objects.equals(interfaceId, viewedCard)) {
            refresh();
        }
    }

    /** Quy đổi trạng thái card mạng sang chuỗi tiếng Việt hiển thị trên badge trạng thái của Header. */
    static String headerStatusText(BandwidthCardState state, boolean noCardsAvailable) {
        return switch (state) {
            case NO_CARD_SELECTED -> noCardsAvailable ? "Không có card mạng" : "Chưa chọn card";
            case WAITING_SAMPLE -> "Đang lấy mẫu";
            case MONITORING -> "Đang giám sát";
            case CARD_LOST -> "Lỗi mất card mạng";
            case READ_ERROR -> "Lỗi đọc card mạng";
        };
    }

    private SocketTestFrame socketPage() { return (SocketTestFrame) pages[3]; }
    private AlertsFrame alertsPage() { return (AlertsFrame) pages[4]; }
    private CentralHubFrame centralPage() { return (CentralHubFrame) pages[5]; }
    private PacketInspectorFrame packetPage() { return (PacketInspectorFrame) pages[6]; }

    /**
     * Đồng bộ dữ liệu mới nhất từ phiên sang đúng màn hình đang hiển thị ({@link #current}).
     * Chỉ cập nhật màn hình đang mở để tiết kiệm tài nguyên vẽ đồ họa.
     */
    private void refresh() {
        BandwidthHistory cardHistory = viewedCard == null ? null : bandwidthTracker.getHistory(viewedCard);
        BandwidthSample latest = cardHistory == null ? null : cardHistory.latest();
        BandwidthHistory.Stats stats = cardHistory == null ? null : cardHistory.sessionStats();
        List<BandwidthSample> window = cardHistory == null ? List.of() : cardHistory.snapshot(HISTORY_MILLIS);
        long received = stats == null ? 0 : stats.totalBytesRecv();
        long sent = stats == null ? 0 : stats.totalBytesSent();
        double avgDown = stats == null ? 0 : stats.avgRecvBytesPerSec();
        double avgUp = stats == null ? 0 : stats.avgSentBytesPerSec();
        double downMax = stats == null ? 0 : stats.maxRecvBytesPerSec();
        double upMax = stats == null ? 0 : stats.maxSentBytesPerSec();

        BandwidthCardState state = viewedCardState();
        String errorMessage = viewedCardError();
        boolean noCardsAvailable = availableCards.isEmpty() && bandwidth != null;
        long sampleTimestamp = latest == null ? 0 : latest.timestampMillis();

        if (current instanceof DashboardFrame dashboard) {
            dashboard.showSample(latest, received, sent, downMax, upMax, state, errorMessage);
            dashboard.showHistory(window);
            dashboard.showStatus(headerStatusText(state, noCardsAvailable), sampleTimestamp);
        } else if (current instanceof ConnectionsFrame table) {
            table.setConnections(rows, connectionError, connectionErrorMessage);
            table.showStatus(connectionError ? "Lỗi đọc kết nối" : connectionsAt == 0 ? "Đang quét" : "Đang giám sát", connectionsAt);
        } else if (current instanceof StatisticsFrame statistics) {
            statistics.showData(viewedCard(), state, errorMessage, window, rows, received, sent, avgDown, avgUp, downMax, upMax);
            statistics.showStatus(headerStatusText(state, noCardsAvailable), sampleTimestamp);
        } else if (current instanceof SocketTestFrame socketPage) {
            socketPage.refreshHeaderStatus();
        } else if (current instanceof AlertsFrame alertsPage) {
            alertsPage.showAlerts(alertManager.listAlerts(), alertManager.unreadCount());
        } else if (current instanceof CentralHubFrame) {
            refreshCentralHub();
        } else if (current instanceof PacketInspectorFrame) {
            refreshPacketView();
        }
    }

    /** Chạy thao tác mạng (mở server, kết nối client, ngắt kết nối) trên luồng nền và báo lỗi về màn Socket Test nếu có. */
    void runSocketAction(Runnable action) {
        if (closed) return;
        worker.execute(() -> {
            try {
                action.run();
            } catch (RuntimeException failure) {
                onEdt(() -> {
                    socketPage().showMeasurementBusy(false);
                    socketPage().showSocketMessage("Không thực hiện được: " + failure.getMessage());
                });
            }
        });
    }

    /** Khởi chạy phép đo băng thông TCP với dung lượng {@code bytes} trên luồng nền. */
    void measureSocket(long bytes) {
        runSocketAction(() -> {
            if (!socket.measure(bytes)) {
                onEdt(() -> {
                    socketPage().showMeasurementBusy(false);
                    socketPage().showSocketMessage(
                            "Hãy kết nối ở chế độ Client và chờ phép đo hiện tại hoàn thành.");
                });
            }
        });
    }

    /**
     * Nhận sự kiện phát sinh từ {@link SocketService}:
     * 1) Nếu đang bật ghi CSV liên tục, đẩy tác vụ ghi vào {@link #csvWorker} kèm {@code generation} hiện tại.
     * 2) Đẩy sự kiện lên EDT để lưu vào bộ đệm 500 dòng và hiển thị trên bảng nhật ký Socket Test.
     */
    private void acceptSocketEvent(SocketService.Event event) {
        // Nếu phía Server vừa nhận bản tin METRICS từ một Agent từ xa, ghi nhận vào cơ sở dữ liệu tập trung SQLite.
        if (event != null && "Nhận".equals(event.type()) && event.metrics() != null) {
            String peer = extractPeerHost(event.message());
            SocketService.Metrics m = event.metrics();
            recordCentralMetricAsync(peer, "Agent " + peer, peer, m.interfaceId(),
                    m.timestamp(), m.recvBytesPerSec(), m.sentBytesPerSec(), -1.0);
        }
        // Giữ khóa csvDispatchLock để đảm bảo việc kiểm tra cờ closed/csvRequested và gửi tác vụ vào csvWorker diễn ra nguyên tử.
        synchronized (csvDispatchLock) {
            if (closed) return;
            if (csvRequested) {
                // Lưu lại số thế hệ phiên ghi hiện tại để bỏ qua lỗi đến muộn nếu người dùng đã dừng/mở phiên CSV mới.
                long generation = csvGeneration;
                csvWorker.execute(() -> {
                    if (csvLog == null) return;
                    try {
                        csvLog.append(event);
                    } catch (IOException failure) {
                        closeCsvAfterFailure(failure, generation);
                    }
                });
            }
        }
        // Chuyển sự kiện lên Swing EDT để cập nhật hàng đợi 500 dòng và bảng UI an toàn đa luồng.
        onEdt(() -> {
            if (socketEvents.size() >= 500) socketEvents.removeFirst();
            socketEvents.addLast(event);
            if (socketPage() != null) socketPage().appendEvent(event);
        });
    }

    /** Xóa danh sách sự kiện socket đang lưu trong bộ đệm giao diện. */
    void clearSocketEvents() { socketEvents.clear(); }

    /**
     * Bắt đầu phiên ghi CSV liên tục tới tệp {@code path} trên {@link #csvWorker}.
     * Tăng {@link #csvGeneration} để phân biệt với mọi phiên ghi trước đó.
     */
    void startSocketCsv(Path path) {
        synchronized (csvDispatchLock) {
            if (closed || csvRequested) return;
            csvRequested = true;
            long generation = ++csvGeneration;
            csvWorker.execute(() -> {
                try {
                    csvLog = new SocketCsvLog(path);
                    csvPath = path;
                    onEdt(() -> socketPage().showCsvState(true, "Đang ghi: " + path.getFileName()));
                } catch (IOException failure) {
                    closeCsvAfterFailure(failure, generation);
                }
            });
        }
    }

    /** Dừng phiên ghi CSV liên tục, tăng {@link #csvGeneration} và đóng tệp an toàn trên {@link #csvWorker}. */
    void stopSocketCsv() {
        synchronized (csvDispatchLock) {
            if (closed) return;
            csvRequested = false;
            long generation = ++csvGeneration;
            csvWorker.execute(() -> {
                try {
                    closeCsv();
                    onEdt(() -> socketPage().showCsvState(false, "Đã lưu và dừng ghi CSV"));
                } catch (IOException failure) {
                    closeCsvAfterFailure(failure, generation);
                }
            });
        }
    }

    /**
     * Xuất ảnh chụp (snapshot) các sự kiện socket hiện có ra tệp CSV mới trên {@link #csvWorker}.
     * Chụp {@code List.copyOf(socketEvents)} ngay trên EDT để tránh xung đột dữ liệu khi luồng nền đọc.
     */
    void exportSocketCsv(Path path) {
        List<SocketService.Event> snapshot = List.copyOf(socketEvents);
        synchronized (csvDispatchLock) {
            if (closed) return;
            csvWorker.execute(() -> {
                try {
                    // Chặn ghi đè lên chính tệp đang mở để ghi liên tục nhằm tránh hỏng dữ liệu.
                    if (csvPath != null && Files.exists(path) && Files.isSameFile(csvPath, path)) {
                        throw new IOException("Hãy chọn tệp khác với tệp CSV đang ghi liên tục.");
                    }
                    SocketCsvLog.export(path, snapshot);
                    onEdt(() -> socketPage().showSocketMessage(
                            "Đã xuất " + snapshot.size() + " bản ghi tới " + path));
                } catch (IOException failure) {
                    onEdt(() -> socketPage().showSocketMessage("Không xuất được CSV: " + failure.getMessage()));
                }
            });
        }
    }

    /** Đóng luồng ghi tệp CSV hiện tại (chỉ gọi trên luồng {@link #csvWorker}). */
    private void closeCsv() throws IOException {
        SocketCsvLog previous = csvLog;
        csvLog = null;
        csvPath = null;
        if (previous != null) previous.close();
    }

    /**
     * Xử lý lỗi khi mở/ghi/đóng CSV: đóng tệp an toàn và chỉ đặt lại trạng thái {@code csvRequested}/UI
     * nếu {@code generation} khớp với phiên ghi hiện tại (tránh lỗi cũ ghi đè trạng thái của phiên ghi mới).
     */
    private void closeCsvAfterFailure(IOException failure, long generation) {
        synchronized (csvDispatchLock) {
            if (csvGeneration == generation) csvRequested = false;
        }
        try {
            closeCsv();
        } catch (IOException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
        onEdt(() -> {
            synchronized (csvDispatchLock) {
                if (csvGeneration == generation) socketPage().showCsvState(false, "Lỗi ghi CSV");
            }
            socketPage().showSocketMessage("Lỗi ghi CSV: " + failure.getMessage());
        });
    }

    /** Quét lại danh sách kết nối theo yêu cầu người dùng (không kèm callback). */
    void refreshConnections() {
        refreshConnections(null);
    }

    /** Quét lại danh sách kết nối trên luồng nền và luôn gọi {@code onDone} trên EDT để khôi phục nút làm mới. */
    void refreshConnections(Runnable onDone) {
        if (closed) {
            if (onDone != null) SwingUtilities.invokeLater(onDone);
            return;
        }
        worker.execute(() -> {
            try {
                if (closed) {
                    if (onDone != null) SwingUtilities.invokeLater(onDone);
                    return;
                }
                if (connections == null) {
                    connections = new ConnectionMonitor();
                }
                List<ConnectionInfo> snapshot = connections.scan(new ConnectionFilter("", null));
                onEdt(() -> {
                    rows = snapshot;
                    connectionsAt = System.currentTimeMillis();
                    connectionError = false;
                    connectionErrorMessage = null;
                    if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
                });
            } catch (RuntimeException failure) {
                onEdt(() -> {
                    connectionError = true;
                    connectionErrorMessage = failure.getMessage() != null && !failure.getMessage().isBlank()
                            ? failure.getMessage() : "Lỗi đọc kết nối";
                    if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
                });
            } finally {
                if (onDone != null) {
                    onEdt(onDone);
                }
            }
        });
    }

    /**
     * Đóng toàn bộ tài nguyên (CSV logger, cửa sổ, socket và các monitor nền) theo đúng thứ tự khi thoát ứng dụng.
     * <p>
     * Khóa {@link #csvDispatchLock} đảm bảo không còn tác vụ CSV mới nào được gửi sau khi đặt {@code closed = true};
     * tác vụ đóng tệp CSV cuối cùng được xếp vào {@link #csvWorker} rồi gọi {@code shutdown()} để giải phóng luồng non-daemon này.
     */
    void close() {
        // Khóa csvDispatchLock để chặn mọi sự kiện gửi thêm vào csvWorker sau khi đặt closed = true.
        synchronized (csvDispatchLock) {
            if (closed) return;
            closed = true;
            csvRequested = false;
            csvWorker.execute(() -> {
                try {
                    closeCsv();
                } catch (IOException failure) {
                    System.err.println("Lỗi đóng nhật ký CSV: " + failure.getMessage());
                }
            });
            // Kết thúc luồng non-daemon csvWorker sau khi tác vụ đóng tệp CSV cuối cùng chạy xong.
            csvWorker.shutdown();
        }
        if (window != null) window.dispose();
        worker.execute(() -> {
            packetCapture.close();
            alertManager.close();
            WebDashboardServer web = webServer;
            webServer = null;
            if (web != null) web.close();
            CentralDatabase db = centralDb;
            centralDb = null;
            if (db != null) {
                try {
                    db.close();
                } catch (SQLException ignored) {
                }
            }
            socket.close();
            if (connections != null) connections.close();
            if (bandwidth != null) bandwidth.stop();
        });
        worker.shutdown();
    }

    // ==================== CẢI TIẾN 2: CẢNH BÁO & PHÁT HIỆN BẤT THƯỜNG ====================

    AlertConfig alertConfig() {
        return alertManager.config();
    }

    boolean isSystemTraySupported() {
        return alertManager.isSystemTraySupported();
    }

    void updateAlertConfig(AlertConfig config) {
        alertManager.updateConfig(config);
        if (alertsPage() != null) alertsPage().loadConfig(config);
    }

    void addBlacklistIp(String ip) {
        AlertConfig updated = alertManager.addBlacklistIp(ip);
        if (alertsPage() != null) alertsPage().loadConfig(updated);
        CentralDatabase db = centralDb;
        if (db != null && !closed) {
            worker.execute(() -> {
                try {
                    db.saveBlacklistIp(ip, "Thêm từ giao diện");
                } catch (SQLException ignored) {
                }
            });
        }
    }

    void removeBlacklistIp(String ip) {
        AlertConfig updated = alertManager.removeBlacklistIp(ip);
        if (alertsPage() != null) alertsPage().loadConfig(updated);
        CentralDatabase db = centralDb;
        if (db != null && !closed) {
            worker.execute(() -> {
                try {
                    db.removeBlacklistIp(ip);
                } catch (SQLException ignored) {
                }
            });
        }
    }

    void acknowledgeAllAlerts() {
        alertManager.acknowledgeAll();
        if (window != null) window.updateAlertBadge(alertManager.unreadCount());
        if (alertsPage() != null) alertsPage().showAlerts(alertManager.listAlerts(), alertManager.unreadCount());
        CentralDatabase db = centralDb;
        if (db != null && !closed) {
            worker.execute(() -> {
                try {
                    db.acknowledgeAllAlerts();
                } catch (SQLException ignored) {
                }
            });
        }
    }

    void clearAllAlerts() {
        alertManager.clearHistory();
        if (window != null) window.updateAlertBadge(0);
        if (alertsPage() != null) alertsPage().showAlerts(List.of(), 0);
        CentralDatabase db = centralDb;
        if (db != null && !closed) {
            worker.execute(() -> {
                try {
                    db.clearAlerts();
                } catch (SQLException ignored) {
                }
            });
        }
    }

    void testTelegram(String token, String chatId, Consumer<String> onResult) {
        alertManager.testTelegram(token, chatId).thenAccept(msg -> onEdt(() -> onResult.accept(msg)));
    }

    void simulatePortScanAlert() {
        List<ConnectionInfo> fakeScan = new ArrayList<>();
        int count = Math.max(alertManager.config().portScanMinPorts(), 12);
        for (int i = 0; i < count; i++) {
            fakeScan.add(new ConnectionInfo("TCP", "192.168.1.25", 50000 + i, "198.51.100.77", 20 + i, "SYN_SENT", 9999));
        }
        List<AlertEvent> fired = alertManager.processConnections(fakeScan);
        if (fired.isEmpty()) {
            alertManager.triggerManualAlert(AlertEvent.Severity.CRITICAL, AlertEvent.Category.PORT_SCAN,
                    "198.51.100.77",
                    "Mô phỏng quét port (" + count + " cổng)",
                    "Mô phỏng 1 IP mở " + count + " kết nối tới nhiều port khác nhau để kiểm thử cảnh báo.");
        }
    }

    void simulateBandwidthAlert() {
        alertManager.triggerManualAlert(AlertEvent.Severity.WARNING, AlertEvent.Category.BANDWIDTH_THRESHOLD,
                viewedCard != null ? viewedCard : "eth0",
                "Kiểm thử cảnh báo băng thông vượt ngưỡng",
                "Cảnh báo kiểm thử thủ công qua giao diện, SystemTray và Telegram Bot.");
    }

    private void onAlertTriggered(AlertEvent event) {
        CentralDatabase db = centralDb;
        if (db != null && !closed) {
            worker.execute(() -> {
                try {
                    db.recordAlert(event);
                } catch (SQLException ignored) {
                }
            });
        }
        onEdt(() -> {
            if (window != null) window.updateAlertBadge(alertManager.unreadCount());
            if (alertsPage() != null && current == alertsPage()) {
                alertsPage().showAlerts(alertManager.listAlerts(), alertManager.unreadCount());
            }
        });
    }

    // ==================== CẢI TIẾN 1: GIÁM SÁT ĐA MÁY, SQLITE, WEB & EXCEL/PDF ====================

    private void initCentralDatabase() {
        if (window == null) return; // Không tạo tệp SQLite trên đĩa khi chạy unit test createForTest().
        Path dbPath = Path.of("data", "netmonitor.db");
        try {
            CentralDatabase db = new CentralDatabase(dbPath);
            centralDb = db;
            centralDbStatus = "SQLite: Hoạt động";
            centralDbPathText = dbPath.toString();
            Set<String> savedBlacklist = db.loadBlacklistIps();
            if (!savedBlacklist.isEmpty()) {
                alertManager.updateConfig(alertManager.config().withBlacklistedIps(savedBlacklist));
            }
            List<AlertEvent> savedAlerts = db.listAlerts(200);
            if (!savedAlerts.isEmpty()) {
                alertManager.preloadHistory(savedAlerts);
            }
            onEdt(() -> {
                if (window != null) window.updateAlertBadge(alertManager.unreadCount());
                if (alertsPage() != null) {
                    alertsPage().loadConfig(alertManager.config());
                    alertsPage().showAlerts(alertManager.listAlerts(), alertManager.unreadCount());
                }
            });
        } catch (IOException | SQLException ex) {
            centralDbStatus = "Lỗi SQLite";
            centralDbPathText = ex.getMessage() == null ? "Không mở được DB" : ex.getMessage();
        }
    }

    private void recordCentralMetricAsync(String agentId, String displayName, String peerAddress,
                                          String interfaceId, long timestampMillis,
                                          double recvBps, double sentBps, double usagePct) {
        CentralDatabase db = centralDb;
        if (db == null || closed) return;
        worker.execute(() -> {
            if (closed) return;
            try {
                db.recordMetric(agentId, displayName, peerAddress, interfaceId,
                        timestampMillis, recvBps, sentBps, usagePct);
            } catch (SQLException ignored) {
            }
        });
    }

    void refreshCentralHub() {
        CentralDatabase db = centralDb;
        if (db == null || closed) {
            if (centralPage() != null) centralPage().showAgents(List.of(), centralDbStatus, centralDbPathText);
            return;
        }
        worker.execute(() -> {
            if (closed) return;
            try {
                List<AgentStatus> agents = db.listAgents(System.currentTimeMillis(),
                        CentralDatabase.DEFAULT_OFFLINE_THRESHOLD_MILLIS);
                onEdt(() -> {
                    if (centralPage() != null) {
                        centralPage().showAgents(agents, centralDbStatus, centralDbPathText);
                    }
                });
            } catch (SQLException ex) {
                onEdt(() -> {
                    if (centralPage() != null) {
                        centralPage().showAgents(List.of(), "Lỗi SQLite", ex.getMessage());
                    }
                });
            }
        });
    }

    void loadCentralHistory(String agentId) {
        CentralDatabase db = centralDb;
        if (db == null || closed || agentId == null) return;
        worker.execute(() -> {
            if (closed) return;
            try {
                long since = System.currentTimeMillis() - 60 * 60_000L;
                List<AgentStatus.MetricRecord> hist = db.getHistory(agentId, since, 100);
                onEdt(() -> {
                    if (centralPage() != null) centralPage().showHistory(hist);
                });
            } catch (SQLException ignored) {
            }
        });
    }

    boolean isWebDashboardRunning() {
        WebDashboardServer web = webServer;
        return web != null && web.isRunning();
    }

    int webDashboardPort() {
        WebDashboardServer web = webServer;
        return web == null ? -1 : web.port();
    }

    void startWebDashboard(int port) {
        CentralDatabase db = centralDb;
        if (db == null || closed) {
            if (centralPage() != null) centralPage().showWebState(false, -1, "Lỗi: Cơ sở dữ liệu SQLite chưa sẵn sàng.");
            return;
        }
        worker.execute(() -> {
            try {
                WebDashboardServer web = webServer;
                if (web == null) {
                    web = new WebDashboardServer(db);
                    webServer = web;
                }
                int actualPort = web.start(port);
                onEdt(() -> {
                    if (centralPage() != null) centralPage().showWebState(true, actualPort, null);
                });
            } catch (IOException ex) {
                onEdt(() -> {
                    if (centralPage() != null) {
                        centralPage().showWebState(false, -1, "Lỗi khởi động Web Server: " + ex.getMessage());
                    }
                });
            }
        });
    }

    void stopWebDashboard() {
        worker.execute(() -> {
            WebDashboardServer web = webServer;
            if (web != null) web.stop();
            onEdt(() -> {
                if (centralPage() != null) centralPage().showWebState(false, -1, "Web Dashboard đã dừng.");
            });
        });
    }

    void exportCentralReport(Path target, boolean excel, Consumer<String> onDone) {
        CentralDatabase db = centralDb;
        if (db == null || closed) {
            onDone.accept("Lỗi: Cơ sở dữ liệu SQLite chưa sẵn sàng.");
            return;
        }
        worker.execute(() -> {
            try {
                long now = System.currentTimeMillis();
                List<AgentStatus> agents = db.listAgents(now, CentralDatabase.DEFAULT_OFFLINE_THRESHOLD_MILLIS);
                List<AgentStatus.MetricRecord> history = db.getHistory(null, now - 60 * 60_000L, 2000);
                List<AlertEvent> alerts = db.listAlerts(200);
                if (excel) {
                    ReportExporter.exportExcel(target, agents, history, alerts);
                } else {
                    ReportExporter.exportPdf(target, agents, history, alerts);
                }
                onEdt(() -> onDone.accept("Đã xuất báo cáo thành công tới:\n" + target));
            } catch (IOException | SQLException ex) {
                onEdt(() -> onDone.accept("Lỗi xuất báo cáo: " + ex.getMessage()));
            }
        });
    }

    // ==================== CẢI TIẾN 3: BẮT GÓI TIN, PHÂN TÍCH GIAO THỨC & GEOIP ====================

    void initPacketInspector() {
        if (closed) return;
        worker.execute(() -> {
            List<PacketCaptureService.CaptureInterface> list = PacketCaptureService.listPcapInterfaces();
            String geoStatus = packetCapture.geoIp().statusText();
            onEdt(() -> {
                if (packetPage() != null) {
                    packetPage().setInterfaces(list, geoStatus);
                    String initMsg = list.isEmpty()
                            ? "Chưa cài Npcap — dùng 'Chạy mô phỏng' hoặc 'Mở .pcap' (cài Npcap để bắt Live Pcap4J)"
                            : "Pcap4J sẵn sàng (" + list.size() + " giao diện mạng)";
                    packetPage().showCaptureState(packetCapture.isCapturing(), initMsg, geoStatus);
                }
            });
        });
    }

    void startLivePacketCapture(String interfaceName, String bpfFilter) {
        if (closed) return;
        worker.execute(() -> packetCapture.startLiveCapture(interfaceName, bpfFilter));
    }

    void startSimulatedPacketCapture() {
        if (closed) return;
        worker.execute(packetCapture::startSimulationCapture);
    }

    void stopPacketCapture() {
        if (closed) return;
        worker.execute(() -> {
            packetCapture.stop();
            onEdt(this::refreshPacketView);
        });
    }

    void clearPackets() {
        packetCapture.clear();
        refreshPacketView();
    }

    void importPcapFile(Path pcapPath, Consumer<String> onDone) {
        if (closed) return;
        worker.execute(() -> {
            try {
                int count = packetCapture.importPcapFile(pcapPath);
                onEdt(() -> {
                    refreshPacketView();
                    onDone.accept("Đã phân tích thành công " + count + " gói tin từ " + pcapPath.getFileName());
                });
            } catch (IOException ex) {
                onEdt(() -> onDone.accept("Lỗi đọc tệp .pcap: " + ex.getMessage()));
            }
        });
    }

    void loadGeoLiteDatabase(Path mmdbPath, Consumer<String> onDone) {
        if (closed) return;
        worker.execute(() -> {
            try {
                packetCapture.geoIp().loadDatabase(mmdbPath);
                String status = packetCapture.geoIp().statusText();
                onEdt(() -> {
                    if (packetPage() != null) {
                        packetPage().showCaptureState(packetCapture.isCapturing(),
                                "Đã nạp cơ sở dữ liệu GeoLite2 thành công.", status);
                    }
                    onDone.accept("Đã nạp GeoLite2: " + mmdbPath.getFileName());
                });
            } catch (IOException ex) {
                onEdt(() -> onDone.accept("Lỗi nạp GeoLite2: " + ex.getMessage()));
            }
        });
    }

    String packetStatusSummary(long totalPackets, long totalBytes) {
        return packetCapture.modeLabel() + "  ·  Tổng: " + totalPackets + " gói (" + TrafficChart.volume(totalBytes) + ")";
    }

    private void refreshPacketView() {
        if (packetPage() == null) return;
        PacketStatsTracker tracker = packetCapture.stats();
        packetPage().showPacketSnapshot(
                tracker.totalPackets(),
                tracker.totalBytes(),
                tracker.protocolStats(),
                tracker.topDestIps(20),
                tracker.recentPackets());
    }

    private static String resolveLocalHostDisplay() {
        try {
            return InetAddress.getLocalHost().getHostName() + " (Máy này)";
        } catch (Exception ignored) {
            return "LocalHost (Máy này)";
        }
    }

    private static String extractPeerHost(String eventMessage) {
        if (eventMessage == null || eventMessage.isBlank()) return "agent-unknown";
        String firstPart = eventMessage.split("·")[0].trim();
        if (firstPart.startsWith("/")) firstPart = firstPart.substring(1);
        int colon = firstPart.lastIndexOf(':');
        return colon > 0 ? firstPart.substring(0, colon) : firstPart;
    }

    /**
     * Đẩy tác vụ cập nhật giao diện sang Swing Event Dispatch Thread (EDT) để đảm bảo an toàn luồng cho Swing.
     * Kiểm tra lại {@code !closed} ngay trước khi chạy để tránh đụng vào cửa sổ đã bị hủy.
     */
    private void onEdt(Runnable action) {
        SwingUtilities.invokeLater(() -> {
            if (!closed) action.run();
        });
    }
}
