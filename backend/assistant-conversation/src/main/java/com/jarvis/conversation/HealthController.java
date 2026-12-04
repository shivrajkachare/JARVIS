package com.jarvis.conversation;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {
    private static final Logger LOG = LoggerFactory.getLogger(HealthController.class);
    private final HealthObservations observations = new HealthObservations();
    @GetMapping({"/health/live", "/api/v1/health"})
    ResponseEntity<Map<String, String>> live() {
        return health(HttpStatus.OK, "UP", HealthObservations.Check.LIVE);
    }

    @GetMapping("/health/ready")
    ResponseEntity<Map<String, String>> ready() {
        return health(HttpStatus.SERVICE_UNAVAILABLE, "NOT_READY", HealthObservations.Check.READY);
    }

    private ResponseEntity<Map<String, String>> health(HttpStatus status, String state, HealthObservations.Check check) {
        var observation = observations.record(check, System.nanoTime());
        if (observation.shouldLog()) {
            if (check == HealthObservations.Check.LIVE) LOG.info("{}", observation.json());
            else LOG.warn("{}", observation.json());
        }
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .header("X-Request-Id", observation.requestId().toString())
                .header("X-Correlation-Id", observation.correlationId().toString())
                .body(Map.of("status", state));
    }
}
