"""Kiểm thử end-to-end qua giao diện thật (Playwright + Chromium) trên ứng dụng đang chạy ở :8080.

Mỗi bước: thao tác trên trình duyệt -> chụp màn hình -> ghi các lời gọi API (method, url, status)
-> đọc trực tiếp DynamoDB/MongoDB/Redis để xác nhận dữ liệu thay đổi đúng.
Kết quả: <out>/steps.json, <out>/NN_ten.png
"""
import json
import re
import sys
import time
from datetime import datetime
from pathlib import Path

import boto3
import redis
from playwright.sync_api import sync_playwright
from pymongo import MongoClient

BASE = "http://localhost:8080"
OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "out")
OUT.mkdir(parents=True, exist_ok=True)
ddb = boto3.client("dynamodb", endpoint_url="http://localhost:8000", region_name="us-east-1",
                   aws_access_key_id="local", aws_secret_access_key="local")
mongo = MongoClient("mongodb://localhost:27018")["hotel_booking"]
rds = redis.Redis(port=6379, decode_responses=True)
RUN = datetime.now().strftime("%H%M%S")
CUST_EMAIL = f"e2e.khach{RUN}@example.test"
CUST_PW = "Khach#2026"
ADMIN_EMAIL, ADMIN_PW = "admin.demo@example.test", "Demo#2026"
CI, CO = "2027-02-10", "2027-02-12"

steps, api_log, LAST = [], [], []
n = 0


def record(page, name, scenario, action, expected, verify):
    """Chụp màn hình, ghi lời gọi API kể từ bước trước, chạy hàm xác nhận dữ liệu."""
    global n
    n += 1
    shot = f"{n:02d}_{name}.png"
    page.wait_for_timeout(600)
    page.screenshot(path=str(OUT / shot), full_page=True)
    global LAST
    calls = api_log[:]
    LAST = calls
    api_log.clear()
    try:
        actual, ok = verify()
    except Exception as e:  # ghi lại lỗi, không che giấu
        actual, ok = f"Lỗi khi xác nhận: {e!r}", False
    steps.append({"no": n, "scenario": scenario, "action": action, "expected": expected, "actual": actual,
                  "status": "PASS" if ok else "FAIL", "screenshot": shot, "url": page.url, "api_calls": calls})
    print(f"[{n:02d}] {'PASS' if ok else 'FAIL'} {scenario}: {action}\n     {actual}")


def ddb_get(pk, sk):
    return ddb.get_item(TableName="HotelBooking", Key={"PK": {"S": pk}, "SK": {"S": sk}}).get("Item")


def login(page, email, pw):
    page.goto(f"{BASE}/login.html")
    page.fill("#email", email)
    page.fill("#password", pw)
    page.click("button.auth-button[type=submit]")
    # ứng dụng chờ 600 ms rồi mới chuyển trang: đợi rời trang đăng nhập để lần goto sau không bị chen ngang
    page.wait_for_url(lambda u: "login.html" not in u, timeout=10000)
    page.wait_for_load_state("networkidle")


def logout(page):
    page.evaluate("localStorage.clear(); sessionStorage.clear()")


