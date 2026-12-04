[CmdletBinding()]
param([switch]$ProbeHttp)

$ErrorActionPreference = 'Stop'
Write-Host '===== JARVIS LOCAL DIAGNOSTICS ====='
Write-Host ('TimestampUTC=' + [DateTime]::UtcNow.ToString('o'))

try {
    $memory = Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory -ErrorAction Stop
    if ($null -eq $memory.AvailableMBytes -or $null -eq $memory.PercentCommittedBytesInUse -or $null -eq $memory.PagesInputPersec) {
        throw 'Missing resource counters'
    }
    Write-Host "Available_MB=$($memory.AvailableMBytes)"
    Write-Host "Commit_Percent=$($memory.PercentCommittedBytesInUse)"
    Write-Host "PagesInputPersec=$($memory.PagesInputPersec)"
} catch {
    try {
        $counters = (Get-Counter -Counter '\Memory\Available MBytes','\Memory\% Committed Bytes In Use','\Memory\Pages Input/sec').CounterSamples
        if ($counters.Count -ne 3 -or @($counters | Where-Object { $_.Status -notin 0,1 -or $_.CookedValue -lt 0 }).Count) {
            throw 'Missing memory sample'
        }
        Write-Host ('Available_MB=' + [math]::Round($counters[0].CookedValue))
        Write-Host ('Commit_Percent=' + [math]::Round($counters[1].CookedValue))
        Write-Host ('PagesInputPersec=' + [math]::Round($counters[2].CookedValue))
    } catch { Write-Host 'MEMORY_COUNTERS=UNKNOWN' }
}
try {
    $cpu = Get-CimInstance Win32_PerfFormattedData_PerfOS_Processor -Filter "Name='_Total'" -ErrorAction Stop
    if ($null -eq $cpu.PercentProcessorTime) { throw 'Missing CPU counter' }
    Write-Host "CPU_Percent=$($cpu.PercentProcessorTime)"
} catch {
    try {
        $sample = (Get-Counter '\Processor(_Total)\% Processor Time').CounterSamples[0]
        if ($sample.Status -notin 0,1 -or $sample.CookedValue -lt 0 -or $sample.CookedValue -gt 100) { throw 'Missing CPU sample' }
        Write-Host ('CPU_Percent=' + [math]::Round($sample.CookedValue))
    } catch { Write-Host 'CPU_COUNTER=UNKNOWN' }
}
try {
    $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($PSScriptRoot))
    Write-Host ('WorkspaceFree_MiB=' + [math]::Floor($drive.AvailableFreeSpace / 1MB))
} catch {
    Write-Host 'DISK_COUNTER=UNKNOWN'
}

$ports = [ordered]@{
    'identity-security' = 8101
    'assistant-conversation' = 8102
    'task-automation' = 8103
    'ai-intelligence' = 8201
    'voice-processing' = 8202
    'desktop-reserved' = 8203
    'postgresql' = 5432
    'kafka-broker' = 9092
    'kafka-controller' = 9093
    'web' = 3000
}
Write-Host '===== PORT INVENTORY (NOT SERVICE HEALTH) ====='
try {
    $listeners = [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    foreach ($name in $ports.Keys) {
        $port = $ports[$name]
        $portListeners = @($listeners | Where-Object { $_.Port -eq $port })
        $state = if ($portListeners.Count -gt 0) { 'LISTENER_PRESENT' } else { 'NO_LISTENER_OBSERVED' }
        if ($name -eq 'desktop-reserved' -and $portListeners.Count -gt 0) { $state = 'UNEXPECTED_LISTENER_REVIEW_REQUIRED' }
        Write-Host ('{0} {1}: {2}' -f $name, $port, $state)
    }
} catch {
    Write-Host 'PORT_INVENTORY=UNKNOWN'
}
Write-Host 'Desktop has no HTTP listener by design.'
Write-Host 'PostgreSQL and Kafka protocol health, ownership and credentials are not checked.'

if ($ProbeHttp) {
    $probe = Join-Path $PSScriptRoot 'jarvis_observability.py'
    & py.exe -3.12 -B $probe --probe-http
    if ($LASTEXITCODE -ne 0) { throw 'HTTP probe command failed.' }
} else {
    Write-Host 'HTTP_PROBES=NOT_REQUESTED'
}
Write-Host 'OBSERVABILITY_SNAPSHOT=COMPLETE'
