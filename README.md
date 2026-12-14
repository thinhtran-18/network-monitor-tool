# Network Monitor Tool

> Đồ án môn **Lập trình mạng** — **Nhóm 5** (Đề tài 7: Xây dựng ứng dụng giám sát mạng trên Windows).

Ứng dụng desktop viết bằng **Java Swing** cho phép giám sát băng thông nhiều card mạng theo thời gian thực qua **OSHI**, theo dõi và lọc kết nối **TCP/UDP**, vẽ biểu đồ **JFreeChart**, thống kê và xuất **CSV**, đồng thời đo tốc độ truyền khối dữ liệu (`MB/s`) và độ trễ (`RTT ms`) giữa **Agent–Server** qua **TCP Socket**.

## Nhóm thực hiện

| Thành viên | Vai trò chính |
| :--- | :--- |
| **Trần Văn Thịnh** | Nhóm trưởng, kiến trúc & quản lý repo, module `monitor.connection`, tích hợp hệ thống (`MonitorSession`) và đóng gói bản cuối |
| **Nguyễn Quang Huy** | Module `monitor.bandwidth` (OSHI, `BandwidthHistory`, `MultiCardTracker`, `AccuracyBenchmark`) và đối chiếu Task Manager |
| **Bùi Khánh Huyền** | Giao diện Java Swing & biểu đồ JFreeChart (`ui`), thống kê xuất CSV, báo cáo tổng kết và slide |
| **Nguyễn Duy Tiến** | Module `network` (Agent–Server TCP, đo truyền khối & RTT, ghi log CSV), thiết kế test case và kiểm thử hệ thống |

---

## Tính năng hiện tại

- **Giao diện chung (`MonitorWindow`):** Xây dựng bằng **Java Swing** + Java2D + **JFreeChart** trên một cửa sổ duy nhất chống nhấp nháy, hỗ trợ co giãn responsive phủ kín toàn màn hình theo cả 2 chiều, có đầy đủ nút **Thu nhỏ (`—`)**, **Phóng to/Thu gọn (`□`/`❐`)**, **Đóng (`×`)**, kéo/nhấp đúp thanh tiêu đề Header và **kéo 4 cạnh/4 góc để thay đổi kích thước khi thu gọn** (tối thiểu `960×600`).
- **Dashboard (Giám sát băng thông đa card):**
  - Tự động ưu tiên card vật lý đang hoạt động (bỏ qua card ảo/filter/QoS).
  - Cho phép **theo dõi nhiều card mạng song song** (`MultiCardTracker`) và chọn riêng **1 card đang xem chi tiết**; chuyển xem `A → B → A` giữ nguyên lịch sử và tổng phiên của từng card, bỏ theo dõi rồi bật lại mới reset phiên.
  - Hiển thị tốc độ Download/Upload, tốc độ đỉnh, tổng dữ liệu phiên (tự động `B`/`KB`/`MB`/`GB`), phần trăm băng thông, thông số card (IPv4, MAC, tốc độ liên kết, gói tin, lỗi), 5 trạng thái card (chưa chọn, đang lấy mẫu, đang giám sát, mất card, lỗi đọc & phục hồi) cùng biểu đồ spline 60 giây có hover tooltip.
- **Connections (Kết nối TCP/UDP):** Quét danh sách kết nối thực tế định kỳ qua OSHI kèm nút **↻ Làm mới** thủ công có trạng thái phản hồi; lọc theo giao thức (Tất cả / TCP / UDP), trạng thái (`ESTABLISHED`, `LISTEN`, `TIME_WAIT`, `CLOSE_WAIT`), tìm kiếm theo IP/Port/PID và phân biệt rõ `0 kết nối` với `Lỗi đọc kết nối`.
- **Statistics (Thống kê & xuất CSV):** Đồng bộ đúng card đang xem với Dashboard; hỗ trợ 3 khung thời gian chuẩn khớp bộ đệm 15 phút (**1 phút**, **5 phút**, **15 phút**); hiển thị 4 thẻ chỉ số **theo phiên**, top kết nối theo IP/Port đầu bên kia và xuất CSV đúng card + đúng khoảng thời gian đang chọn.
- **Socket Test & Agent–Server CLI:**
  - Truyền mẫu tốc độ card thực qua TCP JSON v1 một dòng (`METRICS`), đo truyền khối **1 / 8 / 32 / 64 MB** (`MB/s` và `RTT ms` qua `PING/PONG` + `TRANSFER/ACK`), hỗ trợ tối đa 16 client đồng thời.
  - Ghi log CSV liên tục (không giới hạn 500 dòng bảng UI) hoặc xuất snapshot CSV; console `Agent`/`Server` dùng chung `SocketService` và cô lập lỗi ghi CSV để không làm timeout kết quả đo mạng.
