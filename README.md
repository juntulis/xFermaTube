<p align="center">
  <img src="docs/icon.svg" width="120" alt="xFermaTube icon">
</p>

<h1 align="center">xFermaTube</h1>

<p align="center">
  YouTube for Android Auto, with the sound and picture actually in sync.
</p>

<p align="center">
  <b><a href="../../releases/latest">Download the latest APK</a></b> · <a href="#install">How to install</a>
</p>

> **New: [1.3.0-alpha.1](../../releases/tag/v1.3.0-alpha.1) (early alpha).** Projection mode: the phone drives the car screen itself, with its own dashboard, split screen with Waze, car sound and the car's voice button for Gemini. Plus a guided car setup and regrouped phone settings. Code and README on the [`alpha` branch](../../tree/alpha). It's rough, so 1.2.3 below stays the stable version, and the app will not update itself to the alpha.

## Why this exists

I wanted to watch YouTube on the car screen while parked or charging. Every Android Auto video app I tried had the same problem: the sound came about 300 ms after the picture. Android Auto buffers audio on its way to the car, and the player on the phone doesn't know about it, so lips and voices never match. A few apps had an "audio delay" setting, but it didn't help with Android Auto, and they're closed source, so I couldn't fix them.

So I took [FermataX](https://github.com/chuoinho/fermataX) (a fork of [Fermata](https://github.com/AndreyPavlenko/Fermata)), threw out everything except YouTube and added sync that measures itself.

## How it works

You can't make sound that's already in the car's buffer play earlier, so the app holds the picture back instead. Video frames are copied to a canvas and shown a few hundred milliseconds later, lined up with what comes out of the speakers.

The delay is measured with the phone's microphone. A few seconds after a video starts, and again from time to time, the app listens to the car's speakers and compares that with the video's soundtrack. On sites where it can't get the soundtrack (DRM video, Stremio) it plays a short tone of its own, too high to hear, and times that instead. USB and wireless Android Auto have different delays, so each keeps its own.

The microphone can't catch everything, so there is also a one-time camera check: the car screen flashes and beeps, the phone watches it and fixes the last few tens of milliseconds. Do it once for USB and once for wireless. It makes a real difference.

Besides YouTube there's a simple browser for other video sites, with the same sync. In the car you also get a player bar with chapters, quality and subtitles, and a side menu built for a touch screen in a car.

## Install

Android Auto only shows video apps that look like they came from the Play Store. Installing the APK the normal way is enough to get the app on your phone, but the car will then show only the audio entry. The app can fix that itself.

1. In Android Auto settings on the phone, tap **Version** ten times, then **⋮** → **Developer settings** → tick **Unknown sources**.
2. Download the APK from the [latest release](../../releases/latest) (arm64 phones) and open it. If Play Protect complains, let it scan or install anyway.
3. Open xFermaTube on the phone and tap **Fix now** → **Open the setting** (allow, go back) → **Reinstall now** → **Update**. When you open the app again it says *Install source fixed*.
4. Allow the microphone. The car screen can't show that prompt, so do it on the phone.
5. Connect to the car and open **xFermaTube** (the play icon). *xF Audio* (the speaker icon) is only for the media card and steering wheel buttons.
6. The first time, the phone offers the camera check. Park, tap **Start**, point the back camera at the car screen and hold still for about a minute.

If you want YouTube with your account, sign in on the phone. The car uses the same session.

Updates: the app checks GitHub once a day and offers new versions on the phone (never betas). Tapping **Update** installs it the same way as **Fix now**, so the car keeps showing it. You can turn the check off in Settings → Updates.

[AAenabler](https://github.com/malebuffy/AAEnabler) also works if you prefer it. Then you don't need **Fix now**.

## In the car

Sync isn't instant. A new video can take up to a minute to settle, longer if it's quiet or the car is noisy. Until then the app uses the last delay it measured.

The small **⏱ 480 ms** label in the corner of the video shows the current delay. Tap it for **−10 / +10** and **Auto**. If you nudge the delay right after a measurement, the app remembers the correction and keeps applying it. You can drag the label anywhere, or hide it in settings.

The player bar sizes itself to the car screen. If the buttons still look too big or too small in your car, change it in the player's **More → Controls size**; the bar changes at once.

Playback speed (**More → Speed**) stays on the next YouTube videos too, unless you tick **Only this video**.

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

- The microphone only runs during sync measurements. The sound is turned into a loudness curve in memory and thrown away. Nothing is recorded or uploaded ([`XfMicRecorder.java`](fermatax/modules/web/src/main/java/me/aap/fermata/addon/web/yt/XfMicRecorder.java)).
- The camera is only used during the camera check, and only brightness values are kept ([`XfCamSync.java`](fermatax/modules/web/src/main/java/me/aap/fermata/addon/web/yt/XfCamSync.java)).
- The update check is a single request to GitHub ([`XfUpdate.java`](fermatax/fermata/src/main/java/me/aap/fermata/xf/XfUpdate.java)).
- Websites in the browser never get the microphone, camera or location.
- YouTube is the regular mobile site, so Google's usual privacy policy applies.

The permissions FermataX had for location, storage and starting at boot are removed. *Install apps* is only used by Fix now and updates, and *Display over other apps* only by the optional Samsung fix.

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
