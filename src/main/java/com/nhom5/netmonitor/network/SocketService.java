package com.nhom5.netmonitor.network;

import com.nhom5.netmonitor.core.BandwidthSample;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Version 1 Socket Test: card metrics, ping RTT and acknowledged bulk uploads. */
public final class SocketService implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(SocketService.class.getName());
    public static final long MAX_TRANSFER_BYTES = 64L * 1024 * 1024;
    private static final int MAX_CLIENTS = 16;
    private static final int OPERATION_TIMEOUT_SECONDS = 30;
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "socket-service"); t.setDaemon(true); return t;
    });
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "socket-deadline"); t.setDaemon(true); return t;
    });
    private final Set<Channel> clients = new HashSet<>();
    private final Consumer<String> status;
    private final Consumer<Event> log;
    private ServerSocket server;
    private Socket connecting;
    private Channel agent;
    private boolean closed;
    private long generation;

    public record Metrics(String type, int version, long timestamp, String interfaceId,
                          double recvBytesPerSec, double sentBytesPerSec) { }
    /** durationNanos is local elapsed time; server events have rttMillis = -1. */
    public record TransferResult(String transferId, long payloadBytes, long durationNanos,
                                 double megabytesPerSecond, double rttMillis) { }
    public record Event(String type, String message, long bytes, Metrics metrics,
                        TransferResult result, long timestampMillis) {
        public Event(String type, String message, long bytes, Metrics metrics) {
            this(type, message, bytes, metrics, null, System.currentTimeMillis());
        }
    }
    private static final class Channel implements Closeable {
        final Socket socket;
        final BufferedInputStream input;
        final BufferedOutputStream output;
        final ConcurrentHashMap<String, CompletableFuture<SocketProtocol.Message>> pending = new ConcurrentHashMap<>();
        // Accessed under the service monitor; old writes never clear a new connection's state.
        boolean busy;
        boolean measuring;
        Channel(Socket socket) throws IOException {
            this.socket = socket;
            socket.setKeepAlive(true);
            socket.setTcpNoDelay(true);
            input = new BufferedInputStream(socket.getInputStream(), 64 * 1024);
            output = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
        }
        String peer() { return socket.getRemoteSocketAddress().toString(); }
        @Override public void close() throws IOException {
            try { socket.close(); }
            finally {
                pending.values().forEach(f -> f.completeExceptionally(new EOFException("Kết nối đã đóng")));
                pending.clear();
            }
        }
    }
    public SocketService(Consumer<String> status, Consumer<Event> log) {
        this.status = Objects.requireNonNull(status);
        this.log = Objects.requireNonNull(log);
        deadlines.setRemoveOnCancelPolicy(true);
    }
    public synchronized void startServer(int port) {
        requireOpen(); validatePort(port); stop();
        long run = generation;
        notifyStatus("Đang khởi động server");
        executor.execute(() -> listen(port, run));
    }
    private void listen(int port, long run) {
        ServerSocket listener = null;
        try {
            listener = new ServerSocket();
            listener.setReuseAddress(true);
            synchronized (this) {
                if (!isCurrent(run)) return;
                // A cancelled start must not bind a port after its successor has started.
                listener.bind(new InetSocketAddress(port));
                server = listener;
            }
            publishStatus(run, "Server đang lắng nghe cổng " + listener.getLocalPort());
            while (isCurrent(run)) {
                Socket socket = listener.accept();
                Channel channel;
                try { channel = new Channel(socket); }
                catch (IOException error) { closeQuietly(socket); throw error; }
                synchronized (this) {
                    if (!isCurrent(run) || clients.size() >= MAX_CLIENTS) {
                        if (isCurrent(run)) publishEvent(run, new Event("Từ chối", "Đã đủ " + MAX_CLIENTS + " client", 0, null));
                        closeQuietly(channel); continue;
                    }
                    clients.add(channel);
                    publishEvent(run, new Event("Kết nối", channel.peer(), 0, null));
                    executor.execute(() -> read(channel, run, false));
                }
            }
        } catch (IOException error) {
            publishStatus(run, "Lỗi server: " + error.getMessage());
        } finally {
            synchronized (this) { if (server == listener) server = null; }
            closeQuietly(listener);
        }
    }
    /** Port 0 selects an ephemeral server port for programmatic tests. */
    private static void validatePort(int port) {
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Port phải từ 0 đến 65535");
    }
    public synchronized void connect(String host, int port) {
        requireOpen(); validatePort(port);
        if (host == null || host.isBlank() || port == 0) throw new IllegalArgumentException("IP/port không hợp lệ");
        stop();
        long run = generation;
        Socket socket = new Socket();
        connecting = socket;
        notifyStatus("Đang kết nối tới " + host + ":" + port);
        executor.execute(() -> {
            try {
                socket.connect(new InetSocketAddress(host, port), 5000);
                Channel channel = new Channel(socket);
                synchronized (this) {
                    if (!isCurrent(run)) { closeQuietly(channel); return; }
                    connecting = null;
                    agent = channel;
                    publishStatus(run, "Đã kết nối " + host + ":" + port);
                    executor.execute(() -> read(channel, run, true));
                }
            } catch (IOException | IllegalArgumentException error) {
                closeQuietly(socket);
                synchronized (this) { if (connecting == socket) connecting = null; }
                publishStatus(run, "Lỗi kết nối: " + error.getMessage());
            }
        });
    }
    private void read(Channel channel, long run, boolean outgoing) {
        try (channel) {
            byte[] record;
            while ((record = readLine(channel)) != null) {
                SocketProtocol.Message message;
                try { message = SocketProtocol.decode(record); }
                catch (RuntimeException invalid) {
                    publishEvent(run, new Event("Bản tin lỗi", channel.peer() + " · " + invalid.getMessage(), record.length + 1, null));
                    if (SocketProtocol.looksLikeTransfer(record)) throw new IOException("Header TRANSFER không hợp lệ");
                    continue;
                }
                switch (message.type()) {
                    case "METRICS" -> publishEvent(run, new Event("Nhận", channel.peer() + " · " + message.metrics().interfaceId(), record.length + 1, message.metrics()));
                    case "PING" -> {
                        if (outgoing) throw new IOException("Client chỉ nhận phản hồi hoặc METRICS");
                        writeReply(channel, SocketProtocol.pong(message.id()));
                    }
                    case "TRANSFER" -> {
                        if (outgoing) throw new IOException("Client không nhận khối tải lên");
                        receiveTransfer(channel, message, run);
                    }
                    case "PONG", "ACK" -> {
                        if (!outgoing) throw new IOException("Server không chờ phản hồi");
                        CompletableFuture<SocketProtocol.Message> future = channel.pending.remove(message.id());
                        if (future == null) throw new IOException("Phản hồi không có yêu cầu tương ứng");
                        future.complete(message);
                    }
                    default -> throw new IOException("Loại bản tin không được hỗ trợ");
                }
            }
        } catch (IOException error) {
            publishEvent(run, new Event("Lỗi đọc", channel.peer() + " · " + error.getMessage(), 0, null));
        } finally {
            synchronized (this) {
                clients.remove(channel);
                if (agent == channel) {
                    agent = null;
                    publishStatus(run, "Mất kết nối: Server đã đóng kết nối");
                }
                publishEvent(run, new Event("Ngắt kết nối", channel.peer(), 0, null));
            }
        }
    }
    private byte[] readLine(Channel channel) throws IOException {
        // Idle connections can persist; a partial header must finish within 10 seconds.
        int first = channel.input.read();
        if (first == -1) return null;
        ScheduledFuture<?> deadline = deadline(channel, 10);
        try { return SocketProtocol.readLine(channel.input, first); }
        finally { cancel(deadline); }
    }
    private void receiveTransfer(Channel channel, SocketProtocol.Message message, long run) throws IOException {
        ScheduledFuture<?> deadline = deadline(channel, OPERATION_TIMEOUT_SECONDS);
        long start = System.nanoTime();
        try {
            byte[] block = new byte[64 * 1024];
            long remaining = message.payloadBytes();
            while (remaining > 0) {
                int count = channel.input.read(block, 0, (int) Math.min(block.length, remaining));
                if (count == -1) throw new EOFException("Khối dữ liệu chưa đủ số byte khai báo");
                remaining -= count;
            }
            long elapsed = Math.max(1, System.nanoTime() - start);
            writeReply(channel, SocketProtocol.ack(message.id(), message.payloadBytes(), elapsed));
            publishEvent(run, new Event("Nhận khối", channel.peer(), message.payloadBytes(), null,
                    result(message.id(), message.payloadBytes(), elapsed, -1), System.currentTimeMillis()));
        } finally { cancel(deadline); }
    }
    private void writeReply(Channel channel, byte[] record) throws IOException {
        ScheduledFuture<?> deadline = deadline(channel, 5);
        try {
            channel.output.write(record);
            channel.output.flush();
        } finally { cancel(deadline); }
    }
    public synchronized boolean isConnected() {
        return !closed && agent != null && !agent.socket.isClosed();
    }
    public synchronized boolean isMeasuring() { return agent != null && agent.measuring; }
    /** Telemetry is skipped during a measurement/write instead of queuing unbounded jobs. */
    public synchronized void send(BandwidthSample sample) {
        Objects.requireNonNull(sample);
        if (!isConnected() || agent.busy) return;
        Metrics metrics = new Metrics("METRICS", 1, sample.timestampMillis(), sample.interfaceId(), sample.recvBytesPerSec(), sample.sentBytesPerSec());
        byte[] record = SocketProtocol.metrics(metrics);
        Channel channel = agent;
        long run = generation;
        channel.busy = true;
        executor.execute(() -> {
            ScheduledFuture<?> deadline = deadline(channel, 5);
            try {
                channel.output.write(record); channel.output.flush();
                publishEvent(run, new Event("Gửi", channel.peer() + " · " + metrics.interfaceId(), record.length, metrics));
            } catch (IOException error) { fail(channel, run, error); }
            finally {
                cancel(deadline);
                synchronized (this) { channel.busy = false; }
            }
        });
    }
    /** Asynchronous bulk upload; RTT and goodput use the client's monotonic clock only. */
    public synchronized boolean measure(long payloadBytes) {
        if (payloadBytes < 1 || payloadBytes > MAX_TRANSFER_BYTES) throw new IllegalArgumentException("Khối dữ liệu phải từ 1 đến " + MAX_TRANSFER_BYTES + " byte");
        if (!isConnected() || agent.busy) return false;
        Channel channel = agent;
        long run = generation;
        channel.busy = true; channel.measuring = true;
        executor.execute(() -> measure(channel, run, payloadBytes));
        return true;
    }
    private void measure(Channel channel, long run, long payloadBytes) {
        ScheduledFuture<?> deadline = deadline(channel, OPERATION_TIMEOUT_SECONDS);
        String id = UUID.randomUUID().toString();
        TransferResult completed = null;
        try {
            CompletableFuture<SocketProtocol.Message> pong = new CompletableFuture<>();
            channel.pending.put(id, pong);
            long pingStart = System.nanoTime();
            writeReply(channel, SocketProtocol.ping(id));
            SocketProtocol.Message response = pong.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!"PONG".equals(response.type())) throw new IOException("Phản hồi PING không hợp lệ");
            double rtt = (System.nanoTime() - pingStart) / 1_000_000.0;
            CompletableFuture<SocketProtocol.Message> ack = new CompletableFuture<>();
            channel.pending.put(id, ack);
            writeReply(channel, SocketProtocol.transfer(id, payloadBytes));
            byte[] block = new byte[64 * 1024];
            java.util.Arrays.fill(block, (byte) 0x5a);
            long remaining = payloadBytes;
            long start = System.nanoTime();
            while (remaining > 0) {
                int count = (int) Math.min(block.length, remaining);
                channel.output.write(block, 0, count); remaining -= count;
            }
            channel.output.flush();
            response = ack.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            long elapsed = Math.max(1, System.nanoTime() - start);
            if (!"ACK".equals(response.type()) || response.payloadBytes() != payloadBytes) throw new IOException("ACK không khớp khối đã gửi");
            completed = result(id, payloadBytes, elapsed, rtt);
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            fail(channel, run, error);
        } finally {
            channel.pending.remove(id); cancel(deadline);
            synchronized (this) { channel.measuring = false; channel.busy = false; }
        }
        if (completed != null) publishEvent(run, new Event("Đo truyền", channel.peer(), payloadBytes,
                null, completed, System.currentTimeMillis()));
    }
    private static TransferResult result(String id, long bytes, long nanos, double rtt) {
        return new TransferResult(id, bytes, nanos, bytes * 1000.0 / nanos, rtt);
    }
    private void fail(Channel channel, long run, Exception error) {
        closeQuietly(channel);
        synchronized (this) {
            if (agent == channel) agent = null;
            publishStatus(run, "Mất kết nối: " + error.getMessage());
            publishEvent(run, new Event("Lỗi truyền", channel.peer() + " · " + error.getMessage(), 0, null));
        }
    }
    private synchronized boolean isCurrent(long run) { return !closed && generation == run; }
    private synchronized void publishStatus(long run, String message) { if (isCurrent(run)) notifyStatus(message); }
    private synchronized void publishEvent(long run, Event event) {
        if (!isCurrent(run)) return;
        try { log.accept(event); }
        catch (RuntimeException error) { LOGGER.log(Level.WARNING, "Không thể chuyển sự kiện Socket tới listener", error); }
    }
    private void notifyStatus(String message) {
        try { status.accept(message); }
        catch (RuntimeException error) { LOGGER.log(Level.WARNING, "Không thể chuyển trạng thái Socket tới listener", error); }
    }
    // Scheduling and executor shutdown share the monitor, so close() cannot race a new watchdog.
    private synchronized ScheduledFuture<?> deadline(Channel channel, int seconds) {
        if (closed) { closeQuietly(channel); return null; }
        return deadlines.schedule(() -> closeQuietly(channel), seconds, TimeUnit.SECONDS);
    }
    private static void cancel(ScheduledFuture<?> deadline) {
        if (deadline != null) deadline.cancel(false);
    }
    private void requireOpen() { if (closed) throw new IllegalStateException("SocketService đã đóng"); }
    public synchronized void stop() {
        generation++;
        closeQuietly(server); server = null;
        closeQuietly(connecting); connecting = null;
        closeQuietly(agent); agent = null;
        for (Channel client : clients) closeQuietly(client);
        clients.clear();
        if (!closed) notifyStatus("Đã ngắt kết nối");
    }
    private static void closeQuietly(Closeable resource) {
        if (resource == null) return;
        try { resource.close(); } catch (IOException ignored) { }
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true; stop();
        executor.shutdownNow(); deadlines.shutdownNow();
    }
}
