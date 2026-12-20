"""Tính lại leaderboard:hotels trong Redis từ booking trong DynamoDB.

Ứng dụng giữ leaderboard bằng ZINCRBY khi đặt phòng và giảm khi hủy, nên điểm = số booking không bị hủy của khách sạn.
Sau khi nạp dữ liệu mẫu trực tiếp vào DynamoDB (không qua ứng dụng), leaderboard phải được tính lại cho khớp.
Script chỉ ghi đúng khóa leaderboard:hotels, thay toàn bộ trong một transaction MULTI/EXEC (DEL + ZADD).

Chạy: python 04_rebuild_leaderboard.py [--ddb http://localhost:8000] [--port 6379] [--db 0]
"""
import argparse
import sys
from collections import Counter
from urllib.parse import urlparse

import boto3
import redis

p = argparse.ArgumentParser()
p.add_argument("--ddb", default="http://localhost:8000")
p.add_argument("--host", default="localhost")
p.add_argument("--port", type=int, default=6379)
p.add_argument("--db", type=int, default=0)
a = p.parse_args()
if urlparse(a.ddb).hostname not in {"localhost", "127.0.0.1"} or a.host not in {"localhost", "127.0.0.1"}:
    sys.exit("TỪ CHỐI: chỉ chạy trên máy cục bộ")

KEY = "leaderboard:hotels"
ddb = boto3.client("dynamodb", endpoint_url=a.ddb, region_name="us-east-1",
                   aws_access_key_id="local", aws_secret_access_key="local")
scores, hotels, kw = Counter(), set(), {"TableName": "HotelBooking"}
while True:
    r = ddb.scan(**kw)
    for i in r["Items"]:
        if i["PK"]["S"].startswith("HOTEL#") and i["SK"]["S"] == "META":
            hotels.add(i["PK"]["S"][6:])
        if i["SK"]["S"].startswith("BOOKING#") and i["status"]["S"] != "cancelled":
            scores[i["hotelId"]["S"]] += 1
    if "LastEvaluatedKey" not in r:
        break
    kw["ExclusiveStartKey"] = r["LastEvaluatedKey"]

mapping = {h: scores.get(h, 0) for h in sorted(hotels)}
rd = redis.Redis(host=a.host, port=a.port, db=a.db, decode_responses=True)
pipe = rd.pipeline(transaction=True)
pipe.delete(KEY)
pipe.zadd(KEY, mapping)
pipe.execute()
top = rd.zrevrange(KEY, 0, 4, withscores=True)
ok = rd.zcard(KEY) == len(hotels) and all(rd.zscore(KEY, h) == s for h, s in mapping.items())
print(f"{KEY} (db {a.db}): {rd.zcard(KEY)} khách sạn; top 5: {[(h, int(s)) for h, s in top]}")
print("Đối chiếu với DynamoDB:", "PASS" if ok else "FAIL")
sys.exit(0 if ok else 1)
