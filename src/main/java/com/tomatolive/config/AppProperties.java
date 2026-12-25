package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Webhook webhook,
        Eval eval,
        OpenAi openai,
        Redis redis,
        Dispatch dispatch,
        Tracking tracking
) {
    public record Jwt(String secret, long expirationSeconds) {
    }

    public record Webhook(String secret, long maxAgeSeconds) {
    }

    public record Eval(boolean enabled) {
    }

    public record OpenAi(String apiKey) {
    }

    public record Redis(
            String url,
            String riderGeoKey,
            long orderIdempotencyTtlSeconds,
            Long riderOnlineTtlSeconds
    ) {
        public long resolvedRiderOnlineTtlSeconds() {
            return riderOnlineTtlSeconds != null && riderOnlineTtlSeconds > 0 ? riderOnlineTtlSeconds : 60L;
        }
    }

    public record Dispatch(
            String queueKey,
            Long offerTtlSeconds,
            Double searchRadiusKm,
            Long workerPollIntervalMs,
            Long timeoutCheckIntervalMs,
            Long retryDelayMs
    ) {
        public String resolvedQueueKey() {
            return queueKey != null && !queueKey.isBlank() ? queueKey : "dispatch:queue";
        }

        public long resolvedOfferTtlSeconds() {
            return offerTtlSeconds != null && offerTtlSeconds > 0 ? offerTtlSeconds : 30L;
        }

        public double resolvedSearchRadiusKm() {
            return searchRadiusKm != null && searchRadiusKm > 0 ? searchRadiusKm : 50.0;
        }

        public long resolvedRetryDelayMs() {
            return retryDelayMs != null && retryDelayMs > 0 ? retryDelayMs : 5000L;
        }
    }

    public record Tracking(
            Double avgSpeedKmh,
            Long pickupBufferSeconds,
            Long sseTimeoutMs
    ) {
        public double resolvedAvgSpeedKmh() {
            return avgSpeedKmh != null && avgSpeedKmh > 0 ? avgSpeedKmh : 25.0;
        }

        public long resolvedPickupBufferSeconds() {
            return pickupBufferSeconds != null && pickupBufferSeconds >= 0 ? pickupBufferSeconds : 180L;
        }

        public long resolvedSseTimeoutMs() {
            return sseTimeoutMs != null && sseTimeoutMs >= 0 ? sseTimeoutMs : 1800000L;
        }
    }
}
