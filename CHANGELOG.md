# Lịch sử thay đổi

Mốc so sánh: commit `df1fa5f` trên nhánh `main` (bản đã nộp trước). Các thay đổi dưới đây nằm trên nhánh `fix/nosql-final-v2`.

## Lỗi của bản df1fa5f và cách xử lý

| Mã | Lỗi ở df1fa5f | Xử lý | Commit | Kiểm thử hồi quy |
|---|---|---|---|---|
| BUG-001 | Thanh toán luôn lỗi 500: UpdateExpression dùng `:method`, `:paidAt` nhưng không khai báo | Khai báo đủ giá trị; thanh toán có điều kiện (booking confirmed, chưa thanh toán); lưu phương thức và thời điểm | 709ff5f | `NoSqlIntegrationTest.payment` |
| BUG-002 | Mật khẩu lưu và so sánh dạng rõ; file sao lưu chứa mật khẩu | BCrypt; tự băm mật khẩu cũ khi khởi động hoặc khi đăng nhập; sao lưu không chứa mật khẩu | 709ff5f, b1c4828 | `registerStoresBcryptHash`, `legacyPlaintextUpgradedOnLogin`, `backupAndRestore` |
| BUG-003 | Quyền ADMIN dựa vào userId do client gửi; token Base64 không được kiểm tra | Token ký HMAC-SHA256 có hạn; vai trò đọc từ DynamoDB mỗi yêu cầu | 709ff5f | `TokenServiceTest`, `authorizationMatrix` |
| BUG-004 | Nhiều API không kiểm tra quyền (danh sách booking, đổi trạng thái, seed, nhật ký, người dùng) | `AuthInterceptor` phân quyền ở server | 709ff5f | `AuthInterceptorTest`, `authorizationMatrix` |
| BUG-005 | Trạng thái phòng là cờ toàn cục: đặt khoảng ngày không trùng cũng lỗi 500; trả phòng không giải phóng | Khóa theo từng đêm trong transaction; tình trạng phòng tính theo ngày | 709ff5f | `overlapRules`, `concurrentBookingsOnlyOneWins`, `availability` |
| BUG-006 | Hủy booking gồm 2 lệnh ghi rời | Hủy trong một transaction, xóa đúng khóa đêm của booking | 709ff5f | `cancelReleasesNights` |
| BUG-007 | Scan không phân trang | `DynamoUtils.scanAll/queryAll` đọc hết các trang | 709ff5f | `paginationReadsAllPages` |
| BUG-008 | Seed không ghi GSI1, không kiểm tra quyền, ghi đè phòng | Seed chỉ ADMIN, ghi GSI1, Put có điều kiện | 709ff5f | `seedWritesGsi` |
| BUG-009 | Không chặn email trùng | Item `EMAIL#` + transaction có điều kiện | 709ff5f | `duplicateEmailRejected` |
| BUG-010 | Tổng tiền do client gửi | Server tính giá × số đêm | 709ff5f | `bookingTotalComputedOnServer` |
| BUG-011 | Xóa khách sạn để lại phòng | Chặn xóa khi còn booking chưa kết thúc; xóa kèm phòng | 709ff5f | `hotelAndRoomCrud` |
| BUG-012 | Lỗi nghiệp vụ trả 500 | `GlobalExceptionHandler` trả 400/401/403/404/409 | 709ff5f | nhiều ca trong `NoSqlIntegrationTest` |
| BUG-013 | Không có cách tạo ADMIN đầu tiên | `APP_ADMIN_EMAIL`, `APP_ADMIN_PASSWORD` | 709ff5f | `NoSqlIntegrationTest.setUp` |
| BUG-014 | Kiểm thử không gọi mã nghiệp vụ | 33 test đơn vị, 28 test tích hợp trên CSDL thật | bdced46, 9d3235e, 890d5e3 |  |
| BUG-015 | Mã không dùng: `i18n.js` không được nạp, `recentHotels` không hiển thị, `clearHotelCache`, `parseToken`, hai phương thức repository không được gọi | `clearHotelCache` được dùng khi quản trị sửa dữ liệu; `parseToken`, `i18n.js`, `recentHotels` và hai phương thức repository không dùng đã được gỡ | 709ff5f |  |

