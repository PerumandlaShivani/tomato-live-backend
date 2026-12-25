package com.tomatolive.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
public class RedisConfig {

    @Bean
    public LettuceConnectionFactory redisConnectionFactory(AppProperties appProperties) {
        String rawUrl = appProperties.redis() != null ? appProperties.redis().url() : null;
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalStateException("REDIS_URL must be configured (e.g. rediss://default:<pass>@<host>:6379)");
        }

        URI uri = URI.create(rawUrl.trim());
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("redis") && !scheme.equalsIgnoreCase("rediss"))) {
            throw new IllegalStateException("REDIS_URL must use redis:// or rediss:// scheme");
        }

        boolean useSsl = scheme.equalsIgnoreCase("rediss");
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalStateException("REDIS_URL is missing a valid host");
        }
        int port = uri.getPort() > 0 ? uri.getPort() : 6379;

        RedisStandaloneConfiguration standaloneConfig = new RedisStandaloneConfiguration(host, port);

        String userInfo = uri.getRawUserInfo();
        if (userInfo != null && !userInfo.isBlank()) {
            int colonIndex = userInfo.indexOf(':');
            if (colonIndex >= 0) {
                String username = decode(userInfo.substring(0, colonIndex));
                String password = decode(userInfo.substring(colonIndex + 1));
                if (!username.isEmpty()) {
                    standaloneConfig.setUsername(username);
                }
                if (!password.isEmpty()) {
                    standaloneConfig.setPassword(RedisPassword.of(password));
                }
            } else {
                standaloneConfig.setPassword(RedisPassword.of(decode(userInfo)));
            }
        }

        String path = uri.getPath();
        if (path != null && path.length() > 1) {
            String dbPart = path.substring(1);
            try {
                int database = Integer.parseInt(dbPart);
                if (database >= 0) {
                    standaloneConfig.setDatabase(database);
                }
            } catch (NumberFormatException ignored) {
                // Keep default database 0 if path is not a numeric index
            }
        }

        LettuceClientConfiguration.LettuceClientConfigurationBuilder clientBuilder =
                LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(10));
        LettuceClientConfiguration clientConfig = useSsl
                ? clientBuilder.useSsl().build()
                : clientBuilder.build();

        return new LettuceConnectionFactory(standaloneConfig, clientConfig);
    }

    @Bean
    public StringRedisTemplate stringRedisTemplate(RedisConnectionFactory connectionFactory) {
        return new StringRedisTemplate(connectionFactory);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
