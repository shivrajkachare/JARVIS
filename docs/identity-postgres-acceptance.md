# Isolated Identity PostgreSQL acceptance

## Resume V1 as the private checkout owner

The owner reported that revision `411b22dcbd35162460ec022b4ed442004b1c04ef` started disposable PostgreSQL in 2.543 seconds, passed Flyway V1 migrate, validate and info, committed fixtures, reached a password rejection and performed verified clean shutdown. Retained run `df702b55-1b03-4617-9759-1e21ccfd04d3` used PID `9556`. Preserve the separate archive for `3d98219f-8949-4504-b56e-6625ab60efad`. The stopped run contains committed state. Its archived configuration still points to the original absolute paths. Keep it stopped and preserve its ACL.

The original generic error discarded the exception. A controlled Windows PowerShell 5.1 child reproduced the same generic error with 800 bytes of unwanted input. Revised diagnostics isolated an I/O exception during flush for that fixture and an I/O exception during write for a larger fixture. This establishes a failure mode consistent with the reported password rejection. The original live exception remains unknown. Windows .NET Framework creates a buffered, auto-flushing writer on redirected stdin and asynchronous task completion can carry nested exceptions. The runner uses one deadline to drive output, required input and exit, caps each capture stream at 2 Mi characters, and reports phase and exception category. `pg_ctl` retains its pipe-free lifecycle path. [Framework Process source](https://raw.githubusercontent.com/microsoft/referencesource/main/System/services/monitoring/system/diagnosticts/Process.cs) · [Framework FileStream source](https://raw.githubusercontent.com/microsoft/referencesource/main/mscorlib/system/io/filestream.cs) · [PostgreSQL 18.7 Windows launcher](https://raw.githubusercontent.com/postgres/postgres/REL_18_7/src/bin/pg_ctl/pg_ctl.c)

Windows libpq obtains its default PostgreSQL profile path through the shell API. The runner disables client certificates for this SCRAM profile and explicitly points password and revocation-file lookups to absent paths under the private disposable root. TLS still requires the disposable CA and hostname validation. [Windows libpq defaults](https://raw.githubusercontent.com/postgres/postgres/REL_18_7/src/interfaces/libpq/fe-connect.c) · [libpq TLS configuration](https://raw.githubusercontent.com/postgres/postgres/REL_18_7/src/interfaces/libpq/fe-secure-openssl.c)

Connection-level rejection now uses `psql -X -w -c '\q'` with no redirected SQL input. PostgreSQL initializes the connection before dispatching the command and reports initial connection failure as exit 2. Because `hostaddr` is explicit, the error prefix uses `127.0.0.1` even when TLS verifies the different hostname `localhost`. Each probe requires the exact endpoint and diagnostic for the intended failure. SQL probes use checked stdin scripts and require the session marker, the expected SQLSTATE, explicit rollback and the end-of-script marker. They suppress psql stop-on-error for the single probe statement so a statement rejection cannot race with pipe flushing. Both positive and negative SQL scripts must exit 0 after reaching the completion marker. A fixture snapshot must match before and after negative SQL. [psql 18 manual](https://www.postgresql.org/docs/18/app-psql.html) · [18.7 startup](https://raw.githubusercontent.com/postgres/postgres/REL_18_7/src/bin/psql/startup.c) · [18.7 libpq connection diagnostics](https://raw.githubusercontent.com/postgres/postgres/REL_18_7/src/interfaces/libpq/fe-connect.c)

### EXECUTE THIS COMMAND

Use ordinary Windows PowerShell 5.1 in the approved owner account with SID ending in 1003. The block can start from any directory and defines its own variables. Review the complete staged diff before authorizing the commit. It transfers locally and checks the commit, parent, file list and detached private HEAD. If the same commit already exists at primary HEAD, the block verifies it and continues without committing again.

```powershell
$ErrorActionPreference = 'Stop'
$primary = 'D:\JARVIS'
$private = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
$base = '411b22dcbd35162460ec022b4ed442004b1c04ef'
$paths = @(
    'docs/identity-postgres-acceptance.md',
    'scripts/Invoke-IdentityPostgresAcceptance.ps1',
    'scripts/tests/Test-IdentityPostgresAcceptance.ps1',
    'scripts/tests/identity-postgres-snapshot.sql'
)
function Invoke-OwnerGit {
    & git.exe @args
    if ($LASTEXITCODE -ne 0) { throw "Git failed with exit $LASTEXITCODE." }
}
Set-Location -LiteralPath $primary
$reviewed = (Invoke-OwnerGit rev-parse HEAD).Trim()
if ($reviewed -ceq $base) {
    if (Invoke-OwnerGit diff --cached --name-only) { throw 'Review the existing Git index first.' }
    Invoke-OwnerGit add -- $paths
    $staged = @(Invoke-OwnerGit diff --cached --name-only)
    if ($staged.Count -ne $paths.Count -or (Compare-Object $paths $staged -CaseSensitive)) {
        throw 'Unexpected staged paths.'
    }
    Invoke-OwnerGit diff --cached --check
    Invoke-OwnerGit --no-pager diff --cached
    if ((Read-Host 'Type COMMIT to commit the displayed Identity changes') -cne 'COMMIT') {
        throw 'Commit declined. Reviewed changes remain staged.'
    }
    Invoke-OwnerGit commit -m 'Correct Identity PostgreSQL acceptance process and probe handling'
    $reviewed = (Invoke-OwnerGit rev-parse HEAD).Trim()
}
if ($reviewed -cnotmatch '^[0-9a-f]{40}$' -or
    (Invoke-OwnerGit rev-list --parents -n 1 $reviewed).Trim() -cne "$reviewed $base") {
    throw 'Unexpected delivery revision or parent.'
}
$delivery = @(Invoke-OwnerGit diff-tree --no-commit-id --name-only -r $reviewed)
if ($delivery.Count -ne $paths.Count -or (Compare-Object $paths $delivery -CaseSensitive)) {
    throw 'Unexpected paths in the delivery commit.'
}
Set-Location -LiteralPath $private
if (Invoke-OwnerGit status --porcelain --untracked-files=all) { throw 'Private checkout has pending changes.' }
$privateHead = (Invoke-OwnerGit rev-parse HEAD).Trim()
if ($privateHead -cne $reviewed) {
    if ($privateHead -cne $base) { throw 'Unexpected private checkout revision.' }
    Invoke-OwnerGit fetch $primary $reviewed
    if ((Invoke-OwnerGit rev-parse FETCH_HEAD).Trim() -cne $reviewed -or
        (Invoke-OwnerGit rev-list --parents -n 1 FETCH_HEAD).Trim() -cne "$reviewed $base") {
        throw 'Fetched commit or parent did not match.'
    }
    $fetched = @(Invoke-OwnerGit diff-tree --no-commit-id --name-only -r FETCH_HEAD)
    if ($fetched.Count -ne $paths.Count -or (Compare-Object $paths $fetched -CaseSensitive)) {
        throw 'Unexpected paths in the fetched commit.'
    }
    Invoke-OwnerGit switch --detach $reviewed
}
if ((Invoke-OwnerGit rev-parse HEAD).Trim() -cne $reviewed -or
    (Invoke-OwnerGit status --porcelain --untracked-files=all)) { throw 'Private checkout verification failed.' }
$branch = & git.exe symbolic-ref -q HEAD
if ($LASTEXITCODE -ne 1 -or $branch) { throw 'Private checkout is not detached.' }
Write-Host "PASS clean private revision=$reviewed"
$delivery
```

If a prior attempt staged the exact delivery and commit was declined, review the staged diff again before committing. From `D:\JARVIS`, run `git diff --cached --check`, `git diff --cached --name-only` and `git --no-pager diff --cached`. After confirming the exact four paths above and giving explicit approval, run `git commit -m 'Correct Identity PostgreSQL acceptance process and probe handling'` once. Then rerun the transfer block. If transfer fails after commit, rerun the block with the same primary HEAD. If verification fails, preserve both worktrees and inspect the revision or path mismatch before switching.

### EXECUTE THIS COMMAND AFTER TRANSFER

This block independently checks both revisions, files, exact retained marker and PID, archive path, earlier archive preservation, and the newly created root. It requests separate owner authorization for archive and directory operations and for live execution. It preserves the populated module `target\maven-repository` cache. Keep the earlier archive and the current archive stopped. Close other owner-controlled acceptance launchers. The live preflight requires PostgreSQL 18.7, Git OpenSSL 3, Java 21, cached Maven 3.10.2, the existing offline Surefire and Flyway dependency cache, at least 2 GiB free, and two samples with at least 640 MiB RAM, at most 50 pages input/s, and commit below 85%. It checks proposed ports 15432 and 15433 and the owner-only ACL.

```powershell
$ErrorActionPreference = 'Stop'
$private = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
$base = '411b22dcbd35162460ec022b4ed442004b1c04ef'
$marker = [guid]'df702b55-1b03-4617-9759-1e21ccfd04d3'
$root = Join-Path $private 'backend\identity-security\target\identity-postgres-acceptance'
$archive = "$root-retained-$marker"
$earlierArchive = "$root-retained-3d98219f-8949-4504-b56e-6625ab60efad"
$runner = Join-Path $private 'scripts\Invoke-IdentityPostgresAcceptance.ps1'
$guard = Join-Path $private 'scripts\Test-IdentityPostgresIsolation.ps1'
$winps = Join-Path $PSHOME 'powershell.exe'
$owner = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = New-Object Security.Principal.WindowsPrincipal($owner)
if ($owner.User.Value -cne 'S-1-5-21-890633225-1721427979-33934754-1003' -or
    $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Use the ordinary approved owner account.' }

function Invoke-OwnerGit {
    & git.exe @args
    if ($LASTEXITCODE -ne 0) { throw "Git failed with exit $LASTEXITCODE." }
}
Set-Location -LiteralPath $private
$reviewed = (Invoke-OwnerGit rev-parse HEAD).Trim()
if ($reviewed -cnotmatch '^[0-9a-f]{40}$' -or $reviewed -cne (Invoke-OwnerGit -C 'D:\JARVIS' rev-parse HEAD).Trim() -or
    (Invoke-OwnerGit rev-list --parents -n 1 HEAD).Trim() -cne "$reviewed $base" -or
    (Invoke-OwnerGit status --porcelain --untracked-files=all)) { throw 'Verify the private transfer first.' }
$paths = @('docs/identity-postgres-acceptance.md','scripts/Invoke-IdentityPostgresAcceptance.ps1',
    'scripts/tests/Test-IdentityPostgresAcceptance.ps1','scripts/tests/identity-postgres-snapshot.sql')
$delivery = @(Invoke-OwnerGit diff-tree --no-commit-id --name-only -r HEAD)
if ($delivery.Count -ne $paths.Count -or (Compare-Object $paths $delivery -CaseSensitive)) { throw 'Unexpected private delivery paths.' }
$branch = & git.exe symbolic-ref -q HEAD
if ($LASTEXITCODE -ne 1 -or $branch) { throw 'Private checkout is not detached.' }

function Assert-OwnerDirectory([string]$Path) {
    $directory = Get-Item -LiteralPath $Path -Force
    if (!$directory.PSIsContainer -or ($directory.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Directory path verification failed.'
    }
    $security = Get-Acl -LiteralPath $Path
    if (!$security.AreAccessRulesProtected -or
        $security.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne $owner.User.Value) {
        throw 'Directory ownership or ACL verification failed.'
    }
    $allowed = @($owner.User.Value,'S-1-5-18','S-1-5-32-544')
    foreach ($rule in $security.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier])) {
        if ($rule.AccessControlType -eq 'Allow' -and $rule.IdentityReference.Value -notin $allowed) {
            throw 'Directory ACL grants access to an unexpected principal.'
        }
    }
    $security
}
Assert-OwnerDirectory $private | Out-Null
if (!(Test-Path -LiteralPath $earlierArchive -PathType Container)) { throw 'Earlier archive path needs owner verification.' }
# Reject reparse points on the archive and root parent chain before filesystem changes.
for ($parent = Split-Path -Parent $root; $parent; $parent = Split-Path -Parent $parent) {
    if ((Get-Item -LiteralPath $parent -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Reparse point in recovery path.'
    }
}

if (!(Test-Path -LiteralPath $archive)) {
    Write-Host "Archive $root to $archive and create an empty root at $root"
    if ((Read-Host 'Type ARCHIVE to approve this exact move and empty-root creation') -cne 'ARCHIVE') {
        throw 'Archive declined.'
    }
    $check = @(& $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -ExpectedRevision $reviewed -VerifyRetainedRoot $root -RetainedMarker $marker -RetainedPid 9556)
    $code = $LASTEXITCODE
    $check
    if ($code -ne 0 -or "PASS retained root verified stopped run=$marker" -cnotin $check) {
        throw 'Retained run verification failed. Preserve the root.'
    }
    $security = Assert-OwnerDirectory $root
    [IO.Directory]::Move($root,$archive)
    if ((Assert-OwnerDirectory $archive).Sddl -cne $security.Sddl) { throw 'Archive ACL changed.' }
    [void][IO.Directory]::CreateDirectory($root,$security)
} else {
    $security = Assert-OwnerDirectory $archive
    $markerPath = Join-Path $archive 'run-id.txt'
    $markerFile = Get-Item -LiteralPath $markerPath -Force
    if ($markerFile.PSIsContainer -or ($markerFile.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
        (Get-Content -Raw -LiteralPath $markerPath) -cne $marker.ToString()) {
        throw 'Archive collision or marker mismatch.'
    }
    if (!(Test-Path -LiteralPath $root)) {
        Write-Host "Create empty root $root using the verified archive security descriptor"
        if ((Read-Host 'Type CREATE to approve the empty-root creation') -cne 'CREATE') {
            throw 'Root creation declined.'
        }
        [void][IO.Directory]::CreateDirectory($root,$security)
    }
}
if ((Assert-OwnerDirectory $root).Sddl -cne $security.Sddl -or (Get-ChildItem -LiteralPath $root -Force)) {
    throw 'Fresh root is nonempty or its ACL differs. Preserve both roots.'
}
& $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $guard
if ($LASTEXITCODE -ne 0) { throw 'Private empty-root guard failed.' }
Write-Host "Live acceptance revision=$reviewed root=$root port=15432"
if ((Read-Host 'Type LIVE to approve disposable PostgreSQL V1 acceptance') -cne 'LIVE') {
    throw 'Live acceptance declined. The prepared empty root is retained.'
}
& $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -ExpectedRevision $reviewed -ApproveLive
if ($LASTEXITCODE -ne 0) { throw 'Live acceptance failed. Preserve both roots and the reported stage.' }
```

### ENTER ONLY WHEN PROMPTED

| Question | Response after independent approval |
| --- | --- |
| Type COMMIT to commit the displayed Identity changes | `COMMIT` |
| Type ARCHIVE to approve this exact move and empty-root creation | `ARCHIVE` |
| Type CREATE to approve the empty-root creation | `CREATE` only if the reviewed archive already exists and the fresh root is absent |
| Type LIVE to approve disposable PostgreSQL V1 acceptance | `LIVE` |

The runner itself is noninteractive. An unexpected prompt warrants stopping. Live approval covers temporary synthetic credentials and TLS, two verified starts, V1 DDL and fixture writes, JDBC fault simulations, backup, restore and verified shutdown. The process-only `RemoteSigned` invocation leaves machine policy intact. The procedure omits `-CleanupRoot` to retain the stopped run privately.

### EXPECTED OUTPUT — DO NOT EXECUTE

```text
PASS clean private revision=<verified full commit SHA>
PASS retained root verified stopped run=df702b55-1b03-4617-9759-1e21ccfd04d3
Private empty root and proposed listener ports verified.
START verified pid=<first postmaster PID> elapsed_ms=<duration>
PASS authentication, authorization and constraints
PASS JDBC Tests run: 9, Failures: 0, Errors: 0, Skipped: 1
STOP verified
PASS JDBC Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
START verified pid=<restarted postmaster PID> elapsed_ms=<duration>
PASS bounded JDBC outage and restart persistence
PASS restored history, data, audit, ownership and ACLs
STOP verified
RETAIN private disposable artifacts
PASS Identity PostgreSQL V1 acceptance revision=<verified full commit SHA> run=<new run UUID>
```

The retained verification line applies to the branch that performs the move. The runner also emits resource samples, process measurements, individual probe results and sanitized reconciliation outcomes. Owner acceptance requires exit 0 and the exact final revision and new UUID from the run, corroborated by the private root marker. The JDBC suite contains eight normal test methods and one outage-only method. The interrupted-client fixture closes a tagged connection before commit. The lost acknowledgment fixture commits and then injects SQLSTATE 08007. Fresh sessions reconcile state and request-scoped audit for both.

### Failure and resume

| Last verified operation | Owner recovery action |
| --- | --- |
| Commit succeeded and transfer failed | Rerun the transfer block with the same primary HEAD. |
| Fetch succeeded and revision, parent or path verification failed | Preserve both worktrees. Inspect the fetched and reviewed objects before any switch. |
| Archive succeeded and fresh-root creation failed | Preserve the archive. The second block can verify its marker and create the root under separate `CREATE` approval. If any ACL comparison failed, investigate privately before resuming. |
| Fresh root exists and live approval was declined | Rerun the second block. The archive is reused and the empty root is rechecked. |
| Live preflight failed before provisioning | Resolve the reported cache, port, resource or isolation prerequisite. Reuse the prepared root only after confirming it remains empty. |
| Provisioning started or a database operation may have committed | Keep the new run and its private evidence. Reconcile the exact stage and UUID before authorizing a new run. Avoid rerunning migrations, mutations or provisioning over that root. |
| Startup, shutdown or process ownership is uncertain | Preserve the root. In ordinary owner PowerShell from the private checkout, run `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File .\scripts\Test-IdentityPostgresIsolation.ps1 -VerifyRunning` only to verify any running disposable listener. Require corroborated PID, data directory, process owner, creation time and port before separately approving recovery shutdown. A guard failure alone is insufficient evidence of shutdown. |
| Exit or final reporting was lost | Preserve artifacts and the terminal output. Verify shutdown independently and recover the exact revision, UUID and final stage evidence before recording acceptance. Avoid repeating successful work to reconstruct a missing line. |

If the retained verifier reports unresolved or changing evidence, keep the root in place. Inspect the registered PostgreSQL service and candidate process identities privately. It recognizes the NetworkService installation only with corroborating service path, account, parent tree and session-zero evidence. An unknown launcher, PID reuse, conflicting ownership, missing required metadata, unexpected ACL, reparse point, occupied port or dirty control state blocks recovery. Keep credentials, private keys and archives inside the protected checkout.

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
