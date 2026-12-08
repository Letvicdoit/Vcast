# Vcast Camera: use your phone as a camera in OBS

Vcast Camera sends your phone's camera and microphone live into OBS. It works on
**Android** and **iPhone/iPad**, over a Wi‑Fi router or a phone hotspot, with or without
internet.

```
Phone (Vcast Camera app)  ──Wi‑Fi or hotspot──▶  OBS (Vcast plugin) → "Vcast Screen Receiver" source
```

You need:

- **On the computer:** OBS Studio with the Vcast plugin installed (see [INSTALL.md](INSTALL.md)).
- **On the phone:** the Vcast Camera app.
  - Android: `vcast-camera.apk`.
  - iPhone/iPad: `vcast-camera.ipa`.
  - Both are on the [releases page](https://github.com/abahvictor360-sketch/Vcast/releases/latest).

> The screenshots below were taken from the real OBS plugin and the real Android app layout.
> The camera picture in them is a drawn example scene. Your computer's address will be
> different (for example `192.168.1.20`); always use the one OBS shows you.

---

## Step 1: Add the receiver in OBS

1. In OBS, click **+** under **Sources** and choose **Vcast Screen Receiver**.

   ![Sources + menu with Vcast Screen Receiver](images/camera/obs-01-add.png)

2. Give it a name, such as `Phone Cam`, and click **OK**.

   ![Naming the source Phone Cam](images/camera/obs-02-name.png)

3. The source's properties open. Set **Receiver name** to the same name, `Phone Cam`.
   This is the name the phone will show. Under **Phone camera** you'll see:
   - the receiver name to pick in the app;
   - the address to type if the phone doesn't find it, such as `192.168.1.20:48690`;
   - a link to open on an Android phone to download the app (`https://<PC-IP>:8443/camera`).

   Leave **Accept the Vcast apps** ticked. Click **OK**.

   ![Receiver properties with the phone camera address](images/camera/obs-03-properties.png)

The **Status** line at the bottom shows *waiting for a device*, and later the phone that is
sending.

## Step 2: Put the phone and the computer on the same network

Any of these works. **Internet is not needed**, and mobile data can be on or off:

| Network | How |
|---|---|
| **Wi‑Fi router** | Join the phone and the computer to the same Wi‑Fi. It does not matter if the router has no internet. |
| **The phone's own hotspot** | Turn on the phone's hotspot and join the computer to it. |
| **Another phone's hotspot** or a travel router | Join both devices to it. |

The app shows which network it is using under the status, for example **Wi‑Fi**,
**Wi‑Fi (no internet)** or **This phone's hotspot**.

If the computer has a firewall (Windows asks the first time OBS uses the network), allow OBS on
**private** networks.

## Step 3: Install the app on the phone

**Android**

- Download `vcast-camera.apk` from the releases page on the phone, or open the
  `https://<PC-IP>:8443/camera` link shown in the OBS source properties. That second way works
  with no internet. Accept the certificate warning to continue.
- Open the downloaded file and allow **Install unknown apps** for your browser when asked.

**iPhone / iPad**

- The app is not on the App Store. Install `vcast-camera.ipa` with **Sideloadly** or
  **AltStore** using your Apple ID.
- With a free Apple ID the app must be reinstalled every 7 days. Your settings are kept.
- The first time, go to **Settings → General → VPN & Device Management**, tap your Apple ID
  and choose **Trust**. On iOS 16 and later also turn on **Settings → Privacy & Security →
  Developer Mode**.
- Full steps are in [ios/README.md](../ios/README.md).

When the app opens the first time, allow **Camera** and **Microphone**. On iPhone also allow
**Local Network**, which it needs to find OBS.

## Step 4: Pick the receiver and start

1. Open **Vcast Camera**. The camera preview fills the screen.

   ![Vcast Camera main screen](images/camera/android-01-main.png)

   - **Top bar, left to right:** receiver button, orientation (Auto / Portrait /
     Landscape), grid lines, flashlight, settings.
   - **Bottom bar:** microphone on/off, **START**, switch front/back camera.

2. Tap the **receiver button** at the top left. The app lists the OBS receivers it finds on
   the network. Tap yours (`Phone Cam`).

   ![List of OBS receivers](images/camera/android-02-receivers.png)

   **Not in the list?** Tap **Enter address…** and type the address from the OBS source
   properties. Use the IP alone, such as `192.168.1.20`, or with the port, such as
   `192.168.1.20:48691` for a second receiver.

   ![Enter the receiver address](images/camera/android-03-manual.png)

3. Press **START**. The button turns red (**STOP**) and the status shows the size, frame rate
   and bitrate being sent.

   ![Sending to OBS, with grid lines on](images/camera/android-04-sending.png)

4. In OBS, the camera appears in the `Phone Cam` source, with the phone's microphone in the
   Audio Mixer. Resize, crop or add filters as you would with any source.

   ![The phone camera live in OBS](images/camera/obs-05-live.png)

Press **STOP** when you're done. The app remembers the receiver for next time. On Android,
sending carries on with the screen off. A notification has **Stop** and **Switch camera**.

## Step 5: Camera settings

Tap the **⚙ settings** button. Only the settings your phone's camera supports are shown, and
the app remembers them.

| Settings (top) | Settings (scrolled down) |
|---|---|
| ![Settings: resolution, frame rate, orientation, grid](images/camera/android-05-settings.png) | ![Settings: focus, ISO, shutter, white balance](images/camera/android-06-settings-more.png) |

| Setting | What it does |
|---|---|
| **Resolution** | 720p or 1080p. |
| **Frame rate** | 30 or 60 fps, where the phone supports 60. |
| **Orientation** | Auto follows the phone. Portrait or Landscape locks it. OBS refits the picture when it turns. |
| **Grid lines** | Rule‑of‑thirds lines on the phone's screen only, never in the video. The grid button in the top bar does the same. |
| **Zoom** | Slider, or pinch the preview. |
| **Flashlight** | Turns on the light (back camera). |
| **Focus** | **Auto**, **Tap to focus** (tap the preview where to focus), or **Locked**. |
| **Manual ISO and shutter** | Off: the camera sets exposure (use the brightness slider). On: set **ISO** and **Shutter** yourself (shutter can't be longer than 1/fps). |
| **White balance** | Auto, presets (Daylight, Cloudy, Indoor, Fluorescent), or **Manual (colour temperature)** with a Kelvin slider (2500–8000 K). |
| **Stabilization** | Steadier picture when handheld. |
| **Mirror front camera** | Flips the front camera picture (off by default, so text reads correctly). |
| **Send microphone audio** | Send the phone's sound or not (also the 🎤 button). |
| **Video bitrate** | Auto, 4, 8 or 12 Mbit/s. Lower it if the picture stutters on a weak network. |

Turn the phone sideways for a landscape shot:

![Vcast Camera in landscape](images/camera/android-07-landscape.png)

The iPhone app has the same controls: receiver button, Start/Stop, front/back, microphone,
grid lines, orientation, zoom, focus, exposure, white balance, ISO and shutter.

## More than one phone

Add **one Vcast Screen Receiver source per phone**, each with its own receiver name, for
example `Phone Cam` and `Cam 2`. Each phone picks its own name from the list. A phone held
upright arrives as a tall picture; crop the sides of its source (Alt+drag, or **Edit
Transform**) to place it neatly.

![Two phones in one OBS scene](images/camera/obs-06-two.png)

## Send the result on

The camera is now part of your OBS scene. To show the whole scene on a TV or in a browser,
use Vcast's **Share Program link** or casting. See [INSTALL.md](INSTALL.md).

## Troubleshooting

| Problem | Fix |
|---|---|
| The receiver is not listed | Check that both devices are on the same network. Tap **Enter address…** and type the address from the OBS source properties. On iPhone, check **Settings → Privacy & Security → Local Network → Vcast Camera**. |
| Picked the receiver but it does not connect | Allow OBS through the computer's firewall on private networks. Check that **Accept the Vcast apps** is ticked in the source. |
| Picture stutters | Set **Video bitrate** to 4 Mbit/s or **Resolution** to 720p, and move closer to the router or hotspot. |
| No sound | Turn on the 🎤 button. Check the source isn't muted in OBS's Audio Mixer. |
| It says **reconnecting…** | The Wi‑Fi dropped. The app keeps trying for a minute and carries on by itself. |
| iPhone app won't open after a week | A free Apple ID install lasts 7 days. Install the `.ipa` again the same way. |

---

Vcast and Vcast Camera are developed by Victor Abah.
