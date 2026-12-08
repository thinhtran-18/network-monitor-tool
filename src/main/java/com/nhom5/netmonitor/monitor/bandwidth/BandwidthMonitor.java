package com.nhom5.netmonitor.monitor.bandwidth;

import com.nhom5.netmonitor.core.BandwidthListener;
import com.nhom5.netmonitor.core.BandwidthSample;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Supplier;
import oshi.SystemInfo;
import oshi.hardware.NetworkIF;

/**
 * Bộ giám sát băng thông chạy định kỳ trên một daemon thread nền.
 *
 * <p>Mỗi chu kỳ, lớp này đọc số liệu byte gửi/nhận của các card mạng được chọn thông qua OSHI,
 * tính tốc độ tức thời, % băng thông sử dụng và phát {@link BandwidthSample} tới các {@link BandwidthListener}.
 *
 * <p>Lưu ý: mọi callback tới listener đều chạy trên thread nền; giao diện Swing cần tự chuyển về EDT.
 */
public final class BandwidthMonitor {

    /**
     * Thông tin tối thiểu của một card mạng để hiển thị cho người dùng lựa chọn.
     *
     * @param id              mã card trong hệ thống
     * @param displayName     tên hiển thị dễ đọc của card
     * @param speedBitsPerSec tốc độ danh định (bit/giây)
     */
    public record InterfaceInfo(String id, String displayName, long speedBitsPerSec) {
        @Override
        public String toString() {
            return displayName + " [" + id + "]";
        }
    }

    /** Mốc đo trước đó của một card (dùng để tính chênh lệch byte và thời gian ở chu kỳ tiếp theo). */
    record Baseline(long recv, long sent, long nanoTime) {
    }

    private final Supplier<List<NetworkIF>> interfaceProvider;
    private final long intervalMillis;
    private final List<BandwidthListener> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> selected = new CopyOnWriteArraySet<>();
    private volatile Thread worker;

    /** Khởi tạo monitor với chu kỳ mặc định 1000 ms (1 giây). */
    public BandwidthMonitor() {
        this(1000);
    }

    /**
     * Khởi tạo monitor sử dụng danh sách card thật từ OSHI với chu kỳ chỉ định.
     *
     * @param intervalMillis chu kỳ lấy mẫu tính bằng mili-giây (tối thiểu 100 ms)
     */
    public BandwidthMonitor(long intervalMillis) {
        this(new SystemInfo().getHardware()::getNetworkIFs, intervalMillis);
    }

    /**
     * Constructor nội bộ (package-private) cho phép truyền nguồn cung cấp {@link NetworkIF} giả lập khi test.
     */
    BandwidthMonitor(Supplier<List<NetworkIF>> interfaceProvider, long intervalMillis) {
        this.interfaceProvider = Objects.requireNonNull(interfaceProvider, "interfaceProvider");
        if (intervalMillis < 100) {
            throw new IllegalArgumentException("intervalMillis phải >= 100");
        }
        this.intervalMillis = intervalMillis;
    }

    /**
     * Liệt kê tất cả card mạng hiện có trên hệ thống.
     *
     * @return danh sách thông tin cơ bản của từng card
     */
    public List<InterfaceInfo> listInterfaces() {
        List<InterfaceInfo> result = new ArrayList<>();
        for (NetworkIF nif : interfaceProvider.get()) {
            result.add(new InterfaceInfo(nif.getName(), nif.getDisplayName(), nif.getSpeed()));
        }
        return result;
    }

    /**
     * Cập nhật tập card mạng cần theo dõi (an toàn khi gọi lúc monitor đang chạy).
     * Các card bị bỏ chọn sẽ tự động bị xóa mốc baseline ở lần lấy mẫu kế tiếp.
     *
     * @param interfaceIds tập mã card cần theo dõi
     */
    public void selectInterfaces(Set<String> interfaceIds) {
        Objects.requireNonNull(interfaceIds, "interfaceIds");
        selected.retainAll(interfaceIds);
        selected.addAll(interfaceIds);
    }

    /** Đăng ký listener nhận mẫu băng thông và thông báo lỗi. */
    public void addListener(BandwidthListener listener) {
        listeners.add(listener);
    }

    /** Hủy đăng ký listener đã thêm trước đó. */
    public void removeListener(BandwidthListener listener) {
        listeners.remove(listener);
    }

