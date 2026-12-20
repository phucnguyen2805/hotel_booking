package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BackupServiceTest {
    @TempDir
    Path tmp;

    private BackupService service(String dir) {
        return new BackupService(null, null, null, dir);
    }

    @Test
    void resolvesFileWhenBackupDirContainsDotDot() throws Exception {
        // Hồi quy: APP_BACKUP_DIR=../evidence/backups làm tải về/khôi phục theo tên luôn trả 404
        Path real = Files.createDirectories(tmp.resolve("backups"));
        Files.createDirectories(tmp.resolve("app"));
        Path file = Files.writeString(real.resolve("hotel-booking-backup-20261218-130016.json"), "{}");
        BackupService s = service(tmp.resolve("app").resolve("..").resolve("backups").toString());

        assertEquals(file.toAbsolutePath().normalize(), s.resolveBackup("hotel-booking-backup-20261218-130016.json"));
        assertEquals(file.toAbsolutePath().normalize(), s.resolveBackup(null), "mặc định lấy file mới nhất");
        assertEquals(1, s.listBackups().size());
    }

    @Test
    void rejectsInvalidOrMissingNames() {
        BackupService s = service(tmp.toString());
        assertThrows(ApiException.class, () -> s.resolveBackup("../pom.xml"));
        assertThrows(ApiException.class, () -> s.resolveBackup("hotel-booking-backup-20990101-000000.json"));
        assertThrows(ApiException.class, () -> s.resolveBackup(null), "chưa có file nào");
    }
}
