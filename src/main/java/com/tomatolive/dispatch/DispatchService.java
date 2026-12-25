package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.List;

import com.tomatolive.common.ForbiddenException;
import com.tomatolive.security.ActorPrincipal;
import com.tomatolive.security.Role;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DispatchService {

    private final DeliveryOfferRepository offerRepository;

    public DispatchService(DeliveryOfferRepository offerRepository) {
        this.offerRepository = offerRepository;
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
}
