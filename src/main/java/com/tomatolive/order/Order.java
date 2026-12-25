package com.tomatolive.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    @Column(length = 64, nullable = false, updatable = false)
    private String id;

    @Column(name = "customer_id", length = 64, nullable = false)
    private String customerId;

    @Column(name = "restaurant_id", length = 64, nullable = false)
    private String restaurantId;

    @Column(name = "rider_id", length = 64)
    private String riderId;

    @Enumerated(EnumType.STRING)
    @Column(length = 32, nullable = false)
    private OrderStatus status;

    @Column(precision = 12, scale = 2, nullable = false)
    private BigDecimal total;

    @Column(name = "payment_succeeded", nullable = false)
    private boolean paymentSucceeded;

    @Column(name = "payment_event_id", length = 128)
    private String paymentEventId;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "delivery_address", length = 500)
    private String deliveryAddress;

    @Column(name = "dropoff_lat")
    private Double dropoffLat;

    @Column(name = "dropoff_lng")
    private Double dropoffLng;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "order_items", joinColumns = @JoinColumn(name = "order_id"))
    private List<OrderItem> items = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Order() {
    }

    public Order(
            String customerId,
            String restaurantId,
            BigDecimal total,
            List<OrderItem> items,
            String deliveryAddress,
            Double dropoffLat,
            Double dropoffLng
    ) {
        this.id = UUID.randomUUID().toString();
        this.customerId = customerId;
        this.restaurantId = restaurantId;
        this.status = OrderStatus.PLACED;
        this.total = total;
        this.paymentSucceeded = false;
        this.items = items != null ? new ArrayList<>(items) : new ArrayList<>();
        this.deliveryAddress = deliveryAddress;
        this.dropoffLat = dropoffLat;
        this.dropoffLng = dropoffLng;
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID().toString();
        }
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        if (this.updatedAt == null) {
            this.updatedAt = now;
        }
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public void markPaymentSucceeded(String eventId) {
        this.paymentSucceeded = true;
        this.paymentEventId = eventId;
        if (this.paidAt == null) {
            this.paidAt = Instant.now();
        }
        if (this.status == OrderStatus.PLACED) {
            this.status = OrderStatus.ACCEPTED;
        }
        this.updatedAt = Instant.now();
    }

    public void assignRider(String riderId) {
        this.riderId = riderId;
        this.updatedAt = Instant.now();
    }

    public String getId() {
        return id;
    }

    public String getCustomerId() {
        return customerId;
    }

    public String getRestaurantId() {
        return restaurantId;
    }

    public String getRiderId() {
        return riderId;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public boolean isPaymentSucceeded() {
        return paymentSucceeded;
    }

    public String getPaymentEventId() {
        return paymentEventId;
    }

    public Instant getPaidAt() {
        return paidAt;
    }

    public String getDeliveryAddress() {
        return deliveryAddress;
    }

    public Double getDropoffLat() {
        return dropoffLat;
    }

    public Double getDropoffLng() {
        return dropoffLng;
    }

    public List<OrderItem> getItems() {
        return items;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
