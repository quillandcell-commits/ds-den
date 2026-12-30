# Builds the signed DS Den Lite bundle (liteRelease) with D:\Keys\dsdenlite.jks.
# The password is typed here, used for this build only, and never saved.
$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$key = 'D:\Keys\dsdenlite.jks'
if (-not (Test-Path $key)) { Write-Host "Can't find $key"; exit 1 }
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
Write-Host "Building the signed DS Den Lite bundle."
$sec = Read-Host -AsSecureString "Type the DS Den Lite key password (dsdenlite.jks), then press Enter"
$pw = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec))
Set-Location $proj
# Gradle prints harmless warnings to the error stream; don't let them stop the build.
$ErrorActionPreference = 'Continue'
& .\gradlew.bat ":app:bundleLiteRelease" "--console=plain" `
  "-Pandroid.injected.signing.store.file=$key" "-Pandroid.injected.signing.store.password=$pw" `
  "-Pandroid.injected.signing.key.alias=dsdenlite" "-Pandroid.injected.signing.key.password=$pw" 2>&1 |
  Tee-Object -FilePath (Join-Path $proj 'store\lite\build-aab-log.txt')
$pw = $null
$aab = Join-Path $proj 'app\build\outputs\bundle\liteRelease\app-lite-release.aab'
if ($LASTEXITCODE -eq 0 -and (Test-Path $aab)) {
  $out = Join-Path $proj 'store\lite\dsdenlite-1.2.9-v15.aab'
  Copy-Item $aab $out -Force
  Write-Host ""; Write-Host "Done: $out"
  explorer.exe "/select,$out"
} else { Write-Host ""; Write-Host "The build failed. Tell Claude; the log is in store\lite\build-aab-log.txt" }
