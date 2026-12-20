"""Nạp dữ liệu mẫu đầy đủ vào bảng HotelBooking (chạy sau khi tạo bảng).

Hai phần:
1. Dữ liệu lõi cố định (4 khách sạn H01-H04, 4 tài khoản, 5 booking BDEMO*) dùng trong tài liệu và kịch bản kiểm thử.
2. Dữ liệu mở rộng sinh bằng bộ sinh số ngẫu nhiên có hạt giống cố định (SEED = 2026): 14 khách sạn ở thêm 5 thành phố,
   37 khách hàng, khoảng 320 booking từ 06/2026 đến 03/2027. Chạy lại luôn sinh đúng dữ liệu như cũ.

Quy tắc bảo đảm dữ liệu nhất quán:
- Mật khẩu chỉ lưu dạng băm BCrypt; mỗi email có item EMAIL#{email} để bảo đảm duy nhất.
- Khách sạn có GSI1 theo thành phố; phòng nằm cùng partition với khách sạn.
- Booking có GSI1 theo khách sạn + ngày nhận phòng; tổng tiền = giá phòng x số đêm.
- Trạng thái theo ngày hiện tại của bộ dữ liệu (TODAY = 18/12/2026): đã trả phòng thì completed (hoặc cancelled),
  đang ở hoặc sắp tới thì confirmed (hoặc cancelled). completed luôn đã thanh toán.
- Hai booking không hủy của cùng một phòng không trùng đêm; mỗi đêm của booking confirmed có một item khóa đêm.
- Khách sạn H01 không có booking sinh thêm trong 08-15/02/2027 (dành cho kịch bản kiểm thử giao diện).
- Mọi lệnh Put dùng ConditionExpression attribute_not_exists(PK): chạy lại không ghi đè dữ liệu đã có.

Mật khẩu demo đọc từ biến môi trường SEED_PASSWORD (mặc định "Demo#2026", chỉ dùng cho môi trường thử).
"""
import os
import random
import unicodedata
from datetime import date, datetime, time, timedelta, timezone

import bcrypt
from botocore.exceptions import ClientError

from ddb_common import TABLE, S, N, client_from_args

ddb = client_from_args("Nạp dữ liệu mẫu HotelBooking")
PASSWORD = os.environ.get("SEED_PASSWORD", "Demo#2026")
pw_hash = bcrypt.hashpw(PASSWORD.encode(), bcrypt.gensalt(rounds=10)).decode()
NOW = "2026-12-18T08:00:00Z"
TODAY = date(2026, 12, 18)
SEED = 2026
created = skipped = 0


def put(item):
    global created, skipped
    try:
        ddb.put_item(TableName=TABLE, Item=item, ConditionExpression="attribute_not_exists(PK)")
        created += 1
    except ClientError as e:
        if e.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
        skipped += 1


def L(values):
    return {"L": [S(v) for v in values]}


def iso(dt):
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# Dữ liệu lõi
users = [("A001", "Quản trị viên", "admin.demo@example.test", "ADMIN"),
         ("U001", "Nguyễn Văn An", "an.demo@example.test", "CUSTOMER"),
         ("U002", "Trần Thị Bình", "binh.demo@example.test", "CUSTOMER"),
         ("U003", "Lê Minh Châu", "chau.demo@example.test", "CUSTOMER")]

# (mã, tên, thành phố, địa chỉ, sao, điện thoại, tiện nghi, mô tả)
hotels = [
    ("H01", "Sea View Đà Nẵng", "Đà Nẵng", "12 Võ Nguyên Giáp", 5, "0236 3888 101",
     ["Hồ bơi", "Wifi miễn phí", "Bữa sáng", "Spa", "Đưa đón sân bay"], "Khách sạn ven biển Mỹ Khê, phòng nhìn ra biển."),
    ("H02", "Old Quarter Inn", "Hà Nội", "35 Hàng Bạc", 4, "024 3926 1002",
     ["Wifi miễn phí", "Bữa sáng", "Cho thuê xe đạp"], "Nằm trong phố cổ, đi bộ tới hồ Hoàn Kiếm."),
    ("H03", "Riverside Hội An", "Hội An", "8 Bạch Đằng", 4, "0235 3861 003",
     ["Hồ bơi", "Wifi miễn phí", "Bữa sáng", "Cho thuê xe đạp"], "Bên sông Hoài, gần chùa Cầu."),
    ("H04", "Mỹ Khê Boutique", "Đà Nẵng", "99 Hồ Xuân Hương", 3, "0236 3999 004",
     ["Wifi miễn phí", "Bữa sáng"], "Khách sạn nhỏ, cách biển 200 m."),
]
rooms = [("H01", "R101", "Standard", 800000, 2), ("H01", "R102", "Deluxe", 1200000, 3), ("H01", "R201", "Suite", 2500000, 4),
         ("H02", "R101", "Standard", 600000, 2), ("H02", "R102", "Family", 1000000, 4),
         ("H03", "R101", "Standard", 700000, 2), ("H03", "R201", "Deluxe", 1500000, 3),
         ("H04", "R101", "Standard", 450000, 2), ("H04", "R102", "Standard", 500000, 2)]
