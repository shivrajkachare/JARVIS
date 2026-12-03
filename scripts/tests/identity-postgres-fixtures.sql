\set ON_ERROR_STOP on
SELECT current_database() = 'jarvis_identity_acceptance'
   AND current_user = 'identity_accept_boot'
   AND inet_server_port() = 15432
   AND host(inet_server_addr()) = '127.0.0.1'
   AND coalesce(current_setting('jarvis.acceptance_id', true) = :'run_id', false)
   AND EXISTS (SELECT 1 FROM pg_catalog.pg_stat_ssl WHERE pid = pg_backend_pid() AND ssl)
   AS acceptance_target
\gset
\if :acceptance_target
BEGIN;
SET LOCAL ROLE identity_accept_owner;
GRANT USAGE ON SCHEMA identity TO identity_accept_app, identity_accept_observer, identity_accept_backup;
GRANT SELECT ON identity.account, identity.account_role, identity.role_definition,
    identity.permission_definition, identity.role_permission TO identity_accept_app;
GRANT INSERT ON identity.account, identity.account_role, identity.security_audit TO identity_accept_app;
GRANT UPDATE (account_status) ON identity.account TO identity_accept_app;
GRANT DELETE ON identity.account_role TO identity_accept_app;
GRANT SELECT ON identity.security_audit TO identity_accept_observer;
GRANT SELECT ON ALL TABLES IN SCHEMA identity TO identity_accept_backup;

INSERT INTO identity.account (account_id, account_status) VALUES
    ('00000000-0000-4000-8000-000000000001', 'ACTIVE'),
    ('00000000-0000-4000-8000-000000000002', 'ACTIVE'),
    ('00000000-0000-4000-8000-000000000003', 'ACTIVE');
INSERT INTO identity.role_definition (role_code) VALUES ('operator'), ('reader');
INSERT INTO identity.permission_definition (permission_code) VALUES
    ('identity.role.assign'), ('identity.account.activate'), ('identity.account.disable'), ('fixture.read');
INSERT INTO identity.role_permission (role_code, permission_code)
    SELECT 'operator', permission_code FROM identity.permission_definition;
INSERT INTO identity.role_permission (role_code, permission_code) VALUES ('reader', 'fixture.read');
INSERT INTO identity.account_role (account_id, role_code) SELECT account_id, 'operator' FROM identity.account;

CREATE FUNCTION identity.test_reject_required_audit() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.request_id = '00000000-0000-4000-8000-000000000004'::uuid THEN
        RAISE EXCEPTION 'Synthetic required audit failure' USING ERRCODE = 'P0001';
    END IF;
    RETURN NEW;
END;
$$;
REVOKE EXECUTE ON FUNCTION identity.test_reject_required_audit() FROM PUBLIC;
CREATE TRIGGER test_reject_required_audit BEFORE INSERT ON identity.security_audit
    FOR EACH ROW EXECUTE FUNCTION identity.test_reject_required_audit();
COMMIT;
\else
\echo 'Refusing fixture installation outside the verified disposable cluster'
SELECT 1 / 0 AS refused;
\endif
