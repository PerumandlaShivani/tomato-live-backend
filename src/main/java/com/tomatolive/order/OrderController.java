package com.tomatolive.order;

import com.tomatolive.security.ActorPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Order placement, retrieval, and state machine transitions")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(
            summary = "Create an order (idempotent via Idempotency-Key)",
            responses = @ApiResponse(
                    responseCode = "201",
                    description = "Order created (or replayed from idempotency store)",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = OrderResponse.class)
                    )
            )
    )
    public ResponseEntity<String> createOrder(
            @AuthenticationPrincipal ActorPrincipal principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request
    ) {
        String responseJson = orderService.createOrderIdempotent(principal, idempotencyKey, request);
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(responseJson);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Fetch an order by ID")
    public ResponseEntity<OrderResponse> getOrder(
            @AuthenticationPrincipal ActorPrincipal principal,
            @PathVariable String id
    ) {
        return ResponseEntity.ok(orderService.getOrder(principal, id));
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Transition order status according to the state machine")
    public ResponseEntity<OrderResponse> updateOrderStatus(
            @AuthenticationPrincipal ActorPrincipal principal,
            @PathVariable String id,
            @Valid @RequestBody OrderStatusUpdateRequest request
    ) {
        return ResponseEntity.ok(orderService.updateStatus(principal, id, request));
    }
}
