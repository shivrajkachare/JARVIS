package com.jarvis.conversation.domain;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.KeyGenerator;
import javax.net.ssl.SSLSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.jarvis.conversation.domain.ConversationController.BASE;
import static com.jarvis.conversation.domain.ConversationOutboxRelay.Result.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ConversationWorkflowTest {
    private record Verified(Conversations.Actor actor) implements Principal {
        @Override public String getName() { return actor.subject().toString(); }
    }

    private record Receipt(UUID conversationId, UUID messageId, long position, UUID correlation) {}
    private record Reply(int statusCode, byte[] body) implements HttpResponse<byte[]> {
        @Override public HttpHeaders headers() {
            return HttpHeaders.of(Map.of("Content-Type", List.of("application/json")), (key, value) -> true);
        }
        @Override public HttpRequest request() { throw new UnsupportedOperationException(); }
        @Override public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { throw new UnsupportedOperationException(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }

    private static final JsonMapper JSON = new JsonMapper();
    private static final UUID CORRELATION = UUID.randomUUID();
    private static final String TURN_KEY = "workflow-turn-request";
    private static final String USER_TEXT = "synthetic user turn";
    private final Verified owner = new Verified(new Conversations.Actor(UUID.randomUUID(), "nextjs-bff"));
    private final ConversationTest.Store persistence = new ConversationTest.Store();
    private final Conversations conversations = new Conversations(persistence,
            (actor, action, id) -> action != Conversations.Action.APPEND_ASSISTANT
                    || actor.caller().equals("assistant-conversation"), Clock.systemUTC());
    private final OutboxFixture outbox = new OutboxFixture(persistence::committedEvents);
    private final AtomicInteger deliveries = new AtomicInteger();
    private MockMvc mvc;
    private String location;

    @BeforeEach
    void createConversationThroughVerifiedIngress() throws Exception {
        mvc = MockMvcBuilders.standaloneSetup(new ConversationController(conversations,
                (request, operation, resource) -> request.getUserPrincipal() instanceof Verified caller ? caller.actor() : null,
                new PageTokens(KeyGenerator.getInstance("AES").generateKey()))).build();
        location = mvc.perform(post(BASE).principal(owner).header("X-Delegation-Resource", UUID.randomUUID())
                .header("Idempotency-Key", "workflow-create-request"))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
    }

    @Test
    void optedInHttpSubmissionPersistsBeforeGenerationAndReconcilesTheSameExecution() throws Exception {
        var ai = new AiGeneration(conversations, new AiGeneration.Authority() {
            @Override public String issue(AiGeneration.Scope scope, Duration remaining) {
                assertEquals(scope.messageId(), scope.correlationId());
                assertEquals(USER_TEXT, conversations.message(owner.actor(), scope.conversationId(), 1).text());
                return "fixture.scoped.grant";
            }
            @Override public boolean mayComplete(AiGeneration.Scope scope) { return true; }
        }, new AiHttpClient((http, handler) -> {
            var output = outbound(http);
            assertEquals(output.path("messageId").asString(), output.path("correlationId").asString());
            return deliveries.get() == 1
                    ? CompletableFuture.failedFuture(new HttpTimeoutException("synthetic timeout"))
                    : answer(output, "synthetic reply");
        }, URI.create("https://offline.invalid")), Duration.ofSeconds(5));
        mvc = MockMvcBuilders.standaloneSetup(new ConversationController(conversations,
                (request, operation, resource) -> request.getUserPrincipal() instanceof Verified caller
                        ? new Conversations.Actor(caller.actor().subject(), caller.actor().caller(),
                                new CallerAssertionVerifier.Assertion(UUID.randomUUID(), caller.actor().subject(),
                                        UUID.randomUUID(), resource, operation, "fixture-bff",
                                        java.time.Instant.now().plusSeconds(30))) : null,
                new PageTokens(KeyGenerator.getInstance("AES").generateKey()), Optional.of(ai))).build();
        var uncertain = generationSubmission();
        assertEquals("uncertain", uncertain.path("generationState").asString());
        assertTrue(uncertain.path("reply").isNull());
        assertEquals(1, deliveries.get());
        var completed = generationSubmission();
        assertEquals("completed", completed.path("generationState").asString());
        assertEquals("synthetic reply", completed.path("reply").path("text").asString());
        assertEquals(uncertain.path("user").path("id"), completed.path("user").path("id"));
        assertEquals(completed, generationSubmission());
        assertEquals(2, deliveries.get());
        assertEquals(2, history().size());
    }

    private JsonNode generationSubmission() throws Exception {
        return JSON.readTree(mvc.perform(post(location + "/messages").principal(owner).header("Idempotency-Key", TURN_KEY)
                .header("Prefer", "respond-with-generation").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("text", USER_TEXT))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray());
    }

    @Test
    void storesUserAndAssistantMessagesAndReplaysDuplicateSubmissionWithoutAnotherAiCall() throws Exception {
        var accepted = submit();
        var ai = generation((request, handler) -> answer(outbound(request), "synthetic reply"));
        assertEquals(Conversations.Role.ASSISTANT, generate(ai, accepted).role());
        assertEquals(accepted, submit());
        assertEquals("synthetic reply", generate(ai, accepted).text());
        assertEquals(1, deliveries.get());
        assertEquals(2, history().size());
        assertTrue(persistence.committedEvents().isEmpty());
    }

    @Test
    void deniesSpoofedOrForeignCallerAndLeavesAcceptedTurnReadableAfterAiFailures() throws Exception {
        mvc.perform(post(location + "/messages").header("X-User-Id", owner.getName())
                        .header("Idempotency-Key", TURN_KEY).contentType("application/json").content("{\"text\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        var other = new Verified(new Conversations.Actor(UUID.randomUUID(), "nextjs-bff"));
        mvc.perform(get(location + "/messages").principal(other)).andExpect(status().isNotFound());
        var accepted = submit();
        var ai = generation((request, handler) -> {
            outbound(request);
            return switch (deliveries.get()) {
                case 1 -> CompletableFuture.completedFuture(new Reply(503, new byte[0]));
                case 2 -> CompletableFuture.failedFuture(new HttpTimeoutException("synthetic timeout"));
                case 3 -> CompletableFuture.completedFuture(new Reply(200, "{}".getBytes(StandardCharsets.UTF_8)));
                default -> fail("Unexpected automatic retry");
            };
        });
        assertEquals(Conversations.Error.NOT_FOUND, assertThrows(Conversations.Failure.class, () ->
                ai.generate(other.actor(), accepted.conversationId(), accepted.messageId(), accepted.position(),
                        accepted.correlation())).code);
        for (var expected : List.of(AiGeneration.Error.UPSTREAM_UNAVAILABLE, AiGeneration.Error.UPSTREAM_TIMEOUT,
                AiGeneration.Error.INVALID_UPSTREAM_RESPONSE)) {
            assertEquals(expected, assertThrows(AiGeneration.Failure.class, () -> generate(ai, accepted)).code);
        }
        assertEquals(3, deliveries.get());
        assertEquals(1, history().size());
        assertTrue(persistence.committedEvents().isEmpty());
    }

    @Test
    void concurrentGenerationPersistsExactlyOneReply() throws Exception {
        var accepted = submit();
        var barrier = new CyclicBarrier(2);
        var ai = generation((request, handler) -> {
            var turn = outbound(request);
            try {
                return answer(turn, "synthetic reply " + barrier.await(3, TimeUnit.SECONDS));
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> generate(ai, accepted));
            var second = executor.submit(() -> generate(ai, accepted));
            assertEquals(first.get(6, TimeUnit.SECONDS), second.get(6, TimeUnit.SECONDS));
        }
        assertEquals(2, history().size());
    }

    @Test
    void deletionInvalidatesInFlightGenerationAndFailedPublicationReusesEvent() throws Exception {
        var accepted = submit();
        var ai = generation((request, handler) -> {
            var turn = outbound(request);
            try {
                mvc.perform(delete(location).principal(owner).header("If-Match", "\"2\"")
                                .header("Idempotency-Key", "workflow-delete-request")
                                .header("X-Correlation-Id", CORRELATION.toString()))
                        .andExpect(status().isNoContent());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return answer(turn, "discard this reply");
        });
        assertEquals(Conversations.Error.NOT_FOUND,
                assertThrows(Conversations.Failure.class, () -> generate(ai, accepted)).code);
        mvc.perform(get(location + "/messages").principal(owner)).andExpect(status().isNotFound());
        var event = persistence.committedEvents().getFirst();
        assertEquals(CORRELATION, event.correlationId());
        var sends = new java.util.ArrayList<String>();
        var relay = new ConversationOutboxRelay(outbox, (topic, key, json) -> {
            assertEquals(accepted.conversationId().toString(), key);
            assertEquals(ConversationInvalidation.TOPIC, topic);
            assertFalse(json.contains(USER_TEXT));
            assertFalse(json.contains("discard this reply"));
            sends.add(json);
            return sends.size() == 1
                    ? CompletableFuture.failedFuture(new org.apache.kafka.common.errors.TimeoutException())
                    : ConversationOutboxRelayTest.acknowledged(topic);
        }, Duration.ofMillis(50));
        assertEquals(RETRY_SCHEDULED, relay.poll());
        assertFalse(outbox.published(event.eventId()));
        assertEquals(IDLE, relay.poll());
        outbox.advance(17);
        assertEquals(PUBLISHED, relay.poll());
        assertEquals(List.of(sends.getFirst(), sends.getFirst()), sends);
        assertEquals(IDLE, relay.poll());
    }

    private Receipt submit() throws Exception {
        var response = mvc.perform(post(location + "/messages").principal(owner).header("Idempotency-Key", TURN_KEY)
                        .header("X-Correlation-Id", CORRELATION.toString()).contentType("application/json")
                        .content(JSON.writeValueAsString(Map.of("text", USER_TEXT))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        var body = JSON.readTree(response.getContentAsByteArray());
        return new Receipt(UUID.fromString(location.substring(BASE.length() + 1)),
                UUID.fromString(body.path("id").asString()), body.path("position").asLong(),
                UUID.fromString(response.getHeader("X-Correlation-Id")));
    }

    private JsonNode history() throws Exception {
        return JSON.readTree(mvc.perform(get(location + "/messages").principal(owner)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).path("items");
    }

    private AiGeneration generation(AiHttpClient.Transport transport) {
        return new AiGeneration(conversations, new AiGeneration.Authority() {
            @Override public String issue(AiGeneration.Scope scope, Duration remaining) {
                assertEquals(owner.actor(), scope.user());
                assertEquals(location, BASE + "/" + scope.conversationId());
                assertEquals(CORRELATION, scope.correlationId());
                assertEquals(2, scope.revision());
                assertTrue(remaining.isPositive());
                return "fixture.scoped.grant";
            }
            @Override public boolean mayComplete(AiGeneration.Scope scope) { return scope.user().equals(owner.actor()); }
        }, new AiHttpClient(transport, URI.create("https://offline.invalid")), Duration.ofSeconds(5));
    }

    private Conversations.Message generate(AiGeneration ai, Receipt accepted) {
        return ai.generate(owner.actor(), accepted.conversationId(), accepted.messageId(), accepted.position(),
                accepted.correlation());
    }

    private JsonNode outbound(HttpRequest request) {
        deliveries.incrementAndGet();
        assertEquals(AiGeneration.PATH, request.uri().getPath());
        assertEquals("Bearer fixture.scoped.grant", request.headers().firstValue("Authorization").orElseThrow());
        var bytes = new ByteArrayOutputStream();
        var ready = new CompletableFuture<byte[]>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            @Override public void onNext(ByteBuffer buffer) {
                var chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            @Override public void onError(Throwable error) { ready.completeExceptionally(error); }
            @Override public void onComplete() { ready.complete(bytes.toByteArray()); }
        });
        try {
            var body = JSON.readTree(ready.get(1, TimeUnit.SECONDS));
            assertEquals(USER_TEXT, body.path("text").asString());
            assertEquals(5, body.size());
            assertEquals(body.path("messageId").asString(), request.headers().firstValue("Idempotency-Key").orElseThrow());
            assertEquals(request.headers().firstValue("X-Correlation-Id").orElseThrow(), body.path("correlationId").asString());
            return body;
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private static CompletableFuture<HttpResponse<byte[]>> answer(JsonNode turn, String text) {
        return CompletableFuture.completedFuture(new Reply(200, JSON.writeValueAsBytes(Map.of("schemaVersion", 1,
                "conversationId", turn.path("conversationId").asString(), "messageId", turn.path("messageId").asString(),
                "correlationId", turn.path("correlationId").asString(), "text", text))));
    }
}
