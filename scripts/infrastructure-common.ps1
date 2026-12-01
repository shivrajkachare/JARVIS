# Shared implementation for the three infrastructure entry points.
$script:InfraScripts = $PSScriptRoot
$script:InfraRoot = Split-Path -Parent $script:InfraScripts

function Resolve-InfraPath($Path) {
    if (-not [IO.Path]::IsPathRooted($Path)) { $Path = Join-Path $script:InfraRoot $Path }
    [IO.Path]::GetFullPath($Path)
}

function Get-InfraSettings($ConfigPath) {
    $drive = [IO.Path]::GetPathRoot($script:InfraRoot)
    $settings = @{
        KafkaHome = (Join-Path $drive 'tools\kafka\kafka_2.13-4.4.0')
        KafkaConfig = 'infrastructure\kafka-poc\config\server.properties'
        KafkaStorage = (Join-Path $drive 'tools\kafka\data')
        KafkaPython = 'infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe'
        Java = $null
        KafkaBrokerPort = 9092; KafkaControllerPort = 9093
        KafkaMinMiB = 256; KafkaMaxMiB = 512
        PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL\18\bin')
        PostgresService = 'postgresql-x64-18'; PostgresPort = 5432
    }
    if ($ConfigPath) {
        $overrides = Get-Content -LiteralPath (Resolve-InfraPath $ConfigPath) -Raw -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop
        if ($overrides -isnot [pscustomobject]) { throw 'JARVIS: Expected an infrastructure JSON object.' }
        foreach ($property in $overrides.PSObject.Properties) {
            if (-not $settings.ContainsKey($property.Name)) { throw 'JARVIS: Unknown infrastructure setting.' }
            $settings[$property.Name] = $property.Value
        }
    }
    if (-not $settings.Java -and $env:JAVA_HOME) { $settings.Java = Join-Path $env:JAVA_HOME 'bin\java.exe' }
    if (-not $settings.Java) {
        $settings.Java = (Get-Command java.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
    }
    foreach ($key in 'KafkaHome','KafkaConfig','KafkaStorage','KafkaPython','PostgresBin','Java') {
        if (-not $settings[$key] -and $key -eq 'Java') { continue }
        if ($settings[$key] -isnot [string] -or $settings[$key] -match '["\r\n]') { throw 'JARVIS: Invalid infrastructure path.' }
        $settings[$key] = Resolve-InfraPath $settings[$key]
        if ($settings[$key] -notmatch '^[A-Za-z]:\\') { throw 'JARVIS: Infrastructure paths must be on local drives.' }
    }
    foreach ($key in 'KafkaBrokerPort','KafkaControllerPort','PostgresPort','KafkaMinMiB','KafkaMaxMiB') {
        if ([string]$settings[$key] -notmatch '^\d{1,5}$' -or
            [int]$settings[$key] -lt 1 -or [int]$settings[$key] -gt 65535) { throw 'JARVIS: Invalid numeric infrastructure setting.' }
        $settings[$key] = [int]$settings[$key]
    }
    if (@($settings.KafkaBrokerPort,$settings.KafkaControllerPort,$settings.PostgresPort | Select-Object -Unique).Count -ne 3 -or
        $settings.KafkaMinMiB -gt $settings.KafkaMaxMiB -or
        $settings.PostgresService -notmatch '^postgresql[-\w]*$') { throw 'JARVIS: Invalid ports, heap bounds or service name.' }
    $settings
}

function Invoke-InfraProbe($File, $Arguments, $Seconds = 3) {
    $process = New-Object Diagnostics.Process
    try {
        $info = $process.StartInfo
        $info.FileName = $File
        $info.Arguments = $Arguments
        $info.UseShellExecute = $false
        $info.CreateNoWindow = $true
        $info.RedirectStandardOutput = $true
        $info.RedirectStandardError = $true
        foreach ($key in @($info.EnvironmentVariables.Keys)) {
            if ($key -match '^(PG|PYTHON|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)') {
                $info.EnvironmentVariables.Remove($key)
            }
        }
        $info.EnvironmentVariables['PGPASSFILE'] = 'NUL'
        [void]$process.Start()
        $output = $process.StandardOutput.ReadToEndAsync()
        $errorsRead = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($Seconds * 1000)) {
            # Only the short-lived probe started here, never a service or broker.
            try { $process.Kill() } catch { }
            return @{ Code = -1; Output = '' }
        }
        if (-not [Threading.Tasks.Task]::WaitAll([Threading.Tasks.Task[]]@($output,$errorsRead), 500)) {
            return @{ Code = -1; Output = '' }
        }
        @{ Code = $process.ExitCode; Output = $output.Result }
    } catch { @{ Code = -1; Output = '' } }
    finally { $process.Dispose() }
}

