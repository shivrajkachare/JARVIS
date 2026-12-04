Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'Compare-RetainedIdentityMetadata.ps1')
$sql = New-MetadataSql (Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'identity-postgres-snapshot.sql'))
if ($sql -notmatch '^BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY;' -or
    ([regex]::Matches($sql,'SELECT row_to_json')).Count -ne 6 -or $sql -match 'SNAPSHOT data|FROM identity\.' -or
    $sql -notmatch ', pg_get_functiondef\(p.oid\)' -or $sql -notmatch 'COMMIT;$') { throw 'query-scope-invalid' }

$fixture = @'
GROUP database
{"encoding":"UTF8","datlocprovider":"c","datcollate":"C","datctype":"C"}
GROUP column
{"relname":"account","attname":"account_id","format_type":"uuid","attnotnull":true,"attidentity":"","attgenerated":"","pg_get_expr":null}
GROUP routine
{"regprocedure":"identity.test_reject_required_audit()","functiondef_md5":"digest","function_text":"sensitive_body_content"}
GROUP constraint
{"relname":"account","conname":"account_pkey","pg_get_constraintdef":"PRIMARY KEY (account_id)"}
GROUP idx
{"relname":"one","pg_get_indexdef":"first"}
{"relname":"two","pg_get_indexdef":"second"}
GROUP trg
{"tgname":"test_reject_required_audit","tgenabled":"O","pg_get_triggerdef":"body"}
RAW
original
'@
$source = Read-MetadataRows $fixture
function Test-Comparison([string]$Edited,[bool]$Equivalent,[string]$Expected) {
    $other = Read-MetadataRows $Edited
    $output = @(Compare-MetadataRows $source $other 6>&1)
    if ($output[-1] -ne $Equivalent -or ($output -join ' ') -notmatch $Expected -or
        ($output -join ' ') -match 'private_secret|sensitive_body_content') { throw 'comparison-or-redaction-failed' }
}
Test-Comparison $fixture $true 'original_projection_equal=True'
Test-Comparison ($fixture.Replace('"attnotnull":true','"attnotnull":false')) $false 'field=attnotnull'
Test-Comparison ($fixture.Replace('"digest"','"different"').Replace('sensitive_body_content','private_secret')) $false 'field=functiondef_md5'
Test-Comparison ($fixture.Replace('"tgenabled":"O"','"tgenabled":"D"')) $false 'field=tgenabled'
Test-Comparison ($fixture.Replace('account_pkey','private_secret')) $false 'missing=restored'
$swapped = [regex]::Replace($fixture,'(?m)^(\{"relname":"one".*?\})(\r?\n)(\{"relname":"two".*?\})','$3$2$1')
Test-Comparison $swapped $false 'field=row_order'
try { Read-MetadataRows ($fixture.Replace('GROUP constraint','GROUP unknown')) | Out-Null; throw 'invalid-group-accepted' }
catch { if ($_.Exception.Message -ne 'metadata-group-invalid') { throw } }
Write-Host 'PASS diagnostic SQL construction, equivalent, changed, missing, order, trigger state, redaction and incomplete output fixtures'

# Independent psql -A -t fixtures. Keep all six complete PostgreSQL definitions visible.
$sourceRows = @'
"account"|"account_account_status_check"|t|t|"CHECK (((account_status)::text = ANY ((ARRAY['PENDING'::character varying, 'ACTIVE'::character varying, 'DISABLED'::character varying])::text[])))"
"security_audit"|"security_audit_action_check"|t|t|"CHECK (((action)::text = ANY ((ARRAY['ACCOUNT_PROVISIONED'::character varying, 'ACCOUNT_ACTIVATED'::character varying, 'ACCOUNT_DISABLED'::character varying, 'ROLE_ASSIGNED'::character varying])::text[])))"
"security_audit"|"security_audit_actor_kind_check"|t|t|"CHECK (((actor_kind)::text = ANY ((ARRAY['OPERATOR'::character varying, 'ACCOUNT'::character varying])::text[])))"
'@
$restoredRows = @'
"account"|"account_account_status_check"|t|t|"CHECK (((account_status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('ACTIVE'::character varying)::text, ('DISABLED'::character varying)::text])))"
"security_audit"|"security_audit_action_check"|t|t|"CHECK (((action)::text = ANY (ARRAY[('ACCOUNT_PROVISIONED'::character varying)::text, ('ACCOUNT_ACTIVATED'::character varying)::text, ('ACCOUNT_DISABLED'::character varying)::text, ('ROLE_ASSIGNED'::character varying)::text])))"
"security_audit"|"security_audit_actor_kind_check"|t|t|"CHECK (((actor_kind)::text = ANY (ARRAY[('OPERATOR'::character varying)::text, ('ACCOUNT'::character varying)::text])))"
'@
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
. (Join-Path $repo 'scripts/Invoke-IdentityPostgresAcceptance.ps1')
$run = New-Run $repo
$projection = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'identity-postgres-snapshot.sql')
$query = Get-RetainedMetadataQuery $projection
if (!$query.Contains('to_json(c.relname), to_json(k.conname), k.conenforced, k.convalidated, to_json(pg_get_constraintdef(k.oid))') -or
    !$query.Contains("WHERE n.nspname = 'identity'") -or !$query.Contains('SET LOCAL search_path = pg_catalog;') -or
    !$query.StartsWith('BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY;') -or !$query.EndsWith('COMMIT;') -or
    $query -match 'SNAPSHOT data|FROM identity\.|\\echo SNAPSHOT privileges') { throw 'targeted-query-scope-invalid' }
