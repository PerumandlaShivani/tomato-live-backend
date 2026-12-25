package com.tomatolive.tracking;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoRadiusCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class RiderLocationService {

    private static final Logger log = LoggerFactory.getLogger(RiderLocationService.class);

    public static final String ONLINE_KEY_PREFIX = "rider:online:";
    private static final double MIN_GEO_LAT = -85.05112878;
    private static final double MAX_GEO_LAT = 85.05112878;
    private static final double MIN_GEO_LNG = -180.0;
    private static final double MAX_GEO_LNG = 180.0;

    private final StringRedisTemplate redisTemplate;
    private final String riderGeoKey;
    private final Duration riderOnlineTtl;

    public RiderLocationService(StringRedisTemplate redisTemplate, AppProperties appProperties) {
        this.redisTemplate = redisTemplate;
        AppProperties.Redis redisProps = appProperties.redis();
        String configuredKey = redisProps != null ? redisProps.riderGeoKey() : null;
        this.riderGeoKey = configuredKey != null && !configuredKey.isBlank() ? configuredKey : "riders:geo";
        long ttlSeconds = redisProps != null ? redisProps.resolvedRiderOnlineTtlSeconds() : 60L;
        this.riderOnlineTtl = Duration.ofSeconds(ttlSeconds);
    }

    public void updateLocation(String riderId, double lat, double lng) {
        double clampedLat = clampLat(lat);
        double clampedLng = clampLng(lng);
        // Redis GEO Point takes (longitude, latitude)
        redisTemplate.opsForGeo().add(riderGeoKey, new Point(clampedLng, clampedLat), riderId);
        redisTemplate.opsForValue().set(onlineKey(riderId), "1", riderOnlineTtl);
    }

    public long getOnlineTtlSeconds() {
        return riderOnlineTtl.toSeconds();
    }

    public boolean isOnline(String riderId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(onlineKey(riderId)));
    }

    public Optional<Point> getLocation(String riderId) {
        List<Point> points = redisTemplate.opsForGeo().position(riderGeoKey, riderId);
        if (points == null || points.isEmpty() || points.getFirst() == null) {
            return Optional.empty();
        }
        return Optional.of(points.getFirst());
    }

    public Optional<GeoPoint> getGeoPoint(String riderId) {
        return getLocation(riderId).map(point -> new GeoPoint(point.getY(), point.getX()));
    }

    public void removeRiders(List<String> riderIds) {
        if (riderIds == null || riderIds.isEmpty()) {
            return;
        }
        redisTemplate.opsForGeo().remove(riderGeoKey, riderIds.toArray(String[]::new));
    }

    public List<NearbyRider> findNearbyOnlineRiders(double lat, double lng, double radiusKm) {
        double clampedLat = clampLat(lat);
        double clampedLng = clampLng(lng);
        Circle searchArea = new Circle(
                new Point(clampedLng, clampedLat),
                new Distance(radiusKm, Metrics.KILOMETERS)
        );
        GeoRadiusCommandArgs args = GeoRadiusCommandArgs.newGeoRadiusArgs()
                .includeDistance()
                .includeCoordinates()
                .sortAscending();

        GeoResults<GeoLocation<String>> results = redisTemplate.opsForGeo().radius(riderGeoKey, searchArea, args);
        if (results == null || results.getContent().isEmpty()) {
            return List.of();
        }

        List<GeoResult<GeoLocation<String>>> entries = results.getContent();
        List<String> onlineKeys = new ArrayList<>(entries.size());
        for (GeoResult<GeoLocation<String>> entry : entries) {
            onlineKeys.add(onlineKey(entry.getContent().getName()));
        }

        List<String> onlineFlags = redisTemplate.opsForValue().multiGet(onlineKeys);
        List<NearbyRider> onlineRiders = new ArrayList<>();
        List<String> staleRiders = new ArrayList<>();

        for (int i = 0; i < entries.size(); i++) {
            GeoResult<GeoLocation<String>> entry = entries.get(i);
            String riderId = entry.getContent().getName();
            boolean online = onlineFlags != null && i < onlineFlags.size() && onlineFlags.get(i) != null;

            if (!online) {
                staleRiders.add(riderId);
                continue;
            }

            Point point = entry.getContent().getPoint();
            double distanceKm = entry.getDistance() != null ? entry.getDistance().getValue() : 0.0;
            double riderLat = point != null ? point.getY() : 0.0;
            double riderLng = point != null ? point.getX() : 0.0;
            onlineRiders.add(new NearbyRider(riderId, distanceKm, riderLat, riderLng));
        }

        if (!staleRiders.isEmpty()) {
            removeRiders(staleRiders);
            log.debug("Removed {} stale offline rider(s) from {}", staleRiders.size(), riderGeoKey);
        }

        return onlineRiders;
    }

    public List<NearbyRider> findAllOnlineRiders() {
        Set<String> members = redisTemplate.opsForZSet().range(riderGeoKey, 0, -1);
        if (members == null || members.isEmpty()) {
            return List.of();
        }

        List<String> riderIds = new ArrayList<>(members);
        List<String> onlineKeys = riderIds.stream().map(RiderLocationService::onlineKey).toList();
        List<String> onlineFlags = redisTemplate.opsForValue().multiGet(onlineKeys);

        List<String> onlineIds = new ArrayList<>();
        List<String> staleIds = new ArrayList<>();
        for (int i = 0; i < riderIds.size(); i++) {
            boolean online = onlineFlags != null && i < onlineFlags.size() && onlineFlags.get(i) != null;
            if (online) {
                onlineIds.add(riderIds.get(i));
            } else {
                staleIds.add(riderIds.get(i));
            }
        }

        if (!staleIds.isEmpty()) {
            removeRiders(staleIds);
            log.debug("Removed {} stale offline rider(s) from {}", staleIds.size(), riderGeoKey);
        }

        if (onlineIds.isEmpty()) {
            return List.of();
        }

        List<Point> positions = redisTemplate.opsForGeo().position(riderGeoKey, onlineIds.toArray(String[]::new));
        List<NearbyRider> riders = new ArrayList<>(onlineIds.size());
        for (int i = 0; i < onlineIds.size(); i++) {
            Point point = positions != null && i < positions.size() ? positions.get(i) : null;
            if (point == null) {
                continue;
            }
            riders.add(new NearbyRider(onlineIds.get(i), 0.0, point.getY(), point.getX()));
        }
        return riders;
    }

    public int evictOfflineRiders() {
        Set<String> members = redisTemplate.opsForZSet().range(riderGeoKey, 0, -1);
        if (members == null || members.isEmpty()) {
            return 0;
        }

        List<String> riderIds = new ArrayList<>(members);
        List<String> onlineKeys = riderIds.stream().map(RiderLocationService::onlineKey).toList();
        List<String> onlineFlags = redisTemplate.opsForValue().multiGet(onlineKeys);

        List<String> staleIds = new ArrayList<>();
        for (int i = 0; i < riderIds.size(); i++) {
            boolean online = onlineFlags != null && i < onlineFlags.size() && onlineFlags.get(i) != null;
            if (!online) {
                staleIds.add(riderIds.get(i));
            }
        }

        if (!staleIds.isEmpty()) {
            removeRiders(staleIds);
            log.debug("Evicted {} expired offline rider(s) from {}", staleIds.size(), riderGeoKey);
        }
        return staleIds.size();
    }

    public static String onlineKey(String riderId) {
        return ONLINE_KEY_PREFIX + riderId;
    }

    private static double clampLat(double lat) {
        return Math.max(MIN_GEO_LAT, Math.min(MAX_GEO_LAT, lat));
    }

    private static double clampLng(double lng) {
        return Math.max(MIN_GEO_LNG, Math.min(MAX_GEO_LNG, lng));
    }
}
