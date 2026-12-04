-- Called only through the runner's verified bootstrap connection.
BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY;
SET LOCAL TIME ZONE 'UTC';
SET LOCAL search_path = pg_catalog;
\echo SNAPSHOT data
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

\echo SNAPSHOT ownership
SELECT object_kind, object_name, owner_name
FROM (
    SELECT 'schema' AS object_kind, nspname::text AS object_name, pg_get_userbyid(nspowner) AS owner_name
    FROM pg_namespace WHERE nspname IN ('identity', 'public')
    UNION ALL
    SELECT 'relation', c.relname, pg_get_userbyid(c.relowner)
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'identity'
    UNION ALL
    SELECT 'function', p.oid::regprocedure::text, pg_get_userbyid(p.proowner)
    FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'identity'
    UNION ALL
    SELECT 'database', 'current', pg_get_userbyid(datdba)
    FROM pg_database WHERE datname = current_database()
) AS owners
ORDER BY object_kind, object_name;

\echo SNAPSHOT grants
SELECT object_kind, object_name, acl
FROM (
    SELECT 'schema' AS object_kind, nspname::text AS object_name,
           ARRAY(SELECT unnest(nspacl)::text ORDER BY 1)::text AS acl
    FROM pg_namespace WHERE nspname IN ('identity', 'public')
    UNION ALL
    SELECT 'relation', c.relname, ARRAY(SELECT unnest(c.relacl)::text ORDER BY 1)::text
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'identity'
    UNION ALL
    SELECT 'column', c.relname || '.' || a.attname, ARRAY(SELECT unnest(a.attacl)::text ORDER BY 1)::text
    FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = 'identity' AND a.attacl IS NOT NULL
    UNION ALL
    SELECT 'function', p.oid::regprocedure::text, ARRAY(SELECT unnest(p.proacl)::text ORDER BY 1)::text
    FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'identity'
    UNION ALL
    SELECT 'database', 'current', ARRAY(SELECT unnest(datacl)::text ORDER BY 1)::text
    FROM pg_database WHERE datname = current_database()
) AS objects
ORDER BY object_kind, object_name, acl;

\echo SNAPSHOT metadata
-- Compare database-level policy without comparing database names or OIDs.
SELECT pg_encoding_to_char(encoding), datlocprovider, datcollate, datctype
FROM pg_database WHERE datname = current_database();

SELECT c.relname, a.attname, format_type(a.atttypid, a.atttypmod), a.attnotnull,
       a.attidentity, a.attgenerated, pg_get_expr(d.adbin, d.adrelid)
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
JOIN pg_attribute a ON a.attrelid = c.oid
LEFT JOIN pg_attrdef d ON d.adrelid = c.oid AND d.adnum = a.attnum
WHERE n.nspname = 'identity' AND c.relkind = 'r' AND a.attnum > 0 AND NOT a.attisdropped
ORDER BY c.relname, a.attnum;

SELECT p.oid::regprocedure::text, md5(pg_get_functiondef(p.oid))
FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
WHERE n.nspname = 'identity'
ORDER BY 1;

\echo BEGIN_V1_CONSTRAINT_ROWS
-- JSON quoting keeps each identifier and the entire definition on one psql output line.
SELECT to_json(c.relname), to_json(k.conname), k.conenforced, k.convalidated, to_json(pg_get_constraintdef(k.oid))
FROM pg_constraint k JOIN pg_class c ON c.oid = k.conrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity'
ORDER BY c.relname, k.conname;
\echo END_V1_CONSTRAINT_ROWS

SELECT c.relname, pg_get_indexdef(c.oid)
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity' AND c.relkind = 'i'
ORDER BY c.relname;

SELECT t.tgname, t.tgenabled, pg_get_triggerdef(t.oid)
FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity' AND NOT t.tgisinternal
ORDER BY c.relname, t.tgname;

\echo SNAPSHOT privileges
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