with sync_playwright() as p:
    browser = p.chromium.launch()
    ctx = browser.new_context(viewport={"width": 1366, "height": 900}, locale="vi-VN")
    page = ctx.new_page()
    console_errors = []
    page.on("console", lambda m: console_errors.append(m.text) if m.type == "error" else None)
    page.on("dialog", lambda d: d.accept())

    def on_response(resp):
        path = resp.url.replace(BASE, "")
        if resp.request.resource_type in ("fetch", "xhr"):
            api_log.append(f"{resp.request.method} {path} -> {resp.status}")
    page.on("response", on_response)

    # KỊCH BẢN A: DynamoDB
    page.goto(BASE + "/")
    page.wait_for_load_state("networkidle")
    record(page, "trang_chu", "A-DynamoDB", "Mở địa chỉ gốc /", "Chuyển sang trang tìm kiếm search.html",
           lambda: (page.url, page.url.endswith("/search.html")))

    def v_search():
        txt = page.inner_text("#hotelResults")
        keys = list(rds.scan_iter("cache:hotels:search:*"))
        return f"Sea View: {'Sea View' in txt}; Mỹ Khê: {'Mỹ Khê' in txt}; khóa cache Redis: {keys[:2]}", \
            "Sea View" in txt and "Mỹ Khê" in txt and bool(keys)

    page.goto(BASE + "/search.html")
    page.fill("#city", "Đà Nẵng")
    page.click("button.search-button")
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(800)
    record(page, "tim_kiem_da_nang", "A-DynamoDB", "Tìm khách sạn ở Đà Nẵng (GSI1 theo thành phố)",
           "Hiện H01, H04, H10 (có Sea View, Mỹ Khê); Redis có khóa cache:hotels:search:*",
           lambda: v_search())

    page.goto(BASE + "/register.html")
    page.fill("input[type=text], #name", "Khách E2E")
    page.fill("input[type=email]", CUST_EMAIL)
    pw_fields = page.locator("input[type=password]")
    for i in range(pw_fields.count()):
        pw_fields.nth(i).fill(CUST_PW)
    page.click("button[type=submit]")
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(1000)

    def v_register():
        e = ddb_get(f"EMAIL#{CUST_EMAIL}", "META")
        if not e:
            return "Không thấy item EMAIL#", False
        u = ddb_get(f"USER#{e['userId']['S']}", "META")
        return f"USER#{e['userId']['S']}: passwordHash={u['passwordHash']['S'][:7]}..., có thuộc tính password={'password' in u}", \
            u["passwordHash"]["S"].startswith("$2") and "password" not in u
    record(page, "dang_ky", "A-DynamoDB", "Đăng ký tài khoản khách hàng mới", "Tạo USER# + EMAIL#, mật khẩu băm BCrypt", v_register)
    cust_id = ddb_get(f"EMAIL#{CUST_EMAIL}", "META")["userId"]["S"]

    def v_token():
        tok = page.evaluate("JSON.stringify(Object.assign({}, localStorage))")
        m = re.search(r"v1\.[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]+", tok)
        return (f"Tìm thấy token {m.group(0)[:8]}... trong localStorage" if m else f"Không thấy token: {tok[:150]}"), bool(m)

    login(page, CUST_EMAIL, CUST_PW)
    record(page, "dang_nhap_khach", "A-DynamoDB", "Đăng nhập khách hàng", "Token v1.* lưu ở trình duyệt",
           lambda: v_token())

    def v_rooms():
        rooms = page.inner_text("#roomResults")
        return (f"{page.inner_text('#availabilityMessage').strip()}; API: {[c for c in LAST if 'available' in c or 'reviews' in c]}"), \
            any("rooms/available" in c and c.endswith("200") for c in LAST) and any("/reviews/hotel/H01" in c for c in LAST)

    page.goto(f"{BASE}/hotel.html?id=H01")
    page.wait_for_load_state("networkidle")
    page.fill("#checkIn", CI)
    page.fill("#checkOut", CO)
    page.click("button[onclick='checkAvailableRooms()']")
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(1200)
    record(page, "chi_tiet_H01_chon_ngay", "A-DynamoDB", f"Xem H01, chọn ngày {CI} đến {CO}",
           "Danh sách phòng trống theo ngày (Query khóa đêm), đánh giá từ MongoDB",
           lambda: v_rooms())

    page.locator("#roomResults button").first.click()
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(800)
    record(page, "trang_dat_phong", "A-DynamoDB", "Chọn phòng đầu tiên, mở trang đặt phòng", "Trang booking có hotelId/roomId/ngày",
           lambda: (page.url, "booking.html" in page.url))
    booked_room = re.search(r"roomId=([^&]+)", page.url).group(1)

    score_before = rds.zscore("leaderboard:hotels", "H01") or 0.0
    page.click("button.confirm-button")
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(1500)

    def v_booking():
        items = ddb.query(TableName="HotelBooking", KeyConditionExpression="PK = :p AND begins_with(SK, :b)",
                          ExpressionAttributeValues={":p": {"S": f"GUEST#{cust_id}"}, ":b": {"S": "BOOKING#"}})["Items"]
        if not items:
            return "Không có booking trong DynamoDB", False
        b = items[0]
        locks = ddb.query(TableName="HotelBooking", KeyConditionExpression="PK = :p",
                          ExpressionAttributeValues={":p": {"S": f"ROOMLOCK#H01#{booked_room}"}})["Items"]
        mine = [l["SK"]["S"] for l in locks if l["bookingId"]["S"] == b["bookingId"]["S"]]
        score = rds.zscore("leaderboard:hotels", "H01")
        return (f"{b['bookingId']['S']} {b['status']['S']} total={b['total']['N']} (={b['pricePerNight']['N']}×{b['nights']['N']}); "
                f"khóa đêm {mine}; Redis ZSCORE leaderboard:hotels H01: {score_before} -> {score}"), \
            b["status"]["S"] == "confirmed" and len(mine) == 2 and score == score_before + 1
    record(page, "dat_phong_thanh_cong", "A-DynamoDB", "Xác nhận đặt phòng", "Booking confirmed, server tính tiền, 2 khóa đêm, leaderboard H01 tăng đúng 1", v_booking)
    booking_id = ddb.query(TableName="HotelBooking", KeyConditionExpression="PK = :p AND begins_with(SK, :b)",
                           ExpressionAttributeValues={":p": {"S": f"GUEST#{cust_id}"}, ":b": {"S": "BOOKING#"}})["Items"][0]["bookingId"]["S"]

    page.goto(f"{BASE}/payment.html?bookingId={booking_id}")
    page.wait_for_load_state("networkidle")
    page.select_option("#paymentMethod", index=1) if page.locator("#paymentMethod option").count() > 1 else None
    page.click("#payBtn")
    page.wait_for_timeout(1500)

    def v_pay():
        b = ddb_get(f"GUEST#{cust_id}", f"BOOKING#{booking_id}")
        return f"paymentStatus={b.get('paymentStatus', {}).get('S')}, method={b.get('paymentMethod', {}).get('S')}, paidAt={b.get('paidAt', {}).get('S')}", \
            b.get("paymentStatus", {}).get("S") == "paid"
    record(page, "thanh_toan", "A-DynamoDB", "Thanh toán mô phỏng", "paymentStatus=paid, có paymentMethod, paidAt", v_pay)

    page.goto(BASE + "/user.html")
    page.wait_for_load_state("networkidle")
    page.click("button.user-tab[data-tab=history]")
    page.wait_for_timeout(1200)
    record(page, "lich_su_da_thanh_toan", "A-DynamoDB", "Xem lịch sử đặt phòng", "Booking hiển thị 'Đã thanh toán'",
           lambda: (lambda t: (f"Có {booking_id}: {booking_id in t}; 'Đã thanh toán': {'Đã thanh toán' in t}",
                                booking_id in t and "Đã thanh toán" in t))(page.inner_text("body")))

    # đặt trùng bằng tài khoản thứ hai (dữ liệu mẫu)
    logout(page)
    login(page, "binh.demo@example.test", "Demo#2026")
    page.goto(f"{BASE}/booking.html?hotelId=H01&roomId={booked_room}&checkIn=2027-02-11&checkOut=2027-02-13&maxGuest=2")
    page.wait_for_load_state("networkidle")
    page.click("button.confirm-button")
    page.wait_for_timeout(1500)
    record(page, "dat_trung_bi_chan", "A-DynamoDB", "Khách khác đặt cùng phòng trùng đêm 11/02", "API trả 409, không tạo booking",
           lambda: (f"{[c for c in LAST if 'POST /bookings' in c]}; thông báo: {page.inner_text('#bookingMessage')[:120]}",
                    any("POST /bookings" in c and c.endswith("409") for c in LAST)))

    # KỊCH BẢN B: MongoDB
    logout(page)
    login(page, CUST_EMAIL, CUST_PW)
    page.goto(f"{BASE}/hotel.html?id=H01")
    page.wait_for_load_state("networkidle")
    comment = f"Đánh giá E2E {RUN}: phòng sạch"
    if page.locator("#reviewStars").count():
        page.select_option("#reviewStars", "5")
    page.fill("#reviewComment", comment)
    page.click("#submitReview")
    page.wait_for_timeout(1500)
    record(page, "viet_danh_gia", "B-MongoDB", "Khách đã đặt phòng viết đánh giá 5 sao cho H01",
           "Document mới trong reviews, userId lấy từ token",
           lambda: (lambda d: (f"{ {k: d.get(k) for k in ('hotelId', 'userId', 'stars', 'status')} }" if d else f"Không thấy document; API: {LAST}",
                                bool(d) and d.get("userId") == cust_id))(mongo.reviews.find_one({"comment": comment})))

    fb = f"Góp ý E2E {RUN}: nên có thêm ổ cắm cạnh giường"
    if page.locator("#feedbackContent").count():
        page.fill("#feedbackContent", fb)
        page.locator("#feedbackSection button").first.click()
        page.wait_for_timeout(1500)
    record(page, "gui_gop_y", "B-MongoDB", "Gửi góp ý cho khách sạn", "Document mới trong hotel_feedbacks, status=new",
           lambda: (lambda d: (f"status={d.get('status')}, hotelId={d.get('hotelId')}, userId={d.get('userId')}" if d else f"Không thấy document; API: {LAST}",
                                bool(d) and d.get("status") == "new"))(mongo.hotel_feedbacks.find_one({"content": fb})))

    # hủy booking đã thanh toán qua giao diện
    page.goto(BASE + "/user.html")
    page.wait_for_load_state("networkidle")
    page.click("button.user-tab[data-tab=history]")
    page.wait_for_timeout(800)
    page.locator("button.cancel-button").first.click()
    page.locator(".ui-modal button[data-act=ok]").click()
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(1500)

    def v_cancel():
        b = ddb_get(f"GUEST#{cust_id}", f"BOOKING#{booking_id}")
        locks = ddb.query(TableName="HotelBooking", KeyConditionExpression="PK = :p",
                          ExpressionAttributeValues={":p": {"S": f"ROOMLOCK#H01#{booked_room}"}})["Items"]
        mine = [l for l in locks if l["bookingId"]["S"] == booking_id]
        ui = "Chờ hoàn tiền" in page.inner_text("body")
        return (f"status={b['status']['S']}, paymentStatus={b['paymentStatus']['S']}, khóa đêm còn lại={len(mine)}, "
                f"giao diện hiện 'Chờ hoàn tiền'={ui}"), \
            b["status"]["S"] == "cancelled" and b["paymentStatus"]["S"] == "refund_pending" and not mine and ui
    record(page, "huy_booking_da_thanh_toan", "A-DynamoDB", "Khách hủy booking đã thanh toán",
           "cancelled, refund_pending, khóa đêm bị xóa; giao diện hiện 'Chờ hoàn tiền'", v_cancel)

    # KỊCH BẢN C: Redis
    logout(page)
    page.goto(BASE + "/login.html")
    page.click("#forgotLink")
    page.fill("#forgotEmail", CUST_EMAIL)
    page.click("#otpBtn")
    page.wait_for_timeout(1500)
    otp_key = f"otp:reset:{CUST_EMAIL}"
    otp_val, otp_ttl = rds.get(otp_key), rds.ttl(otp_key)
    record(page, "quen_mat_khau_otp", "C-Redis", "Quên mật khẩu: yêu cầu OTP", "Redis có otp:reset:{email}, 0 < TTL <= 300",
           lambda: (f"OTP lưu ở Redis: {'có' if otp_val else 'không'}, TTL={otp_ttl}", bool(otp_val) and 0 < otp_ttl <= 300))
    page.fill("#otpCode", otp_val or "")
    page.fill("#newPassword", "KhachMoi#2026")
    page.locator("#resetForm button[type=submit]").click()
    page.wait_for_timeout(1500)
    record(page, "dat_lai_mat_khau", "C-Redis", "Nhập OTP, đặt mật khẩu mới", "OTP bị xóa khỏi Redis (dùng một lần)",
           lambda: (f"Khóa OTP còn tồn tại: {bool(rds.exists(otp_key))}", not rds.exists(otp_key)))
    login(page, CUST_EMAIL, "KhachMoi#2026")
    record(page, "dang_nhap_mat_khau_moi", "C-Redis", "Đăng nhập bằng mật khẩu mới", "Đăng nhập thành công",
           lambda: v_token())

    page.goto(BASE + "/")
    page.wait_for_load_state("networkidle")
    lb = rds.zrevrange("leaderboard:hotels", 0, 4, withscores=True)
    h01 = rds.zscore("leaderboard:hotels", "H01") or 0.0
    record(page, "leaderboard", "C-Redis", "Bảng xếp hạng sau khi hủy booking của kịch bản",
           f"Điểm H01 trở về giá trị trước khi đặt ({score_before:g}); điểm 0 thì bị ZREM",
           lambda: (f"H01 = {h01}; top 5 = {lb}",
                    h01 == score_before and (score_before > 0 or all(h != "H01" for h, _ in lb))))

    # truy cập trang admin bằng tài khoản khách
    page.goto(BASE + "/admin.html")
    page.wait_for_timeout(1500)
    record(page, "khach_vao_admin", "Phân quyền", "Khách hàng mở /admin.html", "Không xem được dữ liệu quản trị (API 403 hoặc chuyển trang)",
           lambda: (f"url={page.url}; API: {LAST[-4:]}", "admin.html" not in page.url or any(c.endswith("403") for c in LAST)))

    # QUẢN TRỊ
    logout(page)
    login(page, ADMIN_EMAIL, ADMIN_PW)
    page.goto(BASE + "/admin.html")
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(1500)
    record(page, "admin_dashboard", "Quản trị", "Admin xem dashboard", "Số liệu tổng hợp từ DynamoDB",
           lambda: (LAST[-4:], any("/admin/dashboard" in c and c.endswith("200") for c in LAST)))
    for sec, label, check in [("hotels", "khách sạn", "Sea View"), ("rooms", "phòng", "R101"), ("bookings", "booking", booking_id),
                              ("revenue", "doanh thu", None), ("users", "người dùng", CUST_EMAIL),
                              ("feedbacks", "góp ý", "ổ cắm"), ("audit", "nhật ký", None), ("backup", "sao lưu", None)]:
        page.locator(f"button.menu-item[onclick*=\"'{sec}'\"]").click()
        page.wait_for_load_state("networkidle")
        page.wait_for_timeout(1200)
        if sec == "revenue":
            for btn in page.locator("#revenue button, [id*=revenue] button").all()[:1]:
                btn.click()
                page.wait_for_timeout(1200)
        txt = page.inner_text("body")
        record(page, f"admin_{sec}", "Quản trị", f"Admin mở mục {label}",
               f"Hiển thị dữ liệu thật{'' if not check else ' (có ' + check + ')'}",
               lambda txt=txt, check=check: (f"API: {LAST[-3:]}", ((check is None) or (check in txt)) and not any(c.endswith(("401", "403", "500")) for c in LAST)))

    # sao lưu
    btns = page.locator("#backup button")
    if btns.count():
        btns.first.click()
        page.wait_for_timeout(2500)
    record(page, "admin_tao_backup", "Sao lưu", "Admin tạo bản sao lưu", "GET /admin/backup -> 200, có file mới",
           lambda: (LAST[-3:], any("/admin/backup" in c and c.endswith("200") for c in LAST)))

    browser.close()

(OUT / "steps.json").write_text(json.dumps({"run": RUN, "customer": CUST_EMAIL, "steps": steps,
                                            "console_errors": console_errors}, ensure_ascii=False, indent=1), encoding="utf-8")
passed = sum(s["status"] == "PASS" for s in steps)
print(f"\nTỔNG: {passed}/{len(steps)} PASS; lỗi console: {len(console_errors)}")
