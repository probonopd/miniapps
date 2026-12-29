# minicall

Video calls for the Echo Show 2nd generation, phones and other Android devices (7.0 and newer, 32 and 64 bit)
without paid servers and without anything to touch for the person in front of the device:

- **Device to device**: two minicall devices (an Echo Show and a phone, say) call each other over an MQTT broker,
  no account (`contact=Name=mqtt:<the other device's topic>`).
- **Web**: calls to and from a web page (`web/call.html`) in any current browser, over the same broker, no account
  and no app on the other side.
- **SIP**: calls to and from ordinary SIP apps (Linphone and others), with a free SIP account or, in the local
  network, without one.

Callers on the contact list are answered after a short ring; nobody else is. The call fills the screen in landscape
(no black bars: between devices each sends the other's screen shape), phones show the own picture in a corner
(cut exactly as the far end shows it), and one button hangs up. Over MQTT, the TV app minitv can start and end
calls (`cmd/call`). A call whose other side is not heard from for 30 seconds ends by itself, so that a caller
that crashed or lost its network does not leave camera and microphone on.

Everything is permissively licensed: baresip and libre (BSD-3), Opus (BSD-3), libvpx (BSD-3), OpenSSL 3.5
(Apache-2.0), WebRTC audio processing (BSD-3) with abseil (Apache-2.0), the HiveMQ MQTT client (Apache-2.0),
RxJava (Apache-2.0), and this code (MIT).

## Setting up

1. Build (below) or take `minicall.apk`, then `adb install -r -g minicall.apk` (`-g` grants camera, microphone and
   storage). On Android 10 and newer also `adb shell appops set org.minicall SYSTEM_ALERT_WINDOW allow`
   ("display over other apps"): only then does a call coming in open its screen over the launcher or another app.
   Without it, a phone shows the call as a notification to touch; a TV box shows nothing, the call runs unseen.
2. Write the settings: `minicall.conf.example` explains every line. Copy them to `/sdcard/minicall.conf` and start
   the app; it moves the file into its private storage.
   To add contacts later, put only the new `contact=`, `tv=` and `babyphone-key=` lines into `/sdcard/minicall-add.conf`
   and start the app again (`adb shell am force-stop org.minicall` first): they go behind the settings already there,
   which stay as they are. A name that is there already with another value is refused.
   A new broker login does not come this way (the card is readable by other apps): `minitunnel NAME set-login`
   sends it, after it has changed the device's own login, sealed in a broadcast to the app's `LoginReceiver`
   (only adb's shell user and root may send it; see `LoginReceiver.java` and `LoginBox.java`). The app tries the
   login on its own topic (log in, subscribe, publish) and only then keeps it; a call that is running keeps its
   connection until it ends.
3. On the Echo Show: run `scripts/install-amazon-block.sh` of the echo-show-2gen repository, so that the firewall
   lets the new app out, and install its `echowake.sh`, which gives the microphone to a call (see below).

### Web calls for relatives

Put `web/call.html` on any web server with https (GitHub Pages will do; the page holds no secrets) and send each
person a link with their own name:

```
https://example.org/call.html#host=CLUSTER.s1.eu.hivemq.cloud&user=family&pass=PASSWORD&topic=minicall/wohnzimmer&name=Oma
```

Browsers never send the part after `#` to the server. The page shows whether the device is online, has one button
to call, and rings when the device calls (`contact=Oma=web:Oma` on the device). The broker user in the link
should only be allowed `minicall/wohnzimmer/#`.

### Calling the device from a PC

The device answers only its contacts, so first give the PC a contact line in `minicall.conf` (and copy it to the
device again):

```
contact=PC=sip:pc@192.0.2.10        # SIP: user and host the PC calls from (the port does not matter)
contact=PC=web:PC                      # or the web page with name=PC
```

Any of these three ways then works:

1. **Browser** (no installation): open the web page link with `name=PC` (see above) and press Call. Needs the
   MQTT settings on the device. A camera and microphone on the PC are used if there are any; `test=1` in the link
   sends a test picture instead.
2. **A SIP app**, for example Linphone (Windows, macOS, Linux):
   - in the local network without an account: call `sip:minicall@ADDRESS-OF-THE-DEVICE`. The contact line must
     name the PC's address (`sip:pc@192.0.2.10` with the user name set in the app as `pc`).
   - over the internet: both sides with a SIP account (for example free ones at sip.linphone.org); the contact
     line names the PC's account (`sip:name@sip.linphone.org`), and the PC calls the device's account.
   - In the app: video on, the codec **H.264** enabled (the device sends and receives only H.264; Linphone may
     offer to download the H.264 codec on first use), ICE with a STUN server (`stun.l.google.com:19302`).
     Not yet tried with Linphone itself; tested with baresip.
3. **baresip on Linux** (what the tests use, no camera needed): build the host helper (`helper/build.sh host`)
   and run `tests/pc-peer.sh /tmp/peer 60 sip:minicall@ADDRESS-OF-THE-DEVICE`. It sends a test picture and a
   440 Hz tone and records what it gets in `/tmp/peer/out` (`display.h264`, `speaker.raw`). Without an address it
   waits 60 s for the device to call it (the contact line `sip:pc@<this PC's address>`).

The device can also call the PC: touch its button on the device, or `<minitv topic>/cmd/call` with `PC`.

On a TV the app's window shows only its name: none of the buttons and dialogs below. Calls still come in there,
and the call screen's "Hang up" button works with the remote.

### Messages to a TV and how it is

For every TV the app shows one wide button above the contacts. A device contact needs nothing more: its minicall
lives one level below its minitv (`contact=Echo=mqtt:tv/wohnzimmer/call`, minitv on `tv/wohnzimmer`), so the app
listens there and adds the TV, under the contact's name, as soon as minitv answers. Other TVs get a line
`tv=NAME=TOPIC` (the `topic=` of the TV's minitv `mqtt.conf`, the same broker as the `mqtt-` settings). Each TV
takes one MQTT subscription, a running call one more, the device itself two: brokers limit these per client (EMQX
Serverless to 10, and it refuses the 11th; the log then says "the broker refused to subscribe"), so with that
broker a device can follow up to 7 TVs and device contacts together. The button shows its name, a dot (green: on), and in one line what it is
doing ("Läuft: ZDF", "An, aber kein Programm", "Zeigt eine Nachricht", "Aus oder nicht erreichbar"). Touching it
opens the TV's dialog:

- How it is, in plain words, live: on since, channel (or nothing playing), no picture / no internet, volume, a
  video call, a message on the screen, speaking, when it was last used (key or touch), or since when it is off.
- **Nachricht senden**: write a text (the last four are offered again with one touch), choose how (Zeigen,
  Vorlesen, Beides), how long it stays on the screen (1, 5, 30 minutes, or until someone at the TV presses a key or
  touches it) and how often it is read out (1 to 3 times). The choices are remembered.
- What became of the message: sent, on the screen, being read out, ended (with the time), or refused (with
  minitv's reason).
- **Nachricht beenden** (while a message is on): ends it on the TV, text and voice.

This is for the family, not for setting the TV up: that is `minitv/tools/config/minitv-config.html`. It uses
minitv's `cmd/message` and its retained `status`, `state`, `telemetry` and `result` topics; the texts are German on
a German phone and English otherwise.

### From minitv (MQTT)

`<minitv topic>/cmd/call` with a contact's name calls it; empty or `hangup` ends the call. minitv sends the
broadcasts `org.minicall.action.CALL` (extra `to`) and `org.minicall.action.HANGUP`; minicall's receiver takes them
only from apps signed with the same key (signature permission `org.minicall.permission.CALL`), and even then only
contacts can be called. For tests from `adb shell`: works where the shell is root (Echo Show), not on a phone.

## Backup, a new device, a lost phone

minicall has no keys of its own (yet): everything that makes a device reachable and decides whom it answers is in
its `minicall.conf`, one per device. The app moves that file into its private storage at the first start and
deletes it from the card, because it holds passwords.

### What to back up

| What | Where | Contains |
|---|---|---|
| each device's `minicall.conf` | **your own copy on the PC**: the device keeps only the one inside the app | the broker login (`mqtt-user`, `mqtt-password`), the SIP account (`sip-password`), the contacts, the `babyphone-key=` lines |
| the web page links (`call.html#...`) you gave out | your notes | the page's broker login for each person |

Keep these copies encrypted (a password manager, an encrypted stick). There is no way to read the file back from
a phone without root: if your copy is lost, write it again (`minicall.conf.example` explains every line). From a
rooted device it can be read as root, also from anywhere through minitunnel
(`minitunnel NAME shell cat /data/data/org.minicall/files/minicall.conf`); that prints the passwords, so do it
only into a file you protect.

### Replacing a device (new hardware, a new phone)

1. Install minicall (`adb install -r -g minicall.apk`, or Obtainium on a phone).
2. Copy that device's saved `minicall.conf` to `/sdcard/minicall.conf` and start the app; it takes the file and
   deletes it from the card. On the Echo also: the firewall entry (`scripts/install-amazon-block.sh` of the Echo
   setup) and `echowake.sh`, as for the first install.
3. Nothing changes on the other devices: they know a device by its `mqtt-topic`, and the new one keeps the
   topic of the old one. For SIP contacts, the same holds for the SIP address.

### A lost or stolen phone (or device)

Its `minicall.conf` contains the broker login, and minicall's call setup is not signed: with that login,
anyone can call your devices as if they were one of their contacts (the babyphone needs the phone's own key
as well, see Babyphone). So:

1. On every other device, remove the lost device's contact line and its `babyphone-key=` line.
2. Change the broker password, and write the new one into the `minicall.conf` (and minitv's `mqtt.conf`) of every
   device that keeps using it. Better still, give each device its own broker user (most brokers allow several):
   then only the lost device's user is deleted, and the others stay as they are.
3. If it had a SIP account: change its password at the SIP provider.

Signing the call setup like minitunnel does (each device's key pinned in the others' contacts) would make the
broker login alone useless for calls; planned, see `minigate/DESIGN.md` (Security, 3.).

## How it works

```
minicall.apk (Java)
 ├─ CallService: settings, call states, ringing, auto-answer, MQTT signaling (Signaling), call mode on phones
 ├─ CallActivity: far end (MediaCodec decodes onto a SurfaceView, filling the screen), self view, hang-up button
 ├─ AudioBridge: AudioRecord (Echo: source 6 at 16 kHz; phones: voice call source, speakerphone), AudioTrack
 ├─ VideoBridge + CameraEncoder: camera -> GPU (turned upright, cut to the far end's shape) -> MediaCodec
 │    H.264 encoder (constant bit rate); access units -> MediaCodec decoder -> screen
 └─ lib/<abi>/libbaresip.so: the baresip helper, a static musl program (zig, no NDK), armeabi-v7a and arm64-v8a
      ├─ ctrl_stdio: commands and events as JSON lines over its stdin/stdout; WebRTC offer/answer for MQTT calls
      ├─ sockaudio:  PCM to and from the app over abstract Unix sockets
      ├─ sockvideo:  H.264 access units to and from the app, RTP packetizing in libre
      └─ webrtc_aec: WebRTC audio processing: echo canceller (AEC3), high-pass, noise suppression, AGC2
```

- The helper runs as the app's child under the app's uid, so the firewall allow-list covers it, and its sockets
  only accept that uid.
- Video is coded by the device's hardware (MediaCodec H.264, constrained baseline), the camera picture goes to the
  encoder through the GPU without passing Java: software VP8 took most of a core for 640x360. The size follows the
  screen (`video-size=auto`): the Echo Show sends 864x480 (its screen is 960x480), the moto g34 1280x576; between
  devices the sender cuts to the receiver's screen shape. The bit rate is constant: an encoder that sends more than
  agreed fills the sender's queue and puts the picture seconds behind the sound.
- Audio: WebRTC's audio processing in the helper (`audio-processing=webrtc`, noise suppression level
  `webrtc_ns_level high`); the Echo Show's quiet stream gets +15 dB fixed before the adaptive gain. Phones run in
  call mode with the loudspeaker as the communication device and the platform echo canceller, without the
  platform noise suppressor (it lowered the voice). `audio-processing=simple` uses the app's own gain control and
  noise gate instead.
- NAT: ICE with STUN. Without TURN a call between two strict NATs (both on carrier-grade NAT, for example)
  can fail; IPv6 usually avoids that.
- The Echo Show's wake word service (echowake) holds the one free capture slot. During a call the app keeps
  `/sdcard/minicall/in-call`; echowake stops while that file exists and the app runs, and starts again after.

### Patches to upstream code

`helper/patches/`, applied by `helper/fetch.sh`:

| Patch | Why |
|---|---|
| `re-netlink-ifname.patch` | Interface names come from netlink: `if_indextoname()` needs `SIOCGIFNAME`, which Android's SELinux policy denies to apps, and then no address was found at all. |
| `re-printaddr-scope.patch` | Same denial when binding link-local IPv6: print the numeric scope. |
| `re-ice-controlled-selection.patch` | ICE in the controlled role: use the pair the peer nominates, else the one of highest priority (not the first one validated), and pair peer-reflexive candidates (RFC 8445 7.3.1.4), which browsers that hide their host address behind mDNS depend on. |
| `baresip-ice-no-peer-support.patch` | A peer without ICE: the streams were never reported connected, so no media started. |
| `baresip-ice-stun-not-fatal.patch` | A STUN server that does not answer: the call's set-up stood still for 39.5 s and then failed. It is now waited for 3.5 s, and the call goes on with the addresses there are. |
| `baresip-webrtc-video-decoder.patch` | WebRTC: the receiving video stream never got a decoder. |
| `baresip-dtls-answer-passive.patch` | The answerer is DTLS passive: an active answerer starts DTLS while its answer is still on its way through MQTT, the offerer drops that hello and the call can hang. |
| `baresip-webrtc-aec-conference.patch` | The webrtc_aec module with what conference clients use (AEC3, high-pass, noise suppression, AGC2 instead of AGC1), settings `webrtc_ns_level` and `webrtc_fixed_gain_db`, and mono processing of Opus' two channels. |
| `re-netlink-ifname.patch` (also) | Android 11 and newer deny apps the netlink link list (RTM_GETLINK); the addresses alone are used then. |
| `abseil-cpp-zig-armv8-crypto.patch` | zig rejects abseil's `-march=armv8-a+crypto`. |

### Babyphone

A phone's start screen has a blue "Babyphone" button for each device contact. It shows that device's camera
and plays its microphone, one way: the phone opens neither camera nor microphone (it sends silence). The
watched device answers by itself, without a ring, without the call screen and without playing anything, so
what its screen shows stays as it is. While it runs, the Echo's wake word pauses, as in any call.

Because it switches camera and microphone on unnoticed, a babyphone is started only for a phone whose key the
watched device knows. The broker login alone (it is on every device) does not do it.

**Setting it up (once per phone and watched device):**

1. Install minicall on the phone and open it. At the bottom of its start screen it shows a line like
   ```
   babyphone-key=Moto SGk88OjnrJd902wCtIODv3U/PQtngvaUGGWPmZ1QXlA=
   ```
   (long press to select and copy it). The key is made by the app at its first start and never leaves the
   phone; the line shows only its public half, which is no secret.
2. In the watched device's `minicall.conf`, put that line, with the name the watched device uses for the phone
   in its contact line (`contact=Moto=mqtt:...`), and copy the file to the device again as usual.
3. Press "Babyphone" on the phone: the picture comes after a few seconds.

Without such a line (the default) every babyphone request is refused. Several phones: one line each. The older
`babyphone=NAME` setting is no longer accepted (the app says so): replace it with the line from step 1.

**What the watched device checks:** the phone signs its request (with the same signing as minitunnel, by the
`minitunnel` program inside the app, under its own purpose so that it never counts as anything else). The
signature covers the whole request, including the fingerprint of the phone's encryption key: the picture can
only be received by that phone, not by someone who answers in its place. The watched device accepts a request
only if the key of that contact signed it, it is for this very device, at most a minute old and not seen before.
Its log says why it refused one: `not signed with a babyphone-key= key`, `did not check out`, `replay`.

**A new phone, or a lost one:** a new phone has a new key: replace the line on the watched device (step 1 and
2). For a lost phone, delete its line: from then on its key starts nothing. Normal calls are not signed (yet);
see "A lost or stolen phone" for those.

### When a call does not come about

- **Busy**: a device in a call refuses a second one with "busy"; the caller shows "busy" and plays the busy tone
  for 3 s (also for SIP "486 Busy"), the web page says "... is busy".
- **No answer**: a device answers by itself within seconds, so an offer to a device (`mqtt:` contact) that gets
  no answer within 15 s ends the call (the device is off or offline); web pages and SIP phones, where a person
  answers, get 60 s.
- **No connection**: once answered, on both sides, the call must be established within 15 s; otherwise it is
  ended instead of hanging at "connecting" (and keeping the Echo's wake word off).
- After an update the app starts again by itself and clears an in-call flag left behind.

## Building

Needs a JDK 17+, apktool with a framework, python3 with `cryptography`, curl, zip, cmake, ninja, and zig in
`~/opt/zig-venv` (`pip install ziglang`). No Android SDK or NDK.

```
helper/fetch.sh           # sources, pinned in helper/sources.sha256, patches applied
helper/build.sh armv7     # the helper for the Echo Show (32 bit), also builds WebRTC audio (helper/build-apm.sh)
helper/build.sh arm64     # the helper for 64-bit phones
sh build.sh               # minicall.apk with both, signed with ../keys/signing-key.pem (shared with minitv)
```

## Tests

On this machine, without a device (`helper/build.sh host` first, not needed for the first one):

- `tests/settings-test.sh` - adding contacts keeps the settings that are there.
- `tests/call-test.sh` - two helpers call each other over SIP: H.264 both ways, audio both ways, events.
  `PARAMS_A=';medianat=ice;stunserver="stun:stun.l.google.com:19302"'` (and `PARAMS_B`) adds ICE.
- `tests/webrtc-test.py WORKDIR SECONDS` - serves http://localhost:8099/, a page that calls the helper over WebRTC.
- `tests/webrtc-p2p.py WORKDIR [SECONDS]` - two helpers, one offering, one answering, as two devices over MQTT.
- `tests/webrtc-gone.py WORKDIR` - the caller is killed without hanging up; the other side must end the call.
- `tests/pc-peer.sh WORKDIR SECONDS [sip:address]` - a SIP video phone on this machine for calls with a device.
- `tests/minibroker.py` - an MQTT broker for the local network (TCP 1883, WebSocket 8083), so that test calls do
  not go through a public broker. The page then: `call.html#host=localhost&port=8083&tls=off&topic=...&test=1`.

Measured on the Echo Show 2nd generation (MT8163, Android 7.1.2):

- SIP with the PC: the Echo's camera arrives as 640x480; PC to the Echo decoded at 30 fps; audio both ways;
  auto-answer after the ring.
- Frame rate from the Echo: the camera delivers 20 fps in a dim room although its preview range is set to
  30-30 (`setRecordingHint` changes nothing); the hardware encoder takes every frame.
- Web page (Chromium) with the Echo: both directions of video and audio, either side calling, either side hanging
  up, a caller who is not a contact refused.
- Microphone: only source 6 at 16 kHz carries sound (speech about -53 dBFS before the gain); the device's own
  playback is cancelled (a tone at -15 dBFS came back below -84 dBFS). The voice call stream is silent on this
  device, the media stream is used.
- In the local network a SIP app without ICE reaches the Echo, but its media goes to the Echo's public address,
  which only works where the router loops it back.
- With the moto g34 5G (Android 15): the Echo decodes the phone's 1344x672 at 30 fps; the Echo's camera sends about
  20 fps (dim room). Picture and sound in sync after the constant bit rate. The Echo's helper takes about 9% CPU
  during a call with WebRTC audio processing.
- Moto on mobile data, Echo on the home network: call setup over the broker, media directly to the Echo's public
  IPv4 address (found by STUN); 30 fps decoded, no lost frames.
- Network changes: the MQTT client logs in again on every automatic reconnect (it used to reconnect without the
  login and was refused), and the helper is started again with the new network's DNS servers after a change
  while no call runs. On Android 15 the helper is killed with SIGSYS (exit 159, a system call the app sandbox
  forbids) when the network goes away; it is restarted within 2 s, but a call in progress ends. Which call it is
  is not known yet (needs a network switch with adb over USB).
- Without a relay (TURN) a call can fail when both sides are behind strict NAT without IPv6, or where UDP is
  blocked; there is no TURN server without an account from a reputable company.
