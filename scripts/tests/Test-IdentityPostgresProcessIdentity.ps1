$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\IdentityPostgresProcessIdentity.ps1')

$exe = 'C:\Program Files\PostgreSQL\18\bin\postgres.exe'
$data = 'C:\Users\runner\Documents\JARVIS isolated\backend\identity-security\target\identity-postgres-acceptance\data'
$valid = '"C:\Program Files\PostgreSQL\18\bin\postgres.exe"  -D "C:/Users/runner/Documents/JARVIS isolated/backend/identity-security/target/identity-postgres-acceptance/data"'

Test-PostgresCommandLineIdentity -CommandLine $valid -ExecutablePath $exe `
    -ExpectedExecutable $exe -ExpectedDataDirectory $data | Out-Null

$invalid = @(
    @{ Name = 'wrong executable'; Command = $valid; ProcessExe = 'C:\Other\postgres.exe'; ExpectedData = $data },
    @{ Name = 'wrong data directory'; Command = '"C:\Program Files\PostgreSQL\18\bin\postgres.exe" -D "C:/other/data"'; ProcessExe = $exe; ExpectedData = $data },
    @{ Name = 'duplicate data argument'; Command = '"C:\Program Files\PostgreSQL\18\bin\postgres.exe" -D "C:/one" -D "C:/two"'; ProcessExe = $exe; ExpectedData = $data },
    @{ Name = 'missing data argument'; Command = '"C:\Program Files\PostgreSQL\18\bin\postgres.exe" --single'; ProcessExe = $exe; ExpectedData = $data },
    @{ Name = 'unquoted ambiguous path'; Command = '"C:\Program Files\PostgreSQL\18\bin\postgres.exe" -D C:/Users/runner/Documents/JARVIS isolated/data'; ProcessExe = $exe; ExpectedData = $data }
)
foreach ($case in $invalid) {
    $rejected = $false
    try {
        Test-PostgresCommandLineIdentity -CommandLine $case.Command -ExecutablePath $case.ProcessExe `
            -ExpectedExecutable $exe -ExpectedDataDirectory $case.ExpectedData | Out-Null
    } catch { $rejected = $true }
    if (!$rejected) { throw "Process identity test accepted invalid case: $($case.Name)" }
}
$tokens = $null
$parseErrors = $null
$guard = Join-Path $PSScriptRoot '..\Test-IdentityPostgresIsolation.ps1'
[System.Management.Automation.Language.Parser]::ParseFile((Resolve-Path $guard), [ref]$tokens, [ref]$parseErrors) | Out-Null
if ($parseErrors.Count) { throw 'The isolation guard has PowerShell syntax errors.' }
'PostgreSQL process identity cases passed: 1 valid, 5 rejected.'
