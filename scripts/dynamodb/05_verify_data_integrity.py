"""Kiểm tra tính toàn vẹn dữ liệu của bảng HotelBooking (chỉ đọc).

DynamoDB không có khóa ngoại hay ràng buộc CHECK, nên các quy tắc dưới đây do ứng dụng bảo đảm.
Script đọc toàn bộ bảng (Scan có phân trang) và kiểm tra lại từng quy tắc:
tham chiếu giữa các item, tổng tiền, khóa GSI, khóa đêm, không đặt trùng, trạng thái theo ngày, email duy nhất.

Chạy: python 05_verify_data_integrity.py [--endpoint http://localhost:8000] [--today 2026-12-18]
"""
import sys
from collections import Counter, defaultdict
from datetime import date, timedelta

from ddb_common import TABLE, Checker, client_from_args

today_arg = None
if "--today" in sys.argv:
    i = sys.argv.index("--today")
    today_arg = sys.argv[i + 1]
    del sys.argv[i:i + 2]
TODAY = date.fromisoformat(today_arg) if today_arg else date(2026, 12, 18)

ddb = client_from_args("Kiểm tra toàn vẹn dữ liệu HotelBooking")
items, kw = [], {"TableName": TABLE}
while True:
    r = ddb.scan(**kw)
    items += r["Items"]
    if "LastEvaluatedKey" not in r:
        break
    kw["ExclusiveStartKey"] = r["LastEvaluatedKey"]


def v(i, k):
    a = i.get(k)
    if a is None:
        return None
    return a.get("S") if "S" in a else (int(a["N"]) if "N" in a else a)


def kind(i):
    pk, sk = v(i, "PK"), v(i, "SK")
    if pk.startswith("USER#") and sk == "META":
        return "USER"
    if pk.startswith("EMAIL#"):
        return "EMAIL"
    if pk.startswith("HOTEL#") and sk == "META":
        return "HOTEL"
    if pk.startswith("HOTEL#") and sk.startswith("ROOM#"):
        return "ROOM"
    if pk.startswith("GUEST#") and sk.startswith("BOOKING#"):
        return "BOOKING"
    if pk.startswith("ROOMLOCK#"):
        return "ROOMLOCK"
    if pk == "AUDIT":
        return "AUDIT"
    return "KHÁC"


by = defaultdict(list)
for i in items:
    by[kind(i)].append(i)
c = Checker()
counts = {k: len(x) for k, x in sorted(by.items())}
c.step("DI-01", "Phân loại item theo tiền tố khóa", "không có item lạ (KHÁC = 0)", counts, "KHÁC" not in by)

users = {v(u, "PK")[5:]: u for u in by["USER"]}
emails = Counter(v(u, "email") for u in users.values())
email_items = {v(e, "PK")[6:]: v(e, "userId") for e in by["EMAIL"]}
bad = [e for e, n in emails.items() if n > 1] + [e for e, uid in email_items.items() if v(users.get(uid, {}), "email") != e] \
    + [v(u, "email") for uid, u in users.items() if email_items.get(v(u, "email")) != uid]
c.step("DI-02", "Email duy nhất; mỗi USER có đúng một item EMAIL# trỏ về nó", "0 lỗi",
       f"{len(users)} user, {len(email_items)} item EMAIL, lỗi: {bad[:5]}", not bad)

leak = [uid for uid, u in users.items() if "password" in u or not str(v(u, "passwordHash") or "").startswith("$2")]
c.step("DI-03", "Mật khẩu chỉ lưu dạng băm BCrypt, không có thuộc tính password dạng rõ", "0 user vi phạm", leak, not leak)

hotels = {v(h, "PK")[6:]: h for h in by["HOTEL"]}
bad = [hid for hid, h in hotels.items() if v(h, "GSI1PK") != f"CITY#{v(h, 'city')}" or v(h, "GSI1SK") != f"HOTEL#{hid}"]
c.step("DI-04", "Khách sạn có GSI1PK = CITY#thành phố, GSI1SK = HOTEL#mã", "0 lỗi",
       f"{len(hotels)} khách sạn ở {len({v(h, 'city') for h in hotels.values()})} thành phố, lỗi: {bad}", not bad)

rooms = {(v(r, "PK")[6:], v(r, "SK")[5:]): r for r in by["ROOM"]}
no_room = [h for h in hotels if not any(k[0] == h for k in rooms)]
orphan = [k for k in rooms if k[0] not in hotels]
c.step("DI-05", "Mỗi khách sạn có ít nhất một phòng; không có phòng mồ côi", "0 lỗi",
       f"{len(rooms)} phòng; khách sạn không có phòng: {no_room}; phòng mồ côi: {orphan}", not no_room and not orphan)

