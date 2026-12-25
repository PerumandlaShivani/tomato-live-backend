package com.tomatolive.tracking;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.OrderStatus;

public record OrderTrackingEvent(
        @JsonProperty("event_type")
        String eventType,

        @JsonProperty("order_id")
        String orderId,

        OrderStatus status,

        @JsonProperty("rider_id")
        String riderId,

        @JsonProperty("rider_lat")
        Double riderLat,

        @JsonProperty("rider_lng")
        Double riderLng,

        @JsonProperty("eta_seconds")
        Long etaSeconds,

        @JsonProperty("distance_km")
        Double distanceKm,

        @JsonProperty("updated_at")
        Instant updatedAt
) {
}
