# Danh sách lỗi và trạng thái — Nguyễn Duy Tiến

| Mã | Hiện tượng và nguyên nhân | Sửa / trạng thái | Kiểm chứng |
|---|---|---|---|
| BUG-01 | Agent demo gửi schema agentId/seq/counter khác METRICS mà UI nhận | Đã sửa: Agent/Server console dùng chung SocketService/codec v1 với UI | TC-01, TC-19 |
| BUG-02 | UI chưa đo truyền khối và RTT; số byte JSON theo thời gian không phản ánh tốc độ khối | Đã bổ sung PING/PONG, TRANSFER/ACK, nanoTime và hiển thị TransferResult | TC-05/06/20 |
| BUG-03 | Start/stop server nhanh: tác vụ cũ bind ngoài khóa thế hệ có thể chiếm cổng của listener mới | Phát hiện bằng test hồi quy; đã sửa: bind trong vùng kiểm tra thế hệ đồng bộ | TC-12 trước sửa lỗi; sau sửa đạt |
| BUG-04 | Cờ gửi dùng chung có thể bị tác vụ cũ reset sau reconnect, hoặc bị giữ khi stop | Đã sửa: trạng thái busy/measuring gắn từng Channel; stop đóng kết nối đang connect và đang đo | TC-11/12 |
| BUG-05 | Client chỉ ghi nên không biết server đóng; read/write treo có thể giữ worker | Đã sửa: luồng đọc phản hồi liên tục; deadline kết nối/đọc header/ghi/đo; close hủy I/O | TC-08/09/11/17 |
| BUG-06 | Gson có thể nhận giá trị mặc định cho trường thiếu hoặc cấu trúc sai | Đã sửa: codec strict kiểm tra trường, kiểu số, version, UTF-8, giới hạn và ACK khớp | TC-03/04/10/16/18 |
| BUG-07 | Chưa có log CSV; ghi đĩa trên EDT hoặc xuất trùng log đang mở gây treo/mất log | Đã bổ sung writer UTF-8, CREATE_NEW, CSV worker, khóa thứ tự start/stop/append, chặn export vào log hiện hành | TC-13/14/15 và luồng thao tác bình thường TC-23 đạt |
| BUG-08 | Watchdog lên lịch cùng lúc close có thể dùng scheduler đã shutdown; callback ngoài dịch vụ có thể ném exception | Đã sửa trong rà soát: deadline kiểm tra vòng đời dưới khóa, cô lập lỗi listener | TC-11 và bộ hồi quy cuối; chưa kiểm thử fault injection toàn bộ callback |
| BUG-09 | Console Agent coi trạng thái bận do METRICS là lỗi và có thể kết thúc dù vẫn kết nối | Đã sửa: thử lại mỗi 20 ms trong tối đa 5 giây, dừng khi mất kết nối | Rà soát tích hợp; smoke JAR cuối 5/5 khối thành công, CSV hai đầu |

Giới hạn còn lại: chưa có xác thực/TLS; tối đa 16 client; thông lượng ứng dụng có tính thời gian ACK; telemetry được bỏ qua nếu client đang truyền khối; bảng UI giữ 500 sự kiện. Không coi đây là lỗi đã kiểm chứng độ chính xác OSHI hay kết quả truyền hai máy. Chi tiết phạm vi nghiệm thu còn lại ở [bảng test case](TEST_CASES.md).
