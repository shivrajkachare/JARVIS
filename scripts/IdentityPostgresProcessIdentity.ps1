$ErrorActionPreference = 'Stop'

if (-not ('Jarvis.WindowsCommandLine' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class JarvisWindowsCommandLine {
    [DllImport("shell32.dll", SetLastError = true)]
    private static extern IntPtr CommandLineToArgvW([MarshalAs(UnmanagedType.LPWStr)] string commandLine, out int count);
    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr memory);

    public static string[] Split(string commandLine) {
        int count;
        IntPtr values = CommandLineToArgvW(commandLine, out count);
        if (values == IntPtr.Zero) throw new ArgumentException("Unparseable process command line.");
        try {
            string[] result = new string[count];
            for (int i = 0; i < count; i++) {
                IntPtr value = Marshal.ReadIntPtr(values, i * IntPtr.Size);
                result[i] = Marshal.PtrToStringUni(value);
            }
            return result;
        } finally { LocalFree(values); }
    }
}
'@
}

function ConvertTo-CanonicalWindowsPath([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { throw 'Empty process path.' }
    $normalized = $Path.Replace('/', '\')
    [IO.Path]::GetFullPath($normalized).TrimEnd('\')
}

function Test-PostgresCommandLineIdentity {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$CommandLine,
        [Parameter(Mandatory)][string]$ExecutablePath,
        [Parameter(Mandatory)][string]$ExpectedExecutable,
        [Parameter(Mandatory)][string]$ExpectedDataDirectory
    )

    $argv = [JarvisWindowsCommandLine]::Split($CommandLine)
    if ($argv.Count -lt 3) { throw "Incomplete PostgreSQL command line ($($argv.Count) arguments)." }
    $exe = ConvertTo-CanonicalWindowsPath $ExecutablePath
    $expectedExe = ConvertTo-CanonicalWindowsPath $ExpectedExecutable
    $commandExe = ConvertTo-CanonicalWindowsPath $argv[0]
    if ($exe -ine $expectedExe -or $commandExe -ine $expectedExe) {
        throw 'PostgreSQL executable identity mismatch.'
    }

    $dataIndexes = @()
    for ($i = 1; $i -lt $argv.Count; $i++) {
        if ($argv[$i] -eq '-D' -or $argv[$i] -eq '--data-directory') { $dataIndexes += $i }
    }
    if ($dataIndexes.Count -ne 1 -or $dataIndexes[0] + 1 -ge $argv.Count) {
        throw 'PostgreSQL data-directory argument is missing or ambiguous.'
    }
    $data = ConvertTo-CanonicalWindowsPath $argv[$dataIndexes[0] + 1]
    $expectedData = ConvertTo-CanonicalWindowsPath $ExpectedDataDirectory
    if ($data -ine $expectedData) { throw 'PostgreSQL data-directory identity mismatch.' }
    return $true
}
