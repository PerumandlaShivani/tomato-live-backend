package com.tomatolive.order;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(
        name = "idempotency_records",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_idempotency_actor_key",
                columnNames = {"actor_id", "idempotency_key"}
        )
)
public class IdempotencyRecord {

    @Id
    @Column(length = 64, nullable = false, updatable = false)
    private String id;

    @Column(name = "actor_id", length = 64, nullable = false)
    private String actorId;

    @Column(name = "idempotency_key", length = 255, nullable = false)
    private String idempotencyKey;

    @Column(name = "order_id", length = 64, nullable = false)
    private String orderId;

    @Column(name = "response_body", columnDefinition = "TEXT", nullable = false)
    private String responseBody;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected IdempotencyRecord() {
    }

    public IdempotencyRecord(String actorId, String idempotencyKey, String orderId, String responseBody) {
        this.id = UUID.randomUUID().toString();
        this.actorId = actorId;
        this.idempotencyKey = idempotencyKey;
        this.orderId = orderId;
        this.responseBody = responseBody;
        this.createdAt = Instant.now();
    }

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID().toString();
        }
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public String getId() {
        return id;
    }

    public String getActorId() {
        return actorId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getOrderId() {
        return orderId;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
