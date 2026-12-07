# Runs the dictation checks on the emulator and films each one.
# Each check leaves <name>.mp4 (the emulator screen) and <name>.txt (its result)
# in checks/<date>/, which git ignores. How to run it: docs/emulator-checks.md.
param(
    [string]$Avd = 'phone37',
    [switch]$SkipBuild,
    # A folder holding the speech model's files (see parakeet::MODEL_FILES), pushed to the
    # emulator when it lacks them; without it, the app downloads them itself.
    [string]$ModelDir,
    [string[]]$Only
)
$ErrorActionPreference = 'Stop'
$Only = $Only -split ',' | Where-Object { $_ }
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
. "$PSScriptRoot\speech-check.ps1"

if (-not $SkipBuild) {
    Push-Location $root
    try { .\gradlew.bat -q :dictation:assembleDebug; if ($LASTEXITCODE) { throw 'build failed' } } finally { Pop-Location }
}

# The script starts its own emulator, always with -no-audio: the PC's microphone is never used.
if ((& $adb devices) -match '^emulator-') { throw 'An emulator is already running: close it, the script starts its own with -no-audio.' }
Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd', $Avd, '-memory', '4096', '-no-audio', '-no-window', '-no-boot-anim', '-no-snapshot-save' `
    -WindowStyle Hidden -RedirectStandardOutput "$out\emulator.log" -RedirectStandardError "$out\emulator-errors.log" | Out-Null
Adb wait-for-device
while ((Shell 'getprop sys.boot_completed').Trim() -ne '1') { Start-Sleep 2 }

