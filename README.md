# Vcast — cast screens into OBS, and OBS onto your TV

*Created by [Victor Abah](https://github.com/abahvictor360-sketch).*

Vcast is an OBS Studio plugin for your local Wi‑Fi / network. It works in two
directions:

## ⬇️ Download

**[Get the latest release →](https://github.com/abahvictor360-sketch/Vcast/releases/latest)** · 🌐 **[Website & guide](https://abahvictor360-sketch.github.io/Vcast/)**

| Your computer | Download |
| --- | --- |
| Windows 10/11 | `vcast-…-windows-x64-Installer.exe` |
| macOS 13+ | `vcast-…-macos-universal.pkg` |
| Ubuntu 24.04 | `vcast-…-x86_64-linux-gnu.deb` |
| Android phone (sender app) | `vcast-android.apk` |

Requires OBS Studio 32.2 or newer. Then follow **[docs/INSTALL.md](docs/INSTALL.md)**.

**Receive: show a phone, tablet or laptop screen in OBS**

Add a **Vcast Screen Receiver** source. Devices then cast to OBS the way they
cast to a smart TV:

| Device | How it casts |
| --- | --- |
| iPhone, iPad, Mac | Built-in **Screen Mirroring** (AirPlay). Pick "Vcast (your PC)" |
| Android phone / tablet | The free **Vcast** Android app (in `android/`, served by OBS at `https://<pc>:8443/android`) |
| Windows laptop, Chromebook, Linux, Mac | Open `https://<pc>:8443` in Chrome / Edge / Firefox / Safari and press **Share screen** |
| **Phone camera** (any phone) | **Vcast Camera** app for Android (`vcast-camera.apk`) or iPhone (`vcast-camera.ipa`), or open `https://<pc>:8443` in the phone's browser → **Start camera**. Sends the camera plus microphone, with grid lines, ISO, white balance and orientation settings, over Wi‑Fi or a hotspot with no internet needed. [Guide with screenshots](docs/CAMERA.md) |
| Windows laptop **Win + K**, Android "Cast / Smart View" | Miracast, Windows OBS only: add the **Vcast Win+K Receiver** source. It drives Windows' built-in *Wireless Display* receiver (see [docs/INSTALL.md](docs/INSTALL.md)) |

Every cast is shown at **1920 × 1080** by default, scaled to fit with black
bars (an upright phone fills the height). You can change the size in the
source's properties. Video and sound both come through. If a new device starts casting, it
replaces the current one, like a TV. Add more receiver sources to show
several devices at once.

**OBS to OBS:** add a Vcast Screen Receiver in the second OBS. The first OBS finds it in
the Vcast dock (**Search for TVs / OBS**, listed as *(OBS)*) and **Cast** sends its
Program with sound, about 0.5 s behind, over Wi‑Fi, a wired network or a hotspot, with no
internet needed. See [docs/INSTALL.md](docs/INSTALL.md).

**Send: show OBS on a smart TV**

Right-click the OBS preview (or the Program view in Studio Mode). Right under
the Fullscreen Projector entries, choose **Cast Program to → your TV**. Vcast
finds DLNA TVs on your network and casts the Program output to them. Right-click
again and pick another TV to play on two or three TVs at once.

**Vcast TV for Android TV / Google TV / Fire TV**: install `vcast-tv.apk`
(in `android/tv/`) on the TV with the Downloader app
(`abahvictor360-sketch.github.io/Vcast/tv`) and OBS can cast to it; phones
with the Vcast app can too. Steps: [docs/INSTALL.md](docs/INSTALL.md#vcast-tv-for-android-tv-google-tv-and-fire-tv). The **Vcast** dock has the same controls, and both
can give you a link that opens in VLC.

➡️ **Installing and using it: [docs/INSTALL.md](docs/INSTALL.md)**

**No internet needed**: everything stays on the local network, so Vcast works
on a phone hotspot or a router with no internet. OBS also hands out the phone
and TV apps itself (`https://<pc>:8443/android`, and `<pc>:8443/tv` over plain
HTTP for the TV's Downloader app). See
[docs/INSTALL.md](docs/INSTALL.md#6-no-internet-use-a-hotspot-or-an-offline-router).

## How sending to a TV works

```
 OBS canvas ──► H.264 + AAC encoders ──► Vcast output ──► MPEG-TS muxer
                                                              │
                         HTTP server (port 8090) ◄────────────┘
                            ▲                ▲
            TV pulls stream │                │ VLC / Kodi / phone
                            │
  Vcast ──SSDP search──► TV (DLNA MediaRenderer)
        ──SOAP SetAVTransportURI + Play──►
```

1. Vcast sends an SSDP `M-SEARCH` on every network interface. It reads each
   device description and keeps the devices that have an `AVTransport`
   service (TVs and renderers).
2. When you press **Cast**, Vcast starts its own OBS output and an HTTP
   server. It then sends the TV `SetAVTransportURI` with the stream URL,
   followed by `Play`.
3. The TV connects and pulls a live MPEG‑TS stream. Each new viewer starts at
   the next keyframe, which comes every second. A viewer that falls too far
   behind skips ahead instead of slowing the other viewers.
4. TVs that can't be cast to (for example VIDAA / Hisense / Polystar) open
   `http://<PC-IP>:8090/tv` in their web browser instead. The page plays the
   same stream with [mpegts.js](https://github.com/xqq/mpegts.js) (Apache-2.0,
   bundled in `data/web`) through the browser's Media Source Extensions. It
   keeps the delay to about 0.5 s.

## Using it

1. Install the plugin (see below) and restart OBS.
2. Open the dock with **Docks → Vcast**.
3. Turn on the TV and make sure it is on the same network as the PC.
   Vcast searches automatically. You can also press **Search for TVs**.
4. Select your TV and press **Cast**. Many TVs take 2–5 seconds to buffer
   before the picture appears.
5. Press **Stop** to stop casting.

To watch in any web browser, open **Tools → Vcast: Share Program link** (or
**Share link…** in the dock). Viewers on the same Wi-Fi open
`http://<PC-IP>:8090/tv` or scan the QR code. **Create internet link** gives a
`https://….trycloudflare.com/tv` address that works from anywhere. It uses
Cloudflare's free quick tunnel (`cloudflared`, downloaded on first use), so no
router setup is needed. VLC and Kodi can open `http://<PC-IP>:8090/stream.ts`.

### Settings

| Setting | Default | Notes |
| --- | --- | --- |
| Video encoder | x264 | Use a GPU encoder to save CPU |
| Video bitrate | 6000 Kbps | Lower this if playback stutters on Wi‑Fi |
| Audio bitrate | 160 Kbps | AAC |
| Resolution | Same as OBS output | 1080p, 720p or 480p downscale (never upscales) |
| Network port | 8090 | If the port is busy, Vcast tries the next 9 ports |
| Title shown on TV | OBS Studio | Shown in the TV's player UI |

### Troubleshooting

- **No TVs found.**
  - Allow OBS through your firewall on private networks. On Windows, accept
    the firewall prompt.
  - Check that the TV's DLNA / "screen share" / "media renderer" feature is
    on.
  - Guest Wi‑Fi and "AP isolation" block devices from seeing each other.
  - You can also use **Add by IP...** with the TV's IP address.
- **The TV says the format is not supported.** Try 1080p or 720p and the x264
  encoder. Some older TVs can't handle 4K or very high bitrates.
- **Delay.** TVs buffer live streams, so expect 2–6 seconds of delay. Use
  the link in VLC or mpv for lower delay.

### Supported receivers

Vcast works with any **UPnP/DLNA MediaRenderer**. This includes most Samsung,
LG, Sony, Philips, Panasonic, Hisense and TCL smart TVs. Android TV, Google
TV and Fire TV work with the free **Vcast TV** app (or another DLNA receiver
app such as Kodi), and Kodi, Xbox and many AV receivers work too. Any player
that can open an HTTP MPEG‑TS URL works with the link.

Chromecast (Google Cast) and AirPlay use closed protocols and are not
supported yet. Android TVs with Vcast TV, Kodi or a DLNA receiver work today.

## Building

Vcast uses the official
[obs-plugintemplate](https://github.com/obsproject/obs-plugintemplate) build
system, like [DistroAV](https://github.com/DistroAV/DistroAV). GitHub Actions
builds Windows, macOS and Ubuntu packages on every push.

### Ubuntu / Linux

```sh
sudo apt install cmake ninja-build pkg-config libobs-dev qt6-base-dev libavcodec-dev libavformat-dev libavutil-dev libswscale-dev
cmake --preset ubuntu-x86_64
cmake --build build_x86_64
# Manual install for the current user:
mkdir -p ~/.config/obs-studio/plugins/vcast/bin/64bit ~/.config/obs-studio/plugins/vcast/data
cp build_x86_64/vcast.so ~/.config/obs-studio/plugins/vcast/bin/64bit/
cp -r data/* ~/.config/obs-studio/plugins/vcast/data/
```

### Windows / macOS

```sh
cmake --preset windows-x64   # or: cmake --preset macos
cmake --build --preset windows-x64
```

The presets download the matching OBS sources and dependencies. See the
[plugin template wiki](https://github.com/obsproject/obs-plugintemplate/wiki)
for details.

### End-to-end test (Linux)

The test runs libobs without a window, using the real x264 and AAC encoders.
A fake DLNA TV (`tests/fake_renderer.py`) answers the SSDP search and accepts
the cast. It then pulls the stream with ffmpeg the way a TV does, and the
script checks that the recording decodes without errors.

```sh
sudo apt install obs-studio ffmpeg xvfb
cmake --preset ubuntu-x86_64 -DVCAST_BUILD_TESTS=ON
cmake --build build_x86_64
tests/run-e2e.sh build_x86_64           # OBS -> fake TV
tests/run-receiver-e2e.sh build_x86_64  # fake Android app + real Chromium -> OBS (needs node + playwright)
```

## Source layout

| File | Purpose |
| --- | --- |
| `src/plugin-main.cpp` | Module entry point: registers the output and the dock |
| `src/vcast-output.*` | The `vcast_output` OBS output (encoded H.264 + AAC) |
| `src/ts-muxer.*` | Live MPEG‑TS muxer (PAT/PMT, PES, PCR, ADTS) |
| `src/http-server.*` | Multi-client live HTTP stream server |
| `src/dlna.*`, `src/http-client.*` | SSDP discovery and AVTransport control |
| `src/cast-manager.*` | Encoders, output lifecycle and current TV |
| `src/ui/*` | Qt dock and settings dialog |
| `src/receiver/*` | Screen receiver source, decoder, cast page server, Android app ingest |
| `data/web/index.html` | The laptop cast page |
| `android/` | Vcast Android sender app |

## How receiving works

```
iPhone/Mac ──AirPlay (mDNS + RTSP, FairPlay)──┐
Android app ──UDP discovery + TCP H.264/AAC───┼──► Vcast Screen Receiver ──► FFmpeg decode ──► OBS source
Browser (screen or camera) ──HTTPS + WebSocket WebM/MP4──┘
```

- **AirPlay** comes from [UxPlay](https://github.com/FDH2/UxPlay) (GPL-3.0),
  vendored under `third_party/`. Its crypto is ported to mbedTLS and it uses a
  built-in mDNS responder, so Bonjour is not needed on Windows.
- The **laptop cast page** has to be served over HTTPS, because browsers only
  allow screen capture on secure pages. Vcast creates a private certificate on
  first use, stored in the OBS plugin config folder.
- The **Android app** protocol is documented in
  [docs/protocol.md](docs/protocol.md).

Ports used (TCP unless noted): 7100+ (AirPlay), 8443 (cast page), 48690
(Android app), UDP 48689 (app discovery), UDP 5353 (mDNS), 8090 (TV stream).

## Author

Vcast was created by **Victor Abah** ([@abahvictor360-sketch](https://github.com/abahvictor360-sketch)).

## License

GPL-3.0-or-later. The AirPlay support is based on UxPlay, which is GPL-3.0.
