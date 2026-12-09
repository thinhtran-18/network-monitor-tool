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
import java.util.Arrays;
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

/**
 * Dịch vụ Socket TCP cốt lõi (giao thức v1) phục vụ cả giao diện Socket Test và chế độ console.
 *
 * <p>Hỗ trợ hai vai trò:
 * <ul>
 *   <li>Server lắng nghe tối đa {@value #MAX_CLIENTS} client đồng thời, tiếp nhận chỉ số
 *       {@code METRICS}, phản hồi {@code PING -> PONG} và nhận khối dữ liệu {@code TRANSFER -> ACK}.</li>
 *   <li>Client kết nối tới server để đẩy mẫu băng thông {@link BandwidthSample} định kỳ và thực hiện
 *       phép đo RTT + thông lượng (goodput) bằng {@link #measure(long)}.</li>
 * </ul>
 */
public final class SocketService implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(SocketService.class.getName());

    /** Kích thước tối đa cho một lần đo truyền khối dữ liệu (64 MiB). */
    public static final long MAX_TRANSFER_BYTES = 64L * 1024 * 1024;

    /** Giới hạn số lượng client kết nối đồng thời vào server để tránh quá tải luồng. */
    private static final int MAX_CLIENTS = 16;

    /** Thời gian chờ tối đa (giây) cho một thao tác PING/PONG hoặc truyền/nhận khối dữ liệu. */
    private static final int OPERATION_TIMEOUT_SECONDS = 30;

    /** Kích thước bộ đệm I/O cho luồng socket và khối dữ liệu nhị phân (64 KiB). */
    private static final int IO_BUFFER_BYTES = 64 * 1024;

    /** Mẫu byte cố định dùng chung (chỉ đọc) khi phát tải đo tốc độ, tránh cấp phát lại mỗi lần đo. */
    private static final byte[] TRANSFER_BLOCK = createTransferBlock();

    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "socket-service");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "socket-deadline");
        t.setDaemon(true);
        return t;
    });
    private final Set<Channel> clients = new HashSet<>();
    private final Consumer<String> status;
    private final Consumer<Event> log;
    private ServerSocket server;
    private Socket connecting;
    private Channel agent;
    private boolean closed;

    /**
     * Bộ đếm thế hệ (generation counter): tăng mỗi khi gọi {@link #stop()} (bao gồm cả đầu
     * {@link #startServer(int)} và {@link #connect(String, int)}).
     * Mọi luồng nền đều chụp lại {@code run = generation} lúc bắt đầu và chỉ cập nhật {@code server}/{@code agent}
     * hoặc phát {@code status}/{@code log} khi {@link #isCurrent(long)} còn đúng — nhờ đó luồng cũ thoát chậm
     * từ phiên trước không bao giờ ghi đè trạng thái hay bắn lỗi làm nhiễu phiên mới.
     */
    private long generation;

    /** Dữ liệu chỉ số băng thông của một card mạng tại một thời điểm (phiên bản giao thức 1). */
    public record Metrics(String type, int version, long timestamp, String interfaceId,
                          double recvBytesPerSec, double sentBytesPerSec) { }

    /**
     * Kết quả một phép đo truyền khối dữ liệu.
     *
     * <p>{@code durationNanos} là thời gian trôi qua đo cục bộ; các sự kiện phía server có {@code rttMillis = -1}.
     */
    public record TransferResult(String transferId, long payloadBytes, long durationNanos,
                                 double megabytesPerSecond, double rttMillis) { }

    /** Sự kiện nhật ký phát ra cho UI hoặc {@link SocketCsvLog}. */
    public record Event(String type, String message, long bytes, Metrics metrics,
                        TransferResult result, long timestampMillis) {
        public Event(String type, String message, long bytes, Metrics metrics) {
            this(type, message, bytes, metrics, null, System.currentTimeMillis());
        }
    }

    /** Đại diện một kênh TCP đang mở kèm bộ đệm và trạng thái riêng của từng kết nối. */
    private static final class Channel implements Closeable {
        final Socket socket;
        final BufferedInputStream input;
        final BufferedOutputStream output;
        /**
         * Ánh xạ mã yêu cầu (UUID) tới Future chờ bản tin {@code PONG} hoặc {@code ACK} tương ứng.
         * Dùng {@link ConcurrentHashMap} vì luồng {@code measure()} đăng ký yêu cầu trong khi luồng
         * {@code read()} gỡ và hoàn tất Future đồng thời khi gói phản hồi từ server tới.
         */
        final ConcurrentHashMap<String, CompletableFuture<SocketProtocol.Message>> pending = new ConcurrentHashMap<>();
        // Hai cờ trạng thái đặt trên từng Channel (truy cập dưới khóa monitor của SocketService)
        // thay vì đặt trên SocketService, để tác vụ ghi của kết nối cũ khi dọn dẹp không xóa nhầm trạng thái kết nối mới:
        // - busy: luồng output đang có tác vụ send(METRICS) hoặc measure() chiếm giữ, tránh đan xen byte trên cùng TCP stream.
        // - measuring: đang chạy phép đo PING/TRANSFER (dùng cho UI hiển thị trạng thái và khóa nút đo).
        boolean busy;
        boolean measuring;

        Channel(Socket socket) throws IOException {
            this.socket = socket;
            socket.setKeepAlive(true);
            // Tắt thuật toán Nagle để các gói điều khiển nhỏ (PING/PONG/ACK) đi ngay không bị gộp trễ.
            socket.setTcpNoDelay(true);
            input = new BufferedInputStream(socket.getInputStream(), IO_BUFFER_BYTES);
            output = new BufferedOutputStream(socket.getOutputStream(), IO_BUFFER_BYTES);
        }

        String peer() { return socket.getRemoteSocketAddress().toString(); }

        @Override
        public void close() throws IOException {
            try {
                socket.close();
            } finally {
                // Đánh thức ngay mọi Future đang chờ PONG/ACK khi socket bị đóng đột ngột.
                pending.values().forEach(f -> f.completeExceptionally(new EOFException("Kết nối đã đóng")));
                pending.clear();
            }
        }
    }

    /**
     * Khởi tạo dịch vụ Socket với hai callback nhận thông báo trạng thái và sự kiện nhật ký.
     *
     * @param status callback cập nhật trạng thái kết nối/server
     * @param log callback ghi nhận từng sự kiện mạng
     */
    public SocketService(Consumer<String> status, Consumer<Event> log) {
        this.status = Objects.requireNonNull(status);
        this.log = Objects.requireNonNull(log);
        // Xóa ngay task hẹn giờ đã hủy khỏi hàng đợi để tránh rò rỉ bộ nhớ trên kết nối dài hạn.
        deadlines.setRemoveOnCancelPolicy(true);
    }

    private static byte[] createTransferBlock() {
        byte[] block = new byte[IO_BUFFER_BYTES];
        Arrays.fill(block, (byte) 0x5a);
        return block;
    }

    /**
     * Dừng mọi phiên hiện tại và khởi chạy server lắng nghe bất đồng bộ trên cổng {@code port}.
     *
     * @param port cổng TCP cần mở (0 để hệ điều hành tự chọn cổng trống cho kiểm thử)
     */
    public synchronized void startServer(int port) {
        requireOpen();
        validatePort(port);
        stop();
        long run = generation;
        notifyStatus("Đang khởi động server");
        executor.execute(() -> listen(port, run));
    }

    /** Vòng lặp bind cổng và chấp nhận kết nối client cho thế hệ chạy {@code run}. */
    private void listen(int port, long run) {
        ServerSocket listener = null;
        try {
            listener = new ServerSocket();
            listener.setReuseAddress(true);
            synchronized (this) {
                if (!isCurrent(run)) return;
                // Kiểm tra thế hệ và bind trong cùng khối đồng bộ để lần start bị hủy không chiếm mất cổng của lần start mới.
                listener.bind(new InetSocketAddress(port));
                server = listener;
            }
            publishStatus(run, "Server đang lắng nghe cổng " + listener.getLocalPort());
            while (isCurrent(run)) {
                Socket socket = listener.accept();
                Channel channel;
                try {
                    channel = new Channel(socket);
                } catch (IOException error) {
                    closeQuietly(socket);
                    throw error;
                }
                synchronized (this) {
                    if (!isCurrent(run) || clients.size() >= MAX_CLIENTS) {
                        if (isCurrent(run)) {
                            publishEvent(run, new Event("Từ chối", "Đã đủ " + MAX_CLIENTS + " client", 0, null));
                        }
                        closeQuietly(channel);
                        continue;
                    }
                    clients.add(channel);
                    publishEvent(run, new Event("Kết nối", channel.peer(), 0, null));
                    executor.execute(() -> read(channel, run, false));
                }
            }
        } catch (IOException error) {
            publishStatus(run, "Lỗi server: " + error.getMessage());
        } finally {
            synchronized (this) {
                if (server == listener) server = null;
            }
            closeQuietly(listener);
        }
    }

    /** Cổng 0 được phép cho phía server để hệ điều hành cấp cổng tạm thời trong test tự động. */
    private static void validatePort(int port) {
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Port phải từ 0 đến 65535");
    }

    /**
     * Dừng phiên hiện tại và kết nối bất đồng bộ ở vai trò client tới {@code host:port} (timeout 5 giây).
     *
     * @param host địa chỉ IP hoặc tên miền máy chủ
     * @param port cổng đích (từ 1 đến 65535)
     */
    public synchronized void connect(String host, int port) {
        requireOpen();
        validatePort(port);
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
                    if (!isCurrent(run)) {
                        closeQuietly(channel);
                        return;
                    }
                    connecting = null;
                    agent = channel;
                    publishStatus(run, "Đã kết nối " + host + ":" + port);
                    executor.execute(() -> read(channel, run, true));
                }
            } catch (IOException | IllegalArgumentException error) {
                closeQuietly(socket);
                synchronized (this) {
                    if (connecting == socket) connecting = null;
                }
                publishStatus(run, "Lỗi kết nối: " + error.getMessage());
            }
        });
    }

    /**
     * Vòng lặp đọc bản tin từ một {@link Channel} cho đến khi đóng kết nối hoặc gặp lỗi giao thức.
     *
     * @param outgoing {@code true} nếu đây là kênh client chủ động kết nối đi, {@code false} nếu là client kết nối vào server
     */
    private void read(Channel channel, long run, boolean outgoing) {
        try (channel) {
            byte[] record;
            while ((record = readLine(channel)) != null) {
                SocketProtocol.Message message;
                try {
                    message = SocketProtocol.decode(record);
                } catch (RuntimeException invalid) {
                    publishEvent(run, new Event("Bản tin lỗi", channel.peer() + " · " + invalid.getMessage(), record.length + 1, null));
                    // Nếu header hỏng nghi là TRANSFER, đóng kết nối ngay vì luồng byte kế tiếp có thể là thân nhị phân.
                    if (SocketProtocol.looksLikeTransfer(record)) throw new IOException("Header TRANSFER không hợp lệ");
                    continue;
                }
                switch (message.type()) {
                    case "METRICS" -> publishEvent(run, new Event(
                            "Nhận",
                            channel.peer() + " · " + message.metrics().interfaceId(),
                            record.length + 1,
                            message.metrics()));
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

    /**
     * Đọc một dòng JSON hoàn chỉnh từ kênh.
     *
     * <p>Không đặt {@code Socket.setSoTimeout()} cố định vì kết nối TCP ở trạng thái rỗi (idle, giữa
     * các lần gửi METRICS hoặc chờ lệnh đo) cần được phép chờ vô hạn ở byte đầu tiên ({@code first}).
     * Chỉ khi đã nhận byte đầu của header ({@code first != -1}), watchdog 10 giây mới được bật để bắt
     * buộc phần còn lại của dòng phải kết thúc bằng {@code '\n'}, tránh treo luồng do header gửi dở dang.
     */
    private byte[] readLine(Channel channel) throws IOException {
        // Chờ vô hạn ở byte đầu tiên: -1 nghĩa là đầu dây bên kia đã đóng kết nối bình thường (EOF).
        int first = channel.input.read();
        if (first == -1) return null;
        // Đã có byte mở đầu dòng -> bật giới hạn 10 giây để đọc nốt tới '\n', xong thì hủy ngay trong finally.
        ScheduledFuture<?> deadline = deadline(channel, 10);
        try {
            return SocketProtocol.readLine(channel.input, first);
        } finally {
            cancel(deadline);
        }
    }

    /** Tiếp nhận đủ {@code payloadBytes} byte nhị phân của gói {@code TRANSFER}, đo thời gian và gửi {@code ACK}. */
    private void receiveTransfer(Channel channel, SocketProtocol.Message message, long run) throws IOException {
        ScheduledFuture<?> deadline = deadline(channel, OPERATION_TIMEOUT_SECONDS);
        long start = System.nanoTime();
        try {
            byte[] block = new byte[IO_BUFFER_BYTES];
            long remaining = message.payloadBytes();
            while (remaining > 0) {
                // TCP là luồng byte liên tục (không có ranh giới gói tin): luôn giới hạn độ dài đọc bằng
                // Math.min(block.length, remaining) để chỉ đọc ĐÚNG payloadBytes byte nhị phân, tuyệt đối
                // không đọc lấn sang byte đầu của dòng JSON tiếp theo nằm ngay phía sau trong BufferedInputStream.
                int count = channel.input.read(block, 0, (int) Math.min(block.length, remaining));
                if (count == -1) throw new EOFException("Khối dữ liệu chưa đủ số byte khai báo");
                remaining -= count;
            }
            // Dùng Math.max(1, ...) để tránh chia cho 0 khi tính MB/s trên loopback siêu nhanh.
            long elapsed = Math.max(1, System.nanoTime() - start);
            writeReply(channel, SocketProtocol.ack(message.id(), message.payloadBytes(), elapsed));
            publishEvent(run, new Event(
                    "Nhận khối",
                    channel.peer(),
                    message.payloadBytes(),
                    null,
                    result(message.id(), message.payloadBytes(), elapsed, -1),
                    System.currentTimeMillis()));
        } finally {
            cancel(deadline);
        }
    }

    /** Ghi và flush một bản tin điều khiển với giới hạn thời gian 5 giây. */
    private void writeReply(Channel channel, byte[] record) throws IOException {
        ScheduledFuture<?> deadline = deadline(channel, 5);
        try {
            channel.output.write(record);
            channel.output.flush();
        } finally {
            cancel(deadline);
        }
    }

    /** Kiểm tra phía client hiện có đang giữ kết nối mở tới server hay không. */
    public synchronized boolean isConnected() {
        return !closed && agent != null && !agent.socket.isClosed();
    }

    /** Kiểm tra hiện có phép đo truyền khối dữ liệu đang chạy trên kết nối client hay không. */
    public synchronized boolean isMeasuring() {
        return agent != null && agent.measuring;
    }

    /**
     * Gửi bất đồng bộ một mẫu băng thông {@link BandwidthSample} sang server.
     *
     * <p>Mẫu dữ liệu sẽ bị bỏ qua nếu kênh đang bận ghi hoặc đang đo khối dữ liệu nhằm tránh dồn
     * ứ hàng đợi công việc không giới hạn.
     *
     * @param sample mẫu băng thông đo được từ card mạng
     */
    public synchronized void send(BandwidthSample sample) {
        Objects.requireNonNull(sample);
        if (!isConnected() || agent.busy) return;
        Metrics metrics = new Metrics("METRICS", 1, sample.timestampMillis(), sample.interfaceId(),
                sample.recvBytesPerSec(), sample.sentBytesPerSec());
        byte[] record = SocketProtocol.metrics(metrics);
        Channel channel = agent;
        long run = generation;
        channel.busy = true;
        executor.execute(() -> {
            ScheduledFuture<?> deadline = deadline(channel, 5);
            try {
                channel.output.write(record);
                channel.output.flush();
                publishEvent(run, new Event("Gửi", channel.peer() + " · " + metrics.interfaceId(), record.length, metrics));
            } catch (IOException error) {
                fail(channel, run, error);
            } finally {
                cancel(deadline);
                synchronized (this) {
                    channel.busy = false;
                }
            }
        });
    }

    /**
     * Khởi chạy phép đo bất đồng bộ RTT ({@code PING/PONG}) và tốc độ tải lên ({@code TRANSFER/ACK}).
     *
     * <p>Cả RTT và goodput đều dùng đồng hồ đơn điệu {@link System#nanoTime()} ở phía client.
     *
     * @param payloadBytes kích thước khối dữ liệu cần gửi (từ 1 đến {@value #MAX_TRANSFER_BYTES} byte)
     * @return {@code true} nếu đã nhận lệnh đo; {@code false} nếu chưa kết nối hoặc kênh đang bận
     */
    public synchronized boolean measure(long payloadBytes) {
        if (payloadBytes < 1 || payloadBytes > MAX_TRANSFER_BYTES) {
            throw new IllegalArgumentException("Khối dữ liệu phải từ 1 đến " + MAX_TRANSFER_BYTES + " byte");
        }
        if (!isConnected() || agent.busy) return false;
        Channel channel = agent;
        long run = generation;
        channel.busy = true;
        channel.measuring = true;
        executor.execute(() -> measure(channel, run, payloadBytes));
        return true;
    }

    /** Thực thi tuần tự hai pha đo trên luồng nền: PING/PONG đo RTT, sau đó TRANSFER nhị phân + ACK. */
    private void measure(Channel channel, long run, long payloadBytes) {
        ScheduledFuture<?> deadline = deadline(channel, OPERATION_TIMEOUT_SECONDS);
        String id = UUID.randomUUID().toString();
        TransferResult completed = null;
        try {
            // Pha 1 (đo RTT): dùng đồng hồ đơn điệu System.nanoTime() (không bị ảnh hưởng nếu giờ hệ thống nhảy).
            // Đăng ký Future vào channel.pending TRƯỚC khi gửi PING để tránh race condition khi PONG về quá nhanh.
            CompletableFuture<SocketProtocol.Message> pong = new CompletableFuture<>();
            channel.pending.put(id, pong);
            long pingStart = System.nanoTime();
            writeReply(channel, SocketProtocol.ping(id));
            SocketProtocol.Message response = pong.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!"PONG".equals(response.type())) throw new IOException("Phản hồi PING không hợp lệ");
            double rtt = (System.nanoTime() - pingStart) / 1_000_000.0;

            // Pha 2 (đo goodput MB/s): đăng ký Future chờ ACK trước, gửi header TRANSFER rồi stream đúng payloadBytes
            // byte từ mảng TRANSFER_BLOCK cố định. Bấm giờ từ lúc bắt đầu ghi payload đến khi nhận được ACK xác nhận
            // server đã đọc đủ toàn bộ khối dữ liệu.
            CompletableFuture<SocketProtocol.Message> ack = new CompletableFuture<>();
            channel.pending.put(id, ack);
            writeReply(channel, SocketProtocol.transfer(id, payloadBytes));
            long remaining = payloadBytes;
            long start = System.nanoTime();
            while (remaining > 0) {
                int count = (int) Math.min(TRANSFER_BLOCK.length, remaining);
                channel.output.write(TRANSFER_BLOCK, 0, count);
                remaining -= count;
            }
            channel.output.flush();
            response = ack.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            long elapsed = Math.max(1, System.nanoTime() - start);
            if (!"ACK".equals(response.type()) || response.payloadBytes() != payloadBytes) {
                throw new IOException("ACK không khớp khối đã gửi");
            }
            completed = result(id, payloadBytes, elapsed, rtt);
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            fail(channel, run, error);
        } finally {
            channel.pending.remove(id);
            cancel(deadline);
            synchronized (this) {
                channel.measuring = false;
                channel.busy = false;
            }
        }
        if (completed != null) {
            publishEvent(run, new Event("Đo truyền", channel.peer(), payloadBytes,
                    null, completed, System.currentTimeMillis()));
        }
    }

    /**
     * Tính tốc độ goodput theo đơn vị MB/s thập phân (10^6 byte/giây):
     * {@code (bytes / 1_000_000.0) / (nanos / 1_000_000_000.0) == bytes * 1000.0 / nanos}.
     */
    private static TransferResult result(String id, long bytes, long nanos, double rtt) {
        return new TransferResult(id, bytes, nanos, bytes * 1000.0 / nanos, rtt);
    }

    /** Đóng kênh lỗi, xóa liên kết client nếu đang giữ và thông báo mất kết nối cho thế hệ {@code run}. */
    private void fail(Channel channel, long run, Exception error) {
        closeQuietly(channel);
        synchronized (this) {
            if (agent == channel) agent = null;
            publishStatus(run, "Mất kết nối: " + error.getMessage());
            publishEvent(run, new Event("Lỗi truyền", channel.peer() + " · " + error.getMessage(), 0, null));
        }
    }

    /** Kiểm tra dịch vụ chưa đóng và {@code run} vẫn là thế hệ hiện hành. */
    private synchronized boolean isCurrent(long run) { return !closed && generation == run; }

    private synchronized void publishStatus(long run, String message) {
        if (isCurrent(run)) notifyStatus(message);
    }

    private synchronized void publishEvent(long run, Event event) {
        if (!isCurrent(run)) return;
        try {
            log.accept(event);
        } catch (RuntimeException error) {
            LOGGER.log(Level.WARNING, "Không thể chuyển sự kiện Socket tới listener", error);
        }
    }

    private void notifyStatus(String message) {
        try {
            status.accept(message);
        } catch (RuntimeException error) {
            LOGGER.log(Level.WARNING, "Không thể chuyển trạng thái Socket tới listener", error);
        }
    }

    /**
     * Watchdog giới hạn thời gian cho các thao tác I/O socket đang chặn (read/write).
     *
     * <p>Java blocking {@link Socket} không tự ngắt khi gọi {@code Thread.interrupt()}, nên watchdog sẽ
     * gọi {@link #closeQuietly(Closeable)} để đóng socket khi quá hạn — buộc lệnh I/O đang treo ném
     * {@link IOException} và đánh thức mọi Future đang chờ trong {@code channel.pending}.
     * Dùng chung khóa {@code synchronized} của {@code SocketService} để {@link #close()} không tắt
     * executor {@code deadlines} cùng lúc có deadline mới được đặt lịch.
     */
    private synchronized ScheduledFuture<?> deadline(Channel channel, int seconds) {
        if (closed) {
            closeQuietly(channel);
            return null;
        }
        return deadlines.schedule(() -> closeQuietly(channel), seconds, TimeUnit.SECONDS);
    }

    private static void cancel(ScheduledFuture<?> deadline) {
        if (deadline != null) deadline.cancel(false);
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("SocketService đã đóng");
    }

    /**
     * Dừng toàn bộ server, kết nối client đang chạy và tăng bộ đếm thế hệ để vô hiệu hóa mọi luồng cũ.
     */
    public synchronized void stop() {
        generation++;
        closeQuietly(server);
        server = null;
        closeQuietly(connecting);
        connecting = null;
        closeQuietly(agent);
        agent = null;
        for (Channel client : clients) {
            closeQuietly(client);
        }
        clients.clear();
        if (!closed) notifyStatus("Đã ngắt kết nối");
    }

    private static void closeQuietly(Closeable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (IOException ignored) { }
    }

    /** Dừng mọi kết nối và giải phóng các thread pool của dịch vụ. */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        stop();
        executor.shutdownNow();
        deadlines.shutdownNow();
    }
}
