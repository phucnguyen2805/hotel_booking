#!/usr/bin/env bash
# Nạp bộ dữ liệu demo nhất quán cho ba CSDL (DynamoDB 8000, MongoDB 27018 database hotel_booking, Redis 6379 db 0).
# Chạy sau reset_demo_data.sh. Mọi bước chạy lặp an toàn; bước nào sai thì dừng (set -e).
set -e
S="$(cd "$(dirname "$0")/../../scripts" && pwd)"
DDB=http://localhost:8000
MONGO=mongodb://localhost:27018

# 1. Bảng DynamoDB (giống dynamodb/create-table.txt) nếu chưa có
python - "$DDB" <<'PY'
import sys, boto3
d = boto3.client("dynamodb", endpoint_url=sys.argv[1], region_name="us-east-1",
                 aws_access_key_id="local", aws_secret_access_key="local")
if "HotelBooking" not in d.list_tables()["TableNames"]:
    A = lambda n: {"AttributeName": n, "AttributeType": "S"}
    K = lambda h, r: [{"AttributeName": h, "KeyType": "HASH"}, {"AttributeName": r, "KeyType": "RANGE"}]
    d.create_table(TableName="HotelBooking", AttributeDefinitions=[A("PK"), A("SK"), A("GSI1PK"), A("GSI1SK")],
                   KeySchema=K("PK", "SK"), BillingMode="PAY_PER_REQUEST",
                   GlobalSecondaryIndexes=[{"IndexName": "GSI1", "KeySchema": K("GSI1PK", "GSI1SK"),
                                            "Projection": {"ProjectionType": "ALL"}}])
    d.get_waiter("table_exists").wait(TableName="HotelBooking")
    print("DynamoDB: đã tạo bảng HotelBooking")
else:
    print("DynamoDB: bảng HotelBooking đã có")
PY

# 2. DynamoDB: nạp dữ liệu rồi kiểm tra toàn vẹn
(cd "$S/dynamodb" && python 02_seed_data.py --endpoint "$DDB" && python 05_verify_data_integrity.py --endpoint "$DDB" | tail -1)

# 3. MongoDB: collection, chỉ mục, $jsonSchema; đánh giá và góp ý sinh từ booking
(cd "$S/mongodb" && mongosh "$MONGO" --quiet --file 01_init_collections.js \
  && APPLY_VALIDATOR=1 mongosh "$MONGO" --quiet --file 02_indexes_validation.js | tail -1 \
  && python 05_seed_reviews_feedbacks.py --ddb "$DDB" --mongo "$MONGO")

# 4. Redis: leaderboard tính lại từ DynamoDB
(cd "$S/redis" && python 04_rebuild_leaderboard.py --ddb "$DDB" --db 0)
