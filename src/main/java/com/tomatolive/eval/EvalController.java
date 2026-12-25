package com.tomatolive.eval;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true")
@Tag(name = "Eval", description = "Automated evaluation test hooks (enabled when EVAL_ENABLED=true)")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    @PostMapping("/actors")
    @Operation(summary = "Seed riders, restaurants, and customers with JWTs and Redis GEO positions")
    public ResponseEntity<SeedActorsResponse> seedActors(@Valid @RequestBody SeedActorsRequest request) {
        return ResponseEntity.ok(evalService.seedActors(request));
    }
}
