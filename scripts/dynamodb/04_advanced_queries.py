"""Truy vấn nâng cao trên HotelBooking (chạy sau 02). Các bước ghi chỉ tạo item có tiền tố ADV và dọn lại.

DA-01 GSI1: khách sạn theo thành phố                 DA-06 TransactWriteItems: đặt phòng + khóa đêm
DA-02 GSI1: booking của khách sạn theo khoảng ngày    DA-07 Transaction bị hủy khi trùng 1 đêm (không ghi gì)
DA-03 Phân trang Query bằng Limit + LastEvaluatedKey   DA-08 UpdateItem có điều kiện: thanh toán, chặn lặp
DA-04 Scan + FilterExpression (doanh thu đã thanh toán) DA-09 Transaction hủy: đổi trạng thái + xóa khóa đêm
DA-05 ConditionExpression chặn email trùng            DA-10 BatchGetItem nhiều khách sạn
"""
from botocore.exceptions import ClientError

from ddb_common import TABLE, S, N, Checker, client_from_args

ddb = client_from_args("Truy vấn nâng cao HotelBooking")
c = Checker()

# DA-01
r = ddb.query(TableName=TABLE, IndexName="GSI1", KeyConditionExpression="GSI1PK = :c",
              ExpressionAttributeValues={":c": S("CITY#Đà Nẵng")})
ids = sorted(i["hotelId"]["S"] for i in r["Items"])
c.step("DA-01", "Query GSI1 GSI1PK = CITY#Đà Nẵng", "H01, H04, H10", ids, ids == ["H01", "H04", "H10"])

# DA-02
r = ddb.query(TableName=TABLE, IndexName="GSI1",
              KeyConditionExpression="GSI1PK = :h AND GSI1SK BETWEEN :a AND :b",
              ExpressionAttributeValues={":h": S("HOTEL#H01"), ":a": S("CHECKIN#2027-01-01"), ":b": S("CHECKIN#2027-01-31~")})
got = [(i["bookingId"]["S"], i["checkIn"]["S"]) for i in r["Items"]]
c.step("DA-02", "Query GSI1 booking của H01 nhận phòng trong tháng 01/2027 (BETWEEN trên GSI1SK)",
       "6 booking, theo ngày nhận phòng tăng dần: 08/01, BDEMO001 (10/01), BDEMO002 (12/01), 18/01, 21/01, 30/01", got,
       [g[0] for g in got] == ["B10913AD8", "BDEMO001", "BDEMO002", "BB7A123CA", "BD8164022", "B3E68D5B5"])

# DA-03
pages, items, start = 0, [], None
while True:
    kw = dict(TableName=TABLE, KeyConditionExpression="PK = :p", ExpressionAttributeValues={":p": S("ROOMLOCK#H01#R101")}, Limit=2)
    if start:
        kw["ExclusiveStartKey"] = start
    r = ddb.query(**kw)
    pages += 1
    items += r["Items"]
    start = r.get("LastEvaluatedKey")
    if not start:
        break
c.step("DA-03", "Phân trang Query khóa đêm H01/R101 với Limit=2", "14 item qua 8 trang (trang cuối rỗng)",
       f"{len(items)} item qua {pages} trang", len(items) == 14 and pages == 8)

# DA-04
paid_total, scanned, start = 0, 0, None
while True:
    kw = dict(TableName=TABLE, FilterExpression="entityType = :b AND paymentStatus = :p",
              ExpressionAttributeValues={":b": S("BOOKING"), ":p": S("paid")})
    if start:
        kw["ExclusiveStartKey"] = start
    r = ddb.scan(**kw)
    scanned += r["ScannedCount"]
    paid_total += sum(int(i["total"]["N"]) for i in r["Items"])
    start = r.get("LastEvaluatedKey")
    if not start:
        break
