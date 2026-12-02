package com.jarvis.conversation.domain;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static com.jarvis.conversation.domain.Conversations.*;
import com.jarvis.conversation.domain.Conversations.Error;

/** Offline ingress. The default application supplies none of its collaborators. */
@RestController
@ConditionalOnBean({Conversations.class, ConversationController.VerifiedCaller.class, PageTokens.class})
@RequestMapping(ConversationController.BASE)
final class ConversationController {
    static final String BASE = "/api/v1/conversations";
    private static final int MAX_BODY = 100_000;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    @FunctionalInterface
    interface VerifiedCaller {
        // Resolve a one-use, route/resource-scoped assertion with connector-verified peer evidence.
        Actor resolve(HttpServletRequest request, String operation, UUID resource);
    }

    record ConversationView(UUID id, Status status, long revision, Instant createdAt, Instant updatedAt) {
        ConversationView(Conversation row) {
            this(row.id(), row.status(), row.revision(), row.createdAt(), row.updatedAt());
        }
    }

    record MessageView(UUID id, long position, Role role, String text, Instant createdAt) {
        MessageView(Message row) { this(row.id(), row.position(), row.role(), row.text(), row.createdAt()); }
        @Override public String toString() { return "Message view [redacted]"; }
    }

    record CollectionView<T>(List<T> items, String nextCursor) {}

    private final Conversations conversations;
    private final VerifiedCaller callers;
    private final PageTokens tokens;
    private final java.util.Optional<AiGeneration> generation;
    record TurnView(MessageView user, String generationState, MessageView reply) {}

    ConversationController(Conversations conversations, VerifiedCaller callers, PageTokens tokens) {
        this(conversations, callers, tokens, java.util.Optional.empty());
    }

    @org.springframework.beans.factory.annotation.Autowired
    ConversationController(Conversations conversations, VerifiedCaller callers, PageTokens tokens,
                           java.util.Optional<AiGeneration> generation) {
        this.conversations = conversations;
        this.callers = callers;
        this.tokens = tokens;
        this.generation = generation;
    }

    @PostMapping
    ResponseEntity<?> create(HttpServletRequest request) {
        return handle(request, "conversation.create", ConversationController::delegationResource, call -> {
            noBody(request);
            var row = conversations.create(call.actor(), key(request));
            return ResponseEntity.created(URI.create(BASE + "/" + row.id()))
                    .eTag(etag(row.revision())).body(new ConversationView(row));
        });
    }

    @GetMapping("/{id}")
    ResponseEntity<?> get(HttpServletRequest request, @PathVariable("id") String id) {
        return handle(request, "conversation.read", ignored -> uuid(id), call -> {
            var row = conversations.get(call.actor(), uuid(id));
            return ResponseEntity.ok().eTag(etag(row.revision())).body(new ConversationView(row));
        });
    }

    @GetMapping
    ResponseEntity<?> list(HttpServletRequest request) {
        return handle(request, "conversation.list", ConversationController::delegationResource, call -> {
            int limit = limit(request);
            String scope = call.scope("list");
            String cursor = cursor(request, scope);
            var rows = conversations.list(call.actor(), cursor == null ? null : uuid(cursor), limit);
            var page = rows.subList(0, Math.min(rows.size(), limit));
            String next = rows.size() > limit ? tokens.encode(scope, page.getLast().id().toString()) : null;
            return ResponseEntity.ok(new CollectionView<>(page.stream().map(ConversationView::new).toList(), next));
        });
    }

    @DeleteMapping("/{id}")
    ResponseEntity<?> delete(HttpServletRequest request, @PathVariable("id") String id) {
        return handle(request, "conversation.delete", ignored -> uuid(id), call -> {
            noBody(request);
            String match = header(request, "If-Match");
            if (match == null) {
                throw new HttpFailure(428, "PRECONDITION_REQUIRED");
            }
            if (!match.matches("\"[1-9][0-9]{0,15}\"")) {
                throw new HttpFailure(400, "INVALID_PRECONDITION");
            }
            conversations.delete(call.actor(), uuid(id), Long.parseLong(match.substring(1, match.length() - 1)),
                    key(request), call.correlation());
            return ResponseEntity.noContent().build();
        });
    }

    @PostMapping("/{id}/messages")
    ResponseEntity<?> append(HttpServletRequest request, @PathVariable("id") String id) {
        return handle(request, "message.create", ignored -> uuid(id), call -> {
            var preference = header(request, "Prefer");
            var row = conversations.append(call.actor(), uuid(id), Role.USER, text(request), key(request));
            var created = ResponseEntity.created(URI.create(BASE + "/" + row.conversation() + "/messages/" + row.position()));
            if (!"respond-with-generation".equals(preference)) return created.body(new MessageView(row));
            return created.header("Preference-Applied", "respond-with-generation").body(generateTurn(call.actor(), row));
        });
    }

