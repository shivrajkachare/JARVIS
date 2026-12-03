# Isolated Identity PostgreSQL acceptance

## Resume V1 as the private checkout owner

Use ordinary Windows PowerShell under the approved local SID ending in 1003. The owner confirmed the private checkout at `C:\Users\91883_fguq5ef\Documents\JARVIS-isolated`. At revision `ef331cf5ad47b9da03490e31d5d2e99a6a33bb8e`, offline Maven and Flyway checks, TLS preparation and cluster initialization passed. The runner reported a startup timeout, while the log showed readiness and the owner independently verified PID 15492 using the isolation guard. The owner then verified fast shutdown, PID exit, PID-file removal, both proposed ports free and clean control state. No application migration or fixture SQL ran. The stopped root is still retained. The runner takes fresh resource samples.

Review and transfer the runner and its fixtures at a new clean commit. Set `$reviewedRevision` to the independently verified full commit SHA from that transfer. After recovering the retained run as described below, use the existing protected owner-only checkout and empty `backend\identity-security\target\identity-postgres-acceptance` directory. Keep the current ACLs. The runner authenticates the full Windows SID, requires that same SID as checkout and root owner, checks trusted ancestors, rejects elevation, and reuses the existing isolation guard.

```powershell
Set-Location -LiteralPath 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File .\scripts\Invoke-IdentityPostgresAcceptance.ps1 -ExpectedRevision $reviewedRevision -ApproveLive
```

`-ApproveLive` authorizes temporary synthetic secrets and TLS, initialization, two verified starts, V1 DDL and fixture writes, bounded interruption and commit fault simulation, backup, restore and shutdown. It also authorizes a process-only script policy for the invocation shown. Obtain a separate exact-root cleanup approval to add `-CleanupRoot 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated\backend\identity-security\target\identity-postgres-acceptance'` to that invocation. Without it, the runner retains the stopped cluster, keys and dump privately. The switch authorizes cleanup on success only. Reprovision an empty approved root before a new run if it was removed. Never run Maven clean while acceptance artifacts exist.

The preflight requires PostgreSQL 18.7 binaries in the installation used by the guard, Git's OpenSSL 3, `JAVA_HOME` for JDK 21, the cached pinned Maven Wrapper 3.10.2 distribution, and offline Identity, Surefire, dependency plugin and Flyway dependencies. Maven writes into the private module's ignored `target\maven-repository` and reads the owner's `.m2\repository` as a tail. If needed, copy an owner-reviewed Maven Central cache, including its provenance metadata, from the primary checkout into the private module's cache before starting. A cache miss stops before provisioning. The runner does not download or alter repository provenance. It resolves the plugin and invokes an intentional pgJDBC socket-factory failure to verify the Flyway goal is executable offline before any database socket can open. The runner requires at least 2 GiB of free disk for the cluster and backup, 640 MiB available RAM, pages input/s at most 50 and commit below 85% on both samples. It uses one 192 MiB Maven/test JVM at a time and verifies IPv4 and IPv6 exclusions for both proposed ports.

Expect sanitized `CHECK`, `RESOURCE`, `START` and `STOP` records. Exit 0 requires the final `PASS Identity PostgreSQL V1 acceptance` line with the exact revision and run marker. Resource reporting includes startup duration, postmaster working set and lifetime peak, cumulative CPU and peak sampled CPU share of host capacity. The report covers the postmaster process. The V1 tests exercise exact TLS/SCRAM identity, scoped roles, migration history, denied auth and access, constraints, concurrent grants/disable, required-audit rollback, tagged client interruption, synthetic lost commit acknowledgment with fresh-session reconciliation, JDBC outage, restart persistence and logical restore within the disposable cluster.

Exit 1 reports a stage, reason and lifecycle. A write failure or timeout can represent a committed operation. Preserve the run and reconcile it before authorizing another attempt. The fixture injects SQLSTATE 08007 after a real commit and separately closes the tagged connection before commit. It checks the expected state and request-scoped audit via new verified sessions. A real connection-loss incident remains separate. If startup or process identity is uncertain, the runner executes no SQL or shutdown request against that process. Review the private marker, server log, postmaster metadata and listener ownership as the owner. Before a separate recovery shutdown, independently rerun the existing guard with `-VerifyRunning` and verify the exact PID, directory and port. Any unverified shutdown or unexpected artifact blocks cleanup. Keep retained logs, dump and keys inside the private root.

