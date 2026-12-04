[CmdletBinding(DefaultParameterSetName='Live')]
param(
    [Parameter(ParameterSetName='Live')][Parameter(Mandatory, ParameterSetName='Retained')]
    [Parameter(Mandatory, ParameterSetName='NeverStarted')][string]$ExpectedRevision,
    [Parameter(ParameterSetName='Live')][switch]$ApproveLive,
    [Parameter(ParameterSetName='Live')][string]$CleanupRoot,
    [Parameter(Mandatory, ParameterSetName='Retained')][string]$VerifyRetainedRoot,
    [Parameter(Mandatory, ParameterSetName='Retained')]
    [Parameter(Mandatory, ParameterSetName='NeverStarted')][guid]$RetainedMarker,
    [Parameter(Mandatory, ParameterSetName='Retained')][ValidateRange(1,2147483647)][int]$RetainedPid,
    [Parameter(ParameterSetName='Retained')][switch]$ArchiveRetained,
    [Parameter(ParameterSetName='Retained')][switch]$VerifyArchivedRetained,
    [Parameter(Mandatory, ParameterSetName='NeverStarted')][string]$VerifyNeverStartedRoot,
    [Parameter(ParameterSetName='NeverStarted')][switch]$ArchiveNeverStarted,
    [Parameter(ParameterSetName='NeverStarted')][switch]$VerifyArchivedNeverStarted,
    [Parameter(ParameterSetName='NeverStarted')]
    [Parameter(ParameterSetName='Retained')][switch]$CreateAfterArchive,
    [Parameter(Mandatory, ParameterSetName='Offline')][switch]$ValidateOffline
)

Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'

function New-Run([string]$Repo) {
    $module = Join-Path $Repo 'backend\identity-security'
    $root = Join-Path $module 'target\identity-postgres-acceptance'
    @{
        Repo=$Repo; Module=$module; Root=$root; Data=(Join-Path $root data)
        Pg='C:\Program Files\PostgreSQL\18\bin'; Marker=[guid]::NewGuid().ToString()
        Db='jarvis_identity_acceptance'; Foreign='jarvis_wrong_acceptance'; Restore='jarvis_identity_restore_acceptance'
        Passwords=@{}; Lifecycle='never-started'; Stage='authorization'; ServerPid=$null
        CpuSample=$null; PeakCpu=0.0
    }
}

function Quote-Native([string]$Value) {
    '"' + (($Value -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"'
}

function Invoke-Native($Run, [string]$File, [string[]]$Arguments, [int]$Seconds,
    [hashtable]$Variables=@{}, [string]$InputText, [switch]$NoCapture, [switch]$ResourceProgress) {
    if ($NoCapture -and $InputText) { throw 'native-input-requires-capture' }
    $info = New-Object Diagnostics.ProcessStartInfo
    $info.FileName = $File
    $info.Arguments = ($Arguments | ForEach-Object { Quote-Native $_ }) -join ' '
    $info.WorkingDirectory = $Run.Module
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardInput = [bool]$InputText
    $info.RedirectStandardOutput = !$NoCapture
    $info.RedirectStandardError = !$NoCapture
    foreach ($name in @($info.EnvironmentVariables.Keys)) {
        if ($name -match '^(PG|GIT_|FLYWAY_|JARVIS_IDENTITY_TEST_|MAVEN_|MVNW_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$|CLASSPATH$|OPENSSL_)') {
            $info.EnvironmentVariables.Remove($name)
        }
    }
    foreach ($name in $Variables.Keys) { $info.EnvironmentVariables[$name] = $Variables[$name] }
    $process = New-Object Diagnostics.Process
    $process.StartInfo = $info
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $started = $false
    $deadline = $Seconds * 1000
    $timeout = $null
    $phase = 'launch'
    $stdinHandle = $null
    $inputTask = $null
    $streams = @()
    $progressOffset = 0
    try {
        if (!$process.Start()) { throw 'process-start-returned-false' }
        $started = $true
        $phase = 'stream-open'
        if (!$NoCapture) {
            foreach ($reader in @($process.StandardOutput,$process.StandardError)) {
                $stream = @{ Reader=$reader; Buffer=[char[]]::new(4096); Text=[Text.StringBuilder]::new(); Task=$null }
                $streams += $stream
                $stream.Task = $reader.ReadAsync($stream.Buffer,0,$stream.Buffer.Length)
            }
        }
        if ($InputText) {
            $phase = 'stdin-write'
            # Write UTF-8 without a preamble. Keep write, buffer flush and EOF distinct.
            $stdinHandle = $process.StandardInput.BaseStream.SafeFileHandle
            # A one-byte buffer avoids a synchronous buffered write inside FileStream.FlushAsync.
            $stdin = [IO.FileStream]::new($stdinHandle,[IO.FileAccess]::Write,1,$false)
            $bytes = [Text.Encoding]::UTF8.GetBytes($InputText)
            $inputTask = $stdin.WriteAsync($bytes,0,$bytes.Length)
            $flushing = $false
        }
        $nextCpuSample = 1000
        while ($true) {
            if ($inputTask -and $inputTask.IsCompleted) {
                if ($flushing) { $phase = 'stdin-flush' } else { $phase = 'stdin-write' }
                [void]$inputTask.GetAwaiter().GetResult()
                if ($flushing) {
                    $phase = 'stdin-close'
                    $stdin.Close()
                    $stdinHandle = $null
                    $inputTask = $null
                } else {
                    $phase = 'stdin-flush'
                    $inputTask = $stdin.FlushAsync()
                    $flushing = $true
                }
            }
            $phase = 'stream-read'
            foreach ($stream in $streams) {
                if ($stream.Task -and $stream.Task.IsCompleted) {
                    $count = $stream.Task.GetAwaiter().GetResult()
                    if (!$count) { $stream.Task = $null; continue }
                    if ($stream.Text.Length + $count -gt 2MB) {
                        $timeout = 'native-stream-limit'
                        throw $timeout
                    }
                    [void]$stream.Text.Append($stream.Buffer,0,$count)
                    if ($ResourceProgress -and $stream -eq $streams[0]) {
                        $progressOffset = Write-ResourceProgress $stream.Text $progressOffset
                    }
                    $stream.Task = $stream.Reader.ReadAsync($stream.Buffer,0,$stream.Buffer.Length)
                }
            }
            $phase = 'process-wait'
            $exited = $process.HasExited
            $pendingStreams = @($streams | Where-Object { $_.Task }).Count
            if ($exited -and !$inputTask -and !$pendingStreams) { break }
            $remaining = $deadline - $clock.ElapsedMilliseconds
            if ($remaining -le 0) {
                $timeout = if ($inputTask) {
                    if ($flushing) { 'native-stdin-flush-timeout' } else { 'native-stdin-write-timeout' }
                } elseif (!$exited) {
                    'native-process-timeout'
                } else { 'native-stream-timeout' }
                throw $timeout
            }
            if ($clock.ElapsedMilliseconds -ge $nextCpuSample -and $Run.Lifecycle -eq 'running-verified') {
                $phase = 'resource-sample'
                $postmaster = Get-Process -Id $Run.ServerPid -ErrorAction SilentlyContinue
                if ($postmaster) { Update-CpuSample $Run $postmaster | Out-Null }
                $nextCpuSample = $clock.ElapsedMilliseconds + 1000
            }
            $tasks = @($inputTask) + @($streams | ForEach-Object { $_.Task })
            $pending = [Threading.Tasks.Task[]]@($tasks | Where-Object { $null -ne $_ })
            if ($pending.Length) {
                [void][Threading.Tasks.Task]::WaitAny($pending,[int][Math]::Min(50,$remaining))
            } elseif (!$exited) {
                [void]$process.WaitForExit([int][Math]::Min(50,$remaining))
            }
        }
        if ($NoCapture) { return @{ Code=$process.ExitCode; Out=''; Err='' } }
        @{ Code=$process.ExitCode; Out=$streams[0].Text.ToString().Trim(); Err=$streams[1].Text.ToString().Trim() }
    } catch {
        if ($timeout) { throw $timeout }
        $exception = $_.Exception
        while ($exception.InnerException) { $exception = $exception.InnerException }
        $category = switch ($exception) {
            { $_ -is [ComponentModel.Win32Exception] } { 'win32'; break }
            { $_ -is [IO.IOException] } { 'io'; break }
            { $_ -is [OperationCanceledException] } { 'cancelled'; break }
            { $_ -is [InvalidOperationException] } { 'invalid-operation'; break }
            default { 'unexpected' }
        }
        $exitSuffix = ''
        try {
            if ($started -and $process.HasExited) { $exitSuffix = " exit=$($process.ExitCode)" }
        } catch { }
        throw "native-$phase-failed (category=$category$exitSuffix)"
    } finally {
        # Only the direct command is owned here. Postmaster shutdown requires the running guard.
        try {
            if ($started -and !$process.HasExited) {
                $process.Kill()
                if (!$process.WaitForExit(3000)) { Write-Host 'HOLD native launcher exit unverified' }
            }
        } catch { Write-Host 'HOLD native launcher cleanup failed' }
        try {
            # Never flush a failed or timed-out input stream during cleanup.
            if ($stdinHandle) { $stdinHandle.Dispose() }
            foreach ($stream in $streams) { $stream.Reader.Dispose() }
        } catch { Write-Host 'HOLD native pipe cleanup failed' }
        finally {
            try {
                $info.EnvironmentVariables.Clear()
                $process.Dispose()
            } catch { Write-Host 'HOLD native process disposal failed' }
        }
    }
}
function Checked($Run, [string]$Label, [string]$File, [string[]]$Arguments, [int]$Seconds=30,
    [hashtable]$Variables=@{}, [switch]$NoCapture) {
    Write-Host "CHECK $Label"
    $result = Invoke-Native $Run $File $Arguments $Seconds $Variables -NoCapture:$NoCapture
    if ($result.Code -ne 0) { throw "command-failed ($Label exit $($result.Code))" }
    $result.Out
}

function Assert-Private([string]$Path, [string]$Sid, [switch]$Protected, [switch]$Ancestor, [switch]$File) {
    $item = Get-Item -LiteralPath $Path -Force
    if ($item.PSIsContainer -eq $File.IsPresent -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'private-path-invalid'
    }
    $acl = Get-Acl -LiteralPath $Path
    $allowed = @($Sid,'S-1-5-18','S-1-5-32-544')
    $trusted = $allowed + 'S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464'
    $owner = $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value
    if (($Ancestor -and $owner -notin $trusted) -or (!$Ancestor -and $owner -ne $Sid) -or
        ($Protected -and !$acl.AreAccessRulesProtected)) { throw 'private-owner-or-acl-invalid' }
    $replace = [Security.AccessControl.FileSystemRights]'DeleteSubdirectoriesAndFiles, ChangePermissions, TakeOwnership'
    foreach ($rule in $acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier])) {
        if ($rule.AccessControlType -ne 'Allow') { continue }
        if (!$Ancestor -and $rule.IdentityReference.Value -notin $allowed) { throw 'private-acl-untrusted' }
        if ($Ancestor -and $rule.IdentityReference.Value -notin $trusted -and
            !($rule.PropagationFlags -band [Security.AccessControl.PropagationFlags]::InheritOnly) -and
            ($rule.FileSystemRights -band $replace)) { throw 'ancestor-replacement-permission' }
    }
}

