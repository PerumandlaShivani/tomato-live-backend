package com.tomatolive.tracking;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.tomatolive.actor.ActorRepository;
import com.tomatolive.common.ForbiddenException;
import com.tomatolive.common.NotFoundException;
import com.tomatolive.config.AppProperties;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderChangedEvent;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.security.ActorPrincipal;
import com.tomatolive.security.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class OrderTrackingService {

    private static final Logger log = LoggerFactory.getLogger(OrderTrackingService.class);
    private static final Set<OrderStatus> ACTIVE_TRACKABLE_STATUSES = EnumSet.of(
            OrderStatus.PLACED,
            OrderStatus.ACCEPTED,
            OrderStatus.READY,
            OrderStatus.PICKED_UP
    );

    private final OrderRepository orderRepository;
    private final ActorRepository actorRepository;
    private final RiderLocationService riderLocationService;
    private final EtaCalculator etaCalculator;
    private final TransactionTemplate readOnlyRequiresNewTx;
    private final long sseTimeoutMs;
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>> emittersByOrderId =
            new ConcurrentHashMap<>();

    public OrderTrackingService(
            OrderRepository orderRepository,
            ActorRepository actorRepository,
            RiderLocationService riderLocationService,
            EtaCalculator etaCalculator,
            PlatformTransactionManager transactionManager,
            AppProperties appProperties
    ) {
        this.orderRepository = orderRepository;
        this.actorRepository = actorRepository;
        this.riderLocationService = riderLocationService;
        this.etaCalculator = etaCalculator;
        this.readOnlyRequiresNewTx = new TransactionTemplate(transactionManager);
        this.readOnlyRequiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readOnlyRequiresNewTx.setReadOnly(true);
        AppProperties.Tracking trackingProps = appProperties.tracking();
        this.sseTimeoutMs = trackingProps != null ? trackingProps.resolvedSseTimeoutMs() : 1800000L;
    }

    public SseEmitter subscribe(ActorPrincipal principal, String orderId) {
        Order order = readOnlyRequiresNewTx.execute(status -> orderRepository.findById(orderId).orElse(null));
        if (order == null) {
            throw new NotFoundException("Order not found: " + orderId);
        }
        assertCanTrack(principal, order);

        SseEmitter emitter = new SseEmitter(sseTimeoutMs);
        registerEmitter(orderId, emitter);

        GeoPoint riderLocation = resolveRiderLocation(order.getRiderId());
        OrderTrackingEvent snapshot = buildEvent(
                "SNAPSHOT",
                order.getId(),
                order.getRestaurantId(),
                order.getRiderId(),
                order.getStatus(),
                order.getDropoffLat(),
                order.getDropoffLng(),
                riderLocation,
                order.getUpdatedAt()
        );
        sendToEmitter(orderId, emitter, snapshot);

        if (isTerminal(order.getStatus())) {
            emitter.complete();
        }
        return emitter;
    }

    public void publishOrderChanged(OrderChangedEvent event) {
        CopyOnWriteArrayList<SseEmitter> emitters = emittersByOrderId.get(event.orderId());
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        GeoPoint riderLocation = resolveRiderLocation(event.riderId());
        OrderTrackingEvent payload = buildEvent(
                event.eventType(),
                event.orderId(),
                event.restaurantId(),
                event.riderId(),
                event.status(),
                event.dropoffLat(),
                event.dropoffLng(),
                riderLocation,
                event.updatedAt() != null ? event.updatedAt() : Instant.now()
        );
        broadcast(event.orderId(), payload, isTerminal(event.status()));
    }

    public void publishRiderLocationUpdate(String riderId, double lat, double lng) {
        if (emittersByOrderId.isEmpty()) {
            return;
        }

        List<Order> activeOrders = readOnlyRequiresNewTx.execute(
                status -> orderRepository.findByRiderIdAndStatusIn(riderId, ACTIVE_TRACKABLE_STATUSES)
        );
        if (activeOrders == null || activeOrders.isEmpty()) {
            return;
        }

        GeoPoint riderLocation = new GeoPoint(lat, lng);
        Instant now = Instant.now();

        for (Order order : activeOrders) {
            CopyOnWriteArrayList<SseEmitter> emitters = emittersByOrderId.get(order.getId());
            if (emitters == null || emitters.isEmpty()) {
                continue;
            }

            OrderTrackingEvent payload = buildEvent(
                    "LOCATION_UPDATED",
                    order.getId(),
                    order.getRestaurantId(),
                    riderId,
                    order.getStatus(),
                    order.getDropoffLat(),
                    order.getDropoffLng(),
                    riderLocation,
                    now
            );
            broadcast(order.getId(), payload, false);
        }
    }

    @Scheduled(fixedDelay = 20000L)
    public void sendHeartbeats() {
        if (emittersByOrderId.isEmpty()) {
            return;
        }

        for (var entry : emittersByOrderId.entrySet()) {
            String orderId = entry.getKey();
            CopyOnWriteArrayList<SseEmitter> emitters = entry.getValue();
            List<SseEmitter> dead = new ArrayList<>();

            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (IOException | IllegalStateException ex) {
                    dead.add(emitter);
                }
            }

            for (SseEmitter emitter : dead) {
                removeEmitter(orderId, emitter);
            }
        }
    }

    private OrderTrackingEvent buildEvent(
            String eventType,
            String orderId,
            String restaurantId,
            String riderId,
            OrderStatus status,
            Double dropoffLat,
            Double dropoffLng,
            GeoPoint riderLocation,
            Instant updatedAt
    ) {
        GeoPoint restaurantLocation = riderLocation != null ? resolveRestaurantLocation(restaurantId) : null;
        GeoPoint customerLocation = (dropoffLat != null && dropoffLng != null)
                ? new GeoPoint(dropoffLat, dropoffLng)
                : null;

        EtaCalculator.EtaResult eta = etaCalculator.calculate(
                status,
                riderLocation,
                restaurantLocation,
                customerLocation
        );

        return new OrderTrackingEvent(
                eventType,
                orderId,
                status,
                riderId,
                riderLocation != null ? riderLocation.lat() : null,
                riderLocation != null ? riderLocation.lng() : null,
                eta.etaSeconds(),
                eta.distanceKm(),
                updatedAt != null ? updatedAt : Instant.now()
        );
    }

    private GeoPoint resolveRiderLocation(String riderId) {
        if (riderId == null || riderId.isBlank()) {
            return null;
        }
        try {
            return riderLocationService.getGeoPoint(riderId).orElse(null);
        } catch (Exception ex) {
            log.warn("Failed to read rider {} location from Redis: {}", riderId, ex.getMessage());
            return null;
        }
    }

    private GeoPoint resolveRestaurantLocation(String restaurantId) {
        if (restaurantId == null || restaurantId.isBlank()) {
            return null;
        }
        return readOnlyRequiresNewTx.execute(status -> actorRepository.findById(restaurantId)
                .filter(actor -> actor.getLat() != null && actor.getLng() != null)
                .map(actor -> new GeoPoint(actor.getLat(), actor.getLng()))
                .orElse(null));
    }

    private void broadcast(String orderId, OrderTrackingEvent payload, boolean completeAfterSend) {
        CopyOnWriteArrayList<SseEmitter> emitters = emittersByOrderId.get(orderId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        List<SseEmitter> dead = new ArrayList<>();
        for (SseEmitter emitter : emitters) {
            boolean sent = sendToEmitter(orderId, emitter, payload);
            if (!sent) {
                dead.add(emitter);
            } else if (completeAfterSend) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                    // Already completed
                }
                dead.add(emitter);
            }
        }

        for (SseEmitter emitter : dead) {
            removeEmitter(orderId, emitter);
        }
    }

    private boolean sendToEmitter(String orderId, SseEmitter emitter, OrderTrackingEvent payload) {
        try {
            emitter.send(SseEmitter.event().data(payload, MediaType.APPLICATION_JSON));
            return true;
        } catch (IOException | IllegalStateException ex) {
            removeEmitter(orderId, emitter);
            return false;
        }
    }

    private void registerEmitter(String orderId, SseEmitter emitter) {
        emittersByOrderId.computeIfAbsent(orderId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> removeEmitter(orderId, emitter));
        emitter.onTimeout(() -> {
            removeEmitter(orderId, emitter);
            emitter.complete();
        });
        emitter.onError(ex -> removeEmitter(orderId, emitter));
    }

    private void removeEmitter(String orderId, SseEmitter emitter) {
        emittersByOrderId.computeIfPresent(orderId, (key, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }

    private void assertCanTrack(ActorPrincipal principal, Order order) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        String actorId = principal.actorId();
        boolean ownsOrder = actorId.equals(order.getCustomerId())
                || actorId.equals(order.getRestaurantId())
                || actorId.equals(order.getRiderId());
        if (!ownsOrder) {
            throw new ForbiddenException("You do not have access to track this order");
        }
    }

    private static boolean isTerminal(OrderStatus status) {
        return status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED;
    }
}
