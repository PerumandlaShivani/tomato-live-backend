package com.tomatolive.support;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.tomatolive.common.ForbiddenException;
import com.tomatolive.security.ActorPrincipal;
import com.tomatolive.security.Role;
import com.tomatolive.support.GroundedOrderFacts.DelayClassification;
import com.tomatolive.support.GroundedOrderFacts.DispatchOffersSummary;
import com.tomatolive.support.GroundedOrderFacts.LiveEta;
import com.tomatolive.support.GroundedOrderFacts.OrderDetails;
import com.tomatolive.support.GroundedOrderFacts.RiderDetailsAndLocation;
import com.tomatolive.support.OpenAiSupportClient.OpenAiAnswer;
import org.springframework.stereotype.Service;

@Service
public class SupportService {

    public static final String MODE_OPENAI = "openai_tool_calling";
    public static final String MODE_DETERMINISTIC = "deterministic_fallback";

    private final SupportToolService toolService;
    private final OpenAiSupportClient openAiSupportClient;

    public SupportService(SupportToolService toolService, OpenAiSupportClient openAiSupportClient) {
        this.toolService = toolService;
        this.openAiSupportClient = openAiSupportClient;
    }

    public SupportAskResponse ask(ActorPrincipal principal, SupportAskRequest request) {
        assertAllowedRole(principal);

        String orderId = request.orderId().trim();
        String question = request.question().trim();

        GroundedOrderFacts facts = toolService.collectAllFacts(orderId);
        assertCanAccessOrder(principal, facts);

        Instant now = Instant.now();
        DelayClassification delay = toolService.classifyDelay(facts, now);

        if (openAiSupportClient.isConfigured()) {
            Optional<OpenAiAnswer> aiAnswer = openAiSupportClient.ask(orderId, question, delay);
            if (aiAnswer.isPresent()) {
                List<String> usedTools = aiAnswer.get().toolsUsed().isEmpty()
                        ? SupportToolService.ALL_TOOL_NAMES
                        : aiAnswer.get().toolsUsed();
                return new SupportAskResponse(
                        orderId,
                        facts.order().status(),
                        aiAnswer.get().content(),
                        delay.reason(),
                        delay.explanation(),
                        MODE_OPENAI,
                        usedTools,
                        facts,
                        now
                );
            }
        }

        String fallbackAnswer = buildDeterministicAnswer(question, facts, delay);
        return new SupportAskResponse(
                orderId,
                facts.order().status(),
                fallbackAnswer,
                delay.reason(),
                delay.explanation(),
                MODE_DETERMINISTIC,
                SupportToolService.ALL_TOOL_NAMES,
                facts,
                now
        );
    }

    private String buildDeterministicAnswer(
            String question,
            GroundedOrderFacts facts,
            DelayClassification delay
    ) {
        OrderDetails order = facts.order();
        DispatchOffersSummary offers = facts.offers();
        RiderDetailsAndLocation rider = facts.rider();
        LiveEta eta = facts.eta();
        String q = question.toLowerCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder();
        sb.append("Order ").append(order.orderId())
                .append(" is currently ").append(order.status())
                .append(" (delay classification: ").append(delay.reason()).append("). ");

        boolean addedPayment = false;
        boolean addedRider = false;
        boolean addedEta = false;
        boolean addedOffers = false;
        boolean addedDelay = false;

        if (mentionsAny(q, "eta", "when", "long", "time", "arrive")) {
            appendEtaSentence(sb, eta);
            addedEta = true;
        } else if (mentionsAny(q, "rider", "driver", "courier", "who", "location", "where")) {
            appendRiderSentence(sb, rider);
            addedRider = true;
        } else if (mentionsAny(q, "offer", "dispatch", "timeout", "expired", "rejected")) {
            appendOffersSentence(sb, offers);
            addedOffers = true;
        } else if (mentionsAny(q, "pay", "payment", "paid", "total", "price")) {
            appendPaymentSentence(sb, order);
            addedPayment = true;
        } else if (mentionsAny(q, "delay", "late", "slow", "why", "stuck")) {
            sb.append("Ops assessment (").append(delay.reason()).append("): ")
                    .append(delay.explanation()).append(' ');
            addedDelay = true;
        }

        if (!addedPayment) {
            appendPaymentSentence(sb, order);
        }
        if (!addedRider) {
            appendRiderSentence(sb, rider);
        }
        if (!addedEta) {
            appendEtaSentence(sb, eta);
        }
        if (!addedOffers) {
            appendOffersSentence(sb, offers);
        }
        sb.append("Timestamps: created_at=").append(order.createdAt());
        if (order.paidAt() != null) {
            sb.append(", paid_at=").append(order.paidAt());
        }
        sb.append(", updated_at=").append(order.updatedAt()).append(". ");
        if (!addedDelay) {
            sb.append("Ops assessment (").append(delay.reason()).append("): ").append(delay.explanation());
        }

        return sb.toString().trim();
    }

