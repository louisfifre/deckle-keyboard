# Runs the dictation checks on the emulator and films each one.
# Each check leaves <name>.mp4 (the emulator screen) and <name>.txt (its result)
# in checks/<date>/, which git ignores. How to run it: docs/emulator-checks.md.
param(
    [string]$Avd = 'phone37',
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8

$root = Split-Path $PSScriptRoot
$sdk = ((Get-Content "$root\local.properties" | Where-Object { $_ -like 'sdk.dir=*' }) -replace '^sdk\.dir=', '')
if (-not $env:ANDROID_AVD_HOME) { $env:ANDROID_AVD_HOME = Join-Path (Split-Path $sdk) 'avd' }
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "$(scoop prefix android-studio)\jbr" }
$adb = "$sdk\platform-tools\adb.exe"
$pkg = 'local.apps.dictation'
$out = Join-Path $root "checks\$(Get-Date -Format 'yyyy-MM-ddTHH-mm-ss')"
New-Item -ItemType Directory -Force $out | Out-Null

function Adb { & $adb -e @args }
function Shell([string]$command) { (& $adb -e shell $command) -join "`n" }

if (-not $SkipBuild) {
    Push-Location $root
    try { .\gradlew.bat -q :dictation:assembleDebug; if ($LASTEXITCODE) { throw 'build failed' } } finally { Pop-Location }
}

# The script starts its own emulator, always with -no-audio: the PC's microphone is never used.
if ((& $adb devices) -match '^emulator-') { throw 'An emulator is already running: close it, the script starts its own with -no-audio.' }
Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd', $Avd, '-no-audio', '-no-window', '-no-boot-anim', '-no-snapshot-save' `
    -WindowStyle Hidden -RedirectStandardOutput "$out\emulator.log" -RedirectStandardError "$out\emulator-errors.log" | Out-Null
Adb wait-for-device
while ((Shell 'getprop sys.boot_completed').Trim() -ne '1') { Start-Sleep 2 }

