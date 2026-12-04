# Isolated Identity PostgreSQL acceptance

## Verify the retained V1 metadata correction

The owner diagnostic for run `c42bcb6e-c451-4140-a4cb-b11e7cb88acc` at `f00aad4645d26c5fee3ff5c3387b78908cc16d26` exited 2 and reported exactly three constraint definitions. The last verified PID was **20360** and the lifecycle was `stopped-verified`. The existing dump, retained cluster and four historical archives stay in place throughout this check.

| V1 constraint in schema `identity` | Column | Literal array in migration order |
| --- | --- | --- |
| `account.account_account_status_check` | `account_status` | `PENDING`, `ACTIVE`, `DISABLED` |
| `security_audit.security_audit_action_check` | `action` | `ACCOUNT_PROVISIONED`, `ACCOUNT_ACTIVATED`, `ACCOUNT_DISABLED`, `ROLE_ASSIGNED` |
| `security_audit.security_audit_actor_kind_check` | `actor_kind` | `OPERATOR`, `ACCOUNT` |

PostgreSQL 18 decompiles each CHECK from its parsed representation. In the source form, the array of unbounded `character varying` literals is cast to `text[]`. In the restore form, each of those same literals is cast to `text` before array construction. Both produce the same ordered, non-NULL text elements. Both apply text equality to the same column cast to text with `ANY`. A member yields true, a nonmember yields false, and a NULL column yields unknown in both expressions. The separate V1 `NOT NULL` constraints reject NULL on insert. The snapshot captures column nullability and requires the three CHECKs to be enforced and validated. [PostgreSQL 18 decompilation](https://www.postgresql.org/docs/18/functions-info.html#FUNCTIONS-INFO-CATALOG-TABLE) · [7 January 2026 dump/restore example](https://www.postgresql.org/message-id/1fa24f41862f214b44bcf94556db51c9946d28bd.camel@cybertec.at) · [PostgreSQL 18 array comparisons](https://www.postgresql.org/docs/18/functions-comparisons.html#FUNCTIONS-COMPARISONS-ANY-SOME) · [PostgreSQL 18 constraint flags](https://www.postgresql.org/docs/18/catalog-pg-constraint.html)

The six complete definitions are in the [focused regression fixtures](../scripts/tests/Test-RetainedIdentityMetadata.ps1). The runner requires one complete source row for each key. Only the restored database may use the element-cast spelling. Exact source spellings also pass a normal restore. This one-run owner check specifically requires all three reported transformations and ordinal equality of the remaining metadata. The historical redacted fragments alone cannot certify the complete retained rows.

### Targeted owner command

Use ordinary Windows PowerShell 5.1 under the approved private-checkout owner account. Close other acceptance launchers and keep the retained databases exclusive. Open `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned` and run the block below. It selects the private checkout, verifies the original runner, and copies the three reviewed files into the existing ignored private target directory under hash-specific names. The hashes cover the exact workspace bytes. The command leaves the private checkout on the historical revision.

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $repo = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
    $rev = 'f00aad4645d26c5fee3ff5c3387b78908cc16d26'
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    if ($identity.User.Value -cne 'S-1-5-21-890633225-1721427979-33934754-1003' -or
        $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Ordinary checkout owner required.' }
    Set-Location -LiteralPath $repo
    $head = & git.exe rev-parse HEAD
    if ($LASTEXITCODE -ne 0 -or $head -cne $rev) { throw 'Unexpected private revision.' }
    $runner = 'scripts/Invoke-IdentityPostgresAcceptance.ps1'
    $blob = & git.exe hash-object --path=$runner -- $runner
    if ($LASTEXITCODE -ne 0 -or $blob -cne '6e846ca7d579957421c6e0196a9f24771fb9b58c') { throw 'Unexpected private runner.' }
    . (Join-Path $repo $runner)
    $run = New-Run $repo
    Assert-Owner $run $rev $run.Root
    $target = Split-Path -Parent $run.Root
    Assert-Private $target $run.Sid
    $files = [ordered]@{
        'scripts/Invoke-IdentityPostgresAcceptance.ps1' = '2723DB92681F4EABE58CB2368B5C1DFF09F0989BBB244BE90DC48BF353C2BB2A'
        'scripts/tests/identity-postgres-snapshot.sql' = '4F801BA7AA5A922C14D4C07949E15FB471B5EC3D620EDFAA5DFBE6EEDB0E6EC1'
        'scripts/Compare-RetainedIdentityMetadata.ps1' = '05081707B04D376B1A04FA946ADD42D4B73185EFBC5AD2E13A43E37D02E02C88'
    }
    $locks = @()
    try {
        foreach ($item in $files.GetEnumerator()) {
            $ext = [IO.Path]::GetExtension($item.Key)
            $dest = Join-Path $target ("identity-metadata-" + $item.Value + $ext)
            if (!(Test-Path -LiteralPath $dest)) {
                [IO.File]::Copy((Join-Path 'D:\JARVIS' $item.Key), $dest, $false)
            }
            Assert-Private $dest $run.Sid -File
            $locked = [IO.File]::Open($dest,'Open','Read','Read')
            $locks += $locked
            if ((Get-FileHash -InputStream $locked -Algorithm SHA256).Hash -cne $item.Value) { throw 'Transfer hash mismatch.' }
        }
        $verifier = Join-Path $target ('identity-metadata-' + $files['scripts/Compare-RetainedIdentityMetadata.ps1'] + '.ps1')
        & "$PSHOME\powershell.exe" -NoProfile -ExecutionPolicy RemoteSigned -File $verifier -VerifyComparison
        $code = $LASTEXITCODE
        Write-Host "Owner metadata verification exit=$code"
        if ($code -ne 0) { throw 'Retain the run and review the reported result.' }
    } finally { foreach ($locked in $locks) { $locked.Dispose() } }
}
```

Type **DIAGNOSE** at the verifier's single prompt only to authorize the retained startup, owner-only credential use, metadata reads and guarded shutdown. The verifier checks the root, marker, PID 20360, free ports and clean control state, checks PostgreSQL 18.7 and certificate validity, and applies the existing resource and connection guards. Both queries use repeatable-read, read-only transactions and the catalog search path. Startup and shutdown update the normal control files and server log.

Require all of `METADATA verified_complete_pairs=3 canonical_projection_equal=True`, `STOP verified`, `RETAIN lifecycle=stopped-verified` and exit 0. Record the newly verified PID for any later stopped-run check. Exit 2 means a definition, constraint count or other metadata differed. Exit 1 means a prerequisite, query, projection or lifecycle check failed. Preserve the retained evidence on any failure or uncertain shutdown.

A successful targeted check establishes current retained metadata equivalence. Full revision-bound V1 acceptance remains pending until the normal runner completes its required stages and reports success for one revision and run marker. The historical archive and fresh-run instructions below are for a different run.

## Resume V1 as the private checkout owner

The failed run is `321fa2be-d396-4f47-bb1e-a612f66e12da` at `1402d15570ad1aff8666238ff56d42dc1b44ff9a`. Its historical postmaster PID was **4536**. The owner confirmed clean shutdown, absence of that PID and free ports 15432 and 15433. The run contains committed changes. Preserve it and the three earlier archives. Stopped-run verification must repeat immediately before any move.

Archiving this stopped run is filesystem preservation. The new run uses a fresh cluster, marker and credentials. Database reconciliation is unnecessary to authorize this archive because the original cluster remains intact and none of its requests will be replayed. Exact historical transaction outcomes remain unknown where the failed test exited before observation. Any later investigation requiring SQL on this archived cluster needs separate owner authorization and a separately reviewed read-only procedure. Keep this procedure entirely offline until the explicit live prompt.

### Stage, review, commit and verify local transfer

Run in ordinary Windows PowerShell 5.1 as the approved checkout owner (SID ends in 1003). This block resumes after staging, committing, fetching or switching. The commit includes exactly the listed Identity files.

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $primary = 'D:\JARVIS'
    $private = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
    $base = '1402d15570ad1aff8666238ff56d42dc1b44ff9a'
    $paths = @(
        'backend/identity-security/pom.xml',
        'backend/identity-security/src/test/java/com/jarvis/identity/domain/IdentityPostgresIT.java',
        'backend/identity-security/src/test/java/com/jarvis/identity/domain/JdbcIdentityStoreTest.java',
        'docs/identity-postgres-acceptance.md',
        'scripts/Invoke-IdentityPostgresAcceptance.ps1',
        'scripts/tests/Test-IdentityPostgresAcceptance.ps1',
        'scripts/tests/identity-postgres-fixtures.sql',
        'scripts/tests/identity-postgres-snapshot.sql'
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
        if ($staged.Count) { Assert-DeliveryPaths $staged }
        else { Git-Checked add -- $paths }
        Assert-DeliveryPaths @(Git-Checked diff --cached --name-only)
        if (Git-Checked diff --name-only -- $paths) { throw 'Delivery files have unstaged edits.' }
        Git-Checked diff --cached --check
        Git-Checked --no-pager diff --cached
        if ((Read-Host 'Type COMMIT to approve the displayed Identity delivery') -cne 'COMMIT') {
            throw 'Commit declined. The reviewed paths remain staged.'
        }
        Git-Checked commit -m 'Correct Identity PostgreSQL V1 acceptance and recovery'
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

### Verify, archive and run

Open a permitted process-scoped Windows PowerShell 5.1 session with `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned`. Close other owner-controlled acceptance launchers. Paste this block into that session. The script verifies the current and archived paths separately and copies the protected archive ACL to the empty canonical root. A successful final run retains its stopped root.

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $private = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
    $base = '1402d15570ad1aff8666238ff56d42dc1b44ff9a'
    $marker = '321fa2be-d396-4f47-bb1e-a612f66e12da'
    Set-Location -LiteralPath $private
    $reviewed = (& git.exe -C 'D:\JARVIS' rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $reviewed -cnotmatch '^[0-9a-f]{40}$') { throw 'Primary revision unavailable.' }
    $parents = (& git.exe rev-list --parents -n 1 HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $parents -cne "$reviewed $base") { throw 'Verify the private transfer first.' }
    $branch = & git.exe symbolic-ref -q HEAD
    if ($LASTEXITCODE -ne 1 -or $branch) { throw 'Private checkout is not detached.' }
    $runner = Join-Path $private 'scripts\Invoke-IdentityPostgresAcceptance.ps1'
    $guard = Join-Path $private 'scripts\Test-IdentityPostgresIsolation.ps1'
    $winps = Join-Path $PSHOME 'powershell.exe'
    . $runner
    $run = New-Run $private
    $root = $run.Root
    $archive = "$root-retained-$marker"
    $owner = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($owner)
    $sid = $owner.User.Value
    if ($sid -cne 'S-1-5-21-890633225-1721427979-33934754-1003' -or
        $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'Use the ordinary approved owner account.'
    }
    Assert-Private $private $sid -Protected
    for ($path = Split-Path -Parent $root; $path; $path = Split-Path -Parent $path) {
        Assert-Private $path $sid -Ancestor
    }
    $history = @(Get-ChildItem -LiteralPath (Split-Path -Parent $root) -Force -Directory |
        Where-Object { $_.FullName.StartsWith("$root-retained-", [StringComparison]::OrdinalIgnoreCase) -and
            $_.FullName -ine $archive })
    if ($history.Count -ne 3) { throw 'Expected exactly three historical archives. Review the directory privately.' }
    foreach ($entry in $history) {
        Assert-Private $entry.FullName $sid -Protected
        $priorRun = $run.Clone()
        $priorRun.Root = $entry.FullName
        $priorRun.Data = Join-Path $entry.FullName data
        $priorRun.Sid = $sid
        $suffix = $entry.FullName.Substring("$root-retained-".Length)
        if ($suffix -cnotmatch '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$') {
            throw 'Unexpected historical archive name.'
        }
        Assert-RunMarker $priorRun $suffix
    }
    $verification = @('-ExpectedRevision',$reviewed,'-VerifyRetainedRoot',$root,
        '-RetainedMarker',$marker,'-RetainedPid','4536')
    function Invoke-StoppedCheck {
        $extra = @($args)
        & $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner @verification @extra
        if ($LASTEXITCODE -ne 0) { throw 'Recovery blocked. Preserve the paths and private evidence.' }
    }
    if (Test-Path -LiteralPath $archive) {
        Invoke-StoppedCheck -VerifyArchivedRetained
        if (!(Test-Path -LiteralPath $root)) {
            if ((Read-Host 'Type CREATE to approve protected empty-root creation') -cne 'CREATE') {
                throw 'Creation declined.'
            }
            Invoke-StoppedCheck -CreateAfterArchive
        }
    } else {
        Invoke-StoppedCheck
        Write-Host "Archive stopped run $marker from $root to $archive and create a protected empty root."
        if ((Read-Host 'Type ARCHIVE to approve the move and fresh-root creation') -cne 'ARCHIVE') {
            throw 'Archive declined.'
        }
        Invoke-StoppedCheck -ArchiveRetained
    }
    Assert-Owner $run $reviewed $root
    if ((Get-Acl -LiteralPath $root).Sddl -cne (Get-Acl -LiteralPath $archive).Sddl -or
        (Get-ChildItem -LiteralPath $root -Force)) { throw 'Fresh root verification failed.' }
    & $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $guard
    if ($LASTEXITCODE -ne 0) { throw 'Private empty-root guard failed.' }
    Write-Host "Live acceptance revision=$reviewed root=$root port=15432"
    if ((Read-Host 'Type LIVE to approve disposable PostgreSQL V1 acceptance') -cne 'LIVE') {
        throw 'Live acceptance declined.'
    }
    & $winps -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -ExpectedRevision $reviewed -ApproveLive
    if ($LASTEXITCODE -ne 0) { throw 'Acceptance failed. Preserve the private artifacts and reported lifecycle.' }
}
```

### Responses and expected output

- `COMMIT` approves the eight displayed paths. It is requested only before committing.
- `ARCHIVE` approves moving the verified stopped run and creating its replacement empty root.
- `CREATE` is requested only to resume after the stopped archive exists and the canonical root is absent.
- `LIVE` separately approves a new disposable run, its two starts, migration, fixtures, JDBC operations, dump, restore and guarded shutdown.

Expected output below is non-executable. Resource progress, process IDs and report timestamps vary.

```text
PASS clean private revision=<reviewed full revision>
PASS retained root verified stopped run=321fa2be-d396-4f47-bb1e-a612f66e12da
ARCHIVED initialized run=321fa2be-d396-4f47-bb1e-a612f66e12da
PASS fresh protected root prepared from run=321fa2be-d396-4f47-bb1e-a612f66e12da
Private empty root and proposed listener ports verified.
PASS resource stabilization
START verified pid=<disposable PID> elapsed_ms=<duration>
PASS authentication, authorization and constraints
IDENTITY_RECONCILIATION request=<UUID> outcome=rolled-back
IDENTITY_RECONCILIATION request=<UUID> outcome=committed
IDENTITY_ACTOR_DISABLE_RACE winner=grant
IDENTITY_ACTOR_DISABLE_RACE winner=disable
PASS JDBC Tests run: 9, Failures: 0, Errors: 0, Skipped: 1
STOP verified
PASS JDBC Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
START verified pid=<restarted PID> elapsed_ms=<duration>
PASS bounded JDBC outage and restart persistence
PASS restored history, data, audit, ownership and ACLs
STOP verified
RETAIN private disposable artifacts
PASS Identity PostgreSQL V1 acceptance revision=<reviewed full revision> run=<new UUID>
```

The JDBC method order can vary. Require runner exit 0 and corroborate the final run UUID against its protected `run-id.txt`. Each live JDBC invocation writes a separate `jdbc-<UUID>` report directory under the protected run root. Share the sanitized output fields only.

### Failure and resume

| Last verified operation | Owner action |
| --- | --- |
| Commit or fetch completed | Rerun the transfer block. Review any path, revision or parent mismatch before switching. |
| Archive moved and fresh-root creation failed | Rerun the recovery block with the canonical root absent. It verifies the exact stopped archive with historical PID 4536 before offering `CREATE`. |
| Fresh root prepared and live approval declined | Rerun the recovery block. It verifies the existing archive, protected empty root and ports before offering `LIVE` again. |
| Any stage in a new live run fails | Preserve the new UUID, reported stage, lifecycle, exit and private artifacts. The block is bound to the earlier incident and refuses a nonempty new root. Review the new evidence before any further action. |
| New live run has an unverified startup or shutdown | Use the recorded PID evidence and the existing identity guard under owner control. Keep the root in place until the lifecycle is independently verified. |
| Shutdown verified on a later incident | Use the corresponding positive historical PID and marker with the stopped-run parameters after separate review and approval. Never-started recovery applies only to a cluster independently verified never started. |

The existing resource gates apply. They require two consecutive samples five seconds apart with at least 640 MiB available RAM, at most 50 Pages Input/sec and commit below 85%, within 180 seconds. The existing 2 GiB free-disk gate and bounded Java settings apply.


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

### Delivery review and acceptance readiness

**Failure A — fixture authorization.** At the failed revision, `IdentityPostgresIT.java:155` called `assignRole(ACTOR, actor, "operator", ...)` before publishing either worker. The fixture grants `identity.role.assign` to `operator`. The `grants.contains(assignmentPermission)` check in `AccessPolicy.java:46` causes the throw at line 48 for this input. The revised test checks the denial and absence of audit explicitly, then uses two distinct schema-owner-seeded actors, one per ordering. The target-disable test uses independent random subjects and the normal fixture operator. Each ordering holds the first transaction at commit, waits for PostgreSQL to identify the second backend as blocked, then releases the first. Exact persisted roles and request-scoped audit counts distinguish accepted and rejected operations.

**Failure B — test expectation and transaction-manager propagation.** At the failed revision, line 140 expected the boolean SQLSTATE-chain check for `08007` to be true. The reported assertion failure establishes false. The provision and audit execute within the transaction before the proxy reaches commit. In the pre-commit branch, the proxy closes the pgJDBC connection and then throws synthetic `08007`. Spring 7.1.0 `JdbcTransactionManager` translates that to a data-access runtime exception. Its superclass tries rollback for that category, and the closed driver rejects rollback with `08003`. The rollback exception replaces the commit exception. The offline JUnit regression reproduced both the replacement and retained-`08007` paths and observed attempted auto-commit restoration. The historical report evidence supplied for this review ends at the failed assertion. It does not establish the historical mutation or audit state.

The revised pre-commit branch verifies that the tagged backend is idle in an active transaction, physically closes it and invokes real pgJDBC commit on the closed connection. The post-commit branch calls real commit and then injects `08007`. Both cases require exactly one connection and one commit-boundary attempt, the expected exception category and SQLSTATE, and fresh verified runtime and observer reads for the row and audit counts. The pre-commit count is zero for each and the post-commit count is one for each. The production manager and authorization policy remain as reviewed. A closed pgJDBC connection checks its closed state before auto-commit restoration, and an open driver's false-to-true transition can issue commit. JDBC leaves active-transaction close results implementation-dependent. [Java 21 Connection contract](https://docs.oracle.com/en/java/javase/21/docs/api/java.sql/java/sql/Connection.html) · [pgJDBC 42.7.15 PgConnection](https://github.com/pgjdbc/pgjdbc/blob/REL42.7.15/pgjdbc/src/main/java/org/postgresql/jdbc/PgConnection.java)

#### JDBC method coverage

| Method | Evidence and prerequisites |
| --- | --- |
| `jdbcLifecycleHasExactlyOneAuditPerAcceptedChange` | New UUID, verified fixture operator, independent request IDs. Provision, activation, reader grant and disable commit separately. Final roles empty and total audit count four. |
| `duplicateProvisionAndGrantHaveAUniqueWinner` | Two bounded workers, fresh UUID and separate requests. Require the unique violation SQLSTATE, committed pending state and one audit before activation. Exactly one reader grant passes, with the intended domain rejection for its duplicate and three total audits. |
| `actorDisableSerializesWithGrantAndLaterGrantIsDenied` | Two separate seeded actors and observed PostgreSQL blocking in both orders. Explicit escalation denial, grant and disable audit by request, and fresh later rejection. |
| `disablingTargetSerializesWithGrantAndDisabledActorLosesAuthority` | Both ordered target races on fresh subjects. Committed disable removes any granted role. The actor race separately provides disabled-actor coverage. |
| `auditRejectionRollsBackProvisionActivationGrantAndDisable` | Fixture trigger deliberately reuses its sentinel request. Requires `P0001` at each operation and fresh reads of every preserved lifecycle state and audit total. |
| `runtimeCannotReadAuditOrWriteCatalogAndConstraintsRejectInvalidRows` | Verified runtime connection and random pending subject for the active-role constraint. Requires `42501`, `23514` and `23503`. |
| `connectionInterruptionRollsBackStateAndRequiredAudit` | Tagged verified pgJDBC backend, physical close before commit and fresh independently verified reconciliation. Live execution pending. |
| `lostCommitAcknowledgementReconcilesWithoutRetry` | Same phase setup with real commit first. Checks one row, one audit and one attempt. Live execution of the tightened test pending. |
| `outageConnectionFailsWithinDeadline` | Verified stop and port release in PowerShell, then just the outage method. Java requires both `08001` and `ConnectException` within its method deadline. Only the loopback disposable URL is supplied. Normal suite skips this method. |

#### Remaining stage matrix

These statuses describe the strongest evidence available for each stage. Every live check in the right-hand column is pending for the corrected revision.

| Stage | Status | Implementation, observed defect and validation | Required live evidence |
| --- | --- | --- | --- |
| 1. Actor-disable JDBC | OWNER LIVE VALIDATION REQUIRED | Invalid fixture delegation corrected. Java compiled. Production-policy unit tests and fixture-bound ordering design reviewed. | Four observed lock orderings across actor and target tests, exact audits and later denial. |
| 2. Connection interruption JDBC | CORRECTED AND RETESTED | Original SQLSTATE assumption disproved with real Spring transaction machinery and a controlled connection fixture. Integration suite compiled. | Closed pgJDBC session and both zero and one-row reconciliation outcomes. |
| 3. Other JDBC regressions | OWNER LIVE VALIDATION REQUIRED | All nine definitions reviewed. Tightened unique winner and authorization assertions. Offline Identity unit suite passed. | Eight normal tests passed with only outage skipped. |
| 4. JDBC outage | OWNER LIVE VALIDATION REQUIRED | Stopped and mode guards reviewed. Offline classifier rejects authentication, missing cause and timeout. Surefire outage-method selection and opt-in rejection exercised without opening a socket. | Refused TCP connection on 15432 after verified stop and one passing outage method. |
| 5. Verified restart | OWNER LIVE VALIDATION REQUIRED | Existing `pg_ctl`, marker, path, process, ports, control state and resource checks retained. Orchestration exercises restart success and gate and identity failures. | The same data directory starts again with a verified postmaster and persistent TLS and marker. |
| 6. Persistence comparison | CORRECTED AND RETESTED | Exact snapshot equality with categorized mismatch and missing/empty input rejection. Comparison fixtures passed. | Restart preserves Flyway, committed rows, rollback absence, roles, audits and object metadata. |
| 7. Backup permissions | OWNER LIVE VALIDATION REQUIRED | Existing fixture grants CONNECT, schema USAGE and SELECT including audit and Flyway. Added preflight for the seven expected readable ordinary tables and absence of RLS on them. V1 has no sequence dependencies. | Preflight succeeds as backup role and PostgreSQL accepts the actual pg_dump lock and scans. |
| 8. Backup execution | OWNER LIVE VALIDATION REQUIRED | PostgreSQL 18.7 utility version/help and production argument construction verified. Added strict schema selection, bounded lock wait, protected nonempty file, expected TOC entries and sanitized utility errors. Planner statistics excluded explicitly. | Custom archive created, readable TOC, and complete content demonstrated by restore and equality. |
| 9. Restore prerequisites | OWNER LIVE VALIDATION REQUIRED | Reviewed template0, owner, role existence, source and destination names, database ACLs and public schema policy. Restore HBA intentionally admits bootstrap only. SQL metadata comparison checks the restored database grants. | Bootstrap TLS and marker verified on the newly created restore database. |
| 10. Restore execution | OWNER LIVE VALIDATION REQUIRED | Reviewed PostgreSQL 18.7 one-transaction, exit-on-error restore and simulated arguments, sequencing and error path. | Actual zero utility exit followed by an exact destination snapshot. |
| 11. Restored ownership and ACLs | OWNER LIVE VALIDATION REQUIRED | Default pg_restore ownership and ACL replay retained. Snapshot covers owners, ACLs and effective SQL privileges. No role or database-identity normalization beyond omitting database names and OIDs. | Restored object owners, grants and effective privileges match the source. |
| 12. Snapshot equality | CORRECTED AND RETESTED | Categorized exact comparison, explicit catalog search path, added function definition digest and signatures, stable ordering. Counts distinguish empty data from missing sections. Comparisons cover negative probes, restart, post-restore source and restored database. | All four comparisons pass on PostgreSQL 18.7. |
| 13. Final shutdown | OWNER LIVE VALIDATION REQUIRED | Existing guarded native shutdown followed by PID absence, PID-file removal, both ports and clean control state. Success and uncertain-stop fixtures exercised. | Final live stop verified before the revision-bound pass. |
| 14. Acceptance reporting | CORRECTED AND RETESTED | Per-invocation protected Surefire report, freshness, test set and skip coherence. Missing, malformed, stale and secret-bearing report fixtures plus real opt-in rejection passed. Utility failures and snapshots report safe categories. | Fresh normal/outage reports and complete runner exit 0 with the same marker and revision. |
| 15. Owner recovery and delivery | OWNER LIVE VALIDATION REQUIRED | Positive historical PID archive mode supports collisions, ACL copying and re-verification after a partial move. Commands parsed locally. No protected transfer, archive or owner operation was executed in the development workspace. | Transfer and independent revision/path checks, stopped/archive verification, separate approvals, and guarded live run. |

The pre-dump source hash and both post-restore hashes cover all V1 relations with row counts, primary-key ordering, UTC timestamps, JSON serialization, nullable audit fields and Flyway checksum. The snapshot records constraints, indexes, trigger definitions and the fixture function body. The restore runs inside the same cluster, where the global roles already exist. The schema-selected custom archive does not supply cluster roles or database-level ACLs. The runner explicitly creates the destination and establishes database and public-schema privileges. Database-level HBA remains restricted to bootstrap for the verification database. [PostgreSQL 18 pg_dump](https://www.postgresql.org/docs/18/app-pgdump.html) · [PostgreSQL 18 pg_restore](https://www.postgresql.org/docs/18/app-pgrestore.html)

#### Five review passes

1. **Requirements and evidence.** Matched the two reported line numbers against the base commit. Separated the known assertion result from the historical transaction's unobserved durable state. Traced all nine tests and 15 remaining stages.
2. **Technical correctness.** Inspected Java 21 JDBC semantics, pgJDBC 42.7.15, Spring 7.1.0 commit and rollback dispatch, Surefire 3.6.1 configuration and PostgreSQL 18.7 utilities. Maven 3.10.2, Flyway 12.11.0, Jackson 3.1.9 migration overrides and bounded Maven JVM options remain pinned. The configured report directory was exercised through real Surefire.
3. **End-to-end integration.** Followed verified process startup to migration, negative probes, transactions, shutdown, outage, restart, snapshots, dump, transactional restore and final stop. Synthetic runs verified suppression of final success on blocked preflight, resource gates, identity uncertainty and failed shutdown.
4. **Security and fault tolerance.** Reviewed the assignment and audit boundaries, commit reconciliation, least-privilege backup, boot-only restore endpoint, explicit TLS/SCRAM/channel binding, report sanitization and protected archive handling. No retained material was opened and no database was started or queried during development validation.
5. **Delivery and efficiency.** Limited tracked edits to the eight listed paths based on the exact parent. Owner commands separately verify local and private revision, archive state and live approval. Existing unrelated work, historical archives and the owner's Maven cache stay outside delivery. Offline tooling reused existing files in a workspace scratch cache.

#### Executed validation in D:\JARVIS

| Command or invocation | Exit | Observed result |
| --- | --- | --- |
| `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/Invoke-IdentityPostgresAcceptance.ps1 -ValidateOffline` | 1 | The workspace's default offline cache could not resolve its cached Spring Boot 4.2.0 parent by repository provenance. This occurred before any database operation. The private owner's cache was outside this check. |
| Cached Maven 3.10.2 launcher, `-o -B -ntp -C -DforkCount=0 test`, via the runner's Java 21 invocation and workspace scratch cache | 0 | 62 Identity unit tests passed, with zero failures, errors or skips. Maven compiled `IdentityPostgresIT` with the unit test sources. |
| Same launcher, `-Pidentity-migration-tooling -DincludeArtifactIds=flyway-maven-plugin org.apache.maven.plugins:maven-dependency-plugin:3.11.0:resolve-plugins` | 0 | Flyway tooling resolved from existing cached artifacts. |
| Same launcher, `flyway:info` with the runner's nonexistent socket factory | 1, expected | Exact pgJDBC socket-factory rejection before socket creation. |
| Same launcher, `-DforkCount=0 -Dtest=IdentityPostgresIT#outageConnectionFailsWithinDeadline -Djarvis.identity.acceptance=false -Djarvis.identity.acceptance.outage=true test`, with a fresh report directory | 1, expected | A fresh Surefire initialization failure confirmed exact test selection, report location and pre-connection opt-in rejection. |
| `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/tests/Test-IdentityPostgresAcceptance.ps1` | 0 | 18 resource cases, seven report cases, four snapshot cases, native/probe checks, started and never-started archive recovery, backup/restore argument and error fixtures, and 17 orchestration scenarios. |
| `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/tests/Test-IdentityPostgresProcessIdentity.ps1` | 0 | One valid and five rejected process identity cases. |
| `python-services\ai-intelligence\.venv\Scripts\python.exe -m unittest discover -s scripts/tests -p test_foundation_contracts.py` | 0 | Seven foundation checks on Python 3.12.10. |
| Installed `pg_dump.exe --version`, `pg_restore.exe --version` and both `--help` calls | 0 | Both utilities reported PostgreSQL 18.7. The schema, archive, TOC, exit and transaction flags were available. |
| Installed `pg_restore.exe --list` on a synthetic XML file | 1, expected | The actual utility rejected invalid archive input without a database connection. |
| Windows PowerShell AST parsing for both owner blocks, `git.exe ls-remote D:\JARVIS HEAD`, and scoped `git diff --check` | 0 | Both blocks parsed and the local Git transport returned the expected base. The scoped diff passed whitespace validation. The protected transfer requires the owner. |

The scratch Maven cache combined existing local artifacts and matched their cached mirror ID. No dependency versions changed and no dependencies were downloaded. The final bounded offline gate passed at 1,827 and 1,824 MiB available, zero pages input/sec in both samples, and 75.92% and 75.89% commit. These are pre-run samples. Live PostgreSQL operations and permanent-laptop workload measurements remain pending.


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
