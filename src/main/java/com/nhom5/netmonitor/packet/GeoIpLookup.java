package com.nhom5.netmonitor.packet;

import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.model.CountryResponse;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bộ tra cứu quốc gia / vùng mạng của địa chỉ IP hoàn toàn offline trong luồng phân tích gói tin.
 * <p>
 * Vai trò trong luồng bắt & phân tích: được {@link ProtocolAnalyzer} gọi để gắn nhãn quốc gia cho
 * IP đích của mỗi {@link CapturedPacket}, phục vụ bảng thống kê Top IP đích của {@link PacketStatsTracker}:
 * <ul>
 *   <li>Tự nhận diện địa chỉ mạng cục bộ/đặc biệt (Loopback, LAN RFC1918, Link-Local, Multicast).</li>
 *   <li>Ưu tiên tra cứu từ tệp cơ sở dữ liệu MaxMind {@code GeoLite2-Country.mmdb} thông qua thư viện {@code geoip2}.</li>
 *   <li>Dùng bảng CIDR offline dự phòng cho các dải IP phổ biến khi chưa nạp tệp {@code .mmdb}.</li>
 *   <li>Lưu kết quả vào bộ đệm {@link ConcurrentHashMap} để tránh tra cứu lặp lại trên luồng bắt gói tốc độ cao.</li>
 * </ul>
 */
public final class GeoIpLookup implements AutoCloseable {
    /** Bản ghi một dải CIDR IPv4 (địa chỉ mạng + mặt nạ bit) ánh xạ sang nhãn quốc gia/ISP. */
    private record CidrCountry(int network, int mask, String label) {
        boolean matches(int ipv4) {
            // Che các bit host bằng mask rồi so sánh với địa chỉ mạng gốc.
            return (ipv4 & mask) == network;
        }
    }

    // Bảng dự phòng offline các dải IP nổi tiếng (dùng khi chưa có file GeoLite2-Country.mmdb).
    private static final List<CidrCountry> FALLBACK_RANGES = List.of(
            cidr("1.1.1.0", 24, "AU / Cloudflare DNS"),
            cidr("1.0.0.0", 24, "AU / Cloudflare DNS"),
            cidr("8.8.8.0", 24, "US (Google DNS)"),
            cidr("8.8.4.0", 24, "US (Google DNS)"),
            cidr("9.9.9.0", 24, "US (Quad9 DNS)"),
            cidr("142.250.0.0", 15, "US (Google)"),
            cidr("172.217.0.0", 16, "US (Google)"),
            cidr("216.58.192.0", 19, "US (Google)"),
            cidr("104.16.0.0", 12, "US (Cloudflare)"),
            cidr("172.64.0.0", 13, "US (Cloudflare)"),
            cidr("13.64.0.0", 11, "US (Microsoft Azure)"),
            cidr("20.0.0.0", 8, "US (Microsoft)"),
            cidr("40.64.0.0", 10, "US (Microsoft)"),
            cidr("52.0.0.0", 8, "US (AWS / Microsoft)"),
            cidr("54.0.0.0", 8, "US (Amazon AWS)"),
            cidr("140.82.112.0", 20, "US (GitHub)"),
            cidr("185.199.108.0", 22, "US (GitHub)"),
            cidr("157.240.0.0", 16, "US (Meta / Facebook)"),
            cidr("31.13.64.0", 18, "IE / Meta"),
            cidr("151.101.0.0", 16, "US (Fastly CDN)"),
            cidr("14.160.0.0", 11, "VN (VNPT)"),
            cidr("14.224.0.0", 11, "VN (VNPT)"),
            cidr("27.64.0.0", 12, "VN (Viettel)"),
            cidr("42.112.0.0", 13, "VN (FPT Telecom)"),
            cidr("113.160.0.0", 11, "VN (VNPT)"),
            cidr("115.72.0.0", 13, "VN (Viettel)"),
            cidr("118.68.0.0", 14, "VN (FPT Telecom)"),
            cidr("123.16.0.0", 12, "VN (VNPT)"),
            cidr("171.224.0.0", 11, "VN (Viettel)"),
            cidr("203.162.0.0", 16, "VN (VNPT)"),
            cidr("210.245.0.0", 16, "VN (FPT Telecom)")
    );

    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
    private DatabaseReader reader;
    private Path loadedDatabasePath;

    /** Khởi tạo bộ tra cứu và tự động nạp tệp {@code data/GeoLite2-Country.mmdb} nếu có sẵn trong dự án. */
    public GeoIpLookup() {
        Path defaultFile = Path.of("data", "GeoLite2-Country.mmdb");
        if (Files.isRegularFile(defaultFile)) {
            try {
                loadDatabase(defaultFile);
            } catch (IOException ignored) {
                // Nếu tệp mặc định bị lỗi hoặc không đọc được, vẫn hoạt động bình thường bằng bảng CIDR dự phòng.
            }
        }
    }

    /**
     * Nạp cơ sở dữ liệu MaxMind {@code GeoLite2-Country.mmdb} từ đường dẫn chỉ định.
     * Nếu đã có reader cũ đang mở thì đóng an toàn và xóa cache cũ để tra cứu theo dữ liệu mới.
     *
     * @param mmdbPath đường dẫn tới tệp {@code .mmdb}
     * @throws IOException nếu tệp không tồn tại hoặc không phải định dạng MMDB hợp lệ
     */
    public synchronized void loadDatabase(Path mmdbPath) throws IOException {
        if (mmdbPath == null || !Files.isRegularFile(mmdbPath)) {
            throw new IOException("Không tìm thấy tệp GeoLite2 (.mmdb): " + mmdbPath);
        }
        DatabaseReader next = new DatabaseReader.Builder(mmdbPath.toFile()).build();
        DatabaseReader previous = this.reader;
        this.reader = next;
        this.loadedDatabasePath = mmdbPath.toAbsolutePath();
        cache.clear();
        closeQuietly(previous);
    }

