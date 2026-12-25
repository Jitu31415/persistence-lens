<p align="center"><img src="app/src/main/ic_launcher-playstore.png" width="128" alt="Persistence Lens logo"></p>

# Persistence Lens: porn blocker for Android

A free app that blocks adult content on your own Android phone. Most blockers use a list of websites.
Persistence Lens looks at what is on the screen, so it also works inside social apps, galleries and video
players, and it is hard to switch off on impulse.

**[Download the APK](https://github.com/Jitu31415/persistence-lens/releases/latest/download/persistence-lens.apk)**
(about 157 MB, Android 11 or newer, no root)

- **Works everywhere:** browsers, social apps, galleries and full-screen video.
- **Private:** screenshots are checked on the phone and are never saved or uploaded.
- **Hard to bypass:** turning it off takes a 24-hour wait and typing a promise you wrote yourself.
- **Strict mode:** an optional, more sensitive setting, for example for religious use.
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

### Coming from Holy Eye

Holy Eye is this app's old name. Install the new APK over it, without uninstalling: your permissions stay.
Then open the app, write your promise and start protection.

### Xiaomi, Redmi and POCO

On these phones, also turn on *Autostart* for the app and set its battery saver to
*No restrictions*, or the system may stop it.

## How it works

About every 30 seconds, or every 15 while a video plays, the app takes a screenshot and gives it a risk
score from two image models and the text on the screen. Nothing is scanned while the screen is off.

One flag never blocks anything. The app on screen is sent home after two flags in a row, or three within
a minute. A second confirmed block within 10 minutes locks that app for 10 minutes. A page with many
explicit words is sent home right away.

It is tuned to avoid false alarms, so it does not catch everything.

## Strict mode (optional)

For religious use, or for anyone who would rather have a harmless screen closed now and then than miss
something. Turn it on in the setup steps or under **Details**. It then:

- flags at much lower scores, and also flags underwear, swimwear, other revealing clothes and drawn (hentai)
  pictures, with a third model that normal mode doesn't use,
- checks every 15 seconds, or every 8 while a video plays, and needs only two flags within a minute,
- closes a page with three explicit words instead of six.

On our 289 test images it flagged 151 of 155 explicit pictures by picture alone (normal mode: 101) and 1 of
106 ordinary screens (normal mode: none). Wide pictures shown small on an upright phone are harder: 24 of 32
(normal mode: 11). Expect a few wrong blocks a day; the exact number depends on what
you use. It still can't catch everything, least of all something shown for only a few seconds, and it uses
more battery.

Once protection has started, leaving strict mode takes a 12-hour wait and then has to be confirmed within an
hour. Normal protection stays on.

## Device Owner (optional, stronger lock)

As Device Owner, Android itself refuses to uninstall the app, even in safe mode. Most people don't need this. It
takes a computer with [adb](https://developer.android.com/tools/releases/platform-tools).

**Before you start:** the only normal way out is inside the app, after the 24-hour wait and your promise. If you
forget the promise, you may have to factory reset the phone, which erases it. Back up first.

1. Install Persistence Lens and open it once.
2. Remove every account from the phone (**Settings > Passwords & accounts**, or a similar name), including Google.
   Android refuses the next steps while there are accounts. You can add them back afterwards.
3. Turn on **USB debugging** in the developer options and connect the phone to the computer.
4. Run:

   ```
   adb shell dpm set-device-owner com.example.phase1/.GuardAdminReceiver
   ```

   It should answer `Success: Device owner set to package com.example.phase1`.
5. Turn USB debugging off again, add your accounts back, and follow the normal setup steps in the app.

It protects the app from being removed, not the blocking itself: in safe mode Android doesn't run installed
apps, so nothing is blocked until you restart normally.

**To undo it:** turn protection off [as described below](#turn-it-off-or-uninstall), then tap
**Release device owner** in the app. After that you can uninstall it.

## Adult movies (optional)

The app can also block films that are rated for adults because of nudity, by title and year. It builds its
own list from [TMDB](https://www.themoviedb.org) and refreshes it once a month on Wi-Fi.

1. Create a free account on TMDB and request an API key for personal use under **Settings > API**.
2. Paste the key in the app under **Adult movies**. The key stays on your phone.

A film is on the list when it has an adult rating (such as 18 or NC-17) and TMDB names nudity or sexual content as the
reason or as a tag. Films rated 18 only for violence are left alone. TMDB's data has gaps, so some films will
be missing. Chat and social apps, and pages that only list or suggest a film, are not blocked for a title.

The app only downloads the list. What is on your screen is never sent to TMDB.

## Common questions

**Does it need root or a computer?** No. You install the APK and turn on the permissions on the phone. A computer
is only needed for the optional [Device Owner](#device-owner-optional-stronger-lock) lock.

**Is it a website blocker?** Partly. The setup sets a family-safe DNS that blocks known adult websites. The app
itself checks the screen, so it doesn't depend on a list of sites.

**Are my screenshots sent anywhere?** No. They are checked on the phone and never saved or uploaded.

**Does it work in incognito mode?** Yes. When a browser hides its private tabs from screenshots, the app can't
check them, so it sends the browser to the home screen.

**Can I use it as a parental control app?** It is made for self-control on your own phone. It has no parent
account, reports or remote control.

**Does it catch everything?** No. Normal mode is tuned to avoid false alarms, and strict mode catches more but
also makes more mistakes.

**Why isn't it on Google Play?** Google Play doesn't allow a self-control app to make itself hard to uninstall,
and that is a main part of this one.

## Turn it off or uninstall

1. Open the app, go to the turn-off card and ask to turn protection off. A 24-hour wait starts.
2. After the wait you have one hour to type your promise. Pasting doesn't count.
3. The app switches off its accessibility service. You can then remove it from device admin apps and
   uninstall it. If you made it Device Owner, tap **Release device owner** in the app first.

If you gave *Persistence Lens Guard* an accessibility shortcut (such as holding both volume keys), remove it
before you start: Android would let it switch the app off without the wait.

## Updates

The app looks for a new release here once a day on Wi-Fi, checks that it is signed with the same key, and
installs it while the screen is off. Allow this once under **Details > Updates**. On Android 11, or if you
don't allow it, you confirm each update yourself.

## Permissions

| Permission | Why |
| --- | --- |
| Accessibility | Sees which app is open, reads the text on screen, takes the screenshots |
| Device admin | Stops the app from being uninstalled on impulse |
| Internet | Checks the safe DNS, looks for updates, downloads the film list |
| Install apps | Installs its own updates |
| Notifications | Shows the status and tells you when monitoring stops |

## Build it yourself

Open the project in Android Studio, or run `./gradlew assembleDebug`.

For a signed release, create `keystore.properties` in the project folder with `storeFile`,
`storePassword`, `keyAlias` and `keyPassword`, then run `./gradlew assembleRelease`. To publish an update,
raise `versionCode` and `versionName` in `app/build.gradle.kts` and attach the APK, named
`persistence-lens.apk`, to a release whose tag is the version, such as `v4.1`. Always sign with the same key, or phones will refuse the update.

## Credits

<img src="https://www.themoviedb.org/assets/v4/logos/v2/blue_square_1-5bdc75aaebeb75dc7ae79426ddd9be3b2be1e342510f8202baf6bffa71d7f5c4.svg" alt="TMDB" width="90">

This product uses the TMDB API but is not endorsed or certified by TMDB.

- `yolo_640m.onnx` comes from [NudeNet](https://pypi.org/project/nudenet/) (AGPL-3.0).
- `classes.onnx`, used by strict mode, is the MobileNet V2 model of
  [nsfw_model](https://github.com/GantMan/nsfw_model) (MIT), converted to ONNX.
- [ONNX Runtime](https://onnxruntime.ai) (MIT) and Google ML Kit text recognition.

## Acknowledgements

Thanks to **Nawar Mukarrama**, the first tester of this app.