c.step("DA-04", "Scan + FilterExpression: tổng tiền booking đã thanh toán", "231 booking đã thanh toán, tổng 816.800.000",
       f"{paid_total:,} (ScannedCount={scanned}: Scan đọc cả bảng rồi mới lọc)", paid_total == 816_800_000)

# DA-05
try:
    ddb.transact_write_items(TransactItems=[
        {"Put": {"TableName": TABLE, "Item": {"PK": S("USER#UADV"), "SK": S("META"), "email": S("an.demo@example.test")},
                 "ConditionExpression": "attribute_not_exists(PK)"}},
        {"Put": {"TableName": TABLE, "Item": {"PK": S("EMAIL#an.demo@example.test"), "SK": S("META"), "userId": S("UADV")},
                 "ConditionExpression": "attribute_not_exists(PK)"}}])
    outcome = "ghi thành công (sai)"
except ClientError as e:
    reasons = [x.get("Code") for x in e.response.get("CancellationReasons", [])]
    outcome = f"{e.response['Error']['Code']} {reasons}"
no_user = "Item" not in ddb.get_item(TableName=TABLE, Key={"PK": S("USER#UADV"), "SK": S("META")})
c.step("DA-05", "Đăng ký email đã tồn tại: transaction Put USER + Put EMAIL với attribute_not_exists(PK)",
       "TransactionCanceled [None, ConditionalCheckFailed], không tạo USER#UADV", f"{outcome}, không tạo user={no_user}",
       "ConditionalCheckFailed" in outcome and no_user)


def booking_tx(bid, checkin_nights):
    tx = [{"ConditionCheck": {"TableName": TABLE, "Key": {"PK": S("HOTEL#H04"), "SK": S("ROOM#R101")},
                              "ConditionExpression": "#st <> :m", "ExpressionAttributeNames": {"#st": "status"},
                              "ExpressionAttributeValues": {":m": S("maintenance")}}},
          {"Put": {"TableName": TABLE, "Item": {"PK": S("GUEST#U003"), "SK": S(f"BOOKING#{bid}"), "entityType": S("BOOKING"),
                                                "bookingId": S(bid), "hotelId": S("H04"), "roomId": S("R101"),
                                                "checkIn": S(checkin_nights[0]), "status": S("confirmed"),
                                                "paymentStatus": S("unpaid"), "total": N(450000 * len(checkin_nights))},
                   "ConditionExpression": "attribute_not_exists(PK)"}}]
    for night in checkin_nights:
        tx.append({"Put": {"TableName": TABLE, "Item": {"PK": S("ROOMLOCK#H04#R101"), "SK": S(f"NIGHT#{night}"),
                                                        "bookingId": S(bid)},
                           "ConditionExpression": "attribute_not_exists(PK)"}})
    return tx


# DA-06
ddb.transact_write_items(TransactItems=booking_tx("BADV001", ["2027-03-01", "2027-03-02"]))
locks = ddb.query(TableName=TABLE, KeyConditionExpression="PK = :p", ExpressionAttributeValues={":p": S("ROOMLOCK#H04#R101")})["Items"]
c.step("DA-06", "TransactWriteItems: ConditionCheck phòng + Put booking + Put 2 khóa đêm", "1 booking, 2 khóa đêm",
       [i["SK"]["S"] for i in locks], len(locks) == 2)

# DA-07
try:
    ddb.transact_write_items(TransactItems=booking_tx("BADV002", ["2027-03-02", "2027-03-03"]))
    outcome = "ghi thành công (sai)"
except ClientError as e:
    outcome = f"{e.response['Error']['Code']} {[x.get('Code') for x in e.response.get('CancellationReasons', [])]}"
