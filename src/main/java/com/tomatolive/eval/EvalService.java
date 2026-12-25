package com.tomatolive.eval;

import java.util.ArrayList;
import java.util.List;

import com.tomatolive.actor.Actor;
import com.tomatolive.actor.ActorService;
import com.tomatolive.common.BadRequestException;
import com.tomatolive.security.JwtService;
import com.tomatolive.security.Role;
import com.tomatolive.tracking.RiderLocationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true")
public class EvalService {

    private static final double OFFSET_STEP_DEGREES = 0.0005;

    private final ActorService actorService;
    private final JwtService jwtService;
    private final RiderLocationService riderLocationService;

    public EvalService(
            ActorService actorService,
            JwtService jwtService,
            RiderLocationService riderLocationService
    ) {
        this.actorService = actorService;
        this.jwtService = jwtService;
        this.riderLocationService = riderLocationService;
    }

    @Transactional
    public SeedActorsResponse seedActors(SeedActorsRequest request) {
        if (request.riders() > 0 && request.near() == null) {
            throw new BadRequestException("VALIDATION_ERROR", "near.lat and near.lng are required when seeding riders");
        }

        int riderCapacity = request.resolvedRiderCapacity();
        List<SeededRiderDto> riders = new ArrayList<>(request.riders());
        List<SeededActorDto> restaurants = new ArrayList<>(request.restaurants());
        List<SeededActorDto> customers = new ArrayList<>(request.customers());

        for (int i = 0; i < request.riders(); i++) {
            Actor rider = actorService.createActor(Role.RIDER, "eval-rider-" + (i + 1), riderCapacity);
            double lat = request.near().lat() + ((i % 5) - 2) * OFFSET_STEP_DEGREES;
            double lng = request.near().lng() + ((i / 5) * OFFSET_STEP_DEGREES);
            riderLocationService.updateLocation(rider.getId(), lat, lng);
            String token = jwtService.generateToken(rider.getId(), Role.RIDER);
            riders.add(new SeededRiderDto(rider.getId(), token, riderCapacity));
        }

        Double nearLat = request.near() != null ? request.near().lat() : null;
        Double nearLng = request.near() != null ? request.near().lng() : null;

        for (int i = 0; i < request.restaurants(); i++) {
            Actor restaurant = actorService.createActor(Role.RESTAURANT, "eval-restaurant-" + (i + 1), null, nearLat, nearLng);
            String token = jwtService.generateToken(restaurant.getId(), Role.RESTAURANT);
            restaurants.add(new SeededActorDto(restaurant.getId(), token));
        }

        for (int i = 0; i < request.customers(); i++) {
            Actor customer = actorService.createActor(Role.CUSTOMER, "eval-customer-" + (i + 1), null);
            String token = jwtService.generateToken(customer.getId(), Role.CUSTOMER);
            customers.add(new SeededActorDto(customer.getId(), token));
        }

        return new SeedActorsResponse(riders, restaurants, customers);
    }
}