The retained `recovery.dpapi` bundle contains generated credentials encrypted for the approved Windows user. Its DPAPI entropy is the ASCII UUID in `run-id.txt`. Any separately approved forensic recovery must use the same owner and verified disposable endpoint and keep decrypted values in memory. Keep `bootstrap.pw` limited to initialization and clear decrypted process inputs on exit.

### Recover the stopped run and start a fresh acceptance

Windows PostgreSQL 18.7 launches the postmaster through a background command shell and explicitly inherits the controller's standard handles. Even with `-l`, the shell can keep a redirected pipe open after the controller exits. The synthetic Windows regression reproduced that behavior. The old timeout message cannot identify which wait expired in the live run. The corrected runner creates no redirected pipes for `pg_ctl` start or stop, checks the direct exit code within the existing deadline, retains server output in the private log, and still requires process and listener identity before SQL. Captured native commands distinguish `native-process-timeout`, `native-stream-timeout` and `native-stdin-timeout`. Restart uses verified shutdown, the outage probe and the same guarded startup. [PostgreSQL 18.7 Windows launcher source](https://raw.githubusercontent.com/postgres/postgres/REL_18_7/src/bin/pg_ctl/pg_ctl.c)

After the verified local transfer below, obtain separate approval to move the exact retained root to the archive path, create the new root with the existing ACL, and run live acceptance. The historical PID is `15492`. The owner confirmed it exited, the PID file was removed, the two proposed ports were free, and cluster control state was clean. Recovery subsequently stopped before moving files.

The retained verifier identifies the registered PostgreSQL service by its service name, exact executable and data paths, NetworkService account, and session-zero process tree. It accepts the CIM SID lookup's explicit access-denied result only for that corroborated tree. Conflicting ownership, inaccessible shells, shell launch payloads, and uncertain or changing process identities block recovery. Close other acceptance shells and owner-controlled background launchers throughout the sequence. The two evidence snapshots bracket the previous-PID, PID-file, proposed port and cluster control checks. [Windows process properties and PID reuse](https://learn.microsoft.com/windows/win32/cimwin32prov/win32-process)

In ordinary Windows PowerShell as the private checkout owner, continue in the same session used for transfer. Run the first block and use its output to obtain the exact-path approvals.

```powershell
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
$marker = [guid]'3d98219f-8949-4504-b56e-6625ab60efad'
$root = Join-Path (Get-Location).Path 'backend\identity-security\target\identity-postgres-acceptance'
$archive = "$root-retained-$marker"
$root
$archive
```

After the exact-path approvals and separate live approval, run the next block. Stop on any unexpected prompt, failure or missing expected output. Keep the archive stopped because its configuration contains the original absolute paths. The populated Maven cache stays in its existing sibling directory. Never run Maven clean while either root exists.

```powershell
if (Test-Path -LiteralPath $archive) { throw 'Archive destination already exists.' }
$expectedPass = "PASS retained root verified stopped run=$marker"
$verification = @(powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File .\scripts\Invoke-IdentityPostgresAcceptance.ps1 -ExpectedRevision $reviewedRevision -VerifyRetainedRoot $root -RetainedMarker $marker -RetainedPid 15492)
$verificationExit = $LASTEXITCODE
$verification
if ($verificationExit -ne 0 -or $expectedPass -cnotin $verification) { throw 'Retained-run verification failed.' }
$acl = Get-Acl -LiteralPath $root
[IO.Directory]::Move($root, $archive)
if ((Get-Acl -LiteralPath $archive).Sddl -cne $acl.Sddl) { throw 'Archive security descriptor changed.' }
[void][IO.Directory]::CreateDirectory($root, $acl)
if ((Get-Acl -LiteralPath $root).Sddl -cne $acl.Sddl) { throw 'Fresh root security descriptor differs.' }
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File .\scripts\Invoke-IdentityPostgresAcceptance.ps1 -ExpectedRevision $reviewedRevision -ApproveLive
if ($LASTEXITCODE -ne 0) { throw 'Live run failed. Preserve both roots and review the reported stage.' }
```

Expect `PASS retained root verified stopped run=3d98219f-8949-4504-b56e-6625ab60efad` before the move. If the move succeeds and fresh root creation or verification fails, leave the archive in place and arrange owner verification of the empty root before retrying. Live success requires two verified starts, the JDBC and restore results, `STOP verified`, `RETAIN private disposable artifacts` and the final revision-bound acceptance line with the new run UUID. Omit `-CleanupRoot`.

#### If process metadata is still inconclusive

