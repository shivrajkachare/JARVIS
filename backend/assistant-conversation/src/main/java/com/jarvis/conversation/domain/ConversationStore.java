package com.jarvis.conversation.domain;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import com.jarvis.conversation.domain.Conversations.Conversation;
import com.jarvis.conversation.domain.Conversations.Message;
import com.jarvis.conversation.domain.Conversations.Replay;
import com.jarvis.conversation.domain.Conversations.Request;

interface ConversationStore {
    <T> T transact(Function<Work, T> operation);

    interface Work {
        Conversation lockOwned(UUID owner, UUID id);
        List<Conversation> listOwned(UUID owner, UUID after, int limit);
        Replay reserve(Request request, Replay proposed);
        Replay replay(Request request);
        void insert(Conversation conversation);
        void insert(Message message);
        void update(Conversation conversation);
        Message message(UUID conversation, long position);
        List<Message> history(UUID conversation, long after, long through, int limit);
        void purgeMessages(UUID conversation);
        void purgeMessageReplays(UUID conversation);
        void invalidate(ConversationInvalidation event);
    }
}