- **Công cụ đối chiếu băng thông:** `BandwidthConsoleDemo` và `AccuracyBenchmark` xuất CSV để đối chiếu trực tiếp với Windows Task Manager / Resource Monitor.
- **Hướng cải tiến 1 — Giám sát nhiều máy & Dashboard tập trung (`central` / `CentralHubFrame`):**
  - Tự động lưu lịch sử băng thông của máy cục bộ và nhiều Agent kết nối qua TCP Socket vào **SQLite (JDBC)** tại `data/netmonitor.db`.
  - Tích hợp **Web Dashboard thời gian thực** (`com.sun.net.httpserver.HttpServer`, mặc định cổng `8080`) có thể mở trên trình duyệt máy tính hoặc điện thoại cùng mạng LAN (hiển thị danh sách máy Online/Offline, biểu đồ lưu lượng và cảnh báo).
  - Hỗ trợ xuất báo cáo **Excel (`.xlsx` — Apache POI)** 3 sheet và **PDF (`.pdf` — OpenPDF hỗ trợ Unicode tiếng Việt)** trực tiếp từ giao diện Swing lẫn Web Dashboard.
- **Hướng cải tiến 2 — Cảnh báo & phát hiện bất thường (`alert` / `AlertsFrame`):**
  - Cảnh báo khi băng thông Download/Upload hoặc `%` băng thông sử dụng vượt ngưỡng (có thời gian nghỉ cooldown chống spam).
  - Phát hiện dấu hiệu **quét port (Port Scan)** theo cửa sổ thời gian trượt (phát hiện 1 IP mở kết nối tới nhiều port khác nhau, kèm nút mô phỏng để demo nhanh).
  - Quản lý **danh sách IP đen (Blacklist)** lưu bền vững trong SQLite (hỗ trợ IP chính xác, tiền tố `*` và dải CIDR IPv4).
  - Thông báo đa kênh: bảng nhật ký + badge đếm trên giao diện Swing, **Windows SystemTray** và **Telegram Bot API** (có nút gửi thử).
- **Hướng cải tiến 3 — Bắt gói tin & phân tích giao thức (`packet` / `PacketInspectorFrame`):**
  - Bắt gói tin trực tiếp bằng **Pcap4J** (khi máy đã cài **Npcap**) có hỗ trợ bộ lọc BPF, đồng thời hỗ trợ **đọc tệp `.pcap` chuẩn Wireshark bằng Java thuần** và **chế độ mô phỏng gói tin nhị phân** khi máy chưa cài Npcap.
  - Thống kê lưu lượng theo giao thức (`TCP`, `UDP`, `HTTP`, `DNS`, `HTTPS`, `ICMP`) và theo **IP đích**, xem chi tiết giải mã từng gói tin + Hex/ASCII Dump.
  - Tra cứu quốc gia của IP đích ngoại tuyến bằng **MaxMind GeoLite2 (`.mmdb`)** kèm bảng dự phòng offline tích hợp sẵn.
- **Giới hạn đã biết:** Chưa có xác thực hoặc mã hóa TLS cho Socket Test / Web Dashboard; chỉ dùng trong mạng thử nghiệm tin cậy. Bắt gói tin live Pcap4J trên Windows yêu cầu cài đặt Npcap.

---

## Công nghệ sử dụng

