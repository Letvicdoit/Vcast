# Vcast Camera for iPhone and iPad

Vcast Camera sends your iPhone's or iPad's camera and microphone live to OBS on your computer,
into a **Vcast Screen Receiver** source. It needs iOS 15 or later.

## 1. Get the app

Download `vcast-camera.ipa` (from the GitHub release, or from the `vcast-camera-ios`
artifact of the "iOS Camera" workflow run).

The IPA is **not signed**, so the App Store and a plain tap won't install it. Pick one way:

- **Sideloadly** (Windows or Mac, free Apple ID): install Sideloadly, plug in the iPhone with a
  cable, drag `vcast-camera.ipa` into Sideloadly, type your Apple ID and press Start.
- **AltStore** (Windows or Mac, free Apple ID): install AltServer on the computer and AltStore
  on the iPhone, then in AltStore tap **+** and choose `vcast-camera.ipa`.
- **Paid Apple Developer account**: sign the IPA with your own certificate (for example with
  Sideloadly's advanced options or Xcode) and it stays installed for a year.

With a free Apple ID the app works for **7 days**; then install it again the same way (your
settings are kept). The first time, open **Settings > General > VPN & Device Management**,
tap your Apple ID and choose **Trust**. On iOS 16 and later also turn on **Settings > Privacy
& Security > Developer Mode** and restart when asked.

## 2. Allow access

When the app asks, allow:

- **Local Network**: needed to find and reach OBS. If you said no, turn it on in
  **Settings > Privacy & Security > Local Network > Vcast Camera**.
- **Camera** and **Microphone**: in **Settings > Vcast Camera** if you said no.

## 3. Send to OBS

1. In OBS, add a source: **+** > **Vcast Screen Receiver**.
2. Put the phone and the computer on the same network (see below).
3. Open Vcast Camera, tap the receiver button at the bottom and pick your OBS. If it isn't
   listed, type the address shown in the receiver's properties in OBS (for example
   `192.168.1.20` or `192.168.1.20:48690`) under **Connect by address**.
4. Press **Start**. Press **Stop** when you're done.

The app remembers the last receiver. The screen stays on while sending.

## Networks that work

The phone and the PC only need to reach each other. Internet is not needed, and mobile data can
be on or off.

- **Wi-Fi router** (with or without internet). The top line shows **Wi-Fi**, or
  **Wi-Fi (no internet)** when the router has no internet. iOS keeps the stream on Wi-Fi.
- **The iPhone's Personal Hotspot**, with the PC joined to it. The top line shows
  **This iPhone's hotspot**.
- **Another phone's hotspot** or a travel router that both join: same as Wi-Fi.

If the Wi-Fi drops for a moment, the app shows **Reconnecting…** and keeps trying for a
minute, then carries on by itself.

## Camera controls

- Buttons on the camera screen: microphone on/off, grid lines, orientation
  (Auto / Portrait / Landscape), torch, switch camera, settings.
- Tap the picture to focus and expose there; pinch to zoom.
- **Settings**: resolution (720p / 1080p), 30 or 60 fps (when the camera supports it),
  bitrate (Auto, 4, 8, 12 Mbps), orientation, stabilization, zoom, torch, focus lock, grid,
  exposure compensation, manual ISO and shutter speed, white balance presets (Auto, Daylight,
  Cloudy, Indoor, Fluorescent) or a manual temperature (2500–8000 K), microphone.
- Grid lines are only drawn on the phone; they are not sent to OBS.
- **Orientation**: *Auto* follows how you hold the phone; *Portrait* always sends upright
  portrait (1080×1920); *Landscape* always sends landscape (1920×1080).

## Good to know

- iOS stops the camera when the app goes to the background. Vcast Camera keeps the connection
  for about 25 seconds so the picture comes back if you return quickly; after that it stops
  and says so.
- **Finding OBS automatically**: iOS only lets apps send network broadcasts with a special
  permission from Apple (the multicast entitlement), which a sideloaded app doesn't have. The
  app therefore also asks every address on your network one by one (the last 254 addresses of
  your Wi-Fi or hotspot network), which finds OBS on normal home networks. On large or unusual
  networks, use **Connect by address**; it always works.

## For developers

The Xcode project is generated with [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```sh
cd ios
brew install xcodegen
xcodegen generate
open VcastCamera.xcodeproj
```

`VcastCamera/Core` holds the platform-independent logic (protocol framing, H.264 Annex-B
conversion, AAC config, orientation and exposure maths, interface selection); it is unit-tested
by `VcastCameraTests`. The protocol is described in `docs/protocol.md`. CI:
`.github/workflows/ios.yaml`.
