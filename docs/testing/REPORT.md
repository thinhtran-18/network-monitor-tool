# Phần kiểm thử cho báo cáo nhóm — Nguyễn Duy Tiến

## Mục tiêu và môi trường

Kiểm tra module Agent–Server TCP, tích hợp Socket Test vào giao diện, tốc độ truyền khối dữ liệu, RTT, nhật ký CSV, nhiều client và khả năng chạy liên tục tối thiểu 10 phút. Tài liệu này chỉ khẳng định các kết quả đã có log hoặc quan sát trực tiếp.

Thực hiện ngày 04/12/2026, múi giờ UTC+7, trên một máy Windows x64 (`os.name` do JVM báo Windows 10, version 10.0); OpenJDK Temurin 26.0.2 và Maven 3.9.16 đi kèm NetBeans. Dự án biên dịch `release 17`. Chưa chạy bằng một JVM 17 riêng. Các endpoint thử nghiệm dùng TCP loopback `127.0.0.1`, không đi qua LAN vật lý/firewall giữa hai máy.

## Thiết kế và phương pháp

Giao thức được thống nhất giữa console và Swing bằng SocketService. Bản tin điều khiển dùng JSON UTF-8 một dòng, có version và giới hạn độ dài. Để đo, client gửi PING và nhận PONG khớp ID, sau đó gửi header TRANSFER và chính xác N byte nhị phân; server chỉ ACK sau khi đọc đủ. Đồng hồ đơn điệu `System.nanoTime()` trên client đo RTT và thời gian gửi đến ACK. Tốc độ dùng MB thập phân (1 MB = 1000000 byte). Đây là goodput ứng dụng đã xác nhận; không so trực tiếp với tốc độ danh định Ethernet/Wi-Fi.

Bộ kiểm thử dùng socket thật với cổng tạm, có chờ điều kiện và timeout. Các ca lỗi dùng peer TCP giả để tạo bản tin bị chia/gộp, dữ liệu thiếu, sai ACK hoặc kết nối giữ im lặng. CSV được kiểm tra riêng với tiếng Việt, phẩy/nháy/xuống dòng, timestamp gốc và số đo. Bảng đầy đủ: [TEST_CASES.md](TEST_CASES.md).

## Kết quả chức năng và tích hợp

29/29 lượt hồi quy nhanh đạt, 0 failure, 0 error. Lần `mvn clean package` cuối hoàn tất lúc 21:46:37 (UTC+7), BUILD SUCCESS; ca soak mặc định bỏ qua và đã chạy riêng. Đã phát hiện lỗi tranh chấp bind khi restart server nhanh qua TC-12 và sửa trước lần chạy cuối. Báo cáo XML, `build-final.txt` và các manifest SHA-256 trong thư mục `results` ghi rõ lớp kiểm thử, mã nguồn và JAR liên quan.

Kiểm tra JAR thực tế: console Agent gửi thành công ba khối mỗi khối 1000000 byte tới Server và lưu CSV hai đầu. Sau rà soát thêm chờ có giới hạn khi luồng đang gửi METRICS, JAR cuối chạy lại 5/5 khối thành công (`cli-final-client.csv`, `cli-final-server.csv`). Có gửi mẫu card thực từ OSHI cùng kết nối; đây là kiểm tra tích hợp truyền mẫu, không phải đối chiếu độ chính xác bộ đếm Windows. Trên Swing, Connect và đo khối 8 MB hiển thị 564.81 MB/s, RTT 1.612 ms trong một lần quan sát; số này chỉ mô tả lần đo loopback đó, không phải chuẩn hiệu năng.

## Chạy bền nhiều client

Ca TC-15 dùng 4 client độc lập kết nối một server. Mỗi vòng mỗi client gửi 262144 byte có ACK, rồi một mẫu METRICS fixture; vòng chạy khoảng mỗi giây. Thời gian tính từ sau khi cả bốn client kết nối. Kết quả định lượng cuối nằm trong [soak-summary.json](results/soak-summary.json), bản phân tích CSV ở [csv-validation.json](results/csv-validation.json). Không dùng lần chạy đầu bị hủy trước khi chốt mã làm kết quả nghiệm thu.

Phiên cuối chạy từ 21:16:30 đến 21:26:30 (UTC+7), thời lượng đo 600.0010449 giây, đạt 600 vòng × 4 client = 2400 khối và 2400 mẫu METRICS. Tổng payload đã ACK là 629145600 byte. CSV có 4804 dòng sự kiện server và 1201 dòng ở mỗi client; 2400 ID client/server khớp hoàn toàn, không có lỗi số byte, công thức tốc độ, RTT hay sự kiện lỗi mạng.

Các fixture tốc độ 1250.5/2500.25 B/s chỉ phục vụ kiểm tra schema. Kiểm thử bền xác nhận TCP/ACK/log, không đo độ chính xác OSHI, CPU hoặc rò rỉ bộ nhớ. CSV phía server và từng client lưu các ID, số byte, thời gian, MB/s và RTT để đối chiếu.

## Đánh giá và phần cần nghiệm thu tiếp

Phần mã Socket tuần 2–3 đã được hoàn thiện cùng bộ test, đặc tả và nhật ký mẫu. Phần tuần 4 có bảng kết quả thực tế, lỗi và trạng thái xử lý. Chưa có điều kiện khẳng định kết quả trên hai máy LAN hoặc qua Windows Firewall. Theo phương án thay thế của kế hoạch nhóm, nhiều Agent trên cùng máy đã được dùng và phải ghi rõ trong báo cáo.

Đã chạy thao tác hộp chọn tệp trên Swing: bật ghi, đo 8 MB, dừng ghi tạo 211 dòng sự kiện (một kết quả 391.100508 MB/s, RTT 1.333100 ms); Xuất CSV tạo đúng 500 dòng và hiện thông báo thành công. Minh chứng `ui-live.csv` và `ui-export.csv` lưu trong `results`. Chưa giả lập đĩa đầy hoặc lỗi quyền qua giao diện.

Cần thành viên nhóm chạy TC-21 trên hai máy và TC-22 cho toàn bộ màn hình/đối chiếu Task Manager. Giao diện đo đã được quan sát phản hồi trong phiên kéo dài trên 10 phút, nhưng chưa có phép kiểm chứng tự động toàn bộ UI. Không đánh dấu các ca chưa thực hiện là đạt. Mã bàn giao trên nhánh `socket-test` để nhóm trưởng review và merge vào `main`.

Trước khi công khai minh chứng, đã bỏ khối thuộc tính môi trường cá nhân trong XML JUnit và thay đường dẫn thư mục làm việc bằng `<workspace>` trong log build. Kết quả, số lượt kiểm thử, thời lượng và dữ liệu đo được giữ nguyên.
