// Truy vấn tổng hợp trên toàn bộ dữ liệu đánh giá và góp ý (chỉ đọc), chạy sau 05_seed_reviews_feedbacks.py.
// Chạy: mongosh "mongodb://localhost:27018" --file 07_aggregation_full_dataset.js
// Mỗi pipeline có một kiểm tra chéo: kết quả tổng hợp phải khớp với số đếm tính bằng cách khác (countDocuments, distinct).
const dbName = process.env.MONGO_DB || "hotel_booking";
const target = db.getSiblingDB(dbName);
let pass = 0, fail = 0;
function check(code, title, ok, actual) {
  print(`[${code}] ${title}\n  Thực tế: ${JSON.stringify(actual)}\n  Kết quả: ${ok ? "PASS" : "FAIL"}`);
  ok ? pass++ : fail++;
}
const approved = target.reviews.countDocuments({ status: "approved" });
print(`Database: ${dbName}; review: ${target.reviews.countDocuments()} (approved ${approved}); góp ý: ${target.hotel_feedbacks.countDocuments()}`);

// 1. Điểm trung bình và số review theo thành phố (city phi chuẩn hóa từ DynamoDB, không cần tra lại khách sạn)
const byCity = target.reviews.aggregate([
  { $match: { status: "approved", city: { $exists: true } } },
  { $group: { _id: "$city", reviews: { $sum: 1 }, avgStars: { $avg: "$stars" }, hotels: { $addToSet: "$hotelId" } } },
  { $project: { _id: 0, city: "$_id", reviews: 1, avgStars: { $round: ["$avgStars", 2] }, hotels: { $size: "$hotels" } } },
  { $sort: { avgStars: -1, city: 1 } },
]).toArray();
check("MF-01", "$group theo city: số review, điểm trung bình, số khách sạn ($addToSet, $size)",
  byCity.reduce((s, c) => s + c.reviews, 0) === target.reviews.countDocuments({ status: "approved", city: { $exists: true } })
    && byCity.length === target.reviews.distinct("city", { status: "approved" }).length, byCity);

// 2. Top 5 khách sạn theo điểm, chỉ tính khách sạn có ít nhất 5 review ($match sau $group)
const top = target.reviews.aggregate([
  { $match: { status: "approved" } },
  { $group: { _id: "$hotelId", n: { $sum: 1 }, avg: { $avg: "$stars" } } },
  { $match: { n: { $gte: 5 } } },
  { $sort: { avg: -1, n: -1, _id: 1 } }, { $limit: 5 },
  { $project: { _id: 0, hotelId: "$_id", n: 1, avg: { $round: ["$avg", 2] } } },
]).toArray();
check("MF-02", "Top 5 khách sạn có từ 5 review trở lên, sắp theo điểm trung bình",
  top.length === 5 && top.every((t, i) => i === 0 || top[i - 1].avg >= t.avg) && top.every(t => t.n >= 5), top);

// 3. Từ khóa được nhắc nhiều nhất ($unwind mảng tags)
const tags = target.reviews.aggregate([
  { $match: { status: "approved" } }, { $unwind: "$tags" },
  { $group: { _id: "$tags", n: { $sum: 1 } } }, { $sort: { n: -1, _id: 1 } }, { $limit: 5 },
]).toArray();
const firstTag = tags.length ? target.reviews.countDocuments({ status: "approved", tags: tags[0]._id }) : -1;
check("MF-03", "$unwind tags: 5 từ khóa nhiều nhất (khớp countDocuments({tags: ...}))",
  tags.length === 5 && firstTag === tags[0].n, tags);

// 4. Số review và điểm trung bình theo tháng (giờ Việt Nam)
const monthly = target.reviews.aggregate([
  { $match: { status: "approved" } },
  { $group: { _id: { $dateToString: { format: "%Y-%m", date: "$createdAt", timezone: "Asia/Ho_Chi_Minh" } },
              n: { $sum: 1 }, avg: { $avg: "$stars" } } },
  { $sort: { _id: 1 } }, { $project: { _id: 0, month: "$_id", n: 1, avg: { $round: ["$avg", 2] } } },
]).toArray();
check("MF-04", "Review theo tháng ($dateToString, múi giờ Asia/Ho_Chi_Minh); tổng khớp số review approved",
  monthly.reduce((s, m) => s + m.n, 0) === approved && monthly.length >= 6, monthly);

// 5. Góp ý: theo loại và trạng thái ($group 2 khóa) + thời gian xử lý trung bình
const fb = target.hotel_feedbacks.aggregate([
  { $match: { category: { $exists: true } } },
  { $group: { _id: { category: "$category", status: "$status" }, n: { $sum: 1 },
              avgHandleDays: { $avg: { $cond: [{ $ifNull: ["$handledAt", false] },
                { $dateDiff: { startDate: "$createdAt", endDate: "$handledAt", unit: "day" } }, null] } } } },
  { $sort: { "_id.category": 1, "_id.status": 1 } },
]).toArray();
check("MF-05", "Góp ý theo loại x trạng thái, số ngày xử lý trung bình ($dateDiff, $cond)",
  fb.reduce((s, f) => s + f.n, 0) === target.hotel_feedbacks.countDocuments({ category: { $exists: true } }), fb);

print(`TỔNG: ${pass}/${pass + fail} PASS`);
if (fail) quit(1);
