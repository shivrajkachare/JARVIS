package com.jarvis.conversation.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Application boundary for a future authenticated adapter. No beans or HTTP mappings. */
final class Conversations {
    static final int MAX_TEXT_BYTES = 16_384;
    static final long MAX_REVISION = 9_007_199_254_740_991L;
    static final int MAX_PAGE = 100;
    private static final String GENERATION_KEY = "generation-v1-";

    enum Status { ACTIVE, ARCHIVED, DELETED }
    enum Role { USER, ASSISTANT }
    enum Action { CREATE, LIST, READ, APPEND_USER, APPEND_ASSISTANT, ARCHIVE, DELETE }
    enum Error { INVALID, DENIED, NOT_FOUND, CONFLICT, STALE, UNAVAILABLE }

    static final class Failure extends RuntimeException {
        final Error code;

        Failure(Error code) {
            super(code.name());
            this.code = code;
        }
    }

    // Created by a trusted adapter from authenticated claims, never from request fields.
    record Actor(UUID subject, String caller, CallerAssertionVerifier.Assertion proof) {
        Actor(UUID subject, String caller) { this(subject, caller, null); }
        Actor {
            if (subject == null || caller == null || !caller.matches("[a-z][a-z0-9._-]{0,79}")) {
                throw new Failure(Error.DENIED);
            }
        }
    }

    @FunctionalInterface
    interface Authorization {
        boolean permits(Actor actor, Action action, UUID conversation);
    }

    record Conversation(UUID id, UUID owner, UUID sourceScope, Status status, long revision,
                        long lastPosition, Instant createdAt, Instant updatedAt) {
        Conversation transition(Status next, Instant now) {
            return new Conversation(id, owner, sourceScope, next, increment(revision), lastPosition, createdAt,
                    now.isBefore(updatedAt) ? updatedAt : now);
        }

        Conversation append(Instant now) {
            var change = transition(status, now);
            return new Conversation(id, owner, sourceScope, status, change.revision(), increment(lastPosition),
                    createdAt, change.updatedAt());
        }
    }

    record Message(UUID id, UUID conversation, long position, Role role, String text, Instant createdAt) {
        @Override public String toString() { return "Conversation message [redacted]"; }
    }

    // Internal keyset representation. HTTP must encode it as an opaque, scoped cursor.
    record Cursor(UUID owner, UUID conversation, long after, long through) {}
    record Page(List<Message> messages, Cursor next) {
        Page { messages = List.copyOf(messages); }
    }

    record Request(Actor actor, Action action, UUID target, String keyDigest) {}
    record Replay(String fingerprint, UUID result, long position) {}

    private final ConversationStore store;
    private final Authorization authorization;
    private final Clock clock;

    Conversations(ConversationStore store, Authorization authorization, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.authorization = Objects.requireNonNull(authorization);
        this.clock = Objects.requireNonNull(clock);
    }

    Conversation create(Actor actor, String idempotencyKey) {
        require(actor, Action.CREATE, null);
        var request = request(actor, Action.CREATE, actor.subject(), idempotencyKey);
        return store.transact(work -> {
            var id = UUID.randomUUID();
            var proposed = new Replay(digest("create:v1"), id, 0);
            var existing = work.reserve(request, proposed);
            if (existing != null) {
                match(existing, proposed);
                var result = owned(work, actor, existing.result());
                if (result.status() == Status.DELETED) {
                    throw new Failure(Error.NOT_FOUND);
                }
                return result;
            }
            var now = now();
            var created = new Conversation(id, actor.subject(), UUID.randomUUID(), Status.ACTIVE, 1, 0, now, now);
            work.insert(created);
            return created;
        });
    }

    Message append(Actor actor, UUID conversation, Role role, String text, String idempotencyKey) {
        if (role == null) {
            throw new Failure(Error.INVALID);
        }
        var action = role == Role.USER ? Action.APPEND_USER : Action.APPEND_ASSISTANT;
        require(actor, action, conversation);
        validateText(text);
        if (role == Role.ASSISTANT && idempotencyKey != null && idempotencyKey.startsWith(GENERATION_KEY)) {
            throw new Failure(Error.INVALID);
        }
        var request = request(actor, action, conversation, idempotencyKey);
        var fingerprint = digest(text);
        return store.transact(work -> {
            var state = visible(work, actor, conversation);
            var proposed = new Replay(fingerprint, UUID.randomUUID(), state.lastPosition() + 1);
            var existing = work.reserve(request, proposed);
            if (existing != null) {
                match(existing, proposed);
                var message = work.message(conversation, existing.position());
                if (message == null || !message.id().equals(existing.result())) {
                    throw new Failure(Error.UNAVAILABLE);
                }
                return message;
            }
            if (state.status() != Status.ACTIVE) {
                throw new Failure(Error.CONFLICT);
            }
            var changed = state.append(now());
            var message = new Message(proposed.result(), conversation, changed.lastPosition(), role, text,
                    changed.updatedAt());
            work.insert(message);
            work.update(changed);
            return message;
        });
    }