    /** Kiểm tra hiện tại đã nạp tệp cơ sở dữ liệu GeoLite2 {@code .mmdb} hay chưa. */
    public synchronized boolean hasMmdbDatabase() {
        return reader != null;
    }

    /** Trả về chuỗi mô tả trạng thái nguồn dữ liệu GeoIP hiện tại để hiển thị trên giao diện. */
    public synchronized String statusText() {
        return reader != null
                ? "GeoLite2 MMDB: " + loadedDatabasePath.getFileName()
                : "Offline dự phòng (chưa nạp GeoLite2-Country.mmdb)";
    }

    /**
     * Tra cứu tên quốc gia hoặc vùng mạng cho một địa chỉ IP.
     * Kết quả được lưu đệm theo chuỗi IP để đảm bảo tốc độ khi phân tích nhiều gói tin.
     *
     * @param ip chuỗi địa chỉ IPv4/IPv6 cần tra cứu
     * @return nhãn quốc gia/vùng mạng (ví dụ: {@code "VN (Vietnam)"}, {@code "LAN (Mạng nội bộ)"}, {@code "Không rõ"})
     */
    public String lookupCountry(String ip) {
        if (ip == null || ip.isBlank() || "*".equals(ip.trim())) {
            return "Không rõ";
        }
        String key = ip.trim();
        return cache.computeIfAbsent(key, this::resolveCountry);
    }

    /**
     * Thực hiện tra cứu thực tế khi IP chưa có trong cache theo thứ tự ưu tiên:
     * địa chỉ cục bộ/đặc biệt -> MaxMind MMDB -> bảng CIDR offline dự phòng.
     */
    private String resolveCountry(String ip) {
        try {
            InetAddress address = InetAddress.getByName(ip);
            // Phân loại nhanh các dải địa chỉ đặc biệt không cần tra cứu GeoIP bên ngoài.
            if (address.isLoopbackAddress()) return "Localhost (Loopback)";
            if (address.isSiteLocalAddress()) return "LAN (Mạng nội bộ)";
            if (address.isLinkLocalAddress()) return "Link-Local";
            if (address.isMulticastAddress()) return "Multicast";

            // Lấy tham chiếu reader trong synchronized ngắn để không giữ lock khi đọc MMDB.
            DatabaseReader currentReader;
            synchronized (this) {
                currentReader = this.reader;
            }
            if (currentReader != null) {
                String mmdbCountry = lookupInMmdb(currentReader, address);
                if (mmdbCountry != null) {
                    return mmdbCountry;
                }
            }

            // Fallback sang bảng CIDR IPv4 offline khi chưa có MMDB hoặc IP không nằm trong MMDB.
            if (address instanceof Inet4Address ipv4) {
                int bits = toInt(ipv4.getAddress());
                for (CidrCountry entry : FALLBACK_RANGES) {
                    if (entry.matches(bits)) {
                        return entry.label();
                    }
                }
            }
            return "Internet (Chưa có MMDB)";
        } catch (Exception ignored) {
            return "Không rõ";
        }
    }

    /** Tra cứu quốc gia từ {@link DatabaseReader}; trả về {@code null} nếu không tìm thấy hoặc lỗi đọc. */
    private static String lookupInMmdb(DatabaseReader currentReader, InetAddress address) {
        try {
            CountryResponse response = currentReader.country(address);
            if (response != null && response.getCountry() != null) {
                String code = response.getCountry().getIsoCode();
                String name = response.getCountry().getName();
                if (code != null && name != null) {
                    return code + " (" + name + ")";
                }
                if (name != null) return name;
                if (code != null) return code;
            }
        } catch (Exception ignored) {
            // Địa chỉ không có trong MMDB (ví dụ IP đặc biệt mới) -> cho phép rơi xuống bảng dự phòng.
        }
        return null;
    }

    /** Tạo một mục {@link CidrCountry} từ địa chỉ IP cơ sở và độ dài prefix (0..32). */
    private static CidrCountry cidr(String ip, int prefixLen, String label) {
        try {
            int bits = toInt(InetAddress.getByName(ip).getAddress());
            // Dịch trái (32 - prefixLen) bit để tạo mặt nạ mạng; prefixLen == 0 có mask = 0.
            int mask = prefixLen == 0 ? 0 : (0xFFFFFFFF << (32 - prefixLen));
            return new CidrCountry(bits & mask, mask, label);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Chuyển mảng 4 byte IPv4 (big-endian) thành số nguyên 32-bit không dấu ghép bit. */
    private static int toInt(byte[] b) {
        return ((b[0] & 0xFF) << 24)
                | ((b[1] & 0xFF) << 16)
                | ((b[2] & 0xFF) << 8)
                | (b[3] & 0xFF);
    }

    private static void closeQuietly(DatabaseReader dbReader) {
        if (dbReader != null) {
            try {
                dbReader.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Đóng tệp cơ sở dữ liệu GeoLite2 (nếu đang mở) và xóa bộ đệm tra cứu. */
    @Override
    public synchronized void close() {
        closeQuietly(reader);
        reader = null;
        loadedDatabasePath = null;
        cache.clear();
    }
}
