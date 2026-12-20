"""Nạp đánh giá và góp ý vào MongoDB, sinh từ booking có thật trong DynamoDB (chạy sau dynamodb/02_seed_data.py).

Quy tắc nhất quán giữa hai CSDL:
- Đánh giá: chỉ cho booking đã hoàn thành (completed), mỗi booking tối đa một đánh giá, viết sau ngày trả phòng.
  userId, userName, hotelId, bookingId lấy đúng từ booking và tài khoản trong DynamoDB; city chép từ khách sạn
  (phi chuẩn hóa để thống kê theo thành phố không cần tra lại DynamoDB). tags là mảng từ khóa.
  Đánh giá 1 sao ở trạng thái hidden (đã được quản trị ẩn), còn lại approved.
- Góp ý: chỉ từ khách đang ở hoặc đã ở (booking không hủy, đã tới ngày nhận phòng); góp ý cũ phần lớn đã xử lý (done).
- Sinh bằng bộ sinh số có hạt giống cố định; mỗi document có _seedKey (rv-<booking>, fb-<booking>) và seedTag "demo-dataset".
  Ghi bằng upsert theo _seedKey nên chạy lại không nhân bản. Không chạm vào document do ứng dụng tạo.

Chạy: python 05_seed_reviews_feedbacks.py [--ddb http://localhost:8000] [--mongo mongodb://localhost:27018] [--db hotel_booking]
"""
import argparse
import random
import sys
from datetime import date, datetime, time, timedelta, timezone
from urllib.parse import urlparse

import boto3
from pymongo import MongoClient, UpdateOne

LOCAL = {"localhost", "127.0.0.1", "host.docker.internal"}
p = argparse.ArgumentParser()
p.add_argument("--ddb", default="http://localhost:8000")
p.add_argument("--mongo", default="mongodb://localhost:27018")
p.add_argument("--db", default="hotel_booking")
a = p.parse_args()
for url in (a.ddb, a.mongo):
    if urlparse(url).hostname not in LOCAL:
        sys.exit(f"TỪ CHỐI: {url} không phải máy cục bộ")

NOW = datetime(2026, 12, 18, 8, tzinfo=timezone.utc)
TODAY = NOW.date()
TAG = "demo-dataset"
rng = random.Random(2026)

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
hotels = {g(i, "PK")[6:]: (g(i, "city"), int(g(i, "stars"))) for i in items if g(i, "PK").startswith("HOTEL#") and g(i, "SK") == "META"}
bookings = sorted((i for i in items if g(i, "SK").startswith("BOOKING#")), key=lambda i: g(i, "bookingId"))
if not bookings:
    sys.exit("Chưa có booking trong DynamoDB: chạy dynamodb/02_seed_data.py trước")

COMMENTS = {
    5: ["Phòng sạch, nhân viên rất nhiệt tình", "Vị trí tuyệt vời, chắc chắn sẽ quay lại", "Bữa sáng ngon, view đẹp",
        "Đáng tiền, mọi thứ đều chu đáo", "Cả gia đình mình rất hài lòng"],
    4: ["Phòng thoáng, giá hợp lý", "Nhân viên thân thiện, phòng hơi nhỏ", "Vị trí thuận tiện, bữa sáng tạm được",
        "Sạch sẽ, yên tĩnh", "Nhận phòng nhanh, phòng giống ảnh"],
    3: ["Tạm ổn so với giá", "Phòng sạch nhưng cách âm chưa tốt", "Bữa sáng ít món", "Wifi lúc được lúc không",
        "Nhân viên dễ thương nhưng phục vụ chậm"],
    2: ["Phòng có mùi ẩm", "Máy lạnh kêu to, khó ngủ", "Hồ bơi đóng cửa không báo trước", "Phải chờ nhận phòng khá lâu"],
    1: ["Phòng bẩn, không như mô tả", "Thái độ lễ tân chưa tốt"],
}
GOOD = ["sạch sẽ", "vị trí đẹp", "nhân viên thân thiện", "bữa sáng ngon", "giá hợp lý", "yên tĩnh", "view đẹp"]
BAD = ["ồn", "phòng nhỏ", "wifi yếu", "phục vụ chậm", "cũ kỹ", "ẩm mốc"]
FEEDBACK = [("tiện nghi", "Wifi tầng {f} yếu, mong khách sạn kiểm tra"), ("ăn uống", "Đề nghị thêm món chay cho bữa sáng"),
            ("tiện nghi", "Thang máy hay dừng giữa chừng"), ("tiện nghi", "Nên có thêm ổ cắm cạnh giường"),
            ("dịch vụ", "Bãi giữ xe chật vào buổi tối"), ("tiện nghi", "Nước nóng phòng tắm tầng {f} yếu"),
            ("dịch vụ", "Mong có thêm dịch vụ đưa đón sân bay"), ("dịch vụ", "Lễ tân nên báo rõ giờ ăn sáng khi nhận phòng"),
            ("vệ sinh", "Khăn tắm nên thay hằng ngày"), ("ăn uống", "Cà phê buổi sáng nguội, mong cải thiện")]
