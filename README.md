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

Start a virtual phone or connect a phone, then run this in the project's folder. If Android Studio or its SDK is installed elsewhere, change the two paths. On Windows, use PowerShell: the Command Prompt answers `& was unexpected at this time`.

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

## Signing key (releases only)

Phones accept an update only if it is signed with the same key as the installed app. The test version doesn't need this key.

1. **Make the key, once:** `.\run signing-key` (Windows) or `./run signing-key` (Linux). It asks you to choose a password, and puts the key in the project's `.secrets` folder, which git ignores.

   Or by hand, in the project's folder:

   **Windows (PowerShell)**

   ```powershell
   $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
   mkdir -Force .secrets
   & "$env:JAVA_HOME\bin\keytool" -genkeypair -storetype PKCS12 -keystore .secrets\metanotes-release.p12 -alias metanotes -keyalg RSA -keysize 4096 -validity 18250 -dname "CN=MetaNotes"
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\.secrets\metanotes-release.p12")) | Set-Content -NoNewline .secrets\SIGNING_KEY.txt
   ```

   **Linux**

   ```sh
   export JAVA_HOME=/opt/android-studio/jbr
   mkdir -p -m 700 .secrets
   "$JAVA_HOME/bin/keytool" -genkeypair -storetype PKCS12 -keystore .secrets/metanotes-release.p12 -alias metanotes -keyalg RSA -keysize 4096 -validity 18250 -dname "CN=MetaNotes"
   base64 -w0 .secrets/metanotes-release.p12 > .secrets/SIGNING_KEY.txt
   ```

2. **Give it to GitHub:** in the repository, *Settings → Secrets and variables → Actions → New repository secret*. Add `SIGNING_KEY` (the content of `.secrets/SIGNING_KEY.txt`) and `SIGNING_PASSWORD` (your password). Then delete `SIGNING_KEY.txt`.
3. **Back up `.secrets/metanotes-release.p12` and the password** outside the project: deleting the project's folder deletes the key too. Without them, no new version can update the app on phones that already have it.

To release, publish a release on GitHub with a tag like `v0.2`, higher than the last one. GitHub then builds the signed app and adds `MetaNotes-0.2.apk` to it.

## Inspired by

Ideas only, no code or artwork copied:

- [Agendula](https://codeberg.org/jlmakiola/agendula) (GPL-3.0)
- [Tasks.org](https://github.com/tasks/tasks) (GPL-3.0)
- [Nextcloud Notes Android](https://github.com/nextcloud/notes-android) (GPL-3.0)
