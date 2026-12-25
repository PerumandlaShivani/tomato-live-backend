package com.tomatolive.tracking;

import java.time.Instant;

import com.tomatolive.actor.Actor;
import com.tomatolive.actor.ActorService;
import com.tomatolive.common.ForbiddenException;
import com.tomatolive.common.NotFoundException;
import com.tomatolive.security.ActorPrincipal;
import com.tomatolive.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Tracking", description = "Rider GPS pings and live order tracking")
public class RiderLocationController {

    private final RiderLocationService riderLocationService;
    private final OrderTrackingService orderTrackingService;
    private final ActorService actorService;

    public RiderLocationController(
            RiderLocationService riderLocationService,
            OrderTrackingService orderTrackingService,
            ActorService actorService
    ) {
        this.riderLocationService = riderLocationService;
        this.orderTrackingService = orderTrackingService;
        this.actorService = actorService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Update a rider's GPS coordinates in Redis GEO and refresh 60s online TTL")
    public ResponseEntity<RiderLocationResponse> updateLocation(
            @AuthenticationPrincipal ActorPrincipal principal,
            @PathVariable String id,
            @Valid @RequestBody RiderLocationRequest request
    ) {
        if (principal.role() != Role.RIDER && principal.role() != Role.ADMIN) {
            throw new ForbiddenException("Only RIDER or ADMIN can update rider location");
        }
        if (principal.role() == Role.RIDER && !principal.actorId().equals(id)) {
            throw new ForbiddenException("Cannot update location for another rider");
        }

        Actor actor = actorService.findById(id)
                .orElseThrow(() -> new NotFoundException("Rider not found: " + id));
        if (actor.getRole() != Role.RIDER) {
            throw new ForbiddenException("Target actor is not a rider");
        }

        riderLocationService.updateLocation(id, request.lat(), request.lng());
        orderTrackingService.publishRiderLocationUpdate(id, request.lat(), request.lng());

        return ResponseEntity.ok(new RiderLocationResponse(
                id,
                request.lat(),
                request.lng(),
                riderLocationService.getOnlineTtlSeconds(),
                Instant.now()
        ));
    }
}
