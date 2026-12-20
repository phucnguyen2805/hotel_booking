"""Chụp màn hình công cụ GUI thật đang kết nối tới CSDL demo (dữ liệu sau kịch bản e2e_ui.py).

dynamodb-admin (:8002) -> DynamoDB Local; mongo-express (:8081) -> MongoDB; RedisInsight (:5540) -> Redis.
Kết quả: <out>/Gxx_*.png và <out>/gui_steps.json
"""
import json
import sys
import urllib.parse
from pathlib import Path

import requests
from playwright.sync_api import sync_playwright

OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "gui")
OUT.mkdir(parents=True, exist_ok=True)
APP, DDB, ME, RI = "http://localhost:8080", "http://localhost:8002", "http://localhost:8081", "http://localhost:5540"
log = []

# Tạo dữ liệu Redis bằng chính API của ứng dụng
s = requests.Session()
tok = s.post(f"{APP}/auth/login", json={"email": "admin.demo@example.test", "password": "Demo#2026"}).json()["token"]
H = {"Authorization": f"Bearer {tok}"}
for q in ["city=Đà Nẵng", "city=Hà Nội&minStars=4", "maxPrice=1000000&roomType=Standard"]:
    s.get(f"{APP}/hotels/search?{q}")
# leaderboard:hotels giữ nguyên như seed_demo_data.sh dựng từ DynamoDB
import redis as _r
lb = _r.Redis(port=6379, decode_responses=True).zrevrange("leaderboard:hotels", 0, 4, withscores=True)
s.post(f"{APP}/auth/forgot-password", json={"email": "an.demo@example.test"})
log.append({"chuan_bi_redis": "3 lượt tìm kiếm (cache), 1 yêu cầu OTP; leaderboard giữ nguyên từ DynamoDB",
            "leaderboard_top5": lb})

# RedisInsight: chấp nhận điều khoản và thêm kết nối qua API nội bộ của chính công cụ
requests.patch(f"{RI}/api/settings", json={"agreements": {"eula": True, "analytics": False, "notifications": False,
                                                            "encryption": False}})
dbs = requests.get(f"{RI}/api/databases").json()
db = next((d for d in dbs if d.get("name") == "hotel-booking-demo"), None)
if not db:
    db = requests.post(f"{RI}/api/databases", json={"name": "hotel-booking-demo", "host": "redis", "port": 6379}).json()
ri_id = db["id"]


def shot(page, name, desc, url=None, wait=1500, full=True, idle=True):
    if url:
        page.goto(url)
    page.wait_for_load_state("networkidle" if idle else "load")
    page.wait_for_timeout(wait)
    f = f"{name}.png"
    page.screenshot(path=str(OUT / f), full_page=full)
    log.append({"file": f, "mo_ta": desc, "url": page.url})
    print(f, page.url)


