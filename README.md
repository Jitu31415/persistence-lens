<p align="center"><img src="app/src/main/ic_launcher-playstore.png" width="128" alt="Persistence Lens logo"></p>

# Persistence Lens

An Android app that blocks adult content on your own phone, in every app. It looks at what is on the
screen, not at a list of websites, and it is hard to switch off on impulse.

- **Works everywhere:** browsers, social apps, galleries and full-screen video.
- **Private:** screenshots are checked on the phone and are never saved or uploaded.
- **Hard to bypass:** turning it off takes a 24-hour wait and typing a promise you wrote yourself.
- **Calls are never blocked.**

## Install

You need Android 11 or newer on a 64-bit ARM phone (almost every phone since 2017).

1. Download the APK from the [latest release](../../releases/latest) and open it. Android asks you to
   allow installs from your browser or file manager.
2. Open Persistence Lens and follow the steps:
   1. **Safe DNS:** set Private DNS to `familyshield.opendns.com`.
   2. **Promise:** write a few sentences to your future self. You type them again to turn the app off.
   3. **Device admin:** protects the app from being uninstalled on impulse.
   4. **Accessibility:** turn on *Persistence Lens Guard*. If Android calls it a restricted setting,
      open the app's info page, tap the three dots, then *Allow restricted settings*.
3. Tap **Start protection**. It starts again by itself after a restart.

On Xiaomi, Redmi and POCO phones, also turn on *Autostart* for the app and set its battery saver to
*No restrictions*, or the system may stop it.

## How it works

About every 30 seconds, or every 15 while a video plays, the app takes a screenshot and gives it a risk
score from two image models and the text on the screen. Nothing is scanned while the screen is off.

One flag never blocks anything. The app on screen is sent home after two flags in a row, or three within
a minute. A second confirmed block within 10 minutes locks that app for 10 minutes. A page with many
explicit words is sent home right away.

It is tuned to avoid false alarms, so it does not catch everything.

## Turn it off or uninstall

1. Open the app, go to the turn-off card and ask to turn protection off. A 24-hour wait starts.
2. After the wait you have one hour to type your promise. Pasting doesn't count.
3. The app switches off its accessibility service. You can then remove it from device admin apps and
   uninstall it.

## Updates

The app looks for a new release here once a day on Wi-Fi, checks that it is signed with the same key, and
installs it while the screen is off. Allow this once under **Details > Updates**. On Android 11, or if you
don't allow it, you confirm each update yourself.

## Permissions

| Permission | Why |
| --- | --- |
| Accessibility | Sees which app is open, reads the text on screen, takes the screenshots |
| Device admin | Stops the app from being uninstalled on impulse |
| Internet | Checks the safe DNS and looks for updates |
| Install apps | Installs its own updates |
| Notifications | Shows the status and tells you when monitoring stops |

## Build it yourself

Open the project in Android Studio, or run `./gradlew assembleDebug`.

For a signed release, create `keystore.properties` in the project folder with `storeFile`,
`storePassword`, `keyAlias` and `keyPassword`, then run `./gradlew assembleRelease`. To publish an update,
raise `versionCode` and `versionName` in `app/build.gradle.kts` and attach the APK, named
`persistence-lens.apk`, to a release whose tag is the version, such as `v4.1`. Always sign with the same key, or phones will refuse the update.

## Credits

- `yolo_640m.onnx` comes from [NudeNet](https://github.com/notAI-tech/NudeNet) (AGPL-3.0).
- [ONNX Runtime](https://onnxruntime.ai) (MIT) and Google ML Kit text recognition.
