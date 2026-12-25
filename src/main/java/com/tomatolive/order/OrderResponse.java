package com.tomatolive.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

public record OrderResponse(
        String id,
        OrderStatus status,
        BigDecimal total,
        @JsonProperty("customer_id")
        String customerId,
        @JsonProperty("restaurant_id")
        String restaurantId,
        @JsonProperty("rider_id")
        String riderId,
        @JsonProperty("payment_succeeded")
        boolean paymentSucceeded,
        List<OrderItemResponse> items,
        @JsonProperty("delivery_address")
        String deliveryAddress,
        @JsonProperty("dropoff_lat")
        Double dropoffLat,
        @JsonProperty("dropoff_lng")
        Double dropoffLng,
        @JsonProperty("created_at")
        Instant createdAt,
        @JsonProperty("updated_at")
        Instant updatedAt
) {
    public static OrderResponse from(Order order) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
                .map(OrderItemResponse::from)
                .toList();
        return new OrderResponse(
                order.getId(),
                order.getStatus(),
                order.getTotal(),
                order.getCustomerId(),
                order.getRestaurantId(),
                order.getRiderId(),
                order.isPaymentSucceeded(),
                itemResponses,
                order.getDeliveryAddress(),
                order.getDropoffLat(),
                order.getDropoffLng(),
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}
