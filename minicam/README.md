# minicam

The live view of the cameras of a TP-Link Tapo account, one at a time on the whole screen, on a TV box or a phone
(Android 7.0 and newer). Everything goes over the Tapo cloud: no access to the
cameras' network, no camera password, no RTSP. Sound comes along (the cameras' G.711, decoded in the app).

- **Start:** the first time, the Tapo account (email and password) and then the code TP-Link sends by email. After
  that the stored session is enough; the app renews it by itself.
- **Language:** every text on the screen is German when Android is set to German, English otherwise.
- **Screen:** the first camera of the account that is online, on the whole screen, in minitv's look (FreeSans Bold,
  the shared `org.miniapps.ui` code). OK on the remote, or a tap on a touch screen, opens minitv's channel list on
  the left: the cameras, then the settings of the one on the screen, then logging out. Up and Down move, OK chooses,
  Back goes up one list; it closes by itself after 15 s. Pinch and double tap zoom, a drag
  looks around while zoomed, a swipe goes to the next camera. Bottom left: the camera's name, what is going on, or
  while the picture runs the bandwidth it takes (averaged over 5 s).
- **Pan and tilt** (cameras with a motor, component `ptz`): the remote's arrow keys, never while a list is on the
  screen; on a touch screen a direction pad bottom right (holding a side keeps turning). "Positionen" recalls the
  camera's saved positions, saves where it points now (as "Position N"), and deletes one.
- **Tag/Nacht:** automatic, always day (color) or always night (infrared), as the camera's own setting.
- **Bildrate** (cameras that allow it, `change_fps_support`): the frame rates the camera offers (C212: 15 to 30
  per second), set with `setFrameRate`; the picture keeps running. A quality level cannot be set: the cameras report
  one, but refuse to take it (error -40210).
- **Mikrofon:** the camera's microphone volume (100, 80, 60, 40) and its noise cancelling. In a quiet room the noise
  cancelling filters everything to silence.
  minicam also raises quiet sound itself, up to 12 times (+22 dB), and turns it down at once before it would clip.
- **Auflösung:** the resolutions the camera offers for its main stream (for example 1080p, 720p, 360p). The camera
  restarts its picture for this and is off the cloud meanwhile, so the cloud answers "Thing is offline" although the
  switch happens; minicam waits for the camera and the live view starts again in the new resolution.
- **H.265** where both ends can: a camera that offers it and lets it be switched is switched to H.265 when the
  device decodes H.265 in hardware at the stream's size (about a third less bandwidth for the same picture), and
  back to H.264 on a device that cannot, so that no device gets a stream it could only decode in software. The
  codec is the camera's setting: its recordings and other viewers get it too.
- **A device that cannot decode a camera's main stream** in hardware (an Echo Show with a C212 at 2304x1296) plays
  the camera's sub stream (640x360) instead, without changing the camera; a decoder that fails to open falls back
  to it too. Only a device that plays the main stream switches the camera's codec.
- **Each camera through its own region's server** (`appServerUrlV2` of the account's device list): through another
  region's server, requests to the cameras were lost again and again.
- **Battery cameras** (component `noHubBatteryCam`, or a battery model when a camera reports no components) are
  woken through the cloud (`preWakeUp`) before they are asked for their picture, and get 90 s instead of 60 s to
  answer. A camera the cloud reports as switched off or without a connection is shown as offline at once and asked
  again every minute; a view that breaks off is reconnected after 5 s (relay sessions end after an hour anyway).
- **In the background** nothing runs: every live view holds a relay session and the camera's upload.

## Credentials

- The password is used for the one login request and is never stored, logged or kept in the saved screen state.
- What is stored is the cloud session (token, refresh token, terminal id, server names), in the app's private
  storage only. The app excludes itself from backups (`allowBackup` off), so `adb backup` and cloud backups do not
  get it either. "Abmelden" in the list deletes it.
