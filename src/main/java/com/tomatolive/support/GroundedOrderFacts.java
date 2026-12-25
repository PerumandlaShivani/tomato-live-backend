package com.tomatolive.support;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.dispatch.OfferStatus;
import com.tomatolive.order.OrderStatus;

public record GroundedOrderFacts(
        OrderDetails order,
        DispatchOffersSummary offers,
        RiderDetailsAndLocation rider,
        LiveEta eta
) {
    public record OrderDetails(
            @JsonProperty("order_id")
            String orderId,
            OrderStatus status,
            BigDecimal total,
            @JsonProperty("payment_succeeded")
            boolean paymentSucceeded,
            @JsonProperty("payment_event_id")
            String paymentEventId,
            @JsonProperty("customer_id")
            String customerId,
            @JsonProperty("restaurant_id")
            String restaurantId,
            @JsonProperty("rider_id")
            String riderId,
            @JsonProperty("item_count")
            int itemCount,
            @JsonProperty("items_summary")
            String itemsSummary,
            @JsonProperty("delivery_address")
            String deliveryAddress,
            @JsonProperty("dropoff_lat")
            Double dropoffLat,
            @JsonProperty("dropoff_lng")
            Double dropoffLng,
            @JsonProperty("created_at")
            Instant createdAt,
            @JsonProperty("paid_at")
            Instant paidAt,
            @JsonProperty("updated_at")
            Instant updatedAt
    ) {
    }

    public record OfferSnapshot(
            @JsonProperty("offer_id")
            String offerId,
            @JsonProperty("rider_id")
            String riderId,
            OfferStatus status,
            @JsonProperty("created_at")
            Instant createdAt,
            @JsonProperty("expires_at")
            Instant expiresAt
    ) {
    }

    public record DispatchOffersSummary(
            @JsonProperty("total_offers")
            int totalOffers,
            @JsonProperty("pending_offers")
            int pendingOffers,
            @JsonProperty("accepted_offers")
            int acceptedOffers,
            @JsonProperty("rejected_offers")
            int rejectedOffers,
            @JsonProperty("expired_offers")
            int expiredOffers,
            List<OfferSnapshot> offers
    ) {
    }

    public record RiderDetailsAndLocation(
            boolean assigned,
            @JsonProperty("rider_id")
            String riderId,
            @JsonProperty("display_name")
            String displayName,
            Integer capacity,
            Boolean online,
            @JsonProperty("rider_lat")
            Double riderLat,
            @JsonProperty("rider_lng")
            Double riderLng,
            @JsonProperty("location_available")
            boolean locationAvailable
    ) {
        public static RiderDetailsAndLocation unassigned() {
            return new RiderDetailsAndLocation(false, null, null, null, null, null, null, false);
        }
    }

    public record LiveEta(
            @JsonProperty("eta_seconds")
            Long etaSeconds,
            @JsonProperty("distance_km")
            Double distanceKm,
            boolean available,
            String note
    ) {
    }

    public record DelayClassification(
            DelayReason reason,
            String explanation
    ) {
    }
}
