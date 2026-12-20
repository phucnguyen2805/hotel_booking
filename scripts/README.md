# Script NoSQL của Hotel Booking

Ba thư mục ứng với ba hệ NoSQL ứng dụng sử dụng: tạo CSDL, nạp dữ liệu, truy vấn và kiểm tra tính toàn vẹn của dữ liệu. Mỗi script tự in `PASS`/`FAIL` cho từng bước và trả mã thoát khác 0 nếu có bước sai.

Mọi script chỉ chạy trên máy cục bộ. Script DynamoDB từ chối endpoint không phải localhost. Script Redis chỉ dùng database được chỉ định và chỉ xóa đúng các khóa nó tạo.

## Chuẩn bị

```bash
docker compose up -d dynamodb mongo redis        # DynamoDB 8000, MongoDB 27018, Redis 6379
pip install boto3 bcrypt pymongo redis           # cho script Python
npm install -g mongosh                           # hoặc dùng mongosh trong container mongo
```

## DynamoDB (`dynamodb/`)

| Tệp | Nội dung | Lệnh |
|---|---|---|
| create-table.txt | Tạo bảng `HotelBooking` (PK, SK), GSI1 (GSI1PK, GSI1SK), PAY_PER_REQUEST | chạy lệnh `aws dynamodb create-table ...` trong tệp |
| 02_seed_data.py | Bộ dữ liệu demo 817 item, xem mục "Bộ dữ liệu demo". Put có điều kiện nên chạy lại không ghi đè | `python 02_seed_data.py --endpoint http://localhost:8000` |
| 03_basic_queries.py | DescribeTable, GetItem có ProjectionExpression, Query `begins_with`, Query sắp xếp ngược, Put/Update/Delete | `python 03_basic_queries.py` |
| 04_advanced_queries.py | Query GSI1 theo thành phố và theo khoảng ngày, phân trang `LastEvaluatedKey`, Scan + Filter, transaction chặn email trùng, transaction đặt phòng và khóa đêm, transaction bị hủy khi trùng đêm, UpdateItem có điều kiện, transaction hủy, BatchGetItem | `python 04_advanced_queries.py` |
| 05_verify_data_integrity.py | Chỉ đọc. 10 kiểm tra DI-01 đến DI-10: phân loại item, email duy nhất, chỉ có mật khẩu BCrypt, khóa GSI1, phòng mồ côi, tham chiếu và tổng tiền của booking, trạng thái theo ngày, không trùng đêm, khóa đêm khớp booking confirmed, phân bố theo tháng | `python 05_verify_data_integrity.py [--today 2026-12-18]` |

`03` và `04` kiểm tra kết quả cụ thể của bộ dữ liệu do `02` nạp (ví dụ DA-01 tìm "Đà Nẵng" ra H01, H04, H10), nên phải chạy trên bảng chỉ chứa dữ liệu của `02`. Mỗi lần chạy, hai script ghi `result_03_basic_queries.json`, `result_04_advanced_queries.json` vào thư mục hiện tại; các tệp này không đưa vào git.

Lưu ý về thiết kế khóa (DQ-05): booking lưu với `SK = BOOKING#<mã>` và mã sinh ngẫu nhiên, nên Query `ScanIndexForward=false` trả lịch sử theo thứ tự mã booking, không theo thời gian đặt. Muốn sắp theo thời gian ngay trong DynamoDB cần đổi khóa, ví dụ `SK = BOOKING#<createdAt>#<mã>`, hoặc sắp xếp ở tầng ứng dụng.

Biến `SEED_PASSWORD` đặt mật khẩu cho tài khoản mẫu (mặc định `Demo#2026`, chỉ dùng cho môi trường thử). Email mẫu: `admin.demo@example.test`, `an.demo@example.test`, `binh.demo@example.test`, `chau.demo@example.test`.

## MongoDB (`mongodb/`)

| Tệp | Nội dung | Lệnh |
|---|---|---|
| 01_init_collections.js | Tạo 2 collection, chạy lặp an toàn | `mongosh "mongodb://localhost:27018" --file 01_init_collections.js` |
| 02_indexes_validation.js | Tạo 3 chỉ mục giống ứng dụng; tùy chọn `APPLY_VALIDATOR=1` thêm `$jsonSchema` | `mongosh ... --file 02_indexes_validation.js` |
| 03_crud_queries.js | insertMany, find có lọc/chiếu/sắp xếp/phân trang, `$regex`, updateOne, updateMany, deleteOne, distinct, `explain` xác nhận dùng chỉ mục | `mongosh ... --file 03_crud_queries.js` |
| 04_aggregation.js | `$group` điểm trung bình, phân bố sao, thống kê theo tháng, `$lookup`, `$facet`, `$bucket` | `mongosh ... --file 04_aggregation.js` |
| 05_seed_reviews_feedbacks.py | Đọc booking từ DynamoDB rồi sinh review và góp ý khớp với booking (xem "Bộ dữ liệu demo"). Upsert theo `_seedKey`, chạy lặp không nhân bản; chỉ nhận MongoDB cục bộ | `python 05_seed_reviews_feedbacks.py` |
| 06_verify_cross_store.py | Chỉ đọc. 5 kiểm tra XS-01 đến XS-05 giữa DynamoDB, MongoDB và Redis | `python 06_verify_cross_store.py` |
| 07_aggregation_full_dataset.js | Chỉ đọc. 5 pipeline trên toàn bộ dữ liệu: theo thành phố (`$addToSet`, `$size`), top khách sạn có từ 5 review, `$unwind` tags, theo tháng (`$dateToString` múi giờ Việt Nam), góp ý theo loại và trạng thái (`$dateDiff`, `$cond`). Mỗi pipeline có kiểm tra chéo bằng `countDocuments`/`distinct`. Chạy trên bộ dữ liệu do `05` nạp | `mongosh ... --file 07_aggregation_full_dataset.js` |

