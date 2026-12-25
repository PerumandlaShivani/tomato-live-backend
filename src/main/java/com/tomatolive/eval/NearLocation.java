package com.tomatolive.eval;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

public record NearLocation(
        @NotNull(message = "near.lat is required")
        @DecimalMin(value = "-90.0", message = "near.lat must be >= -90.0")
        @DecimalMax(value = "90.0", message = "near.lat must be <= 90.0")
        Double lat,

        @NotNull(message = "near.lng is required")
        @DecimalMin(value = "-180.0", message = "near.lng must be >= -180.0")
        @DecimalMax(value = "180.0", message = "near.lng must be <= 180.0")
        Double lng
) {
}
