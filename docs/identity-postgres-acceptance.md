# Isolated Identity PostgreSQL acceptance

## Resume V1 as the private checkout owner

At revision `521e9d9aabf297ca2e837d73531d6aa81b2b1742`, the owner completed offline tooling validation, root preparation, TLS verification and cluster initialization. The startup gate then rejected 123.95 Pages Input/sec after a sample of 3.19. Available memory was 1,706 and 1,739 MiB and commit usage was 72.38% and 72.40%. The owner reported `stage=startup` and `lifecycle=never-started`. Obtain this run's UUID from its protected marker. Preserve both historical archives.

Pages Input/sec measures pages read from disk to resolve hard faults. Executable images, mapped files and the paging file can contribute. A single spike establishes neither sustained memory exhaustion nor the identity of a responsible process. The earlier runner retrieved two cooked Windows counter sets five seconds apart and rejected the gate if either set exceeded a threshold. It checked counter status and finite nonnegative values but lacked an outer counter-provider deadline and duplicate or freshness checks. [Microsoft hard-fault guidance](https://learn.microsoft.com/en-gb/troubleshoot/windows-client/performance/how-to-determine-the-appropriate-page-file-size-for-64-bit-versions-of-windows) · [Counter definitions](https://learn.microsoft.com/en-us/biztalk/technical-guides/using-the-performance-analysis-of-logs-pal-tool)

Each corrected gate opens a fresh local query in a bounded child and samples every five seconds. The thresholds are at least 640 MiB available RAM, at most 50 pages input/s, and commit below 85%. Two consecutive passing sets are required. A valid failing set resets the streak. The gate has a 180-second monotonic deadline, including the counter child. Missing, invalid, stale, duplicate or inaccessible data blocks progress. A separate check requires at least 2 GiB of free disk space. This policy applies before tooling and provisioning, startup and restart, JDBC with the server running, and backup/restore. Outage JDBC keeps its verified stopped prerequisite. A gate failure with a verified running server enters the guarded shutdown path and retains evidence. No database operation is retried automatically. [Windows PowerShell 5.1 Get-Counter](https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.diagnostics/get-counter?view=powershell-5.1)

### EXECUTE THIS COMMAND

Use ordinary Windows PowerShell 5.1 as the approved owner with SID ending in 1003. The first block can start from any directory. It can resume after staging, commit, fetch or a completed transfer.

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $primary = 'D:\JARVIS'
    $private = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
    $base = '521e9d9aabf297ca2e837d73531d6aa81b2b1742'
    $paths = @(
        'docs/identity-postgres-acceptance.md',
        'scripts/Invoke-IdentityPostgresAcceptance.ps1',
        'scripts/tests/Test-IdentityPostgresAcceptance.ps1'
    )
    function Git-Checked {
        & git.exe @args
        if ($LASTEXITCODE -ne 0) { throw "Git failed with exit $LASTEXITCODE." }
    }
    function Assert-DeliveryPaths($Actual) {
        if (@($Actual).Count -ne $paths.Count -or (Compare-Object $paths $Actual -CaseSensitive)) {
            throw 'Unexpected delivery paths.'
        }
    }
    function Assert-DeliveryRevision($Ref) {
        if ((Git-Checked rev-list --parents -n 1 $Ref).Trim() -cne "$reviewed $base") {
            throw 'Unexpected revision or parent.'
        }
        Assert-DeliveryPaths @(Git-Checked diff-tree --no-commit-id --name-only -r $Ref)
    }
    Set-Location -LiteralPath $primary
    $reviewed = (Git-Checked rev-parse HEAD).Trim()
    if ($reviewed -ceq $base) {
        $staged = @(Git-Checked diff --cached --name-only)
        if ($staged.Count) {
            Assert-DeliveryPaths $staged
        } else {
            Git-Checked add -- $paths
        }
        Assert-DeliveryPaths @(Git-Checked diff --cached --name-only)
        if (Git-Checked diff --name-only -- $paths) { throw 'Delivery files have unstaged edits.' }
        Git-Checked diff --cached --check
        Git-Checked --no-pager diff --cached
        if ((Read-Host 'Type COMMIT to approve the displayed Identity delivery') -cne 'COMMIT') {
            throw 'Commit declined. The reviewed paths remain staged.'
        }
        Git-Checked commit -m 'Stabilize Identity PostgreSQL acceptance resource gates'
        $reviewed = (Git-Checked rev-parse HEAD).Trim()
    }
    Assert-DeliveryRevision HEAD
    Set-Location -LiteralPath $private
    if (Git-Checked status --porcelain --untracked-files=all) { throw 'Private checkout has pending changes.' }
    $privateHead = (Git-Checked rev-parse HEAD).Trim()
    if ($privateHead -cne $reviewed) {
        if ($privateHead -cne $base) { throw 'Unexpected private checkout revision.' }
        Git-Checked fetch $primary $reviewed
        Assert-DeliveryRevision FETCH_HEAD
        Git-Checked switch --detach $reviewed
    }
    Assert-DeliveryRevision HEAD
    if (Git-Checked status --porcelain --untracked-files=all) { throw 'Private checkout verification failed.' }
    $branch = & git.exe symbolic-ref -q HEAD
    if ($LASTEXITCODE -ne 1 -or $branch) { throw 'Private checkout is not detached.' }
    Write-Host "PASS clean private revision=$reviewed"
}
```

### EXECUTE THIS COMMAND AFTER TRANSFER

From ordinary Windows PowerShell, open a process with the permitted script policy.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned
```

