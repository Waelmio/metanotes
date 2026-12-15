@echo off
rem .\run emulator      build the app and open it on the virtual phone (starts it if needed)
rem .\run phone         build the app, install it on the phone connected by USB, and open it
rem .\run signing-key   make the key that signs releases (once; see tools\run.ps1)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\run.ps1" %*
exit /b %ERRORLEVEL%