function Get-InfraListeners($Settings) {
    $probe = Invoke-InfraProbe (Join-Path $env:SystemRoot 'System32\netstat.exe') '-ano'
    if ($probe.Code -ne 0) { throw 'JARVIS: TCP listener ownership is unavailable.' }
    foreach ($line in ($probe.Output -split '\r?\n')) {
        # Windows reports an unspecified remote endpoint with port zero for listeners.
        if ($line -match '^\s*TCP\s+(.+):(\d+)\s+(?:0\.0\.0\.0|\[::\]):0\s+\S+\s+(\d+)\s*$') {
            $port = [int]$Matches[2]
            if ($port -in @($Settings.KafkaBrokerPort,$Settings.KafkaControllerPort,$Settings.PostgresPort)) {
                [pscustomobject]@{ Address = $Matches[1]; Port = $port; ProcessId = [int]$Matches[3] }
            }
        }
    }
}

function Get-InfraProcess($ProcessId) {
    if ($ProcessId -le 0) { return }
    try { $process = Get-Process -Id $ProcessId -ErrorAction Stop }
    catch { return }
    $started = try { if ($process.StartTime) { [string]$process.StartTime.ToUniversalTime().Ticks } } catch { }
    $path = try { $process.Path } catch { }
    $memory = try { [math]::Round($process.WorkingSet64 / 1MB, 1) } catch { }
    [pscustomobject]@{ Id = $process.Id; Started = $started; Path = $path; MiB = $memory }
}

function Get-InfraCimProcess($ProcessId) {
    try { Get-CimInstance Win32_Process -Filter "ProcessId=$([int]$ProcessId)" -OperationTimeoutSec 2 -ErrorAction Stop }
    catch { }
}

function Get-PostgresProcess($ProcessId) {
    if ($ProcessId -le 0) { return }
    $process = Get-InfraProcess $ProcessId
    $cim = Get-InfraCimProcess $ProcessId
    if (-not $process -and -not $cim) { return }
    $cimStarted = if ($cim.CreationDate -is [datetime]) { [string]$cim.CreationDate.ToUniversalTime().Ticks }
    # CIM creation times have microsecond precision. Compare process identities
    # before combining observations, so a recycled PID cannot join two snapshots.
    if (($cim -and $cim.ProcessId -ne $ProcessId) -or
        ($process.Started -and $cimStarted -and [math]::Abs([long]$process.Started - [long]$cimStarted) -ge 10) -or
        ($process.Path -and $cim.ExecutablePath -and $process.Path -ne $cim.ExecutablePath)) {
        return [pscustomobject]@{ Id = $ProcessId; Inconsistent = $true }
    }
    [pscustomobject]@{
        Id = $ProcessId
        Started = if ($process.Started) { $process.Started } else { $cimStarted }
        Path = if ($process.Path) { $process.Path } else { $cim.ExecutablePath }
        MiB = $process.MiB
        ParentId = if ($cimStarted) { $cim.ParentProcessId }
    }
}

function Get-PostgresService($Settings) {
    $probe = Invoke-InfraProbe (Join-Path $env:SystemRoot 'System32\sc.exe') ('queryex ' + $Settings.PostgresService)
    if ($probe.Code -ne 0) { return @{ State = 'Unknown'; ProcessId = 0; Registered = $false } }
    $registered = $false
    try {
        $registration = Get-ItemProperty -LiteralPath "HKLM:\SYSTEM\CurrentControlSet\Services\$($Settings.PostgresService)" -Name ImagePath -ErrorAction Stop
        if ($registration.ImagePath -match '^\s*"([^"]+)"\s+runservice\s') {
            $registered = $Matches[1] -eq (Join-Path $Settings.PostgresBin 'pg_ctl.exe')
        }
    } catch { }
    $state = 'Unknown'
    if ($probe.Output -match '(?m)^\s*STATE\s*:\s*([1-7])\b') {
        $state = @('Unknown','Stopped','Starting','Stopping','Running','Unknown','Starting','Unhealthy')[[int]$Matches[1]]
    }
    $servicePid = if ($probe.Output -match '(?m)^\s*PID\s*:\s*(\d+)\s*$') { [int]$Matches[1] } else { 0 }
    @{ State = $state; ProcessId = $servicePid; Registered = $registered }
}

function Test-KafkaProtocol($Settings) {
    if (-not (Test-Path -LiteralPath $Settings.KafkaPython -PathType Leaf)) { return 'Unknown' }
    $code = "from confluent_kafka.admin import AdminClient; c=AdminClient({'bootstrap.servers':'127.0.0.1:$($Settings.KafkaBrokerPort)','allow.auto.create.topics':False}); m=c.list_topics(timeout=2); print('JARVIS_READY' if m.cluster_id and m.brokers else 'NO_METADATA')"
    $probe = Invoke-InfraProbe $Settings.KafkaPython ('-I -B -c "' + $code + '"') 3
    if ($probe.Code -eq 0 -and $probe.Output.Trim() -eq 'JARVIS_READY') { 'Ready' } else { 'Unavailable' }
}

