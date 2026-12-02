CREATE INDEX conversation_visible_by_owner ON assistant.conversation (owner_id, conversation_id)
    WHERE status <> 'DELETED';
