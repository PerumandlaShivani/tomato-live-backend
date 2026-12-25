package com.tomatolive.support;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import com.tomatolive.actor.Actor;
import com.tomatolive.actor.ActorRepository;
import com.tomatolive.common.NotFoundException;
import com.tomatolive.dispatch.DeliveryOffer;
import com.tomatolive.dispatch.DeliveryOfferRepository;
import com.tomatolive.dispatch.OfferStatus;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.support.GroundedOrderFacts.DelayClassification;
import com.tomatolive.support.GroundedOrderFacts.DispatchOffersSummary;
import com.tomatolive.support.GroundedOrderFacts.LiveEta;
import com.tomatolive.support.GroundedOrderFacts.OfferSnapshot;
import com.tomatolive.support.GroundedOrderFacts.OrderDetails;
import com.tomatolive.support.GroundedOrderFacts.RiderDetailsAndLocation;
import com.tomatolive.tracking.EtaCalculator;
import com.tomatolive.tracking.GeoPoint;
import com.tomatolive.tracking.RiderLocationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SupportToolService {

    private static final Logger log = LoggerFactory.getLogger(SupportToolService.class);

    public static final String TOOL_ORDER_DETAILS = "get_order_details";
    public static final String TOOL_DISPATCH_OFFERS = "get_dispatch_offers";
    public static final String TOOL_RIDER_DETAILS = "get_rider_details_and_location";
    public static final String TOOL_LIVE_ETA = "get_live_eta";

    public static final List<String> ALL_TOOL_NAMES = List.of(
            TOOL_ORDER_DETAILS,
            TOOL_DISPATCH_OFFERS,
            TOOL_RIDER_DETAILS,
            TOOL_LIVE_ETA
    );

    private static final long PREP_DELAY_THRESHOLD_SECONDS = 900L;      // 15 minutes
    private static final long DISPATCH_WAIT_THRESHOLD_SECONDS = 120L;   // 2 minutes
    private static final long TRANSIT_DELAY_THRESHOLD_SECONDS = 1200L;  // 20 minutes
    private static final long TRANSIT_ETA_DELAY_THRESHOLD_SECONDS = 1800L; // 30 minutes

    private final OrderRepository orderRepository;
    private final DeliveryOfferRepository offerRepository;
    private final ActorRepository actorRepository;
    private final RiderLocationService riderLocationService;
    private final EtaCalculator etaCalculator;

    public SupportToolService(
            OrderRepository orderRepository,
            DeliveryOfferRepository offerRepository,
            ActorRepository actorRepository,
            RiderLocationService riderLocationService,
            EtaCalculator etaCalculator
    ) {
        this.orderRepository = orderRepository;
        this.offerRepository = offerRepository;
        this.actorRepository = actorRepository;
        this.riderLocationService = riderLocationService;
        this.etaCalculator = etaCalculator;
    }

    @Transactional(readOnly = true)
    public OrderDetails getOrderDetails(String orderId) {
        Order order = requireOrder(orderId);
        return toOrderDetails(order);
    }

    @Transactional(readOnly = true)
    public DispatchOffersSummary getDispatchOffers(String orderId) {
        requireOrder(orderId);
        List<DeliveryOffer> offers = offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId);
        return toOffersSummary(offers);
    }

    @Transactional(readOnly = true)
    public RiderDetailsAndLocation getRiderDetailsAndLocation(String orderId) {
        Order order = requireOrder(orderId);
        return toRiderDetails(order.getRiderId());
    }

    @Transactional(readOnly = true)
    public LiveEta getLiveEta(String orderId) {
        Order order = requireOrder(orderId);
        RiderDetailsAndLocation rider = toRiderDetails(order.getRiderId());
        return toLiveEta(order, rider);
    }

    @Transactional(readOnly = true)
    public GroundedOrderFacts collectAllFacts(String orderId) {
        Order order = requireOrder(orderId);
        List<DeliveryOffer> offers = offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId);
        OrderDetails orderDetails = toOrderDetails(order);
        DispatchOffersSummary offersSummary = toOffersSummary(offers);
        RiderDetailsAndLocation riderDetails = toRiderDetails(order.getRiderId());
        LiveEta eta = toLiveEta(order, riderDetails);
        return new GroundedOrderFacts(orderDetails, offersSummary, riderDetails, eta);
    }

    @Transactional(readOnly = true)
    public Object invokeTool(String toolName, String orderId) {
        return switch (toolName) {
            case TOOL_ORDER_DETAILS -> getOrderDetails(orderId);
            case TOOL_DISPATCH_OFFERS -> getDispatchOffers(orderId);
            case TOOL_RIDER_DETAILS -> getRiderDetailsAndLocation(orderId);
            case TOOL_LIVE_ETA -> getLiveEta(orderId);
            default -> throw new IllegalArgumentException("Unknown support tool: " + toolName);
        };
    }

    public DelayClassification classifyDelay(GroundedOrderFacts facts, Instant now) {
        OrderDetails order = facts.order();
        DispatchOffersSummary offers = facts.offers();
        RiderDetailsAndLocation rider = facts.rider();
        LiveEta eta = facts.eta();

        OrderStatus status = order.status();
        if (status == OrderStatus.DELIVERED) {
            return new DelayClassification(DelayReason.ON_TRACK, "Order has already been delivered.");
        }
        if (status == OrderStatus.CANCELLED) {
            return new DelayClassification(DelayReason.ON_TRACK, "Order is cancelled; no active delivery delay.");
        }

        if (status == OrderStatus.PLACED || status == OrderStatus.ACCEPTED) {
            Instant reference = order.paidAt() != null ? order.paidAt() : order.createdAt();
            long elapsedSeconds = safeElapsedSeconds(reference, now);
            if (elapsedSeconds > PREP_DELAY_THRESHOLD_SECONDS) {
                return new DelayClassification(
                        DelayReason.PREP_DELAY,
                        "Order has been in " + status + " for " + formatDuration(elapsedSeconds)
                                + " (threshold: " + formatDuration(PREP_DELAY_THRESHOLD_SECONDS) + ")."
                );
            }
            if (!order.paymentSucceeded()) {
                return new DelayClassification(
                        DelayReason.ON_TRACK,
                        "Order is " + status + " and awaiting payment confirmation ("
                                + formatDuration(elapsedSeconds) + " elapsed)."
                );
            }
            return new DelayClassification(
                    DelayReason.ON_TRACK,
                    "Order is being prepared by the restaurant (" + formatDuration(elapsedSeconds) + " elapsed)."
            );
        }

        if (status == OrderStatus.READY && !rider.assigned()) {
            long effectiveExpired = offers.expiredOffers() + offers.offers().stream()
                    .filter(o -> o.status() == OfferStatus.PENDING
                            && o.expiresAt() != null
                            && !o.expiresAt().isAfter(now))
                    .count();
            if (effectiveExpired > 0) {
                return new DelayClassification(
                        DelayReason.RIDER_OFFER_TIMEOUT,
                        "Order is READY with no assigned rider after " + effectiveExpired
                                + " delivery offer(s) timed out."
                );
            }

            long activePending = offers.offers().stream()
                    .filter(o -> o.status() == OfferStatus.PENDING
                            && (o.expiresAt() == null || o.expiresAt().isAfter(now)))
                    .count();
            if (activePending == 0) {
                String detail = offers.rejectedOffers() > 0
                        ? "Order is READY with no active rider offers (" + offers.rejectedOffers() + " offer(s) rejected)."
                        : "Order is READY and no online rider has an active pending offer.";
                return new DelayClassification(DelayReason.NO_RIDER_AVAILABLE, detail);
            }

            long waitingSeconds = safeElapsedSeconds(order.updatedAt(), now);
            if (waitingSeconds > DISPATCH_WAIT_THRESHOLD_SECONDS) {
                return new DelayClassification(
                        DelayReason.NO_RIDER_AVAILABLE,
                        "Order has been READY awaiting rider assignment for " + formatDuration(waitingSeconds) + "."
                );
            }
            return new DelayClassification(
                    DelayReason.ON_TRACK,
                    "Order is READY with " + activePending + " active pending rider offer(s) within the offer window."
            );
        }

        // READY with assigned rider, or PICKED_UP
        long sinceUpdateSeconds = safeElapsedSeconds(order.updatedAt(), now);
        if (Boolean.FALSE.equals(rider.online())) {
            return new DelayClassification(
                    DelayReason.TRANSIT_DELAY,
                    "Assigned rider " + rider.riderId() + " is currently offline (no recent GPS ping)."
            );
        }
        if (eta.available() && eta.etaSeconds() != null && eta.etaSeconds() > TRANSIT_ETA_DELAY_THRESHOLD_SECONDS) {
            return new DelayClassification(
                    DelayReason.TRANSIT_DELAY,
                    "Live ETA is " + formatDuration(eta.etaSeconds())
                            + " (threshold: " + formatDuration(TRANSIT_ETA_DELAY_THRESHOLD_SECONDS) + ")."
            );
        }
        if (sinceUpdateSeconds > TRANSIT_DELAY_THRESHOLD_SECONDS) {
            return new DelayClassification(
                    DelayReason.TRANSIT_DELAY,
                    "Order has been in " + status + " with rider " + rider.riderId()
                            + " for " + formatDuration(sinceUpdateSeconds)
                            + " (threshold: " + formatDuration(TRANSIT_DELAY_THRESHOLD_SECONDS) + ")."
            );
        }

        return new DelayClassification(
                DelayReason.ON_TRACK,
                status == OrderStatus.PICKED_UP
                        ? "Rider is in transit to drop-off."
                        : "Rider is assigned and heading to pickup."
        );
    }

    private Order requireOrder(String orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found: " + orderId));
    }

    private OrderDetails toOrderDetails(Order order) {
        int itemCount = order.getItems().stream()
                .mapToInt(item -> item.getQuantity())
                .sum();
        String itemsSummary = order.getItems().stream()
                .map(item -> item.getQuantity() + "x " + item.getName())
                .collect(Collectors.joining(", "));
        return new OrderDetails(
                order.getId(),
                order.getStatus(),
                order.getTotal(),
                order.isPaymentSucceeded(),
                order.getPaymentEventId(),
                order.getCustomerId(),
                order.getRestaurantId(),
                order.getRiderId(),
                itemCount,
                itemsSummary,
                order.getDeliveryAddress(),
                order.getDropoffLat(),
                order.getDropoffLng(),
                order.getCreatedAt(),
                order.getPaidAt(),
                order.getUpdatedAt()
        );
    }

    private DispatchOffersSummary toOffersSummary(List<DeliveryOffer> offers) {
        int pending = 0;
        int accepted = 0;
        int rejected = 0;
        int expired = 0;
        for (DeliveryOffer offer : offers) {
            switch (offer.getStatus()) {
                case PENDING -> pending++;
                case ACCEPTED -> accepted++;
                case REJECTED -> rejected++;
                case EXPIRED -> expired++;
            }
        }
        List<OfferSnapshot> snapshots = offers.stream()
                .map(o -> new OfferSnapshot(
                        o.getId(),
                        o.getRiderId(),
                        o.getStatus(),
                        o.getCreatedAt(),
                        o.getExpiresAt()
                ))
                .toList();
        return new DispatchOffersSummary(
                offers.size(),
                pending,
                accepted,
                rejected,
                expired,
                snapshots
        );
    }

    private RiderDetailsAndLocation toRiderDetails(String riderId) {
        if (riderId == null || riderId.isBlank()) {
            return RiderDetailsAndLocation.unassigned();
        }
        Optional<Actor> actorOpt = actorRepository.findById(riderId);
        String displayName = actorOpt.map(Actor::getDisplayName).orElse(null);
        Integer capacity = actorOpt.map(Actor::getCapacity).orElse(null);

        Boolean online = null;
        GeoPoint location = null;
        try {
            online = riderLocationService.isOnline(riderId);
            location = riderLocationService.getGeoPoint(riderId).orElse(null);
        } catch (Exception ex) {
            log.warn("Failed to fetch live rider location/online status from Redis for rider {}: {}",
                    riderId, ex.getMessage());
        }

        return new RiderDetailsAndLocation(
                true,
                riderId,
                displayName,
                capacity,
                online,
                location != null ? location.lat() : null,
                location != null ? location.lng() : null,
                location != null
        );
    }

    private LiveEta toLiveEta(Order order, RiderDetailsAndLocation rider) {
        if (order.getStatus() == OrderStatus.DELIVERED) {
            return new LiveEta(0L, 0.0, true, "Order is already delivered.");
        }
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return new LiveEta(null, null, false, "Order is cancelled.");
        }
        if (!rider.assigned()) {
            return new LiveEta(null, null, false, "No rider assigned yet.");
        }
        if (!rider.locationAvailable() || rider.riderLat() == null || rider.riderLng() == null) {
            return new LiveEta(null, null, false, "Rider GPS location is currently unavailable.");
        }

        GeoPoint riderLocation = new GeoPoint(rider.riderLat(), rider.riderLng());
        GeoPoint restaurantLocation = actorRepository.findById(order.getRestaurantId())
                .filter(actor -> actor.getLat() != null && actor.getLng() != null)
                .map(actor -> new GeoPoint(actor.getLat(), actor.getLng()))
                .orElse(null);
        GeoPoint customerLocation = (order.getDropoffLat() != null && order.getDropoffLng() != null)
                ? new GeoPoint(order.getDropoffLat(), order.getDropoffLng())
                : null;

        EtaCalculator.EtaResult result = etaCalculator.calculate(
                order.getStatus(),
                riderLocation,
                restaurantLocation,
                customerLocation
        );
        if (result.etaSeconds() == null) {
            return new LiveEta(null, null, false, "Destination coordinates are unavailable to compute ETA.");
        }
        String note = order.getStatus() == OrderStatus.PICKED_UP
                ? "Estimated travel time from rider to drop-off."
                : "Estimated travel time from rider to restaurant plus pickup buffer.";
        return new LiveEta(result.etaSeconds(), result.distanceKm(), true, note);
    }

    private static long safeElapsedSeconds(Instant start, Instant end) {
        if (start == null || end == null || end.isBefore(start)) {
            return 0L;
        }
        return Duration.between(start, end).toSeconds();
    }

    public static String formatDuration(long seconds) {
        if (seconds < 60) {
            return seconds + "s";
        }
        long minutes = seconds / 60;
        long remainingSeconds = seconds % 60;
        if (minutes < 60) {
            return remainingSeconds == 0 ? minutes + "m" : minutes + "m " + remainingSeconds + "s";
        }
        long hours = minutes / 60;
        long remainingMinutes = minutes % 60;
        return remainingMinutes == 0 ? hours + "h" : hours + "h " + remainingMinutes + "m";
    }
}
