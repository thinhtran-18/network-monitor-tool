package com.nhom5.netmonitor.ui;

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
import java.io.IOException;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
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
import javax.swing.SwingUtilities;

/** Phiên điều phối dùng chung các bộ giám sát, dữ liệu lịch sử và luồng nền cho 4 màn hình giao diện. */
final class MonitorSession {
    enum BandwidthCardState {
        NO_CARD_SELECTED,
        WAITING_SAMPLE,
        MONITORING,
        CARD_LOST,
        READ_ERROR
    }

    static final long HISTORY_MILLIS = 15 * 60 * 1000L;
    private final MonitorFrame[] pages = new MonitorFrame[4];
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "monitor-session");
        thread.setDaemon(true);
        return thread;
    });
    private final MonitorWindow window;
    private final ExecutorService csvWorker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "socket-csv");
        return thread;
    });
    private final Object csvDispatchLock = new Object();
    private volatile boolean csvRequested;
    private long csvGeneration;
    private SocketCsvLog csvLog; // Accessed only by csvWorker.
    private Path csvPath;
    private final ArrayDeque<SocketService.Event> socketEvents = new ArrayDeque<>(); // EDT only.
    final SocketService socket = new SocketService(
            status -> onEdt(() -> {
                if (socketPage() != null) socketPage().showSocketStatus(status);
            }),
            this::acceptSocketEvent);
    private ConnectionMonitor connections;
    private BandwidthMonitor bandwidth;
    private MonitorFrame current;
    private volatile boolean closed;
    private List<ConnectionInfo> rows = List.of();
    private boolean connectionError;
    private String connectionErrorMessage;
    private long connectionsAt;
    private final MultiCardTracker bandwidthTracker = new MultiCardTracker(900);
    private final Set<String> trackedCards = new LinkedHashSet<>();
    private String viewedCard;
    private final Map<String, BandwidthCardState> cardStates = new HashMap<>();
    private final Map<String, String> cardErrors = new HashMap<>();
    private String globalBandwidthError;

    private List<InterfaceInfo> availableCards = List.of();

    private MonitorSession() {
        this(true);
    }

    private MonitorSession(boolean createWindow) {
        window = createWindow ? new MonitorWindow(this) : null;
    }

    /** Tạo phiên không mở cửa sổ để phục vụ unit test logic chuyển card và lưu lịch sử. */
    static MonitorSession createForTest() {
        return new MonitorSession(false);
    }

    static void launch(int page) {
        SwingUtilities.invokeLater(() -> {
            MonitorSession session = new MonitorSession();
            session.show(page);
            session.worker.execute(session::start);
        });
    }

    void show(int page) {
        if (closed || page < 0 || page >= pages.length) return;
        MonitorFrame next = pages[page];
        if (next == null) {
            next = switch (page) {
                case 0 -> new DashboardFrame(this);
                case 1 -> new ConnectionsFrame(this);
                case 2 -> new StatisticsFrame(this);
                case 3 -> new SocketTestFrame(this);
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

    void showStatus(MonitorFrame page, String status, long timestamp) {
        if (!closed && current == page && window != null) window.showStatus(page, status, timestamp);
    }

    private void start() {
        try {
            connections = new ConnectionMonitor();
            connections.start(
                    2000,
                    new ConnectionFilter("", null),
                    data -> onEdt(() -> {
                        rows = data;
                        connectionsAt = System.currentTimeMillis();
                        connectionError = false;
                        connectionErrorMessage = null;
                        if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
                    }),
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

    void loadCards(DashboardFrame dashboard) {
        dashboard.setCards(availableCards, trackedCardIds(), viewedCard());
    }

    List<InterfaceInfo> availableCards() {
        return availableCards;
    }

    Set<String> trackedCardIds() {
        return Set.copyOf(trackedCards);
    }

    InterfaceInfo viewedCard() {
        if (viewedCard == null) return null;
        return availableCards.stream()
                .filter(card -> Objects.equals(viewedCard, card.id()))
                .findFirst()
                .orElse(null);
    }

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

    void select(InterfaceInfo card) {
        viewCard(card);
    }

    /** Chuyển card đang xem chi tiết mà vẫn giữ nguyên lịch sử và trạng thái theo dõi của các card khác. */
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

    private void updateSelectedInterfaces() {
        if (closed || bandwidth == null) return;
        Set<String> snapshot = Set.copyOf(trackedCards);
        worker.execute(() -> {
            if (!closed && bandwidth != null) {
                bandwidth.selectInterfaces(snapshot);
            }
        });
    }

    private void accept(BandwidthSample sample) {
        String id = sample.interfaceId();
        if (!trackedCards.contains(id)) return;
        bandwidthTracker.accept(sample);
        cardStates.put(id, BandwidthCardState.MONITORING);
        cardErrors.remove(id);
        globalBandwidthError = null;
        if (Objects.equals(id, viewedCard)) {
            socket.send(sample);
            if (current instanceof DashboardFrame || current instanceof StatisticsFrame) refresh();
        }
    }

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
        }
    }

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

    private void acceptSocketEvent(SocketService.Event event) {
        synchronized (csvDispatchLock) {
            if (closed) return;
            if (csvRequested) {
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
        onEdt(() -> {
            if (socketEvents.size() >= 500) socketEvents.removeFirst();
            socketEvents.addLast(event);
            if (socketPage() != null) socketPage().appendEvent(event);
        });
    }

    void clearSocketEvents() { socketEvents.clear(); }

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

    void exportSocketCsv(Path path) {
        List<SocketService.Event> snapshot = List.copyOf(socketEvents);
        synchronized (csvDispatchLock) {
            if (closed) return;
            csvWorker.execute(() -> {
                try {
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

    private void closeCsv() throws IOException {
        SocketCsvLog previous = csvLog;
        csvLog = null;
        csvPath = null;
        if (previous != null) previous.close();
    }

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

    /** Đóng toàn bộ tài nguyên (CSV logger, cửa sổ, socket và các monitor nền) khi thoát ứng dụng. */
    void close() {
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
            csvWorker.shutdown();
        }
        if (window != null) window.dispose();
        worker.execute(() -> {
            socket.close();
            if (connections != null) connections.close();
            if (bandwidth != null) bandwidth.stop();
        });
        worker.shutdown();
    }

    /** Đẩy tác vụ cập nhật giao diện sang Swing Event Dispatch Thread nếu phiên chưa đóng. */
    private void onEdt(Runnable action) {
        SwingUtilities.invokeLater(() -> {
            if (!closed) action.run();
        });
    }
}
