"""Xuất bảng HotelBooking (DynamoDB Local 8000) ra JSON có kiểu, nạp vào bảng tạm trên DynamoDB kiểm thử 8001, so sánh, rồi xóa bảng tạm.
Nguồn chỉ được đọc (Scan). Mật khẩu: file xuất bỏ thuộc tính 'password' nếu còn sót (thiết kế hiện tại chỉ có passwordHash)."""
import hashlib
import json
import sys
import time

import boto3

OUT = sys.argv[1]
kw = dict(region_name="us-east-1", aws_access_key_id="local", aws_secret_access_key="local")
src = boto3.client("dynamodb", endpoint_url="http://localhost:8000", **kw)
dst = boto3.client("dynamodb", endpoint_url="http://localhost:8001", **kw)
TMP = "HotelBooking_ImportTest"


def scan_all(c, table):
    items, kwargs = [], {"TableName": table}
    while True:
        r = c.scan(**kwargs)
        items += r["Items"]
        if "LastEvaluatedKey" not in r:
            return items
        kwargs["ExclusiveStartKey"] = r["LastEvaluatedKey"]


def digest(items):
    rows = sorted(json.dumps(i, sort_keys=True, ensure_ascii=False) for i in items)
    return hashlib.sha256("\n".join(rows).encode()).hexdigest()[:16]


items = scan_all(src, "HotelBooking")
leaked = sum(1 for i in items if "password" in i)
for i in items:
    i.pop("password", None)
with open(f"{OUT}/dynamodb_HotelBooking_export.json", "w", encoding="utf-8") as f:
    json.dump({"table": "HotelBooking", "count": len(items), "items": items}, f, ensure_ascii=False, indent=1)
print(f"Xuất {len(items)} item; thuộc tính password dạng rõ trong nguồn: {leaked}")

desc = src.describe_table(TableName="HotelBooking")["Table"]
if TMP in dst.list_tables()["TableNames"]:
    dst.delete_table(TableName=TMP)
gsi = [{"IndexName": g["IndexName"], "KeySchema": g["KeySchema"], "Projection": g["Projection"]}
       for g in desc.get("GlobalSecondaryIndexes", [])]
dst.create_table(TableName=TMP, KeySchema=desc["KeySchema"], AttributeDefinitions=desc["AttributeDefinitions"],
                 BillingMode="PAY_PER_REQUEST", **({"GlobalSecondaryIndexes": gsi} if gsi else {}))
dst.get_waiter("table_exists").wait(TableName=TMP)

with open(f"{OUT}/dynamodb_HotelBooking_export.json", encoding="utf-8") as f:
    loaded = json.load(f)["items"]
for k in range(0, len(loaded), 25):
    req = {TMP: [{"PutRequest": {"Item": it}} for it in loaded[k:k + 25]]}
    while req:
        req = dst.batch_write_item(RequestItems=req).get("UnprocessedItems") or None
        if req:
            time.sleep(0.2)

back = scan_all(dst, TMP)
ok = True
for name, a, b in [("DynamoDB số item", len(items), len(back)),
                   ("DynamoDB nội dung (sha256 toàn bộ item)", digest(items), digest(back))]:
    status = "PASS" if a == b else "FAIL"
    ok &= a == b
    print(f"{status}  {name}: nguồn={a} đích={b}" if a != b else f"{status}  {name}: {a}")
q = dst.query(TableName=TMP, IndexName="GSI1", KeyConditionExpression="GSI1PK = :c",
              ExpressionAttributeValues={":c": {"S": "CITY#Đà Nẵng"}})
ids = sorted(i["PK"]["S"] for i in q["Items"])
print(f"{'PASS' if ids else 'FAIL'}  DynamoDB GSI1 trên bảng nạp lại (CITY#Đà Nẵng): {ids}")
ok &= bool(ids)
dst.delete_table(TableName=TMP)
print(f"Đã xóa bảng {TMP} trên DynamoDB kiểm thử 8001")
sys.exit(0 if ok else 1)
