package com.tomatolive.payment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record PaymentWebhookRequest(
        @NotBlank(message = "id is required")
        String id,

        @NotBlank(message = "type is required")
        String type,

        @NotNull(message = "data is required")
        @Valid
        PaymentWebhookData data
) {
}
