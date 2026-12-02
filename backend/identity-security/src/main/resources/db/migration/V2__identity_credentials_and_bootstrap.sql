CREATE TABLE identity.password_credential (
    account_id uuid PRIMARY KEY REFERENCES identity.account (account_id),
    password_verifier varchar(110) NOT NULL CHECK (
        password_verifier COLLATE "C" ~ '^[$]argon2id[$]v=19[$]m=[1-9][0-9]{0,4},t=[2-5],p=1[$][A-Za-z0-9+/]{22}[$][A-Za-z0-9+/]{43}$'
    ),
    credential_revision bigint NOT NULL DEFAULT 0 CHECK (credential_revision >= 0),
    updated_at timestamptz NOT NULL
);

CREATE TABLE identity.account_bootstrap (
    singleton boolean PRIMARY KEY CHECK (singleton),
    initial_account_id uuid NOT NULL,
    consumed_at timestamptz NOT NULL
);

-- All account inserts and the bootstrap decision serialize within this database.
CREATE FUNCTION identity.lock_account_creation() RETURNS void
LANGUAGE sql SET search_path = pg_catalog
AS $$ SELECT pg_advisory_xact_lock(1564289307, 1) $$;

CREATE FUNCTION identity.serialize_account_insert() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog
AS $$
BEGIN
    PERFORM identity.lock_account_creation();
    RETURN NULL;
END;
$$;

CREATE TRIGGER serialize_account_insert BEFORE INSERT ON identity.account
FOR EACH STATEMENT EXECUTE FUNCTION identity.serialize_account_insert();

REVOKE EXECUTE ON FUNCTION identity.lock_account_creation() FROM PUBLIC;
REVOKE EXECUTE ON FUNCTION identity.serialize_account_insert() FROM PUBLIC;

ALTER TABLE identity.security_audit
    DROP CONSTRAINT security_audit_action_check,
    ADD CONSTRAINT security_audit_action_check CHECK (action IN (
        'ACCOUNT_PROVISIONED', 'ACCOUNT_ACTIVATED', 'ACCOUNT_DISABLED', 'ROLE_ASSIGNED',
        'AUTHENTICATION_SUCCEEDED'
    ));

ALTER TABLE identity.security_audit
    ADD CONSTRAINT security_audit_authentication_subject_check CHECK (
        action <> 'AUTHENTICATION_SUCCEEDED' OR actor_id = subject_id
    );