Biến `MONGO_DB` chọn database (mặc định `hotel_booking`). Dữ liệu của `03` mang nhãn `seedTag: "script-demo"`; script chỉ xóa document có nhãn này.

## Redis (`redis/`)

| Tệp | Nội dung | Lệnh |
|---|---|---|
| 02_redis_commands.txt | Lệnh theo đúng khóa ứng dụng dùng: cache tìm kiếm có TTL và xóa bằng SCAN, leaderboard Sorted Set, OTP có bộ đếm số lần thử, EXPIRE/PERSIST/PTTL | `grep -v '^#' 02_redis_commands.txt \| redis-cli -n 15` |
| 03_verify_redis.py | 11 kiểm tra tự động, gồm hết hạn thật sau TTL | `python 03_verify_redis.py --port 6379 --db 15` |
| 04_rebuild_leaderboard.py | Dựng lại `leaderboard:hotels` từ số booking không hủy trong DynamoDB (DEL + ZADD trong MULTI), rồi đối chiếu lại | `python 04_rebuild_leaderboard.py --db 0` |

Ứng dụng và các script dùng `SCAN`, không dùng `KEYS *` (lệnh duyệt toàn bộ khóa, chặn server).

## Bộ dữ liệu demo

`tests/e2e/seed_demo_data.sh` nạp theo thứ tự: DynamoDB `02` rồi kiểm tra `05`; MongoDB `01`, `02` (có validator), `05`; Redis `04`. Dữ liệu sinh bằng bộ số ngẫu nhiên có hạt giống cố định (`random.Random(2026)`) và mốc "hôm nay" 18/12/2026, nên mỗi lần nạp cho ra cùng một bộ dữ liệu.

| Hệ | Nội dung |
|---|---|
| DynamoDB, 817 item | 41 người dùng (1 ADMIN, 40 khách; mỗi người một item `EMAIL#`), 18 khách sạn ở 8 thành phố (có số điện thoại, tiện ích dạng List, mô tả), 76 phòng, 325 booking, 315 khóa đêm, 1 nhật ký |
| Booking | Nhận phòng từ 06/2026 đến 03/2027. Đã trả phòng: completed, đã thanh toán (190) hoặc đã hủy. Đang ở: confirmed, đã thanh toán. Sắp tới: confirmed (41 đã thanh toán, 62 chưa) hoặc đã hủy (32 booking hủy, 7 trong số đó chờ hoàn tiền). Không có hai booking không hủy trùng phòng trùng đêm; chỉ booking confirmed có khóa đêm. Giá phòng theo loại phòng, hạng sao và thành phố; tổng tiền = giá × số đêm |
| MongoDB | 127 review, chỉ từ booking completed, ghi sau ngày trả phòng, mỗi booking tối đa 1 review (5 sao: 26, 4 sao: 54, 3 sao: 29, 2 sao: 15, 1 sao: 3; review 1 sao để trạng thái hidden); 18/18 khách sạn có review. 41 góp ý gắn với booking không hủy, có loại và trạng thái xử lý |
| Redis | `leaderboard:hotels` = số booking không hủy của từng khách sạn, dựng từ DynamoDB |

Dữ liệu lõi mà kịch bản demo và kiểm thử dùng: tài khoản A001, U001–U003, khách sạn H01–H04 với 9 phòng ban đầu, booking BDEMO001–BDEMO005. Tài khoản sinh thêm có email dạng `ten.hoNN@example.test`, cùng mật khẩu `SEED_PASSWORD`.

## Kết quả chạy (18/12/2026)

DynamoDB Local 2.6.1, MongoDB 7.0, Redis 7.4 trên Docker.

| Script | Kết quả |
|---|---|
| create-table.txt (AWS CLI) | Bảng và GSI1 ACTIVE, PAY_PER_REQUEST |
| 02_seed_data.py (chạy 2 lần) | Lần 1 tạo 817 item; lần 2 tạo 0, bỏ qua 817 |
| 05_verify_data_integrity.py | 10/10 PASS |
| 03_basic_queries.py | 7/7 PASS |
| 04_advanced_queries.py | 10/10 PASS |
| 01_init_collections.js, 02_indexes_validation.js | Tạo 2 collection; 4/4 PASS |
| 03_crud_queries.js | 11/11 PASS |
| 04_aggregation.js | 6/6 PASS |
| 06_verify_cross_store.py | 5/5 PASS |
| 07_aggregation_full_dataset.js | 5/5 PASS |
| 02_redis_commands.txt | 34 lệnh, kết quả đúng như chú thích |
| 03_verify_redis.py | 11/11 PASS |
| 04_rebuild_leaderboard.py | 18 khách sạn, khớp DynamoDB |
