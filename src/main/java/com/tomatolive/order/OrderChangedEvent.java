package com.tomatolive.order;

import java.time.Instant;

public record OrderChangedEvent(
        String eventType,
        String orderId,
        String restaurantId,
        String riderId,
        OrderStatus status,
        Double dropoffLat,
        Double dropoffLng,
        Instant updatedAt
) {
    public static final String TYPE_STATUS_UPDATED = "STATUS_UPDATED";
    public static final String TYPE_RIDER_ASSIGNED = "RIDER_ASSIGNED";

    public static OrderChangedEvent from(Order order, String eventType) {
        return new OrderChangedEvent(
                eventType,
                order.getId(),
                order.getRestaurantId(),
                order.getRiderId(),
                order.getStatus(),
                order.getDropoffLat(),
                order.getDropoffLng(),
                order.getUpdatedAt()
        );
    }
}