- **Ngôn ngữ & Build:** Java 17 trở lên (`maven.compiler.release = 17`), Apache Maven 3.9+, Apache NetBeans IDE.
- **Giao diện desktop:** Java Swing (`javax.swing.*`) + Java2D (viết trực tiếp bằng code Java, không dùng file `.form`).
- **Thư viện chính** (khai báo trong [`pom.xml`](pom.xml)):
  - `com.github.oshi:oshi-core:7.6.1` — đọc card mạng và bảng kết nối TCP/UDP của hệ điều hành.
  - `org.jfree:jfreechart:1.5.6` — vẽ biểu đồ lưu lượng thời gian thực.
  - `com.google.code.gson:gson:2.15.0` — mã hóa/giải mã bản tin JSON chế độ strict.
  - `org.xerial:sqlite-jdbc:3.49.1.0` — lưu trữ lịch sử nhiều Agent, cảnh báo và IP đen bằng SQLite (JDBC).
  - `org.apache.poi:poi-ooxml:5.4.0` & `com.github.librepdf:openpdf:2.0.3` — xuất báo cáo Excel (`.xlsx`) và PDF (`.pdf`) hỗ trợ tiếng Việt.
  - `org.pcap4j:pcap4j-core:1.8.2` & `com.maxmind.geoip2:geoip2:4.2.1` — bắt gói tin, phân tích giao thức và tra cứu quốc gia IP offline.
  - `com.sun.net.httpserver.HttpServer`, `java.awt.SystemTray`, `java.net.http.HttpClient` (tích hợp sẵn trong JDK 17+) — Web Dashboard LAN, thông báo khay hệ thống và Telegram Bot API.
  - `org.junit.jupiter:junit-jupiter` — kiểm thử đơn vị và kiểm thử tích hợp.
- **Hệ điều hành mục tiêu:** Windows 10 / 11 (x64).

---

## Cấu trúc thư mục dự án

