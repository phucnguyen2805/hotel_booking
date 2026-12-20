"""Hồi quy BUG-019 trên giao diện thật: thẻ "Booking tháng này" và "Doanh thu tháng này" của dashboard admin.

Giá trị mong đợi tính độc lập bằng Scan trực tiếp DynamoDB: booking không bị hủy, ngày nhận phòng thuộc tháng hiện tại.
Chỉ đọc dữ liệu, không ghi gì vào CSDL. Kết quả: <out>/result.json, <out>/dashboard.png
"""
import json
import sys
from datetime import date, datetime
from pathlib import Path

import boto3
from playwright.sync_api import sync_playwright

BASE = "http://localhost:8080"
OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "out")
OUT.mkdir(parents=True, exist_ok=True)
ADMIN_EMAIL, ADMIN_PW = "admin.demo@example.test", "Demo#2026"
ddb = boto3.client("dynamodb", endpoint_url="http://localhost:8000", region_name="us-east-1",
                   aws_access_key_id="local", aws_secret_access_key="local")

month = date.today().strftime("%Y-%m")
items, kw = [], {"TableName": "HotelBooking"}
while True:
    r = ddb.scan(**kw)
    items += r["Items"]
    if "LastEvaluatedKey" not in r:
        break
    kw["ExclusiveStartKey"] = r["LastEvaluatedKey"]
bookings = [i for i in items if i["SK"]["S"].startswith("BOOKING#")]
active = [b for b in bookings if b.get("status", {}).get("S") != "cancelled"]
in_month = [b for b in active if b.get("checkIn", {}).get("S", "").startswith(month)]
exp_count = len(in_month)
exp_revenue = sum(int(b["total"]["N"]) for b in in_month if "total" in b)
all_time_count = len(active)
all_time_revenue = sum(int(b["total"]["N"]) for b in active if "total" in b)

with sync_playwright() as p:
    browser = p.chromium.launch()
    page = browser.new_context(viewport={"width": 1366, "height": 900}, locale="vi-VN").new_page()
    page.goto(f"{BASE}/login.html")
    page.fill("#email", ADMIN_EMAIL)
    page.fill("#password", ADMIN_PW)
    page.click("button.auth-button[type=submit]")
    page.wait_for_load_state("networkidle")
    page.goto(f"{BASE}/admin.html")
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(1500)
    page.screenshot(path=str(OUT / "dashboard.png"), full_page=True)
    ui_count = page.inner_text("#bookingCount").strip()
    ui_revenue = page.inner_text("#revenueCount").strip()
    titles = page.locator(".stat-title").all_inner_texts()
    browser.close()

ui_revenue_num = int("".join(ch for ch in ui_revenue if ch.isdigit()) or 0)
checks = [
    {"id": "B19-01", "check": "Thẻ Booking tháng này = số booking không hủy, nhận phòng trong " + month,
     "expected": exp_count, "actual": ui_count, "pass": ui_count == str(exp_count)},
    {"id": "B19-02", "check": "Thẻ Doanh thu tháng này = tổng tiền các booking đó",
     "expected": exp_revenue, "actual": ui_revenue, "pass": ui_revenue_num == exp_revenue},
    {"id": "B19-03", "check": "Nhãn thẻ ghi rõ cách tính theo ngày nhận phòng",
     "expected": "có 'tháng này (theo ngày nhận phòng)'", "actual": [t.strip() for t in titles],
     "pass": sum("tháng này (theo ngày nhận phòng)" in t for t in titles) == 2},
]
result = {"run_at": datetime.now().isoformat(timespec="seconds"), "month": month,
          "reference_all_time": {"bookings": all_time_count, "revenue": all_time_revenue},
          "checks": checks}
(OUT / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
for c in checks:
    print(("PASS" if c["pass"] else "FAIL"), c["id"], c["check"], "| mong đợi:", c["expected"], "| thực tế:", c["actual"])
print("Tham chiếu toàn thời gian (giá trị cũ thẻ từng hiển thị):", all_time_count, "booking,", all_time_revenue, "đ")
sys.exit(0 if all(c["pass"] for c in checks) else 1)
