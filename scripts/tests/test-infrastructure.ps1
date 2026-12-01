#requires -Version 5.1
$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'infrastructure-common.ps1')

function Assert-Equal($Actual, $Expected, $Scenario) {
    if ($Actual -ne $Expected) { throw "$Scenario expected $Expected, got $Actual." }
}
function Assert-Refused([scriptblock]$Operation, $Message) {
    try { & $Operation }
    catch {
        if ($_.Exception.Message -like "*$Message*") { return }
        throw
    }
    throw "Expected refusal: $Message"
}

$settings = Get-InfraSettings
function Get-InfraSettings { $settings }
function Get-InfraStateDirectory { Join-Path $script:InfraRoot 'tmp\infrastructure-fixture' }
function Read-InfraJournal { @{ Kafka = $null; Postgres = $null } }
function Get-InfraListeners { $script:ports }
function Get-PostgresService { $script:service }
function Test-KafkaProtocol { 'Ready' }
function Test-PostgresProtocol { 'Ready' }
function Get-CimInstance { @() }
function Get-InfraProcess($ProcessId) { $script:processes[[int]$ProcessId] }
function Get-InfraCimProcess($ProcessId) { $script:commands[[int]$ProcessId] }
function Invoke-InfraProbe { @{ Code = 0; Output = '' } }
function Invoke-PostgresControl { throw 'Unexpected service control call' }
function Start-KafkaProcess { throw 'Unexpected Kafka launch' }
function Save-InfraJournal { throw 'Unexpected ownership write' }

$script:processes = @{
    10 = @{ Id = 10; Started = '100'; Path = $settings.Java; MiB = 250 }
    20 = @{ Id = 20; Started = '200'; Path = (Join-Path $settings.PostgresBin 'pg_ctl.exe'); MiB = 20 }
    21 = @{ Id = 21; Started = '210'; Path = (Join-Path $env:SystemRoot 'System32\cmd.exe'); MiB = 1 }
    22 = @{ Id = 22; Started = '220'; Path = (Join-Path $settings.PostgresBin 'postgres.exe'); MiB = 30 }
}
$script:commands = @{
    10 = @{ CommandLine = 'java.exe kafka.Kafka "' + $settings.KafkaConfig + '"' }
    21 = @{ ProcessId = 21; ParentProcessId = 20; CreationDate = [datetime]::new(210, [DateTimeKind]::Utc) }
    22 = @{ ProcessId = 22; ParentProcessId = 21; CreationDate = [datetime]::new(220, [DateTimeKind]::Utc) }
}
$script:service = @{ State = 'Running'; ProcessId = 20; Registered = $true }
$activePorts = @(
    [pscustomobject]@{ Address = '127.0.0.1'; Port = 9092; ProcessId = 10 }
    [pscustomobject]@{ Address = '127.0.0.1'; Port = 9093; ProcessId = 10 }
    [pscustomobject]@{ Address = '127.0.0.1'; Port = 5432; ProcessId = 22 }
)
$script:ports = $activePorts
$journal = Read-InfraJournal
$state = Get-InfraState $settings $journal
Assert-Equal $state.Kafka.Identity 'External' 'Verified external Kafka'
Assert-Equal $state.Postgres.Identity 'Verified' 'Verified PostgreSQL ancestry'
Assert-Equal (Invoke-Infrastructure -Action Status -TimeoutSeconds 1) 0 'Running status'
Assert-Equal (Invoke-Infrastructure -Action Start -TimeoutSeconds 1) 0 'Running dry run'
Assert-Equal (Invoke-Infrastructure -Action Stop -TimeoutSeconds 1) 0 'External stop dry run'
Stop-InfraComponents $settings $journal $state (Get-InfraStateDirectory) 1

$script:commands[22].ParentProcessId = 20
$state = Get-InfraState $settings $journal
Assert-Equal $state.Postgres.Identity 'Verified' 'Direct postmaster child'
Assert-Equal $state.Postgres.Owned $false 'Verified external service is never adopted'
$wrapper = $script:processes[20].Clone()
$listener = $script:processes[22].Clone()
foreach ($id in 20,22) {
    $sample = $script:processes[$id]
    $script:commands[$id] = @{
        ProcessId = $id; ParentProcessId = 20; ExecutablePath = $sample.Path
        CreationDate = [datetime]::new([long]$sample.Started, [DateTimeKind]::Utc)
    }
    $sample.Path = $null
    $sample.Started = $null
}
Assert-Equal (Get-InfraState $settings $journal).Postgres.Identity 'Verified' 'CIM fills missing native paths and timestamps'
$script:commands[22].ExecutablePath = $null
Assert-Equal (Get-InfraState $settings $journal).Postgres.Identity 'Unknown' 'Missing listener path'
$script:processes[20] = $wrapper
$script:processes[22] = $listener
$script:commands[22].ExecutablePath = $listener.Path
$script:commands[22].CreationDate = [datetime]::new(320, [DateTimeKind]::Utc)
Assert-Equal (Get-InfraState $settings $journal).Postgres.Identity 'Unknown' 'Reused PID between process providers'
$script:commands[22] = @{ ProcessId = 22; ParentProcessId = 21; CreationDate = [datetime]::new(220, [DateTimeKind]::Utc) }
$script:commands.Remove(20)
$script:commands.Remove(21)
Assert-Equal (Get-InfraState $settings $journal).Postgres.Identity 'Unknown' 'Shell parent metadata unavailable'
$script:commands[21] = @{ ProcessId = 21; ParentProcessId = 10; CreationDate = [datetime]::new(210, [DateTimeKind]::Utc) }
Assert-Equal (Get-InfraState $settings $journal).Postgres.Identity 'Different' 'Same executable with an unrelated parent chain'
$script:commands[21].ParentProcessId = 20
$script:processes[21].Started = '300'
$script:commands[21].CreationDate = [datetime]::new(300, [DateTimeKind]::Utc)
Assert-Equal (Get-InfraState $settings $journal).Postgres.Identity 'Different' 'Reused intermediate parent PID'
$script:processes[21].Started = '210'
$script:commands[21].CreationDate = [datetime]::new(210, [DateTimeKind]::Utc)
$script:processes[20].Path = Join-Path $script:InfraRoot 'unrelated\pg_ctl.exe'
Assert-Equal (Get-InfraState $settings $journal).Postgres.Identity 'Different' 'Wrapper must use the registered installation'
$script:processes[20].Path = Join-Path $settings.PostgresBin 'pg_ctl.exe'

