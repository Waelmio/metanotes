@echo off
rem .\run emulator | phone | signing-key   (what each does: tools\Run.java)
setlocal
rem Android Studio's own Java first: an older one may come first on the PATH.
set "JAVA=%ProgramFiles%\Android\Android Studio\jbr\bin\java.exe"
if not exist "%JAVA%" if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java.exe"
if not exist "%JAVA%" set "JAVA=java"
"%JAVA%" --version >nul 2>&1
if errorlevel 1 (
    echo Java 21 or later was not found. Install Android Studio, or set JAVA_HOME.
    exit /b 1
)
"%JAVA%" "%~dp0tools\Run.java" "%~dp0." %*
exit /b %ERRORLEVEL%
