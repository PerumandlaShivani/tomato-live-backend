package com.tomatolive.order;

import java.math.BigDecimal;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

public record CreateOrderRequest(
        @JsonProperty("restaurant_id")
        @NotBlank(message = "restaurant_id is required")
        String restaurantId,

        @JsonProperty("customer_id")
        String customerId,

        @NotEmpty(message = "items must not be empty")
        @Valid
        List<OrderItemRequest> items,

        @DecimalMin(value = "0.01", message = "total must be greater than 0")
        BigDecimal total,

        @JsonProperty("delivery_address")
        String deliveryAddress,

        @JsonProperty("dropoff_lat")
        Double dropoffLat,

        @JsonProperty("dropoff_lng")
        Double dropoffLng
) {
}
