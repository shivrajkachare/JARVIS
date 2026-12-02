package com.jarvis.automation.task;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

final class DesktopEvents {
    static final String REQUESTS = "jarvis.app.desktop.execution-requests.v1";
    static final String RESULTS = "jarvis.app.desktop.execution-results.v1";
    static final String RESULT_GROUP = "jarvis.task-automation.desktop-results.v1";
    static final String REQUEST_TYPE = "desktop.execution-requested";
    static final String RESULT_TYPE = "desktop.execution-reported";

    enum Outcome { SUCCEEDED, FAILED, REFUSED, UNCERTAIN }

    record Request(UUID eventId, Instant occurredAt, UUID task, long revision, UUID attempt, UUID worker, UUID run) {
        Map<String, Object> envelope() {
            return Map.of("eventId", eventId, "eventType", REQUEST_TYPE, "schemaVersion", 1, "occurredAt", occurredAt.toString(),
                    "producer", "task-automation", "correlationId", run, "causationId", run, "aggregateId", task,
                    "payload", Map.of("attemptId", attempt, "targetWorkerId", worker, "taskRevision", revision));
        }
    }

    record Report(String eventId, String eventType, int schemaVersion, String producer, Instant occurredAt,
                  UUID correlationId, UUID causationId, UUID aggregateId, UUID attemptId, Outcome outcome, String code) {
        boolean valid() {
            return eventId != null && eventId.matches("[A-Za-z0-9_-]{1,128}") && RESULT_TYPE.equals(eventType) && schemaVersion == 1
                    && "desktop-automation".equals(producer) && occurredAt != null && correlationId != null
                    && causationId != null && aggregateId != null && attemptId != null && outcome != null
                    && switch (outcome) {
                        case SUCCEEDED -> "COMPLETED".equals(code);
                        case FAILED -> "CONFIRMED_FAILURE".equals(code);
                        case REFUSED -> "REFUSED".equals(code);
                        case UNCERTAIN -> "EXTERNAL_EFFECT_UNCONFIRMED".equals(code);
                    };
        }
    }

    private DesktopEvents() {}
}