## Lỗi phát hiện khi kiểm chứng sau khi sửa

| Mã | Lỗi | Xử lý | Commit | Kiểm thử hồi quy |
|---|---|---|---|---|
| BUG-016 | Hủy booking đã thanh toán vẫn để `paymentStatus = paid` | Chuyển sang `refund_pending` trong cùng transaction; khôi phục booking thì trở lại `paid`; giao diện hiện "Chờ hoàn tiền" | 9d3235e | `cancelPaidBookingMarksRefundPending` |
| BUG-017 | Thư mục sao lưu cấu hình có `..` thì tải về và khôi phục theo tên luôn trả 404 | Chuẩn hóa đường dẫn thư mục | 890d5e3 | `BackupServiceTest` |
| BUG-018 | `init.js` ban đầu chạy bằng `mongosh --file` không tạo gì (mongosh 2.x); chạy lại thì nhân đôi dữ liệu mẫu | Thay bằng `01_init_collections.js` chạy được bằng `--file`, chạy lặp an toàn | 282e8d5 | Chạy script trên MongoDB 7.0 |
| BUG-019 | Dashboard quản trị: thẻ "Booking tháng" và "Doanh thu tháng" hiển thị tổng mọi booking chưa hủy (không lọc theo tháng) | API dashboard trả thêm `monthBookings`, `monthRevenue`, `monthPaidRevenue` theo tháng nhận phòng hiện tại, bỏ booking đã hủy (cùng định nghĩa `/admin/revenue`); giữ các trường cũ; nhãn thẻ ghi rõ "theo ngày nhận phòng" | d01619c | `DashboardServiceTest`, `dashboardAndRevenue` (tích hợp), `tests/e2e/bug019_dashboard_check.py` |

Không còn lỗi mở đã biết.

## Bộ dữ liệu demo

- `dynamodb/02_seed_data.py` nạp bộ dữ liệu cố định 817 item: 18 khách sạn ở 8 thành phố, 76 phòng, 41 người dùng, 325 booking từ 06/2026 đến 03/2027, trạng thái nhất quán với ngày 18/12/2026.
- `mongodb/05_seed_reviews_feedbacks.py` sinh 127 review và 41 góp ý từ chính booking trong DynamoDB; `redis/04_rebuild_leaderboard.py` dựng leaderboard từ số booking.
- Script kiểm tra chỉ đọc: `dynamodb/05_verify_data_integrity.py` (10 ràng buộc), `mongodb/06_verify_cross_store.py` (5 ràng buộc giữa ba CSDL), `mongodb/07_aggregation_full_dataset.js` (5 truy vấn tổng hợp).

## Bổ sung khác

- `docker-compose.yml`: DynamoDB Local, MongoDB (27018), Redis, CSDL kiểm thử, công cụ GUI.
- Cấu hình qua biến môi trường; không có khóa thật trong mã nguồn.
- Đánh giá chỉ dành cho khách đã đặt phòng; tổng hợp điểm bằng aggregation MongoDB.
- Sao lưu định dạng v2 (giữ kiểu dữ liệu), tải về, tải lên để khôi phục, khôi phục idempotent.
- Quên mật khẩu bằng OTP lưu trong Redis (TTL 5 phút, tối đa 5 lần thử, dùng một lần).
- Doanh thu theo khách sạn dùng Query GSI1 thay cho Scan.
- Gỡ file `backup-hotel-booking.json` chứa mật khẩu mẫu dạng rõ khỏi cây thư mục (vẫn còn trong lịch sử git, commit 90004c5).