    private static void appendPaymentSentence(StringBuilder sb, OrderDetails order) {
        sb.append("Payment: ").append(order.paymentSucceeded() ? "succeeded" : "pending/unpaid")
                .append(", total=").append(order.total()).append(". ");
    }

    private static void appendRiderSentence(StringBuilder sb, RiderDetailsAndLocation rider) {
        if (!rider.assigned()) {
            sb.append("Rider: unassigned. ");
            return;
        }
        sb.append("Rider: ").append(rider.riderId());
        if (rider.displayName() != null && !rider.displayName().isBlank()) {
            sb.append(" (").append(rider.displayName()).append(')');
        }
        if (rider.capacity() != null) {
            sb.append(", capacity=").append(rider.capacity());
        }
        if (rider.online() != null) {
            sb.append(", online=").append(rider.online());
        }
        if (rider.locationAvailable()) {
            sb.append(", location=(")
                    .append(rider.riderLat()).append(", ")
                    .append(rider.riderLng()).append(')');
        } else {
            sb.append(", location=unavailable");
        }
        sb.append(". ");
    }

    private static void appendEtaSentence(StringBuilder sb, LiveEta eta) {
        if (eta.available() && eta.etaSeconds() != null) {
            sb.append("Live ETA: ").append(SupportToolService.formatDuration(eta.etaSeconds()))
                    .append(" (").append(eta.etaSeconds()).append("s");
            if (eta.distanceKm() != null) {
                sb.append(", ").append(eta.distanceKm()).append(" km");
            }
            sb.append("). ");
        } else {
            sb.append("Live ETA: unavailable (").append(eta.note()).append(") ");
        }
    }

    private static void appendOffersSentence(StringBuilder sb, DispatchOffersSummary offers) {
        sb.append("Dispatch offers: total=").append(offers.totalOffers())
                .append(" (pending=").append(offers.pendingOffers())
                .append(", accepted=").append(offers.acceptedOffers())
                .append(", rejected=").append(offers.rejectedOffers())
                .append(", expired=").append(offers.expiredOffers())
                .append("). ");
    }

    private static boolean mentionsAny(String text, String... keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static void assertAllowedRole(ActorPrincipal principal) {
        if (principal == null || principal.role() == null) {
            throw new ForbiddenException("Authenticated actor role is required");
        }
        switch (principal.role()) {
            case CUSTOMER, RIDER, RESTAURANT, ADMIN -> {
            }
        }
    }

    private static void assertCanAccessOrder(ActorPrincipal principal, GroundedOrderFacts facts) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        String actorId = principal.actorId();
        OrderDetails order = facts.order();
        if (actorId.equals(order.customerId())
                || actorId.equals(order.restaurantId())
                || actorId.equals(order.riderId())) {
            return;
        }
        if (principal.role() == Role.RIDER) {
            boolean wasOffered = facts.offers().offers().stream()
                    .anyMatch(offer -> actorId.equals(offer.riderId()));
            if (wasOffered) {
                return;
            }
        }
        throw new ForbiddenException("You do not have access to support details for this order");
    }
}
