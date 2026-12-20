"""Kiểm tra nhất quán giữa ba CSDL (chỉ đọc): MongoDB và Redis so với DynamoDB.

Ba hệ không có ràng buộc tham chiếu chung, nên quy tắc nghiệp vụ được kiểm lại ở đây:
- Mọi review/góp ý trỏ tới khách sạn và người dùng có thật trong DynamoDB, userName khớp tên tài khoản.
- Review do script sinh gắn với booking completed của đúng người, đúng khách sạn, viết sau ngày trả phòng,
  mỗi booking tối đa một review. Review do ứng dụng tạo (không có bookingId) phải của khách có booking không hủy
  tại khách sạn đó (đúng quy tắc của ReviewService).
- Góp ý gắn với booking không hủy.
- leaderboard:hotels trong Redis = số booking không hủy của từng khách sạn.
- Chỉ mục và $jsonSchema của MongoDB đang bật.

Chạy: python 06_verify_cross_store.py [--ddb http://localhost:8000] [--mongo mongodb://localhost:27018] [--db hotel_booking] [--redis-db 0]
"""
import argparse
import sys
from collections import Counter
from datetime import datetime, timezone

import boto3
import redis
from pymongo import MongoClient

p = argparse.ArgumentParser()
p.add_argument("--ddb", default="http://localhost:8000")
p.add_argument("--mongo", default="mongodb://localhost:27018")
p.add_argument("--db", default="hotel_booking")
p.add_argument("--redis-db", type=int, default=0)
a = p.parse_args()

results = []


def step(code, title, expected, actual, ok):
    results.append(ok)
    print(f"\n[{code}] {title}\n  Kỳ vọng : {expected}\n  Thực tế : {actual}\n  Kết quả : {'PASS' if ok else 'FAIL'}")


ddb = boto3.client("dynamodb", endpoint_url=a.ddb, region_name="us-east-1",
                   aws_access_key_id="local", aws_secret_access_key="local")
items, kw = [], {"TableName": "HotelBooking"}
while True:
    r = ddb.scan(**kw)
    items += r["Items"]
    if "LastEvaluatedKey" not in r:
        break
    kw["ExclusiveStartKey"] = r["LastEvaluatedKey"]
g = lambda i, k: (i.get(k) or {}).get("S") or (i.get(k) or {}).get("N")
users = {g(i, "PK")[5:]: g(i, "name") for i in items if g(i, "PK").startswith("USER#") and g(i, "SK") == "META"}
hotels = {g(i, "PK")[6:] for i in items if g(i, "PK").startswith("HOTEL#") and g(i, "SK") == "META"}
bookings = {g(i, "bookingId"): i for i in items if g(i, "SK").startswith("BOOKING#")}
active_pairs = {(g(b, "guestId"), g(b, "hotelId")) for b in bookings.values() if g(b, "status") != "cancelled"}

db = MongoClient(a.mongo)[a.db]
reviews = list(db.reviews.find({}))
feedbacks = list(db.hotel_feedbacks.find({}))

bad = [str(d["_id"]) for d in reviews + feedbacks
       if d.get("hotelId") not in hotels or d.get("userId") not in users or d.get("userName") != users.get(d.get("userId"))]
step("XS-01", "Review và góp ý trỏ tới khách sạn, người dùng có thật; userName khớp tên tài khoản", "0 document lỗi",
     f"{len(reviews)} review, {len(feedbacks)} góp ý; lỗi: {bad[:5]}", not bad)

bad = []
per_booking = Counter(d["bookingId"] for d in reviews if d.get("bookingId"))
for d in reviews:
    bid = d.get("bookingId")
    if bid:
        b = bookings.get(bid)
        if b is None or g(b, "status") != "completed" or g(b, "guestId") != d["userId"] or g(b, "hotelId") != d["hotelId"]:
            bad.append(f"{bid}: booking không hợp lệ")
        elif d["createdAt"].replace(tzinfo=timezone.utc) < datetime.fromisoformat(g(b, "checkOut")).replace(tzinfo=timezone.utc):
            bad.append(f"{bid}: viết trước ngày trả phòng")
    elif (d.get("userId"), d.get("hotelId")) not in active_pairs:
        bad.append(f"{d['_id']}: người viết chưa đặt phòng tại khách sạn")
bad += [f"{bid}: {n} review" for bid, n in per_booking.items() if n > 1]
step("XS-02", "Review: chỉ khách đã ở (booking completed, đúng người, đúng khách sạn), sau ngày trả phòng, 1 review/booking",
     "0 lỗi", f"lỗi: {bad[:5]}", not bad)

bad = [str(d.get("bookingId")) for d in feedbacks
       if d.get("bookingId") and (d["bookingId"] not in bookings or g(bookings[d["bookingId"]], "status") == "cancelled")]
step("XS-03", "Góp ý gắn với booking không hủy", "0 lỗi", f"lỗi: {bad[:5]}", not bad)

rd = redis.Redis(port=6379, db=a.redis_db, decode_responses=True)
expect = Counter(g(b, "hotelId") for b in bookings.values() if g(b, "status") != "cancelled")
lb = {h: int(s) for h, s in rd.zrange("leaderboard:hotels", 0, -1, withscores=True)}
diff = {h: (lb.get(h), expect.get(h, 0)) for h in hotels if lb.get(h, 0) != expect.get(h, 0)}
step("XS-04", "Redis leaderboard:hotels = số booking không hủy của từng khách sạn trong DynamoDB", "0 khách sạn lệch",
     f"{len(lb)} khách sạn trong leaderboard; lệch (Redis, DynamoDB): {diff}", not diff)

idx = {c: [i["name"] for i in db[c].list_indexes()] for c in ("reviews", "hotel_feedbacks")}
val = {c["name"]: "validator" in c.get("options", {}) for c in db.list_collections()}
ok = "idx_hotel_createdAt" in idx["reviews"] and {"idx_status_createdAt", "idx_hotelId"} <= set(idx["hotel_feedbacks"]) \
    and val.get("reviews") and val.get("hotel_feedbacks")
step("XS-05", "MongoDB: đủ 3 chỉ mục, $jsonSchema bật cho cả hai collection", "có", {"indexes": idx, "validator": val}, ok)

print(f"\nTỔNG: {sum(results)}/{len(results)} PASS")
sys.exit(0 if all(results) else 1)
