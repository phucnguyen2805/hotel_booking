package com.hotel.booking.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.net.URI;

@Configuration
public class DynamoDbConfig {
    /**
     * DynamoDB Local không kiểm tra credential; khóa "local" chỉ để SDK ký request.
     * Endpoint đặt qua app.dynamodb.endpoint (mặc định http://localhost:8000).
     */
    @Bean
    public DynamoDbClient dynamoDbClient(@Value("${app.dynamodb.endpoint:http://localhost:8000}") String endpoint) {
        AwsBasicCredentials credentials = AwsBasicCredentials.create("local", "local");
        return DynamoDbClient.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(credentials))
                .build();
    }
}
