package com.tomatolive.common;

import java.time.Instant;

public record ErrorResponse(ErrorBody error) {

    public static ErrorResponse of(String code, String message) {
        return new ErrorResponse(new ErrorBody(code, message, Instant.now()));
    }

    public record ErrorBody(String code, String message, Instant timestamp) {
    }
}