function Test-PostgresProtocol($Settings) {
    $probeFile = Join-Path $Settings.PostgresBin 'pg_isready.exe'
    if (-not (Test-Path -LiteralPath $probeFile -PathType Leaf)) { return 'Unknown' }
    $probe = Invoke-InfraProbe $probeFile "-q -h 127.0.0.1 -p $($Settings.PostgresPort) -t 2"
    if ($probe.Code -eq 0) { 'Ready' } else { 'Unavailable' }
}

function Test-InfraOwner($Record, $Process, $Path) {
    $Record -and $Process -and $Process.Started -and $Path -and $Record.ProcessId -eq $Process.Id -and
        $Record.Started -ceq $Process.Started -and $Process.Path -eq $Path
}

function Test-KafkaOwner($Record, $Process, $Settings, $Directory) {
    if (-not (Test-InfraOwner $Record $Process $Settings.Java) -or
        $Record.Config -ne $Settings.KafkaConfig -or $Record.Nonce -cnotmatch '^[a-f0-9]{32}$') { return $false }
    $command = Get-InfraCimProcess $Process.Id
    $arguments = '"{0}" "{1}" "{2}" {3}' -f (Join-Path $script:InfraScripts 'KafkaLifecycle.java'),
        $Settings.KafkaConfig, (Join-Path $Directory ($Record.Nonce + '.stop')), $Record.Nonce
    $command.CommandLine -and $command.CommandLine.EndsWith($arguments, [StringComparison]::OrdinalIgnoreCase)
}

function Get-InfraState($Settings, $Journal) {
    $ports = @(Get-InfraListeners $Settings)
    $broker = @($ports | Where-Object Port -eq $Settings.KafkaBrokerPort)
    $controller = @($ports | Where-Object Port -eq $Settings.KafkaControllerPort)
    $kafkaPorts = @($broker + $controller)
    $kafkaIds = @($kafkaPorts.ProcessId | Select-Object -Unique)
    $kafka = if ($kafkaIds.Count -eq 1) { Get-InfraProcess $kafkaIds[0] }
    $recordedKafka = if ($Journal.Kafka) { Get-InfraProcess $Journal.Kafka.ProcessId }
    $kafkaOwned = Test-KafkaOwner $Journal.Kafka $recordedKafka $Settings (Get-InfraStateDirectory)
    $kafkaIdentity = if ($kafkaOwned -and $kafka -and $kafka.Id -eq $recordedKafka.Id) { 'Owned' } else { 'Unknown' }
    if ($kafkaIdentity -eq 'Unknown' -and $kafka) {
        $cmd = Get-InfraCimProcess $kafka.Id
        $configSuffix = '(?:\s|^)"?' + [regex]::Escape($Settings.KafkaConfig) + '"?$'
        if ($cmd.CommandLine -match '(?:\s|^)kafka\.Kafka\s+' -and
            $cmd.CommandLine -match $configSuffix -and [IO.Path]::GetFileName($kafka.Path) -eq 'java.exe') {
            $kafkaIdentity = 'External'
        } elseif ($cmd.CommandLine) { $kafkaIdentity = 'Different' }
    }
    $kafkaReady = if (@($broker | Where-Object Address -eq '127.0.0.1').Count) { Test-KafkaProtocol $Settings } else { 'Unknown' }
    $unboundKafka = $kafkaPorts.Count -eq 0
    $kafkaState = if ($unboundKafka -and $kafkaOwned) { 'Starting' }
    elseif ($unboundKafka -and ($Journal.Kafka.Pending -or
        ($recordedKafka -and $recordedKafka.Started -ceq $Journal.Kafka.Started))) { 'Unknown' }
    elseif ($unboundKafka) { 'Stopped' }
    elseif ($kafkaIds.Count -ne 1 -or @($kafkaPorts | Where-Object Address -ne '127.0.0.1').Count -or $kafkaIdentity -eq 'Different' -or
        ($kafkaOwned -and $kafkaIds[0] -ne $recordedKafka.Id)) { 'Conflicting' }
    elseif ($kafkaIdentity -eq 'Unknown') { 'Unknown' }
    elseif (-not $broker.Count -or -not $controller.Count) { 'Starting' }
    elseif ($kafkaReady -eq 'Ready') { 'Running' }
    elseif ($kafkaReady -eq 'Unknown') { 'Unknown' }
    else { 'Unhealthy' }

    $service = Get-PostgresService $Settings
    $pg = Get-PostgresProcess $service.ProcessId
    $pgOwned = $service.Registered -and (Test-InfraOwner $Journal.Postgres $pg (Join-Path $Settings.PostgresBin 'pg_ctl.exe')) -and
        $Journal.Postgres.Service -eq $Settings.PostgresService
    $pgPorts = @($ports | Where-Object Port -eq $Settings.PostgresPort)
    $pgIds = @($pgPorts.ProcessId | Select-Object -Unique)
    $pgListener = if ($pgIds.Count -eq 1) { Get-PostgresProcess $pgIds[0] }
    $pgReady = if (@($pgPorts | Where-Object Address -in @('127.0.0.1','0.0.0.0')).Count) { Test-PostgresProtocol $Settings } else { 'Unknown' }
    $pgIdentity = Get-PostgresIdentity $Settings $service $pg $pgListener
    $pgState = if ($pgIds.Count -gt 1 -or $pgIdentity -eq 'Different' -or ($service.State -eq 'Stopped' -and $pgPorts.Count)) { 'Conflicting' }
    elseif ($service.State -ne 'Running') { $service.State }
    elseif (-not $pgPorts.Count) { 'Unhealthy' }
    elseif ($pgIdentity -ne 'Verified' -or $pgReady -eq 'Unknown') { 'Unknown' }
    elseif ($pgReady -eq 'Ready') { 'Running' }
    else { 'Unhealthy' }
    @{
        Kafka = @{ State = $kafkaState; Ready = $kafkaReady; Owned = $kafkaOwned; Identity = $kafkaIdentity; Process = $kafka; Ports = $kafkaPorts }
        Postgres = @{ State = $pgState; Ready = $pgReady; Owned = $pgOwned; Identity = $pgIdentity; Process = $pgListener; Ports = $pgPorts; Service = $service }
    }
}

