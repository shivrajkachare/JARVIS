# Owner diagnostic for one retained V1 run. Run in a fresh Windows PowerShell 5.1 process.
param([switch]$VerifyComparison)
Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
$groups = [ordered]@{
    database = 'encoding datlocprovider datcollate datctype'
    column = 'relname attname format_type attnotnull attidentity attgenerated pg_get_expr'
    routine = 'regprocedure functiondef_md5'
    constraint = 'relname conname pg_get_constraintdef'
    idx = 'relname pg_get_indexdef'
    trg = 'tgname tgenabled pg_get_triggerdef'
}

function New-MetadataSql([string]$SnapshotText) {
    $section = [regex]::Match($SnapshotText,'(?ms)^\\echo SNAPSHOT metadata\r?\n(.*?)^\\echo SNAPSHOT privileges\r?$')
    $queries = [regex]::Matches($section.Groups[1].Value,'(?ms)^SELECT\s.+?;(?=\r?$)')
    if ($queries.Count -ne $groups.Count) { throw 'metadata-query-layout-invalid' }
    $parts = @('BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY;',
        "SET LOCAL TIME ZONE 'UTC';", 'SET LOCAL search_path = pg_catalog;')
    $i = 0
    foreach ($kind in $groups.Keys) {
        $query = $queries[$i++].Value.TrimEnd(';')
        $names = $groups[$kind].Replace(' ', ',')
        $parts += "\echo GROUP $kind"
        # Keep the underlying definition in memory to localize a changed digest.
        if ($kind -eq 'routine') {
            $query = $query.Replace('md5(pg_get_functiondef(p.oid))',
                'md5(pg_get_functiondef(p.oid)), pg_get_functiondef(p.oid)')
            $names += ',function_text'
        }
        $parts += "SELECT row_to_json(r) FROM ($query) AS r($names);"
    }
    # Independently reproduce the unmodified acceptance projection and ordering.
    ($parts + '\echo RAW' + $section.Groups[1].Value + 'COMMIT;') -join [Environment]::NewLine
}

function Read-MetadataRows([string]$Text) {
    $rows = [Collections.Specialized.OrderedDictionary]::new([StringComparer]::Ordinal)
    $chunks = [regex]::Split($Text,'(?m)^RAW\r?$')
    if ($chunks.Count -ne 2 -or !$chunks[1].Trim()) { throw 'metadata-output-incomplete' }
    $kind = ''
    $headers = @()
    foreach ($line in $chunks[0].TrimEnd() -split '\r?\n') {
        if ($line -cmatch '^GROUP ([a-z]+)$') {
            $kind = $Matches[1]
            if (!$groups.Contains($kind)) { throw 'metadata-group-invalid' }
            $headers += $kind
            continue
        }
        $obj = ConvertFrom-Json -InputObject $line
        $fields = $groups[$kind]
        if ($kind -eq 'routine') { $fields += ' function_text' }
        if (!$kind -or ($obj.PSObject.Properties.Name -join ' ') -cne $fields) { throw 'metadata-fields-invalid' }
        $key = switch ($kind) {
            database { 'current' }
            column { "$($obj.relname).$($obj.attname)" }
            routine { $obj.regprocedure }
            constraint { "$($obj.relname).$($obj.conname)" }
            idx { $obj.relname }
            trg { $obj.tgname } # The V1 fixture has one user trigger.
        }
        $id = "$kind/$key"
        if ($rows.Contains($id)) { throw 'metadata-key-ambiguous' }
        $rows[$id] = @{Kind=$kind; Key=$key; Object=$obj}
    }
    if (($headers -join ',') -cne ($groups.Keys -join ',') -or !$rows.Contains('database/current')) {
        throw 'metadata-output-incomplete'
    }
    @{Rows=$rows; Raw=$chunks[1]}
}

