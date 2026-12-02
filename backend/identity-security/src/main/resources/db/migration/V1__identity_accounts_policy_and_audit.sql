CREATE TABLE identity.account (
    account_id uuid PRIMARY KEY CHECK (account_id::text ~ '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$'),
    account_status varchar(8) NOT NULL CHECK (account_status IN ('PENDING', 'ACTIVE', 'DISABLED')),
    UNIQUE (account_id, account_status)
);

CREATE TABLE identity.role_definition (
    role_code varchar(80) PRIMARY KEY CHECK (role_code COLLATE "C" ~ '^[a-z][a-z0-9]*([.-][a-z0-9]+)*$')
);

CREATE TABLE identity.permission_definition (
    permission_code varchar(80) PRIMARY KEY CHECK (permission_code COLLATE "C" ~ '^[a-z][a-z0-9]*([.-][a-z0-9]+)*$')
);

CREATE TABLE identity.role_permission (
    role_code varchar(80) NOT NULL REFERENCES identity.role_definition (role_code),
    permission_code varchar(80) NOT NULL REFERENCES identity.permission_definition (permission_code),
    PRIMARY KEY (role_code, permission_code)
);

CREATE INDEX role_permission_by_permission ON identity.role_permission (permission_code);

CREATE TABLE identity.account_role (
    account_id uuid NOT NULL,
    account_status varchar(8) NOT NULL DEFAULT 'ACTIVE' CHECK (account_status = 'ACTIVE'),
    role_code varchar(80) NOT NULL REFERENCES identity.role_definition (role_code),
    PRIMARY KEY (account_id, role_code),
    FOREIGN KEY (account_id, account_status) REFERENCES identity.account (account_id, account_status)
);

CREATE INDEX account_role_by_role ON identity.account_role (role_code);

CREATE TABLE identity.security_audit (
    event_id uuid PRIMARY KEY,
    actor_id uuid NOT NULL,
    actor_kind varchar(8) NOT NULL CHECK (actor_kind IN ('OPERATOR', 'ACCOUNT')),
    subject_id uuid NOT NULL,
    action varchar(24) NOT NULL CHECK (action IN ('ACCOUNT_PROVISIONED', 'ACCOUNT_ACTIVATED', 'ACCOUNT_DISABLED', 'ROLE_ASSIGNED')),
    outcome varchar(8) NOT NULL CHECK (outcome = 'SUCCESS'),
    occurred_at timestamptz NOT NULL,
    request_id uuid,
    role_code varchar(80) CHECK (role_code COLLATE "C" ~ '^[a-z][a-z0-9]*([.-][a-z0-9]+)*$'),
    CHECK ((action = 'ROLE_ASSIGNED') = (role_code IS NOT NULL)),
    CHECK ((action = 'ACCOUNT_PROVISIONED') = (actor_kind = 'OPERATOR'))
);

CREATE INDEX security_audit_by_subject ON identity.security_audit (subject_id, occurred_at);
CREATE INDEX security_audit_by_time ON identity.security_audit (occurred_at);
