# Hồ sơ Socket và kiểm thử — Nguyễn Duy Tiến

## Sản phẩm bàn giao

- [Đặc tả giao thức](../SOCKET_PROTOCOL.md): chung cho Socket Test, Agent và Server.
- [Bảng test case](TEST_CASES.md): bước chạy, kết quả mong đợi và bằng chứng thực thi.
- [Danh sách lỗi](BUGS.md): lỗi đã sửa, ca hồi quy và giới hạn còn lại.
- [Phần kiểm thử dùng cho báo cáo](REPORT.md): môi trường, kết quả thật và phạm vi kiểm chứng.
- `results/`: CSV, tổng hợp phiên chạy và báo cáo tự động thực tế; thời điểm trong log là UTC.

## Chạy trên giao diện

1. Build `mvn clean package`, mở hai cửa sổ bằng `java -jar target/netmonitor-0.1.0-SNAPSHOT.jar`.
2. Cửa sổ nhận: Socket Test → Server, port `5000` → Connect. Cửa sổ gửi: Client, IP `127.0.0.1`, port `5000` → Connect.
3. Ở client chọn dung lượng khối, nhấn nút đo. Đọc MB/s, RTT ms và sự kiện kết quả. Chọn card tại Dashboard để gửi thêm METRICS thực; phép đo khối không phụ thuộc card được chọn.
4. Bật ghi CSV trước phiên dài, chạy nhiều lần đo, dừng ghi và mở tệp kiểm tra. Xuất CSV chỉ lấy tối đa 500 sự kiện đang giữ trong bảng.
5. Disconnect, Connect lại rồi đo tiếp để kiểm tra không còn tác vụ cũ.

## Console và hai máy

Hai cửa sổ PowerShell, thư mục hiện tại là dự án; thay tên tệp CSV nếu tệp đã tồn tại:

```powershell
java -cp target/netmonitor-0.1.0-SNAPSHOT.jar com.nhom5.netmonitor.network.Server 5000 server-run.csv
java -cp target/netmonitor-0.1.0-SNAPSHOT.jar com.nhom5.netmonitor.network.Agent 127.0.0.1 5000 8000000 10 client-run.csv
```

Agent gửi 10 khối, mỗi khối 8.000.000 byte, cách nhau khoảng một giây và gửi kèm mẫu card OSHI theo chu kỳ. Server dừng bằng Ctrl+C. Agent kết thúc sau số lần yêu cầu; lỗi kết nối/phép đo có mã thoát lỗi. Không dùng `java -jar ... host port`: điểm vào mặc định mở giao diện.

Khi có hai máy Windows cùng LAN, chạy Server trên máy B, thay `127.0.0.1` bằng IPv4 LAN của B trên máy A. Dùng cùng JAR và port; cho phép Java/cổng thử nghiệm trên hồ sơ mạng riêng nếu Windows hỏi. Không cần đổi mã nguồn. Với nhiều client, mở thêm Agent hoặc cửa sổ Client, dùng chung port server.

Kết quả trên loopback không chứng minh tốc độ LAN, ảnh hưởng Wi-Fi hay đường đi qua firewall. Chỉ đánh dấu ca hai máy đạt sau khi chạy và đính kèm log từ hai đầu.

## Kiểm thử tự động

```powershell
mvn clean package
mvn -Dtest=SocketSoakTest -Dsocket.soak.seconds=600 test
```

Lệnh đầu chạy bộ hồi quy nhanh và đóng gói. Lệnh sau bật phiên bền tối thiểu 600 giây với nhiều client; file được tạo dưới `target/socket-test/`. Chỉ dùng kết quả do lệnh thực sự sinh ra. `mvn clean` xóa `target`; minh chứng của lần bàn giao được chép vào `docs/testing/results/`.

Trên máy đang làm bài, nếu `java`/`mvn` chưa có PATH, dùng bản đi kèm NetBeans (đường dẫn tùy máy):

```powershell
$env:JAVA_HOME = 'D:\Apache NetBeans\jdk'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
& 'D:\Apache NetBeans\java\maven\bin\mvn.cmd' clean package
```
