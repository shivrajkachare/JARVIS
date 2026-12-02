package com.jarvis.conversation.domain;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AiGenerationTest {
    private final Conversations.Actor owner = new Conversations.Actor(UUID.randomUUID(), "nextjs-bff");
    private final Conversations conversations = new Conversations(new ConversationTest.Store(), (actor, action, id) ->
            action != Conversations.Action.APPEND_ASSISTANT || actor.caller().equals("assistant-conversation"),
            Clock.systemUTC());
    private final UUID conversation = conversations.create(owner, "create-request-0001").id();
    private final Conversations.Message message = conversations.append(owner, conversation, Conversations.Role.USER,
            "synthetic user turn", "append-request-0001");
    private final UUID correlation = UUID.randomUUID();
    private final List<AiGeneration.Scope> scopes = new ArrayList<>();
    private boolean allow = true;
    private String grantOverride;
    private Runnable duringIssue = () -> {};
    private final AiGeneration.Authority authority = new AiGeneration.Authority() {
        @Override public synchronized String issue(AiGeneration.Scope scope, Duration remaining) {
            assertTrue(remaining.compareTo(Duration.ofSeconds(3)) <= 0);
            scopes.add(scope);
            duringIssue.run();
            if (!allow) {
                return null;
            }
            return grantOverride == null ? "offline.fixture." + scopes.size() : grantOverride;
        }
        @Override public boolean mayComplete(AiGeneration.Scope scope) { return allow; }
    };

    @Test
    void retriesOnlyBeforeDeliveryAndReusesDurableResponse() {
        var requests = new ArrayList<AiGeneration.Request>();
        var grants = new ArrayList<String>();
        var workflow = workflow((request, grant, budget) -> {
            requests.add(request);
            grants.add(grant);
            if (requests.size() == 1) {
                throw new AiGeneration.BeforeDelivery();
            }
            return "answer";
        });
        var response = generate(workflow);
        assertEquals(response, generate(workflow));
        assertEquals(2, requests.size());
        assertEquals(requests.getFirst(), requests.getLast());
        assertEquals(new AiGeneration.Request(1, conversation, message.id(), correlation, message.text()),
                requests.getFirst());
        assertNotEquals(grants.getFirst(), grants.getLast());
        assertEquals(2, scopes.size());
        assertEquals(2, scopes.getFirst().revision());
        assertFalse(requests.getFirst().toString().contains(message.text()));
        assertEquals(Conversations.Role.ASSISTANT, response.role());
    }

    @Test
    void neverSendsWithoutAuthorityAndDoesNotRetryAmbiguousFailures() {
        var calls = new ArrayList<AiGeneration.Request>();
        var workflow = workflow((request, grant, budget) -> {
            calls.add(request);
            throw new AiGeneration.Failure(AiGeneration.Error.UPSTREAM_TIMEOUT);
        });
        var outsider = new Conversations.Actor(UUID.randomUUID(), "nextjs-bff");
        assertEquals(Conversations.Error.NOT_FOUND, assertThrows(Conversations.Failure.class,
                () -> workflow.generate(outsider, conversation, message.id(), message.position(), correlation)).code);
        allow = false;
        assertEquals(Conversations.Error.DENIED, assertThrows(Conversations.Failure.class,
                () -> generate(workflow)).code);
        assertTrue(calls.isEmpty());
        allow = true;
        grantOverride = "a".repeat(4093) + ".b.c";
        assertEquals(Conversations.Error.DENIED, assertThrows(Conversations.Failure.class,
                () -> generate(workflow)).code);
        assertTrue(calls.isEmpty());
        grantOverride = null;
        assertEquals(AiGeneration.Error.UPSTREAM_TIMEOUT, assertThrows(AiGeneration.Failure.class,
                () -> generate(workflow)).code);
        assertEquals(1, calls.size());
        assertEquals(1, conversations.history(owner, conversation, 10, null).messages().size());
    }

    @Test
    void rechecksDeletionBeforeDisclosureAndBeforeCommittingOutput() {
        duringIssue = () -> conversations.delete(owner, conversation, 2, "delete-request-0001", correlation);
        var workflow = workflow((request, grant, budget) -> fail("Deleted content reached transport"));
        assertEquals(Conversations.Error.NOT_FOUND, assertThrows(Conversations.Failure.class,
                () -> generate(workflow)).code);

        duringIssue = () -> {};
        var second = conversations.create(owner, "create-request-0002").id();
        var input = conversations.append(owner, second, Conversations.Role.USER, "second turn", "append-request-0002");
        var deletedInFlight = workflow((request, grant, budget) -> {
            conversations.delete(owner, second, 2, "delete-request-0002", correlation);
            return "discarded";
        });
        assertEquals(Conversations.Error.NOT_FOUND, assertThrows(Conversations.Failure.class,
                () -> deletedInFlight.generate(owner, second, input.id(), input.position(), correlation)).code);
    }

    @Test
    void concurrentAnswersCommitOnlyOneAssistantMessageEvenIfTheirTextDiffers() throws Exception {
        var barrier = new CyclicBarrier(2);
        var workflow = workflow((request, grant, budget) -> {
            try {
                return "answer " + barrier.await(2, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> generate(workflow));
            var second = executor.submit(() -> generate(workflow));
            assertEquals(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
        }
        assertEquals(2, conversations.history(owner, conversation, 10, null).messages().size());
    }

    @Test
    void wireContractPinsRouteAndRejectsMalformedOrUnrelatedAnswers() throws Exception {
        var request = new AiGeneration.Request(1, conversation, message.id(), correlation, message.text());
        var origin = URI.create("https://ai.example.invalid:8104");
        var client = new AiHttpClient((ignored, handler) -> fail("Unexpected network call"), origin);
        var wire = client.request(request, "offline.fixture.grant", Duration.ofMillis(300));
        assertEquals(origin.resolve("/api/v1/generation-requests"), wire.uri());
        assertEquals("POST", wire.method());
        assertEquals("Bearer offline.fixture.grant", wire.headers().firstValue("Authorization").orElseThrow());
        assertEquals(message.id().toString(), wire.headers().firstValue("Idempotency-Key").orElseThrow());
        assertEquals(correlation.toString(), wire.headers().firstValue("X-Correlation-Id").orElseThrow());
        assertEquals(Duration.ofMillis(300), wire.timeout().orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> AiHttpClient.mutualTls(URI.create("http://ai.example.invalid"),
                SSLContext.getDefault(), Duration.ofSeconds(1)));
        var json = """
                {"schemaVersion":1,"conversationId":"%s","messageId":"%s","correlationId":"%s","text":"answer"}
                """.formatted(conversation, message.id(), correlation);
        var media = List.of("application/json");
        assertEquals("answer", AiHttpClient.decode(request, 200, media, json.getBytes(StandardCharsets.UTF_8)));
        for (var broken : List.of("{}", json + "{}", json.replace("\"answer\"", "123"),
                json.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
                json.replace(correlation.toString(), UUID.randomUUID().toString()))) {
            assertEquals(AiGeneration.Error.INVALID_UPSTREAM_RESPONSE, assertThrows(AiGeneration.Failure.class,
                    () -> AiHttpClient.decode(request, 200, media, broken.getBytes(StandardCharsets.UTF_8))).code);
        }
        assertEquals(AiGeneration.Error.UPSTREAM_UNAVAILABLE, assertThrows(AiGeneration.Failure.class,
                () -> AiHttpClient.decode(request, 503, media, new byte[0])).code);
        assertEquals(AiGeneration.Error.UPSTREAM_DENIED, assertThrows(AiGeneration.Failure.class,
                () -> AiHttpClient.decode(request, 401, media, new byte[0])).code);
        assertEquals(AiGeneration.Error.INVALID_UPSTREAM_RESPONSE, assertThrows(AiGeneration.Failure.class,
                () -> AiHttpClient.decode(request, 200, media, new byte[100_001])).code);
    }

    @Test
    void cancelsTimedOutTransportAndRejectsOversizedStreamingResponse() {
        var origin = URI.create("https://ai.example.invalid");
        var request = new AiGeneration.Request(1, conversation, message.id(), correlation, message.text());
        var pending = new CompletableFuture<HttpResponse<byte[]>>();
        var stalled = new AiHttpClient((wire, handler) -> pending, origin);
        assertEquals(AiGeneration.Error.UPSTREAM_TIMEOUT, assertThrows(AiGeneration.Failure.class,
                () -> stalled.generate(request, "offline.fixture.grant", Duration.ofMillis(50))).code);
        assertTrue(pending.isCancelled());

        var cancelled = new AtomicBoolean();
        var oversized = new AiHttpClient((wire, handler) -> {
            var subscriber = handler.apply(new HttpResponse.ResponseInfo() {
                @Override public int statusCode() { return 200; }
                @Override public HttpHeaders headers() {
                    return HttpHeaders.of(Map.of("Content-Type", List.of("application/json")), (key, value) -> true);
                }
                @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
            });
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override public void request(long count) {}
                @Override public void cancel() { cancelled.set(true); }
            });
            subscriber.onNext(List.of(ByteBuffer.allocate(60_000), ByteBuffer.allocate(40_001)));
            return subscriber.getBody().<HttpResponse<byte[]>>thenApply(body -> fail("Oversized body accepted"))
                    .toCompletableFuture();
        }, origin);
        assertEquals(AiGeneration.Error.INVALID_UPSTREAM_RESPONSE, assertThrows(AiGeneration.Failure.class,
                () -> oversized.generate(request, "offline.fixture.grant", Duration.ofSeconds(1))).code);
        assertTrue(cancelled.get());
    }

    private AiGeneration workflow(AiGeneration.Client client) {
        return new AiGeneration(conversations, authority, client, Duration.ofSeconds(3));
    }

    private Conversations.Message generate(AiGeneration workflow) {
        return workflow.generate(owner, conversation, message.id(), message.position(), correlation);
    }
}