```text
network-monitor-tool/
├── .github/
│   └── CODEOWNERS                                  # Quy định người review mặc định trên GitHub (Trần Văn Thịnh)
├── .gitignore                                      # Loại trừ target/, file tạm, *.docx và file cá nhân khỏi Git
├── CONTRIBUTING.md                                 # Quy ước nhánh, commit, quy trình fork & Pull Request của nhóm
├── LICENSE                                         # Giấy phép mã nguồn mở MIT
├── pom.xml                                         # Cấu hình Maven (Java 17, OSHI, JFreeChart, Gson, SQLite, POI, OpenPDF, Pcap4J, GeoIP2, JUnit 5, Shade JAR)
├── README.md                                       # Tài liệu giới thiệu, cấu trúc dự án và hướng dẫn chạy/kiểm thử
│
├── docs/                                           # Tài liệu thiết kế, khảo sát, giao thức và hồ sơ kiểm thử
│   ├── KIEN_TRUC_TUAN_1.md                         # Kiến trúc tổng thể, ranh giới package và hợp đồng dữ liệu
│   ├── HUONG_DAN_THANH_VIEN.md                     # Ghi chú kỹ thuật hỗ trợ triển khai từng module
│   ├── GHI_CHU_OSHI_TUAN_1.md                      # Khảo sát OSHI + bảng đối chiếu Task Manager & hiệu năng CPU (Tuần 4)
│   ├── SOCKET_PROTOCOL.md                          # Đặc tả giao thức TCP JSON v1 (METRICS, PING/PONG, TRANSFER/ACK)
│   └── testing/                                    # Hồ sơ kiểm thử Socket & hệ thống
│       ├── README.md                               # Hướng dẫn chạy test UI, CLI hai máy LAN và lệnh test tự động
│       ├── TEST_CASES.md                           # Bảng test case (TC-01..TC-23) và kết quả thực thi
│       ├── BUGS.md                                 # Danh sách lỗi phát hiện (BUG-01..BUG-09) và trạng thái xử lý
│       ├── REPORT.md                               # Tổng hợp kết quả kiểm thử dùng ghép vào báo cáo nhóm
│       └── results/                                # Minh chứng log CSV, JUnit XML, soak 600s JSON, log build & SHA-256
│           ├── build-final.txt                     # Log chạy `mvn clean package` của đợt kiểm thử Socket
│           ├── cli-client.csv                      # Log CSV mẫu phía Client khi chạy kiểm thử CLI
│           ├── cli-server.csv                      # Log CSV mẫu phía Server khi chạy kiểm thử CLI
│           ├── cli-final-client.csv                # Log CSV Client bản smoke test JAR cuối (5 khối thành công)
│           ├── cli-final-server.csv                # Log CSV Server bản smoke test JAR cuối (5 khối thành công)
│           ├── csv-validation.json                 # Kết quả kiểm chứng tính toàn vẹn CSV sau phiên chạy bền
│           ├── fast-csv-tests.xml                  # Báo cáo JUnit XML của bộ test SocketCsvLogTest
│           ├── fast-network-tests.xml              # Báo cáo JUnit XML của bộ test SocketServiceTest
│           ├── final-build-sha256.txt              # Mã băm SHA-256 của bản JAR kiểm thử Socket
│           ├── verified-source-sha256.txt          # Mã băm SHA-256 các tệp mã nguồn đã kiểm chứng
│           ├── soak-client-1.csv                   # Log CSV Client 1 trong phiên chạy bền 600 giây (TC-15)
│           ├── soak-client-2.csv                   # Log CSV Client 2 trong phiên chạy bền 600 giây (TC-15)
│           ├── soak-client-3.csv                   # Log CSV Client 3 trong phiên chạy bền 600 giây (TC-15)
│           ├── soak-client-4.csv                   # Log CSV Client 4 trong phiên chạy bền 600 giây (TC-15)
│           ├── soak-server.csv                     # Log CSV Server ghi nhận đủ 4 client chạy bền 600 giây
│           ├── soak-summary.json                   # Thống kê tổng hợp phiên chạy bền (2400 khối, 0 lỗi)
│           ├── soak-tests.xml                      # Báo cáo JUnit XML của SocketSoakTest
│           ├── ui-export.csv                       # Mẫu tệp CSV xuất snapshot 500 sự kiện từ giao diện Swing
│           └── ui-live.csv                         # Mẫu tệp CSV ghi liên tục sự kiện trực tiếp từ giao diện Swing
│
└── src/
    ├── main/java/com/nhom5/netmonitor/
    │   ├── App.java                                # Điểm vào chính (`main`) khởi chạy ứng dụng Swing (Dashboard)
    │   │
    │   ├── alert/                                  # Module cảnh báo & phát hiện bất thường (Hướng cải tiến 2)
    │   │   ├── AlertConfig.java                    # Cấu hình ngưỡng băng thông, quy tắc quét port, thời gian nghỉ (cooldown) và Telegram Bot
    │   │   ├── AlertEvent.java                     # Record đại diện 1 sự kiện cảnh báo (loại, mức độ, nguồn, mô tả, thời gian)
    │   │   ├── AlertManager.java                   # Điều phối phát hiện bất thường, lưu cảnh báo vào SQLite và gửi thông báo đa kênh
    │   │   ├── AlertNotifier.java                  # Gửi thông báo qua Windows SystemTray và Telegram Bot API
    │   │   ├── AnomalyDetector.java                # Phát hiện vượt ngưỡng băng thông, quét port theo cửa sổ trượt và lọc IP đen (IP/wildcard/CIDR)
    │   │   └── package-info.java                   # Mô tả package `alert`
    │   │
    │   ├── central/                                # Module giám sát tập trung, SQLite, Web Dashboard & xuất báo cáo (Hướng cải tiến 1)
    │   │   ├── AgentStatus.java                    # Record trạng thái từng máy/Agent và bản ghi lịch sử băng thông từ SQLite
    │   │   ├── CentralDatabase.java                # Tầng truy cập SQLite (`data/netmonitor.db`) lưu lịch sử đa Agent, cảnh báo và IP đen
    │   │   ├── ReportExporter.java                 # Xuất báo cáo tổng hợp ra Excel (`.xlsx` — Apache POI) và PDF (`.pdf` — OpenPDF Unicode)
    │   │   ├── WebDashboardServer.java             # Máy chủ HTTP nhúng (`com.sun.net.httpserver.HttpServer`, cổng `8080`) phục vụ Web Dashboard & REST API
    │   │   └── package-info.java                   # Mô tả package `central`
    │   │
    │   ├── core/                                   # Lớp dữ liệu dùng chung bất biến & listener (độc lập UI/OSHI)
    │   │   ├── BandwidthListener.java              # Interface callback nhận mẫu băng thông và lỗi đọc card
    │   │   ├── BandwidthSample.java                # Record lưu 1 mẫu tốc độ gửi/nhận, tổng byte, % usage, thông số card
    │   │   ├── ConnectionFilter.java               # Bộ lọc kết nối theo IP và port (local hoặc remote)
    │   │   ├── ConnectionInfo.java                 # Record lưu 1 dòng kết nối TCP/UDP (giao thức, IP, port, state, PID)
    │   │   └── package-info.java                   # Mô tả package `core`
    │   │
    │   ├── monitor/
    │   │   ├── bandwidth/                          # Module đo băng thông mạng bằng OSHI
    │   │   │   ├── BandwidthMonitor.java           # Thread lấy mẫu đa card mỗi giây, xử lý mất card/lỗi đọc/phục hồi
    │   │   │   ├── BandwidthCalculator.java        # Công thức tính tốc độ byte/s và % băng thông sử dụng
    │   │   │   ├── BandwidthHistory.java           # Bộ đệm vòng 900 mẫu (15 phút) + thống kê phiên (chống reset counter)
    │   │   │   ├── MultiCardTracker.java           # Lưu `BandwidthHistory` độc lập cho nhiều card mạng song song
    │   │   │   ├── BandwidthConsoleDemo.java       # Demo console đọc băng thông độc lập
    │   │   │   ├── AccuracyBenchmark.java          # Công cụ console chạy benchmark xuất CSV đối chiếu Task Manager
    │   │   │   └── package-info.java               # Mô tả package `monitor.bandwidth`
    │   │   │
    │   │   └── connection/                         # Module giám sát kết nối TCP/UDP bằng OSHI
    │   │       ├── ConnectionMonitor.java          # Quét kết nối định kỳ trên thread nền, truyền lỗi qua errorListener
    │   │       └── package-info.java               # Mô tả package `monitor.connection`
    │   │
    │   ├── network/                                # Module Agent–Server TCP, đo tốc độ truyền khối & ghi log CSV
    │   │   ├── SocketProtocol.java                 # Đóng khung dòng 8192B và encode/decode JSON strict v1
    │   │   ├── SocketService.java                  # Dịch vụ TCP đa client (tối đa 16), đo khối MB/s + RTT, watchdog timeout
    │   │   ├── SocketCsvLog.java                   # Ghi liên tục & xuất snapshot sự kiện Socket ra CSV UTF-8 an toàn
    │   │   ├── Agent.java                          # CLI Client gửi khối đo + METRICS thực, cô lập lỗi ghi CSV
    │   │   ├── Server.java                         # CLI Server lắng nghe đa client và ghi log CSV an toàn
    │   │   └── package-info.java                   # Mô tả package `network`
    │   │
    │   ├── packet/                                 # Module bắt gói tin, phân tích giao thức & GeoIP (Hướng cải tiến 3)
    │   │   ├── CapturedPacket.java                 # Record lưu thông tin 1 gói tin đã giải mã (IP nguồn/đích, port, giao thức, quốc gia, byte thô)
    │   │   ├── GeoIpLookup.java                    # Tra cứu quốc gia của IP đích bằng MaxMind GeoLite2 (`.mmdb`) kèm bảng offline dự phòng
    │   │   ├── PacketCaptureService.java           # Bắt gói tin live qua Pcap4J (Npcap), đọc tệp `.pcap` thuần Java và chế độ mô phỏng nhị phân
    │   │   ├── PacketStatsTracker.java             # Thống kê lưu lượng gói tin theo giao thức (TCP/UDP/HTTP/DNS/HTTPS/ICMP) và theo IP đích
    │   │   ├── ProtocolAnalyzer.java               # Giải mã header Ethernet/IPv4/TCP/UDP/ICMP/HTTP/DNS và xuất Hex/ASCII Dump
    │   │   └── package-info.java                   # Mô tả package `packet`
    │   │
    │   └── ui/                                     # Giao diện desktop Java Swing + JFreeChart
    │       ├── MonitorWindow.java                  # Cửa sổ JFrame duy nhất (sidebar + icon vector, header, thu nhỏ/thu phóng/đóng, kéo thả & kéo 4 cạnh/góc resize)
    │       ├── MonitorFrame.java                   # Lớp cha JPanel cho 7 trang, hỗ trợ co giãn responsive phủ kín màn hình theo cả 2 chiều
    │       ├── MonitorSession.java                 # Điều phối trung tâm giữa monitor, Socket, SQLite, Alert, Packet và 7 màn hình trên EDT
    │       ├── DashboardFrame.java                 # Màn hình chính: tốc độ, tổng phiên, biểu đồ 60s, chọn nhiều card & card xem
    │       ├── ConnectionsFrame.java               # Bảng kết nối JTable, tìm kiếm, lọc TCP/UDP/trạng thái, nút Làm mới
    │       ├── ConnectionTableModel.java           # AbstractTableModel cho bảng kết nối, cập nhật an toàn trên EDT
    │       ├── StatisticsFrame.java                # Thống kê theo phiên (1/5/15 phút), top IP/port & xuất CSV theo card
    │       ├── SocketTestFrame.java                # Màn hình cấu hình Server/Client, đo khối 1–64 MB + RTT, ghi/xuất CSV
    │       ├── AlertsFrame.java                    # Màn hình Alerts & Security: ngưỡng băng thông, phát hiện quét port, IP đen, SystemTray/Telegram & nhật ký
    │       ├── CentralHubFrame.java                # Màn hình Central Hub: quản lý đa máy/Agent từ SQLite, bật/tắt Web Dashboard `:8080` & xuất Excel/PDF
    │       ├── PacketInspectorFrame.java           # Màn hình Packet Inspector: bắt gói tin Pcap4J / đọc `.pcap` / mô phỏng, thống kê giao thức & Hex Dump
    │       ├── TrafficChart.java                   # Biểu đồ JFreeChart spline tô nền kèm crosshair & tooltip chi tiết
    │       ├── UiTheme.java                        # Bảng màu dark theme, thẻ bo góc `SurfacePanel` và helper dùng chung (label, button, textField, table, trạng thái)
    │       └── package-info.java                   # Mô tả package `ui`
    │
    └── test/java/com/nhom5/netmonitor/             # Bộ kiểm thử tự động JUnit 5 (`mvn clean test`)
        ├── alert/
        │   └── AlertSystemTest.java                # Test phát hiện vượt ngưỡng băng thông, quét port theo cửa sổ thời gian và lọc IP đen/CIDR
        ├── central/
        │   └── CentralHubTest.java                 # Test lưu/đọc SQLite đa Agent, xuất Excel/PDF và endpoint Web Dashboard
        ├── monitor/
        │   ├── bandwidth/
        │   │   └── BandwidthModuleTest.java        # Unit test BandwidthCalculator, BandwidthHistory, MultiCardTracker, mất/phục hồi card
        │   └── connection/
        │       └── MonitorLifecycleTest.java       # Unit test ConnectionMonitor báo lỗi quét, phục hồi và đóng sạch
        ├── network/
        │   ├── AgentCsvFailureTest.java            # Test hồi quy: lỗi ghi CSV console không gây timeout giả kết quả đo
        │   ├── SocketCsvLogTest.java               # Unit test ghi/xuất CSV UTF-8, escaping và chặn ghi đè
        │   ├── SocketServiceTest.java              # 27 ca test tích hợp TCP (framing, JSON lỗi, đo khối, đa client, timeout, reconnect)
        │   ├── SocketSoakTest.java                 # Ca chạy bền 4 client trong 600 giây (mặc định skip, bật bằng cờ riêng)
        │   └── SocketTestSupport.java              # Tiện ích dùng chung cho các lớp test Socket
        ├── packet/
        │   └── PacketAnalysisTest.java             # Test giải mã gói tin TCP/UDP/HTTP/DNS, đọc tệp `.pcap` và thống kê IP đích/GeoIP
        └── ui/
            └── MonitorSessionSwitchTest.java       # Test chuyển đổi nhiều card (A → B → A giữ tổng phiên) & định dạng dung lượng
```

