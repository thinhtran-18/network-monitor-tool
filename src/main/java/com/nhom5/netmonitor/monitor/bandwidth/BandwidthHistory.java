package com.nhom5.netmonitor.monitor.bandwidth;

import com.nhom5.netmonitor.core.BandwidthSample;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Lưu lịch sử các mẫu băng thông trong bộ nhớ theo cơ chế bộ đệm vòng (ring buffer giới hạn số mẫu)
 * và tính toán các chỉ số thống kê (trung bình, lớn nhất, nhỏ nhất, tổng byte) cho biểu đồ và bảng số liệu.
 *
 * <p>Thread-safe: các phương thức đều được đồng bộ hóa ({@code synchronized}), có thể gọi
 * {@link #add(BandwidthSample)} từ thread nền và đọc thống kê từ EDT của Swing.
 *
 * <p>Sản phẩm tuần 3 — Nguyễn Quang Huy.
 */
public final class BandwidthHistory {

    /**
     * Kết quả thống kê bất biến cho toàn phiên hoặc một cửa sổ thời gian.
     *
     * @param sampleCount        số lượng mẫu đã thống kê
     * @param totalBytesRecv     tổng số byte nhận cộng dồn
     * @param totalBytesSent     tổng số byte gửi cộng dồn
     * @param avgRecvBytesPerSec tốc độ nhận trung bình (byte/giây)
     * @param avgSentBytesPerSec tốc độ gửi trung bình (byte/giây)
     * @param maxRecvBytesPerSec tốc độ nhận cao nhất (byte/giây)
     * @param maxSentBytesPerSec tốc độ gửi cao nhất (byte/giây)
     * @param minRecvBytesPerSec tốc độ nhận thấp nhất (byte/giây)
     * @param minSentBytesPerSec tốc độ gửi thấp nhất (byte/giây)
     * @param firstTimestamp     mốc thời gian của mẫu đầu tiên (epoch millis)
     * @param lastTimestamp      mốc thời gian của mẫu cuối cùng (epoch millis)
     * @param durationMillis     khoảng thời gian đo từ mẫu đầu đến mẫu cuối (mili-giây)
     */
    public record Stats(
            long sampleCount,
            long totalBytesRecv,
            long totalBytesSent,
            double avgRecvBytesPerSec,
            double avgSentBytesPerSec,
            double maxRecvBytesPerSec,
            double maxSentBytesPerSec,
            double minRecvBytesPerSec,
            double minSentBytesPerSec,
            long firstTimestamp,
            long lastTimestamp,
            long durationMillis) {

        /** Tính tổng tốc độ trung bình (nhận + gửi) tính theo byte/giây. */
        public double avgTotalBytesPerSec() {
            return avgRecvBytesPerSec + avgSentBytesPerSec;
        }
    }

    private final int maxSamples;
    private final Deque<BandwidthSample> samples;

    // Thống kê tích lũy toàn phiên (vẫn giữ chính xác ngay cả khi các mẫu cũ bị đẩy khỏi ring buffer)
    private long sessionSampleCount;
    private double sessionRecvSum;
    private double sessionSentSum;
    private double sessionRecvMax;
    private double sessionSentMax;
    private double sessionRecvMin = Double.MAX_VALUE;
    private double sessionSentMin = Double.MAX_VALUE;
    private long sessionTotalRecv;
    private long sessionTotalSent;
    private long sessionFirstTimestamp = -1;
    private long sessionLastTimestamp;
    private BandwidthSample lastSample;

    /** Mặc định giữ tối đa 900 mẫu (tương ứng 15 phút ở tần suất 1 mẫu/giây). */
    public BandwidthHistory() {
        this(900);
    }

    /**
     * Khởi tạo bộ lưu lịch sử với số lượng mẫu tối đa giữ cho biểu đồ.
     *
     * @param maxSamples số mẫu tối đa giữ trong bộ nhớ (>= 10)
     */
    public BandwidthHistory(int maxSamples) {
        if (maxSamples < 10) throw new IllegalArgumentException("maxSamples phải >= 10");
        this.maxSamples = maxSamples;
        this.samples = new ArrayDeque<>(maxSamples);
    }

    /**
     * Thêm một mẫu mới vào lịch sử và cập nhật thống kê toàn phiên (gọi từ thread nền).
     *
     * @param sample mẫu băng thông mới
     */
    public synchronized void add(BandwidthSample sample) {
        // Cập nhật thống kê tích lũy toàn phiên
        sessionSampleCount++;
        sessionRecvSum += sample.recvBytesPerSec();
        sessionSentSum += sample.sentBytesPerSec();
        sessionRecvMax = Math.max(sessionRecvMax, sample.recvBytesPerSec());
        sessionSentMax = Math.max(sessionSentMax, sample.sentBytesPerSec());
        sessionRecvMin = Math.min(sessionRecvMin, sample.recvBytesPerSec());
        sessionSentMin = Math.min(sessionSentMin, sample.sentBytesPerSec());
        sessionLastTimestamp = sample.timestampMillis();
        if (sessionFirstTimestamp < 0) {
            sessionFirstTimestamp = sample.timestampMillis();
        }
        // Cộng dồn delta dương giữa hai mẫu liên tiếp thay vì lấy (mẫu_cuối - mẫu_đầu):
        // nếu counter OS bị reset về 0 (do ngắt/bật lại card hoặc tràn bộ đếm), hiệu last - first sẽ bị âm
        // hoặc mất dữ liệu cũ; cộng từng bước Math.max(0, ...) giúp bảo toàn tổng byte đã đo trước lúc reset.
        if (lastSample != null) {
            sessionTotalRecv += Math.max(0, sample.totalBytesRecv() - lastSample.totalBytesRecv());
            sessionTotalSent += Math.max(0, sample.totalBytesSent() - lastSample.totalBytesSent());
        }
        lastSample = sample;
        // Ring buffer (ArrayDeque) chỉ giữ tối đa maxSamples mẫu gần nhất cho biểu đồ để cố định bộ nhớ RAM.
        // Việc loại bỏ mẫu cũ ở đầu hàng đợi (removeFirst) KHÔNG ảnh hưởng đến sessionStats() vì các biến
        // thống kê toàn phiên (session*) đã được tích lũy độc lập ở phía trên.
        if (samples.size() >= maxSamples) {
            samples.removeFirst();
        }
        samples.addLast(sample);
    }

    /**
     * Trả về bản sao danh sách toàn bộ mẫu đang giữ trong bộ đệm (an toàn để đọc trên EDT).
     *
     * @return danh sách mẫu theo thứ tự thời gian tăng dần
     */
    public synchronized List<BandwidthSample> snapshot() {
        return new ArrayList<>(samples);
    }

    /**
     * Trả về các mẫu nằm trong khoảng {@code durationMillis} gần nhất tính từ mẫu cuối cùng.
     * Thường dùng để vẽ biểu đồ theo cửa sổ thời gian (1 phút, 5 phút, 15 phút).
     *
     * @param durationMillis độ dài cửa sổ thời gian (mili-giây)
     * @return danh sách các mẫu thuộc cửa sổ thời gian yêu cầu
     */
    public synchronized List<BandwidthSample> snapshot(long durationMillis) {
        if (samples.isEmpty()) return List.of();
        // Tính mốc sàn (cutoff) lùi durationMillis từ mẫu mới nhất (thay vì dùng giờ hiện tại)
        // để cửa sổ luôn nhất quán với dữ liệu đã thu và không phụ thuộc đồng hồ khi chạy unit test.
        long cutoff = samples.getLast().timestampMillis() - durationMillis;
        List<BandwidthSample> result = new ArrayList<>();
        for (BandwidthSample s : samples) {
            // Chỉ giữ các mẫu có timestamp nằm trong [cutoff, latest]
            if (s.timestampMillis() >= cutoff) {
                result.add(s);
            }
        }
        return result;
    }

    /**
     * Lấy mẫu mới nhất vừa được thêm vào, hoặc {@code null} nếu chưa có mẫu nào.
     *
     * @return mẫu mới nhất hoặc {@code null}
     */
    public synchronized BandwidthSample latest() {
        return samples.isEmpty() ? null : samples.getLast();
    }

    /**
     * Trả về số mẫu hiện có trong ring buffer (tối đa {@code maxSamples}).
     *
     * @return số lượng mẫu đang lưu cho biểu đồ
     */
    public synchronized int size() {
        return samples.size();
    }

    /**
     * Tính thống kê tổng hợp của toàn phiên (từ mẫu đầu tiên đến mẫu mới nhất).
     *
     * @return bản ghi {@link Stats} của toàn phiên, hoặc thống kê rỗng nếu chưa có dữ liệu
     */
    public synchronized Stats sessionStats() {
        if (sessionSampleCount == 0) return emptyStats();
        return new Stats(
                sessionSampleCount,
                sessionTotalRecv,
                sessionTotalSent,
                sessionRecvSum / sessionSampleCount,
                sessionSentSum / sessionSampleCount,
                sessionRecvMax,
                sessionSentMax,
                sessionRecvMin,
                sessionSentMin,
                sessionFirstTimestamp,
                sessionLastTimestamp,
                sessionLastTimestamp - sessionFirstTimestamp);
    }

    /**
     * Tính thống kê chỉ trên các mẫu trong khoảng {@code durationMillis} gần nhất
     * (ví dụ: 1 phút hoặc 5 phút gần nhất).
     *
     * @param durationMillis độ dài cửa sổ thời gian (mili-giây)
     * @return bản ghi {@link Stats} của cửa sổ thời gian, hoặc thống kê rỗng nếu không có mẫu
     */
    public synchronized Stats windowStats(long durationMillis) {
        List<BandwidthSample> window = snapshot(durationMillis);
        if (window.isEmpty()) return emptyStats();
        double rSum = 0, sSum = 0;
        double rMax = 0, sMax = 0;
        double rMin = Double.MAX_VALUE, sMin = Double.MAX_VALUE;
        long totalRecv = 0, totalSent = 0;
        BandwidthSample first = window.get(0);
        BandwidthSample last = window.get(window.size() - 1);
        BandwidthSample prev = null;
        for (BandwidthSample s : window) {
            rSum += s.recvBytesPerSec();
            sSum += s.sentBytesPerSec();
            rMax = Math.max(rMax, s.recvBytesPerSec());
            sMax = Math.max(sMax, s.sentBytesPerSec());
            rMin = Math.min(rMin, s.recvBytesPerSec());
            sMin = Math.min(sMin, s.sentBytesPerSec());
            // Cộng dồn delta dương tương tự thống kê phiên để an toàn khi counter bị reset
            if (prev != null) {
                totalRecv += Math.max(0, s.totalBytesRecv() - prev.totalBytesRecv());
                totalSent += Math.max(0, s.totalBytesSent() - prev.totalBytesSent());
            }
            prev = s;
        }
        return new Stats(window.size(), totalRecv, totalSent,
                rSum / window.size(), sSum / window.size(),
                rMax, sMax, rMin, sMin,
                first.timestampMillis(), last.timestampMillis(),
                last.timestampMillis() - first.timestampMillis());
    }

    /** Xóa toàn bộ lịch sử mẫu và đặt lại các bộ đếm thống kê phiên (dùng khi đổi card hoặc reset). */
    public synchronized void clear() {
        samples.clear();
        sessionSampleCount = 0;
        sessionRecvSum = sessionSentSum = 0;
        sessionRecvMax = sessionSentMax = 0;
        sessionRecvMin = Double.MAX_VALUE;
        sessionSentMin = Double.MAX_VALUE;
        sessionTotalRecv = sessionTotalSent = 0;
        sessionFirstTimestamp = -1;
        sessionLastTimestamp = 0;
        lastSample = null;
    }

    /** Tạo đối tượng thống kê toàn giá trị 0 khi chưa có mẫu nào. */
    private static Stats emptyStats() {
        return new Stats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }
}

