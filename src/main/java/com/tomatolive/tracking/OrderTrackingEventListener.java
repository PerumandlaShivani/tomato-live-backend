package com.tomatolive.tracking;

import com.tomatolive.order.OrderChangedEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class OrderTrackingEventListener {

    private final OrderTrackingService orderTrackingService;

    public OrderTrackingEventListener(OrderTrackingService orderTrackingService) {
        this.orderTrackingService = orderTrackingService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderChanged(OrderChangedEvent event) {
        orderTrackingService.publishOrderChanged(event);
    }
}
