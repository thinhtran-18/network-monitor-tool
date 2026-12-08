package com.nhom5.netmonitor.ui;

import com.nhom5.netmonitor.core.BandwidthSample;
import com.nhom5.netmonitor.core.BandwidthListener;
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

/** Shares monitors and data across the pages hosted in one main window. */
final class MonitorSession {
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
    private long connectionsAt;
    private final MultiCardTracker bandwidthTracker = new MultiCardTracker(900);
    private String selectedCard;
    private String bandwidthStatus = "Đang tìm card mạng";
    private final Set<String> monitoredCards = new LinkedHashSet<>();
    private final Map<String, String> cardStatuses = new HashMap<>();

    private List<InterfaceInfo> availableCards = List.of();
    private InterfaceInfo defaultCard;

    private MonitorSession() {
        window = new MonitorWindow(this);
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
            window.addPage(page, next);
        }
        current = next;
        window.showPage(page, next);
        refresh();
    }

    void showStatus(MonitorFrame page, String status, long timestamp) {
        if (!closed && current == page) window.showStatus(page, status, timestamp);
    }

    private void start() {
        try {
            connections = new ConnectionMonitor();
            connections.start(2000, new ConnectionFilter("", null), data -> onEdt(() -> {
                rows = data;
                connectionsAt = System.currentTimeMillis();
                if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
            }));
        } catch (RuntimeException e) {
            onEdt(() -> {
                connectionError = true;
                if (current instanceof ConnectionsFrame) refresh();
            });
        }
        try {
            bandwidth = new BandwidthMonitor();
            bandwidth.addListener(new BandwidthListener() {
                @Override public void onBandwidthSample(BandwidthSample sample) {
                    onEdt(() -> accept(sample));
                }

                @Override public void onBandwidthError(String interfaceId, Throwable error) {
                    onEdt(() -> {
                        String status = interfaceId == null ? "Lỗi đọc card mạng"
                                : "Lỗi đọc card mạng: " + shortCardName(interfaceId);
                        if (interfaceId == null) bandwidthStatus = status;
                        else cardStatuses.put(interfaceId, status);
                        if (interfaceId == null || Objects.equals(interfaceId, selectedCard)) refresh();
                    });
                }

                @Override public void onBandwidthAvailable(String interfaceId) {
                    onEdt(() -> {
                        cardStatuses.put(interfaceId, "Đang lấy mẫu");
                        if (Objects.equals(interfaceId, selectedCard)) refresh();
                    });
                }

                @Override public void onBandwidthUnavailable(String interfaceId) {
                    onEdt(() -> {
                        cardStatuses.put(interfaceId, "Card mạng không khả dụng");
                        if (Objects.equals(interfaceId, selectedCard)) refresh();
                    });
                }
            });
            List<InterfaceInfo> cards = bandwidth.listInterfaces();
            InterfaceInfo preferred = cards.stream()
                    .filter(card -> card.speedBitsPerSec() > 0)
                    .filter(MonitorSession::isActiveAdapter)
                    .findFirst().orElse(cards.isEmpty() ? null : cards.get(0));
            onEdt(() -> {
                availableCards = cards;
                defaultCard = preferred;
                if (preferred == null) bandwidthStatus = "Không có card mạng";
                else if (monitoredCards.isEmpty()) setMonitoredCards(Set.of(preferred.id()));
                if (preferred != null && selectedCard == null) select(preferred);
                syncCardSelectors();
                refresh();
            });
            bandwidth.start();
        } catch (RuntimeException e) {
            onEdt(() -> {
                bandwidthStatus = "Lỗi đọc card mạng";
                refresh();
            });
        }
    }

    private static boolean isActiveAdapter(InterfaceInfo card) {
        String name = card.displayName().toLowerCase(Locale.ROOT);
        if (name.contains("filter") || name.contains("virtual") || name.contains("miniport")) return false;
        try {
            NetworkInterface network = NetworkInterface.getByName(card.id());
            return network != null && network.isUp() && !network.isLoopback();
        } catch (SocketException unavailable) {
            return false;
        }
    }

    void loadCards(DashboardFrame dashboard) {
        dashboard.setCards(availableCards, monitoredCards, selectedInfo());
    }

    void loadCards(StatisticsFrame statistics) {
        statistics.setCards(availableCards, monitoredCards, selectedInfo());
    }

    List<InterfaceInfo> availableCards() { return availableCards; }

    boolean isMonitored(String id) { return monitoredCards.contains(id); }

    void setMonitoredCards(Set<String> requestedIds) {
        LinkedHashSet<String> next = new LinkedHashSet<>();
        for (InterfaceInfo card : availableCards) {
            if (requestedIds.contains(card.id())) next.add(card.id());
        }
        monitoredCards.clear();
        monitoredCards.addAll(next);
        cardStatuses.keySet().retainAll(monitoredCards);
        for (String id : monitoredCards) cardStatuses.putIfAbsent(id, "Đang lấy mẫu");

        if (monitoredCards.isEmpty()) selectedCard = null;
        else if (selectedCard == null || !monitoredCards.contains(selectedCard)) {
            selectedCard = monitoredCards.iterator().next();
        }
        Set<String> selection = Set.copyOf(monitoredCards);
        if (bandwidth != null) worker.execute(() -> bandwidth.selectInterfaces(selection));
        syncCardSelectors();
        refresh();
    }

    void select(InterfaceInfo card) {
        if (card == null || !monitoredCards.contains(card.id()) || Objects.equals(selectedCard, card.id())) return;
        selectedCard = card.id();
        BandwidthHistory cardHistory = bandwidthTracker.getHistory(selectedCard);
        cardStatuses.putIfAbsent(selectedCard,
                cardHistory == null || cardHistory.latest() == null ? "Đang lấy mẫu" : "Đang giám sát");
        syncCardSelectors();
        refresh();
    }

    private void accept(BandwidthSample sample) {
        if (!monitoredCards.contains(sample.interfaceId())) return;
        bandwidthTracker.accept(sample);
        bandwidthStatus = "Đang giám sát";
        cardStatuses.put(sample.interfaceId(), "Đang giám sát");
        if (Objects.equals(sample.interfaceId(), selectedCard)) {
            socket.send(sample);
            if (current instanceof DashboardFrame || current instanceof StatisticsFrame) refresh();
        }
    }

    private InterfaceInfo selectedInfo() {
        return availableCards.stream().filter(card -> Objects.equals(selectedCard, card.id()))
                .findFirst().orElse(null);
    }

    private void syncCardSelectors() {
        InterfaceInfo selected = selectedInfo();
        DashboardFrame dashboard = (DashboardFrame) pages[0];
        if (dashboard != null) dashboard.setCards(availableCards, monitoredCards, selected);
        StatisticsFrame statistics = (StatisticsFrame) pages[2];
        if (statistics != null) statistics.setCards(availableCards, monitoredCards, selected);
    }

    private String currentBandwidthStatus() {
        if (selectedCard == null) return availableCards.isEmpty() ? bandwidthStatus : "Chưa chọn card";
        if (bandwidthStatus.startsWith("Lỗi đọc")) return bandwidthStatus;
        BandwidthHistory history = bandwidthTracker.getHistory(selectedCard);
        String status = cardStatuses.get(selectedCard);
        if (status != null) return status;
        return history == null || history.latest() == null ? "Đang lấy mẫu" : "Đang giám sát";
    }

    private String shortCardName(String id) {
        return availableCards.stream().filter(card -> card.id().equals(id))
                .map(InterfaceInfo::displayName).findFirst().orElse(id);
    }

    private SocketTestFrame socketPage() { return (SocketTestFrame) pages[3]; }

    private void refresh() {
        BandwidthHistory cardHistory = selectedCard == null ? null : bandwidthTracker.getHistory(selectedCard);
        BandwidthSample latest = cardHistory == null ? null : cardHistory.latest();
        BandwidthHistory.Stats stats = cardHistory == null ? null : cardHistory.sessionStats();
        List<BandwidthSample> window = cardHistory == null ? List.of() : cardHistory.snapshot(HISTORY_MILLIS);
        long received = stats == null ? 0 : stats.totalBytesRecv();
        long sent = stats == null ? 0 : stats.totalBytesSent();
        double avgDown = stats == null ? 0 : stats.avgRecvBytesPerSec();
        double avgUp = stats == null ? 0 : stats.avgSentBytesPerSec();
        double downMax = stats == null ? 0 : stats.maxRecvBytesPerSec();
        double upMax = stats == null ? 0 : stats.maxSentBytesPerSec();
        String status = currentBandwidthStatus();

        if (current instanceof DashboardFrame dashboard) {
            dashboard.showSample(latest, received, sent, downMax, upMax, status);
            dashboard.showHistory(window);
        } else if (current instanceof ConnectionsFrame table) {
            table.setConnections(rows);
            table.showStatus(connectionError ? "Lỗi đọc kết nối" : connectionsAt == 0 ? "Đang quét" : "Đang giám sát", connectionsAt);
        } else if (current instanceof StatisticsFrame statistics) {
            statistics.showData(window, rows, received, sent, avgDown, avgUp, downMax, upMax);
            statistics.showStatus(status,
                    latest == null ? 0 : latest.timestampMillis());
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

    void refreshConnections() {
        worker.execute(() -> {
            if (closed || connections == null) return;
            try {
                List<ConnectionInfo> snapshot = connections.scan(new ConnectionFilter("", null));
                onEdt(() -> {
                    rows = snapshot;
                    connectionsAt = System.currentTimeMillis();
                    connectionError = false;
                    if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
                });
            } catch (RuntimeException failure) {
                onEdt(() -> {
                    connectionError = true;
                    if (current instanceof ConnectionsFrame || current instanceof StatisticsFrame) refresh();
                });
            }
        });
    }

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
        window.dispose();
        worker.execute(() -> {
            socket.close();
            if (connections != null) connections.close();
            if (bandwidth != null) bandwidth.stop();
        });
        worker.shutdown();
    }

    private void onEdt(Runnable action) {
        SwingUtilities.invokeLater(() -> {
            if (!closed) action.run();
        });
    }
}
