# Đặc tả giao thức Socket Test — Nguyễn Duy Tiến

## Phạm vi và tương thích

`SocketService` là phần cài đặt dùng chung cho Socket Test trên Swing và hai chương trình console `Agent`, `Server`. TCP hai chiều, phiên bản giao thức `1`. Mỗi client có một kết nối riêng; server nhận tối đa 16 client đồng thời. Bản tin `METRICS` giữ đúng cấu trúc đang được giao diện sử dụng. Demo cũ có `agentId`, `seq`, `bytesSent`, `bytesRecv` đã được thay bằng client dùng cùng dịch vụ; không còn hai cấu trúc METRICS khác nhau.

Mọi bản tin điều khiển là một đối tượng JSON UTF-8 kết thúc bằng LF (`0x0A`); chấp nhận CRLF. Tối đa 8192 byte trước LF. Không giả định một lần `read()` ứng với một bản tin TCP: phải ghép các phần bị chia và tách các dòng bị gộp. Sau header `TRANSFER` có vùng dữ liệu nhị phân có độ dài xác định; vùng này **không** được phân tách bằng LF.

## Bản tin

| Loại | Chiều | Trường riêng bắt buộc | Ý nghĩa |
|---|---|---|---|
| METRICS | Client → Server | `timestamp`, `interfaceId`, `recvBytesPerSec`, `sentBytesPerSec` | Tốc độ card mạng, độc lập phép đo truyền khối |
| PING | Client → Server | `id` | Yêu cầu echo để đo RTT |
| PONG | Server → Client | `id` | Echo đúng ID của PING |
| TRANSFER | Client → Server | `id`, `payloadBytes` | Tiếp ngay sau LF là đúng số byte dữ liệu này |
| ACK | Server → Client | `id`, `payloadBytes`, `durationNanos` | Xác nhận đã đọc trọn khối; thời gian nhận tại server |

Mọi loại đều có `type` là chuỗi và `version` là số nguyên `1`. ID là chuỗi để ghép yêu cầu/phản hồi, không phải đồng hồ. `timestamp` là Unix epoch mili giây. `interfaceId` là định danh card; tốc độ card là số byte/giây hữu hạn, không âm. `payloadBytes` là số nguyên trong `[1, 67108864]` (tối đa 64 MiB). Không nạp cả khối vào RAM; đọc/ghi bằng bộ đệm cố định. Dữ liệu thử là byte tổng hợp, không phải tệp người dùng.

Ví dụ METRICS (số liệu minh họa, không phải kết quả chạy):

```json
{"type":"METRICS","version":1,"timestamp":1796317200000,"interfaceId":"eth0","recvBytesPerSec":125000.0,"sentBytesPerSec":64000.0}
```

Trình tự một phép đo:

```text
Client                              Server
PING(id=p1)\n --------------------->
            <--------------------- PONG(id=p1)\n
TRANSFER(id=t1,payloadBytes=N)\n --->
N byte nhị phân -------------------> đọc đủ N byte
            <--------------------- ACK(id=t1,payloadBytes=N,durationNanos=T)\n
```

METRICS và phép đo dùng chung khóa ghi để JSON không chèn vào giữa khối nhị phân. Mỗi client chỉ đo một lần tại một thời điểm; nhiều client được đo song song. Luồng đọc client tiếp tục theo dõi phản hồi và phát hiện server ngắt kết nối.

## Định nghĩa kết quả

- `RTT_ms = (nanoTime_nhận_PONG − nanoTime_trước_gửi_PING) / 1_000_000` trên cùng client. Không trừ timestamp của hai máy nên không cần đồng bộ đồng hồ.
- `MB/s = payloadBytes / 1_000_000 / (durationNanos / 1_000_000_000)`; **1 MB = 1.000.000 byte**, 1 MiB = 1.048.576 byte.
- Thời gian đo client bắt đầu ngay trước khi ghi payload, kết thúc sau khi nhận ACK khớp ID và đủ byte. Đây là tốc độ truyền dữ liệu ứng dụng đã được xác nhận, gồm thời gian chờ ACK; không phải tốc độ danh định của card hay tốc độ đường truyền Internet.
- Server đo riêng thời gian đọc khối. RTT của phía server không có và được lưu trống trong CSV (`rttMillis = -1` trong Java). Không lấy trung bình hai phép đo có định nghĩa khác nhau.
- `Event.bytes` là kích thước dòng có LF đối với METRICS và kích thước payload đối với kết quả truyền khối. Không cộng lẫn các dòng này để tuyên bố tổng lưu lượng TCP; header/IP/TCP không được tính.

## Xử lý lỗi và vòng đời

JSON sai/cấu trúc thiếu, version không hỗ trợ và số liệu không hợp lệ được ghi nhận; dòng lỗi không tạo mẫu thành công. Dòng vượt giới hạn, khối bị cắt, EOF, lỗi socket và timeout làm kết thúc kết nối liên quan; không phát kết quả đo thành công cho khối chưa được xác nhận. Phản hồi phải khớp loại, ID và số byte.

Sau `stop()` hoặc `close()`, socket lắng nghe, kết nối client và các socket được nhận đều được đóng; kết quả trễ từ phiên cũ bị loại bằng mã thế hệ. Socket chỉ công bố sẵn sàng sau `bind`/`connect`; có `keepAlive` và `tcpNoDelay`. Timeout connect 5 giây; header dở dang 10 giây tính từ byte đầu; ghi điều khiển/METRICS 5 giây; nhận khối và toàn bộ một phép đo client 30 giây. Kết nối nhàn rỗi được giữ. Đóng socket hủy tác vụ đang chờ I/O; `close()` giải phóng executor.

Ứng dụng hiện dùng TCP thuần trong mạng thử nghiệm tin cậy, chưa có xác thực/TLS. Hai đầu cần cùng bản ứng dụng để hỗ trợ PING/TRANSFER/ACK; server chỉ có METRICS cũ sẽ không hoàn thành phép đo mới.

## Định dạng CSV

UTF-8, dấu phẩy, CRLF, escape dấu nháy kép theo CSV. Các giá trị thập phân luôn dùng dấu chấm, không phụ thuộc ngôn ngữ Windows. Thời điểm gốc của sự kiện được đổi thành ISO-8601 UTC (`...Z`). Trường văn bản có thể bị hiểu là công thức bảng tính được thêm dấu nháy đơn khi xuất.

```text
timestamp_utc,type,message,wire_or_payload_bytes,interface_id,recv_bytes_per_sec,sent_bytes_per_sec,transfer_id,payload_bytes,duration_nanos,megabytes_per_second,rtt_ms
```

`Ghi CSV` tạo tệp mới và ghi liên tục; không ghi đè tệp thí nghiệm trước. `Xuất CSV` xuất ảnh chụp tối đa 500 sự kiện đang giữ trong giao diện; người dùng xác nhận nếu ghi đè. Bật ghi liên tục trước khi chạy để lưu toàn bộ phiên dài. Các ô không áp dụng được để trống. Lỗi ghi đĩa phải được báo và kết thúc ghi liên tục.
