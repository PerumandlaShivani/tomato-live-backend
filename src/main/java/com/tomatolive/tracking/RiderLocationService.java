package com.tomatolive.tracking;

import java.util.List;
import java.util.Optional;

import com.tomatolive.config.AppProperties;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class RiderLocationService {

    private static final double MIN_GEO_LAT = -85.05112878;
    private static final double MAX_GEO_LAT = 85.05112878;
    private static final double MIN_GEO_LNG = -180.0;
    private static final double MAX_GEO_LNG = 180.0;

    private final StringRedisTemplate redisTemplate;
    private final String riderGeoKey;

    public RiderLocationService(StringRedisTemplate redisTemplate, AppProperties appProperties) {
        this.redisTemplate = redisTemplate;
        String configuredKey = appProperties.redis() != null ? appProperties.redis().riderGeoKey() : null;
        this.riderGeoKey = configuredKey != null && !configuredKey.isBlank() ? configuredKey : "riders:geo";
    }

    public void updateLocation(String riderId, double lat, double lng) {
        double clampedLat = Math.max(MIN_GEO_LAT, Math.min(MAX_GEO_LAT, lat));
        double clampedLng = Math.max(MIN_GEO_LNG, Math.min(MAX_GEO_LNG, lng));
        // Redis GEO Point takes (longitude, latitude)
        redisTemplate.opsForGeo().add(riderGeoKey, new Point(clampedLng, clampedLat), riderId);
    }

    public Optional<Point> getLocation(String riderId) {
        List<Point> points = redisTemplate.opsForGeo().position(riderGeoKey, riderId);
        if (points == null || points.isEmpty() || points.getFirst() == null) {
            return Optional.empty();
        }
        return Optional.of(points.getFirst());
    }
}
