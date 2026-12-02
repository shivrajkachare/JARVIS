package com.jarvis.conversation.domain;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.jarvis.conversation.domain.Conversations.Action;
import com.jarvis.conversation.domain.Conversations.Actor;
import com.jarvis.conversation.domain.Conversations.Conversation;
import com.jarvis.conversation.domain.Conversations.Error;
import com.jarvis.conversation.domain.Conversations.Message;
import com.jarvis.conversation.domain.Conversations.Replay;
import com.jarvis.conversation.domain.Conversations.Request;
import com.jarvis.conversation.domain.Conversations.Role;
import com.jarvis.conversation.domain.Conversations.Status;

import static org.junit.jupiter.api.Assertions.*;

class ConversationTest {
    private static final Actor OWNER = new Actor(UUID.randomUUID(), "nextjs-bff");
    private static final Actor WORKFLOW = new Actor(OWNER.subject(), "assistant-conversation");
    private static final String CREATE = "create-request-0001";
    private static final String APPEND = "append-request-0001";
    private static final String ARCHIVE = "archive-request-0001";
    private static final String DELETE = "delete-request-0001";
    private final Store store = new Store();
    private boolean authorized = true;
    private final Conversations service = new Conversations(store, (actor, action, id) -> authorized
            && (action != Action.APPEND_ASSISTANT || actor.equals(WORKFLOW)),
            Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC));

    @Test
    void ownerAndTrustedWorkflowAreCheckedBeforeEveryOperationAndReplay() {
        var conversation = service.create(OWNER, CREATE);
        assertEquals(conversation, service.create(OWNER, CREATE));
        assertEquals(4, conversation.id().version());
        assertEquals(OWNER.subject(), service.get(OWNER, conversation.id()).owner());
        var outsider = new Actor(UUID.randomUUID(), OWNER.caller());
        assertFailure(Error.NOT_FOUND, () -> service.history(outsider, conversation.id(), 1, null));
        assertFailure(Error.NOT_FOUND, () -> service.append(outsider, conversation.id(), Role.USER, "text", APPEND));
        assertFailure(Error.DENIED, () -> service.append(OWNER, conversation.id(), Role.ASSISTANT, "reply", APPEND));
        var reply = service.append(WORKFLOW, conversation.id(), Role.ASSISTANT, "reply", APPEND);
        assertEquals(Role.ASSISTANT, reply.role());
        authorized = false;
        assertFailure(Error.DENIED, () -> service.create(OWNER, CREATE));
        assertFailure(Error.DENIED, () -> service.append(WORKFLOW, conversation.id(), Role.ASSISTANT, "reply", APPEND));
        assertFailure(Error.DENIED, () -> service.get(OWNER, conversation.id()));
    }

    @Test
    void concurrentEquivalentAppendsShareOneResultAndConflictingRetryFails() throws Exception {
        var id = service.create(OWNER, CREATE).id();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> service.append(OWNER, id, Role.USER, "first", APPEND));
            var second = executor.submit(() -> service.append(OWNER, id, Role.USER, "first", APPEND));
            var result = first.get(5, TimeUnit.SECONDS);
            assertEquals(result, second.get(5, TimeUnit.SECONDS));
            assertFalse(result.toString().contains("first"));
        }
        assertFailure(Error.CONFLICT, () -> service.append(OWNER, id, Role.USER, "changed", APPEND));
        assertEquals(1, service.history(OWNER, id, 10, null).messages().size());
        assertEquals(2, service.get(OWNER, id).revision());
        assertTrue(store.events.isEmpty());
    }

    @Test
    void historyUsesBoundedScopedKeysetAndExcludesLaterAppends() {
        var id = service.create(OWNER, CREATE).id();
        assertTrue(service.history(OWNER, id, 10, null).messages().isEmpty());
        service.append(OWNER, id, Role.USER, "one", APPEND + "a");
        service.append(WORKFLOW, id, Role.ASSISTANT, "two", APPEND + "b");
        var first = service.history(OWNER, id, 1, null);
        assertEquals(List.of(1L), first.messages().stream().map(Message::position).toList());
        assertNotNull(first.next());
        service.append(OWNER, id, Role.USER, "three", APPEND + "c");
        var second = service.history(OWNER, id, 1, first.next());
        assertEquals(List.of(2L), second.messages().stream().map(Message::position).toList());
        assertNull(second.next());
        assertEquals(3, service.history(OWNER, id, Conversations.MAX_PAGE, null).messages().size());
        var other = service.create(OWNER, CREATE + "b").id();
        assertFailure(Error.INVALID, () -> service.history(OWNER, other, 1, first.next()));
        assertFailure(Error.INVALID, () -> service.history(OWNER, id, 101, null));
    }

    @Test
    void validatesExactUtf8BoundaryAndDoesNotExposeMalformedContent() {
        var id = service.create(OWNER, CREATE).id();
        for (String bad : List.of("", " \n\t", "contains\u0000nul", "\ud800", "\u00e9".repeat(8193))) {
            assertFailure(Error.INVALID, () -> service.append(OWNER, id, Role.USER, bad, APPEND));
        }
        assertFailure(Error.INVALID, () -> service.append(OWNER, id, Role.USER, "valid", "bad key"));
        var text = "\u00e9".repeat(8192);
        assertEquals(text, service.append(OWNER, id, Role.USER, text, APPEND).text());
    }

    @Test
    void archiveAndDeletionEnforceRevisionAndCommitOneContentFreeInvalidation() {
        var id = service.create(OWNER, CREATE).id();
        var msg = service.append(OWNER, id, Role.USER, "private text", APPEND);
        assertFailure(Error.STALE, () -> service.archive(OWNER, id, 1, ARCHIVE));
        assertEquals(Status.ARCHIVED, service.archive(OWNER, id, 2, ARCHIVE).status());
        assertEquals(msg, service.append(OWNER, id, Role.USER, "private text", APPEND));
        assertFailure(Error.CONFLICT, () -> service.append(OWNER, id, Role.USER, "new", APPEND + "b"));
        var correlation = UUID.randomUUID();
        var deleted = service.delete(OWNER, id, 3, DELETE, correlation);
        assertEquals(Status.DELETED, deleted.status());
        assertEquals(deleted, service.delete(OWNER, id, 3, DELETE, UUID.randomUUID()));
        assertFailure(Error.NOT_FOUND, () -> service.history(OWNER, id, 10, null));
        assertFailure(Error.NOT_FOUND, () -> service.create(OWNER, CREATE));
        assertTrue(store.messages.isEmpty());
        assertTrue(store.replays.keySet().stream().noneMatch(key -> key.action() == Action.APPEND_USER));
        assertEquals(1, store.events.size());
        var event = store.events.getFirst();
        assertEquals(id.toString(), event.key());
        assertEquals("jarvis.app.conversation.changes.v1", ConversationInvalidation.TOPIC);
        var envelope = event.envelope();
        assertEquals("conversation.memory-source-invalidated", envelope.eventType());
        assertEquals("assistant-conversation", envelope.producer());
        assertEquals(1, envelope.schemaVersion());
        assertEquals(correlation, envelope.correlationId());
        assertEquals(deleted.sourceScope(), envelope.payload().sourceScopeId());
        assertEquals(deleted.revision(), envelope.payload().sourceRevision());
        assertEquals("DELETED", envelope.payload().reason());
        assertFalse(envelope.toString().contains("private text"));
    }

    @Test
    void outboxFailureRollsBackDeletionAndAnUnknownCommitCanBeReconciledByKey() {
        var id = service.create(OWNER, CREATE).id();
        service.append(OWNER, id, Role.USER, "kept until commit", APPEND);
        var correlation = UUID.randomUUID();
        store.rejectEvent = true;
        assertFailure(Error.UNAVAILABLE, () -> service.delete(OWNER, id, 2, DELETE, correlation));
        assertEquals(1, service.history(OWNER, id, 10, null).messages().size());
        assertTrue(store.events.isEmpty());
        store.rejectEvent = false;
        store.loseCommit = true;
        assertFailure(Error.UNAVAILABLE, () -> service.delete(OWNER, id, 2, DELETE, correlation));
        assertEquals(Status.DELETED, service.delete(OWNER, id, 2, DELETE, correlation).status());
        assertEquals(1, store.events.size());
    }

    private static void assertFailure(Error code, Runnable operation) {
        var failure = assertThrows(Conversations.Failure.class, operation::run);
        assertEquals(code, failure.code);
        assertNull(failure.getCause());
    }

    static final class Store implements ConversationStore, ConversationStore.Work {
        private Map<UUID, Conversation> conversations = new HashMap<>();
        private List<Message> messages = new ArrayList<>();
        private Map<Request, Replay> replays = new HashMap<>();
        private List<ConversationInvalidation> events = new ArrayList<>();
        private boolean rejectEvent;
        private boolean loseCommit;

        synchronized List<ConversationInvalidation> committedEvents() { return List.copyOf(events); }

        @Override
        public synchronized <T> T transact(Function<Work, T> operation) {
            var previousConversations = new HashMap<>(conversations);
            var previousMessages = new ArrayList<>(messages);
            var previousReplays = new HashMap<>(replays);
            var previousEvents = new ArrayList<>(events);
            T result;
            try {
                result = operation.apply(this);
            } catch (RuntimeException failure) {
                conversations = previousConversations;
                messages = previousMessages;
                replays = previousReplays;
                events = previousEvents;
                throw failure;
            }
            if (loseCommit) {
                loseCommit = false;
                throw new Conversations.Failure(Error.UNAVAILABLE);
            }
            return result;
        }

        @Override public Conversation lockOwned(UUID owner, UUID id) {
            var value = conversations.get(id);
            return value != null && value.owner().equals(owner) ? value : null;
        }
        @Override public List<Conversation> listOwned(UUID owner, UUID after, int limit) {
            return conversations.values().stream()
                    .filter(value -> value.owner().equals(owner) && value.status() != Status.DELETED)
                    .filter(value -> after == null || value.id().toString().compareTo(after.toString()) > 0)
                    .sorted(java.util.Comparator.comparing(value -> value.id().toString())).limit(limit).toList();
        }
        @Override public Replay reserve(Request request, Replay proposed) { return replays.putIfAbsent(request, proposed); }
        @Override public Replay replay(Request request) { return replays.get(request); }
        @Override public void insert(Conversation conversation) { conversations.put(conversation.id(), conversation); }
        @Override public void insert(Message message) { messages.add(message); }
        @Override public void update(Conversation conversation) { conversations.put(conversation.id(), conversation); }
        @Override public Message message(UUID id, long position) {
            return history(id, position - 1, position, 1).stream().findFirst().orElse(null);
        }
        @Override public List<Message> history(UUID id, long after, long through, int limit) {
            return messages.stream().filter(message -> message.conversation().equals(id)
                    && message.position() > after && message.position() <= through).limit(limit).toList();
        }
        @Override public void purgeMessages(UUID id) { messages.removeIf(message -> message.conversation().equals(id)); }
        @Override public void purgeMessageReplays(UUID id) {
            replays.keySet().removeIf(key -> key.target().equals(id)
                    && (key.action() == Action.APPEND_USER || key.action() == Action.APPEND_ASSISTANT));
        }
        @Override public void invalidate(ConversationInvalidation event) {
            if (rejectEvent) {
                throw new Conversations.Failure(Error.UNAVAILABLE);
            }
            events.add(event);
        }
    }
}