    Conversation get(Actor actor, UUID conversation) {
        require(actor, Action.READ, conversation);
        return store.transact(work -> visible(work, actor, conversation));
    }

    Message message(Actor actor, UUID conversation, long position) {
        require(actor, Action.READ, conversation);
        return store.transact(work -> {
            var state = visible(work, actor, conversation);
            var found = position > 0 && position <= state.lastPosition() ? work.message(conversation, position) : null;
            if (found == null) {
                throw new Failure(Error.NOT_FOUND);
            }
            return found;
        });
    }

    record GenerationSource(long revision, Message user, Message completed) {}

    GenerationSource generationSource(Actor user, UUID conversation, UUID messageId, long position) {
        var workflow = generationActor(user, conversation);
        var request = generationRequest(workflow, conversation, messageId);
        return store.transact(work -> {
            var state = visible(work, user, conversation);
            var input = generationInput(work, state, messageId, position);
            var completed = generated(work, request, messageId);
            if (completed == null) {
                requireLatest(state, input);
            }
            return new GenerationSource(state.revision(), input, completed);
        });
    }

    Message completeGeneration(Actor user, UUID conversation, UUID messageId, long position,
                               long revision, String text) {
        var workflow = generationActor(user, conversation);
        var request = generationRequest(workflow, conversation, messageId);
        validateText(text);
        return store.transact(work -> {
            var state = visible(work, user, conversation);
            var input = generationInput(work, state, messageId, position);
            var existing = generated(work, request, messageId);
            if (existing != null) {
                return existing;
            }
            requireLatest(state, input);
            if (state.revision() != revision) {
                throw new Failure(Error.STALE);
            }
            var changed = state.append(now());
            var output = new Message(UUID.randomUUID(), conversation, changed.lastPosition(), Role.ASSISTANT, text,
                    changed.updatedAt());
            if (work.reserve(request, new Replay(digest(GENERATION_KEY + messageId), output.id(),
                    output.position())) != null) {
                throw new Failure(Error.UNAVAILABLE);
            }
            work.insert(output);
            work.update(changed);
            return output;
        });
    }

    private Actor generationActor(Actor user, UUID conversation) {
        require(user, Action.READ, conversation);
        var workflow = new Actor(user.subject(), "assistant-conversation");
        require(workflow, Action.APPEND_ASSISTANT, conversation);
        return workflow;
    }

    private static Request generationRequest(Actor actor, UUID conversation, UUID messageId) {
        if (messageId == null) {
            throw new Failure(Error.INVALID);
        }
        return request(actor, Action.APPEND_ASSISTANT, conversation, GENERATION_KEY + messageId);
    }

    private static Message generationInput(ConversationStore.Work work, Conversation state, UUID messageId,
                                           long position) {
        var input = position > 0 && position <= state.lastPosition() ? work.message(state.id(), position) : null;
        if (input == null || input.role() != Role.USER || !input.id().equals(messageId)) {
            throw new Failure(Error.NOT_FOUND);
        }
        return input;
    }

    private static Message generated(ConversationStore.Work work, Request request, UUID messageId) {
        var replay = work.replay(request);
        if (replay == null) {
            return null;
        }
        var result = work.message(request.target(), replay.position());
        if (!replay.fingerprint().equals(digest(GENERATION_KEY + messageId)) || result == null
                || result.role() != Role.ASSISTANT || !result.id().equals(replay.result())) {
            throw new Failure(Error.UNAVAILABLE);
        }
        return result;
    }

    private static void requireLatest(Conversation state, Message input) {
        if (state.status() != Status.ACTIVE || state.lastPosition() != input.position()) {
            throw new Failure(Error.CONFLICT);
        }
    }

    List<Conversation> list(Actor actor, UUID after, int limit) {
        require(actor, Action.LIST, null);
        validateLimit(limit);
        return store.transact(work -> work.listOwned(actor.subject(), after, limit + 1));
    }

