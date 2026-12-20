// Truy vấn nâng cao bằng Aggregation Pipeline (chạy sau 03; chỉ đọc).
// Chạy: mongosh "mongodb://localhost:27018" --file 04_aggregation.js
// Dữ liệu sau 03: review hiển thị H01(5,4,3), H02(4), H03(5); review H02 2 sao đã bị ẩn.
const dbName = process.env.MONGO_DB || "hotel_booking";
const target = db.getSiblingDB(dbName);
const TAG = "script-demo";
let pass = 0, fail = 0;
function check(code, title, ok, actual) {
  print(`[${code}] ${title}\n  Thực tế: ${JSON.stringify(actual)}\n  Kết quả: ${ok ? "PASS" : "FAIL"}`);
  ok ? pass++ : fail++;
}
print(`Database: ${dbName}`);

// MA-01: giống API /reviews/hotel/{id}/summary nhưng cho mọi khách sạn
const avg = target.reviews.aggregate([
  { $match: { seedTag: TAG, status: "approved" } },
  { $group: { _id: "$hotelId", totalReviews: { $sum: 1 }, averageStars: { $avg: "$stars" } } },
  { $project: { _id: 0, hotelId: "$_id", totalReviews: 1, averageStars: { $round: ["$averageStars", 2] } } },
  { $sort: { averageStars: -1, hotelId: 1 } },
]).toArray();
check("MA-01", "$match → $group → $project → $sort: điểm trung bình theo khách sạn",
  JSON.stringify(avg.map(a => [a.hotelId, a.averageStars])) === JSON.stringify([["H03", 5], ["H01", 4], ["H02", 4]]), avg);

// MA-02: phân bố số sao của một khách sạn
const dist = target.reviews.aggregate([
  { $match: { seedTag: TAG, hotelId: "H01" } },
  { $group: { _id: "$stars", count: { $sum: 1 } } },
  { $sort: { _id: -1 } },
]).toArray();
check("MA-02", "Phân bố số sao của H01", dist.length === 3 && dist[0]._id === 5, dist);

// MA-03: số review theo tháng
const monthly = target.reviews.aggregate([
  { $match: { seedTag: TAG } },
  { $group: { _id: { $dateToString: { format: "%Y-%m", date: "$createdAt", timezone: "Asia/Ho_Chi_Minh" } }, n: { $sum: 1 } } },
  { $sort: { _id: 1 } },
]).toArray();
check("MA-03", "Số review theo tháng ($dateToString theo giờ Việt Nam)",
  JSON.stringify(monthly) === JSON.stringify([{ _id: "2026-10", n: 1 }, { _id: "2026-11", n: 2 }, { _id: "2026-12", n: 3 }]), monthly);

// MA-04: $lookup ghép review với góp ý cùng khách sạn
const joined = target.reviews.aggregate([
  { $match: { seedTag: TAG } },
  { $group: { _id: "$hotelId", reviews: { $sum: 1 } } },
  { $lookup: { from: "hotel_feedbacks", let: { h: "$_id" },
      pipeline: [{ $match: { $expr: { $eq: ["$hotelId", "$$h"] }, seedTag: TAG } }, { $count: "n" }], as: "fb" } },
  { $project: { _id: 0, hotelId: "$_id", reviews: 1, feedbacks: { $ifNull: [{ $first: "$fb.n" }, 0] } } },
  { $sort: { hotelId: 1 } },
]).toArray();
check("MA-04", "$lookup: số review và số góp ý của từng khách sạn",
  JSON.stringify(joined.map(j => [j.hotelId, j.reviews, j.feedbacks])) === JSON.stringify([["H01", 3, 1], ["H02", 2, 1], ["H03", 1, 0]]), joined);

// MA-05: $facet nhiều thống kê trong một lần đọc
const facet = target.hotel_feedbacks.aggregate([
  { $match: { seedTag: TAG } },
  { $facet: {
      byStatus: [{ $group: { _id: "$status", n: { $sum: 1 } } }, { $sort: { _id: 1 } }],
      newest: [{ $sort: { createdAt: -1 } }, { $limit: 1 }, { $project: { _id: 0, hotelId: 1, content: 1 } }] } },
]).toArray()[0];
check("MA-05", "$facet: góp ý theo trạng thái + góp ý mới nhất",
  JSON.stringify(facet.byStatus) === JSON.stringify([{ _id: "done", n: 1 }, { _id: "new", n: 1 }]) && facet.newest[0].hotelId === "H02", facet);

// MA-06: $bucket xếp hạng khách sạn theo điểm trung bình
const buckets = target.reviews.aggregate([
  { $match: { seedTag: TAG, status: "approved" } },
  { $group: { _id: "$hotelId", avg: { $avg: "$stars" } } },
  { $bucket: { groupBy: "$avg", boundaries: [1, 3, 4.5, 5.01], default: "khác", output: { hotels: { $push: "$_id" } } } },
]).toArray();
check("MA-06", "$bucket: nhóm khách sạn theo mức điểm [1,3) [3,4.5) [4.5,5]",
  buckets.length === 2 && buckets[1].hotels[0] === "H03", buckets);

print(`TỔNG: ${pass}/${pass + fail} PASS`);
if (fail) quit(1);
