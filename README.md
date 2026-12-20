# Hotel Booking: hệ thống đặt phòng khách sạn trên DynamoDB, MongoDB và Redis

Đồ án môn Cơ sở dữ liệu NoSQL. Website đặt phòng khách sạn gồm phía khách hàng và khu quản trị. Mỗi hệ NoSQL giữ một vai trò riêng:

| Hệ NoSQL | Vai trò | Dữ liệu |
|---|---|---|
| Amazon DynamoDB (DynamoDB Local) | CSDL chính, thiết kế một bảng | Người dùng, khách sạn, phòng, booking, khóa đêm phòng, nhật ký quản trị |
| MongoDB | Dữ liệu dạng văn bản, truy vấn tổng hợp | Đánh giá (`reviews`), góp ý (`hotel_feedbacks`) |
| Redis | Dữ liệu tạm có thời hạn, xếp hạng | Cache tìm kiếm (TTL 5 phút), bảng xếp hạng khách sạn (Sorted Set), OTP đặt lại mật khẩu (TTL 5 phút) |

Công nghệ: Java 21, Spring Boot 4.1, AWS SDK for Java v2, Spring Data MongoDB, Spring Data Redis, spring-security-crypto (BCrypt), HTML/CSS/JavaScript.

## 1. Chạy nhanh bằng Docker

Yêu cầu: Docker Desktop, JDK 21. Maven Wrapper có sẵn trong dự án.

```bash
docker compose up -d                    # DynamoDB Local :8000, MongoDB :27018, Redis :6379
./mvnw spring-boot:run                  # Windows: mvnw.cmd spring-boot:run
```

Khi khởi động, ứng dụng tự tạo bảng `HotelBooking` (kèm GSI1) nếu chưa có, tạo chỉ mục MongoDB và chuyển đổi dữ liệu cũ (băm mật khẩu dạng rõ, bổ sung GSI, khóa đêm).

Nạp dữ liệu mẫu (tùy chọn): xem `scripts/README.md`, hoặc chạy `tests/e2e/seed_demo_data.sh` sau khi ứng dụng đã chạy. Tài khoản mẫu: `admin.demo@example.test`, `an.demo@example.test`, `binh.demo@example.test`, mật khẩu `Demo#2026` (chỉ dùng cho môi trường thử).

Mở http://localhost:8080 (khách hàng) và http://localhost:8080/admin.html (quản trị).

Công cụ GUI xem dữ liệu: `docker compose --profile gui up -d` rồi mở dynamodb-admin http://localhost:8002, mongo-express http://localhost:8081, RedisInsight http://localhost:5540.

MongoDB được ánh xạ ra cổng 27018 để không đụng MongoDB cài sẵn trên máy ở 27017.

## 2. Biến môi trường

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `APP_DYNAMODB_ENDPOINT` | `http://localhost:8000` | Endpoint DynamoDB |
| `APP_MONGODB_URI` | `mongodb://localhost:27018/hotel_booking` | Chuỗi kết nối MongoDB |
| `APP_REDIS_HOST`, `APP_REDIS_PORT` | `localhost`, `6379` | Redis |
| `APP_AUTH_SECRET` | rỗng (sinh ngẫu nhiên mỗi lần chạy) | Khóa ký token. Đặt cố định để token còn hiệu lực sau khi khởi động lại |
| `APP_ADMIN_EMAIL`, `APP_ADMIN_PASSWORD` | rỗng | Tạo tài khoản ADMIN đầu tiên nếu email chưa tồn tại |
| `APP_OTP_EXPOSE` | `true` | Trả OTP trong phản hồi (chỉ để demo, vì chưa gửi email thật). Đặt `false` khi triển khai |
| `APP_BACKUP_DIR` | `backups` | Thư mục chứa file sao lưu |
| `CLOUDINARY_CLOUD_NAME`, `CLOUDINARY_API_KEY`, `CLOUDINARY_API_SECRET` | rỗng | Tải ảnh lên Cloudinary; không cấu hình thì API tải ảnh trả 503 |

Không đưa khóa thật vào mã nguồn hay file cấu hình được commit.

## 3. Thiết kế dữ liệu DynamoDB (một bảng `HotelBooking`)

| Thực thể | PK | SK | GSI1PK / GSI1SK |
|---|---|---|---|
| Người dùng | `USER#{userId}` | `META` | |
| Ràng buộc email duy nhất | `EMAIL#{email}` | `META` | |
| Khách sạn | `HOTEL#{hotelId}` | `META` | `CITY#{city}` / `HOTEL#{hotelId}` |
| Phòng | `HOTEL#{hotelId}` | `ROOM#{roomId}` | |
| Booking | `GUEST#{userId}` | `BOOKING#{bookingId}` | `HOTEL#{hotelId}` / `CHECKIN#{ngày}#{bookingId}` |
| Khóa đêm phòng | `ROOMLOCK#{hotelId}#{roomId}` | `NIGHT#{yyyy-MM-dd}` | |
| Nhật ký quản trị | `AUDIT` | `LOG#{thời điểm}#{id}` | |

Mẫu truy cập chính:
- Phòng của khách sạn: Query `PK = HOTEL#x AND begins_with(SK, 'ROOM#')`.
- Khách sạn theo thành phố: Query GSI1 `CITY#...`.
- Booking của khách sạn theo ngày (doanh thu): Query GSI1 `HOTEL#x` với `GSI1SK BETWEEN`.
- Phòng trống theo ngày: Query khóa đêm `ROOMLOCK#...` trong khoảng ngày.