Keep the retained root in place. If the ordinary owner verifier reports `retained-process-evidence-unavailable`, `retained-process-identity-unresolved` or `retained-process-evidence-changed`, inspect only the registered service and candidate process metadata. Run this block in ordinary owner Windows PowerShell from the private checkout. With separate approval for read-only elevation, an administrator may repeat only this diagnostic block if visibility is insufficient. Review any full paths and command lines privately. Stop if a candidate stays unresolved. Continue the recovery sequence only after the ordinary owner verifier passes.

```powershell
$ErrorActionPreference = 'Stop'
Get-CimInstance Win32_Service -Filter "Name='postgresql-x64-18'" -OperationTimeoutSec 8 |
    Select-Object Name, State, StartName, ServiceType, ProcessId
$filter = "Name='postgres.exe' OR Name='pg_ctl.exe' OR Name='cmd.exe' OR Name='services.exe'"
Get-CimInstance Win32_Process -Filter $filter -OperationTimeoutSec 8 | ForEach-Object {
    $owner = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -OperationTimeoutSec 8
    [pscustomobject]@{
        Name = $_.Name
        Id = $_.ProcessId
        Parent = $_.ParentProcessId
        Session = $_.SessionId
        Created = $_.CreationDate
        OwnerLookup = $owner.ReturnValue
        Sid = $owner.Sid
        PathAvailable = [bool]$_.ExecutablePath
        CommandAvailable = [bool]$_.CommandLine
        MentionsDisposableRoot = $_.CommandLine -match 'identity-postgres-acceptance'
    }
}
```

### Commit and transfer the reviewed runner locally

Use owner Windows PowerShell in `D:\JARVIS`. Start with an empty Git index. Stage only the listed files and review the staged diff. Stop on any unexpected prompt. Keep the pending Task/Desktop and Kafka work outside this commit.

```powershell
Set-Location -LiteralPath 'D:\JARVIS'
$baseRevision = '44faedc7df731670c28896fd288fd8876eb32fb8'
if ((git rev-parse HEAD).Trim() -cne $baseRevision) { throw 'Unexpected primary revision.' }
git diff --cached --quiet
if ($LASTEXITCODE -ne 0) { throw 'Review the existing index before staging.' }
$expectedPaths = @('docs/identity-postgres-acceptance.md', 'scripts/IdentityPostgresProcessIdentity.ps1',
    'scripts/Invoke-IdentityPostgresAcceptance.ps1', 'scripts/tests/Test-IdentityPostgresAcceptance.ps1')
git add -- $expectedPaths
if ($LASTEXITCODE -ne 0) { throw 'Cannot stage the recovery correction.' }
git diff --cached --check
if ($LASTEXITCODE -ne 0) { throw 'Fix the staged diff before committing.' }
git --no-pager diff --cached
```

After explicit commit approval and staged review, transfer the exact commit locally. The private checkout must be clean.

```powershell
git commit -m "Classify Windows service processes during Identity PostgreSQL recovery"
if ($LASTEXITCODE -ne 0) { throw 'Commit failed.' }
$reviewedRevision = (git rev-parse HEAD).Trim()
if ($LASTEXITCODE -ne 0 -or $reviewedRevision -notmatch '^[0-9a-f]{40}$') { throw 'Cannot read the reviewed revision.' }
Set-Location -LiteralPath 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
if (git status --porcelain) { throw 'Private checkout has pending changes.' }
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect the private checkout.' }
git fetch 'D:\JARVIS' $reviewedRevision
if ($LASTEXITCODE -ne 0 -or (git rev-parse FETCH_HEAD).Trim() -cne $reviewedRevision) { throw 'Transfer verification failed.' }
if ((git rev-list --parents -n 1 FETCH_HEAD).Trim() -cne "$reviewedRevision $baseRevision") { throw 'Unexpected parent revision.' }
$transferredPaths = @(git diff-tree --no-commit-id --name-only -r FETCH_HEAD)
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect the transferred paths.' }
if (Compare-Object $expectedPaths $transferredPaths -CaseSensitive) { throw 'Unexpected paths in the transferred commit.' }
$transferredPaths
git switch --detach $reviewedRevision
if ($LASTEXITCODE -ne 0 -or (git rev-parse HEAD).Trim() -cne $reviewedRevision) { throw 'Private HEAD verification failed.' }
if (git status --porcelain) { throw 'Transferred checkout has pending changes.' }
if ($LASTEXITCODE -ne 0) { throw 'Cannot verify the transferred checkout.' }
```

