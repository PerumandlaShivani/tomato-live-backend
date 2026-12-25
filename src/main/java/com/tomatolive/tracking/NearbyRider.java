package com.tomatolive.tracking;

public record NearbyRider(
        String riderId,
        double distanceKm,
        double lat,
        double lng
) {
}
