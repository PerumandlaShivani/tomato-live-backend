package com.tomatolive.dispatch;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
    private static final int MAX_ORDERS_PER_TICK = 20;

    private final DispatchQueueService dispatchQueueService;
    private final DispatchService dispatchService;

    public DispatchWorker(
            DispatchQueueService dispatchQueueService,
            DispatchService dispatchService
    ) {
        this.dispatchQueueService = dispatchQueueService;
        this.dispatchService = dispatchService;
    }

    @Scheduled(fixedDelayString = "${app.dispatch.worker-poll-interval-ms:500}")
    public void pollDispatchQueue() {
        try {
            dispatchQueueService.promoteDueRetries();

            for (int i = 0; i < MAX_ORDERS_PER_TICK; i++) {
                Optional<String> orderIdOpt = dispatchQueueService.dequeue();
                if (orderIdOpt.isEmpty()) {
                    break;
                }

                String orderId = orderIdOpt.get();
                try {
                    DispatchService.DispatchOutcome outcome = dispatchService.dispatchOrder(orderId);
                    if (outcome == DispatchService.DispatchOutcome.RETRY_LATER) {
                        dispatchQueueService.scheduleRetry(orderId);
                    }
                } catch (Exception ex) {
                    log.error("Error dispatching order {}: {}", orderId, ex.getMessage(), ex);
                    dispatchQueueService.scheduleRetry(orderId);
                }
            }
        } catch (Exception ex) {
            log.warn("Dispatch worker poll failed: {}", ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${app.dispatch.timeout-check-interval-ms:2000}")
    public void sweepExpiredOffers() {
        try {
            dispatchService.expireTimedOutOffers();
        } catch (Exception ex) {
            log.error("Error expiring timed-out delivery offers: {}", ex.getMessage(), ex);
        }
    }
}