no_b2 = "Item" not in ddb.get_item(TableName=TABLE, Key={"PK": S("GUEST#U003"), "SK": S("BOOKING#BADV002")})
no_n3 = "Item" not in ddb.get_item(TableName=TABLE, Key={"PK": S("ROOMLOCK#H04#R101"), "SK": S("NIGHT#2027-03-03")})
c.step("DA-07", "Đặt trùng đêm 02/03: transaction bị hủy toàn bộ",
       "TransactionCanceled, khóa NIGHT#2027-03-02 lỗi; không có BADV002, không có khóa 03/03",
       f"{outcome}; không có BADV002={no_b2}; không có khóa 03/03={no_n3}",
       "TransactionCanceledException" in outcome and no_b2 and no_n3)

# DA-08
key = {"PK": S("GUEST#U003"), "SK": S("BOOKING#BADV001")}
pay = dict(TableName=TABLE, Key=key,
           UpdateExpression="SET paymentStatus = :paid, paymentMethod = :method, paidAt = :paidAt",
           ConditionExpression="attribute_exists(PK) AND #st = :confirmed AND paymentStatus <> :paid",
           ExpressionAttributeNames={"#st": "status"},
           ExpressionAttributeValues={":paid": S("paid"), ":method": S("card"), ":paidAt": S("2026-12-18T09:00:00Z"),
                                      ":confirmed": S("confirmed")})
ddb.update_item(**pay)
try:
    ddb.update_item(**pay)
    second = "ghi lần 2 (sai)"
except ClientError as e:
    second = e.response["Error"]["Code"]
st = ddb.get_item(TableName=TABLE, Key=key)["Item"]["paymentStatus"]["S"]
c.step("DA-08", "UpdateItem thanh toán có điều kiện; thanh toán lần 2 bị chặn", "paid; lần 2 ConditionalCheckFailed",
       f"{st}; lần 2: {second}", st == "paid" and second == "ConditionalCheckFailedException")

# DA-09
ddb.transact_write_items(TransactItems=[
    {"Update": {"TableName": TABLE, "Key": key, "UpdateExpression": "SET #st = :c, paymentStatus = :rf",
                "ConditionExpression": "#st = :confirmed AND paymentStatus = :paid",
                "ExpressionAttributeNames": {"#st": "status"},
                "ExpressionAttributeValues": {":c": S("cancelled"), ":confirmed": S("confirmed"), ":paid": S("paid"),
                                              ":rf": S("refund_pending")}}},
    *[{"Delete": {"TableName": TABLE, "Key": {"PK": S("ROOMLOCK#H04#R101"), "SK": S(f"NIGHT#{n}")},
                  "ConditionExpression": "bookingId = :b", "ExpressionAttributeValues": {":b": S("BADV001")}}}
      for n in ("2027-03-01", "2027-03-02")]])
b = ddb.get_item(TableName=TABLE, Key=key)["Item"]
left = ddb.query(TableName=TABLE, KeyConditionExpression="PK = :p", ExpressionAttributeValues={":p": S("ROOMLOCK#H04#R101")})["Count"]
c.step("DA-09", "Transaction hủy booking đã thanh toán: đổi trạng thái + xóa khóa đêm của chính booking",
       "cancelled, refund_pending, 0 khóa đêm", f"{b['status']['S']}, {b['paymentStatus']['S']}, {left} khóa đêm",
       b["status"]["S"] == "cancelled" and b["paymentStatus"]["S"] == "refund_pending" and left == 0)
ddb.delete_item(TableName=TABLE, Key=key)  # dọn item thử

# DA-10
r = ddb.batch_get_item(RequestItems={TABLE: {"Keys": [{"PK": S(f"HOTEL#{h}"), "SK": S("META")} for h in ("H01", "H02", "H03")],
                                             "ProjectionExpression": "hotelId, city"}})
got = sorted((i["hotelId"]["S"], i["city"]["S"]) for i in r["Responses"][TABLE])
c.step("DA-10", "BatchGetItem 3 khách sạn, chỉ lấy hotelId, city", "H01 Đà Nẵng, H02 Hà Nội, H03 Hội An", got,
       got == [("H01", "Đà Nẵng"), ("H02", "Hà Nội"), ("H03", "Hội An")])

c.finish("result_04_advanced_queries.json")
