@echo off
title Create DS Den Lite signing key
set "KT=C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe"
set "KS=D:\Keys\dsdenlite.jks"
if exist "%KS%" (
  echo %KS% already exists. Nothing was changed.
  pause
  exit /b
)
if not exist "%KT%" (
  echo Could not find keytool at %KT%
  pause
  exit /b
)
echo Creating the DS Den Lite signing key at %KS% (alias dsdenlite).
echo You will be asked for a password twice. Type it (nothing shows while you type) and press Enter.
echo Use a password you will remember and keep it with your other key passwords.
echo.
"%KT%" -genkeypair -v -keystore "%KS%" -alias dsdenlite -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Quill and Cell LLC, O=Quill and Cell LLC, L=Fishers, ST=Indiana, C=US"
echo.
if exist "%KS%" (echo Done: the key was created.) else (echo The key was NOT created. Tell Claude what the window says.)
pause
