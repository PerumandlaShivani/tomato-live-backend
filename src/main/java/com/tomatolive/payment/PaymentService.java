package com.tomatolive.payment;

import com.tomatolive.common.NotFoundException;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderChangedEvent;
import com.tomatolive.order.OrderRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

    private static final String PAYMENT_SUCCEEDED = "payment.succeeded";

    private final PaymentEventRepository paymentEventRepository;
    private final OrderRepository orderRepository;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public PaymentService(
            PaymentEventRepository paymentEventRepository,
            OrderRepository orderRepository,
            TransactionTemplate transactionTemplate,
            ApplicationEventPublisher eventPublisher
    ) {
        this.paymentEventRepository = paymentEventRepository;
        this.orderRepository = orderRepository;
        this.transactionTemplate = transactionTemplate;
        this.eventPublisher = eventPublisher;
    }

    public PaymentWebhookResponse processWebhookEvent(PaymentWebhookRequest request) {
        String eventId = request.id();
        String orderId = request.data().orderId();

        if (paymentEventRepository.existsById(eventId)) {
            return new PaymentWebhookResponse("already_processed", eventId, orderId, null);
        }

        try {
            return transactionTemplate.execute(status -> {
                PaymentEvent event = new PaymentEvent(
                        eventId,
                        request.type(),
                        orderId,
                        request.data().amount()
                );

                if (PAYMENT_SUCCEEDED.equals(request.type())) {
                    Order order = orderRepository.findById(orderId)
                            .orElseThrow(() -> new NotFoundException("Order not found: " + orderId));
                    order.markPaymentSucceeded(eventId);
                    Order savedOrder = orderRepository.saveAndFlush(order);
                    paymentEventRepository.saveAndFlush(event);
                    eventPublisher.publishEvent(
                            OrderChangedEvent.from(savedOrder, OrderChangedEvent.TYPE_STATUS_UPDATED)
                    );
                    return new PaymentWebhookResponse(
                            "processed",
                            eventId,
                            savedOrder.getId(),
                            savedOrder.getStatus().name()
                    );
                }

                paymentEventRepository.saveAndFlush(event);
                return new PaymentWebhookResponse("ignored", eventId, orderId, null);
            });
        } catch (DataIntegrityViolationException ex) {
            // Concurrent delivery of the same webhook event ID
            return new PaymentWebhookResponse("already_processed", eventId, orderId, null);
        }
    }
}