function Assert-Owner($Run, [string]$Revision, [string]$Cleanup) {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    $sid = $identity.User.Value
    $approvedRepo = Join-Path ([Environment]::GetFolderPath('UserProfile')) 'Documents\JARVIS-isolated'
    if ($sid -cne 'S-1-5-21-890633225-1721427979-33934754-1003' -or
        $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator) -or
        $Run.Repo -ine $approvedRepo -or $Revision -notmatch '^[0-9a-f]{40}$') { throw 'owner-checkout-or-revision-invalid' }
    if ($Cleanup -and $Cleanup -cne $Run.Root) { throw 'cleanup-root-mismatch' }
    $Run.Sid = $sid
    Assert-Private $Run.Repo $sid -Protected
    Assert-Private $Run.Root $sid -Protected
    for ($path = Split-Path -Parent $Run.Root; $path; $path = Split-Path -Parent $path) {
        Assert-Private $path $sid -Ancestor
    }
    $Run.Git = (Get-Command git.exe -CommandType Application).Source
    if ((Checked $Run 'Git HEAD' $Run.Git @('-C',$Run.Repo,'rev-parse','HEAD') 10) -cne $Revision -or
        (Checked $Run 'Git worktree' $Run.Git @('-C',$Run.Repo,'status','--porcelain','--untracked-files=all') 10)) {
        throw 'revision-or-worktree-mismatch'
    }
}

function Write-ResourceProgress([Text.StringBuilder]$Output, [int]$Offset) {
    $lines = $Output.ToString($Offset,$Output.Length - $Offset).Split("`n")
    for ($index = 0; $index -lt $lines.Length - 1; $index++) {
        $line = $lines[$index].TrimEnd("`r")
        if ($line -cmatch '^RESOURCE elapsed_s=[0-9.,]+ available_mib=[0-9.,]+ pages_input_per_sec=[0-9.,]+ commit_pct=[0-9.,]+ consecutive=[0-2]/2$') {
            Write-Host $line
        }
        $Offset += $lines[$index].Length + 1
    }
    $Offset
}

