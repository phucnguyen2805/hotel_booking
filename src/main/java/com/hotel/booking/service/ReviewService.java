package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.model.ReviewDocument;
import com.hotel.booking.repository.ReviewRepository;
import com.hotel.booking.security.AuthUser;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationResults;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.hotel.booking.common.DynamoUtils.s;

@Service
public class ReviewService {
    private final ReviewRepository reviewRepository;
    private final MongoTemplate mongoTemplate;
    private final DynamoDbClient dynamoDbClient;

    public ReviewService(ReviewRepository reviewRepository, MongoTemplate mongoTemplate, DynamoDbClient dynamoDbClient) {
        this.reviewRepository = reviewRepository;
        this.mongoTemplate = mongoTemplate;
        this.dynamoDbClient = dynamoDbClient;
    }

    /**
     * Ghi đánh giá vào MongoDB. Người gửi lấy từ token; chỉ khách đã có booking (không bị hủy)
     * tại khách sạn mới được đánh giá: kiểm tra bằng Query DynamoDB theo PK = GUEST#{userId}.
     */
    public Map<String, String> addReview(AuthUser auth, String hotelId, int stars, String comment) {
        if (hotelId == null || hotelId.isBlank()) throw ApiException.badRequest("Thiếu mã khách sạn");
        if (stars < 1 || stars > 5) throw ApiException.badRequest("Số sao phải từ 1 đến 5");
        String text = comment == null ? "" : comment.trim();
        if (text.length() > 1000) throw ApiException.badRequest("Nhận xét tối đa 1000 ký tự");
        if (!auth.isAdmin() && !hasStayedAt(auth.userId(), hotelId)) {
            throw ApiException.forbidden("Chỉ khách đã đặt phòng tại khách sạn này mới được đánh giá");
        }

        ReviewDocument doc = new ReviewDocument();
        doc.setHotelId(hotelId);
        doc.setUserId(auth.userId());
        doc.setUserName(auth.name() == null || auth.name().isBlank() ? auth.userId() : auth.name());
        doc.setStars(stars);
        doc.setComment(text);
        reviewRepository.save(doc);

        Map<String, String> res = new HashMap<>();
        res.put("reviewId", doc.getId());
        res.put("message", "Đánh giá thành công");
        return res;
    }

    private boolean hasStayedAt(String userId, String hotelId) {
        var items = DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk AND begins_with(SK, :b)")
                .filterExpression("hotelId = :h AND #st <> :c")
                .expressionAttributeNames(Map.of("#st", "status"))
                .expressionAttributeValues(Map.of(":pk", s(Tables.guestPk(userId)), ":b", s("BOOKING#"),
                        ":h", s(hotelId), ":c", s("cancelled")))
                .build());
        return !items.isEmpty();
    }

    /** find({hotelId}).sort({createdAt:-1}), dùng index idx_hotel_createdAt. */
    public List<Map<String, String>> listByHotel(String hotelId) {
        return reviewRepository.findByHotelIdOrderByCreatedAtDesc(hotelId)
                .stream()
                .map(r -> {
                    Map<String, String> row = new HashMap<>();
                    row.put("reviewId", r.getId() == null ? "" : r.getId());
                    row.put("userName", r.getUserName() == null ? "" : r.getUserName());
                    row.put("stars", String.valueOf(r.getStars()));
                    row.put("comment", r.getComment() == null ? "" : r.getComment());
                    row.put("createdAt", r.getCreatedAt() == null ? "" : r.getCreatedAt().toString());
                    return row;
                })
                .collect(Collectors.toList());
    }

    /**
     * Aggregation pipeline: $match hotelId, status=approved -> $group theo sao -> tổng hợp
     * số đánh giá, điểm trung bình và phân bố 1..5 sao.
     */
    public Map<String, Object> summary(String hotelId) {
        Aggregation agg = Aggregation.newAggregation(
                Aggregation.match(Criteria.where("hotelId").is(hotelId).and("status").is("approved")),
                Aggregation.group("stars").count().as("count"),
                Aggregation.sort(Sort.Direction.DESC, "_id"));
        AggregationResults<Document> res = mongoTemplate.aggregate(agg, "reviews", Document.class);

        Map<String, Integer> distribution = new LinkedHashMap<>();
        for (int i = 5; i >= 1; i--) distribution.put(String.valueOf(i), 0);
        long total = 0, sum = 0;
        for (Document d : res.getMappedResults()) {
            int star = ((Number) d.get("_id")).intValue();
            int count = ((Number) d.get("count")).intValue();
            distribution.put(String.valueOf(star), count);
            total += count;
            sum += (long) star * count;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hotelId", hotelId);
        out.put("totalReviews", total);
        out.put("averageStars", total == 0 ? 0.0 : Math.round(sum * 10.0 / total) / 10.0);
        out.put("distribution", distribution);
        return out;
    }
}