base = date(2027, 1, 10)
# (mã, khách, khách sạn, phòng, lệch ngày so với 10/01/2027, số đêm, trạng thái, thanh toán)
core_bookings = [("BDEMO001", "U001", "H01", "R101", 0, 2, "confirmed", "paid"),
                 ("BDEMO002", "U002", "H01", "R101", 2, 3, "confirmed", "unpaid"),   # liền kề BDEMO001
                 ("BDEMO003", "U003", "H02", "R102", 5, 2, "confirmed", "unpaid"),
                 ("BDEMO004", "U001", "H03", "R201", 20, 1, "cancelled", "unpaid"),  # đã hủy: không có khóa đêm
                 ("BDEMO005", "U002", "H01", "R102", -52, 2, "completed", "paid")]   # đã ở 19-21/11/2026

# Dữ liệu mở rộng (sinh cố định)
rng = random.Random(SEED)

hotels += [
    ("H05", "Hanoi Lakeside Hotel", "Hà Nội", "21 Lê Thái Tổ", 4, "024 3828 0005",
     ["Wifi miễn phí", "Bữa sáng", "Phòng gym", "Nhà hàng"], "Nhìn ra hồ Hoàn Kiếm, gần phố đi bộ."),
    ("H06", "Tây Hồ Garden", "Hà Nội", "56 Xuân Diệu", 3, "024 3718 0006",
     ["Wifi miễn phí", "Sân vườn", "Bữa sáng"], "Yên tĩnh bên hồ Tây."),
    ("H07", "Saigon Central Hotel", "Hồ Chí Minh", "88 Đồng Khởi", 5, "028 3822 0007",
     ["Hồ bơi", "Wifi miễn phí", "Bữa sáng", "Spa", "Phòng gym", "Quầy bar tầng thượng"], "Trung tâm Quận 1, gần nhà hát thành phố."),
    ("H08", "Bến Thành Residence", "Hồ Chí Minh", "15 Lê Lai", 4, "028 3925 0008",
     ["Wifi miễn phí", "Bữa sáng", "Phòng gym"], "Cách chợ Bến Thành 5 phút đi bộ."),
    ("H09", "Phú Mỹ Hưng Suites", "Hồ Chí Minh", "102 Nguyễn Lương Bằng", 3, "028 5412 0009",
     ["Wifi miễn phí", "Bếp riêng", "Máy giặt"], "Căn hộ khách sạn ở Quận 7, phù hợp gia đình."),
    ("H10", "Sơn Trà Resort", "Đà Nẵng", "Bãi Bắc, bán đảo Sơn Trà", 5, "0236 3938 010",
     ["Hồ bơi", "Bãi biển riêng", "Spa", "Bữa sáng", "Đưa đón sân bay"], "Khu nghỉ dưỡng trên bán đảo Sơn Trà."),
    ("H11", "Phố Cổ Heritage", "Hội An", "45 Trần Phú", 3, "0235 3910 011",
     ["Wifi miễn phí", "Bữa sáng", "Cho thuê xe đạp"], "Nhà cổ cải tạo trong khu phố cổ."),
    ("H12", "Nha Trang Bay Hotel", "Nha Trang", "60 Trần Phú", 4, "0258 3522 012",
     ["Hồ bơi", "Wifi miễn phí", "Bữa sáng", "Nhà hàng"], "Đối diện bãi biển trung tâm Nha Trang."),
    ("H13", "Hòn Chồng Seaside", "Nha Trang", "12 Phạm Văn Đồng", 3, "0258 3830 013",
     ["Wifi miễn phí", "Bữa sáng"], "Gần danh thắng Hòn Chồng."),
    ("H14", "Đà Lạt Pine Hill", "Đà Lạt", "7 Trần Hưng Đạo", 4, "0263 3822 014",
     ["Wifi miễn phí", "Lò sưởi", "Bữa sáng", "Nhà hàng"], "Biệt thự giữa đồi thông, nhìn ra hồ Xuân Hương."),
    ("H15", "Hồ Xuân Hương Lodge", "Đà Lạt", "3 Nguyễn Thái Học", 3, "0263 3836 015",
     ["Wifi miễn phí", "Bữa sáng"], "Nhà nghỉ ấm cúng sát chợ Đà Lạt."),
    ("H16", "Phú Quốc Sunset Resort", "Phú Quốc", "Bãi Trường, Dương Tơ", 5, "0297 3980 016",
     ["Hồ bơi", "Bãi biển riêng", "Spa", "Bữa sáng", "Đưa đón sân bay"], "Khu nghỉ dưỡng ngắm hoàng hôn trên Bãi Trường."),
    ("H17", "Dương Đông Beach Hotel", "Phú Quốc", "28 Trần Hưng Đạo", 3, "0297 3846 017",
     ["Wifi miễn phí", "Bữa sáng", "Cho thuê xe máy"], "Gần chợ đêm Dương Đông."),
    ("H18", "Huế Imperial Hotel", "Huế", "8 Hùng Vương", 4, "0234 3882 018",
     ["Hồ bơi", "Wifi miễn phí", "Bữa sáng", "Nhà hàng"], "Gần sông Hương và Đại Nội."),
]