function Wait-ResourceSamples($Clock = [Diagnostics.Stopwatch]::StartNew()) {
    $counters = @('\Memory\Available MBytes','\Memory\Pages Input/sec','\Memory\% Committed Bytes In Use')
    $previous = [datetime]::MinValue
    $previousElapsed = $null
    $consecutive = 0
    $prefix = '\\' + [Environment]::MachineName
    Get-Counter -Counter $counters -SampleInterval 5 -Continuous -ErrorAction Stop | ForEach-Object {
        $sample = $_
        $now = [datetime]::Now
        $elapsed = $clock.ElapsedMilliseconds
        if ($elapsed -ge 180000) { throw 'resource-gate-rejected' }
        if ($sample.Timestamp -isnot [datetime] -or $sample.Timestamp -le $previous -or
            $sample.Timestamp -gt $now -or ($now - $sample.Timestamp).TotalSeconds -gt 5 -or
            ($null -ne $previousElapsed -and $elapsed - $previousElapsed -gt 10000) -or
            @($sample.CounterSamples).Count -ne 3) { throw 'resource-sample-unavailable' }
        $previous = $sample.Timestamp
        $previousElapsed = $elapsed
        $values = @{}
        foreach ($counter in $sample.CounterSamples) {
            if ($null -eq $counter.Status -or $counter.Status -notin 0,1 -or
                $counter.CookedValue -isnot [double] -or [double]::IsNaN($counter.CookedValue) -or
                [double]::IsInfinity($counter.CookedValue) -or $counter.CookedValue -lt 0) {
                throw 'resource-sample-unavailable'
            }
            if (!$counter.Path.StartsWith($prefix + '\', [StringComparison]::OrdinalIgnoreCase)) {
                throw 'resource-sample-unavailable'
            }
            $path = $counter.Path.Substring($prefix.Length)
            if ($path -notin $counters -or $values.ContainsKey($path)) { throw 'resource-sample-unavailable' }
            $values[$path] = $counter.CookedValue
        }
        if ($values[$counters[2]] -le 0 -or $values[$counters[2]] -gt 100) {
            throw 'resource-sample-unavailable'
        }
        if ($values[$counters[0]] -lt 640 -or $values[$counters[1]] -gt 50 -or $values[$counters[2]] -ge 85) {
            $consecutive = 0
        } else { $consecutive++ }
        [Console]::WriteLine([string]::Format([Globalization.CultureInfo]::InvariantCulture,
            'RESOURCE elapsed_s={0:F1} available_mib={1:F0} pages_input_per_sec={2:F2} commit_pct={3:F2} consecutive={4}/2',
            @(($elapsed / 1000),$values[$counters[0]],$values[$counters[1]],$values[$counters[2]],$consecutive)))
        if ($consecutive -eq 2) {
            [Console]::WriteLine("RESOURCE_SAMPLE_UTC_TICKS $($sample.Timestamp.ToUniversalTime().Ticks)")
            throw 'resource-stabilized'
        }
    }
    throw 'resource-sample-unavailable'
}

function Assert-Resources($Run) {
    # The child keeps one PDH query open at the approved interval. The outer
    # native deadline also covers a stalled provider, startup and child exit.
    $body = ${function:Wait-ResourceSamples}.ToString()
    $command = @"
Set-StrictMode -Version 2
`$ErrorActionPreference = 'Stop'
`$ProgressPreference = 'SilentlyContinue'
try {
    & {
$body
    }
} catch {
    switch (`$_.Exception.Message) {
        'resource-stabilized' { exit 0 }
        'resource-gate-rejected' { exit 3 }
        default { exit 2 }
    }
}
"@
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
    Write-Host 'RESOURCE stabilization started interval_s=5 deadline_s=180'
    $deadline = [Diagnostics.Stopwatch]::StartNew()
    try {
        $result = Invoke-Native $Run (Join-Path $PSHOME powershell.exe) @(
            '-NoProfile','-NonInteractive','-EncodedCommand',$encoded) 180 @{
                PSModulePath=(Join-Path $PSHOME Modules)
            } -ResourceProgress
    } catch {
        if ($_.Exception.Message -eq 'native-process-timeout') {
            throw 'resource-gate-rejected'
        }
        throw 'resource-sample-unavailable'
    }
    if ($result.Code -eq 3 -or $deadline.ElapsedMilliseconds -ge 180000) { throw 'resource-gate-rejected' }
    if ($result.Code -ne 0 -or $result.Err) { throw 'resource-sample-unavailable' }
    if ($result.Out -cnotmatch '(?m)^RESOURCE_SAMPLE_UTC_TICKS ([0-9]{18})\z') { throw 'resource-sample-unavailable' }
    $age = [datetime]::UtcNow.Ticks - [long]$Matches[1]
    if ($age -lt 0 -or $age -gt [TimeSpan]::FromSeconds(5).Ticks) { throw 'resource-sample-unavailable' }
    if ((New-Object IO.DriveInfo([IO.Path]::GetPathRoot($Run.Root))).AvailableFreeSpace -lt 2GB) { throw 'disk-gate-rejected' }
    Write-Host 'PASS resource stabilization'
}

function Assert-Ports($Run) {
    if (@(Get-NetTCPConnection | Where-Object {
        $_.LocalPort -in 15432,15433 -and $_.State -notin 'TimeWait','Closed','DeleteTCB'
    }).Count) {
        throw 'proposed-port-occupied'
    }
    foreach ($family in @('ipv4','ipv6')) {
        $output = Checked $Run "TCP exclusions $family" (Join-Path $env:SystemRoot 'System32\netsh.exe') @(
            'interface',$family,'show','excludedportrange','protocol=tcp') 10
        if ($output -notmatch '(?m)^\s*-{3,}\s+-{3,}\s*$') { throw 'port-exclusion-output-unrecognized' }
        foreach ($line in ($output -split '\r?\n')) {
            if ($line -match '^\s*(\d+)\s+(\d+)\s*\*?\s*$') {
                if ([int]$Matches[1] -le 15433 -and [int]$Matches[2] -ge 15432) { throw 'proposed-port-excluded' }
            }
        }
    }
}

function Guard($Run, [switch]$Running) {
    $arguments = @('-NoProfile','-NonInteractive','-File',(Join-Path $Run.Repo 'scripts\Test-IdentityPostgresIsolation.ps1'))
    if ($Running) { $arguments += '-VerifyRunning' }
    $output = Checked $Run 'isolation guard' (Join-Path $PSHOME 'powershell.exe') $arguments 30
    if ($Running) {
        if ($output -notmatch '^Owned disposable PostgreSQL listener verified for PID ([1-9]\d*)\.$') { throw 'guard-output-invalid' }
        return [int]$Matches[1]
    }
    if ($output -cne 'Private empty root and proposed listener ports verified.') { throw 'guard-output-invalid' }
}

function Pg($Run, [string]$Name) { Join-Path $Run.Pg "$Name.exe" }

function Initialize-Tools($Run) {
    foreach ($name in @('postgres','initdb','pg_ctl','psql','pg_isready','pg_dump','pg_restore','pg_controldata')) {
        if ((Checked $Run "$name version" (Pg $Run $name) @('--version') 10) -notmatch '\(PostgreSQL\) 18\.7(?:\s|$)') {
            throw 'postgres-version-mismatch'
        }
    }
    $Run.OpenSsl = Join-Path (Split-Path (Split-Path $Run.Git)) 'usr\bin\openssl.exe'
    if ((Checked $Run 'OpenSSL version' $Run.OpenSsl @('version') 10) -notmatch '^OpenSSL 3\.') { throw 'openssl-version-mismatch' }
    Initialize-Maven $Run
}

function Initialize-Maven($Run, [string]$ProfileDirectory = [Environment]::GetFolderPath('UserProfile')) {
    $Run.Java = Join-Path $env:JAVA_HOME 'bin\java.exe'
    if ((Checked $Run 'Java version' $Run.Java @('--version') 10) -notmatch '^openjdk 21(?:[.\s]|$)') { throw 'java-version-mismatch' }
    if (!$ProfileDirectory) { throw 'maven-profile-directory-unavailable' }
    $m2 = Join-Path $ProfileDirectory '.m2'
    $url = 'https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.10.2/apache-maven-3.10.2-bin.zip'
    if (!(Select-String -LiteralPath (Join-Path $Run.Repo 'backend\.mvn\wrapper\maven-wrapper.properties') -Pattern "^distributionUrl=$([regex]::Escape($url))$" -Quiet)) {
        throw 'wrapper-pin-mismatch'
    }
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $hash = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::ASCII.GetBytes($url))).Replace('-','').ToLowerInvariant() }
    finally { $sha.Dispose() }
    $maven = Join-Path $m2 "wrapper\dists\apache-maven-3.10.2\$hash"
    $launcher = @(Get-ChildItem -LiteralPath (Join-Path $maven boot) -Filter 'plexus-classworlds-*.jar' -File)
    if ($launcher.Count -ne 1) { throw 'cached-maven-launcher-missing' }
    $settings = Join-Path $Run.Repo 'scripts\tests\identity-postgres-maven-settings.xml'
    $cache = Join-Path $Run.Module 'target\maven-repository'
    $tail = Join-Path $m2 repository
    foreach ($directory in @($Run.Repo, (Split-Path -Parent $Run.Module), $Run.Module)) {
        foreach ($name in @('flyway.conf','flyway.toml','flyway.user.toml')) {
            if (Test-Path -LiteralPath (Join-Path $directory $name)) { throw 'external-flyway-configuration' }
        }
    }
    $Run.MavenArgs = @('-Xms64m','-Xmx192m',"-Duser.home=$($Run.Root)",'-classpath',$launcher[0].FullName,"-Dmaven.home=$maven",
        "-Dclassworlds.conf=$maven\bin\m2.conf","-Dmaven.multiModuleProjectDirectory=$($Run.Module)",
        'org.codehaus.plexus.classworlds.launcher.Launcher','-o','-B','-ntp','-C','-gs',$settings,'-s',$settings,
        "-Dmaven.repo.local=$cache","-Dmaven.repo.local.tail=$tail",'-f',(Join-Path $Run.Module pom.xml))
}

function Maven($Run, [string]$Label, [string[]]$Arguments, [int]$Seconds, [hashtable]$Variables=@{}) {
    Checked $Run $Label $Run.Java ($Run.MavenArgs + $Arguments) $Seconds $Variables | Out-Null
}

function Migration-Arguments($Run) {
    $location = (Join-Path $Run.Module 'src\main\resources\db\migration').Replace('\','/')
    @('-Pidentity-migration-tooling','-Dflyway.target=1','-Dflyway.initSql=SET ROLE identity_accept_owner',
        '-Dflyway.failOnMissingLocations=true',"-Dflyway.locations=filesystem:$location")
}

function Test-OfflineDependencies($Run, [switch]$FullSuite) {
    $arguments = @('-DforkCount=0')
    if (!$FullSuite) { $arguments += '-Dtest=IdentityDomainTest' }
    Checked $Run 'offline Identity Surefire' $Run.Java ($Run.MavenArgs + $arguments + 'test') 60 |
        Select-String '^\[INFO\] Tests run:' | Select-Object -Last 1 | ForEach-Object { Write-Host $_.Line }
    Maven $Run 'offline Flyway dependencies' @('-Pidentity-migration-tooling','-DincludeArtifactIds=flyway-maven-plugin',
        'org.apache.maven.plugins:maven-dependency-plugin:3.11.0:resolve-plugins') 60
    Write-Host 'CHECK offline Flyway info'
    $probe = Invoke-Native $Run $Run.Java ($Run.MavenArgs + (Migration-Arguments $Run) + @(
        '-Dflyway.url=jdbc:postgresql://127.0.0.1:15432/jarvis_identity_acceptance?socketFactory=jarvis.acceptance.NoSocketFactory',
        '-Dflyway.user=identity_accept_migrate','flyway:info')) 60
    # The deliberately nonexistent pgJDBC socket factory must fail before opening a socket.
    if ($probe.Code -ne 1 -or ($probe.Out + $probe.Err) -notmatch 'The SocketFactory class provided jarvis\.acceptance\.NoSocketFactory could not be instantiated') {
        throw 'offline-flyway-preflight-failed'
    }
    Write-Host 'PASS Flyway info reached the expected pgJDBC socket-factory rejection (exit 1)'
}

function Random-Bytes([int]$Count) {
    $bytes = New-Object byte[] $Count
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes); ,$bytes } finally { $rng.Dispose() }
}

function Scram-Verifier([string]$Password) {
    $salt = Random-Bytes 16
    $derive = [Security.Cryptography.Rfc2898DeriveBytes]::new($Password,$salt,4096,[Security.Cryptography.HashAlgorithmName]::SHA256)
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $hmac = [Security.Cryptography.HMACSHA256]::new($derive.GetBytes(32))
        try {
            $stored = $sha.ComputeHash($hmac.ComputeHash([Text.Encoding]::ASCII.GetBytes('Client Key')))
            $server = $hmac.ComputeHash([Text.Encoding]::ASCII.GetBytes('Server Key'))
            'SCRAM-SHA-256$4096:{0}{1}{2}:{3}' -f [Convert]::ToBase64String($salt),'$',[Convert]::ToBase64String($stored),[Convert]::ToBase64String($server)
        } finally { $hmac.Dispose() }
    } finally { $derive.Dispose(); $sha.Dispose() }
}

function Save-RecoveryCredentials($Run) {
    Add-Type -AssemblyName System.Security
    $bytes = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -InputObject $Run.Passwords -Compress))
    try {
        $entropy = [Text.Encoding]::ASCII.GetBytes($Run.Marker)
        $protected = [Security.Cryptography.ProtectedData]::Protect($bytes,$entropy,
            [Security.Cryptography.DataProtectionScope]::CurrentUser)
        [IO.File]::WriteAllBytes((Join-Path $Run.Root 'recovery.dpapi'),$protected)
    } finally { [Array]::Clear($bytes,0,$bytes.Length) }
}

function Initialize-Cluster($Run) {
    $root = $Run.Root
    $lock = [IO.File]::Open((Join-Path $root 'run-id.txt'),[IO.FileMode]::CreateNew,[IO.FileAccess]::Write)
    try {
        $bytes = [Text.Encoding]::ASCII.GetBytes($Run.Marker)
        $lock.Write($bytes,0,$bytes.Length)
    } finally { $lock.Dispose() }
    Assert-Private (Join-Path $root 'run-id.txt') $Run.Sid -File
    New-Item -ItemType Directory -Path $Run.Data | Out-Null
    Assert-Private $Run.Data $Run.Sid
    foreach ($role in @('boot','migrate','app','observer','backup','foreign','wrong')) {
        $Run.Passwords[$role] = [Convert]::ToBase64String((Random-Bytes 32))
    }
    Save-RecoveryCredentials $Run
    Checked $Run 'create CA' $Run.OpenSsl @('req','-x509','-newkey','rsa:3072','-noenc','-days','2','-sha256',
        '-subj','/CN=JARVIS disposable acceptance CA','-addext','basicConstraints=critical,CA:TRUE',
        '-addext','keyUsage=critical,keyCertSign,cRLSign','-keyout',"$root\ca.key",'-out',"$root\ca.crt") | Out-Null
    Checked $Run 'create server CSR' $Run.OpenSsl @('req','-new','-newkey','rsa:3072','-noenc',
        '-subj','/CN=jarvis-identity-acceptance','-keyout',"$root\server.key",'-out',"$root\server.csr") | Out-Null
    @('basicConstraints=critical,CA:FALSE','keyUsage=critical,digitalSignature,keyEncipherment',
        'extendedKeyUsage=serverAuth','subjectAltName=IP:127.0.0.1') | Set-Content -LiteralPath "$root\server.ext" -Encoding Ascii
    Checked $Run 'sign server certificate' $Run.OpenSsl @('x509','-req','-in',"$root\server.csr",
        '-CA',"$root\ca.crt",'-CAkey',"$root\ca.key",'-CAcreateserial','-days','2','-sha256',
        '-extfile',"$root\server.ext",'-out',"$root\server.crt") | Out-Null
    Checked $Run 'verify TLS chain and IP SAN' $Run.OpenSsl @('verify','-CAfile',"$root\ca.crt",
        '-purpose','sslserver','-verify_ip','127.0.0.1',"$root\server.crt") | Out-Null
    $cert = Checked $Run 'certificate public key' $Run.OpenSsl @('x509','-in',"$root\server.crt",'-pubkey','-noout')
    $key = Checked $Run 'server public key' $Run.OpenSsl @('pkey','-in',"$root\server.key",'-pubout')
    if (!$cert -or $cert -cne $key) { throw 'tls-key-mismatch' }
    $passwordFile = Join-Path $root 'bootstrap.pw'
    try {
        [IO.File]::WriteAllLines($passwordFile,[string[]]@($Run.Passwords.boot),[Text.Encoding]::ASCII)
        Checked $Run 'initialize disposable cluster' (Pg $Run initdb) @('-D',$Run.Data,'--username=identity_accept_boot',
            '--auth=scram-sha-256',"--pwfile=$passwordFile",'--locale=C','--encoding=UTF8','--no-clean') 60 | Out-Null
    } finally {
        if ([IO.File]::Exists($passwordFile)) { [IO.File]::Delete($passwordFile) }
    }
    $confRoot = $root.Replace('\','/').Replace("'","''")
    @"
listen_addresses = '127.0.0.1'
port = 15432
ssl = on
ssl_cert_file = '$confRoot/server.crt'
ssl_key_file = '$confRoot/server.key'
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
authentication_timeout = '5s'
jit = off
lc_messages = 'C'
log_statement = 'none'
log_min_error_statement = 'panic'
jarvis.acceptance_id = '$($Run.Marker)'
"@ | Add-Content -LiteralPath (Join-Path $Run.Data postgresql.conf) -Encoding Ascii
    @'
hostssl all identity_accept_boot 127.0.0.1/32 scram-sha-256
hostssl jarvis_identity_acceptance identity_accept_migrate,identity_accept_app,identity_accept_observer,identity_accept_backup,identity_accept_foreign 127.0.0.1/32 scram-sha-256
hostssl jarvis_wrong_acceptance identity_accept_foreign,identity_accept_app 127.0.0.1/32 scram-sha-256
host all all 0.0.0.0/0 reject
host all all ::/0 reject
'@ | Set-Content -LiteralPath (Join-Path $Run.Data pg_hba.conf) -Encoding Ascii
}

function Update-CpuSample($Run, $Process) {
    $now = [Diagnostics.Stopwatch]::GetTimestamp()
    $percent = 0.0
    if ($Run.CpuSample) {
        $elapsed = ($now - $Run.CpuSample.Ticks) / [Diagnostics.Stopwatch]::Frequency
        if ($elapsed -lt 1) { return $Run.CpuSample.Percent }
        $percent = 100 * ($Process.CPU - $Run.CpuSample.CpuSeconds) / ($elapsed * [Environment]::ProcessorCount)
        $Run.PeakCpu = [Math]::Max($Run.PeakCpu,$percent)
    }
    $Run.CpuSample = @{ Ticks=$now; CpuSeconds=$Process.CPU; Percent=$percent }
    $percent
}

function Measure-Postmaster($Run, [string]$Phase) {
    $process = Get-Process -Id $Run.ServerPid
    $cpu = Update-CpuSample $Run $process
    Write-Host ("POSTMASTER phase={0} working_mib={1:N1} lifetime_peak_mib={2:N1} cumulative_cpu_s={3:N3} sampled_cpu_pct={4:N2} peak_sampled_cpu_pct={5:N2}" -f
        $Phase,($process.WorkingSet64 / 1MB),($process.PeakWorkingSet64 / 1MB),$process.CPU,$cpu,$Run.PeakCpu)
}

function Start-Cluster($Run) {
    Assert-Resources $Run
    Assert-Private $Run.Root $Run.Sid -Protected
    Assert-Private $Run.Data $Run.Sid
    Assert-RunMarker $Run $Run.Marker
    if ($Run.Lifecycle -eq 'never-started') { Assert-NeverStartedArtifacts $Run }
    elseif ($Run.Lifecycle -ne 'stopped-verified') { throw 'startup-prerequisite-missing' }
    Assert-Stopped $Run
    $Run.Lifecycle = 'startup-unverified'
    $clock = [Diagnostics.Stopwatch]::StartNew()
    # Windows pg_ctl passes standard handles to its background launch shell.
    Checked $Run 'start disposable postmaster' (Pg $Run pg_ctl) @('-D',$Run.Data,'-l',(Join-Path $Run.Root server.log),
        '-s','-w','-t','30','start') 35 -NoCapture | Out-Null
    $Run.ServerPid = Guard $Run -Running
    $Run.CpuSample = $null
    $Run.PeakCpu = 0.0
    $Run.Lifecycle = 'running-verified'
    Write-Host "START verified pid=$($Run.ServerPid) elapsed_ms=$($clock.ElapsedMilliseconds)"
    Measure-Postmaster $Run startup
}

function Assert-Running($Run) {
    if ($Run.Lifecycle -ne 'running-verified') { throw 'running-prerequisite-missing' }
    $Run.Lifecycle = 'identity-unverified'
    if ((Guard $Run -Running) -ne $Run.ServerPid) { throw 'running-pid-changed' }
    $Run.Lifecycle = 'running-verified'
}

function Assert-Stopped($Run) {
    if ($null -eq $Run.ServerPid -and $Run.Lifecycle -ne 'never-started') {
        throw 'shutdown-process-identity-missing'
    }
    if (($null -ne $Run.ServerPid -and
        (Get-CimInstance Win32_Process -Filter "ProcessId=$($Run.ServerPid)" -OperationTimeoutSec 8)) -or
        (Test-Path -LiteralPath (Join-Path $Run.Data postmaster.pid))) { throw 'shutdown-process-or-pid-file-remains' }
    Assert-Ports $Run
    Write-Host 'CHECK verify clean cluster state'
    $control = Invoke-Native $Run (Pg $Run pg_controldata) @($Run.Data) 10 @{ LC_ALL='C'; LANGUAGE='C' }
    if ($control.Code -ne 0 -or $control.Err -or
        $control.Out -notmatch '(?m)^Database cluster state:[ \t]+shut down[ \t\r]*$') {
        throw 'shutdown-control-state-invalid'
    }
}

function Assert-NeverStartedArtifacts($Run) {
    foreach ($path in @((Join-Path $Run.Root server.log), (Join-Path $Run.Data postmaster.opts),
        (Join-Path $Run.Root identity.dump))) {
        if (Test-Path -LiteralPath $path) { throw 'never-started-contradictory-artifacts' }
    }
}

function Assert-PrivateTree($Run) {
    $pending = New-Object 'Collections.Generic.Stack[string]'
    $pending.Push($Run.Root)
    while ($pending.Count) {
        foreach ($entry in Get-ChildItem -LiteralPath ($pending.Pop()) -Force) {
            Assert-Private $entry.FullName $Run.Sid -File:(!$entry.PSIsContainer)
            if ($entry.PSIsContainer) { $pending.Push($entry.FullName) }
        }
    }
}

function Read-RetainedProcessEvidence {
    try {
        $services = @(Get-CimInstance Win32_Service -Filter "Name='postgresql-x64-18'" -OperationTimeoutSec 8)
        $filter = "Name='postgres.exe' OR Name='pg_ctl.exe' OR Name='initdb.exe' OR Name='cmd.exe' OR Name='services.exe'"
        $filter += " OR ((Name='powershell.exe' OR Name='pwsh.exe') AND CommandLine LIKE '%Invoke-IdentityPostgresAcceptance.ps1%')"
        $processes = @(Get-CimInstance Win32_Process -Filter $filter -OperationTimeoutSec 8 |
            Where-Object { $_.ProcessId -ne $PID })
        $candidates = @(foreach ($process in $processes) {
            if ($process.Name -eq 'services.exe') { continue }
            $owner = Invoke-CimMethod -InputObject $process -MethodName GetOwnerSid -OperationTimeoutSec 8
            $sid = $owner.PSObject.Properties['Sid']
            [pscustomobject]@{ Process=$process; OwnerCode=$owner.ReturnValue; Sid=if ($sid) { $sid.Value } }
        })
        @{ Services=$services; Processes=$processes; Candidates=$candidates }
    } catch { throw 'retained-process-evidence-unavailable' }
}

function Get-RetainedProcessSnapshot($Run) {
    $evidence = Read-RetainedProcessEvidence
    if ($null -eq $Run.ServerPid -and !($evidence.Processes | Where-Object {
        $_.Name -eq 'services.exe' -and $_.SessionId -eq 0
    })) { throw 'retained-process-evidence-unavailable' }
    $byPid = @{}
    foreach ($process in $evidence.Processes) {
        if (!$process.ProcessId -or $process.CreationDate -isnot [datetime] -or
            $null -eq $process.SessionId -or $byPid.ContainsKey($process.ProcessId)) {
            throw 'retained-process-identity-unresolved'
        }
        $byPid[$process.ProcessId] = $process
    }

    # This exemption is specific to the registered PostgreSQL installation and account.
    # The private tree has no grants to NetworkService. CIM may deny its process token lookup.
    $servicePids = @{}
    $service = $null
    if ($evidence.Services.Count -eq 1) {
        $service = $evidence.Services[0]
        $serviceData = Join-Path (Split-Path -Parent $Run.Pg) data
        $expected = '"{0}" runservice -N "postgresql-x64-18" -D "{1}" -w' -f (Pg $Run pg_ctl),$serviceData
        if ($service.Name -eq 'postgresql-x64-18' -and $service.State -eq 'Running' -and
            $service.StartName -in 'NT AUTHORITY\NetworkService','NT AUTHORITY\Network Service' -and
            $service.ServiceType -eq 'Own Process' -and $service.PathName -ieq $expected) {
            $controller = $byPid[$service.ProcessId]
            if ($controller -and $controller.Name -eq 'pg_ctl.exe' -and $controller.SessionId -eq 0) {
                $manager = $byPid[$controller.ParentProcessId]
                if ($manager -and $manager.Name -eq 'services.exe' -and $manager.SessionId -eq 0 -and
                    $manager.CreationDate -lt $controller.CreationDate) {
                    $servicePids[$controller.ProcessId] = $true
                    $postmasters = @($evidence.Processes | Where-Object {
                        $_.Name -eq 'postgres.exe' -and $_.ParentProcessId -eq $controller.ProcessId -and
                        $_.SessionId -eq 0 -and $_.CreationDate -gt $controller.CreationDate
                    })
                    if ($postmasters.Count -eq 1) {
                        $postmaster = $postmasters[0]
                        $servicePids[$postmaster.ProcessId] = $true
                        foreach ($child in $evidence.Processes) {
                            if ($child.Name -eq 'postgres.exe' -and $child.ParentProcessId -eq $postmaster.ProcessId -and
                                $child.SessionId -eq 0 -and $child.CreationDate -gt $postmaster.CreationDate) {
                                $servicePids[$child.ProcessId] = $true
                            }
                        }
                    }
                }
            }
        }
    }

    $cmd = Join-Path $env:SystemRoot 'System32\cmd.exe'
    $interactiveCmd = '^\s*(?:"{0}"|{0}|cmd(?:\.exe)?)(?:\s+/d)?\s*$' -f [regex]::Escape($cmd)
    foreach ($candidate in $evidence.Candidates) {
        $process = $candidate.Process
        if ($process.CommandLine -match 'identity-postgres-acceptance') { throw 'retained-process-identity-unresolved' }
        if ($servicePids.ContainsKey($process.ProcessId) -and
            (($candidate.OwnerCode -eq 0 -and $candidate.Sid -eq 'S-1-5-20') -or
             ($candidate.OwnerCode -eq 2 -and !$candidate.Sid)) -and
            (!$process.ExecutablePath -or $process.ExecutablePath -ieq (Join-Path $Run.Pg $process.Name))) {
            continue
        }
        # Only an identified interactive cmd with no launch payload is exempt.
        if ($process.Name -eq 'cmd.exe' -and $process.SessionId -gt 0 -and
            $candidate.OwnerCode -eq 0 -and $candidate.Sid -match '^S-1-(\d+-)+\d+$' -and
            $process.ExecutablePath -ieq $cmd -and $process.CommandLine -match $interactiveCmd) {
            continue
        }
        throw 'retained-process-identity-unresolved'
    }

    # Compare every classification input across the stopped-state checks. Creation time
    # distinguishes reused PIDs. Keep command lines in memory and out of diagnostics.
    $records = foreach ($process in ($evidence.Processes | Sort-Object ProcessId)) {
        @($process.ProcessId,$process.ParentProcessId,$process.Name,$process.CreationDate.Ticks,
            $process.SessionId,$process.ExecutablePath,$process.CommandLine)
    }
    $owners = foreach ($candidate in ($evidence.Candidates | Sort-Object { $_.Process.ProcessId })) {
        @($candidate.Process.ProcessId,$candidate.OwnerCode,$candidate.Sid)
    }
    $registered = foreach ($entry in $evidence.Services) {
        @($entry.Name,$entry.ProcessId,$entry.State,$entry.StartName,$entry.ServiceType,$entry.PathName)
    }
    ConvertTo-Json -Compress -InputObject @(@($records),@($owners),@($registered))
}

function Assert-RunMarker($Run, [string]$Marker) {
    Assert-Private (Join-Path $Run.Root run-id.txt) $Run.Sid -File
    if ((Get-Content -LiteralPath (Join-Path $Run.Root run-id.txt) -Raw) -cne $Marker) {
        throw 'retained-marker-mismatch'
    }
    $configuration = Join-Path $Run.Data postgresql.conf
    Assert-Private $configuration $Run.Sid -File
    $markers = @(Select-String -LiteralPath $configuration -Pattern '^\s*jarvis\.acceptance_id\s*=')
    if ($markers.Count -ne 1 -or $markers[0].Line -cne "jarvis.acceptance_id = '$Marker'") {
        throw 'retained-config-marker-mismatch'
    }
}

function Verify-RetainedRun($Run, [string]$Revision, [string]$ExactRoot, [guid]$Marker, $PreviousPid) {
    if ([IO.Path]::GetFullPath($ExactRoot) -cne $ExactRoot -or $Marker -eq [guid]::Empty) {
        throw 'retained-path-or-marker-invalid'
    }
    Assert-Owner $Run $Revision $ExactRoot
    Assert-PrivateTree $Run
    Assert-Private $Run.Data $Run.Sid
    Assert-RunMarker $Run $Marker.ToString()
    # A candidate may still be starting without a PID file or listener.
    if ($null -eq $PreviousPid) { Assert-NeverStartedArtifacts $Run }
    $Run.ServerPid = $PreviousPid
    $before = Get-RetainedProcessSnapshot $Run
    Assert-Stopped $Run
    if ((Get-RetainedProcessSnapshot $Run) -cne $before) { throw 'retained-process-evidence-changed' }
    if ($null -eq $PreviousPid) { Assert-NeverStartedArtifacts $Run }
    Write-Host "PASS retained root verified stopped run=$Marker"
}

function Move-RetainedDirectory($Source, $Destination) {
    [IO.Directory]::Move($Source,$Destination)
}

function New-ProtectedDirectory($Path, $Security) {
    [void][IO.Directory]::CreateDirectory($Path,$Security)
}

function Invoke-RetainedRecovery($Run, [string]$Revision, [string]$ExactRoot, [guid]$Marker,
    [string]$Action, $PreviousPid) {
    if ($ExactRoot -cne $Run.Root -or $Marker -in @([guid]::Empty,
        [guid]'3d98219f-8949-4504-b56e-6625ab60efad', [guid]'df702b55-1b03-4617-9759-1e21ccfd04d3')) {
        throw 'retained-root-or-marker-invalid'
    }
    $archive = "$ExactRoot-retained-$Marker"
    if ($Action -eq 'verify') {
        Verify-RetainedRun $Run $Revision $ExactRoot $Marker $PreviousPid
        return
    }
    if ($Action -in 'verify-archive','create') {
        $Run.Root = $archive
        $Run.Data = Join-Path $archive data
        Verify-RetainedRun $Run $Revision $archive $Marker $PreviousPid
        if ($Action -eq 'verify-archive') { return }
        $security = Get-Acl -LiteralPath $archive
        if (Test-Path -LiteralPath $ExactRoot) { throw 'fresh-root-already-exists' }
    } else {
        if (Test-Path -LiteralPath $archive) { throw 'retained-archive-collision' }
        if ($Action -ne 'archive') { throw 'retained-action-invalid' }
        Verify-RetainedRun $Run $Revision $ExactRoot $Marker $PreviousPid
        $security = Get-Acl -LiteralPath $ExactRoot
        Move-RetainedDirectory $ExactRoot $archive
        Write-Host "ARCHIVED initialized run=$Marker"
        if ((Get-Acl -LiteralPath $archive).Sddl -cne $security.Sddl) { throw 'archive-acl-changed' }
        $archiveRun = $Run.Clone()
        $archiveRun.Root = $archive
        $archiveRun.Data = Join-Path $archive data
        Verify-RetainedRun $archiveRun $Revision $archive $Marker $PreviousPid
    }
    New-ProtectedDirectory $ExactRoot $security
    Assert-Private $ExactRoot $Run.Sid -Protected
    if ((Get-Acl -LiteralPath $ExactRoot).Sddl -cne $security.Sddl -or
        (Get-ChildItem -LiteralPath $ExactRoot -Force)) { throw 'fresh-root-verification-failed' }
    Write-Host "PASS fresh protected root prepared from run=$Marker"
}

function Invoke-NeverStartedRecovery($Run, [string]$Revision, [string]$ExactRoot, [guid]$Marker, [string]$Action) {
    if ($Action -in 'verify','archive' -and (Test-Path -LiteralPath "$ExactRoot-retained-$Marker")) {
        throw 'never-started-archive-collision'
    }
    Invoke-RetainedRecovery $Run $Revision $ExactRoot $Marker $Action $null
}

function Stop-Cluster($Run) {
    Assert-Running $Run
    $Run.Lifecycle = 'shutdown-unverified'
    Checked $Run 'fast shutdown' (Pg $Run pg_ctl) @('-D',$Run.Data,'-m','fast','-s','-w','-t','30','stop') 35 -NoCapture | Out-Null
    Assert-Stopped $Run
    $Run.Lifecycle = 'stopped-verified'
    Write-Host 'STOP verified'
}

function Connection($Run, [string]$Database, [string]$Role, [string]$HostName='127.0.0.1', [switch]$NoTls) {
    $ca = (Join-Path $Run.Root ca.crt).Replace('\','/').Replace("'","\'")
    $transport = "sslmode=verify-full sslrootcert='$ca' sslcertmode=disable channel_binding=require require_auth=scram-sha-256"
    if ($NoTls) { $transport = 'sslmode=disable channel_binding=disable' }
    "host=$HostName hostaddr=127.0.0.1 port=15432 dbname=$Database user=identity_accept_$Role $transport connect_timeout=3 gssencmode=disable application_name=jarvis_identity_v1_runner"
}

function Client-Environment($Run, [string]$PasswordRole) {
    # Windows libpq resolves its default directory via SHGetFolderPath, which can ignore APPDATA.
    $variables = @{ LC_ALL='C'; LANGUAGE='C'; PGCLIENTENCODING='UTF8'; PG_COLOR='never'
        PGPASSFILE=(Join-Path $Run.Root 'unused-client-password.conf')
        PGSSLCRL=(Join-Path $Run.Root 'unused-client-revocations.crl') }
    if ($PasswordRole) { $variables.PGPASSWORD = $Run.Passwords[$PasswordRole] }
    $variables
}

function Sql($Run, [string]$Database, [string]$Role, [string]$Body='',
    [ValidatePattern('^[0-9A-Z]{5}$')][string]$ExpectedState, [switch]$AssumeOwner) {
    if ($Run.Lifecycle -ne 'running-verified') { throw 'sql-prerequisite-missing' }
    if ($ExpectedState) {
        # Keep psql alive to consume the whole script. Tolerate only the probe statement's
        # error, report its SQLSTATE before ROLLBACK replaces it, then require clean completion.
        $setup = if ($AssumeOwner) { 'SET LOCAL ROLE identity_accept_owner;' } else { '' }
        $Body = @"
BEGIN;
$setup
\set ON_ERROR_STOP off
$Body;
\echo ACCEPTANCE_SQLSTATE :SQLSTATE
\set ON_ERROR_STOP on
ROLLBACK;
"@
    }
    $inputSql = @"
SELECT current_database() = '$Database'
   AND current_user = 'identity_accept_$Role'
   AND inet_server_port() = 15432 AND host(inet_server_addr()) = '127.0.0.1'
   AND coalesce(current_setting('jarvis.acceptance_id', true) = '$($Run.Marker)', false)
   AND EXISTS (SELECT 1 FROM pg_catalog.pg_stat_ssl
               WHERE pid = pg_backend_pid() AND ssl AND version IN ('TLSv1.2','TLSv1.3'))
   AS acceptance_verified
\gset
\if :acceptance_verified
\echo ACCEPTANCE_SESSION_VERIFIED
$Body
\echo ACCEPTANCE_SQL_COMPLETE
\else
\echo ACCEPTANCE_TARGET_REJECTED
SELECT 1 / 0;
\endif
"@
    $conn = Connection $Run $Database $Role
    $result = Invoke-Native $Run (Pg $Run psql) @('-X','-w','-q','-A','-t','-v','ON_ERROR_STOP=1',
        '-v','VERBOSITY=verbose',"--dbname=$conn",'-f','-') 25 (Client-Environment $Run $Role) ($inputSql + [char]10)
    if ($result.Code -eq 2) { throw 'psql-connection-failed' }
    $lines = @($result.Out -split '\r?\n')
    if ($lines[0] -cne 'ACCEPTANCE_SESSION_VERIFIED') { throw 'sql-session-verification-failed' }
    if ($result.Code -ne 0) { throw "psql-failed (exit $($result.Code))" }
    # A zero exit on truncated stdin cannot stand in for completion of a required script.
    if ($lines.Count -lt 2 -or $lines[-1] -cne 'ACCEPTANCE_SQL_COMPLETE') { throw 'sql-input-completion-unverified' }
    if ($ExpectedState) {
        $errors = [regex]::Matches($result.Err, '(?m)^psql:<stdin>:\d+: ERROR:\s+([0-9A-Z]{5}):')
        if ($lines.Count -ne 3 -or $lines[1] -cne "ACCEPTANCE_SQLSTATE $ExpectedState" -or $errors.Count -ne 1 -or
            $errors[0].Groups[1].Value -cne $ExpectedState) { throw 'sql-negative-probe-unexpected-result' }
        return
    }
    if ($lines.Count -gt 2) { $lines[1..($lines.Count - 2)] -join [Environment]::NewLine }
}

function Test-ConnectionRejection($Run, [string]$Label, [string]$Database, [string]$Role,
    [string]$Reason, [string]$PasswordRole=$Role, [string]$HostName='127.0.0.1', [switch]$NoTls) {
    Write-Host "CHECK $Label"
    Assert-Running $Run
    $conn = Connection $Run $Database $Role $HostName -NoTls:$NoTls
    $result = Invoke-Native $Run (Pg $Run psql) @('-X','-w',"--dbname=$conn",'-c','\q') 25 (Client-Environment $Run $PasswordRole)
    # PostgreSQL 18.7 psql exits with EXIT_BADCONN (2) before dispatching -c on initial connection failure.
    $prefix = 'psql: error: connection to server at "127.0.0.1", port 15432 failed: '
    if ($result.Code -eq 0) { throw 'connection-negative-probe-unexpected-success' }
    if ($result.Code -ne 2) { throw 'connection-negative-probe-wrong-exit' }
    if ($result.Out -or ($result.Err -replace '\r\n', "`n") -cne ($prefix + $Reason)) {
        throw 'connection-negative-probe-wrong-reason'
    }
    Write-Host "PASS $Label"
}

function Initialize-Roles($Run) {
    $roles = foreach ($name in @('migrate','app','observer','backup','foreign')) {
        "CREATE ROLE identity_accept_$name LOGIN NOINHERIT PASSWORD '$(Scram-Verifier $Run.Passwords[$name])';"
    }
    Sql $Run postgres boot @"
CREATE ROLE identity_accept_owner NOLOGIN;
$($roles -join [char]10)
GRANT identity_accept_owner TO identity_accept_migrate WITH INHERIT FALSE, SET TRUE;
CREATE DATABASE $($Run.Db) OWNER identity_accept_boot;
CREATE DATABASE $($Run.Foreign) OWNER identity_accept_boot;
REVOKE CONNECT, TEMPORARY ON DATABASE postgres, template1, $($Run.Db), $($Run.Foreign) FROM PUBLIC;
GRANT CONNECT ON DATABASE $($Run.Db) TO identity_accept_migrate, identity_accept_app, identity_accept_observer, identity_accept_backup;
GRANT CONNECT ON DATABASE $($Run.Foreign) TO identity_accept_foreign;
"@ | Out-Null
    Sql $Run $Run.Db boot @'
BEGIN;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA identity AUTHORIZATION identity_accept_owner;
COMMIT;
'@ | Out-Null
    Sql $Run $Run.Foreign boot 'REVOKE ALL ON SCHEMA public FROM PUBLIC;' | Out-Null
}

function Invoke-Migration($Run) {
    Assert-Running $Run
    if ((Sql $Run $Run.Db migrate 'SET ROLE identity_accept_owner; SELECT current_user;') -cne 'identity_accept_owner') {
        throw 'migration-role-mismatch'
    }
    $ca = [Uri]::EscapeDataString((Join-Path $Run.Root ca.crt).Replace('\','/'))
    $variables = @{
        FLYWAY_URL="jdbc:postgresql://127.0.0.1:15432/$($Run.Db)?sslmode=verify-full&sslrootcert=$ca&sslcert=&gssEncMode=disable&requireAuth=scram-sha-256&channelBinding=require&connectTimeout=3&socketTimeout=30"
        FLYWAY_USER='identity_accept_migrate'; FLYWAY_PASSWORD=$Run.Passwords.migrate
    }
    try {
        foreach ($goal in @('migrate','validate','info')) {
            Maven $Run "Flyway $goal V1" ((Migration-Arguments $Run) + "flyway:$goal") 60 $variables
        }
    } finally { $variables.Clear() }
    $history = Sql $Run $Run.Db boot @'
SELECT count(*) = 1 AND bool_and(version = '1' AND success AND checksum IS NOT NULL)
FROM identity.flyway_schema_history;
SELECT count(*) = 7 AND bool_and(pg_get_userbyid(c.relowner) = 'identity_accept_owner')
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity' AND c.relkind = 'r';
'@
    if ($history -notmatch '^t\r?\nt$') { throw 'flyway-history-or-owner-mismatch' }
    $fixture = Get-Content -Raw -LiteralPath (Join-Path $Run.Repo 'scripts\tests\identity-postgres-fixtures.sql')
    Sql $Run $Run.Db boot ("\set run_id $($Run.Marker)" + [char]10 + $fixture) | Out-Null
}

function Test-Authentication($Run) {
    Assert-Running $Run
    foreach ($probe in @(@('application',$Run.Db,'app'),@('foreign',$Run.Foreign,'foreign'))) {
        Write-Host "CHECK valid $($probe[0]) credentials"
        Sql $Run $probe[1] $probe[2] | Out-Null
        Write-Host "PASS valid $($probe[0]) credentials"
    }
    Test-ConnectionRejection $Run 'incorrect password' $Run.Db app -PasswordRole wrong -Reason (
        'FATAL:  password authentication failed for user "identity_accept_app"')
    Test-ConnectionRejection $Run 'TLS hostname mismatch' $Run.Db app -HostName localhost -Reason (
        'server certificate for "127.0.0.1" (and 1 other name) does not match host name "localhost"')
    Test-ConnectionRejection $Run 'non-TLS connection' $Run.Db app -NoTls -PasswordRole '' -Reason (
        'FATAL:  pg_hba.conf rejects connection for host "127.0.0.1", user "identity_accept_app", database "jarvis_identity_acceptance", no encryption')
    $detail = 'DETAIL:  User does not have CONNECT privilege.'
    Test-ConnectionRejection $Run 'application to foreign database' $Run.Foreign app -Reason (
        'FATAL:  permission denied for database "jarvis_wrong_acceptance"' + "`n" + $detail)
    Test-ConnectionRejection $Run 'foreign account to Identity database' $Run.Db foreign -Reason (
        'FATAL:  permission denied for database "jarvis_identity_acceptance"' + "`n" + $detail)
    $before = Snapshot $Run $Run.Db
    $probes = @(
        @('application schema create','app','42501','CREATE TABLE identity.denied_probe(id int)'),
        @('application owner role','app','42501','SET ROLE identity_accept_owner'),
        @('application migration history read','app','42501','SELECT * FROM identity.flyway_schema_history'),
        @('duplicate role','migrate','23505',"INSERT INTO identity.role_definition VALUES ('reader')"),
        @('duplicate permission','migrate','23505',"INSERT INTO identity.permission_definition VALUES ('fixture.read')"),
        @('missing role reference','migrate','23503',"INSERT INTO identity.role_permission VALUES ('missing','fixture.read')"),
        @('missing permission reference','migrate','23503',"INSERT INTO identity.role_permission VALUES ('reader','missing')"),
        @('invalid role code','migrate','23514',"INSERT INTO identity.role_definition VALUES ('INVALID CODE')"),
        @('invalid permission code','migrate','23514',"INSERT INTO identity.permission_definition VALUES ('INVALID CODE')")
    )
    foreach ($probe in $probes) {
        Write-Host "CHECK $($probe[0])"
        Sql $Run $Run.Db $probe[1] $probe[3] -ExpectedState $probe[2] -AssumeOwner:($probe[1] -eq 'migrate')
        Write-Host "PASS $($probe[0])"
    }
    Assert-SnapshotEqual $before (Snapshot $Run $Run.Db) 'negative-probes'
    Write-Host 'PASS authentication, authorization and constraints'
}
function Read-JdbcReport([string]$Path, [datetime]$Started, [string[]]$Expected, [string]$RunId) {
    if (!(Test-Path -LiteralPath $Path -PathType Leaf)) { throw 'jdbc-report-missing' }
    $file = Get-Item -LiteralPath $Path -Force
    if ($file.LastWriteTimeUtc -lt $Started) { throw 'jdbc-report-stale' }
    if ($file.Length -gt 2097152 -or ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'jdbc-report-invalid'
    }
    $settings = New-Object Xml.XmlReaderSettings
    $settings.DtdProcessing = [Xml.DtdProcessing]::Prohibit
    $settings.MaxCharactersInDocument = 2097152
    try {
        $reader = [Xml.XmlReader]::Create($Path,$settings)
        try {
            $doc = New-Object Xml.XmlDocument
            $doc.XmlResolver = $null
            $doc.Load($reader)
        } finally { $reader.Dispose() }
    } catch { throw 'jdbc-report-invalid' }
    $suite = $doc.DocumentElement
    if ($suite.LocalName -cne 'testsuite' -or $suite.GetAttribute('name') -cne 'com.jarvis.identity.domain.IdentityPostgresIT') {
        throw 'jdbc-report-invalid'
    }
    $failed = 0
    $errors = 0
    $skipped = 0
    $outageSkipped = $false
    $seen = @()
    foreach ($test in $suite.SelectNodes('testcase')) {
        $name = $test.GetAttribute('name')
        if (($name -cnotin $Expected -and $name -cnotin @('initializationError','IdentityPostgresIT')) -or
            $name -cin $seen -or $test.GetAttribute('classname') -cne 'com.jarvis.identity.domain.IdentityPostgresIT') {
            throw 'jdbc-report-invalid'
        }
        $seen += $name
        $outcomes = $test.SelectNodes('failure|error|skipped')
        if ($outcomes.Count -gt 1) { throw 'jdbc-report-invalid' }
        if (!$outcomes.Count) { continue }
        $detail = $outcomes[0]
        switch ($detail.LocalName) {
            'failure' { $failed++ }
            'error' { $errors++ }
            'skipped' {
                $skipped++
                if ($name -ceq 'outageConnectionFailsWithinDeadline') { $outageSkipped = $true }
                continue
            }
        }
        $type = $detail.GetAttribute('type')
        $category = switch -CaseSensitive ($type) {
            'org.opentest4j.AssertionFailedError' { 'assertion' }
            'java.lang.IllegalStateException' { 'domain-state' }
            'org.springframework.dao.DataAccessResourceFailureException' { 'jdbc-resource' }
            'org.springframework.transaction.TransactionSystemException' { 'transaction' }
            'java.util.concurrent.ExecutionException' { 'worker' }
            'java.util.concurrent.TimeoutException' { 'timeout' }
            default { 'other' }
        }
        if ($detail.LocalName -eq 'skipped') { continue }
        $frames = [regex]::Matches($detail.InnerText,
            '(?m)^\s*at com\.jarvis\.identity\.domain\.[^\r\n(]+\((IdentityPostgresIT|IdentityPersistence|AccessPolicy|IdentityAccount|JdbcIdentityStore)\.java:(\d{1,5})\)') |
            Select-Object -First 5 | ForEach-Object { "$($_.Groups[1].Value).java:$($_.Groups[2].Value)" }
        Write-Host "JDBC run=$RunId report_utc=$($file.LastWriteTimeUtc.ToString('o')) test=$name result=$($detail.LocalName) category=$category frames=$($frames -join ',')"
    }
    if ($failed -or $errors) { return $false }
    $wantedSkipped = if ($Expected.Count -eq 1) { 0 } else { 1 }
    if ($seen.Count -ne $Expected.Count -or (Compare-Object $Expected $seen -CaseSensitive) -or
        $skipped -ne $wantedSkipped -or ($wantedSkipped -eq 1 -and !$outageSkipped) -or
        $suite.GetAttribute('tests') -cne [string]$Expected.Count -or $suite.GetAttribute('failures') -cne '0' -or
        $suite.GetAttribute('errors') -cne '0' -or $suite.GetAttribute('skipped') -cne [string]$wantedSkipped) {
        throw 'jdbc-test-summary-mismatch'
    }
    $true
}

function Invoke-Jdbc($Run, [switch]$Outage) {
    $variables = @{ JARVIS_IDENTITY_TEST_APP_PASSWORD=$Run.Passwords.app
        JARVIS_IDENTITY_TEST_OBSERVER_PASSWORD=$Run.Passwords.observer }
    try {
        if ($Outage) {
            if ($Run.Lifecycle -ne 'stopped-verified') { throw 'outage-prerequisite-missing' }
            Assert-Stopped $Run
            $test = 'IdentityPostgresIT#outageConnectionFailsWithinDeadline'
            $expected = @('outageConnectionFailsWithinDeadline')
            $seconds = 60
        } else {
            Assert-Resources $Run
            Assert-Running $Run
            Measure-Postmaster $Run idle-before-jdbc
            $test = 'IdentityPostgresIT'
            $expected = @('outageConnectionFailsWithinDeadline','connectionInterruptionRollsBackStateAndRequiredAudit',
                'lostCommitAcknowledgementReconcilesWithoutRetry','actorDisableSerializesWithGrantAndLaterGrantIsDenied',
                'jdbcLifecycleHasExactlyOneAuditPerAcceptedChange','duplicateProvisionAndGrantHaveAUniqueWinner',
                'disablingTargetSerializesWithGrantAndDisabledActorLosesAuthority',
                'auditRejectionRollsBackProvisionActivationGrantAndDisable',
                'runtimeCannotReadAuditOrWriteCatalogAndConstraintsRejectInvalidRows')
            $seconds = 300
        }
        $outageFlag = $Outage.IsPresent.ToString().ToLowerInvariant()
        $reportDir = Join-Path $Run.Root "jdbc-$([guid]::NewGuid())"
        New-Item -ItemType Directory -Path $reportDir | Out-Null
        Assert-Private $reportDir $Run.Sid
        $report = Join-Path $reportDir 'TEST-com.jarvis.identity.domain.IdentityPostgresIT.xml'
        $arguments = @('-DforkCount=0',"-Dtest=$test",'-Djarvis.identity.acceptance=true',
            "-Djarvis.identity.acceptance.outage=$outageFlag","-Didentity.acceptance.reports=$reportDir",'test')
        Write-Host "CHECK Identity JDBC acceptance outage=$outageFlag"
        $started = [datetime]::UtcNow
        $result = Invoke-Native $Run $Run.Java ($Run.MavenArgs + $arguments) $seconds $variables
        Write-Host "JDBC Maven exit=$($result.Code) run=$($Run.Marker)"
        foreach ($line in ($result.Out -split '\r?\n')) {
            if ($line -cmatch '^IDENTITY_COMMIT_CHECK mode=(before|after) expected_state=(08003|08007) actual_state=[0-9A-Z]{5} expected_rows=[01] account_present=[01] request_audits=\d{1,4} total_audits=\d{1,4}$' -or
                $line -cmatch '^IDENTITY_RECONCILIATION request=[0-9a-f-]{36} outcome=(committed|rolled-back)$' -or
                $line -cmatch '^IDENTITY_ACTOR_DISABLE_RACE winner=(grant|disable)$') { Write-Host $line }
        }
        if (Test-Path -LiteralPath $report) { Assert-Private $report $Run.Sid -File }
        $passed = Read-JdbcReport $report $started $expected $Run.Marker
        if ($result.Code -ne 0 -or !$passed) { throw 'jdbc-acceptance-failed' }
        $skipCount = if ($Outage) { 0 } else { 1 }
        $summary = "Tests run: $($expected.Count), Failures: 0, Errors: 0, Skipped: $skipCount"
        Write-Host "PASS JDBC $summary"
    } finally { $variables.Clear() }
}

function ConvertTo-V1ConstraintSnapshot([string]$SnapshotText, [switch]$Restored, [switch]$RequireRestoredCasts) {
    $begin = [regex]::Matches($SnapshotText, '(?m)^BEGIN_V1_CONSTRAINT_ROWS\r?\n')
    $end = [regex]::Matches($SnapshotText, '(?m)^END_V1_CONSTRAINT_ROWS(?=\r?$)')
    if ($begin.Count -ne 1 -or $end.Count -ne 1 -or $end[0].Index -le $begin[0].Index) {
        throw 'constraint-projection-invalid'
    }
    $start = $begin[0].Index + $begin[0].Length
    $block = $SnapshotText.Substring($start, $end[0].Index - $start)
    $lines = [regex]::Split($block, '(\r?\n)')
    $checks = @(
        @{ Table='account'; Column='account_status'; Values=@('PENDING','ACTIVE','DISABLED') }
        @{ Table='security_audit'; Column='action'; Values=@('ACCOUNT_PROVISIONED','ACCOUNT_ACTIVATED','ACCOUNT_DISABLED','ROLE_ASSIGNED') }
        @{ Table='security_audit'; Column='actor_kind'; Values=@('OPERATOR','ACCOUNT') }
    )
    foreach ($check in $checks) {
        $column = $check.Column
        $key = '"{0}"|"{0}_{1}_check"|' -f $check.Table, $column
        $elements = @($check.Values | ForEach-Object { "'$_'::character varying" })
        $arrayCast = '(ARRAY[' + ($elements -join ', ') + '])::text[]'
        $elementCasts = 'ARRAY[' + (($elements | ForEach-Object { "($_)::text" }) -join ', ') + ']'
        # Full psql row, including both catalog flags. Never rewrite part of a definition.
        $row = $key + 't|t|"CHECK (((' + $column + ')::text = ANY ({0})))"'
        $original = $row -f $arrayCast
        $restoredRow = $row -f $elementCasts
        $found = 0
        for ($i = 0; $i -lt $lines.Length; $i += 2) {
            if (!$lines[$i].StartsWith($key, [StringComparison]::Ordinal)) { continue }
            $found++
            if ($Restored -and [string]::Equals($lines[$i], $restoredRow, 'Ordinal')) {
                $lines[$i] = $original
            } elseif ($RequireRestoredCasts -or ![string]::Equals($lines[$i], $original, 'Ordinal')) {
                throw 'v1-constraint-definition-mismatch'
            }
        }
        if ($found -ne 1) { throw 'v1-constraint-cardinality-mismatch' }
    }
    $SnapshotText.Substring(0, $start) + ($lines -join '') + $SnapshotText.Substring($end[0].Index)
}

function Snapshot($Run, [string]$Database) {
    $sql = Get-Content -Raw -LiteralPath (Join-Path $Run.Repo 'scripts\tests\identity-postgres-snapshot.sql')
    ConvertTo-V1ConstraintSnapshot (Sql $Run $Database boot $sql) -Restored:($Database -ceq $Run.Restore)
}

function Assert-SnapshotEqual([string]$Before, [string]$After, [string]$Label) {
    $categories = @('data','ownership','grants','metadata','privileges')
    $expected = [regex]::Split($Before, '(?m)^SNAPSHOT (?:data|ownership|grants|metadata|privileges)\r?$')
    $actual = [regex]::Split($After, '(?m)^SNAPSHOT (?:data|ownership|grants|metadata|privileges)\r?$')
    $header = ($categories | ForEach-Object { "SNAPSHOT $_" }) -join ','
    foreach ($snapshot in @($Before,$After)) {
        $headers = [regex]::Matches($snapshot, '(?m)^SNAPSHOT [a-z]+(?=\r?$)') |
            ForEach-Object { $_.Value }
        if (($headers -join ',') -cne $header) { throw 'snapshot-sections-invalid' }
    }
    $differences = for ($i = 1; $i -le $categories.Count; $i++) {
        if (!$expected[$i].Trim() -or !$actual[$i].Trim()) { throw 'snapshot-section-empty' }
        if (![string]::Equals($expected[$i], $actual[$i], 'Ordinal')) { $categories[$i-1] }
    }
    if ($differences) {
        Write-Host "SNAPSHOT mismatch comparison=$Label categories=$($differences -join ',')"
        throw 'snapshot-comparison-failed'
    }
}

function Test-Restart($Run) {
    Assert-Running $Run
    $before = Snapshot $Run $Run.Db
    Stop-Cluster $Run
    Invoke-Jdbc $Run -Outage
    Start-Cluster $Run
    Assert-SnapshotEqual $before (Snapshot $Run $Run.Db) 'restart'
    Write-Host 'PASS bounded JDBC outage and restart persistence'
}

function Invoke-ArchiveUtility($Run, [ValidateSet('pg_dump','pg_restore')][string]$Utility,
    [string]$Step, [string[]]$Arguments, [int]$Seconds, [hashtable]$Variables=@{}) {
    Write-Host "CHECK $Utility $Step"
    try {
        $result = Invoke-Native $Run (Pg $Run $Utility) $Arguments $Seconds $Variables
    } catch {
        $reason = Safe-FailureReason $_.Exception.Message
        Write-Host "ARCHIVE utility=$Utility step=$Step expected=exit-zero-and-no-stderr reason=$reason"
        throw
    }
    if ($result.Code -ne 0 -or $result.Err) {
        $category = switch -Regex ($result.Err) {
            'permission denied|must be (owner|superuser)' { 'permission'; break }
            'connection .*failed|could not connect|authentication failed|certificate verify failed' { 'connection'; break }
            'could not (open|write|read)|end of file|does not appear to be a valid archive' { 'archive-io'; break }
            'lock timeout|statement timeout' { 'database-timeout'; break }
            default { 'utility-error-or-warning' }
        }
        Write-Host "ARCHIVE utility=$Utility step=$Step exit=$($result.Code) expected=exit-zero-and-no-stderr category=$category"
        throw 'archive-utility-failed'
    }
    $result.Out
}

function Test-BackupRestore($Run) {
    Assert-Resources $Run
    Assert-Running $Run
    $dump = Join-Path $Run.Root identity.dump
    if (Test-Path -LiteralPath $dump) { throw 'backup-destination-exists' }
    $before = Snapshot $Run $Run.Db
    $source = Connection $Run $Run.Db backup
    $backupAccess = Sql $Run $Run.Db backup @'
SELECT count(*) = 7 AND bool_and(c.relkind = 'r' AND NOT c.relrowsecurity
    AND has_table_privilege(c.oid, 'SELECT'))
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'identity' AND c.relkind IN ('r','p','S','v','m','f');
'@
    if ($backupAccess -cne 't') { throw 'backup-table-privileges-or-schema-mismatch' }
    Invoke-ArchiveUtility $Run pg_dump backup @('-w','--format=custom','--schema=identity',
        '--strict-names','--lock-wait-timeout=4s','--no-statistics',
        "--file=$dump","--dbname=$source") 60 (Client-Environment $Run backup) | Out-Null
    if (!(Test-Path -LiteralPath $dump -PathType Leaf)) { throw 'backup-archive-missing' }
    Assert-Private $dump $Run.Sid -File
    if ((Get-Item -LiteralPath $dump -Force).Length -le 5) { throw 'backup-archive-empty' }
    $toc = Invoke-ArchiveUtility $Run pg_restore list @('--list',$dump) 15
    if ($toc -notmatch '(?m)^\d+; \d+ \d+ TABLE DATA identity flyway_schema_history identity_accept_owner\s*$' -or
        $toc -notmatch '(?m)^\d+; \d+ \d+ TABLE DATA identity security_audit identity_accept_owner\s*$') {
        throw 'backup-archive-toc-incomplete'
    }
    Assert-Running $Run
    Sql $Run postgres boot @"
CREATE DATABASE $($Run.Restore) TEMPLATE template0 OWNER identity_accept_boot;
REVOKE CONNECT, TEMPORARY ON DATABASE $($Run.Restore) FROM PUBLIC;
GRANT CONNECT ON DATABASE $($Run.Restore) TO identity_accept_migrate, identity_accept_app, identity_accept_observer, identity_accept_backup;
"@ | Out-Null
    Assert-Running $Run
    $restore = Connection $Run $Run.Restore boot
    Sql $Run $Run.Restore boot 'REVOKE ALL ON SCHEMA public FROM PUBLIC;' | Out-Null
    Invoke-ArchiveUtility $Run pg_restore restore @('-w','--exit-on-error','--single-transaction',
        "--dbname=$restore",$dump) 60 (Client-Environment $Run boot) | Out-Null
    Assert-SnapshotEqual $before (Snapshot $Run $Run.Db) 'source-after-restore'
    Assert-SnapshotEqual $before (Snapshot $Run $Run.Restore) 'restored-database'
    Write-Host 'PASS restored history, data, audit, ownership and ACLs'
}

function Remove-ApprovedRoot($Run, [string]$Cleanup) {
    if ($Run.Lifecycle -ne 'stopped-verified' -or $Cleanup -cne $Run.Root -or
        [IO.Path]::GetFullPath($Cleanup) -cne $Run.Root) { throw 'cleanup-prerequisite-missing' }
    Assert-Stopped $Run
    Assert-Private $Run.Root $Run.Sid -Protected
    for ($path = Split-Path -Parent $Run.Root; $path; $path = Split-Path -Parent $path) {
        Assert-Private $path $Run.Sid -Ancestor
    }
    $allowed = @('run-id.txt','recovery.dpapi','ca.key','ca.crt','ca.srl','server.key','server.csr','server.ext',
        'server.crt','data','server.log','identity.dump')
    foreach ($entry in Get-ChildItem -LiteralPath $Run.Root -Force) {
        if ($entry.PSIsContainer -and $entry.Name -cmatch '^jdbc-[0-9a-f-]{36}$' -and
            !($entry.Attributes -band [IO.FileAttributes]::ReparsePoint)) { continue }
        if ($entry.Name -cnotin $allowed -or ($entry.PSIsContainer -ne ($entry.Name -ceq 'data')) -or
            ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'cleanup-unrecognized-entry' }
    }
    if ((Get-Content -LiteralPath (Join-Path $Run.Root run-id.txt) -Raw) -cne $Run.Marker) { throw 'cleanup-marker-mismatch' }
    Assert-PrivateTree $Run
    Assert-Stopped $Run
    Remove-Item -LiteralPath $Run.Root -Recurse -Force
    if (Test-Path -LiteralPath $Run.Root) { throw 'cleanup-incomplete' }
    Write-Host 'CLEANUP removed approved disposable root'
}

function Safe-FailureReason([string]$Message) {
    if ($Message -cmatch '^(?:[a-z]+(?:-[a-z]+)+|timeout|command-failed \([a-zA-Z0-9 .,-]+ exit -?\d+\)|psql-failed \(exit \d+\)|native-[a-z-]+-failed \(category=(?:win32|io|cancelled|invalid-operation|unexpected)(?: exit=-?\d+)?\))$') {
        return $Message
    }
    'prerequisite-or-operation-failed'
}

function Invoke-Acceptance($Run, [string]$Revision, [bool]$Approved, [string]$Cleanup) {
    try {
        if (!$Approved) { throw 'live-approval-required' }
        Assert-Owner $Run $Revision $Cleanup
        $Run.Stage = 'preflight'
        Guard $Run
        Assert-Ports $Run
        Assert-Resources $Run
        Guard $Run
        Initialize-Tools $Run
        Test-OfflineDependencies $Run
        $Run.Stage = 'private-provisioning'
        Guard $Run
        Assert-Resources $Run
        Guard $Run
        Initialize-Cluster $Run
        $Run.Stage = 'startup'
        Start-Cluster $Run
        $Run.Stage = 'roles'
        Initialize-Roles $Run
        $Run.Stage = 'migration-and-fixtures'
        Invoke-Migration $Run
        $Run.Stage = 'authentication-and-constraints'
        Test-Authentication $Run
        $Run.Stage = 'jdbc-and-reconciliation'
        Invoke-Jdbc $Run
        Measure-Postmaster $Run after-jdbc
        $Run.Stage = 'outage-and-restart'
        Test-Restart $Run
        $Run.Stage = 'backup-and-restore'
        Test-BackupRestore $Run
        Measure-Postmaster $Run after-restore
        $Run.Stage = 'shutdown'
        Stop-Cluster $Run
        if ($Cleanup) {
            $Run.Stage = 'cleanup'
            Remove-ApprovedRoot $Run $Cleanup
        } else { Write-Host 'RETAIN private disposable artifacts' }
        Write-Host "PASS Identity PostgreSQL V1 acceptance revision=$Revision run=$($Run.Marker)"
        return 0
    } catch {
        $reason = Safe-FailureReason $_.Exception.Message
        Write-Host "FAIL stage=$($Run.Stage) reason=$reason lifecycle=$($Run.Lifecycle) revision=$Revision run=$($Run.Marker)"
        if ($Run.Stage -in @('roles','migration-and-fixtures','authentication-and-constraints','jdbc-and-reconciliation','backup-and-restore')) {
            Write-Host 'HOLD writes may have committed. Reconcile the private run before any retry.'
        }
        if ($Run.Lifecycle -eq 'running-verified') {
            try { Stop-Cluster $Run } catch { Write-Host 'HOLD shutdown could not be verified' }
        }
        Write-Host "HOLD cleanup skipped lifecycle=$($Run.Lifecycle)"
        return 1
    } finally { $Run.Passwords.Clear() }
}

if ($MyInvocation.InvocationName -ne '.') {
    $run = New-Run (Split-Path -Parent $PSScriptRoot)
    if ($ValidateOffline) {
        try {
            Assert-Resources $run
            Initialize-Maven $run $env:USERPROFILE
            Test-OfflineDependencies $run -FullSuite
            Write-Host 'PASS offline Identity PostgreSQL tooling validation lifecycle=never-started'
            exit 0
        } catch {
            $reason = Safe-FailureReason $_.Exception.Message
            Write-Host "FAIL offline Identity PostgreSQL tooling validation reason=$reason"
            exit 1
        }
    }
    if ($PSCmdlet.ParameterSetName -in 'Retained','NeverStarted') {
        try {
            if ($PSCmdlet.ParameterSetName -eq 'Retained') {
                if (([int]$ArchiveRetained.IsPresent + [int]$VerifyArchivedRetained.IsPresent +
                    [int]$CreateAfterArchive.IsPresent) -gt 1) { throw 'retained-action-invalid' }
                if ($ArchiveRetained -or $VerifyArchivedRetained -or $CreateAfterArchive) {
                    $action = if ($ArchiveRetained) { 'archive' }
                        elseif ($VerifyArchivedRetained) { 'verify-archive' } else { 'create' }
                    Invoke-RetainedRecovery $run $ExpectedRevision $VerifyRetainedRoot $RetainedMarker $action $RetainedPid
                } else {
                    Verify-RetainedRun $run $ExpectedRevision $VerifyRetainedRoot $RetainedMarker $RetainedPid
                }
            } else {
                if (([int]$ArchiveNeverStarted.IsPresent + [int]$VerifyArchivedNeverStarted.IsPresent +
                    [int]$CreateAfterArchive.IsPresent) -gt 1) { throw 'never-started-action-invalid' }
                $action = if ($ArchiveNeverStarted) { 'archive' }
                    elseif ($VerifyArchivedNeverStarted) { 'verify-archive' }
                    elseif ($CreateAfterArchive) { 'create' }
                    else { 'verify' }
                Invoke-NeverStartedRecovery $run $ExpectedRevision $VerifyNeverStartedRoot $RetainedMarker $action
            }
            exit 0
        } catch {
            $reason = $_.Exception.Message
            if ($reason -notmatch '^[a-z]+(?:-[a-z]+)+$') { $reason = 'retained-verification-failed' }
            Write-Host "FAIL retained verification reason=$reason"
            exit 1
        }
    }
    exit (Invoke-Acceptance $run $ExpectedRevision $ApproveLive.IsPresent $CleanupRoot)
}
