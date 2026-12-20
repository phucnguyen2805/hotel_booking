"""Truy vấn cơ bản trên HotelBooking (chạy sau 02). Chỉ đọc, trừ bước DQ-07 tạo rồi xóa một item tạm.

DQ-01 DescribeTable         DQ-05 Query lịch sử booking của khách (sắp xếp theo SK)
DQ-02 GetItem người dùng    DQ-06 Query khóa đêm của một phòng
DQ-03 GetItem khách sạn     DQ-07 PutItem / UpdateItem / DeleteItem một item tạm
DQ-04 Query phòng của một khách sạn (begins_with SK)
"""
from ddb_common import TABLE, S, N, Checker, client_from_args

ddb = client_from_args("Truy vấn cơ bản HotelBooking")
c = Checker()

t = ddb.describe_table(TableName=TABLE)["Table"]
keys = {k["AttributeName"]: k["KeyType"] for k in t["KeySchema"]}
gsis = [g["IndexName"] for g in t.get("GlobalSecondaryIndexes", [])]
c.step("DQ-01", "DescribeTable: khóa chính và GSI", "PK=HASH, SK=RANGE, GSI1, ACTIVE",
       f"{keys}, GSI={gsis}, {t['TableStatus']}", keys == {"PK": "HASH", "SK": "RANGE"} and gsis == ["GSI1"])

u = ddb.get_item(TableName=TABLE, Key={"PK": S("USER#A001"), "SK": S("META")},
                 ProjectionExpression="#n, email, #r, #s", ExpressionAttributeNames={"#n": "name", "#r": "role", "#s": "status"})["Item"]
c.step("DQ-02", "GetItem USER#A001/META (ProjectionExpression không lấy passwordHash)", "role=ADMIN, không có passwordHash",
       {k: list(v.values())[0] for k, v in u.items()}, u["role"]["S"] == "ADMIN" and "passwordHash" not in u)

h = ddb.get_item(TableName=TABLE, Key={"PK": S("HOTEL#H01"), "SK": S("META")})["Item"]
c.step("DQ-03", "GetItem HOTEL#H01/META", "Sea View Đà Nẵng, 5 sao", f"{h['name']['S']}, {h['stars']['N']} sao",
       h["name"]["S"] == "Sea View Đà Nẵng")

r = ddb.query(TableName=TABLE, KeyConditionExpression="PK = :pk AND begins_with(SK, :room)",
              ExpressionAttributeValues={":pk": S("HOTEL#H01"), ":room": S("ROOM#")})
rooms = [(i["roomId"]["S"], int(i["price"]["N"])) for i in r["Items"]]
c.step("DQ-04", "Query phòng của H01: PK = HOTEL#H01 AND begins_with(SK, 'ROOM#')", "R101, R102, R201",
       rooms, [x[0] for x in rooms] == ["R101", "R102", "R201"])

r = ddb.query(TableName=TABLE, KeyConditionExpression="PK = :pk AND begins_with(SK, :b)",
              ExpressionAttributeValues={":pk": S("GUEST#U001"), ":b": S("BOOKING#")}, ScanIndexForward=False)
hist = [(i["bookingId"]["S"], i["status"]["S"]) for i in r["Items"]]
c.step("DQ-05", "Query lịch sử booking của U001 (ScanIndexForward=false: SK giảm dần, tức theo mã booking, không theo thời gian)",
       "4 booking: BDEMO004, BDEMO001, BBD1806E2, BA400F103",
       hist, [x[0] for x in hist] == ["BDEMO004", "BDEMO001", "BBD1806E2", "BA400F103"])

r = ddb.query(TableName=TABLE, KeyConditionExpression="PK = :pk", ExpressionAttributeValues={":pk": S("ROOMLOCK#H01#R101")})
nights = [(i["SK"]["S"], i["bookingId"]["S"]) for i in r["Items"]]
c.step("DQ-06", "Query khóa đêm của H01/R101 (sắp theo SK = NIGHT#ngày)",
       "14 đêm của 4 booking confirmed; 10–14/01/2027 thuộc BDEMO001 và BDEMO002", nights,
       len(nights) == 14 and nights[0][0] == "NIGHT#2026-12-18"
       and [n[1] for n in nights if "2027-01-10" <= n[0][6:] <= "2027-01-14"] == ["BDEMO001"] * 2 + ["BDEMO002"] * 3)

tmp = {"PK": S("HOTEL#HTMP"), "SK": S("ROOM#R999")}
ddb.put_item(TableName=TABLE, Item={**tmp, "entityType": S("ROOM"), "price": N(100000), "status": S("available")})
ddb.update_item(TableName=TABLE, Key=tmp, UpdateExpression="SET price = price + :d", ExpressionAttributeValues={":d": N(50000)})
after_update = ddb.get_item(TableName=TABLE, Key=tmp)["Item"]["price"]["N"]
ddb.delete_item(TableName=TABLE, Key=tmp)
gone = "Item" not in ddb.get_item(TableName=TABLE, Key=tmp)
c.step("DQ-07", "PutItem, UpdateItem (SET price = price + :d), DeleteItem một phòng tạm", "price=150000, sau đó bị xóa",
       f"price={after_update}, đã xóa={gone}", after_update == "150000" and gone)

c.finish("result_03_basic_queries.json")
