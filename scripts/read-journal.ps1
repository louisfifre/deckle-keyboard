<#
.SYNOPSIS
    Decrypt a received event log of the app and print it.
.DESCRIPTION
    The app seals its event log with age to the maintainer's public key. This script decrypts
    it with the age CLI and writes the plain text to standard output, nothing else.

    Without -Path it takes the newest deckle-keyboard-log*.age in the Downloads folder.
    The default identity is protected by a passphrase that age asks for on a console. So,
    unless -Here is given, age runs in a new visible console window where the passphrase is
    typed; with -Here it runs in the current console.
#>
[CmdletBinding()]
param(
    [string]$Path,
    [string]$Identity = (Join-Path $HOME '.age/any-sync-backup.key.age'),
    [switch]$Here
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not $Path) {
    $downloads = $null
    try { $downloads = (New-Object -ComObject Shell.Application).NameSpace('shell:Downloads').Self.Path } catch { }
    if (-not $downloads) { $downloads = Join-Path $HOME 'Downloads' }
    $found = if (Test-Path -LiteralPath $downloads) {
        Get-ChildItem -LiteralPath $downloads -Filter 'deckle-keyboard-log*.age' -File |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
    }
    if (-not $found) { throw "No deckle-keyboard-log*.age file in $downloads" }
    $Path = $found.FullName
}

if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "Log not found: $Path" }
if (-not (Test-Path -LiteralPath $Identity -PathType Leaf)) { throw "Identity not found: $Identity" }
if (-not (Get-Command age -ErrorAction SilentlyContinue)) { throw 'age is not on PATH' }

$Path = (Resolve-Path -LiteralPath $Path).ProviderPath
$Identity = (Resolve-Path -LiteralPath $Identity).ProviderPath

if ($Here) {
    & age --decrypt -i $Identity $Path
    if ($LASTEXITCODE -ne 0) { throw "age failed (code $LASTEXITCODE)" }
    return
}

$outFile = Join-Path ([IO.Path]::GetTempPath()) ([IO.Path]::GetRandomFileName())
$errFile = Join-Path ([IO.Path]::GetTempPath()) ([IO.Path]::GetRandomFileName())
try {
    $age = (Get-Command age -CommandType Application | Select-Object -First 1).Source
    $process = Start-Process -FilePath $age -ArgumentList @('--decrypt', '-i', "`"$Identity`"", "`"$Path`"") `
        -Wait -PassThru -WindowStyle Normal -RedirectStandardOutput $outFile -RedirectStandardError $errFile
    if ($process.ExitCode -ne 0) {
        $message = (Get-Content -LiteralPath $errFile -Raw -ErrorAction SilentlyContinue)
        throw "age failed (code $($process.ExitCode)): $message"
    }
    [Console]::Out.Write([IO.File]::ReadAllText($outFile))
}
finally {
    Remove-Item -LiteralPath $outFile, $errFile -Force -ErrorAction SilentlyContinue
}
