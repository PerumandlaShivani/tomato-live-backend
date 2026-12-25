package com.tomatolive.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RiderOfferItemDto(
        @JsonProperty("offer_id")
        String offerId,

        @JsonProperty("order_id")
        String orderId
) {
}