Paste the block below into that Windows PowerShell 5.1 session. Close other owner-controlled acceptance launchers first. Keep the UUID displayed before the move in private incident notes for resuming. The recovery commands verify the exact reviewed checkout, canonical protected path, owner ACLs throughout the tree, matching marker, stable candidate process evidence, clean control state, absence of the PID file and contradictory startup artifacts, and availability of the proposed ports. The recognized NetworkService process tree remains exempt under the existing corroboration rules.

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $private = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
    $base = '521e9d9aabf297ca2e837d73531d6aa81b2b1742'
    Set-Location -LiteralPath $private
    $reviewed = (& git.exe -C 'D:\JARVIS' rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $reviewed -cnotmatch '^[0-9a-f]{40}$') { throw 'Primary revision unavailable.' }
    $parent = (& git.exe rev-list --parents -n 1 HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $parent -cne "$reviewed $base") { throw 'Verify the private transfer first.' }
    $branch = & git.exe symbolic-ref -q HEAD
    if ($LASTEXITCODE -ne 1 -or $branch) { throw 'Private checkout is not detached.' }
    $runner = Join-Path $private 'scripts\Invoke-IdentityPostgresAcceptance.ps1'
    $guard = Join-Path $private 'scripts\Test-IdentityPostgresIsolation.ps1'
    $winps = Join-Path $PSHOME 'powershell.exe'
    . $runner
    $run = New-Run $private
    $root = $run.Root
    $owner = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($owner)
    $sid = $owner.User.Value
    if ($sid -cne 'S-1-5-21-890633225-1721427979-33934754-1003' -or
        $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'Use the ordinary approved owner account.'
    }
    for ($path = Split-Path -Parent $root; $path; $path = Split-Path -Parent $path) {
        Assert-Private $path $sid -Ancestor
    }
    Assert-Private $private $sid -Protected
    $history = @('3d98219f-8949-4504-b56e-6625ab60efad','df702b55-1b03-4617-9759-1e21ccfd04d3')
    foreach ($historical in $history) {
        Assert-Private "$root-retained-$historical" $sid -Protected
    }
    $markerPath = Join-Path $root 'run-id.txt'
    $rootExists = Test-Path -LiteralPath $root
    if ($rootExists) { Assert-Owner $run $reviewed $root }
    $active = $rootExists -and (Test-Path -LiteralPath $markerPath)
    if ($active) {
        Assert-Private $markerPath $sid -File
        $markerText = Get-Content -LiteralPath $markerPath -Raw
    } else {
        if ($rootExists -and (Get-ChildItem -LiteralPath $root -Force)) {
            throw 'The current root is nonempty and its run marker is missing.'
        }
        $markerText = Read-Host 'Enter the recorded UUID of this incident archive'
    }
    $marker = [guid]::Empty
    if (![guid]::TryParseExact($markerText,'D',[ref]$marker) -or $marker -eq [guid]::Empty -or
        $markerText -cne $marker.ToString() -or $markerText -in $history) { throw 'Unexpected incident UUID.' }
    $archive = "$root-retained-$marker"
    $verification = @('-ExpectedRevision',$reviewed,'-VerifyNeverStartedRoot',$root,'-RetainedMarker',$markerText)
    function Invoke-NeverStartedCheck {
        $extra = @($args)
        & $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner @verification @extra
        if ($LASTEXITCODE -ne 0) { throw 'Recovery blocked. Preserve the reported paths and evidence.' }
    }
    if ($active) {
        Invoke-NeverStartedCheck
        Write-Host "Verified incident UUID $marker. Archive $root to $archive and create a protected empty root."
        if ((Read-Host 'Type ARCHIVE to approve the move and fresh-root creation') -cne 'ARCHIVE') { throw 'Archive declined.' }
        Invoke-NeverStartedCheck -ArchiveNeverStarted
    } else {
        Invoke-NeverStartedCheck -VerifyArchivedNeverStarted
        if (!$rootExists) {
            if ((Read-Host 'Type CREATE to approve protected empty-root creation') -cne 'CREATE') { throw 'Creation declined.' }
            Invoke-NeverStartedCheck -CreateAfterArchive
        }
    }
    Assert-Owner $run $reviewed $root
    if ((Get-Acl -LiteralPath $root).Sddl -cne (Get-Acl -LiteralPath $archive).Sddl -or
        (Get-ChildItem -LiteralPath $root -Force)) { throw 'Fresh root verification failed.' }
    & $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $guard
    if ($LASTEXITCODE -ne 0) { throw 'Private empty-root guard failed.' }
    Write-Host "Live acceptance revision=$reviewed root=$root port=15432"
    if ((Read-Host 'Type LIVE to approve disposable PostgreSQL V1 acceptance') -cne 'LIVE') { throw 'Live acceptance declined.' }
    & $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -ExpectedRevision $reviewed -ApproveLive
    if ($LASTEXITCODE -ne 0) { throw 'Acceptance failed. Preserve the private artifacts and reported lifecycle.' }
}
```

### ENTER ONLY WHEN PROMPTED

- `COMMIT` approves the reviewed three-file commit.
- The recorded incident UUID is requested only when resuming after the archive move. Enter the exact UUID displayed by initial verification.
- `ARCHIVE` approves the displayed move and fresh-root creation. A collision blocks the move. The historical archives and Maven cache stay in place.
- `CREATE` approves protected empty-root creation after the incident archive has been independently verified.
- `LIVE` approves the runner's synthetic credentials and TLS, two disposable starts, V1 migration and fixtures, JDBC, backup, restore and shutdown. The owner command retains the final stopped root.

### EXPECTED OUTPUT — DO NOT EXECUTE

```text
PASS clean private revision=<reviewed full commit SHA>
PASS retained root verified stopped run=<current incident UUID>
ARCHIVED initialized run=<current incident UUID>
PASS fresh protected root prepared from run=<current incident UUID>
Private empty root and proposed listener ports verified.
RESOURCE stabilization started interval_s=5 deadline_s=180
RESOURCE elapsed_s=<seconds> available_mib=<MiB> pages_input_per_sec=<rate> commit_pct=<percent> consecutive=1/2
RESOURCE elapsed_s=<seconds> available_mib=<MiB> pages_input_per_sec=<rate> commit_pct=<percent> consecutive=2/2
PASS resource stabilization
START verified pid=<disposable postmaster PID> elapsed_ms=<duration>
PASS authentication, authorization and constraints
PASS JDBC Tests run: 9, Failures: 0, Errors: 0, Skipped: 1
STOP verified
PASS JDBC Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
START verified pid=<restarted postmaster PID> elapsed_ms=<duration>
PASS bounded JDBC outage and restart persistence
PASS restored history, data, audit, ownership and ACLs
STOP verified
RETAIN private disposable artifacts
PASS Identity PostgreSQL V1 acceptance revision=<reviewed full commit SHA> run=<new run UUID>
```

The archive and creation lines apply when those operations occur. Acceptance requires exit 0 and the final revision and new UUID corroborated by the protected root marker.

### Failure and resume

| Last verified operation | Owner recovery action |
| --- | --- |
| Commit or fetch succeeded | Rerun the transfer block. A mismatch in revision, parent or paths requires review before switching. |
| Archive succeeded and fresh-root creation failed | Keep the archive and recorded UUID. Rerun the recovery block when the canonical root is absent. If a directory is present with unexpected contents or ACLs, investigate privately before resuming. |
| Fresh root exists and live approval was declined, or empty-root preflight failed | Resolve the prerequisite and rerun the recovery block. The existing archive and empty root are verified again. |
| Startup gate failed after initialization with lifecycle `never-started` | Preserve the output. Read and verify the new UUID using the same procedure, then approve a separate archive only if all never-started evidence agrees. |
| Startup or shutdown is unverified, or a database operation could have committed | Preserve the exact stage, UUID and private evidence. Reconcile ownership, process state and committed results before approving recovery. The never-started mode rejects contradictory evidence. Historical stopped verification uses `-VerifyRetainedRoot`, `-RetainedMarker` and the independently verified positive `-RetainedPid`. |

The archive contains its original configuration and absolute paths and stays stopped. The procedure checks protected filesystem metadata and the run markers and leaves retained credentials unread. A process, port, ACL, control-file or archive mismatch requires private review. An earlier failure never authorizes replay of initialization, migrations or uncertain writes.

### Offline validation

From the private checkout with the populated cache, use ordinary owner Windows PowerShell and run the following separately. It does no PostgreSQL lifecycle operation or SQL. It requires the same resource samples, pinned dependencies, and an intentional nonexistent pgJDBC socket factory that fails before opening a socket.

```powershell
Set-Location -LiteralPath 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File .\scripts\Invoke-IdentityPostgresAcceptance.ps1 -ValidateOffline
```

Expect exit 0, the Surefire summary, the expected Flyway/pgJDBC rejection with exit 1, and `PASS offline Identity PostgreSQL tooling validation lifecycle=never-started`.

### Native call-site review

| Call through `Invoke-Native` | Input and output | Early exit, descendants and recovery |
| --- | --- | --- |
| Owner Git HEAD and status, port exclusions, isolation guard, native versions, TLS/key verification, control state | Captured, no stdin | Nonzero fails. The commands are read-only. The isolation guard may invoke a synchronous compiler for the process identity helper. |
| OpenSSL CA, CSR and certificate creation, `initdb` | Captured, no stdin; the bootstrap password file is separate | Nonzero fails. A timeout can leave partially created files or cluster state. The runner retains that root. |
| `pg_ctl` start and stop | Uncaptured, no redirected pipes | The Windows shell can outlive the launcher and retain inherited handles. A failed or interrupted launcher leaves lifecycle evidence uncertain. The runner independently verifies the postmaster or shutdown and only terminates the direct launcher on a native deadline. |
| Offline Surefire, plugin resolution and socket-factory probe | Captured, no stdin | Maven may write build/cache files. Surefire runs in-process. Only Flyway's explicit socket-factory rejection is expected. |
| Flyway migrate, validate, info | Captured, no stdin | Migrating can commit before native failure. Validate and info check migration history after migrate. No stage retries writes. |
| Positive session checks, bootstrap and fixture SQL, constraints and snapshots | Captured, required complete stdin | Positive scripts require completion evidence. Constraint probes require a verified session and the expected SQLSTATE. Connection failure, interruption or missing completion after possible writes retains the run. |
| Five connection rejections | Captured, no stdin | Only exit 2 with the exact expected diagnostic succeeds. These probes submit no SQL, including if a connection succeeds unexpectedly. |
| JDBC live and outage Surefire | Captured, no stdin | Live tests commit state and use fresh verified sessions to reconcile synthetic commit faults. Outage only attempts the stopped endpoint. Timeout of the live JVM can leave committed writes. |
| `pg_dump` and `pg_restore` | Captured, no stdin; use a protected archive file | Dump reads the database and may leave a partial archive. Restore can commit before failure is observed. The runner compares pre-dump, post-restore source and restored snapshots and retains evidence on failure. |

The restore snapshot covers V1 and fixture rows, Flyway history and checksums, audit rows, database policy, the public schema, object ownership and grants, and constraint, index and trigger definitions. Database names and OIDs differ by design. The backup is scoped to `identity` and the restore database policy is created explicitly. This workflow does not restore a cluster or test crash durability.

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

Use the bounded Windows counter gates in the owner-run procedure. Keep one disposable PostgreSQL instance and one test slice at a time, use 192 MiB maximum heaps for Maven and Surefire, and verify disk capacity for data, one dump and a second logical database before provisioning. Record startup, idle and peak CPU and memory. Stop safely if the gate fails or filesystem, process or socket identity is uncertain. [Runtime profiles](runtime-profiles.md)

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
