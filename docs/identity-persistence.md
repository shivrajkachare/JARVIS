# Phase 4.2 Identity persistence foundation

The Phase 4.2 offline persistence foundation has passed final review. The running service remains health-only. Live PostgreSQL acceptance and production authority wiring remain pending.

## Persistence dependencies

Identity uses Spring Framework JDBC and transaction support 7.1.0 from the existing Spring Boot 4.2.0 dependency management. `JdbcTemplate` binds parameters and maps results. `JdbcTransactionManager` and `TransactionTemplate` give a security-state write and its required audit insert one explicit transaction. The schema is small and the lock order and SQL updates are important to security. JDBC keeps those decisions visible and avoids introducing entity lifecycle, lazy loading, and persistence-context behavior from JPA. There is no connection pool or Boot JDBC starter in the current runtime. [Spring Boot 4.2.0](https://spring.io/blog/2026/11/19/spring-boot-4-2-0-available-now/) · [Spring JDBC](https://docs.spring.io/spring/reference/data-access/jdbc.html)

The PostgreSQL driver is pinned in Identity to 42.7.15. The Boot BOM's 42.7.14 addresses earlier authentication and byte-stream issues. 42.7.15 includes subsequent SQL-escape parser, catalog qualification and GSS privacy fixes. The upstream Spring and Redgate advisories and release notes were reviewed for the selected components. This review is limited to identifiable advisories for this dependency choice. Reassess the actual deployment classpath and current advisories before live enablement. [pgJDBC security](https://jdbc.postgresql.org/security/) · [pgJDBC 42.7.15](https://jdbc.postgresql.org/changelogs/2026-11-23-42.7.15-release/) · [Spring security advisories](https://spring.io/security) · [Flyway release notes](https://documentation.red-gate.com/flyway/release-notes-and-older-versions/release-notes-for-flyway-engine)

The opt-in `identity-migration-tooling` Maven profile declares Flyway Maven plugin and PostgreSQL support module 12.11.0 from the Boot BOM, with pgJDBC 42.7.15. It binds no Maven lifecycle goal and adds no Flyway runtime dependency. It sets the default schema to `identity`, disables schema creation, and keeps Flyway clean disabled. Redgate lists PostgreSQL 18 as supported and requires its PostgreSQL module. The project inventory records PostgreSQL 18.7 on the temporary laptop. The exact migration combination still requires isolated execution against PostgreSQL 18. [Flyway Maven plugin](https://documentation.red-gate.com/flyway/reference/usage/maven-goal) · [Flyway PostgreSQL support](https://documentation.red-gate.com/flyway/reference/database-driver-reference/postgresql-database) · [Data ownership](data-ownership.md)

Plugin resolution initially exposed Jackson 3.1.4. The profile aligns its TOML, core and databind modules to the published 3.1.9 patch release, which includes security fixes after 3.1.4. `maven-dependency-plugin:3.11.0:resolve-plugins` with `-Pidentity-migration-tooling` and `-DincludeArtifactIds=flyway-maven-plugin` verified those artifacts and Flyway core 12.11.0. The final resolution ran with a project-local Maven Central-only mirror and exited 0. The initial resolution had reported HTTP 401 for ancillary repository metadata. No Flyway goal ran. [Jackson 3.1.6 fixes](https://github.com/FasterXML/jackson/wiki/Jackson-Release-3.1.6) · [Jackson 3.1.9 changes](https://github.com/FasterXML/jackson/wiki/Jackson-Release-3.1.9)

## Schema and privileges

The V1 migration targets the administrator-provisioned `identity` schema inside `jarvis_identity_security`. Flyway history belongs in that schema. The source creates six tables and supporting indexes. It contains no account or policy seed data and no grants, database or role creation, or destructive DDL.

| Table | Integrity |
| --- | --- |
| `account` | RFC variant UUIDv4 key, required lifecycle status and unique account/status pair |
| `role_definition`, `permission_definition` | Explicit, bounded catalog codes as primary keys |
| `role_permission` | Composite primary key and two local foreign keys. Reverse lookup index by permission |
| `account_role` | Composite assignment key, local role FK, and composite account FK that requires an active account. Reverse lookup index by role |
| `security_audit` | UUID event key, actor kind and actor/subject UUIDs, allowlisted action, explicit success, UTC instant mapped to `timestamptz`, optional request UUID, and a role code for grant events. Subject/time and time indexes |

Use a non-login `jarvis_identity_security_owner` for schema and objects. The separate `jarvis_identity_security_migrate` login may assume only that owner during approved maintenance. The runtime `jarvis_identity_security_app` needs effective CONNECT and schema USAGE, SELECT on account, account-role and catalog tables, INSERT on accounts and assignments, UPDATE of account status for transitions and row locking, DELETE of assignments for disablement, and INSERT-only audit access. It needs no account deletion, catalog mutation, audit SELECT/UPDATE/DELETE, Flyway history access, DDL, or owner membership. Use a separately approved identity for audit reads, retention and backup duties as applicable. Review effective privileges including PUBLIC grants and the trusted search path. No roles, credentials, privileges or database objects were provisioned in this task. [Data ownership](data-ownership.md) · [PostgreSQL privileges](https://www.postgresql.org/docs/18/ddl-priv.html)

## Application and audit boundaries

`IdentityPersistence` coordinates the operations through the internal `IdentityStore` port. `JdbcIdentityStore` implements account lookup and restoration, catalog reads, pending account insertion, guarded status changes, role insertion, and audit append. The adapter uses qualified tables and bound values. Production catalog seeding or editing has no runtime API. Changing the meaning of an assigned role can expand authority. Catalog updates therefore require separately authorized and audited maintenance with authorization writes stopped and affected assignments reviewed before resumption.

The factory uses one externally supplied Identity DataSource for both JDBC and the transaction manager. Call each mutation outside other transactions. It opens its own read-committed transaction with a five-second Spring transaction timeout. Account mutations take ordered row locks on both existing accounts, then reload role assignments and status and evaluate the current policy. If either row was absent when locking, the mutation fails closed. Updates check the expected old status. Disablement removes assignments before status update so the foreign key continues to hold. Primary keys reject duplicate accounts and role assignments. The adapter has no automatic retries. A timeout, conflict or database error escapes without a successful response. A lost commit acknowledgment must be reconciled against trusted state and audit before retry. Verify database-side lock and network timeouts when wiring production connectivity. [PostgreSQL explicit locking](https://www.postgresql.org/docs/18/explicit-locking.html) · [PostgreSQL constraints](https://www.postgresql.org/docs/18/ddl-constraints.html)

The caller must establish the actor from independently verified current authentication context. UUIDs identify rows and convey no authority. The account operation rechecks the actor's stored policy under locks. Lifecycle actions require explicit activate or disable permission. Role assignment also applies the Phase 4.1 no-self-grant, no-delegation-of-assignment-authority and permission-subset rules. Pending provisioning invokes an internal verifier inside the transaction and consumes only its current decision and operator reference. Production operator verification, one-time bootstrap policy, session freshness and revocation integration remain separate work. Reader scope and HTTP error mapping must be enforced before exposing any entry point.

A successful security mutation and its required audit record share the transaction. An audit exception propagates out of the callback and prevents a successful commit. Audit stores the action, success outcome, timestamp, stable event UUID, opaque actor and subject references and optional server request UUID. It records a role code only for an assignment. The IDs remain available as historical references even if subjects are removed under future lifecycle policy. No secret, free text, request body or database diagnostics enters these records. No failed-attempt event is written by this slice. Required denied and failed-attempt records need a separately authorized append transaction after rollback or before a rejected operation returns, with explicit outage behavior and without claiming a success outcome. Logs cannot substitute for durable audit. Retention duration, reviewer access and audited purge remain subject to approval. [Security and configuration](security-and-configuration.md) · [Error handling and logging](error-handling-and-logging.md) · [REST conventions](rest-api-conventions.md)

There is no production DataSource bean, persistence bean, transaction-manager bean, migration initializer or new route. The default runtime uses literal IPv4 loopback, health GET routes, readiness 503, and deny-all for other traffic. A synthetic invalid datasource URL and enabled Flyway property in the test context exercised the absence of auto-wiring. Future protected readiness requires verified identity, correctly scoped connectivity and validated migration state.

## Validation

All resource samples were taken on the temporary laptop on 2 December 2026 using the same Windows CIM gate as Phase 4.1. The limits were at least 640 MiB available, at most 50 pages input/s, and less than 85% commit.

| Local time | Available MiB | Pages input/s | Commit |
| --- | ---: | ---: | ---: |
| 12:00:17 | 1,481.68 | 0 | 64% |
| 12:00:22 | 1,463.46 | 0 | 64% |
| 12:03:46 | 1,457.20 | 0 | 64% |
| 12:03:51 | 1,449.42 | 0 | 64% |
| 12:04:54 | 1,687.49 | 0 | 65% |
| 12:04:59 | 1,671.60 | 0 | 66% |
| 12:05:59 | 1,714.40 | 0 | 65% |
| 12:06:04 | 1,711.49 | 0 | 65% |
| 12:08:29 | 1,731.80 | 0 | 65% |
| 12:08:34 | 1,710.17 | 0 | 65% |

From `D:\JARVIS`, Maven Wrapper 3.10.2 used 192 MiB maximum heaps for Maven and the test JVM. Resolution used Maven Central with strict checksums and the ignored project-local cache in front of the existing cache. The initial build resolved dependencies and exited 1 at compilation on invalid class-constructor syntax. After correcting the constructor and adding the missing-row lock check, the offline build compiled ten main and five test sources for Java 21 and exited 0.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx192m'
$repo = '-Dmaven.repo.local=D:\JARVIS\backend\identity-security\target\maven-repository'
$tail = "-Dmaven.repo.local.tail=$HOME\.m2\repository"
.\backend\mvnw.cmd -o -B -ntp -C $repo $tail -f backend/identity-security/pom.xml '-DargLine=-Xms64m -Xmx192m' test
py -3.12 -B scripts/tests/test_foundation_contracts.py
```

Surefire passed all 25 tests with zero failures, errors or skips. Five new tests simulate transaction orchestration, stale actor state, duplicate requests and audit rejection. Three new tests use synthetic JDBC rows or update counts for mapping and write-conflict handling. The seven foundation, eight domain and two settings tests passed. The six offline foundation checks passed, exit 0. The final rerun after the tooling dependency change passed both suites with the same totals. A static PowerShell check verified the V1 table set, key constraint markers, absence of destructive or provisioning operations, and the unbound profile. The test JVMs exited and their listeners on ports 55190 and 55258 closed. PostgreSQL connectivity, migration execution, constraint enforcement, concurrency, rollback and durability remain unverified.

## Credential persistence

Phase 4.3 adds V2. V1 is preserved. `identity.password_credential` holds one row per account with a local account FK, a bounded Argon2id encoding, nonnegative revision and UTC update timestamp. Existing accounts have no credential row by default. V2 extends the existing audit action check with `AUTHENTICATION_SUCCEEDED` and requires matching actor and subject for that action.

`identity.account_bootstrap` holds a single durable consumed marker. Its historical account reference survives any future authorized account deletion. V2 uses an advisory transaction lock shared by the bootstrap decision and a before-insert statement trigger on accounts. The trigger includes the Phase 4.2 account-only insert path. The Phase 4.3 adapter explicitly takes the same lock before rechecking operator authority, then writes the pending account, verifier, optional marker and audit together.

Credential lookup precedes hashing and holds no application write lock. Completion uses read committed, account-first row locking and a revision-guarded update. The same transaction appends required success audit even when the verifier needs no rehash. Store errors escape the transaction and are converted to generic failures without attached SQL details. Ambiguous outcomes require investigation before retry. Runtime wiring must keep JDBC bind and server parameter/error-detail capture off for verifier operations.

Deployment requires V2 and explicit credential SELECT, INSERT and column-scoped UPDATE, bootstrap marker SELECT and INSERT, and EXECUTE on `identity.lock_account_creation()` for authorized writers. Account INSERT users need the function through the trigger. Grant no runtime credential or marker deletion. The V2 source was not applied. See the [acceptance additions](identity-postgres-acceptance.md#v2-credential-acceptance).

The [OAuth persistence contract](identity-oauth-foundation.md#persistence-and-required-audit) extends the lock order to account, credential, then authorization code. A future migration and adapter must preserve V1 and V2 and provide atomic code state and audit writes. Phase 4.4 supplies the offline transaction interface.

## Outstanding live acceptance

Use a separately authorized, disposable PostgreSQL 18 environment with resource headroom, a verified database name and host, TLS trust material, reviewed schema owner and scoped runtime, migration, audit and backup identities. Use synthetic accounts, catalog and audit fixtures. Keep the temporary laptop's existing PostgreSQL outside the test.

| Existing case or additional Identity check | Expected evidence |
| --- | --- |
| PG-01 | Verify TLS identity and correct Identity connection. Reject wrong TLS identity, cross-database connection and foreign role access. Inspect grants, effective role, schema and search path. |
| PG-02 | Run Flyway V1 in the isolated Identity schema, verify history/checksum and validate a second invocation. Deny runtime DDL, catalog writes, history access and audit reads or edits. Prove no cross-service access. Reject invalid UUIDs, statuses, unknown roles/permissions, non-active assignments and duplicates through real constraints. |
| Identity concurrency, informing REST-04 and SAFE-02 | Use distinct connections with controlled overlap. Race duplicate provisioning and role assignments, actor disable against a grant, and target disable against a grant. Check one duplicate winner, policy evaluation against the lock winner's committed state, no roles on disabled targets, and consistent audit counts. |
| SAFE-04 and Identity rollback | Force a real audit insert rejection after each state-change type in the disposable database. Confirm from a separate connection that neither change nor success audit committed. Repeat successfully. Terminate an isolated test connection before commit to verify rollback and test an ambiguous acknowledgment with read-before-retry reconciliation. PG-03 remains scoped to its documented owners. |
| Identity outage and recovery | Drop access to the isolated target for a test request. Verify bounded failure without positive readiness or mutation acceptance. Restore access, verify no automatic replay of uncertain commits, and prove authorized operations can resume. |
| PG-04 | Take a scoped logical backup of the disposable source. Restore to a separate isolated target and verify history, row integrity, audit data, object owners and grants. Review revocation and restore points before authority can resume. |

Keep REST-04/05, SAFE-01/02/04 and PROC-03 open where the broader criteria remain pending. Stop test clients and verify their connections closed. Retain sanitized evidence only. Remove disposable databases and principals through the authorized isolated cleanup process after checking exact target identities. [Phase 3.16 acceptance cases](foundation-integration-tests.md)
