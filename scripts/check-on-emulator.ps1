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
    # A check that failed midway may have left its lock code: it is cleared first.
    Shell 'locksettings clear --old 1234 >/dev/null 2>&1; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put global stay_on_while_plugged_in 0; cmd uimode night no' | Out-Null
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
    # Whether a node matches on the screen now, without waiting for one.
    function Test-Node([string]$pattern) {
        Shell 'rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml' | Out-Null
        $dump = (Adb exec-out cat /sdcard/ui.xml) -join "`n"
        if ($dump -notmatch '<hierarchy') { return $false }
        [bool](([xml]$dump).SelectNodes('//node') | Where-Object { $_.text -match $pattern -or $_.'content-desc' -match $pattern } | Select-Object -First 1)
    }
    # Touches a button of the dictation's notification, the panel pulled down first. A notification
    # below another one is shown folded, its buttons hidden: the dictation's is unfolded first.
    function Tap-NotificationButton([string]$button, [string]$title) {
        # The app's screen moves while it records or loads the model, and Android's screen reader
        # may then not find the screen still: the app goes out of view first, and the panel is
        # folded and pulled down again until the reader sees it.
        Shell 'input keyevent KEYCODE_HOME' | Out-Null
        for ($try = 0; $try -lt 6; $try++) {
            Start-Sleep 1
            Shell 'cmd statusbar expand-notifications' | Out-Null
            Start-Sleep 2
            if (Test-Node $button) {
                Tap $button
                Start-Sleep 2
                Shell 'cmd statusbar collapse' | Out-Null
                return
            }
            if (Test-Node $title) {
                # A notification below another one is shown folded, its buttons hidden: unfold it.
                $xml = [xml]((Adb exec-out cat /sdcard/ui.xml) -join "`n")
                $nodes = $xml.SelectNodes('//node')
                $null = ($nodes | Where-Object { $_.text -match $title } | Select-Object -First 1).bounds -match '\[\d+,(\d+)\]'
                $titleY = [int]$Matches[1]
                $expand = $nodes | Where-Object { $_.'content-desc' -match '^Expand' } |
                    Sort-Object { $null = $_.bounds -match '\[\d+,(\d+)\]'; [math]::Abs([int]$Matches[1] - $titleY) } | Select-Object -First 1
                if ($expand) {
                    $null = $expand.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]'
                    Shell "input tap $(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)" | Out-Null
                    Start-Sleep 1
                    if (Test-Node $button) { Tap $button; Start-Sleep 2; Shell 'cmd statusbar collapse' | Out-Null; return }
                }
            }
            Shell 'cmd statusbar collapse' | Out-Null
        }
        throw "no button '$button' in the dictation's notification"
    }
    # The app's notifications now: how many, and on which channels.
    function Get-AppNotifications { @((Shell 'dumpsys notification --noredact') -split "`n" | Where-Object { $_ -match "NotificationRecord\(.*pkg=$([regex]::Escape($pkg))" }) }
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
        # The sheet opens at half height and its rows outgrow the screen: its top is read first,
        # then it is pulled up and scrolled until the version shows.
        $settings = @((Find-Node '^Copy text when a dictation stops$').OwnerDocument.SelectNodes('//node') | ForEach-Object { $_.text } | Where-Object { $_ })
        $size = ((Shell 'wm size') -replace '(?s).*: (\d+)x(\d+)\s*$', '$1 $2') -split ' '
        Shell "input swipe $([int]([int]$size[0] / 2)) $([int]([int]$size[1] * 0.75)) $([int]([int]$size[0] / 2)) $([int]([int]$size[1] * 0.25)) 300" | Out-Null
        Start-Sleep 1
        Shell "input swipe $([int]([int]$size[0] / 2)) $([int]([int]$size[1] * 0.75)) $([int]([int]$size[0] / 2)) $([int]([int]$size[1] * 0.25)) 300" | Out-Null
        Start-Sleep 1
        $settings += @((Find-Node '^Version$').OwnerDocument.SelectNodes('//node') | ForEach-Object { $_.text } | Where-Object { $_ -and $_ -notin $settings })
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

    # The dictation keyboard: asleep while another keyboard is chosen; once chosen, its bar under
    # a field of another app writes the copied text into the field, its keys write and delete
    # there, and its microphone starts the dictation,
    # which goes on when the keyboard folds, when the user switches keyboard, leaves the app
    # and locks; back on the bar, it shows the stop.
    Invoke-Check 'keyboard' {
        $ime = "$pkg/.DictationKeyboard"
        $before = (Shell 'settings get secure default_input_method').Trim()
        $bound = { (Shell "dumpsys activity services $ime") -match "ServiceRecord\{\S+ \S+ $([regex]::Escape($pkg))/\.DictationKeyboard" }
        $field = {
            Shell 'am start -W -a android.settings.SETTINGS' | Out-Null
            Start-Sleep 2
            Tap '^Search [Ss]ettings$'
            Start-Sleep 2
        }
        Adb logcat -c
        # The emulator has a hardware keyboard, and Android then shows no keyboard on screen unless told to.
        $hardKeyboard = (Shell 'settings get secure show_ime_with_hard_keyboard').Trim()
        Shell 'settings put secure show_ime_with_hard_keyboard 1' | Out-Null
        Shell "ime enable $ime" | Out-Null
        & $field
        $asleep = -not (& $bound)
        Shell "ime set $ime" | Out-Null
        Start-Sleep 2
        # Android's screen reader may leave the keyboard's window out of its description: the
        # bar's buttons are then found from the keyboard window's place, the stop at the right
        # end, the pause beside it.
        $density = [int]((Shell 'wm density') -replace '(?s).*density: (\d+)\s*$', '$1') / 160
        $tapBar = { param([string]$label, [int]$fromRight)
            if (Test-Node "^$label$") { Tap "^$label$"; return 'by its label' }
            $w = Shell 'dumpsys window InputMethod'
            if ($w -notmatch 'mFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]' -and $w -notmatch 'frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]') { throw "no keyboard window to touch $label" }
            $x = [int]$Matches[3] - [int](((12 + 24 + 48 * $fromRight) * $density))
            $y = [int]$Matches[2] + [int](28 * $density)
            Shell "input tap $x $y" | Out-Null
            "at $x,$y in the keyboard window"
        }
        Start-Sleep 2
        $shown = (Shell 'dumpsys input_method') -match 'mInputShown=true'
        $bar = $shown -and ((Shell 'dumpsys input_method') -match 'DictationKeyboard')
        # With gestures, Android draws the buttons that fold the keyboard and switch it inside
        # the keyboard's window: their strip starts under the bar and its keys, 188 dp high, never on them.
        $above = $true; $strip = 'Android draws no buttons in the keyboard window here'
        if ((Shell 'dumpsys input_method') -match 'mImeDrawsImeNavBar=true mNavigationBarFrame=\S+ \S+ \S+ \d+,(\d+)-') {
            $top = [int]$Matches[1]; $above = $top -ge [int](188 * $density) - 1
            $strip = "Android's buttons start $top px down the keyboard window, the bar and its keys are $([int](188 * $density)) px high"
        }
        # The text just copied, offered in the bar: a word typed in the field, then cut from it,
        # comes back when the bar's offer is touched, written by the keyboard itself. The offer
        # stands a few seconds only: its place is worked out before the cut. The field is left empty.
        $cut = $false; $pasted = $false
        $w = Shell 'dumpsys window InputMethod'
        if ($w -match 'mFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]' -or $w -match 'frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
            $offer = "$([int]$Matches[1] + [int](140 * $density)) $([int]$Matches[2] + [int](28 * $density))"
            Shell 'input text deckle; input keycombination 113 29; input keycombination 113 52' | Out-Null
            Start-Sleep 1
            $cut = -not (Test-Node '^deckle$')
            Shell "input tap $offer" | Out-Null
            Start-Sleep 2
            $pasted = Test-Node '^deckle$'
        }
        Shell 'input keycombination 113 29; input keyevent KEYCODE_DEL' | Out-Null
        # Under the bar: the copied texts, where the word cut above stands and a touch writes it;
        # then the keys, where delete takes its last letter, undo gives it back, and space and
        # the slash are written.
        # The keyboard keeps its height, so every place is counted from the same window.
        $listed = $false; $deleted = $false; $undone = $false; $typed = $false
        if ($w -match 'mFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]' -or $w -match 'frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
            $left = [int]$Matches[1]; $right = [int]$Matches[3]; $barY = [int]$Matches[2] + [int](28 * $density)
            $row1 = [int]$Matches[2] + [int](78 * $density); $row3 = [int]$Matches[2] + [int](166 * $density)
            $column = $right - [int](36 * $density)
            Shell "input tap $($left + [int](84 * $density)) $barY" | Out-Null
            Start-Sleep 2
            Save-Screen 'keyboard-copied-texts'
            Shell "input tap $($left + [int](54 * $density)) $row1" | Out-Null
            Start-Sleep 1
            $listed = Test-Node '^deckle$'
            Shell "input tap $($left + [int](36 * $density)) $barY" | Out-Null
            Start-Sleep 1
            Shell "input tap $column $row1" | Out-Null
            Start-Sleep 1
            $deleted = Test-Node '^deckl$'
            Shell "input tap $($right - [int](80 * $density)) $row3" | Out-Null
            Start-Sleep 1
            $undone = Test-Node '^deckle$'
            # The space key stands between two keys at each side; the slash is the first at its right.
            $space = [int](($left + $right - [int](44 * $density)) / 2)
            Shell "input tap $space $row3; input tap $($right - [int](124 * $density)) $row3" | Out-Null
            Start-Sleep 1
            $typed = Test-Node '^deckle /$'
        }
        Shell 'input keycombination 113 29; input keyevent KEYCODE_DEL' | Out-Null
        $how = & $tapBar 'Start' 0; $start = Get-Date
        $started = $false
        for ($i = 0; $i -lt 15 -and -not $started; $i++) { Start-Sleep 1; $started = Test-Recording }
        Start-Sleep 2
        # The bar changed: Pause now stands where the stop's neighbour is.
        $labels = (Test-Node '^Stop$') -and (Test-Node '^Pause$')
        $stopShown = $labels -or ((& $adb -e logcat -d -s Dictation) -match 'dictation started')
        # Fold the keyboard, switch to the other one, leave the app, lock for 10 s.
        Shell 'input keyevent KEYCODE_BACK' | Out-Null
        Start-Sleep 1
        Shell "ime set $before" | Out-Null
        Start-Sleep 1
        $asleepAgain = -not (& $bound)
        Shell 'input keyevent KEYCODE_HOME' | Out-Null
        Start-Sleep 1
        Shell 'input keyevent KEYCODE_SLEEP' | Out-Null
        Start-Sleep 10
        Shell 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
        Start-Sleep 2
        $lasted = Test-Recording
        & $field
        Shell "ime set $ime" | Out-Null
        Start-Sleep 2
        $stopBack = ((Shell 'dumpsys input_method') -match 'mInputShown=true') -and (Test-Recording)
        $null = & $tapBar 'Stop' 0; $elapsed = ((Get-Date) - $start).TotalSeconds
        # How the keys look in the dark theme, kept for the eye: nothing is checked on it.
        Shell 'cmd uimode night yes' | Out-Null
        Start-Sleep 3
        Save-Screen 'keyboard-keys-dark'
        Shell 'cmd uimode night no' | Out-Null
        $running = Test-StillRunning
        $log = (& $adb -e logcat -d -s Dictation) -join "`n"
        $way = if ($log -match 'started through StartActivity') { 'through StartActivity, as the tile does' } else { 'from the keyboard itself' }
        $silenced = $log -match 'microphone taken: true|microphone not opened'
        Shell "ime set $before; ime disable $ime; am force-stop com.android.settings; settings put secure show_ime_with_hard_keyboard $hardKeyboard" | Out-Null
        $dictation = Get-Dictation
        $whole = $dictation.HeaderSeconds -gt $elapsed - 6
        $ok = $asleep -and $bar -and $above -and $cut -and $pasted -and $listed -and $deleted -and $undone -and $typed -and $started -and $stopShown -and $asleepAgain -and $lasted -and $stopBack -and -not $running -and -not $silenced -and $whole
        $ok, "not bound under another keyboard: $asleep, and again after switching away: $asleepAgain",
            "the bar stays above the buttons Android draws to fold and switch the keyboard: $above ($strip)",
            "a word cut from the field: $cut; it comes back when the bar's offer of the copied text is touched: $pasted",
            "a touch on the copied text, in the list, writes it: $listed; the delete key takes a letter: $deleted; the undo key gives it back: $undone; the space key and the slash key write theirs: $typed",
            "the bar shows under the field: $bar; its microphone, touched $how, starts the dictation: $started ($way); Stop and Pause read on screen: $labels",
            "still recording after folding the keyboard, switching keyboard, leaving the app and 10 s locked: $lasted; the bar shows Stop on return: $stopBack",
            "microphone silenced or not opened: $silenced; service still running after the stop: $running",
            "$($dictation.Name): $($dictation.HeaderSeconds) s written for $([math]::Round($elapsed, 1)) s between the two touches"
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
        Tap-NotificationButton '^(Stop|STOP)$' '^Recording$'
        $dictation = Get-Dictation; $running = Test-StillRunning
        ($dictation.HeaderSeconds -eq $dictation.FileSeconds -and $dictation.HeaderSeconds -gt 7 -and -not $running),
            "$($dictation.Name) at $($dictation.Rate) Hz: header $($dictation.HeaderSeconds) s, file $($dictation.FileSeconds) s", "service still running: $running"
    }

    # One recording, suspended and resumed: the microphone is given back while suspended, the
    # resumption works from the locked screen after deep sleep, and the file holds the sound
    # heard plus the silence written at the suspension, not the time suspended.
    Invoke-Check 'suspend-and-resume-locked' {
        Adb logcat -c
        Open-App
        Tap '^Start$'; $start = Get-Date
        Start-Sleep 5
        # Android marks the microphone "running" for the app while it records.
        $micUsed = (Shell "cmd appops get $pkg RECORD_AUDIO") -match 'running'
        Tap-NotificationButton '^(Pause|PAUSE)$' '^Recording$'; $suspendedAt = Get-Date
        $suspendedTold = (Get-Notifications) -match 'android\.title=.*Paused'
        $micFree = -not ((Shell "cmd appops get $pkg RECORD_AUDIO") -match 'running')
        Shell 'locksettings set-pin 1234; input keyevent KEYCODE_SLEEP' | Out-Null
        try {
            Shell 'dumpsys battery unplug; dumpsys deviceidle force-idle' | Out-Null
            Start-Sleep 20
            $deep = (Shell 'dumpsys deviceidle get deep').Trim()
            Shell 'dumpsys deviceidle unforce; dumpsys battery reset; input keyevent KEYCODE_WAKEUP' | Out-Null
            Start-Sleep 2
            $locked = (Shell 'dumpsys window | grep -m1 isKeyguardShowing') -match 'true'
            # On the screen locked by the code first; should its buttons not be found there, the
            # screen's description is kept beside the video, and the dictation is resumed unlocked.
            $resumedLocked = $true
            try { Tap-NotificationButton '^(Resume|RESUME)$' '^Paused$' } catch {
                $resumedLocked = $false
                Adb pull /sdcard/ui.xml "$out\suspend-locked-screen.xml" | Out-Null
                Shell 'locksettings clear --old 1234; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
                Tap-NotificationButton '^(Resume|RESUME)$' '^Paused$'
            }
            $resumedAt = Get-Date
            Start-Sleep 5
            $listeningTold = (Get-Notifications) -match 'android\.title=.*Recording'
            Tap-NotificationButton '^(Stop|STOP)$' '^Recording$'; $stoppedAt = Get-Date
        } finally {
            Shell 'locksettings clear --old 1234; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
            # Never leave a dictation running for the next check.
            if (Test-Recording) { Open-App; try { Tap '^Stop$' } catch {} }
        }
        $running = Test-StillRunning
        $log = (& $adb -e logcat -d -s Dictation) -join "`n"
        $dictation = Get-Dictation
        $heard = ($suspendedAt - $start).TotalSeconds + ($stoppedAt - $resumedAt).TotalSeconds
        $opened = ([regex]::Matches($log, 'microphone source')).Count
        $silenced = $log -match 'microphone taken: true|microphone not opened|microphone read failed'
        # The taps are measured from the PC: a few seconds of margin for the panel to open and fold.
        $fits = $dictation.HeaderSeconds -ge $heard - 6 -and $dictation.HeaderSeconds -le $heard + 2.5 + 6
        $ok = $suspendedTold -and $micUsed -and $micFree -and $deep -eq 'IDLE' -and $locked -and $resumedLocked -and $listeningTold -and $opened -ge 2 -and -not $silenced -and $fits -and -not $running
        $ok, "the notification says Paused: $suspendedTold; the microphone in use before: $micUsed, free meanwhile: $micFree",
            "20 s suspended, screen off in deep sleep ($deep); screen locked by a PIN after: $locked; resumed from the notification on that locked screen: $resumedLocked",
            "after the resumption, the notification says Recording: $listeningTold; microphone opened $opened times; silenced or failed: $silenced",
            "$($dictation.Name): $($dictation.HeaderSeconds) s written for about $([math]::Round($heard, 1)) s listened ($([math]::Round(($stoppedAt - $start).TotalSeconds, 1)) s in all), plus 2.5 s of silence at the suspension",
            "service still running: $running"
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
        Tap '^Deckle Keyboard$'
        $started = $false
        for ($i = 0; $i -lt 30 -and -not $started; $i++) { Start-Sleep 1; $started = Test-Recording }
        Start-Sleep 4
        $notified = (Shell "dumpsys notification --noredact | grep -c 'pkg=$pkg'").Trim()
        Shell 'cmd statusbar expand-settings' | Out-Null
        Start-Sleep 2
        Tap '^Deckle Keyboard$'
        Start-Sleep 2
        # The stop folds the quick settings away, as the start does.
        $folded = -not (Test-Node '^Deckle Keyboard$')
        Start-Sleep 2
        $stopped = -not (Test-StillRunning)
        $stillLocked = (Shell 'dumpsys window | grep -m1 isKeyguardShowing') -match 'true'
        Shell 'locksettings clear --old 1234; cmd statusbar collapse; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
        $dictation = Get-Dictation
        ($started -and $stopped -and $folded -and $stillLocked -and $dictation.HeaderSeconds -gt 2),
            "screen locked by a PIN all along: $stillLocked", "the quick settings fold away at the stop: $folded",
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
            # Waits for the whole text as Wait-Whole does, and reads the notifications meanwhile:
            # the one that says the text is copied stays a few seconds, then goes by itself.
            $started = Get-Date; $told = $false; $own = @(); $wholeAt = $null
            do {
                $now = Get-Text
                if ($now.Whole -and -not $wholeAt) { $wholeAt = Get-Date }
                if ((Get-Notifications) -match 'Text copied') { $told = $true; $own = @(Get-AppNotifications) }
            } until ($told -or ($wholeAt -and ((Get-Date) - $wholeAt).TotalSeconds -gt 6) -or ((Get-Date) - $started).TotalSeconds -gt 180)
            (Get-Text) | Add-Member -NotePropertyMembers @{ Told = $told; Own = $own } -PassThru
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
        # The end was told by the dictation's own notification: one notification, on its quiet
        # channel. It only confirmed the copy: it has gone by itself since.
        $told1 = $first.Told
        $own1 = @($first.Own)
        # Read while Android replaces it, the dump lists the same notification more than once: one key is one notification.
        $keys1 = @($own1 | ForEach-Object { if ($_ -match 'key=([^:]+):') { $Matches[1] } } | Sort-Object -Unique)
        $single1 = $keys1.Count -eq 1 -and -not @($own1 -notmatch 'channel=dictation').Count
        $gone1 = @(Get-AppNotifications).Count -eq 0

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

        $ok1 = $first.Whole -and (& $fits $first.Text $phrases[0]) -and (Test-Same $clip1 $first.Text) -and $shown1 -and $told1 -and $single1 -and $gone1
        $ok2 = $cleared -and $second.Whole -and (& $fits $second.Text $phrases[1]) -and (Test-Same $clip2 $second.Text) -and $shown2
        $ok3 = $clip2 -and (Test-Same $clip3 $clip2)
        ($ok1 -and $ok2 -and $ok3),
            "1: text '$($first.Text)'; clipboard '$clip1'; shown: $shown1; notification says copied: $told1, in the dictation's one notification: $single1 ($($own1 -join ' / ')), gone by itself a few seconds later: $gone1",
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

    # A text as long as three hours of speech (30,000 words, more than anyone says in three
    # hours) is copied whole by the app, and the clipboard gives it back whole, through the same
    # transfer an app that pastes uses; then texts three and six times longer, to find where
    # Android's ceiling lies. (No field on this image takes a long paste: the search field of
    # the settings stops at a few thousand characters.) The text is laid in the app as the
    # journal of a finished dictation, the way a real one ends.
    Invoke-Check 'long-text-copied' {
        $fixture = (Get-Content -Raw -Encoding UTF8 "$root\scripts\fixtures\long-dictation.fr.txt") -replace '\s+', ' '
        $journal = 'files/dictations/dictation-2000-01-02T00-00-00.txt'
        $lines = foreach ($copies in 30, 90, 180) {
            $text = (@($fixture) * $copies) -join ' '
            $words = @(Get-Words $text).Count
            Set-Content -NoNewline -Encoding utf8NoBOM "$out\long.txt" "1`t$text`n2`n"
            Adb push "$out\long.txt" /data/local/tmp/long.txt | Out-Null
            Shell "run-as $pkg sh -c 'mkdir -p files/dictations; cp /data/local/tmp/long.txt $journal'" | Out-Null
            Adb logcat -c
            Shell "am force-stop $pkg" | Out-Null
            Open-App
            Tap '^Copy$'
            Start-Sleep 5
            $crashed = ((& $adb -e logcat -d -s AndroidRuntime:E Dictation:E) -join ' ') -match 'TransactionTooLarge|FATAL|text not copied'
            $copied = ((& $adb -e logcat -d -s Dictation) -join "`n") -match 'gives back (\d+)'
            $pastedChars = if ($copied) { [int]$Matches[1] } else { -1 }
            Shell "run-as $pkg rm -f $journal; rm -f /data/local/tmp/long.txt" | Out-Null
            [pscustomobject]@{ Words = $words; Chars = $text.Length; PastedChars = $pastedChars; Crashed = $crashed }
        }
        Remove-Item "$out\long.txt"
        $threeHours = $lines[0]
        ($threeHours.PastedChars -eq $threeHours.Chars -and -not $threeHours.Crashed),
            ($lines | ForEach-Object { "$($_.Words) words, $($_.Chars) characters: the clipboard gives back $($_.PastedChars) characters; the copy failed: $($_.Crashed)" })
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
