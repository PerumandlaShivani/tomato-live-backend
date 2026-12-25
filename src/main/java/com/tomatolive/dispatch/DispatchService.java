package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.actor.Actor;
import com.tomatolive.actor.ActorRepository;
import com.tomatolive.common.ConflictException;
import com.tomatolive.common.ForbiddenException;
import com.tomatolive.common.NotFoundException;
import com.tomatolive.config.AppProperties;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderChangedEvent;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.security.ActorPrincipal;
import com.tomatolive.security.Role;
import com.tomatolive.tracking.NearbyRider;
import com.tomatolive.tracking.RiderLocationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final int DEFAULT_RIDER_CAPACITY = 2;
    private static final Set<OrderStatus> ACTIVE_RIDER_STATUSES = EnumSet.of(
            OrderStatus.PLACED,
            OrderStatus.ACCEPTED,
            OrderStatus.READY,
            OrderStatus.PICKED_UP
    );
    private static final Set<OfferStatus> EXCLUDED_OFFER_STATUSES = EnumSet.of(
            OfferStatus.EXPIRED,
            OfferStatus.REJECTED
    );

    public enum DispatchOutcome {
        OFFER_CREATED,
        SKIPPED,
        RETRY_LATER
    }

    private final DeliveryOfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final ActorRepository actorRepository;
    private final RiderLocationService riderLocationService;
    private final DispatchQueueService dispatchQueueService;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final long offerTtlSeconds;
    private final double searchRadiusKm;

    public DispatchService(
            DeliveryOfferRepository offerRepository,
            OrderRepository orderRepository,
            ActorRepository actorRepository,
            RiderLocationService riderLocationService,
            DispatchQueueService dispatchQueueService,
            ApplicationEventPublisher eventPublisher,
            TransactionTemplate transactionTemplate,
            AppProperties appProperties
    ) {
        this.offerRepository = offerRepository;
        this.orderRepository = orderRepository;
        this.actorRepository = actorRepository;
        this.riderLocationService = riderLocationService;
        this.dispatchQueueService = dispatchQueueService;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        AppProperties.Dispatch dispatchProps = appProperties.dispatch();
        this.offerTtlSeconds = dispatchProps != null ? dispatchProps.resolvedOfferTtlSeconds() : 30L;
        this.searchRadiusKm = dispatchProps != null ? dispatchProps.resolvedSearchRadiusKm() : 50.0;
    }

    @Transactional(readOnly = true)
    public RiderOffersResponse getActivePendingOffers(ActorPrincipal principal, String riderId) {
        if (principal.role() != Role.ADMIN && !principal.actorId().equals(riderId)) {
            throw new ForbiddenException("Cannot view offers for another rider");
        }

        List<RiderOfferItemDto> items = offerRepository
                .findActiveOffers(riderId, OfferStatus.PENDING, Instant.now())
                .stream()
                .map(offer -> new RiderOfferItemDto(offer.getId(), offer.getOrderId()))
                .toList();

        return new RiderOffersResponse(items);
    }

    /**
     * Atomically accepts a PENDING offer using PostgreSQL pessimistic write locks.
     * Global lock ordering: Order -> Actor (rider) -> DeliveryOffer (prevents deadlocks).
     */
    @Transactional
    public OfferAcceptResponse acceptOffer(ActorPrincipal principal, String riderId, String offerId) {
        if (principal.role() != Role.RIDER && principal.role() != Role.ADMIN) {
            throw new ForbiddenException("Only RIDER or ADMIN can accept delivery offers");
        }
        if (principal.role() == Role.RIDER && !principal.actorId().equals(riderId)) {
            throw new ForbiddenException("Cannot accept an offer for another rider");
        }

        // Scalar lookup avoids caching a stale DeliveryOffer in Hibernate's L1 cache before locking
        String orderId = offerRepository.findOrderIdById(offerId)
                .orElseThrow(() -> new NotFoundException("Offer not found: " + offerId));

        // Acquire locks in canonical global order: Order -> Actor -> DeliveryOffer
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found: " + orderId));
        Actor rider = actorRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> new NotFoundException("Rider not found: " + riderId));
        DeliveryOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new NotFoundException("Offer not found: " + offerId));

        if (!offer.getRiderId().equals(riderId)) {
            throw new ForbiddenException("Offer does not belong to rider: " + riderId);
        }

        if (rider.getRole() != Role.RIDER) {
            throw new ConflictException("INVALID_RIDER", "Actor is not a rider: " + riderId);
        }

        Instant now = Instant.now();
        if (offer.getStatus() != OfferStatus.PENDING) {
            throw new ConflictException(
                    "OFFER_NOT_PENDING",
                    "Offer is not PENDING (current status: " + offer.getStatus() + ")"
            );
        }

        if (isOfferExpired(offer, now)) {
            throw new ConflictException(
                    "OFFER_EXPIRED",
                    "Offer has expired and can no longer be accepted"
            );
        }

        if (order.getRiderId() != null) {
            throw new ConflictException(
                    "ORDER_ALREADY_ASSIGNED",
                    "Order is already assigned to another rider"
            );
        }

        if (order.getStatus() != OrderStatus.READY) {
            throw new ConflictException(
                    "ORDER_NOT_READY",
                    "Order is not READY for assignment (current status: " + order.getStatus() + ")"
            );
        }

        int capacity = resolveRiderCapacity(rider);
        long activeOrders = orderRepository.countByRiderIdAndStatusIn(riderId, ACTIVE_RIDER_STATUSES);
        if (activeOrders >= capacity) {
            throw new ConflictException(
                    "RIDER_AT_CAPACITY",
                    "Rider is already at maximum capacity (" + capacity + ")"
            );
        }

        offer.setStatus(OfferStatus.ACCEPTED);
        order.assignRider(riderId);

        offerRepository.saveAndFlush(offer);
        Order savedOrder = orderRepository.saveAndFlush(order);
        offerRepository.supersedeOtherPendingOffers(
                savedOrder.getId(),
                offer.getId(),
                OfferStatus.PENDING,
                OfferStatus.REJECTED
        );

        eventPublisher.publishEvent(
                OrderChangedEvent.from(savedOrder, OrderChangedEvent.TYPE_RIDER_ASSIGNED)
        );

        return new OfferAcceptResponse(
                offer.getId(),
                savedOrder.getId(),
                riderId,
                offer.getStatus(),
                savedOrder.getStatus(),
                now
        );
    }

    /**
     * Background dispatch step executed off the HTTP thread by DispatchWorker.
     */
    public DispatchOutcome dispatchOrder(String orderId) {
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getRiderId() != null) {
            return DispatchOutcome.SKIPPED;
        }

        Instant now = Instant.now();
        if (offerRepository.existsActiveOfferForOrder(orderId, OfferStatus.PENDING, now)) {
            return DispatchOutcome.SKIPPED;
        }

        Set<String> excludedRiderIds = new HashSet<>(
                offerRepository.findRiderIdsByOrderIdAndStatusIn(orderId, EXCLUDED_OFFER_STATUSES)
        );

        List<NearbyRider> candidates = findCandidateRiders(order);
        for (NearbyRider candidate : candidates) {
            String candidateId = candidate.riderId();
            if (excludedRiderIds.contains(candidateId)) {
                continue;
            }

            DispatchOutcome outcome = tryCreateOfferForRider(orderId, candidateId);
            if (outcome == DispatchOutcome.OFFER_CREATED || outcome == DispatchOutcome.SKIPPED) {
                return outcome;
            }
        }

        log.debug("No eligible online rider available for order {} right now", orderId);
        return DispatchOutcome.RETRY_LATER;
    }

    /**
     * Expires PENDING offers older than offerTtlSeconds and re-queues unassigned READY orders.
     */
    public int expireTimedOutOffers() {
        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(offerTtlSeconds);
        List<DeliveryOffer> expiredOffers =
                offerRepository.findExpiredPendingOffers(OfferStatus.PENDING, now, cutoff);

        int expiredCount = 0;
        for (DeliveryOffer candidate : expiredOffers) {
            boolean expired = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                // Canonical lock ordering: Order -> DeliveryOffer
                Order order = orderRepository.findByIdForUpdate(candidate.getOrderId()).orElse(null);
                DeliveryOffer offer = offerRepository.findByIdForUpdate(candidate.getId()).orElse(null);
                if (offer == null || offer.getStatus() != OfferStatus.PENDING || !isOfferExpired(offer, now)) {
                    return false;
                }

                offer.setStatus(OfferStatus.EXPIRED);
                offerRepository.saveAndFlush(offer);

                if (order != null && order.getStatus() == OrderStatus.READY && order.getRiderId() == null) {
                    String orderIdToRequeue = order.getId();
                    enqueueAfterCommit(orderIdToRequeue);
                }

                log.info("Expired timed-out offer {} for order {} (rider {})",
                        offer.getId(), offer.getOrderId(), offer.getRiderId());
                return true;
            }));
            if (expired) {
                expiredCount++;
            }
        }
        return expiredCount;
    }

    private DispatchOutcome tryCreateOfferForRider(String orderId, String riderId) {
        return transactionTemplate.execute(status -> {
            // Canonical lock ordering: Order -> Actor
            Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
            if (order == null || order.getStatus() != OrderStatus.READY || order.getRiderId() != null) {
                return DispatchOutcome.SKIPPED;
            }

            Instant now = Instant.now();
            if (offerRepository.existsActiveOfferForOrder(orderId, OfferStatus.PENDING, now)) {
                return DispatchOutcome.SKIPPED;
            }

            Optional<Actor> riderOpt = actorRepository.findByIdForUpdate(riderId);
            if (riderOpt.isEmpty() || riderOpt.get().getRole() != Role.RIDER) {
                return DispatchOutcome.RETRY_LATER;
            }

            Actor rider = riderOpt.get();
            int capacity = resolveRiderCapacity(rider);
            long activeCount = orderRepository.countByRiderIdAndStatusIn(riderId, ACTIVE_RIDER_STATUSES);
            if (activeCount >= capacity) {
                return DispatchOutcome.RETRY_LATER;
            }

            DeliveryOffer offer = new DeliveryOffer(
                    orderId,
                    riderId,
                    OfferStatus.PENDING,
                    now.plusSeconds(offerTtlSeconds)
            );
            offerRepository.saveAndFlush(offer);
            log.info("Created PENDING offer {} for order {} -> rider {} (expires at {})",
                    offer.getId(), orderId, riderId, offer.getExpiresAt());
            return DispatchOutcome.OFFER_CREATED;
        });
    }

    private List<NearbyRider> findCandidateRiders(Order order) {
        Double targetLat = null;
        Double targetLng = null;

        Optional<Actor> restaurantOpt = actorRepository.findById(order.getRestaurantId());
        if (restaurantOpt.isPresent()) {
            Actor restaurant = restaurantOpt.get();
            if (restaurant.getLat() != null && restaurant.getLng() != null) {
                targetLat = restaurant.getLat();
                targetLng = restaurant.getLng();
            }
        }

        if ((targetLat == null || targetLng == null)
                && order.getDropoffLat() != null && order.getDropoffLng() != null) {
            targetLat = order.getDropoffLat();
            targetLng = order.getDropoffLng();
        }

        if (targetLat != null && targetLng != null) {
            return riderLocationService.findNearbyOnlineRiders(targetLat, targetLng, searchRadiusKm);
        }

        return riderLocationService.findAllOnlineRiders();
    }

    private boolean isOfferExpired(DeliveryOffer offer, Instant now) {
        if (offer.getExpiresAt() != null) {
            return !offer.getExpiresAt().isAfter(now);
        }
        Instant cutoff = now.minusSeconds(offerTtlSeconds);
        return offer.getCreatedAt() != null && !offer.getCreatedAt().isAfter(cutoff);
    }

    private int resolveRiderCapacity(Actor rider) {
        return rider.getCapacity() != null && rider.getCapacity() > 0
                ? rider.getCapacity()
                : DEFAULT_RIDER_CAPACITY;
    }

    private void enqueueAfterCommit(String orderId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatchQueueService.enqueue(orderId);
                }
            });
        } else {
            dispatchQueueService.enqueue(orderId);
        }
    }
}