Chống đặt trùng: đặt phòng là một `TransactWriteItems` gồm ConditionCheck phòng, Put booking và một Put khóa cho mỗi đêm với `attribute_not_exists(PK)`. Hai yêu cầu đặt cùng đêm thì chỉ một transaction thành công. Hủy booking xóa khóa đêm trong cùng transaction. Tổng tiền do server tính (giá × số đêm).

## 4. Bảo mật

- Mật khẩu băm BCrypt (cost 10); không lưu, không trả về, không sao lưu mật khẩu dạng rõ.
- Token: chuỗi `v1.payload.chữ ký` ký HMAC-SHA256, hết hạn sau 8 giờ. Đây không phải JWT.
- Mỗi yêu cầu, vai trò và trạng thái khóa tài khoản được đọc lại từ DynamoDB. Tài khoản bị khóa mất quyền ngay; vai trò thay đổi có hiệu lực ngay.
- Phân quyền ở server (`AuthInterceptor`): API quản trị yêu cầu ADMIN; booking, đánh giá, góp ý yêu cầu đăng nhập; khách chỉ thao tác booking của chính mình.
- Chỉ khách đã có booking (chưa hủy) tại khách sạn mới được đánh giá khách sạn đó.

## 5. Sao lưu và khôi phục

Quản trị viên tạo bản sao lưu (DynamoDB dạng JSON có kiểu, MongoDB dạng Extended JSON, leaderboard Redis), tải về, và khôi phục từ file trên server hoặc file tải lên. Khôi phục là upsert, chạy lại không nhân bản dữ liệu. Chỉ khôi phục vào môi trường thử hoặc môi trường mới, không khôi phục đè lên CSDL đang có dữ liệu thật khi chưa có bản sao lưu của chính nó.

## 6. Kiểm thử

```bash
./mvnw test                                            # 33 test đơn vị + 1 kiểm tra khởi động ứng dụng
docker compose --profile test up -d dynamodb-test      # DynamoDB in-memory cổng 8001 cho kiểm thử tích hợp
./mvnw test -Dit=true                                  # thêm 28 test tích hợp HTTP trên DynamoDB, MongoDB, Redis thật
```

Kiểm thử tích hợp dùng CSDL tách biệt: DynamoDB 8001, MongoDB database `hotel_booking_it`, Redis database 1. Kiểm thử giao diện end-to-end, chụp công cụ GUI và kiểm chứng sao lưu/khôi phục nằm trong `tests/e2e/`.

## 7. Cấu trúc thư mục

```text
src/main/java/com/hotel/booking/
  config/       DynamoDbConfig, Tables (mẫu khóa), DatabaseInitializer (tạo bảng, chỉ mục, migration, admin đầu tiên)
  security/     PasswordService, TokenService, AuthInterceptor, WebConfig
  controller/   REST API
  service/      Nghiệp vụ: Auth, Booking, Backup, Revenue, Dashboard, Review, Feedback, Redis, Audit, Maintenance
  common/       ApiException, GlobalExceptionHandler, DynamoUtils (phân trang Scan/Query)
src/main/resources/static/   Giao diện HTML/CSS/JS
scripts/                     Script DynamoDB, MongoDB, Redis (xem scripts/README.md)
tests/e2e/                   Kiểm thử giao diện, chụp GUI, kiểm chứng sao lưu/khôi phục
docker-compose.yml           DynamoDB Local, MongoDB, Redis, công cụ GUI
```

## 8. Các API chính

| Nhóm | API |
|---|---|
| Tài khoản | `POST /auth/register`, `POST /auth/login`, `GET /auth/me`, `POST /auth/forgot-password`, `POST /auth/reset-password` |
| Khách sạn | `GET /hotels?city=`, `GET /hotels/{id}`, `GET /hotels/{id}/rooms`, `GET /hotels/{id}/rooms/available?checkIn=&checkOut=`, `GET /hotels/search` |
| Booking | `POST /bookings`, `GET /bookings/guest/{userId}`, `PUT /bookings/{id}/cancel`, `PUT /bookings/{id}/pay?paymentMethod=` |
| Đánh giá, góp ý | `POST /reviews`, `GET /reviews/hotel/{id}`, `GET /reviews/hotel/{id}/summary`, `POST /feedbacks` |
| Quản trị | `/admin/hotels`, `/admin/hotels/{id}/rooms`, `GET /bookings`, `PUT /bookings/{id}/status`, `/admin/users`, `/admin/feedbacks`, `/admin/revenue`, `/admin/dashboard`, `/admin/audit`, `/admin/seed` |
| Sao lưu | `GET /admin/backup`, `GET /admin/backups`, `GET /admin/backup/download`, `POST /admin/restore`, `POST /admin/restore/upload` |
| Redis | `GET /redis/leaderboard/top`, `POST /redis/leaderboard/{hotelId}` (ADMIN), `POST /redis/otp/send`, `POST /redis/otp/verify` |

## 9. Hạn chế đã biết

- Thanh toán là mô phỏng; hủy booking đã thanh toán chỉ chuyển sang "chờ hoàn tiền", chưa có quy trình hoàn tiền.
- OTP được trả trong phản hồi để demo vì chưa tích hợp gửi email.
- Tìm kiếm không theo thành phố và thống kê toàn hệ thống dùng Scan có phân trang; phù hợp quy mô đồ án, cần thêm chỉ mục nếu dữ liệu lớn.
- Token không thu hồi được trước khi hết hạn (trừ khi khóa tài khoản).
- Lịch sử booking sắp theo mã booking vì `SK = BOOKING#{bookingId}`; muốn sắp theo thời gian cần SK chứa thời điểm đặt hoặc sắp xếp ở ứng dụng.

Lịch sử thay đổi: xem `CHANGELOG.md`.
