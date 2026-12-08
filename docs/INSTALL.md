# Installing Vcast in OBS Studio

Vcast works with **OBS Studio 32.2 or newer** (Help → About shows your version; update OBS if it is older) on Windows 10/11, macOS 13+ (Apple
Silicon and Intel) and Ubuntu 24.04.

## 1. Download

Get the files from the [website](https://abahvictor360-sketch.github.io/Vcast/)
or the [latest release](https://github.com/abahvictor360-sketch/Vcast/releases/latest):

| Your device | File |
| --- | --- |
| Windows 10/11 | `vcast-…-windows-x64-Installer.exe` (or the `.zip` for a manual install) |
| Mac (macOS 13+, Apple Silicon and Intel) | `vcast-…-macos-universal.pkg` |
| Ubuntu 24.04 | `vcast-…-x86_64-linux-gnu.deb` |
| Android phone or tablet | `vcast-android.apk` (see [Android app](#android-app) below) |
| Android TV, Google TV, Fire TV | `vcast-tv.apk` (see [Vcast TV](#vcast-tv-for-android-tv-google-tv-and-fire-tv) below) |

iPhones, iPads and Macs need nothing extra: they cast with their built-in
Screen Mirroring.

### What you need

| Device | Requirement |
| --- | --- |
| Computer running OBS | OBS Studio 32.2 or newer, on the same Wi‑Fi / network as the phone |
| iPhone / iPad | Any model with **Screen Mirroring** in Control Center |
| Mac (as the device being cast) | Screen Mirroring in the menu bar's Control Center |
| Android | Android 8.0 or newer. Phone **sound** needs Android 10 or newer |
| Laptop / Chromebook | Chrome, Edge, Firefox or Safari |

## 2. Install

**Close OBS Studio first.**

### Windows

1. Double-click **`vcast-…-windows-x64-Installer.exe`**.
2. If Windows SmartScreen says *"Windows protected your PC"*, click
   **More info → Run anyway**. The installer isn't code-signed yet.
3. Click **Next / Install**. Vcast installs into
   `C:\ProgramData\obs-studio\plugins\vcast`. It also allows OBS through
   Windows Firewall on private networks, so phones can reach it.
4. Start OBS.

<details><summary>Manual install from the .zip instead</summary>

Unzip it and copy the `vcast` folder into
`C:\ProgramData\obs-studio\plugins\`. You should end up with
`C:\ProgramData\obs-studio\plugins\vcast\bin\64bit\vcast.dll`. The first time
a phone connects, Windows asks whether to allow OBS on the network. Tick
**Private networks** and click **Allow**.
</details>

### macOS

1. Double-click **`vcast-…-macos-universal.pkg`**.
2. If macOS says the package *"can't be opened because it is from an
   unidentified developer"*, close the message. Then **right-click the
   .pkg → Open → Open**. You can also go to **System Settings → Privacy &
   Security** and click **Open Anyway**.
3. Follow the installer. It puts `vcast.plugin` in
   `~/Library/Application Support/obs-studio/plugins/`.
4. Start OBS. If macOS asks whether OBS may *"find devices on your local
   network"* or *"accept incoming connections"*, click **Allow**. AirPlay and
   phone casting need both.

<details><summary>Manual install</summary>

Copy `vcast.plugin` to `~/Library/Application Support/obs-studio/plugins/`
(press ⌘⇧G in Finder and paste that path). If OBS doesn't load it, run
`xattr -dr com.apple.quarantine ~/Library/Application\ Support/obs-studio/plugins/vcast.plugin`
in Terminal.
</details>

### Ubuntu / Linux

```sh
sudo apt install ./vcast-*-x86_64-linux-gnu.deb
```

## 3. Check that it loaded

In OBS, open **Docks → Vcast**. A **Vcast** panel appears. If it doesn't, go
to **Help → Log Files → View Current Log** and search for `vcast`.

## 4. Show a phone or laptop screen in OBS

In the Vcast dock, click **Add screen receiver to scene**. You can also use
**+** in *Sources* → **Vcast Screen Receiver**. The device must be on the
**same Wi‑Fi / network** as the OBS computer.

**1920 × 1080.** Every cast arrives as a 1920 × 1080 picture, scaled to fit
with black bars when the shape differs (change it under *Picture size* in the
source's properties). For the **Program output** to be 1920 × 1080 too, OBS
itself must be set to that size. If it isn't, the Vcast dock shows an orange
note with a **Set OBS to 1920 x 1080** button. Click it (stop streaming and
recording first). This is the same as **Settings → Video → Base (Canvas) and
Output (Scaled) Resolution → 1920x1080**.

| Device | How to cast |
| --- | --- |
| **iPhone / iPad** | Open **Control Center** → **Screen Mirroring** → pick **Vcast (your computer name)** |
| **Mac** | Menu bar **Control Center** → **Screen Mirroring** → **Vcast (…)** |
| **Android** | Install the **Vcast** app (see below), open it, tap your OBS computer, then **Cast screen → Start now**. For the phone's camera use the separate **Vcast Camera** app |
| **Windows laptop, Chromebook, Linux, Mac** | In Chrome, Edge, Firefox or Safari open the address shown in the dock, e.g. `https://192.168.1.20:8443`, and press **Share screen** |

**Laptop browsers warn about the certificate.** Vcast uses a private
certificate made on your computer, so the browser says *"Your connection is
not private"*. Click **Advanced → Proceed to 192.168.x.x (unsafe)**. In
Firefox click *Accept the Risk and Continue*. Your browser only needs this
once.

### iPhone, iPad and Mac

1. Open **Control Center**. On iPhone X and newer, swipe down from the
   top-right corner; on a Mac, click the Control Center icon in the menu bar.
2. Tap **Screen Mirroring** and choose **Vcast (your computer name)**.
3. The screen appears in OBS within a few seconds, with the phone's sound.
   Turn the phone sideways for a landscape picture; Vcast refits it
   automatically.
4. To stop, open Control Center → **Screen Mirroring** → **Stop Mirroring**.

If the phone asks for an AirPlay code, it is looking at a different device:
pick the entry that starts with **Vcast**.

### Android app

**Install it (once).** The app isn't in the Play Store, so Android asks a
couple of extra questions:

1. Download `vcast-android.apk` on the phone. You can scan the QR code on the
   [website](https://abahvictor360-sketch.github.io/Vcast/#download), use the
   [latest release](https://github.com/abahvictor360-sketch/Vcast/releases/latest),
   or open `https://<OBS address>:8443/android` (the address in the Vcast
   dock plus `/android`; accept the certificate warning).
2. Open the downloaded file. When Android says your browser *isn't allowed
   to install unknown apps*, tap **Settings**, turn on **Allow from this
   source**, and go back.
3. If **Google Play Protect** warns about an unknown app, tap **More details →
   Install anyway**. It warns about every app that isn't from the Play Store.

**Cast.**

1. Open **Vcast**. Your OBS computer appears under *OBS receivers on this
   network* within a few seconds. If it doesn't, tap **Connect by address**
   and type the IP shown in the Vcast dock, e.g. `192.168.1.20`.
2. Optional: pick **720p** or **1080p**, and tick **Share phone audio** to send
   the phone's sound (Android 10+). Allow the audio permission when asked;
   Vcast only records what apps play, never the microphone.
3. Tap your computer, then **Cast screen**. Android 14 and newer ask whether
   to share **one app** or the **entire screen**: choose **Entire screen**. Tap
   **Start now**.
4. To stop, tap **Stop** in the app or in the Vcast notification.

**One-tap casting.** Add the **Cast to OBS** tile to Quick Settings (swipe down
twice, tap the pencil/edit icon, drag the tile into place, or use **Add tile to
Quick Settings** in the app). Tapping it casts to the OBS you used last; tap
it again to stop.

### Phone camera (and microphone) into OBS

**Step-by-step guide with screenshots: [CAMERA.md](CAMERA.md).**

Any phone can send its **camera** to OBS as a live camera source, with its
microphone, over the same Wi‑Fi or hotspot (no internet needed). Add a *Vcast
Screen Receiver* source first (see above).

- **Android: the Vcast Camera app.** Install **Vcast Camera**
  (`vcast-camera.apk` from the release, or open `https://<PC-IP>:8443/camera`
  on the phone). Open it, tap the receiver button and pick your OBS (or type
  its address), then press **Start**. Allow the camera and microphone the
  first time. The preview fills the screen before and while you send.
  - Buttons on the screen: start/stop, front/back camera, microphone on/off,
    **grid lines** on/off, flashlight and **orientation** (Auto, Portrait or
    Landscape). OBS refits the picture when it turns.
  - **Settings:** resolution (720p / 1080p), frame rate (30 / 60 where the
    phone supports it), zoom (slider or pinch), focus (auto, tap to focus,
    locked), exposure, **white balance** (auto, presets or a Kelvin slider),
    **ISO** and shutter speed, stabilization, mirror for the front camera and
    bitrate. Only what the phone's camera supports is shown, and the app
    remembers your choices.
  - It keeps sending with the screen off (a notification has Stop and Switch
    camera).
- **iPhone and iPad: the Vcast Camera app.** Install `vcast-camera.ipa` from
  the release with Sideloadly or AltStore (it is not on the App Store; with a
  free Apple ID it must be reinstalled every 7 days). It has the same
  controls: grid lines, orientation, zoom, focus, exposure, white balance,
  ISO and shutter. Full steps are in `ios/README.md`.
- **Networks that work for both apps:** a Wi‑Fi router with or without
  internet, the phone's own hotspot with the PC joined to it, or another
  phone's hotspot that both join. Mobile data can be on or off; the app keeps
  the camera on the local network and shows which network it is using. If
  the Wi‑Fi drops for a moment it shows **Reconnecting…** and carries on.
- **Any phone without the app (browser):** in the phone's browser
  (Safari or Chrome), open the address shown in the Vcast dock, e.g.
  `https://192.168.1.20:8443`. Accept the certificate warning, press
  **Start camera** and allow the camera and microphone. **Switch camera**
  changes between front and back. Keep the page open with the screen on while
  you film.
  - **Camera settings** (tap to open): frame rate (24 / 30 / 60 fps) and
    quality before you start.
  - Once the camera is on, the controls this phone supports appear there:
    zoom, flashlight, focus (auto, tap the preview to focus, or locked at a
    distance), brightness or shutter, and white balance (daylight, cloudy,
    indoor, fluorescent).
  - The page remembers your choices on that phone. iPhones offer fewer of
    these controls in the browser than Android phones do.
- **Laptop webcam:** open the same address in a laptop browser, choose
  **📷 Camera** and press **Start camera**.

### Apps that show black or have no sound

Netflix, Disney+, Prime Video, banking apps and other protected apps block
screen recording on iPhone and Android, so they appear black in OBS. On
Android some apps also refuse to share their sound. That is the app's own
setting and no casting tool can get around it. YouTube, games, photos,
browsers and most other apps work.

### More than one device

Only one device shows at a time. When another device starts casting, it
replaces the current one, like a TV. To show two phones at once, add a second
*Vcast Screen Receiver* source and give it a different name in its
properties.

### Win + K from a Windows laptop (and Android Cast / Smart View) — Windows PCs only

The Windows **Win + K** "Cast" panel, Samsung **Smart View** and Android's
**Cast / Screen Cast** button use Miracast. Vcast receives it through the
Miracast receiver built into Windows:

1. **Once:** tick *Enable Win+K casting* in the Vcast installer (it is on by
   default). Or click **Install Wireless Display** in the source's
   properties. This adds the Windows feature *Wireless Display*. It needs
   internet and can take a few minutes. You can also add it yourself under
   **Settings → System → Optional features → Add a feature → Wireless Display**.
2. In OBS, click **Add Win+K receiver to scene** in the Vcast dock. Vcast
   starts Windows' *Wireless Display* window, puts it behind OBS and shows
   its picture in the source, scaled to fit **1920 × 1080**.
3. On the laptop press **Win + K** and pick the OBS computer's name. On
   Android, open Quick Settings → **Cast / Smart View / Screen Cast** and pick
   the same name.
4. The first time, Windows on the OBS PC may ask whether to allow the
   device. Click **Allow** (it is behind OBS; check the taskbar).

Tips:

- Don't close or minimise the *Wireless Display* window while casting.
  It can stay behind OBS. If it is closed, Vcast reopens it within 30 seconds
  while the source is visible. Untick *Start Windows' Wireless Display
  receiver automatically* if you don't want that.
- The cast's sound comes into the Win+K source. If you hear it twice, mute
  *Desktop Audio* or untick *Include the cast's sound*.
- Both PCs need Wi-Fi adapters that support Miracast (most do). If the
  *Wireless Display* window says the PC can't receive, its Wi-Fi driver
  doesn't support it. Use the cast web page instead.
- **Settings → System → Projecting to this PC** controls who may connect.
  *Available everywhere on secure networks* works best.

## 5. Show OBS on a TV (or another OBS)

**Right-click the OBS screen.** Right-click the big preview in the middle of
OBS (in Studio Mode, the **Program** screen on the right) and open **Cast
Program to**. Vcast lists the TVs it found on your network:

- Click a TV to cast the Program output to it. It gets a tick while casting.
- **Several TVs at once:** right-click again and click another TV. It is added
  to the TVs already playing; all of them show the same Program. Two or three
  TVs work well; wired TVs are best if you use more.
- Click a ticked TV to stop just that one. **Stop all casting** stops every TV.
  **Search for TVs** looks again, and **Add by IP...** adds a TV that wasn't
  found.
- **Start link** gives a link to open in VLC, Kodi or a phone player, and
  **Copy link** copies it.

The same controls are in the **Vcast** dock (**Docks → Vcast**): select a TV
(Ctrl+click to select several) and press **Cast**.

The TV must be on the same network and support DLNA / "screen share" / "media
renderer". Most Samsung, LG, Sony, Philips, Panasonic, Hisense and TCL smart
TVs do. TVs buffer for 2–5 seconds before the picture appears.

### Send the Program to another OBS (OBS to OBS)

Vcast can send one OBS's Program into another OBS. The second OBS can be on another
computer, or on the same one. It works on the same Wi‑Fi, a wired network, or a phone
hotspot, and **no internet is needed**. Uses: a second streaming or recording PC, a
backup recorder, a remote studio feed, or a "screen" scene in a bigger show.

1. **On the receiving OBS**, add a **Vcast Screen Receiver** source (**+** under
   Sources). Give it a clear **Receiver name** in its properties, e.g. `Studio B`.
2. **On the sending OBS**, open the **Vcast** dock (**Docks → Vcast**) and press
   **Search for TVs / OBS**. The other OBS appears with **(OBS)** after its name, e.g.
   *Studio B (OBS) - 192.168.1.50*. It is also listed when you right-click the preview
   → **Cast Program to**.
3. Select it and press **Cast**. The receiving OBS shows the Program, with its sound,
   about half a second behind.

![The sending OBS lists the other OBS](images/obs-to-obs/sender-dock.png)

![The receiving OBS shows the Program](images/obs-to-obs/receiver-obs.png)

- **Not listed?** Use **Add by IP...** and type the receiver's address with its port.
  It is shown in the receiver's properties under *Phone camera*, e.g.
  `192.168.1.50:48690`. Allow OBS through the receiving computer's firewall on private
  networks.
- **Several OBS at once:** select more than one (Ctrl+click), or cast again to add
  another. TVs and OBS can be mixed.
- If the network drops or the other OBS restarts its source, the sender reconnects by
  itself every 2 seconds. **Stop** ends the feed.
- The Program is sent at the Vcast settings' size and bitrate (Vcast dock →
  **Settings**). The receiving OBS fits it to its canvas.
- An OBS never lists its own receivers, so it can't send its Program into itself.

### Vcast TV for Android TV, Google TV and Fire TV

Install the free **Vcast TV** app on an Android TV, Google TV, Fire TV or
Android TV box (Android 7.1 or newer) and it becomes a screen that OBS can
cast to. Phones with the Vcast app, and DLNA casting apps, can cast to it too.
Put it on as many TVs as you like and cast to all of them at once.

**Install it with the Downloader app (easiest, no computer needed):**

1. On the TV, open the **Google Play Store** (or the **Amazon Appstore** on
   Fire TV), search for **Downloader** (by AFTVnews) and install it.
2. Allow Downloader to install apps:
   - **Android TV / Google TV:** Settings → Apps → Security & restrictions →
     **Unknown sources** → turn on **Downloader**. (On some TVs: Settings →
     Device Preferences → Security & restrictions.)
   - **Fire TV:** Settings → My Fire TV → Developer options →
     **Install unknown apps** → turn on **Downloader**. If you don't see
     Developer options, open Settings → My Fire TV → About and click the
     device name 7 times.
3. Open Downloader, type `abahvictor360-sketch.github.io/Vcast/tv` and press
   **Go**. It downloads `vcast-tv.apk`. **No internet?** Type the address
   shown in OBS's Vcast dock instead, e.g. `192.168.43.20:8443/tv`: OBS
   hands out the app itself.
4. Press **Install**, then **Open**.

**Other ways to install:** copy `vcast-tv.apk` from the
[latest release](https://github.com/abahvictor360-sketch/Vcast/releases/latest)
to a USB stick and open it with a file manager on the TV, or from a computer
run `adb connect <tv-ip>` and `adb install vcast-tv.apk`.

**Vcast in the TV's Inputs list:** once installed, **Vcast** is registered as a
TV input. On Sony, Philips, TCL, Hisense and other Android / Google TV
televisions, press the remote's **Input / Source** button and choose **Vcast**,
like HDMI 1. (Some TVs hide app inputs until you turn them on under
Settings → Inputs.) On streaming boxes (Chromecast with Google TV, Shield,
Mi Box) it appears as a channel source in the **Live Channels** app. Fire TV has
no input list; use the app there.

**Use it:** open **Vcast TV**, or switch to the **Vcast** input.

**Picture size:** the cast fills the whole TV screen. OBS sends a 1920 × 1080
picture by default (Vcast settings → Resolution → *Fill the TV screen*). In
Vcast TV, press **OK** or **Menu** on the remote while a cast is showing to
switch between *Fill screen*, *Fit (black bars)* and *Zoom (crop edges)*, or
change **Picture** on the home screen. It shows *Ready*, the TV's name and its IP
address. In OBS, right-click the preview → **Cast Program to** → pick the TV.
If the TV isn't listed, choose **Add by IP...** and type the address shown on
the TV. Do the same on every TV, then add them one by one from the right-click
menu to play the Program on all of them at once.

### TVs that OBS can't find (VIDAA / Hisense, Polystar and others): use the TV's web browser

Some TVs can't be cast to from a computer. VIDAA TVs (Hisense, Polystar, Toshiba
and others) are like this: they have no "content sharing" or "media renderer"
setting, and you can't install apps on them. Instead, the TV's own **web
browser** can play the OBS Program:

1. In OBS, right-click the preview → **Cast Program to** → **Start link**
   (skip this step if you're already casting to another TV).
2. The same menu now shows **TV web browser: http://192.168.x.x:8090/tv**.
   Clicking it copies the address, which is also shown in the Vcast dock.
3. On the TV, open the **Browser** app (on VIDAA: Home → Apps → Browser) and
   type that address exactly, starting with `http://` and ending with `:8090/tv`.
4. Press **OK** on the remote at **Start (with sound)**. The picture fills the
   screen. On the remote, **OK** turns the sound on or off, and **left / right**
   switches between *fill screen* and *keep shape*.

The TV and the computer must be on the same Wi-Fi or hotspot; no internet is
needed. The delay is about half a second, which is a little more than with
casting. Bookmark the page on the TV to open it next time. If the TV's browser
says it can't play the video, it's too old for live video in the browser: use
an HDMI cable, or plug a cheap Android TV / Google TV / Fire TV stick into the
TV and install Vcast TV on it (above).

### What gets sent: pictures, videos and sound

Vcast sends exactly what is in the OBS **Program**. That includes images and
slideshows, video files of any length, cameras, phone casts, browser sources
and text. Videos keep playing for as long as OBS plays them: there is no time
limit. During a 15-minute test with a 30-minute video, the picture stayed in
sync and the browser never needed to reconnect. If a viewer's Wi‑Fi drops,
the TV and browser players reconnect by themselves.

**Sound, including your microphone.** Vcast sends OBS's main audio mix: every
source in the **Audio Mixer** (Mic/Aux, Desktop Audio, video files, phone
casts), as long as it isn't muted. To send your microphone, check it moves in
the Audio Mixer when you speak.
- Vcast settings → **Sound** can pick another OBS audio track (2–6) if you use
  tracks to keep some sounds off the TV.
- In Audio Mixer → ⋮ → *Advanced Audio Properties* you choose which sources go
  to which track.

## 6. Share the Program as a link (any browser, on Wi-Fi or over the internet)

Anyone can watch the OBS Program in a web browser, on a phone, tablet, laptop
or smart TV, with no app. Open the share window in one of these ways:
- **Tools → Vcast: Share Program link**
- right-click the preview → **Cast Program to** → **Share Program link…**
- the **Share link…** button in the Vcast dock.

Opening the window starts the link.

**On the same Wi-Fi or hotspot.** Viewers open `http://<PC-IP>:8090/tv` (shown
in the window) or scan its QR code with a phone camera. No internet is needed.
Tick **Start the link when OBS starts** to make the link always available.
VLC and Kodi can open the `/stream.ts` address shown under it.

**Over the internet.** Press **Create internet link**. After a few seconds the
window shows an address like `https://some-random-words.trycloudflare.com/tv`,
with a QR code. Send it to viewers anywhere; it works on mobile data and any
Wi-Fi.
- It runs through Cloudflare's free *quick tunnel*, so there's no account,
  router or port-forwarding setup. It also works on phone hotspots.
- The first time, Vcast downloads Cloudflare's `cloudflared` tool (about 35 MB)
  into the Vcast settings folder.
- **Anyone who has the link can watch.** The address is random and changes each
  time you create a link.
- The link stops when you press **Stop internet link**, stop the link or close
  OBS.
- OBS sends a separate copy to each viewer. Each one uses about your Vcast video
  bitrate (6 Mbps by default) of upload. For more viewers, or a slow
  connection, lower the bitrate in Vcast settings (2500 kbps works well), or
  stream to YouTube / Twitch instead.
- Internet viewers see the picture about 1–3 seconds late.

## 7. No internet? Use a hotspot or an offline router

Vcast never needs the internet. Casting goes straight between devices on the
same Wi‑Fi, so it works on a phone hotspot with mobile data off, a router
that isn't connected to the internet, or a travel router you bring to a venue.

1. Connect the OBS computer, the phones and the TVs to the same hotspot or
   router.
2. When a phone or TV says *"This network has no internet access"*, choose
   **Stay connected** / **Keep Wi‑Fi**.
3. Cast as usual: AirPlay, the Vcast Android app, the laptop cast page, Win + K
   and casting to TVs all work offline.

**Installing without internet:** download the plugin installer before you go.
OBS then hands out the apps itself:

- **Android phone:** open `https://<OBS-PC-IP>:8443/android` on the phone (the
  address is in the Vcast dock).
- **Android TV:** in the Downloader app, open `<OBS-PC-IP>:8443/tv`, e.g.
  `192.168.43.20:8443/tv`. (Install Downloader while you still have internet,
  or copy `vcast-tv.apk` to the TV with a USB stick.)

**Good to know:**

- The Vcast Android app keeps using the Wi‑Fi even when it has no internet and
  mobile data is on, so it still finds OBS.
- If the phone you cast from is the hotspot itself, the Vcast app still works.
  An iPhone may not AirPlay to a computer on its own Personal Hotspot; use
  another phone's hotspot or a router.
- Phone hotspots have limited bandwidth: one or two TVs and one phone cast is
  fine. For more TVs, use a router (5 GHz) or plug the OBS computer in by cable.
- Windows shows "No internet" for such networks. That's fine: the Vcast
  installer already allows OBS through the firewall on every network type.

## How much delay is there?

From OBS to a decoded picture Vcast adds about **0.2 seconds** on a good
network (measured with `tests/measure_latency.py`). What you see on the TV
also depends on the TV:

- **Vcast TV (Android TV):** about 0.3–0.5 s in total. It starts playing almost
  at once, speeds up slightly to catch up if Wi-Fi hiccups, and reconnects to
  the live picture if it ever falls behind. Turn on the TV's **Game mode** (or
  *Low latency* / *PC mode*) for the shortest delay; on Android 11+ Vcast TV
  asks for it automatically.
- **Other smart TVs:** their built-in players buffer 1–5 seconds before
  playing, and Vcast can't change that. Use Vcast TV, or a projector/PC with
  VLC (Start link) set to a small network cache, when delay matters.
- **Lowest delay:** use 5 GHz Wi-Fi or a cable for the OBS computer and the
  TV, and keep OBS at 60 fps if your computer can manage it.

## Troubleshooting

- **iPhone doesn't list "Vcast (…)" in Screen Mirroring.**
  - The iPhone and the OBS computer must be on the same Wi‑Fi network
    (2.4 GHz vs 5 GHz of the same router is fine). Turn off any VPN on the
    phone and the computer.
  - Many routers have "AP/client isolation" or "guest mode" that hides
    devices from each other. Turn it off, or use the main network.
  - The *Vcast Screen Receiver* source must exist in OBS (any scene) with
    *Accept AirPlay* ticked. The name appears within a few seconds.
  - Windows: allow OBS through the firewall (the installer does this). If you
    use the **Steam** version of OBS, Windows asks the first time; click
    **Allow**.
  - Mac: allow OBS under **System Settings → Privacy & Security → Local
    Network**, and accept *incoming connections* if the firewall asks.
- **Phone doesn't see "Vcast" in Screen Mirroring.**
  - Check that both devices are on the same Wi‑Fi. Guest networks usually
    block this.
  - Make sure *Accept AirPlay* is ticked in the source's properties.
  - On Windows, make sure the network is set to **Private**, not Public.
- **The Android app doesn't find OBS.**
  - OBS must be open with a *Vcast Screen Receiver* source that has *Accept
    the Vcast Android app* ticked.
  - Same Wi‑Fi, not a guest network, no VPN. Then try **Connect by address**
    with the IP from the Vcast dock.
  - Windows: the network must be **Private**. Other firewalls must allow UDP
    48689 (finding OBS) and TCP 48690 (the picture).
- **Android: picture but no sound.** Tick *Share phone audio* before casting
  and allow the audio permission (Settings → Apps → Vcast → Permissions if you
  refused it). It needs Android 10+, and some apps block it (see above).
- **Android: casting stops when the screen turns off or after a while.**
  Some phones (Samsung, Xiaomi, Huawei, OnePlus) close background apps to save
  battery. Go to Settings → Apps → Vcast → Battery and choose **Unrestricted**
  (or turn off battery optimisation for Vcast).
- **Picture appears, then freezes.** Move closer to the router or use 5 GHz
  Wi‑Fi. On the laptop page, choose 720p.
- **Ports used** (allow these in any third-party firewall): TCP 7100 and up
  plus UDP 5353 (AirPlay and its discovery), UDP 48689 and TCP 48690 (Android
  app), TCP 8443 (laptop cast page), TCP 8090 (TV stream).
- **Port already in use.** Vcast tries the next free ports automatically. The
  address in the dock always shows the current one.
- **Log file.** Go to **Help → Log Files → View Current Log** and look for
  lines starting with `[vcast]`.