function Get-PostgresIdentity($Settings, $Service, $Wrapper, $Listener) {
    if ($Listener.Inconsistent -or $Wrapper.Inconsistent) { return 'Unknown' }
    if (($Listener.Path -and $Listener.Path -ne (Join-Path $Settings.PostgresBin 'postgres.exe')) -or
        ($Wrapper.Path -and $Wrapper.Path -ne (Join-Path $Settings.PostgresBin 'pg_ctl.exe'))) { return 'Different' }
    if (-not $Service.Registered -or -not $Listener.Path -or -not $Wrapper.Path -or
        -not $Listener.Started -or -not $Wrapper.Started -or -not $Listener.ParentId) { return 'Unknown' }
    if ([long]$Wrapper.Started -ge [long]$Listener.Started) { return 'Different' }
    if ($Listener.ParentId -eq $Wrapper.Id) { return 'Verified' }
    # pg_ctl on Windows can launch the postmaster through a waiting cmd.exe.
    $parent = Get-PostgresProcess $Listener.ParentId
    if ($parent.Path -and $parent.Path -ne (Join-Path $env:SystemRoot 'System32\cmd.exe')) { return 'Different' }
    if (-not $parent.Path -or -not $parent.Started -or -not $parent.ParentId) { return 'Unknown' }
    if ([long]$parent.Started -le [long]$Wrapper.Started -or
        [long]$parent.Started -ge [long]$Listener.Started -or
        $parent.ParentId -ne $Wrapper.Id) { return 'Different' }
    'Verified'
}

function Read-KafkaProperties($Path) {
    $properties = @{}
    foreach ($line in Get-Content -LiteralPath $Path -ErrorAction Stop) {
        if ($line -match '^\s*(?:[#!].*)?$') { continue }
        # Support the documented POC subset and reject syntax whose Java parsing could differ.
        if ($line -notmatch '^\s*([A-Za-z0-9_.-]+)\s*=\s*([^\\]*?)\s*$' -or
            $properties.ContainsKey($Matches[1])) { throw 'JARVIS: Unsupported or duplicate Kafka property. Use literal key=value syntax and forward slashes.' }
        $properties[$Matches[1]] = $Matches[2]
    }
    $properties
}

