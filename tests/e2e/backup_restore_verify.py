"""Kiểm chứng sao lưu/khôi phục: sao lưu từ môi trường demo, khôi phục vào môi trường tách biệt rỗng, so sánh.

Nguồn : ứng dụng :8080  -> DynamoDB :8000, MongoDB 27018/hotel_booking, Redis db 0
Đích  : ứng dụng :8091  -> DynamoDB :8001 (in-memory, vừa khởi động lại), MongoDB 27018/hotel_booking_restore, Redis db 2
Không khôi phục đè lên môi trường nguồn.
"""
import hashlib
import json
import sys
from pathlib import Path

import boto3
import redis
import requests
from pymongo import MongoClient

OUT = Path(sys.argv[1])
OUT.mkdir(parents=True, exist_ok=True)
SRC, DST = "http://localhost:8080", "http://localhost:8091"
ddb_src = boto3.client("dynamodb", endpoint_url="http://localhost:8000", region_name="us-east-1", aws_access_key_id="l", aws_secret_access_key="l")
ddb_dst = boto3.client("dynamodb", endpoint_url="http://localhost:8001", region_name="us-east-1", aws_access_key_id="l", aws_secret_access_key="l")
mc = MongoClient("mongodb://localhost:27018")
m_src, m_dst = mc["hotel_booking"], mc["hotel_booking_restore"]
r_src, r_dst = redis.Redis(db=0, decode_responses=True), redis.Redis(db=2, decode_responses=True)
res = []


def check(code, title, expected, actual, ok):
    res.append({"step": code, "title": title, "expected": expected, "actual": actual, "status": "PASS" if ok else "FAIL"})
    print(f"[{code}] {'PASS' if ok else 'FAIL'} {title}\n   {actual}")


def scan_all(c):
    items, start = [], None
    while True:
        kw = {"TableName": "HotelBooking"}
        if start:
            kw["ExclusiveStartKey"] = start
        r = c.scan(**kw)
        items += r["Items"]
        start = r.get("LastEvaluatedKey")
        if not start:
            return items


def business(items, exclude_user=None):
    """Bỏ nhật ký AUDIT (mỗi lần sao lưu/khôi phục ghi thêm) và tài khoản admin khởi tạo của môi trường đích."""
    out = {}
    for i in items:
        pk = i["PK"]["S"]
        if pk == "AUDIT" or (exclude_user and pk in exclude_user):
            continue
        out[(pk, i["SK"]["S"])] = json.dumps(i, sort_keys=True, ensure_ascii=False)
    return out


def login(base, email, pw):
    r = requests.post(f"{base}/auth/login", json={"email": email, "password": pw})
    return r.status_code, (r.json().get("token") if r.ok else None)


# 1. Sao lưu từ nguồn
_, a_src = login(SRC, "admin.demo@example.test", "Demo#2026")
b = requests.get(f"{SRC}/admin/backup", headers={"Authorization": f"Bearer {a_src}"})
meta = b.json()
dl = requests.get(f"{SRC}/admin/backup/download", params={"file": meta["file"]}, headers={"Authorization": f"Bearer {a_src}"})
backup_path = OUT / meta["file"]
backup_path.write_bytes(dl.content)
sha = hashlib.sha256(dl.content).hexdigest()
text = dl.content.decode("utf-8")
check("BR-01", "Tạo bản sao lưu trên môi trường nguồn và tải về", "HTTP 200, sha256 khớp với server",
      {"file": meta["file"], "totalItems": meta.get("totalItems"), "mongodb": meta.get("mongodb"),
       "leaderboardEntries": meta.get("leaderboardEntries"), "sha256_khop": sha == meta.get("sha256")},
      b.status_code == 200 and sha == meta.get("sha256"))
check("BR-02", "File sao lưu không chứa mật khẩu dạng rõ của tài khoản mẫu", "không có 'Demo#2026', 'KhachMoi#2026', thuộc tính \"password\"",
      {"Demo#2026": "Demo#2026" in text, "KhachMoi#2026": "KhachMoi#2026" in text, '"password"': '"password"' in text},
      "Demo#2026" not in text and "KhachMoi#2026" not in text and '"password"' not in text)

src_items = scan_all(ddb_src)
src_reviews = {str(d["_id"]): d for d in m_src.reviews.find()}
src_fb = {str(d["_id"]): d for d in m_src.hotel_feedbacks.find()}
src_lb = r_src.zrange("leaderboard:hotels", 0, -1, withscores=True)

# 2. Trạng thái đích trước khi khôi phục
dst_admin_id = requests.get(f"{DST}/auth/me", headers={"Authorization": f"Bearer {login(DST, 'restore-admin@example.test', 'Restore#2026')[1]}"}).json()["userId"]
dst_before = scan_all(ddb_dst)
check("BR-03", "Môi trường đích trước khi khôi phục", "chỉ có tài khoản admin khởi tạo, chưa có dữ liệu nghiệp vụ",
      {"dynamodb_items": len(dst_before), "reviews": m_dst.reviews.count_documents({}), "leaderboard": r_dst.zcard("leaderboard:hotels")},
      len(business(dst_before, {f"USER#{dst_admin_id}", "EMAIL#restore-admin@example.test"})) == 0 and m_dst.reviews.count_documents({}) == 0)

