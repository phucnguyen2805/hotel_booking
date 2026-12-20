package com.hotel.booking.controller;

import com.hotel.booking.service.AuditService;
import com.hotel.booking.service.DashboardService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin")
public class DashboardController {
    private final DashboardService dashboardService;
    private final AuditService auditService;

    public DashboardController(DashboardService dashboardService, AuditService auditService) {
        this.dashboardService = dashboardService;
        this.auditService = auditService;
    }

    @GetMapping("/dashboard")
    public Map<String, Object> overview() {
        return dashboardService.overview();
    }

    @GetMapping("/audit")
    public List<Map<String, String>> audit(@RequestParam(defaultValue = "30") int limit) {
        return auditService.listRecent(limit);
    }
}
