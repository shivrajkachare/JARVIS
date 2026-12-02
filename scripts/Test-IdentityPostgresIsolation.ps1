[CmdletBinding()]
param([switch]$VerifyRunning)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'IdentityPostgresProcessIdentity.ps1')
$repo = Split-Path -Parent $PSScriptRoot
$root = Join-Path $repo 'backend\identity-security\target\identity-postgres-acceptance'
$data = Join-Path $root 'data'
$postgres = 'C:\Program Files\PostgreSQL\18\bin\postgres.exe'
$uid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$allowed = @($uid, 'S-1-5-18', 'S-1-5-32-544')

function Assert-PrivateDirectory([string]$Path) {
    $acl = Get-Acl -LiteralPath $Path
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $uid) {
        throw 'The disposable directory must be owned by the current account.'
    }
    foreach ($entry in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($entry.AccessControlType -eq 'Allow' -and $entry.IdentityReference.Value -notin $allowed) {
            throw 'The disposable directory grants access outside the approved owner, SYSTEM and Administrators.'
        }
    }
}

for ($path = $root; $path; $path = Split-Path -Parent $path) {
    if (Test-Path -LiteralPath $path) {
        if ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'A disposable root ancestor is a reparse point.'
        }
    }
}
if (!(Test-Path -LiteralPath $root -PathType Container)) {
    Assert-PrivateDirectory (Split-Path -Parent $root)
    throw 'The approved private disposable directory must exist before a live run.'
}
Assert-PrivateDirectory $root
function Assert-PrivateContents([string]$Directory) {
    foreach ($entry in Get-ChildItem -LiteralPath $Directory -Force) {
        if ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'A disposable resource is a reparse point.'
        }
        $acl = Get-Acl -LiteralPath $entry.FullName
        if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $uid) {
            throw 'A disposable resource is owned by another account.'
        }
        $outsideAllow = $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) |
            Where-Object { $_.AccessControlType -eq 'Allow' -and $_.IdentityReference.Value -notin $allowed }
        if ($outsideAllow) { throw 'A disposable resource grants access outside the approved principals.' }
        if ($entry.PSIsContainer) { Assert-PrivateContents $entry.FullName }
    }
}
Assert-PrivateContents $root

$listeners = @(Get-NetTCPConnection -State Listen | Where-Object { $_.LocalPort -in 15432,15433 })
if (!$VerifyRunning) {
    if ($listeners.Count -or @(Get-ChildItem -LiteralPath $root -Force).Count) {
        throw 'A proposed port is occupied or the disposable root is not empty.'
    }
    'Private empty root and proposed listener ports verified.'
    exit 0
}

$pidFile = @(Get-Content -LiteralPath (Join-Path $data 'postmaster.pid') -TotalCount 4)
if ($pidFile.Count -ne 4 -or $pidFile[0] -notmatch '^[1-9]\d*$' -or
    [IO.Path]::GetFullPath($pidFile[1]) -ine $data -or $pidFile[3] -ne '15432') {
    throw 'Disposable postmaster metadata does not match the expected data directory and port.'
}
$serverPid = [int]$pidFile[0]
$process = Get-CimInstance Win32_Process -Filter "ProcessId=$serverPid"
if (!$process) {
    throw 'PostgreSQL executable and data-directory arguments could not be verified.'
}
try {
    Test-PostgresCommandLineIdentity -CommandLine $process.CommandLine -ExecutablePath $process.ExecutablePath `
        -ExpectedExecutable $postgres -ExpectedDataDirectory $data | Out-Null
} catch {
    throw 'PostgreSQL executable and data-directory arguments could not be verified.'
}
$owner = Invoke-CimMethod -InputObject $process -MethodName GetOwnerSid
if ($owner.ReturnValue -ne 0 -or $owner.Sid -ne $uid -or $listeners.Count -ne 1 -or
    $listeners[0].LocalAddress -ne '127.0.0.1' -or $listeners[0].LocalPort -ne 15432 -or
    $listeners[0].OwningProcess -ne $serverPid) {
    throw 'PostgreSQL process ownership or loopback listener could not be verified.'
}
$startDelta = ([DateTimeOffset]$process.CreationDate).ToUnixTimeSeconds() - [long]$pidFile[2]
if ([math]::Abs($startDelta) -gt 10) { throw 'Process start time and postmaster metadata disagree.' }
"Owned disposable PostgreSQL listener verified for PID $serverPid."
