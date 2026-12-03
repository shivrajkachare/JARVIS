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

function Assert-ProbeOutcome([scriptblock]$Probe, [string]$Expected) {
    $observed = ''
    try { & $Probe | Out-Null } catch { $observed = $_.Exception.Message }
    Assert-True ($observed -ceq $Expected) "probe outcome '$observed', expected '$Expected'"
}

& {
    function Get-Counter($Counter, $SampleInterval, [switch]$Continuous, $ErrorAction) {
        Assert-True ($SampleInterval -eq 5 -and $Continuous -and $ErrorAction -eq 'Stop') 'counter cadence'
        $start = [datetime]::Now.AddSeconds(-1)
        foreach ($reading in $case.Readings) {
            $clock.ElapsedMilliseconds = $clock.Reads * 5000
            $stamp = $start.AddMilliseconds($clock.Reads++)
            $values = @(640.0,50.0,84.99)
            switch ($reading) {
                'spike' { $values[1] = 123.95 }
                'ram' { $values[0] = 639.0 }
                'commit' { $values[2] = 85.0 }
                'deadline' { $clock.ElapsedMilliseconds = 180000 }
                'gap' { $clock.ElapsedMilliseconds += 6000 }
                'invalid' { $values[1] = [double]::NaN }
                'stale' { $stamp = $stamp.AddSeconds(-6) }
                'duplicate-timestamp' { $stamp = $start }
                'denied' { throw 'provider-access-denied' }
            }
            $samples = @(for ($index = 0; $index -lt 3; $index++) {
                if ($reading -eq 'missing' -and $index -eq 2) { continue }
                $path = $Counter[$index]
                if ($reading -eq 'duplicate-path') { $path = $Counter[0] }
                [pscustomobject]@{ Status=0; CookedValue=$values[$index]; Path=('\\' + [Environment]::MachineName + $path) }
            })
            [pscustomobject]@{ Timestamp=$stamp; CounterSamples=$samples }
        }
    }
    $cases = @(
        @{ Readings=@('pass','pass'); Reason='resource-stabilized' },
        @{ Readings=@('spike','pass','pass'); Reason='resource-stabilized' },
        @{ Readings=@('pass','spike','pass','pass'); Reason='resource-stabilized' },
        @{ Readings=@('spike','pass','spike','pass','spike','pass','pass'); Reason='resource-stabilized' },
        @{ Readings=(@('spike') * 36 + 'deadline'); Reason='resource-gate-rejected' },
        @{ Readings=@('pass','ram','pass','pass'); Reason='resource-stabilized' },
        @{ Readings=@('pass','commit','pass','pass'); Reason='resource-stabilized' },
        @{ Readings=@('pass','deadline'); Reason='resource-gate-rejected' },
        @{ Readings=@('denied'); Reason='provider-access-denied' },
        @{ Readings=@('missing'); Reason='resource-sample-unavailable' },
        @{ Readings=@('invalid'); Reason='resource-sample-unavailable' },
        @{ Readings=@('stale'); Reason='resource-sample-unavailable' },
        @{ Readings=@('duplicate-path'); Reason='resource-sample-unavailable' },
        @{ Readings=@('pass','duplicate-timestamp'); Reason='resource-sample-unavailable' },
        @{ Readings=@('pass','gap'); Reason='resource-sample-unavailable' }
    )
    foreach ($case in $cases) {
        $clock = @{ ElapsedMilliseconds=0; Reads=0 }
        $reason = ''
        try { Wait-ResourceSamples $clock } catch { $reason = $_.Exception.Message }
        Assert-True ($reason -ceq $case.Reason -and $clock.Reads -eq $case.Readings.Length) "resource fixture $($case.Readings -join ','): $reason"
    }
    function Invoke-Native($Run, $File, $Arguments, $Seconds, $Variables, [switch]$ResourceProgress) {
        Assert-True ($Seconds -eq 180 -and $ResourceProgress -and $Arguments -contains '-EncodedCommand') 'outer deadline'
        if ($nativeCase -eq 'timeout') { throw 'native-process-timeout' }
        if ($nativeCase -eq 'stale-result') {
            return @{ Code=0; Out="RESOURCE_SAMPLE_UTC_TICKS $([datetime]::UtcNow.AddSeconds(-6).Ticks)"; Err='' }
        }
        @{ Code=2; Out=''; Err='' }
    }
    foreach ($nativeCase in 'timeout','invalid','stale-result') {
        $reason = ''
        try { Assert-Resources (New-Run $repo) } catch { $reason = $_.Exception.Message }
        $expected = if ($nativeCase -eq 'timeout') { 'resource-gate-rejected' } else { 'resource-sample-unavailable' }
        Assert-True ($reason -ceq $expected) "native telemetry case $nativeCase"
    }
    Write-Host 'PASS 18 resource stabilization scenarios'
}

