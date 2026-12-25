package com.tomatolive.payment;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record PaymentWebhookData(
        @JsonProperty("order_id")
        @NotBlank(message = "data.order_id is required")
        String orderId,

        @NotNull(message = "data.amount is required")
        @DecimalMin(value = "0.00", message = "data.amount must be non-negative")
        BigDecimal amount
) {
}
