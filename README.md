<p align="center">
  <img src="docs/icon.svg" width="120" alt="xFermaTube icon">
</p>

<h1 align="center">xFermaTube</h1>

<p align="center">
  YouTube, web video and your own files on the car screen, with the sound and picture actually in sync.
</p>

<p align="center">
  <b><a href="../../releases/latest">Download the latest APK</a></b> · <a href="#install">How to install</a>
</p>

> **One app, two ways to reach the car screen.** **Android Auto** plays YouTube, web video and your own video files with synced sound. **Projection** (the phone drives the car screen itself) adds the dashboard, the phone's sound in the car, phone apps such as Waze beside the video, a floating mini player and Gemini by voice. [What each way has](#what-each-way-has) lists the differences.
>
> **New in 1.5 (Projection):** a new dashboard that shows the next hours as a sky, switching between Wi-Fi and the cable without losing the car screen, and a cooler phone. Both ways: synced video plays at a steady 30 frames a second or less. See [What's new in 1.5.0](#whats-new-in-150).

<p align="center">
  <img src="screenshots/01-home.png" width="800" alt="The dashboard: the next hours as a sky, with the videos to continue below">
</p>

## Screenshots

Taken on a PC head unit with a car-sized screen (Projection). The map shows a simulated drive.

| | |
|:-:|:-:|
| <img src="screenshots/02-home-night.png" alt="Dashboard on a rainy night"><br>Dashboard on a rainy night | <img src="screenshots/12-apps.png" alt="Apps: video, history, files and phone apps"><br>Apps: video, history, files and phone apps |
| <img src="screenshots/06-split-navigation.png" alt="Dashboard beside navigation"><br>Dashboard beside navigation | <img src="screenshots/10-player-navigation.png" alt="Video beside navigation"><br>Video beside navigation |
| <img src="screenshots/08-mini-player.png" alt="Mini player over navigation"><br>Mini player over navigation | <img src="screenshots/09-two-apps-mini-player.png" alt="Two apps and the mini player"><br>Two apps and the mini player |
| <img src="screenshots/03-side-menu.png" alt="Side menu"><br>Side menu | <img src="screenshots/04-app-list.png" alt="Searching the phone's apps"><br>Searching the phone's apps |
| <img src="screenshots/05-where-to-open.png" alt="Open left, right or whole screen"><br>Open left, right or whole screen | <img src="screenshots/07-split-controls.png" alt="Pane controls"><br>Pane controls |
| <img src="screenshots/11-player.png" alt="Player with synced sound"><br>Player with synced sound | <img src="screenshots/13-gemini.png" alt="Gemini by voice"><br>Gemini by voice |

## Why this exists

I wanted to watch YouTube on the car screen while parked or charging. Every Android Auto video app I tried had the same problem: the sound came about 300 ms after the picture. Android Auto buffers audio on its way to the car, and the player on the phone doesn't know about it, so lips and voices never match. A few apps had an "audio delay" setting, but it didn't help with Android Auto, and they're closed source, so I couldn't fix them.

So I took [FermataX](https://github.com/chuoinho/fermataX) (a fork of [Fermata](https://github.com/AndreyPavlenko/Fermata)), kept YouTube, a browser and local files, and added sync that measures itself.

## How it works

You can't make sound that's already in the car's buffer play earlier, so the app holds the picture back instead. Video frames are copied to a canvas and shown a few hundred milliseconds later, lined up with what comes out of the speakers.

The delay is measured with the phone's microphone. A few seconds after a video starts, and again from time to time, the app listens to the car's speakers and compares that with the video's soundtrack. On sites where it can't get the soundtrack (DRM video, Stremio) it plays a short tone of its own, too high to hear, and times that instead. USB and wireless Android Auto have different delays, so each keeps its own.

The microphone can't catch everything, so there is also a one-time camera check: the car screen flashes and beeps, the phone watches it and fixes the last few tens of milliseconds. Do it once for USB and once for wireless. It makes a real difference.

Besides YouTube there's a simple browser for other video sites and a **Files** page for videos stored on the phone, all with the same sync and the same player bar. In the car you also get a player bar with chapters, quality and subtitles, and a side menu built for a touch screen in a car.

## Install

Download the APK from the [latest release](../../releases/latest) (arm64 phones) and open it. If Play Protect complains, let it scan or install anyway. Then pick one of two ways to get it onto the car screen.

When you first open the app, the **guided setup** (Settings → Check car setup) walks you through whatever is still missing, one row at a time, with a button for each fix. It opens again by itself only if something it needs breaks later.

### Android Auto (video)

The usual, tested way: Android Auto shows xFermaTube in the car.

1. In Android Auto settings on the phone, tap **Version** ten times, then **⋮** → **Developer settings** → tick **Unknown sources**. No app can read this setting, so the guided setup asks you to confirm it.
2. Open xFermaTube on the phone and follow the guided setup. It fixes the install record Android Auto checks (Android Auto only shows video apps that look like they came from the Play Store) and asks for the microphone for auto sync.
3. Connect to the car and open **xFermaTube** (the play icon). *xF Audio* (the speaker icon) is only for the media card and steering wheel buttons.
4. The first time, the phone offers the camera check. Park, tap **Start**, point the back camera at the car screen and hold still for about a minute.

[AAenabler](https://github.com/malebuffy/AAEnabler) also works if you prefer it. Then the install record needs no fix.

On a rooted phone with LSPosed (Vector) there is one more way: turn the xFermaTube module on there, keep Android Auto as its only app, and restart the phone. Android Auto then sees apps as installed from the Play Store. The app itself still shows the real install record.

### Projection (dashboard, car sound, Waze)

Experimental. Instead of Android Auto, the phone drives the car screen itself, by cable or over the car's Wi-Fi. You get a car dashboard and the phone's sound in the car, and Waze on the car screen.

1. Open xFermaTube on the phone. In the guided setup, at **How do you connect?**, choose **xFermaTube Projection**. It then works by cable and over the car's Wi-Fi (Android 13 or newer) without choosing between them. Wireless needs Bluetooth and Nearby devices; without them Projection works by cable only.
2. Turn Google's Android Auto app off when the setup opens its App info page (it would take the car first).
3. Set up **car sound and Waze** once on this phone: about 2 minutes on Wi-Fi, no computer (Android 13 or newer; older phones need root). Read the note on the first screen: Developer options and USB debugging stay on, and some apps mind that (see [Permissions and why](#permissions-and-why)).
4. The remaining rows are optional: weather, calls and messages, and the microphone for auto sync.
5. Plug in, or start the car with the phone's Bluetooth on for wireless.

To go back: Settings → Car connection → **Use Android Auto**.

What you get on the car screen:

- **Dashboard**: the next hours as a sky that follows the real forecast, now on the left. Clouds, rain, snow, fog and lightning move, the sun and the moon stand where they belong, and the headline says what comes next ("Rain until 21:00"). Drag a finger along the sky to look at a later hour. Below it are the videos you haven't finished, a new message with **Reply**, and **Apps**.
- **Apps**: YouTube, Web, History, Bookmarks, Files and the phone apps in one window, with the state of the connection.
- **Messages**: **Reply** with the car's keyboard or by voice. Nothing is sent until you confirm it.
- **Phone apps beside the video**: an app drawer with the phone's apps (last used first), up to four pinned in the side menu, one or two apps next to your video or over the whole screen. Each app can have its own place (left, right or whole screen) and width; it opens there every time. Phone opens on the left at 40 % unless you change it.
- **Steering wheel buttons**: play, pause and next track go to the phone app that is playing (YouTube Music, for example), or to the video when xFermaTube plays.
- **Floating mini player**: when a phone app covers a playing YouTube video, the video stays in a small frame over it. Drag it anywhere, resize it by the corner or with its size button, pause it, close it, tap it to go back to the normal window, or drop it on the left or right edge for a half-and-half split.
- **Gemini by voice** (experimental): hold the car's voice button and talk. It answers short questions and sets routes, also to the nearest place of a kind ("the nearest pharmacy": Waze searches around the car, the app sends no location to Google). It runs through Google's Gemini Live API with a key of your own (free from Google AI Studio), which you type in once on the phone in Settings → Voice & apps. The free key has a small daily limit.

### What each way has

| | Android Auto | Projection |
|---|---|---|
| YouTube, Web and local files with synced sound | yes | yes |
| Player bar, chapters, quality, subtitles, speed | yes | yes |
| Mic auto sync and camera check | yes | yes |
| Dashboard, weather, calls and messages | no | yes |
| Phone's sound in the car, Waze and other phone apps on the car screen | no | yes |
| Floating mini player | no | yes |
| Gemini by voice | no | yes |
| Needs | Android Auto app, Unknown sources | Android Auto app off, a car certificate, the one-time car sound setup |
| Tested in a car | yes, since 1.0 (what 1.3.0 changed: only on a desk test rig; what 1.4.2 and 1.5.0 changed: not yet) | yes, in one car (what 1.5.0 changed: most of it, [see below](#whats-new-in-150)) |

Projection needs a car certificate that can't be shipped with the app. Without one, use the Android Auto way.

### Both ways

Local files: open **Files** on the car screen and add a folder once on the phone (the app asks for access to videos the first time). They play with the same delay and microphone measurement as YouTube.

If you want YouTube with your account, sign in on the phone. The car uses the same session.

Updates: the app checks GitHub once a day and offers new versions on the phone (never betas). Tapping **Update** installs it the same way as the install-record fix, so the car keeps showing it. You can turn the check off in Settings → Updates.

## What's new in 1.5.0

Mostly Projection. Each part says whether it was tried in a car (one car so far); the rest was checked by unit tests and on a desk test rig.

**Dashboard (Projection)**

- **A new dashboard**: the next hours as a moving sky drawn from the real forecast, with the videos to continue, a new message and **Apps** below. The side menu is unchanged. Tried in the car.
- Clouds and fog come and go gradually from one hour to the next. Until now a change of weather could look like a wall across the sky. Not yet in a car.

**Connection (Projection)**

- **Wi-Fi to cable and back**: plug the cable in during a wireless drive and the phone moves over to it; pull it out and it goes back to Wi-Fi. The apps on the car screen stay open and the video waits. In the car it took about 12 seconds to the cable and 5 to 9 back. Plugging in and out every second or two confused it; that is repaired, but not yet tried in a car.
- **After an app update** the phone goes back to the car by itself, in about 4 seconds in the car.
- **Keep the pairing**: Android forgets the pairing for car sound and Waze 7 days after it was made, and then the sound and Waze were gone without a word. Settings → Car sound and Waze has a switch that stops this, and the phone now says when the pairing is gone. The switch also covers computers you allowed to debug this phone, so it is off until you turn it on.
- A frozen connection is given up sooner when the car asks for a new one, and the car's sound comes back after a reconnect even when the sound helper starts late.
- **Car certificate**: the phone app shows until when yours is valid and warns two weeks before the end. One the car refuses is no longer offered over and over.

**Picture, sound and heat**

- **Cooler phone (Projection)**: a playing video kept the phone's own screen on. Now the phone turns it off as usual and the car picture goes on. In the car the battery went from 38 °C down to 34.5 °C while a video played.
- **Synced video is drawn at 30 frames a second at most (both ways)**: 60 becomes 30 and 50 becomes 25, evenly. 24, 25 and 30 stay as they are. Before, some fast videos came out at an uneven 20 to 22. Not yet in a car.
- The original video under the synced picture is hidden, so the screen is redrawn less often (both ways). Not yet in a car.
- **The delay follows the car's sound buffer all the time (Projection)**, not only when the sound starts. When Android silences the app's microphone, because another app is on the phone's screen, the sound helper listens instead. Tried in the car.

**Smaller things (Projection)**

- Old pane widths such as 38 % go to the nearest step, so the setting and the screen agree.
- Gemini's fallback model is asked to answer without thinking first, which should make it faster. Not measured.

## What's new in 1.4.2

Android Auto only. Checked by unit tests, **not yet in a car**.

- **Next and previous with another app in front**: with Waze in front and xFermaTube in the mini player or in split screen, only play and pause reached a playing YouTube video; next and previous were dropped. Now they reach it too.

## What's new in 1.4.1

Projection only. Checked by unit tests, **not yet on a phone or in a car**.

- **Steering wheel buttons for the playing phone app** (YouTube Music, for example): in 1.4.0 the part that looked for the playing app always failed, so Android picked the app, often the wrong one. The app now finds it by itself, through its notification access, and the car sound helper is the second way. Without either, Android picks the app, as before.
- **Sound and picture after a reconnect**: when the car buffers another amount of sound than before, the delay follows within seconds (from the second connection on; differences under 60 ms are left to the microphone). The microphone alone took up to a minute.
- **Wi-Fi picture**: a single stall shorter than a second no longer lowers the picture quality.
- **Waze closes a minute after the drive**, as it was meant to; if the car comes back within that minute, it stays.

## What's new in 1.4.0

Projection only. Before the release these were checked by unit tests only, not on a head unit. Since then, in one car: apps open in their places, but the steering wheel buttons did **not** reach the phone's player.

- **Where apps open, one rule everywhere.** Each phone app has its own place and width, set in the car's Settings → Car screen → **App place and width**, or by a long press in the app list. A dragged divider is for now only. With the dashboard beside an app, a new app takes the dashboard's place; with two apps open, it replaces the one on its side. Home, or closing one of the two apps, brings the dashboard back (a playing video moves to the mini player). Phone opens on the left at 40 % by default.
- **Steering wheel buttons for the playing phone app**, such as YouTube Music, not only xFermaTube's own player. Not reliable in 1.4.0, see 1.4.1.
- **Gemini finds nearby places**: "the nearest pharmacy" or "a charger nearby" makes Waze search around the car.
- **Car volume** (Android 13 or newer): once the phone's media sound really goes to the car, its volume is raised to the maximum, so the car's knob alone sets the level. The phone's own speaker and headphones keep their volume.

## After a reboot or update

- **In-app updates** keep everything: the install record, the connection mode, the pairing and your delays. In the car, Projection comes back by itself after the update.
- **Installed some other way** (a new APK by hand): with Android Auto, the guided setup offers the install-record fix again.
- **Car sound and Waze** start by themselves the next time the phone is on Wi-Fi after a restart or an app update. If they don't, tap **Start now** in Settings → Car sound and Waze; its line says why it stopped. If Android dropped the pairing, the guided setup opens and asks you to pair once more. Android does that 7 days after each pairing, unless you turn on **Keep the pairing** in the same place.
- **Settings → Check car setup** shows the current state any time: green is fine, amber is optional or worth a look, red needs a fix.

## Permissions and why

Everything is asked on the phone, when the feature that needs it is set up. Saying no only turns that feature off.

| Permission | Used for | When asked |
|---|---|---|
| Microphone | Auto sync listens to the car's speakers for a few seconds. Only a loudness curve is kept, in memory. Gemini by voice (Projection, only with your own key) listens while you talk to it and sends that to Google. | Guided setup (optional) |
| Camera | The one-time camera check. Only brightness values are kept. | When the check starts |
| Videos (Android 13+) or storage | Playing your own video files from the Files page | When you open Files or add a folder |
| Test GPS (given by the car sound helper, not asked from you) | Optional, Projection: the phone navigates by the car's GPS while connected, as Android Auto does. It replaces the phone's GPS for every app during the drive and is taken back when the car is gone. | Only if you set **GPS** to **Car** in the car screen's settings |
| Notifications | Update offers, the pairing code and "could not start" notices | Guided setup |
| Install apps | The install-record fix and updates reinstall the app's own APK. Nothing else is installed. | When you tap Fix or Update |
| Bluetooth and Nearby devices | Wireless Projection: the car's Bluetooth starts the Wi-Fi connection | Only if you choose wireless |
| Approximate location, all the time | Projection weather that follows the car (the car screen runs while the phone shows something else). Coordinates are rounded to about 1 km for the Open-Meteo forecast; the phone's own geocoder names the place. | Only if you choose "follow the car". **Use a city instead** needs no location at all. |
| Notification access | Calls and messages on the dashboard (badges, Reply); finding the phone app that plays, for the steering wheel buttons | Guided setup, Projection only (optional) |
| Display over other apps | The optional Samsung fix for a frozen car picture | Only if you turn that fix on |
| Developer options, USB debugging, Wireless debugging | Car sound and Waze run through the phone's own debugging connection, no computer involved. The pairing also lets the app turn Wireless debugging on when it starts them after a restart. | Car sound and Waze setup |

About debugging: Developer options and USB debugging stay on while you use car sound and Waze. Some apps, often banking, payment or work apps, warn or refuse to open while they are on. To undo it, turn off **Use Phone Apps** in Settings → Car sound and Waze, then turn off Developer options in the phone's Settings (System → Developer options). Car sound and Waze then stop until you set them up again.

## In the car

Sync isn't instant. A new video can take up to a minute to settle, longer if it's quiet or the car is noisy. Until then the app uses the last delay it measured.

The small **⏱ 480 ms** label in the corner of the video shows the current delay. Tap it for **−10 / +10** and **Auto**. If you nudge the delay right after a measurement, the app remembers the correction and keeps applying it. You can drag the label anywhere, or hide it in settings.

The player bar sizes itself to the car screen. If the buttons still look too big or too small in your car, change it in the player's **More → Controls size**; the bar changes at once.

A synced video is drawn at 30 frames a second at most, which keeps the phone cooler. With no delay set it plays at its own rate.

Playback speed (**More → Speed**) stays on the next YouTube videos too, unless you tick **Only this video**.

The small **←** under the side handle goes back with one tap, so you don't have to open the side menu each time. It moves with the handle when you drag it.

If sync ever feels off, run the camera check again (Settings → Sync sound and picture) before fiddling by hand.

In the Web browser, Auto works on most sites. Protected video (paid TV and the like) is delayed differently and reacts to a change only after about 20 seconds, so set it with −10 / +10. The app remembers it per site. Players inside an iframe aren't delayed yet.

**Don't watch while driving.** The app has no driving lock of its own, and in my car the video keeps playing on the move. That's for passengers, or for when you're parked. Follow your local laws.

## Troubleshooting

**Only *xF Audio* shows up in the car.** Open the app on the phone → Settings → Help and troubleshooting → **Android Auto install check**. It tells you whether Android Auto accepts the install and offers **Fix now** if it doesn't. Also check that Unknown sources is ticked, then unplug and reconnect. Look on the car screen itself: the phone's *Customize launcher* list sometimes hides the video app when no car is connected.

`adb install -i com.android.vending` from a PC isn't enough, because Android Auto also checks who started the install.

**Grey or black car screen, huge buttons, or the picture freezes when the phone is locked.** That was the newer Android Auto (18.2 and up) and is fixed since v1.1. On Samsung there's an extra option if it still happens: Settings → Help and troubleshooting → **Extra help for a frozen car picture**.

When you open an issue, include your phone model, Android and Android Auto version, USB or wireless, and Settings → Help and troubleshooting → **App log** → **Copy**. Have a quick look before posting it.

## Privacy

There are no ads, analytics, accounts or servers of mine. Nothing is sent to me.

- For sync, the microphone only runs during measurements. The sound is turned into a loudness curve in memory and thrown away. Nothing is recorded or uploaded. When Android silences the app's microphone (Projection, with another app on the phone's screen), the car sound helper on the same phone listens instead, in the same way ([`XfMicRecorder.java`](fermatax/modules/web/src/main/java/me/aap/fermata/addon/web/yt/XfMicRecorder.java)).
- The camera is only used during the camera check, and only brightness values are kept ([`XfCamSync.java`](fermatax/modules/web/src/main/java/me/aap/fermata/addon/web/yt/XfCamSync.java)).
- The update check is a single request to GitHub ([`XfUpdate.java`](fermatax/fermata/src/main/java/me/aap/fermata/xf/XfUpdate.java)).
- Projection weather asks Open-Meteo for the forecast with coordinates rounded to about 1 km, and the phone's own geocoder (Android's location service) for the place name. A city you type is looked up with the phone's geocoder, and with Open-Meteo's place search when the phone has no geocoder or it finds nothing. Neither the coordinates nor the city name are written to the app log ([`XfWeatherPlace.java`](fermatax/fermata/src/main/java/me/aap/fermata/xf/XfWeatherPlace.java)).
- Gemini by voice sends what you say after pressing the voice button, and the answers, between your phone and Google's Gemini API under your own key. The key is kept encrypted on the phone (Android Keystore) and goes nowhere but to Google. What was said, and where a route goes, is never written to the app log.
- The car's GPS, if you turn it on, is passed to the phone and forgotten: never stored, never logged, never sent anywhere by the app.
- Local files are read on the phone only; their names are not written to the app log.
- Websites in the browser never get the microphone, camera or location.
- YouTube is the regular mobile site, so Google's usual privacy policy applies.

The permission FermataX had for precise location is removed, and access to videos is asked only when you open Files or add a folder of your own files. The app asks only for the approximate location, and only if you want Projection weather that follows the car; with a typed city it never asks. Starting at boot is used only to queue car sound and Waze for the next Wi-Fi after a restart (nothing happens unless the phone is paired) and, with wireless Projection on, to go back to a car whose Bluetooth is already connected. See [Permissions and why](#permissions-and-why) for the rest.

## Building it

You need the Android SDK and a JDK that the Gradle wrapper accepts.

```powershell
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
cd fermatax
.\gradlew.bat verifyWebOnlyProductionGraph fermata:packageAutoDebugUniversalApk
```

Use the **universal** APK from `fermatax/fermata/build/outputs/apk_from_bundle/autoDebug/`, because YouTube lives in a dynamic feature module.

Most of the sync code is in [`xf-video-delay.js`](fermatax/modules/web/src/main/assets/xf-video-delay.js) (picture delay and auto sync, injected into the page) and next to it in `fermatax/modules/web/src/main/java/me/aap/fermata/addon/web/yt/`. The YouTube-only switches are in `fermatax/fermata/src/main/java/me/aap/fermata/xf/`.

The microphone is read through Java's `AudioRecord` rather than the browser's `getUserMedia`, because Android Auto treats `getUserMedia` as a phone call and pauses all media.

Some upstream unit tests refer to modules I removed and aren't maintained here.

## Credits

Built on [Fermata](https://github.com/AndreyPavlenko/Fermata) by Andrey Pavlenko and [FermataX](https://github.com/chuoinho/fermataX) by chuoinho. GPL-3.0, like both of them (see [LICENSE](LICENSE)). Third-party notices: [`fermatax/THIRD_PARTY_NOTICES.md`](fermatax/THIRD_PARTY_NOTICES.md).

The release APK is debug-signed. Not affiliated with YouTube, Google or any car maker.
