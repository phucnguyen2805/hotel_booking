"""Kiểm chứng các mẫu dùng Redis của Hotel Booking trên Redis thật.

Chạy: python 03_verify_redis.py --port 6379 --db 15
Chỉ dùng database được chỉ định (mặc định 15) và chỉ xóa đúng các khóa script tạo; không FLUSH, không KEYS.
"""
import argparse
import sys
import time

import redis

p = argparse.ArgumentParser()
p.add_argument("--host", default="localhost")
p.add_argument("--port", type=int, default=6379)
p.add_argument("--db", type=int, default=15)
a = p.parse_args()
if a.host not in ("localhost", "127.0.0.1"):
    sys.exit("TỪ CHỐI: chỉ chạy trên Redis cục bộ")
r = redis.Redis(host=a.host, port=a.port, db=a.db, decode_responses=True)
print(f"Redis {r.info('server')['redis_version']} tại {a.host}:{a.port}, database {a.db}")
results = []


def check(code, title, expected, actual, ok):
    results.append(ok)
    print(f"\n[{code}] {title}\n  Kỳ vọng : {expected}\n  Thực tế : {actual}\n  Kết quả : {'PASS' if ok else 'FAIL'}")


P = "verify:"  # tiền tố riêng của script
LB = P + "leaderboard:hotels"
created = [LB]

# RS-01..03 cache
k1, k2 = P + "cache:hotels:search:đà nẵng|4|1000000|", P + "cache:hotels:search:hà nội|0||"
created += [k1, k2]
r.set(k1, '[{"hotelId":"H01"}]', ex=300)
r.set(k2, "[]", ex=300)
ttl = r.ttl(k1)
check("RS-01", "SET cache EX 300 rồi GET, TTL", "giá trị đúng, 0 < TTL <= 300", f"{r.get(k1)}, TTL={ttl}",
      r.get(k1) == '[{"hotelId":"H01"}]' and 0 < ttl <= 300)
found = sorted(r.scan_iter(match=P + "cache:hotels:*", count=200))
check("RS-02", "SCAN MATCH cache:hotels:* (thay cho KEYS)", "tìm thấy 2 khóa", len(found), len(found) == 2)
r.delete(*found)
check("RS-03", "Xóa cache sau khi admin sửa dữ liệu", "0 khóa còn lại", r.exists(k1, k2), r.exists(k1, k2) == 0)

# RS-04..06 leaderboard
for h in ["H01", "H01", "H01", "H02", "H03", "H03"]:
    r.zincrby(LB, 1, h)
top = r.zrevrange(LB, 0, 2, withscores=True)
check("RS-04", "ZINCRBY + ZREVRANGE WITHSCORES", "[(H01,3), (H03,2), (H02,1)]", top,
      top == [("H01", 3.0), ("H03", 2.0), ("H02", 1.0)])
if r.zincrby(LB, -1, "H02") <= 0:
    r.zrem(LB, "H02")
check("RS-05", "Hủy booking: trừ điểm, về 0 thì ZREM", "H02 không còn, ZCARD=2", (r.zscore(LB, "H02"), r.zcard(LB)),
      r.zscore(LB, "H02") is None and r.zcard(LB) == 2)
check("RS-06", "Leaderboard không có TTL (dữ liệu bền)", "TTL = -1", r.ttl(LB), r.ttl(LB) == -1)

# RS-07..09 OTP
otp, att = P + "otp:reset:an.demo@example.test", P + "otp:reset:attempts:an.demo@example.test"
created += [otp, att]
r.set(otp, "482915", ex=300)
r.delete(att)
tries = []
for guess in ["000000", "111111", "482915"]:
    n = r.incr(att)
    r.expire(att, 300)
    ok = r.get(otp) == guess and n <= 5
    tries.append((guess, n, ok))
    if ok:
        r.delete(otp, att)
check("RS-07", "Xác minh OTP có đếm số lần thử; đúng ở lần 3", "2 lần sai, lần 3 đúng", tries,
      [t[2] for t in tries] == [False, False, True])
check("RS-08", "OTP chỉ dùng một lần", "khóa OTP và bộ đếm đã bị xóa", r.exists(otp, att), r.exists(otp, att) == 0)
r.set(otp, "999999", ex=300)
for _ in range(6):
    n = r.incr(att)
    if n > 5:
        r.delete(otp)
check("RS-09", "Quá 5 lần thử thì hủy OTP", "OTP bị xóa sau lần thử thứ 6", r.exists(otp), r.exists(otp) == 0)

# RS-10 hết hạn
exp = P + "otp:demo.expire@example.test"
created.append(exp)
r.set(exp, "111111", ex=2)
before = r.exists(exp)
time.sleep(2.5)
check("RS-10", "Khóa EX 2 tự hết hạn", "tồn tại trước, mất sau 2,5 giây", (before, r.exists(exp)), before == 1 and r.exists(exp) == 0)

# RS-11 kiểu dữ liệu
check("RS-11", "TYPE của leaderboard", "zset", r.type(LB), r.type(LB) == "zset")

r.delete(*created)
print(f"\nĐã xóa {len(created)} khóa tạm của script.")
print(f"TỔNG: {sum(results)}/{len(results)} PASS")
sys.exit(0 if all(results) else 1)
