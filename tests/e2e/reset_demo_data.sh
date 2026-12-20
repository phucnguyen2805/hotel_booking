#!/usr/bin/env bash
# Xóa dữ liệu của bộ Docker demo (DynamoDB 8000, MongoDB 27018 database hotel_booking, Redis 6379 database 0).
# CHỈ dùng cho môi trường demo/kiểm thử; không chạy trên CSDL có dữ liệu thật.
# Sau khi chạy: chạy seed_demo_data.sh (tự tạo lại bảng nếu chưa có).
set -e
python - <<'PY'
import boto3
d = boto3.client("dynamodb", endpoint_url="http://localhost:8000", region_name="us-east-1",
                 aws_access_key_id="local", aws_secret_access_key="local")
if "HotelBooking" in d.list_tables()["TableNames"]:
    d.delete_table(TableName="HotelBooking")
    d.get_waiter("table_not_exists").wait(TableName="HotelBooking")
print("DynamoDB: đã xóa bảng HotelBooking")
PY
mongosh mongodb://localhost:27018/hotel_booking --quiet --eval 'db.dropDatabase(); print("MongoDB: đã xóa database hotel_booking")'
docker exec hotel-booking-redis-1 redis-cli -n 0 FLUSHDB
