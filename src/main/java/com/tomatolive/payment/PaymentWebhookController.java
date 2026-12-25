package com.tomatolive.payment;

import java.io.IOException;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.BadRequestException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "Signed payment webhooks")
public class PaymentWebhookController {

    private final PaymentSignatureVerifier signatureVerifier;
    private final PaymentService paymentService;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public PaymentWebhookController(
            PaymentSignatureVerifier signatureVerifier,
            PaymentService paymentService,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        this.signatureVerifier = signatureVerifier;
        this.paymentService = paymentService;
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    @PostMapping(value = "/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(
            summary = "Receive HMAC-SHA256 signed payment webhook events",
            requestBody = @RequestBody(
                    required = true,
                    content = @Content(schema = @Schema(implementation = PaymentWebhookRequest.class))
            )
    )
    public ResponseEntity<PaymentWebhookResponse> handleWebhook(
            @RequestHeader(value = "X-Signature", required = false) String signatureHeader,
            HttpServletRequest servletRequest
    ) {
        byte[] bodyBytes = readRawBody(servletRequest);
        signatureVerifier.verify(signatureHeader, bodyBytes);

        PaymentWebhookRequest request = parseAndValidate(bodyBytes);
        PaymentWebhookResponse response = paymentService.processWebhookEvent(request);
        return ResponseEntity.ok(response);
    }

    private byte[] readRawBody(HttpServletRequest servletRequest) {
        try {
            byte[] bytes = servletRequest.getInputStream().readAllBytes();
            return bytes != null ? bytes : new byte[0];
        } catch (IOException ex) {
            throw new BadRequestException("INVALID_REQUEST_BODY", "Unable to read webhook request body");
        }
    }

    private PaymentWebhookRequest parseAndValidate(byte[] rawBody) {
        if (rawBody.length == 0) {
            throw new BadRequestException("INVALID_REQUEST_BODY", "Webhook request body must not be empty");
        }

        PaymentWebhookRequest request;
        try {
            request = objectMapper.readValue(rawBody, PaymentWebhookRequest.class);
        } catch (IOException ex) {
            throw new BadRequestException("INVALID_REQUEST_BODY", "Malformed webhook JSON payload");
        }

        Set<ConstraintViolation<PaymentWebhookRequest>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                    .collect(Collectors.joining("; "));
            throw new BadRequestException("VALIDATION_ERROR", message);
        }
        return request;
    }
}
