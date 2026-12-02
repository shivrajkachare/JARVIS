CREATE TABLE task_automation.task_schedule (
    schedule_id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    task_id uuid NOT NULL,
    revision bigint NOT NULL,
    first_at timestamptz NOT NULL,
    zone varchar(80) NOT NULL,
    frequency varchar(5) NOT NULL CHECK (frequency IN ('ONCE', 'DAILY')),
    occurrence_at timestamptz NOT NULL CHECK (occurrence_at >= first_at),
    due_at timestamptz NOT NULL CHECK (due_at >= occurrence_at),
    state varchar(12) NOT NULL CHECK (state IN ('WAITING','CLAIMED','DISPATCHING','FINISHED','HELD','SKIPPED')),
    attempts smallint NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    claim_token uuid,
    lease_until timestamptz,
    UNIQUE (owner_id, task_id, revision),
    FOREIGN KEY (owner_id, task_id, revision)
        REFERENCES task_automation.task_revision (owner_id, task_id, revision),
    CHECK ((claim_token IS NULL) = (lease_until IS NULL)),
    CHECK ((state IN ('CLAIMED', 'DISPATCHING')) = (claim_token IS NOT NULL))
);

CREATE INDEX task_schedule_due ON task_automation.task_schedule (due_at, schedule_id) WHERE state = 'WAITING';
CREATE INDEX task_schedule_recovery ON task_automation.task_schedule (lease_until, schedule_id)
    WHERE state IN ('CLAIMED', 'DISPATCHING');

CREATE TABLE task_automation.schedule_audit (
    event_id uuid PRIMARY KEY,
    schedule_id uuid NOT NULL REFERENCES task_automation.task_schedule (schedule_id),
    occurrence_at timestamptz NOT NULL,
    attempt smallint NOT NULL CHECK (attempt BETWEEN 0 AND 3),
    event_type varchar(24) NOT NULL CHECK (event_type IN (
      'CREATED','CLAIMED','LEASE_EXPIRED','DISPATCH_STARTED','DISPATCH_UNCERTAIN',
      'AUTHORITY_DENIED','COMPLETED','BEFORE_DELIVERY','UNCERTAIN')),
    occurred_at timestamptz NOT NULL
);
