CREATE SCHEMA IF NOT EXISTS task_automation;

CREATE TABLE task_automation.task (
    owner_id uuid NOT NULL,
    task_id uuid NOT NULL,
    current_revision bigint NOT NULL CHECK (current_revision > 0),
    state varchar(10) NOT NULL CHECK (state IN
      ('PENDING', 'APPROVED', 'REJECTED', 'REVOKED', 'EXPIRED', 'CANCELLED')),
    approval_expires_at timestamptz,
    PRIMARY KEY (owner_id, task_id),
    CHECK ((state = 'APPROVED') = (approval_expires_at IS NOT NULL))
);

CREATE TABLE task_automation.task_revision (
    owner_id uuid NOT NULL,
    task_id uuid NOT NULL,
    revision bigint NOT NULL CHECK (revision > 0),
    operation varchar(80) NOT NULL CHECK (operation ~ '^[a-z][a-z0-9._-]{0,79}$'),
    target_id uuid NOT NULL,
    parameters_digest varchar(64) NOT NULL CHECK (parameters_digest ~ '^[a-f0-9]{64}$'),
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (owner_id, task_id, revision),
    FOREIGN KEY (owner_id, task_id) REFERENCES task_automation.task (owner_id, task_id)
);

ALTER TABLE task_automation.task ADD CONSTRAINT task_current_revision
    FOREIGN KEY (owner_id, task_id, current_revision)
    REFERENCES task_automation.task_revision (owner_id, task_id, revision) DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE task_automation.task_command (
    owner_id uuid NOT NULL,
    key_digest varchar(64) NOT NULL CHECK (key_digest ~ '^[a-f0-9]{64}$'),
    fingerprint varchar(64) NOT NULL CHECK (fingerprint ~ '^[a-f0-9]{64}$'),
    task_id uuid,
    revision bigint,
    result_state varchar(10) CHECK (result_state IN
      ('PENDING', 'APPROVED', 'REJECTED', 'REVOKED', 'EXPIRED', 'CANCELLED')),
    PRIMARY KEY (owner_id, key_digest),
    CHECK ((task_id IS NULL AND revision IS NULL AND result_state IS NULL)
        OR (task_id IS NOT NULL AND revision IS NOT NULL AND result_state IS NOT NULL)),
    FOREIGN KEY (owner_id, task_id, revision)
        REFERENCES task_automation.task_revision (owner_id, task_id, revision)
);

CREATE TABLE task_automation.task_audit (
    event_id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    task_id uuid NOT NULL,
    revision bigint NOT NULL,
    operation varchar(6) NOT NULL,
    result_state varchar(10) NOT NULL,
    occurred_at timestamptz NOT NULL,
    approval_expires_at timestamptz,
    CHECK (
         ((operation = 'CREATE' OR operation = 'REVISE') AND result_state = 'PENDING')
      OR (operation = 'DECIDE' AND result_state IN ('APPROVED', 'REJECTED'))
      OR (operation = 'REVOKE' AND result_state = 'REVOKED')
      OR (operation = 'EXPIRE' AND result_state = 'EXPIRED')
      OR (operation = 'CANCEL' AND result_state = 'CANCELLED')),
    CHECK ((result_state = 'APPROVED') = (approval_expires_at IS NOT NULL)),
    CHECK (approval_expires_at IS NULL OR approval_expires_at > occurred_at),
    FOREIGN KEY (owner_id, task_id, revision)
        REFERENCES task_automation.task_revision (owner_id, task_id, revision)
);
