#requires -Version 5.1
<#
.SYNOPSIS
Checks the local JARVIS development environment without provisioning it.
.DESCRIPTION
Exit 0 means mandatory inventory checks passed. WARN and SKIPPED may remain.
Exit 1 means at least one mandatory inventory check failed.
Exit 2 means the verifier could not complete its inventory.
Relative path arguments are resolved from the repository root.
.PARAMETER KafkaHome
Kafka 4.4.0 binary distribution directory. Defaults to tools\kafka on the repository drive, under kafka_2.13-4.4.0.
.PARAMETER KafkaConfigPath
Broker properties file. Defaults to the Kafka POC configuration in this repository.
.PARAMETER KafkaStoragePath
Overrides the list of storage directories derived from log.dirs and metadata.log.dir.
.PARAMETER KafkaBrokerPort
Overrides the TCP port to inspect for the PLAINTEXT listener.
.PARAMETER KafkaControllerPort
Overrides the TCP port to inspect for the CONTROLLER listener.
.PARAMETER KafkaPythonPath
Python interpreter for the metadata probe. Defaults to the Kafka POC virtual environment.
.PARAMETER PostgresBin
PostgreSQL bin directory. Defaults to the standard version 18 directory or postgres.exe on PATH.
.PARAMETER PostgresServiceName
Exact Windows service name. Defaults to discovering services named postgresql*.
.PARAMETER PostgresPort
Local PostgreSQL TCP port. Defaults to 5432.
.PARAMETER MavenUserHome
Maven cache root. Defaults to MAVEN_USER_HOME or the current user's .m2 directory.
.PARAMETER TimeoutSeconds
Connection timeout for live probes, from 1 to 30 seconds. Defaults to 3.
.EXAMPLE
.\scripts\verify-environment.ps1 -KafkaHome C:\tools\kafka\kafka_2.13-4.4.0
#>
[CmdletBinding()]
param(
    [string]$KafkaHome,
    [string]$KafkaConfigPath,
    [string[]]$KafkaStoragePath,
    [ValidateRange(1, 65535)][int]$KafkaBrokerPort,
    [ValidateRange(1, 65535)][int]$KafkaControllerPort,
    [string]$KafkaPythonPath,
    [string]$PostgresBin,
    [string]$PostgresServiceName,
    [ValidateRange(1, 65535)][int]$PostgresPort = 5432,
    [string]$MavenUserHome,
    [ValidateRange(1, 30)][int]$TimeoutSeconds = 3
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$pocRoot = Join-Path $repoRoot 'infrastructure\kafka-poc'
$results = New-Object 'System.Collections.Generic.List[object]'

function Write-Check {
    param(
        [ValidateSet('PASS', 'FAIL', 'WARN', 'OPTIONAL', 'SKIPPED')][string]$Status,
        [string]$Name,
        [string]$Detail
    )
    $results.Add([pscustomobject]@{ Status = $Status; Name = $Name })
    Write-Host ('[{0,-8}] {1}: {2}' -f $Status, $Name, $Detail)
}

function Resolve-RepoPath {
    param([string]$Path)
    if ([System.IO.Path]::IsPathRooted($Path)) { return $Path }
    Join-Path $repoRoot $Path
}

function Find-Application {
    param([string]$Name)
    $command = Get-Command -Name $Name -CommandType Application -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($command) { $command.Source }
}

function Invoke-Probe {
    param([string]$File, [string]$Arguments, [int]$Seconds = 10)

    # Capture subprocess diagnostics privately. Only structured results are printed.
    $process = New-Object System.Diagnostics.Process
    try {
        $process.StartInfo.FileName = $File
        $process.StartInfo.Arguments = $Arguments
        $process.StartInfo.WorkingDirectory = $repoRoot
        $process.StartInfo.UseShellExecute = $false
        $process.StartInfo.CreateNoWindow = $true
        $process.StartInfo.RedirectStandardOutput = $true
        $process.StartInfo.RedirectStandardError = $true
        foreach ($name in @($process.StartInfo.EnvironmentVariables.Keys)) {
            if ($name -match '^(PG|GIT_(?!CONFIG_(?:COUNT|KEY_\d+|VALUE_\d+)$)|PYTHON|NODE_OPTIONS$|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)') {
                $process.StartInfo.EnvironmentVariables.Remove($name)
            }
        }
        $process.StartInfo.EnvironmentVariables['PGPASSFILE'] = 'NUL'
        $process.StartInfo.EnvironmentVariables['GIT_OPTIONAL_LOCKS'] = '0'
        $process.StartInfo.EnvironmentVariables['GIT_TERMINAL_PROMPT'] = '0'
        [void]$process.Start()
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($Seconds * 1000)) {
            try { $process.Kill() } catch { }
            return [pscustomobject]@{ Code = -1; Output = '' }
        }
        if (-not [System.Threading.Tasks.Task]::WaitAll(
                [System.Threading.Tasks.Task[]]@($stdout, $stderr), 1000)) {
            return [pscustomobject]@{ Code = -1; Output = '' }
        }
        [pscustomobject]@{ Code = $process.ExitCode; StdOut = $stdout.Result; Output = $stdout.Result + "`n" + $stderr.Result }
    }
    catch {
        [pscustomobject]@{ Code = -1; Output = '' }
    }
    finally { $process.Dispose() }
}