*(Thư mục `target/` được Maven tự tạo khi biên dịch/đóng gói và không đưa lên Git.)*

---

## Bắt đầu

### 1. Lấy mã nguồn

```powershell
git clone https://github.com/thinhtran-18/network-monitor-tool.git
cd network-monitor-tool
```

Cập nhật bản mới nhất nếu đã clone trước đó:

```powershell
git switch main
git pull --ff-only origin main
```

### 2. Chạy bằng Apache NetBeans IDE

1. Mở NetBeans → **File → Open Project** → chọn thư mục `network-monitor-tool` (chứa `pom.xml`).
2. Nhấp phải vào dự án **Network Monitor Tool** → chọn **Clean and Build**.
3. Nhấp phải vào `src/main/java/com/nhom5/netmonitor/App.java` → chọn **Run File** (`Shift + F6`), hoặc nhấn **Run Project** (`F6`) và chọn main class `com.nhom5.netmonitor.App`.

### 3. Đóng gói & chạy bằng Maven / JAR

Cần Maven trong `PATH` (hoặc dùng Maven đi kèm NetBeans tại `C:\Program Files\Apache NetBeans\java\maven\bin\mvn.cmd`):

```powershell
mvn clean package
java -jar target/netmonitor-0.1.0-SNAPSHOT.jar
```