try {
    Adb install -r -g "$root\dictation\build\outputs\apk\debug\dictation-debug.apk" | Out-Null
    # A dictation left from an earlier run would be transcribed first and delay the checks.
    Shell "run-as $pkg sh -c 'rm -rf files/dictations files/test-microphone.wav'" | Out-Null
    Shell 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put global stay_on_while_plugged_in 0; cmd uimode night no' | Out-Null
    Adb logcat -c

    # The first node on screen whose text, or label for a screen reader, matches.
    function Find-Node([string]$pattern) {
        $deadline = (Get-Date).AddSeconds(90)
        while ((Get-Date) -lt $deadline) {
            Shell 'rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml' | Out-Null
            $dump = (Adb exec-out cat /sdcard/ui.xml) -join "`n"
            if ($dump -match '<hierarchy') {
                $nodes = ([xml]$dump).SelectNodes('//node')
                $node = $nodes | Where-Object { $_.text -match $pattern -or $_.'content-desc' -match $pattern } | Select-Object -First 1
                if ($node) { return $node }
                # A slow emulator says "<app> isn't responding" over the screen: wait for it.
                $wait = $nodes | Where-Object { $_.text -eq 'Wait' } | Select-Object -First 1
                if ($wait -and ($nodes | Where-Object { $_.text -match "isn't responding$" })) {
                    $null = $wait.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]'
                    Shell "input tap $(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)" | Out-Null
                }
            }
            Start-Sleep 1
        }
        throw "nothing on screen matches '$pattern'"
    }
    # The centre of that node, as "x y".
    function Find-Text([string]$pattern) {
        $null = (Find-Node $pattern).bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]'
        "$(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)"
    }
    function Tap([string]$pattern) { Shell "input tap $(Find-Text $pattern)" | Out-Null }
    # A slow emulator can show "<app> isn't responding" over every screen: closed first.
    function Open-App { Shell "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS; am start -W -n $pkg/.MainActivity" | Out-Null; Start-Sleep 2 }

    # The newest dictation's file: its name, its rate, its seconds of sound by file size, and its seconds by header.
    function Get-Dictation {
        # The newest sound: its text's journal lies beside it, and is often newer.
        $name = ((Shell "run-as $pkg ls -t files/dictations").Split("`n") | Where-Object { $_.Trim() -like '*.wav' } | Select-Object -First 1).Trim()
        $size = [long](Shell "run-as $pkg stat -c %s files/dictations/$name")
        $rate, $bytesPerSecond = (Shell "run-as $pkg od -An -tu4 -j24 -N8 files/dictations/$name").Trim() -split '\s+' | ForEach-Object { [long]$_ }
        $data = [long]((Shell "run-as $pkg od -An -tu4 -j40 -N4 files/dictations/$name").Trim())
        [pscustomobject]@{
            Name = $name; Rate = $rate
            FileSeconds = [math]::Round(($size - 44) / $bytesPerSecond, 2); HeaderSeconds = [math]::Round($data / $bytesPerSecond, 2)
        }
    }
    # The dump can also name another app's service (its "Last ANR service"): only this one counts.
    function Test-Recording { (Shell "dumpsys activity services $pkg/.RecordingService") -match "ServiceRecord\{\S+ \S+ $([regex]::Escape($pkg))/\.RecordingService" }
    function Get-Notifications { ((Shell 'dumpsys notification --noredact') -split "`n" | Where-Object { $_ -match 'android\.(title|text)=' }) -join "`n" }
    # Once stopped, the service stays until the text of what was said is made, then ends: true
    # when it still runs after 30 s.
    function Test-StillRunning {
        for ($i = 0; $i -lt 30; $i++) { if (-not (Test-Recording)) { return $false }; Start-Sleep 1 }
        $true
    }

    $results = [ordered]@{}
    # Films one check: $body returns its result lines and whether it passed.
    function Invoke-Check([string]$name, [scriptblock]$body) {
        if ($Only -and $name -notin $Only) { return }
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

    # The screen in light and dark, idle and recording; the video shows the button start and stop.
    function Save-Screen([string]$shot) {
        Shell "screencap -p /sdcard/$shot.png" | Out-Null
        Adb pull "/sdcard/$shot.png" "$out\screen-$shot.png" | Out-Null
        Shell "rm /sdcard/$shot.png" | Out-Null
    }
    # The model first: without it the screen offers only its download, and no dictation starts.
    # The emulator has no voice: a debuggable build plays files/test-microphone.wav as its
    # microphone, in real time. The dictation is spoken by Windows' French voice.

    # The model: pushed from the PC when -ModelDir is given, otherwise downloaded by the app.
    $modelOnPhone = "/sdcard/Android/data/$pkg/files/model"
    function Install-Model {
        Open-App
        if ($ModelDir) {
            foreach ($line in (Get-Content "$root\rust\dictation-core\src\parakeet.rs" | Select-String '^\s*\("([^"]+)", ([\d_]+)\),' )) {
                $path, $size = $line.Matches[0].Groups[1].Value, [long]($line.Matches[0].Groups[2].Value -replace '_', '')
                if ((Shell "stat -c %s $modelOnPhone/$path 2>/dev/null").Trim() -ne "$size") {
                    Shell "mkdir -p $modelOnPhone/$(Split-Path $path -Parent)" | Out-Null
                    Adb push "$ModelDir\$path" "$modelOnPhone/$path" | Out-Null
                }
            }
            return 'pushed from the PC'
        }
        $started = Get-Date
        try { Tap '^Download speech model' } catch { return 'already on the emulator' }
        while (((Get-Date) - $started).TotalMinutes -lt 60) {
            Start-Sleep 15
            try { Find-Node '^(Download speech model|Downloading)' | Out-Null } catch { return "downloaded by the app in $([math]::Round(((Get-Date) - $started).TotalMinutes, 1)) min" }
        }
        throw 'the model was not downloaded within an hour'
    }
    function Test-ModelWhole {
        foreach ($line in (Get-Content "$root\rust\dictation-core\src\parakeet.rs" | Select-String '^\s*\("([^"]+)", ([\d_]+)\),' )) {
            $path, $size = $line.Matches[0].Groups[1].Value, [long]($line.Matches[0].Groups[2].Value -replace '_', '')
            if ((Shell "stat -c %s $modelOnPhone/$path 2>/dev/null").Trim() -ne "$size") { return $false }
        }
        $true
    }

    Invoke-Check 'model-download' {
        if ($ModelDir) { return $true, 'skipped: the model is pushed from the PC' }
        $percent = { try { if ((Find-Node '^Downloading: ').text -match '(\d+)%') { [int]$Matches[1] } } catch { $null } }
        $says = { param($pattern, [int]$minutes = 1)
            $deadline = (Get-Date).AddMinutes($minutes)
            do { try { if (Find-Node $pattern) { return $true } } catch {} } while ((Get-Date) -lt $deadline)
            $false
        }
        Shell "rm -rf $modelOnPhone; settings put global download_manager_recommended_max_bytes_over_mobile 100000000; svc wifi disable" | Out-Null
        Start-Sleep 5
        Open-App
        Tap '^Download speech model'
        $wifiTold = & $says '(?m)^Waiting for Wi-Fi' 15
        $held = & $percent
        Shell 'svc wifi enable' | Out-Null
        $movingTold = & $says ' MB/s$'
        $deadline = (Get-Date).AddMinutes(15)
        while ((& $percent) -lt 10 -and (Get-Date) -lt $deadline) { Start-Sleep 2 }
        Shell 'svc wifi disable; svc data disable' | Out-Null
        Start-Sleep 10
        $cut = & $percent
        $waitTold = & $says '(?m)^Waiting for (the network|Wi-Fi)'
        Start-Sleep 10
        Shell 'svc wifi enable; svc data enable' | Out-Null
        Start-Sleep 15
        $resumed = & $percent
        Shell 'input keyevent KEYCODE_SLEEP; dumpsys battery unplug; dumpsys deviceidle force-idle' | Out-Null
        Start-Sleep 45
        $deep = (Shell 'dumpsys deviceidle get deep').Trim()
        Shell 'dumpsys deviceidle unforce; dumpsys battery reset' | Out-Null
        Open-App
        $afterSleep = & $percent
        Shell "am force-stop $pkg" | Out-Null
        Start-Sleep 30
        Open-App
        $afterKill = & $percent
        Shell 'settings delete global download_manager_recommended_max_bytes_over_mobile' | Out-Null
        $deadline = (Get-Date).AddMinutes(60)
        while ($null -ne (& $percent) -and (Get-Date) -lt $deadline) { Start-Sleep 10 }
        $whole = Test-ModelWhole
        $ok = $wifiTold -and $held -le 6 -and $movingTold -and $waitTold -and $resumed -ge $cut -and $deep -eq 'IDLE' -and
            $afterSleep -gt $resumed -and ($null -eq $afterKill -or $afterKill -gt $afterSleep) -and $whole
        $ok, "on mobile data with a size limit for big files: the screen says it waits for Wi-Fi: $wifiTold, at $held %",
            "on Wi-Fi, the screen says it moves: $movingTold",
            "network cut at $cut %: the screen says it waits: $waitTold; 15 s after the network is back: $resumed %",
            "after 45 s screen off in deep sleep ($deep): $afterSleep %; 30 s after the app was killed: $afterKill %",
            "the model is whole on the emulator: $whole"
    }

    $modelSource = Install-Model
    Write-Host "model: $modelSource"

    # The screen as Android describes it now: every node of the app, and what a user can touch.
    function Get-Screen {
        $null = Find-Node '^(Start|Stop)$'
        $nodes = ([xml]((Adb exec-out cat /sdcard/ui.xml) -join "`n")).SelectNodes('//node') | Where-Object { $_.package -eq $pkg }
        [pscustomobject]@{
            # The label of each control: its own, or the one of the icon or text inside it.
            Controls = @($nodes | Where-Object { $_.clickable -eq 'true' } | ForEach-Object {
                $label = @($_.'content-desc', $_.text) + @($_.SelectNodes('.//node') | ForEach-Object { $_.'content-desc'; $_.text }) | Where-Object { $_ } | Select-Object -First 1
                "$label$(if ($_.enabled -eq 'false') { ' (disabled)' })"
            } | Sort-Object)
            Texts = @($nodes | Where-Object { $_.text } | ForEach-Object text)
            Labels = @($nodes | Where-Object { $_.'content-desc' } | ForEach-Object 'content-desc')
        }
    }

    # The screen in light and dark, idle and recording, and the settings: the controls are only
    # the toolbar's, nothing is written while the frame is empty, and the button says its action.
    Invoke-Check 'screen' {
        Open-App
        $idle = Get-Screen
        Save-Screen 'light-idle'
        Tap '^Start$'
        Start-Sleep 3
        $recording = Get-Screen
        Save-Screen 'light-recording'
        Shell 'cmd uimode night yes' | Out-Null
        Start-Sleep 3
        Save-Screen 'dark-recording'
        Tap '^Stop$'
        Start-Sleep 3
        $stopped = Get-Screen
        Save-Screen 'dark-idle'
        Tap '^Settings$'
        Start-Sleep 2
        $settings = (Find-Node '^Copy text when a dictation stops$').OwnerDocument.SelectNodes('//node') | ForEach-Object { $_.text } | Where-Object { $_ }
        Save-Screen 'dark-settings'
        Shell 'input keyevent KEYCODE_BACK' | Out-Null
        Shell 'cmd uimode night no' | Out-Null
        Start-Sleep 2
        # The notice symbol may show: the first load of the model is told while it lasts.
        $controls = { param($screen) @($screen.Controls | Where-Object { $_ -ne 'Message' }) }
        $toolbar = 'Copy (disabled)', 'Settings', 'Start'
        # On the empty frame, the only words are the controls' own.
        $idleOk = -not (Compare-Object (& $controls $idle) $toolbar) -and -not (Compare-Object $idle.Texts ('Settings', 'Copy', 'Start'))
        $recordingOk = -not (Compare-Object (& $controls $recording) ('Copy (disabled)', 'Settings', 'Stop')) -and 'Voice level' -in $recording.Labels
        $stoppedOk = -not (Compare-Object (& $controls $stopped) $toolbar)
        $settingsOk = 'Clear text when a dictation starts' -in $settings -and 'Speech model' -in $settings -and 'Version' -in $settings -and
            -not ($settings -match 'Remove|engine')
        $running = Test-StillRunning
        ($idleOk -and $recordingOk -and $stoppedOk -and $settingsOk -and -not $running),
            "as expected: idle $idleOk, recording $recordingOk, stopped $stoppedOk, settings $settingsOk; service still running 30 s after: $running",
            "idle, empty frame: controls $($idle.Controls -join ', '); texts: $($idle.Texts -join ' | ')",
            "recording: controls $($recording.Controls -join ', '); voice level shown: $('Voice level' -in $recording.Labels)",
            "stopped: controls $($stopped.Controls -join ', ')",
            "settings sheet: $($settings -join ' | ')"
    }

    Invoke-Check 'locked-and-doze' {
        Open-App
        Tap '^Start$'; $start = Get-Date
        Start-Sleep 2
        Shell 'input keyevent KEYCODE_SLEEP' | Out-Null
        $idle = Shell 'dumpsys battery unplug; dumpsys deviceidle force-idle'
        Start-Sleep 20
        $state = Shell 'dumpsys deviceidle get deep'
        Shell 'dumpsys deviceidle unforce; dumpsys battery reset; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
        Start-Sleep 2
        Tap '^Stop$'; $elapsed = ((Get-Date) - $start).TotalSeconds
        Start-Sleep 1
        $dictation = Get-Dictation
        $ok = ($state.Trim() -eq 'IDLE') -and ($dictation.HeaderSeconds -gt $elapsed - 1.5) -and ($dictation.HeaderSeconds -le $elapsed + 0.5)
        $ok, "doze: $($idle.Trim()) / deep state after 20 s: $($state.Trim())",
            "$($dictation.Name) at $($dictation.Rate) Hz: $($dictation.HeaderSeconds) s written for $([math]::Round($elapsed, 2)) s between the two taps"
    }

    Invoke-Check 'stop-from-notification' {
        Open-App
        Tap '^Start$'
        Start-Sleep 8
        Shell 'cmd statusbar expand-notifications' | Out-Null
        Start-Sleep 2
        # A notification below another one is shown folded, its buttons hidden: unfold the dictation's.
        try { Find-Node '^(Stop|STOP)$' | Out-Null } catch {
            $null = (Find-Node '^Recording$').bounds -match '\[\d+,(\d+)\]'
            $titleY = [int]$Matches[1]
            $xml = [xml]((Adb exec-out cat /sdcard/ui.xml) -join "`n")
            $expand = $xml.SelectNodes('//node') | Where-Object { $_.'content-desc' -match '^Expand' } |
                Sort-Object { $null = $_.bounds -match '\[\d+,(\d+)\]'; [math]::Abs([int]$Matches[1] - $titleY) } | Select-Object -First 1
            $null = $expand.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]'
            Shell "input tap $(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)" | Out-Null
            Start-Sleep 1
        }
        Tap '^(Stop|STOP)$'
        Start-Sleep 2
        Shell 'cmd statusbar collapse' | Out-Null
        $dictation = Get-Dictation; $running = Test-StillRunning
        ($dictation.HeaderSeconds -eq $dictation.FileSeconds -and $dictation.HeaderSeconds -gt 7 -and -not $running),
            "$($dictation.Name) at $($dictation.Rate) Hz: header $($dictation.HeaderSeconds) s, file $($dictation.FileSeconds) s", "service still running: $running"
    }

    Invoke-Check 'stop-from-app' {
        Open-App
        Tap '^Start$'
        Start-Sleep 6
        Tap '^Stop$'
        Start-Sleep 2
        $dictation = Get-Dictation; $running = Test-StillRunning
        ($dictation.HeaderSeconds -eq $dictation.FileSeconds -and $dictation.HeaderSeconds -gt 5 -and -not $running),
            "$($dictation.Name) at $($dictation.Rate) Hz: header $($dictation.HeaderSeconds) s, file $($dictation.FileSeconds) s", "service still running: $running"
    }

    Invoke-Check 'killed-mid-dictation' {
        Open-App
        Tap '^Start$'
        Start-Sleep 10
        Shell "am force-stop $pkg" | Out-Null
        Start-Sleep 1
        $killed = Get-Dictation
        Open-App
        $repaired = Get-Dictation
        ($killed.HeaderSeconds -eq 0 -and $killed.FileSeconds -gt 9 -and $repaired.HeaderSeconds -eq $killed.FileSeconds -and $repaired.Rate -eq $killed.Rate),
            "after the kill: $($killed.Name) holds $($killed.FileSeconds) s of sound at $($killed.Rate) Hz, header says $($killed.HeaderSeconds) s",
            "after reopening: header says $($repaired.HeaderSeconds) s at $($repaired.Rate) Hz"
    }

    Invoke-Check 'quick-settings-tile' {
        $tile = "$pkg/.DictationTile"
        Shell "cmd statusbar add-tile $tile" | Out-Null
        Shell 'locksettings set-pin 1234' | Out-Null
        # From the screen locked by a PIN: the screen goes off, comes back on the lock, and the tile is touched.
        Shell 'input keyevent KEYCODE_SLEEP' | Out-Null
        Start-Sleep 2
        Shell 'input keyevent KEYCODE_WAKEUP' | Out-Null
        Start-Sleep 1
        $locked = (Shell 'dumpsys window | grep -m1 mDreamingLockscreen; dumpsys window | grep -m1 isKeyguardShowing') -replace "`n", ' '
        Shell 'cmd statusbar expand-settings' | Out-Null
        Start-Sleep 2
        Tap '^Dictation$'
        $started = $false
        for ($i = 0; $i -lt 30 -and -not $started; $i++) { Start-Sleep 1; $started = Test-Recording }
        Start-Sleep 4
        $notified = (Shell "dumpsys notification --noredact | grep -c 'pkg=$pkg'").Trim()
        Shell 'cmd statusbar expand-settings' | Out-Null
        Start-Sleep 2
        Tap '^Dictation$'
        Start-Sleep 4
        $stopped = -not (Test-StillRunning)
        $stillLocked = (Shell 'dumpsys window | grep -m1 isKeyguardShowing') -match 'true'
        Shell 'locksettings clear --old 1234; cmd statusbar collapse; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
        $dictation = Get-Dictation
        ($started -and $stopped -and $stillLocked -and $dictation.HeaderSeconds -gt 2),
            "screen locked by a PIN all along: $stillLocked",
            "lock screen before the touch: $locked", "recording after the first touch: $started (notifications of the app: $notified)",
            "stopped after the second touch: $stopped", "$($dictation.Name): $($dictation.HeaderSeconds) s"
    }

    # ── The text ──────────────────────────────────────────────────────────────────────────
    # The emulator has no voice: a debuggable build plays files/test-microphone.wav as its
    # microphone, in real time. The dictation is spoken by Windows' French voice.

    $speechFile = "$out\speech.wav"
    $speechSeconds = New-SpeechRecording "$root\scripts\fixtures\long-dictation.fr.txt" $speechFile
    $reference = Get-Content -Raw -Encoding UTF8 "$root\scripts\fixtures\long-dictation.fr.txt"
    function Set-Microphone {
        Adb push $speechFile /data/local/tmp/test-microphone.wav | Out-Null
        Shell "run-as $pkg cp /data/local/tmp/test-microphone.wav files/test-microphone.wav" | Out-Null
    }
    # The newest dictation's journal: its text, and whether it is whole (its last line has no text).
    function Get-Text {
        # The journal, not the sound: a copied dictation's sound is gone.
        $name = ((Shell "run-as $pkg ls files/dictations").Split("`n") | ForEach-Object { $_.Trim() } | Where-Object { $_ -like '*.txt' } | Sort-Object -Descending | Select-Object -First 1) -replace '\.txt$', '.wav'
        if (-not $name) { return [pscustomobject]@{ Name = ''; Text = ''; Pauses = 0; Whole = $false } }
        $journal = @((Shell "run-as $pkg cat files/dictations/$($name -replace '\.wav$', '.txt')") -split "`n" | Where-Object { $_.Trim() })
        $text = ($journal | Where-Object { $_ -match "`t" } | ForEach-Object { ($_ -split "`t")[-1].Trim() } | Where-Object { $_ }) -join ' '
        $pauses = @($journal | Where-Object { $_ -match "^\d+`tpause`t" }).Count
        [pscustomobject]@{ Name = $name.Trim(); Text = $text; Pauses = $pauses; Whole = [bool]($journal -and $journal[-1].Trim() -match '^\d+$') }
    }
    function Wait-Whole([int]$seconds) {
        $started = Get-Date
        while (((Get-Date) - $started).TotalSeconds -lt $seconds) {
            $now = Get-Text
            if ($now.Whole) { return $now }
            Start-Sleep 3
        }
        Get-Text
    }
    # The phone's clipboard: this image has no shell command that reads it, so it is pasted into
    # the search field of Android's settings and read there. Empty when nothing was pasted.
    function Get-PhoneClipboard {
        Shell 'am start -W -a android.settings.SETTINGS' | Out-Null
        Start-Sleep 2
        Tap '^Search [Ss]ettings$'
        Start-Sleep 2
        Shell 'input keycombination KEYCODE_CTRL_LEFT KEYCODE_A; input keyevent KEYCODE_DEL; input keyevent 279' | Out-Null
        Start-Sleep 2
        $field = (Find-Node '.').OwnerDocument.SelectNodes('//node') | Where-Object { $_.'resource-id' -like '*open_search_view_edit_text' } | Select-Object -First 1
        if (-not $field -or $field.text -match '^Search settings$') { Save-Screen "clipboard-empty-$(Get-Date -Format HHmmss)" }
        Shell "am force-stop com.android.settings; am force-stop com.google.android.settings.intelligence" | Out-Null
        if (-not $field -or $field.text -match '^Search settings$') { return '' }
        $field.text
    }
    function Get-Words([string]$text) { ($text -replace '[^\p{L}\p{N}\s]', ' ').ToLowerInvariant() -split '\s+' | Where-Object { $_ } }
    # The search field holds one line: two texts are the same when their words are.
    function Test-Same([string]$a, [string]$b) { [bool]$a -and ((Get-Words $a) -join ' ') -eq ((Get-Words $b) -join ' ') }

    # Three dictations in a row, as a user makes them: each stop copies its text and only its
    # text, each start empties the frame, and a dictation where nothing is said copies nothing.
    Invoke-Check 'dictations-in-a-row' {
        $phrases = 'Le chat dort sur le canapé du salon.', 'Demain matin, nous partirons à la montagne avec les enfants.'
        $sounds = foreach ($i in 0, 1) {
            Set-Content -Encoding UTF8 "$out\phrase-$i.txt" $phrases[$i]
            $seconds = New-SpeechRecording "$out\phrase-$i.txt" "$out\phrase-$i.wav"
            Remove-Item "$out\phrase-$i.txt"
            [pscustomobject]@{ Path = "$out\phrase-$i.wav"; Seconds = $seconds }
        }
        $say = { param($sound)
            Adb push $sound.Path /data/local/tmp/test-microphone.wav | Out-Null
            Shell "run-as $pkg cp /data/local/tmp/test-microphone.wav files/test-microphone.wav" | Out-Null
            Open-App
            Tap '^Start$'
            Start-Sleep ([int]$sound.Seconds + 2)
            Tap '^Stop$'
            Wait-Whole 180
        }
        # A text matches a phrase when most of the phrase's words are in it.
        $fits = { param($text, $phrase)
            $said = @(Get-Words $phrase); $heard = @(Get-Words $text)
            @($said | Where-Object { $_ -in $heard }).Count * 10 -ge $said.Count * 7
        }

        $first = & $say $sounds[0]
        Start-Sleep 3
        $clip1 = Get-PhoneClipboard
        Open-App
        $shown1 = [bool](Find-Node ([regex]::Escape(($first.Text -split ' ')[0..2] -join ' ')))
        $told1 = (Get-Notifications) -match 'Text copied'

        Adb push $sounds[1].Path /data/local/tmp/test-microphone.wav | Out-Null
        Shell "run-as $pkg cp /data/local/tmp/test-microphone.wav files/test-microphone.wav" | Out-Null
        Tap '^Start$'
        Start-Sleep 1
        $screen = Get-Screen
        $cleared = -not ($screen.Texts -match [regex]::Escape(($first.Text -split ' ')[0..2] -join ' '))
        Start-Sleep ([int]$sounds[1].Seconds + 1)
        Tap '^Stop$'
        $second = Wait-Whole 180
        Start-Sleep 3
        $clip2 = Get-PhoneClipboard
        Open-App
        $shown2 = [bool](Find-Node ([regex]::Escape(($second.Text -split ' ')[0..2] -join ' ')))

        Shell "run-as $pkg rm -f files/test-microphone.wav; rm -f /data/local/tmp/test-microphone.wav" | Out-Null
        Tap '^Start$'
        Start-Sleep 5
        Tap '^Stop$'
        Start-Sleep 5
        $clip3 = Get-PhoneClipboard
        $sounds | ForEach-Object { Remove-Item $_.Path }

        $ok1 = $first.Whole -and (& $fits $first.Text $phrases[0]) -and (Test-Same $clip1 $first.Text) -and $shown1 -and $told1
        $ok2 = $cleared -and $second.Whole -and (& $fits $second.Text $phrases[1]) -and (Test-Same $clip2 $second.Text) -and $shown2
        $ok3 = $clip2 -and (Test-Same $clip3 $clip2)
        ($ok1 -and $ok2 -and $ok3),
            "1: text '$($first.Text)'; clipboard '$clip1'; shown: $shown1; notification says copied: $told1",
            "2: frame empty right after the start: $cleared; text '$($second.Text)'; clipboard '$clip2'; shown: $shown2",
            "3: nothing said; clipboard after the stop: '$clip3'"
    }

    # The engine and its speed are in the log, no longer on the screen.
    $readyNote = { (((& $adb -e logcat -d -s Dictation) -match 'model loaded|times real time' | Select-Object -Last 2) -replace '^.*Dictation: ', '') -join ' / ' }

    Invoke-Check 'long-dictation-locked' {
        Set-Microphone
        Open-App
        Tap '^Start$'; $start = Get-Date
        Start-Sleep 2
        # Screen off and deep sleep (Doze) for the whole dictation.
        Shell 'input keyevent KEYCODE_SLEEP' | Out-Null
        $idle = Shell 'dumpsys battery unplug; dumpsys deviceidle force-idle'
        Start-Sleep ([int]$speechSeconds + 3)
        $state = Shell 'dumpsys deviceidle get deep'
        Shell 'dumpsys deviceidle unforce; dumpsys battery reset; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
        Start-Sleep 2
        Tap '^Stop$'; $stopped = Get-Date
        $text = Wait-Whole 300
        $ready = [math]::Round(((Get-Date) - $stopped).TotalSeconds)
        $words, $edits, $missing = [SpeechCheck]::Compare($reference, $text.Text, $false)
        Open-App
        $shown = [bool](Find-Node ([regex]::Escape(($text.Text -split ' ')[0..5] -join ' ')))
        $note = & $readyNote
        $ok = ($state.Trim() -eq 'IDLE') -and $text.Whole -and ($missing * 100 -le $words) -and ($edits * 100 -le $words * 8) -and $shown -and $text.Pauses -gt 0
        $ok, "dictation of $speechSeconds s spoken by Windows' French voice, screen off, deep sleep: $($state.Trim())",
            "utterances that ended on a pause, each followed by a new paragraph: $($text.Pauses)",
            "$($text.Name): text whole $ready s after the stop: $($text.Whole); shown on screen: $shown",
            "$words words said, $edits wrong or missing ($([math]::Round(100 * $edits / $words, 1)) %), $missing missing",
            "log says: $note", '', $text.Text
    }

    Invoke-Check 'killed-mid-transcription' {
        Set-Microphone
        Open-App
        Tap '^Start$'
        Start-Sleep 150
        Shell "am force-stop $pkg" | Out-Null
        $killed = Get-Text
        Open-App
        $text = Wait-Whole 300
        $words, $edits, $missing = [SpeechCheck]::Compare($reference, $text.Text, $true)
        Start-Sleep 5
        $told = (Get-Notifications) -match 'stopped dictation is back'
        $ok = (-not $killed.Whole) -and $text.Whole -and $text.Text.StartsWith($killed.Text) -and ($missing * 100 -le $words) -and $told
        $ok, "killed after 150 s of dictation: $($killed.Text.Split(' ').Count) words written, text whole: $($killed.Whole)",
            "a notification says the text of the stopped dictation came back: $told",
            "after reopening: text whole: $($text.Whole), it begins with the text written before the kill: $($text.Text.StartsWith($killed.Text))",
            "$words words said before the kill, $edits wrong or missing, $missing missing", '', $text.Text
    }
    Shell "run-as $pkg rm -f files/test-microphone.wav; rm -f /data/local/tmp/test-microphone.wav" | Out-Null
    Remove-Item $speechFile

    Invoke-Check 'no-voice-and-microphone-taken' {
        Open-App
        Tap '^Start$'
        Start-Sleep 8
        $noVoice = (Get-Notifications) -match 'No voice heard'
        Adb emu gsm call 0199001234 | Out-Null
        Start-Sleep 3
        Adb emu gsm accept 0199001234 | Out-Null
        Start-Sleep 4
        $taken = (Get-Notifications) -match 'has the microphone'
        Adb emu gsm cancel 0199001234 | Out-Null
        Start-Sleep 4
        $back = (Get-Notifications) -notmatch 'has the microphone'
        Open-App
        Tap '^Stop$'
        $running = Test-StillRunning
        $ready = (Get-Notifications) -match 'Text copied|Text ready|Text not ready'
        ($noVoice -and $taken -and $back -and -not $running -and -not $ready),
            "after 8 s without a voice, the notification says no voice is heard: $noVoice",
            "during a call, it says the microphone is taken: $taken; once the call ends, it no longer does: $back",
            "service still running: $running; a notification says a text is ready although nothing was said: $ready"
    }

    Invoke-Check 'part-missing-told' {
        $damaged = 'files/dictations/dictation-2000-01-01T00-00-00.wav'
        Shell "run-as $pkg sh -c 'head -c 4044 /dev/zero > $damaged'" | Out-Null
        Shell "am force-stop $pkg" | Out-Null
        Open-App
        Start-Sleep 20
        $told = (Get-Notifications) -match 'Text not ready yet'
        $kept = (Shell "run-as $pkg ls files/dictations") -match '2000-01-01'
        Shell "run-as $pkg rm -f $damaged files/dictations/dictation-2000-01-01T00-00-00.txt" | Out-Null
        ($told -and $kept), "a notification says the text is not ready yet: $told", "the damaged sound is kept: $kept"
    }

    Adb logcat -d -s Dictation AndroidRuntime:E | Set-Content "$out\logcat.txt"
}
finally {
    Adb emu kill | Out-Null
}

$results.GetEnumerator() | ForEach-Object { "$($_.Key): $($_.Value)" }
Get-ChildItem "$out\*.mp4" | ForEach-Object { '{0}  {1:N1} MB' -f $_.FullName, ($_.Length / 1MB) }
if ($results.Values -contains 'FAIL') { exit 1 }
