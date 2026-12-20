package com.hotel.booking.controller;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.service.CloudinaryService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/** Chỉ ADMIN (AuthInterceptor, /admin/**). Chỉ nhận ảnh JPEG/PNG/WebP/GIF tối đa 5MB. */
@RestController
@RequestMapping("/admin")
public class UploadController {
    private final CloudinaryService cloudinaryService;

    public UploadController(CloudinaryService cloudinaryService) {
        this.cloudinaryService = cloudinaryService;
    }

    @PostMapping("/upload-image")
    public Map<String, String> upload(@RequestParam("file") MultipartFile file,
                                      @RequestParam(value = "type", defaultValue = "hotel") String type) throws Exception {
        if (file == null || file.isEmpty()) throw ApiException.badRequest("Chưa chọn ảnh");
        String ct = file.getContentType() == null ? "" : file.getContentType();
        if (!ct.equals("image/jpeg") && !ct.equals("image/png") && !ct.equals("image/webp") && !ct.equals("image/gif")) {
            throw ApiException.badRequest("Chỉ chấp nhận ảnh JPEG, PNG, WebP hoặc GIF");
        }
        if (!cloudinaryService.isConfigured()) {
            throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "Chưa cấu hình Cloudinary (CLOUDINARY_CLOUD_NAME, CLOUDINARY_API_KEY, CLOUDINARY_API_SECRET)");
        }
        String url = cloudinaryService.uploadImage(file, type);
        return Map.of("imageUrl", url, "type", type, "message", "Upload ảnh thành công");
    }
}