- Chỉ số tốc độ `MB/s` dùng hệ thập phân (`1 MB = 1.000.000 byte`).
- Tổng dữ liệu phiên được tính từ lúc bắt đầu theo dõi card đó và tự động định dạng theo `B`, `KB`, `MB`, `GB`.

### 4. Thử Socket Test (Giao diện & CLI)

- **Trên giao diện:** Mở 2 cửa sổ ứng dụng (hoặc chạy trên 2 máy Windows cùng mạng LAN). Máy nhận chọn **Socket Test → Server**, nhập port (mặc định `5000`) → **Connect**. Máy gửi chọn **Client**, nhập IP máy nhận (`127.0.0.1` nếu chạy cùng máy) và cùng port → **Connect** → chọn kích thước khối (`1/8/32/64 MB`) → nhấn **Đo tốc độ + RTT**.
- **Trên dòng lệnh (CLI):**

```powershell
java -cp target/netmonitor-0.1.0-SNAPSHOT.jar com.nhom5.netmonitor.network.Server 5000 server-run.csv
java -cp target/netmonitor-0.1.0-SNAPSHOT.jar com.nhom5.netmonitor.network.Agent 127.0.0.1 5000 8000000 10 client-run.csv
```

### 5. Dùng nhanh 3 màn hình cải tiến mới

