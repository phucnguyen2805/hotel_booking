# Kiểm thử end-to-end và minh chứng

Trên Windows chạy bằng Git Bash thì đặt `MSYS_NO_PATHCONV=1` trước `import_export_verify.sh`, nếu không đường dẫn `/tmp` trong lệnh `docker exec` bị đổi thành đường dẫn Windows.

Yêu cầu: `pip install playwright boto3 pymongo redis requests bcrypt` và `playwright install chromium`; bộ Docker demo đang chạy (`docker compose --profile gui up -d`).

| Script | Việc làm |
|---|---|
| reset_demo_data.sh | Xóa dữ liệu của bộ Docker demo (chỉ dùng cho môi trường demo) |
| seed_demo_data.sh | Nạp bộ dữ liệu demo bằng các script trong `scripts/` (tự tạo bảng nếu chưa có): DynamoDB 817 item rồi kiểm tra toàn vẹn, MongoDB 127 review và 41 góp ý khớp booking, dựng lại leaderboard Redis. Mô tả ở `scripts/README.md`, mục "Bộ dữ liệu demo" |
| e2e_ui.py `<thư mục kết quả>` | 28 bước qua giao diện: tìm kiếm, đăng ký, đăng nhập, đặt phòng, thanh toán, đặt trùng, đánh giá, góp ý, hủy, OTP, phân quyền, quản trị, sao lưu. Ghi dữ liệu thử (tài khoản, booking, review, góp ý) vào CSDL demo: chạy lại `reset_demo_data.sh` và `seed_demo_data.sh` sau khi chạy nếu cần dữ liệu sạch |
| gui_screens.py `<thư mục kết quả>` | Chụp dynamodb-admin, mongo-express, RedisInsight với truy vấn cơ bản và nâng cao |
| backup_restore_verify.py `<thư mục kết quả>` | Sao lưu từ ứng dụng 8080, khôi phục vào ứng dụng 8091 có CSDL rỗng riêng, so sánh từng item/document |
| bug019_dashboard_check.py `<thư mục kết quả>` | Đọc thẻ "Booking/Doanh thu tháng này" trên dashboard, so với Scan DynamoDB (booking không hủy, nhận phòng trong tháng hiện tại). Chỉ đọc dữ liệu |
| import_export_verify.sh `<thư mục kết quả>` | Xuất dữ liệu DynamoDB (Scan, JSON có kiểu), MongoDB (mongoexport JSON/CSV), Redis (leaderboard); nạp vào đích tách biệt (DynamoDB 8001, database `hotel_booking_import_test`, Redis db 15), so sánh rồi xóa đích. Gọi `ddb_export_import.py` |

Tài khoản mẫu (sau `seed_demo_data.sh`): `admin.demo@example.test`, `an.demo@example.test`, `binh.demo@example.test`, `chau.demo@example.test`, mật khẩu `Demo#2026` (chỉ dùng cho môi trường thử).

Ngoài 4 tài khoản trên còn 37 tài khoản khách sinh thêm (`ten.hoNN@example.test`), cùng mật khẩu.