function Write-VersionCheck {
    param([string]$Name, [string]$File, [string]$Arguments, [string]$Pattern,
          [string]$ExpectedMajor, [switch]$Required)
    $unavailable = if ($Required) { 'FAIL' } else { 'OPTIONAL' }
    if (-not $File) {
        Write-Check $unavailable $Name 'Executable not found.'
        return $false
    }
    $probe = Invoke-Probe $File $Arguments
    if ($probe.Code -ne 0 -or $probe.Output -notmatch $Pattern) {
        $status = if ($Required) { 'FAIL' } else { 'WARN' }
        Write-Check $status $Name 'Version probe failed or timed out.'
        return $false
    }
    $version = $Matches[1]
    if ($ExpectedMajor -and $version.Split('.')[0] -ne $ExpectedMajor) {
        $status = if ($Required) { 'FAIL' } else { 'WARN' }
        Write-Check $status $Name "$version detected. Expected major version $ExpectedMajor."
        return $false
    }
    Write-Check PASS $Name $version
    return $true
}

function Get-HardwareInventory {
    param([string]$ClassName)
    try { Get-CimInstance -ClassName $ClassName -OperationTimeoutSec 10 }
    catch { }
}

function Write-ListenerCheck {
    param([string]$Name, [int]$Port)
    if (-not $Port -or -not $listenerInventoryAvailable) {
        Write-Check SKIPPED $Name 'Port or Windows listener inventory unavailable.'
        return $false
    }
    $bindings = @($listeners | Where-Object Port -eq $Port)
    if ($bindings.Count -eq 0) {
        Write-Check WARN $Name "TCP $Port has no listener."
        return $false
    }
    $loopback = @($bindings | Where-Object { [System.Net.IPAddress]::IsLoopback($_.Address) })
    $scope = if ($loopback.Count -eq $bindings.Count) { 'loopback only' } else { 'includes non-loopback bindings' }
    $status = if ($loopback.Count -eq $bindings.Count) { 'PASS' } else { 'WARN' }
    Write-Check $status $Name "TCP $Port $scope."
    return (@($bindings | Where-Object { $_.Address.ToString() -in @('127.0.0.1', '0.0.0.0') }).Count -gt 0)
}

