package com.tomatolive.dispatch;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.OrderStatus;

public record OfferAcceptResponse(
        @JsonProperty("offer_id")
        String offerId,

        @JsonProperty("order_id")
        String orderId,

        @JsonProperty("rider_id")
        String riderId,

        OfferStatus status,

        @JsonProperty("order_status")
        OrderStatus orderStatus,

        @JsonProperty("accepted_at")
        Instant acceptedAt
) {
}
