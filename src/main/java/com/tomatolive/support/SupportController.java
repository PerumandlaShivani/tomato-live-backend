package com.tomatolive.support;

import com.tomatolive.security.ActorPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
@Tag(name = "Support", description = "Grounded AI order support and ops delay classification")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/ask")
    @Operation(summary = "Ask a grounded question about an order using real DB/Redis state (OpenAI tool-calling or deterministic fallback)")
    public ResponseEntity<SupportAskResponse> ask(
            @AuthenticationPrincipal ActorPrincipal principal,
            @Valid @RequestBody SupportAskRequest request
    ) {
        return ResponseEntity.ok(supportService.ask(principal, request));
    }
}