Expect the four staged paths in the transferred commit listing and a clean detached checkout at the reviewed full SHA.


### Offline validation

From the transferred private checkout in ordinary owner PowerShell, use the populated cache for the offline-only runner entry point. The command is noninteractive and takes fresh resource samples.

```powershell
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File .\scripts\Invoke-IdentityPostgresAcceptance.ps1 -ValidateOffline
```

Expect the offline Identity test summary, dependency resolution, and `PASS Flyway info reached the expected pgJDBC socket-factory rejection (exit 1)`. The runner itself must exit 0 and report `lifecycle=never-started`. The probe uses the same profile, V1 target, owner-role initialization and migration path as live acceptance. pgJDBC must identify the deliberately nonexistent socket factory before opening a connection. This mode performs no PostgreSQL lifecycle operation or SQL. The live entry point still requires its separate approval and all existing gates.

At the owner-side baseline, Maven Central preparation, the eight-test Identity smoke, and Flyway plugin dependency resolution succeeded. Flyway `info` then rejected the profile's custom `flyway.jackson.version` property before reaching pgJDBC. The correction renames it to `jarvis.identity.migration.jackson.version` and retains Flyway 12.11.0, pgJDBC 42.7.15 and the Jackson 3.1.9 security overrides. The foundation suite guards project POM and profile properties against new `flyway.*` declarations. The inherited Spring Boot Flyway version remains aligned with its managed plugin and module.

The owner subsequently passed the offline Identity and Flyway checks, including the expected socket-factory rejection, at revision `ef331cf5ad47b9da03490e31d5d2e99a6a33bb8e`. Reuse the populated owner cache for the live entry point. It repeats its own dependency preflight before provisioning.

The existing Python 3.12 POC virtual environment ran `infrastructure/kafka-poc/python-client/.venv/Scripts/python.exe -B scripts/tests/test_foundation_contracts.py`. All six foundation checks passed, exit 0.

Windows PowerShell 5.1 ran the test file through `Parser.ParseFile(...).GetScriptBlock()` in the existing shell. Eleven orchestration scenarios passed with exit 0, including approval and dependency rejection, startup and ownership failure, uncertain writes, and unverified shutdown. The fixture also checked native exit and timeout handling, SCRAM formatting, path and connection derivation for both checkouts, and cleanup refusal. Java 21 `javac -J-Xmx96m --release 21` compiled the extended fixture with the cached dependencies, exit 0. In that earlier sandbox run, Maven `-o -B -ntp -C -Pidentity-migration-tooling flyway:info` exited 1 while resolving the Spring Boot parent. Live PostgreSQL acceptance is pending.

## Historical manual procedure and acceptance criteria

### Resume validation