- All traffic is HTTPS or TLS with certificate and host name checks: the system roots plus TP-Link's own CA
  (`assets/tplink-ca.pem`). Cleartext is off in the manifest, and server names the
  cloud hands out are only used with `https://`.
- Error messages show the cloud's error code and text, never a whole answer, a token or the relay address.
- The access/secret key pair in `LoginSignature.java` is not a credential of anyone's account: it identifies the client
  application to the login endpoint.

## Building

```
sh build.sh        # minicam.apk
sh test.sh         # host tests: login signature, relay framing, G.711, battery decision, camera settings
DEBUG=1 sh build.sh  # minicam-debug.apk with the diagnostics on (below)
```

### Diagnostics

Only a debuggable build (`DEBUG=1 sh build.sh`) has them on: every camera request with its time and outcome, and the
sound level with the gain every 2 s, in the log (`adb logcat -s minicam`), and single camera requests from the
computer to the camera on the screen:

```
sh tools/request.sh getAudioConfig '{"audio_config":{"name":["microphone"]}}'
```

A normal build has them off: its activity is open to other apps, which must not be able to command the cameras.

Then `adb install -r minicam.apk`.

## How it works

Every request, answer and quirk of the Tapo cloud and the cameras that minicam relies on, with what was seen live:
[TAPO-API.md](TAPO-API.md).

| File | |
|---|---|
| `Cloud.java` | Login with the signed requests and the email code, region redirect, token refresh (also on any 401), the account's things, device methods through the cloud passthrough, battery components and `preWakeUp`, the relay request |
| `LoginSignature.java` | The signature of the login requests: Content-MD5 and an HMAC-SHA1 header |
| `Tls.java`, `Http.java` | TLS with the system roots and TP-Link's CA; one HTTPS request at a time |
| `RelaySource.java`, `RelayStream.java` | The live view as a Media3 data source: a TLS connection to the relay, a multipart body of MPEG-TS parts and JSON control messages |
| `G711.java` | The sound's private TS stream types (0x90 A-law 8 kHz, 0x91 mu-law 16 kHz) as 16-bit PCM for the player |
| `Probe.java` | Is a camera there: wake it when it sleeps on battery, ask it (`getSdCardStatus`) until it answers |
| `CameraTile.java` | One camera on the screen: probe, play, reconnect; zoom and swipe gestures |
| `Ptz.java`, `PtzPad.java` | Pan and tilt (`motorMove`), saved positions (`getPresetConfig`, `motorMoveToPreset`, `addMotorPostion`, `deletePreset`); the direction pad |
| `DayNight.java` | Day/night mode (`getDayNightModeConfig`, `setDayNightModeConfig`, `inf_type` auto/off/on) |
| `VideoQuality.java` | Main stream resolution and codec (`getVideoCapability`, `getVideoQualities`, `setResolution`, `setVideoEncodeType`), hardware decoder check |
| `Microphone.java` | Microphone volume and noise cancelling (`getAudioConfig`, `setMicrophoneVolume`) |
| `Diagnostics.java`, `tools/request.sh` | The diagnostics of a debuggable build |
| `MainActivity.java` | Login, code, picking the first camera that is online, the list and its levels |
| `../common/java/org/miniapps/ui` | Shared with other mini apps: `Ui` (font, colors, sizes, German/English, TV or touch), `ListPanel` (minitv's channel list), `MenuView` (full-screen menu pages, not used by minicam) |

Media3 (Apache-2.0) plays the stream; this code is MIT.

Tested against a live account with a TC70 and a C212 (picture, zoom, pan and tilt, positions, day/night, resolution,
frame rate, microphone and sound, H.265 on the C212) and an offline camera, on a moto g34 (Android 15), an X96mini
TV box (Android 10, also `tools/request.sh`) and an Echo Show 5 2nd gen (Android 7.1, sub stream). Not tested yet: a
battery camera's wake-up.
