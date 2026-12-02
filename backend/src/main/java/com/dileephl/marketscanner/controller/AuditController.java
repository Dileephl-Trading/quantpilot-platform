package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.dto.AuditEventView;
import com.dileephl.marketscanner.dto.PagedResponse;
import com.dileephl.marketscanner.service.audit.AuditTrailService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    private final AuditTrailService audit;

    public AuditController(AuditTrailService audit) {
        this.audit = audit;
    }

    @GetMapping("/events")
    public List<AuditEventView> events(@RequestParam(defaultValue = "100") int limit) {
        return audit.recent(limit);
    }

    @GetMapping("/events/page")
    public PagedResponse<AuditEventView> eventPage(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize) {
        return audit.recentPage(page, pageSize);
    }
}