function Assert-InfraStart($Settings, $State) {
    foreach ($item in 'Kafka','Postgres') {
        if ($State[$item].State -notin @('Running','Stopped')) {
            throw "JARVIS: $item is $($State[$item].State). Resolve identity, readiness or port conflicts before starting."
        }
    }
    if (-not $State.Postgres.Service.Registered -or
        -not (Test-Path -LiteralPath (Join-Path $Settings.PostgresBin 'pg_isready.exe') -PathType Leaf) -or
        -not (Test-Path -LiteralPath (Join-Path $Settings.PostgresBin 'postgres.exe') -PathType Leaf)) {
        throw 'JARVIS: PostgreSQL service registration or binaries do not match the selected installation.'
    }
    if (-not $Settings.Java -or -not (Test-Path -LiteralPath $Settings.Java -PathType Leaf) -or
        -not (Test-Path -LiteralPath (Join-Path $Settings.KafkaHome 'libs\kafka_2.13-4.4.0.jar') -PathType Leaf) -or
        -not (Test-Path -LiteralPath (Join-Path $Settings.KafkaHome 'config\log4j2.yaml') -PathType Leaf) -or
        -not (Test-Path -LiteralPath (Join-Path $script:InfraScripts 'KafkaLifecycle.java') -PathType Leaf) -or
        -not (Test-Path -LiteralPath $Settings.KafkaConfig -PathType Leaf) -or
        -not (Test-Path -LiteralPath $Settings.KafkaPython -PathType Leaf)) {
        throw 'JARVIS: Kafka 4.4.0, Java, POC configuration or the Kafka metadata interpreter is missing.'
    }
    $config = Read-KafkaProperties $Settings.KafkaConfig
    $broker = "PLAINTEXT://127.0.0.1:$($Settings.KafkaBrokerPort)"
    $controller = "CONTROLLER://127.0.0.1:$($Settings.KafkaControllerPort)"
    $safeProtocols = @($config['listener.security.protocol.map'] -split '\s*,\s*')
    if ($config['process.roles'] -cne 'broker,controller' -or $config['node.id'] -notmatch '^\d+$' -or
        $config['listeners'] -cne "$broker,$controller" -or $config['advertised.listeners'] -cne $broker -or
        $config['controller.listener.names'] -cne 'CONTROLLER' -or $config['inter.broker.listener.name'] -cne 'PLAINTEXT' -or
        @($safeProtocols -cmatch '^CONTROLLER:').Count -ne 1 -or
        @($safeProtocols -cmatch '^PLAINTEXT:').Count -ne 1 -or
        'CONTROLLER:PLAINTEXT' -cnotin $safeProtocols -or 'PLAINTEXT:PLAINTEXT' -cnotin $safeProtocols -or
        $config['controller.quorum.bootstrap.servers'] -cne "127.0.0.1:$($Settings.KafkaControllerPort)" -or
        -not $config['log.dirs'] -or $config['log.dirs'] -notmatch '^[A-Za-z]:/' -or
        $config['log.dirs'] -match ',' -or (Resolve-InfraPath $config['log.dirs']) -ne $Settings.KafkaStorage) {
        throw 'JARVIS: Kafka configuration must match the selected storage and IPv4 loopback single-node KRaft POC.'
    }
    $metadataDir = $Settings.KafkaStorage
    if ($config['metadata.log.dir']) {
        if ($config['metadata.log.dir'] -notmatch '^[A-Za-z]:/') { throw 'JARVIS: Kafka metadata directory must be absolute.' }
        $metadataDir = Resolve-InfraPath $config['metadata.log.dir']
    }
    $clusterId = $null
    foreach ($directory in @($Settings.KafkaStorage,$metadataDir | Select-Object -Unique)) {
        $meta = Read-KafkaProperties (Join-Path $directory 'meta.properties')
        if ($meta['version'] -ne '1' -or $meta['node.id'] -ne $config['node.id'] -or
            $meta['cluster.id'] -notmatch '^[A-Za-z0-9_-]{22}$' -or
            ($clusterId -and $clusterId -cne $meta['cluster.id'])) { throw 'JARVIS: Kafka storage metadata is inconsistent with the selected node or cluster.' }
        $clusterId = $meta['cluster.id']
    }
    $python = Invoke-InfraProbe $Settings.KafkaPython '-I -B -c "import sys; assert sys.version_info[:2] == (3, 12); from confluent_kafka.admin import AdminClient"'
    if ($python.Code -ne 0) { throw 'JARVIS: Kafka readiness requires Python 3.12 with confluent-kafka.' }
    if ($State.Kafka.State -eq 'Stopped') {
        $launcher = Invoke-InfraProbe $Settings.Java ('-cp "{0}" "{1}" --verify-launcher' -f
            (Join-Path $Settings.KafkaHome 'libs\*'), (Join-Path $script:InfraScripts 'KafkaLifecycle.java')) 10
        if ($launcher.Code -ne 0) { throw 'JARVIS: Kafka launcher check failed. Verify Java 21 and the Kafka distribution.' }
        try {
            $javaProcesses = @(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" -OperationTimeoutSec 3 -ErrorAction Stop)
        } catch { throw 'JARVIS: Cannot rule out a broker still starting because Java command-line inventory is unavailable.' }
        foreach ($process in $javaProcesses) {
            if (-not $process.CommandLine -or $process.CommandLine -match '(?:\bkafka\.Kafka\b|\bKafkaLifecycle\.java\b)') {
                throw 'JARVIS: A Kafka process may already be present. Verify its identity before starting.'
            }
        }
    }
}

function Get-InfraStateDirectory {
    $path = Join-Path $script:InfraRoot 'tmp\infrastructure'
    foreach ($candidate in @($script:InfraRoot, (Split-Path -Parent $path), $path)) {
        $item = Get-Item -LiteralPath $candidate -Force -ErrorAction SilentlyContinue
        if ($item -and (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint))) {
            throw 'JARVIS: Infrastructure state path must be an ordinary local directory.'
        }
    }
    $path
}