try {
    Write-Host "JARVIS environment verification (PowerShell $($PSVersionTable.PSVersion))"
    $os = Get-HardwareInventory Win32_OperatingSystem
    $computer = Get-HardwareInventory Win32_ComputerSystem
    $cpu = @(Get-HardwareInventory Win32_Processor)
    $gpu = @(Get-HardwareInventory Win32_VideoController)
    $status = if ([Environment]::Is64BitOperatingSystem) { 'PASS' } else { 'FAIL' }
    if ($os) {
        Write-Check $status Windows "$($os.Caption) $($os.Version), build $($os.BuildNumber), $($os.OSArchitecture)."
    } else {
        Write-Check $status 'Windows x64 requirement' "64-bit OS: $([Environment]::Is64BitOperatingSystem)."
        Write-Check SKIPPED 'Windows edition and build' 'CIM inventory unavailable.'
    }
    Write-Check SKIPPED 'Windows security servicing' 'Confirm servicing, current updates and any ESU coverage separately.'
    if ($computer) { Write-Check PASS Computer "$($computer.Manufacturer) $($computer.Model)" }
    else { Write-Check SKIPPED Computer 'CIM inventory unavailable.' }
    if ($cpu.Count) {
        $cores = ($cpu | Measure-Object NumberOfCores -Sum).Sum
        $threads = ($cpu | Measure-Object NumberOfLogicalProcessors -Sum).Sum
        $cpuNames = ($cpu | Select-Object -ExpandProperty Name -Unique) -join ', '
        $status = if ($cores -lt 2 -or $threads -lt 4) { 'WARN' } else { 'PASS' }
        Write-Check $status CPU "$cpuNames, $cores physical cores, $threads logical processors."
    } else { Write-Check SKIPPED CPU 'CIM inventory unavailable.' }
    if ($computer -and $os) {
        $ramGiB = [math]::Round($computer.TotalPhysicalMemory / 1GB, 2)
        $visibleGiB = [math]::Round($os.TotalVisibleMemorySize / 1MB, 2)
        $freeMiB = [math]::Round($os.FreePhysicalMemory / 1KB)
        $status = if ($freeMiB -lt 2048 -or $ramGiB -lt 8) { 'WARN' } else { 'PASS' }
        Write-Check $status RAM "$ramGiB GiB installed, $visibleGiB GiB visible, $freeMiB MiB available. Planning targets: 8 GiB installed and 2048 MiB available at idle."
    } else { Write-Check SKIPPED RAM 'CIM inventory unavailable.' }
    foreach ($adapter in $gpu) {
        Write-Check PASS GPU "$($adapter.Name), driver $($adapter.DriverVersion)."
    }
    if (-not $gpu.Count) { Write-Check SKIPPED GPU 'No video controller inventory returned.' }
    $repoDrive = [System.IO.Path]::GetPathRoot($repoRoot).TrimEnd('\')
    foreach ($disk in [System.IO.DriveInfo]::GetDrives()) {
        if ($disk.DriveType -ne 'Fixed' -or -not $disk.IsReady) { continue }
        $drive = $disk.Name.TrimEnd('\')
        $freeGiB = [math]::Round($disk.AvailableFreeSpace / 1GB, 2)
        if ($drive -in @($env:SystemDrive, $repoDrive)) {
            $target = if ($repoDrive -eq $env:SystemDrive) { 40 } else { 20 }
            $status = if ($disk.AvailableFreeSpace -lt ($target * 1GB)) { 'WARN' } else { 'PASS' }
            Write-Check $status 'Fixed disk' "$drive has $freeGiB GiB free (planning target $target GiB)."
        } else { Write-Check PASS 'Fixed disk' "$drive has $freeGiB GiB free." }
    }

    $java = Find-Application 'java.exe'
    $javac = Find-Application 'javac.exe'
    [void](Write-VersionCheck Java $java '-version' '(?m)^(?:openjdk|java) version "(\d+(?:\.\d+)*)(?:[-+][^"]*)?"' '21' -Required)
    [void](Write-VersionCheck javac $javac '-version' '(?m)^javac (\d+(?:\.\d+)*)' '21' -Required)
    if ($java) { Write-Check PASS 'Java executable path' $java }
    if ($javac) { Write-Check PASS 'javac executable path' $javac }
    if ($env:JAVA_HOME -and
        (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe') -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\javac.exe') -PathType Leaf)) {
        $jdkBin = Join-Path $env:JAVA_HOME 'bin'
        $homeJava = Join-Path $jdkBin 'java.exe'
        $homeJavac = Join-Path $jdkBin 'javac.exe'
        $status = if ($java -eq $homeJava -and $javac -eq $homeJavac) { 'PASS' } else { 'WARN' }
        Write-Check $status JAVA_HOME "$env:JAVA_HOME (PATH match: $($status -eq 'PASS'))."
        if ($java -ne $homeJava) {
            [void](Write-VersionCheck 'JAVA_HOME Java' $homeJava '-version' '(?m)^(?:openjdk|java) version "(\d+(?:\.\d+)*)(?:[-+][^"]*)?"' '21' -Required)
        }
        if ($javac -ne $homeJavac) {
            [void](Write-VersionCheck 'JAVA_HOME javac' $homeJavac '-version' '(?m)^javac (\d+(?:\.\d+)*)' '21' -Required)
        }
    } else { Write-Check FAIL JAVA_HOME 'Unset or does not point to a JDK with both executables.' }

    $pocPython = Join-Path $pocRoot 'python-client\.venv\Scripts\python.exe'
    if (-not $KafkaPythonPath) { $KafkaPythonPath = $pocPython }
    $KafkaPythonPath = Resolve-RepoPath $KafkaPythonPath
    $versionPattern = '(?m)^Python (3\.12\.\d+)\s*$'
    $python = Find-Application 'py.exe'
    $pythonArgs = '-3.12 -I -B'
    $pythonVersion = if ($python) { Invoke-Probe $python "$pythonArgs --version" }
    if (-not $pythonVersion -or $pythonVersion.Code -ne 0 -or $pythonVersion.Output -notmatch $versionPattern) {
        $python = if (Test-Path -LiteralPath $pocPython -PathType Leaf) { $pocPython }
        elseif (Test-Path -LiteralPath $KafkaPythonPath -PathType Leaf) { $KafkaPythonPath }
        $pythonArgs = '-I -B'
    }
    if (Write-VersionCheck 'Python 3.12' $python "$pythonArgs --version" $versionPattern -Required) {
        [void](Write-VersionCheck 'Python 3.12 pip' $python "$pythonArgs -m pip --disable-pip-version-check --version" '(?m)^pip (\d+(?:\.\d+)+)' -Required)
    } else { Write-Check SKIPPED 'Python 3.12 pip' 'Python 3.12 unavailable.' }
    $defaultPython = Find-Application 'python.exe'
    if ($defaultPython -like '*\Microsoft\WindowsApps\python.exe') {
        Write-Check SKIPPED 'Default Python' 'PATH resolves to a Windows app alias. Alias not launched.'
        $pythonAfterAlias = Get-Command -Name python.exe -CommandType Application -All -ErrorAction SilentlyContinue |
            Where-Object Source -notlike '*\Microsoft\WindowsApps\*' | Select-Object -First 1
        if ($pythonAfterAlias) {
            [void](Write-VersionCheck 'Python after Windows app alias' $pythonAfterAlias.Source '-I -B --version' '(?m)^Python (\d+\.\d+\.\d+)')
        }
    } else {
        [void](Write-VersionCheck 'Default Python' $defaultPython '-I -B --version' '(?m)^Python (\d+\.\d+\.\d+)')
    }

    $node = Find-Application 'node.exe'
    [void](Write-VersionCheck 'Node.js (web)' $node '--version' '(?m)^v(\d+\.\d+\.\d+)\s*$' '26')
    $npm = Find-Application 'npm.cmd'
    if ($node -and $npm) {
        $npmCli = Join-Path (Split-Path -Parent $npm) 'node_modules\npm\bin\npm-cli.js'
        if (Test-Path -LiteralPath $npmCli -PathType Leaf) {
            [void](Write-VersionCheck 'npm (web)' $node ('"{0}" --version' -f $npmCli) '(?m)^(\d+\.\d+\.\d+)\s*$')
        } else { Write-Check SKIPPED 'npm (web)' 'npm launcher found. Standard npm CLI layout unavailable.' }
    } else { Write-Check OPTIONAL 'npm (web)' 'Node.js or npm.cmd unavailable.' }

    $git = Find-Application 'git.exe'
    if (Write-VersionCheck Git $git '--version' '(?m)^git version (\d+(?:\.\d+)+(?:\.windows\.\d+)?)' -Required) {
        $head = Invoke-Probe $git 'rev-parse --verify HEAD'
        $state = Invoke-Probe $git '-c core.fsmonitor=false -c core.untrackedCache=false status --porcelain=v1 --untracked-files=normal --ignore-submodules=all'
        if ($head.Code -eq 0 -and $head.StdOut.Trim() -match '^[a-f0-9]{40,64}$' -and $state.Code -eq 0) {
            $status = if ($state.StdOut.Trim()) { 'WARN' } else { 'PASS' }
            $tree = if ($state.StdOut.Trim()) { 'changes present' } else { 'clean' }
            Write-Check $status Repository "HEAD $($head.StdOut.Trim()), working tree $tree."
        } else { Write-Check FAIL Repository 'Unable to verify local HEAD and worktree status.' }
    } else { Write-Check SKIPPED Repository 'Git unavailable.' }

    $javaClient = Join-Path $pocRoot 'java-client'
    $wrapperSettings = Join-Path $javaClient '.mvn\wrapper\maven-wrapper.properties'
    $mavenVersion = $null
    if ((Test-Path -LiteralPath (Join-Path $javaClient 'mvnw.cmd') -PathType Leaf) -and
        (Test-Path -LiteralPath $wrapperSettings -PathType Leaf)) {
        $settings = Get-Content -LiteralPath $wrapperSettings -Raw
        if ($settings -match '(?m)^distributionUrl\s*=.*[/]apache-maven-(\d+\.\d+\.\d+)-bin\.zip\s*$') {
            $mavenVersion = $Matches[1]
            Write-Check PASS 'Maven Wrapper' "Windows wrapper present. Maven pin $mavenVersion."
        }
    }
    if (-not $mavenVersion) { Write-Check FAIL 'Maven Wrapper' 'Launcher or recognizable pinned distribution missing.' }
    if (-not $MavenUserHome) { $MavenUserHome = $env:MAVEN_USER_HOME }
    if (-not $MavenUserHome -and $env:USERPROFILE) { $MavenUserHome = Join-Path $env:USERPROFILE '.m2' }
    if ($mavenVersion -and $MavenUserHome) {
        $distName = "apache-maven-$mavenVersion"
        $cache = Join-Path (Resolve-RepoPath $MavenUserHome) "wrapper\dists\$distName"
        $cached = @(Get-ChildItem -LiteralPath $cache -Directory -ErrorAction SilentlyContinue |
            Where-Object {
                (Test-Path -LiteralPath (Join-Path $_.FullName 'bin\mvn.cmd') -PathType Leaf) -or
                (Test-Path -LiteralPath (Join-Path $_.FullName "$distName\bin\mvn.cmd") -PathType Leaf)
            })
        if ($cached.Count) { Write-Check PASS 'Cached Maven' "Maven $mavenVersion launcher found." }
        else { Write-Check WARN 'Cached Maven' 'Pinned distribution not found in the wrapper cache.' }
    } else { Write-Check SKIPPED 'Cached Maven' 'Wrapper pin or cache root unavailable.' }
    $globalMaven = Find-Application 'mvn.cmd'
    if ($globalMaven) { Write-Check PASS 'Global Maven (optional)' 'Launcher found.' }
    else { Write-Check OPTIONAL 'Global Maven' 'Launcher not found. The project uses its wrapper.' }

    $listenerInventoryAvailable = $false
    try {
        # The CIM query succeeds with an empty result when no sockets are listening.
        $listeners = @([System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners())
        $listenerInventoryAvailable = $true
    } catch { Write-Check WARN 'TCP inventory' 'Windows listener query unavailable.' }

    $services = if ($PostgresServiceName) {
        Get-Service -Name $PostgresServiceName -ErrorAction SilentlyContinue |
            Where-Object Name -eq $PostgresServiceName
    } else { Get-Service -Name 'postgresql*' -ErrorAction SilentlyContinue }
    if ($services) {
        foreach ($service in $services) {
            $status = if ($service.Status -eq 'Running') { 'PASS' } else { 'WARN' }
            Write-Check $status 'PostgreSQL service' "$($service.Name) is $($service.Status)."
        }
    } else { Write-Check WARN 'PostgreSQL service' 'Matching service not found. Manual instances are possible.' }
    if (-not $PostgresBin) {
        $pgOnPath = Find-Application 'postgres.exe'
        $standardBin = Join-Path $env:ProgramFiles 'PostgreSQL\18\bin'
        $PostgresBin = if (Test-Path -LiteralPath (Join-Path $standardBin 'postgres.exe') -PathType Leaf) { $standardBin }
        elseif ($pgOnPath) { Split-Path -Parent $pgOnPath }
    }
    $pgReady = $null
    if ($PostgresBin) {
        $PostgresBin = Resolve-RepoPath $PostgresBin
        $postgres = Join-Path $PostgresBin 'postgres.exe'
        if (-not (Test-Path -LiteralPath $postgres -PathType Leaf)) { $postgres = $null }
        [void](Write-VersionCheck 'PostgreSQL server binary' $postgres '--version' '(?m)^postgres \(PostgreSQL\) (\d+(?:\.\d+)+)' '18' -Required)
        $pgReady = Join-Path $PostgresBin 'pg_isready.exe'
        $pgRoot = Split-Path -Parent $PostgresBin
        $control = Test-Path -LiteralPath (Join-Path $pgRoot 'share\extension\vector.control') -PathType Leaf
        $library = Test-Path -LiteralPath (Join-Path $pgRoot 'lib\vector.dll') -PathType Leaf
        if ($control -and $library) { Write-Check PASS 'pgvector (optional)' 'Control file and DLL present. Server loading and SQL behavior untested.' }
        elseif ($control -or $library) { Write-Check WARN 'pgvector (optional)' 'Only one of the control file and DLL was found.' }
        else { Write-Check OPTIONAL pgvector 'Control file and DLL not found under the selected installation.' }
    } else {
        Write-Check FAIL 'PostgreSQL server binary' 'Installation not found. Use -PostgresBin for a nonstandard path.'
        Write-Check SKIPPED pgvector 'PostgreSQL installation unavailable.'
    }
    $pgListening = Write-ListenerCheck 'PostgreSQL listener' $PostgresPort
    if (-not $pgReady -or -not (Test-Path -LiteralPath $pgReady -PathType Leaf)) {
        Write-Check SKIPPED 'PostgreSQL readiness' 'pg_isready unavailable in the selected installation.'
    } elseif (-not $pgListening) {
        Write-Check SKIPPED 'PostgreSQL readiness' 'No verified IPv4 loopback route to a local listener.'
    } else {
        $probe = Invoke-Probe $pgReady "-q -h 127.0.0.1 -p $PostgresPort -t $TimeoutSeconds" ($TimeoutSeconds + 2)
        if ($probe.Code -eq 0) { Write-Check PASS 'PostgreSQL readiness' 'Accepting local connections. Authentication untested.' }
        else { Write-Check WARN 'PostgreSQL readiness' "Readiness did not pass (probe exit $($probe.Code))." }
    }

    if (-not $KafkaHome) { $KafkaHome = Join-Path ([System.IO.Path]::GetPathRoot($repoRoot)) 'tools\kafka\kafka_2.13-4.4.0' }
    $KafkaHome = Resolve-RepoPath $KafkaHome
    $kafkaBin = Join-Path $KafkaHome 'bin\windows'
    $kafkaJar = Join-Path $KafkaHome 'libs\kafka_2.13-4.4.0.jar'
    if ((Test-Path -LiteralPath (Join-Path $kafkaBin 'kafka-server-start.bat') -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $kafkaBin 'kafka-storage.bat') -PathType Leaf) -and
        (Test-Path -LiteralPath $kafkaJar -PathType Leaf)) {
        Write-Check PASS 'Kafka distribution' 'Windows launchers and Kafka 4.4.0 broker JAR present.'
    } else { Write-Check FAIL 'Kafka distribution' 'Kafka 4.4.0 broker JAR or Windows launchers missing. Check -KafkaHome.' }

    if (-not $KafkaConfigPath) { $KafkaConfigPath = Join-Path $pocRoot 'config\server.properties' }
    $KafkaConfigPath = Resolve-RepoPath $KafkaConfigPath
    $config = @{}
    $safeBootstrap = $false
    if (Test-Path -LiteralPath $KafkaConfigPath -PathType Leaf) {
        foreach ($line in Get-Content -LiteralPath $KafkaConfigPath) {
            if ($line -cmatch '^\s*(process\.roles|node\.id|log\.dirs|metadata\.log\.dir|listeners|advertised\.listeners|controller\.listener\.names|listener\.security\.protocol\.map)\s*=\s*(.*?)\s*$') {
                $config[$Matches[1]] = $Matches[2]
            }
        }
        $roles = @($config['process.roles'] -split '\s*,\s*')
        if ($roles -contains 'broker' -and $roles -contains 'controller' -and $config['node.id'] -match '^\d+$') {
            Write-Check PASS 'Kafka configuration' 'Combined KRaft broker/controller roles and node ID declared.'
        } else { Write-Check FAIL 'Kafka configuration' 'Expected combined KRaft roles and numeric node ID.' }
        if (-not $KafkaBrokerPort -and $config['listeners'] -match '(?:^|,)\s*PLAINTEXT://[^,]*:(\d{1,5})(?:\s*,|$)') {
            $KafkaBrokerPort = [int]$Matches[1]
        }
        if (-not $KafkaControllerPort -and $config['listeners'] -match '(?:^|,)\s*CONTROLLER://[^,]*:(\d{1,5})(?:\s*,|$)') {
            $KafkaControllerPort = [int]$Matches[1]
        }
        $safeBootstrap = $config['advertised.listeners'] -eq "PLAINTEXT://127.0.0.1:$KafkaBrokerPort" -and
            @($config['listeners'] -split '\s*,\s*') -contains "PLAINTEXT://127.0.0.1:$KafkaBrokerPort"
        if (-not $safeBootstrap -or -not $KafkaControllerPort -or
            @($config['listeners'] -split '\s*,\s*') -notcontains "CONTROLLER://127.0.0.1:$KafkaControllerPort") {
            Write-Check WARN 'Kafka POC listener configuration' 'Expected matching IPv4 loopback broker, controller and advertised endpoints.'
        }
    } else { Write-Check FAIL 'Kafka configuration' 'Configuration file missing. Check -KafkaConfigPath.' }
    if (-not $KafkaStoragePath) {
        $KafkaStoragePath = @($config['log.dirs'], $config['metadata.log.dir'] | Where-Object { $_ } |
            ForEach-Object { $_ -split '\s*,\s*' } | Select-Object -Unique)
    }
    if ($KafkaStoragePath) {
        $found = 0
        foreach ($directory in $KafkaStoragePath) {
            $metadata = Join-Path (Resolve-RepoPath $directory) 'meta.properties'
            if (Test-Path -LiteralPath $metadata -PathType Leaf) { $found++ }
        }
        $status = if ($found -eq $KafkaStoragePath.Count) { 'PASS' } else { 'WARN' }
        Write-Check $status 'Kafka storage metadata' "meta.properties present in $found of $($KafkaStoragePath.Count) selected directories. Contents not read."
    } else { Write-Check SKIPPED 'Kafka storage metadata' 'No storage paths specified or found in configuration.' }

    if ($KafkaBrokerPort -gt 65535) { $KafkaBrokerPort = 0 }
    if ($KafkaControllerPort -gt 65535) { $KafkaControllerPort = 0 }
    $brokerListening = Write-ListenerCheck 'Kafka broker listener' $KafkaBrokerPort
    [void](Write-ListenerCheck 'Kafka controller listener' $KafkaControllerPort)
    if (-not $brokerListening -or -not $safeBootstrap) {
        Write-Check SKIPPED 'Kafka live metadata' 'Requires a local broker listener and a matching loopback PLAINTEXT POC configuration.'
    } elseif (-not (Test-Path -LiteralPath $KafkaPythonPath -PathType Leaf)) {
        Write-Check SKIPPED 'Kafka live metadata' 'POC Python environment unavailable. Check -KafkaPythonPath.'
    } else {
        # Request all-topic metadata without specifying a topic. A named Kafka
        # metadata request could auto-create that topic on some brokers.
        $probeCode = @"
import logging, sys
if sys.version_info[:2] != (3, 12):
    sys.exit(3)
try:
    from confluent_kafka.admin import AdminClient
except ImportError:
    sys.exit(4)
logger = logging.getLogger('jarvis_verify')
logger.disabled = True
client = AdminClient({'bootstrap.servers': '127.0.0.1:$KafkaBrokerPort',
                      'allow.auto.create.topics': False}, logger=logger)
metadata = client.list_topics(timeout=$TimeoutSeconds)
topic = metadata.topics.get('jarvis.poc.test')
print('JARVIS_KAFKA', int(bool(metadata.cluster_id)), len(metadata.brokers),
      len(metadata.topics), len(topic.partitions) if topic and not topic.error else 0)
"@
        $probe = Invoke-Probe $KafkaPythonPath ('-I -B -c "{0}"' -f $probeCode) ($TimeoutSeconds + 3)
        if ($probe.Code -eq 0 -and $probe.Output -match '(?m)^JARVIS_KAFKA ([01]) (\d+) (\d+) (\d+)\r?$') {
            Write-Check PASS 'Kafka live metadata' "Cluster ID present: $($Matches[1] -eq '1'). Brokers: $($Matches[2]). Topics: $($Matches[3]). POC partitions: $($Matches[4])."
        } elseif ($probe.Code -in @(3, 4)) {
            Write-Check SKIPPED 'Kafka live metadata' 'Requires Python 3.12 with confluent-kafka installed.'
        } else { Write-Check WARN 'Kafka live metadata' 'Read-only metadata request failed or timed out.' }
    }

    foreach ($tool in @(
        @{ Label = 'Codex CLI'; File = 'codex.cmd'; Alternate = 'codex.exe' },
        @{ Label = 'Docker'; File = 'docker.exe' },
        @{ Label = 'GitHub CLI'; File = 'gh.exe' },
        @{ Label = 'Ollama'; File = 'ollama.exe' }
    )) {
        $installed = Find-Application $tool.File
        if (-not $installed -and $tool.Alternate) { $installed = Find-Application $tool.Alternate }
        if ($installed) { Write-Check PASS "$($tool.Label) (optional)" 'Launcher found on PATH.' }
        else { Write-Check OPTIONAL $tool.Label 'Launcher not found on PATH.' }
    }

    Write-Host ''
    $counts = foreach ($status in @('PASS', 'FAIL', 'WARN', 'OPTIONAL', 'SKIPPED')) {
        '{0}={1}' -f $status, @($results | Where-Object Status -eq $status).Count
    }
    Write-Host ('Summary: ' + ($counts -join '  '))
    $failures = @($results | Where-Object Status -eq 'FAIL')
    if ($failures.Count) {
        Write-Host ('Mandatory failures: ' + ($failures.Name -join ', '))
        exit 1
    }
    Write-Host 'Mandatory inventory checks passed. Review readiness, servicing and workload validation separately.'
    exit 0
}
catch {
    # Exception messages can include command arguments and configuration values.
    Write-Host "[FAIL    ] Verifier could not complete the inventory (script line $($_.InvocationInfo.ScriptLineNumber))."
    exit 2
}