TYPE_INFO = {"Standard": (500000, 2), "Superior": (700000, 2), "Deluxe": (1000000, 3),
             "Family": (1300000, 4), "Suite": (2200000, 4)}
STAR_FACTOR = {3: 0.8, 4: 1.0, 5: 1.5}
CITY_FACTOR = {"Hồ Chí Minh": 1.15, "Hà Nội": 1.1, "Phú Quốc": 1.2}
ROOM_PLANS = {3: ["Standard", "Standard", "Superior", "Family"],
              4: ["Standard", "Superior", "Superior", "Deluxe", "Family"],
              5: ["Superior", "Deluxe", "Deluxe", "Family", "Suite", "Suite"]}
ROOM_IDS = ["R101", "R102", "R103", "R201", "R202", "R301"]
for hid, _, city, _, stars, *_ in hotels[4:]:
    for rid, rtype in zip(ROOM_IDS, ROOM_PLANS[stars]):
        base_price, max_guest = TYPE_INFO[rtype]
        p = round(base_price * STAR_FACTOR[stars] * CITY_FACTOR.get(city, 1.0) / 50000) * 50000
        rooms.append((hid, rid, rtype, p, max_guest))

FAMILY = ["Nguyễn", "Trần", "Lê", "Phạm", "Hoàng", "Huỳnh", "Phan", "Vũ", "Võ", "Đặng", "Bùi", "Đỗ", "Hồ", "Ngô", "Dương"]
MIDDLE = ["Văn", "Thị", "Minh", "Thanh", "Ngọc", "Quốc", "Thu", "Hoài", "Gia", "Bảo"]
GIVEN = ["Hoa", "Lan", "Tuấn", "Hùng", "Mai", "Linh", "Dũng", "Phương", "Quân", "Trang", "Khoa", "Ngân", "Long", "Vy",
         "Sơn", "Thảo", "Hiếu", "Yến", "Nam", "Hà", "Đức", "Uyên", "Phúc", "Nhung", "Tâm", "Hải", "Giang", "Duy", "Thư",
         "Kiên", "My", "Bảo", "Châu", "Nhân", "Quyên", "Vinh", "Hạnh"]


def ascii_slug(s):
    s = s.replace("Đ", "D").replace("đ", "d")
    return "".join(c for c in unicodedata.normalize("NFD", s) if unicodedata.category(c) != "Mn").lower()


user_created = {u[0]: datetime(2026, 3, 1, 9, tzinfo=timezone.utc) for u in users}  # tài khoản lõi
for i, given in enumerate(GIVEN, start=4):
    uid = f"U{i:03d}"
    fam, mid = rng.choice(FAMILY), rng.choice(MIDDLE)
    name = f"{fam} {mid} {given}"
    email = f"{ascii_slug(given)}.{ascii_slug(fam)}{i:02d}@example.test"
    users.append((uid, name, email, "CUSTOMER"))
    user_created[uid] = datetime(2026, 3, 1, 9, tzinfo=timezone.utc) + timedelta(days=rng.randint(0, 80), minutes=rng.randint(0, 600))

