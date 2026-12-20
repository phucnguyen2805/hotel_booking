package com.hotel.booking.controller;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.AuditService;
import com.hotel.booking.service.BackupService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin")
public class BackupController {
    private final BackupService backupService;
    private final AuditService auditService;

    public BackupController(BackupService backupService, AuditService auditService) {
        this.backupService = backupService;
        this.auditService = auditService;
    }

    /** Sao lưu: tạo file JSON mới trong thư mục backups/. */
    @GetMapping("/backup")
    public Map<String, Object> backup(@RequestAttribute(AuthUser.ATTR) AuthUser auth) {
        Map<String, Object> r = backupService.backup();
        auditService.log(auth.userId(), "BACKUP", r.get("file") + " (" + r.get("totalItems") + " item DynamoDB)");
        return r;
    }

    @GetMapping("/backups")
    public List<Map<String, Object>> list() {
        return backupService.listBackups();
    }

    /** Export: tải file sao lưu về máy. */
    @GetMapping("/backup/download")
    public ResponseEntity<Resource> download(@RequestParam(required = false) String file) {
        Path p = backupService.resolveBackup(file);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + p.getFileName() + "\"")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new FileSystemResource(p));
    }

    /** Khôi phục từ file trên server (mặc định file mới nhất). */
    @PostMapping("/restore")
    public Map<String, Object> restore(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                       @RequestParam(required = false) String file) {
        Map<String, Object> r = backupService.restoreFromFile(file);
        auditService.log(auth.userId(), "RESTORE", r.get("file") + " (" + r.get("restoredItems") + " item)");
        return r;
    }

    /** Import: khôi phục từ file JSON tải lên. */
    @PostMapping("/restore/upload")
    public Map<String, Object> restoreUpload(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                             @RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) throw ApiException.badRequest("Chưa chọn file sao lưu");
        Map<String, Object> r = backupService.restore(file.getBytes());
        r.put("file", file.getOriginalFilename());
        auditService.log(auth.userId(), "RESTORE_UPLOAD", file.getOriginalFilename() + " (" + r.get("restoredItems") + " item)");
        return r;
    }
}
