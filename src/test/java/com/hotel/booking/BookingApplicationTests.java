package com.hotel.booking;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** Kiểm tra cấu hình Spring nạp được đủ bean (không chạy bước khởi tạo CSDL). */
@SpringBootTest(properties = {"app.init.enabled=false"})
class BookingApplicationTests {
	@Test
	void contextLoads() {
	}
}
