package com.jarvis.conversation;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {
    @GetMapping({"/health/live", "/api/v1/health"})
    ResponseEntity<Map<String, String>> live() {
        return health(HttpStatus.OK, "UP");
    }

    @GetMapping("/health/ready")
    ResponseEntity<Map<String, String>> ready() {
        return health(HttpStatus.SERVICE_UNAVAILABLE, "NOT_READY");
    }

    private ResponseEntity<Map<String, String>> health(HttpStatus status, String state) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .header("X-Request-Id", UUID.randomUUID().toString())
                .body(Map.of("status", state));
    }
}
