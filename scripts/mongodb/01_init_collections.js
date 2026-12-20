// Tạo 2 collection reviews, hotel_feedbacks nếu chưa có. Chạy lặp an toàn.
// Chạy: mongosh "mongodb://localhost:27018" --file 01_init_collections.js
// Dùng db.getSiblingDB() vì mongosh --file bỏ qua lệnh "use".
const dbName = process.env.MONGO_DB || "hotel_booking";
const target = db.getSiblingDB(dbName);
for (const c of ["reviews", "hotel_feedbacks"]) {
  if (!target.getCollectionNames().includes(c)) target.createCollection(c);
}
print(`MongoDB init OK: ${dbName}, collections=${target.getCollectionNames().sort().join(",")}`);