The subsequent run under the approved isolated development policy compiled the existing harness without source changes. Explicit selection with `-Dtest=IdentityPostgresIT -Djarvis.identity.acceptance=false` returned Maven exit 1 with the expected opt-in assertion in setup, before any connection attempt. The ordinary isolated Identity build and all six foundation contract checks passed. This verifies the offline preparation checkpoint. Live prerequisites, process ownership, migrations, and PostgreSQL acceptance cases remain open. See the [development resource decision and commands](identity-credential-foundation.md#validation).

During the earlier 2 December 2026 attempt, the strict resource gate exited 9 and Maven did not run. The lightweight offline contract checks passed all six tests with `py -3.12 -B scripts/tests/test_foundation_contracts.py` (exit 0). Windows PowerShell parsed the isolation guard with zero errors.

| Local time | Available RAM | Pages input/s | Commit |
| --- | ---: | ---: | ---: |
| 12:58:33 | 1,304.65 MiB | 3,033 | 70% |
| 12:58:38 | 1,192.43 MiB | 1,609 | 70% |

The fixed ignored test root was absent. Read-only ACL checks under the current user found seven allow entries outside the guard's approved principals on the workspace `target` parent, one on Local AppData and three on Temp. Neither external location is the approved workspace test path. These checks did not identify an eligible root.

The effective Windows PowerShell policy was `Restricted`, with every configured scope `Undefined` and no Internet-zone marker on the guard. Subject to host approval, `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File D:\JARVIS\scripts\Test-IdentityPostgresIsolation.ps1` is a candidate per-process invocation. Its policy ends with the child process and does not override Group Policy. This invocation was assessed without executing it or changing a policy. [Microsoft execution policy documentation](https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.core/about/about_execution_policies?view=powershell-5.1)

### Preconditions

Run from `D:\JARVIS` in a non-administrator PowerShell session. Approve the private root and execution context, test-secret custody, initialization and startup, migration and SQL fixture writes, bounded fault injection, backup and restore, and exact-root cleanup before the corresponding steps. The ignored path is `backend/identity-security/target/identity-postgres-acceptance`. The root must already exist, be empty, belong to the current account and grant access only to that account, SYSTEM and Administrators. Verify that untrusted principals cannot replace the root or alter its contents via parent permissions. The script checks ACLs, rejects reparse points and checks the proposed ports. Do not run Maven clean while the root exists.

Before startup and before the Java run with PostgreSQL idle, take two Windows CIM samples five seconds apart. Both must show available physical RAM at least 640 MiB, PagesInputPersec at most 50, and PercentCommittedBytesInUse below 85. Keep one PostgreSQL process and one test slice at a time, use 192 MiB maximum heaps for Maven and Surefire, and verify disk capacity for data, one dump and a second logical database before provisioning. Record startup, idle and peak CPU and memory. Stop safely if the gate fails or filesystem, process or socket identity is uncertain. [Runtime profiles](runtime-profiles.md)

### 1. Private TLS material and cluster

After approval, run `scripts\Test-IdentityPostgresIsolation.ps1` and verify port exclusions again. Use the existing OpenSSL under Git's `usr\bin`. Allocate a fresh UUID marker in `run-id.txt`, written as ASCII with no other values. Store a distinct synthetic bootstrap password in an approved private password file `bootstrap.pw` as one ASCII line. Provision other distinct credentials via a protected prompt or secret injector. Avoid console echo, command-line passwords, persisted shell history, build diagnostics and shared secret files.

```powershell
$root = Join-Path (Get-Location) 'backend/identity-security/target/identity-postgres-acceptance'
$data = Join-Path $root 'data'
$pg = 'C:/Program Files/PostgreSQL/18/bin'
$openssl = Join-Path (Split-Path (Split-Path (Get-Command git.exe).Source)) 'usr/bin/openssl.exe'
$runId = [guid]::NewGuid().ToString()
Set-Content -LiteralPath (Join-Path $root 'run-id.txt') -Value $runId -Encoding ascii
& $openssl req -x509 -newkey rsa:3072 -noenc -days 2 -sha256 -subj '/CN=JARVIS disposable acceptance CA' -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign,cRLSign' -keyout "$root/ca.key" -out "$root/ca.crt"
& $openssl req -new -newkey rsa:3072 -noenc -subj '/CN=jarvis-identity-acceptance' -keyout "$root/server.key" -out "$root/server.csr"
@('basicConstraints=critical,CA:FALSE','keyUsage=critical,digitalSignature,keyEncipherment','extendedKeyUsage=serverAuth','subjectAltName=IP:127.0.0.1') | Set-Content -LiteralPath "$root/server.ext" -Encoding ascii
& $openssl x509 -req -in "$root/server.csr" -CA "$root/ca.crt" -CAkey "$root/ca.key" -CAcreateserial -days 2 -sha256 -extfile "$root/server.ext" -out "$root/server.crt"
& "$pg/initdb.exe" -D $data --username=identity_accept_boot --auth=scram-sha-256 "--pwfile=$root/bootstrap.pw" --locale=C --encoding=UTF8
```

Stop at the first nonzero exit. For `$data/postgresql.conf` append the following reviewed values, substituting forward-slash absolute paths under the private root and the generated UUID. Keep PostgreSQL crash-safety defaults enabled. Replace only `$data/pg_hba.conf` before startup with the HBA below. Review ownership and paths before `pg_ctl`. No service registration or host configuration change is part of this procedure. [PostgreSQL TLS](https://www.postgresql.org/docs/18/ssl-tcp.html) · [PostgreSQL HBA](https://www.postgresql.org/docs/18/auth-pg-hba-conf.html)

```ini
listen_addresses = '127.0.0.1'
port = 15432
ssl = on
ssl_cert_file = '<private root>/server.crt'
ssl_key_file = '<private root>/server.key'
ssl_min_protocol_version = 'TLSv1.2'
password_encryption = 'scram-sha-256'
search_path = 'pg_catalog'
shared_buffers = '32MB'
max_connections = 12
work_mem = '1MB'
maintenance_work_mem = '16MB'
max_parallel_workers = 0
statement_timeout = '15s'
lock_timeout = '4s'
idle_in_transaction_session_timeout = '30s'
jit = off
jarvis.acceptance_id = '<run-id>'
```

```text
hostssl all identity_accept_boot 127.0.0.1/32 scram-sha-256
hostssl jarvis_identity_acceptance identity_accept_migrate,identity_accept_app,identity_accept_observer,identity_accept_backup,identity_accept_foreign 127.0.0.1/32 scram-sha-256
hostssl jarvis_wrong_acceptance identity_accept_foreign,identity_accept_app 127.0.0.1/32 scram-sha-256
host all all 0.0.0.0/0 reject
host all all ::/0 reject
```

Start with `& "$pg/pg_ctl.exe" -D $data -l "$root/server.log" -w -t 30 start`. Run `scripts\Test-IdentityPostgresIsolation.ps1 -VerifyRunning` before client operations. It compares PID, exact executable, data-directory argument, start time, owner SID and the sole proposed listener. If startup or verification fails, preserve sanitized evidence and verify ownership before considering shutdown. A port responding is insufficient.

### 2. Roles, migration and fixture install

Use `psql.exe -X -v ON_ERROR_STOP=1 --dbname=$connection`, with a connection string composed explicitly of `host=127.0.0.1 hostaddr=127.0.0.1 port=15432 dbname=<approved database> user=<approved role> sslmode=verify-full sslrootcert='<private root>/ca.crt' channel_binding=require require_auth=scram-sha-256 connect_timeout=3 gssencmode=disable`. Verify the exact endpoint, current database and role, marker, and TLS via `pg_stat_ssl` before writes. Use a protected password prompt or private passfile and `-w` for batch operations. Never reuse an existing PostgreSQL password or inherited service alias. Reject externally supplied endpoint overrides. [libpq TLS](https://www.postgresql.org/docs/18/libpq-ssl.html)

As `identity_accept_boot` in disposable `postgres`, verify the target, then execute the following. Use `\password <role>` to set each login's distinct synthetic password with a protected prompt. The object owner has no login.

```sql
CREATE ROLE identity_accept_owner NOLOGIN;
CREATE ROLE identity_accept_migrate LOGIN NOINHERIT;
CREATE ROLE identity_accept_app LOGIN;
CREATE ROLE identity_accept_observer LOGIN;
CREATE ROLE identity_accept_backup LOGIN;
CREATE ROLE identity_accept_foreign LOGIN;
GRANT identity_accept_owner TO identity_accept_migrate WITH INHERIT FALSE, SET TRUE;
CREATE DATABASE jarvis_identity_acceptance OWNER identity_accept_boot;
CREATE DATABASE jarvis_wrong_acceptance OWNER identity_accept_boot;
REVOKE CONNECT, TEMPORARY ON DATABASE postgres, template1, jarvis_identity_acceptance, jarvis_wrong_acceptance FROM PUBLIC;
GRANT CONNECT ON DATABASE jarvis_identity_acceptance
    TO identity_accept_migrate, identity_accept_app, identity_accept_observer, identity_accept_backup;
GRANT CONNECT ON DATABASE jarvis_wrong_acceptance TO identity_accept_foreign;
```

Reconnect as bootstrap to the exact Identity database. Run `REVOKE ALL ON SCHEMA public FROM PUBLIC;` and `CREATE SCHEMA identity AUTHORIZATION identity_accept_owner;`. In the foreign database revoke public schema access and create only an inert control table if needed. Verify that migration login can assume only the intended owner and that runtime cannot assume it.

After migration approval set process-scoped `FLYWAY_URL` to the fixed JDBC URL for `127.0.0.1:15432/jarvis_identity_acceptance` with `sslmode=verify-full`, URL-encoded `sslrootcert`, `gssEncMode=disable`, `requireAuth=scram-sha-256`, `channelBinding=require`, `connectTimeout=3`, and `socketTimeout=30`. Inject `FLYWAY_USER=identity_accept_migrate` and its password privately for that invocation only. Review effective inputs, especially config files and overrides. Run the backend wrapper with `-o -B -ntp`, the [ignored cache arguments](identity-persistence.md#validation), `-f backend/identity-security/pom.xml -Pidentity-migration-tooling`, and the following arguments as separate operations, with a 60-second outer deadline per invocation.

- For the existing V1 harness, use `'-Dflyway.target=1' '-Dflyway.initSql=SET ROLE identity_accept_owner' '-Dflyway.locations=filesystem:D:/JARVIS/backend/identity-security/src/main/resources/db/migration' flyway:migrate`.
- Use the same arguments with `flyway:validate`, then `flyway:info`. Require one successful V1 and inspect that history and all tables belong to the non-login owner. Clear Flyway inputs from the test process after use.

As the verified bootstrap login in the Identity database, run `psql -X -v ON_ERROR_STOP=1 -v "run_id=$runId" --dbname=$connection -f scripts/tests/identity-postgres-fixtures.sql`. The script checks database, bootstrap login, exact loopback port, marker and TLS before any writes. It grants scoped access, creates synthetic test actors, and installs a fixture-only trigger that rejects a reserved request UUID. The test can disable one seeded actor. Use a fresh disposable run for a full rerun. [Identity schema and role model](identity-persistence.md)

### 3. Test sequence and expected outcomes

Limit client authentication tests to a three-second connect deadline per attempt and verify the expected reason. Use `psql` with the explicit connection parameters above. In the JDBC step privately inject `JARVIS_IDENTITY_TEST_APP_PASSWORD` and `JARVIS_IDENTITY_TEST_OBSERVER_PASSWORD`, then run after the resource gate and `-VerifyRunning` guard. The test is excluded by ordinary Surefire naming conventions.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx192m'
$repo = '-Dmaven.repo.local=D:/JARVIS/backend/identity-security/target/maven-repository'
$tail = "-Dmaven.repo.local.tail=$HOME/.m2/repository"
.\backend\mvnw.cmd -o -B -ntp $repo $tail -f backend/identity-security/pom.xml '-DargLine=-Xms64m -Xmx192m' '-Dtest=IdentityPostgresIT' '-Djarvis.identity.acceptance=true' test
```

The harness accepts no configurable endpoint. Every acquired connection verifies TLS, database, role, IP, port and the private random run marker. It uses three-second connect and eight-second socket timeouts, 45 seconds per test, and two workers for the race tests. Clear the credential environment from the test shell afterward.

| Cases | Entry point and expected result | Cleanup or stop condition |
| --- | --- | --- |
| PG-01 valid and invalid authentication | `psql` with correct role and password. Check TLS and role. Retry with a wrong synthetic password and expect `28P01`. With correct CA, set host to `localhost` and keep `hostaddr=127.0.0.1` to require wrong SAN rejection. Verify non-TLS rejection with the server's HBA and a synthetic client that supplies no password. Correctly authenticate the foreign login to its own database, then use the correct app and foreign credentials against each other's databases and require CONNECT denial. | Close every session. Stop if an invalid client connects, or if the reason cannot be distinguished from an unrelated connectivity error. |
| PG-02 migration and schema | Run Flyway migrate, validate and info as above. As runtime, run `CREATE TABLE identity.denied_probe(id int)`, `SET ROLE identity_accept_owner`, and `SELECT * FROM identity.flyway_schema_history` in separate sessions and require `42501`. As owner, use isolated transactions with rollback to try duplicate role and permission codes (`23505`), missing role or permission links (`23503`), and malformed codes (`23514`). The JDBC suite additionally tests invalid account ID and inactive assignment. | Never commit a negative probe. Abort if a forbidden operation succeeds. A later upgrade fixture is needed when a successor to V1 exists. |
| Identity JDBC, SAFE-04 and authorization portions of REST-04 / SAFE-02 | Run `IdentityPostgresIT`. Expect one winner for duplicate provisioning and role grants, one audit per accepted change, successful disable clearing roles, rejection of a stale disabled actor, and zero state change or audit success on synthetic SQLSTATE `P0001` for every mutation type. The target disable race allows either valid serialization order. An additional controlled actor-disable race should record the observed winner and require no grant evaluated after disable commits. | Use a fresh cluster for a full rerun. Retain only scoped counts, results and SQLSTATEs. Runtime must never read audit directly. |
| Interruption and rollback | In a tagged, runtime-only `psql` session, `BEGIN`, insert one new synthetic pending account and record `pg_backend_pid()`. Within 20 seconds confirm the exact database, user and application tag in bootstrap `pg_stat_activity`, then close the client without COMMIT, or separately authorize terminating only that verified backend using `pg_terminate_backend`. Confirm from a fresh session that both the mutation and any audit row are absent. For outage, stop the verified disposable cluster using the procedure below, confirm an explicit Identity JDBC probe fails within its connection deadline, restart and check the preceding committed record and its audit. | Re-run identity verification after restart. Unexpected uncommitted effects fail the test. Never target a backend by PID alone. |
| Ambiguous commit reconciliation | In a disposable one-off JDBC test wrapper, delegate `Connection.commit()` and inject a synthetic `SQLException` with SQLSTATE `08007` after it returns. Use a unique request UUID known before the write. On failure open a new verified observer/runtime connection and require one matching success audit and the expected state, with no retry. For the pre-commit variant close before commit and confirm neither row exists. This planned client simulation is distinct from a real network acknowledgment loss. | Stop on contradictory evidence. Log request and action IDs only and retain the fixture until reconciled. Production replay coordination remains pending. |
| PG-04 Identity backup and restore | Replace only the database and role in the verified libpq parameters for `pg_dump.exe --format=custom --file=<private root>/identity.dump --dbname=<source backup connection>`. As verified bootstrap in disposable `postgres`, run `CREATE DATABASE jarvis_identity_restore_acceptance TEMPLATE template0 OWNER identity_accept_boot;` then `REVOKE CONNECT, TEMPORARY ON DATABASE jarvis_identity_restore_acceptance FROM PUBLIC;`. Use `pg_restore.exe --exit-on-error --single-transaction --dbname=<restore bootstrap connection> <private root>/identity.dump`, preserving ACL and ownership. Compare source and target Flyway history/checksum, state and audit counts, owners, and effective grants. Use a 60-second outer deadline for each utility with the synthetic fixture. | Preserve the restricted archive only as authorized. Independent-cluster role recovery, later replay and production restore are separate acceptance work. |

### V2 credential acceptance

Keep the existing V1 harness and its audit fixture. After its baseline has been recorded, separately authorize upgrading the same disposable database to V2 or create a fresh V2 fixture. Use the reviewed Flyway command with target 2 for the upgrade. Confirm V1 history and rows survived and V2 history, ownership, action constraints, trigger and effective privileges match the design. Apply the additional narrowly scoped credential, bootstrap and function grants documented in [Identity persistence](identity-persistence.md#credential-persistence). Confirm runtime cannot erase the bootstrap marker and the backup identity can read the new tables only within its approved scope.

For PG-02, exercise duplicate credential IDs, missing account FKs, invalid verifier shapes and negative revisions. Use distinct database connections to race two bootstraps with different identities, an ordinary account insert against bootstrap, two rehashes of the same revision, and account disablement against authentication completion. Require one bootstrap and one revision winner, deny stale and disabled completion, and check audit rows from the separate audit identity. For SAFE-04, reject the required success audit using only the disposable trigger and verify from a separate connection that account, verifier, marker and audit writes rolled back as applicable. For PG-04, restore credentials, revisions, timestamps and the consumed marker with reviewed grants. Never enable recovered session or credential authority until the later session-invalidation and recovery checks pass. The current Java JDBC fakes do not execute these live tests.

### 4. Recovery and cleanup

Stop admitting clients, close sessions, and run `scripts\Test-IdentityPostgresIsolation.ps1 -VerifyRunning`. Only after an exact match, run `& "$pg/pg_ctl.exe" -D $data -m fast -w -t 30 stop`. Recheck that the recorded PID exited and both proposed listener ports are free. Fast shutdown rolls back active transactions. Preserve the private root if shutdown or identity is uncertain. A recovery start reuses the same verified data directory, certificate and run marker, then repeats ownership checks. Do not auto-delete any path. A separate cleanup approval must name the canonical root, confirm no process, reparse point or other files are in scope, and cover test keys, credentials, dump and cluster data. Close the disposable test shell to clear inherited credential values.

The Identity portions of PG-01, PG-02 and PG-04 and the required-audit part of SAFE-04 are eligible in principle after these prerequisites pass. The locked account-policy checks provide partial authorization evidence. Full REST-04/05, SAFE-01/02/04, application readiness and replay, PostgreSQL acceptance for the other services, Phase 3.5 service lifecycle, and Phases 3.16–3.17 remain open. A standalone process on this host does not satisfy the Windows service lifecycle procedure. [Acceptance matrix](foundation-integration-tests.md)

If a private location or permitted execution context is unavailable, use an independently approved host for the live tests. Independently authorized Phase 4.3 offline work could cover the password-verifier interface, synthetic Argon2id verification and rehash policy, generic authentication failure responses, throttling and contention tests with a fake clock and persistence port, and controlled bootstrap/recovery policy tests. Real credential creation and provisioning, transaction/audit acceptance and permanent-laptop resource tuning still require their own gates.
