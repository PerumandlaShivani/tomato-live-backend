package com.tomatolive.dispatch;

import com.tomatolive.security.ActorPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Dispatch", description = "Rider delivery offers")
public class RiderOfferController {

    private final DispatchService dispatchService;

    public RiderOfferController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List active PENDING delivery offers for a rider")
    public ResponseEntity<RiderOffersResponse> getRiderOffers(
            @AuthenticationPrincipal ActorPrincipal principal,
            @PathVariable String id
    ) {
        return ResponseEntity.ok(dispatchService.getActivePendingOffers(principal, id));
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Accept a PENDING delivery offer atomically with pessimistic locking")
    public ResponseEntity<OfferAcceptResponse> acceptOffer(
            @AuthenticationPrincipal ActorPrincipal principal,
            @PathVariable String id,
            @PathVariable String offerId
    ) {
        return ResponseEntity.ok(dispatchService.acceptOffer(principal, id, offerId));
    }
}