    /**
     * Bắt đầu vòng lặp lấy mẫu trên một daemon thread mới nếu chưa chạy.
     * Đặt daemon = true để thread không cản trở ứng dụng thoát khi đóng cửa sổ chính.
     */
    public synchronized void start() {
        if (worker != null) {
            return;
        }
        Thread t = new Thread(this::runLoop, "bandwidth-monitor");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    /**
     * Yêu cầu dừng thread lấy mẫu và chờ tối đa 3 chu kỳ để thread kết thúc gọn gàng.
     * Không đặt {@code worker = null} ngay tại đây; thread worker tự dọn trong khối {@code finally}.
     */
    public void stop() {
        Thread t;
        synchronized (this) {
            t = worker;
            if (t == null) return;
            t.interrupt();
        }
        if (t == Thread.currentThread()) return;
        try {
            t.join(intervalMillis * 3);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Vòng lặp chính chạy trên thread nền cho tới khi bị ngắt ({@link Thread#interrupt()}).
     */
    private void runLoop() {
        Thread self = Thread.currentThread();
        // Mỗi phiên chạy giữ map baseline riêng để không tính gộp khoảng thời gian monitor đã dừng
        Map<String, Baseline> baselines = new HashMap<>();
        try {
            while (!self.isInterrupted()) {
                try {
                    sampleOnce(baselines);
                    Thread.sleep(intervalMillis);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    // Báo lỗi không mong muốn ở cấp vòng lặp nhưng vẫn tiếp tục chu kỳ sau
                    notifyError(null, e);
                    try {
                        Thread.sleep(intervalMillis);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }
        } finally {
            // Chỉ xóa tham chiếu worker nếu đúng là thread hiện tại để tránh ghi đè worker mới
            synchronized (this) {
                if (worker == self) worker = null;
            }
        }
    }

    /** Điểm gọi package-private phục vụ unit test gọi lấy mẫu trực tiếp không cần tạo thread. */
    void sampleOnceForTest(Map<String, Baseline> baselines) {
        sampleOnce(baselines);
    }

    /**
     * Thực hiện một lượt lấy mẫu cho toàn bộ các card mạng đang được chọn.
     *
     * @param baselines bảng lưu mốc đo liền trước theo từng mã card
     */
    private void sampleOnce(Map<String, Baseline> baselines) {
        List<NetworkIF> all = interfaceProvider.get();
        Set<String> present = new HashSet<>();
        for (NetworkIF nif : all) {
            String id = nif.getName();
            present.add(id);
            if (!selected.contains(id)) {
                baselines.remove(id);
                continue;
            }
            // Gọi OSHI updateAttributes() để làm mới bộ đếm từ hệ điều hành
            if (!nif.updateAttributes()) {
                // Nếu đọc thất bại, xóa mốc cũ để khi khôi phục không bị vọt tốc độ (spike)
                baselines.remove(id);
                notifyError(id, new IllegalStateException("Không đọc được số liệu card mạng"));
                continue;
            }
            long recv = nif.getBytesRecv();
            long sent = nif.getBytesSent();
            // Dùng System.nanoTime() (đồng hồ đơn điệu) để không bị sai lệch nếu giờ hệ thống thay đổi
            long now = System.nanoTime();
            Baseline prev = baselines.put(id, new Baseline(recv, sent, now));
            if (prev == null) {
                // Mẫu đầu tiên chỉ lưu mốc baseline, chưa đủ 2 điểm để tính tốc độ
                continue;
            }
            long elapsedMillis = (now - prev.nanoTime()) / 1_000_000L;
            double recvRate = BandwidthCalculator.bytesPerSecond(prev.recv(), recv, elapsedMillis);
            double sentRate = BandwidthCalculator.bytesPerSecond(prev.sent(), sent, elapsedMillis);
            if (recvRate < 0 || sentRate < 0) {
                // Bỏ qua mẫu nếu counter bị reset hoặc thời gian đo bằng 0; mốc mới đã được lưu ở trên
                continue;
            }
            long speed = nif.getSpeed();
            BandwidthSample sample = new BandwidthSample(id, nif.getDisplayName(), System.currentTimeMillis(),
                    recv, sent, recvRate, sentRate, speed,
                    BandwidthCalculator.usagePercent(recvRate, sentRate, speed),
                    new BandwidthSample.AdapterStats(String.join(", ", nif.getIPv4addr()), nif.getMacaddr(),
                            nif.getPacketsSent(), nif.getPacketsRecv(), nif.getOutErrors(), nif.getInErrors()));
            for (BandwidthListener l : listeners) {
                l.onBandwidthSample(sample);
            }
        }
        // Kiểm tra các card đang chọn nhưng không còn xuất hiện trong danh sách phần cứng
        for (String id : selected) {
            if (!present.contains(id)) {
                baselines.remove(id);
                notifyError(id, new IllegalStateException("Card mạng đã ngắt hoặc không tồn tại"));
            }
        }
        // Dọn sạch mốc của các card đã biến mất khỏi hệ thống
        baselines.keySet().retainAll(present);
    }

    /** Gửi thông báo lỗi tới tất cả listener đã đăng ký. */
    private void notifyError(String id, Throwable error) {
        for (BandwidthListener l : listeners) {
            l.onBandwidthError(id, error);
        }
    }
}

