-- The Task application role needs SELECT and INSERT on these tables. Keep UPDATE/DELETE with the migration owner.
CREATE TABLE task_automation.job_listing (
    owner_id uuid NOT NULL,
    job_id uuid NOT NULL,
    employer_key text NOT NULL,
    requisition varchar(80) NOT NULL,
    listing jsonb NOT NULL,
    PRIMARY KEY (owner_id, job_id),
    UNIQUE (owner_id, employer_key, requisition)
);
CREATE TABLE task_automation.job_alias (
    owner_id uuid NOT NULL,
    source varchar(12) NOT NULL CHECK (source IN ('LINKEDIN','NAUKRI','MANUAL')),
    source_id varchar(80) NOT NULL,
    job_id uuid NOT NULL,
    PRIMARY KEY (owner_id, source, source_id),
    FOREIGN KEY (owner_id, job_id) REFERENCES task_automation.job_listing
);
CREATE TABLE task_automation.job_application (
    owner_id uuid NOT NULL,
    job_id uuid NOT NULL,
    application_id uuid NOT NULL UNIQUE,
    PRIMARY KEY (owner_id, job_id),
    UNIQUE (owner_id, job_id, application_id),
    FOREIGN KEY (owner_id, job_id) REFERENCES task_automation.job_listing
);
CREATE TABLE task_automation.job_revision (
    owner_id uuid NOT NULL,
    job_id uuid NOT NULL,
    revision bigint NOT NULL CHECK (revision BETWEEN 1 AND 9007199254740991),
    stage varchar(24) NOT NULL CHECK (stage IN
        ('DISCOVERED','SHORTLISTED','PREPARING','SUBMISSION_UNCERTAIN','APPLIED','INTERVIEW','CLOSED')),
    application_id uuid,
    activity varchar(32) NOT NULL CHECK (activity IN ('DISCOVERED','STAGE_CHANGED','RESPONSE_RECEIVED',
        'INTERVIEW_SCHEDULED','FOLLOW_UP_DUE','FOLLOW_UP_COMPLETED')),
    due_at timestamptz,
    related_revision bigint,
    confirmation_ref uuid,
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (owner_id, job_id, revision),
    FOREIGN KEY (owner_id, job_id) REFERENCES task_automation.job_listing,
    FOREIGN KEY (owner_id, job_id, related_revision) REFERENCES task_automation.job_revision,
    CHECK ((activity = 'FOLLOW_UP_COMPLETED') = (related_revision IS NOT NULL)),
    CHECK (related_revision < revision),
    FOREIGN KEY (owner_id, job_id, application_id) REFERENCES task_automation.job_application (owner_id, job_id, application_id),
    CHECK ((activity IN ('INTERVIEW_SCHEDULED','FOLLOW_UP_DUE')) = (due_at IS NOT NULL)),
    CHECK (stage IN ('CLOSED','DISCOVERED','SHORTLISTED') OR application_id IS NOT NULL)
);
CREATE INDEX job_daily_activity ON task_automation.job_revision(owner_id, occurred_at);
CREATE UNIQUE INDEX job_follow_up_completion ON task_automation.job_revision(owner_id, job_id, related_revision)
    WHERE related_revision IS NOT NULL;
CREATE TABLE task_automation.job_draft (
    owner_id uuid NOT NULL,
    job_id uuid NOT NULL,
    revision bigint NOT NULL,
    digest char(64) NOT NULL,
    prepared jsonb NOT NULL,
    PRIMARY KEY (owner_id, job_id, revision, digest),
    FOREIGN KEY (owner_id, job_id, revision) REFERENCES task_automation.job_revision
);
-- Each row is the required audit and immutable idempotency receipt for one successful command.
CREATE TABLE task_automation.job_command (
    owner_id uuid NOT NULL,
    key_digest char(64) NOT NULL,
    fingerprint char(64) NOT NULL,
    operation varchar(20) NOT NULL,
    job_id uuid NOT NULL,
    revision bigint NOT NULL,
    draft_digest char(64),
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (owner_id, key_digest),
    FOREIGN KEY (owner_id, job_id, revision) REFERENCES task_automation.job_revision,
    FOREIGN KEY (owner_id, job_id, revision, draft_digest) REFERENCES task_automation.job_draft
);