with sync_playwright() as p:
    b = p.chromium.launch()
    page = b.new_context(viewport={"width": 1440, "height": 900}).new_page()

    # DynamoDB
    shot(page, "G01_dynamodb_admin_danh_sach_bang", "dynamodb-admin: danh sách bảng trên DynamoDB Local", DDB + "/")
    shot(page, "G02_dynamodb_admin_items", "dynamodb-admin: Scan các item của bảng HotelBooking (PK/SK, nhiều loại thực thể)",
         DDB + "/tables/HotelBooking")
    shot(page, "G03_dynamodb_admin_meta", "dynamodb-admin: cấu trúc bảng, KeySchema và GSI1", DDB + "/tables/HotelBooking/meta")
    key = urllib.parse.quote(json.dumps({"PK": "HOTEL#H01", "SK": "META"}))
    shot(page, "G04_dynamodb_admin_item_hotel", "dynamodb-admin: item HOTEL#H01/META có GSI1PK=CITY#Đà Nẵng",
         f"{DDB}/tables/HotelBooking/items/{urllib.parse.quote('HOTEL#H01')},META")

    def ddb_query(index, pk_val, sk_op=None, sk_val=None):
        """Điền đúng hàng khóa phân vùng / khóa sắp xếp theo tên khóa; bỏ các hàng lọc khác."""
        page.goto(DDB + "/tables/HotelBooking")
        page.wait_for_load_state("networkidle")
        page.select_option("select[name=operationType]", "query")
        page.select_option("select[name=queryableSelection]", index)
        page.wait_for_timeout(600)
        pk_name, sk_name = ("GSI1PK", "GSI1SK") if index == "GSI1" else ("PK", "SK")
        rows = page.locator("input.filter-row-key")
        for i in range(rows.count() - 1, -1, -1):
            key_input = rows.nth(i)
            if not key_input.is_visible():
                continue
            row = key_input.locator("xpath=ancestor::*[.//select[contains(@class,'filter-row-operator')]][1]")
            name = key_input.input_value()
            if key_input.evaluate("e => e.readOnly"):  # hàng khóa phân vùng: tên khóa chỉ đọc, giá trị bắt buộc
                row.locator("input.filter-row-value[required]").fill(pk_val)
            elif name == sk_name and sk_op:
                row.locator("select.filter-row-operator").select_option(sk_op)
                row.locator("input.filter-row-value").fill(sk_val)
            else:
                rm = row.locator("button.filter-remove")
                if rm.count() and rm.first.is_visible():
                    rm.first.click()
        page.get_by_role("button", name="Search").click()
        page.wait_for_timeout(1200)

    ddb_query("GSI1", "CITY#Đà Nẵng")
    shot(page, "G05_dynamodb_admin_query_gsi1_thanh_pho", "dynamodb-admin: Query GSI1 với GSI1PK = CITY#Đà Nẵng (khách sạn theo thành phố)")
    ddb_query("GSI1", "HOTEL#H01", "begins_with", "CHECKIN#2027-0")
    shot(page, "G06_dynamodb_admin_query_gsi1_booking_theo_ngay",
         "dynamodb-admin: Query GSI1 GSI1PK = HOTEL#H01 AND begins_with(GSI1SK, CHECKIN#2027-0): booking của khách sạn theo ngày nhận phòng")
    ddb_query("table", "HOTEL#H01", "begins_with", "ROOM#")
    shot(page, "G07_dynamodb_admin_query_phong", "dynamodb-admin: Query bảng PK = HOTEL#H01 AND begins_with(SK, ROOM#)")
    ddb_query("table", "ROOMLOCK#H01#R101")
    shot(page, "G08_dynamodb_admin_query_khoa_dem", "dynamodb-admin: Query khóa đêm của phòng H01/R101")

    # MongoDB
    shot(page, "G09_mongo_express_database", "mongo-express: database hotel_booking và các collection", ME + "/db/hotel_booking/")
    shot(page, "G10_mongo_express_reviews", "mongo-express: collection reviews (document thật, gồm đánh giá tạo từ giao diện) và danh sách index",
         ME + "/db/hotel_booking/reviews")
    q = urllib.parse.quote('{"hotelId":"H01","stars":{"$gte":4}}')
    shot(page, "G11_mongo_express_query_reviews", "mongo-express: truy vấn reviews {hotelId: H01, stars >= 4}",
         f"{ME}/db/hotel_booking/reviews?skip=0&key=&value=&type=&query={q}&projection=")
    shot(page, "G12_mongo_express_feedbacks", "mongo-express: collection hotel_feedbacks", ME + "/db/hotel_booking/hotel_feedbacks")

    # Redis
    shot(page, "G13_redisinsight_browser", "RedisInsight Browser: các khóa ứng dụng tạo (cache, leaderboard, OTP)",
         f"{RI}/{ri_id}/browser", wait=5000, full=False, idle=False)
    try:
        page.mouse.click(675, 184)  # nút chuyển sang dạng danh sách (hiện tên khóa đầy đủ)
        page.wait_for_timeout(1500)
        shot(page, "G13b_redisinsight_browser_list", "RedisInsight Browser dạng danh sách: tên khóa, kiểu dữ liệu, TTL", wait=1000, full=False, idle=False)
        page.get_by_text("leaderboard:hotels").first.click()
        shot(page, "G14_redisinsight_leaderboard", "RedisInsight: Sorted Set leaderboard:hotels với điểm từng khách sạn", wait=2500, full=False, idle=False)
    except Exception as e:
        log.append({"loi": f"Không mở được khóa leaderboard: {e!r}"})
    try:
        page.goto(f"{RI}/{ri_id}/workbench")
        page.wait_for_timeout(4000)
        ed = page.locator(".monaco-editor").first
        ed.click()
        page.keyboard.type("ZREVRANGE leaderboard:hotels 0 -1 WITHSCORES")
        page.keyboard.press("Control+Enter")
        page.wait_for_timeout(2500)
        shot(page, "G15_redisinsight_workbench_zrevrange", "RedisInsight Workbench: ZREVRANGE leaderboard:hotels 0 -1 WITHSCORES", wait=500, full=False, idle=False)
    except Exception as e:
        log.append({"loi": f"Workbench: {e!r}"})
    b.close()

(OUT / "gui_steps.json").write_text(json.dumps(log, ensure_ascii=False, indent=1), encoding="utf-8")
print("RedisInsight database id:", ri_id)
