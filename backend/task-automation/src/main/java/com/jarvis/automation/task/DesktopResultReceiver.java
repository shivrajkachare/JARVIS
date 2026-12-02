package com.jarvis.automation.task;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The accepted transport adapter supplies worker attribution and advances offsets only after a durable disposition. */
final class DesktopResultReceiver {
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final Executions executions;

    DesktopResultReceiver(Executions executions) {
        this.executions = Objects.requireNonNull(executions);
    }

    Executions.Result receive(String topic, UUID worker, UUID key, byte[] body) {
        if (!DesktopEvents.RESULTS.equals(topic) || body == null || body.length == 0 || body.length > 16384) {
            return Executions.Result.REJECTED;
        }
        DesktopEvents.Report report;
        try {
            var root = JSON.readTree(body);
            var payload = root.path("payload");
            if (!root.isObject() || !payload.isObject()
                    || !root.path("schemaVersion").isIntegralNumber() || !"1".equals(root.path("schemaVersion").asString())) {
                return Executions.Result.REJECTED;
            }
            report = new DesktopEvents.Report(value(root, "eventId"), value(root, "eventType"), 1,
                    value(root, "producer"), timestamp(root), id(root, "correlationId"),
                    id(root, "causationId"), id(root, "aggregateId"), id(payload, "attemptId"),
                    DesktopEvents.Outcome.valueOf(value(payload, "outcome")), value(payload, "code"));
        } catch (RuntimeException malformed) {
            return Executions.Result.REJECTED;
        }
        return executions.report(worker, key, report);
    }

    private static String value(JsonNode node, String key) {
        var value = node.path(key);
        if (!value.isString()) throw new IllegalArgumentException();
        return value.asString();
    }

    private static Instant timestamp(JsonNode root) {
        var value = value(root, "occurredAt");
        if (!value.endsWith("Z")) throw new IllegalArgumentException();
        return Instant.parse(value);
    }

    private static UUID id(JsonNode node, String key) {
        var input = value(node, key);
        var parsed = UUID.fromString(input);
        if (!parsed.toString().equals(input)) throw new IllegalArgumentException();
        return parsed;
    }
}
