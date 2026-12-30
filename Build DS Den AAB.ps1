# Builds the signed full DS Den bundle (fullRelease) with DS Den's upload key in D:\Keys.
# The password is typed here, used for this build only, and never saved.
$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
$keys = @(Get-ChildItem 'D:\Keys' -Filter '*.jks' | Where-Object { $_.Name -match 'ds' -and $_.Name -notmatch 'lite' })
if ($keys.Count -eq 1) { $key = $keys[0].FullName }
else {
  Write-Host "DS Den keys found in D:\Keys:"; $keys | ForEach-Object { Write-Host "  $($_.Name)" }
  $name = Read-Host "Type the file name of DS Den's key (for example dsden.jks)"
  $key = Join-Path 'D:\Keys' $name
}
Write-Host "Building the signed DS Den bundle with $key"
$sec = Read-Host -AsSecureString "Type DS Den's key password, then press Enter"
$pw = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec))
$keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
$alias = ((& $keytool -list -keystore $key -storepass $pw 2>$null) | Where-Object { $_ -match 'PrivateKeyEntry' } | Select-Object -First 1) -replace ',.*$',''
if (-not $alias) { Write-Host "That password didn't open the key. Run this again."; exit 1 }
Set-Location $proj
# Gradle prints harmless warnings to the error stream; don't let them stop the build.
$ErrorActionPreference = 'Continue'
& .\gradlew.bat ":app:bundleFullRelease" "--console=plain" `
  "-Pandroid.injected.signing.store.file=$key" "-Pandroid.injected.signing.store.password=$pw" `
  "-Pandroid.injected.signing.key.alias=$alias" "-Pandroid.injected.signing.key.password=$pw" 2>&1 |
  Tee-Object -FilePath (Join-Path $proj 'store\build-full-aab-log.txt')
$pw = $null
$aab = Join-Path $proj 'app\build\outputs\bundle\fullRelease\app-full-release.aab'
if ($LASTEXITCODE -eq 0 -and (Test-Path $aab)) {
  $out = Join-Path $proj 'store\dsden-1.2.4-v10.aab'
  Copy-Item $aab $out -Force
  Write-Host ""; Write-Host "Done: $out"
  explorer.exe "/select,$out"
} else { Write-Host ""; Write-Host "The build failed. Tell Claude; the log is in store\build-full-aab-log.txt" }
