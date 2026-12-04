package com.jarvis.automation.task;

import java.net.URI;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnBean({Executions.class, TaskExecutionController.WorkerCaller.class})
@RequestMapping(TaskExecutionController.BASE)
final class TaskExecutionController {
    static final String BASE = "/api/v1/execution-attempts";
    static final String CLAIM_SCOPE = "task.execution.claim";

    private final Executions executions;
    private final WorkerCaller caller;

    TaskExecutionController(Executions executions, WorkerCaller caller) {
        this.executions = executions;
        this.caller = caller;
    }

    /** The security connector installs this principal only after direct peer trust and scope validation. */
    record VerifiedWorker(UUID id, String scope, UUID attempt, Instant expiresAt) implements Principal {
        @Override public String getName() { return id.toString(); }
    }

    @FunctionalInterface
    interface WorkerCaller {
        UUID verify(HttpServletRequest request, String scope, UUID attempt);
    }

    static WorkerCaller verifiedWorker(Clock clock) {
        return (request, scope, resource) -> request.isSecure()
                && request.getUserPrincipal() instanceof VerifiedWorker worker
                && scope.equals(worker.scope()) && resource.equals(worker.attempt())
                && worker.expiresAt() != null && clock.instant().isBefore(worker.expiresAt())
                ? worker.id() : null;
    }

    @PostMapping("/{attemptId}/claims")
    ResponseEntity<?> claim(HttpServletRequest request, @PathVariable("attemptId") String rawAttempt) {
        var requestId = UUID.randomUUID();
        ResponseEntity<?> result;
        try {
            var attempt = uuid(rawAttempt);
            var worker = caller.verify(request, CLAIM_SCOPE, attempt);
            if (worker == null) throw new HttpFailure(401, "AUTHENTICATION_REQUIRED");
            var receipt = executions.claim(attempt, worker);
            if (receipt == null) throw new HttpFailure(403, "EXECUTION_NOT_CLAIMABLE");
            result = ResponseEntity.ok(receipt);
        } catch (HttpFailure failure) {
            result = problem(failure.status, failure.code);
        } catch (Tasks.Failure failure) {
            result = switch (failure.error) {
                case DENIED -> problem(403, "ACCESS_DENIED");
                case NOT_FOUND -> problem(404, "RESOURCE_NOT_FOUND");
                case INVALID -> problem(422, "VALIDATION_FAILED");
                case CONFLICT -> problem(409, "CONFLICT");
                case STALE -> problem(412, "STALE_REVISION");
                case UNAVAILABLE -> problem(503, "SERVICE_UNAVAILABLE");
            };
        } catch (RuntimeException unavailable) {
            result = problem(503, "SERVICE_UNAVAILABLE");
        }
        return ResponseEntity.status(result.getStatusCode()).headers(result.getHeaders())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Request-Id", requestId.toString()).body(result.getBody());
    }

    private static UUID uuid(String value) {
        if (value == null || !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new HttpFailure(400, "INVALID_RESOURCE");
        }
        return UUID.fromString(value);
    }

    private static ResponseEntity<ProblemDetail> problem(int status, String code) {
        var detail = ProblemDetail.forStatus(status);
        detail.setType(URI.create("urn:jarvis:problem:" + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-')));
        detail.setDetail("The execution claim could not be completed.");
        detail.setProperty("code", code);
        var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (status == 401) response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return response.body(detail);
    }

    private static final class HttpFailure extends RuntimeException {
        final int status;
        final String code;
        HttpFailure(int status, String code) { this.status = status; this.code = code; }
    }
}
