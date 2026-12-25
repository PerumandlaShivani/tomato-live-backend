package com.tomatolive.payment;

import com.fasterxml.jackson.annotation.JsonProperty;

public record PaymentWebhookResponse(
        String status,
        @JsonProperty("event_id")
        String eventId,
        @JsonProperty("order_id")
        String orderId,
        @JsonProperty("order_status")
        String orderStatus
) {
}