bookings = by["BOOKING"]
errs = []
for b in bookings:
    bid, uid, hid, rid = v(b, "bookingId"), v(b, "PK")[6:], v(b, "hotelId"), v(b, "roomId")
    ci, co = date.fromisoformat(v(b, "checkIn")), date.fromisoformat(v(b, "checkOut"))
    room = rooms.get((hid, rid))
    if uid not in users or v(b, "guestId") != uid:
        errs.append(f"{bid}: khách không tồn tại")
    if room is None:
        errs.append(f"{bid}: phòng không tồn tại")
        continue
    if v(b, "SK") != f"BOOKING#{bid}" or v(b, "GSI1PK") != f"HOTEL#{hid}" or v(b, "GSI1SK") != f"CHECKIN#{ci}#{bid}":
        errs.append(f"{bid}: khóa sai")
    if (co - ci).days != v(b, "nights") or v(b, "nights") < 1:
        errs.append(f"{bid}: số đêm sai")
    if v(b, "total") != v(b, "pricePerNight") * v(b, "nights"):
        errs.append(f"{bid}: tổng tiền sai")
    if v(b, "hotelName") != v(hotels[hid], "name") or v(b, "roomType") != v(room, "type"):
        errs.append(f"{bid}: tên khách sạn/loại phòng không khớp")
    if v(b, "guests") is not None and v(b, "guests") > v(room, "maxGuest"):
        errs.append(f"{bid}: vượt sức chứa")
c.step("DI-06", "Booking: khách và phòng tồn tại, khóa chính và GSI1 đúng, số đêm, tổng tiền = giá x đêm, sức chứa",
       "0 lỗi", f"{len(bookings)} booking, lỗi: {errs[:5]}", not errs)

st = Counter((v(b, "status"), v(b, "paymentStatus")) for b in bookings)
bad = []
for b in bookings:
    ci, co, s, p = date.fromisoformat(v(b, "checkIn")), date.fromisoformat(v(b, "checkOut")), v(b, "status"), v(b, "paymentStatus")
    if s == "completed" and (co > TODAY or p != "paid"):
        bad.append(f"{v(b, 'bookingId')}: completed nhưng chưa trả phòng hoặc chưa thanh toán")
    if s == "confirmed" and co <= TODAY:
        bad.append(f"{v(b, 'bookingId')}: đã qua ngày trả phòng mà vẫn confirmed")
    if p == "refund_pending" and s != "cancelled":
        bad.append(f"{v(b, 'bookingId')}: chờ hoàn tiền nhưng không bị hủy")
    if s not in ("confirmed", "completed", "cancelled") or p not in ("paid", "unpaid", "refund_pending"):
        bad.append(f"{v(b, 'bookingId')}: trạng thái lạ")
c.step("DI-07", f"Trạng thái hợp lệ theo ngày {TODAY:%d/%m/%Y} (completed đã trả phòng và đã thanh toán, ...)", "0 lỗi",
       f"{dict(sorted(st.items()))}, lỗi: {bad[:5]}", not bad)

nights = defaultdict(list)
for b in bookings:
    if v(b, "status") == "cancelled":
        continue
    ci = date.fromisoformat(v(b, "checkIn"))
    for k in range(v(b, "nights")):
        nights[(v(b, "hotelId"), v(b, "roomId"), ci + timedelta(days=k))].append(v(b, "bookingId"))
clash = {f"{h}/{r}/{d}": ids for (h, r, d), ids in nights.items() if len(ids) > 1}
c.step("DI-08", "Không có hai booking không hủy cùng phòng cùng đêm", "0 đêm bị trùng", list(clash.items())[:5], not clash)

confirmed = {v(b, "bookingId"): b for b in bookings if v(b, "status") == "confirmed"}
need = set()
for bid, b in confirmed.items():
    ci = date.fromisoformat(v(b, "checkIn"))
    for k in range(v(b, "nights")):
        need.add((v(b, "hotelId"), v(b, "roomId"), str(ci + timedelta(days=k)), bid))
have = {(v(lk, "hotelId"), v(lk, "roomId"), v(lk, "SK")[6:], v(lk, "bookingId")) for lk in by["ROOMLOCK"]}
missing, extra = need - have, have - need
c.step("DI-09", "Khóa đêm: mỗi đêm của booking confirmed có đúng một khóa; không có khóa thừa", "thiếu 0, thừa 0",
       f"{len(have)} khóa; thiếu {len(missing)}: {sorted(missing)[:3]}; thừa {len(extra)}: {sorted(extra)[:3]}",
       not missing and not extra)

months = Counter(v(b, "checkIn")[:7] for b in bookings)
c.step("DI-10", "Phân bố booking theo tháng nhận phòng (đủ dữ liệu cho truy vấn doanh thu theo tháng)",
       "ít nhất 6 tháng có booking", dict(sorted(months.items())), len(months) >= 6)

c.finish()
