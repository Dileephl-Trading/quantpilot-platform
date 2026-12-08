package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.ExecutionOrderEventView;
import com.dileephl.marketscanner.dto.ExecutionOrderHistoryView;
import com.dileephl.marketscanner.dto.ExecutionOrderView;
import com.dileephl.marketscanner.dto.OrderPreview;
import com.dileephl.marketscanner.dto.PagedResponse;
import com.dileephl.marketscanner.service.execution.BrokerOrderExecutionService;
import com.dileephl.marketscanner.service.execution.ExecutionPreviewService;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/execution")
public class ExecutionController {

    private final ExecutionPreviewService previews;
    private final BrokerOrderExecutionService orders;

    public ExecutionController(
            ExecutionPreviewService previews, BrokerOrderExecutionService orders) {
        this.previews = previews;
        this.orders = orders;
    }

    @PostMapping("/preview")
    public OrderPreview preview(@RequestBody ExecutionPreviewService.OrderRequest request) {
        return previews.preview(request);
    }

    @PostMapping("/orders")
    public BrokerOrderResponse place(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody BrokerOrderRequest request) {
        return orders.place(idempotencyKey, request);
    }

    @GetMapping("/orders/{orderId}")
    public BrokerOrderResponse status(@PathVariable String orderId) {
        return orders.status(orderId);
    }

    @GetMapping("/orders")
    public List<BrokerOrderResponse> trackedOrders() {
        return orders.trackedOrders();
    }

    @GetMapping("/orders/page")
    public PagedResponse<ExecutionOrderView> orderPage(
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize) {
        return orders.trackedOrdersPage(days, page, pageSize);
    }

    @GetMapping("/orders/history/page")
    public PagedResponse<ExecutionOrderHistoryView> orderHistoryPage(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate date,
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize) {
        return orders.trackedOrderHistoryPage(days, page, pageSize, date);
    }

    @GetMapping("/orders/{orderId}/events")
    public List<ExecutionOrderEventView> events(@PathVariable String orderId) {
        return orders.events(orderId);
    }

    @DeleteMapping("/orders/{orderId}")
    public BrokerOrderResponse cancel(@PathVariable String orderId) {
        return orders.cancel(orderId);
    }

    @PutMapping("/orders/{orderId}")
    public BrokerOrderResponse modify(
            @PathVariable String orderId, @RequestBody BrokerOrderRequest request) {
        return orders.modify(orderId, request);
    }

    @PostMapping("/orders/reconcile")
    public List<BrokerOrderResponse> reconcile() {
        return orders.reconcileTrackedOrders();
    }

    @PostMapping("/orders/cancel-open")
    public List<BrokerOrderResponse> cancelOpen() {
        return orders.cancelTrackedOpenOrders();
    }
}
