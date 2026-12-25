package com.tomatolive.actor;

import java.time.Instant;
import java.util.UUID;

import com.tomatolive.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

@Entity
@Table(name = "actors")
public class Actor {

    @Id
    @Column(length = 64, nullable = false, updatable = false)
    private String id;

    @Enumerated(EnumType.STRING)
    @Column(length = 32, nullable = false)
    private Role role;

    @Column(name = "display_name", length = 120)
    private String displayName;

    @Column(name = "capacity")
    private Integer capacity;

    @Column(name = "lat")
    private Double lat;

    @Column(name = "lng")
    private Double lng;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Actor() {
    }

    public Actor(String id, Role role, String displayName, Integer capacity) {
        this.id = id != null ? id : UUID.randomUUID().toString();
        this.role = role;
        this.displayName = displayName;
        this.capacity = capacity;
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

    public Role getRole() {
        return role;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Integer getCapacity() {
        return capacity;
    }

    public Double getLat() {
        return lat;
    }

    public Double getLng() {
        return lng;
    }

    public void setLocation(Double lat, Double lng) {
        this.lat = lat;
        this.lng = lng;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