& {
    $reportRoot = Join-Path (Join-Path $repo 'backend\identity-security\target') "report-fixture-$([guid]::NewGuid())"
    New-Item -ItemType Directory -Path $reportRoot | Out-Null
    $report = Join-Path $reportRoot report.xml
    $test = 'outageConnectionFailsWithinDeadline'
    $name = 'com.jarvis.identity.domain.IdentityPostgresIT'
    $marker = [guid]::NewGuid().ToString()
    $start = [datetime]::UtcNow.AddMinutes(-1)
    Assert-ProbeOutcome { Read-JdbcReport $report $start @($test) $marker } 'jdbc-report-missing'
    '<wrong' | Set-Content -LiteralPath $report -Encoding Ascii
    Assert-ProbeOutcome { Read-JdbcReport $report $start @($test) $marker } 'jdbc-report-invalid'
    Assert-ProbeOutcome { Read-JdbcReport $report ([datetime]::UtcNow.AddMinutes(1)) @($test) $marker } 'jdbc-report-stale'
    '<!DOCTYPE testsuite [<!ENTITY secret SYSTEM "file:///unread">]><testsuite>&secret;</testsuite>' |
        Set-Content -LiteralPath $report -Encoding Ascii
    Assert-ProbeOutcome { Read-JdbcReport $report $start @($test) $marker } 'jdbc-report-invalid'
    $passing = "<testsuite name='$name' tests='1' errors='0' failures='0' skipped='0'><testcase name='$test' classname='$name'/></testsuite>"
    $passing | Set-Content -LiteralPath $report -Encoding Ascii
    Assert-True (Read-JdbcReport $report $start @($test) $marker) 'fresh exact outage report'
    $passing.Replace("name='$test'", "name='private-secret-fixture'") | Set-Content -LiteralPath $report -Encoding Ascii
    Assert-ProbeOutcome { Read-JdbcReport $report $start @($test) $marker } 'jdbc-report-invalid'
    "<testsuite name='$name'><testcase name='$test' classname='$name'><failure type='org.opentest4j.AssertionFailedError' message='private-secret-fixture'>private-secret-fixture</failure></testcase></testsuite>" |
        Set-Content -LiteralPath $report -Encoding Ascii
    $result = @(Read-JdbcReport $report $start @($test) $marker 6>&1)
    Assert-True ($result[-1] -eq $false -and ($result -join ' ') -notmatch 'private-secret-fixture' -and
        ($result -join ' ') -match 'category=assertion') 'report failure output redacts raw fields'
    Write-Host 'PASS seven JDBC report scenarios'
}

& {
    $snapshot = "SNAPSHOT data`nx`nSNAPSHOT ownership`nx`nSNAPSHOT grants`nx`nSNAPSHOT metadata`nx`nSNAPSHOT privileges`nx"
    Assert-SnapshotEqual $snapshot $snapshot fixture
    Assert-ProbeOutcome { Assert-SnapshotEqual $snapshot ($snapshot.Replace("grants`nx","grants`ny")) fixture } 'snapshot-comparison-failed'
    Assert-ProbeOutcome { Assert-SnapshotEqual $snapshot ($snapshot.Replace('SNAPSHOT grants','invalid')) fixture } 'snapshot-sections-invalid'
    Assert-ProbeOutcome { Assert-SnapshotEqual $snapshot ($snapshot.Replace("grants`nx","grants`n")) fixture } 'snapshot-section-empty'
    Write-Host 'PASS four snapshot comparison scenarios'
}

