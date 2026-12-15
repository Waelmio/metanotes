# MetaNotes

An Android app for the notes and tasks in your own Nextcloud. Notes are Markdown, formatted while you type. It works offline, and has no analytics, no trackers and no Google services.

Licence: [Apache 2.0](LICENSE).

## Run the test version

You need [Android Studio](https://developer.android.com/studio), opened once with this project so it can download what is missing. The test version is called **MetaNotes Test**. It is an app of its own, with its own data, so it can sit next to a released MetaNotes. No signing key is needed.

### With the script

| | Windows (PowerShell) | Linux |
|---|---|---|
| In the emulator | `.\run emulator` | `./run emulator` |
| On a phone connected by USB | `.\run phone` | `./run phone` |

It builds the app, installs it and opens it. Running it again updates the app and keeps its data.

- **Emulator:** make a virtual phone once in Android Studio: *Tools → Device Manager*. The script starts it.
- **Phone:** turn on USB debugging once: in the phone's settings, *About phone*, tap *Build number* 7 times; then *Developer options → USB debugging*. Connect the phone and tap *Allow* when it asks.

### By hand

Start a virtual phone or connect a phone, then run this in the project's folder. If Android Studio or its SDK is installed elsewhere, change the two paths.

**Windows (PowerShell)**

```powershell
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
$sdk = "$env:LOCALAPPDATA\Android\Sdk"

# Emulator only: list the virtual phones, then start one
& "$sdk\emulator\emulator" -list-avds
Start-Process "$sdk\emulator\emulator" "-avd NAME"

# Build and install, then open the app
.\gradlew :app:installDebug
& "$sdk\platform-tools\adb" shell am start -n app.metanotes.test/app.metanotes.MainActivity
```

**Linux**

```sh
export JAVA_HOME=/opt/android-studio/jbr
export ANDROID_HOME=~/Android/Sdk

# Emulator only: list the virtual phones, then start one
$ANDROID_HOME/emulator/emulator -list-avds
$ANDROID_HOME/emulator/emulator -avd NAME &

# Build and install, then open the app
./gradlew :app:installDebug
$ANDROID_HOME/platform-tools/adb shell am start -n app.metanotes.test/app.metanotes.MainActivity
```
