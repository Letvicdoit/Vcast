## What's new in 1.6.1

- **Vcam works with Vswitch as well as OBS.** The app now says **Choose receiver** and **Start sending** instead of "Choose OBS" and "Start sending to OBS". The receiver list shows Vswitch inputs (*Vswitch CAM 1*, *Vswitch CAM 2*…) next to OBS's Vcast Screen Receivers, and the hints name both. Nothing changes for OBS.

## What's new in 1.6.0

- **Vcast Camera is now called Vcam.** The phone camera apps are `vcam.apk` (Android) and `vcam.ipa` (iPhone/iPad). Installing Vcam over Vcast Camera keeps your settings.
- **OBS to OBS.** Send one OBS's Program into another OBS, on the same Wi‑Fi, a wired network or a hotspot, with no internet needed. Add a **Vcast Screen Receiver** in the receiving OBS. The sending OBS lists it in the Vcast dock and the right-click **Cast Program to** menu as *Name (OBS)*. Press **Cast** and the picture and sound arrive about half a second later. Several OBS (and TVs) can receive at once. The link reconnects by itself, and **Add by IP...** accepts `ip:port`.

## What's new in 1.5.1

- **Vcam guide with screenshots:** [docs/CAMERA.md](CAMERA.md) walks through adding the receiver in OBS, the networks that work (router or hotspot, no internet needed), installing the app, picking the receiver, the camera settings and using several phones.
- The Vcast Screen Receiver's properties in OBS now show the receiver name and the address (such as `192.168.1.20:48690`) to use in the Vcam app, plus the Android download link.

## What's new in 1.5.0

- **Phone camera into OBS.** Send a phone's camera (back or front) and its microphone to OBS as a live camera:
  - **New Vcam apps** for **Android** (`vcam.apk`) and **iPhone/iPad** (`vcam.ipa`, sideload with Sideloadly or AltStore). Full-screen preview, front/back switch, microphone on/off.
  - **Camera settings:** resolution and frame rate, zoom and pinch, flashlight, focus (auto / tap / locked), exposure, white balance (presets or Kelvin), ISO and shutter, stabilization, mirror and bitrate. Only the controls a camera supports are shown.
  - **Grid lines** on/off, and **orientation** Auto, Portrait or Landscape.
  - **Works without internet:** on a Wi‑Fi router with or without internet, or a phone hotspot, with mobile data on or off. The app shows the network in use and reconnects by itself after a short drop.
  - **Any phone without the app:** open the receiver address from the Vcast dock (`https://<PC-IP>:8443`) in Safari or Chrome and press **Start camera**. A laptop's webcam works the same way.
  - The Vcast Android app is screen casting only again; the camera lives in the Vcam app.
  - Step-by-step guide with screenshots: [docs/CAMERA.md](CAMERA.md). The receiver's properties in OBS now show the name and address to use in Vcam.
- **Microphone with the Program.** Vcast sends OBS's main audio mix, so your mic, desktop audio and videos go out with the picture. New setting: Vcast settings → **Sound** picks another OBS audio track (2–6).
- **Images and long videos:** tested for 15 minutes with an image and then a 30-minute video. There were no timestamp gaps or reconnects, the browser stayed about 0.3 s behind, and memory was flat. The TV/browser page now reconnects by itself if the picture ever freezes (a Wi‑Fi drop, OBS restarting the link).

## What's new in 1.4.0

- **Share the OBS Program as a link, on Wi-Fi or over the internet.** Open **Tools → Vcast: Share Program link** (also in the right-click Cast menu and the dock). Viewers open the link in any browser, on a phone, laptop, tablet or smart TV, with no app.
  - **Same Wi-Fi / hotspot:** `http://<PC-IP>:8090/tv`, with a QR code to scan. Works with no internet. New option: *Start the link when OBS starts*.
  - **Over the internet:** press **Create internet link** to get a `https://….trycloudflare.com/tv` address that works from anywhere, on mobile data too. It uses Cloudflare's free quick tunnel, so there's no account and no router or port-forwarding setup. Vcast downloads `cloudflared` (about 35 MB) the first time. Anyone with the link can watch; the address is random and ends when you stop it or close OBS. Each viewer uses about the Vcast bitrate of your upload, with 1–3 s of delay.
- The browser player keeps the delay short on Wi-Fi (about 0.5 s) and uses a larger cushion over the internet so it doesn't stutter. It also plays on iPhone and iPad (iOS 17.1+).
- Fixed: programs started by Vcast no longer keep its network ports open after Vcast closes them.

## What's new in 1.3.4

- **Play OBS in a TV's web browser.** For TVs that OBS can't find or cast to, such as VIDAA TVs (Hisense, Polystar and others) with no DLNA / "content sharing" setting. Right-click the preview → **Cast Program to** → **Start link**, then open the address shown (`http://<PC-IP>:8090/tv`) in the TV's Browser app and press OK. The picture fills the screen, with about 0.5 s of delay. On the remote, OK switches sound on or off and left / right switches between fill and keep shape. It works with no internet too, and on any computer or phone browser.