# 3. Khôi phục bằng cách tải file lên môi trường đích
_, a_dst = login(DST, "restore-admin@example.test", "Restore#2026")
H = {"Authorization": f"Bearer {a_dst}"}
r1 = requests.post(f"{DST}/admin/restore/upload", headers=H, files={"file": (meta["file"], dl.content, "application/json")})
check("BR-04", "POST /admin/restore/upload trên môi trường đích", "HTTP 200", {"http": r1.status_code, "body": r1.json()}, r1.status_code == 200)

excl = {f"USER#{dst_admin_id}", "EMAIL#restore-admin@example.test"}
src_b = business(src_items)
dst_b = business(scan_all(ddb_dst), excl)
missing = sorted(set(src_b) - set(dst_b))
extra = sorted(set(dst_b) - set(src_b))
diff = [k for k in src_b if k in dst_b and src_b[k] != dst_b[k]]
check("BR-05", "So sánh từng item DynamoDB (trừ AUDIT) nguồn với đích", "cùng tập khóa, nội dung từng item giống hệt (kể cả kiểu S/N)",
      {"nguon": len(src_b), "dich": len(dst_b), "thieu": missing[:5], "thua": extra[:5], "khac_noi_dung": diff[:5]},
      not missing and not extra and not diff)

def norm(d):
    return {k: (v.isoformat() if hasattr(v, "isoformat") else v) for k, v in d.items()}
dst_reviews = {str(d["_id"]): d for d in m_dst.reviews.find()}
dst_fb = {str(d["_id"]): d for d in m_dst.hotel_feedbacks.find()}
rv_diff = [k for k in src_reviews if k not in dst_reviews or norm(src_reviews[k]) != norm(dst_reviews[k])]
fb_diff = [k for k in src_fb if k not in dst_fb or norm(src_fb[k]) != norm(dst_fb[k])]
check("BR-06", "So sánh document MongoDB theo _id (reviews, hotel_feedbacks)", "giữ nguyên _id, kiểu ngày và nội dung",
      {"reviews": f"{len(src_reviews)} -> {len(dst_reviews)}", "feedbacks": f"{len(src_fb)} -> {len(dst_fb)}",
       "khac": rv_diff[:3] + fb_diff[:3]},
      len(src_reviews) == len(dst_reviews) and len(src_fb) == len(dst_fb) and not rv_diff and not fb_diff)
dst_lb = r_dst.zrange("leaderboard:hotels", 0, -1, withscores=True)
check("BR-07", "So sánh leaderboard Redis", "giống hệt", {"nguon": src_lb, "dich": dst_lb}, src_lb == dst_lb)

# 4. Khôi phục lần 2 (idempotent)
r2 = requests.post(f"{DST}/admin/restore/upload", headers=H, files={"file": (meta["file"], dl.content, "application/json")})
dst_b2 = business(scan_all(ddb_dst), excl)
check("BR-08", "Khôi phục lần 2 cùng file", "không nhân bản: số item, review, góp ý không đổi",
      {"http": r2.status_code, "dynamodb": len(dst_b2), "reviews": m_dst.reviews.count_documents({}),
       "feedbacks": m_dst.hotel_feedbacks.count_documents({})},
      r2.status_code == 200 and dst_b2 == dst_b and m_dst.reviews.count_documents({}) == len(src_reviews))

# 5. Dữ liệu khôi phục dùng được
st, tok = login(DST, "binh.demo@example.test", "Demo#2026")
hist = requests.get(f"{DST}/bookings/guest/U002", headers={"Authorization": f"Bearer {tok}"}) if tok else None
check("BR-09", "Đăng nhập bằng tài khoản đã khôi phục và xem lịch sử booking", "đăng nhập 200 (hash BCrypt được khôi phục), lịch sử có BDEMO002",
      {"login": st, "history_http": hist.status_code if hist else None,
       "bookings": [x["bookingId"] for x in hist.json()] if hist is not None and hist.ok else None},
      st == 200 and hist is not None and any(x["bookingId"] == "BDEMO002" for x in hist.json()))
# Phòng trống ở đích phải giống hệt nguồn
q = {"checkIn": "2027-01-10", "checkOut": "2027-01-11"}
ids = sorted(x["roomId"] for x in requests.get(f"{DST}/hotels/H01/rooms/available", params=q).json())
src_ids = sorted(x["roomId"] for x in requests.get(f"{SRC}/hotels/H01/rooms/available", params=q).json())
check("BR-10", "Khóa đêm được khôi phục: phòng H01/R101 đêm 10/01/2027 vẫn bận",
      "phòng trống ở đích giống hệt nguồn, có ít nhất một phòng, R101 (BDEMO001) không có trong danh sách",
      {"dich": ids, "nguon": src_ids}, ids == src_ids and len(ids) > 0 and "R101" not in ids)

# 6. Môi trường nguồn không bị thay đổi bởi khôi phục
check("BR-11", "Môi trường nguồn không đổi", "số item nghiệp vụ nguồn giữ nguyên",
      {"truoc": len(src_b), "sau": len(business(scan_all(ddb_src)))}, len(business(scan_all(ddb_src))) == len(src_b))

(OUT / "backup_restore_result.json").write_text(json.dumps(res, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
print(f"TỔNG: {sum(r['status'] == 'PASS' for r in res)}/{len(res)} PASS")
