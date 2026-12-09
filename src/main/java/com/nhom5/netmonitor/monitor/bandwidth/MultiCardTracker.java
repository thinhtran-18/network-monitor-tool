package com.nhom5.netmonitor.monitor.bandwidth;

import com.nhom5.netmonitor.core.BandwidthSample;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Quản lý theo dõi nhiều card mạng cùng lúc, mỗi card sở hữu một {@link BandwidthHistory} riêng.
 *
 * <p>Hỗ trợ chọn/bỏ chọn card khi đang chạy. Khi đổi tập card, lịch sử của các card
 * bị bỏ chọn vẫn được giữ lại (để người dùng xem lại) cho đến khi gọi {@link #clearAll()}.
 *
 * <p>Thread-safe: các thao tác đều được đồng bộ hóa ({@code synchronized}), an toàn khi
 * ghi từ thread nền và đọc từ EDT.
 *
 * <p>Sản phẩm tuần 3 — Nguyễn Quang Huy.
 */
public final class MultiCardTracker {

    private final int maxSamplesPerCard;
    // Dùng LinkedHashMap để giữ nguyên thứ tự các card xuất hiện lần đầu
    private final Map<String, BandwidthHistory> histories = new LinkedHashMap<>();

    /** Khởi tạo tracker với giới hạn mặc định 900 mẫu cho mỗi card. */
    public MultiCardTracker() {
        this(900);
    }

    /**
     * Khởi tạo tracker với số mẫu tối đa chỉ định cho từng card.
     *
     * @param maxSamplesPerCard số mẫu tối đa giữ cho mỗi card (>= 10)
     */
    public MultiCardTracker(int maxSamplesPerCard) {
        this.maxSamplesPerCard = maxSamplesPerCard;
    }

    /**
     * Ghi nhận một mẫu băng thông mới vào lịch sử của card tương ứng.
     * Nếu card chưa có lịch sử thì tự động tạo mới {@link BandwidthHistory}.
     *
     * @param sample mẫu băng thông cần lưu
     */
    public synchronized void accept(BandwidthSample sample) {
        // Khởi tạo lười (lazy): chỉ tạo BandwidthHistory khi card đó có mẫu đầu tiên gửi về
        histories.computeIfAbsent(sample.interfaceId(), id -> new BandwidthHistory(maxSamplesPerCard))
                .add(sample);
    }

    /**
     * Lấy lịch sử của một card cụ thể, hoặc {@code null} nếu card đó chưa từng có mẫu nào.
     *
     * @param interfaceId mã card cần tra cứu
     * @return đối tượng {@link BandwidthHistory} tương ứng hoặc {@code null}
     */
    public synchronized BandwidthHistory getHistory(String interfaceId) {
        return histories.get(interfaceId);
    }

    /**
     * Trả về tập hợp bất biến mã của tất cả các card đã từng có mẫu.
     *
     * @return tập mã card đang có trong tracker
     */
    public synchronized Set<String> trackedCards() {
        // Trả về bản sao bất biến để bên gọi (ví dụ UI trên EDT) duyệt an toàn, không bị ConcurrentModificationException
        return Set.copyOf(histories.keySet());
    }

    /**
     * Xóa sạch mẫu và thống kê của một card (vẫn giữ entry trong map).
     *
     * @param interfaceId mã card cần xóa lịch sử
     */
    public synchronized void clear(String interfaceId) {
        BandwidthHistory h = histories.get(interfaceId);
        if (h != null) h.clear();
    }

    /** Xóa toàn bộ lịch sử của tất cả các card khỏi tracker. */
    public synchronized void clearAll() {
        histories.clear();
    }

    /**
     * Đếm số card đang được theo dõi (đã có ít nhất 1 mẫu được ghi nhận).
     *
     * @return số lượng card trong tracker
     */
    public synchronized int cardCount() {
        return histories.size();
    }
}

