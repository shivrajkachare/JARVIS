-- Called only through the runner's verified bootstrap connection.
BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY;
SET LOCAL TIME ZONE 'UTC';
SELECT 'role_definition', count(*), md5(string_agg(to_jsonb(t)::text, E'\n' ORDER BY role_code))
FROM identity.role_definition t
UNION ALL
SELECT 'permission_definition', count(*), md5(string_agg(to_jsonb(t)::text, E'\n' ORDER BY permission_code))
FROM identity.permission_definition t
UNION ALL
SELECT 'role_permission', count(*), md5(string_agg(to_jsonb(t)::text, E'\n' ORDER BY role_code, permission_code))
FROM identity.role_permission t
UNION ALL
SELECT 'account', count(*), md5(string_agg(to_jsonb(t)::text, E'\n' ORDER BY account_id))
FROM identity.account t
UNION ALL
SELECT 'account_role', count(*), md5(string_agg(to_jsonb(t)::text, E'\n' ORDER BY account_id, role_code))
FROM identity.account_role t
UNION ALL
SELECT 'security_audit', count(*), md5(string_agg(to_jsonb(t)::text, E'\n' ORDER BY event_id))
FROM identity.security_audit t
UNION ALL
SELECT 'flyway_schema_history', count(*), md5(string_agg(to_jsonb(t)::text, E'\n' ORDER BY installed_rank))
FROM identity.flyway_schema_history t
ORDER BY 1;

SELECT object_name, owner_name, acl
FROM (
    SELECT nspname::text AS object_name, pg_get_userbyid(nspowner) AS owner_name,
           ARRAY(SELECT unnest(nspacl)::text ORDER BY 1)::text AS acl
    FROM pg_namespace WHERE nspname = 'identity'
    UNION ALL
    SELECT c.relname, pg_get_userbyid(c.relowner), ARRAY(SELECT unnest(c.relacl)::text ORDER BY 1)::text
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'identity'
    UNION ALL
    SELECT c.relname || '.' || a.attname, pg_get_userbyid(c.relowner), ARRAY(SELECT unnest(a.attacl)::text ORDER BY 1)::text
    FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = 'identity' AND a.attacl IS NOT NULL
    UNION ALL
    SELECT p.proname, pg_get_userbyid(p.proowner), ARRAY(SELECT unnest(p.proacl)::text ORDER BY 1)::text
    FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'identity'
) AS objects
ORDER BY object_name;

SELECT n.nspname, pg_get_userbyid(n.nspowner),
       ARRAY(SELECT unnest(n.nspacl)::text ORDER BY 1)::text
FROM pg_namespace n WHERE n.nspname = 'public';

-- Compare database-level policy without comparing database names or OIDs.
SELECT pg_get_userbyid(datdba), pg_encoding_to_char(encoding), datlocprovider, datcollate, datctype,
       ARRAY(SELECT unnest(datacl)::text ORDER BY 1)::text
FROM pg_database WHERE datname = current_database();

SELECT c.relname, k.conname, pg_get_constraintdef(k.oid)
FROM pg_constraint k JOIN pg_class c ON c.oid = k.conrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity'
ORDER BY c.relname, k.conname;

SELECT c.relname, pg_get_indexdef(c.oid)
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity' AND c.relkind = 'i'
ORDER BY c.relname;

SELECT t.tgname, t.tgenabled, pg_get_triggerdef(t.oid)
FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity' AND NOT t.tgisinternal
ORDER BY c.relname, t.tgname;

SELECT r.rolname, has_database_privilege(r.oid, current_database(), 'CONNECT'),
       has_database_privilege(r.oid, current_database(), 'TEMPORARY'),
       has_schema_privilege(r.oid, 'identity', 'USAGE'),
       has_schema_privilege(r.oid, 'identity', 'CREATE'),
       has_table_privilege(r.oid, 'identity.security_audit', 'SELECT'),
       has_table_privilege(r.oid, 'identity.security_audit', 'INSERT'),
       has_column_privilege(r.oid, 'identity.account', 'account_status', 'UPDATE'),
       has_table_privilege(r.oid, 'identity.flyway_schema_history', 'SELECT')
FROM pg_roles r
WHERE r.rolname IN ('identity_accept_app','identity_accept_observer','identity_accept_backup',
                    'identity_accept_foreign','identity_accept_migrate')
ORDER BY r.rolname;
COMMIT;
