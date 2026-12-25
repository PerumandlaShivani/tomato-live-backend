package com.tomatolive.tracking;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RiderLocationResponse(
        @JsonProperty("rider_id")
        String riderId,
        double lat,
        double lng,
        @JsonProperty("online_ttl_seconds")
        long onlineTtlSeconds,
        @JsonProperty("updated_at")
        Instant updatedAt
) {
}
