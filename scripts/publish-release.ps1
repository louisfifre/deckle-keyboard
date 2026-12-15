<#
.SYNOPSIS
    Build the release APK and publish it as a GitHub release.
.DESCRIPTION
    Releases the version main carries: the versionName of dictation/build.gradle.kts, raised at
    the merge into main, whose tag dictation-vX.Y.Z is on HEAD. The script never raises a
    version, so a GitHub release repeats the version of the code, never another.

    Without -Publish it builds the APK, checks the key that signs it and writes the release
    notes, all under build/release/, and sends nothing.
    With -Publish it also uploads the APK and its SHA-256 as a GitHub release, read back and
    checked by name and size; then the release is made public, CHANGELOG.md is written,
    committed and pushed with main.
    With -Publish -Draft the release stays a draft that only the repository's owner sees.

    Needs the build setup of AGENTS.md, and gh signed in to the repository's account.
#>
[CmdletBinding()]
param(
    [switch]$Publish,
    [switch]$Draft
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

# The key that signs the app installed on the maintainer's phone. Android updates an installed
# app only from an APK signed by the same key; another key means uninstalling, which erases
# the dictations kept on the phone. A machine whose key differs cannot publish.
$expectedSigner = '092e30063c53471e19fe0011d088f0b970806417fe2b87df835c0efb93e18b81'

function Invoke-Native([string]$What) {
    if ($LASTEXITCODE -ne 0) { throw "$What failed (code $LASTEXITCODE)" }
}

$gradleFile = Get-Content (Join-Path $root 'dictation/build.gradle.kts') -Raw
if ($gradleFile -notmatch 'versionName = "(?<version>\d+\.\d+\.\d+)"') { throw 'No versionName in dictation/build.gradle.kts' }
$version = $Matches.version
$tag = "dictation-v$version"
$headTags = @(& git -C $root tag --points-at HEAD); Invoke-Native 'git tag'
if ($headTags -notcontains $tag) { throw "HEAD does not carry ${tag}: a version is released from the commit of its merge into main." }
Write-Host "Deckle Keyboard $version ($tag)"

$owner = $null
if ($Publish) {
    if (@(& git -C $root status --porcelain).Count) { throw 'The working tree has changes: commit or drop them first.' }
    if ((& git -C $root branch --show-current) -ne 'main') { throw 'A release is cut from main.' }
    & git -C $root fetch -q github main --tags; Invoke-Native 'git fetch'
    if ((& git -C $root rev-parse HEAD) -ne (& git -C $root rev-parse github/main)) { throw 'main is not in step with github/main: push or pull first.' }
    $remote = & git -C $root remote get-url github
    if ($remote -notmatch 'github\.com[:/](?<path>[^/]+/[^/]+?)(\.git)?$') { throw "the remote github is not on GitHub: $remote" }
    $owner = $Matches.path
    & git -C $root ls-remote --exit-code --tags github "refs/tags/$tag" *> $null
    if ($LASTEXITCODE -ne 0) { throw "$tag is not on GitHub: push the tag first." }
    & gh auth status --hostname github.com *> $null; Invoke-Native 'gh auth status'
    & gh release view $tag --repo $owner *> $null
    if ($LASTEXITCODE -eq 0) { throw "A GitHub release $tag already exists in $owner; look at it on GitHub, this script never replaces one." }
}

$out = Join-Path $root 'build/release'
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
$null = New-Item -ItemType Directory $out

Write-Host 'Build the release APK'
Push-Location $root
try { & .\gradlew.bat --quiet :dictation:assembleRelease '-Pchip=false'; Invoke-Native 'gradlew assembleRelease' }
finally { Pop-Location }
$apkName = "deckle-keyboard-$version.apk"
$apk = Join-Path $out $apkName
Copy-Item (Join-Path $root 'dictation/build/outputs/apk/release/dictation-release.apk') $apk

# A published APK holds free software only. Qualcomm's runtime, which is closed, is in a build
# only when it is asked for with -Pchip=true, for the maintainer's own phone.
Write-Host 'Check that it carries no closed library'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($apk)
try { $closed = @($archive.Entries | Where-Object { $_.FullName -match '/libQnn|^assets/licenses/qualcomm/' }) } finally { $archive.Dispose() }
if ($closed.Count) { throw "The APK carries Qualcomm's runtime ($($closed[0].FullName)): a release is built without it." }

Write-Host 'Check the key that signs it'
$sdk = (Get-Content (Join-Path $root 'local.properties') | Where-Object { $_ -match '^sdk\.dir=' }) -replace '^sdk\.dir=', '' -replace '\\\\', '\' -replace '\\:', ':'
$buildTools = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory | Sort-Object { [version]($_.Name -replace '-.*', '') } | Select-Object -Last 1
$certificate = & (Join-Path $buildTools.FullName 'apksigner.bat') verify --print-certs $apk; Invoke-Native 'apksigner verify'
$signer = ($certificate | Select-String 'certificate SHA-256 digest: (\w+)' | Select-Object -First 1).Matches.Groups[1].Value
if ($signer -ne $expectedSigner) { throw "The APK is signed by the key $signer, not by the key of the installed app ($expectedSigner)." }
Write-Host 'Signed by the key of the installed app'

$hash = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLowerInvariant()
$shaFile = "$apk.sha256"
Set-Content $shaFile "$hash *$apkName" -Encoding ascii -NoNewline

# The notes tell what changed since the last published release, the one people have; the
# first release has nothing to compare with, and the README tells what the app does.
$lastRelease = $null
if ($Publish) {
    $lastRelease = & gh release list --repo $owner --exclude-drafts --limit 1 --json tagName --jq '.[0].tagName'
    Invoke-Native 'gh release list'
}
$section = if ($Publish -and -not $lastRelease) {
    'The first release of Deckle Keyboard. The README tells what it does and how to install it.'
} else {
    $since = if ($lastRelease) { @{ Since = $lastRelease -replace '^dictation-v', '' } } else { @{} }
    $text = (& (Join-Path $PSScriptRoot 'changelog.ps1') -NotesFor $version @since) -join "`n"
    # The heading repeats the release's title: GitHub shows the notes under it.
    $text = (($text -split "`n" | Select-Object -Skip 1) -join "`n").Trim()
    if ($text) { $text } else { "No change you would notice since $lastRelease." }
}
$notes = Join-Path $out 'release-notes.md'
Set-Content $notes $section -Encoding utf8
Write-Host "Built $apk ($([math]::Round((Get-Item $apk).Length / 1MB, 1)) MB), sha256 $hash"

if (-not $Publish) {
    Write-Host 'Nothing was sent. To publish: scripts/publish-release.ps1 -Publish'
    return
}

$headSha = & git -C $root rev-parse HEAD
Write-Host "Upload the release $tag to $owner as a draft"
& gh release create $tag $apk $shaFile --repo $owner --title "Deckle Keyboard $version" --target $headSha --notes-file $notes --draft
Invoke-Native 'gh release create'
$release = (& gh release view $tag --repo $owner --json isDraft,assets,url) -join "`n" | ConvertFrom-Json
Invoke-Native 'gh release view'
foreach ($file in @($apk, $shaFile)) {
    $asset = $release.assets | Where-Object name -eq (Split-Path -Leaf $file)
    if (-not $asset -or $asset.size -ne (Get-Item $file).Length) { throw "The draft's $(Split-Path -Leaf $file) is missing or of another size; the draft stays hidden: $($release.url)" }
}

if ($Draft) {
    Write-Host "Draft uploaded and checked; only the repository's owner sees it: $($release.url)"
    return
}

& gh release edit $tag --repo $owner --draft=false --latest; Invoke-Native 'gh release edit'
Write-Host "Released: https://github.com/$owner/releases/tag/$tag"

& (Join-Path $PSScriptRoot 'changelog.ps1') -Apply
if (@(& git -C $root status --porcelain -- CHANGELOG.md).Count) {
    & git -C $root add -- CHANGELOG.md; Invoke-Native 'git add'
    & git -C $root commit -q -m "docs(changelog): record $version"; Invoke-Native 'git commit'
    & git -C $root push -q origin main; Invoke-Native 'git push origin'
    & git -C $root push -q github main; Invoke-Native 'git push github'
    Write-Host 'CHANGELOG.md committed and pushed with main'
}
