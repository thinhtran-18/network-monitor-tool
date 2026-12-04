# Bảng test case và kết quả Socket Test

Người phụ trách: Nguyễn Duy Tiến. Ngày thực hiện: 04/12/2026 (UTC+7). Các ca tự động dùng TCP thật trên `127.0.0.1`; mẫu tốc độ card trong test là fixture để kiểm tra giao thức, không dùng để đánh giá độ chính xác OSHI. Chạy lại theo [hướng dẫn](README.md).

| Mã | Thao tác / dữ liệu | Kết quả mong đợi | Kết quả thực tế / minh chứng |
|---|---|---|---|
| TC-01 | Kết nối hai SocketService, gửi BandwidthSample | Server nhận đúng METRICS v1 và giá trị | Đạt — SocketServiceTest |
| TC-02 | Chia JSON thành nhiều lần ghi; gộp hai dòng; CRLF | Nhận đủ, đúng số mẫu | Đạt — SocketServiceTest |
| TC-03 | JSON sai, thiếu trường, sai kiểu/version, tốc độ âm/không hữu hạn (10 bộ dữ liệu) | Báo bản tin lỗi; dòng hợp lệ sau vẫn đọc được | Đạt cả 10 — SocketServiceTest |
| TC-04 | Gửi dòng dài hơn 8192 byte | Đóng client vi phạm, server tiếp tục chạy | Đạt — SocketServiceTest |
| TC-05 | Gửi PING có ID | Nhận PONG khớp ID | Đạt — SocketServiceTest |
| TC-06 | Đo khối, kiểm ACK, sau đó gửi METRICS | Đủ byte; MB/s đúng công thức nanoTime; RTT hữu hạn; framing còn đúng | Đạt — SocketServiceTest |
| TC-07 | 4 client đo đồng thời | 4 kết quả độc lập, không lẫn ID/khối | Đạt — SocketServiceTest |
| TC-08 | Bind cổng bị chiếm; connect cổng không nghe | Báo lỗi, không công bố sẵn sàng giả | Đạt — SocketServiceTest |
| TC-09 | Khai báo TRANSFER rồi đóng trước khi đủ byte | Không có kết quả thành công | Đạt — SocketServiceTest |
| TC-10 | Kích thước 0, -1, MAX+1 | Từ chối cả 3 giá trị | Đạt — SocketServiceTest |
| TC-11 | Server giả giữ phép đo; stop rồi reconnect server thật | Hủy được, kết nối mới đo/gửi tiếp | Đạt — SocketServiceTest |
| TC-12 | Start/stop server nhiều lần liên tiếp | Chỉ listener mới nhất hoạt động, không lỗi bind do phiên cũ | Đạt sau sửa BUG-03 — SocketServiceTest |
| TC-13 | CSV có tiếng Việt, phẩy, nháy, xuống dòng; timestamp gốc; số đo | UTF-8/escaping đúng, đúng thời điểm và cột số | Đạt — SocketCsvLogTest |
| TC-14 | Tạo log trùng tên, append sau close, xuất snapshot; chuỗi công thức | Không ghi đè log, lỗi rõ ràng, export có chủ đích; văn bản an toàn | Đạt — SocketCsvLogTest |
| TC-15 | 4 client, mỗi giây mỗi client truyền 262144 byte và METRICS, ít nhất 600 giây | Không lỗi socket/CSV; đủ ACK; thời lượng ≥600 giây | Xem kết quả thật trong `results/soak-summary.json` và REPORT.md |
| TC-16 | Server giả ACK sai ID hoặc sai số byte | Không công bố tốc độ thành công | Đạt cả 2 — SocketServiceTest |
| TC-17 | Gửi header dở dang, giữ một client khác nhàn rỗi | Client header dở bị đóng sau 10s; client nhàn rỗi vẫn dùng được | Đạt — SocketServiceTest |
| TC-18 | TRANSFER có type dùng Unicode escape, kích thước sai | Không mất đồng bộ nhị phân, đóng kết nối lỗi | Đạt — SocketServiceTest |
| TC-19 | Console Server + Agent, 3 khối × 1000000 byte, CSV hai đầu | 3 ACK, có METRICS thực OSHI, CSV đọc được | Đạt — kiểm thủ công CLI, `results/cli-client.csv` |
| TC-20 | Mở Swing, Connect client, đo 8 MB | Cards hiển thị MB/s và RTT, UI phản hồi | Đạt — kiểm thủ công UI; quan sát 564.81 MB/s và 1.612 ms trong lần đo mẫu (loopback) |
| TC-21 | Hai máy LAN, cùng JAR, bật log ở hai đầu; ngắt/kết nối lại | Truyền đủ khối, log khớp, kết nối lại được | Chưa chạy — môi trường chỉ có một máy; làm theo hướng dẫn hai máy |
| TC-22 | Điều hướng Dashboard/Connections/Statistics, chọn card, lọc, xuất thống kê; đối chiếu Task Manager | Toàn hệ thống hiển thị/đối chiếu đúng | Chưa nghiệm thu thủ công đầy đủ; thuộc bước nghiệm thu chung của nhóm |
| TC-23 | Giao diện Bắt đầu ghi → đo → Dừng ghi; Xuất CSV | Tệp sinh đúng, UI phản hồi; kiểm tra bảo vệ tệp qua TC-14 | Đạt luồng bình thường — ui-live.csv có 211 sự kiện/1 phép đo 8 MB; ui-export.csv đúng 500 sự kiện. Chưa giả lập lỗi đĩa qua giao diện |

29 lượt kiểm thử nhanh đạt, không lỗi; có 18 mã tự động (TC-15 chạy riêng), thêm 5 kịch bản thủ công/nghiệm thu. Các dòng ghi “chưa” không được tính là đạt. Các báo cáo XML giữ trong `results/` cung cấp tên từng lượt thực thi và số liệu lỗi.