function Show-ObjectKey([string]$Key) {
    # Only print identifiers assembled from the V1 fixture vocabulary.
    $words = 'current identity account role permission definition security audit flyway schema history test reject required id status code event actor kind subject action outcome occurred at request installed rank version description type script checksum by on execution time success operator pkey fkey key idx check not null nn'
    if ($Key -cmatch '^[a-z_0-9.()]+$' -and !@($Key -csplit '[_.()]+' | Where-Object {
        $_ -and $_ -cnotin $words.Split(' ') -and $_ -cnotmatch '^check\d{1,2}$'
    }).Count) { return $Key }
    $hash = [Security.Cryptography.SHA256]::Create()
    try { 'object-' + [BitConverter]::ToString($hash.ComputeHash([Text.Encoding]::UTF8.GetBytes($Key)),0,8).Replace('-','') }
    finally { $hash.Dispose() }
}

function Compare-MetadataRows($Source,$Restored) {
    $different = $false
    foreach ($id in @($Source.Rows.Keys) + @($Restored.Rows.Keys | Where-Object { !$Source.Rows.Contains($_) })) {
        $left = $Source.Rows[$id]
        $right = $Restored.Rows[$id]
        $row = if ($left) { $left } else { $right }
        $label = "$($row.Kind) object=$(Show-ObjectKey $row.Key)"
        if (!$left -or !$right) {
            $side = if ($left) { 'restored' } else { 'source' }
            Write-Host "DIFF $label missing=$side"
            $different = $true
            continue
        }
        foreach ($field in $groups[$row.Kind].Split(' ')) {
            $a = $left.Object.$field
            $b = $right.Object.$field
            if ([object]::Equals($a,$b)) { continue }
            if ($field -eq 'functiondef_md5') { $a = $left.Object.function_text; $b = $right.Object.function_text }
            $offset = 0
            while ($offset -lt ([string]$a).Length -and $offset -lt ([string]$b).Length -and
                ([string]$a)[$offset] -ceq ([string]$b)[$offset]) { $offset++ }
            Write-Host "DIFF $label field=$field first_different_offset=$offset source_length=$(([string]$a).Length) restored_length=$(([string]$b).Length)"
            Write-Host "  source=$(Show-FieldContext $a $offset) restored=$(Show-FieldContext $b $offset)"
            $different = $true
        }
    }
    if (!$different) {
        $before = @($Source.Rows.Values)
        $after = @($Restored.Rows.Values)
        for ($i = 0; $i -lt $before.Count; $i++) {
            if ([string]::Equals($before[$i].Key,$after[$i].Key,'Ordinal')) { continue }
            Write-Host "DIFF field=row_order kind=$($before[$i].Kind) row=$($i+1) source=$(Show-ObjectKey $before[$i].Key) restored=$(Show-ObjectKey $after[$i].Key)"
            $different = $true
            break
        }
    }
    $rawEqual = [string]::Equals($Source.Raw,$Restored.Raw,'Ordinal')
    Write-Host "METADATA original_projection_equal=$rawEqual"
    if (!$rawEqual -and !$different) { throw 'metadata-rendering-difference-unresolved' }
    return (!$different -and $rawEqual)
}

