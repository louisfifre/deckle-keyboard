param(
    [string]$Avd = 'phone37',
    [switch]$SkipBuild,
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

if ((& $adb devices) -match '^emulator-') { throw 'An emulator is already running: close it, the script starts its own with -no-audio.' }
Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd', $Avd, '-memory', '4096', '-no-audio', '-no-window', '-no-boot-anim', '-no-snapshot-save' `
    -WindowStyle Hidden -RedirectStandardOutput "$out\emulator.log" -RedirectStandardError "$out\emulator-errors.log" | Out-Null
Adb wait-for-device
while ((Shell 'getprop sys.boot_completed').Trim() -ne '1') { Start-Sleep 2 }

try {
    Adb install -r -g "$root\dictation\build\outputs\apk\debug\dictation-debug.apk" | Out-Null
    Shell "run-as $pkg sh -c 'rm -rf files/dictations files/test-microphone.wav'" | Out-Null
    Shell 'locksettings clear --old 1234 >/dev/null 2>&1; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put global stay_on_while_plugged_in 0; cmd uimode night no' | Out-Null
    Adb logcat -c

    function Find-Node([string]$pattern) {
        $seen = ''
        $deadline = (Get-Date).AddSeconds(90)
        while ((Get-Date) -lt $deadline) {
            Shell 'rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml' | Out-Null
            $dump = (Adb exec-out cat /sdcard/ui.xml) -join "`n"
            if ($dump -match '<hierarchy') {
                $nodes = ([xml]$dump).SelectNodes('//node')
                $seen = (($nodes | ForEach-Object { "$($_.text)/$($_.'content-desc')/$($_.clickable)/$($_.bounds)" }) -join ' | ')
                $node = $nodes | Where-Object { $_.text -match $pattern -or $_.'content-desc' -match $pattern } | Select-Object -First 1
                if ($node) { return $node }
                $wait = $nodes | Where-Object { $_.text -eq 'Wait' } | Select-Object -First 1
                if ($wait -and ($nodes | Where-Object { $_.text -match "isn't responding$" })) {
                    $null = $wait.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]'
                    Shell "input tap $(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)" | Out-Null
                }
            }
            Start-Sleep 1
        }
        throw "nothing on screen matches '$pattern'; seen: $seen"
    }
    function Find-Text([string]$pattern) {
        $null = (Find-Node $pattern).bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]'
        "$(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)"
    }
    function Tap([string]$pattern) { Shell "input tap $(Find-Text $pattern)" | Out-Null }
    function Open-App { Shell "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS; am start -W -n $pkg/.MainActivity" | Out-Null; Start-Sleep 2 }

    function Get-Dictation {
        $name = ((Shell "run-as $pkg ls -t files/dictations").Split("`n") | Where-Object { $_.Trim() -like '*.wav' } | Select-Object -First 1).Trim()
        $size = [long](Shell "run-as $pkg stat -c %s files/dictations/$name")
        $rate, $bytesPerSecond = (Shell "run-as $pkg od -An -tu4 -j24 -N8 files/dictations/$name").Trim() -split '\s+' | ForEach-Object { [long]$_ }
        $data = [long]((Shell "run-as $pkg od -An -tu4 -j40 -N4 files/dictations/$name").Trim())
        [pscustomobject]@{
            Name = $name; Rate = $rate
            FileSeconds = [math]::Round(($size - 44) / $bytesPerSecond, 2); HeaderSeconds = [math]::Round($data / $bytesPerSecond, 2)
        }
    }
    function Test-Recording { (Shell "dumpsys activity services $pkg/.RecordingService") -match "ServiceRecord\{\S+ \S+ $([regex]::Escape($pkg))/\.RecordingService" }
    function Test-Node([string]$pattern) {
        Shell 'rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml' | Out-Null
        $dump = (Adb exec-out cat /sdcard/ui.xml) -join "`n"
        if ($dump -notmatch '<hierarchy') { return $false }
        [bool](([xml]$dump).SelectNodes('//node') | Where-Object { $_.text -match $pattern -or $_.'content-desc' -match $pattern } | Select-Object -First 1)
    }
    function Tap-NotificationButton([string]$button, [string]$title) {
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
    function Get-AppNotifications { @((Shell 'dumpsys notification --noredact') -split "`n" | Where-Object { $_ -match "NotificationRecord\(.*pkg=$([regex]::Escape($pkg))" }) }
    function Get-Notifications { ((Shell 'dumpsys notification --noredact') -split "`n" | Where-Object { $_ -match 'android\.(title|text)=' }) -join "`n" }
    function Test-StillRunning {
        for ($i = 0; $i -lt 30; $i++) { if (-not (Test-Recording)) { return $false }; Start-Sleep 1 }
        $true
    }

    $results = [ordered]@{}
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

    function Save-Screen([string]$shot) {
        Shell "screencap -p /sdcard/$shot.png" | Out-Null
        Adb pull "/sdcard/$shot.png" "$out\screen-$shot.png" | Out-Null
        Shell "rm /sdcard/$shot.png" | Out-Null
    }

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

    function Get-Screen {
        $null = Find-Node '^(Start|Stop)$'
        $nodes = ([xml]((Adb exec-out cat /sdcard/ui.xml) -join "`n")).SelectNodes('//node') | Where-Object { $_.package -eq $pkg }
        [pscustomobject]@{
            Controls = @($nodes | Where-Object { $_.clickable -eq 'true' } | ForEach-Object {
                $label = @($_.'content-desc', $_.text) + @($_.SelectNodes('.//node') | ForEach-Object { $_.'content-desc'; $_.text }) | Where-Object { $_ } | Select-Object -First 1
                "$label$(if ($_.enabled -eq 'false') { ' (disabled)' })"
            } | Sort-Object)
            Texts = @($nodes | Where-Object { $_.text } | ForEach-Object text)
            Labels = @($nodes | Where-Object { $_.'content-desc' } | ForEach-Object 'content-desc')
        }
    }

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
        Shell 'cmd uimode night no' | Out-Null
        Start-Sleep 2
        $pick = { param([string]$pattern)
            $node = Find-Node $pattern
            $self = $node
            while ($self -and $self.NodeType -eq 'Element' -and $self.Name -eq 'node' -and $self.clickable -ne 'true') { $self = $self.ParentNode }
            [pscustomobject]@{ Node = $node; Clickable = [bool]($self -and $self.Name -eq 'node' -and $self.clickable -eq 'true'); Holder = $self }
        }
        $boxOf = { param($node) $null = $node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]'; [pscustomobject]@{ Left = [int]$Matches[1]; Top = [int]$Matches[2]; Right = [int]$Matches[3]; Bottom = [int]$Matches[4] } }
        $density = [int]((Shell 'wm density') -replace '(?s).*density: (\d+)\s*$', '$1') / 160
        $screenWidth = [int](((Shell 'wm size') -replace '(?s).*: (\d+)x(\d+)\s*$', '$1') )
        Open-App
        $boxes = @{}
        foreach ($label in 'Settings', 'Start', 'Copy') {
            $holder = (& $pick "^$label$").Holder
            $boxes[$label] = & $boxOf $holder
        }
        $start = $boxes['Start']
        $offCentre = [math]::Abs(($start.Left + $start.Right) / 2 - $screenWidth / 2)
        $heights = @{}; foreach ($label in $boxes.Keys) { $heights[$label] = ($boxes[$label].Bottom - $boxes[$label].Top) / $density }
        $geometryOk = $offCentre -le 2 -and $heights['Settings'] -ge 40 -and $heights['Copy'] -ge 40 -and $heights['Start'] -ge 56
        Tap '^Settings$'
        $null = Find-Node '^Cut the text after a silence of$'
        Start-Sleep 1
        $settings = @((Find-Node '^Cut the text after a silence of$').OwnerDocument.SelectNodes('//node') | ForEach-Object { $_.text } | Where-Object { $_ })
        Save-Screen 'light-settings-dictation'
        Tap '^About$'
        $log = & $pick '^Send log$'
        $about = @($log.Node.OwnerDocument.SelectNodes('//node') | ForEach-Object { $_.text } | Where-Object { $_ })
        Save-Screen 'light-settings-about'
        $swipe = "input swipe $([int]($screenWidth / 2)) 1500 $([int]($screenWidth / 2)) 600 300"
        Shell $swipe | Out-Null
        Start-Sleep 1
        $version = & $pick '^Version$'
        $about += @($version.Node.OwnerDocument.SelectNodes('//node') | ForEach-Object { $_.text } | Where-Object { $_ -and $_ -notin $about })
        $versionClickable = $version.Clickable
        $settingsAll = $settings + $about
        for ($i = 0; $i -lt 4 -and -not (Test-Node '^Start$'); $i++) { Shell 'input keyevent KEYCODE_BACK' | Out-Null; Start-Sleep 1 }
        $mainBack = Test-Node '^Start$'
        $controls = { param($screen) @($screen.Controls | Where-Object { $_ -ne 'Message' }) }
        $toolbar = 'Copy (disabled)', 'Settings', 'Start'
        $idleOk = -not (Compare-Object (& $controls $idle) $toolbar) -and -not (Compare-Object $idle.Texts ('Settings', 'Start', 'Copy'))
        $recordingOk = -not (Compare-Object (& $controls $recording) ('Copy (disabled)', 'Settings', 'Stop')) -and 'Voice level' -in $recording.Labels
        $stoppedOk = -not (Compare-Object (& $controls $stopped) $toolbar)
        $settingsOk = -not (@('Cut the text after a silence of', 'Start a paragraph after a pause of', 'Keep the sound of every dictation') | Where-Object { $_ -notin $settings }) -and
            -not (@('Send log', 'Information', 'Speech model', 'Version') | Where-Object { $_ -notin $about }) -and -not ($settingsAll -match 'Clear|Copy text|Profiles')
        $aboutOk = $log.Clickable -and -not $versionClickable
        $running = Test-StillRunning
        ($idleOk -and $recordingOk -and $stoppedOk -and $geometryOk -and $settingsOk -and $aboutOk -and $mainBack -and -not $running),
            "as expected: idle $idleOk, recording $recordingOk, stopped $stoppedOk, settings $settingsOk; service still running 30 s after: $running",
            "idle, empty frame: controls $($idle.Controls -join ', '); texts: $($idle.Texts -join ' | ')",
            "recording: controls $($recording.Controls -join ', '); voice level shown: $('Voice level' -in $recording.Labels)",
            "stopped: controls $($stopped.Controls -join ', ')",
            "geometry: Start centre $([math]::Round($offCentre, 1)) px from the screen centre, heights in dp: Settings $([math]::Round($heights['Settings'], 1)), Start $([math]::Round($heights['Start'], 1)), Copy $([math]::Round($heights['Copy'], 1)): $geometryOk",
            "settings sheet, Dictation tab: $($settings -join ' | ')",
            "settings sheet, About tab: $($about -join ' | ')",
            "Send log is clickable and the information rows are not: $aboutOk (Send log clickable: $($log.Clickable); an information row clickable: $versionClickable)",
            "main screen back after the settings: $mainBack"
    }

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
        $above = $true; $strip = 'Android draws no buttons in the keyboard window here'
        if ((Shell 'dumpsys input_method') -match 'mImeDrawsImeNavBar=true mNavigationBarFrame=\S+ \S+ \S+ \d+,(\d+)-') {
            $top = [int]$Matches[1]; $above = $top -ge [int](200 * $density) - 1
            $strip = "Android's buttons start $top px down the keyboard window, the bar and its keys are $([int](200 * $density)) px high"
        }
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
        $listed = $false; $deleted = $false; $undone = $false; $typed = $false
        if ($w -match 'mFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]' -or $w -match 'frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
            $left = [int]$Matches[1]; $right = [int]$Matches[3]; $barY = [int]$Matches[2] + [int](28 * $density)
            $row1 = [int]$Matches[2] + [int](80 * $density); $row3 = [int]$Matches[2] + [int](176 * $density)
            $column = $right - [int](38 * $density)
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
            Shell "input tap $($right - [int](86 * $density)) $row3" | Out-Null
            Start-Sleep 1
            $undone = Test-Node '^deckle$'
            $space = [int](($left + $right - [int](48 * $density)) / 2)
            Shell "input tap $space $row3; input tap $($right - [int](134 * $density)) $row3" | Out-Null
            Start-Sleep 1
            $typed = Test-Node '^deckle /$'
        }
        Shell 'input keycombination 113 29; input keyevent KEYCODE_DEL' | Out-Null
        $how = & $tapBar 'Start' 0; $start = Get-Date
        $started = $false
        for ($i = 0; $i -lt 15 -and -not $started; $i++) { Start-Sleep 1; $started = Test-Recording }
        Start-Sleep 2
        $labels = (Test-Node '^Stop$') -and (Test-Node '^Pause$')
        $stopShown = $labels -or ((& $adb -e logcat -d -s Dictation) -match 'dictation started')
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

    Invoke-Check 'names' {
        $aapt2 = Get-ChildItem "$sdk\build-tools" -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1 | ForEach-Object { "$($_.FullName)\aapt2.exe" }
        $badging = (& $aapt2 dump badging "$root\dictation\build\outputs\apk\debug\dictation-debug.apk") -join "`n"
        $label = if ($badging -match "(?m)^application-label:'([^']*)'") { $Matches[1] } else { '' }
        Shell 'am start -W -a android.settings.INPUT_METHOD_SETTINGS' | Out-Null
        Start-Sleep 2
        $row = Find-Node '^Deckle Keyboard$'
        $texts = @($row.OwnerDocument.SelectNodes('//node') | ForEach-Object { $_.text } | Where-Object { $_ })
        Save-Screen 'keyboard-settings'
        Shell 'am force-stop com.android.settings; input keyevent KEYCODE_HOME' | Out-Null
        $noDictation = -not ($texts -match 'Dictation')
        ($label -eq 'Deckle Dictation' -and $noDictation),
            "application-label in the debug APK: '$label'",
            "keyboard settings list 'Deckle Keyboard' and no text there contains 'Dictation': $noDictation ($($texts -join ' | '))"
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

    Invoke-Check 'suspend-and-resume-locked' {
        Adb logcat -c
        Open-App
        Tap '^Start$'; $start = Get-Date
        Start-Sleep 5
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
            if (Test-Recording) { Open-App; try { Tap '^Stop$' } catch {} }
        }
        $running = Test-StillRunning
        $log = (& $adb -e logcat -d -s Dictation) -join "`n"
        $dictation = Get-Dictation
        $heard = ($suspendedAt - $start).TotalSeconds + ($stoppedAt - $resumedAt).TotalSeconds
        $opened = ([regex]::Matches($log, 'microphone source')).Count
        $silenced = $log -match 'microphone taken: true|microphone not opened|microphone read failed'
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
        Shell 'input keyevent KEYCODE_SLEEP' | Out-Null
        Start-Sleep 2
        Shell 'input keyevent KEYCODE_WAKEUP' | Out-Null
        Start-Sleep 1
        $locked = (Shell 'dumpsys window | grep -m1 mDreamingLockscreen; dumpsys window | grep -m1 isKeyguardShowing') -replace "`n", ' '
        Shell 'cmd statusbar expand-settings' | Out-Null
        Start-Sleep 2
        Tap '^Deckle Dictation$'
        $started = $false
        for ($i = 0; $i -lt 30 -and -not $started; $i++) { Start-Sleep 1; $started = Test-Recording }
        Start-Sleep 4
        $notified = (Shell "dumpsys notification --noredact | grep -c 'pkg=$pkg'").Trim()
        Shell 'cmd statusbar expand-settings' | Out-Null
        Start-Sleep 2
        Tap '^Deckle Dictation$'
        Start-Sleep 2
        $openAtStop = Test-Node '^Deckle Dictation$'
        Start-Sleep 2
        $stopped = -not (Test-StillRunning)
        $stillLocked = (Shell 'dumpsys window | grep -m1 isKeyguardShowing') -match 'true'
        Shell 'locksettings clear --old 1234; cmd statusbar collapse; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
        $dictation = Get-Dictation
        ($started -and $stopped -and $openAtStop -and $stillLocked -and $dictation.HeaderSeconds -gt 2),
            "screen locked by a PIN all along: $stillLocked", "the quick settings stay open at the stop: $openAtStop",
            "lock screen before the touch: $locked", "recording after the first touch: $started (notifications of the app: $notified)",
            "stopped after the second touch: $stopped", "$($dictation.Name): $($dictation.HeaderSeconds) s"
    }


    $speechFile = "$out\speech.wav"
    $speechSeconds = New-SpeechRecording "$root\scripts\fixtures\long-dictation.fr.txt" $speechFile
    $reference = Get-Content -Raw -Encoding UTF8 "$root\scripts\fixtures\long-dictation.fr.txt"
    function Set-Microphone {
        Adb push $speechFile /data/local/tmp/test-microphone.wav | Out-Null
        Shell "run-as $pkg cp /data/local/tmp/test-microphone.wav files/test-microphone.wav" | Out-Null
    }
    function Get-Text {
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
    function Test-Same([string]$a, [string]$b) { [bool]$a -and ((Get-Words $a) -join ' ') -eq ((Get-Words $b) -join ' ') }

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
            $started = Get-Date; $told = $false; $own = @(); $wholeAt = $null
            do {
                $now = Get-Text
                if ($now.Whole -and -not $wholeAt) { $wholeAt = Get-Date }
                if ((Get-Notifications) -match 'Text copied') { $told = $true; $own = @(Get-AppNotifications) }
            } until ($told -or ($wholeAt -and ((Get-Date) - $wholeAt).TotalSeconds -gt 6) -or ((Get-Date) - $started).TotalSeconds -gt 180)
            (Get-Text) | Add-Member -NotePropertyMembers @{ Told = $told; Own = $own } -PassThru
        }
        $fits = { param($text, $phrase)
            $said = @(Get-Words $phrase); $heard = @(Get-Words $text)
            @($said | Where-Object { $_ -in $heard }).Count * 10 -ge $said.Count * 7
        }

        $first = & $say $sounds[0]
        Start-Sleep 3
        $clip1 = Get-PhoneClipboard
        Open-App
        $shown1 = [bool](Find-Node ([regex]::Escape(($first.Text -split ' ')[0..2] -join ' ')))
        $told1 = $first.Told
        $own1 = @($first.Own)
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

    $readyNote = { (((& $adb -e logcat -d -s Dictation) -match 'model loaded|times real time' | Select-Object -Last 2) -replace '^.*Dictation: ', '') -join ' / ' }

    Invoke-Check 'long-dictation-locked' {
        Set-Microphone
        Open-App
        Tap '^Start$'; $start = Get-Date
        Start-Sleep 2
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

    Invoke-Check 'text-saved-in-a-file' {
        $first = Get-Text
        $file = "/sdcard/Android/data/$pkg/files/texts/$($first.Name -replace '\.wav$', '.txt')"
        $saved = Shell "cat $file"
        $paragraphs = @($saved -split "`n`n" | Where-Object { $_.Trim() }).Count
        Shell "am force-stop $pkg" | Out-Null
        Open-App
        Tap '^Start$'
        Start-Sleep 4
        Tap '^Stop$'
        $second = Wait-Whole 120
        $after = Shell "cat $file"
        $files = @((Shell "ls /sdcard/Android/data/$pkg/files/texts") -split "`n" | Where-Object { $_.Trim() })
        $ok = $first.Whole -and (Test-Same $saved $first.Text) -and $paragraphs -eq $first.Pauses + 1 -and $after -eq $saved -and $second.Name -ne $first.Name -and $files.Count -ge 2
        $ok, "$file holds the whole text of $($first.Name): $(Test-Same $saved $first.Text), $($saved.Length) characters in $paragraphs paragraphs for $($first.Pauses) pauses",
            "after the app was stopped and a new dictation $($second.Name) was made, the file is unchanged: $($after -eq $saved)",
            "text files kept: $($files -join ', ')"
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
