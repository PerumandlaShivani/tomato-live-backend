package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DeliveryOfferRepository extends JpaRepository<DeliveryOffer, String> {

    @Query("select o.orderId from DeliveryOffer o where o.id = :id")
    Optional<String> findOrderIdById(@Param("id") String id);

    List<DeliveryOffer> findByOrderIdOrderByCreatedAtAsc(String orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from DeliveryOffer o where o.id = :id")
    Optional<DeliveryOffer> findByIdForUpdate(@Param("id") String id);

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

    @Query("""
            select case when count(o) > 0 then true else false end from DeliveryOffer o
            where o.orderId = :orderId
              and o.status = :status
              and (o.expiresAt is null or o.expiresAt > :now)
            """)
    boolean existsActiveOfferForOrder(
            @Param("orderId") String orderId,
            @Param("status") OfferStatus status,
            @Param("now") Instant now
    );

    @Query("""
            select distinct o.riderId from DeliveryOffer o
            where o.orderId = :orderId
              and o.status in :excludedStatuses
            """)
    List<String> findRiderIdsByOrderIdAndStatusIn(
            @Param("orderId") String orderId,
            @Param("excludedStatuses") Collection<OfferStatus> excludedStatuses
    );

    @Query("""
            select o from DeliveryOffer o
            where o.status = :pendingStatus
              and ((o.expiresAt is not null and o.expiresAt <= :now)
                or (o.expiresAt is null and o.createdAt <= :cutoff))
            order by o.createdAt asc
            """)
    List<DeliveryOffer> findExpiredPendingOffers(
            @Param("pendingStatus") OfferStatus pendingStatus,
            @Param("now") Instant now,
            @Param("cutoff") Instant cutoff
    );

    @Modifying
    @Query("""
            update DeliveryOffer o
            set o.status = :newStatus
            where o.orderId = :orderId
              and o.id <> :acceptedOfferId
              and o.status = :pendingStatus
            """)
    int supersedeOtherPendingOffers(
            @Param("orderId") String orderId,
            @Param("acceptedOfferId") String acceptedOfferId,
            @Param("pendingStatus") OfferStatus pendingStatus,
            @Param("newStatus") OfferStatus newStatus
    );
}
