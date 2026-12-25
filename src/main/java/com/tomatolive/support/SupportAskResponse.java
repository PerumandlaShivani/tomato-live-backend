package com.tomatolive.support;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.OrderStatus;

public record SupportAskResponse(
        @JsonProperty("order_id")
        String orderId,

        OrderStatus status,

        String answer,

        @JsonProperty("delay_reason")
        DelayReason delayReason,

        @JsonProperty("delay_explanation")
        String delayExplanation,

        String mode,

        @JsonProperty("tools_used")
        List<String> toolsUsed,

        GroundedOrderFacts facts,

        @JsonProperty("generated_at")
        Instant generatedAt
) {
}