    private TurnView generateTurn(Actor actor, Message row) {
        String state = "failed";
        if (generation.isPresent()) {
            try {
                // The committed user message ID is the stable outbound execution and correlation ID.
                var reply = generation.orElseThrow().generate(actor, row.conversation(), row.id(), row.position(), row.id());
                return new TurnView(new MessageView(row), "completed", new MessageView(reply));
            } catch (AiGeneration.Failure failure) {
                state = switch (failure.code) {
                    case UPSTREAM_PENDING -> "pending";
                    case UPSTREAM_DENIED, NOT_DELIVERED -> "failed";
                    default -> "uncertain";
                };
            } catch (Failure failure) {
                // A completed reply may have committed even when the commit acknowledgement was lost.
                state = failure.code == Error.UNAVAILABLE ? "uncertain" : "failed";
            }
        }
        // Never return a captured message snapshot after deletion or revocation.
        var visible = conversations.message(actor, row.conversation(), row.position());
        return new TurnView(new MessageView(visible), state, null);
    }

    @GetMapping("/{id}/messages/{position}")
    ResponseEntity<?> message(HttpServletRequest request, @PathVariable("id") String id,
                              @PathVariable("position") String position) {
        return handle(request, "message.read", ignored -> uuid(id), call -> {
            if (!position.matches("[1-9][0-9]{0,15}")) {
                throw new HttpFailure(400, "INVALID_IDENTIFIER");
            }
            return ResponseEntity.ok(new MessageView(conversations.message(call.actor(), uuid(id),
                    Long.parseLong(position))));
        });
    }

    @GetMapping("/{id}/messages")
    ResponseEntity<?> history(HttpServletRequest request, @PathVariable("id") String id) {
        return handle(request, "message.list", ignored -> uuid(id), call -> {
            UUID target = uuid(id);
            String scope = call.scope("history/" + target);
            String cursor = cursor(request, scope);
            Cursor from = null;
            if (cursor != null) {
                var parts = cursor.split("/");
                from = new Cursor(call.actor().subject(), target, Long.parseLong(parts[0]), Long.parseLong(parts[1]));
            }
            var page = conversations.history(call.actor(), target, limit(request), from);
            var next = page.next();
            return ResponseEntity.ok(new CollectionView<>(page.messages().stream().map(MessageView::new).toList(),
                    next == null ? null : tokens.encode(scope, next.after() + "/" + next.through())));
        });
    }

    private record Call(Actor actor, UUID correlation) {
        String scope(String operation) { return actor.subject() + "/" + actor.caller() + "/" + operation; }
    }

    private ResponseEntity<?> handle(HttpServletRequest request, String operation,
                                     Function<HttpServletRequest, UUID> resource,
                                     Function<Call, ResponseEntity<?>> handler) {
        String requestId = UUID.randomUUID().toString();
        UUID correlation = UUID.randomUUID();
        ResponseEntity<?> result;
        try {
            var proposed = Collections.list(request.getHeaders("X-Correlation-Id"));
            if (proposed.size() == 1 && isUuid(proposed.getFirst())) {
                correlation = UUID.fromString(proposed.getFirst());
            }
            var actor = callers.resolve(request, operation, resource.apply(request));
            if (actor == null) {
                throw new HttpFailure(401, "AUTHENTICATION_REQUIRED");
            }
            result = handler.apply(new Call(actor, correlation));
        } catch (HttpFailure failure) {
            result = problem(failure.status, failure.getMessage(), requestId);
        } catch (Failure failure) {
            result = switch (failure.code) {
                case INVALID -> problem(422, "VALIDATION_FAILED", requestId);
                case DENIED -> problem(403, "ACCESS_DENIED", requestId);
                case NOT_FOUND -> problem(404, "RESOURCE_NOT_FOUND", requestId);
                case CONFLICT -> problem(409, "CONFLICT", requestId);
                case STALE -> problem(412, "STALE_REVISION", requestId);
                case UNAVAILABLE -> problem(503, "SERVICE_UNAVAILABLE", requestId);
            };
        } catch (RuntimeException failure) {
            result = problem(500, "INTERNAL_ERROR", requestId);
        }
        return ResponseEntity.status(result.getStatusCode()).headers(result.getHeaders())
                .header("X-Request-Id", requestId).header("X-Correlation-Id", correlation.toString())
                .header("Cache-Control", "no-store").body(result.getBody());
    }

