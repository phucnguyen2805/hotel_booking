// Tạo chỉ mục giống ứng dụng (DatabaseInitializer) và minh họa ràng buộc $jsonSchema.
// Chạy: mongosh "mongodb://localhost:27018" --file 02_indexes_validation.js
// Biến môi trường MONGO_DB (mặc định hotel_booking). Chạy lặp an toàn: createIndex trùng tên/khóa không tạo thêm.
// Lưu ý: ứng dụng kiểm tra dữ liệu ở tầng Service; $jsonSchema ở đây là lớp bảo vệ thêm ở CSDL,
// chỉ áp dụng khi APPLY_VALIDATOR=1 (mặc định không áp dụng cho CSDL của ứng dụng).
const dbName = process.env.MONGO_DB || "hotel_booking";
const target = db.getSiblingDB(dbName);
let pass = 0, fail = 0;
function check(code, title, ok, actual) {
  print(`[${code}] ${title}\n  Thực tế: ${JSON.stringify(actual)}\n  Kết quả: ${ok ? "PASS" : "FAIL"}`);
  ok ? pass++ : fail++;
}
print(`Database: ${dbName}`);

for (const c of ["reviews", "hotel_feedbacks"]) {
  if (!target.getCollectionNames().includes(c)) target.createCollection(c);
}
target.reviews.createIndex({ hotelId: 1, createdAt: -1 }, { name: "idx_hotel_createdAt" });
target.hotel_feedbacks.createIndex({ status: 1, createdAt: -1 }, { name: "idx_status_createdAt" });
target.hotel_feedbacks.createIndex({ hotelId: 1 }, { name: "idx_hotelId" });

const ri = target.reviews.getIndexes().map(i => i.name);
const fi = target.hotel_feedbacks.getIndexes().map(i => i.name);
check("MI-01", "Chỉ mục reviews", ri.includes("idx_hotel_createdAt"), ri);
check("MI-02", "Chỉ mục hotel_feedbacks", fi.includes("idx_status_createdAt") && fi.includes("idx_hotelId"), fi);

if (process.env.APPLY_VALIDATOR === "1") {
  target.runCommand({
    collMod: "reviews", validationLevel: "moderate", validationAction: "error",
    validator: { $jsonSchema: {
      bsonType: "object", required: ["hotelId", "userId", "stars", "createdAt"],
      properties: {
        hotelId: { bsonType: "string", minLength: 1 },
        userId: { bsonType: "string", minLength: 1 },
        stars: { bsonType: ["int", "long"], minimum: 1, maximum: 5 },
        comment: { bsonType: "string", maxLength: 1000 },
        status: { enum: ["approved", "hidden"] },
        createdAt: { bsonType: "date" } } } }
  });
  target.runCommand({
    collMod: "hotel_feedbacks", validationLevel: "moderate", validationAction: "error",
    validator: { $jsonSchema: {
      bsonType: "object", required: ["hotelId", "content", "status", "createdAt"],
      properties: {
        hotelId: { bsonType: "string", minLength: 1 },
        content: { bsonType: "string", minLength: 5, maxLength: 1000 },
        status: { enum: ["new", "done"] },
        createdAt: { bsonType: "date" } } } }
  });
  let rejected = null;
  try {
    target.reviews.insertOne({ hotelId: "H01", userId: "U001", stars: NumberInt(9), createdAt: new Date() });
    rejected = "không bị từ chối";
  } catch (e) { rejected = e.code === 121 ? "DocumentValidationFailure (code 121)" : (e.codeName || e.message); }
  check("MI-03", "$jsonSchema từ chối review stars=9", rejected === "DocumentValidationFailure (code 121)", rejected);
  try {
    target.hotel_feedbacks.insertOne({ hotelId: "H01", content: "abc", status: "new", createdAt: new Date() });
    rejected = "không bị từ chối";
  } catch (e) { rejected = e.code === 121 ? "DocumentValidationFailure (code 121)" : (e.codeName || e.message); }
  check("MI-04", "$jsonSchema từ chối góp ý 3 ký tự", rejected === "DocumentValidationFailure (code 121)", rejected);
} else {
  print("Bỏ qua $jsonSchema (đặt APPLY_VALIDATOR=1 để áp dụng).");
}
print(`TỔNG: ${pass}/${pass + fail} PASS`);
if (fail) quit(1);
