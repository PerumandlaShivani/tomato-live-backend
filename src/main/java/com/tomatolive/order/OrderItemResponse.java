package com.tomatolive.order;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonProperty;

public record OrderItemResponse(
        String name,
        int quantity,
        @JsonProperty("unit_price")
        BigDecimal unitPrice
) {
    public static OrderItemResponse from(OrderItem item) {
        return new OrderItemResponse(item.getName(), item.getQuantity(), item.getUnitPrice());
    }
}