try {
    Adb install -r -g "$root\dictation\build\outputs\apk\debug\dictation-debug.apk" | Out-Null
    Shell 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put global stay_on_while_plugged_in 0' | Out-Null
    Adb logcat -c

    # The centre of the first node on screen whose text matches, as "x y".
    function Find-Text([string]$pattern) {
        for ($i = 0; $i -lt 5; $i++) {
            Shell 'uiautomator dump /sdcard/ui.xml' | Out-Null
            $xml = [xml]((Adb exec-out cat /sdcard/ui.xml) -join "`n")
            $node = $xml.SelectNodes('//node') | Where-Object { $_.text -match $pattern } | Select-Object -First 1
            if ($node -and $node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
                return "$(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)"
            }
            Start-Sleep 1
        }
        throw "nothing on screen matches '$pattern'"
    }
    function Tap([string]$pattern) { Shell "input tap $(Find-Text $pattern)" | Out-Null }
    function Open-App { Shell "am start -W -n $pkg/.MainActivity" | Out-Null; Start-Sleep 2 }

    # The newest take: its name, its seconds of sound by file size, and its seconds by header.
    function Get-Take {
        $name = (Shell "run-as $pkg ls -t files/takes").Split("`n")[0].Trim()
        $size = [long](Shell "run-as $pkg stat -c %s files/takes/$name")
        $data = [long]((Shell "run-as $pkg od -An -tu4 -j40 -N4 files/takes/$name").Trim())
        [pscustomobject]@{ Name = $name; FileSeconds = [math]::Round(($size - 44) / 32000, 2); HeaderSeconds = [math]::Round($data / 32000, 2) }
    }
    function Test-Recording { (Shell "dumpsys activity services $pkg/.RecordingService") -match 'ServiceRecord' }

    $results = [ordered]@{}
    # Films one check: $body returns its result lines and whether it passed.
    function Invoke-Check([string]$name, [scriptblock]$body) {
        Write-Host "check: $name"
        $video = Start-Process $adb -ArgumentList '-e', 'shell', 'screenrecord', '--size', '540x1200', '--bit-rate', '1000000', "/sdcard/$name.mp4" `
            -WindowStyle Hidden -PassThru
        Start-Sleep 1
        try { $passed, $lines = & $body } catch { $passed = $false; $lines = @("error: $_") }
        Shell 'pkill -INT screenrecord' | Out-Null
        $video.WaitForExit(15000) | Out-Null
        Start-Sleep 1
        Adb pull "/sdcard/$name.mp4" "$out\$name.mp4" | Out-Null
        Shell "rm /sdcard/$name.mp4" | Out-Null
        $verdict = if ($passed) { 'PASS' } else { 'FAIL' }
        @("$name : $verdict") + $lines | Set-Content "$out\$name.txt"
        $results[$name] = $verdict
    }

    Invoke-Check 'locked-and-doze' {
        Open-App
        Tap '^Commencer$'; $start = Get-Date
        Start-Sleep 2
        Shell 'input keyevent KEYCODE_SLEEP' | Out-Null
        $idle = Shell 'dumpsys battery unplug; dumpsys deviceidle force-idle'
        Start-Sleep 20
        $state = Shell 'dumpsys deviceidle get deep'
        Shell 'dumpsys deviceidle unforce; dumpsys battery reset; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
        Start-Sleep 2
        Tap '^Arrêter$'; $elapsed = ((Get-Date) - $start).TotalSeconds
        Start-Sleep 1
        $take = Get-Take
        $ok = ($state.Trim() -eq 'IDLE') -and ($take.HeaderSeconds -gt $elapsed - 1.5) -and ($take.HeaderSeconds -le $elapsed + 0.5)
        $ok, "doze: $($idle.Trim()) / deep state after 20 s: $($state.Trim())", "take $($take.Name): $($take.HeaderSeconds) s written for $([math]::Round($elapsed, 2)) s between the two taps"
    }

    Invoke-Check 'stop-from-notification' {
        Open-App
        Tap '^Commencer$'
        Start-Sleep 8
        Shell 'cmd statusbar expand-notifications' | Out-Null
        Start-Sleep 2
        Tap '^(Arrêter|ARRÊTER)$'
        Start-Sleep 2
        Shell 'cmd statusbar collapse' | Out-Null
        $take = Get-Take; $running = Test-Recording
        ($take.HeaderSeconds -eq $take.FileSeconds -and $take.HeaderSeconds -gt 7 -and -not $running),
            "take $($take.Name): header $($take.HeaderSeconds) s, file $($take.FileSeconds) s", "service still running: $running"
    }

    Invoke-Check 'stop-from-app' {
        Open-App
        Tap '^Commencer$'
        Start-Sleep 6
        Tap '^Arrêter$'
        Start-Sleep 2
        $take = Get-Take; $running = Test-Recording
        ($take.HeaderSeconds -eq $take.FileSeconds -and $take.HeaderSeconds -gt 5 -and -not $running),
            "take $($take.Name): header $($take.HeaderSeconds) s, file $($take.FileSeconds) s", "service still running: $running"
    }

    Invoke-Check 'killed-mid-take' {
        Open-App
        Tap '^Commencer$'
        Start-Sleep 10
        Shell "am force-stop $pkg" | Out-Null
        Start-Sleep 1
        $killed = Get-Take
        Open-App
        $repaired = Get-Take
        ($killed.HeaderSeconds -eq 0 -and $killed.FileSeconds -gt 9 -and $repaired.HeaderSeconds -eq $killed.FileSeconds),
            "after the kill: $($killed.Name) holds $($killed.FileSeconds) s of sound, header says $($killed.HeaderSeconds) s",
            "after reopening: header says $($repaired.HeaderSeconds) s"
    }

    Invoke-Check 'playback' {
        Open-App
        $uid = ((Shell "cmd package list packages -U $pkg") -replace '.*uid:', '').Trim()
        Tap ' · [0-9]+(:[0-9]{2}){2}$'
        Start-Sleep 3
        $playing = (Shell 'dumpsys audio') -split "`n" | Where-Object { $_ -match "u/pid:$uid/" -and $_ -match 'state:started' }
        Tap ' · [0-9]+(:[0-9]{2}){2}$'
        Start-Sleep 1
        $after = (Shell 'dumpsys audio') -split "`n" | Where-Object { $_ -match "u/pid:$uid/" -and $_ -match 'state:started' }
        ([bool]$playing -and -not $after), "player started after the first touch: $([bool]$playing)", "player still started after the second touch: $([bool]$after)"
    }

    Adb logcat -d -s Dictation AndroidRuntime:E | Set-Content "$out\logcat.txt"
}
finally {
    Adb emu kill | Out-Null
}

$results.GetEnumerator() | ForEach-Object { "$($_.Key): $($_.Value)" }
Get-ChildItem "$out\*.mp4" | ForEach-Object { '{0}  {1:N1} MB' -f $_.FullName, ($_.Length / 1MB) }
if ($results.Values -contains 'FAIL') { exit 1 }
