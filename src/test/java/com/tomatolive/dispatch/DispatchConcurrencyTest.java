package com.tomatolive.dispatch;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.tomatolive.actor.Actor;
import com.tomatolive.actor.ActorRepository;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderItem;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.security.JwtService;
import com.tomatolive.security.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * G1 concurrency & timeout integration tests for atomic offer acceptance.
 *
 * Uses real PostgreSQL pessimistic write locking (Order -> Actor -> DeliveryOffer)
 * via the full HTTP stack to prove:
 *   1. Multiple riders concurrently accepting offers for the same order -> strictly 1 x 200, rest 409.
 *   2. One rider concurrently accepting offers exceeding capacity -> strictly 1 x 200, rest 409.
 *   3. Late acceptance after the 30-second offer timeout -> rejected with 409 (and expired by sweep).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.dispatch.worker-poll-interval-ms=3600000",
                "app.dispatch.timeout-check-interval-ms=3600000",
                "app.dispatch.offer-ttl-seconds=30"
        }
)
class DispatchConcurrencyTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ActorRepository actorRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private DeliveryOfferRepository offerRepository;

    @Autowired
    private DispatchService dispatchService;

    @Autowired
    private JwtService jwtService;

    private final List<String> createdOfferIds = new ArrayList<>();
    private final List<String> createdOrderIds = new ArrayList<>();
    private final List<String> createdActorIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        if (!createdOfferIds.isEmpty()) {
            offerRepository.deleteAllById(createdOfferIds);
            createdOfferIds.clear();
        }
        if (!createdOrderIds.isEmpty()) {
            orderRepository.deleteAllById(createdOrderIds);
            createdOrderIds.clear();
        }
        if (!createdActorIds.isEmpty()) {
            actorRepository.deleteAllById(createdActorIds);
            createdActorIds.clear();
        }
    }

    @Test
    void concurrentAcceptForSameOrder_strictlyOneSucceedsAndOthersConflict() throws Exception {
        int riderCount = 5;
        Actor customer = createActor(Role.CUSTOMER, "conc-customer", null);
        Actor restaurant = createActor(Role.RESTAURANT, "conc-restaurant", null);
        Order order = createReadyPaidOrder(customer.getId(), restaurant.getId());

        List<Actor> riders = new ArrayList<>(riderCount);
        List<DeliveryOffer> offers = new ArrayList<>(riderCount);
        Instant expiresAt = Instant.now().plusSeconds(30);

        for (int i = 0; i < riderCount; i++) {
            Actor rider = createActor(Role.RIDER, "conc-rider-" + i, 2);
            riders.add(rider);
            offers.add(createOffer(order.getId(), rider.getId(), OfferStatus.PENDING, expiresAt));
        }

        List<Integer> statusCodes = fireSimultaneously(riderCount, i -> {
            Actor rider = riders.get(i);
            DeliveryOffer offer = offers.get(i);
            String token = jwtService.generateToken(rider.getId(), Role.RIDER);
            return postAcceptOffer(rider.getId(), offer.getId(), token).getStatusCode().value();
        });

        long okCount = statusCodes.stream().filter(code -> code == HttpStatus.OK.value()).count();
        long conflictCount = statusCodes.stream().filter(code -> code == HttpStatus.CONFLICT.value()).count();

        assertThat(okCount).as("Exactly one rider must win the order").isEqualTo(1);
        assertThat(conflictCount).as("All other riders must receive 409 CONFLICT").isEqualTo(riderCount - 1);

        Order reloadedOrder = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(reloadedOrder.getRiderId()).isNotNull();

        List<DeliveryOffer> reloadedOffers = offerRepository.findByOrderIdOrderByCreatedAtAsc(order.getId());
        long acceptedOffers = reloadedOffers.stream().filter(o -> o.getStatus() == OfferStatus.ACCEPTED).count();
        long rejectedOffers = reloadedOffers.stream().filter(o -> o.getStatus() == OfferStatus.REJECTED).count();
        assertThat(acceptedOffers).isEqualTo(1);
        assertThat(rejectedOffers).isEqualTo(riderCount - 1);
    }

    @Test
    void concurrentAcceptExceedingRiderCapacity_strictlyOneSucceedsAndOthersConflict() throws Exception {
        int orderCount = 5;
        Actor customer = createActor(Role.CUSTOMER, "cap-customer", null);
        Actor restaurant = createActor(Role.RESTAURANT, "cap-restaurant", null);
        Actor rider = createActor(Role.RIDER, "cap-rider", 1);
        String riderToken = jwtService.generateToken(rider.getId(), Role.RIDER);

        List<Order> orders = new ArrayList<>(orderCount);
        List<DeliveryOffer> offers = new ArrayList<>(orderCount);
        Instant expiresAt = Instant.now().plusSeconds(30);

        for (int i = 0; i < orderCount; i++) {
            Order order = createReadyPaidOrder(customer.getId(), restaurant.getId());
            orders.add(order);
            offers.add(createOffer(order.getId(), rider.getId(), OfferStatus.PENDING, expiresAt));
        }

        List<Integer> statusCodes = fireSimultaneously(orderCount, i -> {
            DeliveryOffer offer = offers.get(i);
            return postAcceptOffer(rider.getId(), offer.getId(), riderToken).getStatusCode().value();
        });

        long okCount = statusCodes.stream().filter(code -> code == HttpStatus.OK.value()).count();
        long conflictCount = statusCodes.stream().filter(code -> code == HttpStatus.CONFLICT.value()).count();

        assertThat(okCount).as("Rider with capacity=1 must accept strictly 1 order").isEqualTo(1);
        assertThat(conflictCount).as("All other accepts exceeding capacity must return 409 CONFLICT")
                .isEqualTo(orderCount - 1);

        long activeAssignedOrders = orders.stream()
                .map(o -> orderRepository.findById(o.getId()).orElseThrow())
                .filter(o -> rider.getId().equals(o.getRiderId()))
                .count();
        assertThat(activeAssignedOrders).isEqualTo(1);
    }

    @Test
    void lateAcceptAfterThirtySecondTimeout_isRejectedWithConflict() {
        Actor customer = createActor(Role.CUSTOMER, "timeout-customer", null);
        Actor restaurant = createActor(Role.RESTAURANT, "timeout-restaurant", null);
        Actor rider = createActor(Role.RIDER, "timeout-rider", 2);
        Order order = createReadyPaidOrder(customer.getId(), restaurant.getId());

        // Simulate an offer whose 30-second acceptance window has already elapsed
        Instant expiredAt = Instant.now().minusSeconds(31);
        DeliveryOffer offer = createOffer(order.getId(), rider.getId(), OfferStatus.PENDING, expiredAt);
        String riderToken = jwtService.generateToken(rider.getId(), Role.RIDER);

        ResponseEntity<String> lateResponse = postAcceptOffer(rider.getId(), offer.getId(), riderToken);
        assertThat(lateResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(lateResponse.getBody()).contains("OFFER_EXPIRED");

        Order afterLateAccept = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(afterLateAccept.getRiderId()).isNull();

        // Trigger the timeout sweep and verify the offer transitions to EXPIRED and remains un-acceptable
        int expiredCount = dispatchService.expireTimedOutOffers();
        assertThat(expiredCount).isGreaterThanOrEqualTo(1);

        DeliveryOffer sweptOffer = offerRepository.findById(offer.getId()).orElseThrow();
        assertThat(sweptOffer.getStatus()).isEqualTo(OfferStatus.EXPIRED);

        ResponseEntity<String> postSweepResponse = postAcceptOffer(rider.getId(), offer.getId(), riderToken);
        assertThat(postSweepResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(postSweepResponse.getBody()).contains("OFFER_NOT_PENDING");
    }

    private interface IndexedAction {
        int execute(int index);
    }

    private List<Integer> fireSimultaneously(int threadCount, IndexedAction action) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Integer> statusCodes = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>(threadCount);

        try {
            for (int i = 0; i < threadCount; i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    try {
                        startLatch.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted waiting for start latch", e);
                    }
                    statusCodes.add(action.execute(index));
                }));
            }

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startLatch.countDown();

            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
            return statusCodes;
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private ResponseEntity<String> postAcceptOffer(String riderId, String offerId, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return restTemplate.exchange(
                "/api/riders/" + riderId + "/offers/" + offerId + "/accept",
                HttpMethod.POST,
                new HttpEntity<>(headers),
                String.class
        );
    }

    private Actor createActor(Role role, String displayName, Integer capacity) {
        Actor actor = new Actor(null, role, displayName, capacity);
        actor.setLocation(12.9716, 77.5946);
        Actor saved = actorRepository.saveAndFlush(actor);
        createdActorIds.add(saved.getId());
        return saved;
    }

    private Order createReadyPaidOrder(String customerId, String restaurantId) {
        Order order = new Order(
                customerId,
                restaurantId,
                new BigDecimal("250.00"),
                List.of(new OrderItem("Margherita Pizza", 1, new BigDecimal("250.00"))),
                "123 Test Street",
                12.9750,
                77.6000
        );
        order.markPaymentSucceeded("evt_test_" + order.getId());
        order.setStatus(OrderStatus.READY);
        Order saved = orderRepository.saveAndFlush(order);
        createdOrderIds.add(saved.getId());
        return saved;
    }

    private DeliveryOffer createOffer(String orderId, String riderId, OfferStatus status, Instant expiresAt) {
        DeliveryOffer offer = new DeliveryOffer(orderId, riderId, status, expiresAt);
        DeliveryOffer saved = offerRepository.saveAndFlush(offer);
        createdOfferIds.add(saved.getId());
        return saved;
    }
}