function Read-InfraJournal($Directory) {
    $file = Join-Path $Directory 'ownership.json'
    $item = Get-Item -LiteralPath $file -Force -ErrorAction SilentlyContinue
    if (-not $item) { return @{ Kafka = $null; Postgres = $null } }
    if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $item.Length -gt 16384) {
        throw 'JARVIS: Invalid infrastructure ownership file.'
    }
    $journal = Get-Content -LiteralPath $file -Raw -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop
    if ($journal.Version -ne 1) { throw 'JARVIS: Unsupported infrastructure ownership record.' }
    @{ Kafka = $journal.Kafka; Postgres = $journal.Postgres }
}

function Save-InfraJournal($Directory, $Journal) {
    $file = Join-Path $Directory 'ownership.json'
    $temporary = Join-Path $Directory ([guid]::NewGuid().ToString('N') + '.tmp')
    $content = @{ Version = 1; Kafka = $Journal.Kafka; Postgres = $Journal.Postgres } | ConvertTo-Json -Compress
    [IO.File]::WriteAllText($temporary, $content)
    if ([IO.File]::Exists($file)) {
        [IO.File]::Replace($temporary, $file, ($temporary + '.backup'))
    } else { [IO.File]::Move($temporary, $file) }
}

function Start-KafkaProcess($Settings, $Directory, $Nonce) {
    $process = New-Object Diagnostics.Process
    $info = $process.StartInfo
    $info.FileName = $Settings.Java
    $info.Arguments = ('-Xms{0}m -Xmx{1}m "-Dkafka.logs.dir={2}" "-Dlog4j2.configurationFile={3}" -cp "{4}" "{5}" "{6}" "{7}" {8}' -f
        $Settings.KafkaMinMiB, $Settings.KafkaMaxMiB, $Directory, (Join-Path $Settings.KafkaHome 'config\log4j2.yaml'),
        (Join-Path $Settings.KafkaHome 'libs\*'), (Join-Path $script:InfraScripts 'KafkaLifecycle.java'),
        $Settings.KafkaConfig, (Join-Path $Directory ($Nonce + '.stop')), $Nonce)
    $info.WorkingDirectory = $script:InfraRoot
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    foreach ($key in 'JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS','CLASSPATH') { $info.EnvironmentVariables.Remove($key) }
    try {
        [void]$process.Start()
        @{ ProcessId = $process.Id; Started = [string]$process.StartTime.ToUniversalTime().Ticks; Config = $Settings.KafkaConfig; Nonce = $Nonce }
    } finally { $process.Dispose() }
}

function Invoke-PostgresControl($Settings, $Verb) {
    Invoke-InfraProbe (Join-Path $env:SystemRoot 'System32\sc.exe') "$Verb $($Settings.PostgresService)" 5
}

function Wait-InfraCondition($Seconds, [scriptblock]$Condition) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $result = & $Condition
        if ($result) { return $result }
        if ($clock.Elapsed.TotalSeconds -ge $Seconds) { break }
        Start-Sleep -Milliseconds 400
    } while ($clock.Elapsed.TotalSeconds -lt $Seconds)
}

function Show-InfraState($State) {
    foreach ($name in 'Kafka','Postgres') {
        $item = $State[$name]
        Write-Host ('{0}: {1} | protocol {2} | identity {3} | ownership {4}' -f $name,$item.State,$item.Ready,$item.Identity,$item.Owned)
        if ($item.Service) { Write-Host "  SCM $($item.Service.State), PID $($item.Service.ProcessId)" }
        foreach ($port in $item.Ports) {
            Write-Host "  $($port.Address):$($port.Port), PID $($port.ProcessId)"
        }
        if ($name -eq 'Postgres' -and @($item.Ports | Where-Object Address -notin @('127.0.0.1','[::1]')).Count) {
            Write-Host '  Warning: PostgreSQL includes non-loopback bindings.'
        }
        if ($item.Process -and $null -ne $item.Process.MiB) {
            Write-Host "  PID $($item.Process.Id) working set $($item.Process.MiB) MiB"
        }
    }
}

