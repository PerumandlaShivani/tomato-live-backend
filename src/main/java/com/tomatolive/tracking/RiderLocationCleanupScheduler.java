package com.tomatolive.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RiderLocationCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(RiderLocationCleanupScheduler.class);

    private final RiderLocationService riderLocationService;

    public RiderLocationCleanupScheduler(RiderLocationService riderLocationService) {
        this.riderLocationService = riderLocationService;
    }

    @Scheduled(fixedDelay = 30000L)
    public void cleanupExpiredRiders() {
        try {
            riderLocationService.evictOfflineRiders();
        } catch (Exception ex) {
            log.warn("Failed to evict offline riders from Redis GEO: {}", ex.getMessage());
        }
    }
}
