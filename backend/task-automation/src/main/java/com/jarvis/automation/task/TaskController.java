package com.jarvis.automation.task;

import java.net.URI;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;
import java.util.function.Function;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

import static com.jarvis.automation.task.Tasks.*;

@RestController
@ConditionalOnBean({Tasks.class, TaskController.Caller.class})
@RequestMapping(TaskController.BASE)
final class TaskController {
    static final String BASE = "/api/v1/tasks";

    interface Caller {
        UUID verify(HttpServletRequest request, String scope, UUID resource);
    }

    /** The accepted security chain must install this principal after trust, freshness and replay checks. */
    record Verified(UUID owner, String scope, UUID resource, Instant expiresAt) implements Principal {
        @Override public String getName() { return owner.toString(); }
    }

    static Caller verifiedPrincipal(Clock clock) {
        return (request, scope, resource) -> request.isSecure()
                && request.getUserPrincipal() instanceof Verified principal
                && scope.equals(principal.scope()) && resource.equals(principal.resource())
                && principal.expiresAt() != null && clock.instant().isBefore(principal.expiresAt())
                ? principal.owner() : null;
    }

    record CreateBody(String operation, UUID target, String parametersDigest, Instant expiresAt) {}
    record DecideBody(Decision decision, Instant approvalExpiresAt) {}
    record TaskView(UUID id, Revision revision, State state, Instant approvalExpiresAt) {
        TaskView(Task task) { this(task.id(), task.revision(), task.state(), task.approvalExpiresAt()); }
    }

    private final Tasks tasks;
    private final Caller caller;

    TaskController(Tasks tasks, Caller caller) {
        this.tasks = tasks;
        this.caller = caller;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> create(HttpServletRequest request, @RequestBody CreateBody body) {
        return collection(request, "task.create", owner -> {
            var receipt = tasks.submit(owner, key(request), new Create(
                    new Action(body.operation(), body.target(), body.parametersDigest()), body.expiresAt()));
            return ResponseEntity.created(URI.create(BASE + "/" + receipt.taskId())).body(receipt);
        });
    }

    @GetMapping
    ResponseEntity<?> list(HttpServletRequest request, @RequestParam(name = "after", required = false) String after,
                           @RequestParam(name = "limit", defaultValue = "25") String limit) {
        return collection(request, "task.list", owner -> {
            if (!limit.matches("[1-9][0-9]{0,2}")) throw new HttpFailure(400, "INVALID_LIMIT");
            return ResponseEntity.ok(tasks.list(owner, after == null ? null : uuid(after), Integer.parseInt(limit))
                    .stream().map(TaskView::new).toList());
        });
    }

    @GetMapping("/{id}")
    ResponseEntity<?> get(HttpServletRequest request, @PathVariable("id") String id) {
        return handle(request, "task.read", id, owner -> {
            var task = tasks.read(owner, uuid(id));
            return ResponseEntity.ok().eTag(Long.toString(task.revision().number())).body(new TaskView(task));
        });
    }

    @PostMapping(path = "/{id}/decision", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> decide(HttpServletRequest request, @PathVariable("id") String id, @RequestBody DecideBody body) {
        return handle(request, "task.decide", id, owner -> ResponseEntity.ok(tasks.submit(owner, key(request),
                new Decide(uuid(id), revision(request), body.decision(), body.approvalExpiresAt()))));
    }

    @PostMapping("/{id}/revocation")
    ResponseEntity<?> revoke(HttpServletRequest request, @PathVariable("id") String id) {
        return change(request, id, "task.revoke", Operation.REVOKE);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<?> cancel(HttpServletRequest request, @PathVariable("id") String id) {
        return change(request, id, "task.cancel", Operation.CANCEL);
    }

    private ResponseEntity<?> change(HttpServletRequest request, String id, String scope, Operation op) {
        return handle(request, scope, id, owner -> ResponseEntity.ok(tasks.submit(owner, key(request),
                new Transition(uuid(id), revision(request), op))));
    }

    private ResponseEntity<?> collection(HttpServletRequest request, String scope, Function<UUID, ResponseEntity<?>> call) {
        try {
            return handle(request, scope, header(request, "X-Delegation-Resource"), call);
        } catch (HttpFailure error) {
            return wrap(problem(error.status, error.getMessage()), UUID.randomUUID());
        }
    }

    private ResponseEntity<?> handle(HttpServletRequest request, String scope, String resource,
                                     Function<UUID, ResponseEntity<?>> call) {
        var requestId = UUID.randomUUID();
        ResponseEntity<?> outcome;
        try {
            var owner = caller.verify(request, scope, uuid(resource));
            if (owner == null) throw new HttpFailure(401, "AUTHENTICATION_REQUIRED");
            outcome = call.apply(owner);
        } catch (HttpFailure error) {
            outcome = problem(error.status, error.getMessage());
        } catch (Tasks.Failure error) {
            outcome = switch (error.error) {
                case DENIED -> problem(403, "ACCESS_DENIED");
                case NOT_FOUND -> problem(404, "RESOURCE_NOT_FOUND");
                case INVALID -> problem(422, "VALIDATION_FAILED");
                case CONFLICT -> problem(409, "CONFLICT");
                case STALE -> problem(412, "STALE_REVISION");
                case UNAVAILABLE -> problem(503, "SERVICE_UNAVAILABLE");
            };
        } catch (RuntimeException unavailable) {
            outcome = problem(503, "SERVICE_UNAVAILABLE");
        }
        return wrap(outcome, requestId);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        return wrap(problem(400, "INVALID_BODY"), UUID.randomUUID());
    }

    private static ResponseEntity<?> wrap(ResponseEntity<?> result, UUID requestId) {
        var correlation = UUID.randomUUID();
        if (result.getBody() instanceof ProblemDetail detail) {
            detail.setInstance(URI.create("urn:uuid:" + requestId));
            detail.setProperty("requestId", requestId);
        }
        return ResponseEntity.status(result.getStatusCode()).headers(result.getHeaders())
                .header("X-Request-Id", requestId.toString()).header("X-Correlation-Id", correlation.toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(result.getBody());
    }

    private static ResponseEntity<?> problem(int status, String code) {
        var detail = ProblemDetail.forStatus(status);
        detail.setType(URI.create("urn:jarvis:problem:" + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-')));
        detail.setDetail("The task request could not be completed.");
        detail.setProperty("code", code);
        var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (status == 401) response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return response.body(detail);
    }

    private static String key(HttpServletRequest request) {
        return header(request, "Idempotency-Key");
    }

    private static long revision(HttpServletRequest request) {
        var value = header(request, HttpHeaders.IF_MATCH);
        if (value == null) throw new HttpFailure(428, "PRECONDITION_REQUIRED");
        if (!value.matches("\"[1-9][0-9]{0,18}\"")) throw new HttpFailure(400, "INVALID_PRECONDITION");
        try {
            return Long.parseLong(value.substring(1, value.length() - 1));
        } catch (NumberFormatException overflow) {
            throw new HttpFailure(400, "INVALID_PRECONDITION");
        }
    }

    private static String header(HttpServletRequest request, String name) {
        var values = Collections.list(request.getHeaders(name));
        if (values.size() > 1) throw new HttpFailure(400, "AMBIGUOUS_HEADER");
        return values.isEmpty() ? null : values.getFirst();
    }

    private static UUID uuid(String value) {
        if (value == null || !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new HttpFailure(400, "INVALID_RESOURCE");
        }
        return UUID.fromString(value);
    }

    private static final class HttpFailure extends RuntimeException {
        final int status;
        HttpFailure(int status, String code) {
            super(code);
            this.status = status;
        }
    }
}
