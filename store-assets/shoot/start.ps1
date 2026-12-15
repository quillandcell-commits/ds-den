# DS Den screenshot setup: start the emulator, build + install the debug app, clean status bar.
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$proj = (Resolve-Path (Join-Path $here '..\..')).Path
$raw = Join-Path $proj 'store-assets\screenshots\raw'
New-Item -ItemType Directory -Force $raw | Out-Null
$log = Join-Path $raw 'start_log.txt'
$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$emu = Join-Path $sdk 'emulator\emulator.exe'
"=== start $(Get-Date) ===" | Out-File $log -Encoding utf8
function L($s) { "$s" | Out-File $log -Append -Encoding utf8 }
function A { & $adb -s emulator-5554 @args 2>&1 | ForEach-Object { L $_ } }
$running = (& $adb devices) -match 'emulator-5554'
if (-not $running) {
  L "starting emulator"
  Start-Process $emu -ArgumentList '-avd','Medium_Phone_API_37.0','-no-boot-anim','-no-snapshot-save'
}
& $adb -s emulator-5554 wait-for-device
for ($i = 0; $i -lt 120; $i++) {
  $b = (& $adb -s emulator-5554 shell getprop sys.boot_completed) -join ''
  if ($b.Trim() -eq '1') { break }
  Start-Sleep 2
}
L "boot_completed after $($i*2)s"
A shell getprop ro.product.cpu.abilist
A shell wm size
A shell wm density
Set-Location $proj
L "building + installing debug (x86_64)"
$env:ANDROID_SERIAL = 'emulator-5554'
& .\gradlew.bat installDebug "-Pandroid.injected.build.abi=x86_64" --console=plain 2>&1 | ForEach-Object { L $_ }
if ($LASTEXITCODE -ne 0) {
  L "retrying with JBR 21"
  $env:JAVA_HOME = Join-Path $env:USERPROFILE '.jdks\jbr-21.0.11'
  & .\gradlew.bat installDebug "-Pandroid.injected.build.abi=x86_64" --console=plain 2>&1 | ForEach-Object { L $_ }
}
L "gradle exit $LASTEXITCODE"
# clean status bar (demo mode)
A shell settings put global sysui_demo_allowed 1
A shell am broadcast -a com.android.systemui.demo -e command enter
A shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1200
A shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
A shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 -e mobile hide
A shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
A shell pm list packages com.quillandcell
L "=== done $(Get-Date) ==="
