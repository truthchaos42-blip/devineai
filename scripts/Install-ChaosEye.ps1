$ErrorActionPreference = "Stop"

$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) {
    throw "ADB not found at $adb. Open Android Studio -> SDK Manager -> SDK Tools -> Android SDK Platform-Tools."
}

$phoneApk = "$env:USERPROFILE\.gradle-builds\zero-phi-triage-app\outputs\apk\debug\zero-phi-triage-app-debug.apk"
$wearApk  = "$env:USERPROFILE\.gradle-builds\chaos-eye-wear\outputs\apk\debug\chaos-eye-wear-debug.apk"
$wfApk    = "$env:USERPROFILE\.gradle-builds\chaos-eye-watchface\outputs\apk\debug\chaos-eye-watchface-debug.apk"

foreach ($apk in @($phoneApk, $wearApk, $wfApk)) {
    if (-not (Test-Path $apk)) {
        throw "Missing APK: $apk"
    }
}

function Get-ReadySerials {
    $lines = & $adb devices
    $serials = @()
    foreach ($line in $lines) {
        if ($line -match "^(\S+)\s+device$") {
            $serials += $Matches[1]
        }
    }
    return $serials
}

Write-Host "`n=== DevineAI Chaos Eye + Chaos Radar Installer ===" -ForegroundColor Cyan

$serials = Get-ReadySerials
$watchSerial = $null
$phoneSerial = $null

foreach ($s in $serials) {
    $chars = (& $adb -s $s shell getprop ro.build.characteristics 2>$null) -join ""
    if ($chars -match "watch") {
        $watchSerial = $s
    } else {
        $phoneSerial = $s
    }
}

if (-not $watchSerial) {
    Write-Host "`nNo Pixel Watch detected yet. On your Pixel Watch 5:" -ForegroundColor Yellow
    Write-Host "  1. Settings -> System -> About -> Versions -> tap 'Build number' 7 times"
    Write-Host "  2. Settings -> Developer options -> Wireless debugging -> Turn ON"
    Write-Host "  3. (First time only) Tap 'Pair new device' on the watch"
    $pairAddr = Read-Host "`nEnter Watch Pairing IP:Port (or press Enter if already paired)"
    if ($pairAddr -and $pairAddr.Trim()) {
        $pairCode = Read-Host "Enter 6-digit Pairing Code shown on Watch"
        & $adb pair $pairAddr.Trim() $pairCode.Trim()
    }
    $connAddr = Read-Host "Enter Watch Wireless Debugging IP:Port (shown on main Wireless debugging screen)"
    if ($connAddr -and $connAddr.Trim()) {
        & $adb connect $connAddr.Trim()
    }
}

# Re-scan connected devices
$serials = Get-ReadySerials
$watchSerial = $null
$phoneSerial = $null
foreach ($s in $serials) {
    $chars = (& $adb -s $s shell getprop ro.build.characteristics 2>$null) -join ""
    if ($chars -match "watch") {
        $watchSerial = $s
    } elseif (-not $phoneSerial) {
        $phoneSerial = $s
    }
}

if ($phoneSerial) {
    Write-Host "`n[Phone: $phoneSerial] Installing TraceShield (with Chaos Eye BLE Receiver)..." -ForegroundColor Green
    & $adb -s $phoneSerial install -r $phoneApk
} else {
    Write-Host "`n[Phone] No Pixel 11 plugged in via USB yet (skipped phone install; plug in USB with USB Debugging ON and re-run to install phone side)." -ForegroundColor Yellow
}

if ($watchSerial) {
    Write-Host "`n[Watch: $watchSerial] Installing Chaos Eye App + Complication..." -ForegroundColor Green
    & $adb -s $watchSerial install -r $wearApk

    Write-Host "`n[Watch: $watchSerial] Installing DevineAI Chaos Radar Watch Face..." -ForegroundColor Green
    & $adb -s $watchSerial install -r $wfApk

    Write-Host "`nDONE! Long-press your Pixel Watch 5 screen and select 'Chaos Radar'." -ForegroundColor Cyan
} else {
    Write-Host "`n[Watch] Still no watch connected. Check Wi-Fi & Wireless Debugging IP:Port and re-run." -ForegroundColor Red
}