# Sinh booking
price = {(h, r): p for h, r, _, p, _ in rooms}
room_type = {(h, r): t for h, r, t, _, _ in rooms}
max_guest = {(h, r): g for h, r, _, _, g in rooms}
hotel_name = {h[0]: h[1] for h in hotels}
rooms_of = {}
for h, r, *_ in rooms:
    rooms_of.setdefault(h, []).append(r)

occupied = {}  # (hotel, room) -> tập đêm đã có booking không hủy


def nights_of(ci, n):
    return {ci + timedelta(days=i) for i in range(n)}


for bid, uid, hid, rid, offset, n, status, pay in core_bookings:
    if status != "cancelled":
        occupied.setdefault((hid, rid), set()).update(nights_of(base + timedelta(days=offset), n))

RESERVED = {("H01", d) for d in (date(2027, 2, 8) + timedelta(days=i) for i in range(8))}
START, END = date(2026, 6, 1), date(2027, 3, 31)
MONTH_WEIGHT = {6: 1.4, 7: 1.6, 8: 1.5, 9: 0.8, 10: 0.8, 11: 0.9, 12: 1.2, 1: 1.1, 2: 1.4, 3: 0.9}
HOTEL_WEIGHT = {h[0]: {3: 1.0, 4: 1.3, 5: 1.6}[h[4]] for h in hotels}
guest_pool = [u[0] for u in users if u[3] == "CUSTOMER"]
guest_weight = [0.5 if g in ("U001", "U002", "U003") else 1.0 for g in guest_pool]
days = [START + timedelta(days=i) for i in range((END - START).days + 1)]
day_weight = [MONTH_WEIGHT[d.month] * (1.3 if d.weekday() >= 4 else 1.0) for d in days]
hotel_ids = list(HOTEL_WEIGHT)

generated = []
attempts = 0
while len(generated) < 320 and attempts < 20000:
    attempts += 1
    hid = rng.choices(hotel_ids, weights=[HOTEL_WEIGHT[h] for h in hotel_ids])[0]
    rid = rng.choice(rooms_of[hid])
    n = rng.choice([1, 1, 2, 2, 2, 3, 3, 4, 5, 7])
    ci = rng.choices(days, weights=day_weight)[0]
    stay = nights_of(ci, n)
    if max(stay) > END or stay & occupied.get((hid, rid), set()) or any((hid, d) in RESERVED for d in stay):
        continue
    uid = rng.choices(guest_pool, weights=guest_weight)[0]
    co = ci + timedelta(days=n)
    if co <= TODAY:                      # đã trả phòng
        status = "cancelled" if rng.random() < 0.1 else "completed"
        pay = "paid" if status == "completed" else "unpaid"
    elif ci <= TODAY:                    # đang ở
        status, pay = "confirmed", "paid"
    else:                                # sắp tới
        if rng.random() < 0.15:
            status = "cancelled"
            pay = "refund_pending" if rng.random() < 0.3 else "unpaid"
        else:
            status, pay = "confirmed", ("paid" if rng.random() < 0.4 else "unpaid")
    booked_at = datetime.combine(ci, time(9), timezone.utc) - timedelta(days=rng.randint(2, 60), minutes=rng.randint(0, 900))
    now_dt = datetime(2026, 12, 18, 8, tzinfo=timezone.utc)
    if booked_at > now_dt:
        booked_at = now_dt - timedelta(hours=rng.randint(1, 72))
    if uid in user_created and booked_at < user_created[uid]:
        user_created[uid] = booked_at - timedelta(days=rng.randint(1, 20))
    bid = "B" + "".join(rng.choice("0123456789ABCDEF") for _ in range(8))
    if status != "cancelled":
        occupied.setdefault((hid, rid), set()).update(stay)
    guests = rng.randint(1, max_guest[(hid, rid)])
    generated.append((bid, uid, hid, rid, ci, n, status, pay, guests, booked_at))

# Ghi vào DynamoDB
for uid, name, email, role in users:
    created_at = iso(user_created[uid]) if uid in user_created else NOW
    put({"PK": S(f"USER#{uid}"), "SK": S("META"), "entityType": S("USER"), "name": S(name), "email": S(email),
         "passwordHash": S(pw_hash), "role": S(role), "status": S("active"), "createdAt": S(created_at)})
    put({"PK": S(f"EMAIL#{email}"), "SK": S("META"), "entityType": S("EMAIL"), "userId": S(uid)})