$sourceSnapshot = @"
SNAPSHOT data
data
SNAPSHOT ownership
owners
SNAPSHOT grants
acls
SNAPSHOT metadata
column|t
BEGIN_V1_CONSTRAINT_ROWS
$sourceRows
"account"|"account_pkey"|t|t|"PRIMARY KEY (account_id)"
END_V1_CONSTRAINT_ROWS
index
SNAPSHOT privileges
privileges
"@
$restoredSnapshot = $sourceSnapshot.Replace($sourceRows,$restoredRows)
function Sql($Run,$Database,$Role,$Body) {
    if ($Role -cne 'boot' -or ($Body -cne $projection -and $Body -cne $query)) { throw 'unexpected-snapshot-query' }
    $result = if ($Database -ceq $Run.Db) { $sourceSnapshot }
        elseif ($Database -ceq $Run.Restore) { $candidate }
        else { throw 'unexpected-database' }
    if ($Body -ceq $query) { return [regex]::Match($result,'(?ms)^SNAPSHOT metadata\r?\n(.*?)^SNAPSHOT privileges').Groups[1].Value }
    $result
}
function Assert-Running($Run) { } # Isolate the guarded owner comparison from live processes.
$candidate = $restoredSnapshot
$before = Snapshot $run $run.Db
if (![string]::Equals($before,$sourceSnapshot,'Ordinal')) { throw 'source-projection-changed' }
Assert-SnapshotEqual $before (Snapshot $run $run.Restore) 'restored-database'
if (!(Test-RetainedV1Comparison $run $query)) { throw 'owner-verification-failed' }
$candidate = $restoredSnapshot.Replace('column|t','column|f')
if (Test-RetainedV1Comparison $run $query) { throw 'retained-unrelated-metadata-accepted' }
$candidate = $sourceSnapshot
Assert-SnapshotEqual $before (Snapshot $run $run.Restore) 'restored-database'
if (Test-RetainedV1Comparison $run $query) { throw 'retained-pair-evidence-missing' }

$badRows = @(
    $restoredRows.Replace("'ACTIVE'", "'active'")
    $restoredRows.Replace(", ('ROLE_ASSIGNED'::character varying)::text", '')
    $restoredRows.Replace("'ACCOUNT'", 'NULL')
    $restoredRows.Replace('(actor_kind)::text', '(action)::text')
    $restoredRows.Replace(' = ANY ', ' <> ANY ')
    $restoredRows.Replace(' = ANY ', ' = ALL ')
    $restoredRows.Replace("('PENDING'::character varying)::text", "'PENDING'::character varying")
    $restoredRows.Replace('::character varying', '::character varying(3)')
    $restoredRows.Replace('])))"', '])) OR true)"')
    $restoredRows.Replace('"account"|', '"account_role"|')
    $restoredRows.Replace('|t|t|', '|f|t|')
    $restoredRows.Replace('|t|t|', '|t|f|')
    (($restoredRows -split '\r?\n')[0..1] -join "`n")
    ($restoredRows + "`n" + ($restoredRows -split '\r?\n')[0])
)
foreach ($bad in $badRows) {
    $candidate = $restoredSnapshot.Replace($restoredRows,$bad)
    try { Snapshot $run $run.Restore | Out-Null; throw 'invalid-restore-accepted' }
    catch { if ($_.Exception.Message -cnotin @('v1-constraint-definition-mismatch','v1-constraint-cardinality-mismatch')) { throw } }
}
$candidates = @(
    $restoredSnapshot.Replace('PRIMARY KEY (account_id)', 'UNIQUE (account_id)')
    $restoredSnapshot.Replace('column|t','column|f')
    $restoredSnapshot.Replace('acls','new-acls')
    $restoredSnapshot.Replace($restoredRows,(($restoredRows -split '\r?\n')[2,1,0] -join [Environment]::NewLine))
)
foreach ($candidate in $candidates) {
    try { Assert-SnapshotEqual $before (Snapshot $run $run.Restore) 'restored-database'; throw 'snapshot-drift-accepted' }
    catch { if ($_.Exception.Message -cne 'snapshot-comparison-failed') { throw } }
}
foreach ($invalidSource in @($restoredRows, $sourceRows.Replace("'ACTIVE'","'NEW'"), '')) {
    $sourceSnapshot = $before.Replace($sourceRows,$invalidSource)
    try { Snapshot $run $run.Db | Out-Null; throw 'invalid-source-accepted' }
    catch { if ($_.Exception.Message -cnotin @('v1-constraint-definition-mismatch','v1-constraint-cardinality-mismatch')) { throw } }
}
Write-Host "PASS complete V1 pairs, identical restore, targeted owner evidence, $($badRows.Count) rejected restores, $($candidates.Count) independent differences and 3 invalid sources"
