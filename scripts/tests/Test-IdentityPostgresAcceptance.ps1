Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$parseErrors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile(
    (Join-Path $repo 'scripts\Invoke-IdentityPostgresAcceptance.ps1'),[ref]$null,[ref]$parseErrors)
if ($parseErrors) { throw ($parseErrors | Out-String) }
# Load definitions without entering live mode or changing execution policy.
foreach ($statement in $ast.EndBlock.Statements) {
    if ($statement -is [System.Management.Automation.Language.FunctionDefinitionAst]) {
        . ([scriptblock]::Create($statement.Extent.Text))
    }
}

function Assert-True($Condition, [string]$Description) {
    if (!$Condition) { throw $Description }
}

$fixture = New-Run $repo
$fixture.Module = $repo
foreach ($path in @('D:\JARVIS','C:\Users\91883_fguq5ef\Documents\JARVIS-isolated')) {
    $candidate = New-Run $path
    Assert-True ($candidate.Root -ceq "$path\backend\identity-security\target\identity-postgres-acceptance") 'disposable path'
    $conn = Connection $candidate $candidate.Db app
    Assert-True ($conn -match '\bport=15432\b' -and $conn.Contains($path.Replace('\','/'))) 'relative CA and fixed port'
}
Assert-True ((Quote-Native 'C:\fixture path\') -ceq '"C:\fixture path\\"') 'native trailing slash quoting'
Assert-True ((Scram-Verifier 'synthetic-fixture') -match '^SCRAM-SHA-256\$4096:[A-Za-z0-9+/]+=+\$[A-Za-z0-9+/]+=:[A-Za-z0-9+/]+=$') 'SCRAM verifier format'
$shell = Join-Path $PSHOME powershell.exe
$result = Invoke-Native $fixture $shell @('-NoProfile','-Command','if ($env:PGPASSWORD -eq "fixture-only") { exit 0 }; exit 8') 10 @{ PGPASSWORD='fixture-only' }
Assert-True ($result.Code -eq 0) 'child credential injection'
try {
    Checked $fixture 'native command failure' $shell @('-NoProfile','-Command','exit 7') 10 | Out-Null
    throw 'nonzero exit accepted'
} catch { Assert-True ($_.Exception.Message -eq 'command-failed (native command failure exit 7)') 'native exit classification' }
try {
    Invoke-Native $fixture $shell @('-NoProfile','-Command','Start-Sleep -Seconds 20') 1 | Out-Null
    throw 'deadline accepted'
} catch { Assert-True ($_.Exception.Message -eq 'timeout') 'native timeout classification' }
try {
    Remove-ApprovedRoot $fixture 'C:\unverified'
    throw 'unverified cleanup accepted'
} catch { Assert-True ($_.Exception.Message -eq 'cleanup-prerequisite-missing') 'cleanup rejects before filesystem access' }

$fixture = New-Run $repo
$fixture.Java = 'mock-java'
$fixture.MavenArgs = @('-o')
function Checked($Run, $Label, $File, $Arguments, $Seconds, $Variables) { }
function Invoke-Native($Run, $File, $Arguments, $Seconds, $Variables) {
    Assert-True ($Arguments -contains 'flyway:info' -and
        $Arguments -contains '-Dflyway.target=1' -and
        $Arguments -contains "-Dflyway.locations=filesystem:$($Run.Module.Replace('\','/'))/src/main/resources/db/migration" -and
        $Arguments -match '127\.0\.0\.1:15432/.*\?socketFactory=jarvis\.acceptance\.NoSocketFactory$') 'offline probe arguments'
    $script:probeResult
}
$expectedRejection = 'The SocketFactory class provided jarvis.acceptance.NoSocketFactory could not be instantiated.'
foreach ($case in @(
    @{ Code=1; Out=$expectedRejection; Accept=$true },
    @{ Code=1; Out='Unknown configuration property: flyway.example'; Accept=$false },
    @{ Code=0; Out=$expectedRejection; Accept=$false },
    @{ Code=2; Out=$expectedRejection; Accept=$false }
)) {
    $script:probeResult = @{ Code=$case.Code; Out=$case.Out; Err='' }
    $accepted = $true
    try { Test-OfflineDependencies $fixture } catch {
        Assert-True ($_.Exception.Message -eq 'offline-flyway-preflight-failed') 'probe rejection classification'
        $accepted = $false
    }
    Assert-True ($accepted -eq $case.Accept) 'strict Flyway rejection'
}

function Assert-Owner($Run, $Revision, $Cleanup) {
    if ($script:scenario -eq 'owner') { throw 'owner-checkout-or-revision-invalid' }
}
function Guard($Run, [switch]$Running) {
    if ($script:scenario -eq 'guard' -or ($Running -and $script:scenario -eq 'identity')) { throw 'guard-rejection' }
    if ($Running) { 101 }
}
function Assert-Ports($Run) { }
function Assert-Resources($Run) { if ($script:scenario -eq 'resources') { throw 'resource-gate-rejected' } }
function Initialize-Tools($Run) { }
function Test-OfflineDependencies($Run) { if ($script:scenario -eq 'cache') { throw 'offline-dependencies-missing' } }
function Initialize-Cluster($Run) { $script:calls.Add('provision'); $Run.Passwords.app = 'fixture-only' }
function Checked($Run, $Label, $File, $Arguments, $Seconds, $Variables) {
    if ($Label -eq 'start disposable postmaster' -and $script:scenario -eq 'startup') { throw 'command-failed (startup exit 1)' }
    if ($Label -eq 'fast shutdown') { $script:calls.Add('stop') }
}
function Measure-Postmaster($Run, $Phase) { }
function Assert-Stopped($Run) { if ($script:scenario -eq 'shutdown') { throw 'shutdown-unverified' } }
function Initialize-Roles($Run) { $script:calls.Add('sql') }
function Invoke-Migration($Run) {
    $script:calls.Add('migration')
    if ($script:scenario -eq 'uncertain') { throw 'timeout' }
}
function Test-Authentication($Run) { }
function Invoke-Jdbc($Run, [switch]$Outage) { }
function Test-Restart($Run) { }
function Test-BackupRestore($Run) { }
function Remove-ApprovedRoot($Run, $Cleanup) { $script:calls.Add('cleanup') }

$cases = @(
    @{ Name='success'; Approved=$true; Code=0; Calls='provision,sql,migration,stop,cleanup'; Lifecycle='stopped-verified' }
    @{ Name='retained'; Approved=$true; Code=0; Calls='provision,sql,migration,stop'; Lifecycle='stopped-verified' }
    @{ Name='unapproved'; Approved=$false; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='owner'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='guard'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='resources'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='cache'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='startup'; Approved=$true; Code=1; Calls='provision'; Lifecycle='startup-unverified' }
    @{ Name='identity'; Approved=$true; Code=1; Calls='provision'; Lifecycle='startup-unverified' }
    @{ Name='uncertain'; Approved=$true; Code=1; Calls='provision,sql,migration,stop'; Lifecycle='stopped-verified' }
    @{ Name='shutdown'; Approved=$true; Code=1; Calls='provision,sql,migration,stop'; Lifecycle='shutdown-unverified' }
)
foreach ($case in $cases) {
    $script:scenario = $case.Name
    $script:calls = New-Object 'Collections.Generic.List[string]'
    $run = New-Run $repo
    $cleanup = $run.Root
    if ($case.Name -eq 'retained') { $cleanup = '' }
    $code = Invoke-Acceptance $run ('a' * 40) $case.Approved $cleanup
    Assert-True ($code -eq $case.Code -and ($script:calls -join ',') -ceq $case.Calls -and
        $run.Lifecycle -ceq $case.Lifecycle -and !$run.Passwords.Count) "scenario $($case.Name)"
}
Write-Host "PASS $($cases.Count) orchestration scenarios plus Flyway rejection, native process, SCRAM, path and cleanup checks"
