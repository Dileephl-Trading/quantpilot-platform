package com.dileephl.marketscanner.dto;

import com.dileephl.marketscanner.model.OrderSide;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record CreatePaperTradeRequest(
        @NotBlank @Size(max = 32) String symbol,
        @NotNull OrderSide side,
        @NotNull @DecimalMin(value = "0.0001") BigDecimal intendedEntryPrice,
        @NotNull @DecimalMin(value = "0.0001") BigDecimal stopPrice,
        @Min(1) long intendedQuantity,
        @Size(max = 80) String strategy,
        @Size(max = 500) String notes) {}
