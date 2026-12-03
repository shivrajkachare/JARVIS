-- Reference metadata only. Do not activate before V1-V5 and role acceptance.
CREATE TABLE ai_intelligence.memory_reference (
    memory_id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    conversation_id uuid NOT NULL
        REFERENCES ai_intelligence.generation_conversation (conversation_id),
    message_id uuid NOT NULL,
    source_revision bigint NOT NULL CHECK (source_revision BETWEEN 1 AND 9007199254740991)
);

CREATE INDEX memory_reference_source
    ON ai_intelligence.memory_reference
    (conversation_id, owner_id, message_id, source_revision, memory_id);

-- Serialize inserts with the existing terminal conversation barrier.
CREATE FUNCTION ai_intelligence.guard_memory_reference_insert()
RETURNS trigger
LANGUAGE plpgsql SECURITY INVOKER
SET search_path = pg_catalog
AS $$
DECLARE
    barrier timestamptz;
BEGIN
    SELECT invalidated_at INTO barrier
    FROM ai_intelligence.generation_conversation
    WHERE conversation_id = NEW.conversation_id FOR UPDATE;
    IF NOT FOUND OR barrier IS NOT NULL THEN
        RAISE EXCEPTION 'Memory source unavailable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER memory_reference_guard
BEFORE INSERT ON ai_intelligence.memory_reference
FOR EACH ROW EXECUTE FUNCTION ai_intelligence.guard_memory_reference_insert();

-- Existing journal invalidation updates this row inside the receipt transaction.
-- A purge failure rolls back the barrier and receipt, not just the purge.
CREATE FUNCTION ai_intelligence.purge_invalidated_memory_references()
RETURNS trigger
LANGUAGE plpgsql SECURITY INVOKER
SET search_path = pg_catalog
AS $$
BEGIN
    DELETE FROM ai_intelligence.memory_reference
    WHERE conversation_id = NEW.conversation_id;
    RETURN NEW;
END;
$$;

CREATE TRIGGER memory_reference_purge
AFTER UPDATE OF invalidated_at ON ai_intelligence.generation_conversation
FOR EACH ROW
WHEN (NEW.invalidated_at IS NOT NULL)
EXECUTE FUNCTION ai_intelligence.purge_invalidated_memory_references();

REVOKE ALL ON FUNCTION ai_intelligence.guard_memory_reference_insert() FROM PUBLIC;
REVOKE ALL ON FUNCTION ai_intelligence.purge_invalidated_memory_references() FROM PUBLIC;
REVOKE ALL ON ai_intelligence.memory_reference FROM PUBLIC;
