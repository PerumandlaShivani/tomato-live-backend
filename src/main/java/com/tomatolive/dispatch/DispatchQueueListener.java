package com.tomatolive.dispatch;

import com.tomatolive.order.OrderChangedEvent;
import com.tomatolive.order.OrderStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class DispatchQueueListener {

    private final DispatchQueueService dispatchQueueService;

    public DispatchQueueListener(DispatchQueueService dispatchQueueService) {
        this.dispatchQueueService = dispatchQueueService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderChanged(OrderChangedEvent event) {
        if (event.status() == OrderStatus.READY && event.riderId() == null) {
            dispatchQueueService.enqueue(event.orderId());
        }
    }
}
