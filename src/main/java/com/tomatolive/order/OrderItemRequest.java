package com.tomatolive.order;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record OrderItemRequest(
        @NotBlank(message = "item name is required")
        String name,

        @Min(value = 1, message = "quantity must be at least 1")
        int quantity,

        @JsonProperty("unit_price")
        @NotNull(message = "unit_price is required")
        @DecimalMin(value = "0.00", message = "unit_price must be non-negative")
        BigDecimal unitPrice
) {
}
