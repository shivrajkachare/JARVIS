package com.jarvis.conversation.domain;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jarvis.conversation.domain.Conversations.Actor;
import com.jarvis.conversation.domain.Conversations.Message;

/** Explicit synchronous workflow, constructed only in offline tests. */
final class AiGeneration {
    static final String AUDIENCE = "ai-intelligence";
    static final String SCOPE = "generation.create";
    static final String PATH = "/api/v1/generation-requests";

    enum Error { UPSTREAM_UNAVAILABLE, UPSTREAM_TIMEOUT, INVALID_UPSTREAM_RESPONSE, UPSTREAM_DENIED, UPSTREAM_PENDING, NOT_DELIVERED }

    static final class Failure extends RuntimeException {
        final Error code;
        Failure(Error code) {
            super(code.name());
            this.code = code;
        }
    }

    record Request(int schemaVersion, UUID conversationId, UUID messageId, UUID correlationId, String text) {
        @Override public String toString() { return "AI request [redacted]"; }
    }

    record Scope(Actor user, UUID conversationId, UUID messageId, long revision, UUID correlationId) {}

    interface Authority {
        // Recheck current access, consent and source revision. Exchange for a fresh certificate-bound grant
        // restricted to AUDIENCE, SCOPE and scope.conversationId(). Use only the supplied time budget.
        String issue(Scope scope, Duration remaining);

        // Recheck current permission and consent separately before committing the output.
        boolean mayComplete(Scope scope);
        default boolean mayComplete(Scope scope, Duration remaining) { return mayComplete(scope); }
    }

    interface Client {
        String generate(Request request, String delegation, Duration remaining) throws BeforeDelivery;
    }

    /** A connection failure before an HTTP request could be delivered. */
    static final class BeforeDelivery extends Exception {}

    private final Conversations conversations;
    private final Authority authority;
    private final Client client;
    private final Duration timeout;

    AiGeneration(Conversations conversations, Authority authority, Client client, Duration timeout) {
        this.conversations = Objects.requireNonNull(conversations);
        this.authority = Objects.requireNonNull(authority);
        this.client = Objects.requireNonNull(client);
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofSeconds(10)) > 0) {
            throw new IllegalArgumentException("Invalid generation budget");
        }
        this.timeout = timeout;
    }

    Message generate(Actor user, UUID conversation, UUID messageId, long position, UUID correlation) {
        Objects.requireNonNull(correlation);
        long deadline = System.nanoTime() + timeout.toNanos();
        for (int attempt = 0; attempt < 2; attempt++) {
            var source = conversations.generationSource(user, conversation, messageId, position);
            var scope = new Scope(user, conversation, messageId, source.revision(), correlation);
            remaining(deadline);
            if (source.completed() != null) {
                checkCompletion(scope, remaining(deadline));
                return source.completed();
            }
            String grant;
            try {
                grant = authority.issue(scope, remaining(deadline));
            } catch (RuntimeException failure) {
                throw new Conversations.Failure(Conversations.Error.UNAVAILABLE);
            }
            if (grant == null || grant.length() > 4096
                    || !grant.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")) {
                throw new Conversations.Failure(Conversations.Error.DENIED);
            }
            try {
                var current = conversations.generationSource(user, conversation, messageId, position);
                if (current.completed() != null) {
                    checkCompletion(new Scope(user, conversation, messageId, current.revision(), correlation), remaining(deadline));
                    return current.completed();
                }
                if (current.revision() != source.revision()) {
                    throw new Conversations.Failure(Conversations.Error.STALE);
                }
                var request = new Request(1, conversation, messageId, correlation, current.user().text());
                var answer = client.generate(request, grant, remaining(deadline));
                remaining(deadline);
                checkCompletion(scope, remaining(deadline));
                remaining(deadline);
                return conversations.completeGeneration(user, conversation, messageId, position, source.revision(),
                        answer);
            } catch (BeforeDelivery failure) {
                if (attempt == 1) {
                    break;
                }
                backoff(deadline);
            }
        }
        throw new Failure(Error.NOT_DELIVERED);
    }

    private void checkCompletion(Scope scope, Duration remaining) {
        boolean allowed;
        try {
            allowed = authority.mayComplete(scope, remaining);
        } catch (RuntimeException failure) {
            throw new Conversations.Failure(Conversations.Error.UNAVAILABLE);
        }
        if (!allowed) {
            throw new Conversations.Failure(Conversations.Error.DENIED);
        }
    }

    private static Duration remaining(long deadline) {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) {
            throw new Failure(Error.UPSTREAM_TIMEOUT);
        }
        return Duration.ofNanos(nanos);
    }

    private static void backoff(long deadline) {
        var delay = Duration.ofMillis(ThreadLocalRandom.current().nextLong(20, 51));
        if (remaining(deadline).compareTo(delay) <= 0) {
            throw new Failure(Error.UPSTREAM_TIMEOUT);
        }
        try {
            Thread.sleep(delay);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new Failure(Error.UPSTREAM_UNAVAILABLE);
        }
    }
}