MEAN = {3: 3.3, 4: 3.9, 5: 4.4}

reviews, feedbacks = [], []
for b in bookings:
    bid, uid, hid = g(b, "bookingId"), g(b, "guestId"), g(b, "hotelId")
    status, ci, co = g(b, "status"), date.fromisoformat(g(b, "checkIn")), date.fromisoformat(g(b, "checkOut"))
    city, hstars = hotels[hid]
    roll_review, roll_fb = rng.random(), rng.random()
    if status == "completed" and roll_review < 0.65:
        stars = max(1, min(5, round(rng.gauss(MEAN[hstars], 1.05))))
        at = datetime.combine(co, time(10), timezone.utc) + timedelta(days=rng.randint(0, 5), minutes=rng.randint(0, 600))
        if at <= NOW:
            tags = rng.sample(GOOD, rng.randint(1, 3)) if stars >= 4 else (
                rng.sample(GOOD, 1) + rng.sample(BAD, 1) if stars == 3 else rng.sample(BAD, rng.randint(1, 2)))
            reviews.append({"_seedKey": f"rv-{bid}", "hotelId": hid, "userId": uid, "userName": users[uid],
                            "bookingId": bid, "city": city, "stars": stars, "comment": rng.choice(COMMENTS[stars]),
                            "tags": tags, "status": "hidden" if stars == 1 else "approved",
                            "createdAt": at, "seedTag": TAG})
    if status != "cancelled" and ci <= TODAY and roll_fb < 0.2:
        at = datetime.combine(ci, time(14), timezone.utc) + timedelta(days=rng.randint(0, int(g(b, "nights")) - 1),
                                                                      minutes=rng.randint(0, 420))
        if at <= NOW:
            cat, text = rng.choice(FEEDBACK)
            done = at < NOW - timedelta(days=10) and rng.random() < 0.8
            doc = {"_seedKey": f"fb-{bid}", "hotelId": hid, "userId": uid, "userName": users[uid], "bookingId": bid,
                   "category": cat, "content": text.format(f=rng.randint(2, 8)), "status": "done" if done else "new",
                   "createdAt": at, "seedTag": TAG}
            if done:
                doc["handledAt"] = at + timedelta(days=rng.randint(1, 4))
            feedbacks.append(doc)

db = MongoClient(a.mongo)[a.db]
for coll, docs in (("reviews", reviews), ("hotel_feedbacks", feedbacks)):
    if docs:
        res = db[coll].bulk_write([UpdateOne({"_seedKey": d["_seedKey"]}, {"$setOnInsert": d}, upsert=True) for d in docs])
        print(f"{coll}: sinh {len(docs)}, thêm mới {res.upserted_count}, đã có {len(docs) - res.upserted_count}; "
              f"tổng trong collection: {db[coll].count_documents({})}")
print("Phân bố số sao:", {s: sum(r['stars'] == s for r in reviews) for s in range(5, 0, -1)},
      "; khách sạn có đánh giá:", len({r['hotelId'] for r in reviews}), "/", len(hotels))