## What's new in 1.3.3

- **Lower delay to TVs.** OBS → decoded picture now takes about **0.2 s** (was 0.3 s), measured with `tests/measure_latency.py`. Players can show each frame as soon as it arrives, and a TV on weak Wi-Fi can no longer fall more than ~2 s behind.
- **Vcast TV keeps the delay short:** starts playing after 0.1 s, quietly catches up (10% faster, pitch kept) whenever it falls behind, reconnects to the live picture if Wi-Fi stalls leave it behind, and asks the TV for its low-latency picture mode (like Game mode, Android 11+).

## What's new in 1.3.2

- **The picture fills the TV screen.** OBS now sends TVs a full 1920 x 1080 (16:9) picture by default, whatever the shape of your OBS canvas, so there are no black bars around it. (Vcast settings → Resolution → *Same as OBS output* brings back the old behaviour.)
- **Vcast TV: Picture setting.** *Fill screen* (default), *Fit (black bars)* or *Zoom (crop edges)*. Change it on the Vcast TV home screen, or press **OK** / **Menu** on the remote while a cast is showing. Upright phone screens are always shown whole in *Fill screen*.

## What's new in 1.3.1

- **Vcast is now a TV input.** Install Vcast TV (`vcast-tv.apk`) and **"Vcast"** is registered as an input on the TV, alongside HDMI. Pick it from the TV's Inputs / Source list (Sony, Philips, TCL, Hisense and other Android / Google TV televisions) or from the Live Channels app (Chromecast with Google TV, Shield and other streaming boxes). It shows what OBS or a phone is casting, or a "waiting for a cast" screen with the TV's name and IP. Fire TV has no input list; there Vcast TV works as a normal app.

## What's new in 1.3.0

- **Cast the Program to several TVs at once.** Right-click the OBS preview: **Cast Program to** now sits right under the projector entries. Pick a TV, right-click again to add a 2nd or 3rd TV; click a ticked TV to stop just that one, or **Stop all casting**.
- **Vcast TV for Android TV, Google TV and Fire TV** (`vcast-tv.apk`, Android 7.1+). Install it on the TV, open it, and OBS can cast to it; the Vcast phone app and DLNA casting apps can cast to it too. Use it on several TVs at once.
- **Works without internet.** Put OBS, phones and TVs on one phone hotspot or offline router. The Android app stays on Wi-Fi even when it has no internet, and OBS hands out the apps itself (phones: `https://<PC-IP>:8443/android`, TVs in Downloader: `<PC-IP>:8443/tv`).
- Credit: Vcast is developed by Victor Abah.

## Download

| Your computer | File |
| --- | --- |
| **Windows 10/11** | `vcast-…-windows-x64-Installer.exe` — double-click to install (or the `.zip` for a manual install) |
| **macOS 13+ (Apple Silicon & Intel)** | `vcast-…-macos-universal.pkg` |
| **Ubuntu 24.04** | `vcast-…-x86_64-linux-gnu.deb` |
| **Android phone** | `vcast-android.apk` — the Vcast app for casting Android screens into OBS |
| **Android TV / Google TV / Fire TV** | `vcast-tv.apk` — Vcast TV: makes the TV a screen OBS (and phones) can cast to |

Requires **OBS Studio 32.2 or newer**. Close OBS before installing.
Step-by-step instructions: [docs/INSTALL.md](https://github.com/abahvictor360-sketch/Vcast/blob/HEAD/docs/INSTALL.md)

### Quick start
1. Install, open OBS, open **Docks → Vcast**, click **Add screen receiver to scene**.
2. **iPhone / iPad / Mac:** Control Center → **Screen Mirroring** → *Vcast (your PC)*.
3. **Android:** install the Vcast app, tap **Cast to OBS** (or add the *Cast to OBS* quick-settings tile).
4. **Laptop:** open the address shown in the dock in Chrome/Edge and press **Share screen**.
5. **Show OBS on TVs:** right-click the OBS preview → **Cast Program to** → pick a TV. Right-click again to add a 2nd or 3rd TV; click a ticked TV to stop it.
   **No internet?** Put everything on one hotspot or offline router; Vcast works the same. TVs can install the app from OBS: open `<PC-IP>:8443/tv` in Downloader.
   **Android TV:** install the Downloader app on the TV, open `abahvictor360-sketch.github.io/Vcast/tv`, install and open **Vcast TV**, then cast to it from OBS.
6. **Windows laptop with Win + K, Android Cast / Smart View (OBS on Windows):** click **Add Win+K receiver to scene** in the dock, then press **Win + K** on the laptop and pick the OBS computer.
Every cast is shown at **1920 × 1080** (scaled to fit, with black bars when the shape differs; change it in the source's properties). If OBS itself is not 1920 × 1080, the Vcast dock offers a one-click **Set OBS to 1920 x 1080** button. The picture is fitted to the screen automatically; use **Fit to screen** if you moved it.