- **Central Hub (Đa máy + SQLite + Web Dashboard):** Chuyển tab **Central Hub** → giữ cổng `8080` → nhấn **Bật Web Dashboard** → nhấn **Mở trình duyệt** (hoặc mở `http://<IP-LAN>:8080` trên điện thoại). Bật **Socket Test → Server** để nhận thêm Agent từ máy khác; dùng **Xuất Excel (.xlsx)** / **Xuất PDF (.pdf)** để xuất báo cáo từ `data/netmonitor.db`.
- **Alerts & Security:** Chuyển tab **Alerts & Security** → chỉnh ngưỡng băng thông / quét port / thêm IP đen → nhấn **Lưu cấu hình**. Có thể bấm **Mô phỏng quét port** hoặc **Thử cảnh báo BW** để kiểm tra ngay SystemTray & bảng nhật ký (hoặc nhập Bot Token + Chat ID rồi bấm **Gửi thử Telegram**).
- **Packet Inspector:** Chuyển tab **Packet Inspector** → chọn **Chạy mô phỏng** (không cần cài Npcap), **Mở .pcap** (đọc file Wireshark), hoặc cài **Npcap** rồi chọn card mạng + nhấn **Bắt Live (Pcap4J)**. Có thể bấm **Nạp GeoLite2 .mmdb** để dùng dữ liệu quốc gia đầy đủ.

### 6. Chạy kiểm thử tự động & Benchmark

```powershell
# Chạy toàn bộ 52 ca unit/integration test nhanh (1 ca soak test mặc định skip)
mvn clean test

# Chạy phiên kiểm thử bền 4 client trong 600 giây (10 phút)
mvn -Dtest=SocketSoakTest -Dsocket.soak.seconds=600 test

# Chạy đối chiếu độ chính xác băng thông với Windows Task Manager (ví dụ 30 giây)
java -cp target/netmonitor-0.1.0-SNAPSHOT.jar com.nhom5.netmonitor.monitor.bandwidth.AccuracyBenchmark 30
```

---

## Tài liệu & Quy ước nhóm

- Quy trình nhánh/PR: Thành viên làm trên fork/nhánh `feature/<ten>-<noi-dung>` và gửi Pull Request; **Trần Văn Thịnh** kiểm tra và merge vào `main`. Chi tiết xem [`CONTRIBUTING.md`](CONTRIBUTING.md).
- Tài liệu kỹ thuật: [Kiến trúc](docs/KIEN_TRUC_TUAN_1.md) · [Hướng dẫn thành viên](docs/HUONG_DAN_THANH_VIEN.md) · [Ghi chú OSHI & đối chiếu](docs/GHI_CHU_OSHI_TUAN_1.md) · [Đặc tả giao thức Socket](docs/SOCKET_PROTOCOL.md) · [Hồ sơ kiểm thử](docs/testing/README.md).

## Lưu ý bảo mật dữ liệu

Ứng dụng hiển thị địa chỉ IP, port và PID trên máy đang chạy. Không đưa ảnh chụp màn hình chưa che tên máy, địa chỉ IP cá nhân hoặc log thực tế nhạy cảm lên kho lưu trữ công khai.

## Giấy phép

Dự án phát hành theo giấy phép [MIT License](LICENSE).
