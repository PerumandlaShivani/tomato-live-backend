package com.tomatolive.tracking;

import com.tomatolive.config.AppProperties;
import com.tomatolive.order.OrderStatus;
import org.springframework.stereotype.Component;

@Component
public class EtaCalculator {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private final double avgSpeedKmh;
    private final long pickupBufferSeconds;

    public EtaCalculator(AppProperties appProperties) {
        AppProperties.Tracking trackingProps = appProperties.tracking();
        this.avgSpeedKmh = trackingProps != null ? trackingProps.resolvedAvgSpeedKmh() : 25.0;
        this.pickupBufferSeconds = trackingProps != null ? trackingProps.resolvedPickupBufferSeconds() : 180L;
    }

    public record EtaResult(Long etaSeconds, Double distanceKm) {
        public static final EtaResult UNKNOWN = new EtaResult(null, null);
    }

    public EtaResult calculate(
            OrderStatus status,
            GeoPoint riderLocation,
            GeoPoint restaurantLocation,
            GeoPoint customerLocation
    ) {
        if (status == OrderStatus.DELIVERED) {
            return new EtaResult(0L, 0.0);
        }
        if (status == OrderStatus.CANCELLED || riderLocation == null) {
            return EtaResult.UNKNOWN;
        }

        if (status == OrderStatus.PICKED_UP) {
            if (customerLocation == null) {
                return EtaResult.UNKNOWN;
            }
            double distKm = haversineKm(riderLocation, customerLocation);
            long travelSeconds = Math.round((distKm / avgSpeedKmh) * 3600.0);
            return new EtaResult(travelSeconds, round2(distKm));
        }

        // Before PICKED_UP (PLACED, ACCEPTED, READY): rider -> restaurant + pickup buffer
        GeoPoint pickupTarget = restaurantLocation != null ? restaurantLocation : customerLocation;
        if (pickupTarget == null) {
            return EtaResult.UNKNOWN;
        }
        double distKm = haversineKm(riderLocation, pickupTarget);
        long travelSeconds = Math.round((distKm / avgSpeedKmh) * 3600.0);
        return new EtaResult(travelSeconds + pickupBufferSeconds, round2(distKm));
    }

    public static double haversineKm(GeoPoint from, GeoPoint to) {
        double dLat = Math.toRadians(to.lat() - from.lat());
        double dLng = Math.toRadians(to.lng() - from.lng());
        double lat1 = Math.toRadians(from.lat());
        double lat2 = Math.toRadians(to.lat());

        double sinLat = Math.sin(dLat / 2.0);
        double sinLng = Math.sin(dLng / 2.0);
        double a = (sinLat * sinLat) + Math.cos(lat1) * Math.cos(lat2) * (sinLng * sinLng);
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
        return EARTH_RADIUS_KM * c;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
