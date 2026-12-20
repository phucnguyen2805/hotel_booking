package com.hotel.booking.config;

import com.hotel.booking.model.HotelFeedback;
import com.hotel.booking.model.ReviewDocument;
import com.hotel.booking.service.AuthService;
import com.hotel.booking.service.MaintenanceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

/**
 * Khởi tạo khi ứng dụng chạy:
 * 1) Tạo bảng HotelBooking (PK/SK + GSI1) nếu chưa có.
 * 2) Tạo index MongoDB phục vụ truy vấn reviews và hotel_feedbacks.
 * 3) Tạo tài khoản ADMIN ban đầu nếu được cấu hình qua biến môi trường.
 * Mỗi bước lỗi chỉ ghi cảnh báo, không làm dừng ứng dụng.
 */
@Component
public class DatabaseInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DatabaseInitializer.class);

    private final DynamoDbClient dynamo;
    private final MongoTemplate mongo;
    private final AuthService authService;
    private final MaintenanceService maintenanceService;

    @Value("${app.init.enabled:true}")
    private boolean initEnabled;
    @Value("${app.dynamodb.auto-create-table:true}")
    private boolean autoCreateTable;
    @Value("${app.migration.auto:true}")
    private boolean autoMigrate;
    @Value("${app.bootstrap.admin.email:}")
    private String adminEmail;
    @Value("${app.bootstrap.admin.password:}")
    private String adminPassword;
    @Value("${app.bootstrap.admin.name:Quản trị viên}")
    private String adminName;

    public DatabaseInitializer(DynamoDbClient dynamo, MongoTemplate mongo, AuthService authService,
                               MaintenanceService maintenanceService) {
        this.dynamo = dynamo;
        this.mongo = mongo;
        this.authService = authService;
        this.maintenanceService = maintenanceService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!initEnabled) return;
        if (autoCreateTable) {
            try {
                ensureTable(dynamo);
            } catch (Exception e) {
                log.warn("Không tạo/kiểm tra được bảng DynamoDB: {}", e.getMessage());
            }
        }
        if (autoMigrate) {
            try {
                log.info("Chuyển đổi dữ liệu cũ: {}", maintenanceService.migrateLegacyData());
            } catch (Exception e) {
                log.warn("Không chuyển đổi được dữ liệu cũ: {}", e.getMessage());
            }
        }
        try {
            ensureMongoIndexes();
        } catch (Exception e) {
            log.warn("Không tạo được index MongoDB: {}", e.getMessage());
        }
        if (!adminEmail.isBlank() && !adminPassword.isBlank()) {
            try {
                boolean created = authService.bootstrapAdmin(adminName, adminEmail, adminPassword);
                log.info(created ? "Đã tạo tài khoản ADMIN ban đầu cho {}" : "Tài khoản ADMIN {} đã tồn tại", adminEmail);
            } catch (Exception e) {
                log.warn("Không tạo được ADMIN ban đầu: {}", e.getMessage());
            }
        }
    }

    public static void ensureTable(DynamoDbClient dynamo) {
        if (dynamo.listTables().tableNames().contains(Tables.TABLE)) {
            return;
        }
        dynamo.createTable(CreateTableRequest.builder()
                .tableName(Tables.TABLE)
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .attributeDefinitions(
                        attr("PK"), attr("SK"), attr("GSI1PK"), attr("GSI1SK"))
                .keySchema(
                        KeySchemaElement.builder().attributeName("PK").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("SK").keyType(KeyType.RANGE).build())
                .globalSecondaryIndexes(GlobalSecondaryIndex.builder()
                        .indexName(Tables.GSI1)
                        .keySchema(
                                KeySchemaElement.builder().attributeName("GSI1PK").keyType(KeyType.HASH).build(),
                                KeySchemaElement.builder().attributeName("GSI1SK").keyType(KeyType.RANGE).build())
                        .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                        .build())
                .build());
        dynamo.waiter().waitUntilTableExists(b -> b.tableName(Tables.TABLE));
        LoggerFactory.getLogger(DatabaseInitializer.class).info("Đã tạo bảng {} với GSI1", Tables.TABLE);
    }

    private static AttributeDefinition attr(String name) {
        return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
    }

    private void ensureMongoIndexes() {
        // Trang chi tiết khách sạn: lọc theo hotelId, sắp xếp mới nhất trước
        mongo.indexOps(ReviewDocument.class).createIndex(
                new Index().on("hotelId", Sort.Direction.ASC).on("createdAt", Sort.Direction.DESC).named("idx_hotel_createdAt"));
        // Trang quản trị góp ý: lọc theo trạng thái, sắp xếp mới nhất trước
        mongo.indexOps(HotelFeedback.class).createIndex(
                new Index().on("status", Sort.Direction.ASC).on("createdAt", Sort.Direction.DESC).named("idx_status_createdAt"));
        mongo.indexOps(HotelFeedback.class).createIndex(
                new Index().on("hotelId", Sort.Direction.ASC).named("idx_hotelId"));
        log.info("Đã kiểm tra index MongoDB cho reviews và hotel_feedbacks");
    }
}
