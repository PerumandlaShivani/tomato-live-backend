package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Webhook webhook,
        Eval eval,
        OpenAi openai,
        Redis redis
) {
    public record Jwt(String secret, long expirationSeconds) {
    }

    public record Webhook(String secret, long maxAgeSeconds) {
    }

    public record Eval(boolean enabled) {
    }

    public record OpenAi(String apiKey) {
    }

    public record Redis(String url, String riderGeoKey, long orderIdempotencyTtlSeconds) {
    }
}
