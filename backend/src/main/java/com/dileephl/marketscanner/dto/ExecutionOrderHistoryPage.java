package com.dileephl.marketscanner.dto;

import java.math.BigDecimal;
import java.util.List;

public record ExecutionOrderHistoryPage(
        List<ExecutionOrderHistoryView> items,
        int page,
        int pageSize,
        long totalElements,
        int totalPages,
        BigDecimal totalRealisedPnl) {
    public ExecutionOrderHistoryPage(
            PagedResponse<ExecutionOrderHistoryView> page, BigDecimal totalRealisedPnl) {
        this(
                page.items(),
                page.page(),
                page.pageSize(),
                page.totalElements(),
                page.totalPages(),
                totalRealisedPnl);
    }
}
