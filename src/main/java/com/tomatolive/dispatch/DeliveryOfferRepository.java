package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DeliveryOfferRepository extends JpaRepository<DeliveryOffer, String> {

    @Query("""
            select o from DeliveryOffer o
            where o.riderId = :riderId
              and o.status = :status
              and (o.expiresAt is null or o.expiresAt > :now)
            order by o.createdAt asc
            """)
    List<DeliveryOffer> findActiveOffers(
            @Param("riderId") String riderId,
            @Param("status") OfferStatus status,
            @Param("now") Instant now
    );
}
