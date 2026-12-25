package com.tomatolive.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;

public record SeedActorsRequest(
        @Min(value = 0, message = "riders must be >= 0")
        int riders,

        @Min(value = 0, message = "restaurants must be >= 0")
        int restaurants,

        @Min(value = 0, message = "customers must be >= 0")
        int customers,

        @Valid
        NearLocation near,

        @JsonProperty("rider_capacity")
        @Min(value = 1, message = "rider_capacity must be >= 1")
        Integer riderCapacity
) {
    public int resolvedRiderCapacity() {
        return riderCapacity != null ? riderCapacity : 2;
    }
}
