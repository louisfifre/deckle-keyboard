<#
.SYNOPSIS
    Write CHANGELOG.md from the commit history.
.DESCRIPTION
    One section per version tag (dictation-vX.Y.Z), newest first, in the Keep a Changelog
    format. Only the commits a user notices are listed: feat under Added, fix under Fixed,
    perf under Changed. Plain git log, no network.
    Without -Apply the document is printed; -NotesFor prints the section of one version, as
    release notes, and -Since makes that section cover every version after the one it names.
#>
[CmdletBinding()]
param(
    # Write CHANGELOG.md at the repository root.
    [switch]$Apply,

    # Print only this version's section (for example 0.11.0), without the document header.
    [string]$NotesFor,

    # With -NotesFor: start the section after this version (for example 0.10.1) instead of
    # after the version just before.
    [string]$Since
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$tagPrefix = 'dictation-v'
$groups = [ordered]@{ feat = 'Added'; perf = 'Changed'; fix = 'Fixed' }

function Invoke-Git {
    $output = & git -C $root @args
    if ($LASTEXITCODE -ne 0) { throw "git $($args -join ' ') failed (code $LASTEXITCODE)" }
    $output
}

# Compare links only for GitHub, whose URL scheme is known.
$remote = (& git -C $root remote get-url origin 2>$null)
$gitHub = if ($remote -match 'github\.com[:/](?<path>[^/]+/[^/]+?)(\.git)?$') { "https://github.com/$($Matches.path)" }

$tags = @(Invoke-Git tag --list "$tagPrefix*" |
    Where-Object { $_ -match "^$tagPrefix\d+\.\d+\.\d+$" } |
    Sort-Object { [version]($_.Substring($tagPrefix.Length)) })

function Format-Section([string]$Version, [string]$Previous, [string]$Range, [string]$Date) {
    $subjects = @(Invoke-Git log --no-merges --reverse '--format=%s' $Range)
    $byGroup = @{}
    foreach ($subject in $subjects) {
        if ($subject -cnotmatch '^(?<type>[a-z]+)(\([^)]+\))?(?<bang>!)?:\s+(?<text>.+)$') { continue }
        $group = $groups[$Matches.type]
        if (-not $group) { continue }
        $text = $Matches.text
        $line = '- ' + [char]::ToUpper($text[0]) + $text.Substring(1)
        if (-not $byGroup.Contains($group)) { $byGroup[$group] = [System.Collections.Generic.List[string]]::new() }
        $byGroup[$group].Add($line)
    }

    $tag = "$tagPrefix$Version"
    $heading = if (-not $Version) { '## [Unreleased]' }
        elseif ($gitHub -and $Previous) { "## [$Version]($gitHub/compare/$Previous...$tag) - $Date" }
        elseif ($gitHub) { "## [$Version]($gitHub/releases/tag/$tag) - $Date" }
        else { "## [$Version] - $Date" }
    $lines = @($heading)
    foreach ($group in $groups.Values) {
        if ($byGroup.Contains($group)) { $lines += @('', "### $group", '') + $byGroup[$group] }
    }
    [pscustomobject]@{ Text = $lines -join "`n"; Empty = $byGroup.Count -eq 0 }
}

function Get-TagSection([int]$Index, [string]$From) {
    $tag = $tags[$Index]
    $previous = if ($From) { $From } elseif ($Index -gt 0) { $tags[$Index - 1] } else { $null }
    $range = if ($previous) { "$previous..$tag" } else { $tag }
    $date = (Invoke-Git log -1 '--format=%cs' "$tag^{commit}")
    Format-Section $tag.Substring($tagPrefix.Length) $previous $range $date
}

if ($NotesFor) {
    $index = [array]::IndexOf($tags, "$tagPrefix$($NotesFor.TrimStart('v'))")
    if ($index -lt 0) { throw "No tag $tagPrefix${NotesFor}: a version is noted with its tag at the merge into main." }
    $from = if ($Since) { "$tagPrefix$($Since.TrimStart('v'))" }
    if ($from -and $tags -notcontains $from) { throw "No tag ${from}." }
    (Get-TagSection $index $from).Text
    return
}

$sections = @()
$sinceLast = if ($tags.Count) { "$($tags[-1])..HEAD" } else { 'HEAD' }
$unreleased = Format-Section $null $null $sinceLast $null
if (-not $unreleased.Empty) { $sections += $unreleased.Text }
for ($i = $tags.Count - 1; $i -ge 0; $i--) { $sections += (Get-TagSection $i).Text }

$document = (@(
    '# Changelog'
    ''
    'All notable changes to Deckle Keyboard are recorded here.'
    ''
    'The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project'
    'adheres to [Semantic Versioning](https://semver.org/). This file is generated from the commit'
    'history by `scripts/changelog.ps1`; do not edit it by hand.'
) + ($sections | ForEach-Object { ''; $_ })) -join "`n"
$document += "`n"

if (-not $Apply) { $document; return }
$path = Join-Path $root 'CHANGELOG.md'
[IO.File]::WriteAllText($path, $document, [Text.UTF8Encoding]::new($false))
Write-Host "Wrote $path"
