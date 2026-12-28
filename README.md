<p align="center"><img src="app/src/main/ic_launcher-playstore.png" width="128" alt="Persistence Lens logo"></p>

# Persistence Lens: adult content blocker for Android

A free app that blocks adult content on your own Android phone. Most blockers use a list of websites.
Persistence Lens looks at what is on the screen, so it also works inside social apps, galleries and video
players, and it is hard to switch off on impulse.

**[Download the APK](https://github.com/Jitu31415/persistence-lens/releases/latest/download/persistence-lens.apk)**
(about 157 MB, Android 11 or newer, no root)

- **Works in almost every app:** browsers, social apps, galleries and full-screen video. You don't have to pick them.
- **More than photos:** it also checks explicit text, words inside pictures and, in strict mode, drawn pictures.
- **Reads English and Bangla (বাংলা):** explicit text is recognised in both, and in Bangla typed with English letters
  (from version 4.3). Bangla letters inside pictures can't be read yet.
- **Private:** screenshots are checked on the phone and are never saved or uploaded.
- **Hard to bypass:** turning it off takes a 24-hour wait and typing a promise you wrote yourself.
- **Strict mode:** an optional, more sensitive setting, for example to help with
  [lowering the gaze](#for-muslims-help-with-lowering-the-gaze).
- **Easy to set up:** no root and no computer.
- **Calls are never blocked.**

## How it differs from a website blocker

| | Website blocker | Persistence Lens |
| --- | --- | --- |
| Looks at | The address of a site | What is on the screen |
| Social apps, chats, galleries | Can't tell one post or picture from another | Checked like everything else |
| A new or unlisted site | Missed until it is on the list | Checked like everything else |
| Text and comics | Only if the whole site is listed | Checked, in English and Bangla |
| Speed | Blocks before the page opens | Blocks after it has seen the page |

The two work well together, so the setup also turns on a family-safe DNS.

## Install

You need Android 11 or newer on a 64-bit ARM phone (almost every phone since 2017).

**বাংলায় সেটআপ ভিডিও:** [watch the setup video in Bangla](https://jitu31415.github.io/persistence-lens/#video)
(3 min 23 s, 7.9 MB, with music and no speech). It shows every step below on a Google Pixel, so menus on other phones can look different.
It also shows what to do when Play Protect stops the installation.

1. Download the APK from the [latest release](../../releases/latest) and open it. Android asks you to
   allow installs from your browser or file manager.
2. Open Persistence Lens and follow the steps:
   1. **Safe DNS:** set Private DNS to `familyshield.opendns.com`.
   2. **Promise:** write a few sentences to your future self. You type them again to turn the app off.
   3. **Device admin:** protects the app from being uninstalled on impulse.
   4. **Accessibility:** turn on *Persistence Lens Guard*. If Android calls it a restricted setting,
      open the app's info page, tap the three dots, then *Allow restricted settings*.
3. Tap **Start protection**. It starts again by itself after a restart.

### If Play Protect stops the installation

Google Play Protect checks apps that don't come from Google Play. This app needs accessibility access to read
the screen, and scam apps ask for the same access, so Play Protect sometimes warns about it or blocks it. Only
continue with a file from this project's website or its releases page.

- **It offers *Scan app*:** tap it, wait for the result, then tap *Install*.
- **It shows *More details*:** tap that, then *Install anyway*.
- **It shows only *OK* or *Got it*:** your phone has blocked the installation completely, which Google does in some
  countries. Pause Play Protect for the installation:
  1. Open Play Store, tap your profile picture, then *Play Protect*, then the gear at the top.
  2. Tap *Scan apps with Play Protect* and choose *Pause*, not *Turn off*.
  3. Install Persistence Lens again.
  4. Switch *Scan apps with Play Protect* back on. If you forget, it comes back on by itself the next day.

While it is paused, Play Protect doesn't check apps from outside Google Play, so don't install anything else then.

**বাংলায়:** *Scan app* দেখালে সেটি চাপুন, স্ক্যান শেষে *Install* চাপুন। *More details* দেখালে সেটি চেপে *Install anyway* চাপুন।
শুধু *OK* বা *Got it* থাকলে Play Store > প্রোফাইল ছবি > *Play Protect* > গিয়ার আইকনে গিয়ে *Scan apps with Play Protect* চাপুন,
তারপর *Pause* বেছে নিন (*Turn off* নয়)। অ্যাপটি ইনস্টল করে সুইচটি আবার চালু করুন। এই সময়ে অন্য কোনো অ্যাপ ইনস্টল করবেন না।

### Coming from Holy Eye

Holy Eye is this app's old name. Install the new APK over it, without uninstalling: your permissions stay.
Then open the app, write your promise and start protection.

### Xiaomi, Redmi and POCO

These phones close apps that may not start by themselves, for example with the clear-all button under recent apps,
and that switches accessibility off too. So the setup has one more step here: turn on *Autostart* for the app and set
its battery saver to *No restrictions*. Protection can't be started without Autostart.

While protection runs, the app closes the Autostart list, for every app on the phone, because switching it off there
would be a way around the app. If Autostart is off, the list stays open until you have switched it on.

## How it works

About every 30 seconds, or every 15 while a video plays, the app takes a screenshot and gives it a risk
score from two image models and the text on the screen. Nothing is scanned while the screen is off.

One flag never blocks anything. The app on screen is sent home after two flags in a row, or three within
a minute. A second confirmed block within 10 minutes locks that app for 10 minutes. A page with many
explicit words is sent home right away.

### Text, comics and drawn pictures

Not everything explicit is a photo or a video. The app also checks:

- **Text on the screen**, in web pages, stories and most apps.
- **Text inside pictures**, such as manga pages or a screenshot of a story. The app reads it when a page looks like
  a black-and-white comic or holds a lot of text, or when something else on the screen looks suspicious. Color
  comics can be missed.
- **Drawn pictures**, with a separate model, in [strict mode](#strict-mode-optional) only.

The word list covers English and Bangla, including Bangla typed in English letters. Bangla letters inside pictures
can't be read yet, and explicit text in other languages is mostly missed.

### How well it works

**In real use:** the developer has used the app on their own phone for about six months, first under its old name,
Holy Eye, and friends have used it too. The normal limit was set from that use: ordinary Messenger and Facebook
screens scored up to 0.22, so normal mode only flags from 0.30. Strict mode is newer and has had much less real use.

**On test images:** we tested 155 explicit pictures and 106 ordinary screens, one at a time and without using any
text. NudeNet is an open detector that some similar apps rely on alone. This app combines it with a second model,
and a third in strict mode.

| | Explicit pictures flagged | Ordinary screens flagged by mistake |
| --- | --- | --- |
| NudeNet alone | 93 of 155 (60%) | 0 of 106 |
| Normal mode | 101 of 155 (65%) | 0 of 106 |
| Strict mode | 151 of 155 (97%) | 1 of 106 |

We chose the app's limits using these same images, so expect somewhat lower results in daily use. For NudeNet we
counted any exposed intimate part scored above 0.45. Text and drawn pictures were not measured separately.

### Known limits

- **Short views can slip through.** The app checks at intervals and wants to see something twice. We estimate that
  something open for only 10 seconds is blocked about 1 time in 10 in normal mode and 1 in 3 in strict mode. At 20
  seconds it is about 1 in 3, and nearly always in strict mode.
- **It makes mistakes.** Normal mode is tuned to avoid false alarms, so it misses more. Strict mode is the reverse.
- **It is a help, not a wall.** It gives you time to change your mind. Someone determined can still get around it.

## Strict mode (optional)

For religious use, or for anyone who would rather have a harmless screen closed now and then than miss
something. Turn it on in the setup steps or under **Details**. It then:

- flags at much lower scores, and also flags underwear, swimwear, other revealing clothes and drawn adult
  pictures, with a third model that normal mode doesn't use,
- checks every 15 seconds, or every 8 while a video plays, and needs only two flags within a minute,
- closes a page with three explicit words instead of six.

In [our tests](#how-well-it-works) it flagged 151 of 155 explicit pictures (normal mode: 101). Wide pictures shown
small on an upright phone are harder: 24 of 32 (normal mode: 11). Expect a few wrong blocks a day; the exact number
depends on what you use. It still can't catch everything, least of all something shown for only a few seconds, and
it uses more battery.

Once protection has started, leaving strict mode takes a 12-hour wait and then has to be confirmed within an
hour. Normal protection stays on.

### For Muslims: help with lowering the gaze

The Qur'an tells believing men and women to lower their gaze (24:30-31). That is hard on a phone, where a picture
can appear in any feed before you choose to look. Strict mode is there to help:

- **It covers more than explicit pictures.** It also closes screens with underwear, swimwear and other revealing
  clothes, in social apps and videos as well as browsers.
- **It stays between you and Allah.** There is no account and nobody gets a report. Your screen is checked on
  the phone and never uploaded.
- **Your promise can be your niyyah.** Write your intention in your own words and language. You have to type it
  again before protection can be turned off.
- **It gives a weak moment time to pass.** Leaving strict mode takes 12 hours, and turning protection off takes 24.

To use it, choose strict mode in the setup steps, or later under **Details**.

**What it doesn't do:** it isn't made to detect uncovered hair, ordinary clothes or music, and it misses some
pictures: it flagged 19 of 27 test frames of dancers in revealing clothes. It is a tool to help you, not a
religious ruling, and no scholar has reviewed it.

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

From the first start of protection until it is turned off, Android then also refuses:

- **Force stop** and **clear data** for this app.
- **Safe mode**, where installed apps don't run and nothing would be blocked. If the phone ever fails to start
  normally, that means safe mode can't help you: what is left is a factory reset from recovery, which erases it.

**Details > Device Owner lock** shows whether this is on. Accessibility can still be switched off by the phone itself,
so the reminder [described below](#when-something-closes-the-app) matters here too.

**To undo it:** turn protection off [as described below](#turn-it-off-or-uninstall), then tap
**Release device owner** in the app. After that you can uninstall it.

## When something closes the app

If the app is killed without warning, for example by a cleaner app, an alarm starts it again within seconds and
Android reconnects it. If a Settings page is open at that moment, the app goes to the home screen. If Android doesn't
reconnect it, the app asks you to turn accessibility on again, keeps reminding you, and writes it in **History**.
Android doesn't let the app switch accessibility on by itself.

Force stop also deletes that alarm. While protection runs, the app closes the page with that button, and as
[Device Owner](#device-owner-optional-stronger-lock) Android refuses it as well.

## Adult movies (optional)

The app can also block films that are rated for adults because of nudity, by title and year. It builds its
own list from [TMDB](https://www.themoviedb.org) and refreshes it once a month on Wi-Fi.

1. Create a free account on TMDB and request an API key for personal use under **Settings > API**.
2. Paste the key in the app under **Adult movies**. The key stays on your phone.

A film is on the list when it has an adult rating (such as 18 or NC-17) and TMDB names nudity or sexual content
as the reason or as a tag. Films rated 18 only for violence are left alone. TMDB's data has gaps, so some films
will be missing. Chat and social apps, and pages that only list or suggest a film, are not blocked for a title.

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

**Does it catch everything?** No. See the [known limits](#known-limits).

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
| Notifications | Tells you when monitoring stops, a wait is over or an update is ready |

## Build it yourself

Open the project in Android Studio, or run `./gradlew assembleDebug`.

For a signed release, create `keystore.properties` in the project folder with `storeFile`,
`storePassword`, `keyAlias` and `keyPassword`, then run `./gradlew assembleRelease`. To publish an update,
raise `versionCode` and `versionName` in `app/build.gradle.kts` and attach the APK, named
`persistence-lens.apk`, to a release whose tag is the version, such as `v4.1`. Always sign with the same key, or
phones will refuse the update.

## Credits

<img src="https://www.themoviedb.org/assets/v4/logos/v2/blue_square_1-5bdc75aaebeb75dc7ae79426ddd9be3b2be1e342510f8202baf6bffa71d7f5c4.svg" alt="TMDB" width="90">

This product uses the TMDB API but is not endorsed or certified by TMDB.

- `yolo_640m.onnx` comes from [NudeNet](https://pypi.org/project/nudenet/) (AGPL-3.0).
- `classes.onnx`, used by strict mode, is the MobileNet V2 model of
  [nsfw_model](https://github.com/GantMan/nsfw_model) (MIT), converted to ONNX.
- [ONNX Runtime](https://onnxruntime.ai) (MIT) and Google ML Kit text recognition.

## Acknowledgements

Thanks to **Nawar Mukarrama**, the first tester of this app.