$script:ports = @()
$script:service = @{ State = 'Stopped'; ProcessId = 0; Registered = $true }
$stopped = Get-InfraState $settings $journal
Assert-Equal $stopped.Kafka.State 'Stopped' 'Kafka stopped'
Assert-Equal $stopped.Postgres.State 'Stopped' 'PostgreSQL stopped'
Assert-Equal (Invoke-Infrastructure -Action Status -TimeoutSeconds 1) 1 'Stopped status'
Assert-Equal (Invoke-Infrastructure -Action Start -TimeoutSeconds 1) 0 'Stopped dry run'
foreach ($key in 'KafkaHome','KafkaConfig') {
    $wrong = $settings.Clone()
    $wrong[$key] = Join-Path $script:InfraRoot 'missing-infrastructure-fixture'
    Assert-Refused { Assert-InfraStart $wrong $stopped } 'is missing'
}

$script:commands[10].CommandLine = 'java.exe unrelated.jar'
$script:ports = @($activePorts[0])
Assert-Equal (Get-InfraState $settings $journal).Kafka.State 'Conflicting' 'Kafka port owner mismatch'
Assert-Equal (Invoke-Infrastructure -Action Start -TimeoutSeconds 1) 2 'Conflict exit'
$script:ports = @($activePorts[2])
Assert-Equal (Get-InfraState $settings $journal).Postgres.State 'Conflicting' 'PostgreSQL port conflict'

$journal.Kafka = @{ ProcessId = 10; Started = '99'; Config = $settings.KafkaConfig; Nonce = '0123456789abcdef0123456789abcdef' }
$journal.Postgres = @{ ProcessId = 20; Started = '199'; Service = $settings.PostgresService }
$script:service = @{ State = 'Running'; ProcessId = 20; Registered = $true }
$script:ports = $activePorts
$state = Get-InfraState $settings $journal
Assert-Equal $state.Kafka.Owned $false 'Reused Kafka PID'
Assert-Equal $state.Postgres.Owned $false 'Reused SCM PID'
Stop-InfraComponents $settings $journal $state (Get-InfraStateDirectory) 1
$journal.Kafka.Started = '100'
Assert-Equal (Test-KafkaOwner $journal.Kafka $script:processes[10] $settings (Get-InfraStateDirectory)) $false 'Unrelated Java command'
$script:commands[10].CommandLine = 'java.exe "{0}" "{1}" "{2}" {3}' -f
    (Join-Path $script:InfraScripts 'KafkaLifecycle.java'), $settings.KafkaConfig,
    (Join-Path (Get-InfraStateDirectory) ($journal.Kafka.Nonce + '.stop')), $journal.Kafka.Nonce
Assert-Equal (Test-KafkaOwner $journal.Kafka $script:processes[10] $settings (Get-InfraStateDirectory)) $true 'Managed Kafka identity'
$script:ports = @()
$state = Get-InfraState $settings $journal
Assert-Refused { Stop-InfraComponents $settings $journal $state (Get-InfraStateDirectory) 1 } 'no verified listener yet'
$journal.Kafka.Pending = $true
Assert-Refused { Stop-InfraComponents $settings $journal $state (Get-InfraStateDirectory) 1 } 'interrupted launch'

$clock = [Diagnostics.Stopwatch]::StartNew()
Assert-Equal ([bool](Wait-InfraCondition 1 { $false })) $false 'Timeout result'
if ($clock.Elapsed.TotalSeconds -gt 3) { throw 'Timeout was not bounded.' }

$script:saves = 0
function Save-InfraJournal { $script:saves++ }
function Invoke-PostgresControl($Settings, $Verb) {
    Assert-Equal $Verb 'start' 'Only simulated startup'
    $script:service = @{ State = 'Running'; ProcessId = 20; Registered = $true }
    @{ Code = 0 }
}
function Start-KafkaProcess($Settings, $Directory, $Nonce) {
    @{ ProcessId = 10; Started = '100'; Config = $Settings.KafkaConfig; Nonce = $Nonce }
}
$journal = Read-InfraJournal
$script:service = @{ State = 'Stopped'; ProcessId = 0; Registered = $true }
function Get-InfraState {
    @{ Kafka = @{ State = 'Stopped'; Owned = $false }; Postgres = @{ State = 'Running'; Owned = $true; Service = $script:service } }
}
Assert-Refused { Start-InfraComponents $settings $journal $stopped (Get-InfraStateDirectory) 1 } 'Kafka did not become ready'
Assert-Equal $script:saves 4 'Partial start ownership writes'
Assert-Equal $journal.Postgres.ProcessId 20 'Recorded PostgreSQL'
Assert-Equal $journal.Kafka.ProcessId 10 'Recorded Kafka'

Write-Host 'Infrastructure simulation checks passed.'
exit 0
