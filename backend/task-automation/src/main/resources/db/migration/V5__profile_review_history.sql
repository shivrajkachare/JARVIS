-- Task-owned, append-only evidence. Runtime needs SELECT and INSERT on these tables.
CREATE TABLE task_automation.profile_preparation (
    owner_id uuid NOT NULL,
    profile_id uuid NOT NULL,
    preparation_day date NOT NULL,
    evidence_version uuid NOT NULL,
    proposal jsonb NOT NULL CHECK (jsonb_typeof(proposal) = 'object'),
    task_id uuid,
    PRIMARY KEY (owner_id, profile_id, preparation_day),
    UNIQUE (owner_id, profile_id, preparation_day, task_id),
    UNIQUE (owner_id, task_id),
    FOREIGN KEY (owner_id, task_id) REFERENCES task_automation.task
);

CREATE TABLE task_automation.profile_completion (
    owner_id uuid NOT NULL,
    profile_id uuid NOT NULL,
    preparation_day date NOT NULL,
    task_id uuid NOT NULL,
    completed_at timestamptz NOT NULL,
    PRIMARY KEY (owner_id, profile_id, preparation_day),
    FOREIGN KEY (owner_id, profile_id, preparation_day, task_id)
        REFERENCES task_automation.profile_preparation (owner_id, profile_id, preparation_day, task_id)
);
