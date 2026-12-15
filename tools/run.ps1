# Builds the debug app and opens it on the virtual phone or on a phone connected by USB. Used through run.cmd:
#   .\run emulator [name of the virtual phone]
#   .\run phone
#   .\run signing-key     makes the key that signs releases (once), for .github/workflows/release.yml
# Installing keeps the app's data: it updates the app that is there.
param([Parameter(Position = 0)][string]$Target = '', [Parameter(Position = 1)][string]$Name = '')

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$appId = 'app.metanotes'

function Stop-WithMessage([string]$text) {
    Write-Host ''
    Write-Host $text -ForegroundColor Red
    exit 1
}

function Find-Java {
    # Android Studio's own Java: an older one may come first on the PATH, and the build needs 21 or later.
    $studio = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'
    if (Test-Path "$studio\bin\java.exe") { return $studio }
    if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\java.exe")) { return $env:JAVA_HOME }
    Stop-WithMessage 'Java was not found. Install Android Studio, or set JAVA_HOME to a Java 21 or later.'
}

function Find-Sdk {
    $fromFile = $null
    $properties = Join-Path $root 'local.properties'
    if (Test-Path $properties) {
        $line = Get-Content $properties | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        if ($line) { $fromFile = ($line -replace '^\s*sdk\.dir\s*=\s*', '') -replace '\\(.)', '$1' }
    }
    foreach ($dir in @($fromFile, $env:ANDROID_HOME, "$env:LOCALAPPDATA\Android\Sdk")) {
        if ($dir -and (Test-Path "$dir\platform-tools\adb.exe")) { return $dir }
    }
    Stop-WithMessage 'The Android SDK was not found. Open the project once in Android Studio.'
}

# The connected devices: serial and state ("device" is ready, "unauthorized" waits for a tap on the phone).
function Get-Devices {
    & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '^(\S+)\s+(\S+)' } | ForEach-Object {
        [pscustomobject]@{ Serial = $Matches[1]; State = $Matches[2] }
    }
}

function Get-Emulator {
    Get-Devices | Where-Object { $_.Serial -like 'emulator-*' -and $_.State -eq 'device' } | Select-Object -First 1
}

function Get-EmulatorSerial {
    $running = Get-Emulator
    if (-not $running) {
        $emulator = Join-Path $sdk 'emulator\emulator.exe'
        $phones = @()
        if (Test-Path $emulator) { $phones = @(& $emulator -list-avds | Where-Object { $_ -match '^[\w.\-]+$' }) }
        if ($phones.Count -eq 0) { Stop-WithMessage 'There is no virtual phone yet. Make one in Android Studio: Tools, Device Manager.' }
        $phone = $phones[0]
        if ($Name) { $phone = $Name }
        if ($phones -notcontains $phone) { Stop-WithMessage "There is no virtual phone called '$phone'. There is: $($phones -join ', ')" }
        Write-Host "Starting the virtual phone $phone..."
        Start-Process -FilePath $emulator -ArgumentList '-avd', $phone -WindowStyle Minimized
    }
    $until = (Get-Date).AddMinutes(5)
    while ((Get-Date) -lt $until) {
        $running = Get-Emulator
        if ($running) {
            $booted = & $adb -s $running.Serial shell getprop sys.boot_completed
            if ("$booted".Trim() -eq '1') { return $running.Serial }
        }
        Start-Sleep -Seconds 2
    }
    Stop-WithMessage 'The virtual phone did not start within 5 minutes.'
}

function Get-PhoneSerial {
    $phones = @(Get-Devices | Where-Object { $_.Serial -notlike 'emulator-*' })
    $ready = @($phones | Where-Object { $_.State -eq 'device' })
    if ($ready.Count -gt 1 -and $Name) { $ready = @($ready | Where-Object { $_.Serial -eq $Name }) }
    if ($ready.Count -eq 1) { return $ready[0].Serial }
    if ($ready.Count -gt 1) { Stop-WithMessage "More than one phone is connected. Name one: .\run phone $($ready[0].Serial)" }
    if ($phones | Where-Object { $_.State -eq 'unauthorized' }) { Stop-WithMessage 'The phone asks whether to trust this PC: unlock it, tap Allow, and run this again.' }
    Stop-WithMessage 'No phone found. Connect it by USB and turn on USB debugging: Settings, About phone, tap Build number 7 times; then Developer options, USB debugging.'
}

function Install-App([string]$serial) {
    Write-Host "Installing on $serial..."
    $out = & $adb -s $serial install -r (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')
    if ($LASTEXITCODE -ne 0) {
        Write-Host ($out -join "`n")
        Stop-WithMessage ('The app could not be installed. If it says INSTALL_FAILED_UPDATE_INCOMPATIBLE, the phone has a MetaNotes ' +
            'signed with another key (a release from GitHub). Only removing that one helps, and that deletes its data on the phone: sync first.')
    }
    & $adb -s $serial shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n "$appId/.MainActivity" | Out-Null
    if ($LASTEXITCODE -ne 0) { Stop-WithMessage 'Installed, but the app could not be opened. Open it on the phone.' }
    Write-Host 'MetaNotes is open.' -ForegroundColor Green
}

function Build-App {
    Write-Host 'Building the app...'
    & (Join-Path $root 'gradlew.bat') -p $root :app:assembleDebug --console=plain -q
    if ($LASTEXITCODE -ne 0) { Stop-WithMessage 'The build failed; the reason is above.' }
}

# The key is made outside the project, so it can't be committed. keytool asks for the password itself.
function New-SigningKey {
    $dir = Join-Path ([Environment]::GetFolderPath('MyDocuments')) 'MetaNotes signing key'
    $key = Join-Path $dir 'metanotes-release.p12'
    if (-not (Test-Path $key)) {
        New-Item -ItemType Directory -Force $dir | Out-Null
        Write-Host 'Choose a password for the key (at least 6 characters; nothing shows while you type).'
        & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -storetype PKCS12 -keystore $key -alias metanotes -keyalg RSA -keysize 4096 -validity 18250 -dname 'CN=MetaNotes'
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path $key)) { Stop-WithMessage 'No key was made.' }
    } else {
        Write-Host 'The key exists already; it is kept as it is.'
    }
    [Convert]::ToBase64String([IO.File]::ReadAllBytes($key)) | Set-Clipboard
    Write-Host ''
    Write-Host "The key is in $key" -ForegroundColor Green
    Write-Host 'Back up that file and its password. Without them no later version can update the app on a phone.'
    Write-Host ''
    Write-Host 'On GitHub, in the repository: Settings, Secrets and variables, Actions, New repository secret. Make two:'
    Write-Host '  SIGNING_KEY        paste (the key is on the clipboard now, as text)'
    Write-Host '  SIGNING_PASSWORD   the password you chose'
}

$env:JAVA_HOME = Find-Java
switch ($Target) {
    'emulator' { $sdk = Find-Sdk; $adb = "$sdk\platform-tools\adb.exe"; Build-App; Install-App (Get-EmulatorSerial) }
    'phone' { $sdk = Find-Sdk; $adb = "$sdk\platform-tools\adb.exe"; $serial = Get-PhoneSerial; Build-App; Install-App $serial }
    'signing-key' { New-SigningKey }
    default {
        Write-Host '.\run emulator      build the app and open it on the virtual phone'
        Write-Host '.\run phone         build the app, install it on the phone connected by USB, and open it'
        Write-Host '.\run signing-key   make the key that signs releases (once)'
        if ($Target) { exit 1 }
    }
}