& {
    $run = New-Run $repo
    $run.Sid = 'fixture-owner'
    $run.Passwords = @{backup='synthetic'; boot='synthetic'}
    $calls = New-Object 'Collections.Generic.List[string]'
    function Assert-Resources($Run) {}
    function Assert-Running($Run) {}
    function Assert-Private($Path,$Sid,[switch]$File) {
        Assert-True ($File -and $Path.EndsWith('identity.dump')) 'dump ACL check'
    }
    function Test-Path($LiteralPath,$PathType) { $PathType -eq 'Leaf' }
    function Get-Item($LiteralPath,[switch]$Force) { @{Length=100} }
    function Snapshot($Run,$Database) {
        $calls.Add("snapshot-$Database")
        "SNAPSHOT data`nx`nSNAPSHOT ownership`nx`nSNAPSHOT grants`nx`nSNAPSHOT metadata`nx`nSNAPSHOT privileges`nx"
    }
    function Sql($Run,$Database,$Role,$Body) {
        if ($Role -eq 'backup') {
            Assert-True ($Database -ceq $Run.Db -and $Body -match 'has_table_privilege') 'backup grants preflight'
            't'
        } elseif ($Database -eq 'postgres') {
            Assert-True ($Body -match 'TEMPLATE template0 OWNER identity_accept_boot' -and
                $Body -match 'REVOKE CONNECT, TEMPORARY') 'restore database policy'
        } else {
            Assert-True ($Database -ceq $Run.Restore -and $Body -match 'REVOKE ALL ON SCHEMA public') 'restore schema policy'
        }
    }
    function Invoke-Native($Run,$File,$Arguments,$Seconds,$Variables) {
        $joined = $Arguments -join ' '
        if ($File.EndsWith('pg_dump.exe')) {
            Assert-True ($Seconds -eq 60 -and $Arguments -contains '--format=custom' -and $Arguments -contains '--schema=identity' -and
                $joined -match 'hostaddr=127\.0\.0\.1 port=15432 dbname=jarvis_identity_acceptance user=identity_accept_backup' -and
                $joined -match 'sslmode=verify-full.*channel_binding=require require_auth=scram-sha-256') 'backup native arguments'
            $calls.Add('dump')
        } elseif ($Arguments[0] -eq '--list') {
            Assert-True ($Arguments.Count -eq 2 -and $Seconds -eq 15 -and !$Variables.Count) 'offline archive listing'
            $calls.Add('list')
            return @{Code=0; Err=''; Out="1; 0 7 TABLE DATA identity flyway_schema_history identity_accept_owner`n2; 0 8 TABLE DATA identity security_audit identity_accept_owner"}
        } else {
            Assert-True ($File.EndsWith('pg_restore.exe') -and $Seconds -eq 60 -and
                $Arguments -contains '--exit-on-error' -and $Arguments -contains '--single-transaction' -and
                $joined -match 'port=15432 dbname=jarvis_identity_restore_acceptance user=identity_accept_boot') 'restore native arguments'
            $calls.Add('restore')
            if ($failRestore) { return @{Code=1; Err='permission denied private-secret-fixture'; Out=''} }
        }
        @{Code=0; Err=''; Out=''}
    }
    $failRestore = $false
    Test-BackupRestore $run
    Assert-True (($calls -join ',') -ceq ('snapshot-jarvis_identity_acceptance,dump,list,restore,' +
        'snapshot-jarvis_identity_acceptance,snapshot-jarvis_identity_restore_acceptance')) 'backup and restore ordering'
    $failRestore = $true
    $failure = @(Assert-ProbeOutcome { Test-BackupRestore $run } 'archive-utility-failed' 6>&1) -join ' '
    Assert-True ($failure -match 'utility=pg_restore step=restore exit=1.*category=permission' -and
        $failure -notmatch 'private-secret-fixture') 'restore error redaction'
    Write-Host 'PASS backup and restore arguments, ordering and sanitized failure'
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
. (Join-Path $repo 'scripts\IdentityPostgresProcessIdentity.ps1')
$arguments = @('', 'a b', 'a"b', 'C:\folder with spaces\', 'slash\"quote', '\q')
$line = 'fixture.exe ' + (($arguments | ForEach-Object { Quote-Native $_ }) -join ' ')
$parsed = [JarvisWindowsCommandLine]::Split($line)
Assert-True ($parsed.Length -eq $arguments.Count + 1) 'Windows argv count'
for ($index = 0; $index -lt $arguments.Count; $index++) {
    Assert-True ($parsed[$index + 1] -ceq $arguments[$index]) 'Windows argv round trip'
}
$startArgs = @('-NoProfile','-NonInteractive','-Command')
$result = Invoke-Native $fixture $shell ($startArgs + 'exit 7') 10
Assert-True ($result.Code -eq 7) 'captured native nonzero exit'
try {
    Invoke-Native $fixture (Join-Path $repo 'missing-fixture-executable.exe') @('secret-fixture') 5 | Out-Null
    throw 'invalid executable accepted'
} catch { Assert-True ($_.Exception.Message -ceq 'native-launch-failed (category=win32)') 'sanitized launch error' }

$oldHost = $env:PGHOST
$oldPassword = $env:PGPASSWORD
try {
    $env:PGHOST = 'forbidden-fixture-host'
    $env:PGPASSWORD = 'forbidden-fixture-password'
    $result = Invoke-Native $fixture $shell ($startArgs + 'if ($env:PGHOST -or $env:PGPASSWORD) { exit 9 }; exit 0') 10
    Assert-True ($result.Code -eq 0) 'inherited PostgreSQL environment stripped'
} finally {
    $env:PGHOST = $oldHost
    $env:PGPASSWORD = $oldPassword
}

$payload = ('x' * 1048576) + 'END'
$result = Invoke-Native $fixture $shell ($startArgs + '$text = [Console]::In.ReadToEnd(); [Console]::Write("$($text.Length):$($text.EndsWith(''END''))")') 10 -InputText $payload
Assert-True ($result.Code -eq 0 -and $result.Out -ceq "$($payload.Length):True") 'complete input through EOF'
$result = Invoke-Native $fixture $shell ($startArgs + '[Console]::Out.Write("o" * 262144); [Console]::Error.Write("e" * 262144)') 10
Assert-True ($result.Code -eq 0 -and $result.Out.Length -eq 262144 -and $result.Err.Length -eq 262144) 'both capture streams drained'
try {
    Invoke-Native $fixture $shell ($startArgs + '[Console]::Out.Write("o" * 2200000)') 10 | Out-Null
    throw 'capture limit ignored'
} catch { Assert-True ($_.Exception.Message -ceq 'native-stream-limit') 'capture size limit' }

foreach ($case in @(
    @{ Script='exit 2'; Text=('x' * 800); Failure='native-stdin-flush-failed' },
    @{ Script='exit 0'; Text=$payload; Failure='native-stdin-write-failed' },
    @{ Script='[void][Console]::In.Read(); exit 2'; Text=$payload; Failure='native-stdin-write-failed' },
    @{ Script='Start-Sleep -Seconds 20'; Text=$payload; Failure='native-stdin-write-timeout' },
    @{ Script='Start-Sleep -Seconds 20'; Text=('x' * 800); Failure='native-stdin-flush-timeout' }
)) {
    try {
        Invoke-Native $fixture $shell ($startArgs + $case.Script) 3 -InputText $case.Text | Out-Null
        throw 'incomplete required input accepted'
    } catch {
        Assert-True ($_.Exception.Message -match ('^' + $case.Failure + '(?: \(category=io(?: exit=\d+)?\))?$')) (
            "required input outcome: $($_.Exception.Message)")
    }
}
$closeSource = 'using System; using System.Runtime.InteropServices;
public static class FixtureStdin {
    [DllImport("kernel32.dll")] private static extern IntPtr GetStdHandle(int kind);
    [DllImport("kernel32.dll")] private static extern bool CloseHandle(IntPtr handle);
    public static void Close() {
        if (!CloseHandle(GetStdHandle(-10))) throw new InvalidOperationException();
    }
}'
$closeScript = "Add-Type -TypeDefinition '$closeSource'; [FixtureStdin]::Close(); Start-Sleep -Seconds 15"
$closeArgs = @('-NoProfile','-NonInteractive','-EncodedCommand',[Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($closeScript)))
try {
    Invoke-Native $fixture $shell $closeArgs 8 -InputText $payload | Out-Null
    throw 'child closed stdin while still running'
} catch {
    Assert-True ($_.Exception.Message -ceq 'native-stdin-write-failed (category=io)') 'closed stdin before process exit'
}
Write-Host 'PASS native input, launch, quoting, environment and capture cases'
try {
    Checked $fixture 'native command failure' $shell @('-NoProfile','-Command','exit 7') 10 -NoCapture | Out-Null
    throw 'nonzero exit accepted'
} catch { Assert-True ($_.Exception.Message -eq 'command-failed (native command failure exit 7)') 'native exit classification' }
try {
    Invoke-Native $fixture $shell @('-NoProfile','-Command','Start-Sleep -Seconds 20') 1 | Out-Null
    throw 'deadline accepted'
} catch { Assert-True ($_.Exception.Message -eq 'native-process-timeout') 'native timeout classification' }
try {
    Invoke-Native $fixture $shell @('-NoProfile','-Command','Start-Sleep -Seconds 20') 1 -NoCapture | Out-Null
    throw 'uncaptured deadline accepted'
} catch { Assert-True ($_.Exception.Message -eq 'native-process-timeout') 'lifecycle timeout classification' }

foreach ($capture in @($true,$false)) {
    $name = 'Local\JarvisAcceptanceTest-' + [guid]::NewGuid()
    $ready = [Threading.EventWaitHandle]::new($false,'ManualReset',"$name-ready")
    $release = [Threading.EventWaitHandle]::new($false,'ManualReset',"$name-release")
    $done = [Threading.EventWaitHandle]::new($false,'ManualReset',"$name-done")
    try {
        $child = @"
`$ErrorActionPreference = 'Stop'
[void][Threading.EventWaitHandle]::OpenExisting('$name-ready').Set()
[void][Threading.EventWaitHandle]::OpenExisting('$name-release').WaitOne(12000)
[void][Threading.EventWaitHandle]::OpenExisting('$name-done').Set()
"@
        $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($child))
        $launch = "& cmd.exe /d /c start /b powershell.exe -NoProfile -NonInteractive -EncodedCommand $encoded; exit `$LASTEXITCODE"
        if ($capture) {
            try {
                Invoke-Native $fixture $shell @('-NoProfile','-NonInteractive','-Command',$launch) 5 | Out-Null
                throw 'inherited streams unexpectedly reached EOF'
            } catch { Assert-True ($_.Exception.Message -eq 'native-stream-timeout') 'inherited pipe timeout after launcher exit' }
        } else {
            $result = Invoke-Native $fixture $shell @('-NoProfile','-NonInteractive','-Command',$launch) 5 -NoCapture
            Assert-True ($result.Code -eq 0) 'background launcher exit'
        }
        Assert-True ($ready.WaitOne(3000) -and !$done.WaitOne(0)) 'descendant is still alive'
    } finally {
        [void]$release.Set()
        $finished = $done.WaitOne(13000)
        $ready.Dispose()
        $release.Dispose()
        $done.Dispose()
        Assert-True ($finished) 'bounded fixture shutdown'
    }
}
try {
    Remove-ApprovedRoot $fixture 'C:\unverified'
    throw 'unverified cleanup accepted'
} catch { Assert-True ($_.Exception.Message -eq 'cleanup-prerequisite-missing') 'cleanup rejects before filesystem access' }

& {
    $run = New-Run $repo
    $run.Lifecycle = 'running-verified'
    $run.Passwords.wrong = 'synthetic-only'
    function Assert-Running($Run) { $script:probeGuardCalls++ }
    function Invoke-Native($Run, $File, $Arguments, $Seconds, $Variables, $InputText) {
        if ($mode -eq 'connection') {
            Assert-True (!$InputText -and $Arguments.Count -eq 5 -and
                $Arguments[0] -ceq '-X' -and $Arguments[1] -ceq '-w' -and
                $Arguments[2] -match '^--dbname=host=127\.0\.0\.1 hostaddr=127\.0\.0\.1 port=15432 dbname=jarvis_identity_acceptance ' -and
                $Arguments[3] -ceq '-c' -and $Arguments[4] -ceq '\q' -and
                $Arguments[2].Contains(' sslcertmode=disable channel_binding=require require_auth=scram-sha-256 ') -and
                $Variables.PGPASSWORD -ceq 'synthetic-only' -and
                $Variables.PGPASSFILE -ceq (Join-Path $Run.Root 'unused-client-password.conf') -and
                $Variables.PGSSLCRL -ceq (Join-Path $Run.Root 'unused-client-revocations.crl')) 'connection probe target and argv'
        } else {
            Assert-True ($Arguments[-2] -ceq '-f' -and $Arguments[-1] -ceq '-' -and
                $InputText.Contains($Run.Marker) -and $InputText.Contains('\echo ACCEPTANCE_SQL_COMPLETE')) 'SQL session fence'
            if (!$case.ContainsKey('Positive')) {
                Assert-True ($InputText -match '(?s)BEGIN;\s+\\set ON_ERROR_STOP off\s+SELECT 1;\s+\\echo ACCEPTANCE_SQLSTATE :SQLSTATE\s+\\set ON_ERROR_STOP on\s+ROLLBACK;') 'probe SQLSTATE and rollback ordering'
            }
        }
        $case.Result
    }
    $script:probeGuardCalls = 0
    $mode = 'connection'
    $reason = 'FATAL:  password authentication failed for user "identity_accept_app"'
    $errorLine = 'psql: error: connection to server at "127.0.0.1", port 15432 failed: ' + $reason
    foreach ($case in @(
        @{ Result=@{Code=2;Out='';Err=$errorLine}; Expected='' },
        @{ Result=@{Code=0;Out='';Err=''}; Expected='connection-negative-probe-unexpected-success' },
        @{ Result=@{Code=3;Out='';Err=$errorLine}; Expected='connection-negative-probe-wrong-exit' },
        @{ Result=@{Code=2;Out='';Err='connection timeout expired'}; Expected='connection-negative-probe-wrong-reason' },
        @{ Result=@{Code=2;Out='';Err="unrelated TLS error`n$errorLine"}; Expected='connection-negative-probe-wrong-reason' },
        @{ Result=@{Code=2;Out='';Err=$errorLine.Replace('15432','15433')}; Expected='connection-negative-probe-wrong-reason' }
    )) {
        Assert-ProbeOutcome {
            Test-ConnectionRejection $run 'fixture rejection' $run.Db app -Reason $reason -PasswordRole wrong
        } $case.Expected
    }
    Assert-True ($script:probeGuardCalls -eq 6) 'connection probes require process verification'
    $mode = 'sql'
    $marker = 'ACCEPTANCE_SESSION_VERIFIED'
    $state = 'psql:<stdin>:12: ERROR:  42501: permission denied'
    foreach ($case in @(
        @{ Result=@{Code=0;Out="$marker`nACCEPTANCE_SQLSTATE 42501`nACCEPTANCE_SQL_COMPLETE";Err=$state}; Expected='' },
        @{ Result=@{Code=0;Out="$marker`nACCEPTANCE_SQLSTATE 23505`nACCEPTANCE_SQL_COMPLETE";Err=$state.Replace('42501','23505')}; Expected='sql-negative-probe-unexpected-result' },
        @{ Result=@{Code=0;Out="$marker`nACCEPTANCE_SQLSTATE 00000`nACCEPTANCE_SQL_COMPLETE";Err=''}; Expected='sql-negative-probe-unexpected-result' },
        @{ Result=@{Code=2;Out='';Err=$state}; Expected='psql-connection-failed' },
        @{ Result=@{Code=3;Out='ACCEPTANCE_TARGET_REJECTED';Err=$state}; Expected='sql-session-verification-failed' },
        @{ Result=@{Code=0;Out=$marker;Err=''}; Expected='sql-input-completion-unverified'; Positive=$true },
        @{ Result=@{Code=0;Out="$marker`n1`nACCEPTANCE_SQL_COMPLETE";Err=''}; Expected=''; Positive=$true }
    )) {
        Assert-ProbeOutcome {
            $options = if ($case.ContainsKey('Positive')) { @{} } else { @{ExpectedState='42501'} }
            Sql $run $run.Db app 'SELECT 1' @options
        } $case.Expected
    }
    Write-Host 'PASS 13 connection and SQL probe classifier cases'
}

& {
    $run = New-Run $repo
    $marker = [guid]::NewGuid()
    function Assert-Owner($Run, $Revision, $Root) {
        Assert-True ($Root -ceq $Run.Root) 'retained path forwarded to owner guard'
        $Run.Sid = 'fixture-owner'
    }
    function Assert-PrivateTree($Run) { if ($case -eq 'tree') { throw 'private-path-invalid' } }
    function Assert-Private($Path, $Sid, [switch]$File) { }
    function Get-Content($LiteralPath, [switch]$Raw) {
        if ($case -eq 'marker') { return [guid]::Empty.ToString() }
        $marker.ToString()
    }
    function Select-String($LiteralPath, $Pattern) {
        if ($case -eq 'config-marker') { return @{ Line = "jarvis.acceptance_id = 'other'" } }
        @{ Line = "jarvis.acceptance_id = '$marker'" }
    }
    function Get-CimInstance($Class, $Filter, $OperationTimeoutSec) {
        if ($Filter -eq 'ProcessId=15492' -and $case -eq 'pid') { return @{ Name='fixture' } }
    }
    function New-ProcessFixture($Id, $Parent, $Name, $Age, $Session=0, $Command=$null, $Path=$null) {
        [pscustomobject]@{ ProcessId=$Id; ParentProcessId=$Parent; Name=$Name; SessionId=$Session
            CreationDate=([datetime]'2026-12-03').AddMilliseconds($Age); CommandLine=$Command; ExecutablePath=$Path }
    }
    function Read-RetainedProcessEvidence {
        $script:processReads++
        $manager = New-ProcessFixture 100 1 services.exe 1
        $controller = New-ProcessFixture 200 100 pg_ctl.exe 2
        $postmaster = New-ProcessFixture 300 200 postgres.exe 3
        $children = @(400..408 | ForEach-Object { New-ProcessFixture $_ 300 postgres.exe 4 })
        $processes = @($manager,$controller,$postmaster) + $children
        $services = @([pscustomobject]@{
            Name='postgresql-x64-18'; ProcessId=200; State='Running'; StartName='NT AUTHORITY\NetworkService'
            ServiceType='Own Process'
            PathName='"C:\Program Files\PostgreSQL\18\bin\pg_ctl.exe" runservice -N "postgresql-x64-18" -D "C:\Program Files\PostgreSQL\18\data" -w'
        })
        if ($case -eq 'pid-reuse') { $controller.CreationDate = $postmaster.CreationDate.AddSeconds(1) }
        if ($case -eq 'ancestry') { $children[0].ParentProcessId = 999 }
        if ($case -eq 'session') { $children[0].SessionId = 1 }
        if ($case -eq 'service-config') { $services[0].PathName += ' -o override' }
        if ($case -eq 'service-changed' -and $script:processReads -eq 2) { $services[0].ProcessId = 999 }
        if ($case -eq 'changed' -and $script:processReads -eq 2) { $children[0].CreationDate = $children[0].CreationDate.AddSeconds(1) }
        if ($case -eq 'appeared' -and $script:processReads -eq 2) { $processes += New-ProcessFixture 500 10 pg_ctl.exe 8 1 }
        if ($case -eq 'disposable') { $processes += New-ProcessFixture 500 10 postgres.exe 8 1 ('postgres -D "' + $run.Data + '"') }
        if ($case -eq 'launcher') { $processes += New-ProcessFixture 500 10 cmd.exe 8 1 'cmd.exe /C start /B postgres.exe -D data' }
        if ($case -eq 'competing-runner') { $processes += New-ProcessFixture 500 10 powershell.exe 8 1 'powershell.exe -File Invoke-IdentityPostgresAcceptance.ps1' }
        if ($case -eq 'inaccessible-shell') { $processes += New-ProcessFixture 500 10 cmd.exe 8 1 }
        if ($case -eq 'unknown') { $processes += New-ProcessFixture 500 10 postgres.exe 8 }
        if ($case -eq 'shell') {
            $cmd = Join-Path $env:SystemRoot 'System32\cmd.exe'
            $processes += New-ProcessFixture 500 10 cmd.exe 8 1 ('"' + $cmd + '" /d') $cmd
        }
        if ($case -eq 'empty-processes') { $processes = @(); $services = @() }
        $candidates = @(foreach ($process in $processes) {
            if ($process.Name -eq 'services.exe') { continue }
            $code = 2
            $sid = $null
            if ($case -eq 'owner-failure' -and $process.ProcessId -eq 400) { $code = 8 }
            if ($case -eq 'owner-conflict' -and $process.ProcessId -eq 400) { $code = 0; $sid = 'S-1-5-21-1003' }
            if ($case -in 'disposable','shell','launcher' -and $process.ProcessId -eq 500) {
                $code = 0
                $sid = 'S-1-5-21-1003'
            }
            [pscustomobject]@{ Process=$process; OwnerCode=$code; Sid=$sid }
        })
        @{ Services=$services; Processes=$processes; Candidates=$candidates }
    }
    function Test-Path($LiteralPath) {
        ($case -eq 'pid-file' -and $LiteralPath -like '*postmaster.pid') -or
            ($case -eq 'startup-artifact' -and $LiteralPath -like '*postmaster.opts')
    }
    function Assert-Ports($Run) { if ($case -eq 'port') { throw 'proposed-port-occupied' } }
    function Invoke-Native($Run, $File, $Arguments, $Seconds, $Variables) {
        Assert-True ($File -like '*pg_controldata.exe' -and
            $Arguments[0] -ceq $Run.Data) 'retained verification uses only the control file utility'
        $state = if ($case -eq 'dirty') { 'in production' } else { 'shut down' }
        $warning = if ($case -eq 'bad-control') { 'fixture CRC warning' } else { '' }
        @{Code=0; Out="Database cluster state: $state"; Err=$warning}
    }
    $expected = @{
        tree='private-path-invalid'; marker='retained-marker-mismatch'
        pid='shutdown-process-or-pid-file-remains'; 'pid-file'='shutdown-process-or-pid-file-remains'
        port='proposed-port-occupied'; dirty='shutdown-control-state-invalid'
        stopped=''; shell=''; 'empty-processes'=''; changed='retained-process-evidence-changed'
    }
    foreach ($name in @('disposable','launcher','competing-runner','inaccessible-shell','unknown','owner-failure','owner-conflict',
        'pid-reuse','ancestry','session','service-config','service-changed','appeared')) {
        $expected[$name] = 'retained-process-identity-unresolved'
    }
    foreach ($case in $expected.Keys) {
        $script:processReads = 0
        $reason = ''
        try { Verify-RetainedRun $run ('a' * 40) $run.Root $marker 15492 } catch { $reason = $_.Exception.Message }
        Assert-True ($reason -ceq $expected[$case]) "retained case $case returned '$reason'"
    }
    Write-Host "PASS $($expected.Count) retained recovery scenarios"
    $expected['pid'] = ''
    $expected['empty-processes'] = 'retained-process-evidence-unavailable'
    $expected['config-marker'] = 'retained-config-marker-mismatch'
    $expected['startup-artifact'] = 'never-started-contradictory-artifacts'
    $expected['bad-control'] = 'shutdown-control-state-invalid'
    foreach ($case in $expected.Keys) {
        $script:processReads = 0
        $reason = ''
        try { Invoke-NeverStartedRecovery $run ('a' * 40) $run.Root $marker 'verify' } catch { $reason = $_.Exception.Message }
        Assert-True ($reason -ceq $expected[$case] -and ($reason -or $null -eq $run.ServerPid)) "never-started case $case returned '$reason'"
    }
    Write-Host "PASS $($expected.Count) never-started recovery scenarios"
}

& {
    $root = (New-Run $repo).Root
    $marker = [guid]::NewGuid()
    $archive = "$root-retained-$marker"
    $history = @("$root-retained-3d98219f-8949-4504-b56e-6625ab60efad",
        "$root-retained-df702b55-1b03-4617-9759-1e21ccfd04d3",
        (Join-Path (Split-Path -Parent $root) maven-repository))
    $disk = @{}
    foreach ($path in $history + $root) { $disk[$path] = 'fixture-acl' }
    function Test-Path($LiteralPath) { $disk.ContainsKey($LiteralPath) }
    function Get-Acl($LiteralPath) { @{Sddl=$disk[$LiteralPath]} }
    function Assert-Private($Path, $Sid, [switch]$Protected) { Assert-True ($disk.ContainsKey($Path) -and $Protected) 'private fixture path' }
    function Get-ChildItem($LiteralPath, [switch]$Force) { }
    function Verify-RetainedRun($Run, $Revision, $ExactRoot, $Marker, $PreviousPid) {
        $expectedPid = if ($case -like 'started-*') { 4536 } else { $null }
        Assert-True ($PreviousPid -eq $expectedPid -and $disk.ContainsKey($ExactRoot) -and $Run.Root -ceq $ExactRoot) 'reverify exact path and historical PID'
        $Run.Sid = 'fixture-owner'
    }
    function Move-RetainedDirectory($Source, $Destination) {
        Assert-True ($Source -ceq $root -and $Destination -ceq $archive -and !$disk.ContainsKey($Destination)) 'exact non-overwriting move'
        $disk[$Destination] = $disk[$Source]
        $disk.Remove($Source)
    }
    function New-ProtectedDirectory($Path, $Security) {
        if ($case -in 'partial','started-partial') { throw 'fixture-create-failed' }
        Assert-True ($Path -ceq $root -and !$disk.ContainsKey($Path)) 'fresh canonical root creation'
        $disk[$Path] = $Security.Sddl
    }
    $disk[$archive] = 'existing-collision'
    Assert-ProbeOutcome { Invoke-NeverStartedRecovery (New-Run $repo) ('a' * 40) $root $marker archive } 'never-started-archive-collision'
    Assert-True ($disk[$archive] -ceq 'existing-collision' -and $disk.ContainsKey($root)) 'collision preserves both paths'
    $disk.Remove($archive)
    $case = 'partial'
    Assert-ProbeOutcome { Invoke-NeverStartedRecovery (New-Run $repo) ('a' * 40) $root $marker archive } 'fixture-create-failed'
    Assert-True ($disk.ContainsKey($archive) -and !$disk.ContainsKey($root)) 'partial recovery preserves archive'
    $case = 'resume'
    Invoke-NeverStartedRecovery (New-Run $repo) ('a' * 40) $root $marker create
    Assert-True ($disk[$archive] -ceq $disk[$root]) 'resumed root uses archive ACL'
    $case = 'started-collision'
    Assert-ProbeOutcome { Invoke-RetainedRecovery (New-Run $repo) ('a' * 40) $root $marker archive 4536 } 'retained-archive-collision'
    $disk.Remove($archive)
    $case = 'started-partial'
    Assert-ProbeOutcome { Invoke-RetainedRecovery (New-Run $repo) ('a' * 40) $root $marker archive 4536 } 'fixture-create-failed'
    $case = 'started-resume'
    Invoke-RetainedRecovery (New-Run $repo) ('a' * 40) $root $marker verify-archive 4536
    Invoke-RetainedRecovery (New-Run $repo) ('a' * 40) $root $marker create 4536
    Assert-True ($disk[$archive] -ceq $disk[$root]) 'resumed started run uses archive ACL'
    foreach ($path in $history) { Assert-True ($disk[$path] -ceq 'fixture-acl') 'history and Maven cache preserved' }
    Write-Host 'PASS archive collision, partial recovery and preservation'
}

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
Write-Host 'PASS 4 Flyway rejection classifier cases'

function Assert-Owner($Run, $Revision, $Cleanup) {
    if ($script:scenario -eq 'owner') { throw 'owner-checkout-or-revision-invalid' }
    $Run.Sid = 'fixture-owner'
}
function Guard($Run, [switch]$Running) {
    if ($script:scenario -eq 'guard' -or ($Running -and ($script:scenario -eq 'identity' -or
        ($script:scenario -eq 'restart-identity' -and $script:calls.Contains('outage'))))) { throw 'guard-rejection' }
    if ($Running) { 101 }
}
function Assert-Ports($Run) { }
function Assert-Resources($Run) {
    if ($script:scenario -eq 'resources' -or
        ($script:scenario -eq 'startup-resources' -and $Run.Stage -eq 'startup') -or
        ($script:scenario -eq 'restart-resources' -and $Run.Stage -eq 'outage-and-restart') -or
        ($script:scenario -eq 'backup-resources' -and $Run.Stage -eq 'backup-and-restore') -or
        ($script:scenario -eq 'jdbc-resources' -and $Run.Stage -eq 'jdbc-and-reconciliation')) { throw 'resource-gate-rejected' }
}
function Assert-Private($Path, $Sid, [switch]$Protected) { }
function Assert-RunMarker($Run, $Marker) { }
function Assert-NeverStartedArtifacts($Run) { }
function Initialize-Tools($Run) { }
function Test-OfflineDependencies($Run) { if ($script:scenario -eq 'cache') { throw 'offline-dependencies-missing' } }
function Initialize-Cluster($Run) { $script:calls.Add('provision'); $Run.Passwords.app = 'fixture-only' }
function Checked($Run, $Label, $File, $Arguments, $Seconds, $Variables, [switch]$NoCapture) {
    if ($Label -in 'start disposable postmaster','fast shutdown') {
        Assert-True ($NoCapture -and $Seconds -eq 35 -and $Arguments -contains '-w') 'bounded lifecycle execution without pipes'
    }
    if ($Label -eq 'start disposable postmaster' -and $script:scenario -eq 'startup') { throw 'command-failed (startup exit 1)' }
    if ($Label -eq 'fast shutdown') { $script:calls.Add('stop') }
}
function Measure-Postmaster($Run, $Phase) { }
function Assert-Stopped($Run) {
    if ($script:scenario -eq 'shutdown' -and $Run.Lifecycle -eq 'shutdown-unverified') { throw 'shutdown-unverified' }
}
function Initialize-Roles($Run) { $script:calls.Add('sql') }
function Invoke-Migration($Run) {
    $script:calls.Add('migration')
    if ($script:scenario -eq 'uncertain') { throw 'timeout' }
}
function Test-Authentication($Run) {
    if ($script:scenario -eq 'auth-uncertain') { throw 'native-stdin-flush-failed (category=io exit=2)' }
}
function Invoke-Jdbc($Run, [switch]$Outage) {
    if ($Outage) {
        Assert-True ($Run.Lifecycle -eq 'stopped-verified') 'outage requires verified shutdown'
        $script:calls.Add('outage')
    } else {
        Assert-Resources $Run
        Assert-Running $Run
    }
}
function Snapshot($Run, $Database) {
    Assert-True ($Run.Lifecycle -eq 'running-verified') 'snapshot requires verified startup'
    $script:calls.Add('snapshot')
    "SNAPSHOT data`nx`nSNAPSHOT ownership`nx`nSNAPSHOT grants`nx`nSNAPSHOT metadata`nx`nSNAPSHOT privileges`nx"
}
function Test-BackupRestore($Run) { Assert-Resources $Run; Assert-Running $Run }
function Remove-ApprovedRoot($Run, $Cleanup) { $script:calls.Add('cleanup') }

$cases = @(
    @{ Name='success'; Approved=$true; Code=0; Calls='provision,sql,migration,snapshot,stop,outage,snapshot,stop,cleanup'; Lifecycle='stopped-verified' }
    @{ Name='retained'; Approved=$true; Code=0; Calls='provision,sql,migration,snapshot,stop,outage,snapshot,stop'; Lifecycle='stopped-verified' }
    @{ Name='unapproved'; Approved=$false; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='owner'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='guard'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='resources'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='startup-resources'; Approved=$true; Code=1; Calls='provision'; Lifecycle='never-started' }
    @{ Name='jdbc-resources'; Approved=$true; Code=1; Calls='provision,sql,migration,stop'; Lifecycle='stopped-verified' }
    @{ Name='restart-resources'; Approved=$true; Code=1; Calls='provision,sql,migration,snapshot,stop,outage'; Lifecycle='stopped-verified' }
    @{ Name='backup-resources'; Approved=$true; Code=1; Calls='provision,sql,migration,snapshot,stop,outage,snapshot,stop'; Lifecycle='stopped-verified' }
    @{ Name='cache'; Approved=$true; Code=1; Calls=''; Lifecycle='never-started' }
    @{ Name='startup'; Approved=$true; Code=1; Calls='provision'; Lifecycle='startup-unverified' }
    @{ Name='identity'; Approved=$true; Code=1; Calls='provision'; Lifecycle='startup-unverified' }
    @{ Name='restart-identity'; Approved=$true; Code=1; Calls='provision,sql,migration,snapshot,stop,outage'; Lifecycle='startup-unverified' }
    @{ Name='uncertain'; Approved=$true; Code=1; Calls='provision,sql,migration,stop'; Lifecycle='stopped-verified' }
    @{ Name='auth-uncertain'; Approved=$true; Code=1; Calls='provision,sql,migration,stop'; Lifecycle='stopped-verified' }
    @{ Name='shutdown'; Approved=$true; Code=1; Calls='provision,sql,migration,snapshot,stop'; Lifecycle='shutdown-unverified' }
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
Write-Host "PASS $($cases.Count) orchestration scenarios"
