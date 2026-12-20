#!/usr/bin/env bash
# Kiểm chứng Import/Export cho 3 hệ NoSQL. Chỉ ĐỌC dữ liệu nguồn; ghi vào đích tách biệt rồi dọn đích.
#  - DynamoDB: Scan bảng HotelBooking (cổng 8000) -> JSON có kiểu -> nạp vào bảng HotelBooking_ImportTest trên DynamoDB kiểm thử (8001)
#  - MongoDB : mongoexport reviews/hotel_feedbacks (JSON, CSV) -> mongoimport vào database hotel_booking_import_test
#  - Redis   : xuất leaderboard:hotels -> nạp vào khóa importtest:leaderboard ở database 15
# Usage: bash import_export_verify.sh <thư mục kết quả>
set -u
OUT="${1:?thư mục kết quả}"
mkdir -p "$OUT"
PASS=0; FAIL=0
check() { if [ "$2" = "$3" ]; then echo "PASS  $1: $2"; PASS=$((PASS+1)); else echo "FAIL  $1: nguồn=$2 đích=$3"; FAIL=$((FAIL+1)); fi; }
echo "Bắt đầu: $(date -Iseconds)"

echo "== MongoDB =="
M=hotel-booking-mongo-1
for c in reviews hotel_feedbacks; do
  docker exec $M mongoexport --quiet --db hotel_booking --collection $c --jsonArray --out /tmp/$c.json
  docker cp $M:/tmp/$c.json "$OUT/mongo_$c.json" >/dev/null
done
docker exec $M mongoexport --quiet --db hotel_booking --collection reviews --type=csv --fields hotelId,userId,stars,comment,status --out /tmp/reviews.csv
docker cp $M:/tmp/reviews.csv "$OUT/mongo_reviews.csv" >/dev/null
docker exec $M mongosh --quiet hotel_booking_import_test --eval 'db.dropDatabase()' >/dev/null
for c in reviews hotel_feedbacks; do
  docker exec $M mongoimport --quiet --db hotel_booking_import_test --collection $c --jsonArray --file /tmp/$c.json
  SRC=$(docker exec $M mongosh --quiet hotel_booking --eval "db.$c.countDocuments()")
  DST=$(docker exec $M mongosh --quiet hotel_booking_import_test --eval "db.$c.countDocuments()")
  check "MongoDB $c số document" "$SRC" "$DST"
  SH=$(docker exec $M mongosh --quiet hotel_booking --eval "JSON.stringify(db.$c.find().sort({_id:1}).toArray().map(d=>EJSON.stringify(d)))" | sha256sum | cut -c1-16)
  DH=$(docker exec $M mongosh --quiet hotel_booking_import_test --eval "JSON.stringify(db.$c.find().sort({_id:1}).toArray().map(d=>EJSON.stringify(d)))" | sha256sum | cut -c1-16)
  check "MongoDB $c nội dung (sha256 toàn bộ document)" "$SH" "$DH"
done
LINES=$(($(wc -l < "$OUT/mongo_reviews.csv")-1))
SRC=$(docker exec $M mongosh --quiet hotel_booking --eval "db.reviews.countDocuments()")
check "MongoDB reviews CSV số dòng dữ liệu" "$SRC" "$LINES"
docker exec $M mongosh --quiet hotel_booking_import_test --eval 'db.dropDatabase()' >/dev/null
docker exec $M rm -f /tmp/reviews.json /tmp/hotel_feedbacks.json /tmp/reviews.csv
echo "Đã xóa database hotel_booking_import_test"

echo "== DynamoDB =="
python "$(dirname "$0")/ddb_export_import.py" "$OUT" && PASS=$((PASS+3)) || FAIL=$((FAIL+1))

echo "== Redis =="
R=hotel-booking-redis-1
docker exec $R redis-cli --raw ZRANGE leaderboard:hotels 0 -1 WITHSCORES > "$OUT/redis_leaderboard_export.txt"
docker exec $R redis-cli -n 15 DEL importtest:leaderboard >/dev/null
paste - - < "$OUT/redis_leaderboard_export.txt" | while read m s; do docker exec $R redis-cli -n 15 ZADD importtest:leaderboard "$s" "$m" >/dev/null; done
A=$(docker exec $R redis-cli --raw ZRANGE leaderboard:hotels 0 -1 WITHSCORES | sha256sum | cut -c1-16)
B=$(docker exec $R redis-cli -n 15 --raw ZRANGE importtest:leaderboard 0 -1 WITHSCORES | sha256sum | cut -c1-16)
check "Redis leaderboard (thành viên + điểm)" "$A" "$B"
echo "Số phần tử: $(docker exec $R redis-cli ZCARD leaderboard:hotels)"
docker exec $R redis-cli -n 15 DEL importtest:leaderboard >/dev/null
echo "Đã xóa khóa importtest:leaderboard (database 15)"

echo "Tổng: PASS=$PASS FAIL=$FAIL  Kết thúc: $(date -Iseconds)"