function Start-InfraComponents($Settings, $Journal, $State, $Directory, $Seconds) {
    if ($Journal.Kafka.Pending -or $Journal.Postgres.Pending) { throw 'JARVIS: An interrupted launch is recorded. Ownership requires manual verification.' }
    if ($State.Postgres.State -eq 'Stopped') {
        $Journal.Postgres = @{ Pending = $true; Service = $Settings.PostgresService }
        Save-InfraJournal $Directory $Journal
        $service = Get-PostgresService $Settings
        if ($service.State -ne 'Stopped' -or -not $service.Registered) { throw 'JARVIS: PostgreSQL service changed before startup.' }
        $answer = Invoke-PostgresControl $Settings 'start'
        if ($answer.Code -ne 0) {
            if ($answer.Code -in @(5, 1056, 1058, 1060)) {
                $Journal.Postgres = $null
                Save-InfraJournal $Directory $Journal
            }
            throw "JARVIS: PostgreSQL start was unsuccessful or ambiguous (SC exit $($answer.Code))."
        }
        $owner = Wait-InfraCondition $Seconds {
            $service = Get-PostgresService $Settings
            $process = Get-PostgresProcess $service.ProcessId
            if ($service.Registered -and $process.Started -and
                $process.Path -eq (Join-Path $Settings.PostgresBin 'pg_ctl.exe')) { $process }
        }
        if (-not $owner) { throw 'JARVIS: PostgreSQL start requested, but exact ownership could not be recorded before the deadline.' }
        $Journal.Postgres = @{ ProcessId = $owner.Id; Started = $owner.Started; Service = $Settings.PostgresService }
        Save-InfraJournal $Directory $Journal
        if (-not (Wait-InfraCondition $Seconds {
            $check = Get-InfraState $Settings $Journal
            $check.Postgres.Owned -and $check.Postgres.State -eq 'Running'
        })) { throw 'JARVIS: PostgreSQL did not become ready with verified ownership before the deadline.' }
    }
    if ($State.Kafka.State -eq 'Stopped') {
        $check = Get-InfraState $Settings $Journal
        if ($check.Kafka.State -ne 'Stopped') { throw 'JARVIS: Kafka state changed before startup.' }
        Assert-InfraStart $Settings $check
        $token = [guid]::NewGuid().ToString('N')
        $Journal.Kafka = @{ Pending = $true; Config = $Settings.KafkaConfig; Nonce = $token }
        Save-InfraJournal $Directory $Journal
        $Journal.Kafka = Start-KafkaProcess $Settings $Directory $token
        Save-InfraJournal $Directory $Journal
        if (-not (Wait-InfraCondition $Seconds {
            $check = Get-InfraState $Settings $Journal
            $check.Kafka.Owned -and $check.Kafka.State -eq 'Running'
        })) { throw 'JARVIS: Kafka did not become ready with verified ownership before the deadline. Inspect the local Kafka log privately.' }
    }
}