    private static ResponseEntity<?> problem(int status, String code, String requestId) {
        var detail = ProblemDetail.forStatus(status);
        detail.setType(URI.create("urn:jarvis:problem:" + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-')));
        detail.setInstance(URI.create("urn:uuid:" + requestId));
        detail.setDetail("The conversation request could not be completed.");
        detail.setProperty("code", code);
        detail.setProperty("requestId", requestId);
        var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (status == 401) {
            response.header("WWW-Authenticate", "Bearer");
        }
        return response.body(detail);
    }

    private static String header(HttpServletRequest request, String name) {
        var values = Collections.list(request.getHeaders(name));
        if (values.size() > 1) {
            throw new HttpFailure(400, "AMBIGUOUS_HEADER");
        }
        return values.isEmpty() ? null : values.getFirst();
    }

    private static String key(HttpServletRequest request) {
        String value = header(request, "Idempotency-Key");
        if (value == null) {
            throw new HttpFailure(400, "IDEMPOTENCY_KEY_REQUIRED");
        }
        return value;
    }

    /** Collection operations use a BFF-generated per-request UUID, bound into the signed assertion. */
    private static UUID delegationResource(HttpServletRequest request) {
        String value = header(request, "X-Delegation-Resource");
        if (value == null || !isUuid(value) || UUID.fromString(value).version() != 4) {
            throw new HttpFailure(400, "INVALID_DELEGATION_RESOURCE");
        }
        return UUID.fromString(value);
    }

    private static String etag(long revision) { return "\"" + revision + "\""; }

    private static boolean isUuid(String value) {
        return value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    private static UUID uuid(String value) {
        if (!isUuid(value)) {
            throw new HttpFailure(400, "INVALID_IDENTIFIER");
        }
        return UUID.fromString(value);
    }

    private static int limit(HttpServletRequest request) {
        String limit = parameter(request, "limit");
        if (limit == null) {
            return 25;
        }
        if (!limit.matches("[0-9]{1,3}")) {
            throw new Failure(Error.INVALID);
        }
        return Integer.parseInt(limit);
    }

    private String cursor(HttpServletRequest request, String scope) {
        String value = parameter(request, "cursor");
        return value == null ? null : tokens.decode(scope, value);
    }

    private static String parameter(HttpServletRequest request, String name) {
        var values = request.getParameterValues(name);
        if (values != null && values.length != 1) {
            throw new HttpFailure(400, "AMBIGUOUS_PARAMETER");
        }
        return values == null ? null : values[0];
    }

    private static byte[] body(HttpServletRequest request, int limit) {
        try {
            if (request.getContentLengthLong() > limit) {
                throw new HttpFailure(413, "BODY_TOO_LARGE");
            }
            var data = request.getInputStream().readNBytes(limit + 1);
            if (data.length > limit) {
                throw new HttpFailure(413, "BODY_TOO_LARGE");
            }
            return data;
        } catch (IOException failure) {
            throw new HttpFailure(400, "INVALID_BODY");
        }
    }

    private static void noBody(HttpServletRequest request) { body(request, 0); }

    private static String text(HttpServletRequest request) {
        try {
            String contentType = header(request, "Content-Type");
            var media = contentType == null ? null : MediaType.parseMediaType(contentType);
            if (media == null || !MediaType.APPLICATION_JSON.equalsTypeAndSubtype(media)
                    || (media.getCharset() != null && !StandardCharsets.UTF_8.equals(media.getCharset()))) {
                throw new HttpFailure(415, "UNSUPPORTED_MEDIA_TYPE");
            }
        } catch (IllegalArgumentException failure) {
            throw new HttpFailure(415, "UNSUPPORTED_MEDIA_TYPE");
        }
        var bytes = body(request, MAX_BODY);
        tools.jackson.databind.JsonNode value;
        try {
            value = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (tools.jackson.core.JacksonException | java.nio.charset.CharacterCodingException failure) {
            throw new HttpFailure(400, "INVALID_JSON");
        }
        if (value == null || value.isMissingNode()) {
            throw new HttpFailure(400, "INVALID_JSON");
        }
        if (!value.isObject() || value.size() != 1 || !value.path("text").isString()) {
            throw new Failure(Error.INVALID);
        }
        return value.path("text").asString();
    }

    private static final class HttpFailure extends RuntimeException {
        final int status;
        HttpFailure(int status, String code) {
            super(code);
            this.status = status;
        }
    }
}