    static void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw new Failure(Error.INVALID);
        }
    }

    Page history(Actor actor, UUID conversation, int limit, Cursor cursor) {
        require(actor, Action.READ, conversation);
        validateLimit(limit);
        if (cursor != null && (!actor.subject().equals(cursor.owner())
                || !conversation.equals(cursor.conversation()) || cursor.after() < 1
                || cursor.after() >= cursor.through())) {
            throw new Failure(Error.INVALID);
        }
        return store.transact(work -> {
            var state = visible(work, actor, conversation);
            long after = cursor == null ? 0 : cursor.after();
            long through = cursor == null ? state.lastPosition() : cursor.through();
            if (through > state.lastPosition()) {
                throw new Failure(Error.INVALID);
            }
            var messages = work.history(conversation, after, through, limit + 1);
            if (messages.size() <= limit) {
                return new Page(messages, null);
            }
            return new Page(messages.subList(0, limit),
                    new Cursor(actor.subject(), conversation, messages.get(limit - 1).position(), through));
        });
    }

    Conversation archive(Actor actor, UUID conversation, long expectedRevision, String idempotencyKey) {
        return transition(actor, conversation, Action.ARCHIVE, Status.ARCHIVED, expectedRevision, idempotencyKey, null);
    }

    Conversation delete(Actor actor, UUID conversation, long expectedRevision, String idempotencyKey, UUID correlation) {
        if (correlation == null) {
            throw new Failure(Error.INVALID);
        }
        return transition(actor, conversation, Action.DELETE, Status.DELETED, expectedRevision, idempotencyKey, correlation);
    }

    private Conversation transition(Actor actor, UUID id, Action action, Status status, long expectedRevision,
                                    String key, UUID correlation) {
        require(actor, action, id);
        if (expectedRevision < 1 || expectedRevision > MAX_REVISION) {
            throw new Failure(Error.INVALID);
        }
        var request = request(actor, action, id, key);
        return store.transact(work -> {
            var state = owned(work, actor, id);
            if (state.status() == Status.DELETED && status != Status.DELETED) {
                throw new Failure(Error.NOT_FOUND);
            }
            var proposed = new Replay(digest(action.name() + ":" + expectedRevision), id, 0);
            var existing = work.reserve(request, proposed);
            if (existing != null) {
                match(existing, proposed);
                return state;
            }
            if (state.revision() != expectedRevision) {
                throw new Failure(Error.STALE);
            }
            if (state.status() == status) {
                return state;
            }
            var changed = state.transition(status, now());
            work.update(changed);
            if (status == Status.DELETED) {
                work.purgeMessages(id);
                work.purgeMessageReplays(id);
                work.invalidate(new ConversationInvalidation(UUID.randomUUID(), id, changed.revision(),
                        changed.sourceScope(), correlation, changed.updatedAt()));
            }
            return changed;
        });
    }

    private void require(Actor actor, Action action, UUID conversation) {
        if (actor == null || (action != Action.CREATE && action != Action.LIST && conversation == null)) {
            throw new Failure(Error.DENIED);
        }
        boolean allowed;
        try {
            allowed = authorization.permits(actor, action, conversation);
        } catch (RuntimeException failure) {
            throw new Failure(Error.UNAVAILABLE);
        }
        if (!allowed) {
            throw new Failure(Error.DENIED);
        }
    }

    private static Conversation visible(ConversationStore.Work work, Actor actor, UUID id) {
        var result = owned(work, actor, id);
        if (result.status() == Status.DELETED) {
            throw new Failure(Error.NOT_FOUND);
        }
        return result;
    }

    private static Conversation owned(ConversationStore.Work work, Actor actor, UUID id) {
        var found = work.lockOwned(actor.subject(), id);
        if (found == null) {
            throw new Failure(Error.NOT_FOUND);
        }
        return found;
    }

    private static Request request(Actor actor, Action action, UUID target, String key) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{16,128}")) {
            throw new Failure(Error.INVALID);
        }
        return new Request(new Actor(actor.subject(), actor.caller()), action, target, digest(key));
    }

    private static void match(Replay existing, Replay proposed) {
        if (!existing.fingerprint().equals(proposed.fingerprint())) {
            throw new Failure(Error.CONFLICT);
        }
    }

    static void validateText(String text) {
        if (text == null || text.length() > MAX_TEXT_BYTES || text.isBlank() || text.indexOf(0) >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(text)
                || text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) {
            throw new Failure(Error.INVALID);
        }
    }

    private static String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new Failure(Error.UNAVAILABLE);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static long increment(long value) {
        if (value >= MAX_REVISION) {
            throw new Failure(Error.CONFLICT);
        }
        return value + 1;
    }
}
