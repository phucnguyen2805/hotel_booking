// CRUD, lọc, sắp xếp, phân trang và kiểm tra chỉ mục trên MongoDB (chạy sau 02).
// Chạy: mongosh "mongodb://localhost:27018" --file 03_crud_queries.js
// Dữ liệu mẫu được đánh dấu seedTag:"script-demo"; đầu script xóa đúng các document có nhãn này rồi nạp lại,
// nên chạy lặp cho cùng kết quả và không chạm vào document do ứng dụng tạo.
const dbName = process.env.MONGO_DB || "hotel_booking";
const target = db.getSiblingDB(dbName);
const TAG = "script-demo";
let pass = 0, fail = 0;
function check(code, title, ok, actual) {
  print(`[${code}] ${title}\n  Thực tế: ${JSON.stringify(actual)}\n  Kết quả: ${ok ? "PASS" : "FAIL"}`);
  ok ? pass++ : fail++;
}
print(`Database: ${dbName}`);
const d = s => new Date(s);

// ---------- CREATE ----------
target.reviews.deleteMany({ seedTag: TAG });
target.hotel_feedbacks.deleteMany({ seedTag: TAG });
const reviews = [
  ["H01", "U001", "Nguyễn Văn An", 5, "Phòng sạch, view biển đẹp", "2026-11-02T08:00:00Z"],
  ["H01", "U002", "Trần Thị Bình", 4, "Nhân viên thân thiện", "2026-11-15T09:30:00Z"],
  ["H01", "U003", "Lê Minh Châu", 3, "Bữa sáng ít món", "2026-12-01T07:10:00Z"],
  ["H02", "U001", "Nguyễn Văn An", 4, "Gần phố cổ, tiện đi lại", "2026-10-20T10:00:00Z"],
  ["H02", "U003", "Lê Minh Châu", 2, "Phòng hơi ồn", "2026-12-05T21:00:00Z"],
  ["H03", "U002", "Trần Thị Bình", 5, "Yên tĩnh, bên sông rất đẹp", "2026-12-10T15:45:00Z"],
];
const ins = target.reviews.insertMany(reviews.map(([hotelId, userId, userName, stars, comment, at]) => ({
  hotelId, userId, userName, stars: NumberInt(stars), comment, status: "approved", createdAt: d(at), seedTag: TAG })));
target.hotel_feedbacks.insertMany([
  { hotelId: "H01", userId: "U001", userName: "Nguyễn Văn An", content: "Wifi tầng 3 yếu", status: "new", createdAt: d("2026-12-02T10:00:00Z"), seedTag: TAG },
  { hotelId: "H01", userId: "U002", userName: "Trần Thị Bình", content: "Đề nghị thêm món chay", status: "done", createdAt: d("2026-11-20T10:00:00Z"), seedTag: TAG },
  { hotelId: "H02", userId: "U003", userName: "Lê Minh Châu", content: "Thang máy hay hỏng", status: "new", createdAt: d("2026-12-06T10:00:00Z"), seedTag: TAG },
]);
check("MQ-01", "insertMany 6 review + 3 góp ý", Object.keys(ins.insertedIds).length === 6,
  { reviews: Object.keys(ins.insertedIds).length, feedbacks: target.hotel_feedbacks.countDocuments({ seedTag: TAG }) });

// ---------- READ: lọc + chiếu + sắp xếp ----------
const h01 = target.reviews.find({ hotelId: "H01", seedTag: TAG }, { _id: 0, userName: 1, stars: 1, createdAt: 1 })
  .sort({ createdAt: -1 }).toArray();
check("MQ-02", "find hotelId=H01, sort createdAt giảm dần (giống trang chi tiết khách sạn)",
  h01.length === 3 && h01[0].userName === "Lê Minh Châu", h01.map(r => `${r.userName}:${r.stars}`));

const good = target.reviews.countDocuments({ seedTag: TAG, stars: { $gte: 4 }, hotelId: { $in: ["H01", "H02"] } });
check("MQ-03", "Lọc stars >= 4 và hotelId thuộc [H01, H02] ($gte, $in)", good === 3, good);

const page2 = target.reviews.find({ seedTag: TAG }, { _id: 0, comment: 1 }).sort({ createdAt: -1 }).skip(2).limit(2).toArray();
check("MQ-04", "Phân trang: trang 2, mỗi trang 2 review (skip/limit)", page2.length === 2, page2.map(r => r.comment));

const kw = target.reviews.countDocuments({ seedTag: TAG, comment: { $regex: "đẹp", $options: "i" } });
check("MQ-05", "Tìm theo từ khóa trong bình luận ($regex, không phân biệt hoa thường)", kw === 2, kw);

// ---------- UPDATE ----------
const up1 = target.hotel_feedbacks.updateOne({ seedTag: TAG, hotelId: "H02", status: "new" }, { $set: { status: "done", handledAt: new Date() } });
check("MQ-06", "updateOne: admin đánh dấu góp ý H02 đã xử lý", up1.modifiedCount === 1, { matched: up1.matchedCount, modified: up1.modifiedCount });

const up2 = target.reviews.updateMany({ seedTag: TAG, stars: { $lte: 2 } }, { $set: { status: "hidden" } });
check("MQ-07", "updateMany: ẩn review từ 2 sao trở xuống", up2.modifiedCount === 1, { modified: up2.modifiedCount });

// ---------- DELETE ----------
const del = target.hotel_feedbacks.deleteOne({ seedTag: TAG, status: "done", hotelId: "H01" });
check("MQ-08", "deleteOne: xóa góp ý đã xử lý của H01", del.deletedCount === 1, del.deletedCount);

// ---------- Tổng hợp nhanh ----------
const cities = target.reviews.distinct("hotelId", { seedTag: TAG });
check("MQ-09", "distinct hotelId có review", cities.length === 3, cities);

// ---------- Chỉ mục ----------
const plan = target.reviews.find({ hotelId: "H01" }).sort({ createdAt: -1 }).explain("executionStats");
const planText = JSON.stringify(plan.queryPlanner.winningPlan);
const usesIdx = planText.includes("IXSCAN") && planText.includes("idx_hotel_createdAt");
check("MQ-10", "explain: truy vấn review theo khách sạn dùng idx_hotel_createdAt (IXSCAN, không COLLSCAN)",
  usesIdx && !planText.includes("COLLSCAN"),
  { index: usesIdx ? "idx_hotel_createdAt" : null, docsExamined: plan.executionStats.totalDocsExamined, returned: plan.executionStats.nReturned });

const fplan = JSON.stringify(target.hotel_feedbacks.find({ status: "new" }).sort({ createdAt: -1 }).explain().queryPlanner.winningPlan);
check("MQ-11", "explain: lọc góp ý theo status dùng idx_status_createdAt", fplan.includes("idx_status_createdAt"), fplan.includes("IXSCAN") ? "IXSCAN" : fplan);

print(`TỔNG: ${pass}/${pass + fail} PASS`);
if (fail) quit(1);
