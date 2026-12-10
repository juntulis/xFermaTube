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

> **This is the `alpha` branch (1.3.0-alpha.2): Projection, the car dashboard, car sound and Waze.** Early and rough. Get its APK from the [v1.3.0-alpha.2 pre-release](../../releases/tag/v1.3.0-alpha.2), not from "latest". The stable version is [v1.2.3](../../releases/tag/v1.2.3) on `main`, and it will not update itself to this alpha. Installing the alpha over 1.2.3 is fine; to go back, install 1.2.3 again.

## Why this exists

I wanted to watch YouTube on the car screen while parked or charging. Every Android Auto video app I tried had the same problem: the sound came about 300 ms after the picture. Android Auto buffers audio on its way to the car, and the player on the phone doesn't know about it, so lips and voices never match. A few apps had an "audio delay" setting, but it didn't help with Android Auto, and they're closed source, so I couldn't fix them.

So I took [FermataX](https://github.com/chuoinho/fermataX) (a fork of [Fermata](https://github.com/AndreyPavlenko/Fermata)), threw out everything except YouTube and added sync that measures itself.

## How it works

You can't make sound that's already in the car's buffer play earlier, so the app holds the picture back instead. Video frames are copied to a canvas and shown a few hundred milliseconds later, lined up with what comes out of the speakers.

The delay is measured with the phone's microphone. A few seconds after a video starts, and again from time to time, the app listens to the car's speakers and compares that with the video's soundtrack. On sites where it can't get the soundtrack (DRM video, Stremio) it plays a short tone of its own, too high to hear, and times that instead. USB and wireless Android Auto have different delays, so each keeps its own.

The microphone can't catch everything, so there is also a one-time camera check: the car screen flashes and beeps, the phone watches it and fixes the last few tens of milliseconds. Do it once for USB and once for wireless. It makes a real difference.

Besides YouTube there's a simple browser for other video sites, with the same sync. In the car you also get a player bar with chapters, quality and subtitles, and a side menu built for a touch screen in a car.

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

### Projection (dashboard, car sound, Waze)

Experimental. Instead of Android Auto, the phone drives the car screen itself, by cable or over the car's Wi-Fi. You get a car dashboard and the phone's sound in the car, and Waze on the car screen.

1. Open xFermaTube on the phone. In the guided setup, at **How do you connect?**, choose **xFermaTube Projection by cable** or **over the car's Wi-Fi** (Android 13 or newer). Only wireless asks for Bluetooth and Nearby devices.
2. Turn Google's Android Auto app off when the setup opens its App info page (it would take the car first).
3. Set up **car sound and Waze** once on this phone: about 2 minutes on Wi-Fi, no computer (Android 13 or newer; older phones need root). Read the note on the first screen: Developer options and USB debugging stay on, and some apps mind that (see [Permissions and why](#permissions-and-why)).
4. The remaining rows are optional: weather, calls and messages, and the microphone for auto sync.
5. Plug in, or start the car with the phone's Bluetooth on for wireless.

To go back: Settings → Car connection → **Use Android Auto**.

What you get on the car screen:

- **Dashboard**: continue watching, a mini player, a Waze navigation card, the weather, the audio-delay chip, badges for unread messages and missed calls, and a night mode.
- **Messages**: **Reply** with the car's keyboard or by voice. Nothing is sent until you confirm it.
- **Voice assistant** (in progress, experimental): the car's voice button opens Gemini by default, and navigation requests go to Waze. Keep Google Maps enabled on the phone: Gemini opens Maps, and xFermaTube passes the route on to Waze.

### Both ways

If you want YouTube with your account, sign in on the phone. The car uses the same session.

Updates: the app checks GitHub once a day and offers new versions on the phone (never betas). Tapping **Update** installs it the same way as the install-record fix, so the car keeps showing it. You can turn the check off in Settings → Updates.

## After a reboot or update

- **In-app updates** keep everything: the install record, the connection mode, the pairing and your delays.
- **Installed some other way** (a new APK by hand): with Android Auto, the guided setup offers the install-record fix again.
- **Car sound and Waze** start by themselves the next time the phone is on Wi-Fi after a restart or an app update. If they don't, tap **Start now** in Settings → Car sound and Waze; its line says why it stopped. If Android dropped the pairing, the guided setup opens and asks you to pair once more.
- **Settings → Check car setup** shows the current state any time: green is fine, amber is optional or worth a look, red needs a fix.

## Permissions and why

Everything is asked on the phone, when the feature that needs it is set up. Saying no only turns that feature off.

| Permission | Used for | When asked |
|---|---|---|
| Microphone | Auto sync listens to the car's speakers for a few seconds. Only a loudness curve is kept, in memory. | Guided setup (optional) |
| Camera | The one-time camera check. Only brightness values are kept. | When the check starts |
| Notifications | Update offers, the pairing code and "could not start" notices | Guided setup |
| Install apps | The install-record fix and updates reinstall the app's own APK. Nothing else is installed. | When you tap Fix or Update |
| Bluetooth and Nearby devices | Wireless Projection: the car's Bluetooth starts the Wi-Fi connection | Only if you choose wireless |
| Approximate location, all the time | Projection weather that follows the car (the car screen runs while the phone shows something else). Coordinates are rounded to about 1 km for the Open-Meteo forecast; the phone's own geocoder names the place. | Only if you choose "follow the car". **Use a city instead** needs no location at all. |
| Notification access | Calls and messages on the dashboard (badges, Reply) | Guided setup, Projection only (optional) |
| Display over other apps | The optional Samsung fix for a frozen car picture | Only if you turn that fix on |
| Developer options, USB debugging, Wireless debugging | Car sound and Waze run through the phone's own debugging connection, no computer involved. The pairing also lets the app turn Wireless debugging on when it starts them after a restart. | Car sound and Waze setup |

About debugging: Developer options and USB debugging stay on while you use car sound and Waze. Some apps, often banking, payment or work apps, warn or refuse to open while they are on. To undo it, turn off **Use Phone Apps** in Settings → Car sound and Waze, then turn off Developer options in the phone's Settings (System → Developer options). Car sound and Waze then stop until you set them up again.

## In the car

Sync isn't instant. A new video can take up to a minute to settle, longer if it's quiet or the car is noisy. Until then the app uses the last delay it measured.

The small **⏱ 480 ms** label in the corner of the video shows the current delay. Tap it for **−10 / +10** and **Auto**. If you nudge the delay right after a measurement, the app remembers the correction and keeps applying it. You can drag the label anywhere, or hide it in settings.

The player bar sizes itself to the car screen. If the buttons still look too big or too small in your car, change it in the player's **More → Controls size**; the bar changes at once.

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

- The microphone only runs during sync measurements. The sound is turned into a loudness curve in memory and thrown away. Nothing is recorded or uploaded ([`XfMicRecorder.java`](fermatax/modules/web/src/main/java/me/aap/fermata/addon/web/yt/XfMicRecorder.java)).
- The camera is only used during the camera check, and only brightness values are kept ([`XfCamSync.java`](fermatax/modules/web/src/main/java/me/aap/fermata/addon/web/yt/XfCamSync.java)).
- The update check is a single request to GitHub ([`XfUpdate.java`](fermatax/fermata/src/main/java/me/aap/fermata/xf/XfUpdate.java)).
- Projection weather asks Open-Meteo for the forecast with coordinates rounded to about 1 km, and the phone's own geocoder (Android's location service) for the place name. A city you type is looked up with the phone's geocoder, and with Open-Meteo's place search when the phone has no geocoder or it finds nothing. Neither the coordinates nor the city name are written to the app log ([`XfWeatherPlace.java`](fermatax/fermata/src/main/java/me/aap/fermata/xf/XfWeatherPlace.java)).
- Websites in the browser never get the microphone, camera or location.
- YouTube is the regular mobile site, so Google's usual privacy policy applies.

The permissions FermataX had for precise location and storage are removed. The app asks only for the approximate location, and only if you want Projection weather that follows the car; with a typed city it never asks. Starting at boot is used only to queue car sound and Waze for the next Wi-Fi after a restart, and does nothing unless the phone is paired. See [Permissions and why](#permissions-and-why) for the rest.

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