function Stop-InfraComponents($Settings, $Journal, $State, $Directory, $Seconds) {
    if ($Journal.Kafka.Pending -or $Journal.Postgres.Pending) { throw 'JARVIS: An interrupted launch is recorded. Ownership requires manual verification.' }
    if (($State.Kafka.Owned -and $State.Kafka.State -eq 'Conflicting') -or
        ($State.Postgres.Owned -and $State.Postgres.State -eq 'Conflicting')) {
        throw 'JARVIS: A managed instance has conflicting listeners. Inspect ownership before shutdown.'
    }
    if ($State.Kafka.Owned) {
        $record = $Journal.Kafka
        if (-not (Test-KafkaOwner $record (Get-InfraProcess $record.ProcessId) $Settings $Directory)) {
            throw 'JARVIS: Kafka ownership changed or its control record is invalid.'
        }
        $request = Join-Path $Directory ($record.Nonce + '.stop')
        $existing = Get-Item -LiteralPath $request -Force -ErrorAction SilentlyContinue
        if ($existing) {
            if ($existing.PSIsContainer -or ($existing.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
                $existing.Length -ne 32 -or [IO.File]::ReadAllText($request) -cne $record.Nonce) {
                throw 'JARVIS: The existing Kafka shutdown request could not be verified.'
            }
        } else {
            $ownedListener = @(Get-InfraListeners $Settings | Where-Object {
                $_.ProcessId -eq $record.ProcessId -and $_.Address -eq '127.0.0.1' -and
                $_.Port -in @($Settings.KafkaBrokerPort,$Settings.KafkaControllerPort)
            })
            if (-not $ownedListener.Count) {
                throw 'JARVIS: Kafka has no verified listener yet. Graceful shutdown cannot be confirmed safe during early startup.'
            }
            $handle = [IO.File]::Open($request, [IO.FileMode]::CreateNew)
            try {
                $bytes = [Text.Encoding]::ASCII.GetBytes($record.Nonce)
                $handle.Write($bytes, 0, $bytes.Length)
            } finally { $handle.Dispose() }
        }
        if (-not (Wait-InfraCondition $Seconds {
            -not (Get-Process -Id $record.ProcessId -ErrorAction SilentlyContinue) -and
                -not @(Get-InfraListeners $Settings | Where-Object Port -in @($Settings.KafkaBrokerPort,$Settings.KafkaControllerPort)).Count
        })) { throw 'JARVIS: Kafka shutdown did not verify before the deadline. Ownership record retained.' }
        $Journal.Kafka = $null
        Save-InfraJournal $Directory $Journal
    }
    if ($State.Postgres.Owned) {
        $record = $Journal.Postgres
        $service = Get-PostgresService $Settings
        if (-not $service.Registered -or $service.ProcessId -ne $record.ProcessId -or
            -not (Test-InfraOwner $record (Get-PostgresProcess $service.ProcessId) (Join-Path $Settings.PostgresBin 'pg_ctl.exe'))) {
            throw 'JARVIS: PostgreSQL service ownership changed.'
        }
        if ($service.State -ne 'Stopping') {
            $answer = Invoke-PostgresControl $Settings 'stop'
            if ($answer.Code -ne 0) { throw "JARVIS: PostgreSQL stop was unsuccessful or ambiguous (SC exit $($answer.Code))." }
        }
        if (-not (Wait-InfraCondition $Seconds {
            $service = Get-PostgresService $Settings
            $service.State -eq 'Stopped' -and
                -not (Get-Process -Id $record.ProcessId -ErrorAction SilentlyContinue) -and
                -not @(Get-InfraListeners $Settings | Where-Object Port -eq $Settings.PostgresPort).Count
        })) { throw 'JARVIS: PostgreSQL shutdown did not verify before the deadline. Ownership record retained.' }
        $Journal.Postgres = $null
        Save-InfraJournal $Directory $Journal
    }
}

function Invoke-Infrastructure {
    param([string]$Action, [string]$ConfigPath, [int]$TimeoutSeconds, [switch]$Apply)
    $ErrorActionPreference = 'Stop'
    $mutex = $null
    $locked = $false
    try {
        $settings = Get-InfraSettings $ConfigPath
        if ($Apply -and $Action -eq 'Status') { throw 'JARVIS: Status is read-only. Omit -Apply.' }
        if ($Apply) {
            $mutex = New-Object Threading.Mutex($false, 'Global\JARVIS.Infrastructure')
            try { $locked = $mutex.WaitOne(0) }
            catch [Threading.AbandonedMutexException] { $locked = $true }
            if (-not $locked) { throw 'JARVIS: Another JARVIS lifecycle operation is in progress.' }
        }
        $directory = Get-InfraStateDirectory
        $journal = Read-InfraJournal $directory
        $state = Get-InfraState $settings $journal
        Show-InfraState $state
        if ($Action -eq 'Status') {
            if ($state.Kafka.State -eq 'Running' -and $state.Postgres.State -eq 'Running') { return 0 }
            return 1
        }
        if ($journal.Kafka.Pending -or $journal.Postgres.Pending) { throw 'JARVIS: An interrupted launch is recorded. Ownership requires manual verification.' }
        if (-not $Apply) {
            if ($Action -eq 'Start') {
                Assert-InfraStart $settings $state
                Write-Host 'Dry run: only verified stopped infrastructure would be started.'
            } else {
                Write-Host "Dry run: Kafka eligible $($state.Kafka.Owned); PostgreSQL eligible $($state.Postgres.Owned). External instances are left running."
            }
            return 0
        }
        if ($Action -eq 'Start') {
            Assert-InfraStart $settings $state
            if ($state.Kafka.State -eq 'Stopped' -or $state.Postgres.State -eq 'Stopped') {
                [void][IO.Directory]::CreateDirectory($directory)
                Start-InfraComponents $settings $journal $state $directory $TimeoutSeconds
            }
        } else {
            Stop-InfraComponents $settings $journal $state $directory $TimeoutSeconds
            Write-Host 'Externally managed instances were left as found.'
        }
        return 0
    } catch {
        # Windows and third-party errors can contain arguments or configuration values.
        if ($_.Exception.Message.StartsWith('JARVIS: ')) {
            Write-Host "Infrastructure check failed: $($_.Exception.Message.Substring(8))"
        } else {
            Write-Host "Infrastructure operation failed at line $($_.InvocationInfo.ScriptLineNumber). Check permissions, paths and service state."
        }
        if ($Apply) { Write-Host 'Run status before retrying. Recorded instances are retained for a separately authorized graceful stop.' }
        return 2
    } finally {
        if ($locked) { $mutex.ReleaseMutex() }
        if ($mutex) { $mutex.Dispose() }
    }
}