for hid, name, city, addr, stars, phone, amenities, desc in hotels:
    put({"PK": S(f"HOTEL#{hid}"), "SK": S("META"), "entityType": S("HOTEL"), "hotelId": S(hid), "name": S(name),
         "city": S(city), "address": S(addr), "stars": N(stars), "imageUrl": S(""), "phone": S(phone),
         "amenities": L(amenities), "description": S(desc),
         "GSI1PK": S(f"CITY#{city}"), "GSI1SK": S(f"HOTEL#{hid}")})

for hid, rid, rtype, p, mg in rooms:
    put({"PK": S(f"HOTEL#{hid}"), "SK": S(f"ROOM#{rid}"), "entityType": S("ROOM"), "hotelId": S(hid), "roomId": S(rid),
         "type": S(rtype), "price": N(p), "maxGuest": N(mg), "status": S("available"), "imageUrl": S("")})


def write_booking(bid, uid, hid, rid, ci, n, status, pay, guests, booked_at):
    co = ci + timedelta(days=n)
    p = price[(hid, rid)]
    item = {"PK": S(f"GUEST#{uid}"), "SK": S(f"BOOKING#{bid}"), "entityType": S("BOOKING"), "bookingId": S(bid),
            "guestId": S(uid), "hotelId": S(hid), "roomId": S(rid), "hotelName": S(hotel_name[hid]),
            "roomType": S(room_type[(hid, rid)]), "checkIn": S(ci.isoformat()), "checkOut": S(co.isoformat()),
            "nights": N(n), "pricePerNight": N(p), "total": N(p * n), "guests": N(guests),
            "status": S(status), "paymentStatus": S(pay), "createdAt": S(iso(booked_at)),
            "GSI1PK": S(f"HOTEL#{hid}"), "GSI1SK": S(f"CHECKIN#{ci.isoformat()}#{bid}")}
    if pay in ("paid", "refund_pending"):
        paid_at = booked_at + timedelta(hours=2)
        item.update({"paymentMethod": S(["card", "transfer", "cash"][sum(map(ord, bid)) % 3] if pay == "paid" else "card"),
                     "paidAt": S(iso(paid_at))})
    if status == "completed":
        item["completedAt"] = S(f"{co.isoformat()}T05:00:00Z")
    if status == "cancelled":
        cancel_at = min(booked_at + timedelta(days=3), datetime(2026, 12, 18, 7, tzinfo=timezone.utc))
        item.update({"cancelledAt": S(iso(max(cancel_at, booked_at))), "cancelledBy": S(uid)})
    put(item)
    if status == "confirmed":
        for i in range(n):
            night = (ci + timedelta(days=i)).isoformat()
            put({"PK": S(f"ROOMLOCK#{hid}#{rid}"), "SK": S(f"NIGHT#{night}"), "entityType": S("ROOMLOCK"),
                 "bookingId": S(bid), "guestId": S(uid), "hotelId": S(hid), "roomId": S(rid)})


core_time = datetime(2026, 12, 18, 8, tzinfo=timezone.utc)
for bid, uid, hid, rid, offset, n, status, pay in core_bookings:
    ci = base + timedelta(days=offset)
    write_booking(bid, uid, hid, rid, ci, n, status, pay, 2,
                  datetime.combine(ci, time(9), timezone.utc) - timedelta(days=20) if ci < TODAY else core_time)
for g in generated:
    write_booking(*g)

# Nhật ký
put({"PK": S("AUDIT"), "SK": S(f"LOG#{NOW}#SEED"), "entityType": S("AUDIT"), "actorId": S("A001"),
     "action": S("SEED"), "detail": S(f"Nạp dữ liệu mẫu bằng script (hạt giống {SEED})"), "createdAt": S(NOW)})

total_items = ddb.scan(TableName=TABLE, Select="COUNT")["Count"]
by_status = {}
for g in generated:
    by_status[g[6]] = by_status.get(g[6], 0) + 1
print(f"Khách sạn: {len(hotels)}; phòng: {len(rooms)}; người dùng: {len(users)}; "
      f"booking: {len(core_bookings) + len(generated)} (lõi {len(core_bookings)}, sinh thêm {len(generated)}: {by_status})")
print(f"Đã tạo {created} item, bỏ qua {skipped} item đã tồn tại. Tổng item trong bảng: {total_items}")
print("Mật khẩu lưu dạng băm, ví dụ:", pw_hash[:7] + "...")