function Show-FieldContext($Value,[int]$Offset) {
    if ($null -eq $Value) { return '<null>' }
    $s = [string]$Value
    if ($Offset -eq $s.Length) { return '<end>' }
    # Reveal only reviewed SQL tokens and punctuation near the first difference.
    # Mask every other word, literal and comment, including synthesized test data.
    $allowed = ('CHECK NOT NULL NO INHERIT PRIMARY KEY UNIQUE FOREIGN REFERENCES MATCH FULL SIMPLE ' +
        'ON DELETE UPDATE CASCADE DEFAULT ANY ARRAY AND OR IS AS TRUE FALSE ACTIVE PENDING DISABLED ' +
        'character varying uuid text integer boolean timestamp with without time zone COLLATE C ' +
        'CREATE FUNCTION SET search_path TO pg_catalog LANGUAGE plpgsql TRIGGER BEFORE AFTER INSERT FOR EACH ROW ' +
        'EXECUTE INDEX USING btree UTF8 c i b O D A R').Split(' ')
    $pattern = '(?s)''(?:''''|[^''])*''|"(?:""|[^"])*"|/\*.*?\*/|--[^\r\n]*|[a-zA-Z_0-9]+|\s+|.'
    $pieces = foreach ($token in [regex]::Matches($s,$pattern)) {
        if ($token.Index + $token.Length -le $Offset) { continue }
        if ($token.Index -gt $Offset + 64) { break }
        $word = $token.Value
        if ($word -cin $allowed -or $word -cmatch '^[()\[\],.:=~<>+*-]$') { $word }
        elseif ($word -match '^\s+$') { ' ' }
        else { '<redacted>' }
    }
    return ($pieces -join '')
}

function Get-RetainedMetadataQuery([string]$SnapshotText) {
    $section = [regex]::Match($SnapshotText,'(?ms)^\\echo SNAPSHOT metadata\r?\n(.*?)^\\echo SNAPSHOT privileges\r?$')
    if (!$section.Success) { throw 'metadata-query-layout-invalid' }
    "BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY;`nSET LOCAL TIME ZONE 'UTC';`nSET LOCAL search_path = pg_catalog;`n" +
        $section.Groups[1].Value + 'COMMIT;'
}

function Test-RetainedV1Comparison($Run,[string]$Query) {
    try {
        Assert-Running $Run
        $source = ConvertTo-V1ConstraintSnapshot (Sql $Run $Run.Db boot $Query)
        Assert-Running $Run
        $restored = ConvertTo-V1ConstraintSnapshot (Sql $Run $Run.Restore boot $Query) -Restored -RequireRestoredCasts
    } catch {
        if ($_.Exception.Message -cnotin @('v1-constraint-definition-mismatch','v1-constraint-cardinality-mismatch')) { throw }
        Write-Host "DIFF reason=$($_.Exception.Message)"
        return $false
    }
    $equal = [string]::Equals($source,$restored,'Ordinal')
    Write-Host "METADATA verified_complete_pairs=3 canonical_projection_equal=$equal"
    $equal
}

function Invoke-OwnerDiagnostic {
    $revision = 'f00aad4645d26c5fee3ff5c3387b78908cc16d26'
    $repo = 'C:\Users\91883_fguq5ef\Documents\JARVIS-isolated'
    $marker = 'c42bcb6e-c451-4140-a4cb-b11e7cb88acc'
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    if ($identity.User.Value -cne 'S-1-5-21-890633225-1721427979-33934754-1003' -or
        $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'ordinary-owner-required' }
    Set-Location -LiteralPath $repo
    $head = & git.exe rev-parse HEAD
    if ($LASTEXITCODE -ne 0 -or $head -cne $revision) { throw 'revision-mismatch' }
    $runner = 'scripts/Invoke-IdentityPostgresAcceptance.ps1'
    $blob = & git.exe hash-object --path=$runner -- $runner
    if ($LASTEXITCODE -ne 0 -or $blob -cne '6e846ca7d579957421c6e0196a9f24771fb9b58c') { throw 'runner-mismatch' }
    . (Join-Path $repo $runner)
    $run = New-Run $repo
    $run.Marker = $marker
    $root = $run.Root
    $previousPid = 20360
    Verify-RetainedRun $run $revision $root ([guid]$marker) $previousPid
    $run.Lifecycle = 'stopped-verified'
    $run.OpenSsl = Join-Path (Split-Path (Split-Path $run.Git)) 'usr\bin\openssl.exe'
    foreach ($name in 'pg_ctl','postgres','pg_controldata','psql') {
        if ((Checked $run "$name version" (Pg $run $name) @('--version') 10) -notmatch '\(PostgreSQL\) 18\.7(?:\s|$)') {
            throw 'postgres-version-mismatch'
        }
    }
    if ($VerifyComparison) {
        $target = Split-Path -Parent $root
        $runnerHash = '2723DB92681F4EABE58CB2368B5C1DFF09F0989BBB244BE90DC48BF353C2BB2A'
        $sqlHash = '4F801BA7AA5A922C14D4C07949E15FB471B5EC3D620EDFAA5DFBE6EEDB0E6EC1'
        foreach ($file in @("identity-metadata-$runnerHash.ps1", "identity-metadata-$sqlHash.sql")) {
            $path = Join-Path $target $file
            Assert-Private $path $run.Sid -File
            $locked = [IO.File]::Open($path,'Open','Read','Read')
            try {
                $hash = (Get-FileHash -InputStream $locked -Algorithm SHA256).Hash
                if ($file -ceq "identity-metadata-$runnerHash.ps1" -and $hash -ceq $runnerHash) {
                    . $path
                } elseif ($file -ceq "identity-metadata-$sqlHash.sql" -and $hash -ceq $sqlHash) {
                    $query = Get-RetainedMetadataQuery (Get-Content -Raw -LiteralPath $path)
                } else { throw 'comparison-file-hash-mismatch' }
            } finally { $locked.Dispose() }
        }
    } else {
        $query = New-MetadataSql (Get-Content -Raw -LiteralPath 'scripts/tests/identity-postgres-snapshot.sql')
    }
    if ((Read-Host "Type DIAGNOSE to start retained run $marker on 15432, read metadata and stop") -cne 'DIAGNOSE') {
        throw 'owner-declined'
    }
    Verify-RetainedRun $run $revision $root ([guid]$marker) $previousPid
    Checked $run 'certificate chain and IP' $run.OpenSsl @('verify','-CAfile',"$root\ca.crt",
        '-purpose','sslserver','-verify_ip','127.0.0.1',"$root\server.crt") | Out-Null
    foreach ($cert in 'ca.crt','server.crt') {
        Checked $run 'certificate validity window' $run.OpenSsl @('x509','-in',"$root\$cert",'-noout','-checkend','600') | Out-Null
    }
    try {
        Add-Type -AssemblyName System.Security
        $bytes = [Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes("$root\recovery.dpapi"),
            [Text.Encoding]::ASCII.GetBytes($marker),[Security.Cryptography.DataProtectionScope]::CurrentUser)
        try { $run.Passwords.boot = (ConvertFrom-Json ([Text.Encoding]::UTF8.GetString($bytes))).boot }
        finally { [Array]::Clear($bytes,0,$bytes.Length) }
        if ($run.Passwords.boot -cnotmatch '^[A-Za-z0-9+/]{43}=$') { throw 'credential-format-invalid' }
        Start-Cluster $run
        if ($VerifyComparison) {
            $equal = Test-RetainedV1Comparison $run $query
        } else {
            Assert-Running $run
            $source = Read-MetadataRows (Sql $run $run.Db boot $query)
            Assert-Running $run
            $restored = Read-MetadataRows (Sql $run $run.Restore boot $query)
            $equal = Compare-MetadataRows $source $restored
        }
    } finally {
        $run.Passwords.Clear()
        try { if ($run.Lifecycle -eq 'running-verified') { Stop-Cluster $run } }
        finally { Write-Host "RETAIN lifecycle=$($run.Lifecycle) last_verified_pid=$($run.ServerPid)" }
    }
    if ($equal) { return 0 }
    return 2
}

if ($MyInvocation.InvocationName -ne '.') {
    try { exit (Invoke-OwnerDiagnostic) }
    catch {
        $message = $_.Exception.Message
        if ($message -cnotmatch '^[a-z]+(?:-[a-z]+)+$') { $message = 'diagnostic-operation-failed' }
        Write-Host "HOLD reason=$message"
        exit 1
    }
}
