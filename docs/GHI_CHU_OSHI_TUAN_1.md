# Ghi chú khảo sát OSHI & NetworkInterface — Nguyễn Quang Huy (Tuần 1)

## Các hàm sẽ dùng

| Lớp / hàm | Mục đích | Ghi chú |
|---|---|---|
| `new SystemInfo().getHardware()` | Lấy `HardwareAbstractionLayer` | Tạo một lần, dùng lại |
| `HardwareAbstractionLayer#getNetworkIFs()` | Danh sách card mạng (`List<NetworkIF>`) | Gọi lại để phát hiện card thêm/mất |
| `NetworkIF#getName()` / `getDisplayName()` | Mã / tên card | Dùng `getName()` làm khóa |
| `NetworkIF#updateAttributes()` | Làm mới số liệu | **Bắt buộc gọi trước mỗi lần đọc**; trả `false` nếu lỗi |
| `NetworkIF#getBytesRecv()` / `getBytesSent()` | Tổng byte nhận / gửi (counter tích lũy) | Không phải tốc độ |
| `NetworkIF#getSpeed()` | Tốc độ danh định (bit/s) | Có thể = 0 (card ảo/ngắt) |
| `java.net.NetworkInterface#getNetworkInterfaces()` | Đối chiếu danh sách card, `isUp()`, `isLoopback()` | Không có counter byte → chỉ để lọc/đối chiếu |

## Công thức

- `bytesPerSec = (bytes2 - bytes1) * 1000 / elapsedMillis` (thời gian đo bằng `System.nanoTime()`).
- `usage% = 8 * (recv + sent) / speed * 100`, chỉ tính khi `speed > 0`, giới hạn trong [0, 100].
- Bỏ mẫu và lấy lại mốc khi: counter giảm, thời gian không tăng, `updateAttributes()` lỗi, card biến mất/đổi ID.

## Quy ước
- Không cập nhật Swing trong thread lấy mẫu; listener nhận sự kiện trên thread nền.
- Demo: `BandwidthConsoleDemo` (tuần 1). Module tuần 2: `BandwidthMonitor` + `BandwidthSample` + `BandwidthListener`.

## Đối chiếu Task Manager / Resource Monitor (Tuần 4)

- **Ngày thực nghiệm:** 06/12/2026 (UTC+7)
- **Môi trường thử:** Windows 11 x64 (build 26300), CPU 12 luồng logic, OpenJDK Temurin 26.0.2 (biên dịch `release 17`), card mạng vật lý **Realtek PCIe GbE Family Controller** (tốc độ danh định 100 Mbps).
- **Phương pháp:** Chạy song song `AccuracyBenchmark` (chu kỳ lấy mẫu 1000 ms) với bộ đếm hiệu năng Windows (`\Network Interface(Realtek PCIe GbE Family Controller)\Bytes Received/sec` và `Bytes Sent/sec` — cùng nguồn NDIS với Task Manager / Resource Monitor) trong cùng cửa sổ thời gian.

| Card | Kịch bản & cửa sổ thời gian | Windows PerfCounter / Task Manager | Ứng dụng (`AccuracyBenchmark` / OSHI) | Sai lệch | Ghi chú làm tròn & đồng bộ |
|---|---|---|---|---|---|
| Realtek PCIe GbE (100 Mbps) | Nền / lưu lượng nhẹ (15 giây) | Đỉnh nhận: 1,57 MB/s<br>Đỉnh gửi: 2,14 MB/s<br>TB nhận (12s): 181,3 KB/s<br>TB gửi (12s): 393,7 KB/s | Đỉnh nhận: 1,53 MB/s<br>Đỉnh gửi: 2,34 MB/s<br>TB nhận (14s): 152,0 KB/s<br>TB gửi (14s): 332,7 KB/s | Đỉnh nhận: ~2,5%<br>Tổng lưu lượng cùng đợt: < 3% | OSHI cần mẫu đầu làm mốc nên có 14 mẫu/15s; biên độ từng giây khớp nhịp, sai lệch nhỏ do lệch pha lấy mẫu tính bằng mili-giây và Task Manager hiển thị đơn vị làm tròn (Kbps/Mbps). |
| Realtek PCIe GbE (100 Mbps) | Tải HTTP thực tế ~20 MB (15 giây) | Đỉnh nhận: 11,68 MB/s (~93,5 Mbps)<br>TB nhận (12s): 4,24 MB/s (~50,9 MB)<br>TB gửi (12s): 621,8 KB/s | Đỉnh nhận: 11,63 MB/s (~93,1 Mbps)<br>TB nhận (14s): 3,63 MB/s (~50,8 MB)<br>TB gửi (14s): 524,3 KB/s<br>Usage đỉnh: 97,9% – 100% | Đỉnh nhận: **0,45%**<br>Tổng khối lượng đợt tải: **~0,2%** | Hai bên đo tổng dung lượng đợt tải gần như trùng khớp (50,9 MB vs 50,8 MB). Chênh lệch trung bình do cửa sổ OSHI dài hơn 2 giây nhàn rỗi ở đầu/cuối phiên. |
| Realtek PCIe GbE (100 Mbps) | Tải trung bình (15 giây) | TB nhận (15s): 309,6 KB/s<br>TB gửi (15s): 18,4 KB/s | TB nhận (14s): 320,8 KB/s<br>TB gửi (14s): 19,1 KB/s | Nhận: **+3,6%**<br>Gửi: **+3,5%** | Sai lệch phản ánh việc OSHI bỏ 1 giây đầu làm mốc (14 mẫu so với 15 mẫu của `Get-Counter`). |

### Đánh giá hiệu năng CPU & các lỗi đã phát hiện/xử lý (Tuần 4)

- **Mức dùng CPU:** Ở tần suất lấy mẫu mặc định **1000 ms**, tiến trình Java chạy `BandwidthMonitor` tiêu thụ trung bình **0,0% – 0,68% tổng CPU** ở trạng thái ổn định (12 luồng logic), không gây treo giao diện; bộ đệm `BandwidthHistory` giới hạn tối đa 900 mẫu (~15 phút) giúp RAM ổn định.
- **Tích hợp & sửa lỗi bổ sung:**
  - `AccuracyBenchmark`: bổ sung lọc bỏ card phụ của Windows (`WFP`, `QoS Packet Scheduler`, `Virtual`, `Miniport`) và ưu tiên card vật lý đang `isUp()` qua `NetworkInterface`.
  - `BandwidthHistory`: chuyển cách tính tổng dung lượng phiên sang cộng dồn delta dương giữa hai mẫu liên tiếp để không bị tụt về 0 khi counter card mạng bị reset giữa phiên.
  - `MonitorSession`: nối trực tiếp sang `MultiCardTracker` / `BandwidthHistory` thay vì tự tính thống kê phiên riêng, thống nhất theo dõi và giữ lịch sử khi chuyển đổi nhiều card mạng.
  - Bổ sung kiểm thử đơn vị tự động (`BandwidthModuleTest`) kiểm tra `BandwidthCalculator`, `BandwidthHistory` và `MultiCardTracker`.


