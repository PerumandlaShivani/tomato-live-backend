package com.tomatolive.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SupportAskRequest(
        @JsonProperty("order_id")
        @NotBlank(message = "order_id is required")
        String orderId,

        @NotBlank(message = "question is required")
        @Size(max = 2000, message = "question must be at most 2000 characters")
        String question
) {
}
