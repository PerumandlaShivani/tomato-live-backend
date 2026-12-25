package com.tomatolive.dispatch;

import java.util.Optional;
import java.util.Set;

import com.tomatolive.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class DispatchQueueService {

    private static final Logger log = LoggerFactory.getLogger(DispatchQueueService.class);
    private static final String DEFAULT_RETRY_KEY = "dispatch:retry";
    private static final long MAX_RETRY_BATCH = 50L;

    private final StringRedisTemplate redisTemplate;
    private final String queueKey;
    private final String retryKey;
    private final long retryDelayMs;

    public DispatchQueueService(StringRedisTemplate redisTemplate, AppProperties appProperties) {
        this.redisTemplate = redisTemplate;
        AppProperties.Dispatch dispatchProps = appProperties.dispatch();
        this.queueKey = dispatchProps != null ? dispatchProps.resolvedQueueKey() : "dispatch:queue";
        this.retryKey = this.queueKey.equals("dispatch:queue") ? DEFAULT_RETRY_KEY : this.queueKey + ":retry";
        this.retryDelayMs = dispatchProps != null ? dispatchProps.resolvedRetryDelayMs() : 5000L;
    }

    public void enqueue(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return;
        }
        try {
            redisTemplate.opsForList().rightPush(queueKey, orderId);
            log.debug("Enqueued order {} onto {}", orderId, queueKey);
        } catch (Exception ex) {
            log.error("Failed to enqueue order {} onto {}: {}", orderId, queueKey, ex.getMessage());
        }
    }

    public Optional<String> dequeue() {
        String orderId = redisTemplate.opsForList().leftPop(queueKey);
        return Optional.ofNullable(orderId);
    }

    public void scheduleRetry(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return;
        }
        try {
            double score = System.currentTimeMillis() + retryDelayMs;
            redisTemplate.opsForZSet().add(retryKey, orderId, score);
            log.debug("Scheduled dispatch retry for order {} in {}ms", orderId, retryDelayMs);
        } catch (Exception ex) {
            log.warn("Failed to schedule retry for order {}: {}", orderId, ex.getMessage());
        }
    }

    public void promoteDueRetries() {
        double nowMs = System.currentTimeMillis();
        Set<String> due = redisTemplate.opsForZSet().rangeByScore(retryKey, 0, nowMs, 0, MAX_RETRY_BATCH);
        if (due == null || due.isEmpty()) {
            return;
        }
        for (String orderId : due) {
            Long removed = redisTemplate.opsForZSet().remove(retryKey, orderId);
            if (removed != null && removed > 0) {
                enqueue(orderId);
            }
        }
    }
}
