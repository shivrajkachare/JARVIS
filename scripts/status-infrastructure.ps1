#requires -Version 5.1
[CmdletBinding()]
param(
    [string]$ConfigPath,
    [ValidateRange(1, 300)][int]$TimeoutSeconds = 45,
    [switch]$Apply
)
. (Join-Path $PSScriptRoot 'infrastructure-common.ps1')
exit (Invoke-Infrastructure -Action Status -ConfigPath $ConfigPath -TimeoutSeconds $TimeoutSeconds -Apply:$Apply)
