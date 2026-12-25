package com.tomatolive.order;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.BadRequestException;
import com.tomatolive.common.ConflictException;
import com.tomatolive.common.ForbiddenException;
import com.tomatolive.common.NotFoundException;
import com.tomatolive.config.AppProperties;
import com.tomatolive.security.ActorPrincipal;
import com.tomatolive.security.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final String IDEMPOTENCY_KEY_PREFIX = "idempotency:order:";

    private final OrderRepository orderRepository;
    private final IdempotencyRecordRepository idempotencyRecordRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final Duration idempotencyTtl;

    public OrderService(
            OrderRepository orderRepository,
            IdempotencyRecordRepository idempotencyRecordRepository,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate,
            ApplicationEventPublisher eventPublisher,
            AppProperties appProperties
    ) {
        this.orderRepository = orderRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.eventPublisher = eventPublisher;
        long ttlSeconds = appProperties.redis() != null && appProperties.redis().orderIdempotencyTtlSeconds() > 0
                ? appProperties.redis().orderIdempotencyTtlSeconds()
                : 86400L;
        this.idempotencyTtl = Duration.ofSeconds(ttlSeconds);
    }

    public String createOrderIdempotent(
            ActorPrincipal principal,
            String idempotencyKey,
            CreateOrderRequest request
    ) {
        if (principal.role() != Role.CUSTOMER && principal.role() != Role.ADMIN) {
            throw new ForbiddenException("Only CUSTOMER or ADMIN can create orders");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BadRequestException("MISSING_HEADER", "Idempotency-Key header must not be blank");
        }

        String normalizedKey = idempotencyKey.trim();
        String customerId = resolveCustomerId(principal, request.customerId());
        String redisKey = buildRedisKey(principal.actorId(), normalizedKey);

        Optional<String> cached = readFromRedis(redisKey);
        if (cached.isPresent()) {
            return cached.get();
        }

        Optional<IdempotencyRecord> existing =
                idempotencyRecordRepository.findByActorIdAndIdempotencyKey(principal.actorId(), normalizedKey);
        if (existing.isPresent()) {
            String body = existing.get().getResponseBody();
            writeToRedis(redisKey, body);
            return body;
        }

        List<OrderItem> items = request.items().stream()
                .map(i -> new OrderItem(i.name(), i.quantity(), i.unitPrice()))
                .toList();

        BigDecimal total = computeTotal(items, request.total());

        try {
            String responseJson = transactionTemplate.execute(status -> {
                Order order = new Order(
                        customerId,
                        request.restaurantId(),
                        total,
                        items,
                        request.deliveryAddress(),
                        request.dropoffLat(),
                        request.dropoffLng()
                );
                Order saved = orderRepository.saveAndFlush(order);
                String serialized = serializeResponse(OrderResponse.from(saved));
                idempotencyRecordRepository.saveAndFlush(
                        new IdempotencyRecord(principal.actorId(), normalizedKey, saved.getId(), serialized)
                );
                return serialized;
            });

            writeToRedis(redisKey, responseJson);
            return responseJson;
        } catch (DataIntegrityViolationException ex) {
            IdempotencyRecord winner = idempotencyRecordRepository
                    .findByActorIdAndIdempotencyKey(principal.actorId(), normalizedKey)
                    .orElseThrow(() -> ex);
            String body = winner.getResponseBody();
            writeToRedis(redisKey, body);
            return body;
        }
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(ActorPrincipal principal, String orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found: " + orderId));
        assertCanView(principal, order);
        return OrderResponse.from(order);
    }

    @Transactional
    public OrderResponse updateStatus(
            ActorPrincipal principal,
            String orderId,
            OrderStatusUpdateRequest request
    ) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found: " + orderId));

        OrderStatus target = request.status();
        assertCanTransition(principal, order, target);

        OrderStatus current = order.getStatus();
        if (!current.canTransitionTo(target)) {
            throw new ConflictException(
                    "ILLEGAL_TRANSITION",
                    "Illegal order transition from " + current + " to " + target
            );
        }

        if (target == OrderStatus.READY && !order.isPaymentSucceeded()) {
            throw new ConflictException(
                    "PAYMENT_REQUIRED",
                    "Order cannot move to READY before payment succeeds"
            );
        }

        order.setStatus(target);
        Order saved = orderRepository.save(order);
        eventPublisher.publishEvent(OrderChangedEvent.from(saved, OrderChangedEvent.TYPE_STATUS_UPDATED));
        return OrderResponse.from(saved);
    }

    private String resolveCustomerId(ActorPrincipal principal, String requestedCustomerId) {
        if (requestedCustomerId == null || requestedCustomerId.isBlank()) {
            return principal.actorId();
        }
        if (principal.role() != Role.ADMIN && !principal.actorId().equals(requestedCustomerId)) {
            throw new ForbiddenException("Cannot create an order for another customer");
        }
        return requestedCustomerId;
    }

    private BigDecimal computeTotal(List<OrderItem> items, BigDecimal requestedTotal) {
        BigDecimal computed = items.stream()
                .map(i -> i.getUnitPrice().multiply(BigDecimal.valueOf(i.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        if (computed.compareTo(BigDecimal.ZERO) > 0) {
            return computed;
        }
        if (requestedTotal != null && requestedTotal.compareTo(BigDecimal.ZERO) > 0) {
            return requestedTotal;
        }
        throw new BadRequestException("Order total must be greater than 0");
    }

    private void assertCanView(ActorPrincipal principal, Order order) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        String actorId = principal.actorId();
        boolean ownsOrder = actorId.equals(order.getCustomerId())
                || actorId.equals(order.getRestaurantId())
                || actorId.equals(order.getRiderId());
        if (!ownsOrder) {
            throw new ForbiddenException("You do not have access to this order");
        }
    }

    private void assertCanTransition(ActorPrincipal principal, Order order, OrderStatus target) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        String actorId = principal.actorId();
        switch (principal.role()) {
            case RESTAURANT -> {
                if (!actorId.equals(order.getRestaurantId())) {
                    throw new ForbiddenException("Order does not belong to this restaurant");
                }
                if (target != OrderStatus.ACCEPTED && target != OrderStatus.READY && target != OrderStatus.CANCELLED) {
                    throw new ForbiddenException("Restaurant cannot transition order to " + target);
                }
            }
            case RIDER -> {
                if (!actorId.equals(order.getRiderId())) {
                    throw new ForbiddenException("Order is not assigned to this rider");
                }
                if (target != OrderStatus.PICKED_UP && target != OrderStatus.DELIVERED) {
                    throw new ForbiddenException("Rider cannot transition order to " + target);
                }
            }
            case CUSTOMER -> {
                if (!actorId.equals(order.getCustomerId())) {
                    throw new ForbiddenException("Order does not belong to this customer");
                }
                if (target != OrderStatus.CANCELLED) {
                    throw new ForbiddenException("Customer can only cancel an order");
                }
            }
            default -> throw new ForbiddenException("Role is not permitted to update order status");
        }
    }

    private String serializeResponse(OrderResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize order response", ex);
        }
    }

    private String buildRedisKey(String actorId, String idempotencyKey) {
        return IDEMPOTENCY_KEY_PREFIX + actorId + ":" + idempotencyKey;
    }

    private Optional<String> readFromRedis(String key) {
        try {
            return Optional.ofNullable(redisTemplate.opsForValue().get(key));
        } catch (Exception ex) {
            log.warn("Redis read failed for idempotency key {}: {}", key, ex.getMessage());
            return Optional.empty();
        }
    }

    private void writeToRedis(String key, String value) {
        try {
            redisTemplate.opsForValue().set(key, value, idempotencyTtl);
        } catch (Exception ex) {
            log.warn("Redis write failed for idempotency key {}: {}", key, ex.getMessage());
        }
    }
}
